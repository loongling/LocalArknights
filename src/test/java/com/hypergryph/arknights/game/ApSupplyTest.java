package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.shop.GPGoodGrant;
import com.hypergryph.arknights.core.work.processArray;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 固定时钟、合成表和 H2；用量故意与 ID 中的数字不同。 */
@Isolated
class ApSupplyTest {
    private static final long NOW = 1800000000L;
    private static final String ID = "ap_supply_lt_10_fixture";
    private static final String ONE = """
            {"itemId":"ap_supply_lt_10_fixture","instId":3,"cnt":1}
            """;
    private final boolean previousEnabled = ArknightsApplication.enableServer;
    private final JSONObject previousCheckIn = ArknightsApplication.checkIn;
    private final JSONObject previousPass = ArknightsApplication.monthlyPass;
    private final JSONObject previousGoods = ArknightsApplication.GPGoodList;
    private final JSONObject previousItems = ArknightsApplication.itemTable;
    private final JSONObject previousSupplies = ArknightsApplication.apSupplies;
    private final JSONObject previousConfig = ArknightsApplication.serverConfig;
    private final JdbcTemplate previousDb = ArknightsApplication.jdbcTemplate;
    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private int writes;
    private boolean rejectWrite;
    private final JdbcTemplate db = new JdbcTemplate(source) {
        @Override public int update(String sql, Object... args) {
            int rows = super.update(sql, args);
            if (sql.startsWith("UPDATE")) {
                writes++;
                if (rejectWrite) return 0;
            }
            return rows;
        }
    };
    private MockMvc mvc;

