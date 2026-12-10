import java.lang.reflect.Method;

/** #10 六星保底加成公式。 */
public class T10Test {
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
        Class<?> g = Class.forName("com.hypergryph.arknights.game.gacha");
        Method m = g.getDeclaredMethod("sixStarPityBonus", int.class);
        m.setAccessible(true);

        int[][] cases = {
                {0, 0}, {1, 0}, {49, 0}, {50, 2}, {51, 4}, {52, 6}, {60, 22}, {99, 100}
        };
        for (int[] c : cases) {
            int got = (int) m.invoke(null, c[0]);
            check("gachaCount=" + c[0] + " → +" + c[1] + "%", got == c[1], "got=" + got);
        }

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
