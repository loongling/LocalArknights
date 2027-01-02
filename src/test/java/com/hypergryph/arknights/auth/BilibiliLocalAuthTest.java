package com.hypergryph.arknights.auth;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;
import java.io.StringWriter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.util.ContentCachingRequestWrapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class BilibiliLocalAuthTest {
    private static final String LOCAL_TOKEN = "synthetic-local-secret";
    private static final long TARGET_UID = 10000000L;

    private final MutableClock clock = new MutableClock(Instant.parse("2027-01-02T12:00:00Z"));
    private final String priorWorkingDirectory = System.getProperty("user.dir");
    private Path temporaryRoot;
    private BilibiliLocalAuth service;
    private MockMvc mvc;
    private JSONObject priorConfig;
    private JdbcTemplate priorDatabase;
    private boolean priorEnabled;

    @BeforeEach
    void setUp() throws Exception {
        priorConfig = ArknightsApplication.serverConfig;
        priorDatabase = ArknightsApplication.jdbcTemplate;
        priorEnabled = ArknightsApplication.enableServer;
        temporaryRoot = Files.createTempDirectory("bilibili-local-auth");
        System.setProperty("user.dir", temporaryRoot.toString());

        JSONObject config = new JSONObject();
        config.put("server", new JSONObject());
        ArknightsApplication.serverConfig = config;
        ArknightsApplication.enableServer = true;

        JdbcTemplate database = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:mock" + System.nanoTime() + ";MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
                "sa", ""));
        database.execute("create table account(uid bigint primary key, phone varchar, password varchar, "
                + "secret varchar unique, user clob, mails clob, assistCharList clob, friend clob, ban bigint)");
        database.update("insert into account(uid, phone, password, secret, user, ban) values (?, ?, ?, ?, ?, ?)",
                TARGET_UID, "mock-user", "", LOCAL_TOKEN, "{\"status\":{\"nickName\":\"fixture\"}}", 0L);
        ArknightsApplication.jdbcTemplate = database;

        service = new BilibiliLocalAuth(clock);
        mvc = standaloneSetup(new BilibiliLocalAuthController(service), new u8(service))
                .addInterceptors(new com.hypergryph.arknights.HttpRequestLoggerInterceptor())
                .addFilter((req, res, chain) -> chain.doFilter(
                        new ContentCachingRequestWrapper((javax.servlet.http.HttpServletRequest) req), res))
                .build();
    }

    @AfterEach
    void tearDown() throws Exception {
        ArknightsApplication.serverConfig = priorConfig;
        ArknightsApplication.jdbcTemplate = priorDatabase;
        ArknightsApplication.enableServer = priorEnabled;
        System.setProperty("user.dir", priorWorkingDirectory);
        try (var paths = Files.walk(temporaryRoot)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                }
            });
        }
    }

    @Test
    void realBilibiliShapeUsesSecondDecodeAndExistingLocalU8Exchange() throws Exception {
        JSONObject authorized = authorizeWithExistingLocalLogin();
        assertEquals(0, authorized.getIntValue("status"));
        assertEquals(TARGET_UID, authorized.getLongValue("uid"));

        JSONObject response = callBilibiliU8();
        assertEquals(0, response.getIntValue("result"));
        assertEquals(TARGET_UID, response.getLongValue("uid"));
        assertTrue(response.get("channelUid") instanceof String);
        assertEquals("client-claimed-uid-do-not-trust", response.getString("channelUid"));
        assertEquals(0, response.getIntValue("isGuest"));
        assertNotNull(response.getString("token"));
        assertNotEquals("synthetic-bilibili-access-key", response.getString("token"));
    }

    @Test
    void requestCannotAuthorizeItselfAndNeedsAnActiveLocalAccountGrant() throws Exception {
        JSONObject withoutAuthorization = callBilibiliU8();
        assertEquals(2, withoutAuthorization.getIntValue("result"));
        assertFalse(withoutAuthorization.containsKey("token"));
        assertTrue(withoutAuthorization.getString("error").contains("请先登录本地账号"));

        authorizeWithExistingLocalLogin();
        JSONObject response = callBilibiliU8();
        assertEquals(0, response.getIntValue("result"));
        assertEquals(TARGET_UID, response.getLongValue("uid"));
    }

    @Test
    void channelPayloadMustKeepConfirmedIntegerAndStringTypes() throws Exception {
        authorizeWithExistingLocalLogin();
        JSONObject extension = new JSONObject();
        extension.put("type", 1);
        extension.put("isSuc", true);
        extension.put("access_key", "synthetic-bilibili-access-key");
        extension.put("uid", "client-claimed-uid");
        JSONObject body = new JSONObject();
        body.put("platform", "2");
        body.put("channelId", "2");
        body.put("subChannel", "2");
        body.put("extension", extension.toJSONString());
        JSONObject rejected = postForJson("/u8/user/v1/getToken", body, null);
        assertEquals(2, rejected.getIntValue("result"));
        assertFalse(rejected.containsKey("token"));

        body.put("platform", 2);
        body.put("channelId", 2);
        rejected = postForJson("/u8/user/v1/getToken", body, null);
        assertEquals(2, rejected.getIntValue("result"));
        assertFalse(rejected.containsKey("token"));
    }

    @Test
    void expiredLocalAccountAuthorizationIsRejected() throws Exception {
        authorizeWithExistingLocalLogin();
        clock.advanceSeconds(901);
        JSONObject expired = callBilibiliU8();
        assertEquals(2, expired.getIntValue("result"));
        assertFalse(expired.containsKey("token"));
    }

    @Test
    void officialLocalCodeBranchRemainsAvailable() throws Exception {
        JSONObject localExtension = new JSONObject();
        localExtension.put("code", LOCAL_TOKEN);
        JSONObject body = new JSONObject();
        body.put("extension", localExtension);
        JSONObject response = postForJson("/u8/user/v1/getToken", body, null);
        assertEquals(0, response.getIntValue("result"));
        assertEquals(TARGET_UID, response.getLongValue("uid"));
    }

    @Test
    void localAccountAuthorizationRequiresLoopbackAndValidCredentials() throws Exception {
        JSONObject login = localLogin();
        RequestPostProcessor remoteClient = request -> {
            request.setRemoteAddr("192.0.2.12");
            return request;
        };
        JSONObject remote = postForJson("/user/auth/v1/bilibili_local/authorize",
                tokenBody(login.getJSONObject("data").getString("token")), remoteClient);
        assertEquals(1, remote.getIntValue("status"));

        JSONObject channel = callBilibiliU8();
        assertEquals(2, channel.getIntValue("result"));
        assertFalse(channel.containsKey("token"));
    }

    @Test
    void selectedLocalAccountUidDeterminesTheReturnedSave() throws Exception {
        ArknightsApplication.jdbcTemplate.update(
                "insert into account(uid, phone, password, secret, user, ban) values (?, ?, ?, ?, ?, ?)",
                TARGET_UID + 1, "other-user", "", "synthetic-other-secret",
                "{\"status\":{\"nickName\":\"other\"}}", 0L);
        JSONObject loginData = new JSONObject();
        loginData.put("token", "synthetic-other-secret");
        JSONObject login = new JSONObject();
        login.put("status", 0);
        login.put("data", loginData);

        JSONObject authorized = authorize(login.getJSONObject("data").getString("token"));
        assertEquals(0, authorized.getIntValue("status"));
        assertEquals(TARGET_UID + 1, authorized.getLongValue("uid"));
        JSONObject channel = callBilibiliU8();
        assertEquals(0, channel.getIntValue("result"));
        assertEquals(TARGET_UID + 1, channel.getLongValue("uid"));
        assertEquals("synthetic-other-secret", channel.getString("token"));
    }

    @Test
    void revokeClearsTheActiveLocalAccountGrant() throws Exception {
        JSONObject login = localLogin();
        String token = login.getJSONObject("data").getString("token");
        assertEquals(0, authorize(token).getIntValue("status"));
        JSONObject revoked = postForJson("/user/auth/v1/bilibili_local/revoke", tokenBody(token), null);
        assertEquals(0, revoked.getIntValue("status"));
        JSONObject response = callBilibiliU8();
        assertEquals(2, response.getIntValue("result"));
    }

    @Test
    void loginAndChannelCredentialsNeverAppearInApplicationLogs() throws Exception {
        StringWriter output = new StringWriter();
        WriterAppender capture = WriterAppender.newBuilder().setName("captureBilibiliLocalAuth")
                .setTarget(output).build();
        Logger applicationLog = (Logger) LogManager.getLogger("com.hypergryph.arknights");
        capture.start();
        applicationLog.addAppender(capture);
        try {
            authorizeWithExistingLocalLogin();
            assertEquals(0, callBilibiliU8().getIntValue("result"));
            String log = output.toString();
            assertFalse(log.contains(LOCAL_TOKEN));
            assertFalse(log.contains("synthetic-bilibili-access-key"));
            assertTrue(log.contains("BILI_LOCAL_AUTH 成功"));
        } finally {
            applicationLog.removeAppender(capture);
            capture.stop();
        }
    }

    @Test
    void interceptorRedactsSensitiveBodiesHeadersAndQueryParameters() throws Exception {
        StringWriter output = new StringWriter();
        WriterAppender capture = WriterAppender.newBuilder().setName("captureSensitiveHttp")
                .setTarget(output).build();
        Logger applicationLog = (Logger) LogManager.getLogger("com.hypergryph.arknights");
        capture.start();
        applicationLog.addAppender(capture);
        try {
            var u8Request = new org.springframework.mock.web.MockHttpServletRequest();
            u8Request.setMethod("POST");
            u8Request.setRequestURI("/u8/user/v1/getToken");
            u8Request.setContent(("{\"extension\":{\"access_key\":\"synthetic-bilibili-access-key\","
                    + "\"token\":\"synthetic-local-secret\"}}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ContentCachingRequestWrapper cached = new ContentCachingRequestWrapper(u8Request);
            cached.getInputStream().readAllBytes();
            new com.hypergryph.arknights.HttpRequestLoggerInterceptor()
                    .afterCompletion(cached, new org.springframework.mock.web.MockHttpServletResponse(), null, null);

            var basicInfo = new org.springframework.mock.web.MockHttpServletRequest();
            basicInfo.setMethod("GET");
            basicInfo.setRequestURI("/user/info/v1/basic");
            basicInfo.setQueryString("token=synthetic-local-secret");
            new com.hypergryph.arknights.HttpRequestLoggerInterceptor()
                    .afterCompletion(basicInfo, new org.springframework.mock.web.MockHttpServletResponse(), null, null);

            String log = output.toString();
            assertFalse(log.contains("synthetic-bilibili-access-key"));
            assertFalse(log.contains("synthetic-local-secret"));
            assertFalse(log.contains("synthetic-local-secret"));
            assertTrue(log.contains("HTTP POST /u8/user/v1/getToken status=200"));
        } finally {
            applicationLog.removeAppender(capture);
            capture.stop();
        }
    }

    private JSONObject authorizeWithExistingLocalLogin() throws Exception {
        JSONObject login = localLogin();
        String localToken = login.getJSONObject("data").getString("token");
        return authorize(localToken);
    }

    private JSONObject localLogin() throws Exception {
        JSONObject data = new JSONObject();
        data.put("token", LOCAL_TOKEN);
        JSONObject result = new JSONObject();
        result.put("status", 0);
        result.put("data", data);
        return result;
    }

    private JSONObject authorize(String localToken) throws Exception {
        return postForJson("/user/auth/v1/bilibili_local/authorize", tokenBody(localToken), null);
    }

    private JSONObject callBilibiliU8() throws Exception {
        JSONObject extension = new JSONObject();
        extension.put("type", 1);
        extension.put("isSuc", true);
        extension.put("access_key", "synthetic-bilibili-access-key");
        extension.put("uid", "client-claimed-uid-do-not-trust");

        JSONObject body = new JSONObject();
        body.put("deviceId", "synthetic-device");
        body.put("channelId", "2");
        body.put("subChannel", "2");
        body.put("platform", 2);
        body.put("extension", extension.toJSONString());
        return postForJson("/u8/user/v1/getToken", body, null);
    }

    private JSONObject postForJson(String path, JSONObject body, RequestPostProcessor processor) throws Exception {
        var request = post(path).contentType("application/json").content(body.toJSONString())
                .with(servletRequest -> {
                    servletRequest.setRemoteAddr("127.0.0.1");
                    return servletRequest;
                });
        if (processor != null) {
            request.with(processor);
        }
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        return JSONObject.parseObject(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private JSONObject tokenBody(String token) {
        JSONObject body = new JSONObject();
        body.put("localToken", token);
        return body;
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            current = new AtomicReference<>(initial);
        }

        private void advanceSeconds(long seconds) {
            current.updateAndGet(now -> now.plusSeconds(seconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
