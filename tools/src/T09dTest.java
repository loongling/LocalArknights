import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #09 时装自选凭证兑换。 */
public class T09dTest {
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
        // 测试环境手动加载需要的表
        app.getField("itemTable").set(null, loadJson("/data/excel/item_table.json").getJSONObject("items"));
        JSONObject skinAll = loadJson("/data/excel/skin_table.json");
        app.getField("skinTable").set(null, skinAll.getJSONObject("charSkins"));
        app.getField("skinGoodList").set(null, loadJson("/data/shop/SkinGoodList.json"));

        Class<?> depot = Class.forName("com.hypergryph.arknights.game.depot");
        Method apply = depot.getMethod("applyUseVoucherSkin",
                JSONObject.class, String.class, String.class, String.class);

        JSONArray goods = loadJson("/data/shop/SkinGoodList.json").getJSONArray("goodList");
        String skinId = goods.getJSONObject(0).getString("skinId");
        String voucherId = "voucher_skin";

        // 构造用户
        JSONObject user = new JSONObject(true);
        JSONObject consumable = new JSONObject(true);
        JSONObject stack = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("count", 1);
        stack.put("3001", slot);
        consumable.put(voucherId, stack);
        user.put("consumable", consumable);
        JSONObject skin = new JSONObject(true);
        skin.put("characterSkins", new JSONObject(true));
        skin.put("skinTs", new JSONObject(true));
        user.put("skin", skin);

        System.out.println("== 正常兑换 ==");
        JSONObject ok = (JSONObject) apply.invoke(null, user, voucherId, "3001", skinId);
        check("兑换成功", !ok.containsKey("error"), ok.containsKey("error") ? ok.getString("error") : "");
        check("券已扣除（0）",
                user.getJSONObject("consumable").getJSONObject(voucherId)
                        .getJSONObject("3001").getIntValue("count") == 0, "");
        check("皮肤已入库",
                user.getJSONObject("skin").getJSONObject("characterSkins").containsKey(skinId), "");
        check("skinTs 已写入",
                user.getJSONObject("skin").getJSONObject("skinTs").containsKey(skinId), "");

        System.out.println("\n== 异常路径 ==");
        JSONObject user2 = new JSONObject(true);
        JSONObject c2 = new JSONObject(true);
        JSONObject s2 = new JSONObject(true);
        JSONObject sl2 = new JSONObject(true);
        sl2.put("count", 1);
        s2.put("3001", sl2);
        c2.put(voucherId, s2);
        user2.put("consumable", c2);
        JSONObject sk2 = new JSONObject(true);
        sk2.put("characterSkins", new JSONObject(true));
        sk2.put("skinTs", new JSONObject(true));
        user2.put("skin", sk2);

        JSONObject bad1 = (JSONObject) apply.invoke(null, user2, "ap_supply_lt_80", "3001", skinId);
        check("非时装券被拒", bad1.containsKey("error"), bad1.getString("error"));

        JSONObject bad2 = (JSONObject) apply.invoke(null, user2, voucherId, "3001", "skin_not_exist");
        check("未知时装被拒", bad2.containsKey("error"), bad2.getString("error"));

        JSONObject bad3 = (JSONObject) apply.invoke(null, user2, voucherId, "3001", "char_285_medic2#1");
        check("不在售时装被拒", bad3.containsKey("error"), bad3.getString("error"));

        // 重复兑换
        JSONObject ok2 = (JSONObject) apply.invoke(null, user2, voucherId, "3001", skinId);
        check("首次兑换成功", !ok2.containsKey("error"), "");
        // 券已用完
        JSONObject bad4 = (JSONObject) apply.invoke(null, user2, voucherId, "3001", skinId);
        check("券用完被拒", bad4.containsKey("error"), bad4.getString("error"));

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
