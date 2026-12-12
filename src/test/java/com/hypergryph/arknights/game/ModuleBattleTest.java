package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.UserSnapshot;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.function.MissionHelper;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.game.ModuleBattle.Event;
import com.hypergryph.arknights.game.ModuleBattle.Member;
import com.hypergryph.arknights.game.ModuleBattle.Report;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static com.hypergryph.arknights.game.ModuleBattle.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic, complete reports only. No live client, replay, protocol or external game data. */
@Isolated
class ModuleBattleTest {
    private static final Member OWN = new Member(1, "own", false);
    private static final Member OTHER = new Member(2, "other", false);
    private static final Member SUPPORT = new Member(0, "support", true);
    private static final Event ENTER = new Event("own", DEPLOY, "own", 1);
    private static final Event CAST_TWO = new Event("own", CAST, "skchr_a", 2);
    private static final String SAVE = """
            {"status":{"ap":60,"maxAp":60,"lastApAddTime":150,"practiceTicket":3,"gold":120},
             "dungeon":{"stages":{"A":{"stageId":"A","state":3,"completeTimes":7}}},
             "mission":{"missions":{},"missionGroups":{}},"inventory":{"mat":4},"equipment":{"missions":{},"untouched":true},
             "troop":{"charGroup":{},"chars":{
                "1":{"charId":"own","level":50,"evolvePhase":2,"favorPoint":0,"equip":{"mod":{"locked":1,"level":1}}},
                "2":{"charId":"other","level":1,"evolvePhase":0}}}}
            """;
    private static final String MOD = """
            {"mod":{"uniEquipId":"mod","type":"ADVANCED","charId":"own","showEvolvePhase":"PHASE_2","showLevel":1,
                    "missionList":["m1","m2"],"hasUnlockMission":true,"unlockEvolvePhase":"PHASE_2","unlockLevel":50,
                    "unlockFavors":{"1":0},"itemCost":{"1":[{"id":"mat","type":"MATERIAL","count":2}]}}}
            """;

    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private final JdbcTemplate db = new JdbcTemplate(source);
    private final Deque<Runnable> restore = new ArrayDeque<>();
    private final quest controller = new quest();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private void replace(Class<?> type, String key, Object next) {
        Object prior = ReflectionTestUtils.getField(type, key);
        restore.push(() -> ReflectionTestUtils.setField(type, key, prior));
        ReflectionTestUtils.setField(type, key, next);
    }

    @BeforeEach void setup() {
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(20), ban INT, `user` VARCHAR(50000))");
        db.update("INSERT INTO account VALUES(1,'fixture',0,?)", SAVE);
        replace(ArknightsApplication.class, "jdbcTemplate", db);
        replace(ArknightsApplication.class, "enableServer", true);
        replace(ArknightsApplication.class, "serverConfig", JSONObject.parseObject("""
                {"server":{"enableServer":true},"battle":{"dropRate":1,"debug":false},"timer":{"set_server_time":"150"}}
                """));
        replace(ArknightsApplication.class, "stageTable", JSONObject.parseObject("""
                {"A":{"stageType":"MAIN","stageId":"A","zoneId":"demo","apCost":5,"canPractice":true,
                      "practiceTicketCost":1,"stageDropInfo":{"displayDetailRewards":[]}}}
                """));
        replace(ArknightsApplication.class, "mainStage", new JSONObject());
        replace(ArknightsApplication.class, "activityStage", new JSONObject());
        replace(ArknightsApplication.class, "retroTable", new JSONObject());
        replace(ArknightsApplication.class, "campaignStages", new JSONObject());
        replace(ArknightsApplication.class, "characterJson", JSONObject.parseObject("""
                {"own":{"profession":"WARRIOR","position":"MELEE","rarity":"TIER_5"},
                 "other":{"profession":"SNIPER","position":"RANGED","rarity":"TIER_3"},
                 "support":{"profession":"TANK","position":"MELEE","rarity":"TIER_4"}}
                """));
        replace(ArknightsApplication.class, "charPatchTable", new JSONObject());
        replace(ArknightsApplication.class, "uniequipTable", JSONObject.parseObject(MOD));
        replace(ArknightsApplication.class, "uniequipMissionTable", new JSONObject(true));
        rule("m1", "SkillCast", "own skchr_a 3 own");
        rule("m2", "SquadNum", "3 A own 1");
        replace(activity.class, "ACTIVITY_TABLE", new JSONObject());
        replace(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        replace(MissionHelper.class, "TABLE", JSONObject.parseObject("{\"missions\":{}}"));
        replace(MissionHelper.class, "OPEN_SERVER_V3_MISSIONS", new JSONObject());
        replace(MissionHelper.class, "activityIndex", null);
    }

