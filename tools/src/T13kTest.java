import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 制造站仓库容量上限干员加成。 */
public class T13kTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MANUFACTURE", 1);
        Method parse = b.getDeclaredMethod("parseCapacityBonus", String.class);
        parse.setAccessible(true);

        System.out.println("== 描述解析 ==");
        check("仓库容量上限+10 → 10",
                (int) parse.invoke(null, "进驻制造站时，仓库容量上限<@cc.vup>+10</>，生产力<@cc.vup>+10%</>") == 10, "");
        check("仓库容量上限+6 → 6",
                (int) parse.invoke(null, "进驻制造站时，仓库容量上限+6，生产力+10%") == 6, "");
        check("负数 -12 → -12",
                (int) parse.invoke(null, "进驻制造站时，生产力+25%，仓库容量上限<@cc.vdown>-12</>") == -12, "");
        check("无该字段 → 0", (int) parse.invoke(null, "进驻制造站时，生产力+15%") == 0, "");
        check("null → 0", (int) parse.invoke(null, (Object) null) == 0, "");

        // 干员累计：char_122_beagle（仓库容量+6、生产力+10%）
        Method capBonus = b.getDeclaredMethod("roomCharCapacityBonus",
                JSONObject.class, JSONObject.class, String.class, String.class);
        capBonus.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_122_beagle");
        tc.put("evolvePhase", 0);
        tc.put("level", 1);
        troopChars.put("1001", tc);
        troop.put("chars", troopChars);
        user.put("troop", troop);

        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "MANUFACTURE");
        slot.put("state", 2);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        slots.put("slot_manu", slot);
        building.put("roomSlots", slots);
        JSONObject bChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", 24);
        bChars.put("1001", bc);
        building.put("chars", bChars);
        user.put("building", building);

        int withMood = (int) capBonus.invoke(null, user, slots, "slot_manu", "MANUFACTURE");
        check("干员提供 +6 容量", withMood == 6, "cap=" + withMood);

        bc.put("ap", 0);
        int tired = (int) capBonus.invoke(null, user, slots, "slot_manu", "MANUFACTURE");
        check("心情归零 → 0", tired == 0, "cap=" + tired);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
