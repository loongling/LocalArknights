import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #09 随机材料券批量开启：count 张各抽一次并按 id 汇总。 */
public class T09Test {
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
        Class<?> depot = Class.forName("com.hypergryph.arknights.game.depot");
        Class<?> voucherTable = Class.forName("com.hypergryph.arknights.core.voucher.VoucherTable");

        Method poolOf = voucherTable.getMethod("pool", String.class);
        // 服务器启动时会 load()，测试里要手动触发
        voucherTable.getMethod("load").invoke(null);
        // 直接用已知带 pool 的随机材料券
        String voucherId = "randomMaterialRune_0";
        Object pool = poolOf.invoke(null, voucherId);
        check("找到随机材料券样本", pool instanceof JSONArray && !((JSONArray) pool).isEmpty(),
                voucherId + " poolSize=" + (pool instanceof JSONArray ? ((JSONArray) pool).size() : -1));
        if (voucherId == null) {
            System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
            System.exit(fail > 0 ? 1 : 0);
        }

        JSONObject user = new JSONObject(true);
        JSONObject consumable = new JSONObject(true);
        JSONObject stack = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("count", 5);
        stack.put("1001", slot);
        consumable.put(voucherId, stack);
        user.put("consumable", consumable);
        user.put("inventory", new JSONObject(true));

        Method apply = depot.getMethod("applyUseVoucher",
                JSONObject.class, String.class, String.class, int.class, JSONArray.class, boolean.class);
        JSONObject out = (JSONObject) apply.invoke(null, user, voucherId, "1001", 5, null, true);

        if (out.containsKey("error")) {
            check("批量开启不报错", false, out.getString("error"));
        } else {
            check("批量开启不报错", true, "");
            // 校验发出的总份数 >= count（每张券至少 1 份）
            int total = 0;
            JSONArray items = out.getJSONArray("itemGet");
            if (items == null) {
                items = out.getJSONArray("items");
            }
            if (items == null) {
                items = out.getJSONArray("rewards");
            }
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    total += items.getJSONObject(i).getIntValue("count");
                }
            }
            int leftCount = user.getJSONObject("consumable").getJSONObject(voucherId)
                    .getJSONObject("1001").getIntValue("count");
            check("扣掉 5 张券", leftCount == 0, "left=" + leftCount);
            check("发放份数 >= 5（原先只发 1 份）", total >= 5,
                    "total=" + total + " keys=" + out.keySet() + " items=" + items);
        }

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static JSONObject ArknightsApplication_itemTable() throws Exception {
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        Object t = app.getField("itemTable").get(null);
        if (t == null) {
            return new JSONObject(true);
        }
        return (JSONObject) t;
    }
}
