package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.HashSet;
import java.util.Set;

/** Record restoration uses the permanent table's explicit stage list, never client totals. */
final class RetroProgress {
    private RetroProgress() {}

    private static JSONObject definition(JSONObject table, String name, String id) {
        JSONObject values = table == null ? null : table.getJSONObject(name);
        return values == null || id == null ? null : values.getJSONObject(id);
    }

    static boolean blockOpen(JSONObject table, String id, long now) {
        JSONObject act = definition(table, "retroActList", id);
        return act != null && id.equals(act.getString("retroId"))
                && act.getLongValue("startTime") > 0 && act.getLongValue("startTime") <= now;
    }

    static boolean canClaim(JSONObject table, String id, JSONObject trail, JSONObject block,
                            JSONObject dungeon, long needed, long now) {
        if (!blockOpen(table, id, now) || block == null || !Integer.valueOf(0).equals(block.getInteger("locked"))
                || block.getIntValue("open") != 1 || needed <= 0 || trail == null
                || !id.equals(trail.getString("retroId"))) return false;
        JSONObject act = definition(table, "retroActList", id);
        if (!act.getBooleanValue("haveTrail") || act.getLongValue("trailStartTime") <= 0
                || act.getLongValue("trailStartTime") > now || trail.getLongValue("trailStartTime") <= 0
                || trail.getLongValue("trailStartTime") > now) return false;

        JSONArray listed = trail.getJSONArray("stageList");
        JSONObject records = dungeon == null ? null : dungeon.getJSONObject("stages");
        JSONObject zones = table.getJSONObject("zoneToRetro");
        if (listed == null || records == null || zones == null) return false;
        Set<String> eligible = new HashSet<>();
        for (Object value : listed) {
            if (!(value instanceof String stageId)) continue;
            JSONObject stage = definition(table, "stageList", stageId);
            JSONObject period = definition(table, "stageValidInfo", stageId);
            if (stage == null || period == null || !stageId.equals(stage.getString("stageId"))
                    || !id.equals(zones.getString(stage.getString("zoneId"))) || stage.getBooleanValue("isStoryOnly")
                    || period.getLong("startTs") == null || period.getLongValue("startTs") > now
                    || period.getLong("endTs") == null
                    || period.getLongValue("endTs") != -1 && now > period.getLongValue("endTs")) continue;
            eligible.add(stageId);
        }
        // NORMAL contributes 2/3 on a clear; its separately recorded FOUR_STAR
        // challenge adds one, not three more. All 36 CN final thresholds match.
        int total = 0;
        for (String stageId : eligible) {
            JSONObject stage = definition(table, "stageList", stageId);
            int state = state(records, stageId);
            if ("NORMAL".equals(stage.getString("difficulty")) && state >= 2) {
                total += Math.min(state, 3);
            } else if ("FOUR_STAR".equals(stage.getString("difficulty")) && state >= 3
                    && baseComplete(stage, records, eligible)) {
                total++;
            }
        }
        return total >= needed;
    }

    private static int state(JSONObject records, String id) {
        JSONObject record = records.getJSONObject(id);
        if (record == null || record.containsKey("stageId") && !id.equals(record.getString("stageId"))) return 0;
        long value = record.getLongValue("state");
        return value >= 2 && value <= 4 ? (int) value : 0;
    }

    private static boolean baseComplete(JSONObject challenge, JSONObject records, Set<String> eligible) {
        JSONArray conditions = challenge.getJSONArray("unlockCondition");
        if (conditions == null) return false;
        for (int i = 0; i < conditions.size(); i++) {
            JSONObject condition = conditions.getJSONObject(i);
            if (condition == null || !"COMPLETE".equals(condition.getString("completeState"))) continue;
            String base = condition.getString("stageId");
            if (eligible.contains(base) && !challenge.getString("stageId").equals(base)
                    && state(records, base) >= 3) return true;
        }
        return false;
    }
}
