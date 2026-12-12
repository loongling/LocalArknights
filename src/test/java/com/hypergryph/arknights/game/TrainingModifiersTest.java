package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Isolated
class TrainingModifiersTest {
    private final JSONObject previousCharacters = ArknightsApplication.characterJson;
    private final JSONObject previousPatches = ArknightsApplication.charPatchTable;
    private final JSONObject user = JSONObject.parseObject("""
            {"troop":{"chars":{"1":{"charId":"tutor","evolvePhase":1,"level":1},
                         "2":{"charId":"student"},"3":{"charId":"ally"},"4":{"charId":"peer"}}},
             "building":{"roomSlots":{"class":{"state":2,"roomId":"TRAINING","charInstIds":[1,2]},
                        "center":{"state":2,"roomId":"CONTROL","charInstIds":[3,4]}},
                         "chars":{"1":{"ap":10000},"3":{"ap":10000}}}}
            """);
    private final JSONObject operators = JSONObject.parseObject("""
            {"tutor":{"buffChar":[{"buffData":[
                   {"buffId":"train_spd[old]","cond":{"phase":"PHASE_0","level":50}},
                   {"buffId":"train_spd[new]","cond":{"phase":"PHASE_2","level":1}}]}]},
             "ally":{"buffChar":[{"buffData":[{"buffId":"control_train_spd[A]"}]}]},
             "peer":{"buffChar":[{"buffData":[{"buffId":"control_train_spd[B]"}]}]}}
            """);
    private final JSONObject buffs = JSONObject.parseObject("""
            {"train_spd[old]":{"buffId":"train_spd[old]","roomType":"TRAINING","efficiency":25,"targets":["CASTER"]},
             "train_spd[new]":{"buffId":"train_spd[new]","roomType":"TRAINING","efficiency":40,"targets":["CASTER","TANK"]}}
            """);
    private final TrainingModifiers modifiers = new TrainingModifiers(
            JSONObject.parseObject("{\"basicSpeedBuff\":0.06}"), operators, buffs,
            JSONObject.parseObject("{\"cc.g.Test\":{\"description\":\"包含以下干员\\n教练、学生、甲、乙\"}}"),
            JSONObject.parseObject("{\"sub\":{\"subProfessionName\":\"甲型\"}}"));
    private final JSONObject tutor = user.getJSONObject("troop").getJSONObject("chars").getJSONObject("1");

    @BeforeEach void setup() {
        ArknightsApplication.characterJson = JSONObject.parseObject("""
                {"tutor":{"name":"教练"},"student":{"name":"学生","profession":"CASTER","subProfessionId":"sub"},
                 "ally":{"name":"甲"},"peer":{"name":"乙"},"other":{"name":"丙","profession":"MEDIC"}}
                """);
        ArknightsApplication.charPatchTable = new JSONObject();
    }

    @AfterEach void restore() {
        ArknightsApplication.characterJson = previousCharacters;
        ArknightsApplication.charPatchTable = previousPatches;
    }

    private int speed(int mastery) {
        return modifiers.rate(user, 1, "student", mastery).bonusPercent();
    }

    @Test void activeTierReplacesLowerTierRatherThanStackingAndRespectsPhaseAndMood() {
        assertEquals(31, speed(1)); // promoted at level one still owns phase-zero skills
        tutor.put("evolvePhase", 0);
        assertEquals(6, speed(1));
        tutor.put("level", 50);
        assertEquals(31, speed(1));
        tutor.put("evolvePhase", 2);
        assertEquals(46, speed(1));
        assertEquals(6, modifiers.rate(user, 1, "other", 1).bonusPercent());
        user.getJSONObject("building").getJSONObject("chars").getJSONObject("1").put("ap", 0);
        assertEquals(0, speed(1));
        assertEquals(0, modifiers.rate(user, -1, "student", 1).bonusPercent());
    }

    @Test void masteryAndMoodClausesUseTheRequestedLevelAndProfessionOnly() {
        JSONObject buff = buffs.getJSONObject("train_spd[old]");
        buff.put("description", "训练速度+25%，如果本次训练专精技能至<@cc.vup>2</>级，则训练速度额外<@cc.vup>+45%</>，心情每小时消耗+1");
        assertEquals(31, speed(0));
        assertEquals(31, speed(1));
        assertEquals(76, speed(2));
        assertEquals(31, speed(3));
        assertEquals(0, modifiers.rate(user, 1, "student", 1).extraMoodCost());
        assertEquals(1, modifiers.rate(user, 1, "student", 2).extraMoodCost());
        assertEquals(0, modifiers.rate(user, 1, "other", 2).extraMoodCost());
        buff.put("description", "如果本次训练专精技能至3级，专精技能训练速度+70%");
        buff.put("efficiency", 0);
        assertEquals(6, speed(1));
        assertEquals(76, speed(3));
    }

    @Test void professionBranchAppliesAdditionalOrStandalonePercentOnce() {
        JSONObject buff = buffs.getJSONObject("train_spd[old]");
        buff.put("description", "训练速度+25%，如果训练位干员分支为<@cc.kw>甲型</>，则训练速度额外+45%");
        assertEquals(76, speed(2));
        buff.put("targets", new JSONArray());
        buff.put("buffId", "train_spd_branches[x]");
        buff.put("description", "如果训练位干员分支为乙型或甲型，则专精技能训练速度额外+45%");
        buff.put("efficiency", 45);
        assertEquals(51, speed(2));
        assertEquals(6, modifiers.rate(user, 1, "other", 2).bonusPercent());
    }

    @Test void onlyBuiltStaffedRoomsCountWithoutDuplicatesOrPrivateRooms() {
        JSONObject buff = buffs.getJSONObject("train_spd[old]");
        buff.put("description", "基建内每名<$cc.g.Test><@cc.kw>小队</></>干员专精技能训练速度<@cc.vup>+10%</>（最多生效<@cc.kw>3</>名）");
        assertEquals(36, speed(2));
        JSONObject center = user.getJSONObject("building").getJSONObject("roomSlots").getJSONObject("center");
        center.put("charInstIds", JSONArray.parseArray("[1,2]"));
        assertEquals(26, speed(2));
        center.put("charInstIds", JSONArray.parseArray("[3,4]"));
        center.put("roomId", "PRIVATE");
        assertEquals(26, speed(2));
        center.put("roomId", "DORMITORY");
        center.put("state", 1);
        assertEquals(26, speed(2));
        buff.put("description", "每名<$cc.g.Unknown>成员训练速度+10%（最多生效3名）");
        assertEquals(6, speed(2));
    }

    @Test void controlBuffUsesMaximumOnlyDuringTrainingAndDoesNotInventOneShotBuffs() {
        buffs.put("control_train_spd[A]", JSONObject.parseObject("""
                {"buffId":"control_train_spd[A]","roomType":"CONTROL","description":"专精技能训练速度+7%"}
                """));
        buffs.put("control_train_spd[B]", JSONObject.parseObject("""
                {"buffId":"control_train_spd[B]","roomType":"CONTROL","description":"专精技能训练速度+4%"}
                """));
        assertEquals(31, speed(0));
        assertEquals(38, speed(1));
        user.getJSONObject("building").getJSONObject("chars").getJSONObject("3").put("ap", 0);
        assertEquals(35, speed(1));
        JSONObject buff = buffs.getJSONObject("train_spd[old]");
        buff.put("buffId", "train_spd_reduceTime[x]");
        buff.put("description", "下次协助所需时间-50%");
        assertEquals(10, speed(1));
    }
}
