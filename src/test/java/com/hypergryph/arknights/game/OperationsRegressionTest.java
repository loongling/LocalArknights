package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.MissionHelper;
import com.hypergryph.arknights.core.function.MissionPeriods;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.util.ReflectionTestUtils.getField;
import static org.springframework.test.util.ReflectionTestUtils.setField;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Detached synthetic schedules, pools and saves, using the actual HTTP handlers and H2 transactions. */
@Isolated
class OperationsRegressionTest {
    private static final long NOW = Instant.parse("2026-12-11T19:59:59Z").getEpochSecond();
    private final ArrayDeque<Runnable> restore = new ArrayDeque<>();
    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private boolean rejectWrite;
    private int writes;
    private final JdbcTemplate db = new JdbcTemplate(source) {
        @Override public int update(String sql, Object... args) {
            int changed = super.update(sql, args);
            if (sql.startsWith("UPDATE")) {
                writes++;
                if (rejectWrite) return 0;
            }
            return changed;
        }
    };
    private final JSONObject missions = json("{missions:{},missionGroups:{}}");
    private JSONObject table;
    private JSONObject row;
    private JSONObject data;
    private String id;
    private MockMvc mvc;

    private static JSONObject json(String text) { return JSONObject.parseObject(text); }

    private void swap(Class<?> owner, String name, Object value) {
        Object original = getField(owner, name);
        restore.push(() -> setField(owner, name, original));
        setField(owner, name, value);
    }

    @BeforeEach
    void setUp() {
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(30), ban INT, `user` VARCHAR(50000))");
        db.update("INSERT INTO account VALUES (1,'fixture',0,?)", """
                {"status":{"diamondShard":6000,"tenGachaTicket":2,"recruitLicense":2,"instantFinishTicket":1},
                 "mission":{"missions":{}},"gacha":{},"inventory":{},"consumable":{},"building":{"chars":{}},
                 "recruit":{"normal":{"slots":{"0":{"state":1}}}},
                 "dexNav":{"character":{}},"troop":{"charGroup":{},"chars":{
                   "21":{"charId":"char_21_e"},"22":{"charId":"char_22_f"},"23":{"charId":"char_23_g"},
                   "24":{"charId":"char_24_h"},"41":{"charId":"char_41_k"}}}}
                """);
        swap(ArknightsApplication.class, "jdbcTemplate", db);
        swap(ArknightsApplication.class, "enableServer", true);
        swap(ArknightsApplication.class, "serverConfig", json("{timer:{},battle:{debug:false}}"));
        swap(ArknightsApplication.class, "itemTable", json("{contract:{itemType:'LMTGS_COIN'}}"));
        swap(ArknightsApplication.class, "normalGachaData", json("""
                {detailInfo:{availCharInfo:{perAvailList:[
                 {rarityRank:2,totalPercent:1,charIdList:['char_41_k']}]}}}
                """));
        swap(activity.class, "ACTIVITY_TABLE", new JSONObject());
        swap(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        swap(MissionHelper.class, "TABLE", missions);
        swap(MissionHelper.class, "SUB_GROUPS", Map.of());
        swap(MissionHelper.class, "PRE_DEPENDENTS", null);
        swap(MissionHelper.class, "GROUP_DEPENDENTS", null);
        swap(MissionHelper.class, "OPEN_SERVER_V3_MISSIONS", new JSONObject());
        swap(MissionHelper.class, "activityIndex", null);
        swap(gacha.class, "GACHA_TABLE", json("{gachaTags:[{tagId:1},{tagId:2},{tagId:3},{tagId:4},{tagId:5}]}"));
        swap(gacha.class, "gachaTableTimestamp", ArknightsApplication.lastReloadTs);
        time(NOW);
        gacha controller = new gacha(null) {
            @Override JSONObject poolTable() { return table; }
            @Override JSONObject readPool(String poolId) { return id.equals(poolId) ? data : null; }
        };
        mvc = MockMvcBuilders.standaloneSetup(controller, new mission()).build();
    }

    @AfterEach
    void tearDown() {
        while (!restore.isEmpty()) restore.pop().run();
        source.destroy();
    }

    private void time(long ts) {
        ArknightsApplication.serverConfig.getJSONObject("timer").put("set_server_time", Long.toString(ts));
    }

