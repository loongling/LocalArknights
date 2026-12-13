package com.hypergryph.arknights.core.work;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.Objects;

public class getProduct {
    public static JSONObject getProduct(int storeId) {
        JSONObject obj = ArknightsApplication.AllProductList;
        if (obj == null) {
            return null;
        }

        JSONArray list = obj.getJSONArray("productList");
        if (list == null) {
            return null;
        }

        for (int i = 0; i < list.size(); i++) {
            JSONObject item = list.getJSONObject(i);
            if (item != null && item.getIntValue("store_id") == storeId) {
                JSONObject result = new JSONObject();
                result.put("name", item.getString("name"));
                result.put("price", item.getInteger("price"));
                result.put("status", item.getInteger("status"));
                result.put("product_id", item.getString("product_id"));
                result.put("desc", item.getString("desc"));
                return result;
            }
        }
        return null;
    }

    public static JSONObject getCashGood(String productId) {
        JSONArray list = ArknightsApplication.CashGoodList;
        if (list == null || productId == null) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject item = list.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String goodId = item.getString("goodId");
            if (goodId != null && (goodId.equals(productId) || goodId.startsWith(productId + "_"))) {
                return item;
            }
        }
        return null;
    }

    public static JSONObject getLevelGood(String id) {
        JSONObject gpGoodList = ArknightsApplication.GPGoodList;
        if (gpGoodList == null || id == null) {
            return null;
        }
        JSONArray array = gpGoodList.getJSONArray("levelGP");
        if (array == null) {
            return null;
        }
        for (int i = 0; i < array.size(); i++) {
            JSONObject item = array.getJSONObject(i);
            if (item != null && Objects.equals(id, item.getString("goodId"))) {
                return item;
            }
        }
        return null;
    }

    public static JSONObject oneTimeGood(String id) {
        JSONObject gpGoodList = ArknightsApplication.GPGoodList;
        if (gpGoodList == null || id == null) {
            return null;
        }
        JSONArray array = gpGoodList.getJSONArray("oneTimeGP");
        if (array == null) {
            return null;
        }
        for (int i = 0; i < array.size(); i++) {
            JSONObject item = array.getJSONObject(i);
            if (item != null && Objects.equals(id, item.getString("goodId"))) {
                return item;
            }
        }
        return null;
    }

    /**
     * 商品是否以「至纯源石」定价（GPGoodList 里 currencyUnit = DIAMOND 的等级礼包 / 一次性礼包）。
     * 现金直购（CASH）与免费（price = 0）商品不走源石扣费。
     */
    public static boolean isDiamondGood(JSONObject good) {
        if (good == null) {
            return false;
        }
        return "DIAMOND".equalsIgnoreCase(good.getString("currencyUnit"));
    }

    /**
     * 源石定价商品的源石单价。
     *
     * @return 源石单价；非源石商品或无价格返回 -1
     */
    public static int diamondPriceOf(JSONObject good) {
        if (!isDiamondGood(good)) {
            return -1;
        }
        return good.getIntValue("price");
    }

    /**
     * 统一双端源石扣费：{@code androidDiamond} / {@code iosDiamond} 必须<b>同步</b>扣减，
     * 任一侧余额不足即整体拒绝（绝不把单侧扣成负数，也不允许"一边够一边不够"的跨端白嫖）。
     *
     * <p>实际扣减复用 {@link com.hypergryph.arknights.game.shop#spendDiamond(JSONObject, int)}
     * 这一唯一实现，保证与皮肤 / 家具 / 礼包等所有买点的扣费口径一致。
     *
     * @return 双端余额都足够并扣费成功返回 true
     */
    public static boolean spendDiamond(JSONObject status, int count) {
        if (status == null) {
            return false;
        }
        if (count <= 0) {
            return true;
        }
        int android = status.getIntValue("androidDiamond");
        int ios = status.getIntValue("iosDiamond");
        if (android < count || ios < count) {
            return false;
        }
        return com.hypergryph.arknights.game.shop.spendDiamond(status, count);
    }

    /**
     * 按商品定义结算源石：源石定价商品在双端余额都足够时同步扣费；
     * 现金 / 免费商品无需扣费，直接返回 true。
     *
     * @return 可以继续发货返回 true（余额任一不足返回 false，调用方必须拒绝发货）
     */
    public static boolean chargeDiamondForGood(JSONObject status, JSONObject good) {
        int price = diamondPriceOf(good);
        if (price <= 0) {
            return true;
        }
        return spendDiamond(status, price);
    }
}
