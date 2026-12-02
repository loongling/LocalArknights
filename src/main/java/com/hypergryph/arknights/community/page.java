package com.hypergryph.arknights.community;

import com.hypergryph.arknights.ArknightsApplication;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/page")
public class page {

    private static final String TPL = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><meta http-equiv=\"pragma\" content=\"no-cache\"><meta http-equiv=\"cache-control\" content=\"no-cache\"><meta http-equiv=\"X-UA-Compatible\" content=\"IE=edge,chrome=1\"><meta name=\"renderer\" content=\"webkit\"><meta name=\"force-rendering\" content=\"webkit\"><meta name=\"viewport\" content=\"user-scalable=no,initial-scale=1,maximum-scale=1,minimum-scale=1,width=device-width,height=device-height,viewport-fit=cover\"><title>罗德岛动态频道 - Rhodes Island Communication Channel</title><link href=\"https://web.hycdn.cn/arknights/webview/m114Lb9F2RNzXrZy/communication_channel/favicon.png\" rel=\"icon\"><link href=\"https://web.hycdn.cn/arknights/webview/m114Lb9F2RNzXrZy/communication_channel/index.b74254.css\" rel=\"stylesheet\"><script src=\"https://web.hycdn.cn/static/js/umd/react/react@18.3.1.js\"></script>\n" +
            "<script src=\"https://web.hycdn.cn/static/js/umd/react-dom/react-dom@18.3.1.js\"></script>\n" +
            "</head><body><div id=\"startup-cover\"></div>\n" +
            "        <div id=\"root\"></div>\n" +
            "    \n" +
            "\n" +
            "<script defer src=\"https://web.hycdn.cn/arknights/webview/m114Lb9F2RNzXrZy/communication_channel/index.b5507e.js\"></script></body></html>";

    @GetMapping(value = "/communication-channel", produces = MediaType.TEXT_HTML_VALUE)
    public String communicationChannel(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 请求社区频道 /page/communication-channel");
        return TPL;
    }
}
