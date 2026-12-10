import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #02 复查：最后 5 个模板的 evaluateValue 判定。 */
public class T02bTest {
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

    private static JSONObject entry(String template, String... params) {
        JSONObject e = new JSONObject(true);
        e.put("template", template);
        JSONArray p = new JSONArray();
        for (String s : params) {
            p.add(s);
        }
        e.put("param", p);
        return e;
    }

    public static void main(String[] argv) throws Exception {
        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        app.getField("characterJson").set(null, JSONObject.parseObject(new String(
                java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "/data/excel/character_table.json")),
                java.nio.charset.StandardCharsets.UTF_8)));
        Method ev = mh.getMethod("evaluateValue", JSONObject.class, JSONObject.class);

        System.out.println("== SetBuildingAssist ==");
        JSONObject u1 = new JSONObject(true);
        JSONObject b1 = new JSONObject(true);
        JSONArray assist = new JSONArray();
        for (int i = 0; i < 5; i++) {
            assist.add(-1);
        }
        b1.put("assist", assist);
        u1.put("building", b1);
        check("全是 -1 → 0", (int) ev.invoke(null, u1, entry("SetBuildingAssist", "0")) == 0, "");
        assist.set(2, 1001);
        check("有副手 → 1", (int) ev.invoke(null, u1, entry("SetBuildingAssist", "0")) == 1, "");

        System.out.println("\n== SetAssistCharList ==");
        JSONObject u2 = new JSONObject(true);
        JSONObject social = new JSONObject(true);
        social.put("assistCharList", new JSONArray());
        u2.put("social", social);
        check("空列表 → 0", (int) ev.invoke(null, u2, entry("SetAssistCharList", "1", "1")) == 0, "");
        JSONArray list = social.getJSONArray("assistCharList");
        JSONObject one = new JSONObject(true);
        one.put("charInstId", 1001);
        list.add(one);
        check("设了 1 个 → 1", (int) ev.invoke(null, u2, entry("SetAssistCharList", "1", "1")) == 1, "");

        System.out.println("\n== SquadFormation ==");
        JSONObject u3 = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject squads = new JSONObject(true);
        JSONObject sq = new JSONObject(true);
        JSONArray ids = new JSONArray();
        // char_122_beagle = TANK；char_123_fang = PIONEER；char_124_kroos = SNIPER；char_285_medic2 = MEDIC
        ids.add(1); ids.add(2); ids.add(3); ids.add(4);
        sq.put("charInstIds", ids);
        squads.put("squad_1", sq);
        troop.put("squads", squads);
        JSONObject chars = new JSONObject(true);
        String[][] set = {{"1", "char_122_beagle"}, {"2", "char_123_fang"},
                          {"3", "char_124_kroos"}, {"4", "char_285_medic2"}};
        for (String[] pair : set) {
            JSONObject c = new JSONObject(true);
            c.put("charId", pair[1]);
            chars.put(pair[0], c);
        }
        troop.put("chars", chars);
        u3.put("troop", troop);
        JSONObject cj = (JSONObject) app.getField("characterJson").get(null);
        System.out.println("  [debug] characterJson size=" + (cj == null ? "null" : cj.size()));
        System.out.println("  [debug] beagle profession=" + (cj == null ? "?" : (cj.getJSONObject("char_122_beagle") == null ? "no-char" : cj.getJSONObject("char_122_beagle").getString("profession"))));
        int squadVal = (int) ev.invoke(null, u3, entry("SquadFormation", "0", "PIONEER#SNIPER#MEDIC#TANK", "1"));
        check("四职业齐 → 1", squadVal == 1, "val=" + squadVal);
        int squadMiss = (int) ev.invoke(null, u3, entry("SquadFormation", "0", "PIONEER#SNIPER#MEDIC#TANK#CASTER", "1"));
        check("缺 CASTER → 0", squadMiss == 0, "val=" + squadMiss);

        System.out.println("\n== CompleteBreakReward / CompleteCampaign ==");
        JSONObject u4 = new JSONObject(true);
        JSONObject c2 = new JSONObject(true);
        JSONObject inst = new JSONObject(true);
        JSONObject node = new JSONObject(true);
        node.put("maxKills", 0);
        node.put("completeTimes", 0);
        node.put("breakReward", 0);
        inst.put("camp_1", node);
        c2.put("instances", inst);
        u4.put("campaignsV2", c2);
        check("未打剿灭 → CompleteCampaign 0",
                (int) ev.invoke(null, u4, entry("CompleteCampaign", "0", "1")) == 0, "");
        check("未领进度奖励 → CompleteBreakReward 0",
                (int) ev.invoke(null, u4, entry("CompleteBreakReward", "0")) == 0, "");
        node.put("maxKills", 350);
        check("打过 350 击杀 → CompleteCampaign 1",
                (int) ev.invoke(null, u4, entry("CompleteCampaign", "0", "1")) == 1, "");
        node.put("breakReward", 1);
        check("已领进度奖励 → CompleteBreakReward 1",
                (int) ev.invoke(null, u4, entry("CompleteBreakReward", "0")) == 1, "");

        System.out.println("\n== CompleteMainStage 2 参数 ==");
        JSONObject u5 = new JSONObject(true);
        JSONObject dungeon = new JSONObject(true);
        JSONObject stages = new JSONObject(true);
        JSONObject st = new JSONObject(true);
        st.put("completeTimes", 2);
        st.put("state", 3);
        stages.put("main_00-01", st);
        dungeon.put("stages", stages);
        u5.put("dungeon", dungeon);
        int mainVal = (int) ev.invoke(null, u5, entry("CompleteMainStage", "1", "main_00-01"));
        check("2 参数也能算（不再恒 0）", mainVal >= 1, "val=" + mainVal);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
