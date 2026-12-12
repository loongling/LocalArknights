package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.MissionHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** In-memory controller + database test. No live account, application server or game data. */
@Isolated
class ActivityLifecycleTest {
    private final Deque<Runnable> restore = new ArrayDeque<>();
    private JdbcTemplate db;
    private MockMvc mvc;
    private JSONObject definitions;

    private void swap(Class<?> owner, String field, Object fixture) {
        Object old = ReflectionTestUtils.getField(owner, field);
        restore.push(() -> ReflectionTestUtils.setField(owner, field, old));
        ReflectionTestUtils.setField(owner, field, fixture);
    }

    @BeforeEach
    void setup() {
        db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(16), ban BIGINT, `user` TEXT)");
        swap(ArknightsApplication.class, "jdbcTemplate", db);
        swap(ArknightsApplication.class, "enableServer", true);
        swap(ArknightsApplication.class, "serverConfig", JSONObject.parseObject("""
                {"timer":{"set_server_time":"150"}}"""));
        definitions = JSONObject.parseObject("""
                {"basicInfo":{"again":{"type":"TEST","isReplicate":true,"startTime":100,"endTime":200,
                 "rewardEndTime":220,"templateShopId":"shop"}},
                 "activityItems":{"again":["original_coin_rep"]},
                 "missionGroup":[{"id":"again","type":"ACTIVITY","startTs":100,"endTs":220,
                  "missionIds":["clear","perfect"]}],
                 "missionData":[
                   {"id":"clear","type":"ACTIVITY","missionGroup":"again","template":"CompleteStageAct",
                    "param":["1","old","1","2"],"rewards":[{"type":"ACTIVITY_ITEM","id":"original_coin_rep","count":10}]},
                   {"id":"perfect","type":"ACTIVITY","missionGroup":"again","template":"CompleteStageAct",
                    "param":["1","old","1","3"],"rewards":[{"type":"MATERIAL","id":"dust","count":1}]}]}
                """);
        swap(activity.class, "ACTIVITY_TABLE", definitions);
        swap(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        swap(templateShop.class, "SHOP_TABLE", JSONObject.parseObject("""
                {"shop":{"shopId":"shop","startTime":100,"endTime":220,
                 "price":{"id":"original_coin_rep","type":"ACTIVITY_ITEM"},
                 "shopGroup":{"group":{"startTime":100,"shopGood":{"first":
                    {"goodType":"NORMAL","availCount":1,"price":4,
                     "item":{"id":"stone","count":3,"type":"MATERIAL"}}}}}}}
                """));
        swap(templateShop.class, "SHOP_TABLE_TS", ArknightsApplication.lastReloadTs);
        swap(MissionHelper.class, "TABLE", JSONObject.parseObject("{\"missions\":{},\"missionGroups\":{}}"));
        swap(MissionHelper.class, "OPEN_SERVER_V3_MISSIONS", new JSONObject());
        for (String cache : new String[]{"activityIndex", "SUB_GROUPS", "PRE_DEPENDENTS", "GROUP_DEPENDENTS"}) {
            swap(MissionHelper.class, cache, null);
        }
        mvc = MockMvcBuilders.standaloneSetup(new activity(), new templateShop(), new mission()).build();
        JSONObject save = JSONObject.parseObject("""
                {"inventory":{},"status":{},"tshop":{"shop":{"coin":0}},"dungeon":{"stages":{"old":{"state":3,"completeTimes":40}}}}
                """);
        MissionHelper.refreshActiveMissions(save);
        assertTrue(MissionHelper.onStageCleared(save, "old", 41, 3, true, false).isEmpty());
        assertEquals("[\"clear\"]", MissionHelper.onStageCleared(save, "old", 41, 2, false, false).toJSONString());
        db.update("INSERT INTO account VALUES (?,?,?,?)", 7, "fixture", 0, save.toJSONString());
    }

    @AfterEach
    void cleanup() {
        restore.forEach(Runnable::run);
        if (db != null) {
            db.execute("SHUTDOWN");
        }
    }

    private String read() {
        return db.queryForObject("SELECT `user` FROM account WHERE uid = 7", String.class);
    }

    private JSONObject call(String path, String body) throws Exception {
        String json = mvc.perform(post(path).header("secret", "fixture").header("X-Forwarded-For", "192.0.2.1")
                .contentType("application/json").content(body)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JSONObject.parseObject(json);
    }

    @Test
    void clearClaimShopAndReloadUseOneWallet() throws Exception {
        String single = "/activity/confirmActivityMission";
        String bulk = "/activity/confirmActivityMissionList";
        String buy = "/templateShop/buyGood";
        String buyBody = "{\"shopId\":\"shop\",\"goodId\":\"first\",\"count\":1}";
        assertEquals(1, call(single, "{\"missionId\":\"perfect\"}").getIntValue("result"));
        JSONObject earned = call(bulk, "{\"actId\":\"again\"}");
        assertEquals(10, earned.getJSONArray("items").getJSONObject(0).getIntValue("count"));
        String afterClaim = read();
        assertEquals(10, JSONObject.parseObject(afterClaim).getJSONObject("tshop").getJSONObject("shop").getIntValue("coin"));
        assertEquals(10, earned.getJSONObject("playerDataDelta").getJSONObject("modified")
                .getJSONObject("tshop").getJSONObject("shop").getIntValue("coin"));
        assertEquals(1, call(single, "{\"missionId\":\"clear\"}").getIntValue("result"));
        assertEquals(1, call(bulk, "{\"actId\":\"again\"}").getIntValue("result"));
        assertEquals(afterClaim, read());
        JSONObject receipt = call(buy, buyBody);
        assertEquals(3, receipt.getJSONObject("playerDataDelta").getJSONObject("modified")
                .getJSONObject("inventory").getIntValue("stone"));
        String afterShop = read();
        assertEquals(1, call(buy, buyBody).getIntValue("result"));
        assertEquals(afterShop, read());
        JSONObject reload = JSONObject.parseObject(afterShop);
        MissionHelper.refreshActiveMissions(reload);
        assertEquals(6, reload.getJSONObject("activity").getJSONObject("TEST").getJSONObject("again").getIntValue("coin"));
        assertEquals(3, reload.getJSONObject("inventory").getIntValue("stone"));
        assertEquals(3, MissionHelper.stateOf(reload, "clear"));
        assertEquals(0, MissionHelper.nodeOf(reload, "perfect").getJSONArray("progress").getJSONObject(0).getIntValue("value"));
    }

    @Test
    void unknownWalletAndOrdinaryRouteNeverGrantActivityRewards() throws Exception {
        String before = read();
        definitions.getJSONObject("activityItems").clear();
        JSONObject failed = call("/activity/confirmActivityMission", "{\"missionId\":\"clear\"}");
        assertEquals(1, failed.getIntValue("result"));
        assertFalse(failed.containsKey("items"));
        assertEquals(before, read());
        assertEquals(1, call("/mission/confirmMission", "{\"missionId\":\"clear\"}").getIntValue("result"));
        assertEquals(before, read());
        assertEquals(2, MissionHelper.stateOf(JSONObject.parseObject(read()), "clear"));
    }
}
