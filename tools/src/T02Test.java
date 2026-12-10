import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #02 状态类任务不应被操作次数累加。 */
public class T02Test {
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

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method entry = mh.getMethod("entry", String.class);
        Method isState = mh.getMethod("isStateTypeMission", JSONObject.class);

        System.out.println("== 模板分类 ==");
        JSONObject guide1 = (JSONObject) entry.invoke(null, "guide_1");     // UpgradeChar param[0]=0 计数型
        JSONObject guide5 = (JSONObject) entry.invoke(null, "guide_5");     // UpgradeChar param[0]=1 状态型
        JSONObject guide28 = (JSONObject) entry.invoke(null, "guide_28");   // EvolveChar param[0]=1
        check("guide_1 计数型", !(boolean) isState.invoke(null, guide1),
                guide1 == null ? "null" : guide1.getString("template") + " " + guide1.getJSONArray("param"));
        check("guide_5 状态型", (boolean) isState.invoke(null, guide5),
                guide5 == null ? "null" : guide5.getString("template") + " " + guide5.getJSONArray("param"));
        check("guide_28 状态型", (boolean) isState.invoke(null, guide28),
                guide28 == null ? "null" : guide28.getString("template") + " " + guide28.getJSONArray("param"));

        System.out.println("\n== 累加过滤 ==");
        // 构造 user：guide_5（状态型）与 guide_1（计数型）都处于进行中
        JSONObject user = new JSONObject(true);
        JSONObject mission = new JSONObject(true);
        JSONObject missions = new JSONObject(true);
        JSONObject guide = new JSONObject(true);
        for (String id : new String[]{"guide_1", "guide_5"}) {
            JSONObject node = new JSONObject(true);
            node.put("state", 2);
            JSONArray prog = new JSONArray();
            JSONObject p = new JSONObject(true);
            p.put("target", 5);
            p.put("value", 0);
            prog.add(p);
            node.put("progress", prog);
            guide.put(id, node);
        }
        missions.put("GUIDE", guide);
        mission.put("missions", missions);
        user.put("mission", mission);

        Method addProgress = mh.getMethod("addProgress", JSONObject.class, String.class, int.class);
        addProgress.invoke(null, user, "UpgradeChar", 1);

        int v1 = guide.getJSONObject("guide_1").getJSONArray("progress").getJSONObject(0).getIntValue("value");
        int v5 = guide.getJSONObject("guide_5").getJSONArray("progress").getJSONObject(0).getIntValue("value");
        check("计数型 guide_1 +1", v1 == 1, "value=" + v1);
        check("状态型 guide_5 不加", v5 == 0, "value=" + v5);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
