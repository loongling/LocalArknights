package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/user"})
public class useItem {

    private static final Logger LOGGER = LogManager.getLogger();

    private static final Pattern AP_SUPPLY = Pattern.compile("ap_supply(?:_lt)?_(\\d+)");

    @PostMapping(
            value = {"/useItem"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject useItemApi(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody JSONObject JsonBody,
                                 HttpServletResponse response,
                                 HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[" + "/" + clientIp + "] /user/useItem");

        String itemId = JsonBody.getString("itemId");
        String instId = JsonBody.getString("instId");
        int cnt = JsonBody.getIntValue("cnt");
        if (cnt <= 0) {
            cnt = 1;
        }

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Long uid = ((Account) Accounts.get(0)).getUid();
        if (((Account) Accounts.get(0)).getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }

        // old6/01 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : (Account) Accounts.get(0);
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());
            JSONObject applied = applyUseItem(UserSyncData, itemId, instId, cnt);
            if (applied.getString("error") != null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", applied.getString("error"));
                return bad;
            }
            userDao.setUserData(uid, UserSyncData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", applied.getJSONObject("modified"));
            JSONObject deleted = new JSONObject(true);
            JSONArray deletedInstIds = applied.getJSONArray("deleted");
            if (deletedInstIds != null && !deletedInstIds.isEmpty()) {
                deleted.put("consumable", deletedInstIds);
            }
            playerDataDelta.put("deleted", deleted);

            JSONObject result = new JSONObject(true);
            result.put("items", applied.getJSONArray("items"));
            // 客户端对「使用道具开箱」按 itemGet 取获得列表（与 depot/shop 的券接口同名同形）
            result.put("itemGet", applied.getJSONArray("items"));
            result.put("playerDataDelta", playerDataDelta);
            if (applied.getJSONArray("items").isEmpty()) {
                LOGGER.info("[useItem] " + itemId + " ×" + cnt + "（本地还没实现该道具效果，只扣数量）");
            }
            return result;
        }
    }

    /**
     * 官服实际调用的是复数端点（抓包 2026-11-06 12:55 客户端连打两次 404）：
     *   POST /user/useItems {"items":[{"instId":14,"itemId":"ap_supply_lt_120","cnt":1}]}
     *   → {"items":[{"type":"AP_GAMEPLAY","id":"AP_GAMEPLAY","count":120}],
     *      "playerDataDelta":{"modified":{"consumable":{...},"status":{...}},"deleted":{}}}
     * 这里按数组逐个调用 applyUseItem，再把 modified / items 合并。
     */
    @PostMapping(
            value = {"/useItems"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject useItemsApi(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody JSONObject JsonBody,
                                  HttpServletResponse response,
                                  HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[" + "/" + clientIp + "] /user/useItems body="
                + (JsonBody == null ? "{}" : JsonBody.toJSONString()));

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Long uid = ((Account) Accounts.get(0)).getUid();
        // old6/01 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : (Account) Accounts.get(0);
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());

            JSONArray list = JsonBody == null ? null : JsonBody.getJSONArray("items");
            if (list == null || list.isEmpty()) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "items 为空");
                return bad;
            }

            // 先整体预校验（只读），任一项无效就整批拒绝，不做部分扣除。
            // 同一批次里相同 (itemId, instId) 的多条必须先汇总再比库存，
            // 否则「库存 1 却传两条 cnt:1」能绕过校验并在扣减阶段越界（old5/03）。
            long nowTs = ArknightsApplication.getTimestamp();
            java.util.Map<String, Integer> batched = new java.util.LinkedHashMap<>();
            for (int i = 0; i < list.size(); i++) {
                JSONObject one = list.getJSONObject(i);
                if (one == null) {
                    continue;
                }
                String key = one.getString("itemId") + "#" + one.getString("instId");
                batched.merge(key, Math.max(0, one.getIntValue("cnt")), Integer::sum);
            }
            for (java.util.Map.Entry<String, Integer> en : batched.entrySet()) {
                String key = en.getKey();
                int at = key.indexOf('#');
                String err = validateUse(UserSyncData, key.substring(0, at),
                        key.substring(at + 1), en.getValue(), nowTs);
                if (err != null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", err);
                    LOGGER.info("[useItems] 预校验失败，整批不扣: {}", err);
                    return bad;
                }
            }

