package com.hypergryph.arknights.core.work;

import com.alibaba.fastjson.JSONObject;

public class consumableNumberG {
    public static int nextItemNumber(JSONObject consumable) {
        if (consumable == null || consumable.isEmpty()) {
            return 0;
        }
        int max = -1;
        for (Object v : consumable.values()) {
            if (!(v instanceof JSONObject)) {
                continue;
            }
            JSONObject itemObj = (JSONObject) v;
            for (String key : itemObj.keySet()) {
                try {
                    int n = Integer.parseInt(key);
                    if (n > max) {
                        max = n;
                    }
                } catch (NumberFormatException ignored) {
                    // 非数字 key 跳过
                }
            }
        }
        return max + 1;
    }

    /**
     * 是否真的持有该消耗品。
     * <p>
     * 注意：不能只判断 containsKey —— 存档里可能存在空对象桶（如 "ap_supply_lt_80": {}），
     * 只看 containsKey 会返回 true，随后 getInnerObject 返回 null，
     * 调用方读 count 直接 NullPointerException（月卡发首日奖励即踩此坑，表现为 HTTP 500）。
     */
    public static boolean isExist(String itemId, JSONObject consumable) {
        if (consumable == null || itemId == null) {
            return false;
        }
        JSONObject wrapper = consumable.getJSONObject(itemId);
        if (wrapper == null || wrapper.isEmpty()) {
            return false;
        }
        for (String key : wrapper.keySet()) {
            Object v = wrapper.get(key);
            if (v instanceof JSONObject && ((JSONObject) v).containsKey("count")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取桶内的槽位对象；优先返回 count &gt; 0 的有效槽位，避免命中空壳槽位。
     */
    public static JSONObject getInnerObject(JSONObject wrapper) {
        if (wrapper == null || wrapper.isEmpty()) {
            return null;
        }
        JSONObject fallback = null;
        for (String key : wrapper.keySet()) {
            Object v = wrapper.get(key);
            if (!(v instanceof JSONObject)) {
                continue;
            }
            JSONObject slot = (JSONObject) v;
            if (slot.getIntValue("count") > 0) {
                return slot;
            }
            if (fallback == null && slot.containsKey("count")) {
                fallback = slot;
            }
        }
        return fallback;
    }

    /**
     * 取桶内槽位对应的 instId（数字 key）；优先返回 count &gt; 0 的有效槽位，取不到返回 -1。
     */
    public static int getInnerNumber(JSONObject wrapper) {
        if (wrapper == null || wrapper.isEmpty()) {
            return -1;
        }
        int fallback = -1;
        for (String key : wrapper.keySet()) {
            Object v = wrapper.get(key);
            if (!(v instanceof JSONObject)) {
                continue;
            }
            int n;
            try {
                n = Integer.parseInt(key);
            } catch (NumberFormatException e) {
                continue;
            }
            if (((JSONObject) v).getIntValue("count") > 0) {
                return n;
            }
            if (fallback < 0) {
                fallback = n;
            }
        }
        return fallback;
    }
}
