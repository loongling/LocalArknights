package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class GachaPoolRulesTest {
    static final String POOL = "SPECIAL_TEST";

    static JSONObject table(String type) {
        JSONObject table = JSONObject.parseObject("""
                {"specialGachaPercentDict":{"4":0.6,"5":1.0},
                 "gachaPoolClient":[{"gachaPoolId":"SPECIAL_TEST","guarantee5Avail":1,"guarantee5Count":10,
                 "dynMeta":{"rarityPickCharDict":{"TIER_5":["char_11_a","char_12_b","char_13_c","char_14_d"],
                                                  "TIER_6":["char_21_e","char_22_f","char_23_g","char_24_h"]},
                            "pickUpPerCharPercent":{"TIER_5":0.1666625,"TIER_6":0.25}}}]}
                """);
        table.getJSONArray("gachaPoolClient").getJSONObject(0).put("gachaRuleType", type);
        return table;
    }

    static JSONObject data() {
        return JSONObject.parseObject("""
                {"detailInfo":{"availCharInfo":{"perAvailList":[
                  {"rarityRank":5,"totalPercent":0.02,"charIdList":["char_21_e","char_22_f","char_23_g","char_24_h"]},
                  {"rarityRank":4,"totalPercent":0.08,"charIdList":["char_11_a","char_12_b","char_13_c","char_14_d","char_15_i"]},
                  {"rarityRank":3,"totalPercent":0.50,"charIdList":["char_31_j"]},
                  {"rarityRank":2,"totalPercent":0.40,"charIdList":["char_41_k"]}]}}}
                """);
    }

    static JSONObject picks() {
        return JSONObject.parseObject("""
                {"4":["char_11_a","char_12_b","char_13_c"],"5":["char_21_e","char_22_f","char_23_g"]}
                """);
    }

    private static JSONObject reload(JSONObject user) {
        return JSONObject.parseObject(user.toJSONString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SPECIAL", "BACKFLOW"})
    void lockedSelectionSurvivesReloadAndPreservesOtherData(String type) {
        JSONObject table = table(type);
        JSONObject user = JSONObject.parseObject("{\"gacha\":{\"other\":{\"cnt\":9}},\"backflow\":{\"open\":1}}");
        GachaPoolRules rules = new GachaPoolRules(POOL, table, data());
        assertThrows(IllegalArgumentException.class, () -> rules.selection(user));
        JSONObject requested = picks();
        assertTrue(rules.choose(user, requested));
        requested.getJSONArray("4").clear(); // 存档不可引用请求数组
        JSONObject restored = reload(user);
        assertEquals(picks(), restored.getJSONObject("gacha").getJSONObject(type.equals("SPECIAL") ? "special" : "backflow")
                .getJSONObject(POOL).getJSONObject("upChar"));
        assertEquals(9, restored.getJSONObject("gacha").getJSONObject("other").getIntValue("cnt"));
        assertEquals(1, restored.getJSONObject("backflow").getIntValue("open"));
        JSONObject selection = rules.selection(restored);
        assertEquals(0.60, rules.upInfo(selection, 4).getDoubleValue("percent"));
        assertEquals(1.0, rules.upInfo(selection, 5).getDoubleValue("percent"));
        assertTrue(rules.upInfo(selection, 3).getJSONArray("ids").isEmpty());
        JSONObject reordered = picks();
        java.util.Collections.reverse(reordered.getJSONArray("4"));
        assertFalse(rules.choose(restored, reordered));
        reordered.getJSONArray("5").set(1, "char_24_h");
        assertThrows(IllegalArgumentException.class, () -> rules.choose(restored, reordered));
        assertEquals(user, restored);
    }

    @Test
    void usesPerCharacterRatesOnlyForClassic() {
        JSONObject user = new JSONObject();
        GachaPoolRules rules = new GachaPoolRules(POOL, table("FESCLASSIC"), data());
        JSONObject choices = picks();
        assertThrows(IllegalArgumentException.class, () -> rules.choose(user, choices));
        choices.getJSONArray("5").remove(2);
        assertTrue(rules.choose(user, choices));
        JSONObject selection = rules.selection(reload(user));
        assertEquals(0.1666625 * 3, rules.upInfo(selection, 4).getDoubleValue("percent"), 1e-12);
        assertEquals(0.5, rules.upInfo(selection, 5).getDoubleValue("percent"));
        assertEquals(choices, user.getJSONObject("gacha").getJSONObject("fesClassic").getJSONObject(POOL)
                .getJSONObject("upChar"));
    }

    @Test
    void rejectsUnknownRepeatsWrongRarityAndNonCandidatesBeforeWriting() {
        JSONObject user = new JSONObject();
        GachaPoolRules rules = new GachaPoolRules(POOL, table("SPECIAL"), data());
        for (String wrong : List.of("char_12_b", "char_21_e", "char_15_i", "unknown")) {
            JSONObject bad = picks();
            bad.getJSONArray("4").set(0, wrong);
            assertThrows(IllegalArgumentException.class, () -> rules.choose(user, bad));
        }
        assertThrows(IllegalArgumentException.class, () -> rules.choose(user, null));
        JSONObject incomplete = picks();
        incomplete.remove("4");
        assertThrows(IllegalArgumentException.class, () -> rules.choose(user, incomplete));
        assertThrows(IllegalArgumentException.class, () ->
                new GachaPoolRules(POOL, table("NORMAL"), data()).choose(user, picks()));
        assertThrows(IllegalArgumentException.class, () ->
                new GachaPoolRules("UNKNOWN", table("SPECIAL"), data()).choose(user, picks()));
        JSONObject missing = data();
        groups(missing).getJSONObject(0).getJSONArray("charIdList").remove(0);
        assertThrows(IllegalArgumentException.class, () ->
                new GachaPoolRules(POOL, table("SPECIAL"), missing).choose(user, picks()));
        assertTrue(user.isEmpty());
    }

    @Test
    void tableRateOverridesAndWeightBoundariesAreExact() {
        JSONObject table = table("SPECIAL");
        JSONObject user = new JSONObject();
        table.getJSONObject("specialGachaPercentDict").put("4", 1.01);
        GachaPoolRules rules = new GachaPoolRules(POOL, table, data());
        assertThrows(IllegalArgumentException.class, () -> rules.choose(user, picks()));
        assertTrue(user.isEmpty());
        table.getJSONObject("specialGachaPercentDict").put("4", 0.625);
        rules.choose(user, picks());
        double percent = rules.upInfo(rules.selection(user), 4).getDoubleValue("percent");
        assertEquals(0.625, percent);
        assertEquals("up", gacha.pickCharWithinRarity(List.of("up"), List.of("rest"), percent,
                new Random() { public double nextDouble() { return 0.6249999; } }));
        assertEquals("rest", gacha.pickCharWithinRarity(List.of("up"), List.of("rest"), percent,
                new Random() { public double nextDouble() { return 0.625; } }));
    }

    private static JSONArray groups(JSONObject data) {
        return data.getJSONObject("detailInfo").getJSONObject("availCharInfo").getJSONArray("perAvailList");
    }

    @Test
    void exactCumulativeOddsAndSoftPitySurviveFiveStarFloor() {
        JSONArray groups = groups(data());
        int[] weights = {200, 800, 5000, 4000};
        assertEquals(0, gacha.pickRankIndex(groups, weights, false, at(199, 10000)));
        assertEquals(1, gacha.pickRankIndex(groups, weights, false, at(200, 10000)));
        assertEquals(2, gacha.pickRankIndex(groups, weights, false, at(1000, 10000)));
        assertEquals(3, gacha.pickRankIndex(groups, weights, false, at(9999, 10000)));
        assertEquals(1, gacha.pickRankIndex(groups, weights, true, at(999, 1000)));
        int[] guaranteed = gacha.compressTo10000(10000, 800, 5000, 4000);
        assertEquals(0, gacha.pickRankIndex(groups, guaranteed, true, at(9999, 10000)));
    }

    private static Random at(int value, int total) {
        return new Random() {
            @Override public int nextInt(int bound) {
                assertEquals(total, bound);
                return value;
            }
        };
    }

    @Test
    void firstGuaranteeIsIndependentOfBatchingAndReloads() {
        for (int[] batches : List.of(new int[]{10}, new int[]{9,1}, new int[]{1,10}, new int[]{1,1,1,1,1,1,1,1,1,1})) {
            for (int early : new int[]{3, 4, 5}) {
                JSONObject user = new JSONObject();
                int seen = 0;
                for (int batch : batches) {
                    user = reload(user);
                    GachaPoolRules rules = new GachaPoolRules(POOL, table("NORMAL"), data());
                    JSONObject state = rules.history(user);
                    for (int i = 0; i < batch; ++i) {
                        ++seen;
                        boolean force = GachaPoolRules.forceFivePlus(state);
                        assertEquals(seen == 10 && early < 4, force);
                        GachaPoolRules.record(state, seen == 1 ? early : force ? 4 : 3);
                        assertEquals(seen, state.getIntValue("cnt"));
                    }
                }
                JSONObject after = new GachaPoolRules(POOL, table("NORMAL"), data()).history(reload(user));
                assertFalse(after.getBooleanValue("avail"));
                assertFalse(GachaPoolRules.forceFivePlus(after));
            }
        }
    }

    @Test
    void guaranteeUsesConfiguredLimitPreservesOldFlagsAndDoesNotAffectOtherPools() {
        JSONObject table = table("NORMAL");
        JSONObject row = GachaPoolRules.findPool(POOL, table);
        row.put("guarantee5Count", 3);
        JSONObject user = JSONObject.parseObject("""
                {"gacha":{"normal":{"SPECIAL_TEST":{"cnt":2,"untouched":42}}}}
                """);
        GachaPoolRules rules = new GachaPoolRules(POOL, table, data());
        JSONObject history = rules.history(user);
        assertTrue(GachaPoolRules.forceFivePlus(history));
        assertEquals(42, history.getIntValue("untouched"));
        history.put("avail", false);
        assertFalse(GachaPoolRules.forceFivePlus(rules.history(reload(user))));
        JSONObject other = new GachaPoolRules("LIMITED_TEST", table, data()).history(user);
        assertEquals(0, other.getIntValue("cnt"));
        assertFalse(other.getBooleanValue("avail"));
        assertEquals(2, history.getIntValue("cnt"));
        row.put("guarantee5Avail", 0);
        assertFalse(rules.history(new JSONObject()).getBooleanValue("avail"));
        assertFalse(new GachaPoolRules("BOOT_TEST", table, data()).history(user).getBooleanValue("avail"));
    }
}
