package com.hypergryph.arknights.config;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import javax.servlet.http.HttpServletRequest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping({"/config/prod"})
public class prod {
    public prod(){}

    @RequestMapping({"/office/refresh_config"})
    public JSONObject RefreshConfig() {
        ArknightsApplication.reloadServerConfig();
        JSONObject result = new JSONObject(true);
        result.put("statusCode", 200);
        return result;
    }

    @RequestMapping({"/official/remote_config"})
    public JSONObject RemoteConfig(HttpServletRequest request) {
        return ArknightsApplication.serverConfig.getJSONObject("global_remote");
    }

    @RequestMapping({"/official/network_config"})
    public JSONObject NetworkConfig(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);

        ArknightsApplication.LOGGER.info("[/" + clientIp + " YoStar Version(Android)] /config/prod/official/network_config");
        JSONObject server_network = ArknightsApplication.serverConfig.getJSONObject("global_net");
        JSONObject network = new JSONObject(true);
        network.put("sign", server_network.getString("sign"));
        JSONObject content = new JSONObject(true);
        JSONObject configs = server_network.getJSONObject("configs");
        content.put("configVer", server_network.getString("configVer"));
        content.put("funcVer", server_network.getString("funcVer"));
        content.put("configs", com.hypergryph.arknights.core.function.resolveConfig.expandConfigs(configs));
        network.put("content", content.toJSONString());
        return network;
    }
    @RequestMapping({"/official/Android/version"})
    public JSONObject AndroidVersion(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /config/prod/official/Android/version");
        return ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("Android");
    }

    @RequestMapping({"/official/Windows/version"})
    public JSONObject WindowsVersion(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /config/prod/official/Windows/version");
        return ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("Windows");
    }

    @RequestMapping({"/official/IOS/version"})
    public JSONObject IosVersion(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /config/prod/official/IOS/version");
        return ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("ios");
    }

    @RequestMapping({"/b/remote_config"})
    public JSONObject BRemoteConfig(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /config/prod/b/remote_config");
        return ArknightsApplication.serverConfig.getJSONObject("remote");
    }

    @RequestMapping({"/b/network_config"})
    public JSONObject BNetworkConfig(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /config/prod/b/network_config");
        JSONObject raw = ArknightsApplication.serverConfig.getJSONObject("network");
        // 返回前把 {server}/{port} 展开；深拷贝，避免污染共享的 serverConfig
        JSONObject copy = JSONObject.parseObject(raw.toJSONString());
        copy.put("configs", com.hypergryph.arknights.core.function.resolveConfig
                .expandConfigs(copy.getJSONObject("configs")));
        return copy;
    }

    @RequestMapping({"/b/Android/version"})
    public JSONObject BAndroidVersion(HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /config/prod/b/Android/version");
        return ArknightsApplication.serverConfig.getJSONObject("version").getJSONObject("android");
    }

    /**
     * 公告元数据。config.json 缺 {@code announce} 节点时返回空结构而不是抛 NPE（原来会 500）。
     */
    private static JSONObject announceMeta(String key) {
        com.alibaba.fastjson.JSONObject cfg = ArknightsApplication.serverConfig;
        com.alibaba.fastjson.JSONObject announce = cfg == null ? null : cfg.getJSONObject("announce");
        com.alibaba.fastjson.JSONObject node = announce == null ? null : announce.getJSONObject(key);
        if (node != null) {
            return node;
        }
        com.alibaba.fastjson.JSONObject empty = new com.alibaba.fastjson.JSONObject(true);
        if ("preannouncement".equals(key)) {
            empty.put("preAnnounceId", "");
            empty.put("announceList", new com.alibaba.fastjson.JSONArray());
        } else {
            empty.put("focusAnnounceId", "");
            empty.put("announceList", new com.alibaba.fastjson.JSONArray());
        }
        return empty;
    }

    @RequestMapping({"/announce_meta/Android/preannouncement.meta.json"})
    public JSONObject PreAnnouncement(HttpServletRequest request) {
        return announceMeta("preannouncement");
    }

    @RequestMapping({"/announce_meta/Android/announcement.meta.json"})
    public JSONObject announcement(HttpServletRequest request) {
        return announceMeta("announcement");
    }

    // 注意：这里原来和上面 PreAnnouncement 抢同一个路径（@RequestMapping 全方法 + @GetMapping），
    // Spring 会报 Ambiguous mapping；按本方法自己的日志语义改到网关路径。
    @GetMapping("/gate/meta/Android")
    public Map<String, Object> prodGateMeta() {
        ArknightsApplication.LOGGER.info("请求网关信息: /api/gate/meta/Android");

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("preAnnounceId", "478");
        response.put("actived", true);
        response.put("preAnnounceType", 2);

        return response;
    }


}
