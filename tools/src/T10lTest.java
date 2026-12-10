import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #10 三.3 技能专精：模板数据 + 跳级/上限/材料校验。 */
public class T10lTest {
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

    private static JSONArray lvlupTable(int tiers) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < tiers; i++) {
            JSONObject o = new JSONObject(true);
            JSONArray cost = new JSONArray();
            JSONObject c = new JSONObject(true);
            c.put("id", "30012");
            c.put("count", 6);
            cost.add(c);
            o.put("lvlUpCost", cost);
            arr.add(o);
        }
        return arr;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> cb = Class.forName("com.hypergryph.arknights.game.charBuild");
        Method max = cb.getDeclaredMethod("maxSkillLevel", JSONArray.class);
        max.setAccessible(true);
        Method can = cb.getDeclaredMethod("canUpgradeSkill", int.class, int.class, JSONArray.class);
        can.setAccessible(true);
        Method table = cb.getDeclaredMethod("skillLvlupTable", JSONObject.class, String.class);
        table.setAccessible(true);

        JSONArray three = lvlupTable(3);
        System.out.println("== 上限 ==");
        check("3 档 → 最高 4 级？(1+3=4)", (int) max.invoke(null, three) == 4, "" + max.invoke(null, three));
        check("null → 最高 1 级", (int) max.invoke(null, (Object) null) == 1, "");
        check("空表 → 最高 1 级", (int) max.invoke(null, new JSONArray()) == 1, "");

        System.out.println("\n== 逐级校验 ==");
        check("1 → 2 允许", (boolean) can.invoke(null, 1, 2, three), "");
        check("2 → 3 允许", (boolean) can.invoke(null, 2, 3, three), "");
        check("3 → 4 允许", (boolean) can.invoke(null, 3, 4, three), "");
        check("1 → 3 跳级拒绝", !(boolean) can.invoke(null, 1, 3, three), "");
        check("2 → 2 同级拒绝", !(boolean) can.invoke(null, 2, 2, three), "");
        check("4 → 5 超上限拒绝", !(boolean) can.invoke(null, 4, 5, three), "");
        check("1 → 100 拒绝", !(boolean) can.invoke(null, 1, 100, three), "");

        System.out.println("\n== 模板优先 ==");
        JSONArray tmplTable = lvlupTable(4);
        JSONObject tchar = new JSONObject(true);
        tchar.put("charId", "char_002_amiya");
        JSONObject tmpl = new JSONObject(true);
        JSONObject tmplNode = new JSONObject(true);
        tmplNode.put("allSkillLvlup", tmplTable);
        tmpl.put("char_1001_amiya2", tmplNode);
        tchar.put("tmpl", tmpl);
        tchar.put("currentTmpl", "char_1001_amiya2");
        JSONArray got = (JSONArray) table.invoke(null, tchar, "char_002_amiya");
        check("有 currentTmpl 时用模板的表（4 档）", got.size() == 4, "size=" + got.size());

        tchar.remove("currentTmpl");
        JSONArray got2 = (JSONArray) table.invoke(null, tchar, "char_002_amiya");
        check("无 currentTmpl 时回退原表", got2 == null || got2.size() != 4,
                got2 == null ? "null" : ("size=" + got2.size()));

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
