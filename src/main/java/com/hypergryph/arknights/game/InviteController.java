package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;

/**
 * 2026-12-21：卫戍协议邀请 HTTP（官方 2612211300 抓包）。
 *
 * <p>抓包契约：
 * <pre>
 *  POST /invite/sendInvite        {"inviteId":"act3autochess","inviteType":"ACTIVITY","toUid":"295355900"}
 *      → {"result":0,"playerDataDelta":{"modified":{},"deleted":{}}}
 *  POST /invite/refreshInviteList {"inviteId":"act3autochess","inviteType":"ACTIVITY"}
 *      → {"playerDataDelta":{"modified":{"invite":{"ACTIVITY":{"act3autochess":{
 *            "closeAccept":false,"newInvite":false,
 *            "inviteList":[{"idx":4,"ts":...,"msg":["&lt;teamId&gt;"],"uid":"&lt;fromUid&gt;"}] }}}}},"deleted":{}}}
 *  POST /invite/processInvite     {"inviteId":"act3autochess","inviteType":"ACTIVITY","fromUid":"295355900","fromIdx":4,"operate":0}
 *      → {"result":0,"playerDataDelta":{"modified":{"invite":{"ACTIVITY":{"act3autochess":{"inviteList":[]}}}},"deleted":{}}}
 * </pre>
 *
 * <p>接受（operate=0）/拒绝（operate=1）都从收件人列表移除；接受后客户端再调
 * {@code /autoChessPerm/joinTeam {activityId, teamId: msg[0]}} 加入发件人队伍。
 */
@RestController
@RequestMapping("/invite")
public class InviteController {

    private static final String DEFAULT_INVITE_ID = "act3autochess";
    private static final String DEFAULT_INVITE_TYPE = "ACTIVITY";

