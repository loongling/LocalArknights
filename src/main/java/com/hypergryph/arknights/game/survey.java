package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/survey"})
public class survey {

    private static final Logger LOGGER = LogManager.getLogger();
    private static volatile JSONObject SURVEY_TABLE = null;

    private static JSONObject surveyTable() {
        if (SURVEY_TABLE == null) {
            synchronized (survey.class) {
                if (SURVEY_TABLE == null) {
                    try {
                        String path = System.getProperty("user.dir") + "/data/mail/survey_table.json";
                        SURVEY_TABLE = JSONObject.parseObject(
                                new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
                    } catch (Exception e) {
                        LOGGER.warn("[survey] 读取 survey_table.json 失败: {}", e.toString());
                        SURVEY_TABLE = new JSONObject(true);
                    }
                }
            }
        }
        return SURVEY_TABLE;
    }

    @PostMapping(value = {"/startSurvey"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject startSurvey(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject JsonBody,
                                  HttpServletResponse response,
                                  HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String surveyId = JsonBody == null ? null : JsonBody.getString("surveyId");
        LOGGER.info("[" + "/" + clientIp + "] /survey/startSurvey surveyId=" + surveyId);
        if (secret != null) {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts != null && accounts.size() == 1) {
                LOGGER.info("[survey] startSurvey 来自 uid={}", accounts.get(0).getUid());
            }
        }
        String url = null;
        JSONObject tbl = surveyTable();
        JSONArray list = tbl == null ? null : tbl.getJSONArray("surveys");
        if (list != null && surveyId != null) {
            for (int i = 0; i < list.size(); i++) {
                JSONObject s = list.getJSONObject(i);
                if (s != null && surveyId.equals(s.getString("surveyMailId"))) {
                    String u = s.getString("url");
                    if (u != null && !u.trim().isEmpty()) {
                        url = u.trim();
                    }
                    break;
                }
            }
        }
        if (url == null || url.isEmpty()) {
            String host = request.getServerName();
            int port = request.getServerPort();
            url = "http://" + (host == null ? "127.0.0.1" : host) + (port > 0 ? ":" + port : "") + "/gameBulletin";
        }
        JSONObject result = new JSONObject(true);
        result.put("url", url);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }
}
