import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 训练室 / 加工站 / 招募室 房间加成 + 制造时间推进不丢干员加成。 */
public class T13fTest {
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

    private static double speed(Method applyRoom, String charId, int level, int ap, String roomType)
            throws Exception {
        Object b = null;
        JSONObject node = new JSONObject(true);
        node.put("buff", new JSONObject(true));
        applyRoom.invoke(b, node, user(charId, level, ap), slots(), "slot_1", roomType);
        return node.getJSONObject("buff").getDoubleValue("speed");
    }

    public static void main(String[] argv) throws Exception {
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MANUFACTURE", 1);
        Method applyRoom = b.getDeclaredMethod("applyRoomBuff",
                JSONObject.class, JSONObject.class, JSONObject.class, String.class, String.class);
        applyRoom.setAccessible(true);

        // 找一个 WORKSHOP / TRAINING 技能干员
        JSONObject charBuffs = (JSONObject) field(b, "BUILDING_CHAR_BUFFS");
        JSONObject buffs = (JSONObject) field(b, "BUILDING_BUFFS");
        String workshopChar = null, trainingChar = null;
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
                    String bid = bd.getJSONObject(k).getString("buffId");
                    JSONObject def = buffs.getJSONObject(bid);
                    if (def == null || def.getDoubleValue("efficiency") <= 0) {
                        continue;
                    }
                    // 只挑 PHASE_0 且 level<=30 就能解锁的，避免条件不满足导致 0
                    JSONObject cond = bd.getJSONObject(k).getJSONObject("cond");
                    if (cond != null) {
                        String ph = cond.getString("phase");
                        int needLv = cond.getIntValue("level");
                        if (ph != null && !"PHASE_0".equals(ph)) {
                            continue;
                        }
                        if (needLv > 30) {
                            continue;
                        }
                    }
                    if (workshopChar == null && "WORKSHOP".equals(def.getString("roomType"))) {
                        workshopChar = cid;
                    }
                    if (trainingChar == null && "TRAINING".equals(def.getString("roomType"))) {
                        trainingChar = cid;
                    }
                    if (workshopChar != null && trainingChar != null) {
                        break outer;
                    }
                }
            }
        }
        check("找到 WORKSHOP 技能干员", workshopChar != null, String.valueOf(workshopChar));
        check("找到 TRAINING 技能干员", trainingChar != null, String.valueOf(trainingChar));

        if (workshopChar != null) {
            double s = speed(applyRoom, workshopChar, 30, 24, "WORKSHOP");
            check("加工站加成 > 0", s > 0, "speed=" + s);
        }
        if (trainingChar != null) {
            double s = speed(applyRoom, trainingChar, 30, 24, "TRAINING");
            check("训练室加成 > 0", s > 0, "speed=" + s);
            double tired = speed(applyRoom, trainingChar, 30, 0, "TRAINING");
            check("训练室心情归零 → 0", Math.abs(tired) < 1e-9, "speed=" + tired);
        }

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
