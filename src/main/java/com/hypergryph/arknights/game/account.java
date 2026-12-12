package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.mailInstanceDao;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;

import java.util.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.*;

import static com.hypergryph.arknights.core.shop.PeriodicShopReset.resetIfNeeded;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;
import static com.hypergryph.arknights.core.work.checkActLogin.needAddIndex;
import static com.hypergryph.arknights.core.work.checkActLogin.needResetIndex;
import static com.hypergryph.arknights.core.work.checkCanCheckIn.canCheckIn;
import static com.hypergryph.arknights.core.work.checkNeedChangeGroup.needChange;
import static com.hypergryph.arknights.core.work.checkNeedChangeGroup.nextGroupId;

@RestController
@RequestMapping({"/account"})
public class account {
    private static final Logger LOGGER = LogManager.getLogger();

    public account() {
    }

    @PostMapping(
            value = {"/login"},
            produces = {"application/json; charset=utf-8"}
    )
    public JSONObject Login(@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /account/login");
        LOGGER.info("Received JSON: " + JsonBody.toJSONString());

        // 按 Host 头区分国服 / 国际服：例如 gs.arknights.global:8443 就是国际服。
        // 国际服的 clientVersion / resVersion 跟国服配置对不上，不能套用同一套版本校验。
        String host = request.getHeader("Host");
        if (host == null || host.isEmpty()) {
            host = request.getHeader("host");
        }
        if (host == null || host.isEmpty()) {
            host = request.getHeader("X-Forwarded-Host");
        }
        if (host == null || host.isEmpty()) {
            host = request.getServerName();
        }
        boolean isGlobal = host != null && host.toLowerCase().contains("global");

        String secret = JsonBody.getString("token");
        int platform = JsonBody.getInteger("platform");
        String assetsVersion = JsonBody.getString("assetsVersion");
        String clientVersion = JsonBody.getString("clientVersion");
        LOGGER.info("[login] host={} isGlobal={} platform={} clientVersion={} resVersion={}",
                host, isGlobal, platform, clientVersion, assetsVersion);

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        JSONObject result = new JSONObject(true);
        if (checkAccount(secret)) {
            Long uid = ((Account) Accounts.get(0)).getUid();
            if (!isGlobal) {
                if (!clientVersion.equals(ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("Windows").getString("clientVersion"))) {
                    result.put("result", 2);
                    result.put("error", "客户端版本需要更新");
                    return result;
                } else if (platform == 2 && !assetsVersion.equals(ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("Windows").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                } else if (platform == 1 && !assetsVersion.equals(ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("Android").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                }
            } else {
                if (!clientVersion.equals(ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("global_Android").getString("clientVersion"))) {
                    result.put("result", 2);
                    result.put("error", "客户端版本需要更新");
                    return result;
                } else if (platform == 2 && !assetsVersion.equals(ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("global_Windows").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                } else if (platform == 1 && !assetsVersion.equals(ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("global_Android").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                }
            }

            if (((Account) Accounts.get(0)).getUser().equals("{}")) {
                JSONObject userData = ArknightsApplication.DefaultSyncData;
                userData.getJSONObject("status").put("registerTs", (new Date()).getTime() / 1000L);
                userData.getJSONObject("status").put("lastApAddTime", (new Date()).getTime() / 1000L);
                userDao.setUserData(uid, userData);
            }

            try {
                List<Account> fresh = userDao.queryAccountBySecret(secret);
                JSONObject loginUserData = JSONObject.parseObject(fresh.get(0).getUser());
                if (resetIfNeeded(loginUserData)) {
                    userDao.setUserData(uid, loginUserData);
                    LOGGER.info("[login] uid={} 周/月礼包商店已按周期重置", uid);
                }
            } catch (Exception e) {
                LOGGER.warn("[login] 周/月礼包商店重置失败: {}", e.toString());
            }
            //ArknightsApplication.addSecretForIP(clientIp, secret);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("result", 0);
            data.put("uid", uid);
            data.put("secret", secret);
            data.put("token", secret);
            data.put("serviceLicenseVersion", 0);
            result.put("result", 0);
            result.put("uid", uid);
            result.put("token", secret);
            result.put("secret", secret);
            result.put("serviceLicenseVersion", 0);
            result.put("data", data);
        }
        else {
            createError(secret, response);
        }
        return result;
    }


    /**
     * 校准历史受损的 maxAp（早期版本用未扩容的旧表，升级后上限会缩水到 84/128 等）。
     * 返回是否发生了修正。
     */
    private static boolean calibrateMaxAp(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        JSONObject status = userData.getJSONObject("status");
        if (status == null) {
            return false;
        }
        int level = status.getIntValue("level");
        if (level <= 0) {
            return false;
        }
        int want = com.hypergryph.arknights.game.quest.expectedMaxApForLevel(level);
        if (status.getIntValue("maxAp") != want) {
            ArknightsApplication.LOGGER.info("[account] 校准 maxAp：Lv.{} {} → {}",
                    level, status.getIntValue("maxAp"), want);
            status.put("maxAp", want);
            return true;
        }
        return false;
    }


    /**
     * 校准 pushFlags.hasFriendRequest：只认 direction == 1（收到的申请），
     * 发送方自己 direction == 0 不应亮红点。
     */
    private static boolean calibrateFriendRequestFlag(JSONObject userData, long uid) {
        if (userData == null) {
            return false;
        }
        boolean has = com.hypergryph.arknights.game.social.hasIncomingFriendRequestOf(uid);
        JSONObject flags = userData.getJSONObject("pushFlags");
        if (flags == null) {
            if (!has) {
                return false;
            }
            flags = new JSONObject(true);
            userData.put("pushFlags", flags);
        }
        int want = has ? 1 : 0;
        if (flags.getIntValue("hasFriendRequest") != want) {
            flags.put("hasFriendRequest", want);
            return true;
        }
        return false;
    }

    @PostMapping(
            value = {"/syncData"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SyncData(@RequestHeader(value = "secret", required = false)String secret,HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /account/syncData");
        //String secret = ArknightsApplication.getSecretByIP(clientIp);
        long uid = userDao.queryUidBySecret(secret);
        if (checkAccount(secret)) {
            // **查询数据库**
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            // **获取用户数据**
            Account user = accounts.get(0);
            // **解析用户数据**
            JSONObject UserSyncData;
            try {
                UserSyncData = JSONObject.parseObject(user.getUser());
                if (UserSyncData == null) {
                    throw new Exception("解析用户数据失败");
                }
            } catch (Exception e) {
                LOGGER.error("解析用户数据失败, UID: " + uid, e);
                return createErrorResponse(2, "用户数据损坏");
            }
            if (UserSyncData.containsKey("monthlySub")) {
                UserSyncData.remove("monthlySub");
                LOGGER.info("[syncData] 已清掉不兼容的 monthlySub（uid=" + uid + "）");
            }
            try {
                int fixed = com.hypergryph.arknights.core.work.processArray.repairConsumableTs(UserSyncData);
                if (fixed > 0) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 修补了 " + fixed + " 条时限消耗品的过期时间");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 修补消耗品过期时间失败: " + e.toString());
            }
            try {
                int equipFixed = com.hypergryph.arknights.core.work.processArray.repairCurrentEquip(UserSyncData);
                if (equipFixed > 0) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 补了 " + equipFixed + " 个干员的默认基础模组（currentEquip）");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 修复默认基础模组失败: " + e.toString());
            }
            try {
                // 模组解锁任务：本服没有战斗内指标累积器，按已完成补齐（不覆盖已有记录）
                int missionFixed = com.hypergryph.arknights.game.charBuild.repairEquipMissions(UserSyncData);
                if (missionFixed > 0) {
                    userDao.setUserData(uid, UserSyncData);
                    LOGGER.info("[syncData] 补齐了 " + missionFixed + " 条模组任务记录");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 补齐模组任务记录失败: " + e.toString());
            }
            try {
                int skinFixed = com.hypergryph.arknights.core.work.processArray.repairBuildinSkins(UserSyncData);
                if (skinFixed > 0) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 修复了 " + skinFixed + " 个无效的默认皮肤（#1+ / 不存在的 #2）");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 修复默认皮肤失败: " + e.toString());
            }
            try {
                if (com.hypergryph.arknights.game.campaignV2.syncRotationAndWeekly(UserSyncData)) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 剿灭开放配置/周刷新已同步（open + campaignCurrentFee）");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 剿灭配置同步失败: " + e.toString());
            }
            try {
                if (com.hypergryph.arknights.core.function.MissionHelper.resetPeriodicalMissions(UserSyncData)) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 每日/每周任务已重置");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 任务重置失败: " + e.toString());
            }
            try {
                // 存档自愈：越级遗留的主线任务 + 任务组标记
                try {
                    if (com.hypergryph.arknights.core.function.MissionHelper
                            .healStrandedMainMissions(UserSyncData) > 0) { }
                    if (com.hypergryph.arknights.core.function.MissionHelper
                            .repairMissionGroups(UserSyncData) > 0) { }
                } catch (Exception ignored) {
                }
                if (com.hypergryph.arknights.core.function.MissionHelper.ensureGuideV3(UserSyncData)) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 已补齐 V3 见习任务 / 里程碑节点");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] V3 节点自愈失败: " + e.toString());
            }
            try {
                // 集成战略（RL v2）：补齐 rlv2 存档节点（outer 六主题 + 空 current）
                boolean rlv2Changed = com.hypergryph.arknights.core.function.Rlv2Helper.ensure(UserSyncData);
                if (rlv2Changed) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 已补齐 rlv2（集成战略）节点");
                }
                // 局内状态自愈：卡住的 GAME_SETTLE 待办 / PENDING 空待办
                if (com.hypergryph.arknights.game.rlv2.repairCurrent(UserSyncData)) {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                        userDao.setUserData(uid, UserSyncData);
                    }
                    LOGGER.info("[syncData] 集成战略局内状态已自愈");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] rlv2 节点自愈失败: " + e.toString());
            }
            try {
                com.hypergryph.arknights.game.social.repairAssistColumn(UserSyncData, uid);
            } catch (Exception e) {
                LOGGER.warn("[syncData] 助战列自愈失败: " + e.toString());
            }
            Long ts = ArknightsApplication.getTimestamp();
            Long lastLogin = UserSyncData.getJSONObject("status").getLong("lastOnlineTs");
            if (lastLogin == null) {
                // 老存档可能没有 lastOnlineTs，按「刚登录过」处理，别 NPE
                lastLogin = ts;
                UserSyncData.getJSONObject("status").put("lastOnlineTs", ts);
            }
            Long lastCKTs = UserSyncData.getJSONObject("status").getLong("lastCheckInTs");
            if (lastCKTs == null) {
                UserSyncData.getJSONObject("status").put("lastCheckInTs", 0L);
            }
            String ACPVer = UserSyncData.getJSONObject("autochessPerm").getJSONObject("seasons").getJSONObject("act3autochess").getString("versionId");
            if (ACPVer.equals("V3_1")) {
                try {
                    UserSyncData.getJSONObject("autochessPerm").getJSONObject("seasons").getJSONObject("act3autochess").put("versionId", "V3_1_1");
                    UserSyncData.getJSONObject("autochessPerm").put("latestVersion", "V3_1_1");
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 卫戍协议版本更新失败: " + e.toString());
                }
            }
            boolean canCheck = canCheckIn(lastLogin, ts);
            if (canCheck) {
                // 跨东八区 04:00：演习券恢复 30 张、碎石回体次数恢复 10 次（保留高于上限的特权存档值）
                try {
                    JSONObject st = UserSyncData.getJSONObject("status");
                    if (st != null) {
                        if (st.getIntValue("practiceTicket") < 30) {
                            st.put("practiceTicket", 30);
                        }
                        if (st.getIntValue("buyApRemainTimes") < 10) {
                            st.put("buyApRemainTimes", 10);
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 跨日重置演习券/碎石次数失败: " + e.toString());
                }
                JSONObject openServerNode = UserSyncData.getJSONObject("openServer");
                JSONObject chainLoginNode = openServerNode == null ? null : openServerNode.getJSONObject("chainLogin");
                if (chainLoginNode != null && chainLoginNode.getBooleanValue("isAvailable")) {
                    int index = chainLoginNode.getInteger("nowIndex");
                    JSONArray history = chainLoginNode.getJSONArray("history");
                    boolean indexAdd = needAddIndex(lastLogin, index, history);
                    boolean resetIndex = needResetIndex(lastLogin);
                    if (indexAdd) {
                        chainLoginNode.put("nowIndex", index + 1);
                        chainLoginNode.getJSONArray("history").add(1);
                    } else {
                        if (chainLoginNode.getJSONArray("history") == null || chainLoginNode.getJSONArray("history").isEmpty()) {
                            chainLoginNode.getJSONArray("history").add(1);
                        }
                    }
                    if (resetIndex) {
                        chainLoginNode.put("nowIndex", 0);
                    }
                }
                JSONObject openServerCheckIn = openServerNode == null ? null : openServerNode.getJSONObject("checkIn");
                if (openServerCheckIn != null && openServerCheckIn.getBooleanValue("isAvailable")) {
                    JSONArray history = openServerCheckIn.getJSONArray("history");
                    boolean hasOne = false;
                    if (history != null) {
                        for (int i = 0; i < history.size(); i++) {
                            Integer v = history.getInteger(i);
                            if (v != null && v == 1) {
                                hasOne = true;
                                break;
                            }
                        }
                    }
                    if (!hasOne) {
                        openServerCheckIn.getJSONArray("history").add(1);
                    }
                }
                // 活动签到：history 里没有 1（未签到）就补一个 1
                try {
                    com.hypergryph.arknights.game.activity.refreshCheckInActivities(UserSyncData);
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 活动签到补齐失败: " + e.toString());
                }
                UserSyncData.getJSONObject("checkIn").put("canCheckIn", 1);
                try {
                    if (com.hypergryph.arknights.core.function.MissionHelper.dailyCheckInV3(UserSyncData)) {
                        boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                        boolean retroChanged = false;
                        try {
                            retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                        }
                        if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                            userDao.setUserData(uid, UserSyncData);
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] V3 签到解锁失败: " + e.toString());
                }
                String id = UserSyncData.getJSONObject("checkIn").getString("checkInGroupId");
                boolean needChange = needChange(lastLogin, ts);
                if (needChange) {
                    String next_id = nextGroupId(id);
                    UserSyncData.getJSONObject("checkIn").put("checkInGroupId", next_id);
                }
            }
            UserSyncData.getJSONObject("status").put("lastOnlineTs", ts);
            UserSyncData.getJSONObject("status").put("lastRefreshTs", ts);
            UserSyncData.getJSONObject("pushFlags").put("status", ts);

            JSONArray missionBecame = com.hypergryph.arknights.core.function.MissionHelper
                    .refreshActiveMissions(UserSyncData);
            if (!missionBecame.isEmpty()) {
                LOGGER.info("[MissionHelper] syncData 自愈任务: " + missionBecame.toJSONString());
            }

            try {
                com.hypergryph.arknights.game.building.grantTutorialKit(UserSyncData);
            } catch (Exception ignored) {
            }

            try {
                int fixedRooms = com.hypergryph.arknights.game.building.repairAutoRooms(UserSyncData);
                if (fixedRooms > 0) {
                    LOGGER.info("[building] syncData 修复自动房间槽 {} 个", fixedRooms);
                }
            } catch (Exception ignored) {
            }

            try {
                if (resetIfNeeded(UserSyncData)) {
                    LOGGER.info("[syncData] uid={} 周/月礼包商店已按周期重置", uid);
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 周/月礼包商店重置失败: {}", e.toString());
            }

            try {
                boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                boolean retroChanged = false;
                try {
                    retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                }
                if (calibrateMaxAp(UserSyncData) || friendFlagChanged || retroChanged) {
                    userDao.setUserData(uid, UserSyncData);
                }
            } catch (Exception e) {
                LOGGER.error("写入用户数据失败, UID: " + uid, e);
                return createErrorResponse(2, "数据存储失败");
            }

            // 登录自愈：双 UP 选调节点（老存档只有 gacha.normal.cnt，没有 gacha.double）
            try {
                int doubleRepaired = com.hypergryph.arknights.game.gacha.repairDoubleGachaState(UserSyncData);
                if (doubleRepaired > 0) {
                    LOGGER.info("[syncData] 选调节点自愈 " + doubleRepaired + " 个池");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 选调节点自愈失败: " + e.toString());
            }

            // 登录自愈：补标连带通关的剧情环境关 + 按条件表补解锁（第 11 章起卡关的老存档）
            try {
                int[] stageRepair = com.hypergryph.arknights.game.quest.repairStageProgress(UserSyncData);
                if (stageRepair[0] > 0 || stageRepair[1] > 0) {
                    LOGGER.info("[syncData] 关卡自愈：连带标记 " + stageRepair[0]
                            + " 张，条件解锁 " + stageRepair[1] + " 张");
                }
            } catch (Exception e) {
                LOGGER.warn("[syncData] 关卡自愈失败: " + e.toString());
            }

            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("deleted", new JSONObject(true));  // 空对象而非null
            playerDataDelta.put("modified", new JSONObject(true)); // 空对象而非null
            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            result.put("ts", ts);
            result.put("user", UserSyncData);
            LOGGER.info("用户数据同步成功, UID: " + uid);
            return result;
        }
        return new JSONObject();
    }

    private JSONObject createErrorResponse(int code, String message) {
        JSONObject result = new JSONObject(true);
        result.put("result", code);
        result.put("error", message);
        return result;
    }

    @PostMapping(
            value = {"/syncStatus"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SyncStatus(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /account/syncStatus");
        LOGGER.info("SyncS" + JsonBody);
        //String secret = ArknightsApplication.getSecretByIP(clientIp);
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        } else {
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            } else {
                Long uid = ((Account) Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account) Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
                    UserSyncData.getJSONObject("status").put("lastOnlineTs", (new Date()).getTime() / 1000L);
                    UserSyncData.getJSONObject("status").put("lastRefreshTs", ArknightsApplication.getTimestamp());
                    UserSyncData.getJSONObject("pushFlags").put("hasGifts", 0);
                    UserSyncData.getJSONObject("pushFlags").put("hasFriendRequest", 0);
                    // 邮件已经落 mail_instance 表：顺手清过期、按未领取附件算 hasGifts
                    long mailNow = (new Date()).getTime() / 1000L;
                    mailInstanceDao.deleteExpired(uid, mailNow);
                    if (mailInstanceDao.countUnreceived(uid, mailNow) > 0) {
                        UserSyncData.getJSONObject("pushFlags").put("hasGifts", 1);
                    }

                    JSONArray FriendRequest = JSONObject.parseObject(((Account) Accounts.get(0)).getFriend()).getJSONArray("request");
                    if (FriendRequest.size() != 0) {
                        UserSyncData.getJSONObject("pushFlags").put("hasFriendRequest", 1);
                    }

                    JSONObject modified = new JSONObject(true);

                    if (canCheckIn(UserSyncData.getJSONObject("status").getLong("lastCheckInTs"), ArknightsApplication.getTimestamp())) {
                        Long ts = ArknightsApplication.getTimestamp();
                        Long lastLogin = UserSyncData.getJSONObject("status").getLong("lastCheckInTs");
                        boolean canCheck = canCheckIn(lastLogin, ts);
                        if (canCheck) {
                            UserSyncData.getJSONObject("checkIn").put("canCheckIn", 1);
                            JSONObject checkIn = new JSONObject(true);
                            checkIn.put("canCheckIn", 1);
                            modified.put("checkIn", checkIn);
                        }
                    }
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    modified.put("status", UserSyncData.getJSONObject("status"));
                    modified.put("gacha", UserSyncData.getJSONObject("gacha"));
                    modified.put("inventory", UserSyncData.getJSONObject("inventory"));
                    modified.put("pushFlags", UserSyncData.getJSONObject("pushFlags"));
                    modified.put("consumable", UserSyncData.getJSONObject("consumable"));
                    modified.put("rlv2", UserSyncData.getJSONObject("rlv2"));
                    playerDataDelta.put("modified", modified);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    result.put("playerDataDelta", playerDataDelta);
                    JSONObject result_announcement = new JSONObject(true);
                    result.put("result", result_announcement);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/syncPushMessage"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SyncPushMessage(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /account/syncPushMessage");
        JSONObject result = new JSONObject();
        long now = ArknightsApplication.getTimestamp();
        result.put("now", now);
        result.put("next", now + 60);
        JSONObject modified = new JSONObject(true);
        // 客户端每 60s 轮询一次：把每日/每周重置放在这里，玩家不重登也能在 04:00 后拿到新任务
        try {
            java.util.List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts.size() == 1) {
                Account account = accounts.get(0);
                JSONObject userData = JSONObject.parseObject(account.getUser());
                boolean changed = com.hypergryph.arknights.core.function.MissionHelper
                        .resetPeriodicalMissions(userData);
                if (changed) {
                    userDao.setUserData(account.getUid(), userData);
                    modified.put("mission", userData.getJSONObject("mission"));
                    LOGGER.info("[syncPushMessage] 每日/每周任务已重置并推送");
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[syncPushMessage] 任务重置失败: " + e.toString());
        }
        JSONObject playerDataDelta = new JSONObject();
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject());
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }
}