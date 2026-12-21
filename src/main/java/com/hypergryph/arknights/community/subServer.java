package com.hypergryph.arknights.community;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/sub-server/communication-channel/api")
public class subServer {

    @GetMapping("/user-notice")
    public static JSONObject getUserNotice(@RequestParam Map<String, String> params,HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求社区频道用户红点提示 /sub-server/communication-channel/api/user-notice");
        JSONObject result = new JSONObject();
        JSONObject data = new JSONObject();
        // 红点：存在比上次 mark-read 更新的帖子（官服 005-01 初始 true，标记已读后 142/172/... 为 false）
        boolean redDot = false;
        try {
            com.alibaba.fastjson.JSONArray posts = loadPosts();
            if (posts != null && !posts.isEmpty()) {
                String latest = posts.getJSONObject(0).getString("id");
                String seen = readLastSeen();
                redDot = latest != null && !latest.equals(seen);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[community] 计算红点失败: " + e.getMessage());
        }
        data.put("redDot", redDot);
        result.put("data", data);
        result.put("code", 0);
        result.put("msg", "");
        return result;
    }

    @GetMapping("/emojis")
    public static JSONObject getEmojis(@RequestParam Map<String, String> params,HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求社区频道表情数据 /sub-server/communication-channel/api/emojis");
        JSONObject emojisA = ArknightsApplication.serverConfig.getJSONObject("subServerEmojis");
        JSONObject resolvedEmojiURL = new JSONObject(true);
        if (emojisA != null) {
            for (String shortcode : emojisA.keySet()) {
                resolvedEmojiURL.put(shortcode,
                        com.hypergryph.arknights.core.function.resolveConfig.expand(emojisA.getString(shortcode)));
            }
        }

        JSONObject data = new JSONObject(true);
        data.put("emojis", resolvedEmojiURL);

        JSONObject result = new JSONObject(true);
        result.put("code", 0);
        result.put("msg", "");
        result.put("data", data);
        return result;
    }

    @PostMapping(
            value = {"/auth/token"},
            produces = {"application/json;charset=UTF-8"}
    )
    public static JSONObject subServerEmojis(@RequestBody JSONObject JsonBody,HttpServletRequest request, HttpServletResponse response){
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求社区频道授权token /sub-server/communication-channel/api/auth/token");
        JSONObject result = new JSONObject();
        String token = JsonBody.getString("token");
        if (token == null || token.isEmpty()) {
            ArknightsApplication.LOGGER.warn("请求体中缺少 token");
            result.put("code", 1001);
            result.put("msg", "invalid token");
            return result;
        }

        List<Account> accounts = userDao.queryAccountBySecret(token);
        if (accounts.size() != 1) {
            ArknightsApplication.LOGGER.warn("无效的 token: " + token);
            result.put("code", 1001);
            result.put("msg", "invalid token");
            return result;
        }

        JSONObject data = new JSONObject();
        Long uid = ((Account) accounts.get(0)).getUid();
        // 官服实测（009-02）：accessToken = base64url("uid:exp") + "." + 43 位随机串；uid 为字符串
        long exp = System.currentTimeMillis() / 1000L + 7200L;
        String payload = uid + ":" + exp;
        String accessToken = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                + "." + randomUrlToken(32);
        data.put("accessToken", accessToken);
        data.put("uid", String.valueOf(uid));
        JSONObject UserSyncData = JSONObject.parseObject(accounts.get(0).getUser());
        String nickName = UserSyncData.getJSONObject("status").getString("nickName");
        String nickNumber =  UserSyncData.getJSONObject("status").getString("nickNumber");
        String nickname = nickName + "#" + nickNumber;
        data.put("nickname", nickname);
        data.put("expiresIn", 7200);
        result.put("data", data);
        result.put("code", 0);
        result.put("msg", "");
        return result;
    }

    @GetMapping("/categories")
    public static JSONObject getCategories(@RequestParam Map<String, String> params,
                                           @RequestBody(required = false) JSONObject JsonBody,
                                           HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求社区频道类别分类 /sub-server/communication-channel/api/categories");
        ArknightsApplication.LOGGER.info("categories接受的Param:" + params);
        ArknightsApplication.LOGGER.info("categories接受的JsonBody:" + JsonBody);
        JSONObject result = new JSONObject();
        JSONObject data = new JSONObject();
        data.put("categories", new JSONArray());
        result.put("data", data);
        result.put("code", 0);
        result.put("msg", "");
        return result;
    }

    private static com.alibaba.fastjson.JSONArray postCache;
    private static long postCacheMtime;

    private static com.alibaba.fastjson.JSONArray loadPosts() {
        java.nio.file.Path p = java.nio.file.Paths.get(
                System.getProperty("user.dir"), "data", "community", "post.json");
        if (!java.nio.file.Files.exists(p)) {
            ArknightsApplication.LOGGER.warn("[community] 找不到帖子文件: " + p);
            return new com.alibaba.fastjson.JSONArray();
        }
        long mtime;
        try {
            mtime = java.nio.file.Files.getLastModifiedTime(p).toMillis();
        } catch (Exception e) {
            mtime = 0L;
        }
        if (postCache != null && mtime == postCacheMtime) {
            return postCache;
        }
        try {
            String text = new String(java.nio.file.Files.readAllBytes(p),
                    java.nio.charset.StandardCharsets.UTF_8);
            com.alibaba.fastjson.JSONArray arr =
                    com.alibaba.fastjson.JSON.parseArray(text);
            // 把 {server}/{port} 展开成真实地址
            expandDeep(arr);
            postCache = arr;
            postCacheMtime = mtime;
            ArknightsApplication.LOGGER.info("[community] 已加载帖子 " + arr.size() + " 篇");
            return arr;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[community] 帖子文件解析失败: " + e);
            return new com.alibaba.fastjson.JSONArray();
        }
    }

    private static void expandDeep(Object node) {
        if (node instanceof com.alibaba.fastjson.JSONObject) {
            com.alibaba.fastjson.JSONObject o = (com.alibaba.fastjson.JSONObject) node;
            for (String k : o.keySet()) {
                Object v = o.get(k);
                if (v instanceof String) {
                    String s = (String) v;
                    String e = com.hypergryph.arknights.core.function.resolveConfig.expand(s);
                    if (!e.equals(s)) {
                        o.put(k, e);
                    }
                } else {
                    expandDeep(v);
                }
            }
        } else if (node instanceof com.alibaba.fastjson.JSONArray) {
            for (Object v : (com.alibaba.fastjson.JSONArray) node) {
                expandDeep(v);
            }
        }
    }

    @GetMapping("/posts")
    public static JSONObject getPosts(@RequestParam Map<String, String> params,
                                      HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String category = params.get("category") == null ? "all" : params.get("category");
        int limit = 20;
        try {
            if (params.get("limit") != null) {
                limit = Integer.parseInt(params.get("limit").trim());
            }
        } catch (NumberFormatException ignore) {
        }
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求社区频道帖子 category="
                + category + " limit=" + limit);

        Long uid = currentUid(request);
        java.util.Set<String> liked = uid == null
                ? java.util.Collections.emptySet()
                : com.hypergryph.arknights.core.dao.communityDao.likePostSet(uid);

        com.alibaba.fastjson.JSONArray all = loadPosts();
        com.alibaba.fastjson.JSONArray out = new com.alibaba.fastjson.JSONArray();
        boolean onlyFav = "favorites".equalsIgnoreCase(category);
        for (int i = 0; i < all.size(); i++) {
            com.alibaba.fastjson.JSONObject p = all.getJSONObject(i);
            if (p == null) {
                continue;
            }
            String id = p.getString("id");
            boolean fav = id != null && liked.contains(id);
            if (onlyFav && !fav) {
                continue;
            }
            // 每篇单独拷一份，只改 isFavorited，避免污染缓存
            com.alibaba.fastjson.JSONObject copy =
                    com.alibaba.fastjson.JSON.parseObject(p.toJSONString());
            copy.put("isFavorited", fav);
            out.add(copy);
            if (out.size() >= limit) {
                break;
            }
        }

        JSONObject data = new JSONObject(true);
        data.put("posts", out);
        data.put("nextCursor", null);
        data.put("hasMore", false);

        JSONObject result = new JSONObject(true);
        result.put("code", 0);
        result.put("msg", "");
        result.put("data", data);
        return result;
    }

