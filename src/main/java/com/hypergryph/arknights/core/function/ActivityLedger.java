package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** 活动期次的唯一货币入口。物品和关卡可以沿用原期的名字，不能截前缀猜测归属。 */
public final class ActivityLedger {
    private ActivityLedger() {}

    /** 关卡掉落只认活动进行期；结算增量没有 zone 时也必须唯一匹配。 */
    public static String[] resolve(JSONObject table, String itemId, String zoneId, long now) {
        JSONObject zones = table == null ? null : table.getJSONObject("zoneToActivity");
        String owner = zones == null || zoneId == null ? null : zones.getString(zoneId);
        return find(table, itemId, owner, null, now, false);
    }

    /** 任务和商店另有领奖期，不能把活动结束后的战斗也算进去。 */
    public static String[] resolveReward(JSONObject table, String itemId, String actId, long now) {
        return find(table, itemId, actId, null, now, true);
    }

    public static String[] resolveShop(JSONObject table, String itemId, String shopId, long now) {
        return shopId == null || shopId.isBlank() ? null : find(table, itemId, null, shopId, now, true);
    }

    public static boolean open(JSONObject info, long now, boolean rewards) {
        if (info == null || info.getLong("startTime") == null || info.getLong("endTime") == null) {
            return false;
        }
        long end = info.getLongValue("endTime");
        if (rewards && info.getLong("rewardEndTime") != null && info.getLongValue("rewardEndTime") > 0) {
            end = info.getLongValue("rewardEndTime");
        }
        return now >= info.getLongValue("startTime") && (end == -1 || now <= end);
    }

    private static String[] find(JSONObject table, String itemId, String owner, String shopId,
                                 long now, boolean rewards) {
        JSONObject basic = table == null ? null : table.getJSONObject("basicInfo");
        if (basic == null || itemId == null || itemId.isBlank()) {
            return null;
        }
        JSONObject items = table.getJSONObject("activityItems");
        JSONObject activities = table.getJSONObject("activity");
        String[] found = null;
        for (String actId : basic.keySet()) {
            if (owner != null && !owner.equals(actId)) {
                continue;
            }
            JSONObject info = basic.getJSONObject(actId);
            if (!open(info, now, rewards) || shopId != null && !shopId.equals(info.getString("templateShopId"))) {
                continue;
            }
            String type = info.getString("type");
            if (type == null || type.isBlank()) {
                continue;
            }
            JSONObject byType = activities == null ? null : activities.getJSONObject(type);
            JSONObject config = byType == null ? null : byType.getJSONObject(actId);
            String token = config == null ? null : config.getString("tokenItemId");
            JSONArray ids = items == null ? null : items.getJSONArray(actId);
            // 声明了两种映射时必须相符，不能把同一期的非货币活动道具当成主代币。
            if (token != null && !token.isBlank()) {
                if (!itemId.equals(token) || ids != null && !ids.contains(itemId)) {
                    continue;
                }
            } else if (ids == null || !ids.contains(itemId)) {
                continue;
            } else if (ids.size() > 1 && shopId == null) {
                // 多用途道具必须有明确的钱包定义，不能把所有道具累计到同一个 coin。
                return null;
            }
            if (found != null) {
                return null;
            }
            found = new String[]{type, actId};
        }
        return found;
    }

    static JSONObject child(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    public static JSONObject wallet(JSONObject user, String type, String actId) {
        JSONObject wallet = child(child(child(user, "activity"), type), actId);
        wallet.putIfAbsent("coin", 0);
        return wallet;
    }

    /** 旧存档可能只有活动节点或只有商店镜像。以权威活动余额为准，不添加商品。 */
    public static void syncWallet(JSONObject user, JSONObject info, String actId) {
        String type = info == null ? null : info.getString("type");
        String shopId = info == null ? null : info.getString("templateShopId");
        if (type == null || type.isBlank() || shopId == null || shopId.isBlank()) {
            return;
        }
        JSONObject state = wallet(user, type, actId);
        if ("TYPE_ACT9D0".equals(type)) {
            state.putIfAbsent("favorList", new JSONArray());
            state.putIfAbsent("news", new JSONObject(true));
        }
        JSONObject shops = user.getJSONObject("tshop");
        JSONObject mirror = shops == null ? null : shops.getJSONObject(shopId);
        if (mirror != null) {
            mirror.put("coin", state.get("coin"));
        }
    }

    public static boolean credit(JSONObject user, String[] owner, int count) {
        if (user == null || owner == null || owner.length != 2 || owner[0] == null || owner[1] == null
                || owner[0].isBlank() || owner[1].isBlank() || count <= 0) {
            return false;
        }
        JSONObject wallet = wallet(user, owner[0], owner[1]);
        long balance = wallet.getLongValue("coin");
        if (balance < 0 || balance > Integer.MAX_VALUE - count) {
            return false;
        }
        wallet.put("coin", (int) balance + count);
        return true;
    }
}
