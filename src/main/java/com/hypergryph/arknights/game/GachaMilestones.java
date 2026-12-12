package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.MissionPeriods;

import java.util.Objects;
import java.util.Random;

/**
 * Per-request view of the detached player save. Pool-local counters are separate from
 * the shared rarity roll. Never reconstruct a guarantee from an ordinary UP hit.
 */
final class GachaMilestones {
    private final JSONObject history;
    private final JSONObject single;
    private final JSONObject dual;
    private final JSONArray up;
    private final String contract;
    private final String bonusId;
    private final int bonusThreshold;

    static JSONObject requireOpen(String id, JSONObject table, long now) {
        JSONObject row = GachaPoolRules.findPool(id, table);
        if (row == null && id.startsWith("BOOT_") && table != null) {
            JSONArray novice = table.getJSONArray("newbeeGachaPoolClient");
            for (int i = 0; novice != null && i < novice.size(); i++) {
                JSONObject entry = novice.getJSONObject(i);
                if (entry != null && id.equals(entry.getString("gachaPoolId"))) {
                    row = entry;
                    break;
                }
            }
        }
        if (row == null) {
            throw new IllegalArgumentException("卡池不在当前配置中");
        }
        // 新手池等常驻配置不含时间字段。限时池的起止秒均属于开放区间。
        if ((row.containsKey("openTime") || row.containsKey("endTime")) && !inWindow(row, now)) {
            throw new IllegalArgumentException("卡池不在开放期");
        }
        return row;
    }

    private static boolean inWindow(JSONObject row, long now) {
        return row.get("openTime") instanceof Number && row.get("endTime") instanceof Number
                && now >= row.getLongValue("openTime")
                && (row.getLongValue("endTime") == -1 || now <= row.getLongValue("endTime"));
    }

