import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 POWER 房间干员加成同样要受心情（ap）约束。 */
public class T13jTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "POWER", 1);

        JSONObject charBuffs = (JSONObject) field(b, "BUILDING_CHAR_BUFFS");
        JSONObject buffs = (JSONObject) field(b, "BUILDING_BUFFS");

        // 找一个 POWER 类技能、PHASE_0 + Lv1 可解锁的干员
        String powerChar = null;
        outer:
        for (String cid : charBuffs.keySet()) {
            JSONArray groups = charBuffs.getJSONObject(cid).getJSONArray("buffChar");
            if (groups == null) {
                continue;
            }
            for (int g = 0; g < groups.size(); g++) {
                JSONArray bd = groups.getJSONObject(g).getJSONArray("buffData");
                if (bd == null) {
                    continue;
                }
                for (int k = 0; k < bd.size(); k++) {
                    JSONObject def = buffs.getJSONObject(bd.getJSONObject(k).getString("buffId"));
                    if (def == null || !"POWER".equals(def.getString("roomType"))
                            || def.getDoubleValue("efficiency") <= 0) {
                        continue;
                    }
                    // 只挑描述里带「无人」的（无人机恢复速度类），这样技能加成可区分
                    String desc = def.getString("description");
                    if (desc == null || !desc.contains("无人")) {
                        continue;
                    }
                    JSONObject cond = bd.getJSONObject(k).getJSONObject("cond");
                    if (cond == null || ("PHASE_0".equals(cond.getString("phase"))
                            && cond.getIntValue("level") <= 1)) {
                        powerChar = cid;
                        break outer;
                    }
                }
            }
        }
        check("找到 POWER 技能干员", powerChar != null, String.valueOf(powerChar));
        if (powerChar == null) {
            System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
            System.exit(fail > 0 ? 1 : 0);
        }

        JSONObject troop = new JSONObject(true);
        JSONObject troopChars = new JSONObject(true);
        JSONObject tc = new JSONObject(true);
        tc.put("charId", powerChar);
        tc.put("evolvePhase", 0);
        tc.put("level", 1);
        troopChars.put("1001", tc);
        troop.put("chars", troopChars);

        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "POWER");
        slot.put("state", 2);
        JSONArray ids = new JSONArray();
        ids.add(1001);
        slot.put("charInstIds", ids);
        slots.put("slot_power", slot);
        building.put("roomSlots", slots);
        JSONObject bChars = new JSONObject(true);
        JSONObject bc = new JSONObject(true);
        bc.put("ap", 24);
        bChars.put("1001", bc);
        building.put("chars", bChars);

        Method apply = b.getDeclaredMethod("applyPowerLaborSpeed",
                JSONObject.class, JSONObject.class, JSONObject.class);
        apply.setAccessible(true);
        JSONObject node = new JSONObject(true);
        node.put("buff", new JSONObject(true));
        JSONObject rooms = new JSONObject(true);
        JSONObject power = new JSONObject(true);
        power.put("slot_power", node);
        rooms.put("POWER", power);
        building.put("rooms", rooms);

        JSONObject user = new JSONObject(true);
        user.put("troop", troop);
        user.put("building", building);

        double withMood = (double) apply.invoke(null, building, user, slots);
        check("心情正常时提供加成 > 0", withMood > 0, "total=" + withMood);

        // 直接调三参 powerLaborSpeed 做对照，确认 ap 判断在生效
        Method direct = b.getDeclaredMethod("powerLaborSpeed",
                JSONObject.class, JSONObject.class, JSONObject.class);
        direct.setAccessible(true);
        double d1 = (double) direct.invoke(null, slot, troopChars, bChars);
        bc.put("ap", 0);
        double d2 = (double) direct.invoke(null, slot, troopChars, bChars);
        // 在岗人数基础 0.05 保留；干员技能加成随心情归零消失
        check("有心情时 = 0.05 + 技能（" + d1 + "）", d1 > 0.05, "");
        check("心情归零 → 只剩基础 0.05（" + d2 + "）", Math.abs(d2 - 0.05) < 1e-9, "");

        double tired = (double) apply.invoke(null, building, user, slots);
        check("心情归零 → 只剩基础 0.05", Math.abs(tired - 0.05) < 1e-9, "total=" + tired);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static Object field(Class<?> c, String name) throws Exception {
        java.lang.reflect.Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }
}
