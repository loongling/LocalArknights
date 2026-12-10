import java.lang.reflect.Method;

/** #10 三.4 访问好友信用点：同日重复 0、每日满 10 位后 0。 */
public class T10gTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MEETING", 1);
        Method gain = b.getDeclaredMethod("visitCreditGain", boolean.class, int.class);
        gain.setAccessible(true);

        check("首次访问第 1 位 → 30", (int) gain.invoke(null, false, 0) == 30, "");
        check("已访问 9 位、第 10 位 → 30", (int) gain.invoke(null, false, 9) == 30, "");
        check("已访问 10 位 → 0", (int) gain.invoke(null, false, 10) == 0, "");
        check("已访问 15 位（异常）→ 0", (int) gain.invoke(null, false, 15) == 0, "");
        check("同一好友同日重复 → 0", (int) gain.invoke(null, true, 3) == 0, "");
        check("同一好友重复且未满 → 0", (int) gain.invoke(null, true, 0) == 0, "");

        // 每日上限 300 = 10 × 30
        int total = 0;
        for (int i = 0; i < 10; i++) {
            total += (int) gain.invoke(null, false, i);
        }
        check("每日合计 300", total == 300, "total=" + total);

        // visitDao 应当有 distinctHostsToday
        boolean daoOk = false;
        Class<?> dao = Class.forName("com.hypergryph.arknights.core.dao.visitDao");
        for (Method m : dao.getDeclaredMethods()) {
            if (m.getName().equals("distinctHostsToday")) {
                daoOk = true;
            }
        }
        check("visitDao.distinctHostsToday 存在", daoOk, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
