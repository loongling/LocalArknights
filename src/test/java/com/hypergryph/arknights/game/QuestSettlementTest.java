package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.UserSnapshot;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.function.MissionHelper;
import com.hypergryph.arknights.core.pojo.Account;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic data only: exercise accounting, mission hooks and the save boundary in-process. */
class QuestSettlementTest {
    private static final String CONFIG = """
            {"server":{"enableServer":true},"battle":{"dropRate":1,"debug":false},
             "timer":{"set_server_time":"150"}}
            """;
    private static final String STAGES = """
            {"base":{"stageType":"ACTIVITY","zoneId":"rerun_zone","stageId":"base","apCost":5,
               "apFailReturn":4,"canPractice":true,"practiceTicketCost":1,
               "stageDropInfo":{"displayDetailRewards":[
                 {"dropType":"ONCE","type":"MATERIAL","id":"once","occPercent":"ALWAYS"},
                 {"dropType":"COMPLETE","type":"DIAMOND","id":"first_star","occPercent":"ALWAYS"},
                 {"dropType":"NORMAL","type":"ACTIVITY_ITEM","id":"original_coin_rep","occPercent":"ALWAYS"}
               ]}},
             "base#f#":{"stageType":"ACTIVITY","stageId":"base#f#",
               "unlockCondition":[{"stageId":"base","completeState":"COMPLETE"}]},
             "story":{"stageType":"MAIN","stageId":"story","isStoryOnly":true,"diamondOnceDrop":1}}
            """;
    private static final String EVENTS = """
            {"basicInfo":{"rerun":{"type":"TEST","startTime":100,"endTime":200,"isReplicate":true,"templateShopId":"repeatShop"},
                          "original":{"type":"TEST","startTime":1,"endTime":90}},
             "missionGroup":[{"id":"rerun","type":"ACTIVITY","missionIds":["wins","stars"]}],
             "missionData":[
                 {"id":"wins","type":"ACTIVITY","missionGroup":"rerun","template":"CompleteStageAct",
                  "param":["0","base","5","2"]},
                 {"id":"stars","type":"ACTIVITY","missionGroup":"rerun","template":"CompleteStageAct",
                  "param":["1","base","5","3"]}],
             "zoneToActivity":{"rerun_zone":"rerun"},
             "activityItems":{"rerun":["original_coin_rep"],"original":["original_coin"]}}
            """;
    private static final String SAVE = """
            {"status":{"ap":60,"maxAp":60,"lastApAddTime":150,"practiceTicket":1},
             "dungeon":{"stages":{"base":{"stageId":"base","state":0,"completeTimes":0},
                                   "story":{"stageId":"story","state":0}}},
             "inventory":{},"troop":{"chars":{}},"tshop":{"repeatShop":{"coin":0}},"activity":{"TEST":{"original":{"coin":7}}}}
            """;
    private final Deque<Runnable> restore = new ArrayDeque<>();
    private final quest controller = new quest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private JdbcTemplate db;

    private void replace(Class<?> type, String field, Object replacement) {
        Object before = ReflectionTestUtils.getField(type, field);
        restore.push(() -> ReflectionTestUtils.setField(type, field, before));
        ReflectionTestUtils.setField(type, field, replacement);
    }

    @BeforeEach
    void syntheticDatabase() {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(20), ban INT, `user` VARCHAR(100000))");
        db.update("INSERT INTO account VALUES(1,'fixture',0,?)", SAVE);
        replace(ArknightsApplication.class, "jdbcTemplate", db);
        replace(ArknightsApplication.class, "serverConfig", JSONObject.parseObject(CONFIG));
        replace(ArknightsApplication.class, "enableServer", true);
        replace(ArknightsApplication.class, "stageTable", JSONObject.parseObject(STAGES));
        replace(ArknightsApplication.class, "mainStage", JSONObject.parseObject("{\"story\":{\"next\":\"base\"}}"));
        replace(ArknightsApplication.class, "activityStage", new JSONObject());
        replace(ArknightsApplication.class, "retroTable", new JSONObject());
        replace(ArknightsApplication.class, "campaignStages", new JSONObject());
        replace(activity.class, "ACTIVITY_TABLE", JSONObject.parseObject(EVENTS));
        replace(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        replace(MissionHelper.class, "TABLE", JSONObject.parseObject("{\"missions\":{}}"));
        replace(MissionHelper.class, "OPEN_SERVER_V3_MISSIONS", new JSONObject());
        replace(MissionHelper.class, "activityIndex", null);
    }

