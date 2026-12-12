package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import org.junit.jupiter.api.Test;

import static com.hypergryph.arknights.core.function.ActivityMissions.Scope.*;
import static org.junit.jupiter.api.Assertions.*;

/** Completely synthetic event definitions and saves; no external data, network or server. */
class ActivityMissionsTest {
    private final JSONObject table = JSONObject.parseObject("""
            {
              "basicInfo": {
                "old":{"type":"TEST","startTime":10,"endTime":50,"rewardEndTime":60},
                "repeat":{"type":"TEST","isReplicate":true,"startTime":100,"endTime":200,
                          "rewardEndTime":220,"templateShopId":"repeatShop"},
                "other":{"type":"TEST","startTime":100,"endTime":210,"rewardEndTime":230}
              },
              "activityItems":{"old":["old_coin"],"repeat":["old_coin_repeat"],"other":["other_coin"]},
              "activity":{"TEST":{"repeat":{"tokenItemId":"old_coin_repeat"}}},
              "zoneToActivity":{"oldZone":"old","repZone":"repeat","otherZone":"other"},
              "missionGroup":[
                {"id":"repeat","type":"ACTIVITY","startTs":100,"endTs":220,
                 "missionIds":["pass","star","challenge","count"],
                 "rewards":[{"type":"MATERIAL","id":"bonus","count":1}]},
                {"id":"other","type":"ACTIVITY","startTs":100,"endTs":230,"missionIds":["side"]}
              ],
              "missionData":[
                {"id":"pass","type":"ACTIVITY","missionGroup":"repeat","template":"CompleteStageAct",
                 "param":["1","old_map","1","2"],
                 "rewards":[{"type":"ACTIVITY_ITEM","id":"old_coin_repeat","count":7},
                            {"type":"FURN","id":"chair","count":1}]},
                {"id":"star","type":"ACTIVITY","missionGroup":"repeat","template":"CompleteStageAct",
                 "param":["1","old_map","1","3"],
                 "rewards":[{"type":"MATERIAL","id":"dust","count":1}]},
                {"id":"challenge","type":"ACTIVITY","missionGroup":"repeat","template":"CompleteStageAct",
                 "param":["1","old_map#f#","1","2"],
                 "rewards":[{"type":"ACTIVITY_ITEM","id":"old_coin_repeat","count":3}]},
                {"id":"count","type":"ACTIVITY","missionGroup":"repeat","template":"CompleteStageAct",
                 "param":["0","old_map^old_map^old_map#f#","3"],
                 "rewards":[{"type":"ACTIVITY_ITEM","id":"old_coin_repeat","count":4}]},
                {"id":"side","type":"ACTIVITY","missionGroup":"other","template":"CompleteAnyStage",
                 "param":["0","other_map","3"],
                 "rewards":[{"type":"ACTIVITY_ITEM","id":"other_coin","count":2}]}
              ]
            }
            """);
    private final ActivityMissions index = new ActivityMissions(table);
    private final JSONObject player = JSONObject.parseObject("""
            {"activity":{"TEST":{"old":{"coin":90}}},
             "dungeon":{"stages":{"old_map":{"state":3,"completeTimes":30},
                                   "other_map":{"state":3,"completeTimes":1}}}}
            """);

    private static JSONObject node(JSONObject user, String id) {
        return user.getJSONObject("mission").getJSONObject("missions").getJSONObject("ACTIVITY").getJSONObject(id);
    }

    private static int value(JSONObject user, String id) {
        return node(user, id).getJSONArray("progress").getJSONObject(0).getIntValue("value");
    }

    private static int balance(JSONObject user, String id) {
        return user.getJSONObject("activity").getJSONObject("TEST").getJSONObject(id).getIntValue("coin");
    }

    @Test
    void mapsExactItemsZonesAndSeparateInclusiveBattleAndRewardWindows() {
        String[] owner = {"TEST", "repeat"};
        assertArrayEquals(owner, ActivityLedger.resolve(table, "old_coin_repeat", "repZone", 100));
        assertArrayEquals(owner, ActivityLedger.resolve(table, "old_coin_repeat", null, 200));
        assertNull(ActivityLedger.resolve(table, "old_coin_repeat", "oldZone", 150));
        assertNull(ActivityLedger.resolve(table, "old_coin_repeat", null, 99));
        assertNull(ActivityLedger.resolve(table, "old_coin_repeat", null, 201));
        assertNull(ActivityLedger.resolve(table, "old_coin", null, 150));
        assertArrayEquals(owner, ActivityLedger.resolveShop(table, "old_coin_repeat", "repeatShop", 220));
        assertNull(ActivityLedger.resolveShop(table, "old_coin_repeat", "wrongShop", 220));
        assertNull(ActivityLedger.resolveReward(table, "old_coin_repeat", "repeat", 221));
        assertNull(ActivityLedger.resolveReward(table, "old_coin_repeat", "old", 150));
    }

