package com.hypergryph.arknights.auth;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.HttpRequestLoggerInterceptor;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.util.ContentCachingRequestWrapper;
import javax.servlet.http.HttpServletRequest;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class U8ChannelCredentialTest {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new u8(new BilibiliLocalAuth()))
            .addInterceptors(new HttpRequestLoggerInterceptor())
            .addFilter((req, res, chain) -> chain.doFilter(
                    new ContentCachingRequestWrapper((HttpServletRequest) req), res))
            .build();

    @Test
    void channelCredentialIsRejectedWithoutLoggingIt() throws Exception {
        StringWriter output = new StringWriter();
        WriterAppender capture = WriterAppender.newBuilder().setName("captureU8")
                .setTarget(output).build();
        Logger applicationLog = (Logger) LogManager.getLogger("com.hypergryph.arknights");
        capture.start();
        applicationLog.addAppender(capture);
        try {
            String payload = "{\"extension\":{\"uid\":\"test-uid\",\"access_key\":\"synthetic-body-marker\"}}";
            var response = mvc.perform(post("/u8/user/v1/getToken?trace=synthetic-query-marker")
                    .header("X-Test", "synthetic-header-marker")
                    .contentType("application/json").content(payload)).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            JSONObject body = JSONObject.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
            assertEquals(2, body.getIntValue("result"));
            assertEquals("当前服务端尚不支持此渠道的登录凭据", body.getString("error"));
            assertFalse(body.containsKey("token"));
            String log = output.toString();
            assertTrue(log.contains("HTTP POST /u8/user/v1/getToken status=200"));
            assertFalse(log.contains("synthetic-body-marker"));
            assertFalse(log.contains("synthetic-header-marker"));
            assertFalse(log.contains("synthetic-query-marker"));
        } finally {
            applicationLog.removeAppender(capture);
            capture.stop();
        }
    }

    @Test
    void missingExtensionKeepsExistingError() throws Exception {
        var response = mvc.perform(post("/u8/user/v1/getToken")
                .contentType("application/json").content("{}")).andReturn().getResponse();
        JSONObject body = JSONObject.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(2, body.getIntValue("result"));
        assertEquals("Missing Token", body.getString("error"));
    }
}
