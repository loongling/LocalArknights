package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.work.processArray;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@Isolated
class ActivityCountersTest {
    private final JSONObject oldStages = ArknightsApplication.stageTable;
    private final JSONObject oldSupply = ArknightsApplication.apSupplies;
    private final JSONObject table = JSONObject.parseObject("""
            {basicInfo:{event:{type:'TEST',startTime:100,endTime:200,rewardEndTime:220,isReplicate:true}},
             missionGroup:[{id:'event',type:'ACTIVITY',startTs:100,endTs:220,missionIds:[]}],missionData:[]}
            """);
    private final JSONObject user = JSONObject.parseObject("""
            {inventory:{},consumable:{},dungeon:{stages:{main_A:{state:3,completeTimes:50}}}}
            """);

    @AfterEach
    void restore() {
        ArknightsApplication.stageTable = oldStages;
        ArknightsApplication.apSupplies = oldSupply;
    }

    private JSONObject add(String id, String template, String params) {
        JSONObject row = JSONObject.parseObject("""
                {type:'ACTIVITY',missionGroup:'event',countEndTs:150,rewards:[{id:'credit',type:'MATERIAL',count:1}]}
                """);
        row.put("id", id);
        row.put("template", template);
        row.put("param", JSONArray.parseArray(params));
        table.getJSONArray("missionData").add(row);
        table.getJSONArray("missionGroup").getJSONObject(0).getJSONArray("missionIds").add(id);
        return row;
    }

    private int value(String id) {
        return user.getJSONObject("mission").getJSONObject("missions").getJSONObject("ACTIVITY")
                .getJSONObject(id).getJSONArray("progress").getJSONObject(0).getIntValue("value");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "NormalGacha|[0,-1,3]|NormalGacha", "CostAp|[0,3]|CostAp", "GainIntimacy|[0,3]|GainIntimacy",
            "SendClue|[0,3]|SendClue", "StartInfoShare|[1,3]|StartInfoShare", "DeliveryOrder|[1,3]|DeliveryOrder",
            "EnemyKillInAnyStage|[0,3,2]|EnemyKillInAnyStage", "CompleteStageAnyType|[0,3,2]|CompleteStageAnyType",
            "CompleteStageOrCampaign|[0,3]|CompleteStageAnyType"
    })
    void eventWindowsSaturationGracePeriodAndNoDuplicateClaim(String template, String params, String event) {
        add("a", template, params);
        ActivityMissions index = new ActivityMissions(table, null);
        assertTrue(index.tracks("a"));
        index.count(user, 99, event, 3);
        assertNull(user.get("mission"));
        index.sync(user, 100, null, 0);
        assertEquals(0, value("a"));
        index.count(user, 100, event, 1);
        index.count(user, 100, "different", 1);
        index.count(user, 100, event, -1);
        index.count(user, 151, event, 1);
        assertEquals(1, value("a"));
        assertEquals(Set.of("a"), Set.copyOf(index.count(user, 150, event, Integer.MAX_VALUE)));
        assertEquals(3, value("a"));
        assertTrue(index.count(user, 150, event, 1).isEmpty());
        var claim = index.claim(user.toJSONString(), ActivityMissions.Scope.ONE, "a", "event", 220);
        assertEquals(1, claim.user().getJSONObject("inventory").getIntValue("credit"));
        assertThrows(IllegalArgumentException.class, () ->
                index.claim(claim.user().toJSONString(), ActivityMissions.Scope.ONE, "a", "event", 220));
        assertThrows(IllegalArgumentException.class, () ->
                index.claim(user.toJSONString(), ActivityMissions.Scope.ONE, "a", "event", 221));
    }

    @Test
    void paidMainHigherDifficultyExactChallengeAndOnlyMaterialDaily() {
        ArknightsApplication.stageTable = JSONObject.parseObject("""
                {main_A:{stageType:'MAIN',apCost:0,diffGroup:'NORMAL'},
                 tough_A:{stageType:'MAIN',apCost:7,diffGroup:'TOUGH'},
                 chips:{stageType:'DAILY',zoneId:'c'},supply:{stageType:'DAILY',zoneId:'m'}}
                """);
        add("paid", "CompleteMainStage", "[0,2,2]");
        add("map", "CompleteMainStage", "[1,'main_A',2]");
        add("specific", "CompleteStage", "[0,'main_A#f#',1]");
        add("daily", "CompleteDailyStage", "[1,'MATERIAL',1]");
        ActivityMissions index = new ActivityMissions(table, JSONObject.parseObject("{c:{type:'CHIP'},m:{type:'MATERIAL'}}"));
        index.sync(user, 101, "tough_A", 1);
        assertEquals(0, value("map"));
        index.sync(user, 101, "tough_A", 3);
        assertEquals(1, value("map"));
        index.sync(user, 101, "main_A", 3);
        assertEquals(1, value("paid"));
        assertEquals(0, value("specific"));
        index.sync(user, 101, "main_A#f#", 2);
        assertEquals(1, value("specific"));
        index.sync(user, 101, "chips", 2);
        assertEquals(0, value("daily"));
        index.sync(user, 101, "supply", 2);
        assertEquals(1, value("daily"));
    }

    @Test
    void supplyUsesConsumableBatchAndMissingRulesRejectTheClaim() {
        JSONObject def = add("supply", "CostAp", "[0,10]");
        def.put("rewards", JSONArray.parseArray("[{id:'fixture',type:'AP_SUPPLY',count:2}]"));
        ActivityMissions index = new ActivityMissions(table, null);
        index.count(user, 102, "CostAp", 10);
        ArknightsApplication.apSupplies = new JSONObject();
        assertThrows(IllegalArgumentException.class, () ->
                index.claim(user.toJSONString(), ActivityMissions.Scope.ALL, "event", null, 102));
        ArknightsApplication.apSupplies.put("fixture", JSONObject.parseObject("{hasTs:false}"));
        var claim = index.claim(user.toJSONString(), ActivityMissions.Scope.ALL, "event", null, 102);
        JSONObject delta = processArray.grantedApSupplies(claim.user(), claim.items());
        JSONObject stack = delta.getJSONObject("fixture");
        assertEquals(1, stack.size());
        JSONObject batch = stack.getJSONObject(stack.keySet().iterator().next());
        assertEquals(2, batch.getIntValue("count"));
        assertEquals(-1, batch.getLongValue("ts"));
        assertFalse(claim.user().getJSONObject("inventory").containsKey("fixture"));
    }

    @Test
    void noGuessingUnsupportedParametersOrEmptyRewards() {
        add("a", "NormalGacha", "[0,4,1]");
        add("b", "CostAp", "[0,4]").put("rewards", JSONArray.parseArray("[{type:'NONE'}]"));
        add("c", "CompleteStageAnyType", "[0,1,3]");
        add("d", "CompleteDailyStage", "[1,'CHIP',3]");
        ActivityMissions index = new ActivityMissions(table, null);
        for (String id : Set.of("a", "b", "c", "d")) assertFalse(index.tracks(id));
        index.sync(user, 100, null, 0);
        assertNull(user.get("mission"));
    }
}