    private static Account auth(String secret, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret == null ? "" : secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return null;
        }
        return accounts.get(0);
    }

    private static String str(JSONObject body, String key, String def) {
        if (body == null) {
            return def;
        }
        String v = body.getString(key);
        return v == null || v.isEmpty() ? def : v;
    }

    /** 发件人当前队伍：优先存档 autochessPerm.seasons.&lt;act&gt;.team.teamId，退回房间表最近房间。 */
    private static String currentTeamId(Account account, String inviteId) {
        try {
            JSONObject user = JSON.parseObject(account.getUser());
            JSONObject ap = user == null ? null : user.getJSONObject("autochessPerm");
            JSONObject seasons = ap == null ? null : ap.getJSONObject("seasons");
            JSONObject season = seasons == null ? null : seasons.getJSONObject(inviteId);
            JSONObject team = season == null ? null : season.getJSONObject("team");
            String tid = team == null ? null : team.getString("teamId");
            if (tid != null && !tid.isEmpty()) {
                return tid;
            }
        } catch (Exception ignore) {
        }
        try {
            String tid = com.hypergryph.arknights.core.dao.autochessRoomDao.findTeamByUid(account.getUid());
            return tid == null ? "" : tid;
        } catch (Exception ignore) {
            return "";
        }
    }

    @PostMapping("/sendInvite")
    public JSONObject sendInvite(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 发送卫戍邀请 /invite/sendInvite " + jsonBody);
        JSONObject result = new JSONObject(true);
        Account account = auth(secret, response);
        if (account == null) {
            response.setStatus(401);
            result.put("result", 2);
            result.put("msg", "账户验证失败");
            return result;
        }
        String inviteId = str(jsonBody, "inviteId", DEFAULT_INVITE_ID);
        String inviteType = str(jsonBody, "inviteType", DEFAULT_INVITE_TYPE);
        String toUidStr = jsonBody == null ? null : jsonBody.getString("toUid");
        long fromUid = account.getUid();
        long toUid = 0L;
        try {
            toUid = Long.parseLong(toUidStr == null ? "" : toUidStr.trim());
        } catch (Exception ignore) {
        }
        String teamId = currentTeamId(account, inviteId);
        JSONArray msg = new JSONArray();
        if (teamId != null && !teamId.isEmpty()) {
            msg.add(teamId);
        }
        if (toUid > 0L) {
            int idx = com.hypergryph.arknights.core.dao.autochessInviteDao.nextIdx(toUid, inviteId, inviteType);
            long ts = System.currentTimeMillis() / 1000L;
            int n = com.hypergryph.arknights.core.dao.autochessInviteDao.add(
                    toUid, fromUid, inviteId, inviteType, idx, msg.toJSONString(), ts);
            ArknightsApplication.LOGGER.info("[invite] sendInvite from={} to={} invite={}/{} team={} idx={} 落库={}",
                    fromUid, toUid, inviteId, inviteType, teamId, idx, n);
        } else {
            ArknightsApplication.LOGGER.warn("[invite] sendInvite 无效 toUid={} from={}", toUidStr, fromUid);
        }
        result.put("result", 0);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    private static JSONArray inviteListJson(List<Map<String, Object>> rows) {
        JSONArray list = new JSONArray();
        if (rows == null) {
            return list;
        }
        for (Map<String, Object> r : rows) {
            if (r == null) {
                continue;
            }
            JSONObject e = new JSONObject(true);
            e.put("idx", r.get("fromIdx") instanceof Number ? ((Number) r.get("fromIdx")).intValue() : 0);
            e.put("ts", r.get("ts") instanceof Number ? ((Number) r.get("ts")).longValue() : 0L);
            JSONArray msg = new JSONArray();
            try {
                JSONArray parsed = JSON.parseArray(String.valueOf(r.get("msg")));
                if (parsed != null) {
                    msg = parsed;
                }
            } catch (Exception ignore) {
            }
            e.put("msg", msg);
            e.put("uid", String.valueOf(r.get("fromUid")));
            list.add(e);
        }
        return list;
    }

    private static JSONObject playerDeltaWithInviteList(String inviteType, String inviteId,
                                                        JSONArray list, boolean fullNode) {
        JSONObject node = new JSONObject(true);
        if (fullNode) {
            node.put("closeAccept", false);
            node.put("newInvite", false);
        }
        node.put("inviteList", list);
        JSONObject byId = new JSONObject(true);
        byId.put(inviteId, node);
        JSONObject byType = new JSONObject(true);
        byType.put(inviteType, byId);
        JSONObject invite = new JSONObject(true);
        invite.put(inviteType, byId);
        JSONObject modified = new JSONObject(true);
        modified.put("invite", invite);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        return delta;
    }

    @PostMapping("/refreshInviteList")
    public JSONObject refreshInviteList(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 刷新卫戍邀请 /invite/refreshInviteList " + jsonBody);
        Account account = auth(secret, response);
        if (account == null) {
            JSONObject err = new JSONObject(true);
            err.put("result", 2);
            err.put("msg", "账户验证失败");
            return err;
        }
        String inviteId = str(jsonBody, "inviteId", DEFAULT_INVITE_ID);
        String inviteType = str(jsonBody, "inviteType", DEFAULT_INVITE_TYPE);
        com.hypergryph.arknights.core.dao.autochessInviteDao.cleanup(7200L);
        List<Map<String, Object>> rows = com.hypergryph.arknights.core.dao.autochessInviteDao.listByToUid(
                account.getUid(), inviteId, inviteType);
        JSONArray list = inviteListJson(rows);
        JSONObject out = new JSONObject(true);
        out.put("playerDataDelta", playerDeltaWithInviteList(inviteType, inviteId, list, true));
        ArknightsApplication.LOGGER.info("[invite] refreshInviteList uid={} 待处理邀请={} teamIds={}",
                account.getUid(), list.size(), list.toJSONString());
        return out;
    }

    @PostMapping("/processInvite")
    public JSONObject processInvite(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 处理卫戍邀请 /invite/processInvite " + jsonBody);
        JSONObject result = new JSONObject(true);
        Account account = auth(secret, response);
        if (account == null) {
            response.setStatus(401);
            result.put("result", 2);
            result.put("msg", "账户验证失败");
            return result;
        }
        String inviteId = str(jsonBody, "inviteId", DEFAULT_INVITE_ID);
        String inviteType = str(jsonBody, "inviteType", DEFAULT_INVITE_TYPE);
        long fromUid = 0L;
        try {
            fromUid = Long.parseLong(str(jsonBody, "fromUid", "0").trim());
        } catch (Exception ignore) {
        }
        int fromIdx = jsonBody == null ? 0 : jsonBody.getIntValue("fromIdx");
        int operate = jsonBody == null ? 0 : jsonBody.getIntValue("operate");
        int removed = 0;
        if (fromUid > 0L) {
            removed = com.hypergryph.arknights.core.dao.autochessInviteDao.remove(
                    account.getUid(), fromUid, fromIdx, inviteId, inviteType);
        }
        List<Map<String, Object>> rows = com.hypergryph.arknights.core.dao.autochessInviteDao.listByToUid(
                account.getUid(), inviteId, inviteType);
        JSONArray list = inviteListJson(rows);
        result.put("result", 0);
        result.put("playerDataDelta", playerDeltaWithInviteList(inviteType, inviteId, list, false));
        ArknightsApplication.LOGGER.info("[invite] processInvite uid={} from={} idx={} operate={} removed={} 剩余={}",
                account.getUid(), fromUid, fromIdx, operate, removed, list.size());
        return result;
    }
}
