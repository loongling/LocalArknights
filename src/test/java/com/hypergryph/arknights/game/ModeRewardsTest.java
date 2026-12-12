package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.MissionHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Synthetic definitions and in-memory saves only. No network, live account or client. */
@Isolated
class ModeRewardsTest {
    private static final String UNLOCK = "/retro/unlockRetroBlock";
    private static final String TRAIL = "/retro/getRetroTrailReward";
    private static final String EXTRA = "/campaignV2/getExMissionReward";
    private static final String BREAK = "/campaignV2/getBreakReward";
    private static final String REQUEST = "{\"missionId\":\"first\"}";
    private final Deque<Runnable> restore = new ArrayDeque<>();
    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private boolean failWrite;
    private int writes;
    private final JdbcTemplate db = new JdbcTemplate(source) {
        @Override public int update(String sql, Object... args) {
            int count = super.update(sql, args);
            if (sql.startsWith("UPDATE")) {
                writes++;
                if (failWrite) return 0;
            }
            return count;
        }
    };
    private MockMvc mvc;
    private JSONObject table;
    private JSONObject campaigns;
    private JSONObject meta;
    private JSONObject save;
    private JSONArray rewards;

    private void swap(Class<?> type, String name, Object value) {
        Object before = ReflectionTestUtils.getField(type, name);
        restore.push(() -> ReflectionTestUtils.setField(type, name, before));
        ReflectionTestUtils.setField(type, name, value);
    }