    @AfterEach void cleanup() {
        while (!restore.isEmpty()) restore.pop().run();
        source.destroy();
    }

    private JSONObject rule(String id, String template, String params) {
        JSONObject row = new JSONObject(true);
        row.put("uniEquipMissionId", id);
        row.put("uniEquipId", "mod");
        row.put("template", "Equipment" + template);
        if (params.startsWith("3 A ")) row.put("jumpStageId", "A");
        JSONArray array = new JSONArray();
        array.addAll(List.of(params.split(" ")));
        row.put("paramList", array);
        ArknightsApplication.uniequipMissionTable.put(id, row);
        return row;
    }

    private static Account saved() { return userDao.queryAccountByUid(1).get(0); }
    private static JSONObject current() { return JSONObject.parseObject(saved().getUser()); }
    private static JSONObject records(JSONObject user) { return user.getJSONObject("equipment").getJSONObject("missions"); }
    private static int progress(JSONObject user, String key) {
        return records(user).getJSONObject(key).getJSONArray("progress").getJSONObject(0).getIntValue("value");
    }

    private String start(String extra) {
        JSONObject input = JSONObject.parseObject(extra);
        input.put("stageId", "A");
        input.putIfAbsent("startTs", 100);
        JSONObject result = controller.BattleStart("fixture", input, response, request);
        assertEquals(0, result.getIntValue("result"), result::toJSONString);
        assertFalse(result.toJSONString().contains("_moduleCredits"));
        return result.getString("battleId");
    }

    private static Report report(String id, int stars, Event... events) {
        return new Report(id, "A", stars, List.of(OWN, OTHER), List.of(events));
    }

    private static void seal(Report report) {
        Account before = saved();
        JSONObject state = JSONObject.parseObject(before.getUser());
        assertTrue(ModuleBattle.seal(state, report));
        assertFalse(ModuleBattle.seal(state, report), "a second producer cannot replace a sealed report");
        assertTrue(UserSnapshot.trySave(before, state));
    }

    private JSONObject settle(JSONObject state, String id, int stars) {
        // Deliberately misleading client statistics must not leak into the module ledger.
        JSONObject result = JSONObject.parseObject("""
                {"killCnt":123,"stageId":"B","equipment":{"missions":{"m1":{"state":3}}},
                 "_moduleCredits":{"stars":3},"battleData":{"stats":{"charList":{"1":{"deploy":1,"cast":999}}}}}
                """);
        result.put("battleId", id);
        result.put("completeState", stars);
        return controller.settleBattle(state, result, 150).getJSONObject("playerDataDelta").getJSONObject("modified");
    }

    private JSONObject finish(String id, int stars) {
        Account before = saved();
        JSONObject state = JSONObject.parseObject(before.getUser());
        JSONObject delta = settle(state, id, stars);
        assertTrue(UserSnapshot.trySave(before, state));
        return delta;
    }

    private int unlock() {
        return new charBuild().unlockEquipment("fixture", JSONObject.parseObject("{\"charInstId\":1,\"equipId\":\"mod\"}"),
                response, request).getIntValue("result");
    }

    @Test void authenticReportsAccumulateInTheSameSaveAsTheClearAndUseExistingUnlockGate() {
        String id = start("{}");
        seal(report(id, 2, ENTER, CAST_TWO));
        assertEquals(id, start("{}"));
        JSONObject sync = current();
        assertTrue(account.persistSync(saved(), sync));
        assertFalse(sync.toJSONString().contains("_moduleCredits"));
        JSONObject delta = finish(id, 2);
        assertEquals(2, progress(delta, "m1"));
        assertFalse(records(delta).containsKey("m2"), "historical best stars do not count");
        assertEquals(2, progress(current(), "m1"));
        assertEquals(1, unlock());
        assertEquals(4, current().getJSONObject("inventory").getIntValue("mat"));
        assertThrows(QuestBattle.Rejected.class, () -> finish(id, 2));
        String second = start("{}");
        seal(report(second, 3, ENTER, CAST_TWO));
        JSONObject changed = finish(second, 3);
        assertEquals(3, progress(changed, "m1"));
        assertEquals(1, progress(changed, "m2"));
        assertEquals(records(changed), records(current()));
        assertTrue(current().getJSONObject("equipment").getBooleanValue("untouched"));
        assertEquals(0, unlock());
        assertEquals(1, unlock());
        assertEquals(2, current().getJSONObject("inventory").getIntValue("mat"));
        String third = start("{}");
        seal(report(third, 3, ENTER, CAST_TWO));
        assertFalse(finish(third, 3).containsKey("equipment"));
    }

