import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** #11 UP 权重：稀有度内按 UP 占比抽，且不污染卡池数组。 */
public class T11dTest {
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
        Class<?> g = Class.forName("com.hypergryph.arknights.game.gacha");
        Method pick = g.getDeclaredMethod("pickCharWithinRarity",
                List.class, List.class, double.class, Random.class);
        pick.setAccessible(true);
        Method upInfo = g.getDeclaredMethod("upInfoOf", JSONArray.class, int.class);
        upInfo.setAccessible(true);

        List<String> ups = new ArrayList<>();
        ups.add("char_up1");
        ups.add("char_up2");
        List<String> others = new ArrayList<>();
        others.add("char_a");
        others.add("char_b");

        // 统计 2 万次里 UP 的占比，期望接近 50%
        Random rnd = new Random(12345);
        int upHits = 0;
        int N = 20000;
        for (int i = 0; i < N; i++) {
            String id = (String) pick.invoke(null, ups, others, 0.5, rnd);
            if (id.startsWith("char_up")) {
                upHits++;
            }
        }
        double ratio = (double) upHits / N;
        check("UP 占比 ≈ 50%（实测 " + String.format("%.3f", ratio) + "）",
                Math.abs(ratio - 0.5) < 0.02, "");

        System.out.println("\n== 边界 ==");
        check("UP 空 → 只从 others 抽",
                ((String) pick.invoke(null, new ArrayList<String>(), others, 0.5, rnd)).startsWith("char_a")
                        || ((String) pick.invoke(null, new ArrayList<String>(), others, 0.5, rnd)).startsWith("char_b"), "");
        check("others 空 → 只从 UP 抽",
                ((String) pick.invoke(null, ups, new ArrayList<String>(), 0.5, rnd)).startsWith("char_up"), "");
        check("都空 → null", pick.invoke(null, new ArrayList<String>(), new ArrayList<String>(), 0.5, rnd) == null, "");
        String z1 = (String) pick.invoke(null, ups, others, 0.0, rnd);
        String z2 = (String) pick.invoke(null, ups, others, 0.0, rnd);
        check("upPercent=0 → 只出 others", z1.startsWith("char_a") || z1.startsWith("char_b"),
                "z1=" + z1 + " z2=" + z2);
        check("upPercent=1 → 只出 UP",
                ((String) pick.invoke(null, ups, others, 1.0, rnd)).startsWith("char_up"), "");

        System.out.println("\n== upInfoOf 解析 ==");
        JSONArray upCharInfo = new JSONArray();
        JSONObject one = new JSONObject(true);
        one.put("rarityRank", 5);
        one.put("percent", 0.5);
        JSONArray ids = new JSONArray();
        ids.add("char_x");
        one.put("charIdList", ids);
        upCharInfo.add(one);
        JSONObject info = (JSONObject) upInfo.invoke(null, upCharInfo, 5);
        check("6★ UP 占比 0.5", Math.abs(info.getDoubleValue("percent") - 0.5) < 1e-9, "");
        check("6★ UP 列表含 char_x", info.getJSONArray("ids").contains("char_x"), "");
        JSONObject info5 = (JSONObject) upInfo.invoke(null, upCharInfo, 4);
        check("5★ 无 UP → 占比 0 且列表空",
                info5.getDoubleValue("percent") == 0 && info5.getJSONArray("ids").isEmpty(), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
