package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

import static com.hypergryph.arknights.ArknightsApplication.LOGGER;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;

/**
 * 活动模板商店（/templateShop/*）
 * 数据源：data/shop/templateShop.json（shopId → {shopName,type,price,shopGroup…}）
 * 协议参照官服抓包：
 *   parsed_live_1432/019_01__templateShop_getGoodList.json
 *   parsed_live_1450/031_02~05__templateShop_buyGood.json
 */
@RestController
@RequestMapping("/templateShop")
public class templateShop {

    private static volatile JSONObject SHOP_TABLE = null;
    private static volatile long SHOP_TABLE_TS = -1;

    private static synchronized JSONObject shopTable() {
        long ts = ArknightsApplication.lastReloadTs;
        if (SHOP_TABLE == null || SHOP_TABLE_TS != ts) {
            // 用 OrderedField 解析，保持 json 里字段的原始顺序（和官服响应一致）
            JSONObject t = null;
            try {
                String raw = new String(java.nio.file.Files.readAllBytes(
                        java.nio.file.Path.of(System.getProperty("user.dir") + "/data/shop/templateShop.json")),
                        java.nio.charset.StandardCharsets.UTF_8);
                if (raw.startsWith("\uFEFF")) {
                    raw = raw.substring(1);
                }
                t = com.alibaba.fastjson.JSON.parseObject(raw,
                        com.alibaba.fastjson.parser.Feature.OrderedField);
            } catch (Exception e) {
                LOGGER.warn("[templateShop] 读取 templateShop.json 失败: " + e.toString());
            }
            SHOP_TABLE = t == null ? new JSONObject(true) : t;
            SHOP_TABLE_TS = ts;
            LOGGER.info("[templateShop] 载入 templateShop.json（{} 个商店）", SHOP_TABLE.size());
        }
        return SHOP_TABLE;
    }

