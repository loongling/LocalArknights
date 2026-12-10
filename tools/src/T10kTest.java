import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #10 四.2 经验连升多级 + 满级保留溢出理智。 */
public class T10kTest {
    private static String SOURCE = "";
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

    private static JSONObject user(int level, int exp, int ap, int maxAp) {
        JSONObject u = new JSONObject(true);
        JSONObject status = new JSONObject(true);
        status.put("level", level);
        status.put("exp", exp);
        status.put("ap", ap);
        status.put("maxAp", maxAp);
        status.put("lastApAddTime", 0);
        u.put("status", status);
        return u;
    }

    public static void main(String[] argv) throws Exception {
        SOURCE = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/quest.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        Class<?> q = Class.forName("com.hypergryph.arknights.game.quest");
        Object inst = q.getDeclaredConstructor().newInstance();
        Method exp = q.getDeclaredMethod("handleExpReward", JSONObject.class, int.class);
        exp.setAccessible(true);

        System.out.println("== 单场高经验连升 ==");
        // 1 级，给 3000 exp：500+800+1240=2540 可升到 4 级，剩 460
        JSONObject u1 = user(1, 0, 82, 82);
        exp.invoke(inst, u1, 3000);
        JSONObject s1 = u1.getJSONObject("status");
        check("1 级 + 3000exp → 升到 4 级", s1.getIntValue("level") == 4,
                "level=" + s1.getIntValue("level"));
        check("剩余经验 460", s1.getIntValue("exp") == 3000 - 500 - 800 - 1240,
                "exp=" + s1.getIntValue("exp"));
        // 官服 2.8.01：基础表 +75（Lv.4 基础 88 → 163）
        check("maxAp 同步到 163（Lv.4 基础 88 + 75）", s1.getIntValue("maxAp") == 163,
                "maxAp=" + s1.getIntValue("maxAp"));
        check("时间戳为合理的秒级值（> 1.7e9）", s1.getLongValue("lastApAddTime") > 1700000000L,
                "ts=" + s1.getLongValue("lastApAddTime"));
        check("lastApAddTime 类型是 long（源码不再 (int) 强转）",
                !SOURCE.contains("(int)(new Date().getTime() / 1000L)"), "");

        System.out.println("\n== 经验不足不升级 ==");
        JSONObject u2 = user(1, 0, 82, 82);
        exp.invoke(inst, u2, 100);
        check("100 exp 不够 500 → 仍 1 级", u2.getJSONObject("status").getIntValue("level") == 1,
                "");
        check("经验累加到 100", u2.getJSONObject("status").getIntValue("exp") == 100, "");

        System.out.println("\n== 119 → 120 保留溢出理智 ==");
        // 119 级需要 94000 exp 升级（playerExpMap[118]），给 100000
        JSONObject u3 = user(119, 0, 140, 134);
        exp.invoke(inst, u3, 100000);
        JSONObject s3 = u3.getJSONObject("status");
        check("升到 120", s3.getIntValue("level") == 120, "level=" + s3.getIntValue("level"));
        // 官服 2.8.01：Lv.120 基础 135 + 75 = 210
        check("maxAp = 210（Lv.120 基础 135 + 75）", s3.getIntValue("maxAp") == 210,
                "maxAp=" + s3.getIntValue("maxAp"));
        // 原 ap=140（已溢出），上限增量 = 210-134 = 76 → ap=216，不被截断
        check("溢出理智保留（ap=216，未被截断到 210）", s3.getIntValue("ap") == 216,
                "ap=" + s3.getIntValue("ap"));
        check("满级 exp 归零", s3.getIntValue("exp") == 0, "exp=" + s3.getIntValue("exp"));

        System.out.println("\n== 已满级不再变化 ==");
        JSONObject u4 = user(120, 0, 135, 135);
        exp.invoke(inst, u4, 999999);
        check("120 级给海量经验仍 120", u4.getJSONObject("status").getIntValue("level") == 120, "");
        check("ap 不变", u4.getJSONObject("status").getIntValue("ap") == 135, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
