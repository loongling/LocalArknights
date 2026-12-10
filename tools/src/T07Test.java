import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #07 任务组前置（preMissionGroup）解锁测试。 */
public class T07Test {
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

    /** 构造最小 user：mission.missions.MAIN.<id>.state */
    private static JSONObject user(String[][] claimed) {
        JSONObject u = new JSONObject(true);
        JSONObject mission = new JSONObject(true);
        JSONObject missions = new JSONObject(true);
        JSONObject main = new JSONObject(true);
        JSONObject sub = new JSONObject(true);
        for (String[] pair : claimed) {
            JSONObject node = new JSONObject(true);
            node.put("state", Integer.parseInt(pair[1]));
            if ("SUB".equals(pair[2])) {
                sub.put(pair[0], node);
            } else {
                main.put(pair[0], node);
            }
        }
        missions.put("MAIN", main);
        missions.put("SUB", sub);
        mission.put("missions", missions);
        u.put("mission", mission);
        u.put("dungeon", new JSONObject(true));
        return u;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method isUnlocked = mh.getMethod("isUnlocked", JSONObject.class, String.class);
        Method groupNode = mh.getMethod("groupNode", String.class);
        Method groupComplete = mh.getMethod("isGroupComplete", JSONObject.class, String.class);

        System.out.println("== 数据校验 ==");
        JSONObject main6 = (JSONObject) groupNode.invoke(null, "main_6");
        check("main_6.preMissionGroup=main_5",
                main6 != null && "main_5".equals(main6.getString("preMissionGroup")),
                main6 == null ? "null" : main6.getString("preMissionGroup"));

        System.out.println("\n== 前置组未领完 → main_6 不可解锁 ==");
        JSONObject u1 = user(new String[][]{
                {"main_1", "3", "MAIN"}, {"main_2", "3", "MAIN"}, {"main_3", "3", "MAIN"},
                {"main_4", "3", "MAIN"}, {"main_5", "2", "MAIN"}   // main_5 未领取
        });
        check("main_6 locked", !(boolean) isUnlocked.invoke(null, u1, "main_6"), "state(main_5)=2");
        check("isGroupComplete(main_5)=false", !(boolean) groupComplete.invoke(null, u1, "main_5"), "");

        System.out.println("\n== 前置组全领完 → main_6 可解锁 ==");
        JSONObject u2 = user(new String[][]{
                {"main_1", "3", "MAIN"}, {"main_2", "3", "MAIN"}, {"main_3", "3", "MAIN"},
                {"main_4", "3", "MAIN"}, {"main_5", "3", "MAIN"}
        });
        check("main_6 unlocked", (boolean) isUnlocked.invoke(null, u2, "main_6"), "state(main_5)=3");
        check("isGroupComplete(main_5)=true", (boolean) groupComplete.invoke(null, u2, "main_5"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
