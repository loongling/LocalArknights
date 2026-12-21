package com.hypergryph.arknights.announce;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 游戏内公告：接入官服动态接口（bulletinList / bulletin/{cid} / gameBulletin 外壳）。
 *
 * <p>链路：
 * <ul>
 *   <li>{@code GET /gameBulletin}：官方公告中心 SPA 外壳（ak-webview.hypergryph.com），URL 改写后返回；
 *       失败回退 {@code data/cdn/announce/fallback/gameBulletin.html}；</li>
 *   <li>{@code GET /api/game/bulletinList}：官方列表（19 项 + popup），失败回退 {@code bulletinList.json}；</li>
 *   <li>{@code GET /api/game/bulletin/{cid}}：官方详情，失败回退 {@code bulletins/{cid}.json}，再失败回 legacy not-found；</li>
 *   <li>{@code GET/POST /analytics/collect}：继续吞掉埋点。</li>
 * </ul>
 *
 * <p>所有文本里的内部 CDN host（web.hycdn.cn / ak.hycdn.cn / web-static.hg-cdn.com）统一改写为
 * **{@code /loongling/localark/}**——静态资源由 {@code asset/communityCDN} 从 {@code data/cdn/} 提供
 * （缺失时 cache-through 回源），本控制器不再做逐请求在线代理。
 *
 * <p>缓存/回源/fallback 统一由 {@link OfficialFetch} 负责；{@code -Dannounce.disableUpstream=true}
 * 或 config {@code announce.disableUpstream} 开启后强制走 fallback 快照（不访问上游、不读缓存）。
 */
@RestController
public class GameBulletinController {

    private static final MediaType TEXT_HTML = MediaType.valueOf("text/html;charset=UTF-8");
    private static final MediaType APPLICATION_JSON = MediaType.valueOf("application/json;charset=UTF-8");

    /** 旧版空列表结构（上游与 fallback 都不可用时的兜底） */
    private static final String EMPTY_LIST_JSON =
            "{\"status\":0,\"code\":0,\"msg\":\"\",\"data\":{\"list\":[],\"popup\":{\"popupList\":[],\"defaultPopup\":null}}}";
    /** 旧版 not-found 结构（未知 cid 且 fallback 无快照时的兜底） */
    private static final String NOT_FOUND_JSON =
            "{\"status\":0,\"code\":1,\"msg\":\"not found\",\"data\":null}";

    private static final String MINIMAL_HTML =
            "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                    + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,user-scalable=no\">"
                    + "<title>公告</title></head><body style=\"background:#111;color:#ddd;"
                    + "font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;text-align:center;padding-top:40%\">"
                    + "<p>暂时没有公告</p></body></html>";

    private static void log(String fmt, Object... args) {
        try {
            ArknightsApplication.LOGGER.info(fmt, args);
        } catch (Exception ignore) {
        }
    }

    private static void logWarn(String fmt, Object... args) {
        try {
            ArknightsApplication.LOGGER.warn(fmt, args);
        } catch (Exception ignore) {
        }
    }

    // ------------------------------------------------------------------
    // /gameBulletin
    // ------------------------------------------------------------------

