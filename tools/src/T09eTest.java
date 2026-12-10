import java.lang.reflect.Method;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** #09 月卡与周期商店按北京时间 04:00 切日/周/月。 */
public class T09eTest {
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
        Class<?> mc = Class.forName("com.hypergryph.arknights.core.monthlycard.MonthlyCard");
        Method dayIndex = mc.getDeclaredMethod("dayIndex", long.class);
        dayIndex.setAccessible(true);

        System.out.println("== 月卡切日（04:00）==");
        check("01-02 03:00 → 20260101",
                (int) dayIndex.invoke(null, ts(2026, 1, 2, 3, 0)) == 20260101,
                "" + dayIndex.invoke(null, ts(2026, 1, 2, 3, 0)));
        check("01-02 04:00 → 20260102",
                (int) dayIndex.invoke(null, ts(2026, 1, 2, 4, 0)) == 20260102,
                "" + dayIndex.invoke(null, ts(2026, 1, 2, 4, 0)));
        check("01-02 23:59 → 20260102",
                (int) dayIndex.invoke(null, ts(2026, 1, 2, 23, 59)) == 20260102,
                "" + dayIndex.invoke(null, ts(2026, 1, 2, 23, 59)));

        Class<?> ps = Class.forName("com.hypergryph.arknights.core.shop.PeriodicShopReset");
        Method weekIndex = ps.getMethod("weekIndex", long.class);
        Method monthIndex = ps.getMethod("monthIndex", long.class);

        System.out.println("\n== 周重置（周一 04:00）==");
        // 2026-01-05 是周一
        long monday4 = ts(2026, 1, 5, 4, 0);
        check("周一 04:00 → 本周起点",
                (long) weekIndex.invoke(null, monday4) == monday4 - 4 * 3600L,
                "" + weekIndex.invoke(null, monday4));
        check("周一 03:00 → 仍属上一周",
                (long) weekIndex.invoke(null, ts(2026, 1, 5, 3, 0)) == monday4 - 4 * 3600L - 7 * 86400L,
                "" + weekIndex.invoke(null, ts(2026, 1, 5, 3, 0)));

        System.out.println("\n== 月重置 ==");
        check("2026-01-02 → 202601", (long) monthIndex.invoke(null, ts(2026, 1, 2, 12, 0)) == 202601L, "");
        check("2026-02-01 03:00（未到 04:00）→ 202601",
                (long) monthIndex.invoke(null, ts(2026, 2, 1, 3, 0)) == 202601L,
                "" + monthIndex.invoke(null, ts(2026, 2, 1, 3, 0)));
        check("2026-02-01 04:00 → 202602",
                (long) monthIndex.invoke(null, ts(2026, 2, 1, 4, 0)) == 202602L,
                "" + monthIndex.invoke(null, ts(2026, 2, 1, 4, 0)));

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
