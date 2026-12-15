package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 故事集 / 记录修复（storyreview）—— 补齐 3 个缺失接口。
 *
 * <p>客户端路由（IL2CPP dump）：
 * <pre>
 * Torappu.Network.ServiceCode::STORY_REVIEW_UNLOCK        = "storyreview/unlockStoryByCoin"
 * Torappu.Network.ServiceCode::STORY_REVIEW_READ          = "storyreview/readStory"
 * Torappu.Network.ServiceCode::STORY_REVIEW_GET_REWARDS   = "storyreview/rewardGroup"
 * Torappu.Network.ServiceCode::STORY_REVIEW_GET_TRIAL_REWARD = "storyreview/trailReward"
 * </pre>
 *
 * <p>存档结构（官服 syncData 实测）：{@code storyreview = {groups: {<groupId>: {rts, stories:[{id, uts, rc}]}}, tags}}；
 * 奖励/消耗定义在 {@code story_review_table[groupId].rewards / infoUnlockDatas[*].costItemType/costItemId/costItemCount}。
 */
@RestController
@RequestMapping({"/storyreview"})
public class storyreview {
    public storyreview() {
    }

    /** 领奖求差节点 */
    private static final String[] DIFF_NODES = {
            "inventory", "consumable", "status", "troop", "building", "skin", "gallery",
            "background", "homeTheme", "avatar", "nameCardStyle", "charRotation", "dexNav",
            "medal", "storyreview", "retro"
    };

    private static JSONObject errorOf(String message) {
        JSONObject bad = new JSONObject(true);
        bad.put("result", 1);
        bad.put("error", message);
        return bad;
    }

