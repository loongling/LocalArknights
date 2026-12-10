import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #05 guideV3Value("SHOP") 只统计凭证商店。 */
public class T05bTest {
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

    private static JSONObject shopNode(String goodId, int count) {
        JSONObject info = new JSONObject(true);
        JSONArray arr = new JSONArray();
        JSONObject g = new JSONObject(true);
        g.put("id", goodId);
        g.put("count", count);
        arr.add(g);
        info.put("info", arr);
        return info;
    }

    private static void run(String label, JSONObject shop, int expectLow, int expectHigh)
            throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method ev = mh.getMethod("guideV3Value", JSONObject.class, JSONObject.class);
        JSONObject user = new JSONObject(true);
        user.put("shop", shop);
        JSONObject def = new JSONObject(true);
        def.put("jumpType", "SHOP");
        def.put("description", "在凭证交易所购买1次商品");
        int v = (int) ev.invoke(null, user, def);
        check(label + " → " + expectLow + ".." + expectHigh, v >= expectLow && v <= expectHigh,
                "val=" + v);
    }

    public static void main(String[] argv) throws Exception {
        System.out.println("== 只有 GP（组合包商城）==");
        JSONObject s1 = new JSONObject(true);
        s1.put("GP", shopNode("GP_Once_206", 1));
        run("买礼包不算凭证商店购买", s1, 0, 0);

        System.out.println("\n== 只有 SOCIAL（信用商店）==");
        JSONObject s2 = new JSONObject(true);
        s2.put("SOCIAL", shopNode("SOCIAL_1", 3));
        run("信用商店不算凭证商店购买", s2, 0, 0);

        System.out.println("\n== 凭证商店 LS ==");
        JSONObject s3 = new JSONObject(true);
        s3.put("LS", shopNode("LS_1", 1));
        run("LS 购买算", s3, 1, 1);

        System.out.println("\n== 凭证商店 CLASSIC ==");
        JSONObject s4 = new JSONObject(true);
        s4.put("CLASSIC", shopNode("CLASSIC_1", 1));
        run("CLASSIC 购买算", s4, 1, 1);

        System.out.println("\n== 混合：GP + LS ==");
        JSONObject s5 = new JSONObject(true);
        s5.put("GP", shopNode("GP_Once_206", 5));
        s5.put("LS", shopNode("LS_1", 1));
        run("只靠 LS 命中", s5, 1, 1);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
