package com.hypergryph.arknights.announce;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 2026-12-21：本地公告（不访问鹰角官方上游）。
 *
 * <p>配置 {@code config.json -> announce}：
 * <ul>
 *   <li>{@code localEnabled: true}：公告接口改为「本地公告优先/仅本地」；不再回源官方；</li>
 *   <li>{@code localFile}：本地公告 JSON（默认 {@code data/announce_local/announcements.json}，改完保存即热生效，无需重启）；</li>
 *   <li>{@code includeFallback: true}：除本地公告外，再附上本地 fallback 快照里的条目（默认 false = 只显示本地公告）；</li>
 *   <li>{@code disableUpstream: true}：连 CDN cache-through / announce_meta 上游抓取一起关闭。</li>
 * </ul>
 *
 * <p>本地公告 JSON 支持两种写法：{@code {"version":1,"announcements":[...]}} 或直接 {@code [...]}。
 * 单条字段（除 title 外都可省略）：
 * <pre>
 * { "cid":"0001", "title":"标题\\n第二行", "category":1, "displayTime":"2026-12-31",
 *   "updatedAt":1797830000, "sticky":true, "popup":true, "group":"SYSTEM",
 *   "displayType":1, "header":"", "content":"&lt;p&gt;正文 HTML&lt;/p&gt;",
 *   "jumpLink":"", "bannerImageUrl":"" }
 * </pre>
 *
 * <p>由本地公告自动生成：{@code /api/game/bulletinList}、{@code /api/game/bulletin/{cid}}、
 * {@code /config/prod/announce_meta/.../announcement.meta.json}、公告 HTML 页
 * {@code /loongling/localark/announce/local/{cid}.html}。
 */
public final class LocalAnnounce {

    private LocalAnnounce() {
    }

    private static final String DEFAULT_FILE = "data/announce_local/announcements.json";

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

