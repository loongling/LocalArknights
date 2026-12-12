package com.hypergryph.arknights.game;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.util.ReflectionTestUtils.getField;
import static org.springframework.test.util.ReflectionTestUtils.setField;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 仅 Mock MVC 和独立内存库；不启动端口，不读取玩家存档或真实卡池数据。 */
@Isolated
class EconomyControllerTest {
    private final SingleConnectionDataSource source = new SingleConnectionDataSource(
            "jdbc:h2:mem:;MODE=MySQL;NON_KEYWORDS=USER", "sa", "", true);
    private int writes;
    private boolean rejectWrite;
    private final JdbcTemplate db = new JdbcTemplate(source) {
        @Override public int update(String sql, Object... args) {
            int changed = super.update(sql, args);
            if (sql.startsWith("UPDATE")) {
                ++writes;
                if (rejectWrite) {
                    return 0; // 触发保存失败，事务必须回滚已经执行的 SQL
                }
            }
            return changed;
        }
    };
    private final JdbcTemplate previousDb = ArknightsApplication.jdbcTemplate;
    private final boolean previousEnable = ArknightsApplication.enableServer;
    private final JSONObject previousGoods = ArknightsApplication.skinGoodList;
    private final JSONObject previousSkins = ArknightsApplication.skinTable;
    private final JSONObject previousHigh = ArknightsApplication.HighGoodList;
    private final Object previousMissions = getField(MissionHelper.class, "TABLE");
    private final Object previousSubGroups = getField(MissionHelper.class, "SUB_GROUPS");
    private final Object previousActivity = getField(activity.class, "ACTIVITY_TABLE");
    private final Object previousActivityTs = getField(activity.class, "ACTIVITY_TABLE_TS");
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, secret VARCHAR(30), ban INT, `user` VARCHAR(30000))");
        db.update("INSERT INTO account VALUES (1, 'fixture', 0, ?)", """
                {"status":{"diamondShard":1200,"tenGachaTicket":1,"iosDiamond":15,"androidDiamond":12,"hggShard":40},
                 "mission":{"missions":{"DAILY":{"test_buy":{"state":2,"progress":[{"target":3,"value":0}]}}}},
                 "shop":{},"gacha":{},"inventory":{},"consumable":{},"building":{"chars":{}},
                 "dexNav":{"character":{}},"troop":{"charGroup":{},"chars":{
                   "21":{"charId":"char_21_e"},"22":{"charId":"char_22_f"},"23":{"charId":"char_23_g"},
                   "24":{"charId":"char_24_h"}}}}
                """);
        setField(MissionHelper.class, "TABLE", JSONObject.parseObject("""
                {"missions":{"test_buy":{"type":"DAILY","template":"BuyShopItem","param":["0"]}}}
                """));
        setField(MissionHelper.class, "SUB_GROUPS", java.util.Collections.emptyMap());
        setField(activity.class, "ACTIVITY_TABLE", new JSONObject());
        setField(activity.class, "ACTIVITY_TABLE_TS", ArknightsApplication.lastReloadTs);
        ArknightsApplication.jdbcTemplate = db;
        ArknightsApplication.enableServer = true;
        ArknightsApplication.skinGoodList = SkinGoodsTest.catalog();
        JSONObject first = ArknightsApplication.skinGoodList.getJSONArray("goodList").getJSONObject(0);
        first.put("startDateTime", -1);
        first.put("endDateTime", -1);
        ArknightsApplication.skinTable = SkinGoodsTest.skins();
        ArknightsApplication.HighGoodList = JSONObject.parseObject("""
                {"goodList":[{"goodId":"test_material","goodType":"NORMAL","price":20,"availCount":2,
                  "item":{"id":"fixture_item","count":3,"type":"MATERIAL"}}]}
                """);
        gacha controller = new gacha(null) {
            @Override JSONObject poolTable() { return GachaPoolRulesTest.table("SPECIAL"); }
            @Override JSONObject readPool(String id) {
                JSONObject pool = GachaPoolRulesTest.data();
                for (Object value : pool.getJSONObject("detailInfo").getJSONObject("availCharInfo")
                        .getJSONArray("perAvailList")) {
                    JSONObject group = (JSONObject) value;
                    group.put("totalPercent", group.getIntValue("rarityRank") == 5 ? 1 : 0);
                }
                return pool;
            }
        };
        mvc = MockMvcBuilders.standaloneSetup(controller, new shop()).build();
    }

    @AfterEach
    void restore() {
        setField(MissionHelper.class, "TABLE", previousMissions);
        setField(MissionHelper.class, "SUB_GROUPS", previousSubGroups);
        setField(activity.class, "ACTIVITY_TABLE", previousActivity);
        setField(activity.class, "ACTIVITY_TABLE_TS", previousActivityTs);
        ArknightsApplication.jdbcTemplate = previousDb;
        ArknightsApplication.enableServer = previousEnable;
        ArknightsApplication.skinGoodList = previousGoods;
        ArknightsApplication.skinTable = previousSkins;
        ArknightsApplication.HighGoodList = previousHigh;
        source.destroy();
    }

    private JSONObject read() {
        return JSONObject.parseObject(db.queryForObject("SELECT `user` FROM account WHERE uid=1", String.class));
    }

    private JSONObject send(String path, String body, int expected) throws Exception {
        byte[] result = mvc.perform(post(path).header("secret", "fixture")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsByteArray();
        return JSONObject.parseObject(result, JSONObject.class);
    }

    @Test
    void selectionMustBeWrittenBeforeDrawAndRetryIsIdempotent() throws Exception {
        String draw = "{\"poolId\":\"SPECIAL_TEST\"}";
        String select = "{\"poolId\":\"SPECIAL_TEST\",\"upChar\":" + GachaPoolRulesTest.picks() + "}";
        assertNotEquals(0, send("/gacha/advancedGacha", draw, 200).getIntValue("result"));
        assertEquals(0, writes);
        JSONObject first = send("/gacha/choosePoolUp", select, 200);
        assertEquals(0, first.getIntValue("result"));
        assertEquals(read().getJSONObject("gacha"), first.getJSONObject("playerDataDelta")
                .getJSONObject("modified").getJSONObject("gacha"));
        assertEquals(0, send("/gacha/choosePoolUp", select, 200).getIntValue("result"));
        assertNotEquals(0, send("/gacha/choosePoolUp", select.replace("char_23_g", "char_24_h"), 200)
                .getIntValue("result"));
        assertEquals(1, writes);
        JSONObject pulled = send("/gacha/advancedGacha", draw, 200).getJSONObject("charGet");
        assertEquals(5, pulled.getIntValue("rarity"));
        assertTrue(GachaPoolRulesTest.picks().getJSONArray("5").contains(pulled.getString("charId")));
        JSONObject user = read();
        assertEquals(600, user.getJSONObject("status").getIntValue("diamondShard"));
        JSONObject state = user.getJSONObject("gacha").getJSONObject("normal").getJSONObject("SPECIAL_TEST");
        assertEquals(1, state.getIntValue("cnt"));
        assertFalse(state.getBooleanValue("avail"));
        assertEquals(2, writes);
    }

    @Test
    void tenPullChargesOneTicketAndCommitsTenResultsInOneWrite() throws Exception {
        String select = "{\"poolId\":\"SPECIAL_TEST\",\"upChar\":" + GachaPoolRulesTest.picks() + "}";
        send("/gacha/choosePoolUp", select, 200);
        JSONObject result = send("/gacha/tenAdvancedGacha", """
                {"poolId":"SPECIAL_TEST","itemList":[{"id":"7004","count":1}],"useTkt":2}
                """, 200);
        assertEquals(10, result.getJSONArray("gachaResultList").size());
        for (Object value : result.getJSONArray("gachaResultList")) {
            String id = ((JSONObject) value).getString("charId");
            assertTrue(GachaPoolRulesTest.picks().getJSONArray("5").contains(id));
        }
        JSONObject user = read();
        assertEquals(0, user.getJSONObject("status").getIntValue("tenGachaTicket"));
        assertEquals(1200, user.getJSONObject("status").getIntValue("diamondShard"));
        assertEquals(10, user.getJSONObject("gacha").getJSONObject("normal").getJSONObject("SPECIAL_TEST")
                .getIntValue("cnt"));
        assertEquals(2, writes);
    }

    @Test
    void skinRouteUsesServerPriceAndWritesExactlyOnce() throws Exception {
        String body = "{\"goodId\":\"offer_r7\",\"price\":1}";
        send("/shop/buySkinGood", "{\"goodId\":\"not_listed\"}", 400);
        assertEquals(0, writes);
        JSONObject result = send("/shop/buySkinGood", body, 200);
        assertEquals(0, result.getIntValue("result"));
        JSONObject saved = read();
        assertEquals(0, saved.getJSONObject("status").getIntValue("androidDiamond"));
        assertEquals(3, saved.getJSONObject("status").getIntValue("iosDiamond"));
        assertEquals(1, saved.getJSONObject("skin").getJSONObject("characterSkins").getIntValue("skin_a"));
        assertEquals(1, saved.getJSONObject("shop").getJSONObject("CASH").getJSONArray("info").size());
        send("/shop/buySkinGood", body, 400);
        assertEquals(saved, read());
        assertEquals(1, writes);
    }

    @Test
    void ordinaryExchangeCommitsGrantCostAndPurchaseRecordTogether() throws Exception {
        send("/shop/buyHighGood", "{\"goodId\":\"test_material\",\"count\":0}", 400);
        assertEquals(0, writes);
        String body = "{\"goodId\":\"test_material\",\"count\":2}";
        JSONObject delta = send("/shop/buyHighGood", body, 200).getJSONObject("playerDataDelta").getJSONObject("modified");
        JSONObject user = read();
        assertEquals(user.getJSONObject("mission"), delta.getJSONObject("mission"));
        assertEquals(1, user.getJSONObject("mission").getJSONObject("missions").getJSONObject("DAILY")
                .getJSONObject("test_buy").getJSONArray("progress").getJSONObject(0).getIntValue("value"));
        assertEquals(0, user.getJSONObject("status").getIntValue("hggShard"));
        assertEquals(6, user.getJSONObject("inventory").getIntValue("fixture_item"));
        assertEquals(2, user.getJSONObject("shop").getJSONObject("HS").getJSONArray("info")
                .getJSONObject(0).getIntValue("count"));
        send("/shop/buyHighGood", body, 400);
        assertEquals(user, read());
        assertEquals(1, writes);
    }

    @Test
    void shardSkinGrantPreventsPayingTwiceAcrossStores() throws Exception {
        ArknightsApplication.HighGoodList = JSONObject.parseObject("""
                {"goodList":[{"goodId":"test_skin","goodType":"NORMAL","price":20,"availCount":1,
                  "item":{"id":"skin_a","count":1,"type":"CHAR_SKIN"}}]}
                """);
        send("/shop/buyHighGood", "{\"goodId\":\"test_skin\"}", 200);
        JSONObject user = read();
        assertEquals(20, user.getJSONObject("status").getIntValue("hggShard"));
        assertTrue(user.getJSONObject("skin").getJSONObject("skinTs").getLongValue("skin_a") > 0);
        send("/shop/buySkinGood", "{\"goodId\":\"offer_r7\"}", 400);
        assertEquals(user, read());
        assertEquals(1, writes);
    }

    @Test
    void progressiveExchangeSavesTierOnceAndRemainsSoldOut() throws Exception {
        ArknightsApplication.HighGoodList = JSONObject.parseObject("""
                {"goodList":[{"goodId":"tiered","goodType":"PROGRESS","progressGoodId":"fixture_chain"}],
                 "progressGoodList":{"fixture_chain":[{"price":12,
                     "item":{"id":"ticket","type":"TKT_GACHA","count":2}}]}}
                """);
        String body = "{\"goodId\":\"tiered\"}";
        send("/shop/buyHighGood", body, 200);
        JSONObject user = read();
        assertEquals(28, user.getJSONObject("status").getIntValue("hggShard"));
        assertEquals(2, user.getJSONObject("status").getIntValue("gachaTicket"));
        assertEquals(2, user.getJSONObject("shop").getJSONObject("HS").getJSONObject("progressInfo")
                .getJSONObject("fixture_chain").getIntValue("order"));
        send("/shop/buyHighGood", body, 400);
        assertEquals(user, read());
        assertEquals(1, writes);
    }

    @Test
    void failedSaveDoesNotReturnSuccessOrPersistAnything() throws Exception {
        rejectWrite = true;
        JSONObject before = read();
        JSONObject result = send("/shop/buySkinGood", "{\"goodId\":\"offer_r7\"}", 200);
        assertNotEquals(0, result.getIntValue("result"));
        assertFalse(result.containsKey("playerDataDelta"));
        assertEquals(1, writes);
        assertEquals(before, read());
    }
}