    private JSONObject read() {
        return json(db.queryForObject("SELECT `user` FROM account WHERE uid=1", String.class));
    }

    private void seed(JSONObject save) {
        db.update("update account set `user`=? where uid=1", save.toJSONString());
    }

    private JSONObject call(String path, String body) throws Exception {
        byte[] response = mvc.perform(post(path).header("secret", "fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(json(body).toJSONString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return JSONObject.parseObject(response, JSONObject.class);
    }

    private void rank(int rarity) {
        for (Object obj : data.getJSONObject("detailInfo").getJSONObject("availCharInfo").getJSONArray("perAvailList")) {
            JSONObject group = (JSONObject) obj;
            group.put("totalPercent", group.getIntValue("rarityRank") == rarity ? 1 : 0);
        }
    }

    private void pool(String type, int count) {
        id = type + "_TEST";
        table = GachaPoolRulesTest.table(type);
        row = table.getJSONArray("gachaPoolClient").getJSONObject(0);
        row.put("gachaPoolId", id);
        row.put("openTime", NOW);
        row.put("endTime", NOW + 86400);
        data = GachaPoolRulesTest.data();
        data.getJSONObject("detailInfo").put("upCharInfo",
                json("{perCharList:[{rarityRank:5,charIdList:['char_21_e','char_22_f'],percent:0.5}]}"));
        if ("SINGLE".equals(type)) gacha.upCharInfoFor(data).getJSONObject(0).getJSONArray("charIdList").remove(1);
        if ("LIMITED".equals(type)) {
            data.getJSONObject("detailInfo").put("limitedChar", JSONArray.parseArray("['char_21_e']"));
            row.put("LMTGSID", "contract");
            row.put("limitParam", json("{hasFreeChar:true,limitedCharId:'char_21_e',freeCount:300}"));
            table.put("freeGacha", JSONArray.parseArray("[{poolId:'LIMITED_TEST',openTime:" + NOW
                    + ",endTime:" + (NOW + 7200) + ",freeCount:1}]"));
        }
        rank(5);
        JSONObject save = read();
        new GachaPoolRules(id, table, data).history(save).put("cnt", count);
        seed(save);
    }

    private JSONObject state(String type) {
        return read().getJSONObject("gacha").getJSONObject(type).getJSONObject(id);
    }

    private JSONObject draw(int useTkt) throws Exception {
        return call("/gacha/advancedGacha", "{poolId:'" + id + "',useTkt:" + useTkt + "}");
    }

    private JSONObject ten() throws Exception {
        return call("/gacha/tenAdvancedGacha", "{poolId:'" + id + "',useTkt:2,itemList:[{id:'7004',count:1}]}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"DOUBLE", "CLASSIC_DOUBLE"})
    void nextSixAfter150And300AreDifferentAndEachGuaranteeIsUsedOnlyOnce(String type) throws Exception {
        pool(type, 149);
        assertEquals(0, draw(0).getIntValue("result"));
        assertEquals(150, state("double").getIntValue("showCnt"));
        assertNull(state("double").getString("firstEnsureCharId"));
        rank(2);
        assertEquals(2, draw(0).getJSONObject("charGet").getIntValue("rarity"));
        assertNull(state("double").getString("firstEnsureCharId"));
        rank(5);
        String first = draw(0).getJSONObject("charGet").getString("charId");
        assertTrue(Set.of("char_21_e", "char_22_f").contains(first));
        assertEquals(first, state("double").getString("firstEnsureCharId"));
        String other = "char_21_e".equals(first) ? "char_22_f" : "char_21_e";
        JSONObject save = read();
        JSONObject g = save.getJSONObject("gacha");
        g.getJSONObject("normal").getJSONObject(id).put("cnt", 300);
        g.getJSONObject("double").getJSONObject(id).put("hitCharId", other); // ordinary UP in between
        seed(save);
        assertEquals(other, draw(0).getJSONObject("charGet").getString("charId"));
        assertTrue(state("double").getBooleanValue("secondEnsureUsed"));
        assertEquals(301, state("double").getIntValue("showCnt"));
        assertEquals(301, state("normal").getIntValue("cnt"));
        assertNull(new GachaMilestones(read(), row, table, data, state("normal"), 1, false, NOW).onSix(new Random(2)));
        assertEquals(4, writes);
    }

    @Test
    void singleEnsureNeverRearmsAndOrdinaryHitResetsOnlyTheStreak() throws Exception {
        pool("SINGLE", 170);
        JSONObject user = read();
        user.getJSONObject("gacha").put("single", json("{SINGLE_TEST:{singleEnsureCnt:149}}"));
        GachaMilestones milestone = new GachaMilestones(user, row, table, data, state("normal"), 1, false, NOW);
        assertNull(milestone.onSix(new Random(1)));
        milestone.record(user, json("{rarity:5,charId:'char_21_e'}"));
        JSONObject node = user.getJSONObject("gacha").getJSONObject("single").getJSONObject(id);
        assertEquals(0, node.getIntValue("singleEnsureCnt"));
        node.put("singleEnsureCnt", 150);
        seed(user);
        assertEquals("char_21_e", draw(0).getJSONObject("charGet").getString("charId"));
        assertTrue(state("single").getBooleanValue("singleEnsureUse"));
        user = read();
        user.getJSONObject("gacha").getJSONObject("single").getJSONObject(id).put("singleEnsureCnt", 150);
        assertNull(new GachaMilestones(user, row, table, data, state("normal"), 1, false, NOW).onSix(new Random(2)));
    }

    @Test
    void freeLimitedDrawIsPerServiceDayAndTransactionallySaved() throws Exception {
        pool("LIMITED", 2);
        JSONObject before = read();
        rejectWrite = true;
        assertNotEquals(0, draw(3).getIntValue("result"));
        assertEquals(before, read());
        rejectWrite = false;
        assertEquals(0, draw(3).getIntValue("result"));
        assertNotEquals(0, draw(3).getIntValue("result"));
        time(NOW + 1);
        assertEquals(0, draw(3).getIntValue("result"));
        assertEquals(1, state("limit").getIntValue("freeUsed"));
        assertEquals(NOW + 1, state("limit").getLongValue("freeDayTs"));
        assertEquals(2, read().getJSONObject("inventory").getIntValue("contract"));
        assertEquals(6000, read().getJSONObject("status").getIntValue("diamondShard"));
        time(NOW);
        assertNotEquals(0, draw(3).getIntValue("result"));
        assertEquals(3, writes);
    }

    @Test
    void limitedBonusMidTenDoesNotConsumeAnExtraDrawOrResetPity() throws Exception {
        pool("LIMITED", 295);
        rank(2);
        JSONObject result = ten();
        assertEquals(10, result.getJSONArray("gachaResultList").size());
        assertEquals("char_21_e", result.getJSONObject("bonusCharGet").getString("charId"));
        assertEquals(305, state("limit").getIntValue("cnt"));
        assertTrue(state("limit").getBooleanValue("bonusGranted"));
        assertEquals(10, read().getJSONObject("exgachadata").getIntValue("LIM_" + id));
        assertEquals(10, read().getJSONObject("inventory").getIntValue("contract"));
        assertEquals(1, read().getJSONObject("inventory").getIntValue("p_char_21_e"));
        assertFalse(ten().containsKey("bonusCharGet"));
        assertEquals(20, read().getJSONObject("inventory").getIntValue("contract"));
        assertEquals(1, read().getJSONObject("inventory").getIntValue("p_char_21_e"));
        assertEquals(2, writes);
    }

    @Test
    void unsupportedFreeDrawAndInvalidOrExpiredConfigurationNeverWrite() throws Exception {
        pool("DOUBLE", 0);
        assertNotEquals(0, draw(3).getIntValue("result"));
        gacha.upCharInfoFor(data).getJSONObject(0).getJSONArray("charIdList").set(1, "char_21_e");
        assertNotEquals(0, draw(0).getIntValue("result"));
        pool("LIMITED", 0);
        time(NOW - 1);
        assertNotEquals(0, draw(0).getIntValue("result"));
        time(NOW + 7201);
        assertNotEquals(0, draw(3).getIntValue("result"));
        time(NOW + 86401);
        assertNotEquals(0, ten().getIntValue("result"));
        time(NOW);
        table.getJSONArray("freeGacha").getJSONObject(0).put("freeCount", 0);
        assertNotEquals(0, draw(3).getIntValue("result"));
        row.put("LMTGSID", "not_a_coin");
        assertNotEquals(0, draw(0).getIntValue("result"));
        pool("SPECIAL", 0);
        time(NOW - 1);
        assertNotEquals(0, call("/gacha/choosePoolUp", "{poolId:'SPECIAL_TEST',upChar:"
                + GachaPoolRulesTest.picks() + "}").getIntValue("result"));
        assertEquals(0, writes);
    }

    @Test
    void recruitmentProgressIsForActualCompletionNotReservationOrBoost() throws Exception {
        missions.put("missions", json("""
                {hire:{type:'DAILY',template:'NormalGacha',param:['0','-1','2']},
                 speed:{type:'DAILY',template:'BoostNormalGacha',param:['0','1']}}
                """));
        JSONObject user = read();
        user.getJSONObject("mission").getJSONObject("missions").put("DAILY", json("""
                {hire:{state:2,progress:[{value:0,target:2}]},speed:{state:2,progress:[{value:0,target:1}]}}
                """));
        seed(user);
        String body = "{slotId:0,duration:3600,tagList:[]}";
        assertNotNull(call("/gacha/normalGacha", body).getJSONObject("playerDataDelta"));
        assertNotEquals(0, call("/gacha/normalGacha", body).getIntValue("result"));
        assertNotEquals(0, call("/gacha/finishNormalGacha", body).getIntValue("result"));
        assertEquals(0, value(read(), "hire"));
        assertEquals(0, value(read(), "speed"));
        assertEquals(0, call("/gacha/boostNormalGacha", body).getIntValue("result"));
        assertEquals(0, value(read(), "hire"));
        assertEquals(1, value(read(), "speed"));
        assertEquals(0, call("/gacha/finishNormalGacha", body).getIntValue("result"));
        assertEquals(1, value(read(), "hire"));
        assertEquals(1, value(read(), "speed"));
        assertEquals(3, writes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EnemyKillInAnyStage", "StartInfoShare", "SendClue", "DeliveryOrder"})
    void activityBridgeRequiresVerifiedEventsAndPreservesExistingCounters(String template) {
        boolean allowed = "DeliveryOrder".equals(template);
        String params = switch (template) {
            case "EnemyKillInAnyStage" -> "[0,3,2]";
            case "SendClue" -> "[0,3]";
            default -> "[1,3]";
        };
        JSONObject event = json("""
                {basicInfo:{event:{type:'TEST',startTime:1,endTime:2100000000,rewardEndTime:2100000000,isReplicate:true}},
                 missionGroup:[{id:'event',type:'ACTIVITY',startTs:1,endTs:2100000000,missionIds:['a']}],
                 missionData:[{id:'a',type:'ACTIVITY',missionGroup:'event',
                               rewards:[{id:'credit',type:'MATERIAL',count:1}]}]}
                """);
        JSONObject rule = event.getJSONArray("missionData").getJSONObject(0);
        rule.put("template", template);
        rule.put("param", JSONArray.parseArray(params));
        swap(activity.class, "ACTIVITY_TABLE", event);
        JSONObject user = read();
        MissionHelper.resetPeriodicalMissions(user);
        JSONObject groups = user.getJSONObject("mission").getJSONObject("missions");
        groups.put("ACTIVITY", json("{a:{state:2,progress:[{value:1,target:3}]}}"));
        for (String type : new String[]{"DAILY", "WEEKLY"}) {
            String id = type.toLowerCase(java.util.Locale.ROOT);
            JSONObject def = json("{type:'" + type + "',template:'" + template + "',param:" + params + "}");
            missions.getJSONObject("missions").put(id, def);
            groups.put(type, json("{" + id + ":{state:2,progress:[{value:0,target:3}]}}"));
        }
        JSONArray touched = MissionHelper.addProgress(user, template, 2);
        assertEquals(2, value(user, "daily"));
        assertEquals(2, value(user, "weekly"));
        assertEquals(allowed ? 3 : 1, value(user, "a"));
        assertEquals(allowed, touched.contains("a"));
    }

    private static int value(JSONObject user, String id) {
        return MissionHelper.nodeOf(user, id).getJSONArray("progress").getJSONObject(0).getIntValue("value");
    }

    private JSONObject rotatingDay() {
        missions.putAll(json("""
                {dailyMissionPeriodInfo:[{startTime:1,endTime:-1,periodList:[
                 {period:[1,2,3,4,5],missionGroupId:'week',rewardGroupId:'a'},
                 {period:[6,7],missionGroupId:'holiday',rewardGroupId:'b'}]}],
                 missionGroups:{week:{type:'DAILY',missionIds:['one','two']},
                                holiday:{type:'DAILY',missionIds:['recruit']}},
                 missions:{
                  one:{type:'DAILY',missionGroup:'week',periodicalPoint:10,template:'CompleteStageAnyType',
                       param:['0','1'],rewards:[{type:'MATERIAL',id:'token',count:1}]},
                  two:{type:'DAILY',missionGroup:'week',periodicalPoint:10,template:'CompleteStageAnyType',
                       preMissionIds:['one'],param:['0','2'],rewards:[{type:'MATERIAL',id:'token',count:2}]},
                  recruit:{type:'DAILY',missionGroup:'holiday',template:'NormalGacha',param:['0','-1','3']}},
                 periodicalRewards:{
                  weekday:{id:'weekday',type:'DAILY',groupId:'a',periodicalPointCost:10,
                           rewards:[{type:'MATERIAL',id:'box',count:1}]},
                  weekend:{id:'weekend',type:'DAILY',groupId:'b',periodicalPointCost:10,
                           rewards:[{type:'MATERIAL',id:'other',count:1}]}}}
                """));
        JSONObject user = read();
        MissionHelper.addProgress(user, "CompleteStageAnyType", 2);
        return user;
    }

    @Test
    void unclaimedMilestonesAccumulateButCannotBeClaimedBeforeTheirParent() throws Exception {
        JSONObject user = rotatingDay();
        assertEquals(2, value(user, "two"));
        assertEquals(1, MissionHelper.stateOf(user, "two"));
        seed(user);
        assertNotEquals(0, call("/mission/confirmMission", "{missionId:'two'}").getIntValue("result"));
        assertEquals(0, writes);
        assertEquals(0, call("/mission/confirmMission", "{missionId:'one'}").getIntValue("result"));
        assertEquals(2, value(read(), "two"));
        assertEquals(2, MissionHelper.stateOf(read(), "two"));
        assertNotEquals(0, call("/mission/confirmMission", "{missionId:'one'}").getIntValue("result"));
        assertEquals(0, call("/mission/confirmMission", "{missionId:'two'}").getIntValue("result"));
        assertEquals(3, read().getJSONObject("inventory").getIntValue("token"));
        assertEquals(20, read().getJSONObject("mission").getJSONObject("missionRewards").getIntValue("dailyPoint"));
        assertEquals(2, writes);
    }

    @Test
    void bulkClaimsCanAdvanceAChainAndAllEffectsRollBackTogether() throws Exception {
        JSONObject user = rotatingDay();
        seed(user);
        rejectWrite = true;
        assertNotEquals(0, call("/mission/autoConfirmMissions", "{type:'DAILY'}").getIntValue("result"));
        assertEquals(json(user.toJSONString()), read());
        rejectWrite = false;
        assertEquals(0, call("/mission/autoConfirmMissions", "{type:'DAILY'}").getIntValue("result"));
        assertEquals(3, read().getJSONObject("inventory").getIntValue("token"));
        assertEquals(3, MissionHelper.stateOf(read(), "two"));
        assertEquals(2, writes);
    }

    @Test
    void staleLadderIsNotRedeemableAndRotationPrecedesTheFirstNewEvent() {
        JSONObject user = rotatingDay();
        JSONObject rewards = user.getJSONObject("mission").getJSONObject("missionRewards");
        rewards.put("dailyPoint", 20);
        assertTrue(MissionHelper.exchangePointRewards(user, "DAILY", JSONArray.parseArray("['weekend']")).isEmpty());
        assertEquals(1, MissionHelper.exchangePointRewards(user, "DAILY", JSONArray.parseArray("['weekday']")).size());
        assertEquals(1, user.getJSONObject("inventory").getIntValue("box"));
        assertEquals(NOW - 86399, MissionPeriods.dayAt(NOW));
        time(NOW + 1);
        MissionHelper.addProgress(user, "NormalGacha", 1);
        assertEquals(1, value(user, "recruit"));
        assertEquals(3, MissionHelper.nodeOf(user, "recruit").getJSONArray("progress").getJSONObject(0).getIntValue("target"));
        assertEquals(0, MissionHelper.stateOf(user, "one"));
        assertEquals(0, rewards.getIntValue("dailyPoint"));
        assertEquals(Set.of("weekend"), rewards.getJSONObject("rewards").getJSONObject("DAILY").keySet());
        assertFalse(MissionHelper.resetPeriodicalMissions(user));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{target:0,value:0}]", "[{target:2,value:1}]",
            "[{target:1,value:1},{target:3,value:2}]"})
    void invalidOrIncompleteProgressCannotClaim(String progress) throws Exception {
        JSONObject user = rotatingDay();
        MissionHelper.nodeOf(user, "one").put("progress", JSONArray.parseArray(progress));
        seed(user);
        assertNotEquals(0, call("/mission/confirmMission", "{missionId:'one'}").getIntValue("result"));
        assertEquals(0, writes);
    }

    @Test
    void weeklyScheduleRebuildsMissingNodesAndSelectsOnlyTheCurrentRewardGroupOnMonday() {
        long monday = Instant.parse("2026-12-13T20:00:00Z").getEpochSecond();
        missions.putAll(json("""
                {missionGroups:{wk:{type:'WEEKLY',startTs:1,endTs:-1,missionIds:['kill']}},
                 missions:{kill:{type:'WEEKLY',missionGroup:'wk',template:'EnemyKillInAnyStage',param:[0,20,2]}},
                 weeklyRewards:{old:{type:'WEEKLY',groupId:'past',beginTime:1,endTime:2},
                               current:{type:'WEEKLY',groupId:'active',beginTime:3,endTime:-1}}}
                """));
        JSONObject user = read();
        time(monday - 1);
        MissionHelper.addProgress(user, "EnemyKillInAnyStage", 8);
        assertEquals(8, value(user, "kill"));
        JSONObject root = user.getJSONObject("mission");
        assertEquals(monday - 604800, root.getLongValue("lastWeeklyReset"));
        assertEquals(Set.of("current"), root.getJSONObject("missionRewards")
                .getJSONObject("rewards").getJSONObject("WEEKLY").keySet());
        time(monday);
        MissionHelper.addProgress(user, "EnemyKillInAnyStage", 1);
        assertEquals(monday, root.getLongValue("lastWeeklyReset"));
        assertEquals(1, value(user, "kill"));
    }

    @Test
    void stageChoiceUsesMinimumRatingNotOccurrenceCountAndNormalClearsDoNotCountChallenge() {
        swap(ArknightsApplication.class, "stageTable", json("{m:{difficulty:'NORMAL'},x:{difficulty:'FOUR_STAR'}}"));
        missions.put("missions", json("""
                {main:{type:'MAIN',template:'CompleteMainStage',param:[1,'m']},
                 choice:{type:'MAIN',template:'CompleteAnyStage',param:[0,'m^n',3]},
                 challenge:{type:'GUIDE',template:'CompleteStage',param:[4,1]},
                 rated:{type:'GUIDE',template:'CompleteStage',param:[2,3,1]}}
                """));
        JSONObject user = read();
        MissionHelper.onStageCleared(user, "m", 8, 2, false, false);
        assertEquals(1, value(user, "main"));
        assertEquals(0, MissionHelper.stateOf(user, "choice"));
        assertEquals(0, MissionHelper.stateOf(user, "rated"));
        MissionHelper.onStageCleared(user, "m", 9, 3, false, false);
        assertEquals(1, value(user, "choice"));
        assertEquals(1, value(user, "rated"));
        assertEquals(1, MissionHelper.nodeOf(user, "choice").getJSONArray("progress").getJSONObject(0).getIntValue("target"));
        MissionHelper.onStageCleared(user, "x", 1, 3, true, false);
        assertEquals(0, MissionHelper.stateOf(user, "challenge"));
        MissionHelper.onStageCleared(user, "x", 1, 3, false, false);
        assertEquals(1, value(user, "challenge"));
    }

    @Test
    void stageSettlementWithAnOldSaveWithoutMissionRootIsSafe() {
        JSONObject user = new JSONObject();
        assertDoesNotThrow(() -> MissionHelper.onStageCleared(user, "stage", 1, 3));
        assertNull(MissionHelper.missionsOfType(user, "SUB", false));
        missions.getJSONObject("missions").put("sub_1", json("{type:'SUB',missionGroup:'sub_g_1'}"));
        MissionHelper.syncSubMissions(user);
        assertEquals(2, MissionHelper.stateOf(user, "sub_1"));
    }
}