    @Test
    void noPrefixFallbackAmbiguousItemOrBalanceOverflow() {
        assertNull(ActivityLedger.resolve(table, "repeat_token_not_configured", null, 150));
        table.getJSONObject("activityItems").getJSONArray("other").add("old_coin_repeat");
        assertNull(ActivityLedger.resolve(table, "old_coin_repeat", null, 150));
        String[] owner = ActivityLedger.resolve(table, "old_coin_repeat", "repZone", 150);
        assertTrue(ActivityLedger.credit(player, owner, Integer.MAX_VALUE));
        assertFalse(ActivityLedger.credit(player, owner, 1));
        assertFalse(ActivityLedger.credit(player, owner, -2));
        assertEquals(Integer.MAX_VALUE, balance(player, "repeat"));
        assertEquals(90, balance(player, "old"));
        table.getJSONObject("activityItems").getJSONArray("repeat").clear();
        assertNull(ActivityLedger.resolve(table, "old_coin_repeat", "repZone", 150));
    }

    @Test
    void syncRestoresOriginalButDoesNotInheritOldClearsForRepeat() {
        index.sync(player, 99, null, 0);
        assertNull(player.getJSONObject("mission"));
        index.sync(player, 100, null, 0);
        assertEquals(1, value(player, "side"));
        assertEquals(0, value(player, "pass"));
        assertEquals(0, value(player, "star"));
        assertEquals(0, value(player, "count"));
        assertEquals(3, node(player, "count").getJSONArray("progress").getJSONObject(0).getIntValue("target"));
        String initialized = player.toJSONString();
        index.sync(player, 101, null, 0);
        assertEquals(initialized, player.toJSONString());
    }

    @Test
    void initializationPreservesExistingWalletAndClaimedTaskWhileFillingOnlyMissingEntries() {
        table.getJSONObject("basicInfo").getJSONObject("repeat").put("type", "TYPE_ACT9D0");
        player.getJSONObject("activity").put("TYPE_ACT9D0", JSONObject.parseObject("""
                {"repeat":{"coin":42,"favorList":["fixture"],"news":{"seen":1}}}"""));
        index.sync(player, 101, null, 0);
        node(player, "star").put("state", 3);
        index.sync(player, 102, "old_map", 3);
        JSONObject state = player.getJSONObject("activity").getJSONObject("TYPE_ACT9D0").getJSONObject("repeat");
        assertEquals(42, state.getIntValue("coin"));
        assertEquals("fixture", state.getJSONArray("favorList").getString(0));
        assertEquals(1, state.getJSONObject("news").getIntValue("seen"));
        assertEquals(3, node(player, "star").getIntValue("state"));
        assertEquals(1, value(player, "count"));
    }

    @Test
    void exactStageIdsAndPerRunStarsPersistAcrossSyncAndRelogin() {
        index.sync(player, 100, "old_map", 2);
        assertEquals(1, value(player, "pass"));
        assertEquals(0, value(player, "star"));
        assertEquals(0, value(player, "challenge"));
        assertEquals(1, value(player, "count"));
        JSONObject reloaded = JSONObject.parseObject(player.toJSONString());
        index.sync(reloaded, 101, null, 0);
        index.sync(reloaded, 102, "old_map", 1);
        assertEquals(1, value(reloaded, "count"));
        index.sync(reloaded, 103, "old_map#f#", 3);
        assertEquals(1, value(reloaded, "challenge"));
        assertEquals(0, value(reloaded, "star"));
        assertEquals(2, value(reloaded, "count"));
        index.sync(reloaded, 104, "old_map", 3);
        assertEquals(1, value(reloaded, "star"));
        assertEquals(3, value(reloaded, "count"));
    }

    @Test
    void historyDeduplicatesOnlyIdenticalIds() {
        JSONObject stages = player.getJSONObject("dungeon").getJSONObject("stages");
        stages.put("old_map", JSONObject.parseObject("{\"state\":2,\"completeTimes\":1}"));
        assertEquals(1, MissionHelper.evaluateValue(player, index.mission("count")));
        assertEquals(0, MissionHelper.evaluateValue(player, index.mission("star")));
        assertEquals(0, MissionHelper.evaluateValue(player, index.mission("challenge")));
        stages.put("old_map#f#", JSONObject.parseObject("{\"state\":3,\"completeTimes\":1}"));
        assertEquals(2, MissionHelper.evaluateValue(player, index.mission("count")));
        assertEquals(1, MissionHelper.evaluateValue(player, index.mission("challenge")));
    }

    @Test
    void cutoffAndGracePeriodNeverGiveAdditionalBattleProgress() {
        index.mission("count").put("countEndTs", 150);
        index.sync(player, 150, "old_map", 2);
        index.sync(player, 151, "old_map", 2);
        index.sync(player, 201, "old_map", 3);
        assertEquals(1, value(player, "count"));
        assertEquals(0, value(player, "star"));
        assertNotNull(index.claim(player.toJSONString(), ONE, "pass", null, 220));
        assertThrows(IllegalArgumentException.class, () -> index.claim(player.toJSONString(), ONE, "pass", null, 221));
    }

