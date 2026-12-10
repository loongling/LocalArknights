import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #03 精英化后见习等级任务判定。 */
public class T03Test {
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

    /** 构造 user：troop.chars.<k> = {level, evolvePhase, mainSkillLvl} */
    private static JSONObject user(int level, int evolve) {
        JSONObject u = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject chars = new JSONObject(true);
        JSONObject c = new JSONObject(true);
        c.put("level", level);
        c.put("evolvePhase", evolve);
        c.put("mainSkillLvl", 1);
        chars.put("charInst1", c);
        troop.put("chars", chars);
        u.put("troop", troop);
        u.put("dungeon", new JSONObject(true));
        u.put("status", new JSONObject(true));
        return u;
    }

    private static JSONObject def(String desc) {
        JSONObject d = new JSONObject(true);
        d.put("jumpType", "CHAR_REPO");
        d.put("description", desc);
        return d;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method gv = mh.getMethod("guideV3Value", JSONObject.class, JSONObject.class);

        String level10 = "将任意1名干员等级提升至10级";
        String elite1Lv20 = "将任意1名干员精英1阶段等级提升至20级";

        System.out.println("== 纯等级要求 ==");
        check("等级5/精0 → 未达成",
                (int) gv.invoke(null, user(5, 0), def(level10)) == 0, "");
        check("等级10/精0 → 达成",
                (int) gv.invoke(null, user(10, 0), def(level10)) == 1, "");
        check("等级1/精1 → 视为达成（关键修复）",
                (int) gv.invoke(null, user(1, 1), def(level10)) == 1, "evolve=1 level=1");
        check("等级1/精2 → 视为达成",
                (int) gv.invoke(null, user(1, 2), def(level10)) == 1, "evolve=2 level=1");

        System.out.println("\n== 精英阶段+等级要求 ==");
        check("精1 lv20 → 达成",
                (int) gv.invoke(null, user(20, 1), def(elite1Lv20)) == 1, "");
        check("精1 lv10 → 未达成",
                (int) gv.invoke(null, user(10, 1), def(elite1Lv20)) == 0, "");
        check("精2 lv1 → 视为达成（阶段更高）",
                (int) gv.invoke(null, user(1, 2), def(elite1Lv20)) == 1, "evolve=2 > need=1");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
