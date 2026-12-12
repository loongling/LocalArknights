package com.hypergryph.arknights.core.dao;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;

/** Optimistic updates for operations computed from a copy of account.user. */
public final class UserSnapshot {
    private UserSnapshot() {}

    /**
     * Pass the unmodified Account originally read from the DAO. The comparison uses
     * the two JDBC reads, not a re-serialized JSON object (key order, nulls etc.).
     * Lock only during the comparison and write. No schema change or JVM lock.
     * Callers must discard their private copy and reply with a retry on false.
     * Other paths using an unconditional setUserData still need to migrate.
     */
    public static boolean trySave(Account expected, JSONObject updated) {
        JdbcTemplate jdbc = ArknightsApplication.jdbcTemplate;
        DataSource source = jdbc == null ? null : jdbc.getDataSource();
        if (source == null || expected == null || expected.getUser() == null || updated == null) {
            return false;
        }
        try {
            TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            return Boolean.TRUE.equals(tx.execute(status -> {
                List<String> rows = jdbc.queryForList(
                        "SELECT `user` FROM account WHERE uid = ? FOR UPDATE", String.class, expected.getUid());
                if (rows.size() != 1 || !expected.getUser().equals(rows.get(0))) {
                    return false;
                }
                if (userDao.setUserData(expected.getUid(), updated) != 1) {
                    status.setRollbackOnly();
                    return false;
                }
                return true;
            }));
        } catch (DataAccessException | TransactionException e) {
            // SQL errors may contain parts of the save, so log only the failure class.
            ArknightsApplication.LOGGER.warn("[save] uid={} {}", expected.getUid(), e.getClass().getSimpleName());
            return false;
        }
    }

    public static JSONObject conflict() {
        JSONObject result = new JSONObject(true);
        result.put("result", 1);
        result.put("error", "存档已更新或暂时无法写入，请重新同步后再试");
        return result;
    }
}
