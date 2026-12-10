import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** retro coin：等级上限（60 级后 3）+ 每周一 04:00 补给刷新 + 登录自动补满。 */
public class T22Test {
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

    private static JSONObject load(String rel) throws Exception {
        return JSONObject.parseObject(new String(Files.readAllBytes(
                Paths.get(System.getProperty("user.dir"), rel)), StandardCharsets.UTF_8));
    }

    private static JSONObject user(int level, int coin, int supplement, long supplementWeek) {
        JSONObject u = new JSONObject(true);
        JSONObject status = new JSONObject(true);
        status.put("level", level);
        u.put("status", status);
        JSONObject retro = new JSONObject(true);
        retro.put("coin", coin);
        retro.put("supplement", supplement);
        retro.put("supplementWeek", supplementWeek);
        retro.put("block", new JSONObject(true));
        retro.put("trail", new JSONObject(true));
        retro.put("lst", new JSONObject(true));
        retro.put("nst", new JSONObject(true));
        retro.put("rewardPerm", 0);
        u.put("retro", retro);
        return u;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        app.getField("retroTable").set(null, load("/data/excel/retro_table.json"));
        Class<?> retro = Class.forName("com.hypergryph.arknights.game.retro");

        Method maxOf = retro.getMethod("maxCoinForLevel", int.class);
        Method weekStart = retro.getMethod("weekStartTs", long.class);
        Method sync = retro.getMethod("syncRetroWeekly", JSONObject.class);

        System.out.println("== 等级上限（retroCoinMaxOfLevels = {0:2, 60:3}）==");
        check("Lv.1 → 2", (int) maxOf.invoke(null, 1) == 2, "" + maxOf.invoke(null, 1));
        check("Lv.59 → 2", (int) maxOf.invoke(null, 59) == 2, "" + maxOf.invoke(null, 59));
        check("Lv.60 → 3", (int) maxOf.invoke(null, 60) == 3, "" + maxOf.invoke(null, 60));
        check("Lv.120 → 3", (int) maxOf.invoke(null, 120) == 3, "" + maxOf.invoke(null, 120));

        System.out.println("\n== 周起点 = 周一 04:00（北京时间）==");
        ZoneId CN = ZoneId.of("Asia/Shanghai");
        // 2026-12-10 20:46 北京时间（周四）
        long ts = ZonedDateTime.of(2026, 12, 10, 20, 46, 0, 0, CN).toEpochSecond();
        long ws = (long) weekStart.invoke(null, ts);
        ZonedDateTime wsTime = Instant.ofEpochSecond(ws).atZone(CN);
        check("落在周一", wsTime.getDayOfWeek() == DayOfWeek.MONDAY, "" + wsTime.getDayOfWeek());
        check("时间 04:00", wsTime.getHour() == 4 && wsTime.getMinute() == 0,
                wsTime.getHour() + ":" + wsTime.getMinute());
        check("是 2026-12-07（该周周一）", wsTime.toLocalDate().equals(LocalDate.of(2026, 12, 7)),
                "" + wsTime.toLocalDate());
        // 周一 03:59 仍属上一周
        long before = ZonedDateTime.of(2026, 12, 7, 3, 59, 0, 0, CN).toEpochSecond();
        long wsBefore = (long) weekStart.invoke(null, before);
        check("周一 03:59 属于上一周（11-30）",
                Instant.ofEpochSecond(wsBefore).atZone(CN).toLocalDate()
                        .equals(LocalDate.of(2026, 11, 30)),
                "" + Instant.ofEpochSecond(wsBefore).atZone(CN).toLocalDate());

        System.out.println("\n== 每次补充机会的发放量 ==");
        Method grant = retro.getMethod("coinGrantPerWeek", int.class);
        check("Lv.30 每次发 2 个（被上限压）", (int) grant.invoke(null, 30) == 2, "" + grant.invoke(null, 30));
        check("Lv.60 每次发 3 个", (int) grant.invoke(null, 60) == 3, "" + grant.invoke(null, 60));

        System.out.println("\n== 跨周刷新 supplement ==");
        long thisWeek = (long) weekStart.invoke(null, ts);
        long lastWeek = thisWeek - 7 * 86400L;
        JSONObject u1 = user(30, 0, 0, lastWeek);      // 上周已领（supplement=0）
        boolean c1 = (boolean) sync.invoke(null, u1);
        JSONObject r1 = u1.getJSONObject("retro");
        check("跨周后 supplement 刷新为 1 并自动补满（Lv.30 上限 2）",
                c1 && r1.getIntValue("supplement") == 0 && r1.getIntValue("coin") == 2,
                "supplement=" + r1.getIntValue("supplement") + " coin=" + r1.getIntValue("coin"));

        System.out.println("\n== 有缺口 → 自动领取并归零 ==");
        JSONObject u2 = user(60, 1, 1, thisWeek);      // 本周已刷新，coin 1 < 上限 3
        boolean c2 = (boolean) sync.invoke(null, u2);
        JSONObject r2 = u2.getJSONObject("retro");
        check("coin 补满到 3、supplement 归零",
                c2 && r2.getIntValue("coin") == 3 && r2.getIntValue("supplement") == 0,
                "coin=" + r2.getIntValue("coin") + " supplement=" + r2.getIntValue("supplement"));

        System.out.println("\n== 无缺口 → 保持不变 ==");
        JSONObject u3 = user(60, 3, 1, thisWeek);      // 已满且本周未领
        boolean c3 = (boolean) sync.invoke(null, u3);
        JSONObject r3 = u3.getJSONObject("retro");
        check("coin 保持 3、supplement 保持 1（不消费）",
                !c3 && r3.getIntValue("coin") == 3 && r3.getIntValue("supplement") == 1,
                "coin=" + r3.getIntValue("coin") + " supplement=" + r3.getIntValue("supplement"));

        System.out.println("\n== 等级不足时压回上限 ==");
        JSONObject u4 = user(10, 3, 0, thisWeek);      // 只有 2 上限却有 3
        boolean c4 = (boolean) sync.invoke(null, u4);
        JSONObject r4 = u4.getJSONObject("retro");
        check("Lv.10 coin 3 → 压回 2", c4 && r4.getIntValue("coin") == 2,
                "coin=" + r4.getIntValue("coin"));

        System.out.println("\n== 幂等 ==");
        JSONObject u5 = user(60, 3, 1, thisWeek);
        sync.invoke(null, u5);
        boolean again = (boolean) sync.invoke(null, u5);
        check("同一周重复登录不再改动", !again, "");

        System.out.println("\n== 源码断言 ==");
        String src = new String(Files.readAllBytes(Paths.get(System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/retro.java")),
                StandardCharsets.UTF_8);
        check("读 retroCoinMaxOfLevels", src.contains("retroCoinMaxOfLevels"), "");
        check("周起点用 Asia/Shanghai 且减 4 小时",
                src.contains("ZoneId.of(\"Asia/Shanghai\")") && src.contains("minusHours(4)"), "");
        check("unlockRetroBlock 先结算周补给",
                src.contains("syncRetroWeekly(userData);"), "");
        String acc = new String(Files.readAllBytes(Paths.get(System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/account.java")),
                StandardCharsets.UTF_8);
        check("account 接入 retro.syncRetroWeekly", acc.contains("retro.syncRetroWeekly"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
