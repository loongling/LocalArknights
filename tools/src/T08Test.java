import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #08 奖励类型路由（票券/皮肤/家具不再错进背包）。 */
public class T08Test {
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
        JSONObject status = new JSONObject(true);
        status.put("gold", 0);
        status.put("diamondShard", 0);
        status.put("recruitLicense", 0);
        status.put("gachaTicket", 0);
        status.put("instantFinishTicket", 0);
        status.put("lggShard", 0);
        status.put("socialPoint", 0);
        u.put("status", status);
        u.put("inventory", new JSONObject(true));
        u.put("building", new JSONObject(true));
        u.put("skin", new JSONObject(true));
        return u;
    }

    private static JSONObject reward(String type, String id, int count) {
        JSONObject r = new JSONObject(true);
        r.put("type", type);
        r.put("id", id);
        r.put("count", count);
        return r;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method grant = mh.getDeclaredMethod("grantOneReward", JSONObject.class, JSONObject.class, JSONArray.class);
        grant.setAccessible(true);

        JSONObject u = user();
        JSONArray items = new JSONArray();
        grant.invoke(null, reward("TKT_RECRUIT", "7001", 2), u, items);
        grant.invoke(null, reward("TKT_GACHA", "7002", 3), u, items);
        grant.invoke(null, reward("LGG_SHD", "4004", 5), u, items);
        grant.invoke(null, reward("FURN", "furni_1", 2), u, items);
        grant.invoke(null, reward("CHAR_SKIN", "char_002_amiya@test#1", 1), u, items);
        grant.invoke(null, reward("MATERIAL", "30012", 4), u, items);

        JSONObject st = u.getJSONObject("status");
        JSONObject inv = u.getJSONObject("inventory");
        check("TKT_RECRUIT → status.recruitLicense", st.getIntValue("recruitLicense") == 2, "=" + st.getIntValue("recruitLicense"));
        check("TKT_GACHA → status.gachaTicket", st.getIntValue("gachaTicket") == 3, "=" + st.getIntValue("gachaTicket"));
        check("LGG_SHD → status.lggShard", st.getIntValue("lggShard") == 5, "=" + st.getIntValue("lggShard"));
        check("FURN → building.furniture", u.getJSONObject("building").getJSONObject("furniture")
                .getJSONObject("furni_1").getIntValue("count") == 2, "");
        check("CHAR_SKIN → skin.characterSkins", u.getJSONObject("skin").getJSONObject("characterSkins")
                .containsKey("char_002_amiya@test#1"), "");
        check("MATERIAL → inventory", inv.getIntValue("30012") == 4, "=" + inv.getIntValue("30012"));
        check("票券不再进背包", !inv.containsKey("7001") && !inv.containsKey("7002"), inv.keySet().toString());

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
