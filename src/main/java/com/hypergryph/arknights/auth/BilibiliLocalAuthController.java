package com.hypergryph.arknights.auth;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.core.dao.userDao;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user/auth/v1/bilibili_local")
public class BilibiliLocalAuthController {
    private final BilibiliLocalAuth bilibiliLocalAuth;

    public BilibiliLocalAuthController(BilibiliLocalAuth bilibiliLocalAuth) {
        this.bilibiliLocalAuth = bilibiliLocalAuth;
    }

    @PostMapping("/authorize")
    public Map<String, Object> authorize(@RequestBody JSONObject body, HttpServletRequest request) {
        String expiresAt = bilibiliLocalAuth.authorize(body.getString("localToken"), request.getRemoteAddr());
        if (expiresAt == null) {
            return failure("本地账号登录状态无效或账号不可用，请重新登录后授权");
        }
        long uid = userDao.queryUidBySecret(body.getString("localToken"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", 0);
        result.put("msg", "已选择本地账号作为 B 服登录存档");
        result.put("uid", uid);
        result.put("expiresAt", expiresAt);
        return result;
    }

    @PostMapping("/revoke")
    public Map<String, Object> revoke(@RequestBody JSONObject body, HttpServletRequest request) {
        boolean revoked = bilibiliLocalAuth.revoke(body.getString("localToken"), request.getRemoteAddr());
        if (!revoked) {
            return failure("当前本地账号没有可撤销的 B 服登录授权");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", 0);
        result.put("msg", "B 服登录授权已撤销");
        return result;
    }

    private Map<String, Object> failure(String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", 1);
        result.put("msg", message);
        return result;
    }
}
