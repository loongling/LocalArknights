package com.hypergryph.arknights.core.dao;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.core.pojo.SearchAssistCharList;
import com.hypergryph.arknights.core.pojo.SearchUidList;
import com.hypergryph.arknights.core.pojo.UserInfo;
import org.springframework.jdbc.core.BeanPropertyRowMapper;

import java.util.List;

public class userDao {
    public userDao() {
    }

    public static String queryPhoneBySecret(String secret) {
        String sql = "SELECT phone FROM account WHERE secret = ?";
        List<String> rows = ArknightsApplication.jdbcTemplate.queryForList(sql, String.class, secret);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static int queryUidBySecret(String secret) {
        String sql = "SELECT uid FROM account WHERE secret = ?";
        List<Integer> rows = ArknightsApplication.jdbcTemplate.queryForList(sql, Integer.class, secret);
        return rows.isEmpty() ? -1 : rows.get(0);
    }

    public static List<Account> queryAccountByUid(long uid) {
        String sql = "SELECT * FROM account WHERE uid = ?";
        BeanPropertyRowMapper<Account> rowMapper = new BeanPropertyRowMapper(Account.class);
        Object[] params = new Object[] { uid };
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    public static String queryUserJsonByUid(long uid) {
        String sql = "SELECT `user` FROM account WHERE uid = ?";
        List<String> rows = ArknightsApplication.jdbcTemplate.queryForList(sql, String.class, uid);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static List<Account> queryAccountBySecret(String secret) {
        String sql = "SELECT * FROM account WHERE secret = ?";
        BeanPropertyRowMapper<Account> rowMapper = new BeanPropertyRowMapper(Account.class);
        Object[] params = new Object[] { secret };
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    public static List<Account> queryAccountByPhone(String phone) {
        String sql = "SELECT * FROM account WHERE phone = ?";
        BeanPropertyRowMapper<Account> rowMapper = new BeanPropertyRowMapper(Account.class);
        Object[] params = new Object[] { phone };
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    public static List<SearchUidList> searchPlayer(String nickName, String nickNumber) {
        String sql = "SELECT uid as uid,user -> '$.status.level' as level FROM account  WHERE user -> '$.status.nickName' LIKE ? AND user -> '$.status.nickNumber' LIKE ?";
        BeanPropertyRowMapper<SearchUidList> rowMapper = new BeanPropertyRowMapper(SearchUidList.class);
        Object[] params = new Object[] { nickName, nickNumber };
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    public static List<UserInfo>queryUserInfo(long uid) {
        String sql = "SELECT uid as uid,user -> '$.status' as status, user -> '$.troop.chars' as chars, user -> '$.social.assistCharList' as socialAssistCharList,assistCharList as assistCharList,friend as friend FROM account WHERE uid = ?";
        BeanPropertyRowMapper<UserInfo> rowMapper = new BeanPropertyRowMapper(UserInfo.class);
        Object[] params = new Object[]{uid};
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    /**
     * 助战干员检索（old6/01 第 3 项）。
     *
     * <p>原实现没有 {@code LIMIT}：该查询会把每行整份 {@code troop.chars}（上千干员的大 JSON）
     * 全部拉回 JVM 且没有任何上限，全服扫描时极易 OOM。这里固定 {@code LIMIT 50}，
     * 助战列表本来也不需要全服结果。
     */
    public static List<SearchAssistCharList> SearchAssistCharList(String profession) {
        String sql = "SELECT uid as uid,user -> '$.status' as status, user -> '$.troop.chars' as chars, user -> '$.social.assistCharList' as socialAssistCharList, assistCharList -> ? as assistCharList FROM account WHERE assistCharList -> ? LIMIT 50";
        BeanPropertyRowMapper<SearchAssistCharList> rowMapper = new BeanPropertyRowMapper(SearchAssistCharList.class);
        Object[] params = new Object[]{profession, profession};
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    public static List<Account> LoginAccount(String phone, String password) {
        String sql = "SELECT * FROM account  WHERE `phone` = ? and `password` = ?";
        BeanPropertyRowMapper<Account> rowMapper = new BeanPropertyRowMapper(Account.class);
        Object[] params = new Object[]{phone, password};
        return ArknightsApplication.jdbcTemplate.query(sql, params, rowMapper);
    }

    public static int RegisterAccount(String phone, String password, String secret) {
        String sql = "INSERT INTO account (`phone`, `password`, `secret`, `user`, `mails`, `assistCharList`, `friend`, `ban`) VALUES (?, ?, ?, '{}', '[]', '{}', '{\"list\":[],\"request\":[]}', 0)";
        Object[] params = new Object[]{phone, password, secret};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static int resetPassword(String secret, String password) {
        String sql = "UPDATE account SET `password` = ? WHERE `secret` = ?";
        Object[] params = new Object[]{password, secret};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static int setAssistCharListData(Long uid, JSONObject assistCharList) {
        String sql = "UPDATE account SET assistCharList = ? WHERE uid = ?";
        Object[] params = new Object[]{JSON.toJSONString(assistCharList, new SerializerFeature[]{SerializerFeature.WriteMapNullValue, SerializerFeature.DisableCircularReferenceDetect}), uid};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static int setMailsData(Long uid, JSONArray mailsData) {
        String sql = "UPDATE account SET mails = ? WHERE uid = ?";
        Object[] params = new Object[]{JSON.toJSONString(mailsData, new SerializerFeature[]{SerializerFeature.WriteMapNullValue, SerializerFeature.DisableCircularReferenceDetect}), uid};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static int setUserData(Long uid, JSONObject userData) {
        String sql = "UPDATE account SET user = ? WHERE uid = ?";
        Object[] params = new Object[]{JSON.toJSONString(userData, new SerializerFeature[]{SerializerFeature.WriteMapNullValue, SerializerFeature.DisableCircularReferenceDetect}), uid};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static int setFriendData(Long uid, JSONObject friendData) {
        String sql = "UPDATE account SET friend = ? WHERE uid = ?";
        Object[] params = new Object[]{JSON.toJSONString(friendData, new SerializerFeature[]{SerializerFeature.WriteMapNullValue, SerializerFeature.DisableCircularReferenceDetect}), uid};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static int setBanStatus(int uid, int status) {
        String sql = "UPDATE account SET ban = ? WHERE uid = ?";
        Object[] params = new Object[]{JSON.toJSONString(status, new SerializerFeature[]{SerializerFeature.WriteMapNullValue, SerializerFeature.DisableCircularReferenceDetect}), uid};
        return ArknightsApplication.jdbcTemplate.update(sql, params);
    }

    public static String queryMysqlVersion() {
        String sql = "SELECT VERSION()";
        return (String) ArknightsApplication.jdbcTemplate.queryForObject(sql, String.class);
    }

    /**
     * 按昵称精确查 UID（old6/01 第 3 项）。
     *
     * <p>原 SQL 用 {@code ->} 取 JSON 值，返回的是带双引号的 JSON 串（{@code "昵称"}），
     * 与参数（裸昵称）永远不相等 → 查不到任何普通昵称。改用 {@code ->>} 解包成纯文本比较。
     */
    public static List queryNickName(String nickName) {
        String sql = "SELECT uid FROM account WHERE user ->> '$.status.nickName' = ?";
        Object[] params = new Object[]{nickName};
        return ArknightsApplication.jdbcTemplate.queryForList(sql, params);
    }

    public static String queryNickNameBySecret(String secret) {
        String sql = "SELECT `user` ->> '$.status.nickName' FROM account WHERE secret = ?";
        Object[] params = new Object[] { secret };
        return ArknightsApplication.jdbcTemplate.queryForObject(sql, String.class, secret);
    }

    public static List tableExists(String table_name) {
        String sql = "SHOW TABLES LIKE ?";
        Object[] params = new Object[]{table_name};
        return ArknightsApplication.jdbcTemplate.queryForList(sql, params);
    }

    public static int insertTable() {
        String sql = "\nSET NAMES utf8mb4;\nSET FOREIGN_KEY_CHECKS = 0;\nDROP TABLE IF EXISTS `account`;\nCREATE TABLE `account` (\n\t`uid` INT NOT NULL AUTO_INCREMENT,\n\t`phone` VARCHAR ( 255 ) CHARACTER \n\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n\t`password` VARCHAR ( 255 ) CHARACTER \n\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n\t`secret` VARCHAR ( 255 ) CHARACTER \n\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n\t`user` json NULL,\n\t`mails` json NULL,\n\t`assistCharList` json NULL,\n\t`friend` json NULL,\n\t`ban` INT NULL DEFAULT NULL,\n\tPRIMARY KEY USING BTREE ( `uid` ) \n) ENGINE = INNODB AUTO_INCREMENT = 3 CHARACTER \nSET = utf8mb4 COLLATE = utf8mb4_bin ROW_FORMAT = Dynamic;\nSET FOREIGN_KEY_CHECKS = 1;\nALTER TABLE account AUTO_INCREMENT = 10000000;";
        return ArknightsApplication.jdbcTemplate.update(sql);
    }

    /**
     * 多模式玩家搜索（客户端「添加好友」搜索框）。
     * <p>
     * 客户端的搜索请求体是 {@code {"param":{"nickName":"…","nickNumber":"…"},"type":0,…}}，
     * 用户可能输入：
     * <ul>
     *   <li>数字 UID：{@code 10000001}、{@code ID:10000001}、{@code UID:10000001}</li>
     *   <li>完整标签：{@code 夢#0919}（兼容全角 ＃）</li>
     *   <li>单独编号：{@code 0919}</li>
     *   <li>昵称 + 编号两个输入框</li>
     * </ul>
     * 原实现只做 {@code user -> '$.status.nickName' LIKE ?}：既匹配不到 UID，也拆不开「昵称#编号」，
     * 而且 {@code ->} 返回带双引号的 JSON 串并按 utf8mb4_bin 区分大小写。
     * 这里统一改用 {@code ->>} 解包、LOWER() 不区分大小写、转义 % 与 _，
     * 并**在 Java 内存里排序**（大 JSON 字段上做 ORDER BY 会撞 MySQL 默认 256KB sort_buffer）。
     */
    public static List<SearchUidList> searchPlayersSmart(String nickName, String nickNumber) {
        String name = nickName == null ? "" : nickName.trim();
        String number = nickNumber == null ? "" : nickNumber.trim();
        String sel = "SELECT uid as uid, user ->> '$.status.level' as level FROM account ";
        String notEmpty = " AND user ->> '$.status.nickName' IS NOT NULL AND user ->> '$.status.nickName' <> '' ";
        List<SearchUidList> rows = null;

        // 1) 数字 UID（兼容 ID:/UID: 前缀）
        String uidText = name.replaceFirst("(?i)^(id|uid)\\s*[:：]\\s*", "");
        if (uidText.matches("\\d{4,12}")) {
            try {
                long uid = Long.parseLong(uidText);
                rows = ArknightsApplication.jdbcTemplate.query(
                        sel + "WHERE uid = ? " + notEmpty,
                        new Object[]{uid}, new BeanPropertyRowMapper<>(SearchUidList.class));
            } catch (NumberFormatException ignored) {
            }
            if (rows != null && !rows.isEmpty()) {
                return sortByIdLevel(rows);
            }
        }

        // 2) 昵称#编号（半角 # 或全角 ＃）
        String tagName = null;
        String tagNumber = null;
        String combined = name.replace('＃', '#');
        int hash = combined.lastIndexOf('#');
        if (hash > 0 && hash < combined.length() - 1) {
            tagName = combined.substring(0, hash).trim();
            tagNumber = combined.substring(hash + 1).trim();
        }

        String sql;
        Object[] params;
        if (tagName != null && !tagName.isEmpty() && tagNumber.matches("\\d{1,6}")) {
            // 昵称精确 + 编号精确
            sql = sel + "WHERE LOWER(user ->> '$.status.nickName') = LOWER(?) "
                    + "AND user ->> '$.status.nickNumber' = ? " + notEmpty;
            params = new Object[]{tagName, tagNumber};
            rows = ArknightsApplication.jdbcTemplate.query(sql, params,
                    new BeanPropertyRowMapper<>(SearchUidList.class));
            if (rows != null && !rows.isEmpty()) {
                return sortByIdLevel(rows);
            }
        }

        // 3) 单独编号（4 位数字，且昵称框为空或也是数字编号）
        if (number.isEmpty() && name.matches("\\d{4,6}") && !name.matches("\\d{7,}")) {
            number = name;
            name = "";
        }
        if (name.isEmpty() && number.matches("\\d{1,6}")) {
            sql = sel + "WHERE user ->> '$.status.nickNumber' = ? " + notEmpty;
            rows = ArknightsApplication.jdbcTemplate.query(sql, new Object[]{number},
                    new BeanPropertyRowMapper<>(SearchUidList.class));
            if (rows != null && !rows.isEmpty()) {
                return sortByIdLevel(rows);
            }
        }

        // 4) 昵称模糊（不区分大小写）+ 可选编号模糊
        String likeName = "%" + escapeLike(name) + "%";
        if (number.isEmpty()) {
            sql = sel + "WHERE LOWER(user ->> '$.status.nickName') LIKE LOWER(?) " + notEmpty;
            params = new Object[]{likeName};
        } else {
            sql = sel + "WHERE LOWER(user ->> '$.status.nickName') LIKE LOWER(?) "
                    + "AND user ->> '$.status.nickNumber' LIKE ? " + notEmpty;
            params = new Object[]{likeName, "%" + escapeLike(number) + "%"};
        }
        rows = ArknightsApplication.jdbcTemplate.query(sql, params,
                new BeanPropertyRowMapper<>(SearchUidList.class));
        return sortByIdLevel(rows);
    }

    /** 转义 LIKE 通配符，避免用户输入 % / _ 把全表捞出来 */
    private static String escapeLike(String v) {
        if (v == null) {
            return "";
        }
        return v.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** 内存排序：等级降序、uid 升序（不在 SQL 层排序，避开大 JSON 字段的 sort_buffer 限制） */
    private static List<SearchUidList> sortByIdLevel(List<SearchUidList> rows) {
        if (rows == null) {
            return new java.util.ArrayList<>();
        }
        List<SearchUidList> out = new java.util.ArrayList<>(rows);
        out.sort((a, b) -> {
            int cmp = Long.compare(b.getLevel(), a.getLevel());
            if (cmp != 0) {
                return cmp;
            }
            return Long.compare(a.getUid(), b.getUid());
        });
        return out;
    }

}
