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
 * CG 收藏（图鉴回顾）模块。
 * <p>
 * 契约来自 B 服抓包 captures/2612101941：
 * <pre>
 * POST /cg/getCgCollection    {}          → {"cgList":[], "playerDataDelta":{"modified":{},"deleted":{}}}
 * POST /cg/addCgCollection    {"cgId"}    → {"cgList":["50_i25"], …}
 * POST /cg/removeCgCollection {"cgId"}    → {"cgList":[], …}
 * </pre>
 * 官服响应里 {@code playerDataDelta.modified} 为空 —— 说明收藏列表不落在玩家存档的公开节点里，
 * 客户端只认响应体的 {@code cgList}。这里把列表存到 {@code userData.cgCollection}（私有节点），
 * 并在 {@code modified.cgCollection} 一并下发（多带无害，便于客户端/调试核对）。
 */
@RestController
@RequestMapping("/cg")
public class cg {

    private static JSONArray collectionOf(JSONObject userData) {
        JSONArray list = userData.getJSONArray("cgCollection");
        if (list == null) {
            list = new JSONArray();
            userData.put("cgCollection", list);
        }
        return list;
    }

    private static JSONObject buildResult(JSONArray list, boolean withDelta) {
        JSONObject result = new JSONObject(true);
        result.put("cgList", list);
        JSONObject modified = new JSONObject(true);
        JSONObject deleted = new JSONObject(true);
        if (withDelta) {
            modified.put("cgCollection", list);
        }
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", deleted);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    @PostMapping(value = {"/getCgCollection"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getCgCollection(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /cg/getCgCollection");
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
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }
        JSONObject userData = JSONObject.parseObject(account.getUser());
        return buildResult(collectionOf(userData), false);
    }

    @PostMapping(value = {"/addCgCollection"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject addCgCollection(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        String cgId = jsonBody == null ? null : jsonBody.getString("cgId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /cg/addCgCollection cgId=" + cgId);
        JSONObject result = new JSONObject(true);
        if (cgId == null || cgId.isEmpty()) {
            result.put("result", 1);
            result.put("error", "cgId 不能为空");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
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
        JSONObject userData = JSONObject.parseObject(account.getUser());
        JSONArray list = collectionOf(userData);
        if (!list.contains(cgId)) {
            list.add(cgId);
            userDao.setUserData(account.getUid(), userData);
        }
        return buildResult(list, true);
    }

    @PostMapping(value = {"/removeCgCollection"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject removeCgCollection(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        String cgId = jsonBody == null ? null : jsonBody.getString("cgId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /cg/removeCgCollection cgId=" + cgId);
        JSONObject result = new JSONObject(true);
        if (cgId == null || cgId.isEmpty()) {
            result.put("result", 1);
            result.put("error", "cgId 不能为空");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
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
        JSONObject userData = JSONObject.parseObject(account.getUser());
        JSONArray list = collectionOf(userData);
        if (list.remove(cgId)) {
            userDao.setUserData(account.getUid(), userData);
        }
        return buildResult(list, true);
    }
}
