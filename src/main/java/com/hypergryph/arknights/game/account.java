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
import static com.hypergryph.arknights.core.work.checkCanCheckIn.checkInDayIndex;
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
        // getInteger 返回包装类型 Integer，请求体缺 platform 字段时拆箱直接 NPE（500 无响应体）。
        // 用 getIntValue 兜底 0；版本号比较同样补 null 判断（见下方 sameVersion）。
        int platform = JsonBody.getIntValue("platform");
        String assetsVersion = JsonBody.getString("assetsVersion");
        String clientVersion = JsonBody.getString("clientVersion");
        LOGGER.info("[login] host={} isGlobal={} platform={} clientVersion={} resVersion={}",
                host, isGlobal, platform, clientVersion, assetsVersion);

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        JSONObject result = new JSONObject(true);
        if (checkAccount(secret)) {
            Long uid = ((Account) Accounts.get(0)).getUid();
            // clientVersion / assetsVersion 缺字段时原实现直接 .equals() NPE，
            // 统一走 sameVersion（null 视为不匹配 → 返回 2/4 提示更新，而不是 500）
            JSONObject versionCfg = ArknightsApplication.serverConfig.getJSONObject("version");
            if (!isGlobal) {
                if (!sameVersion(clientVersion, versionCfg.getJSONObject("Windows").getString("clientVersion"))) {
                    result.put("result", 2);
                    result.put("error", "客户端版本需要更新");
                    return result;
                } else if (platform == 2 && !sameVersion(assetsVersion, versionCfg.getJSONObject("Windows").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                } else if (platform == 1 && !sameVersion(assetsVersion, versionCfg.getJSONObject("Android").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                }
            } else {
                if (!sameVersion(clientVersion, versionCfg.getJSONObject("global_Android").getString("clientVersion"))) {
                    result.put("result", 2);
                    result.put("error", "客户端版本需要更新");
                    return result;
                } else if (platform == 2 && !sameVersion(assetsVersion, versionCfg.getJSONObject("global_Windows").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                } else if (platform == 1 && !sameVersion(assetsVersion, versionCfg.getJSONObject("global_Android").getString("resVersion"))) {
                    result.put("result", 4);
                    result.put("error", "资源需要更新");
                    return result;
                }
            }

            if (((Account) Accounts.get(0)).getUser().equals("{}")) {
                // 用「按当前时间归一」的模板生成，避免签到组/剿灭期次等时间快照过期
                JSONObject userData = ArknightsApplication.newUserDataFromTemplate();
                userDao.setUserData(uid, userData);
                LOGGER.info("[login] uid={} 新账号存档已按当前时间归一（签到组/剿灭/赛季/活动）", uid);
            }

            try {
                List<Account> fresh = userDao.queryAccountBySecret(secret);
                JSONObject loginUserData = JSONObject.parseObject(fresh.get(0).getUser());
                boolean loginChanged = false;
                if (resetIfNeeded(loginUserData)) {
                    loginChanged = true;
                    LOGGER.info("[login] uid={} 周/月礼包商店已按周期重置", uid);
                }
                // 2026-12-28：旧号登录时用默认用户文件补新活动（只加不删；新号模板已全 → total=0）
                try {
                    JSONObject mergeRep = activityTemplateSync.mergeFromDefault(loginUserData);
                    int added = mergeRep.getIntValue("total");
                    if (added > 0) {
                        loginChanged = true;
                        LOGGER.info("[login] uid={} 新活动自愈（来自默认用户文件）：activity+{} stages+{} missionGroups+{} missions+{} tshop+{}（详情 {}）",
                                uid, mergeRep.getIntValue("activity"), mergeRep.getIntValue("stages"),
                                mergeRep.getIntValue("missionGroups"), mergeRep.getIntValue("missions"),
                                mergeRep.getIntValue("tshop"), mergeRep.getJSONArray("details"));
                    }
                } catch (Exception me) {
                    LOGGER.warn("[login] 新活动自愈失败: {}", me.toString());
                }
                if (loginChanged) {
                    userDao.setUserData(uid, loginUserData);
                }
            } catch (Exception e) {
                LOGGER.warn("[login] 周/月礼包商店重置/新活动自愈失败: {}", e.toString());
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


    /** 版本号比较（null 安全，避免登录请求缺字段时 NPE） */
    private static boolean sameVersion(String actual, String expected) {
        return actual != null && actual.equals(expected);
    }

    /**
     * 每日「04:00 业务日」重置（原先全部挂在 {@code status.lastOnlineTs} 上）。
     *
     * <p>问题：{@code lastOnlineTs} 是「上次在线时间」，与「上次每日重置」语义不同——
     * 短时间内重登、或长时间挂机后重登，都会让演习券 / 碎石回体次数 / 开服链式登录 / 活动签到
     * 的重置时机错位（要么一天重置多次，要么跨天不重置）。
     *
     * <p>判定基准用**官服已有字段** {@code status.lastRefreshTs}（IL2CPP dump 的
     * {@code Torappu.PlayerStatus.lastRefreshTs}），不新增自造字段：
     * 本方法在 {@code syncData}/{@code syncStatus} 覆盖 {@code lastRefreshTs} <b>之前</b>调用，
     * 读到的仍是上一次刷新的时间；按 {@code Asia/Shanghai} 04:00 业务日
     * （{@link com.hypergryph.arknights.core.work.checkCanCheckIn#checkInDayIndex(long)}）比较，
     * 跨日才重置。
     *
     * <ul>
     *   <li>演习券恢复到 30 张、{@code buyApRemainTimes} 恢复到 10 次（保留高于上限的特权存档值）；</li>
     *   <li>开服链式登录 {@code openServer.chainLogin.nowIndex} 前进 / 三日复位；</li>
     *   <li>{@code openServer.checkIn} 与活动签到 {@code activity.refreshCheckInActivities}；</li>
     *   <li>V3 每日签到任务 {@link com.hypergryph.arknights.core.function.MissionHelper#dailyCheckInV3}。</li>
     * </ul>
     *
     * @return 是否发生了跨业务日重置
     */
    private static boolean applyDailyReset(JSONObject userData, long nowSec) {
        if (userData == null) {
            return false;
        }
        JSONObject status = userData.getJSONObject("status");
        if (status == null) {
            status = new JSONObject(true);
            userData.put("status", status);
        }
        // 官服真实字段 lastRefreshTs：调用点都在本方法之后才把它置为 now，所以这里读到的是上次刷新时间
        long last = status.getLongValue("lastRefreshTs");
        long resetBase = last;
        if (last <= 0) {
            // 老存档没有 lastRefreshTs：退回 lastOnlineTs 做基准
            long legacy = status.getLongValue("lastOnlineTs");
            resetBase = legacy;
            if (legacy > 0 && checkInDayIndex(nowSec) <= checkInDayIndex(legacy)) {
                return false;
            }
        } else if (checkInDayIndex(nowSec) <= checkInDayIndex(last)) {
            return false;
        }
        // 演习券恢复 30 张、碎石回体次数恢复 10 次（保留高于上限的特权存档值）
        if (status.getIntValue("practiceTicket") < 30) {
            status.put("practiceTicket", 30);
        }
        if (status.getIntValue("buyApRemainTimes") < 10) {
            status.put("buyApRemainTimes", 10);
        }
        JSONObject openServerNode = userData.getJSONObject("openServer");
        JSONObject chainLoginNode = openServerNode == null ? null : openServerNode.getJSONObject("chainLogin");
        if (chainLoginNode != null && chainLoginNode.getBooleanValue("isAvailable")) {
            // 原 getInteger 返回 Integer，缺失 nowIndex 时拆箱 NPE
            int index = chainLoginNode.getIntValue("nowIndex");
            JSONArray history = chainLoginNode.getJSONArray("history");
            if (history == null) {
                history = new JSONArray();
                chainLoginNode.put("history", history);
            }
            if (needAddIndex(resetBase, index, history)) {
                chainLoginNode.put("nowIndex", index + 1);
                history.add(1);
            } else if (history.isEmpty()) {
                history.add(1);
            }
            if (needResetIndex(resetBase)) {
                chainLoginNode.put("nowIndex", 0);
            }
        }
        JSONObject openServerCheckIn = openServerNode == null ? null : openServerNode.getJSONObject("checkIn");
        if (openServerCheckIn != null && openServerCheckIn.getBooleanValue("isAvailable")) {
            JSONArray history = openServerCheckIn.getJSONArray("history");
            if (history == null) {
                history = new JSONArray();
                openServerCheckIn.put("history", history);
            }
            boolean hasOne = false;
            for (int i = 0; i < history.size(); i++) {
                Integer v = history.getInteger(i);
                if (v != null && v == 1) {
                    hasOne = true;
                    break;
                }
            }
            if (!hasOne) {
                history.add(1);
            }
        }
        // 活动签到：history 里没有 1（未签到）就补一个 1
        try {
            com.hypergryph.arknights.game.activity.refreshCheckInActivities(userData);
        } catch (Exception e) {
            LOGGER.warn("[account] 活动签到补齐失败: " + e.toString());
        }
        try {
            if (com.hypergryph.arknights.core.function.MissionHelper.dailyCheckInV3(userData)) {
                LOGGER.info("[account] V3 每日签到任务已解锁");
            }
        } catch (Exception e) {
            LOGGER.warn("[account] V3 签到解锁失败: " + e.toString());
        }
        // 不再写额外标记字段：syncData / syncStatus 随后会把官服字段 lastRefreshTs 置为 now
        return true;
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
            if (accounts.size() != 1) {
                return createErrorResponse(2, "无法查询到此账户");
            }
            synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
                // 账号锁 + 锁内重读（syncData/syncStatus 并发会把自愈结果互相覆盖）
                accounts = userDao.queryAccountBySecret(secret);
                if (accounts.size() != 1) {
                    return createErrorResponse(2, "无法查询到此账户");
                }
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
                // 2026-12-20 特勤干员：旧存档已领 RL 战令 bp_level_1 但旧服务只落了 inventory 脏数据 → 补发 + 初始化
                try {
                    int soFixed = com.hypergryph.arknights.game.SpecialOperatorHelper
                            .backfillClaimedBattlePass(UserSyncData);
                    if (soFixed > 0) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 特勤干员补发/自愈 " + soFixed + " 项（bp_level_1 旧存档）");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 特勤干员补发失败: " + e.toString());
                }
                try {
                    int ticketFixed = com.hypergryph.arknights.core.work.processArray
                            .repairTicketPlacement(UserSyncData);
                    if (ticketFixed > 0) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 票券归位搬回 status " + ticketFixed + " 类");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 票券归位失败: " + e.toString());
                }
                try {
                    int rlFixed = com.hypergryph.arknights.game.reslock
                            .normalizeInventoryLock(UserSyncData);
                    if (rlFixed > 0) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] reslock.inventory 归一为整数 " + rlFixed + " 条");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] reslock.inventory 归一失败: " + e.toString());
                }
                try {
                    int stageFixed = com.hypergryph.arknights.core.work.processArray
                            .repairLegacyStageFields(UserSyncData);
                    if (stageFixed > 0) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 清理了 " + stageFixed + " 条关卡的 noCostCnt 非官方字段");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 清理关卡非官方字段失败: " + e.toString());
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
                        userDao.setUserData(uid, UserSyncData);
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
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 补了 " + equipFixed + " 个干员的默认基础模组（currentEquip）");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 修复默认基础模组失败: " + e.toString());
                }
                try {
                    // 模组解锁任务：补齐占位并校准目标值（不覆盖已有真实进度）
                    int missionFixed = com.hypergryph.arknights.game.charBuild.repairEquipMissions(UserSyncData);
                    if (missionFixed > 0) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 补齐/校准了 " + missionFixed + " 条模组任务记录");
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
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 修复了 " + skinFixed + " 个无效的默认皮肤（#1+ / 不存在的 #2）");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 修复默认皮肤失败: " + e.toString());
                }
                try {
                    // 2026-12-20：按 HIRE(人才办公室) 等级自愈公招位解锁（Lv2→slot2、Lv3→slot3；通关0-2→slot0/1）
                    if (gacha.autoUnlockRecruitSlots(UserSyncData)) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 已按 HIRE 等级自动解锁公招位");
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 自动解锁公招位失败: " + e.toString());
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
                        userDao.setUserData(uid, UserSyncData);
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
                        userDao.setUserData(uid, UserSyncData);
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
                        userDao.setUserData(uid, UserSyncData);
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
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] 已补齐 rlv2（集成战略）节点");
                    }
                    // 历史坏数据自愈：rlv2.outer.*.record.bandCnt 旧结构 {band:int} → {band:{ending:int}}（客户端强类型）
                    if (com.hypergryph.arknights.game.rlv2.repairOuterRecords(UserSyncData)) {
                        userDao.setUserData(uid, UserSyncData);
                        LOGGER.info("[syncData] rlv2.outer.record 字段类型已修正（bandCnt 嵌套结构）");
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
                        userDao.setUserData(uid, UserSyncData);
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
                    // 老存档可能没有 lastCheckInTs：按「从未签到」处理，判定用 0 而不是 null
                    lastCKTs = 0L;
                    UserSyncData.getJSONObject("status").put("lastCheckInTs", 0L);
                }
                // ── 跨月签到组 / 每日信用结算 / ACT9D0+tshop 补齐 / 过期消耗品清理 ──
                try {
                    boolean ckChanged = syncMonthlyCheckInGroup(UserSyncData, ts);
                    boolean creditChanged = applyDailySocialCreditReset(UserSyncData, ts);
                    boolean actChanged = repairActiveAct9D0AndTshop(UserSyncData, ts);
                    boolean consumableChanged = cleanupExpiredConsumables(UserSyncData, ts);
                    boolean towerChanged = com.hypergryph.arknights.game.tower
                            .syncSeason(UserSyncData, ts);
                    // 记录修复区块/足迹节点自愈（按 retro_table 补 block{locked:1,open:1} 与 trail）
                    int retroBlockFixed = com.hypergryph.arknights.game.retro.syncRetroBlocks(UserSyncData);
                    // 全活动「第一关」解锁自愈：补 dungeon.stages[活动第一关]（retro 区块解锁后进入剧情提示未解锁）
                    int activityFirstStageFixed = com.hypergryph.arknights.game.activityFirstStages
                            .repair(UserSyncData);
                    // 卫戍协议终端主题：只按 inventory 补发主题（inv 有 ac_n_iron 才进 skins；不自动送），skinSelect 归一
                    int autochessSkinFixed = com.hypergryph.arknights.game.autoChessPerm
                            .syncAutochessSkins(UserSyncData);
                    // 异格任务状态自愈（0 UNCOMPLETE → 1 FULLFILLED，条件达成后客户端才出现「领取」）
                    int spCharMissionFixed = com.hypergryph.arknights.game.charBuild
                            .syncSpCharMissionStates(UserSyncData);
                    if (ckChanged || creditChanged || actChanged || consumableChanged || towerChanged
                            || retroBlockFixed > 0 || activityFirstStageFixed > 0
                            || autochessSkinFixed > 0 || spCharMissionFixed > 0) {
                        LOGGER.info("[syncData] uid={} 自愈：签到组={} 信用结算={} ACT9D0/tshop={} 过期消耗品={} 保全赛季={} 记录修复区块={} 活动第一关={} 卫戍皮肤={} 异格任务={}",
                                uid, ckChanged, creditChanged, actChanged, consumableChanged, towerChanged,
                                retroBlockFixed, activityFirstStageFixed, autochessSkinFixed, spCharMissionFixed);
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 签到/信用/活动/消耗品自愈失败: " + e.toString());
                }
                // 老存档缺节点时链式解引用会空指针（audit-d）
                com.hypergryph.arknights.game.autoChessPerm
                        .ensurePath(UserSyncData, "autochessPerm", "seasons", "act3autochess");
                String ACPVer = UserSyncData.getJSONObject("autochessPerm").getJSONObject("seasons").getJSONObject("act3autochess").getString("versionId");
                if (ACPVer.equals("V3_1")) {
                    try {
                        UserSyncData.getJSONObject("autochessPerm").getJSONObject("seasons").getJSONObject("act3autochess").put("versionId", "V3_1_1");
                        UserSyncData.getJSONObject("autochessPerm").put("latestVersion", "V3_1_1");
                    } catch (Exception e) {
                        LOGGER.warn("[syncData] 卫戍协议版本更新失败: " + e.toString());
                    }
                }
                // ── 每日重置与「每日签到」彻底解耦 ──
                // 演习券 / 碎石回体 / 开服链式登录 / 活动签到 / V3 签到任务：
                //   统一由 applyDailyReset 用官服 status.lastRefreshTs（Asia/Shanghai 04:00 业务日）驱动；
                // 每日签到 canCheckIn：只认 status.lastCheckInTs（原先误用 lastOnlineTs，重登即重复重置）。
                try {
                    if (applyDailyReset(UserSyncData, ts)) {
                        LOGGER.info("[syncData] uid={} 已跨 04:00 业务日：演习券/碎石/活动签到/链式登录已重置", uid);
                    }
                } catch (Exception e) {
                    LOGGER.warn("[syncData] 跨日重置失败: " + e.toString());
                }
                if (canCheckIn(lastCKTs, ts)) {
                    UserSyncData.getJSONObject("checkIn").put("canCheckIn", 1);
                }
                // 签到组已由 syncMonthlyCheckInGroup 按 checkin_table 真实时间窗
                // （signStartTime/signEndTime）切换过，这里只做幂等兜底，不再按组 ID 尾部数字硬推。
                String activeGroup = com.hypergryph.arknights.core.work.checkNeedChangeGroup
                        .resolveActiveGroup(ts);
                if (activeGroup != null && !activeGroup.isEmpty()) {
                    UserSyncData.getJSONObject("checkIn").put("checkInGroupId", activeGroup);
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

                try {
                    if (com.hypergryph.arknights.game.crisisV2.ensureUserCrisisV2(UserSyncData)) {
                        LOGGER.info("[crisisV2] syncData uid={} 已自愈危机合约 V2 赛季结构", uid);
                    }
                    if (migrateLegacyCrisisV2Snapshots(UserSyncData)) {
                        LOGGER.info("[crisisV2] syncData uid={} 已迁移历史常驻图快照至内部节点", uid);
                    }
                } catch (Exception e) {
                    LOGGER.warn("[crisisV2] syncData 自愈失败: {}", e.toString());
                }

                try {
                    if (com.hypergryph.arknights.game.recalRune.ensureUserRecalRune(UserSyncData)) {
                        LOGGER.info("[recalRune] syncData uid={} 已自愈全息作战矩阵结构", uid);
                    }
                } catch (Exception e) {
                    LOGGER.warn("[recalRune] syncData 自愈失败: {}", e.toString());
                }

                try {
                    if (com.hypergryph.arknights.core.function.MedalHelper.syncOnLogin(UserSyncData)) {
                        LOGGER.info("[MedalHelper] syncData uid={} 已回溯同步蚀刻章进度", uid);
                    }
                } catch (Exception e) {
                    LOGGER.warn("[MedalHelper] syncData 回溯同步失败: {}", e.toString());
                }

                // 自愈 status.uid 为字符串，避免早期绑定昵称写入数值类型
                JSONObject stNodeForUid = UserSyncData.getJSONObject("status");
                if (stNodeForUid != null) {
                    Object curUidObj = stNodeForUid.get("uid");
                    String uidStr = String.valueOf(uid);
                    if (!(curUidObj instanceof String) || ((String) curUidObj).isEmpty()) {
                        stNodeForUid.put("uid", uidStr);
                    }
                }

                try {
                    boolean friendFlagChanged = calibrateFriendRequestFlag(UserSyncData, uid);
                    boolean retroChanged = false;
                    try {
                        retroChanged = com.hypergryph.arknights.game.retro.syncRetroWeekly(UserSyncData);
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[account] retro 周补给同步失败: {}", e.toString());
                    }
                    userDao.setUserData(uid, UserSyncData);
                } catch (Exception e) {
                    LOGGER.error("写入用户数据失败, UID: " + uid, e);
                    return createErrorResponse(2, "数据存储失败");
                }

                // 出站副本剥离内部持久化键，确保落库保留而客户端不接收未知顶层键
                JSONObject outboundUser = new JSONObject(true);
                outboundUser.putAll(UserSyncData);
                outboundUser.remove("_medalMeta");
                outboundUser.remove("_crisisV2Snapshots");
                // 生息演算引擎私有计数节点（sandboxPermMeta.bossKillsByDiff 等）：仅服务端持久化用，官方无此顶层键 → 不下发
                outboundUser.remove("sandboxPermMeta");

                JSONObject result = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                playerDataDelta.put("deleted", new JSONObject(true));  // 空对象而非null
                playerDataDelta.put("modified", new JSONObject(true)); // 空对象而非null
                result.put("playerDataDelta", playerDataDelta);
                result.put("result", 0);
                result.put("ts", ts);
                result.put("user", outboundUser);
                LOGGER.info("用户数据同步成功, UID: " + uid);
                return result;
            }
        }
        return new JSONObject();
    }

    // ───────────────────── 登录/轮询自愈方法组 ─────────────────────

    /** 官服 gamedata_const.creditLimit（信用点自然上限 300） */
    private static volatile Integer CREDIT_LIMIT_CACHE = null;

    private static int creditLimit() {
        if (CREDIT_LIMIT_CACHE != null) {
            return CREDIT_LIMIT_CACHE;
        }
        int limit = 300;
        try {
            String raw = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                    System.getProperty("user.dir") + "/data/excel/gamedata_const.json")),
                    java.nio.charset.StandardCharsets.UTF_8);
            JSONObject gc = JSONObject.parseObject(raw);
            if (gc != null && gc.getIntValue("creditLimit") > 0) {
                limit = gc.getIntValue("creditLimit");
            }
        } catch (Exception e) {
            LOGGER.warn("[account] 读取 gamedata_const.creditLimit 失败，用默认 300: {}", e.toString());
        }
        CREDIT_LIMIT_CACHE = limit;
        return limit;
    }

    /** activity_table.basicInfo 缓存（活动类型/时间窗） */
    private static volatile JSONObject ACT_BASIC_INFO_CACHE = null;
    private static volatile long ACT_BASIC_INFO_TS = -1L;

    private static JSONObject actBasicInfo() {
        long ts = ArknightsApplication.lastReloadTs;
        if (ACT_BASIC_INFO_CACHE != null && ACT_BASIC_INFO_TS == ts) {
            return ACT_BASIC_INFO_CACHE;
        }
        synchronized (account.class) {
            if (ACT_BASIC_INFO_CACHE != null && ACT_BASIC_INFO_TS == ts) {
                return ACT_BASIC_INFO_CACHE;
            }
            JSONObject basic = new JSONObject(true);
            try {
                String raw = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                        System.getProperty("user.dir") + "/data/excel/activity_table.json")),
                        java.nio.charset.StandardCharsets.UTF_8);
                JSONObject table = JSONObject.parseObject(raw);
                JSONObject b = table == null ? null : table.getJSONObject("basicInfo");
                if (b != null) {
                    basic = b;
                }
            } catch (Exception e) {
                LOGGER.warn("[account] 读取 activity_table.basicInfo 失败: {}", e.toString());
            }
            ACT_BASIC_INFO_CACHE = basic;
            ACT_BASIC_INFO_TS = ts;
            return basic;
        }
    }

    /**
     * 每月签到组按 {@code checkin_table.json} 的真实时间窗
     * （{@code signStartTime}/{@code signEndTime}）切换。
     * <ul>
     *   <li>跨入新的签到组：写回新 groupId、{@code checkInRewardIndex=0}、
     *       {@code checkInHistory=[]}（新月重新从第 1 天签）；</li>
     *   <li>同一组但历史比本月已过的 04:00 业务日还长（老存档跨月没切组攒下来的假记录）：
     *       截断到至多 {@link com.hypergryph.arknights.core.work.checkNeedChangeGroup#daysElapsedInMonth(long)}
     *       条，并把 rewardIndex 收敛到 history.size()。</li>
     * </ul>
     *
     * @return 是否发生变更
     */
    private static boolean syncMonthlyCheckInGroup(JSONObject userData, long nowSec) {
        if (userData == null) {
            return false;
        }
        JSONObject checkIn = userData.getJSONObject("checkIn");
        if (checkIn == null) {
            checkIn = new JSONObject(true);
            userData.put("checkIn", checkIn);
        }
        String activeGroup = com.hypergryph.arknights.core.work.checkNeedChangeGroup
                .resolveActiveGroup(nowSec);
        if (activeGroup == null || activeGroup.isEmpty()) {
            return false;
        }
        boolean changed = false;
        String current = checkIn.getString("checkInGroupId");
        if (!activeGroup.equals(current)) {
            checkIn.put("checkInGroupId", activeGroup);
            checkIn.put("checkInRewardIndex", 0);
            checkIn.put("checkInHistory", new JSONArray());
            changed = true;
            LOGGER.info("[account] 签到组跨月切换：{} → {}（now={}）", current, activeGroup, nowSec);
        } else {
            int maxDays = com.hypergryph.arknights.core.work.checkNeedChangeGroup
                    .daysElapsedInMonth(nowSec);
            JSONArray history = checkIn.getJSONArray("checkInHistory");
            if (history != null && history.size() > maxDays) {
                JSONArray trimmed = new JSONArray();
                for (int i = 0; i < maxDays; i++) {
                    trimmed.add(history.get(i));
                }
                checkIn.put("checkInHistory", trimmed);
                changed = true;
                LOGGER.info("[account] 签到历史越界截断：{} → {}（本月已过 {} 天 04:00）",
                        history.size(), maxDays, maxDays);
                history = trimmed;
            }
            int idx = checkIn.getIntValue("checkInRewardIndex");
            int size = history == null ? 0 : history.size();
            if (idx > size) {
                checkIn.put("checkInRewardIndex", size);
                changed = true;
            }
        }
        return changed;
    }

    /** 宿舍总氛围 → 昨日信用点（官服口径：每间 min(50, 10 + round(min(5000, comfort) * 40 / 5000))） */
    private static int dormComfortCredit(JSONObject userData) {
        JSONObject building = userData == null ? null : userData.getJSONObject("building");
        JSONObject rooms = building == null ? null : building.getJSONObject("rooms");
        JSONObject dorms = rooms == null ? null : rooms.getJSONObject("DORMITORY");
        if (dorms == null) {
            return 0;
        }
        int total = 0;
        for (String slot : dorms.keySet()) {
            JSONObject room = dorms.getJSONObject(slot);
            if (room == null) {
                continue;
            }
            int comfort = room.getIntValue("comfort");
            if (comfort <= 0) {
                continue;
            }
            int capped = Math.min(5000, comfort);
            int per = (int) (10 + Math.round(capped * 40.0 / 5000.0));
            total += Math.min(50, per);
        }
        return total;
    }

    /** 已挂助战槽位 → 昨日信用点（每槽 +20，合计上限 60；与存档值取高，封顶 90） */
    private static int assistCredit(JSONObject userData) {
        JSONObject social = userData == null ? null : userData.getJSONObject("social");
        JSONArray list = social == null ? null : social.getJSONArray("assistCharList");
        int slots = 0;
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) != null) {
                    slots++;
                }
            }
        }
        return Math.min(60, slots * 20);
    }

    /**
     * 每 04:00 业务日跨日时结算 {@code social.yesterdayReward}：
     * <ol>
     *   <li>{@code status.socialPoint} 超过 {@code creditLimit}（官服 300）时衰减回上限；</li>
     *   <li>{@code comfortAmount} = 已建宿舍氛围累加（4 间满氛围 5000 = 200，官服存档实测
     *       2 间 comfort=750 宿舍 → 16+16=32）；</li>
     *   <li>{@code assistAmount} = 助战槽位 ×20（上限 60），与存档值取高、封顶 90；</li>
     *   <li>置 {@code canReceive=1}，客户端主界面即可领昨日信用。</li>
     * </ol>
     * 用 {@code status.lastRefreshTs}（官服已有字段）判断是否已经跨过 04:00，避免同一天反复重置
     * 变成无限信用。本方法由 syncData / syncStatus 调用，读取的是写入前的老 lastRefreshTs。
     *
     * @return 是否发生变更
     */
    private static boolean applyDailySocialCreditReset(JSONObject userData, long nowSec) {
        if (userData == null) {
            return false;
        }
        JSONObject status = userData.getJSONObject("status");
        JSONObject social = userData.getJSONObject("social");
        if (status == null || social == null) {
            return false;
        }
        long lastRefresh = status.getLongValue("lastRefreshTs");
        if (lastRefresh > 0
                && com.hypergryph.arknights.core.work.checkNeedChangeGroup
                .businessDate(lastRefresh).equals(
                        com.hypergryph.arknights.core.work.checkNeedChangeGroup.businessDate(nowSec))) {
            return false;
        }
        boolean changed = false;
        JSONObject yesterday = social.getJSONObject("yesterdayReward");
        if (yesterday == null) {
            yesterday = new JSONObject(true);
            yesterday.put("canReceive", 0);
            yesterday.put("assistAmount", 0);
            yesterday.put("comfortAmount", 0);
            yesterday.put("first", 0);
            social.put("yesterdayReward", yesterday);
            changed = true;
        }
        int comfort = dormComfortCredit(userData);
        int prevComfort = yesterday.getIntValue("comfortAmount");
        if (comfort != prevComfort) {
            yesterday.put("comfortAmount", comfort);
            changed = true;
        }
        int assist = Math.min(90, Math.max(yesterday.getIntValue("assistAmount"),
                assistCredit(userData)));
        if (assist != yesterday.getIntValue("assistAmount")) {
            yesterday.put("assistAmount", assist);
            changed = true;
        }
        if (yesterday.getIntValue("canReceive") != 1) {
            yesterday.put("canReceive", 1);
            changed = true;
        }
        int limit = creditLimit();
        if (status.getIntValue("socialPoint") > limit) {
            LOGGER.info("[account] 信用点超上限衰减：{} → {}", status.getIntValue("socialPoint"), limit);
            status.put("socialPoint", limit);
            changed = true;
        }
        if (changed) {
            LOGGER.info("[account] 昨日信用结算：comfort={} assist={} canReceive=1（跨 04:00 业务日）",
                    comfort, assist);
        }
        return changed;
    }

    /**
     * 给老存档补齐未结束的 TYPE_ACT9D0 活动与对应 {@code tshop.shop_<actId>} 节点。
     * 活动节点形状照官服存档：{@code activity.TYPE_ACT9D0.<actId> = {coin, favorList, news}}；
     * 模板商店节点形状：{@code tshop.shop_<actId> = {coin, info, progressInfo}}。
     * 覆盖 2026-12 的 {@code act56side} 与 2026-12-16 开启的复刻 {@code act47sre}。
     *
     * @return 是否发生变更
     */
    public static boolean repairActiveAct9D0AndTshop(JSONObject userData, long nowSec) {
        if (userData == null) {
            return false;
        }
        JSONObject basic = actBasicInfo();
        if (basic == null || basic.isEmpty()) {
            return false;
        }
        JSONObject activity = userData.getJSONObject("activity");
        if (activity == null) {
            activity = new JSONObject(true);
            userData.put("activity", activity);
        }
        JSONObject actGroup = activity.getJSONObject("TYPE_ACT9D0");
        if (actGroup == null) {
            actGroup = new JSONObject(true);
            activity.put("TYPE_ACT9D0", actGroup);
        }
        JSONObject tshop = userData.getJSONObject("tshop");
        if (tshop == null) {
            tshop = new JSONObject(true);
            userData.put("tshop", tshop);
        }
        boolean changed = false;
        for (String actId : basic.keySet()) {
            JSONObject info = basic.getJSONObject(actId);
            if (info == null || !"TYPE_ACT9D0".equals(info.getString("type"))) {
                continue;
            }
            long endTs = info.getLongValue("endTime");
            if (endTs > 0 && nowSec > endTs) {
                continue; // 已结束的不补
            }
            if (actGroup.getJSONObject(actId) == null) {
                JSONObject st = new JSONObject(true);
                st.put("coin", 0);
                st.put("favorList", new JSONArray());
                st.put("news", new JSONObject(true));
                actGroup.put(actId, st);
                changed = true;
                LOGGER.info("[account] 补齐活动节点 TYPE_ACT9D0.{}", actId);
            }
            String shopId = "shop_" + actId;
            if (tshop.getJSONObject(shopId) == null) {
                JSONObject shop = new JSONObject(true);
                shop.put("coin", 0);
                shop.put("info", new JSONArray());
                shop.put("progressInfo", new JSONObject(true));
                tshop.put(shopId, shop);
                changed = true;
                LOGGER.info("[account] 补齐模板商店节点 tshop.{}", shopId);
            }
        }
        return changed;
    }

    /**
     * 清理 {@code userData.consumable} 里
     * {@code ts > 0 && now >= ts}（到期限时消耗品）或 {@code count <= 0}（耗尽实例）的槽位。
     * consumable 形状是 {@code {itemId: {slotId: {ts, count}}}}（官方是槽位对象，不是整数计数）。
     *
     * @return 清理掉的槽位数
     */
    private static boolean cleanupExpiredConsumables(JSONObject userData, long nowSec) {
        if (userData == null) {
            return false;
        }
        JSONObject consumable = userData.getJSONObject("consumable");
        if (consumable == null) {
            return false;
        }
        int removed = 0;
        for (String itemId : new ArrayList<>(consumable.keySet())) {
            JSONObject bucket = consumable.getJSONObject(itemId);
            if (bucket == null) {
                continue;
            }
            for (String slot : new ArrayList<>(bucket.keySet())) {
                JSONObject entry = bucket.getJSONObject(slot);
                if (entry == null) {
                    continue;
                }
                long ts = entry.getLongValue("ts");
                int count = entry.getIntValue("count");
                if ((ts > 0 && nowSec >= ts) || count <= 0) {
                    bucket.remove(slot);
                    removed++;
                }
            }
            if (bucket.isEmpty()) {
                consumable.remove(itemId);
            }
        }
        if (removed > 0) {
            LOGGER.info("[account] 清理过期/耗尽消耗品槽位 {} 个", removed);
        }
        return removed > 0;
    }

    /**
     * 将历史存档中挂载在 crisisV2.seasons.<sid>.permanent.snapshot 的快照迁入顶层 _crisisV2Snapshots，
     * 避免未知字段污染常驻图节点导致客户端反序列化异常。
     */
    private static boolean migrateLegacyCrisisV2Snapshots(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        JSONObject crisisV2 = userData.getJSONObject("crisisV2");
        JSONObject seasons = crisisV2 == null ? null : crisisV2.getJSONObject("seasons");
        if (seasons == null || seasons.isEmpty()) {
            return false;
        }
        boolean migrated = false;
        for (String sid : new ArrayList<>(seasons.keySet())) {
            JSONObject sn = seasons.getJSONObject(sid);
            JSONObject pMap = sn == null ? null : sn.getJSONObject("permanent");
            if (pMap != null && pMap.containsKey("snapshot")) {
                Object legacySnap = pMap.remove("snapshot");
                if (legacySnap instanceof JSONObject) {
                    JSONObject snaps = userData.getJSONObject("_crisisV2Snapshots");
                    if (snaps == null) {
                        snaps = new JSONObject(true);
                        userData.put("_crisisV2Snapshots", snaps);
                    }
                    if (!snaps.containsKey(sid)) {
                        snaps.put(sid, legacySnap);
                    }
                }
                migrated = true;
            }
        }
        return migrated;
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
                return createErrorResponse(2, "无法查询到此账户");
            }
            synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
                // 账号锁 + 锁内重读（syncData/syncStatus 并发会把自愈结果互相覆盖）
                Accounts = userDao.queryAccountBySecret(secret);
                if (Accounts.size() != 1) {
                    return createErrorResponse(2, "无法查询到此账户");
                }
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
                        // 每 60s 轮询也会跨 04:00 / 跨月，签到组与信用点结算放这里一起自愈
                        boolean ckGroupChanged = false;
                        try {
                            long syncNow = ArknightsApplication.getTimestamp();
                            ckGroupChanged = syncMonthlyCheckInGroup(UserSyncData, syncNow);
                            boolean creditChanged = applyDailySocialCreditReset(UserSyncData, syncNow);
                            boolean actChanged = repairActiveAct9D0AndTshop(UserSyncData, syncNow);
                            boolean consumableChanged = cleanupExpiredConsumables(UserSyncData, syncNow);
                            boolean towerChanged = com.hypergryph.arknights.game.tower
                                    .syncSeason(UserSyncData, syncNow);
                            // 每日重置（04:00 业务日 / 官服 lastRefreshTs 口径）在 60s 轮询里也生效
                            boolean dailyReset = applyDailyReset(UserSyncData, syncNow);
                            // 记录修复区块/足迹节点自愈（幂等）
                            int retroBlockFixed = com.hypergryph.arknights.game.retro.syncRetroBlocks(UserSyncData);
                            // 全活动第一关解锁自愈（幂等；60s 轮询也补，无需等重新登录）
                            int activityFirstStageFixed = com.hypergryph.arknights.game.activityFirstStages
                                    .repair(UserSyncData);
                            // 卫戍协议终端主题自愈（只按 inventory 补发；已有主题保留；幂等）
                            int autochessSkinFixed = com.hypergryph.arknights.game.autoChessPerm
                                    .syncAutochessSkins(UserSyncData);
                            if (ckGroupChanged || creditChanged || actChanged || consumableChanged
                                    || towerChanged || dailyReset || retroBlockFixed > 0
                                    || activityFirstStageFixed > 0 || autochessSkinFixed > 0) {
                                LOGGER.info("[syncStatus] uid={} 自愈：签到组={} 信用结算={} ACT9D0/tshop={} 过期消耗品={} 保全赛季={} 每日重置={} 记录修复区块={} 活动第一关={} 卫戍皮肤={}",
                                        uid, ckGroupChanged, creditChanged, actChanged, consumableChanged,
                                        towerChanged, dailyReset, retroBlockFixed, activityFirstStageFixed,
                                        autochessSkinFixed);
                            }
                        } catch (Exception e) {
                            LOGGER.warn("[syncStatus] 签到/信用/活动/消耗品自愈失败: " + e.toString());
                        }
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

                        // 只认「收到的申请」（direction==1）；原来按 request.size()!=0 会把自己发出的申请也算成红点
                        // （「发送方幽灵红点」修复）
                        if (com.hypergryph.arknights.game.social.hasIncomingFriendRequestOf(uid)) {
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
                        if (ckGroupChanged) {
                            JSONObject ck = modified.getJSONObject("checkIn");
                            if (ck == null) {
                                ck = new JSONObject(true);
                                modified.put("checkIn", ck);
                            }
                            ck.put("checkInGroupId", UserSyncData.getJSONObject("checkIn").getString("checkInGroupId"));
                            ck.put("checkInHistory", UserSyncData.getJSONObject("checkIn").getJSONArray("checkInHistory"));
                            ck.put("checkInRewardIndex", UserSyncData.getJSONObject("checkIn").getIntValue("checkInRewardIndex"));
                        }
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
            if (accounts.size() != 1) {
                return createErrorResponse(2, "无法查询到此账户");
            }
            synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
                // 账号锁 + 锁内重读（syncData/syncStatus 并发会把自愈结果互相覆盖）
                accounts = userDao.queryAccountBySecret(secret);
                if (accounts.size() != 1) {
                    return createErrorResponse(2, "无法查询到此账户");
                }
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