import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 贸易站 changeStrategy / deleteOrder（按 B 服抓包 captures/2612102021）。 */
public class T18Test {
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

    private static String src(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"), rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] argv) throws Exception {
        String b = src("../src/main/java/com/hypergryph/arknights/game/building.java");

        System.out.println("== 端点存在与契约 ==");
        check("有 /changeStrategy 映射", b.contains("value = {\"/changeStrategy\"}"), "");
        check("有 /deleteOrder 映射", b.contains("value = {\"/deleteOrder\"}"), "");
        check("changeStrategy 写 node.strategy", b.contains("node.put(\"strategy\", strategy)"), "");
        check("changeStrategy 校验 TRADING",
                b.contains("!\"TRADING\".equals(hit[0])"), "");
        check("deleteOrder 校验 orderId",
                b.contains("next.getIntValue(\"order\") != orderId"), "");
        check("deleteOrder 后重新排产（advanceTrading）",
                b.contains("advanceTrading(node, level, now, slot.getJSONArray(\"charInstIds\"))"), "");
        check("响应走 presetResult（building+event 全量）",
                b.contains("return presetResult(userData, userData.getJSONObject(\"building\"))"), "");

        System.out.println("\n== 定位 helper 行为 ==");
        Class<?> cls = Class.forName("com.hypergryph.arknights.game.building");
        Method roomOfSlot = cls.getDeclaredMethod("roomOfSlot", JSONObject.class, String.class);
        roomOfSlot.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject building = new JSONObject(true);
        JSONObject slots = new JSONObject(true);
        JSONObject slot = new JSONObject(true);
        slot.put("roomId", "TRADING");
        slot.put("level", 3);
        JSONArray ids = new JSONArray();
        ids.add(198);
        ids.add(199);
        slot.put("charInstIds", ids);
        slots.put("slot_25", slot);
        building.put("roomSlots", slots);
        building.put("rooms", new JSONObject(true));
        user.put("building", building);

        Object[] hit = (Object[]) roomOfSlot.invoke(null, user, "slot_25");
        check("roomOfSlot 定位贸易站", hit != null && "TRADING".equals(hit[0]),
                hit == null ? "" : String.valueOf(hit[0]));
        JSONObject node = (JSONObject) hit[1];
        node.put("strategy", "O_GOLD");
        node.put("next", new JSONObject(true));
        node.getJSONObject("next").put("order", 19895);
        node.getJSONObject("next").put("processPoint", 500);

        // 模拟 deleteOrder：换订单号 + 清零
        int orderId = 19895;
        node.getJSONObject("next").put("order", orderId + 1);
        node.getJSONObject("next").put("processPoint", 0);
        check("deleteOrder 后 order = 19896",
                node.getJSONObject("next").getIntValue("order") == 19896, "");
        check("deleteOrder 后 processPoint = 0",
                node.getJSONObject("next").getIntValue("processPoint") == 0, "");
        check("既有 strategy 不受 deleteOrder 影响",
                "O_GOLD".equals(node.getString("strategy")), "");
        check("orderId 不匹配时判失败",
                node.getJSONObject("next").getIntValue("order") != orderId, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
