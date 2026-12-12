package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;

import static com.hypergryph.arknights.core.function.ActivityLedger.child;

/** Service-day boundaries, shared by missions and limited free draws. */
public final class MissionPeriods {
    private MissionPeriods() {}

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalTime RESET = LocalTime.of(4, 0);

    private static LocalDate date(long now) {
        var t = Instant.ofEpochSecond(now).atZone(ZONE);
        return t.toLocalTime().isBefore(RESET) ? t.toLocalDate().minusDays(1) : t.toLocalDate();
    }

    public static long dayAt(long now) {
        return date(now).atTime(RESET).atZone(ZONE).toEpochSecond();
    }

    static long weekAt(long now) {
        LocalDate d = date(now);
        return d.minusDays(d.getDayOfWeek().getValue() - 1).atTime(RESET).atZone(ZONE).toEpochSecond();
    }

    static boolean periodic(String type) {
        return "DAILY".equals(type) || "WEEKLY".equals(type);
    }

    static boolean inTime(JSONObject row, long now) {
        long end = row.getLongValue("endTime");
        return row.getLongValue("beginTime") <= now && (end <= 0 || now <= end);
    }

    private static JSONObject schedule(JSONObject table, long now) {
        JSONArray windows = table.getJSONArray("dailyMissionPeriodInfo");
        int weekday = date(now).getDayOfWeek().getValue();
        JSONObject found = null;
        for (int i = 0; windows != null && i < windows.size(); i++) {
            JSONObject w = windows.getJSONObject(i);
            if (w == null || w.getLongValue("startTime") > now || !inTime(w, now)) continue;
            JSONArray options = w.getJSONArray("periodList");
            for (int j = 0; options != null && j < options.size(); j++) {
                JSONObject candidate = options.getJSONObject(j);
                JSONArray days = candidate == null ? null : candidate.getJSONArray("period");
                if (days != null && days.contains(weekday)) {
                    if (found != null) return null; // Ambiguous schedules cannot replace a save.
                    found = candidate;
                }
            }
        }
        return found;
    }

    private static int target(JSONObject def) {
        JSONArray p = def.getJSONArray("param");
        String template = def.getString("template");
        if (p == null || template == null) return 0;
        int index = switch (template) {
            case "NormalGacha", "StageWithAssistChar" -> 2;
            case "CompleteStageAnyType", "StageWithEnemyKill", "EnemyKillInAnyStage", "UpgradeChar",
                    "ReceiveSocialPoint", "BuyShopItem", "GainIntimacy", "ManufactureItem",
                    "DeliveryOrder", "RecoverCharBaseAp", "VisitBuilding" -> 1;
            default -> -1;
        };
        if (index < 0 || index >= p.size()) return 0;
        try {
            return Integer.parseInt(p.getString(index));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    /** Build both buckets before swapping; missing definitions retain the old local layout. */
    static boolean rotateDaily(JSONObject root, JSONObject table, long now) {
        JSONObject period = schedule(table, now);
        if (period == null) return false;
        return rotate(root, table, now, "DAILY", period.getString("missionGroupId"),
                period.getString("rewardGroupId"), table.getJSONObject("periodicalRewards"));
    }

    static boolean rotateWeekly(JSONObject root, JSONObject table, long now) {
        JSONObject groups = table.getJSONObject("missionGroups");
        JSONObject rewards = table.getJSONObject("weeklyRewards");
        if (groups == null || rewards == null) return false;
        String groupId = null;
        String rewardGroupId = null;
        for (String key : groups.keySet()) {
            JSONObject g = groups.getJSONObject(key);
            if (g == null || !"WEEKLY".equals(g.getString("type")) || g.getLongValue("startTs") > now
                    || g.getLongValue("endTs") > 0 && g.getLongValue("endTs") < now) continue;
            if (groupId != null) return false;
            groupId = key;
        }
        for (String key : rewards.keySet()) {
            JSONObject reward = rewards.getJSONObject(key);
            if (reward == null || !"WEEKLY".equals(reward.getString("type")) || !inTime(reward, now)) continue;
            String candidate = reward.getString("groupId");
            if (candidate == null || rewardGroupId != null && !rewardGroupId.equals(candidate)) return false;
            rewardGroupId = candidate;
        }
        return rotate(root, table, now, "WEEKLY", groupId, rewardGroupId, rewards);
    }

    private static boolean rotate(JSONObject root, JSONObject table, long now, String type, String groupId,
                                  String rewardGroupId, JSONObject rewards) {
        JSONObject groups = table.getJSONObject("missionGroups");
        JSONObject defs = table.getJSONObject("missions");
        JSONObject group = groups == null || groupId == null ? null : groups.getJSONObject(groupId);
        if (group == null || !type.equals(group.getString("type")) || defs == null
                || rewards == null || rewardGroupId == null) return false;
        JSONArray ids = group.getJSONArray("missionIds");
        if (ids == null || ids.isEmpty()) return false;
        JSONObject bucket = new JSONObject(true);
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.getString(i);
            JSONObject def = defs.getJSONObject(id);
            if (def == null || !type.equals(def.getString("type")) || !groupId.equals(def.getString("missionGroup"))
                    || bucket.containsKey(id)) return false;
            JSONArray pre = def.getJSONArray("preMissionIds");
            if (pre != null && !ids.containsAll(pre)) return false;
            int n = target(def);
            if (n <= 0) return false;
            JSONObject p = new JSONObject(true);
            p.put("target", n);
            p.put("value", 0);
            JSONArray progress = new JSONArray();
            progress.add(p);
            JSONObject node = new JSONObject(true);
            node.put("progress", progress);
            node.put("state", pre == null || pre.isEmpty() ? 2 : 1);
            bucket.put(id, node);
        }
        JSONObject ladder = new JSONObject(true);
        for (String id : rewards.keySet()) {
            JSONObject r = rewards.getJSONObject(id);
            if (r != null && type.equals(r.getString("type")) && rewardGroupId.equals(r.getString("groupId"))
                    && inTime(r, now)) ladder.put(id, 0);
        }
        if (ladder.isEmpty()) return false;
        child(root, "missions").put(type, bucket);
        JSONObject points = child(root, "missionRewards");
        points.put("DAILY".equals(type) ? "dailyPoint" : "weeklyPoint", 0);
        child(points, "rewards").put(type, ladder);
        JSONObject flags = child(root, "missionGroups");
        flags.keySet().removeIf(id -> groups.getJSONObject(id) != null && type.equals(groups.getJSONObject(id).getString("type")));
        flags.put(groupId, 0);
        return true;
    }

    /** Locked milestones in an existing cumulative chain count events but cannot be claimed early. */
    static boolean counts(JSONObject def, JSONObject node, JSONObject defs) {
        if (node == null) return false;
        if (node.getIntValue("state") == 2) return true;
        if (node.getIntValue("state") != 1 || !periodic(def.getString("type"))) return false;
        JSONArray pre = def.getJSONArray("preMissionIds");
        if (pre == null || pre.isEmpty() || def.getString("missionGroup") == null) return false;
        for (int i = 0; i < pre.size(); i++) {
            JSONObject parent = defs.getJSONObject(pre.getString(i));
            if (parent == null || !Objects.equals(parent.get("type"), def.get("type"))
                    || !Objects.equals(parent.get("missionGroup"), def.get("missionGroup"))
                    || !Objects.equals(parent.get("template"), def.get("template"))) return false;
        }
        return true;
    }
}
