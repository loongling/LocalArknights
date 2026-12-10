import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #11 标准选调 150 抽定向保底。 */
public class T11eTest {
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

    private static JSONObject upInfo() {
        JSONArray list = new JSONArray();
        JSONObject up = new JSONObject(true);
        up.put("rarityRank", 5);
        up.put("percent", 0.5);
        JSONArray ids = new JSONArray();
        ids.add("char_up6");
        up.put("charIdList", ids);
        list.add(up);
        return new JSONObject(new java.util.HashMap<String, Object>() {{
            put("perCharList", list);
        }});
    }

    public static void main(String[] argv) throws Exception {
        Class<?> g = Class.forName("com.hypergryph.arknights.game.gacha");
        Method should = g.getDeclaredMethod("shouldForceUpSixStar", int.class);
        should.setAccessible(true);
        Method isUp = g.getDeclaredMethod("isUpChar", JSONArray.class, String.class, int.class);
        isUp.setAccessible(true);
        Method getCounter = g.getDeclaredMethod("singleUpCounter", JSONObject.class, String.class);
        getCounter.setAccessible(true);
        Method setCounter = g.getDeclaredMethod("setSingleUpCounter", JSONObject.class, String.class, int.class);
        setCounter.setAccessible(true);

        System.out.println("== 阈值判定 ==");
        check("149 抽 → 不强制", !(boolean) should.invoke(null, 149), "");
        check("150 抽 → 强制", (boolean) should.invoke(null, 150), "");
        check("200 抽 → 强制", (boolean) should.invoke(null, 200), "");

        System.out.println("\n== UP 识别 ==");
        JSONArray list = upInfo().getJSONArray("perCharList");
        check("char_up6 是 6★ UP", (boolean) isUp.invoke(null, list, "char_up6", 5), "");
        check("其它干员不是 UP", !(boolean) isUp.invoke(null, list, "char_other", 5), "");
        check("同 id 但按 5★ 档查 → 不是", !(boolean) isUp.invoke(null, list, "char_up6", 4), "");
        check("null 列表安全", !(boolean) isUp.invoke(null, null, "char_up6", 5), "");

        System.out.println("\n== 计数读写 ==");
        JSONObject user = new JSONObject(true);
        JSONObject gacha = new JSONObject(true);
        user.put("gacha", gacha);
        check("初始为 0", (int) getCounter.invoke(null, user, "SINGLE_80_0_1") == 0, "");
        setCounter.invoke(null, user, "SINGLE_80_0_1", 42);
        check("写入 42 后读回", (int) getCounter.invoke(null, user, "SINGLE_80_0_1") == 42, "");
        setCounter.invoke(null, user, "SINGLE_80_0_1", -5);
        check("负数被钳到 0", (int) getCounter.invoke(null, user, "SINGLE_80_0_1") == 0, "");
        check("计数落在 gacha.single 下",
                user.getJSONObject("gacha").getJSONObject("single")
                        .containsKey("SINGLE_80_0_1"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
