package com.hypergryph.arknights.game.sandbox;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import com.alibaba.fastjson.serializer.SerializerFeature;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 生息演算「沙洲遗闻」= {@code sandbox_1} / {@code SANDBOX_V2} 引擎（V2 主线 10 端点）。
 *
 * <p>状态位置：{@code userData.sandboxPerm.template.SANDBOX_V2.sandbox_1}。
 * fresh 模板来自官方抓包 {@code 2612171803-1797501804} 的 changeTopic→sandbox_1 delta，
 * 落盘在 {@code data/sandbox/sandboxV2_fresh.json}（{@link #freshState()} 读取并深拷贝）。
 * 教学局初始态/关卡布局/剧本参数来自 {@code data/sandbox/sandboxV2_tutorial.json}
 * （由官方 S2 16 步抓包回放提取，见 {@code work/tmp/sandbox2/v2/gen_tutorial.py}）。
 *
 * <p>入口约定（由 {@code game/sandboxPerm.java} 的 handle 调用）：
 * <ul>
 *   <li>{@link #apply(JSONObject userData, String ep, JSONObject body)}：ep ∈
 *       createGame / guideLoad / battleStart / battleFinish / extract / nextDay / build / homeBuildSave /
 *       eventChoice / settleGame（不带 {@code sandboxV2/} 前缀）；返回完整 HTTP 响应 JSON
 *       （含 {@code playerDataDelta} 及官方该端点的附加字段）；只改 {@code userData}，不写库、不加锁。</li>
 *   <li>{@link #freshState()}：返回一份新的官方 fresh sandbox_1 状态（changeTopic→sandbox_1 用）。</li>
 *   <li>{@link #ensure(JSONObject sandboxPerm)}：确保 {@code template.SANDBOX_V2.sandbox_1} 键存在（null 保持 null，不擅自建局）。</li>
 * </ul>
 *
 * <p>响应 delta 构造：
 * <ul>
 *   <li>除 {@code guideLoad} 外：对 {@code sandboxPerm}（及 dexNav/medal 模块）做「前后状态 diff」，
 *       {@code modified} 为深合并补丁，{@code deleted} 为「父对象待删 key 数组」树
 *       （语义见 work/tools/_sbx_replay.py）；客户端 merge 后 == 引擎持久态。</li>
 *   <li>{@code guideLoad}：官方每次返回 17 个顶层键全量 + {@code collect.pending.achievement} 的 35 项固定子集
 *       （抓包实测；非 diff），见 {@code SandboxV2Ops#fullStateProjection}。</li>
 *   <li>跨模块：只有 {@code createGame} 更新 {@code medal.medals.medal_sandbox_1_02}（驻扎地等级），
 *       {@code battleFinish} 更新 {@code dexNav.enemy.enemies}（新遇敌人）；其它模块不动。</li>
 * </ul>
 */
public final class SandboxV2Engine {
    private SandboxV2Engine() {
    }

    public static final String TOPIC = "sandbox_1";
    public static final String TEMPLATE = "SANDBOX_V2";

    /** 全部已实现端点（纯名）。 */
    public static final String[] ENDPOINTS = {
            "createGame", "guideLoad", "battleStart", "battleFinish", "extract",
            "nextDay", "build", "homeBuildSave", "eventChoice", "settleGame"
    };

    /** 响应附加字段在 playerDataDelta 之前的官方顺序（按端点形态；抓包逐条核对）。 */
    static final String[] EXTRA_ORDER_BATTLE_START = {
            "battleId", "isEnemyRush", "shinyAnimals", "shinyUniEnemy", "lureInsect", "extraRunes"
    };
    static final String[] EXTRA_ORDER_BATTLE_FINISH = {
            "success", "rewards", "randomRewards", "costItems", "isEnemyRush", "enemyRushCount"
    };
    static final String[] EXTRA_ORDER_ITEM = {"item", "toSquad"};
    static final String[] EXTRA_ORDER_EVENT = {"success", "items", "finish"};

    /** 按端点选择 playerDataDelta 之前的附加字段顺序。 */
    static String[] extraOrder(SandboxV2Ops.Ctx c) {
        if (c.extras.containsKey("battleId")) {
            return EXTRA_ORDER_BATTLE_START;
        }
        if (c.extras.containsKey("rewards")) {
            return EXTRA_ORDER_BATTLE_FINISH;
        }
        if (c.extras.containsKey("toSquad")) {
            return EXTRA_ORDER_ITEM;
        }
        if (c.extras.containsKey("item")) {
            return new String[]{"item"};
        }
        if (c.extras.containsKey("finish")) {
            return EXTRA_ORDER_EVENT;
        }
        return new String[0];
    }

    private static final String[] FRESH_FILES = {
            "/data/sandbox/sandboxV2_fresh.json",
            "data/sandbox/sandboxV2_fresh.json"
    };

    private static final String[] TUTORIAL_FILES = {
            "/data/sandbox/sandboxV2_tutorial.json",
            "data/sandbox/sandboxV2_tutorial.json"
    };

    // =====================================================================================
    // 公共 API（freshState/stateOf/ensure 为 sbx-v3 changeTopic 的稳定契约）
    // =====================================================================================

    /** 官方 fresh sandbox_1 状态（每次返回独立深拷贝）。 */
    public static JSONObject freshState() {
        JSONObject o = loadJsonCandidate(FRESH_FILES);
        if (o != null) {
            return o;
        }
        // 兜底：最小结构（正常不会走到；fresh 文件缺失时保证不 NPE）
        JSONObject min = new JSONObject(true);
        JSONObject status = new JSONObject(true);
        status.put("ver", 3);
        status.put("state", 0);
        status.put("ts", 0);
        status.put("isRift", false);
        status.put("isGuide", true);
        status.put("isChallenge", false);
        status.put("mode", 0);
        min.put("status", status);
        return min;
    }

    /** 取 sandboxPerm.template.SANDBOX_V2.sandbox_1（不存在返回 null；null 值也返回 null）。 */
    public static JSONObject stateOf(JSONObject sandboxPerm) {
        if (sandboxPerm == null) {
            return null;
        }
        Object tplObj = sandboxPerm.get("template");
        if (!(tplObj instanceof JSONObject)) {
            return null;
        }
        Object v2Obj = ((JSONObject) tplObj).get(TEMPLATE);
        if (!(v2Obj instanceof JSONObject)) {
            return null;
        }
        Object s1 = ((JSONObject) v2Obj).get("sandbox_1");
        if (s1 instanceof JSONObject) {
            return (JSONObject) s1;
        }
        return null;
    }

    /** 确保 template.SANDBOX_V2.sandbox_1 键存在（值保持 null 时不建局；仅补容器键）。 */
    public static JSONObject ensure(JSONObject sandboxPerm) {
        if (sandboxPerm == null) {
            return null;
        }
        JSONObject tpl = asObject(sandboxPerm.get("template"));
        if (tpl == null) {
            tpl = new JSONObject(true);
            sandboxPerm.put("template", tpl);
        }
        JSONObject v2 = asObject(tpl.get(TEMPLATE));
        if (v2 == null) {
            v2 = new JSONObject(true);
            tpl.put(TEMPLATE, v2);
        }
        if (!v2.containsKey("sandbox_1")) {
            v2.put("sandbox_1", null);
        }
        return v2;
    }

    /** 教学局配置（{@code data/sandbox/sandboxV2_tutorial.json}）；缓存，缺失返回 null。 */
    public static JSONObject loadTutorial() {
        JSONObject cached = CACHED_TUTORIAL;
        if (cached != null) {
            return cached;
        }
        JSONObject t = loadJsonCandidate(TUTORIAL_FILES);
        if (t != null) {
            CACHED_TUTORIAL = t;
        }
        return t;
    }

    private static volatile JSONObject CACHED_TUTORIAL;

    /** 加载整张 sandbox_perm_table.json（按候选路径；失败返回空对象）。 */
    public static JSONObject loadTable() {
        JSONObject cached = CACHED_TABLE;
        if (cached != null) {
            return cached;
        }
        String userDir = System.getProperty("user.dir", ".");
        String[] candidates = {
                System.getProperty("sandbox.perm.table"),
                System.getProperty("sandbox.perm.table"),
                userDir + "/data/excel/sandbox_perm_table.json",
                userDir + "/LocalArknights_rootlocation/data/excel/sandbox_perm_table.json",
                userDir + "/../LocalArknights_rootlocation/data/excel/sandbox_perm_table.json",
                "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/excel/sandbox_perm_table.json",
                "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/excel/sandbox_perm_table.json"
        };
        JSONObject t = loadJsonCandidates(candidates);
        CACHED_TABLE = (t != null) ? t : new JSONObject(true);
        return CACHED_TABLE;
    }

    private static volatile JSONObject CACHED_TABLE;

    private static JSONObject loadJsonCandidate(String[] rels) {
        String userDir = System.getProperty("user.dir", ".");
        String[] cands = new String[rels.length * 2 + 1];
        int n = 0;
        for (String rel : rels) {
            cands[n++] = userDir + rel;
            cands[n++] = rel;
        }
        cands[n++] = "C:/javacode/LocalArknights/LocalArknights_rootlocation" + rels[0];
        String[] trimmed = new String[n];
        System.arraycopy(cands, 0, trimmed, 0, n);
        return loadJsonCandidates(trimmed);
    }

    private static JSONObject loadJsonCandidates(String[] candidates) {
        for (String cand : candidates) {
            if (cand == null || cand.isEmpty()) {
                continue;
            }
            try {
                File f = new File(cand);
                if (!f.isFile()) {
                    continue;
                }
                JSONObject o = JSONObject.parseObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8),
                        Feature.OrderedField);
                if (o != null) {
                    return o;
                }
            } catch (Throwable ignored) {
                // try next
            }
        }
        return null;
    }

    /** 端点名归一化：支持 "createGame"、"/sandboxPerm/sandboxV2/createGame" 等。 */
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
        if (e.contains("/sandboxV2/")) {
            return e.substring(e.indexOf("/sandboxV2/") + "/sandboxV2/".length());
        }
        if (e.contains("/")) {
            return e.substring(e.lastIndexOf('/') + 1);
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
    // 入口
    // =====================================================================================

    /**
     * V2 端点处理入口。
     *
     * @param ep 不带前缀的端点名：createGame / guideLoad / battleStart / battleFinish / extract /
     *           nextDay / build / homeBuildSave / eventChoice / settleGame
     */
    public static JSONObject apply(JSONObject userData, String ep, JSONObject body) {
        if (userData == null) {
            userData = new JSONObject(true);
        }
        String e = normalizeEndpoint(ep);
        if (!isKnownEndpoint(e)) {
            return emptyResponse();
        }
        JSONObject bodyN = normalizeObject(body);

        // 变更前快照（在任何深补齐/建局之前取）
        JSONObject beforeSp = asObjectCopy(userData.get("sandboxPerm"));
        JSONObject beforeDex = asObjectCopy(userData.get("dexNav"));
        JSONObject beforeMedal = asObjectCopy(userData.get("medal"));

        JSONObject sp = asObject(userData.get("sandboxPerm"));
        JSONObject state = stateOf(sp);
        if (!"createGame".equals(e) && state == null) {
            // 无局（sandbox_1 缺失/null）：安全空 delta，不擅自建局、不改 userData
            return emptyResponse();
        }

        SandboxV2Ops.Ctx c = new SandboxV2Ops.Ctx(userData, sp, state, bodyN, loadTable(), loadTutorial());
        try {
            SandboxV2Ops.dispatch(c, e);
            // 跨模块：summary 同步（day/inChallenge/seasonType）与 V2 奖章（驻扎地等级）
            syncSummary(c);
            syncMedal(c);
            return buildResponse(c, beforeSp, beforeDex, beforeMedal);
        } catch (RuntimeException ex) {
            if (Boolean.getBoolean("sandbox.strict")) {
                throw ex;
            }
            // 生产兜底：不让单个坏请求 500；返回 result!=0，控制器据此不落库
            JSONObject err = emptyResponse();
            err.put("result", 1);
            err.put("error", "sandboxV2 handler error: " + ex);
            return err;
        }
    }

    // =====================================================================================
    // 响应构建 / diff
    // =====================================================================================

    static JSONObject emptyResponse() {
        JSONObject resp = new JSONObject(true);
        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", new JSONObject(true));
        pdd.put("deleted", new JSONObject(true));
        resp.put("playerDataDelta", pdd);
        return resp;
    }

    /** summary.SANDBOX_V2.sandbox_1 = {day, inChallenge, seasonType}（由 V2 状态推导）。 */
    static void syncSummary(SandboxV2Ops.Ctx c) {
        JSONObject sp = c.sp;
        if (sp == null) {
            sp = asObject(c.userData.get("sandboxPerm"));
        }
        JSONObject state = c.state;
        if (sp == null || state == null) {
            return;
        }
        JSONObject summary = asObject(sp.get("summary"));
        if (summary == null) {
            summary = new JSONObject(true);
            sp.put("summary", summary);
        }
        JSONObject v2 = asObject(summary.get("SANDBOX_V2"));
        if (v2 == null) {
            v2 = new JSONObject(true);
            summary.put("SANDBOX_V2", v2);
        }
        JSONObject game = asObject(dig(state, "main", "game"));
        JSONObject status = asObject(state.get("status"));
        JSONObject season = asObject(dig(state, "main", "map", "season"));
        JSONObject s1 = new JSONObject(true);
        s1.put("day", game == null ? 0 : asInt(game.get("day"), 0));
        s1.put("inChallenge", status != null && Boolean.TRUE.equals(status.get("isChallenge")));
        s1.put("seasonType", season == null ? 0 : asInt(season.get("type"), 0));
        v2.put("sandbox_1", s1);
    }

    /**
     * V2 蚀刻章：medal_sandbox_1_02「第一步」= 驻扎地等级提升至 2 级
     * （medal_table.json：template=Sbv2UpgradeBase, unlockParam=["sandbox_1","2"]）。
     * 进度 = min(baseLv, 2)，只增不减（settleGame 重置 baseLv 不回退）；完成形态与
     * MedalHelper 一致：val=[[2,2]]，fts=now，rts=-1；已有 fts>0 的不覆盖。
     */
    static void syncMedal(SandboxV2Ops.Ctx c) {
        JSONObject state = c.state;
        if (state == null) {
            return;
        }
        JSONObject medal = asObject(c.userData.get("medal"));
        JSONObject medals = medal == null ? null : asObject(medal.get("medals"));
        if (medals == null) {
            return;
        }
        JSONObject base = asObject(state.get("base"));
        int baseLv = base == null ? 0 : asInt(base.get("baseLv"), 0);
        final String id = "medal_sandbox_1_02";
        final int target = 2;
        int prog = Math.min(Math.max(baseLv, 0), target);
        JSONObject entry = asObject(medals.get(id));
        if (entry != null && asLong(entry.get("fts"), -1) > 0) {
            return; // 已解锁，不覆盖
        }
        if (entry == null && prog <= 0) {
            return;
        }
        int cur = 0;
        JSONArray val = entry == null ? null : asArray(entry.get("val"));
        if (val != null && val.size() > 0) {
            JSONArray pair = asArray(val.get(0));
            if (pair != null && pair.size() > 0) {
                cur = asInt(pair.get(0), 0);
            }
        }
        if (entry != null && prog <= cur) {
            return;
        }
        JSONObject ne = new JSONObject(true);
        ne.put("id", id);
        if (prog >= target) {
            JSONArray p = new JSONArray();
            p.add(target);
            p.add(target);
            JSONArray v = new JSONArray();
            v.add(p);
            ne.put("val", v);
            ne.put("fts", now());
            ne.put("rts", -1);
        } else {
            JSONArray p = new JSONArray();
            p.add(prog);
            p.add(target);
            JSONArray v = new JSONArray();
            v.add(p);
            ne.put("val", v);
            ne.put("fts", -1);
            ne.put("rts", -1);
        }
        medals.put(id, ne);
        c.medalChanged.add(id);
    }

    private static JSONObject buildResponse(SandboxV2Ops.Ctx c, JSONObject beforeSp,
                                            JSONObject beforeDex, JSONObject beforeMedal) {
        JSONObject afterSp = c.sp != null ? c.sp : asObject(c.userData.get("sandboxPerm"));
        JSONObject mod = new JSONObject(true);
        JSONObject dele = new JSONObject(true);

        if (c.fullState) {
            // guideLoad：官方非 diff，直接下发 17 键全量 + collect 子集
            JSONObject s1 = SandboxV2Ops.fullStateProjection(c);
            JSONObject v2 = new JSONObject(true);
            v2.put("sandbox_1", s1);
            JSONObject tpl = new JSONObject(true);
            tpl.put(TEMPLATE, v2);
            JSONObject patch = new JSONObject(true);
            patch.put("template", tpl);
            mod.put("sandboxPerm", patch);
        } else if (afterSp != null) {
            JSONObject spMod = (beforeSp == null) ? deepCopy(afterSp) : diffObject(beforeSp, afterSp);
            if (spMod != null && !spMod.isEmpty()) {
                mod.put("sandboxPerm", spMod);
            }
            Removed removed = new Removed();
            if (beforeSp != null) {
                collectRemoved(beforeSp, afterSp, new String[]{"sandboxPerm"}, removed);
            }
            if (!removed.entries.isEmpty()) {
                JSONObject dt = removed.toTree();
                for (String k : dt.keySet()) {
                    dele.put(k, dt.get(k));
                }
            }
        }

        // 跨模块：dexNav / medal（只差分发生变化的；引擎不主动创建这两个模块）
        addModuleDiff(mod, "dexNav", beforeDex, asObject(c.userData.get("dexNav")));
        JSONObject afterMedal = asObject(c.userData.get("medal"));
        addModuleDiff(mod, "medal", beforeMedal, afterMedal);

        // 官方 medal 增量下发「完整 entry」（id/val/fts/rts）——对变化项强制补全
        if (!c.medalChanged.isEmpty() && afterMedal != null) {
            JSONObject medals = asObject(afterMedal.get("medals"));
            if (medals != null) {
                JSONObject mMod = asObject(mod.get("medal"));
                if (mMod == null) {
                    mMod = new JSONObject(true);
                    mod.put("medal", mMod);
                }
                JSONObject mm = asObject(mMod.get("medals"));
                if (mm == null) {
                    mm = new JSONObject(true);
                    mMod.put("medals", mm);
                }
                for (String id : c.medalChanged) {
                    JSONObject entry = asObject(medals.get(id));
                    if (entry != null) {
                        mm.put(id, deepCopy(entry));
                    }
                }
            }
        }

        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", mod);
        pdd.put("deleted", dele);

        JSONObject resp = new JSONObject(true);
        for (String k : extraOrder(c)) {
            if (c.extras.containsKey(k)) {
                resp.put(k, c.extras.get(k));
            }
        }
        resp.put("playerDataDelta", pdd);
        if (c.push != null && !c.push.isEmpty()) {
            resp.put("pushMessage", c.push);
        }
        return resp;
    }

    private static void addModuleDiff(JSONObject mod, String name, JSONObject before, JSONObject after) {
        if (before == null && after == null) {
            return;
        }
        if (after == null) {
            return; // 模块被移除（V2 不会发生）
        }
        if (before == null) {
            mod.put(name, deepCopy(after));
            return;
        }
        JSONObject m = diffObject(before, after);
        if (m != null && !m.isEmpty()) {
            mod.put(name, m);
        }
    }

    /** 深 diff：返回 modified 子树（对象递归；数组/标量/null 整体替换）；无变化返回 null。 */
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

    /** 当前时间（秒）；离线回放/单测可用 {@code -Dsandbox.now=<epochSec>} 钉住时间（与 V3 一致）。 */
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
        if (v instanceof java.util.Map) {
            return JSONObject.parseObject(jsonText(v), Feature.OrderedField);
        }
        if (v instanceof java.util.List) {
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
        if (a instanceof JSONObject || a instanceof JSONArray || b instanceof JSONObject || b instanceof JSONArray
                || a instanceof java.util.Map || a instanceof java.util.List
                || b instanceof java.util.Map || b instanceof java.util.List) {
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

    /** 转成 JSONObject（null 或非对象返回 null）；Map 会被规范化。保留 null 值。 */
    static JSONObject asObject(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof JSONObject) {
            return (JSONObject) v;
        }
        if (v instanceof java.util.Map) {
            try {
                return JSONObject.parseObject(jsonText(v), Feature.OrderedField);
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    static JSONObject asObjectCopy(Object v) {
        JSONObject o = asObject(v);
        return o == null ? null : deepCopy(o);
    }

    static JSONArray asArray(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof JSONArray) {
            return (JSONArray) v;
        }
        if (v instanceof java.util.List) {
            try {
                Object a = JSON.parseArray(jsonText(v));
                return a instanceof JSONArray ? (JSONArray) a : null;
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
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

    static long asLong(Object v, long def) {
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        if (v instanceof String) {
            try {
                return Long.parseLong(((String) v).trim());
            } catch (Exception ignored) {
                return def;
            }
        }
        return def;
    }

    /** 取嵌套对象（不存在/非对象返回 null）。 */
    static Object dig(JSONObject root, String... keys) {
        Object cur = root;
        for (String k : keys) {
            if (!(cur instanceof JSONObject)) {
                return null;
            }
            cur = ((JSONObject) cur).get(k);
        }
        return cur;
    }
}