    /**
     * 公告中心 SPA 外壳。透传 target/platform/channel/subChannel/lang 等 query（丢弃 u8_token 等敏感参数）。
     * 返回改写后的官方 HTML；失败回退 fallback 快照（同一改写函数）。
     */
    @GetMapping(value = {"/gameBulletin", "/gameBulletin/"}, produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> gameBulletin(HttpServletRequest request) {
        String q = sanitizeQuery(request == null ? null : request.getQueryString());
        String fetchPath = q.isEmpty() ? "/gameBulletin" : "/gameBulletin?" + q;
        boolean localMode = LocalAnnounce.enabled();
        boolean offline = OfficialFetch.disableUpstream();
        // 合并模式：/gameBulletin SPA 壳仍照常取官方（本地公告通过 /api/game/bulletinList 融合进列表）；
        // 只有 disableUpstream=true 才强制走本地 fallback 壳
        boolean skipUpstream = offline;
        byte[] body = null;
        String src = null;
        if (!skipUpstream) {
            OfficialFetch.FetchResult r = OfficialFetch.get(OfficialFetch.HOST_AK_WEBVIEW, fetchPath, "/gameBulletin", "html");
            if (r != null && r.status == 200 && r.body != null) {
                body = r.body;
                src = r.source == null ? "upstream" : r.source;
            } else {
                body = OfficialFetch.readFallback("gameBulletin.html");
                if (body != null) {
                    src = "fallback";
                } else {
                    OfficialFetch.FetchResult st = OfficialFetch.getStale(OfficialFetch.HOST_AK_WEBVIEW, "/gameBulletin");
                    if (st != null && st.body != null) {
                        body = st.body;
                        src = st.source;
                    }
                }
            }
        } else {
            // 本地公告/离线：不访问官方上游；SPA 壳用本地镜像的 fallback（其 JS 会请求本站 /api/game/bulletinList）
            body = OfficialFetch.readFallback("gameBulletin.html");
            if (body != null) {
                src = localMode ? "local-fallback" : "fallback";
            }
        }
        if (body == null) {
            logWarn("[announce] gameBulletin source=none (local/offline & fallback missing)");
            return ResponseEntity.status(503).contentType(TEXT_HTML).body(MINIMAL_HTML);
        }
        String text = OfficialFetch.rewriteText(new String(body, StandardCharsets.UTF_8));
        log("[announce] gameBulletin source={} bytes={} target={} offline={} localEnabled={}",
                src, text.getBytes(StandardCharsets.UTF_8).length, queryParam(q, "target"), offline, localMode);
        return ResponseEntity.ok().contentType(TEXT_HTML).body(text);
    }

    // ------------------------------------------------------------------
    // /api/game/bulletinList
    // ------------------------------------------------------------------

    @GetMapping({"/api/game/bulletinList", "/api/game/bulletinList/"})
    public ResponseEntity<byte[]> bulletinList(HttpServletRequest request) {
        String q = sanitizeQuery(request == null ? null : request.getQueryString());
        String fetchPath = "/api/game/bulletinList" + (q.isEmpty() ? "" : "?" + q);
        OfficialFetch.FetchResult r = OfficialFetch.get(OfficialFetch.HOST_AK_WEBVIEW, fetchPath, "list");
        byte[] body = null;
        String src = null;
        if (r != null && r.status == 200 && r.body != null) {
            body = r.body;
            src = r.source == null ? "upstream" : r.source;
        } else {
            body = OfficialFetch.readFallback("bulletinList.json");
            if (body != null) {
                src = "fallback";
            } else {
                OfficialFetch.FetchResult st = OfficialFetch.getStale(OfficialFetch.HOST_AK_WEBVIEW, fetchPath);
                if (st != null && st.body != null) {
                    body = st.body;
                    src = st.source;
                }
            }
        }
        String baseJson = body == null ? null : new String(body, StandardCharsets.UTF_8);
        // 2026-12-21 合并模式：官方列表（上游/缓存/fallback）+ 本地公告融合（本地在前、同 cid 覆盖、绝不删本地）
        if (LocalAnnounce.enabled()) {
            String merged = LocalAnnounce.mergeBulletinListJson(baseJson);
            log("[announce] bulletinList source={}+local bytes={} target={} offline={} localFile={}",
                    src == null ? "none" : src, merged.getBytes(StandardCharsets.UTF_8).length,
                    queryParam(q, "target"), OfficialFetch.disableUpstream(), LocalAnnounce.localFilePath());
            return jsonBytes(merged);
        }
        if (body == null) {
            logWarn("[announce] bulletinList source=none -> empty list (upstream failed & fallback missing)");
            return jsonBytes(EMPTY_LIST_JSON);
        }
        String out = OfficialFetch.rewriteText(baseJson);
        log("[announce] bulletinList source={} bytes={} target={} offline={}",
                src, out.getBytes(StandardCharsets.UTF_8).length, queryParam(q, "target"), OfficialFetch.disableUpstream());
        return jsonBytes(out);
    }

    // ------------------------------------------------------------------
    // /api/game/bulletin/{cid}
    // ------------------------------------------------------------------

    @GetMapping({"/api/game/bulletin/{cid}", "/api/game/bulletin/{cid}/"})
    public ResponseEntity<byte[]> bulletinDetail(@PathVariable("cid") String cid) {
        if (!OfficialFetch.isSafeCid(cid)) {
            log("[announce] bulletinDetail cid=<invalid> source=notfound");
            return jsonBytes(NOT_FOUND_JSON);
        }
        // 2026-12-21 合并模式：本地存在的 cid 优先本地（同 cid 覆盖官方）；否则照常走官方/缓存/fallback
        if (LocalAnnounce.enabled()) {
            String localOut = LocalAnnounce.buildDetailJson(cid);
            if (localOut != null) {
                log("[announce] bulletinDetail cid={} source=local bytes={} localFile={}",
                        cid, localOut.getBytes(StandardCharsets.UTF_8).length, LocalAnnounce.localFilePath());
                return jsonBytes(localOut);
            }
        }
        String fetchPath = "/api/game/bulletin/" + cid;
        OfficialFetch.FetchResult r = OfficialFetch.get(OfficialFetch.HOST_AK_WEBVIEW, fetchPath, "detail");
        byte[] body = null;
        String src = null;
        if (r != null && r.status == 200 && r.body != null) {
            body = r.body;
            src = r.source == null ? "upstream" : r.source;
        } else {
            body = OfficialFetch.readFallback("bulletins/" + cid + ".json");
            if (body != null) {
                src = "fallback";
            } else {
                OfficialFetch.FetchResult st = OfficialFetch.getStale(OfficialFetch.HOST_AK_WEBVIEW, fetchPath);
                if (st != null && st.body != null) {
                    body = st.body;
                    src = st.source;
                }
            }
        }
        if (body == null) {
            log("[announce] bulletinDetail cid={} source=notfound", cid);
            return jsonBytes(NOT_FOUND_JSON);
        }
        String out = OfficialFetch.rewriteText(new String(body, StandardCharsets.UTF_8));
        if ("fallback".equals(src)) {
            out = normalizeDetailCid(out, cid);
        }
        log("[announce] bulletinDetail cid={} source={} bytes={} offline={} localEnabled={}",
                cid, src, out.getBytes(StandardCharsets.UTF_8).length, OfficialFetch.disableUpstream(),
                LocalAnnounce.enabled());
        return jsonBytes(out);
    }

    // ------------------------------------------------------------------
    // 本地公告 HTML 页（announce_meta 的 webUrl 指向；由 data/announce_local 热生成）
    // ------------------------------------------------------------------

    @GetMapping(value = {"/loongling/localark/announce/local/{cid}.html"},
            produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> localAnnouncePage(@PathVariable("cid") String cid) {
        if (!OfficialFetch.isSafeCid(cid)) {
            return ResponseEntity.notFound().build();
        }
        String html = LocalAnnounce.renderPage(cid);
        if (html == null) {
            log("[announce] localPage cid={} source=notfound", cid);
            return ResponseEntity.notFound().build();
        }
        log("[announce] localPage cid={} source=local bytes={}", cid, html.getBytes(StandardCharsets.UTF_8).length);
        return ResponseEntity.ok().contentType(TEXT_HTML).body(html);
    }

    /** fallback 详情里 data.cid 写错时按请求 cid 归一（避免串公告/客户端不显示）。 */
    private static String normalizeDetailCid(String json, String cid) {
        try {
            JSONObject root = JSONObject.parseObject(json);
            JSONObject data = root == null ? null : root.getJSONObject("data");
            if (data != null && !cid.equals(data.getString("cid"))) {
                data.put("cid", cid);
                return root.toJSONString();
            }
        } catch (Exception ignore) {
        }
        return json;
    }

    // ------------------------------------------------------------------
    // /analytics/collect（原样保留：吞掉埋点）
    // ------------------------------------------------------------------

    /** 埋点上报：直接吞掉 */
    @RequestMapping(value = {"/analytics/collect", "/analytics/collect/"}, method = {
            RequestMethod.POST,
            RequestMethod.GET})
    public JSONObject analyticsCollect() {
        JSONObject out = new JSONObject(true);
        out.put("code", 0);
        out.put("status", 0);
        out.put("msg", "");
        return out;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** 过滤 query：丢弃 u8_token 等敏感参数，其余原样透传（保持顺序）。 */
    static String sanitizeQuery(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : raw.split("&")) {
            if (seg.isEmpty()) {
                continue;
            }
            int eq = seg.indexOf('=');
            String key = eq >= 0 ? seg.substring(0, eq) : seg;
            String k = key.toLowerCase(Locale.ROOT);
            if (k.contains("token") || k.contains("secret") || k.contains("password") || k.contains("auth")) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(seg);
        }
        return sb.toString();
    }

    private static String queryParam(String query, String name) {
        if (query == null || query.isEmpty() || name == null) {
            return "";
        }
        for (String seg : query.split("&")) {
            int eq = seg.indexOf('=');
            String key = eq >= 0 ? seg.substring(0, eq) : seg;
            if (name.equals(key)) {
                return eq >= 0 ? seg.substring(eq + 1) : "";
            }
        }
        return "";
    }

    private static ResponseEntity<byte[]> jsonBytes(String json) {
        return ResponseEntity.ok()
                .contentType(APPLICATION_JSON)
                .body(json.getBytes(StandardCharsets.UTF_8));
    }
}
