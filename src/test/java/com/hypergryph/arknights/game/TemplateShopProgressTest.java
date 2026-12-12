package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.ActivityMissions;
import com.hypergryph.arknights.core.function.MissionHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 本地合成目录与内存库。测试中的数量、价格不代表任何实际活动。 */
@Isolated
class TemplateShopProgressTest {
    private final Deque<Runnable> restore = new ArrayDeque<>();
    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private boolean rejectWrite;
    private final JdbcTemplate db = new JdbcTemplate(source) {
        @Override public int update(String sql, Object... args) {
            int changed = super.update(sql, args);
            return rejectWrite && sql.startsWith("UPDATE") ? 0 : changed;
        }
    };
    private final JSONObject catalog = JSONObject.parseObject("""
            {"rerun":{"shopId":"rerun","startTime":10,"endTime":30,
             "price":{"type":"ACTIVITY_ITEM","id":"new_coin"},
             "shopGroup":{"a":{"startTime":12,"shopGood":{
               "offer":{"goodId":"offer","goodType":"PROGRESS","progressGoodId":"tiers",
                        "price":0,"availCount":0},
               "one":{"goodId":"one","goodType":"NORMAL","price":2,"availCount":1,
                      "item":{"type":"MATERIAL","id":"stone","count":3}}},
              "progressGoods":{"tiers":[
                {"order":1,"price":4,"item":{"type":"MATERIAL","id":"stone","count":1}},
                {"order":2,"price":7,"item":{"type":"TKT_GACHA","id":"ticket","count":2}}
              ]}}}}}
            """);
    private final JSONObject shop = catalog.getJSONObject("rerun");
    private final JSONObject group = shop.getJSONObject("shopGroup").getJSONObject("a");
    private final JSONObject first = group.getJSONObject("progressGoods").getJSONArray("tiers").getJSONObject(0);
    private final JSONObject clock = JSONObject.parseObject("""
            {"timer":{"set_server_time":"25"}}
            """);
    private MockMvc mvc;

    private void swap(Class<?> type, String field, Object value) {
        Object old = ReflectionTestUtils.getField(type, field);
        restore.push(() -> ReflectionTestUtils.setField(type, field, old));
        ReflectionTestUtils.setField(type, field, value);
    }

    @BeforeEach
    void setup() {
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(16), ban BIGINT, `user` TEXT)");
        db.update("INSERT INTO account VALUES (?,?,?,?)", 5, "fixture", 0, """
                {"activity":{"EVENT":{"original":{"coin":60},"repeat":{"coin":13}}},
                 "tshop":{"previous":{"coin":60,"progressInfo":{"tiers":{"order":3,"count":2}}}},
                 "inventory":{"sandbox_coin":5},"status":{"gachaTicket":2}}
                """);
        swap(ArknightsApplication.class, "jdbcTemplate", db);
        swap(ArknightsApplication.class, "enableServer", true);
        swap(ArknightsApplication.class, "serverConfig", clock);
        swap(activity.class, "ACTIVITY_TABLE", JSONObject.parseObject("""
                {"basicInfo":{
                 "original":{"type":"EVENT","templateShopId":"previous","startTime":1,"endTime":9},
                 "repeat":{"type":"EVENT","templateShopId":"rerun","isReplicate":true,
                           "startTime":10,"endTime":20,"rewardEndTime":30}},
                 "activityItems":{"original":["old_coin"],"repeat":["new_coin"]}}
                """));
        swap(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        swap(templateShop.class, "SHOP_TABLE", catalog);
        swap(templateShop.class, "SHOP_TABLE_TS", ArknightsApplication.lastReloadTs);
        mvc = MockMvcBuilders.standaloneSetup(new templateShop()).build();
    }

    @AfterEach
    void cleanup() {
        restore.forEach(Runnable::run);
        source.destroy();
    }

    private String read() {
        return db.queryForObject("SELECT `user` FROM account WHERE uid=5", String.class);
    }

