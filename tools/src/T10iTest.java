import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** #10 三.4 sendClue：board 上的线索不能寄出 + 投递到好友 receiveStock。 */
public class T10iTest {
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
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MEETING", 1);
        Method onBoard = b.getDeclaredMethod("clueOnBoard", JSONObject.class, String.class);
        onBoard.setAccessible(true);

        JSONObject node = new JSONObject(true);
        JSONObject board = new JSONObject(true);
        board.put("clue_1", new JSONObject());
        board.put("clue_7", new JSONObject());
        node.put("board", board);

        check("board 上的 clue_1 → true", (boolean) onBoard.invoke(null, node, "clue_1"), "");
        check("board 上的 clue_7 → true", (boolean) onBoard.invoke(null, node, "clue_7"), "");
        check("不在 board 的 clue_3 → false", !(boolean) onBoard.invoke(null, node, "clue_3"), "");

        JSONObject noBoard = new JSONObject(true);
        check("无 board 节点 → false", !(boolean) onBoard.invoke(null, noBoard, "clue_1"), "");
        check("node 为 null → false", !(boolean) onBoard.invoke(null, (Object) null, "clue_1"), "");
        check("clueId 为 null → false", !(boolean) onBoard.invoke(null, node, (Object) null), "");

        // 源码断言：投递逻辑存在
        String src = new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/building.java")), StandardCharsets.UTF_8);
        check("sendClue 会写好友 receiveStock", src.contains("sendClue 已投递"), "");
        check("sendClue 有 board 拦截", src.contains("该线索正在线索板上使用，不能寄出"), "");

        int idx = src.indexOf("public JSONObject sendClue");
        int end = src.indexOf("@PostMapping", idx);
        String body = src.substring(idx, end > 0 ? end : src.length());
        check("board 拦截在移除库存之前",
                body.indexOf("clueOnBoard") < body.indexOf("ownStock.remove"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
