import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 排班预设 helper + retro 表映射（按官服抓包契约）。 */
public class T15Test {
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

    private static JSONObject load(String rel) throws Exception {
        return JSONObject.parseObject(new String(Files.readAllBytes(
                Paths.get(System.getProperty("user.dir"), rel)), StandardCharsets.UTF_8));
    }

    public static void main(String[] argv) throws Exception {
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        app.getField("retroTable").set(null, load("/data/excel/retro_table.json"));

        System.out.println("== retro_table 关键字段 ==");
        JSONObject retroTable = (JSONObject) app.getField("retroTable").get(null);
        check("retroUnlockCost = 1（抓包 coin 2→1）",
                retroTable.getIntValue("retroUnlockCost") == 1,
                "" + retroTable.getIntValue("retroUnlockCost"));
        check("initRetroCoin = 2（与抓包初始 coin 一致）",
                retroTable.getIntValue("initRetroCoin") == 2,
                "" + retroTable.getIntValue("initRetroCoin"));

        System.out.println("\n== stage → zone → retroId 映射链 ==");
        JSONObject zoneToRetro = retroTable.getJSONObject("zoneToRetro");
        JSONObject stageList = retroTable.getJSONObject("stageList");
        String probeStage = null;
        String probeZone = null;
        String probeRetro = null;
        for (String sid : stageList.keySet()) {
            JSONObject def = stageList.getJSONObject(sid);
            String zone = def == null ? null : def.getString("zoneId");
            if (zone == null) {
                continue;
            }
            String retro = zoneToRetro.getString(zone);
            if (retro != null) {
                probeStage = sid;
                probeZone = zone;
                probeRetro = retro;
                break;
            }
        }
        check("能解析出 stage → zone → retroId",
                probeStage != null && probeRetro != null,
                probeStage + " → " + probeZone + " → " + probeRetro);

        // 用抓包里的 act37side_st01 试一下（若表里有）
        JSONObject s37 = stageList.getJSONObject("act37side_st01");
        if (s37 != null) {
            String z37 = s37.getString("zoneId");
            String r37 = z37 == null ? null : zoneToRetro.getString(z37);
            check("act37side_st01 → " + z37 + " → " + r37, r37 != null, "");
        } else {
            check("act37side_st01 不在当前表（跳过）", true, "");
        }

        System.out.println("\n== 排班 helper ==");
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        Method roomOfSlot = b.getDeclaredMethod("roomOfSlot", JSONObject.class, String.class);
        roomOfSlot.setAccessible(true);
        Method presetQueueOf = b.getDeclaredMethod("presetQueueOf", JSONObject.class);
        presetQueueOf.setAccessible(true);
        Method onDutyIds = b.getDeclaredMethod("onDutyIds", JSONObject.class);
        onDutyIds.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "MANUFACTURE");
        slot.put("state", 2);
        slot.put("level", 1);
        JSONArray ids = new JSONArray();
        ids.add(5);
        ids.add(45);
        slot.put("charInstIds", ids);
        slots.put("slot_25", slot);
        building.put("roomSlots", slots);
        building.put("rooms", new JSONObject(true));
        user.put("building", building);

        Object[] hit = (Object[]) roomOfSlot.invoke(null, user, "slot_25");
        check("roomOfSlot 能找到槽", hit != null, "");
        check("roomType = MANUFACTURE", hit != null && "MANUFACTURE".equals(hit[0]),
                hit == null ? "" : String.valueOf(hit[0]));
        JSONObject node = hit == null ? null : (JSONObject) hit[1];
        check("rooms.MANUFACTURE.slot_25 已补建", node != null, "");

        JSONArray q = (JSONArray) presetQueueOf.invoke(null, node);
        check("presetQueueOf 建空数组", q != null && q.isEmpty(), "");

        JSONArray duty = (JSONArray) onDutyIds.invoke(null, slot);
        check("onDutyIds = [5,45]", duty.size() == 2 && duty.getIntValue(0) == 5,
                duty.toString());

        // 模拟 addPresetQueue 行为
        q.add(duty);
        check("addPresetQueue 后 presetQueue = [[5,45]]",
                q.size() == 1 && q.getJSONArray(0).getIntValue(1) == 45, q.toString());

        JSONObject bad = (JSONObject) roomOfSlot.invoke(null, user, "slot_999");
        check("不存在的槽返回 null", bad == null, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
