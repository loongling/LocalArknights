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
 * 主页 UI 主题（old6/01 新建）。
 *
 * <p>客户端路由 {@code /homeTheme/change}（IL2CPP dump：
 * {@code Torappu.Network.ServiceCode::SET_THEME = "/homeTheme/change"}），请求字段 {@code themeId}。
 *
 * <p>存档结构（官服 syncData 实测）：{@code homeTheme = {selected, themes: {<themeId>: {unlock: ts}}}}，
 * 只允许选择 {@code themes[themeId].unlock > 0} 的主题。
 */
@RestController
@RequestMapping({"/homeTheme"})
public class homeTheme {
    public homeTheme() {
    }

    private static JSONObject errorOf(String message) {
        JSONObject bad = new JSONObject(true);
        bad.put("result", 1);
        bad.put("error", message);
        return bad;
    }

    private static JSONObject deltaOf(JSONObject homeThemeDelta) {
        JSONObject modified = new JSONObject(true);
        modified.put("homeTheme", homeThemeDelta);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(value = {"/change"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject change(@RequestHeader(value = "secret", required = false) String secret,
                             @RequestBody(required = false) JSONObject jsonBody,
                             HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /homeTheme/change");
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
        String themeId = jsonBody == null ? null : jsonBody.getString("themeId");
        if (themeId == null || themeId.isEmpty()) {
            themeId = jsonBody == null ? null : jsonBody.getString("themeID");
        }
        if (themeId == null || themeId.isEmpty()) {
            return errorOf("themeId 不能为空");
        }
        final String themeIdFinal = themeId;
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
            JSONObject homeTheme = userData.getJSONObject("homeTheme");
            if (homeTheme == null) {
                homeTheme = new JSONObject(true);
                userData.put("homeTheme", homeTheme);
            }
            JSONObject themes = homeTheme.getJSONObject("themes");
            if (themes == null) {
                themes = new JSONObject(true);
                homeTheme.put("themes", themes);
            }
            JSONObject owned = themes.getJSONObject(themeIdFinal);
            if (owned == null || owned.getIntValue("unlock") <= 0) {
                return errorOf("主题未解锁: " + themeIdFinal);
            }
            homeTheme.put("selected", themeIdFinal);
            userDao.setUserData(uid, userData);
            JSONObject homeThemeDelta = new JSONObject(true);
            homeThemeDelta.put("selected", themeIdFinal);
            ArknightsApplication.LOGGER.info("[homeTheme] 切换主页主题为 {}", themeIdFinal);
            return deltaOf(homeThemeDelta);
        }
    }
}
