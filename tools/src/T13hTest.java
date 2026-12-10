import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 控制中枢全局加成（从描述解析，无条件才计入，同种效果取最高）。 */
public class T13hTest {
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
        Method parse = b.getDeclaredMethod("parseUnconditionalGlobalBonus", String.class, String.class);
        parse.setAccessible(true);

        String kw = "所有制造站";
        System.out.println("== 无条件全局加成 ==");
        check("最高权限 +2%",
                Math.abs((double) parse.invoke(null, "进驻控制中枢时，所有制造站生产力+2%（同种效果取最高）", kw) - 2.0) < 1e-9, "");
        check("带标签也能解析",
                Math.abs((double) parse.invoke(null,
                        "进驻控制中枢时，所有制造站生产力<@cc.vup>+2%</>（同种效果取最高）", kw) - 2.0) < 1e-9, "");
        check("小数 0.5%",
                Math.abs((double) parse.invoke(null, "进驻控制中枢时，所有制造站生产力+0.5%", kw) - 0.5) < 1e-9, "");

        System.out.println("\n== 有条件 → 0 ==");
        check("「每有 20 点热情值」跳过",
                (double) parse.invoke(null,
                        "进驻控制中枢时，所有生产贵金属类配方的制造站生产力+0.5%，每有20点热情值，所有生产贵金属类配方的制造站生产力+0.5%",
                        kw) == 0.0, "");
        check("「每个进驻在制造站的骑士」跳过",
                (double) parse.invoke(null, "进驻控制中枢时，每个进驻在制造站的骑士干员生产力+7%", kw) == 0.0, "");

        System.out.println("\n== 关键词不匹配 → 0 ==");
        check("贸易站描述用制造关键词 → 0",
                (double) parse.invoke(null, "进驻控制中枢时，所有贸易站订单获取效率+20%", kw) == 0.0, "");
        check("非 CONTROL 描述 → 0",
                (double) parse.invoke(null, "进驻制造站时，生产力+15%", kw) == 0.0, "");
        check("null 安全", (double) parse.invoke(null, null, kw) == 0.0, "");

        System.out.println("\n== 中枢干员实际加成 ==");
        JSONObject charBuffs = (JSONObject) field(b, "BUILDING_CHAR_BUFFS");
        JSONObject buffs = (JSONObject) field(b, "BUILDING_BUFFS");
        // 找一个有无条件 CONTROL 全局技能的干员
        String ctrlChar = null;
        String ctrlBuffId = null;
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
                    if (def == null || !"CONTROL".equals(def.getString("roomType"))) {
                        continue;
                    }
                    double pct = (double) parse.invoke(null, def.getString("description"), kw);
                    if (pct > 0) {
                        JSONObject cond = bd.getJSONObject(k).getJSONObject("cond");
                        if (cond == null || ("PHASE_0".equals(cond.getString("phase"))
                                && cond.getIntValue("level") <= 1)) {
                            ctrlChar = cid;
                            ctrlBuffId = bid;
                            break outer;
                        }
                    }
                }
            }
        }
        check("找到含无条件全局加成的中枢技能", ctrlChar != null,
                ctrlChar + " / " + ctrlBuffId);

        if (ctrlChar != null) {
            Method bonus = b.getDeclaredMethod("controlGlobalBonus", JSONObject.class, String.class);
            bonus.setAccessible(true);
            JSONObject user = new JSONObject(true);
            JSONObject troop = new JSONObject(true);
            JSONObject troopChars = new JSONObject(true);
            JSONObject tc = new JSONObject(true);
            tc.put("charId", ctrlChar);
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
            JSONArray ids = new JSONArray();
            ids.add(1001);
            slot.put("charInstIds", ids);
            slots.put("slot_control", slot);
            building.put("roomSlots", slots);
            JSONObject bChars = new JSONObject(true);
            JSONObject bc = new JSONObject(true);
            bc.put("ap", 24);
            bChars.put("1001", bc);
            building.put("chars", bChars);
            user.put("building", building);

            double got = (double) bonus.invoke(null, user, kw);
            check("中枢干员提供 > 0 的制造全局加成", got > 0, "bonus=" + got);

            // 心情归零 → 0
            bc.put("ap", 0);
            double tired = (double) bonus.invoke(null, user, kw);
            check("心情归零 → 0", tired == 0.0, "bonus=" + tired);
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
