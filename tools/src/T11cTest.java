import java.lang.reflect.Method;

/** #11 万分比权重压缩 + 首次 10 连 5★+ 硬保底。 */
public class T11cTest {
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
        Method compress = g.getDeclaredMethod("compressTo10000",
                int.class, int.class, int.class, int.class);
        compress.setAccessible(true);
        Method force = g.getDeclaredMethod("shouldForceFiveStarPlus",
                int.class, int.class, boolean.class);
        force.setAccessible(true);

        System.out.println("== 基准概率（无保底）==");
        int[] base = (int[]) compress.invoke(null, 200, 800, 5000, 4000);
        check("6★=200bp", base[0] == 200, "" + base[0]);
        check("5★=800bp", base[1] == 800, "" + base[1]);
        check("4★=5000bp", base[2] == 5000, "" + base[2]);
        check("3★=4000bp", base[3] == 4000, "" + base[3]);
        check("合计 10000", base[0] + base[1] + base[2] + base[3] == 10000, "" + (base[0] + base[1] + base[2] + base[3]));

        System.out.println("\n== 软保底：6★ 400bp（第 51 抽）==");
        int[] p51 = (int[]) compress.invoke(null, 400, 800, 5000, 4000);
        check("6★=400", p51[0] == 400, "" + p51[0]);
        check("合计仍 10000", p51[0] + p51[1] + p51[2] + p51[3] == 10000, "");
        // 余 9600 按 5★:4★:3★ = 800:5000:4000（合计 9800）等比压缩
        double ratioFive = 800.0 / 9800.0;
        int expectFive = (int) Math.round(9600 * ratioFive);
        check("5★ 等比压缩 ≈ " + expectFive, Math.abs(p51[1] - expectFive) <= 1, "" + p51[1]);

        System.out.println("\n== 软保底：6★ 10000bp（必出）==");
        int[] p100 = (int[]) compress.invoke(null, 10000, 800, 5000, 4000);
        check("6★=10000", p100[0] == 10000, "" + p100[0]);
        check("其余为 0", p100[1] == 0 && p100[2] == 0 && p100[3] == 0, "");

        System.out.println("\n== 首次 10 连硬保底判定 ==");
        check("第 10 抽且未出 5★+ → 必出", (boolean) force.invoke(null, 9, 0, false), "pullsBefore=9 本批第1抽");
        check("第 10 抽但已出 5★+ → 不强制", !(boolean) force.invoke(null, 9, 0, true), "");
        check("第 9 抽 → 不强制", !(boolean) force.invoke(null, 8, 0, false), "");
        check("第 11 抽 → 不强制（只保前 10）", !(boolean) force.invoke(null, 10, 0, false), "");
        check("十连内第 10 抽（pullsBefore=0,i=9）→ 必出",
                (boolean) force.invoke(null, 0, 9, false), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
