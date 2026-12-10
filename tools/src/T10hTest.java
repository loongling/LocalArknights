import com.alibaba.fastjson.JSONObject;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** #10 五.1 签到蚀刻章必须原地合并，不能整体覆盖。 */
public class T10hTest {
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

    private static JSONObject medal(String id) {
        JSONObject m = new JSONObject(true);
        m.put("id", id);
        m.put("val", 1);
        m.put("fts", -1);
        m.put("rts", -1);
        return m;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> u = Class.forName("com.hypergryph.arknights.game.users");
        Method merge = u.getDeclaredMethod("mergeCheckInMedals", JSONObject.class, JSONObject.class);
        merge.setAccessible(true);

        JSONObject user = new JSONObject(true);
        JSONObject medalNode = new JSONObject(true);
        JSONObject medals = new JSONObject(true);
        medals.put("medal_player_charnum_01", medal("medal_player_charnum_01"));
        medals.put("medal_player_charnum_02", medal("medal_player_charnum_02"));
        medals.put("medal_stage_01", medal("medal_stage_01"));
        medalNode.put("medals", medals);
        medalNode.put("custom", new JSONObject(true));
        user.put("medal", medalNode);

        JSONObject checkin = new JSONObject(true);
        checkin.put("medal_player_login_01", medal("medal_player_login_01"));
        checkin.put("medal_player_login_02", medal("medal_player_login_02"));
        checkin.put("medal_player_login_03", medal("medal_player_login_03"));

        merge.invoke(null, user, checkin);
        JSONObject after = user.getJSONObject("medal").getJSONObject("medals");
        check("原有 3 个章仍在", after.containsKey("medal_player_charnum_01")
                && after.containsKey("medal_player_charnum_02")
                && after.containsKey("medal_stage_01"), after.keySet().toString());
        check("新增 3 个签到章", after.containsKey("medal_player_login_01")
                && after.containsKey("medal_player_login_02")
                && after.containsKey("medal_player_login_03"), "");
        check("合计 6 个章", after.size() == 6, "size=" + after.size());
        check("custom 节点保留", user.getJSONObject("medal").containsKey("custom"), "");

        // 重复签到不重复计数
        merge.invoke(null, user, checkin);
        check("重复合并仍是 6 个", after.size() == 6, "size=" + after.size());

        // 空 medalCJ 不动原数据
        merge.invoke(null, user, new JSONObject());
        check("空增量不影响", after.size() == 6, "size=" + after.size());

        // 源码不再写双层 medal.medal
        String src = new String(Files.readAllBytes(java.nio.file.Paths.get(
                System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/users.java")), StandardCharsets.UTF_8);
        check("不再有双层 medalM.put(\"medal\")", !src.contains("medalM.put(\"medal\""), "");
        check("不再用空对象整体覆盖 medals",
                !src.contains("medal.put(\"medals\", medalCJ)"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
