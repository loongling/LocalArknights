package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

@RestController
@RequestMapping({"/char"})
public class character {
    public character() {
    }

    private static JSONObject emptyDeltaResult() {
        JSONObject result = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(
            value = {"/changeMarkStar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject battleStart(@RequestHeader(value = "secret", required = false)String secret,
                                  @RequestBody(required = false) JSONObject JsonBody,
                                  HttpServletResponse response, HttpServletRequest request) {
        ArknightsApplication.LOGGER.info("Received JSON: " + (JsonBody == null ? "null" : JsonBody.toJSONString()));
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + clientIp + "] 标星角色 /char/ChangeMarkStar");
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            JSONObject result = new JSONObject(true);
            result.put("statusCode", 400);
            result.put("error", "Bad Request");
            result.put("message", "server is close");
            return result;
        }
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject ncresult = new JSONObject(true);
            ncresult.put("result", 2);
            ncresult.put("error", "无法查询到此账户");
            return ncresult;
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
        // old6/01：set 判空（客户端缺字段时不再 NPE 500）
        JSONObject setData = JsonBody == null ? null : JsonBody.getJSONObject("set");
        if (setData == null || setData.isEmpty()) {
            ArknightsApplication.LOGGER.warn("[" + clientIp + "] /char/changeMarkStar 缺少 set，已忽略");
            return emptyDeltaResult();
        }
        // old6/01：账号级并发锁 + 锁内重读，避免标星写回覆盖并发存档
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject ncresult = new JSONObject(true);
                ncresult.put("result", 2);
                ncresult.put("error", "无法查询到此账户");
                return ncresult;
            }
            JSONObject UserSyncData = JSON.parseObject(fresh.get(0).getUser());
            JSONObject troopNode = UserSyncData.getJSONObject("troop");
            if (troopNode == null) {
                troopNode = new JSONObject(true);
                UserSyncData.put("troop", troopNode);
            }
            JSONObject chars = troopNode.getJSONObject("chars");
            if (chars == null) {
                chars = new JSONObject(true);
                troopNode.put("chars", chars);
            }
            JSONObject modifiedChars = new JSONObject(true);
            for (String charId : setData.keySet()) {
                int markStatus = setData.getIntValue(charId);
                for (String key : chars.keySet()) {
                    JSONObject charData = chars.getJSONObject(key);
                    if (charData != null && charId.equals(charData.getString("charId"))) {
                        charData.put("starMark", markStatus);
                        JSONObject deltaChar = new JSONObject(true);
                        deltaChar.put("starMark", markStatus);
                        modifiedChars.put(key, deltaChar);
                    }
                }
            }
            if (modifiedChars.isEmpty()) {
                // 没有任何匹配的干员：不写库，返回空增量
                return emptyDeltaResult();
            }
            userDao.setUserData(uid, UserSyncData);
            JSONObject troop = new JSONObject(true);
            troop.put("chars", modifiedChars);
            JSONObject modified = new JSONObject(true);
            modified.put("troop", troop);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject responseData = new JSONObject(true);
            responseData.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("RSD:" + responseData);
            return responseData;
        }
    }
}
