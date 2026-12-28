package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

/**
 * 2026-12-28：旧账号登录时用「默认用户文件」补齐新活动（只加不删、幂等）。
 *
 * <p>背景：新活动（act67sign 签到 / act10switch SWITCH_ONLY / act47side_01 / 卫戍协议后续关卡 /
 * 新活动任务组与 131 条 ACTIVITY 任务 / shop_act46sre）先只写进了
 * {@code data/defaultSyncData.json}（新号模板）；旧号存档里没有这些条目，客户端看不到/点不开新活动。
 * 在 {@code account/login} 成功校验后，把默认模板里**活动相关**且旧号缺失的条目深拷贝补进玩家存档：
 * <ul>
 *   <li>{@code activity}：按活动类型（CHECKIN_ONLY/SWITCH_ONLY/…）逐个子活动补缺；已有进度不改；</li>
 *   <li>{@code dungeon.stages}：模板里所有缺失关卡记录（新活动关 + 旧号缺的第一关）；</li>
 *   <li>{@code mission.missionGroups}：缺失的活动任务组；</li>
 *   <li>{@code mission.missions.ACTIVITY}：缺失的活动任务（模板里已是初始零进度）；</li>
 *   <li>{@code tshop}：缺失的活动商店（如 shop_act46sre）。</li>
 * </ul>
 * 只补缺失键，不覆盖已有值（等级/通关/签到/任务进度等保持不动）；默认模板只读不改。
 */
public final class activityTemplateSync {

    private activityTemplateSync() {
    }

    /** 深拷贝 JSON 值（对象/数组），标量原样返回。 */
    private static Object deepCopy(Object v) {
        if (v instanceof JSONObject || v instanceof JSONArray || v instanceof java.util.Map || v instanceof java.util.List) {
            return JSON.parse(JSON.toJSONString(v));
        }
        return v;
    }

    private static JSONObject ensureObject(JSONObject parent, String key) {
        JSONObject o = parent.getJSONObject(key);
        if (o == null) {
            o = new JSONObject(true);
            parent.put(key, o);
        }
        return o;
    }

    /** 把模板 map 中缺失的键补进 target（深拷贝）。返回新增数量；details 记录前缀+键。 */
    private static int mergeMissing(JSONObject target, JSONObject tpl, String prefix, JSONArray details) {
        if (target == null || tpl == null) {
            return 0;
        }
        int n = 0;
        for (String k : tpl.keySet()) {
            if (!target.containsKey(k)) {
                target.put(k, deepCopy(tpl.get(k)));
                n++;
                if (details != null && details.size() < 400) {
                    details.add(prefix + k);
                }
            }
        }
        return n;
    }

