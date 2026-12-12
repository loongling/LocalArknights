package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.dao.UserSnapshot;
import com.hypergryph.arknights.core.function.ActivityLedger;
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

    private static JSONObject rejected(String reason) {
        JSONObject result = new JSONObject(true);
        result.put("result", 1);
        result.put("error", reason);
        return result;
    }

    @PostMapping(
            value = {"/battleStart"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject BattleStart(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return rejected("server is close");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject error = rejected("无法查询到此账户");
            error.put("result", 2);
            return error;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            return rejected("账户不可用");
        }
        JSONObject user = JSONObject.parseObject(account.getUser());
        try {
            String stageId = JsonBody.getString("stageId");
            if (!QuestProgression.forSave(user, null, null).canStart(stageId)) {
                return rejected("关卡未解锁或不在开放时间");
            }
            JSONObject cfg = stageTable.getJSONObject(stageId);
            String before = MissionHelper.snapshotMission(user);
            QuestBattle.Start start = QuestBattle.begin(user, cfg, JsonBody, ArknightsApplication.getTimestamp());
            JSONObject pending = start.battle();
            JSONObject modified = new JSONObject(true);
            JSONObject dungeon = new JSONObject(true);
            JSONObject stages = new JSONObject(true);
            JSONObject records = user.getJSONObject("dungeon").getJSONObject("stages");
            stages.put(stageId, records.getJSONObject(stageId));
            if (start.abandonedStage() != null) {
                stages.put(start.abandonedStage(), records.getJSONObject(start.abandonedStage()));
            }
            if (start.abandonedCost() > 0) {
                MissionHelper.addProgress(user, "CostAp", start.abandonedCost());
                MissionHelper.syncAndPutDelta(user, modified, before);
            }
            dungeon.put("stages", stages);
            modified.put("dungeon", dungeon);
            modified.put("status", user.getJSONObject("status"));
            JSONObject delta = new JSONObject(true);
            delta.put("deleted", new JSONObject(true));
            delta.put("modified", modified);
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", delta);
            result.put("result", 0);
            result.put("battleId", pending.getString("battleId"));
            result.put("isApProtect", pending.getBooleanValue("protected") ? 1 : 0);
            result.put("apFailReturn", pending.getIntValue("refund"));
            result.put("inApProtectPeriod", false);
            result.put("notifyPowerScoreNotEnoughIfFailed", false);
            return (start.resumed() || UserSnapshot.trySave(account, user)) ? result : UserSnapshot.conflict();
        } catch (QuestBattle.Rejected e) {
            return rejected(e.getMessage());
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

        JSONObject result = new JSONObject(true);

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

        try {
            JSONObject settled = settleBattle(UserSyncData, BattleData, ArknightsApplication.getTimestamp());
            return UserSnapshot.trySave(account, UserSyncData) ? settled : UserSnapshot.conflict();
        } catch (QuestBattle.Rejected e) {
            return rejected(e.getMessage());
        }
    }

    /** Called with a detached snapshot. No intermediate writes, including on failure/practice. */
    JSONObject settleBattle(JSONObject UserSyncData, JSONObject BattleData, long now) {
        String missionSnap = MissionHelper.snapshotMission(UserSyncData);
        JSONObject result = new JSONObject(true);
        JSONArray firstReward = new JSONArray();
        JSONObject settings = ArknightsApplication.serverConfig.getJSONObject("battle");
        int inputState = BattleData.getIntValue("completeState");
        if (settings.getBooleanValue("debug")) {
            inputState = 3;
        }
        String battleId = BattleData.getString("battleId");
        JSONObject reservation = QuestBattle.reservation(UserSyncData, battleId);
        QuestBattle.Finish finished = QuestBattle.finish(UserSyncData, battleId, inputState, now);
        String stageId = finished.stageId();
        JSONObject stage_table = stageTable.getJSONObject(stageId);
        if (stage_table == null) throw new QuestBattle.Rejected("关卡配置不存在");
        if (finished.practice()) {
            return handlePracticeMode(UserSyncData, stageId);
        }
        if (finished.spent() > 0) {
            MissionHelper.addProgress(UserSyncData, "CostAp", finished.spent());
        }
        int completeState = finished.stars();
        if (completeState == 1) {
            JSONObject failure = handleBattleFailure(UserSyncData, finished.refunded());
            if (finished.spent() > 0) {
                MissionHelper.syncAndPutDelta(UserSyncData,
                        failure.getJSONObject("playerDataDelta").getJSONObject("modified"), missionSnap);
            }
            return failure;
        }

        // Only a server simulation may seal module evidence. Never infer deployment
        // or per-operator statistics from BattleData, roster edits or replay uploads.
        JSONObject moduleDelta = ModuleBattle.consume(UserSyncData, reservation, finished);
        JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars");
        JSONObject troop = new JSONObject(true);
        int DropRate = settings.getIntValue("dropRate");
        JSONArray touchedMissions = MissionHelper.onStageCleared(UserSyncData,
                stageId, finished.completeTimes(), completeState, false, finished.replay());
        // 每日/周任务：通关次数、击杀数（事件驱动）
        MissionHelper.addProgress(UserSyncData, "CompleteStageAnyType", 1);
        // StageWithEnemyKill = 击败敌方领袖(boss)，用 stage_table.bossMark 判定，不是「有击杀就算」
        if (stage_table.getBooleanValue("bossMark")
                && BattleData.getIntValue("killCnt") > 0) {
            MissionHelper.addProgress(UserSyncData, "StageWithEnemyKill", 1);
        }
        MissionHelper.addProgress(UserSyncData, "EnemyKillInAnyStage", BattleData.getIntValue("killCnt"));
        if (finished.assist()) {
            MissionHelper.addProgress(UserSyncData, "StageWithAssistChar", 1);
        }
        // 新服开启活动 V3：打完一局立刻重算见习任务进度（不用等重进主界面）
        MissionHelper.refreshGuideV3(UserSyncData);
        if (!touchedMissions.isEmpty()) {
            ArknightsApplication.LOGGER.info("[MissionHelper] 本次达成任务: " + touchedMissions.toJSONString());
        }

        // 10. 首次通关奖励
        // ONCE（首通）与 COMPLETE（首次三星源石）必须解耦：
        // 首次只 2 星 → 只发 ONCE；之后补打 3 星 → 只发 COMPLETE
        boolean FirstClear = finished.firstClear();
        boolean firstThreeStar = finished.firstThreeStar();
        JSONObject recruit = new JSONObject();
        JSONObject charGet = null;
        if (FirstClear) {
            charGet = handleFirstClearRewards(UserSyncData, stageId, chars, troop, firstReward,
                    firstThreeStar);
            if (stageId.equals("main_00-02") ) {
                recruit = handleNormalGachaUnlock(UserSyncData);
            }
        } else if (firstThreeStar) {
            // 首通时没到 3 星，这次补上的三星源石在这里发
            grantCompleteRewards(UserSyncData, stageId, chars, troop, firstReward);
        }

        // 11. 关卡解锁
        JSONArray unlockStages = new JSONArray();
        JSONArray unlockStagesObject = new JSONArray();
        handleStageUnlock(UserSyncData, stageId, unlockStages, unlockStagesObject, FirstClear);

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
        JSONObject activityRewardDelta = buildActivityRewardDelta(UserSyncData, result,
                stage_table.getString("zoneId"), now, activity::activityTable);
        JSONObject playerDataDelta = buildPlayerDataDelta(UserSyncData, unlockStagesObject, stageId, troop);
        if (!recruit.isEmpty()) playerDataDelta.getJSONObject("modified").put("recruit", recruit);
        if (FirstClear && stageId.equals("main_00-10")) {
            JSONObject checkIn = new JSONObject(true);
            checkIn.put("newbiePackage", UserSyncData.getJSONObject("checkIn").getJSONObject("newbiePackage"));
            playerDataDelta.getJSONObject("modified").put("checkIn", checkIn);
        }
        if (activityRewardDelta != null) {
            playerDataDelta.getJSONObject("modified").put("activity", activityRewardDelta);
        }
        // 15.1 实时重算任务并下发增量（不只看 touchedMissions：
        //      状态型任务/见习任务可能只靠重算推进，也必须让客户端看到）
        JSONObject modifiedDelta = playerDataDelta.getJSONObject("modified");
        if (moduleDelta != null) modifiedDelta.put("equipment", moduleDelta);
        MissionHelper.syncAndPutDelta(UserSyncData, modifiedDelta, missionSnap);
        if (activityRewardDelta != null && UserSyncData.getJSONObject("tshop") != null) {
            modifiedDelta.put("tshop", UserSyncData.getJSONObject("tshop"));
        }
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    // ========== 辅助方法实现 ==========
    private JSONObject handleNormalGachaUnlock(JSONObject UserSyncData) {
        UserSyncData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots").getJSONObject("0").put("state", 1);
        UserSyncData.getJSONObject("recruit").getJSONObject("normal").getJSONObject("slots").getJSONObject("1").put("state", 1);
        return UserSyncData.getJSONObject("recruit");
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

    private JSONObject handlePracticeMode(JSONObject UserSyncData, String stageId) {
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

    private JSONObject handleBattleFailure(JSONObject UserSyncData, int apFailReturn) {
        JSONObject result = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        JSONObject modified = new JSONObject(true);

        // 与官服抓包（parsed/007_01、008_00、009_00、011_00、020_00、parsed_1723/023_00 等 10 例）一致：
        //   result=0、apFailReturn=本次实际返还值、expScale=goldScale=1、四类奖励全空、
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

    private static JSONArray detailRewards(JSONObject config) {
        JSONObject info = config.getJSONObject("stageDropInfo");
        JSONArray rewards = info == null ? null : info.getJSONArray("displayDetailRewards");
        return rewards == null ? new JSONArray() : rewards;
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

        JSONArray displayDetailRewards = detailRewards(stageTable.getJSONObject(stageId));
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
            handleFirstClearReward(UserSyncData, rewardId, rewardType, chars, troop);
            if (!"CHAR".equals(rewardType)) {
                JSONObject filtered = new JSONObject();
                filtered.put("type", rewardType);
                filtered.put("id", rewardId);
                filtered.put("count", 1);
                firstReward.add(filtered);
            }
            ArknightsApplication.LOGGER.info("[battleFinish] 首次三星补发 COMPLETE 奖励 {} ({})",
                    rewardId, rewardType);
        }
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
                break; // Credit and filter all candidate tokens together when building the delta.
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

    private void handleStageUnlock(JSONObject UserSyncData, String stageId,
                                   JSONArray unlockStages, JSONArray unlockStagesObject, boolean firstClear) {
        QuestProgression rules = QuestProgression.forSave(UserSyncData, unlockStages, unlockStagesObject);
        rules.companions(stageId);
        JSONObject chain = ArknightsApplication.resolveStageChain(stageId, false);
        rules.manual(stageId, chain);
        rules.campaign(ArknightsApplication.campaignStages);
        rules.chapters();
        rules.conditions(QuestProgression.REGULAR);
        advanceChainProgress(UserSyncData, stageId, chain);
        if (firstClear && "main_00-10".equals(stageId)) {
            JSONObject newbie = UserSyncData.getJSONObject("checkIn").getJSONObject("newbiePackage");
            long end = ArknightsApplication.getTimestamp() + 1209600L;
            newbie.put("open", true);
            newbie.put("finish", end);
            newbie.put("stopSale", end);
        }
    }

    private static void advanceChainProgress(JSONObject user, String stageId, JSONObject chain) {
        String next = chain == null ? null : chain.getString("next");
        JSONObject target = next == null ? null : stageTable.getJSONObject(next);
        JSONObject status = user.getJSONObject("status");
        if (target != null && status != null && "MAIN".equals(target.getString("stageType"))
                && stageId.equals(status.getString("mainStageProgress"))
                && user.getJSONObject("dungeon").getJSONObject("stages").containsKey(next)) {
            status.put("mainStageProgress", next);
        }
    }

    public static int applyStageUnlocks(JSONObject user) {
        return QuestProgression.forSave(user, null, null).manualAll(mainStage);
    }

    static int unlockByConditions(JSONObject user, JSONArray unlocked, JSONArray entries) {
        return QuestProgression.forSave(user, unlocked, entries).conditions(QuestProgression.MAIN);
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
    static void maybeAdvanceMainStageProgress(JSONObject UserSyncData, String newStageId) {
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

    public static int[] repairStageProgress(JSONObject user) {
        return QuestProgression.forSave(user, null, null).repair(mainStage);
    }

    public static int unlockCampaignByConditions(JSONObject user, JSONArray unlocked, JSONArray entries) {
        return QuestProgression.forSave(user, unlocked, entries).conditions(Set.of("CAMPAIGN"));
    }

    public static int unlockCampaignStages(JSONObject user, JSONArray unlocked, JSONArray entries) {
        return QuestProgression.forSave(user, unlocked, entries).campaign(ArknightsApplication.campaignStages);
    }

    public static int applyActivityUnlocks(JSONObject user) {
        return QuestProgression.forSave(user, null, null).conditions(Set.of("ACTIVITY"));
    }

    /** Credit only active, unambiguous token candidates. Build the delta from those exact writes. */
    static JSONObject buildActivityRewardDelta(JSONObject user, JSONObject result, String zoneId,
                                                long now, java.util.function.Supplier<JSONObject> lookup) {
        JSONObject delta = new JSONObject(true);
        JSONObject table = null;
        for (String key : List.of("rewards", "firstRewards", "unusualRewards", "additionalRewards")) {
            JSONArray rewards = result.getJSONArray(key);
            if (rewards == null) continue;
            for (int i = 0; i < rewards.size(); i++) {
                JSONObject reward = rewards.getJSONObject(i);
                if (reward == null || !"ACTIVITY_ITEM".equals(reward.getString("type"))) continue;
                if (table == null) table = lookup.get();
                String[] owner = ActivityLedger.resolve(table, reward.getString("id"), zoneId, now);
                if (owner == null) {
                    rewards.remove(i--);
                    continue;
                }
                if (!ActivityLedger.credit(user, owner, reward.getIntValue("count"))) {
                    throw new QuestBattle.Rejected("活动代币无法入账，请检查存档后重新结算");
                }
                ActivityLedger.syncWallet(user, table.getJSONObject("basicInfo").getJSONObject(owner[1]), owner[1]);
                JSONObject group = delta.getJSONObject(owner[0]);
                if (group == null) {
                    group = new JSONObject(true);
                    delta.put(owner[0], group);
                }
                JSONObject state = new JSONObject(true);
                state.put("coin", ActivityLedger.wallet(user, owner[0], owner[1]).getIntValue("coin"));
                group.put(owner[1], state);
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
        JSONArray displayDetailRewards = detailRewards(stage_table);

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
                break; // See buildActivityRewardDelta: the stage zone determines the actual wallet.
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
                    if (!UserSnapshot.trySave(Accounts.get(0), UserSyncData)) return UserSnapshot.conflict();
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
                    if (!UserSnapshot.trySave(Accounts.get(0), UserSyncData)) return UserSnapshot.conflict();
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
                    if (!UserSnapshot.trySave(Accounts.get(0), UserSyncData)) return UserSnapshot.conflict();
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
                    JSONObject storyCfg = stageId == null ? null : stageTable.getJSONObject(stageId);
                    if (storyCfg == null || !storyCfg.getBooleanValue("isStoryOnly")) {
                        return rejected("不是有效的剧情关卡");
                    }
                    JSONArray rewards = new JSONArray();
                    JSONArray unlockStages = new JSONArray();
                    JSONArray unlockStagesObject = new JSONArray();
                    JSONArray alert = new JSONArray();
                    QuestProgression rules = QuestProgression.forSave(UserSyncData, unlockStages, unlockStagesObject);
                    JSONObject dungeonStages = UserSyncData.getJSONObject("dungeon").getJSONObject("stages");
                    if (!dungeonStages.containsKey(stageId)) {
                        // A permanent block may just have been opened without a full sync.
                        rules.chapters();
                        rules.conditions(QuestProgression.REGULAR);
                    }
                    if (!rules.canStart(stageId)) return rejected("剧情关卡未解锁或不在开放时间");
                    boolean isRetro = JsonBody.getIntValue("isRetro") == 1;
                    JSONObject stageClear = ArknightsApplication.resolveStageChain(stageId, isRetro);
                    JSONObject stageRec = dungeonStages.getJSONObject(stageId);
                    int DropRate = ArknightsApplication.serverConfig.getJSONObject("battle").getIntValue("dropRate");
                    JSONObject reward;
                    if (stageRec.getIntValue("state") < 3) {
                        stageRec.put("state", 3);
                        stageRec.put("completeTimes", Math.max(1, stageRec.getIntValue("completeTimes")));
                        // 首通奖励：按关卡表的 diamondOnceDrop 发（0 的关不发，例如 spst_* 结局剧情）
                        int diamondOnce = storyCfg.getIntValue("diamondOnceDrop");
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

                    rules.manual(stageId, stageClear);
                    rules.chapters();
                    rules.conditions(QuestProgression.REGULAR);
                    advanceChainProgress(UserSyncData, stageId, stageClear);
                    reward = new JSONObject(true);
                    JSONObject storyDelta = new JSONObject(true);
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
                    status.put("mainStageProgress", UserSyncData.getJSONObject("status").get("mainStageProgress"));
                    modified.put("status", status);
                    modified.put("dungeon", dungeon);
                    storyDelta.put("deleted", new JSONObject(true));
                    storyDelta.put("modified", modified);
                    reward.put("playerDataDelta", storyDelta);
                    reward.put("rewards", rewards);
                    reward.put("unlockStages", unlockStages);
                    reward.put("alert", alert);
                    reward.put("result", 0);
                    return UserSnapshot.trySave(Accounts.get(0), UserSyncData) ? reward : UserSnapshot.conflict();
                }
            }
        }
    }
}
