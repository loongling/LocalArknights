package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import java.util.UUID;

/**
 * One open battle per account. All mutations are on a detached save; the caller
 * commits the reservation with the debit, or consumes it with all the rewards.
 * A failed/competing write must discard this copy, never just retry the write.
 */
final class QuestBattle {
    private QuestBattle() {}

    private static final String PENDING = "_localQuestBattle";

    record Start(JSONObject battle, boolean resumed, String abandonedStage, int abandonedCost) {}
    record Finish(String stageId, boolean practice, boolean assist, boolean replay,
                  int stars, int refunded, int spent, boolean firstClear,
                  boolean firstThreeStar, int completeTimes) {}

    static final class Rejected extends RuntimeException {
        Rejected(String message) { super(message); }
    }

    static void hideInternalState(JSONObject user) {
        user.remove(PENDING);
    }

    static Start begin(JSONObject user, JSONObject cfg, JSONObject body, long now) {
        String id = body.getString("stageId");
        JSONObject stages = user.getJSONObject("dungeon").getJSONObject("stages");
        JSONObject stage = id == null ? null : stages.getJSONObject(id);
        if (stage == null || cfg == null || cfg.getBooleanValue("isStoryOnly")) {
            throw new Rejected("关卡未解锁或不可战斗");
        }
        boolean practice = body.getIntValue("usePracticeTicket") == 1;
        boolean replay = body.getIntValue("isReplay") == 1;
        boolean assist = body.get("assistFriend") != null;
        long startTs = body.getLongValue("startTs");
        JSONObject old = user.getJSONObject(PENDING);
        // A retried request returns the original reservation without charging again.
        if (old != null && id.equals(old.getString("stageId"))
                && old.getLongValue("startTs") == startTs
                && old.getBooleanValue("practice") == practice
                && old.getBooleanValue("assist") == assist
                && old.getBooleanValue("replay") == replay) {
            return new Start(old, true, null, 0);
        }

        JSONObject status = user.getJSONObject("status");
        int ticketCost = cfg.containsKey("practiceTicketCost") ? cfg.getIntValue("practiceTicketCost") : 1;
        if (practice) {
            if (Boolean.FALSE.equals(cfg.getBoolean("canPractice")) || ticketCost < 0) {
                throw new Rejected("本关不支持演习");
            }
            if (status.getIntValue("practiceTicket") < ticketCost) {
                throw new Rejected("演习券不足");
            }
        }
        // A different start abandons the previous attempt as a failure. This and
        // the new reservation are committed together, or neither is committed.
        Finish abandoned = old == null ? null : finish(user, old.getString("battleId"), 1, now);
        int charged = practice ? 0 : Math.max(0, cfg.getIntValue("apCost"));
        if (charged > 0) {
            quest.settleNaturalAp(status, now);
            if (status.getIntValue("ap") < charged) {
                throw new Rejected("理智不足");
            }
            status.put("ap", status.getIntValue("ap") - charged);
        }
        if (practice) {
            status.put("practiceTicket", status.getIntValue("practiceTicket") - ticketCost);
        }
        int remaining = stage.containsKey("noCostCnt") ? stage.getIntValue("noCostCnt")
                : cfg.getIntValue("apProtectTimes");
        boolean protect = charged > 0 && remaining > 0;
        // Protection means a full failure refund, not a free successful clear.
        int refund = protect ? charged : Math.min(charged, Math.max(0, cfg.getIntValue("apFailReturn")));
        JSONObject pending = new JSONObject(true);
        pending.put("battleId", UUID.randomUUID().toString());
        pending.put("stageId", id);
        pending.put("startTs", startTs);
        pending.put("practice", practice);
        pending.put("assist", assist);
        pending.put("replay", replay);
        pending.put("charged", charged);
        pending.put("protected", protect);
        pending.put("refund", refund);
        user.put(PENDING, pending);
        if (protect) {
            stage.put("noCostCnt", remaining - 1);
        }
        stage.put("practiceTimes", practice ? 1 : 0);
        stage.put("startTimes", increment(stage.getIntValue("startTimes")));
        return new Start(pending, false,
                abandoned == null ? null : abandoned.stageId(), abandoned == null ? 0 : abandoned.spent());
    }

    static JSONObject reservation(JSONObject user, String battleId) {
        JSONObject pending = user.getJSONObject(PENDING);
        return pending != null && battleId != null && battleId.equals(pending.getString("battleId")) ? pending : null;
    }

    static Finish finish(JSONObject user, String battleId, int state, long now) {
        JSONObject pending = reservation(user, battleId);
        if (pending == null) {
            throw new Rejected("找不到待结算战斗，或该战斗已结算");
        }
        String id = pending.getString("stageId");
        JSONObject stage = user.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(id);
        if (stage == null) {
            throw new Rejected("关卡记录不存在");
        }
        boolean practice = pending.getBooleanValue("practice");
        if (!practice && (state < 1 || state > 4)) {
            throw new Rejected("无效的关卡结算状态");
        }
        int stars = practice ? 0 : Math.min(3, state);
        int charged = practice ? 0 : Math.max(0, pending.getIntValue("charged"));
        int refund = stars == 1 ? Math.min(charged, Math.max(0, pending.getIntValue("refund"))) : 0;
        if (!practice) {
            JSONObject status = user.getJSONObject("status");
            quest.settleNaturalAp(status, now);
            if (refund > 0) {
                status.put("ap", Math.addExact(status.getIntValue("ap"), refund));
            }
        }
        // Read the canonical pre-clear state BEFORE incrementing the count and
        // refreshing missions. An old non-zero count also proves ONCE was reached.
        int previous = stage.getIntValue("state");
        int count = Math.max(0, stage.getIntValue("completeTimes"));
        boolean firstClear = stars >= 2 && previous < 2 && count == 0;
        boolean firstThree = stars == 3 && previous < 3;
        if (stars >= 2) {
            count = increment(count);
            stage.put("state", Math.max(previous, stars));
            stage.put("completeTimes", count);
        }
        stage.put("practiceTimes", 0);
        user.remove(PENDING);
        return new Finish(id, practice, pending.getBooleanValue("assist"), pending.getBooleanValue("replay"),
                stars, refund, charged - refund, firstClear, firstThree, count);
    }

    private static int increment(int previous) {
        return previous == Integer.MAX_VALUE ? previous : Math.max(0, previous) + 1;
    }
}
