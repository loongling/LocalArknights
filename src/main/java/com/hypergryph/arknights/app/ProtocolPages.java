package com.hypergryph.arknights.app;

import com.hypergryph.arknights.ArknightsApplication;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/protocol/plain")
public class ProtocolPages {

    private static final String TPL = "<!DOCTYPE html><html lang=\"zh-CN\"><head>"
            + "<meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>%s</title>"
            + "<style>body{font-family:-apple-system,'Segoe UI',sans-serif;padding:18px;"
            + "line-height:1.75;color:#222;background:#fff}h1{font-size:18px;margin:0 0 14px}"
            + "p{font-size:14px;margin:0 0 10px;color:#444}"
            + "footer{margin-top:24px;font-size:12px;color:#999}</style></head><body>"
            + "<h1>%s</h1>%s"
            + "<footer>LocalArknights 本地服务 · 本页仅用于满足客户端协议加载</footer>"
            + "</body></html>";

    @GetMapping(value = "/ak/{page}", produces = MediaType.TEXT_HTML_VALUE)
    public String page(@PathVariable String page, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求协议页 /protocol/plain/ak/" + page);

        String title;
        String body;
        switch (page) {
            case "service" -> {
                title = "服务协议";
                body = "<p>本服务器为本地自建的《明日方舟》私服，仅用于个人学习与技术研究。</p>"
                        + "<p>使用本服务即表示你理解并同意：本服务与上海鹰角网络科技有限公司无关，"
                        + "不提供任何商业化服务，不对游戏数据的安全性作出承诺。</p>"
                        + "<p>你应自行承担使用本服务产生的一切后果，包括但不限于存档丢失、"
                        + "账号异常等情况。</p>";
            }
            case "privacy" -> {
                title = "隐私政策";
                body = "<p>本服务运行在本地环境，不会主动上传、收集或分享你的个人信息。</p>"
                        + "<p>本地保存的数据仅包括：游戏账号、游戏存档、以及运行日志，"
                        + "全部存放在你自己的服务器或您选择连接的服务器上。</p>"
                        + "<p>你可以在任何时候删除这些数据。</p>";
            }
            case "children_privacy" -> {
                title = "儿童个人信息保护规则";
                body = "<p>本服务不面向未成年人单独提供服务，也不主动收集儿童个人信息。</p>"
                        + "<p>若未成年人使用本服务，应在监护人指导下进行。</p>";
            }
            case "overview_of_changes" -> {
                title = "协议变更概要";
                body = "<p>本页为本地私服自动生成的占位内容。</p>"
                        + "<p>服务端实现可随时调整，不另行通知。</p>";
            }
            default -> {
                title = "用户协议";
                body = "<p>本页为本地私服自动生成的占位内容。</p>";
            }
        }
        return String.format(TPL, title, title, body);
    }

    @GetMapping(value = "/**", produces = MediaType.TEXT_HTML_VALUE)
    public String fallback(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求协议页(兜底) " + request.getRequestURI());
        return String.format(TPL, "用户协议", "用户协议", "<p>本页为本地私服自动生成的占位内容。</p>");
    }
}
