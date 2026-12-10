import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** #12 /api/game/get_latest 对未知/缺失 platform 不再 500。 */
public class T12Test {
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
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        Field f = app.getField("serverConfig");
        Object old = f.get(null);
        JSONObject cfg = new JSONObject(true);
        JSONObject version = new JSONObject(true);
        JSONObject android = new JSONObject(true);
        android.put("clientVersion", "2.8.01");
        version.put("android", android);
        cfg.put("version", version);
        cfg.put("clientFuncVer", "V2.8.01");
        cfg.put("file_path", "/files");
        f.set(null, cfg);

        Class<?> apiCls = Class.forName("com.hypergryph.arknights.app.api");
        Object api = apiCls.getDeclaredConstructor().newInstance();
        Method m = apiCls.getMethod("getLatestGameInfo", Map.class);

        // 1) platform 未知
        Map<String, String> p1 = new HashMap<>();
        p1.put("platform", "ios-unknown");
        Object r1 = null;
        try {
            r1 = m.invoke(api, p1);
        } catch (Exception e) {
            check("未知 platform 不抛异常", false, e.getCause() == null ? e.toString() : e.getCause().toString());
        }
        if (r1 != null) {
            Map<?, ?> mm = (Map<?, ?>) r1;
            check("未知 platform 回落成功", Integer.valueOf(0).equals(mm.get("action")),
                    "action=" + mm.get("action") + " version=" + mm.get("version"));
        }

        // 2) platform 缺失
        Map<String, String> p2 = new HashMap<>();
        Object r2 = null;
        try {
            r2 = m.invoke(api, p2);
        } catch (Exception e) {
            check("platform 缺失不抛异常", false, String.valueOf(e.getCause()));
        }
        if (r2 != null) {
            Map<?, ?> mm = (Map<?, ?>) r2;
            check("platform 缺失回落成功", Integer.valueOf(0).equals(mm.get("action")), "action=" + mm.get("action"));
        }

        f.set(null, old);
        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
