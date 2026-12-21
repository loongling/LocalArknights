package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 卫戍协议 V3_1_1（规程）规则数据视图：读取 16 个 JSON（与 {@code data/versions/act3autochess-v3_1_1/} 同构，
 * 由 arkData 官方表构建，落盘于 {@code LocalArknights_rootlocation/data/autochess/}），提供索引与规则查询。
 *
 * <p>纯 Java + fastjson（{@code com.alibaba.fastjson}），<b>不依赖 Spring / 网络 / 数据库</b>。
 * 构造：{@code new AutoChessData(new File(dataDir))} 或 {@code AutoChessData.load(dir)}；加载一次可被多个对局共享（只读、线程安全）。
 *
 * 数据优先级：{@code chess/items} 记录自带字段 &gt; {@code config.economy} &gt; 内置默认值。
 */
public final class AutoChessData {
    /** 16 个数据文件（与上游 V3_1_1 同构）。 */
    public static final String[] FILES = {
            "config", "chess", "bonds", "bands", "items", "effects", "garrisons", "enemies",
            "waves", "stages", "bosses", "tokens", "choices", "factions", "backups", "tuning"
    };

    // ── 内置默认（上游 DEFAULTS；数据缺字段时兜底） ─────────────────────────────
    static final int[] DEFAULT_INCOME = {0, 4, 5, 6, 7, 8, 9, 10, 11, 11, 11, 11, 11, 11, 11, 11};
    static final int DEFAULT_INCOME_CAP = 11;
    static final int[] DEFAULT_CHESS_PRICE = {0, 2, 3, 3, 3, 4, 4};
    static final int[] DEFAULT_POOL_COPIES = {0, 12, 14, 18, 16, 8, 5};
    static final int[] DEFAULT_ITEM_POOL_COPIES = {0, 4, 6, 7, 8, 7, 3};
    static final int[] DEFAULT_UPGRADE_PRICES = {5, 8, 11, 12, 13};
    /** 商店位（等级 1..6）：{chess, item}。 */
    static final int[][] DEFAULT_SHOP_SLOTS = {{0, 0}, {3, 1}, {4, 1}, {4, 1}, {5, 1}, {5, 1}, {5, 1}};
    /** 敌人词条 → enemyType 序号（1-based，SPECIAL=1 … REBORN=9；与 Op300.ENEMY_TYPE_ORDER 一致）。 */
    public static final String[] ENEMY_TYPE_ORDER = {
            "SPECIAL", "FLY", "TIMES", "ELEMENT", "DOT", "INVISIBLE", "REFLECTION", "CRITIC", "REBORN"
    };
    /** 默认策略（config.economy.defaultBandId；V3_1_1 = band_takecare）。 */
    public static final String DEFAULT_BAND_ID = "band_takecare";
    public static final int DEFAULT_START_LP = 24;
    public static final int DEFAULT_LP_CAP_PER_ROUND = 10;

    private final File dataDir;
    private final Map<String, JSONObject> tables = new LinkedHashMap<>();

    private final JSONObject config;
    private final JSONObject chess;
    private final JSONObject bonds;
    private final JSONObject bands;
    private final JSONObject items;
    private final JSONObject effects;
    private final JSONObject garrisons;
    private final JSONObject enemies;
    private final JSONObject waves;
    private final JSONObject stages;
    private final JSONObject bosses;
    private final JSONObject tokens;
    private final JSONObject choices;
    private final JSONObject factions;
    private final JSONObject backups;
    private final JSONObject tuning;

    // 缓存索引
    private List<String> visibleChess;
    /** 客户端缺少 character_table/模型数据的干员（不参与池/商店/道具随机；仍留在 visibleChess 供 ban/RNG 对拍）。 */
    private Set<String> unplayableChess = Collections.emptySet();

    public boolean isPlayableChess(String id) {
        return id != null && !unplayableChess.contains(id);
    }
    private final Map<Integer, List<String>> shopItemsByTier = new HashMap<>();
    private List<String> bondIds;
    private final Map<Integer, String> bondIdByIdentifier = new HashMap<>();

