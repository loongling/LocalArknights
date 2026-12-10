import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #04 领奖后链式解锁（advanceAfterClaim / refreshActiveMissions）。 */
public class T04Test {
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
        JSONObject mission = new JSONObject(true);
        JSONObject missions = new JSONObject(true);
        missions.put("MAIN", new JSONObject(true));
        missions.put("SUB", new JSONObject(true));
        missions.put("GUIDE", new JSONObject(true));
        mission.put("missions", missions);
        u.put("mission", mission);
        u.put("dungeon", new JSONObject(true));
        return u;
    }

    private static JSONObject node(String id, int state) {
        JSONObject n = new JSONObject(true);
        n.put("state", state);
        JSONArray prog = new JSONArray();
        JSONObject p = new JSONObject(true);
        p.put("target", 1);
        p.put("value", state >= 3 ? 1 : 0);
        prog.add(p);
        n.put("progress", prog);
        return n;
    }

    private static int stateOf(JSONObject u, String id) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        return (int) mh.getMethod("stateOf", JSONObject.class, String.class).invoke(null, u, id);
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        JSONObject table = (JSONObject) mh.getMethod("table").invoke(null);
        JSONObject mis = table.getJSONObject("missions");

        // 找一条带 preMissionIds 的任务（sub_2 依赖 sub_1）
        String child = null, parent = null;
        for (String id : mis.keySet()) {
            JSONArray pre = mis.getJSONObject(id).getJSONArray("preMissionIds");
            if (pre != null && pre.size() == 1) {
                child = id;
                parent = pre.getString(0);
                break;
            }
        }
        System.out.println("样本链: " + parent + " → " + child);
        check("找到链式任务对", child != null && parent != null, "");

        JSONObject u = user();
        String type = (String) mh.getMethod("typeOf", String.class).invoke(null, parent);
        JSONObject m1 = u.getJSONObject("mission").getJSONObject("missions");
        if (m1.getJSONObject(type) == null) {
            m1.put(type, new JSONObject(true));
        }
        m1.getJSONObject(type).put(parent, node(parent, 3));      // 父任务已领取
        String cType = (String) mh.getMethod("typeOf", String.class).invoke(null, child);
        if (m1.getJSONObject(cType) == null) {
            m1.put(cType, new JSONObject(true));
        }
        m1.getJSONObject(cType).put(child, node(child, 0));       // 子任务锁定

        Method advance = mh.getMethod("advanceAfterClaim", JSONObject.class, String.class);
        JSONArray activated = (JSONArray) advance.invoke(null, u, parent);
        check("子任务被激活", stateOf(u, child) == 2,
                "state=" + stateOf(u, child) + " activated=" + activated);

        // refreshActiveMissions：state=2 且进度已满 → state=3
        // promoteUnlocked：state=1 且已解锁 → 晋升为 state=2
        JSONObject u2 = user();
        JSONObject m2 = u2.getJSONObject("mission").getJSONObject("missions");
        if (m2.getJSONObject(type) == null) {
            m2.put(type, new JSONObject(true));
        }
        m2.getJSONObject(type).put(parent, node(parent, 3));     // 父任务已领取 → 子任务解锁
        if (m2.getJSONObject(cType) == null) {
            m2.put(cType, new JSONObject(true));
        }
        m2.getJSONObject(cType).put(child, node(child, 1));
        Method refresh = mh.getMethod("refreshActiveMissions", JSONObject.class);
        refresh.invoke(null, u2);
        check("state=1 已解锁 → 晋升为进行中(state=2)", stateOf(u2, child) == 2,
                "state=" + stateOf(u2, child));

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
