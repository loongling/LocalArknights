import java.lang.reflect.Method;

/** #10 剿灭代理扫荡按历史最高歼灭数结算。 */
public class T10cTest {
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
        Class<?> c = Class.forName("com.hypergryph.arknights.game.campaignV2");
        Method f = c.getDeclaredMethod("effectiveSweepKills", int.class, int.class, boolean.class);
        f.setAccessible(true);

        check("扫荡 kills=0 但历史 350 → 用 350",
                (int) f.invoke(null, 0, 350, true) == 350, "");
        check("扫荡 kills=0 且历史 0 → 仍 0",
                (int) f.invoke(null, 0, 0, true) == 0, "");
        check("手动结算 kills=200、历史 350 → 用 200（不虚报）",
                (int) f.invoke(null, 200, 350, false) == 200, "");
        check("手动结算 kills=400、历史 350 → 用 400",
                (int) f.invoke(null, 400, 350, false) == 400, "");
        check("扫荡上报值高于历史 → 取较大",
                (int) f.invoke(null, 500, 350, true) == 500, "");
        check("负值钳 0", (int) f.invoke(null, -10, -5, true) == 0, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
