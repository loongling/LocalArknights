import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #09 干员寻访凭证（VOUCHER_CGACHA）：选人入库 + 扣券。 */
public class T09bTest {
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
        // 测试环境不跑 loadData()，手动加载角色表（processArray 建号需要）
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        String charTablePath = System.getProperty("user.dir") + "/data/excel/character_table.json";
        JSONObject charTable = JSONObject.parseObject(new String(
                java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(charTablePath)),
                java.nio.charset.StandardCharsets.UTF_8));
        app.getField("characterJson").set(null, charTable);

        Class<?> voucherTable = Class.forName("com.hypergryph.arknights.core.voucher.VoucherTable");
        voucherTable.getMethod("load").invoke(null);
        Method itemListOf = voucherTable.getMethod("itemList", String.class);

        // 找一张带 itemList 的干员券
        String voucherId = null;
        JSONArray allowed = null;
        Class<?> vt = voucherTable;
        java.lang.reflect.Field f = vt.getDeclaredField("vouchers");
        f.setAccessible(true);
        JSONObject vouchers = (JSONObject) f.get(null);
        for (String id : vouchers.keySet()) {
            JSONObject meta = vouchers.getJSONObject(id);
            JSONArray list = meta.getJSONArray("itemList");
            if (list != null && !list.isEmpty() && "CHAR".equals(list.getJSONObject(0).getString("type"))) {
                voucherId = id;
                allowed = list;
                break;
            }
        }
        check("找到干员券样本", voucherId != null, String.valueOf(voucherId));
        if (voucherId == null) {
            System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
            System.exit(fail > 0 ? 1 : 0);
        }
        String charId = allowed.getJSONObject(0).getString("id");

        JSONObject user = new JSONObject(true);
        JSONObject consumable = new JSONObject(true);
        JSONObject stack = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("count", 1);
        stack.put("2001", slot);
        consumable.put(voucherId, stack);
        user.put("consumable", consumable);
        user.put("inventory", new JSONObject(true));
        JSONObject troop = new JSONObject(true);
        troop.put("chars", new JSONObject(true));
        troop.put("charGroup", new JSONObject(true));
        user.put("troop", troop);
        JSONObject building = new JSONObject(true);
        building.put("chars", new JSONObject(true));
        user.put("building", building);
        JSONObject status = new JSONObject(true);
        status.put("hggShard", 0);
        status.put("lggShard", 0);
        status.put("gold", 0);
        user.put("status", status);
        user.put("dexNav", new JSONObject(true));

        Class<?> depot = Class.forName("com.hypergryph.arknights.game.depot");
        Method apply = depot.getMethod("applyVoucherGacha",
                JSONObject.class, String.class, String.class, String.class);

        // 1) 非券内干员 → 报错
        JSONObject bad = (JSONObject) apply.invoke(null, user, voucherId, "2001", "char_not_in_list");
        check("券外干员被拒绝", bad.containsKey("error"), bad.getString("error"));

        // 2) 券内干员 → 成功
        JSONObject ok = (JSONObject) apply.invoke(null, user, voucherId, "2001", charId);
        check("券内干员发放成功", !ok.containsKey("error"),
                ok.containsKey("error") ? ok.getString("error") : "ok");
        int left = user.getJSONObject("consumable").getJSONObject(voucherId)
                .getJSONObject("2001").getIntValue("count");
        check("券已扣除（count=0）", left == 0, "left=" + left);
        int got = user.getJSONObject("troop").getJSONObject("chars").size();
        check("干员已入库", got >= 1, "chars=" + got);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
