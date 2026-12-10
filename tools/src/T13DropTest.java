import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 掉落数量对齐的离线测试。 */
public class T13DropTest {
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

    private static JSONObject stage(String code, int ap) {
        JSONObject s = new JSONObject(true);
        s.put("code", code);
        s.put("apCost", ap);
        return s;
    }

    private static JSONObject reward(String id, String type) {
        JSONObject r = new JSONObject(true);
        r.put("id", id);
        r.put("type", type);
        return r;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> q = Class.forName("com.hypergryph.arknights.game.quest");
        Object inst = q.getDeclaredConstructor().newInstance();
        Method ce = q.getDeclaredMethod("ceGoldTarget", String.class);
        ce.setAccessible(true);
        Method rd = q.getDeclaredMethod("resolveStageDropCount", JSONObject.class, JSONObject.class, int.class, int.class);
        rd.setAccessible(true);

        System.out.println("== CE 龙门币总额 ==");
        check("CE-1=1700", (int) ce.invoke(null, "CE-1") == 1700, "");
        check("CE-6=10000", (int) ce.invoke(null, "CE-6") == 10000, "");
        check("非 CE 返回 0", (int) ce.invoke(null, "LS-6") == 0, "");

        System.out.println("\n== 掉落数量（3 星全额）==");
        check("LS-6 高级作战记录=4",
                (int) rd.invoke(inst, stage("LS-6", 36), reward("2004", "CARD_EXP"), 3, 1) == 4, "");
        check("LS-6 中级作战记录=2",
                (int) rd.invoke(inst, stage("LS-6", 36), reward("2003", "CARD_EXP"), 3, 1) == 2, "");
        check("AP-5 采购凭证=21",
                (int) rd.invoke(inst, stage("AP-5", 30), reward("4006", "MATERIAL"), 3, 1) == 21, "");
        check("活动代币 = 理智数（21）",
                (int) rd.invoke(inst, stage("act46side_01", 21), reward("act46side_token", "ACTIVITY_ITEM"), 3, 1) == 21, "");

        System.out.println("\n== 2 星折算 / 保底 ==");
        check("LS-6 高级 2 星=3",
                (int) rd.invoke(inst, stage("LS-6", 36), reward("2004", "CARD_EXP"), 2, 1) == 3, "");
        check("未知关卡保底 1",
                (int) rd.invoke(inst, stage("main_04-01", 18), reward("30012", "MATERIAL"), 3, 1) == 1, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
