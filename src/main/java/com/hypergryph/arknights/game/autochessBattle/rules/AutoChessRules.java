package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.BattleInfo;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.BondView;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.Good;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.Loc;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.Offer;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.OfferSlot;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.Piece;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPositions.PosUnit;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessWaves.RoundEnemy;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 卫戍协议 V3_1_1（规程）规则引擎核心 —— 纯 Java，无 Spring / 网络 / 数据库依赖。
 *
 * <h3>接线方式（lead）</h3>
 * <pre>
 * AutoChessRules rules = new AutoChessRules(dataDir);         // dataDir = .../data/autochess
 * AutoChessRules.InitConfig cfg = new AutoChessRules.InitConfig();
 * cfg.teamId = ...; cfg.modeId = "mode_multi_normal"; cfg.stageId = plan.stageId; ...
 * cfg.players.add(new AutoChessRules.InitPlayer(uid, uidIndex1Based, nickname, bandId, bandHp));
 * rules.init(cfg);                                            // 外部计划优先；缺省引擎兜底
 * rules.startRound(1);                                        // R1：加收入 4、roll 商店（rngShop）、refreshSeq=1
 * rules.refresh(uid); rules.freeze(uid, slotId, true); rules.upgrade(uid);
 * rules.buy(uid, slotId, isSpecial); rules.sell(uid, instId); rules.move(uid, posUnits);
 * rules.prepOf(uid);                                          // 302 f7 / 306 / 354 的 Prep 数据（JSONObject）
 * rules.reportBattle(uid, report311);                         // 311 / 313
 * rules.finishRound();                                        // 结算/淘汰/下一回合（自动 startRound）或进入隐藏/结果
 * rules.snapshot();  AutoChessRules.fromJson(dataDir, json);  // 存 DB / 重连
 * </pre>
 *
 * <h3>规则来源与假设</h3>
 * <ul>
 *   <li>RNG：上游实际是 mulberry32 + deriveSeed（任务简报写作 xorshift32 有误）；黄金样本 {@code ac_golden_r1.json} 对拍。</li>
 *   <li>手牌编码：{@code slot = -position}（0..-9 常规、-10..-14 暂存）；327 手牌格真实编码待 ac-proto 实机确认。</li>
 *   <li>Boss 回合 LP：团队 LP 合并 + 漏怪 lpr / 加时扣 1/秒；上报缺 lpr 时按 {@code min(10, counted)} 兜底。</li>
 *   <li>Boss 回合部署格：只校验己方半场范围（不按 boss 地图判定），普通回合按 stages 部署图判定。</li>
 *   <li>隐秘核心解锁：层数效果 P1（层数恒 0）→ 默认不解锁；可用 {@code state.hiddenUnlocked=true} 强制。</li>
 *   <li>策略效果：仅实现 {@code coin_carry_over}（band_cannot 留钱+利息）与 {@code give_coin_in_round}（band_lmlee R3）；
 *       其余（首购改价/返棋/送棋/随机装备等）P1。</li>
 * </ul>
 */
public final class AutoChessRules {
    /** 奖励选择窗最大槽位（上游 MAX_OFFER_SLOTS = 6）。 */
    private static final int MAX_OFFER_SLOTS = 6;

    private final AutoChessData gd;
    private AutoChessMatchState state;

    // ── 构造 / 加载 ──────────────────────────────────────────────────────────

    public AutoChessRules(File dataDir) {
        this(new AutoChessData(dataDir));
    }

    public AutoChessRules(String dataDir) {
        this(new AutoChessData(new File(dataDir)));
    }

    public AutoChessRules(AutoChessData data) {
        if (data == null) {
            throw new IllegalArgumentException("AutoChessRules: data == null");
        }
        this.gd = data;
    }

    public static AutoChessRules load(String dataDir) {
        return new AutoChessRules(dataDir);
    }

    public static AutoChessRules load(File dataDir) {
        return new AutoChessRules(dataDir);
    }

    /** 从快照 JSON 恢复（重连/读库）。 */
    public static AutoChessRules fromJson(String dataDir, String json) {
        return fromJson(new File(dataDir), json);
    }

    public static AutoChessRules fromJson(File dataDir, String json) {
        AutoChessRules r = new AutoChessRules(dataDir);
        r.restore(json);
        return r;
    }

    /** 用快照 JSON 覆盖当前对局状态（同一 dataDir 实例可复用）。 */
    public void restore(String json) {
        JSONObject o = JSON.parseObject(json, Feature.OrderedField);
        if (o == null) {
            throw new IllegalArgumentException("AutoChessRules.restore: 空快照");
        }
        AutoChessMatchState s = AutoChessMatchState.fromJson(o, gd.benchSize(), gd.tempSize());
        if (s.modeId == null || s.modeId.isEmpty() || gd.mode(s.modeId) == null) {
            throw new IllegalArgumentException("AutoChessRules.restore: 未知模式 " + s.modeId);
        }
        this.state = s;
    }

    public AutoChessData data() {
        return gd;
    }

    public AutoChessMatchState state() {
        return state;
    }

    public String snapshot() {
        return state == null ? "{}" : state.toJson().toJSONString();
    }

    public JSONObject toJson() {
        return state == null ? new JSONObject() : state.toJson();
    }

    // ── 初始化配置 ───────────────────────────────────────────────────────────

    /** 外部对局计划 + 玩家列表。缺省字段由引擎按 config 兜底生成；外部传入的 bannedBonds/bannedChess 优先（不另算）。 */
    public static final class InitConfig {
        public String teamId = "";
        public String modeId = "";
        /** 关卡（如 act3autochess_m01）；null/空 = 引擎按 mode.stages 加权抽。 */
        public String stageId;
        /** 最终攻势 Boss（如 boss_3）；null/空 = 引擎按 mode.bossWeights 抽。 */
        public String bossId;
        /** 隐秘核心 Boss；null/空 = 引擎按 mode.hiddenBossWeights 抽（仅模式有 hiddenRound 时）。 */
        public String hiddenBossId;
        /** 对局种子（= stageSeed）；null 或 0 = 引擎随机一个非 0 种子。 */
        public Long stageSeed;
        public List<InitPlayer> players = new ArrayList<>();
        /** 本局随机禁用的盟约（lead 的 AutoChessPlan.bannedBonds）；null/空 = 引擎按 config.bans 抽。 */
        public List<String> bannedBonds;
        /** 单人规程：802 的两个核心禁约选项组（外部 AutoChessPlan 生成，规则引擎按选中组重建池）。 */
        public List<List<String>> bondChoiceGroups;
        /** 单人规程：每个选项组附带的附加盟约抽样。 */
        public List<String> addonBonds;
        /** 单人规程：玩家选中的选项组（0/1，-1=未选）。 */
        public int bondGroupPicked = -1;
        /** 被禁用的基础棋子；null/空 = 由 bannedBonds 按 bondsExclude 推导（或引擎抽取）。 */
        public List<String> bannedChess;
        /** 干员/棋子白名单（账号已拥有干员 ∩ 官方 chessSquad 的棋）；null/空 = 不限制（离线测试/无存档）。 */
        public List<String> allowedChess;
        /** 额外禁敌 key（并入 mode.inactiveEnemyKeys，影响 pick）；可为 null。 */
        public List<String> bannedEnemyKeys;
        /** 是否强制解锁隐秘核心（P1 层数未实现时，lead 可显式置 true）。 */
        public boolean hiddenUnlocked = false;
        /** 起始 instId（缺省 1）。 */
        public int instIdStart = 1;

        public static InitConfig fromJson(JSONObject o) {
            InitConfig c = new InitConfig();
            if (o == null) {
                return c;
            }
            c.teamId = o.getString("teamId") == null ? "" : o.getString("teamId");
            c.modeId = o.getString("modeId") == null ? "" : o.getString("modeId");
            c.stageId = o.getString("stageId");
            c.bossId = o.getString("bossId");
            c.hiddenBossId = o.getString("hiddenBossId");
            if (o.containsKey("stageSeed") && o.get("stageSeed") instanceof Number) {
                c.stageSeed = o.getLong("stageSeed");
            }
            JSONArray ps = o.getJSONArray("players");
            if (ps != null) {
                for (int i = 0; i < ps.size(); i++) {
                    c.players.add(InitPlayer.fromJson(ps.getJSONObject(i)));
                }
            }
            c.bannedBonds = strList(o.getJSONArray("bannedBonds"));
            JSONArray bcg = o.getJSONArray("bondChoiceGroups");
            if (bcg != null) {
                c.bondChoiceGroups = new ArrayList<>();
                for (int i = 0; i < bcg.size(); i++) {
                    c.bondChoiceGroups.add(strList(bcg.getJSONArray(i)));
                }
            }
            c.addonBonds = strList(o.getJSONArray("addonBonds"));
            if (o.containsKey("bondGroupPicked")) {
                c.bondGroupPicked = o.getIntValue("bondGroupPicked");
            }
            c.bannedChess = strList(o.getJSONArray("bannedChess"));
            c.allowedChess = strList(o.getJSONArray("allowedChess"));
            c.bannedEnemyKeys = strList(o.getJSONArray("bannedEnemyKeys"));
            c.hiddenUnlocked = o.getBooleanValue("hiddenUnlocked");
            if (o.containsKey("instIdStart")) {
                c.instIdStart = o.getIntValue("instIdStart");
            }
            return c;
        }
    }

    /** 开局玩家：uid + 官方 uidIndex（1-based）+ 昵称 + 策略 + 初始生命。 */
    public static final class InitPlayer {
        public String uid = "";
        /** 官方 uidIndex（1-based）；0 = 按列表顺序自动 1..n。 */
        public int uidIndex = 0;
        public String nickname = "";
        public String bandId = "";
        /** 初始 LP（= 策略 totalHp / 房间 bandHp）；0 = 用 bands[bandId].totalHp，再缺省 24。 */
        public int bandHp = 0;
        /**
         * 2026-12-22：房间服 831 自选编队（自定义队伍）选中的 DIY chessId 列表（如 chess_char_6_diy1_a）。
         * 规则商店每轮会把这些棋子优先加入该玩家商店；未选中的 DIY 不进店。
         */
        public List<String> diyChess = new ArrayList<>();

        public InitPlayer() {
        }

        public InitPlayer(String uid, int uidIndex, String nickname, String bandId, int bandHp) {
            this.uid = uid;
            this.uidIndex = uidIndex;
            this.nickname = nickname;
            this.bandId = bandId;
            this.bandHp = bandHp;
        }

        public static InitPlayer fromJson(JSONObject o) {
            InitPlayer p = new InitPlayer();
            p.uid = o.getString("uid") == null ? "" : o.getString("uid");
            p.uidIndex = o.containsKey("uidIndex") ? o.getIntValue("uidIndex") : (o.containsKey("index") ? o.getIntValue("index") : 0);
            p.nickname = o.getString("nickname") == null ? "" : o.getString("nickname");
            p.bandId = o.getString("bandId") == null ? "" : o.getString("bandId");
            p.bandHp = o.containsKey("bandHp") ? o.getIntValue("bandHp") : (o.containsKey("hp") ? o.getIntValue("hp") : 0);
            p.diyChess = strList(o.getJSONArray("diyChess"));
            return p;
        }
    }

    // ── 初始化 ───────────────────────────────────────────────────────────────

