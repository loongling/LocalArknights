package com.hypergryph.arknights.app;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.util.DigestUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.*;

@RestController
@RequestMapping("/api")
public class api {
    private static final Logger logger = LoggerFactory.getLogger(api.class);
    private static String Key = "IxMMveJRWsxStJgX";

    @GetMapping("/gate/meta/Android")
    public Map<String, Object> prodGateMeta(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求网关信息 /api/gate/meta/Android");

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("preAnnounceId", "478");
        response.put("actived", true);
        response.put("preAnnounceType", 2);

        return response;
    }

    @GetMapping("/gate/meta/Windows")
    public Map<String, Object> prodGateMateW(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);

        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求网关信息 /api/gate/meta/Windows");
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("preAnnounceId", "528");
        response.put("actived", true);
        response.put("preAnnounceType", 2);

        return response;
    }

    @GetMapping("/game/get_latest")
    public Map<String, Object> getLatestGameInfo(@RequestParam Map<String, String> params) {
        logger.info("请求最新游戏信息: /api/game/get_latest");
        String platform = params == null ? null : params.get("platform");
        // platform 缺省或未知时回落到 android，避免 getJSONObject(null/未知) 触发 500
        JSONObject versionCfg = ArknightsApplication.serverConfig.getJSONObject("version");
        if (versionCfg == null) {
            versionCfg = new JSONObject();
        }
        JSONObject platCfg = platform == null || platform.isEmpty() ? null : versionCfg.getJSONObject(platform);
        if (platCfg == null) {
            platCfg = versionCfg.getJSONObject("android");
        }
        String clientVersion = platCfg == null ? "" : platCfg.getString("clientVersion");
        ArknightsApplication.LOGGER.debug("[get_latest] platform={} clientVersion={}", platform, clientVersion);
        String funcVer = ArknightsApplication.serverConfig.getString("clientFuncVer");
        String file_path = ArknightsApplication.serverConfig.getString("file_path");

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("action", 0);
        response.put("version", funcVer);
        response.put("request_version", funcVer);

        Map<String, Object> pkg = new LinkedHashMap<>();
        pkg.put("packs", "[]");
        pkg.put("total_size", "0");
        pkg.put("file_path", file_path);
        pkg.put("url", "");
        pkg.put("md5", "");
        pkg.put("package_size", "0");
        pkg.put("file_id", "0");
        pkg.put("sub_channel", "1");
        pkg.put("game_files_md5", "109903ea32fc4d71b6b9541bc0b5f9f0");

        response.put("pkg", pkg);
        response.put("patch", null);
        response.put("state", 0);
        response.put("launcher_action", 0);
        return response;
    }

    @GetMapping("/remote_config/1/prod/default/{os}/remote_config")
    public Map<String, Object> akSdkConfig(HttpServletRequest request, @PathVariable String os) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求 SDK 配置信息: /api/remote_config/1/prod/default/{os}/remote_config");
        return ArknightsApplication.serverConfig.getJSONObject("remote");
    }

    /**
     * 安卓端启动期会请求 {@code /api/remote_config/101/prod/default/{os}/ak_sdk_config}，
     * 官服返回 {@code {"report_device_info":10000}}；之前未实现 → 404 会被 GlobalExceptionHandler 当游戏接口处理并刷日志。
     */
    @GetMapping("/remote_config/101/prod/default/{os}/ak_sdk_config")
    public JSONObject akSdkConfig101(HttpServletRequest request, @PathVariable String os) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求 SDK 配置信息: /api/remote_config/101/prod/default/" + os + "/ak_sdk_config");
        JSONObject out = new JSONObject(true);
        out.put("report_device_info", 10000);
        return out;
    }

    @RequestMapping(
            value = {"/remote_config/1/prod/default/{os}/network_config", "/remote_config/1/prod/bilibili/{os}/network_config"})
    public JSONObject NetworkConfig(HttpServletRequest request, @PathVariable String os) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /remote_config/1/prod/default/{os}/network_config");
        JSONObject server_network = ArknightsApplication.serverConfig.getJSONObject("network");
        JSONObject hgRaw = server_network.getJSONObject("configs").getJSONObject(server_network.getString("funcVer")).getJSONObject("network");
        // 深拷贝后展开 {server}/{port}，避免污染共享的 serverConfig
        JSONObject hg_network = JSONObject.parseObject(hgRaw.toJSONString());
        com.hypergryph.arknights.core.function.resolveConfig.expandNetwork(hg_network);
        JSONObject network = new JSONObject(true);
        network.put("an", hg_network.getString("an"));
        network.put("as", hg_network.getString("as"));
        network.put("gs", hg_network.getString("gs"));
        network.put("hu", hg_network.getString("hu"));
        network.put("hv", hg_network.getString("hv"));
        network.put("of", hg_network.getString("of"));
        network.put("sl", hg_network.getString("sl"));
        network.put("u8", hg_network.getString("u8"));
        network.put("pkgAd", hg_network.getString("pkgAd"));
        network.put("prean", hg_network.getString("prean"));
        network.put("devsdk", hg_network.getBoolean("devsdk"));
        network.put("pkgIOS", hg_network.getString("pkgIOS"));
        network.put("configVer", server_network.getString("configVer"));
        network.put("funcVer", server_network.getString("funcVer"));
        network.put("secure", hg_network.getBoolean("secure"));
        return network;
    }

    @GetMapping("/remote_config/104/prod-download/default/Android/download-remote-config")
    public JSONObject downloadRemoteConfig(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /api/remote_config/104/prod-download/default/Android/download-remote-config");
        JSONObject result = new JSONObject();
        result.put("use-assets", false);
        return result;
    }

    @GetMapping("/game/get_latest_game_info")
    public JSONObject getLatestGameInfo(HttpServletRequest request, @RequestParam Map<String, String> params) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /api/game/get_latest_game_info");
        String platform = params.get("platform");
        // platform 缺省/未知时回落 android（与 /api/game/get_latest 一致），避免 getJSONObject(null/未知) 触发 500
        JSONObject versionCfg = ArknightsApplication.serverConfig.getJSONObject("version");
        if (versionCfg == null) {
            versionCfg = new JSONObject();
        }
        JSONObject platCfg = platform == null || platform.isEmpty() ? null : versionCfg.getJSONObject(platform);
        if (platCfg == null) {
            platCfg = versionCfg.getJSONObject("android");
        }
        if (platCfg == null) {
            platCfg = versionCfg.getJSONObject("Android");
        }
        String clientVersion = platCfg == null ? "" : platCfg.getString("clientVersion");
        String funcVer = ArknightsApplication.serverConfig.getString("clientFuncVer");

        JSONObject response = new JSONObject();
        response.put("action", 0);
        response.put("version", funcVer);
        response.put("update_type", 0);

        JSONObject update_info = new JSONObject();
        update_info.put("patch", null);
        update_info.put("custom_info", "");
        update_info.put("source_package", null);

        JSONObject packageA = new JSONObject();
        packageA.put("packs", new JSONArray());
        packageA.put("total_size", "0");
        packageA.put("file_path", "");
        packageA.put("url", "");
        packageA.put("md5", "");
        packageA.put("package_size", "0");
        packageA.put("file_id", "1");
        packageA.put("sub_channel", "1");
        packageA.put("game_files_md5", "");
        update_info.put("package", packageA);

        response.put("update_info", update_info);
        response.put("client_version", clientVersion);
        response.put("state", 0);
        response.put("preload_action", 0);
        JSONObject preload_info = new JSONObject();
        preload_info.put("res_version", "");
        preload_info.put("res_game_version", "");
        preload_info.put("package_size", "0");
        preload_info.put("total_size", "0");
        preload_info.put("patches", new JSONArray());
        preload_info.put("cd_key", "");
        preload_info.put("source_res_version", "");
        response.put("preload_info", preload_info);
        return response;
    }

    //B站API
    @PostMapping(
            value = {"/pcg/otp/send"},
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject BiliOTP(@RequestBody(required = false) String rawBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求B站发送验证码 /api/pcg/otp/send content-type=" + request.getContentType());
        // 2027-01-02 B站 PC SDK 发的是 application/x-www-form-urlencoded（不是 JSON），
        // 用 @RequestBody JSONObject 会 HttpMediaTypeNotSupportedException 500 → 这里按原始字符串收下 body
        String body = rawBody == null ? "" : rawBody;
        ArknightsApplication.LOGGER.info("Received body: " + body);
        long now = System.currentTimeMillis();
        JSONObject result = new JSONObject();
        String reqId = UUID.randomUUID().toString().replace("-", "");
        result.put("request-id", reqId);
        result.put("request_id", reqId);
        result.put("ts", now);
        result.put("timestamp", now);
        result.put("code", 200006);
        result.put("message", "本地服不支持验证码登录");
        return result;
    }

    @PostMapping(
            value = {"/pcg/rsa"},
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject BiliRSAReq(@RequestBody(required = false) String rawBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求B站请求RSA公钥 /api/pcg/rsa content-type=" + request.getContentType());
        // 2027-01-02 B站 PC SDK 发的是 application/x-www-form-urlencoded（不是 JSON），
        // 用 @RequestBody JSONObject 会 HttpMediaTypeNotSupportedException 500 → 这里按原始字符串收下 body
        String body = rawBody == null ? "" : rawBody;
        ArknightsApplication.LOGGER.info("Received body: " + body);
        long now = System.currentTimeMillis();
        JSONObject result = new JSONObject();
        String reqId = UUID.randomUUID().toString().replace("-", "");
        result.put("request-id", reqId);
        result.put("request_id", reqId);
        result.put("ts", now);
        result.put("timestamp", now);
        result.put("code", 0);
        result.put("hash", "loongling");
        result.put("rsa_key", "-----BEGIN PUBLIC KEY-----\nMIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQC8hlN1XEz2eak9S0nzg7Yi5jPO\nR7sjWRiFri8H7gZE84BTDoaWXPv1gTXTD2oO1vGx2UVexG/uHzPGktEhV39o5xVM\nHLYjPuoyfZYYYMgRW1Gm6892m9ZV58A3xrbYgvLiPJslkyjjKzvm1GJi3a5h8Mpu\nyKtznhaM1mqlL9z8JwIDAQAB\n-----END PUBLIC KEY-----");
        return result;
    }

    @PostMapping(
            value = {"/pcg/login"},
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject BiliPassLogin(@RequestBody(required = false) String rawBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求B站密码登录 /api/pcg/login content-type=" + request.getContentType());
        // 2027-01-02 B站 PC SDK 发的是 application/x-www-form-urlencoded（不是 JSON），
        // 用 @RequestBody JSONObject 会 HttpMediaTypeNotSupportedException 500 → 这里按原始字符串收下 body
        String body = rawBody == null ? "" : rawBody;
        ArknightsApplication.LOGGER.info("Received body: " + body);
        // 2027-01-02：从 form body 里取 user_id + pwd（pwd 是 URL 编码的 Base64，用下面硬编码的 RSA 私钥解密，
        String userId = biliFormValue(body, "user_id");
        String password = null;
        try {
            String pwdEncoded = biliFormValue(body, "pwd");
            if (pwdEncoded != null && !pwdEncoded.isEmpty()) {
                password = biliDecryptPwd(pwdEncoded);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[/" + clientIp + "] /api/pcg/login pwd 解密失败: " + e);
        }
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /api/pcg/login user_id=" + userId + " password=" + password);
        List<Account> accounts = userDao.LoginAccount(userId, DigestUtils.md5DigestAsHex((password + Key).getBytes()));

        JSONObject result = new JSONObject();
        long now = System.currentTimeMillis();
        String reqId = UUID.randomUUID().toString().replace("-", "");
        result.put("request-id", reqId);
        result.put("request_id", reqId);
        result.put("ts", now);
        result.put("timestamp", now);
        if (accounts.size() != 1) {
            response.setStatus(400);
            return result;
        }

        Account user = accounts.get(0);
        String token = user.getSecret();
        JSONObject userdata = JSONObject.parseObject(user.getUser());
        String uname = userdata.getJSONObject("status").getString("nickName");
        long  uid = user.getUid();
        result.put("code", 0);
        String Url = ArknightsApplication.serverConfig.getJSONObject("server").getString("url") + ":" + ArknightsApplication.serverConfig.getJSONObject("server").getString("http") + "/loongling/localark/avatar/loongling.jpg";
        result.put("access_key", token);
        result.put("game_open_id", null);
        result.put("uid", uid);
        result.put("game_open_id_enable", false);
        result.put("expires", 2082898439);
        result.put("uname", uname);
        result.put("face", Url);
        result.put("s_face", Url);
        result.put("is_real_name", 1);
        result.put("is_need_real_name", 0);
        result.put("user_limit_status", 0);
        result.put("limit_alert_message", "");
        return result;
    }

    // ── 2027-01-02：/api/pcg/login 的 pwd 解密（B站 PC SDK：/api/pcg/rsa 返回的公钥对应的私钥）────────────
    // pwd（form 值，URL 编码）= Base64( RSA_PKCS1_v1_5( salt + 明文密码 ) )，salt = /api/pcg/rsa 返回的 hash。
    private static final String BILI_LOGIN_RSA_PRIVATE_KEY =
            "MIICWwIBAAKBgQC8hlN1XEz2eak9S0nzg7Yi5jPOR7sjWRiFri8H7gZE84BTDoaW"
                    + "XPv1gTXTD2oO1vGx2UVexG/uHzPGktEhV39o5xVMHLYjPuoyfZYYYMgRW1Gm6892"
                    + "m9ZV58A3xrbYgvLiPJslkyjjKzvm1GJi3a5h8MpuyKtznhaM1mqlL9z8JwIDAQAB"
                    + "AoGAcm6GkiIohSNr2sysYqd8EsrwfzGDIf2eqOYFniaYn5m+NqwGfZaLSYXYifg9"
                    + "RCysIGvlc5SA7GT8JHhRgI9/wb5jNlNyV929ShXL6c+y6lrJrGrkx6pDnTtMpeAv"
                    + "gd1lubVu3x4xsto5l5ipqAWvlUi3SuA6X9HUNdQNefpRm4ECQQDf9JWliJwrn0+O"
                    + "H+YQeLpR29toqk9DHKssZ/HaXd40O0rDW9y4xMpoqi7bvbln3MHC176tLkFEa4RU"
                    + "MKEXasvRAkEA13/tH6BdgI7fALiwhvRhvAd/VtymIUhUepEg8/VLDZFfBxr1rNlR"
                    + "L6In4ZIZDeB8N3Fj/hwf+C8+g0lYTCnedwJACnoszhO4CqpnVGTVpIuhW9cHSrw8"
                    + "/QzITUmHnQmrLZJgiwcvKk26km7zxj/3/o3rWqwxNXTmhMbq5+1me+v5IQJAUcV1"
                    + "EN8lG7ca34c1VMA+pb6ijy9CyrZLeAbB3lBhnlBfIq8UMfZ0XALH50wsvZtFBzS7"
                    + "oJzDdMVYjzCxlJT+mQJAI9fTfCFuhejHewWPTnKuv13ul44O0o+h/FSlghkpDa/Y"
                    + "cKyG7uB9QH4CsMjZF/QqX/o2r1ns+KdulI2eA9OrgA==";
    private static final String BILI_LOGIN_PWD_SALT = "loongling";

    /**
     * form-urlencoded body 里取一个字段（已 URL 解码）。
     */
    private static String biliFormValue(String body, String key) {
        if (body == null) return null;
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            if (!key.equals(k)) continue;
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                return java.net.URLDecoder.decode(v, "UTF-8");
            } catch (Exception e) {
                return v;
            }
        }
        return null;
    }

    /**
     * 已 URL 解码的 pwd（Base64）→ RSA/ECB/PKCS1Padding 解密 → 去掉 salt → 明文密码。
     */
    private static String biliDecryptPwd(String urlDecodedPwd) throws Exception {
        byte[] cipherBytes = java.util.Base64.getDecoder().decode(urlDecodedPwd.replace(' ', '+'));
        String b64 = BILI_LOGIN_RSA_PRIVATE_KEY.replaceAll("\\s", "");
        byte[] pkcs1 = java.util.Base64.getDecoder().decode(b64);
        java.security.PrivateKey key = java.security.KeyFactory.getInstance("RSA")
                .generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(biliPkcs1ToPkcs8(pkcs1)));
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key);
        String plain = new String(cipher.doFinal(cipherBytes), java.nio.charset.StandardCharsets.UTF_8);
        return plain.replace(BILI_LOGIN_PWD_SALT, "");
    }

    private static byte[] biliDerWrap(byte tag, byte[] body) {
        int n = body.length;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(tag);
        if (n < 0x80) out.write(n);
        else if (n <= 0xFF) {
            out.write(0x81);
            out.write(n);
        } else {
            out.write(0x82);
            out.write(n >> 8);
            out.write(n & 0xFF);
        }
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    /**
     * PKCS#1 RSAPrivateKey DER → PKCS#8 PrivateKeyInfo DER（Java KeyFactory 要 PKCS#8）。
     */
    private static byte[] biliPkcs1ToPkcs8(byte[] pkcs1) {
        byte[] version = new byte[]{0x02, 0x01, 0x00};
        byte[] algId = new byte[]{0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7,
                0x0d, 0x01, 0x01, 0x01, 0x05, 0x00};
        byte[] octet = biliDerWrap((byte) 0x04, pkcs1);
        java.io.ByteArrayOutputStream inner = new java.io.ByteArrayOutputStream();
        inner.write(version, 0, version.length);
        inner.write(algId, 0, algId.length);
        inner.write(octet, 0, octet.length);
        return biliDerWrap((byte) 0x30, inner.toByteArray());
    }

    @PostMapping(
            value = {"/pcg/auto.login"},
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject BiliAutoLogin(@RequestBody(required = false) String rawBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求B站自动登录 /api/pcg/auto.login content-type=" + request.getContentType());
        // 2027-01-02 B站 PC SDK 发的是 application/x-www-form-urlencoded（不是 JSON），
        // 用 @RequestBody JSONObject 会 HttpMediaTypeNotSupportedException 500 → 这里按原始字符串收下 body
        String body = rawBody == null ? "" : rawBody;
        ArknightsApplication.LOGGER.info("Received body: " + body);
        long now = System.currentTimeMillis();
        JSONObject result = new JSONObject();
        List<Account> accounts = userDao.queryAccountBySecret(biliFormValue(body, "access_key"));
        if (accounts.size() != 1) {
            response.setStatus(400);
            return result;
        }
        Account user = accounts.get(0);
        JSONObject userdata = JSONObject.parseObject(user.getUser());
        String uname = userdata.getJSONObject("status").getString("nickName");
        String reqId = UUID.randomUUID().toString().replace("-", "");
        result.put("request-id", reqId);
        result.put("request_id", reqId);
        result.put("ts", now);
        result.put("timestamp", now);
        result.put("code", 0);
        String Url = ArknightsApplication.serverConfig.getJSONObject("server").getString("url") + ":" + ArknightsApplication.serverConfig.getJSONObject("server").getString("http") + "/loongling/localark/avatar/loongling.jpg";
        result.put("uname", uname);
        result.put("face", Url);
        return result;
    }


    @PostMapping(
            value = {"/pcg/qrcode/login/generate"},
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject BiliLoginQRCode(@RequestBody(required = false) String rawBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求B站登录二维码 /api/pcg/qrcode/login/generate content-type=" + request.getContentType());
        String body = rawBody == null ? "" : rawBody;
        ArknightsApplication.LOGGER.info("Received body: " + body);
        long now = System.currentTimeMillis();
        JSONObject result = new JSONObject();
        String reqId = UUID.randomUUID().toString().replace("-", "");
        result.put("request-id", reqId);
        result.put("request_id", reqId);
        result.put("ts", now);
        result.put("timestamp", now);
        result.put("code", 0);
        result.put("ticket", "loongling34634273010029");
        JSONObject app = new JSONObject();
        app.put("app_name", "bilibili客户端");
        app.put("app_icon_url", "https://pkg.biligame.com/tool/game/img/11010/bilibili_40.png");
        app.put("app_type", 1);
        JSONArray support_app_list = new JSONArray();
        support_app_list.add(app);
        support_app_list.add(new JSONObject());
        result.put("support_app_list", support_app_list);
        result.put("redirect_url", "https://www.bilibili.com/video/BV1GJ411x7h7?vd_source=20f25237f2fb61a571818a58c8769fc9");
        result.put("game_base_id", 117664);
        result.put("polymer_qrcode_switch", true);
        return result;
    }

    @GetMapping("/external/country/list")
    public JSONObject BiliCountryList(@RequestBody(required = false) String rawBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求B站国家列表 /api/external/country/list content-type=" + request.getContentType());
        String body = rawBody == null ? "" : rawBody;
        ArknightsApplication.LOGGER.info("Received body: " + body);
        long now = System.currentTimeMillis();
        JSONObject result = new JSONObject();
        String reqId = UUID.randomUUID().toString().replace("-", "");
        result.put("request-id", reqId);
        result.put("request_id", reqId);
        result.put("ts", now);
        result.put("timestamp", now);
        result.put("code", 0);
        JSONObject data = new JSONObject();
        JSONArray country_list = new JSONArray();
        JSONObject China = new JSONObject();
        China.put("cname", "中国大陆");
        China.put("country_id", 86);
        China.put("id", 1);
        JSONObject CNHK = new JSONObject();
        CNHK.put("cname", "中国香港特别行政区");
        CNHK.put("country_id", 852);
        CNHK.put("id", 4);
        JSONObject CNMC = new JSONObject();
        CNMC.put("cname", "中国澳门特别行政区");
        CNMC.put("country_id", 853);
        CNMC.put("id", 2);
        JSONObject CNTW = new JSONObject();
        CNTW.put("cname", "中国台湾");
        CNTW.put("country_id", 886);
        CNTW.put("id", 3);
        country_list.add(China);
        country_list.add(CNHK);
        country_list.add(CNMC);
        country_list.add(CNTW);
        data.put("country_list", country_list);
        result.put("data", data);
        return result;
    }
}
