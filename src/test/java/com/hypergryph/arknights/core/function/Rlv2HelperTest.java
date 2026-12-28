package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Rlv2HelperTest {

    /** rogue_3 的树直接在主题下，rogue_5 在 commonDevelopment 下 */
    private static void loadTrees() {
        String tree = "{'developments':{"
                + "'a':{'nodeType':'NORMAL','frontNodeId':[]},"
                + "'b':{'nodeType':'KEY','frontNodeId':['a']},"
                + "'c':{'nodeType':'KEY','frontNodeId':['a']},"
                + "'diff':{'nodeType':'DIFFICULTY','frontNodeId':['b','c']}}}";
        ArknightsApplication.roguelikeTopicTable = JSONObject.parseObject(
                "{'customizeData':{'rogue_3':" + tree + ",'rogue_5':{'commonDevelopment':" + tree + "}}}");
    }

    private static JSONObject unlocked(String... ids) {
        JSONObject out = new JSONObject(true);
        for (String id : ids) {
            out.put(id, 1);
        }
        return out;
    }

    @Test
    void lightsDifficultyNodeWhenAnyFrontNodeIsLit() {
        loadTrees();
        for (String theme : new String[]{"rogue_3", "rogue_5"}) {
            for (String front : new String[]{"b", "c"}) {
                JSONObject nodes = unlocked("a", front);
                assertTrue(Rlv2Helper.lightDifficultyNodes(theme, nodes));
                assertEquals(unlocked("a", front, "diff"), nodes);
                assertFalse(Rlv2Helper.lightDifficultyNodes(theme, nodes));
            }
        }
    }

    @Test
    void keepsDifficultyNodeLockedWithoutFrontNodes() {
        loadTrees();
        JSONObject nodes = unlocked("a");
        assertFalse(Rlv2Helper.lightDifficultyNodes("rogue_5", nodes));
        assertFalse(Rlv2Helper.lightDifficultyNodes("rogue_1", nodes));
        assertEquals(unlocked("a"), nodes);
    }

    @Test
    void ensureLightsMissingDifficultyNodesInOldSaves() {
        loadTrees();
        JSONObject outer = new JSONObject(true);
        for (int i = 1; i <= 6; i++) {
            JSONObject buff = new JSONObject(true);
            buff.put("pointCost", 3);
            buff.put("unlocked", i == 5 ? unlocked("a", "b") : unlocked());
            JSONObject themeOuter = new JSONObject(true);
            themeOuter.put("buff", buff);
            outer.put("rogue_" + i, themeOuter);
        }
        JSONObject rlv2 = new JSONObject(true);
        rlv2.put("outer", outer);
        rlv2.put("current", new JSONObject(true));
        JSONObject user = new JSONObject(true);
        user.put("rlv2", rlv2);

        assertTrue(Rlv2Helper.ensure(user));
        JSONObject buff = outer.getJSONObject("rogue_5").getJSONObject("buff");
        assertEquals(unlocked("a", "b", "diff"), buff.getJSONObject("unlocked"));
        assertEquals(3, buff.getIntValue("pointCost"));
        assertFalse(Rlv2Helper.ensure(user));
    }
}
