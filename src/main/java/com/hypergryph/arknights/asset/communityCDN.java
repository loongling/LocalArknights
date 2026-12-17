package com.hypergryph.arknights.asset;

import com.hypergryph.arknights.announce.OfficialFetch;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

@RestController
@RequestMapping("/loongling/localark")
public class communityCDN {
    private static final Logger LOGGER = LogManager.getLogger();

    /**
     * 公告/CDN 本地化内容目录：{@code data/cdn/}（按官方 URL 路径扁平存放；文本存解压后的 UTF-8 明文，二进制原样）。
     * 镜像由 {@code work/tools/_ann_mirror_cdn.py} 生成；缺失文件由本控制器 cache-through 回源并写盘。
     */
    private static final Path CDN_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "cdn").toAbsolutePath().normalize();

    /** 统一本地化前缀（与 OfficialFetch.CDN_PREFIX 一致）。 */
    private static final String LOCALARK = "/loongling/localark";

    /** 允许从 data/cdn 提供的路径前缀（其它一律 404；_manifest.json 等内部文件不暴露）。 */
    private static final String[] CDN_PATH_PREFIXES = {
            "arknights/", "announce/", "hg_web_sdk/", "hg_account_web_sdk/",
            "webview/", "web-static/", "staging/", "static/"
    };

    /** cache-through 单请求总预算（含多 host 重试）。 */
    private static final long CDN_FETCH_BUDGET_MS = 12000L;

    private static final Path EMOJI_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "images", "emojis")
                    .toAbsolutePath().normalize();

    private static final Path AVATAR_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "avatar")
                    .toAbsolutePath().normalize();

    private static final Path BG_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "bg")
                    .toAbsolutePath().normalize();

    private static final Path COVER_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "cover")
                    .toAbsolutePath().normalize();

    private static final Path MUSIC_DIR =
            Paths.get(System.getProperty("user.dir"), "data", "community", "music")
                    .toAbsolutePath().normalize();

    @GetMapping(value = "/emoji/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getEmoji(@PathVariable String fileName) {
        Path file = EMOJI_DIR.resolve(fileName).normalize();

        if (!file.startsWith(EMOJI_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/avatar/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getAvatar(@PathVariable String fileName) {
        Path file = AVATAR_DIR.resolve(fileName).normalize();

        if (!file.startsWith(AVATAR_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/bg/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getBackground(@PathVariable String fileName) {
        Path file = BG_DIR.resolve(fileName).normalize();

        if (!file.startsWith(BG_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/cover/{fileName}", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<Resource> getCover(@PathVariable String fileName) {
        Path file = COVER_DIR.resolve(fileName).normalize();

        if (!file.startsWith(COVER_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    @GetMapping(value = "/music/{fileName}", produces = "audio/mpeg")
    public ResponseEntity<Resource> getMusic(@PathVariable String fileName) {
        Path file = MUSIC_DIR.resolve(fileName).normalize();

        if (!file.startsWith(MUSIC_DIR) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("audio/mpeg"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .body(new FileSystemResource(file));
    }

    // ==================================================================
    // 公告 / 官方 CDN 静态内容本地化（data/cdn + cache-through 回源）
    //
    // 路由（类级 /loongling/localark 下；更具体的 emoji/avatar/bg/cover/music 仍优先命中）：
    //   /loongling/localark/arknights/webview/**  → data/cdn/arknights/webview/**  （源 web.hycdn.cn）
    //   /loongling/localark/announce/**           → data/cdn/announce/**           （源 ak/web.hycdn.cn）
    //   /loongling/localark/hg_web_sdk/**         → data/cdn/hg_web_sdk/**         （源 web.hycdn.cn）
    //   /loongling/localark/hg_account_web_sdk/** → data/cdn/hg_account_web_sdk/** （源 web.hycdn.cn）
    //   /loongling/localark/webview/**            → data/cdn/webview/**            （源 web.hycdn.cn → web-static）
    //   /loongling/localark/web-static/**         → data/cdn/web-static/**         （兼容；源 web-static → web.hycdn.cn）
    //   /loongling/localark/staging/**            → data/cdn/staging/**            （源 web.hycdn.cn）
    // 文本类服务时把内部 host 改写为 /loongling/localark/；二进制原样。
    // ==================================================================

    @GetMapping("/**")
    public ResponseEntity<byte[]> getCdn(HttpServletRequest request) {
        String rawUri = request.getRequestURI();
        // 路径穿越 / 编码穿越 / 反斜杠 / NUL / 内嵌 URL 等一律拒绝（400）
        if (!OfficialFetch.isSafeProxyPath(rawUri)) {
            LOGGER.warn("[announce] cdn reject unsafe path={}", rawUri);
            return jsonError(400, "Bad Request", "invalid path");
        }
        if (!rawUri.startsWith(LOCALARK + "/")) {
            return jsonError(404, "Not Found", "no such cdn path");
        }
        String relRaw = rawUri.substring(LOCALARK.length() + 1);
        String rel = OfficialFetch.decodePath(relRaw);
        if (rel == null || rel.isEmpty() || !isAllowedCdnPath(rel)) {
            return jsonError(404, "Not Found", "no such cdn path");
        }
        Path file = CDN_DIR.resolve(rel).normalize();
        if (!file.startsWith(CDN_DIR)) {
            LOGGER.warn("[announce] cdn reject traversal path={}", rawUri);
            return jsonError(403, "Forbidden", "invalid path");
        }

        // 1) 本地镜像命中
        if (Files.isRegularFile(file)) {
            try {
                byte[] data = Files.readAllBytes(file);
                LOGGER.info("[announce] cdn cache=hit source=local path=/{} bytes={}", rel, data.length);
                return serveCdn(data, rel);
            } catch (Exception e) {
                LOGGER.warn("[announce] cdn read failed path=/{} err={}", rel, e.toString());
                return jsonError(500, "Internal Server Error", "read failed");
            }
        }

        // 2) 缺失 → cache-through 回源（离线开关开启时不访问上游）
        if (OfficialFetch.disableUpstream()) {
            LOGGER.info("[announce] cdn cache=miss source=fallback(upstream disabled) path=/{}", rel);
            return jsonError(404, "Not Found", "not mirrored (upstream disabled)");
        }
        String cdnPath = "/" + rel;
        List<String> hosts = OfficialFetch.proxyUpstreamHosts(cdnPath);
        String upstreamPath = OfficialFetch.proxyUpstreamPath(cdnPath);
        long deadline = System.currentTimeMillis() + CDN_FETCH_BUDGET_MS;
        for (String host : hosts) {
            if (System.currentTimeMillis() >= deadline - 300) {
                break;
            }
            OfficialFetch.FetchResult r = OfficialFetch.fetchUpstream(host, upstreamPath, deadline);
            if (r != null && r.status == 200 && r.body != null) {
                writeCdnFile(file, r.body);
                LOGGER.info("[announce] cdn cache=miss source=upstream host={} path={} status=200 bytes={} -> stored local",
                        host, upstreamPath, r.body.length);
                return serveCdn(r.body, rel);
            }
            if (r != null && r.status < 500) {
                LOGGER.info("[announce] cdn cache=miss source=upstream host={} path={} status={} (not found)",
                        host, upstreamPath, r.status);
                break;
            }
        }
        LOGGER.warn("[announce] cdn cache=miss source=upstream-failed path=/{}", rel);
        return jsonError(404, "Not Found", "cdn resource unavailable");
    }

    private static boolean isAllowedCdnPath(String rel) {
        for (String p : CDN_PATH_PREFIXES) {
            if (rel.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static void writeCdnFile(Path file, byte[] data) {
        Path tmp = null;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            tmp = file.resolveSibling(file.getFileName().toString() + ".tmp." + System.nanoTime());
            Files.write(tmp, data);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (Exception e) {
            LOGGER.debug("[announce] cdn store failed path={} err={}", file, e.toString());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Exception ignore) {
                }
            }
        }
    }

    private static ResponseEntity<byte[]> serveCdn(byte[] data, String rel) {
        byte[] out;
        String contentType;
        if (OfficialFetch.isTextualPath(rel, null)) {
            byte[] plain = OfficialFetch.gunzipIfNeeded(data);
            String text = new String(plain, StandardCharsets.UTF_8);
            out = OfficialFetch.rewriteText(text).getBytes(StandardCharsets.UTF_8);
            contentType = OfficialFetch.contentTypeForPath(rel);
        } else {
            out = data;
            contentType = OfficialFetch.contentTypeForPath(rel);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .contentLength(out.length)
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                .body(out);
    }

    private static ResponseEntity<byte[]> jsonError(int status, String error, String message) {
        String body = "{\"status\":" + status + ",\"error\":\"" + error + "\",\"message\":\"" + message + "\"}";
        return ResponseEntity.status(status)
                .contentType(MediaType.valueOf("application/json;charset=UTF-8"))
                .body(body.getBytes(StandardCharsets.UTF_8));
    }
}
