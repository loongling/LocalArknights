package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessWaves.RoundEnemy;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessWaves.Setup;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 一局卫戍协议（规程）的权威状态：模式/关卡/Boss/种子/回合/阶段/玩家/共享池/禁用/回合敌人/结果。
 *
 * <p>可完整序列化（{@link #toJson()} / {@link #fromJson(JSONObject)}），供 lead 存内存/DB/重连恢复；
 * 反序列化后配合 {@code AutoChessRules.fromJson(dataDir, json)} 即可续跑。
 *
 * <p><b>阶段 phase</b>（字符串，映射见文档）：
 * <ul>
 *   <li>{@code "LOBBY"}：init 后、startRound 前（round=0）。</li>
 *   <li>{@code "PREP"}：准备期（startRound 之后；可买/卖/刷新/升级/布阵）。</li>
 *   <li>{@code "BATTLE"}：战斗期（{@code beginBattle(uid)} / {@code endPrep(uid)} 后；只接受 311/313 上报）。</li>
 *   <li>{@code "SETTLE"}：结算瞬间（内部）。</li>
 *   <li>{@code "RESULT"}：对局结束（{@link #result} 非空）。</li>
 * </ul>
 * 为兼容 lead 的调用顺序（不一定调用 {@code beginBattle}），{@code reportBattle} 在 PREP 或 BATTLE 阶段都接受；
 * {@code finishRound} 在 PREP/BATTLE 都接受。
 */
public final class AutoChessMatchState {
    public static final String PHASE_LOBBY = "LOBBY";
    public static final String PHASE_PREP = "PREP";
    public static final String PHASE_BATTLE = "BATTLE";
    public static final String PHASE_SETTLE = "SETTLE";
    public static final String PHASE_RESULT = "RESULT";

    public String teamId = "";
    public String modeId = "";
    public String stageId = "";
    /** 最终攻势（r14）Boss；未定 = null/空。 */
    public String bossId;
    /** 隐秘核心（r15）Boss；无 = null/空。 */
    public String hiddenBossId;
    /** 本回合生效的 Boss id（普通回合 null；Boss 回合 = bossId；隐秘回合 = hiddenBossId）。 */
    public String roundBossId;
    public long seed;
    public int round = 0;
    public String phase = PHASE_LOBBY;
    public int lastRound;
    public int bossRound;
    /** 0 = 无隐藏回合。 */
    public int hiddenRound;
    public String difficulty = "NORMAL";
    public int playerCount = 0;

    public List<AutoChessPlayerState> players = new ArrayList<>();

    // ── 禁用 / 池 ────────────────────────────────────────────────────────────
    /** 本局随机禁用的盟约（drawn；外部计划传入或引擎抽取）。 */
    public List<String> disabledBonds = new ArrayList<>();
    /** 模式静态关闭的盟约（mode.inactiveBondIds ∩ bonds）。 */
    public List<String> staticInactiveBonds = new ArrayList<>();
    /** 被禁用的基础棋子（visibleChess 中 bondsExclude 者）。 */
    public List<String> bannedChess = new ArrayList<>();
    /** 额外禁敌 key（外部计划 bannedEnemyKeys ∪ mode.inactiveEnemyKeys；影响 pick 的 SPECIAL 过滤）。 */
    public List<String> bannedEnemyKeys = new ArrayList<>();
    /** 单人规程：核心盟约分两组（[group0, group1]），picked = -1 未选；联机为空。 */
    public List<List<String>> bondChoiceGroups = new ArrayList<>();
    public int bondGroupPicked = -1;
    /** 单人规程：附加盟约抽样（每个核心选项组都附带；未选组前 disabledBonds 仅含这些 addon）。 */
    public List<String> bondAddonBonds = new ArrayList<>();

    /** 共享有限棋池。 */
    public AutoChessPool pool = new AutoChessPool();
    /** 共享道具池欠账（baseItemId → copies；已展示卡透支后记欠，离开对局时先还；P1 装备系统仍用于道具位库存门控）。 */
    public Map<String, Integer> itemPoolDebt = new java.util.LinkedHashMap<>();
    /** rngShop 内部状态（uint32；续跑/重连用）。 */
    public long rngShopState;

    // ── 开局计划 / 回合敌人 ──────────────────────────────────────────────────
    public Setup setup = new Setup();
    /** 当前回合敌人组（startRound 时按 round 生成；302 f5 兜底 / 303 对照用）。 */
    public List<RoundEnemy> roundEnemies = new ArrayList<>();
    /** 当前回合敌人类型序号（1..9；startRound 时写入）。 */
    public int roundEnemyType = 1;
    /** 当前回合波次模板 id（诊断用）。 */
    public String roundWaveTemplateId = "";
    public boolean roundIsBoss = false;
    public boolean roundIsHidden = false;
    public boolean roundIsSpPrepare = false;

    /** Boss 回合开战时共享血池（= bloodByMode[mode] × 存活人数）。 */
    public int roundBossHp = 0;
    /** 共享 Boss 血池当前剩余（被上报的 bossHp/bossDamage 扣减）。 */
    public int roundBossHpRemaining = 0;
    /** 本回合 Boss 是否已被击败。 */
    public boolean bossDefeated = false;
    /** 本回合已计入的 Boss 加时秒数（同一场团队战多个 311 上报时避免重复扣加时；max 累积）。 */
    public int bossOvertimeApplied = 0;
    /** 最终攻势（r14）Boss 是否已被击败（隐藏回合的胜负基线）。 */
    public boolean bossBaselineDefeated = false;
    /** 是否进入过隐秘核心（r15）。 */
    public boolean hiddenReached = false;
    /** 隐秘核心是否已通关。 */
    public boolean hiddenCleared = false;
    /**
     * 隐秘核心解锁的外部覆盖（P1：层数效果未实现，默认按 activatedLayers >= hiddenCore 阈值判定，层数 0 → 不解锁）。
     * lead 可按实机/规则把 {@code hiddenUnlocked=true} 强制进入隐藏回合。
     */
    public boolean hiddenUnlocked = false;

    // ── 结果 ─────────────────────────────────────────────────────────────────
    public boolean ended = false;
    /** 对局结果（RESULT 后非空）：{success, victory, hiddenCleared, roundsPassed, reason, round, teamLp, aliveCount, players[...], bossId, hiddenBossId, bossDefeated, hiddenReached}。 */
    public JSONObject result;
    /** 下一个实例 id（instId 分配器；重连后继续递增）。 */
    public int nextInstId = 1;

    // ── 查询 ─────────────────────────────────────────────────────────────────

    public AutoChessPlayerState player(String uid) {
        if (uid == null) {
            return null;
        }
        for (AutoChessPlayerState p : players) {
            if (uid.equals(p.uid)) {
                return p;
            }
        }
        return null;
    }

    /** 按官方 uidIndex（1-based）查玩家。 */
    public AutoChessPlayerState playerByIndex(int uidIndex) {
        for (AutoChessPlayerState p : players) {
            if (p.index == uidIndex) {
                return p;
            }
        }
        return null;
    }

    public List<AutoChessPlayerState> alivePlayers() {
        List<AutoChessPlayerState> out = new ArrayList<>();
        for (AutoChessPlayerState p : players) {
            if (p.alive) {
                out.add(p);
            }
        }
        return out;
    }

    public int aliveCount() {
        int n = 0;
        for (AutoChessPlayerState p : players) {
            if (p.alive) {
                n++;
            }
        }
        return n;
    }

    public int teamLp() {
        int n = 0;
        for (AutoChessPlayerState p : players) {
            if (p.alive) {
                n += Math.max(0, p.lp);
            }
        }
        return n;
    }

    /** 玩家排序：按 index 升序（保持 players 列表同序）。 */
    public void sortPlayers() {
        players.sort((a, b) -> Integer.compare(a.index, b.index));
    }

    // ── 快照 ─────────────────────────────────────────────────────────────────

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        o.put("schema", 1);
        o.put("teamId", teamId);
        o.put("modeId", modeId);
        o.put("stageId", stageId);
        o.put("bossId", bossId);
        o.put("hiddenBossId", hiddenBossId);
        o.put("roundBossId", roundBossId);
        o.put("seed", seed);
        o.put("round", round);
        o.put("phase", phase);
        o.put("lastRound", lastRound);
        o.put("bossRound", bossRound);
        o.put("hiddenRound", hiddenRound);
        o.put("difficulty", difficulty);
        o.put("playerCount", playerCount);
        JSONArray ps = new JSONArray();
        for (AutoChessPlayerState p : players) {
            ps.add(p.toJson());
        }
        o.put("players", ps);
        o.put("disabledBonds", new JSONArray(new ArrayList<>(disabledBonds)));
        o.put("staticInactiveBonds", new JSONArray(new ArrayList<>(staticInactiveBonds)));
        o.put("bannedChess", new JSONArray(new ArrayList<>(bannedChess)));
        o.put("bannedEnemyKeys", new JSONArray(new ArrayList<>(bannedEnemyKeys)));
        JSONArray bg = new JSONArray();
        for (List<String> g : bondChoiceGroups) {
            bg.add(new JSONArray(new ArrayList<>(g)));
        }
        o.put("bondChoiceGroups", bg);
        o.put("bondGroupPicked", bondGroupPicked);
        o.put("bondAddonBonds", new JSONArray(new ArrayList<>(bondAddonBonds)));
        o.put("pool", pool.toJson());
        JSONObject debt = new JSONObject();
        for (Map.Entry<String, Integer> e : itemPoolDebt.entrySet()) {
            debt.put(e.getKey(), e.getValue());
        }
        o.put("itemPoolDebt", debt);
        o.put("rngShopState", rngShopState);
        o.put("setup", setup.toJson());
        JSONArray re = new JSONArray();
        for (RoundEnemy e : roundEnemies) {
            re.add(e.toJson());
        }
        o.put("roundEnemies", re);
        o.put("roundEnemyType", roundEnemyType);
        o.put("roundWaveTemplateId", roundWaveTemplateId);
        o.put("roundIsBoss", roundIsBoss);
        o.put("roundIsHidden", roundIsHidden);
        o.put("roundIsSpPrepare", roundIsSpPrepare);
        o.put("roundBossHp", roundBossHp);
        o.put("roundBossHpRemaining", roundBossHpRemaining);
        o.put("bossDefeated", bossDefeated);
        o.put("bossOvertimeApplied", bossOvertimeApplied);
        o.put("bossBaselineDefeated", bossBaselineDefeated);
        o.put("hiddenReached", hiddenReached);
        o.put("hiddenCleared", hiddenCleared);
        o.put("hiddenUnlocked", hiddenUnlocked);
        o.put("ended", ended);
        if (result != null) {
            o.put("result", result);
        }
        o.put("nextInstId", nextInstId);
        return o;
    }

    public static AutoChessMatchState fromJson(JSONObject o, int benchSize, int tempSize) {
        AutoChessMatchState s = new AutoChessMatchState();
        if (o == null) {
            return s;
        }
        s.teamId = o.getString("teamId") == null ? "" : o.getString("teamId");
        s.modeId = o.getString("modeId") == null ? "" : o.getString("modeId");
        s.stageId = o.getString("stageId") == null ? "" : o.getString("stageId");
        s.bossId = o.getString("bossId");
        s.hiddenBossId = o.getString("hiddenBossId");
        s.roundBossId = o.getString("roundBossId");
        s.seed = o.getLongValue("seed");
        s.round = o.getIntValue("round");
        s.phase = o.getString("phase") == null ? PHASE_LOBBY : o.getString("phase");
        s.lastRound = o.getIntValue("lastRound");
        s.bossRound = o.getIntValue("bossRound");
        s.hiddenRound = o.getIntValue("hiddenRound");
        s.difficulty = o.getString("difficulty") == null ? "NORMAL" : o.getString("difficulty");
        s.playerCount = o.getIntValue("playerCount");
        s.players = new ArrayList<>();
        JSONArray ps = o.getJSONArray("players");
        if (ps != null) {
            for (int i = 0; i < ps.size(); i++) {
                s.players.add(AutoChessPlayerState.fromJson(ps.getJSONObject(i), benchSize, tempSize));
            }
        }
        s.disabledBonds = strList(o.getJSONArray("disabledBonds"));
        s.staticInactiveBonds = strList(o.getJSONArray("staticInactiveBonds"));
        s.bannedChess = strList(o.getJSONArray("bannedChess"));
        s.bannedEnemyKeys = strList(o.getJSONArray("bannedEnemyKeys"));
        s.bondChoiceGroups = new ArrayList<>();
        JSONArray bg = o.getJSONArray("bondChoiceGroups");
        if (bg != null) {
            for (int i = 0; i < bg.size(); i++) {
                s.bondChoiceGroups.add(strList(bg.getJSONArray(i)));
            }
        }
        s.bondGroupPicked = o.containsKey("bondGroupPicked") ? o.getIntValue("bondGroupPicked") : -1;
        s.bondAddonBonds = strList(o.getJSONArray("bondAddonBonds"));
        s.pool = AutoChessPool.fromJson(o.getJSONObject("pool"));
        s.itemPoolDebt = new java.util.LinkedHashMap<>();
        JSONObject debt = o.getJSONObject("itemPoolDebt");
        if (debt != null) {
            for (String k : debt.keySet()) {
                if (debt.get(k) instanceof Number) {
                    s.itemPoolDebt.put(k, debt.getIntValue(k));
                }
            }
        }
        s.rngShopState = o.getLongValue("rngShopState");
        s.setup = Setup.fromJson(o.getJSONObject("setup"));
        s.roundEnemies = new ArrayList<>();
        JSONArray re = o.getJSONArray("roundEnemies");
        if (re != null) {
            for (int i = 0; i < re.size(); i++) {
                s.roundEnemies.add(RoundEnemy.fromJson(re.getJSONObject(i)));
            }
        }
        s.roundEnemyType = o.containsKey("roundEnemyType") ? o.getIntValue("roundEnemyType") : 1;
        s.roundWaveTemplateId = o.getString("roundWaveTemplateId") == null ? "" : o.getString("roundWaveTemplateId");
        s.roundIsBoss = o.getBooleanValue("roundIsBoss");
        s.roundIsHidden = o.getBooleanValue("roundIsHidden");
        s.roundIsSpPrepare = o.getBooleanValue("roundIsSpPrepare");
        s.roundBossHp = o.getIntValue("roundBossHp");
        s.roundBossHpRemaining = o.getIntValue("roundBossHpRemaining");
        s.bossDefeated = o.getBooleanValue("bossDefeated");
        s.bossOvertimeApplied = o.getIntValue("bossOvertimeApplied");
        s.bossBaselineDefeated = o.getBooleanValue("bossBaselineDefeated");
        s.hiddenReached = o.getBooleanValue("hiddenReached");
        s.hiddenCleared = o.getBooleanValue("hiddenCleared");
        s.hiddenUnlocked = o.getBooleanValue("hiddenUnlocked");
        s.ended = o.getBooleanValue("ended");
        s.result = o.getJSONObject("result");
        s.nextInstId = o.containsKey("nextInstId") ? o.getIntValue("nextInstId") : 1;
        return s;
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
}