            JSONArray outItems = new JSONArray();
            JSONObject mergedNodes = new JSONObject(true);
            for (int i = 0; i < list.size(); i++) {
                JSONObject one = list.getJSONObject(i);
                String itemId = one.getString("itemId");
                String instId = one.getString("instId");
                int cnt = one.getIntValue("cnt");
                JSONObject applied = applyUseItem(UserSyncData, itemId, instId, cnt);
                if (applied.getString("error") != null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", applied.getString("error"));
                    return bad;
                }
                JSONArray got = applied.getJSONArray("items");
                if (got != null) {
                    for (int k = 0; k < got.size(); k++) {
                        outItems.add(got.getJSONObject(k));
                    }
                }
                // 按节点名归并增量：理智药只改 consumable/status，礼包可能改 inventory/skin/building…
                // 原实现只挑 consumable/status，礼包内容物的增量会被整批丢掉。
                JSONObject mod = applied.getJSONObject("modified");
                if (mod != null) {
                    for (String node : mod.keySet()) {
                        JSONObject nodeDelta = mod.getJSONObject(node);
                        if (nodeDelta == null || nodeDelta.isEmpty()) {
                            continue;
                        }
                        JSONObject acc = mergedNodes.getJSONObject(node);
                        if (acc == null) {
                            acc = new JSONObject(true);
                            mergedNodes.put(node, acc);
                        }
                        acc.putAll(nodeDelta);
                    }
                }
            }
            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            for (String node : mergedNodes.keySet()) {
                JSONObject acc = mergedNodes.getJSONObject(node);
                if (acc != null && !acc.isEmpty()) {
                    modified.put(node, acc);
                }
            }
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject());

            JSONObject result = new JSONObject(true);
            result.put("items", outItems);
            result.put("playerDataDelta", playerDataDelta);
            LOGGER.info("[useItems] 使用 {} 种道具，产出 {} 项", list.size(), outItems.size());
            return result;
        }
    }


    /** item_table.json 的 apSupplies（懒加载缓存） */
    private static volatile JSONObject apSuppliesCache = null;

    static JSONObject apSuppliesOf() {
        JSONObject cached = apSuppliesCache;
        if (cached != null) {
            return cached;
        }
        JSONObject supplies = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/item_table.json";
            JSONObject table = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject ap = table == null ? null : table.getJSONObject("apSupplies");
            if (ap != null) {
                supplies = ap;
            }
        } catch (Exception e) {
            LOGGER.warn("[useItem] 读取 apSupplies 失败: {}", e.toString());
        }
        apSuppliesCache = supplies;
        return supplies;
    }

    /**
     * item_table.json 的 {@code itemPackInfos}（礼包 id → {@code {packId, content:[{id,type,count}]}}，懒加载缓存）。
     *
     * <p>注意 {@code ArknightsApplication.itemTable} 只装了 {@code items} 节点，礼包内容在整张表的
     * <b>顶层</b> {@code itemPackInfos}，所以这里和 {@link #apSuppliesOf()} 一样单独懒加载整张表。
     */
    private static volatile JSONObject itemPackInfosCache = null;

    static JSONObject itemPackInfosOf() {
        JSONObject cached = itemPackInfosCache;
        if (cached != null) {
            return cached;
        }
        JSONObject packs = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/item_table.json";
            JSONObject table = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject infos = table == null ? null : table.getJSONObject("itemPackInfos");
            if (infos != null) {
                packs = infos;
            }
        } catch (Exception e) {
            LOGGER.warn("[useItem] 读取 itemPackInfos 失败: {}", e.toString());
        }
        itemPackInfosCache = packs;
        return packs;
    }

    /**
     * 这件道具是不是 {@code ITEM_PACK} 礼包。
     *
     * <p>优先看 item_table 的 {@code items.<id>.itemType}；item_table 缺失/裁剪时退回礼包表自证
     * （礼包表里有这个 id 就当礼包，否则 {@code /user/useItem} 对礼包永远只能报错）。
     */
    static boolean isItemPack(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return false;
        }
        JSONObject meta = ArknightsApplication.itemTable == null ? null
                : ArknightsApplication.itemTable.getJSONObject(itemId);
        String type = meta == null ? null : meta.getString("itemType");
        if ("ITEM_PACK".equals(type)) {
            return true;
        }
        return type == null && itemPackInfosOf().containsKey(itemId);
    }

    /** 礼包内容物列表（{@code itemPackInfos.<packId>.content}）；不是礼包/表里没有返回 null */
    static JSONArray itemPackContentOf(String itemId) {
        JSONObject pack = itemPackInfosOf().getJSONObject(itemId);
        return pack == null ? null : pack.getJSONArray("content");
    }

    /**
     * 礼包本体持有量。礼包究竟落在 {@code consumable}（带 instId 的实例）还是
     * {@code inventory}（纯整型叠加）取决于发放链路（其它发奖链路按 T=2 落 inventory），两种都认。
     */
    static int itemPackStockOf(JSONObject UserSyncData, String itemId, String instId) {
        int have = 0;
        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        JSONObject stack = consumable == null ? null : consumable.getJSONObject(itemId);
        if (stack != null) {
            JSONObject slot = (instId == null || instId.isEmpty()) ? null : stack.getJSONObject(instId);
            if (slot != null) {
                have = Math.max(have, slot.getIntValue("count"));
            } else {
                for (String key : stack.keySet()) {
                    JSONObject one = stack.getJSONObject(key);
                    if (one != null) {
                        have = Math.max(have, one.getIntValue("count"));
                    }
                }
            }
        }
        JSONObject inventory = UserSyncData.getJSONObject("inventory");
        if (inventory != null) {
            have = Math.max(have, Math.max(0, inventory.getIntValue(itemId)));
        }
        return have;
    }

    /**
     * 礼包内容展开后可能写入的节点（{@code handleUserDataChange} 的落地分支 + 小额兜底）。
     * 用于「操作前后对比算增量」，避免手工枚举每个类型改到哪个字段。
     */
    private static final String[] PACK_DIFF_NODES = {
            "status", "inventory", "consumable", "skin", "building", "gallery",
            "avatar", "background", "homeTheme", "troop", "activity"
    };

    private static java.util.Map<String, String> snapshotNodes(JSONObject userData, String[] nodes) {
        java.util.Map<String, String> snap = new java.util.LinkedHashMap<>();
        for (String node : nodes) {
            JSONObject obj = userData.getJSONObject(node);
            snap.put(node, obj == null ? null : obj.toJSONString());
        }
        return snap;
    }

    /** 与 {@link #snapshotNodes} 对比，返回「变化过的节点 → 当前整节点」增量 */
    private static JSONObject diffNodes(JSONObject userData, java.util.Map<String, String> before) {
        JSONObject modified = new JSONObject(true);
        for (java.util.Map.Entry<String, String> e : before.entrySet()) {
            JSONObject now = userData.getJSONObject(e.getKey());
            String nowText = now == null ? null : now.toJSONString();
            String oldText = e.getValue();
            if (oldText == null ? nowText != null : !oldText.equals(nowText)) {
                if (now != null) {
                    modified.put(e.getKey(), now);
                }
            }
        }
        return modified;
    }

    /** 某种奖励类型会落到哪些节点（对齐 processArray.handleUserDataChange 的分支） */
    private static String[] grantNodesOf(int type) {
        switch (type) {
            case 1:   // GOLD → status.gold
            case 4:   // 资质凭证类 → status.*Shard
            case 6:   // DIAMOND → status.androidDiamond/iosDiamond
            case 10:  // DIAMOND_SHD → status.diamondShard
                return new String[]{"status"};
            case 2:   // MATERIAL / CARD_EXP / ITEM_PACK / ACTIVITY_POTENTIAL → inventory
            case 13:  // EMOTICON_SET
            case 14:  // AUTOCHESS_SKIN
            case 16:  // NAME_CARD_SKIN
                return new String[]{"inventory"};
            case 3:   // 票券：status 字段或 consumable 槽位
                return new String[]{"status", "consumable"};
            case 5:   // 券类消耗品 → consumable
                return new String[]{"consumable"};
            case 8:   // 月卡
                return new String[]{"consumable", "status"};
            case 9:   // 头像/主题/背景
                return new String[]{"avatar", "background", "homeTheme"};
            case 11:  // FURN / UNI_COLLECTION → building.furniture
                return new String[]{"building"};
            case 12:  // CHAR_SKIN
                return new String[]{"skin"};
            case 15:  // STICKER
            case 17:  // MAGAZINE_LEAF
                return new String[]{"gallery"};
            // old6/01 第二批：T=18.. 由 ArknightsApplication.grantSpecialItem 落库，
            // 这里必须把可能变动的节点都列上，否则「节点没变 → 判定没落账 → 兜底再发一次」会双记
            case 18:  // 币类/中坚自选券/寻访券
                return new String[]{"status", "consumable", "inventory"};
            case 19:  // SOCIAL_PT
                return new String[]{"status"};
            case 20:  // AP_GAMEPLAY
            case 21:  // EXP_PLAYER
            case 31:  // AP_ITEM
                return new String[]{"status"};
            case 22:  // RETRO_COIN
                return new String[]{"retro"};
            case 23:  // CRS_SHOP_COIN_V2
                return new String[]{"crisisV2"};
            case 33:  // CRS_SHOP_COIN
                return new String[]{"crisis"};
            case 24:  // LIMITED_BUFF
                return new String[]{"limitedBuff"};
            case 25:  // UNI_COLLECTION → building.furniture
                return new String[]{"building"};
            case 26:  // FAVOR_ADD_ITEM
            case 27:  // ACTIVITY_POTENTIAL
                return new String[]{"troop", "inventory"};
            case 29:  // ACTIVITY_ITEM / ACTIVITY_COIN
                return new String[]{"activity"};
            case 30:  // MEDAL
                return new String[]{"medal"};
            case 32:  // OPEN_SERVER_CREDIT
                return new String[]{"openServerV3", "openServer"};
            case 34:  // AUTOCHESS_MISSION_POINT
                return new String[]{"autochessPerm", "inventory"};
            case 28:  // VOUCHER_* / GIFTPACKAGE_TKT → consumable
                return new String[]{"consumable"};
            default:
                if (type >= 18) {
                    // 未来新增 T 号：默认可疑节点全列（宁可多列，不能漏；漏了会双记）
                    return new String[]{"status", "inventory", "consumable", "building",
                            "medal", "activity", "retro", "crisisV2", "crisis", "troop",
                            "gallery", "skin", "limitedBuff", "autochessPerm", "openServerV3"};
                }
                return new String[0];
        }
    }

    /**
     * 发放一件礼包内容物，并把 {type,id,count} 聚合进 items（同 type+id 合并 count）。
     *
     * <p>内容物类型统一走 {@code processArray.handleUserDataChange}；类型没被
     * {@code checkCheckInItemType} 映射、或映射了但实际没落账（例如 {@code VOUCHER_MGACHA}、
     * {@code ACTIVITY_ITEM}、{@code LINKAGE_TKT_GACHA_10}）时兜底入账，避免「礼包开了但少东西」。
     */
    private static void grantPackEntry(JSONObject userData, String id, String type, int count,
                                       JSONArray itemsOut, java.util.Map<String, JSONObject> aggregated) {
        if (id == null || id.isEmpty() || type == null || count <= 0) {
            return;
        }
        JSONObject grant = new JSONObject(true);
        grant.put("id", id);
        grant.put("type", type);
        grant.put("count", count);
        int t = ArknightsApplication.checkCheckInItemType(type);
        if (t == 7) {
            // 干员：唯一会往 itemsOut 里塞 charGet 的分支，不能重复进 aggregated
            com.hypergryph.arknights.core.work.processArray
                    .handleUserDataChange(grant, userData, 0L, 0, itemsOut);
            return;
        }
        String[] nodes = grantNodesOf(t);
        java.util.Map<String, String> before = snapshotNodes(userData, nodes);
        com.hypergryph.arknights.core.work.processArray.handleUserDataChange(grant, userData, 0L, 0);
        boolean landed = nodes.length > 0 && !diffNodes(userData, before).isEmpty();
        if (!landed) {
            fallbackGrantPackEntry(userData, id, type, count);
        }
        String key = type + "#" + id;
        JSONObject acc = aggregated.get(key);
        if (acc == null) {
            acc = new JSONObject(true);
            acc.put("id", id);
            acc.put("type", type);
            acc.put("count", count);
            aggregated.put(key, acc);
        } else {
            acc.put("count", acc.getIntValue("count") + count);
        }
    }

    /**
     * 兜底入账：礼包内容里存在 {@code checkCheckInItemType} 没覆盖的类型。
     * 票券类按官方券位形状写 {@code consumable.<id>.<inst> = {count,ts:-1}}，其余按材料进 inventory。
     */
    private static void fallbackGrantPackEntry(JSONObject userData, String id, String type, int count) {
        String upper = type == null ? "" : type.trim().toUpperCase(java.util.Locale.ROOT);
        boolean ticketLike = upper.contains("TKT") || upper.startsWith("VOUCHER") || upper.contains("GACHA");
        if (ticketLike) {
            JSONObject consumable = userData.getJSONObject("consumable");
            if (consumable == null) {
                consumable = new JSONObject(true);
                userData.put("consumable", consumable);
            }
            JSONObject bucket = consumable.getJSONObject(id);
            if (bucket == null) {
                bucket = new JSONObject(true);
                consumable.put(id, bucket);
            }
            int max = 0;
            for (String k : bucket.keySet()) {
                try {
                    max = Math.max(max, Integer.parseInt(k));
                } catch (NumberFormatException ignored) {
                    // 非数字键跳过
                }
            }
            JSONObject slot = new JSONObject(true);
            slot.put("count", count);
            slot.put("ts", -1L);
            bucket.put(String.valueOf(max + 1), slot);
            LOGGER.warn("[useItem] 礼包内容类型未映射，按券类兜底入账 consumable: {} ({})", id, type);
            return;
        }
        JSONObject inventory = userData.getJSONObject("inventory");
        if (inventory == null) {
            inventory = new JSONObject(true);
            userData.put("inventory", inventory);
        }
        inventory.put(id, inventory.getIntValue(id) + count);
        LOGGER.warn("[useItem] 礼包内容类型未映射，按材料兜底入账 inventory: {} ({})", id, type);
    }

    /**
     * 开启 {@code ITEM_PACK} 礼包（old5/06-7）。
     *
     * <p>懒加载 {@code itemPackInfos.<packId>.content}，按 {@code cnt} 倍率逐项经
     * {@code processArray.handleUserDataChange} 发放；扣 1×cnt 个礼包本体；
     * 返回 {@code items}（内容物聚合）与各节点增量（含 inventory/consumable）。
     */
    static JSONObject applyItemPack(JSONObject UserSyncData, String itemId, String instId, int cnt) {
        JSONObject out = new JSONObject(true);
        if (cnt <= 0) {
            cnt = 1;
        }
        JSONArray content = itemPackContentOf(itemId);
        if (content == null || content.isEmpty()) {
            out.put("error", "未知礼包内容: " + itemId);
            return out;
        }
        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        JSONObject itemStack = consumable == null ? null : consumable.getJSONObject(itemId);
        // 槽位：instId 优先，对不上/没传时取第一个有余额的槽位（礼包可能是实例也可能是叠加）
        JSONObject slot = (itemStack == null || instId == null || instId.isEmpty())
                ? null : itemStack.getJSONObject(instId);
        if (itemStack != null && (slot == null || slot.getIntValue("count") <= 0)) {
            for (String key : itemStack.keySet()) {
                JSONObject one = itemStack.getJSONObject(key);
                if (one != null && one.getIntValue("count") > 0) {
                    slot = one;
                    break;
                }
            }
        }
        JSONObject inventory = UserSyncData.getJSONObject("inventory");
        int haveConsumable = slot == null ? 0 : Math.max(0, slot.getIntValue("count"));
        int haveInventory = inventory == null ? 0 : Math.max(0, inventory.getIntValue(itemId));
        boolean fromConsumable = haveConsumable >= cnt;
        if (!fromConsumable && haveInventory < cnt) {
            out.put("error", "数量不足: 有 " + Math.max(haveConsumable, haveInventory) + "，要用 " + cnt);
            return out;
        }

        java.util.Map<String, String> before = snapshotNodes(UserSyncData, PACK_DIFF_NODES);
        // 扣本体：优先扣 consumable 实例，其次扣 inventory 叠加数（两种存量链路都支持）
        if (fromConsumable) {
            slot.put("count", haveConsumable - cnt);
        } else {
            if (inventory == null) {
                inventory = new JSONObject(true);
                UserSyncData.put("inventory", inventory);
            }
            inventory.put(itemId, haveInventory - cnt);
        }

        JSONArray items = new JSONArray();
        java.util.Map<String, JSONObject> aggregated = new java.util.LinkedHashMap<>();
        for (int t = 0; t < cnt; t++) {
            for (int i = 0; i < content.size(); i++) {
                JSONObject one = content.getJSONObject(i);
                if (one == null) {
                    continue;
                }
                grantPackEntry(UserSyncData, one.getString("id"), one.getString("type"),
                        one.getIntValue("count"), items, aggregated);
            }
        }
        items.addAll(aggregated.values());

        out.put("items", items);
        out.put("modified", diffNodes(UserSyncData, before));
        out.put("deleted", null);
        return out;
    }

    /**
     * 这件道具能恢复多少理智：以 {@code apSupplies[itemId].ap} 为准，
     * 表里查不到才退回 itemId 里的数字（ap_supply_lt_60 → 60）。非理智药返回 0。
     */
    static int apRestoreOf(String itemId) {
        if (itemId == null) {
            return 0;
        }
        JSONObject def = apSuppliesOf().getJSONObject(itemId);
        if (def != null) {
            return Math.max(0, def.getIntValue("ap"));
        }
        Matcher m = AP_SUPPLY.matcher(itemId);
        if (m.find()) {
            try {
                return Math.max(0, Integer.parseInt(m.group(1)));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /** 该理智药是否限时（apSupplies.hasTs）；表里没有则按 false */
    static boolean apSupplyHasTs(String itemId) {
        JSONObject def = itemId == null ? null : apSuppliesOf().getJSONObject(itemId);
        return def != null && def.getBooleanValue("hasTs");
    }

    /**
     * 槽位是否已过期。
     * 注意 {@code consumable.<id>.<inst>.ts} 存的是**绝对到期时间**（发放时写 now + 14 天），
     * 不是入库时间，所以这里直接比较 {@code now >= ts}；{@code ts <= 0} 表示永不过期。
     */
    static boolean isExpiredSlot(JSONObject slot, long now) {
        if (slot == null) {
            return false;
        }
        long ts = slot.getLongValue("ts");
        return ts > 0 && now >= ts;
    }

    /**
     * 只读预校验：不修改任何状态，返回错误串（null 表示通过）。
     * 供批量使用前统一校验，保证「任一项无效，整批不扣」。
     */
    static String validateUse(JSONObject UserSyncData, String itemId, String instId, int cnt, long now) {
        if (itemId == null) {
            return "缺少 itemId / instId";
        }
        // 礼包：本体可能在 consumable（实例）或 inventory（叠加），且不按理智药口径判过期
        if (isItemPack(itemId)) {
            int have = itemPackStockOf(UserSyncData, itemId, instId);
            if (have < Math.max(1, cnt)) {
                return "数量不足: 有 " + have + "，要用 " + Math.max(1, cnt);
            }
            return null;
        }
        if (instId == null) {
            return "缺少 itemId / instId";
        }
        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        JSONObject stack = consumable == null ? null : consumable.getJSONObject(itemId);
        JSONObject slot = stack == null ? null : stack.getJSONObject(instId);
        if (slot == null) {
            return "没有这个消耗品实例: " + itemId + "/" + instId;
        }
        int have = slot.getIntValue("count");
        if (have < Math.max(1, cnt)) {
            return "数量不足: 有 " + have + "，要用 " + Math.max(1, cnt);
        }
        if (apRestoreOf(itemId) > 0 && apSupplyHasTs(itemId) && isExpiredSlot(slot, now)) {
            return "该理智药已过期: " + itemId + "/" + instId;
        }
        return null;
    }

    public static JSONObject applyUseItem(JSONObject UserSyncData, String itemId, String instId, int cnt) {
        JSONObject out = new JSONObject(true);
        if (cnt <= 0) {
            cnt = 1;
        }
        // 券类道具不能走 /user/useItems（会被静默消耗），必须用仓库的券接口
        JSONObject itemMeta = ArknightsApplication.itemTable == null ? null
                : ArknightsApplication.itemTable.getJSONObject(itemId);
        String itemType = itemMeta == null ? null : itemMeta.getString("itemType");
        // ITEM_PACK 礼包：开箱走礼包链路（old5/06-7），不属于「该去仓库用」的券类
        if (isItemPack(itemId)) {
            return applyItemPack(UserSyncData, itemId, instId, cnt);
        }
        if (itemType != null && (itemType.startsWith("VOUCHER") || "OPTIONAL_VOUCHER_PICK".equals(itemType)
                || "MATERIAL_ISSUE_VOUCHER".equals(itemType))) {
            out.put("error", "该道具需要在仓库中使用: " + itemId + " (" + itemType + ")");
            return out;
        }

        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        if (consumable == null) {
            consumable = new JSONObject(true);
            UserSyncData.put("consumable", consumable);
        }
        JSONObject itemStack = consumable.getJSONObject(itemId);
        JSONObject slot = itemStack == null ? null : itemStack.getJSONObject(instId);
        if (slot == null) {
            out.put("error", "没有这个消耗品实例: " + itemId + "/" + instId);
            return out;
        }
        int have = slot.getIntValue("count");
        if (have < cnt) {
            out.put("error", "数量不足: 有 " + have + "，要用 " + cnt);
            return out;
        }

        JSONObject modified = new JSONObject(true);
        JSONArray items = new JSONArray();
        JSONArray deletedInstIds = new JSONArray();

        int left = have - cnt;
        // 官服抓包（004_00 user/useItem）：用光后槽位保留、count 置 0，
        // modified.consumable 带该 itemId 的整个槽位表，deleted 为空。
        slot.put("count", Math.max(0, left));
        JSONObject consumableDelta = new JSONObject(true);
        consumableDelta.put(itemId, itemStack);
        modified.put("consumable", consumableDelta);

        int apEach = apRestoreOf(itemId);
        if (apEach > 0) {
            if (apSupplyHasTs(itemId)
                    && isExpiredSlot(slot, ArknightsApplication.getTimestamp())) {
                out.put("error", "该理智药已过期: " + itemId);
                return out;
            }
            int apGain = apEach * cnt;
            JSONObject status = UserSyncData.getJSONObject("status");
            // 吃药前先结算离线自然恢复，否则吃满后此前数小时的恢复会直接蒸发
            quest.settleNaturalAp(status, ArknightsApplication.getTimestamp());
            int ap = status.getIntValue("ap") + apGain;
            status.put("ap", ap);
            JSONObject statusDelta = new JSONObject(true);
            statusDelta.put("ap", ap);
            statusDelta.put("lastApAddTime", status.getLongValue("lastApAddTime"));
            modified.put("status", statusDelta);

            JSONObject grant = new JSONObject(true);
            grant.put("type", "AP_GAMEPLAY");
            grant.put("id", "AP_GAMEPLAY");
            grant.put("count", apGain);
            items.add(grant);
        }

        out.put("items", items);
        out.put("modified", modified);
        out.put("deleted", deletedInstIds.isEmpty() ? null : deletedInstIds);
        return out;
    }
}