    private static void useFree(JSONObject table, String poolId, JSONObject history, long now) {
        JSONArray rows = table.getJSONArray("freeGacha");
        int quota = 0;
        boolean found = false;
        for (int i = 0; rows != null && i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row == null || !poolId.equals(row.getString("poolId")) || !inWindow(row, now)) continue;
            if (found) throw new IllegalArgumentException("免费寻访配置重叠");
            found = true;
            quota = row.getIntValue("freeCount");
        }
        long day = MissionPeriods.dayAt(now);
        long previous = history.getLongValue("freeDayTs");
        int used = previous == day ? history.getIntValue("freeUsed") : 0;
        if (quota <= 0 || used < 0 || used >= quota || previous > day && history.containsKey("freeDayTs")) {
            throw new IllegalArgumentException("本期没有可用的每日免费寻访");
        }
        history.put("freeDayTs", day);
        history.put("freeUsed", used + 1);
    }

    GachaMilestones(JSONObject user, JSONObject row, JSONObject table, JSONObject pool, JSONObject history,
                    int draws, boolean free, long now) {
        this.history = history;
        String poolId = row.getString("gachaPoolId");
        String type = row.getString("gachaRuleType");
        boolean limited = "LIMITED".equals(type);
        if (free && (!limited || draws != 1)) {
            throw new IllegalArgumentException("当前卡池不支持免费单抽");
        }
        if (history.getIntValue("cnt") > Integer.MAX_VALUE - draws) {
            throw new IllegalArgumentException("卡池累计次数异常");
        }
        boolean isSingle = "SINGLE".equals(type);
        boolean isDual = "DOUBLE".equals(type) || "CLASSIC_DOUBLE".equals(type);
        up = gacha.upSixCharIds(pool);
        if (isSingle || isDual) {
            if (up.size() != (isSingle ? 1 : 2) || isDual && Objects.equals(up.getString(0), up.getString(1))) {
                throw new IllegalArgumentException("选调六星候选数量不符");
            }
            for (int i = 0; i < up.size(); i++) requireSix(pool, up.getString(i));
        }
        if (isSingle) {
            JSONObject states = child(user.getJSONObject("gacha"), "single");
            single = child(states, poolId);
            single.putIfAbsent("singleEnsureCnt", Math.max(0, single.getIntValue("cnt")));
            single.putIfAbsent("singleEnsureUse", false);
        } else single = null;
        dual = isDual ? gacha.doubleNodeOf(user, poolId) : null;
        if (dual != null) {
            int count = Math.max(history.getIntValue("cnt"), dual.getIntValue("showCnt"));
            if (count > Integer.MAX_VALUE - draws) throw new IllegalArgumentException("选调累计次数异常");
            dual.put("showCnt", count);
            String first = dual.getString("firstEnsureCharId");
            if (first != null && !up.contains(first)) {
                throw new IllegalArgumentException("已记录的选调干员不在本期候选内");
            }
        }

        contract = limited ? row.getString("LMTGSID") : null;
        if (limited) {
            JSONObject items = ArknightsApplication.itemTable;
            JSONObject item = items == null || contract == null ? null : items.getJSONObject(contract);
            if (item == null || !"LMTGS_COIN".equals(item.getString("itemType"))) {
                throw new IllegalArgumentException("缺少本期寻访数据契约配置");
            }
            long balance = child(user, "inventory").getLongValue(contract);
            if (balance < 0 || balance > Integer.MAX_VALUE - draws) {
                throw new IllegalArgumentException("寻访数据契约余额异常");
            }
        }
        JSONObject params = limited ? row.getJSONObject("limitParam") : null;
        if (params != null && params.getBooleanValue("hasFreeChar")) {
            bonusThreshold = params.getIntValue("freeCount");
            bonusId = params.getString("limitedCharId");
            JSONArray ids = pool.getJSONObject("detailInfo").getJSONArray("limitedChar");
            if (bonusThreshold <= 0 || ids == null || !ids.contains(bonusId)) {
                throw new IllegalArgumentException("限定赠送配置不完整");
            }
            requireSix(pool, bonusId);
        } else {
            bonusThreshold = 0;
            bonusId = null;
        }
        if (free) useFree(table, poolId, history, now);
    }

    private static JSONObject child(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    private static void requireSix(JSONObject pool, String id) {
        JSONArray list = pool.getJSONObject("detailInfo").getJSONObject("availCharInfo").getJSONArray("perAvailList");
        for (int i = 0; id != null && !id.isBlank() && list != null && i < list.size(); i++) {
            JSONObject group = list.getJSONObject(i);
            if (group != null && group.getIntValue("rarityRank") == 5 && group.getJSONArray("charIdList") != null
                    && group.getJSONArray("charIdList").contains(id)) return;
        }
        throw new IllegalArgumentException("六星候选不在本期可得列表");
    }

    /** Called only after rolling the rarity. Neither threshold creates a six-star draw. */
    String onSix(Random random) {
        if (single != null && !single.getBooleanValue("singleEnsureUse")
                && single.getIntValue("singleEnsureCnt") >= 150) {
            single.put("singleEnsureUse", true);
            return up.getString(0);
        }
        if (dual != null && dual.getIntValue("showCnt") >= 150) {
            String first = dual.getString("firstEnsureCharId");
            if (first == null) {
                first = up.getString(random.nextInt(2));
                dual.put("firstEnsureCharId", first);
                return first;
            }
            if (dual.getIntValue("showCnt") >= 300 && !dual.getBooleanValue("secondEnsureUsed")) {
                dual.put("secondEnsureUsed", true);
                return up.getString(first.equals(up.getString(0)) ? 1 : 0);
            }
        }
        return null;
    }

    /** Count only actual draws, never the extra operator or a re-synchronization. */
    String record(JSONObject user, JSONObject result) {
        int rank = result.getIntValue("rarity");
        int hit = rank == 5 ? up.indexOf(result.getString("charId")) : -1;
        if (single != null) {
            int before = Math.max(0, Math.min(150, single.getIntValue("singleEnsureCnt")));
            single.put("singleEnsureCnt", hit >= 0 || single.getBooleanValue("singleEnsureUse")
                    ? 0 : Math.min(150, before + 1));
        }
        if (dual != null) {
            dual.put("showCnt", Math.incrementExact(dual.getIntValue("showCnt")));
            if (hit >= 0) {
                dual.put("hitCharState", hit + 1);
                dual.put("hitCharId", result.getString("charId"));
            }
        }
        GachaPoolRules.record(history, rank);
        if (contract != null) {
            JSONObject inventory = user.getJSONObject("inventory");
            inventory.put(contract, Math.incrementExact(inventory.getIntValue(contract)));
            JSONObject coin = new JSONObject(true);
            coin.put("type", "LMTGS_COIN");
            coin.put("id", contract);
            coin.put("count", 1);
            result.getJSONArray("itemGet").add(coin);
        }
        // Only award when crossing the threshold in this save. Do not infer missing old grants.
        if (bonusId != null && history.getIntValue("cnt") == bonusThreshold
                && !history.getBooleanValue("bonusGranted")) {
            history.put("bonusGranted", true);
            return bonusId;
        }
        return null;
    }
}
