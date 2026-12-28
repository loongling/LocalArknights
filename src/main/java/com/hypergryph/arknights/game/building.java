package com.hypergryph.arknights.game;


import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.hypergryph.arknights.core.work.buildingUpdateLastTs.replaceLastUpdateTime;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;
import static com.hypergryph.arknights.core.work.checkCanCheckIn.canCheckIn;
import static com.hypergryph.arknights.core.work.checkCanCheckIn.getTomorrow4Am;

@RestController
@RequestMapping("/building")
public class building {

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


    @PostMapping(
            value = {"/sync"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject sync(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/sync");
        ArknightsApplication.LOGGER.info("BuildingSync:" + jsonBody);
        long ts = ArknightsApplication.getTimestamp();
        JSONObject result = new JSONObject();
        if(checkAccount(secret)){
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            Account account = accounts.get(0);
            Long uid = account.getUid();
            // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
            synchronized (ArknightsApplication.userLock(uid)) {
                // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
                List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
                Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
                JSONObject userData = JSON.parseObject(latestAccount.getUser());
                JSONObject playerDataDelta = new JSONObject();
                JSONObject modified = new JSONObject();
                JSONObject deleted = new JSONObject();
                result.put("ts", ts);
                JSONObject building = new JSONObject();
                if (canCheckIn(userData.getJSONObject("event").getLong("building"), ArknightsApplication.getTimestamp())) {
                    userData.getJSONObject("event").put("building", getTomorrow4Am());
                    JSONObject rlv2 = userData.getJSONObject("rlv2");
                    JSONObject mission = userData.getJSONObject("mission");
                    JSONObject openServer = userData.getJSONObject("openServer");
                    JSONObject gachaNew = userData.getJSONObject("gacha").getJSONObject("newbee");
                    JSONObject gacha = new JSONObject();
                    gacha.put("gacha", gachaNew);
                    JSONObject social = userData.getJSONObject("social");
                    JSONObject retro = userData.getJSONObject("retro");
                    JSONObject crisisV2 = userData.getJSONObject("crisisV2");
                    JSONObject campaignsV2 = userData.getJSONObject("campaignsV2");
                    JSONObject sandboxPerm = userData.getJSONObject("sandboxPerm");
                    JSONObject dungeon = userData.getJSONObject("dungeon");
                    JSONObject mainline = userData.getJSONObject("mainline");
                    JSONObject shop = userData.getJSONObject("shop");
                    JSONObject nameCardStyle = userData.getJSONObject("nameCardStyle");
                    building =userData.getJSONObject("building");
                    JSONObject buildingRoom = new JSONObject();
                    buildingRoom = userData.getJSONObject("building").getJSONObject("rooms");
                    building.put("rooms", buildingRoom);
                    playerDataDelta.put("deleted", deleted);
                    modified.put("rlv2", rlv2);
                    modified.put("mission", mission);
                    modified.put("gacha", gacha);
                    modified.put("social", social);
                    modified.put("openServer", openServer);
                    modified.put("campaigns", campaignsV2);
                    modified.put("sandboxPerm", sandboxPerm);
                    modified.put("dungeon", dungeon);
                    modified.put("mainline", mainline);
                    modified.put("shop", shop);
                    modified.put("nameCardStyle", nameCardStyle);
                    modified.put("retro", retro);
                    modified.put("crisisV2", crisisV2);
                    // 跨日重置路径也必须推进基建时间（产出/心情/线索）并补齐增量字段，
                    // 否则跨日后的第一次 /building/sync 只会把「重置结果」下发，
                    // 房间数据还是跨日前的旧值，客户端要再刷一次才更新
                    long nowReset = ArknightsApplication.getTimestamp();
                    advanceBuildingTime(userData, nowReset);
                    repairRoomData(userData);
                    JSONObject buildingFull = userData.getJSONObject("building");
                    building.put("rooms", buildingFull.getJSONObject("rooms"));
                    building.put("roomSlots", buildingFull.getJSONObject("roomSlots"));
                    building.put("status", buildingFull.getJSONObject("status"));
                    building.put("chars", buildingFull.getJSONObject("chars"));
                    building.put("assist", buildingFull.getJSONArray("assist"));
                    modified.put("building", building);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    try {
                        userDao.setUserData(account.getUid(), userData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.error("[building/sync] 每日重置落库失败", e);
                    }
                    ArknightsApplication.LOGGER.info("[building/sync] 每日重置已落库event.building={}",
                            userData.getJSONObject("event").getLong("building"));
                    return result;
                } else {
                    JSONObject eventBuilding = new JSONObject();
                    long nowTs = ArknightsApplication.getTimestamp();
                    long buildingEvent = userData.getJSONObject("event").getLongValue("building");
                    boolean needSave = false;
                    if (buildingEvent < nowTs) {
                        buildingEvent = getTomorrow4Am();
                        userData.getJSONObject("event").put("building", buildingEvent);
                        needSave = true;
                    }
                    eventBuilding.put("building", buildingEvent);
                    modified.put("event", eventBuilding);

                    if (advanceBuildingTime(userData, nowTs)) {
                        needSave = true;
                    }

                    // 每日任务 RecoverCharBaseAp：有干员正在宿舍恢复心情就记一次
                    try {
                        if (hasDormRecovering(userData)) {
                            com.hypergryph.arknights.core.function.MissionHelper
                                    .addProgress(userData, "RecoverCharBaseAp", 1);
                            needSave = true;
                        }
                    } catch (Exception ignored) {
                    }

                    JSONObject buildingStatus = userData.getJSONObject("building").getJSONObject("status");
                    JSONObject buildingRoom = userData.getJSONObject("building").getJSONObject("rooms");
                    JSONObject buildingChar = userData.getJSONObject("building").getJSONObject("chars");
                    JSONObject buildingRoomSlot = userData.getJSONObject("building").getJSONObject("roomSlots");
                    JSONObject Building = new JSONObject();
                    Building.put("rooms", buildingRoom);
                    Building.put("roomSlots", buildingRoomSlot);
                    Building.put("status", buildingStatus);
                    Building.put("chars", buildingChar);
                    Building.put("assist", userData.getJSONObject("building").getJSONArray("assist"));
                    modified.put("building", Building);
                    building.put("status", buildingStatus);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);

                    if (needSave) {
                        try {
                            userDao.setUserData(account.getUid(), userData);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.error("[building/sync] 落库失败", e);
                        }
                    }
                    return result;
                }
            }
        }
        else{
            return createError(secret, response);
        }
    }

    private static JSONObject LAYOUT_SLOTS;
    private static JSONObject LAYOUT_CLEAN_COSTS;
    private static JSONObject ROOMS_TABLE;
    private static JSONObject ROOM_UNLOCK_CONDS;
    private static JSONObject MANUFACT_DATA;
    private static JSONObject TRADING_DATA;
    private static JSONObject MANUFACT_FORMULAS;
    private static JSONObject WORKSHOP_FORMULAS;
    private static JSONObject DORM_DATA;
    private static JSONObject FURNITURES_CHAR_TABLE;
    private static JSONObject FURNITURE_GROUPS;
    private static final double HIRE_REFRESH_POINT = 4320000;
    private static final double LABOR_POINT_PER_DRONE = 360;
    private static final double CLUE_EXCHANGE_POINTS = 7200000;
    private static volatile JSONObject MEETING_DATA_CACHE = null;

    private static JSONObject meetingDataConfig() {
        if (MEETING_DATA_CACHE != null) {
            return MEETING_DATA_CACHE;
        }
        synchronized (building.class) {
            if (MEETING_DATA_CACHE != null) {
                return MEETING_DATA_CACHE;
            }
            JSONObject md = new JSONObject(true);
            try {
                String path = System.getProperty("user.dir") + "/data/excel/building_data.json";
                JSONObject bd = JSONObject.parseObject(new String(
                        java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                        java.nio.charset.StandardCharsets.UTF_8));
                JSONObject m = bd.getJSONObject("meetingData");
                if (m != null) {
                    md = m;
                }
                // 全局常量一起带出来
                if (bd.get("socialResourceLimit") != null) {
                    md.put("socialResourceLimit", bd.get("socialResourceLimit"));
                }
                if (bd.get("socialSlotNum") != null) {
                    md.put("socialSlotNum", bd.get("socialSlotNum"));
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[building] 读取 meetingData 失败: {}", e.toString());
            }
            MEETING_DATA_CACHE = md;
            return md;
        }
    }

    private static double meetingGatheringSpeed(int level) {
        try {
            JSONArray phases = meetingDataConfig().getJSONArray("phases");
            if (phases != null && !phases.isEmpty()) {
                int idx = Math.min(phases.size() - 1, Math.max(0, level - 1));
                double v = phases.getJSONObject(idx).getDoubleValue("gatheringSpeed");
                if (v > 0) {
                    return v;
                }
            }
        } catch (Exception ignored) {
        }
        return 100.0;
    }

    private static double meetingBasicSpeedBuff() {
        try {
            return meetingDataConfig().getDoubleValue("basicSpeedBuff");
        } catch (Exception e) {
            return 0.05;
        }
    }

    private static int clueStockCap() {
        try {
            int v = meetingDataConfig().getIntValue("socialSlotNum");
            return v > 0 ? v : 10;
        } catch (Exception e) {
            return 10;
        }
    }
    private static JSONObject BUILDING_CHAR_BUFFS;
    private static JSONObject BUILDING_BUFFS;
    private static double COMFORT_RECOVER_FACTOR = 25;

    // 回收站（RECYCLE）配置
    private static JSONObject RECYCLE_DATA;
    private static JSONObject RECYCLE_CONSTS;
    private static JSONObject RECYCLE_INPUTS;
    private static JSONObject RECYCLE_POOLS;
    private static JSONObject RECYCLE_POOL_CONTENT;

    /**
     * 槽位排班自愈入口（保留老方法名给既有调用方）。
     * 统一走 {@link #syncBuildingCharsPlacement}：清理非法干员时**保留稀疏下标**、
     * 按 maxStationedNum 补齐 -1 占位、并把 building.chars 的 roomSlotId/index/changeScale 对齐槽位。
     */
    private static boolean sanitizeRoomSlots(JSONObject building, JSONObject userData) {
        return syncBuildingCharsPlacement(building, userData);
    }

    public static boolean advanceBuildingTime(JSONObject userData, long now) {
        loadLayout();
        JSONObject building = userData.getJSONObject("building");
        if (building == null) {
            return false;
        }
        boolean dirty = false;

        // 气泡字段补全（缺失的 bubble.private 会让客户端误判私人宿舍红点）
        if (ensureAllCharBubbles(building)) {
            dirty = true;
        }

        // 槽位 charInstIds 占位自愈 + 干员排班对齐（老存档空数组 [] 在这里补成 -1 占位，
        // 顺便把 building.chars 的 roomSlotId/index/changeScale 纠正到真实槽位，避免床位错位）
        if (syncBuildingCharsPlacement(building, userData)) {
            dirty = true;
        }

        // 信赖气泡：每个 04:00 / 16:00 刷新点生成一次
        if (refreshFavorBubbles(building, now)) {
            dirty = true;
        }

        // 空闲干员身上残留的 bubble.normal 会变成右上角点不到的「幽灵气泡」，
        // 每次时间推进顺手清掉（只清 normal，assist/private 保留）
        if (clearIdleCharBubbles(userData)) {
            dirty = true;
        }

        refreshLaborBuffSpeed(building, userData);

        JSONObject status = building.getJSONObject("status");
        JSONObject labor = status == null ? null : status.getJSONObject("labor");
        if (labor != null) {
            int max = labor.getIntValue("maxValue");
            int value = labor.getIntValue("value");
            long last = labor.getLongValue("lastUpdateTime");
            if (last <= 0 || last > now) {
                labor.put("lastUpdateTime", now);
                dirty = true;
            } else if (max > 0) {
                double buff = labor.getDoubleValue("buffSpeed");
                double rate = 1.0 + Math.max(0, buff);          // ??
                double pp = labor.getDoubleValue("processPoint") + (now - last) * rate;
                boolean changed = false;
                while (pp >= LABOR_POINT_PER_DRONE && value < max) {
                    pp -= LABOR_POINT_PER_DRONE;
                    value++;
                    changed = true;
                }
                if (value >= max) {
                    pp = 0;
                } else if (pp >= LABOR_POINT_PER_DRONE) {
                    pp = LABOR_POINT_PER_DRONE - 0.01;
                }
                labor.put("value", value);
                labor.put("processPoint", (long) Math.round(pp));
                labor.put("lastUpdateTime", now);
                if (changed) {
                    ArknightsApplication.LOGGER.info("[building] 无人机恢复 {}/{}（buffSpeed={}）", value, max, buff);
                }
                dirty = true;
            }
        }

        JSONObject rooms = building.getJSONObject("rooms");
        JSONObject manu = rooms == null ? null : rooms.getJSONObject("MANUFACTURE");
        JSONObject slots = building.getJSONObject("roomSlots");
        if (manu != null && !manu.isEmpty()) {
            for (String slotId : new ArrayList<>(manu.keySet())) {
                JSONObject node = manu.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                long persistedLast = node.getLongValue("lastUpdateTime");
                int beforeOut = node.getIntValue("outputSolutionCnt");
                int beforeState = node.getIntValue("state");

                int level = 1;
                JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
                if (slot != null) {
                    level = Math.max(1, slot.getIntValue("level"));
                }
                advanceManufacture(node, level, now);
                // 干员建筑技能加成统一由 repairRoomData 叠加到全局倍率上（见 MANUFACTURE 分支）

                boolean produced = node.getIntValue("outputSolutionCnt") != beforeOut;
                boolean stateChanged = node.getIntValue("state") != beforeState;
                if (produced || stateChanged) {
                    dirty = true;
                } else if (node.getIntValue("state") == 1 && now - persistedLast >= 5) {
                    dirty = true;
                }
            }
        }

        JSONObject trade = rooms == null ? null : rooms.getJSONObject("TRADING");
        if (trade != null && !trade.isEmpty()) {
            for (String slotId : new ArrayList<>(trade.keySet())) {
                JSONObject node = trade.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                int level = 1;
                JSONArray slotChars = null;
                JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
                if (slot != null) {
                    level = Math.max(1, slot.getIntValue("level"));
                    slotChars = slot.getJSONArray("charInstIds");
                }
                if (advanceTrading(node, level, now, slotChars)) {
                    dirty = true;
                }
                // 按进驻干员的建筑技能重算贸易站效率（心情归零不生效）+ 控制中枢全局加成
                applyRoomBuff(node, userData, slots, slotId, "TRADING");
                double tradeGlobal = controlGlobalBonus(userData, "所有贸易站")
                        + controlGlobalBonus(userData, "所有生产");
                if (tradeGlobal > 0 && node.getJSONObject("buff") != null) {
                    JSONObject tb = node.getJSONObject("buff");
                    tb.put("speed", Math.round((tb.getDoubleValue("speed") + tradeGlobal) * 100) / 100.0);
                }
            }
        }

        if (repairRoomData(userData) > 0) {
            dirty = true;
        }

        JSONObject recycle = rooms == null ? null : rooms.getJSONObject("RECYCLE");
        if (recycle != null && !recycle.isEmpty()) {
            for (String slotId : new ArrayList<>(recycle.keySet())) {
                JSONObject node = recycle.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                int level = 1;
                JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
                if (slot != null) {
                    level = Math.max(1, slot.getIntValue("level"));
                }
                refreshRecycleNode(node, slot, level, userData, slotId);
                if (advanceRecycle(node, level, now)) {
                    dirty = true;
                }
            }
        }

        JSONObject meetingRooms = rooms == null ? null : rooms.getJSONObject("MEETING");
        if (meetingRooms != null && !meetingRooms.isEmpty()) {
            long dailyStart = dailyResetTs(now);
            for (String slotId : new ArrayList<>(meetingRooms.keySet())) {
                JSONObject node = meetingRooms.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
                JSONArray stationed = slot == null ? null : slot.getJSONArray("charInstIds");
                // 按进驻干员的建筑技能重算会客室效率（心情归零不生效）
                applyRoomBuff(node, userData, slots, slotId, "MEETING");
                int onDuty = 0;
                if (stationed != null) {
                    for (int i = 0; i < stationed.size(); i++) {
                        Integer v = stationed.getInteger(i);
                        if (v != null && v > 0) {
                            onDuty++;
                        }
                    }
                }
                long produced = node.getLongValue("clueProduceTs");
                Object pendingRaw = node.get("dailyReward");
                boolean hasPending = pendingRaw instanceof JSONObject && !((JSONObject) pendingRaw).isEmpty();
                if (onDuty > 0 && produced < dailyStart && !hasPending) {
                    node.put("dailyReward", makeClueItem(userData, null, missingFaction(node), now, 1));
                    node.put("clueProduceTs", dailyStart);
                    dirty = true;
                    ArknightsApplication.LOGGER.info("[building] meeting {} daily clue ready in dailyReward (onDuty={})",
                            slotId, onDuty);
                }
                JSONObject board = node.getJSONObject("board");
                int factionsOnBoard = board == null ? 0 : board.size();
                long last = node.getLongValue("lastUpdateTime");
                // 官服公式（building_data.meetingData）：speed = gatheringSpeed × (1 + basicSpeedBuff + 干员加成)
                int meetLevel = slot == null ? 1 : Math.max(1, slot.getIntValue("level"));
                double baseGather = meetingGatheringSpeed(meetLevel);
                double basicBuff = meetingBasicSpeedBuff();
                JSONObject buffNode = node.getJSONObject("buff");
                double opBuff = buffNode == null ? 0 : buffNode.getDoubleValue("speed");
                double speed = Math.max(1, baseGather * (1 + basicBuff + opBuff));
                node.put("speed", (long) Math.round(speed));
                double pp = node.getDoubleValue("processPoint");
                JSONObject infoShareNode = node.getJSONObject("infoShare");
                boolean exchanging = infoShareNode != null && infoShareNode.getLongValue("ts") > 0;
                if (factionsOnBoard >= 7) {
                    if (pp <= 0) {
                        pp = CLUE_EXCHANGE_POINTS;
                        node.put("clueExchangeStartedTs", now);
                        dirty = true;
                        ArknightsApplication.LOGGER.info("[building] 会客室线索交流开始（7 条齐全）");
                    }
                } else if (onDuty > 0 && !exchanging) {
                    // 干员进驻后自动收集线索：每 socialResourceLimit(7200000) 点产出一条，
                    // 库存上限 socialSlotNum(10) 条，满了就停在 0 点。
                    if (pp <= 0) {
                        pp = CLUE_EXCHANGE_POINTS;
                    }
                }
                if (pp > 0 && last > 0 && last <= now) {
                    long elapsed = now - last;
                    double left = pp - elapsed * speed;
                    if (factionsOnBoard >= 7 || exchanging) {
                        if (left <= 0) {
                            left = 0;
                            JSONObject isNode = node.getJSONObject("infoShare");
                            if (isNode == null) {
                                isNode = new JSONObject(true);
                                isNode.put("ts", 0L);
                                node.put("infoShare", isNode);
                            }
                            isNode.put("reward", 1);
                            node.put("clueExchangeReady", true);
                            ArknightsApplication.LOGGER.info("[building] info share expired, waiting to claim");
                            dirty = true;
                        }
                        node.put("processPoint", (long) Math.round(left));
                        node.put("completeWorkTime", now + (long) Math.ceil(left / speed));
                        dirty = true;
                    } else if (onDuty > 0) {
                        // 自动收集：把这段时间的进度结算成线索
                        JSONArray stock = node.getJSONArray("ownStock");
                        if (stock == null) {
                            stock = new JSONArray();
                            node.put("ownStock", stock);
                        }
                        int collected = 0;
                        int cap = clueStockCap();
                        while (left <= 0) {
                            if (stock.size() >= cap) {
                                left = 0;
                                break;
                            }
                            String faction = missingFaction(node);
                            stock.add(makeClueItem(userData, null, faction, now, stock.size() + 1));
                            collected++;
                            left += CLUE_EXCHANGE_POINTS;
                        }
                        if (collected > 0) {
                            dirty = true;
                            ArknightsApplication.LOGGER.info("[building] meeting {} 自动收集线索 {} 条（库存 {}）",
                                    slotId, collected, stock.size());
                        }
                        node.put("processPoint", (long) Math.round(Math.max(0, left)));
                        node.put("completeWorkTime", now + (long) Math.ceil(Math.max(0, left) / speed));
                        dirty = true;
                    } else {
                        node.put("processPoint", (long) Math.round(Math.max(0, pp)));
                        node.put("completeWorkTime", now + (long) Math.ceil(Math.max(0, pp) / speed));
                    }
                } else {
                    node.put("processPoint", (long) Math.round(Math.max(0, pp)));
                    node.put("completeWorkTime", now + (long) Math.ceil(Math.max(0, pp) / speed));
                }
                node.put("lastUpdateTime", now);
                JSONObject infoShare = node.getJSONObject("infoShare");
                if (infoShare != null) {
                    long shareTs = infoShare.getLongValue("ts");
                    if (shareTs > 0 && now >= shareTs && infoShare.getIntValue("reward") == 0) {
                        infoShare.put("reward", 1);
                        node.put("clueExchangeReady", true);
                        ArknightsApplication.LOGGER.info("[building] info share expired, reward=1 (claimable)");
                        dirty = true;
                    }
                }
                JSONObject leaveNode = node.getJSONObject("messageLeave");
                if (leaveNode != null) {
                    JSONObject spNode = leaveNode.getJSONObject("sp");
                    if (spNode == null) {
                        spNode = new JSONObject(true);
                        spNode.put("lastWeek", 0);
                        spNode.put("lastWeekSum", 0);
                        spNode.put("thisWeek", 0);
                        spNode.put("thisWeekSum", 0);
                        leaveNode.put("sp", spNode);
                    }
                    long lastSpTs = leaveNode.getLongValue("lastUpdateSpTs");
                    long thisWeekStart = com.hypergryph.arknights.core.dao.visitDao.weekStartTs(now);
                    if (lastSpTs > 0
                            && com.hypergryph.arknights.core.dao.visitDao.weekStartTs(lastSpTs) < thisWeekStart) {
                        spNode.put("lastWeek", spNode.getIntValue("thisWeek"));
                        spNode.put("lastWeekSum", spNode.getIntValue("thisWeekSum"));
                        spNode.put("thisWeek", 0);
                        spNode.put("thisWeekSum", 0);
                        leaveNode.put("lastUpdateSpTs", now);
                        dirty = true;
                        ArknightsApplication.LOGGER.info("[building] 留言板跨周翻转 lastWeek={} lastWeekSum={}",
                                spNode.getIntValue("lastWeek"), spNode.getIntValue("lastWeekSum"));
                    } else if (lastSpTs <= 0) {
                        leaveNode.put("lastUpdateSpTs", now);
                    }
                }
                // 用访客表的真实数据校准留言板计数：本周待领 = 未领访客×30，已领 = 已领访客×30。
                // 这样红点状态永远和「访客列表」自洽，不会因为历史增量操作残留。
                try {
                    long ownerUid = userData.getJSONObject("status") == null ? 0
                            : userData.getJSONObject("status").getLongValue("uid");
                    long ws = com.hypergryph.arknights.core.dao.visitDao.weekStartTs(now);
                    int unclaimed = com.hypergryph.arknights.core.dao.visitDao.countUnclaimed(ownerUid);
                    int claimedCnt = com.hypergryph.arknights.core.dao.visitDao.countClaimedSince(ownerUid, ws);
                    JSONObject lv = node.getJSONObject("messageLeave");
                    if (lv != null) {
                        JSONObject spn = lv.getJSONObject("sp");
                        if (spn == null) {
                            spn = new JSONObject(true);
                            spn.put("lastWeek", 0);
                            spn.put("lastWeekSum", 0);
                            lv.put("sp", spn);
                        }
                        int wantWeek = unclaimed * 30;
                        int wantSum = claimedCnt * 30;
                        if (spn.getIntValue("thisWeek") != wantWeek) {
                            spn.put("thisWeek", wantWeek);
                            dirty = true;
                        }
                        if (spn.getIntValue("thisWeekSum") != wantSum) {
                            spn.put("thisWeekSum", wantSum);
                            dirty = true;
                        }
                    }
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[building] 校准留言板计数失败: {}", e.toString());
                }
                normalizeClues(userData, null, node);
            }
        }

        JSONObject hire = rooms == null ? null : rooms.getJSONObject("HIRE");
        if (hire != null && !hire.isEmpty()) {
            for (String slotId : new ArrayList<>(hire.keySet())) {
                JSONObject node = hire.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
                int level = slot == null ? 1 : Math.max(1, slot.getIntValue("level"));
                int cap = level >= 3 ? 3 : (level >= 2 ? 2 : 1);
                long last = node.getLongValue("lastUpdateTime");
                if (last <= 0 || last > now) {
                    node.put("lastUpdateTime", now);
                    continue;
                }
                // 不截断离线时长：办公室招募刷新按真实离线时间补算（原来 3600s 上限会吞进度）
                long elapsed = now - last;
                // 办公室速度：基础 100 ×（1 + 干员技能），并写回顶层 speed 供客户端显示
                double speed = hireSpeed(node);
                if (node.getDoubleValue("speed") != speed) {
                    node.put("speed", speed);
                }
                double pp = node.getDoubleValue("processPoint") + elapsed * speed;
                int count = node.getIntValue("refreshCount");
                boolean changed = false;
                while (pp >= HIRE_REFRESH_POINT && count < cap) {
                    pp -= HIRE_REFRESH_POINT;
                    count++;
                    changed = true;
                }
                if (pp >= HIRE_REFRESH_POINT) {
                    pp = HIRE_REFRESH_POINT;
                }
                node.put("processPoint", (long) Math.round(pp));
                node.put("refreshCount", count);
                node.put("lastUpdateTime", now);
                if (changed) {
                    ArknightsApplication.LOGGER.info("[building] 办公室 {} 联络点数恢复 {}/{}", slotId, count, cap);
                    dirty = true;
                }
            }
        }
        JSONObject training = rooms == null ? null : rooms.getJSONObject("TRAINING");
        if (training != null && !training.isEmpty()) {
            for (String slotId : new ArrayList<>(training.keySet())) {
                JSONObject node = training.getJSONObject(slotId);
                if (node != null && advanceTraining(userData, node, now)) {
                    dirty = true;
                }
            }
        }

        // 5) 干员心情（building.chars[].ap）：派驻消??空闲回?
        if (advanceBuildingCharsAp(building, userData, now)) {
            dirty = true;
        }
        return dirty;
    }

    private static final int CHAR_AP_MAX = 8640000;
    /** 理智→无人机比例（building_data.json apToLaborRatio = 2：1 理智 = 2 无人机） */
    private static final int AP_TO_LABOR_RATIO = 2;
    private static final double CHAR_AP_PER_SECOND = 360000.0 / 3600.0;
    /** 访问好友：每位 30 信用点，每日最多 10 位不同好友（官服 30×10=300） */
    private static final int VISIT_CREDIT_PER_FRIEND = 30;
    private static final int VISIT_DAILY_FRIEND_LIMIT = 10;

    private static double dormRecoverPerSecond(int comfort, int level) {
        double base = 160;
        try {
            base = DORM_DATA.getJSONArray("phases")
                    .getJSONObject(Math.max(0, level - 1)).getDoubleValue("manpowerRecover");
        } catch (Exception ignored) {
            // 数据缺失?1 ?160
        }
        double factor = COMFORT_RECOVER_FACTOR > 0 ? COMFORT_RECOVER_FACTOR : 25;
        return base + comfort / factor;
    }


    /** 心情速率换算：1 心情/小时 = 100 单位/秒（与 CHAR_AP_PER_SECOND 一致） */
    private static final double MOOD_UNITS_PER_HOUR = 100.0;

    /**
     * 解析技能描述里对**自身心情速率**的修正，返回「每小时心情变化」
     * （正数 = 更省/恢复，负数 = 更费）；无条件表述才算，解析不到返回 0。
     */
    static double parseMoodRatePerHour(String description) {
        if (description == null) {
            return 0;
        }
        String text = description.replaceAll("<[^>]*>", "");
        // 带条件的技能不做静态推断
        for (String cond : new String[]{"每有", "每个", "每存在", "每名", "如果", "当与",
                "配方", "数量", "宿舍内每"}) {
            if (text.contains(cond)) {
                return 0;
            }
        }
        java.util.regex.Matcher cost = java.util.regex.Pattern
                .compile("心情每小时消耗\\s*([+\\-])\\s*(\\d+(?:\\.\\d+)?)").matcher(text);
        if (cost.find()) {
            double v = Double.parseDouble(cost.group(2));
            return "-".equals(cost.group(1)) ? v : -v;
        }
        java.util.regex.Matcher rec = java.util.regex.Pattern
                .compile("自身心情每小时恢复\\s*([+\\-])\\s*(\\d+(?:\\.\\d+)?)").matcher(text);
        if (rec.find()) {
            double v = Double.parseDouble(rec.group(2));
            return "-".equals(rec.group(1)) ? -v : v;
        }
        return 0;
    }

    /** 该干员在当前房间提供的心情速率修正（每小时，正=更省/恢复） */
    private static double charMoodRatePerHour(JSONObject userData, String instId, String roomType) {
        if (userData == null || instId == null || roomType == null) {
            return 0;
        }
        JSONObject troop = userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject c = troopChars == null ? null : troopChars.getJSONObject(instId);
        if (c == null || BUILDING_CHAR_BUFFS == null || BUILDING_BUFFS == null) {
            return 0;
        }
        JSONObject def = BUILDING_CHAR_BUFFS.getJSONObject(c.getString("charId"));
        JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
        if (groups == null) {
            return 0;
        }
        int phase = c.getIntValue("evolvePhase");
        int level = c.getIntValue("level");
        double total = 0;
        for (int g = 0; g < groups.size(); g++) {
            JSONObject grp = groups.getJSONObject(g);
            JSONArray buffData = grp == null ? null : grp.getJSONArray("buffData");
            if (buffData == null) {
                continue;
            }
            for (int k = 0; k < buffData.size(); k++) {
                JSONObject bd = buffData.getJSONObject(k);
                if (bd == null) {
                    continue;
                }
                JSONObject cond = bd.getJSONObject("cond");
                if (cond != null) {
                    if (phase < phaseOf(cond.getString("phase"))
                            || level < cond.getIntValue("level")) {
                        continue;
                    }
                }
                JSONObject buffDef = BUILDING_BUFFS.getJSONObject(bd.getString("buffId"));
                if (buffDef == null || !roomType.equals(buffDef.getString("roomType"))) {
                    continue;
                }
                total += parseMoodRatePerHour(buffDef.getString("description"));
            }
        }
        return total;
    }



    /**
     * 制造站 buff.speed 的唯一计算入口：
     * (设施生产倍率 - 1) + 干员技能（按配方 targets）+ 控制中枢全局加成。
     * repairRoomData 与 changeFormula 都必须走这里，避免两边各算一套把对方的加成冲掉。
     */
    static double manufactureBuffSpeed(JSONObject userData, String slotId, JSONObject node) {
        double ps = basementProduceSpeed();
        String formulaType = manufactFormulaType(node == null ? null : node.getString("formulaId"));
        JSONObject slots = userData == null ? null
                : userData.getJSONObject("building") == null ? null
                : userData.getJSONObject("building").getJSONObject("roomSlots");
        double charBonus = roomCharBuffSpeed(userData, slots, slotId, "MANUFACTURE", formulaType)
                + controlGlobalBonus(userData, "所有制造站")
                + controlGlobalBonus(userData, "所有生产");
        return Math.round((ps - 1.0 + charBonus) * 1000) / 1000.0;
    }


    /** 制造站仓库容量的唯一计算入口：等级基础 + 干员容量技能（心情归零不计） */
    static int manufactureCapacity(JSONObject userData, String slotId, int level) {
        int base = manufactOutputCapacity(level);
        JSONObject slots = userData == null || userData.getJSONObject("building") == null
                ? null : userData.getJSONObject("building").getJSONObject("roomSlots");
        return base + roomCharCapacityBonus(userData, slots, slotId, "MANUFACTURE");
    }


    /** 访问好友给多少信用点：同一好友当日重复访问 0；当日已访问满 10 位好友 0；否则 30 */
    static int visitCreditGain(boolean alreadyVisitedToday, int distinctVisitedToday) {
        if (alreadyVisitedToday) {
            return 0;
        }
        return distinctVisitedToday >= VISIT_DAILY_FRIEND_LIMIT ? 0 : VISIT_CREDIT_PER_FRIEND;
    }


    /** 该线索是否正在会客室线索板（board）上使用 —— 使用中不允许寄出 */
    static boolean clueOnBoard(JSONObject node, String clueId) {
        if (node == null || clueId == null) {
            return false;
        }
        JSONObject board = node.getJSONObject("board");
        return board != null && board.containsKey(clueId);
    }

    /** 办公室联络速度：基础 100 ×（1 + 干员技能加成），幂等（不读旧 speed 以免重复乘） */
    static double hireSpeed(JSONObject node) {
        double base = 100.0;
        if (node == null) {
            return base;
        }
        JSONObject buff = node.getJSONObject("buff");
        double op = buff == null ? 0.0 : buff.getDoubleValue("speed");
        return Math.round(base * (1.0 + op) * 100) / 100.0;
    }

    private static double charApRate(JSONObject room, String roomType, int level) {
        if (roomType == null || roomType.isEmpty()) {
            return 0.0;
        }
        if ("DORMITORY".equals(roomType)) {
            int comfort = room == null ? 0 : room.getIntValue("comfort");
            return dormRecoverPerSecond(comfort, level);
        }
        if ("MANUFACTURE".equals(roomType) || "TRADING".equals(roomType)) {
            return room != null && room.getIntValue("state") == 1 ? -CHAR_AP_PER_SECOND : 0.0;
        }
        return -CHAR_AP_PER_SECOND;
    }

    /**
     * 读取 data/excel/building_data.json 里
     * {@code rooms.<roomId>.phases[level-1].maxStationedNum}。
     * 房间不存在 / 等级越界 / 该房间本来就不住人（电梯井、走廊 maxStationedNum=0）返回 0。
     */
    private static int maxStationedNumOf(String roomId, int level) {
        if (roomId == null || roomId.isEmpty() || "NONE".equals(roomId)) {
            return 0;
        }
        loadLayout();
        JSONObject def = ROOMS_TABLE == null ? null : ROOMS_TABLE.getJSONObject(roomId);
        JSONArray phases = def == null ? null : def.getJSONArray("phases");
        if (phases == null || phases.isEmpty()) {
            return 0;
        }
        int idx = Math.max(0, Math.min(phases.size() - 1, level - 1));
        JSONObject phase = phases.getJSONObject(idx);
        return phase == null ? 0 : Math.max(0, phase.getIntValue("maxStationedNum"));
    }

    /**
     * 把槽位 {@code charInstIds} 幂等补齐成官服形状
     * {@code [id,...,-1,...]}，长度 = maxStationedNum。
     * 老存档里硬写成空数组 {@code []}（长度 0）的宿舍会在这里自愈；已有干员的**下标位置一律保留**，
     * 只有长度不足才在尾部补 -1。返回是否真的改了。
     */
    private static boolean normalizeSlotCharInstIds(JSONObject slot, String roomId) {
        if (slot == null) {
            return false;
        }
        int level = Math.max(1, slot.getIntValue("level"));
        int max = maxStationedNumOf(roomId, level);
        if (max <= 0) {
            return false;
        }
        JSONArray ids = slot.getJSONArray("charInstIds");
        if (ids == null) {
            JSONArray fresh = new JSONArray();
            for (int i = 0; i < max; i++) {
                fresh.add(-1);
            }
            slot.put("charInstIds", fresh);
            return true;
        }
        if (ids.size() < max) {
            while (ids.size() < max) {
                ids.add(-1);
            }
            return true;
        }
        if (ids.size() == max) {
            return false;
        }
        // 历史脏数据超长：先裁尾部空占位，尾部全是真实干员才按 max 截断（保住靠前的真实下标）
        boolean changed = false;
        while (ids.size() > max) {
            Integer tail = ids.getInteger(ids.size() - 1);
            if (tail != null && tail > 0) {
                break;
            }
            ids.remove(ids.size() - 1);
            changed = true;
        }
        while (ids.size() > max) {
            ids.remove(ids.size() - 1);
            changed = true;
        }
        return changed;
    }

    /** 遍历 building.roomSlots 全量补齐 charInstIds 占位，返回修补的槽位数 */
    static int normalizeAllSlotCharInstIds(JSONObject building) {
        JSONObject slots = building == null ? null : building.getJSONObject("roomSlots");
        if (slots == null || slots.isEmpty()) {
            return 0;
        }
        int fixed = 0;
        for (String slotId : new ArrayList<>(slots.keySet())) {
            JSONObject slot = slots.getJSONObject(slotId);
            if (slot == null) {
                continue;
            }
            if (normalizeSlotCharInstIds(slot, slot.getString("roomId"))) {
                fixed++;
            }
        }
        return fixed;
    }

    /**
     * 清掉单个干员残留的普通信赖气泡 {@code bubble.normal}。
     * **只动 normal**，基建副手 {@code bubble.assist} 与私人宿舍 {@code bubble.private} 完整保留。
     */
    private static boolean clearCharNormalBubble(JSONObject c) {
        if (c == null) {
            return false;
        }
        JSONObject bubble = c.getJSONObject("bubble");
        JSONObject normal = bubble == null ? null : bubble.getJSONObject("normal");
        if (normal == null) {
            return false;
        }
        if (normal.getIntValue("add") <= 0 && normal.getLongValue("ts") <= 0) {
            return false;
        }
        bubble.put("normal", bubbleNode(-1, 0));
        return true;
    }

    /**
     * 空闲态干员（{@code roomSlotId} 为空）身上不该挂 bubble.normal
     * （官服只给进驻干员刷普通信赖气泡）。残留的普通气泡就是右上角点不到的「幽灵气泡」。
     * 返回是否清理过。assist / private 不动。
     */
    static boolean clearIdleCharBubbles(JSONObject userData) {
        JSONObject building = userData == null ? null : userData.getJSONObject("building");
        JSONObject chars = building == null ? null : building.getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (String key : new ArrayList<>(chars.keySet())) {
            JSONObject c = chars.getJSONObject(key);
            if (c == null) {
                continue;
            }
            String slotId = c.getString("roomSlotId");
            if (slotId != null && !slotId.isEmpty()) {
                continue;
            }
            if (clearCharNormalBubble(c)) {
                changed = true;
            }
        }
        return changed;
    }

    /**
     * 干员心情变化速率（客户端 {@code changeScale}）。
     * 宿舍 = 正回复，工作间 = 负消耗，空闲 = 0；与 {@link #charApRate} 同源，
     * 保证写进 building.chars 的 changeScale 与 advanceBuildingCharsAp 实际结算一致。
     */
    private static int calcCharChangeScale(JSONObject charNode, JSONObject roomSlot, String roomId) {
        return calcCharChangeScale(charNode, roomSlot, roomId, null);
    }

    /** 带房间节点的重载：宿舍需要 rooms.<type>.<slot>.comfort 才算得出真实回复速率 */
    private static int calcCharChangeScale(JSONObject charNode, JSONObject roomSlot, String roomId,
                                           JSONObject roomNode) {
        if (roomId == null || roomId.isEmpty() || "NONE".equals(roomId)) {
            return 0;
        }
        int level = roomSlot == null ? 1 : Math.max(1, roomSlot.getIntValue("level"));
        double rate = charApRate(roomNode, roomId, level);
        return (int) Math.round(rate);
    }

    /** 深拷贝 building.chars，用于「时间推进前后」对比出同刻刷新的气泡与心情增量 */
    private static JSONObject snapshotChars(JSONObject chars) {
        JSONObject snap = new JSONObject(true);
        if (chars == null) {
            return snap;
        }
        for (String key : new ArrayList<>(chars.keySet())) {
            JSONObject c = chars.getJSONObject(key);
            if (c != null) {
                snap.put(key, c.clone());
            }
        }
        return snap;
    }

    /**
     * 槽位 ↔ 干员排班自愈。
     * 1) 清理槽位 charInstIds 里的非法/已不存在干员（保留稀疏下标，位置填 -1，不压缩）；
     * 2) 按 maxStationedNum 幂等补齐 -1 占位（老存档空数组 [] 自愈）；
     * 3) 把 building.chars 的 roomSlotId/index 对齐槽位真实位置，并按房间写回 changeScale；
     * 4) 干员自称在某槽位、槽位里却没有他 → 视为空闲（清 roomSlotId/index、清残留 bubble.normal）。
     * 返回是否发生了修改。
     */
    static boolean syncBuildingCharsPlacement(JSONObject building, JSONObject userData) {
        JSONObject slots = building == null ? null : building.getJSONObject("roomSlots");
        if (slots == null || slots.isEmpty()) {
            return false;
        }
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject chars = building.getJSONObject("chars");
        JSONObject rooms = building.getJSONObject("rooms");
        boolean changed = false;

        java.util.Map<String, Object[]> stationed = new java.util.HashMap<>();
        for (String slotId : new ArrayList<>(slots.keySet())) {
            JSONObject slot = slots.getJSONObject(slotId);
            if (slot == null) {
                continue;
            }
            String roomId = slot.getString("roomId");
            JSONArray ids = slot.getJSONArray("charInstIds");
            if (ids != null) {
                boolean slotChanged = false;
                for (int i = 0; i < ids.size(); i++) {
                    Integer v = ids.getInteger(i);
                    if (v == null || v <= 0) {
                        if (v == null || v != -1) {
                            ids.set(i, -1);
                            slotChanged = true;
                        }
                        continue;
                    }
                    if (troopChars != null && !troopChars.containsKey(String.valueOf(v))) {
                        ids.set(i, -1);
                        slotChanged = true;
                        continue;
                    }
                    stationed.put(String.valueOf(v), new Object[]{slotId, i});
                }
                if (slotChanged) {
                    changed = true;
                }
            }
            if (normalizeSlotCharInstIds(slot, roomId)) {
                changed = true;
            }
        }

        if (chars != null) {
            for (String key : new ArrayList<>(chars.keySet())) {
                JSONObject c = chars.getJSONObject(key);
                if (c == null) {
                    continue;
                }
                Object[] hit = stationed.get(key);
                String own = c.getString("roomSlotId");
                if (hit == null) {
                    if (own != null && !own.isEmpty()) {
                        c.put("roomSlotId", "");
                        c.put("index", -1);
                        c.put("changeScale", 0);
                        c.put("lastApAddTime", ArknightsApplication.getTimestamp());
                        clearCharNormalBubble(c);
                        changed = true;
                    }
                    continue;
                }
                String slotId = (String) hit[0];
                int index = (Integer) hit[1];
                JSONObject slot = slots.getJSONObject(slotId);
                String roomId = slot == null ? null : slot.getString("roomId");
                JSONObject roomNode = null;
                if (rooms != null && roomId != null) {
                    JSONObject bucket = rooms.getJSONObject(roomId);
                    roomNode = bucket == null ? null : bucket.getJSONObject(slotId);
                }
                int scale = calcCharChangeScale(c, slot, roomId, roomNode);
                boolean dirtyChar = false;
                if (!slotId.equals(own)) {
                    c.put("roomSlotId", slotId);
                    dirtyChar = true;
                }
                if (c.getIntValue("index") != index) {
                    c.put("index", index);
                    dirtyChar = true;
                }
                if (c.getIntValue("changeScale") != scale) {
                    c.put("changeScale", scale);
                    dirtyChar = true;
                }
                if (dirtyChar) {
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static boolean advanceBuildingCharsAp(JSONObject building, JSONObject userData, long now) {
        JSONObject chars = building.getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return false;
        }
        JSONObject slots = building.getJSONObject("roomSlots");
        JSONObject rooms = building.getJSONObject("rooms");

        java.util.Map<String, String> dutySlot = new java.util.HashMap<>();
        if (slots != null) {
            for (String slotId : slots.keySet()) {
                JSONObject slot = slots.getJSONObject(slotId);
                if (slot == null || slot.getIntValue("state") != 2) {
                    continue;
                }
                JSONArray ids = slot.getJSONArray("charInstIds");
                if (ids == null) {
                    continue;
                }
                for (int i = 0; i < ids.size(); i++) {
                    dutySlot.put(String.valueOf(ids.get(i)), slotId);
                }
            }
        }

        boolean dirty = false;
        for (String key : new ArrayList<>(chars.keySet())) {
            JSONObject c = chars.getJSONObject(key);
            if (c == null) {
                continue;
            }
            long lastAp = c.getLongValue("lastApAddTime");
            if (lastAp <= 0 || lastAp > now) {
                c.put("lastApAddTime", now);
                dirty = true;
                continue;
            }
            long elapsed = now - lastAp;
            if (elapsed <= 0) {
                continue;
            }
            // 干员心情按真实离线时长恢复，不再截断到 600s

            String slotId = dutySlot.get(key);
            if (slotId == null) {
                String own = c.getString("roomSlotId");
                if (own != null && !own.isEmpty() && slots != null && slots.containsKey(own)) {
                    slotId = own;
                }
            }

            String roomType = null;
            int level = 1;
            JSONObject roomNode = null;
            if (slotId != null) {
                JSONObject slot = slots.getJSONObject(slotId);
                if (slot != null) {
                    roomType = slot.getString("roomId");
                    level = Math.max(1, slot.getIntValue("level"));
                    if (rooms != null && roomType != null) {
                        JSONObject bucket = rooms.getJSONObject(roomType);
                        if (bucket != null) {
                            roomNode = bucket.getJSONObject(slotId);
                        }
                    }
                }
            }

            double rate = charApRate(roomNode, roomType, level);
            // 叠加干员技能的心情速率修正（每小时心情变化 × 100 单位/秒）
            double moodPerHour = charMoodRatePerHour(userData, key, roomType);
            if (moodPerHour != 0) {
                rate += moodPerHour * MOOD_UNITS_PER_HOUR;
            }
            int ap = c.containsKey("ap") ? c.getIntValue("ap") : CHAR_AP_MAX;
            if (rate == 0.0) {
                c.put("changeScale", 0);
                c.put("lastApAddTime", now);
                if (ap != CHAR_AP_MAX && !"DORMITORY".equals(roomType)) {
                    // 空闲/停摆：既不消耗也不回?
                }
                continue;
            }

            long deltaUnits = (long) Math.abs(elapsed * rate);
            if (deltaUnits <= 0) {
                c.put("lastApAddTime", now);
                continue;
            }
            int newAp;
            if (rate < 0) {
                newAp = (int) Math.max(0, ap - deltaUnits);
                c.put("workTime", c.getLongValue("workTime") + elapsed);
            } else {
                newAp = (int) Math.min(CHAR_AP_MAX, ap + deltaUnits);
            }
            c.put("changeScale", (int) Math.round(rate));
            if (newAp != ap) {
                c.put("ap", newAp);
                dirty = true;
            }
            c.put("lastApAddTime", now);
        }
        return dirty;
    }

    /** 是否有干员正在宿舍恢复心情（changeScale > 0 且所在槽位是 DORMITORY） */
    private static boolean hasDormRecovering(JSONObject userData) {
        JSONObject building = userData.getJSONObject("building");
        if (building == null) {
            return false;
        }
        JSONObject chars = building.getJSONObject("chars");
        JSONObject slots = building.getJSONObject("roomSlots");
        if (chars == null || slots == null) {
            return false;
        }
        for (String key : chars.keySet()) {
            JSONObject c = chars.getJSONObject(key);
            if (c == null || c.getIntValue("changeScale") <= 0) {
                continue;
            }
            String slotId = c.getString("roomSlotId");
            if (slotId == null) {
                continue;
            }
            JSONObject slot = slots.getJSONObject(slotId);
            if (slot != null && "DORMITORY".equals(slot.getString("roomId"))) {
                return true;
            }
        }
        return false;
    }

    private static synchronized void loadLayout() {        if (LAYOUT_SLOTS != null) {
            return;
        }
        String path = System.getProperty("user.dir") + "/data/excel/building_data.json";
        try {
            String content = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
            JSONObject data = JSON.parseObject(content);
            JSONObject v0 = data.getJSONObject("layouts").getJSONObject("v0");
            LAYOUT_SLOTS = v0.getJSONObject("slots");
            LAYOUT_CLEAN_COSTS = v0.getJSONObject("cleanCosts");
            ROOMS_TABLE = data.getJSONObject("rooms");
            ROOM_UNLOCK_CONDS = data.getJSONObject("roomUnlockConds");
            MANUFACT_DATA = data.getJSONObject("manufactData");
            TRADING_DATA = data.getJSONObject("tradingData");
            MANUFACT_FORMULAS = data.getJSONObject("manufactFormulas");
            WORKSHOP_FORMULAS = data.getJSONObject("workshopFormulas");
            DORM_DATA = data.getJSONObject("dormData");
            double factor = data.getDoubleValue("comfortManpowerRecoverFactor");
            COMFORT_RECOVER_FACTOR = factor > 0 ? factor : 25;
            try {
                JSONObject custom = data.getJSONObject("customData");
                FURNITURES_CHAR_TABLE = custom.getJSONObject("furnitures");
                FURNITURE_GROUPS = custom.getJSONObject("groups");
            } catch (Exception ignored) {
                FURNITURES_CHAR_TABLE = new JSONObject();
                FURNITURE_GROUPS = new JSONObject();
            }
            try {
                BUILDING_CHAR_BUFFS = data.getJSONObject("chars");
                BUILDING_BUFFS = data.getJSONObject("buffs");
            } catch (Exception ignored) {
                BUILDING_CHAR_BUFFS = new JSONObject();
                BUILDING_BUFFS = new JSONObject();
            }
            try {
                RECYCLE_DATA = data.getJSONObject("recycleData");
                RECYCLE_CONSTS = data.getJSONObject("recycleRoomConsts");
                RECYCLE_INPUTS = data.getJSONObject("recycleRoomInputItemDatas");
                RECYCLE_POOLS = data.getJSONObject("recycleRoomOutputPoolDatas");
                RECYCLE_POOL_CONTENT = data.getJSONObject("recycleRoomOutputPoolContentDatas");
            } catch (Exception ignored) {
                RECYCLE_DATA = new JSONObject();
                RECYCLE_CONSTS = new JSONObject();
                RECYCLE_INPUTS = new JSONObject();
                RECYCLE_POOLS = new JSONObject();
                RECYCLE_POOL_CONTENT = new JSONObject();
            }
        } catch (IOException e) {
            ArknightsApplication.LOGGER.error("[building] 读取 {} 失败: {}", path, e.toString());
            LAYOUT_SLOTS = new JSONObject();
            LAYOUT_CLEAN_COSTS = new JSONObject();
            ROOMS_TABLE = new JSONObject();
            ROOM_UNLOCK_CONDS = new JSONObject();
            MANUFACT_DATA = new JSONObject();
            TRADING_DATA = new JSONObject();
            MANUFACT_FORMULAS = new JSONObject();
            WORKSHOP_FORMULAS = new JSONObject();
            DORM_DATA = new JSONObject();
            FURNITURES_CHAR_TABLE = new JSONObject();
            FURNITURE_GROUPS = new JSONObject();
            BUILDING_CHAR_BUFFS = new JSONObject();
            BUILDING_BUFFS = new JSONObject();
            RECYCLE_DATA = new JSONObject();
            RECYCLE_CONSTS = new JSONObject();
            RECYCLE_INPUTS = new JSONObject();
            RECYCLE_POOLS = new JSONObject();
            RECYCLE_POOL_CONTENT = new JSONObject();
        }
    }

    private static double manufactBaseSpeed(int level) {
        try {
            JSONArray phases = MANUFACT_DATA.getJSONArray("phases");
            return phases.getJSONObject(Math.max(0, level - 1)).getDoubleValue("speed");
        } catch (Exception e) {
            return 1.0;
        }
    }

    private static double manufactCostPoint(String formulaId) {
        try {
            JSONObject f = MANUFACT_FORMULAS.getJSONObject(formulaId);
            double v = f == null ? 0 : f.getDoubleValue("costPoint");
            return v > 0 ? v : 2700.0;
        } catch (Exception e) {
            return 2700.0;
        }
    }

    private static double basementProduceSpeed() {
        try {
            double v = ArknightsApplication.serverConfig.getJSONObject("basement").getDoubleValue("produceSpeed");
            return v > 0 ? v : 1.0;
        } catch (Exception e) {
            return 1.0;
        }
    }

    private static void advanceManufacture(JSONObject node, int level, long now) {
        if (node == null) {
            return;
        }
        long last = node.getLongValue("lastUpdateTime");
        if (last <= 0 || last > now) {
            node.put("lastUpdateTime", now);
            node.put("processPoint", 0.0);
            return;
        }

        if (node.getIntValue("state") != 1) {
            node.put("lastUpdateTime", now);
            return;
        }

        int capacity = node.getIntValue("capacity");
        if (capacity <= 0) {
            capacity = manufactOutputCapacity(level);
        }
        int remain = node.getIntValue("remainSolutionCnt");
        int output = node.getIntValue("outputSolutionCnt");

        JSONObject buff = node.getJSONObject("buff");
        if (buff == null) {
            buff = new JSONObject(true);
            node.put("buff", buff);
        }

        double produceSpeed = basementProduceSpeed();
        // 不要无脑覆盖：buff.speed 里已经含 repairRoomData 写入的「全局倍率 + 干员加成」，
        // 覆盖成 produceSpeed-1 会让本次时间推进丢掉干员加成
        double bonus = buff.getDoubleValue("speed");
        if (bonus <= 0 && produceSpeed > 1.0) {
            bonus = produceSpeed - 1.0;
            buff.put("speed", bonus);
        }
        double speed = manufactBaseSpeed(level) * (1.0 + bonus);
        double costPoint = manufactCostPoint(node.getString("formulaId"));

        double save = node.getDoubleValue("saveTime") + (now - last) * speed;
        int canMake = Math.max(0, Math.min(remain, capacity - output));
        int produced = (int) (save / costPoint);
        if (produced > canMake) {
            produced = canMake;
            save = canMake * costPoint;
        }
        if (produced > 0) {
            save -= produced * costPoint;
        }
        if (save < 0) {
            save = 0;
        }

        int newOutput = output + produced;
        int newRemain = remain - produced;
        node.put("saveTime", (long) save);
        node.put("outputSolutionCnt", newOutput);
        node.put("remainSolutionCnt", newRemain);
        node.put("processPoint", save / costPoint);
        node.put("lastUpdateTime", now);

        if (newRemain <= 0 || newOutput >= capacity) {
            node.put("state", 0);
            node.put("saveTime", 0L);
            node.put("processPoint", 0.0);
            ArknightsApplication.LOGGER.info("[manufacture] 停产：{}（剩 {} 件，?{}/{}?",
                    newRemain <= 0 ? "配方已完成" : "仓库已满", newRemain, newOutput, capacity);
        }
    }

    private static int manufactOutputCapacity(int level) {
        try {
            JSONArray phases = MANUFACT_DATA.getJSONArray("phases");
            return phases.getJSONObject(Math.max(0, level - 1)).getIntValue("outputCapacity");
        } catch (Exception e) {
            return 24;
        }
    }

    private static int tradingOrderLimit(int level) {
        try {
            JSONArray phases = TRADING_DATA.getJSONArray("phases");
            return phases.getJSONObject(Math.max(0, level - 1)).getIntValue("orderLimit");
        } catch (Exception e) {
            return 6;
        }
    }

    // ==================== 回收站（RECYCLE） ====================

    private static JSONObject recyclePhase(int level) {
        try {
            JSONArray phases = RECYCLE_DATA.getJSONArray("phases");
            int idx = Math.min(Math.max(0, level - 1), phases.size() - 1);
            return phases.getJSONObject(idx);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 回收站容量 = {@code recycleBaseCapacity} + {@code phases[level-1].recycleCapacity}。
     *
     * <p>官服样本（官方存档样本，RECYCLE level 3）实测
     * {@code "capacity": 10}，而 {@code recycleData.phases[2].recycleCapacity = 5}、
     * {@code recycleRoomConsts.recycleBaseCapacity = 5} → 5+5=10。
     * 旧实现只取 phase 值（得到 5）会少一半容量。
     */
    private static int recycleCapacity(int level) {
        int base = 5;
        try {
            int cfgBase = RECYCLE_CONSTS.getIntValue("recycleBaseCapacity");
            if (cfgBase > 0) {
                base = cfgBase;
            }
        } catch (Exception ignored) {
        }
        JSONObject ph = recyclePhase(level);
        int phaseCap = ph == null ? 0 : ph.getIntValue("recycleCapacity");
        return base + Math.max(0, phaseCap);
    }

    private static double recycleBaseSpeed(int level) {
        JSONObject ph = recyclePhase(level);
        double s = ph == null ? 1.0 : ph.getDoubleValue("recycleSpeed");
        return s > 0 ? s : 1.0;
    }

    private static int recycleTimeRequirement() {
        try {
            int v = RECYCLE_CONSTS.getIntValue("recycleTimeRequirement");
            return v > 0 ? v : 172800;
        } catch (Exception e) {
            return 172800;
        }
    }

    private static long recycleBoostLimit() {
        try {
            long v = RECYCLE_CONSTS.getLongValue("recycleBoostLimitProtect");
            return v > 0 ? v : 691200L;
        } catch (Exception e) {
            return 691200L;
        }
    }

    private static double recycleBasicSpeedBuff() {
        try {
            double v = RECYCLE_DATA.getDoubleValue("basicSpeedBuff");
            return v > 0 ? v : 0.01;
        } catch (Exception e) {
            return 0.01;
        }
    }

    private static long recycleInputSeconds(String itemId) {
        try {
            JSONObject it = RECYCLE_INPUTS.getJSONObject(itemId);
            return it == null ? 0L : it.getLongValue("addedTime");
        } catch (Exception e) {
            return 0L;
        }
    }

    private static JSONObject recycleInputs() {
        return RECYCLE_INPUTS == null ? new JSONObject() : RECYCLE_INPUTS;
    }

    /** 补齐回收站节点字段（新建/升级/登录自愈都走这里） */
    /**
     * 回收站 {@code buff.apCost} 的**官方真实形态**（证据：官服玩家存档样本
     * {@code 官方存档样本}）：
     * <pre>"apCost": {"all": 0, "self": {}}</pre>
     * ⚠ 与 DORMITORY 不同：DORMITORY 是 {@code {all,single{target,value},self,exclude}} 四键，
     * 回收站只有**两键**（与 MANUFACTURE 同）。写成整数 0 或四键都对不上。
     */
    private static JSONObject recycleApCost() {
        JSONObject apCost = new JSONObject(true);
        apCost.put("all", 0);
        apCost.put("self", new JSONObject(true));
        return apCost;
    }

    private static void ensureRecycleNode(JSONObject node, int level) {
        if (node == null) {
            return;
        }
        if (!node.containsKey("curPoint")) {
            node.put("curPoint", 0.0);
        }
        if (!node.containsKey("totalPoint")) {
            node.put("totalPoint", recycleTimeRequirement());
        }
        if (!node.containsKey("boostRemainTime")) {
            node.put("boostRemainTime", 0L);
        }
        if (!node.containsKey("poolId")) {
            node.put("poolId", "itemPool1");
        }
        if (!node.containsKey("productList")) {
            node.put("productList", new JSONArray());
        }
        if (!node.containsKey("extraPoolValue")) {
            node.put("extraPoolValue", 0);
        }
        if (!node.containsKey("lastUpdateTime")) {
            node.put("lastUpdateTime", ArknightsApplication.getTimestamp());
        }
        if (!node.containsKey("completeWorkTime")) {
            node.put("completeWorkTime", -1L);
        }
        if (!node.containsKey("state")) {
            node.put("state", 0);
        }
        if (!node.containsKey("presetQueue")) {
            node.put("presetQueue", new JSONArray());
        }
        // 官方样本 RECYCLE 节点还带 capacity 与 display{base:-100,buff:25}
        if (!node.containsKey("capacity")) {
            node.put("capacity", recycleCapacity(level));
        }
        JSONObject disp = node.getJSONObject("display");
        if (disp == null) {
            disp = new JSONObject(true);
            node.put("display", disp);
        }
        if (!disp.containsKey("base")) {
            disp.put("base", -100);
        }
        // buff 固定 25%，旧建造路径写的是 0，这里强制归一（不能只在缺键时补）
        if (disp.getIntValue("buff") != 25) {
            disp.put("buff", 25);
        }
        JSONObject buff = node.getJSONObject("buff");
        if (buff == null) {
            buff = new JSONObject(true);
            node.put("buff", buff);
        }
        if (!buff.containsKey("speed")) {
            buff.put("speed", 0.0);
        }
        Object apCostRaw = buff.get("apCost");
        // 官方样本：回收站 apCost 只有 {all, self} 两键；旧存档可能是整数 0 或 DORMITORY 风格四键，
        // 这里统一归一成官方形态（自愈链也要产出正确形状）
        boolean apCostOk = apCostRaw instanceof JSONObject
                && ((JSONObject) apCostRaw).size() == 2
                && ((JSONObject) apCostRaw).containsKey("all")
                && ((JSONObject) apCostRaw).containsKey("self");
        if (!apCostOk) {
            buff.put("apCost", recycleApCost());
        }
        if (!buff.containsKey("boostSpeed")) {
            buff.put("boostSpeed", 0.5);
        }
        JSONObject display = node.getJSONObject("display");
        if (display == null) {
            display = new JSONObject(true);
            node.put("display", display);
        }
        if (!display.containsKey("base")) {
            display.put("base", -100);
        }
        if (!display.containsKey("buff")) {
            // 官服/B服两份样本都是 25（与干员加成无关，是固定显示值）
            display.put("buff", 25);
        }
        int cap = recycleCapacity(level);
        if (node.getIntValue("capacity") != cap) {
            node.put("capacity", cap);
        }
        double base = recycleBaseSpeed(level);
        if (node.getDoubleValue("speed") < base) {
            node.put("speed", base);
        }
    }

    /** 按池子权重抽一个产物，并维护保底值 */
    private static JSONArray rollRecycleProduct(JSONObject node) {
        JSONArray out = new JSONArray();
        String poolId = node.getString("poolId");
        if (poolId == null || poolId.isEmpty()) {
            poolId = "itemPool1";
        }
        JSONObject pool = RECYCLE_POOLS == null ? null : RECYCLE_POOLS.getJSONObject(poolId);
        int extraValue = node.getIntValue("extraPoolValue");
        boolean useExtra = false;
        int extraNeed = pool == null ? 0 : pool.getIntValue("extraPoolRequirement");
        String extraId = pool == null ? null : pool.getString("extraPoolId");
        if (extraId != null && extraNeed > 0 && extraValue >= extraNeed
                && RECYCLE_POOL_CONTENT != null && RECYCLE_POOL_CONTENT.getJSONObject(extraId) != null) {
            useExtra = true;
            poolId = extraId;
        }
        JSONObject content = RECYCLE_POOL_CONTENT == null ? null : RECYCLE_POOL_CONTENT.getJSONObject(poolId);
        JSONArray items = content == null ? null : content.getJSONArray("items");
        if (items == null || items.isEmpty()) {
            return out;
        }
        int total = 0;
        for (int i = 0; i < items.size(); i++) {
            total += Math.max(0, items.getJSONObject(i).getIntValue("weight"));
        }
        if (total <= 0) {
            total = items.size();
        }
        int r = (int) (Math.random() * total);
        JSONObject pick = items.getJSONObject(0);
        int acc = 0;
        for (int i = 0; i < items.size(); i++) {
            JSONObject it = items.getJSONObject(i);
            acc += Math.max(0, it.getIntValue("weight"));
            if (r < acc) {
                pick = it;
                break;
            }
        }
        JSONObject one = new JSONObject(true);
        one.put("itemId", pick.getString("itemId"));
        one.put("count", Math.max(1, pick.getIntValue("count")));
        one.put("ts", ArknightsApplication.getTimestamp());
        out.add(one);
        if (useExtra) {
            node.put("extraPoolValue", Math.max(0, extraValue - extraNeed));
        } else {
            int change = pick.getIntValue("extraPoolValueChange");
            if (change > 0) {
                node.put("extraPoolValue", extraValue + change);
            }
        }
        return out;
    }

    /** 回收站时间推进：两段式（燃料加速窗口 → 常规速率），满仓停产 */
    private static boolean advanceRecycle(JSONObject node, int level, long now) {
        ensureRecycleNode(node, level);
        long last = node.getLongValue("lastUpdateTime");
        if (last <= 0 || last > now) {
            node.put("lastUpdateTime", now);
            return true;
        }
        if (last == now) {
            return false;
        }
        double speed = node.getDoubleValue("speed");
        if (speed <= 0) {
            speed = recycleBaseSpeed(level);
        }
        int capacity = node.getIntValue("capacity");
        if (capacity <= 0) {
            capacity = recycleCapacity(level);
        }
        int total = Math.max(1, node.getIntValue("totalPoint"));
        double cur = node.getDoubleValue("curPoint");
        long boost = node.getLongValue("boostRemainTime");
        JSONArray products = node.getJSONArray("productList");
        if (products == null) {
            products = new JSONArray();
            node.put("productList", products);
        }
        long remain = now - last;
        boolean produced = false;
        boolean running = node.getIntValue("state") == 1;
        int guard = 0;
        while (remain > 0 && running && guard++ < 1000) {
            if (products.size() >= capacity) {
                node.put("state", 0);
                break;
            }
            double rate = boost > 0 ? speed * 1.5 : speed;
            double need = Math.max(0.0, total - cur);
            long span = (long) Math.ceil(need / Math.max(0.0001, rate));
            if (span <= remain) {
                cur += rate * span;
                remain -= span;
                if (boost > 0) {
                    boost = Math.max(0L, boost - span);
                }
            } else {
                cur += rate * remain;
                if (boost > 0) {
                    boost = Math.max(0L, boost - remain);
                }
                remain = 0;
            }
            if (cur >= total) {
                cur -= total;
                JSONArray got = rollRecycleProduct(node);
                for (int i = 0; i < got.size(); i++) {
                    products.add(got.getJSONObject(i));
                }
                produced = true;
                if (products.size() >= capacity) {
                    node.put("state", 0);
                    break;
                }
            }
        }
        node.put("curPoint", cur);
        node.put("boostRemainTime", boost);
        node.put("lastUpdateTime", now);
        return produced;
    }

    /** 回收站速率刷新（基础速率 + 在岗人数加成），并处理停产/复产 */
    private static void refreshRecycleNode(JSONObject node, JSONObject slot, int level) {
        refreshRecycleNode(node, slot, level, null, null);
    }

    /**
     * @param userData 用于取进驻干员的建筑技能加成（null 时按无加成处理）
     * @param slotId   房间槽位 id
     */
    private static void refreshRecycleNode(JSONObject node, JSONObject slot, int level,
                                           JSONObject userData, String slotId) {
        ensureRecycleNode(node, level);
        double base = recycleBaseSpeed(level);
        double speed = base;
        int onDuty = 0;
        if (slot != null) {
            JSONArray ids = slot.getJSONArray("charInstIds");
            if (ids != null) {
                for (int i = 0; i < ids.size(); i++) {
                    if (ids.getIntValue(i) > 0) {
                        onDuty++;
                    }
                }
            }
        }
        speed += onDuty * recycleBasicSpeedBuff();
        double charBonus = 0;
        if (userData != null && slotId != null) {
            charBonus = roomCharBuffSpeed(userData,
                    userData.getJSONObject("building").getJSONObject("roomSlots"), slotId, "RECYCLE");
        }
        speed += charBonus;
        node.put("speed", Math.round(speed * 1000) / 1000.0);
        JSONObject buff = node.getJSONObject("buff");
        if (buff != null) {
            // buff.speed 表示「除基础速度外的加成」，含在岗人数 buff 与干员技能
            buff.put("speed", Math.round((speed - base) * 1000) / 1000.0);
        }
        // display.buff 固定 25（官服/B服样本一致）；纠正曾被写成 0 的旧存档
        JSONObject disp = node.getJSONObject("display");
        if (disp != null && disp.getIntValue("buff") != 25) {
            disp.put("buff", 25);
        }
        int capacity = node.getIntValue("capacity");
        JSONArray products = node.getJSONArray("productList");
        int have = products == null ? 0 : products.size();
        boolean canRun = onDuty > 0 && have < capacity;
        node.put("state", canRun ? 1 : 0);
    }

    private static final java.util.Map<String, String> AUTO_ROOM = new java.util.HashMap<>();

    static {
        AUTO_ROOM.put("ELEVATOR", "ELEVATOR");
        AUTO_ROOM.put("CORRIDOR", "CORRIDOR");
        AUTO_ROOM.put("SPECIAL", "CONTROL");
        AUTO_ROOM.put("CUSTOM", "DORMITORY");
        AUTO_ROOM.put("CUSTOM_P", "PRIVATE");
    }

    public static int repairAutoRooms(JSONObject userData) {
        loadLayout();
        JSONObject building = userData.getJSONObject("building");
        if (building == null) {
            return 0;
        }
        JSONObject slots = building.getJSONObject("roomSlots");
        if (slots == null) {
            return 0;
        }
        int fixed = 0;
        for (String slotId : new ArrayList<>(slots.keySet())) {
            JSONObject node = slots.getJSONObject(slotId);
            JSONObject def = LAYOUT_SLOTS.getJSONObject(slotId);
            if (node == null || def == null) {
                continue;
            }
            if (node.getIntValue("state") != 0) {
                continue;
            }
            String autoRoom = AUTO_ROOM.get(def.getString("category"));
            if (autoRoom == null) {
                continue;
            }
            node.put("level", 1);
            node.put("state", 2);
            node.put("roomId", autoRoom);
            // 自动建成的 1 级宿舍/房间不能再写空数组 []，
            // 必须按 maxStationedNum 补成 -1 占位（否则「一键休息」算出 0 个空床位）
            if (normalizeSlotCharInstIds(node, autoRoom)) {
                fixed++;
            } else if (node.getJSONArray("charInstIds") == null) {
                node.put("charInstIds", new JSONArray());
            }
            if (!node.containsKey("completeConstructTime")) {
                node.put("completeConstructTime", -1);
            }
            fixed++;
            ArknightsApplication.LOGGER.info("[building] 自动房间 {} 建成 {} (level 1, state 2)", slotId, autoRoom);
        }

        fixed += repairRoomData(userData);
        return fixed;
    }

    public static int repairRoomData(JSONObject userData) {
        loadLayout();
        JSONObject building = userData.getJSONObject("building");
        if (building == null) {
            return 0;
        }
        JSONObject slots = building.getJSONObject("roomSlots");
        JSONObject rooms = building.getJSONObject("rooms");
        if (slots == null) {
            return 0;
        }
        if (rooms == null) {
            rooms = new JSONObject(true);
            building.put("rooms", rooms);
        }

        long now = ArknightsApplication.getTimestamp();
        int fixed = 0;

        // 基建?列表：官服是 building.assist = [id,-1,-1,-1,-1]
        JSONArray assistArr = building.getJSONArray("assist");
        if (assistArr == null || assistArr.size() < 5) {
            JSONArray fresh = new JSONArray();
            for (int i = 0; i < 5; i++) {
                fresh.add(-1);
            }
            building.put("assist", fresh);
            fixed++;
            ArknightsApplication.LOGGER.info("[building] 补建基建槽列表 assist=[-1×5]");
        }

        if (building.getJSONObject("furniture") == null) {
            building.put("furniture", new JSONObject(true));
            fixed++;
        }
        JSONObject sol = building.getJSONObject("solution");
        if (sol == null) {
            sol = new JSONObject(true);
            building.put("solution", sol);
            fixed++;
        }
        if (sol.getJSONObject("furnitureTs") == null) {
            sol.put("furnitureTs", new JSONObject(true));
            fixed++;
        }

        for (String slotId : new ArrayList<>(slots.keySet())) {
            JSONObject slot = slots.getJSONObject(slotId);
            if (slot == null || slot.getIntValue("state") != 2) {
                continue;
            }
            String roomType = slot.getString("roomId");
            if (roomType == null || "NONE".equals(roomType)) {
                continue;
            }
            // 电梯井/走廊等自动生成房间：官服 building.rooms.<type>.<slot> 是空对象 {}，也要建出来，
            // 否则客户端按 rooms.<type>.<slot> 访问会不同步/空指针
            if ("ELEVATOR".equals(roomType) || "CORRIDOR".equals(roomType)) {
                JSONObject autoBucket = rooms.getJSONObject(roomType);
                if (autoBucket == null) {
                    autoBucket = new JSONObject(true);
                    rooms.put(roomType, autoBucket);
                }
                if (!autoBucket.containsKey(slotId)) {
                    autoBucket.put(slotId, new JSONObject(true));
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 补建自动房间 {}", roomType + "/" + slotId);
                }
                continue;
            }
            int level = Math.max(1, slot.getIntValue("level"));
            // repairRoomData 是每次 sync / 时间推进都会跑的自愈入口，
            // 在这里统一把 charInstIds 按 maxStationedNum 补齐 -1 占位（老存档 [] 自动无损自愈）
            if (normalizeSlotCharInstIds(slot, roomType)) {
                fixed++;
                ArknightsApplication.LOGGER.info("[building] 槽位 {} ({}) charInstIds 补齐 {} 个占位",
                        slotId, roomType, maxStationedNumOf(roomType, level));
            }
            JSONObject bucket = rooms.getJSONObject(roomType);
            if (bucket == null) {
                bucket = new JSONObject(true);
                rooms.put(roomType, bucket);
            }
            JSONObject node = bucket.getJSONObject(slotId);

            if ("MANUFACTURE".equals(roomType)) {
                int cap = manufactOutputCapacity(level);
                if (node == null) {
                    bucket.put(slotId, defaultRoomData(roomType, level, now));
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 补建制造站数据 {} (capacity={})", slotId, cap);
                    // 补建后必须重新取回节点，否则下面的 buff/容量计算会 NPE（健壮性守卫）
                    node = bucket.getJSONObject(slotId);
                } else if (node.getIntValue("capacity") <= 0) {
                    node.put("capacity", cap);
                    if (node.getIntValue("remainSolutionCnt") <= 0) {
                        node.put("remainSolutionCnt", cap);
                    }
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 制造站 {} 仓库容量 {}", slotId, cap);
                } else if (node.getIntValue("state") == 0
                        && node.getIntValue("remainSolutionCnt") > 0
                        && node.getIntValue("outputSolutionCnt") == 0
                        && node.getLongValue("saveTime") == 0) {
                    node.put("state", 1);           // RUN
                    node.put("lastUpdateTime", now);
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 制造站 {} 状态 STOP → RUN", slotId);
                }

                JSONObject manuBuff = node.getJSONObject("buff");
                if (manuBuff == null) {
                    manuBuff = new JSONObject(true);
                    node.put("buff", manuBuff);
                }
                double ps = basementProduceSpeed();
                // 全局生产倍率 + 进驻干员建筑技能（心情归零不计；按配方产品类型精确匹配 targets）
                String formulaType = manufactFormulaType(node.getString("formulaId"));
                double charSpeed = roomCharBuffSpeed(userData, slots, slotId, "MANUFACTURE", formulaType)
                        + controlGlobalBonus(userData, "所有制造站")
                        + controlGlobalBonus(userData, "所有生产");
                // 仓库容量上限 = 基础容量 + 干员容量技能（心情归零不计）
                int capacityBonus = roomCharCapacityBonus(userData, slots, slotId, "MANUFACTURE");
                int targetCapacity = manufactureCapacity(userData, slotId, level);
                if (node.getIntValue("capacity") != targetCapacity) {
                    int oldCap = node.getIntValue("capacity");
                    node.put("capacity", targetCapacity);
                    if (node.getIntValue("outputSolutionCnt") > targetCapacity) {
                        node.put("outputSolutionCnt", targetCapacity);
                    }
                    if (oldCap != targetCapacity) {
                        fixed++;
                    }
                    ArknightsApplication.LOGGER.info("[building] 制造站 {} 容量 {} → {}（干员加成 {}）",
                            slotId, oldCap, targetCapacity, capacityBonus);
                }
                if (manuBuff != null && manuBuff.getIntValue("capacity") != capacityBonus) {
                    manuBuff.put("capacity", capacityBonus);
                }
                double targetSpeed = ps - 1.0 + charSpeed;
                if (Math.abs(manuBuff.getDoubleValue("speed") - targetSpeed) > 1e-9) {
                    manuBuff.put("speed", targetSpeed);
                    fixed++;
                    ArknightsApplication.LOGGER.info(
                            "[building] 制造站 {} 配方 {} 生产倍率 {}×(buff.speed={}, 干员加成={})",
                            slotId, formulaType, ps + charSpeed, targetSpeed, charSpeed);
                }
            } else if ("RECYCLE".equals(roomType)) {
                int cap = recycleCapacity(level);
                if (node == null) {
                    bucket.put(slotId, defaultRoomData(roomType, level, now));
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 补建回收站 {} (capacity={})", slotId, cap);
                } else {
                    int before = node.size();
                    ensureRecycleNode(node, level);
                    if (node.size() != before) {
                        fixed++;
                        ArknightsApplication.LOGGER.info("[building] 回收站 {} 补齐缺失字段", slotId);
                    }
                }
            } else if ("TRADING".equals(roomType)) {
                // 订单上限 = 等级基础 + 干员技能（心情归零不计）
                int orderBonus = roomCharOrderLimitBonus(userData, slots, slotId, "TRADING", level);
                int limit = tradingOrderLimit(level) + orderBonus;
                if (node == null) {
                    bucket.put(slotId, defaultRoomData(roomType, level, now));
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 补建贸易站数据 {} ({})", slotId, limit);
                } else {
                    if (node.getIntValue("stockLimit") != limit) {
                        int oldLimit = node.getIntValue("stockLimit");
                        node.put("stockLimit", limit);
                        fixed++;
                        if (oldLimit != limit) {
                            ArknightsApplication.LOGGER.info("[building] 贸易站 {} 订单上限 {} → {}（干员加成 {}）",
                                    slotId, oldLimit, limit, orderBonus);
                        }
                    }
                    JSONArray stock = node.getJSONArray("stock");
                    if (stock == null) {
                        node.put("stock", new JSONArray());
                        fixed++;
                        ArknightsApplication.LOGGER.info("[building] 贸易站 {} 补建 stock 数组（等按时间出单）", slotId);
                    }
                }
            } else if ("DORMITORY".equals(roomType)) {
                if (node == null) {
                    bucket.put(slotId, defaultRoomData(roomType, level, now));
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 补建宿舍数据 {}", slotId);
                } else {
                    int comfort = dormComfort(node);
                    if (node.getIntValue("comfort") != comfort) {
                        node.put("comfort", comfort);
                        fixed++;
                        ArknightsApplication.LOGGER.info("[building] 宿舍 {} 舒适度 {}（心情 +{}/s）",
                                slotId, comfort, dormRecoverPerSecond(comfort, level));
                    }
                }
            } else if ("MEETING".equals(roomType)) {
                if (node == null) {
                    bucket.put(slotId, defaultRoomData(roomType, level, now));
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 补建会客室数据 {}", slotId);
                } else if (repairMeetingNode(node, now)) {
                    fixed++;
                    ArknightsApplication.LOGGER.info("[building] 会客室 {} 补全字段", slotId);
                }
            } else if (node == null) {
                bucket.put(slotId, defaultRoomData(roomType, level, now));
                fixed++;
            } else if ("POWER".equals(roomType)
                    && (node.getJSONObject("buff") == null || !node.getJSONObject("buff").containsKey("global"))) {
                JSONObject fresh = defaultRoomData(roomType, level, now);
                node.put("buff", fresh.getJSONObject("buff"));
                fixed++;
                ArknightsApplication.LOGGER.info("[building] 发电站 {} 补建 buff（laborSpeed）", slotId);
            }
            // 其余房间按进驻干员技能刷 buff.speed（制造站已按配方 targets 单独处理）
            JSONObject builtNode = bucket.getJSONObject(slotId);
            if (builtNode != null && ("TRAINING".equals(roomType) || "WORKSHOP".equals(roomType)
                    || "HIRE".equals(roomType) || "MEETING".equals(roomType)
                    || "RECYCLE".equals(roomType))) {
                applyRoomBuff(builtNode, userData, slots, slotId, roomType);
            }
            // 控制中枢：把全局加成写进 buff.manufacture / buff.trading，客户端界面才显示得出
            if (builtNode != null && "CONTROL".equals(roomType)) {
                JSONObject cb = builtNode.getJSONObject("buff");
                if (cb == null) {
                    cb = new JSONObject(true);
                    builtNode.put("buff", cb);
                }
                double manuGlobal = controlGlobalBonus(userData, "所有制造站")
                        + controlGlobalBonus(userData, "所有生产");
                double tradeGlobal2 = controlGlobalBonus(userData, "所有贸易站")
                        + controlGlobalBonus(userData, "所有生产");
                JSONObject manuB = cb.getJSONObject("manufacture");
                if (manuB == null) {
                    manuB = new JSONObject(true);
                    cb.put("manufacture", manuB);
                }
                manuB.put("speed", Math.round(manuGlobal * 1000) / 1000.0);
                JSONObject tradeB = cb.getJSONObject("trading");
                if (tradeB == null) {
                    tradeB = new JSONObject(true);
                    cb.put("trading", tradeB);
                }
                tradeB.put("speed", Math.round(tradeGlobal2 * 1000) / 1000.0);
            }
        }

        JSONObject status = building.getJSONObject("status");
        JSONObject labor = status == null ? null : status.getJSONObject("labor");
        if (labor != null) {
            int sum = 0;
            for (String slotId : slots.keySet()) {
                JSONObject def = LAYOUT_SLOTS.getJSONObject(slotId);
                if (def != null) {
                    sum += def.getIntValue("provideLabor");
                }
            }
            if (sum != labor.getIntValue("maxValue")) {
                int oldMax = labor.getIntValue("maxValue");
                labor.put("maxValue", sum);
                if (labor.getIntValue("value") > sum) {
                    labor.put("value", sum);
                }
                fixed++;
                ArknightsApplication.LOGGER.info("[building] 无人机上限 {} 建成（已清理 {} 条，当前 {}）",
                        oldMax, sum, slots.size(), labor.getIntValue("value"));
            }
            double laborSpeed = applyPowerLaborSpeed(building, userData, slots);
            if (Math.abs(laborSpeed - labor.getDoubleValue("buffSpeed")) > 0.0001) {
                labor.put("buffSpeed", Math.round(laborSpeed * 100) / 100.0);
                fixed++;
                ArknightsApplication.LOGGER.info("[building] 无人机恢复加成 buffSpeed = {}", labor.getDoubleValue("buffSpeed"));
            }
        }
        // 2026-12-20 真机（HR 人才办公室 Lv2 升完公招第三位没开）：每次 sync/时间推进都按 HIRE 等级自愈公招位，
        // slot0/1=通关0-2；slot2=HIRE Lv2；slot3=HIRE Lv3（顺序解锁，LOCK→IDLE，保留原 tags）。
        try {
            if (gacha.autoUnlockRecruitSlots(userData)) {
                fixed++;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] 同步公招位解锁失败: " + e);
        }
        // 干员重?占位（?户?会崩）自?
        fixed += dedupeAssignedChars(building);
        return fixed;
    }

    /** 把一?员从?室节点（trainee/trainer）里摘掉 */
    private static void clearTrainingChar(JSONObject building, String slotId, List<Integer> wanted) {
        JSONObject rooms = building.getJSONObject("rooms");
        JSONObject bucket = rooms == null ? null : rooms.getJSONObject("TRAINING");
        JSONObject node = bucket == null ? null : bucket.getJSONObject(slotId);
        if (node == null) {
            return;
        }
        JSONObject trainee = node.getJSONObject("trainee");
        if (trainee != null && wanted.contains(trainee.getIntValue("charInstId"))) {
            trainee.put("charInstId", -1);
            trainee.put("state", 0);
            trainee.put("targetSkill", -1);
            trainee.put("processPoint", 0);
            node.put("state", 0);
        }
        JSONObject trainer = node.getJSONObject("trainer");
        if (trainer != null && wanted.contains(trainer.getIntValue("charInstId"))) {
            trainer.put("charInstId", -1);
            trainer.put("state", 0);
        }
    }

    private static int dedupeAssignedChars(JSONObject building) {
        JSONObject slots = building.getJSONObject("roomSlots");
        if (slots == null) {
            return 0;
        }
        java.util.LinkedHashMap<Integer, String> owner = new java.util.LinkedHashMap<>();
        int fixed = 0;
        for (String slotId : new ArrayList<>(slots.keySet())) {
            JSONObject slot = slots.getJSONObject(slotId);
            JSONArray ids = slot == null ? null : slot.getJSONArray("charInstIds");
            if (ids == null) {
                continue;
            }
            for (int i = 0; i < ids.size(); i++) {
                Integer v = ids.getInteger(i);
                if (v == null || v <= 0) {
                    continue;
                }
                if (!owner.containsKey(v)) {
                    owner.put(v, slotId);
                    continue;
                }
                // 重?：保留先出现的槽位，清掉这里
                ids.set(i, -1);
                fixed++;
                if ("TRAINING".equals(slot.getString("roomId"))) {
                    List<Integer> one = new ArrayList<>();
                    one.add(v);
                    clearTrainingChar(building, slotId, one);
                }
                ArknightsApplication.LOGGER.warn("[building] 干员 {} 同时出现在 {} 与 {}，已从 {} 撤下",
                        v, owner.get(v), slotId, slotId);
            }
        }
        // 顺带?building.chars ?roomSlotId 同?成真实槽?
        JSONObject bchars = building.getJSONObject("chars");
        if (bchars != null) {
            for (String key : new ArrayList<>(bchars.keySet())) {
                JSONObject c = bchars.getJSONObject(key);
                if (c == null) {
                    continue;
                }
                String real = owner.get(Integer.valueOf(key));
                if (real == null) {
                    if (!"".equals(c.getString("roomSlotId"))) {
                        c.put("roomSlotId", "");
                        c.put("index", -1);
                        c.put("changeScale", 0);
                        fixed++;
                    }
                } else if (!real.equals(c.getString("roomSlotId"))) {
                    c.put("roomSlotId", real);
                    fixed++;
                }
            }
        }
        return fixed;
    }

    private static double applyPowerLaborSpeed(JSONObject building, JSONObject userData, JSONObject slots) {
        JSONObject rooms = building == null ? null : building.getJSONObject("rooms");
        JSONObject bucket = rooms == null ? null : rooms.getJSONObject("POWER");
        if (bucket == null) {
            return 0;
        }
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        double total = 0;
        for (String pid : new ArrayList<>(bucket.keySet())) {
            JSONObject node = bucket.getJSONObject(pid);
            if (node == null) {
                continue;
            }
            JSONObject buff = node.getJSONObject("buff");
            if (buff == null) {
                buff = new JSONObject(true);
                node.put("buff", buff);
            }
            JSONObject buildingCharsForPower = building.getJSONObject("chars");
            double slotSpeed = powerLaborSpeed(slots == null ? null : slots.getJSONObject(pid),
                    troopChars, buildingCharsForPower);
            buff.put("laborSpeed", Math.round(slotSpeed * 100) / 100.0);
            total += slotSpeed;
        }
        return total;
    }

    private static void refreshLaborBuffSpeed(JSONObject building, JSONObject userData) {
        JSONObject slots = building == null ? null : building.getJSONObject("roomSlots");
        double total = applyPowerLaborSpeed(building, userData, slots);
        JSONObject status = building == null ? null : building.getJSONObject("status");
        JSONObject labor = status == null ? null : status.getJSONObject("labor");
        if (labor != null && Math.abs(total - labor.getDoubleValue("buffSpeed")) > 0.0001) {
            labor.put("buffSpeed", Math.round(total * 100) / 100.0);
        }
    }

    private static double powerLaborSpeed(JSONObject slot, JSONObject troopChars) {
        return powerLaborSpeed(slot, troopChars, null);
    }

    /**
     * @param buildingChars building.chars（用于判断心情，ap &lt;= 0 的干员不生效）
     */
    private static double powerLaborSpeed(JSONObject slot, JSONObject troopChars,
                                          JSONObject buildingChars) {
        if (slot == null || troopChars == null) {
            return 0;
        }
        JSONArray ids = slot.getJSONArray("charInstIds");
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        double sum = 0;
        int stationed = 0;
        for (int i = 0; i < ids.size(); i++) {
            int instId = ids.getIntValue(i);
            if (instId <= 0) {
                continue;
            }
            stationed++;
            JSONObject c = troopChars.getJSONObject(String.valueOf(instId));
            if (c == null) {
                continue;
            }
            // 心情归零 → 建筑技能不生效（与其它房间保持一致）
            JSONObject bc = buildingChars == null ? null
                    : buildingChars.getJSONObject(String.valueOf(instId));
            if (bc != null && bc.getIntValue("ap") <= 0) {
                continue;
            }
            int phase = c.getIntValue("evolvePhase");
            int level = c.getIntValue("level");
            String charId = c.getString("charId");
            JSONObject def = BUILDING_CHAR_BUFFS == null ? null : BUILDING_CHAR_BUFFS.getJSONObject(charId);
            JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
            if (groups == null) {
                continue;
            }
            for (int g = 0; g < groups.size(); g++) {
                JSONObject grp = groups.getJSONObject(g);
                JSONArray buffData = grp == null ? null : grp.getJSONArray("buffData");
                if (buffData == null) {
                    continue;
                }
                for (int k = 0; k < buffData.size(); k++) {
                    JSONObject bd = buffData.getJSONObject(k);
                    String buffId = bd.getString("buffId");
                    JSONObject cond = bd.getJSONObject("cond");
                    if (cond != null) {
                        int needPhase = phaseOf(cond.getString("phase"));
                        if (phase < needPhase || level < cond.getIntValue("level")) {
                            continue;                       // ?能未解锁
                        }
                    }
                    JSONObject buff = BUILDING_BUFFS == null ? null : BUILDING_BUFFS.getJSONObject(buffId);
                    if (buff == null || !"POWER".equals(buff.getString("roomType"))) {
                        continue;
                    }
                    String desc = buff.getString("description");
                    // 注意：这里原来写的是「无人」+半角问号，永远匹配不到「无人机」，
                    // 导致发电站无人机恢复技能从未生效；用「无人」做前缀匹配
                    if (desc == null || !desc.contains("无人")) {
                        continue;
                    }
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\+(\\d+(?:\\.\\d+)?)%")
                            .matcher(desc.replaceAll("<[^>]+>", ""));
                    if (m.find()) {
                        sum += Double.parseDouble(m.group(1)) / 100.0;
                    }
                }
            }
        }
        return stationed > 0 ? 0.05 + sum : 0;
    }

    private static int phaseOf(String phase) {
        if (phase == null) {
            return 0;
        }
        try {
            return Integer.parseInt(phase.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static String grantTutorialKit(JSONObject userData) {
        JSONObject st = userData.getJSONObject("status");
        if (st == null) {
            return null;
        }
        int progress = st.getIntValue("progress");
        if (progress < 1100 || progress >= 10100) {
            return null;
        }
        JSONObject flags = st.getJSONObject("flags");
        if (flags == null) {
            flags = new JSONObject(true);
            st.put("flags", flags);
        }
        final String kitFlag = "obt/tutorial/building_kit";
        if (flags.containsKey(kitFlag)) {
            return null;
        }

        JSONObject inv = userData.getJSONObject("inventory");
        if (inv == null) {
            inv = new JSONObject(true);
            userData.put("inventory", inv);
        }
        String[] kitIds = {"3131", "3132", "3133", "3003"};
        int[] kitCounts = {10, 10, 5, 20};

        boolean enough = true;
        for (int i = 0; i < kitIds.length; i++) {
            if (inv.getIntValue(kitIds[i]) < kitCounts[i]) {
                enough = false;
                break;
            }
        }

        flags.put(kitFlag, 1);
        if (enough) {
            ArknightsApplication.LOGGER.info("[tutorial] 基建教程材料已充足，跳过发放（progress={}?", progress);
            return "skip";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kitIds.length; i++) {
            if (inv.getIntValue(kitIds[i]) < kitCounts[i]) {
                inv.put(kitIds[i], kitCounts[i]);
                sb.append(kitIds[i]).append("×").append(kitCounts[i]).append(' ');
            }
        }
        ArknightsApplication.LOGGER.info("[tutorial] 基建教程材料已发放: {}（progress={}?", sb.toString().trim(), progress);
        return sb.toString().trim();
    }

    private static int slotNum(String slotId) {        int us = slotId.lastIndexOf('_');
        if (us < 0) {
            return Integer.MAX_VALUE;
        }
        try {
            return Integer.parseInt(slotId.substring(us + 1));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * 清理材料阶梯下标：官方 {@code cleanCosts.<id>.number} 按「玩家已清理同类型槽位数」递增（0 起始）。
     * 所以统计玩家 {@code building.roomSlots} 里已存在、且同属该 cleanCostId 的槽位数量即可；
     * 不能用全布局静态排序——跳序清理会取到更靠后的阶梯，材料对不上就报「神经同步异常」。
     */
    private static int cleanCostIndex(String roomSlotId, String cleanCostId, JSONObject roomSlots) {
        if (cleanCostId == null || LAYOUT_CLEAN_COSTS == null
                || !LAYOUT_CLEAN_COSTS.containsKey(cleanCostId)) {
            return -1;
        }
        if (roomSlots == null) {
            return 0;
        }
        int count = 0;
        for (String id : roomSlots.keySet()) {
            if (id.equals(roomSlotId)) {
                continue;      // 正在清理的这个槽位还没建成，不计入
            }
            JSONObject cfg = LAYOUT_SLOTS.getJSONObject(id);
            if (cfg != null && cleanCostId.equals(cfg.getString("cleanCostId"))) {
                count++;
            }
        }
        return Math.max(0, count);
    }

    @PostMapping(
            value = {"/cleanRoomSlot"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject cleanRoomSlot(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String roomSlotId = jsonBody.getString("roomSlotId");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/cleanRoomSlot roomSlotId=" + roomSlotId);

        JSONObject result = new JSONObject(true);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            result.put("result", 400);
            result.put("message", "server is close");
            return result;
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            result.put("result", 2);
            result.put("error", "account check failed");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            result.put("result", 403);
            result.put("error", "banned");
            return result;
        }

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject roomSlots = building.getJSONObject("roomSlots");

            // 先按当前时间结算自然恢复的无人机，再校验材料（否则可能拿旧值判断不足）
            try {
                advanceBuildingTime(userData, ArknightsApplication.getTimestamp());
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[building] cleanRoomSlot 时间推进失败: {}", e.toString());
            }
            loadLayout();

            JSONObject slotDef = LAYOUT_SLOTS.getJSONObject(roomSlotId);
            if (slotDef == null) {
                result.put("result", 1);
                result.put("error", "unknown roomSlotId: " + roomSlotId);
                return result;
            }

            if (roomSlots.containsKey(roomSlotId)) {
                result.put("result", 1);
                result.put("error", "roomSlot already cleaned: " + roomSlotId);
                return result;
            }

            String cleanCostId = slotDef.getString("cleanCostId");
            int index = cleanCostIndex(roomSlotId, cleanCostId, roomSlots);
            List<JSONObject> costItems = new ArrayList<>();
            if (index >= 0) {
                JSONObject costDef = LAYOUT_CLEAN_COSTS.getJSONObject(cleanCostId);
                JSONObject byNum = costDef == null ? null : costDef.getJSONObject("number");
                JSONObject one = byNum == null ? null : byNum.getJSONObject(String.valueOf(index));
                JSONArray items = one == null ? null : one.getJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.size(); i++) {
                        costItems.add(items.getJSONObject(i));
                    }
                }
            }

            JSONObject inventory = userData.getJSONObject("inventory");
            if (inventory == null) {
                inventory = new JSONObject(true);
                userData.put("inventory", inventory);
            }

            boolean lenient = true;
            try {
                lenient = ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug");
            } catch (Exception ignored) {
            }

            for (JSONObject it : costItems) {
                String id = it.getString("id");
                int need = it.getIntValue("count");
                if (inventory.getIntValue(id) < need) {
                    if (!lenient) {
                        result.put("result", 1);
                        result.put("error", "not enough material: " + id);
                        return result;
                    }
                    ArknightsApplication.LOGGER.warn("[cleanRoomSlot] 材料不足debug 模式: {} need={} have={}",
                            id, need, inventory.getIntValue(id));
                }
            }

            int costLabor = slotDef.getIntValue("costLabor");
            int provideLabor = slotDef.getIntValue("provideLabor");
            JSONObject laborDelta = null;
            JSONObject labor = building.getJSONObject("status").getJSONObject("labor");
            if (labor != null && (costLabor > 0 || provideLabor > 0)) {
                int have = labor.getIntValue("value");
                int maxV = labor.getIntValue("maxValue");
                if (have < costLabor) {
                    if (!lenient) {
                        result.put("result", 1);
                        result.put("error", "not enough drone");
                        return result;
                    }
                    ArknightsApplication.LOGGER.warn("[cleanRoomSlot] 无人机不足但 debug 放行: need={} have={}", costLabor, have);
                }
                maxV = maxV + provideLabor;
                int val = Math.min(have - costLabor + provideLabor, maxV);
                if (val < 0) {
                    val = 0;
                }
                labor.put("maxValue", maxV);
                labor.put("value", val);
                laborDelta = new JSONObject(true);
                laborDelta.put("value", val);
                laborDelta.put("maxValue", maxV);
            }

            JSONObject inventoryDelta = new JSONObject(true);
            for (JSONObject it : costItems) {
                String id = it.getString("id");
                int left = Math.max(0, inventory.getIntValue(id) - it.getIntValue("count"));
                inventory.put(id, left);
                inventoryDelta.put(id, left);
            }

            String slotCategory = slotDef.getString("category");
            String autoRoom = AUTO_ROOM.get(slotCategory);
            JSONObject newSlot = new JSONObject(true);
            if (autoRoom != null) {
                newSlot.put("level", 1);
                newSlot.put("state", 2);
                newSlot.put("roomId", autoRoom);
            } else {
                newSlot.put("level", 0);
                newSlot.put("state", 0);
                newSlot.put("roomId", "NONE");
            }
            newSlot.put("charInstIds", new JSONArray());
            newSlot.put("completeConstructTime", -1);
            // 新清理出来的槽位（尤其自动建成的 1 级宿舍）必须按 maxStationedNum
            // 立即补成 -1 占位数组，否则客户端显示空床位为空、batchRestChar 算出 0 个空床位
            normalizeSlotCharInstIds(newSlot, newSlot.getString("roomId"));
            roomSlots.put(roomSlotId, newSlot);

            // 清理出的自动房间（ELEVATOR/CORRIDOR/SPECIAL/CUSTOM/CUSTOM_P …）
            // 必须在本响应与本轮落库里就补进 building.rooms。advanceBuildingTime 内部的
            // repairRoomData 是在新槽位写入 roomSlots 之前跑的，赶不上，所以这里写完新槽再补一次，
            // 并把 rooms 增量一并下发（形状照 buildRoom：rooms.<roomType>.<slotId> = 节点）
            JSONObject roomsDelta = new JSONObject(true);
            try {
                repairRoomData(userData);
                JSONObject roomsAfter = building.getJSONObject("rooms");
                String newNodeType = newSlot.getString("roomId");
                if (roomsAfter != null && newNodeType != null && !"NONE".equals(newNodeType)) {
                    JSONObject typeBucketAfter = roomsAfter.getJSONObject(newNodeType);
                    JSONObject nodeAfter = typeBucketAfter == null ? null
                            : typeBucketAfter.getJSONObject(roomSlotId);
                    if (nodeAfter != null) {
                        JSONObject typeDelta = new JSONObject(true);
                        typeDelta.put(roomSlotId, nodeAfter);
                        roomsDelta.put(newNodeType, typeDelta);
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[cleanRoomSlot] 维护 building.rooms 失败: {}", e.toString());
            }

            userDao.setUserData(account.getUid(), userData);

            JSONObject slotsDelta = new JSONObject(true);
            slotsDelta.put(roomSlotId, newSlot);

            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("roomSlots", slotsDelta);
            if (!roomsDelta.isEmpty()) {
                buildingDelta.put("rooms", roomsDelta);
            }
            if (laborDelta != null) {
                JSONObject statusDelta = new JSONObject(true);
                statusDelta.put("labor", laborDelta);
                buildingDelta.put("status", statusDelta);
            }

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            if (!inventoryDelta.isEmpty()) {
                modified.put("inventory", inventoryDelta);
            }

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("result", 0);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[cleanRoomSlot] {} 清理完成（{} 消{}，labor {}?",
                    roomSlotId, cleanCostId, costItems, costLabor);
            return result;
        }
    }

    private static int roomCountOfType(JSONObject rooms, String roomId) {
        JSONObject bucket = rooms.getJSONObject(roomId);
        return bucket == null ? 0 : bucket.size();
    }

    private static int countRoomAtLeastLevel(JSONObject roomSlots, JSONObject rooms, String roomType, int level) {
        JSONObject bucket = rooms.getJSONObject(roomType);
        if (bucket == null) {
            return 0;
        }
        int n = 0;
        for (String slotId : bucket.keySet()) {
            JSONObject slot = roomSlots.getJSONObject(slotId);
            if (slot != null && slot.getIntValue("level") >= level) {
                n++;
            }
        }
        return n;
    }

    private static JSONArray makeTradingOrders(int count, String strategy) {
        JSONArray stock = new JSONArray();
        for (int i = 1; i <= count; i++) {
            stock.add(makeOneTradingOrder(i, strategy));
        }
        return stock;
    }

    /** 读 config.json 里 building.tradingOrders.<strategy>.<key>，缺省用 def */
    private static int tradingOrderCfg(String strategy, String key, int def) {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig.getJSONObject("building");
            if (cfg != null) {
                JSONObject orders = cfg.getJSONObject("tradingOrders");
                if (orders != null) {
                    JSONObject one = orders.getJSONObject(strategy);
                    if (one != null && one.containsKey(key)) {
                        return one.getIntValue(key);
                    }
                }
            }
        } catch (Exception ignored) {
            // 配置缺失用默认值
        }
        return def;
    }

    /**
     * 生成一条贸易站订单。订单类型跟随房间策略：
     * <ul>
     *   <li>{@code O_GOLD} 龙门商法：交付赤金 3003×2 → 龙门币 4001×1000</li>
     *   <li>{@code O_DIAMOND} 开采协力：交付赤金 3003×2 → 合成玉 4002×500</li>
     * </ul>
     * 注意：{@code building_data.json} 里 {@code tradingOrderDesDict} 只给了两个订单的名字，
     * <b>没有给开采协力的交付/产出数值</b>；开采协力的默认值是占位，
     * 可用 config.json 覆盖：
     * <pre>
     * "building": { "tradingOrders": { "O_DIAMOND": {
     *     "deliveryId": 3003, "deliveryCount": 2, "gainId": 4002, "gainCount": 500 } } }
     * </pre>
     */
    private static JSONObject makeOneTradingOrder(int instId, String strategy) {
        boolean diamond = "O_DIAMOND".equals(strategy);
        String tag = diamond ? "O_DIAMOND" : "O_GOLD";
        int deliveryId = tradingOrderCfg(tag, "deliveryId", 3003);
        int deliveryCount = tradingOrderCfg(tag, "deliveryCount", 2);
        int gainId = tradingOrderCfg(tag, "gainId", diamond ? 4002 : 4001);
        int gainCount = tradingOrderCfg(tag, "gainCount", diamond ? 500 : 1000);

        JSONObject order = new JSONObject(true);
        order.put("instId", instId);
        JSONArray delivery = new JSONArray();
        JSONObject d = new JSONObject(true);
        d.put("id", String.valueOf(deliveryId));
        d.put("type", "MATERIAL");
        d.put("count", deliveryCount);
        delivery.add(d);
        order.put("delivery", delivery);
        order.put("type", tag);
        JSONObject gain = new JSONObject(true);
        gain.put("id", String.valueOf(gainId));
        gain.put("type", diamond ? "DIAMOND_SHD" : "GOLD");
        gain.put("count", gainCount);
        order.put("gain", gain);
        order.put("buff", new JSONArray());
        return order;
    }

    private static double tradingOrderBaseSeconds() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig.getJSONObject("building");
            if (cfg != null) {
                double v = cfg.getDoubleValue("tradingOrderBaseSeconds");
                if (v > 0) {
                    return v;
                }
            }
        } catch (Exception ignored) {
            // 配置缺失用默?
        }
        return 3600.0;
    }

    private static boolean setTradingState(JSONObject node, int want) {
        if (node.getIntValue("state") == want) {
            return false;
        }
        node.put("state", want);
        return true;
    }

    private static boolean advanceTrading(JSONObject node, int level, long now, JSONArray charInstIds) {
        JSONObject buff = node.getJSONObject("buff");
        double charSpeed = buff == null ? 0.0 : buff.getDoubleValue("speed");
        double orderSpeed = 1.0;
        try {
            orderSpeed = TRADING_DATA.getJSONArray("phases")
                    .getJSONObject(Math.max(0, level - 1)).getDoubleValue("orderSpeed");
        } catch (Exception ignored) {
        }
        if (orderSpeed <= 0) {
            orderSpeed = 1.0;
        }

        int limit = node.getIntValue("stockLimit") > 0 ? node.getIntValue("stockLimit") : tradingOrderLimit(level);
        JSONArray stock = node.getJSONArray("stock");
        boolean changed = false;
        if (stock == null) {
            stock = new JSONArray();
            node.put("stock", stock);
            changed = true;
        }

        long last = node.getLongValue("lastUpdateTime");
        boolean dirty = changed;

        if (stock.size() >= limit) {
            dirty |= setTradingState(node, 0);
            for (String k : new String[]{"next", "display"}) {
                if (node.containsKey(k)) {
                    node.remove(k);
                    dirty = true;
                }
            }
            if (node.getLongValue("completeWorkTime") != 0) {
                node.put("completeWorkTime", 0);
                dirty = true;
            }
            if (last != now) {
                node.put("lastUpdateTime", now);
                dirty = true;
            }
            return dirty;
        }
        dirty |= setTradingState(node, 1);

        double secondsPerOrder = tradingOrderBaseSeconds() / (orderSpeed * (1.0 + charSpeed));
        if (secondsPerOrder <= 0) {
            secondsPerOrder = 3600.0;
        }
        long need = Math.max(1L, (long) Math.ceil(secondsPerOrder));

        long complete = node.getLongValue("completeWorkTime");
        if (complete <= 0 || complete > now + need * 2) {
            complete = now + need;
        }

        int maxInst = 0;
        for (int i = 0; i < stock.size(); i++) {
            JSONObject o = stock.getJSONObject(i);
            if (o != null) {
                maxInst = Math.max(maxInst, o.getIntValue("instId"));
            }
        }

        int produced = 0;
        while (complete <= now && stock.size() < limit) {
            stock.add(makeOneTradingOrder(++maxInst, node.getString("strategy")));
            complete += need;
            produced++;
            dirty = true;
        }

        if (stock.size() >= limit) {
            setTradingState(node, 0);
            node.remove("next");
            node.remove("display");
            node.put("completeWorkTime", 0);
            node.put("lastUpdateTime", now);
            ArknightsApplication.LOGGER.info("[building] 贸易站出单 +{}，已满仓 {}/{}（停产）",
                    produced, stock.size(), limit);
            return true;
        }

        node.put("completeWorkTime", complete);
        node.put("lastUpdateTime", now);

        double speed = orderSpeed * (1.0 + charSpeed);
        double maxPoint = Math.max(1.0, need * speed);
        double remaining = Math.max(0.0, complete - now);
        double processPoint = Math.min(maxPoint, remaining * speed);

        JSONObject next = new JSONObject(true);
        next.put("order", maxInst + 1);
        next.put("speed", speed);
        next.put("processPoint", (long) Math.round(processPoint));
        next.put("maxPoint", Math.round(maxPoint));
        node.put("next", next);

        JSONObject display = new JSONObject(true);
        display.put("base", -100);
        display.put("buff", 0);
        node.put("display", display);

        if (buff != null) {
            JSONObject apCost = buff.getJSONObject("apCost");
            if (apCost == null) {
                apCost = new JSONObject(true);
                buff.put("apCost", apCost);
            }
            JSONObject self = apCost.getJSONObject("self");
            if (self == null) {
                self = new JSONObject(true);
                apCost.put("self", self);
            }
            if (charInstIds != null) {
                for (int i = 0; i < charInstIds.size(); i++) {
                    String id = String.valueOf(charInstIds.get(i));
                    if (!self.containsKey(id)) {
                        self.put(id, 25);
                    }
                }
            }
        }

        if (produced > 0) {
            ArknightsApplication.LOGGER.info("[building] 贸易站出单 +{}（每 {}s，现有 {}/{}，加成 {}）",
                    produced, need, stock.size(), limit, charSpeed);
        }
        return true;
    }

    /**
     * 按进驻干员的建筑技能重算制造站生产力（buff.speed）。
     * 只统计 roomType == MANUFACTURE 的技能，心情（ap）归零的干员不生效。
     */
    private static void applyManufactureBuff(JSONObject node, JSONObject userData,
                                             JSONObject slots, String slotId) {
        applyRoomBuff(node, userData, slots, slotId, "MANUFACTURE");
    }


    /** 条件词：出现任意一个就说明该技能有前置条件，不参与「无条件全局加成」 */
    private static final String[] GLOBAL_BONUS_CONDITIONS = {
            "每有", "每个", "每存在", "每名", "如果", "当与", "则", "心情", "热情", "数量"
    };

    /**
     * 从技能描述里解析「无条件全局加成百分比」。
     *
     * @param description 描述文本（含 &lt;@cc.vup&gt; 之类的标签，会先剥掉）
     * @param keyword     "所有制造站" / "所有贸易站" / "所有生产"
     * @return 百分比数值（2.0 表示 +2%）；不匹配无条件全局加成时返回 0
     */
    static double parseUnconditionalGlobalBonus(String description, String keyword) {
        if (description == null || keyword == null) {
            return 0;
        }
        String text = description.replaceAll("<[^>]*>", "");
        if (!text.contains("进驻控制中枢时") || !text.contains(keyword)) {
            return 0;
        }
        for (String cond : GLOBAL_BONUS_CONDITIONS) {
            if (text.contains(cond)) {
                return 0;
            }
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([+\\-]?\\d+(?:\\.\\d+)?)%").matcher(text);
        if (!m.find()) {
            return 0;
        }
        try {
            return Double.parseDouble(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 控制中枢进驻干员提供的全局加成（同种效果取最高后求和）。
     *
     * @param keyword "所有制造站" / "所有贸易站" / "所有生产"
     */
    static double controlGlobalBonus(JSONObject userData, String keyword) {
        if (userData == null || BUILDING_CHAR_BUFFS == null || BUILDING_BUFFS == null) {
            return 0;
        }
        JSONObject building = userData.getJSONObject("building");
        JSONObject slots = building == null ? null : building.getJSONObject("roomSlots");
        if (slots == null) {
            return 0;
        }
        JSONObject troop = userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject buildingChars = building.getJSONObject("chars");
        java.util.Map<String, Double> best = new java.util.HashMap<>();
        for (String slotId : slots.keySet()) {
            JSONObject slot = slots.getJSONObject(slotId);
            if (slot == null || !"CONTROL".equals(slot.getString("roomId"))
                    || slot.getIntValue("state") != 2) {
                continue;
            }
            JSONArray ids = slot.getJSONArray("charInstIds");
            if (ids == null) {
                continue;
            }
            for (int i = 0; i < ids.size(); i++) {
                int instId = ids.getIntValue(i);
                if (instId <= 0 || troopChars == null) {
                    continue;
                }
                JSONObject c = troopChars.getJSONObject(String.valueOf(instId));
                if (c == null) {
                    continue;
                }
                JSONObject bc = buildingChars == null ? null
                        : buildingChars.getJSONObject(String.valueOf(instId));
                if (bc != null && bc.getIntValue("ap") <= 0) {
                    continue;                       // 心情归零不生效
                }
                JSONObject def = BUILDING_CHAR_BUFFS.getJSONObject(c.getString("charId"));
                JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
                if (groups == null) {
                    continue;
                }
                int phase = c.getIntValue("evolvePhase");
                int level = c.getIntValue("level");
                for (int g = 0; g < groups.size(); g++) {
                    JSONObject grp = groups.getJSONObject(g);
                    JSONArray buffData = grp == null ? null : grp.getJSONArray("buffData");
                    if (buffData == null) {
                        continue;
                    }
                    for (int k = 0; k < buffData.size(); k++) {
                        JSONObject bd = buffData.getJSONObject(k);
                        if (bd == null) {
                            continue;
                        }
                        JSONObject cond = bd.getJSONObject("cond");
                        if (cond != null) {
                            if (phase < phaseOf(cond.getString("phase"))
                                    || level < cond.getIntValue("level")) {
                                continue;
                            }
                        }
                        JSONObject buffDef = BUILDING_BUFFS.getJSONObject(bd.getString("buffId"));
                        if (buffDef == null || !"CONTROL".equals(buffDef.getString("roomType"))) {
                            continue;
                        }
                        double pct = parseUnconditionalGlobalBonus(
                                buffDef.getString("description"), keyword);
                        if (pct > 0) {
                            String name = buffDef.getString("buffName");
                            best.merge(name == null ? bd.getString("buffId") : name, pct, Math::max);
                        }
                    }
                }
            }
        }
        double total = 0;
        for (double v : best.values()) {
            total += v / 100.0;
        }
        return total;
    }


    /** 从技能描述里解析「仓库容量上限 ±N」的 N（解析不到返回 0） */
    static int parseCapacityBonus(String description) {
        if (description == null) {
            return 0;
        }
        String text = description.replaceAll("<[^>]*>", "");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("仓库容量(?:上限)?\\s*[+\\-]\\s*(\\d+)").matcher(text);
        if (!m.find()) {
            return 0;
        }
        try {
            int v = Integer.parseInt(m.group(1));
            // 负数（如 manu_prod_spd&limit&cost[010] 的 -12）也要支持
            return text.contains("容量上限-" + v) || text.contains("容量-" + v) ? -v : v;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 某房间进驻干员提供的仓库容量加成合计（心情归零不计） */
    private static int roomCharCapacityBonus(JSONObject userData, JSONObject slots,
                                             String slotId, String roomType) {
        int total = 0;
        JSONArray ids = null;
        JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
        if (slot != null) {
            ids = slot.getJSONArray("charInstIds");
        }
        if (ids == null || ids.isEmpty() || BUILDING_CHAR_BUFFS == null || BUILDING_BUFFS == null) {
            return 0;
        }
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject building = userData == null ? null : userData.getJSONObject("building");
        JSONObject buildingChars = building == null ? null : building.getJSONObject("chars");
        for (int i = 0; i < ids.size(); i++) {
            int instId = ids.getIntValue(i);
            if (instId <= 0) {
                continue;
            }
            JSONObject c = troopChars == null ? null : troopChars.getJSONObject(String.valueOf(instId));
            if (c == null) {
                continue;
            }
            JSONObject bc = buildingChars == null ? null
                    : buildingChars.getJSONObject(String.valueOf(instId));
            if (bc != null && bc.getIntValue("ap") <= 0) {
                continue;                       // 心情归零 → 技能不生效
            }
            JSONObject def = BUILDING_CHAR_BUFFS.getJSONObject(c.getString("charId"));
            JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
            if (groups == null) {
                continue;
            }
            int phase = c.getIntValue("evolvePhase");
            int level = c.getIntValue("level");
            for (int g = 0; g < groups.size(); g++) {
                JSONObject grp = groups.getJSONObject(g);
                JSONArray buffData = grp == null ? null : grp.getJSONArray("buffData");
                if (buffData == null) {
                    continue;
                }
                for (int k = 0; k < buffData.size(); k++) {
                    JSONObject bd = buffData.getJSONObject(k);
                    if (bd == null) {
                        continue;
                    }
                    JSONObject cond = bd.getJSONObject("cond");
                    if (cond != null) {
                        if (phase < phaseOf(cond.getString("phase"))
                                || level < cond.getIntValue("level")) {
                            continue;
                        }
                    }
                    JSONObject buffDef = BUILDING_BUFFS.getJSONObject(bd.getString("buffId"));
                    if (buffDef == null || !roomType.equals(buffDef.getString("roomType"))) {
                        continue;
                    }
                    total += parseCapacityBonus(buffDef.getString("description"));
                }
            }
        }
        return total;
    }


    /**
     * 从技能描述里解析「订单上限 +N」。
     * 支持两种写法：`订单上限+2` 与 `每级+1个订单上限`（后者乘房间等级）。
     */
    static int parseOrderLimitBonus(String description, int level) {
        if (description == null) {
            return 0;
        }
        String text = description.replaceAll("<[^>]*>", "");
        java.util.regex.Matcher direct = java.util.regex.Pattern
                .compile("订单上限\\s*[+]\\s*(\\d+)").matcher(text);
        if (direct.find()) {
            try {
                return Integer.parseInt(direct.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        java.util.regex.Matcher perLevel = java.util.regex.Pattern
                .compile("每级\\s*[+]\\s*(\\d+)\\s*个?\\s*订单上限").matcher(text);
        if (perLevel.find()) {
            try {
                return Integer.parseInt(perLevel.group(1)) * Math.max(1, level);
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    /** 某房间进驻干员提供的订单上限加成合计（心情归零不计） */
    private static int roomCharOrderLimitBonus(JSONObject userData, JSONObject slots,
                                               String slotId, String roomType, int level) {
        int total = 0;
        JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
        JSONArray ids = slot == null ? null : slot.getJSONArray("charInstIds");
        if (ids == null || ids.isEmpty() || BUILDING_CHAR_BUFFS == null || BUILDING_BUFFS == null) {
            return 0;
        }
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject building = userData == null ? null : userData.getJSONObject("building");
        JSONObject buildingChars = building == null ? null : building.getJSONObject("chars");
        for (int i = 0; i < ids.size(); i++) {
            int instId = ids.getIntValue(i);
            if (instId <= 0) {
                continue;
            }
            JSONObject c = troopChars == null ? null : troopChars.getJSONObject(String.valueOf(instId));
            if (c == null) {
                continue;
            }
            JSONObject bc = buildingChars == null ? null
                    : buildingChars.getJSONObject(String.valueOf(instId));
            if (bc != null && bc.getIntValue("ap") <= 0) {
                continue;
            }
            JSONObject def = BUILDING_CHAR_BUFFS.getJSONObject(c.getString("charId"));
            JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
            if (groups == null) {
                continue;
            }
            int phase = c.getIntValue("evolvePhase");
            int lv = c.getIntValue("level");
            for (int g = 0; g < groups.size(); g++) {
                JSONObject grp = groups.getJSONObject(g);
                JSONArray buffData = grp == null ? null : grp.getJSONArray("buffData");
                if (buffData == null) {
                    continue;
                }
                for (int k = 0; k < buffData.size(); k++) {
                    JSONObject bd = buffData.getJSONObject(k);
                    if (bd == null) {
                        continue;
                    }
                    JSONObject cond = bd.getJSONObject("cond");
                    if (cond != null) {
                        if (phase < phaseOf(cond.getString("phase"))
                                || lv < cond.getIntValue("level")) {
                            continue;
                        }
                    }
                    JSONObject buffDef = BUILDING_BUFFS.getJSONObject(bd.getString("buffId"));
                    if (buffDef == null || !roomType.equals(buffDef.getString("roomType"))) {
                        continue;
                    }
                    total += parseOrderLimitBonus(buffDef.getString("description"), level);
                }
            }
        }
        return total;
    }

    /** 加工站额外产出概率：基础概率按干员加成百分比放大，上限 100% */
    static double workshopExtraRate(double baseRate, double charBonus) {
        if (baseRate <= 0) {
            return 0;
        }
        return Math.min(1.0, baseRate * (1.0 + Math.max(0, charBonus)));
    }

    /** 制造配方 → 产品类型（F_EXP / F_GOLD / F_DIAMOND），用于匹配技能 targets */
    private static String manufactFormulaType(String formulaId) {
        if (formulaId == null || MANUFACT_FORMULAS == null) {
            return null;
        }
        JSONObject f = MANUFACT_FORMULAS.getJSONObject(formulaId);
        return f == null ? null : f.getString("formulaType");
    }

    /** 某房间进驻干员提供的技能效率总和（心情归零不计；target 非空时按 targets 过滤） */
    private static double roomCharBuffSpeed(JSONObject userData, JSONObject slots,
                                            String slotId, String roomType) {
        return roomCharBuffSpeed(userData, slots, slotId, roomType, null);
    }

    private static double roomCharBuffSpeed(JSONObject userData, JSONObject slots,
                                            String slotId, String roomType, String target) {
        double speed = 0;
        JSONArray ids = null;
        JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
        if (slot != null) {
            ids = slot.getJSONArray("charInstIds");
        }
        if (ids == null || ids.isEmpty() || BUILDING_CHAR_BUFFS == null || BUILDING_BUFFS == null) {
            return 0;
        }
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject building = userData == null ? null : userData.getJSONObject("building");
        JSONObject buildingChars = building == null ? null : building.getJSONObject("chars");
        for (int i = 0; i < ids.size(); i++) {
            int instId = ids.getIntValue(i);
            if (instId <= 0) {
                continue;
            }
            JSONObject c = troopChars == null ? null : troopChars.getJSONObject(String.valueOf(instId));
            if (c == null) {
                continue;
            }
            JSONObject bc = buildingChars == null ? null
                    : buildingChars.getJSONObject(String.valueOf(instId));
            if (bc != null && bc.getIntValue("ap") <= 0) {
                continue;                       // 心情归零 → 技能不生效
            }
            speed += sumBuffEfficiency(c, roomType, target);
        }
        return speed;
    }

    /**
     * 按进驻干员的建筑技能重算某房间的 buff.speed（通用版）。
     * 心情（ap）归零的干员不生效；只统计 roomType 匹配的技能。
     */
    private static void applyRoomBuff(JSONObject node, JSONObject userData,
                                      JSONObject slots, String slotId, String roomType) {
        if (node == null) {
            return;
        }
        JSONObject buff = node.getJSONObject("buff");
        if (buff == null) {
            buff = new JSONObject(true);
            node.put("buff", buff);
        }
        double speed = roomCharBuffSpeed(userData, slots, slotId, roomType);
        buff.put("speed", Math.round(speed * 100) / 100.0);
    }

    /** 汇总某干员在指定房间类型下已解锁技能的效率（0.15 = +15%） */
    private static double sumBuffEfficiency(JSONObject troopChar, String roomType) {
        return sumBuffEfficiency(troopChar, roomType, null);
    }

    private static double sumBuffEfficiency(JSONObject troopChar, String roomType, String target) {
        if (troopChar == null || BUILDING_CHAR_BUFFS == null || BUILDING_BUFFS == null) {
            return 0;
        }
        JSONObject def = BUILDING_CHAR_BUFFS.getJSONObject(troopChar.getString("charId"));
        JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
        if (groups == null) {
            return 0;
        }
        int phase = troopChar.getIntValue("evolvePhase");
        int level = troopChar.getIntValue("level");
        double sum = 0;
        for (int g = 0; g < groups.size(); g++) {
            JSONObject grp = groups.getJSONObject(g);
            JSONArray buffData = grp == null ? null : grp.getJSONArray("buffData");
            if (buffData == null) {
                continue;
            }
            for (int k = 0; k < buffData.size(); k++) {
                JSONObject bd = buffData.getJSONObject(k);
                if (bd == null) {
                    continue;
                }
                JSONObject cond = bd.getJSONObject("cond");
                if (cond != null) {
                    int needPhase = phaseOf(cond.getString("phase"));
                    if (phase < needPhase || level < cond.getIntValue("level")) {
                        continue;
                    }
                }
                JSONObject buffDef = BUILDING_BUFFS.getJSONObject(bd.getString("buffId"));
                if (buffDef == null || !roomType.equals(buffDef.getString("roomType"))) {
                    continue;
                }
                // 按 targets（F_GOLD/F_EXP/F_DIAMOND…）精确匹配产品，避免无差别叠加
                if (target != null) {
                    JSONArray targets = buffDef.getJSONArray("targets");
                    if (targets != null && !targets.isEmpty() && !targets.contains(target)) {
                        continue;
                    }
                }
                sum += buffDef.getDoubleValue("efficiency") / 100.0;
            }
        }
        return sum;
    }

    private static JSONObject tradingBuff() {
        JSONObject buff = new JSONObject(true);
        buff.put("speed", 0.31);
        buff.put("limit", 0);
        JSONObject apCost = new JSONObject(true);
        apCost.put("all", 0);
        apCost.put("single", new JSONObject());
        apCost.put("self", new JSONObject());
        buff.put("apCost", apCost);
        buff.put("rate", new JSONObject());
        buff.put("tgw", new JSONArray());
        buff.put("point", new JSONObject());
        buff.put("manuLines", new JSONObject());
        buff.put("orderWtBuff", new JSONArray());
        buff.put("orderBuff", new JSONArray());
        JSONObject violated = new JSONObject(true);
        violated.put("orderChecker", new JSONArray());
        violated.put("cntBuff", new JSONArray());
        buff.put("violatedInfo", violated);
        JSONObject speGoldOrder = new JSONObject(true);
        speGoldOrder.put("activated", false);
        buff.put("speGoldOrder", speGoldOrder);
        return buff;
    }

    private static JSONObject manufactBuff() {
        JSONObject buff = new JSONObject(true);
        JSONObject apCost = new JSONObject(true);
        apCost.put("self", new JSONObject());
        apCost.put("all", 0);
        buff.put("apCost", apCost);
        buff.put("speed", 0);
        buff.put("capacity", 0);
        buff.put("sSpeed", 0);
        buff.put("tSpeed", new JSONObject());
        buff.put("cSpeed", 0);
        buff.put("capFrom", new JSONObject());
        buff.put("maxSpeed", -1);
        buff.put("point", new JSONObject());
        buff.put("flag", new JSONObject());
        buff.put("skillExtend", new JSONObject());
        return buff;
    }

    public static JSONObject createRoomNode(String roomType, int level) {
        loadLayout();
        return defaultRoomData(roomType, level, ArknightsApplication.getTimestamp());
    }

    private static JSONObject defaultRoomData(String roomType, int level, long now) {
        JSONObject r = new JSONObject(true);
        r.put("state", 0);
        r.put("presetQueue", new JSONArray());
        r.put("lastUpdateTime", now);
        r.put("completeWorkTime", -1);

        if ("MANUFACTURE".equals(roomType)) {
            r.put("formulaId", "1");
            r.put("remainSolutionCnt", 0);
            r.put("outputSolutionCnt", 0);
            r.put("saveTime", 0);
            r.put("tailTime", 0);
            r.put("capacity", manufactOutputCapacity(level));
            r.put("processPoint", 0);
            r.put("apCost", -100);
            r.put("buff", manufactBuff());
            JSONObject display = new JSONObject(true);
            display.put("base", -100);
            display.put("buff", 0);
            r.put("display", display);
        } else if ("TRADING".equals(roomType)) {
            int limit = tradingOrderLimit(level);
            r.put("strategy", "O_GOLD");
            r.put("stockLimit", limit);
            r.put("apCost", 0);
            r.put("stock", makeTradingOrders(limit, "O_GOLD"));
            r.put("buff", tradingBuff());
        } else if ("POWER".equals(roomType)) {
            JSONObject gbuff = new JSONObject(true);
            JSONObject global = new JSONObject(true);
            global.put("roomCnt", new JSONObject(true));
            gbuff.put("global", global);
            JSONObject manuc = new JSONObject(true);
            manuc.put("charSpeed", new JSONObject(true));
            gbuff.put("manufacture", manuc);
            gbuff.put("laborSpeed", 0);
            JSONObject gapCost = new JSONObject(true);
            gapCost.put("self", new JSONObject(true));
            gbuff.put("apCost", gapCost);
            r.put("buff", gbuff);
        } else if ("DORMITORY".equals(roomType)) {
            JSONObject buff = new JSONObject(true);
            JSONObject apCost = new JSONObject(true);
            apCost.put("all", 0);
            JSONObject single = new JSONObject(true);
            single.put("target", null);
            single.put("value", 0);
            apCost.put("single", single);
            apCost.put("self", new JSONObject(true));
            apCost.put("exclude", new JSONObject(true));
            buff.put("apCost", apCost);
            buff.put("point", new JSONObject(true));
            r.put("buff", buff);
            JSONObject diy = new JSONObject(true);
            diy.put("wallPaper", null);
            diy.put("floor", null);
            diy.put("carpet", new JSONArray());
            diy.put("other", new JSONArray());
            r.put("diySolution", diy);
            r.put("comfort", 0);
            JSONArray lock = new JSONArray();
            for (int i = 0; i < 5; i++) {
                lock.add(0);
            }
            r.put("lockQueue", lock);
        } else if ("TRAINING".equals(roomType)) {
            JSONObject buff = new JSONObject(true);
            buff.put("speed", 0.15);
            buff.put("lvEx", new JSONObject(true));
            buff.put("lvCost", new JSONObject(true));
            buff.put("apCost", -100);
            JSONObject reduce = new JSONObject(true);
            reduce.put("target", null);
            reduce.put("progress", 0);
            reduce.put("cut", 1);
            buff.put("reduce", reduce);
            JSONObject rtb = new JSONObject(true);
            rtb.put("fulltime", false);
            rtb.put("activated", false);
            rtb.put("cnt", 0);
            rtb.put("reset", false);
            buff.put("reduceTimeBd", rtb);
            r.put("buff", buff);
            r.put("state", 0);
            JSONObject trainee = new JSONObject(true);
            trainee.put("charInstId", -1);
            trainee.put("state", 0);
            trainee.put("targetSkill", -1);
            trainee.put("processPoint", 0);
            trainee.put("speed", 1.0);
            r.put("trainee", trainee);
            JSONObject trainer = new JSONObject(true);
            trainer.put("charInstId", -1);
            trainer.put("state", 0);
            r.put("trainer", trainer);
        } else if ("MEETING".equals(roomType)) {
            JSONObject buff = new JSONObject(true);
            buff.put("speed", 0);
            JSONObject weight = new JSONObject(true);
            for (String f : new String[]{"RHINE", "PENGUIN", "BLACKSTEEL", "URSUS", "GLASGOW", "KJERAG", "RHODES"}) {
                weight.put(f, 0);
            }
            buff.put("weight", weight);
            buff.put("flag", new JSONObject(true));
            JSONObject mapCost = new JSONObject(true);
            mapCost.put("self", new JSONObject(true));
            buff.put("apCost", mapCost);
            buff.put("notOwned", 0);
            buff.put("owned", 0);
            r.put("buff", buff);
            r.put("startApCounter", new JSONObject(true));
            r.put("mustgetClue", new JSONArray());
            r.put("state", 1);
            r.put("speed", 115);
            r.put("processPoint", 0);
            r.put("ownStock", new JSONArray());
            r.put("receiveStock", new JSONArray());
            r.put("board", new JSONObject(true));
            JSONObject socialReward = new JSONObject(true);
            socialReward.put("daily", 0);
            socialReward.put("search", 0);
            r.put("socialReward", socialReward);
            r.put("dailyReward", null);
            r.put("expiredReward", 0);
            r.put("received", 0);
            JSONObject infoShare = new JSONObject(true);
            infoShare.put("ts", 0);
            infoShare.put("reward", 0);
            r.put("infoShare", infoShare);
            r.put("mfc", new JSONObject(true));
            JSONObject leave = new JSONObject(true);
            leave.put("inUse", true);
            leave.put("lastVisitTs", 0);
            leave.put("lastShowTs", 0);
            leave.put("lastUpdateSpTs", now);
            JSONObject sp = new JSONObject(true);
            sp.put("lastWeek", 0);
            sp.put("lastWeekSum", 0);
            sp.put("thisWeek", 0);
            sp.put("thisWeekSum", 0);
            leave.put("sp", sp);
            r.put("messageLeave", leave);
            JSONObject diy = new JSONObject(true);
            diy.put("wallPaper", null);
            diy.put("floor", null);
            diy.put("carpet", new JSONArray());
            diy.put("other", defaultMeetingFurniture());
            r.put("diySolution", diy);
        } else if ("HIRE".equals(roomType)) {
            JSONObject buff = new JSONObject(true);
            buff.put("speed", 0.45);
            buff.put("point", new JSONObject(true));
            JSONObject apCostH = new JSONObject(true);
            apCostH.put("self", new JSONObject(true));
            buff.put("apCost", apCostH);
            JSONObject meetingH = new JSONObject(true);
            meetingH.put("speedUp", 0);
            buff.put("meeting", meetingH);
            JSONObject stack = new JSONObject(true);
            stack.put("clueWeight", new JSONObject(true));
            stack.put("char", new JSONArray());
            buff.put("stack", stack);
            r.put("buff", buff);
            r.put("state", 1);
            r.put("refreshCount", level >= 3 ? 3 : (level >= 2 ? 2 : 1));
            r.put("processPoint", 0);
            r.put("speed", 100 + Math.max(0, level - 1) * 15);
        } else if ("RECYCLE".equals(roomType)) {
            r.put("state", 0);
            r.put("curPoint", 0.0);
            r.put("totalPoint", recycleTimeRequirement());
            r.put("speed", recycleBaseSpeed(level));
            r.put("capacity", recycleCapacity(level));
            r.put("boostRemainTime", 0L);
            r.put("poolId", "itemPool1");
            r.put("productList", new JSONArray());
            r.put("extraPoolValue", 0);
            JSONObject rbuff = new JSONObject(true);
            rbuff.put("speed", 0.0);
            // apCost 必须是对象（形状照 DORMITORY 实测样本），写整数 0 客户端反序列化报错
            rbuff.put("apCost", recycleApCost());
            rbuff.put("boostSpeed", 0.5);
            r.put("buff", rbuff);
            JSONObject rdisplay = new JSONObject(true);
            rdisplay.put("base", -100);
            rdisplay.put("buff", 0);
            r.put("display", rdisplay);
        }
        return r;
    }

    private static JSONArray defaultMeetingFurniture() {
        Object[][] defs = {
                {"furniM_basicRoom_chandelier_01", 2, 4},
                {"furniM_basicRoom_plant_01", 12, 0},
                {"furniM_basicRoom_cupboard_01", 0, 0},
                {"furniM_basicRoom_cupboard_02", 3, 0},
                {"furniM_basicRoom_cutoff_01", 11, 8},
                {"furniM_basicRoom_domelight_01", 16, 4},
                {"furniM_basicRoom_sofa_L_01", 16, 7},
                {"furniM_basicRoom_sofa_01", 19, 4},
                {"furniM_basicRoom_sofa_R_01", 27, 7},
                {"furniM_basicRoom_teatable_01", 20, 8},
                {"furniM_basicRoom_shelf_01", 31, 1},
                {"furniM_basicRoom_plant_02", 38, 5},
                {"furniM_basicRoom_desk_01", 40, 3},
                {"furniM_basicRoom_musicplayer_01", 12, 8},
                {"furniM_basicRoom_messageboard_01", 33, 1}
        };
        JSONArray arr = new JSONArray();
        for (Object[] d : defs) {
            JSONObject coord = new JSONObject(true);
            coord.put("x", (Integer) d[1]);
            coord.put("y", (Integer) d[2]);
            JSONObject item = new JSONObject(true);
            item.put("id", (String) d[0]);
            item.put("coordinate", coord);
            arr.add(item);
        }
        return arr;
    }

    private static boolean repairMeetingNode(JSONObject node, long now) {
        if (node == null) {
            return false;
        }
        boolean fixed = false;
        JSONObject tpl = defaultRoomData("MEETING", 1, now);
        for (String key : new ArrayList<>(tpl.keySet())) {
            if (key.equals("lastUpdateTime") || key.equals("completeWorkTime") || key.equals("presetQueue")) {
                continue;
            }
            if (!node.containsKey(key)) {
                node.put(key, tpl.get(key));
                fixed = true;
            }
        }
        if (!node.containsKey("lastUpdateTime")) {
            node.put("lastUpdateTime", now);
            fixed = true;
        }
        if (!node.containsKey("completeWorkTime")) {
            node.put("completeWorkTime", now + 3600);
            fixed = true;
        }
        return fixed;
    }

    private static int dormComfort(JSONObject roomNode) {
        if (roomNode == null) {
            return 0;
        }
        JSONObject diy = roomNode.getJSONObject("diySolution");
        if (diy == null) {
            return roomNode.getIntValue("comfort");
        }
        Set<String> placed = new HashSet<>();
        int sum = 0;
        for (String key : new String[]{"carpet", "other"}) {
            JSONArray list = diy.getJSONArray(key);
            if (list == null) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                JSONObject item = list.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                String id = item.getString("id");
                if (id == null) {
                    continue;
                }
                placed.add(id);
                JSONObject furni = FURNITURES_CHAR_TABLE == null ? null : FURNITURES_CHAR_TABLE.getJSONObject(id);
                if (furni != null) {
                    sum += furni.getIntValue("comfort");
                }
            }
        }

        if (FURNITURE_GROUPS != null && !placed.isEmpty()) {
            for (String gid : new ArrayList<>(FURNITURE_GROUPS.keySet())) {
                JSONObject g = FURNITURE_GROUPS.getJSONObject(gid);
                if (g == null) {
                    continue;
                }
                JSONArray members = g.getJSONArray("furniture");
                if (members == null || members.isEmpty()) {
                    continue;
                }
                boolean complete = true;
                for (int i = 0; i < members.size(); i++) {
                    if (!placed.contains(members.getString(i))) {
                        complete = false;
                        break;
                    }
                }
                if (complete) {
                    sum += g.getIntValue("comfort");
                }
            }
        }
        return Math.min(5000, sum);
    }

    @PostMapping(value = {"/upgradeRoom"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject upgradeRoom(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        String roomSlotId = jsonBody.getString("roomSlotId");
        int targetLevel = jsonBody.getIntValue("targetLevel");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/upgradeRoom slot=" + roomSlotId + " target=" + targetLevel);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            JSONObject bad = new JSONObject(true);
            if (slot == null) {
                bad.put("result", 1);
                bad.put("error", "无此房间: " + roomSlotId);
                return bad;
            }
            if (slot.getIntValue("state") == 1) {
                bad.put("result", 1);
                bad.put("error", "房间正在升级: " + roomSlotId);
                return bad;
            }
            int cur = Math.max(1, slot.getIntValue("level"));
            String roomId = slot.getString("roomId");
            JSONObject def = ROOMS_TABLE.getJSONObject(roomId);
            JSONArray phases = def == null ? null : def.getJSONArray("phases");
            if (phases == null || targetLevel <= cur || targetLevel > phases.size()) {
                bad.put("result", 1);
                bad.put("error", "非法槽位等级: " + targetLevel + "（当前" + cur + "，上限" + (phases == null ? 0 : phases.size()) + "?");
                return bad;
            }
            JSONObject cost = phases.getJSONObject(targetLevel - 1).getJSONObject("buildCost");
            JSONArray items = cost.getJSONArray("items");
            int laborCost = cost.getIntValue("labor");
            long buildTime = cost.getLongValue("time");

            JSONObject inventory = userData.getJSONObject("inventory");
            JSONObject status = building.getJSONObject("status");
            JSONObject labor = status == null ? null : status.getJSONObject("labor");
            int haveLabor = labor == null ? 0 : labor.getIntValue("value");
            if (haveLabor < laborCost) {
                bad.put("result", 1);
                bad.put("error", "无人机不足" + laborCost + "，只能" + haveLabor);
                return bad;
            }
            List<String> lack = new ArrayList<>();
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    JSONObject it = items.getJSONObject(i);
                    if (inventory.getIntValue(it.getString("id")) < it.getIntValue("count")) {
                        lack.add(it.getString("id") + " ??" + it.getIntValue("count")
                                + " ? " + inventory.getIntValue(it.getString("id")));
                    }
                }
            }
            if (!lack.isEmpty()) {
                bad.put("result", 1);
                bad.put("error", "材料不足: " + String.join("?", lack));
                return bad;
            }
            JSONObject inventoryDelta = new JSONObject(true);
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    JSONObject it = items.getJSONObject(i);
                    String id = it.getString("id");
                    int left = inventory.getIntValue(id) - it.getIntValue("count");
                    inventory.put(id, left);
                    inventoryDelta.put(id, left);
                }
            }
            if (labor != null) {
                labor.put("value", haveLabor - laborCost);
            }

            long now = ArknightsApplication.getTimestamp();
            slot.put("state", 1);
            slot.put("completeConstructTime", now + Math.max(1, buildTime));

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            modified.put("inventory", inventoryDelta);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONArray pmUpg = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmUpg != null && !pmUpg.isEmpty()) {
                result.put("pushMessage", pmUpg);
            }
            ArknightsApplication.LOGGER.info("[building] {} {} 开始升级 Lv{} → Lv{}（无人机 -{}）",
                    roomSlotId, roomId, cur, targetLevel, laborCost);
            return result;
        }
    }

    @PostMapping(value = {"/completeUpgradeRoom"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject completeUpgradeRoom(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        String roomSlotId = jsonBody.getString("roomSlotId");
        int targetLevel = jsonBody.getIntValue("targetLevel");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/completeUpgradeRoom slot=" + roomSlotId + " target=" + targetLevel);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            if (slot == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "无此房间: " + roomSlotId);
                return bad;
            }
            if (slot.getIntValue("state") != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "房间不在升级中: " + roomSlotId);
                return bad;
            }
            slot.put("level", targetLevel);
            slot.put("state", 2);
            String roomId = slot.getString("roomId");
            // 2026-12-20：HIRE 升级完成时立刻按新等级解锁公招位（Lv2→slot2、Lv3→slot3），并把 recruit 增量随响应下发
            boolean recruitUnlocked = gacha.autoUnlockRecruitSlots(userData);
            repairRoomData(userData);
            com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(userData);
            userDao.setUserData(account.getUid(), userData);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            if (recruitUnlocked) {
                modified.put("recruit", userData.getJSONObject("recruit"));
                ArknightsApplication.LOGGER.info("[building] {} 升级完成同步解锁公招位 recruit（{}）", roomSlotId,
                        userData.getJSONObject("recruit"));
            }
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] {} {} 升级完成 ?Lv{}", roomSlotId, roomId, targetLevel);
            return result;
        }
    }

    @PostMapping(value = {"/degradeRoom"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject degradeRoom(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        String roomSlotId = jsonBody.getString("roomSlotId");
        int targetLevel = jsonBody.getIntValue("targetLevel");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/degradeRoom slot=" + roomSlotId + " target=" + targetLevel);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            JSONObject bad = new JSONObject(true);
            if (slot == null) {
                bad.put("result", 1);
                bad.put("error", "无此房间: " + roomSlotId);
                return bad;
            }
            int cur = Math.max(1, slot.getIntValue("level"));
            if (targetLevel <= 0 || targetLevel >= cur) {
                bad.put("result", 1);
                bad.put("error", "非法槽位等级: " + targetLevel + "（当前" + cur + "?");
                return bad;
            }
            String roomId = slot.getString("roomId");
            JSONObject def = ROOMS_TABLE.getJSONObject(roomId);
            JSONArray phases = def == null ? null : def.getJSONArray("phases");

            JSONObject inventory = userData.getJSONObject("inventory");
            JSONObject inventoryDelta = new JSONObject(true);
            if (phases != null) {
                for (int lv = targetLevel + 1; lv <= cur && lv <= phases.size(); lv++) {
                    JSONObject cost = phases.getJSONObject(lv - 1).getJSONObject("buildCost");
                    JSONArray items = cost.getJSONArray("items");
                    if (items == null) {
                        continue;
                    }
                    for (int i = 0; i < items.size(); i++) {
                        JSONObject it = items.getJSONObject(i);
                        String id = it.getString("id");
                        int after = inventory.getIntValue(id) + it.getIntValue("count");
                        inventory.put(id, after);
                        inventoryDelta.put(id, after);
                    }
                }
            }

            slot.put("level", targetLevel);
            slot.put("state", 2);
            // 降级后按?等级重建房间节点
            repairRoomData(userData);
            userDao.setUserData(account.getUid(), userData);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            modified.put("inventory", inventoryDelta);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] {} {} 降级 Lv{} → Lv{}，返还 {}", roomSlotId, roomId, cur, targetLevel, inventoryDelta);
            return result;
        }
    }

    @PostMapping(value = {"/buyLabor"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject buyLabor(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        int costAp = Math.max(1, jsonBody.getIntValue("costAp"));
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/buyLabor costAp=" + costAp);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject status = userData.getJSONObject("status");
            JSONObject labor = building.getJSONObject("status") == null ? null
                    : building.getJSONObject("status").getJSONObject("labor");
            JSONObject bad = new JSONObject(true);
            if (labor == null) {
                bad.put("result", 1);
                bad.put("error", "没有无人机数量");
                return bad;
            }
            int ap = status.getIntValue("ap");
            if (ap < costAp) {
                bad.put("result", 1);
                bad.put("error", "理智不足: ??" + costAp + "，只能" + ap);
                return bad;
            }
            int maxLabor = labor.getIntValue("maxValue");
            int curLabor = labor.getIntValue("value");
            if (curLabor >= maxLabor) {
                bad.put("result", 1);
                bad.put("error", "无人机已满（" + curLabor + "/" + maxLabor + "?");
                return bad;
            }
            long now = ArknightsApplication.getTimestamp();
            int newAp = ap - costAp;
            status.put("ap", newAp);
            status.put("lastApAddTime", now);
            // 官方 building_data.json: apToLaborRatio = 2 → 1 理智 = 2 无人机
            int newLabor = Math.min(maxLabor, curLabor + costAp * AP_TO_LABOR_RATIO);
            labor.put("value", newLabor);
            labor.put("lastUpdateTime", now);
            userDao.setUserData(account.getUid(), userData);

            JSONObject statusDelta = new JSONObject(true);
            statusDelta.put("ap", newAp);
            statusDelta.put("lastApAddTime", now);
            JSONObject laborDelta = new JSONObject(true);
            laborDelta.put("value", newLabor);
            laborDelta.put("maxValue", maxLabor);
            laborDelta.put("lastUpdateTime", now);
            laborDelta.put("buffSpeed", labor.getDoubleValue("buffSpeed"));
            laborDelta.put("processPoint", labor.getDoubleValue("processPoint"));
            JSONObject buildingStatusDelta = new JSONObject(true);
            buildingStatusDelta.put("labor", laborDelta);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("status", buildingStatusDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            modified.put("status", statusDelta);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] 买无人机 理智 {}→{}，无人机 {}→{}/{}",
                    ap, newAp, curLabor, newLabor, maxLabor);
            return result;
        }
    }

    @PostMapping(value = {"/accelerateOrder"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject accelerateOrder(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        String roomSlotId = jsonBody.getString("slotId");
        int orderId = jsonBody.getIntValue("orderId");
        int cost = Math.max(1, jsonBody.getIntValue("cost"));
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/accelerateOrder slot=" + roomSlotId + " orderId=" + orderId + " cost=" + cost);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            JSONObject bad = new JSONObject(true);
            if (slot == null || !"TRADING".equals(slot.getString("roomId"))) {
                bad.put("result", 1);
                bad.put("error", "不是贸易站房间槽: " + roomSlotId);
                return bad;
            }
            JSONObject rooms2 = building.getJSONObject("rooms");
            JSONObject tradeBucket = rooms2 == null ? null : rooms2.getJSONObject("TRADING");
            JSONObject node = tradeBucket == null ? null : tradeBucket.getJSONObject(roomSlotId);
            JSONObject next = node == null ? null : node.getJSONObject("next");
            if (next == null || next.getIntValue("order") != orderId) {
                bad.put("result", 1);
                bad.put("error", "订单不存在或已完成: " + orderId);
                return bad;
            }
            JSONObject status = building.getJSONObject("status");
            JSONObject labor = status == null ? null : status.getJSONObject("labor");
            int haveLabor = labor == null ? 0 : labor.getIntValue("value");
            if (haveLabor < cost) {
                bad.put("result", 1);
                bad.put("error", "无人机不足" + cost + "，只能" + haveLabor);
                return bad;
            }

            long now = ArknightsApplication.getTimestamp();
            long complete = node.getLongValue("completeWorkTime");
            long newComplete = complete - (long) cost * 180L;      // 1 ?= 3 分钟
            labor.put("value", haveLabor - cost);

            int level = Math.max(1, slot.getIntValue("level"));
            JSONArray slotChars = slot.getJSONArray("charInstIds");
            node.put("completeWorkTime", newComplete);
            node.put("lastUpdateTime", now);
            advanceTrading(node, level, now, slotChars);
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "AccelerateOrder", 1);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmAccOrder = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmAccOrder != null && !pmAccOrder.isEmpty()) {
                result.put("pushMessage", pmAccOrder);
            }
            JSONObject nextAfter = node.getJSONObject("next");
            ArknightsApplication.LOGGER.info("[building] 加速{} 消耗 {} 架无人机 {} 分钟），剩余进度 {}",
                    orderId, cost, cost * 3, nextAfter == null ? "已完成" : nextAfter.getDoubleValue("processPoint"));
            return result;
        }
    }

    /**
     * 切换贸易站订单策略（B 服抓包 captures/2612102021）：
     * <pre>POST /building/changeStrategy {"slotId":"slot_6","strategy":"O_DIAMOND"}</pre>
     * strategy 落到 {@code rooms.TRADING.<slotId>.strategy}，取值 O_GOLD（赤金）/ O_DIAMOND（源石）。
     */
    @PostMapping(value = {"/changeStrategy"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject changeStrategy(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject jsonBody,
                                     HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody == null ? null : jsonBody.getString("slotId");
        String strategy = jsonBody == null ? null : jsonBody.getString("strategy");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/changeStrategy slot=" + slotId + " strategy=" + strategy);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject bad = new JSONObject(true);
            if (slotId == null || strategy == null || strategy.isEmpty()) {
                bad.put("result", 1);
                bad.put("error", "slotId / strategy 不能为空");
                return bad;
            }
            Object[] hit = roomOfSlot(userData, slotId);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + slotId);
                return bad;
            }
            if (!"TRADING".equals(hit[0])) {
                bad.put("result", 1);
                bad.put("error", "不是贸易站房间槽: " + slotId);
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            String old = node.getString("strategy");
            node.put("strategy", strategy);
            node.put("lastUpdateTime", ArknightsApplication.getTimestamp());
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] 贸易站 {} 订单策略 {} → {}", slotId, old, strategy);
            return presetResult(userData, userData.getJSONObject("building"));
        }
    }

    /**
     * 删除（作废）贸易站当前订单并重新开始生产：
     * <pre>POST /building/deleteOrder {"slotId":"slot_25","orderId":19895}</pre>
     */
    @PostMapping(value = {"/deleteOrder"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject deleteOrder(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody == null ? null : jsonBody.getString("slotId");
        int orderId = jsonBody == null ? 0 : jsonBody.getIntValue("orderId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/deleteOrder slot=" + slotId + " orderId=" + orderId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject bad = new JSONObject(true);
            Object[] hit = roomOfSlot(userData, slotId);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + slotId);
                return bad;
            }
            if (!"TRADING".equals(hit[0])) {
                bad.put("result", 1);
                bad.put("error", "不是贸易站房间槽: " + slotId);
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONObject slot = (JSONObject) hit[2];
            JSONObject next = node.getJSONObject("next");
            if (next == null || next.getIntValue("order") != orderId) {
                bad.put("result", 1);
                bad.put("error", "订单不存在或已完成: " + orderId);
                return bad;
            }
            long now = ArknightsApplication.getTimestamp();
            // 作废旧订单：换新订单号并清零进度，随后交给 advanceTrading 重新排产
            next.put("order", orderId + 1);
            next.put("processPoint", 0);
            node.put("completeWorkTime", now);
            node.put("lastUpdateTime", now);
            int level = Math.max(1, slot.getIntValue("level"));
            advanceTrading(node, level, now, slot.getJSONArray("charInstIds"));
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] 贸易站 {} 删除订单 {}，新订单 {}",
                    slotId, orderId, next.getIntValue("order"));
            return presetResult(userData, userData.getJSONObject("building"));
        }
    }

    /** 官服：1 架无人机 = 3 分钟 = 180 点制造进度 */
    private static final double MANUFACT_REDUCE_TIME_UNIT = 180.0;

    @PostMapping(value = {"/accelerateSolution"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject accelerateSolution(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        // 官服契约字段是 roomSlotId（不是 slotId），旧写法保留为兼容；
        // 与同文件 boostRecycleRoom 保持一致的取值顺序：先 roomSlotId，再回退 slotId
        String roomSlotId = jsonBody.getString("roomSlotId");
        if (roomSlotId == null) {
            roomSlotId = jsonBody.getString("slotId");
        }
        int cost = Math.max(1, jsonBody.getIntValue("cost"));
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/accelerateSolution slot=" + roomSlotId + " cost=" + cost);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject bad = new JSONObject(true);
            if (building == null) {
                bad.put("result", 1);
                bad.put("error", "no building");
                return bad;
            }
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            if (slot == null || !"MANUFACTURE".equals(slot.getString("roomId"))) {
                bad.put("result", 1);
                bad.put("error", "不是制造站房间槽: " + roomSlotId);
                return bad;
            }
            int level = Math.max(1, slot.getIntValue("level"));
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject bucket = rooms == null ? null : rooms.getJSONObject("MANUFACTURE");
            JSONObject node = bucket == null ? null : bucket.getJSONObject(roomSlotId);
            if (node == null) {
                bad.put("result", 1);
                bad.put("error", "制造站数据缺失");
                return bad;
            }
            long now = ArknightsApplication.getTimestamp();
            // 先把自然时间结算掉，再纯加进度（避免重复计时）
            advanceManufacture(node, level, now);
            node.put("lastUpdateTime", now);
            if (node.getIntValue("state") != 1) {
                bad.put("result", 1);
                bad.put("error", "制造站未运行");
                return bad;
            }

            JSONObject status = building.getJSONObject("status");
            JSONObject labor = status == null ? null : status.getJSONObject("labor");
            int haveLabor = labor == null ? 0 : labor.getIntValue("value");

            int capacity = node.getIntValue("capacity");
            if (capacity <= 0) {
                capacity = manufactOutputCapacity(level);
            }
            int remain = node.getIntValue("remainSolutionCnt");
            int output = node.getIntValue("outputSolutionCnt");
            double costPoint = manufactCostPoint(node.getString("formulaId"));
            int canMake = Math.max(0, Math.min(remain, capacity - output));
            if (canMake <= 0) {
                bad.put("result", 1);
                bad.put("error", "仓库已满或配方已完成");
                return bad;
            }
            double need = canMake * costPoint - node.getDoubleValue("saveTime");
            if (need < 0) {
                need = 0;
            }
            int maxUseful = (int) Math.ceil(need / MANUFACT_REDUCE_TIME_UNIT);
            int use = Math.min(cost, Math.min(haveLabor, maxUseful));
            if (use <= 0) {
                bad.put("result", 1);
                bad.put("error", "无人机不足或无需加速");
                return bad;
            }

            if (labor != null) {
                labor.put("value", Math.max(0, haveLabor - use));
            }
            node.put("saveTime", node.getDoubleValue("saveTime") + use * MANUFACT_REDUCE_TIME_UNIT);
            advanceManufacture(node, level, now);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONArray pmAccSol = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmAccSol != null && !pmAccSol.isEmpty()) {
                result.put("pushMessage", pmAccSol);
            }
            ArknightsApplication.LOGGER.info("[building] 制造站 {} 加速：消耗 {} 架无人机（{} 分钟），产出 {}/{}",
                    roomSlotId, use, use * 3, node.getIntValue("outputSolutionCnt"), capacity);
            return result;
        }
    }

    @PostMapping(value = {"/boostRecycleRoom"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject boostRecycleRoom(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody JSONObject jsonBody,
                                       HttpServletRequest request, HttpServletResponse response) {
        // 官服参数名是 roomSlotId（不是 slotId），旧写法保留为兼容
        String roomSlotId = jsonBody.getString("roomSlotId");
        if (roomSlotId == null) {
            roomSlotId = jsonBody.getString("slotId");
        }
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/boostRecycleRoom slot=" + roomSlotId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject bad = new JSONObject(true);
            if (building == null) {
                bad.put("result", 1);
                bad.put("error", "no building");
                return bad;
            }
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            if (slot == null || !"RECYCLE".equals(slot.getString("roomId"))) {
                bad.put("result", 1);
                bad.put("error", "不是回收站房间槽: " + roomSlotId);
                return bad;
            }
            int level = Math.max(1, slot.getIntValue("level"));
            if (level < 3) {
                bad.put("result", 1);
                bad.put("error", "回收站需 3 级才能充能");
                return bad;
            }
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject bucket = rooms == null ? null : rooms.getJSONObject("RECYCLE");
            JSONObject node = bucket == null ? null : bucket.getJSONObject(roomSlotId);
            if (node == null) {
                bad.put("result", 1);
                bad.put("error", "回收站数据缺失");
                return bad;
            }
            ensureRecycleNode(node, level);

            JSONObject inv = userData.getJSONObject("inventory");
            if (inv == null) {
                inv = new JSONObject(true);
                userData.put("inventory", inv);
            }
            // 官服是 costItemList（ItemBundle 数组）；旧写法 items（{itemId:count}）保留兼容
            JSONObject reqItems = new JSONObject(true);
            JSONArray costList = jsonBody.getJSONArray("costItemList");
            if (costList != null) {
                for (int i = 0; i < costList.size(); i++) {
                    JSONObject one = costList.getJSONObject(i);
                    if (one == null) {
                        continue;
                    }
                    String cid = one.getString("id");
                    int cnt = one.getIntValue("count");
                    if (cid != null && cnt > 0) {
                        reqItems.put(cid, reqItems.getIntValue(cid) + cnt);
                    }
                }
            } else {
                JSONObject legacy = jsonBody.getJSONObject("items");
                if (legacy != null) {
                    reqItems = legacy;
                }
            }
            long addSeconds = 0L;
            JSONObject consumed = new JSONObject(true);
            if (reqItems != null) {
                for (String itemId : new ArrayList<>(reqItems.keySet())) {
                    int cnt = reqItems.getIntValue(itemId);
                    long per = recycleInputSeconds(itemId);
                    if (cnt <= 0 || per <= 0) {
                        continue;
                    }
                    int have = inv.getIntValue(itemId);
                    int use = Math.min(cnt, have);
                    if (use <= 0) {
                        continue;
                    }
                    inv.put(itemId, have - use);
                    consumed.put(itemId, use);
                    addSeconds += per * use;
                }
            }
            if (addSeconds <= 0) {
                bad.put("result", 1);
                bad.put("error", "没有有效的充能材料");
                return bad;
            }
            long limit = recycleBoostLimit();
            long boost = Math.min(limit, node.getLongValue("boostRemainTime") + addSeconds);

            long now = ArknightsApplication.getTimestamp();
            refreshRecycleNode(node, slot, level, userData, roomSlotId);
            advanceRecycle(node, level, now);
            node.put("boostRemainTime", boost);
            refreshRecycleNode(node, slot, level, userData, roomSlotId);

            userDao.setUserData(account.getUid(), userData);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            modified.put("inventory", inv);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] 回收站 {} 充能 {} 秒（材料 {}），剩余燃料 {} 秒",
                    roomSlotId, addSeconds, consumed, boost);
            return result;
        }
    }

    @PostMapping(value = {"/settleRecycleRoom"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject settleRecycleRoom(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        // 官服参数是 roomSlotIdList（数组，可一次领取多个槽）；旧写法 slotId 保留兼容
        JSONArray slotList = jsonBody.getJSONArray("roomSlotIdList");
        if (slotList == null || slotList.isEmpty()) {
            String one = jsonBody.getString("roomSlotId");
            if (one == null) {
                one = jsonBody.getString("slotId");
            }
            if (one != null && !one.isEmpty()) {
                slotList = new JSONArray();
                slotList.add(one);
            }
        }
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/settleRecycleRoom slots=" + slotList);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        if (slotList == null || slotList.isEmpty()) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "缺少 roomSlotIdList");
            return bad;
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject bad = new JSONObject(true);
            if (building == null) {
                bad.put("result", 1);
                bad.put("error", "no building");
                return bad;
            }
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject bucket = rooms == null ? null : rooms.getJSONObject("RECYCLE");
            JSONObject inv = userData.getJSONObject("inventory");
            if (inv == null) {
                inv = new JSONObject(true);
                userData.put("inventory", inv);
            }
            long now = ArknightsApplication.getTimestamp();
            JSONArray rewards = new JSONArray();
            for (int si = 0; si < slotList.size(); si++) {
                String roomSlotId = slotList.getString(si);
                if (roomSlotId == null || roomSlotId.isEmpty()) {
                    continue;
                }
                JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
                if (slot == null || !"RECYCLE".equals(slot.getString("roomId"))) {
                    continue;      // 非回收站槽直接跳过（多槽批量领取时不应整体失败）
                }
                int level = Math.max(1, slot.getIntValue("level"));
                JSONObject node = bucket == null ? null : bucket.getJSONObject(roomSlotId);
                if (node == null) {
                    continue;
                }
                ensureRecycleNode(node, level);
                advanceRecycle(node, level, now);
                JSONArray products = node.getJSONArray("productList");
                if (products != null) {
                    for (int i = 0; i < products.size(); i++) {
                        JSONObject it = products.getJSONObject(i);
                        if (it == null) {
                            continue;
                        }
                        String itemId = it.getString("itemId");
                        if (itemId == null) {
                            continue;
                        }
                        int cnt = Math.max(1, it.getIntValue("count"));
                        inv.put(itemId, inv.getIntValue(itemId) + cnt);
                        JSONObject r = new JSONObject(true);
                        r.put("id", itemId);
                        r.put("count", cnt);
                        r.put("type", "MATERIAL");
                        rewards.add(r);
                    }
                    products.clear();
                }
                node.put("productList", products == null ? new JSONArray() : products);
                refreshRecycleNode(node, slot, level, userData, roomSlotId);
            }

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            modified.put("inventory", inv);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            int recycleTotal = 0;
            for (int ri = 0; ri < rewards.size(); ri++) {
                JSONObject rObj = rewards.getJSONObject(ri);
                if (rObj != null) {
                    recycleTotal += Math.max(0, rObj.getIntValue("count"));
                }
            }
            JSONArray pmRecycle = null;
            if (recycleTotal > 0) {
                pmRecycle = com.hypergryph.arknights.core.function.MedalHelper
                        .onWorkshopRecycle(userData, recycleTotal, modified, null);
            }
            pmRecycle = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, pmRecycle);
            userDao.setUserData(account.getUid(), userData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            result.put("rewards", rewards);
            if (pmRecycle != null && !pmRecycle.isEmpty()) {
                result.put("pushMessage", pmRecycle);
            }
            ArknightsApplication.LOGGER.info("[building] 回收站领取 {} 个槽，共 {} 种产物", slotList.size(), rewards.size());
            return result;
        }
    }

    @PostMapping(value = {"/setPrivateDormOwner"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setPrivateDormOwner(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody.getString("slotId");
        if (slotId == null) {
            slotId = jsonBody.getString("roomSlotId");
        }
        int charInstId = jsonBody.getIntValue("charInsId");
        if (charInstId == 0) {
            charInstId = jsonBody.getIntValue("charInstId");
        }
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/setPrivateDormOwner slot=" + slotId + " charInstId=" + charInstId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject slot = building.getJSONObject("roomSlots") == null ? null
                    : building.getJSONObject("roomSlots").getJSONObject(slotId);
            JSONObject bad = new JSONObject(true);
            if (slot == null) {
                bad.put("result", 1);
                bad.put("error", "无此房间: " + slotId);
                return bad;
            }
            JSONObject rooms = building.getJSONObject("rooms");
            if (rooms == null) {
                rooms = new JSONObject(true);
                building.put("rooms", rooms);
            }
            String roomType = slot.getString("roomId");
            JSONObject bucket = rooms.getJSONObject(roomType);
            if (bucket == null) {
                bucket = new JSONObject(true);
                rooms.put(roomType, bucket);
            }
            JSONObject node = bucket.getJSONObject(slotId);
            if (node == null) {
                node = defaultRoomData(roomType, Math.max(1, slot.getIntValue("level")),
                        ArknightsApplication.getTimestamp());
                bucket.put(slotId, node);
            }
            JSONArray owners = new JSONArray();
            if (charInstId > 0) {
                owners.add(charInstId);
            }
            node.put("owners", owners);
            userDao.setUserData(account.getUid(), userData);

            JSONObject nodeDelta = new JSONObject(true);
            nodeDelta.put("owners", owners);
            JSONObject roomDelta = new JSONObject(true);
            roomDelta.put(slotId, nodeDelta);
            JSONObject roomsDelta = new JSONObject(true);
            roomsDelta.put(roomType, roomDelta);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("rooms", roomsDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] 活动室 {} 室长 {}", slotId, owners);
            return result;
        }
    }

    @PostMapping(value = {"/getClueBox"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getClueBox(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/getClueBox");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        JSONObject userData = JSON.parseObject(account.getUser());
        JSONObject building = userData.getJSONObject("building");
        JSONArray box = new JSONArray();
        JSONObject rooms = building == null ? null : building.getJSONObject("rooms");
        JSONObject meeting = rooms == null ? null : rooms.getJSONObject("MEETING");
        if (meeting != null) {
            for (String slotId : new ArrayList<>(meeting.keySet())) {
                JSONObject node = meeting.getJSONObject(slotId);
                JSONArray stock = node == null ? null : node.getJSONArray("receiveStock");
                if (stock != null) {
                    for (int i = 0; i < stock.size(); i++) {
                        box.add(stock.getJSONObject(i));
                    }
                }
            }
        }
        JSONObject modified = new JSONObject(true);
        modified.put("pushFlags", new JSONObject(true));
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("box", box);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(value = {"/getClueFriendList"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getClueFriendList(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/getClueFriendList");
        JSONArray resultList = new JSONArray();
        JSONArray starFriendList = new JSONArray();
        try {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts != null && accounts.size() == 1) {
                Account account = accounts.get(0);
                long myUid = account.getUid();
                long now = ArknightsApplication.getTimestamp();
                long dayStart = clueDayStartTs(now);
                String friendRaw = account.getFriend();
                JSONObject friend = (friendRaw != null && !friendRaw.isEmpty()) ? JSON.parseObject(friendRaw) : null;
                if (friend != null) {
                    JSONArray list = friend.getJSONArray("list");
                    if (list != null) {
                        for (int i = 0; i < list.size(); i++) {
                            Object elem = list.get(i);
                            long fUid = 0L;
                            if (elem instanceof JSONObject) {
                                fUid = ((JSONObject) elem).getLongValue("uid");
                            } else if (elem != null) {
                                try {
                                    fUid = Long.parseLong(String.valueOf(elem).trim());
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            if (fUid <= 0L) {
                                continue;
                            }
                            String rawUser = userDao.queryUserJsonByUid(fUid);
                            if (rawUser == null || rawUser.isEmpty()) {
                                continue;
                            }
                            JSONObject fUser = JSON.parseObject(rawUser);
                            if (fUser == null) {
                                continue;
                            }
                            JSONObject fStatus = fUser.getJSONObject("status");
                            int level = fStatus == null ? 1 : fStatus.getIntValue("level");
                            long lastOnline = fStatus == null ? now : fStatus.getLongValue("lastOnlineTs");
                            long infoShareEnd = 0L;
                            JSONObject fBuilding = fUser.getJSONObject("building");
                            Object[] mHit = meetingSlot(fBuilding);
                            if (mHit != null) {
                                JSONObject mNode = (JSONObject) mHit[1];
                                JSONObject infoShare = mNode == null ? null : mNode.getJSONObject("infoShare");
                                if (infoShare != null && infoShare.getLongValue("ts") > now) {
                                    infoShareEnd = infoShare.getLongValue("ts");
                                }
                            }
                            boolean visitedToday = com.hypergryph.arknights.core.dao.visitDao
                                    .visitedToday(fUid, myUid, dayStart);
                            JSONObject vm = new JSONObject(true);
                            vm.put("uid", String.valueOf(fUid));
                            vm.put("level", level);
                            vm.put("infoShare", infoShareEnd);
                            vm.put("infoShareVisited", (infoShareEnd > 0L && visitedToday) ? 1 : 0);
                            vm.put("recentVisited", visitedToday ? 1 : 0);
                            vm.put("lastOnlineTime", lastOnline);
                            vm.put("activity", new JSONObject(true));
                            resultList.add(vm);
                        }
                    }
                    JSONArray stars = friend.getJSONArray("star");
                    if (stars != null) {
                        for (int i = 0; i < stars.size(); i++) {
                            Object elem = stars.get(i);
                            long sUid = 0L;
                            if (elem instanceof JSONObject) {
                                sUid = ((JSONObject) elem).getLongValue("uid");
                            } else if (elem != null) {
                                try {
                                    sUid = Long.parseLong(String.valueOf(elem).trim());
                                } catch (NumberFormatException ignored) {
                                }
                            }
                            if (sUid > 0L) {
                                starFriendList.add(String.valueOf(sUid));
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] getClueFriendList 异常: {}", e.toString());
        }
        JSONObject result = new JSONObject(true);
        result.put("result", resultList);
        result.put("starFriendList", starFriendList);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(value = {"/getMessageBoardContent"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getMessageBoardContent(@RequestHeader(value = "secret", required = false) String secret,
                                             @RequestBody JSONObject jsonBody,
                                             HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/getMessageBoardContent");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            long now = ArknightsApplication.getTimestamp();
            // 自然周清空：每周一 04:00 起只保留本周的访客记录
            try {
                int purged = com.hypergryph.arknights.core.dao.visitDao.purgeOldWeeks();
                if (purged > 0) {
                    ArknightsApplication.LOGGER.info("[building] 跨周清理访客记录 {} 条", purged);
                }
            } catch (Exception ignored) {
            }
            long weekStart = com.hypergryph.arknights.core.dao.visitDao.weekStartTs(now);
            long lastWeekStart = weekStart - 7L * 86400;
            JSONArray thisWeek = new JSONArray();
            JSONArray lastWeek = new JSONArray();
            int todayVisit = 0;
            int weeklyVisit = 0;
            int lastWeekVisit = 0;
            try {
                long dayStart = dailyResetTs(now);
                // 官服按「访客」聚合：同一个好友多条记录合并成一条，visitCount = 次数，lastVisitTs 取最新
                java.util.LinkedHashMap<String, JSONObject> byUid = new java.util.LinkedHashMap<>();
                for (java.util.Map<String, Object> v : com.hypergryph.arknights.core.dao.visitDao.listVisits(account.getUid(), lastWeekStart)) {
                    String uidKey = String.valueOf(v.get("uid"));
                    long ts = ((Number) v.get("ts")).longValue();
                    JSONObject exist = byUid.get(uidKey);
                    if (exist != null) {
                        exist.put("visitCount", exist.getIntValue("visitCount") + 1);
                        if (ts > exist.getLongValue("lastVisitTs")) {
                            exist.put("lastVisitTs", ts);
                        }
                        continue;
                    }
                    JSONObject item = new JSONObject(true);
                    item.put("uid", uidKey);
                    item.put("nickName", v.get("nickName"));
                    item.put("nickNumber", v.get("nickNumber"));
                    item.put("avatar", new JSONObject(true));
                    ((JSONObject) item.get("avatar")).put("type", "ICON");
                    ((JSONObject) item.get("avatar")).put("id", "avatar_def_10");
                    item.put("lastVisitTs", ts);
                    item.put("nameCardSkin", "nc_rhodes_default");
                    item.put("nameCardSkinTmpl", 0);
                    item.put("level", v.get("level"));
                    item.put("visitCount", 1);
                    // 官服访客条目还带这几个字段，缺了客户端会把访客一直当成"新访客"（红点不消）
                    item.put("infoShare", 0);
                    item.put("recentVisited", 0);
                    String secChar = null, secSkin = null;
                    try {
                        List<Account> vs = userDao.queryAccountByUid(Long.parseLong(uidKey));
                        if (vs.size() == 1) {
                            JSONObject vUser = JSON.parseObject(vs.get(0).getUser());
                            JSONObject vTroop = vUser.getJSONObject("troop");
                            JSONObject vChars = vTroop == null ? null : vTroop.getJSONObject("chars");
                            if (vChars != null && !vChars.isEmpty()) {
                                JSONObject c0 = vChars.getJSONObject(new ArrayList<>(vChars.keySet()).get(0));
                                if (c0 != null) {
                                    secChar = c0.getString("charId");
                                    secSkin = c0.getString("skin");
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    item.put("secretary", secChar);
                    item.put("secretarySkinId", secSkin);
                    item.put("secretarySkinSp", false);
                    item.put("emoji", "building_basic_04");
                    byUid.put(uidKey, item);
                }
                for (JSONObject item : byUid.values()) {
                    long ts = item.getLongValue("lastVisitTs");
                    int visits = item.getIntValue("visitCount");
                    if (ts >= weekStart) {
                        thisWeek.add(item);
                        // 官服 weeklyVisit 统计的是本周访问次数（含同一好友重复来访），不是人数
                        weeklyVisit += visits;
                        if (ts >= dayStart) {
                            todayVisit++;
                        }
                    } else {
                        lastWeek.add(item);
                        lastWeekVisit += visits;
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[building] 读取访客失败: {}", e.toString());
            }
            JSONObject result = new JSONObject(true);
            result.put("thisWeekVisitors", thisWeek);
            result.put("lastWeekVisitors", lastWeek);
            result.put("todayVisit", todayVisit);
            result.put("weeklyVisit", weeklyVisit);
            result.put("lastWeekVisit", lastWeekVisit);
            result.put("lastWeekSpReward", 0);
            long lastShowTs = 0;
            Object[] hitMb = meetingSlot(building);
            if (hitMb != null) {
                JSONObject leave = ((JSONObject) hitMb[1]).getJSONObject("messageLeave");
                if (leave == null) {
                    leave = new JSONObject(true);
                    leave.put("inUse", true);
                    leave.put("lastVisitTs", 0);
                    leave.put("lastShowTs", 0);
                    ((JSONObject) hitMb[1]).put("messageLeave", leave);
                }
                // 官服抓包（002_10 / 002_16）：**打开留言板本身**就会把 lastShowTs / lastUpdateSpTs 设为 now，
                // 客户端靠「lastVisitTs > lastShowTs」判断"有新访客"，不更新这个红点就永远消不掉。
                lastShowTs = leave.getLongValue("lastShowTs");
                leave.put("lastShowTs", now);
                leave.put("lastUpdateSpTs", now);
                userDao.setUserData(account.getUid(), userData);
            }
            result.put("lastShowTs", lastShowTs);
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }

    private static long dailyResetTs(long now) {
        java.time.ZoneId zone = java.time.ZoneId.of("Asia/Shanghai");
        java.time.ZonedDateTime t = java.time.Instant.ofEpochSecond(now).atZone(zone);
        java.time.ZonedDateTime reset = t.withHour(4).withMinute(0).withSecond(0).withNano(0);
        if (t.isBefore(reset)) {
            reset = reset.minusDays(1);
        }
        return reset.toEpochSecond();
    }

    @PostMapping(value = {"/startInfoShare"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject startInfoShare(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody JSONObject jsonBody,
                                     HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/startInfoShare");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            // 官服实测：这次调用就??提交线索开始线?流???板子上的线索?消??清空，不返还库存??
            // 抓包对照：提交前 board=6 / ownStock=7，提交后 board=0 / ownStock 仍为 7?
            JSONObject board = node.getJSONObject("board");
            int consumed = 0;
            JSONArray clearedFactions = new JSONArray();
            if (board != null && !board.isEmpty()) {
                java.util.Set<String> usedIds = new java.util.HashSet<>();
                for (String faction : new ArrayList<>(board.keySet())) {
                    Object v = board.get(faction);
                    if (v != null) {
                        usedIds.add(String.valueOf(v));
                    }
                    clearedFactions.add(faction);
                }
                consumed = usedIds.size();
                // 板上线索被消耗时，ownStock 与 receiveStock（好友赠送）里相同 ID 都要移除
                for (String key : new String[]{"ownStock", "receiveStock"}) {
                    JSONArray stockList = node.getJSONArray(key);
                    if (stockList == null) {
                        continue;
                    }
                    for (int i = stockList.size() - 1; i >= 0; i--) {
                        JSONObject c = stockList.getJSONObject(i);
                        if (c != null && usedIds.contains(c.getString("id"))) {
                            stockList.remove(i);
                        }
                    }
                }
                board.clear();
            }
            JSONObject infoShare = node.getJSONObject("infoShare");
            if (infoShare == null) {
                infoShare = new JSONObject(true);
                node.put("infoShare", infoShare);
            }
            long now = ArknightsApplication.getTimestamp();
            infoShare.put("ts", now + 86400L);          // 交流持续 24 小时
            infoShare.put("reward", 0);
            node.put("clueExchangeStartedTs", now);
            node.put("clueExchangeReady", false);
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "StartInfoShare", 1);
            ArknightsApplication.LOGGER.info("[building] startInfoShare: consumed {} board clues", consumed);
            JSONObject result = clueResult(userData, building, true, true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端（必须在落库之前，否则重算结果丢失）
            JSONObject shareModified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            com.hypergryph.arknights.core.function.MissionHelper
                    .syncAndPutDelta(userData, shareModified, missionSnap);
            userDao.setUserData(account.getUid(), userData);
            addDeletedBoard(result, (String) hit[0], clearedFactions);
            return result;
        }
    }

    @PostMapping(value = {"/getInfoShareReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getInfoShareReward(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/getInfoShareReward");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            if (hit == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONObject infoShare = node.getJSONObject("infoShare");
            if (infoShare == null) {
                infoShare = new JSONObject(true);
                infoShare.put("ts", 0);
                infoShare.put("reward", 0);
                node.put("infoShare", infoShare);
            }
            long ts = infoShare.getLongValue("ts");
            long now = ArknightsApplication.getTimestamp();
            boolean claimable = infoShare.getIntValue("reward") == 1 || (ts > 0 && now >= ts);
            JSONArray visitors = infoShareVisitors(userData);
            int num = visitors.isEmpty() ? 1 : visitors.size();
            JSONObject modified = new JSONObject(true);
            JSONArray reward = new JSONArray();
            if (claimable) {
                int gain = 210;
                JSONObject status = userData.getJSONObject("status");
                if (status != null) {
                    status.put("socialPoint", status.getIntValue("socialPoint") + gain);
                    JSONObject statusDelta = new JSONObject(true);
                    statusDelta.put("socialPoint", status.getIntValue("socialPoint"));
                    modified.put("status", statusDelta);
                }
                JSONObject rw = new JSONObject(true);
                rw.put("id", "SOCIAL_PT");
                rw.put("type", "SOCIAL_PT");
                rw.put("count", gain);
                reward.add(rw);
                infoShare.put("reward", 0);
                infoShare.put("ts", 0L);
                ArknightsApplication.LOGGER.info("[building] 情报分享奖励领取：社交点数 +{}（访客 {} 人仅展示）", gain, num);
            } else {
                ArknightsApplication.LOGGER.info("[building] 情报分享尚未到期（ts={}），不发放", ts);
            }
            userDao.setUserData(account.getUid(), userData);
            JSONObject result = clueResult(userData, building, true, true);
            JSONObject mod = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            if (modified.containsKey("status")) {
                mod.put("status", modified.getJSONObject("status"));
            }
            result.put("list", visitors);
            result.put("reward", reward);
            return result;
        }
    }

    private static JSONArray infoShareVisitors(JSONObject userData) {
        JSONArray out = new JSONArray();
        JSONObject social = userData == null ? null : userData.getJSONObject("social");
        JSONObject friends = social == null ? null : social.getJSONObject("assistUserList");
        if (friends == null || friends.isEmpty()) {
            return out;
        }
        for (String key : new ArrayList<>(friends.keySet())) {
            JSONObject f = friends.getJSONObject(key);
            if (f == null) {
                continue;
            }
            JSONObject v = new JSONObject(true);
            v.put("uid", key);
            v.put("nickName", f.getString("nickName"));
            v.put("nickNumber", f.getString("nickNumber"));
            v.put("level", f.getIntValue("level"));
            v.put("avatar", f.getJSONObject("avatar"));
            v.put("ts", ArknightsApplication.getTimestamp());
            v.put("alias", f.getString("alias"));
            v.put("secretary", f.getString("secretary"));
            v.put("secretarySkinId", f.getString("secretarySkinId"));
            v.put("secretarySkinSp", false);
            out.add(v);
            if (out.size() >= 20) {
                break;
            }
        }
        return out;
    }

    @PostMapping(value = {"/visitBuilding"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject visitBuilding(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        String friendId = jsonBody.getString("friendId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/visitBuilding friendId=" + friendId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject status = userData.getJSONObject("status");

            // 官服契约（003_07 抓包）：snapshot{owner,chars,roomSlots,rooms,music} + visitorList + rewards + notice
            JSONObject snapshot = new JSONObject(true);
            JSONObject owner = new JSONObject(true);
            JSONObject charsOut = new JSONObject(true);
            JSONObject roomSlotsOut = new JSONObject(true);
            JSONObject roomsOut = new JSONObject(true);
            JSONObject musicOut = new JSONObject(true);
            musicOut.put("selected", "");
            try {
                List<Account> friends = userDao.queryAccountByUid(Long.parseLong(friendId));
                if (friends.size() == 1) {
                    JSONObject fu = JSON.parseObject(friends.get(0).getUser());
                    JSONObject fs = fu.getJSONObject("status");
                    owner.put("uid", friendId);
                    owner.put("nickName", fs == null ? "" : fs.getString("nickName"));
                    owner.put("nickNumber", fs == null ? "" : fs.getString("nickNumber"));
                    owner.put("level", fs == null ? 1 : fs.getIntValue("level"));
                    owner.put("avatar", fu.getJSONObject("avatar") == null ? new JSONObject(true) : fu.getJSONObject("avatar"));
                    owner.put("nameCardSkinId", "nc_rhodes_default");
                    owner.put("nameCardSkinTmpl", 0);
                    JSONObject troop = fu.getJSONObject("troop");
                    JSONObject tchars = troop == null ? null : troop.getJSONObject("chars");
                    String secretary = null;
                    String secretarySkin = null;
                    if (tchars != null && !tchars.isEmpty()) {
                        JSONObject c0 = tchars.getJSONObject(new ArrayList<>(tchars.keySet()).get(0));
                        if (c0 != null) {
                            secretary = c0.getString("charId");
                            secretarySkin = c0.getString("skin");
                        }
                        for (String k : tchars.keySet()) {
                            JSONObject c = tchars.getJSONObject(k);
                            if (c == null) {
                                continue;
                            }
                            JSONObject brief = new JSONObject(true);
                            brief.put("charId", c.getString("charId"));
                            brief.put("skin", c.getString("skin"));
                            charsOut.put(k, brief);
                        }
                    }
                    owner.put("secretary", secretary);
                    owner.put("secretarySkinId", secretarySkin);
                    owner.put("secretarySkinSp", false);

                    JSONObject fb = fu.getJSONObject("building");
                    if (fb != null && fb.getJSONObject("roomSlots") != null) {
                        roomSlotsOut = fb.getJSONObject("roomSlots");
                    }
                    JSONObject frooms = fb == null ? null : fb.getJSONObject("rooms");
                    if (frooms != null) {
                        for (String rt : new String[]{"DORMITORY", "MEETING"}) {
                            JSONObject b = frooms.getJSONObject(rt);
                            if (b != null) {
                                for (String slotKey : new ArrayList<>(b.keySet())) {
                                    coerceIntFields(b.getJSONObject(slotKey));
                                }
                                roomsOut.put(rt, b);
                            }
                        }
                    }
                } else {
                    owner.put("uid", friendId);
                    owner.put("nickName", "");
                    owner.put("nickNumber", "");
                    owner.put("level", 1);
                    owner.put("avatar", new JSONObject(true));
                    owner.put("nameCardSkinId", "nc_rhodes_default");
                    owner.put("nameCardSkinTmpl", 0);
                    owner.put("secretary", null);
                    owner.put("secretarySkinId", null);
                    owner.put("secretarySkinSp", false);
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[building] visitBuilding snapshot 构造失败: {}", e.toString());
            }
            snapshot.put("owner", owner);
            snapshot.put("chars", charsOut);
            snapshot.put("roomSlots", roomSlotsOut);
            snapshot.put("rooms", roomsOut);
            snapshot.put("music", musicOut);

            // 每日最多 10 位不同好友、同一好友同日只算一次（官服 30×10=300）
            long visitNow = ArknightsApplication.getTimestamp();
            long visitDayStart = dailyResetTs(visitNow);
            long myUid = account.getUid();
            long hostUid = Long.parseLong(friendId);
            boolean alreadyVisited = com.hypergryph.arknights.core.dao.visitDao
                    .visitedToday(hostUid, myUid, visitDayStart);
            int visitedToday = com.hypergryph.arknights.core.dao.visitDao
                    .distinctHostsToday(myUid, visitDayStart);
            int gain = visitCreditGain(alreadyVisited, visitedToday);
            if (!alreadyVisited) {
                // 记录本次出访：好友的访客列表里出现我（无论是否给点都要记，后续统计才准）
                String myNick = status == null ? "" : userData.getJSONObject("status").getString("nickName");
                String myNum = status == null ? "" : userData.getJSONObject("status").getString("nickNumber");
                com.hypergryph.arknights.core.dao.visitDao
                        .addVisit(hostUid, myUid, myNick == null ? "" : myNick,
                                myNum == null ? "" : myNum, 1, null, visitNow);
            }
            if (gain > 0 && status != null) {
                status.put("socialPoint", status.getIntValue("socialPoint") + gain);
            } else {
                ArknightsApplication.LOGGER.info("[building] visitBuilding uid={} host={} 今日已访问/已满 10 位，不给信用点",
                        myUid, hostUid);
            }
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "VisitBuilding", 1);
            userDao.setUserData(account.getUid(), userData);

            JSONArray rewards = new JSONArray();
            if (gain > 0) {
                JSONObject rw = new JSONObject(true);
                rw.put("id", "SOCIAL_PT");
                rw.put("type", "SOCIAL_PT");
                rw.put("count", gain);
                rewards.add(rw);
            }

            JSONObject modified = new JSONObject(true);
            if (status != null) {
                JSONObject statusDelta = new JSONObject(true);
                statusDelta.put("socialPoint", status.getIntValue("socialPoint"));
                modified.put("status", statusDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("snapshot", snapshot);
            result.put("visitorList", new JSONArray());
            result.put("rewards", rewards);
            result.put("notice", 0);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] visitBuilding {} → 社交点数 +{}", friendId, gain);
            try {
                String nick = null, nickNum = null, avatarId = "";
                int lv = 1;
                JSONObject st = status;
                if (st != null) {
                    nick = st.getString("nickName");
                    nickNum = st.getString("nickNumber");
                    lv = st.getIntValue("level");
                }
                long now = ArknightsApplication.getTimestamp();
                long dayStart = dailyResetTs(now);
                boolean repeatToday = com.hypergryph.arknights.core.dao.visitDao
                        .visitedToday(Long.parseLong(friendId), account.getUid(), dayStart);
                if (repeatToday) {
                    com.hypergryph.arknights.core.dao.visitDao.touchToday(
                            Long.parseLong(friendId), account.getUid(), dayStart, now);
                } else {
                    com.hypergryph.arknights.core.dao.visitDao.addVisit(
                            Long.parseLong(friendId), account.getUid(), nick, nickNum, lv, avatarId, now);
                }
                List<Account> hosts = userDao.queryAccountByUid(Long.parseLong(friendId));
                if (hosts.size() == 1) {
                    Account host = hosts.get(0);
                    JSONObject hostData = JSON.parseObject(host.getUser());
                    Object[] hh = meetingSlot(hostData.getJSONObject("building"));
                    if (hh != null) {
                        JSONObject node = (JSONObject) hh[1];
                        JSONObject leave = node.getJSONObject("messageLeave");
                        if (leave == null) {
                            leave = new JSONObject(true);
                            leave.put("inUse", true);
                            leave.put("lastShowTs", 0);
                            leave.put("lastUpdateSpTs", now);
                            node.put("messageLeave", leave);
                        }
                        // 同一访客当天重复来访不再加待领点数（否则红点一直消不掉）
                        if (repeatToday) {
                            userDao.setUserData(host.getUid(), hostData);
                            ArknightsApplication.LOGGER.info("[building] 访客 {} 今天已经来过 {}，不重复计点",
                                    account.getUid(), friendId);
                            return result;
                        }
                        leave.put("lastVisitTs", now);
                        int visitors;
                        try {
                            visitors = com.hypergryph.arknights.core.dao.visitDao.countUnclaimed(host.getUid());
                        } catch (Exception e) {
                            visitors = 1;
                        }
                        JSONObject sp = leave.getJSONObject("sp");
                        if (sp == null) {
                            sp = new JSONObject(true);
                            sp.put("lastWeek", 0);
                            sp.put("lastWeekSum", 0);
                            sp.put("thisWeek", 0);
                            sp.put("thisWeekSum", 0);
                            leave.put("sp", sp);
                        }
                        sp.put("thisWeek", sp.getIntValue("thisWeek") + 30);
                        userDao.setUserData(host.getUid(), hostData);
                        ArknightsApplication.LOGGER.info("[building] 访客 {} 访问了 {}，对方待领点数={}（lastVisitTs={}）",
                                account.getUid(), friendId, sp.getIntValue("thisWeek"), now);
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[building] 记录访客失败: {}", e.toString());
            }
            return result;
        }
    }

    private static Object[] meetingSlot(JSONObject building) {
        JSONObject rooms = building == null ? null : building.getJSONObject("rooms");
        JSONObject meeting = rooms == null ? null : rooms.getJSONObject("MEETING");
        if (meeting == null || meeting.isEmpty()) {
            return null;
        }
        String slotId = new ArrayList<>(meeting.keySet()).get(0);
        JSONObject node = meeting.getJSONObject(slotId);
        return node == null ? null : new Object[]{slotId, node};
    }

    private static JSONArray clueChars(JSONObject userData) {
        JSONArray out = new JSONArray();
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return out;
        }
        int added = 0;
        for (String key : new ArrayList<>(chars.keySet())) {
            JSONObject c = chars.getJSONObject(key);
            if (c == null) {
                continue;
            }
            JSONObject brief = new JSONObject(true);
            brief.put("charId", c.getString("charId"));
            brief.put("level", c.getIntValue("level"));
            brief.put("skin", c.getString("skin"));
            brief.put("evolvePhase", c.getIntValue("evolvePhase"));
            out.add(brief);
            if (++added >= 2) {
                break;
            }
        }
        return out;
    }

    private static void addDeletedBoard(JSONObject result, String slotId, JSONArray factions) {
        if (result == null || factions == null || factions.isEmpty()) {
            return;
        }
        JSONObject slot = new JSONObject(true);
        slot.put("board", factions);
        JSONObject meeting = new JSONObject(true);
        meeting.put(slotId, slot);
        JSONObject rooms = new JSONObject(true);
        rooms.put("MEETING", meeting);
        JSONObject building = new JSONObject(true);
        building.put("rooms", rooms);
        JSONObject deleted = new JSONObject(true);
        deleted.put("building", building);
        JSONObject delta = result.getJSONObject("playerDataDelta");
        if (delta != null) {
            delta.put("deleted", deleted);
        }
    }

    private static void coerceIntFields(JSONObject node) {
        if (node == null) {
            return;
        }
        for (String key : new String[]{"processPoint", "speed", "completeWorkTime", "lastUpdateTime",
                "received", "expiredReward", "clueProduceTs"}) {
            Object v = node.get(key);
            if (v instanceof Double || v instanceof Float) {
                node.put(key, (long) Math.round(((Number) v).doubleValue()));
            } else if (v instanceof java.math.BigDecimal) {
                node.put(key, ((java.math.BigDecimal) v).longValue());
            }
        }
        JSONObject labor = node.getJSONObject("labor");
        if (labor != null) {
            for (String key : new String[]{"processPoint", "value", "maxValue", "buffSpeed"}) {
                Object v = labor.get(key);
                if (v instanceof Double || v instanceof Float) {
                    labor.put(key, (long) Math.round(((Number) v).doubleValue()));
                }
            }
        }
    }

    private static String missingFaction(JSONObject node) {
        String[] all = {"RHINE", "PENGUIN", "BLACKSTEEL", "URSUS", "GLASGOW", "KJERAG", "RHODES"};
        JSONObject board = node == null ? null : node.getJSONObject("board");
        java.util.List<String> free = new ArrayList<>();
        for (String f : all) {
            if (board == null || !board.containsKey(f)) {
                free.add(f);
            }
        }
        if (free.isEmpty()) {
            return null;
        }
        return free.get((int) (Math.random() * free.size()));
    }

    private static JSONObject makeClueItem(JSONObject userData, String accountUid, String faction, long now, int seq) {
        String uid = accountUid;
        if (uid == null || uid.isEmpty()) {
            uid = userData == null ? null : userData.getString("uid");
        }
        if (uid == null || uid.isEmpty()) {
            uid = "10000001";
        }
        JSONObject status = userData == null ? null : userData.getJSONObject("status");
        String[] factions = {"RHINE", "PENGUIN", "BLACKSTEEL", "URSUS", "GLASGOW", "KJERAG"};
        String type = faction != null ? faction : factions[(int) (Math.random() * factions.length)];
        JSONObject clue = new JSONObject(true);
        clue.put("id", uid + "#" + seq + "#" + now);
        clue.put("type", type);
        clue.put("number", (int) (Math.random() * 7) + 1);
        clue.put("uid", uid);
        clue.put("name", status == null ? "" : status.getString("nickName"));
        clue.put("nickNum", status == null ? "" : status.getString("nickNumber"));
        clue.put("chars", clueChars(userData));
        clue.put("inUse", 0);
        clue.put("ts", now);
        return clue;
    }

    private static void normalizeClues(JSONObject userData, String accountUid, JSONObject node) {
        if (node == null) {
            return;
        }
        String uid = accountUid == null || accountUid.isEmpty()
                ? (userData == null ? "10000001" : userData.getString("uid")) : accountUid;
        if (uid == null || uid.isEmpty()) {
            uid = "10000001";
        }
        JSONObject status = userData == null ? null : userData.getJSONObject("status");
        String nickName = status == null ? "" : status.getString("nickName");
        String nickNum = status == null ? "" : status.getString("nickNumber");
        for (String key : new String[]{"ownStock", "receiveStock"}) {
            JSONArray stock = node.getJSONArray(key);
            if (stock == null) {
                continue;
            }
            for (int i = 0; i < stock.size(); i++) {
                JSONObject c = stock.getJSONObject(i);
                if (c == null) {
                    continue;
                }
                String id = c.getString("id");
                if (id != null && id.startsWith("0#")) {
                    c.put("id", uid + id.substring(1));
                }
                if (!c.containsKey("uid") || c.getString("uid") == null
                        || c.getString("uid").isEmpty() || "0".equals(c.getString("uid"))) {
                    c.put("uid", uid);
                }
                if (!c.containsKey("name")) {
                    c.put("name", nickName);
                }
                if (!c.containsKey("nickNum") || c.getString("nickNum") == null || c.getString("nickNum").isEmpty()) {
                    c.put("nickNum", nickNum);
                }
                if (!c.containsKey("number")) {
                    c.put("number", (int) (Math.random() * 7) + 1);
                }
                JSONArray chars = c.getJSONArray("chars");
                if (chars == null || chars.isEmpty()) {
                    c.put("chars", clueChars(userData));
                }
                if (!c.containsKey("inUse")) {
                    c.put("inUse", 0);
                }
                if (!c.containsKey("ts")) {
                    c.put("ts", ArknightsApplication.getTimestamp());
                }
            }
        }
        JSONObject board = node.getJSONObject("board");
        if (board != null && !board.isEmpty()) {
            for (String faction : new ArrayList<>(board.keySet())) {
                Object v = board.get(faction);
                if (v instanceof String && ((String) v).startsWith("0#")) {
                    board.put(faction, uid + ((String) v).substring(1));
                }
            }
        }
        java.util.Set<String> onBoard = new java.util.HashSet<>();
        if (board != null) {
            for (String faction : board.keySet()) {
                Object v = board.get(faction);
                if (v != null) {
                    onBoard.add(String.valueOf(v));
                }
            }
        }
        JSONArray stock = node.getJSONArray("ownStock");
        if (stock != null) {
            for (int i = 0; i < stock.size(); i++) {
                JSONObject c = stock.getJSONObject(i);
                if (c == null) {
                    continue;
                }
                int want = onBoard.contains(c.getString("id")) ? 1 : 0;
                if (c.getIntValue("inUse") != want) {
                    c.put("inUse", want);
                }
            }
        }
        // 好友赠送线索（receiveStock）同样要被 inUse 自愈覆盖，
        // 否则一键上板后 receiveStock 里的 inUse 永远停在 0，取下/开趴都会状态错位
        JSONArray recvStock = node.getJSONArray("receiveStock");
        if (recvStock != null) {
            for (int i = 0; i < recvStock.size(); i++) {
                JSONObject c = recvStock.getJSONObject(i);
                if (c == null) {
                    continue;
                }
                int want = onBoard.contains(c.getString("id")) ? 1 : 0;
                if (c.getIntValue("inUse") != want) {
                    c.put("inUse", want);
                }
            }
        }
    }

    private static JSONObject clueBuildingDelta(JSONObject building, boolean withSlots) {
        JSONObject b = new JSONObject(true);
        b.put("rooms", building.getJSONObject("rooms"));
        if (withSlots) {
            b.put("roomSlots", building.getJSONObject("roomSlots"));
            b.put("chars", building.getJSONObject("chars"));
            b.put("status", building.getJSONObject("status"));
        }
        return b;
    }

    private JSONObject clueResult(JSONObject userData, JSONObject building, boolean withSlots, boolean withEvent) {
        JSONObject modified = new JSONObject(true);
        modified.put("building", clueBuildingDelta(building, withSlots));
        if (withEvent) {
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);
        }
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    /** 会客室线索库存（ownStock 自有 / receiveStock 好友赠送）统一取用 */
    private static JSONArray clueStockOf(JSONObject node, String key) {
        JSONArray stock = node == null ? null : node.getJSONArray(key);
        if (stock == null && node != null) {
            stock = new JSONArray();
            node.put(key, stock);
        }
        return stock;
    }

    /**
     * 在 ownStock / receiveStock 两个库存里找线索（先自有、后好友赠送）。
     * 返回 {@code {JSONArray stock, Integer index, JSONObject clue}}，找不到返回 null。
     */
    private static Object[] findClueInStocks(JSONObject node, String clueId) {
        if (node == null || clueId == null) {
            return null;
        }
        for (String key : new String[]{"ownStock", "receiveStock"}) {
            JSONArray stock = node.getJSONArray(key);
            if (stock == null) {
                continue;
            }
            for (int i = stock.size() - 1; i >= 0; i--) {
                JSONObject c = stock.getJSONObject(i);
                if (c != null && clueId.equals(c.getString("id"))) {
                    return new Object[]{stock, i, c};
                }
            }
        }
        return null;
    }

    @PostMapping(value = {"/putClueToTheBoard", "/putClueToTheBoardAuto"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject putClueToTheBoard(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clueId = jsonBody.getString("clueId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/putClueToTheBoard clueId=" + clueId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONObject board = node.getJSONObject("board");
            if (board == null) {
                board = new JSONObject(true);
                node.put("board", board);
            }
            // 线索库里既可能是自有线索（ownStock），也可能是好友赠送（receiveStock），
            // 一键上板/按列表上板/单条上板都必须同时覆盖这两个库存
            java.util.List<JSONArray> stocks = new java.util.ArrayList<>();
            JSONArray ownStock = clueStockOf(node, "ownStock");
            JSONArray receiveStock = clueStockOf(node, "receiveStock");
            stocks.add(ownStock);
            stocks.add(receiveStock);

            JSONObject clue = null;
            if (clueId != null && !clueId.isEmpty()) {
                Object[] found = findClueInStocks(node, clueId);
                if (found != null) {
                    clue = (JSONObject) found[2];
                }
            }
            JSONArray wanted = new JSONArray();
            for (String key : new String[]{"clues", "clueIds", "ids"}) {
                JSONArray arr = jsonBody.getJSONArray(key);
                if (arr != null) {
                    for (int i = 0; i < arr.size(); i++) {
                        Object v = arr.get(i);
                        if (v != null) {
                            wanted.add(String.valueOf(v));
                        }
                    }
                }
            }
            boolean auto = (clueId == null || clueId.isEmpty()) && wanted.isEmpty();
            if (auto) {
                int placed = 0;
                for (JSONArray stock : stocks) {
                    for (int i = 0; i < stock.size(); i++) {
                        JSONObject c = stock.getJSONObject(i);
                        if (c == null || c.getIntValue("inUse") != 0) {
                            continue;
                        }
                        String f = c.getString("type");
                        if (f == null || board.containsKey(f)) {
                            continue;
                        }
                        c.put("inUse", 1);
                        board.put(f, c.getString("id"));
                        placed++;
                    }
                }
                if (placed == 0) {
                    ArknightsApplication.LOGGER.info("[building] 快捷放置：没有可放的线索（板上 {} 条）", board.size());
                    return clueResult(userData, building, true, true);
                }
                userDao.setUserData(account.getUid(), userData);
                ArknightsApplication.LOGGER.info("[building] 快捷放置：一次放上 {} 条，板上共 {} 条", placed, board.size());
                JSONObject result = clueResult(userData, building, true, true);
                result.put("count", placed);
                result.put("putCount", placed);
                return result;
            }
            if (!wanted.isEmpty()) {
                int placed = 0;
                for (int w = 0; w < wanted.size(); w++) {
                    String want = wanted.getString(w);
                    boolean done = false;
                    for (JSONArray stock : stocks) {
                        if (done) {
                            break;
                        }
                        for (int i = 0; i < stock.size(); i++) {
                            JSONObject c = stock.getJSONObject(i);
                            if (c == null || c.getIntValue("inUse") != 0 || !want.equals(c.getString("id"))) {
                                continue;
                            }
                            String f = c.getString("type");
                            if (f == null || board.containsKey(f)) {
                                done = true;      // 板上已有该阵营，这条跳过
                                break;
                            }
                            c.put("inUse", 1);
                            board.put(f, want);
                            placed++;
                            done = true;
                            break;
                        }
                    }
                }
                userDao.setUserData(account.getUid(), userData);
                JSONObject result = clueResult(userData, building, true, true);
                result.put("count", placed);
                result.put("putCount", placed);
                ArknightsApplication.LOGGER.info("[building] 快捷放置（按客户端列表）：请求 {} 条，放上 {} 条", wanted.size(), placed);
                return result;
            }
            if (clue == null) {
                for (JSONArray stock : stocks) {
                    if (clue != null) {
                        break;
                    }
                    for (int i = 0; i < stock.size(); i++) {
                        JSONObject c = stock.getJSONObject(i);
                        if (c != null && c.getIntValue("inUse") == 0 && !board.containsKey(c.getString("type"))) {
                            clue = c;
                            break;
                        }
                    }
                }
            }
            if (clue == null) {
                bad.put("result", 1);
                bad.put("error", "没有可放置的线索（板上缺的阵营库存里没有）");
                return bad;
            }
            String type = clue.getString("type");
            if (board.containsKey(type)) {
                bad.put("result", 1);
                bad.put("error", "板子上已经有 " + type + " 线索");
                return bad;
            }
            // 官服语义：线索放在板上时**仍留在原库存**（ownStock 或 receiveStock），只是 inUse 变成 1
            clue.put("inUse", 1);
            board.put(type, clue.getString("id"));
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] 线索上板 {} → {}（板上 {} 条，inUse=1）",
                    clue.getString("id"), type, board.size());
            return clueResult(userData, building, true, true);
        }
    }

    @PostMapping(value = {"/takeClueFromBoard"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject takeClueFromBoard(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String type = jsonBody.getString("type");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/takeClueFromBoard type=" + type);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONObject board = node.getJSONObject("board");
            if (board == null || !board.containsKey(type)) {
                bad.put("result", 1);
                bad.put("error", "板子上没有" + type + " 线索");
                return bad;
            }
            String clueId = board.getString(type);
            board.remove(type);
            // 先在自己/好友赠送两个库存里把该线索 inUse 置 0 —— 线索**本来就在**库存里，
            // 不要因为只查了 ownStock 就重复复制一份到 ownStock（会造成线索数量虚增）
            Object[] found = findClueInStocks(node, clueId);
            if (found != null) {
                JSONObject c = (JSONObject) found[2];
                c.put("inUse", 0);
            } else {
                // 极端情况下（历史脏数据）两个库存都没有这条线索，才补一条回 ownStock
                JSONArray fallbackStock = clueStockOf(node, "ownStock");
                JSONObject clue = new JSONObject(true);
                clue.put("id", clueId);
                clue.put("type", type);
                clue.put("inUse", 0);
                clue.put("ts", ArknightsApplication.getTimestamp());
                fallbackStock.add(clue);
            }
            userDao.setUserData(account.getUid(), userData);
            JSONObject result = clueResult(userData, building, false, false);
            // 官服抓包（007_45）：必须用 deleted 告诉客户端板上这个阵营的线索被移除了，
            // 否则客户端深合并后还会一直显示。
            JSONArray removed = new JSONArray();
            removed.add(type);
            addDeletedBoard(result, (String) hit[0], removed);
            return result;
        }
    }

    @PostMapping(value = {"/sendClue", "/sendClueAuto"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject sendClue(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        String friendId = jsonBody.getString("friendId");
        String clueId = jsonBody.getString("clueId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/sendClue friendId=" + friendId + " clueId=" + clueId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            // 正在线索板上使用的线索不能寄出
            if (clueOnBoard(node, clueId)) {
                bad.put("result", 1);
                bad.put("error", "该线索正在线索板上使用，不能寄出: " + clueId);
                return bad;
            }
            JSONArray ownStock = node.getJSONArray("ownStock");
            boolean removed = false;
            if (ownStock != null && clueId != null) {
                for (int i = 0; i < ownStock.size(); i++) {
                    JSONObject c = ownStock.getJSONObject(i);
                    if (c != null && clueId.equals(c.getString("id"))) {
                        ownStock.remove(i);
                        removed = true;
                        break;
                    }
                }
            }
            if (!removed) {
                bad.put("result", 1);
                bad.put("error", "线索不在库存: " + clueId);
                return bad;
            }
            JSONObject socialReward = node.getJSONObject("socialReward");
            if (socialReward == null) {
                socialReward = new JSONObject(true);
                socialReward.put("daily", 0);
                socialReward.put("search", 0);
                node.put("socialReward", socialReward);
            }
            socialReward.put("search", socialReward.getIntValue("search") + 20);
            // 真正投递到好友会客室的 receiveStock（原来只扣自己库存，好友永远收不到）
            try {
                List<Account> friendAccounts = userDao.queryAccountByUid(Long.parseLong(friendId));
                if (!friendAccounts.isEmpty()) {
                    Account friend = friendAccounts.get(0);
                    JSONObject friendData = JSON.parseObject(friend.getUser());
                    Object[] fhit = meetingSlot(friendData.getJSONObject("building"));
                    if (fhit != null) {
                        JSONObject fnode = (JSONObject) fhit[1];
                        JSONArray recv = fnode.getJSONArray("receiveStock");
                        if (recv == null) {
                            recv = new JSONArray();
                            fnode.put("receiveStock", recv);
                        }
                        JSONObject item = new JSONObject(true);
                        item.put("id", clueId);
                        item.put("uid", account.getUid());
                        JSONObject status = userData.getJSONObject("status");
                        item.put("nickName", status == null ? "" : status.getString("nickName"));
                        item.put("nickNumber", status == null ? "" : status.getString("nickNumber"));
                        item.put("ts", ArknightsApplication.getTimestamp());
                        recv.add(item);
                        userDao.setUserData(friend.getUid(), friendData);
                        ArknightsApplication.LOGGER.info("[building] sendClue 已投递 {} → 好友 {}",
                                clueId, friendId);
                    } else {
                        ArknightsApplication.LOGGER.warn("[building] sendClue 好友 {} 没有会客室，投递跳过", friendId);
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[building] sendClue 投递失败: {}", e.toString());
            }
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "SendClue", 1);
            JSONObject result = clueResult(userData, building, true, true);
            JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            if (userData.getJSONObject("status") != null) {
                modified.put("status", userData.getJSONObject("status"));
            }
            // 实时重算任务并把 mission/openServerV3 增量带给客户端（必须在落库之前）
            com.hypergryph.arknights.core.function.MissionHelper
                    .syncAndPutDelta(userData, modified, missionSnap);
            userDao.setUserData(account.getUid(), userData);
            return result;
        }
    }

    @PostMapping(value = {"/receiveClueToStock"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject receiveClueToStock(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        JSONArray clues = jsonBody.getJSONArray("clues");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/receiveClueToStock");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONArray receiveStock = node.getJSONArray("receiveStock");
            JSONArray ownStock = node.getJSONArray("ownStock");
            if (ownStock == null) {
                ownStock = new JSONArray();
                node.put("ownStock", ownStock);
            }
            if (receiveStock != null && clues != null) {
                for (int i = 0; i < clues.size(); i++) {
                    String id = clues.getString(i);
                    for (int k = 0; k < receiveStock.size(); k++) {
                        JSONObject c = receiveStock.getJSONObject(k);
                        if (c != null && id != null && id.equals(c.getString("id"))) {
                            receiveStock.remove(k);
                            ownStock.add(c);
                            break;
                        }
                    }
                }
            }
            userDao.setUserData(account.getUid(), userData);
            JSONObject result = clueResult(userData, building, true, true);
            JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            if (userData.getJSONObject("status") != null) {
                modified.put("status", userData.getJSONObject("status"));
            }
            return result;
        }
    }

    @PostMapping(value = {"/getDailyClue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getDailyClue(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/getDailyClue");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONArray ownStock = node.getJSONArray("ownStock");
            if (ownStock == null) {
                ownStock = new JSONArray();
                node.put("ownStock", ownStock);
            }
            // 手动领取每日线索：把 dailyReward 里待领的那条移进库存
            Object pendingRaw = node.get("dailyReward");
            JSONObject pending = pendingRaw instanceof JSONObject ? (JSONObject) pendingRaw : null;
            if (pending == null || pending.isEmpty()) {
                JSONObject no = new JSONObject(true);
                no.put("result", 1);
                no.put("error", "今日会客室线索还没产出或已领取");
                return no;
            }
            ownStock.add(pending);
            node.put("dailyReward", null);
            long now = ArknightsApplication.getTimestamp();
            node.put("clueProduceTs", dailyResetTs(now));
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] 领取每日线索 {} {} -> ownStock {}",
                    pending.getString("type"), pending.getString("id"), ownStock.size());
            return clueResult(userData, building, true, true);
        }
    }

    @PostMapping(value = {"/getMeetingroomReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getMeetingroomReward(@RequestHeader(value = "secret", required = false) String secret,
                                           @RequestBody JSONObject jsonBody,
                                           HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/getMeetingroomReward");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONArray types = jsonBody.getJSONArray("type");
            if (types == null && jsonBody.containsKey("type")) {
                types = new JSONArray();
                types.add(jsonBody.getIntValue("type"));
            }
            int n = types == null || types.isEmpty() ? 1 : types.size();
            JSONObject status = userData.getJSONObject("status");
            int gain = 20 * n;
            if (status != null) {
                status.put("socialPoint", status.getIntValue("socialPoint") + gain);
            }
            JSONObject socialReward = node.getJSONObject("socialReward");
            if (socialReward != null) {
                socialReward.put("search", 0);
                socialReward.put("daily", 0);
            }
            JSONArray arr = new JSONArray();
            for (int i = 0; i < n; i++) {
                JSONObject rw = new JSONObject(true);
                rw.put("id", "SOCIAL_PT");
                rw.put("type", "SOCIAL_PT");
                rw.put("count", 20);
                arr.add(rw);
            }
            userDao.setUserData(account.getUid(), userData);
            JSONObject result = clueResult(userData, building, true, true);
            JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            if (status != null) {
                JSONObject statusDelta = new JSONObject(true);
                statusDelta.put("socialPoint", status.getIntValue("socialPoint"));
                modified.put("status", statusDelta);
            }
            result.put("rewards", arr);
            return result;
        }
    }

    @PostMapping(value = {"/confirmMessageBoardReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmMessageBoardReward(@RequestHeader(value = "secret", required = false) String secret,
                                                @RequestBody JSONObject jsonBody,
                                                HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request) + "] /building/confirmMessageBoardReward");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject status = userData.getJSONObject("status");
            // 留言板奖励：按「已来访但还没领过奖励」的访客数 ×30 社交点数（不是线索板）
            int visitors;
            try {
                visitors = com.hypergryph.arknights.core.dao.visitDao.countUnclaimed(account.getUid());
            } catch (Exception e) {
                visitors = messageBoardVisitors(userData);
            }
            int gain = 30 * Math.max(1, visitors);
            if (status != null) {
                status.put("socialPoint", status.getIntValue("socialPoint") + gain);
            }
            try {
                com.hypergryph.arknights.core.dao.visitDao.markClaimed(account.getUid());
            } catch (Exception ignored) {
            }
            Object[] hit = meetingSlot(building);
            if (hit != null) {
                JSONObject node = (JSONObject) hit[1];
                JSONObject leave = node.getJSONObject("messageLeave");
                if (leave != null) {
                    JSONObject sp = leave.getJSONObject("sp");
                    if (sp == null) {
                        sp = new JSONObject(true);
                        sp.put("lastWeek", 0);
                        sp.put("lastWeekSum", 0);
                        sp.put("thisWeek", 0);
                        sp.put("thisWeekSum", 0);
                        leave.put("sp", sp);
                    }
                    sp.put("thisWeek", 0);
                    sp.put("lastWeek", 0);
                    sp.put("thisWeekSum", sp.getIntValue("thisWeekSum") + gain);
                    ((JSONObject) hit[1]).put("received", 1);
                }
            }
            userDao.setUserData(account.getUid(), userData);
            JSONArray reward = new JSONArray();
            JSONObject rw = new JSONObject(true);
            rw.put("type", "SOCIAL_PT");
            rw.put("id", "SOCIAL_PT");
            rw.put("count", gain);
            reward.add(rw);
            JSONObject result = clueResult(userData, building, true, true);
            JSONObject modified = result.getJSONObject("playerDataDelta").getJSONObject("modified");
            if (status != null) {
                JSONObject statusDelta = new JSONObject(true);
                statusDelta.put("socialPoint", status.getIntValue("socialPoint"));
                modified.put("status", statusDelta);
            }
            result.put("reward", reward);
            ArknightsApplication.LOGGER.info("[building] 留言板奖励领取：访客 {} 人 → 社交点数 +{}", visitors, gain);
            return result;
        }
    }

    private static int messageBoardVisitors(JSONObject userData) {
        if (userData == null) {
            return 1;
        }
        Object[] hit = meetingSlot(userData.getJSONObject("building"));
        if (hit == null) {
            return 1;
        }
        JSONObject node = (JSONObject) hit[1];
        JSONObject leave = node.getJSONObject("messageLeave");
        JSONObject sp = leave == null ? null : leave.getJSONObject("sp");
        int n = sp == null ? 0 : sp.getIntValue("thisWeek");
        return n <= 0 ? 1 : n;
    }

    @PostMapping(value = {"/deleteOwnClue", "/deleteReceiveClue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject deleteClue(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        String clueId = jsonBody.getString("clueId");
        if (clueId == null) {
            clueId = jsonBody.getString("id");
        }
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/deleteClue clueId=" + clueId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = meetingSlot(building);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "没有会客室");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            for (String key : new String[]{"ownStock", "receiveStock"}) {
                JSONArray stock = node.getJSONArray(key);
                if (stock == null) {
                    continue;
                }
                for (int i = stock.size() - 1; i >= 0; i--) {
                    JSONObject c = stock.getJSONObject(i);
                    if (c != null && clueId != null && clueId.equals(c.getString("id"))) {
                        stock.remove(i);
                    }
                }
            }
            userDao.setUserData(account.getUid(), userData);
            return clueResult(userData, building, true, true);
        }
    }

    private static JSONObject buildingForDelta(JSONObject building) {
        JSONObject out = new JSONObject(true);
        out.put("roomSlots", building.getJSONObject("roomSlots"));
        out.put("rooms", building.getJSONObject("rooms"));
        out.put("chars", building.getJSONObject("chars"));
        out.put("status", building.getJSONObject("status"));
        return out;
    }

    @PostMapping(
            value = {"/buildRoom"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject buildRoom(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String roomSlotId = jsonBody.getString("roomSlotId");
        String roomId = jsonBody.getString("roomId");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/buildRoom slot={} room={}", roomSlotId, roomId);

        JSONObject result = new JSONObject(true);
        result.put("alert", new JSONArray());

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            result.put("result", 400);
            return result;
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            result.put("result", 2);
            result.put("error", "account check failed");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            result.put("result", 403);
            return result;
        }

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject roomSlots = building.getJSONObject("roomSlots");
            JSONObject rooms = building.getJSONObject("rooms");
            if (rooms == null) {
                rooms = new JSONObject(true);
                building.put("rooms", rooms);
            }

            loadLayout();

            JSONObject slotDef = LAYOUT_SLOTS.getJSONObject(roomSlotId);
            if (slotDef == null) {
                result.put("result", 1);
                result.put("error", "unknown roomSlotId: " + roomSlotId);
                return result;
            }
            JSONObject slot = roomSlots.getJSONObject(roomSlotId);
            if (slot == null) {
                result.put("result", 1);
                result.put("error", "roomSlot not cleaned yet: " + roomSlotId);
                return result;
            }
            if (slot.getIntValue("state") != 0) {
                result.put("result", 1);
                result.put("error", "roomSlot is not empty: " + roomSlotId);
                return result;
            }

            JSONObject roomDef = ROOMS_TABLE.getJSONObject(roomId);
            if (roomDef == null) {
                result.put("result", 1);
                result.put("error", "unknown roomId: " + roomId);
                return result;
            }
            String slotCategory = slotDef.getString("category");
            String roomCategory = roomDef.getString("category");
            if (slotCategory == null || !slotCategory.equals(roomCategory)) {
                result.put("result", 1);
                result.put("error", "roomId " + roomId + "(" + roomCategory + ") 不能建在 " + slotCategory + " ?");
                return result;
            }

            boolean lenient = true;
            try {
                lenient = ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug");
            } catch (Exception ignored) {
            }

            int maxCount = roomDef.getIntValue("maxCount");
            int existing = roomCountOfType(rooms, roomId);
            if (maxCount >= 0 && existing >= maxCount) {
                result.put("result", 1);
                result.put("error", "room count limit reached: " + roomId + " max=" + maxCount);
                return result;
            }

            JSONArray phases = roomDef.getJSONArray("phases");
            JSONObject phase0 = (phases == null || phases.isEmpty()) ? null : phases.getJSONObject(0);
            if (phase0 == null) {
                result.put("result", 1);
                result.put("error", "room has no phases: " + roomId);
                return result;
            }

            String unlockCondId = phase0.getString("unlockCondId");
            JSONObject condDef = (unlockCondId == null) ? null : ROOM_UNLOCK_CONDS.getJSONObject(unlockCondId);
            String condFail = null;
            if (condDef != null) {
                JSONObject byNum = condDef.getJSONObject("number");
                JSONObject cond = byNum == null ? null : byNum.getJSONObject(String.valueOf(existing + 1));
                if (cond != null && cond.getIntValue("count") > 0) {
                    String needType = cond.getString("type");
                    int needLevel = cond.getIntValue("level");
                    int needCount = cond.getIntValue("count");
                    int have = countRoomAtLeastLevel(roomSlots, rooms, needType, needLevel);
                    if (have < needCount) {
                        condFail = "??" + needCount + " ?" + needType + " 等级>=" + needLevel + "，当前" + have;
                    }
                }
            }
            if (condFail != null) {
                if (!lenient) {
                    result.put("result", 1);
                    result.put("error", condFail);
                    return result;
                }
                ArknightsApplication.LOGGER.warn("[buildRoom] 解锁条件不足但 debug 放行: {}", condFail);
            }

            JSONObject buildCost = phase0.getJSONObject("buildCost");
            JSONArray costItems = new JSONArray();
            int costLabor = 0;
            if (buildCost != null) {
                JSONArray items = buildCost.getJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.size(); i++) {
                        costItems.add(items.getJSONObject(i));
                    }
                }
                costLabor = buildCost.getIntValue("labor");
            }

            JSONObject inventory = userData.getJSONObject("inventory");
            if (inventory == null) {
                inventory = new JSONObject(true);
                userData.put("inventory", inventory);
            }
            for (int i = 0; i < costItems.size(); i++) {
                JSONObject it = costItems.getJSONObject(i);
                if (inventory.getIntValue(it.getString("id")) < it.getIntValue("count")) {
                    if (!lenient) {
                        result.put("result", 1);
                        result.put("error", "not enough material: " + it.getString("id"));
                        return result;
                    }
                    ArknightsApplication.LOGGER.warn("[buildRoom] 材料不足但 debug 放行: {}", it);
                }
            }

            long now = ArknightsApplication.getTimestamp();
            JSONObject laborDelta = null;
            if (costLabor > 0) {
                JSONObject labor = building.getJSONObject("status").getJSONObject("labor");
                int have = labor.getIntValue("value");
                if (have < costLabor) {
                    if (!lenient) {
                        result.put("result", 1);
                        result.put("error", "not enough drone");
                        return result;
                    }
                    ArknightsApplication.LOGGER.warn("[buildRoom] 无人机不足但 debug 放行: need={} have={}", costLabor, have);
                }
                int left = Math.max(0, have - costLabor);
                labor.put("value", left);
                laborDelta = new JSONObject(true);
                laborDelta.put("value", left);
            }

            JSONObject inventoryDelta = new JSONObject(true);
            for (int i = 0; i < costItems.size(); i++) {
                JSONObject it = costItems.getJSONObject(i);
                String id = it.getString("id");
                int left = Math.max(0, inventory.getIntValue(id) - it.getIntValue("count"));
                inventory.put(id, left);
                inventoryDelta.put(id, left);
            }

            int buildTime = buildCost == null ? 0 : buildCost.getIntValue("time");
            if (buildTime > 0) {
                slot.put("level", 0);
                slot.put("state", 1);
                slot.put("completeConstructTime", now + buildTime);
            } else {
                slot.put("level", 1);
                slot.put("state", 2);
                slot.put("completeConstructTime", -1);
            }
            slot.put("roomId", roomId);
            // 建成的房间按 maxStationedNum 补齐 -1 占位（宿舍空床位/排班下标才对得上）
            normalizeSlotCharInstIds(slot, roomId);

            JSONObject typeBucket = rooms.getJSONObject(roomId);
            if (typeBucket == null) {
                typeBucket = new JSONObject(true);
                rooms.put(roomId, typeBucket);
            }
            JSONObject roomData = defaultRoomData(roomId, Math.max(1, slot.getIntValue("level")), now);
            typeBucket.put(roomSlotId, roomData);

            userDao.setUserData(account.getUid(), userData);

            JSONObject slotsDelta = new JSONObject(true);
            slotsDelta.put(roomSlotId, slot.clone());

            JSONObject roomsDelta = new JSONObject(true);
            JSONObject typeDelta = new JSONObject(true);
            typeDelta.put(roomSlotId, roomData.clone());
            roomsDelta.put(roomId, typeDelta);

            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("roomSlots", slotsDelta);
            buildingDelta.put("rooms", roomsDelta);
            if (laborDelta != null) {
                JSONObject statusDelta = new JSONObject(true);
                statusDelta.put("labor", laborDelta);
                buildingDelta.put("status", statusDelta);
            }

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            if (!inventoryDelta.isEmpty()) {
                modified.put("inventory", inventoryDelta);
            }

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("result", 0);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[buildRoom] {} 建成 {}（消耗 {}，labor {}，{} {}）",
                    roomSlotId, roomId, costItems, costLabor, existing + 1);
            return result;
        }
    }

    /** 信赖点上限（官服实测满值 25570） */
    private static final int FAVOR_POINT_MAX = 25570;

    /**
     * 最近一个已过的信赖刷新点（东八区 04:00 / 16:00）。
     * 04:00 前算前一天 16:00，04:00~16:00 算当天 04:00，16:00 后算当天 16:00。
     */
    static long favorRefreshPoint(long now) {
        long dayStart = Math.floorDiv(now - 4 * 3600L, 86400L) * 86400L + 4 * 3600L;
        long evening = dayStart + 12 * 3600L;
        if (now >= evening) {
            return evening;
        }
        if (now >= dayStart) {
            return dayStart;
        }
        return evening - 86400L;
    }

    /** roomSlotId → 房间类型（CONTROL/DORMITORY/...），查不到返回 null */
    private static String roomIdOfSlot(JSONObject building, String roomSlotId) {
        JSONObject roomSlots = building == null ? null : building.getJSONObject("roomSlots");
        JSONObject slot = roomSlots == null ? null : roomSlots.getJSONObject(roomSlotId);
        return slot == null ? null : slot.getString("roomId");
    }

    /**
     * 生成信赖气泡（每个刷新点一次，未收取的会被覆盖）。
     * 数据来源：DORMITORY.<slot>.comfort 之和 = 总氛围。
     */
    static boolean refreshFavorBubbles(JSONObject building, long now) {
        if (building == null) {
            return false;
        }
        JSONObject chars = building.getJSONObject("chars");
        JSONObject rooms = building.getJSONObject("rooms");
        if (chars == null || chars.isEmpty() || rooms == null) {
            return false;
        }
        long point = favorRefreshPoint(now);
        JSONObject local = building.getJSONObject("localBuildingFavor");
        if (local == null) {
            local = new JSONObject(true);
            building.put("localBuildingFavor", local);
        }
        if (local.getLongValue("ts") >= point) {
            return false;
        }

        int totalAmbience = 0;
        int dormCount = 0;
        JSONObject dorm = rooms.getJSONObject("DORMITORY");
        if (dorm != null) {
            for (String slot : dorm.keySet()) {
                JSONObject node = dorm.getJSONObject(slot);
                if (node == null) {
                    continue;
                }
                totalAmbience += Math.max(0, node.getIntValue("comfort"));
                dormCount++;
            }
        }
        int avgAmbience = dormCount <= 0 ? 0 : totalAmbience / dormCount;
        int normalAdd = Math.min(100, totalAmbience * 100 / 20000);
        int controlAdd = Math.min(500, totalAmbience * 500 / 20000);
        int floorAdd = Math.min(125, avgAmbience * 125 / 5000);

        boolean changed = false;
        for (String key : chars.keySet()) {
            JSONObject c = chars.getJSONObject(key);
            if (c == null) {
                continue;
            }
            String roomSlotId = c.getString("roomSlotId");
            if (roomSlotId == null || roomSlotId.isEmpty()) {
                continue;
            }
            JSONObject bubble = c.getJSONObject("bubble");
            if (bubble == null) {
                bubble = new JSONObject(true);
                c.put("bubble", bubble);
            }
            if (normalAdd > 0) {
                bubble.put("normal", bubbleNode(normalAdd, now));
                changed = true;
            }
            // index >= 1 是副手（0 是房间负责人）
            if (c.getIntValue("index") >= 1) {
                String roomId = roomIdOfSlot(building, roomSlotId);
                int add = "CONTROL".equals(roomId) ? controlAdd : floorAdd;
                if (add > 0) {
                    bubble.put("assist", bubbleNode(add, now));
                    changed = true;
                }
            }
        }
        if (!changed) {
            // 空基建（没人进驻）就不算「已发过」：否则当天放进干员也不会再冒气泡
            ArknightsApplication.LOGGER.info("[building] 信赖刷新点 {}：无干员进驻，跳过", point);
            return false;
        }
        local.put("ts", point);
        ArknightsApplication.LOGGER.info(
                "[building] 信赖气泡刷新点 {}：总氛围 {}，normal={} control={} floor={}",
                point, totalAmbience, normalAdd, controlAdd, floorAdd);
        return true;
    }

    /** 取气泡里的可收取量（没有气泡返回 0） */
    private static int bubbleAdd(JSONObject bubble, String kind) {
        JSONObject node = bubble == null ? null : bubble.getJSONObject(kind);
        if (node == null) {
            return 0;
        }
        return Math.max(0, node.getIntValue("add"));
    }

    /** 清掉气泡，返回原本的可收取量 */
    private static int takeBubble(JSONObject bubble, String kind) {
        int add = bubbleAdd(bubble, kind);
        if (add > 0) {
            bubble.put(kind, bubbleNode(-1, 0));
        }
        return add;
    }

    /** 给干员加信赖：troop.chars.<instId> 与 troop.charGroup.<charId> 同步，封顶 25570 */
    private static void addFavorPoint(JSONObject userData, String instId, String charId, int add) {
        if (add <= 0) {
            return;
        }
        JSONObject troop = userData.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject charGroup = troop == null ? null : troop.getJSONObject("charGroup");
        if (chars != null) {
            JSONObject tc = chars.getJSONObject(instId);
            if (tc != null) {
                tc.put("favorPoint", Math.min(FAVOR_POINT_MAX, tc.getIntValue("favorPoint") + add));
            }
        }
        if (charGroup != null && charId != null) {
            JSONObject g = charGroup.getJSONObject(charId);
            if (g == null) {
                g = new JSONObject(true);
                charGroup.put(charId, g);
            }
            g.put("favorPoint", Math.min(FAVOR_POINT_MAX, g.getIntValue("favorPoint") + add));
        }
    }

    /**
     * 补全干员基建气泡字段：客户端把缺失的 {@code bubble.private} 读成 0（空气泡约定是 -1），
     * 会误判成「有待确认的私人宿舍信赖」，右上角红点一直亮。
     * 返回是否发生了修补。
     */
    static boolean ensureAllCharBubbles(JSONObject building) {
        JSONObject chars = building == null ? null : building.getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (String key : chars.keySet()) {
            JSONObject c = chars.getJSONObject(key);
            if (c == null) {
                continue;
            }
            JSONObject bubble = c.getJSONObject("bubble");
            if (bubble == null) {
                bubble = new JSONObject(true);
                bubble.put("normal", bubbleNode(-1, 0));
                bubble.put("assist", bubbleNode(-1, 0));
                bubble.put("private", bubbleNode(-1, 0));
                c.put("bubble", bubble);
                changed = true;
            } else {
                for (String kind : new String[]{"normal", "assist", "private"}) {
                    if (!bubble.containsKey(kind) || bubble.getJSONObject(kind) == null) {
                        bubble.put(kind, bubbleNode(-1, 0));
                        changed = true;
                    }
                }
            }
            if (c.getJSONArray("privateRooms") == null) {
                c.put("privateRooms", new JSONArray());
                changed = true;
            }
        }
        return changed;
    }

    private static JSONObject bubbleNode(int add, long ts) {
        JSONObject b = new JSONObject(true);
        b.put("add", add);
        b.put("ts", ts);
        return b;
    }

    private static JSONObject defaultBuildingChar(String charId, long now) {
        JSONObject c = new JSONObject(true);
        c.put("charId", charId);
        c.put("lastApAddTime", now);
        c.put("ap", 8640000L);
        c.put("roomSlotId", "");
        c.put("index", -1);
        c.put("changeScale", 0);
        JSONObject bubble = new JSONObject(true);
        bubble.put("normal", bubbleNode(-1, 0));
        bubble.put("assist", bubbleNode(-1, 0));
        bubble.put("private", bubbleNode(-1, 0));
        c.put("bubble", bubble);
        c.put("workTime", 0);
        c.put("privateRooms", new JSONArray());
        return c;
    }

    @PostMapping(
            value = {"/assignChar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject assignChar(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String roomSlotId = jsonBody.getString("roomSlotId");
        JSONArray rawList = jsonBody.getJSONArray("charInstIdList");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/assignChar slot={} list={}", roomSlotId, rawList);

        JSONObject result = new JSONObject(true);
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            result.put("result", 400);
            return result;
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            result.put("result", 2);
            result.put("error", "account check failed");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            result.put("result", 403);
            return result;
        }

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject roomSlots = building.getJSONObject("roomSlots");
            JSONObject buildingChars = building.getJSONObject("chars");
            if (buildingChars == null) {
                buildingChars = new JSONObject(true);
                building.put("chars", buildingChars);
            }
            JSONObject troopChars = userData.getJSONObject("troop").getJSONObject("chars");

            loadLayout();

            if (roomSlotId == null || !roomSlots.containsKey(roomSlotId)) {
                result.put("result", 1);
                result.put("error", "unknown roomSlotId: " + roomSlotId);
                return result;
            }
            JSONObject slot = roomSlots.getJSONObject(roomSlotId);
            if (slot.getIntValue("state") != 2) {
                result.put("result", 1);
                result.put("error", "roomSlot is not built: " + roomSlotId);
                return result;
            }
            // 先自愈本槽位 charInstIds 占位（老存档空数组 [] → -1 占位），
            // 再把离线期间的心情/气泡结算到 now，然后才改排班；
            // 顺序反了会让新房间速率按旧 lastApAddTime 补算整段离线时间。
            String roomId = slot.getString("roomId");
            long now = ArknightsApplication.getTimestamp();
            normalizeSlotCharInstIds(slot, roomId);
            // 时间推进前后快照 building.chars：同刻刷新的气泡/心情增量要一起下发（见方法末尾 diff）
            JSONObject charsBefore = snapshotChars(buildingChars);
            try {
                advanceBuildingTime(userData, now);
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[assignChar] 时间推进失败: {}", e.toString());
            }
            JSONObject roomDef = ROOMS_TABLE.getJSONObject(roomId);
            if (roomDef == null) {
                result.put("result", 1);
                result.put("error", "unknown roomId: " + roomId);
                return result;
            }

            int level = Math.max(1, slot.getIntValue("level"));
            JSONArray phases = roomDef.getJSONArray("phases");
            int capacity = 0;
            if (phases != null && phases.size() >= level) {
                capacity = phases.getJSONObject(level - 1).getIntValue("maxStationedNum");
            }

            List<Integer> wanted = new ArrayList<>();
            // **保留客户端传入的稀疏槽位下标**。
            // [[idA,-1,idC]] 表示第 2 号床位空着：-1 必须占住位置，不能过滤后压缩成 [[idA,idC]]，
            // 否则宿舍床位下标整体左移、排班会错位。非法/重复/未知的位置一律填 -1。
            JSONArray requested = new JSONArray();
            if (rawList != null) {
                for (int i = 0; i < rawList.size(); i++) {
                    Integer v = rawList.getInteger(i);
                    if (v != null && v > 0 && !wanted.contains(v)) {
                        wanted.add(v);
                        requested.add(v);
                    } else {
                        requested.add(-1);
                    }
                }
            }
            if (capacity > 0 && wanted.size() > capacity) {
                result.put("result", 1);
                result.put("error", "too many chars: " + wanted.size() + " > " + capacity);
                return result;
            }

            for (Integer instId : wanted) {
                if (!troopChars.containsKey(String.valueOf(instId))
                        && !buildingChars.containsKey(String.valueOf(instId))) {
                    result.put("result", 1);
                    result.put("error", "unknown charInstId: " + instId);
                    return result;
                }
            }

            JSONObject charsDelta = new JSONObject(true);
            JSONObject roomsBucket = building.getJSONObject("rooms");
            JSONObject roomNodes = roomsBucket == null ? null : roomsBucket.getJSONObject(roomId);
            JSONObject roomNode = roomNodes == null ? null : roomNodes.getJSONObject(roomSlotId);

            // 跨房间调动会同时改动「来源房间」和「目标房间」，以及（若涉及）两边的训练室节点。
            // 增量必须把这些全部带上，否则客户端合并后会保留来源占位 → 同一干员出现在两个房间（重复 key）。
            java.util.Set<String> touchedSlots = new java.util.LinkedHashSet<>();
            java.util.Set<String> touchedTraining = new java.util.LinkedHashSet<>();

            JSONArray oldIds = slot.getJSONArray("charInstIds");
        
            if (!wanted.isEmpty()) {
                for (String otherId : new ArrayList<>(roomSlots.keySet())) {
                    if (otherId.equals(roomSlotId)) {
                        continue;
                    }
                    JSONObject other = roomSlots.getJSONObject(otherId);
                    JSONArray otherChars = other == null ? null : other.getJSONArray("charInstIds");
                    if (otherChars == null) {
                        continue;
                    }
                    boolean touched = false;
                    for (int i = 0; i < otherChars.size(); i++) {
                        Integer v = otherChars.getInteger(i);
                        if (v != null && v > 0 && wanted.contains(v)) {
                            otherChars.set(i, -1);
                            touched = true;
                        }
                    }
                    if (touched) {
                        touchedSlots.add(otherId);
                        if ("TRAINING".equals(other.getString("roomId"))) {
                            clearTrainingChar(building, otherId, wanted);
                            touchedTraining.add(otherId);
                        }
                    }
                }
            }
            if (oldIds != null) {
                for (int i = 0; i < oldIds.size(); i++) {
                    Integer old = oldIds.getInteger(i);
                    if (old == null || old <= 0 || wanted.contains(old)) {
                        continue;
                    }
                    JSONObject c = buildingChars.getJSONObject(String.valueOf(old));
                    if (c != null) {
                        // 撤下变空闲时刷新 lastApAddTime（避免下次按旧时间补算），
                        // 并清掉残留的 bubble.normal —— 否则空闲干员身上挂着点不到的「幽灵气泡」
                        c.put("roomSlotId", "");
                        c.put("index", -1);
                        c.put("changeScale", 0);
                        c.put("lastApAddTime", now);
                        clearCharNormalBubble(c);
                        charsDelta.put(String.valueOf(old), c.clone());
                    }
                }
            }

            for (int i = 0; i < requested.size(); i++) {
                Integer instId = requested.getInteger(i);
                if (instId == null || instId <= 0) {
                    continue;       // 稀疏空槽：位置由 padded 里的 -1 占住，干员下标不压缩
                }
                String key = String.valueOf(instId);
                JSONObject c = buildingChars.getJSONObject(key);
                if (c == null) {
                    JSONObject troopChar = troopChars.getJSONObject(key);
                    c = defaultBuildingChar(troopChar.getString("charId"), now);
                    buildingChars.put(key, c);
                }
                c.put("roomSlotId", roomSlotId);
                c.put("index", i);
                // 进驻必须写**真实** changeScale（宿舍正回复 / 工作间负消耗），
                // 原来硬写 0 会让客户端一直显示「心情不变、设施停工」
                c.put("changeScale", calcCharChangeScale(c, slot, roomId, roomNode));
                c.put("lastApAddTime", now);
                charsDelta.put(key, c.clone());
            }

            JSONArray padded = new JSONArray();
            int size = capacity > 0 ? capacity : requested.size();
            for (int i = 0; i < size; i++) {
                Integer v = i < requested.size() ? requested.getInteger(i) : null;
                padded.add(v != null && v > 0 ? v : -1);
            }
            slot.put("charInstIds", padded);
            normalizeSlotCharInstIds(slot, roomId);
            touchedSlots.add(roomSlotId);

            JSONObject trainingRoomsDelta = null;
            if ("TRAINING".equals(roomId)) {
                JSONObject rooms = building.getJSONObject("rooms");
                if (rooms == null) {
                    rooms = new JSONObject(true);
                    building.put("rooms", rooms);
                }
                JSONObject bucket = rooms.getJSONObject("TRAINING");
                if (bucket == null) {
                    bucket = new JSONObject(true);
                    rooms.put("TRAINING", bucket);
                }
                JSONObject node = bucket.getJSONObject(roomSlotId);
                if (node == null) {
                    node = defaultRoomData("TRAINING", level, now);
                    bucket.put(roomSlotId, node);
                }
                JSONObject buff = node.getJSONObject("buff");
                if (buff == null) {
                    buff = new JSONObject(true);
                    node.put("buff", buff);
                }
                int trainerId = padded.size() > 0 ? padded.getIntValue(0) : -1;
                int traineeId = padded.size() > 1 ? padded.getIntValue(1) : -1;

                String trainerCharId = null;
                if (trainerId > 0) {
                    JSONObject tc = troopChars.getJSONObject(String.valueOf(trainerId));
                    if (tc != null) {
                        trainerCharId = tc.getString("charId");
                    }
                }
                // 换教官前先按「旧教官」的速度把这段时间结算掉，否则这段进度会被按新速度计价或直接吞掉
                advanceTraining(userData, node, now);

                double buffSpeed = trainingBuffSpeed(trainerCharId);
                buff.put("speed", buffSpeed);

                JSONObject trainee = node.getJSONObject("trainee");
                if (trainee == null) {
                    trainee = new JSONObject(true);
                    node.put("trainee", trainee);
                }
                int oldTrainee = trainee.getIntValue("charInstId");
                boolean trainingRunning = trainee.getIntValue("state") == 1;
                if (!trainingRunning || traineeId != oldTrainee || traineeId <= 0) {
                    trainee.put("charInstId", traineeId);
                    trainee.put("targetSkill", -1);
                    trainee.put("processPoint", 0);
                    trainee.put("state", traineeId > 0 ? 3 : 0);
                    node.put("state", 0);
                }
                trainee.put("speed", 1.0 + buffSpeed);

                JSONObject trainer = node.getJSONObject("trainer");
                if (trainer == null) {
                    trainer = new JSONObject(true);
                    node.put("trainer", trainer);
                }
                trainer.put("charInstId", trainerId);
                trainer.put("state", trainerId > 0 ? (trainee.getIntValue("state") == 1 ? 1 : 3) : 0);
                node.put("lastUpdateTime", now);

                touchedTraining.add(roomSlotId);
                ArknightsApplication.LOGGER.info("[assignChar] 训练室 {} 教练={} 学员={}",
                        roomSlotId, trainerId, traineeId);
            }

            // 把「同一刻 advanceBuildingTime 刷新出的气泡/心情变化」也纳入 charsDelta，
            // 否则这些干员不下发，客户端右上角的幽灵气泡状态不会刷新
            for (String key : new ArrayList<>(buildingChars.keySet())) {
                JSONObject c = buildingChars.getJSONObject(key);
                if (c == null) {
                    continue;
                }
                JSONObject before = charsBefore.getJSONObject(key);
                if (before == null || !before.equals(c)) {
                    charsDelta.put(key, c.clone());
                }
            }

            userDao.setUserData(account.getUid(), userData);

            JSONObject slotsDelta = new JSONObject(true);
            for (String id : touchedSlots) {
                JSONObject s0 = roomSlots.getJSONObject(id);
                if (s0 != null) {
                    slotsDelta.put(id, s0.clone());
                }
            }

            // 训练室节点：来源（被清空）与目标（换上新人）都要下发
            if (!touchedTraining.isEmpty()) {
                JSONObject rooms = building.getJSONObject("rooms");
                JSONObject bucket = rooms == null ? null : rooms.getJSONObject("TRAINING");
                if (bucket != null) {
                    JSONObject trainingDelta = new JSONObject(true);
                    for (String id : touchedTraining) {
                        JSONObject node0 = bucket.getJSONObject(id);
                        if (node0 != null) {
                            trainingDelta.put(id, node0.clone());
                        }
                    }
                    if (!trainingDelta.isEmpty()) {
                        JSONObject roomsDelta = new JSONObject(true);
                        roomsDelta.put("TRAINING", trainingDelta);
                        trainingRoomsDelta = roomsDelta;
                    }
                }
            }

            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("roomSlots", slotsDelta);
            if (trainingRoomsDelta != null) {
                buildingDelta.put("rooms", trainingRoomsDelta);
            }
            if (!charsDelta.isEmpty()) {
                buildingDelta.put("chars", charsDelta);
            }

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[assignChar] {} ({}) 上岗名单 ?{}（??{}?",
                    roomSlotId, roomId, padded, capacity);
            return result;
        }
    }

    @PostMapping(
            value = {"/changeManufactureSolution", "/changeManufact"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeManufactureSolution(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String roomSlotId = jsonBody.getString("roomSlotId");
        String targetFormulaId = jsonBody.getString("targetFormulaId");
        int solutionCount = jsonBody.getIntValue("solutionCount");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/changeManufactureSolution slot={} formula={} count={}",
                roomSlotId, targetFormulaId, solutionCount);

        JSONObject result = new JSONObject(true);
        result.put("change", false);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return withEmptyDelta(result);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return withEmptyDelta(result);
        }
        Account account = accounts.get(0);

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject rooms = building.getJSONObject("rooms");
            if (rooms == null) {
                rooms = new JSONObject(true);
                building.put("rooms", rooms);
            }
            JSONObject bucket = rooms.getJSONObject("MANUFACTURE");
            JSONObject node = bucket == null ? null : bucket.getJSONObject(roomSlotId);
            if (node == null) {
                result.put("error", "no MANUFACTURE room at " + roomSlotId);
                result.put("result", 1);
                return withEmptyDelta(result);
            }

            long now = ArknightsApplication.getTimestamp();
            node.put("formulaId", targetFormulaId);
            int cnt = solutionCount;
            if (cnt <= 0) {
                cnt = node.getIntValue("capacity");
                if (cnt <= 0) {
                    // 回退时也要含干员容量技能，否则换配方会把容量打回基础值
                    int slotLevel = Math.max(1, userData.getJSONObject("building")
                            .getJSONObject("roomSlots").getJSONObject(roomSlotId).getIntValue("level"));
                    cnt = manufactureCapacity(userData, roomSlotId, slotLevel);
                    node.put("capacity", cnt);
                }
            }
            node.put("remainSolutionCnt", cnt);
            node.put("state", 1);
            node.put("lastUpdateTime", now);

            JSONObject manuBuff = node.getJSONObject("buff");
            if (manuBuff == null) {
                manuBuff = new JSONObject(true);
                node.put("buff", manuBuff);
            }
            // 换配方后仍要保留干员技能与中枢全局加成（原先只写 ps-1.0 会把它们冲掉）
            manuBuff.put("speed", manufactureBuffSpeed(userData, roomSlotId, node));

            // 换配方 = 重新开始生产：重置进度并立刻重算 completeWorkTime，
            // 否则客户端仍按旧配方的完工时刻显示（切完配方不刷新）
            node.put("saveTime", 0);
            node.put("processPoint", 0);
            int manuLevel = Math.max(1, userData.getJSONObject("building")
                    .getJSONObject("roomSlots").getJSONObject(roomSlotId).getIntValue("level"));
            advanceManufacture(node, manuLevel, now);

            userDao.setUserData(account.getUid(), userData);

            JSONObject typeDelta = new JSONObject(true);
            typeDelta.put(roomSlotId, node.clone());
            JSONObject roomsDelta = new JSONObject(true);
            roomsDelta.put("MANUFACTURE", typeDelta);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("rooms", roomsDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("change", true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[changeManufactureSolution] {} 配方 → {}（数量 {}）", roomSlotId, targetFormulaId, solutionCount);
            return withEmptyDelta(result);
        }
    }
    
    @PostMapping(
            value = {"/deliveryOrder"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject deliveryOrder(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String slotId = jsonBody.getString("slotId");
        if (slotId == null) {
            slotId = jsonBody.getString("roomSlotId");
        }
        long orderId = jsonBody.getLongValue("orderId");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/deliveryOrder slot={} order={}", slotId, orderId);

        JSONObject result = new JSONObject(true);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            result.put("result", 400);
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            result.put("result", 2);
            return result;
        }
        Account account = accounts.get(0);

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject bucket = rooms == null ? null : rooms.getJSONObject("TRADING");
            JSONObject node = bucket == null ? null : bucket.getJSONObject(slotId);
            if (node == null) {
                result.put("result", 1);
                result.put("error", "no TRADING room at " + slotId);
                return result;
            }

            JSONArray stock = node.getJSONArray("stock");
            if (stock == null) {
                stock = new JSONArray();
                node.put("stock", stock);
            }

            int orderIndex = -1;
            JSONObject order = null;
            for (int i = 0; i < stock.size(); i++) {
                JSONObject o = stock.getJSONObject(i);
                if (o != null && o.getLongValue("instId") == orderId) {
                    order = o;
                    orderIndex = i;
                    break;
                }
            }
            if (order == null) {
                result.put("result", 1);
                result.put("error", "order not found: " + orderId);
                return result;
            }

            boolean lenient = true;
            try {
                lenient = ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug");
            } catch (Exception ignored) {
            }

            JSONObject inventory = userData.getJSONObject("inventory");
            if (inventory == null) {
                inventory = new JSONObject(true);
                userData.put("inventory", inventory);
            }
            JSONObject inventoryDelta = new JSONObject(true);
            JSONArray delivery = order.getJSONArray("delivery");
            if (delivery != null) {
                for (int i = 0; i < delivery.size(); i++) {
                    JSONObject d = delivery.getJSONObject(i);
                    String id = d.getString("id");
                    int need = d.getIntValue("count");
                    if (inventory.getIntValue(id) < need) {
                        if (!lenient) {
                            result.put("result", 1);
                            result.put("error", "not enough material: " + id);
                            return result;
                        }
                        ArknightsApplication.LOGGER.warn("[deliveryOrder] 材料不足但 debug 放行: {} need={} have={}",
                                id, need, inventory.getIntValue(id));
                    }
                    int left = Math.max(0, inventory.getIntValue(id) - need);
                    inventory.put(id, left);
                    inventoryDelta.put(id, left);
                }
            }

            JSONObject status = userData.getJSONObject("status");
            JSONObject statusDelta = new JSONObject(true);
            JSONObject gain = order.getJSONObject("gain");
            if (gain != null) {
                String type = gain.getString("type");
                String id = gain.getString("id");
                int count = gain.getIntValue("count");
                if ("GOLD".equals(type)) {
                    long gold = status.getLongValue("gold") + count;
                    status.put("gold", gold);
                    statusDelta.put("gold", gold);
                } else {
                    inventory.put(id, inventory.getIntValue(id) + count);
                    inventoryDelta.put(id, inventory.getIntValue(id));
                }
            }

            stock.remove(orderIndex);
            long tradeNow = ArknightsApplication.getTimestamp();
            node.put("lastUpdateTime", tradeNow);
            // 交付后必须立刻重算下一单：交空时 node 仍是 state=0/无 completeWorkTime，
            // 客户端会显示「空闲中 / 设施停工」，要等下一次 advanceBuildingTime 才恢复
            JSONObject tradeSlot = building.getJSONObject("roomSlots") == null ? null
                    : building.getJSONObject("roomSlots").getJSONObject(slotId);
            int tradeLevel = tradeSlot == null ? 1 : Math.max(1, tradeSlot.getIntValue("level"));
            advanceTrading(node, tradeLevel, tradeNow,
                    tradeSlot == null ? new JSONArray() : tradeSlot.getJSONArray("charInstIds"));

            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "DeliveryOrder", 1);
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            userDao.setUserData(account.getUid(), userData);

            JSONObject typeDelta = new JSONObject(true);
            typeDelta.put(slotId, node.clone());
            JSONObject roomsDelta = new JSONObject(true);
            roomsDelta.put("TRADING", typeDelta);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("rooms", roomsDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            if (!statusDelta.isEmpty()) {
                modified.put("status", statusDelta);
            }
            if (!inventoryDelta.isEmpty()) {
                modified.put("inventory", inventoryDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[deliveryOrder] {} 交付订单 {}，获得 {}，剩余 {}",
                    slotId, orderId, gain, stock.size());
            return result;
        }
    }

    @PostMapping(
            value = {"/deliveryBatchOrder", "/tradingDeliveryBatch"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject deliveryBatchOrder(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        JSONArray slotList = jsonBody.getJSONArray("slotList");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/deliveryBatchOrder slots={}", slotList);

        JSONObject result = new JSONObject(true);
        result.put("delivered", new JSONObject(true));

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            result.put("result", 400);
            return withEmptyDelta(result);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            result.put("result", 2);
            return withEmptyDelta(result);
        }
        Account account = accounts.get(0);

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject trading = rooms == null ? null : rooms.getJSONObject("TRADING");
            if (trading == null || trading.isEmpty()) {
                // 错误分支也要带顶层 result（官服客户端按 result 判定成败）
                result.put("result", 1);
                result.put("error", "no TRADING room");
                return withEmptyDelta(result);
            }

            JSONObject inventory = userData.getJSONObject("inventory");
            if (inventory == null) {
                inventory = new JSONObject(true);
                userData.put("inventory", inventory);
            }
            JSONObject status = userData.getJSONObject("status");

            boolean lenient = false;
            try {
                lenient = ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug");
            } catch (Exception ignored) {
            }

            List<String> targets = new ArrayList<>();
            if (slotList == null || slotList.isEmpty()) {
                targets.addAll(trading.keySet());
            } else {
                for (int i = 0; i < slotList.size(); i++) {
                    targets.add(slotList.getString(i));
                }
            }

            JSONObject delivered = new JSONObject(true);
            JSONObject inventoryDelta = new JSONObject(true);
            JSONObject statusDelta = new JSONObject(true);
            long goldDelta = 0;

            for (String slotId : targets) {
                JSONObject node = trading.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                JSONArray stock = node.getJSONArray("stock");
                if (stock == null || stock.isEmpty()) {
                    continue;
                }

                JSONArray remain = new JSONArray();
                JSONArray gains = new JSONArray();

                for (int i = 0; i < stock.size(); i++) {
                    JSONObject order = stock.getJSONObject(i);
                    if (order == null) {
                        continue;
                    }
                    JSONArray delivery = order.getJSONArray("delivery");
                    boolean affordable = true;
                    if (delivery != null) {
                        for (int j = 0; j < delivery.size(); j++) {
                            JSONObject d = delivery.getJSONObject(j);
                            if (inventory.getIntValue(d.getString("id")) < d.getIntValue("count")) {
                                affordable = false;
                                break;
                            }
                        }
                    }
                    if (!affordable && !lenient) {
                        remain.add(order);
                        continue;
                    }

                    if (delivery != null) {
                        for (int j = 0; j < delivery.size(); j++) {
                            JSONObject d = delivery.getJSONObject(j);
                            String id = d.getString("id");
                            int left = Math.max(0, inventory.getIntValue(id) - d.getIntValue("count"));
                            inventory.put(id, left);
                            inventoryDelta.put(id, left);
                        }
                    }
                    JSONObject gain = order.getJSONObject("gain");
                    if (gain != null) {
                        String type = gain.getString("type");
                        String id = gain.getString("id");
                        int count = gain.getIntValue("count");
                        if ("GOLD".equals(type)) {
                            goldDelta += count;
                        } else {
                            inventory.put(id, inventory.getIntValue(id) + count);
                            inventoryDelta.put(id, inventory.getIntValue(id));
                        }
                        JSONObject bundle = new JSONObject(true);
                        bundle.put("id", id);
                        bundle.put("type", type);
                        bundle.put("count", count);
                        gains.add(bundle);
                    }
                }

                node.put("stock", remain);
                // 不要 remove("completeWorkTime")：交空后要立刻重算下一单，否则一直显示停工
                long batchNow = ArknightsApplication.getTimestamp();
                node.put("lastUpdateTime", batchNow);
                JSONObject batchSlot = building.getJSONObject("roomSlots") == null ? null
                        : building.getJSONObject("roomSlots").getJSONObject(slotId);
                int batchLevel = batchSlot == null ? 1 : Math.max(1, batchSlot.getIntValue("level"));
                advanceTrading(node, batchLevel, batchNow,
                        batchSlot == null ? new JSONArray() : batchSlot.getJSONArray("charInstIds"));
                if (!gains.isEmpty()) {
                    delivered.put(slotId, gains);
                    // 批量交付也要推进贸易站任务：p0=1 订单数，p0=0/2 指定货物
                    com.hypergryph.arknights.core.function.MissionHelper
                            .addProgressFiltered(userData, "DeliveryOrder", "1", null, 1);
                    for (int g = 0; g < gains.size(); g++) {
                        JSONObject gain = gains.getJSONObject(g);
                        String gainId = gain.getString("id");
                        int gainCnt = gain.getIntValue("count");
                        com.hypergryph.arknights.core.function.MissionHelper
                                .addProgressFiltered(userData, "DeliveryOrder", "0", gainId, gainCnt);
                        com.hypergryph.arknights.core.function.MissionHelper
                                .addProgressFiltered(userData, "DeliveryOrder", "2", gainId, gainCnt);
                    }
                }
            }

            if (goldDelta > 0) {
                long gold = status.getLongValue("gold") + goldDelta;
                status.put("gold", gold);
                statusDelta.put("gold", gold);
            }

            JSONObject roomsDelta = new JSONObject(true);
            JSONObject tradingDelta = new JSONObject(true);
            for (String slotId : delivered.keySet()) {
                tradingDelta.put(slotId, trading.getJSONObject(slotId).clone());
            }
            if (!tradingDelta.isEmpty()) {
                roomsDelta.put("TRADING", tradingDelta);
            }
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("rooms", roomsDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            if (!statusDelta.isEmpty()) {
                modified.put("status", statusDelta);
            }
            if (!inventoryDelta.isEmpty()) {
                modified.put("inventory", inventoryDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmDeliv = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("delivered", delivered);
            result.put("playerDataDelta", playerDataDelta);
            // 一键交单成功响应必须有顶层 result: 0，
            // 缺这个字段客户端总览里的贸易站气泡会一直转圈/判定失败
            result.put("result", 0);
            if (pmDeliv != null && !pmDeliv.isEmpty()) {
                result.put("pushMessage", pmDeliv);
            }
            ArknightsApplication.LOGGER.info("[deliveryBatchOrder] 交付完成: {}（gold +{}?", delivered, goldDelta);
            return withEmptyDelta(result);
        }
    }

    @PostMapping(
            value = {"/settleManufacture", "/settleManufact"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject settleManufacture(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        JSONArray slotList = jsonBody.getJSONArray("roomSlotIdList");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /building/settleManufacture slots={}", slotList);

        JSONObject result = new JSONObject(true);
        result.put("supplement", 0);

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return withEmptyDelta(result);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return withEmptyDelta(result);
        }
        Account account = accounts.get(0);

        loadLayout();

        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject roomSlots = building.getJSONObject("roomSlots");
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject bucket = rooms == null ? null : rooms.getJSONObject("MANUFACTURE");
            if (bucket == null || bucket.isEmpty()) {
                // 无制造站：合法 200 早退，补 result:0 + 空增量
                result.put("result", 0);
                return withEmptyDelta(result);
            }

            JSONObject inventory = userData.getJSONObject("inventory");
            if (inventory == null) {
                inventory = new JSONObject(true);
                userData.put("inventory", inventory);
            }

            List<String> targets = new ArrayList<>();
            if (slotList == null || slotList.isEmpty()) {
                targets.addAll(bucket.keySet());
            } else {
                for (int i = 0; i < slotList.size(); i++) {
                    targets.add(slotList.getString(i));
                }
            }

            long now = ArknightsApplication.getTimestamp();
            JSONObject inventoryDelta = new JSONObject(true);
            JSONObject slotsDelta = new JSONObject(true);
            int totalCollected = 0;

            for (String slotId : targets) {
                JSONObject node = bucket.getJSONObject(slotId);
                if (node == null) {
                    continue;
                }
                JSONObject slot = roomSlots.getJSONObject(slotId);
                int level = slot == null ? 1 : Math.max(1, slot.getIntValue("level"));

                advanceManufacture(node, level, now);

                int out = node.getIntValue("outputSolutionCnt");
                if (out > 0) {
                    String itemId = null;
                    int perUnit = 1;
                    JSONObject formula = MANUFACT_FORMULAS.getJSONObject(node.getString("formulaId"));
                    if (formula != null) {
                        itemId = formula.getString("itemId");
                        perUnit = Math.max(1, formula.getIntValue("count"));
                    }
                    if (itemId != null) {
                        int add = out * perUnit;
                        totalCollected += add;
                        inventory.put(itemId, inventory.getIntValue(itemId) + add);
                        inventoryDelta.put(itemId, inventory.getIntValue(itemId));
                        ArknightsApplication.LOGGER.info("[settleManufacture] {} 收取 {} ×{}", slotId, itemId, add);
                        // p0="1" 收集次数 +1；p0="0"/"2" 指定物品数量 +add（按产物 itemId 过滤）
                        com.hypergryph.arknights.core.function.MissionHelper
                                .addProgressFiltered(userData, "ManufactureItem", "1", null, 1);
                        com.hypergryph.arknights.core.function.MissionHelper
                                .addProgressFiltered(userData, "ManufactureItem", "0", itemId, add);
                        com.hypergryph.arknights.core.function.MissionHelper
                                .addProgressFiltered(userData, "ManufactureItem", "2", itemId, add);
                    }
                    node.put("outputSolutionCnt", 0);
                }

                if (node.getIntValue("remainSolutionCnt") > 0 && node.getIntValue("state") == 0) {
                    node.put("state", 1);           // RUN
                    node.put("lastUpdateTime", now);
                }
                slotsDelta.put(slotId, node.clone());
            }

            JSONObject typeDelta = new JSONObject(true);
            typeDelta.put("MANUFACTURE", slotsDelta);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("rooms", typeDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            if (!inventoryDelta.isEmpty()) {
                modified.put("inventory", inventoryDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmManu = null;
            if (totalCollected > 0) {
                pmManu = com.hypergryph.arknights.core.function.MedalHelper
                        .onManufactureProduce(userData, totalCollected, modified, null);
            }
            pmManu = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, pmManu);
            userDao.setUserData(account.getUid(), userData);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("playerDataDelta", playerDataDelta);
            if (pmManu != null && !pmManu.isEmpty()) {
                result.put("pushMessage", pmManu);
            }
            return withEmptyDelta(result);
        }
    }

    @PostMapping(value = {"/workshopSynthesis"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject workshopSynthesis(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/workshopSynthesis formulaId="
                + jsonBody.getString("formulaId") + " times=" + jsonBody.getIntValue("times"));
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        String formulaId = jsonBody.getString("formulaId");
        int times = Math.max(1, jsonBody.getIntValue("times"));
        JSONObject formula = WORKSHOP_FORMULAS.getJSONObject(formulaId);
        if (formula == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "?加工配方: " + formulaId);
            return bad;
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject inventory = userData.getJSONObject("inventory");
            JSONObject status = userData.getJSONObject("status");

            JSONArray costs = formula.getJSONArray("costs");
            List<String> lack = new ArrayList<>();
            if (costs != null) {
                for (int i = 0; i < costs.size(); i++) {
                    JSONObject c = costs.getJSONObject(i);
                    String id = c.getString("id");
                    int need = c.getIntValue("count") * times;
                    int have = inventory.getIntValue(id);
                    if (have < need) {
                        lack.add("材料 " + id + " ??" + need + " ? " + have);
                    }
                }
            }
            long goldCost = (long) formula.getIntValue("goldCost") * times;
            if (status.getLongValue("gold") < goldCost) {
                lack.add("龙门币不足" + goldCost + " ? " + status.getLongValue("gold"));
            }
            if (!lack.isEmpty()) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "材料不足: " + String.join("?", lack));
                return bad;
            }

            JSONObject inventoryDelta = new JSONObject(true);
            if (costs != null) {
                for (int i = 0; i < costs.size(); i++) {
                    JSONObject c = costs.getJSONObject(i);
                    String id = c.getString("id");
                    int left = Math.max(0, inventory.getIntValue(id) - c.getIntValue("count") * times);
                    inventory.put(id, left);
                    inventoryDelta.put(id, left);
                }
            }
            long goldLeft = status.getLongValue("gold") - goldCost;
            status.put("gold", goldLeft);

            String itemId = formula.getString("itemId");
            int outCount = Math.max(1, formula.getIntValue("count")) * times;
            int newOut = inventory.getIntValue(itemId) + outCount;
            inventory.put(itemId, newOut);
            inventoryDelta.put(itemId, newOut);

            // 官服契约：results 是单个 ItemBundle 对象（不是数组），额外产出才放 additional[]
            JSONObject main = new JSONObject(true);
            main.put("type", "MATERIAL");
            main.put("id", itemId);
            main.put("count", outCount);

            JSONArray additional = new JSONArray();
            double rate = formula.getDoubleValue("extraOutcomeRate");
            JSONArray groups = formula.getJSONArray("extraOutcomeGroup");
            // 加工站干员技能提高额外产出概率（官方语义：在基础概率上叠加百分比加成）
            String workshopSlot = null;
            JSONObject buildingNode = userData.getJSONObject("building");
            JSONObject bSlots = buildingNode == null ? null : buildingNode.getJSONObject("roomSlots");
            if (bSlots != null) {
                for (String sid : bSlots.keySet()) {
                    JSONObject s = bSlots.getJSONObject(sid);
                    if (s != null && "WORKSHOP".equals(s.getString("roomId")) && s.getIntValue("state") == 2) {
                        workshopSlot = sid;
                        break;
                    }
                }
            }
            double workshopBonus = workshopSlot == null ? 0
                    : roomCharBuffSpeed(userData, bSlots, workshopSlot, "WORKSHOP");
            final double effRate = workshopExtraRate(rate, workshopBonus);
            if (groups != null && !groups.isEmpty() && effRate > 0) {
                for (int t = 0; t < times; t++) {
                    if (Math.random() >= effRate) {
                        continue;
                    }
                    JSONObject pick = groups.getJSONObject((int) (Math.random() * groups.size()));
                    String extraId = pick.getString("itemId");
                    int extraCount = Math.max(1, pick.getIntValue("itemCount"));
                    int after = inventory.getIntValue(extraId) + extraCount;
                    inventory.put(extraId, after);
                    inventoryDelta.put(extraId, after);
                    JSONObject bundle = new JSONObject(true);
                    bundle.put("id", extraId);
                    bundle.put("type", "MATERIAL");
                    bundle.put("count", extraCount);
                    additional.add(bundle);
                }
            }
            if (workshopBonus > 0) {
                ArknightsApplication.LOGGER.info("[building] 加工站干员加成 +{}% → 额外产出概率 {}% → {}%",
                        Math.round(workshopBonus * 100), Math.round(rate * 100), Math.round(effRate * 100));
            }

            // 加工站任务埋点：param = [0, 需要数量, 物品ID] → 按物品 ID 过滤后累加实际产出
            com.hypergryph.arknights.core.function.MissionHelper.addProgressFiltered(
                    userData, "WorkshopSynthesis", null, itemId, Math.max(1, outCount));
            // 只有真的掉了额外产出才计数（原先无条件 +1）
            if (!additional.isEmpty()) {
                com.hypergryph.arknights.core.function.MissionHelper.addProgressFiltered(
                        userData, "WorkshopExBonus", null, null, additional.size());
            }

            // ===== 加工站：扣驻派干员 AP（心情） =====
            // 官方 building_data.json workshopFormulas[formulaId].apCost 是每加工一次的 AP 消耗
            // （公式 2/4 = 720000 = 2 点；抓包 2612201656 036-09：formula 4 ×3 → 6点→0 点 ✓）
            // AP 不够时照样能加工，钳到 0（官方 036-10/11 在 ap=0 时仍成功）。
            int apCostUnit = formula.getIntValue("apCost");
            if (apCostUnit > 0 && workshopSlot != null && bSlots != null) {
                JSONObject ws = bSlots.getJSONObject(workshopSlot);
                JSONArray wsIds = ws == null ? null : ws.getJSONArray("charInstIds");
                JSONObject bchars = buildingNode == null ? null : buildingNode.getJSONObject("chars");
                if (wsIds != null && bchars != null) {
                    long nowAp = ArknightsApplication.getTimestamp();
                    long apCostTotal = (long) apCostUnit * times;
                    for (int i = 0; i < wsIds.size(); i++) {
                        int instId = wsIds.getIntValue(i);
                        if (instId <= 0) {
                            continue;
                        }
                        JSONObject bc = bchars.getJSONObject(String.valueOf(instId));
                        if (bc == null) {
                            continue;
                        }
                        int beforeAp = bc.containsKey("ap") ? bc.getIntValue("ap") : CHAR_AP_MAX;
                        int afterAp = (int) Math.max(0L, beforeAp - apCostTotal);
                        bc.put("ap", afterAp);
                        bc.put("lastApAddTime", nowAp);
                        ArknightsApplication.LOGGER.info("[building] 加工站干员 {} AP {}→{}（-{} 单位，times={}）",
                                instId, beforeAp, afterAp, apCostTotal, times);
                        break;
                    }
                }
            }

            JSONObject modified = new JSONObject(true);
            modified.put("inventory", inventoryDelta);
            JSONObject statusDelta = new JSONObject(true);
            statusDelta.put("gold", goldLeft);
            modified.put("status", statusDelta);
            // 官服响应里 modified.building 带 roomSlots/rooms/chars/status（含干员 AP 变化）+ event.building
            if (buildingNode != null) {
                modified.put("building", buildingForDelta(buildingNode));
                JSONObject ev2 = userData.getJSONObject("event");
                JSONObject evDelta = new JSONObject(true);
                evDelta.put("building", ev2 == null ? 0L : ev2.getLongValue("building"));
                modified.put("event", evDelta);
            }

            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmWork = com.hypergryph.arknights.core.function.MedalHelper
                    .onWorkshopEvolveSynthesis(userData, formulaId, modified, null);
            pmWork = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, pmWork);
            userDao.setUserData(account.getUid(), userData);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("results", main);
            result.put("additional", additional);
            result.put("recoverCost", 0);
            result.put("playerDataDelta", playerDataDelta);
            if (pmWork != null && !pmWork.isEmpty()) {
                result.put("pushMessage", pmWork);
            }
            ArknightsApplication.LOGGER.info("[building] 加工 {} ×{} → {}×{}，额外产出 {} 总龙门币 -{}",
                    formulaId, times, itemId, outCount, additional.size(), goldCost);
            return result;
        }
    }

    @PostMapping(value = {"/changeDiySolution"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject changeDiySolution(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String roomSlotId = jsonBody.getString("roomSlotId");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/changeDiySolution slot=" + roomSlotId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject slot = slots == null ? null : slots.getJSONObject(roomSlotId);
            if (slot == null || slot.getIntValue("state") != 2) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + roomSlotId);
                return bad;
            }
            String roomType = slot.getString("roomId");
            int level = Math.max(1, slot.getIntValue("level"));
            JSONObject rooms = building.getJSONObject("rooms");
            if (rooms == null) {
                rooms = new JSONObject(true);
                building.put("rooms", rooms);
            }
            JSONObject bucket = rooms.getJSONObject(roomType);
            if (bucket == null) {
                bucket = new JSONObject(true);
                rooms.put(roomType, bucket);
            }
            JSONObject node = bucket.getJSONObject(roomSlotId);
            if (node == null) {
                node = defaultRoomData(roomType, level, ArknightsApplication.getTimestamp());
                bucket.put(roomSlotId, node);
            }

            JSONObject req = jsonBody.getJSONObject("solution");
            JSONObject solution = new JSONObject(true);
            solution.put("wallPaper", req == null ? null : req.get("wallPaper"));
            solution.put("floor", req == null ? null : req.get("floor"));
            solution.put("carpet", req == null || req.getJSONArray("carpet") == null ? new JSONArray() : req.getJSONArray("carpet"));
            solution.put("other", req == null || req.getJSONArray("other") == null ? new JSONArray() : req.getJSONArray("other"));

            JSONObject furniture = building.getJSONObject("furniture");
            if (furniture == null) {
                furniture = new JSONObject(true);
                building.put("furniture", furniture);
            }
            java.util.Map<String, Integer> need = new java.util.HashMap<>();
            for (String key : new String[]{"carpet", "other"}) {
                JSONArray list = solution.getJSONArray(key);
                for (int i = 0; i < list.size(); i++) {
                    JSONObject it = list.getJSONObject(i);
                    String id = it == null ? null : it.getString("id");
                    if (id != null) {
                        need.merge(id, 1, Integer::sum);
                    }
                }
            }
            for (java.util.Map.Entry<String, Integer> e : need.entrySet()) {
                JSONObject own = furniture.getJSONObject(e.getKey());
                int have = own == null ? 0 : own.getIntValue("count");
                if (have < e.getValue()) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "家具不足: " + e.getKey() + " ??" + e.getValue() + " 件，? " + have);
                    return bad;
                }
            }

            node.put("diySolution", solution);
            node.put("comfort", dormComfort(node));
            if (node.getJSONArray("lockQueue") == null) {
                JSONArray lock = new JSONArray();
                for (int i = 0; i < 5; i++) {
                    lock.add(0);
                }
                node.put("lockQueue", lock);
            }
            int inUseTotal = recomputeFurnitureInUse(building);

            JSONObject Building = new JSONObject(true);
            Building.put("roomSlots", building.getJSONObject("roomSlots"));
            Building.put("rooms", building.getJSONObject("rooms"));
            Building.put("chars", building.getJSONObject("chars"));
            Building.put("status", building.getJSONObject("status"));
            Building.put("furniture", building.getJSONObject("furniture"));

            JSONObject modified = new JSONObject(true);
            modified.put("building", Building);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);

            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmDiy = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmDiy != null && !pmDiy.isEmpty()) {
                result.put("pushMessage", pmDiy);
            }
            ArknightsApplication.LOGGER.info("[building] {} 布置完成: {} 种家具，comfort={}，占用 {}",
                    roomSlotId, need.size(), node.getIntValue("comfort"), inUseTotal);
            return result;
        }
    }

    @PostMapping(value = {"/editLockQueue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject editLockQueue(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        JSONObject lockPos = jsonBody.getJSONObject("lockPos");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/editLockQueue lockPos=" + lockPos);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building.getJSONObject("roomSlots");
            JSONObject rooms = building.getJSONObject("rooms");
            if (rooms == null) {
                rooms = new JSONObject(true);
                building.put("rooms", rooms);
            }
            if (lockPos != null) {
                for (String slotId : new ArrayList<>(lockPos.keySet())) {
                    JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
                    if (slot == null) {
                        ArknightsApplication.LOGGER.warn("[building] editLockQueue ?槽位 {}", slotId);
                        continue;
                    }
                    String roomType = slot.getString("roomId");
                    int level = Math.max(1, slot.getIntValue("level"));
                    JSONObject bucket = rooms.getJSONObject(roomType);
                    if (bucket == null) {
                        bucket = new JSONObject(true);
                        rooms.put(roomType, bucket);
                    }
                    JSONObject node = bucket.getJSONObject(slotId);
                    if (node == null) {
                        node = defaultRoomData(roomType, level, ArknightsApplication.getTimestamp());
                        bucket.put(slotId, node);
                    }
                    node.put("lockQueue", lockPos.getJSONArray(slotId));
                }
            }
            userDao.setUserData(account.getUid(), userData);

            JSONObject Building = new JSONObject(true);
            Building.put("roomSlots", building.getJSONObject("roomSlots"));
            Building.put("rooms", building.getJSONObject("rooms"));
            Building.put("chars", building.getJSONObject("chars"));
            Building.put("status", building.getJSONObject("status"));

            JSONObject modified = new JSONObject(true);
            modified.put("building", Building);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }

    private static double trainingBuffSpeed(String trainerCharId) {
        double base = 0.05;
        if (trainerCharId == null || BUILDING_CHAR_BUFFS == null) {
            return base;
        }
        JSONObject def = BUILDING_CHAR_BUFFS.getJSONObject(trainerCharId);
        JSONArray groups = def == null ? null : def.getJSONArray("buffChar");
        if (groups == null) {
            return base;
        }
        for (int i = 0; i < groups.size(); i++) {
            JSONObject g = groups.getJSONObject(i);
            JSONArray buffData = g == null ? null : g.getJSONArray("buffData");
            if (buffData == null) {
                continue;
            }
            for (int k = 0; k < buffData.size(); k++) {
                String buffId = buffData.getJSONObject(k).getString("buffId");
                JSONObject b = BUILDING_BUFFS == null ? null : BUILDING_BUFFS.getJSONObject(buffId);
                if (b != null && "TRAINING".equals(b.getString("roomType"))) {
                    return base + 0.10;
                }
            }
        }
        return base;
    }

    /**
     * 训练速度：平时用开训时算好的 {@code trainee.speed}；
     * 但教官心情（{@code building.chars[<instId>].ap}）耗尽时，剩余时段不再套用教官加速，退回基础 1.0。
     */
    static double trainingSpeedOf(JSONObject userData, JSONObject node, JSONObject trainee) {
        double stored = Math.max(0.01, trainee == null ? 0.01 : trainee.getDoubleValue("speed"));
        JSONObject trainer = node == null ? null : node.getJSONObject("trainer");
        int trainerInstId = trainer == null ? -1 : trainer.getIntValue("charInstId");
        if (trainerInstId <= 0) {
            return stored;
        }
        try {
            JSONObject building = userData == null ? null : userData.getJSONObject("building");
            JSONObject bchars = building == null ? null : building.getJSONObject("chars");
            JSONObject bc = bchars == null ? null : bchars.getJSONObject(String.valueOf(trainerInstId));
            if (bc != null && bc.getLongValue("ap") <= 0) {
                return 1.0;      // 心情耗尽：不享受教官加速
            }
        } catch (Exception ignored) {
            // 存档结构异常时按原速度处理
        }
        return stored;
    }

    private static boolean advanceTraining(JSONObject userData, JSONObject node, long now) {
        JSONObject trainee = node.getJSONObject("trainee");
        if (trainee == null || trainee.getIntValue("state") != 1) {
            return false;
        }
        long last = node.getLongValue("lastUpdateTime");
        if (last <= 0 || last > now) {
            node.put("lastUpdateTime", now);
            return true;
        }
        // 不截断：下线多久就补算多久（原来 600 秒上限会吞掉专精进度）
        long elapsed = now - last;
        double speed = trainingSpeedOf(userData, node, trainee);
        double left = trainee.getDoubleValue("processPoint") - elapsed * speed;
        node.put("lastUpdateTime", now);
        if (left > 0) {
            // 不足 1 点也要保留（直接 round 会抹成 0，看起来像训练已完成）
            trainee.put("processPoint", Math.max(1L, Math.round(left)));
            return true;
        }
        return finishTraining(userData, node);
    }

    private static boolean finishTraining(JSONObject userData, JSONObject node) {
        boolean trainingDone = doFinishTraining(userData, node);
        if (trainingDone) {
            // 专精完成埋点（#06 复查要求）：离线推进与手动完成都要推进任务
            com.hypergryph.arknights.core.function.MissionHelper
                    .addProgress(userData, "UpgradeSpecialization", 1);
            com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(userData);
        }
        return trainingDone;
    }

    /** building_data.trainingData.phases 的懒加载缓存 */
    private static JSONArray TRAINING_PHASES_CACHE = null;

    static synchronized JSONArray trainingDataPhases() {
        if (TRAINING_PHASES_CACHE != null) {
            return TRAINING_PHASES_CACHE;
        }
        try {
            String path = System.getProperty("user.dir") + "/data/excel/building_data.json";
            JSONObject table = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject trainingData = table == null ? null : table.getJSONObject("trainingData");
            JSONArray phases = trainingData == null ? null : trainingData.getJSONArray("phases");
            TRAINING_PHASES_CACHE = phases == null ? new JSONArray() : phases;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] 读取 trainingData.phases 失败: {}", e.toString());
            TRAINING_PHASES_CACHE = new JSONArray();
        }
        return TRAINING_PHASES_CACHE;
    }

    /**
     * 训练室等级对应的可专精等级上限。
     * 表：{@code building_data.trainingData.phases[level-1].specSkillLvlLimit}（1/2/3 级 → 1/2/3）。
     * 表缺失时退化为「上限 = 等级」。
     */
    static int specSkillLimitOfRoomLevel(int roomLevel) {
        int level = Math.max(1, roomLevel);
        try {
            JSONArray phases = trainingDataPhases();
            if (phases != null && level - 1 < phases.size()) {
                JSONObject phase = phases.getJSONObject(level - 1);
                if (phase != null && phase.containsKey("specSkillLvlLimit")) {
                    return phase.getIntValue("specSkillLvlLimit");
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] 读取 trainingData.phases 失败: {}", e.toString());
        }
        return level;
    }

    private static boolean doFinishTraining(JSONObject userData, JSONObject node) {
        JSONObject trainee = node.getJSONObject("trainee");
        if (trainee == null) {
            return false;
        }
        int charInstId = trainee.getIntValue("charInstId");
        int skillIndex = trainee.getIntValue("targetSkill");
        JSONObject troop = userData.getJSONObject("troop");
        JSONObject troopChars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject tc = troopChars == null || charInstId <= 0 ? null : troopChars.getJSONObject(String.valueOf(charInstId));
        if (tc != null && trainee.containsKey("evolvePhase")
                && tc.getIntValue("evolvePhase") != trainee.getIntValue("evolvePhase")) {
            // 开训后换了形态：不结算，保留进度等玩家重新开训
            ArknightsApplication.LOGGER.info("[building] 结算放弃：charInstId={} 形态 {} → {}（开训时绑定的形态已变）",
                    charInstId, trainee.getIntValue("evolvePhase"), tc.getIntValue("evolvePhase"));
            return false;
        }
        if (tc != null) {
            JSONArray skills = tc.getJSONArray("skills");
            if (skills != null && skillIndex >= 0 && skillIndex < skills.size()) {
                JSONObject sk = skills.getJSONObject(skillIndex);
                int lvl = sk.getIntValue("specializeLevel") + 1;
                sk.put("specializeLevel", lvl);
                sk.put("completeUpgradeTime", -1);
                ArknightsApplication.LOGGER.info("[building] ?完成 charInstId={} skillIndex={} ?专精 {}",
                        charInstId, skillIndex, lvl);
            }
        }
        trainee.put("processPoint", 0);
        trainee.put("targetSkill", -1);
        trainee.put("state", 3);
        node.put("state", 0);
        return true;
    }

    private static Object[] findIdleTrainee(JSONObject building) {
        JSONObject rooms = building.getJSONObject("rooms");
        JSONObject bucket = rooms == null ? null : rooms.getJSONObject("TRAINING");
        if (bucket == null) {
            return null;
        }
        for (String slotId : new ArrayList<>(bucket.keySet())) {
            JSONObject node = bucket.getJSONObject(slotId);
            JSONObject trainee = node == null ? null : node.getJSONObject("trainee");
            if (trainee != null && trainee.getIntValue("state") == 3 && trainee.getIntValue("charInstId") > 0) {
                return new Object[]{slotId, node};
            }
        }
        return null;
    }

    @PostMapping(value = {"/upgradeSpecialization"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject upgradeSpecialization(@RequestHeader(value = "secret", required = false) String secret,
                                            @RequestBody JSONObject jsonBody,
                                            HttpServletRequest request, HttpServletResponse response) {
        int skillIndex = jsonBody.getIntValue("skillIndex");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/upgradeSpecialization skillIndex=" + skillIndex);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        loadLayout();
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            Object[] hit = findIdleTrainee(building);
            if (hit == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "训练室里没有待练（已指派且空闲）的学员");
                return bad;
            }
            String slotId = (String) hit[0];
            JSONObject node = (JSONObject) hit[1];
            JSONObject trainee = node.getJSONObject("trainee");
            int charInstId = trainee.getIntValue("charInstId");
            JSONObject troopChars = userData.getJSONObject("troop").getJSONObject("chars");
            JSONObject tc = troopChars.getJSONObject(String.valueOf(charInstId));
            if (tc == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "学员不存在: " + charInstId);
                return bad;
            }
            String charId = tc.getString("charId");
            JSONObject charDef = ArknightsApplication.characterJson.getJSONObject(charId);
            JSONArray skillsDef = charDef == null ? null : charDef.getJSONArray("skills");
            if (skillsDef == null || skillIndex < 0 || skillIndex >= skillsDef.size() - 1) {
            }
            if (skillsDef == null || skillIndex < 0 || skillIndex >= skillsDef.size()) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "？？？ " + skillIndex);
                return bad;
            }
            JSONArray conds = skillsDef.getJSONObject(skillIndex).getJSONArray("levelUpCostCond");
            JSONArray charSkills = tc.getJSONArray("skills");
            int curLevel = 0;
            if (charSkills != null && skillIndex < charSkills.size()) {
                curLevel = charSkills.getJSONObject(skillIndex).getIntValue("specializeLevel");
            }
            if (conds == null || curLevel >= conds.size()) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "该技能已经满专精（专精等级 " + curLevel + "）");
                return bad;
            }
            // 训练室等级限制：目标专精等级（当前+1）不能超过本房间等级允许的上限
            int targetLevel = curLevel + 1;
            JSONObject roomSlots = building.getJSONObject("roomSlots");
            JSONObject roomSlot = roomSlots == null ? null : roomSlots.getJSONObject(slotId);
            int roomLevel = roomSlot == null ? 0 : roomSlot.getIntValue("level");
            int levelLimit = specSkillLimitOfRoomLevel(roomLevel);
            if (targetLevel > levelLimit) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "训练室等级不足：目标专精 " + targetLevel + " 级需要 "
                        + targetLevel + " 级训练室，当前 " + roomLevel + " 级（上限 " + levelLimit + "）");
                ArknightsApplication.LOGGER.info("[building] upgradeSpecialization 拒绝：{} 训练室 {} 级上限 {}，目标 {}",
                        slotId, roomLevel, levelLimit, targetLevel);
                return bad;
            }

            JSONObject cond = conds.getJSONObject(curLevel);
            int lvlUpTime = cond.getIntValue("lvlUpTime");
            JSONArray costs = cond.getJSONArray("levelUpCost");

            JSONObject inventory = userData.getJSONObject("inventory");
            List<String> lack = new ArrayList<>();
            if (costs != null) {
                for (int i = 0; i < costs.size(); i++) {
                    JSONObject c = costs.getJSONObject(i);
                    String id = c.getString("id");
                    int need = c.getIntValue("count");
                    if (inventory.getIntValue(id) < need) {
                        lack.add(id + " ??" + need + " ? " + inventory.getIntValue(id));
                    }
                }
            }
            if (!lack.isEmpty()) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "材料不足: " + String.join("?", lack));
                return bad;
            }
            JSONObject inventoryDelta = new JSONObject(true);
            if (costs != null) {
                for (int i = 0; i < costs.size(); i++) {
                    JSONObject c = costs.getJSONObject(i);
                    String id = c.getString("id");
                    int left = inventory.getIntValue(id) - c.getIntValue("count");
                    inventory.put(id, left);
                    inventoryDelta.put(id, left);
                }
            }

            JSONObject buff = node.getJSONObject("buff");
            double buffSpeed = buff == null ? 0 : buff.getDoubleValue("speed");
            long now = ArknightsApplication.getTimestamp();
            trainee.put("state", 1);
            trainee.put("targetSkill", skillIndex);
            trainee.put("targetLevel", targetLevel);
            // 绑定开训时的干员形态：之后换形态不允许照常结算
            trainee.put("evolvePhase", tc.getIntValue("evolvePhase"));
            trainee.put("processPoint", lvlUpTime);
            trainee.put("speed", 1.0 + buffSpeed);
            node.put("state", 1);
            node.put("lastUpdateTime", now);

            userDao.setUserData(account.getUid(), userData);

            JSONObject Building = new JSONObject(true);
            Building.put("roomSlots", building.getJSONObject("roomSlots"));
            Building.put("rooms", building.getJSONObject("rooms"));
            Building.put("chars", building.getJSONObject("chars"));
            Building.put("status", building.getJSONObject("status"));
            JSONObject troopDelta = new JSONObject(true);
            JSONObject charsDelta = new JSONObject(true);
            charsDelta.put(String.valueOf(charInstId), tc);
            troopDelta.put("chars", charsDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("building", Building);
            modified.put("inventory", inventoryDelta);
            modified.put("troop", troopDelta);
            JSONObject eventDelta = new JSONObject(true);
            JSONObject ev = userData.getJSONObject("event");
            eventDelta.put("building", ev == null ? 0 : ev.getLongValue("building"));
            modified.put("event", eventDelta);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] 开始训练 {} skillIndex={} 点数={} speed={}",
                    slotId, skillIndex, lvlUpTime, 1.0 + buffSpeed);
            return result;
        }
    }

    @PostMapping(value = {"/completeUpgradeSpecialization"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject completeUpgradeSpecialization(@RequestHeader(value = "secret", required = false) String secret,
                                                    @RequestBody JSONObject jsonBody,
                                                    HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/completeUpgradeSpecialization");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject rooms = building.getJSONObject("rooms");
            JSONObject bucket = rooms == null ? null : rooms.getJSONObject("TRAINING");
            JSONObject troopChars = userData.getJSONObject("troop").getJSONObject("chars");
            JSONObject charsDelta = new JSONObject(true);
            if (bucket != null) {
                for (String slotId : new ArrayList<>(bucket.keySet())) {
                    JSONObject node = bucket.getJSONObject(slotId);
                    JSONObject trainee = node == null ? null : node.getJSONObject("trainee");
                    if (trainee == null || trainee.getIntValue("state") != 1) {
                        continue;
                    }
                    if (trainee.getDoubleValue("processPoint") > 0) {
                        continue;                       // 还没到点，忽?
                    }
                    int charInstId = trainee.getIntValue("charInstId");
                    finishTraining(userData, node);
                    JSONObject tc = troopChars.getJSONObject(String.valueOf(charInstId));
                    if (tc != null) {
                        charsDelta.put(String.valueOf(charInstId), tc);
                    }
                }
            }
            JSONObject modified = new JSONObject(true);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("rooms", building.getJSONObject("rooms"));
            modified.put("building", buildingDelta);
            if (!charsDelta.isEmpty()) {
                JSONObject troopDelta = new JSONObject(true);
                troopDelta.put("chars", charsDelta);
                modified.put("troop", troopDelta);
            }
            JSONArray pmSpecDone = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmSpecDone != null && !pmSpecDone.isEmpty()) {
                result.put("pushMessage", pmSpecDone);
            }
            return result;
        }
    }

    private static int recomputeFurnitureInUse(JSONObject building) {
        JSONObject furniture = building.getJSONObject("furniture");
        if (furniture == null) {
            return 0;
        }
        for (String id : new ArrayList<>(furniture.keySet())) {
            JSONObject own = furniture.getJSONObject(id);
            if (own != null) {
                own.put("inUse", 0);
            }
        }
        JSONObject rooms = building.getJSONObject("rooms");
        int total = 0;
        if (rooms != null) {
            for (String roomType : new ArrayList<>(rooms.keySet())) {
                JSONObject bucket = rooms.getJSONObject(roomType);
                if (bucket == null) {
                    continue;
                }
                for (String slotId : new ArrayList<>(bucket.keySet())) {
                    JSONObject node = bucket.getJSONObject(slotId);
                    JSONObject diy = node == null ? null : node.getJSONObject("diySolution");
                    if (diy == null) {
                        continue;
                    }
                    for (String key : new String[]{"carpet", "other"}) {
                        JSONArray list = diy.getJSONArray(key);
                        if (list == null) {
                            continue;
                        }
                        for (int i = 0; i < list.size(); i++) {
                            JSONObject it = list.getJSONObject(i);
                            String id = it == null ? null : it.getString("id");
                            if (id == null) {
                                continue;
                            }
                            JSONObject own = furniture.getJSONObject(id);
                            if (own != null) {
                                own.put("inUse", own.getIntValue("inUse") + 1);
                            }
                            total++;
                        }
                    }
                }
            }
        }
        return total;
    }

    @PostMapping(value = {"/setBuildingAssist"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setBuildingAssist(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        int type = jsonBody.getIntValue("type");
        int charInstId = jsonBody.getIntValue("charInstId");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/setBuildingAssist type=" + type
                + " charInstId=" + charInstId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            if (building == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "no building data");
                return bad;
            }
            if (type < 0 || type > 4) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "type 必须为 0..4: " + type);
                return bad;
            }

            JSONArray assist = building.getJSONArray("assist");
            if (assist == null || assist.size() < 5) {
                assist = new JSONArray();
                for (int i = 0; i < 5; i++) {
                    assist.add(-1);
                }
                building.put("assist", assist);
            }

            // 同一干员不能占两个槽位
            if (charInstId > 0) {
                for (int i = 0; i < 5; i++) {
                    if (assist.getIntValue(i) == charInstId && i != type) {
                        assist.set(i, -1);
                    }
                }
            }
            assist.set(type, charInstId > 0 ? charInstId : -1);

            JSONObject buildingChars = building.getJSONObject("chars");
            if (buildingChars == null) {
                buildingChars = new JSONObject(true);
                building.put("chars", buildingChars);
            }
            if (charInstId > 0 && !buildingChars.containsKey(String.valueOf(charInstId))) {
                JSONObject entry = new JSONObject(true);
                entry.put("lastApAddTime", ArknightsApplication.getTimestamp());
                buildingChars.put(String.valueOf(charInstId), entry);
            }

            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "SetBuildingAssist", 1);
            userDao.setUserData(account.getUid(), userData);

            JSONObject Building = new JSONObject(true);
            Building.put("roomSlots", building.getJSONObject("roomSlots"));
            Building.put("rooms", building.getJSONObject("rooms"));
            Building.put("chars", building.getJSONObject("chars"));
            Building.put("status", building.getJSONObject("status"));
            Building.put("assist", assist);

            JSONObject modified = new JSONObject(true);
            modified.put("building", Building);
            JSONObject playerDataDelta = new JSONObject(true);
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] ??{} ?{}（assist={}?", type, charInstId, assist);
            return result;
        }
    }

    private static long clueDayStartTs(long now) {
        java.time.ZoneId zone = java.time.ZoneId.of("Asia/Shanghai");
        java.time.ZonedDateTime t = java.time.Instant.ofEpochSecond(now).atZone(zone);
        java.time.ZonedDateTime reset = t.withHour(4).withMinute(0).withSecond(0).withNano(0);
        if (t.isBefore(reset)) {
            reset = reset.minusDays(1);
        }
        return reset.toEpochSecond();
    }

    private static JSONArray buildAssistFavorArray(JSONObject userData) {
        JSONArray out = new JSONArray();
        JSONObject bld = userData == null ? null : userData.getJSONObject("building");
        JSONArray assist = bld == null ? null : bld.getJSONArray("assist");
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject tChars = troop == null ? null : troop.getJSONObject("chars");
        java.util.Set<Integer> added = new java.util.LinkedHashSet<>();
        if (assist != null) {
            for (int i = 0; i < assist.size(); i++) {
                int instId = assist.getIntValue(i);
                if (instId <= 0 || !added.add(instId)) {
                    continue;
                }
                JSONObject c = tChars == null ? null : tChars.getJSONObject(String.valueOf(instId));
                int curFavor = c == null ? 0 : Math.max(0, c.getIntValue("favorPoint"));
                JSONArray chg = new JSONArray();
                chg.add(curFavor);
                chg.add(curFavor);
                JSONObject item = new JSONObject(true);
                item.put("charInstId", instId);
                item.put("favorChange", chg);
                out.add(item);
            }
        }
        return out;
    }

    @PostMapping(
            value = {"/getAssistReport"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject getAssistReport(@RequestHeader(value = "secret", required = false)String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/getAssistReport");
        JSONArray reports = new JSONArray();
        try {
            loadLayout();
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts != null && accounts.size() == 1) {
                JSONObject userData = JSON.parseObject(accounts.get(0).getUser());
                JSONObject bld = userData == null ? null : userData.getJSONObject("building");
                JSONObject rooms = bld == null ? null : bld.getJSONObject("rooms");
                JSONObject roomSlots = bld == null ? null : bld.getJSONObject("roomSlots");
                long now = ArknightsApplication.getTimestamp();
                long todayTs = clueDayStartTs(now);
                JSONObject liveManuMap = new JSONObject(true);
                JSONObject liveTradeMap = new JSONObject(true);
                if (rooms != null) {
                    JSONObject manuRooms = rooms.getJSONObject("MANUFACTURE");
                    if (manuRooms != null) {
                        for (String sid : manuRooms.keySet()) {
                            JSONObject node = manuRooms.getJSONObject(sid);
                            if (node == null) {
                                continue;
                            }
                            String fid = node.getString("formulaId");
                            int outCnt = Math.max(0, node.getIntValue("outputSolutionCnt"));
                            if (fid == null || fid.isEmpty() || outCnt <= 0) {
                                continue;
                            }
                            JSONObject formula = MANUFACT_FORMULAS == null ? null : MANUFACT_FORMULAS.getJSONObject(fid);
                            String outItemId = formula == null ? null : formula.getString("itemId");
                            if (outItemId == null || outItemId.isEmpty()) {
                                continue;
                            }
                            int perUnit = Math.max(1, formula.getIntValue("count"));
                            JSONObject slot = roomSlots == null ? null : roomSlots.getJSONObject(sid);
                            int lv = slot == null ? 1 : Math.max(1, slot.getIntValue("level"));
                            JSONObject buff = node.getJSONObject("buff");
                            double bonus = (buff != null && buff.containsKey("speed")) ? buff.getDoubleValue("speed") : 0.0;
                            double speed = Math.max(0.1, manufactBaseSpeed(lv) * Math.max(0.1, 1.0 + bonus));
                            long prodSec = Math.max(1L, Math.round(manufactCostPoint(fid) / speed)) * outCnt;

                            JSONObject cur = liveManuMap.getJSONObject(outItemId);
                            if (cur == null) {
                                cur = new JSONObject(true);
                                cur.put("count", 0);
                                cur.put("time", 0L);
                                liveManuMap.put(outItemId, cur);
                            }
                            cur.put("count", cur.getIntValue("count") + outCnt * perUnit);
                            cur.put("time", cur.getLongValue("time") + prodSec);
                        }
                    }
                    JSONObject tradeRooms = rooms.getJSONObject("TRADING");
                    if (tradeRooms != null) {
                        for (String sid : tradeRooms.keySet()) {
                            JSONObject node = tradeRooms.getJSONObject(sid);
                            if (node == null) {
                                continue;
                            }
                            JSONArray stock = node.getJSONArray("stock");
                            if (stock == null || stock.isEmpty()) {
                                continue;
                            }
                            for (int i = 0; i < stock.size(); i++) {
                                JSONObject ord = stock.getJSONObject(i);
                                JSONObject gain = ord == null ? null : ord.getJSONObject("gain");
                                if (gain == null || gain.getString("id") == null) {
                                    continue;
                                }
                                String gid = gain.getString("id");
                                JSONObject cur = liveTradeMap.getJSONObject(gid);
                                if (cur == null) {
                                    cur = new JSONObject(true);
                                    cur.put("count", 0);
                                    cur.put("order", 0);
                                    liveTradeMap.put(gid, cur);
                                }
                                cur.put("count", cur.getIntValue("count") + gain.getIntValue("count"));
                                cur.put("order", cur.getIntValue("order") + 1);
                            }
                        }
                    }
                }
                JSONArray todayFavor = buildAssistFavorArray(userData);
                if (!liveManuMap.isEmpty() || !liveTradeMap.isEmpty() || !todayFavor.isEmpty()) {
                    JSONObject daily = new JSONObject(true);
                    daily.put("ts", todayTs);
                    daily.put("manufacture", liveManuMap);
                    daily.put("trading", liveTradeMap);
                    daily.put("favor", todayFavor);
                    reports.add(daily);
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] getAssistReport 异常: {}", e.toString());
        }
        JSONObject result = new JSONObject(true);
        result.put("reports", reports);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    @PostMapping(
            value = {"/getRecentVisitors"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject getRecentVisitors(@RequestHeader(value = "secret", required = false)String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/getRecentVisitors");
        JSONArray visitors = new JSONArray();
        try {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts != null && accounts.size() == 1) {
                long myUid = accounts.get(0).getUid();
                long weekStart = com.hypergryph.arknights.core.dao.visitDao
                        .weekStartTs(ArknightsApplication.getTimestamp());
                List<java.util.Map<String, Object>> rows = com.hypergryph.arknights.core.dao.visitDao
                        .listVisits(myUid, weekStart);
                java.util.Set<String> seenUids = new java.util.HashSet<>();
                for (java.util.Map<String, Object> row : rows) {
                    if (visitors.size() >= 20) {
                        break;
                    }
                    String vUidStr = String.valueOf(row.get("uid"));
                    if (vUidStr == null || !seenUids.add(vUidStr)) {
                        continue;
                    }
                    String secretary = "char_002_amiya";
                    String secretarySkinId = "char_002_amiya#1";
                    String nickName = row.get("nickName") == null ? "" : String.valueOf(row.get("nickName"));
                    String nickNumber = row.get("nickNumber") == null ? "" : String.valueOf(row.get("nickNumber"));
                    int level = row.get("level") instanceof Number ? ((Number) row.get("level")).intValue() : 1;
                    long ts = row.get("ts") instanceof Number ? ((Number) row.get("ts")).longValue() : 0L;
                    try {
                        long vUid = Long.parseLong(vUidStr);
                        String rawUser = userDao.queryUserJsonByUid(vUid);
                        if (rawUser != null && !rawUser.isEmpty()) {
                            JSONObject vUser = JSON.parseObject(rawUser);
                            JSONObject vStatus = vUser == null ? null : vUser.getJSONObject("status");
                            if (vStatus != null) {
                                if (vStatus.getString("secretary") != null) {
                                    secretary = vStatus.getString("secretary");
                                }
                                if (vStatus.getString("secretarySkinId") != null) {
                                    secretarySkinId = vStatus.getString("secretarySkinId");
                                }
                                if (vStatus.getString("nickName") != null && !vStatus.getString("nickName").isEmpty()) {
                                    nickName = vStatus.getString("nickName");
                                }
                                if (vStatus.getString("nickNumber") != null && !vStatus.getString("nickNumber").isEmpty()) {
                                    nickNumber = vStatus.getString("nickNumber");
                                }
                                if (vStatus.getIntValue("level") > 0) {
                                    level = vStatus.getIntValue("level");
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                    JSONObject item = new JSONObject(true);
                    item.put("uid", vUidStr);
                    item.put("nickName", nickName);
                    item.put("nickNumber", nickNumber);
                    item.put("secretary", secretary);
                    item.put("secretarySkinId", secretarySkinId);
                    item.put("level", level);
                    item.put("ts", ts);
                    visitors.add(item);
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] getRecentVisitors 异常: {}", e.toString());
        }
        JSONObject result = new JSONObject(true);
        result.put("visitors", visitors);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    @PostMapping(
            value = {"/getInfoShareVisitorsNum"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject getInfoShareVisitorsNum(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/getInfoShareVisitorsNum");
        // 官服返回 {"num":N}：情报分享期间来访问基地的人数
        int num = 0;
        try {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts.size() == 1) {
                Account account = accounts.get(0);
                JSONObject userData = JSON.parseObject(account.getUser());
                Object[] hit = meetingSlot(userData.getJSONObject("building"));
                long since = 0;
                if (hit != null) {
                    JSONObject node = (JSONObject) hit[1];
                    JSONObject infoShare = node.getJSONObject("infoShare");
                    if (infoShare != null) {
                        long ts = infoShare.getLongValue("ts");
                        since = ts > 0 ? ts - 86400L : 0;
                    }
                }
                num = com.hypergryph.arknights.core.dao.visitDao.countSince(account.getUid(), since);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[building] getInfoShareVisitorsNum 失败: {}", e.toString());
        }
        JSONObject result = new JSONObject(true);
        result.put("num", num);
        return result;
    }

    @PostMapping(value = {"/confirmPrivateDormIntimacy"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmPrivateDormIntimacy(@RequestHeader(value = "secret", required = false) String secret,
                                                 @RequestBody(required = false) JSONObject jsonBody,
                                                 HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        int instId = jsonBody == null ? 0 : jsonBody.getIntValue("charInstId");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp
                + "] /building/confirmPrivateDormIntimacy charInstId=" + instId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject chars = building == null ? null : building.getJSONObject("chars");
            JSONObject charDelta = new JSONObject(true);
            String key = String.valueOf(instId);
            JSONObject c = chars == null ? null : chars.getJSONObject(key);
            if (c != null) {
                JSONObject bubble = c.getJSONObject("bubble");
                if (bubble == null) {
                    bubble = new JSONObject(true);
                    c.put("bubble", bubble);
                }
                int add = bubble.getJSONObject("private") == null ? 0
                        : Math.max(0, bubble.getJSONObject("private").getIntValue("add"));
                bubble.put("private", bubbleNode(-1, 0));
                if (add > 0) {
                    addFavorPoint(userData, key, c.getString("charId"), add);
                    com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "GainIntimacy", 1);
                }
                charDelta.put(key, c);
                ArknightsApplication.LOGGER.info("[building] 私人宿舍信赖确认 charInstId={} +{}", instId, add);
            }
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject troopDelta = new JSONObject(true);
            troopDelta.put("chars", charDelta);
            modified.put("troop", troopDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmPrivFavor = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            if (c != null || modified.containsKey("medal")) {
                userDao.setUserData(account.getUid(), userData);
            }
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmPrivFavor != null && !pmPrivFavor.isEmpty()) {
                result.put("pushMessage", pmPrivFavor);
            }
            return result;
        }
    }

    @PostMapping(value = {"/gainIntimacy"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gainIntimacy(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return gainIntimacyInternal(secret, jsonBody, request, response, false);
    }

    @PostMapping(value = {"/gainAllIntimacy"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gainAllIntimacy(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/gainAllIntimacy");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject chars = building == null ? null : building.getJSONObject("chars");

            int normalSum = 0;
            int assistSum = 0;
            int collected = 0;
            JSONObject charDelta = new JSONObject(true);
            if (chars != null) {
                for (String instId : chars.keySet()) {
                    JSONObject c = chars.getJSONObject(instId);
                    if (c == null) {
                        continue;
                    }
                    JSONObject bubble = c.getJSONObject("bubble");
                    if (bubble == null) {
                        continue;
                    }
                    int assist = takeBubble(bubble, "assist");
                    int normal = takeBubble(bubble, "normal");
                    if (assist <= 0 && normal <= 0) {
                        continue;
                    }
                    assistSum += assist;
                    normalSum += normal;
                    collected++;
                    addFavorPoint(userData, instId, c.getString("charId"), assist + normal);
                    charDelta.put(instId, c);
                }
            }
            if (collected > 0) {
                com.hypergryph.arknights.core.function.MissionHelper
                        .addProgress(userData, "GainIntimacy", collected);
            }
            ArknightsApplication.LOGGER.info("[building] 一键收取信赖：{} 名干员，normal={} assist={}",
                    collected, normalSum, assistSum);

            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject troopDelta = new JSONObject(true);
            troopDelta.put("chars", charDelta);
            modified.put("troop", troopDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmAllFavor = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            if (collected > 0 || modified.containsKey("medal")) {
                userDao.setUserData(account.getUid(), userData);
            }
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            result.put("normal", normalSum);
            result.put("assist", assistSum);
            result.put("privateRelated", 0);
            if (pmAllFavor != null && !pmAllFavor.isEmpty()) {
                result.put("pushMessage", pmAllFavor);
            }
            return result;
        }
    }

    /**
     * 单个干员收取信赖。
     * <ul>
     *   <li>assistOnly=true 时只收副手气泡（/gainAssistIntimacy）</li>
     *   <li>否则副手优先，其次进驻（官服收取顺序）</li>
     * </ul>
     */
    private JSONObject gainIntimacyInternal(String secret, JSONObject jsonBody,
                                            HttpServletRequest request, HttpServletResponse response,
                                            boolean assistOnly) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        int instId = jsonBody == null ? 0 : jsonBody.getIntValue("charInstId");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/gainIntimacy charInstId="
                + instId + " assistOnly=" + assistOnly);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject building = userData.getJSONObject("building");
            JSONObject bChars = building == null ? null : building.getJSONObject("chars");
            JSONObject charDelta = new JSONObject(true);
            String key = String.valueOf(instId);
            JSONObject c = bChars == null ? null : bChars.getJSONObject(key);
            if (c != null) {
                JSONObject bubble = c.getJSONObject("bubble");
                int gain = 0;
                if (bubble != null) {
                    if (assistOnly) {
                        gain = takeBubble(bubble, "assist");
                    } else {
                        gain = takeBubble(bubble, "assist");
                        if (gain <= 0) {
                            gain = takeBubble(bubble, "normal");
                        }
                    }
                }
                if (gain > 0) {
                    addFavorPoint(userData, key, c.getString("charId"), gain);
                    com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "GainIntimacy", 1);
                    charDelta.put(key, c);
                    ArknightsApplication.LOGGER.info("[building] 收取信赖 charInstId={} +{}", instId, gain);
                }
            }
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject troopDelta = new JSONObject(true);
            troopDelta.put("chars", charDelta);
            modified.put("troop", troopDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmFavor = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            if (c != null || modified.containsKey("medal")) {
                userDao.setUserData(account.getUid(), userData);
            }
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmFavor != null && !pmFavor.isEmpty()) {
                result.put("pushMessage", pmFavor);
            }
            return result;
        }
    }

    @PostMapping(value = {"/gainAssistIntimacy"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gainAssistIntimacy(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/gainAssistIntimacy charInstId="
                + jsonBody.getString("charInstId"));
        if (jsonBody.get("charInstId") == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("statusCode", 400);
            bad.put("error", "Bad Request");
            bad.put("message", "\"charInstId\" is required");
            return bad;
        }
        return gainIntimacyInternal(secret, jsonBody, request, response, true);
    }

    @PostMapping(value = {"/changeBGM"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject changeBGM(@RequestHeader(value = "secret", required = false) String secret,
                                @RequestBody JSONObject jsonBody,
                                HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String musicId = jsonBody.getString("musicId");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/changeBGM musicId=" + musicId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject music = building == null ? null : building.getJSONObject("music");
            if (music == null) {
                music = new JSONObject(true);
                music.put("inUse", true);
                music.put("state", new JSONObject(true));
                building.put("music", music);
            }
            music.put("selected", musicId);
            music.put("inUse", true);
            userDao.setUserData(account.getUid(), userData);
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingForDelta(building));
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }
    
    @PostMapping(value = {"/sendEmoji"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject sendEmoji(@RequestHeader(value = "secret", required = false) String secret,
                                @RequestBody JSONObject jsonBody,
                                HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String friendId = jsonBody.getString("friendId");
        String emoji = jsonBody.getString("emoji");
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/sendEmoji friendId=" + friendId
                + " emoji=" + emoji);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        JSONObject result = new JSONObject(true);
        result.put("nextTs", ArknightsApplication.getTimestamp() + 60);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    // ══════════════════════════════════════════════════════════════════
    // 排班预设 / 一键换班 / 一键休息 / 锁位
    // 契约来自官服抓包 captures/2612101928：presetQueue 结构为 [[charInstId…], …]，
    // 位置在 building.rooms.<ROOM_TYPE>.<slotId>.presetQueue；
    // lockQueue 同理位于 rooms.DORMITORY.<slotId>.lockQueue。
    // ══════════════════════════════════════════════════════════════════

    /** 通过 slotId 定位 { roomType, rooms 节点, roomSlots 节点 }（缺失则补建） */
    private static Object[] roomOfSlot(JSONObject userData, String slotId) {
        JSONObject building = userData.getJSONObject("building");
        if (building == null || slotId == null) {
            return null;
        }
        JSONObject slots = building.getJSONObject("roomSlots");
        JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
        if (slot == null) {
            return null;
        }
        String type = slot.getString("roomId");
        if (type == null) {
            return null;
        }
        JSONObject rooms = building.getJSONObject("rooms");
        if (rooms == null) {
            rooms = new JSONObject(true);
            building.put("rooms", rooms);
        }
        JSONObject bucket = rooms.getJSONObject(type);
        if (bucket == null) {
            bucket = new JSONObject(true);
            rooms.put(type, bucket);
        }
        JSONObject node = bucket.getJSONObject(slotId);
        if (node == null) {
            node = new JSONObject(true);
            bucket.put(slotId, node);
        }
        return new Object[]{type, node, slot};
    }

    /** 该槽的预设队列（不存在则建空数组） */
    private static JSONArray presetQueueOf(JSONObject node) {
        JSONArray q = node.getJSONArray("presetQueue");
        if (q == null) {
            q = new JSONArray();
            node.put("presetQueue", q);
        }
        return q;
    }

    /** 当前在岗（> 0）的干员 id 列表 */
    private static JSONArray onDutyIds(JSONObject slot) {
        JSONArray out = new JSONArray();
        JSONArray ids = slot == null ? null : slot.getJSONArray("charInstIds");
        if (ids == null) {
            return out;
        }
        for (int i = 0; i < ids.size(); i++) {
            int v = ids.getIntValue(i);
            if (v > 0) {
                out.add(v);
            }
        }
        return out;
    }

    /** 把一组干员从除 exceptSlot 之外的所有房间槽位移除 */
    private static void detachCharsFromOtherSlots(JSONObject building, JSONArray charIds, String exceptSlot) {
        if (charIds == null || charIds.isEmpty()) {
            return;
        }
        java.util.Set<Integer> want = new java.util.HashSet<>();
        for (int i = 0; i < charIds.size(); i++) {
            want.add(charIds.getIntValue(i));
        }
        JSONObject slots = building.getJSONObject("roomSlots");
        if (slots == null) {
            return;
        }
        for (String sid : slots.keySet()) {
            if (sid.equals(exceptSlot)) {
                continue;
            }
            JSONObject slot = slots.getJSONObject(sid);
            JSONArray ids = slot == null ? null : slot.getJSONArray("charInstIds");
            if (ids == null) {
                continue;
            }
            for (int i = 0; i < ids.size(); i++) {
                if (want.contains(ids.getIntValue(i))) {
                    ids.set(i, -1);
                }
            }
        }
    }

    /** 统一返回：building 全量（rooms + roomSlots）+ event */
    private JSONObject presetResult(JSONObject userData, JSONObject building) {
        return clueResult(userData, building, true, true);
    }

    @PostMapping(value = {"/addPresetQueue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject addPresetQueue(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject jsonBody,
                                     HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody == null ? null : jsonBody.getString("slotId");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /building/addPresetQueue slot=" + slotId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            Object[] hit = roomOfSlot(userData, slotId);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + slotId);
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONObject slot = (JSONObject) hit[2];
            JSONArray onDuty = onDutyIds(slot);
            if (onDuty.isEmpty()) {
                bad.put("result", 1);
                bad.put("error", "该房间没有在岗干员，无法保存排班");
                return bad;
            }
            JSONArray queue = presetQueueOf(node);
            queue.add(onDuty);
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] addPresetQueue {} → {} 套预设", slotId, queue.size());
            return presetResult(userData, userData.getJSONObject("building"));
        }
    }

    @PostMapping(value = {"/editPresetQueue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject editPresetQueue(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody == null ? null : jsonBody.getString("slotId");
        int index = jsonBody == null ? -1 : jsonBody.getIntValue("index");
        JSONArray queue = jsonBody == null ? null : jsonBody.getJSONArray("queue");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /building/editPresetQueue slot=" + slotId + " index=" + index);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            Object[] hit = roomOfSlot(userData, slotId);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + slotId);
                return bad;
            }
            if (queue == null || queue.isEmpty()) {
                bad.put("result", 1);
                bad.put("error", "queue 不能为空");
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONArray presets = presetQueueOf(node);
            if (index < 0 || index >= presets.size()) {
                bad.put("result", 1);
                bad.put("error", "预设序号越界: " + index + "（共 " + presets.size() + " 套）");
                return bad;
            }
            presets.set(index, queue);
            userDao.setUserData(account.getUid(), userData);
            return presetResult(userData, userData.getJSONObject("building"));
        }
    }

    @PostMapping(value = {"/deletePresetQueue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject deletePresetQueue(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody == null ? null : jsonBody.getString("slotId");
        int index = jsonBody == null ? -1 : jsonBody.getIntValue("index");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /building/deletePresetQueue slot=" + slotId + " index=" + index);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            Object[] hit = roomOfSlot(userData, slotId);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + slotId);
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONArray presets = presetQueueOf(node);
            if (index < 0 || index >= presets.size()) {
                bad.put("result", 1);
                bad.put("error", "预设序号越界: " + index);
                return bad;
            }
            presets.remove(index);
            userDao.setUserData(account.getUid(), userData);
            return presetResult(userData, userData.getJSONObject("building"));
        }
    }

    @PostMapping(value = {"/useOnePresetQueue"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useOnePresetQueue(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String slotId = jsonBody == null ? null : jsonBody.getString("slotId");
        int index = jsonBody == null ? -1 : jsonBody.getIntValue("index");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /building/useOnePresetQueue slot=" + slotId + " index=" + index);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            Object[] hit = roomOfSlot(userData, slotId);
            JSONObject bad = new JSONObject(true);
            if (hit == null) {
                bad.put("result", 1);
                bad.put("error", "房间槽不存在: " + slotId);
                return bad;
            }
            JSONObject node = (JSONObject) hit[1];
            JSONObject slot = (JSONObject) hit[2];
            JSONArray presets = presetQueueOf(node);
            if (index < 0 || index >= presets.size()) {
                bad.put("result", 1);
                bad.put("error", "预设序号越界: " + index);
                return bad;
            }
            JSONArray target = presets.getJSONArray(index);
            JSONObject building = userData.getJSONObject("building");
            // 这些干员若还在别的房间上班，先从那边撤下（官方语义：一个干员只能在一个位置）
            detachCharsFromOtherSlots(building, target, slotId);
            JSONArray ids = slot.getJSONArray("charInstIds");
            if (ids == null) {
                ids = new JSONArray();
                slot.put("charInstIds", ids);
            }
            for (int i = 0; i < ids.size(); i++) {
                ids.set(i, i < target.size() ? target.getIntValue(i) : -1);
            }
            for (int i = ids.size(); i < target.size(); i++) {
                ids.add(target.getIntValue(i));
            }
            repairRoomData(userData);
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] useOnePresetQueue {} 应用第 {} 套预设 → {}",
                    slotId, index, target.toJSONString());
            return presetResult(userData, building);
        }
    }

    @PostMapping(value = {"/batchChangeWorkChar"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject batchChangeWorkChar(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /building/batchChangeWorkChar");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject rooms = building == null ? null : building.getJSONObject("rooms");
            JSONObject slots = building == null ? null : building.getJSONObject("roomSlots");
            JSONObject bad = new JSONObject(true);
            if (rooms == null || slots == null) {
                bad.put("result", 1);
                bad.put("error", "没有基建数据");
                return bad;
            }
            int applied = 0;
            java.util.List<Object[]> plan = new java.util.ArrayList<>();
            for (String type : new ArrayList<>(rooms.keySet())) {
                JSONObject bucket = rooms.getJSONObject(type);
                if (bucket == null) {
                    continue;
                }
                for (String sid : new ArrayList<>(bucket.keySet())) {
                    JSONObject node = bucket.getJSONObject(sid);
                    JSONArray presets = node == null ? null : node.getJSONArray("presetQueue");
                    if (presets == null || presets.isEmpty()) {
                        continue;
                    }
                    JSONArray target = presets.getJSONArray(0);
                    JSONObject slot = slots.getJSONObject(sid);
                    if (target == null || target.isEmpty() || slot == null) {
                        continue;
                    }
                    plan.add(new Object[]{sid, slot, target});
                }
            }
            for (Object[] item : plan) {
                String sid = (String) item[0];
                JSONObject slot = (JSONObject) item[1];
                JSONArray target = (JSONArray) item[2];
                JSONArray ids = slot.getJSONArray("charInstIds");
                if (ids == null) {
                    ids = new JSONArray();
                    slot.put("charInstIds", ids);
                }
                for (int i = 0; i < ids.size(); i++) {
                    ids.set(i, i < target.size() ? target.getIntValue(i) : -1);
                }
                for (int i = ids.size(); i < target.size(); i++) {
                    ids.add(target.getIntValue(i));
                }
                applied++;
            }
            if (applied == 0) {
                bad.put("result", 1);
                bad.put("error", "没有任何房间保存了排班预设");
                return bad;
            }
            repairRoomData(userData);
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] batchChangeWorkChar 套用 {} 个房间的预设", applied);
            return presetResult(userData, building);
        }
    }

    @PostMapping(value = {"/batchRestChar"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject batchRestChar(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /building/batchRestChar");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSON.parseObject(latestAccount.getUser());
            JSONObject building = userData.getJSONObject("building");
            JSONObject slots = building == null ? null : building.getJSONObject("roomSlots");
            JSONObject bad = new JSONObject(true);
            if (slots == null) {
                bad.put("result", 1);
                bad.put("error", "没有基建数据");
                return bad;
            }
            // 先补槽位 charInstIds 占位（老存档宿舍是空数组 [] → 补成 -1 占位），
            // 并把心情结算到 now。不补占位的话这里算出的空床位永远是 0 个，「一键休息」返回 0 人。
            syncBuildingCharsPlacement(building, userData);
            normalizeAllSlotCharInstIds(building);
            JSONObject buildingChars = building.getJSONObject("chars");
            if (buildingChars == null) {
                buildingChars = new JSONObject(true);
                building.put("chars", buildingChars);
            }
            long now = ArknightsApplication.getTimestamp();
            try {
                advanceBuildingTime(userData, now);
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[batchRestChar] 时间推进失败: {}", e.toString());
            }

            // 空床位（宿舍槽里 id <= 0 的位置）与在岗干员位置
            java.util.List<String> emptySeatSlots = new java.util.ArrayList<>();
            java.util.List<Integer> emptySeatIndexes = new java.util.ArrayList<>();
            java.util.Map<Integer, String> workerSlotOf = new java.util.HashMap<>();
            java.util.Map<Integer, Integer> workerIndexOf = new java.util.HashMap<>();
            java.util.List<String> dormSlotIds = new java.util.ArrayList<>();
            for (String sid : new ArrayList<>(slots.keySet())) {
                JSONObject slot = slots.getJSONObject(sid);
                if (slot == null) {
                    continue;
                }
                String type = slot.getString("roomId");
                JSONArray ids = slot.getJSONArray("charInstIds");
                if (ids == null) {
                    continue;
                }
                if ("DORMITORY".equals(type)) {
                    // 直接在本函数里再补一次占位：老存档宿舍 charInstIds=[] 时，空床位就是从这里被算出来的
                    normalizeSlotCharInstIds(slot, type);
                    dormSlotIds.add(sid);
                    for (int i = 0; i < ids.size(); i++) {
                        if (ids.getIntValue(i) <= 0) {
                            emptySeatSlots.add(sid);
                            emptySeatIndexes.add(i);
                        }
                    }
                } else {
                    for (int i = 0; i < ids.size(); i++) {
                        int v = ids.getIntValue(i);
                        if (v > 0) {
                            workerSlotOf.put(v, sid);
                            workerIndexOf.put(v, i);
                        }
                    }
                }
            }
            if (dormSlotIds.isEmpty()) {
                bad.put("result", 1);
                bad.put("error", "没有宿舍");
                return bad;
            }

            // 候选：所有心情没满（ap < CHAR_AP_MAX）的干员 —— 这就是旧逻辑完全漏掉的那一类，
            // 尤其是「撤下后 roomSlotId == "" 的空闲 0 心情干员」。空闲态优先、ap 越低越先休息。
            final java.util.Map<Integer, Integer> apOf = new java.util.HashMap<>();
            final java.util.Set<Integer> idleSet = new java.util.HashSet<>();
            java.util.List<Integer> candidates = new java.util.ArrayList<>();
            for (String key : new ArrayList<>(buildingChars.keySet())) {
                JSONObject c = buildingChars.getJSONObject(key);
                if (c == null) {
                    continue;
                }
                Integer instId;
                try {
                    instId = Integer.valueOf(key);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                int ap = c.containsKey("ap") ? c.getIntValue("ap") : CHAR_AP_MAX;
                if (ap >= CHAR_AP_MAX) {
                    continue;
                }
                // 已经在宿舍里的人不用再安排
                String ownSlot = c.getString("roomSlotId");
                JSONObject ownSlotNode = ownSlot == null || ownSlot.isEmpty() ? null : slots.getJSONObject(ownSlot);
                if (ownSlotNode != null && "DORMITORY".equals(ownSlotNode.getString("roomId"))) {
                    continue;
                }
                apOf.put(instId, ap);
                if (ownSlot == null || ownSlot.isEmpty()) {
                    idleSet.add(instId);
                }
                candidates.add(instId);
            }
            java.util.Collections.sort(candidates, (a, b) -> {
                Integer apa = apOf.get(a);
                Integer apb = apOf.get(b);
                int va = apa == null ? CHAR_AP_MAX : apa;
                int vb = apb == null ? CHAR_AP_MAX : apb;
                if (va != vb) {
                    return va - vb;
                }
                boolean ia = idleSet.contains(a);
                boolean ib = idleSet.contains(b);
                if (ia != ib) {
                    return ia ? -1 : 1;
                }
                return a - b;
            });

            java.util.List<Integer> restedIds = new java.util.ArrayList<>();
            int swapped = 0;
            for (Integer instId : candidates) {
                JSONObject c = buildingChars.getJSONObject(String.valueOf(instId));
                if (c == null) {
                    continue;
                }
                String oldSlot = workerSlotOf.get(instId);
                Integer oldIdx = workerIndexOf.get(instId);
                String seatSlotId;
                int seatIdx;
                boolean displacedIntoWorkSlot = false;
                if (!emptySeatSlots.isEmpty()) {
                    int last = emptySeatSlots.size() - 1;
                    seatSlotId = emptySeatSlots.remove(last);
                    seatIdx = emptySeatIndexes.remove(last);
                } else {
                    // 宿舍满了：把宿舍里心情最好的人换出来，回到申请者的工作槽位（保留原有「换出」语义）
                    if (oldSlot == null || oldIdx == null) {
                        continue;
                    }
                    JSONObject fromSlotNode = slots.getJSONObject(oldSlot);
                    JSONArray fromIds = fromSlotNode == null ? null : fromSlotNode.getJSONArray("charInstIds");
                    if (fromIds == null) {
                        continue;
                    }
                    int bestIdx = -1;
                    int bestAp = -1;
                    String bestSlotId = null;
                    int bestSeat = -1;
                    for (String did : dormSlotIds) {
                        JSONObject dslot = slots.getJSONObject(did);
                        JSONArray dids = dslot == null ? null : dslot.getJSONArray("charInstIds");
                        if (dids == null) {
                            continue;
                        }
                        for (int i = 0; i < dids.size(); i++) {
                            int occ = dids.getIntValue(i);
                            if (occ <= 0) {
                                continue;
                            }
                            JSONObject oc = buildingChars.getJSONObject(String.valueOf(occ));
                            int oap = oc == null ? CHAR_AP_MAX : oc.getIntValue("ap");
                            if (oap > bestAp) {
                                bestAp = oap;
                                bestIdx = occ;
                                bestSlotId = did;
                                bestSeat = i;
                            }
                        }
                    }
                    if (bestIdx <= 0 || bestAp <= c.getIntValue("ap")) {
                        continue;
                    }
                    // 被换出的宿舍干员直接回到申请者的工作槽位
                    fromIds.set(oldIdx, bestIdx);
                    JSONObject oc = buildingChars.getJSONObject(String.valueOf(bestIdx));
                    if (oc != null) {
                        oc.put("roomSlotId", oldSlot);
                        oc.put("index", oldIdx);
                        oc.put("changeScale", calcCharChangeScale(oc, fromSlotNode,
                                fromSlotNode.getString("roomId"), null));
                        oc.put("lastApAddTime", now);
                        clearCharNormalBubble(oc);
                    }
                    if ("TRAINING".equals(fromSlotNode.getString("roomId"))) {
                        java.util.List<Integer> one = new java.util.ArrayList<>();
                        one.add(bestIdx);
                        clearTrainingChar(building, oldSlot, one);
                    }
                    seatSlotId = bestSlotId;
                    seatIdx = bestSeat;
                    swapped++;
                    displacedIntoWorkSlot = true;
                }
                // 申请者离开原槽位（空床位场景；换出场景原位已被被换出者占用）
                if (!displacedIntoWorkSlot && oldSlot != null && oldIdx != null && !oldSlot.equals(seatSlotId)) {
                    JSONObject fromSlotNode = slots.getJSONObject(oldSlot);
                    JSONArray fromIds = fromSlotNode == null ? null : fromSlotNode.getJSONArray("charInstIds");
                    if (fromIds != null && oldIdx < fromIds.size()) {
                        fromIds.set(oldIdx, -1);
                    }
                    if ("TRAINING".equals(fromSlotNode == null ? null : fromSlotNode.getString("roomId"))) {
                        java.util.List<Integer> one = new java.util.ArrayList<>();
                        one.add(instId);
                        clearTrainingChar(building, oldSlot, one);
                    }
                }
                JSONObject seatSlot = slots.getJSONObject(seatSlotId);
                JSONArray seatIds = seatSlot == null ? null : seatSlot.getJSONArray("charInstIds");
                if (seatIds == null || seatIdx >= seatIds.size()) {
                    continue;
                }
                seatIds.set(seatIdx, instId);
                JSONObject roomsBucketNow = building.getJSONObject("rooms");
                JSONObject dormBucket = roomsBucketNow == null ? null : roomsBucketNow.getJSONObject("DORMITORY");
                JSONObject dormRoomNode = dormBucket == null ? null : dormBucket.getJSONObject(seatSlotId);
                c.put("roomSlotId", seatSlotId);
                c.put("index", seatIdx);
                c.put("changeScale", calcCharChangeScale(c, seatSlot, "DORMITORY", dormRoomNode));
                c.put("lastApAddTime", now);
                clearCharNormalBubble(c);
                restedIds.add(instId);
            }

            if (restedIds.isEmpty() && swapped == 0) {
                bad.put("result", 1);
                bad.put("error", "没有可休息的干员或没有宿舍");
                return bad;
            }
            repairRoomData(userData);
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[building] batchRestChar 休息 {} 人，换出 {} 人（剩余空床位 {} 个）",
                    restedIds.size(), swapped, emptySeatSlots.size());
            return presetResult(userData, building);
        }
    }

    // ─────────────── 加工站家具分解 / DIY 预设（3 个缺失接口） ───────────────

    /**
     * 加工站分解家具（客户端路由 {@code building/workshopDecomposition}）。
     *
     * <p>产物定义在 {@code building_data.customData.furnitures[furnId]}：
     * {@code processedProductId}（家具零件 = 3401）、{@code processedProductCount}、{@code canBeDestroy}。
     * 只允许分解「未摆放」的份数（{@code count - inUse}）。
     */
    @PostMapping(value = {"/workshopDecomposition"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject workshopDecomposition(@RequestHeader(value = "secret", required = false) String secret,
                                            @RequestBody(required = false) JSONObject jsonBody,
                                            HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /building/workshopDecomposition " + jsonBody);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        if (jsonBody == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "请求体不能为空");
            return bad;
        }
        // 兼容三种请求形态：furnitureList:[{id,count}] / furnitures / furnitureId+count
        JSONArray list = jsonBody.getJSONArray("furnitureList");
        if (list == null) {
            list = jsonBody.getJSONArray("furnitures");
        }
        if (list == null) {
            String oneId = jsonBody.getString("furnitureId");
            if (oneId == null) {
                oneId = jsonBody.getString("id");
            }
            if (oneId != null) {
                JSONObject one = new JSONObject(true);
                one.put("id", oneId);
                one.put("count", Math.max(1, jsonBody.getIntValue("count")));
                list = new JSONArray();
                list.add(one);
            }
        }
        if (list == null || list.isEmpty()) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "缺少 furnitureList");
            return bad;
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject buildingNode = userData.getJSONObject("building");
            if (buildingNode == null) {
                buildingNode = new JSONObject(true);
                userData.put("building", buildingNode);
            }
            JSONObject furniture = buildingNode.getJSONObject("furniture");
            if (furniture == null) {
                furniture = new JSONObject(true);
                buildingNode.put("furniture", furniture);
            }
            JSONObject table = ArknightsApplication.buildingFurnitureData;
            JSONObject furnitureDelta = new JSONObject(true);
            JSONObject inventory = userData.getJSONObject("inventory");
            if (inventory == null) {
                inventory = new JSONObject(true);
                userData.put("inventory", inventory);
            }
            JSONObject inventoryDelta = new JSONObject(true);
            java.util.Map<String, Integer> products = new java.util.LinkedHashMap<>();
            for (int i = 0; i < list.size(); i++) {
                JSONObject req = list.getJSONObject(i);
                if (req == null) {
                    continue;
                }
                String furnId = req.getString("id");
                if (furnId == null) {
                    furnId = req.getString("furnitureId");
                }
                int want = Math.max(1, req.getIntValue("count"));
                if (furnId == null) {
                    continue;
                }
                JSONObject def = table == null ? null : table.getJSONObject(furnId);
                if (def == null || !def.getBooleanValue("canBeDestroy")) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "该家具不可分解: " + furnId);
                    return bad;
                }
                String productId = def.getString("processedProductId");
                int perCount = def.getIntValue("processedProductCount");
                if (productId == null || perCount <= 0) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "该家具没有分解产物: " + furnId);
                    return bad;
                }
                JSONObject own = furniture.getJSONObject(furnId);
                int have = own == null ? 0 : own.getIntValue("count");
                int inUse = own == null ? 0 : own.getIntValue("inUse");
                if (have - inUse < want) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "家具数量不足（可用 " + Math.max(0, have - inUse) + "，请求 " + want + "）: " + furnId);
                    return bad;
                }
                int left = have - want;
                if (left <= 0 && inUse <= 0) {
                    furniture.remove(furnId);
                } else {
                    own.put("count", left);
                    furniture.put(furnId, own);
                }
                JSONObject oneDelta = new JSONObject(true);
                oneDelta.put("count", Math.max(0, left));
                if (own != null) {
                    oneDelta.put("inUse", own.getIntValue("inUse"));
                }
                furnitureDelta.put(furnId, oneDelta);
                products.merge(productId, perCount * want, Integer::sum);
            }
            if (furnitureDelta.isEmpty()) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "没有可分解的家具");
                return bad;
            }
            for (java.util.Map.Entry<String, Integer> e : products.entrySet()) {
                inventory.put(e.getKey(), inventory.getIntValue(e.getKey()) + e.getValue());
                inventoryDelta.put(e.getKey(), inventory.getIntValue(e.getKey()));
            }
            userDao.setUserData(uid, userData);

            // 文档：results 返回单个 ItemBundle 对象（多产物时按数组返回）
            Object results;
            if (products.size() == 1) {
                java.util.Map.Entry<String, Integer> e = products.entrySet().iterator().next();
                JSONObject bundle = new JSONObject(true);
                bundle.put("id", e.getKey());
                bundle.put("type", "MATERIAL");
                bundle.put("count", e.getValue());
                results = bundle;
            } else {
                JSONArray arr = new JSONArray();
                for (java.util.Map.Entry<String, Integer> e : products.entrySet()) {
                    JSONObject bundle = new JSONObject(true);
                    bundle.put("id", e.getKey());
                    bundle.put("type", "MATERIAL");
                    bundle.put("count", e.getValue());
                    arr.add(bundle);
                }
                results = arr;
            }
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("furniture", furnitureDelta);
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            if (!inventoryDelta.isEmpty()) {
                modified.put("inventory", inventoryDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("results", results);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[building] 家具分解完成：{} 项家具 → {}", furnitureDelta.size(), products);
            return result;
        }
    }

    /** 重命名 DIY 预设方案（客户端路由 {@code building/changePresetName}） */
    @PostMapping(value = {"/changePresetName"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject changePresetName(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject jsonBody,
                                       HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/changePresetName " + jsonBody);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        String presetId = jsonBody == null ? null : jsonBody.getString("presetId");
        if (presetId == null) {
            presetId = jsonBody == null ? null : jsonBody.getString("solutionId");
        }
        if (presetId == null) {
            presetId = jsonBody == null ? null : jsonBody.getString("id");
        }
        String name = jsonBody == null ? null : jsonBody.getString("name");
        if (presetId == null || name == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "presetId / name 不能为空");
            return bad;
        }
        final String presetIdFinal = presetId;
        final String nameFinal = name;
        Account account = userDao.queryAccountBySecret(secret).get(0);
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject buildingNode = userData.getJSONObject("building");
            JSONObject presets = buildingNode == null ? null : buildingNode.getJSONObject("diyPresetSolutions");
            if (presets == null || presets.getJSONObject(presetIdFinal) == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "预设方案不存在: " + presetIdFinal);
                return bad;
            }
            JSONObject preset = presets.getJSONObject(presetIdFinal);
            preset.put("name", nameFinal);
            userDao.setUserData(uid, userData);
            JSONObject presetDelta = new JSONObject(true);
            presetDelta.put("name", nameFinal);
            JSONObject presetsDelta = new JSONObject(true);
            presetsDelta.put(presetIdFinal, presetDelta);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("diyPresetSolutions", presetsDelta);
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }

    /** 保存 DIY 预设方案（客户端路由 {@code building/saveDiyPresetSolution}） */
    @PostMapping(value = {"/saveDiyPresetSolution"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject saveDiyPresetSolution(@RequestHeader(value = "secret", required = false) String secret,
                                            @RequestBody(required = false) JSONObject jsonBody,
                                            HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /building/saveDiyPresetSolution " + jsonBody);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        if (jsonBody == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "请求体不能为空");
            return bad;
        }
        String presetId = jsonBody.getString("presetId");
        if (presetId == null) {
            presetId = jsonBody.getString("solutionId");
        }
        if (presetId == null) {
            presetId = jsonBody.getString("id");
        }
        if (presetId == null) {
            presetId = "1";
        }
        JSONObject solution = jsonBody.getJSONObject("solution");
        if (solution == null) {
            solution = jsonBody.getJSONObject("presetSolution");
        }
        if (solution == null) {
            solution = jsonBody.getJSONObject("data");
        }
        if (solution == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "缺少 solution");
            return bad;
        }
        final String presetIdFinal = presetId;
        final JSONObject solutionFinal = solution;
        final String nameFinal = jsonBody.getString("name");
        Account account = userDao.queryAccountBySecret(secret).get(0);
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject buildingNode = userData.getJSONObject("building");
            if (buildingNode == null) {
                buildingNode = new JSONObject(true);
                userData.put("building", buildingNode);
            }
            JSONObject presets = buildingNode.getJSONObject("diyPresetSolutions");
            if (presets == null) {
                presets = new JSONObject(true);
                buildingNode.put("diyPresetSolutions", presets);
            }
            JSONObject preset = presets.getJSONObject(presetIdFinal);
            if (preset == null) {
                preset = new JSONObject(true);
            }
            preset.putAll(solutionFinal);
            if (nameFinal != null) {
                preset.put("name", nameFinal);
            }
            presets.put(presetIdFinal, preset);
            userDao.setUserData(uid, userData);
            JSONObject presetsDelta = new JSONObject(true);
            presetsDelta.put(presetIdFinal, preset);
            JSONObject buildingDelta = new JSONObject(true);
            buildingDelta.put("diyPresetSolutions", presetsDelta);
            JSONObject modified = new JSONObject(true);
            modified.put("building", buildingDelta);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }

}