    @Test
    void singleGrantIncludesFurnitureAndCoinAndIsIdempotentOnReload() {
        index.sync(player, 150, "old_map", 2);
        String save = player.toJSONString();
        assertThrows(IllegalArgumentException.class, () -> index.claim(save, ONE, "pass", "other", 151));
        assertThrows(IllegalArgumentException.class, () -> index.claim(save, ONE, "star", null, 151));
        ActivityMissions.Claim claim = index.claim(save, ONE, "pass", "repeat", 151);
        assertEquals(2, claim.items().size());
        JSONObject reloaded = JSONObject.parseObject(claim.user().toJSONString());
        index.sync(reloaded, 160, "old_map", 3);
        assertEquals(3, node(reloaded, "pass").getIntValue("state"));
        assertEquals(7, balance(reloaded, "repeat"));
        assertEquals(90, balance(reloaded, "old"));
        assertEquals(1, reloaded.getJSONObject("building").getJSONObject("furniture").getJSONObject("chair").getIntValue("count"));
        assertThrows(IllegalArgumentException.class, () -> index.claim(reloaded.toJSONString(), ONE, "pass", null, 161));
    }

    @Test
    void bulkTouchesOnlySelectedGroupThenAllowsItsBonusOnce() {
        index.sync(player, 150, "old_map", 3);
        index.sync(player, 151, "old_map#f#", 3);
        index.sync(player, 152, "old_map", 2);
        String save = player.toJSONString();
        assertThrows(IllegalArgumentException.class, () -> index.claim(save, ALL, "", null, 152));
        assertThrows(IllegalArgumentException.class, () -> index.claim(save, GROUP, "repeat", null, 152));
        ActivityMissions.Claim claim = index.claim(save, ALL, "repeat", null, 153);
        assertEquals(4, claim.claimed().size());
        assertEquals(14, balance(claim.user(), "repeat"));
        assertEquals(2, node(claim.user(), "side").getIntValue("state"));
        assertEquals(0, MissionHelper.groupClaimState(claim.user(), "repeat"));
        String updated = claim.user().toJSONString();
        assertThrows(IllegalArgumentException.class, () -> index.claim(updated, ALL, "repeat", null, 154));
        ActivityMissions.Claim bonus = index.claim(updated, GROUP, "repeat", null, 154);
        assertEquals(1, bonus.user().getJSONObject("inventory").getIntValue("bonus"));
        assertThrows(IllegalArgumentException.class, () -> index.claim(bonus.user().toJSONString(), GROUP, "repeat", null, 155));
        assertEquals(2, balance(index.claim(updated, ALL, "other", null, 154).user(), "other"));
    }

    @Test
    void failedRewardCannotReturnPartialSaveOrConsumeMission() {
        index.sync(player, 150, "old_map", 3);
        String save = player.toJSONString();
        JSONArray rewards = index.mission("star").getJSONArray("rewards");
        rewards.add(JSONObject.parseObject("{\"type\":\"ACTIVITY_ITEM\",\"id\":\"other_coin\",\"count\":4}"));
        assertThrows(IllegalArgumentException.class, () -> index.claim(save, ALL, "repeat", null, 151));
        assertEquals(2, node(player, "pass").getIntValue("state"));
        assertEquals(90, balance(player, "old"));
        rewards.remove(1);
        assertEquals(7, balance(index.claim(save, ALL, "repeat", null, 152).user(), "repeat"));
    }

    @Test
    void characterRewardUsesExistingGrantAndUpdatesRosterAndDex() {
        JSONObject chars = ArknightsApplication.characterJson;
        JSONObject words = ArknightsApplication.charwordTable;
        JSONObject equipment = ArknightsApplication.uniequipTable;
        try {
            ArknightsApplication.characterJson = JSONObject.parseObject("{\"char_9876_test\":{\"skills\":[]}}");
            ArknightsApplication.charwordTable = new JSONObject();
            ArknightsApplication.uniequipTable = new JSONObject();
            player.putAll(JSONObject.parseObject("""
                    {"troop":{"chars":{},"charGroup":{}},"building":{"chars":{}},"dexNav":{},"inventory":{},"status":{}}
                    """));
            index.mission("pass").getJSONArray("rewards").set(1,
                    JSONObject.parseObject("{\"type\":\"CHAR\",\"id\":\"char_9876_test\",\"count\":1}"));
            index.sync(player, 150, "old_map", 2);
            ActivityMissions.Claim claim = index.claim(player.toJSONString(), ONE, "pass", "repeat", 151);
            assertEquals(7, balance(claim.user(), "repeat"));
            assertEquals(1, claim.items().getJSONObject(1).getJSONObject("charGet").getIntValue("isNew"));
            assertTrue(claim.user().getJSONObject("troop").getJSONObject("chars").containsKey("9876"));
            assertTrue(claim.user().getJSONObject("dexNav").getJSONObject("character").containsKey("char_9876_test"));
        } finally {
            ArknightsApplication.characterJson = chars;
            ArknightsApplication.charwordTable = words;
            ArknightsApplication.uniequipTable = equipment;
        }
    }
}
