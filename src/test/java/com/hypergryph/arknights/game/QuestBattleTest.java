package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QuestBattleTest {
    private final JSONObject user = JSONObject.parseObject("""
            {"status":{"ap":20,"maxAp":30,"lastApAddTime":100,"practiceTicket":3},
             "dungeon":{"stages":{"a":{"stageId":"a","state":0,"startTimes":0,"completeTimes":0},
                                  "b":{"stageId":"b","state":0}}}}
            """);
    private final JSONObject cfg = JSONObject.parseObject("""
            {"apCost":8,"apFailReturn":6,"practiceTicketCost":3,"canPractice":true}
            """);
    private final JSONObject body = JSONObject.parseObject("""
            {"stageId":"a","startTs":7,"isReplay":1,"assistFriend":{}}
            """);
    private final JSONObject status = user.getJSONObject("status");
    private final JSONObject stage = user.getJSONObject("dungeon").getJSONObject("stages").getJSONObject("a");

    private String begin() {
        return QuestBattle.begin(user, cfg, body, 100).battle().getString("battleId");
    }

    @Test
    void protectedStartDebitsOnceAndFailedAttemptRefundsOnlyThatDebitEvenAfterReload() {
        stage.put("noCostCnt", 1);
        String id = begin();
        assertEquals(12, status.getIntValue("ap"));
        assertEquals(id, begin());
        assertEquals(1, stage.getIntValue("startTimes"));
        assertEquals(0, stage.getIntValue("noCostCnt"));
        JSONObject saved = JSONObject.parseObject(user.toJSONString());
        QuestBattle.hideInternalState(user);
        assertFalse(user.toJSONString().contains(id));
        QuestBattle.Finish result = QuestBattle.finish(saved, id, 1, 110);
        assertEquals(8, result.refunded());
        assertEquals(0, result.spent());
        assertEquals(20, saved.getJSONObject("status").getIntValue("ap"));
        assertFalse(result.firstClear());
        assertThrows(QuestBattle.Rejected.class, () -> QuestBattle.finish(saved, id, 1, 110));
        assertEquals(20, saved.getJSONObject("status").getIntValue("ap"));
    }

    @Test
    void protectedClearStillCostsApAndRefundDoesNotUseEditedConfig() {
        cfg.put("apProtectTimes", 1);
        String first = begin();
        QuestBattle.Finish clear = QuestBattle.finish(user, first, 2, 100);
        assertEquals(8, clear.spent());
        assertEquals(12, status.getIntValue("ap"));
        String second = begin();
        assertNotEquals(first, second);
        cfg.put("apFailReturn", 100);
        QuestBattle.Finish loss = QuestBattle.finish(user, second, 1, 100);
        assertEquals(6, loss.refunded());
        assertEquals(2, loss.spent());
        assertEquals(10, status.getIntValue("ap"));
        assertEquals(2, stage.getIntValue("state"));
        assertEquals(1, stage.getIntValue("completeTimes"));
    }

    @Test
    void practiceUsesConfiguredTicketsButCannotClearOrSpendAp() {
        stage.put("noCostCnt", 1);
        body.put("usePracticeTicket", 1);
        String id = begin();
        assertEquals(id, begin());
        QuestBattle.Finish result = QuestBattle.finish(user, id, 3, 200);
        assertTrue(result.practice());
        assertFalse(result.firstClear());
        assertFalse(result.firstThreeStar());
        assertEquals(0, result.spent());
        assertEquals(0, status.getIntValue("practiceTicket"));
        assertEquals(20, status.getIntValue("ap"));
        assertEquals(1, stage.getIntValue("noCostCnt"));
        assertEquals(0, stage.getIntValue("state"));
        assertEquals(0, stage.getIntValue("practiceTimes"));
        assertEquals(0, stage.getIntValue("completeTimes"));
        assertThrows(QuestBattle.Rejected.class, this::begin);
        cfg.put("canPractice", false);
        status.put("practiceTicket", 3);
        assertThrows(QuestBattle.Rejected.class, this::begin);
    }

    @Test
    void insufficientApAndUnknownOutcomeCannotBeSettledAsSuccess() {
        status.put("ap", 7);
        stage.put("noCostCnt", 1);
        assertThrows(QuestBattle.Rejected.class, this::begin);
        assertEquals(1, stage.getIntValue("noCostCnt"));
        assertEquals(0, stage.getIntValue("startTimes"));
        status.put("ap", 8);
        String id = begin();
        assertThrows(QuestBattle.Rejected.class, () -> QuestBattle.finish(user, id, 0, 200));
        assertThrows(QuestBattle.Rejected.class, () -> QuestBattle.finish(user, "other", 3, 200));
        assertEquals(0, stage.getIntValue("completeTimes"));
        assertTrue(QuestBattle.finish(user, id, 3, 201).firstThreeStar());
    }

    @Test
    void switchingToANewAttemptSettlesTheOldOneAsALossAndIsolatesMetadata() {
        String old = begin();
        JSONObject other = JSONObject.parseObject("{\"stageId\":\"b\",\"startTs\":8}");
        QuestBattle.Start next = QuestBattle.begin(user, cfg, other, 105);
        assertEquals("a", next.abandonedStage());
        assertEquals(2, next.abandonedCost());
        assertEquals(10, status.getIntValue("ap"));
        assertThrows(QuestBattle.Rejected.class, () -> QuestBattle.finish(user, old, 3, 110));
        QuestBattle.Finish current = QuestBattle.finish(user, next.battle().getString("battleId"), 3, 115);
        assertFalse(current.assist());
        assertFalse(current.replay());
        assertEquals("b", current.stageId());
        assertEquals(0, stage.getIntValue("state"));
    }

    @Test
    void refundedApNeverExceedsChargeAndNaturalRecoveryPreservesSeconds() {
        cfg.put("apFailReturn", 99);
        QuestBattle.Finish failed = QuestBattle.finish(user, begin(), 1, 500);
        assertEquals(8, failed.refunded());
        assertEquals(21, status.getIntValue("ap"));
        assertEquals(460, status.getLongValue("lastApAddTime"));
        cfg.put("apCost", 0);
        QuestBattle.Start free = QuestBattle.begin(user, cfg, body, 510);
        assertEquals(0, free.battle().getIntValue("refund"));
        assertEquals(0, QuestBattle.finish(user, free.battle().getString("battleId"), 1, 520).refunded());
        assertEquals(21, status.getIntValue("ap"));
    }
}