    /**
     * @param dataDir 数据目录（含 16 个 JSON）
     * @throws IllegalArgumentException 目录不存在或缺少必需文件
     */
    public AutoChessData(File dataDir) {
        if (dataDir == null || !dataDir.isDirectory()) {
            throw new IllegalArgumentException("AutoChessData: dataDir 不存在或不是目录: " + dataDir);
        }
        this.dataDir = dataDir;
        List<String> missing = new ArrayList<>();
        for (String name : FILES) {
            File f = new File(dataDir, name + ".json");
            if (!f.isFile()) {
                missing.add(name + ".json");
                continue;
            }
            try {
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                JSONObject o = JSON.parseObject(text, Feature.OrderedField);
                tables.put(name, o == null ? new JSONObject() : o);
            } catch (IOException e) {
                throw new IllegalArgumentException("AutoChessData: 读取失败 " + f + ": " + e.getMessage(), e);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("AutoChessData: JSON 解析失败 " + f + ": " + e.getMessage(), e);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("AutoChessData: 缺少数据文件 " + missing + "（目录 " + dataDir + "）");
        }
        this.config = t("config");
        this.chess = t("chess");
        this.bonds = t("bonds");
        this.bands = t("bands");
        this.items = t("items");
        this.effects = t("effects");
        this.garrisons = t("garrisons");
        this.enemies = t("enemies");
        this.waves = t("waves");
        this.stages = t("stages");
        this.bosses = t("bosses");
        this.tokens = t("tokens");
        this.choices = t("choices");
        this.factions = t("factions");
        this.backups = t("backups");
        this.tuning = t("tuning");
        buildIndexes();
    }

    /** 静态加载便捷入口。 */
    public static AutoChessData load(String dataDir) {
        return new AutoChessData(new File(dataDir));
    }

    public static AutoChessData load(File dataDir) {
        return new AutoChessData(dataDir);
    }

    private JSONObject t(String name) {
        JSONObject o = tables.get(name);
        return o == null ? new JSONObject() : o;
    }

    public File getDataDir() {
        return dataDir;
    }

    /** 原始表访问（config/chess/bonds/...；未知表名返回 null）。 */
    public JSONObject table(String name) {
        return tables.get(name);
    }

    // ── 索引 ─────────────────────────────────────────────────────────────────

    /**
     * 2026-12-20 真机（道具召出「不存在模型的干员」卡死）：V3_1_1 的 chess.json 里
     * {@code chess_char_5_26_a}（阿米娅 char_1037_amiya3）在客户端 character_table 中**不存在** →
     * 被道具/机变/商店随机抽到后客户端建手牌 dummy 时 NullReferenceException 卡死。
     * 这里加载 character_table.json 的 id 集，visibleChess 过滤掉无角色数据的干员（池/商店/道具/SP 全部随之安全）。
     */
    private static java.util.Set<String> loadKnownCharIds(File dataDir) {
        if (dataDir == null) {
            return null;
        }
        File[] cands = new File[]{
                dataDir.getParentFile() == null ? null : new File(dataDir.getParentFile(), "excel/character_table.json"),
                new File(dataDir, "character_table.json"),
                new File("data/excel/character_table.json"),
                new File(new File("LocalArknights_rootlocation", "data"), "excel/character_table.json")
        };
        for (File f : cands) {
            if (f == null || !f.isFile()) {
                continue;
            }
            try {
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                JSONObject o = JSON.parseObject(text);
                if (o != null && !o.isEmpty()) {
                    return new java.util.HashSet<>(o.keySet());
                }
            } catch (Exception ignore) {
            }
        }
        return null;
    }

    private void buildIndexes() {
        java.util.Set<String> knownCharIds = loadKnownCharIds(dataDir);
        Set<String> unplay = new java.util.HashSet<>();
        List<String> vis = new ArrayList<>();
        for (String id : chess.keySet()) {
            JSONObject c = chess.getJSONObject(id);
            if (c == null) {
                continue;
            }
            Object tier = c.get("tier");
            boolean tierOk = tier instanceof Number && ((Number) tier).doubleValue() == Math.floor(((Number) tier).doubleValue());
            if (c.getBooleanValue("visible") && !c.getBooleanValue("isGolden") && !c.getBooleanValue("isDiy")
                    && !c.getBooleanValue("isHidden") && tierOk) {
                // 客户端无该角色数据/模型（V3_1_1: chess_char_5_26_a → char_1037_amiya3 缺失）→ 不进池/商店/道具随机
                // 但保留在 visibleChess 里，保证 ban 抽样 / 黄金对拍 RNG 流不变（池构建与 pickChar 时再剔除）。
                String charId = c.getString("charId");
                if (knownCharIds != null && charId != null && !charId.isEmpty() && !knownCharIds.contains(charId)) {
                    unplay.add(id);
                }
                vis.add(id);
            }
        }
        this.unplayableChess = Collections.unmodifiableSet(unplay);
        if (!unplay.isEmpty()) {
            System.out.println("[autochess][data] 无角色数据干员（不进池/不上架/不被道具召出）: " + unplay);
        }
        Collections.sort(vis);
        this.visibleChess = Collections.unmodifiableList(vis);

        Map<Integer, List<String>> byTier = new HashMap<>();
        for (String id : items.keySet()) {
            JSONObject it = items.getJSONObject(id);
            if (!isShopItem(it)) {
                continue;
            }
            int tier = it.getIntValue("tier");
            byTier.computeIfAbsent(tier, k -> new ArrayList<>()).add(id);
        }
        for (Map.Entry<Integer, List<String>> e : byTier.entrySet()) {
            Collections.sort(e.getValue());
            this.shopItemsByTier.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }

        List<String> bids = new ArrayList<>(bonds.keySet());
        bids.sort((a, b) -> {
            JSONObject ba = bonds.getJSONObject(a), bb = bonds.getJSONObject(b);
            int ia = ba != null && ba.get("identifier") instanceof Number ? ba.getIntValue("identifier") : 99;
            int ib = bb != null && bb.get("identifier") instanceof Number ? bb.getIntValue("identifier") : 99;
            if (ia != ib) {
                return Integer.compare(ia, ib);
            }
            return a.compareTo(b);
        });
        this.bondIds = Collections.unmodifiableList(bids);
        for (String id : bids) {
            JSONObject b = bonds.getJSONObject(id);
            if (b != null && b.get("identifier") instanceof Number) {
                bondIdByIdentifier.putIfAbsent(b.getIntValue("identifier"), id);
            }
        }
    }

    // ── 表级 getter ───────────────────────────────────────────────────────────

    public JSONObject config() {
        return config;
    }

    public JSONObject chess() {
        return chess;
    }

    public JSONObject bonds() {
        return bonds;
    }

    public JSONObject bands() {
        return bands;
    }

    public JSONObject items() {
        return items;
    }

    public JSONObject effects() {
        return effects;
    }

    public JSONObject garrisons() {
        return garrisons;
    }

    public JSONObject enemies() {
        return enemies;
    }

    public JSONObject waves() {
        return waves;
    }

    public JSONObject stages() {
        return stages;
    }

    public JSONObject bosses() {
        return bosses;
    }

    public JSONObject tokens() {
        return tokens;
    }

    public JSONObject choices() {
        return choices;
    }

    public JSONObject factions() {
        return factions;
    }

    public JSONObject backups() {
        return backups;
    }

    public JSONObject tuning() {
        return tuning;
    }

    // ── 单条数据 lookup（不存在返回 null，不抛异常） ────────────────────────────

    public JSONObject chess(String id) {
        return id == null ? null : chess.getJSONObject(id);
    }

    public JSONObject item(String id) {
        return id == null ? null : items.getJSONObject(id);
    }

    public JSONObject bond(String id) {
        return id == null ? null : bonds.getJSONObject(id);
    }

    public JSONObject band(String id) {
        return id == null ? null : bands.getJSONObject(id);
    }

    public JSONObject effect(String id) {
        return id == null ? null : effects.getJSONObject(id);
    }

    public JSONObject enemy(String key) {
        return key == null ? null : enemies.getJSONObject(key);
    }

    public JSONObject wave(String id) {
        return id == null ? null : waves.getJSONObject(id);
    }

    public JSONObject stage(String id) {
        return id == null ? null : stages.getJSONObject(id);
    }

    public JSONObject boss(String id) {
        return id == null ? null : bosses.getJSONObject(id);
    }

    public JSONObject token(String id) {
        return id == null ? null : tokens.getJSONObject(id);
    }

    public JSONObject garrison(String id) {
        return id == null ? null : garrisons.getJSONObject(id);
    }

    // ── 模式 ─────────────────────────────────────────────────────────────────

    public JSONObject mode(String modeId) {
        if (modeId == null) {
            return null;
        }
        return config.getJSONObject("modes") == null ? null : config.getJSONObject("modes").getJSONObject(modeId);
    }

    public Set<String> modeIds() {
        JSONObject ms = config.getJSONObject("modes");
        return ms == null ? Collections.emptySet() : ms.keySet();
    }

    public boolean isSolo(String modeId) {
        JSONObject m = mode(modeId);
        if (m == null) {
            return modeId != null && modeId.startsWith("mode_single_");
        }
        return "SINGLE".equalsIgnoreCase(m.getString("type")) || (modeId != null && modeId.startsWith("mode_single_"));
    }

    public String difficulty(String modeId) {
        JSONObject m = mode(modeId);
        if (m != null && m.getString("difficulty") != null && !m.getString("difficulty").isEmpty()) {
            return m.getString("difficulty").toUpperCase();
        }
        if (modeId == null) {
            return "NORMAL";
        }
        int i = modeId.lastIndexOf('_');
        return (i >= 0 ? modeId.substring(i + 1) : modeId).toUpperCase();
    }

    /** 模式最后一回合（普通/首领回合；funny 14、single_funny 9）。 */
    public int lastRound(String modeId) {
        JSONObject m = mode(modeId);
        if (m != null && m.get("lastRound") instanceof Number && m.getIntValue("lastRound") > 0) {
            return m.getIntValue("lastRound");
        }
        return "mode_single_funny".equals(modeId) ? 9 : 14;
    }

    /** 最终攻势（Boss）回合。 */
    public int bossRound(String modeId) {
        JSONObject m = mode(modeId);
        if (m != null && m.get("bossRound") instanceof Number && m.getIntValue("bossRound") > 0) {
            return m.getIntValue("bossRound");
        }
        return lastRound(modeId);
    }

    /** 隐秘核心（隐藏 Boss）回合；无则 0。 */
    public int hiddenRound(String modeId) {
        JSONObject m = mode(modeId);
        if (m != null && m.get("hiddenRound") instanceof Number && m.getIntValue("hiddenRound") > 0) {
            return m.getIntValue("hiddenRound");
        }
        return 0;
    }

    /** 模式回合配置（{@code rounds[round]}）：template / bossTemplates / isBoss / isHidden / isSpPrepare / prepTime / ... */
    public JSONObject roundCfg(String modeId, int round) {
        JSONObject m = mode(modeId);
        if (m == null) {
            return null;
        }
        JSONObject rounds = m.getJSONObject("rounds");
        return rounds == null ? null : rounds.getJSONObject(String.valueOf(round));
    }

    /** 模式回合总数（rounds 的 key 数；normal 15（含隐藏）、funny 14、single_funny 9、training 4）。 */
    public int roundCount(String modeId) {
        JSONObject m = mode(modeId);
        if (m != null) {
            JSONObject rounds = m.getJSONObject("rounds");
            if (rounds != null && !rounds.isEmpty()) {
                return rounds.size();
            }
        }
        JSONObject rc = roundCfg(modeId, 1);
        return rc != null ? lastRound(modeId) : lastRound(modeId);
    }

    /** SP（机变）回合列表（mode.spRounds）。 */
    public int[] spRounds(String modeId) {
        JSONObject m = mode(modeId);
        if (m == null) {
            return new int[0];
        }
        JSONArray a = m.getJSONArray("spRounds");
        if (a == null) {
            return new int[0];
        }
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) instanceof Number && a.getIntValue(i) > 0) {
                out.add(a.getIntValue(i));
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) {
            r[i] = out.get(i);
        }
        return r;
    }

    public boolean isSpRound(String modeId, int round) {
        for (int r : spRounds(modeId)) {
            if (r == round) {
                return true;
            }
        }
        return false;
    }

    /** 模式级经济字段（mode.economy 可覆盖 config.economy；V3_1_1 数据无 mode.economy）。 */
    private Object econ(JSONObject mode, String key) {
        if (mode != null) {
            JSONObject me = mode.getJSONObject("economy");
            if (me != null && me.containsKey(key)) {
                return me.get(key);
            }
        }
        JSONObject eco = config.getJSONObject("economy");
        return eco == null ? null : eco.get(key);
    }

    private int econInt(JSONObject mode, String key, int def) {
        Object v = econ(mode, key);
        return v instanceof Number ? ((Number) v).intValue() : def;
    }

    private double econDouble(JSONObject mode, String key, double def) {
        Object v = econ(mode, key);
        return v instanceof Number ? ((Number) v).doubleValue() : def;
    }

    public int maxShopLevel(String modeId) {
        JSONObject m = mode(modeId);
        if (m != null && m.get("maxShopLevel") instanceof Number && m.getIntValue("maxShopLevel") > 0) {
            return m.getIntValue("maxShopLevel");
        }
        return 6;
    }

    /** 回合收入：{@code economy.income[round]}（官方录像/上游研究曲线；R1=4，封顶 11）；缺失则 {@code min(3+round, cap)}。 */
    public int income(String modeId, int round) {
        JSONObject m = mode(modeId);
        Object v = econ(m, "income");
        if (v instanceof JSONArray) {
            JSONArray arr = (JSONArray) v;
            if (round >= 0 && round < arr.size() && arr.get(round) instanceof Number) {
                int n = arr.getIntValue(round);
                if (n >= 0) {
                    return n;
                }
            }
        }
        int cap = econInt(m, "incomeCap", DEFAULT_INCOME_CAP);
        return Math.max(0, Math.min(cap, 3 + round));
    }

    public int refreshPrice(String modeId) {
        return Math.max(0, econInt(mode(modeId), "refreshPrice", 1));
    }

    /** 升级价表（level L → L+1 的基础价，L=1..5）：NORMAL+ 5/8/11/12/13；multi_funny 5/8/10/11/11；single_funny 1/1/5/8/10。 */
    public int[] upgradePrices(String modeId) {
        JSONObject m = mode(modeId);
        JSONArray a = m == null ? null : m.getJSONArray("upgradePrices");
        if (a == null || a.isEmpty()) {
            return DEFAULT_UPGRADE_PRICES.clone();
        }
        int[] out = new int[a.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = Math.max(0, a.get(i) instanceof Number ? a.getIntValue(i) : 99);
        }
        return out;
    }

    /** 从 level 升到 level+1 的基础价（满级返回 -1）。 */
    public int upgradeBase(String modeId, int level) {
        if (level >= maxShopLevel(modeId)) {
            return -1;
        }
        int[] arr = upgradePrices(modeId);
        return level - 1 >= 0 && level - 1 < arr.length ? arr[level - 1] : 99;
    }

    /**
     * 商店位（等级 1..6）：{@code [chess, item]}。数据取自 {@code config.modes[mode].shopSlots}；缺省用内置表。
     * 上限 chess ≤ 8、item ≤ 4（与上游一致）。
     */
    public int[] shopSlots(String modeId, int level) {
        JSONObject m = mode(modeId);
        JSONObject ss = m == null ? null : m.getJSONObject("shopSlots");
        JSONObject s = ss == null ? null : ss.getJSONObject(String.valueOf(level));
        int[] d = level >= 1 && level < DEFAULT_SHOP_SLOTS.length ? DEFAULT_SHOP_SLOTS[level] : DEFAULT_SHOP_SLOTS[6];
        if (s == null) {
            return new int[]{d[0], d[1]};
        }
        int chessN = s.get("chess") instanceof Number && s.getIntValue("chess") >= 0 ? s.getIntValue("chess") : d[0];
        int itemN = s.get("item") instanceof Number && s.getIntValue("item") >= 0 ? s.getIntValue("item") : d[1];
        return new int[]{Math.min(chessN, 8), Math.min(itemN, 4)};
    }

    /** 商店最大槽位数（chess + item；V3_1_1 最高 5+1=6）。 */
    public int storeCntMax(String modeId) {
        int max = 0;
        for (int lv = 1; lv <= maxShopLevel(modeId); lv++) {
            int[] s = shopSlots(modeId, lv);
            max = Math.max(max, s[0] + s[1]);
        }
        return max;
    }

    // ── 价格 / 池 / 合成 ──────────────────────────────────────────────────────

    /** 棋子买入价：T1 2 / T2 3 / T3 3 / T4 3 / T5 4 / T6 4（normal 与 golden 同价）。 */
    public int chessPrice(String modeId, String chessId) {
        JSONObject m = mode(modeId);
        JSONObject c = chess(chessId);
        int tier = tierOf(chessId);
        boolean golden = c != null && c.getBooleanValue("isGolden");
        JSONObject me = m == null ? null : m.getJSONObject("economy");
        JSONObject mp = me == null ? null : me.getJSONObject("chessPrice");
        if (mp != null) {
            JSONObject row = mp.getJSONObject(String.valueOf(tier));
            if (row != null) {
                Integer ov = numOrNull(row, golden ? "golden" : "normal");
                if (ov != null && ov >= 0) {
                    return ov;
                }
            }
        }
        if (c != null && c.get("price") instanceof Number && c.getDoubleValue("price") >= 0) {
            return c.getIntValue("price");
        }
        JSONObject eco = config.getJSONObject("economy");
        JSONObject cp = eco == null ? null : eco.getJSONObject("chessPrice");
        if (cp != null) {
            JSONObject row = cp.getJSONObject(String.valueOf(tier));
            if (row != null) {
                Integer v = numOrNull(row, golden ? "golden" : "normal");
                if (v != null) {
                    return v;
                }
            }
        }
        return tier >= 1 && tier < DEFAULT_CHESS_PRICE.length ? DEFAULT_CHESS_PRICE[tier] : 3;
    }

    /** 棋子卖出价（数据：全部 1；精英同样 1；可由效果改写 meta.sellPrice）。 */
    public int sellPrice(String modeId, String chessId) {
        JSONObject m = mode(modeId);
        JSONObject c = chess(chessId);
        int tier = tierOf(chessId);
        boolean golden = c != null && c.getBooleanValue("isGolden");
        JSONObject me = m == null ? null : m.getJSONObject("economy");
        JSONObject ms = me == null ? null : me.getJSONObject("chessSell");
        if (ms != null) {
            JSONObject row = ms.getJSONObject(String.valueOf(tier));
            if (row != null) {
                Integer ov = numOrNull(row, golden ? "golden" : "normal");
                if (ov != null && ov >= 0) {
                    return ov;
                }
            }
        }
        if (c != null && c.get("sellPrice") instanceof Number && c.getDoubleValue("sellPrice") >= 0) {
            return c.getIntValue("sellPrice");
        }
        JSONObject eco = config.getJSONObject("economy");
        JSONObject cs = eco == null ? null : eco.getJSONObject("chessSell");
        if (cs != null) {
            JSONObject row = cs.getJSONObject(String.valueOf(tier));
            if (row != null) {
                Integer v = numOrNull(row, golden ? "golden" : "normal");
                if (v != null) {
                    return v;
                }
            }
        }
        return 1;
    }

    private static Integer numOrNull(JSONObject o, String key) {
        Object v = o.get(key);
        return v instanceof Number ? ((Number) v).intValue() : null;
    }

    /** 道具买入价（{@code items[id].price}，缺省 2）。 */
    public int itemPrice(String modeId, String itemId) {
        JSONObject it = item(itemId);
        if (it != null && it.get("price") instanceof Number && it.getDoubleValue("price") >= 0) {
            return it.getIntValue("price");
        }
        return 2;
    }

    /** 该道具是否进入商店/装备随机池（普通 EQUIP、非隐藏、非 effect-only、非精英）。 */
    public boolean isShopItem(JSONObject it) {
        if (it == null || it.isEmpty()) {
            return false;
        }
        Object tier = it.get("tier");
        return !it.getBooleanValue("isGolden") && !it.getBooleanValue("hideInShop") && !it.getBooleanValue("shopExcluded")
                && "EQUIP".equals(it.getString("itemType"))
                && tier instanceof Number && ((Number) tier).doubleValue() == Math.floor(((Number) tier).doubleValue());
    }

    public boolean isShopItem(String itemId) {
        return isShopItem(item(itemId));
    }

    /** 该阶商店道具（按 id 升序）；无则空表。 */
    public List<String> shopItemsOfTier(int tier) {
        List<String> l = shopItemsByTier.get(tier);
        return l == null ? Collections.emptyList() : l;
    }

    /** 可见、可进共享池的基础（非精英/非隐藏/非自选/非 DIY）干员 id（升序）。 */
    public List<String> visibleChess() {
        return visibleChess;
    }

    /** 盟约 id（按 identifier 升序；26 条）。 */
    public List<String> bondIds() {
        return bondIds;
    }

    public String bondIdByIdentifier(int identifier) {
        return bondIdByIdentifier.get(identifier);
    }

    public int tierOf(String id) {
        JSONObject c = chess(id);
        if (c == null) {
            c = item(id);
        }
        return c != null && c.get("tier") instanceof Number ? c.getIntValue("tier") : 1;
    }

    /** 数据里的 identifier（302/306 的 chessIdentifier 整数；未知 → 0）。 */
    public int identifierOf(String id) {
        JSONObject c = chess(id);
        if (c == null) {
            c = item(id);
        }
        return c != null && c.get("identifier") instanceof Number ? c.getIntValue("identifier") : 0;
    }

    public boolean isGolden(String id) {
        JSONObject c = chess(id);
        if (c == null) {
            c = item(id);
        }
        return c != null && c.getBooleanValue("isGolden");
    }

    /** 基础 id（精英 → 普通/基础）。 */
    public String baseIdOf(String id) {
        if (id == null) {
            return null;
        }
        JSONObject c = chess(id);
        if (c == null) {
            return id.endsWith("_b") ? id.substring(0, id.length() - 2) + "_a" : id;
        }
        String base = c.getString("baseId");
        if (base != null && !base.isEmpty()) {
            return base;
        }
        return c.getBooleanValue("isGolden") ? id.replaceFirst("_b$", "_a") : id;
    }

    /** 精英（金卡）id；不存在则 null。 */
    public String goldenIdOf(String id) {
        String base = baseIdOf(id);
        JSONObject c = chess(base);
        if (c != null) {
            String g = c.getString("goldenId");
            if (g != null && chess(g) != null) {
                return g;
            }
        }
        if (base != null && base.endsWith("_a")) {
            String alt = base.substring(0, base.length() - 2) + "_b";
            if (chess(alt) != null) {
                return alt;
            }
        }
        return null;
    }

    /** 合成所需普通份数：3（{@code chess_char_2_18_a: 2}；精英=0 不可再合）。 */
    public int mergeCount(String chessId) {
        JSONObject c = chess(chessId);
        if (c == null || c.getBooleanValue("isGolden")) {
            return 0;
        }
        if (c.get("upgradeNum") instanceof Number && c.getIntValue("upgradeNum") > 0) {
            return c.getIntValue("upgradeNum");
        }
        JSONObject eco = config.getJSONObject("economy");
        JSONObject ov = eco == null ? null : eco.getJSONObject("mergeCountOverrides");
        if (ov != null && ov.get(chessId) instanceof Number) {
            return ov.getIntValue(chessId);
        }
        return econInt(mode(null), "mergeCount", 3);
    }

    public int goldenCopies() {
        return econInt(mode(null), "goldenCopies", 3);
    }

    public int itemMergeCount() {
        return econInt(mode(null), "itemMergeCount", 2);
    }

    /** 装备/道具合成的份数（{@code upgradeNum} 或全局 2）。 */
    public int itemMergeCountOf(String itemId) {
        JSONObject rec = item(itemId);
        if (rec != null && rec.get("upgradeNum") instanceof Number && rec.getIntValue("upgradeNum") > 1
                && rec.getIntValue("upgradeNum") < 100) {
            return rec.getIntValue("upgradeNum");
        }
        return itemMergeCount();
    }

    /** 道具的升级（金装）id；无则 null。 */
    public String itemUpgradeOf(String itemId) {
        JSONObject rec = item(itemId);
        if (rec == null) {
            return null;
        }
        String g = rec.getString("upgradeChessId");
        if (g == null || g.isEmpty()) {
            g = rec.getString("goldenId");
        }
        return g != null && item(g) != null ? g : null;
    }

    /** 该道具是否可与同名普通道具合成（普通 EQUIP + mergeable + 有金装）。 */
    public boolean isItemMergeable(String itemId) {
        JSONObject rec = item(itemId);
        if (rec == null || rec.getBooleanValue("isGolden") || !"EQUIP".equals(rec.getString("itemType"))
                || !rec.getBooleanValue("mergeable")) {
            return false;
        }
        int n = itemMergeCountOf(itemId);
        if (!(n > 1 && n < 100)) {
            return false;
        }
        return itemUpgradeOf(itemId) != null;
    }

    /** 共享棋池份数：T1 12 / T2 14 / T3 18 / T4 16 / T5 8 / T6 5；联机 ×2（coopPoolMultiplier）；支持按 id 覆盖。 */
    public int poolCopies(String modeId, String baseId) {
        JSONObject m = mode(modeId);
        int tier = tierOf(baseId);
        int v = -1;
        Object ov = econ(m, "poolCopiesOverrides");
        if (ov instanceof JSONObject) {
            JSONObject o = (JSONObject) ov;
            if (o.get(baseId) instanceof Number && o.getIntValue(baseId) >= 0) {
                v = o.getIntValue(baseId);
            }
        }
        if (v < 0) {
            Object pc = econ(m, "poolCopies");
            if (pc instanceof JSONObject && ((JSONObject) pc).get(String.valueOf(tier)) instanceof Number) {
                v = ((JSONObject) pc).getIntValue(String.valueOf(tier));
            }
        }
        if (v < 0) {
            v = tier >= 1 && tier < DEFAULT_POOL_COPIES.length ? DEFAULT_POOL_COPIES[tier] : 10;
        }
        int mult = isSolo(modeId) ? 1 : Math.max(1, econInt(m, "coopPoolMultiplier", 1));
        return v * mult;
    }

    /** 共享道具池份数（普通装备的 T1 4 / T2 6 / T3 7 / T4 8 / T5 7 / T6 3 + 覆盖）；非商店道具返回 null（不限量/不进池）。 */
    public Integer itemPoolCopies(String modeId, String itemId) {
        String base = baseIdOf(itemId);
        JSONObject rec = item(base);
        if (rec == null || !isShopItem(rec)) {
            return null;
        }
        JSONObject m = mode(modeId);
        int tier = rec.getIntValue("tier");
        Object ov = econ(m, "itemPoolCopiesOverrides");
        if (ov instanceof JSONObject && ((JSONObject) ov).get(base) instanceof Number) {
            int v = ((JSONObject) ov).getIntValue(base);
            if (v >= 0) {
                return v;
            }
        }
        Object pc = econ(m, "itemPoolCopies");
        if (pc instanceof JSONObject && ((JSONObject) pc).get(String.valueOf(tier)) instanceof Number) {
            int v = ((JSONObject) pc).getIntValue(String.valueOf(tier));
            if (v >= 0) {
                return v;
            }
        }
        return tier >= 1 && tier < DEFAULT_ITEM_POOL_COPIES.length ? DEFAULT_ITEM_POOL_COPIES[tier] : null;
    }

    // ── 容量 / 版本规则 ───────────────────────────────────────────────────────

    public int benchSize() {
        return Math.max(1, econInt(mode(null), "benchSize", 10));
    }

    public int tempSize() {
        return Math.max(1, econInt(mode(null), "tempSize", 5));
    }

    public int deployCap(String modeId) {
        return Math.max(1, econInt(mode(modeId), "deployCap", 8));
    }

    public int equipPerChess() {
        return Math.max(1, econInt(mode(null), "equipPerChess", 2));
    }

    /** 单棋装备槽数：{@code charChessDataDict.equipSlotNum} 覆盖，否则 {@code equipPerChess}（2）。 */
    public int equipSlots(String chessId) {
        JSONObject c = chess(chessId);
        if (c != null && c.get("equipSlotNum") instanceof Number && c.getIntValue("equipSlotNum") > 0) {
            return c.getIntValue("equipSlotNum");
        }
        return equipPerChess();
    }

    public int maxArtsPerRound() {
        return Math.max(0, econInt(mode(null), "maxArtsPerRound", 2));
    }

    public String defaultBandId() {
        String v = econString("defaultBandId");
        return v != null && !v.isEmpty() ? v : DEFAULT_BAND_ID;
    }

    private String econString(String key) {
        Object v = econ(null, key);
        return v instanceof String ? (String) v : null;
    }

    public int defaultStartLp() {
        return Math.max(1, econInt(mode(null), "defaultStartLp", DEFAULT_START_LP));
    }

    public int lpCapPerRound() {
        Object v = config.get("lpCapPerRound");
        return v instanceof Number && ((Number) v).intValue() > 0 ? ((Number) v).intValue() : DEFAULT_LP_CAP_PER_ROUND;
    }

    public int bossOvertimeAfter() {
        Object v = config.get("bossOvertimeAfter");
        return v instanceof Number ? Math.max(0, ((Number) v).intValue()) : 150;
    }

    public int bossOvertimeDrainPerSec() {
        Object v = config.get("bossOvertimeDrainPerSec");
        return v instanceof Number ? Math.max(0, ((Number) v).intValue()) : 1;
    }

    public int hiddenCoreSingle() {
        return hiddenCoreInt("single", 350);
    }

    public int hiddenCoreMulti() {
        return hiddenCoreInt("multi", 1200);
    }

    public int hiddenCoreMinTeamLpExclusive() {
        return hiddenCoreInt("minTeamLpExclusive", 1);
    }

    private int hiddenCoreInt(String key, int def) {
        JSONObject h = config.getJSONObject("hiddenCore");
        return h != null && h.get(key) instanceof Number ? h.getIntValue(key) : def;
    }

    public List<String> hiddenCoreDifficulties() {
        List<String> out = new ArrayList<>();
        JSONObject h = config.getJSONObject("hiddenCore");
        JSONArray a = h == null ? null : h.getJSONArray("difficulties");
        if (a != null) {
            for (int i = 0; i < a.size(); i++) {
                out.add(a.getString(i));
            }
        }
        if (out.isEmpty()) {
            out.add("NORMAL");
            out.add("HARD");
            out.add("ABYSS");
        }
        return out;
    }

    public int hiddenCoreCheckedAfterRound() {
        return hiddenCoreInt("checkedAfterRound", 14);
    }

    /** 规程：{@code config.version.rules.bondDraw == 'regulation'}（核心优先排除）。 */
    public boolean regulationBondDraw() {
        JSONObject v = config.getJSONObject("version");
        JSONObject r = v == null ? null : v.getJSONObject("rules");
        return r != null && "regulation".equals(r.getString("bondDraw"));
    }

    /** 规程（{@code version.family == 'regulation'}）：noStack 羁绊不显示层数。 */
    public boolean regulationLayers() {
        JSONObject v = config.getJSONObject("version");
        return v != null && "regulation".equals(v.getString("family"));
    }

    /** 规程：装备独立 5 格装备区（{@code version.rules.equipHand}）。 */
    public boolean equipHand() {
        JSONObject v = config.getJSONObject("version");
        JSONObject r = v == null ? null : v.getJSONObject("rules");
        return r != null && r.getBooleanValue("equipHand");
    }

    public String versionId() {
        JSONObject v = config.getJSONObject("version");
        return v == null ? "" : v.getString("id");
    }

    private Set<String> garrisonGiftItems;

    /**
     * 固定特质赠礼的道具族（{@code garrisons[].effectKey == 'SERVER_GAIN_EQUIP'} 的 {@code bbStr.chess}）：
     * 这些固定赠予不受共享道具库存上限限制（上游 {@code _fixedGiftItems}）。V3_1_1 数据可能为空。
     */
    public Set<String> garrisonGiftItems() {
        if (garrisonGiftItems == null) {
            Set<String> out = new HashSet<>();
            for (String id : garrisons.keySet()) {
                JSONObject g = garrisons.getJSONObject(id);
                if (g == null || !"SERVER_GAIN_EQUIP".equals(g.getString("effectKey"))) {
                    continue;
                }
                JSONObject bbStr = g.getJSONObject("bbStr");
                String chess = bbStr == null ? null : bbStr.getString("chess");
                if (chess != null && item(chess) != null) {
                    out.add(chess);
                }
            }
            garrisonGiftItems = out;
        }
        return garrisonGiftItems;
    }

    // ── 禁用 / bans ──────────────────────────────────────────────────────────

    /** 该模式静态关闭的盟约（funny：8 个；normal+：0 个）。 */
    public Set<String> inactiveBonds(String modeId) {
        Set<String> out = new HashSet<>();
        JSONObject m = mode(modeId);
        JSONArray a = m == null ? null : m.getJSONArray("inactiveBondIds");
        if (a != null) {
            for (int i = 0; i < a.size(); i++) {
                out.add(a.getString(i));
            }
        }
        return out;
    }

    /** 该模式静态关闭的敌人 key（标准/极速/等级 1–4 禁 18 个；险境+ 为空）。 */
    public Set<String> inactiveEnemyKeys(String modeId) {
        Set<String> out = new HashSet<>();
        JSONObject m = mode(modeId);
        JSONArray a = m == null ? null : m.getJSONArray("inactiveEnemyKeys");
        if (a != null) {
            for (int i = 0; i < a.size(); i++) {
                out.add(a.getString(i));
            }
        }
        return out;
    }

    /** 该难度随机禁用数：{core, addon}（FUNNY 0+2；NORMAL/HARD/ABYSS 5+5；FAST 0+2；TRAINING 0+0）。 */
    public int[] bans(String modeId) {
        String diff = difficulty(modeId);
        JSONObject b = config.getJSONObject("bans");
        JSONObject row = b == null ? null : b.getJSONObject(diff);
        int[] d = defaultBans(diff);
        if (row == null) {
            return d;
        }
        int core = row.get("core") instanceof Number && row.getIntValue("core") >= 0 ? row.getIntValue("core") : d[0];
        int addon = row.get("addon") instanceof Number && row.getIntValue("addon") >= 0 ? row.getIntValue("addon") : d[1];
        return new int[]{core, addon};
    }

    private static int[] defaultBans(String diff) {
        switch (diff == null ? "" : diff.toUpperCase()) {
            case "FUNNY":
            case "FAST":
                return new int[]{0, 2};
            case "NORMAL":
            case "HARD":
            case "ABYSS":
                return new int[]{5, 5};
            default:
                return new int[]{0, 0};
        }
    }

    /**
     * 被禁用棋子的判定（规程）：有核心盟约的干员看核心盟约（任一核心被禁 → 排除）；无核心的干员看全部附加盟约
     * （全部被禁 → 排除）。盟约画布（covenant）则要求全部盟约都被禁。与上游 {@code gamedata.bondsExclude} 一致。
     */
    public boolean bondsExclude(JSONObject chessRec, Set<String> off) {
        if (chessRec == null) {
            return false;
        }
        JSONArray arr = chessRec.getJSONArray("bonds");
        List<String> bs = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.size(); i++) {
                bs.add(arr.getString(i));
            }
        }
        if (bs.isEmpty()) {
            return false;
        }
        if (!regulationBondDraw()) {
            for (String b : bs) {
                if (!off.contains(b)) {
                    return false;
                }
            }
            return true;
        }
        List<String> core = new ArrayList<>();
        for (String b : bs) {
            JSONObject rec = bond(b);
            if (rec != null && rec.getBooleanValue("isCore")) {
                core.add(b);
            }
        }
        List<String> relevant = core.isEmpty() ? bs : core;
        for (String b : relevant) {
            if (!off.contains(b)) {
                return false;
            }
        }
        return true;
    }

    // ── 策略（band） ──────────────────────────────────────────────────────────

    /** 策略初始目标生命：{@code band.totalHp}，缺省 {@code defaultStartLp}（24）；默认策略 band_takecare = 24。 */
    public int bandHp(String bandId) {
        JSONObject b = band(bandId);
        if (b != null && b.get("totalHp") instanceof Number && b.getIntValue("totalHp") > 0) {
            return b.getIntValue("totalHp");
        }
        return defaultStartLp();
    }

    /** 策略图标/效果 id（{@code band.effectId}，如 {@code aceffect_band_31}；302 playerSkillStatus.skillId）。 */
    public String bandEffectId(String bandId) {
        JSONObject b = band(bandId);
        String eff = b == null ? null : b.getString("effectId");
        return eff == null ? "" : eff;
    }

    /** 策略在该模式是否可选：{@code inactiveModeIds} 不含该模式，且 {@code modeTypeList} 允许 SINGLE/MULTI。 */
    public boolean bandAllowed(String modeId, String bandId) {
        JSONObject b = band(bandId);
        if (b == null) {
            return false;
        }
        JSONArray inactive = b.getJSONArray("inactiveModeIds");
        if (inactive != null) {
            for (int i = 0; i < inactive.size(); i++) {
                if (modeId != null && modeId.equals(inactive.getString(i))) {
                    return false;
                }
            }
        }
        JSONArray mtl = b.getJSONArray("modeTypeList");
        if (mtl == null) {
            return true;
        }
        String want = isSolo(modeId) ? "SINGLE" : "MULTI";
        for (int i = 0; i < mtl.size(); i++) {
            if (want.equals(mtl.getString(i))) {
                return true;
            }
        }
        return false;
    }

    /** 该策略可选列表（按 sortId 降序，缺省 99）。 */
    public List<String> bandIds(String modeId) {
        List<String> out = new ArrayList<>();
        for (String id : bands.keySet()) {
            if (bandAllowed(modeId, id)) {
                out.add(id);
            }
        }
        out.sort((a, b) -> {
            int sa = bands.getJSONObject(a).get("sortId") instanceof Number ? bands.getJSONObject(a).getIntValue("sortId") : 99;
            int sb = bands.getJSONObject(b).get("sortId") instanceof Number ? bands.getJSONObject(b).getIntValue("sortId") : 99;
            if (sa != sb) {
                return Integer.compare(sb, sa);
            }
            return a.compareTo(b);
        });
        return out;
    }

    /** 默认/超时策略：config.bandDraft.timeoutBandId（band_takecare），须在该模式可选。 */
    public String timeoutBandId(String modeId) {
        JSONObject bd = config.getJSONObject("bandDraft");
        String[] cands = {bd == null ? null : bd.getString("timeoutBandId"), defaultBandId()};
        for (String id : cands) {
            if (id != null && !id.isEmpty() && bandAllowed(modeId, id)) {
                return id;
            }
        }
        List<String> ids = bandIds(modeId);
        return ids.isEmpty() ? defaultBandId() : ids.get(0);
    }

    // ── 策略经济效果（MVP 仅实现数据可确认的两类；其余 P1/TODO） ────────────────

    /** 该策略是否保留结余资金 + 利息（{@code coin_carry_over}：V3_1_1 仅 band_cannot）。 */
    public boolean keepsFunds(String bandId) {
        JSONObject b = band(bandId);
        if (b == null) {
            return false;
        }
        JSONArray buffs = b.getJSONArray("buffs");
        if (buffs != null) {
            for (int i = 0; i < buffs.size(); i++) {
                JSONObject buf = buffs.getJSONObject(i);
                if (buf != null && "coin_carry_over".equals(buf.getString("key"))) {
                    return true;
                }
            }
        }
        // 无版本信息的数据回退：leftoverFundsKeptByBands
        Object kept = econ(null, "leftoverFundsKeptByBands");
        if (kept instanceof JSONArray) {
            JSONArray a = (JSONArray) kept;
            for (int i = 0; i < a.size(); i++) {
                if (bandId != null && bandId.equals(a.getString(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@code coin_carry_over} 利息参数（bb：capital / interest / max；缺省 5/1/1）。
     * 非保留策略返回 null。利息公式：{@code min(max, floor(coin / capital) * interest)}（与给定仓库 engine._income 一致）。
     */
    public int[] coinCarryOverParams(String bandId) {
        if (!keepsFunds(bandId)) {
            return null;
        }
        JSONObject b = band(bandId);
        if (b != null) {
            JSONArray buffs = b.getJSONArray("buffs");
            if (buffs != null) {
                for (int i = 0; i < buffs.size(); i++) {
                    JSONObject buf = buffs.getJSONObject(i);
                    if (buf != null && "coin_carry_over".equals(buf.getString("key"))) {
                        JSONObject bb = buf.getJSONObject("bb");
                        int capital = bb != null && bb.get("capital") instanceof Number ? bb.getIntValue("capital") : 0;
                        int interest = bb != null && bb.get("interest") instanceof Number ? bb.getIntValue("interest") : 0;
                        int max = bb != null && bb.get("max") instanceof Number ? bb.getIntValue("max") : Integer.MAX_VALUE;
                        return new int[]{capital, interest, max};
                    }
                }
            }
        }
        return new int[]{0, 0, 0};
    }

    /**
     * {@code give_coin_in_round}（如 band_lmlee 第 3 回合额外 15 金）：返回该回合应<strong>替换</strong>的基础收入值；
     * 无匹配返回 null（保留基础收入）。[ASSUMED] 与给定仓库 {@code engine._income} 的覆写语义一致。
     */
    public Integer bandGiveCoinInRound(String bandId, int round) {
        JSONObject b = band(bandId);
        if (b == null) {
            return null;
        }
        JSONArray buffs = b.getJSONArray("buffs");
        if (buffs == null) {
            return null;
        }
        Integer out = null;
        for (int i = 0; i < buffs.size(); i++) {
            JSONObject buf = buffs.getJSONObject(i);
            if (buf == null || !"give_coin_in_round".equals(buf.getString("key"))) {
                continue;
            }
            JSONObject bb = buf.getJSONObject("bb");
            if (bb != null && bb.get("round") instanceof Number && bb.getIntValue("round") == round) {
                out = bb.get("coin") instanceof Number ? bb.getIntValue("coin") : 0;
            }
        }
        return out;
    }

    /**
     * 策略初始资金效果（如旧赛季 band_merchant 初始 30 金）。V3_1_1 数据无此类策略 → 返回 0。
     * 扫描 buffs 的 {@code init_coin / initial_coin / start_coin / gain_coin_start}（bb.coin 或 bb.count）。
     */
    public int bandInitialFunds(String bandId) {
        JSONObject b = band(bandId);
        if (b == null) {
            return 0;
        }
        String[] keys = {"init_coin", "initial_coin", "start_coin", "gain_coin_start", "initial_funds"};
        JSONArray buffs = b.getJSONArray("buffs");
        int total = 0;
        if (buffs != null) {
            for (int i = 0; i < buffs.size(); i++) {
                JSONObject buf = buffs.getJSONObject(i);
                if (buf == null) {
                    continue;
                }
                String k = buf.getString("key");
                boolean hit = false;
                for (String kk : keys) {
                    if (kk.equals(k)) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    continue;
                }
                JSONObject bb = buf.getJSONObject("bb");
                if (bb != null) {
                    if (bb.get("coin") instanceof Number) {
                        total += bb.getIntValue("coin");
                    } else if (bb.get("count") instanceof Number) {
                        total += bb.getIntValue("count");
                    }
                }
            }
        }
        return total;
    }

    // ── Boss / 关卡 / 敌人 ─────────────────────────────────────────────────────

    /** Boss 权重表：{@code [[bossId, weight], ...]}（存在 boss 记录且 weight>0）；hidden=true 取 hiddenBossWeights。 */
    public List<Object[]> bossWeights(String modeId, boolean hidden) {
        List<Object[]> out = new ArrayList<>();
        JSONObject m = mode(modeId);
        JSONObject w = m == null ? null : m.getJSONObject(hidden ? "hiddenBossWeights" : "bossWeights");
        if (w == null) {
            return out;
        }
        for (String id : w.keySet()) {
            if (boss(id) != null && w.get(id) instanceof Number && w.getDoubleValue(id) > 0) {
                out.add(new Object[]{id, w.getDoubleValue(id)});
            }
        }
        return out;
    }

    /** 共享领袖血池倍率（{@code bossPoolShareOf}）：单人 1；联机 perPlayer → coop × 存活人数（≤ aliveFull）。 */
    public double bossPoolShare(String modeId, int aliveCount) {
        JSONObject m = mode(modeId);
        JSONObject cfgScale = config.getJSONObject("bossHpScale");
        JSONObject ms = m == null ? null : m.getJSONObject("bossHpScale");
        double solo = pickNum(ms, cfgScale, "solo", 1);
        if (isSolo(modeId)) {
            return solo;
        }
        double coop = pickNum(ms, cfgScale, "coop", 1);
        int full = (int) Math.max(1, Math.floor(pickNum(ms, cfgScale, "aliveFull", 4)));
        int alive = aliveCount >= 1 ? Math.min(full, aliveCount) : full;
        boolean perPlayer = pickBool(ms, cfgScale, "perPlayer", true);
        if (perPlayer) {
            return coop * alive;
        }
        boolean aliveScaling = pickBool(ms, cfgScale, "aliveScaling", false);
        return coop * (aliveScaling ? (double) alive / full : 1.0);
    }

    private static double pickNum(JSONObject ms, JSONObject cs, String key, double def) {
        if (ms != null && ms.get(key) instanceof Number && ms.getDoubleValue(key) > 0) {
            return ms.getDoubleValue(key);
        }
        if (cs != null && cs.get(key) instanceof Number && cs.getDoubleValue(key) > 0) {
            return cs.getDoubleValue(key);
        }
        return def;
    }

    private static boolean pickBool(JSONObject ms, JSONObject cs, String key, boolean def) {
        if (ms != null && ms.get(key) instanceof Boolean) {
            return ms.getBooleanValue(key);
        }
        if (cs != null && cs.get(key) instanceof Boolean) {
            return cs.getBooleanValue(key);
        }
        return def;
    }

    /**
     * 共享领袖血池 = bloodByMode[modeId]（无则 bloodPoint[difficulty]）× bossPoolShare(aliveCount)，四舍五入，≥1。
     * 例：boss_1 mode_multi_normal = 1,040,160 × 存活人数（2 人 = 2,080,320）。
     */
    public int bossPoolHp(String modeId, String bossId, int aliveCount) {
        JSONObject boss = boss(bossId);
        int base = -1;
        if (boss != null) {
            JSONObject bm = boss.getJSONObject("bloodByMode");
            if (bm != null && bm.get(modeId) instanceof Number) {
                base = bm.getIntValue(modeId);
            }
            if (base < 0) {
                JSONObject bp = boss.getJSONObject("bloodPoint");
                if (bp != null) {
                    String diff = difficulty(modeId);
                    if (bp.get(diff) instanceof Number) {
                        base = bp.getIntValue(diff);
                    } else {
                        for (String k : bp.keySet()) {
                            if (bp.get(k) instanceof Number) {
                                base = bp.getIntValue(k);
                                break;
                            }
                        }
                    }
                }
            }
        }
        if (base < 0) {
            base = 500000;
        }
        double share = bossPoolShare(modeId, aliveCount);
        return (int) Math.max(1L, Math.round(base * share));
    }

    /** 敌人是否飞行（{@code isFlyEnemy}，缺省看 {@code stats.motion == FLY}）。 */
    public boolean isFlyKey(String enemyKey) {
        JSONObject e = enemy(enemyKey);
        if (e == null) {
            return false;
        }
        if (e.get("isFlyEnemy") instanceof Boolean) {
            return e.getBooleanValue("isFlyEnemy");
        }
        JSONObject st = e.getJSONObject("stats");
        return st != null && "FLY".equals(st.getString("motion"));
    }

    /** 敌人属性强度 P(k)（{@code enemies.json.attrPower}，float32；缺失时按 stats 推导）。 */
    public float attrPower(String enemyKey) {
        JSONObject e = enemy(enemyKey);
        if (e == null) {
            return 0f;
        }
        if (e.get("attrPower") instanceof Number) {
            return (float) e.getDoubleValue("attrPower");
        }
        JSONObject s = e.getJSONObject("stats");
        if (s == null) {
            return 0f;
        }
        JSONObject g = factions.getJSONObject("generation");
        JSONObject bf = g == null ? null : g.getJSONObject("beFactors");
        float atkW = bf != null && bf.get("atk") instanceof Number ? (float) bf.getDoubleValue("atk") : 5f;
        float hpW = bf != null && bf.get("hp") instanceof Number ? (float) bf.getDoubleValue("hp") : 1f;
        float defW = bf != null && bf.get("def") instanceof Number ? (float) bf.getDoubleValue("def") : 3f;
        float resW = bf != null && bf.get("res") instanceof Number ? (float) bf.getDoubleValue("res") : 3f;
        float atk = s.get("atk") instanceof Number ? (float) s.getDoubleValue("atk") : 0f;
        float hp = s.get("maxHp") instanceof Number ? (float) s.getDoubleValue("maxHp") : 0f;
        float def = s.get("def") instanceof Number ? (float) s.getDoubleValue("def") : 0f;
        float res = s.get("res") instanceof Number ? (float) s.getDoubleValue("res") : 0f;
        float p = (float) ((double) atk * atkW) + (float) ((double) hp * hpW);
        p = p + (float) ((double) def * defW);
        p = p + (float) ((double) res * resW);
        return p;
    }

    public float beFactorOf(String enemyKey) {
        JSONObject e = enemy(enemyKey);
        if (e != null && e.get("beFactor") instanceof Number && e.getDoubleValue("beFactor") > 0) {
            return (float) e.getDoubleValue("beFactor");
        }
        return 1f;
    }

    /** 敌人 enum 类型名 → enemyType 序号（1..9；未知 → 1=SPECIAL）。 */
    public static int enemyTypeId(String typeName) {
        if (typeName != null) {
            for (int i = 0; i < ENEMY_TYPE_ORDER.length; i++) {
                if (ENEMY_TYPE_ORDER[i].equalsIgnoreCase(typeName.trim())) {
                    return i + 1;
                }
            }
        }
        return 1;
    }

    // ── SP 机变排期（只读；效果 P1） ──────────────────────────────────────────

    /**
     * 某模式某 SP 回合的机变排期节点：{@code choices.schedule[modeId].rounds[round]}（families/cards/events…）。
     * 非 SP 回合或数据缺失返回 null。MVP 只暴露事件/卡池信息，抽卡与效果应用为 P1。
     */
    public JSONObject spSchedule(String modeId, int round) {
        JSONObject sch = choices.getJSONObject("schedule");
        JSONObject modeSch = sch == null ? null : sch.getJSONObject(modeId);
        JSONObject rounds = modeSch == null ? null : modeSch.getJSONObject("rounds");
        return rounds == null ? null : rounds.getJSONObject(String.valueOf(round));
    }

    /** 机变选择定义（{@code choices.cards} / {@code effectChoiceInfoDict} 的整理；缺省 null）。 */
    public JSONObject spCard(String cardId) {
        JSONObject cards = choices.getJSONObject("cards");
        return cards == null ? null : cards.getJSONObject(cardId);
    }
}
