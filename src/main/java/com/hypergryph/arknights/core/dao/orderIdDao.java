package com.hypergryph.arknights.core.dao;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class orderIdDao {
    public  orderIdDao() {
    }

    /**
     * 取该账号最近一笔订单号（按 id 倒序，避免多单时取错或抛 IncorrectResultSizeDataAccessException）。
     */
    public static String queryOrderIdBtSecret(String secret) {
        if (secret == null || secret.isEmpty()) {
            return null;
        }
        String sql = "SELECT order_id FROM orders WHERE secret = ? ORDER BY id DESC LIMIT 1";
        List<String> list = ArknightsApplication.jdbcTemplate.queryForList(sql, String.class, secret);
        return list.isEmpty() ? null : list.get(0);
    }

    public static JSONObject queryAllByOrderId(String order_id) {
        if (order_id == null || order_id.isEmpty()) {
            return null;
        }
        String sql = "SELECT * FROM orders WHERE order_id = ? ORDER BY id DESC LIMIT 1";
        List<Map<String, Object>> list = ArknightsApplication.jdbcTemplate.queryForList(sql, order_id);
        if (list.isEmpty()) {
            return null;
        }
        return new JSONObject(list.get(0));
    }

    /**
     * 取该账号最近一笔订单（按 id 倒序）。
     * 注意：多单场景请用 {@link #queryAllListBySecret(String)}，不要靠本方法猜单。
     */
    public static JSONObject queryAllBySecret(String secret) {
        if (secret == null || secret.isEmpty()) {
            return null;
        }
        String sql = "SELECT * FROM orders WHERE secret = ? ORDER BY id DESC LIMIT 1";
        List<Map<String, Object>> list = ArknightsApplication.jdbcTemplate.queryForList(sql, secret);
        if (list.isEmpty()) {
            return null;
        }
        return new JSONObject(list.get(0));
    }

    /**
     * 取该账号的全部订单（按 id 升序，含未支付 / 已支付待确认）。
     *
     * <p>支付链路必须先"查全量 → 逐单确认是否已付 → 发奖 → 再清理"，
     * 绝不能像旧实现那样只取一条后直接删表；否则玩家已扣款但尚未发货的订单会被吞掉。
     */
    public static List<JSONObject> queryAllListBySecret(String secret) {
        List<JSONObject> result = new ArrayList<>();
        if (secret == null || secret.isEmpty()) {
            return result;
        }
        String sql = "SELECT * FROM orders WHERE secret = ? ORDER BY id ASC";
        List<Map<String, Object>> list = ArknightsApplication.jdbcTemplate.queryForList(sql, secret);
        for (Map<String, Object> row : list) {
            if (row != null) {
                result.add(new JSONObject(row));
            }
        }
        return result;
    }

    public static String queryGoodIdByOrderId(String orderId) {
        if (orderId == null || orderId.isEmpty()) {
            return null;
        }
        String sql = "SELECT good_id FROM orders WHERE order_id = ? ORDER BY id DESC LIMIT 1";
        List<String> list = ArknightsApplication.jdbcTemplate.queryForList(sql, String.class, orderId);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 取该账号最近一笔订单的 store_id。多单或空单时返回 0，不再抛异常。
     */
    public static int queryStoreIdBtSecret(String secret) {
        if (secret == null || secret.isEmpty()) {
            return 0;
        }
        String sql = "SELECT store_id FROM orders WHERE secret = ? ORDER BY id DESC LIMIT 1";
        List<Integer> list = ArknightsApplication.jdbcTemplate.queryForList(sql, Integer.class, secret);
        return list.isEmpty() || list.get(0) == null ? 0 : list.get(0);
    }

    public static int UpdateTable(String secret, String orderId, String goodId, int storeId, int price, String pName, int times, long create_time) {
        String sql = "INSERT INTO orders (secret, order_id, good_id, store_id, price, product_name, times, create_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        return ArknightsApplication.jdbcTemplate.update(sql, secret, orderId, goodId, storeId, price, pName, times, create_time);
    }

    public static int updateTimes(String order_id) {
        String sql = "UPDATE orders SET times = times + 1 WHERE order_id = ?";
        return ArknightsApplication.jdbcTemplate.update(sql, order_id);
    }

    public static int checkTimes(String order_id) {
        String sql = "SELECT times FROM orders WHERE order_id = ?";
        List<Integer> list = ArknightsApplication.jdbcTemplate.queryForList(sql, Integer.class, order_id);
        return list.isEmpty() || list.get(0) == null ? 0 : list.get(0);
    }

    public static int DelTable(String orderId) {
        String sql = "DELETE FROM orders WHERE order_id = ?";
        return ArknightsApplication.jdbcTemplate.update(sql, orderId);
    }

    /**
     * 只清理"未支付"的废弃挂单：{@code times < requiredTimes} 才删除。
     *
     * <p><b>已支付但尚未确认发货的订单（times &gt;= requiredTimes）绝不删除</b>，
     * 否则玩家付款后、confirmOrder 发货前下一笔 createOrder 到达就会把上一笔静默删掉（吞单）。
     * 同时把旧实现"一次只清一条"扩大为按账号全量清理，避免挂单越积越多。
     *
     * @param secret        账号 secret
     * @param requiredTimes 判定"已支付"所需的轮询次数（config.json pay.time）
     * @return 实际删除的行数
     */
    public static int deleteUnpaidBySecret(String secret, int requiredTimes) {
        if (secret == null || secret.isEmpty()) {
            return 0;
        }
        int threshold = Math.max(1, requiredTimes);
        String sql = "DELETE FROM orders WHERE secret = ? AND (times IS NULL OR times < ?)";
        return ArknightsApplication.jdbcTemplate.update(sql, secret, threshold);
    }

    public static int insertTable() {
        String sql = "SET NAMES utf8mb4;\n" +
                "SET FOREIGN_KEY_CHECKS = 0;\n" +
                "DROP TABLE IF EXISTS `orders`;\n" +
                "CREATE TABLE `orders` (\n" +
                "\t`id` INT NOT NULL AUTO_INCREMENT,\n" +
                "\t`secret` VARCHAR ( 255 ) CHARACTER \n" +
                "\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n" +
                "\t`order_id` VARCHAR ( 255 ) CHARACTER \n" +
                "\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n" +
                "\t`store_id` INT NULL DEFAULT NULL,\n" +
                "\t`times` INT NULL DEFAULT NULL,\n" +
                "\t`price` INT NULL DEFAULT NULL,\n" +
                "\t`create_at` LONG NULL DEFAULT NULL,\n" +
                "\t`good_id` VARCHAR ( 255 ) CHARACTER \n" +
                "\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n" +
                "\t`product_name` VARCHAR ( 255 ) CHARACTER \n" +
                "\tSET utf8mb4 COLLATE utf8mb4_bin NULL DEFAULT NULL,\n" +
                "\tPRIMARY KEY USING BTREE ( `id` ) \n" +
                ") ENGINE = INNODB CHARACTER \n" +
                "SET = utf8mb4 COLLATE = utf8mb4_bin ROW_FORMAT = Dynamic;\n" +
                "SET FOREIGN_KEY_CHECKS = 1;";
        return ArknightsApplication.jdbcTemplate.update(sql);
    }

    public static List tableExists(String table_name) {
        String sql = "SHOW TABLES LIKE ?";
        Object[] params = new Object[]{table_name};
        return ArknightsApplication.jdbcTemplate.queryForList(sql, params);
    }
}
