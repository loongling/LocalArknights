import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #11 空消耗品桶不再误判为「持有」（月卡发奖 500 的根因）。 */
public class T11Test {
    private static int pass = 0, fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name + "   " + detail);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "   " + detail);
        }
    }

    public static void main(String[] argv) throws Exception {
        Class<?> g = Class.forName("com.hypergryph.arknights.core.work.consumableNumberG");
        Method isExist = g.getMethod("isExist", String.class, JSONObject.class);
        Method getInner = g.getMethod("getInnerObject", JSONObject.class);
        Method getNumber = g.getMethod("getInnerNumber", JSONObject.class);

        // 空桶：{"ap_supply_lt_80": {}}
        JSONObject consumable = new JSONObject(true);
        consumable.put("ap_supply_lt_80", new JSONObject(true));

        System.out.println("== 空桶 ==");
        check("isExist(空桶) 必须 false",
                !(boolean) isExist.invoke(null, "ap_supply_lt_80", consumable), "");
        check("getInnerObject(空桶) 返回 null 而非抛异常",
                getInner.invoke(null, consumable.getJSONObject("ap_supply_lt_80")) == null, "");
        check("getInnerNumber(空桶) 返回 -1",
                (int) getNumber.invoke(null, consumable.getJSONObject("ap_supply_lt_80")) == -1, "");

        // 有效桶：{"ap_supply_lt_80": {"1001": {"count": 3, "ts": 123}}}
        JSONObject slot = new JSONObject(true);
        slot.put("count", 3);
        slot.put("ts", 123);
        JSONObject wrapper = new JSONObject(true);
        wrapper.put("1001", slot);
        consumable.put("ap_supply_lt_80", wrapper);

        System.out.println("\n== 有效槽位 ==");
        check("isExist(有效) true", (boolean) isExist.invoke(null, "ap_supply_lt_80", consumable), "");
        JSONObject inner = (JSONObject) getInner.invoke(null, wrapper);
        check("getInnerObject 拿到 count=3", inner != null && inner.getIntValue("count") == 3,
                inner == null ? "null" : String.valueOf(inner.getIntValue("count")));
        check("getInnerNumber = 1001", (int) getNumber.invoke(null, wrapper) == 1001, "");

        // 两槽位，第一个空壳 count=0，第二个有效
        JSONObject emptySlot = new JSONObject(true);
        emptySlot.put("count", 0);
        emptySlot.put("ts", 1);
        JSONObject good = new JSONObject(true);
        good.put("count", 5);
        good.put("ts", 2);
        JSONObject multi = new JSONObject(true);
        multi.put("1001", emptySlot);
        multi.put("1002", good);
        System.out.println("\n== 多槽位优先有效 ==");
        JSONObject picked = (JSONObject) getInner.invoke(null, multi);
        check("跳过 count=0 空壳，取 count=5", picked != null && picked.getIntValue("count") == 5,
                picked == null ? "null" : String.valueOf(picked.getIntValue("count")));
        check("getInnerNumber 取 1002", (int) getNumber.invoke(null, multi) == 1002, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