    @PostMapping("/posts/{postId}/favorite")
    public static JSONObject addFavorite(@PathVariable String postId,
                                         HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 收藏帖子 " + postId);
        Long uid = currentUid(request);
        if (uid == null) {
            return unauthorized();
        }
        com.hypergryph.arknights.core.dao.communityDao.addLikePost(uid, postId);
        return favorited(true);
    }

    @DeleteMapping("/posts/{postId}/favorite")
    public static JSONObject removeFavorite(@PathVariable String postId,
                                            HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 取消收藏帖子 " + postId);
        Long uid = currentUid(request);
        if (uid == null) {
            return unauthorized();
        }
        com.hypergryph.arknights.core.dao.communityDao.removeLikePost(uid, postId);
        return favorited(false);
    }

    /** 官服 011-02 新增：POST /posts/mark-read {"lastSeenId":"..."} → {"code":0,"data":{"ok":true},"msg":""} */
    @PostMapping("/posts/mark-read")
    public static JSONObject markRead(@RequestBody(required = false) JSONObject body,
                                      HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String lastSeenId = body == null ? null : body.getString("lastSeenId");
        Long uid = currentUid(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 社区频道标记已读 lastSeenId=" + lastSeenId + " uid=" + uid);
        if (lastSeenId != null && !lastSeenId.isEmpty()) {
            writeLastSeen(lastSeenId);
        }
        JSONObject data = new JSONObject(true);
        data.put("ok", true);
        JSONObject result = new JSONObject(true);
        result.put("code", 0);
        result.put("msg", "");
        result.put("data", data);
        return result;
    }

    private static String readLastSeen() {
        try {
            java.nio.file.Path p = communityStatePath();
            if (!java.nio.file.Files.exists(p)) {
                return null;
            }
            String txt = new String(java.nio.file.Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
            JSONObject o = JSONObject.parseObject(txt);
            return o == null ? null : o.getString("lastSeenId");
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeLastSeen(String lastSeenId) {
        try {
            java.nio.file.Path p = communityStatePath();
            java.nio.file.Files.createDirectories(p.getParent());
            JSONObject o = new JSONObject(true);
            o.put("lastSeenId", lastSeenId);
            o.put("ts", System.currentTimeMillis() / 1000L);
            java.nio.file.Files.write(p, o.toJSONString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[community] 写入已读状态失败: " + e.getMessage());
        }
    }

    private static java.nio.file.Path communityStatePath() {
        return java.nio.file.Paths.get(System.getProperty("user.dir"), "data", "community", "read.json");
    }

    private static String randomUrlToken(int bytes) {
        byte[] buf = new byte[bytes];
        new java.security.SecureRandom().nextBytes(buf);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    /** 解析新格式 accessToken：base64url("uid:exp") + "." + sig；过期/畸形返回 null */
    private static Long uidFromAccessToken(String token) {
        if (token == null || !token.contains(".")) {
            return null;
        }
        try {
            String payload = token.substring(0, token.indexOf('.'));
            byte[] raw = java.util.Base64.getUrlDecoder().decode(payload);
            String s = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            String[] parts = s.split(":");
            if (parts.length < 2) {
                return null;
            }
            long uid = Long.parseLong(parts[0].trim());
            long exp = Long.parseLong(parts[1].trim());
            if (exp + 60 < System.currentTimeMillis() / 1000L) {
                return null;
            }
            return uid;
        } catch (Exception e) {
            return null;
        }
    }

    private static Long currentUid(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        if (auth == null || auth.isEmpty()) {
            auth = request.getHeader("authorization");
        }
        if (auth == null) {
            return null;
        }
        String token = auth.trim();
        if (token.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = token.substring(7).trim();
        }
        if (token.isEmpty()) {
            return null;
        }
        // 新格式 accessToken（base64url("uid:exp").sig）；兼容旧格式（直接传 account secret）
        Long fromToken = uidFromAccessToken(token);
        if (fromToken != null) {
            return fromToken;
        }
        try {
            List<Account> accounts = userDao.queryAccountBySecret(token);
            if (accounts == null || accounts.size() != 1) {
                return null;
            }
            return accounts.get(0).getUid();
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("解析 Authorization 失败: " + e.getMessage());
            return null;
        }
    }

    private static JSONObject favorited(boolean v) {
        JSONObject data = new JSONObject(true);
        data.put("favorited", v);
        JSONObject result = new JSONObject(true);
        result.put("code", 0);
        result.put("msg", "");
        result.put("data", data);
        return result;
    }

    private static JSONObject unauthorized() {
        JSONObject result = new JSONObject(true);
        result.put("code", 1001);
        result.put("message", "invalid token");
        return result;
    }
}
