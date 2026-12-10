import java.lang.reflect.Method;

/** #11 保底水位分池隔离。 */
public class T11bTest {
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
        Method m = g.getDeclaredMethod("resolvePityBucket", String.class);
        m.setAccessible(true);

        String[][] cases = {
                {"NORM_1_1", "NORM"},
                {"SINGLE_80_0_1", "NORM"},
                {"DOUBLE_80_0_2", "NORM"},
                {"SPECIAL_1", "NORM"},
                {"CLASSIC_1", "CLASSIC"},
                {"CLASSIC_DOUBLE_1", "CLASSIC"},
                {"FESCLASSIC_1", "CLASSIC"},
                {"BOOT_1", "BOOT"},
                {"LIMITED_1", "LIM_LIMITED_1"},
                {"LINKAGE_1", "LIM_LINKAGE_1"},
                {"ATTAIN_1", "LIM_ATTAIN_1"},
        };
        for (String[] c : cases) {
            String got = (String) m.invoke(null, c[0]);
            check(c[0] + " → " + c[1], c[1].equals(got), "got=" + got);
        }

        // 标准池子共用水位、限定池互相独立
        String n1 = (String) m.invoke(null, "NORM_1_1");
        String n2 = (String) m.invoke(null, "SINGLE_80_0_1");
        check("标准/定向共用 NORM 水位", n1.equals(n2), n1 + " vs " + n2);
        String l1 = (String) m.invoke(null, "LIMITED_1");
        String l2 = (String) m.invoke(null, "LIMITED_2");
        check("限定池各自独立", !l1.equals(l2), l1 + " vs " + l2);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
