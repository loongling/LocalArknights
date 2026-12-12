package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.MissionHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayDeque;
import java.util.Deque;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Synthetic saves and catalogs. No real player data, network service or clock. */
@Isolated
class GrowthControllerTest {
    private static final String SAVE = """
            {"status":{"gold":120},"inventory":{"mat":20},"equipment":{"missions":{}},
             "troop":{"chars":{
              "1":{"charId":"tutor","evolvePhase":2,"level":30},
              "2":{"charId":"student","evolvePhase":2,"level":50,"favorPoint":0,"mainSkillLvl":7,
                "skills":[{"skillId":"s","unlock":1,"specializeLevel":0}],
                "equip":{"init":{"locked":0,"level":1},"mod":{"locked":1,"level":1}}},
              "3":{"charId":"other","level":1,"evolvePhase":0}}},
             "building":{"roomSlots":{"class":{"roomId":"TRAINING","state":2,"level":1,"charInstIds":[]},
                                    "center":{"roomId":"CONTROL","state":2,"level":1,"charInstIds":[]}},
                         "rooms":{},"chars":{}},
             "mission":{"missions":{"DAILY":{"mastery":{"state":2,"progress":[{"target":2,"value":0}]}}}}}
            """;
    private static final String MOD = """
            {"init":{"charId":"student","uniEquipId":"init","type":"INITIAL"},
             "mod":{"charId":"student","uniEquipId":"mod","type":"ADVANCED",
                    "unlockEvolvePhase":"PHASE_2","unlockLevel":50,
                    "hasUnlockMission":true,"missionList":["a","b"],
                    "unlockFavors":{"1":0,"2":2732,"3":10070},
                    "itemCost":{"1":[{"id":"mat","type":"MATERIAL","count":2},{"id":"4001","type":"GOLD","count":40}],
                                "2":[{"id":"mat","type":"MATERIAL","count":3}],
                                "3":[{"id":"4001","type":"GOLD","count":50}]}}}
            """;
    private static final String DEFINITIONS = """
            {"student":{"name":"operator","profession":"SUPPORT","allSkillLvlup":[{},{},{},{},{},{}],
              "skills":[{"skillId":"s","levelUpCostCond":[
                  {"unlockCond":{"phase":"PHASE_2","level":1},"lvlUpTime":100,
                   "levelUpCost":[{"id":"mat","type":"MATERIAL","count":5}]},
                  {"unlockCond":{"phase":"PHASE_2","level":1},"lvlUpTime":200,
                   "levelUpCost":[{"id":"mat","type":"MATERIAL","count":10}]}]}]}}
            """;
    private static final String EQUIP = "{\"charInstId\":2,\"equipId\":\"mod\"}";
    private static final String START = "/building/upgradeSpecialization";
    private static final String FINISH = "/building/completeUpgradeSpecialization";
    private static final String UNLOCK = "/charBuild/unlockEquipment";
    private static final String SELECT = "/charBuild/setEquipment";
    private static final String UPGRADE = "/charBuild/upgradeEquipment";
    private final Deque<Runnable> restore = new ArrayDeque<>();
    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private final JdbcTemplate db = new JdbcTemplate(source);
    private MockMvc mvc;
    private TrainingModifiers modifiers;

    private void replace(Class<?> type, String key, Object next) {
        Object prior = ReflectionTestUtils.getField(type, key);
        restore.push(() -> ReflectionTestUtils.setField(type, key, prior));
        ReflectionTestUtils.setField(type, key, next);
    }