    @BeforeEach
    void setup() {
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(16), ban INT, `user` TEXT)");
        swap(ArknightsApplication.class, "jdbcTemplate", db);
        swap(ArknightsApplication.class, "enableServer", true);
        swap(ArknightsApplication.class, "serverConfig", JSONObject.parseObject("""
                {"timer":{"set_server_time":"120"}}"""));
        table = JSONObject.parseObject("""
                {"retroUnlockCost":1, "initRetroCoin":2,
                 "retroActList":{"arc":{"retroId":"arc","startTime":100,"trailStartTime":120,"haveTrail":true}},
                 "zoneToRetro":{"zone":"arc","other":"elsewhere"},
                 "stageList":{"a":{"stageId":"a","zoneId":"zone","difficulty":"NORMAL"},
                   "hard":{"stageId":"hard","zoneId":"zone","difficulty":"FOUR_STAR",
                           "unlockCondition":[{"stageId":"a","completeState":"COMPLETE"}]},
                   "story":{"stageId":"story","zoneId":"zone","difficulty":"NORMAL","isStoryOnly":true},
                   "foreign":{"stageId":"foreign","zoneId":"other","difficulty":"NORMAL"}},
                 "stageValidInfo":{"a":{"startTs":10,"endTs":-1},"hard":{"startTs":120,"endTs":150},
                   "story":{"startTs":10,"endTs":-1},"foreign":{"startTs":10,"endTs":-1}},
                 "retroTrailList":{"arc":{"retroId":"arc","trailStartTime":120,"relatedChar":"char_17_x",
                    "fullPotentialItemId":"letter","stageList":["a","a","hard","foreign","story"],
                    "trailRewardList":[
                      {"trailRewardId":"operator","starCount":2,"rewardItem":{"type":"CHAR","id":"char_17_x","count":1}},
                      {"trailRewardId":"letter","starCount":3,"rewardItem":{"type":"VOUCHER_FULL_POTENTIAL","id":"letter","count":1}},
                      {"trailRewardId":"pack","starCount":3,"rewardItem":{"type":"UNI_COLLECTION","id":"bundle","count":1}},
                      {"trailRewardId":"chair","starCount":3,"rewardItem":{"type":"FURN","id":"chair","count":1}},
                      {"trailRewardId":"portrait","starCount":4,"rewardItem":{"type":"PLAYER_AVATAR","id":"avatar","count":1}},
                      {"trailRewardId":"skin","starCount":4,"rewardItem":{"type":"CHAR_SKIN","id":"dress","count":1}},
                      {"trailRewardId":"token1","starCount":4,"rewardItem":{"type":"ACTIVITY_POTENTIAL","id":"token","count":1}},
                      {"trailRewardId":"token2","starCount":4,"rewardItem":{"type":"ACTIVITY_POTENTIAL","id":"token","count":1}},
                      {"trailRewardId":"token3","starCount":4,"rewardItem":{"type":"ACTIVITY_POTENTIAL","id":"token","count":1}},
                      {"trailRewardId":"token4","starCount":4,"rewardItem":{"type":"ACTIVITY_POTENTIAL","id":"token","count":1}}]}}}
                """);
        rewards = table.getJSONObject("retroTrailList").getJSONObject("arc").getJSONArray("trailRewardList");
        swap(ArknightsApplication.class, "retroTable", table);
        swap(ArknightsApplication.class, "characterJson", JSONObject.parseObject("""
                {"char_17_x":{"maxPotentialLevel":2,"skills":[],"rarity":"TIER_5"}}"""));
        swap(ArknightsApplication.class, "charwordTable", new JSONObject());
        swap(ArknightsApplication.class, "uniequipTable", new JSONObject());
        meta = JSONObject.parseObject("""
                {"fullPotentialCharacters":{"char_17_x":{"itemId":"letter"}},
                 "activityPotentialCharacters":{"token":{"charId":"char_17_x"}},
                 "uniCollectionInfo":{"bundle":{"uniCollectionItemId":"bundle","uniqueItem":[
                   {"id":"desk","type":"FURN","count":2},{"id":"lamp","type":"FURN","count":1}]}}}
                """);
        swap(ModeRewards.class, "itemMeta", meta);
        swap(ModeRewards.class, "itemVersion", ArknightsApplication.lastReloadTs);
        campaigns = JSONObject.parseObject("""
                {"campaigns":{"active":{"stageId":"active","isSmallScale":0,"breakLadders":[
                  {"killCnt":100,"breakFeeAdd":20,"rewards":[{"type":"MATERIAL","id":"a","count":2},
                   {"type":"GOLD","id":"gold","count":11},{"type":"FURN","id":"plate","count":1}]},
                  {"killCnt":400,"breakFeeAdd":10,"rewards":[{"type":"DIAMOND_SHD","id":"s","count":5},
                   {"type":"CARD_EXP","id":"b","count":8},{"type":"LGG_SHD","id":"l","count":7},
                   {"type":"HGG_SHD","id":"h","count":6}]}]}},
                 "campaignRotateStageOpenTimes":[{"stageId":"active","groupId":"group","startTs":100,"endTs":150}],
                 "campaignMissions":{"first":{"id":"first","param":["200","100"],"breakFeeAdd":25},
                  "last":{"id":"last","param":["400","200"],"breakFeeAdd":25}}}
                """);
        swap(campaignV2.class, "CAMPAIGN_TABLE", campaigns);
        swap(campaignV2.class, "CAMPAIGN_TABLE_TS", ArknightsApplication.lastReloadTs);
        swap(MissionHelper.class, "TABLE", JSONObject.parseObject("{\"missions\":{},\"missionGroups\":{}}"));
        swap(MissionHelper.class, "OPEN_SERVER_V3_MISSIONS", JSONObject.parseObject("""
                {"all":{"id":"all","type":"GUIDE_V3","missionGroup":"group","openServerMissionType":"NORMAL",
                "jumpType":"CAMPAIGN_STAGE","description":"全部进度奖励"}}
                """));
        swap(activity.class, "ACTIVITY_TABLE", new JSONObject());
        swap(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        for (String name : new String[]{"activityIndex","SUB_GROUPS","PRE_DEPENDENTS","GROUP_DEPENDENTS"}) {
            swap(MissionHelper.class, name, null);
        }
        save = JSONObject.parseObject("""
                {"status":{"level":1,"hggShard":2,"lggShard":1,"diamondShard":30,"gold":17},
                 "mission":{"missions":{"GUIDE_V3":{"all":{"state":2,"progress":[{"target":1,"value":0}]}}}},
                 "retro":{"coin":2,"block":{"arc":{"locked":0,"open":1}},"trail":{}},
                 "dungeon":{"stages":{"a":{"state":3},"hard":{"state":3},"foreign":{"state":3},
                    "story":{"state":3},"active":{"state":2}}},
                 "building":{"furniture":{"desk":{"count":1,"inUse":1},"lamp":1}},
                 "campaignsV2":{"campaignTotalFee":1200,"campaignCurrentFee":70,
                   "open":{"rotate":"active","rGroup":"group","training":["past"],"permanent":["fixed"]},
                   "instances":{"active":{"maxKills":200,"rewardStatus":[0,0]},"past":{"maxKills":400},"fixed":{"maxKills":400}},
                   "missions":{"first":0,"last":0}}}
                """);
        db.update("INSERT INTO account VALUES(1,'fixture',0,?)", save.toJSONString());
        mvc = MockMvcBuilders.standaloneSetup(new retro(), new campaignV2()).build();
    }

