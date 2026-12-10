import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #11 自选 UP（SPECIAL/FESCLASSIC）+ 定向保底官方字段。 */
public class T11fTest {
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
        JSONObject gacha = new JSONObject(true);
        JSONObject special = new JSONObject(true);
        JSONObject sp = new JSONObject(true);
        JSONObject up = new JSONObject(true);
        JSONArray six = new JSONArray();
        six.add("char_4133_logos");
        six.add("char_1019_siege2");
        JSONArray five = new JSONArray();
        five.add("char_421_crow");
        up.put("5", six);
        up.put("4", five);
        sp.put("upChar", up);
        special.put("SPECIAL_59_0_3", sp);
        gacha.put("special", special);

        JSONObject fes = new JSONObject(true);
        JSONObject fc = new JSONObject(true);
        JSONObject upc = new JSONObject(true);
        JSONArray sixc = new JSONArray();
        sixc.add("char_350_surtr");
        upc.put("5", sixc);
        fc.put("upChar", upc);
        fes.put("FESCLASSIC_73_0_1", fc);
        gacha.put("fesClassic", fes);

        JSONObject single = new JSONObject(true);
        JSONObject s1 = new JSONObject(true);
        s1.put("singleEnsureCnt", 149);
        s1.put("singleEnsureUse", false);
        s1.put("singleEnsureChar", "char_1042_phatm2");
        single.put("SINGLE_75_0_3", s1);
        gacha.put("single", single);

        JSONObject u = new JSONObject(true);
        u.put("gacha", gacha);
        return u;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> g = Class.forName("com.hypergryph.arknights.game.gacha");
        Method chosen = g.getDeclaredMethod("chosenUpChars", JSONObject.class, String.class, int.class);
        chosen.setAccessible(true);
        Method percent = g.getDeclaredMethod("chosenUpPercent", String.class, int.class);
        percent.setAccessible(true);
        Method readCnt = g.getDeclaredMethod("singleUpCounter", JSONObject.class, String.class);
        readCnt.setAccessible(true);
        Method writeCnt = g.getDeclaredMethod("setSingleUpCounter", JSONObject.class, String.class, int.class);
        writeCnt.setAccessible(true);
        Method markUsed = g.getDeclaredMethod("markSingleEnsureUsed", JSONObject.class, String.class);
        markUsed.setAccessible(true);

        JSONObject u = user();

        System.out.println("== 自选 UP 读取 ==");
        JSONArray sp6 = (JSONArray) chosen.invoke(null, u, "SPECIAL_59_0_3", 5);
        check("SPECIAL 6★ 自选 2 人", sp6.size() == 2 && sp6.contains("char_4133_logos"),
                sp6.toString());
        JSONArray sp5 = (JSONArray) chosen.invoke(null, u, "SPECIAL_59_0_3", 4);
        check("SPECIAL 5★ 自选 1 人", sp5.size() == 1, sp5.toString());
        JSONArray fc6 = (JSONArray) chosen.invoke(null, u, "FESCLASSIC_73_0_1", 5);
        check("FESCLASSIC 6★ 自选 1 人", fc6.size() == 1 && fc6.contains("char_350_surtr"), fc6.toString());
        JSONArray none = (JSONArray) chosen.invoke(null, u, "NORM_1_1", 5);
        check("普通池无自选", none.isEmpty(), "");

        System.out.println("\n== UP 占比 ==");
        check("SPECIAL 6★ → 100%", (double) percent.invoke(null, "SPECIAL_59_0_3", 5) == 1.0, "");
        check("SPECIAL 5★ → 50%", (double) percent.invoke(null, "SPECIAL_59_0_3", 4) == 0.5, "");
        check("FESCLASSIC 6★ → 50%", (double) percent.invoke(null, "FESCLASSIC_73_0_1", 5) == 0.5, "");
        check("FESCLASSIC 5★ → 50%", (double) percent.invoke(null, "FESCLASSIC_73_0_1", 4) == 0.5, "");
        check("普通池 → 0", (double) percent.invoke(null, "NORM_1_1", 5) == 0.0, "");

        System.out.println("\n== 定向保底官方字段 ==");
        check("读 singleEnsureCnt=149", (int) readCnt.invoke(null, u, "SINGLE_75_0_3") == 149, "");
        writeCnt.invoke(null, u, "SINGLE_75_0_3", 0);
        JSONObject node = u.getJSONObject("gacha").getJSONObject("single").getJSONObject("SINGLE_75_0_3");
        check("归零写回 singleEnsureCnt=0", node.getIntValue("singleEnsureCnt") == 0, "");
        check("归零同时 singleEnsureUse=false", !node.getBooleanValue("singleEnsureUse"), "");
        markUsed.invoke(null, u, "SINGLE_75_0_3");
        check("出货后 singleEnsureUse=true", node.getBooleanValue("singleEnsureUse"), "");
        check("保留 singleEnsureChar",
                "char_1042_phatm2".equals(node.getString("singleEnsureChar")), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
