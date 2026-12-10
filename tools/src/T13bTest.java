import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** #13 制造站干员技能加成（含心情归零停效）。 */
public class T13bTest {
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
        Method apply = b.getDeclaredMethod("applyManufactureBuff",
                JSONObject.class, JSONObject.class, JSONObject.class, String.class);
        apply.setAccessible(true);

        // 直接读真实数据：char_286_cast3 有 manu_formula_spd[010]（30%，需 PHASE_0 Lv30）
        Field fBuffs = b.getDeclaredField("BUILDING_BUFFS");
        fBuffs.setAccessible(true);
        Field fCharBuffs = b.getDeclaredField("BUILDING_CHAR_BUFFS");
        fCharBuffs.setAccessible(true);
        JSONObject buffs = (JSONObject) fBuffs.get(null);
        JSONObject charBuffs = (JSONObject) fCharBuffs.get(null);
        if (buffs == null || charBuffs == null) {
            // 触发一次 loadLayout：通过 createRoomNode 间接初始化
            b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MANUFACTURE", 1);
            buffs = (JSONObject) fBuffs.get(null);
            charBuffs = (JSONObject) fCharBuffs.get(null);
        }
        check("建筑技能表已加载", buffs != null && charBuffs != null,
                buffs == null ? "null" : "buffs=" + buffs.size() + " chars=" + charBuffs.size());

        String charId = "char_286_cast3";
        JSONObject troopChar = new JSONObject(true);
        troopChar.put("charId", charId);
        troopChar.put("evolvePhase", 0);
        troopChar.put("level", 30);

        JSONObject troopChars = new JSONObject(true);
        troopChars.put("1001", troopChar);
        JSONObject userData = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        troop.put("chars", troopChars);
        userData.put("troop", troop);
        JSONObject buildingNode = new JSONObject(true);
        JSONObject buildingChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", 24);
        buildingChars.put("1001", bc);
        buildingNode.put("chars", buildingChars);
        userData.put("building", buildingNode);

        JSONObject slot = new JSONObject(true);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        JSONObject slots = new JSONObject(true);
        slots.put("slot_1", slot);

        JSONObject node = new JSONObject(true);
        node.put("buff", new JSONObject(true));
        apply.invoke(null, node, userData, slots, "slot_1");
        double speed = node.getJSONObject("buff").getDoubleValue("speed");
        check("Lv30 干员提供 +30% 生产力", Math.abs(speed - 0.30) < 1e-6, "speed=" + speed);

        // 心情归零 → 0
        bc.put("ap", 0);
        node.put("buff", new JSONObject(true));
        apply.invoke(null, node, userData, slots, "slot_1");
        double speed0 = node.getJSONObject("buff").getDoubleValue("speed");
        check("心情归零 → 技能不生效", Math.abs(speed0) < 1e-9, "speed=" + speed0);

        // 等级不足（Lv29 < 30）→ 0
        bc.put("ap", 24);
        troopChar.put("level", 29);
        node.put("buff", new JSONObject(true));
        apply.invoke(null, node, userData, slots, "slot_1");
        double speedLow = node.getJSONObject("buff").getDoubleValue("speed");
        check("等级未达标 → 0", Math.abs(speedLow) < 1e-9, "speed=" + speedLow);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
