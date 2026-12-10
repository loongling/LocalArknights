import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #05 商店购买/信用领取 按 param[0] 过滤的累加测试。 */
public class T05Test {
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

    /** 从 mission_table 里找第一条 template + p0 匹配的任务 id */
    private static String findMission(JSONObject table, String template, String p0) {
        JSONObject mis = table.getJSONObject("missions");
        for (String id : mis.keySet()) {
            JSONObject e = mis.getJSONObject(id);
            if (!template.equals(e.getString("template"))) {
                continue;
            }
            JSONArray p = e.getJSONArray("param");
            if (p == null || p.isEmpty()) {
                continue;
            }
            if (p0.equals(p.getString(0))) {
                return id;
            }
        }
        return null;
    }

    private static JSONObject userWith(String[] ids) {
        JSONObject u = new JSONObject(true);
        JSONObject mission = new JSONObject(true);
        JSONObject missions = new JSONObject(true);
        for (String id : ids) {
            String type = id.startsWith("daily_") ? "DAILY" : id.startsWith("weekly_") ? "WEEKLY"
                    : id.startsWith("guide_") ? "GUIDE" : id.startsWith("sub_") ? "SUB" : "MAIN";
            JSONObject bucket = missions.getJSONObject(type);
            if (bucket == null) {
                bucket = new JSONObject(true);
                missions.put(type, bucket);
            }
            JSONObject node = new JSONObject(true);
            node.put("state", 2);
            JSONArray prog = new JSONArray();
            JSONObject p = new JSONObject(true);
            p.put("target", 5);
            p.put("value", 0);
            prog.add(p);
            node.put("progress", prog);
            bucket.put(id, node);
        }
        mission.put("missions", missions);
        u.put("mission", mission);
        return u;
    }

    private static int valueOf(JSONObject u, String id) {
        JSONObject m = u.getJSONObject("mission").getJSONObject("missions");
        for (String type : m.keySet()) {
            JSONObject bucket = m.getJSONObject(type);
            if (bucket.containsKey(id)) {
                return bucket.getJSONObject(id).getJSONArray("progress").getJSONObject(0).getIntValue("value");
            }
        }
        return -1;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method table = mh.getMethod("table");
        Method filtered = mh.getMethod("addProgressFiltered",
                JSONObject.class, String.class, String.class, String.class, int.class);
        JSONObject t = (JSONObject) table.invoke(null);

        String buyCredits = findMission(t, "BuyShopItem", "0");
        String buySocial = findMission(t, "BuyShopItem", "1");
        System.out.println("样本: 凭证店任务=" + buyCredits + "  信用店任务=" + buySocial);
        check("两类任务都存在", buyCredits != null && buySocial != null, "");

        if (buyCredits != null && buySocial != null) {
            JSONObject u = userWith(new String[]{buyCredits, buySocial});
            filtered.invoke(null, u, "BuyShopItem", "0", null, 1);
            int a = valueOf(u, buyCredits);
            int b = valueOf(u, buySocial);
            check("凭证商店购买：凭证任务 +1", a == 1, "value=" + a);
            check("凭证商店购买：信用任务不动", b == 0, "value=" + b);

            filtered.invoke(null, u, "BuyShopItem", "1", null, 1);
            int a2 = valueOf(u, buyCredits);
            int b2 = valueOf(u, buySocial);
            check("信用商店购买：信用任务 +1", b2 == 1, "value=" + b2);
            check("信用商店购买：凭证任务不动", a2 == 1, "value=" + a2);
        }

        String spCount = findMission(t, "ReceiveSocialPoint", "1");
        String spTotal = findMission(t, "ReceiveSocialPoint", "0");
        System.out.println("\n样本: 领取次数任务=" + spCount + "  累计点数任务=" + spTotal);
        check("两类信用任务都存在", spCount != null && spTotal != null, "");
        if (spCount != null && spTotal != null) {
            JSONObject u2 = userWith(new String[]{spCount, spTotal});
            filtered.invoke(null, u2, "ReceiveSocialPoint", "1", null, 1);
            filtered.invoke(null, u2, "ReceiveSocialPoint", "0", null, 16);
            int c1 = valueOf(u2, spCount);
            int c2 = valueOf(u2, spTotal);
            check("领取次数 +1", c1 == 1, "value=" + c1);
            check("累计点数 +16", c2 == 5, "value=" + c2 + "（target=5 截断）");
        }

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