    @AfterEach
    void cleanup() {
        while (!restore.isEmpty()) restore.pop().run();
        source.destroy();
    }

    private void fixture() {
        db.update("update account set `user` = ? where uid=1",save.toJSONString());
    }

    private JSONObject read() {
        return JSONObject.parseObject(db.queryForObject("SELECT `user` FROM account WHERE uid=1", String.class));
    }

    private JSONObject call(String path, String body) throws Exception {
        String json = mvc.perform(post(path).header("secret","fixture").contentType("application/json").content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JSONObject.parseObject(json);
    }

    private JSONObject modified(JSONObject result) {
        assertEquals(0, result.getIntValue("result"), result::toJSONString);
        return result.getJSONObject("playerDataDelta").getJSONObject("modified");
    }

    private JSONObject claim(String id) throws Exception {
        return call(TRAIL, "{\"retroId\":\"arc\",\"rewardId\":\"" + id + "\"}");
    }

    private void denied(JSONObject result) {
        assertEquals(1, result.getInteger("result"), result::toJSONString);
        assertFalse(result.containsKey("items") && !result.getJSONArray("items").isEmpty());
    }

    private void time(long at) {
        ArknightsApplication.serverConfig.getJSONObject("timer").put("set_server_time", Long.toString(at));
    }

    @Test
    void unlockAndClaimRespectBothOpeningTimesAndCannotBeRepeated() throws Exception {
        String block = "{\"retroId\":\"arc\"}";
        save.getJSONObject("retro").getJSONObject("block").getJSONObject("arc").put("locked", 1);
        fixture();
        denied(claim("portrait"));
        denied(call(UNLOCK, "{\"retroId\":\"unknown\"}"));
        time(99);
        denied(call(UNLOCK,block));
        assertEquals(0,writes);
        time(100);
        assertEquals(1,modified(call(UNLOCK,block)).getJSONObject("retro").getIntValue("coin"));
        denied(call(UNLOCK,block));
        time(119);
        denied(claim("operator"));
        time(120);
        JSONObject patch = modified(claim("portrait"));
        assertEquals(120,patch.getJSONObject("avatar").getJSONObject("avatar_icon").getJSONObject("avatar").getIntValue("ts"));
        assertEquals(1,patch.getJSONObject("retro").getJSONObject("trail").getJSONObject("arc").getIntValue("portrait"));
        denied(claim("portrait"));
        denied(claim("other"));
        assertEquals(2,writes);
        assertEquals(1,read().getJSONObject("retro").getIntValue("coin"));
    }

    @Test
    void onlyListedClearsCountAndChallengeNeedsItsCompletedBase() throws Exception {
        JSONObject stages = save.getJSONObject("dungeon").getJSONObject("stages");
        stages.getJSONObject("a").put("state",1);
        fixture();
        denied(claim("operator"));
        stages.getJSONObject("a").put("state",2);
        fixture();
        denied(claim("letter")); // failed challenge prerequisites, duplicate, foreign and story each add zero
        JSONObject operator = claim("operator");
        assertEquals(17,operator.getJSONArray("items").getJSONObject(0).getJSONObject("charGet").getIntValue("charInstId"));
        JSONObject diff = modified(operator);
        assertEquals("char_17_x",diff.getJSONObject("troop").getJSONObject("chars").getJSONObject("17").getString("charId"));
        assertTrue(diff.containsKey("building"));
        assertTrue(diff.containsKey("dexNav"));
        save = read();
        save.getJSONObject("dungeon").getJSONObject("stages").getJSONObject("a").put("state",3);
        fixture();
        time(151);
        denied(claim("portrait"));
        assertEquals(1,modified(claim("letter")).getJSONObject("consumable")
                .getJSONObject("letter").getJSONObject("0").getIntValue("count"));
        time(150);
        assertEquals(150,modified(claim("skin")).getJSONObject("skin").getJSONObject("skinTs").getIntValue("dress"));
        rewards.getJSONObject(4).put("starCount",5);
        denied(claim("portrait")); // 3+1, not 3+3
        assertEquals(3,writes);
    }

    @Test
    void configurationErrorsAndRejectedSaveNeverConsumeRewards() throws Exception {
        JSONObject reward = rewards.getJSONObject(4);
        reward.put("starCount",0);
        denied(claim("portrait"));
        reward.put("starCount",4);
        JSONObject item = reward.getJSONObject("rewardItem");
        item.put("count",0);
        denied(claim("portrait"));
        item.put("count",1);
        item.put("type","UNKNOWN");
        denied(claim("portrait"));
        assertEquals(0,writes);
        item.put("type","PLAYER_AVATAR");
        failWrite = true;
        denied(claim("portrait"));
        assertEquals(save,read());
        failWrite = false;
        modified(claim("portrait"));
        denied(claim("portrait"));
        assertEquals(2,writes);
    }

    @Test
    void furniturePackageFillsOnlyMissingQuantitiesAndRejectsCompleteOrInvalidPackages() throws Exception {
        JSONArray entries = meta.getJSONObject("uniCollectionInfo").getJSONObject("bundle").getJSONArray("uniqueItem");
        entries.getJSONObject(1).put("type","UNKNOWN");
        denied(claim("pack"));
        assertEquals(save,read()); // first item was valid but the whole set rolled back
        entries.getJSONObject(1).put("type","FURN");
        JSONObject changed = modified(claim("pack")).getJSONObject("building");
        JSONObject desk = changed.getJSONObject("furniture").getJSONObject("desk");
        assertEquals(2,desk.getIntValue("count"));
        assertEquals(1,desk.getIntValue("inUse"));
        assertFalse(changed.getJSONObject("furniture").containsKey("lamp"));
        assertEquals(120,changed.getJSONObject("solution").getJSONObject("furnitureTs").getIntValue("desk"));
        assertEquals(1,modified(claim("chair")).getJSONObject("building").getJSONObject("furniture")
                .getJSONObject("chair").getIntValue("count"));
        save = read();
        save.getJSONObject("retro").getJSONObject("trail").getJSONObject("arc").remove("pack");
        fixture();
        denied(claim("pack"));
        assertEquals(2,writes);
    }

    @Test
    void activityPotentialUnlocksOnceThenRaisesOnlyThatOperatorWithoutExtraTokens() throws Exception {
        save.put("inventory",JSONObject.parseObject("{\"p_char_17_x\":3}"));
        fixture();
        modified(claim("token1"));
        denied(claim("token1"));
        modified(claim("token2"));
        modified(claim("token3"));
        denied(claim("token4"));
        modified(claim("letter")); // auto-open at full potential, no token consumption
        JSONObject persisted = read();
        assertEquals(2,persisted.getJSONObject("troop").getJSONObject("chars").getJSONObject("17").getIntValue("potentialRank"));
        assertEquals(3,persisted.getJSONObject("status").getIntValue("hggShard"));
        assertEquals(3,persisted.getJSONObject("inventory").getIntValue("p_char_17_x"));
        assertFalse(persisted.containsKey("consumable"));
        assertEquals(4,writes);
    }

    private JSONObject currentInstance() {
        return save.getJSONObject("campaignsV2").getJSONObject("instances").getJSONObject("active");
    }

    @Test
    void oneCommissionBestAtTheThresholdRaisesOnlyTheWeeklyLimit() throws Exception {
        currentInstance().put("maxKills",199);
        fixture();
        denied(call(EXTRA,"{\"missionId\":\"first\",\"maxKills\":400}"));
        denied(call(EXTRA,"{}"));
        denied(call(EXTRA,"{\"missionId\":\"unknown\"}"));
        currentInstance().put("maxKills",200);
        fixture();
        time(99);
        denied(call(EXTRA,REQUEST));
        time(100);
        JSONObject receipt = call(EXTRA,REQUEST);
        assertTrue(receipt.getJSONArray("items").isEmpty());
        JSONObject camp = modified(receipt).getJSONObject("campaignsV2");
        assertEquals(1225,camp.getIntValue("campaignTotalFee"));
        assertEquals(70,camp.getIntValue("campaignCurrentFee"));
        assertEquals(1,camp.getJSONObject("missions").getIntValue("first"));
        assertEquals(save.getJSONObject("status"),read().getJSONObject("status"));
        denied(call(EXTRA,REQUEST));
        denied(call(EXTRA,"{\"missionId\":\"last\"}"));
        assertEquals(1,writes);
        save = read();
        currentInstance().put("maxKills",400);
        fixture();
        time(151);
        denied(call(EXTRA,"{\"missionId\":\"last\"}"));
        time(150);
        modified(call(EXTRA,"{\"missionId\":\"last\"}"));
        assertEquals(1250,read().getJSONObject("campaignsV2").getIntValue("campaignTotalFee"));
    }

    @Test
    void unverifiedRotationBadDefinitionOverflowAndFailedWriteDoNotMarkMissions() throws Exception {
        JSONObject open = save.getJSONObject("campaignsV2").getJSONObject("open");
        open.put("rGroup","bad");
        fixture();
        denied(call(EXTRA,REQUEST));
        open.put("rGroup","group");
        save.getJSONObject("campaignsV2").put("campaignTotalFee",Integer.MAX_VALUE);
        fixture();
        denied(call(EXTRA,REQUEST));
        save.getJSONObject("campaignsV2").remove("campaignTotalFee");
        fixture();
        JSONObject def = campaigns.getJSONObject("campaignMissions").getJSONObject("first");
        def.getJSONArray("param").set(0,"broken");
        denied(call(EXTRA,REQUEST));
        def.getJSONArray("param").set(0,"200");
        assertEquals(0,writes);
        failWrite = true;
        denied(call(EXTRA,REQUEST));
        assertEquals(save,read());
        failWrite = false;
        modified(call(EXTRA,REQUEST));
        assertEquals(1225,read().getJSONObject("campaignsV2").getIntValue("campaignTotalFee"));
    }

    @Test
    void onlyRealLaddersCanAwardAndAllLaddersAreRequiredForGuideCompletion() throws Exception {
        String both = "{\"stageId\":\"active\",\"indexList\":[0,0,1]}";
        denied(call(BREAK,"{\"stageId\":\"active\",\"indexList\":[0,9]}"));
        assertEquals(save,read());
        JSONObject first = call(BREAK,both);
        JSONObject patch = modified(first);
        assertEquals(3,first.getJSONArray("items").size());
        assertEquals(28,patch.getJSONObject("status").getIntValue("gold"));
        assertEquals(2,patch.getJSONObject("inventory").getIntValue("a"));
        assertEquals(1,patch.getJSONObject("building").getJSONObject("furniture").getJSONObject("plate").getIntValue("count"));
        save = read();
        assertEquals(0,currentInstance().getIntValue("breakReward"));
        assertEquals(0,guideValue(save));
        denied(call(BREAK,both));
        assertEquals(1,writes);
        currentInstance().put("maxKills",400);
        fixture();
        JSONObject second = call(BREAK,both);
        assertEquals(4,second.getJSONArray("items").size());
        assertEquals(35,modified(second).getJSONObject("status").getIntValue("diamondShard"));
        save = read();
        assertEquals(1,currentInstance().getIntValue("breakReward"));
        assertEquals(1,guideValue(save));
        assertEquals(1,guideValue(modified(second)));
        assertEquals(1230,save.getJSONObject("campaignsV2").getIntValue("campaignTotalFee"));
        denied(call(BREAK,both));
        assertEquals(2,writes);
    }

    private static int guideValue(JSONObject data) {
        return data.getJSONObject("mission").getJSONObject("missions").getJSONObject("GUIDE_V3")
                .getJSONObject("all").getJSONArray("progress").getJSONObject(0).getIntValue("value");
    }

    @Test
    void incompleteOrUnsupportedLadderDoesNotCommitPartialGrants() throws Exception {
        String first = "{\"stageId\":\"active\",\"indexList\":[0]}";
        JSONArray ladder = campaigns.getJSONObject("campaigns").getJSONObject("active").getJSONArray("breakLadders");
        JSONArray entries = ladder.getJSONObject(0).getJSONArray("rewards");
        entries.getJSONObject(2).put("type","UNKNOWN");
        denied(call(BREAK,first));
        entries.getJSONObject(2).put("type","FURN");
        save.getJSONObject("status").put("gold",Integer.MAX_VALUE);
        fixture();
        denied(call(BREAK,first));
        assertEquals(save,read());
        ladder.set(0,null);
        denied(call(BREAK,first));
        assertEquals(0,writes);
    }

    @Test
    void legacyMissingFlagsCannotRaiseAnAlreadyCompleteCap() throws Exception {
        JSONObject camp = save.getJSONObject("campaignsV2");
        camp.remove("missions");
        camp.put("campaignTotalFee",1280); // 1200 + 20 + 10 + 25 + 25
        fixture();
        denied(call(EXTRA,REQUEST));
        assertEquals(0,writes);
        assertEquals(save,read());
    }

    @Test
    void concurrentClaimsReadSameSnapshotButExactlyOneWins() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        JdbcTemplate race = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", "")) {
            @Override public <T> List<T> query(String sql, Object[] args, RowMapper<T> mapper) {
                List<T> rows = super.query(sql,args,mapper);
                if (sql.startsWith("SELECT * FROM account WHERE secret")) {
                    try { barrier.await(5, TimeUnit.SECONDS); }
                    catch (Exception e) { throw new AssertionError(e); }
                }
                return rows;
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            race.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(16), ban INT, `user` TEXT)");
            race.update("INSERT INTO account VALUES(1,'fixture',0,?)",save.toJSONString());
            swap(ArknightsApplication.class,"jdbcTemplate",race);
            var a = pool.submit(() -> call(EXTRA,REQUEST));
            var b = pool.submit(() -> call(EXTRA,REQUEST));
            JSONObject first = a.get(10,TimeUnit.SECONDS);
            JSONObject second = b.get(10,TimeUnit.SECONDS);
            assertEquals(1,first.getIntValue("result")+second.getIntValue("result"));
            JSONObject saved = JSONObject.parseObject(race.queryForObject(
                    "SELECT `user` FROM account WHERE uid=1",String.class));
            JSONObject camp = saved.getJSONObject("campaignsV2");
            assertEquals(1225,camp.getIntValue("campaignTotalFee"));
            assertEquals(1,camp.getJSONObject("missions").getIntValue("first"));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));
            race.execute("SHUTDOWN");
        }
    }
}
