import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 新暴露的 5 个端点：cg 收藏 / retro 足迹奖励 / pay 订单轮询。 */
public class T16Test {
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
        System.out.println("== cg 收藏 ==");
        Class<?> cg = Class.forName("com.hypergryph.arknights.game.cg");
        Method collectionOf = cg.getDeclaredMethod("collectionOf", JSONObject.class);
        collectionOf.setAccessible(true);
        Method buildResult = cg.getDeclaredMethod("buildResult", JSONArray.class, boolean.class);
        buildResult.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONArray list = (JSONArray) collectionOf.invoke(null, user);
        check("首次调用建空 cgList", list != null && list.isEmpty(), "");
        check("写进 userData.cgCollection", user.containsKey("cgCollection"), "");

        list.add("50_i25");
        check("add 后 cgList = [50_i25]", list.size() == 1, list.toString());

        JSONObject resp = (JSONObject) buildResult.invoke(null, list, false);
        check("get 响应带 cgList", resp.getJSONArray("cgList").size() == 1, "");
        check("get 响应 modified 为空（与抓包一致）",
                resp.getJSONObject("playerDataDelta").getJSONObject("modified").isEmpty(), "");

        JSONObject resp2 = (JSONObject) buildResult.invoke(null, list, true);
        check("add 响应带 modified.cgCollection",
                resp2.getJSONObject("playerDataDelta").getJSONObject("modified")
                        .containsKey("cgCollection"), "");

        list.remove("50_i25");
        check("remove 后 cgList 为空", list.isEmpty(), "");

        System.out.println("\n== retro 足迹奖励表 ==");
        JSONObject retroTable = load("/data/excel/retro_table.json");
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        app.getField("retroTable").set(null, retroTable);

        JSONObject trailList = retroTable.getJSONObject("retroTrailList");
        check("retroTrailList 非空", trailList != null && !trailList.isEmpty(),
                trailList == null ? "null" : ("" + trailList.size()));

        // 抓包里的样本：permanent_sub_2 / trailReward_sub_2_1
        JSONObject def = trailList.getJSONObject("permanent_sub_2_A_Walk_In_The_Dust");
        JSONArray rewards = def == null ? null : def.getJSONArray("trailRewardList");
        check("permanent_sub_2 有 trailRewardList", rewards != null && !rewards.isEmpty(),
                rewards == null ? "null" : ("" + rewards.size()));

        JSONObject first = rewards == null ? null : rewards.getJSONObject(0);
        check("首条 trailRewardId = trailReward_sub_2_1",
                first != null && "trailReward_sub_2_1".equals(first.getString("trailRewardId")),
                first == null ? "" : first.getString("trailRewardId"));
        JSONObject itemDef = first == null ? null : first.getJSONObject("rewardItem");
        check("rewardItem 结构完整（id/count/type）",
                itemDef != null && itemDef.getString("id") != null
                        && itemDef.containsKey("count") && itemDef.getString("type") != null,
                itemDef == null ? "null" : itemDef.toJSONString());

        // 抓包样本的奖励是 CHAR
        boolean anyChar = false;
        if (rewards != null) {
            for (int i = 0; i < rewards.size(); i++) {
                JSONObject ri = rewards.getJSONObject(i).getJSONObject("rewardItem");
                if (ri != null && "CHAR".equals(ri.getString("type"))) {
                    anyChar = true;
                }
            }
        }
        check("足迹奖励里含 CHAR 类型（走 grantChar）", anyChar, "");

        System.out.println("\n== pay 订单轮询方法 ==");
        Class<?> pay = Class.forName("com.hypergryph.arknights.game.pay");
        boolean hasPoll = false;
        for (Method m : pay.getDeclaredMethods()) {
            if (m.getName().equals("pollUnconfirmedOrders")) {
                hasPoll = true;
            }
        }
        check("pay.pollUnconfirmedOrders 存在", hasPoll, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
