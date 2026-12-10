import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #06 onStageCleared 6 参重载 + 批量交付 / 专精埋点。 */
public class T06dTest {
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

        boolean has6 = false;
        for (Method m : mh.getMethods()) {
            if (m.getName().equals("onStageCleared") && m.getParameterCount() == 6) {
                Class<?>[] p = m.getParameterTypes();
                has6 = p[0] == JSONObject.class && p[1] == String.class && p[2] == int.class
                        && p[3] == int.class && p[4] == boolean.class && p[5] == boolean.class;
            }
        }
        check("onStageCleared 6 参重载签名正确", has6, "");

        Method six = null;
        for (Method m : mh.getMethods()) {
            if (m.getName().equals("onStageCleared") && m.getParameterCount() == 6) {
                six = m;
            }
        }
        JSONObject user = new JSONObject(true);
        JSONObject mission = new JSONObject(true);
        mission.put("missions", new JSONObject(true));
        user.put("mission", mission);

        // 演习：不推进正式关卡任务，但不应抛异常
        JSONArray r1 = (JSONArray) six.invoke(null, user, "main_00-01", 1, 2, true, false);
        check("演习不抛异常且返回空数组", r1 != null && r1.isEmpty(), "size=" + (r1 == null ? -1 : r1.size()));

        // 首通关卡（2 星）
        JSONArray r2 = (JSONArray) six.invoke(null, user, "main_00-01", 1, 2, false, false);
        check("通关（2 星）调用不抛异常", r2 != null, "");

        // 三星 + 代理
        JSONArray r3 = (JSONArray) six.invoke(null, user, "main_00-01", 1, 3, false, true);
        check("三星 + 代理调用不抛异常", r3 != null, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