    private static JSONObject annCfg() {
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

    /** 是否启用本地公告（config announce.localEnabled / announce.local.enabled）。 */
    public static boolean enabled() {
        try {
            JSONObject a = annCfg();
            if (a == null) {
                return false;
            }
            if (a.getBooleanValue("localEnabled") || a.getBooleanValue("localOnly")) {
                return true;
            }
            Object l = a.get("local");
            if (l instanceof JSONObject) {
                JSONObject lo = (JSONObject) l;
                return lo.getBooleanValue("enabled") || lo.getBooleanValue("only");
            }
        } catch (Exception ignore) {
        }
        return false;
    }

    /** 本地公告模式下是否附带 fallback 快照条目（默认 false：只显示本地公告）。 */
    public static boolean includeFallback() {
        try {
            JSONObject a = annCfg();
            return a != null && a.getBooleanValue("includeFallback");
        } catch (Exception ignore) {
            return false;
        }
    }

    /** 本地公告文件绝对路径（config announce.localFile，默认 data/announce_local/announcements.json）。 */
    public static String localFilePath() {
        try {
            JSONObject a = annCfg();
            if (a != null) {
                String f = a.getString("localFile");
                if (f != null && !f.trim().isEmpty()) {
                    File file = new File(f.trim());
                    return (file.isAbsolute() ? file : new File(System.getProperty("user.dir"), f.trim())).getPath();
                }
            }
        } catch (Exception ignore) {
        }
        return new File(System.getProperty("user.dir"), DEFAULT_FILE).getPath();
    }

    // ------------------------------------------------------------------
    // 读取 / 规范化
    // ------------------------------------------------------------------

    /** 读取原始条目（每次调用重新读文件 → 保存即热生效）；文件不存在/损坏返回空数组。 */
    public static synchronized JSONArray loadItems() {
        JSONArray out = new JSONArray();
        try {
            File f = new File(localFilePath());
            if (!f.isFile()) {
                return out;
            }
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (text == null || text.trim().isEmpty()) {
                return out;
            }
            Object parsed = JSON.parse(text);
            JSONArray arr = null;
            if (parsed instanceof JSONArray) {
                arr = (JSONArray) parsed;
            } else if (parsed instanceof JSONObject) {
                Object v = ((JSONObject) parsed).get("announcements");
                if (v == null) {
                    v = ((JSONObject) parsed).get("list");
                }
                if (v instanceof JSONArray) {
                    arr = (JSONArray) v;
                }
            }
            if (arr == null) {
                logWarn("[announce][local] 本地公告文件格式不对（应为数组或 {announcements:[...]}）: {}", f.getPath());
                return out;
            }
            for (int i = 0; i < arr.size(); i++) {
                Object o = arr.get(i);
                if (!(o instanceof JSONObject)) {
                    continue;
                }
                JSONObject n = normalize((JSONObject) o, i);
                if (n != null) {
                    out.add(n);
                }
            }
        } catch (Exception e) {
            logWarn("[announce][local] 读取本地公告失败 file={}: {}", localFilePath(), e.toString());
        }
        return out;
    }

    private static JSONObject normalize(JSONObject src, int index) {
        if (src == null) {
            return null;
        }
        String cid = src.getString("cid");
        if (cid == null || cid.trim().isEmpty()) {
            cid = "local" + (index + 1);
        }
        cid = cid.trim();
        if (!OfficialFetch.isSafeCid(cid)) {
            logWarn("[announce][local] 跳过非法 cid={}（仅允许字母/数字/下划线/连字符，1..32 位）", cid);
            return null;
        }
        JSONObject o = new JSONObject(true);
        o.put("cid", cid);
        String title = src.getString("title");
        if (title == null) {
            title = "公告";
        }
        // 客户端换行约定：标题里用字面量 \n（两字符）；表单里真实换行也转成 \n
        title = title.replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\\n");
        o.put("title", title);
        int category = src.getIntValue("category");
        if (category <= 0) {
            category = 1;
        }
        o.put("category", category);
        long now = System.currentTimeMillis() / 1000L;
        long updatedAt = src.getLongValue("updatedAt");
        if (updatedAt <= 0L) {
            updatedAt = now;
        }
        o.put("updatedAt", updatedAt);
        String displayTime = src.getString("displayTime");
        if (displayTime == null || displayTime.trim().isEmpty()) {
            displayTime = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date(updatedAt * 1000L));
        }
        o.put("displayTime", displayTime.trim());
        o.put("sticky", src.getBooleanValue("sticky") || src.getBooleanValue("top"));
        o.put("popup", src.getBooleanValue("popup") || src.getBooleanValue("isPopup"));
        String content = src.getString("content");
        if (content == null) {
            content = "";
        }
        String jumpLink = src.getString("jumpLink");
        if (jumpLink == null) {
            jumpLink = "";
        }
        String header = src.getString("header");
        if (header == null) {
            header = "";
        }
        String banner = src.getString("bannerImageUrl");
        if (banner == null) {
            banner = "";
        }
        int displayType = src.getIntValue("displayType");
        if (displayType <= 0) {
            displayType = !jumpLink.trim().isEmpty() && content.trim().isEmpty() ? 2 : 1;
        }
        o.put("displayType", displayType);
        o.put("header", header);
        o.put("content", content);
        o.put("jumpLink", jumpLink);
        o.put("bannerImageUrl", banner);
        String group = src.getString("group");
        if (group == null || group.trim().isEmpty()) {
            group = category == 2 ? "SYSTEM" : "ACTIVITY";
        }
        o.put("group", group.trim().toUpperCase(Locale.ROOT));
        return o;
    }

    /** 排序：置顶优先 → updatedAt 倒序 → 原顺序（稳定）。 */
    private static List<JSONObject> sorted(List<JSONObject> items) {
        List<JSONObject> out = new ArrayList<>(items);
        out.sort(Comparator
                .comparing((JSONObject o) -> !o.getBooleanValue("sticky"))
                .thenComparing(o -> -o.getLongValue("updatedAt")));
        return out;
    }

    private static List<JSONObject> sortedItems() {
        List<JSONObject> raw = new ArrayList<>();
        JSONArray arr = loadItems();
        for (int i = 0; i < arr.size(); i++) {
            raw.add(arr.getJSONObject(i));
        }
        return sorted(raw);
    }

    /** 按 cid 找本地公告；找不到返回 null。 */
    public static JSONObject find(String cid) {
        if (cid == null) {
            return null;
        }
        List<JSONObject> items = sortedItems();
        for (JSONObject o : items) {
            if (cid.equals(o.getString("cid"))) {
                return o;
            }
        }
        return null;
    }