    @AfterEach
    void restoreCaches() {
        while (!restore.isEmpty()) restore.pop().run();
        db.execute("SHUTDOWN");
    }

    private JSONObject current() {
        return JSONObject.parseObject(userDao.queryUserJsonByUid(1));
    }

    private String start(boolean practice) {
        JSONObject body = JSONObject.parseObject("{\"stageId\":\"base\",\"startTs\":1}");
        body.put("usePracticeTicket", practice ? 1 : 0);
        JSONObject result = controller.BattleStart("fixture", body, response, request);
        assertEquals(0, result.getIntValue("result"));
        assertNotNull(result.getString("battleId"));
        return result.getString("battleId");
    }

    private JSONObject settle(String id, int state) {
        Account original = userDao.queryAccountByUid(1).get(0);
        JSONObject user = JSONObject.parseObject(original.getUser());
        JSONObject outcome = new JSONObject(true);
        outcome.put("battleId", id);
        outcome.put("completeState", state);
        JSONObject result = controller.settleBattle(user, outcome, 150);
        assertTrue(UserSnapshot.trySave(original, user));
        return result;
    }

    private static JSONObject stage(JSONObject user) {
        return user.getJSONObject("dungeon").getJSONObject("stages").getJSONObject("base");
    }

    private static int progress(JSONObject user, String id) {
        return user.getJSONObject("mission").getJSONObject("missions").getJSONObject("ACTIVITY")
                .getJSONObject(id).getJSONArray("progress").getJSONObject(0).getIntValue("value");
    }

    @Test
    void onceThenFirstThreeThenRepeatedClearsUseCurrentStarsAndPersistExactlyOnce() {
        int[] stars = {2, 3, 3, 2};
        int[] expectedThree = {0, 1, 2, 2};
        for (int i = 0; i < stars.length; i++) {
            String id = start(false);
            assertEquals(id, start(false));
            JSONObject result = settle(id, stars[i]);
            JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            JSONObject user = current();
            assertEquals(i < 2 ? 1 : 0, result.getJSONArray("firstRewards").size());
            assertEquals(1, user.getJSONObject("inventory").getIntValue("once"));
            assertEquals(i == 0 ? 0 : 1, user.getJSONObject("status").getIntValue("androidDiamond"));
            assertEquals(i == 0 ? 2 : 3, stage(user).getIntValue("state"));
            assertEquals(i + 1, stage(user).getIntValue("completeTimes"));
            assertEquals(stage(user), stage(modified));
            assertEquals(i + 1, progress(modified, "wins"));
            assertEquals(expectedThree[i], progress(user, "stars"));
            assertEquals(i == 1, result.getJSONArray("unlockStages").contains("base#f#"));
            assertEquals(60 - 5 * (i + 1), user.getJSONObject("status").getIntValue("ap"));
            JSONObject event = user.getJSONObject("activity").getJSONObject("TEST");
            assertEquals(7, event.getJSONObject("original").getIntValue("coin"));
            assertEquals(event.getJSONObject("rerun").getIntValue("coin"),
                    modified.getJSONObject("activity").getJSONObject("TEST").getJSONObject("rerun").getIntValue("coin"));
            assertEquals(event.getJSONObject("rerun").getIntValue("coin"),
                    modified.getJSONObject("tshop").getJSONObject("repeatShop").getIntValue("coin"));
            assertEquals(user.getJSONObject("tshop"), modified.getJSONObject("tshop"));
            assertThrows(QuestBattle.Rejected.class, () -> settle(id, 3));
            assertEquals(user, current());
        }
        assertEquals(18, current().getJSONObject("activity").getJSONObject("TEST").getJSONObject("rerun").getIntValue("coin"));
    }

