package com.hypergryph.arknights.announce;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.function.resolveConfig;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 游戏内公告 / 官方 CDN 上游抓取器。
 *
 * <p>本机 hosts 把 {@code ak-webview.hypergryph.com}、{@code web.hycdn.cn}、{@code web-static.hg-cdn.com}
 * 指到了 127.0.0.1，因此不能用普通 {@code HttpURLConnection}/{@code URL} 直连，也不能依赖系统 DNS：
 * <ul>
 *   <li>解析顺序：{@code config.json} 的 {@code announce.hostIps.<host>} → 系统 DNS（非回环）→
 *       UDP DNS（223.5.5.5 / 114.114.114.114 / 119.29.29.29）→ 内置 fallback IP；解析结果缓存 10 分钟并记住成功 IP；</li>
 *   <li>HTTPS：{@code SSLSocket} 直连候选 IP:443，SNI = 目标 host，默认校验证书 + 主机名，
 *       仅当校验握手失败时回退到宽松 TrustManager 并记日志；</li>
 *   <li>HTTP/1.1：手写 GET，支持 Content-Length / chunked / EOF，读超时与总预算有界；</li>
 *   <li>gzip：上游文本资源（css/js）是「内容本身 gzip 但无 Content-Encoding 头」，按 gzip 魔数解压；</li>
 *   <li>内存 + 磁盘缓存（{@code data/announce_cache/}），TTL 可按 kind 配置；</li>
 *   <li>{@code -Dannounce.disableUpstream=true} 或 config {@code announce.disableUpstream/offline} 强制离线；
 *       此时 {@link #get} / {@link #getStale} 一律返回 null，由调用方走 fallback 快照。</li>
 * </ul>
 *
 * <p>同时提供一组**纯逻辑** public static 方法（URL 改写、路径→上游映射、路径安全、meta 映射、publicBase 展开等），
 * 供 {@code communityCDN}、{@code prod} 与离线单测（T71/T89）复用。
 */
public final class OfficialFetch {

    private static final Logger LOGGER = LogManager.getLogger();

    private OfficialFetch() {
    }

    // ------------------------------------------------------------------
    // 常量
    // ------------------------------------------------------------------

    public static final String HOST_AK_WEBVIEW = "ak-webview.hypergryph.com";
    public static final String HOST_AK_CONF = "ak-conf.hypergryph.com";
    public static final String HOST_WEB = "web.hycdn.cn";
    public static final String HOST_AK = "ak.hycdn.cn";
    public static final String HOST_WEB_STATIC = "web-static.hg-cdn.com";

    /** 所有内部 CDN 资源统一本地化的前缀（communityCDN 提供，data/cdn 存放）。 */
    public static final String CDN_PREFIX = "/loongling/localark/";

    /** 允许上游访问的 host 白名单（固定，禁止任意 host）。 */
    public static final Set<String> ALLOWED_HOSTS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            HOST_AK_WEBVIEW, HOST_AK_CONF, HOST_WEB, HOST_AK, HOST_WEB_STATIC)));

    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64)";

    /** 内置 fallback IP（2026-12-17 实测；主策略仍是 UDP DNS，这里只在 DNS 失败时兜底）。 */
    private static final Map<String, String[]> BUILTIN_IPS = new LinkedHashMap<>();

    static {
        BUILTIN_IPS.put(HOST_AK_WEBVIEW, new String[]{"43.145.18.240"});
        BUILTIN_IPS.put(HOST_AK_CONF, new String[]{"110.75.170.196", "110.75.170.197"});
        BUILTIN_IPS.put(HOST_WEB, new String[]{
                "112.45.32.37", "112.45.32.36", "112.45.32.38", "112.45.32.43",
                "112.45.32.41", "112.45.32.42", "112.45.32.40", "112.45.32.39"});
        BUILTIN_IPS.put(HOST_AK, new String[]{
                "125.66.115.8", "125.66.115.7", "125.66.115.9", "125.66.115.10",
                "118.183.41.29", "118.183.41.37", "219.145.171.40",
                "118.123.20.59", "125.66.115.51", "125.66.115.52", "118.123.20.58"});
        BUILTIN_IPS.put(HOST_WEB_STATIC, new String[]{
                "155.102.4.141", "155.102.4.142", "155.102.4.143", "155.102.4.144",
                "155.102.4.145", "155.102.4.146", "155.102.4.147", "155.102.4.148"});
    }

    private static final String[] DNS_SERVERS = {"223.5.5.5", "114.114.114.114", "119.29.29.29"};
    private static final long DNS_TTL_MS = 10 * 60 * 1000L;
    private static final long LAST_GOOD_TTL_MS = 30 * 60 * 1000L;
    private static final int MAX_IP_ATTEMPTS = 2;
    private static final long DEFAULT_FETCH_BUDGET_MS = 10000L;
    private static final long TOTAL_BUDGET_MS = 12000L;
    private static final int MAX_BODY_BYTES = 32 * 1024 * 1024;
    private static final long MEM_MAX_BYTES = 2L * 1024 * 1024;
    private static final long DISK_MAX_BYTES = 16L * 1024 * 1024;
    private static final long HDR_MAX_BYTES = 64 * 1024;

    private static final Map<String, Integer> DEFAULT_TTL = new LinkedHashMap<>();

    static {
        DEFAULT_TTL.put("html", 300);
        DEFAULT_TTL.put("list", 60);
        DEFAULT_TTL.put("detail", 300);
        DEFAULT_TTL.put("meta", 300);
        DEFAULT_TTL.put("asset", 21600);
    }

    // ------------------------------------------------------------------
    // 纯逻辑：URL 改写
    // ------------------------------------------------------------------

    /**
     * 把官方文本资源里的内部 CDN host 改写为本站统一前缀 {@code /loongling/localark/}。
     *
     * <p>规则（https / http / 协议相对三态；外链域名不动）：
     * <ul>
     *   <li>{@code https://web.hycdn.cn/}、{@code https://ak.hycdn.cn/}、{@code https://web-static.hg-cdn.com/} → {@code /loongling/localark/}</li>
     *   <li>{@code http://...} 与 {@code //host/} 同理</li>
     * </ul>
     * 先替换 {@code https://}/{@code http://} 再替换 {@code //}，避免把 {@code https://} 截成 {@code https:/}。
     */
    public static String rewriteText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        // https 绝对地址
        out = out.replace("https://web.hycdn.cn/", CDN_PREFIX);
        out = out.replace("https://ak.hycdn.cn/", CDN_PREFIX);
        out = out.replace("https://web-static.hg-cdn.com/", CDN_PREFIX);
        // http 绝对地址
        out = out.replace("http://web.hycdn.cn/", CDN_PREFIX);
        out = out.replace("http://ak.hycdn.cn/", CDN_PREFIX);
        out = out.replace("http://web-static.hg-cdn.com/", CDN_PREFIX);
        // 协议相对地址（前面不能是 ':'，否则会误伤已被替换后的残留；这里只处理剩余项）
        out = out.replace("//web.hycdn.cn/", CDN_PREFIX);
        out = out.replace("//ak.hycdn.cn/", CDN_PREFIX);
        out = out.replace("//web-static.hg-cdn.com/", CDN_PREFIX);
        // 公告中心 webview 资源已统一收进 announce/webview（缓存/上游旧文本里的 arknights/webview 一并改指向）
        out = out.replace(CDN_PREFIX + "arknights/webview/", CDN_PREFIX + "announce/webview/");
        return out;
    }

    private static String trimTrailingSlash(String s) {
        if (s == null) {
            return "";
        }
        String out = s.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /**
     * 把单条 meta URL（webUrl / preAnnounceUrl）里的内部 host 改写为 {@code {publicBase}/loongling/localark/...}。
     *
     * <p>同时支持 fallback 快照里已本地化好的 {@code {server}:{port}/loongling/localark/...}
     * （或 {@code {server}} 模板）占位符：按当前 publicBase 展开，保证离线快照也不指向官服域名。
     */
    public static String rewriteMetaUrl(String url, String publicBase) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String base = trimTrailingSlash(publicBase);
        String prefix = base.isEmpty() ? CDN_PREFIX : base + CDN_PREFIX;
        String[] prefixes = {
                "https://ak.hycdn.cn/", "https://web.hycdn.cn/", "https://web-static.hg-cdn.com/",
                "http://ak.hycdn.cn/", "http://web.hycdn.cn/", "http://web-static.hg-cdn.com/",
                "//ak.hycdn.cn/", "//web.hycdn.cn/", "//web-static.hg-cdn.com/"
        };
        for (String p : prefixes) {
            if (url.startsWith(p)) {
                return prefix + url.substring(p.length());
            }
        }
        // 已本地化的 fallback 快照：{server}:{port}/loongling/localark/... 或 {server}/...
        String placeholder = "{server}:{port}";
        if (url.startsWith(placeholder + CDN_PREFIX)) {
            return base + url.substring(placeholder.length());
        }
        String placeholderNoPort = "{server}";
        if (url.startsWith(placeholderNoPort + CDN_PREFIX)) {
            return base + url.substring(placeholderNoPort.length());
        }
        return url;
    }

    /**
     * 对 announce_meta 原始 JSON 文本做前缀替换（保留字段顺序、其余字节、query 与 {@code {code}} 占位符）。
     * 只替换内部 host 前缀，不碰外链（pay/bbs/weibo 等）。
     *
     * <p>fallback 快照已把内部 host 预改写为 {@code {server}:{port}/loongling/localark/...} 占位符，
     * 这里按当前 publicBase 展开（publicBase 为空时回退为根相对 {@code /loongling/localark/...}）。
     */
    public static String rewriteMetaJson(String rawJson, String publicBase) {
        if (rawJson == null || rawJson.isEmpty()) {
            return rawJson;
        }
        String base = trimTrailingSlash(publicBase);
        String prefix = base.isEmpty() ? CDN_PREFIX : base + CDN_PREFIX;
        String out = rawJson;
        out = out.replace("https://ak.hycdn.cn/", prefix);
        out = out.replace("https://web.hycdn.cn/", prefix);
        out = out.replace("https://web-static.hg-cdn.com/", prefix);
        out = out.replace("http://ak.hycdn.cn/", prefix);
        out = out.replace("http://web.hycdn.cn/", prefix);
        out = out.replace("http://web-static.hg-cdn.com/", prefix);
        out = out.replace("//ak.hycdn.cn/", prefix);
        out = out.replace("//web.hycdn.cn/", prefix);
        out = out.replace("//web-static.hg-cdn.com/", prefix);
        // fallback 快照里的本地化占位符（先长后短，避免 {server}:{port} 被 {server} 截断）
        out = out.replace("{server}:{port}" + CDN_PREFIX, prefix);
        out = out.replace("{server}" + CDN_PREFIX, prefix);
        return out;
    }

    // ------------------------------------------------------------------
    // 纯逻辑：publicBase（{server}:{port} 占位符，复用 resolveConfig.expand）
    // ------------------------------------------------------------------

    /**
     * 默认 publicBase 原始模板：{@code {server}:{port}}；若 {@code server.url} 本身已经带端口则用 {@code {server}}，避免重复端口。
     * 传入完整 config（或 null）→ 返回模板字符串（不展开）。
     */
    public static String defaultPublicBaseRaw(JSONObject config) {
        String url = null;
        try {
            JSONObject srv = config == null ? null : config.getJSONObject("server");
            if (srv != null) {
                url = srv.getString("url");
            }
        } catch (Exception ignore) {
        }
        if (url != null) {
            String rest = url.trim();
            int i = rest.indexOf("://");
            if (i >= 0) {
                rest = rest.substring(i + 3);
            }
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                rest = rest.substring(0, slash);
            }
            int colon = rest.lastIndexOf(':');
            // 排除 IPv6 字面量（[...]）里的冒号
            if (colon > 0 && colon < rest.length() - 1 && rest.indexOf(']') < colon) {
                return "{server}";
            }
        }
        return "{server}:{port}";
    }

    /**
     * 当前生效的 publicBase：{@code resolveConfig.expand(announce.publicBase 或默认 "{server}:{port}")}，去掉尾部 '/'。
     * 例：部署 config 的 {@code server.url={server}}（不带端口）+ {@code server.http=port}、无 announce 节点时，
     * 默认展开为 {@code {server}:{port}}；即完全由 config 驱动，代码不写死 IP/端口。
     */
    public static String effectivePublicBase() {
        JSONObject cfg = null;
        try {
            cfg = ArknightsApplication.serverConfig;
        } catch (Exception ignore) {
        }
        JSONObject ann = null;
        try {
            ann = cfg == null ? null : cfg.getJSONObject("announce");
        } catch (Exception ignore) {
        }
        String raw = null;
        try {
            raw = ann == null ? null : ann.getString("publicBase");
        } catch (Exception ignore) {
        }
        if (raw == null || raw.trim().isEmpty()) {
            raw = defaultPublicBaseRaw(cfg);
        }
        String expanded;
        try {
            expanded = resolveConfig.expand(raw.trim());
        } catch (Exception e) {
            expanded = raw.trim();
        }
        if (expanded == null) {
            expanded = "";
        }
        expanded = trimTrailingSlash(expanded);
        // 配置缺失/空 server 时 resolveConfig 可能展开成 http://:80 或 http://:80:80 之类，视为无 publicBase
        if (expanded.matches("^https?://(:\\d*)+$")) {
            return "";
        }
        return expanded;
    }

    // ------------------------------------------------------------------
    // 纯逻辑：announce_meta 映射
    // ------------------------------------------------------------------

    /** platform 归一：IOS/ios → "IOS"；Android/Windows/其它 → "Android"。 */
    public static String metaPlatform(String platform) {
        String p = platform == null ? "" : platform.trim();
        return "ios".equalsIgnoreCase(p) ? "IOS" : "Android";
    }

    public static boolean isMetaKind(String kind) {
        return "announcement".equalsIgnoreCase(kind == null ? "" : kind.trim())
                || "preannouncement".equalsIgnoreCase(kind == null ? "" : kind.trim());
    }

    /** 官方 meta 路径：/config/prod/announce_meta/{Android|IOS}/{announcement|preannouncement}.meta.json */
    public static String metaUpstreamPath(String platform, String kind) {
        String eff = metaPlatform(platform);
        String k = "preannouncement".equalsIgnoreCase(kind == null ? "" : kind.trim()) ? "preannouncement" : "announcement";
        return "/config/prod/announce_meta/" + eff + "/" + k + ".meta.json";
    }

    /** fallback 文件名：meta_{Android|IOS}_{announcement|preannouncement}.json（相对 data/cdn/announce/fallback/，兼容旧 data/announce_fallback/）。 */
    public static String metaFallbackFile(String platform, String kind) {
        String eff = metaPlatform(platform);
        String k = "preannouncement".equalsIgnoreCase(kind == null ? "" : kind.trim()) ? "preannouncement" : "announcement";
        return "meta_" + eff + "_" + k + ".json";
    }

    // ------------------------------------------------------------------
    // 纯逻辑：本地代理/CDN 路径 → 上游 host 列表 / 上游 path
    // ------------------------------------------------------------------

    private static String stripLocalark(String path) {
        if (path == null) {
            return null;
        }
        String p = path;
        int q = p.indexOf('?');
        if (q >= 0) {
            p = p.substring(0, q);
        }
        int h = p.indexOf('#');
        if (h >= 0) {
            p = p.substring(0, h);
        }
        if (p.startsWith("/loongling/localark")) {
            p = p.substring("/loongling/localark".length());
            if (p.isEmpty()) {
                p = "/";
            }
        }
        return p;
    }

    /**
     * 本地代理/CDN 路径 → 上游候选 host 列表（按优先级）。兼容 {@code /loongling/localark/...}、
     * 旧的 {@code /announce/...}、{@code /arknights/...} 以及裸 cdn path。
     *
     * <p>规则：
     * <ul>
     *   <li>{@code /announce/...}：先判 {@code preannouncement}（→ [web, ak]），再 {@code announcement}（→ [ak, web]）；
     *       {@code /announce/assets/} → [ak, web]；{@code /announce/images/} → [web, ak]；其它 → [web, ak]</li>
     *   <li>{@code /arknights/...}、{@code /hg_web_sdk/...}、{@code /hg_account_web_sdk/...}、{@code /staging/...} → [web]</li>
     *   <li>{@code /webview/...} → [web, web-static]；{@code /web-static/...} → [web-static, web]</li>
     * </ul>
     */
    public static List<String> proxyUpstreamHosts(String localPath) {
        String p = stripLocalark(localPath);
        if (p == null || p.isEmpty() || !p.startsWith("/")) {
            return Collections.emptyList();
        }
        if (p.startsWith("/announce/")) {
            String low = p.toLowerCase(Locale.ROOT);
            if (low.contains("/preannouncement/")) {
                return Arrays.asList(HOST_WEB, HOST_AK);
            }
            if (low.contains("/announcement/")) {
                return Arrays.asList(HOST_AK, HOST_WEB);
            }
            if (p.startsWith("/announce/assets/")) {
                return Arrays.asList(HOST_AK, HOST_WEB);
            }
            if (p.startsWith("/announce/images/")) {
                return Arrays.asList(HOST_WEB, HOST_AK);
            }
            return Arrays.asList(HOST_WEB, HOST_AK);
        }
        if (p.startsWith("/arknights/") || p.startsWith("/hg_web_sdk/")
                || p.startsWith("/hg_account_web_sdk/") || p.startsWith("/staging/")) {
            return Collections.singletonList(HOST_WEB);
        }
        if (p.startsWith("/webview/")) {
            return Arrays.asList(HOST_WEB, HOST_WEB_STATIC);
        }
        if (p.startsWith("/static/")) {
return Collections.singletonList(HOST_WEB);
}
if (p.startsWith("/web-static/")) {
            return Arrays.asList(HOST_WEB_STATIC, HOST_WEB);
        }
        return Collections.emptyList();
    }

    /**
     * 本地代理/CDN 路径 → 上游 path（不含 query）。只对 {@code /web-static/...} 去掉该前缀
     * （`/web-static/webview/static/x` → `/webview/static/x`，对 web-static 与 web.hycdn.cn 都是同一上游 path）；其余原样。
     */
    public static String proxyUpstreamPath(String localPath) {
        String p = stripLocalark(localPath);
        if (p == null || p.isEmpty()) {
            return "/";
        }
        if (p.startsWith("/web-static/")) {
            return p.substring("/web-static".length());
        }
        if (p.equals("/web-static")) {
            return "/";
        }
        return p;
    }

    /** 旧资源回退键：{@code assets/<host><upstreamPath>}（保留给口径/单测；当前 CDN 用 data/cdn 扁平目录）。 */
    public static String fallbackAssetKey(String host, String upstreamPath) {
        String h = host == null ? "" : host.trim();
        String p = upstreamPath == null ? "" : upstreamPath.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        return "assets/" + h + p;
    }

    // ------------------------------------------------------------------
    // 纯逻辑：路径安全 / cid 校验
    // ------------------------------------------------------------------

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    /**
     * 对路径做一次百分号解码（'+' 保持字面量，不按 query 规则转空格）。
     * 非法 % 序列返回 null。
     */
    public static String decodePath(String raw) {
        if (raw == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%') {
                if (i + 2 >= raw.length()) {
                    return null;
                }
                int hi = hexVal(raw.charAt(i + 1));
                int lo = hexVal(raw.charAt(i + 2));
                if (hi < 0 || lo < 0) {
                    return null;
                }
                out.write((hi << 4) | lo);
                i += 2;
            } else if (c < 0x80) {
                out.write(c);
            } else {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                out.write(b, 0, b.length);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * 路径安全校验（用于 {@code /loongling/localark/**} 等代理/CDN 路径）：
     * 拒绝 {@code ..}、编码穿越（%2e/%2f/%5c/%00）、双编码（%25）、反斜杠、NUL/控制字符、{@code ://}、{@code //}、
     * 以及解码后仍含穿越片段的路径；允许 query 存在（只校验 path 部分）。
     */
    public static boolean isSafeProxyPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.length() > 4096) {
            return false;
        }
        String p = rawPath;
        int q = p.indexOf('?');
        if (q >= 0) {
            p = p.substring(0, q);
        }
        if (p.isEmpty() || p.charAt(0) != '/') {
            return false;
        }
        if (p.indexOf('\\') >= 0 || p.indexOf('\0') >= 0) {
            return false;
        }
        String low = p.toLowerCase(Locale.ROOT);
        if (low.contains("..")) {
            return false;
        }
        if (low.contains("%2e") || low.contains("%2f") || low.contains("%5c")
                || low.contains("%00") || low.contains("%25")) {
            return false;
        }
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == ':' || c == '#' || c == '?') {
                return false;
            }
        }
        String dec = decodePath(p);
        if (dec == null) {
            return false;
        }
        if (dec.indexOf('\0') >= 0 || dec.indexOf('\\') >= 0 || dec.indexOf(':') >= 0) {
            return false;
        }
        String decLow = dec.toLowerCase(Locale.ROOT);
        if (decLow.contains("..") || decLow.contains("%2e") || decLow.contains("%2f")
                || decLow.contains("%5c") || decLow.contains("%00") || decLow.contains("%25")) {
            return false;
        }
        // 解码后不允许空段（//）——正常官方资源路径不会出现
        if (dec.contains("//")) {
            return false;
        }
        for (String seg : dec.split("/", -1)) {
            if ("..".equals(seg)) {
                return false;
            }
            for (int i = 0; i < seg.length(); i++) {
                char c = seg.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 公告 cid 仅允许字母/数字/下划线/连字符，1..32 位。 */
    public static boolean isSafeCid(String cid) {
        if (cid == null || cid.isEmpty() || cid.length() > 32) {
            return false;
        }
        for (int i = 0; i < cid.length(); i++) {
            char c = cid.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // 纯逻辑：缓存键 / TTL / 开关 / 目录 / fallback 读取
    // ------------------------------------------------------------------

    /** 缓存键：sha1(host + pathAndQuery) 小写 hex。 */
    public static String cacheKey(String host, String pathAndQuery) {
        String s = (host == null ? "" : host) + (pathAndQuery == null ? "" : pathAndQuery);
        return sha1Hex(s.getBytes(StandardCharsets.UTF_8));
    }

    /** 已配置 TTL 秒数；kind 支持 html / list / detail / meta / asset 及其别名；可用 config {@code announce.ttl} 覆盖。 */
    public static int ttlSeconds(String kind) {
        String k = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        String[] aliases;
        int def;
        switch (k) {
            case "html":
            case "gamebulletin":
                def = 300;
                aliases = new String[]{"html", "gameBulletin", "game_bulletin"};
                break;
            case "list":
            case "bulletinlist":
                def = 60;
                aliases = new String[]{"list", "bulletinList", "bulletin_list"};
                break;
            case "detail":
            case "bulletin":
                def = 300;
                aliases = new String[]{"detail", "bulletin"};
                break;
            case "meta":
                def = 300;
                aliases = new String[]{"meta"};
                break;
            case "asset":
            case "assets":
            case "cdn":
                def = 21600;
                aliases = new String[]{"asset", "assets", "cdn"};
                break;
            default:
                def = 300;
                aliases = new String[]{"default"};
                break;
        }
        try {
            JSONObject ann = announceConfig();
            if (ann == null) {
                return def;
            }
            Object t = ann.get("ttl");
            if (t instanceof Number) {
                int v = ((Number) t).intValue();
                return v >= 0 ? v : def;
            }
            if (t instanceof JSONObject) {
                JSONObject o = (JSONObject) t;
                for (String key : aliases) {
                    if (o.containsKey(key)) {
                        try {
                            int v = o.getIntValue(key);
                            if (v >= 0) {
                                return v;
                            }
                        } catch (Exception ignore) {
                        }
                    }
                }
            }
        } catch (Exception ignore) {
        }
        return def;
    }

    /** 是否强制离线：系统属性 {@code announce.disableUpstream} 或 config {@code announce.disableUpstream/offline} 任一为真。 */
    public static boolean disableUpstream() {
        String prop = System.getProperty("announce.disableUpstream");
        if (truthy(prop)) {
            return true;
        }
        String prop2 = System.getProperty("announce.offline");
        if (truthy(prop2)) {
            return true;
        }
        try {
            JSONObject ann = announceConfig();
            if (ann != null) {
                return ann.getBooleanValue("disableUpstream") || ann.getBooleanValue("offline");
            }
        } catch (Exception ignore) {
        }
        return false;
    }

    private static boolean truthy(String s) {
        if (s == null) {
            return false;
        }
        String v = s.trim().toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("on");
    }

    private static JSONObject announceConfig() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            if (cfg == null) {
                return null;
            }
            Object a = cfg.get("announce");
            return a instanceof JSONObject ? (JSONObject) a : null;
        } catch (Exception ignore) {
            return null;
        }
    }

    private static String configDir(String key, String defaultRel) {
        try {
            JSONObject ann = announceConfig();
            if (ann != null) {
                String d = ann.getString(key);
                if (d != null && !d.trim().isEmpty()) {
                    String v = d.trim();
                    File f = new File(v);
                    return (f.isAbsolute() ? f : new File(System.getProperty("user.dir"), v)).getPath();
                }
            }
        } catch (Exception ignore) {
        }
        return new File(System.getProperty("user.dir"), defaultRel).getPath();
    }

    /**
     * fallback 快照目录（可用 announce.fallbackDir 覆盖）。
     * 默认已随 CDN 资源统一收进 {@code <user.dir>/data/cdn/announce/fallback}
     * （旧目录 {@code data/announce_fallback} 仍作兼容回退）。
     */
    public static String fallbackRoot() {
        String unified = "data/cdn/announce/fallback";
        if (new File(System.getProperty("user.dir"), unified).isDirectory()) {
            return configDir("fallbackDir", unified);
        }
        return configDir("fallbackDir", "data/announce_fallback");
    }

    /** 磁盘缓存目录（默认 {@code <user.dir>/data/announce_cache}，可用 announce.cacheDir 覆盖）。 */
    public static String cacheRoot() {
        return configDir("cacheDir", "data/announce_cache");
    }

    /** 读取 fallback 快照文件（相对 fallbackRoot）；拒绝穿越/绝对路径，不存在返回 null。 */
    public static byte[] readFallback(String relativePath) {
        if (relativePath == null || relativePath.isEmpty()) {
            return null;
        }
        String rel = relativePath.replace('\\', '/');
        if (rel.startsWith("/") || rel.indexOf('\0') >= 0 || rel.contains("..") || rel.contains(":")) {
            return null;
        }
        try {
            File root = new File(fallbackRoot());
            File f = new File(root, rel.replace('/', File.separatorChar));
            String rootPath = root.getCanonicalPath();
            String fPath = f.getCanonicalPath();
            if (!fPath.equals(rootPath) && !fPath.startsWith(rootPath + File.separator)) {
                return null;
            }
            if (!f.isFile()) {
                return null;
            }
            return Files.readAllBytes(f.toPath());
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 内容类型 / 文本判定 / gzip
    // ------------------------------------------------------------------

    private static String extOf(String path) {
        if (path == null) {
            return "";
        }
        String p = path;
        int q = p.indexOf('?');
        if (q >= 0) {
            p = p.substring(0, q);
        }
        int h = p.indexOf('#');
        if (h >= 0) {
            p = p.substring(0, h);
        }
        int slash = p.lastIndexOf('/');
        int dot = p.lastIndexOf('.');
        if (dot < 0 || dot < slash) {
            return "";
        }
        return p.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static final Set<String> TEXT_EXTS = new HashSet<>(Arrays.asList(
            "html", "htm", "css", "js", "mjs", "cjs", "json", "svg", "txt", "xml", "map", "csv", "md", "webmanifest"));

    private static final Set<String> BINARY_EXTS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "gif", "webp", "ico", "bmp", "avif",
            "woff", "woff2", "ttf", "otf", "eot",
            "mp3", "ogg", "wav", "m4a", "mp4", "webm",
            "pdf", "zip", "gz", "wasm", "bin", "dat", "mp4a"));

    /** 是否按文本处理（解压 + UTF-8 改写）。先看扩展名，再看 content-type。 */
    public static boolean isTextualPath(String path, String contentType) {
        String ext = extOf(path);
        if (TEXT_EXTS.contains(ext)) {
            return true;
        }
        if (BINARY_EXTS.contains(ext)) {
            return false;
        }
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("text/") || ct.contains("javascript") || ct.contains("json")
                || ct.contains("xml") || ct.contains("svg") || ct.contains("x-www-form-urlencoded")) {
            return true;
        }
        return false;
    }

    /** 按扩展名给出正确的 Content-Type（文本带 charset=UTF-8）。 */
    public static String contentTypeForPath(String path) {
        String ext = extOf(path);
        switch (ext) {
            case "html":
            case "htm":
                return "text/html;charset=UTF-8";
            case "css":
                return "text/css;charset=UTF-8";
            case "js":
            case "mjs":
            case "cjs":
                return "application/javascript;charset=UTF-8";
            case "json":
            case "map":
            case "webmanifest":
                return "application/json;charset=UTF-8";
            case "svg":
                return "image/svg+xml;charset=UTF-8";
            case "txt":
            case "md":
                return "text/plain;charset=UTF-8";
            case "csv":
                return "text/csv;charset=UTF-8";
            case "xml":
                return "application/xml;charset=UTF-8";
            case "png":
                return "image/png";
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "gif":
                return "image/gif";
            case "webp":
                return "image/webp";
            case "ico":
                return "image/x-icon";
            case "bmp":
                return "image/bmp";
            case "avif":
                return "image/avif";
            case "woff":
                return "font/woff";
            case "woff2":
                return "font/woff2";
            case "ttf":
                return "font/ttf";
            case "otf":
                return "font/otf";
            case "eot":
                return "application/vnd.ms-fontobject";
            case "mp3":
                return "audio/mpeg";
            case "ogg":
                return "audio/ogg";
            case "wav":
                return "audio/wav";
            case "m4a":
                return "audio/mp4";
            case "mp4":
                return "video/mp4";
            case "webm":
                return "video/webm";
            case "wasm":
                return "application/wasm";
            case "pdf":
                return "application/pdf";
            default:
                return "application/octet-stream";
        }
    }

    /** 二进制用上游 Content-Type（仅当本地无法按扩展名判定时），文本统一用本地 Content-Type（保证 charset=UTF-8）。 */
    public static String normalizeContentType(String upstreamType, String path) {
        boolean textual = isTextualPath(path, upstreamType);
        String local = contentTypeForPath(path);
        boolean known = !"application/octet-stream".equals(local);
        String up = upstreamType == null ? "" : upstreamType.trim();
        if (textual) {
            if (known) {
                return local;
            }
            if (!up.isEmpty()) {
                String low = up.toLowerCase(Locale.ROOT);
                if (low.startsWith("text/") || low.contains("json") || low.contains("javascript")
                        || low.contains("xml") || low.contains("svg")) {
                    return low.contains("charset") ? up : up + ";charset=UTF-8";
                }
            }
            return "text/plain;charset=UTF-8";
        }
        if (known) {
            return local;
        }
        if (!up.isEmpty()) {
            return up;
        }
        return local;
    }

    private static boolean isGzipMagic(byte[] b) {
        return b != null && b.length >= 2 && (b[0] & 0xff) == 0x1f && (b[1] & 0xff) == 0x8b;
    }

    /** 若字节是 gzip 流则解压，否则原样返回。 */
    public static byte[] gunzipIfNeeded(byte[] data) {
        if (!isGzipMagic(data)) {
            return data;
        }
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, data.length * 3));
            byte[] buf = new byte[16384];
            int n;
            while ((n = gz.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception e) {
            return data;
        }
    }

    // ------------------------------------------------------------------
    // DNS（绕过 hosts）
    // ------------------------------------------------------------------

    private static final ConcurrentHashMap<String, DnsEntry> DNS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, LastGood> LAST_GOOD = new ConcurrentHashMap<>();

    private static final class DnsEntry {
        final String[] ips;
        final long at;

        DnsEntry(String[] ips, long at) {
            this.ips = ips;
            this.at = at;
        }
    }

    private static final class LastGood {
        final String ip;
        final long at;

        LastGood(String ip, long at) {
            this.ip = ip;
            this.at = at;
        }
    }

    /**
     * 解析 host 的候选 IPv4 列表（已排除回环）。顺序：config override → 系统 DNS 非回环 → UDP DNS + 内置 fallback。
     * 结果缓存 10 分钟；最近成功 IP 前置。
     */
    public static List<String> resolveHost(String host, boolean refresh) {
        if (host == null || host.isEmpty()) {
            return Collections.emptyList();
        }
        long now = System.currentTimeMillis();
        DnsEntry e = DNS_CACHE.get(host);
        if (!refresh && e != null && now - e.at < DNS_TTL_MS) {
            return orderWithLastGood(host, e.ips);
        }
        List<String> ips = new ArrayList<>();
        String source;
        List<String> override = configHostIps(host);
        if (!override.isEmpty()) {
            ips.addAll(override);
            source = "config";
        } else {
            List<String> sys = systemResolve(host, 1500L);
            if (!sys.isEmpty()) {
                ips.addAll(sys);
                source = "system";
            } else {
                List<String> udp = udpDnsResolve(host);
                ips.addAll(udp);
                String[] builtin = BUILTIN_IPS.get(host);
                if (builtin != null) {
                    for (String ip : builtin) {
                        if (!ips.contains(ip)) {
                            ips.add(ip);
                        }
                    }
                }
                source = udp.isEmpty() ? "builtin" : "udp";
            }
        }
        LinkedHashSet<String> dedup = new LinkedHashSet<>(ips);
        ips = new ArrayList<>(dedup);
        boolean changed = e == null || !Arrays.equals(e.ips, ips.toArray(new String[0]));
        DNS_CACHE.put(host, new DnsEntry(ips.toArray(new String[0]), now));
        if (changed || refresh) {
            LOGGER.info("[announce] dns host={} source={} ips={}", host, source, ips);
        }
        return orderWithLastGood(host, ips.toArray(new String[0]));
    }

    private static List<String> orderWithLastGood(String host, String[] ips) {
        List<String> out = new ArrayList<>(Arrays.asList(ips));
        LastGood lg = LAST_GOOD.get(host);
        if (lg != null && System.currentTimeMillis() - lg.at < LAST_GOOD_TTL_MS) {
            out.remove(lg.ip);
            out.add(0, lg.ip);
        }
        return out;
    }

    private static List<String> configHostIps(String host) {
        List<String> out = new ArrayList<>();
        try {
            JSONObject ann = announceConfig();
            if (ann == null) {
                return out;
            }
            Object hi = ann.get("hostIps");
            if (!(hi instanceof JSONObject)) {
                return out;
            }
            Object v = ((JSONObject) hi).get(host);
            if (v instanceof String) {
                addValidIp(out, (String) v);
            } else if (v instanceof JSONArray) {
                for (Object o : (JSONArray) v) {
                    if (o instanceof String) {
                        addValidIp(out, (String) o);
                    }
                }
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    private static void addValidIp(List<String> out, String ip) {
        if (isValidIpv4(ip) && !isLoopback(ip) && !out.contains(ip)) {
            out.add(ip.trim());
        }
    }

    private static boolean isValidIpv4(String ip) {
        if (ip == null) {
            return false;
        }
        String s = ip.trim();
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            for (int i = 0; i < p.length(); i++) {
                if (p.charAt(i) < '0' || p.charAt(i) > '9') {
                    return false;
                }
            }
            try {
                int n = Integer.parseInt(p);
                if (n < 0 || n > 255) {
                    return false;
                }
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLoopback(String ip) {
        return ip == null || ip.startsWith("127.") || ip.equals("0.0.0.0") || ip.equals("::1");
    }

    private static List<String> systemResolve(String host, long timeoutMs) {
        List<String> out = Collections.synchronizedList(new ArrayList<>());
        Thread t = new Thread(() -> {
            try {
                for (InetAddress a : InetAddress.getAllByName(host)) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isAnyLocalAddress()) {
                        String ip = a.getHostAddress();
                        if (!isLoopback(ip)) {
                            out.add(ip);
                        }
                    }
                }
            } catch (Exception ignore) {
            }
        }, "ann-dns-" + host);
        t.setDaemon(true);
        t.start();
        try {
            t.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new ArrayList<>(out);
    }

    private static List<String> udpDnsResolve(String host) {
        for (String srv : DNS_SERVERS) {
            try {
                List<String> ips = dnsQueryA(srv, host, 1500);
                List<String> good = new ArrayList<>();
                for (String ip : ips) {
                    if (isValidIpv4(ip) && !isLoopback(ip) && !good.contains(ip)) {
                        good.add(ip);
                    }
                }
                if (!good.isEmpty()) {
                    return good;
                }
            } catch (Exception ignore) {
            }
        }
        return new ArrayList<>();
    }

    /** 极简 UDP DNS A 记录查询（供绕过 hosts 使用）；失败返回空列表。 */
    private static List<String> dnsQueryA(String server, String host, int timeoutMs) throws IOException {
        int tid = ThreadLocalRandom.current().nextInt(0x10000);
        ByteArrayOutputStream q = new ByteArrayOutputStream(64);
        q.write((tid >> 8) & 0xff);
        q.write(tid & 0xff);
        q.write(0x01);
        q.write(0x00); // RD
        q.write(0x00);
        q.write(0x01); // QDCOUNT=1
        q.write(0x00);
        q.write(0x00);
        q.write(0x00);
        q.write(0x00);
        q.write(0x00);
        q.write(0x00);
        for (String label : host.split("\\.")) {
            byte[] lb = label.getBytes(StandardCharsets.US_ASCII);
            if (lb.length == 0 || lb.length > 63) {
                return Collections.emptyList();
            }
            q.write(lb.length);
            q.write(lb, 0, lb.length);
        }
        q.write(0);
        q.write(0x00);
        q.write(0x01); // QTYPE A
        q.write(0x00);
        q.write(0x01); // QCLASS IN
        byte[] query = q.toByteArray();
        byte[] buf = new byte[4096];
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setSoTimeout(Math.max(200, timeoutMs));
            // 注意：必须用已解析的 InetSocketAddress（IP 字面量），createUnresolved 会导致 DatagramPacket 无地址而发送失败
            sock.send(new DatagramPacket(query, query.length, new InetSocketAddress(server, 53)));
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            sock.receive(resp);
            return parseDnsA(buf, resp.getLength(), tid);
        }
    }

    private static List<String> parseDnsA(byte[] d, int len, int expectId) {
        if (len < 12) {
            return Collections.emptyList();
        }
        int id = ((d[0] & 0xff) << 8) | (d[1] & 0xff);
        int flags = ((d[2] & 0xff) << 8) | (d[3] & 0xff);
        if (id != expectId || (flags & 0x8000) == 0) {
            return Collections.emptyList();
        }
        int rcode = flags & 0x0f;
        if (rcode != 0) {
            return Collections.emptyList();
        }
        int qd = ((d[4] & 0xff) << 8) | (d[5] & 0xff);
        int an = ((d[6] & 0xff) << 8) | (d[7] & 0xff);
        int off = 12;
        for (int i = 0; i < qd; i++) {
            off = skipDnsName(d, len, off);
            if (off < 0 || off + 4 > len) {
                return Collections.emptyList();
            }
            off += 4;
        }
        List<String> ips = new ArrayList<>();
        for (int i = 0; i < an; i++) {
            off = skipDnsName(d, len, off);
            if (off < 0 || off + 10 > len) {
                break;
            }
            int type = ((d[off] & 0xff) << 8) | (d[off + 1] & 0xff);
            int rclass = ((d[off + 2] & 0xff) << 8) | (d[off + 3] & 0xff);
            int rdlen = ((d[off + 8] & 0xff) << 8) | (d[off + 9] & 0xff);
            off += 10;
            if (off + rdlen > len) {
                break;
            }
            if (type == 1 && rclass == 1 && rdlen == 4) {
                ips.add((d[off] & 0xff) + "." + (d[off + 1] & 0xff) + "."
                        + (d[off + 2] & 0xff) + "." + (d[off + 3] & 0xff));
            }
            off += rdlen;
        }
        return ips;
    }

    private static int skipDnsName(byte[] d, int len, int off) {
        int guard = 0;
        while (off >= 0 && off < len && guard++ < 256) {
            int b = d[off] & 0xff;
            if (b == 0) {
                return off + 1;
            }
            if ((b & 0xc0) == 0xc0) {
                return off + 2;
            }
            off += 1 + b;
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // 缓存
    // ------------------------------------------------------------------

    private static final ConcurrentHashMap<String, MemEntry> MEM = new ConcurrentHashMap<>();
    private static final AtomicInteger DISK_TMP_SEQ = new AtomicInteger();

    private static final class MemEntry {
        final byte[] body;
        final String contentType;
        final long fetchedAt;
        final boolean textual;
        final String ip;
        final String host;
        final String pathAndQuery;

        MemEntry(byte[] body, String contentType, long fetchedAt, boolean textual, String ip, String host, String pathAndQuery) {
            this.body = body;
            this.contentType = contentType;
            this.fetchedAt = fetchedAt;
            this.textual = textual;
            this.ip = ip;
            this.host = host;
            this.pathAndQuery = pathAndQuery;
        }
    }

    private static final class DiskEntry {
        final byte[] body;
        final String contentType;
        final long fetchedAt;
        final boolean textual;
        final String ip;
        final String host;
        final String pathAndQuery;

        DiskEntry(byte[] body, String contentType, long fetchedAt, boolean textual, String ip, String host, String pathAndQuery) {
            this.body = body;
            this.contentType = contentType;
            this.fetchedAt = fetchedAt;
            this.textual = textual;
            this.ip = ip;
            this.host = host;
            this.pathAndQuery = pathAndQuery;
        }
    }

    /** 上游抓取结果。source: mem / disk / upstream / stale-mem / stale-disk。 */
    public static final class FetchResult {
        public final int status;
        public final String contentType;
        public final byte[] body;
        public final String source;
        public final String host;
        public final String pathAndQuery;
        public final long fetchedAt;
        public final String ip;
        public final boolean textual;

        FetchResult(int status, String contentType, byte[] body, String source, String host,
                    String pathAndQuery, long fetchedAt, String ip, boolean textual) {
            this.status = status;
            this.contentType = contentType;
            this.body = body;
            this.source = source;
            this.host = host;
            this.pathAndQuery = pathAndQuery;
            this.fetchedAt = fetchedAt;
            this.ip = ip;
            this.textual = textual;
        }

        public boolean ok() {
            return status >= 200 && status < 300 && body != null;
        }

        /** 文本结果（UTF-8 解码，未改写）；非文本或空返回 ""。 */
        public String text() {
            if (body == null || !textual) {
                return "";
            }
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    /** 清空内存缓存（磁盘缓存保留）。 */
    public static void clearMemoryCache() {
        MEM.clear();
    }

    private static DiskEntry readDiskCache(String key) {
        try {
            File dir = new File(cacheRoot());
            File metaF = new File(dir, key + ".meta");
            File bodyF = new File(dir, key + ".body");
            if (!metaF.isFile() || !bodyF.isFile()) {
                return null;
            }
            JSONObject meta = JSONObject.parseObject(new String(Files.readAllBytes(metaF.toPath()), StandardCharsets.UTF_8));
            if (meta == null) {
                return null;
            }
            byte[] body = Files.readAllBytes(bodyF.toPath());
            if (body.length == 0) {
                return null;
            }
            String ct = meta.getString("contentType");
            long fetchedAt = meta.getLongValue("fetchedAt");
            boolean textual = meta.getBooleanValue("textual");
            String ip = meta.getString("ip");
            String host = meta.getString("host");
            String pq = meta.getString("path");
            return new DiskEntry(body, ct, fetchedAt, textual, ip, host, pq);
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeDiskCache(String key, FetchResult r) {
        if (r == null || r.body == null || r.body.length == 0 || r.body.length > DISK_MAX_BYTES) {
            return;
        }
        try {
            File dir = new File(cacheRoot());
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            JSONObject meta = new JSONObject(true);
            meta.put("host", r.host);
            meta.put("path", r.pathAndQuery);
            meta.put("contentType", r.contentType);
            meta.put("fetchedAt", r.fetchedAt);
            meta.put("textual", r.textual);
            meta.put("ip", r.ip);
            meta.put("size", r.body.length);
            byte[] metaBytes = meta.toJSONString().getBytes(StandardCharsets.UTF_8);
            writeAtomic(new File(dir, key + ".body").toPath(), r.body);
            writeAtomic(new File(dir, key + ".meta").toPath(), metaBytes);
        } catch (Exception e) {
            LOGGER.debug("[announce] disk cache write failed: {}", e.toString());
        }
    }

    private static void writeAtomic(Path target, byte[] data) {
        Path dir = target.getParent();
        Path tmp = dir.resolve(target.getFileName().toString() + ".tmp." + DISK_TMP_SEQ.incrementAndGet());
        try {
            Files.write(tmp, data);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (Exception ignore) {
            }
        }
    }

    // ------------------------------------------------------------------
    // 抓取入口（缓存 + 回源）
    // ------------------------------------------------------------------

    public static FetchResult get(String host, String pathAndQuery, String kind) {
        return get(host, pathAndQuery, pathAndQuery, kind, 0L);
    }

    public static FetchResult get(String host, String fetchPathAndQuery, String cacheKeyPath, String kind) {
        return get(host, fetchPathAndQuery, cacheKeyPath, kind, 0L);
    }

    /**
     * 取上游内容：新鲜内存缓存 → 新鲜磁盘缓存 → 回源；回源成功写入内存/磁盘缓存。
     * {@code cacheKeyPath} 仅用于计算缓存键（默认 = fetchPathAndQuery）；{@code deadlineEpochMs<=0} 用默认 10s 预算。
     * 离线模式 / 上游失败返回 null（不自动回 stale，由调用方决定 fallback 与 stale 顺序）。
     */
    public static FetchResult get(String host, String fetchPathAndQuery, String cacheKeyPath, String kind, long deadlineEpochMs) {
        if (disableUpstream()) {
            return null;
        }
        String keyPath = cacheKeyPath == null ? fetchPathAndQuery : cacheKeyPath;
        String key = cacheKey(host, keyPath);
        long now = System.currentTimeMillis();
        int ttl = ttlSeconds(kind);
        MemEntry m = MEM.get(key);
        if (m != null && ttl > 0 && now - m.fetchedAt < ttl * 1000L) {
            LOGGER.info("[announce] fetch host={} path={} cache=hit source=mem bytes={} age={}ms",
                    host, fetchPathAndQuery, m.body.length, now - m.fetchedAt);
            return new FetchResult(200, m.contentType, m.body, "mem", host, fetchPathAndQuery, m.fetchedAt, m.ip, m.textual);
        }
        DiskEntry d = readDiskCache(key);
        if (d != null && ttl > 0 && now - d.fetchedAt < ttl * 1000L) {
            if (d.body.length <= MEM_MAX_BYTES) {
                MEM.put(key, new MemEntry(d.body, d.contentType, d.fetchedAt, d.textual, d.ip, host, fetchPathAndQuery));
            }
            LOGGER.info("[announce] fetch host={} path={} cache=hit source=disk bytes={} age={}ms",
                    host, fetchPathAndQuery, d.body.length, now - d.fetchedAt);
            return new FetchResult(200, d.contentType, d.body, "disk", host, fetchPathAndQuery, d.fetchedAt, d.ip, d.textual);
        }
        long deadline = deadlineEpochMs > 0 ? deadlineEpochMs : now + DEFAULT_FETCH_BUDGET_MS;
        FetchResult r = fetchUpstreamInternal(host, fetchPathAndQuery, deadline);
        if (r == null) {
            LOGGER.warn("[announce] fetch host={} path={} cache=miss source=upstream failed", host, fetchPathAndQuery);
            return null;
        }
        if (r.status >= 200 && r.status < 300 && r.body != null) {
            if (r.body.length <= MEM_MAX_BYTES) {
                MEM.put(key, new MemEntry(r.body, r.contentType, r.fetchedAt, r.textual, r.ip, host, fetchPathAndQuery));
            }
            writeDiskCache(key, r);
            LOGGER.info("[announce] fetch host={} path={} cache=miss source=upstream status={} bytes={} ip={}",
                    host, fetchPathAndQuery, r.status, r.body.length, r.ip);
        } else {
            LOGGER.info("[announce] fetch host={} path={} cache=miss source=upstream status={} (non-2xx)",
                    host, fetchPathAndQuery, r.status);
        }
        return r;
    }

    /** 取过期缓存（内存/磁盘，忽略 TTL）；离线模式返回 null。 */
    public static FetchResult getStale(String host, String cacheKeyPath) {
        if (disableUpstream()) {
            return null;
        }
        String key = cacheKey(host, cacheKeyPath);
        MemEntry m = MEM.get(key);
        if (m != null) {
            LOGGER.info("[announce] fetch host={} path={} cache=hit source=stale-mem bytes={}", host, cacheKeyPath, m.body.length);
            return new FetchResult(200, m.contentType, m.body, "stale-mem", host, cacheKeyPath, m.fetchedAt, m.ip, m.textual);
        }
        DiskEntry d = readDiskCache(key);
        if (d != null) {
            if (d.body.length <= MEM_MAX_BYTES) {
                MEM.put(key, new MemEntry(d.body, d.contentType, d.fetchedAt, d.textual, d.ip, host, cacheKeyPath));
            }
            LOGGER.info("[announce] fetch host={} path={} cache=hit source=stale-disk bytes={}", host, cacheKeyPath, d.body.length);
            return new FetchResult(200, d.contentType, d.body, "stale-disk", host, cacheKeyPath, d.fetchedAt, d.ip, d.textual);
        }
        return null;
    }

    /** 无缓存直连上游（默认预算 10s）。 */
    public static FetchResult fetchUpstream(String host, String pathAndQuery) {
        return fetchUpstreamInternal(host, pathAndQuery, System.currentTimeMillis() + DEFAULT_FETCH_BUDGET_MS);
    }

    /** 无缓存直连上游（显式总预算截止时间）。 */
    public static FetchResult fetchUpstream(String host, String pathAndQuery, long deadlineEpochMs) {
        long deadline = deadlineEpochMs > 0 ? deadlineEpochMs : System.currentTimeMillis() + DEFAULT_FETCH_BUDGET_MS;
        return fetchUpstreamInternal(host, pathAndQuery, deadline);
    }

    private static boolean isSafeUpstreamTarget(String pathAndQuery) {
        if (pathAndQuery == null || pathAndQuery.isEmpty() || pathAndQuery.length() > 4096) {
            return false;
        }
        if (pathAndQuery.charAt(0) != '/') {
            return false;
        }
        for (int i = 0; i < pathAndQuery.length(); i++) {
            char c = pathAndQuery.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || c <= 0x20 || c == 0x7f) {
                return false;
            }
        }
        return true;
    }

    private static String shortErr(Throwable e) {
        if (e == null) {
            return "";
        }
        String s = e.getClass().getSimpleName() + ": " + e.getMessage();
        return s.length() > 180 ? s.substring(0, 180) : s;
    }

    private static FetchResult fetchUpstreamInternal(String host, String pathAndQuery, long deadline) {
        if (host == null || !ALLOWED_HOSTS.contains(host)) {
            LOGGER.warn("[announce] upstream reject host={} (not in whitelist)", host);
            return null;
        }
        if (!isSafeUpstreamTarget(pathAndQuery)) {
            LOGGER.warn("[announce] upstream reject path={} (unsafe)", pathAndQuery);
            return null;
        }
        List<String> ips = resolveHost(host, false);
        if (ips.isEmpty()) {
            LOGGER.warn("[announce] upstream fail host={} path={} no-ip", host, pathAndQuery);
            return null;
        }
        FetchResult last = null;
        int tried = 0;
        for (String ip : ips) {
            if (tried >= MAX_IP_ATTEMPTS) {
                break;
            }
            long remain = deadline - System.currentTimeMillis();
            if (remain < 400) {
                break;
            }
            tried++;
            long remainNow = deadline - System.currentTimeMillis();
            int connectMs = (int) Math.max(350, Math.min(3000, remainNow - 700));
            int readMs = (int) Math.max(600, Math.min(7000, remainNow - 150));
            HttpRaw raw;
            try {
                try {
                    raw = httpsGet(ip, host, pathAndQuery, connectMs, readMs, true);
                } catch (SSLException se) {
                    long remain2 = deadline - System.currentTimeMillis();
                    if (remain2 < 500) {
                        throw se;
                    }
                    LOGGER.warn("[announce] tls verify failed host={} ip={} err={}; retry relaxed", host, ip, shortErr(se));
                    int c2 = (int) Math.max(350, Math.min(3000, remain2 - 700));
                    int r2 = (int) Math.max(600, Math.min(7000, remain2 - 150));
                    raw = httpsGet(ip, host, pathAndQuery, c2, r2, false);
                }
            } catch (Exception e) {
                LOGGER.warn("[announce] upstream connect failed host={} ip={} err={}", host, ip, shortErr(e));
                continue;
            }
            if (raw == null) {
                continue;
            }
            FetchResult r = buildResult(host, pathAndQuery, ip, raw);
            if (r.status >= 200 && r.status < 300) {
                LAST_GOOD.put(host, new LastGood(ip, System.currentTimeMillis()));
                return r;
            }
            if (r.status < 500) {
                // 3xx/4xx：内容级结果，换 IP 无意义，直接返回
                return r;
            }
            last = r;
            LOGGER.warn("[announce] upstream 5xx host={} ip={} status={}", host, ip, r.status);
        }
        return last;
    }

    private static FetchResult buildResult(String host, String pathAndQuery, String ip, HttpRaw raw) {
        String ctRaw = raw.contentType;
        boolean textual = isTextualPath(pathAndQuery, ctRaw);
        byte[] body = raw.body == null ? new byte[0] : raw.body;
        String enc = raw.contentEncoding == null ? "" : raw.contentEncoding.toLowerCase(Locale.ROOT);
        boolean gz = enc.contains("gzip") || enc.contains("x-gzip");
        if (gz || (textual && isGzipMagic(body))) {
            body = gunzipIfNeeded(body);
        }
        String ct = normalizeContentType(ctRaw, pathAndQuery);
        return new FetchResult(raw.status, ct, body, "upstream", host, pathAndQuery, System.currentTimeMillis(), ip, textual);
    }

    // ------------------------------------------------------------------
    // HTTPS GET（SSLSocket + SNI + 手写 HTTP/1.1）
    // ------------------------------------------------------------------

    private static final class HttpRaw {
        final int status;
        final String contentType;
        final String contentEncoding;
        final byte[] body;

        HttpRaw(int status, String contentType, String contentEncoding, byte[] body) {
            this.status = status;
            this.contentType = contentType;
            this.contentEncoding = contentEncoding;
            this.body = body;
        }
    }

    private static volatile SSLContext RELAXED_SSL;

    private static SSLContext relaxedContext() throws Exception {
        SSLContext c = RELAXED_SSL;
        if (c == null) {
            synchronized (OfficialFetch.class) {
                c = RELAXED_SSL;
                if (c == null) {
                    TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }};
                    c = SSLContext.getInstance("TLS");
                    c.init(null, tm, new SecureRandom());
                    RELAXED_SSL = c;
                }
            }
        }
        return c;
    }

    private static HttpRaw httpsGet(String ip, String host, String pathAndQuery, int connectMs, int readMs, boolean strict) throws IOException {
        SSLContext ctx;
        try {
            ctx = strict ? SSLContext.getDefault() : relaxedContext();
        } catch (Exception e) {
            throw new IOException("ssl context: " + e, e);
        }
        SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket();
        try {
            ssl.setSoTimeout(readMs);
            ssl.connect(new InetSocketAddress(ip, 443), connectMs);
            SSLParameters params = ssl.getSSLParameters();
            params.setServerNames(Collections.singletonList(new SNIHostName(host)));
            if (strict) {
                params.setEndpointIdentificationAlgorithm("HTTPS");
            }
            ssl.setSSLParameters(params);
            ssl.startHandshake();
            OutputStream out = ssl.getOutputStream();
            String req = "GET " + pathAndQuery + " HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "User-Agent: " + USER_AGENT + "\r\n"
                    + "Accept: */*\r\n"
                    + "Accept-Encoding: identity\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = new BufferedInputStream(ssl.getInputStream(), 16384);
            return readHttpResponse(in);
        } finally {
            try {
                ssl.close();
            } catch (Exception ignore) {
            }
        }
    }

    private static String readHeaderLine(InputStream in, ByteArrayOutputStream acc, int max) throws IOException {
        while (true) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            if (b == '\n') {
                byte[] arr = acc.toByteArray();
                int n = arr.length;
                if (n > 0 && arr[n - 1] == '\r') {
                    n--;
                }
                return new String(arr, 0, n, StandardCharsets.ISO_8859_1);
            }
            acc.write(b);
            if (acc.size() > max) {
                throw new IOException("header line too long");
            }
        }
    }

    private static HttpRaw readHttpResponse(InputStream in) throws IOException {
        // 1) 读状态行 + 头
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        String statusLine = readHeaderLine(in, line, (int) HDR_MAX_BYTES);
        if (statusLine == null) {
            throw new IOException("empty response");
        }
        int status;
        try {
            String[] parts = statusLine.trim().split("\\s+");
            if (parts.length < 2 || !parts[0].startsWith("HTTP/")) {
                throw new IOException("bad status line: " + statusLine);
            }
            status = Integer.parseInt(parts[1]);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("bad status line: " + statusLine, e);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        long hdrBytes = statusLine.length();
        while (true) {
            line.reset();
            String h = readHeaderLine(in, line, 8192);
            if (h == null) {
                throw new IOException("truncated headers");
            }
            if (h.isEmpty()) {
                break;
            }
            hdrBytes += h.length();
            if (hdrBytes > HDR_MAX_BYTES) {
                throw new IOException("headers too large");
            }
            int colon = h.indexOf(':');
            if (colon > 0) {
                String name = h.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String val = h.substring(colon + 1).trim();
                String old = headers.get(name);
                headers.put(name, old == null ? val : old + ", " + val);
            }
        }
        String ct = headers.get("content-type");
        String ce = headers.get("content-encoding");
        String te = headers.get("transfer-encoding");
        long contentLength = -1;
        String cl = headers.get("content-length");
        if (cl != null) {
            try {
                contentLength = Long.parseLong(cl.trim());
            } catch (Exception ignore) {
                contentLength = -1;
            }
        }
        byte[] body;
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            body = readChunked(in);
        } else if (contentLength >= 0) {
            if (contentLength > MAX_BODY_BYTES) {
                throw new IOException("body too large: " + contentLength);
            }
            body = readFully(in, (int) contentLength);
        } else {
            body = readAll(in);
        }
        return new HttpRaw(status, ct, ce, body);
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) {
                throw new IOException("truncated body: got " + off + "/" + n);
            }
            off += r;
        }
        return buf;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BODY_BYTES) {
                throw new IOException("body too large");
            }
        }
        return out.toByteArray();
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        ByteArrayOutputStream line = new ByteArrayOutputStream(64);
        while (true) {
            line.reset();
            String szLine = readHeaderLine(in, line, 8192);
            if (szLine == null) {
                break;
            }
            int semi = szLine.indexOf(';');
            if (semi >= 0) {
                szLine = szLine.substring(0, semi);
            }
            szLine = szLine.trim();
            if (szLine.isEmpty()) {
                continue;
            }
            int size;
            try {
                size = Integer.parseInt(szLine, 16);
            } catch (Exception e) {
                throw new IOException("bad chunk size: " + szLine);
            }
            if (size == 0) {
                // 读 trailer 直到空行
                while (true) {
                    line.reset();
                    String t = readHeaderLine(in, line, 8192);
                    if (t == null || t.isEmpty()) {
                        break;
                    }
                }
                break;
            }
            if (size < 0 || out.size() + size > MAX_BODY_BYTES) {
                throw new IOException("chunk too large");
            }
            int remaining = size;
            byte[] buf = new byte[8192];
            while (remaining > 0) {
                int want = Math.min(buf.length, remaining);
                int r = in.read(buf, 0, want);
                if (r < 0) {
                    throw new IOException("truncated chunk");
                }
                out.write(buf, 0, r);
                remaining -= r;
            }
            // 吃掉 chunk 末尾 CRLF
            int cr = in.read();
            if (cr == '\r') {
                int lf = in.read();
                if (lf != '\n') {
                    throw new IOException("bad chunk ending");
                }
            } else if (cr != '\n') {
                throw new IOException("bad chunk ending");
            }
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String sha1Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
