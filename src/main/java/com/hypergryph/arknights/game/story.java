package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/story"})
public class story {
    public story() {
    }

    private static JSONObject emptyDeltaResult() {
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("items", new JSONArray());
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    @PostMapping(
            value = {"/finishStory"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject FinishStory(@RequestHeader(value = "secret", required = false)String secret,
                                  @RequestBody(required = false) JSONObject JsonBody,
                                  HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /story/finishStory");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        }
        // old6/01：请求体 / storyId 判空，避免 JsonBody.getString 直接 NPE 500
        String storyId = JsonBody == null ? null : JsonBody.getString("storyId");
        if (storyId == null || storyId.isEmpty()) {
            ArknightsApplication.LOGGER.warn("[/" + clientIp + "] /story/finishStory 缺少 storyId，已忽略");
            return emptyDeltaResult();
        }
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Long uid = Accounts.get(0).getUid();
        if (Accounts.get(0).getBan() == 1L) {
            response.setStatus(500);
            JSONObject banResult = new JSONObject(true);
            banResult.put("statusCode", 403);
            banResult.put("error", "Bad Request");
            banResult.put("message", "error");
            return banResult;
        }
        // old6/01：账号级并发锁 + 锁内重读（两个并发 finishStory 不再互相覆盖存档）
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject UserSyncData = JSONObject.parseObject(fresh.get(0).getUser());
            // 任务快照：末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper
                    .snapshotMission(UserSyncData);
            // old6/01：status / flags 判空（老存档或缺节点时逐级补建，不再 NPE）
            JSONObject statusNode = UserSyncData.getJSONObject("status");
            if (statusNode == null) {
                statusNode = new JSONObject(true);
                UserSyncData.put("status", statusNode);
            }
            JSONObject flags = statusNode.getJSONObject("flags");
            if (flags == null) {
                flags = new JSONObject(true);
                statusNode.put("flags", flags);
            }
            flags.put(storyId, 1);
            JSONObject status = new JSONObject(true);
            JSONObject storyDef = ArknightsApplication.storyTable == null ? null
                    : ArknightsApplication.storyTable.getJSONObject(storyId);
            if (storyDef != null && storyDef.getInteger("setProgress") != null
                    && storyDef.getInteger("setProgress") != -1) {
                int setProgress = storyDef.getInteger("setProgress");
                statusNode.put("progress", setProgress);
                status.put("progress", setProgress);
            }
            String kitGranted = null;
            try {
                kitGranted = com.hypergryph.arknights.game.building.grantTutorialKit(UserSyncData);
            } catch (Exception ignored) {
            }
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("items", new JSONArray());
            JSONObject playerDataDelta = new JSONObject(true);
            JSONObject modified = new JSONObject(true);
            status.put("flags", flags);
            modified.put("status", status);
            if (UserSyncData.getJSONObject("mission") != null) {
                modified.put("mission", UserSyncData.getJSONObject("mission"));
            }
            // 本次刚发了教程材料，把 inventory 一起下发，客户端才能立刻看到
            if (kitGranted != null && !"skip".equals(kitGranted)
                    && UserSyncData.getJSONObject("inventory") != null) {
                modified.put("inventory", UserSyncData.getJSONObject("inventory"));
            }
            // 实时重算任务并把 mission/openServerV3 增量带给客户端（必须在落库之前）
            com.hypergryph.arknights.core.function.MissionHelper
                    .syncAndPutDelta(UserSyncData, modified, missionSnap);
            userDao.setUserData(uid, UserSyncData);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }
}