    @Test
    void immediateThreeStarGrantsBothGroupsAndStoryNeverOverwritesEarnedProgress() {
        JSONObject result = settle(start(false), 3);
        assertEquals(2, result.getJSONArray("firstRewards").size());
        JSONObject earned = stage(current());
        for (int n = 0; n < 2; n++) {
            JSONObject story = controller.finishStoryStage("fixture",
                    JSONObject.parseObject("{\"stageId\":\"story\"}"), response, request);
            assertEquals(0, story.getIntValue("result"));
            assertEquals(n == 0 ? 1 : 0, story.getJSONArray("rewards").size());
            assertEquals(earned, stage(current()));
            assertEquals(2, current().getJSONObject("status").getIntValue("androidDiamond"));
        }
    }

    @Test
    void practiceAndFailureDoNotGiveRewardsOrAdvanceStagesOrTasks() {
        JSONObject exercise = settle(start(true), 3);
        assertTrue(exercise.getJSONArray("firstRewards").isEmpty());
        assertEquals(60, current().getJSONObject("status").getIntValue("ap"));
        assertEquals(0, current().getJSONObject("status").getIntValue("practiceTicket"));
        JSONObject loss = settle(start(false), 1);
        assertEquals(4, loss.getIntValue("apFailReturn"));
        assertTrue(loss.getJSONArray("rewards").isEmpty());
        JSONObject user = current();
        assertEquals(59, user.getJSONObject("status").getIntValue("ap"));
        assertEquals(0, stage(user).getIntValue("state"));
        assertEquals(0, stage(user).getIntValue("completeTimes"));
        assertEquals(0, progress(user, "wins"));
        assertFalse(user.getJSONObject("inventory").containsKey("once"));
    }

    @Test
    void syncCommitsRepairsButDoesNotExposeOrLoseAnOpenBattle() {
        String id = start(false);
        Account before = userDao.queryAccountByUid(1).get(0);
        JSONObject sync = JSONObject.parseObject(before.getUser());
        sync.getJSONObject("status").put("lastRefreshTs", 151);
        assertTrue(account.persistSync(before, sync));
        assertFalse(sync.toJSONString().contains(id));
        assertTrue(current().toJSONString().contains(id));
        assertEquals(151, current().getJSONObject("status").getIntValue("lastRefreshTs"));
        assertFalse(account.persistSync(before, sync));
        assertEquals(0, settle(id, 3).getIntValue("result"));
        assertFalse(current().toJSONString().contains(id));
    }

    @Test
    void failedReplacementCannotLoseOriginalReservationOrLeaveAPartialRefund() {
        String id = start(false);
        JSONObject before = current();
        ArknightsApplication.stageTable.put("expensive", JSONObject.parseObject("{\"apCost\":999}"));
        before.getJSONObject("dungeon").getJSONObject("stages").put("expensive", new JSONObject());
        db.update("UPDATE account SET `user`=? WHERE uid=1", before.toJSONString());
        JSONObject body = JSONObject.parseObject("{\"stageId\":\"expensive\"}");
        JSONObject rejected = controller.BattleStart("fixture", body, response, request);
        assertNotEquals(0, rejected.getIntValue("result"));
        assertEquals(before, current());
        assertEquals(0, settle(id, 2).getIntValue("result"));
    }

    @Test
    void expiredTokenCannotAppearInReportedRewardsOrCreateAnEmptyWallet() {
        JSONObject rewards = JSONObject.parseObject("""
                {"firstRewards":[{"id":"original_coin_rep","type":"ACTIVITY_ITEM","count":3},
                                 {"id":"keep","type":"MATERIAL","count":1}]}
                """);
        JSONObject user = current();
        assertNull(quest.buildActivityRewardDelta(user, rewards, "rerun_zone", 205, activity::activityTable));
        assertEquals(1, rewards.getJSONArray("firstRewards").size());
        assertEquals("keep", rewards.getJSONArray("firstRewards").getJSONObject(0).getString("id"));
        assertFalse(user.getJSONObject("activity").getJSONObject("TEST").containsKey("rerun"));
    }
}
