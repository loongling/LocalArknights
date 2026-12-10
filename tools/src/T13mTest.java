import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 心情速率修正（心情每小时消耗 ±N / 自身恢复 +N）。 */
public class T13mTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "TRADING", 1);
        Method parse = b.getDeclaredMethod("parseMoodRatePerHour", String.class);
        parse.setAccessible(true);

        System.out.println("== 速率解析（正=更省/恢复）==");
        check("心情每小时消耗 -0.25 → +0.25",
                Math.abs((double) parse.invoke(null, "进驻贸易站时，订单上限+5，心情每小时消耗<@cc.vup>-0.25</>") - 0.25) < 1e-9, "");
        check("心情每小时消耗 +2 → -2",
                Math.abs((double) parse.invoke(null, "进驻人力办公室时，联络速度+45%，心情每小时消耗<@cc.vup>+2</>") + 2.0) < 1e-9, "");
        check("心情每小时消耗 -0.52 → +0.52",
                Math.abs((double) parse.invoke(null, "进驻发电站时，心情每小时消耗<@cc.vdown>-0.52</>") - 0.52) < 1e-9, "");
        check("自身心情每小时恢复 +0.7 → +0.7",
                Math.abs((double) parse.invoke(null, "进驻宿舍时，自身心情每小时恢复<@cc.vup>+0.7</>") - 0.7) < 1e-9, "");

        System.out.println("\n== 带条件 → 0（不静态推断）==");
        check("「生产作战记录类配方时」跳过",
                (double) parse.invoke(null, "进驻制造站时，生产作战记录类配方时，心情每小时消耗<@cc.vup>-0.25</>") == 0.0, "");
        check("「每有 8 点热情值」跳过",
                (double) parse.invoke(null, "进驻控制中枢时，每有8点热情值，自身心情每小时消耗+0.01") == 0.0, "");
        check("「宿舍内每有 1 名」跳过",
                (double) parse.invoke(null, "进驻贸易站时，宿舍内每有1名干员则感知信息+1") == 0.0, "");
        check("无该字段 → 0", (double) parse.invoke(null, "进驻贸易站时，订单获取效率+20%") == 0.0, "");
        check("null → 0", (double) parse.invoke(null, (Object) null) == 0.0, "");

        System.out.println("\n== 干员累计 ==");
        Method perHour = b.getDeclaredMethod("charMoodRatePerHour",
                JSONObject.class, String.class, String.class);
        perHour.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_210_stward");   // 订单上限+5，心情每小时消耗-0.25
        tc.put("evolvePhase", 0);
        tc.put("level", 1);
        troopChars.put("1001", tc);
        troop.put("chars", troopChars);
        user.put("troop", troop);

        double trading = (double) perHour.invoke(null, user, "1001", "TRADING");
        check("贸易站 → +0.25/小时", Math.abs(trading - 0.25) < 1e-9, "v=" + trading);
        double manu = (double) perHour.invoke(null, user, "1001", "MANUFACTURE");
        check("换到制造站 → 0（技能只作用贸易站）", manu == 0.0, "v=" + manu);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