    /** 本地公告 cid 集合（用于与 fallback 合并时去重）。 */
    private static java.util.Set<String> localCids() {
        java.util.Set<String> s = new java.util.HashSet<>();
        JSONArray arr = loadItems();
        for (int i = 0; i < arr.size(); i++) {
            s.add(arr.getJSONObject(i).getString("cid"));
        }
        return s;
    }

    // ------------------------------------------------------------------
    // /api/game/bulletinList
    // ------------------------------------------------------------------

    private static JSONObject listEntry(JSONObject o) {
        JSONObject e = new JSONObject(true);
        e.put("cid", o.getString("cid"));
        e.put("title", o.getString("title"));
        e.put("category", o.getIntValue("category"));
        e.put("displayTime", o.getString("displayTime"));
        e.put("updatedAt", o.getLongValue("updatedAt"));
        e.put("sticky", o.getBooleanValue("sticky"));
        return e;
    }

    /**
     * 合并模式 {@code /api/game/bulletinList}：以「上游/缓存/fallback」返回的官方列表为底，
     * 把本地公告融合进去（本地公告在前、同 cid 本地覆盖官方；**不删除任何本地公告**；上游条目原样保留）。
     *
     * @param baseJson 上游/缓存/fallback 的原始 response JSON；null/空/损坏时只返回本地公告
     */
    public static String mergeBulletinListJson(String baseJson) {
        JSONArray localArr = loadItems();
        if (localArr.isEmpty()) {
            // 本地公告为空：原样返回官方/fallback（不重排/不丢字段），效果与未开启本地融合一致
            if (baseJson != null && !baseJson.trim().isEmpty()) {
                return OfficialFetch.rewriteText(baseJson);
            }
            JSONObject empty = new JSONObject(true);
            empty.put("status", 0);
            empty.put("code", 0);
            empty.put("msg", "");
            JSONObject d = new JSONObject(true);
            JSONArray l = new JSONArray();
            d.put("list", l);
            JSONObject pp = new JSONObject(true);
            pp.put("popupList", new JSONArray());
            pp.put("defaultPopup", null);
            d.put("popup", pp);
            empty.put("data", d);
            return empty.toJSONString();
        }
        JSONObject root = null;
        if (baseJson != null && !baseJson.trim().isEmpty()) {
            try {
                root = JSON.parseObject(baseJson);
            } catch (Exception e) {
                logWarn("[announce][local] 解析官方 bulletinList 失败，仅返回本地公告: {}", e.toString());
            }
        }
        if (root == null) {
            root = new JSONObject(true);
            root.put("status", 0);
            root.put("code", 0);
            root.put("msg", "");
        }
        JSONObject data = root.getJSONObject("data");
        if (data == null) {
            data = new JSONObject(true);
            root.put("data", data);
        }
        JSONArray list = new JSONArray();
        java.util.Set<String> local = localCids();
        String defaultPopup = null;
        for (JSONObject o : sortedItems()) {
            list.add(listEntry(o));
            if (defaultPopup == null && o.getBooleanValue("popup")) {
                defaultPopup = o.getString("cid");
            }
        }
        JSONArray baseList = data.getJSONArray("list");
        JSONArray basePopupList = new JSONArray();
        String baseDefaultPopup = null;
        JSONObject basePopup = data.getJSONObject("popup");
        if (basePopup != null) {
            baseDefaultPopup = basePopup.getString("defaultPopup");
            if (basePopup.getJSONArray("popupList") != null) {
                basePopupList = basePopup.getJSONArray("popupList");
            }
        }
        if (baseList != null) {
            for (int i = 0; i < baseList.size(); i++) {
                JSONObject e = baseList.getJSONObject(i);
                if (e == null) {
                    continue;
                }
                String cid = e.getString("cid");
                if (cid != null && local.contains(cid)) {
                    continue; // 本地同 cid 覆盖官方
                }
                list.add(e);
            }
        }
        if (defaultPopup == null) {
            defaultPopup = baseDefaultPopup;
        }
        JSONObject popup = new JSONObject(true);
        popup.put("popupList", basePopupList);
        popup.put("defaultPopup", defaultPopup);
        data.put("list", list);
        data.put("popup", popup);
        return OfficialFetch.rewriteText(root.toJSONString());
    }

