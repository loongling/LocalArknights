package com.hypergryph.arknights.game;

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
 * 主页背景（old6/01）。
 *
 * <p>客户端路由 {@code /background/setBackground}，请求字段是<b>大写的 {@code bgID}</b>
 * （IL2CPP dump：{@code Torappu.Network.ServiceCode::SET_BACK_GROUND = "/background/setBackground"}）。
 *
 * <p>存档结构（官服 syncData 实测）：{@code background = {selected, bgs: {<bgId>: {unlock: ts}}}}，
 * 只允许选择 {@code bgs[bgID].unlock > 0} 的背景。
 */
@RestController
@RequestMapping({"/background"})
public class background {
    public background() {
    }

    private static JSONObject errorOf(String message) {
        JSONObject bad = new JSONObject(true);
        bad.put("result", 1);
        bad.put("error", message);
        return bad;
    }

    private static JSONObject deltaOf(JSONObject backgroundDelta) {
        JSONObject modified = new JSONObject(true);
        modified.put("background", backgroundDelta);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(value = {"/setBackground"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setBackground(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /background/setBackground");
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
        // 请求字段：大写 bgID 为准，兼容历史小写写法
        String bgId = jsonBody == null ? null : jsonBody.getString("bgID");
        if (bgId == null || bgId.isEmpty()) {
            bgId = jsonBody == null ? null : jsonBody.getString("bgId");
        }
        if (bgId == null || bgId.isEmpty()) {
            return errorOf("bgID 不能为空");
        }
        final String bgIdFinal = bgId;
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            // 锁内重读
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject background = userData.getJSONObject("background");
            if (background == null) {
                background = new JSONObject(true);
                userData.put("background", background);
            }
            JSONObject bgs = background.getJSONObject("bgs");
            if (bgs == null) {
                bgs = new JSONObject(true);
                background.put("bgs", bgs);
            }
            JSONObject owned = bgs.getJSONObject(bgIdFinal);
            if (owned == null || owned.getIntValue("unlock") <= 0) {
                return errorOf("背景未解锁: " + bgIdFinal);
            }
            background.put("selected", bgIdFinal);
            userDao.setUserData(uid, userData);
            JSONObject backgroundDelta = new JSONObject(true);
            backgroundDelta.put("selected", bgIdFinal);
            ArknightsApplication.LOGGER.info("[background] 切换主页背景为 {}", bgIdFinal);
            return deltaOf(backgroundDelta);
        }
    }
}
