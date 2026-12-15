package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 仓库/消耗品「锁定（reslock）」。
 *
 * <p>客户端 ServiceCode（IL2CPP dump）：
 * <ul>
 *   <li>{@code /reslock/lockInventory}</li>
 *   <li>{@code /reslock/unlockInventory}</li>
 *   <li>{@code /reslock/lockConsumable}</li>
 *   <li>{@code /reslock/unlockConsumable}</li>
 * </ul>
 *
 * <p>官服存档结构（work/captures/bili_cap 实测）：
 * <pre>
 * reslock = {"inventory": {}, "consumable": {itemId: {instId: {count, ts}}}}
 * </pre>
 * <b>没有 {@code origin} 键</b> —— 旧版把「上锁前库存实例号」写进存档属于非官方字段，
 * 这里改为进程内 {@link #ORIGIN} 记录，并在每次读写时清掉存档里的历史残留。
 */
@RestController
@RequestMapping({"/reslock"})
public class reslock {

    /**
     * HTTP 200 的业务早退分支也要带 {@code playerDataDelta}，否则客户端增量同步器拿不到它
     * 会反序列化异常 / 状态机卡滞（settleManufacture、deliveryBatchOrder、
     * changeManufactureSolution 的早退分支原来只回 supplement/change）。
     */
    private static JSONObject withEmptyDelta(JSONObject result) {
        if (result != null && !result.containsKey("playerDataDelta")) {
            JSONObject delta = new JSONObject(true);
            delta.put("modified", new JSONObject(true));
            delta.put("deleted", new JSONObject(true));
            result.put("playerDataDelta", delta);
        }
        return result;
    }


    private static final Logger LOGGER = LogManager.getLogger();

    /** uid → { itemId: { reslockInstId: 原库存 instId } }，仅服务端侧使用，绝不落存档 */
    private static final ConcurrentHashMap<Long, JSONObject> ORIGIN = new ConcurrentHashMap<>();

    @PostMapping(value = {"/lockConsumable"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject lockConsumable(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody JSONObject JsonBody,
                                     HttpServletResponse response,
                                     HttpServletRequest request) {
        return handle(secret, JsonBody, response, request, "consumable", true);
    }

    @PostMapping(value = {"/unlockConsumable"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockConsumable(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody JSONObject JsonBody,
                                       HttpServletResponse response,
                                       HttpServletRequest request) {
        return handle(secret, JsonBody, response, request, "consumable", false);
    }

    /** 锁定仓库物品（inventory ↔ reslock.inventory） */
    @PostMapping(value = {"/lockInventory"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject lockInventory(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody JSONObject JsonBody,
                                    HttpServletResponse response,
                                    HttpServletRequest request) {
        return handle(secret, JsonBody, response, request, "inventory", true);
    }

    /** 解锁仓库物品 */
    @PostMapping(value = {"/unlockInventory"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockInventory(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody JSONObject JsonBody,
                                      HttpServletResponse response,
                                      HttpServletRequest request) {
        return handle(secret, JsonBody, response, request, "inventory", false);
    }

    /** 兼容旧名：客户端某些旧包/自研前端会叫 toggleInventoryLock，按 lock 参数分流 */
    @PostMapping(value = {"/toggleInventoryLock"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject toggleInventoryLock(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody JSONObject JsonBody,
                                          HttpServletResponse response,
                                          HttpServletRequest request) {
        boolean lock = JsonBody != null && JsonBody.getBooleanValue("lock");
        return handle(secret, JsonBody, response, request, "inventory", lock);
    }

    private JSONObject handle(String secret, JSONObject JsonBody, HttpServletResponse response,
                              HttpServletRequest request, String kind, boolean lock) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String path = "/reslock/" + (lock ? "lock" : "unlock")
                + ("inventory".equals(kind) ? "Inventory" : "Consumable");
        LOGGER.info("[" + "/" + clientIp + "] " + path);

        String itemId = JsonBody.getString("itemId");
        String instId = JsonBody.getString("instId");
        int count = JsonBody.getIntValue("count");
        if (count <= 0) {
            count = 1;
        }

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return withEmptyDelta(result);
        }
        Long uid = ((Account) Accounts.get(0)).getUid();
        if (((Account) Accounts.get(0)).getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return withEmptyDelta(banned);
        }

        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重读，避免与其它写接口互相覆盖
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : Accounts.get(0);
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());

            JSONObject origin = ORIGIN.computeIfAbsent(uid, k -> new JSONObject(true));
            JSONObject applied = applyReslock(UserSyncData, lock, kind, itemId, instId, count, origin);
            if (applied.getString("error") != null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", applied.getString("error"));
                return withEmptyDelta(bad);
            }
            // 清掉旧版误写入存档的非官方字段
            JSONObject rl = UserSyncData.getJSONObject("reslock");
            if (rl != null && rl.containsKey("origin")) {
                rl.remove("origin");
                LOGGER.info("[reslock] 清理非官方字段 reslock.origin（uid={}）", uid);
            }
            userDao.setUserData(uid, UserSyncData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", applied.getJSONObject("modified"));
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            return withEmptyDelta(result);
        }
    }

    /** 兼容旧调用：消耗品锁定 */
    public static JSONObject applyReslock(JSONObject UserSyncData, boolean lock, String itemId,
                                          String instId, int count) {
        return applyReslock(UserSyncData, lock, "consumable", itemId, instId, count, null);
    }

    /**
     * 锁定/解锁核心逻辑。
     *
     * @param kind   {@code "consumable"} 或 {@code "inventory"}
     * @param origin 服务端侧「上锁前实例号」记录（不落存档），可为 null
     */
    public static JSONObject applyReslock(JSONObject UserSyncData, boolean lock, String kind,
                                          String itemId, String instId, int count,
                                          JSONObject origin) {
        JSONObject out = new JSONObject(true);
        if (count <= 0) {
            count = 1;
        }
        String srcKey = "inventory".equals(kind) ? "inventory" : "consumable";
        JSONObject srcRoot = ensureNodeStatic(UserSyncData, srcKey);
        JSONObject reslockRoot = ensureNodeStatic(UserSyncData, "reslock");
        // 历史残留清理（官方存档没有这个键）
        reslockRoot.remove("origin");
        JSONObject lockedMap = ensureNodeStatic(reslockRoot, srcKey);

        // 官方 reslock.inventory 是整数形态 {itemId: count}（客户端按 Dictionary<string,int> 读；
        // 写成槽位对象会直接抛 JsonReaderException: Error reading integer ... reslock.inventory.<id>）。
        // 旧存档可能残留槽位对象 → 进入业务前先归一成整数。
        if ("inventory".equals(srcKey)) {
            normalizeInventoryLock(UserSyncData);
        }

        JSONObject fromMap = lock ? srcRoot : lockedMap;
        JSONObject toMap = lock ? lockedMap : srcRoot;

        // inventory 在官服存档里是「整数计数」({itemId: count})，consumable 才是 {itemId:{instId:{count,ts}}}。
        // 这里两种形态都要支持（实测：/reslock/lockInventory 对 30012/0 报「没有这个实例」）。
        Object fromRaw = fromMap.get(itemId);
        JSONObject fromItem = null;
        JSONObject fromSlot = null;
        int intFormCount = -1;
        if (fromRaw instanceof Number) {
            intFormCount = ((Number) fromRaw).intValue();
        } else if (fromRaw instanceof JSONObject) {
            fromItem = (JSONObject) fromRaw;
            fromSlot = fromItem.getJSONObject(instId);
            if (fromSlot == null && !fromItem.isEmpty()) {
                // 客户端传的实例号对不上时，取第一个有量的堆（inventory 单堆场景）
                for (String k : fromItem.keySet()) {
                    JSONObject one = fromItem.getJSONObject(k);
                    if (one != null && one.getIntValue("count") > 0) {
                        instId = k;
                        fromSlot = one;
                        break;
                    }
                }
            }
        }
        if (fromSlot == null && intFormCount < 0) {
            out.put("error", "没有这个实例: " + itemId + "/" + instId);
            return withEmptyDelta(out);
        }
        int have = fromSlot == null ? intFormCount : fromSlot.getIntValue("count");
        if (have < count) {
            out.put("error", "数量不足: 有 " + have + "，要操作 " + count);
            return withEmptyDelta(out);
        }

        // 官方实测：数量归零时保留 {count:0}，不删实例，也从不回 deleted
        int left = have - count;
        int tsValue = fromSlot == null ? -1 : fromSlot.getIntValue("ts");
        if (fromSlot != null) {
            fromSlot.put("count", left);
        } else {
            fromMap.put(itemId, left);      // 整数形态直接写回
        }

        // 目标桶：inventory 一律整数形态（{itemId: count}）——无论上锁(user.inventory→reslock.inventory)
        // 还是解锁(reslock.inventory→user.inventory)；只有 consumable 才是槽位形态。
        // 原判断 (toMap == srcRoot) 只覆盖「解锁」，导致上锁时把 reslock.inventory 写成槽位对象。
        boolean targetIsIntForm = "inventory".equals(srcKey);
        String targetInstId = null;
        JSONObject toSlot = null;
        int targetIntValue = 0;

        if (targetIsIntForm) {
            Object cur = toMap.get(itemId);
            int old = cur instanceof Number ? ((Number) cur).intValue() : 0;
            targetIntValue = old + count;
            toMap.put(itemId, targetIntValue);
        } else {
            JSONObject toItem = ensureNodeStatic(toMap, itemId);
            for (String key : toItem.keySet()) {
                JSONObject existing = toItem.getJSONObject(key);
                if (existing != null && existing.getIntValue("ts") == tsValue) {
                    targetInstId = key;
                    break;
                }
            }
            if (targetInstId == null && !lock && origin != null) {
                // 解锁：优先还原到当初上锁的那个真库存实例号（进程内记录）
                JSONObject originItem = origin.getJSONObject(itemId);
                String originInst = originItem == null ? null : originItem.getString(instId);
                if (originInst != null && !toItem.containsKey(originInst)) {
                    targetInstId = originInst;
                }
            }
            if (targetInstId == null) {
                targetInstId = nextInstIdStatic(UserSyncData, srcKey);
            }
            toSlot = toItem.getJSONObject(targetInstId);
            if (toSlot == null) {
                toSlot = new JSONObject(true);
                toSlot.put("ts", tsValue);
                toSlot.put("count", 0);
                toItem.put(targetInstId, toSlot);
            }
            toSlot.put("count", toSlot.getIntValue("count") + count);
        }

        // inventory 整数形态没有实例号，origin（实例号还原表）只对 consumable 有意义
        if (lock && origin != null && !targetIsIntForm) {
            JSONObject originItem = origin.getJSONObject(itemId);
            if (originItem == null) {
                originItem = new JSONObject(true);
                origin.put(itemId, originItem);
            }
            originItem.put(targetInstId, instId);
        }

        // 响应：官方只回两个镜像模块里变化的那些
        JSONObject modified = new JSONObject(true);
        JSONObject sourceDelta = new JSONObject(true);
        if (fromSlot == null) {
            sourceDelta.put(itemId, left);          // 整数形态
        } else {
            JSONObject sourceStack = new JSONObject(true);
            sourceStack.put(instId, fromSlot);
            sourceDelta.put(itemId, sourceStack);
        }
        JSONObject targetDelta = new JSONObject(true);
        if (targetIsIntForm) {
            targetDelta.put(itemId, targetIntValue);
        } else {
            JSONObject targetStack = new JSONObject(true);
            targetStack.put(targetInstId, toSlot);
            targetDelta.put(itemId, targetStack);
        }

        JSONObject reslockDelta = new JSONObject(true);
        if (lock) {
            modified.put(srcKey, sourceDelta);
            reslockDelta.put(srcKey, targetDelta);
            modified.put("reslock", reslockDelta);
        } else {
            reslockDelta.put(srcKey, sourceDelta);
            modified.put("reslock", reslockDelta);
            modified.put(srcKey, targetDelta);
        }

        out.put("modified", modified);
        out.put("deleted", null);   // 官方从不回删除项
        return out;                 // 这里 out 本身就是 playerDataDelta，不能再包一层
    }

    /**
     * 把 {@code reslock.inventory} 归一成官方整数形态 {@code {itemId: count}}。
     *
     * <p>历史 bug：上锁时把槽位对象写进了 {@code reslock.inventory}，客户端按
     * {@code Dictionary<string,int>} 反序列化会在 {@code /account/syncData} 直接崩：
     * {@code JsonReaderException: Error reading integer. Unexpected token: StartObject.
     * Path 'reslock.inventory.30024'}。这里把残留对象按各实例 count 合计回整数，合计 0 则删键。
     *
     * @return 改动的 itemId 条数
     */
    public static int normalizeInventoryLock(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject reslockRoot = userData.getJSONObject("reslock");
        if (reslockRoot == null) {
            return 0;
        }
        JSONObject inv = reslockRoot.getJSONObject("inventory");
        if (inv == null) {
            return 0;
        }
        int changed = 0;
        for (String itemId : new java.util.ArrayList<>(inv.keySet())) {
            Object v = inv.get(itemId);
            if (v instanceof Number) {
                continue;                       // 已是整数形态
            }
            int sum = 0;
            if (v instanceof JSONObject) {
                JSONObject item = (JSONObject) v;
                for (String inst : new java.util.ArrayList<>(item.keySet())) {
                    Object raw = item.get(inst);
                    if (raw instanceof JSONObject) {
                        sum += ((JSONObject) raw).getIntValue("count");
                    } else if (raw instanceof Number) {
                        sum += ((Number) raw).intValue();
                    }
                }
            }
            if (sum > 0) {
                inv.put(itemId, sum);
            } else {
                inv.remove(itemId);
            }
            changed++;
        }
        if (changed > 0) {
            ArknightsApplication.LOGGER.info("[reslock] reslock.inventory 非官方对象形态已归一为整数（{} 条）", changed);
        }
        return changed;
    }

    private static JSONObject ensureNodeStatic(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    /** 下一个可用实例号：同时看源桶与 reslock 桶，避免撞号 */
    private static String nextInstIdStatic(JSONObject UserSyncData, String srcKey) {
        long max = -1;
        for (String[] pair : new String[][]{
                {srcKey, null},
                {"reslock", "consumable"},
                {"reslock", "inventory"}}) {
            JSONObject root = UserSyncData.getJSONObject(pair[0]);
            if (root == null) {
                continue;
            }
            JSONObject map = pair[1] == null ? root : root.getJSONObject(pair[1]);
            if (map == null) {
                continue;
            }
            for (String itemId : map.keySet()) {
                JSONObject item = map.getJSONObject(itemId);
                if (item == null) {
                    continue;
                }
                for (String id : item.keySet()) {
                    try {
                        max = Math.max(max, Long.parseLong(id));
                    } catch (NumberFormatException ignored) {
                        // 忽略非数字实例号
                    }
                }
            }
        }
        return String.valueOf(max + 1);
    }
}
