package com.hypergryph.arknights.config;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.announce.OfficialFetch;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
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
        // config.version 的键是 "Android"（大小写敏感）；旧代码取 "android" 得到 null → 200 空 body
        JSONObject ver = ArknightsApplication.serverConfig.getJSONObject("version");
        JSONObject node = ver == null ? null : ver.getJSONObject("Android");
        if (node == null && ver != null) {
            node = ver.getJSONObject("android");
        }
        return node == null ? new JSONObject(true) : node;
    }

    /**
     * 公告元数据配置兜底：{@code config.json} 缺 {@code announce} 节点时返回空结构而不是抛 NPE（原来会 500）。
     * （T71 仍反射调用本方法验证空配置兜底；动态接口也把它作为最终兜底。）
     */
    private static JSONObject announceMeta(String key) {
        com.alibaba.fastjson.JSONObject cfg = ArknightsApplication.serverConfig;
        com.alibaba.fastjson.JSONObject announce = null;
        try {
            announce = cfg == null ? null : cfg.getJSONObject("announce");
        } catch (Exception ignore) {
        }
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

    /**
     * config.json 里用户显式配置的 {@code announce.<kind>} 节点（没有/为空返回 null，用于回退顺序 缓存→config→fallback）。
     */
    private static JSONObject configuredAnnounceNode(String kind) {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject announce = cfg == null ? null : cfg.getJSONObject("announce");
            if (announce == null) {
                return null;
            }
            Object v = announce.get(kind);
            if (v instanceof JSONObject) {
                JSONObject node = (JSONObject) v;
                return node.isEmpty() ? null : node;
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    private static ResponseEntity<byte[]> metaJsonResponse(String json) {
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("application/json;charset=UTF-8"))
                .body(json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 公告元数据（announce_meta）统一处理。
     *
     * <p>路由：{@code /config/prod/announce_meta/{platform}/{announcement|preannouncement}.meta.json}
     * （platform：IOS→IOS，其余（Android/Windows/…）→Android；旧的 Android 路径由同一 mapping 覆盖）。
     *
     * <p>上游：{@code https://ak-conf.hypergryph.com/config/prod/announce_meta/{Android|IOS}/{kind}.meta.json}
     * （走 {@link OfficialFetch}：绕过 hosts 的 DNS + SNI + 缓存 + TTL）。
     *
     * <p>URL 改写：{@code webUrl}/{@code preAnnounceUrl} 里的 {@code https://ak.hycdn.cn/}、
     * {@code https://web.hycdn.cn/} → {@code {publicBase}/loongling/localark/announce/...}；
     * {@code publicBase} = {@code resolveConfig.expand(config announce.publicBase 或默认 "{server}:{port}")}
     * （不写死 IP/端口；保留 query 与 {@code {code}} 占位符）。
     *
     * <p>回退顺序：新鲜缓存/上游 → 过期缓存 → config {@code announce.<kind>} 节点 → fallback 快照
     * {@code data/announce_fallback/meta_{Android|IOS}_{kind}.json} → 空结构。
     * 开启 {@code announce.disableUpstream} 时跳过上游与缓存，直接 config/fallback。
     */
    private static ResponseEntity<byte[]> announceMetaResponse(String platform, String kind) {
        String effPlatform = OfficialFetch.metaPlatform(platform);
        String upstreamPath = OfficialFetch.metaUpstreamPath(effPlatform, kind);
        String publicBase = OfficialFetch.effectivePublicBase();
        boolean disabled = OfficialFetch.disableUpstream();
        String clientTag = platform + "->" + effPlatform;

        // 1) 上游（含新鲜内存/磁盘缓存；离线模式直接返回 null）
        OfficialFetch.FetchResult r = OfficialFetch.get(OfficialFetch.HOST_AK_CONF, upstreamPath, "meta");
        if (r != null && r.status == 200 && r.body != null) {
            String out = OfficialFetch.rewriteMetaJson(new String(r.body, StandardCharsets.UTF_8), publicBase);
            ArknightsApplication.LOGGER.info("[announce] announce_meta platform={} kind={} source={} bytes={} publicBase={}",
                    clientTag, kind, r.source == null ? "upstream" : r.source,
                    out.getBytes(StandardCharsets.UTF_8).length, publicBase);
            return metaJsonResponse(out);
        }

        // 2) 过期缓存（上游失败时优先于 config/fallback）
        if (!disabled) {
            r = OfficialFetch.getStale(OfficialFetch.HOST_AK_CONF, upstreamPath);
            if (r != null && r.body != null) {
                String out = OfficialFetch.rewriteMetaJson(new String(r.body, StandardCharsets.UTF_8), publicBase);
                ArknightsApplication.LOGGER.info("[announce] announce_meta platform={} kind={} source={} bytes={} publicBase={}",
                        clientTag, kind, r.source, out.getBytes(StandardCharsets.UTF_8).length, publicBase);
                return metaJsonResponse(out);
            }
        }

        // 3) config.json announce.<kind> 节点（用户显式配置时；同样做 URL 改写）
        JSONObject configured = configuredAnnounceNode(kind);
        if (configured != null) {
            String out = OfficialFetch.rewriteMetaJson(configured.toJSONString(), publicBase);
            ArknightsApplication.LOGGER.info("[announce] announce_meta platform={} kind={} source=config bytes={} publicBase={}",
                    clientTag, kind, out.getBytes(StandardCharsets.UTF_8).length, publicBase);
            return metaJsonResponse(out);
        }

        // 4) fallback 快照
        String fbName = OfficialFetch.metaFallbackFile(effPlatform, kind);
        byte[] fb = OfficialFetch.readFallback(fbName);
        if (fb != null && fb.length > 0) {
            String out = OfficialFetch.rewriteMetaJson(new String(fb, StandardCharsets.UTF_8), publicBase);
            ArknightsApplication.LOGGER.info("[announce] announce_meta platform={} kind={} source=fallback bytes={} publicBase={} offline={}",
                    clientTag, kind, out.getBytes(StandardCharsets.UTF_8).length, publicBase, disabled);
            return metaJsonResponse(out);
        }

        // 5) 最终兜底：空结构（不 500）
        JSONObject empty = announceMeta(kind);
        ArknightsApplication.LOGGER.warn("[announce] announce_meta platform={} kind={} source=empty (upstream failed & fallback missing)",
                clientTag, kind);
        return metaJsonResponse(empty.toJSONString());
    }

    @RequestMapping({"/announce_meta/{platform}/preannouncement.meta.json"})
    public ResponseEntity<byte[]> preannouncementMeta(@PathVariable("platform") String platform) {
        return announceMetaResponse(platform, "preannouncement");
    }

    @RequestMapping({"/announce_meta/{platform}/announcement.meta.json"})
    public ResponseEntity<byte[]> announcementMeta(@PathVariable("platform") String platform) {
        return announceMetaResponse(platform, "announcement");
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
