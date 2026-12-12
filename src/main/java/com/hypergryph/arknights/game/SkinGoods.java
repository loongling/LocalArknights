package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.core.shop.ShopPurchase;

/** 仅处理本地时装商店的 DIAMOND 商品。列表与购买共用同一份配置，不由商品名反推皮肤或金额。 */
final class SkinGoods {
    private static final String[] RECORD_PATH = {"CASH"}; // 保留旧存档的购买记录位置

    private SkinGoods() {}

    static JSONArray list(JSONObject config, JSONObject skins) {
        JSONArray result = new JSONArray();
        JSONArray goods = config == null ? null : config.getJSONArray("goodList");
        for (int i = 0; goods != null && i < goods.size(); ++i) {
            JSONObject good = entry(goods.getJSONObject(i), skins);
            if (good != null) {
                result.add(good);
            }
        }
        return result;
    }

    static JSONObject find(JSONObject config, JSONObject skins, String goodId) {
        JSONArray goods = config == null ? null : config.getJSONArray("goodList");
        for (int i = 0; goodId != null && goods != null && i < goods.size(); ++i) {
            JSONObject row = goods.getJSONObject(i);
            if (row != null && goodId.equals(row.getString("goodId"))) {
                return entry(row, skins);
            }
        }
        return null;
    }

    private static JSONObject entry(JSONObject row, JSONObject skins) {
        if (row == null || skins == null || row.getString("goodId") == null
                || row.getString("goodId").isBlank() || !"DIAMOND".equals(row.getString("currencyUnit"))
                || !(row.get("price") instanceof Integer price) || price < 0) {
            return null;
        }
        String skinId = row.getString("skinId");
        JSONObject skin = skinId == null ? null : skins.getJSONObject(skinId);
        if (skin == null || !skin.getBooleanValue("isBuySkin")
                || skin.getString("charId") == null
                || !skin.getString("charId").equals(row.getString("charId"))) {
            return null;
        }
        // 保留配置中的折扣、描述、兑换标记和上架时间；兼容早期 startTime/endTime。
        JSONObject good = new JSONObject(true);
        good.putAll(row);
        good.put("startDateTime", time(row, "startDateTime", "startTime"));
        good.put("endDateTime", time(row, "endDateTime", "endTime"));
        good.put("isRedeem", row.getBooleanValue("isRedeem"));
        JSONObject display = skin.getJSONObject("displaySkin");
        if (display != null) {
            good.putIfAbsent("skinName", display.getString("skinName"));
            good.putIfAbsent("slotId", display.getIntValue("sortId"));
        }
        return good;
    }

    private static long time(JSONObject row, String key, String legacy) {
        Long time = row.getLong(key);
        if (time == null) {
            time = row.getLong(legacy);
        }
        return time == null ? -1 : time;
    }

    private static JSONObject child(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    static boolean owned(JSONObject user, String skinId) {
        JSONObject skin = user.getJSONObject("skin");
        JSONObject owned = skin == null ? null : skin.getJSONObject("characterSkins");
        return owned != null && owned.getIntValue(skinId) > 0;
    }

    static void grant(JSONObject user, JSONObject modified, String skinId, long now) {
        JSONObject skin = child(user, "skin");
        child(skin, "characterSkins").put(skinId, 1);
        child(skin, "skinTs").put(skinId, now);
        JSONObject skinDelta = child(modified, "skin");
        child(skinDelta, "characterSkins").put(skinId, 1);
        child(skinDelta, "skinTs").put(skinId, now);
    }

    /** 先校验再变更私有快照；返回错误时不扣款、不写入拥有状态。 */
    static String purchase(JSONObject user, JSONObject modified, JSONObject good, long now) {
        if (good == null) {
            return "无效的时装商品";
        }
        long start = good.getLongValue("startDateTime");
        long end = good.getLongValue("endDateTime");
        if ((start > 0 && now < start) || (end > 0 && now >= end)) {
            return "时装不在售卖时间内";
        }
        String goodId = good.getString("goodId");
        String skinId = good.getString("skinId");
        if (owned(user, skinId)) {
            return "已拥有该时装";
        }
        String soldOut = ShopPurchase.checkAvailCount(good, user, RECORD_PATH, goodId, 1);
        if (soldOut != null) {
            return soldOut;
        }
        JSONObject status = user.getJSONObject("status");
        if (!shop.spendDiamond(status, good.getIntValue("price"))) {
            return "源石不足";
        }
        grant(user, modified, skinId, now);
        JSONObject statusDelta = child(modified, "status");
        statusDelta.put("androidDiamond", status.getIntValue("androidDiamond"));
        statusDelta.put("iosDiamond", status.getIntValue("iosDiamond"));
        child(user, "shop");
        ShopPurchase.recordPurchase(modified, user, RECORD_PATH, goodId, 1, null, 0);
        return null;
    }
}
