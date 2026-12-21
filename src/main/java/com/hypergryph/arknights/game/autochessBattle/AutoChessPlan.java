package com.hypergryph.arknights.game.autochessBattle;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 一局「卫戍协议:规程（V3_1_1）」的开局计划：模式 / 难度 / 地图 / Boss / 禁用盟约 / 被禁棋子 / 初始种子。
 *
 * <p>2026-12-19 新增：<b>802 房间快照、300 初始态、302/306/354 与规则引擎必须同源</b>。
 * 之前 RoomServer 用 V3_1 的硬编码旧 BOND_IDS / BOSS 池 / 固定 m01，Context/规则又各自兜底，
 * 导致「房间界面禁的盟约 / 显示的地图 / 对局里实际规则」各说各话。
 *
 * <p>数据全部来自 {@code data/autochess/}（V3_1_1 官方表构建，见该目录 README）：
 * <ul>
 *   <li>{@code config.json}：{@code modes[modeId]}（difficulty/stages/bossWeights/hiddenBossWeights/
 *       inactiveEnemyKeys…）、{@code bans[difficulty]}（core/addon 禁用数）；</li>
 *   <li>{@code bonds.json}：26 个盟约（10 core + 16 addon，{@code isCore}/{@code identifier}）；</li>
 *   <li>{@code chess.json}：312 棋子（{@code identifier}/{@code visible}/{@code isGolden}/{@code bonds}）；</li>
 *   <li>{@code bans}：{@code bonds.json} 里 core 被禁或全部 addon 被禁 → 该棋子禁用。</li>
 * </ul>
 *
 * <p>确定性：同一 {@code teamId} + 模式每次 {@link #forTeam} 结果一致（{@code new Random(seed)} 同序列），
 * 因此 802 多次推送、Context 登记、802→300 全部一致；不同房间（teamId 不同）种子不同。
 * {@code stageSeed} 按官服 5 个抓包样本（007/046/049/062/065）恒为 {@code 0x908D6AEE}，
 * 可用 {@code server.autochess.stageSeed} 覆盖。
 */
public final class AutoChessPlan {

    /** 官服样本固定 stageSeed（5 局一致：funny/normal/hard、2 人/4 人）。 */
    public static final int DEFAULT_STAGE_SEED = 0x908D6AEE;

    private static final String[] MONSTER_POOL = {
            "CRITIC", "FLY", "INVISIBLE", "REFLECTION", "DOT", "TIMES", "ELEMENT", "REBORN"
    };

    public String modeId = "mode_multi_funny";
    public String difficulty = "FUNNY";
    public String stageId = "act3autochess_m01";
    public String bossId = "boss_1";
    public String hiddenBossId = "";
    public int stageSeed = DEFAULT_STAGE_SEED;
    /** 本局被禁的盟约 id（core 在前、addon 在后；顺序与 802 bannedOptions 一致）。 */
    public final List<String> bannedBonds = new ArrayList<>();
    /** 单人规程 V3_1_1：核心盟约洗牌后分两组（每组 floor(n/2)），玩家二选一；多人为空。 */
    public final List<List<String>> bondChoiceGroups = new ArrayList<>();
    /** 单人规程：附加盟约抽样（每个选项组都附带这些 addon）。 */
    public final List<String> soloAddonBonds = new ArrayList<>();
    /** 单人 802 bannedOptions 的两个选项组（= 核心组 + soloAddonBonds）；多人空。 */
    public final List<List<String>> banOptionGroups = new ArrayList<>();
    /** 盟约 id → 该盟约下会被禁用的棋子 identifier（升序；802 bannedOptions 用）。 */
    public final Map<String, int[]> bannedOptions = new LinkedHashMap<>();
    /** 被禁用的棋子 chessId（含 base/golden；规则引擎池过滤用）。 */
    public final Set<String> bannedChess = new HashSet<>();
    /** 本模式不会出现的敌人 key（config.modes[mode].inactiveEnemyKeys）。 */
    public final Set<String> inactiveEnemyKeys = new HashSet<>();
    /** 802 monsterKeys（本局禁用的敌人类型名；沿用官服 8 选 3 形状）。 */
    public final List<String> monsterKeys = new ArrayList<>();

    private AutoChessPlan() {
    }

    // ── 数据缓存（data/autochess，V3_1_1） ────────────────────────────────

    private static volatile JSONObject CFG;
    private static volatile JSONObject BONDS;
    private static volatile JSONObject CHESS;
    private static volatile JSONObject BOSSES;

    private static JSONObject load(String name) {
        try {
            Path p = Paths.get(System.getProperty("user.dir"), "data", "autochess", name);
            return JSONObject.parseObject(new String(Files.readAllBytes(p), StandardCharsets.UTF_8),
                    com.alibaba.fastjson.parser.Feature.OrderedField);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][plan] 读取 data/autochess/" + name + " 失败: " + e);
            return new JSONObject(true);
        }
    }

    private static JSONObject cfg() {
        JSONObject c = CFG;
        if (c == null) {
            synchronized (AutoChessPlan.class) {
                if (CFG == null) {
                    CFG = load("config.json");
                }
                c = CFG;
            }
        }
        return c;
    }

    private static JSONObject bonds() {
        JSONObject b = BONDS;
        if (b == null) {
            synchronized (AutoChessPlan.class) {
                if (BONDS == null) {
                    BONDS = load("bonds.json");
                }
                b = BONDS;
            }
        }
        return b;
    }

    private static JSONObject chess() {
        JSONObject c = CHESS;
        if (c == null) {
            synchronized (AutoChessPlan.class) {
                if (CHESS == null) {
                    CHESS = load("chess.json");
                }
                c = CHESS;
            }
        }
        return c;
    }

    private static JSONObject bosses() {
        JSONObject b = BOSSES;
        if (b == null) {
            synchronized (AutoChessPlan.class) {
                if (BOSSES == null) {
                    BOSSES = load("bosses.json");
                }
                b = BOSSES;
            }
        }
        return b;
    }

    private static String cfgString(String key) {
        try {
            JSONObject sc = ArknightsApplication.serverConfig;
            JSONObject server = sc == null ? null : sc.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            return ac == null ? null : ac.getString(key);
        } catch (Exception e) {
            return null;
        }
    }

    // ── 计算 ──────────────────────────────────────────────────────────────

    /** 按 teamId + 模式计算本局计划（确定性；未知模式兜底 funny）。 */
    public static AutoChessPlan forTeam(String teamId, String modeIdRaw) {
        AutoChessPlan plan = new AutoChessPlan();
        JSONObject cfg = cfg();
        JSONObject modes = cfg.getJSONObject("modes");
        String mode = AutoChessBattleContext.normMode(modeIdRaw);
        JSONObject mcfg = modes == null ? null : modes.getJSONObject(mode);
        if (mcfg == null) {
            mode = "mode_multi_funny";
            mcfg = modes == null ? null : modes.getJSONObject(mode);
        }
        plan.modeId = mode;
        boolean solo = mode.startsWith("mode_single_");
        plan.difficulty = mcfg == null ? "FUNNY" : mcfg.getString("difficulty");
        if (plan.difficulty == null || plan.difficulty.isEmpty()) {
            plan.difficulty = mode.contains("hard") ? "HARD" : mode.contains("normal") ? "NORMAL"
                    : mode.contains("abyss") ? "ABYSS" : "FUNNY";
        }

        long seed = (teamId == null || teamId.isEmpty())
                ? 0x5EEDL : ((long) teamId.hashCode() * 1000003L + 17L);
        java.util.Random rnd = new java.util.Random(seed);

        // 1) 禁用盟约：config.bans[difficulty] = {core, addon}，从 10 core / 16 addon 里随机抽
        JSONObject bonds = bonds();
        List<String> coreAll = new ArrayList<>();
        List<String> addonAll = new ArrayList<>();
        java.util.Set<String> soloInactive = new java.util.HashSet<>();
        if (mcfg != null && mcfg.getJSONArray("inactiveBondIds") != null) {
            JSONArray ia = mcfg.getJSONArray("inactiveBondIds");
            for (int i = 0; i < ia.size(); i++) {
                soloInactive.add(ia.getString(i));
            }
        }
        for (String bid : bonds.keySet()) {
            JSONObject b = bonds.getJSONObject(bid);
            if (b == null) {
                continue;
            }
            // 禁用盟约必须在当前 V3_1_1 表里真的有棋子（官方 multi 的 bannedOptions 每条约 5~10 枚）；
            // 0 枚的盟约（如 suntShip 空壳）会写出 unitN=0，客户端 1/3 禁用盟约界面渲染失败/消失。
            if (Op300.bandChessIds(bid).length == 0) {
                continue;
            }
            // 单人/多人统一：只在 weight>0 且非本模式静态禁用的盟约里抽（与 rules.drawDisabledBonds 同口径）；
            // 否则会抽出本模式不存在的盟约（如 miraShip/suntShip），禁用列表出现 0 枚/无效盟约。
            if (!(b.get("weight") instanceof Number) || b.getDoubleValue("weight") <= 0 || soloInactive.contains(bid)) {
                continue;
            }
            if (b.getBooleanValue("isCore")) {
                coreAll.add(bid);
            } else {
                addonAll.add(bid);
            }
        }
        Collections.sort(coreAll);
        Collections.sort(addonAll);
        int nCore = 0;
        int nAddon = 2;
        JSONObject bansCfg = cfg.getJSONObject("bans");
        JSONObject bc = bansCfg == null ? null : bansCfg.getJSONObject(plan.difficulty);
        if (bc != null) {
            nCore = Math.max(0, bc.getIntValue("core"));
            nAddon = Math.max(0, bc.getIntValue("addon"));
        }
        // 外部配置可覆盖（调试/回放）
        String bannedCfg = cfgString("bannedBonds");
        if (bannedCfg != null && !bannedCfg.trim().isEmpty()) {
            for (String one : bannedCfg.split(",")) {
                String s = one.trim();
                if (!s.isEmpty() && bonds.getJSONObject(s) != null) {
                    plan.bannedBonds.add(s);
                }
            }
        } else {
            Collections.shuffle(coreAll, rnd);
            Collections.shuffle(addonAll, rnd);
            if (solo) {
                // 单人规程：核心盟约整表洗牌后分两组（每组 floor(n/2)），玩家开局二选一；
                // 附加盟约仍抽 nAddon 个、附在每个选项组里（802 bannedOptions 出 2 个选项组）。
                int half = coreAll.size() / 2;
                List<String> g0 = new ArrayList<>(coreAll.subList(0, half));
                List<String> g1 = new ArrayList<>(coreAll.subList(half, Math.min(coreAll.size(), half * 2)));
                plan.bondChoiceGroups.add(g0);
                plan.bondChoiceGroups.add(g1);
                for (int i = 0; i < Math.min(nAddon, addonAll.size()); i++) {
                    plan.soloAddonBonds.add(addonAll.get(i));
                }
                plan.bannedBonds.addAll(plan.soloAddonBonds);
                for (List<String> g : plan.bondChoiceGroups) {
                    List<String> opt = new ArrayList<>(g);
                    opt.addAll(plan.soloAddonBonds);
                    plan.banOptionGroups.add(opt);
                }
            } else {
                for (int i = 0; i < Math.min(nCore, coreAll.size()); i++) {
                    plan.bannedBonds.add(coreAll.get(i));
                }
                for (int i = 0; i < Math.min(nAddon, addonAll.size()); i++) {
                    plan.bannedBonds.add(addonAll.get(i));
                }
            }
        }
        // 2) 被禁棋子：与官服/上游 gamedata.bondsExclude + 规则引擎同一口径——
        //    有核心盟约的干员：**全部核心盟约**都被禁才禁（任一核心仍亮 → 该干员仍可用，例如 3_02_a 萨尔贡被禁但莱塔尼亚亮着）；
        //    无核心盟约的干员：**全部附加盟约**都被禁才禁。
        //    旧实现用「任一核心被禁」+ 把两个选项组都算灰 → 过度禁用整盟约干员，官服 238 抓包已证伪。
        //    注意：802 bannedOptions / 1/3 界面仍按「每个被禁盟约列出该盟约全部棋子」展示（那是展示清单，不是实际禁用口径）。
        java.util.Set<String> offActive = new java.util.LinkedHashSet<>(plan.bannedBonds);
        offActive.addAll(soloInactive);        // 与规则引擎 bannedChessForBonds(drawn, staticInactiveBonds) 同口径：模式静态禁用盟约也算灰
        JSONObject chess = chess();
        for (String cid : chess.keySet()) {
            JSONObject c = chess.getJSONObject(cid);
            if (c == null) {
                continue;
            }
            JSONArray bl = c.getJSONArray("bonds");
            if (bl == null || bl.isEmpty()) {
                continue;
            }
            List<String> coreBonds = new ArrayList<>();
            List<String> allBonds = new ArrayList<>();
            for (int k = 0; k < bl.size(); k++) {
                String b = bl.getString(k);
                if (b == null || b.isEmpty()) {
                    continue;
                }
                allBonds.add(b);
                JSONObject bo = bonds.getJSONObject(b);
                if (bo != null && bo.getBooleanValue("isCore")) {
                    coreBonds.add(b);
                }
            }
            List<String> relevant = coreBonds.isEmpty() ? allBonds : coreBonds;
            if (relevant.isEmpty()) {
                continue;
            }
            boolean banned = true;
            for (String b : relevant) {
                if (!offActive.contains(b)) {
                    banned = false;
                    break;
                }
            }
            if (banned) {
                plan.bannedChess.add(cid);
            }
        }

        // 3) 802 bannedOptions：每个被禁盟约 → 该盟约下会被禁用的棋子 identifier（升序）
        java.util.Set<String> optionBonds = new java.util.LinkedHashSet<>();
        for (List<String> opt : plan.banOptionGroups) {
            optionBonds.addAll(opt);
        }
        if (optionBonds.isEmpty()) {
            optionBonds.addAll(plan.bannedBonds);
        }
        for (String b : optionBonds) {
            plan.bannedOptions.put(b, Op300.bandChessIds(b));
        }

        // 4) 地图：config.modes[mode].stages（funny=[m01]；normal/hard/abyss 多图）
        JSONArray stages = mcfg == null ? null : mcfg.getJSONArray("stages");
        List<String> stageList = new ArrayList<>();
        if (stages != null) {
            for (int i = 0; i < stages.size(); i++) {
                String s = stages.getString(i);
                if (s != null && !s.isEmpty()) {
                    stageList.add(s);
                }
            }
        }
        String stageOverride = cfgString("stageId");
        if (stageOverride != null && !stageOverride.trim().isEmpty()) {
            plan.stageId = stageOverride.trim();
        } else if (!stageList.isEmpty()) {
            plan.stageId = stageList.get(rnd.nextInt(stageList.size()));
        }

        // 5) Boss：bossWeights / hiddenBossWeights（官服：funny hidden 为空；normal/hard/abyss hidden 6 选 1）
        plan.bossId = pickWeighted(mcfg == null ? null : mcfg.getJSONObject("bossWeights"), rnd, "boss_1");
        plan.hiddenBossId = pickWeighted(mcfg == null ? null : mcfg.getJSONObject("hiddenBossWeights"), rnd, "");

        // 6) 初始种子：**2026-12-19 真机修正：按 teamId 派生（每局不同）**。
        // 官服 5 个样本的 stageSeed 都是 0x908D6AEE，但旧实现把它同时当作规则 RNG 种子 → 商店/地图每局完全相同
        // （用户反馈「怪恒定、商店恒定」）。现在 stageSeed 由 teamId 确定性派生（同队重连一致、不同队不同），
        // 既给 300/客户端选图/波次用，也给 AutoChessRules 的 rngShop/波次用；仍可用 server.autochess.stageSeed 固定覆盖。
        int derivedSeed = (int) ((seed * 0x9E3779B97F4A7C15L) >>> 32);
        plan.stageSeed = derivedSeed == 0 ? DEFAULT_STAGE_SEED : derivedSeed;
        String seedCfg = cfgString("stageSeed");
        if (seedCfg != null && !seedCfg.trim().isEmpty()) {
            try {
                plan.stageSeed = (int) Long.decode(seedCfg.trim()).longValue();
            } catch (Exception ignore) {
            }
        }

        // 7) 本模式不出现的敌人 key（inactiveEnemyKeys）
        JSONArray inact = mcfg == null ? null : mcfg.getJSONArray("inactiveEnemyKeys");
        if (inact != null) {
            for (int i = 0; i < inact.size(); i++) {
                String k = inact.getString(i);
                if (k != null && !k.isEmpty()) {
                    plan.inactiveEnemyKeys.add(k);
                }
            }
        }

        // 8) 802 monsterKeys：官服 8 选 3（沿用既有形状；与 V3_1_1 的 9 类敌人调度无直接关系）
        List<String> pool = new ArrayList<>(Arrays.asList(MONSTER_POOL));
        Collections.shuffle(pool, rnd);
        int monsterCnt = solo ? 2 : 3;   // 官服 237：单人有 2 个 monsterKeys（CRITIC/TIMES）
        for (int i = 0; i < Math.min(monsterCnt, pool.size()); i++) {
            plan.monsterKeys.add(pool.get(i));
        }
        return plan;
    }

    private static String pickWeighted(JSONObject weights, java.util.Random rnd, String def) {
        if (weights == null || weights.isEmpty()) {
            return def;
        }
        List<String> keys = new ArrayList<>(weights.keySet());
        Collections.sort(keys);
        int total = 0;
        for (String k : keys) {
            total += Math.max(0, weights.getIntValue(k));
        }
        if (total <= 0) {
            return def;
        }
        int r = rnd.nextInt(total);
        for (String k : keys) {
            r -= Math.max(0, weights.getIntValue(k));
            if (r < 0) {
                return k;
            }
        }
        return keys.get(keys.size() - 1);
    }

    /** 活跃盟约 identifier 列表（升序；funny=18，normal/hard/abyss=26，来自 V3_1_1 modeDataDict）。 */
    public int[] activeBondIds() {
        return Op300.activeBondIds(modeId);
    }

    /** 某盟约的 7B bondIdentifier 映射（bondId→identifier，来自 bonds.json）。 */
    public static int bondIdentifier(String bondId) {
        JSONObject b = bonds().getJSONObject(bondId);
        return b == null ? 0 : b.getIntValue("identifier");
    }

    /**
     * 真实 Boss 血池：{@code floor(bosses[bossId].bloodByMode[modeId] × (alivePlayers + 0.01))}。
     * 依据 ac-proto 对 007/046/065 三样本的拟合（funny 4p/2p、normal 4p 全部命中；V3_1_1 表）。0=未知。
     */
    public static int bossHp(String modeId, String bossId, int alive) {
        try {
            JSONObject b = bosses().getJSONObject(bossId);
            if (b == null) {
                return 0;
            }
            String mode = AutoChessBattleContext.normMode(modeId);
            int blood = 0;
            JSONObject bm = b.getJSONObject("bloodByMode");
            if (bm != null) {
                blood = bm.getIntValue(mode);
            }
            if (blood <= 0) {
                JSONObject bp = b.getJSONObject("bloodPoint");
                String diff = "FUNNY";
                JSONObject mcfg = cfg().getJSONObject("modes") == null ? null
                        : cfg().getJSONObject("modes").getJSONObject(mode);
                if (mcfg != null && mcfg.getString("difficulty") != null) {
                    diff = mcfg.getString("difficulty");
                }
                if (bp != null) {
                    blood = bp.getIntValue(diff);
                }
            }
            if (blood <= 0) {
                return 0;
            }
            long hp = (long) Math.floor(blood * (Math.max(1, alive) + 0.01));
            return hp > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) hp;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 调试/日志用单行摘要。 */
    public String summary() {
        return "mode=" + modeId + " diff=" + difficulty + " stage=" + stageId
                + " boss=" + bossId + " hidden=" + hiddenBossId + " seed=0x"
                + Integer.toHexString(stageSeed) + " banned=" + bannedBonds
                + " bannedChess=" + bannedChess.size();
    }
}
