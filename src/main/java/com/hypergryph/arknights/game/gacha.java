package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.file.IOTools;
import com.hypergryph.arknights.core.pojo.Account;

import java.sql.PseudoColumnUsage;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;
import static com.hypergryph.arknights.core.work.consumableNumberG.getInnerNumber;
import static com.hypergryph.arknights.core.work.consumableNumberG.getInnerObject;
import static com.hypergryph.arknights.core.work.processArray.handleTenGachaCould;
import static com.hypergryph.arknights.core.work.processArray.handleTenGachaItem;

@RestController
@RequestMapping("/gacha")
public class gacha {
    private final ArknightsApplication arknightsApplication;

    public gacha(ArknightsApplication arknightsApplication) {
        this.arknightsApplication = arknightsApplication;
    }

    @PostMapping("/syncNormalGacha")
    public JSONObject syncNormalGacha(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /gacha/syncNormalGacha");
        ArknightsApplication.LOGGER.info("syncNG" + JsonBody);

        if (checkAccount(secret)) {
            List<Account> accounts = userDao.queryAccountBySecret(secret);

            Account account = accounts.get(0);
            JSONObject userData = JSONObject.parseObject(account.getUser());
            JSONObject result = new JSONObject();
            JSONObject playerDataDelta = new JSONObject();
            JSONObject modified = new JSONObject();
            modified.put("recruit", userData.get("recruit"));
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject());
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
        else {
            createError(secret, response);
        }

        return new JSONObject();
    }

    @PostMapping("/normalGacha")
    public JSONObject normalGacha(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /gacha/normalGacha");
        ArknightsApplication.LOGGER.info("normalG:" + jsonBody);

        if (checkAccount(secret)) {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            Account account = accounts.get(0);

            // 获取请求参数
            int slotId = jsonBody.getIntValue("slotId");
            JSONArray tagList = jsonBody.getJSONArray("tagList");
            int duration = jsonBody.getIntValue("duration");
            int specialTagId = jsonBody.getIntValue("specialTagId");

            // 读取用户数据
            JSONObject userData = JSONObject.parseObject(account.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject recruitSlot = userData.getJSONObject("recruit")
                    .getJSONObject("normal")
                    .getJSONObject("slots")
                    .getJSONObject(String.valueOf(slotId));

            // 检查招募许可
            int recruitLicense = userData.getJSONObject("status").getIntValue("recruitLicense");
            if (recruitLicense <= 0) {
                response.setStatus(400);
                return createErrorResponse(400, "招募许可不足");
            }

            // 更新招募信息
            long currentTime = System.currentTimeMillis() / 1000;
            recruitSlot.put("state", 2);
            recruitSlot.put("selectTags", createSelectTags(tagList));
            recruitSlot.put("startTs", currentTime);
            recruitSlot.put("durationInSec", duration);
            recruitSlot.put("maxFinishTs", currentTime + duration);
            recruitSlot.put("realFinishTs", currentTime + duration);
            recruitSlot.put("specialTagId", specialTagId);

            // 更新招募许可数量
            userData.getJSONObject("status").put("recruitLicense", recruitLicense - 1);

            // 保存用户数据
        com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "NormalGacha", 1);
            userDao.setUserData(account.getUid(), userData);

            // 构建响应
            JSONObject result = new JSONObject();
            JSONObject playerDataDelta = new JSONObject();
            JSONObject modified = new JSONObject();
            modified.put("recruit", userData.getJSONObject("recruit"));
            modified.put("status", userData.getJSONObject("status"));
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject());
            result.put("playerDataDelta", playerDataDelta);

            return result;
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping("/finishNormalGacha")
    public JSONObject finishNormalGacha(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /gacha/finishNormalGacha");
        ArknightsApplication.LOGGER.info("finishNG:" + jsonBody);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return createErrorResponse(400, "服务器维护中");
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return createErrorResponse(2, "账户验证失败");
        }

        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            return createErrorResponse(403, "账号已被封禁");
        }

        int slotId = jsonBody.getIntValue("slotId");
        JSONObject userData = JSONObject.parseObject(account.getUser());

        // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
        String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
        JSONObject slots = userData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots");
        JSONObject recruitSlot = slots == null ? null : slots.getJSONObject(String.valueOf(slotId));
        if (recruitSlot == null) {
            response.setStatus(400);
            return createErrorResponse(5754, "recruit_slot_not_found: " + slotId);
        }
        int slotState = recruitSlot.getIntValue("state");
        if (slotState != 2 && slotState != 3) {
            response.setStatus(400);
            return createErrorResponse(5754, "recruit_slot_state_error: state=" + slotState);
        }
        JSONArray selectTags = recruitSlot.getJSONArray("selectTags");
        // 招募时长决定稀有度区间；满 9 小时 + 资深/高级资深干员 tag 会触发保底。
        // durationInSec 由 /gacha/normalGacha 写入，异常值按 1 小时处理。
        int durationSec = recruitSlot.getIntValue("durationInSec");
        if (durationSec <= 0) {
            durationSec = 3600;
        }

        JSONObject gachaResult = performNormalGacha(userData, selectTags, durationSec);

