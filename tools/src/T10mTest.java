import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** #10 二.3 悖论模拟 addonStage：保留 story、失败落库、首通源石实时下发。 */
public class T10mTest {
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
        String src = new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/charBuild.java")), StandardCharsets.UTF_8);

        int startIdx = src.indexOf("public JSONObject addonStageBattleStart");
        int finishIdx = src.indexOf("public JSONObject addonStageBattleFinish");
        int afterFinish = src.indexOf("@PostMapping", finishIdx);
        check("两个方法都存在", startIdx > 0 && finishIdx > 0, "");

        String startBody = src.substring(startIdx, finishIdx);
        String finishBody = src.substring(finishIdx, afterFinish > 0 ? afterFinish : src.length());

        System.out.println("== battleStart 保留 story ==");
        check("不再用只含 stage 的新对象覆盖 char 节点",
                !startBody.contains("char_data.put(\"stage\", result)"), "");
        check("改为补齐式：addon.getJSONObject(charId)", startBody.contains("addon.getJSONObject(charId)"), "");
        check("缺失 stage 才建 stageNode", startBody.contains("stageNode == null"), "");
        check("缺失该关卡才 put story", startBody.contains("if (!stageNode.containsKey(stageId))"), "");

        System.out.println("\n== battleFinish 失败落库 ==");
        // 失败分支：state != 3 时设置 state 后应 setUserData
        int failBranch = finishBody.indexOf("if (completeState == 1) {");
        int elseIf = finishBody.indexOf("} else if (stageData.getIntValue(\"state\") == 3) {");
        String failBody = failBranch >= 0 && elseIf > failBranch
                ? finishBody.substring(failBranch, elseIf) : "";
        check("失败分支存在", !failBody.isEmpty(), "");
        check("失败分支会 setUserData", failBody.contains("userDao.setUserData"), "");
        check("失败分支带 deleted", failBody.contains("playerDataDelta.put(\"deleted\""), "");

        System.out.println("\n== 首通源石实时下发 ==");
        check("modified 里带 status", finishBody.contains("modified.put(\"status\", statusDelta)"), "");
        check("status 增量含 diamondShard",
                finishBody.contains("statusDelta.put(\"diamondShard\""), "");
        check("成功分支带 deleted", finishBody.contains("playerDataDelta.put(\"deleted\", new JSONObject(true))"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
