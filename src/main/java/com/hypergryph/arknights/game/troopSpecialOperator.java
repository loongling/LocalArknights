package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

/**
 * 2026-12-20 特勤干员（Special Operator）两条官服路由（对国服 38.7.61 生效）：
 *
 * <ul>
 *   <li>POST /troop/pinSpecialOperator：{@code {instId}} → 写 mission.pinnedSpecialOperator（切换任务页当前特勤干员）；</li>
 *   <li>POST /troop/SpecialOperatorUnlockNode：{@code {instId,nodeId}} → 解锁节点（官服抓包 052-05）：
 *       mission.missions.SPECIAL_OPERATOR.{task}.state=3、troop.spOperator 整张节点表、
 *       troop.chars[instId] 完整干员（EVOLVE 提升 evolvePhase/技能/自动节点）、medal。</li>
 * </ul>
 * 返回形状按官服：只有 playerDataDelta（无 result）。错误时回 {result:1,error}。
 */
@RestController
@RequestMapping({"/troop"})
public class troopSpecialOperator {

    private static final Logger LOGGER = LogManager.getLogger();

    private static JSONObject playerDelta(JSONObject modified) {
        JSONObject pd = new JSONObject(true);
        pd.put("modified", modified == null ? new JSONObject(true) : modified);
        pd.put("deleted", new JSONObject(true));
        JSONObject out = new JSONObject(true);
        out.put("playerDataDelta", pd);
        return out;
    }

    private static JSONObject err(String msg) {
        JSONObject o = new JSONObject(true);
        o.put("result", 1);
        o.put("error", msg);
        return o;
    }

    @PostMapping(value = {"/pinSpecialOperator"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject pinSpecialOperator(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[" + "/" + clientIp + "] /troop/pinSpecialOperator body=" + (body == null ? "" : body.toJSONString()));
        if (secret == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return null;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            return err("无法查询到此账户");
        }
        Long uid = accounts.get(0).getUid();
        String instId = body == null ? null : body.getString("instId");
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh == null || fresh.size() != 1) {
                return err("无法查询到此账户");
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject r = SpecialOperatorHelper.pinSpecialOperator(userData, instId);
            if (r.containsKey("error")) {
                LOGGER.warn("[specialOperator] pin 失败 uid={} instId={} err={}", uid, instId, r.getString("error"));
                return err(r.getString("error"));
            }
            JSONObject modified = r.getJSONObject("modified");
            if (modified != null && !modified.isEmpty()) {
                userDao.setUserData(uid, userData);
            }
            LOGGER.info("[specialOperator] pin uid={} instId={} → pinned={} modified={}", uid, instId,
                    userData.getJSONObject("mission") == null ? "" : userData.getJSONObject("mission").getString("pinnedSpecialOperator"),
                    modified == null ? "{}" : modified.toJSONString());
            return playerDelta(modified);
        }
    }

    @PostMapping(value = {"/SpecialOperatorUnlockNode"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject specialOperatorUnlockNode(@RequestHeader(value = "secret", required = false) String secret,
                                                @RequestBody(required = false) JSONObject body,
                                                HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String instId = body == null ? null : body.getString("instId");
        String nodeId = body == null ? null : body.getString("nodeId");
        LOGGER.info("[" + "/" + clientIp + "] /troop/SpecialOperatorUnlockNode instId=" + instId + " nodeId=" + nodeId);
        if (secret == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return null;
        }
        if (instId == null || instId.isEmpty() || nodeId == null || nodeId.isEmpty()) {
            return err("instId/nodeId 不能为空");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            return err("无法查询到此账户");
        }
        Long uid = accounts.get(0).getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh == null || fresh.size() != 1) {
                return err("无法查询到此账户");
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject r = SpecialOperatorHelper.unlockNode(userData, instId, nodeId);
            if (r.containsKey("error")) {
                LOGGER.warn("[specialOperator] unlock 失败 uid={} instId={} nodeId={} err={}",
                        uid, instId, nodeId, r.getString("error"));
                return err(r.getString("error"));
            }
            JSONObject modified = r.getJSONObject("modified");
            if (modified == null) {
                modified = new JSONObject(true);
            }
            // 蚀刻章/成长章同步（官服 052-05 delta 带 medal）
            JSONArrayHolder pushed = new JSONArrayHolder();
            try {
                pushed.push = com.hypergryph.arknights.core.function.MedalHelper
                        .syncAndPutDelta(userData, modified, null);
            } catch (Exception e) {
                LOGGER.warn("[specialOperator] unlock 同步蚀刻章失败: {}", e.toString());
            }
            userDao.setUserData(uid, userData);
            LOGGER.info("[specialOperator] unlock 成功 uid={} instId={} nodeId={} modifiedKeys={}",
                    uid, instId, nodeId, modified.keySet());
            JSONObject out = playerDelta(modified);
            if (pushed.push != null && !pushed.push.isEmpty()) {
                out.put("pushMessage", pushed.push);
            }
            return out;
        }
    }

    private static final class JSONArrayHolder {
        com.alibaba.fastjson.JSONArray push;
    }
}
