package com.hypergryph.arknights.core.dao;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.pojo.Account;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class UserSnapshotTest {
    private JdbcTemplate previous;
    private JdbcTemplate db;

    @BeforeEach
    void newDatabase() {
        previous = ArknightsApplication.jdbcTemplate;
        db = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID()
                        + ";MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", ""));
        ArknightsApplication.jdbcTemplate = db;
        db.execute("CREATE TABLE account(uid BIGINT PRIMARY KEY, `user` VARCHAR(300) NOT NULL)");
        db.update("INSERT INTO account VALUES(?,?)", 7L, "{\"pending\":1,\"count\":0}");
    }

    @AfterEach
    void closeDatabase() {
        ArknightsApplication.jdbcTemplate = previous;
        db.execute("SHUTDOWN");
    }

    private Account read() {
        return userDao.queryAccountByUid(7).get(0);
    }

    @Test
    void oneCommitUpdatesAllFieldsAndStaleOrMissingRowsCannotOverwriteIt() {
        Account original = read();
        JSONObject next = JSONObject.parseObject(original.getUser());
        next.remove("pending");
        next.put("count", 1);
        next.put("nullable", null);
        assertTrue(UserSnapshot.trySave(original, next));
        assertFalse(UserSnapshot.trySave(original, new JSONObject()));
        Account missing = new Account();
        missing.setUid(404);
        missing.setUser(original.getUser());
        assertFalse(UserSnapshot.trySave(missing, next));
        assertEquals(next, JSONObject.parseObject(read().getUser()));
        assertNotEquals(0, UserSnapshot.conflict().getIntValue("result"));
        assertFalse(UserSnapshot.conflict().containsKey("playerDataDelta"));
    }

    @Test
    void writeFailureRollsBackAndRetryCanConsumeTheReservation() {
        Account original = read();
        JSONObject bad = new JSONObject(true);
        bad.put("tooLarge", "a".repeat(500));
        assertFalse(UserSnapshot.trySave(original, bad));
        assertEquals(original.getUser(), read().getUser());
        assertTrue(UserSnapshot.trySave(original, JSONObject.parseObject("{\"count\":1}")));
    }

    @Test
    void concurrentWritersCannotBothSettleOneSnapshot() throws Exception {
        Account original = read();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> first = workers.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return UserSnapshot.trySave(original, JSONObject.parseObject("{\"count\":1}"));
            });
            Future<Boolean> second = workers.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return UserSnapshot.trySave(original, JSONObject.parseObject("{\"count\":2}"));
            });
            start.countDown();
            boolean firstWon = first.get(10, TimeUnit.SECONDS);
            assertNotEquals(firstWon, second.get(10, TimeUnit.SECONDS));
            JSONObject saved = JSONObject.parseObject(read().getUser());
            assertEquals(firstWon ? 1 : 2, saved.getIntValue("count"));
            assertFalse(saved.containsKey("pending"));
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
