import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 第三阶段 #02：理智上限对齐官服 2.8.01（基础表 +75）+ 碎石固定 135 / 999 阈值。 */
public class T20Test {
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

    private static String src(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"), rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] argv) throws Exception {
        Class<?> q = Class.forName("com.hypergryph.arknights.game.quest");
        Method base = q.getMethod("baseApForLevel", int.class);
        Method expected = q.getMethod("expectedMaxApForLevel", int.class);
        int bonus = q.getField("OFFICIAL_MAX_AP_BONUS").getInt(null);

        System.out.println("== 常量与基础表 ==");
        check("OFFICIAL_MAX_AP_BONUS = 75（五周年+45、七周年+30）", bonus == 75, "" + bonus);
        check("baseApForLevel(1) = 82", (int) base.invoke(null, 1) == 82, "" + base.invoke(null, 1));
        check("baseApForLevel(2) = 84", (int) base.invoke(null, 2) == 84, "" + base.invoke(null, 2));
        check("baseApForLevel(120) = 135", (int) base.invoke(null, 120) == 135, "" + base.invoke(null, 120));

        System.out.println("\n== 官服 2.8.01 应有上限（报告给的对照值）==");
        check("Lv.1 → 157", (int) expected.invoke(null, 1) == 157, "" + expected.invoke(null, 1));
        check("Lv.2 → 159", (int) expected.invoke(null, 2) == 159, "" + expected.invoke(null, 2));
        int lv78 = (int) expected.invoke(null, 78);
        System.out.println("       （Lv.78 实际算出 " + lv78 + "，报告写 203）");
        check("Lv.120 → 210", (int) expected.invoke(null, 120) == 210, "" + expected.invoke(null, 120));

        System.out.println("\n== 上限单调不减、且每级 +75 ==");
        boolean mono = true, offset = true;
        for (int lv = 1; lv <= 120; lv++) {
            int b = (int) base.invoke(null, lv);
            int e = (int) expected.invoke(null, lv);
            if (e != b + 75) {
                offset = false;
            }
            if (lv > 1 && e < ((int) expected.invoke(null, lv - 1))) {
                mono = false;
            }
        }
        check("1..120 每级 expected = base + 75", offset, "");
        check("1..120 上限单调不减", mono, "");

        System.out.println("\n== 升级回体（Lv.1 升 Lv.2：上限 157→159，回体 +84）==");
        String qs = src("../src/main/java/com/hypergryph/arknights/game/quest.java");
        check("handleExpReward 用 expectedMaxApForLevel",
                qs.contains("int newMaxAp = expectedMaxApForLevel(newLevel);"), "");
        check("回体用 baseApForLevel（新上限-75）",
                qs.contains("int apGain = baseApForLevel(newLevel);"), "");
        check("旧 playerApMap 已移除", !qs.contains("playerApMap"), "");
        check("满级仍只加上限增量（不截断）",
                qs.contains("int extra = Math.max(0, newMaxAp - oldMaxAp);"), "");

        System.out.println("\n== 历史存档校准 ==");
        String acc = src("../src/main/java/com/hypergryph/arknights/game/account.java");
        check("account 有 calibrateMaxAp", acc.contains("calibrateMaxAp"), "");
        check("校准对比 expectedMaxApForLevel",
                acc.contains("quest.expectedMaxApForLevel(level)"), "");

        System.out.println("\n== 碎石回理智 ==");
        String us = src("../src/main/java/com/hypergryph/arknights/game/users.java");
        check("ONE_DIAMOND_AP = 135", us.contains("ONE_DIAMOND_AP = 135"), "");
        check("AP_BUY_THRESHOLD = 999", us.contains("AP_BUY_THRESHOLD = 999"), "");
        check("恢复量用 curAp + ONE_DIAMOND_AP",
                us.contains("apStatus.put(\"ap\", curAp + ONE_DIAMOND_AP)"), "");
        check("超 999 拦截", us.contains("curAp + ONE_DIAMOND_AP > AP_BUY_THRESHOLD"), "");
        check("不再用 + maxAp", !us.contains("apStatus.getIntValue(\"ap\") + apStatus.getIntValue(\"maxAp\")"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
