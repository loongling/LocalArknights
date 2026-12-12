package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.HashSet;
import java.util.Set;

/** Configuration-backed, once-only annihilation rewards applied to a detached account. */
final class CampaignProgress {
    private CampaignProgress() {}

    private static JSONObject get(JSONObject node, String key, String id) {
        JSONObject rows = node == null ? null : node.getJSONObject(key);
        JSONObject value = rows == null || id == null ? null : rows.getJSONObject(id);
        if (value == null) throw new IllegalArgumentException("缺少剿灭配置或记录");
        return value;
    }

    private static JSONObject stage(JSONObject table, String stageId) {
        JSONObject def = get(table, "campaigns", stageId);
        if (!stageId.equals(def.getString("stageId"))) throw new IllegalArgumentException("剿灭关卡不匹配");
        return def;
    }

    private static void raiseLimit(JSONObject camp, JSONObject table, int bonus) {
        // Old saves may have a fully upgraded cap but no per-mission flags.
        // Derive the ceiling from the loaded table instead of adding a bonus twice.
        int maximum = campaignV2.DEFAULT_WEEKLY_CAP;
        JSONObject stages = table.getJSONObject("campaigns");
        for (String id : stages.keySet()) {
            JSONArray rows = stage(table, id).getJSONArray("breakLadders");
            if (rows == null) throw new IllegalArgumentException("剿灭档位缺失");
            for (Object value : rows) {
                if (!(value instanceof JSONObject row)) throw new IllegalArgumentException("剿灭档位缺失");
                maximum = Math.addExact(maximum, ModeRewards.amount(row.get("breakFeeAdd")));
            }
        }
        JSONObject missions = table.getJSONObject("campaignMissions");
        if (missions != null) {
            for (String id : missions.keySet()) {
                JSONObject mission = get(table, "campaignMissions", id);
                maximum = Math.addExact(maximum, ModeRewards.amount(mission.get("breakFeeAdd")));
            }
        }
        int total = !camp.containsKey("campaignTotalFee") ? 0 : ModeRewards.amount(camp.get("campaignTotalFee"));
        int next = Math.addExact(total == 0 ? campaignV2.DEFAULT_WEEKLY_CAP : total, bonus);
        if (next > maximum) throw new IllegalArgumentException("剿灭周上限与领取记录不一致");
        camp.put("campaignTotalFee", next);
    }

    private static int maxKills(JSONObject instance, JSONArray ladders) {
        int value = ModeRewards.amount(instance.get("maxKills"));
        if (ladders == null || ladders.isEmpty()) throw new IllegalArgumentException("剿灭档位缺失");
        int highest = 0;
        for (int i = 0; i < ladders.size(); i++) {
            JSONObject row = ladders.getJSONObject(i);
            if (row == null) throw new IllegalArgumentException("剿灭档位缺失");
            int threshold = ModeRewards.amount(row.get("killCnt"));
            if (threshold <= highest) throw new IllegalArgumentException("剿灭档位顺序无效");
            highest = threshold;
        }
        if (value > highest) throw new IllegalArgumentException("剿灭进度超出配置");
        return value;
    }

    /**
     * The default save has one numeric flag per configured mission. Only the
     * current rotation has evidence that its maxKills came from a commission:
     * old maps reuse the same record for practice. No cross-map sums or items.
     */
    static void claimExtra(JSONObject camp, JSONObject table, String missionId, long now) {
        JSONObject def = get(table, "campaignMissions", missionId);
        JSONObject flags = camp == null ? null : camp.getJSONObject("missions");
        if (!missionId.equals(def.getString("id")) || flags != null && flags.containsKey(missionId)
                && ModeRewards.amount(flags.get(missionId)) != 0) throw new IllegalArgumentException("任务不可领取");
        JSONObject open = camp == null ? null : camp.getJSONObject("open");
        String id = open == null ? null : open.getString("rotate");
        JSONObject conf = stage(table, id);
        if (ModeRewards.amount(conf.get("isSmallScale")) != 0 || !activeRotation(table, open, id, now)) {
            throw new IllegalArgumentException("仅支持开放中的常规规模剿灭委托");
        }
        JSONArray params = def.getJSONArray("param");
        if (params == null || params.size() != 2) throw new IllegalArgumentException("任务条件无效");
        // All current campaign rows are full scale. Do not treat the second,
        // smaller-scale parameter as a fallback when the primary one is absent.
        int threshold = Integer.parseInt(params.getString(0));
        int bonus = ModeRewards.amount(def.get("breakFeeAdd"));
        int best = maxKills(get(camp, "instances", id), conf.getJSONArray("breakLadders"));
        if (threshold <= 0 || bonus <= 0 || best < threshold) throw new IllegalArgumentException("未达到该任务的歼灭数");
        raiseLimit(camp, table, bonus);
        ModeRewards.child(camp, "missions").put(missionId, 1);
    }

    private static boolean activeRotation(JSONObject table, JSONObject open, String id, long now) {
        JSONArray periods = table.getJSONArray("campaignRotateStageOpenTimes");
        String group = open.getString("rGroup");
        if (periods == null || group == null || group.isBlank()) return false;
        for (int i = 0; i < periods.size(); i++) {
            JSONObject period = periods.getJSONObject(i);
            if (period != null && id.equals(period.getString("stageId")) && group.equals(period.getString("groupId"))
                    && period.getLong("startTs") != null && period.getLong("endTs") != null
                    && now >= period.getLongValue("startTs") && now <= period.getLongValue("endTs")) return true;
        }
        return false;
    }

    static JSONArray claimLadders(JSONObject user, JSONObject table, String id, JSONArray indices,
                                  JSONObject modified, long now) {
        JSONObject camp = user.getJSONObject("campaignsV2");
        JSONObject instance = get(camp, "instances", id);
        JSONArray flags = instance.getJSONArray("rewardStatus");
        JSONArray ladders = stage(table, id).getJSONArray("breakLadders");
        int best = maxKills(instance, ladders);
        if (indices == null || indices.isEmpty() || flags == null || flags.size() != ladders.size()) {
            throw new IllegalArgumentException("档位进度无效");
        }
        Set<Integer> visited = new HashSet<>();
        JSONArray items = new JSONArray();
        for (Object index : indices) {
            int idx = ModeRewards.amount(index);
            if (!visited.add(idx)) continue;
            if (idx >= ladders.size()) throw new IllegalArgumentException("档位不存在");
            if (ModeRewards.amount(flags.get(idx)) != 0) continue;
            JSONObject row = ladders.getJSONObject(idx);
            int need = ModeRewards.amount(row.get("killCnt"));
            if (need <= 0 || best < need) continue;
            JSONArray rewards = row.getJSONArray("rewards");
            if (rewards == null || rewards.isEmpty()) throw new IllegalArgumentException("档位奖励缺失");
            for (int i = 0; i < rewards.size(); i++) {
                JSONObject reward = rewards.getJSONObject(i);
                ModeRewards.grantBreakItem(reward, user, modified, now);
                items.add(reward.clone());
            }
            int bonus = ModeRewards.amount(row.get("breakFeeAdd"));
            if (bonus != 0) raiseLimit(camp, table, bonus);
            flags.set(idx, 1);
        }
        if (items.isEmpty()) throw new IllegalArgumentException("没有可领取的档位");
        if (flags.stream().allMatch(value -> ModeRewards.amount(value) == 1)) {
            // MissionHelper reads this only for "obtain every reward on one map".
            instance.put("breakReward", 1);
        }
        return items;
    }
}
