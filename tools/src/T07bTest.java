import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #07 组标记时机 + 存档自愈。 */
public class T07bTest {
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

    private static JSONObject node(int state, boolean full) {
        JSONObject n = new JSONObject(true);
        n.put("state", state);
        JSONArray p = new JSONArray();
        JSONObject pr = new JSONObject(true);
        pr.put("target", 1);
        pr.put("value", full ? 1 : 0);
        p.add(pr);
        n.put("progress", p);
        return n;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method heal = mh.getMethod("healStrandedMainMissions", JSONObject.class);
        Method repair = mh.getMethod("repairMissionGroups", JSONObject.class);

        System.out.println("== 越级主线自愈 ==");
        JSONObject user = new JSONObject(true);
        JSONObject mission = new JSONObject(true);
        JSONObject missions = new JSONObject(true);
        JSONObject main = new JSONObject(true);
        // main_6 卡在 2(1/1)，main_7 已是 3 → main_6 应被补成 3
        main.put("main_6", node(2, true));
        main.put("main_7", node(3, true));
        // main_8 未完成（state=2, 0/1）→ 不动
        main.put("main_8", node(2, false));
        missions.put("MAIN", main);
        mission.put("missions", missions);
        user.put("mission", mission);

        int healed = (int) heal.invoke(null, user);
        check("修复 1 条（main_6）", healed == 1, "healed=" + healed);
        check("main_6 → state=3",
                main.getJSONObject("main_6").getIntValue("state") == 3,
                "" + main.getJSONObject("main_6").getIntValue("state"));
        check("main_7 保持 3", main.getJSONObject("main_7").getIntValue("state") == 3, "");
        check("main_8 仍是 2（进度未满）",
                main.getJSONObject("main_8").getIntValue("state") == 2, "");
        check("再跑一次不重复修复", (int) heal.invoke(null, user) == 0, "");

        System.out.println("\n== 组标记修复 ==");
        // main_6/main_7 都 state=3，同属 main_7/main_8 组？用真实组表验证：这里只验证不抛异常与幂等
        int fixed = (int) repair.invoke(null, user);
        check("repairMissionGroups 可运行", fixed >= 0, "fixed=" + fixed);
        int fixed2 = (int) repair.invoke(null, user);
        check("幂等（第二次修正 0 个）", fixed2 == 0, "fixed2=" + fixed2);

        System.out.println("\n== 空存档安全 ==");
        JSONObject empty = new JSONObject(true);
        empty.put("mission", new JSONObject(true));
        check("空存档 heal = 0", (int) heal.invoke(null, empty) == 0, "");
        check("空存档 repair = 0", (int) repair.invoke(null, empty) == 0, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
