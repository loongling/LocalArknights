package com.hypergryph.arknights.announce;

import org.apache.catalina.connector.Connector;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 公告页 URL 允许 `{` `}` 字面量（例如 announce_meta 里 survey 项的
 * {@code .../2022_1744100455.html?code={code}}）：Tomcat 默认把 `{` `}` 视为非法请求目标字符，
 * 在进入 Spring 之前就回 400；客户端若未替换占位符直接请求会失败。
 *
 * <p>这里把 Tomcat connector 的 {@code relaxedQueryChars} / {@code relaxedPathChars} 放宽为
 * {@code "[],{}"}（保留原 `[` `]` `,`，追加 `{` `}`）。只放宽请求目标字符集，不做任何 URL 解析/路由变化。
 *
 * <p><b>注意</b>：生产 {@code http.java} 自己定义了 {@code TomcatServletWebServerFactory}，并额外挂了一个
 * HTTP connector（生产 HTTP 端口）。Boot 的 connector customizer 只作用于主 connector；因此除了
 * {@code addConnectorCustomizers} 之外，这里还直接对 {@code factory.getAdditionalTomcatConnectors()}
 * 逐个设置同样的 relaxed 属性（{@code http.java} 的 connector 在其 bean 方法里创建并加入，本 customizer 在其后执行）。
 */
@Configuration
public class AnnounceTomcatConfig {

    private static final String RELAXED_CHARS = "[],{}";

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> announceRelaxedCharsCustomizer() {
        return factory -> {
            // 主 connector（server.port）
            factory.addConnectorCustomizers(AnnounceTomcatConfig::applyRelaxed);
            // 额外 connector（生产 http.java 的 HTTP connector 等；addConnectorCustomizers 不会作用到它们）
            try {
                for (Connector connector : factory.getAdditionalTomcatConnectors()) {
                    applyRelaxed(connector);
                }
            } catch (Exception e) {
                // 极端情况下（Boot 版本差异）忽略，不影响主流程
            }
        };
    }

    private static void applyRelaxed(Connector connector) {
        if (connector == null) {
            return;
        }
        try {
            connector.setProperty("relaxedPathChars", RELAXED_CHARS);
            connector.setProperty("relaxedQueryChars", RELAXED_CHARS);
        } catch (Exception ignore) {
        }
    }
}
