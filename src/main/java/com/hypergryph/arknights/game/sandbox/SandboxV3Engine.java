package com.hypergryph.arknights.game.sandbox;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.hypergryph.arknights.core.function.MedalHelper;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 生息演算 SANDBOX_V3（sandbox_2 / 「重启锚点」）纯状态引擎。
 *
 * <p>入口：{@link #apply(JSONObject, String, JSONObject)}。不依赖 Spring / DB / 日志框架，
 * 只读写传入的 userData（原地修改 userData.sandboxPerm 以及 tshop/medal/status/inventory 等跨模块节点），
 * 返回与 HTTP 响应同构的 JSON（playerDataDelta + 附加字段）。
 *
 * <p>delta 由「操作前后状态 diff」自动生成：
 * <ul>
 *   <li>modified：对象递归深合并，数组/标量/null 整体替换；</li>
 *   <li>deleted：删除树，叶子为「父对象待删 key 数组」；</li>
 *   <li>客户端 merge(pre, delta) 后与引擎内存态等价（自洽）。</li>
 * </ul>
 *
 * <p>表：默认自动加载 sandbox_perm_table.json（见 {@link #loadTable()}），也可通过
 * {@link #apply(JSONObject, String, JSONObject, JSONObject)} 显式传入整张表。
 */
public final class SandboxV3Engine {

    public static final String TOPIC = "sandbox_2";

    /** 全部已实现端点（纯名）。 */
    public static final String[] ENDPOINTS = {
            "createGame", "chooseBand", "initRecruit", "getDailyRecruitList", "dailyRecruit",
            "battleStart", "battleFinish", "settleGame", "unlockTech", "homeEnter", "homeSave",
            "homeUpgrade", "homeShopBuy", "productionHarvest", "productionRefresh", "changeDefend",
            "nextDay", "eventChoice", "switchMode", "changeTopic", "pinTopic",
            "eatFood", "giveUpGame",
            // S3（2612171934）商店族：
            "homeShopSell", "shopSell", "shopBuy", "shopRefresh", "shopBuyRecruit"
    };

    private SandboxV3Engine() {
    }

    // =====================================================================================
    // 公共 API
    // =====================================================================================

    /** 纯逻辑入口：userData 整份；endpoint 可为纯端点名或完整 URL；body 为请求体（可 null）。 */
    public static JSONObject apply(JSONObject userData, String endpoint, JSONObject body) {
        return apply(userData, endpoint, body, null);
    }

    /**
     * 带显式表的入口（离线单测/回放用）。table 为整张 sandbox_perm_table.json；传 null 走自动加载。
     */
    public static JSONObject apply(JSONObject userData, String endpoint, JSONObject body, JSONObject table) {
        if (userData == null) {
            userData = new JSONObject(true);
        }
        JSONObject tbl = (table != null) ? table : loadTable();
        String ep = normalizeEndpoint(endpoint);

        // 快照必须在深补齐之前取（raw）：这样老账号/空账号被 ensureState 补出来的 key
        // （如 sandbox_2:null → fresh、current:null、SANDBOX_V2.sandbox_1:null）会进入 modified，
        // 客户端合并后与服务器态一致（1538 changeTopic / 存量账号首次请求）。
        Object rawSpObj = userData.get("sandboxPerm");
        JSONObject beforeSp;
        if (rawSpObj instanceof JSONObject) {
            beforeSp = deepCopy((JSONObject) rawSpObj);
        } else if (rawSpObj instanceof java.util.Map) {
            beforeSp = JSONObject.parseObject(JSON.toJSONString(rawSpObj));
        } else {
            beforeSp = new JSONObject(true);
        }

        // 老账号/空账号深补齐
        JSONObject sp = mergeTemplate(userData);

        if (!isKnownEndpoint(ep)) {
            // 未实现/未抓到的端点：返回安全空 delta（不抛异常）
            return emptyResponse();
        }

        // 归一化 body（Spring 反序列化可能给 LinkedHashMap / ArrayList）
        JSONObject normBody = normalizeObject(body);

        // 跨模块节点快照（meta 是引擎私有节点，不下发；见 buildResponse 注释）
        JSONObject[] beforeModules = new JSONObject[MODULES.length];
        for (int i = 0; i < MODULES.length; i++) {
            beforeModules[i] = deepCopy(userData.getJSONObject(MODULES[i]));
        }

        JSONObject result;
        try {
            SandboxV3Ops.Ctx c = new SandboxV3Ops.Ctx(userData, sp, normBody, tbl);
            SandboxV3Ops.dispatch(c, ep);
            // 蚀刻章：ops 之后、diff 之前统一交给 MedalHelper 评估（只评估 sandbox_2 13 枚；强制项取终态完整 entry）
            applySandboxMedals(c);
            result = buildResponse(c, beforeSp, beforeModules);
        } catch (RuntimeException e) {
            if (Boolean.getBoolean("sandbox.strict")) {
                throw e;
            }
            // 生产环境兜底：不让单个坏请求 500
            JSONObject fallback = emptyResponse();
            fallback.put("result", 1);
            fallback.put("error", "sandbox handler error: " + e);
            return fallback;
        }
        return result;
    }

    /**
     * 沙盒结局故事（/story/finishStory）副作用入口：更新 userData.sandboxPerm 主线 avg 收尾
     * （quest.pending、npc.normal.sandbox_2_node_home），返回
     * {"modified": <sandboxPerm 子树 delta>, "pushMessage":[...]}；非沙盒结局返回 null。
     * 由 story.java 在 finishStory 识别到沙盒结局故事时调用（见 SandboxV3Ops#applyFinishStory 实现说明）。
     */
    public static JSONObject applyFinishStory(JSONObject userData, String storyId) {
        return SandboxV3Ops.applyFinishStory(userData, storyId, null);
    }

    /** 带显式表的 applyFinishStory（离线单测用；table 为 sandbox_perm_table.json，可为 null）。 */
    public static JSONObject applyFinishStory(JSONObject userData, String storyId, JSONObject table) {
        return SandboxV3Ops.applyFinishStory(userData, storyId, table);
    }

    /** 老账号深补齐：保证 userData.sandboxPerm 存在且结构完整（缺 key 用 fresh 模板填，已有进度保留）。返回补齐后的节点。 */
    public static JSONObject mergeTemplate(JSONObject userData) {
        if (userData == null) {
            userData = new JSONObject(true);
        }
        Object raw = userData.get("sandboxPerm");
        JSONObject sp;
        if (raw instanceof JSONObject) {
            sp = (JSONObject) raw;
            ensureState(sp);
        } else if (raw instanceof java.util.Map) {
            sp = normalizeObject((JSONObject) null);
            sp = JSONObject.parseObject(JSON.toJSONString(raw));
            userData.put("sandboxPerm", sp);
            ensureState(sp);
        } else {
            sp = freshNode();
            userData.put("sandboxPerm", sp);
        }
        return sp;
    }

    /** 原地深补齐一个 sandboxPerm 节点；返回同一对象（fresh 缺失时直接返回新 fresh 节点）。 */
    public static JSONObject ensureState(JSONObject sandboxPerm) {
        if (sandboxPerm == null) {
            return freshNode();
        }
        JSONObject tpl = freshNode();
        fillMissing(sandboxPerm, tpl);
        // 已完成成就不得被 fresh 模板重新加回 pending
        JSONObject s2 = sandbox2(sandboxPerm);
        if (s2 != null) {
            JSONObject collect = s2.getJSONObject("collect");
            if (collect != null) {
                JSONObject complete = collect.getJSONObject("complete");
                JSONObject pending = collect.getJSONObject("pending");
                if (complete != null && pending != null) {
                    JSONArray ach = complete.getJSONArray("achievement");
                    JSONObject pendingAch = pending.getJSONObject("achievement");
                    if (ach != null && pendingAch != null) {
                        for (int i = 0; i < ach.size(); i++) {
                            pendingAch.remove(ach.getString(i));
                        }
                    }
                }
            }
        }
        return sandboxPerm;
    }

    /** 全新账号的完整 sandboxPerm 节点（含 isClose/pin/summary.SANDBOX_V2；loadTs=0）。 */
    public static JSONObject freshNode() {
        return JSONObject.parseObject(SandboxDefaults.FRESH_JSON, Feature.OrderedField);
    }

    /** 加载整张 sandbox_perm_table.json（按候选路径；失败返回空对象）。 */
    public static JSONObject loadTable() {
        JSONObject cached = CACHED_TABLE;
        if (cached != null) {
            return cached;
        }
        String userDir = System.getProperty("user.dir", ".");
        String[] candidates = {
                System.getProperty("sandbox.perm.table"),
                userDir + "/data/excel/sandbox_perm_table.json",
                userDir + "/LocalArknights_rootlocation/data/excel/sandbox_perm_table.json",
                userDir + "/../LocalArknights_rootlocation/data/excel/sandbox_perm_table.json",
                "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/excel/sandbox_perm_table.json",
                "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/excel/sandbox_perm_table.json"
        };
        for (String cand : candidates) {
            if (cand == null || cand.isEmpty()) {
                continue;
            }
            try {
                File f = new File(cand);
                if (!f.isFile()) {
                    continue;
                }
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                JSONObject t = JSONObject.parseObject(text, Feature.OrderedField);
                if (t != null) {
                    CACHED_TABLE = t;
                    return t;
                }
            } catch (Throwable ignored) {
                // try next
            }
        }
        JSONObject empty = new JSONObject(true);
        CACHED_TABLE = empty;
        return empty;
    }

    private static volatile JSONObject CACHED_TABLE;

    /** 端点名归一化：支持 "createGame"、"/sandboxPerm/sandboxV3/createGame" 等；V2 等未实现端点返回其路径标识（不在已知列表）。 */
    public static String normalizeEndpoint(String endpoint) {
        if (endpoint == null) {
            return "";
        }
        String e = endpoint.trim();
        int q = e.indexOf('?');
        if (q >= 0) {
            e = e.substring(0, q);
        }
        while (e.endsWith("/")) {
            e = e.substring(0, e.length() - 1);
        }
        if (e.contains("/")) {
            // 完整路径
            if (e.contains("/sandboxV3/")) {
                return e.substring(e.indexOf("/sandboxV3/") + "/sandboxV3/".length());
            }
            if (e.contains("/sandboxV2/")) {
                return "sandboxV2/" + e.substring(e.indexOf("/sandboxV2/") + "/sandboxV2/".length());
            }
            int idx = e.lastIndexOf('/');
            return e.substring(idx + 1);
        }
        return e;
    }

    public static boolean isKnownEndpoint(String ep) {
        if (ep == null) {
            return false;
        }
        for (String k : ENDPOINTS) {
            if (k.equals(ep)) {
                return true;
            }
        }
        return false;
    }

    // =====================================================================================
    // 响应构建 / diff
    // =====================================================================================

    /** 引擎私有元数据节点：跨请求计数器（官方 sync 无可见存储位；放在 sandboxPerm 之外，随 delta 下发以保持自洽）。 */
    public static final String META_KEY = "sandboxPermMeta";

    /**
     * 需要与 sandboxPerm 一起做 diff 的 userData 顶层模块（不含 sandboxPerm 自身）。
     * 注意：引擎私有节点 {@link #META_KEY} 不在其中——它持久化在 userData 里但**不下发**到 delta
     * （官方 modified 顶层只有 sandboxPerm/tshop/medal/dexNav/inventory/status；客户端不需要 meta）。
     * 离线校验时请对 sandboxPermMeta 路径做豁免。
     */
    static final String[] MODULES = {"tshop", "medal", "dexNav", "status", "inventory"};

    static JSONObject emptyResponse() {
        JSONObject resp = new JSONObject(true);
        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", new JSONObject(true));
        pdd.put("deleted", new JSONObject(true));
        resp.put("playerDataDelta", pdd);
        return resp;
    }

    /**
     * 蚀刻章接入 MedalHelper：ops 执行后、diff 计算前统一评估生息演算 13 枚奖章（medal_sandbox_2_ 前缀）。
     *
     * <ul>
     *   <li>seed / 进度 / 解锁 / 合成章由 {@link MedalHelper} 的 Sbv3* 模板计算
     *       （{@code syncAndPutDelta(userData, tmpModified, push, SANDBOX_V3_MEDAL_PREFIX)}，
     *       只评估该前缀，绝不动其它奖章）；</li>
     *   <li>新解锁的 {@code medalFinish} push 追加到现有 pushMessage 之后；</li>
     *   <li>medal 变化由 before→after diff 自动进 modified；为与官方一致，本次变化的与强制项奖章都用
     *       终态完整 entry（id/val/fts/rts）强制写入 modified.medal.medals（纯 diff 只会给变化的 val）；</li>
     *   <li>强制下发：battleFinish→medal_05；homeSave→medal_07+medal_08（值未变也下发，值取 helper 后终态）。</li>
     * </ul>
     */
    private static void applySandboxMedals(SandboxV3Ops.Ctx c) {
        // 快照 helper 之前的 sandbox_2 奖章 fts（用于判定“新完成”：官方在任一子章新完成时
        // 会把合成章 medal_sandbox_2_01（val=[]，fts=-1）随响应一并下发，见 S1 29/77/195）。
        JSONObject medalNodeBefore = c.userData.getJSONObject("medal");
        JSONObject preMedals = medalNodeBefore == null ? null : medalNodeBefore.getJSONObject("medals");
        JSONObject preFts = new JSONObject(true);
        if (preMedals != null) {
            for (String id : preMedals.keySet()) {
                if (id != null && id.startsWith(MedalHelper.SANDBOX_V3_MEDAL_PREFIX)) {
                    JSONObject e = preMedals.getJSONObject(id);
                    preFts.put(id, e == null ? -1L : e.getLongValue("fts"));
                }
            }
        }

        JSONObject tmpModified = new JSONObject(true);
        JSONArray mergedPush = MedalHelper.syncAndPutDelta(c.userData, tmpModified, c.push,
                MedalHelper.SANDBOX_V3_MEDAL_PREFIX);
        if (mergedPush != null) {
            c.push = mergedPush;
        }
        // 需要完整 entry 下发的奖章 id：本次 helper 变化项 ∪ 端点强制项
        java.util.LinkedHashSet<String> fullIds = new java.util.LinkedHashSet<>();
        JSONObject tmpMedal = tmpModified.getJSONObject("medal");
        JSONObject tmpMedals = tmpMedal == null ? null : tmpMedal.getJSONObject("medals");
        if (tmpMedals != null) {
            fullIds.addAll(tmpMedals.keySet());
        }
        fullIds.addAll(c.forceMedalIds);
        if (fullIds.isEmpty()) {
            return;
        }
        JSONObject medalNode = c.userData.getJSONObject("medal");
        JSONObject medals = medalNode == null ? null : medalNode.getJSONObject("medals");
        if (medals == null) {
            return;
        }
        // 子章新完成 → 合成章 medal_sandbox_2_01 随响应一并下发（即使 val/fts 未变）
        boolean childNewlyDone = false;
        for (String id : fullIds) {
            if ("medal_sandbox_2_01".equals(id)) {
                continue;
            }
            JSONObject e = medals.getJSONObject(id);
            if (e == null || e.getLongValue("fts") <= 0) {
                continue;
            }
            long pf = preFts.containsKey(id) ? preFts.getLongValue(id) : -1L;
            if (pf <= 0) {
                childNewlyDone = true;
                break;
            }
        }
        if (childNewlyDone && medals.getJSONObject("medal_sandbox_2_01") != null) {
            fullIds.add("medal_sandbox_2_01");
        }
        for (String medalId : fullIds) {
            JSONObject entry = medals.getJSONObject(medalId);
            if (entry == null) {
                continue;
            }
            JSONObject ms = new JSONObject(true);
            ms.put(medalId, deepCopy(entry));
            JSONObject patch = new JSONObject(true);
            patch.put("medals", ms);
            c.forceModule("medal", patch);
        }
        // 奖章新完成 → 同时下发 social.medalBoardList（= [social.medalBoard]，官方 29/77/195 一致）
        if (childNewlyDone) {
            JSONObject socNode = c.userData.getJSONObject("social");
            if (socNode != null) {
                JSONObject board = socNode.getJSONObject("medalBoard");
                JSONObject item;
                if (board != null) {
                    item = deepCopy(board);
                } else {
                    item = new JSONObject(true);
                    item.put("type", "CUSTOM");
                    item.put("custom", "1");
                    item.put("template", null);
                    item.put("templateMedalList", null);
                }
                JSONArray list = new JSONArray();
                list.add(item);
                socNode.put("medalBoardList", list);
                JSONArray listCopy = new JSONArray();
                listCopy.addAll(list);
                JSONObject patch = new JSONObject(true);
                patch.put("medalBoardList", listCopy);
                c.forceModule("social", patch);
            }
        }
    }

    private static JSONObject buildResponse(SandboxV3Ops.Ctx c, JSONObject beforeSp, JSONObject[] beforeModules) {
        JSONObject sp = c.state;
        JSONObject mod = new JSONObject(true);
        JSONObject dele = new JSONObject(true);

        // sandboxPerm：changeTopic 等需要“非 diff 语义”的端点由 Ops 直接给定 modified.sandboxPerm
        // （整份下发目标主题 / 不把另一主题置 null），其余端点仍走自动 diff。
        if (c.overrideSandboxPermDelta != null) {
            mod.put("sandboxPerm", deepCopy(c.overrideSandboxPermDelta));
        } else {
            JSONObject spMod = diffObject(beforeSp, sp);
            // 官方整份 map 下发（bag.material / inventory.trap / bag.coin 等）：仅当该 map 有变化时才展开为全量
            if (spMod != null && c.fullMapPaths != null) {
                for (String p : c.fullMapPaths) {
                    if (pathGet(spMod, p) != null) {
                        Object full = pathGet(sp, p);
                        if (full != null) {
                            pathSet(spMod, p, deepCopyValue(full));
                        }
                    }
                }
            }
            // 强制下发路径：即使值未变也写入（官方整份/固定字段下发；如 createGame summary.baseLv、
            // battleStart/eventChoice 的整份 troop/shop、battleFinish 的 game/save/bag）
            if (c.forcePaths != null && !c.forcePaths.isEmpty()) {
                if (spMod == null) {
                    spMod = new JSONObject(true);
                }
                for (String p : c.forcePaths) {
                    Object full = pathGet(sp, p);
                    if (full != null) {
                        pathSet(spMod, p, deepCopyValue(full));
                    }
                }
            }
            if (spMod != null && !spMod.isEmpty()) {
                mod.put("sandboxPerm", spMod);
            }
            Removed removed = new Removed();
            collectRemoved(beforeSp, sp, new String[]{"sandboxPerm"}, removed);
            if (!removed.entries.isEmpty()) {
                // toTree() 已含顶层 "sandboxPerm" 一层（collectRemoved 的 path 从 sandboxPerm 起），
                // 直接并入 deleted 根，避免多套一层 sandboxPerm。
                JSONObject dt = removed.toTree();
                for (String k : dt.keySet()) {
                    dele.put(k, dt.get(k));
                }
            }
        }

        // 跨模块（meta 不参与下发）
        for (int i = 0; i < MODULES.length; i++) {
            String name = MODULES[i];
            JSONObject before = beforeModules[i];
            JSONObject after = c.userData.getJSONObject(name);
            if (before == null && after == null) {
                continue;
            }
            if (before == null) {
                mod.put(name, deepCopy(after));
                continue;
            }
            if (after == null) {
                // 模块被移除：用 deleted 顶层 key 列表（官方未见；保守处理）
                JSONArray ks = new JSONArray();
                ks.add(name);
                dele.put(name, ks);
                continue;
            }
            JSONObject m = diffObject(before, after);
            if (m != null && !m.isEmpty()) {
                mod.put(name, m);
            }
        }

        // 强制下发的模块字段（值等于最终状态，保证客户端 merge 自洽）
        if (c.forced != null) {
            for (String name : c.forced.keySet()) {
                JSONObject fv = c.forced.getJSONObject(name);
                JSONObject existing = mod.getJSONObject(name);
                if (existing == null) {
                    mod.put(name, deepCopy(fv));
                } else {
                    SandboxV3Ops.Ctx.mergeJson(existing, fv);
                }
            }
        }

        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", mod);
        pdd.put("deleted", dele);

        JSONObject resp = new JSONObject(true);
        // result 放最前（changeTopic 等）
        if (c.extras.containsKey("result")) {
            resp.put("result", c.extras.get("result"));
        }
        resp.put("playerDataDelta", pdd);
        for (String k : c.extras.keySet()) {
            if ("result".equals(k) || "pushMessage".equals(k)) {
                continue;
            }
            resp.put(k, c.extras.get(k));
        }
        if (c.push != null && !c.push.isEmpty()) {
            resp.put("pushMessage", c.push);
        } else if (c.extras.containsKey("pushMessage")) {
            resp.put("pushMessage", c.extras.get("pushMessage"));
        }
        return resp;
    }

    /** 按点分路径取子节点（仅 JSONObject 链；不存在返回 null）。 */
    static Object pathGet(JSONObject root, String path) {
        if (root == null || path == null) {
            return null;
        }
        Object cur = root;
        for (String seg : path.split("\\.")) {
            if (!(cur instanceof JSONObject)) {
                return null;
            }
            cur = ((JSONObject) cur).get(seg);
            if (cur == null) {
                return null;
            }
        }
        return cur;
    }

    /** 按点分路径写子节点（自动创建中间 JSONObject；用于整份 map 展开）。 */
    static void pathSet(JSONObject root, String path, Object value) {
        if (root == null || path == null) {
            return;
        }
        String[] segs = path.split("\\.");
        JSONObject cur = root;
        for (int i = 0; i < segs.length - 1; i++) {
            JSONObject next = cur.getJSONObject(segs[i]);
            if (next == null) {
                next = new JSONObject(true);
                cur.put(segs[i], next);
            }
            cur = next;
        }
        cur.put(segs[segs.length - 1], value);
    }

    /** 深 diff：返回 modified 子树（对象递归；数组/标量整体替换）；无变化返回 null。 */
    static JSONObject diffObject(JSONObject before, JSONObject after) {
        if (before == null) {
            return deepCopy(after);
        }
        if (after == null) {
            return null;
        }
        JSONObject out = new JSONObject(true);
        for (String k : after.keySet()) {
            Object av = after.get(k);
            if (!before.containsKey(k)) {
                out.put(k, deepCopyValue(av));
                continue;
            }
            Object bv = before.get(k);
            if (av instanceof JSONObject && bv instanceof JSONObject) {
                JSONObject sub = diffObject((JSONObject) bv, (JSONObject) av);
                if (sub != null && !sub.isEmpty()) {
                    out.put(k, sub);
                }
            } else if (!jsonEquals(bv, av)) {
                out.put(k, deepCopyValue(av));
            }
        }
        return out;
    }

    /** 收集被删 key：before 有 after 无；嵌套对象递归。 */
    static void collectRemoved(JSONObject before, JSONObject after, String[] path, Removed out) {
        if (before == null || after == null) {
            return;
        }
        for (String k : before.keySet()) {
            if (!after.containsKey(k)) {
                out.add(path, k);
            } else {
                Object bv = before.get(k);
                Object av = after.get(k);
                if (bv instanceof JSONObject && av instanceof JSONObject) {
                    String[] np = new String[path.length + 1];
                    System.arraycopy(path, 0, np, 0, path.length);
                    np[path.length] = k;
                    collectRemoved((JSONObject) bv, (JSONObject) av, np, out);
                }
            }
        }
    }

    /** 删除树构造器：entries = [(父对象路径, 待删 key)]。 */
    static final class Removed {
        final java.util.List<String[]> entries = new java.util.ArrayList<>();
        final java.util.List<String> keys = new java.util.ArrayList<>();

        void add(String[] path, String key) {
            entries.add(path);
            keys.add(key);
        }

        JSONObject toTree() {
            JSONObject root = new JSONObject(true);
            for (int i = 0; i < entries.size(); i++) {
                String[] p = entries.get(i);
                JSONObject node = root;
                for (int j = 0; j < p.length - 1; j++) {
                    JSONObject child = node.getJSONObject(p[j]);
                    if (child == null) {
                        child = new JSONObject(true);
                        node.put(p[j], child);
                    }
                    node = child;
                }
                String last = p[p.length - 1];
                JSONArray arr = node.getJSONArray(last);
                if (arr == null) {
                    arr = new JSONArray();
                    node.put(last, arr);
                }
                arr.add(keys.get(i));
            }
            return root;
        }
    }

    // =====================================================================================
    // 通用工具
    // =====================================================================================

    static JSONObject o() {
        return new JSONObject(true);
    }

    static JSONArray a() {
        return new JSONArray();
    }

    /**
     * 当前时间（秒）。默认取系统时钟；离线回放/单测可用 {@code -Dsandbox.now=<epochSec>} 钉住时间
     * （每个请求前由 harness 设置；生产环境不设置，走真实时间）。
     */
    static long now() {
        String p = System.getProperty("sandbox.now");
        if (p != null && !p.isEmpty()) {
            try {
                return Long.parseLong(p.trim());
            } catch (Exception ignored) {
            }
        }
        return System.currentTimeMillis() / 1000L;
    }

    /** JSON 序列化保留 null 值（fastjson 默认会丢弃 null key；官方数据里 null 是值，不能丢）。 */
    static String jsonText(Object o) {
        return JSON.toJSONString(o, SerializerFeature.WriteMapNullValue,
                SerializerFeature.DisableCircularReferenceDetect);
    }

    static JSONObject deepCopy(JSONObject src) {
        if (src == null) {
            return null;
        }
        return JSONObject.parseObject(jsonText(src), Feature.OrderedField);
    }

    static Object deepCopyValue(Object v) {
        if (v instanceof JSONObject) {
            return JSONObject.parseObject(jsonText(v), Feature.OrderedField);
        }
        if (v instanceof JSONArray) {
            return JSON.parseArray(jsonText(v));
        }
        return v;
    }

    static boolean jsonEquals(Object a, Object b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (a instanceof Number && b instanceof Number) {
            return ((Number) a).longValue() == ((Number) b).longValue()
                    && Double.compare(((Number) a).doubleValue(), ((Number) b).doubleValue()) == 0;
        }
        if (a instanceof JSONObject || a instanceof JSONArray || b instanceof JSONObject || b instanceof JSONArray) {
            // 键序无关比较（对象按 key 排序；数组保持顺序）
            return JSON.toJSONString(a, SerializerFeature.WriteMapNullValue, SerializerFeature.MapSortField,
                    SerializerFeature.DisableCircularReferenceDetect)
                    .equals(JSON.toJSONString(b, SerializerFeature.WriteMapNullValue, SerializerFeature.MapSortField,
                            SerializerFeature.DisableCircularReferenceDetect));
        }
        return a.equals(b);
    }

    static JSONObject normalizeObject(JSONObject src) {
        if (src == null) {
            return new JSONObject(true);
        }
        if (src.getClass() == JSONObject.class) {
            return src;
        }
        JSONObject out = JSONObject.parseObject(jsonText(src), Feature.OrderedField);
        return out == null ? new JSONObject(true) : out;
    }

    static JSONObject sandbox2(JSONObject state) {
        if (state == null) {
            return null;
        }
        JSONObject tpl = state.getJSONObject("template");
        if (tpl == null) {
            return null;
        }
        JSONObject v3 = tpl.getJSONObject("SANDBOX_V3");
        if (v3 == null) {
            return null;
        }
        return v3.getJSONObject(TOPIC);
    }

    static void fillMissing(JSONObject dst, JSONObject tpl) {
        fillMissing(dst, tpl, "");
    }

    static void fillMissing(JSONObject dst, JSONObject tpl, String path) {
        // 动态集合：npc.normal 的 NPC 条目会随剧情推进被删除（deleted.npc.normal[...]），
        // 不能因为 fresh 模板里有 node_01 就重新加回（否则已通关账号会“复活”已删除的 NPC）。
        boolean dynamicMap = path.endsWith("npc.normal");
        for (String k : tpl.keySet()) {
            Object tv = tpl.get(k);
            if (!dst.containsKey(k)) {
                if (dynamicMap) {
                    continue;
                }
                dst.put(k, deepCopyValue(tv));
                continue;
            }
            Object dv = dst.get(k);
            if (tv instanceof JSONObject) {
                String childPath = path.isEmpty() ? k : path + "." + k;
                if (dv instanceof JSONObject) {
                    fillMissing((JSONObject) dv, (JSONObject) tv, childPath);
                } else if (dv == null) {
                    dst.put(k, deepCopyValue(tv));
                }
            }
            // 数组/标量：保留已有值
        }
    }

    static String asString(Object v, String def) {
        if (v == null) {
            return def;
        }
        return String.valueOf(v);
    }

    static int asInt(Object v, int def) {
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        if (v instanceof String) {
            try {
                return Integer.parseInt(((String) v).trim());
            } catch (Exception ignored) {
                return def;
            }
        }
        return def;
    }

    static String itemType(JSONObject table, String itemId) {
        if (table == null || itemId == null) {
            return "";
        }
        JSONObject items = table.getJSONObject("itemData");
        if (items == null) {
            return "";
        }
        JSONObject it = items.getJSONObject(itemId);
        if (it == null) {
            return "";
        }
        return it.getString("itemType");
    }
}