    /** 商店列表：优先 data/shop/templateShop.json，未收录的活动商店按 activity_table 动态合成空商店 */
    private static JSONObject findShopTable(String shopId) {
        if (shopId == null) {
            return null;
        }
        JSONObject shop = shopTable().getJSONObject(shopId);
        if (shop != null) {
            return shop;
        }
        return synthesizeFallbackShop(shopId);
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, JSONObject> FALLBACK_SHOPS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {@code templateShop.json} 未收录的活动商店（如 2026-12-16 开启的复刻
     * {@code shop_act47sre}）按 {@code activity_table.basicInfo[actId].templateShopId} 动态合成
     * 合法空商店结构（{@code shopGroup:{}}），避免客户端点进复刻活动商店报错。
     *
     * <p>字段形状照 {@code templateShop.json} 里同类 SHOP_RARITY_GROUP 商店：
     * shopId / shopName / type / price / iconColorCodes / buttonColorCodes /
     * startTime / endTime / allPriceDict / shopGroup。代币取 {@code activityItems[actId][0]}。
     */
    static JSONObject synthesizeFallbackShop(String shopId) {
        if (shopId == null || !shopId.startsWith("shop_")) {
            return null;
        }
        JSONObject cached = FALLBACK_SHOPS.get(shopId);
        if (cached != null) {
            return cached;
        }
        JSONObject table = activity.activityTable();
        JSONObject basic = table == null ? null : table.getJSONObject("basicInfo");
        if (basic == null) {
            return null;
        }
        String actId = null;
        JSONObject info = null;
        for (String key : basic.keySet()) {
            JSONObject one = basic.getJSONObject(key);
            if (one != null && shopId.equals(one.getString("templateShopId"))) {
                actId = key;
                info = one;
                break;
            }
        }
        if (info == null) {
            // 有些活动的 templateShopId 缺字段：退回「shop_<actId>」命名约定
            actId = shopId.substring("shop_".length());
            info = basic.getJSONObject(actId);
        }
        if (info == null) {
            return null;
        }
        JSONObject shop = new JSONObject(true);
        shop.put("shopId", shopId);
        shop.put("shopName", info.getString("name"));
        shop.put("type", "SHOP_RARITY_GROUP");
        JSONObject price = new JSONObject(true);
        JSONArray tokens = table.getJSONObject("activityItems") == null ? null
                : table.getJSONObject("activityItems").getJSONArray(actId);
        String tokenId = tokens == null || tokens.isEmpty() ? null : tokens.getString(0);
        price.put("id", tokenId);
        price.put("count", 1);
        price.put("type", "ACTIVITY_ITEM");
        shop.put("price", price);
        shop.put("iconColorCodes", "beba5b");
        shop.put("buttonColorCodes", "beba5b");
        long start = info.getLongValue("startTime");
        long end = info.getLongValue("endTime");
        shop.put("startTime", start);
        shop.put("endTime", end);
        JSONArray allPriceDict = new JSONArray();
        JSONObject one = new JSONObject(true);
        one.put("startTime", start);
        one.put("maxPrice", 0);
        allPriceDict.add(one);
        shop.put("allPriceDict", allPriceDict);
        shop.put("shopGroup", new JSONObject(true));
        FALLBACK_SHOPS.put(shopId, shop);
        LOGGER.info("[templateShop] templateShop.json 未收录 {}，按 activity_table 合成空商店", shopId);
        return shop;
    }

    /** 商店商品列表：{shopId} → {data, nextSyncTime, playerDataDelta} */
    @PostMapping(value = {"/getGoodList"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getGoodList(@RequestHeader(value = "secret", required = false) String secret,
            @RequestBody JSONObject requestBody,
            HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String shopId = requestBody == null ? null : requestBody.getString("shopId");
        LOGGER.info("[" + clientIp + "] /templateShop/getGoodList shopId=" + shopId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        JSONObject shop = findShopTable(shopId);
        if (shop == null) {
            return error("没有这个商店: " + shopId);
        }
        JSONObject result = new JSONObject(true);
        result.put("data", shop);   // ordered map，直接引用以保留字段顺序
        result.put("nextSyncTime", -1);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    /**
     * 购买：{shopId, goodId, count} → {itemList, playerDataDelta}
     * <p>货币按 {@code templateShop.<shop>.price.type} 分流：
     * <ul>
     *   <li>{@code ACTIVITY_ITEM}：扣 {@code user.activity.<活动类型>.<actId>.coin}（活动商店）</li>
     *   <li>{@code SANDBOX_TOKEN}：扣 {@code user.tshop.<shopId>.coin}（生息演算采购平台 sandbox_1 / sandbox_2；
     *       该字段由 sandboxPerm 的 settleGame 写入，官方无 buyGood 抓包，按 ACTIVITY_ITEM 类比）</li>
     *   <li>其它：兜底扣 {@code user.inventory[price.id]}</li>
     * </ul>
     * 购买次数记 {@code user.tshop.<shopId>.info[]}（{id, count}）。
     */
    @PostMapping(value = {"/buyGood"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject buyGood(@RequestHeader(value = "secret", required = false) String secret,
            @RequestBody JSONObject requestBody,
            HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String shopId = requestBody == null ? null : requestBody.getString("shopId");
        String goodId = requestBody == null ? null : requestBody.getString("goodId");
        // rawCount <= 0 是非法数量：原先 Math.max(1, count) 把负数/0 悄悄改成 1，
        // 客户端因此可以拿负数试探经济校验（需显式拦截）
        int rawCount = requestBody == null ? 1 : requestBody.getIntValue("count");
        if (rawCount <= 0) {
            LOGGER.info("[templateShop] 拒绝非法购买数量 count=" + rawCount + " shopId=" + shopId
                    + " goodId=" + goodId);
            return error("非法购买数量: " + rawCount + "（count 必须 >= 1）");
        }
        int wantCount = rawCount;
        LOGGER.info("[" + clientIp + "] /templateShop/buyGood shopId=" + shopId + " goodId=" + goodId + " count=" + wantCount);

        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        // 写接口统一账号级锁 + 锁内重读存档（accounts 查询在锁内）
        long lockUid = userDao.queryUidBySecret(secret);
        synchronized (ArknightsApplication.userLock(lockUid > 0 ? Long.valueOf(lockUid) : null)) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            return error("无法查询到此账户");
        }
        Account account = accounts.get(0);
        JSONObject user = com.alibaba.fastjson.JSON.parseObject(account.getUser());

        JSONObject shop = findShopTable(shopId);
        if (shop == null) {
            return error("没有这个商店: " + shopId);
        }
        JSONObject good = findGood(shop, goodId);
        if (good == null) {
            return error("商店里没有这件商品: " + goodId);
        }
        if ("PROGRESS".equals(good.getString("goodType"))) {
            return error("进度奖励不能直接购买: " + goodId);
        }
        JSONObject item = good.getJSONObject("item");
        if (item == null) {
            return error("商品没有配置物品: " + goodId);
        }

        JSONObject tshopNode = ensureTshop(user, shopId);
        String currencyId = shop.getJSONObject("price") == null ? null : shop.getJSONObject("price").getString("id");
        String currencyType = shop.getJSONObject("price") == null ? null : shop.getJSONObject("price").getString("type");
        int unitPrice = good.getIntValue("price");
        long totalCostL = (long) unitPrice * Math.max(1, wantCount);
        if (totalCostL < 0 || totalCostL > Integer.MAX_VALUE) {
            return error("总价溢出: 单价 " + unitPrice + " × " + wantCount);
        }
        int totalCost = (int) totalCostL;
        int avail = good.getIntValue("availCount");
        int bought = purchasedCount(tshopNode, goodId);
        if (avail >= 0 && bought + wantCount > avail) {
            return error("超出限购数量: " + goodId + "（已买 " + bought + " / 限 " + avail + "）");
        }

        // ── 前置组校验（templateShop.<shop>.shopGroup.<group>.preGroup）──
        // 前置组必须已售罄（组内每件商品都买满 availCount）才允许购买本组商品
        String preGroup = preGroupOf(shop, goodId);
        if (preGroup != null && !preGroupSoldOut(shop, tshopNode, preGroup)) {
            LOGGER.info("[templateShop] 拒绝 {}：前置组 {} 未售罄", goodId, preGroup);
            return error("前置组未售罄，暂不可购买: " + preGroup);
        }

        // ── 扣货币 ──
        String[] actRef = null;
        JSONObject actState = null;
        if ("ACTIVITY_ITEM".equals(currencyType) && currencyId != null) {
            actRef = resolveActivityOfItem(currencyId);
            if (actRef == null) {
                return error("找不到代币对应的活动: " + currencyId);
            }
            actState = ensureActivityState(user, actRef[0], actRef[1]);
            int coin = actState.getIntValue("coin");
            if (coin < totalCost) {
                return error("代币不足：需要 " + totalCost + "，当前 " + coin);
            }
            actState.put("coin", coin - totalCost);
        } else if ("SANDBOX_TOKEN".equals(currencyType)) {
            // 生息演算模板商店（sandbox_1 / sandbox_2，采购平台）：
            // 代币不在 activity/inventory，而在 user.tshop.<shopId>.coin
            // （官方 settleGame 的 modified.tshop.sandbox_2.coin 即写这里）。
            // 官方抓包没有 sandbox_2 的 buyGood，扣款/限购/记录按 ACTIVITY_ITEM 分支类比（UNKNOWN）。
            int coin = tshopNode.getIntValue("coin");
            if (coin < totalCost) {
                return error("生息演算代币不足：需要 " + totalCost + "，当前 " + coin);
            }
            tshopNode.put("coin", coin - totalCost);
        } else if (currencyId != null) {
            JSONObject inventory = user.getJSONObject("inventory");
            int have = inventory == null ? 0 : inventory.getIntValue(currencyId);
            if (have < totalCost) {
                return error("货币不足：需要 " + totalCost + "，当前 " + have);
            }
            inventory.put(currencyId, have - totalCost);
        }

        // ── 发物品 ──
        JSONObject snap = snapshot(user);
        JSONArray itemList = new JSONArray();
        long grantCountL = (long) item.getIntValue("count") * wantCount;
        if (grantCountL > Integer.MAX_VALUE) {
            return error("发放数量溢出: " + item.getString("id") + " x" + grantCountL);
        }
        int grantCount = (int) grantCountL;
        String itemType = item.getString("type");
        String itemId = item.getString("id");
        if ("CHAR_SKIN".equals(itemType)) {
            // 时装：handleUserDataChange 不认识这个类型，直接写 user.skin
            grantSkin(user, itemId);
        } else if ("FURN".equals(itemType)) {
            // 家具同理，直接写 building.furniture + solution.furnitureTs
            grantFurniture(user, itemId, grantCount);
        } else {
            // 老存档兜底：HOME_BACKGROUND / PLAYER_AVATAR 的落库父节点（background.bgs / avatar.avatar_icon）
            // 若缺失，processArray.handleUserDataChange(T=9) 会 NPE；sandbox_2 的 1/25 号商品就是这两类。
            ensureItemContainers(user, itemType);
            JSONObject grant = new JSONObject(true);
            grant.put("id", itemId);
            grant.put("type", itemType);
            grant.put("count", grantCount);
            com.hypergryph.arknights.core.work.processArray
                    .handleUserDataChange(grant, user, account.getUid(), 0, itemList);
        }
        // itemList 由我们回显（handleUserDataChange 只在干员时写 itemsOut）
        JSONObject echoed = new JSONObject(true);
        echoed.put("type", itemType);
        echoed.put("id", itemId);
        echoed.put("count", grantCount);
        itemList.clear();
        itemList.add(echoed);

        // ── 记录购买 + 代币余额 ──
        bumpPurchased(tshopNode, goodId, wantCount);
        if (actState != null) {
            // 活动代币：tshop.<shop>.coin 与 activity.<类型>.<actId>.coin 同步（官方 buyGood 实测）
            tshopNode.put("coin", actState.getIntValue("coin"));
        } else if (!"SANDBOX_TOKEN".equals(currencyType)) {
            // inventory 货币：tshop.<shop>.coin 跟着 inventory 余额走
            tshopNode.put("coin", currencyId == null ? 0 : user.getJSONObject("inventory").getIntValue(currencyId));
        }
        // SANDBOX_TOKEN：coin 已在扣款时写入 tshopNode（settleGame 写入的同一字段），这里不再覆盖
        if (tshopNode.getJSONObject("progressInfo") == null) {
            tshopNode.put("progressInfo", new JSONObject(true));
        }

        // ── 组装 delta ──
        JSONObject modified = new JSONObject(true);
        if (actRef != null) {
            // 官方 ACTIVITY_ITEM 的 buyGood 会回 activity.<类型>.<actId>.coin；
            // SANDBOX_TOKEN（sandbox_1/2）没有 activity 节点，官方抓包形状未知，不回空 activity。
            modified.put("activity", activityDelta(user, actRef));
        }
        JSONObject tshopMod = new JSONObject(true);
        tshopMod.put(shopId, tshopNode);
        modified.put("tshop", tshopMod);
        mergeGranted(modified, snap, user);
        JSONArray pmShop = com.hypergryph.arknights.core.function.MedalHelper
                .syncAndPutDelta(user, modified, null);
        userDao.setUserData(account.getUid(), user);

        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("itemList", itemList);
        result.put("playerDataDelta", delta);
        if (pmShop != null && !pmShop.isEmpty()) {
            result.put("pushMessage", pmShop);
        }
        LOGGER.info("[templateShop] 购买 " + goodId + " x" + wantCount + " 花费 " + totalCost
                + " " + currencyId + "，余额 " + tshopNode.getIntValue("coin"));
        return result;
        } // synchronized (ArknightsApplication.userLock(uid))
    }

    // ───────────────────────── 辅助 ─────────────────────────

    /** 商品所属 group 的 preGroup（没有则 null） */
    private static String preGroupOf(JSONObject shop, String goodId) {
        JSONObject groups = shop == null ? null : shop.getJSONObject("shopGroup");
        if (groups == null || goodId == null) {
            return null;
        }
        for (String gid : groups.keySet()) {
            JSONObject g = groups.getJSONObject(gid);
            if (g == null) {
                continue;
            }
            JSONObject goods = g.getJSONObject("shopGood");
            if (goods != null && goods.containsKey(goodId)) {
                String pre = g.getString("preGroup");
                return pre == null || pre.isEmpty() ? null : pre;
            }
        }
        return null;
    }

    /**
     * 前置组是否已售罄：组内每件非进度商品都已买满 {@code availCount}。
     * {@code availCount < 0} 表示无限量，永远不算售罄。
     */
    private static boolean preGroupSoldOut(JSONObject shop, JSONObject tshopNode, String groupId) {
        JSONObject groups = shop == null ? null : shop.getJSONObject("shopGroup");
        JSONObject g = groups == null ? null : groups.getJSONObject(groupId);
        JSONObject goods = g == null ? null : g.getJSONObject("shopGood");
        if (goods == null || goods.isEmpty()) {
            return false;
        }
        for (String gid : goods.keySet()) {
            JSONObject it = goods.getJSONObject(gid);
            if (it == null || "PROGRESS".equals(it.getString("goodType"))) {
                continue;
            }
            int availCount = it.getIntValue("availCount");
            if (availCount < 0) {
                return false;
            }
            if (purchasedCount(tshopNode, gid) < availCount) {
                return false;
            }
        }
        return true;
    }

    private static JSONObject error(String msg) {
        JSONObject bad = new JSONObject(true);
        bad.put("result", 1);
        bad.put("error", msg);
        return bad;
    }

    /** 在 shopGroup.*.shopGood 里找商品 */
    private static JSONObject findGood(JSONObject shop, String goodId) {
        JSONObject groups = shop.getJSONObject("shopGroup");
        if (groups == null || goodId == null) {
            return null;
        }
        for (String g : groups.keySet()) {
            JSONObject group = groups.getJSONObject(g);
            JSONObject goodList = group == null ? null : group.getJSONObject("shopGood");
            if (goodList != null && goodList.getJSONObject(goodId) != null) {
                return goodList.getJSONObject(goodId);
            }
        }
        return null;
    }

    /** user.tshop.&lt;shopId&gt;（没有就建） */
    private static JSONObject ensureTshop(JSONObject user, String shopId) {
        JSONObject tshop = user.getJSONObject("tshop");
        if (tshop == null) {
            tshop = new JSONObject(true);
            user.put("tshop", tshop);
        }
        JSONObject node = tshop.getJSONObject(shopId);
        if (node == null) {
            node = new JSONObject(true);
            node.put("coin", 0);
            node.put("info", new JSONArray());
            node.put("progressInfo", new JSONObject(true));
            tshop.put(shopId, node);
        }
        if (node.getJSONArray("info") == null) {
            node.put("info", new JSONArray());
        }
        return node;
    }

    private static int purchasedCount(JSONObject tshopNode, String goodId) {
        JSONArray info = tshopNode.getJSONArray("info");
        if (info == null) {
            return 0;
        }
        for (int i = 0; i < info.size(); i++) {
            JSONObject one = info.getJSONObject(i);
            if (one != null && goodId.equals(one.getString("id"))) {
                return one.getIntValue("count");
            }
        }
        return 0;
    }

    private static void bumpPurchased(JSONObject tshopNode, String goodId, int count) {
        JSONArray info = tshopNode.getJSONArray("info");
        for (int i = 0; i < info.size(); i++) {
            JSONObject one = info.getJSONObject(i);
            if (one != null && goodId.equals(one.getString("id"))) {
                one.put("count", one.getIntValue("count") + count);
                return;
            }
        }
        JSONObject one = new JSONObject(true);
        one.put("id", goodId);
        one.put("count", count);
        info.add(one);
    }

    /** itemId → {活动类型, 活动id}（activity_table.basicInfo 前缀匹配） */
    private static String[] resolveActivityOfItem(String itemId) {
        if (itemId == null) {
            return null;
        }
        JSONObject basic = activity.activityTable() == null ? null
                : activity.activityTable().getJSONObject("basicInfo");
        if (basic == null) {
            return null;
        }
        String best = null;
        for (String k : basic.keySet()) {
            if (itemId.equals(k) || itemId.startsWith(k + "_")) {
                if (best == null || k.length() > best.length()) {
                    best = k;
                }
            }
        }
        if (best == null) {
            return null;
        }
        JSONObject info = basic.getJSONObject(best);
        String type = info == null ? null : info.getString("type");
        return type == null ? null : new String[]{type, best};
    }

    private static JSONObject ensureActivityState(JSONObject user, String type, String actId) {
        JSONObject activityNode = user.getJSONObject("activity");
        if (activityNode == null) {
            activityNode = new JSONObject(true);
            user.put("activity", activityNode);
        }
        JSONObject group = activityNode.getJSONObject(type);
        if (group == null) {
            group = new JSONObject(true);
            activityNode.put(type, group);
        }
        JSONObject st = group.getJSONObject(actId);
        if (st == null) {
            st = new JSONObject(true);
            st.put("coin", 0);
            group.put(actId, st);
        }
        return st;
    }

    /** {类型:{actId:{coin}}}，actRef 为 null 时返回空对象 */
    private static JSONObject activityDelta(JSONObject user, String[] actRef) {
        JSONObject out = new JSONObject(true);
        if (actRef == null) {
            return out;
        }
        JSONObject st = ensureActivityState(user, actRef[0], actRef[1]);
        JSONObject state = new JSONObject(true);
        state.put("coin", st.getIntValue("coin"));
        JSONObject group = new JSONObject(true);
        group.put(actRef[1], state);
        out.put(actRef[0], group);
        return out;
    }

    /**
     * 某些物品类型经 {@code processArray.handleUserDataChange} 落库前要求父节点存在：
     * <ul>
     *   <li>{@code HOME_BACKGROUND} → {@code user.background.bgs[bgId] = {unlock: ts}}</li>
     *   <li>{@code PLAYER_AVATAR} → {@code user.avatar.avatar_icon[iconId] = {ts, src:"other"}}</li>
     * </ul>
     * 暗号：sandbox_2 采购平台的 1 号（再启，HOME_BACKGROUND）与 25 号（“不变生息”，PLAYER_AVATAR）。
     * 老存档缺父节点时补建，避免 handleUserDataChange 里 NPE。
     */
    private static void ensureItemContainers(JSONObject user, String itemType) {
        if ("HOME_BACKGROUND".equals(itemType)) {
            JSONObject bg = user.getJSONObject("background");
            if (bg == null) {
                bg = new JSONObject(true);
                user.put("background", bg);
            }
            if (bg.getJSONObject("bgs") == null) {
                bg.put("bgs", new JSONObject(true));
            }
        } else if ("PLAYER_AVATAR".equals(itemType)) {
            JSONObject avatar = user.getJSONObject("avatar");
            if (avatar == null) {
                avatar = new JSONObject(true);
                user.put("avatar", avatar);
            }
            if (avatar.getJSONObject("avatar_icon") == null) {
                avatar.put("avatar_icon", new JSONObject(true));
            }
        }
    }

    /** 家具入账：building.furniture[furniId] + solution.furnitureTs[furniId] */
    private static void grantFurniture(JSONObject user, String furniId, int count) {
        JSONObject building = user.getJSONObject("building");
        if (building == null) {
            building = new JSONObject(true);
            user.put("building", building);
        }
        JSONObject furniture = building.getJSONObject("furniture");
        if (furniture == null) {
            furniture = new JSONObject(true);
            building.put("furniture", furniture);
        }
        JSONObject one = furniture.getJSONObject(furniId);
        if (one == null) {
            one = new JSONObject(true);
            one.put("count", count);
            one.put("inUse", 0);
            furniture.put(furniId, one);
        } else {
            one.put("count", one.getIntValue("count") + count);
        }
        JSONObject solution = building.getJSONObject("solution");
        if (solution == null) {
            solution = new JSONObject(true);
            building.put("solution", solution);
        }
        JSONObject furnitureTs = solution.getJSONObject("furnitureTs");
        if (furnitureTs == null) {
            furnitureTs = new JSONObject(true);
            solution.put("furnitureTs", furnitureTs);
        }
        furnitureTs.put(furniId, ArknightsApplication.getTimestamp());
    }

    /** 时装入账：user.skin.characterSkins[skinId] = 1 + skinTs */
    private static void grantSkin(JSONObject user, String skinId) {
        JSONObject skin = user.getJSONObject("skin");
        if (skin == null) {
            skin = new JSONObject(true);
            user.put("skin", skin);
        }
        JSONObject charSkins = skin.getJSONObject("characterSkins");
        if (charSkins == null) {
            charSkins = new JSONObject(true);
            skin.put("characterSkins", charSkins);
        }
        JSONObject skinTs = skin.getJSONObject("skinTs");
        if (skinTs == null) {
            skinTs = new JSONObject(true);
            skin.put("skinTs", skinTs);
        }
        charSkins.put(skinId, 1);
        skinTs.put(skinId, ArknightsApplication.getTimestamp());
    }

    /** status/inventory/building.chars/troop.chars/dexNav.character 快照 */
    private static JSONObject snapshot(JSONObject user) {
        JSONObject snap = new JSONObject(true);
        for (String node : new String[]{"status", "inventory", "consumable"}) {
            JSONObject v = user.getJSONObject(node);
            snap.put(node, v == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(v.toJSONString()));
        }
        JSONObject building = user.getJSONObject("building");
        JSONObject bChars = building == null ? null : building.getJSONObject("chars");
        snap.put("buildingChars", bChars == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(bChars.toJSONString()));
        JSONObject troop = user.getJSONObject("troop");
        JSONObject tChars = troop == null ? null : troop.getJSONObject("chars");
        snap.put("troopChars", tChars == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(tChars.toJSONString()));
        JSONObject furniture = building == null ? null : building.getJSONObject("furniture");
        snap.put("furniture", furniture == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(furniture.toJSONString()));
        JSONObject skin = user.getJSONObject("skin");
        JSONObject charSkins = skin == null ? null : skin.getJSONObject("characterSkins");
        snap.put("characterSkins", charSkins == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(charSkins.toJSONString()));
        // sandbox_2 的 HOME_BACKGROUND / PLAYER_AVATAR 经 T=9 落 background.bgs / avatar.avatar_icon
        JSONObject background = user.getJSONObject("background");
        JSONObject bgs = background == null ? null : background.getJSONObject("bgs");
        snap.put("backgroundBgs", bgs == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(bgs.toJSONString()));
        JSONObject avatar = user.getJSONObject("avatar");
        JSONObject avatarIcon = avatar == null ? null : avatar.getJSONObject("avatar_icon");
        snap.put("avatarIcon", avatarIcon == null ? new JSONObject(true) : com.alibaba.fastjson.JSON.parseObject(avatarIcon.toJSONString()));
        return snap;
    }

    /** 把本次发放引起的变化并进 modified */
    private static void mergeGranted(JSONObject modified, JSONObject snap, JSONObject user) {
        JSONObject statusBefore = snap.getJSONObject("status");
        JSONObject statusAfter = user.getJSONObject("status");
        if (statusBefore != null && statusAfter != null) {
            JSONObject status = new JSONObject(true);
            for (String k : statusAfter.keySet()) {
                Object a = statusAfter.get(k);
                Object b = statusBefore.get(k);
                if (a instanceof Number && b instanceof Number
                        && ((Number) a).longValue() != ((Number) b).longValue()) {
                    status.put(k, a);
                }
            }
            if (!status.isEmpty()) {
                modified.put("status", status);
            }
        }
        JSONObject invBefore = snap.getJSONObject("inventory");
        JSONObject invAfter = user.getJSONObject("inventory");
        if (invBefore != null && invAfter != null) {
            JSONObject inv = new JSONObject(true);
            for (String k : invAfter.keySet()) {
                Object a = invAfter.get(k);
                Object b = invBefore.get(k);
                if (a instanceof Number && b instanceof Number
                        && ((Number) a).longValue() != ((Number) b).longValue()) {
                    inv.put(k, a);
                }
            }
            if (!inv.isEmpty()) {
                modified.put("inventory", inv);
            }
        }
        JSONObject building = user.getJSONObject("building");
        JSONObject bAfter = building == null ? null : building.getJSONObject("chars");
        if (bAfter != null) {
            JSONObject bBefore = snap.getJSONObject("buildingChars");
            JSONObject chars = new JSONObject(true);
            for (String k : bAfter.keySet()) {
                if (bBefore == null || !bBefore.containsKey(k)) {
                    chars.put(k, bAfter.getJSONObject(k));
                }
            }
            if (!chars.isEmpty()) {
                JSONObject b = new JSONObject(true);
                b.put("chars", chars);
                modified.put("building", b);
            }
        }
        JSONObject troop = user.getJSONObject("troop");
        JSONObject tAfter = troop == null ? null : troop.getJSONObject("chars");
        if (tAfter != null) {
            JSONObject tBefore = snap.getJSONObject("troopChars");
            JSONObject chars = new JSONObject(true);
            for (String k : tAfter.keySet()) {
                if (tBefore == null || !tBefore.containsKey(k)) {
                    chars.put(k, tAfter.getJSONObject(k));
                }
            }
            if (!chars.isEmpty()) {
                JSONObject t = new JSONObject(true);
                t.put("chars", chars);
                modified.put("troop", t);
            }
        }
        // 家具：只回本次变化的条目（别把整个家具表塞回去）
        if (building != null) {
            JSONObject furniture = building.getJSONObject("furniture");
            JSONObject furBefore = snap.getJSONObject("furniture");
            if (furniture != null) {
                JSONObject furMod = new JSONObject(true);
                for (String k : furniture.keySet()) {
                    Object a = furniture.get(k);
                    Object b = furBefore == null ? null : furBefore.get(k);
                    if (b == null || !String.valueOf(a).equals(String.valueOf(b))) {
                        furMod.put(k, a);
                    }
                }
                if (!furMod.isEmpty()) {
                    JSONObject modBuilding = modified.getJSONObject("building");
                    if (modBuilding == null) {
                        modBuilding = new JSONObject(true);
                        modified.put("building", modBuilding);
                    }
                    modBuilding.put("furniture", furMod);
                    JSONObject solution = building.getJSONObject("solution");
                    JSONObject furTs = solution == null ? null : solution.getJSONObject("furnitureTs");
                    if (furTs != null) {
                        JSONObject tsMod = new JSONObject(true);
                        for (String k : furMod.keySet()) {
                            if (furTs.containsKey(k)) {
                                tsMod.put(k, furTs.get(k));
                            }
                        }
                        if (!tsMod.isEmpty()) {
                            JSONObject sol = new JSONObject(true);
                            sol.put("furnitureTs", tsMod);
                            modBuilding.put("solution", sol);
                        }
                    }
                }
            }
        }
        // 背景：只回本次新增/变化的 bgs 条目（sandbox_2_1 = bg_sandboxv3_1）
        JSONObject background = user.getJSONObject("background");
        JSONObject bgsAfter = background == null ? null : background.getJSONObject("bgs");
        JSONObject bgsBefore = snap.getJSONObject("backgroundBgs");
        if (bgsAfter != null) {
            JSONObject bgsMod = new JSONObject(true);
            for (String k : bgsAfter.keySet()) {
                Object a = bgsAfter.get(k);
                Object b = bgsBefore == null ? null : bgsBefore.get(k);
                if (b == null || !String.valueOf(a).equals(String.valueOf(b))) {
                    bgsMod.put(k, a);
                }
            }
            if (!bgsMod.isEmpty()) {
                JSONObject bgMod = new JSONObject(true);
                bgMod.put("bgs", bgsMod);
                modified.put("background", bgMod);
            }
        }
        // 头像图标：只回本次新增/变化的 avatar_icon 条目（sandbox_2_25 = avatar_activity_XB2_1）
        JSONObject avatar = user.getJSONObject("avatar");
        JSONObject iconsAfter = avatar == null ? null : avatar.getJSONObject("avatar_icon");
        JSONObject iconsBefore = snap.getJSONObject("avatarIcon");
        if (iconsAfter != null) {
            JSONObject iconsMod = new JSONObject(true);
            for (String k : iconsAfter.keySet()) {
                Object a = iconsAfter.get(k);
                Object b = iconsBefore == null ? null : iconsBefore.get(k);
                if (b == null || !String.valueOf(a).equals(String.valueOf(b))) {
                    iconsMod.put(k, a);
                }
            }
            if (!iconsMod.isEmpty()) {
                JSONObject avMod = new JSONObject(true);
                avMod.put("avatar_icon", iconsMod);
                modified.put("avatar", avMod);
            }
        }
        // 时装
        JSONObject skin = user.getJSONObject("skin");
        JSONObject charSkins = skin == null ? null : skin.getJSONObject("characterSkins");
        JSONObject beforeSkins = snap.getJSONObject("characterSkins");
        if (charSkins != null) {
            JSONObject skinMod = new JSONObject(true);
            JSONObject tsMod = new JSONObject(true);
            JSONObject skinTs = skin.getJSONObject("skinTs");
            for (String k : charSkins.keySet()) {
                if (beforeSkins == null || !beforeSkins.containsKey(k)) {
                    skinMod.put(k, charSkins.get(k));
                    if (skinTs != null && skinTs.containsKey(k)) {
                        tsMod.put(k, skinTs.get(k));
                    }
                }
            }
            if (!skinMod.isEmpty()) {
                JSONObject s = new JSONObject(true);
                s.put("characterSkins", skinMod);
                if (!tsMod.isEmpty()) {
                    s.put("skinTs", tsMod);
                }
                modified.put("skin", s);
            }
        }
    }
}
