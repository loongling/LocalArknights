import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #10 精二直升券 / 等级券：类型与星级校验、精二直升目标阶段。 */
public class T10dTest {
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

    private static JSONObject loadJson(String rel) throws Exception {
        String path = System.getProperty("user.dir") + rel;
        return JSONObject.parseObject(new String(
                java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                java.nio.charset.StandardCharsets.UTF_8));
    }

    public static void main(String[] argv) throws Exception {
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        app.getField("itemTable").set(null, loadJson("/data/excel/item_table.json").getJSONObject("items"));
        app.getField("characterJson").set(null, loadJson("/data/excel/character_table.json"));

        Class<?> cb = Class.forName("com.hypergryph.arknights.game.charBuild");
        Method vr = cb.getDeclaredMethod("voucherRarity", String.class);
        vr.setAccessible(true);
        Method dest = cb.getDeclaredMethod("destPhaseForEliteVoucher", int.class, int.class);
        dest.setAccessible(true);
        Method check1 = cb.getDeclaredMethod("checkTrainingVoucher", String.class, String.class, JSONObject.class);
        check1.setAccessible(true);

        System.out.println("== 券星级解析 ==");
        check("VOUCHER_ELITE_II_6 → 6", (int) vr.invoke(null, "VOUCHER_ELITE_II_6") == 6, "");
        check("VOUCHER_LEVELMAX_5 → 5", (int) vr.invoke(null, "VOUCHER_LEVELMAX_5") == 5, "");
        check("VOUCHER_SKILL_SPECIALLEVELMAX_4 → 4",
                (int) vr.invoke(null, "VOUCHER_SKILL_SPECIALLEVELMAX_4") == 4, "");
        check("MATERIAL → -1", (int) vr.invoke(null, "MATERIAL") == -1, "");
        check("null → -1", (int) vr.invoke(null, (Object) null) == -1, "");

        System.out.println("\n== 精二直升目标阶段 ==");
        check("精0 + 上限2 → 直接精二", (int) dest.invoke(null, 0, 2) == 2, "");
        check("精1 + 上限2 → 精二", (int) dest.invoke(null, 1, 2) == 2, "");
        check("精0 + 上限1 → 封顶精一", (int) dest.invoke(null, 0, 1) == 1, "");
        check("精2 + 上限2 → 精二", (int) dest.invoke(null, 2, 2) == 2, "");

        System.out.println("\n== 券类型/星级校验 ==");
        JSONObject six = new JSONObject(true);
        six.put("charId", "char_002_amiya");       // 5★
        JSONObject six6 = new JSONObject(true);
        six6.put("charId", "char_350_surtr");      // 6★

        check("理智药不能当精二券",
                check1.invoke(null, "ap_supply_lt_80", "VOUCHER_ELITE_II", six) != null, "");
        String err5 = (String) check1.invoke(null, "voucher_elite_II_6", "VOUCHER_ELITE_II", six);
        check("6★ 券给 5★ 干员 → 拒绝", err5 != null && err5.contains("星级"), String.valueOf(err5));
        check("6★ 券给 6★ 干员 → 通过",
                check1.invoke(null, "voucher_elite_II_6", "VOUCHER_ELITE_II", six6) == null, "");
        check("等级券不能当精二券",
                check1.invoke(null, "voucher_levelmax_6", "VOUCHER_ELITE_II", six6) != null, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
