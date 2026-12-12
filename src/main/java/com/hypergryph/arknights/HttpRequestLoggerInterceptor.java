package com.hypergryph.arknights;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Set;

/** 只记录已匹配的路由模板，不缓存或打印请求正文、查询参数、路径变量和请求头。 */
@Component
public class HttpRequestLoggerInterceptor implements HandlerInterceptor {
    private static final Logger LOGGER = LoggerFactory.getLogger(HttpRequestLoggerInterceptor.class);
    private static final Set<String> IGNORED_PATHS = Set.of(
            "/syncPushMessage", "/pb/async", "/event", "/batch_event", "/error", "/beat");

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null && !IGNORED_PATHS.contains(pattern.toString())) {
            LOGGER.info("HTTP {} {} {}", HttpMethod.resolve(request.getMethod()), pattern, response.getStatus());
        }
    }
}