    /** 兼容旧调用：无官方 base 时只有本地公告。 */
    public static String buildBulletinListJson() {
        return mergeBulletinListJson(null);
    }

    // ------------------------------------------------------------------
    // /api/game/bulletin/{cid}
    // ------------------------------------------------------------------

    /** 生成本地公告详情；cid 不在本地 → null。 */
    public static String buildDetailJson(String cid) {
        JSONObject o = find(cid);
        if (o == null) {
            return null;
        }
        JSONObject root = new JSONObject(true);
        root.put("status", 0);
        root.put("code", 0);
        root.put("msg", "");
        JSONObject data = new JSONObject(true);
        // 关键：data.cid 用请求的 cid（避免旧 fallback 里 data.cid 写错导致客户端不显示/串公告）
        data.put("cid", cid);
        data.put("displayType", o.getIntValue("displayType"));
        data.put("title", o.getString("title"));
        data.put("category", o.getIntValue("category"));
        data.put("header", o.getString("header"));
        data.put("content", o.getString("content"));
        data.put("jumpLink", o.getString("jumpLink"));
        data.put("bannerImageUrl", o.getString("bannerImageUrl"));
        data.put("displayTime", o.getString("displayTime"));
        data.put("updatedAt", o.getLongValue("updatedAt"));
        root.put("data", data);
        return OfficialFetch.rewriteText(root.toJSONString());
    }

    /** 本地公告 cid → 生成 HTML 页；找不到返回 null。 */
    public static String findForAdmin(String cid) {
        return buildDetailJson(cid);
    }

    // ------------------------------------------------------------------
    // announce_meta
    // ------------------------------------------------------------------

