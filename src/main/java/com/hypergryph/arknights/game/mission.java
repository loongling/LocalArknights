package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.function.MissionHelper;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mission")
public class mission {
    public mission() {
    }

    /**
     * 2026-12-20 特勤周常（SPECIAL_OPERATOR_WEEKLY）奖励是 SO_CHAR_EXP（so_char_exp_1）：
     * 官服 confirmMission 不回 inventory，而是加到对应主题特勤干员（rogue_5→电弧 / rogue_6→机械师）的
     * troop.chars[instId].exp/level（expMap 每级消耗，50 级封顶 0），并把 missionGroups.soWeekTask_g_N 置 1。
     * MissionHelper.grantRewards 走通用入账会误加到 inventory，这里在发奖后扣回并转特勤经验。
     */
    private static int sumSOCharExp(JSONArray items) {
        int exp = 0;
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                JSONObject it = items.getJSONObject(i);
                if (it != null && "SO_CHAR_EXP".equalsIgnoreCase(it.getString("type"))) {
                    exp += it.getIntValue("count");
                }
            }
        }
        return exp;
    }

    private static void applySOExpRewards(JSONObject userData, String missionId, JSONArray items,
                                          List<JSONObject> soInfos) {
        int exp = sumSOCharExp(items);
        if (exp <= 0) {
            return;
        }
        JSONObject info = SpecialOperatorHelper.applyMissionSOExp(userData, missionId, exp);
        if (info != null) {
            soInfos.add(info);
            ArknightsApplication.LOGGER.info("[mission] {} 特勤经验 +{} → {} instId={} exp={} level={}",
                    missionId, exp, info.getString("charId"), info.getString("instId"),
                    info.getIntValue("exp"), info.getIntValue("level"));
        }
    }

    private static void mergeSOExpTroopDelta(JSONObject modified, List<JSONObject> soInfos) {
        if (modified == null || soInfos == null || soInfos.isEmpty()) {
            return;
        }
        JSONObject troop = modified.getJSONObject("troop");
        if (troop == null) {
            troop = new JSONObject(true);
            modified.put("troop", troop);
        }
        JSONObject chars = troop.getJSONObject("chars");
        if (chars == null) {
            chars = new JSONObject(true);
            troop.put("chars", chars);
        }
        for (JSONObject info : soInfos) {
            JSONObject ch = new JSONObject(true);
            ch.put("exp", info.getIntValue("exp"));
            ch.put("level", info.getIntValue("level"));
            chars.put(info.getString("instId"), ch);
        }
    }

    @PostMapping(value = {"/**"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject missionFallback(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject JsonBody,
                                      HttpServletRequest request) {
        ArknightsApplication.LOGGER.warn("[mission][未实现] {} body={}", request.getRequestURI(), JsonBody);
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("items", new com.alibaba.fastjson.JSONArray());
        JSONObject modified = new JSONObject(true);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }
    @PostMapping(
            value = {"/confirmMission"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject confirmMission(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String missionId = JsonBody.getString("missionId");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /mission/confirmMission " + missionId);

        JSONObject result = new JSONObject(true);

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }

        Long uid = ((Account) Accounts.get(0)).getUid();
        if (((Account) Accounts.get(0)).getBan() == 1L) {
            response.setStatus(500);
            JSONObject err = new JSONObject(true);
            err.put("statusCode", 403);
            err.put("error", "Bad Request");
            err.put("message", "error");
            return err;
        }

        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : ((Account) Accounts.get(0));
            JSONObject UserSyncData = JSONObject.parseObject(latestAccount.getUser());
            // 每日/每周任务到期先重置（避免客户端停在旧任务上）
            if (com.hypergryph.arknights.core.function.MissionHelper.resetPeriodicalMissions(UserSyncData)) {
                userDao.setUserData(uid, UserSyncData);
            }

            if (MissionHelper.entry(missionId) == null) {
                result.put("result", 1);
                result.put("error", "unknown mission: " + missionId);
                return result;
            }

            JSONArray items = MissionHelper.grantRewards(UserSyncData, missionId);
            MissionHelper.setClaimed(UserSyncData, missionId);
            List<JSONObject> soInfos = new ArrayList<>();
            applySOExpRewards(UserSyncData, missionId, items, soInfos);

            // 领任务只累积点数；点数额度奖励由玩家在界面上逐档领取（/mission/exchangeMissionRewards），
            // 这里不再自动发放 —— 否则一次完成任务就把整条阶梯标记成「已领取」。
            String missionType = MissionHelper.typeOf(missionId);
            MissionHelper.addPoint(UserSyncData, missionId);
            ArknightsApplication.LOGGER.info("[mission] confirm {} type={} 点数已累积（不自动发阶梯）", missionId, missionType);

            String next = MissionHelper.nextMissionId(UserSyncData, missionId);
            if (next != null) {
                MissionHelper.setInProgress(UserSyncData, next);
                MissionHelper.refreshMission(UserSyncData, next);
            }

            JSONObject claimedEntry = MissionHelper.entry(missionId);
            if (claimedEntry != null && claimedEntry.getBooleanValue("haveSubMissionToUnlock")) {
                MissionHelper.syncSubMissions(UserSyncData);
            }

            // 多分支链：沿反向依赖图把后继任务/支线组一并解锁，再做一次全量刷新
            MissionHelper.advanceAfterClaim(UserSyncData, missionId);
            MissionHelper.refreshActiveMissions(UserSyncData);
            MissionHelper.refreshGuideV3(UserSyncData);

            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            modified.put("mission", UserSyncData.getJSONObject("mission"));
            putExtraNodes(modified, UserSyncData);
            modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            modified.put("status", UserSyncData.getJSONObject("status"));
            mergeSOExpTroopDelta(modified, soInfos);
            if (UserSyncData.getJSONObject("openServerV3") != null) {
                modified.put("openServerV3", UserSyncData.getJSONObject("openServerV3"));
            }

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[MissionHelper] confirm " + missionId + " → next=" + next + " items=" + items.toJSONString());
            return result;
        }
    }


    @PostMapping(
            value = {"/confirmMissionGroup"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject confirmMissionGroup(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody JSONObject JsonBody,
                                          HttpServletResponse response, HttpServletRequest request) {
        // 官服抓包（parsed_live/003_15、parsed_official1829/003_15）请求体字段是 missionGroupId，
        // 老前端/自研前端用过 groupId，两者都接受（audit-d）
        String groupId = null;
        if (JsonBody != null) {
            groupId = JsonBody.getString("missionGroupId");
            if (groupId == null || groupId.isEmpty()) {
                groupId = JsonBody.getString("groupId");
            }
        }
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /mission/confirmMissionGroup " + groupId);
        JSONObject result = new JSONObject(true);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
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
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject UserSyncData = JSONObject.parseObject(latestAccount.getUser());
            if (groupId == null || MissionHelper.groupNode(groupId) == null) {
                result.put("result", 1);
                result.put("error", "未知任务组: " + groupId);
                return result;
            }
            if (MissionHelper.groupClaimState(UserSyncData, groupId) != 0) {
                result.put("result", 1);
                result.put("error", "该阶段奖励已领取");
                return result;
            }
            if (!MissionHelper.isGroupComplete(UserSyncData, groupId)) {
                result.put("result", 1);
                result.put("error", "阶段任务未全部完成");
                return result;
            }
            JSONArray items = MissionHelper.grantGroupRewards(UserSyncData, groupId);
            MissionHelper.markGroupClaimed(UserSyncData, groupId);
            // 领完阶段大奖后解锁下一阶段见习组
            MissionHelper.refreshActiveMissions(UserSyncData);
            MissionHelper.refreshGuideV3(UserSyncData);
            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            modified.put("mission", UserSyncData.getJSONObject("mission"));
            putExtraNodes(modified, UserSyncData);
            modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            modified.put("status", UserSyncData.getJSONObject("status"));
            if (UserSyncData.getJSONObject("openServerV3") != null) {
                modified.put("openServerV3", UserSyncData.getJSONObject("openServerV3"));
            }
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("result", 0);
            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[mission] 阶段组 {} 领奖 items={}", groupId, items.toJSONString());
            return result;
        }
    }

    @PostMapping(
            value = {"/confirmMultiGroupMissionList"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject confirmMultiGroupMissionList(
            @RequestHeader(value = "secret", required = false) String secret,
            @RequestBody(required = false) JSONObject JsonBody,
            HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /mission/confirmMultiGroupMissionList");
        JSONObject result = new JSONObject(true);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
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
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject UserSyncData = JSONObject.parseObject(latestAccount.getUser());
            // 客户端可能用 groupIds 或 groupList，两种都认
            JSONArray groupIds = JsonBody == null ? null : JsonBody.getJSONArray("groupIds");
            if (groupIds == null && JsonBody != null) {
                groupIds = JsonBody.getJSONArray("groupList");
            }
            if (groupIds == null || groupIds.isEmpty()) {
                result.put("result", 1);
                result.put("error", "groupIds 不能为空");
                return result;
            }
            JSONArray items = new JSONArray();
            int claimed = 0;
            for (int i = 0; i < groupIds.size(); i++) {
                String groupId = groupIds.getString(i);
                if (groupId == null || MissionHelper.groupNode(groupId) == null) {
                    continue;
                }
                if (MissionHelper.groupClaimState(UserSyncData, groupId) != 0) {
                    continue;                                   // 已领过，跳过
                }
                if (!MissionHelper.isGroupComplete(UserSyncData, groupId)) {
                    continue;                                   // 未完成，跳过
                }
                JSONArray got = MissionHelper.grantGroupRewards(UserSyncData, groupId);
                MissionHelper.markGroupClaimed(UserSyncData, groupId);
                if (got != null) {
                    for (int k = 0; k < got.size(); k++) {
                        items.add(got.get(k));
                    }
                }
                claimed++;
            }
            if (claimed == 0) {
                result.put("result", 1);
                result.put("error", "没有可领取的阶段奖励");
                return result;
            }
            MissionHelper.refreshActiveMissions(UserSyncData);
            MissionHelper.refreshGuideV3(UserSyncData);
            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            modified.put("mission", UserSyncData.getJSONObject("mission"));
            putExtraNodes(modified, UserSyncData);
            modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            modified.put("status", UserSyncData.getJSONObject("status"));
            if (UserSyncData.getJSONObject("openServerV3") != null) {
                modified.put("openServerV3", UserSyncData.getJSONObject("openServerV3"));
            }
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("result", 0);
            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[mission] 批量阶段组领奖 {} 组 items={}",
                    claimed, items.toJSONString());
            return result;
        }
    }

    @PostMapping(
            // 国服 2.8.01 客户端的路由常量尾部带一个空格（'mission/confirmMissionList '），
            // 只映射不带空格的形式会让该请求落入兜底、返回空增量
            value = {"/confirmMissionList", "/confirmMissionList "},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject confirmMissionList(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject JsonBody,
                                         HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        JSONArray ids = null;
        if (JsonBody != null) {
            ids = JsonBody.getJSONArray("missionIds");
            if (ids == null) {
                ids = JsonBody.getJSONArray("missionIdList");
            }
            if (ids == null) {
                ids = JsonBody.getJSONArray("missions");
            }
            if (ids == null && JsonBody.getString("missionId") != null) {
                ids = new JSONArray();
                ids.add(JsonBody.getString("missionId"));
            }
        }
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /mission/confirmMissionList " + ids);

        JSONObject result = new JSONObject(true);
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = (Account) Accounts.get(0);
        Long uid = account.getUid();
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject err = new JSONObject(true);
            err.put("statusCode", 403);
            err.put("error", "Bad Request");
            err.put("message", "error");
            return err;
        }
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject UserSyncData = JSONObject.parseObject(latestAccount.getUser());
            // 每日/每周任务到期先重置（避免客户端停在旧任务上）
            if (com.hypergryph.arknights.core.function.MissionHelper.resetPeriodicalMissions(UserSyncData)) {
                userDao.setUserData(uid, UserSyncData);
            }

            JSONArray items = new JSONArray();
            JSONArray claimed = new JSONArray();
            List<JSONObject> soInfos = new ArrayList<>();
            if (ids != null) {
                boolean touchedDailyOrWeekly = false;
                for (int i = 0; i < ids.size(); i++) {
                    String missionId = ids.getString(i);
                    if (missionId == null || MissionHelper.entry(missionId) == null) {
                        ArknightsApplication.LOGGER.warn("[confirmMissionList] 未知任务 {}", missionId);
                        continue;
                    }
                    String type = MissionHelper.typeOf(missionId);
                    JSONObject bucket = type == null ? null : MissionHelper.missionsOfType(UserSyncData, type, false);
                    JSONObject node = bucket == null ? null : bucket.getJSONObject(missionId);
                    if (node == null) {
                        ArknightsApplication.LOGGER.warn("[confirmMissionList] 存档里没有任务 {}", missionId);
                        continue;
                    }
                    int state = node.getIntValue("state");
                    if (state == 3) {
                        continue;                     // 已领取
                    }
                    if (state != 2) {
                        ArknightsApplication.LOGGER.warn("[confirmMissionList] {} 未解锁（state={}）", missionId, state);
                        continue;
                    }
                    JSONArray progress = node.getJSONArray("progress");
                    boolean done = progress == null || progress.isEmpty();
                    if (progress != null && !progress.isEmpty()) {
                        done = true;
                        for (int k = 0; k < progress.size(); k++) {
                            JSONObject p = progress.getJSONObject(k);
                            if (p.getIntValue("value") < p.getIntValue("target")) {
                                done = false;
                                break;
                            }
                        }
                    }
                    if (!done) {
                        ArknightsApplication.LOGGER.warn("[confirmMissionList] {} 未完成，跳过", missionId);
                        continue;
                    }
                    JSONArray got = MissionHelper.grantRewards(UserSyncData, missionId);
                    for (int k = 0; k < got.size(); k++) {
                        items.add(got.getJSONObject(k));
                    }
                    MissionHelper.setClaimed(UserSyncData, missionId);
                    MissionHelper.addPoint(UserSyncData, missionId);
                    applySOExpRewards(UserSyncData, missionId, got, soInfos);
                    claimed.add(missionId);
                    // 领奖后立即沿反向依赖图推进后继任务（含支线组）
                    MissionHelper.advanceAfterClaim(UserSyncData, missionId);
                    if ("DAILY".equals(type) || "WEEKLY".equals(type)) {
                        touchedDailyOrWeekly = true;
                    }
                }
                // 官服 2.8.01：dailyPoint/weeklyPoint 是**消耗型积分**，左侧里程碑必须玩家自己点
                // /mission/exchangeMissionRewards 兑换。这里只累加点数，不能替玩家把点数花掉
                if (touchedDailyOrWeekly) {
                    ArknightsApplication.LOGGER.info("[mission] 累计每日/周常点数（不再自动兑换里程碑）");
                }
            }
            // 批量领取后按条件重算见习任务（分组解锁推进）
            MissionHelper.refreshActiveMissions(UserSyncData);
            MissionHelper.refreshGuideV3(UserSyncData);
            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            modified.put("mission", UserSyncData.getJSONObject("mission"));
            putExtraNodes(modified, UserSyncData);
            modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            modified.put("status", UserSyncData.getJSONObject("status"));
            mergeSOExpTroopDelta(modified, soInfos);
            modified.put("openServerV3", UserSyncData.getJSONObject("openServerV3"));
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[confirmMissionList] 领取 " + claimed.toJSONString()
                    + " items=" + items.toJSONString());
            return result;
        }
    }
    @PostMapping(
            value = {"/autoConfirmMissions"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject autoConfirmMissions(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String type = JsonBody.getString("type");
        if (type == null) {
            type = "MAIN";
        }
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /mission/autoConfirmMissions " + type);

        JSONObject result = new JSONObject(true);

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }

        Long uid = ((Account) Accounts.get(0)).getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : ((Account) Accounts.get(0));
            JSONObject UserSyncData = JSONObject.parseObject(latestAccount.getUser());
            // 每日/每周任务到期先重置（避免客户端停在旧任务上）
            if (com.hypergryph.arknights.core.function.MissionHelper.resetPeriodicalMissions(UserSyncData)) {
                userDao.setUserData(uid, UserSyncData);
            }

            JSONArray allItems = new JSONArray();
            List<JSONObject> soInfos = new ArrayList<>();
            JSONObject missionRoot = UserSyncData.getJSONObject("mission");
            JSONObject missionsRoot = missionRoot.getJSONObject("missions");

            // 客户端「全部领取」固定只传 {"type":"MAIN"}，但主线页同时展示 MAIN 与 SUB 两个桶
            // （MainMissionSimpleView 把 94 条 MAIN + 274 条 SUB 合并在一页）。
            // 原来只扫 MAIN，导致只要可领的是支线就返回空 items → 点「全部领取」毫无反应。
            List<String> bucketNames = new ArrayList<>();
            if (type != null) {
                bucketNames.add(type);
            }
            if ("MAIN".equals(type) && !bucketNames.contains("SUB")) {
                bucketNames.add("SUB");
            }

            for (String bucketName : bucketNames) {
                if (missionsRoot == null) {
                    break;
                }
                JSONObject bucket = missionsRoot.getJSONObject(bucketName);
                if (bucket == null) {
                    continue;
                }
                // 先收集再改，避免边遍历边改 map
                List<String> claimable = new ArrayList<>();
                for (String id : bucket.keySet()) {
                    JSONObject node = bucket.getJSONObject(id);
                    if (node == null || node.getIntValue("state") != 2) {
                        continue;
                    }
                    JSONArray progress = node.getJSONArray("progress");
                    if (progress == null || progress.isEmpty()) {
                        continue;
                    }
                    boolean done = true;
                    for (int i = 0; i < progress.size(); i++) {
                        JSONObject p = progress.getJSONObject(i);
                        if (p.getIntValue("value") < p.getIntValue("target")) {
                            done = false;
                            break;
                        }
                    }
                    if (done) {
                        claimable.add(id);
                    }
                }

                for (String id : claimable) {
                    JSONArray items = MissionHelper.grantRewards(UserSyncData, id);
                    for (int i = 0; i < items.size(); i++) {
                        allItems.add(items.getJSONObject(i));
                    }
                    MissionHelper.setClaimed(UserSyncData, id);
                    // 领任务同时累积点数（每日/周），后面按点数发里程碑奖励
                    MissionHelper.addPoint(UserSyncData, id);
                    applySOExpRewards(UserSyncData, id, items, soInfos);
                    // 每条已领任务都要推进其后继与支线组，不能只处理最后一条
                    MissionHelper.advanceAfterClaim(UserSyncData, id);
                    ArknightsApplication.LOGGER.info("[MissionHelper] autoConfirm 领取 " + id);
                }
            }

            // 点数里程碑奖励**不在这里发**：官服是玩家点左侧阶梯才走 /mission/exchangeMissionRewards，
            // 原来这里替玩家把 dailyPoint/weeklyPoint 花掉，导致「全部领取」越权兑换

            // 一键领取后全量刷新：把已解锁的 state=1 任务推进为进行中，
            // 并按已完成进度标记可领取；不再用 firstUnlockedUnclaimed 制造幽灵任务
            MissionHelper.refreshActiveMissions(UserSyncData);
            MissionHelper.refreshGuideV3(UserSyncData);

            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            modified.put("mission", UserSyncData.getJSONObject("mission"));
            putExtraNodes(modified, UserSyncData);
            modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            modified.put("status", UserSyncData.getJSONObject("status"));
            mergeSOExpTroopDelta(modified, soInfos);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("items", allItems);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }

    @PostMapping(value = {"/exchangeMissionRewards"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject exchangeMissionRewards(@RequestHeader(value = "secret", required = false) String secret,
                                             @RequestBody(required = false) JSONObject JsonBody,
                                             HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String type = JsonBody == null ? null : JsonBody.getString("type");
        // 客户端有时不带 type，从奖励 id 前缀推断（reward_weekly_* / reward_daily_*）
        if (type == null && JsonBody != null) {
            String rid = JsonBody.getString("targetRewardsId");
            if (rid == null) {
                rid = JsonBody.getString("rewardId");
            }
            if (rid != null) {
                if (rid.startsWith("reward_weekly")) {
                    type = "WEEKLY";
                } else if (rid.startsWith("reward_daily")) {
                    type = "DAILY";
                }
            }
        }
        if (type == null) {
            type = "DAILY";
        }
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /mission/exchangeMissionRewards type={} body={}", type,
                JsonBody);

        JSONObject result = new JSONObject(true);
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Long uid = ((Account) Accounts.get(0)).getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免无锁 handler 并发整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重新查一次账号，拿最新 user JSON 再走原业务逻辑
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : ((Account) Accounts.get(0));
            JSONObject UserSyncData = JSONObject.parseObject(latestAccount.getUser());
            // 每日/每周任务到期先重置（避免客户端停在旧任务上）
            if (com.hypergryph.arknights.core.function.MissionHelper.resetPeriodicalMissions(UserSyncData)) {
                userDao.setUserData(uid, UserSyncData);
            }

            JSONArray wanted = new JSONArray();
            if (JsonBody != null) {
                // 客户端真实请求形态：{"targetRewardsId":"reward_daily_697"}
                if (JsonBody.getString("targetRewardsId") != null) {
                    wanted.add(JsonBody.getString("targetRewardsId"));
                }
                if (JsonBody.getString("rewardId") != null) {
                    wanted.add(JsonBody.getString("rewardId"));
                }
                if (JsonBody.getJSONArray("rewardIds") != null) {
                    wanted.addAll(JsonBody.getJSONArray("rewardIds"));
                }
                if (JsonBody.containsKey("index")) {
                    wanted.add(JsonBody.getIntValue("index"));
                }
                if (JsonBody.getJSONArray("indexList") != null) {
                    wanted.addAll(JsonBody.getJSONArray("indexList"));
                }
            }

            JSONArray items = wanted.isEmpty()
                    ? MissionHelper.grantPointRewards(UserSyncData, type)
                    : MissionHelper.exchangePointRewards(UserSyncData, type, wanted);

            userDao.setUserData(uid, UserSyncData);

            JSONObject modified = new JSONObject(true);
            modified.put("mission", UserSyncData.getJSONObject("mission"));
            putExtraNodes(modified, UserSyncData);
            modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            modified.put("status", UserSyncData.getJSONObject("status"));
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("result", 0);
            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }

    /**
     * 领奖响应补齐任务之外的增量节点。
     * 活动任务奖励会改动 user.activity（代币）、skin（时装）、building（家具）、medal（蚀刻章），
     * 只下发 mission/inventory/status 时客户端要重登才看得到。
     */
    private static void putExtraNodes(JSONObject modified, JSONObject userData) {
        if (modified == null || userData == null) {
            return;
        }
        for (String node : new String[]{"activity", "medal", "skin", "building"}) {
            JSONObject v = userData.getJSONObject(node);
            if (v != null && !v.isEmpty() && !modified.containsKey(node)) {
                modified.put(node, v);
            }
        }
    }
}