    @Test void noTrustedSourceMeansNoProgressAndNoNewLegacyLock() {
        String id = start("{\"squadId\":1,\"_moduleCredits\":{\"stars\":3},\"roster\":[\"own\"]}");
        assertFalse(finish(id, 3).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
        assertEquals(0, unlock());
    }

    @Test void reservationsRejectWrongIdentityModeStarAndIncompleteEvents() {
        String id = start("{}");
        JSONObject state = current();
        assertFalse(ModuleBattle.seal(state, report("other", 3, ENTER)));
        assertFalse(ModuleBattle.seal(state, new Report(id, "B", 3, List.of(OWN), List.of(ENTER))));
        assertFalse(ModuleBattle.seal(state, report(id, 1, ENTER)));
        assertFalse(ModuleBattle.seal(state, report(id, 3, CAST_TWO)));
        assertFalse(ModuleBattle.seal(state, report(id, 3, ENTER, ENTER)));
        assertFalse(ModuleBattle.seal(state, report(id, 3, ENTER, new Event("own", KILL, "token_a", 3))));
        assertFalse(ModuleBattle.seal(state, report(id, 3, ENTER, new Event("own", CAST, "skchr_a", -1))));
        assertFalse(ModuleBattle.seal(state, new Report(id, "A", 3, List.of(OWN, OWN), List.of(ENTER))));
        assertFalse(ModuleBattle.seal(state, new Report(id, "A", 3, List.of(SUPPORT), List.of())));
        assertFalse(ModuleBattle.seal(state, new Report(id, "A", 3, List.of(new Member(2, "own", false)), List.of(ENTER))));
        assertEquals(current(), state);
        seal(report(id, 3, ENTER, CAST_TWO));
        assertFalse(finish(id, 2).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
    }

    @Test void noCreditForLossPracticeReplayDebugOrAbandonedReservations() {
        String id = start("{}");
        seal(report(id, 3, ENTER, CAST_TWO));
        finish(id, 1);
        for (String key : List.of("usePracticeTicket", "isReplay")) {
            String skipped = start("{\"" + key + "\":1}");
            assertFalse(ModuleBattle.seal(current(), report(skipped, 3, ENTER, CAST_TWO)));
            finish(skipped, 3);
        }
        id = start("{}");
        seal(report(id, 3, ENTER, CAST_TWO));
        String next = start("{\"startTs\":200}");
        assertFalse(ModuleBattle.seal(current(), report(id, 3, ENTER, CAST_TWO)));
        seal(report(next, 3, ENTER, CAST_TWO));
        ArknightsApplication.serverConfig.getJSONObject("battle").put("debug", true);
        assertFalse(finish(next, 1).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
    }

    @Test void supportCountsTowardsLimitsButCannotCreditItsOwner() {
        String id = start("{\"assistFriend\":{}}");
        seal(new Report(id, "A", 3, List.of(OWN, OTHER, SUPPORT), List.of(ENTER)));
        assertFalse(finish(id, 3).containsKey("equipment"));
        id = start("{\"assistFriend\":{}}");
        seal(new Report(id, "A", 3, List.of(new Member(0, "own", true), OTHER), List.of(ENTER, CAST_TWO)));
        assertFalse(finish(id, 3).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
    }

    @Test void conflictDiscardsCreditAndRetryAwardsExactlyOnce() {
        String id = start("{}");
        seal(report(id, 3, ENTER, CAST_TWO));
        Account stale = saved();
        JSONObject draft = JSONObject.parseObject(stale.getUser());
        assertEquals(2, progress(settle(draft, id, 3), "m1"));
        JSONObject separate = JSONObject.parseObject(stale.getUser());
        separate.getJSONObject("inventory").put("gift", 1);
        assertTrue(UserSnapshot.trySave(stale, separate));
        assertFalse(UserSnapshot.trySave(stale, draft));
        assertTrue(records(current()).isEmpty());
        assertEquals(2, progress(finish(id, 3), "m1"));
        assertEquals(1, current().getJSONObject("inventory").getIntValue("gift"));
        assertThrows(QuestBattle.Rejected.class, () -> finish(id, 3));
        assertEquals(2, progress(current(), "m1"));
    }

    @Test void staleCatalogCannotStartTrackingHalfOfAnUnsupportedPair() {
        String id = start("{}");
        seal(report(id, 3, ENTER, CAST_TWO));
        rule("m2", "EventStageMore", "3 A own DEATHDETAIL,own,ELITE 1");
        assertFalse(finish(id, 3).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
        assertEquals(0, unlock());
    }

    @Test void noOverwriteOnClaimedMalformedOrIncompatibleSavedProgress() {
        for (String raw : List.of("{\"state\":3}", "{\"state\":2,\"progress\":[{\"target\":9,\"value\":0}]}",
                "{\"state\":2,\"progress\":[{\"target\":3,\"value\":1.5}]}", "{\"state\":2,\"progress\":[]}")) {
            String id = start("{}");
            Account original = saved();
            JSONObject data = JSONObject.parseObject(original.getUser());
            records(data).put("m1", JSONObject.parseObject(raw));
            assertTrue(UserSnapshot.trySave(original, data));
            seal(report(id, 2, ENTER, CAST_TWO));
            assertFalse(finish(id, 2).containsKey("equipment"));
            assertEquals(JSONObject.parseObject(raw), records(current()).getJSONObject("m1"));
        }
    }

    @Test void activeTemplateMustOwnTheSlotAndMatchTheRecordedForm() {
        String id = start("{}");
        Account original = saved();
        JSONObject data = JSONObject.parseObject(original.getUser());
        JSONObject op = data.getJSONObject("troop").getJSONObject("chars").getJSONObject("1");
        op.put("currentTmpl", "patch");
        op.put("tmpl", JSONObject.parseObject("""
                {"own":{"equip":{}},"patch":{"equip":{"mod":{"locked":1,"level":1}}}}
                """));
        ArknightsApplication.charPatchTable.put("patchChars", JSONObject.parseObject("{\"patch\":{\"profession\":\"MEDIC\"}}"));
        ArknightsApplication.uniequipTable.getJSONObject("mod").put("tmplId", "patch");
        rule("m1", "SkillCast", "patch skchr_a 3 patch");
        rule("m2", "SquadNum", "3 A patch 1");
        assertTrue(UserSnapshot.trySave(original, data));
        assertFalse(ModuleBattle.seal(current(), report(id, 3, ENTER, CAST_TWO)));
        seal(new Report(id, "A", 3, List.of(new Member(1, "patch", false)),
                List.of(new Event("patch", DEPLOY, "patch", 1), new Event("patch", CAST, "skchr_a", 2))));
        assertEquals(2, progress(finish(id, 3), "m1"));
        assertEquals(1, progress(current(), "m2"));
    }

    @Test void malformedOrMissingRuleCannotActivateTracking() {
        for (String spec : List.of("3 A own -1", "3 A own 3.5", "3 A own", "3 A other 1", "3 A own 1 junk")) {
            rule("m2", "SquadNum", spec);
            String id = start("{}");
            seal(report(id, 3, ENTER, CAST_TWO));
            assertFalse(finish(id, 3).containsKey("equipment"));
        }
        ArknightsApplication.uniequipMissionTable.remove("m2");
        String id = start("{}");
        seal(report(id, 3, ENTER, CAST_TWO));
        assertFalse(finish(id, 3).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
    }

    @Test void registeredMemberIsNotProofOfDeploymentAndStageMustMatchExactly() {
        String id = start("{}");
        seal(report(id, 3, new Event("other", DEPLOY, "other", 1)));
        assertFalse(finish(id, 3).containsKey("equipment"));
        rule("m2", "SquadNum", "3 B own 1").put("jumpStageId", "B");
        id = start("{}");
        seal(report(id, 3, ENTER));
        assertFalse(finish(id, 3).containsKey("equipment"));
        assertTrue(records(current()).isEmpty());
    }

    @Test void countSaturatesAndOldCriteriaCannotCarryOverToEditedRule() {
        String id = start("{}");
        seal(report(id, 2, ENTER, CAST_TWO));
        rule("m1", "SkillCast", "own skchr_new 3 own");
        assertFalse(finish(id, 2).containsKey("equipment"));
        rule("m1", "SkillCast", "own skchr_a 3 own");
        id = start("{}");
        seal(report(id, 2, ENTER, CAST_TWO, new Event("own", CAST, "skchr_a", Integer.MAX_VALUE)));
        assertEquals(3, progress(finish(id, 2), "m1"));
        id = start("{}");
        seal(report(id, 2, ENTER, CAST_TWO));
        assertFalse(finish(id, 2).containsKey("equipment"));
        assertEquals(3, progress(current(), "m1"));
    }

    private static List<Event> completeEvents() {
        return new ArrayList<>(List.of(ENTER, CAST_TWO, new Event("own", DEPLOY, "token_a", 2),
                new Event("own", CAST, "skcom_a[3]", 1), new Event("own", KILL, "own", 4), new Event("own", KILL, "token_a", 3),
                new Event("own", DAMAGE, "own", 13), new Event("own", DAMAGE, "token_a", 22),
                new Event("own", IMPAIRMENT, "4", 8), new Event("own", DAMAGE_TYPE, "5", 7),
                new Event("own", BURST, "4", 3)));
    }

    @ParameterizedTest(name = "{0}: expected {2}")
    @CsvSource(delimiter = '|', value = {
            "SkillCast|own skcom_a[3] 5 own|1", "SkillCast|own skchr_a 5 own|2", "SkillCastBattle|5 skchr_a;skchr_b 2 own|1",
            "CharKilled|own;token_a 30 own|7", "DamageTotalWithToken|own;token_a 50 own|35",
            "DamageTotal|own 100 0|13", "DamageTotal|own 100 4|8", "DamageTypeTotal|own 100 5|7",
            "ElementBurst|own 5 4|3", "DeployTotal|5 token_a own|2", "DeployStage|5 2 token_a own|1",
            "BattleCharKilled|5 own,token_a 7|1", "BattleCharDamage|5 own 12|1",
            "DeployCharOrder|5 1 own|1", "DeployCharAndKillCnt|5 2 own own 4|1",
            "SquadProStage|5 own 999,SNIPER|1", "SquadStarStage|5 own 999,3|1",
            "SquadPro|3 A own 1,SNIPER;1,MEDIC|1", "SquadStar|3 A own 13,3|1",
            "SquadPos|3 A own 1,RANGED|1", "SquadNum|3 A own 1|1", "SquadProEx|3 A own MEDIC;TANK|1",
            "SkillCastStage|3 A skchr_a;skchr_c 2 own|1", "CharKilledStage|3 A own;token_a 7 own|1",
            "SquadNoAnyDead|3 A own|1", "StageDeployCntAndSpec|3 A own 0|1", "DeployOneNoEvac|3 A own 1|1",
            "DamageStage|3 A own 13 0|1", "DamageStage|3 A own 8 4|1",
            "DamageTypeStage|3 A own 7 5|1", "ElementBurstStage|3 A own 3 4|1",
            "SkillCastStage|3 A skchr_wrong 1 own|0", "SquadProEx|3 A own SNIPER|0",
            "SquadPro|3 A own 0,SNIPER|0", "SquadPos|3 A own 1,MELEE|0",
            "SquadStar|3 A own 13,4|0", "DamageTotal|own 100 1|0", "BattleCharKilled|5 own 5|0",
            "DeployOneNoEvac|3 A own 1|0", "SquadNoAnyDead|3 A own|0", "DeployCharOrder|5 1 own|0"
    })
    void templateUsesOnlyItsOwnEvidence(String template, String params, int expected) {
        rule("m1", template, params);
        String id = start("{}");
        List<Event> events = completeEvents();
        if (template.equals("DeployCharAndKillCnt") || (expected == 0 && template.equals("DeployOneNoEvac"))) {
            events.add(new Event("own", RETREAT, "own", 1));
            events.add(ENTER);
        }
        if (expected == 0 && (template.equals("DeployCharOrder") || template.equals("SquadNoAnyDead"))) {
            events.add(0, new Event("other", DEPLOY, "other", 1));
            events.add(new Event("other", DEFEAT, "other", 1));
        }
        Report report = new Report(id, "A", 3, List.of(OWN, OTHER), events);
        events.clear();
        seal(report);
        finish(id, 3);
        if (expected == 0) assertFalse(records(current()).containsKey("m1"));
        else assertEquals(expected, progress(current(), "m1"));
    }
}
