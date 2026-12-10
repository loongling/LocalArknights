import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 贸易站订单类型跟随 strategy（O_GOLD / O_DIAMOND）。 */
public class T19Test {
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
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        Method one = b.getDeclaredMethod("makeOneTradingOrder", int.class, String.class);
        one.setAccessible(true);
        Method many = b.getDeclaredMethod("makeTradingOrders", int.class, String.class);
        many.setAccessible(true);

        System.out.println("== 订单类型跟随 strategy ==");
        JSONObject gold = (JSONObject) one.invoke(null, 1, "O_GOLD");
        check("O_GOLD → type=O_GOLD", "O_GOLD".equals(gold.getString("type")),
                gold.getString("type"));
        check("O_GOLD → gain 4001 / GOLD / 1000",
                "4001".equals(gold.getJSONObject("gain").getString("id"))
                        && "GOLD".equals(gold.getJSONObject("gain").getString("type"))
                        && gold.getJSONObject("gain").getIntValue("count") == 1000,
                gold.getJSONObject("gain").toJSONString());

        JSONObject dia = (JSONObject) one.invoke(null, 1, "O_DIAMOND");
        check("O_DIAMOND → type=O_DIAMOND", "O_DIAMOND".equals(dia.getString("type")),
                dia.getString("type"));
        check("O_DIAMOND → gain 4002 / DIAMOND_SHD",
                "4002".equals(dia.getJSONObject("gain").getString("id"))
                        && "DIAMOND_SHD".equals(dia.getJSONObject("gain").getString("type")),
                dia.getJSONObject("gain").toJSONString());
        check("O_DIAMOND 交付仍是赤金 3003",
                "3003".equals(dia.getJSONArray("delivery").getJSONObject(0).getString("id")),
                dia.getJSONArray("delivery").toJSONString());

        check("strategy 为 null 时回落 O_GOLD",
                "O_GOLD".equals(((JSONObject) one.invoke(null, 1, (Object) null)).getString("type")),
                "");

        System.out.println("\n== 批量生成 ==");
        JSONArray arr = (JSONArray) many.invoke(null, 3, "O_DIAMOND");
        check("makeTradingOrders(3, O_DIAMOND) 生成 3 单", arr.size() == 3, "" + arr.size());
        boolean allDia = true;
        for (int i = 0; i < arr.size(); i++) {
            if (!"O_DIAMOND".equals(arr.getJSONObject(i).getString("type"))) {
                allDia = false;
            }
        }
        check("3 单全是 O_DIAMOND", allDia, "");

        System.out.println("\n== 源码断言 ==");
        String src = new String(Files.readAllBytes(Paths.get(System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/building.java")), StandardCharsets.UTF_8);
        check("advanceTrading 按房间 strategy 出单",
                src.contains("makeOneTradingOrder(++maxInst, node.getString(\"strategy\"))"), "");
        check("有配置覆盖入口 tradingOrderCfg", src.contains("tradingOrderCfg("), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
