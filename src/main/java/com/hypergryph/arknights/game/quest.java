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
    /** 本次战斗借用的好友助战干员 ID（uid → charId），battleStart 写、battleFinish 读 */
    private static final java.util.concurrent.ConcurrentHashMap<Long, String> ASSIST_CHAR_IDS =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 本次战斗是否用代理指挥（uid → true），battleStart 写、battleFinish 读 */
    private static final java.util.concurrent.ConcurrentHashMap<Long, Boolean> REPLAY_BATTLES =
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
            synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
                // 账号锁 + 锁内重读（并发开战会重复扣理智/演习券）
                Accounts = userDao.queryAccountBySecret(secret);
                if (Accounts.size() != 1) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 2);
                    bad.put("error", "无法查询到此账户");
                    return bad;
                }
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
                        // 代理指挥：isReplay=1 表示这局是代理作战，battleFinish 里推进 StageWithReplay
                        if (isReplay == 1) {
                            REPLAY_BATTLES.put(uid, Boolean.TRUE);
                        } else {
                            REPLAY_BATTLES.remove(uid);
                        }
                        JSONObject assistFriendObj = JsonBody.getJSONObject("assistFriend");
                        if (assistFriendObj != null) {
                            ASSIST_BATTLES.put(uid, Boolean.TRUE);
                            String assistCharIdVal = extractAssistCharId(assistFriendObj);
                            if (assistCharIdVal != null && !assistCharIdVal.isEmpty()) {
                                ASSIST_CHAR_IDS.put(uid, assistCharIdVal);
                            } else {
                                ASSIST_CHAR_IDS.remove(uid);
                            }
                            ArknightsApplication.LOGGER.info("[quest] uid={} 本场使用助战: {} charId={}", uid,
                                    assistFriendObj.getString("nickName"), assistCharIdVal);
                        } else {
                            ASSIST_BATTLES.remove(uid);
                            ASSIST_CHAR_IDS.remove(uid);
                        }
                        // stage_table 判空。原来 stageId 不在表里（或表未加载）时，
                        // 下面 apCost/apProtectTimes 直接解引用会 NPE 500。
                        JSONObject stage_table = stageTable == null ? null : stageTable.getJSONObject(stageId);
                        JSONObject result;
                        if (stage_table == null) {
                            ArknightsApplication.LOGGER.warn("[battleStart] uid={} 未知关卡 {}（stage_table 无此项），已拒绝", uid, stageId);
                            result = new JSONObject(true);
                            result.put("result", 1);
                            result.put("error", "关卡不存在: " + stageId);
                            return result;
                        }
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
                            // 演习券消耗按舞台表真实字段 practiceTicketCost
                            // （国服 2.8.01：1712 关=1，802 关 FOUR_STAR / 45 关 SIX_STAR=3，
                            //   482 关剧情关=0（免费演习），666 关=-1（canPractice=false，不允许演习））
                            int practiceCost = practiceTicketCostOf(stage_table);
                            if (practiceCost < 0) {
                                result = new JSONObject(true);
                                result.put("result", 1);
                                result.put("error", "该关卡不支持演习");
                                ArknightsApplication.LOGGER.warn("[battleStart] uid={} 关卡 {} 不支持演习（canPractice=false）", uid, stageId);
                                return result;
                            }
                            int ticket = UserSyncData.getJSONObject("status").getIntValue("practiceTicket");
                            if (ticket < practiceCost) {
                                result = new JSONObject(true);
                                result.put("result", 1);
                                result.put("error", "演习券不足");
                                ArknightsApplication.LOGGER.warn("[battleStart] uid={} 演习券不足（{}<{}），拒绝开战 {}",
                                        uid, ticket, practiceCost, stageId);
                                return result;
                            }
                            UserSyncData.getJSONObject("status").put("practiceTicket", ticket - practiceCost);
                            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("practiceTimes", 1);
                        } else {
                            // 上次演习中途强退会残留 practiceTimes=1，非演习开战必须清掉，
                            // 否则通关会被误判进演习模式（白扣理智、0 奖励）
                            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("practiceTimes", 0);
                        }
                        UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("startTimes", UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("startTimes") + 1);

                        JSONObject apStatus = UserSyncData.getJSONObject("status");
                        int apCostNow = Math.max(0, stage_table.getIntValue("apCost"));
                        // apProtectTimes 是 stage_table 的真实字段（物资筹备 wk_* 等 995 关为 1）。
                        // 官服存档里没有 noCostCnt，所以「首通理智保护期」由
                        // 「关卡表 apProtectTimes > 0 && 该关 completeTimes == 0」推导；
                        // 保护期内开战不扣理智，失败也不返还（因为根本没扣，旧实现「先免扣再全额返还」会倒赚理智）。
                        int apProtectTimes = Math.max(0, stage_table.getIntValue("apProtectTimes"));
                        JSONObject stageRec = UserSyncData.getJSONObject("dungeon").getJSONObject("stages")
                                .getJSONObject(stageId);
                        boolean stageCleared = stageRec != null && stageRec.getIntValue("completeTimes") > 0;
                        boolean apProtect = usePracticeTicket != 1 && apProtectTimes > 0 && !stageCleared;
                        // 2026-12-20 官服抓包（026-03 /quest/battleStart）：扣 AP 会推进特勤周常 soWeekTask_1/2（CostAp），
                        // 响应 delta 带 mission.missions.SPECIAL_OPERATOR_WEEKLY 进度；这里先快照 mission 再求差。
                        String missionBeforeStart = UserSyncData.getJSONObject("mission") == null ? null
                                : UserSyncData.getJSONObject("mission").toJSONString();
                        // 注意：startTimes 已在上面 L151 自增过一次（官服实测每场 +1，不能重复加，audit-d）
                        if (usePracticeTicket != 1 && !apProtect && apCostNow > 0) {
                            // 先结算自然恢复（保留余数），再判断理智是否足够
                            settleNaturalAp(apStatus, ArknightsApplication.getTimestamp());
                            if (apStatus.getIntValue("ap") < apCostNow) {
                                result = new JSONObject(true);
                                result.put("result", 1);
                                result.put("error", "理智不足");
                                ArknightsApplication.LOGGER.warn("[battleStart] uid={} 理智不足（{}/{}），拒绝开战 {}",
                                        uid, apStatus.getIntValue("ap"), apCostNow, stageId);
                                return result;
                            }
                            int apLeft = apStatus.getIntValue("ap") - apCostNow;
                            apStatus.put("ap", Math.max(0, apLeft));
                            com.hypergryph.arknights.core.function.MissionHelper.addProgress(UserSyncData, "CostAp", apCostNow);
                            ArknightsApplication.LOGGER.info("[battleStart] 扣理智 {} → {}（关卡 {} 消耗 {}）",
                                    apLeft + apCostNow, Math.max(0, apLeft), stageId, apCostNow);
                        }
                        JSONObject missionDiff = null;
                        if (missionBeforeStart != null && UserSyncData.getJSONObject("mission") != null
                                && !missionBeforeStart.equals(UserSyncData.getJSONObject("mission").toJSONString())) {
                            missionDiff = MissionHelper.diffMissionTaskNodes(missionBeforeStart, UserSyncData);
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
                        if (missionDiff != null && !missionDiff.isEmpty()) {
                            modified.put("mission", missionDiff);
                        }
                        playerDataDelta.put("deleted", new JSONObject(true));
                        playerDataDelta.put("modified", modified);
                        result.put("playerDataDelta", playerDataDelta);
                        result.put("result", 0);
                        result.put("battleId", /*registerBattle(stageId)*/ stageId);
                        result.put("isApProtect", apProtect ? 1 : 0);
                        result.put("apFailReturn", apProtect ? 0 : stage_table.getIntValue("apFailReturn"));
                        // 官服抓包（2026-10-28 /quest/battleStart）响应固定带这两个字段
                        result.put("inApProtectPeriod", false);
                        result.put("notifyPowerScoreNotEnoughIfFailed", false);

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
            JSONObject bad = new JSONObject(true);
            bad.put("result", 2);
            bad.put("error", "无法查询到此账户");
            return bad;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（并发结算会重复发首通/掉落奖励）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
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
            // 任务状态快照：结算末尾统一重算并把它与操作后状态比对，决定是否下发增量
            String missionSnap = MissionHelper.snapshotMission(UserSyncData);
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

            // 模组任务变化项（末尾作为 playerDataDelta.modified.equipment 下发，与官服一致）
            JSONObject equipMissionDelta = new JSONObject(true);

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
                // 官服 dungeon.stages 没有 noCostCnt；真实字段是 startTimes（开战次数）
                freshStage.put("startTimes", 0);
                freshStage.put("practiceTimes", 0);
                freshStage.put("completeTimes", 0);
                freshStage.put("state", 0);
                freshStage.put("stageId", stageId);
                freshStage.put("startTimes", 0);
                dungeonStages.put(stageId, freshStage);
                ArknightsApplication.LOGGER.info("[battleFinish] 补建关卡记录 " + stageId);
            }
            String assistCharId = ASSIST_CHAR_IDS.remove(uid);
            if (dungeonStages.getJSONObject(stageId).getIntValue("practiceTimes") == 1) {
                // 练习/演习不推进模组解锁任务
                return handlePracticeMode(UserSyncData, uid, stageId);
            }

            // 模组解锁任务：只在这一局是「正常作战且通关」时推进
            // - 练习/演习：上面已 return
            // - 失败(completeState==1)：record() 内部会直接返回 0
            // - 代理作战(isReplay)：每场只结算一次，资源翻倍不影响进度
            try {
                com.hypergryph.arknights.core.function.checkBattleEquipUlk
                        .record(UserSyncData, BattleData, equipMissionDelta, assistCharId);
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[battleFinish] 推进模组任务失败 uid={}: {}", uid, e.toString());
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
            // 代理指挥通关（guide_16「使用代理指挥完成任意关卡1次」）
            if (Boolean.TRUE.equals(REPLAY_BATTLES.remove(uid))) {
                MissionHelper.addProgress(UserSyncData, "StageWithReplay", 1);
            }
            // 新服开启活动 V3：打完一局立刻重算见习任务进度（不用等重进主界面）
            MissionHelper.refreshGuideV3(UserSyncData);
            if (!touchedMissions.isEmpty()) {
                ArknightsApplication.LOGGER.info("[MissionHelper] 本次达成任务: " + touchedMissions.toJSONString());
            }

            // 10. 首次通关奖励
            // ONCE（首通）与 COMPLETE（首次三星源石）必须解耦：
            // 首次只 2 星 → 只发 ONCE；之后补打 3 星 → 只发 COMPLETE
            boolean FirstClear = checkFirstClear(UserSyncData, stageId);
            JSONObject stageRecord = UserSyncData.getJSONObject("dungeon").getJSONObject("stages")
                    .getJSONObject(stageId);
            int prevState = stageRecord == null ? 0 : stageRecord.getIntValue("completeState");
            boolean firstThreeStar = prevState < 3 && completeState >= 3;
            JSONObject recruit = new JSONObject();
            JSONObject charGet = null;
            if (FirstClear) {
                charGet = handleFirstClearRewards(UserSyncData, stageId, chars, troop, firstReward,
                        firstThreeStar);
                if (stageId.equals("main_00-02") ) {
                    recruit = handleNormalGachaUnlock(UserSyncData, uid);
                }
            } else if (firstThreeStar) {
                // 首通时没到 3 星，这次补上的三星源石在这里发
                grantCompleteRewards(UserSyncData, stageId, chars, troop, firstReward);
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
            // 15.1 实时重算任务并下发增量（不只看 touchedMissions：
            //      状态型任务/见习任务可能只靠重算推进，也必须让客户端看到）
            JSONObject modifiedDelta = playerDataDelta.getJSONObject("modified");
            MissionHelper.syncAndPutDelta(UserSyncData, modifiedDelta, missionSnap);
            // 模组任务变化项（只发变化的那几条，不推整个 equipment 节点）
            if (equipMissionDelta.containsKey("missions")) {
                modifiedDelta.put("equipment", equipMissionDelta);
                ArknightsApplication.LOGGER.info("[battleFinish] 下发模组任务增量: {}",
                        equipMissionDelta.getJSONObject("missions").keySet());
            }
            UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).put("completeTimes", UserSyncData.getJSONObject("dungeon").getJSONObject("stages").getJSONObject(stageId).getIntValue("completeTimes") + 1);
            JSONArray pmBattle = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modifiedDelta, null);
            if (pmBattle != null && !pmBattle.isEmpty()) {
                result.put("pushMessage", pmBattle);
            }
            result.put("playerDataDelta", playerDataDelta);

            // 16. 保存数据
            userDao.setUserData(uid, UserSyncData);
            ArknightsApplication.LOGGER.info(result.toJSONString());

            return result;
        }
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

    /**
     * 自然回体结算：严格按 lastApAddTime + add*360 推进，
     * 保留不足 6 分钟（360s）的读秒余数，避免每次开战/吃药把零头清零。
     *
     * @return 本次恢复的理智点数
     */
    public static int settleNaturalAp(JSONObject status, long nowSec) {
        if (status == null) {
            return 0;
        }
        int maxAp = status.getIntValue("maxAp");
        int ap = status.getIntValue("ap");
        long last = status.getLongValue("lastApAddTime");
        if (last <= 0 || last > nowSec) {
            status.put("lastApAddTime", nowSec);
            return 0;
        }
        if (maxAp > 0 && ap >= maxAp) {
            // 满理智时计时无意义，重置计时点
            status.put("lastApAddTime", nowSec);
            return 0;
        }
        long add = (nowSec - last) / 360L;
        if (add <= 0) {
            return 0;
        }
        long next = (long) ap + add;
        if (maxAp > 0 && next >= maxAp) {
            status.put("ap", maxAp);
            status.put("lastApAddTime", nowSec);
            return maxAp - ap;
        }
        status.put("ap", (int) next);
        // 保留余数：只推进整 360s 的部分
        status.put("lastApAddTime", last + add * 360L);
        return (int) add;
    }

    /**
     * 演习券消耗（官方 stage_table 真实字段 {@code practiceTicketCost}）。
     *
     * <p>国服 2.8.01 实测分布：{@code 1712} 关 = 1、{@code 802} 关 FOUR_STAR + {@code 45} 关
     * SIX_STAR = **3**、{@code 482} 关剧情关 = 0（免费演习）、{@code 666} 关 = -1（canPractice=false）。
     * 字段缺失时按 {@code difficulty} 兜底（FOUR_STAR/SIX_STAR → 3，其余 → 1）。
     *
     * @return 演习券消耗；{@code -1} 表示该关卡不支持演习
     */
    static int practiceTicketCostOf(JSONObject stage_table) {
        if (stage_table == null) {
            return 1;
        }
        if (stage_table.containsKey("practiceTicketCost")) {
            return stage_table.getIntValue("practiceTicketCost");
        }
        String difficulty = stage_table.getString("difficulty");
        return ("FOUR_STAR".equals(difficulty) || "SIX_STAR".equals(difficulty)) ? 3 : 1;
    }

    private void handleApConsumption(JSONObject UserSyncData, int apCost, int completeState, JSONObject stage_table) {
        long nowTime = ArknightsApplication.getTimestamp();
        settleNaturalAp(UserSyncData.getJSONObject("status"), nowTime);
        UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("ap") - apCost);
    }

    private JSONObject handleBattleFailure(JSONObject UserSyncData, Long uid, JSONObject stage_table, String stageId,
                                           JSONArray firstReward) {
        // 官方 battleFinish 实测：apFailReturn 就是关卡表值。
        // apProtectTimes > 0 且该关 completeTimes == 0（首通保护期）时，
        // battleStart 并未扣理智，所以这里返还 0（不能全额返还，否则「撤退倒赚理智」）。
        JSONObject stageRec = UserSyncData.getJSONObject("dungeon").getJSONObject("stages")
                .getJSONObject(stageId);
        boolean protectedStage = Math.max(0, stage_table.getIntValue("apProtectTimes")) > 0
                && stageRec != null && stageRec.getIntValue("completeTimes") == 0
                && stageRec.getIntValue("practiceTimes") == 0;
        int apFailReturn = protectedStage ? 0 : stage_table.getIntValue("apFailReturn");

        long nowTime = ArknightsApplication.getTimestamp();
        settleNaturalAp(UserSyncData.getJSONObject("status"), nowTime);

        UserSyncData.getJSONObject("status").put("ap", UserSyncData.getJSONObject("status").getIntValue("ap") + apFailReturn);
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
        // 战败/撤退退还理智后把 ap 与 lastApAddTime 一起回传，客户端顶栏即时刷新。
        // （官服抓包 modified.status 实测只有 exp/gold，这里是文档要求的超集字段，客户端忽略多余键）
        statusDelta.put("ap", UserSyncData.getJSONObject("status").getIntValue("ap"));
        statusDelta.put("lastApAddTime", UserSyncData.getJSONObject("status").getLongValue("lastApAddTime"));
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
            stages_data.put("startTimes", 0);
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
                                               JSONObject chars, JSONObject troop,
                                               JSONArray firstReward, boolean firstThreeStar) {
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

            // ONCE = 首通；COMPLETE = 首次三星（源石）
            boolean wantOnces = dropType == 1;
            boolean wantComplete = dropType == 8 && firstThreeStar;
            if (wantOnces || wantComplete) {
                // 优先用奖励定义里的真实 count（>0 才取，否则兜底 1）。
                // 国服 2.8.01 的 displayDetailRewards 实测没有 count 字段（0/13000+），故实际仍兜底 1，
                // 但表一旦补上数量就能直接生效。
                int rewardCount = reward.getIntValue("count");
                if (rewardCount <= 0) {
                    rewardCount = 1;
                }
                JSONObject rewardCharGet = handleFirstClearReward(UserSyncData, reward_id, reward_type,
                        rewardCount, chars, troop);
                if (rewardCharGet != null) {
                    charGet = rewardCharGet;
                }
                if (!"CHAR".equals(reward_type)) {
                    JSONObject filteredReward = new JSONObject();
                    filteredReward.put("type", reward_type);
                    filteredReward.put("id", reward_id);
                    filteredReward.put("count", rewardCount);
                    firstReward.add(filteredReward);
                }
            }
        }
        ArknightsApplication.LOGGER.info("First rewards extracted: " + firstReward.toJSONString());
        return charGet;
    }


    /**
     * 非首通、但本次首次达成三星时，单独发放 dropType == COMPLETE（源石）的奖励。
     */
    private void grantCompleteRewards(JSONObject UserSyncData, String stageId,
                                      JSONObject chars, JSONObject troop, JSONArray firstReward) {
        JSONObject stageCfg = stageTable.getJSONObject(stageId);
        JSONObject dropInfo = stageCfg == null ? null : stageCfg.getJSONObject("stageDropInfo");
        JSONArray displayDetailRewards = dropInfo == null ? null
                : dropInfo.getJSONArray("displayDetailRewards");
        if (displayDetailRewards == null) {
            return;
        }
        for (int i = 0; i < displayDetailRewards.size(); i++) {
            JSONObject reward = displayDetailRewards.getJSONObject(i);
            if (resolveDropType(reward.getString("dropType")) != 8) {
                continue;
            }
            String rewardId = reward.getString("id");
            String rewardType = reward.getString("type");
            int rewardCount = reward.getIntValue("count");
            if (rewardCount <= 0) {
                rewardCount = 1;
            }
            handleFirstClearReward(UserSyncData, rewardId, rewardType, rewardCount, chars, troop);
            if (!"CHAR".equals(rewardType)) {
                JSONObject filtered = new JSONObject();
                filtered.put("type", rewardType);
                filtered.put("id", rewardId);
                filtered.put("count", rewardCount);
                firstReward.add(filtered);
            }
            ArknightsApplication.LOGGER.info("[battleFinish] 首次三星补发 COMPLETE 奖励 {} ({})",
                    rewardId, rewardType);
        }
    }

    private JSONObject handleFirstClearReward(JSONObject UserSyncData, String reward_id, String reward_type,
                                              int rewardCount, JSONObject chars, JSONObject troop) {
        if (!reward_type.equals("CHAR")) {
            // 处理非干员奖励（按奖励真实数量发放，不再写死 1）
            handleNonCharFirstClearReward(UserSyncData, reward_id, reward_type, Math.max(1, rewardCount));
            return null;
        } else {
            // 处理干员奖励
            JSONObject charGet = handleCharFirstClearReward(UserSyncData, reward_id, chars, troop);
            ArknightsApplication.LOGGER.info("rewardSId:" + reward_id);
            return charGet;
        }
    }

    private void handleNonCharFirstClearReward(JSONObject UserSyncData, String reward_id, String reward_type,
                                               int rewardCount) {
        int n = Math.max(1, rewardCount);
        switch (reward_type) {
            case "MATERIAL":
            case "CARD_EXP":
                UserSyncData.getJSONObject("inventory").put(reward_id,
                        UserSyncData.getJSONObject("inventory").getIntValue(reward_id) + n);
                break;
            case "ACTIVITY_ITEM":
                grantActivityItem(UserSyncData, reward_id, n);
                break;
            case "DIAMOND":
                UserSyncData.getJSONObject("status").put("androidDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("androidDiamond") + n);
                UserSyncData.getJSONObject("status").put("iosDiamond",
                        UserSyncData.getJSONObject("status").getIntValue("iosDiamond") + n);
                break;
            case "GOLD":
                UserSyncData.getJSONObject("status").put("gold",
                        UserSyncData.getJSONObject("status").getIntValue("gold") + n);
                break;
            case "TKT_RECRUIT":
                UserSyncData.getJSONObject("status").put("recruitLicense",
                        UserSyncData.getJSONObject("status").getIntValue("recruitLicense") + n);
                break;
            case "FURN":
                if (!UserSyncData.getJSONObject("building").getJSONObject("furniture").containsKey(reward_id)) {
                    JSONObject furniture = new JSONObject(true);
                    furniture.put("count", n);
                    furniture.put("inUse", 0);
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").put(reward_id, furniture);
                } else {
                    UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id)
                            .put("count", UserSyncData.getJSONObject("building").getJSONObject("furniture").getJSONObject(reward_id).getIntValue("count") + n);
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
        // 统一用服务器时间基准
        char_data.put("gainTime", ArknightsApplication.getTimestamp());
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
        // 统一用服务器时间基准
        buildingChar.put("lastApAddTime", ArknightsApplication.getTimestamp());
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
        // 5★/6★ 的 8/15 高档黄票按「满潜后再获得」判定，
        // 背包里未消耗的信物 p_<charId> 也算潜能进度 → (potentialRank + existingTokenCount) < 5 才发低档。
        int existingTokens = Math.max(0,
                UserSyncData.getJSONObject("inventory").getIntValue("p_" + randomCharId));
        int effectiveRank = Math.min(5, potentialRank + existingTokens);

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
                // 重复 4★（rarity==3）= LGG 30 + 信物 ×1。
                // 官服抓包实测（parsed_1723/010_19、parsed_2_8_20261101/002_08、parsed_live/012_07）
                // 没有 +1 黄票；「重复 4★ +1 黄票」的旧口径与抓包冲突，以抓包为准不实现。
                itemName = "lggShard";
                itemType = "LGG_SHD";
                itemId = "4005";
                cur = 30;
                break;
            case 4:
                itemName = "hggShard";
                itemType = "HGG_SHD";
                itemId = "4004";
                cur = effectiveRank != 5 ? 5 : 8;
                break;
            case 5:
                itemName = "hggShard";
                itemType = "HGG_SHD";
                itemId = "4004";
                cur = effectiveRank != 5 ? 10 : 15;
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

        // ========== 5. 连带通关 + 条件表解锁（第 11 章起手写链覆盖不到）==========
        java.util.List<String> companion = markCompanionStagesCleared(
                UserSyncData, stageId, completeState, unlockStages, unlockStagesObject);
        if (!companion.isEmpty()) {
            ArknightsApplication.LOGGER.info("[quest] 连带通关标记 " + companion + "（打完 " + stageId + "）");
        }
        int byCond = unlockByConditionsCascade(UserSyncData, unlockStages, unlockStagesObject);
        if (byCond > 0) {
            ArknightsApplication.LOGGER.info("[quest] 条件表解锁 " + byCond + " 张（打完 " + stageId + "）");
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


    /**
     * 官服规则：通关标准环境(main_X) 连带剧情环境(easy_X) 记为通关；
     * 通关磨难险地(tough_X) 连带标准环境(main_X，三星) 与剧情环境(easy_X) 通关。
     * 连带写入 dungeon.stages 并同步进本次响应的 unlockStages / unlockStagesObject。
     * 返回被连带标记的关卡 id。
     */
    private static java.util.List<String> markCompanionStagesCleared(
            JSONObject UserSyncData, String stageId, int completeState,
            JSONArray unlockStages, JSONArray unlockStagesObject) {
        java.util.List<String> marked = new java.util.ArrayList<>();
        JSONObject dungeon = UserSyncData == null ? null : UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        if (stages == null || stageId == null) {
            return marked;
        }
        boolean isMain = stageId.startsWith("main_");
        boolean isTough = stageId.startsWith("tough_");
        if (!isMain && !isTough) {
            return marked;
        }
        String rest = stageId.substring(stageId.indexOf('_') + 1);
        java.util.List<String> targets = new java.util.ArrayList<>();
        int wantState;
        if (isTough) {
            targets.add("main_" + rest);
            targets.add("easy_" + rest);
            wantState = 3;
        } else {
            targets.add("easy_" + rest);
            wantState = completeState >= 3 ? 3 : 2;
        }
        for (String target : targets) {
            JSONObject entry = stages.getJSONObject(target);
            if (entry != null && entry.getIntValue("state") >= wantState) {
                continue;
            }
            if (entry == null) {
                entry = new JSONObject(true);
                entry.put("stageId", target);
                entry.put("hasBattleReplay", 0);
                entry.put("startTimes", 0);
                entry.put("practiceTimes", 0);
                entry.put("completeTimes", 1);
                entry.put("state", wantState);
                entry.put("startTimes", 1);
                stages.put(target, entry);
            } else {
                entry.put("state", wantState);
                if (entry.getIntValue("completeTimes") < 1) {
                    entry.put("completeTimes", 1);
                }
            }
            marked.add(target);
            if (unlockStages != null) {
                unlockStages.add(target);
            }
            if (unlockStagesObject != null) {
                unlockStagesObject.add(entry);
            }
        }
        return marked;
    }

    /**
     * 按 stage_table.unlockCondition 通用解锁（MAIN / SUB / SPECIAL_STORY）。
     * 严格按官服 state 语义：PASS 需 state >= 2，COMPLETE 需 state = 3。
     * 活动关与剿灭关各有专用解锁，不走这里。
     */
    static int unlockByConditions(JSONObject UserSyncData, JSONArray unlockStages, JSONArray unlockStagesObject) {
        JSONObject dungeon = UserSyncData == null ? null : UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        JSONObject table = ArknightsApplication.stageTable;
        if (stages == null || table == null) {
            return 0;
        }
        int added = 0;
        java.util.List<String> ids = new java.util.ArrayList<>(table.keySet());
        java.util.Collections.sort(ids);
        for (String id : ids) {
            JSONObject cfg = table.getJSONObject(id);
            if (cfg == null) {
                continue;
            }
            String type = cfg.getString("stageType");
            if (!"MAIN".equals(type) && !"SUB".equals(type) && !"SPECIAL_STORY".equals(type)) {
                continue;
            }
            if (stages.containsKey(id)) {
                continue;
            }
            JSONArray conds = cfg.getJSONArray("unlockCondition");
            if (conds == null || conds.isEmpty()) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < conds.size(); i++) {
                JSONObject cond = conds.getJSONObject(i);
                if (cond == null) {
                    ok = false;
                    break;
                }
                String needId = cond.getString("stageId");
                JSONObject need = needId == null ? null : stages.getJSONObject(needId);
                int st = need == null ? 0 : need.getIntValue("state");
                int needState = "COMPLETE".equals(cond.getString("completeState")) ? 3 : 2;
                if (st < needState) {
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
            entry.put("startTimes", 0);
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
            if ("MAIN".equals(type)) {
                maybeAdvanceMainStageProgress(UserSyncData, id);
            }
        }
        return added;
    }

    /** 条件解锁有级联（解锁 A 又满足 B 的条件），反复跑到稳定 */
    static int unlockByConditionsCascade(JSONObject UserSyncData, JSONArray unlockStages,
                                         JSONArray unlockStagesObject) {
        int total = 0;
        for (int round = 0; round < 8; round++) {
            int n = unlockByConditions(UserSyncData, unlockStages, unlockStagesObject);
            total += n;
            if (n == 0) {
                break;
            }
        }
        return total;
    }

    /** 解析 main_XX-YY → {XX, YY}，失败返回 null */
    private static int[] parseMainStageOrdinal(String stageId) {
        if (stageId == null || !stageId.startsWith("main_")) {
            return null;
        }
        try {
            int dash = stageId.indexOf('-');
            if (dash < 0) {
                return null;
            }
            String head = stageId.substring(0, dash);
            String tail = stageId.substring(dash + 1);
            int chapter = Integer.parseInt(head.substring(head.lastIndexOf('_') + 1));
            int index = Integer.parseInt(tail);
            return new int[]{chapter, index};
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 新解锁主线关时推进 status.mainStageProgress。
     * 只在「当前进度为空」或「当前进度关已通关」时推进，避免把导入存档的较后进度回退。
     */
    private static void maybeAdvanceMainStageProgress(JSONObject UserSyncData, String newStageId) {
        JSONObject status = UserSyncData == null ? null : UserSyncData.getJSONObject("status");
        JSONObject dungeon = UserSyncData == null ? null : UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        if (status == null || stages == null) {
            return;
        }
        String cur = status.getString("mainStageProgress");
        boolean canAdvance = cur == null || cur.isEmpty();
        if (!canAdvance) {
            JSONObject curEntry = stages.getJSONObject(cur);
            canAdvance = curEntry != null && curEntry.getIntValue("state") >= 2;
        }
        if (!canAdvance) {
            return;
        }
        int[] now = parseMainStageOrdinal(newStageId);
        if (now == null) {
            return;
        }
        int[] old = parseMainStageOrdinal(cur);
        if (old == null || now[0] > old[0] || (now[0] == old[0] && now[1] > old[1])) {
            status.put("mainStageProgress", newStageId);
        }
    }

    /**
     * 登录自愈：补标连带通关的剧情环境关，并按条件表补解锁漏掉的非活动关卡。
     * 返回 {连带标记数, 条件解锁数}。
     */
    public static int[] repairStageProgress(JSONObject UserSyncData) {
        JSONObject dungeon = UserSyncData == null ? null : UserSyncData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        if (stages == null) {
            return new int[]{0, 0};
        }
        int companion = 0;
        java.util.List<String> cleared = new java.util.ArrayList<>(stages.keySet());
        java.util.Collections.sort(cleared);
        for (String id : cleared) {
            JSONObject entry = stages.getJSONObject(id);
            if (entry == null || entry.getIntValue("state") <= 0) {
                continue;
            }
            companion += markCompanionStagesCleared(UserSyncData, id, entry.getIntValue("state"), null, null).size();
        }
        int unlocked = unlockByConditionsCascade(UserSyncData, null, null);
        return new int[]{companion, unlocked};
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
        newStage.put("startTimes", 0);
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

    /** 货物运送（CE-1..6）三星龙门币总额（官服口径） */
    private static int ceGoldTarget(String code) {
        if (code == null) {
            return 0;
        }
        switch (code) {
            case "CE-1": return 1700;
            case "CE-2": return 2800;
            case "CE-3": return 4100;
            case "CE-4": return 5700;
            case "CE-5": return 7500;
            case "CE-6": return 10000;
            default: return 0;
        }
    }

    /**
     * 日常资源本按官服标准产出计算单个掉落的数量。
     * 3 星全额；2 星按 0.85 折算并保底 1 个。
     * <p>
     * 锚点来自官方统计：
     * - LS-6（36 理智）：高级作战记录 ×4、中级作战记录 ×2（合计 10,000 经验）
     * - AP-5（30 理智）：采购凭证 ×21（约 0.7/理智）
     * - 活动代币：1 理智 = 1 代币
     * 其余资源本（CA/SK）官方数值未在此版本核对，暂按 1 个处理。
     */
    private int resolveStageDropCount(JSONObject stage_table, JSONObject reward, int completeState, int DropRate) {
        String id = reward.getString("id");
        String type = reward.getString("type");
        String code = stage_table.getString("code");
        int apCost = Math.max(1, stage_table.getIntValue("apCost"));
        double base;
        if ("ACTIVITY_ITEM".equals(type)) {
            base = apCost;                                  // 1 理智 = 1 活动代币
        } else if (code != null && code.startsWith("LS-")) {
            base = "2004".equals(id) ? apCost * (4.0 / 36.0)
                    : "2003".equals(id) ? apCost * (2.0 / 36.0) : 0;
        } else if (code != null && code.startsWith("AP-")) {
            base = "4006".equals(id) ? apCost * 0.7 : 0;
        } else {
            base = 0;
        }
        if (base <= 0) {
            return Math.max(1, DropRate);
        }
        double scale = completeState == 3 ? 1.0 : 0.85;
        int n = (int) Math.floor(base * scale * DropRate);
        return Math.max(1, n);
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

        // 货物运送（CE-*）：三星龙门币总额对齐官服，避免 8325×1.2 差零头与重复的「龙门币 ×1」
        int ceTarget = ceGoldTarget(stage_table.getString("code"));
        if (ceTarget > 0) {
            goldGain = completeState == 3 ? ceTarget : (int) Math.floor(ceTarget * 0.85);
        } else if (completeState == 3) {
            goldGain = (int)(goldGain * 1.2);
        }

        if (completeState == 3) {
            expGain = (int)(expGain * 1.2);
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

        // 芯片搜索（PR-*）：两条 USUAL 候选互斥，必掉 1 个
        String stageCode = stage_table.getString("code");
        if (stageCode != null && stageCode.startsWith("PR-")) {
            JSONObject chipPick = null;
            List<JSONObject> chips = new ArrayList<>();
            for (int i = 0; i < displayDetailRewards.size(); i++) {
                JSONObject r = displayDetailRewards.getJSONObject(i);
                if ("MATERIAL".equals(r.getString("type")) && "NORMAL".equals(r.getString("dropType"))) {
                    chips.add(r);
                }
            }
            if (!chips.isEmpty()) {
                chipPick = chips.get(new java.util.Random().nextInt(chips.size()));
                // dropType 必须走 resolveDropType：传字面量 0 时 switch 没有分支，芯片一个都不会掉
                handleDropReward(UserSyncData, resolveOccPercent(chipPick.getString("occPercent")),
                        resolveDropType(chipPick.getString("dropType")), 1,
                        chipPick.getString("id"), chipPick.getString("type"),
                        completeState, FirstClear, additionalRewards, unusualRewards,
                        furnitureRewards, firstRewards, rewards);
            }
            for (int i = 0; i < displayDetailRewards.size(); i++) {
                JSONObject reward = displayDetailRewards.getJSONObject(i);
                if ("MATERIAL".equals(reward.getString("type")) && "NORMAL".equals(reward.getString("dropType"))) {
                    continue;   // 已由互斥抽取处理
                }
                handleDropReward(UserSyncData, resolveOccPercent(reward.getString("occPercent")),
                        resolveDropType(reward.getString("dropType")), 1,
                        reward.getString("id"), reward.getString("type"),
                        completeState, FirstClear, additionalRewards, unusualRewards,
                        furnitureRewards, firstRewards, rewards);
            }
        } else {
            for (int i = 0; i < displayDetailRewards.size(); i++) {
                JSONObject reward = displayDetailRewards.getJSONObject(i);
                // CE-*：预览用 GOLD 条目已并入 goldGain，跳过避免重复「龙门币 ×1」
                if (ceTarget > 0 && "GOLD".equals(reward.getString("type"))) {
                    continue;
                }
                int occPercent = resolveOccPercent(reward.getString("occPercent"));
                int dropType = resolveDropType(reward.getString("dropType"));
                int reward_count = resolveStageDropCount(stage_table, reward, completeState, DropRate);
                String reward_id = reward.getString("id");
                String reward_type = reward.getString("type");

                // 根据掉落类型和概率处理奖励
                handleDropReward(UserSyncData, occPercent, dropType, reward_count, reward_id, reward_type,
                        completeState, FirstClear, additionalRewards, unusualRewards,
                        furnitureRewards, firstRewards, rewards);
            }
        }

        // 设置返回结果
        result.put("additionalRewards", additionalRewards);
        result.put("unusualRewards", unusualRewards);
        result.put("furnitureRewards", furnitureRewards);
        result.put("firstRewards", firstReward);
        result.put("rewards", rewards);

        return result;
    }

    private static final int PLAYER_MAX_LEVEL = 120;

    /**
     * 2019 年官服基础理智上限表（Lv.1 = 82 … Lv.120 = 135）。
     * 官服此后做过两次全等级扩容：
     * <ul>
     *   <li>五周年（揭幕者们）全等级 +45（Lv.1 82→127）</li>
     *   <li>七周年（相变临界，当前 2.8.01 版本线）再次全等级 +30（Lv.1 127→157）</li>
     * </ul>
     * 两次累计 +75，因此 2.8.01 真实上限为 Lv.1=157、Lv.2=159、Lv.120=210。
     */
    private static final JSONArray BASE_PLAYER_AP = JSON.parseArray("[82,84,86,88,90,91,92,93,94,95,96,97,98,99,100,101,102,103,104,105,106,107,108,109,110,111,112,113,114,115,116,117,118,119,120,120,120,120,120,121,121,121,121,121,122,122,122,122,122,123,123,123,123,123,124,124,124,124,124,125,125,125,125,125,126,126,126,126,126,127,127,127,127,127,128,128,128,128,128,129,129,129,129,129,130,130,130,130,130,130,130,130,130,130,130,130,130,130,130,130,131,131,131,131,132,132,132,132,133,133,133,133,134,134,134,134,135,135,135,135]");

    /** 官服两次全等级扩容的累计加成（+45 +30） */
    public static final int OFFICIAL_MAX_AP_BONUS = 75;

    /** 该等级在 2019 基础表中的理智上限（也是「升级回复理智」的数值） */
    public static int baseApForLevel(int level) {
        int idx = Math.max(0, Math.min(BASE_PLAYER_AP.size() - 1, level - 1));
        return BASE_PLAYER_AP.getIntValue(idx);
    }

    /** 官服 2.8.01 该等级应有的理智上限（基础值 + 75） */
    public static int expectedMaxApForLevel(int level) {
        return baseApForLevel(level) + OFFICIAL_MAX_AP_BONUS;
    }

    private void handleExpReward(JSONObject UserSyncData, int expGain) {
        JSONArray playerExpMap = JSON.parseArray("[500,800,1240,1320,1400,1480,1560,1640,1720,1800,1880,1960,2040,2120,2200,2280,2360,2440,2520,2600,2680,2760,2840,2920,3000,3080,3160,3240,3350,3460,3570,3680,3790,3900,4200,4500,4800,5100,5400,5700,6000,6300,6600,6900,7200,7500,7800,8100,8400,8700,9000,9500,10000,10500,11000,11500,12000,12500,13000,13500,14000,14500,15000,15500,16000,17000,18000,19000,20000,21000,22000,23000,24000,25000,26000,27000,28000,29000,30000,31000,32000,33000,34000,35000,36000,37000,38000,39000,40000,41000,42000,43000,44000,45000,46000,47000,48000,49000,50000,51000,52000,54000,56000,58000,60000,62000,64000,66000,68000,70000,73000,76000,79000,82000,85000,88000,91000,94000,97000,100000]");
        JSONObject status = UserSyncData.getJSONObject("status");
        if (status.getIntValue("level") >= PLAYER_MAX_LEVEL) {
            return;
        }
        status.put("exp", status.getIntValue("exp") + expGain);
        // 单场高经验可能连升多级：用 while 而不是单趟 for
        while (status.getIntValue("level") < PLAYER_MAX_LEVEL) {
            int lv = status.getIntValue("level");
            int need = playerExpMap.getIntValue(lv - 1);
            if (status.getIntValue("exp") < need) {
                break;
            }
            int newLevel = lv + 1;
            int oldMaxAp = status.getIntValue("maxAp");
            // 上限按官服 2.8.01（基础 +75）设置，回体量按基础表（= 新上限 - 75）
            int newMaxAp = expectedMaxApForLevel(newLevel);
            int apGain = baseApForLevel(newLevel);
            status.put("exp", status.getIntValue("exp") - need);
            status.put("level", newLevel);
            status.put("maxAp", newMaxAp);
            if (newLevel >= PLAYER_MAX_LEVEL) {
                // 满级：保留原有（可能溢出的）理智，只加上限增量，不做截断
                status.put("exp", 0);
                int extra = Math.max(0, newMaxAp - oldMaxAp);
                status.put("ap", status.getIntValue("ap") + extra);
            } else {
                status.put("ap", status.getIntValue("ap") + apGain);
            }
            // 秒级时间戳必须用 long，原来 (int) 强转会在 2038 年溢出
            status.put("lastApAddTime", ArknightsApplication.getTimestamp());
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
                    com.hypergryph.arknights.core.function.MissionHelper.addProgress(UserSyncData, "SquadFormation", 1);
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
                    com.hypergryph.arknights.core.function.MissionHelper.addProgress(UserSyncData, "ChangeSquadName", 1);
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


    /**
     * 助战条目的 {@code powerScore} 估算。
     *
     * <p>官服该值是浮点（抓包出现 141.375 / 308.00000000000006），来自内部战力计算，无公开公式；
     * 这里用「等级 + 精英阶段 + 技能等级 + 潜能」的确定性近似，避免所有条目都写死同一个数。
     */
    private static double estimatePowerScore(JSONObject assistChar) {
        if (assistChar == null) {
            return 0;
        }
        int level = assistChar.getIntValue("level");
        int evo = assistChar.getIntValue("evolvePhase");
        int main = assistChar.getIntValue("mainSkillLvl");
        int pot = assistChar.getIntValue("potentialRank");
        return Math.round((level * 1.0 + evo * 55.0 + main * 6.0 + pot * 2.5) * 1000.0) / 1000.0;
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
        java.util.List<Integer> professionMatches = new java.util.ArrayList<>();
        java.util.List<String> professionCharIds = new java.util.ArrayList<>();
        int slotIndex = -1;
        String matchedCharId = null;
        JSONObject matchedChar = null;
        // 官服实测：每个玩家只回 3 个助战干员（211 份抓包里长度 3 占 239/240），不是全部槽位
        int slotCount = Math.min(3, slots.size());
        for (int i = 0; i < slotCount; i++) {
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
            // 官方 assistCharList[i] 只有这 13 个键（抓包字段普查 3780/3780），
            // 直接把 troop.chars 整份透传会多出 instId/exp/gainTime/skin/voiceLan/defaultSkillIndex
            JSONObject assistChar = new JSONObject(true);
            for (String k : new String[]{"charId", "skills", "mainSkillLvl", "evolvePhase", "favorPoint",
                    "potentialRank", "level", "crisisRecord", "crisisV2Record", "currentEquip", "equip",
                    "tmpl", "currentTmpl"}) {
                if (owned.containsKey(k)) {
                    assistChar.put(k, owned.get(k));
                }
            }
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
            if (profession != null && profession.equals(professionOf(charId))) {
                professionMatches.add(i);
                professionCharIds.add(charId);
            }
        }
        if (assistCharList.isEmpty() || professionMatches.isEmpty()) {
            return null;      // 这个职业没有助战
        }
        // 官服实测：同一响应里不会出现重复的助战干员（80/80 样本）；
        // 但某个干员被别人占用时应换该玩家的下一个同职业干员，而不是把整条丢弃
        // （真实服里大家都挂阿米娅，整条丢弃会把助战列表打空）
        for (int k = 0; k < professionMatches.size(); k++) {
            String cid = professionCharIds.get(k);
            if (usedCharIds == null || usedCharIds.add(cid)) {
                slotIndex = professionMatches.get(k);
                matchedCharId = cid;
                matchedChar = assistCharList.getJSONObject(slotIndex);
                break;
            }
        }
        if (slotIndex < 0) {
            return null;      // 该玩家所有同职业助战都被占用了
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
        // 官服 powerScore 是浮点真实战力（抓包 154~336、出现 141.375 这类小数），没有公开公式；
        // 这里按助战干员属性给一个确定性近似，避免所有条目都写死 140
        entry.put("powerScore", estimatePowerScore(matchedChar));
        entry.put("isFriend", isFriend);
        entry.put("canRequestFriend", !isFriend);
        entry.put("secretary", status == null ? null : status.getString("secretary"));
        entry.put("secretarySkinId", status == null ? null : status.getString("secretarySkinId"));
        // 官服条目带 secretarySkinSp（布尔），原来漏了（实打接口缺该键）
        entry.put("secretarySkinSp", status != null && status.getBooleanValue("secretarySkinSp"));
        return entry;
    }

    /**
     * 2026-12-22：卫戍协议编队（autoChessPerm/getFriendCharAssistList）用的助战条目。
     * 结构与 {@link #buildAssistEntry} 相同，但按 {@code charId} 匹配助战干员（不是按职业）；
     * 该玩家助战列表里没有这个干员返回 null。
     */
    public static JSONObject buildAssistEntryForChar(String uidStr, String aliasName, JSONObject status,
                                                     JSONObject chars, JSONArray slots, String wantCharId,
                                                     boolean isFriend) {
        if (chars == null || slots == null || slots.isEmpty() || wantCharId == null) {
            return null;
        }
        JSONArray assistCharList = new JSONArray();
        int slotIndex = -1;
        JSONObject matchedChar = null;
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
            JSONObject assistChar = new JSONObject(true);
            for (String k : new String[]{"charId", "skills", "mainSkillLvl", "evolvePhase", "favorPoint",
                    "potentialRank", "level", "crisisRecord", "crisisV2Record", "currentEquip", "equip",
                    "tmpl", "currentTmpl"}) {
                if (owned.containsKey(k)) {
                    assistChar.put(k, owned.get(k));
                }
            }
            String skin = owned.getString("skin");
            if (skin == null || skin.isEmpty()) {
                skin = owned.getString("charId") + "#1";
            }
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
            if (slotIndex < 0 && wantCharId.equals(owned.getString("charId"))) {
                slotIndex = i;
                matchedChar = assistChar;
            }
        }
        if (slotIndex < 0 || matchedChar == null) {
            return null;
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
        entry.put("powerScore", estimatePowerScore(matchedChar));
        entry.put("isFriend", isFriend);
        entry.put("canRequestFriend", !isFriend);
        entry.put("assistSlotIndex", slotIndex);
        entry.put("secretary", status == null ? null : status.getString("secretary"));
        entry.put("secretarySkinId", status == null ? null : status.getString("secretarySkinId"));
        entry.put("secretarySkinSp", status != null && status.getBooleanValue("secretarySkinSp"));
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

                // ① 好友的助战（官方上限 6，且总数与路人合计 6）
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
                        // 有备注（alias）的好友视为星标好友，客户端会单独展示在「星标好友助战」栏
                        if (friendAlias != null && !friendAlias.isEmpty()) {
                            starFriendAssistList.add(entry);
                        }
                    }
                }

                // ② 路人的助战（凑到 9 个）
                List<SearchAssistCharList> searchAssist = userDao.SearchAssistCharList("$." + profession);
                ArknightsApplication.LOGGER.info("[quest] getAssistList prof={} 好友={} 搜索命中={} 已凑={}",
                        profession, FriendList.size(), searchAssist == null ? -1 : searchAssist.size(),
                        assistList.size());
                if (searchAssist != null) {
                    Collections.shuffle(searchAssist);
                    // 官服实测 assistList 固定 6 条（(0好友,6路人)/(1好友,5路人)），不是 9
                    for (int i = 0; i < searchAssist.size() && assistList.size() < 6; i++) {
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
                // 官服是「下次允许刷新的时间戳」（捕获值在抓包时刻附近），不是硬编码常量
                result.put("allowAskTs", ArknightsApplication.getTimestamp());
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
                        // 第 11 章起的剧情关（如 st_11-03）不在手写链里，但在 stage_table 中且玩家已解锁：
                        // 退化成空链继续结算，后续由 unlockCondition 解锁（否则这些关永远无法完成）
                        JSONObject storyCfg = ArknightsApplication.stageTable == null ? null
                                : ArknightsApplication.stageTable.getJSONObject(stageId);
                        JSONObject storyStages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
                        if (storyCfg != null && storyStages != null && storyStages.containsKey(stageId)
                                && "MAIN".equals(storyCfg.getString("stageType"))) {
                            ArknightsApplication.LOGGER.info(
                                    "[finishStoryStage] {} 不在手写链，按 stage_table 条件结算", stageId);
                            stageClear = new JSONObject(true);
                        }
                    }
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

                    // 连带通关 + 条件表解锁（与 BattleFinish 同一套规则）
                    markCompanionStagesCleared(UserSyncData, stageId, 3, unlockStages, unlockStagesObject);
                    int storyByCond = unlockByConditionsCascade(UserSyncData, unlockStages, unlockStagesObject);
                    if (storyByCond > 0) {
                        ArknightsApplication.LOGGER.info(
                                "[finishStoryStage] 条件表解锁 " + storyByCond + " 张（看完 " + stageId + "）");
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
                    // 复刻区块解锁（官服抓包：finishStoryStage 响应带 modified.retro.block）
                    // 映射链：retroTable.stageList[stageId].zoneId → zoneToRetro[zoneId] → retroId
                    // （1507/1535 条 stage 可映射；act37side_st01 → permanent_sub_7_zone1 → permanent_sub_7_…）
                    try {
                        JSONObject retroTable = ArknightsApplication.retroTable;
                        JSONObject stageList = retroTable == null ? null : retroTable.getJSONObject("stageList");
                        JSONObject stageDef = stageList == null ? null : stageList.getJSONObject(stageId);
                        String zoneId = stageDef == null ? null : stageDef.getString("zoneId");
                        JSONObject zoneToRetro = retroTable == null ? null : retroTable.getJSONObject("zoneToRetro");
                        String retroId = (zoneId == null || zoneToRetro == null) ? null
                                : zoneToRetro.getString(zoneId);
                        if (retroId != null) {
                            JSONObject retroNode = UserSyncData.getJSONObject("retro");
                            if (retroNode == null) {
                                retroNode = new JSONObject(true);
                                retroNode.put("coin", Math.max(0, retroTable.getIntValue("initRetroCoin")));
                                retroNode.put("supplement", 1);
                                retroNode.put("block", new JSONObject(true));
                                retroNode.put("trail", new JSONObject(true));
                                retroNode.put("lst", new JSONObject(true));
                                retroNode.put("nst", new JSONObject(true));
                                retroNode.put("rewardPerm", 0);
                                UserSyncData.put("retro", retroNode);
                            }
                            JSONObject block = retroNode.getJSONObject("block");
                            if (block == null) {
                                block = new JSONObject(true);
                                retroNode.put("block", block);
                            }
                            JSONObject item = block.getJSONObject(retroId);
                            boolean needUnlock = item == null || item.getIntValue("locked") != 0;
                            if (needUnlock) {
                                if (item == null) {
                                    item = new JSONObject(true);
                                    block.put(retroId, item);
                                }
                                item.put("locked", 0);
                                item.put("open", 1);
                                JSONObject one = new JSONObject(true);
                                one.put("locked", 0);
                                one.put("open", 1);
                                JSONObject blockDelta = new JSONObject(true);
                                blockDelta.put(retroId, one);
                                JSONObject retroDelta = new JSONObject(true);
                                retroDelta.put("block", blockDelta);
                                modified.put("retro", retroDelta);
                                ArknightsApplication.LOGGER.info(
                                        "[finishStoryStage] 解锁复刻区块 {}（stage={} zone={}）",
                                        retroId, stageId, zoneId);
                            }
                        }
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[finishStoryStage] retro 解锁失败: {}", e.toString());
                    }
                    modified.put("status", status);
                    modified.put("dungeon", dungeon);
                    JSONArray pmStoryStage = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    if (pmStoryStage != null && !pmStoryStage.isEmpty()) {
                        reward.put("pushMessage", pmStoryStage);
                    }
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

    private static String extractAssistCharId(JSONObject af) {
        if (af == null) {
            return null;
        }
        String cid = af.getString("charId");
        if (cid != null && !cid.isEmpty()) {
            return cid;
        }
        JSONObject ac = af.getJSONObject("assistChar");
        if (ac != null && ac.getString("charId") != null) {
            return ac.getString("charId");
        }
        JSONArray list = af.getJSONArray("assistCharList");
        int idx = af.getIntValue("assistSlotIndex");
        if (list != null && idx >= 0 && idx < list.size()) {
            JSONObject item = list.getJSONObject(idx);
            if (item != null && item.getString("charId") != null) {
                return item.getString("charId");
            }
        }
        return null;
    }

    private static volatile JSONObject ZONE_RECORD_REWARDS_CACHE = null;
    private static volatile JSONObject STAGE_FOG_INFO_CACHE = null;

    private static synchronized JSONObject zoneRecordRewardsMap() {
        if (ZONE_RECORD_REWARDS_CACHE != null) {
            return ZONE_RECORD_REWARDS_CACHE;
        }
        JSONObject map = new JSONObject(true);
        try {
            String path = System.getProperty("user.dir") + "/data/excel/zone_table.json";
            JSONObject zt = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject grouped = zt == null ? null : zt.getJSONObject("zoneRecordGroupedData");
            if (grouped != null) {
                for (String zid : grouped.keySet()) {
                    JSONObject g = grouped.getJSONObject(zid);
                    JSONArray records = g == null ? null : g.getJSONArray("records");
                    if (records == null) {
                        continue;
                    }
                    for (int i = 0; i < records.size(); i++) {
                        JSONObject rec = records.getJSONObject(i);
                        JSONArray rws = rec == null ? null : rec.getJSONArray("rewards");
                        if (rws == null) {
                            continue;
                        }
                        for (int j = 0; j < rws.size(); j++) {
                            JSONObject rw = rws.getJSONObject(j);
                            if (rw == null) {
                                continue;
                            }
                            String bindStage = rw.getString("bindStageId");
                            JSONArray rewardArr = rw.getJSONArray("recordReward");
                            if (bindStage != null && rewardArr != null) {
                                map.put(bindStage, rewardArr);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[quest] 读取 zone_table.zoneRecordGroupedData 失败: {}", e.toString());
        }
        ZONE_RECORD_REWARDS_CACHE = map;
        return map;
    }

    private static synchronized JSONObject stageFogInfoMap() {
        if (STAGE_FOG_INFO_CACHE != null) {
            return STAGE_FOG_INFO_CACHE;
        }
        JSONObject out = new JSONObject(true);
        try {
            String path = System.getProperty("user.dir") + "/data/excel/stage_table.json";
            JSONObject st = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject fog = st == null ? null : st.getJSONObject("stageFogInfo");
            if (fog != null) {
                out = fog;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[quest] 读取 stage_table.stageFogInfo 失败: {}", e.toString());
        }
        STAGE_FOG_INFO_CACHE = out;
        return out;
    }

    @PostMapping(value = {"/getMainlineRecordRewards"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getMainlineRecordRewards(@RequestHeader(value = "secret", required = false) String secret,
                                               @RequestBody(required = false) JSONObject JsonBody,
                                               HttpServletResponse response,
                                               HttpServletRequest request) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /quest/getMainlineRecordRewards");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            JSONObject err = new JSONObject(true);
            err.put("result", 2);
            err.put("error", "无法查询到此账户");
            return err;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                JSONObject err = new JSONObject(true);
                err.put("result", 2);
                err.put("error", "无法查询到此账户");
                return err;
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject err = new JSONObject(true);
                err.put("statusCode", 403);
                err.put("error", "Bad Request");
                err.put("message", "error");
                return err;
            }
            JSONObject userData = JSONObject.parseObject(account.getUser());
            JSONArray stageIds = JsonBody == null ? null : JsonBody.getJSONArray("stageId");
            JSONObject mainline = userData.getJSONObject("mainline");
            if (mainline == null) {
                mainline = new JSONObject(true);
                userData.put("mainline", mainline);
            }
            JSONObject record = mainline.getJSONObject("record");
            if (record == null) {
                record = new JSONObject(true);
                mainline.put("record", record);
            }
            JSONObject stages = userData.getJSONObject("dungeon") == null ? null
                    : userData.getJSONObject("dungeon").getJSONObject("stages");
            JSONObject rewardTable = zoneRecordRewardsMap();
            JSONArray items = new JSONArray();
            JSONObject modified = new JSONObject(true);
            JSONObject recordDelta = new JSONObject(true);
            boolean changed = false;
            if (stageIds != null) {
                for (int i = 0; i < stageIds.size(); i++) {
                    String sid = stageIds.getString(i);
                    if (sid == null || sid.isEmpty() || record.getIntValue(sid) >= 1) {
                        continue;
                    }
                    JSONObject st = stages == null ? null : stages.getJSONObject(sid);
                    if (st == null || st.getIntValue("state") < 2) {
                        continue;
                    }
                    JSONArray rwArr = rewardTable.getJSONArray(sid);
                    if (rwArr == null) {
                        continue;
                    }
                    for (int j = 0; j < rwArr.size(); j++) {
                        JSONObject rw = rwArr.getJSONObject(j);
                        if (rw == null) {
                            continue;
                        }
                        modified = com.hypergryph.arknights.core.work.processArray
                                .handleModifiedBuild(rw, modified, userData, j);
                        com.hypergryph.arknights.core.work.processArray
                                .handleUserDataChange(rw, userData, account.getUid(), j, items);
                        if (ArknightsApplication.checkCheckInItemType(rw.getString("type")) != 7) {
                            JSONObject itemGet = new JSONObject(true);
                            itemGet.put("type", rw.getString("type"));
                            itemGet.put("id", rw.getString("id"));
                            itemGet.put("count", rw.getIntValue("count"));
                            items.add(itemGet);
                        }
                    }
                    record.put(sid, 1);
                    recordDelta.put(sid, 1);
                    changed = true;
                }
            }
            JSONArray pmMainline = null;
            if (changed) {
                JSONObject mainlineDelta = new JSONObject(true);
                mainlineDelta.put("record", recordDelta);
                modified.put("mainline", mainlineDelta);
                pmMainline = com.hypergryph.arknights.core.function.MedalHelper
                        .syncAndPutDelta(userData, modified, null);
                userDao.setUserData(account.getUid(), userData);
            }
            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            out.put("items", items);
            if (pmMainline != null && !pmMainline.isEmpty()) {
                out.put("pushMessage", pmMainline);
            }
            out.put("playerDataDelta", pdd);
            return out;
        }
    }

    @PostMapping(value = {"/unlockStageFog"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockStageFog(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject JsonBody,
                                     HttpServletResponse response,
                                     HttpServletRequest request) {
        String reqStageId = JsonBody == null ? null : JsonBody.getString("stageId");
        String reqLockId = JsonBody == null ? null : JsonBody.getString("lockId");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /quest/unlockStageFog stageId=" + reqStageId + " lockId=" + reqLockId);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            JSONObject err = new JSONObject(true);
            err.put("result", 2);
            err.put("error", "无法查询到此账户");
            return err;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                JSONObject err = new JSONObject(true);
                err.put("result", 2);
                err.put("error", "无法查询到此账户");
                return err;
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject err = new JSONObject(true);
                err.put("statusCode", 403);
                err.put("error", "Bad Request");
                err.put("message", "error");
                return err;
            }
            JSONObject userData = JSONObject.parseObject(account.getUser());
            JSONObject modified = new JSONObject(true);
            JSONArray pmFog = null;
            JSONObject fogMap = stageFogInfoMap();
            JSONObject fogDef = null;
            if (reqLockId != null && fogMap.containsKey(reqLockId)) {
                fogDef = fogMap.getJSONObject(reqLockId);
            } else if (reqStageId != null) {
                for (String k : fogMap.keySet()) {
                    JSONObject v = fogMap.getJSONObject(k);
                    if (v != null && reqStageId.equals(v.getString("stageId"))) {
                        fogDef = v;
                        break;
                    }
                }
            }
            if (fogDef != null) {
                String targetStageId = fogDef.getString("stageId");
                String preStage = fogDef.getString("preposedStageId");
                String preLockId = fogDef.getString("preposedLockId");
                JSONObject dungeon = userData.getJSONObject("dungeon");
                if (dungeon == null) {
                    dungeon = new JSONObject(true);
                    userData.put("dungeon", dungeon);
                }
                JSONObject stages = dungeon.getJSONObject("stages");
                if (stages == null) {
                    stages = new JSONObject(true);
                    dungeon.put("stages", stages);
                }
                boolean preOk = (preStage == null || preStage.isEmpty())
                        || (stages.getJSONObject(preStage) != null
                            && stages.getJSONObject(preStage).getIntValue("state") >= 2);
                if (preOk && preLockId != null && !preLockId.isEmpty()) {
                    JSONObject preFogDef = fogMap.getJSONObject(preLockId);
                    String preLockStage = preFogDef == null ? null : preFogDef.getString("stageId");
                    if (preLockStage != null && !preLockStage.isEmpty() && !stages.containsKey(preLockStage)) {
                        preOk = false;
                    }
                }
                if (preOk && targetStageId != null && !targetStageId.isEmpty()) {
                    String itemId = fogDef.getString("unlockItemId");
                    String itemType = fogDef.getString("unlockItemType");
                    int itemNum = fogDef.getIntValue("unlockItemNum");
                    boolean costOk = true;
                    if (itemNum > 0 && itemId != null && !itemId.isEmpty() && "MATERIAL".equals(itemType)) {
                        JSONObject inv = userData.getJSONObject("inventory");
                        int curCnt = inv == null ? 0 : inv.getIntValue(itemId);
                        if (curCnt < itemNum) {
                            costOk = false;
                        } else {
                            inv.put(itemId, curCnt - itemNum);
                            JSONObject invDelta = new JSONObject(true);
                            invDelta.put(itemId, curCnt - itemNum);
                            modified.put("inventory", invDelta);
                        }
                    }
                    if (costOk) {
                        JSONObject stNode = stages.getJSONObject(targetStageId);
                        if (stNode == null) {
                            stNode = ArknightsApplication.newStageRecord(targetStageId);
                            stages.put(targetStageId, stNode);
                        }
                        JSONObject stagesDelta = new JSONObject(true);
                        stagesDelta.put(targetStageId, stNode);
                        JSONObject dungeonDelta = new JSONObject(true);
                        dungeonDelta.put("stages", stagesDelta);
                        modified.put("dungeon", dungeonDelta);
                        pmFog = com.hypergryph.arknights.core.function.MedalHelper
                                .syncAndPutDelta(userData, modified, null);
                        userDao.setUserData(account.getUid(), userData);
                    }
                }
            }
            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            if (pmFog != null && !pmFog.isEmpty()) {
                out.put("pushMessage", pmFog);
            }
            out.put("playerDataDelta", pdd);
            return out;
        }
    }
}
