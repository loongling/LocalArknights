import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 第二阶段 #01（任务全部领取/活动任务）+ #02（全局前缀）验证。 */
public class T17Test {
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
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");

        System.out.println("== 活动任务表索引（activity_table）==");
        Method entry = mh.getMethod("entry", String.class);
        Object act = entry.invoke(null, "56sideActivity_1");
        check("entry(56sideActivity_1) 能取到活动任务", act != null,
                act == null ? "null" : ((JSONObject) act).getString("template"));

        Method groupNode = mh.getMethod("groupNode", String.class);
        Object grp = groupNode.invoke(null, "act56side");
        check("groupNode(act56side) 能取到活动组", grp != null,
                grp == null ? "null" : String.valueOf(((JSONObject) grp).getJSONArray("missionIds").size()));

        check("mission_table 任务仍能取到", entry.invoke(null, "main_1") != null, "");

        System.out.println("\n== 活动代币入账 ==");
        Method coin = mh.getDeclaredMethod("grantActivityCoin",
                JSONObject.class, String.class, int.class);
        coin.setAccessible(true);
        JSONObject user = new JSONObject(true);
        JSONObject activity = new JSONObject(true);
        JSONObject type = new JSONObject(true);
        JSONObject act56 = new JSONObject(true);
        act56.put("coin", 100);
        type.put("act56side", act56);
        activity.put("TYPE_ACT9D0", type);
        user.put("activity", activity);
        boolean ok1 = (boolean) coin.invoke(null, user, "act56side_token_gift", 40);
        check("act56side_token_gift → activity.TYPE_ACT9D0.act56side.coin 100+40=140",
                ok1 && act56.getIntValue("coin") == 140, "coin=" + act56.getIntValue("coin"));
        check("未知活动代币返回 false",
                !(boolean) coin.invoke(null, user, "unknown_item", 1), "");
        check("非代币 id 返回 false",
                !(boolean) coin.invoke(null, user, "30012", 1), "");

        System.out.println("\n== CompleteStageAct 进度 ==");
        Method ev = mh.getMethod("evaluateValue", JSONObject.class, JSONObject.class);
        JSONObject entryObj = new JSONObject(true);
        entryObj.put("template", "CompleteStageAct");
        JSONArray param = new JSONArray();
        param.add("0");
        param.add("act56side_01^act56side_02");
        param.add("5");
        entryObj.put("param", param);

        JSONObject u2 = new JSONObject(true);
        JSONObject dungeon = new JSONObject(true);
        JSONObject stages = new JSONObject(true);
        JSONObject st = new JSONObject(true);
        st.put("completeTimes", 3);
        st.put("state", 3);
        stages.put("act56side_01", st);
        dungeon.put("stages", stages);
        u2.put("dungeon", dungeon);
        int v = (int) ev.invoke(null, u2, entryObj);
        check("act56side_01 通关 3 次 → 进度 3", v == 3, "v=" + v);

        JSONObject st2 = new JSONObject(true);
        st2.put("completeTimes", 9);
        st2.put("state", 3);
        stages.put("act56side_02", st2);
        int v2 = (int) ev.invoke(null, u2, entryObj);
        check("两关合计 12 次 → 封顶 5", v2 == 5, "v=" + v2);

        System.out.println("\n== 全局前缀保护（#02）==");
        Class<?> geh = Class.forName("com.hypergryph.arknights.GlobalExceptionHandler");
        Object handler = geh.getDeclaredConstructor().newInstance();
        Method isGameApi = geh.getDeclaredMethod("isGameApi", String.class);
        isGameApi.setAccessible(true);
        String[][] cases = {
                {"/cg/getCgCollection", "true"},
                {"/cg/addCgCollection", "true"},
                {"/campaignV2/sync", "true"},
                {"/act29side/getData", "true"},
                {"/act36side/xx", "true"},
                {"/explore/enter", "true"},
                {"/mainlineClue/get", "true"},
                {"/vecBreakV2/sync", "true"},
                {"/openServerV3/getCheckInReward", "true"},
                {"/npcAudio/play", "true"},
                {"/autoChessPerm/finishGuideBattle", "true"},
                {"/notAGamePath/foo", "false"},
        };
        for (String[] c : cases) {
            boolean got = (boolean) isGameApi.invoke(handler, c[0]);
            boolean want = "true".equals(c[1]);
            check(String.format("%-34s → %s", c[0], c[1]), got == want, "got=" + got);
        }

        System.out.println("\n== 源码断言 ==");
        String missionSrc = src("../src/main/java/com/hypergryph/arknights/game/mission.java");
        check("autoConfirmMissions 会补扫 SUB 桶",
                missionSrc.contains("bucketNames.add(\"SUB\")"), "");
        check("confirmMissionList 映射含尾部空格",
                missionSrc.contains("\"/confirmMissionList \""), "");
        check("领奖响应补 activity/medal（putExtraNodes）",
                missionSrc.contains("putExtraNodes(modified, UserSyncData)"), "");

        String actSrc = src("../src/main/java/com/hypergryph/arknights/game/activity.java");
        check("activity 有 confirmActivityMission", actSrc.contains("/confirmActivityMission\"")
                || actSrc.contains("\"/confirmActivityMission\""), "");
        check("activity 有 confirmActivityMissionList", actSrc.contains("confirmActivityMissionList"), "");
        check("activity 有 confirmActivityMissionGroup", actSrc.contains("confirmActivityMissionGroup"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
