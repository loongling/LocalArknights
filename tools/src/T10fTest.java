import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** #10 四.1 ONCE（首通）与 COMPLETE（首次三星源石）解耦。 */
public class T10fTest {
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
        Class<?> q = Class.forName("com.hypergryph.arknights.game.quest");
        Object inst = q.getDeclaredConstructor().newInstance();

        // 1) dropType 映射（实例方法）
        Method resolve = q.getDeclaredMethod("resolveDropType", String.class);
        resolve.setAccessible(true);
        check("ONCE → 1", (int) resolve.invoke(inst, "ONCE") == 1, "");
        check("COMPLETE → 8", (int) resolve.invoke(inst, "COMPLETE") == 8, "");
        check("NORMAL → 2（普通掉落不受影响）", (int) resolve.invoke(inst, "NORMAL") == 2, "");

        // 2) 方法签名带 firstThreeStar
        boolean sigOk = false;
        for (Method m : q.getDeclaredMethods()) {
            if (m.getName().equals("handleFirstClearRewards")) {
                Class<?>[] p = m.getParameterTypes();
                sigOk = p.length == 6 && p[5] == boolean.class;
            }
        }
        check("handleFirstClearRewards(..., boolean firstThreeStar)", sigOk, "");

        boolean grantOk = false;
        for (Method m : q.getDeclaredMethods()) {
            if (m.getName().equals("grantCompleteRewards")) {
                grantOk = true;
            }
        }
        check("grantCompleteRewards 存在（补打三星时补发）", grantOk, "");

        // 3) 源码不含旧的「1||8 一起发」写法
        String src = new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/quest.java")), StandardCharsets.UTF_8);
        check("旧写法 dropType == 1 || dropType == 8 已消失",
                !src.contains("dropType == 1 || dropType == 8"), "");
        check("按 firstThreeStar 分流", src.contains("dropType == 8 && firstThreeStar"), "");
        check("battleFinish 计算 firstThreeStar",
                src.contains("boolean firstThreeStar = prevState < 3 && completeState >= 3"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