    @BeforeEach void prepare() {
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(20), ban INT, `user` VARCHAR(50000))");
        db.update("INSERT INTO account VALUES(1,'fixture',0,?)", SAVE);
        replace(ArknightsApplication.class, "jdbcTemplate", db);
        replace(ArknightsApplication.class, "enableServer", true);
        replace(ArknightsApplication.class, "serverConfig", JSONObject.parseObject("{\"timer\":{\"set_server_time\":\"100\"}}"));
        replace(ArknightsApplication.class, "uniequipTable", JSONObject.parseObject(MOD));
        replace(ArknightsApplication.class, "characterJson", JSONObject.parseObject(DEFINITIONS));
        replace(ArknightsApplication.class, "charPatchTable", new JSONObject());
        replace(MissionHelper.class, "TABLE", JSONObject.parseObject("""
                {"missions":{"mastery":{"type":"DAILY","template":"UpgradeSpecialization","param":["0"]}}}
                """));
        replace(MissionHelper.class, "SUB_GROUPS", java.util.Collections.emptyMap());
        replace(building.class, "LAYOUT_SLOTS", new JSONObject());
        replace(building.class, "ROOMS_TABLE", JSONObject.parseObject("""
                {"TRAINING":{"phases":[{"maxStationedNum":2}]},"CONTROL":{"phases":[{"maxStationedNum":2}]}}
                """));
        modifiers = new TrainingModifiers(
                JSONObject.parseObject("{\"basicSpeedBuff\":0.05,\"phases\":[{\"specSkillLvlLimit\":1}]}"),
                JSONObject.parseObject("""
                    {"tutor":{"buffChar":[{"buffData":[{"buffId":"train_spd[test]","cond":{"phase":"PHASE_2","level":1}}]}]}}
                    """),
                JSONObject.parseObject("""
                    {"train_spd[test]":{"buffId":"train_spd[test]","targets":["SUPPORT"],"efficiency":25,"roomType":"TRAINING"}}
                    """), null, null);
        replace(building.class, "TRAINING", modifiers);
        mvc = MockMvcBuilders.standaloneSetup(new charBuild(), new building()).build();
    }

    @AfterEach void cleanup() {
        while (!restore.isEmpty()) restore.pop().run();
        source.destroy();
    }

    private JSONObject read() {
        return JSONObject.parseObject(db.queryForObject("SELECT `user` FROM account WHERE uid=1", String.class));
    }

    private void save(JSONObject state) {
        db.update("UPDATE account SET `user`=? WHERE uid=1", state.toJSONString());
    }

    private JSONObject call(String path, String body) throws Exception {
        byte[] json = mvc.perform(post(path).header("secret", "fixture")
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return JSONObject.parseObject(json, JSONObject.class);
    }

    private static JSONObject student(JSONObject save) {
        return save.getJSONObject("troop").getJSONObject("chars").getJSONObject("2");
    }

    private static JSONObject room(JSONObject user) {
        return TrainingSession.rooms(user.getJSONObject("building")).getJSONObject("class");
    }

    private void time(int seconds) {
        ArknightsApplication.serverConfig.getJSONObject("timer").put("set_server_time", String.valueOf(seconds));
    }

    private void rejected(String route, String body) throws Exception {
        JSONObject before = read();
        assertEquals(1, call(route, body).getIntValue("result"), route + body);
        assertEquals(before, read(), "Rejected calls must leave the save untouched");
    }

    private void assign(String ids) throws Exception {
        assertTrue(call("/building/assignChar", "{\"roomSlotId\":\"class\",\"charInstIdList\":" + ids + "}")
                .containsKey("playerDataDelta"));
    }

    private static String level(String n) {
        return "{\"charInstId\":2,\"equipId\":\"mod\",\"targetLevel\":" + n + "}";
    }

    @Test void moduleThresholdsSelectionAndRetriedCharges() throws Exception {
        rejected(SELECT, EQUIP);
        rejected(UPGRADE, level("2"));
        JSONObject state = read();
        student(state).put("evolvePhase", 1);
        save(state);
        rejected(UNLOCK, EQUIP);
        student(state).put("evolvePhase", 2);
        student(state).put("level", 49);
        save(state);
        rejected(UNLOCK, EQUIP);
        student(state).put("level", 50);
        save(state);
        JSONObject unlocked = call(UNLOCK, EQUIP).getJSONObject("playerDataDelta").getJSONObject("modified");
        assertEquals(80, unlocked.getJSONObject("status").getIntValue("gold"));
        assertEquals(18, unlocked.getJSONObject("inventory").getIntValue("mat"));
        assertTrue(read().getJSONObject("equipment").getJSONObject("missions").isEmpty());
        rejected(UNLOCK, EQUIP);
        assertEquals(0, call(SELECT, EQUIP).getIntValue("result"));
        assertEquals("mod", student(read()).getString("currentEquip"));
        rejected(UPGRADE, level("2"));
        state = read();
        student(state).put("favorPoint", 2732);
        save(state);
        for (String value : new String[]{"4294967298", "2.2", "3", "1"}) rejected(UPGRADE, level(value));
        assertEquals(0, call(UPGRADE, level("2")).getIntValue("result"));
        rejected(UPGRADE, level("2"));
        rejected(UPGRADE, level("3"));
        state = read();
        student(state).put("favorPoint", 10070);
        save(state);
        assertEquals(0, call(UPGRADE, level("3")).getIntValue("result"));
        rejected(UPGRADE, level("4"));
        assertEquals(15, read().getJSONObject("inventory").getIntValue("mat"));
        assertEquals(30, read().getJSONObject("status").getIntValue("gold"));
        assertEquals(3, student(read()).getJSONObject("equip").getJSONObject("mod").getIntValue("level"));
    }

    @Test void recordedMissionsAreAuthoritativeAndMissingOrPartialEntriesDoNotGrant() throws Exception {
        JSONObject state = read();
        JSONObject missions = state.getJSONObject("equipment").getJSONObject("missions");
        missions.put("a", JSONObject.parseObject("{\"state\":3}"));
        save(state);
        rejected(UNLOCK, EQUIP);
        missions.put("b", JSONObject.parseObject("{\"state\":2,\"progress\":[{\"target\":3,\"value\":2}]}"));
        save(state);
        rejected(UNLOCK, EQUIP);
        missions.getJSONObject("b").getJSONArray("progress").getJSONObject(0).put("value", 3);
        save(state);
        assertEquals(0, call(UNLOCK, EQUIP).getIntValue("result"));
    }

    @Test void exactOwnerAndExplicitTemplateWithoutFallback() throws Exception {
        rejected(UNLOCK, EQUIP.replace(":2", ":99"));
        JSONObject def = ArknightsApplication.uniequipTable.getJSONObject("mod");
        def.put("charId", "other");
        rejected(UNLOCK, EQUIP);
        def.put("charId", "student");
        def.put("tmplId", "patch");
        JSONObject state = read();
        JSONObject student = student(state);
        student.put("currentTmpl", "student");
        student.put("tmpl", JSONObject.parseObject("""
                {"student":{"equip":{}},"patch":{"equip":{"mod":{"locked":1,"level":1}}}}
                """));
        save(state);
        rejected(UNLOCK, EQUIP);
        String body = "{\"charInstId\":2,\"templateId\":\"patch\",\"equipId\":\"mod\"}";
        rejected(UNLOCK, body.replace("patch", "bad"));
        assertEquals(0, call(UNLOCK, body).getIntValue("result"));
        assertEquals(0, call(SELECT, body).getIntValue("result"));
        assertEquals("mod", student(read()).getJSONObject("tmpl").getJSONObject("patch").getString("currentEquip"));
        assertEquals(1, student(read()).getJSONObject("equip").getJSONObject("mod").getIntValue("locked"));
    }

    @Test void aggregateBeforeDebitAndRejectMalformedRecipes() throws Exception {
        JSONObject costs = ArknightsApplication.uniequipTable.getJSONObject("mod").getJSONObject("itemCost");
        for (String parts : new String[]{"[]","[{\"id\":\"mat\",\"type\":\"MATERIAL\",\"count\":-2}]",
                "[{\"id\":\"mat\",\"type\":\"MATERIAL\",\"count\":15},{\"id\":\"mat\",\"type\":\"MATERIAL\",\"count\":8}]",
                "[{\"id\":\"mat\",\"type\":\"MATERIAL\",\"count\":2},{\"id\":\"4001\",\"type\":\"GOLD\",\"count\":121}]"}) {
            costs.put("1", JSONArray.parseArray(parts));
            rejected(UNLOCK, EQUIP);
        }
    }

    @Test void noTrainerSlotSurvivesAssignmentAndProgressIsKeptAcrossStaffChanges() throws Exception {
        assign("[-1,2]");
        assertEquals(1, read().getJSONObject("building").getJSONObject("chars").getJSONObject("2").getIntValue("index"));
        assertEquals(1.0, room(read()).getJSONObject("trainee").getDoubleValue("speed"));
        assertTrue(call(START, "{\"skillIndex\":0}").containsKey("playerDataDelta"));
        rejected(START, "{\"skillIndex\":0}");
        assertEquals(15, read().getJSONObject("inventory").getIntValue("mat"));
        time(110);
        assign("[1,2]");
        assertEquals(90, room(read()).getJSONObject("trainee").getIntValue("processPoint"));
        assertEquals(1.30, room(read()).getJSONObject("trainee").getDoubleValue("speed"));
        rejected("/building/assignChar","{\"roomSlotId\":\"center\",\"charInstIdList\":[2]}");
        rejected("/building/assignChar","{\"roomSlotId\":\"class\",\"charInstIdList\":[1,3]}");
        time(120);
        assertTrue(call("/building/assignChar", "{\"roomSlotId\":\"center\",\"charInstIdList\":[1]}")
                .containsKey("playerDataDelta"));
        assertEquals(77, room(read()).getJSONObject("trainee").getIntValue("processPoint"));
        assertEquals(1.0, room(read()).getJSONObject("trainee").getDoubleValue("speed"));
        time(196);
        call(FINISH, "{}");
        assertEquals(1, room(read()).getJSONObject("trainee").getIntValue("processPoint"));
        time(197);
        JSONObject delta = call(FINISH, "{}").getJSONObject("playerDataDelta").getJSONObject("modified");
        assertEquals(1, student(delta).getJSONArray("skills").getJSONObject(0).getIntValue("specializeLevel"));
        assertEquals(1, delta.getJSONObject("mission").getJSONObject("missions").getJSONObject("DAILY")
                .getJSONObject("mastery").getJSONArray("progress").getJSONObject(0).getIntValue("value"));
        JSONObject after = read();
        call(FINISH, "{}");
        assertEquals(after, read());
        rejected(START, "{\"skillIndex\":0}");
    }

    @Test void invalidSpecializationRequestsNeverDebit() throws Exception {
        rejected("/building/assignChar", "{\"roomSlotId\":\"class\",\"charInstIdList\":[2,2]}");
        assign("[1,2]");
        for (String body : new String[]{"{}", "{\"skillIndex\":1}", "{\"skillIndex\":4294967296}"}) rejected(START, body);
        JSONObject save = read();
        student(save).put("mainSkillLvl", 6);
        save(save);
        rejected(START, "{\"skillIndex\":0}");
        student(save).put("mainSkillLvl", 7);
        student(save).put("evolvePhase", 1);
        save(save);
        rejected(START, "{\"skillIndex\":0}");
        student(save).put("evolvePhase", 2);
        student(save).getJSONArray("skills").getJSONObject(0).put("unlock", 0);
        save(save);
        rejected(START, "{\"skillIndex\":0}");
        student(save).getJSONArray("skills").getJSONObject(0).put("unlock", 1);
        save.getJSONObject("inventory").put("mat", 4);
        save(save);
        rejected(START, "{\"skillIndex\":0}");
    }

    @Test void fractionalProgressAndTemplateRemainBoundAcrossSaveReload() throws Exception {
        assign("[1,2]");
        JSONObject state = read();
        JSONObject op = student(state);
        JSONObject forms = JSONObject.parseObject("{\"student\":{},\"patch\":{}}");
        forms.getJSONObject("student").put("skills", op.remove("skills"));
        forms.getJSONObject("patch").put("skills", JSONArray.parseArray("[{\"skillId\":\"different\",\"specializeLevel\":0}]"));
        op.put("tmpl", forms);
        op.put("currentTmpl", "student");
        save(state);
        call(START, "{\"skillIndex\":0}");
        state = read();
        student(state).put("currentTmpl", "patch");
        save(state);
        for (int second = 101; second <= 110; second++) {
            time(second);
            call(FINISH, "{}");
        }
        assertEquals(87, room(read()).getJSONObject("trainee").getIntValue("processPoint"));
        time(177);
        call(FINISH, "{}");
        JSONObject saved = student(read()).getJSONObject("tmpl");
        assertEquals(1, saved.getJSONObject("student").getJSONArray("skills").getJSONObject(0).getIntValue("specializeLevel"));
        assertEquals(0, saved.getJSONObject("patch").getJSONArray("skills").getJSONObject(0).getIntValue("specializeLevel"));
    }

    @Test void moraleExpiresMidIntervalEvenWhenOnlyPollingCompletion() throws Exception {
        assign("[1,2]");
        JSONObject initial = read();
        initial.getJSONObject("building").getJSONObject("chars").getJSONObject("1").put("ap", 1000);
        save(initial);
        call(START, "{\"skillIndex\":0}");
        time(120);
        JSONObject delta = call(FINISH, "{}").getJSONObject("playerDataDelta").getJSONObject("modified");
        JSONObject staff = delta.getJSONObject("building").getJSONObject("chars");
        assertEquals(0, staff.getJSONObject("1").getIntValue("ap"));
        assertEquals(10, staff.getJSONObject("1").getIntValue("workTime"));
        assertEquals(20, staff.getJSONObject("2").getIntValue("workTime"));
        assertEquals(77, room(read()).getJSONObject("trainee").getIntValue("processPoint")); // 10*1.3 + 10
        assertEquals(1.0, room(read()).getJSONObject("trainee").getDoubleValue("speed"));
        JSONObject before = read();
        call(FINISH, "{}");
        assertEquals(before, read());
    }

    @Test void legacyTrainingMigratesWithoutRechargingOrCreditingMissingSkills() throws Exception {
        assign("[-1,2]");
        JSONObject state = read();
        JSONObject room = room(state);
        room.put("lastUpdateTime", 100);
        room.put("trainee", JSONObject.parseObject("{\"state\":1,\"charInstId\":2,\"targetSkill\":0,\"processPoint\":25}"));
        assertEquals(TrainingSession.Step.ADVANCED, TrainingSession.advance(state, room, modifiers, 110));
        assertEquals(15, room.getJSONObject("trainee").getIntValue("processPoint"));
        assertEquals(20, state.getJSONObject("inventory").getIntValue("mat"));
        student(state).getJSONArray("skills").clear();
        assertEquals(TrainingSession.Step.NONE, TrainingSession.advance(state, room, modifiers, 130));
        assertEquals(2, TrainingSession.running(room));
    }
}