    @BeforeEach
    void init() {
        ArknightsApplication.serverConfig = JSONObject.parseObject("""
                {"server":{"enableServer":false},"timer":{"set_server_time":"1800000000"}}
                """);
        ArknightsApplication.itemTable = JSONObject.parseObject("""
                {"ap_supply_lt_10_fixture":{"itemType":"AP_SUPPLY"},"permanent":{"itemType":"AP_SUPPLY"},
                 "voucher":{"itemType":"VOUCHER_PICK"},"ap_supply_lt_99":{"itemType":"AP_SUPPLY"}}
                """);
        ArknightsApplication.apSupplies = JSONObject.parseObject("""
                {"ap_supply_lt_10_fixture":{"id":"ap_supply_lt_10_fixture","ap":17,"hasTs":true},
                 "permanent":{"id":"permanent","ap":8,"hasTs":false}}
                """);
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(30), ban INT, `user` VARCHAR(5000))");
        db.update("INSERT INTO account VALUES (1,'fixture',0,?)", """
                {"status":{"ap":2,"maxAp":150,"lastApAddTime":1799999610},"inventory":{},
                 "consumable":{"ap_supply_lt_10_fixture":{"1":{"count":8,"ts":1799999999},
                    "2":{"count":1,"ts":1800000000},"3":{"count":2,"ts":1800000001}},
                  "ap_supply_lt_99":{"5":{"count":1,"ts":1800000001}},
                  "permanent":{"6":{"count":2,"ts":-1}},"voucher":{"7":{"count":2,"ts":-1}}}}
                """);
        ArknightsApplication.jdbcTemplate = db;
        mvc = MockMvcBuilders.standaloneSetup(new useItem()).build();
    }

    @AfterEach
    void restore() {
        ArknightsApplication.enableServer = previousEnabled;
        ArknightsApplication.checkIn = previousCheckIn;
        ArknightsApplication.monthlyPass = previousPass;
        ArknightsApplication.GPGoodList = previousGoods;
        ArknightsApplication.jdbcTemplate = previousDb;
        ArknightsApplication.serverConfig = previousConfig;
        ArknightsApplication.itemTable = previousItems;
        ArknightsApplication.apSupplies = previousSupplies;
        source.destroy();
    }

    private JSONObject read() {
        return JSONObject.parseObject(db.queryForObject("SELECT `user` FROM account WHERE uid=1", String.class));
    }

    private JSONObject postItem(String body) throws Exception {
        String path = body.contains("\"items\"") ? "/user/useItems" : "/user/useItem";
        byte[] response = mvc.perform(post(path).header("secret", "fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return JSONObject.parseObject(response, JSONObject.class);
    }

    private static JSONObject stack(JSONObject user) {
        return user.getJSONObject("consumable").getJSONObject(ID);
    }

    @Test
    void configuredApOverridesIdAndSettlesNaturalRecoveryWithoutDroppingRemainder() throws Exception {
        JSONObject result = postItem(ONE.replace("\"cnt\":1", "\"cnt\":2"));
        assertEquals(34, result.getJSONArray("items").getJSONObject(0).getIntValue("count"));
        JSONObject saved = read();
        assertEquals(37, saved.getJSONObject("status").getIntValue("ap"));
        assertEquals(NOW - 30, saved.getJSONObject("status").getLongValue("lastApAddTime"));
        assertEquals(0, stack(saved).getJSONObject("3").getIntValue("count"));
        assertEquals(8, stack(saved).getJSONObject("1").getIntValue("count"));
        JSONObject delta = result.getJSONObject("playerDataDelta");
        assertEquals(stack(saved), stack(delta.getJSONObject("modified")));
        assertTrue(delta.getJSONObject("deleted").isEmpty());
        assertEquals(1, writes);
    }

    @Test
    void expiredAndExactBoundaryRejectBeforeDeductionOrRecovery() throws Exception {
        JSONObject original = read();
        for (int instance : new int[]{1, 2}) {
            JSONObject result = postItem(ONE.replace(":3,", ":" + instance + ","));
            assertNotNull(result.getString("error"));
            assertFalse(result.containsKey("playerDataDelta"));
        }
        assertEquals(0, writes);
        assertEquals(original, read());
    }

    @Test
    void rejectedLaterEntryDiscardsEarlierConsumption() throws Exception {
        JSONObject original = read();
        for (String bad : new String[]{ONE.replace(":3,", ":2,"), ONE.replace("\"cnt\":1", "\"cnt\":2"),
                "null", "12", "{\"itemId\":\"voucher\",\"instId\":7,\"cnt\":1}"}) {
            assertNotNull(postItem("{\"items\":[" + ONE + "," + bad + "]}").getString("error"));
        }
        assertEquals(0, writes);
        assertEquals(original, read());
    }

    @Test
    void permanentAndRepeatedBatchesCommitOnce() throws Exception {
        String other = "{\"itemId\":\"permanent\",\"instId\":6,\"cnt\":1}";
        JSONObject result = postItem("{\"items\":[" + ONE + "," + other + "," + ONE + "]}");
        assertEquals(3, result.getJSONArray("items").size());
        JSONObject saved = read();
        assertEquals(45, saved.getJSONObject("status").getIntValue("ap"));
        assertEquals(0, stack(saved).getJSONObject("3").getIntValue("count"));
        JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
        assertEquals(stack(saved), stack(modified));
        assertEquals(1, modified.getJSONObject("consumable").getJSONObject("permanent")
                .getJSONObject("6").getIntValue("count"));
        assertEquals(1, writes);
    }

    @Test
    void absentRuleAndInvalidQuantityAreNeverSilentlyConsumed() throws Exception {
        JSONObject original = read();
        assertNotNull(postItem("{\"itemId\":\"ap_supply_lt_99\",\"instId\":5,\"cnt\":1}").getString("error"));
        for (String invalid : new String[]{"-1", "0", "1.5", "4294967297", "null", "\"bad\""}) {
            assertNotNull(postItem(ONE.replace("\"cnt\":1", "\"cnt\":" + invalid)).getString("error"));
        }
        assertEquals(0, writes);
        assertEquals(original, read());
    }

    @Test
    void noMutationOnInvalidTimestampOrOverflow() {
        JSONObject user = read();
        for (long ts : new long[]{-1, 0}) {
            stack(user).getJSONObject("3").put("ts", ts);
            String before = user.toJSONString();
            assertNotNull(useItem.applyUseItem(user, ID, "3", 1).getString("error"));
            assertEquals(before, user.toJSONString());
        }
        stack(user).getJSONObject("3").put("ts", NOW + 1);
        user.getJSONObject("status").put("ap", Integer.MAX_VALUE);
        String before = user.toJSONString();
        assertNotNull(useItem.applyUseItem(user, ID, "3", 1).getString("error"));
        assertEquals(before, user.toJSONString());
    }

    @Test
    void unsuccessfulWriteRollsBackAndRejectsReward() throws Exception {
        JSONObject original = read();
        rejectWrite = true;
        JSONObject result = postItem("{\"items\":[" + ONE + "]}");
        assertNotNull(result.getString("error"));
        assertFalse(result.containsKey("items"));
        assertEquals(1, writes);
        assertEquals(original, read());
    }

    @Test
    void apGrantsPreserveOldSlotsAndUseOnlyTheMatchingExpiry() {
        JSONObject user = read();
        JSONObject original = stack(read());
        JSONObject grant = JSONObject.parseObject("""
                {"type":"AP_SUPPLY","id":"ap_supply_lt_10_fixture","count":2}
                """);
        JSONObject preview = processArray.handleModifiedBuild(grant, new JSONObject(), user, 0);
        assertEquals(original, stack(user));
        processArray.handleUserDataChange(grant, user, 1, 0);
        assertEquals(stack(preview), JSONObject.parseObject(stack(user).toJSONString()));
        processArray.handleUserDataChange(grant, user, 1, 0);
        JSONObject actual = stack(user);
        assertEquals(4, actual.size());
        original.forEach((key, old) -> assertEquals(old, actual.get(key)));
        assertEquals(4, actual.getJSONObject("8").getIntValue("count"));
        assertEquals(NOW + 14 * 86400L, actual.getJSONObject("8").getLongValue("ts"));
    }

    @Test
    void shopEchoMatchesActualGrantAndDoesNotDoubleCredit() {
        JSONObject user = read();
        JSONObject modified = new JSONObject(true);
        JSONObject good = JSONObject.parseObject("""
                {"goodId":"fixture","items":[{"id":"ap_supply_lt_10_fixture","type":"AP_SUPPLY","count":1},
                    {"id":"ap_supply_lt_10_fixture","type":"AP_SUPPLY","count":2}]}
                """);
        GPGoodGrant.grant(user, good, 1L, modified);
        assertEquals(JSONObject.parseObject(stack(user).toJSONString()), JSONObject.parseObject(stack(modified).toJSONString()));
        assertEquals(3, stack(user).getJSONObject("8").getIntValue("count"));
        assertEquals(8, stack(user).getJSONObject("1").getIntValue("count"));
    }

    @Test
    void failedSingleWriteIsNotAcknowledged() throws Exception {
        JSONObject original = read();
        rejectWrite = true;
        assertNotNull(postItem(ONE).getString("error"));
        assertEquals(1, writes);
        assertEquals(original, read());
    }

    @Test
    void legacyMigrationPreservesAllBatchesAndOnlyRunsOnce() {
        JSONObject user = read();
        JSONObject original = stack(read());
        user.getJSONObject("inventory").put(ID, 13);
        assertEquals(1, processArray.repairConsumableTs(user));
        assertFalse(user.getJSONObject("inventory").containsKey(ID));
        original.forEach((key, old) -> assertEquals(old, stack(user).get(key)));
        assertEquals(13, stack(user).getJSONObject("8").getIntValue("count"));
        assertEquals(0, processArray.repairConsumableTs(user));
        assertNotNull(useItem.applyUseItem(user, ID, "1", 1).getString("error"));
        assertFalse(useItem.applyUseItem(user, ID, "8", 1).containsKey("error"));
    }

    @Test
    void permanentRuleOverridesPrefixAndDoesNotGetAnExpiryOnSync() {
        JSONObject user = read();
        ArknightsApplication.apSupplies.getJSONObject(ID).put("hasTs", false);
        JSONObject grant = JSONObject.parseObject("""
                {"type":"AP_SUPPLY","id":"ap_supply_lt_10_fixture","count":1}
                """);
        processArray.handleUserDataChange(grant, user, 1, 0);
        assertEquals(-1, stack(user).getJSONObject("8").getLongValue("ts"));
        assertEquals(0, processArray.repairConsumableTs(user));
        assertFalse(useItem.applyUseItem(user, ID, "8", 1).containsKey("error"));
    }

    @Test
    void missingOrMalformedRuleCannotDestroyConsumables() throws Exception {
        JSONObject original = read();
        JSONObject rule = ArknightsApplication.apSupplies.getJSONObject(ID);
        rule.put("ap", -1);
        assertNotNull(postItem(ONE).getString("error"));
        rule.put("ap", 10);
        rule.remove("hasTs");
        assertNotNull(postItem(ONE).getString("error"));
        ArknightsApplication.apSupplies = null;
        assertNotNull(postItem(ONE).getString("error"));
        assertEquals(0, writes);
        assertEquals(original, read());
    }

    @Test
    void omittedCountDefaultsToOneAndLastUnitCannotBeUsedTwice() throws Exception {
        String implicit = ONE.replace(",\"cnt\":1", "");
        assertEquals(17, postItem(implicit).getJSONArray("items").getJSONObject(0).getIntValue("count"));
        assertEquals(17, postItem(implicit).getJSONArray("items").getJSONObject(0).getIntValue("count"));
        assertNotNull(postItem(implicit).getString("error"));
        assertEquals(2, writes);
        assertEquals(37, read().getJSONObject("status").getIntValue("ap"));
    }

    private JSONObject checkIn(boolean alreadyActive) throws Exception {
        ArknightsApplication.checkIn = JSONObject.parseObject("""
                {"fixture":{"items":[{"itemId":"4001","itemType":"GOLD","count":1}]}}
                """);
        ArknightsApplication.GPGoodList = new JSONObject();
        ArknightsApplication.monthlyPass = JSONObject.parseObject("""
                {"mCard_1":[{"startTime":1,"endTime":4102444800,
                 "items":[{"id":"ap_supply_lt_10_fixture","type":"AP_SUPPLY","count":1}]}]}
                """);
        JSONObject user = read();
        user.put("checkIn", JSONObject.parseObject("""
                {"showCount":1,"checkInHistory":[],"checkInRewardIndex":0,"checkInGroupId":"fixture"}
                """));
        user.getJSONObject("status").put("gold", 1);
        if (alreadyActive) {
            user.getJSONObject("status").put("monthlySubscriptionStartTime", 1);
            user.getJSONObject("status").put("monthlySubscriptionEndTime", 4102444800L);
        }
        db.update("update account set user=? where uid=1", user.toJSONString());
        ArknightsApplication.enableServer = true;
        MockMvc check = MockMvcBuilders.standaloneSetup(new users()).build();
        byte[] response = check.perform(post("/user/checkIn").header("secret", "fixture")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return JSONObject.parseObject(response, JSONObject.class);
    }

    @Test
    void existingDailyBonusReturnsTheGrantedConsumableInsteadOfInventory() throws Exception {
        JSONObject response = checkIn(true);
        assertEquals(1, response.getJSONArray("subscriptionRewards").size());
        JSONObject delta = response.getJSONObject("playerDataDelta").getJSONObject("modified");
        assertEquals(stack(read()), stack(delta));
        assertEquals(1, delta.getJSONObject("consumable").size());
        assertFalse(delta.containsKey("inventory"));
        assertEquals(1, stack(read()).getJSONObject("8").getIntValue("count"));
        assertEquals(4102444800L, read().getJSONObject("status").getLongValue("monthlySubscriptionEndTime"));
    }

    @Test
    void noEntitlementProducesNoBonusAndNoApDelta() throws Exception {
        JSONObject original = read();
        JSONObject response = checkIn(false);
        assertTrue(response.getJSONArray("subscriptionRewards").isEmpty());
        assertFalse(response.getJSONObject("playerDataDelta").getJSONObject("modified").containsKey("consumable"));
        assertEquals(stack(original), stack(read()));
        assertFalse(read().getJSONObject("status").containsKey("monthlySubscriptionEndTime"));
    }
}
