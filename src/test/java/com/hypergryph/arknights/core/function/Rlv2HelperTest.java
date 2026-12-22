package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Rlv2HelperTest {

    /** 与 roguelike_topic_table 相同的形态：每级所需分数随等级递增 */
    private static JSONArray milestones(int... tokenNums) {
        JSONArray list = new JSONArray();
        for (int tokenNum : tokenNums) {
            JSONObject one = new JSONObject(true);
            one.put("tokenNum", tokenNum);
            list.add(one);
        }
        return list;
    }

    private static final JSONArray LEVELS = milestones(200, 400, 625, 875, 1275, 1675);

    @Test
    void buysExactlyTheRequestedLevels() {
        assertEquals(200, Rlv2Helper.bpPointAfterBuy(LEVELS, 0, 1));
        assertEquals(625, Rlv2Helper.bpPointAfterBuy(LEVELS, 400, 1));
        assertEquals(1275, Rlv2Helper.bpPointAfterBuy(LEVELS, 200, 4));
        assertEquals(1675, Rlv2Helper.bpPointAfterBuy(LEVELS, 0, 6));
    }

    @Test
    void keepsProgressInsideTheCurrentLevelUpToTheCap() {
        assertEquals(350, Rlv2Helper.bpPointAfterBuy(LEVELS, 150, 1));
        assertEquals(975, Rlv2Helper.bpPointAfterBuy(LEVELS, 500, 2));
        assertEquals(1675, Rlv2Helper.bpPointAfterBuy(LEVELS, 1400, 1));
    }

    @Test
    void rejectsInvalidPurchases() {
        assertEquals(-1, Rlv2Helper.bpPointAfterBuy(LEVELS, 1275, 2));
        assertEquals(-1, Rlv2Helper.bpPointAfterBuy(LEVELS, 1675, 1));
        assertEquals(-1, Rlv2Helper.bpPointAfterBuy(LEVELS, 0, 0));
        assertEquals(-1, Rlv2Helper.bpPointAfterBuy(null, 0, 1));
    }
}
