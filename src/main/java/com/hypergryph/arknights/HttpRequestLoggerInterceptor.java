package com.hypergryph.arknights;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ContentCachingRequestWrapper;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * HTTP 请求日志拦截器。
 * body 必须在 controller 读取后才有内容，所以放到 afterCompletion 打印，
 * 并依赖 ContentCachingRequestWrapper(由 WebConfig 中注册的 Filter 包装)。
 * 旧实现用 System.out.println 且在 preHandle 读 body，导致 body 永远为空且不进日志文件。
 */
@Component
public class HttpRequestLoggerInterceptor implements HandlerInterceptor {

    private static final Logger LOGGER = LoggerFactory.getLogger(HttpRequestLoggerInterceptor.class);

    private static final Set<String> IGNORED_PATHS = new HashSet<>(Arrays.asList(
            "/syncPushMessage", "/pb/async", "/event", "/batch_event", "/error", "/beat"
    ));
    private static final Set<String> SENSITIVE_PATHS = new HashSet<>(Arrays.asList(
            "/user/auth/v1/token_by_phone_password",
            "/user/auth/v2/token_by_phone_code",
            "/user/auth/v1/update_agreement",
            "/user/info/v2/update_agreement",
            "/user/oauth2/v2/grant",
            "/user/info/v1/basic",
            "/user/forget_password",
            "/user/register",
            "/u8/user/v1/getToken",
            "/u8/user/verifyAccount",
            "/user/auth/v1/bilibili_local/authorize",
            "/user/auth/v1/bilibili_local/revoke",
            "/account/login"
    ));

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        String requestURI = request.getRequestURI();
        if (SENSITIVE_PATHS.contains(requestURI) || request.getHeader("secret") != null) {
            LOGGER.info("HTTP {} {} status={}", request.getMethod(), requestURI, response.getStatus());
            return;
        }
        if (IGNORED_PATHS.stream().anyMatch(requestURI::startsWith)) {
            return;
        }

        StringBuilder logMessage = new StringBuilder("----- HTTP Request -----")
                .append("\nURL: ").append(requestURI)
                .append("\nMethod: ").append(request.getMethod())
                .append("\nStatus: ").append(response.getStatus());
        String params = request.getQueryString();
        if (params != null && !params.isEmpty()) {
            logMessage.append("\nParams: ").append(params);
        }
        String headers = getHeaders(request);
        if (!headers.isEmpty()) {
            logMessage.append("\nHeaders:\n").append(headers);
        }
        String body = getRequestBody(request);
        if (!body.isEmpty()) {
            logMessage.append("\nBody:\n").append(body);
        }
        logMessage.append("\n------------------------");

        LOGGER.info(logMessage.toString());
    }

    /** 按名字排序输出所有请求头，同名多值用 " | " 连接 */
    private String getHeaders(HttpServletRequest request) {
        java.util.TreeMap<String, String> sorted =
                new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        java.util.Enumeration<String> names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            String name = names.nextElement();
            StringBuilder value = new StringBuilder();
            java.util.Enumeration<String> values = request.getHeaders(name);
            while (values != null && values.hasMoreElements()) {
                if (value.length() > 0) {
                    value.append(" | ");
                }
                value.append(values.nextElement());
            }
            sorted.put(name, value.toString());
        }
        StringBuilder out = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : sorted.entrySet()) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append("  ").append(e.getKey()).append(": ").append(e.getValue());
        }
        return out.toString();
    }

    private String getRequestBody(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod()) && !"PUT".equalsIgnoreCase(request.getMethod())) {
            return "";
        }
        if (request instanceof ContentCachingRequestWrapper) {
            byte[] content = ((ContentCachingRequestWrapper) request).getContentAsByteArray();
            if (content.length == 0) {
                return "";
            }
            String charset = request.getCharacterEncoding();
            try {
                return new String(content, charset != null ? charset : "UTF-8");
            } catch (Exception e) {
                return "[Error reading body]";
            }
        }
        return "";
    }
}