    /**
     * 用 {@link ArknightsApplication#DefaultSyncData} 给玩家存档补新活动（只加不删、幂等）。
     *
     * @param userData 玩家 user JSON（account.user 解析后的对象；原地修改）
     * @return 报告：{@code total/activity/stages/missionGroups/missions/tshop/details}
     */
    public static JSONObject mergeFromDefault(JSONObject userData) {
        JSONObject report = new JSONObject(true);
        report.put("total", 0);
        report.put("activity", 0);
        report.put("stages", 0);
        report.put("missionGroups", 0);
        report.put("missions", 0);
        report.put("tshop", 0);
        report.put("details", new JSONArray());
        JSONObject tpl = ArknightsApplication.DefaultSyncData;
        if (userData == null || tpl == null) {
            return report;
        }
        JSONArray details = report.getJSONArray("details");
        int nActivity = 0;
        int nStages = 0;
        int nGroups = 0;
        int nMissions = 0;
        int nTshop = 0;
        try {
            // 1) activity：按类型合并（旧号缺整个类型 → 深拷贝整块；已有类型 → 只补缺失子活动）
            JSONObject tplAct = tpl.getJSONObject("activity");
            if (tplAct != null) {
                JSONObject userAct = ensureObject(userData, "activity");
                for (String type : tplAct.keySet()) {
                    Object tv = tplAct.get(type);
                    if (!(tv instanceof JSONObject)) {
                        continue;
                    }
                    JSONObject tObj = (JSONObject) tv;
                    if (!userAct.containsKey(type) || !(userAct.get(type) instanceof JSONObject)) {
                        userAct.put(type, deepCopy(tObj));
                        nActivity += Math.max(1, tObj.size());
                        if (details.size() < 400) {
                            details.add("activity." + type);
                        }
                    } else {
                        JSONObject uObj = userAct.getJSONObject(type);
                        // 只补「模板里有」的子活动；旧号已有值一律不动
                        nActivity += mergeMissing(uObj, tObj, "activity." + type + ".", details);
                    }
                }
                // 2026-12-28 修复：act10switch（玲珑心愿，当前进行中）的 rewards 不能为空。
                // 早先默认模板/迁移写成 {"rewards":{}} → 客户端构造活动列表时取不到
                // act10switch_reward_50W / 200W 两个 reward 状态，活动页可能整体空白。
                // 官方 fresh（2.8.01）为 {50W:2, 200W:1}；缺失/空 rewards 时补成模板值。
                try {
                    JSONObject tplSw = tplAct.getJSONObject("SWITCH_ONLY");
                    JSONObject tpl10 = tplSw == null ? null : tplSw.getJSONObject("act10switch");
                    JSONObject tplRewards = tpl10 == null ? null : tpl10.getJSONObject("rewards");
                    JSONObject userSw = userAct.getJSONObject("SWITCH_ONLY");
                    JSONObject user10 = userSw == null ? null : userSw.getJSONObject("act10switch");
                    if (user10 != null && tplRewards != null && !tplRewards.isEmpty()) {
                        JSONObject uRewards = user10.getJSONObject("rewards");
                        if (uRewards == null || uRewards.isEmpty()) {
                            user10.put("rewards", deepCopy(tplRewards));
                            nActivity++;
                            if (details.size() < 400) {
                                details.add("activity.SWITCH_ONLY.act10switch.rewards(repair)");
                            }
                        }
                    }
                } catch (Exception ignore) {
                    // 单项修复失败不影响其它补齐
                }
            }
            // 2) dungeon.stages：缺失关卡记录（模板值 state=0 等）
            JSONObject tplDungeon = tpl.getJSONObject("dungeon");
            JSONObject tplStages = tplDungeon == null ? null : tplDungeon.getJSONObject("stages");
            if (tplStages != null) {
                JSONObject userDungeon = ensureObject(userData, "dungeon");
                JSONObject userStages = ensureObject(userDungeon, "stages");
                nStages = mergeMissing(userStages, tplStages, "dungeon.stages.", details);
            }
            // 3) mission.missionGroups / mission.missions.ACTIVITY
            JSONObject tplMission = tpl.getJSONObject("mission");
            if (tplMission != null) {
                JSONObject tplGroups = tplMission.getJSONObject("missionGroups");
                if (tplGroups != null) {
                    JSONObject userMission = ensureObject(userData, "mission");
                    JSONObject userGroups = ensureObject(userMission, "missionGroups");
                    nGroups = mergeMissing(userGroups, tplGroups, "mission.missionGroups.", details);
                }
                JSONObject tplMissions = tplMission.getJSONObject("missions");
                JSONObject tplActivityMissions = tplMissions == null ? null : tplMissions.getJSONObject("ACTIVITY");
                if (tplActivityMissions != null) {
                    JSONObject userMission = ensureObject(userData, "mission");
                    JSONObject userMissions = ensureObject(userMission, "missions");
                    JSONObject userActivityMissions = ensureObject(userMissions, "ACTIVITY");
                    nMissions = mergeMissing(userActivityMissions, tplActivityMissions,
                            "mission.missions.ACTIVITY.", details);
                }
            }
            // 4) tshop：缺失的活动商店
            JSONObject tplTshop = tpl.getJSONObject("tshop");
            if (tplTshop != null) {
                JSONObject userTshop = ensureObject(userData, "tshop");
                nTshop = mergeMissing(userTshop, tplTshop, "tshop.", details);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[activityTemplateSync] 合并默认用户文件新活动异常: {}", e.toString());
        }
        int total = nActivity + nStages + nGroups + nMissions + nTshop;
        report.put("total", total);
        report.put("activity", nActivity);
        report.put("stages", nStages);
        report.put("missionGroups", nGroups);
        report.put("missions", nMissions);
        report.put("tshop", nTshop);
        return report;
    }
}
