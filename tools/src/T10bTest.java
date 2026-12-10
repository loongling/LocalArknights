import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** 每池抽卡状态维护（gacha.normal / gacha.limit），含别名污染检查。 */
public class T10bTest {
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

    private static JSONObject user() {
        JSONObject u = new JSONObject(true);
        JSONObject g = new JSONObject(true);
        g.put("normal", new JSONObject(true));
        g.put("limit", new JSONObject(true));
        JSONObject nb = new JSONObject(true);
        nb.put("cnt", 21);
        g.put("newbee", nb);
        u.put("gacha", g);
        return u;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> g = Class.forName("com.hypergryph.arknights.game.gacha");
        Method touch = g.getDeclaredMethod("touchPoolGachaState", JSONObject.class, String.class, int.class);
        touch.setAccessible(true);

        JSONObject u = user();
        touch.invoke(null, u, "NORM_1_1", 1);
        touch.invoke(null, u, "NORM_1_1", 1);
        touch.invoke(null, u, "SINGLE_80_0_1", 10);
        touch.invoke(null, u, "LIMITED_9", 1);

        JSONObject normal = u.getJSONObject("gacha").getJSONObject("normal");
        JSONObject limit = u.getJSONObject("gacha").getJSONObject("limit");

        int norm = normal.getJSONObject("NORM_1_1").getIntValue("cnt");
        int single = normal.getJSONObject("SINGLE_80_0_1").getIntValue("cnt");
        int lim = limit.getJSONObject("LIMITED_9").getIntValue("cnt");

        check("NORM 池连抽 2 次 → cnt=2", norm == 2, "cnt=" + norm);
        check("十连 → cnt=10", single == 10, "cnt=" + single);
        check("LIMITED 进 limit 桶", lim == 1, "cnt=" + lim);
        check("各池对象独立（无别名污染）",
                normal.getJSONObject("NORM_1_1") != normal.getJSONObject("SINGLE_80_0_1"), "");

        JSONObject node = normal.getJSONObject("NORM_1_1");
        check("节点含 maxCnt/avail/rarity",
                node.containsKey("maxCnt") && node.containsKey("avail") && node.containsKey("rarity"),
                node.keySet().toString());

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