    private JSONObject call(String path, String body) throws Exception {
        return JSONObject.parseObject(mvc.perform(post("/templateShop/" + path)
                        .header("secret", "fixture").header("X-Forwarded-For", "192.0.2.1")
                        .contentType("application/json").content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JSONObject list() throws Exception {
        return call("getGoodList", "{\"shopId\":\"rerun\"}");
    }

    private JSONObject buy(String id, int count) throws Exception {
        // 客户端报的 order 和 price 必须无效，实际档位从存档读，单价从该组表读。
        return call("buyGood", "{\"shopId\":\"rerun\",\"goodId\":\"" + id
                + "\",\"count\":" + count + ",\"order\":2,\"price\":0}");
    }

    private void reject(String id, int count) throws Exception {
        String before = read();
        JSONObject result = buy(id, count);
        assertEquals(1, result.getIntValue("result"), result::toJSONString);
        assertFalse(result.containsKey("itemList"));
        assertEquals(before, read());
    }

    @Test
    void missingRerunAndPlaceholderNeverUseTheOriginalCatalog() throws Exception {
        String before = read();
        catalog.remove("rerun");
        catalog.put("previous", shop);
        assertTrue(list().getString("error").contains("尚未配置"));
        reject("offer", 1);
        catalog.put("rerun", shop);
        shop.put("shopId", "previous");
        assertFalse(list().containsKey("data"));
        reject("offer", 1);
        shop.put("shopId", "rerun");
        shop.getJSONObject("price").put("id", "old_coin");
        assertFalse(list().containsKey("data"));
        reject("offer", 1);
        shop.getJSONObject("price").put("id", "new_coin");
        group.getJSONObject("shopGood").clear();
        assertFalse(list().containsKey("data"));
        reject("offer", 1);
        assertEquals(before, read());
    }

    @Test
    void exactTierPricesPersistThroughReopenAndDoNotLeakIntoOriginalWallet() throws Exception {
        reject("offer", 2);
        JSONObject firstDelta = buy("offer", 1).getJSONObject("playerDataDelta").getJSONObject("modified");
        JSONObject node = firstDelta.getJSONObject("tshop").getJSONObject("rerun");
        assertEquals(9, node.getIntValue("coin"));
        assertEquals(2, node.getJSONObject("progressInfo").getJSONObject("tiers").getIntValue("order"));
        assertTrue(node.getJSONArray("info").isEmpty());
        assertEquals(1, firstDelta.getJSONObject("inventory").getIntValue("stone"));
        String saved = read();
        assertTrue(list().containsKey("data"));
        assertEquals(saved, read());
        assertEquals(2, buy("offer", 1).getJSONArray("itemList").getJSONObject(0).getIntValue("count"));
        reject("offer", 1);
        assertFalse(buy("one", 1).containsKey("error"));
        reject("one", 1);
        JSONObject user = JSONObject.parseObject(read());
        JSONObject wallets = user.getJSONObject("activity").getJSONObject("EVENT");
        assertEquals(60, wallets.getJSONObject("original").getIntValue("coin"));
        assertEquals(0, wallets.getJSONObject("repeat").getIntValue("coin"));
        assertEquals(4, user.getJSONObject("inventory").getIntValue("stone"));
        assertEquals(4, user.getJSONObject("status").getIntValue("gachaTicket"));
        JSONObject record = user.getJSONObject("tshop").getJSONObject("rerun");
        assertEquals(1, record.getJSONArray("info").size());
        assertEquals(2, record.getJSONObject("progressInfo").getJSONObject("tiers").getIntValue("count"));
        assertEquals(3, record.getJSONObject("progressInfo").getJSONObject("tiers").getIntValue("order"));
    }

    @Test
    void activityWindowAndGroupStartApplyEvenWhenCatalogLastsLonger() throws Exception {
        shop.put("endTime", 99);
        clock.getJSONObject("timer").put("set_server_time", "11");
        reject("offer", 1);
        clock.getJSONObject("timer").put("set_server_time", "12");
        assertFalse(buy("offer", 1).containsKey("error"));
        clock.getJSONObject("timer").put("set_server_time", "30");
        assertFalse(buy("offer", 1).containsKey("error"));
        clock.getJSONObject("timer").put("set_server_time", "31");
        assertFalse(list().containsKey("data"));
        reject("one", 1);
    }

    @Test
    void malformedPricesCapsAndChainsAreNotCoercedToValidOrders() throws Exception {
        for (Object value : new Object[]{0, -1, true, 1.5, 4294967297L, "4", null}) {
            first.put("price", value);
            reject("offer", 1);
        }
        first.put("price", 14);
        reject("offer", 1);
        first.put("price", 4);
        first.put("order", 2);
        reject("offer", 1);
        first.put("order", 1);
        group.getJSONObject("progressGoods").clear();
        reject("offer", 1);
        JSONObject normal = group.getJSONObject("shopGood").getJSONObject("one");
        for (Object value : new Object[]{-2, 1.5, 4294967297L}) {
            normal.put("availCount", value);
            reject("one", 1);
        }
        normal.put("availCount", -1);
        normal.put("goodId", "wrong");
        reject("one", 1);
        normal.put("goodId", "one");
        shop.getJSONObject("shopGroup").put("duplicate", group);
        reject("one", 1);
    }

    @Test
    void failedSaveDoesNotAdvanceTierAndRetryUsesFirstPrice() throws Exception {
        rejectWrite = true;
        reject("offer", 1);
        rejectWrite = false;
        assertEquals(9, buy("offer", 1).getJSONObject("playerDataDelta").getJSONObject("modified")
                .getJSONObject("tshop").getJSONObject("rerun").getIntValue("coin"));
    }

    @Test
    void sandboxTierUsesInventoryOnlyAndCannotSpendAnInsufficientBalance() throws Exception {
        shop.put("price", JSONObject.parseObject("{\"type\":\"SANDBOX_TOKEN\",\"id\":\"sandbox_coin\"}"));
        JSONObject delta = buy("offer", 1).getJSONObject("playerDataDelta").getJSONObject("modified");
        assertEquals(1, delta.getJSONObject("inventory").getIntValue("sandbox_coin"));
        assertTrue(delta.getJSONObject("activity").isEmpty());
        reject("offer", 1);
        assertEquals(13, JSONObject.parseObject(read()).getJSONObject("activity").getJSONObject("EVENT")
                .getJSONObject("repeat").getIntValue("coin"));
    }

    @Test
    void collectionPackGrantsFurnitureOnlyOnceAndInvalidEntriesRollBackAllChanges() throws Exception {
        JSONObject metadata = JSONObject.parseObject("""
                {"uniCollectionInfo":{"pack":{"uniCollectionItemId":"pack","uniqueItem":[
                 {"type":"FURN","id":"desk","count":2},{"type":"FURN","id":"chair","count":0}]}}}
                """);
        swap(ModeRewards.class, "itemMeta", metadata);
        swap(ModeRewards.class, "itemVersion", ArknightsApplication.lastReloadTs);
        JSONObject good = group.getJSONObject("shopGood").getJSONObject("one");
        good.put("item", JSONObject.parseObject("""
                {"id":"pack","type":"UNI_COLLECTION","count":1}
                """));
        good.put("availCount", -1);
        reject("one", 1);
        metadata.getJSONObject("uniCollectionInfo").getJSONObject("pack")
                .getJSONArray("uniqueItem").getJSONObject(1).put("count", 1);
        JSONObject receipt = buy("one", 1);
        JSONObject delta = receipt.getJSONObject("playerDataDelta").getJSONObject("modified");
        JSONObject furniture = delta.getJSONObject("building").getJSONObject("furniture");
        assertEquals(2, furniture.getJSONObject("desk").getIntValue("count"));
        assertEquals(1, furniture.getJSONObject("chair").getIntValue("count"));
        assertEquals(11, delta.getJSONObject("tshop").getJSONObject("rerun").getIntValue("coin"));
        assertFalse(JSONObject.parseObject(read()).getJSONObject("inventory").containsKey("pack"));
        reject("one", 1);
    }

    @Test
    void invalidProgressCannotResetToTierOneOrSkipTheNextPayment() throws Exception {
        assertFalse(buy("offer", 1).containsKey("error"));
        JSONObject saved = JSONObject.parseObject(read());
        saved.getJSONObject("tshop").getJSONObject("rerun").getJSONObject("progressInfo")
                .getJSONObject("tiers").put("order", 1);
        db.update("UPDATE account SET `user`=? WHERE uid=5", saved.toJSONString());
        reject("offer", 1);
    }

    private void stagedSandbox() {
        shop.put("price", JSONObject.parseObject("{type:'SANDBOX_TOKEN',id:'sandbox_coin'}"));
        JSONObject account = JSONObject.parseObject(read());
        account.getJSONObject("inventory").put("sandbox_coin", 50);
        db.update("UPDATE account SET `user`=? WHERE uid=5", account.toJSONString());
        JSONObject groups = shop.getJSONObject("shopGroup");
        groups.put("b", JSONObject.parseObject("""
                {startTime:12,preGroup:'a',shopGood:{two:{goodId:'two',goodType:'NORMAL',price:1,
                    availCount:1,item:{type:'MATERIAL',id:'stone',count:1}}}}
                """));
        groups.put("c", JSONObject.parseObject("""
                {startTime:12,preGroup:'b',shopGood:{three:{goodId:'three',goodType:'NORMAL',price:1,
                    availCount:1,item:{type:'MATERIAL',id:'stone',count:1}}}}
                """));
    }

    @Test
    void progressionWaitsForBothRegularAndTieredGoodsAcrossReloads() throws Exception {
        stagedSandbox();
        reject("two", 1);
        assertFalse(buy("one", 1).containsKey("error"));
        assertFalse(buy("offer", 1).containsKey("error"));
        reject("two", 1);
        assertFalse(buy("offer", 1).containsKey("error"));
        reject("three", 1);
        assertFalse(buy("two", 1).containsKey("error"));
        assertFalse(buy("three", 1).containsKey("error"));
        assertEquals(35, JSONObject.parseObject(read()).getJSONObject("inventory").getIntValue("sandbox_coin"));
    }

    @Test
    void completedImmediateParentDoesNotReplaceOlderPrerequisites() throws Exception {
        stagedSandbox();
        JSONObject saved = JSONObject.parseObject(read());
        saved.getJSONObject("tshop").put("rerun", JSONObject.parseObject("""
                {info:[{id:'two',count:1}],progressInfo:{tiers:{order:3,count:2}}}
                """));
        db.update("UPDATE account SET `user`=? WHERE uid=5", saved.toJSONString());
        reject("three", 1);
        assertFalse(buy("one", 1).containsKey("error"));
        assertFalse(buy("three", 1).containsKey("error"));
    }

    @Test
    void badGroupLinksAndMalformedTierStateCannotUnlockLaterGoods() throws Exception {
        stagedSandbox();
        assertFalse(buy("one", 1).containsKey("error"));
        assertFalse(buy("offer", 1).containsKey("error"));
        assertFalse(buy("offer", 1).containsKey("error"));
        JSONObject b = shop.getJSONObject("shopGroup").getJSONObject("b");
        b.put("preGroup", "missing");
        reject("two", 1);
        b.put("preGroup", "a");
        group.put("preGroup", "a");
        reject("two", 1);
        group.remove("preGroup");
        group.put("startTime", 29);
        reject("two", 1);
        group.put("startTime", 12);
        JSONObject saved = JSONObject.parseObject(read());
        saved.getJSONObject("tshop").getJSONObject("rerun").getJSONObject("progressInfo")
                .getJSONObject("tiers").put("order", 2);
        db.update("UPDATE account SET `user`=? WHERE uid=5", saved.toJSONString());
        reject("two", 1);
    }

    @Test
    void normalActivityClaimPreservesTokensBoughtBeforeTheFirstOperator() throws Exception {
        swap(ArknightsApplication.class, "characterJson", JSONObject.parseObject("""
                {char_17_local:{skills:[],rarity:'TIER_5'}}
                """));
        swap(ArknightsApplication.class, "charwordTable", new JSONObject());
        swap(ArknightsApplication.class, "uniequipTable", new JSONObject());
        swap(MissionHelper.class, "activityIndex", null);
        activity.activityTable().putAll(JSONObject.parseObject("""
                {missionGroup:[{id:'repeat',type:'ACTIVITY',startTs:10,endTs:30,missionIds:['award']}],
                 missionData:[{id:'award',type:'ACTIVITY',missionGroup:'repeat',template:'NormalGacha',
                     param:[0,-1,1],rewards:[{type:'CHAR',id:'char_17_local',count:1}]}]}
                """));
        JSONObject user = JSONObject.parseObject(read());
        user.putAll(JSONObject.parseObject("""
                {troop:{chars:{},charGroup:{}},building:{chars:{}},dexNav:{},
                 mission:{missions:{ACTIVITY:{award:{state:2,progress:[{value:1,target:1}]}}}}}
                """));
        db.update("UPDATE account SET `user`=? WHERE uid=5", user.toJSONString());
        first.put("item", JSONObject.parseObject("{id:'p_char_17_local',type:'MATERIAL',count:3}"));
        assertFalse(buy("offer", 1).containsKey("error"));
        assertEquals(3, JSONObject.parseObject(read()).getJSONObject("inventory").getIntValue("p_char_17_local"));
        var claim = MissionHelper.activityIndex().claim(read(), ActivityMissions.Scope.ONE, "award", "repeat", 25);
        assertTrue(claim.user().getJSONObject("troop").getJSONObject("chars").containsKey("17"));
        assertEquals(3, claim.user().getJSONObject("inventory").getIntValue("p_char_17_local"));
    }

    @Test
    void acquiringAnOperatorInATierKeepsTokensAlreadyInInventory() throws Exception {
        swap(ArknightsApplication.class, "characterJson", JSONObject.parseObject("""
                {"char_17_local":{"skills":[],"rarity":"TIER_5"}}
                """));
        swap(ArknightsApplication.class, "charwordTable", new JSONObject());
        swap(ArknightsApplication.class, "uniequipTable", new JSONObject());
        JSONObject user = JSONObject.parseObject(read());
        user.put("troop", JSONObject.parseObject("""
                {"chars":{},"charGroup":{}}
                """));
        user.put("building", JSONObject.parseObject("""
                {"chars":{}}
                """));
        user.put("dexNav", new JSONObject());
        user.getJSONObject("inventory").put("p_char_17_local", 3);
        db.update("UPDATE account SET `user`=? WHERE uid=5", user.toJSONString());
        first.put("item", JSONObject.parseObject("""
                {"id":"char_17_local","type":"CHAR","count":1}
                """));
        JSONObject receipt = buy("offer", 1);
        assertTrue(receipt.getJSONArray("itemList").getJSONObject(0).getJSONObject("charGet").getBooleanValue("isNew"));
        JSONObject after = JSONObject.parseObject(read());
        assertEquals(3, after.getJSONObject("inventory").getIntValue("p_char_17_local"));
        assertEquals(1, after.getJSONObject("status").getIntValue("hggShard"));
        assertEquals(9, after.getJSONObject("tshop").getJSONObject("rerun").getIntValue("coin"));
    }
}
