import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #09 双端源石统一扣费。 */
public class T09cTest {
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

    private static JSONObject status(int android, int ios) {
        JSONObject s = new JSONObject(true);
        s.put("androidDiamond", android);
        s.put("iosDiamond", ios);
        return s;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> shop = Class.forName("com.hypergryph.arknights.game.shop");
        Method spend = shop.getMethod("spendDiamond", JSONObject.class, int.class);

        System.out.println("== 余额充足 ==");
        JSONObject s1 = status(30, 30);
        boolean ok1 = (boolean) spend.invoke(null, s1, 10);
        check("扣费成功", ok1, "");
        check("android 扣到 20", s1.getIntValue("androidDiamond") == 20, "" + s1.getIntValue("androidDiamond"));
        check("ios 同步扣到 20", s1.getIntValue("iosDiamond") == 20, "" + s1.getIntValue("iosDiamond"));

        System.out.println("\n== 单边不足 ==");
        JSONObject s2 = status(30, 5);
        boolean ok2 = (boolean) spend.invoke(null, s2, 10);
        check("ios 不足 → 拒绝", !ok2, "");
        check("android 不被扣（保持 30）", s2.getIntValue("androidDiamond") == 30, "" + s2.getIntValue("androidDiamond"));
        check("ios 不被扣（保持 5）", s2.getIntValue("iosDiamond") == 5, "" + s2.getIntValue("iosDiamond"));

        System.out.println("\n== 边界 ==");
        JSONObject s3 = status(10, 10);
        check("刚好够 → 成功", (boolean) spend.invoke(null, s3, 10), "");
        check("扣到 0", s3.getIntValue("androidDiamond") == 0 && s3.getIntValue("iosDiamond") == 0, "");
        JSONObject s4 = status(10, 10);
        check("price=0 → 直接成功且不扣", (boolean) spend.invoke(null, s4, 0)
                && s4.getIntValue("androidDiamond") == 10, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
