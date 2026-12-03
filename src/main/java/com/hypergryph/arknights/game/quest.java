package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.decrypt.Utils;
import com.hypergryph.arknights.core.function.MissionHelper;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.core.pojo.SearchAssistCharList;
import com.hypergryph.arknights.core.pojo.UserInfo;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

import static com.hypergryph.arknights.ArknightsApplication.mainStage;
import static com.hypergryph.arknights.ArknightsApplication.stageTable;

@RestController
@RequestMapping({"/quest"})
public class quest {

    public quest() {
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String> BATTLE_STAGE =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 本次战斗是否用了助战（uid → true），battleStart 写、battleFinish 读 */
    private static final java.util.concurrent.ConcurrentHashMap<Long, Boolean> ASSIST_BATTLES =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> BATTLE_CREATED =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long BATTLE_ID_TTL_SECONDS = 6 * 3600L;

    /*private static String registerBattle(String stageId) {
        long now = System.currentTimeMillis() / 1000L;
        for (java.util.Iterator<java.util.Map.Entry<String, Long>> it = BATTLE_CREATED.entrySet().iterator(); it.hasNext(); ) {
            java.util.Map.Entry<String, Long> entry = it.next();
            if (now - entry.getValue() > BATTLE_ID_TTL_SECONDS) {
                BATTLE_STAGE.remove(entry.getKey());
                it.remove();
            }
        }
        String battleId = java.util.UUID.randomUUID().toString();
        BATTLE_STAGE.put(battleId, stageId);
        BATTLE_CREATED.put(battleId, now);
        return battleId;
    }

    private static String resolveBattleStage(String battleId) {
        if (battleId == null) {
            return null;
        }
        String stageId = BATTLE_STAGE.remove(battleId);
        BATTLE_CREATED.remove(battleId);
        return stageId != null ? stageId : battleId;
    }
    */ //模拟官服的stageId加密术

    @PostMapping(
            value = {"/battleStart"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject BattleStart(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        ArknightsApplication.LOGGER.info("Received JSON: " + JsonBody.toJSONString());
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/battleStart");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            String stageId = JsonBody.getString("stageId");
            int isReplay = JsonBody.getIntValue("isReplay");
            int startTs = JsonBody.getIntValue("startTs");
            int usePracticeTicket = JsonBody.getIntValue("usePracticeTicket");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    // 助战：客户端在 battleStart 里带 assistFriend（含助战干员信息）。
                    // 记一下这场用了助战，battleFinish 里推进「使用助战通关」任务。
                    if (JsonBody.getJSONObject("assistFriend") != null) {
                        ASSIST_BATTLES.put(uid, Boolean.TRUE);
                        ArknightsApplication.LOGGER.info("[quest] uid={} 本场使用助战: {}", uid,
                                JsonBody.getJSONObject("assistFriend").getString("nickName"));
                    } else {
                        ASSIST_BATTLES.remove(uid);
                    }
                    JSONObject stage_table = stageTable.getJSONObject(stageId);
                    JSONObject result;
            if (!UserSyncData.getJSONObject("dungeon").getJSONObject("stages").containsKey(stageId)) {
                // 未解锁：存档里没有这个关卡的记录就直接拒绝。
                // 以前这里会自动建档，导致任何请求都能把后面的关卡塞进存档（提前开放）
                ArknightsApplication.LOGGER.warn("[battleStart] uid={} 尝试打未解锁关卡 {}，已拒绝", uid, stageId);
                result = new JSONObject(true);
                result.put("result", 1);
                result.put("error", "关卡未解锁: " + stageId);
                return result;
            }

                    if (usePracticeTicket == 1) {
                        UserSyncData.getJSONObject("status").put("practiceTicket", UserSyncData.getJSONObject("status").getIntValue("practiceTicket") - 1);
                        UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("practiceTimes", 1);
                    }
                    UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("startTimes", UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("startTimes") + 1);

                    JSONObject apStatus = UserSyncData.getJSONObject("status");
                    int apCostNow = Math.max(0, stage_table.getIntValue("apCost"));
                    boolean apProtect = UserSyncData.getJSONObject("dungeon").getJSONObject("stages")
                            .getJSONObject(stageId).getIntValue("noCostCnt") == 1;
                    if (usePracticeTicket != 1 && !apProtect && apCostNow > 0) {
                        int apLeft = apStatus.getIntValue("ap") - apCostNow;
                        apStatus.put("ap", Math.max(0, apLeft));
                        ArknightsApplication.LOGGER.info("[battleStart] 扣理智 {} → {}（关卡 {} 消耗 {}）",
                                apLeft + apCostNow, Math.max(0, apLeft), stageId, apCostNow);
                    }
                    userDao.setUserData(uid, UserSyncData);
                    result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject dungeon = new JSONObject(true);
                    JSONObject stages = new JSONObject(true);
                    stages.put(stageId, UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId));
                    dungeon.put("stages", stages);
                    modified.put("dungeon", dungeon);
                    modified.put("status", UserSyncData.getJSONObject("status"));
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    result.put("result", 0);
                    result.put("battleId", /*registerBattle(stageId)*/ stageId);
                    result.put("isApProtect", 0);
                    result.put("apFailReturn", stage_table.getIntValue("apFailReturn"));
                    // 官服抓包（2026-10-28 /quest/battleStart）响应固定带这两个字段
                    result.put("inApProtectPeriod", false);
                    result.put("notifyPowerScoreNotEnoughIfFailed", false);
                    if (UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("noCostCnt") == 1) {
                        result.put("isApProtect", 1);
                        result.put("apFailReturn", stage_table.getIntValue("apCost"));
                    }

                    if (stage_table.getIntValue("apCost") == 0) {
                        result.put("isApProtect", 0);
                        result.put("apFailReturn", 0);
                    }

                    if (usePracticeTicket == 1) {
                        result.put("isApProtect", 0);
                        result.put("apFailReturn", 0);
                    }

                    return result;
                }
            }
        }
    }
    @PostMapping(
            value = {"/battleFinish"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject BattleFinish(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        // 1. 初始化与基础验证
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/battleFinish");
        ArknightsApplication.LOGGER.info("battleData:" + JsonBody);

        JSONObject result = new JSONObject(true);
        JSONArray firstReward = new JSONArray();

        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        }

        // 2. 验证用户
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }

        Account account = Accounts.get(0);
        Long uid = account.getUid();

        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banResult = new JSONObject(true);
            banResult.put("statusCode", 403);
            banResult.put("error", "Bad Request");
            banResult.put("message", "error");
            return banResult;
        }

        // 3. 获取用户数据
        JSONObject UserSyncData = JSON.parseObject(account.getUser());
        JSONObject BattleData = null;
        try {
            BattleData = Utils.BattleData_decrypt(JsonBody.getString("data"),
                    UserSyncData.getJSONObject("pushFlags").getString("status"));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[battleFinish] 解密对战数据抛错 uid={}: {}", uid, e.toString());
        }

        // 解密失败（payload 被篡改 / 字段不匹配）时优雅返回，别让 500 冒到客户端
        if (BattleData == null) {
            String rawData = JsonBody.getString("data");
            ArknightsApplication.LOGGER.warn("[battleFinish] 对战数据解密失败 uid={} dataLen={}", uid,
                    rawData == null ? 0 : rawData.length());
            result.put("result", 1);
            result.put("error", "无效的对战数据");
            return result;
        }

        String battleId = BattleData.getString("battleId");
        String stageId = /*resolveBattleStage(battleId);*/ battleId;
        JSONObject stage_table = stageId == null ? null : stageTable.getJSONObject(stageId);
        if (stage_table == null) {
            ArknightsApplication.LOGGER.warn("[battleFinish] 找不到战斗记录 battleId={}（stageId={}）", battleId, stageId);
            result.put("result", 1);
            result.put("error", "找不到这次战斗的记录: battleId=" + battleId);
            return result;
        }

        // 4. 获取关卡解锁信息
        JSONObject stageClear = new JSONObject();
        if (ArknightsApplication.mainStage.containsKey(stageId)) {
            stageClear = ArknightsApplication.mainStage.getJSONObject(stageId);
        } else {
            stageClear.put("next", (Object)null);
            stageClear.put("star", (Object)null);
            stageClear.put("sub", (Object)null);
            stageClear.put("hard", (Object)null);
        }

        // 5. 处理练习模式
        // 活动关卡（act55side_01 等）首次打时 dungeon.stages 里还没有这条记录，先补一条空记录
        JSONObject dungeonStages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
        if (dungeonStages.getJSONObject(stageId) == null) {
            JSONObject freshStage = new JSONObject(true);
            freshStage.put("hasBattleReplay", 0);
            freshStage.put("noCostCnt", 0);
            freshStage.put("practiceTimes", 0);
            freshStage.put("completeTimes", 0);
            freshStage.put("state", 0);
            freshStage.put("stageId", stageId);
            freshStage.put("startTimes", 0);
            dungeonStages.put(stageId, freshStage);
            ArknightsApplication.LOGGER.info("[battleFinish] 补建关卡记录 " + stageId);
        }
        if (dungeonStages.getJSONObject(stageId).getIntValue("practiceTimes") == 1) {
            return handlePracticeMode(UserSyncData, uid, stageId);
        }

        // 6. 处理正常战斗
        JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars");
        JSONObject troop = new JSONObject(true);

        int DropRate = ArknightsApplication.serverConfig.getJSONObject("battle").getIntValue("dropRate");
        int completeState = BattleData.getIntValue("completeState");

        if (ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug")) {
            completeState = 3;
        }

        int apCost = stage_table.getIntValue("apCost");
        int expGain = stage_table.getIntValue("expGain");
        int goldGain = stage_table.getIntValue("goldGain");

        // 7. 处理AP消耗
        // 理智已经在 /quest/battleStart 扣过了，这里只做回体力的时间结算，apCost 传 0 避免双扣
        handleApConsumption(UserSyncData, 0, completeState, stage_table);

        // 8. 战斗失败处理
        if (completeState == 1) {
            return handleBattleFailure(UserSyncData, uid, stage_table, stageId, firstReward);
        }

        // 9. 战斗成功处理
        updateStageState(UserSyncData, stageId, completeState);

        int missionCompleteTimes = UserSyncData.getJSONObject("dungeon")
                .getJSONObject("stages").getJSONObject(stageId).getIntValue("completeTimes") + 1;
        JSONArray touchedMissions = MissionHelper.onStageCleared(UserSyncData, stageId, missionCompleteTimes);
        // 每日/周任务：通关次数、击杀数（事件驱动）
        MissionHelper.addProgress(UserSyncData, "CompleteStageAnyType", 1);
        // StageWithEnemyKill = 击败敌方领袖(boss)，用 stage_table.bossMark 判定，不是「有击杀就算」
        JSONObject stageCfgForMission = stageTable.getJSONObject(stageId);
        if (stageCfgForMission != null && stageCfgForMission.getBooleanValue("bossMark")
                && BattleData.getIntValue("killCnt") > 0) {
            MissionHelper.addProgress(UserSyncData, "StageWithEnemyKill", 1);
        }
        MissionHelper.addProgress(UserSyncData, "EnemyKillInAnyStage", BattleData.getIntValue("killCnt"));
        if (Boolean.TRUE.equals(ASSIST_BATTLES.remove(uid))) {
            MissionHelper.addProgress(UserSyncData, "StageWithAssistChar", 1);
        }
        // 新服开启活动 V3：打完一局立刻重算见习任务进度（不用等重进主界面）
        MissionHelper.refreshGuideV3(UserSyncData);
        if (!touchedMissions.isEmpty()) {
            ArknightsApplication.LOGGER.info("[MissionHelper] 本次达成任务: " + touchedMissions.toJSONString());
        }

        // 10. 首次通关奖励
        boolean FirstClear = checkFirstClear(UserSyncData, stageId);
        JSONObject recruit = new JSONObject();
        JSONObject charGet = null;
        if (FirstClear) {
            charGet = handleFirstClearRewards(UserSyncData, stageId, chars, troop, firstReward);
            if (stageId.equals("main_00-02") ) {
                recruit = handleNormalGachaUnlock(UserSyncData, uid);
            }
        }

        // 11. 关卡解锁
        JSONArray unlockStages = new JSONArray();
        JSONArray unlockStagesObject = new JSONArray();
        handleStageUnlock(UserSyncData, stageId, completeState, unlockStages, unlockStagesObject, FirstClear);

        // 12. 发放奖励
        JSONObject rewards = calculateRewards(UserSyncData, stage_table, completeState, FirstClear, DropRate, firstReward);

        // 13. 更新干员好感度
        updateOperatorFavor(UserSyncData, BattleData, stage_table, completeState);

        // 14. 构建返回结果
        result.put("result", 0);
        result.put("alert", new JSONArray());
        result.put("suggestFriend", true);
        result.put("apFailReturn", 0);
        result.putAll(rewards);
        if (charGet != null) {
            result.put("charGet", charGet);
        }
        result.put("unlockStages", unlockStages);
        withOfficialBattleFinishDefaults(result);

        // 15. 构建玩家数据变更
        // 14.1 活动代币（ACTIVITY_ITEM）→ modified.activity
        JSONObject activityRewardDelta = buildActivityRewardDelta(UserSyncData, result);
        JSONObject playerDataDelta = buildPlayerDataDelta(UserSyncData, unlockStagesObject, stageId, troop);
        playerDataDelta.getJSONObject("modified").put("recruit", recruit);
        if (stageId.equals("main_00-10")) {
            playerDataDelta.getJSONObject("modified").put("checkIn", UserSyncData.getJSONObject("checkIn").getJSONObject("newbiePackage"));
        }
        if (activityRewardDelta != null) {
            JSONObject modForAct = playerDataDelta.getJSONObject("modified");
            JSONObject actMod = modForAct.getJSONObject("activity");
            if (actMod == null) {
                modForAct.put("activity", activityRewardDelta);
            } else {
                for (String t : activityRewardDelta.keySet()) {
                    JSONObject srcGroup = activityRewardDelta.getJSONObject(t);
                    JSONObject dstGroup = actMod.getJSONObject(t);
                    if (dstGroup == null) {
                        actMod.put(t, srcGroup);
                    } else {
                        for (String id : srcGroup.keySet()) {
                            dstGroup.put(id, srcGroup.getJSONObject(id));
                        }
                    }
                }
            }
        }
        // 15.1 任务有变化时把 mission 一起下发（buildPlayerDataDelta 不含 mission）
        if (!touchedMissions.isEmpty()) {
            playerDataDelta.getJSONObject("modified").put("mission", UserSyncData.getJSONObject("mission"));
        }
        result.put("playerDataDelta", playerDataDelta);
        UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("completeTimes", UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("completeTimes") + 1);

        // 16. 保存数据
        userDao.setUserData(uid, UserSyncData);
        ArknightsApplication.LOGGER.info(result.toJSONString());

        return result;
    }

    // ========== 辅助方法实现 ==========
    private JSONObject handleNormalGachaUnlock(JSONObject UserSyncData,long uid) {
        UserSyncData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots").getJSONObject("0").put("state", 1);
        UserSyncData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots").getJSONObject("1").put("state", 1);
        JSONObject recruit = UserSyncData.getJSONObject("recruit");
        userDao.setUserData(uid, UserSyncData);
        return  recruit;
    }

    private int resolveDropType(String dropType) {
        return switch (dropType) {
            case "ONCE" -> 1;
            case "NORMAL" -> 2;
            case "RARE" -> 3;
            case "ADDITIONAL" -> 4;
            case "COMPLETE" -> 8;
            default -> 0;
        };
    }

    private int resolveOccPercent(String occPercent) {
        return switch (occPercent) {
            case "ALWAYS" -> 0;
            case "ALMOST" -> 1;
            case "SOMETIMES" -> 4;
            default -> 0;
        };
    }

    private JSONObject handlePracticeMode(JSONObject UserSyncData, Long uid, String stageId) {
        UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("practiceTimes", 0);

        if (UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("state") == 0) {
            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("state", 1);
        }

        userDao.setUserData(uid, UserSyncData);

        JSONObject chars = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject result = new JSONObject(true);

        JSONObject dungeon = new JSONObject(true);
        JSONObject stages = new JSONObject(true);
        stages.put(stageId, UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId));
        dungeon.put("stages", stages);

        result.put("status", UserSyncData.getJSONObject("status"));
        result.put("dungeon", dungeon);

        troop.put("deleted", new JSONObject(true));
        troop.put("modified", result);

        chars.put("playerDataDelta", troop);
        chars.put("result", 0);
        withOfficialBattleFinishDefaults(chars);

        return chars;
    }

    private static void withOfficialBattleFinishDefaults(JSONObject result) {
        putDefault(result, "apFailReturn", 0);
        putDefault(result, "expScale", 1);
        putDefault(result, "goldScale", 1);
        putDefault(result, "rewards", new JSONArray());
        putDefault(result, "firstRewards", new JSONArray());
        putDefault(result, "unlockStages", new JSONArray());
        putDefault(result, "unusualRewards", new JSONArray());
        putDefault(result, "additionalRewards", new JSONArray());
        putDefault(result, "furnitureRewards", new JSONArray());
        putDefault(result, "overrideRewards", new JSONArray());
        putDefault(result, "alert", new JSONArray());
        putDefault(result, "pryResult", new JSONArray());
        putDefault(result, "itemReturn", new JSONArray());
        putDefault(result, "extra", new JSONObject(true));
        putDefault(result, "suggestFriend", true);
    }

    private static void putDefault(JSONObject target, String key, Object value) {
        if (target != null && !target.containsKey(key)) {
            target.put(key, value);
        }
    }

    private void handleApConsumption(JSONObject UserSyncData, int apCost, int completeState, JSONObject stage_table) {
        int nowTime = (int)(new Date().getTime() / 1000L);
        int lastApAddTime = UserSyncData.getJSONObject("status").getIntValue("lastApAddTime");
        int addAp = (nowTime - lastApAddTime) / 360;

        if (UserSyncData.getJSONObject("status").getIntValue("ap") < UserSyncData.getJSONObject("status").getIntValue("maxAp")) {
            if (UserSyncData.getJSONObject("status").getIntValue("ap") + addAp >= UserSyncData.getJSONObject("status").getIntValue("maxAp")) {
                UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("maxAp"));
                UserSyncData.getJSONObject("status").put("lastApAddTime", nowTime);
            } else if (addAp != 0) {
                UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("ap") + addAp);
                UserSyncData.getJSONObject("status").put("lastApAddTime", nowTime);
            }
        }

        UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("ap") - apCost);
    }

    private JSONObject handleBattleFailure(JSONObject UserSyncData, Long uid, JSONObject stage_table, String stageId,
                                           JSONArray firstReward) {
        int apFailReturn = stage_table.getIntValue("apFailReturn");
        if (UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("noCostCnt") == 1) {
            apFailReturn = stage_table.getIntValue("apCost");
            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("noCostCnt", 0);
        }

        int nowTime = (int)(new Date().getTime() / 1000L);
        int lastApAddTime = UserSyncData.getJSONObject("status").getIntValue("lastApAddTime");
        int addAp = (nowTime - lastApAddTime) / 360;

        if (UserSyncData.getJSONObject("status").getIntValue("ap") < UserSyncData.getJSONObject("status").getIntValue("maxAp")) {
            if (UserSyncData.getJSONObject("status").getIntValue("ap") + addAp >= UserSyncData.getJSONObject("status").getIntValue("maxAp")) {
                UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("maxAp"));
                UserSyncData.getJSONObject("status").put("lastApAddTime", nowTime);
            } else {
                UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("ap") + addAp);
                UserSyncData.getJSONObject("status").put("lastApAddTime", nowTime);
            }
        }

        UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("ap") + apFailReturn);
        UserSyncData.getJSONObject("status").put("lastApAddTime", nowTime);
        userDao.setUserData(uid, UserSyncData);

        JSONObject result = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        JSONObject modified = new JSONObject(true);

        // 与官服抓包（parsed/007_01、008_00、009_00、011_00、020_00、parsed_1723/023_00 等 10 例）一致：
        //   result=0、apFailReturn=该关 apCost、expScale=goldScale=1、四类奖励全空、
        //   modified.status 只回 {exp, gold}（AP 不在这里，客户端按 apFailReturn 自己加），
        //   **不下发 dungeon.stages**（失败不写 completeTimes / state）
        result.put("additionalRewards", new JSONArray());
        result.put("alert", new JSONArray());
        result.put("firstRewards", new JSONArray());
        result.put("furnitureRewards", new JSONArray());
        result.put("unlockStages", new JSONArray());
        result.put("unusualRewards", new JSONArray());
        result.put("rewards", new JSONArray());
        result.put("expScale", 1);
        result.put("goldScale", 1);
        result.put("apFailReturn", apFailReturn);
        withOfficialBattleFinishDefaults(result);

        JSONObject statusDelta = new JSONObject(true);
        statusDelta.put("exp", UserSyncData.getJSONObject("status").getIntValue("exp"));
        statusDelta.put("gold", UserSyncData.getJSONObject("status").getIntValue("gold"));
        modified.put("status", statusDelta);

        playerDataDelta.put("deleted", new JSONObject(true));
        playerDataDelta.put("modified", modified);

        result.put("playerDataDelta", playerDataDelta);
        result.put("result", 0);

        return result;
    }

    /**
     * 战斗结算后写关卡状态。
     * 只要打赢了（completeState >= 2）就一律记 3 = 已通关，
     * 这样依赖「已通关」的判定（日常 CompleteAnyStage、见习任务 stage 条件）立刻生效，
     * 不必等客户端再走一次 finishStoryStage。
     */
    private void updateStageState(JSONObject UserSyncData, String stageId, int completeState) {
        JSONObject stages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
        JSONObject stages_data = stages.getJSONObject(stageId);
        if (stages_data == null) {
            stages_data = new JSONObject(true);
            stages_data.put("hasBattleReplay", 0);
            stages_data.put("noCostCnt", 0);
            stages_data.put("practiceTimes", 0);
            stages_data.put("completeTimes", 0);
            stages_data.put("state", 0);
            stages_data.put("stageId", stageId);
            stages_data.put("startTimes", 0);
            stages.put(stageId, stages_data);
        }
        if (completeState >= 2) {
            // 官服 state = 星级：0=已解锁未通关，2=二星过关，3=三星过关
            int star = Math.min(completeState, 3);
            if (star > stages_data.getIntValue("state")) {
                stages_data.put("state", star);
            }
        }
    }

    private boolean checkFirstClear(JSONObject UserSyncData, String stageId) {
        int complete = UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("completeTimes");
        return complete == 0;
    }

    private JSONObject handleFirstClearRewards(JSONObject UserSyncData, String stageId,
                                               JSONObject chars, JSONObject troop, JSONArray firstReward) {
        JSONObject charGet = null;
        // 阿米娅模板解锁（升变）：近卫 ← main_08-16 通关、医疗 ← main_14-20 通关
        int amiyaUnlocked = com.hypergryph.arknights.core.chartemplate.AmiyaTemplate
                .unlockByStage(UserSyncData, stageId);
        if (amiyaUnlocked > 0) {
            // 升变改的是干员对象本身，必须把它塞进本次响应，否则客户端要重登才看得到
            String amiyaInstId = com.hypergryph.arknights.core.chartemplate.AmiyaTemplate
                    .findInstId(UserSyncData);
            if (amiyaInstId != null && chars.getJSONObject(amiyaInstId) != null) {
                JSONObject deltaChars = troop.getJSONObject("chars");
                if (deltaChars == null) {
                    deltaChars = new JSONObject(true);
                    troop.put("chars", deltaChars);
                }
                deltaChars.put(amiyaInstId, chars.getJSONObject(amiyaInstId));
                ArknightsApplication.LOGGER.info("[amiya] 升变后把干员 " + amiyaInstId + " 放进本次 modified.troop.chars");
            }
        }

        JSONArray displayDetailRewards = stageTable.getJSONObject(stageId).getJSONObject("stageDropInfo").getJSONArray("displayDetailRewards");
        ArknightsApplication.LOGGER.info("DDR:" + displayDetailRewards.toJSONString());

        for (int i = 0; i < displayDetailRewards.size(); i++) {
            JSONObject reward = displayDetailRewards.getJSONObject(i);
            int dropType = resolveDropType(reward.getString("dropType"));
            String reward_id = reward.getString("id");
            String reward_type = reward.getString("type");

            if (dropType == 1 || dropType == 8) {
                JSONObject rewardCharGet = handleFirstClearReward(UserSyncData, reward_id, reward_type, chars, troop);
                if (rewardCharGet != null) {
                    charGet = rewardCharGet;
                }
                if (!"CHAR".equals(reward_type)) {
                    JSONObject filteredReward = new JSONObject();
                    filteredReward.put("type", reward_type);
                    filteredReward.put("id", reward_id);
                    filteredReward.put("count", 1);
                    firstReward.add(filteredReward);
                }
            }
        }
        ArknightsApplication.LOGGER.info("First rewards extracted: " + firstReward.toJSONString());
        return charGet;
    }

    private JSONObject handleFirstClearReward(JSONObject UserSyncData, String reward_id, String reward_type,
                                              JSONObject chars, JSONObject troop) {
        if (!reward_type.equals("CHAR")) {
            // 处理非干员奖励
            handleNonCharFirstClearReward(UserSyncData, reward_id, reward_type);
            return null;
        } else {
            // 处理干员奖励
            JSONObject charGet = handleCharFirstClearReward(UserSyncData, reward_id, chars, troop);
            ArknightsApplication.LOGGER.info("rewardSId:" + reward_id);
            return charGet;
        }
    }

    private void handleNonCharFirstClearReward(JSONObject UserSyncData, String reward_id, String reward_type) {
        switch (reward_type) {
            case "MATERIAL":
            case "CARD_EXP":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + 1);
                break;
            case "ACTIVITY_ITEM":
                grantActivityItem(UserSyncData, reward_id, 1);
                break;
            case "DIAMOND":
                UserSyncData.getJSONObject("status").put("androidDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("androidDiamond") + 1);
                UserSyncData.getJSONObject("status").put("iosDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("iosDiamond") + 1);
                break;
            case "GOLD":
                UserSyncData.getJSONObject("status").put("gold",
                        UserSyncData.getJSONObject("status").getIntValue("gold") + 1);
                break;
            case "TKT_RECRUIT":
                UserSyncData.getJSONObject("status").put("recruitLicense",
                        UserSyncData.getJSONObject("status").getIntValue("recruitLicense") + 1);
                break;
            case "FURN":
                if (!UserSyncData.getJSONObject("building").getJSONObject("furniture").containsKey(reward_id)) {
                    JSONObject furniture = new JSONObject(true);
                    furniture.put("count", 1);
                    furniture.put("inUse", 0);
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").put(reward_id, furniture);
                } else {
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id)
                            .put("count", UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id).getIntValue("count") + 1);
                }
                break;
        }
    }

    private JSONObject handleCharFirstClearReward(JSONObject UserSyncData, String reward_id,
                                                  JSONObject chars, JSONObject troop) {
        String randomCharId = reward_id;
        Pattern pattern = Pattern.compile("char_(\\d+)_");
        Matcher matcher = pattern.matcher(reward_id);
        ArknightsApplication.LOGGER.info("rewardSId:" + reward_id);

        int charId = 0;
        if (matcher.find()) {
            charId = Integer.parseInt(matcher.group(1));
            ArknightsApplication.LOGGER.info("提取到的数字是: " + charId);
        } else {
            ArknightsApplication.LOGGER.info("未匹配到数字");
        }

        JSONObject char_data = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charId));
        // 检查是否已拥有该干员


        if (char_data == null) {
            // 新干员
            return handleNewCharReward(UserSyncData, randomCharId, chars, troop);
        } else {
            // 已有干员
            return handleExistingCharReward(UserSyncData, randomCharId, char_data, chars, troop);
        }
    }

    private JSONObject handleNewCharReward(JSONObject UserSyncData, String randomCharId,
                                           JSONObject chars, JSONObject troop) {
        JSONObject get_char = new JSONObject(true);
        JSONObject char_data = new JSONObject(true);
        JSONArray skilsArray = ArknightsApplication.characterJson.getJSONObject(randomCharId).getJSONArray("skills");
        JSONArray skils = new JSONArray();

        for (int i = 0; i < skilsArray.size(); i++) {
            JSONObject new_skils = new JSONObject(true);
            new_skils.put("skillId", skilsArray.getJSONObject(i).getString("skillId"));
            new_skils.put("state", 0);
            new_skils.put("specializeLevel", 0);
            new_skils.put("completeUpgradeTime", -1);

            JSONObject unlockCond = skilsArray.getJSONObject(i).getJSONObject("unlockCond");
            String phase = unlockCond != null ? unlockCond.getString("phase") : "";
            new_skils.put("unlock", "PHASE_0".equals(phase) ? 1 : 0);

            skils.add(new_skils);
        }
        //提取CharId
        Pattern pattern = Pattern.compile("char_(\\d+)_");
        Matcher matcher = pattern.matcher(randomCharId);

        int charId = 0;
        if (matcher.find()) {
            charId = Integer.parseInt(matcher.group(1));
            ArknightsApplication.LOGGER.info("提取到的数字是: " + charId);
        } else {
            ArknightsApplication.LOGGER.info("未匹配到数字");
        }

        char_data.put("instId", charId);
        char_data.put("charId", randomCharId);
        char_data.put("favorPoint", 0);
        char_data.put("potentialRank", 0);
        char_data.put("mainSkillLvl", 1);
        char_data.put("skin", randomCharId + "#1");
        char_data.put("level", 1);
        char_data.put("exp", 0);
        char_data.put("evolvePhase", 0);
        char_data.put("gainTime", new Date().getTime() / 1000L);
        char_data.put("skills", skils);
        char_data.put("voiceLan", "CN_MANDARIN");
        char_data.put("defaultSkillIndex", skils.isEmpty() ? -1 : 0);
        char_data.put("starMark", 0);
        char_data.put("currentEquip", (Object) null);
        char_data.put("equip", com.hypergryph.arknights.core.work.processArray.buildEquipSlots(randomCharId));
        ArknightsApplication.LOGGER.info("CD:"+ char_data);


        UserSyncData.getJSONObject("troop").getJSONObject("chars").put(String.valueOf(charId), char_data);
        UserSyncData.getJSONObject("building").getJSONObject("chars")
                .put(String.valueOf(charId), createBuildingCharacter(randomCharId));

        JSONObject charGroup = new JSONObject(true);
        charGroup.put("favorPoint", 0);
        UserSyncData.getJSONObject("troop").getJSONObject("charGroup").put(randomCharId, charGroup);
        JSONObject newCharGroup = new JSONObject(true);
        newCharGroup.put(randomCharId, charGroup);
        troop.put("charGroup", newCharGroup);

        get_char.put("charInstId", charId);
        get_char.put("charId", randomCharId);
        get_char.put("isNew", 1);

        JSONArray itemGet = new JSONArray();
        JSONObject hggShard = new JSONObject(true);
        hggShard.put("type", "HGG_SHD");
        hggShard.put("id", "4004");
        hggShard.put("count", 1);
        itemGet.add(hggShard);

        UserSyncData.getJSONObject("status").put("hggShard", UserSyncData.getJSONObject("status").getIntValue("hggShard") + 1);
        get_char.put("itemGet", itemGet);
        UserSyncData.getJSONObject("inventory").put("p_" + randomCharId, 0);

        JSONObject newCharInst = new JSONObject(true);
        newCharInst.put(String.valueOf(charId), char_data);
        chars.put(String.valueOf(charId), char_data);
        troop.put("chars", newCharInst);
        return get_char;
    }

    private JSONObject createBuildingCharacter(String charId) {
        JSONObject buildingChar = new JSONObject(true);
        buildingChar.put("charId", charId);
        buildingChar.put("lastApAddTime", System.currentTimeMillis() / 1000L);
        buildingChar.put("ap", 8640000);
        buildingChar.put("roomSlotId", "");
        buildingChar.put("index", -1);
        buildingChar.put("changeScale", 0);

        JSONObject bubble = new JSONObject(true);
        for (String type : Arrays.asList("normal", "assist", "private")) {
            JSONObject entry = new JSONObject(true);
            entry.put("add", -1);
            entry.put("ts", 0);
            bubble.put(type, entry);
        }
        buildingChar.put("bubble", bubble);
        buildingChar.put("workTime", 0);
        buildingChar.put("privateRooms", new JSONArray());
        return buildingChar;
    }

    private JSONObject handleExistingCharReward(JSONObject UserSyncData, String randomCharId, JSONObject char_data,
                                                JSONObject chars, JSONObject troop) {
        int charInstId = char_data.getIntValue("instId");
        JSONObject get_char = new JSONObject(true);
        get_char.put("charInstId", charInstId);
        get_char.put("charId", randomCharId);
        get_char.put("isNew", 0);

        int potentialRank = char_data.getIntValue("potentialRank");
        int reward_rarity = ArknightsApplication.getCharRarity(randomCharId);

        String itemName = null;
        String itemType = null;
        String itemId = null;
        int cur = 0;

        switch (reward_rarity) {
            case 0:
            case 1:
                itemName = "lggShard";
                itemType = "LGG_SHD";
                itemId = "4005";
                cur = reward_rarity == 0 ? 1 : 1;
                break;
            case 2:
                itemName = "lggShard";
                itemType = "LGG_SHD";
                itemId = "4005";
                cur = 5;
                break;
            case 3:
                itemName = "lggShard";
                itemType = "LGG_SHD";
                itemId = "4005";
                cur = 30;
                break;
            case 4:
                itemName = "hggShard";
                itemType = "HGG_SHD";
                itemId = "4004";
                cur = potentialRank != 5 ? 5 : 8;
                break;
            case 5:
                itemName = "hggShard";
                itemType = "HGG_SHD";
                itemId = "4004";
                cur = potentialRank != 5 ? 10 : 15;
                break;
        }

        JSONArray itemGet = new JSONArray();
        JSONObject shard = new JSONObject(true);
        shard.put("type", itemType);
        shard.put("id", itemId);
        shard.put("count", cur);
        itemGet.add(shard);

        UserSyncData.getJSONObject("status").put(itemName, UserSyncData.getJSONObject("status").getIntValue(itemName) + cur);

        JSONObject potentialItem = new JSONObject(true);
        potentialItem.put("type", "MATERIAL");
        potentialItem.put("id", "p_" + randomCharId);
        potentialItem.put("count", 1);
        itemGet.add(potentialItem);

        get_char.put("itemGet", itemGet);
        UserSyncData.getJSONObject("inventory").put("p_" + randomCharId,
                UserSyncData.getJSONObject("inventory").getIntValue("p_" + randomCharId) + 1);

        JSONObject charinstId = new JSONObject(true);
        charinstId.put(String.valueOf(charInstId), char_data);
        chars.put(String.valueOf(charInstId), char_data);
        troop.put("chars", charinstId);
        return get_char;
    }

    private void handleStageUnlock(JSONObject UserSyncData, String stageId, int completeState,
                                   JSONArray unlockStages, JSONArray unlockStagesObject, boolean firstClear) {
        // 前置判空：关卡表里必须存在（主关卡表不一定有——活动关就在 Activity 段）
        JSONObject mainStageObj = mainStage.getJSONObject(stageId);
        JSONObject stageTableObj = stageTable.getJSONObject(stageId);
        if (stageTableObj == null) {
            ArknightsApplication.LOGGER.warn("handleStageUnlock: stageId not found -> " + stageId);
            return;
        }
        if (mainStageObj == null) {
            // 活动关：按 data/battle/stage.json 的 Activity 段 + stage_table.unlockCondition 解锁后续
            int unlocked = unlockActivityStages(UserSyncData, stageId, completeState,
                    unlockStages, unlockStagesObject);
            if (unlocked > 0) {
                ArknightsApplication.LOGGER.info("[quest] 活动关卡解锁 " + unlocked + " 张（打完 " + stageId + "）");
            }
            return;
        }

        // ========== 1. 解锁后续关卡 ==========
        String nextStageId = mainStageObj.getString("next");
        String subStageId = mainStageObj.getString("sub");
        if (nextStageId != null) {
            addStageUnlock(UserSyncData, stageId, nextStageId, unlockStages, unlockStagesObject);

            String mainStageProgress = UserSyncData.getJSONObject("status").getString("mainStageProgress");
            String stageType = stageTableObj.getString("stageType");

            if (!nextStageId.equals(stageId)
                    && (firstClear || stageId.equals(mainStageProgress))
                    && ("MAIN".equals(stageType) || "SUB".equals(stageType))) {
                UserSyncData.getJSONObject("status").put("mainStageProgress", nextStageId);
            }
        }
        if (stageId.equals("main_00-10")) {
            UserSyncData.getJSONObject("checkIn").getJSONObject("newbiePackage").put("open", true);
            UserSyncData.getJSONObject("checkIn").getJSONObject("newbiePackage").put("finish", ArknightsApplication.getTimestamp() + 1209600);
            UserSyncData.getJSONObject("checkIn").getJSONObject("newbiePackage").put("stopSale", ArknightsApplication.getTimestamp() + 1209600);
        }

        // ========== 2. 解锁支线关卡 ==========
        if (subStageId != null) {
            addStageUnlock(UserSyncData, stageId, subStageId, unlockStages, unlockStagesObject);
        }

        // ========== 3. 三星通关解锁 ==========
        if (completeState == 3) {
            String starStageId = mainStageObj.getString("star");
            if (starStageId != null) {
                addStageUnlock(UserSyncData, stageId, starStageId, unlockStages, unlockStagesObject);
            }

            String hardStageId = mainStageObj.getString("hard");
            if (hardStageId != null) {
                addStageUnlock(UserSyncData, stageId, hardStageId, unlockStages, unlockStagesObject);
            }
        }

        ArknightsApplication.LOGGER.info("UNLS:" + unlockStages);
        ArknightsApplication.LOGGER.info("UNLSO:" + unlockStagesObject);

        // ========== 4. 剿灭作战解锁 ==========
        // 永久开放的三张（camp_01/02/03）走主表 data/battle/stage.json 的 sub/star/next 链：
        //   main_01-05.sub = camp_01、main_02-08.star = camp_02、camp_02.next = camp_03
        // 这里只处理 data/battle/campaignStages.json 里的非永久关卡（camp_r_*）。
        int campUnlocked = unlockCampaignStages(UserSyncData, unlockStages, unlockStagesObject);
        if (campUnlocked > 0) {
            ArknightsApplication.LOGGER.info("[quest] 剿灭解锁 " + campUnlocked + " 张图");
        }
    }

    public static int applyStageUnlocks(JSONObject UserSyncData) {
        JSONObject dungeon = UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        JSONObject table = ArknightsApplication.mainStage;
        if (stages == null || table == null) {
            return 0;
        }
        int added = 0;
        java.util.List<String> cleared = new java.util.ArrayList<>(stages.keySet());
        java.util.Collections.sort(cleared);
        for (String id : cleared) {
            JSONObject entry = stages.getJSONObject(id);
            // 官服「PASS」= state > 0（剿灭关通关后是 2，没有三星概念）
            if (entry == null || entry.getIntValue("state") <= 0) {
                continue;
            }
            JSONObject cfg = table.getJSONObject(id);
            if (cfg == null) {
                continue;
            }
            java.util.List<String> targets = new java.util.ArrayList<>();
            targets.add(cfg.getString("next"));
            targets.add(cfg.getString("sub"));
            targets.add(cfg.getString("hard"));
            targets.add(cfg.getString("star"));
            for (String target : targets) {
                if (target == null || target.isEmpty() || target.equals(id) || stages.containsKey(target)) {
                    continue;
                }
                JSONObject one = new JSONObject(true);
                one.put("stageId", target);
                one.put("hasBattleReplay", 0);
                one.put("practiceTimes", 0);
                one.put("completeTimes", 0);
                one.put("state", 0);
                one.put("startTimes", 0);
                stages.put(target, one);
                added++;
            }
        }
        return added;
    }

    public static int unlockCampaignByConditions(JSONObject UserSyncData, JSONArray unlockStages,
                                                 JSONArray unlockStagesObject) {
        JSONObject dungeon = UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        JSONObject table = ArknightsApplication.stageTable;
        if (stages == null || table == null) {
            return 0;
        }
        int added = 0;
        java.util.List<String> ids = new java.util.ArrayList<>(table.keySet());
        java.util.Collections.sort(ids);
        for (String id : ids) {
            JSONObject stage = table.getJSONObject(id);
            if (stage == null || !"CAMPAIGN".equals(stage.getString("stageType"))) {
                continue;
            }
            if (stages.containsKey(id)) {
                continue;
            }
            JSONArray conds = stage.getJSONArray("unlockCondition");
            if (conds == null || conds.isEmpty()) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < conds.size(); i++) {
                JSONObject cond = conds.getJSONObject(i);
                String needId = cond.getString("stageId");
                JSONObject needStage = needId == null ? null : stages.getJSONObject(needId);
                if (needStage == null || needStage.getIntValue("state") <= 0) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            JSONObject entry = new JSONObject(true);
            entry.put("stageId", id);
            entry.put("hasBattleReplay", 0);
            entry.put("practiceTimes", 0);
            entry.put("completeTimes", 0);
            entry.put("state", 0);
            entry.put("startTimes", 0);
            stages.put(id, entry);
            if (unlockStages != null) {
                unlockStages.add(id);
            }
            if (unlockStagesObject != null) {
                unlockStagesObject.add(entry);
            }
            added++;
        }
        return added;
    }

    public static int unlockCampaignStages(JSONObject UserSyncData, JSONArray unlockStages,
                                           JSONArray unlockStagesObject) {
        JSONObject dungeon = UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        JSONObject table = ArknightsApplication.campaignStages;
        if (stages == null || table == null || table.isEmpty()) {
            return 0;
        }
        int added = 0;
        java.util.List<String> ids = new java.util.ArrayList<>(table.keySet());
        java.util.Collections.sort(ids);
        for (String id : ids) {
            if (stages.containsKey(id)) {
                continue;
            }
            JSONObject cfg = table.getJSONObject(id);
            String needId = cfg == null ? null : cfg.getString("unlock");
            if (needId == null || needId.isEmpty()) {
                continue;
            }
            JSONObject needStage = stages.getJSONObject(needId);
            if (needStage == null || needStage.getIntValue("state") <= 0) {
                continue;
            }
            JSONObject entry = new JSONObject(true);
            entry.put("stageId", id);
            entry.put("hasBattleReplay", 0);
            entry.put("practiceTimes", 0);
            entry.put("completeTimes", 0);
            entry.put("state", 0);
            entry.put("startTimes", 0);
            stages.put(id, entry);
            if (unlockStages != null) {
                unlockStages.add(id);
            }
            if (unlockStagesObject != null) {
                unlockStagesObject.add(entry);
            }
            added++;
        }
        return added;
    }

    /**
     * 活动关卡解锁（打完 stageId 之后）
     *   1) Activity 段手写的 next（data/battle/stage.json → ArknightsApplication.activityStage）
     *   2) stage_table.unlockCondition 里「前置=stageId 且 PASS」的关卡全部满足即解锁
     * 新解锁条目的字段与官服抓包一致：{stageId, completeTimes, startTimes, practiceTimes, state, hasBattleReplay}
     */
    private int unlockActivityStages(JSONObject UserSyncData, String clearedStageId, int completeState,
            JSONArray unlockStages, JSONArray unlockStagesObject) {
        JSONObject stages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
        int added = 0;

        // 1) 手写链
        JSONObject actCfg = ArknightsApplication.activityStage == null ? null
                : ArknightsApplication.activityStage.getJSONObject(clearedStageId);
        if (actCfg != null) {
            for (String key : new String[]{"next", "sub"}) {
                String target = actCfg.getString(key);
                if (target != null && !target.equals(clearedStageId) && !stages.containsKey(target)) {
                    stages.put(target, createActivityStageEntry(target));
                    unlockStages.add(target);
                    unlockStagesObject.add(stages.getJSONObject(target));
                    added++;
                }
            }
            if (completeState == 3) {
                for (String key : new String[]{"star", "hard"}) {
                    String target = actCfg.getString(key);
                    if (target != null && !target.equals(clearedStageId) && !stages.containsKey(target)) {
                        stages.put(target, createActivityStageEntry(target));
                        unlockStages.add(target);
                        unlockStagesObject.add(stages.getJSONObject(target));
                        added++;
                    }
                }
            }
        }

        // 2) 条件表反查：所有 unlockCondition 都满足、且前置里包含 clearedStageId
        java.util.List<String> ids = new java.util.ArrayList<>(stageTable.keySet());
        java.util.Collections.sort(ids);
        for (String id : ids) {
            if (stages.containsKey(id)) {
                continue;
            }
            JSONObject cfg = stageTable.getJSONObject(id);
            if (cfg == null) {
                continue;
            }
            JSONArray conds = cfg.getJSONArray("unlockCondition");
            if (conds == null || conds.isEmpty()) {
                continue;
            }
            boolean mentionsCleared = false;
            boolean ok = true;
            for (int i = 0; i < conds.size(); i++) {
                JSONObject cond = conds.getJSONObject(i);
                if (cond == null) {
                    continue;
                }
                String needId = cond.getString("stageId");
                if (clearedStageId.equals(needId)) {
                    mentionsCleared = true;
                }
                JSONObject needStage = needId == null ? null : stages.getJSONObject(needId);
                if (needStage == null || needStage.getIntValue("state") <= 0) {
                    ok = false;
                    break;
                }
            }
            if (!ok || !mentionsCleared) {
                continue;
            }
            stages.put(id, createActivityStageEntry(id));
            unlockStages.add(id);
            unlockStagesObject.add(stages.getJSONObject(id));
            added++;
        }
        return added;
    }

    private static JSONObject createActivityStageEntry(String stageId) {
        JSONObject one = new JSONObject(true);
        one.put("stageId", stageId);
        one.put("completeTimes", 0);
        one.put("startTimes", 0);
        one.put("practiceTimes", 0);
        one.put("state", 0);
        one.put("hasBattleReplay", 0);
        return one;
    }

    /** 登录/同步时把该解锁的活动关一次补齐（给老存档用） */
    public static int applyActivityUnlocks(JSONObject UserSyncData) {
        JSONObject dungeon = UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        if (stages == null || stageTable == null) {
            return 0;
        }
        int added = 0;
        java.util.List<String> ids = new java.util.ArrayList<>(stageTable.keySet());
        java.util.Collections.sort(ids);
        for (String id : ids) {
            if (stages.containsKey(id)) {
                continue;
            }
            JSONObject cfg = stageTable.getJSONObject(id);
            if (cfg == null) {
                continue;
            }
            JSONArray conds = cfg.getJSONArray("unlockCondition");
            if (conds == null || conds.isEmpty()) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < conds.size(); i++) {
                JSONObject cond = conds.getJSONObject(i);
                String needId = cond == null ? null : cond.getString("stageId");
                JSONObject needStage = needId == null ? null : stages.getJSONObject(needId);
                if (needStage == null || needStage.getIntValue("state") <= 0) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            stages.put(id, createActivityStageEntry(id));
            added++;
        }
        return added;
    }

    private void addStageUnlock(JSONObject UserSyncData, String currentStageId, String targetStageId,
                                JSONArray unlockStages, JSONArray unlockStagesObject) {
        JSONObject stages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
        if (targetStageId == null || targetStageId.equals(currentStageId) || stages.containsKey(targetStageId)) {
            return;
        }

        JSONObject newStage = createNewStageEntry(targetStageId);
        stages.put(targetStageId, newStage);
        unlockStages.add(targetStageId);
        unlockStagesObject.add(newStage);
    }

    private JSONObject createNewStageEntry(String stageId) {
        JSONObject newStage = new JSONObject(true);
        newStage.put("stageId", stageId);
        newStage.put("hasBattleReplay", 0);
        newStage.put("noCostCnt", 1);
        newStage.put("practiceTimes", 0);
        newStage.put("completeTimes", 0);
        newStage.put("state", 0);
        newStage.put("startTimes", 0);
        return newStage;
    }

    /** itemId → {活动类型, 活动id}：activity_table.basicInfo 的活动 id 前缀匹配
     *  例：act55side_token_record → {TYPE_ACT55SIDE, act55side} */
    private static String[] resolveActivityOfItem(String itemId) {
        if (itemId == null) {
            return null;
        }
        JSONObject table = com.hypergryph.arknights.game.activity.activityTable();
        JSONObject basic = table == null ? null : table.getJSONObject("basicInfo");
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
        if (type == null) {
            return null;
        }
        return new String[]{type, best};
    }

    /** 活动代币入账：user.activity.<类型>.<actId>.coin += count */
    private static boolean grantActivityItem(JSONObject UserSyncData, String itemId, int count) {
        String[] at = resolveActivityOfItem(itemId);
        if (at == null) {
            return false;
        }
        JSONObject activity = UserSyncData.getJSONObject("activity");
        if (activity == null) {
            activity = new JSONObject(true);
            UserSyncData.put("activity", activity);
        }
        JSONObject group = activity.getJSONObject(at[0]);
        if (group == null) {
            group = new JSONObject(true);
            activity.put(at[0], group);
        }
        JSONObject st = group.getJSONObject(at[1]);
        if (st == null) {
            st = new JSONObject(true);
            group.put(at[1], st);
        }
        st.put("coin", st.getIntValue("coin") + count);
        ArknightsApplication.LOGGER.info("[activity] 活动代币 " + itemId + " x" + count
                + " -> " + at[0] + "/" + at[1] + " coin=" + st.getIntValue("coin"));
        return true;
    }

    /** 从结算结果里收集 ACTIVITY_ITEM，生成 modified.activity 增量 */
    private static JSONObject buildActivityRewardDelta(JSONObject UserSyncData, JSONObject result) {
        JSONObject delta = new JSONObject(true);
        for (String key : new String[]{"rewards", "firstRewards", "unusualRewards", "additionalRewards"}) {
            JSONArray arr = result == null ? null : result.getJSONArray(key);
            if (arr == null) {
                continue;
            }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject r = arr.getJSONObject(i);
                if (r == null || !"ACTIVITY_ITEM".equals(r.getString("type"))) {
                    continue;
                }
                String[] at = resolveActivityOfItem(r.getString("id"));
                if (at == null) {
                    continue;
                }
                JSONObject activity = UserSyncData.getJSONObject("activity");
                JSONObject groupNow = activity == null ? null : activity.getJSONObject(at[0]);
                JSONObject st = groupNow == null ? null : groupNow.getJSONObject(at[1]);
                if (st == null) {
                    continue;
                }
                JSONObject g = delta.getJSONObject(at[0]);
                if (g == null) {
                    g = new JSONObject(true);
                    delta.put(at[0], g);
                }
                JSONObject state = new JSONObject(true);
                state.put("coin", st.getIntValue("coin"));
                g.put(at[1], state);
            }
        }
        return delta.isEmpty() ? null : delta;
    }

    private JSONObject calculateRewards(JSONObject UserSyncData, JSONObject stage_table,
                                        int completeState, boolean FirstClear, int DropRate,
                                        JSONArray firstReward) {
        JSONObject result = new JSONObject();

        // 初始化奖励数组
        JSONArray additionalRewards = new JSONArray();
        JSONArray unusualRewards = new JSONArray();
        JSONArray furnitureRewards = new JSONArray();
        JSONArray firstRewards = new JSONArray();
        JSONArray rewards = new JSONArray();

        // 处理基础奖励
        int expGain = stage_table.getIntValue("expGain");
        int goldGain = stage_table.getIntValue("goldGain");

        if (completeState == 3) {
            expGain = (int)(expGain * 1.2);
            goldGain = (int)(goldGain * 1.2);
            result.put("goldScale", 1.2);
            result.put("expScale", 1.2);
        } else {
            result.put("goldScale", 1);
            result.put("expScale", 1);
        }

        // 发放金币
        if (goldGain != 0) {
            UserSyncData.getJSONObject("status").put("gold",
                    UserSyncData.getJSONObject("status").getIntValue("gold") + goldGain);

            JSONObject goldReward = new JSONObject(true);
            goldReward.put("count", goldGain);
            goldReward.put("id", 4001);
            goldReward.put("type", "GOLD");
            rewards.add(goldReward);
        }

        // 发放经验
        if (expGain != 0) {
            handleExpReward(UserSyncData, expGain);
        }

        // 处理掉落奖励
        JSONArray displayDetailRewards = stage_table.getJSONObject("stageDropInfo").getJSONArray("displayDetailRewards");

        for (int i = 0; i < displayDetailRewards.size(); i++) {
            JSONObject reward = displayDetailRewards.getJSONObject(i);
            int occPercent = resolveOccPercent(reward.getString("occPercent"));
            int dropType = resolveDropType(reward.getString("dropType"));
            int reward_count = 1 * DropRate;
            String reward_id = reward.getString("id");
            String reward_type = reward.getString("type");

            // 根据掉落类型和概率处理奖励
            handleDropReward(UserSyncData, occPercent, dropType, reward_count, reward_id, reward_type,
                    completeState, FirstClear, additionalRewards, unusualRewards,
                    furnitureRewards, firstRewards, rewards);
        }

        // 设置返回结果
        result.put("additionalRewards", additionalRewards);
        result.put("unusualRewards", unusualRewards);
        result.put("furnitureRewards", furnitureRewards);
        result.put("firstRewards", firstReward);
        result.put("rewards", rewards);

        return result;
    }

    private void handleExpReward(JSONObject UserSyncData, int expGain) {
        JSONArray playerExpMap = JSON.parseArray("[500,800,1240,1320,1400,1480,1560,1640,1720,1800,1880,1960,2040,2120,2200,2280,2360,2440,2520,2600,2680,2760,2840,2920,3000,3080,3160,3240,3350,3460,3570,3680,3790,3900,4200,4500,4800,5100,5400,5700,6000,6300,6600,6900,7200,7500,7800,8100,8400,8700,9000,9500,10000,10500,11000,11500,12000,12500,13000,13500,14000,14500,15000,15500,16000,17000,18000,19000,20000,21000,22000,23000,24000,25000,26000,27000,28000,29000,30000,31000,32000,33000,34000,35000,36000,37000,38000,39000,40000,41000,42000,43000,44000,45000,46000,47000,48000,49000,50000,51000,52000,54000,56000,58000,60000,62000,64000,66000,68000,70000,73000,76000,79000,82000,85000,88000,91000,94000,97000,100000]");
        JSONArray playerApMap = JSON.parseArray("[82,84,86,88,90,91,92,93,94,95,96,97,98,99,100,101,102,103,104,105,106,107,108,109,110,111,112,113,114,115,116,117,118,119,120,120,120,120,120,121,121,121,121,121,122,122,122,122,122,123,123,123,123,123,124,124,124,124,124,125,125,125,125,125,126,126,126,126,126,127,127,127,127,127,128,128,128,128,128,129,129,129,129,129,130,130,130,130,130,130,130,130,130,130,130,130,130,130,130,130,131,131,131,131,132,132,132,132,133,133,133,133,134,134,134,134,135,135,135,135]");

        int level = UserSyncData.getJSONObject("status").getIntValue("level");
        if (level >= 120) return;

        UserSyncData.getJSONObject("status").put("exp",
                UserSyncData.getJSONObject("status").getIntValue("exp") + expGain);

        for (int i = 0; i < playerExpMap.size(); i++) {
            if (level == i + 1) {
                if (playerExpMap.getIntValue(i) - UserSyncData.getJSONObject("status").getIntValue("exp") <= 0) {
                    if (i + 2 == 120) {
                        // 满级
                        UserSyncData.getJSONObject("status").put("level", 120);
                        UserSyncData.getJSONObject("status").put("exp", 0);
                        UserSyncData.getJSONObject("status").put("maxAp", playerApMap.getIntValue(i + 1));
                        UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("maxAp"));
                    } else {
                        // 升级
                        UserSyncData.getJSONObject("status").put("level", i + 2);
                        UserSyncData.getJSONObject("status").put("exp",
                                UserSyncData.getJSONObject("status").getIntValue("exp") - playerExpMap.getIntValue(i));
                        UserSyncData.getJSONObject("status").put("maxAp", playerApMap.getIntValue(i + 1));
                        UserSyncData.getJSONObject("status").put("ap",
                                UserSyncData.getJSONObject("status").getIntValue("ap") + UserSyncData.getJSONObject("status").getIntValue("maxAp"));
                    }
                    UserSyncData.getJSONObject("status").put("lastApAddTime", (int)(new Date().getTime() / 1000L));
                }
                break;
            }
        }
    }

    private void handleDropReward(JSONObject UserSyncData, int occPercent, int dropType, int reward_count,
                                  String reward_id, String reward_type, int completeState, boolean FirstClear,
                                  JSONArray additionalRewards, JSONArray unusualRewards,
                                  JSONArray furnitureRewards, JSONArray firstRewards, JSONArray rewards) {
        // 根据掉落类型和概率处理奖励
        switch (dropType) {
            case 2: // 普通掉落
                handleNormalDrop(UserSyncData, occPercent, reward_count, reward_id, reward_type,
                        completeState, FirstClear, furnitureRewards, rewards);
                break;
            case 3: // 稀有掉落
                handleRareDrop(UserSyncData, occPercent, reward_count, reward_id, reward_type,
                        unusualRewards);
                break;
            case 4: // 额外掉落
                handleExtraDrop(UserSyncData, occPercent, reward_count, reward_id, reward_type,
                        additionalRewards);
                break;
        }
    }

    private void handleNormalDrop(JSONObject UserSyncData, int occPercent, int reward_count,
                                  String reward_id, String reward_type, int completeState,
                                  boolean FirstClear, JSONArray furnitureRewards, JSONArray rewards) {
        JSONArray dropArray = new JSONArray();
        int cur = 0;

        // 根据概率初始化掉落数组
        switch (occPercent) {
            case 0: // 必定掉落
                handleGuaranteedDrop(UserSyncData, reward_count, reward_id, reward_type,
                        furnitureRewards, rewards);
                break;
            case 1: // 80%概率
                IntStream.range(0, 80).forEach(n -> dropArray.add(1));
                IntStream.range(0, 20).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, furnitureRewards, rewards);
                }
                break;
            case 2: // 50%概率
                IntStream.range(0, 50).forEach(n -> dropArray.add(1));
                IntStream.range(0, 50).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, furnitureRewards, rewards);
                }
                break;
            case 3: // 15%概率
                IntStream.range(0, 15).forEach(n -> dropArray.add(1));
                IntStream.range(0, 85).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, furnitureRewards, rewards);
                }
                break;
            case 4: // 10%概率
                IntStream.range(0, 10).forEach(n -> dropArray.add(1));
                IntStream.range(0, 90).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, furnitureRewards, rewards);
                }
                break;
        }
    }

    private void handleGuaranteedDrop(JSONObject UserSyncData, int reward_count,
                                      String reward_id, String reward_type,
                                      JSONArray furnitureRewards, JSONArray rewards) {
        switch (reward_type) {
            case "MATERIAL":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + reward_count);
                break;
            case "CARD_EXP":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + reward_count);
                break;
            case "DIAMOND":
                UserSyncData.getJSONObject("status").put("androidDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("androidDiamond") + reward_count);
                UserSyncData.getJSONObject("status").put("iosDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("iosDiamond") + reward_count);
                break;
            case "GOLD":
                UserSyncData.getJSONObject("status").put("gold",
                        UserSyncData.getJSONObject("status").getIntValue("gold") + reward_count);
                break;
            case "ACTIVITY_ITEM":
                // 活动专属代币（如 act55side_token_record）→ 活动状态里的 coin，不进仓库
                grantActivityItem(UserSyncData, reward_id, reward_count);
                break;
            case "TKT_RECRUIT":
                UserSyncData.getJSONObject("status").put("recruitLicense",
                        UserSyncData.getJSONObject("status").getIntValue("recruitLicense") + reward_count);
                break;
            case "FURN":
                if (!UserSyncData.getJSONObject("building").getJSONObject("furniture").containsKey(reward_id)) {
                    JSONObject furniture = new JSONObject(true);
                    furniture.put("count", reward_count);
                    furniture.put("inUse", 0);
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").put(reward_id, furniture);
                } else {
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id)
                            .put("count", UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id).getIntValue("count") + reward_count);
                }
                break;
        }

        JSONObject reward = new JSONObject(true);
        reward.put("count", reward_count);
        reward.put("id", reward_id);
        reward.put("type", reward_type);

        if (!reward_type.equals("FURN")) {
            rewards.add(reward);
        } else {
            furnitureRewards.add(reward);
        }
    }

    private void grantReward(JSONObject UserSyncData, String reward_id, String reward_type,
                             int reward_count, JSONArray furnitureRewards, JSONArray rewards) {
        switch (reward_type) {
            case "MATERIAL":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + reward_count);
                break;
            case "CARD_EXP":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + reward_count);
                break;
            case "DIAMOND":
                UserSyncData.getJSONObject("status").put("androidDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("androidDiamond") + reward_count);
                UserSyncData.getJSONObject("status").put("iosDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("iosDiamond") + reward_count);
                break;
            case "GOLD":
                UserSyncData.getJSONObject("status").put("gold",
                        UserSyncData.getJSONObject("status").getIntValue("gold") + reward_count);
                break;
            case "TKT_RECRUIT":
                UserSyncData.getJSONObject("status").put("recruitLicense",
                        UserSyncData.getJSONObject("status").getIntValue("recruitLicense") + reward_count);
                break;
            case "FURN":
                if (!UserSyncData.getJSONObject("building").getJSONObject("furniture").containsKey(reward_id)) {
                    JSONObject furniture = new JSONObject(true);
                    furniture.put("count", reward_count);
                    furniture.put("inUse", 0);
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").put(reward_id, furniture);
                } else {
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id)
                            .put("count", UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id).getIntValue("count") + reward_count);
                }
                break;
        }

        JSONObject reward = new JSONObject(true);
        reward.put("count", reward_count);
        reward.put("id", reward_id);
        reward.put("type", reward_type);

        if (!reward_type.equals("FURN")) {
            rewards.add(reward);
        } else {
            furnitureRewards.add(reward);
        }
    }

    private void handleRareDrop(JSONObject UserSyncData, int occPercent, int reward_count,
                                String reward_id, String reward_type, JSONArray unusualRewards) {
        JSONArray dropArray = new JSONArray();
        int cur = 0;

        switch (occPercent) {
            case 0: // 必定掉落
                grantReward(UserSyncData, reward_id, reward_type, reward_count, unusualRewards);
                break;
            case 3: // 5%概率
                IntStream.range(0, 5).forEach(n -> dropArray.add(1));
                IntStream.range(0, 95).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, unusualRewards);
                }
                break;
            case 4: // 5%概率
                IntStream.range(0, 5).forEach(n -> dropArray.add(1));
                IntStream.range(0, 95).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, unusualRewards);
                }
                break;
        }
    }

    private void grantReward(JSONObject UserSyncData, String reward_id, String reward_type,
                             int reward_count, JSONArray unusualRewards) {
        switch (reward_type) {
            case "MATERIAL":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + reward_count);
                break;
            case "CARD_EXP":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + reward_count);
                break;
            case "DIAMOND":
                UserSyncData.getJSONObject("status").put("androidDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("androidDiamond") + reward_count);
                UserSyncData.getJSONObject("status").put("iosDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("iosDiamond") + reward_count);
                break;
            case "GOLD":
                UserSyncData.getJSONObject("status").put("gold",
                        UserSyncData.getJSONObject("status").getIntValue("gold") + reward_count);
                break;
            case "TKT_RECRUIT":
                UserSyncData.getJSONObject("status").put("recruitLicense",
                        UserSyncData.getJSONObject("status").getIntValue("recruitLicense") + reward_count);
                break;
        }

        JSONObject reward = new JSONObject(true);
        reward.put("count", reward_count);
        reward.put("id", reward_id);
        reward.put("type", reward_type);
        unusualRewards.add(reward);
    }

    private void handleExtraDrop(JSONObject UserSyncData, int occPercent, int reward_count,
                                 String reward_id, String reward_type, JSONArray additionalRewards) {
        JSONArray dropArray = new JSONArray();
        int cur = 0;

        switch (occPercent) {
            case 0:
                grantReward(UserSyncData, reward_id, reward_type, reward_count, additionalRewards);
                break;
            case 3: // 5%概率
                IntStream.range(0, 5).forEach(n -> dropArray.add(1));
                IntStream.range(0, 95).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, additionalRewards);
                }
                break;
            case 4: // 25%概率
                IntStream.range(0, 25).forEach(n -> dropArray.add(1));
                IntStream.range(0, 75).forEach(n -> dropArray.add(0));
                Collections.shuffle(dropArray);
                cur = dropArray.getIntValue(new Random().nextInt(dropArray.size()));
                if (cur == 1) {
                    grantReward(UserSyncData, reward_id, reward_type, reward_count, additionalRewards);
                }
                break;
        }
    }


    private void updateOperatorFavor(JSONObject UserSyncData, JSONObject BattleData,
                                     JSONObject stage_table, int completeState) {
        int completeFavor = stage_table.getIntValue("completeFavor");
        int passFavor = stage_table.getIntValue("passFavor");
        JSONObject battleNode = BattleData.getJSONObject("battleData");
        JSONObject statsNode = battleNode == null ? null : battleNode.getJSONObject("stats");
        JSONObject charList = statsNode == null ? null : statsNode.getJSONObject("charList");
        if (charList == null || charList.isEmpty()) {
            // 活动/演习关卡或数据不全时算不了好感度，直接跳过，别 500
            return;
        }

        for (Map.Entry<String, Object> entry : charList.entrySet()) {
            String charInstId = entry.getKey();
            if (!UserSyncData.getJSONObject("troop").getJSONObject("chars").containsKey(charInstId)) {
                continue;
            }

            JSONObject charData = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(charInstId);
            String charId = charData.getString("charId");
            int currentFavor = charData.getIntValue("favorPoint");

            if (completeState != 3 && completeState != 4) {
                // 非三星通关
                charData.put("favorPoint", currentFavor + passFavor);
                if (UserSyncData.getJSONObject("troop").getJSONObject("charGroup").containsKey(charId)) {
                    UserSyncData.getJSONObject("troop").getJSONObject("charGroup").getJSONObject(charId)
                            .put("favorPoint", currentFavor + passFavor);
                }
            } else {
                // 三星通关
                charData.put("favorPoint", currentFavor + completeFavor);
                if (UserSyncData.getJSONObject("troop").getJSONObject("charGroup").containsKey(charId)) {
                    UserSyncData.getJSONObject("troop").getJSONObject("charGroup").getJSONObject(charId)
                            .put("favorPoint", currentFavor + completeFavor);
                }
            }
        }
    }

    private JSONObject buildPlayerDataDelta(JSONObject UserSyncData, JSONArray unlockStagesObject,
                                            String stageId, JSONObject troop) {
        JSONObject playerDataDelta = new JSONObject(true);
        JSONObject modified = new JSONObject(true);

        // 构建关卡数据
        JSONObject dungeon = new JSONObject(true);
        JSONObject stages = new JSONObject(true);

        for (int i = 0; i < unlockStagesObject.size(); i++) {
            String unlockedStageId = unlockStagesObject.getJSONObject(i).getString("stageId");
            stages.put(unlockedStageId, UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(unlockedStageId));
        }

        stages.put(stageId, UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId));
        dungeon.put("stages", stages);

        modified.put("dungeon", dungeon);
        modified.put("status", UserSyncData.getJSONObject("status"));
        modified.put("troop", troop);
        modified.put("inventory", UserSyncData.getJSONObject("inventory"));

        JSONObject troopChars = troop.getJSONObject("chars");
        if (troopChars != null) {
            JSONObject buildingChars = new JSONObject(true);
            JSONObject userBuildingChars = UserSyncData.getJSONObject("building").getJSONObject("chars");
            for (String charInstId : troopChars.keySet()) {
                if (userBuildingChars.containsKey(charInstId)) {
                    buildingChars.put(charInstId, userBuildingChars.getJSONObject(charInstId));
                }
            }
            if (!buildingChars.isEmpty()) {
                JSONObject building = new JSONObject(true);
                building.put("chars", buildingChars);
                modified.put("building", building);
            }
        }

        playerDataDelta.put("deleted", new JSONObject(true));
        playerDataDelta.put("modified", modified);

        return playerDataDelta;
    }


    @PostMapping(
            value = {"/squadFormation"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SquadFormation(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/squadFormation");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            String squadId = JsonBody.getString("squadId");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    UserSyncData.getJSONObject("troop").getJSONObject("squads").getJSONObject(squadId).put("slots", JsonBody.getJSONArray("slots"));
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject squads = new JSONObject(true);
                    JSONObject squad = UserSyncData.getJSONObject("troop").getJSONObject("squads").getJSONObject(squadId);
                    squads.put(squadId, squad);
                    troop.put("squads", squads);
                    modified.put("troop", troop);
                    playerDataDelta.put("modified", modified);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/saveBattleReplay"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SaveBattleReplay(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/saveBattleReplay");
        JSONObject BattleData;
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            BattleData = new JSONObject(true);
            BattleData.put("statusCode", 400);
            BattleData.put("error", "Bad Request");
            BattleData.put("message", "server is close");
            return BattleData;
        } else {
            BattleData = Utils.BattleReplay_decrypt(JsonBody.getString("battleReplay"));
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    String stageId = BattleData.getJSONObject("journal").getJSONObject("metadata").getString("stageId");
                    JSONObject stages_data = UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId);
                    stages_data.put("hasBattleReplay", 1);
                    stages_data.put("battleReplay", JsonBody.getString("battleReplay"));
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject dungeon = new JSONObject(true);
                    JSONObject stages = new JSONObject(true);
                    stages.put(stageId, UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId));
                    dungeon.put("stages", stages);
                    modified.put("dungeon", dungeon);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/getBattleReplay"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject GetBattleReplay(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/getBattleReplay");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            String stageId = JsonBody.getString("stageId");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    result.put("battleReplay", UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getString("battleReplay"));
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/changeSquadName"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject ChangeSquadName(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/changeSquadName");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            String squadId = JsonBody.getString("squadId");
            String name = JsonBody.getString("name");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    UserSyncData.getJSONObject("troop").getJSONObject("squads").getJSONObject(squadId).put("name", name);
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject squads = new JSONObject(true);
                    JSONObject squad = UserSyncData.getJSONObject("troop").getJSONObject("squads").getJSONObject(squadId);
                    squads.put(squadId, squad);
                    troop.put("squads", squads);
                    modified.put("troop", troop);
                    playerDataDelta.put("modified", modified);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    private static String professionOf(String charId) {
        try {
            JSONObject cfg = ArknightsApplication.characterJson.getJSONObject(charId);
            return cfg == null ? null : cfg.getString("profession");
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject buildAssistEntry(String uidStr, String aliasName, JSONObject status, JSONObject chars,
                                               JSONArray slots, String profession, boolean isFriend,
                                               java.util.Set<String> usedCharIds) {
        if (chars == null || slots == null || slots.isEmpty()) {
            return null;
        }
        JSONArray assistCharList = new JSONArray();
        int slotIndex = -1;
        String matchedCharId = null;
        for (int i = 0; i < slots.size(); i++) {
            JSONObject slot = slots.getJSONObject(i);
            if (slot == null) {
                continue;
            }
            String instId = slot.getString("charInstId");
            JSONObject owned = instId == null ? null : chars.getJSONObject(instId);
            if (owned == null) {
                continue;
            }
            // 干员数据基本照搬 troop.chars（skills/unlock/equip/starMark 都在里面），
            // 只做三件事：skin → skinId（客户端立绘读这个）、写入助战技能位、补空记录字段。
            JSONObject assistChar = JSONObject.parseObject(owned.toJSONString());
            String skin = owned.getString("skin");
            if (skin == null || skin.isEmpty()) {
                skin = owned.getString("charId") + "#1";
            }
            // skin 原样透传成 skinId（尾部 '+' 是存档里的正常标记，不能去掉）
            assistChar.put("skinId", skin);
            assistChar.put("skillIndex", Math.max(0, slot.getIntValue("skillIndex")));
            String equip = slot.getString("currentEquip");
            if (equip != null && !equip.isEmpty()) {
                assistChar.put("currentEquip", equip);
            }
            if (!assistChar.containsKey("crisisRecord") || assistChar.get("crisisRecord") == null) {
                assistChar.put("crisisRecord", new JSONObject(true));
            }
            if (!assistChar.containsKey("crisisV2Record") || assistChar.get("crisisV2Record") == null) {
                assistChar.put("crisisV2Record", new JSONObject(true));
            }
            assistCharList.add(assistChar);
            String charId = owned.getString("charId");
            if (slotIndex < 0 && profession != null && profession.equals(professionOf(charId))) {
                slotIndex = assistCharList.size() - 1;
                matchedCharId = charId;
            }
        }
        if (slotIndex < 0 || assistCharList.isEmpty()) {
            return null;      // 这个职业没有助战
        }
        if (usedCharIds != null && matchedCharId != null && !usedCharIds.add(matchedCharId)) {
            return null;      // 同一个干员不重复出现
        }
        JSONObject entry = new JSONObject(true);
        entry.put("uid", uidStr);
        entry.put("aliasName", aliasName == null ? "" : aliasName);
        entry.put("nickName", status == null ? "" : status.getString("nickName"));
        entry.put("nickNumber", status == null ? "" : status.getString("nickNumber"));
        entry.put("level", status == null ? 1 : status.getIntValue("level"));
        entry.put("avatarId", status == null ? "0" : status.getString("avatarId"));
        entry.put("avatar", status == null ? null : status.getJSONObject("avatar"));
        entry.put("lastOnlineTime", status == null ? 0 : status.getLongValue("lastOnlineTs"));
        entry.put("assistCharList", assistCharList);
        entry.put("assistSlotIndex", slotIndex);
        entry.put("powerScore", 140);
        entry.put("isFriend", isFriend);
        entry.put("canRequestFriend", !isFriend);
        entry.put("secretary", status == null ? null : status.getString("secretary"));
        entry.put("secretarySkinId", status == null ? null : status.getString("secretarySkinId"));
        return entry;
    }

    @PostMapping(
            value = {"/getAssistList"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject getAssistList(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/getAssistList");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            String profession = JsonBody.getString("profession");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            JSONObject result;
            if (Accounts.size() != 1) {
                result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                result = new JSONObject(true);
                result.put("statusCode", 403);
                result.put("error", "Bad Request");
                result.put("message", "error");
                return result;
            } else {
                JSONArray assistList = new JSONArray();
                JSONArray starFriendAssistList = new JSONArray();
                long uid = ((Account) Accounts.get(0)).getUid();
                JSONArray FriendList = JSONObject.parseObject(((Account) Accounts.get(0)).getFriend())
                        .getJSONArray("list");
                java.util.Set<Long> friendUids = new java.util.HashSet<>();
                java.util.Set<String> usedCharIds = new java.util.HashSet<>();
                Collections.shuffle(FriendList);

                // ① 好友的助战（最多 6 个）
                for (int i = 0; i < FriendList.size() && assistList.size() < 6; i++) {
                    // friend.list 里的元素可能是对象 {uid, alias}，也可能直接是 uid 数字
                    Object el = FriendList.get(i);
                    long friendUid = 0L;
                    String friendAlias = "";
                    if (el instanceof JSONObject) {
                        friendUid = ((JSONObject) el).getLongValue("uid");
                        String a = ((JSONObject) el).getString("alias");
                        if (a != null) {
                            friendAlias = a;
                        }
                    } else if (el instanceof Number) {
                        friendUid = ((Number) el).longValue();
                    } else if (el != null) {
                        try {
                            friendUid = Long.parseLong(String.valueOf(el).trim());
                        } catch (Exception ignored) {
                            continue;
                        }
                    }
                    if (friendUid <= 0) {
                        continue;
                    }
                    friendUids.add(friendUid);
                    if (friendUid == uid) {
                        continue;
                    }
                    List<UserInfo> userInfo = userDao.queryUserInfo(friendUid);
                    if (userInfo == null || userInfo.isEmpty()) {
                        continue;
                    }
                    JSONObject fStatus = JSONObject.parseObject(((UserInfo) userInfo.get(0)).getStatus());
                    JSONObject fChars = JSONObject.parseObject(((UserInfo) userInfo.get(0)).getChars());
                    JSONArray fSlots = JSONArray.parseArray(((UserInfo) userInfo.get(0)).getSocialAssistCharList());
                    JSONObject entry = buildAssistEntry(String.valueOf(friendUid), friendAlias, fStatus, fChars,
                            fSlots, profession, true, usedCharIds);
                    if (entry != null) {
                        assistList.add(entry);
                    }
                }

                // ② 路人的助战（凑到 9 个）
                List<SearchAssistCharList> searchAssist = userDao.SearchAssistCharList("$." + profession);
                ArknightsApplication.LOGGER.info("[quest] getAssistList prof={} 好友={} 搜索命中={} 已凑={}",
                        profession, FriendList.size(), searchAssist == null ? -1 : searchAssist.size(),
                        assistList.size());
                if (searchAssist != null) {
                    Collections.shuffle(searchAssist);
                    for (int i = 0; i < searchAssist.size() && assistList.size() < 9; i++) {
                        long thatUid;
                        try {
                            thatUid = searchAssist.get(i).getUid();
                        } catch (Exception e) {
                            continue;
                        }
                        if (thatUid <= 0 || thatUid == uid || friendUids.contains(thatUid)) {
                            continue;
                        }
                        // 搜索结果里的 JSON 列映射不稳定，统一用 queryUserInfo 重新取一次（和好友分支一致）
                        try {
                            List<UserInfo> info = userDao.queryUserInfo(thatUid);
                            if (info == null || info.isEmpty()) {
                                continue;
                            }
                            JSONObject sStatus = JSONObject.parseObject(info.get(0).getStatus());
                            JSONObject sChars = JSONObject.parseObject(info.get(0).getChars());
                            JSONArray sSlots = JSONArray.parseArray(info.get(0).getSocialAssistCharList());
                            JSONObject entry = buildAssistEntry(String.valueOf(thatUid), "", sStatus, sChars,
                                    sSlots, profession, false, usedCharIds);
                            if (entry != null) {
                                assistList.add(entry);
                            }
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[quest] 路人助战 {} 组装失败: {}", thatUid, e.toString());
                        }
                    }
                }
                result = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                playerDataDelta.put("modified", modified);
                playerDataDelta.put("deleted", new JSONObject(true));
                result.put("playerDataDelta", playerDataDelta);
                result.put("allowAskTs", 1636483552);
                result.put("assistList", assistList);
                result.put("starFriendAssistList", starFriendAssistList);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/finishStoryStage"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject finishStoryStage(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /quest/finishStoryStage");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            String stageId = JsonBody.getString("stageId");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    // isRetro=1 → 别传链；act 开头 → 活动链；其余按原主线（MainStage）路线
                    boolean isRetro = JsonBody.getIntValue("isRetro") == 1;
                    JSONObject stageClear = ArknightsApplication.resolveStageChain(stageId, isRetro);
                    if (stageClear == null) {
                        // 链里查不到 → 忽略本次请求：不改状态、不发奖励（否则随便编个 stageId 就能刷合成玉）
                        ArknightsApplication.LOGGER.warn("[finishStoryStage] {}（isRetro={}）在主线/活动/别传链里都找不到，忽略",
                                stageId, isRetro ? 1 : 0);
                        JSONObject ignored = new JSONObject(true);
                        ignored.put("result", 0);
                        ignored.put("rewards", new JSONArray());
                        ignored.put("unlockStages", new JSONArray());
                        ignored.put("alert", new JSONArray());
                        JSONObject ignoredDelta = new JSONObject(true);
                        ignoredDelta.put("modified", new JSONObject(true));
                        ignoredDelta.put("deleted", new JSONObject(true));
                        ignored.put("playerDataDelta", ignoredDelta);
                        return ignored;
                    }
                    JSONObject dungeonStages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
                    JSONObject stageRec = dungeonStages.getJSONObject(stageId);
                    if (stageRec == null) {
                        stageRec = ArknightsApplication.newStageRecord(stageId);
                        dungeonStages.put(stageId, stageRec);
                        ArknightsApplication.LOGGER.info("[finishStoryStage] {} 不在用户数据里，已补建一条空记录", stageId);
                    }
                    int stage_state = stageRec.getIntValue("state");
                    JSONArray rewards = new JSONArray();
                    JSONArray unlockStages = new JSONArray();
                    JSONArray unlockStagesObject = new JSONArray();
                    JSONArray alert = new JSONArray();
                    int DropRate = ArknightsApplication.serverConfig.getJSONObject("battle").getIntValue("dropRate");
                    JSONObject hard_unlockStage;
                    JSONObject reward;
                    if (stage_state != 3) {
                        stageRec.put("state", 3);
                        String hard;
                        if (stageClear.getString("next") != null) {
                            hard = stageClear.getString("next");
                            hard_unlockStage = new JSONObject(true);
                            hard_unlockStage.put("hasBattleReplay", 0);
                            hard_unlockStage.put("noCostCnt", 0);
                            hard_unlockStage.put("practiceTimes", 0);
                            hard_unlockStage.put("completeTimes", 0);
                            hard_unlockStage.put("state", 0);
                            hard_unlockStage.put("stageId", hard);
                            hard_unlockStage.put("startTimes", 0);
                            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").put(hard, hard_unlockStage);
                            unlockStages.add(hard);
                            unlockStagesObject.add(hard_unlockStage);
                        }

                        if (stageClear.getString("sub") != null) {
                            hard = stageClear.getString("sub");
                            hard_unlockStage = new JSONObject(true);
                            hard_unlockStage.put("hasBattleReplay", 0);
                            hard_unlockStage.put("noCostCnt", 0);
                            hard_unlockStage.put("practiceTimes", 0);
                            hard_unlockStage.put("completeTimes", 0);
                            hard_unlockStage.put("state", 0);
                            hard_unlockStage.put("stageId", hard);
                            hard_unlockStage.put("startTimes", 0);
                            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").put(hard, hard_unlockStage);
                            unlockStages.add(hard);
                            unlockStagesObject.add(hard_unlockStage);
                        }

                        if (stageClear.getString("star") != null) {
                            hard = stageClear.getString("star");
                            hard_unlockStage = new JSONObject(true);
                            hard_unlockStage.put("hasBattleReplay", 0);
                            hard_unlockStage.put("noCostCnt", 0);
                            hard_unlockStage.put("practiceTimes", 0);
                            hard_unlockStage.put("completeTimes", 0);
                            hard_unlockStage.put("state", 0);
                            hard_unlockStage.put("stageId", hard);
                            hard_unlockStage.put("startTimes", 0);
                            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").put(hard, hard_unlockStage);
                            unlockStages.add(hard);
                            unlockStagesObject.add(hard_unlockStage);
                        }

                        if (stageClear.getString("hard") != null) {
                            hard = stageClear.getString("hard");
                            hard_unlockStage = new JSONObject(true);
                            hard_unlockStage.put("hasBattleReplay", 0);
                            hard_unlockStage.put("noCostCnt", 0);
                            hard_unlockStage.put("practiceTimes", 0);
                            hard_unlockStage.put("completeTimes", 0);
                            hard_unlockStage.put("state", 0);
                            hard_unlockStage.put("stageId", hard);
                            hard_unlockStage.put("startTimes", 0);
                            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").put(hard, hard_unlockStage);
                            unlockStages.add(hard);
                            unlockStagesObject.add(hard_unlockStage);
                        }

                        // 首通奖励：按关卡表的 diamondOnceDrop 发（0 的关不发，例如 spst_* 结局剧情）
                        JSONObject stageCfg = ArknightsApplication.stageTable == null ? null
                                : ArknightsApplication.stageTable.getJSONObject(stageId);
                        int diamondOnce = stageCfg == null ? 0 : stageCfg.getIntValue("diamondOnceDrop");
                        if (diamondOnce > 0) {
                            int gain = diamondOnce * DropRate;
                            reward = new JSONObject(true);
                            reward.put("type", "DIAMOND");
                            reward.put("id", "4002");
                            reward.put("count", gain);
                            rewards.add(reward);
                            UserSyncData.getJSONObject("status").put("androidDiamond", UserSyncData.getJSONObject("status").getIntValue("androidDiamond") + gain);
                            UserSyncData.getJSONObject("status").put("iosDiamond", UserSyncData.getJSONObject("status").getIntValue("iosDiamond") + gain);
                        }
                    }

                    reward = new JSONObject(true);
                    hard_unlockStage = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject status = new JSONObject(true);
                    status.put("androidDiamond", UserSyncData.getJSONObject("status").getIntValue("androidDiamond"));
                    status.put("iosDiamond", UserSyncData.getJSONObject("status").getIntValue("iosDiamond"));
                    JSONObject dungeon = new JSONObject(true);
                    JSONObject stages = new JSONObject(true);

                    for(int i = 0; i < unlockStagesObject.size(); ++i) {
                        String unlock_stageId = unlockStagesObject.getJSONObject(i).getString("stageId");
                        stages.put(unlock_stageId, UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(unlock_stageId));
                    }

                    stages.put(stageId, stageRec);
                    dungeon.put("stages", stages);
                    modified.put("status", status);
                    modified.put("dungeon", dungeon);
                    hard_unlockStage.put("deleted", new JSONObject(true));
                    hard_unlockStage.put("modified", modified);
                    reward.put("playerDataDelta", hard_unlockStage);
                    reward.put("rewards", rewards);
                    reward.put("unlockStages", unlockStages);
                    reward.put("alert", alert);
                    reward.put("result", 0);
                    userDao.setUserData(uid, UserSyncData);
                    return reward;
                }
            }
        }
    }
}