        updateUserAfterNormalGacha(userData, gachaResult, slotId);
        com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "BoostNormalGacha", 1);
        userDao.setUserData(account.getUid(), userData);

        // 4) 构建响应
        //    客户端 FinishNormalGachaResponse = { int result; GachaResult charGet; }
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("charGet", gachaResult);

        JSONObject modified = new JSONObject(true);
        modified.put("recruit", userData.getJSONObject("recruit"));
        modified.put("status", userData.getJSONObject("status"));
        modified.put("troop", userData.getJSONObject("troop"));
        // building.chars 也会新增角色，inventory 里有潜能材料，必须一并下发
        modified.put("building", userData.getJSONObject("building"));
        modified.put("inventory", userData.getJSONObject("inventory"));

        JSONObject playerDataDelta = new JSONObject(true);
        // 实时重算任务并把 mission/openServerV3 增量带给客户端
        com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", playerDataDelta);

        ArknightsApplication.LOGGER.info("[gacha] finishNormalGacha slot={} -> {} (isNew={})",
                slotId, gachaResult.getString("charId"), gachaResult.getBooleanValue("isNew"));
        return result;
    }

    @PostMapping("/boostNormalGacha")
    public JSONObject boostNormalGacha(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody JSONObject jsonBody,
                                       HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + clientIp + "] /gacha/boostNormalGacha");
        ArknightsApplication.LOGGER.info("boostNG:" + jsonBody);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return createErrorResponse(400, "服务器维护中");
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return createErrorResponse(2, "账户验证失败");
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            return createErrorResponse(403, "账号已被封禁");
        }

        int slotId = jsonBody.getIntValue("slotId");

        JSONObject userData = JSONObject.parseObject(account.getUser());
        // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
        String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
        JSONObject slots = userData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots");
        JSONObject recruitSlot = slots == null ? null : slots.getJSONObject(String.valueOf(slotId));
        if (recruitSlot == null) {
            response.setStatus(400);
            return createErrorResponse(5754, "recruit_slot_not_found: " + slotId);
        }
        int slotState = recruitSlot.getIntValue("state");
        if (slotState != 2) {
            response.setStatus(400);
            return createErrorResponse(5755, "recruit_slot_not_busy: state=" + slotState);
        }

        boolean lenient = true;
        try {
            lenient = ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug");
        } catch (Exception ignored) {
        }

        JSONObject status = userData.getJSONObject("status");
        int ticket = status.getIntValue("instantFinishTicket");

        if (ticket > 0) {
            status.put("instantFinishTicket", ticket - 1);
        } else if (!lenient) {
            response.setStatus(400);
            return createErrorResponse(5012, "no instant finish ticket");
        } else {
            ArknightsApplication.LOGGER.warn("[gacha] 没有加急许可但 debug 放行加速: slot={}", slotId);
        }

        // 加速：直接进入可领取状态
        long now = ArknightsApplication.getTimestamp();
        recruitSlot.put("state", 3);                 // State.FAST_FINISH
        recruitSlot.put("realFinishTs", now);
        if (recruitSlot.getLongValue("maxFinishTs") > now) {
            recruitSlot.put("maxFinishTs", now);
        }

        userDao.setUserData(account.getUid(), userData);

        JSONObject modified = new JSONObject(true);
        modified.put("recruit", userData.getJSONObject("recruit"));
        modified.put("status", status);
        JSONObject playerDataDelta = new JSONObject(true);
        // 实时重算任务并把 mission/openServerV3 增量带给客户端
        com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("playerDataDelta", playerDataDelta);
        ArknightsApplication.LOGGER.info("[gacha] boostNormalGacha slot={} 完成，剩余加急许可={}",
                slotId, status.getIntValue("instantFinishTicket"));
        return result;
    }

    private static JSONArray randomRecruitTags(int count) {
        JSONArray pool = gachaTags();
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            JSONObject t = pool.getJSONObject(i);
            if (t != null && t.containsKey("tagId")) {
                ids.add(t.getIntValue("tagId"));
            }
        }
        Collections.shuffle(ids);
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(count, ids.size()); i++) {
            out.add(ids.get(i));
        }
        return out;
    }

    private static void resetRecruitSlot(JSONObject slot) {
        slot.put("state", 1);
        slot.put("tags", randomRecruitTags(5));
        slot.put("selectTags", new JSONArray());
        slot.put("startTs", -1);
        slot.put("durationInSec", -1);
        slot.put("maxFinishTs", -1);
        slot.put("realFinishTs", -1);
    }

    private JSONObject recruitSlotDelta(JSONObject userData, int slotId) {
        JSONObject result = new JSONObject(true);
        JSONObject modified = new JSONObject(true);
        modified.put("recruit", userData.getJSONObject("recruit"));
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping("/cancelNormalGacha")
    public JSONObject cancelNormalGacha(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        int slotId = jsonBody.getIntValue("slotId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /gacha/cancelNormalGacha slotId=" + slotId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        JSONObject userData = JSONObject.parseObject(account.getUser());
        JSONObject slots = userData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots");
        JSONObject slot = slots == null ? null : slots.getJSONObject(String.valueOf(slotId));
        if (slot == null) {
            return createErrorResponse(5754, "recruit_slot_not_found: " + slotId);
        }
        resetRecruitSlot(slot);
        userDao.setUserData(account.getUid(), userData);
        ArknightsApplication.LOGGER.info("[gacha] 取消招募 slot={}，标签重置为 {}", slotId, slot.getJSONArray("tags"));
        return recruitSlotDelta(userData, slotId);
    }

    @PostMapping("/refreshTags")
    public JSONObject refreshTags(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        int slotId = jsonBody.getIntValue("slotId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /gacha/refreshTags slotId=" + slotId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        JSONObject userData = JSONObject.parseObject(account.getUser());
        JSONObject slots = userData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots");
        JSONObject slot = slots == null ? null : slots.getJSONObject(String.valueOf(slotId));
        if (slot == null) {
            return createErrorResponse(5754, "recruit_slot_not_found: " + slotId);
        }
        JSONArray tags = randomRecruitTags(5);

        JSONObject hireNode = null;
        JSONObject bldgForHire = userData.getJSONObject("building");
        JSONObject roomsForHire = bldgForHire == null ? null : bldgForHire.getJSONObject("rooms");
        JSONObject hire = roomsForHire == null ? null : roomsForHire.getJSONObject("HIRE");
        if (hire != null && !hire.isEmpty()) {
            String hireSlot = new ArrayList<>(hire.keySet()).get(0);
            hireNode = hire.getJSONObject(hireSlot);
            if (hireNode != null && hireNode.getIntValue("refreshCount") <= 0) {
                return createErrorResponse(5754, "联络点数不足: 办公室没有可用的招募标签刷新次数");
            }
        }
        if (hireNode != null) {
            int left = Math.max(0, hireNode.getIntValue("refreshCount") - 1);
            hireNode.put("refreshCount", left);
            ArknightsApplication.LOGGER.info("[gacha] 刷新标签消耗办公室联络点数，剩 {} 次", left);
        }

        slot.put("tags", tags);
        if (slot.getIntValue("state") != 2 && slot.getIntValue("state") != 3) {
            slot.put("state", 1);
            slot.put("selectTags", new JSONArray());
        }
        userDao.setUserData(account.getUid(), userData);

        JSONObject result = recruitSlotDelta(userData, slotId);
        JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
        JSONObject building = userData.getJSONObject("building");
        if (building != null) {
            JSONObject b = new JSONObject(true);
            b.put("roomSlots", building.getJSONObject("roomSlots"));
            b.put("rooms", building.getJSONObject("rooms"));
            b.put("chars", building.getJSONObject("chars"));
            b.put("status", building.getJSONObject("status"));
            modified.put("building", b);
        }
        JSONObject eventDelta = new JSONObject(true);
        JSONObject ev = userData.getJSONObject("event");
        eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
        modified.put("event", eventDelta);
        ArknightsApplication.LOGGER.info("[gacha] 刷新标签 slot={} → {}", slotId, tags);
        return result;
    }

    @PostMapping("/getPoolDetail")
    public JSONObject getPoolDetail(@RequestBody JSONObject jsonBody, HttpServletResponse response) {
        String poolId = jsonBody.getString("poolId");
        String poolPath = "data/gacha/" + poolId + ".json";
        ArknightsApplication.LOGGER.info("getPoolD:" + jsonBody);


        JSONObject poolData = IOTools.ReadJsonFile(poolPath);
        if (poolData == null) {
            response.setStatus(500);
            return createErrorResponse(500, "卡池数据读取失败");
        }

        return poolData;
    }

    @PostMapping("/advancedGacha")
    public JSONObject advancedGacha(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /gacha/advancedGacha");
        ArknightsApplication.LOGGER.info("advanceG:" + jsonBody);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return createErrorResponse(400, "服务器维护中");
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return createErrorResponse(2, "账户验证失败");
        }

        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            return createErrorResponse(403, "账号已被封禁");
        }

        String poolId = jsonBody.getString("poolId");
        int useTkt = jsonBody.getIntValue("useTkt");
        int diamondCost = poolId.startsWith("BOOT") ? 380 : 600;
        String itemId = "gachaTicket";
        if (jsonBody.getString("itemId") != null) {
            itemId = jsonBody.getString("itemId");
        }
        // 每池抽卡状态（gacha.normal / gacha.limit 下的 PlayerGachaPer）统一在
        // performAdvancedGacha 内更新：本方法这里的写入会被它内部的 setUserData 覆盖（死代码），
        // 且旧的 defaultGacha 是同一个对象实例 put 到多个池，会造成别名污染。
        return performAdvancedGacha(account, poolId, itemId, diamondCost, 1, useTkt, response, new JSONArray());
    }

    @PostMapping("/tenAdvancedGacha")
    public JSONObject tenAdvancedGacha(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /gacha/tenAdvancedGacha");
        ArknightsApplication.LOGGER.info("TAG:" + jsonBody);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return createErrorResponse(400, "服务器维护中");
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return createErrorResponse(2, "账户验证失败");
        }

        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            return createErrorResponse(403, "账号已被封禁");
        }

        String poolId = jsonBody.getString("poolId");
        int useTkt = jsonBody.getIntValue("useTkt");
        JSONArray itemList = jsonBody.getJSONArray("itemList");
        int diamondCost = poolId.startsWith("BOOT") ? 380 : 600;

        return performAdvancedGacha(account, poolId, "tenGachaTicket", diamondCost, 10, useTkt, response, itemList);
    }

    @GetMapping("/activity")
    public JSONObject activity(@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /activity");
        ArknightsApplication.LOGGER.info("/gache/activity:" + jsonBody);
        return new JSONObject();
    }

    @PostMapping(
            value = {"choosePoolUp"}
    )
    public JSONObject choosePoolUp(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /choosePoolUp");
        // TODO: 待实现（暂返回成功，避免 500）
        JSONObject result = new JSONObject();
        result.put("result", 0);
        return result;
    }

    private JSONObject createErrorResponse(int code, String message) {
        JSONObject result = new JSONObject();
        result.put("result", code);
        result.put("msg", message);
        result.put("message", "server error");
        return result;
    }

    private JSONArray createSelectTags(JSONArray tagList) {
        JSONArray selectTags = new JSONArray();
        for (int i = 0; i < tagList.size(); i++) {
            JSONObject tag = new JSONObject();
            tag.put("pick", 1);
            tag.put("tagId", tagList.getString(i));
            selectTags.add(tag);
        }
        return selectTags;
    }

    private static final int RECRUIT_FULL_DURATION_SEC = 9 * 3600;

    private static final int TAG_TOP_OPERATOR = 11;   // 高级资深干员 -> rarityRank 5（6★）
    private static final int TAG_SENIOR = 14;         // 资深干员     -> rarityRank 4（5★）

    private static JSONObject GACHA_TABLE;

    private static synchronized JSONObject gachaTable() {
        if (GACHA_TABLE == null) {
            try {
                GACHA_TABLE = IOTools.ReadJsonFile(
                        System.getProperty("user.dir") + "/data/excel/gacha_table.json");
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[gacha] 读取 gacha_table.json 失败: {}", e.toString());
            }
            if (GACHA_TABLE == null) {
                GACHA_TABLE = new JSONObject();
            }
        }
        return GACHA_TABLE;
    }

    private static JSONArray gachaTags() {
        JSONArray tags = gachaTable().getJSONArray("gachaTags");
        return tags == null ? new JSONArray() : tags;
    }

    private static Integer forcedRarity(Set<Integer> tagIds, int durationSec) {
        if (tagIds == null || tagIds.isEmpty() || durationSec < RECRUIT_FULL_DURATION_SEC) {
            return null;
        }
        if (tagIds.contains(TAG_TOP_OPERATOR)) {
            return 5;                       // 6★
        }
        if (tagIds.contains(TAG_SENIOR)) {
            return 4;                       // 5★
        }
        return null;
    }

    private static int[] rarityRangeByDuration(int durationSec) {
        int minutes = Math.max(10, durationSec / 60);
        JSONObject table = gachaTable().getJSONObject("recruitRarityTable");
        int min = 0;
        int max = 4;
        if (table != null && !table.isEmpty()) {
            JSONObject entry = table.getJSONObject(String.valueOf(minutes));
            if (entry == null) {
                int best = -1;
                for (String k : table.keySet()) {
                    try {
                        int kv = Integer.parseInt(k);
                        if (kv <= minutes && kv > best) {
                            best = kv;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (best > 0) {
                    entry = table.getJSONObject(String.valueOf(best));
                }
            }
            if (entry != null) {
                min = entry.getIntValue("rarityStart");
                max = entry.getIntValue("rarityEnd");
            }
        }
        return new int[]{min, max};
    }

    private static String tagNameOf(int tagId) {
        JSONArray tags = gachaTags();
        for (int i = 0; i < tags.size(); i++) {
            JSONObject t = tags.getJSONObject(i);
            if (t != null && t.getIntValue("tagId") == tagId) {
                return t.getString("tagName");
            }
        }
        return null;
    }

    private static JSONArray filterPoolByRarity(JSONArray perAvailList, int min, int max, Integer forced) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < perAvailList.size(); i++) {
            JSONObject bucket = perAvailList.getJSONObject(i);
            int rank = bucket.getIntValue("rarityRank");
            if (forced != null) {
                if (rank != forced) {
                    continue;
                }
            } else if (rank < min || rank > max) {
                continue;
            }
            out.add(bucket);
        }
        return out;
    }

    private static Set<Integer> tagIdSet(JSONArray selectTags) {
        Set<Integer> ids = new HashSet<>();
        if (selectTags != null) {
            for (int i = 0; i < selectTags.size(); i++) {
                JSONObject t = selectTags.getJSONObject(i);
                if (t != null) {
                    ids.add(t.getIntValue("tagId"));
                }
            }
        }
        return ids;
    }

    /** 刷新一个招募位的 5 个 tag（客户端 SlotModel.tags 是 int 数组） */
    private JSONArray rollRecruitTags() {
        JSONArray all = gachaTags();
        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            ids.add(all.getJSONObject(i).getIntValue("tagId"));
        }
        Collections.shuffle(ids);
        JSONArray out = new JSONArray();
        for (int i = 0; i < Math.min(5, ids.size()); i++) {
            out.add(ids.get(i));
        }
        return out;
    }

    /** 职业 tag（1~8）→ character_table.profession */
    private static final Map<Integer, String> PROFESSION_TAG = Map.of(
            1, "WARRIOR",    // 近卫干员
            2, "SNIPER",     // 狙击干员
            3, "TANK",       // 重装干员
            4, "MEDIC",      // 医疗干员
            5, "SUPPORT",    // 辅助干员
            6, "CASTER",     // 术师干员
            7, "SPECIAL",    // 特种干员
            8, "PIONEER");   // 先锋干员

    private static boolean charMatchesTag(String charId, int tagId, String tagName) {
        JSONObject ch = ArknightsApplication.characterJson.getJSONObject(charId);
        if (ch == null) {
            return false;
        }
        String prof = PROFESSION_TAG.get(tagId);
        if (prof != null) {
            return prof.equals(ch.getString("profession"));
        }
        switch (tagId) {
            case 9: {                       // 近战位
                String p = ch.getString("position");
                return "MELEE".equals(p) || "ALL".equals(p);
            }
            case 10: {                      // 远程位
                String p = ch.getString("position");
                return "RANGED".equals(p) || "ALL".equals(p);
            }
            case 11:                        // 高级资深干员 = 6★
                return "TIER_6".equals(ch.getString("rarity"));
            case 14:                        // 资深干员 = 5★
                return "TIER_5".equals(ch.getString("rarity"));
            case 1012:                      // 男性干员：数据里没有 gender，视为不限制
            case 1013:                      // 女性干员
            case 29:                        // 元素：tagList 里没有，视为不限制
                return true;
            default: {
                JSONArray tagList = ch.getJSONArray("tagList");
                return tagList != null && tagName != null && tagList.contains(tagName);
            }
        }
    }

    private JSONArray filterRecruitPool(JSONArray perAvailList, JSONArray selectTags) {
        Set<Integer> wantedIds = tagIdSet(selectTags);
        if (wantedIds.isEmpty()) {
            return perAvailList;
        }
        if (wantedIds.contains(TAG_TOP_OPERATOR)) {
            wantedIds.remove(TAG_SENIOR);
        }

        JSONArray out = new JSONArray();
        int kept = 0;
        for (int i = 0; i < perAvailList.size(); i++) {
            JSONObject bucket = perAvailList.getJSONObject(i);
            JSONArray ids = bucket.getJSONArray("charIdList");
            if (ids == null) {
                continue;
            }
            JSONArray keptIds = new JSONArray();
            for (int j = 0; j < ids.size(); j++) {
                String cid = ids.getString(j);
                boolean ok = true;
                for (Integer tagId : wantedIds) {
                    if (!charMatchesTag(cid, tagId, tagNameOf(tagId))) {
                        ok = false;
                        break;
                    }
                }
                if (ok) {
                    keptIds.add(cid);
                }
            }
            if (keptIds.isEmpty()) {
                continue;
            }
            JSONObject nb = JSONObject.parseObject(bucket.toJSONString());
            nb.put("charIdList", keptIds);
            out.add(nb);
            kept += keptIds.size();
        }
        if (kept == 0) {
            ArknightsApplication.LOGGER.info("[gacha] tag {} 无匹配角色，退回全池", wantedIds);
            return perAvailList;
        }
        ArknightsApplication.LOGGER.info("[gacha] tag {} 过滤后剩 {} 个角色", wantedIds, kept);
        return out;
    }

    private JSONObject performNormalGacha(JSONObject userData, JSONArray selectTags, int durationSec) {
        JSONObject troop = userData.getJSONObject("troop");
        if (troop == null) {
            troop = new JSONObject(true);
            userData.put("troop", troop);
        }
        JSONObject chars = troop.getJSONObject("chars");
        if (chars == null) {
            chars = new JSONObject(true);
            troop.put("chars", chars);
        }

        // 注意：基建干员在 userData.building.chars，
        // 不是 troop.building.chars（那个路径不存在，会 NPE）
        JSONObject building = userData.getJSONObject("building");
        if (building == null) {
            building = new JSONObject(true);
            userData.put("building", building);
        }
        JSONObject buildingChars = building.getJSONObject("chars");
        if (buildingChars == null) {
            buildingChars = new JSONObject(true);
            building.put("chars", buildingChars);
        }
        JSONArray allPool = ArknightsApplication.normalGachaData.getJSONObject("detailInfo")
                .getJSONObject("availCharInfo")
                .getJSONArray("perAvailList");

        // ① 先按勾选的 tag 过滤
        JSONArray tagged = filterRecruitPool(allPool, selectTags);

        // ② 再按「招募时长区间 + 满 9 小时的特殊 tag 保底」过滤稀有度
        Set<Integer> tagIds = tagIdSet(selectTags);
        int[] range = rarityRangeByDuration(durationSec);
        Integer forced = forcedRarity(tagIds, durationSec);
        JSONArray availCharInfo = filterPoolByRarity(tagged, range[0], range[1], forced);

        if (forced != null) {
            ArknightsApplication.LOGGER.info("[gacha] 满 9 小时 + 特殊 tag {} → 保底 rarityRank {}",
                    forced == 5 ? "高级资深干员" : "资深干员", forced);
        } else {
            ArknightsApplication.LOGGER.info("[gacha] 时长 {}s → rarityRank {}-{}", durationSec, range[0], range[1]);
        }

        if (availCharInfo.isEmpty()) {
            // 兜底顺序很重要：
            //   时长决定的稀有度区间是硬规则（1 小时不可能出 6★），
            //   tag 只是玩家的选择 → 先放宽 tag，保留稀有度约束。
            availCharInfo = filterPoolByRarity(allPool, range[0], range[1], forced);
            if (availCharInfo.isEmpty()) {
                availCharInfo = allPool;
                ArknightsApplication.LOGGER.info("[gacha] tag/稀有度过滤后为空，已回退全池");
            } else {
                ArknightsApplication.LOGGER.info("[gacha] tag 过滤后为空，已放宽 tag、保留稀有度（剩 {} 档）",
                        availCharInfo.size());
            }
        }

        // 构建概率数组
        List<JSONObject> randomRankList = new ArrayList<>();
        for (int i = 0; i < availCharInfo.size(); i++) {
            JSONObject charInfo = availCharInfo.getJSONObject(i);
            int totalPercent = (int)(charInfo.getDoubleValue("totalPercent") * 100);
            int rarityRank = charInfo.getIntValue("rarityRank");

            JSONObject rankObj = new JSONObject();
            rankObj.put("rarityRank", rarityRank);
            rankObj.put("index", i);

            for (int j = 0; j < totalPercent; j++) {
                randomRankList.add(rankObj);
            }
        }

        // 随机选择
        Collections.shuffle(randomRankList);
        JSONObject selectedRank = randomRankList.get(new Random().nextInt(randomRankList.size()));
        JSONArray charIdList = availCharInfo.getJSONObject(selectedRank.getIntValue("index"))
                .getJSONArray("charIdList");
        // 注意：charIdList 是 normalGacha.json 里的共享数组，直接 shuffle 会污染全局静态数据
        List<String> charPool = new ArrayList<>(charIdList.size());
        for (int i = 0; i < charIdList.size(); i++) {
            charPool.add(charIdList.getString(i));
        }
        Collections.shuffle(charPool);
        String charId = charPool.get(new Random().nextInt(charPool.size()));

        // 检查是否已有该角色
        int charInstId = 0;
        for (String key : chars.keySet()) {
            if (chars.getJSONObject(key).getString("charId").equals(charId)) {
                charInstId = Integer.parseInt(key);
                break;
            }
        }

        JSONObject result = new JSONObject();
        JSONArray itemGet = new JSONArray();
        boolean isNew = charInstId == 0;

        if (isNew) {
            // 新角色处理
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "GainTeamChar", 1);
            Pattern pattern = Pattern.compile("char_(\\d+)_");
            Matcher matcher = pattern.matcher(charId);
            ArknightsApplication.LOGGER.info("rewardSId:" + charId);

            int CharId = 0;
            if (matcher.find()) {
                CharId = Integer.parseInt(matcher.group(1));
                ArknightsApplication.LOGGER.info("提取到的数字是: " + CharId);
            } else {
                ArknightsApplication.LOGGER.info("未匹配到数字");
            }
            charInstId = CharId;
            JSONObject newChar = createNewCharacter(charId, charInstId);
            chars.put(String.valueOf(charInstId), newChar);

            // 添加基建数据
            JSONObject buildingChar = createBuildingCharacter(charId);
            buildingChars.put(String.valueOf(charInstId), buildingChar);

            // 添加获得物品
            JSONObject hggShard = new JSONObject();
            hggShard.put("type", "HGG_SHD");
            hggShard.put("id", "4004");
            hggShard.put("count", 1);
            itemGet.add(hggShard);

            // 更新库存
            userData.getJSONObject("status").put("hggShard",
                    userData.getJSONObject("status").getIntValue("hggShard") + 1);

            // 更新角色组
            JSONObject charGroup = new JSONObject();
            charGroup.put("favorPoint", 0);
            userData.getJSONObject("troop").getJSONObject("charGroup").put(charId, charGroup);
        } else {
            // 重复角色处理
            JSONObject existingChar = chars.getJSONObject(String.valueOf(charInstId));
            int rarity = selectedRank.getIntValue("rarityRank");
            int potentialRank = existingChar.getIntValue("potentialRank");

            // 根据稀有度添加物品
            JSONObject shardItem = new JSONObject();
            if (rarity <= 3) {
                shardItem.put("type", "LGG_SHD");
                shardItem.put("id", "4005");
                shardItem.put("count", rarity == 3 ? 30 : (rarity == 2 ? 5 : 1));
                userData.getJSONObject("status").put("lggShard",
                        userData.getJSONObject("status").getIntValue("lggShard") +
                                shardItem.getIntValue("count"));
            } else {
                shardItem.put("type", "HGG_SHD");
                shardItem.put("id", "4004");
                shardItem.put("count", rarity == 5 ?
                        (potentialRank < 5 ? 10 : 15) :
                        (potentialRank < 5 ? 5 : 8));
                userData.getJSONObject("status").put("hggShard",
                        userData.getJSONObject("status").getIntValue("hggShard") +
                                shardItem.getIntValue("count"));
            }
            itemGet.add(shardItem);

            // 添加潜能
            JSONObject potentialItem = new JSONObject();
            potentialItem.put("type", "MATERIAL");
            potentialItem.put("id", "p_" + charId);
            potentialItem.put("count", 1);
            itemGet.add(potentialItem);
            userData.getJSONObject("inventory").put("p_" + charId,
                    userData.getJSONObject("inventory").getIntValue("p_" + charId) + 1);
        }

        // GachaResult.potent = {delta, now}；本实现不自动提升潜能，delta 如实报 0
        JSONObject nowChar = chars.getJSONObject(String.valueOf(charInstId));
        int nowPotential = nowChar == null ? 0 : nowChar.getIntValue("potentialRank");
        JSONObject potent = new JSONObject(true);
        potent.put("delta", 0);
        potent.put("now", nowPotential);

        result.put("charId", charId);
        result.put("charInstId", charInstId);
        result.put("isNew", isNew);          // 客户端 GachaResult.isNew 是 bool
        result.put("itemGet", itemGet);
        result.put("potent", potent);

        return result;
    }

    private JSONObject createNewCharacter(String charId, int instId) {

        JSONArray skilsArray = ArknightsApplication.characterJson.getJSONObject(charId).getJSONArray("skills");
        JSONArray skils = new JSONArray();
        for (int i = 0; i < skilsArray.size(); i++) {
            JSONObject new_skils = new JSONObject(true);
            new_skils.put("skillId", skilsArray.getJSONObject(i).getString("skillId"));
            new_skils.put("state", 0);
            new_skils.put("specializeLevel", 0);
            new_skils.put("completeUpgradeTime", -1);

            if (skilsArray.getJSONObject(i).getJSONObject("unlockCond").getString("phase").equals("PHASE_0")) {
                new_skils.put("unlock", 1);
            } else {
                new_skils.put("unlock", 0);
            }

            skils.add(new_skils);
        }
        JSONObject charData = new JSONObject();
        charData.put("charId", charId);
        charData.put("instId", instId);
        charData.put("level", 1);
        charData.put("exp", 0);
        charData.put("evolvePhase", 0);
        charData.put("favorPoint", 0);
        charData.put("potentialRank", 0);
        charData.put("mainSkillLvl", 1);
        charData.put("skin", charId + "#1");
        charData.put("gainTime", System.currentTimeMillis() / 1000);

        // 初始化技能
        JSONArray skills = new JSONArray();
        JSONObject charInfo = ArknightsApplication.characterJson.getJSONObject(charId);
        for (Object skillObj : charInfo.getJSONArray("skills")) {
            JSONObject skill = (JSONObject) skillObj;
            JSONObject newSkill = new JSONObject();
            JSONObject unlockCond = skill.getJSONObject("unlockCond");

            String phase = unlockCond != null ? unlockCond.getString("phase") : "";
            int unlock = "PHASE_0".equals(phase) ? 1 : 0;
            newSkill.put("skillId", skill.getString("skillId"));
            newSkill.put("state", 0);
            newSkill.put("specializeLevel", 0);
            newSkill.put("completeUpgradeTime", -1);
            newSkill.put("unlock", unlock);
            skills.add(newSkill);
        }
        charData.put("skills", skills);
        charData.put("currentEquip", null);
        // 模组槽要和官方一致：有 uniequip_001_xxx 就预建两个，否则空对象。
        // 写空 {} 会让 /charBuild/uniequip 的 getJSONObject(equipId) 抛 NPE
        charData.put("equip", com.hypergryph.arknights.core.work.processArray.buildEquipSlots(charId));
        // 设置语音语言
        charData.put("voiceLan", "JP");
        charData.put("defaultSkillIndex", -1);
        charData.put("starMark", skils.isEmpty() ? -1 : 0);

        return charData;
    }

    private JSONObject createBuildingCharacter(String charId) {
        JSONObject buildingChar = new JSONObject();
        buildingChar.put("charId", charId);
        buildingChar.put("lastApAddTime", System.currentTimeMillis() / 1000);
        buildingChar.put("ap", 8640000);
        buildingChar.put("roomSlotId", "");
        buildingChar.put("index", -1);
        buildingChar.put("changeScale", 0);
        JSONObject bubble = new JSONObject();
        JSONObject normal = new JSONObject();
        normal.put("add", -1);
        normal.put("ts", 0);
        bubble.put("normal", normal);

        JSONObject assist = new JSONObject();
        assist.put("add", -1);
        assist.put("ts", 0);
        bubble.put("assist", assist);

        buildingChar.put("bubble", bubble);
        buildingChar.put("workTime", 0);

        return buildingChar;
    }

    private void updateUserAfterNormalGacha(JSONObject userData, JSONObject gachaResult, int slotId) {
        // 重置招募位：BUSY/FAST_FINISH -> IDLE，清空计时并刷新一组新 tag
        JSONObject slots = userData.getJSONObject("recruit")
                .getJSONObject("normal")
                .getJSONObject("slots");
        if (slots == null) {
            ArknightsApplication.LOGGER.warn("[gacha] recruit.normal.slots 不存在，跳过重置");
            return;
        }
        JSONObject recruitSlot = slots.getJSONObject(String.valueOf(slotId));
        if (recruitSlot == null) {
            ArknightsApplication.LOGGER.warn("[gacha] 招募位 {} 不存在，跳过重置", slotId);
            return;
        }
        recruitSlot.put("state", 1);                    // State.IDLE
        recruitSlot.put("selectTags", new JSONArray());
        recruitSlot.put("startTs", -1);
        recruitSlot.put("maxFinishTs", -1);
        recruitSlot.put("realFinishTs", -1);
        recruitSlot.put("durationInSec", -1);
        recruitSlot.remove("specialTagId");
        recruitSlot.put("tags", rollRecruitTags());     // 换一组新 tag
    }

    private JSONObject createEmptyPoolResponse() {
        JSONObject result = new JSONObject();
        result.put("result", 1);
        result.put("errMsg", "卡池数据不存在");
        return result;
    }

    /**
     * 维护客户端每池抽卡状态（gacha.normal / gacha.limit 下的 PlayerGachaPer）。
     * 必须在 performAdvancedGacha 内部、setUserData 之前调用，否则写入会被覆盖。
     */
    /**
     * 取（必要时创建）该池的 {@code gacha.double[poolId]} 节点。
     * 官服 {@code PlayerDoubleGacha}：{@code showCnt} 累计抽数、
     * {@code hitCharState} 0=NONE / 1=FIRST / 2=SECOND、{@code hitCharId}。
     */
    static JSONObject doubleNodeOf(JSONObject userData, String poolId) {
        JSONObject gacha = userData.getJSONObject("gacha");
        if (gacha == null) {
            gacha = new JSONObject(true);
            userData.put("gacha", gacha);
        }
        JSONObject dbl = gacha.getJSONObject("double");
        if (dbl == null) {
            dbl = new JSONObject(true);
            gacha.put("double", dbl);
        }
        JSONObject node = dbl.getJSONObject(poolId);
        if (node == null) {
            node = new JSONObject(true);
            node.put("showCnt", 0);
            node.put("hitCharState", 0);
            node.put("hitCharId", "");
            dbl.put(poolId, node);
        }
        return node;
    }

    /** 该池 UP 6★ 的 charId 列表（按 upCharInfo 顺序，双 UP 池就是两名） */
    static JSONArray upSixCharIds(JSONObject poolData) {
        JSONArray out = new JSONArray();
        JSONArray perCharList = upCharInfoFor(poolData);
        if (perCharList == null) {
            return out;
        }
        for (int i = 0; i < perCharList.size(); i++) {
            JSONObject grp = perCharList.getJSONObject(i);
            if (grp == null || grp.getIntValue("rarityRank") != 5) {
                continue;
            }
            JSONArray ids = grp.getJSONArray("charIdList");
            for (int k = 0; ids != null && k < ids.size(); k++) {
                out.add(ids.getString(k));
            }
        }
        return out;
    }

    /** 是否双 UP 池（标准选调 DOUBLE_* / 中坚选调 CLASSIC_DOUBLE_*） */
    static boolean isDoublePool(String poolId) {
        return poolId != null
                && (poolId.startsWith("DOUBLE") || poolId.startsWith("CLASSIC_DOUBLE"));
    }

    /**
     * 双 UP 池每次抽卡后更新选调进度：
     * {@code showCnt += drawCount}，命中第 k 名 UP 6★ 时 {@code hitCharState = k+1}。
     */
    static void touchDoubleGachaState(JSONObject userData, String poolId,
                                      JSONObject poolData, JSONArray gachaResults) {
        if (userData == null || !isDoublePool(poolId) || gachaResults == null) {
            return;
        }
        JSONObject node = doubleNodeOf(userData, poolId);
        node.put("showCnt", node.getIntValue("showCnt") + gachaResults.size());
        JSONArray up6 = upSixCharIds(poolData);
        for (int i = 0; i < gachaResults.size(); i++) {
            JSONObject r = gachaResults.getJSONObject(i);
            if (r == null || r.getIntValue("rarity") != 5) {
                continue;
            }
            String charId = r.getString("charId");
            for (int k = 0; k < up6.size(); k++) {
                if (up6.getString(k).equals(charId)) {
                    node.put("hitCharState", k + 1);
                    node.put("hitCharId", charId);
                    ArknightsApplication.LOGGER.info(
                            "[gacha] 选调进度 {}：命中第 {} 名 UP 6★ {}（showCnt={}）",
                            poolId, k + 1, charId, node.getIntValue("showCnt"));
                    break;
                }
            }
        }
    }

    /**
     * 老存档自愈：已在该双 UP 池抽过（gacha.normal/limit 有 cnt）但没有 gacha.double 节点时，
     * 用已抽次数回填 showCnt（命中记录无法回溯，hitCharState 从 0 起算）。
     */
    public static int repairDoubleGachaState(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject gacha = userData.getJSONObject("gacha");
        if (gacha == null) {
            return 0;
        }
        int repaired = 0;
        JSONObject dbl = gacha.getJSONObject("double");
        if (dbl == null) {
            dbl = new JSONObject(true);
            gacha.put("double", dbl);
        }
        JSONObject normal = gacha.getJSONObject("normal");
        JSONObject limit = gacha.getJSONObject("limit");
        for (JSONObject src : new JSONObject[]{normal, limit}) {
            if (src == null) {
                continue;
            }
            for (String poolId : src.keySet()) {
                if (!isDoublePool(poolId) || dbl.containsKey(poolId)) {
                    continue;
                }
                JSONObject per = src.getJSONObject(poolId);
                int cnt = per == null ? 0 : per.getIntValue("cnt");
                if (cnt <= 0) {
                    continue;
                }
                JSONObject node = new JSONObject(true);
                node.put("showCnt", cnt);
                node.put("hitCharState", 0);
                node.put("hitCharId", "");
                dbl.put(poolId, node);
                repaired++;
                ArknightsApplication.LOGGER.info(
                        "[gacha] 自愈选调节点 {}：showCnt={}（无命中记录，hitCharState 从 0 起算）",
                        poolId, cnt);
            }
        }
        return repaired;
    }

    private static void touchPoolGachaState(JSONObject userData, String poolId, int drawCount) {
        if (userData == null || poolId == null) {
            return;
        }
        JSONObject gacha = userData.getJSONObject("gacha");
        if (gacha == null) {
            gacha = new JSONObject(true);
            userData.put("gacha", gacha);
        }
        // 限定/联动/跨年池进 limit，其余（NORM/CLASSIC/BOOT）进 normal
        String bucket = (poolId.startsWith("LIMITED") || poolId.startsWith("LINKAGE")
                || poolId.startsWith("ATTAIN")) ? "limit" : "normal";
        JSONObject map = gacha.getJSONObject(bucket);
        if (map == null) {
            map = new JSONObject(true);
            gacha.put(bucket, map);
        }
        JSONObject node = map.getJSONObject(poolId);
        if (node == null) {
            // 每池独立对象，避免共享同一实例造成别名污染
            node = new JSONObject(true);
            node.put("cnt", 0);
            node.put("maxCnt", 10);
            node.put("avail", true);
            node.put("rarity", 4);
            map.put(poolId, node);
        }
        node.put("cnt", node.getIntValue("cnt") + Math.max(1, drawCount));
    }

    private JSONObject performAdvancedGacha(Account account, String poolId,
                                            String ticketType, int diamondCost,
                                            int drawCount, int useTkt,
                                            HttpServletResponse response, JSONArray itemList) {
        JSONObject userData = JSONObject.parseObject(account.getUser());
        // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
        String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
        // 老存档缺少 gacha.double 时先按已抽次数回填，避免选调累计从 0 重新开始
        try {
            repairDoubleGachaState(userData);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[gacha] 选调节点自愈失败: {}", e.toString());
        }
        JSONObject status = userData.getJSONObject("status");

        if (drawCount == 1) {
            // 对齐客户端 GachaType：0=Diamond 1=SingleTicket 2=TenTicket 3=LimitSingle
            // 4=UseItem 5=TenSingleTkt 6=ClassicSingleTicket 7=ClassicTenTicket
            // 8=classicTenSingleTicket 9=CombineTenTicket
            if (useTkt == 1 || useTkt == 2) {
                if (status.getIntValue(ticketType) < drawCount) {
                    return createErrorResponse(5771, "gacha_tkt_state_error");
                }
            } else if (useTkt == 4) {
                JSONObject TKT = userData.getJSONObject("consumable").getJSONObject(ticketType);
                JSONObject A = getInnerObject(TKT);
                if (A == null || A.getInteger("count") < drawCount) {
                    return createErrorResponse(5771, "gacha_tkt_state_error");
                }
            } else if (useTkt == 6) {
                // 中坚寻访凭证：status 里的 classicGachaTicket
                JSONObject inv = userData.getJSONObject("status");
                if (inv == null || inv.getIntValue("classicGachaTicket") < drawCount) {
                    return createErrorResponse(5771, "gacha_tkt_state_error");
                }
            } else if (useTkt == 3) {
                // 限定池免费单抽：不消耗任何资源
                ArknightsApplication.LOGGER.info("[gacha] useTkt=3 限定免费单抽（不扣费）");
            } else {
                if (status.getIntValue("diamondShard") < diamondCost * drawCount) {
                    return createErrorResponse(5647, "not enough diamond shard");
                }
            }
        }
        else if (drawCount == 10) {
            ArknightsApplication.LOGGER.info("10抽");
            if (!handleTenGachaCould(itemList, userData)){
                return createErrorResponse(5771, "gacha_tkt_state_error");
            }
        }

        // 新手池次数校验必须在发卡之前（原先放在 setUserData 之后，
        // 超抽时干员已经入库并落库 → 白嫖新手池）
        if (poolId.startsWith("BOOT")) {
            JSONObject nbGacha = userData.getJSONObject("gacha");
            JSONObject nb = nbGacha == null ? null : nbGacha.getJSONObject("newbee");
            if (nb == null || nb.getIntValue("cnt") - drawCount < 0) {
                return createErrorResponse(400, "新手池抽卡数不足");
            }
            nb.put("cnt", nb.getIntValue("cnt") - drawCount);
        }

        // 读取卡池数据
        String poolPath = "data/gacha/" + poolId + ".json";
        JSONObject poolData = IOTools.ReadJsonFile(poolPath);
        ArknightsApplication.LOGGER.info("PoolData" + poolData);
        if (poolData == null) {
            poolData = IOTools.ReadJsonFile("data/gacha/DEFAULT.json");
            if (poolData == null) {
                response.setStatus(500);
                return createErrorResponse(500, "卡池数据加载失败");
            }
        }

        // 获取保底数据
        // 注意：这里必须直接读 userData 的子对象（同一引用），
        // 不能再 JSON.parseObject(account.getUser()) 解析第二份 ——
        // 那样保底计数只会写到临时对象上，后面 setUserData 存的是 userData，水位永远不增长。
        JSONObject exGachaData = userData.getJSONObject("exgachadata");
        if (exGachaData == null) {
            exGachaData = new JSONObject();
            userData.put("exgachadata", exGachaData);
        }

        // 保底水位按卡池隔离（官服规则）：
        //   标准寻访 NORM_*/SINGLE_*/DOUBLE_*/SPECIAL_* → 共享 "NORM"
        //   中坚寻访 CLASSIC_*/FESCLASSIC_*            → 共享 "CLASSIC"
        //   限定/联动/跨年 LIMITED_*/LINKAGE_*/ATTAIN_* → 各池独立 "LIM_<poolId>"
        //   新手寻访 BOOT_*                            → 独立且不触发 50 抽软保底
        String gachaType = resolvePityBucket(poolId);
        int gachaCount = exGachaData.getIntValue(gachaType);
        boolean softPityEnabled = !"BOOT".equals(gachaType);

        JSONArray gachaResults = new JSONArray();
        JSONObject chars = userData.getJSONObject("troop").getJSONObject("chars");
        JSONObject buildingChars = userData.getJSONObject("building").getJSONObject("chars");
        JSONArray availCharInfo = poolData.getJSONObject("detailInfo")
                .getJSONObject("availCharInfo")
                .getJSONArray("perAvailList");

        // 该池此前已抽次数（用于首次 10 连硬保底）
        int poolPullsBefore = poolGachaCount(userData, poolId);
        boolean gotFivePlusThisBatch = false;
        // 标准选调（SINGLE_*）才有 150 抽定向保底
        boolean singlePool = poolId.startsWith("SINGLE");
        int upCounter = singlePool ? singleUpCounter(userData, poolId) : 0;
        for (int i = 0; i < drawCount; i++) {
            // 首次 10 连硬保底判定（该池第 10 抽且本批次还没出过 5★+）
            boolean forceFivePlus = !"BOOT".equals(gachaType)
                    && shouldForceFiveStarPlus(poolPullsBefore, i, gotFivePlusThisBatch);
            boolean forceUpSix = singlePool && shouldForceUpSixStar(upCounter);
            // 执行单次抽卡（新手池不参与 50 抽软保底，传 0）
            JSONObject gachaResult = performSingleGacha(userData, chars, buildingChars,
                    availCharInfo, softPityEnabled ? gachaCount : 0, poolId, forceFivePlus, forceUpSix);
            if (gachaResult.getIntValue("rarity") >= 4) {
                gotFivePlusThisBatch = true;
            }
            // 定向保底计数：出了当期 UP 6★ 归零，否则 +1
            if (singlePool) {
                boolean isUp6 = gachaResult.getIntValue("rarity") == 5
                        && isUpChar(upCharInfoFor(poolData), gachaResult.getString("charId"), 5);
                upCounter = isUp6 ? 0 : upCounter + 1;
                setSingleUpCounter(userData, poolId, upCounter);
            }
            gachaResults.add(gachaResult);

            // 更新保底计数
            if (gachaResult.getIntValue("rarity") == 5) {
                gachaCount = 0;
            } else {
                gachaCount++;
            }
        }
        Long uid = account.getUid();

        // 双 UP 选调进度（gacha.double）：必须在本方法内、落库之前更新
        touchDoubleGachaState(userData, poolId, poolData, gachaResults);

        // 保存保底数据
        exGachaData.put(gachaType, gachaCount);

        // 扣除资源
        if (drawCount == 1) {
            if (useTkt == 1 || useTkt == 2) {
                status.put(ticketType, status.getIntValue(ticketType) - drawCount);
            }
            else if (useTkt == 4) {
                JSONObject TKT = userData.getJSONObject("consumable").getJSONObject(ticketType);
                JSONObject A = getInnerObject(TKT);
                JSONObject TKY = new JSONObject();
                int me = getInnerNumber(TKT);
                int o_count = A == null ? 0 : A.getIntValue("count");
                if (A != null) {
                    A.put("count", o_count - 1);
                    TKY.put(String.valueOf(me), A);
                    userData.getJSONObject("consumable").put(ticketType, TKY);
                }
            }
            else if (useTkt == 6) {
                JSONObject inv = userData.getJSONObject("status");
                if (inv == null) {
                    inv = new JSONObject(true);
                    userData.put("status", inv);
                }
                inv.put("classicGachaTicket", Math.max(0, inv.getIntValue("classicGachaTicket") - 1));
            }
            else if (useTkt == 3) {
                // 限定免费单抽：不扣费
            }
            else {
                status.put("diamondShard", status.getIntValue("diamondShard") - diamondCost * drawCount);
            }
        }
        else if(drawCount == 10) {
            userData = handleTenGachaItem(itemList, userData);
        }

        //处理 dexNav
        JSONObject dexNav0 = performDexNav(gachaResults, userData);
        JSONObject dexNav = dexNav0.getJSONObject("dexNav");

        // 维护每池抽卡状态（gacha.normal / gacha.limit），必须在本方法内、落库之前更新
        touchPoolGachaState(userData, poolId, drawCount);

        // 保存用户数据
        userDao.setUserData(account.getUid(), userData);

        // 构建响应
        JSONObject result = new JSONObject();
        result.put("result", 0);

        if (drawCount == 1) {
            result.put("charGet", gachaResults.getJSONObject(0));
        } else {
            result.put("gachaResultList", gachaResults);
        }

        JSONObject playerDataDelta = new JSONObject();
        JSONObject modified = new JSONObject();
        modified.put("status", status);
        modified.put("troop", userData.getJSONObject("troop"));
        modified.put("inventory", userData.getJSONObject("inventory"));
        modified.put("consumable", userData.getJSONObject("consumable"));
        modified.put("gacha", userData.getJSONObject("gacha"));
        modified.put("dexNav", dexNav);
        // 实时重算任务并把 mission/openServerV3 增量带给客户端
        com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject());
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    /**
     * 解析卡池对应的保底水位键（官服分池规则）。
     * 不同池子水位互不串算，避免「限定池抽的水位算到标准池」。
     */
    static String resolvePityBucket(String poolId) {
        if (poolId == null) {
            return "NORM";
        }
        if (poolId.startsWith("BOOT")) {
            return "BOOT";
        }
        if (poolId.startsWith("CLASSIC") || poolId.startsWith("FESCLASSIC")) {
            return "CLASSIC";
        }
        if (poolId.startsWith("LIMITED") || poolId.startsWith("LINKAGE") || poolId.startsWith("ATTAIN")) {
            return "LIM_" + poolId;
        }
        return "NORM";
    }

    /**
     * 六星保底加成（百分点）。
     * 官服规则：前 50 抽无六星时六星率恒为 2%；从第 51 抽起每抽 +2 个百分点
     * （第 51 抽 4%、第 52 抽 6% …）。gachaCount 为距上次六星的抽数。
     */
    static int sixStarPityBonus(int gachaCount) {
        if (gachaCount < 50) {
            return 0;
        }
        return (gachaCount - 50 + 1) * 2;
    }


    /**
     * 把四档权重压进 10000bp：六星给 sixBp，其余按原比例等比压缩。
     * 官服在软保底时就是用剩余空间按 5★:4★:3★ 的原比例缩放的。
     */
    static int[] compressTo10000(int sixBp, int fiveBp, int fourBp, int threeBp) {
        if (sixBp < 0) {
            sixBp = 0;
        }
        if (sixBp >= 10000) {
            return new int[]{10000, 0, 0, 0};
        }
        int rest = 10000 - sixBp;
        int base = Math.max(1, fiveBp + fourBp + threeBp);
        int five = (int) Math.round((double) rest * fiveBp / base);
        int four = (int) Math.round((double) rest * fourBp / base);
        int three = rest - five - four;
        if (three < 0) {
            three = 0;
        }
        return new int[]{sixBp, five, four, three};
    }

    /**
     * 首次 10 连硬保底：该池第 10 抽、且前面 9 抽没出过 5★+ 时，第 10 抽必出 5★+。
     *
     * @param pullsBefore 本次抽卡前该池已抽次数
     * @param indexInBatch 本次请求内的第几抽（0 基）
     * @param gotFivePlusThisBatch 本批次是否已出过 5★+
     */
    static boolean shouldForceFiveStarPlus(int pullsBefore, int indexInBatch, boolean gotFivePlusThisBatch) {
        int pullNo = pullsBefore + indexInBatch + 1;   // 这是该池第几抽
        return pullNo == 10 && !gotFivePlusThisBatch;
    }


    /** 读该池此前累计抽数（gacha.normal/limit 下的 cnt） */
    static int poolGachaCount(JSONObject userData, String poolId) {
        if (userData == null || poolId == null) {
            return 0;
        }
        JSONObject gacha = userData.getJSONObject("gacha");
        if (gacha == null) {
            return 0;
        }
        String bucket = (poolId.startsWith("LIMITED") || poolId.startsWith("LINKAGE")
                || poolId.startsWith("ATTAIN")) ? "limit" : "normal";
        JSONObject map = gacha.getJSONObject(bucket);
        JSONObject node = map == null ? null : map.getJSONObject(poolId);
        return node == null ? 0 : node.getIntValue("cnt");
    }


    /**
     * 在指定稀有度内按 UP 权重挑一个干员（不修改传入的卡池数组）。
     * upPercent 是该稀有度里 UP 干员合计占比（0~1），其余干员均分剩余份额。
     *
     * @param upCharIds UP 干员 id 列表（可为空）
     * @param others    同稀有度的其它干员 id 列表
     * @param upPercent UP 占比（0.5 = 50%）
     * @param rnd       随机源
     */
    static String pickCharWithinRarity(java.util.List<String> upCharIds, java.util.List<String> others,
                                       double upPercent, java.util.Random rnd) {
        java.util.List<String> ups = upCharIds == null ? java.util.Collections.emptyList() : upCharIds;
        java.util.List<String> rest = others == null ? java.util.Collections.emptyList() : others;
        if (ups.isEmpty() && rest.isEmpty()) {
            return null;
        }
        if (ups.isEmpty()) {
            return rest.get(rnd.nextInt(rest.size()));
        }
        if (rest.isEmpty()) {
            return ups.get(rnd.nextInt(ups.size()));
        }
        double p = Math.max(0.0, Math.min(1.0, upPercent));
        if (rnd.nextDouble() < p) {
            return ups.get(rnd.nextInt(ups.size()));
        }
        return rest.get(rnd.nextInt(rest.size()));
    }

    /** 从卡池 upCharInfo 里取该稀有度的 UP 干员 id 与 UP 合计占比 */
    static JSONObject upInfoOf(JSONArray upCharInfo, int rarityRank) {
        JSONObject out = new JSONObject(true);
        JSONArray ids = new JSONArray();
        double percent = 0;
        if (upCharInfo != null) {
            for (int i = 0; i < upCharInfo.size(); i++) {
                JSONObject up = upCharInfo.getJSONObject(i);
                if (up == null || up.getIntValue("rarityRank") != rarityRank) {
                    continue;
                }
                JSONArray list = up.getJSONArray("charIdList");
                int n = list == null ? 0 : list.size();
                // percent 是「每个干员」的占比：双 UP 池 percent=0.25 × 2 人 = 合计 0.5，
                // 只加一次会让 UP 概率只剩一半（三 UP 池只剩 1/3）。
                percent += up.getDoubleValue("percent") * Math.max(1, n);
                if (list != null) {
                    for (int j = 0; j < n; j++) {
                        ids.add(list.getString(j));
                    }
                }
            }
        }
        out.put("ids", ids);
        out.put("percent", percent);
        return out;
    }


    /** 默认阈值；实际以 config.json 的 gacha 节点为准 */
    static final int SINGLE_UP_PITY = 150;
    static final int DOUBLE_UP_FIRST = 150;
    static final int DOUBLE_UP_SECOND = 300;

    /** 读 config.json → gacha.singleUpCnt（缺省 150） */
    static int singleUpPity() {
        return configGachaInt("singleUpCnt", SINGLE_UP_PITY);
    }

    /** 读 config.json → gacha.doubleUpCnt1（缺省 150） */
    static int doubleUpFirst() {
        return configGachaInt("doubleUpCnt1", DOUBLE_UP_FIRST);
    }

    /** 读 config.json → gacha.doubleUpCnt2（缺省 300） */
    static int doubleUpSecond() {
        return configGachaInt("doubleUpCnt2", DOUBLE_UP_SECOND);
    }

    /** 读 config.json → gacha.force6StarPercent；null 表示不固定 */
    static Double configForce6StarPercent() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject g = cfg == null ? null : cfg.getJSONObject("gacha");
            Object v = g == null ? null : g.get("force6StarPercent");
            if (v == null) {
                return null;
            }
            double d = Double.parseDouble(String.valueOf(v));
            if (d <= 0 || d > 100) {
                return null;
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    static int configGachaInt(String key, int fallback) {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject g = cfg == null ? null : cfg.getJSONObject("gacha");
            if (g == null || g.get(key) == null) {
                return fallback;
            }
            int v = g.getIntValue(key);
            return v > 0 ? v : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    /** 是否该强制出当期 UP 六星（计数达到 150） */
    static boolean shouldForceUpSixStar(int counter) {
        return counter >= singleUpPity();
    }

    /** 该干员是否是指定稀有度的当期 UP */
    static boolean isUpChar(JSONArray upCharInfo, String charId, int rarityRank) {
        if (upCharInfo == null || charId == null) {
            return false;
        }
        for (int i = 0; i < upCharInfo.size(); i++) {
            JSONObject up = upCharInfo.getJSONObject(i);
            if (up == null || up.getIntValue("rarityRank") != rarityRank) {
                continue;
            }
            JSONArray list = up.getJSONArray("charIdList");
            if (list == null) {
                continue;
            }
            for (int j = 0; j < list.size(); j++) {
                if (charId.equals(list.getString(j))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 读该池的定向保底计数（官方字段 gacha.single[poolId].singleEnsureCnt） */
    static int singleUpCounter(JSONObject userData, String poolId) {
        JSONObject gacha = userData == null ? null : userData.getJSONObject("gacha");
        JSONObject single = gacha == null ? null : gacha.getJSONObject("single");
        JSONObject node = single == null ? null : single.getJSONObject(poolId);
        if (node == null) {
            return 0;
        }
        // 兼容早期版本写过的 cnt
        return node.containsKey("singleEnsureCnt") ? node.getIntValue("singleEnsureCnt")
                : node.getIntValue("cnt");
    }

    /** 写该池的定向保底计数 */
    static void setSingleUpCounter(JSONObject userData, String poolId, int value) {
        if (userData == null || poolId == null) {
            return;
        }
        JSONObject gacha = userData.getJSONObject("gacha");
        if (gacha == null) {
            gacha = new JSONObject(true);
            userData.put("gacha", gacha);
        }
        JSONObject single = gacha.getJSONObject("single");
        if (single == null) {
            single = new JSONObject(true);
            gacha.put("single", single);
        }
        JSONObject node = single.getJSONObject(poolId);
        if (node == null) {
            node = new JSONObject(true);
            single.put(poolId, node);
        }
        node.put("singleEnsureCnt", Math.max(0, value));
        if (value <= 0) {
            node.put("singleEnsureUse", false);
        }
    }


    /** 从卡池数据里取 UP 列表（容错：缺字段返回 null） */
    static JSONArray upCharInfoFor(JSONObject poolData) {
        try {
            return poolData.getJSONObject("detailInfo").getJSONObject("upCharInfo")
                    .getJSONArray("perCharList");
        } catch (Exception e) {
            return null;
        }
    }


    /** 玩家自选的 UP 干员（gacha.<special|fesClassic>[poolId].upChar[rarityRank]） */
    static JSONArray chosenUpChars(JSONObject userData, String poolId, int rarityRank) {
        if (userData == null || poolId == null) {
            return new JSONArray();
        }
        String bucket = poolId.startsWith("FESCLASSIC") ? "fesClassic"
                : poolId.startsWith("SPECIAL") ? "special" : null;
        if (bucket == null) {
            return new JSONArray();
        }
        JSONObject gacha = userData.getJSONObject("gacha");
        JSONObject map = gacha == null ? null : gacha.getJSONObject(bucket);
        JSONObject node = map == null ? null : map.getJSONObject(poolId);
        JSONObject upChar = node == null ? null : node.getJSONObject("upChar");
        JSONArray list = upChar == null ? null : upChar.getJSONArray(String.valueOf(rarityRank));
        return list == null ? new JSONArray() : list;
    }

    /**
     * 自选 UP 池里该稀有度的 UP 占比：
     *   连携寻访 SPECIAL_*   → 6★ 100%（锁定）、5★ 50%
     *   中坚甄选 FESCLASSIC_* → 6★ / 5★ 均 50%
     */
    static double chosenUpPercent(String poolId, int rarityRank) {
        if (poolId == null) {
            return 0;
        }
        if (poolId.startsWith("SPECIAL")) {
            return rarityRank == 5 ? 1.0 : 0.5;
        }
        if (poolId.startsWith("FESCLASSIC")) {
            return 0.5;
        }
        return 0;
    }


    /** 定向保底出货后写 singleEnsureUse=true（客户端据此隐藏保底提示） */
    static void markSingleEnsureUsed(JSONObject userData, String poolId) {
        JSONObject gacha = userData == null ? null : userData.getJSONObject("gacha");
        JSONObject single = gacha == null ? null : gacha.getJSONObject("single");
        JSONObject node = single == null ? null : single.getJSONObject(poolId);
        if (node != null) {
            node.put("singleEnsureUse", true);
        }
    }

    private JSONObject performSingleGacha(JSONObject userData, JSONObject chars,
                                          JSONObject buildingChars, JSONArray availCharInfo,
                                          int gachaCount, String poolId, boolean forceFivePlus,
                                          boolean forceUpSixStar) {
        // ── 构建概率数组（万分比 10000bp，软保底时其余档等比压缩）──
        int[] baseBp = new int[6];          // rarityRank -> bp
        for (int i = 0; i < availCharInfo.size(); i++) {
            JSONObject charInfo = availCharInfo.getJSONObject(i);
            int rarityRank = charInfo.getIntValue("rarityRank");
            if (rarityRank < 0 || rarityRank > 5) {
                continue;
            }
            baseBp[rarityRank] += (int) Math.round(charInfo.getDoubleValue("totalPercent") * 10000);
        }
        // 软保底：6★ 抬到 200 + bonus(pp*100)
        // config.json → gacha.force6StarPercent 设了值就固定六星率，
        // 不受软保底/权重影响（百分比 → bp）
        Double forcedSix = configForce6StarPercent();
        int sixBp = forcedSix != null
                ? (int) Math.round(forcedSix * 100.0)
                : baseBp[5] + sixStarPityBonus(gachaCount) * 100;
        int[] bp = compressTo10000(sixBp, baseBp[4], baseBp[3], baseBp[2]);

        List<JSONObject> randomRankList = new ArrayList<>();
        for (int i = 0; i < availCharInfo.size(); i++) {
            JSONObject charInfo = availCharInfo.getJSONObject(i);
            int rarityRank = charInfo.getIntValue("rarityRank");
            int weight;
            if (forceFivePlus) {
                // 10 连硬保底：只在 6★(200) 与 5★(800) 之间按 20% / 80% 抽
                if (rarityRank == 5) {
                    weight = 200;
                } else if (rarityRank == 4) {
                    weight = 800;
                } else {
                    continue;
                }
            } else {
                if (rarityRank == 5) {
                    weight = bp[0];
                } else if (rarityRank == 4) {
                    weight = bp[1];
                } else if (rarityRank == 3) {
                    weight = bp[2];
                } else if (rarityRank == 2) {
                    weight = bp[3];
                } else {
                    weight = 0;
                }
            }
            if (weight <= 0) {
                continue;
            }
            JSONObject rankObj = new JSONObject();
            rankObj.put("rarityRank", rarityRank);
            rankObj.put("index", i);
            // 用 bp/10 个样本，保持比例同时避免 1 万次循环
            int n = Math.max(1, weight / 10);
            for (int j = 0; j < n; j++) {
                randomRankList.add(rankObj);
            }
        }
        if (randomRankList.isEmpty()) {
            // 极端兜底：退回第一档，避免除零
            JSONObject rankObj = new JSONObject();
            rankObj.put("rarityRank", availCharInfo.getJSONObject(0).getIntValue("rarityRank"));
            rankObj.put("index", 0);
            randomRankList.add(rankObj);
        }

        // 随机选择
        Collections.shuffle(randomRankList);
        JSONObject selectedRank = randomRankList.get(new Random().nextInt(randomRankList.size()));
        JSONArray charIdList = availCharInfo.getJSONObject(selectedRank.getIntValue("index"))
                .getJSONArray("charIdList");
        JSONObject poolData = IOTools.ReadJsonFile("data/gacha/" + poolId + ".json");

        // 处理UP角色：在选定稀有度内按权重抽，绝不原地往卡池数组里塞重复 id
        String charId = null;
        if (!poolId.startsWith("BOOT")) {
            try {
                JSONArray upCharInfo = poolData.getJSONObject("detailInfo")
                        .getJSONObject("upCharInfo")
                        .getJSONArray("perCharList");
                int selRarity = selectedRank.getIntValue("rarityRank");
                JSONObject upInfo = upInfoOf(upCharInfo, selRarity);
                // 自选 UP 池：玩家选的人优先，占比按池规则
                JSONArray chosen = chosenUpChars(userData, poolId, selRarity);
                if (!chosen.isEmpty()) {
                    upInfo = new JSONObject(true);
                    upInfo.put("ids", chosen);
                    upInfo.put("percent", chosenUpPercent(poolId, selRarity));
                }
                JSONArray upIds = upInfo.getJSONArray("ids");
                java.util.List<String> upList = new ArrayList<>();
                java.util.Set<String> upSet = new java.util.HashSet<>();
                for (int i = 0; i < upIds.size(); i++) {
                    upList.add(upIds.getString(i));
                    upSet.add(upIds.getString(i));
                }
                java.util.List<String> others = new ArrayList<>();
                for (int i = 0; i < charIdList.size(); i++) {
                    String id = charIdList.getString(i);
                    if (!upSet.contains(id)) {
                        others.add(id);
                    }
                }
                if (forceUpSixStar && selectedRank.getIntValue("rarityRank") == 5 && !upList.isEmpty()) {
                    // 单 UP 池 150 抽定向保底：该次 6★ 必为当期 UP
                    charId = upList.get(new Random().nextInt(upList.size()));
                    ArknightsApplication.LOGGER.info("[gacha] 150 抽定向保底触发 → 强制 UP 6★ {}", charId);
                    markSingleEnsureUsed(userData, poolId);
                } else if (selectedRank.getIntValue("rarityRank") == 5
                        && isDoublePool(poolId) && !upList.isEmpty()) {
                    // 双 UP / 中坚双 UP：150 抽定向第一名、300 抽定向第二名，
                    // 「只作用于随后抽到的六星」——不额外送抽，只改这次 6★ 是谁
                    JSONObject dnode = doubleNodeOf(userData, poolId);
                    int show = dnode.getIntValue("showCnt");
                    int state = dnode.getIntValue("hitCharState");
                    String forced = null;
                    if (state == 0 && show >= doubleUpFirst()) {
                        forced = upList.get(0);
                        ArknightsApplication.LOGGER.info("[gacha] 双UP {} 抽定向(第一次) → 强制 {}",
                                show, forced);
                    } else if (state == 1 && show >= doubleUpSecond() && upList.size() >= 2) {
                        forced = upList.get(1);
                        ArknightsApplication.LOGGER.info("[gacha] 双UP {} 抽定向(第二次) → 强制 {}",
                                show, forced);
                    }
                    charId = forced != null ? forced
                            : pickCharWithinRarity(upList, others, upInfo.getDoubleValue("percent"),
                                    new Random());
                } else {
                    charId = pickCharWithinRarity(upList, others, upInfo.getDoubleValue("percent"),
                            new Random());
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("处理UP角色异常", e);
            }
        }
        if (charId == null) {
            Collections.shuffle(charIdList);
            charId = charIdList.getString(new Random().nextInt(charIdList.size()));
        }

        // 检查是否已有角色
        Pattern pattern = Pattern.compile("char_(\\d+)_");
        Matcher matcher = pattern.matcher(charId);
        ArknightsApplication.LOGGER.info("rewardSId:" + charId);

        int CharId = 0;
        if (matcher.find()) {
            CharId = Integer.parseInt(matcher.group(1));
            ArknightsApplication.LOGGER.info("提取到的数字是: " + CharId);
        } else {
            ArknightsApplication.LOGGER.info("未匹配到数字");
        }
        boolean isNew = true;
        int charInstId = CharId;
        for (String key : chars.keySet()) {
            if (chars.getJSONObject(key).getString("charId").equals(charId)) {
                isNew = false;
                charInstId = Integer.parseInt(key);
                break;
            }
        }

        // 构建结果
        JSONObject result = new JSONObject();
        result.put("charId", charId);
        result.put("rarity", selectedRank.getIntValue("rarityRank"));
        JSONArray itemGet = new JSONArray();

        if (isNew) {
            // 新角色处理
            charInstId = CharId;
            JSONObject newChar = createNewCharacter(charId, charInstId);
            chars.put(String.valueOf(charInstId), newChar);

            // 添加基建数据
            JSONObject buildingChar = createBuildingCharacter(charId);
            buildingChars.put(String.valueOf(charInstId), buildingChar);

            // 添加角色组
            JSONObject charGroup = new JSONObject();
            charGroup.put("favorPoint", 0);
            userData.getJSONObject("troop").getJSONObject("charGroup").put(charId, charGroup);

            // 添加获得物品
            JSONObject hggShard = new JSONObject();
            hggShard.put("type", "HGG_SHD");
            hggShard.put("id", "4004");
            hggShard.put("count", 1);
            itemGet.add(hggShard);
            userData.getJSONObject("status").put("hggShard",
                    userData.getJSONObject("status").getIntValue("hggShard") + 1);

            // 初始化潜能
            userData.getJSONObject("inventory").put("p_" + charId, 0);
        } else {
            // 重复角色处理
            JSONObject existingChar = chars.getJSONObject(String.valueOf(charInstId));
            int rarity = selectedRank.getIntValue("rarityRank");
            int potentialRank = existingChar.getIntValue("potentialRank");

            // 根据稀有度添加物品
            JSONObject shardItem = new JSONObject();
            if (rarity <= 3) {
                shardItem.put("type", "LGG_SHD");
                shardItem.put("id", "4005");
                shardItem.put("count", rarity == 3 ? 30 : (rarity == 2 ? 5 : 1));
                userData.getJSONObject("status").put("lggShard",
                        userData.getJSONObject("status").getIntValue("lggShard") +
                                shardItem.getIntValue("count"));
            } else {
                shardItem.put("type", "HGG_SHD");
                shardItem.put("id", "4004");
                shardItem.put("count", rarity == 5 ?
                        (potentialRank < 5 ? 10 : 15) :
                        (potentialRank < 5 ? 5 : 8));
                userData.getJSONObject("status").put("hggShard",
                        userData.getJSONObject("status").getIntValue("hggShard") +
                                shardItem.getIntValue("count"));
            }
            itemGet.add(shardItem);

            // 添加潜能
            JSONObject potentialItem = new JSONObject();
            potentialItem.put("type", "MATERIAL");
            potentialItem.put("id", "p_" + charId);
            potentialItem.put("count", 1);
            itemGet.add(potentialItem);
            userData.getJSONObject("inventory").put("p_" + charId,
                    userData.getJSONObject("inventory").getIntValue("p_" + charId) + 1);
        }

        result.put("charInstId", charInstId);
        result.put("isNew", isNew ? 1 : 0);
        result.put("itemGet", itemGet);

        return result;
    }

    private JSONObject performDexNav(JSONArray gachaResultList, JSONObject userData) {
        JSONObject result = new JSONObject();
        if (gachaResultList == null || gachaResultList.isEmpty()) {
            return result;
        }
        JSONObject userDex = userData.getJSONObject("dexNav").getJSONObject("character");
        JSONObject delta = new JSONObject();          // 本次下发的 character

        for (int i = 0; i < gachaResultList.size(); i++) {
            if (!(gachaResultList.get(i) instanceof JSONObject item)) {
                continue;
            }
            String charId = item.getString("charId");
            if (charId == null) {
                continue;
            }
            int isNew = item.getIntValue("isNew");
            int charInstId = item.getIntValue("charInstId");

            JSONObject entry = userDex.getJSONObject(charId);
            int count;
            int keepInstId;
            if (isNew == 1 || entry == null) {
                count = 1;
                keepInstId = charInstId;
                entry = new JSONObject(true);
                entry.put("count", 1);
                entry.put("charInstId", keepInstId);
                entry.put("classicCount", 0);
                userDex.put(charId, entry);
            } else {
                keepInstId = entry.getIntValue("charInstId");
                count = entry.getIntValue("count") + 1;
                entry.put("count", count);
                entry.put("charInstId", keepInstId);
            }

            JSONObject out = new JSONObject(true);
            out.put("count", count);
            out.put("charInstId", keepInstId);
            out.put("classicCount", entry.getIntValue("classicCount"));
            delta.put(charId, out);
        }

        JSONObject character = new JSONObject(true);
        character.put("character", delta);
        result.put("dexNav", character);
        return result;
    }
}
