import java.lang.reflect.Method;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** #10 基建跨日重置时区语义（Asia/Shanghai 04:00）。 */
public class T10eTest {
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

    private static long ts(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ZoneId.of("Asia/Shanghai")).toEpochSecond();
    }

    public static void main(String[] argv) throws Exception {
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        Method reset = b.getDeclaredMethod("dailyResetTs", long.class);
        reset.setAccessible(true);

        System.out.println("== 04:00 边界 ==");
        long r03 = (long) reset.invoke(null, ts(2026, 1, 2, 3, 0));
        check("北京 01-02 03:00 → 归属 01-01 04:00", r03 == ts(2026, 1, 1, 4, 0),
                "" + r03 + " vs " + ts(2026, 1, 1, 4, 0));

        long r05 = (long) reset.invoke(null, ts(2026, 1, 2, 5, 0));
        check("北京 01-02 05:00 → 归属 01-02 04:00", r05 == ts(2026, 1, 2, 4, 0),
                "" + r05 + " vs " + ts(2026, 1, 2, 4, 0));

        long r04 = (long) reset.invoke(null, ts(2026, 1, 2, 4, 0));
        check("北京 01-02 04:00 整 → 归属 01-02 04:00", r04 == ts(2026, 1, 2, 4, 0), "");

        long r0355 = (long) reset.invoke(null, ts(2026, 1, 2, 3, 59));
        check("北京 01-02 03:59 → 仍归属 01-01 04:00", r0355 == ts(2026, 1, 1, 4, 0), "");

        System.out.println("\n== 跨时区一致性（UTC 20:00 = 北京次日 04:00）==");
        long utc2000 = ZonedDateTime.of(2026, 1, 1, 20, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toEpochSecond();
        check("与 ts() 构造一致", (long) reset.invoke(null, utc2000) == ts(2026, 1, 1, 4, 0), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
