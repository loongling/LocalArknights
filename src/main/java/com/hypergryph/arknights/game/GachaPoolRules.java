package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 每次请求只读取一份卡池配置；存档是唯一的跨请求状态，不缓存玩家选择。 */
final class GachaPoolRules {
    private final String poolId;
    private final JSONObject row;
    private final JSONObject data;
    private final JSONObject specialRates;
    private final String bucket;

    GachaPoolRules(String poolId, JSONObject table, JSONObject data) {
        this.poolId = poolId;
        this.row = findPool(poolId, table);
        this.data = data;
        this.specialRates = table == null ? null : table.getJSONObject("specialGachaPercentDict");
        String type = row == null ? null : row.getString("gachaRuleType");
        this.bucket = switch (type == null ? "" : type) {
            case "SPECIAL" -> "special";
            case "FESCLASSIC" -> "fesClassic";
            case "BACKFLOW" -> "backflow";
            default -> null;
        };
    }

    static JSONObject findPool(String poolId, JSONObject table) {
        JSONArray rows = table == null ? null : table.getJSONArray("gachaPoolClient");
        for (int i = 0; poolId != null && rows != null && i < rows.size(); i++) {
            JSONObject r = rows.getJSONObject(i);
            if (r != null && poolId.equals(r.getString("gachaPoolId"))) {
                return r;
            }
        }
        return null;
    }

    /** 与现有存档一致：upChar 的 "4"/"5" 对应五星/六星，表中则是 TIER_5/TIER_6。 */
    private JSONObject validate(Object input) {
        if (bucket == null || !(input instanceof Map<?, ?> picks) || picks.size() != 2) {
            throw new IllegalArgumentException("请选择本期指定的五星及六星干员");
        }
        JSONObject meta = row.getJSONObject("dynMeta");
        JSONObject chars = meta == null ? null : meta.getJSONObject("rarityPickCharDict");
        JSONObject detail = data == null ? null : data.getJSONObject("detailInfo");
        JSONObject avail = detail == null ? null : detail.getJSONObject("availCharInfo");
        JSONArray ranks = avail == null ? null : avail.getJSONArray("perAvailList");
        JSONObject result = new JSONObject(true);
        Set<String> seen = new HashSet<>();
        for (int rank : new int[]{4, 5}) {
            String key = String.valueOf(rank);
            JSONArray choices = chars == null ? null : chars.getJSONArray("TIER_" + (rank + 1));
            // dynMeta 的甄选规则：中坚为 3+2，定向与归航为 3+3。
            int required = rank == 5 && "fesClassic".equals(bucket) ? 2 : 3;
            if (!(picks.get(key) instanceof List<?> ids) || ids.size() != required) {
                throw new IllegalArgumentException("需要选择 " + required + " 名" + (rank + 1) + "星干员");
            }
            JSONArray available = null;
            for (int i = 0; ranks != null && i < ranks.size(); i++) {
                JSONObject group = ranks.getJSONObject(i);
                if (group != null && group.getIntValue("rarityRank") == rank) {
                    available = group.getJSONArray("charIdList");
                    break;
                }
            }
            JSONArray copy = new JSONArray();
            for (Object id : ids) {
                if (!(id instanceof String value) || !seen.add(value)
                        || choices == null || !choices.contains(value)
                        || available == null || !available.contains(value)) {
                    throw new IllegalArgumentException("干员重复或不在本期对应稀有度的可选范围内");
                }
                copy.add(value);
            }
            percent(rank, required); // 配置不可用时不能锁定选择或消耗资源
            result.put(key, copy);
        }
        return result;
    }

    private double percent(int rank, int count) {
        boolean classic = "fesClassic".equals(bucket);
        JSONObject rates = classic ? row.getJSONObject("dynMeta").getJSONObject("pickUpPerCharPercent")
                : specialRates;
        String key = classic ? "TIER_" + (rank + 1) : String.valueOf(rank);
        Object configured = rates == null ? null : rates.get(key);
        // 中坚是每人占比，其余自选池为同稀有度内的合计占比。
        double p = configured instanceof Number n ? n.doubleValue() * (classic ? count : 1) : Double.NaN;
        if (!Double.isFinite(p) || p < 0 || p > 1) {
            throw new IllegalArgumentException("卡池自选概率配置缺失或无效");
        }
        return p;
    }

    private JSONObject existing(JSONObject user) {
        JSONObject gacha = user.getJSONObject("gacha");
        JSONObject pools = gacha == null ? null : gacha.getJSONObject(bucket);
        JSONObject node = pools == null ? null : pools.getJSONObject(poolId);
        return node == null ? null : node.getJSONObject("upChar");
    }

    /** 全量校验后一次写入。重复提交同一组选项幂等，不能替换已锁定的阵容。 */
    boolean choose(JSONObject user, Object requested) {
        JSONObject picks = validate(requested);
        JSONObject current = existing(user);
        if (current != null && !current.isEmpty()
                && !current.values().stream().allMatch(value -> value instanceof List<?> list && list.isEmpty())) {
            JSONObject locked = validate(current);
            for (String key : picks.keySet()) {
                if (!locked.getJSONArray(key).containsAll(picks.getJSONArray(key))) {
                    throw new IllegalArgumentException("本期自选干员已经锁定");
                }
            }
            return false;
        }
        JSONObject pools = child(child(user, "gacha"), bucket);
        child(pools, poolId).put("upChar", picks);
        return true;
    }

    /** 在一批抽取前校验一次，未选择时不能按普通池随机出货。 */
    JSONObject selection(JSONObject user) {
        if (row == null && (poolId.startsWith("SPECIAL_") || poolId.startsWith("FESCLASSIC_")
                || poolId.startsWith("RETURN_"))) {
            throw new IllegalArgumentException("缺少本期卡池自选配置");
        }
        return bucket == null ? null : validate(existing(user));
    }

    JSONObject upInfo(JSONObject selection, int rank) {
        JSONArray ids = selection == null ? null : selection.getJSONArray(String.valueOf(rank));
        if (ids == null) {
            return gacha.upInfoOf(gacha.upCharInfoFor(data), rank);
        }
        JSONObject info = new JSONObject(true);
        info.put("ids", ids);
        info.put("percent", percent(rank, ids.size()));
        return info;
    }

    private static JSONObject child(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    /** 首次保底与六星水位独立。旧档无历史命中信息时沿用已有 avail 和累计次数。 */
    JSONObject history(JSONObject user) {
        String kind = gacha.resolvePityBucket(poolId).startsWith("LIM_") ? "limit" : "normal";
        JSONObject node = child(child(child(user, "gacha"), kind), poolId);
        int max = row != null && row.getBooleanValue("guarantee5Avail")
                ? Math.max(0, row.getIntValue("guarantee5Count")) : 0;
        int count = Math.max(0, node.getIntValue("cnt"));
        boolean pending = !node.containsKey("avail") || node.getBooleanValue("avail");
        node.put("cnt", count);
        node.put("maxCnt", max);
        node.put("avail", pending && count < max);
        node.put("rarity", 4);
        return node;
    }

    static boolean forceFivePlus(JSONObject history) {
        return history.getBooleanValue("avail")
                && history.getIntValue("cnt") == history.getIntValue("maxCnt") - 1;
    }

    static void record(JSONObject history, int rank) {
        int count = Math.incrementExact(history.getIntValue("cnt"));
        history.put("cnt", count);
        if (rank >= 4 || count >= history.getIntValue("maxCnt")) {
            history.put("avail", false);
        }
    }
}
