import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 办公室（HIRE）联络速度要用 buff.speed。 */
public class T13nTest {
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
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "HIRE", 3);
        Method hire = b.getDeclaredMethod("hireSpeed", JSONObject.class);
        hire.setAccessible(true);

        System.out.println("== 办公室速度 ==");
        JSONObject none = new JSONObject(true);
        check("无 buff → 100", Math.abs((double) hire.invoke(null, none) - 100.0) < 1e-9,
                "" + hire.invoke(null, none));

        JSONObject plus45 = new JSONObject(true);
        JSONObject buf = new JSONObject(true);
        buf.put("speed", 0.45);
        plus45.put("buff", buf);
        double v45 = (double) hire.invoke(null, plus45);
        check("+45% → 145", Math.abs(v45 - 145.0) < 1e-9, "" + v45);

        JSONObject plus70 = new JSONObject(true);
        JSONObject buf2 = new JSONObject(true);
        buf2.put("speed", 0.7);          // 两人叠加 +45% +25%
        plus70.put("buff", buf2);
        double v70 = (double) hire.invoke(null, plus70);
        check("+70% → 170", Math.abs(v70 - 170.0) < 1e-9, "" + v70);

        // 幂等：顶层 speed 已有值也不参与（避免重复相乘）
        plus45.put("speed", 145.0);
        double again = (double) hire.invoke(null, plus45);
        check("幂等：重复调用仍 145", Math.abs(again - 145.0) < 1e-9, "" + again);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