    /**
     * 初始化对局（不开始回合；随后调用 {@link #startRound(int)}）。可重复调用（重开一局）。
     */
    public AutoChessResult init(InitConfig cfg) {
        if (cfg == null || cfg.modeId == null || cfg.modeId.isEmpty()) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_DATA, "modeId 为空");
        }
        if (gd.mode(cfg.modeId) == null) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_DATA, "未知模式: " + cfg.modeId);
        }
        if (cfg.players == null || cfg.players.isEmpty()) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "players 为空");
        }
        String modeId = cfg.modeId;
        long seed;
        if (cfg.stageSeed != null && cfg.stageSeed != 0L) {
            seed = cfg.stageSeed & 0xFFFFFFFFL;
        } else {
            seed = (System.nanoTime() & 0xFFFFFFFFL);
            if (seed == 0) {
                seed = 0x908D6AEEL;
            }
        }
        // 外部禁敌并入 pick 过滤
        Set<String> extraInactive = new HashSet<>();
        if (cfg.bannedEnemyKeys != null) {
            extraInactive.addAll(cfg.bannedEnemyKeys);
        }
        AutoChessWaves.Setup setup = AutoChessWaves.setup(gd, modeId, seed, cfg.stageId, cfg.bossId, cfg.hiddenBossId, extraInactive);

        AutoChessMatchState s = new AutoChessMatchState();
        s.teamId = cfg.teamId == null ? "" : cfg.teamId;
        s.modeId = modeId;
        s.stageId = setup.stageId == null ? "" : setup.stageId;
        s.bossId = setup.bossId;
        s.hiddenBossId = setup.hiddenBossId;
        s.seed = seed;
        s.round = 0;
        s.phase = AutoChessMatchState.PHASE_LOBBY;
        s.lastRound = gd.lastRound(modeId);
        s.bossRound = gd.bossRound(modeId);
        s.hiddenRound = gd.hiddenRound(modeId);
        s.difficulty = gd.difficulty(modeId);
        s.setup = setup;
        s.hiddenUnlocked = cfg.hiddenUnlocked;
        s.nextInstId = Math.max(1, cfg.instIdStart);
        s.rngShopState = AutoChessRng.create(AutoChessRng.deriveSeed(seed, "shop")).getState();

        // 禁盟约 / 禁棋（外部传入优先，不另算）
        Set<String> modeInactive = gd.inactiveBonds(modeId);
        List<String> staticOff = new ArrayList<>();
        for (String b : gd.bondIds()) {
            if (modeInactive.contains(b)) {
                staticOff.add(b);
            }
        }
        Collections.sort(staticOff);
        s.staticInactiveBonds = staticOff;

        boolean externalBans = cfg.bannedBonds != null && !cfg.bannedBonds.isEmpty();
        boolean externalChoice = cfg.bondChoiceGroups != null && !cfg.bondChoiceGroups.isEmpty();
        if (externalChoice) {
            // 单人规程：外部计划给出的两个核心组 + addon，按玩家选中组重建禁用盟约/棋池
            s.bondChoiceGroups = new ArrayList<>();
            for (List<String> g : cfg.bondChoiceGroups) {
                s.bondChoiceGroups.add(new ArrayList<>(g));
            }
            s.bondAddonBonds = cfg.addonBonds == null ? new ArrayList<>() : new ArrayList<>(cfg.addonBonds);
            s.bondGroupPicked = cfg.bondGroupPicked;
            List<String> chosen = new ArrayList<>();
            if (s.bondGroupPicked >= 0 && s.bondGroupPicked < s.bondChoiceGroups.size()) {
                chosen.addAll(s.bondChoiceGroups.get(s.bondGroupPicked));
            }
            chosen.addAll(s.bondAddonBonds);
            s.disabledBonds = new ArrayList<>(new TreeSet<>(chosen));
        } else if (externalBans) {
            s.disabledBonds = new ArrayList<>(new TreeSet<>(cfg.bannedBonds));
            s.bondChoiceGroups = new ArrayList<>();
            s.bondGroupPicked = -1;
        } else {
            DrawnBonds db = drawDisabledBonds(gd, modeId, AutoChessRng.fromState(setup.rngSetupState));
            s.disabledBonds = db.drawn;
            s.bondChoiceGroups = db.choiceGroups;
            s.bondGroupPicked = -1;
        }
        if (cfg.bannedChess != null && !cfg.bannedChess.isEmpty()) {
            s.bannedChess = new ArrayList<>(new TreeSet<>(cfg.bannedChess));
        } else {
            s.bannedChess = bannedChessForBonds(gd, s.disabledBonds, s.staticInactiveBonds);
        }
        // 干员过滤器：只允许白名单（账号拥有干员 ∩ 官方 chessSquad）内的棋子进池/进商店
        if (cfg.allowedChess != null && !cfg.allowedChess.isEmpty()) {
            Set<String> allow = new HashSet<>(cfg.allowedChess);
            Set<String> b = new TreeSet<>(s.bannedChess);
            for (String cid : gd.visibleChess()) {
                if (!allow.contains(cid)) {
                    b.add(cid);
                }
            }
            s.bannedChess = new ArrayList<>(b);
        }
        Set<String> inactiveEnemies = new TreeSet<>(gd.inactiveEnemyKeys(modeId));
        inactiveEnemies.addAll(extraInactive);
        s.bannedEnemyKeys = new ArrayList<>(inactiveEnemies);
        s.pool = AutoChessPool.create(gd, modeId, s.bannedChess);

        // 玩家
        List<InitPlayer> in = new ArrayList<>(cfg.players);
        in.sort(Comparator.comparingInt(a -> a.uidIndex <= 0 ? Integer.MAX_VALUE : a.uidIndex));
        int auto = 0;
        int bench = gd.benchSize();
        int temp = gd.tempSize();
        Set<String> seenUid = new HashSet<>();
        for (InitPlayer ip : in) {
            auto++;
            AutoChessPlayerState p = new AutoChessPlayerState();
            p.uid = ip.uid == null || ip.uid.isEmpty() ? "player" + auto : ip.uid;
            if (!seenUid.add(p.uid)) {
                return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "重复 uid: " + p.uid);
            }
            p.index = ip.uidIndex > 0 ? ip.uidIndex : auto;
            p.nickname = ip.nickname == null ? "" : ip.nickname;
            String bandId = ip.bandId == null || ip.bandId.isEmpty() ? gd.timeoutBandId(modeId) : ip.bandId;
            if (gd.band(bandId) == null) {
                bandId = gd.defaultBandId();
            }
            p.bandId = bandId;
            // 房间 831 自选编队：选中的 DIY 棋子进该玩家商店（去重、只收表里存在的）
            p.diyChess = new ArrayList<>();
            if (ip.diyChess != null) {
                for (String d : ip.diyChess) {
                    if (d != null && !d.isEmpty() && gd.chess(d) != null && !p.diyChess.contains(d)) {
                        p.diyChess.add(d);
                    }
                }
            }
            p.lp = ip.bandHp > 0 ? ip.bandHp : gd.bandHp(bandId);
            p.funds = gd.bandInitialFunds(bandId); // V3_1_1 = 0；旧赛季 band_merchant 类初始金
            p.hand = new Piece[bench];
            p.temp = new Piece[temp];
            p.shop.level = 1;
            p.shop.upgradePrice = Math.max(0, gd.upgradeBase(modeId, 1));
            p.shop.refreshPrice = gd.refreshPrice(modeId);
            p.shop.freeRefreshCnt = 0;
            p.shop.frozen = false;
            p.shop.slots = new ArrayList<>();
            p.shop.layoutChess = 0;
            p.shop.layoutItem = 0;
            p.shop.refreshSeq = 0;
            p.battle = new BattleInfo();
            p.battle.round = 0;
            p.battle.reported = false;
            s.players.add(p);
        }
        // 2026-12-22：房间 831 选中的自定义队伍（DIY）只“加入 shop 的 character 池”——
        // 按普通棋同规则：tier 5/6 受商店等级限制；份数按 poolCopies[mode][tier]；copy-weighted 随机出店；
        // 不保底、不轮换、不强制上架（rollShop 无需任何 DIY 特判）。
        java.util.List<String> diyPoolAdded = new ArrayList<>();
        for (AutoChessPlayerState p : s.players) {
            if (p.diyChess == null) {
                continue;
            }
            for (String d : p.diyChess) {
                if (s.pool.has(d)) {
                    continue;
                }
                int cap = gd.poolCopies(modeId, d);
                int tier = gd.tierOf(d);
                if (cap > 0) {
                    s.pool.addEntry(d, cap, tier);
                    diyPoolAdded.add(d + "(T" + tier + "x" + cap + ")");
                }
            }
        }
        if (!diyPoolAdded.isEmpty()) {
            com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                    "[autochess][rules] 房间自选编队 DIY 加入 character 池 {}（tier 限额=shopLv；正常随机出店）",
                    diyPoolAdded);
        }
        s.playerCount = s.players.size();
        s.sortPlayers();
        this.state = s;

        JSONObject changes = new JSONObject();
        changes.put("modeId", modeId);
        changes.put("stageId", s.stageId);
        changes.put("bossId", s.bossId);
        changes.put("hiddenBossId", s.hiddenBossId);
        changes.put("seed", s.seed);
        changes.put("lastRound", s.lastRound);
        changes.put("bossRound", s.bossRound);
        changes.put("hiddenRound", s.hiddenRound);
        changes.put("disabledBonds", new JSONArray(new ArrayList<>(s.disabledBonds)));
        changes.put("staticInactiveBonds", new JSONArray(new ArrayList<>(s.staticInactiveBonds)));
        changes.put("bannedChessCount", s.bannedChess.size());
        changes.put("factions", new JSONArray(new ArrayList<>(s.setup.factions)));
        JSONArray ps = new JSONArray();
        for (AutoChessPlayerState p : s.players) {
            JSONObject po = new JSONObject();
            po.put("uid", p.uid);
            po.put("index", p.index);
            po.put("bandId", p.bandId);
            po.put("lp", p.lp);
            po.put("funds", p.funds);
            po.put("shopLevel", p.shop.level);
            po.put("upgradePrice", p.shop.upgradePrice);
            po.put("refreshPrice", p.shop.refreshPrice);
            po.put("diyChess", new JSONArray(new ArrayList<>(p.diyChess)));
            ps.add(po);
        }
        changes.put("players", ps);
        return AutoChessResult.ok("INIT", "对局已初始化", changes);
    }

    private static List<String> strList(JSONArray a) {
        List<String> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.size(); i++) {
                String v = a.getString(i);
                if (v != null) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    /** 便捷初始化：modeId + 玩家（uid, index, nickname, bandId）+ seed；其余由引擎抽。 */
    public AutoChessResult init(String modeId, List<InitPlayer> players, long seed) {
        InitConfig c = new InitConfig();
        c.modeId = modeId;
        c.players = players == null ? new ArrayList<>() : new ArrayList<>(players);
        c.stageSeed = seed;
        return init(c);
    }

    // ── 开局计划：禁用抽取（drawDisabledBonds / bondsExclude） ─────────────────

    /** {@code drawDisabledBonds} 的结果。 */
    public static final class DrawnBonds {
        public List<String> drawn = new ArrayList<>();
        public List<String> staticOff = new ArrayList<>();
        public List<String> banned = new ArrayList<>();
        /** 单人规程：核心盟约分两组（每组 floor(n/2)）；未选前 drawn 只含 addon 抽样。 */
        public List<List<String>> choiceGroups = new ArrayList<>();
    }

    /**
     * 本局禁用盟约抽样（对上游 {@code drawDisabledBonds} 的重写）：
     * 候选 = {@code weight>0 && 非模式静态禁用}；核心/附加分开。规程：单人把核心洗牌分成两组（各 floor(n/2)），
     * 联机从洗牌后的核心取 {@code bans.core} 个置灰；附加取 {@code bans.addon} 个；最后按 {@code bondsExclude} 算被禁干员。
     * RNG 消耗：核心整表洗牌 → 附加洗牌（顺序固定）。
     */
    public static DrawnBonds drawDisabledBonds(AutoChessData gd, String modeId, AutoChessRng rng) {
        DrawnBonds out = new DrawnBonds();
        int[] ban = gd.bans(modeId);
        int nCore = ban[0], nAddon = ban[1];
        Set<String> inactive = gd.inactiveBonds(modeId);
        List<String> staticOff = new ArrayList<>();
        for (String b : gd.bondIds()) {
            if (inactive.contains(b)) {
                staticOff.add(b);
            }
        }
        Collections.sort(staticOff);
        out.staticOff = staticOff;
        List<String> core = new ArrayList<>();
        List<String> addon = new ArrayList<>();
        for (String b : gd.bondIds()) {
            JSONObject rec = gd.bond(b);
            if (rec == null || !(rec.get("weight") instanceof Number) || rec.getDoubleValue("weight") <= 0 || inactive.contains(b)) {
                continue;
            }
            if (rec.getBooleanValue("isCore")) {
                core.add(b);
            } else {
                addon.add(b);
            }
        }
        List<String> drawn = new ArrayList<>();
        if (gd.regulationBondDraw()) {
            int half = core.size() / 2;
            List<String> shuffled = sampleAll(core, rng);
            List<String> coreOff;
            if (gd.isSolo(modeId)) {
                List<List<String>> groups = new ArrayList<>();
                groups.add(new ArrayList<>(shuffled.subList(0, half)));
                groups.add(new ArrayList<>(shuffled.subList(half, Math.min(shuffled.size(), half * 2))));
                out.choiceGroups = groups;
                coreOff = new ArrayList<>();
            } else {
                coreOff = new ArrayList<>(shuffled.subList(0, Math.min(nCore, shuffled.size())));
            }
            drawn.addAll(coreOff);
            drawn.addAll(sampleN(addon, nAddon, rng));
        } else {
            drawn.addAll(sampleN(core, nCore, rng));
            drawn.addAll(sampleN(addon, nAddon, rng));
        }
        Collections.sort(drawn);
        out.drawn = drawn;
        out.banned = bannedChessForBonds(gd, drawn, staticOff);
        return out;
    }

    private static List<String> sampleAll(List<String> arr, AutoChessRng rng) {
        List<String> a = new ArrayList<>(arr);
        rng.shuffle(a);
        return a;
    }

    private static List<String> sampleN(List<String> arr, int n, AutoChessRng rng) {
        List<String> a = new ArrayList<>(arr);
        rng.shuffle(a);
        return new ArrayList<>(a.subList(0, Math.max(0, Math.min(n, a.size()))));
    }

    /** 被禁用的可见基础棋子：{@code bondsExclude(chess, drawn ∪ staticOff)}。 */
    public static List<String> bannedChessForBonds(AutoChessData gd, List<String> drawn, List<String> staticOff) {
        Set<String> off = new HashSet<>();
        if (drawn != null) {
            off.addAll(drawn);
        }
        if (staticOff != null) {
            off.addAll(staticOff);
        }
        List<String> out = new ArrayList<>();
        for (String id : gd.visibleChess()) {
            if (gd.bondsExclude(gd.chess(id), off)) {
                out.add(id);
            }
        }
        return out;
    }

    // ── 回合推进 ─────────────────────────────────────────────────────────────

    /**
     * 单人规程：选择核心禁约选项组（0/1）。仅在开 R1 前（round==0）允许；按选中组 + addon 重建
     * disabledBonds / bannedChess / 棋池。
     */
    public AutoChessResult pickBondGroup(int index) {
        AutoChessMatchState s = state;
        if (s == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未初始化");
        }
        if (s.round != 0) {
            return AutoChessResult.fail(AutoChessResult.WRONG_PHASE, "已开局，不能重新选禁约组");
        }
        if (s.bondChoiceGroups.isEmpty()) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "非单人禁约选项组模式");
        }
        if (index < 0 || index >= s.bondChoiceGroups.size()) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "选项组越界: " + index);
        }
        List<String> chosen = new ArrayList<>(s.bondChoiceGroups.get(index));
        chosen.addAll(s.bondAddonBonds);
        s.bondGroupPicked = index;
        s.disabledBonds = new ArrayList<>(new TreeSet<>(chosen));
        s.bannedChess = bannedChessForBonds(gd, s.disabledBonds, s.staticInactiveBonds);
        s.pool = AutoChessPool.create(gd, s.modeId, s.bannedChess);
        JSONObject ch = new JSONObject(true);
        ch.put("bondGroupPicked", index);
        ch.put("disabledBonds", new JSONArray(new ArrayList<>(s.disabledBonds)));
        ch.put("bannedChess", new JSONArray(new ArrayList<>(s.bannedChess)));
        return AutoChessResult.ok(ch);
    }

    public AutoChessResult startRound() {
        return startRound(-1);
    }

    public AutoChessResult startPrep() {
        return startRound(-1);
    }

    /**
     * 回合开始（{@code startRound(r)}）：
     * <ol>
     *   <li>回合号 +1（{@code expectedRound} 校验：0/负 = 自动；等于当前回合 = 幂等返回；否则 ROUND_MISMATCH）。</li>
     *   <li>每名存活玩家：{@code r>1} 时 {@code upgradePrice-1}；结余清零（保留策略 band_cannot 保留并计息）；
     *       收入 = {@code economy.income[r]}（或 band 的 {@code give_coin_in_round} 替换）＋利息＋pendingFunds。</li>
     *   <li>{@code rollShop(keepFrozen=true)}：保留冻结且未售的槽，其余重 roll；{@code refreshSeq++}；随后全部 unfreeze。</li>
     *   <li>清过期奖励（offers）、重置每回合计数与战斗上报缓存；重算羁绊。</li>
     *   <li>生成回合敌人（{@code roundEnemies}）；Boss 回合初始化共享血池（{@code bloodByMode × 存活人数}）。</li>
     * </ol>
     */
    public AutoChessResult startRound(int expectedRound) {
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (state.ended || AutoChessMatchState.PHASE_RESULT.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.GAME_OVER, "对局已结束");
        }
        if (expectedRound > 0) {
            if (expectedRound == state.round && state.round > 0 && !AutoChessMatchState.PHASE_LOBBY.equals(state.phase)) {
                JSONObject ch = new JSONObject();
                ch.put("alreadyStarted", true);
                ch.put("round", state.round);
                return AutoChessResult.ok("ALREADY_STARTED", "该回合已开始", ch);
            }
            if (expectedRound != state.round + 1) {
                return AutoChessResult.fail(AutoChessResult.ROUND_MISMATCH, "期望回合 " + expectedRound + "，当前 " + state.round);
            }
        }
        int newRound = state.round + 1;
        boolean hiddenNext = state.hiddenRound > 0 && newRound == state.hiddenRound;
        if (newRound > state.lastRound && !hiddenNext) {
            return AutoChessResult.fail(AutoChessResult.ROUND_MISMATCH, "回合越界: " + newRound + "（lastRound=" + state.lastRound + "）");
        }
        state.round = newRound;
        state.phase = AutoChessMatchState.PHASE_PREP;
        state.bossDefeated = false;
        state.bossOvertimeApplied = 0;
        state.roundBossHp = 0;
        state.roundBossHpRemaining = 0;
        state.roundBossId = null;

        JSONObject changes = new JSONObject();
        changes.put("round", newRound);
        JSONArray pChanges = new JSONArray();
        AutoChessRng rng = AutoChessRng.fromState(state.rngShopState);
        for (AutoChessPlayerState p : state.players) {
            if (!p.alive) {
                continue;
            }
            JSONObject pc = new JSONObject();
            pc.put("uid", p.uid);
            pc.put("index", p.index);
            // 每回合计数与状态重置
            p.roundGainedChess = 0;
            p.roundBuys = 0;
            p.roundSells = 0;
            p.roundSpends = 0;
            p.roundRefreshes = 0;
            p.roundArts = 0;
            p.ready = false;
            p.offers.clear();
            // 临时层数（stackTmpCnt）只作用于本场战斗；进入下一休整期清空（规程·序列Ⅰ规则）
            p.tmpLayers.clear();
            // 升级价：r>1 才 −1
            int beforeUpgrade = p.shop.upgradePrice;
            if (newRound > 1) {
                p.shop.upgradePrice = Math.max(0, p.shop.upgradePrice - 1);
            }
            pc.put("upgradePriceBefore", beforeUpgrade);
            pc.put("upgradePrice", p.shop.upgradePrice);
            // 结余：不保留 → 清零；band_cannot → 保留 + 利息
            boolean keeps = gd.keepsFunds(p.bandId);
            int leftover = p.funds;
            int interest = 0;
            if (keeps) {
                int[] carry = gd.coinCarryOverParams(p.bandId);
                if (carry != null && carry[0] > 0) {
                    interest = Math.min(carry[2], (p.funds / carry[0]) * carry[1]);
                }
            } else {
                p.funds = 0;
            }
            pc.put("leftoverLost", keeps ? 0 : leftover);
            pc.put("keptFunds", keeps ? leftover : 0);
            int baseIncome = gd.income(state.modeId, newRound);
            Integer bandOverride = gd.bandGiveCoinInRound(p.bandId, newRound);
            if (bandOverride != null) {
                baseIncome = Math.max(0, bandOverride);
            }
            int pending = Math.max(0, p.pendingFunds) + Math.max(0, p.perRoundIncomeBonus);
            p.pendingFunds = 0;
            int income = Math.max(0, baseIncome + interest) + pending;
            p.funds += income;
            p.fundsGained += income;
            pc.put("baseIncome", baseIncome);
            pc.put("interest", interest);
            pc.put("income", income);
            pc.put("funds", p.funds);
            // 战斗缓存重置（保留 lastHpCost/lastHpLoss 供 f12）
            p.battle = new BattleInfo();
            p.battle.round = newRound;
            p.battle.reported = false;
            // 商店：保留冻结槽重 roll；refreshSeq++
            rollShop(p, true, rng);
            p.shop.frozen = false;
            for (Good g : p.shop.slots) {
                if (g != null) {
                    g.isFrozen = false;
                }
            }
            // 延迟生效装备（博士投影 5_04_a）：回合开始销毁装备并晋升携带者
            processDelayedUpgrades(p);
            // 重算羁绊
            AutoChessBonds.compute(gd, state.modeId, p);
            pc.put("shopLevel", p.shop.level);
            pc.put("refreshSeq", p.shop.refreshSeq);
            pc.put("frozen", false);
            JSONArray goods = new JSONArray();
            for (Good g : p.shop.slots) {
                if (g != null && !g.sold) {
                    goods.add(goodJson(g, false));
                }
            }
            pc.put("goods", goods);
            pChanges.add(pc);
        }
        state.rngShopState = rng.getState();
        changes.put("players", pChanges);

        // 回合敌人 + Boss
        prepareRoundState();
        changes.put("roundIsBoss", state.roundIsBoss);
        changes.put("roundIsHidden", state.roundIsHidden);
        changes.put("roundIsSpPrepare", state.roundIsSpPrepare);
        changes.put("roundEnemyType", state.roundEnemyType);
        changes.put("roundEnemies", roundEnemiesJson(newRound));
        changes.put("roundBossId", state.roundBossId);
        changes.put("roundBossHp", state.roundBossHp);
        changes.put("roundWaveTemplateId", state.roundWaveTemplateId);
        // 2026-12-22：干员特质「进入休整期时」(SERVER_PREP_START) 加层（如 远见+3 / 自身及身前一格 +3）
        try {
            for (AutoChessPlayerState p : state.players) {
                if (p != null && p.alive) {
                    applyGarrisonEvent(p, "SERVER_PREP_START", null);
                }
            }
        } catch (Exception ignore) {
        }
        return AutoChessResult.ok("ROUND_START", "回合 " + newRound + " 开始", changes);
    }

    /** 生成当前回合的敌人组、Boss 血池、SP 标记等（不消耗 RNG：pick 已在 init 预生成）。 */
    private void prepareRoundState() {
        int r = state.round;
        JSONObject rc = gd.roundCfg(state.modeId, r);
        state.roundIsBoss = rc != null && rc.getBooleanValue("isBoss");
        state.roundIsHidden = rc != null && rc.getBooleanValue("isHidden");
        state.roundIsSpPrepare = rc != null && rc.getBooleanValue("isSpPrepare");
        state.roundEnemies = AutoChessWaves.roundEnemies(gd, state.modeId, state.setup, r);
        int type = 1;
        if (r >= 0 && r < state.setup.picks.size() && state.setup.picks.get(r) != null) {
            type = AutoChessData.enemyTypeId(state.setup.picks.get(r).type);
        }
        state.roundEnemyType = type;
        state.roundWaveTemplateId = AutoChessWaves.waveTemplateId(gd, state.modeId, state.setup, r);
        if (state.roundIsBoss) {
            state.roundBossId = state.roundIsHidden ? state.hiddenBossId : state.bossId;
            if (state.roundBossId != null && !state.roundBossId.isEmpty() && gd.boss(state.roundBossId) != null) {
                int alive = state.aliveCount();
                if (alive < 1) {
                    alive = 1;
                }
                state.roundBossHp = gd.bossPoolHp(state.modeId, state.roundBossId, alive);
            } else {
                state.roundBossHp = 0;
            }
            state.roundBossHpRemaining = state.roundBossHp;
        }
        if (state.roundIsHidden) {
            state.hiddenReached = true;
        }
    }

    // ── 商店循环 ─────────────────────────────────────────────────────────────

    /** 重 roll 商店（保留冻结语义：keepFrozen=true 时冻结且未售槽原位保留）。内部使用传入 rng；refreshSeq++。 */
    private void rollShop(AutoChessPlayerState p, boolean keepFrozen, AutoChessRng rng) {
        int[] ss = gd.shopSlots(state.modeId, p.shop.level);
        int nChess = ss[0], nItem = ss[1];
        List<Good> old = p.shop.slots;
        int layoutChess = p.shop.layoutChess;
        int layoutItem = p.shop.layoutItem;
        if (layoutChess == 0 && layoutItem == 0 && !old.isEmpty()) {
            layoutChess = old.size();
        }
        List<Good> out = new ArrayList<>();
        // 房间 831 的自定义队伍（DIY）已加入共享棋池：这里与普通棋完全同规则——
        // 按 pool.roll(rng, shop.level) 随机出店（tier > shopLv 不会被抽到），不保底、不轮换、无特判。
        for (int i = 0; i < nChess; i++) {
            Good kept = null;
            if (keepFrozen && i < layoutChess && i < old.size()) {
                Good s = old.get(i);
                if (s != null && "chess".equals(s.kind) && !s.sold && s.isFrozen) {
                    kept = new Good(i, "chess", s.id, s.basePrice, false);
                    kept.price = s.price > 0 ? s.price : s.basePrice;
                }
            }
            if (kept != null) {
                out.add(kept);
            } else {
                String id = state.pool.roll(rng, p.shop.level, null, null);
                out.add(id == null ? null : new Good(i, "chess", id, gd.chessPrice(state.modeId, id), false));
            }
        }
        for (int i = 0; i < nItem; i++) {
            Good kept = null;
            if (keepFrozen && i < layoutItem) {
                int oi = layoutChess + i;
                if (oi < old.size()) {
                    Good s = old.get(oi);
                    if (s != null && "item".equals(s.kind) && !s.sold && s.isFrozen) {
                        kept = new Good(nChess + i, "item", s.id, s.basePrice, false);
                        kept.price = s.price > 0 ? s.price : s.basePrice;
                    }
                }
            }
            if (kept != null) {
                out.add(kept);
            } else {
                String id = rollItemSlot(p, rng);
                out.add(id == null ? null : new Good(nChess + i, "item", id, gd.itemPrice(state.modeId, id), false));
            }
        }
        p.shop.slots = out;
        p.shop.layoutChess = nChess;
        p.shop.layoutItem = nItem;
        for (Good g : out) {
            if (g != null) {
                g.isFrozen = p.shop.frozen;
                g.price = g.basePrice;
            }
        }
        p.shop.refreshSeq = (p.shop.refreshSeq + 1) & 0xFF;
        p.shop.specialRefresh = false;
    }

    /** 道具位 roll：按棋池剩余份数的 tier 占比选 tier，再在可买商店道具里均匀抽（可回落）。 */
    private String rollItemSlot(AutoChessPlayerState p, AutoChessRng rng) {
        int maxTier = p.shop.level;
        Map<Integer, Double> shares = state.pool.tierShares(maxTier);
        List<Integer> tiers = new ArrayList<>(shares.keySet()); // LinkedHashMap，已按 tier 升序（TreeMap 来源）
        Collections.sort(tiers);
        int tier;
        if (!tiers.isEmpty()) {
            double r = rng.next();
            Integer picked = null;
            for (int t : tiers) {
                r -= shares.get(t);
                if (r < 0) {
                    picked = t;
                    break;
                }
            }
            tier = picked != null ? picked : tiers.get(tiers.size() - 1);
        } else {
            tier = 1 + (int) Math.floor(rng.next() * Math.max(1, maxTier));
        }
        for (int t = tier; t >= 1; t--) {
            String id = pickShopItem(rng, t);
            if (id != null) {
                return id;
            }
        }
        for (int t = tier + 1; t <= 6; t++) {
            String id = pickShopItem(rng, t);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    private String pickShopItem(AutoChessRng rng, int tier) {
        List<String> list = new ArrayList<>();
        for (String id : gd.shopItemsOfTier(tier)) {
            if (itemPoolCanGain(id)) {
                list.add(id);
            }
        }
        if (list.isEmpty()) {
            return null;
        }
        // SharedItemPool.pick（无权重）：均匀抽；一次 rng.next()
        int total = list.size();
        double r = rng.next() * total;
        for (String id : list) {
            r -= 1;
            if (r < 0) {
                return id;
            }
        }
        return list.get(list.size() - 1);
    }

    /** 升级时开出新等级的空槽位（不抽卡；已展示商品原位保留，道具段后移；新槽为空）。 */
    private void openLevelSlots(AutoChessPlayerState p) {
        int[] ss = gd.shopSlots(state.modeId, p.shop.level);
        int nChess = ss[0], nItem = ss[1];
        int layoutChess = p.shop.layoutChess;
        int layoutItem = p.shop.layoutItem;
        if (nChess <= layoutChess && nItem <= layoutItem) {
            return;
        }
        List<Good> old = p.shop.slots;
        List<Good> chess = new ArrayList<>();
        for (int i = 0; i < layoutChess; i++) {
            chess.add(i < old.size() ? old.get(i) : null);
        }
        List<Good> items = new ArrayList<>();
        for (int i = 0; i < layoutItem; i++) {
            int oi = layoutChess + i;
            items.add(oi < old.size() ? old.get(oi) : null);
        }
        while (chess.size() < nChess) {
            chess.add(null);
        }
        while (items.size() < nItem) {
            items.add(null);
        }
        List<Good> out = new ArrayList<>(chess);
        out.addAll(items);
        for (int i = 0; i < out.size(); i++) {
            Good g = out.get(i);
            if (g != null) {
                g.slotId = i;
            }
        }
        p.shop.slots = out;
        p.shop.layoutChess = nChess;
        p.shop.layoutItem = nItem;
    }

    /** 手动刷新（315）：优先消耗免费次数，否则扣 refreshPrice；手动刷新取消冻结并重 roll 全部槽；refreshSeq++。 */
    /**
     * 2026-12-21 真机（盟约层数不叠 / 卫戍推荐信）：休整期结束（进入战斗前）结算 {@code prep_end_act_bond} 道具：
     * 「卫戍推荐信」等装备在干员身上时，对**该干员所属且当前已激活**的每个盟约 +count 层永久层数（stackPersistCnt）。
     * 官服由服务端战斗/休整结算产生永久层；本服此前只处理 339/341 客户端上报（本局客户端一次都没上报），
     * 导致 1_04 随身身份牌以外的层数全为 0。这里补齐该道具的 prep_end 结算，并由 startBattle 调用（每回合一次）。
     *
     * @return 每条 {@code {uid, bondId, add}}，无变化时为空数组
     */
    public JSONArray applyPrepEndItemEffects() {
        JSONArray out = new JSONArray();
        if (state == null || state.players == null) {
            return out;
        }
        boolean changed = false;
        for (AutoChessPlayerState p : state.players) {
            if (p == null || !p.alive) {
                continue;
            }
            AutoChessBonds.compute(gd, state.modeId, p);
            for (Piece holder : p.allChess()) {
                if (holder == null || holder.items == null || holder.items.isEmpty()) {
                    continue;
                }
                for (Piece it : holder.items) {
                    if (it == null || it.id == null) {
                        continue;
                    }
                    JSONObject rec = gd.item(it.id);
                    if (rec == null) {
                        continue;
                    }
                    JSONArray buffs = rec.getJSONArray("buffs");
                    if (buffs == null) {
                        continue;
                    }
                    for (int bi = 0; bi < buffs.size(); bi++) {
                        JSONObject buf = buffs.getJSONObject(bi);
                        if (buf == null || !"prep_end_act_bond".equals(buf.getString("key"))) {
                            continue;
                        }
                        int n = 0;
                        JSONObject bb = buf.getJSONObject("bb");
                        if (bb != null && bb.get("count") instanceof Number) {
                            n = bb.getIntValue("count");
                        }
                        if (n <= 0) {
                            JSONObject pm = rec.getJSONObject("params");
                            if (pm != null && pm.get("count") instanceof Number) {
                                n = pm.getIntValue("count");
                            }
                        }
                        if (n <= 0) {
                            n = 1;
                        }
                        for (String bid : AutoChessBonds.pieceBonds(gd, holder)) {
                            boolean active = false;
                            if (p.bonds != null) {
                                for (AutoChessPlayerState.BondView bv : p.bonds) {
                                    if (bv != null && bid.equals(bv.bondId) && bv.isActive) {
                                        active = true;
                                        break;
                                    }
                                }
                            }
                            if (!active) {
                                continue;
                            }
                            p.layers.merge(bid, n, Integer::sum);
                            JSONObject row = new JSONObject();
                            row.put("uid", p.uid);
                            row.put("bondId", bid);
                            row.put("add", n);
                            row.put("source", it.id);
                            row.put("holder", holder.id);
                            out.add(row);
                            changed = true;
                        }
                    }
                }
            }
        }
        if (changed) {
            for (AutoChessPlayerState p : state.players) {
                if (p != null) {
                    recompute(p);
                }
            }
        }
        return out;
    }

    /**
     * 2026-12-22 真机（盟约层数永远 0 / 不涨，除非有道具）：休整期结束（进战斗前）服务端结算的层数来源。
     * <ul>
     *   <li>策略(band) 被动 {@code prep_finish_char_bond_add_layer}（band_takecare 华法琳·重点监护 等）：
     *       场上每个不同等阶随机 1 名干员 → 其所属已激活盟约 +layer（数值按 skills 链的
     *       {@code band_skill_load_by_shop_lv} 调度中心等级升级 1 / 2 / 3）；</li>
     *   <li>盟约效果 {@code bond_activated_add_layer}（bondeffect_deput 助力）：休整期结束时
     *       当前所有已激活盟约 +2；在场 ≥3 名不同【助力】干员改 +4。</li>
     * </ul>
     * 与 {@link #applyPrepEndItemEffects()} 一样由 startBattle 在推 kind4/6 之前调用一次。
     *
     * @return 每条 {@code {uid, bondId, add, source}}；无变化为空数组
     */
    public JSONArray applyPrepEndLayerEffects() {
        JSONArray out = new JSONArray();
        if (state == null || state.players == null) {
            return out;
        }
        boolean changed = false;
        for (AutoChessPlayerState p : state.players) {
            if (p == null || !p.alive) {
                continue;
            }
            AutoChessBonds.compute(gd, state.modeId, p);
            java.util.List<String> activeIds = new ArrayList<>();
            if (p.bonds != null) {
                for (BondView bv : p.bonds) {
                    if (bv != null && bv.isActive) {
                        activeIds.add(bv.bondId);
                    }
                }
            }
            // ── 1) 策略被动 prep_finish_char_bond_add_layer ──
            JSONObject band = gd.band(p.bandId);
            int bandLayer = bandPrepFinishLayer(band, p.shop.level);
            if (bandLayer > 0 && !activeIds.isEmpty()) {
                Map<Integer, List<Piece>> byTier = new LinkedHashMap<>();
                for (Piece pc : p.board.values()) {
                    if (pc == null || !pc.isChess()) {
                        continue;
                    }
                    String base = gd.baseIdOf(pc.id);
                    JSONObject cdef = gd.chess(base);
                    int tier = cdef == null ? 1 : Math.max(1, cdef.getIntValue("tier"));
                    byTier.computeIfAbsent(tier, k -> new ArrayList<>()).add(pc);
                }
                java.util.Random rnd = new java.util.Random(0x9E3779B97F4A7C15L
                        ^ (long) (p.uid == null ? 0 : p.uid.hashCode()) * 31L
                        ^ (long) state.round * 1000003L);
                for (Map.Entry<Integer, List<Piece>> en : byTier.entrySet()) {
                    List<Piece> list = en.getValue();
                    if (list == null || list.isEmpty()) {
                        continue;
                    }
                    Piece pick = list.get(rnd.nextInt(list.size()));
                    for (String bid : AutoChessBonds.pieceBonds(gd, pick)) {
                        if (bid == null || !activeIds.contains(bid)) {
                            continue;
                        }
                        p.layers.merge(bid, bandLayer, Integer::sum);
                        JSONObject row = new JSONObject();
                        row.put("uid", p.uid);
                        row.put("bondId", bid);
                        row.put("add", bandLayer);
                        row.put("source", "band:" + p.bandId + ":tier" + en.getKey());
                        out.add(row);
                        changed = true;
                    }
                }
            }
            // ── 2) 盟约效果 bond_activated_add_layer（bondeffect_deput 助力） ──
            if (p.bonds != null) {
                for (BondView bv : new ArrayList<>(p.bonds)) {
                    if (bv == null || !bv.isActive) {
                        continue;
                    }
                    JSONObject bd = gd.bond(bv.bondId);
                    String eid = bd == null ? null : bd.getString("effectId");
                    JSONObject eff = gd.effect(eid);
                    JSONArray buffs = eff == null ? null : eff.getJSONArray("buffs");
                    if (buffs == null) {
                        continue;
                    }
                    for (int bi = 0; bi < buffs.size(); bi++) {
                        JSONObject buf = buffs.getJSONObject(bi);
                        if (buf == null || !"bond_activated_add_layer".equals(buf.getString("key"))) {
                            continue;
                        }
                        JSONObject bb = buf.getJSONObject("bb");
                        JSONObject bbStr = buf.getJSONObject("bbStr");
                        if (bb == null) {
                            continue;
                        }
                        String target = bbStr == null ? null : bbStr.getString("bond");
                        if (target != null && !target.equals(bv.bondId)) {
                            continue;               // 只由该盟约自身激活触发（bbStr.bond == 本盟约）
                        }
                        int amt = bb.getIntValue("layer");
                        int need = bb.getIntValue("count");
                        if (need > 0 && bv.charCnt >= need && bb.getIntValue("more_layer") > 0) {
                            amt = bb.getIntValue("more_layer");
                        }
                        if (amt <= 0) {
                            continue;
                        }
                        for (String aid : activeIds) {
                            p.layers.merge(aid, amt, Integer::sum);
                            JSONObject row = new JSONObject();
                            row.put("uid", p.uid);
                            row.put("bondId", aid);
                            row.put("add", amt);
                            row.put("source", "bond_activated_add_layer:" + bv.bondId + ":" + bv.charCnt);
                            out.add(row);
                            changed = true;
                        }
                    }
                }
            }
        }
        if (changed) {
            for (AutoChessPlayerState p : state.players) {
                if (p != null) {
                    recompute(p);
                }
            }
        }
        return out;
    }

    /**
     * 策略 band 的「休整期结束给盟约加层」数值（0 = 该策略没有该被动）。
     * 取 {@code band.buffs} 里 prep_finish_char_bond_add_layer 的 bb.layer 作基础，再按 {@code band.skills}
     * 解锁链（skills[i-1].unlockType=band_skill_load_by_shop_lv + unlockParam[0] = 升级所需调度中心等级）
     * 取当前 shopLv 能达到的最高档效果（effectId → effects[..].buffs 的 bb.layer，如 1/2/3）。
     */
    private int bandPrepFinishLayer(JSONObject band, int shopLv) {
        if (band == null) {
            return 0;
        }
        int layer = 0;
        JSONArray buffs = band.getJSONArray("buffs");
        if (buffs != null) {
            for (int i = 0; i < buffs.size(); i++) {
                JSONObject b = buffs.getJSONObject(i);
                if (b != null && "prep_finish_char_bond_add_layer".equals(b.getString("key"))) {
                    JSONObject bb = b.getJSONObject("bb");
                    layer = bb == null ? 0 : bb.getIntValue("layer");
                    break;
                }
            }
        }
        JSONArray skills = band.getJSONArray("skills");
        if (skills != null && !skills.isEmpty()) {
            int idx = 0;
            for (int i = 1; i < skills.size(); i++) {
                JSONObject prev = skills.getJSONObject(i - 1);
                if (prev == null) {
                    break;
                }
                String ut = prev.getString("unlockType");
                if (!"band_skill_load_by_shop_lv".equals(ut)) {
                    break;
                }
                JSONArray up = prev.getJSONArray("unlockParam");
                int need = -1;
                try {
                    if (up != null && !up.isEmpty()) {
                        need = Integer.parseInt(String.valueOf(up.get(0)));
                    }
                } catch (Exception ignore) {
                }
                if (need > 0 && shopLv >= need) {
                    idx = i;
                } else {
                    break;
                }
            }
            JSONObject cur = skills.getJSONObject(idx);
            String eid = cur == null ? null : cur.getString("effectId");
            JSONObject eff = gd.effect(eid);
            JSONArray eb = eff == null ? null : eff.getJSONArray("buffs");
            if (eb != null) {
                for (int i = 0; i < eb.size(); i++) {
                    JSONObject b = eb.getJSONObject(i);
                    if (b != null && "prep_finish_char_bond_add_layer".equals(b.getString("key"))) {
                        JSONObject bb = b.getJSONObject("bb");
                        if (bb != null && bb.getIntValue("layer") > 0) {
                            layer = bb.getIntValue("layer");
                        }
                        break;
                    }
                }
            }
        }
        return Math.max(0, layer);
    }

    /**
     * 2026-12-22：SP 机变（331，战术决策 buff_select_*）的全局增益结算。
     * 目前接 {@code global_special_choice_bond_addlayer}（allybuff_select_2_1..2_11：指定盟约层数 +count；
     * 描述「若存在其他队友则他们也获得」→ 全体存活玩家一起加）。其它 allybuff_*（发装备/加钱/刷新等）仍 P1。
     */
    public AutoChessResult applySpecialChoiceBuff(String uid, String effectId) {
        AutoChessPlayerState chooser = state == null ? null : state.player(uid);
        if (chooser == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "未知玩家: " + uid);
        }
        JSONObject eff = gd.effect(effectId);
        if (eff == null) {
            return AutoChessResult.fail(AutoChessResult.SPECIAL_NOT_AVAILABLE, "未知机变效果: " + effectId);
        }
        JSONArray buffs = eff.getJSONArray("buffs");
        JSONArray applied = new JSONArray();
        boolean changed = false;
        if (buffs != null) {
            for (int i = 0; i < buffs.size(); i++) {
                JSONObject b = buffs.getJSONObject(i);
                if (b == null || !"global_special_choice_bond_addlayer".equals(b.getString("key"))) {
                    continue;
                }
                JSONObject bb = b.getJSONObject("bb");
                JSONObject bbStr = b.getJSONObject("bbStr");
                int cnt = bb == null ? 0 : bb.getIntValue("count");
                String bl = bbStr == null ? null : bbStr.getString("bond_list");
                if (cnt <= 0 || bl == null || bl.isEmpty()) {
                    continue;
                }
                for (String bid : bl.split(",")) {
                    String bondId = bid.trim();
                    if (bondId.isEmpty() || gd.bond(bondId) == null) {
                        continue;
                    }
                    for (AutoChessPlayerState p : state.players) {
                        if (p == null || !p.alive) {
                            continue;
                        }
                        p.layers.merge(bondId, cnt, Integer::sum);
                        JSONObject row = new JSONObject();
                        row.put("uid", p.uid);
                        row.put("bondId", bondId);
                        row.put("add", cnt);
                        row.put("source", effectId);
                        applied.add(row);
                        changed = true;
                    }
                }
            }
        }
        if (changed) {
            for (AutoChessPlayerState p : state.players) {
                if (p != null) {
                    recompute(p);
                }
            }
        }
        JSONObject ch = new JSONObject();
        ch.put("uid", uid);
        ch.put("effectId", effectId);
        ch.put("applied", applied);
        if (!changed) {
            ch.put("note", "该机变效果非加层类型（服务端 P1 未实现全局效果）");
        }
        return changed
                ? AutoChessResult.ok("SP_BUFF_APPLIED", "机变全局增益 +" + applied.size() + " 条层数", ch)
                : AutoChessResult.ok("SP_CHOICE_RECORDED", "已记录机变选择（该效果 P1）", ch);
    }

    // ─────────────── 干员特质（garrisons.json）事件 → 加层 ───────────────
    // 2026-12-22：官服「普通打也会叠层」的公式来自干员特质（garrisons.json）：
    //   eventType  = 触发时机：SERVER_GAIN 获得时 / SERVER_PREP_START 进入休整期 / SERVER_PREP_FIN 休整期结束 /
    //                SERVER_BATTLE_FIN 战斗结束 / SERVER_REFRESH_SHOP 刷新 / SERVER_CHESS_SOLD 售出 /
    //                IN_BATTLE 战斗内（客户端 339 上报）
    //   effectType = 加层方式（SERVER_ADD_BOND / SERVER_ADD_BOND_METHOD / SERVER_ADD_BOND_CHESS_ALL /
    //                SERVER_ADD_BOND_POSITION / SERVER_ADD_ACTIVATED_BOND_BY_ALIVE_CHAR /
    //                SERVER_GAIN_BOND_LAYER_BY_REFRESH_CNT / SERVER_ADD_BOND_ACTIVATED_MOST_LAYER /
    //                SERVER_ADD_REFRESH_CNT_MULTIPLIER_BOND_LAYER / SERVER_ADD_BOND_BOARD_EQUIP_CHAR /
    //                SERVER_ADD_BOND_ROUND_COIN_COST / SERVER_ADD_BOND_IN_HAND /
    //                SERVER_ADD_BOND_POSITION_COUNT_SELL_PRICE / SERVER_ADD_BOND_BOARD_SELL_PRICE /
    //                SERVER_ADD_BOND_UPGRADE_LAYER / SERVER_CONVERT_TEMP_BOND[_BY_BOND_CHAR]）
    //   bb / bbStr = 参数（count / multi / max / layer / bond 列表 / add_method / dir / conditionkey…）
    // 目前只结算「加层类」；发装备/加钱/刷新/招募等其它 SERVER_* 效果仍是 P1。

    /** 全房结算某个特质事件（SERVER_PREP_FIN / SERVER_BATTLE_FIN 等）。返回触发行。 */
    public JSONArray applyGarrisonEvent(String eventType) {
        JSONArray out = new JSONArray();
        if (state == null || state.players == null || eventType == null) {
            return out;
        }
        for (AutoChessPlayerState p : state.players) {
            if (p == null || !p.alive) {
                continue;
            }
            JSONArray rows = applyGarrisonEvent(p, eventType, null);
            for (int i = 0; i < rows.size(); i++) {
                out.add(rows.getJSONArray(i));
            }
        }
        return out;
    }

    /** 对单个玩家结算某特质事件；onlyOwner != null 时只触发该干员自己的特质（获得时）。 */
    public JSONArray applyGarrisonEvent(AutoChessPlayerState p, String eventType, Piece onlyOwner) {
        JSONArray out = new JSONArray();
        if (p == null || !p.alive || eventType == null) {
            return out;
        }
        AutoChessBonds.compute(gd, state.modeId, p);
        List<Piece> cands = new ArrayList<>();
        if (onlyOwner != null) {
            cands.add(onlyOwner);
        } else {
            for (Piece pc : p.board.values()) {
                if (pc != null && pc.isChess()) {
                    cands.add(pc);
                }
            }
            for (Piece pc : p.hand) {
                if (pc != null && pc.isChess()) {
                    cands.add(pc);
                }
            }
            for (Piece pc : p.temp) {
                if (pc != null && pc.isChess()) {
                    cands.add(pc);
                }
            }
            for (Piece pc : p.stash) {
                if (pc != null && pc.isChess()) {
                    cands.add(pc);
                }
            }
        }
        boolean changed = false;
        for (Piece owner : cands) {
            if (owner == null) {
                continue;
            }
            boolean onBoard = false;
            for (Piece pc : p.board.values()) {
                if (pc == owner) {
                    onBoard = true;
                    break;
                }
            }
            for (String gid : garrisonIdsOf(owner)) {
                JSONObject g = gd.garrison(gid);
                if (g == null || !eventType.equals(g.getString("eventType"))) {
                    continue;
                }
                JSONObject bb = g.getJSONObject("bb");
                JSONObject bbStr = g.getJSONObject("bbStr");
                String cond = bbStr == null ? null : bbStr.getString("conditionkey");
                if ("character_target_inboard".equals(cond) && !onBoard) {
                    continue;           // 该特质需要干员在场上
                }
                String eff = g.getString("effectType");
                if (eff == null) {
                    continue;
                }
                String src = "garrison:" + gid;
                // 描述里写「已激活的【…】」的才要求该盟约当前已激活；写「【…】层数+2」的（如 <获得时>）不看激活
                String gdesc = g.getString("desc");
                boolean needActive = gdesc != null && gdesc.contains("已激活");
                int count = bb == null ? 0 : bb.getIntValue("count");
                if ("SERVER_ADD_BOND".equals(eff)) {
                    for (String bid : bondListOf(bbStr)) {
                        if (!needActive || isBondActive(p, bid)) {
                            addGarrisonLayers(p, out, bid, Math.max(0, count), src);
                            changed = true;
                        }
                    }
                } else if ("SERVER_ADD_BOND_CHESS_ALL".equals(eff)) {
                    // 自身所属盟约 +count（无需激活）
                    for (String bid : AutoChessBonds.pieceBonds(gd, owner)) {
                        addGarrisonLayers(p, out, bid, Math.max(0, count), src);
                        changed = true;
                    }
                } else if ("SERVER_ADD_BOND_METHOD".equals(eff)) {
                    int multi = bb == null ? 1 : bb.getIntValue("multi");
                    String method = bbStr == null ? null : bbStr.getString("add_method");
                    int amt = 0;
                    if ("shoplv".equals(method)) {
                        amt = multi * Math.max(1, p.shop.level);
                    } else if ("round_gain_char".equals(method)) {
                        amt = multi * Math.max(0, p.roundGainedChess);
                    } else if ("hand_count".equals(method)) {
                        amt = multi * countHandChess(p);
                    } else if ("same_row".equals(method)) {
                        amt = multi * countSameRow(p, owner);
                    } else if ("same_bond_diff_lv".equals(method)) {
                        amt = multi * countSameBondDiffTier(p, owner);
                    }
                    int maxB = bb == null ? 0 : bb.getIntValue("max");
                    if (maxB > 0) {
                        amt = Math.min(amt, maxB);
                    }
                    if (amt > 0) {
                        for (String bid : bondListOf(bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":" + method);
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_POSITION".equals(eff)) {
                    // 自身 + 身前一格干员 的已激活盟约 +count
                    int amt = Math.max(0, count);
                    for (Piece t : new Piece[]{owner, frontPieceOf(p, owner)}) {
                        if (t == null) {
                            continue;
                        }
                        for (String bid : AutoChessBonds.pieceBonds(gd, t)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + (t == owner ? ":self" : ":front"));
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_ACTIVATED_BOND_BY_ALIVE_CHAR".equals(eff)) {
                    // 存活我方干员数：优先用 371 SelfBattleInfoUp 最近一次的 hpRatio>0 计数，没有则回落场上干员数
                    int alive = p.battleAliveCount >= 0 ? p.battleAliveCount : countBoardChess(p);
                    int amt = Math.max(0, count) * alive;
                    int maxB = bb == null ? 0 : bb.getIntValue("max_count");
                    if (maxB > 0) {
                        amt = Math.min(amt, maxB);
                    }
                    if (amt > 0) {
                        for (String bid : garrisonBondTargets(p, owner, bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":alive" + alive);
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_GAIN_BOND_LAYER_BY_REFRESH_CNT".equals(eff)) {
                    int need = bb == null ? 1 : Math.max(1, bb.getIntValue("refresh_cnt"));
                    if (p.roundRefreshes == need) {
                        int amt = bb == null ? 0 : bb.getIntValue("layer");
                        for (String bid : bondListOf(bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src);
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_ACTIVATED_MOST_LAYER".equals(eff)) {
                    String best = null;
                    int bestLayers = -1;
                    if (p.bonds != null) {
                        for (BondView bv : p.bonds) {
                            if (bv == null || !bv.isActive) {
                                continue;
                            }
                            int ly = p.layers.getOrDefault(bv.bondId, 0);
                            if (ly > bestLayers) {
                                bestLayers = ly;
                                best = bv.bondId;
                            }
                        }
                    }
                    if (best != null && count > 0) {
                        addGarrisonLayers(p, out, best, count, src + ":most");
                        changed = true;
                    }
                } else if ("SERVER_ADD_REFRESH_CNT_MULTIPLIER_BOND_LAYER".equals(eff)) {
                    int mult = bb == null ? 0 : bb.getIntValue("multiplier");
                    int maxL = bb == null ? 0 : bb.getIntValue("max_layer");
                    int amt = mult * p.roundRefreshes;
                    if (maxL > 0) {
                        amt = Math.min(amt, maxL);
                    }
                    if (amt > 0) {
                        for (String bid : bondListOf(bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":refresh" + p.roundRefreshes);
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_BOARD_EQUIP_CHAR".equals(eff)) {
                    int equipped = 0;
                    for (Piece pc : p.board.values()) {
                        if (pc != null && pc.isChess() && pc.items != null && !pc.items.isEmpty()) {
                            equipped++;
                        }
                    }
                    int amt = Math.max(0, count) * equipped;
                    if (amt > 0) {
                        for (String bid : bondListOf(bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":equip" + equipped);
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_ROUND_COIN_COST".equals(eff)) {
                    int layer = bb == null ? 0 : bb.getIntValue("layer");
                    int per = bb == null ? 1 : Math.max(1, bb.getIntValue("count"));
                    int maxL = bb == null ? 0 : bb.getIntValue("max");
                    int amt = (p.roundSpends / per) * layer;
                    if (maxL > 0) {
                        amt = Math.min(amt, maxL);
                    }
                    if (amt > 0) {
                        for (String bid : bondListOf(bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":spend" + p.roundSpends);
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_IN_HAND".equals(eff)) {
                    int amt = Math.max(0, count);
                    for (Piece pc : p.hand) {
                        if (pc == null || !pc.isChess()) {
                            continue;
                        }
                        for (String bid : AutoChessBonds.pieceBonds(gd, pc)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":hand");
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_POSITION_COUNT_SELL_PRICE".equals(eff)) {
                    int multi = bb == null ? 1 : bb.getIntValue("multi");
                    for (Piece t : new Piece[]{owner, frontPieceOf(p, owner)}) {
                        if (t == null) {
                            continue;
                        }
                        int price = sellPriceOf(p, t) * multi;
                        if (price <= 0) {
                            continue;
                        }
                        for (String bid : AutoChessBonds.pieceBonds(gd, t)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, price, src + ":sellprice");
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_BOARD_SELL_PRICE".equals(eff)) {
                    int multi = bb == null ? 1 : bb.getIntValue("multi");
                    int maxL = bb == null ? 0 : bb.getIntValue("max");
                    int sum = 0;
                    for (Piece pc : p.board.values()) {
                        if (pc != null && pc.isChess()) {
                            sum += sellPriceOf(p, pc);
                        }
                    }
                    int amt = sum * multi;
                    if (maxL > 0) {
                        amt = Math.min(amt, maxL);
                    }
                    if (amt > 0) {
                        for (String bid : bondListOf(bbStr)) {
                            if (!needActive || isBondActive(p, bid)) {
                                addGarrisonLayers(p, out, bid, amt, src + ":boardsellprice");
                                changed = true;
                            }
                        }
                    }
                } else if ("SERVER_ADD_BOND_UPGRADE_LAYER".equals(eff)) {
                    // <获得时>【谢拉格】层数+{1,2,3…}（每次触发后升级，至多 +max_count+count）
                    String key = "gup:" + gid + ":" + owner.instId;
                    int used = p.garrisonCounters.getOrDefault(key, 0);
                    int base = Math.max(0, count);
                    int delta = bb == null ? 0 : bb.getIntValue("delta_count");
                    int maxc = bb == null ? 0 : bb.getIntValue("max_count");
                    int amt = base;
                    if (delta > 0) {
                        amt = base + delta * Math.min(used, Math.max(0, maxc));
                    }
                    p.garrisonCounters.put(key, used + 1);
                    if (amt > 0) {
                        for (String bid : bondListOf(bbStr)) {
                            addGarrisonLayers(p, out, bid, amt, src + ":upgrade" + used);
                            changed = true;
                        }
                    }
                } else if ("SERVER_CONVERT_TEMP_BOND".equals(eff)
                        || "SERVER_CONVERT_TEMP_BOND_BY_BOND_CHAR".equals(eff)) {
                    String bid = bbStr == null ? null : bbStr.getString("bond");
                    if (bid == null || bid.isEmpty()) {
                        continue;
                    }
                    int amt = bb == null ? 0 : bb.getIntValue("count");
                    if ("SERVER_CONVERT_TEMP_BOND_BY_BOND_CHAR".equals(eff)) {
                        int chCnt = 0;
                        for (Piece pc : p.board.values()) {
                            if (pc != null && pc.isChess()
                                    && AutoChessBonds.pieceBonds(gd, pc).contains(bid)) {
                                chCnt++;
                            }
                        }
                        amt *= chCnt;
                    }
                    int tmpHave = p.tmpLayers.getOrDefault(bid, 0);
                    int convert = Math.min(tmpHave, Math.max(0, amt));
                    if (convert > 0) {
                        int left = tmpHave - convert;
                        if (left > 0) {
                            p.tmpLayers.put(bid, left);
                        } else {
                            p.tmpLayers.remove(bid);
                        }
                        addGarrisonLayers(p, out, bid, convert, src + ":convert");
                        changed = true;
                    }
                }
            }
        }
        if (changed) {
            recompute(p);
        }
        if ("SERVER_BATTLE_FIN".equals(eventType)) {
            p.battleAliveCount = -1;
        }
        return out;
    }

    private List<String> garrisonIdsOf(Piece piece) {
        List<String> out = new ArrayList<>();
        if (piece == null || piece.id == null) {
            return out;
        }
        JSONObject rec = gd.chess(gd.baseIdOf(piece.id));
        if (rec == null) {
            rec = gd.chess(piece.id);
        }
        JSONArray ids = rec == null ? null : rec.getJSONArray("garrisonIds");
        if (ids != null) {
            for (int i = 0; i < ids.size(); i++) {
                String gid = ids.getString(i);
                if (gid != null && !gid.isEmpty()) {
                    out.add(gid);
                }
            }
        }
        return out;
    }

    /** 特质的目标盟约列表；bbStr.bond == "SELF" 时 = 持有者自身所属盟约。 */
    private List<String> garrisonBondTargets(AutoChessPlayerState p, Piece owner, JSONObject bbStr) {
        if (bbStr != null && "SELF".equals(bbStr.getString("bond"))) {
            List<String> own = new ArrayList<>();
            for (String b : AutoChessBonds.pieceBonds(gd, owner)) {
                if (!own.contains(b)) {
                    own.add(b);
                }
            }
            return own;
        }
        return bondListOf(bbStr);
    }

    private static List<String> bondListOf(JSONObject bbStr) {
        List<String> out = new ArrayList<>();
        if (bbStr == null) {
            return out;
        }
        String bl = bbStr.getString("bond");
        if (bl != null) {
            for (String b : bl.split(",")) {
                String x = b.trim();
                if (!x.isEmpty()) {
                    out.add(x);
                }
            }
        }
        return out;
    }

    private boolean isBondActive(AutoChessPlayerState p, String bondId) {
        if (bondId == null || p == null || p.bonds == null) {
            return false;
        }
        for (BondView bv : p.bonds) {
            if (bv != null && bondId.equals(bv.bondId)) {
                return bv.isActive;
            }
        }
        return false;
    }

    private void addGarrisonLayers(AutoChessPlayerState p, JSONArray out, String bondId, int add, String source) {
        if (bondId == null || add <= 0) {
            return;
        }
        p.layers.merge(bondId, add, Integer::sum);
        JSONObject row = new JSONObject();
        row.put("uid", p.uid);
        row.put("bondId", bondId);
        row.put("add", add);
        row.put("source", source);
        out.add(row);
    }

    private int sellPriceOf(AutoChessPlayerState p, Piece piece) {
        if (piece == null) {
            return 0;
        }
        if (piece.soldPrice >= 0) {
            return piece.soldPrice;
        }
        try {
            return gd.sellPrice(state.modeId, gd.baseIdOf(piece.id));
        } catch (Exception e) {
            return 0;
        }
    }

    private int countBoardChess(AutoChessPlayerState p) {
        int n = 0;
        for (Piece pc : p.board.values()) {
            if (pc != null && pc.isChess()) {
                n++;
            }
        }
        return n;
    }

    private int countHandChess(AutoChessPlayerState p) {
        int n = 0;
        for (Piece pc : p.hand) {
            if (pc != null && pc.isChess()) {
                n++;
            }
        }
        return n;
    }

    private int countSameRow(AutoChessPlayerState p, Piece owner) {
        if (owner == null) {
            return 0;
        }
        int row = Integer.MIN_VALUE;
        for (Map.Entry<String, Piece> en : p.board.entrySet()) {
            if (en.getValue() == owner) {
                try {
                    int[] rc = AutoChessPositions.parseTileKey(en.getKey());
                    row = rc[0];
                } catch (Exception ignore) {
                }
                break;
            }
        }
        if (row == Integer.MIN_VALUE) {
            return 0;
        }
        int n = 0;
        for (Map.Entry<String, Piece> en : p.board.entrySet()) {
            if (en.getValue() != null && en.getValue().isChess()) {
                try {
                    int[] rc = AutoChessPositions.parseTileKey(en.getKey());
                    if (rc[0] == row) {
                        n++;
                    }
                } catch (Exception ignore) {
                }
            }
        }
        return n;
    }

    /** 与 owner 有相同盟约、但等阶不同的其他干员数（add_method=same_bond_diff_lv）。 */
    private int countSameBondDiffTier(AutoChessPlayerState p, Piece owner) {
        if (owner == null) {
            return 0;
        }
        List<String> mine = AutoChessBonds.pieceBonds(gd, owner);
        JSONObject myDef = gd.chess(gd.baseIdOf(owner.id));
        int myTier = myDef == null ? 0 : myDef.getIntValue("tier");
        int n = 0;
        for (Piece pc : p.board.values()) {
            if (pc == null || !pc.isChess() || pc == owner) {
                continue;
            }
            JSONObject def = gd.chess(gd.baseIdOf(pc.id));
            int tier = def == null ? 0 : def.getIntValue("tier");
            if (tier == myTier) {
                continue;
            }
            for (String b : AutoChessBonds.pieceBonds(gd, pc)) {
                if (mine.contains(b)) {
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    /** 身前一格（按 owner.dir）的干员；没有/不是干员返回 null。 */
    private Piece frontPieceOf(AutoChessPlayerState p, Piece owner) {
        if (p == null || owner == null) {
            return null;
        }
        for (Map.Entry<String, Piece> en : p.board.entrySet()) {
            if (en.getValue() != owner) {
                continue;
            }
            int[] rc;
            try {
                rc = AutoChessPositions.parseTileKey(en.getKey());
            } catch (Exception e) {
                return null;
            }
            int dir = AutoChessPositions.normDir(owner.dir);
            int r = rc[0];
            int c = rc[1];
            if (dir == AutoChessPositions.DIR_UP) {
                r -= 1;
            } else if (dir == AutoChessPositions.DIR_RIGHT) {
                c += 1;
            } else if (dir == AutoChessPositions.DIR_DOWN) {
                r += 1;
            } else if (dir == AutoChessPositions.DIR_LEFT) {
                c -= 1;
            }
            Piece front = p.board.get(AutoChessPositions.tileKey(r, c));
            return front != null && front.isChess() ? front : null;
        }
        return null;
    }

    public AutoChessResult refresh(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        boolean free = p.shop.freeRefreshCnt > 0;
        int price = free ? 0 : gd.refreshPrice(state.modeId);
        if (!free && p.funds < price) {
            return AutoChessResult.fail(AutoChessResult.NO_FUNDS, "资金不足: 需要 " + price + "，现有 " + p.funds);
        }
        if (free) {
            p.shop.freeRefreshCnt--;
        } else {
            spend(p, price);
        }
        p.shop.frozen = false; // 手动刷新取消冻结（失败的刷新不会走到这里）
        AutoChessRng rng = AutoChessRng.fromState(state.rngShopState);
        rollShop(p, false, rng);
        state.rngShopState = rng.getState();
        p.refreshes++;
        p.roundRefreshes++;
        // 2026-12-22：干员特质「刷新时」(SERVER_REFRESH_SHOP) 加层（如本回合首次刷新，莱塔尼亚/叙拉古 +3）
        try {
            applyGarrisonEvent(p, "SERVER_REFRESH_SHOP", null);
        } catch (Exception ignore) {
        }
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("free", free);
        ch.put("price", price);
        ch.put("funds", p.funds);
        ch.put("refreshSeq", p.shop.refreshSeq);
        ch.put("frozen", false);
        ch.put("goods", goodsJson(p, false));
        return AutoChessResult.ok("REFRESH", free ? "免费刷新" : "刷新商店", ch);
    }

    /** 冻结（319）：{@code isFrozen} 作用于整店全部未售槽（官方 scope=allUnsoldSlots）；slotId 仅回显用。 */
    public AutoChessResult freeze(String uid, int slotId, boolean isFrozen) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        p.shop.frozen = isFrozen;
        for (Good s : p.shop.slots) {
            if (s != null && !s.sold) {
                s.isFrozen = isFrozen;
            }
        }
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("slotId", slotId);
        ch.put("isFrozen", isFrozen);
        ch.put("shopFrozen", p.shop.frozen);
        return AutoChessResult.ok("FREEZE", isFrozen ? "冻结商店" : "取消冻结", ch);
    }

    /** 切换冻结（无参版；319 载荷异常/缺省时的兜底）。 */
    public AutoChessResult freezeToggle(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        return freeze(uid, 0, p == null ? true : !p.shop.frozen);
    }

    /** 升级商店（321）：扣 upgradePrice → level+1（≤6）→ 重置下一级价 → 开新空槽；refreshSeq 不变。 */
    public AutoChessResult upgrade(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        int maxLevel = gd.maxShopLevel(state.modeId);
        if (p.shop.level >= maxLevel) {
            return AutoChessResult.fail(AutoChessResult.MAX_LEVEL, "商店已满级 " + maxLevel);
        }
        int price = Math.max(0, p.shop.upgradePrice);
        if (p.funds < price) {
            return AutoChessResult.fail(AutoChessResult.NO_FUNDS, "资金不足: 升级需要 " + price + "，现有 " + p.funds);
        }
        spend(p, price);
        int oldLevel = p.shop.level;
        p.shop.level = oldLevel + 1;
        int nextBase = gd.upgradeBase(state.modeId, p.shop.level);
        p.shop.upgradePrice = nextBase < 0 ? 0 : nextBase;
        openLevelSlots(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("oldLevel", oldLevel);
        ch.put("level", p.shop.level);
        ch.put("price", price);
        ch.put("funds", p.funds);
        ch.put("upgradePrice", p.shop.upgradePrice);
        ch.put("refreshSeq", p.shop.refreshSeq);
        ch.put("layoutChess", p.shop.layoutChess);
        ch.put("layoutItem", p.shop.layoutItem);
        ch.put("goods", goodsJson(p, false));
        return AutoChessResult.ok("UPGRADE", "商店升至 " + p.shop.level + " 级", ch);
    }

    /**
     * 购买（317，{@code ShopBuyChessUp}）：{@code slotId} = 槽位下标（0 起，= 302 goods.slotId）；
     * {@code isSpecial=true} 时在待选奖励（offers）里按 slotId 选（晋升奖励/特殊商品，COMB 商店）。
     * 校验：槽位/已售/资金/手牌空间（满手牌拒绝，含会立即合成的购买）→ 扣钱 → 标记已售 → 入包/合成 → 重算羁绊。
     */
    public AutoChessResult buy(String uid, int slotId, boolean isSpecial) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        if (isSpecial) {
            return pickReward(uid, slotId);
        }
        if (slotId < 0 || slotId >= p.shop.slots.size()) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "slotId 越界: " + slotId);
        }
        Good slot = p.shop.slots.get(slotId);
        if (slot == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "空槽位 " + slotId);
        }
        if (slot.sold) {
            return AutoChessResult.fail(AutoChessResult.SOLD_OUT, "该槽已售出");
        }
        int price = slot.price > 0 ? slot.price : slot.basePrice;
        if (p.funds < price) {
            return AutoChessResult.fail(AutoChessResult.NO_FUNDS, "资金不足: 需要 " + price + "，现有 " + p.funds);
        }
        String kind = slot.kind;
        JSONObject rec = "chess".equals(kind) ? gd.chess(slot.id) : gd.item(slot.id);
        if (rec == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "未知商品 " + slot.id);
        }
        if ("chess".equals(kind) && isChessBanned(slot.id)) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "该干员本局被禁用: " + slot.id);
        }
        boolean equipHand = gd.equipHand();
        if (p.handSlot(kind, equipHand) < 0) {
            return AutoChessResult.fail(AutoChessResult.HAND_FULL, "手牌/装备区已满");
        }
        // 先扣钱/标记，再入包（入包逻辑只做已校验的池占用，不会失败）
        spend(p, price);
        slot.sold = true;
        Piece owned;
        JSONObject acquired = new JSONObject();
        if ("chess".equals(kind)) {
            owned = acquireChess(p, slot.id, "buy", true);
            if (owned == null) {
                // 理论上不会发生（已校验）；回滚
                p.funds += price;
                slot.sold = false;
                return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "获得失败");
            }
            acquired.put("kind", "chess");
            acquired.put("instId", owned.instId);
            acquired.put("chessId", owned.id);
            acquired.put("elite", gd.isGolden(owned.id));
        } else {
            owned = acquireItem(p, slot.id, "buy", true);
            if (owned == null) {
                p.funds += price;
                slot.sold = false;
                return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "获得失败");
            }
            acquired.put("kind", "item");
            acquired.put("instId", owned.instId);
            acquired.put("itemId", owned.id);
        }
        p.buys++;
        p.roundBuys++;
        recompute(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("slotId", slotId);
        ch.put("kind", kind);
        ch.put("id", slot.id);
        ch.put("price", price);
        ch.put("funds", p.funds);
        ch.put("acquired", acquired);
        ch.put("refreshSeq", p.shop.refreshSeq);
        ch.put("goods", goodsJson(p, false));
        ch.put("offers", offersJson(p));
        ch.put("bonds", bondsJson(p, true));
        return AutoChessResult.ok("BUY", "购买 " + slot.id, ch);
    }

    /** 选取待选奖励（晋升 3 选 1 / 道具补给等；317 isSpecial / pickChoice）。 */
    public AutoChessResult pickReward(String uid, int idx) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        if (p.offers.isEmpty()) {
            return AutoChessResult.fail(AutoChessResult.SPECIAL_NOT_AVAILABLE, "没有待选奖励");
        }
        Offer offer = p.offers.get(0);
        if (idx < 0 || idx >= offer.slots.size()) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "奖励槽位越界: " + idx);
        }
        OfferSlot slot = offer.slots.get(idx);
        if (slot == null || slot.sold) {
            return AutoChessResult.fail(AutoChessResult.SOLD_OUT, "奖励已选");
        }
        boolean equipHand = gd.equipHand();
        if (p.handSlot(slot.kind, equipHand) < 0) {
            return AutoChessResult.fail(AutoChessResult.HAND_FULL, "手牌/装备区已满");
        }
        int price = Math.max(0, slot.price);
        if (price > p.funds) {
            return AutoChessResult.fail(AutoChessResult.NO_FUNDS, "资金不足");
        }
        if ("chess".equals(slot.kind) && isChessBanned(slot.id)) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "该干员本局被禁用: " + slot.id);
        }
        slot.sold = true;
        boolean multi = offer.picks > 1;
        if (multi) {
            offer.taken++;
            if (offer.taken >= offer.picks || offer.slots.stream().allMatch(s -> s.sold)) {
                p.offers.remove(0);
            }
        } else {
            p.offers.remove(0);
        }
        if (price > 0) {
            spend(p, price);
        }
        Piece owned;
        if ("item".equals(slot.kind)) {
            owned = acquireItem(p, slot.id, "reward", true);
        } else {
            owned = acquireChess(p, slot.id, "reward", true);
        }
        recompute(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("index", idx);
        ch.put("kind", slot.kind);
        ch.put("id", slot.id);
        ch.put("price", price);
        ch.put("funds", p.funds);
        if (owned != null) {
            ch.put("instId", owned.instId);
            ch.put("ownedId", owned.id);
        }
        ch.put("offers", offersJson(p));
        ch.put("goods", goodsJson(p, false));
        ch.put("bonds", bondsJson(p, true));
        return AutoChessResult.ok("REWARD", "选取奖励 " + slot.id, ch);
    }

    /** 卖出/销毁（325）：干员 → 按卖价退款并归还池份；道具 → 销毁（不退款，已装备的不可销毁）；已装备物品随干员退回。 */
    public AutoChessResult sell(String uid, int instId) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        Loc loc = p.find(instId);
        if (loc == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "未找到实例 " + instId);
        }
        Piece piece = loc.piece;
        if ("item".equals(piece.kind)) {
            if ("equipped".equals(loc.area)) {
                return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "已装备的道具不可销毁");
            }
            p.detach(loc);
            releaseItemStock(piece);
            recompute(p);
            JSONObject ch = new JSONObject();
            ch.put("uid", p.uid);
            ch.put("instId", instId);
            ch.put("kind", "item");
            ch.put("destroyed", true);
            ch.put("refund", 0);
            ch.put("bonds", bondsJson(p, true));
            return AutoChessResult.ok("DESTROY", "销毁道具 " + piece.id, ch);
        }
        if (!"chess".equals(piece.kind)) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "该类型不可出售");
        }
        p.detach(loc);
        // 装备退回手牌/装备区（溢出进暂存）
        List<Piece> items = new ArrayList<>(piece.items);
        piece.items.clear();
        for (Piece it : items) {
            p.stow(gd, it, true);
        }
        int released = returnCopies(p, piece);
        int gain = piece.soldPrice >= 0 ? piece.soldPrice : gd.sellPrice(state.modeId, piece.id);
        gain = Math.max(0, gain);
        p.funds += gain;
        p.fundsGained += gain;
        p.sells++;
        p.roundSells++;
        checkItemMerges(p);
        recompute(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("instId", instId);
        ch.put("kind", "chess");
        ch.put("chessId", piece.id);
        ch.put("baseChessId", gd.baseIdOf(piece.id));
        ch.put("refund", gain);
        ch.put("releasedCopies", released);
        ch.put("funds", p.funds);
        ch.put("bonds", bondsJson(p, true));
        return AutoChessResult.ok("SELL", "出售 " + piece.id, ch);
    }

    /** 按位置卖/销毁：棋盘 position（(row<<16)|col）或手牌/装备槽（≤0）。 */
    public AutoChessResult sellAt(String uid, int position, int chessType) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (p == null) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_PLAYER, uid);
        }
        int instId = p.instIdAt(position, chessType, gd.equipHand());
        if (instId == 0) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "该位置没有单位: " + position);
        }
        return sell(uid, instId);
    }

    /**
     * 327 条目归并：过滤 TOKEN(3)（召唤物；本引擎不建模），同 instId 的 CHAR(0)/EQUIP(1/2) 按实体 kind 选匹配项。
     * 用于修复带召唤物干员 327 同时报 CHAR+TOKEN 同 instId 被 `duplicate instId` 拒绝的问题。
     */
    private static List<PosUnit> dedupePositionUnits(AutoChessPlayerState p, List<PosUnit> raw) {
        java.util.LinkedHashMap<Integer, PosUnit> best = new java.util.LinkedHashMap<>();
        if (raw == null) {
            return new ArrayList<>();
        }
        for (PosUnit u : raw) {
            if (u == null || u.chessType == 3) {
                continue;
            }
            Loc loc = p == null ? null : p.find(u.instId);
            int want = u.chessType;
            if (loc != null && loc.piece != null) {
                if ("chess".equals(loc.piece.kind)) {
                    want = 0;
                } else if ("item".equals(loc.piece.kind)) {
                    want = (u.chessType == 2) ? 2 : 1;
                }
            }
            PosUnit old = best.get(u.instId);
            if (old == null) {
                best.put(u.instId, u);
            } else if (old.chessType != want && u.chessType == want) {
                best.put(u.instId, u);
            }
        }
        return new ArrayList<>(best.values());
    }

    /**
     * 布阵 / 换位（327，{@code ChangePositionUp}）：按 327 的 PosUnit 列表批量更新位置。
     * 语义：列表内的单位移动到指定位置（棋盘格 / 手牌槽），未列出的单位保持原位。
     * 校验：instId 归属、棋盘格在己方半场（普通回合按 stages 部署图校验位类；Boss 回合只校验范围）、
     * 目标格/槽不与未列出的单位冲突、上阵干员数 ≤ maxDeploymentCnt（8 + 道具/效果）、手牌槽不越界。
     * 装备/道具只能放非正位置（手牌/装备/暂存区）；棋子可上阵或回手牌。重算羁绊。
     */
    public AutoChessResult movePositions(String uid, List<PosUnit> units) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        if (units == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "positions 为空");
        }
        String err = AutoChessPositions.validatePosUnits(units);
        if (err != null) {
            return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, err);
        }
        // 2026-12-22：真机「有些干员放不上去」——带召唤物（TOKEN, chessType=3）的干员，客户端 327 会在同一
        // instId 上同时报 CHAR(0) 新站位 + TOKEN(3) 位置（如 h0）；旧逻辑 duplicate instId 直接拒绝。
        // 规则引擎不建模 TOKEN → 过滤 TOKEN，并按实体 kind 合并同 instId 的 CHAR/EQUIP 条目（用匹配项）。
        units = dedupePositionUnits(p, units);
        boolean equipHand = gd.equipHand();
        int bench = p.hand.length;
        int tempSize = p.temp.length;
        int deployCap = p.maxDeployCap(gd.deployCap(state.modeId));
        Map<Integer, PosUnit> byInst = new HashMap<>();
        for (PosUnit u : units) {
            byInst.put(u.instId, u);
        }
        Map<String, String> deployMap = null;
        if (!state.roundIsBoss) {
            // 2026-12-19 真机：客户端棋盘坐标 = 关卡原始行列（bossLeft/bossRight 区），不是 normal 的 9..12 行
            deployMap = AutoChessPositions.buildDeployMapRaw(gd.stage(state.stageId));
        }
        // 1) 校验归属与目标合法性（不改状态）
        for (PosUnit u : units) {
            Loc loc = p.find(u.instId);
            if (loc == null) {
                return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "未知实例 " + u.instId);
            }
            if ("equipped".equals(loc.area)) {
                // 2026-12-19 真机：官方 327 会继续上报已装备道具的 position（046：inst 169 pos=0 t=1），不拒绝；
                // 2026-12-20：已穿戴道具不再占装备放置区槽位（只在 equipChess/equipInstIds），position 忽略（见下方应用循环）。
                if ("item".equals(loc.piece.kind) && u.position <= 0) {
                    continue;
                }
                return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "未知/已装备实例 " + u.instId);
            }
            Piece piece = loc.piece;
            if (u.position > 0) {
                if (!"chess".equals(piece.kind)) {
                    return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "道具不能上阵: " + piece.id);
                }
                int r = AutoChessPositions.rowOf(u.position);
                int c = AutoChessPositions.colOf(u.position);
                if (!AutoChessPositions.inField(r, c)) {
                    return AutoChessResult.fail(AutoChessResult.BAD_TILE, "位置越界 (" + r + "," + c + ")");
                }
                if (deployMap != null) {
                    String cls = AutoChessPositions.positionClass(gd.chess(piece.id));
                    if (!AutoChessPositions.canPlace(deployMap, cls, r, c)) {
                        return AutoChessResult.fail(AutoChessResult.BAD_TILE, "(" + r + "," + c + ") 不可部署（" + piece.id + " / " + cls + "）");
                    }
                }
                // 目标格必须为空，或占用者也在本次移动列表中
                Piece occ = p.board.get(AutoChessPositions.tileKey(r, c));
                if (occ != null && occ.instId != piece.instId && !byInst.containsKey(occ.instId)) {
                    return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "目标格 (" + r + "," + c + ") 已被占用");
                }
            } else {
                int slot = AutoChessPositions.handIndex(u.position);
                if ("chess".equals(piece.kind)) {
                    if (slot < 0 || slot >= bench) {
                        return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "手牌槽越界: " + slot);
                    }
                    Piece occ = p.hand[slot];
                    if (occ != null && occ.instId != piece.instId && !byInst.containsKey(occ.instId)) {
                        return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "手牌槽 " + slot + " 已被占用");
                    }
                } else {
                    // 道具：规程 → 装备行 temp[0..4]；真机 327 编码 position=0..-4 且与 temp 下标反向
                    // （0=temp[4] 最右，-4=temp[0]）；兼容旧 -10..-14（=temp[0..4]）。否则手牌 0..9 / 暂存 10..14。
                    int tslot;
                    if (equipHand && slot >= bench && slot < bench + tempSize) {
                        tslot = slot - bench;            // -10..-14 旧兼容 → temp 0..4
                    } else if (equipHand && slot >= 0 && slot < tempSize) {
                        tslot = tempSize - 1 - slot;     // 0..-4 真机 → temp 4..0
                    } else {
                        tslot = slot;
                    }
                    int limit = equipHand ? tempSize : bench + tempSize;
                    if (tslot < 0 || tslot >= limit) {
                        return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "装备/道具槽越界: " + slot);
                    }
                    // 2026-12-19：装备行位置以 Piece.equipPos 为准（与 Prep.positions 一致），不再拿 temp 下标当占位，
                    // 否则「已装备道具在 -4 + 新道具在 temp[0]」时 temp 下标与显示位置错位，会误判槽位占用/互相覆盖。
                    if (itemPositionTaken(p, piece, u.position, byInst)) {
                        return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "槽位 " + slot + " 已被占用");
                    }
                }
            }
        }
        // 2) 最终上阵数校验（2026-12-21 真机修正：旧实现把「从棋盘 A 格挪到空 B 格」重复计两次，
        //    8 人上阵只是换个站位就报「上阵数 11/13 超过上限 8」→ 327 被拒；客户端先按请求乐观摆位，
        //    随后收到的 306 仍是旧站位 → 表现为「普通战斗有些干员放不上去 / boss 战改站位后刷新商店又弹回旧站位」。）
        //    精确口径：未在本次移动列表里的旧棋盘干员（留在原格）+ 本次移动列表里最终 position>0 的干员。
        int finalDeploy = 0;
        for (Map.Entry<String, Piece> e : p.board.entrySet()) {
            Piece occ = e.getValue();
            if (occ == null || !"chess".equals(occ.kind)) {
                continue;
            }
            if (!byInst.containsKey(occ.instId)) {
                finalDeploy++;                 // 未移动的在场干员
            }
        }
        for (PosUnit u : units) {
            if (u.position <= 0) {
                continue;
            }
            Loc ul = p.find(u.instId);
            if (ul != null && "chess".equals(ul.piece.kind)) {
                finalDeploy++;                 // 本次移动后仍在场上的干员（换格/上台/交换都只算一次）
            }
        }
        if (finalDeploy > deployCap) {
            return AutoChessResult.fail(AutoChessResult.BOARD_FULL, "上阵数 " + finalDeploy + " 超过上限 " + deployCap);
        }
        // 3) 应用：先全部定位（必须在任何 detach 之前！），再统一摘下，最后放置。
        // 2026-12-20 真机：327 可能把已穿戴道具排在其持有干员**前面**（官方 046 例：item pos=0 在 chars 前）；
        // 旧实现边找边 detach：先摘掉干员（board/hand 移除）后，再 find 该干员身上的已穿戴道具 → 找不到 → "未知实例"。
        Map<Integer, Loc> locs = new HashMap<>();
        for (PosUnit u : units) {
            Loc loc = p.find(u.instId);
            if (loc == null) {
                return AutoChessResult.fail(AutoChessResult.INVALID_POSITION, "未知实例 " + u.instId);
            }
            locs.put(u.instId, loc);
        }
        for (PosUnit u : units) {
            Loc loc = locs.get(u.instId);
            if (loc != null && !"equipped".equals(loc.area)) {
                p.detach(loc);
            }
        }
        for (PosUnit u : units) {
            Loc uloc = locs.get(u.instId);
            if (uloc == null) {
                continue;
            }
            Piece piece = uloc.piece;
            if ("equipped".equals(uloc.area)) {
                // 2026-12-20 真机（官方 046 f7：已穿戴道具不在 positions，只在 equipChess/charChess.equipInstIds）：
                // 官方 327/328 仍会报已穿戴道具的 pos（如 inst 169 pos=0），但装备放置区位置只有**未穿戴**道具占；
                // 这里忽略已穿戴道具的 position（equipPos 保持 MIN），不占 0..-4 槽、不与新道具撞位。
                continue;
            }
            if (u.position > 0) {
                int r = AutoChessPositions.rowOf(u.position);
                int c = AutoChessPositions.colOf(u.position);
                piece.dir = AutoChessPositions.normDir(u.direction);
                p.board.put(AutoChessPositions.tileKey(r, c), piece);
            } else {
                int slot = AutoChessPositions.handIndex(u.position);
                piece.dir = AutoChessPositions.normDir(u.direction);
                if ("chess".equals(piece.kind)) {
                    p.hand[slot] = piece;
                } else if ("item".equals(piece.kind) && equipHand) {
                    // 2026-12-19：道具位置权威 = equipPos；temp 仅作容器（取任意空位，不按 position 强制映射），
                    // 避免与已装备/其他道具的 temp 下标冲突。
                    piece.equipPos = u.position;
                    int free = AutoChessPositions.freeSlot(p.temp);
                    if (free >= 0) {
                        p.temp[free] = piece;
                    } else {
                        p.stash.add(piece);
                    }
                } else if (equipHand) {
                    int tslot;
                    if (slot >= bench && slot < bench + tempSize) {
                        tslot = slot - bench;
                    } else if (slot >= 0 && slot < tempSize) {
                        tslot = tempSize - 1 - slot;
                    } else {
                        tslot = slot;
                    }
                    p.temp[tslot] = piece;
                } else if (slot < bench) {
                    p.hand[slot] = piece;
                } else {
                    p.temp[slot - bench] = piece;
                }
            }
        }
        recompute(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("moved", units.size());
        ch.put("deployCount", p.deployCount());
        ch.put("deployCap", deployCap);
        ch.put("positions", positionsJson(p));
        ch.put("bonds", bondsJson(p, true));
        return AutoChessResult.ok("MOVE", "更新位置 " + units.size() + " 个单位", ch);
    }

    /** 道具装备行有效位置：优先 Piece.equipPos；否则按所在 temp 下标推导（0..-4）。 */
    private int effectiveItemPos(AutoChessPlayerState p, Piece it, int tempIdx) {
        if (it.equipPos != Integer.MIN_VALUE) {
            return it.equipPos;
        }
        if (tempIdx >= 0) {
            return tempIdx - (p.temp.length - 1);
        }
        return 0;
    }

    /** 装备行位置上是否已有「本次未移动」的其他道具（按 equipPos，而非 temp 下标）。 */
    private boolean itemPositionTaken(AutoChessPlayerState p, Piece self, int position,
                                      Map<Integer, PosUnit> byInst) {
        for (int i = 0; i < p.temp.length; i++) {
            Piece o = p.temp[i];
            if (o != null && "item".equals(o.kind) && o != self
                    && !byInst.containsKey(o.instId) && effectiveItemPos(p, o, i) == position) {
                return true;
            }
        }
        for (int i = 0; i < p.hand.length; i++) {
            Piece o = p.hand[i];
            if (o != null && "item".equals(o.kind) && o != self
                    && !byInst.containsKey(o.instId) && effectiveItemPos(p, o, -1) == position) {
                return true;
            }
        }
        for (Piece chr : p.temp) {
            if (chr == null || chr.items == null) {
                continue;
            }
            for (Piece it : chr.items) {
                if (it != self && !byInst.containsKey(it.instId)
                        && (it.equipPos != Integer.MIN_VALUE && it.equipPos == position)) {
                    return true;
                }
            }
        }
        for (Piece chr : p.hand) {
            if (chr == null || chr.items == null) {
                continue;
            }
            for (Piece it : chr.items) {
                if (it != self && !byInst.containsKey(it.instId)
                        && (it.equipPos != Integer.MIN_VALUE && it.equipPos == position)) {
                    return true;
                }
            }
        }
        for (Piece chr : p.board.values()) {
            if (chr == null || chr.items == null) {
                continue;
            }
            for (Piece it : chr.items) {
                if (it != self && !byInst.containsKey(it.instId)
                        && (it.equipPos != Integer.MIN_VALUE && it.equipPos == position)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 单个单位移动的便捷入口（内部转 {@link #movePositions}）。 */
    public AutoChessResult move(String uid, int instId, int position, int direction) {
        List<PosUnit> l = new ArrayList<>();
        l.add(new PosUnit(instId, position, direction, 0));
        return movePositions(uid, l);
    }

    /**
     * 装备（323，{@code UseEquipUp}）MVP：把背包里的道具装到干员身上（每棋 {@code equipSlotNum} 或 2 槽）；
     * 满槽时替换 {@code replaceUid}（否则最早装备的）；被替换的销毁（不退款）。
     * <b>P1 未做</b>：装备效果/消耗型道具/变形同构体/属性重算。
     */
    public AutoChessResult equip(String uid, int itemUid, int targetUid, int replaceUid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        Loc iloc = p.find(itemUid);
        if (iloc == null || !"item".equals(iloc.piece.kind)
                || !("hand".equals(iloc.area) || "temp".equals(iloc.area)
                || "stash".equals(iloc.area) || "equipped".equals(iloc.area))) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "道具不在背包/装备区: " + itemUid);
        }
        JSONObject irec = gd.item(iloc.piece.id);
        if (irec == null || !"EQUIP".equals(irec.getString("itemType"))) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "不是装备: " + iloc.piece.id);
        }
        Loc tloc = p.find(targetUid);
        if (tloc == null || !"chess".equals(tloc.piece.kind) || "equipped".equals(tloc.area)) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "目标不是在场/手牌干员: " + targetUid);
        }
        Piece item = iloc.piece;
        Piece target = tloc.piece;
        // 2026-12-19 真机（官方 046：item 169 先从 char 165 装备，后 323 charInst=688 equipInst=169 转移）：
        // 已装备道具可以再拖到另一名干员/同一干员；同一目标幂等成功；换目标 = 从旧持有者摘下再装。
        if ("equipped".equals(iloc.area) && iloc.holder == target) {
            JSONObject ch = new JSONObject();
            ch.put("uid", p.uid);
            ch.put("itemUid", itemUid);
            ch.put("targetUid", targetUid);
            ch.put("itemId", item.id);
            ch.put("targetChessId", target.id);
            ch.put("equipCount", target.items.size());
            ch.put("destroyed", new JSONArray());
            return AutoChessResult.ok("EQUIP", "已装备 " + item.id + " → " + target.id, ch);
        }
        final int replaceCheck = replaceUid;
        if (replaceUid > 0 && target.items.stream().noneMatch(x -> x.instId == replaceCheck)) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "replaceUid 不是目标已装备的道具");
        }
        String kind = irec.getString("kind");
        JSONArray buffsArr = irec.getJSONArray("buffs");
        String buffKey = buffsArr != null && buffsArr.size() > 0 ? buffsArr.getJSONObject(0).getString("key") : "";
        boolean consume = kind != null && kind.startsWith("consume_on_equip");
        // 2026-12-20 真机（一部分 item 无法装备）：consume_on_equip 系列不能直接 NOT_IMPLEMENTED 拒绝！
        // 除「博士投影 a」延迟生效（装备保留到回合开始）外，其余装备时销毁并结算效果（资金/盟约层/商店/晋升等）。
        if (consume && !"equip_round_start_upgrade_char".equals(buffKey)) {
            p.detach(iloc);
            releaseItemStock(item);
            p.itemsEquipped++;
            JSONObject eff = applyConsumeItem(p, item, target, irec, buffKey);
            recompute(p);
            JSONObject ch = new JSONObject();
            ch.put("uid", p.uid);
            ch.put("itemUid", itemUid);
            ch.put("targetUid", targetUid);
            ch.put("itemId", item.id);
            ch.put("targetChessId", target.id);
            ch.put("consumed", true);
            ch.put("effect", eff);
            ch.put("funds", p.funds);
            ch.put("equipCount", target.items.size());
            JSONArray ds = new JSONArray();
            ds.add(item.id);
            ch.put("destroyed", ds);
            ch.put("bonds", bondsJson(p, true));
            return AutoChessResult.ok("EQUIP", "装备（消耗）" + item.id + " → " + target.id, ch);
        }
        int cap = gd.equipSlots(target.id);
        List<Piece> destroyed = new ArrayList<>();
        while (target.items.size() >= cap) {
            int idx = -1;
            if (replaceUid > 0) {
                for (int i = 0; i < target.items.size(); i++) {
                    if (target.items.get(i).instId == replaceUid) {
                        idx = i;
                        break;
                    }
                }
            }
            if (idx < 0) {
                idx = 0;
            }
            Piece old = target.items.remove(idx);
            releaseItemStock(old);
            destroyed.add(old);
            replaceUid = 0;
        }
        // 2026-12-20 真机修正（对照官方 046 f7：已穿戴道具不在 positions，只在 equipChess + charChess.equipInstIds）：
        // 装备后道具离开装备放置区（不再占 0..-4 槽位、不让新道具撞位）；equipPos 置 MIN 表示"已穿戴无行位置"。
        // 旧实现保留/写入 equipPos 并让 adapter 把已穿戴道具也写进 positions → 客户端装备后仍显示在装备放置区。
        item.equipPos = Integer.MIN_VALUE;
        p.detach(iloc);
        target.items.add(item);
        p.itemsEquipped++;
        if (consume) {
            // 博士投影 a：装备先挂在干员身上，下回合开始时销毁并晋升（见 startRound → processDelayedUpgrades）
            p.delayedUpgrades.add(new int[]{item.instId, target.instId});
        }
        checkItemMerges(p);
        recompute(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("itemUid", itemUid);
        ch.put("targetUid", targetUid);
        ch.put("itemId", item.id);
        ch.put("targetChessId", target.id);
        ch.put("equipCount", target.items.size());
        JSONArray ds = new JSONArray();
        for (Piece d : destroyed) {
            ds.add(d.id);
        }
        ch.put("destroyed", ds);
        return AutoChessResult.ok("EQUIP", "装备 " + item.id + " → " + target.id, ch);
    }

    // ── 消耗型装备（consume_on_equip）效果（2026-12-20 真机：装备即销毁并结算，不再 NOT_IMPLEMENTED） ──

    private String firstBondOf(String chessId) {
        if (chessId == null) {
            return null;
        }
        JSONObject c = gd.chess(chessId);
        JSONArray bs = c == null ? null : c.getJSONArray("bonds");
        return bs != null && bs.size() > 0 ? bs.getString(0) : null;
    }

    private void shuffleList(List<String> l, AutoChessRng rng) {
        for (int i = l.size() - 1; i > 0; i--) {
            int j = (int) Math.floor(rng.next() * (i + 1));
            String t = l.get(i);
            l.set(i, l.get(j));
            l.set(j, t);
        }
    }

    /** 从可见干员里随机挑一个满足条件的（按 id 升序后随机）。 */
    private String pickChar(AutoChessRng rng, java.util.function.Predicate<String> pred, List<String> exclude) {
        List<String> c = new ArrayList<>();
        for (String id : gd.visibleChess()) {
            if (!gd.isPlayableChess(id)) {
                continue;                       // 道具/机变随机不抽无模型干员（否则客户端建手牌 dummy NRE 卡死）
            }
            if (isChessBanned(id) || (exclude != null && exclude.contains(id))) {
                continue;
            }
            if (pred.test(id)) {
                c.add(id);
            }
        }
        if (c.isEmpty()) {
            return null;
        }
        return c.get((int) Math.floor(rng.next() * c.size()));
    }

    private String pickBondChar(AutoChessRng rng, String bond, int maxTier, List<String> exclude) {
        if (bond == null) {
            return null;
        }
        return pickChar(rng, id -> bond.equals(firstBondOf(id)) && gd.tierOf(id) <= Math.max(1, maxTier), exclude);
    }

    private String pickCharOfTier(AutoChessRng rng, int tier, List<String> exclude) {
        for (int t = Math.max(1, tier); t >= 1; t--) {
            final int tt = t;
            String id = pickChar(rng, cid -> gd.tierOf(cid) == tt, exclude);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    private List<String> pickEquips(AutoChessRng rng, int maxTier, int count, List<String> exclude) {
        List<String> pool = new ArrayList<>();
        for (int t = Math.max(1, maxTier); t >= 1; t--) {
            for (String id : gd.shopItemsOfTier(t)) {
                if (!gd.isGolden(id) && !exclude.contains(id)) {
                    pool.add(id);
                }
            }
        }
        shuffleList(pool, rng);
        List<String> out = new ArrayList<>();
        for (String id : pool) {
            if (out.size() >= count) {
                break;
            }
            out.add(id);
        }
        return out;
    }

    private void addItemOffer(AutoChessPlayerState p, String source, List<String> ids, String kind, int picks) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        Offer offer = new Offer();
        offer.tier = p.shop.level;
        offer.source = source;
        offer.picks = Math.max(1, picks);
        offer.taken = 0;
        offer.due = 0;
        for (String id : ids) {
            OfferSlot s = new OfferSlot();
            s.kind = kind;
            s.id = id;
            s.price = 0;
            s.sold = false;
            offer.slots.add(s);
        }
        p.offers.add(offer);
    }

    /** 装备销毁/移出后把干员变精英（保留棋盘格、方向、已穿戴装备；池份按 goldenCopies 补足）。 */
    private Piece upgradePieceToGolden(AutoChessPlayerState p, Piece target) {
        if (target == null || !"chess".equals(target.kind)) {
            return null;
        }
        if (gd.isGolden(target.id)) {
            return target;
        }
        String base = gd.baseIdOf(target.id);
        String goldenId = gd.goldenIdOf(base);
        if (goldenId == null) {
            return null;
        }
        Loc loc = p.find(target.instId);
        int copies = Math.max(0, target.poolCopies);
        copies += state.pool.take(base, Math.max(0, gd.goldenCopies() - copies), true);
        Piece elite = newPiece("chess", goldenId, copies);
        elite.dir = target.dir;
        List<Piece> items = new ArrayList<>(target.items);
        target.items.clear();
        boolean onBoard = false;
        if (loc != null) {
            if ("board".equals(loc.area)) {
                p.detach(loc);
                p.board.put(loc.key, elite);
                onBoard = true;
            } else {
                p.detach(loc);
            }
        }
        if (!onBoard) {
            p.stow(gd, elite, true);
        }
        for (Piece it : items) {
            it.equipPos = Integer.MIN_VALUE;
            elite.items.add(it);
        }
        checkItemMerges(p);
        return elite;
    }

    /** 道具效果销毁目标干员（信标）：归还池份、退回装备（不退款）。 */
    private void destroyChessForItem(AutoChessPlayerState p, Piece target) {
        if (target == null || !"chess".equals(target.kind)) {
            return;
        }
        Loc loc = p.find(target.instId);
        if (loc != null) {
            p.detach(loc);
        }
        List<Piece> items = new ArrayList<>(target.items);
        target.items.clear();
        for (Piece it : items) {
            it.equipPos = Integer.MIN_VALUE;
            p.stow(gd, it, true);
        }
        returnCopies(p, target);
    }

    /** 博士投影 a：回合开始销毁装备并晋升携带者。 */
    private void processDelayedUpgrades(AutoChessPlayerState p) {
        if (p.delayedUpgrades == null || p.delayedUpgrades.isEmpty()) {
            return;
        }
        List<int[]> list = new ArrayList<>(p.delayedUpgrades);
        p.delayedUpgrades.clear();
        for (int[] d : list) {
            if (d == null || d.length < 2) {
                continue;
            }
            Loc il = p.find(d[0]);
            if (il == null || !"equipped".equals(il.area) || il.holder == null || il.holder.instId != d[1]) {
                continue;
            }
            Piece item = il.piece;
            Piece holder = il.holder;
            holder.items.remove(item);
            releaseItemStock(item);
            upgradePieceToGolden(p, holder);
        }
    }

    /**
     * 结算 consume_on_equip 道具效果（道具已被 p.detach/releaseItemStock；target 仍持有原 instId）。
     * 覆盖 items.json 全部 25 种 consume buff：资金/回合收入/盟约层/调度中心/获得干员/装备三选一/晋升/部署上限等。
     */
    private JSONObject applyConsumeItem(AutoChessPlayerState p, Piece item, Piece target, JSONObject irec, String buffKey) {
        JSONObject eff = new JSONObject();
        eff.put("buff", buffKey == null ? "" : buffKey);
        JSONObject params = irec.getJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }
        AutoChessRng rng = AutoChessRng.fromState(state.rngShopState);
        String targetChessId = target == null ? null : target.id;
        String baseId = targetChessId == null ? null : gd.baseIdOf(targetChessId);
        String bond = firstBondOf(targetChessId);
        String key = buffKey == null ? "" : buffKey;
        int count = Math.max(1, params.getIntValue("count"));
        try {
            switch (key) {
                case "equip_destory_gain_random_coin": {
                    int min = Math.max(0, params.getIntValue("min"));
                    int max = Math.max(min, params.getIntValue("max"));
                    int v = min + (int) Math.floor(rng.next() * (max - min + 1));
                    p.funds += v;
                    p.fundsGained += v;
                    eff.put("gainFunds", v);
                    break;
                }
                case "equip_destory_gain_coin": {
                    int v = Math.max(0, params.containsKey("value") ? params.getIntValue("value") : 1);
                    p.funds += v;
                    p.fundsGained += v;
                    eff.put("gainFunds", v);
                    break;
                }
                case "gain_coin_when_round_start": {
                    p.perRoundIncomeBonus += count;
                    eff.put("perRoundIncomeBonus", p.perRoundIncomeBonus);
                    break;
                }
                case "use_equip_next_gold": {
                    p.pendingFunds += count;
                    eff.put("pendingFunds", p.pendingFunds);
                    break;
                }
                case "equip_use_deploy": {
                    p.deployCapMin = Math.max(p.deployCapMin, count);
                    eff.put("deployCapMin", p.deployCapMin);
                    break;
                }
                case "use_equip_bond_layer": {
                    int layer = Math.max(0, params.getIntValue("layer"));
                    JSONObject c = targetChessId == null ? null : gd.chess(targetChessId);
                    JSONArray bs = c == null ? null : c.getJSONArray("bonds");
                    JSONArray applied = new JSONArray();
                    if (bs != null && layer > 0) {
                        for (int i = 0; i < bs.size(); i++) {
                            String bid = bs.getString(i);
                            if (bid == null || bid.isEmpty()) {
                                continue;
                            }
                            p.layers.merge(bid, layer, Integer::sum);
                            applied.add(bid);
                        }
                    }
                    eff.put("bondLayerBonds", applied);
                    eff.put("bondLayer", layer);
                    break;
                }
                case "use_equip_take_shop": {
                    List<AutoChessPlayerState.Good> cand = new ArrayList<>();
                    for (AutoChessPlayerState.Good g : p.shop.slots) {
                        if (g != null && !g.sold && "chess".equals(g.kind) && g.id != null && !g.id.isEmpty()) {
                            cand.add(g);
                        }
                    }
                    // 用 rng 派生种子打乱（保持可复现）
                    Collections.shuffle(cand, new java.util.Random((long) (rng.next() * 1.0e15)));
                    JSONArray got = new JSONArray();
                    for (AutoChessPlayerState.Good g : cand) {
                        if (got.size() >= count) {
                            break;
                        }
                        if (g.sold) {
                            continue;
                        }
                        g.sold = true;
                        Piece owned = acquireChess(p, g.id, "item", true);
                        got.add(g.id);
                        if (owned != null) {
                            eff.put("lastInstId", owned.instId);
                        }
                    }
                    eff.put("takenFromShop", got);
                    break;
                }
                case "equip_destory_first_bond_char": {
                    List<String> chosen = new ArrayList<>();
                    JSONArray got = new JSONArray();
                    for (int i = 0; i < count; i++) {
                        String id = pickBondChar(rng, bond, 6, chosen);
                        if (id == null) {
                            break;
                        }
                        chosen.add(id);
                        Piece owned = acquireChess(p, id, "item", true);
                        got.add(id);
                        if (owned != null) {
                            eff.put("lastInstId", owned.instId);
                        }
                    }
                    eff.put("granted", got);
                    break;
                }
                case "use_equip_spe_goods_first_bond": {
                    int optionCount = Math.max(1, params.getIntValue("option_count"));
                    int selectCount = Math.max(1, params.getIntValue("select_count"));
                    List<String> chosen = new ArrayList<>();
                    for (int i = 0; i < optionCount; i++) {
                        String id = pickBondChar(rng, bond, p.shop.level, chosen);
                        if (id == null) {
                            break;
                        }
                        chosen.add(id);
                    }
                    addItemOffer(p, "item_first_bond", chosen, "chess", selectCount);
                    eff.put("offerChess", chosen);
                    break;
                }
                case "use_equip_spe_goods_equip": {
                    int optionCount = Math.max(1, params.getIntValue("option_count"));
                    int selectCount = Math.max(1, params.getIntValue("select_count"));
                    List<String> chosen = pickEquips(rng, p.shop.level, optionCount, new ArrayList<>());
                    addItemOffer(p, "item_equip", chosen, "item", selectCount);
                    eff.put("offerItems", chosen);
                    break;
                }
                case "equip_tier_recr_gift": {
                    int t = targetChessId == null ? 1 : gd.tierOf(baseId);
                    int choiceCnt = Math.max(1, params.getIntValue("choice_cnt"));
                    destroyChessForItem(p, target);
                    eff.put("destroyedTarget", targetChessId);
                    List<String> chosen = new ArrayList<>();
                    for (int i = 0; i < 2; i++) {
                        String id = pickCharOfTier(rng, t, chosen);
                        if (id == null) {
                            break;
                        }
                        chosen.add(id);
                    }
                    addItemOffer(p, "item_tier_recr", chosen, "chess", choiceCnt);
                    eff.put("offerChess", chosen);
                    break;
                }
                case "use_equip_reward_same_tier": {
                    List<String> got = new ArrayList<>();
                    int own = p.countNormalCopies(gd, baseId);
                    String id = null;
                    if (own >= 2) {
                        id = baseId;
                    } else {
                        id = pickCharOfTier(rng, gd.tierOf(baseId), new ArrayList<>());
                    }
                    if (id != null) {
                        Piece owned = acquireChess(p, id, "item", true);
                        got.add(id);
                        if (owned != null) {
                            eff.put("lastInstId", owned.instId);
                        }
                    }
                    eff.put("granted", got);
                    break;
                }
                case "use_equip_upgrade_char": {
                    Piece elite = upgradePieceToGolden(p, target);
                    eff.put("upgraded", elite != null);
                    eff.put("goldenId", elite == null ? null : elite.id);
                    if (elite != null) {
                        eff.put("goldenInstId", elite.instId);
                    }
                    break;
                }
                case "equip_destory_skill_pool": {
                    // 投机骰子：本服 P1 尚未实现「指令池选择」（策略固定 band effect）→ 仅销毁；记录跳过
                    eff.put("skipped", "skill_pool");
                    break;
                }
                case "equip_use_main_bond": {
                    // 人事部记录：立刻特殊刷新 1 次调度中心，优先出现目标第一盟约干员
                    rollShop(p, false, rng);
                    JSONArray repl = new JSONArray();
                    for (AutoChessPlayerState.Good g : p.shop.slots) {
                        if (g == null || g.sold || !"chess".equals(g.kind) || g.id == null || g.id.isEmpty()) {
                            continue;
                        }
                        String nid = pickBondChar(rng, bond, p.shop.level, new ArrayList<>());
                        if (nid == null) {
                            nid = pickBondChar(rng, bond, 6, new ArrayList<>());
                        }
                        if (nid != null) {
                            g.id = nid;
                            int pr = Math.max(0, gd.chessPrice(state.modeId, nid));
                            g.basePrice = pr;
                            g.price = pr;
                            repl.add(nid);
                        }
                    }
                    p.shop.specialRefresh = true;
                    eff.put("specialRefresh", true);
                    eff.put("shopChess", repl);
                    break;
                }
                default: {
                    eff.put("skipped", key);
                    break;
                }
            }
        } catch (Exception e) {
            eff.put("error", e.toString());
            System.err.println("[autochess][rules] consume item 效果异常 item=" + (item == null ? "?" : item.id)
                    + " buff=" + key + ": " + e);
        }
        state.rngShopState = rng.getState();
        return eff;
    }

    // ── 羁绊 / 视图 ──────────────────────────────────────────────────────────

    /** 重算玩家羁绊（写回 player.bonds，全部 26 条），顺带检查层数里程碑（幂等）。 */
    public void recompute(AutoChessPlayerState p) {
        AutoChessBonds.compute(gd, state.modeId, p);
        try {
            applyLayerMilestones(p);
        } catch (Exception ignore) {
        }
    }

    /**
     * 2026-12-22：层数里程碑（bonds.json → layerMilestones）。
     * <ul>
     *   <li>every：每 layer 层触发一次（已触发次数 = floor(layers / layer)，记在 layerMilestoneDone）</li>
     *   <li>reach / first：达到 layer 层触发一次</li>
     * </ul>
     * 已实现效果：{@code bond_layer_added_reward_equip}（按 choices.pools[pool] 发装备：维多利亚每 25 层→维式重锤、
     * 谢拉格每 100 层→不融冰）、{@code bond_layer_gain_coin}（远见每 10 层→+2 资金）；
     * 其余（env_gbuff_new / bond_goods_disc_tier2 / bond_layer_shop_same_tier / bond_layer_char_garrison_bonus）
     * 只记入 lastLayerMilestones 供日志查看（P1）。
     */
    public void applyLayerMilestones(AutoChessPlayerState p) {
        if (p == null || p.layers == null || p.layers.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Integer> en : new ArrayList<>(p.layers.entrySet())) {
            String bondId = en.getKey();
            int have = en.getValue() == null ? 0 : en.getValue();
            if (have <= 0) {
                continue;
            }
            JSONObject bond = gd.bond(bondId);
            JSONArray ms = bond == null ? null : bond.getJSONArray("layerMilestones");
            if (ms == null || ms.isEmpty()) {
                continue;
            }
            for (int i = 0; i < ms.size(); i++) {
                JSONObject m = ms.getJSONObject(i);
                if (m == null) {
                    continue;
                }
                int layer = Math.max(1, m.getIntValue("layer"));
                String mode = m.getString("mode") == null ? "reach" : m.getString("mode");
                String effect = m.getString("effect");
                String key = bondId + "#" + i;
                int done = p.layerMilestoneDone.getOrDefault(key, 0);
                int trig = 0;
                if ("every".equals(mode)) {
                    int total = have / layer;
                    if (total > done) {
                        trig = total - done;
                        p.layerMilestoneDone.put(key, total);
                    }
                } else if (have >= layer && done < 1) {
                    trig = 1;
                    p.layerMilestoneDone.put(key, 1);
                }
                if (trig <= 0 || effect == null) {
                    continue;
                }
                JSONArray rows = applyLayerMilestoneEffect(p, bondId, effect, trig);
                for (int k = 0; k < rows.size(); k++) {
                    p.lastLayerMilestones.add(rows.getJSONObject(k));
                }
            }
        }
    }

    private JSONArray applyLayerMilestoneEffect(AutoChessPlayerState p, String bondId, String effect, int trig) {
        JSONArray rows = new JSONArray();
        JSONObject bond = gd.bond(bondId);
        String effectId = bond == null ? null : bond.getString("effectId");
        JSONObject eff = gd.effect(effectId);
        JSONArray buffs = eff == null ? null : eff.getJSONArray("buffs");
        JSONObject buff = null;
        if (buffs != null) {
            for (int i = 0; i < buffs.size(); i++) {
                JSONObject b = buffs.getJSONObject(i);
                if (b != null && effect.equals(b.getString("key"))) {
                    buff = b;
                    break;
                }
            }
        }
        JSONObject bb = buff == null ? null : buff.getJSONObject("bb");
        JSONObject bbStr = buff == null ? null : buff.getJSONObject("bbStr");
        int countPer = bb == null ? 1 : Math.max(1, bb.getIntValue("count"));
        if ("bond_layer_added_reward_equip".equals(effect)) {
            String poolId = bbStr == null ? null : bbStr.getString("pool");
            JSONObject choiceRoot = gd.choices();
            JSONObject pools = choiceRoot == null ? null : choiceRoot.getJSONObject("pools");
            JSONObject pool = pools == null || poolId == null ? null : pools.getJSONObject(poolId);
            if (pool != null) {
                java.util.Random rnd = new java.util.Random(0x51A9EEDL
                        ^ (long) (p.uid == null ? 0 : p.uid.hashCode()) * 31L
                        ^ (long) state.round * 7919L
                        ^ (long) bondId.hashCode());
                for (int t = 0; t < trig * countPer; t++) {
                    String itemId = pickFromPool(pool, rnd);
                    if (itemId == null) {
                        break;
                    }
                    Piece owned = acquireItem(p, itemId, "layer_milestone:" + bondId, false);
                    if (owned == null) {
                        continue;
                    }
                    JSONObject row = new JSONObject();
                    row.put("uid", p.uid);
                    row.put("bondId", bondId);
                    row.put("effect", effect);
                    row.put("item", itemId);
                    row.put("instId", owned.instId);
                    rows.add(row);
                }
            }
        } else if ("bond_layer_gain_coin".equals(effect)) {
            int add = countPer * trig;
            p.funds += add;
            p.fundsGained += add;
            JSONObject row = new JSONObject();
            row.put("uid", p.uid);
            row.put("bondId", bondId);
            row.put("effect", effect);
            row.put("addFunds", add);
            rows.add(row);
        } else {
            JSONObject row = new JSONObject();
            row.put("uid", p.uid);
            row.put("bondId", bondId);
            row.put("effect", effect);
            row.put("trig", trig);
            row.put("note", "milestone effect 服务端 P1（未结算）");
            rows.add(row);
        }
        return rows;
    }

    /** 从 choices.pools.<pool> 抽一个装备 id：items / weighted。 */
    private String pickFromPool(JSONObject pool, java.util.Random rnd) {
        if (pool == null) {
            return null;
        }
        JSONArray items = pool.getJSONArray("items");
        if (items != null && !items.isEmpty()) {
            return items.getString(rnd.nextInt(items.size()));
        }
        JSONArray w = pool.getJSONArray("weighted");
        if (w != null && !w.isEmpty()) {
            int total = 0;
            for (int i = 0; i < w.size(); i++) {
                JSONArray pair = w.getJSONArray(i);
                if (pair != null && pair.size() >= 2) {
                    total += Math.max(0, pair.getIntValue(1));
                }
            }
            if (total <= 0) {
                return null;
            }
            int r = rnd.nextInt(total);
            for (int i = 0; i < w.size(); i++) {
                JSONArray pair = w.getJSONArray(i);
                if (pair == null || pair.size() < 2) {
                    continue;
                }
                r -= Math.max(0, pair.getIntValue(1));
                if (r < 0) {
                    return pair.getString(0);
                }
            }
        }
        return null;
    }

    /** 该玩家当前盟约（模式生效的条数：funny 18 / normal 26）。 */
    public List<BondView> bondsOf(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (p == null) {
            return new ArrayList<>();
        }
        return AutoChessBonds.modeActiveView(gd, state.modeId, p);
    }

    /** 该玩家全部 26 条盟约（含模式关闭的 off 行；线格式/诊断用）。 */
    public List<BondView> bondsAllOf(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (p == null) {
            return new ArrayList<>();
        }
        if (p.bonds == null || p.bonds.isEmpty()) {
            AutoChessBonds.compute(gd, state.modeId, p);
        }
        return p.bonds;
    }

    /** 当前回合敌人组（302 f5 / 303 兜底）：round == 当前回合用缓存，其它回合按 setup 现算。 */
    public List<RoundEnemy> roundEnemies(int round) {
        if (state == null) {
            return new ArrayList<>();
        }
        if (round == state.round && state.roundEnemies != null && !state.roundEnemies.isEmpty()) {
            return state.roundEnemies;
        }
        return AutoChessWaves.roundEnemies(gd, state.modeId, state.setup, round);
    }

    public JSONArray roundEnemiesJson(int round) {
        JSONArray a = new JSONArray();
        for (RoundEnemy e : roundEnemies(round)) {
            a.add(e.toJson());
        }
        return a;
    }

    /** 当前回合敌人组（JSON）。 */
    public JSONArray roundEnemiesJson() {
        return roundEnemiesJson(state == null ? 0 : state.round);
    }

    // ── 战斗上报 / 结算 ──────────────────────────────────────────────────────

    /**
     * 311/313 上报（{@code applyBattleResult}）。按 ac-data 核对的公式更新 LP/连胜/连败/Boss 血池：
     * 普通回合 {@code loss=min(10, counted)}；Boss 回合团队 LP 合并（漏怪按 lpr/显式值，加时每秒 1 点）。
     * 同一玩家同回合重复上报：幂等返回（不再扣血）。失败不改变状态。
     */
    public AutoChessResult reportBattle(String uid, AutoChessBattleReport report) {
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (state.ended || AutoChessMatchState.PHASE_RESULT.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.GAME_OVER, "对局已结束");
        }
        if (report == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "report == null");
        }
        AutoChessPlayerState p = state.player(uid);
        if (p == null) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_PLAYER, uid);
        }
        int round = report.round > 0 ? report.round : state.round;
        if (round != state.round) {
            return AutoChessResult.fail(AutoChessResult.ROUND_MISMATCH, "上报回合 " + round + " != 当前回合 " + state.round);
        }
        if (!p.alive) {
            return AutoChessResult.fail(AutoChessResult.ELIMINATED, "玩家已淘汰");
        }
        if (p.battle != null && p.battle.reported && p.battle.round == round) {
            // 幂等：重复上报不重复扣血
            JSONObject ch = new JSONObject();
            ch.put("uid", p.uid);
            ch.put("round", round);
            ch.put("duplicate", true);
            ch.put("hpCost", p.battle.hpCost);
            ch.put("lp", p.lp);
            return AutoChessResult.ok("DUPLICATE", "重复上报（已忽略）", ch);
        }
        int leakCount = report.escapedIds.size() + report.escapedTokenIds.size();
        int counted = report.counted >= 0 ? report.counted
                : (report.hpCost >= 0 && leakCount == 0 ? report.hpCost : leakCount);
        counted = Math.max(0, counted);
        int kills = report.killedInstIds.size();
        int lpCap = gd.lpCapPerRound();
        int overtimeAfter = gd.bossOvertimeAfter();
        int drain = gd.bossOvertimeDrainPerSec();
        int overtimeLoss = Math.max(0, report.bossTimeoutHpCost);
        if (report.bossOvertimeSeconds > overtimeAfter) {
            overtimeLoss += (report.bossOvertimeSeconds - overtimeAfter) * drain;
        }
        boolean bossRound = state.roundIsBoss;

        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("index", p.index);
        ch.put("round", round);
        ch.put("counted", counted);
        ch.put("escapedCount", report.escapedIds.size() + report.escapedTokenIds.size());
        ch.put("killedCount", kills);
        ch.put("source", report.source);

        if (!bossRound) {
            int leakLoss = Math.min(lpCap, counted);
            int total = Math.min(p.lp, leakLoss);
            p.lp -= total;
            if (p.lp < 0) {
                p.lp = 0;
            }
            p.lpLost += total;
            p.leaks += counted;
            p.kills += kills;
            boolean perfect = report.perfect != null ? report.perfect : (counted == 0 && total == 0);
            fillBattle(p, round, counted, leakLoss, 0, total, report, kills, perfect, report.source);
            ch.put("hpCost", total);
            ch.put("leakLoss", leakLoss);
            ch.put("overtimeLoss", 0);
            ch.put("lp", p.lp);
            ch.put("perfect", perfect);
            ch.put("eliminated", p.lp <= 0);
            return AutoChessResult.ok("BATTLE_RESULT", "已更新 LP", ch);
        }

        // ── Boss / 隐秘回合：团队 LP 合并 ─────────────────────────────────────
        // 漏怪损失：lpr 合计（escapedLpr）→ 显式 hpCost（313/客户端算好）→ 兜底 min(10, counted)[ASSUMED]；不受 lpCapPerRound 限制。
        // 加时：bossOvertimeSeconds > 150 后每真实秒 drain(1) 点；同一场团队战多个 311 上报只累计新增秒数（max 已计秒数）；
        //       bossTimeoutHpCost 为显式加时/额外扣血，每次累加。
        // 团队损失按当前存活玩家 LP 等比例分摊（最大余数法）并回写各自 lp；每个玩家自己的 311 仍各报一次（互不视为重复）。
        int leakLoss;
        if (report.escapedLpr >= 0) {
            leakLoss = report.escapedLpr;
        } else if (report.hpCost >= 0) {
            leakLoss = report.hpCost;
        } else {
            leakLoss = Math.min(lpCap, counted);
        }
        leakLoss = Math.max(0, leakLoss);
        int dueSeconds = report.bossOvertimeSeconds > overtimeAfter ? report.bossOvertimeSeconds - overtimeAfter : 0;
        int newApplied = Math.max(state.bossOvertimeApplied, dueSeconds);
        int overtimeDue = Math.max(0, newApplied - state.bossOvertimeApplied) * drain + Math.max(0, report.bossTimeoutHpCost);
        state.bossOvertimeApplied = newApplied;
        int teamLoss = leakLoss + overtimeDue;
        List<AutoChessPlayerState> alive = state.alivePlayers();
        int teamLpBefore = 0;
        for (AutoChessPlayerState a : alive) {
            teamLpBefore += Math.max(0, a.lp);
        }
        int newTeamLp = Math.max(0, teamLpBefore - teamLoss);
        Map<AutoChessPlayerState, Integer> losses = distributeLpLoss(alive, newTeamLp);
        double leakShare = teamLoss <= 0 ? 0.0 : (double) leakLoss / teamLoss;
        // 本玩家本次上报字段
        if (p.battle == null || p.battle.round != round) {
            p.battle = new BattleInfo();
            p.battle.round = round;
        }
        p.battle.reported = true;
        p.battle.counted = counted;
        p.battle.escapedCount = report.escapedIds.size();
        p.battle.escapedTokenCount = report.escapedTokenIds.size();
        p.battle.killedCount = kills;
        p.battle.source = report.source == null ? "" : report.source;
        p.battle.bossDamage = Math.max(0, report.bossDamage);
        p.leaks += counted;
        p.kills += kills;
        p.bossDamage += Math.max(0, report.bossDamage);
        for (AutoChessPlayerState a : alive) {
            int loss = losses.getOrDefault(a, 0);
            int leakPart = (int) Math.round(loss * leakShare);
            int otPart = loss - leakPart;
            a.lp = Math.max(0, a.lp - loss);
            a.lpLost += loss;
            if (a.battle == null || a.battle.round != round) {
                a.battle = new BattleInfo();
                a.battle.round = round;
            }
            a.battle.hpCost += loss;
            a.battle.leakLoss += leakPart;
            a.battle.overtimeLoss += otPart;
            // 2026-12-20：超时未上报（311-missing）不算完美（Boss 团队结算也不能把未上报者判完美）
            a.battle.perfect = (a == p ? counted == 0 : a.battle.counted == 0) && a.battle.hpCost == 0
                    && !"311-missing".equals(a.battle.source);
            a.lastHpCost = a.battle.hpCost;
            a.lastHpLoss = a.battle.hpCost;
            a.lastLeakLoss = a.battle.leakLoss;
            if (a == p) {
                // 本回合上报者有漏怪（含被协战救回）→ 完美连胜清零（与普通回合一致）
                a.battle.leaked = a.battle.leaked || report.leaked
                        || !report.escapedIds.isEmpty() || !report.escapedTokenIds.isEmpty();
            }
        }
        // Boss 血池
        int beforeHp = state.roundBossHpRemaining;
        if (report.bossHp >= 0) {
            state.roundBossHpRemaining = Math.max(0, Math.min(state.roundBossHp, report.bossHp));
        } else if (report.bossDamage > 0) {
            state.roundBossHpRemaining = Math.max(0, state.roundBossHpRemaining - report.bossDamage);
        }
        if (report.bossDefeated || (state.roundBossHpRemaining <= 0 && state.roundBossHp > 0)) {
            state.bossDefeated = true;
            state.roundBossHpRemaining = 0;
        }
        for (AutoChessPlayerState a : alive) {
            if (a.battle != null) {
                a.battle.bossHp = state.roundBossHpRemaining;
                a.battle.bossDefeated = state.bossDefeated;
            }
        }
        ch.put("boss", true);
        ch.put("leakLoss", leakLoss);
        ch.put("overtimeLoss", overtimeDue);
        ch.put("teamLoss", teamLoss);
        ch.put("teamLpBefore", teamLpBefore);
        ch.put("teamLp", newTeamLp);
        ch.put("hpCost", losses.getOrDefault(p, 0));
        ch.put("lp", p.lp);
        ch.put("bossHpBefore", beforeHp);
        ch.put("bossHp", state.roundBossHpRemaining);
        ch.put("bossDefeated", state.bossDefeated);
        JSONArray pl = new JSONArray();
        for (AutoChessPlayerState a : state.players) {
            JSONObject o = new JSONObject();
            o.put("uid", a.uid);
            o.put("index", a.index);
            o.put("lp", a.lp);
            o.put("hpCost", a.lastHpCost);
            o.put("alive", a.alive);
            pl.add(o);
        }
        ch.put("players", pl);
        return AutoChessResult.ok("BATTLE_RESULT", "Boss 回合团队结算", ch);
    }

    /**
     * 未上报玩家的默认战斗结算：保留已累计的团队分摊（Boss 回合可能已有 hpCost/leakLoss）；无则 0 漏怪完美。
     * 统一写 battle 字段，不在此处改连胜（由 finishRound 调 applyStreak）。
     */
    private void autoSettleBattle(AutoChessPlayerState p, int round) {
        if (p.battle == null || p.battle.round != round) {
            p.battle = new BattleInfo();
            p.battle.round = round;
        }
        p.battle.reported = true;
        p.battle.perfect = p.battle.hpCost == 0 && p.battle.counted == 0;
        if (p.battle.source == null || p.battle.source.isEmpty()) {
            p.battle.source = "auto";
        }
    }

    private void fillBattle(AutoChessPlayerState p, int round, int counted, int leakLoss, int overtimeLoss, int total,
                            AutoChessBattleReport report, int kills, boolean perfect, String source) {
        BattleInfo b = new BattleInfo();
        b.round = round;
        b.reported = true;
        b.counted = counted;
        b.leakLoss = leakLoss;
        b.overtimeLoss = overtimeLoss;
        b.hpCost = total;
        b.escapedCount = report == null ? 0 : report.escapedIds.size();
        b.escapedTokenCount = report == null ? 0 : report.escapedTokenIds.size();
        b.killedCount = kills;
        b.bossHp = -1;
        b.perfect = perfect;
        // 漏怪标志（含被联防救回：counted=0 但自己战斗有漏怪）
        b.leaked = counted > 0 || (report != null && (report.leaked
                || !report.escapedIds.isEmpty() || !report.escapedTokenIds.isEmpty()));
        b.source = source == null ? "" : source;
        p.battle = b;
        p.lastHpCost = total;
        p.lastLeakLoss = leakLoss;
        p.lastHpLoss = total;
    }

    private void applyStreak(AutoChessPlayerState p, int counted, int leakLoss, int totalLoss, boolean perfect,
                             boolean leaked) {
        // 2026-12-22 真机：漏怪就要断完美连胜 —— 即使联防/协战把漏的怪全杀了（counted=0、hpCost=0）也算断。
        if (totalLoss > 0 || counted > 0 || leaked) {
            p.winStreak = 0;
            p.perfectStreak = 0;
            p.loseStreak++;
        } else if (perfect) {
            p.winStreak++;
            p.perfectStreak = p.winStreak;
            p.loseStreak = 0;
            p.perfectRounds++;
        }
    }

    /**
     * 团队 LP 回写（最大余数法）：把 {@code newTeamLp} 按原 LP 比例分给存活玩家，保证 Σ = newTeamLp。
     * 返回每个玩家的扣减量（旧 lp − 新 lp）。
     */
    private Map<AutoChessPlayerState, Integer> distributeLpLoss(List<AutoChessPlayerState> alive, int newTeamLp) {
        Map<AutoChessPlayerState, Integer> out = new LinkedHashMap<>();
        int total = 0;
        for (AutoChessPlayerState a : alive) {
            total += Math.max(0, a.lp);
        }
        if (alive.isEmpty()) {
            return out;
        }
        if (total <= 0 || newTeamLp <= 0) {
            for (AutoChessPlayerState a : alive) {
                out.put(a, Math.max(0, a.lp));
            }
            return out;
        }
        int allocated = 0;
        Map<AutoChessPlayerState, Double> frac = new HashMap<>();
        for (AutoChessPlayerState a : alive) {
            double exact = (double) Math.max(0, a.lp) * newTeamLp / total;
            int base = (int) Math.floor(exact);
            out.put(a, Math.max(0, a.lp) - base);
            allocated += base;
            frac.put(a, exact - base);
        }
        int remain = newTeamLp - allocated;
        List<AutoChessPlayerState> order = new ArrayList<>(alive);
        order.sort((x, y) -> {
            int c = Double.compare(frac.getOrDefault(y, 0.0), frac.getOrDefault(x, 0.0));
            if (c != 0) {
                return c;
            }
            return Integer.compare(x.index, y.index);
        });
        for (int i = 0; i < remain && i < order.size(); i++) {
            AutoChessPlayerState a = order.get(i);
            out.put(a, out.get(a) - 1);
        }
        return out;
    }

    /**
     * 回合结束（结算）：补记未上报玩家（0 漏怪、完美）、淘汰 LP≤0 玩家（归还池份/清空）、
     * 判定 Boss/隐藏/结束，否则自动进入下一回合（{@link #startRound()}）。
     * 注意：{@code reportBattle} 已即时扣 LP/更新连胜；本方法负责淘汰与回合推进/结果。
     */
    public AutoChessResult finishRound() {
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (state.ended || AutoChessMatchState.PHASE_RESULT.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.GAME_OVER, "对局已结束");
        }
        if (AutoChessMatchState.PHASE_SETTLE.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.WRONG_PHASE, "正在结算中");
        }
        int round = state.round;
        state.phase = AutoChessMatchState.PHASE_SETTLE;
        JSONObject ch = new JSONObject();
        ch.put("round", round);

        // 1) 未上报的存活玩家：按 0 漏怪、完美结算（与上游 settle 的默认 lastResults 一致）；
        //    连胜/连败在结算时统一按最终 battle 状态结算（reportBattle 只累加 LP/战斗信息，不改连胜，
        //    这样 Boss 回合队友先报后报、团队分摊互相影响时结果一致）。
        JSONArray settled = new JSONArray();
        for (AutoChessPlayerState p : state.players) {
            if (!p.alive) {
                continue;
            }
            boolean wasReported = p.battle != null && p.battle.reported && p.battle.round == round;
            if (!wasReported) {
                autoSettleBattle(p, round);
            } else if (p.battle == null || p.battle.round != round) {
                autoSettleBattle(p, round);
            }
            boolean perfect = p.battle.perfect;
            applyStreak(p, p.battle.counted, p.battle.leakLoss, p.battle.hpCost, perfect, p.battle.leaked);
            p.lastHpCost = p.battle.hpCost;
            p.lastHpLoss = p.battle.hpCost;
            p.lastLeakLoss = p.battle.leakLoss;
            // 休整期结束：未选奖励过期
            p.offers.clear();
            JSONObject so = new JSONObject();
            so.put("uid", p.uid);
            so.put("index", p.index);
            so.put("lp", p.lp);
            so.put("hpCost", p.lastHpCost);
            so.put("winStreak", p.winStreak);
            so.put("loseStreak", p.loseStreak);
            settled.add(so);
        }
        ch.put("settled", settled);

        // 2) 淘汰 LP ≤ 0 的玩家
        JSONArray eliminated = new JSONArray();
        for (AutoChessPlayerState p : state.players) {
            if (p.alive && p.lp <= 0) {
                eliminate(p, round);
                eliminated.add(p.uid);
            }
        }
        ch.put("eliminated", eliminated);
        // 2026-12-19 真机（HP 归零/观战）修正：LP 归零只淘汰**该玩家自己**（变观战），其余存活玩家继续打；
        // 只有全员淘汰才 GAME_OVER。之前按「任意一人 0 血即全队终止」是错的（用户反馈：死一个不该全队结束）。
        boolean anyAlive = state.aliveCount() > 0;

        // 3) 结束/隐藏/下一回合判定
        boolean hiddenRoundReached = state.hiddenRound > 0 && round == state.hiddenRound;
        if (hiddenRoundReached) {
            state.hiddenCleared = state.bossDefeated;
            return endGame(state.bossBaselineDefeated, state.hiddenCleared,
                    state.hiddenCleared ? "hidden_cleared" : "hidden_failed", ch);
        }
        boolean bossRoundReached = round == state.bossRound;
        if (bossRoundReached) {
            if (state.bossDefeated) {
                state.bossBaselineDefeated = true;
                if (hiddenEligible()) {
                    // 进入隐秘核心：回合号跳到 hiddenRound-1，再走 startRound()
                    state.round = state.hiddenRound - 1;
                    AutoChessResult next = startRound();
                    JSONObject ch2 = next.changes;
                    ch2.put("hiddenReached", true);
                    ch2.put("bossBaselineDefeated", true);
                    return AutoChessResult.ok("HIDDEN_ROUND_START", "进入隐秘核心（回合 " + state.hiddenRound + "）", ch2);
                }
                return endGame(true, false, "boss_defeated", ch);
            }
            return endGame(false, false, "boss_not_defeated", ch);
        }
        if (!anyAlive) {
            return endGame(false, false, "eliminated", ch);
        }
        if (round >= state.lastRound) {
            // 兜底：模式没有 Boss 回合
            return endGame(true, false, "rounds_exhausted", ch);
        }
        // 4) 下一回合（自动 startRound）
        AutoChessResult next = startRound();
        JSONObject ch2 = next.changes;
        ch2.put("settledRound", round);
        ch2.put("settled", settled);
        ch2.put("eliminated", eliminated);
        return AutoChessResult.ok("ROUND_ADVANCED", "回合 " + round + " 结算，进入回合 " + state.round, ch2);
    }

    /**
     * 2026-12-20 真机（Boss 战超时直接 GameOver）：服务端 Boss 战超时兜底时强制按「Boss 未击败」收尾。
     * <ul>
     *   <li>R14 最终攻势：失败 → {@code boss_not_defeated} → 客户端 EndingStatus=GAME_OVER；</li>
     *   <li>R15 隐秘核心：失败不影响通关 → {@code hidden_failed} → HIDE_BOSS_FAIL；</li>
     *   <li>已结束（endgame 已发生）→ 幂等返回，不覆盖已有结果。</li>
     * </ul>
     */
    public AutoChessResult forceBossTimeoutFail() {
        JSONObject ch = new JSONObject();
        ch.put("timeout", true);
        ch.put("round", state.round);
        if (state.ended || AutoChessMatchState.PHASE_RESULT.equals(state.phase)) {
            ch.put("alreadyEnded", true);
            return AutoChessResult.ok("ALREADY_ENDED", "对局已结束（忽略超时强杀）", ch);
        }
        state.bossDefeated = false;
        boolean hidden = state.hiddenRound > 0 && state.round == state.hiddenRound;
        if (hidden) {
            state.hiddenCleared = false;
            return endGame(state.bossBaselineDefeated, false, "hidden_failed", ch);
        }
        return endGame(false, false, "boss_not_defeated", ch);
    }

    /** 结算别名（lead 调用）。 */
    public AutoChessResult settle() {
        return finishRound();
    }

    private AutoChessResult endGame(boolean success, boolean hiddenCleared, String reason, JSONObject ch) {
        state.ended = true;
        state.phase = AutoChessMatchState.PHASE_RESULT;
        state.hiddenCleared = hiddenCleared;
        JSONObject res = new JSONObject();
        res.put("success", success);
        res.put("victory", success);
        res.put("hiddenCleared", hiddenCleared);
        res.put("hiddenReached", state.hiddenReached);
        res.put("reason", reason);
        res.put("round", state.round);
        res.put("roundsPassed", state.round);
        res.put("modeId", state.modeId);
        res.put("difficulty", state.difficulty);
        res.put("bossId", state.bossId);
        res.put("hiddenBossId", state.hiddenBossId);
        res.put("bossDefeated", state.bossBaselineDefeated || (state.bossRound == state.round && state.bossDefeated));
        res.put("teamLp", state.teamLp());
        res.put("aliveCount", state.aliveCount());
        JSONArray ps = new JSONArray();
        for (AutoChessPlayerState p : state.players) {
            JSONObject o = new JSONObject();
            o.put("uid", p.uid);
            o.put("index", p.index);
            o.put("nickname", p.nickname);
            o.put("bandId", p.bandId);
            o.put("lp", p.lp);
            o.put("alive", p.alive);
            o.put("eliminatedRound", p.eliminatedRound);
            o.put("winStreak", p.winStreak);
            o.put("loseStreak", p.loseStreak);
            o.put("perfectRounds", p.perfectRounds);
            o.put("bossDamage", p.bossDamage);
            o.put("buys", p.buys);
            o.put("sells", p.sells);
            o.put("merges", p.merges);
            o.put("refreshes", p.refreshes);
            o.put("fundsSpent", p.totalSpent);
            o.put("lpLost", p.lpLost);
            o.put("leaks", p.leaks);
            o.put("kills", p.kills);
            ps.add(o);
        }
        res.put("players", ps);
        state.result = res;
        ch.put("ended", true);
        ch.put("result", res);
        return AutoChessResult.ok("GAME_OVER", "对局结束: " + reason, ch);
    }

    /** 是否满足隐秘核心条件（[ASSUMED] 阈值来自上游研究：single 350 / multi 1200；层数效果 P1 → 默认仅 hiddenUnlocked 可进）。 */
    public boolean hiddenEligible() {
        if (state.hiddenRound <= 0 || state.hiddenBossId == null || state.hiddenBossId.isEmpty()) {
            return false;
        }
        if (!gd.hiddenCoreDifficulties().contains(state.difficulty)) {
            return false;
        }
        if (state.hiddenUnlocked) {
            return true;
        }
        int teamLp = state.teamLp();
        if (teamLp <= gd.hiddenCoreMinTeamLpExclusive()) {
            return false;
        }
        int layers = 0;
        for (AutoChessPlayerState p : state.alivePlayers()) {
            layers += AutoChessBonds.activatedLayers(p.bonds);
        }
        int need = gd.isSolo(state.modeId) ? gd.hiddenCoreSingle() : gd.hiddenCoreMulti();
        return layers >= need;
    }

    /** 淘汰处理：归还池份、释放装备库存、清空棋盘/手牌/商店/资金；保留记录供结果展示。 */
    private void eliminate(AutoChessPlayerState p, int round) {
        p.lp = 0;
        p.alive = false;
        p.eliminatedRound = round;
        p.ready = false;
        List<Piece> all = new ArrayList<>();
        all.addAll(p.board.values());
        for (Piece x : p.hand) {
            if (x != null) {
                all.add(x);
            }
        }
        for (Piece x : p.temp) {
            if (x != null) {
                all.add(x);
            }
        }
        all.addAll(p.stash);
        for (Piece x : all) {
            if (x == null) {
                continue;
            }
            if ("chess".equals(x.kind)) {
                returnCopies(p, x);
            } else if ("item".equals(x.kind)) {
                releaseItemStock(x);
            }
            for (Piece it : x.items) {
                releaseItemStock(it);
            }
            x.items.clear();
        }
        p.board.clear();
        java.util.Arrays.fill(p.hand, null);
        java.util.Arrays.fill(p.temp, null);
        p.stash.clear();
        p.offers.clear();
        p.funds = 0;
        p.pendingFunds = 0;
        p.shop.slots = new ArrayList<>();
        p.shop.layoutChess = 0;
        p.shop.layoutItem = 0;
        p.shop.frozen = false;
        recompute(p);
    }

    // ── 休整期结束 / 战斗开始（供 307 接线；不调用也能由 finishRound 兜底） ────

    /**
     * 单玩家休整期结束（307 Ready 或全部就绪时）：结算过期奖励/暂存、清未冻结商品、未保留策略清零资金、标记 ready。
     * 幂等。返回是否全部存活玩家均已 ready（lead 可据此切战斗阶段）。
     */
    public AutoChessResult endPrep(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (p == null) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_PLAYER, uid);
        }
        if (!p.alive) {
            return AutoChessResult.fail(AutoChessResult.ELIMINATED, "玩家已淘汰");
        }
        if (!AutoChessMatchState.PHASE_PREP.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.WRONG_PHASE, state.phase);
        }
        boolean changed = false;
        if (!p.ready) {
            // 过期暂存：销毁（干员归还池份；道具释放库存；不退款）
            for (Piece x : new ArrayList<>(p.stash)) {
                if ("chess".equals(x.kind)) {
                    returnCopies(p, x);
                } else if ("item".equals(x.kind)) {
                    releaseItemStock(x);
                }
            }
            p.stash.clear();
            p.offers.clear();
            // 清未冻结/已售槽位
            for (int i = 0; i < p.shop.slots.size(); i++) {
                Good s = p.shop.slots.get(i);
                if (s == null || s.sold || !s.isFrozen) {
                    p.shop.slots.set(i, null);
                }
            }
            // 未花完的钱清零（band_cannot 保留）
            int lost = 0;
            if (!gd.keepsFunds(p.bandId)) {
                lost = p.funds;
                p.funds = 0;
            }
            p.ready = true;
            changed = true;
            JSONObject ch = new JSONObject();
            ch.put("uid", p.uid);
            ch.put("changed", true);
            ch.put("leftoverLost", lost);
            ch.put("funds", p.funds);
            boolean allReady = true;
            for (AutoChessPlayerState a : state.players) {
                if (a.alive && !a.ready) {
                    allReady = false;
                }
            }
            ch.put("allReady", allReady);
            if (allReady) {
                state.phase = AutoChessMatchState.PHASE_BATTLE;
                ch.put("phase", state.phase);
            }
            return AutoChessResult.ok("PREP_END", "准备结束", ch);
        }
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("changed", changed);
        ch.put("allReady", true);
        return AutoChessResult.ok("PREP_END", "已就绪", ch);
    }

    /** 全部存活玩家进入战斗阶段（307 全 ready / 超时兜底）：先对未 ready 者 endPrep，再切 BATTLE。 */
    public AutoChessResult beginBattle() {
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (state.ended || AutoChessMatchState.PHASE_RESULT.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.GAME_OVER, "对局已结束");
        }
        JSONArray prep = new JSONArray();
        for (AutoChessPlayerState a : state.players) {
            if (a.alive && !a.ready) {
                AutoChessResult r = endPrep(a.uid);
                prep.add(r.changes);
            }
        }
        state.phase = AutoChessMatchState.PHASE_BATTLE;
        JSONObject ch = new JSONObject();
        ch.put("phase", state.phase);
        ch.put("round", state.round);
        ch.put("endedPrep", prep);
        return AutoChessResult.ok("BATTLE_START", "进入战斗阶段", ch);
    }

    /** 取消 ready（307 readyType=0）：仅 PREP 阶段且未进入战斗时有效。 */
    public AutoChessResult cancelReady(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (p == null) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_PLAYER, uid);
        }
        if (!AutoChessMatchState.PHASE_PREP.equals(state.phase) || !p.alive) {
            return AutoChessResult.fail(AutoChessResult.WRONG_PHASE, state.phase);
        }
        p.ready = false;
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("ready", false);
        return AutoChessResult.ok("READY_CANCEL", "取消就绪", ch);
    }

    // ── 机变 / 自选（MVP 占位接口） ─────────────────────────────────────────

    /**
     * 机变/自选选择（331）：若存在待选奖励（晋升奖励/道具补给）则按 {@code pickReward} 处理；
     * 否则若当前是 SP 回合，记录 {@code selfChoice}（{spId,round,slotId}）并返回，效果应用为 P1（TODO）。
     * 其他情况返回 SPECIAL_NOT_AVAILABLE。
     */
    public AutoChessResult pickChoice(String uid, int slotId) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        if (!p.offers.isEmpty()) {
            return pickReward(uid, slotId);
        }
        if (state.roundIsSpPrepare || gd.isSpRound(state.modeId, state.round)) {
            JSONObject sc = new JSONObject();
            sc.put("round", state.round);
            sc.put("slotId", slotId);
            JSONObject node = gd.spSchedule(state.modeId, state.round);
            if (node != null) {
                sc.put("spId", node.getString("spId"));
            }
            p.selfChoice = sc;
            JSONObject ch = new JSONObject();
            ch.put("uid", p.uid);
            ch.put("selfChoice", sc);
            ch.put("note", "SP 机变效果应用 P1 未实现（仅记录选择）");
            return AutoChessResult.ok("SP_CHOICE_RECORDED", "已记录机变选择（效果 P1）", ch);
        }
        return AutoChessResult.fail(AutoChessResult.SPECIAL_NOT_AVAILABLE, "当前没有可选项（offers 为空且非 SP 回合）");
    }

    /**
     * 2026-12-20 真机（叠层）：客户端战斗计算盟约层数增量，经 c2s <b>339 SelfBattleAddBondUp</b> 上报：
     * {@code u32 sourceInstId | u16 reqSeq | u16 n | n×{u8 isTemp | u8 bondIdentifier | u16 addCount | u16 totalCount}}。
     *
     * <p>服务端只做权威存储 + 广播：{@code isTemp=0 → layers(永久 stackPersistCnt)}，{@code isTemp=1 → tmpLayers(临时 stackTmpCnt)}；
     * 永久层取 max(现有, totalCount)（保护道具/助力等服务器侧层数不被旧客户端 total 覆盖），临时层直接取 totalCount。
     * 随后由调用方广播 306（Prep bonds 带新 stackPersistCnt/stackTmpCnt）。
     *
     * @param entries 每条 {@code {isTemp, bondIdentifier, addCount, totalCount}}
     */
    public AutoChessResult applyBondStackAdd(String uid, int sourceInstId, List<int[]> entries) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (p == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "未知玩家: " + uid);
        }
        if (entries == null || entries.isEmpty()) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "339 无 bondAddInfos");
        }
        JSONArray applied = new JSONArray();
        for (int[] e : entries) {
            if (e == null || e.length < 4) {
                continue;
            }
            boolean tmp = e[0] != 0;
            String bondId = gd.bondIdByIdentifier(e[1]);
            if (bondId == null) {
                continue;
            }
            int add = Math.max(0, e[2]);
            int total = Math.max(0, e[3]);
            Map<String, Integer> m = tmp ? p.tmpLayers : p.layers;
            int cur = m.getOrDefault(bondId, 0);
            int nv = tmp ? total : Math.max(cur, total);
            if (nv > 0) {
                m.put(bondId, nv);
            } else {
                m.remove(bondId);
            }
            JSONObject a = new JSONObject();
            a.put("bondId", bondId);
            a.put("bondIdentifier", e[1]);
            a.put("isTemp", tmp);
            a.put("addCount", add);
            a.put("totalCount", total);
            a.put("now", nv);
            applied.add(a);
        }
        recompute(p);
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("sourceInstId", sourceInstId);
        ch.put("applied", applied);
        return AutoChessResult.ok("BOND_ADD", "盟约叠层 +" + applied.size() + " 条", ch);
    }

    /**
     * 2026-12-20 真机（机变「选择道具」选了不给）：SP 道具补给（funny r3 equip_free_1 / normal r6 artifact_paid_1）
     * 选择后**免费发放所选道具**（进装备行/暂存；可能触发道具 2 合 1）。
     */
    public AutoChessResult spGrantItem(String uid, String itemId) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        AutoChessResult g = gatePrep(p);
        if (g != null) {
            return g;
        }
        if (itemId == null || gd.item(itemId) == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "未知道具: " + itemId);
        }
        Piece owned = acquireItem(p, itemId, "sp", true);
        if (owned == null) {
            return AutoChessResult.fail(AutoChessResult.BAD_TARGET, "道具发放失败（库存/数据）: " + itemId);
        }
        p.grantedItems++;
        recompute(p);
        // 把所选 id 记进 selfChoice 便于回放/排查
        if (p.selfChoice != null) {
            p.selfChoice.put("pickedId", itemId);
            p.selfChoice.put("granted", true);
        }
        JSONObject ch = new JSONObject();
        ch.put("uid", p.uid);
        ch.put("itemId", itemId);
        ch.put("instId", owned.instId);
        ch.put("ownedId", owned.id);
        ch.put("note", "SP 机变道具已发放");
        return AutoChessResult.ok("SP_ITEM", "机变获得道具 " + itemId, ch);
    }

    /** 当前待选/机变信息（供 302 f6 / selfChoice；MVP：SP 回合返回排期节点，否则 null）。 */
    public JSONObject spInfo(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (p == null) {
            return null;
        }
        if (p.selfChoice != null && !p.offers.isEmpty()) {
            return null;
        }
        JSONObject out = new JSONObject();
        out.put("round", state == null ? 0 : state.round);
        out.put("isSpPrepare", state != null && state.roundIsSpPrepare);
        out.put("spRounds", new JSONArray(new ArrayList<>(intsToList(gd.spRounds(state == null ? "" : state.modeId)))));
        if (p.selfChoice != null) {
            out.put("selfChoice", p.selfChoice);
        }
        if (state != null) {
            JSONObject node = gd.spSchedule(state.modeId, state.round);
            if (node != null) {
                out.put("schedule", node);
            }
        }
        // P1 TODO：选项（options）/ 选人队列 / 效果应用（choices.json + effects）。
        out.put("options", new JSONArray());
        return out;
    }

    private static List<Integer> intsToList(int[] a) {
        List<Integer> l = new ArrayList<>();
        for (int v : a) {
            l.add(v);
        }
        return l;
    }

    // ── 视图（302 f7 / 306 / 354 的 Prep） ────────────────────────────────────

    /**
     * 玩家 Prep 视图（JSONObject；lead 直接映射到 302 f7 / 306 / 354）：
     * <pre>
     * {uid, uidIndex, hp, round, store{level, coin, upgradePrice, refreshPrice, isSpecialGoods, specialGoods,
     *    freeRefreshCnt, specialRefresh, refreshSeq, frozen, layout:{chess,item},
     *    goods[{slotId, kind, id, chessIdentifier, price, isFrozen, isSpecial}], rewardOffer|null},
     *  charChess[{instId, baseChessId, chessId, chessIdentifier, tier, elite, soldPrice, equipInstIds, bondIds, area, position?...}],
     *  equipChess[{instId, baseItemId, itemId, chessIdentifier, tier, golden, area, tempIndex?}],
     *  trapChess[], positions[{instId, position, direction, chessType, area, row/col 或 handIndex}],
     *  bonds[{bondId, bondIdentifier, isActive, stackPersistCnt, stackTmpCnt, charCnt, tier, layers, harmony}],
     *  selfChoice, maxDeploymentCnt, deployCount, effectEnemies[], roundAnalytics{chessGained[], coinCost},
     *  effectStatus[], battleSpecialEffects[], playerSkillStatus{skillId, isActive,...},
     *  funds, lp, alive, handCount, hand[]/temp[]/board[] 摘要, offers[...]}
     * </pre>
     * bonds 条数 = 该模式生效盟约（funny 18 / normal 26）。goods：待选奖励非空时 = 首条 offer（isSpecialGoods=COMB，
     * 价格 0）；否则 = 未售商店槽。positions 含上阵干员 + 手牌干员（装备/道具在 equipChess 中，不进 positions；[ASSUMED]）。
     */
    public JSONObject prepOf(String uid) {
        AutoChessPlayerState p = state == null ? null : state.player(uid);
        if (p == null) {
            return null;
        }
        return prepOf(p);
    }

    public JSONObject prepOfIndex(int uidIndex) {
        AutoChessPlayerState p = state == null ? null : state.playerByIndex(uidIndex);
        return p == null ? null : prepOf(p);
    }

    private JSONObject prepOf(AutoChessPlayerState p) {
        boolean equipHand = gd.equipHand();
        JSONObject o = new JSONObject();
        o.put("uid", p.uid);
        o.put("uidIndex", p.index);
        o.put("nickname", p.nickname);
        o.put("bandId", p.bandId);
        o.put("hp", p.lp);
        o.put("lp", p.lp);
        o.put("round", state == null ? 0 : state.round);
        o.put("alive", p.alive);
        o.put("ready", p.ready);
        o.put("funds", p.funds);
        o.put("pendingFunds", p.pendingFunds);

        // store
        JSONObject store = new JSONObject();
        store.put("level", p.shop.level);
        store.put("coin", p.funds);
        store.put("upgradePrice", p.shop.level >= gd.maxShopLevel(state == null ? "" : state.modeId) ? 0 : p.shop.upgradePrice);
        store.put("refreshPrice", p.shop.freeRefreshCnt > 0 ? 0 : gd.refreshPrice(state == null ? "" : state.modeId));
        store.put("rawRefreshPrice", gd.refreshPrice(state == null ? "" : state.modeId));
        store.put("freeRefreshCnt", p.shop.freeRefreshCnt);
        store.put("specialRefresh", p.shop.specialRefresh);
        store.put("refreshSeq", p.shop.refreshSeq);
        store.put("frozen", p.shop.frozen);
        JSONObject layout = new JSONObject();
        layout.put("chess", p.shop.layoutChess);
        layout.put("item", p.shop.layoutItem);
        store.put("layout", layout);
        boolean special = !p.offers.isEmpty();
        store.put("isSpecialGoods", special ? 1 : 0);
        store.put("specialGoods", special);
        store.put("goods", goodsJson(p, true));
        if (special) {
            store.put("rewardOffer", offerJson(p.offers.get(0)));
        }
        o.put("store", store);

        // pieces
        JSONArray charChess = new JSONArray();
        JSONArray equipChess = new JSONArray();
        JSONArray positions = new JSONArray();
        List<int[]> boardOrder = boardTiles(p);
        for (int[] rc : boardOrder) {
            Piece x = p.board.get(AutoChessPositions.tileKey(rc[0], rc[1]));
            if (x == null) {
                continue;
            }
            addPieceView(p, x, "board", rc[0], rc[1], -1, -1, charChess, equipChess, positions, equipHand);
        }
        for (int i = 0; i < p.hand.length; i++) {
            Piece x = p.hand[i];
            if (x != null) {
                addPieceView(p, x, "hand", -1, -1, i, -1, charChess, equipChess, positions, equipHand);
            }
        }
        for (int i = 0; i < p.temp.length; i++) {
            Piece x = p.temp[i];
            if (x != null) {
                addPieceView(p, x, "temp", -1, -1, -1, i, charChess, equipChess, positions, equipHand);
            }
        }
        for (Piece x : p.stash) {
            if (x != null) {
                addPieceView(p, x, "stash", -1, -1, -1, -1, charChess, equipChess, positions, equipHand);
            }
        }
        o.put("charChess", charChess);
        o.put("equipChess", equipChess);
        o.put("trapChess", new JSONArray());
        o.put("positions", positions);

        // bonds / 其它
        o.put("bonds", bondsJson(p, true));
        if (p.selfChoice != null) {
            o.put("selfChoice", p.selfChoice);
        } else {
            o.put("selfChoice", null);
        }
        int deployCap = p.maxDeployCap(gd.deployCap(state == null ? "" : state.modeId));
        o.put("maxDeploymentCnt", deployCap);
        o.put("deployCount", p.deployCount());
        o.put("effectEnemies", new JSONArray());
        JSONObject ra = new JSONObject();
        ra.put("chessGained", new JSONArray());
        ra.put("coinCost", p.roundSpends);
        o.put("roundAnalytics", ra);
        o.put("effectStatus", new JSONArray());
        o.put("battleSpecialEffects", new JSONArray());
        JSONObject skill = new JSONObject();
        skill.put("skillId", gd.bandEffectId(p.bandId));
        skill.put("isActive", 1);
        skill.put("cost", 0);
        skill.put("usedCount", 0);
        skill.put("limitedCount", 0);
        skill.put("availableRound", 0);
        skill.put("unlockCurValue", 1);
        skill.put("unlockTarValue", 1);
        o.put("playerSkillStatus", skill);
        o.put("handCount", p.handCount());
        o.put("equipRowCount", p.equipRowCount());
        o.put("offers", offersJson(p));
        o.put("winStreak", p.winStreak);
        o.put("loseStreak", p.loseStreak);
        o.put("lastHpCost", p.lastHpCost);
        return o;
    }

    private List<int[]> boardTiles(AutoChessPlayerState p) {
        List<int[]> tiles = new ArrayList<>();
        for (String k : p.board.keySet()) {
            tiles.add(AutoChessPositions.parseTileKey(k));
        }
        tiles.sort((a, b) -> AutoChessPositions.compareReadingOrder(a[0], a[1], b[0], b[1]));
        return tiles;
    }

    private void addPieceView(AutoChessPlayerState p, Piece x, String area, int row, int col, int handIdx, int tempIdx,
                              JSONArray charChess, JSONArray equipChess, JSONArray positions, boolean equipHand) {
        int identifier = gd.identifierOf(x.id);
        if ("chess".equals(x.kind)) {
            JSONObject c = new JSONObject();
            c.put("instId", x.instId);
            c.put("baseChessId", gd.baseIdOf(x.id));
            c.put("chessId", x.id);
            c.put("chessIdentifier", identifier);
            c.put("tier", gd.tierOf(x.id));
            c.put("elite", gd.isGolden(x.id));
            c.put("soldPrice", x.soldPrice >= 0 ? x.soldPrice : gd.sellPrice(state == null ? "" : state.modeId, x.id));
            JSONArray eq = new JSONArray();
            for (Piece it : x.items) {
                eq.add(it.instId);
            }
            c.put("equipInstIds", eq);
            JSONArray bs = new JSONArray();
            for (String b : AutoChessBonds.pieceBonds(gd, x)) {
                bs.add(b);
            }
            c.put("bondIds", bs);
            c.put("area", area);
            c.put("direction", AutoChessPositions.dirName(x.dir));
            c.put("dir", x.dir);
            if ("board".equals(area)) {
                c.put("row", row);
                c.put("col", col);
                c.put("position", AutoChessPositions.encodeBoard(row, col));
                JSONObject pp = new JSONObject();
                pp.put("x", col);
                pp.put("y", row);
                c.put("positionXY", pp);
            } else if ("hand".equals(area)) {
                c.put("handIndex", handIdx);
                c.put("position", AutoChessPositions.encodeHand(handIdx));
            }
            charChess.add(c);

            // positions：上阵干员 + 手牌干员（不含装备/道具；equipHand 时装备在 equipChess）
            JSONObject pos = new JSONObject();
            pos.put("instId", x.instId);
            pos.put("chessType", 0);
            pos.put("direction", x.dir);
            pos.put("area", area);
            if ("board".equals(area)) {
                pos.put("row", row);
                pos.put("col", col);
                pos.put("position", AutoChessPositions.encodeBoard(row, col));
            } else if ("hand".equals(area)) {
                pos.put("handIndex", handIdx);
                pos.put("position", AutoChessPositions.encodeHand(handIdx));
            } else {
                // stash：不应出现在可见 positions（无合法槽位）；不进 positions
                return;
            }
            positions.add(pos);
        } else if ("item".equals(x.kind)) {
            JSONObject it = new JSONObject();
            it.put("instId", x.instId);
            it.put("baseItemId", gd.baseIdOf(x.id));
            it.put("itemId", x.id);
            it.put("chessIdentifier", identifier);
            it.put("tier", gd.tierOf(x.id));
            it.put("golden", gd.isGolden(x.id));
            it.put("area", area);
            if ("temp".equals(area)) {
                it.put("tempIndex", tempIdx);
            } else if ("hand".equals(area)) {
                it.put("handIndex", handIdx);
            }
            if (!x.items.isEmpty()) {
                JSONArray its = new JSONArray();
                for (Piece sub : x.items) {
                    its.add(sub.instId);
                }
                it.put("items", its);
            }
            equipChess.add(it);
        }
    }

    /** 商店 goods（302 f7）：待选奖励优先（COMB，价格 0）；否则未售出槽位。 */
    public JSONArray goodsJson(AutoChessPlayerState p, boolean forView) {
        JSONArray arr = new JSONArray();
        if (!p.offers.isEmpty()) {
            Offer of = p.offers.get(0);
            for (int i = 0; i < of.slots.size(); i++) {
                OfferSlot s = of.slots.get(i);
                if (s == null || s.sold) {
                    continue;
                }
                JSONObject g = new JSONObject();
                g.put("slotId", i);
                g.put("kind", s.kind);
                g.put("id", s.id);
                g.put("chessIdentifier", gd.identifierOf(s.id));
                g.put("price", Math.max(0, s.price));
                g.put("isFrozen", false);
                g.put("isSpecial", true);
                g.put("sold", false);
                arr.add(g);
            }
            return arr;
        }
        for (int i = 0; i < p.shop.slots.size(); i++) {
            Good s = p.shop.slots.get(i);
            if (s == null || s.sold) {
                continue;
            }
            JSONObject g = new JSONObject();
            g.put("slotId", i);
            g.put("kind", s.kind);
            g.put("id", s.id);
            g.put("chessIdentifier", gd.identifierOf(s.id));
            g.put("price", s.price > 0 ? s.price : s.basePrice);
            g.put("isFrozen", s.isFrozen);
            g.put("isSpecial", false);
            g.put("sold", false);
            arr.add(g);
        }
        return arr;
    }

    private static JSONObject goodJson(Good g, boolean full) {
        JSONObject o = new JSONObject();
        o.put("slotId", g.slotId);
        o.put("kind", g.kind);
        o.put("id", g.id);
        o.put("price", g.price > 0 ? g.price : g.basePrice);
        o.put("isFrozen", g.isFrozen);
        if (full) {
            o.put("basePrice", g.basePrice);
            o.put("sold", g.sold);
        }
        return o;
    }

    private JSONArray offersJson(AutoChessPlayerState p) {
        JSONArray a = new JSONArray();
        for (Offer of : p.offers) {
            a.add(offerJson(of));
        }
        return a;
    }

    private JSONObject offerJson(Offer of) {
        JSONObject o = new JSONObject();
        o.put("tier", of.tier);
        o.put("source", of.source);
        if (of.label != null) {
            o.put("label", of.label);
        }
        o.put("picks", of.picks);
        o.put("taken", of.taken);
        JSONArray sl = new JSONArray();
        for (OfferSlot s : of.slots) {
            JSONObject so = new JSONObject();
            so.put("kind", s.kind);
            so.put("id", s.id);
            so.put("chessIdentifier", gd.identifierOf(s.id));
            so.put("price", s.price);
            so.put("sold", s.sold);
            sl.add(so);
        }
        o.put("slots", sl);
        return o;
    }

    public JSONArray bondsJson(AutoChessPlayerState p, boolean modeActiveOnly) {
        List<BondView> list = modeActiveOnly ? AutoChessBonds.modeActiveView(gd, state.modeId, p) : bondsAllOf(p.uid);
        JSONArray a = new JSONArray();
        for (BondView b : list) {
            a.add(b.toJson());
        }
        return a;
    }

    public JSONArray positionsJson(AutoChessPlayerState p) {
        JSONArray a = new JSONArray();
        for (int[] rc : boardTiles(p)) {
            Piece x = p.board.get(AutoChessPositions.tileKey(rc[0], rc[1]));
            if (x == null) {
                continue;
            }
            JSONObject o = new JSONObject();
            o.put("instId", x.instId);
            o.put("position", AutoChessPositions.encodeBoard(rc[0], rc[1]));
            o.put("direction", x.dir);
            o.put("chessType", 0);
            o.put("row", rc[0]);
            o.put("col", rc[1]);
            o.put("chessId", x.id);
            a.add(o);
        }
        for (int i = 0; i < p.hand.length; i++) {
            Piece x = p.hand[i];
            if (x == null || !"chess".equals(x.kind)) {
                continue;
            }
            JSONObject o = new JSONObject();
            o.put("instId", x.instId);
            o.put("position", AutoChessPositions.encodeHand(i));
            o.put("direction", x.dir);
            o.put("chessType", 0);
            o.put("handIndex", i);
            o.put("chessId", x.id);
            a.add(o);
        }
        return a;
    }

    // ── 内部：玩家校验 / 花费 / 获得 / 合成 / 库存 ────────────────────────────

    private AutoChessResult gatePrep(AutoChessPlayerState p) {
        if (state == null) {
            return AutoChessResult.fail(AutoChessResult.NOT_INITIALIZED, "未 init");
        }
        if (p == null) {
            return AutoChessResult.fail(AutoChessResult.UNKNOWN_PLAYER, "未知玩家");
        }
        if (state.ended || AutoChessMatchState.PHASE_RESULT.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.GAME_OVER, "对局已结束");
        }
        if (!p.alive) {
            return AutoChessResult.fail(AutoChessResult.ELIMINATED, "玩家已淘汰");
        }
        if (!AutoChessMatchState.PHASE_PREP.equals(state.phase)) {
            return AutoChessResult.fail(AutoChessResult.WRONG_PHASE, "当前阶段 " + state.phase + " 不可操作（需 PREP）");
        }
        if (p.ready) {
            return AutoChessResult.fail(AutoChessResult.WRONG_PHASE, "已就绪，不可操作");
        }
        return null;
    }

    private void spend(AutoChessPlayerState p, int amount) {
        int v = Math.max(0, amount);
        if (v > p.funds) {
            v = p.funds;
        }
        p.funds -= v;
        p.totalSpent += v;
        p.roundSpends += v;
        p.totalGold += v;
    }

    private int nextInstId() {
        int id = state.nextInstId++;
        if (id <= 0) {
            state.nextInstId = 2;
            id = 1;
        }
        return id;
    }

    private Piece newPiece(String kind, String id, int poolCopies) {
        Piece p = new Piece();
        p.instId = nextInstId();
        p.kind = kind;
        p.id = id;
        p.poolCopies = poolCopies;
        p.dir = AutoChessPositions.DEFAULT_DIR;
        return p;
    }

    /** 该棋是否被本局禁用（仅对可见池棋子有意义；被禁棋不在池中）。 */
    private boolean isChessBanned(String chessId) {
        String base = gd.baseIdOf(chessId);
        return state.bannedChess.contains(base) || state.bannedChess.contains(chessId);
    }

    private int returnCopies(AutoChessPlayerState p, Piece piece) {
        if (piece == null || !"chess".equals(piece.kind) || piece.poolCopies <= 0) {
            return 0;
        }
        String base = gd.baseIdOf(piece.id);
        int given = state.pool.give(base, piece.poolCopies);
        piece.poolCopies = 0;
        return given;
    }

    /** 普通持有数 + 1 是否凑成一次合成（同基础 id；精英不算）。 */
    private boolean completesChessMerge(AutoChessPlayerState p, String chessId) {
        JSONObject rec = gd.chess(chessId);
        if (rec == null || rec.getBooleanValue("isGolden")) {
            return false;
        }
        int need = gd.mergeCount(chessId);
        if (!(need > 1) || gd.goldenIdOf(chessId) == null) {
            return false;
        }
        return p.countNormalCopies(gd, gd.baseIdOf(chessId)) + 1 >= need;
    }

    /**
     * 获得一枚棋子（买入/奖励/效果）：从共享池取份数（普通 1、精英 3；overdraw 允许透支），
     * 凑满合成数则立即合成（精英落回被消耗的已部署棋子的格子；否则进手牌/暂存），否则入包。返回最终持有物。
     */
    private Piece acquireChess(AutoChessPlayerState p, String chessId, String source, boolean overdraw) {
        JSONObject rec = gd.chess(chessId);
        if (rec == null || isChessBanned(chessId)) {
            return null;
        }
        String base = gd.baseIdOf(chessId);
        boolean golden = gd.isGolden(chessId);
        int need = golden ? gd.goldenCopies() : 1;
        int taken = state.pool.take(base, need, overdraw);
        Piece piece = newPiece("chess", chessId, taken);
        p.roundGainedChess++;
        Piece owned = piece;
        if (!golden && completesChessMerge(p, chessId)) {
            Piece elite = mergeChess(p, base, piece);
            if (elite == null) {
                return null;
            }
            owned = elite;
        } else {
            p.stow(gd, piece, true);
        }
        // 2026-12-22：干员特质「获得时」(SERVER_GAIN) 加层（如 <获得时>【炎】【坚守】层数+2）
        try {
            applyGarrisonEvent(p, "SERVER_GAIN", owned);
        } catch (Exception ignore) {
        }
        return owned;
    }

    private static final class TileRef {
        int row;
        int col;
        int dir;
    }

    /** 合成：消耗 need 份普通（incoming 优先，再暂存/手牌/上阵阅读序）→ 精英；精英落回已部署副本格（部署序第一个合法格）否则进手牌。 */
    private Piece mergeChess(AutoChessPlayerState p, String baseId, Piece incoming) {
        int need = gd.mergeCount(baseId);
        String goldenId = gd.goldenIdOf(baseId);
        if (!(need > 1) || goldenId == null) {
            return null;
        }
        List<Loc> locs = chessLocations(p);
        List<Loc> consumed = new ArrayList<>();
        Loc inc = new Loc();
        inc.piece = incoming;
        inc.area = "new";
        consumed.add(inc);
        for (Loc l : locs) {
            if (consumed.size() >= need) {
                break;
            }
            if (!gd.isGolden(l.piece.id) && baseId.equals(gd.baseIdOf(l.piece.id))) {
                consumed.add(l);
            }
        }
        if (consumed.size() < need) {
            return null;
        }
        int copies = 0;
        List<Piece> items = new ArrayList<>();
        List<TileRef> deployed = new ArrayList<>();
        for (Loc l : consumed) {
            copies += Math.max(0, l.piece.poolCopies);
            if (!"new".equals(l.area)) {
                if ("board".equals(l.area)) {
                    TileRef t = new TileRef();
                    int[] rc = AutoChessPositions.parseTileKey(l.key);
                    t.row = rc[0];
                    t.col = rc[1];
                    t.dir = AutoChessPositions.normDir(l.piece.dir);
                    deployed.add(t);
                }
                p.detach(l);
            }
            for (Piece it : l.piece.items) {
                items.add(it);
            }
            l.piece.items.clear();
        }
        copies += state.pool.take(baseId, Math.max(0, gd.goldenCopies() - copies), true);
        Piece elite = newPiece("chess", goldenId, copies);
        // 精英继承最高售价覆盖（若高于表价）
        int table = gd.sellPrice(state.modeId, goldenId);
        int best = -1;
        for (Loc l : consumed) {
            if (l.piece.soldPrice >= 0 && l.piece.soldPrice > best) {
                best = l.piece.soldPrice;
            }
        }
        if (best > table) {
            elite.soldPrice = best;
        }
        // 落点：已部署副本的格子中，按部署序（列小优先、同列行大优先）第一个合法格
        deployed.sort((a, b) -> AutoChessPositions.compareDeployOrder(a.row, a.col, b.row, b.col));
        Map<String, String> deployMap = AutoChessPositions.buildDeployMap(gd.stage(state.stageId), "normal");
        boolean onBoard = false;
        String cls = AutoChessPositions.positionClass(gd.chess(goldenId));
        for (TileRef t : deployed) {
            if (AutoChessPositions.canPlace(deployMap, cls, t.row, t.col)) {
                elite.dir = t.dir;
                p.board.put(AutoChessPositions.tileKey(t.row, t.col), elite);
                onBoard = true;
                break;
            }
        }
        if (!onBoard) {
            p.stow(gd, elite, true);
        }
        for (Piece it : items) {
            p.stow(gd, it, true);
        }
        checkItemMerges(p);
        p.merges++;
        pushRewardOffer(p, "merge");
        return elite;
    }

    /** 合成消耗顺序：暂存 → 手牌（左→右，即索引 0..）→ 上阵（阅读序：行大在前、列小在前）。 */
    private List<Loc> chessLocations(AutoChessPlayerState p) {
        List<Loc> out = new ArrayList<>();
        for (int i = 0; i < p.stash.size(); i++) {
            Piece x = p.stash.get(i);
            if (x != null && "chess".equals(x.kind)) {
                Loc l = new Loc();
                l.piece = x;
                l.area = "stash";
                l.idx = i;
                out.add(l);
            }
        }
        for (int i = 0; i < p.hand.length; i++) {
            Piece x = p.hand[i];
            if (x != null && "chess".equals(x.kind)) {
                Loc l = new Loc();
                l.piece = x;
                l.area = "hand";
                l.idx = i;
                out.add(l);
            }
        }
        for (int[] rc : boardTiles(p)) {
            Piece x = p.board.get(AutoChessPositions.tileKey(rc[0], rc[1]));
            if (x != null && "chess".equals(x.kind)) {
                Loc l = new Loc();
                l.piece = x;
                l.area = "board";
                l.key = AutoChessPositions.tileKey(rc[0], rc[1]);
                out.add(l);
            }
        }
        return out;
    }

    /**
     * 合成后排队晋升奖励（免费 3 选 1）：{@code min(shopLevel + tierOffset, maxTier)} 阶、不重复、
     * 按 pool 的精确 tier 加权抽（可用时）逐档回退。消耗 rngShop。
     */
    private Offer pushRewardOffer(AutoChessPlayerState p, String source) {
        JSONObject eco = gd.config().getJSONObject("economy");
        JSONObject ro = eco == null ? null : eco.getJSONObject("rewardOffer");
        int count = ro != null && ro.get("count") instanceof Number ? Math.min(MAX_OFFER_SLOTS, Math.max(1, ro.getIntValue("count"))) : 3;
        int tierOffset = ro != null && ro.get("tierOffset") instanceof Number ? ro.getIntValue("tierOffset") : 1;
        int maxTier = ro != null && ro.get("maxTier") instanceof Number ? Math.max(1, ro.getIntValue("maxTier")) : 6;
        int price = ro != null && ro.get("price") instanceof Number ? Math.max(0, ro.getIntValue("price")) : 0;
        int t = Math.min(p.shop.level + tierOffset, maxTier);
        List<String> list = new ArrayList<>();
        AutoChessRng rng = AutoChessRng.fromState(state.rngShopState);
        for (int i = 0; i < count; i++) {
            String id = null;
            for (int tt = t; tt >= 1 && id == null; tt--) {
                final List<String> chosen = list;
                id = state.pool.roll(rng, t, tt, cid -> !chosen.contains(cid));
            }
            if (id != null) {
                list.add(id);
            }
        }
        state.rngShopState = rng.getState();
        if (list.isEmpty()) {
            return null;
        }
        Offer offer = new Offer();
        offer.tier = t;
        offer.source = source == null ? "merge" : source;
        offer.picks = 1;
        offer.taken = 0;
        offer.due = 0;
        for (String id : list) {
            OfferSlot s = new OfferSlot();
            s.kind = "chess";
            s.id = id;
            s.price = price;
            s.sold = false;
            offer.slots.add(s);
        }
        p.offers.add(offer);
        return offer;
    }

    // ── 道具：共享装备库存（SharedItemPool 的轻量实现，用于黄金对拍/买道具/合成） ──

    private int itemPoolNeed(String itemId) {
        return gd.isGolden(itemId) ? 2 : 1;
    }

    private int itemPoolCap(String itemId) {
        Integer c = gd.itemPoolCopies(state.modeId, itemId);
        return c == null ? -1 : c;
    }

    /** 持有量 = 所有玩家手牌/装备区/暂存/上阵/已装备里的同名基础道具（普通 1、金装 2）。 */
    private int itemPoolHeld(String itemId) {
        String base = gd.baseIdOf(itemId);
        int count = 0;
        for (AutoChessPlayerState p : state.players) {
            for (Piece x : p.hand) {
                count += countItem(x, base);
            }
            for (Piece x : p.temp) {
                count += countItem(x, base);
            }
            for (Piece x : p.stash) {
                count += countItem(x, base);
            }
            for (Piece x : p.board.values()) {
                count += countItem(x, base);
            }
        }
        return count;
    }

    private int countItem(Piece x, String base) {
        if (x == null) {
            return 0;
        }
        int n = 0;
        if ("item".equals(x.kind) && base.equals(gd.baseIdOf(x.id))) {
            n += itemPoolNeed(x.id);
        }
        for (Piece it : x.items) {
            if ("item".equals(it.kind) && base.equals(gd.baseIdOf(it.id))) {
                n += itemPoolNeed(it.id);
            }
        }
        return n;
    }

    /** 原始剩余（cap − held；无上限返回 Integer.MAX_VALUE）。 */
    private int itemPoolRawLeft(String itemId) {
        int cap = itemPoolCap(itemId);
        if (cap < 0) {
            return Integer.MAX_VALUE;
        }
        return cap - itemPoolHeld(itemId);
    }

    private int itemPoolLeft(String itemId) {
        int raw = itemPoolRawLeft(itemId);
        return raw == Integer.MAX_VALUE ? Integer.MAX_VALUE : Math.max(0, raw);
    }

    private boolean itemPoolCanGain(String itemId) {
        return itemPoolLeft(itemId) >= itemPoolNeed(itemId);
    }

    private void itemPoolOwe(String itemId, int copies) {
        int cap = itemPoolCap(itemId);
        if (copies <= 0 || cap < 0) {
            return;
        }
        String base = gd.baseIdOf(itemId);
        state.itemPoolDebt.merge(base, copies, Integer::sum);
    }

    private int itemPoolRepay(String itemId, int copies) {
        String base = gd.baseIdOf(itemId);
        Integer cur = state.itemPoolDebt.get(base);
        if (cur == null || cur <= 0 || copies <= 0) {
            return 0;
        }
        int k = Math.min(cur, copies);
        if (k >= cur) {
            state.itemPoolDebt.remove(base);
        } else {
            state.itemPoolDebt.put(base, cur - k);
        }
        return k;
    }

    private void releaseItemStock(Piece piece) {
        if (piece == null || !"item".equals(piece.kind)) {
            return;
        }
        itemPoolRepay(piece.id, itemPoolNeed(piece.id));
    }

    private boolean completesItemMerge(AutoChessPlayerState p, String itemId) {
        if (!gd.isItemMergeable(itemId)) {
            return false;
        }
        int need = gd.itemMergeCountOf(itemId);
        return itemLocations(p, itemId).size() + 1 >= need;
    }

    private static final class ItemLoc {
        Piece piece;
        String area;
        int idx = -1;
        Piece holder;
    }

    /** 同名道具位置：暂存 → 手牌 → 装备区（P1 装备）；顺序与上游 _itemLocations 近似（temp, hand, equipped）。 */
    private List<ItemLoc> itemLocations(AutoChessPlayerState p, String itemId) {
        List<ItemLoc> out = new ArrayList<>();
        for (int i = 0; i < p.temp.length; i++) {
            Piece x = p.temp[i];
            if (x != null && "item".equals(x.kind) && itemId.equals(x.id)) {
                ItemLoc l = new ItemLoc();
                l.piece = x;
                l.area = "temp";
                l.idx = i;
                out.add(l);
            }
        }
        for (int i = 0; i < p.hand.length; i++) {
            Piece x = p.hand[i];
            if (x != null && "item".equals(x.kind) && itemId.equals(x.id)) {
                ItemLoc l = new ItemLoc();
                l.piece = x;
                l.area = "hand";
                l.idx = i;
                out.add(l);
            }
        }
        for (Piece holder : p.allChess()) {
            for (Piece it : holder.items) {
                if ("item".equals(it.kind) && itemId.equals(it.id)) {
                    ItemLoc l = new ItemLoc();
                    l.piece = it;
                    l.area = "equipped";
                    l.holder = holder;
                    out.add(l);
                }
            }
        }
        return out;
    }

    /** 获得道具（买入/奖励/效果）：2 件同名可合成 → 金装；displayed 时对已展示卡不查库存并记欠账。 */
    private Piece acquireItem(AutoChessPlayerState p, String itemId, String source, boolean displayed) {
        JSONObject rec = gd.item(itemId);
        if (rec == null) {
            return null;
        }
        boolean equipHand = gd.equipHand();
        boolean unlimitedGift = !displayed && gd.garrisonGiftItems().contains(gd.baseIdOf(itemId));
        int leftBefore = itemPoolLeft(itemId);
        int need = itemPoolNeed(itemId);
        if (!unlimitedGift && !displayed && !itemPoolCanGain(itemId)) {
            return null;
        }
        Piece piece = newPiece("item", itemId, 0);
        Piece owned = piece;
        if (completesItemMerge(p, itemId)) {
            Piece golden = mergeItem(p, itemId, piece);
            if (golden == null) {
                return null;
            }
            owned = golden;
        } else {
            p.stow(gd, piece, true);
        }
        if (displayed && !unlimitedGift) {
            int shortfall = leftBefore == Integer.MAX_VALUE ? 0 : Math.max(0, need - leftBefore);
            if (shortfall > 0) {
                itemPoolOwe(itemId, shortfall);
            }
        }
        return owned;
    }

    /** 同名道具合成（2 合 1）：消耗 need 份 → 金装（进手牌/装备区）。 */
    private Piece mergeItem(AutoChessPlayerState p, String itemId, Piece incoming) {
        JSONObject rec = gd.item(itemId);
        if (rec == null) {
            return null;
        }
        int need = gd.itemMergeCountOf(itemId);
        String goldenId = gd.itemUpgradeOf(itemId);
        if (!(need > 1) || goldenId == null) {
            return null;
        }
        List<ItemLoc> locs = itemLocations(p, itemId);
        List<ItemLoc> consumed = new ArrayList<>();
        if (incoming != null) {
            ItemLoc inc = new ItemLoc();
            inc.piece = incoming;
            inc.area = "new";
            consumed.add(inc);
        }
        for (ItemLoc l : locs) {
            if (consumed.size() >= need) {
                break;
            }
            consumed.add(l);
        }
        if (consumed.size() < need) {
            return null;
        }
        for (ItemLoc l : consumed) {
            if (!"new".equals(l.area)) {
                if ("temp".equals(l.area)) {
                    p.temp[l.idx] = null;
                } else if ("hand".equals(l.area)) {
                    p.hand[l.idx] = null;
                } else if ("equipped".equals(l.area) && l.holder != null) {
                    l.holder.items.remove(l.piece);
                }
                releaseItemStock(l.piece);
            }
        }
        Piece golden = newPiece("item", goldenId, 0);
        p.stow(gd, golden, true);
        p.itemMerges++;
        return golden;
    }

    /** 自动合并所有可合成的同名普通道具（手牌/装备区/已装备；上限按库存规模）。 */
    private void checkItemMerges(AutoChessPlayerState p) {
        int limit = p.hand.length + p.temp.length + p.stash.size() + p.allChess().size() * 2 + 4;
        for (int guard = 0; guard < limit; guard++) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Piece x : p.temp) {
                scanItem(x, counts);
            }
            for (Piece x : p.hand) {
                scanItem(x, counts);
            }
            for (Piece x : p.stash) {
                scanItem(x, counts);
            }
            for (Piece holder : p.allChess()) {
                for (Piece it : holder.items) {
                    scanItem(it, counts);
                }
            }
            boolean did = false;
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                String id = e.getKey();
                int need = gd.itemMergeCountOf(id);
                if (e.getValue() >= need) {
                    if (mergeItem(p, id, null) != null) {
                        did = true;
                    }
                    break;
                }
            }
            if (!did) {
                return;
            }
        }
    }

    private void scanItem(Piece x, Map<String, Integer> counts) {
        if (x != null && "item".equals(x.kind) && gd.isItemMergeable(x.id)) {
            counts.merge(x.id, 1, Integer::sum);
        }
    }

    // ── 调试/诊断 ────────────────────────────────────────────────────────────

    /** 游戏状态摘要（不包含全部持有物）。 */
    public JSONObject summary() {
        JSONObject o = new JSONObject();
        if (state == null) {
            o.put("initialized", false);
            return o;
        }
        o.put("initialized", true);
        o.put("teamId", state.teamId);
        o.put("modeId", state.modeId);
        o.put("stageId", state.stageId);
        o.put("bossId", state.bossId);
        o.put("hiddenBossId", state.hiddenBossId);
        o.put("seed", state.seed);
        o.put("round", state.round);
        o.put("phase", state.phase);
        o.put("ended", state.ended);
        o.put("roundIsBoss", state.roundIsBoss);
        o.put("roundIsHidden", state.roundIsHidden);
        o.put("roundBossId", state.roundBossId);
        o.put("roundBossHp", state.roundBossHp);
        o.put("roundBossHpRemaining", state.roundBossHpRemaining);
        o.put("bossDefeated", state.bossDefeated);
        o.put("bossBaselineDefeated", state.bossBaselineDefeated);
        o.put("hiddenReached", state.hiddenReached);
        o.put("hiddenCleared", state.hiddenCleared);
        o.put("teamLp", state.teamLp());
        o.put("aliveCount", state.aliveCount());
        o.put("disabledBonds", new JSONArray(new ArrayList<>(state.disabledBonds)));
        o.put("staticInactiveBonds", new JSONArray(new ArrayList<>(state.staticInactiveBonds)));
        o.put("bannedChessCount", state.bannedChess.size());
        o.put("poolTotalLeft", state.pool.totalLeft());
        JSONArray ps = new JSONArray();
        for (AutoChessPlayerState p : state.players) {
            JSONObject po = new JSONObject();
            po.put("uid", p.uid);
            po.put("index", p.index);
            po.put("bandId", p.bandId);
            po.put("lp", p.lp);
            po.put("alive", p.alive);
            po.put("funds", p.funds);
            po.put("shopLevel", p.shop.level);
            po.put("upgradePrice", p.shop.upgradePrice);
            po.put("refreshSeq", p.shop.refreshSeq);
            po.put("hand", p.handCount());
            po.put("board", p.deployCount());
            po.put("offers", p.offers.size());
            po.put("winStreak", p.winStreak);
            po.put("loseStreak", p.loseStreak);
            po.put("battleReported", p.battle != null && p.battle.reported);
            ps.add(po);
        }
        o.put("players", ps);
        if (state.result != null) {
            o.put("result", state.result);
        }
        return o;
    }
}
