import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 贸易站「订单上限」干员加成。 */
public class T13lTest {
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
        Method parse = b.getDeclaredMethod("parseOrderLimitBonus", String.class, int.class);
        parse.setAccessible(true);

        System.out.println("== 描述解析 ==");
        check("订单上限+5 → 5",
                (int) parse.invoke(null, "进驻贸易站时，订单上限<@cc.vup>+5</>，心情每小时消耗<@cc.vup>-0.25</>", 3) == 5, "");
        check("订单获取效率+10%，且订单上限+2 → 2",
                (int) parse.invoke(null, "进驻贸易站时，订单获取效率<@cc.vup>+10%</>，且订单上限<@cc.vup>+2</>", 3) == 2, "");
        check("每级+1 个订单上限（level 3）→ 3",
                (int) parse.invoke(null, "进驻贸易站时，当前贸易站每级+1个订单上限", 3) == 3, "");
        check("每级+1 个订单上限（level 5）→ 5",
                (int) parse.invoke(null, "进驻贸易站时，当前贸易站每级+1个订单上限", 5) == 5, "");
        check("无该字段 → 0", (int) parse.invoke(null, "进驻贸易站时，订单获取效率+20%", 3) == 0, "");
        check("null → 0", (int) parse.invoke(null, (Object) null, 3) == 0, "");

        // 干员累计：char_210_stward（订单上限+5）
        Method bonus = b.getDeclaredMethod("roomCharOrderLimitBonus",
                JSONObject.class, JSONObject.class, String.class, String.class, int.class);
        bonus.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_210_stward");
        tc.put("evolvePhase", 0);
        tc.put("level", 1);
        troopChars.put("1001", tc);
        troop.put("chars", troopChars);
        user.put("troop", troop);

        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "TRADING");
        slot.put("state", 2);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        slots.put("slot_trade", slot);
        building.put("roomSlots", slots);
        JSONObject bChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", 24);
        bChars.put("1001", bc);
        building.put("chars", bChars);
        user.put("building", building);

        int withMood = (int) bonus.invoke(null, user, slots, "slot_trade", "TRADING", 3);
        check("干员提供 +5 订单上限", withMood == 5, "bonus=" + withMood);

        bc.put("ap", 0);
        int tired = (int) bonus.invoke(null, user, slots, "slot_trade", "TRADING", 3);
        check("心情归零 → 0", tired == 0, "bonus=" + tired);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
