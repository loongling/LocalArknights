import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 制造站 buff.speed 统一入口：repair 与 changeFormula 结果一致且含干员加成。 */
public class T13oTest {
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
        Method create = b.getMethod("createRoomNode", String.class, int.class);
        create.invoke(null, "MANUFACTURE", 1);
        create.invoke(null, "CONTROL", 1);
        Method unify = b.getDeclaredMethod("manufactureBuffSpeed",
                JSONObject.class, String.class, JSONObject.class);
        unify.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_122_beagle");     // 制造：生产力+10%，仓库容量+6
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
        slot.put("level", 1);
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
        JSONObject rooms = new JSONObject(true);
        JSONObject manuBucket = new JSONObject(true);
        JSONObject node = new JSONObject(true);
        node.put("buff", new JSONObject(true));
        manuBucket.put("slot_manu", node);
        rooms.put("MANUFACTURE", manuBucket);
        building.put("rooms", rooms);
        user.put("building", building);

        double withChar = (double) unify.invoke(null, user, "slot_manu", node);
        double baseOnly = (double) unify.invoke(null, (Object) null, "slot_manu", node);
        check("有干员时 > 只有设施倍率", withChar > baseOnly,
                "with=" + withChar + " base=" + baseOnly);
        check("干员加成约 +10%", Math.abs((withChar - baseOnly) - 0.10) < 0.02,
                "diff=" + (withChar - baseOnly));

        // 心情归零 → 与只有设施倍率相同
        bc.put("ap", 0);
        double tired = (double) unify.invoke(null, user, "slot_manu", node);
        check("心情归零 → 等于设施倍率", Math.abs(tired - baseOnly) < 1e-6,
                "tired=" + tired + " base=" + baseOnly);

        // 一致性：repairRoomData 写入的 buff.speed 应等于统一入口结果
        bc.put("ap", 24);
        Method repair = b.getMethod("repairRoomData", JSONObject.class);
        repair.invoke(null, user);
        JSONObject repaired = user.getJSONObject("building").getJSONObject("rooms")
                .getJSONObject("MANUFACTURE").getJSONObject("slot_manu");
        double written = repaired.getJSONObject("buff").getDoubleValue("speed");
        double expect = (double) unify.invoke(null, user, "slot_manu", repaired);
        check("repair 写入值 == 统一入口", Math.abs(written - expect) < 1e-6,
                "written=" + written + " expect=" + expect);

        // 容量也走统一入口：基础 24 + 干员 6 = 30
        Method capUnify = b.getDeclaredMethod("manufactureCapacity",
                JSONObject.class, String.class, int.class);
        capUnify.setAccessible(true);
        int capWith = (int) capUnify.invoke(null, user, "slot_manu", 1);
        int capBase = (int) capUnify.invoke(null, (Object) null, "slot_manu", 1);
        check("容量：基础 " + capBase + " + 干员 = " + capWith, capWith == capBase + 6, "");
        check("repair 写入容量 == 统一入口", repaired.getIntValue("capacity") == capWith,
                "written=" + repaired.getIntValue("capacity") + " expect=" + capWith);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
