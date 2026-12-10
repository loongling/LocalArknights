import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 会客室 / 加工站 等房间的技能加成。 */
public class T13eTest {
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

    private static JSONObject user(String charId, int level, int ap) {
        JSONObject userData = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", charId);
        tc.put("evolvePhase", 0);
        tc.put("level", level);
        troopChars.put("1001", tc);
        JSONObject troop = new JSONObject(true);
        troop.put("chars", troopChars);
        userData.put("troop", troop);
        JSONObject building = new JSONObject(true);
        JSONObject buildingChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", ap);
        buildingChars.put("1001", bc);
        building.put("chars", buildingChars);
        userData.put("building", building);
        return userData;
    }

    private static JSONObject slots() {
        JSONObject slot = new JSONObject(true);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        JSONObject s = new JSONObject(true);
        s.put("slot_1", slot);
        return s;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MANUFACTURE", 1);

        Method applyRoom = b.getDeclaredMethod("applyRoomBuff",
                JSONObject.class, JSONObject.class, JSONObject.class, String.class, String.class);
        applyRoom.setAccessible(true);

        // char_009_12fce: meet_spd[020] PHASE_0 Lv1 +20%
        JSONObject node = new JSONObject(true);
        node.put("buff", new JSONObject(true));
        applyRoom.invoke(null, node, user("char_009_12fce", 1, 24), slots(), "slot_1", "MEETING");
        double meet = node.getJSONObject("buff").getDoubleValue("speed");
        check("会客室 Lv1 → +0.20", Math.abs(meet - 0.20) < 1e-6, "speed=" + meet);

        // 制造站技能不作用于会客室
        JSONObject node2 = new JSONObject(true);
        node2.put("buff", new JSONObject(true));
        applyRoom.invoke(null, node2, user("char_286_cast3", 30, 24), slots(), "slot_1", "MEETING");
        double wrong = node2.getJSONObject("buff").getDoubleValue("speed");
        check("制造技能不作用于会客室 → 0", Math.abs(wrong) < 1e-9, "speed=" + wrong);

        // 心情归零 → 0
        JSONObject node3 = new JSONObject(true);
        node3.put("buff", new JSONObject(true));
        applyRoom.invoke(null, node3, user("char_009_12fce", 1, 0), slots(), "slot_1", "MEETING");
        double tired = node3.getJSONObject("buff").getDoubleValue("speed");
        check("心情归零 → 0", Math.abs(tired) < 1e-9, "speed=" + tired);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
