package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.BondView;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState.Piece;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 *
 * <p>计数模式（{@code bonds.json.countMode}）：
 * <ul>
 *   <li>{@code BOARD}：上阵不同基础干员数（同干员普通/精英只算 1 个）。</li>
 *   <li>{@code BOARD_AND_DECK}：上阵 + 手牌（整备区；装备区/暂存不算）去重基础干员数（远见/奇迹/投资人）。</li>
 *   <li>{@code BOARD_ALL_CHESS}（或 {@code thresholdTemplate=count_threshold_upward_golden}）：上阵精英干员数（含重复）。</li>
 * </ul>
 * 激活：{@code tier >= 1} 且该盟约未被该模式静态禁用（{@code mode.inactiveBondIds} / 不在 {@code mode.activeBondIds}）。
 * 特殊：调和（maniShip，核心盟约在场时全员 +1，[ASSUMED] 总量 +1）；助力（deputShip）高档按“不同名或不同精英态”计数。
 *
 * <p><b>MVP 边界</b>：装备授予盟约（变形同构体 canGiveBond/giveBondId）与层数效果未实现（P1/TODO）；层数只透传
 * {@code player.layers}（默认 0）。{@link #compute(AutoChessData, String, AutoChessPlayerState)} 返回 <b>全部 26 条</b>
 * （含模式关闭的，{@code off=true}，供 26 条线格式/视图判断）；{@link #modeActive} 过滤出该模式实际展示的条数
 * （funny 18 / normal 26）。
 */
public final class AutoChessBonds {
    public static final String HARMONY_BOND = "maniShip";
    public static final String DEPUTY_BOND = "deputShip";

    private AutoChessBonds() {
    }

    /** 某棋子的盟约（自身 bonds；装备授予 P1 未实现）。 */
    public static List<String> pieceBonds(AutoChessData gd, Piece piece) {
        List<String> out = new ArrayList<>();
        JSONObject c = gd.chess(piece.id);
        if (c != null) {
            JSONArray arr = c.getJSONArray("bonds");
            if (arr != null) {
                for (int i = 0; i < arr.size(); i++) {
                    String b = arr.getString(i);
                    if (b != null && gd.bond(b) != null && !out.contains(b)) {
                        out.add(b);
                    }
                }
            }
        }
        // TODO(P1): 装备授予盟约（items.canGiveBond + items.giveBondId 变形同构体组合）。
        return out;
    }

    /** 该模式实际生效的盟约集合：{@code mode.activeBondIds}（缺省 = 全部）− {@code mode.inactiveBondIds}。 */
    public static Set<String> modeActiveBonds(AutoChessData gd, String modeId) {
        Set<String> inactive = gd.inactiveBonds(modeId);
        JSONObject m = gd.mode(modeId);
        JSONArray active = m == null ? null : m.getJSONArray("activeBondIds");
        Set<String> out = new HashSet<>();
        if (active != null) {
            for (int i = 0; i < active.size(); i++) {
                String b = active.getString(i);
                if (b != null && !inactive.contains(b) && gd.bond(b) != null) {
                    out.add(b);
                }
            }
        } else {
            for (String b : gd.bondIds()) {
                if (!inactive.contains(b)) {
                    out.add(b);
                }
            }
        }
        return out;
    }

    /** 盟约阈值（升序）：{@code thresholds}，缺省 {@code [activeCount]}，再缺省 {@code [2]}。 */
    public static int[] thresholdsOf(JSONObject bond) {
        if (bond != null) {
            JSONArray a = bond.getJSONArray("thresholds");
            if (a != null && !a.isEmpty()) {
                List<Integer> l = new ArrayList<>();
                for (int i = 0; i < a.size(); i++) {
                    if (a.get(i) instanceof Number) {
                        l.add(a.getIntValue(i));
                    }
                }
                if (!l.isEmpty()) {
                    l.sort(Integer::compareTo);
                    int[] out = new int[l.size()];
                    for (int i = 0; i < out.length; i++) {
                        out[i] = l.get(i);
                    }
                    return out;
                }
            }
            if (bond.get("activeCount") instanceof Number) {
                return new int[]{bond.getIntValue("activeCount")};
            }
        }
        return new int[]{2};
    }

    /** 成员数 → 档位（向下计数型：1 ≤ count ≤ maxCount 时档位 1；其余按阈值逐档累加）。 */
    public static int tierFor(JSONObject bond, int count) {
        int[] th = thresholdsOf(bond);
        if (bond != null && "count_threshold_downward".equals(bond.getString("thresholdTemplate"))) {
            int max = bond.get("maxCount") instanceof Number ? bond.getIntValue("maxCount") : th[0];
            return count >= th[0] && count <= max ? 1 : 0;
        }
        int t = 0;
        for (int n : th) {
            if (count >= n) {
                t++;
            }
        }
        return t;
    }

    private static final class Membership {
        final Map<String, Set<String>> onBoard = new HashMap<>();
        final Map<String, Set<String>> onBoardVariant = new HashMap<>();
        final Map<String, Set<String>> inHand = new HashMap<>();
        int goldenOnBoard = 0;

        void add(Map<String, Set<String>> m, String bond, String key) {
            m.computeIfAbsent(bond, k -> new HashSet<>()).add(key);
        }
    }

    private static Membership membership(AutoChessData gd, AutoChessPlayerState ps) {
        Membership mem = new Membership();
        for (Piece p : ps.board.values()) {
            if (p == null || !p.isChess()) {
                continue;
            }
            String base = gd.baseIdOf(p.id);
            boolean golden = gd.isGolden(p.id);
            if (golden) {
                mem.goldenOnBoard++;
            }
            for (String b : pieceBonds(gd, p)) {
                mem.add(mem.onBoard, b, base);
                mem.add(mem.onBoardVariant, b, base + "|" + (golden ? "1" : "0"));
            }
        }
        for (Piece p : ps.hand) {
            if (p == null || !p.isChess()) {
                continue;
            }
            String base = gd.baseIdOf(p.id);
            for (String b : pieceBonds(gd, p)) {
                mem.add(mem.inHand, b, base);
            }
        }
        return mem;
    }

    private static int rawCount(AutoChessData gd, String id, Membership mem, AutoChessPlayerState ps) {
        JSONObject bond = gd.bond(id);
        int count;
        if (bond != null && ("BOARD_ALL_CHESS".equals(bond.getString("countMode"))
                || "count_threshold_upward_golden".equals(bond.getString("thresholdTemplate")))) {
            count = mem.goldenOnBoard;
        } else if (bond != null && "BOARD_AND_DECK".equals(bond.getString("countMode"))) {
            Set<String> s = new HashSet<>();
            Set<String> ob = mem.onBoard.get(id);
            if (ob != null) {
                s.addAll(ob);
            }
            Set<String> ih = mem.inHand.get(id);
            if (ih != null) {
                s.addAll(ih);
            }
            count = s.size();
        } else {
            Set<String> ob = mem.onBoard.get(id);
            count = ob == null ? 0 : ob.size();
        }
        Integer bonus = ps.bondCountBonus.get(id);
        return Math.max(0, count + (bonus == null ? 0 : bonus));
    }

    private static int layersIn(AutoChessData gd, AutoChessPlayerState ps, String id) {
        JSONObject bond = gd.bond(id);
        if (gd.regulationLayers() && bond != null && bond.getBooleanValue("noStack")) {
            return 0;
        }
        Integer v = ps.layers.get(id);
        return v != null && v > 0 ? v : 0;
    }

    /** 临时层数（stackTmpCnt；进入下个休整期由 startRound 清空）。 */
    private static int tmpLayersIn(AutoChessData gd, AutoChessPlayerState ps, String id) {
        JSONObject bond = gd.bond(id);
        if (gd.regulationLayers() && bond != null && bond.getBooleanValue("noStack")) {
            return 0;
        }
        Integer v = ps.tmpLayers == null ? null : ps.tmpLayers.get(id);
        return v != null && v > 0 ? v : 0;
    }

    /**
     * 计算全部盟约状态（按 {@link AutoChessData#bondIds()} 顺序，26 条）。
     * 同时写回 {@code ps.bonds}；返回同一列表。
     */
    public static List<BondView> compute(AutoChessData gd, String modeId, AutoChessPlayerState ps) {
        Set<String> modeActive = modeActiveBonds(gd, modeId);
        Set<String> inactive = gd.inactiveBonds(modeId);
        Membership mem = membership(gd, ps);

        // 1) 原始计数（全部盟约；模式关闭的也计算 charCnt，供 26 条线格式/视图）
        Map<String, Integer> raw = new LinkedHashMap<>();
        for (String id : gd.bondIds()) {
            raw.put(id, rawCount(gd, id, mem, ps));
        }
        // 2) 调和：maniShip 激活时，已有 ≥1 名真实在场成员的核心盟约 +1（[ASSUMED] 总量 +1）
        JSONObject harmonyBond = gd.bond(HARMONY_BOND);
        boolean harmonyActive = harmonyBond != null && modeActive.contains(HARMONY_BOND)
                && tierFor(harmonyBond, raw.getOrDefault(HARMONY_BOND, 0)) >= 1;

        List<BondView> out = new ArrayList<>();
        for (String id : gd.bondIds()) {
            JSONObject bond = gd.bond(id);
            if (bond == null) {
                continue;
            }
            int rawCnt = raw.getOrDefault(id, 0);
            int harmonyBonus = 0;
            if (harmonyActive && bond.getBooleanValue("isCore") && rawCnt >= 1) {
                // “已有 ≥1 名真实在场成员”：用上阵集合（不含手牌）判定
                Set<String> onBoard = mem.onBoard.get(id);
                if (onBoard != null && !onBoard.isEmpty()) {
                    harmonyBonus = 1;
                }
            }
            int count = rawCnt + harmonyBonus;
            int tier = tierFor(bond, count);
            if (DEPUTY_BOND.equals(id) && tier >= 1) {
                // 助力：高档按“不同名或不同精英态”的在场数
                int variants = (mem.onBoardVariant.get(id) == null ? 0 : mem.onBoardVariant.get(id).size())
                        + ps.bondCountBonus.getOrDefault(id, 0);
                int[] th = thresholdsOf(bond);
                int t = 1;
                for (int i = 1; i < th.length; i++) {
                    if (variants >= th[i]) {
                        t = i + 1;
                    }
                }
                tier = t;
            }
            boolean off = inactive.contains(id) || !modeActive.contains(id);
            BondView v = new BondView();
            v.bondId = id;
            v.bondIdentifier = bond.get("identifier") instanceof Number ? bond.getIntValue("identifier") : 0;
            v.charCnt = count;
            v.tier = tier;
            v.isActive = tier >= 1 && !off;
            // 2026-12-20：层数由客户端战斗计算并经 339 SelfBattleAddBondUp 上报（永久/临时），
            // 服务端只保存并广播（stackPersistCnt / stackTmpCnt）；layers = 永久 + 临时（总数）。
            int persist = layersIn(gd, ps, id);
            int tmp = tmpLayersIn(gd, ps, id);
            v.stackPersistCnt = persist;
            v.stackTmpCnt = tmp;
            v.layers = persist + tmp;
            v.harmony = harmonyBonus;
            v.off = off;
            out.add(v);
        }
        ps.bonds = out;
        return out;
    }

    /** 该模式实际生效的盟约视图（funny 18 / normal 26；302 f7 / 306 bonds 的条数口径）。 */
    public static List<BondView> modeActiveView(AutoChessData gd, String modeId, AutoChessPlayerState ps) {
        if (ps.bonds == null || ps.bonds.isEmpty()) {
            compute(gd, modeId, ps);
        }
        Set<String> modeActive = modeActiveBonds(gd, modeId);
        List<BondView> out = new ArrayList<>();
        for (BondView b : ps.bonds) {
            if (modeActive.contains(b.bondId)) {
                out.add(b);
            }
        }
        return out;
    }

    /** Σ 已激活盟约的层数（隐秘核心解锁判定用；MVP 层数默认 0 → 0）。 */
    public static int activatedLayers() {
        return 0;
    }

    /** Σ 已激活盟约的层数（从已算好的 bonds 视图）。 */
    public static int activatedLayers(List<BondView> bonds) {
        int n = 0;
        if (bonds != null) {
            for (BondView b : bonds) {
                if (b.isActive) {
                    n += b.layers;
                }
            }
        }
        return n;
    }
}
