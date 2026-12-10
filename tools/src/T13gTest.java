import java.lang.reflect.Method;

/** #13 加工站额外产出概率（基础率 × 干员加成，封顶 100%）。 */
public class T13gTest {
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
        Method m = b.getDeclaredMethod("workshopExtraRate", double.class, double.class);
        m.setAccessible(true);

        check("无干员加成 → 基础率不变",
                Math.abs((double) m.invoke(null, 0.10, 0.0) - 0.10) < 1e-9, "");
        check("+75% 干员 → 0.10×1.75 = 0.175",
                Math.abs((double) m.invoke(null, 0.10, 0.75) - 0.175) < 1e-9, "");
        check("+50% 干员 → 0.20×1.5 = 0.30",
                Math.abs((double) m.invoke(null, 0.20, 0.50) - 0.30) < 1e-9, "");
        check("封顶 100%", Math.abs((double) m.invoke(null, 0.80, 1.00) - 1.0) < 1e-9, "");
        check("基础率 0 → 0", Math.abs((double) m.invoke(null, 0.0, 0.75)) < 1e-9, "");
        check("负加成被钳到 0（不低于基础率）",
                Math.abs((double) m.invoke(null, 0.10, -0.5) - 0.10) < 1e-9, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
