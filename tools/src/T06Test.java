import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #02/#06 状态型任务 evaluateValue 覆盖测试。 */
public class T06Test {
    private static int pass = 0, fail = 0;
    private static Class<?> MH;
    private static Method EVAL;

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
        u.put("status", new JSONObject(true));
        JSONObject troop = new JSONObject(true);
        troop.put("chars", new JSONObject(true));
        u.put("troop", troop);
        u.put("dungeon", new JSONObject(true));
        JSONObject building = new JSONObject(true);
        building.put("rooms", new JSONObject(true));
        u.put("building", building);
        return u;
    }

    private static void addChar(JSONObject u, String key, int level, int evolve, int potential,
                                int mainSkill, int specLevel, int favor) {
        JSONObject c = new JSONObject(true);
        c.put("level", level);
        c.put("evolvePhase", evolve);
        c.put("potentialRank", potential);
        c.put("mainSkillLvl", mainSkill);
        c.put("favorPoint", favor);
        JSONArray skills = new JSONArray();
        JSONObject s = new JSONObject(true);
        s.put("specializeLevel", specLevel);
        skills.add(s);
        c.put("skills", skills);
        u.getJSONObject("troop").getJSONObject("chars").put(key, c);
    }

    private static JSONObject entry(String template, String... params) {
        JSONObject e = new JSONObject(true);
        e.put("template", template);
        JSONArray p = new JSONArray();
        for (String s : params) {
            p.add(s);
        }
        e.put("param", p);
        return e;
    }

    private static int eval(JSONObject u, JSONObject e) throws Exception {
        return (int) EVAL.invoke(null, u, e);
    }

    public static void main(String[] argv) throws Exception {
        MH = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        EVAL = MH.getMethod("evaluateValue", JSONObject.class, JSONObject.class);

        System.out.println("== CompleteStage ==");
        JSONObject u1 = user();
        JSONObject stages = new JSONObject(true);
        JSONObject st = new JSONObject(true);
        st.put("completeTimes", 2);
        st.put("state", 3);
        stages.put("main_00-01#f#", st);
        u1.getJSONObject("dungeon").put("stages", stages);
        check("通关次数达标", eval(u1, entry("CompleteStage", "0", "main_00-01#f#", "1")) == 1, "");
        check("未通关为 0", eval(u1, entry("CompleteStage", "0", "main_00-02", "1")) == 0, "");

        System.out.println("\n== UpgradePlayer ==");
        JSONObject u2 = user();
        u2.getJSONObject("status").put("level", 30);
        check("等级 30 达标", eval(u2, entry("UpgradePlayer", "0", "30")) >= 30, "");
        check("等级 31 需求未达", eval(u2, entry("UpgradePlayer", "0", "31")) < 31, "");

        System.out.println("\n== 精英化 / 潜能 / 技能 / 专精 ==");
        JSONObject u3 = user();
        addChar(u3, "c1", 20, 1, 1, 3, 2, 26);
        check("EvolveChar 精1", eval(u3, entry("EvolveChar", "1", "1", "1")) == 1, "");
        check("EvolveChar 精2 未达", eval(u3, entry("EvolveChar", "1", "1", "2")) == 0, "");
        check("BoostPotential 潜能2", eval(u3, entry("BoostPotential", "1", "1", "2")) == 1, "");
        check("BoostPotential 潜能3 未达", eval(u3, entry("BoostPotential", "1", "1", "3")) == 0, "");
        check("UpgradeSkill Rank3", eval(u3, entry("UpgradeSkill", "1", "3")) == 1, "");
        check("UpgradeSkill Rank5 未达", eval(u3, entry("UpgradeSkill", "1", "5")) == 0, "");
        check("UpgradeSpecialization 专精2", eval(u3, entry("UpgradeSpecialization", "1", "2")) == 1, "");
        check("UpgradeSpecialization 专精3 未达", eval(u3, entry("UpgradeSpecialization", "1", "3")) == 0, "");

        System.out.println("\n== 信赖 ==");
        check("信赖 26 点 → 10%", eval(u3, entry("CharIntimacy", "0", "1", "10")) == 1, "");
        check("信赖 100% 未达", eval(u3, entry("CharIntimacy", "0", "1", "100")) == 0, "");

        System.out.println("\n== 宿舍氛围 ==");
        JSONObject u4 = user();
        JSONObject dorms = new JSONObject(true);
        JSONObject d1 = new JSONObject(true);
        d1.put("comfort", 3000);
        dorms.put("slot_1", d1);
        u4.getJSONObject("building").getJSONObject("rooms").put("DORMITORY", dorms);
        check("宿舍总氛围 3000", eval(u4, entry("DiyComfort", "1", "3000")) >= 3000, "");
        check("宿舍总氛围 5000 未达", eval(u4, entry("DiyComfort", "1", "5000")) < 5000, "");
        check("单间氛围 4000 未达", eval(u4, entry("DiyComfort", "0", "1", "4000")) == 0, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
