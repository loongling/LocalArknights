package com.hypergryph.arknights.core.dao;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class communityDao {

    private communityDao() {
    }

    public static int insertTable() {
        String sql = "CREATE TABLE IF NOT EXISTS `community` (\n"
                + "  `uid`       BIGINT NOT NULL COMMENT '玩家 uid',\n"
                + "  `likePosts` TEXT   NULL     COMMENT '收藏/点赞过的帖子 id（JSON 数组）',\n"
                + "  PRIMARY KEY (`uid`)\n"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;";
        return ArknightsApplication.jdbcTemplate.update(sql);
    }

    public static List<String> likePosts(long uid) {
        String sql = "SELECT `likePosts` FROM `community` WHERE `uid` = ? LIMIT 1";
        List<String> rows = ArknightsApplication.jdbcTemplate.queryForList(sql, String.class, uid);
        if (rows.isEmpty()) {
            return new ArrayList<>();
        }
        return parse(rows.get(0));
    }

    public static Set<String> likePostSet(long uid) {
        return new LinkedHashSet<>(likePosts(uid));
    }

    public static boolean isLiked(long uid, String postId) {
        return postId != null && likePosts(uid).contains(postId);
    }

    public static int setLikePosts(long uid, List<String> postIds) {
        JSONArray arr = new JSONArray();
        if (postIds != null) {
            arr.addAll(postIds);
        }
        String sql = "INSERT INTO `community` (`uid`,`likePosts`) VALUES (?,?) "
                + "ON DUPLICATE KEY UPDATE `likePosts` = VALUES(`likePosts`)";
        return ArknightsApplication.jdbcTemplate.update(sql, uid, arr.toJSONString());
    }

    public static int addLikePost(long uid, String postId) {
        if (postId == null || postId.isEmpty()) {
            return 0;
        }
        List<String> cur = likePosts(uid);
        if (cur.contains(postId)) {
            return 0;
        }
        cur.add(postId);
        return setLikePosts(uid, cur);
    }

    public static int removeLikePost(long uid, String postId) {
        if (postId == null || postId.isEmpty()) {
            return 0;
        }
        List<String> cur = likePosts(uid);
        if (!cur.remove(postId)) {
            return 0;
        }
        return setLikePosts(uid, cur);
    }

    private static List<String> parse(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return out;
        }
        String t = text.trim();
        if (t.startsWith("[")) {
            try {
                JSONArray arr = JSON.parseArray(t);
                for (int i = 0; i < arr.size(); i++) {
                    String s = arr.getString(i);
                    if (s != null && !s.isEmpty()) {
                        out.add(s);
                    }
                }
                return out;
            } catch (Exception ignore) {
                // 脏数据走下面的逗号兜底
            }
        }
        for (String s : t.split(",")) {
            String v = s.trim().replace("\"", "");
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }
}
