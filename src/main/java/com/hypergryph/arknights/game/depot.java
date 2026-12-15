package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.core.voucher.VoucherTable;
import com.hypergryph.arknights.core.work.processArray;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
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
@RequestMapping({"/depot"})
public class depot {

    private static final Logger LOGGER = LogManager.getLogger();

    @PostMapping(value = {"/getVoucherDetail"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getVoucherDetail(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody JSONObject JsonBody,
                                       HttpServletResponse response,
                                       HttpServletRequest request) {
        LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /depot/getVoucherDetail");
        String itemId = JsonBody.getString("itemId");
        JSONObject meta = VoucherTable.get(itemId);
        // 券池表命中但 itemId 的真实类型不是券（或压根查不到 item_table）→ 不把 itemList 当券详情返回
        if (meta != null && !isVoucherItemType(resolveRealItemType(itemId))) {
            LOGGER.warn("[getVoucherDetail] {} 不是券类物品（itemType={}），按空券返回",
                    itemId, resolveRealItemType(itemId));
            meta = null;
        }

        JSONObject result = new JSONObject(true);
        if (meta == null) {
            LOGGER.warn("[getVoucherDetail] 券池表里没有 " + itemId + "，返回空列表");
            result.put("voucherType", "CHAR_VOUCHER");
            result.put("pickNum", 1);
            result.put("voucherBgDec", null);
            result.put("extraDataDic", new JSONObject(true));
            result.put("itemList", new JSONArray());
            result.put("validTimeInfo", validTimeInfo());
            return result;
        }

        String voucherType = meta.getString("voucherType");
        JSONArray itemList = meta.getJSONArray("itemList");
        if (voucherType == null) {
            voucherType = (itemList != null && !itemList.isEmpty()
                    && "CHAR".equals(itemList.getJSONObject(0).getString("type")))
                    ? "CHAR_VOUCHER" : "MATERIAL_VOUCHER";
        }

        result.put("voucherType", voucherType);
        result.put("pickNum", meta.getIntValue("pickNum") == 0 ? 1 : meta.getIntValue("pickNum"));
        result.put("voucherBgDec", meta.get("voucherBgDec"));
        result.put("extraDataDic", new JSONObject(true));
        result.put("itemList", itemList == null ? new JSONArray() : itemList);
        result.put("validTimeInfo", validTimeInfo());
        return result;
    }

    @PostMapping(value = {"/getMaterialVoucherDetail"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getMaterialVoucherDetail(@RequestHeader(value = "secret", required = false) String secret,
                                               @RequestBody JSONObject JsonBody,
                                               HttpServletResponse response,
                                               HttpServletRequest request) {
        LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /depot/getMaterialVoucherDetail");
        String itemId = JsonBody.getString("itemId");
        JSONObject meta = VoucherTable.get(itemId);

        JSONObject info = new JSONObject(true);
        info.put("voucherId", itemId);
        info.put("pickNum", meta == null || meta.getIntValue("pickNum") == 0 ? 1 : meta.getIntValue("pickNum"));
        info.put("startTime", -1);
        info.put("endTime", -1);
        info.put("picId", meta == null ? null : meta.getString("picId"));
        JSONArray pool = meta == null ? null : meta.getJSONArray("pool");
        info.put("pool", pool == null ? new JSONArray() : pool);
        if (meta == null) {
            LOGGER.warn("[getMaterialVoucherDetail] 券池表里没有 " + itemId + "，返回空池");
        }

        JSONObject result = new JSONObject(true);
        result.put("info", info);
        return result;
    }


    @PostMapping(value = {"/useMaterialVoucher"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useMaterialVoucher(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody JSONObject JsonBody,
                                         HttpServletResponse response,
                                         HttpServletRequest request) {
        LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /depot/useMaterialVoucher");
        return useVoucher(secret, JsonBody, response, true);
    }

    @PostMapping(value = {"/useOptionVoucher"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useOptionVoucher(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody JSONObject JsonBody,
                                       HttpServletResponse response,
                                       HttpServletRequest request) {
        LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /depot/useOptionVoucher body="
                + (JsonBody == null ? "{}" : JsonBody.toJSONString()));
        return useVoucher(secret, JsonBody, response, false);
    }

    private JSONObject useVoucher(String secret, JSONObject JsonBody, HttpServletResponse response, boolean random) {
        String itemId = JsonBody.getString("itemId");
        String instId = JsonBody.getString("instId");
        int count = JsonBody.getIntValue("count");
        if (count <= 0) {
            count = JsonBody.getIntValue("voucherCount");
        }
        if (count <= 0) {
            count = 1;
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

        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : (Account) Accounts.get(0);
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());
            JSONArray choices = JsonBody.getJSONArray("choices");
            JSONObject applied = applyUseVoucher(UserSyncData, itemId, instId, count, choices, random);
            if (applied.getString("error") != null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", applied.getString("error"));
                return bad;
            }
            JSONObject modified = applied.getJSONObject("modified");
            if (modified == null) {
                modified = new JSONObject(true);
            }
            JSONArray pmVoucher = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(uid, UserSyncData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            JSONObject deleted = new JSONObject(true);
            JSONArray deletedInstIds = applied.getJSONArray("deleted");
            if (deletedInstIds != null && !deletedInstIds.isEmpty()) {
                deleted.put("consumable", deletedInstIds);
            }
            playerDataDelta.put("deleted", deleted);

            JSONObject result = new JSONObject(true);
            JSONArray gotItems = applied.getJSONArray("itemGet");
            result.put("itemGet", gotItems);
            // 官方干员类券（depot/voucherGacha 抓包）用的是 items 键，材料券用 itemGet；
            // 两个都带上，客户端取哪个都能弹「获得干员」
            boolean hasChar = false;
            for (int i = 0; i < gotItems.size(); i++) {
                if ("CHAR".equals(gotItems.getJSONObject(i).getString("type"))) {
                    hasChar = true;
                    break;
                }
            }
            if (hasChar) {
                result.put("items", gotItems);
            }
            result.put("playerDataDelta", playerDataDelta);
            if (pmVoucher != null && !pmVoucher.isEmpty()) {
                result.put("pushMessage", pmVoucher);
            }
            return result;
        }
    }

    public static JSONObject applyUseVoucher(JSONObject UserSyncData, String itemId, String instId, int count,
                                             JSONArray choices, boolean random) {
        JSONObject out = new JSONObject(true);
        if (count <= 0) {
            count = 1;
        }
        // 必须先证明 itemId 真的是券：否则客户端拿任意 consumable 物品 id 进来，
        // 再自选高价值物品 → 无限刷物品
        String realItemType = resolveRealItemType(itemId);
        if (!isVoucherItemType(realItemType)) {
            out.put("error", "不是券类物品: " + itemId + " (itemType=" + realItemType + ")");
            return out;
        }

        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        JSONObject itemStack = consumable == null ? null : consumable.getJSONObject(itemId);
        JSONObject slot = itemStack == null ? null : itemStack.getJSONObject(instId);
        if (slot == null) {
            out.put("error", "没有这张券: " + itemId + "/" + instId);
            return out;
        }
        int have = slot.getIntValue("count");
        if (have < count) {
            out.put("error", "券数量不足: 有 " + have + "，要用 " + count);
            return out;
        }

        JSONArray grants = new JSONArray();          // [{id,type,count}]
        if (random) {
            JSONArray pool = VoucherTable.pool(itemId);
            if (pool == null || pool.isEmpty()) {
                out.put("error", "券池数据缺失: " + itemId + "（voucher_detail_table.json 里没有 pool）");
                return out;
            }
            // 每张券独立抽一次，再按 itemId 汇总 ——
            // 原先不管 count 是多少都只抽 1 次，导致「开 5 张只发 1 份」
            java.util.Map<String, JSONObject> merged = new java.util.LinkedHashMap<>();
            for (int n = 0; n < count; n++) {
                JSONObject picked = pickFromPool(pool, UserSyncData);
                String pid = picked.getString("itemId");
                int pc = picked.getIntValue("itemNum") == 0 ? 1 : picked.getIntValue("itemNum");
                JSONObject g = merged.get(pid);
                if (g == null) {
                    g = new JSONObject(true);
                    g.put("type", picked.getString("itemType"));
                    g.put("id", pid);
                    g.put("count", pc);
                    merged.put(pid, g);
                } else {
                    g.put("count", g.getIntValue("count") + pc);
                }
            }
            for (JSONObject g : merged.values()) {
                grants.add(g);
            }
        } else {
            if (choices == null || choices.isEmpty()) {
                out.put("error", "自选券没有传 choices");
                return out;
            }
            // 目标必须在券池允许清单内，且单次数量不超过清单登记的上限
            // （官方 itemList 每条 {id,count} 的 count 就是「单次最多换几个」，恒为 1）
            String choiceErr = checkChoicesAllowed(itemId, choices, count);
            if (choiceErr != null) {
                out.put("error", choiceErr);
                return out;
            }
            JSONArray allowed = VoucherTable.itemList(itemId);
            for (int i = 0; i < choices.size(); i++) {
                JSONObject c = choices.getJSONObject(i);
                String cid = c.getString("id");
                int ccount = c.getIntValue("count");
                if (ccount <= 0) {
                    ccount = 1;
                }
                JSONObject g = new JSONObject(true);
                g.put("type", typeOf(allowed, cid));
                g.put("id", cid);
                g.put("count", ccount);
                grants.add(g);
            }
        }

        // ── 扣券 + 发货 ──
        JSONObject modified = new JSONObject(true);
        JSONArray deletedInstIds = new JSONArray();
        int left = have - count;
        JSONObject consumableDelta = new JSONObject(true);
        JSONObject stackDelta = new JSONObject(true);
        if (left > 0) {
            slot.put("count", left);
            stackDelta.put(instId, slot);
            consumableDelta.put(itemId, stackDelta);
        } else {
            slot.put("count", 0);                     // 官方保留 count:0
            stackDelta.put(instId, slot);
            consumableDelta.put(itemId, stackDelta);
        }
        modified.put("consumable", consumableDelta);

        JSONObject inventory = UserSyncData.getJSONObject("inventory");
        if (inventory == null) {
            inventory = new JSONObject(true);
            UserSyncData.put("inventory", inventory);
        }
        JSONObject invDelta = new JSONObject(true);
        JSONObject troopDelta = new JSONObject(true);
        JSONObject buildingDelta = new JSONObject(true);
        JSONObject skinDelta = new JSONObject(true);
        JSONObject skinTsDelta = new JSONObject(true);
        for (int i = grants.size() - 1; i >= 0; i--) {
            JSONObject g = grants.getJSONObject(i);
            String type = g.getString("type");
            String id = g.getString("id");
            if ("MATERIAL".equals(type)) {
                int now = inventory.getIntValue(id) + g.getIntValue("count");
                inventory.put(id, now);
                invDelta.put(id, now);
            } else if ("SKIN".equals(type)) {
                // 时装自选凭证：官服 user.skin.characterSkins 是扁平表 {skinId: 1}
                JSONObject skin = UserSyncData.getJSONObject("skin");
                if (skin == null) {
                    skin = new JSONObject(true);
                    UserSyncData.put("skin", skin);
                }
                JSONObject characterSkins = skin.getJSONObject("characterSkins");
                if (characterSkins == null) {
                    characterSkins = new JSONObject(true);
                    skin.put("characterSkins", characterSkins);
                }
                JSONObject skinTs = skin.getJSONObject("skinTs");
                if (skinTs == null) {
                    skinTs = new JSONObject(true);
                    skin.put("skinTs", skinTs);
                }
                long skinNow = ArknightsApplication.getTimestamp();
                characterSkins.put(id, 1);
                skinTs.put(id, skinNow);
                skinDelta.put(id, 1);
                skinTsDelta.put(id, skinNow);
            } else if ("CHAR".equals(type) || "OPERATOR".equals(type)) {
                // 干员调用凭证：必须真的入库，并把 troop / building / status 变化带回去。
                // itemGet 用 grantChar 的完整产出（CHAR + 首次获得的高凭 HGG_SHD），
                // 官服的发货列表就是这个形状，客户端靠它弹「获得干员」。
                int hggBefore = UserSyncData.getJSONObject("status").getIntValue("hggShard");
                JSONArray got = com.hypergryph.arknights.core.work.processArray.grantChar(UserSyncData, id, g.getIntValue("count"));
                grants.remove(i);
                int grantedInstId = 0;
                for (int q = 0; q < got.size(); q++) {
                    JSONObject one2 = got.getJSONObject(q);
                    JSONObject cg = one2.getJSONObject("charGet");
                    if (cg != null) {
                        grantedInstId = cg.getIntValue("charInstId");
                    }
                    grants.add(one2);
                }
                int hggAfter = UserSyncData.getJSONObject("status").getIntValue("hggShard");
                if (hggAfter != hggBefore) {
                    JSONObject st = new JSONObject(true);
                    st.put("hggShard", hggAfter);
                    modified.put("status", st);
                }
                // 官服发货 delta 还带 dexNav.character（图鉴/干员获得界面靠它，
                // 抓包 parsed_1205/004_10 depot/voucherGacha：modified 键 = consumable,dexNav,troop,building,status,medal）
                JSONObject dexNav = UserSyncData.getJSONObject("dexNav");
                if (dexNav != null) {
                    JSONObject dexChars = dexNav.getJSONObject("character");
                    if (dexChars == null) {
                        dexChars = new JSONObject(true);
                        dexNav.put("character", dexChars);
                    }
                    JSONObject entry = dexChars.getJSONObject(id);
                    if (entry == null) {
                        entry = new JSONObject(true);
                        entry.put("charInstId", grantedInstId);
                        entry.put("count", 1);
                        entry.put("classicCount", 0);
                        dexChars.put(id, entry);
                    } else if (entry.getIntValue("charInstId") == 0) {
                        entry.put("charInstId", grantedInstId);
                    }
                    JSONObject dexDelta = new JSONObject(true);
                    dexDelta.put(id, entry);
                    JSONObject dexMod = new JSONObject(true);
                    dexMod.put("character", dexDelta);
                    modified.put("dexNav", dexMod);
                }
                JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars");
                for (String k : chars.keySet()) {
                    JSONObject c = chars.getJSONObject(k);
                    if (c != null && id.equals(c.getString("charId"))) {
                        troopDelta.put(k, c);
                    }
                }
                JSONObject bChars = UserSyncData.getJSONObject("building").getJSONObject("chars");
                for (String k : troopDelta.keySet()) {
                    JSONObject b = bChars.getJSONObject(k);
                    if (b != null) {
                        buildingDelta.put(k, b);
                    }
                }
            }
        }
        if (!invDelta.isEmpty()) {
            modified.put("inventory", invDelta);
        }
        if (!troopDelta.isEmpty()) {
            JSONObject troopMod = new JSONObject(true);
            troopMod.put("chars", troopDelta);
            modified.put("troop", troopMod);
        }
        if (!buildingDelta.isEmpty()) {
            JSONObject buildingMod = new JSONObject(true);
            buildingMod.put("chars", buildingDelta);
            modified.put("building", buildingMod);
        }
        if (!skinDelta.isEmpty()) {
            JSONObject skinMod = new JSONObject(true);
            skinMod.put("characterSkins", skinDelta);
            skinMod.put("skinTs", skinTsDelta);
            modified.put("skin", skinMod);
        }

        out.put("itemGet", grants);
        out.put("modified", modified);
        out.put("deleted", deletedInstIds.isEmpty() ? null : deletedInstIds);
        return out;
    }

    public static JSONObject applyVoucherGacha(JSONObject UserSyncData, String itemId, String instId, String charId) {
        JSONObject out = new JSONObject(true);
        // ① itemId 必须是真券：否则客户端拿任意 consumable 物品 id 冒充券
        String realItemType = resolveRealItemType(itemId);
        if (!isVoucherItemType(realItemType)) {
            out.put("error", "不是券类物品: " + itemId + " (itemType=" + realItemType + ")");
            return out;
        }
        // ② 允许清单必须存在，且目标干员必须在内；清单为空 = 数据缺失，一律拒绝（不能当「不限」）
        java.util.Map<String, Integer> allowed = allowedUnitCount(itemId);
        if (allowed.isEmpty()) {
            out.put("error", "券池数据缺失: " + itemId + "（voucher_detail_table.json 里没有 itemList）");
            return out;
        }
        Integer unitLimit = allowed.get(charId);
        if (unitLimit == null) {
            out.put("error", "这个券换不了该干员: " + charId);
            return out;
        }
        if (unitLimit < 1) {
            out.put("error", "这个券换不了该干员: " + charId + "（单次上限 " + unitLimit + "）");
            return out;
        }
        // ③ 清单里必须是干员（CHAR）类目标：时装券/材料券不能走这个接口
        if (!"CHAR".equalsIgnoreCase(typeOf(VoucherTable.itemList(itemId), charId))) {
            out.put("error", "这张券不是干员自选券: " + itemId);
            return out;
        }
        // 直接复用自选券的发货逻辑：干员入库 + troop/building/dexNav/status 增量 + charGet 形状
        JSONArray choices = new JSONArray();
        JSONObject one = new JSONObject(true);
        one.put("id", charId);
        one.put("count", 1);
        choices.add(one);
        return applyUseVoucher(UserSyncData, itemId, instId, 1, choices, false);
    }

    @PostMapping(value = {"/voucherGacha"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject voucherGacha(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody JSONObject JsonBody,
                                   HttpServletResponse response,
                                   HttpServletRequest request) {
        LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /depot/voucherGacha body="
                + (JsonBody == null ? "{}" : JsonBody.toJSONString()));
        String itemId = JsonBody.getString("itemId");
        String instId = JsonBody.getString("instId");
        String charId = JsonBody.getString("charId");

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

        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : (Account) Accounts.get(0);
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());
            JSONObject applied = applyVoucherGacha(UserSyncData, itemId, instId, charId);
            if (applied.getString("error") != null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", applied.getString("error"));
                return bad;
            }
            JSONObject modified = applied.getJSONObject("modified");
            if (modified == null) {
                modified = new JSONObject(true);
            }
            JSONArray pmGacha = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(uid, UserSyncData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("items", applied.getJSONArray("itemGet"));
            result.put("itemGet", applied.getJSONArray("itemGet"));
            result.put("playerDataDelta", playerDataDelta);
            if (pmGacha != null && !pmGacha.isEmpty()) {
                result.put("pushMessage", pmGacha);
            }
            return result;
        }
    }

    /** 客户端对干员寻访凭证用的是 useCharGachaVoucher 这个名字，等价于 voucherGacha */
    @PostMapping(value = {"/useCharGachaVoucher"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useCharGachaVoucher(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody JSONObject JsonBody,
                                          HttpServletResponse response,
                                          HttpServletRequest request) {
        return voucherGacha(secret, JsonBody, response, request);
    }

    /** 干员寻访凭证详情（等价于 getVoucherDetail） */
    @PostMapping(value = {"/getCharGachaVoucherDetail"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getCharGachaVoucherDetail(@RequestHeader(value = "secret", required = false) String secret,
                                                @RequestBody JSONObject JsonBody,
                                                HttpServletResponse response,
                                                HttpServletRequest request) {
        return getVoucherDetail(secret, JsonBody, response, request);
    }

    /**
     * 时装自选凭证可兑换列表。
     *
     * <p>与 {@code /shop/getVoucherSkinGoodList} 共用同一份「券允许清单」实现
     * （{@code voucher_detail_table.json} 的券 {@code itemList}，经 {@link shop#voucherSkinTargets(String)}
     * 抽取），不再用「时装商店在售」当放行范围——那是此前版本的越权口子。
     */
    @PostMapping(value = {"/getVoucherSkinGoodList"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getVoucherSkinGoodList(@RequestHeader(value = "secret", required = false) String secret,
                                             @RequestBody(required = false) JSONObject JsonBody,
                                             HttpServletResponse response,
                                             HttpServletRequest request) {
        String itemId = JsonBody == null ? null : JsonBody.getString("itemId");
        LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /depot/getVoucherSkinGoodList itemId=" + itemId);
        java.util.Map<String, Integer> targets = voucherSkinTargets(itemId);
        JSONObject owned = null;
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() == 1) {
            JSONObject userData = JSONObject.parseObject(accounts.get(0).getUser());
            JSONObject skin = userData.getJSONObject("skin");
            owned = skin == null ? null : skin.getJSONObject("characterSkins");
        }
        java.util.Map<String, JSONObject> fromFile = skinGoodIndex();
        JSONArray list = new JSONArray();
        for (String skinId : targets.keySet()) {
            if (owned != null && owned.containsKey(skinId)) {
                continue;                       // 已拥有的不可再选
            }
            JSONObject skinData = ArknightsApplication.skinTable == null ? null
                    : ArknightsApplication.skinTable.getJSONObject(skinId);
            if (skinData == null) {
                continue;                       // 券池里有、时装表里没有 → 不返回脏数据
            }
            JSONObject displaySkin = skinData.getJSONObject("displaySkin");
            JSONObject cfg = fromFile.get(skinId);
            JSONObject good = new JSONObject(true);
            good.put("charId", skinData.getString("charId"));
            good.put("skinId", skinId);
            good.put("goodId", cfg != null && cfg.getString("goodId") != null
                    ? cfg.getString("goodId") : "SS_" + skinId);
            good.put("slotId", cfg != null && cfg.containsKey("slotId") ? cfg.getIntValue("slotId")
                    : (displaySkin == null ? 0 : displaySkin.getIntValue("sortId")));
            good.put("skinName", cfg != null && cfg.getString("skinName") != null
                    ? cfg.getString("skinName")
                    : (displaySkin == null ? null : displaySkin.getString("skinName")));
            good.put("originPrice", 0);
            good.put("price", 0);
            good.put("discount", 0);
            good.put("currencyUnit", "DIAMOND");
            good.put("desc1", (Object) null);
            good.put("desc2", (Object) null);
            good.put("startDateTime", -1);
            good.put("endDateTime", -1);
            good.put("isRedeem", true);
            list.add(good);
        }
        JSONObject result = new JSONObject(true);
        result.put("goodList", list);
        LOGGER.info("[depot] getVoucherSkinGoodList 返回 {} 件可兑换时装（券 {}）",
                list.size(), itemId == null ? "voucher_skin" : itemId);
        return result;
    }

    /** 时装商店在售表按 skinId 建索引（只用于补齐 goodId/slotId/skinName 展示字段） */
    private static java.util.Map<String, JSONObject> skinGoodIndex() {
        java.util.Map<String, JSONObject> map = new java.util.HashMap<>();
        JSONObject cfg = ArknightsApplication.skinGoodList;
        JSONArray arr = cfg == null ? null : cfg.getJSONArray("goodList");
        if (arr == null) {
            return map;
        }
        for (int i = 0; i < arr.size(); i++) {
            JSONObject g = arr.getJSONObject(i);
            if (g != null && g.getString("skinId") != null) {
                map.put(g.getString("skinId"), g);
            }
        }
        return map;
    }

    /** 时装自选凭证兑换：消耗 1 张券换一件指定时装（账号锁 + 锁内重读） */
    @PostMapping(value = {"/useVoucherSkin"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useVoucherSkin(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody JSONObject JsonBody,
                                     HttpServletResponse response,
                                     HttpServletRequest request) {
        LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /depot/useVoucherSkin body="
                + (JsonBody == null ? "{}" : JsonBody.toJSONString()));
        String itemId = JsonBody == null ? null : JsonBody.getString("itemId");
        String instId = JsonBody == null ? null : JsonBody.getString("instId");
        String skinId = JsonBody == null ? null : JsonBody.getString("skinId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = (Account) Accounts.get(0);
        Long uid = account.getUid();
        // 与 /shop/useVoucherSkin 同口径：账号级锁 + 锁内重读，避免并发请求读到旧存档整份回写
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? (Account) fresh.get(0) : account;
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());
            JSONObject applied = applyUseVoucherSkin(UserSyncData, itemId, instId, skinId);
            if (applied.getString("error") != null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", applied.getString("error"));
                return bad;
            }
            JSONObject modified = applied.getJSONObject("modified");
            if (modified == null) {
                modified = new JSONObject(true);
            }
            JSONArray pmSkin = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(latest.getUid(), UserSyncData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("items", applied.getJSONArray("itemGet"));
            result.put("itemGet", applied.getJSONArray("itemGet"));
            result.put("playerDataDelta", playerDataDelta);
            if (pmSkin != null && !pmSkin.isEmpty()) {
                result.put("pushMessage", pmSkin);
            }
            return result;
        }
    }

    /**
     * 时装自选凭证兑换（纯逻辑，便于离线测试）。
     *
     * <p>校验链与 {@code /shop/useVoucherSkin}（严格版）逐条对齐：
     * <ol>
     *   <li>itemId 的真实类型必须是 {@code VOUCHER_SKIN*}（item_table 优先，缺表回退券池表）；</li>
     *   <li><b>目标 skinId 必须命中该券的允许清单</b>（券池表 {@code itemList}，
     *       经 {@link #voucherSkinAllowed(String, String)} 与 shop 共用同一实现）——
     *       原来的「时装商店在售」口径作废；</li>
     *   <li>单次上限 ≥ 1；</li>
     *   <li>时装表里存在该 skinId；</li>
     *   <li>槽位有余额（instId 对不上时取第一个有余额的槽位，与 shop 一致）；</li>
     *   <li>尚未拥有该时装。</li>
     * </ol>
     */
    public static JSONObject applyUseVoucherSkin(JSONObject UserSyncData, String itemId,
                                                 String instId, String skinId) {
        JSONObject out = new JSONObject(true);
        // ① 真券校验：不能拿任意 itemId 冒充时装自选券
        String itemType = resolveRealItemType(itemId);
        if (!shop.isSkinVoucherType(itemType)) {
            out.put("error", "不是时装自选凭证: " + itemId + " (itemType=" + itemType + ")");
            return out;
        }
        // ② 券的允许清单（与 shop 同一份实现；空清单 = 数据缺失，一律拒绝，不能当「不限」）
        java.util.Map<String, Integer> targets = voucherSkinTargets(itemId);
        if (targets.isEmpty()) {
            out.put("error", "券池数据缺失: " + itemId + "（voucher_detail_table.json 里没有这张券的允许清单）");
            return out;
        }
        if (skinId == null || skinId.isEmpty()) {
            out.put("error", "缺少 skinId");
            return out;
        }
        Integer limit = targets.get(skinId);
        if (limit == null) {
            out.put("error", "该时装不在这张券的可兑换范围内: " + skinId);
            return out;
        }
        if (limit < 1) {
            out.put("error", "这张券不能兑换该时装: " + skinId);
            return out;
        }
        if (ArknightsApplication.skinTable == null
                || ArknightsApplication.skinTable.getJSONObject(skinId) == null) {
            out.put("error", "未知时装: " + skinId);
            return out;
        }
        // ③ 定位券槽位：instId 优先，对不上则取第一个有余额的槽位（官方券位是账号内自增索引）
        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        JSONObject stack = consumable == null ? null : consumable.getJSONObject(itemId);
        JSONObject slot = null;
        String usedInstId = instId;
        if (stack != null) {
            if (instId != null && !instId.isEmpty()) {
                slot = stack.getJSONObject(instId);
            }
            if (slot == null || slot.getIntValue("count") <= 0) {
                for (String key : stack.keySet()) {
                    JSONObject one = stack.getJSONObject(key);
                    if (one != null && one.getIntValue("count") > 0) {
                        slot = one;
                        usedInstId = key;
                        break;
                    }
                }
            }
        }
        if (slot == null || slot.getIntValue("count") <= 0) {
            out.put("error", "没有这张时装自选凭证: " + itemId + "/"
                    + (instId == null ? "?" : instId));
            return out;
        }
        JSONObject skinNode = UserSyncData.getJSONObject("skin");
        if (skinNode == null) {
            skinNode = new JSONObject(true);
            UserSyncData.put("skin", skinNode);
        }
        JSONObject owned = skinNode.getJSONObject("characterSkins");
        if (owned == null) {
            owned = new JSONObject(true);
            skinNode.put("characterSkins", owned);
        }
        if (owned.containsKey(skinId)) {
            out.put("error", "已拥有该时装: " + skinId);
            return out;
        }

        // 扣券（保留 count:0 的槽位，官服口径）
        slot.put("count", slot.getIntValue("count") - 1);
        JSONObject stackDelta = new JSONObject(true);
        stackDelta.put(usedInstId, slot);
        JSONObject consumableDelta = new JSONObject(true);
        consumableDelta.put(itemId, stackDelta);

        // 发皮肤
        long nowTs = ArknightsApplication.getTimestamp();
        owned.put(skinId, 1);
        JSONObject skinTs = skinNode.getJSONObject("skinTs");
        if (skinTs == null) {
            skinTs = new JSONObject(true);
            skinNode.put("skinTs", skinTs);
        }
        skinTs.put(skinId, nowTs);
        JSONObject skinsDelta = new JSONObject(true);
        skinsDelta.put(skinId, 1);
        JSONObject skinTsDelta = new JSONObject(true);
        skinTsDelta.put(skinId, nowTs);

        JSONObject modified = new JSONObject(true);
        modified.put("consumable", consumableDelta);
        JSONObject skinDelta = new JSONObject(true);
        skinDelta.put("characterSkins", skinsDelta);
        skinDelta.put("skinTs", skinTsDelta);
        modified.put("skin", skinDelta);

        JSONArray itemGet = new JSONArray();
        JSONObject one = new JSONObject(true);
        one.put("id", skinId);
        one.put("type", "CHAR_SKIN");
        one.put("count", 1);
        itemGet.add(one);

        out.put("modified", modified);
        out.put("itemGet", itemGet);
        return out;
    }

    /**
     * 时装自选券允许兑换目标 → 单次上限。
     *
     * <p>直接委托 {@code shop.voucherSkinTargets}：{@code /depot} 与 {@code /shop} 两个入口
     * 共用同一份「允许清单」实现，不再各维护一套放行范围。
     */
    public static java.util.Map<String, Integer> voucherSkinTargets(String itemId) {
        return shop.voucherSkinTargets(itemId);
    }

    /**
     * 该券能不能换这件时装：命中允许清单且单次上限 ≥ 1 才算通过。
     * 清单为空、目标未命中、上限 &lt; 1 一律 false（不能当「不限」）。
     */
    public static boolean voucherSkinAllowed(String itemId, String skinId) {
        if (skinId == null || skinId.isEmpty()) {
            return false;
        }
        Integer limit = voucherSkinTargets(itemId).get(skinId);
        return limit != null && limit >= 1;
    }

    /**
     * 券的真实物品类型：优先 item_table.json 的 {@code itemType}，
     * 读不到再回退券池表里登记的 {@code itemType}（被裁剪的表也能判）。
     *
     * <p>用于挡住「把任意 itemId 当券用」的伪造请求。
     *
     * @return 真实类型；两处都读不到返回 null
     */
    public static String resolveRealItemType(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        JSONObject itemMeta = ArknightsApplication.itemTable == null ? null
                : ArknightsApplication.itemTable.getJSONObject(itemId);
        if (itemMeta != null) {
            String type = itemMeta.getString("itemType");
            if (type != null && !type.isEmpty()) {
                return type;
            }
        }
        JSONObject voucher = VoucherTable.get(itemId);
        String type = voucher == null ? null : voucher.getString("itemType");
        return (type == null || type.isEmpty()) ? null : type;
    }

    /** 是不是「券类」物品（VOUCHER_* / 自选券 / 材料发放券 / 月卡券） */
    public static boolean isVoucherItemType(String itemType) {
        if (itemType == null) {
            return false;
        }
        String type = itemType.trim().toUpperCase(java.util.Locale.ROOT);
        return type.startsWith("VOUCHER")
                || "OPTIONAL_VOUCHER_PICK".equals(type)
                || "MATERIAL_ISSUE_VOUCHER".equals(type)
                || "MCARD_VOUCHER".equals(type);
    }

    /**
     * 自选券允许的兑换目标 → 单次可选数量上限。
     *
     * <p>数据源：{@code voucher_detail_table.json} 的 {@code vouchers.<itemId>.itemList}，
     * 每条 {@code {id,count,type}} 表示「可以换 {@code id}，单次最多 {@code count} 个」
     * （官方数据里 count 恒为 1：换整件时装 / 整名干员 / 1 份材料）。
     *
     * @return 空 Map 表示这张券没有任何允许目标（调用方必须按拒绝处理，不能当成「不限」）
     */
    public static java.util.Map<String, Integer> allowedUnitCount(String itemId) {
        java.util.Map<String, Integer> out = new java.util.LinkedHashMap<>();
        JSONArray list = VoucherTable.itemList(itemId);
        if (list == null) {
            return out;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject entry = list.getJSONObject(i);
            if (entry == null) {
                continue;
            }
            String targetId = entry.getString("id");
            if (targetId == null || targetId.isEmpty()) {
                continue;
            }
            int limit = entry.getIntValue("count");
            out.merge(targetId, limit <= 0 ? 1 : limit, Math::max);
        }
        return out;
    }

    /** 券的自选件数（官方 pickNum；缺省 1） */
    static int pickNumOf(String itemId) {
        JSONObject meta = VoucherTable.get(itemId);
        int pickNum = meta == null ? 0 : meta.getIntValue("pickNum");
        return pickNum <= 0 ? 1 : pickNum;
    }

    /**
     * 自选券的选择合法性校验：目标必须在允许清单内，且单次数量不超过清单登记的上限，
     * 件数不超过 pickNum × 本次开的券数。
     *
     * @return 不合法原因；通过返回 null
     */
    private static String checkChoicesAllowed(String itemId, JSONArray choices, int voucherCount) {
        java.util.Map<String, Integer> allowed = allowedUnitCount(itemId);
        if (allowed.isEmpty()) {
            return "券池数据缺失: " + itemId + "（voucher_detail_table.json 里没有 itemList）";
        }
        long maxPicks = (long) pickNumOf(itemId) * Math.max(1, voucherCount);
        if (choices.size() > maxPicks) {
            return "一次最多自选 " + maxPicks + " 项: " + itemId + "，请求 " + choices.size() + " 项";
        }
        for (int i = 0; i < choices.size(); i++) {
            JSONObject choice = choices.getJSONObject(i);
            String targetId = choice == null ? null : choice.getString("id");
            Integer limit = allowed.get(targetId);
            if (limit == null) {
                return "这个券换不了 " + targetId;
            }
            int want = choice.getIntValue("count");
            if (want <= 0) {
                want = 1;
            }
            if (want > limit) {
                return "换 " + targetId + " 的数量超限: 单次最多 " + limit + "，请求 " + want;
            }
        }
        return null;
    }

    private static JSONObject validTimeInfo() {
        JSONObject t = new JSONObject(true);
        t.put("startTs", -1);
        t.put("endTs", -1);
        return t;
    }

    private static boolean containsId(JSONArray allowed, String id) {
        for (int i = 0; i < allowed.size(); i++) {
            if (id != null && id.equals(allowed.getJSONObject(i).getString("id"))) {
                return true;
            }
        }
        return false;
    }

    private static String typeOf(JSONArray allowed, String id) {
        if (allowed != null) {
            for (int i = 0; i < allowed.size(); i++) {
                JSONObject e = allowed.getJSONObject(i);
                if (id != null && id.equals(e.getString("id"))) {
                    return e.getString("type");
                }
            }
        }
        return "MATERIAL";
    }

    private static JSONObject pickFromPool(JSONArray pool, JSONObject userData) {
        JSONObject byGroup = new JSONObject(true);
        for (int i = 0; i < pool.size(); i++) {
            JSONObject e = pool.getJSONObject(i);
            String gid = e.getString("groupId") == null ? "1" : e.getString("groupId");
            JSONArray arr = byGroup.getJSONArray(gid);
            if (arr == null) {
                arr = new JSONArray();
                byGroup.put(gid, arr);
            }
            arr.add(e);
        }
        java.util.List<String> gids = new java.util.ArrayList<>(byGroup.keySet());
        String gid = gids.get(ThreadLocalRandom.current().nextInt(gids.size()));
        JSONArray arr = byGroup.getJSONArray(gid);
        return arr.getJSONObject(ThreadLocalRandom.current().nextInt(arr.size()));
    }
}
