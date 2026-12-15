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
 * 蚀刻章。
 *
 * <p>客户端路由（IL2CPP dump）：
 * <pre>
 * Torappu.Network.ServiceCode::MEDAL_REWARD_REQUEST = "/medal/rewardMedal"
 * Torappu.Network.ServiceCode::MEDAL_SET_CUSTOM_DATA = "/medal/setCustomData"
 * </pre>
 *
 * <p>存档结构（官服 syncData 实测）：{@code medal = {medals: {<medalId>: {id, val:[[v,t]], fts, rts}}, custom: {customs:{}}}}，
 * 其中 fts = 首次获得时间戳、rts = 奖励领取时间戳（-1 表示未领取）。奖励定义在
 * {@code medal_table.medalList[*].medalRewardGroup[*].itemList}。
 */
@RestController
@RequestMapping({"/medal"})
public class medal {
    public medal() {
    }

    /** 领奖前/后需要求差的节点（发奖可能改仓库/仓库材料/家具/干员/状态） */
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

    /** 从 medal_table.medalList（数组）里按 medalId 找定义 */
    private static JSONObject medalDef(String medalId) {
        JSONObject table = ArknightsApplication.medalTable;
        JSONArray list = table == null ? null : table.getJSONArray("medalList");
        if (list == null) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject m = list.getJSONObject(i);
            if (m != null && medalId.equals(m.getString("medalId"))) {
                return m;
            }
        }
        return null;
    }

    /** 收集蚀刻章奖励：medalRewardGroup[*].itemList 摊平 */
    private static JSONArray rewardItemsOf(JSONObject def) {
        JSONArray out = new JSONArray();
        if (def == null) {
            return out;
        }
        JSONArray groups = def.getJSONArray("medalRewardGroup");
        if (groups == null) {
            return out;
        }
        for (int i = 0; i < groups.size(); i++) {
            JSONObject g = groups.getJSONObject(i);
            JSONArray list = g == null ? null : g.getJSONArray("itemList");
            if (list == null) {
                continue;
            }
            for (int j = 0; j < list.size(); j++) {
                JSONObject item = list.getJSONObject(j);
                if (item != null) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    @PostMapping(value = {"/rewardMedal"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject rewardMedal(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /medal/rewardMedal");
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
        String medalId = jsonBody == null ? null : jsonBody.getString("medalId");
        if (medalId == null || medalId.isEmpty()) {
            medalId = jsonBody == null ? null : jsonBody.getString("id");
        }
        if (medalId == null || medalId.isEmpty()) {
            return errorOf("medalId 不能为空");
        }
        final String medalIdFinal = medalId;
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
            JSONObject medalNode = userData.getJSONObject("medal");
            if (medalNode == null) {
                medalNode = new JSONObject(true);
                userData.put("medal", medalNode);
            }
            JSONObject medals = medalNode.getJSONObject("medals");
            if (medals == null) {
                medals = new JSONObject(true);
                medalNode.put("medals", medals);
            }
            JSONObject own = medals.getJSONObject(medalIdFinal);
            // 文档语义：必须已获得（fts > 0）且未领奖（rts <= 0）
            if (own == null || own.getIntValue("fts") <= 0) {
                return errorOf("尚未获得该蚀刻章: " + medalIdFinal);
            }
            if (own.getIntValue("rts") > 0) {
                return errorOf("该蚀刻章奖励已领取: " + medalIdFinal);
            }
            JSONObject def = medalDef(medalIdFinal);
            JSONArray rewards = rewardItemsOf(def);
            java.util.Map<String, String> before = ArknightsApplication.snapshotNodes(userData, DIFF_NODES);
            long now = ArknightsApplication.getTimestamp();
            JSONArray items = ArknightsApplication.grantRewardList(userData, uid, rewards);
            com.hypergryph.arknights.core.work.processArray.updateCharNumMedals(userData);
            own.put("rts", now);

            JSONObject modified = ArknightsApplication.diffNodes(userData, before, DIFF_NODES);
            JSONObject medalDelta = modified.getJSONObject("medal");
            if (medalDelta == null) {
                medalDelta = new JSONObject(true);
                modified.put("medal", medalDelta);
            }
            JSONObject medalsDelta = medalDelta.getJSONObject("medals");
            if (medalsDelta == null) {
                medalsDelta = new JSONObject(true);
                medalDelta.put("medals", medalsDelta);
            }
            JSONObject one = medalsDelta.getJSONObject(medalIdFinal);
            if (one == null) {
                one = new JSONObject(true);
                medalsDelta.put(medalIdFinal, one);
            }
            one.put("rts", now);
            JSONArray pmMedal = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("rewards", items);
            result.put("playerDataDelta", playerDataDelta);
            if (pmMedal != null && !pmMedal.isEmpty()) {
                result.put("pushMessage", pmMedal);
            }
            ArknightsApplication.LOGGER.info("[medal] 领取蚀刻章奖励 {}：{} 项", medalIdFinal, items.size());
            return result;
        }
    }

    @PostMapping(value = {"/setCustomData"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setCustomData(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /medal/setCustomData");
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
        if (jsonBody == null) {
            return errorOf("请求体不能为空");
        }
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
            JSONObject medalNode = userData.getJSONObject("medal");
            if (medalNode == null) {
                medalNode = new JSONObject(true);
                userData.put("medal", medalNode);
            }
            // 官服结构 medal.custom = {currentIndex, customs}
            JSONObject custom = medalNode.getJSONObject("custom");
            if (custom == null) {
                custom = new JSONObject(true);
                medalNode.put("custom", custom);
            }
            JSONObject customData = jsonBody.getJSONObject("customData");
            JSONObject source = customData != null ? customData : jsonBody;
            if (source.containsKey("currentIndex")) {
                custom.put("currentIndex", source.get("currentIndex"));
            }
            JSONObject customs = source.getJSONObject("customs");
            if (customs == null && customData == null && jsonBody.get("customs") instanceof JSONObject) {
                customs = jsonBody.getJSONObject("customs");
            }
            if (customs != null) {
                custom.put("customs", customs);
            }
            if (!custom.containsKey("customs")) {
                custom.put("customs", new JSONObject(true));
            }
            userDao.setUserData(uid, userData);

            JSONObject medalDelta = new JSONObject(true);
            medalDelta.put("custom", custom);
            JSONObject modified = new JSONObject(true);
            modified.put("medal", medalDelta);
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
