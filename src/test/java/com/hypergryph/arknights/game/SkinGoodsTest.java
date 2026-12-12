package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkinGoodsTest {
    static JSONObject catalog() {
        return JSONObject.parseObject("""
                {"goodList":[{"goodId":"offer_r7","skinId":"skin_a","charId":"unit_a",
                  "currencyUnit":"DIAMOND","price":12,"originPrice":15,"discount":20,
                  "desc1":"fixture","startDateTime":100,"endDateTime":200,"isRedeem":true},
                 {"goodId":"other","skinId":"skin_b","charId":"unit_b","price":0,
                  "currencyUnit":"DIAMOND","startTime":-1,"endTime":9999999999,"availCount":1}]}
                """);
    }

    static JSONObject skins() {
        return JSONObject.parseObject("""
                {"skin_a":{"charId":"unit_a","isBuySkin":true,"displaySkin":{"sortId":42,"skinName":"a"}},
                 "skin_b":{"charId":"unit_b","isBuySkin":true},
                 "not_listed":{"charId":"unit_c","isBuySkin":true}}
                """);
    }

    private JSONObject user() {
        return JSONObject.parseObject("""
                {"status":{"androidDiamond":12,"iosDiamond":19},"skin":{"characterSkins":{"prior":1}}}
                """);
    }

    @Test
    void listAndLookupUseSameMetadataWithoutChangingOriginal() {
        JSONObject catalog = catalog();
        JSONArray list = SkinGoods.list(catalog, skins());
        assertEquals(2, list.size());
        JSONObject first = list.getJSONObject(0);
        assertEquals(first, SkinGoods.find(catalog, skins(), "offer_r7"));
        assertEquals(12, first.getIntValue("price"));
        assertEquals(20, first.getIntValue("discount"));
        assertEquals("fixture", first.getString("desc1"));
        assertEquals(42, first.getIntValue("slotId"));
        assertEquals("a", first.getString("skinName"));
        assertTrue(first.getBooleanValue("isRedeem"));
        assertEquals(100, first.getLongValue("startDateTime"));
        assertEquals(200, first.getLongValue("endDateTime"));
        assertEquals(9999999999L, list.getJSONObject(1).getLongValue("endDateTime"));
        assertFalse(list.getJSONObject(1).getBooleanValue("isRedeem"));
        first.put("price", 0);
        assertEquals(catalog(), catalog);
    }

    @Test
    void noGuessedPriceIdCurrencyOrUnlistedSkin() {
        JSONObject catalog = catalog();
        JSONObject row = catalog.getJSONArray("goodList").getJSONObject(0);
        assertNull(SkinGoods.find(catalog, skins(), "SS_not_listed"));
        assertNull(SkinGoods.find(catalog, skins(), "skin_a"));
        assertNull(SkinGoods.find(catalog, skins(), "offer_r8"));
        row.put("price", -1);
        assertNull(SkinGoods.find(catalog, skins(), "offer_r7"));
        row.remove("price");
        assertNull(SkinGoods.find(catalog, skins(), "offer_r7"));
        row.put("price", 1);
        row.put("currencyUnit", "OTHER");
        assertNull(SkinGoods.find(catalog, skins(), "offer_r7"));
        JSONObject table = skins();
        table.getJSONObject("skin_a").put("isBuySkin", false);
        assertNull(SkinGoods.find(catalog(), table, "offer_r7"));
    }

    @Test
    void checksWindowAndBothBalancesBeforeAnyMutation() {
        JSONObject user = user();
        JSONObject modified = new JSONObject();
        JSONObject good = SkinGoods.find(catalog(), skins(), "offer_r7");
        assertNotNull(SkinGoods.purchase(user, modified, good, 99));
        assertNotNull(SkinGoods.purchase(user, modified, good, 200));
        assertNotNull(SkinGoods.purchase(user, modified, null, 150));
        assertEquals(user(), user);
        user.getJSONObject("status").put("iosDiamond", 11);
        JSONObject before = JSONObject.parseObject(user.toJSONString());
        assertNotNull(SkinGoods.purchase(user, modified, good, 150));
        assertEquals(before, user);
        assertTrue(modified.isEmpty());
    }

    @Test
    void purchaseRecordsDeltaAndRejectsDuplicateAcrossReload() {
        JSONObject user = user();
        JSONObject modified = new JSONObject();
        JSONObject good = SkinGoods.find(catalog(), skins(), "offer_r7");
        assertNull(SkinGoods.purchase(user, modified, good, 100));
        assertEquals(0, user.getJSONObject("status").getIntValue("androidDiamond"));
        assertEquals(7, user.getJSONObject("status").getIntValue("iosDiamond"));
        assertEquals(1, user.getJSONObject("skin").getJSONObject("characterSkins").getIntValue("prior"));
        assertEquals(1, modified.getJSONObject("skin").getJSONObject("characterSkins").size());
        assertEquals(100, modified.getJSONObject("skin").getJSONObject("skinTs").getIntValue("skin_a"));
        assertEquals(user.getJSONObject("shop"), modified.getJSONObject("shop"));
        JSONObject restored = JSONObject.parseObject(user.toJSONString());
        assertNotNull(SkinGoods.purchase(restored, new JSONObject(), good, 199));
        assertEquals(JSONObject.parseObject(user.toJSONString()), restored);
    }

    @Test
    void explicitZeroPriceIsNotReplacedByDefaultAndStockIsChecked() {
        JSONObject user = user();
        JSONObject free = SkinGoods.find(catalog(), skins(), "other");
        assertNull(SkinGoods.purchase(user, new JSONObject(), free, 123));
        assertEquals(user().getJSONObject("status"), user.getJSONObject("status"));
        user.remove("skin"); // 老存档只有已购记录，不应重复授予
        assertNotNull(SkinGoods.purchase(user, new JSONObject(), free, 124));
        assertFalse(user.containsKey("skin"));
    }
}
