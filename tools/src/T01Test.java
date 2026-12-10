import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #01 snapshotMission / syncAndPutDelta 增量下发。 */
public class T01Test {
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
        mission.put("missions", missions);
        u.put("mission", mission);
        u.put("openServerV3", new JSONObject(true));
        return u;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method snap = mh.getMethod("snapshotMission", JSONObject.class);
        Method sync = mh.getMethod("syncAndPutDelta", JSONObject.class, JSONObject.class, String.class);

        JSONObject u = user();
        String before = (String) snap.invoke(null, u);
        check("快照为非空字符串", before != null && !before.isEmpty(), "len=" + (before == null ? 0 : before.length()));

        System.out.println("\n== 幂等：连续两次 sync 第二次应无变化 ==");
        JSONObject u0 = user();
        sync.invoke(null, u0, new JSONObject(true), (String) snap.invoke(null, u0));
        String warmed = (String) snap.invoke(null, u0);
        JSONObject modified1 = new JSONObject(true);
        boolean changed1 = (boolean) sync.invoke(null, u0, modified1, warmed);
        check("无变化时不写 mission", !changed1 && !modified1.containsKey("mission"), "changed=" + changed1);

        System.out.println("\n== mission 有变化 ==");
        JSONObject u2 = user();
        String before2 = (String) snap.invoke(null, u2);
        JSONObject node = new JSONObject(true);
        node.put("state", 3);
        u2.getJSONObject("mission").getJSONObject("missions").getJSONObject("MAIN").put("main_1", node);
        JSONObject modified2 = new JSONObject(true);
        boolean changed2 = (boolean) sync.invoke(null, u2, modified2, before2);
        check("有变化时写 mission", changed2 && modified2.containsKey("mission"), "changed=" + changed2);
        check("同时写 openServerV3", modified2.containsKey("openServerV3"), "");

        System.out.println("\n== 只有 openServerV3 变化 ==");
        JSONObject u3 = user();
        String before3 = (String) snap.invoke(null, u3);
        u3.getJSONObject("openServerV3").put("checkIn", 1);
        JSONObject modified3 = new JSONObject(true);
        boolean changed3 = (boolean) sync.invoke(null, u3, modified3, before3);
        check("仅见习任务变化也要下发", changed3 && modified3.containsKey("openServerV3"),
                "changed=" + changed3 + " keys=" + modified3.keySet());

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