    private static JSONObject ensureObj(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    /** 取（缺则补建）用户存档里的某个故事集分组节点 */
    private static JSONObject groupNode(JSONObject userData, String groupId) {
        JSONObject sr = ensureObj(userData, "storyreview");
        JSONObject groups = ensureObj(sr, "groups");
        JSONObject group = groups.getJSONObject(groupId);
        if (group == null) {
            group = new JSONObject(true);
            group.put("rts", -1);
            group.put("stories", new JSONArray());
            groups.put(groupId, group);
        }
        if (group.getJSONArray("stories") == null) {
            group.put("stories", new JSONArray());
        }
        return group;
    }

    /** 在 story_review_table 全表里按 storyId 找 {group, def}；找不到返回 null */
    private static JSONObject findStoryDef(String storyId) {
        JSONObject table = ArknightsApplication.storyReviewTable;
        if (table == null || storyId == null) {
            return null;
        }
        for (String groupId : table.keySet()) {
            JSONObject g = table.getJSONObject(groupId);
            JSONArray infos = g == null ? null : g.getJSONArray("infoUnlockDatas");
            if (infos == null) {
                continue;
            }
            for (int i = 0; i < infos.size(); i++) {
                JSONObject def = infos.getJSONObject(i);
                if (def != null && storyId.equals(def.getString("storyId"))) {
                    JSONObject wrap = new JSONObject(true);
                    wrap.put("group", groupId);
                    wrap.put("def", def);
                    return wrap;
                }
            }
        }
        return null;
    }

    private static JSONArray rewardsOfGroup(String groupId) {
        JSONObject table = ArknightsApplication.storyReviewTable;
        JSONObject g = table == null ? null : table.getJSONObject(groupId);
        JSONArray rewards = g == null ? null : g.getJSONArray("rewards");
        return rewards == null ? new JSONArray() : rewards;
    }

    private static boolean hasStory(JSONObject group, String storyId) {
        JSONArray stories = group.getJSONArray("stories");
        if (stories == null) {
            return false;
        }
        for (int i = 0; i < stories.size(); i++) {
            JSONObject s = stories.getJSONObject(i);
            if (s != null && storyId.equals(s.getString("id")) && s.getLongValue("uts") > 0) {
                return true;
            }
        }
        return false;
    }

    private static JSONObject deltaOf(JSONObject modified, JSONArray items) {
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified == null ? new JSONObject(true) : modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("items", items == null ? new JSONArray() : items);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(value = {"/readStory"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject readStory(@RequestHeader(value = "secret", required = false) String secret,
                                @RequestBody(required = false) JSONObject jsonBody,
                                HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String storyId = jsonBody == null ? null : jsonBody.getString("storyId");
        ArknightsApplication.LOGGER.info("[" + clientIp + "] /storyreview/readStory storyId=" + storyId);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            JSONObject err = new JSONObject(true);
            err.put("result", 2);
            err.put("error", "无法查询到此账户");
            return err;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banResult = new JSONObject(true);
            banResult.put("statusCode", 403);
            banResult.put("error", "Bad Request");
            banResult.put("message", "error");
            return banResult;
        }
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh == null || fresh.size() != 1) {
                JSONObject err = new JSONObject(true);
                err.put("result", 2);
                err.put("error", "无法查询到此账户");
                return err;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject modified = new JSONObject(true);
            JSONArray pmRead = null;
            int readCount = 1;
            if (storyId != null && !storyId.isEmpty()) {
                JSONObject wrap = findStoryDef(storyId);
                String groupId = wrap == null ? null : wrap.getString("group");
                if (groupId != null) {
                    JSONObject grp = groupNode(userData, groupId);
                    JSONArray stories = grp.getJSONArray("stories");
                    JSONObject target = null;
                    for (int i = 0; i < stories.size(); i++) {
                        JSONObject s = stories.getJSONObject(i);
                        if (s != null && storyId.equals(s.getString("id"))) {
                            target = s;
                            break;
                        }
                    }
                    if (target == null) {
                        target = new JSONObject(true);
                        target.put("id", storyId);
                        target.put("uts", ArknightsApplication.getTimestamp());
                        target.put("rc", 0);
                        stories.add(target);
                    }
                    readCount = target.getIntValue("rc") + 1;
                    target.put("rc", readCount);

                    JSONObject groupsDelta = new JSONObject(true);
                    groupsDelta.put(groupId, grp);
                    JSONObject srDelta = new JSONObject(true);
                    srDelta.put("groups", groupsDelta);
                    modified.put("storyreview", srDelta);
                    pmRead = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(userData, modified, null);
                    userDao.setUserData(uid, userData);
                }
            }
            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            out.put("readCount", readCount);
            if (pmRead != null && !pmRead.isEmpty()) {
                out.put("pushMessage", pmRead);
            }
            out.put("playerDataDelta", pdd);
            return out;
        }
    }

    @PostMapping(
            value = {"/markStoryAcceKnown"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject markStoryAcceKnown(@RequestHeader(value = "secret", required = false)String secret,
                                         HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + clientIp + "] /storyreview/markStoryAcceKnown");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banResult = new JSONObject(true);
            banResult.put("statusCode", 403);
            banResult.put("error", "Bad Request");
            banResult.put("message", "error");
            return banResult;
        }
        final Long uid = account.getUid();
        // 写接口统一账号锁 + 锁内重读
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject UserSyncData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject storyReview = ensureObj(UserSyncData, "storyreview");
            JSONObject tags = ensureObj(storyReview, "tags");
            tags.put("knownStoryAcceleration", 1);
            userDao.setUserData(uid, UserSyncData);
            JSONObject modified = new JSONObject(true);
            modified.put("storyreview", storyReview);
            return deltaOf(modified, new JSONArray());
        }
    }

    /**
     * 用记录修复结晶（STORY_REVIEW_COIN）解锁一段剧情。
     * 消耗定义：{@code infoUnlockDatas[*].costItemType=MATERIAL / costItemId=STORY_REVIEW_COIN / costItemCount=1}。
     */
    @PostMapping(value = {"/unlockStoryByCoin"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockStoryByCoin(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /storyreview/unlockStoryByCoin");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }
        String storyId = jsonBody == null ? null : jsonBody.getString("storyId");
        if (storyId == null || storyId.isEmpty()) {
            return errorOf("storyId 不能为空");
        }
        final String storyIdFinal = storyId;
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
            JSONObject wrap = findStoryDef(storyIdFinal);
            if (wrap == null) {
                return errorOf("剧情不存在: " + storyIdFinal);
            }
            String groupId = wrap.getString("group");
            JSONObject def = wrap.getJSONObject("def");
            JSONObject group = groupNode(userData, groupId);
            if (hasStory(group, storyIdFinal)) {
                return errorOf("该剧情已解锁: " + storyIdFinal);
            }
            if (!"USE_ITEM".equals(def.getString("unLockType"))) {
                return errorOf("该剧情无需结晶解锁: " + storyIdFinal);
            }
            String costId = def.getString("costItemId");
            if (costId == null || costId.isEmpty()) {
                costId = "STORY_REVIEW_COIN";
            }
            int costCount = Math.max(1, def.getIntValue("costItemCount"));
            JSONObject inventory = ensureObj(userData, "inventory");
            int have = inventory.getIntValue(costId);
            if (have < costCount) {
                return errorOf("记录修复结晶不足: 需要 " + costCount + " 现有 " + have);
            }
            inventory.put(costId, have - costCount);
            long now = ArknightsApplication.getTimestamp();
            JSONObject story = new JSONObject(true);
            story.put("id", storyIdFinal);
            story.put("uts", now);
            story.put("rc", 0);
            group.getJSONArray("stories").add(story);

            JSONObject groupDelta = new JSONObject(true);
            JSONArray storyDelta = new JSONArray();
            storyDelta.add(story);
            groupDelta.put("stories", storyDelta);
            JSONObject groupsDelta = new JSONObject(true);
            groupsDelta.put(groupId, groupDelta);
            JSONObject srDelta = new JSONObject(true);
            srDelta.put("groups", groupsDelta);
            JSONObject inventoryDelta = new JSONObject(true);
            inventoryDelta.put(costId, inventory.getIntValue(costId));
            JSONObject modified = new JSONObject(true);
            modified.put("storyreview", srDelta);
            modified.put("inventory", inventoryDelta);
            JSONArray pmUnlock = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[storyreview] 解锁剧情 {}（{}），消耗 {} x{}",
                    storyIdFinal, groupId, costId, costCount);
            JSONObject out = deltaOf(modified, new JSONArray());
            if (pmUnlock != null && !pmUnlock.isEmpty()) {
                out.put("pushMessage", pmUnlock);
            }
            return out;
        }
    }

    /** 领取故事集分组奖励（story_review_table[group].rewards，置 groups[group].rts = now） */
    @PostMapping(value = {"/rewardGroup"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject rewardGroup(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /storyreview/rewardGroup");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }
        String groupId = jsonBody == null ? null : jsonBody.getString("groupId");
        if (groupId == null || groupId.isEmpty()) {
            groupId = jsonBody == null ? null : jsonBody.getString("group");
        }
        if (groupId == null || groupId.isEmpty()) {
            return errorOf("groupId 不能为空");
        }
        final String groupIdFinal = groupId;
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
            JSONObject table = ArknightsApplication.storyReviewTable;
            if (table == null || table.getJSONObject(groupIdFinal) == null) {
                return errorOf("故事集不存在: " + groupIdFinal);
            }
            JSONObject group = groupNode(userData, groupIdFinal);
            if (group.getLongValue("rts") > 0) {
                return errorOf("该故事集奖励已领取: " + groupIdFinal);
            }
            JSONArray rewards = rewardsOfGroup(groupIdFinal);
            if (rewards.isEmpty()) {
                return errorOf("该故事集没有可领取奖励: " + groupIdFinal);
            }
            java.util.Map<String, String> before = ArknightsApplication.snapshotNodes(userData, DIFF_NODES);
            JSONArray items = ArknightsApplication.grantRewardList(userData, uid, rewards);
            com.hypergryph.arknights.core.work.processArray.updateCharNumMedals(userData);
            long now = ArknightsApplication.getTimestamp();
            group.put("rts", now);

            JSONObject groupDelta = new JSONObject(true);
            groupDelta.put("rts", now);
            JSONObject groupsDelta = new JSONObject(true);
            groupsDelta.put(groupIdFinal, groupDelta);
            JSONObject srDelta = new JSONObject(true);
            srDelta.put("groups", groupsDelta);
            JSONObject modified = ArknightsApplication.diffNodes(userData, before, DIFF_NODES);
            JSONObject srModified = modified.getJSONObject("storyreview");
            if (srModified != null) {
                srModified.put("groups", groupsDelta);
            } else {
                modified.put("storyreview", srDelta);
            }
            JSONArray pmReward = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[storyreview] 领取故事集奖励 {}：{} 项", groupIdFinal, items.size());
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("rewards", items);
            result.put("playerDataDelta", playerDataDelta);
            if (pmReward != null && !pmReward.isEmpty()) {
                result.put("pushMessage", pmReward);
            }
            return result;
        }
    }

    /**
     * 领取故事集「轨迹」奖励（story_review_meta_table.miniActTrialData.miniActTrialDataMap[actId].rewardList）。
     * 领取条件：该分组已解锁剧情数 ≥ targetStoryCount。
     */
    @PostMapping(value = {"/trailReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject trailReward(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /storyreview/trailReward");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }
        String actId = jsonBody == null ? null : jsonBody.getString("actId");
        if (actId == null || actId.isEmpty()) {
            actId = jsonBody == null ? null : jsonBody.getString("activityId");
        }
        String rewardId = jsonBody == null ? null : jsonBody.getString("trialRewardId");
        if (rewardId == null || rewardId.isEmpty()) {
            rewardId = jsonBody == null ? null : jsonBody.getString("rewardId");
        }
        if (actId == null || actId.isEmpty() || rewardId == null || rewardId.isEmpty()) {
            return errorOf("actId / trialRewardId 不能为空");
        }
        final String actIdFinal = actId;
        final String rewardIdFinal = rewardId;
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
            JSONObject meta = ArknightsApplication.storyReviewMetaTable;
            JSONObject trial = meta == null ? null : meta.getJSONObject("miniActTrialData");
            JSONObject map = trial == null ? null : trial.getJSONObject("miniActTrialDataMap");
            JSONObject actDef = map == null ? null : map.getJSONObject(actIdFinal);
            JSONArray rewardList = actDef == null ? null : actDef.getJSONArray("rewardList");
            if (rewardList == null) {
                return errorOf("故事集轨迹不存在: " + actIdFinal);
            }
            JSONObject rewardDef = null;
            for (int i = 0; i < rewardList.size(); i++) {
                JSONObject r = rewardList.getJSONObject(i);
                if (r != null && rewardIdFinal.equals(r.getString("trialRewardId"))) {
                    rewardDef = r;
                    break;
                }
            }
            if (rewardDef == null) {
                return errorOf("轨迹奖励不存在: " + rewardIdFinal);
            }
            JSONObject group = groupNode(userData, actIdFinal);
            JSONObject trail = group.getJSONObject("trailReward");
            if (trail == null) {
                trail = new JSONObject(true);
                group.put("trailReward", trail);
            }
            if (trail.getIntValue(rewardIdFinal) > 0) {
                return errorOf("该轨迹奖励已领取: " + rewardIdFinal);
            }
            int need = rewardDef.getIntValue("targetStoryCount");
            JSONArray stories = group.getJSONArray("stories");
            int unlocked = 0;
            if (stories != null) {
                for (int i = 0; i < stories.size(); i++) {
                    JSONObject s = stories.getJSONObject(i);
                    if (s != null && s.getLongValue("uts") > 0) {
                        unlocked++;
                    }
                }
            }
            if (need > 0 && unlocked < need) {
                return errorOf("故事集进度不足: " + unlocked + "/" + need);
            }
            JSONObject itemDef = rewardDef.getJSONObject("item");
            JSONArray rewards = new JSONArray();
            if (itemDef != null) {
                rewards.add(itemDef);
            }
            java.util.Map<String, String> before = ArknightsApplication.snapshotNodes(userData, DIFF_NODES);
            JSONArray items = ArknightsApplication.grantRewardList(userData, uid, rewards);
            com.hypergryph.arknights.core.work.processArray.updateCharNumMedals(userData);
            trail.put(rewardIdFinal, 1);

            JSONObject groupDelta = new JSONObject(true);
            JSONObject trailDelta = new JSONObject(true);
            trailDelta.put(rewardIdFinal, 1);
            groupDelta.put("trailReward", trailDelta);
            JSONObject groupsDelta = new JSONObject(true);
            groupsDelta.put(actIdFinal, groupDelta);
            JSONObject srDelta = new JSONObject(true);
            srDelta.put("groups", groupsDelta);
            JSONObject modified = ArknightsApplication.diffNodes(userData, before, DIFF_NODES);
            JSONObject srModified = modified.getJSONObject("storyreview");
            if (srModified != null) {
                srModified.put("groups", groupsDelta);
            } else {
                modified.put("storyreview", srDelta);
            }
            JSONArray pmTrail = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[storyreview] 领取轨迹奖励 {} / {}：{} 项",
                    actIdFinal, rewardIdFinal, items.size());
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("rewards", items);
            result.put("playerDataDelta", playerDataDelta);
            if (pmTrail != null && !pmTrail.isEmpty()) {
                result.put("pushMessage", pmTrail);
            }
            return result;
        }
    }
}
