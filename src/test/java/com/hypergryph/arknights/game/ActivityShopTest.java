package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActivityShopTest {
    private final JSONObject table = JSONObject.parseObject("""
            {"basicInfo":{"repeat":{"type":"E","startTime":10,"endTime":20,"rewardEndTime":30,
                                   "templateShopId":"shop"}},
             "activityItems":{"repeat":["original_token_rep"]}}
            """);
    private final JSONObject shop = JSONObject.parseObject("""
            {"shopId":"shop","startTime":10,"endTime":30,
             "price":{"id":"original_token_rep","type":"ACTIVITY_ITEM"},
             "shopGroup":{"group":{"startTime":12,"shopGood":{"good":
                {"goodId":"good","goodType":"NORMAL","availCount":3,"price":4,
                 "item":{"id":"stone","count":2,"type":"MATERIAL"}}}}}}
            """);
    private final JSONObject user = JSONObject.parseObject("""
            {"activity":{"E":{"original":{"coin":60},"repeat":{"coin":10}}},
             "inventory":{},"status":{}}
            """);

    private JSONObject buy(int count, long now) {
        return templateShop.purchase(user, 1L, table, shop, "shop", "good", count, now);
    }

    private static int balance(JSONObject save, String id) {
        return save.getJSONObject("activity").getJSONObject("E").getJSONObject(id).getIntValue("coin");
    }

    @Test
    void chargesRewardWindowWalletAndIncludesNewStackInDelta() {
        JSONObject result = buy(2, 30);
        assertFalse(result.containsKey("error"));
        assertEquals(60, balance(user, "original"));
        assertEquals(2, balance(user, "repeat"));
        assertEquals(4, user.getJSONObject("inventory").getIntValue("stone"));
        JSONObject delta = result.getJSONObject("playerDataDelta").getJSONObject("modified");
        assertEquals(4, delta.getJSONObject("inventory").getIntValue("stone"));
        assertEquals(2, balance(delta, "repeat"));
        assertEquals(2, delta.getJSONObject("tshop").getJSONObject("shop").getIntValue("coin"));
        assertEquals(4, result.getJSONArray("itemList").getJSONObject(0).getIntValue("count"));
        assertEquals(1, buy(1, 30).getIntValue("result"));
        assertEquals(2, balance(user, "repeat"));
    }

    @Test
    void rejectsClosedShopUnknownConfigWrongWalletAndUnsupportedGrantBeforeDebit() {
        assertEquals(1, buy(1, 11).getIntValue("result"));
        assertEquals(1, buy(1, 31).getIntValue("result"));
        assertEquals(1, templateShop.purchase(user, 1L, table, null, "missing", "x", 1, 20).getIntValue("result"));
        shop.getJSONObject("price").put("id", "different_token");
        assertEquals(1, buy(1, 20).getIntValue("result"));
        shop.getJSONObject("price").put("id", "original_token_rep");
        shop.getJSONObject("shopGroup").getJSONObject("group").getJSONObject("shopGood")
                .getJSONObject("good").getJSONObject("item").put("type", "NOT_SUPPORTED");
        assertEquals(1, buy(1, 20).getIntValue("result"));
        assertEquals(10, balance(user, "repeat"));
        assertEquals(60, balance(user, "original"));
        assertTrue(user.getJSONObject("inventory").isEmpty());
    }

    @Test
    void rejectsInvalidCountAndOverflowInsteadOfCoercingToOne() {
        for (String input : new String[]{"0", "-1", "1.25", "4294967297", "null"}) {
            JSONObject body = JSONObject.parseObject("{\"count\":" + input + "}");
            assertEquals(1, buy(templateShop.requestedCount(body), 20).getIntValue("result"));
        }
        assertEquals(1, templateShop.requestedCount(new JSONObject()));
        assertEquals(1, buy(4, 20).getIntValue("result"));
        assertEquals(1, buy(Integer.MAX_VALUE, 20).getIntValue("result"));
        user.getJSONObject("inventory").put("stone", Integer.MAX_VALUE);
        assertEquals(1, buy(1, 20).getIntValue("result"));
        assertEquals(10, balance(user, "repeat"));
    }

    @Test
    void genericMissionEndpointsDoNotClassifyActivityAsOrdinary() {
        assertFalse(mission.ordinaryMission(null));
        assertFalse(mission.ordinaryMission(JSONObject.parseObject("{\"type\":\"ACTIVITY\"}")));
        assertTrue(mission.ordinaryMission(JSONObject.parseObject("{\"type\":\"DAILY\"}")));
    }
}