    private static int[] dayMonth(String displayTime, long updatedAt) {
        try {
            if (displayTime != null && displayTime.matches("\\d{4}-\\d{1,2}-\\d{1,2}.*")) {
                String[] p = displayTime.split("-");
                int m = Integer.parseInt(p[1]);
                int d = Integer.parseInt(p[2].replaceAll("[^0-9].*$", ""));
                if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                    return new int[]{d, m};
                }
            }
        } catch (Exception ignore) {
        }
        try {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTime(new Date(updatedAt > 0 ? updatedAt * 1000L : System.currentTimeMillis()));
            return new int[]{c.get(java.util.Calendar.DAY_OF_MONTH), c.get(java.util.Calendar.MONTH) + 1};
        } catch (Exception ignore) {
            return new int[]{1, 1};
        }
    }

    private static JSONObject metaEntry(JSONObject o, String base) {
        JSONObject e = new JSONObject(true);
        String cid = o.getString("cid");
        e.put("announceId", cid);
        e.put("title", o.getString("title"));
        e.put("isWebUrl", true);
        String prefix = base == null ? "" : base;
        e.put("webUrl", prefix + "/loongling/localark/announce/local/" + cid + ".html");
        int[] dm = dayMonth(o.getString("displayTime"), o.getLongValue("updatedAt"));
        e.put("day", dm[0]);
        e.put("month", dm[1]);
        e.put("group", o.getString("group"));
        return e;
    }

    /**
     * 合并模式 announce_meta：以「上游/缓存/fallback」官方 meta 为底，把本地公告融合进去：
     *  - announcement：本地公告排在最前（同 announceId 本地覆盖官方），官方现有公告原样保留；
     *    focusAnnounceId：有本地公告时取本地第一条，否则沿用官方；extra 沿用官方；
     *  - preannouncement：不涉及本地公告，原样返回官方/fallback（仅做 URL 改写）。
     *
     * @param baseJson 官方/fallback 原始 meta JSON；null/空时只用本地公告（announcement）
     */
    public static String mergeMetaJson(String kind, String baseJson, String publicBase) {
        String base = publicBase == null ? "" : publicBase;
        if (loadItems().isEmpty() && baseJson != null && !baseJson.trim().isEmpty()) {
            // 本地公告为空：官方/fallback meta 原样改写返回（不重排/不丢字段）
            return OfficialFetch.rewriteMetaJson(baseJson, base);
        }
        JSONObject root = null;
        if (baseJson != null && !baseJson.trim().isEmpty()) {
            try {
                root = JSON.parseObject(baseJson);
            } catch (Exception e) {
                logWarn("[announce][local] 解析官方 announce_meta 失败，仅使用本地公告: {}", e.toString());
            }
        }
        if ("preannouncement".equals(kind)) {
            if (root != null) {
                return OfficialFetch.rewriteMetaJson(root.toJSONString(), base);
            }
            JSONObject pre = new JSONObject(true);
            pre.put("preAnnounceId", "");
            pre.put("actived", false);
            pre.put("preAnnounceType", 0);
            pre.put("preAnnounceUrl", "");
            pre.put("announceList", new JSONArray());
            return pre.toJSONString();
        }
        if (root == null) {
            root = new JSONObject(true);
        }
        JSONArray list = new JSONArray();
        String focus = "";
        java.util.Set<String> local = localCids();
        for (JSONObject o : sortedItems()) {
            list.add(metaEntry(o, base));
            if (focus.isEmpty()) {
                focus = o.getString("cid");
            }
        }
        JSONArray baseList = root.getJSONArray("announceList");
        if (baseList != null) {
            for (int i = 0; i < baseList.size(); i++) {
                JSONObject e = baseList.getJSONObject(i);
                if (e == null) {
                    continue;
                }
                String aid = e.getString("announceId");
                if (aid != null && local.contains(aid)) {
                    continue; // 本地同 announceId 覆盖官方
                }
                list.add(e);
            }
        }
        if (focus.isEmpty() && root.getString("focusAnnounceId") != null) {
            focus = root.getString("focusAnnounceId");
        }
        root.put("focusAnnounceId", focus);
        root.put("announceList", list);
        if (!root.containsKey("extra")) {
            JSONObject extra = new JSONObject(true);
            extra.put("enable", false);
            extra.put("name", "");
            root.put("extra", extra);
        }
        return OfficialFetch.rewriteMetaJson(root.toJSONString(), base);
    }

    /** 兼容旧调用：没有官方 base 时只有本地公告。 */
    public static String buildMetaJson(String kind, String publicBase) {
        return mergeMetaJson(kind, null, publicBase);
    }

    // ------------------------------------------------------------------
    // 本地公告 HTML 页（announce_meta.webUrl 指向）
    // ------------------------------------------------------------------

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** 渲染本地公告页；cid 不存在返回 null。正文 content 按 HTML 原样输出（与官方公告页一致）。 */
    public static String renderPage(String cid) {
        JSONObject o = find(cid);
        if (o == null) {
            return null;
        }
        String title = esc(o.getString("title") == null ? "" : o.getString("title").replace("\\n", " "));
        String header = esc(o.getString("header"));
        String banner = OfficialFetch.rewriteText(o.getString("bannerImageUrl"));
        String content = OfficialFetch.rewriteText(o.getString("content"));
        String jump = o.getString("jumpLink");
        String display = esc(o.getString("displayTime"));
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">");
        sb.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,minimum-scale=1\">");
        sb.append("<title>").append(title).append(" | LocalArknights 公告</title>");
        sb.append("<style>")
                .append("html,body{margin:0;padding:0;background:#f4f4f4;color:#222;font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;}")
                .append(".wrap{max-width:820px;margin:0 auto;background:#fff;min-height:100vh;box-shadow:0 0 16px rgba(0,0,0,.06);}")
                .append(".banner{width:100%;display:block;}")
                .append(".head{padding:22px 20px 6px;font-size:22px;font-weight:700;line-height:1.4;text-align:center;}")
                .append(".sub{padding:0 20px;color:#666;font-size:13px;text-align:center;}")
                .append(".body{padding:14px 22px 40px;font-size:15px;line-height:1.8;word-break:break-word;}")
                .append(".body img{max-width:100%;height:auto;display:block;margin:10px auto;}")
                .append(".body a{color:#1f6fb2;}")
                .append(".jump{margin:14px 20px;padding:12px 16px;background:#f0f6fb;border-radius:8px;font-size:14px;word-break:break-all;}")
                .append("</style></head><body><div class=\"wrap\">");
        if (banner != null && !banner.isEmpty()) {
            sb.append("<img class=\"banner\" src=\"").append(esc(banner)).append("\" alt=\"\">");
        }
        sb.append("<div class=\"head\">").append(title).append("</div>");
        if (!header.isEmpty()) {
            sb.append("<div class=\"sub\">").append(header).append("</div>");
        }
        if (!display.isEmpty()) {
            sb.append("<div class=\"sub\" style=\"margin-top:6px\">").append(display).append("</div>");
        }
        sb.append("<div class=\"body\">").append(content == null ? "" : content).append("</div>");
        if (jump != null && !jump.isEmpty()) {
            sb.append("<div class=\"jump\">跳转链接：<a href=\"").append(esc(jump)).append("\">")
                    .append(esc(jump)).append("</a></div>");
        }
        sb.append("</div></body></html>");
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // 管理：增/改/删（写文件，热生效）
    // ------------------------------------------------------------------

    private static synchronized boolean writeItems(JSONArray items) throws Exception {
        File f = new File(localFilePath());
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建目录: " + dir);
        }
        JSONObject root = new JSONObject(true);
        root.put("version", 1);
        root.put("announcements", items);
        String pretty = JSON.toJSONString(root, true);
        File tmp = new File(f.getPath() + ".tmp");
        Files.write(tmp.toPath(), pretty.getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    private static String nextCid(java.util.Set<String> used) {
        int max = 0;
        for (String c : used) {
            if (c != null && c.matches("local\\d+")) {
                try {
                    max = Math.max(max, Integer.parseInt(c.substring(5)));
                } catch (Exception ignore) {
                }
            }
        }
        int n = max + 1;
        String cid = "local" + n;
        while (used.contains(cid)) {
            n++;
            cid = "local" + n;
        }
        return cid;
    }

    /**
     * 新增或更新一条本地公告（cid 相同=更新；无 cid/不存在=新增），写盘后立即生效。
     * @return 保存后的规范化条目；校验失败抛 IllegalArgumentException。
     */
    public static synchronized JSONObject addOrUpdate(JSONObject input) {
        if (input == null) {
            throw new IllegalArgumentException("缺少公告内容");
        }
        String title = input.getString("title");
        if (title == null || title.trim().isEmpty()) {
            throw new IllegalArgumentException("标题不能为空");
        }
        JSONArray old = loadItems();
        java.util.Set<String> used = new java.util.LinkedHashSet<>();
        for (int i = 0; i < old.size(); i++) {
            used.add(old.getJSONObject(i).getString("cid"));
        }
        String cid = input.getString("cid");
        if (cid == null || cid.trim().isEmpty()) {
            cid = nextCid(used);
        }
        cid = cid.trim();
        if (!OfficialFetch.isSafeCid(cid)) {
            throw new IllegalArgumentException("cid 只能用字母/数字/下划线/连字符，1..32 位");
        }
        JSONObject in = new JSONObject(true);
        in.putAll(input);
        in.put("cid", cid);
        in.put("title", title.trim());
        JSONObject norm = normalize(in, old.size());
        if (norm == null) {
            throw new IllegalArgumentException("公告内容不合法");
        }
        boolean replaced = false;
        JSONArray out = new JSONArray();
        for (int i = 0; i < old.size(); i++) {
            JSONObject o = old.getJSONObject(i);
            if (cid.equals(o.getString("cid"))) {
                out.add(norm);
                replaced = true;
            } else {
                out.add(o);
            }
        }
        if (!replaced) {
            out.add(norm);
        }
        try {
            writeItems(out);
        } catch (Exception e) {
            throw new IllegalStateException("写入本地公告失败: " + e.getMessage(), e);
        }
        log("[announce][local] 保存本地公告 cid={} {} title={} file={}",
                cid, replaced ? "更新" : "新增", norm.getString("title"), localFilePath());
        return norm;
    }

    /** 删除一条本地公告；不存在返回 false。 */
    public static synchronized boolean delete(String cid) {
        if (cid == null || cid.trim().isEmpty()) {
            return false;
        }
        JSONArray old = loadItems();
        JSONArray out = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < old.size(); i++) {
            JSONObject o = old.getJSONObject(i);
            if (cid.trim().equals(o.getString("cid"))) {
                removed = true;
            } else {
                out.add(o);
            }
        }
        if (!removed) {
            return false;
        }
        try {
            writeItems(out);
        } catch (Exception e) {
            throw new IllegalStateException("写入本地公告失败: " + e.getMessage(), e);
        }
        log("[announce][local] 删除本地公告 cid={} file={}", cid, localFilePath());
        return true;
    }
}
