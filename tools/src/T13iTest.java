import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 控制中枢全局加成写入 buff.manufacture / buff.trading（客户端可显示）。 */
public class T13iTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "CONTROL", 1);
        Method bonus = b.getDeclaredMethod("controlGlobalBonus", JSONObject.class, String.class);
        bonus.setAccessible(true);

        // char_4217_makoto 有 control_prod_spd[999]（所有制造站 +2%）
        JSONObject user = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_4217_makoto");
        tc.put("evolvePhase", 0);
        tc.put("level", 1);
        troopChars.put("1001", tc);
        troop.put("chars", troopChars);
        user.put("troop", troop);

        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "CONTROL");
        slot.put("state", 2);
        slot.put("level", 1);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        slots.put("slot_34", slot);
        building.put("roomSlots", slots);
        JSONObject bChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", 24);
        bChars.put("1001", bc);
        building.put("chars", bChars);
        building.put("rooms", new JSONObject(true));
        user.put("building", building);

        double manu = (double) bonus.invoke(null, user, "所有制造站");
        check("中枢提供制造全局加成 0.02", Math.abs(manu - 0.02) < 1e-9, "manu=" + manu);
        double trade = (double) bonus.invoke(null, user, "所有贸易站");
        check("该干员不提供贸易加成（0）", trade == 0.0, "trade=" + trade);

        // 直接验证 repairRoomData 会把值写进 CONTROL.buff
        Method repair = b.getMethod("repairRoomData", JSONObject.class);
        repair.invoke(null, user);
        JSONObject control = user.getJSONObject("building").getJSONObject("rooms").getJSONObject("CONTROL");
        if (control == null || control.isEmpty()) {
            check("repairRoomData 生成 CONTROL 节点", false, "CONTROL 为空");
        } else {
            check("repairRoomData 生成 CONTROL 节点", true, control.keySet().toString());
            JSONObject node = control.getJSONObject("slot_34");
            JSONObject buff = node == null ? null : node.getJSONObject("buff");
            double manuSpeed = buff == null || buff.getJSONObject("manufacture") == null
                    ? -1 : buff.getJSONObject("manufacture").getDoubleValue("speed");
            check("CONTROL.buff.manufacture.speed = 0.02",
                    Math.abs(manuSpeed - 0.02) < 1e-9, "manuSpeed=" + manuSpeed);
        }

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
