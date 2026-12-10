import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #06 ManufactureItem 按 p0 / itemId 精确过滤。 */
public class T06cTest {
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

    /** 构造一个最小 mission 节点：state=2（进行中）、progress[0]={target,value} */
    private static void putMission(JSONObject user, String id, String template,
                                   String p0, String p2, int target) {
        JSONObject mission = user.getJSONObject("mission");
        if (mission == null) {
            mission = new JSONObject(true);
            user.put("mission", mission);
        }
        JSONObject missions = mission.getJSONObject("missions");
        if (missions == null) {
            missions = new JSONObject(true);
            mission.put("missions", missions);
        }
        JSONObject node = new JSONObject(true);
        node.put("state", 2);
        JSONArray progress = new JSONArray();
        JSONObject p = new JSONObject(true);
        p.put("target", target);
        p.put("value", 0);
        progress.add(p);
        node.put("progress", progress);
        missions.put(id, node);
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method addFiltered = mh.getMethod("addProgressFiltered",
                JSONObject.class, String.class, String.class, String.class, int.class);
        Method load = mh.getDeclaredMethod("table");
        load.setAccessible(true);

        System.out.println("== addProgressFiltered 调用形态 ==");
        JSONObject user = new JSONObject(true);
        JSONObject mission = new JSONObject(true);
        mission.put("missions", new JSONObject(true));
        user.put("mission", mission);
        // 用真实 mission id（guide_）会走 mission_table；这里只验证不抛异常
        JSONArray touched = (JSONArray) addFiltered.invoke(null, user, "ManufactureItem", "1", null, 1);
        check("p0=1 调用不抛异常", touched != null, "touched=" + (touched == null ? 0 : touched.size()));
        JSONArray touched2 = (JSONArray) addFiltered.invoke(null, user, "ManufactureItem", "0", "3131", 5);
        check("p0=0 + itemId 调用不抛异常", touched2 != null, "");
        JSONArray touched3 = (JSONArray) addFiltered.invoke(null, user, "ManufactureItem", "2", "3131", 5);
        check("p0=2 + itemId 调用不抛异常", touched3 != null, "");

        System.out.println("\n== 数据侧确认 ==");
        Object table = load.invoke(null);
        JSONObject missions = ((JSONObject) table).getJSONObject("missions");
        int p0Count = 0;
        int p1Count = 0;
        for (String id : missions.keySet()) {
            JSONObject e = missions.getJSONObject(id);
            if (!"ManufactureItem".equals(e.getString("template"))) {
                continue;
            }
            JSONArray param = e.getJSONArray("param");
            String p0 = param == null || param.isEmpty() ? null : param.getString(0);
            if ("0".equals(p0)) {
                p0Count++;
            } else if ("1".equals(p0)) {
                p1Count++;
            }
        }
        check("ManufactureItem 有 p0=0 任务（指定物品）", p0Count > 0, "count=" + p0Count);
        check("ManufactureItem 有 p0=1 任务（收取次数）", p1Count > 0, "count=" + p1Count);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
