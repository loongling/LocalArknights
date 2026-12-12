package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class QuestProgressionTest {
    private final JSONObject user = JSONObject.parseObject("""
            {"status":{},"dungeon":{"stages":{"entry":{"state":1},"normal":{"state":2}}}}
            """);
    private final JSONObject table = JSONObject.parseObject("""
            {"entry":{"stageType":"MAIN"},
             "normal":{"stageType":"ACTIVITY","zoneId":"spring"},
             "next":{"stageType":"ACTIVITY","zoneId":"spring",
                     "unlockCondition":[{"stageId":"normal","completeState":"PASS"}]},
             "normal#f#":{"stageType":"ACTIVITY","zoneId":"spring",
                "unlockCondition":[{"stageId":"entry","completeState":"PASS"},
                                   {"stageId":"normal","completeState":"COMPLETE"}]},
             "main":{"stageType":"MAIN","unlockCondition":[{"stageId":"normal","completeState":"PASS"}]},
             "other":{"stageType":"DAILY","unlockCondition":[{"stageId":"entry","completeState":"PASS"}]}}
            """);
    private final JSONObject zones = JSONObject.parseObject("""
            {"zoneValidInfo":{"spring":{"startTs":10,"endTs":20}}}
            """);
    private final JSONObject stages = user.getJSONObject("dungeon").getJSONObject("stages");
    private final JSONArray unlocked = new JSONArray();
    private final JSONArray entries = new JSONArray();

    private QuestProgression rules(long now) {
        return new QuestProgression(user, table, zones, null, now, unlocked, entries);
    }

    @Test
    void manualAndScannedActivityRequireEveryExactPassAndCompleteCondition() {
        QuestProgression rules = rules(10);
        JSONObject chain = JSONObject.parseObject("""
                {"next":"next","sub":"normal#f#","hard":"normal#f#","star":"not_in_table"}
                """);
        assertEquals(1, rules.manual("normal", chain));
        assertTrue(stages.containsKey("next"));
        assertFalse(stages.containsKey("normal#f#"));
        stages.getJSONObject("normal").put("state", 3);
        assertEquals(0, rules.manual("normal", chain));
        assertEquals(0, rules.conditions(Set.of("ACTIVITY")));
        stages.getJSONObject("entry").put("state", 2);
        assertEquals(1, rules.conditions(Set.of("ACTIVITY")));
        assertTrue(stages.containsKey("normal#f#"));
        assertFalse(stages.containsKey("not_in_table"));
        assertFalse(stages.containsKey("main"));
        assertFalse(stages.containsKey("other"));
        assertEquals(2, unlocked.size());
        assertEquals(2, entries.size());
        assertEquals(0, rules.manual("normal", chain));
    }

    @Test
    void unopenedStaleChallengeIsNotPlayableAndUnknownRuleFailsClosed() {
        stages.put("normal#f#", JSONObject.parseObject("{\"state\":0}"));
        QuestProgression rules = rules(12);
        assertFalse(rules.canStart("normal#f#"));
        stages.getJSONObject("entry").put("state", 2);
        stages.getJSONObject("normal").put("state", 3);
        assertTrue(rules.canStart("normal#f#"));
        assertFalse(rules.meets(JSONArray.parseArray("[{\"stageId\":\"entry\",\"completeState\":\"UNKNOWN\"}]")));
        assertFalse(rules.meets(JSONArray.parseArray("[null]")));
        assertFalse(rules.meets(new JSONArray()));
        assertFalse(rules.canStart("missing"));
    }

    @Test
    void expiredAndFutureActivityNotAutoUnlockedUnlessPermanentBlockIsOwned() {
        assertEquals(0, rules(9).conditions(Set.of("ACTIVITY")));
        assertFalse(rules(21).canStart("normal"));
        assertEquals(0, rules(21).conditions(Set.of("ACTIVITY")));
        assertTrue(rules(20).canStart("normal"));
        JSONObject retro = JSONObject.parseObject("""
                {"stageList":{"next":{"zoneId":"past"}},"zoneToRetro":{"past":"owned"}}
                """);
        user.put("retro", JSONObject.parseObject("{\"block\":{\"owned\":{\"locked\":0}}}"));
        QuestProgression past = new QuestProgression(user, table, zones, retro, 21, unlocked, entries);
        assertEquals(1, past.conditions(Set.of("ACTIVITY")));
        assertTrue(past.canStart("next"));
    }

    @Test
    void chapterEntranceRespectsZonePredecessorAndOpenTimeWithoutFakeNextIds() {
        table.put("st_next", JSONObject.parseObject("""
                {"stageType":"MAIN","zoneId":"b","isStoryOnly":true,"unlockCondition":[]}
                """));
        zones.put("mainlineAdditionInfo", JSONObject.parseObject("""
                {"a":{"endStageId":"entry"},
                 "b":{"preposedZoneId":"a","startStageId":"st_next","zoneOpenTime":11}}
                """));
        assertEquals(0, rules(11).chapters());
        stages.getJSONObject("entry").put("state", 2);
        assertEquals(0, rules(10).chapters());
        assertEquals(1, rules(11).chapters());
        assertEquals(0, rules(12).chapters());
        assertEquals(0, rules(12).manual("entry", JSONObject.parseObject("{\"next\":\"st-next\"}")));
        assertFalse(stages.containsKey("st-next"));
        assertTrue(stages.containsKey("st_next"));
    }

    @Test
    void companionRepairUsesOnlyConfiguredVariantsNeverUpgradesTwoStarsToThree() {
        table.putAll(JSONObject.parseObject("""
                {"tough_11-01":{"stageType":"MAIN","diffGroup":"TOUGH"},
                 "main_11-01":{"stageType":"MAIN","diffGroup":"NORMAL"},
                 "easy_11-01":{"stageType":"MAIN","diffGroup":"EASY"},
                 "main_01-01":{"stageType":"MAIN","diffGroup":"NONE"}}
                """));
        stages.put("tough_11-01", JSONObject.parseObject("{\"state\":2}"));
        stages.put("main_01-01", JSONObject.parseObject("{\"state\":3}"));
        QuestProgression rules = rules(10);
        assertEquals(0, rules.companions("main_01-01"));
        assertFalse(stages.containsKey("easy_01-01"));
        assertEquals(2, rules.companions("tough_11-01"));
        assertEquals(2, stages.getJSONObject("main_11-01").getIntValue("state"));
        assertEquals(2, stages.getJSONObject("easy_11-01").getIntValue("state"));
        stages.getJSONObject("tough_11-01").put("state", 3);
        stages.getJSONObject("main_11-01").put("completeTimes", 8);
        assertEquals(2, rules.companions("tough_11-01"));
        assertEquals(8, stages.getJSONObject("main_11-01").getIntValue("completeTimes"));
        assertEquals(3, stages.getJSONObject("easy_11-01").getIntValue("state"));
        assertEquals(0, rules.companions("tough_11-01"));
    }
}
