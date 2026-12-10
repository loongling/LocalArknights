import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #14 回收站：干员技能（RECYCLE）要进入刷新后的 speed。 */
public class T14bTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "RECYCLE", 3);

        // 干员 char_4232_hbound: recycle_spd&cost[000] PHASE_0 Lv1 → +20%
        JSONObject user = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_4232_hbound");
        tc.put("evolvePhase", 0);
        tc.put("level", 1);
        troopChars.put("1001", tc);
        troop.put("chars", troopChars);
        user.put("troop", troop);

        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "RECYCLE");
        slot.put("state", 2);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        slots.put("slot_recycle", slot);
        building.put("roomSlots", slots);
        JSONObject bChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", 24);
        bChars.put("1001", bc);
        building.put("chars", bChars);
        user.put("building", building);

        JSONObject node = new JSONObject(true);
        node.put("cap", 0);

        Method refresh = b.getDeclaredMethod("refreshRecycleNode",
                JSONObject.class, JSONObject.class, int.class, JSONObject.class, String.class);
        refresh.setAccessible(true);

        refresh.invoke(null, node, slot, 3, user, "slot_recycle");
        double withChar = node.getDoubleValue("speed");
        double buffWith = node.getJSONObject("buff").getDoubleValue("speed");
        check("回收站 speed > 0", withChar > 0, "speed=" + withChar);
        check("buff.speed 含干员加成（≥0.20）", buffWith >= 0.2 - 1e-9, "buff.speed=" + buffWith);

        // 心情归零 → 干员加成应消失
        bc.put("ap", 0);
        JSONObject node2 = new JSONObject(true);
        node2.put("cap", 0);
        refresh.invoke(null, node2, slot, 3, user, "slot_recycle");
        double tired = node2.getJSONObject("buff").getDoubleValue("speed");
        check("心情归零后 buff.speed < 0.20", tired < 0.2 - 1e-9, "buff.speed=" + tired);

        // 不传 userData（两参重载）→ 只有在岗人数基础 buff
        JSONObject node3 = new JSONObject(true);
        node3.put("cap", 0);
        Method refresh2 = b.getDeclaredMethod("refreshRecycleNode",
                JSONObject.class, JSONObject.class, int.class);
        refresh2.setAccessible(true);
        refresh2.invoke(null, node3, slot, 3);
        check("两参重载仍可用（无干员加成）",
                node3.getJSONObject("buff").getDoubleValue("speed") < 0.2 - 1e-9,
                "buff.speed=" + node3.getJSONObject("buff").getDoubleValue("speed"));

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
