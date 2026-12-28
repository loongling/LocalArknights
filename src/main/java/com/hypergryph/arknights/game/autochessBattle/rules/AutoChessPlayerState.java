package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPositions.PosUnit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个玩家的权威准备期状态（LP/资金/商店/手牌/装备区/上阵/羁绊/战斗结果/连胜/统计）。
 *
 * （{@link #toJson()} / {@link #fromJson(JSONObject)}）。坐标与槽位约定见 {@link AutoChessPositions}。
 *
 * <p><b>uidIndex</b> 采用官方 302/306 的 <b>1-based</b> 编号（lead 6001 房间的 uidIndex 原样传入）；
 * 上游内部 seat 为 0-based = {@code index - 1}（见 {@link #seat0()}）。
 */
public final class AutoChessPlayerState {
    // ── 身份 ─────────────────────────────────────────────────────────────────
    public String uid = "";
    /** 官方 uidIndex（1-based；302 的 playerIndex）。 */
    public int index;
    public String nickname = "";
    public String bandId = "";

    // ── 生命 / 状态 ──────────────────────────────────────────────────────────
    /** 目标生命（= LP；302 hp / 310 hp）。 */
    public int lp;
    public boolean alive = true;
    /** 被淘汰的回合（0 = 未淘汰）。 */
    public int eliminatedRound = 0;
    public boolean ready = false;

    // ── 资金 / 商店 ──────────────────────────────────────────────────────────
    public int funds = 0;
    /** 下回合一次性额外资金（见钱眼开玩偶等）。 */
    public int pendingFunds = 0;
    /** 每回合开始持续额外资金（精打细算玩偶等；不随回合清零）。 */
    public int perRoundIncomeBonus = 0;
    /** 延迟生效的装备升级：每项 = [itemInstId, charInstId]（博士投影 5_04_a：下回合开始销毁装备并晋升携带者）。 */
    public List<int[]> delayedUpgrades = new ArrayList<>();
    public Shop shop = new Shop();
    /** 待选奖励（晋升 3 选 1 / 道具补给等；非空即 isSpecialGoods=COMB）。 */
    public List<Offer> offers = new ArrayList<>();

    // ── 持有物 ───────────────────────────────────────────────────────────────
    /** 常规手牌（右→左填；规程 equipHand 时只放干员/召唤物）。长度 = benchSize（10）。 */
    public Piece[] hand = new Piece[10];
    /** 装备区 / 暂存（规程 equipHand：temp[0..4] 为装备行；多出的进 stash）。长度 = tempSize（5）。 */
    public Piece[] temp = new Piece[5];
    /** 隐藏溢出暂存（超出 temp 的强制获得/回收物；休整期结束时结算，MVP 仅保存/销毁）。 */
    public List<Piece> stash = new ArrayList<>();
    /** 上阵棋子：key = "row,col"（棋盘阅读序/合并顺序工具见 AutoChessPositions）。 */
    public Map<String, Piece> board = new LinkedHashMap<>();

    // ── 羁绊 / 层数 ──────────────────────────────────────────────────────────
    /** 由 {@link AutoChessBonds} 计算出的盟约状态（按 identifier 升序，26 条）。 */
    public List<BondView> bonds = new ArrayList<>();
    /** 持久层数（bondId → layers；层数来源/效果 P1）。 */
    public Map<String, Integer> layers = new LinkedHashMap<>();
    /** 临时层数（bondId → stackTmpCnt；2026-12-20：客户端 339 SelfBattleAddBondUp isTemp=1 上报；下个休整期清空）。 */
    public Map<String, Integer> tmpLayers = new LinkedHashMap<>();
    /** 层数里程碑已触发进度（key = bondId#index → every 已触发次数 / reach|first 的 0/1）。 */
    public Map<String, Integer> layerMilestoneDone = new LinkedHashMap<>();
    /** 干员特质触发计数（key = 特质 id/实例 → 已触发次数；用于 SERVER_ADD_BOND_UPGRADE_LAYER 等递增型公式）。 */
    public Map<String, Integer> garrisonCounters = new LinkedHashMap<>();
    /** 本次 recompute 触发的层数里程碑明细（瞬态，不进 toJson；上层 syncCtx 打日志后清空）。 */
    public JSONArray lastLayerMilestones = new JSONArray();
    /** 效果给的额外计数（P1）。 */
    public Map<String, Integer> bondCountBonus = new LinkedHashMap<>();
    /** 2026-12-22：房间服 831 自选编队（DIY）选中的 chessId 列表；规则商店每轮优先上架这些棋子。 */
    public List<String> diyChess = new ArrayList<>();

    // ── 战斗结果 / 连胜 ──────────────────────────────────────────────────────
    public BattleInfo battle = new BattleInfo();
    /** 完美连胜（连续未掉 LP 且无漏怪；对应 310 hpNotChangedStreak 语义）。 */
    public int winStreak = 0;
    /** 连败（连续掉 LP 回合数；对应 310 hpChangedStreak 语义的 MVP 近似）。 */
    public int loseStreak = 0;
    /** 完美连胜（= winStreak 的别名，上游 stats.perfectStreak）。 */
    public int perfectStreak = 0;
    /** 上一场实际扣的 LP（302 f12 hpCost）。 */
    public int lastHpCost = 0;
    /** 上一场漏怪部分扣的 LP（不含加时）。 */
    public int lastLeakLoss = 0;
    public int lastHpLoss = 0;
    /** 最近一场战斗结束时存活的我方干员数（由 371 SelfBattleInfoUp 的 hpRatio>0 统计；-1=未知/回落场上干员数）。瞬态，不进 toJson。 */
    public int battleAliveCount = -1;

    // ── 部署 / 统计 ──────────────────────────────────────────────────────────
    public int deployCapBonus = 0;
    public int deployCapMin = 0;
    public int roundGainedChess = 0;
    public int roundBuys = 0;
    public int roundSells = 0;
    public int roundSpends = 0;
    public int roundRefreshes = 0;
    public int roundArts = 0;
    public int totalSpent = 0;
    public int totalGold = 0;
    public int buys = 0;
    public int sells = 0;
    public int refreshes = 0;
    public int merges = 0;
    public int itemMerges = 0;
    public int itemsEquipped = 0;
    /** 机变/道具效果免费发放的道具数（SP equip_free 等）。 */
    public int grantedItems = 0;
    public int lpLost = 0;
    public int leaks = 0;
    public int kills = 0;
    public int bossDamage = 0;
    public int perfectRounds = 0;
    public int fundsGained = 0;

    // ── 机变/自选（P1 占位） ──────────────────────────────────────────────────
    /** SP 机变当前选择（P1：仅记录 {spId, round, slotId} 或 null）。 */
    public JSONObject selfChoice;

    public AutoChessPlayerState() {
    }

    public int seat0() {
        return Math.max(0, index - 1);
    }

    public int maxDeployCap(int baseDeployCap) {
        return Math.max(1, Math.max(baseDeployCap + deployCapBonus, deployCapMin));
    }

    /** 上阵干员数（不含装备/道具）。 */
    public int deployCount() {
        int n = 0;
        for (Piece p : board.values()) {
            if (p != null && "chess".equals(p.kind)) {
                n++;
            }
        }
        return n;
    }

    public int handCount() {
        int n = 0;
        for (Piece p : hand) {
            if (p != null) {
                n++;
            }
        }
        return n;
    }

    public int equipRowCount() {
        int n = 0;
        for (Piece p : temp) {
            if (p != null) {
                n++;
            }
        }
        return n;
    }

    /** 某类卡片的空位：规程 equipHand 时装备走 temp 装备行；干员走常规手牌。返回槽位下标或 -1。 */
    public int handSlot(String kind, boolean equipHand) {
        if (equipHand && "item".equals(kind)) {
            return AutoChessPositions.freeSlot(temp);
        }
        return AutoChessPositions.freeSlot(hand);
    }

    // ── 查找 / 定位 ──────────────────────────────────────────────────────────

    /** 定位结果：piece + 所在容器（board/hand/temp/stash/equipped）+ 槽位/坐标。 */
    public static final class Loc {
        public Piece piece;
        public String area;
        public int idx = -1;
        public String key;
        public Piece holder;
    }

    /** 按 instId 查找（手牌/装备区/暂存/上阵/已装备）。 */
    public Loc find(int instId) {
        for (int i = 0; i < hand.length; i++) {
            Piece p = hand[i];
            if (p == null) {
                continue;
            }
            if (p.instId == instId) {
                Loc l = new Loc();
                l.piece = p;
                l.area = "hand";
                l.idx = i;
                return l;
            }
            for (Piece it : p.items) {
                if (it.instId == instId) {
                    Loc l = new Loc();
                    l.piece = it;
                    l.area = "equipped";
                    l.holder = p;
                    return l;
                }
            }
        }
        for (int i = 0; i < temp.length; i++) {
            Piece p = temp[i];
            if (p == null) {
                continue;
            }
            if (p.instId == instId) {
                Loc l = new Loc();
                l.piece = p;
                l.area = "temp";
                l.idx = i;
                return l;
            }
            for (Piece it : p.items) {
                if (it.instId == instId) {
                    Loc l = new Loc();
                    l.piece = it;
                    l.area = "equipped";
                    l.holder = p;
                    return l;
                }
            }
        }
        for (int i = 0; i < stash.size(); i++) {
            Piece p = stash.get(i);
            if (p == null) {
                continue;
            }
            if (p.instId == instId) {
                Loc l = new Loc();
                l.piece = p;
                l.area = "stash";
                l.idx = i;
                return l;
            }
            for (Piece it : p.items) {
                if (it.instId == instId) {
                    Loc l = new Loc();
                    l.piece = it;
                    l.area = "equipped";
                    l.holder = p;
                    return l;
                }
            }
        }
        for (Map.Entry<String, Piece> e : board.entrySet()) {
            Piece p = e.getValue();
            if (p == null) {
                continue;
            }
            if (p.instId == instId) {
                Loc l = new Loc();
                l.piece = p;
                l.area = "board";
                l.key = e.getKey();
                return l;
            }
            for (Piece it : p.items) {
                if (it.instId == instId) {
                    Loc l = new Loc();
                    l.piece = it;
                    l.area = "equipped";
                    l.holder = p;
                    return l;
                }
            }
        }
        return null;
    }

    /** 按棋盘/手牌 position 编码找 InstId（327 的 position → instId；找不到返回 0）。 */
    public int instIdAt(int position) {
        return instIdAt(position, 0, false);
    }

    /**
     * 按位置 + 类型找 InstId：{@code position > 0} → 棋盘格；{@code <= 0} → 槽位 {@code slot = -position}。
     * {@code chessType}：0=干员/召唤物（手牌优先）；1/3=装备/道具（规程 equipHand 时装备行 temp 优先，否则手牌优先）。
     */
    public int instIdAt(int position, int chessType, boolean equipHand) {
        if (position > 0) {
            Piece p = board.get(AutoChessPositions.tileKey(AutoChessPositions.rowOf(position), AutoChessPositions.colOf(position)));
            return p == null ? 0 : p.instId;
        }
        int slot = AutoChessPositions.handIndex(position);
        if (slot < 0) {
            return 0;
        }
        boolean equip = chessType == 1 || chessType == 3;
        if (equip) {
            if (equipHand) {
                if (slot < temp.length && temp[slot] != null) {
                    return temp[slot].instId;
                }
                return 0;
            }
            if (slot < hand.length && hand[slot] != null) {
                return hand[slot].instId;
            }
            int ti = slot - hand.length;
            if (ti >= 0 && ti < temp.length && temp[ti] != null) {
                return temp[ti].instId;
            }
            return 0;
        }
        if (slot < hand.length && hand[slot] != null) {
            return hand[slot].instId;
        }
        if (slot - hand.length >= 0 && slot - hand.length < temp.length && temp[slot - hand.length] != null) {
            return temp[slot - hand.length].instId;
        }
        return 0;
    }

    /** 全部持有的干员：上阵（阅读序）+ 手牌 + 装备区 + 暂存。 */
    public List<Piece> allChess() {
        List<Piece> out = new ArrayList<>();
        for (Piece p : board.values()) {
            if (p != null && "chess".equals(p.kind)) {
                out.add(p);
            }
        }
        for (Piece p : hand) {
            if (p != null && "chess".equals(p.kind)) {
                out.add(p);
            }
        }
        for (Piece p : temp) {
            if (p != null && "chess".equals(p.kind)) {
                out.add(p);
            }
        }
        for (Piece p : stash) {
            if (p != null && "chess".equals(p.kind)) {
                out.add(p);
            }
        }
        return out;
    }

    /** 某基础棋子的普通（非精英）持有数（合成判定用；跨上阵/手牌/装备区/暂存）。 */
    public int countNormalCopies(AutoChessData gd, String baseId) {
        int n = 0;
        for (Piece p : allChess()) {
            if (!gd.isGolden(p.id) && baseId.equals(gd.baseIdOf(p.id))) {
                n++;
            }
        }
        return n;
    }

    /** 定位某槽位的手牌/装备/暂存元素（用于 327 走位）。 */
    public Piece pieceAtSlot(int slot) {
        if (slot >= 0 && slot < hand.length && hand[slot] != null) {
            return hand[slot];
        }
        if (slot >= 0 && slot < temp.length && temp[slot] != null) {
            return temp[slot];
        }
        for (Piece p : stash) {
            if (p != null) {
                return p;
            }
        }
        return null;
    }

    // ── 装备区/手牌容器模型 ──────────────────────────────────────────────────

    /**
     * 放入手牌/装备区：干员进手牌（右→左），装备进装备区（规程 equipHand → temp 装备行）或手牌；
     * 满了进 temp 空位，再满进 stash（隐藏溢出，allowTemp=false 时返回 null）。
     *
     * @return "hand" | "temp" | "stash" | null
     */
    public String stow(AutoChessData gd, Piece piece, boolean allowTemp) {
        boolean equipHand = gd.equipHand();
        if ("item".equals(piece.kind)) {
            if (equipHand) {
                int t = AutoChessPositions.freeSlot(temp);
                if (t >= 0) {
                    temp[t] = piece;
                    return "temp";
                }
                if (!allowTemp) {
                    return null;
                }
                stash.add(piece);
                return "stash";
            }
            int h = AutoChessPositions.freeSlot(hand);
            if (h >= 0) {
                hand[h] = piece;
                return "hand";
            }
            if (!allowTemp) {
                return null;
            }
            int t = AutoChessPositions.freeSlot(temp);
            if (t >= 0) {
                temp[t] = piece;
                return "temp";
            }
            stash.add(piece);
            return "stash";
        }
        int h = AutoChessPositions.freeSlot(hand);
        if (h >= 0) {
            hand[h] = piece;
            return "hand";
        }
        if (!allowTemp) {
            return null;
        }
        if (equipHand) {
            // 规程：temp[0..4] 是装备行，干员溢出直接进隐藏暂存（不占装备格）
            stash.add(piece);
            return "stash";
        }
        int t = AutoChessPositions.freeSlot(temp);
        if (t >= 0) {
            temp[t] = piece;
            return "temp";
        }
        stash.add(piece);
        return "stash";
    }

    /** 从容器移除（无副作用）。 */
    public void detach(Loc loc) {
        if (loc == null) {
            return;
        }
        switch (loc.area) {
            case "hand":
                hand[loc.idx] = null;
                break;
            case "temp":
                temp[loc.idx] = null;
                break;
            case "stash":
                stash.remove(loc.idx);
                break;
            case "board":
                board.remove(loc.key);
                break;
            case "equipped":
                if (loc.holder != null) {
                    loc.holder.items.remove(loc.piece);
                }
                break;
            default:
                break;
        }
    }

    // ── 快照 ─────────────────────────────────────────────────────────────────

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        o.put("uid", uid);
        o.put("index", index);
        o.put("nickname", nickname);
        o.put("bandId", bandId);
        o.put("lp", lp);
        o.put("alive", alive);
        o.put("eliminatedRound", eliminatedRound);
        o.put("ready", ready);
        o.put("funds", funds);
        o.put("pendingFunds", pendingFunds);
        o.put("perRoundIncomeBonus", perRoundIncomeBonus);
        JSONArray du = new JSONArray();
        for (int[] d : delayedUpgrades) {
            JSONArray pair = new JSONArray();
            pair.add(d[0]);
            pair.add(d[1]);
            du.add(pair);
        }
        o.put("delayedUpgrades", du);
        o.put("shop", shop.toJson());
        JSONArray ofs = new JSONArray();
        for (Offer f : offers) {
            ofs.add(f.toJson());
        }
        o.put("offers", ofs);
        o.put("hand", piecesToJson(hand));
        o.put("temp", piecesToJson(temp));
        JSONArray st = new JSONArray();
        for (Piece p : stash) {
            st.add(p.toJson());
        }
        o.put("stash", st);
        JSONObject bd = new JSONObject();
        for (Map.Entry<String, Piece> e : board.entrySet()) {
            bd.put(e.getKey(), e.getValue().toJson());
        }
        o.put("board", bd);
        JSONArray bs = new JSONArray();
        for (BondView b : bonds) {
            bs.add(b.toJson());
        }
        o.put("bonds", bs);
        JSONArray dcs = new JSONArray();
        dcs.addAll(diyChess);
        o.put("diyChess", dcs);
        o.put("layers", new JSONObject(new LinkedHashMap<>(layers)));
        o.put("tmpLayers", new JSONObject(new LinkedHashMap<>(tmpLayers)));
        o.put("layerMilestoneDone", new JSONObject(new LinkedHashMap<>(layerMilestoneDone)));
        o.put("garrisonCounters", new JSONObject(new LinkedHashMap<>(garrisonCounters)));
        o.put("bondCountBonus", new JSONObject(new LinkedHashMap<>(bondCountBonus)));
        o.put("battle", battle.toJson());
        o.put("winStreak", winStreak);
        o.put("loseStreak", loseStreak);
        o.put("perfectStreak", perfectStreak);
        o.put("lastHpCost", lastHpCost);
        o.put("lastLeakLoss", lastLeakLoss);
        o.put("lastHpLoss", lastHpLoss);
        o.put("deployCapBonus", deployCapBonus);
        o.put("deployCapMin", deployCapMin);
        o.put("grantedItems", grantedItems);
        o.put("roundGainedChess", roundGainedChess);
        o.put("roundBuys", roundBuys);
        o.put("roundSells", roundSells);
        o.put("roundSpends", roundSpends);
        o.put("roundRefreshes", roundRefreshes);
        o.put("roundArts", roundArts);
        o.put("totalSpent", totalSpent);
        o.put("totalGold", totalGold);
        o.put("buys", buys);
        o.put("sells", sells);
        o.put("refreshes", refreshes);
        o.put("merges", merges);
        o.put("itemMerges", itemMerges);
        o.put("itemsEquipped", itemsEquipped);
        o.put("lpLost", lpLost);
        o.put("leaks", leaks);
        o.put("kills", kills);
        o.put("bossDamage", bossDamage);
        o.put("perfectRounds", perfectRounds);
        o.put("fundsGained", fundsGained);
        if (selfChoice != null) {
            o.put("selfChoice", selfChoice);
        }
        return o;
    }

    public static AutoChessPlayerState fromJson(JSONObject o, int benchSize, int tempSize) {
        AutoChessPlayerState p = new AutoChessPlayerState();
        p.uid = o.getString("uid");
        if (p.uid == null) {
            p.uid = "";
        }
        p.index = o.getIntValue("index");
        p.nickname = o.getString("nickname") == null ? "" : o.getString("nickname");
        p.bandId = o.getString("bandId") == null ? "" : o.getString("bandId");
        p.lp = o.getIntValue("lp");
        p.alive = !o.containsKey("alive") || o.getBooleanValue("alive");
        p.eliminatedRound = o.getIntValue("eliminatedRound");
        p.ready = o.getBooleanValue("ready");
        p.funds = o.getIntValue("funds");
        p.pendingFunds = o.getIntValue("pendingFunds");
        p.perRoundIncomeBonus = o.getIntValue("perRoundIncomeBonus");
        JSONArray du = o.getJSONArray("delayedUpgrades");
        if (du != null) {
            for (int i = 0; i < du.size(); i++) {
                JSONArray pair = du.getJSONArray(i);
                if (pair != null && pair.size() >= 2) {
                    p.delayedUpgrades.add(new int[]{pair.getIntValue(0), pair.getIntValue(1)});
                }
            }
        }
        p.shop = Shop.fromJson(o.getJSONObject("shop"));
        JSONArray ofs = o.getJSONArray("offers");
        p.offers = new ArrayList<>();
        if (ofs != null) {
            for (int i = 0; i < ofs.size(); i++) {
                p.offers.add(Offer.fromJson(ofs.getJSONObject(i)));
            }
        }
        p.hand = piecesFromJson(o.getJSONArray("hand"), benchSize);
        p.temp = piecesFromJson(o.getJSONArray("temp"), tempSize);
        p.stash = new ArrayList<>();
        JSONArray st = o.getJSONArray("stash");
        if (st != null) {
            for (int i = 0; i < st.size(); i++) {
                p.stash.add(Piece.fromJson(st.getJSONObject(i)));
            }
        }
        p.board = new LinkedHashMap<>();
        JSONObject bd = o.getJSONObject("board");
        if (bd != null) {
            for (String k : bd.keySet()) {
                p.board.put(k, Piece.fromJson(bd.getJSONObject(k)));
            }
        }
        p.bonds = new ArrayList<>();
        JSONArray bs = o.getJSONArray("bonds");
        if (bs != null) {
            for (int i = 0; i < bs.size(); i++) {
                p.bonds.add(BondView.fromJson(bs.getJSONObject(i)));
            }
        }
        p.diyChess = new ArrayList<>();
        JSONArray dcs = o.getJSONArray("diyChess");
        if (dcs != null) {
            for (int i = 0; i < dcs.size(); i++) {
                String v = dcs.getString(i);
                if (v != null && !v.isEmpty()) {
                    p.diyChess.add(v);
                }
            }
        }
        p.layers = intMap(o.getJSONObject("layers"));
        p.tmpLayers = intMap(o.getJSONObject("tmpLayers"));
        p.layerMilestoneDone = intMap(o.getJSONObject("layerMilestoneDone"));
        p.garrisonCounters = intMap(o.getJSONObject("garrisonCounters"));
        p.bondCountBonus = intMap(o.getJSONObject("bondCountBonus"));
        p.battle = BattleInfo.fromJson(o.getJSONObject("battle"));
        p.winStreak = o.getIntValue("winStreak");
        p.loseStreak = o.getIntValue("loseStreak");
        p.perfectStreak = o.getIntValue("perfectStreak");
        p.lastHpCost = o.getIntValue("lastHpCost");
        p.lastLeakLoss = o.getIntValue("lastLeakLoss");
        p.lastHpLoss = o.getIntValue("lastHpLoss");
        p.deployCapBonus = o.getIntValue("deployCapBonus");
        p.deployCapMin = o.getIntValue("deployCapMin");
        p.grantedItems = o.getIntValue("grantedItems");
        p.roundGainedChess = o.getIntValue("roundGainedChess");
        p.roundBuys = o.getIntValue("roundBuys");
        p.roundSells = o.getIntValue("roundSells");
        p.roundSpends = o.getIntValue("roundSpends");
        p.roundRefreshes = o.getIntValue("roundRefreshes");
        p.roundArts = o.getIntValue("roundArts");
        p.totalSpent = o.getIntValue("totalSpent");
        p.totalGold = o.getIntValue("totalGold");
        p.buys = o.getIntValue("buys");
        p.sells = o.getIntValue("sells");
        p.refreshes = o.getIntValue("refreshes");
        p.merges = o.getIntValue("merges");
        p.itemMerges = o.getIntValue("itemMerges");
        p.itemsEquipped = o.getIntValue("itemsEquipped");
        p.lpLost = o.getIntValue("lpLost");
        p.leaks = o.getIntValue("leaks");
        p.kills = o.getIntValue("kills");
        p.bossDamage = o.getIntValue("bossDamage");
        p.perfectRounds = o.getIntValue("perfectRounds");
        p.fundsGained = o.getIntValue("fundsGained");
        p.selfChoice = o.getJSONObject("selfChoice");
        return p;
    }

    private static Map<String, Integer> intMap(JSONObject o) {
        Map<String, Integer> m = new LinkedHashMap<>();
        if (o != null) {
            for (String k : o.keySet()) {
                if (o.get(k) instanceof Number) {
                    m.put(k, o.getIntValue(k));
                }
            }
        }
        return m;
    }

    private static JSONArray piecesToJson(Piece[] arr) {
        JSONArray a = new JSONArray();
        for (Piece p : arr) {
            a.add(p == null ? null : p.toJson());
        }
        return a;
    }

    private static Piece[] piecesFromJson(JSONArray a, int size) {
        Piece[] out = new Piece[size];
        if (a != null) {
            for (int i = 0; i < size && i < a.size(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (o != null) {
                    out[i] = Piece.fromJson(o);
                }
            }
        }
        return out;
    }

    // ── 子结构 ───────────────────────────────────────────────────────────────

    /** 商店状态。 */
    public static final class Shop {
        public int level = 1;
        /** 下一级升级价（每回合开始 −1；升级后重置为下一级基础价；满级时 0）。 */
        public int upgradePrice = 0;
        public int refreshPrice = 1;
        /** 免费刷新剩余次数（优先消耗；对应 302 store.freeRefreshCnt，u8/i8）。 */
        public int freeRefreshCnt = 0;
        /** 整店冻结标记（作用于全部未售槽；回合开始/手动刷新清除）。 */
        public boolean frozen = false;
        /** 槽位表：下标 = slotId；空槽为 null（升级新开的空槽/被清空的槽）。 */
        public List<Good> slots = new ArrayList<>();
        /** 当前布局：chess 槽数 / item 槽数（升级扩槽后 layout 立即扩大；旧槽保留）。 */
        public int layoutChess = 0;
        public int layoutItem = 0;
        /** 刷新序号（每次真实重 roll +1；302/306 store.refreshSeq，u8）。 */
        public int refreshSeq = 0;
        /** 本次 roll 是否消耗了"必出某盟约"特殊刷新（P1：绑定刷新队列）。 */
        public boolean specialRefresh = false;
        /** 已蓄力未消耗的特殊刷新次数（P1）。 */
        public int specialRefreshCharges = 0;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("level", level);
            o.put("upgradePrice", upgradePrice);
            o.put("refreshPrice", refreshPrice);
            o.put("freeRefreshCnt", freeRefreshCnt);
            o.put("frozen", frozen);
            JSONArray sl = new JSONArray();
            for (Good g : slots) {
                sl.add(g == null ? null : g.toJson());
            }
            o.put("slots", sl);
            o.put("layoutChess", layoutChess);
            o.put("layoutItem", layoutItem);
            o.put("refreshSeq", refreshSeq);
            o.put("specialRefresh", specialRefresh);
            o.put("specialRefreshCharges", specialRefreshCharges);
            return o;
        }

        public static Shop fromJson(JSONObject o) {
            Shop s = new Shop();
            if (o == null) {
                return s;
            }
            s.level = o.getIntValue("level");
            if (s.level < 1) {
                s.level = 1;
            }
            s.upgradePrice = o.getIntValue("upgradePrice");
            s.refreshPrice = o.getIntValue("refreshPrice");
            s.freeRefreshCnt = o.getIntValue("freeRefreshCnt");
            s.frozen = o.getBooleanValue("frozen");
            s.layoutChess = o.getIntValue("layoutChess");
            s.layoutItem = o.getIntValue("layoutItem");
            s.refreshSeq = o.getIntValue("refreshSeq");
            s.specialRefresh = o.getBooleanValue("specialRefresh");
            s.specialRefreshCharges = o.getIntValue("specialRefreshCharges");
            JSONArray sl = o.getJSONArray("slots");
            s.slots = new ArrayList<>();
            if (sl != null) {
                for (int i = 0; i < sl.size(); i++) {
                    JSONObject g = sl.getJSONObject(i);
                    s.slots.add(g == null ? null : Good.fromJson(g, i));
                }
            }
            return s;
        }
    }

    /** 商店商品。 */
    public static final class Good {
        /** 槽位下标（= slots 下标 = 302 goods.slotId u8）。 */
        public int slotId;
        /** "chess" | "item"。 */
        public String kind = "chess";
        /** 棋子 id（chess_char_*）或道具 id（chess_item_*）。 */
        public String id = "";
        /** 基础价（价格修正前；302 goods.price u8）。 */
        public int basePrice;
        /** 有效价（onPrice 修正后；MVP = basePrice）。 */
        public int price;
        public boolean isFrozen = false;
        public boolean sold = false;

        public Good() {
        }

        public Good(int slotId, String kind, String id, int basePrice, boolean frozen) {
            this.slotId = slotId;
            this.kind = kind;
            this.id = id;
            this.basePrice = basePrice;
            this.price = basePrice;
            this.isFrozen = frozen;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("slotId", slotId);
            o.put("kind", kind);
            o.put("id", id);
            o.put("basePrice", basePrice);
            o.put("price", price);
            o.put("isFrozen", isFrozen);
            o.put("sold", sold);
            return o;
        }

        public static Good fromJson(JSONObject o, int fallbackSlot) {
            Good g = new Good();
            g.slotId = o.containsKey("slotId") ? o.getIntValue("slotId") : fallbackSlot;
            g.kind = o.getString("kind") == null ? "chess" : o.getString("kind");
            g.id = o.getString("id") == null ? "" : o.getString("id");
            g.basePrice = o.getIntValue("basePrice");
            g.price = o.containsKey("price") ? o.getIntValue("price") : g.basePrice;
            g.isFrozen = o.getBooleanValue("isFrozen");
            g.sold = o.getBooleanValue("sold");
            return g;
        }
    }

    /** 持有的棋子 / 装备 / 道具 / 召唤物实例。 */
    public static final class Piece {
        public int instId;
        /** "chess" | "item" | "token"（MVP 只产生 chess/item；token P1）。 */
        public String kind = "chess";
        /** 棋子 id 或道具 id（数据 key）。 */
        public String id = "";
        /** 占用共享池份数（普通 1；精英合并后 = 3；丢弃/卖出时归还；商店/效果/透支可为 0）。 */
        public int poolCopies = 0;
        /** 已装备道具（P1 用；合成时退回手牌/装备区，卖人时退回）。 */
        public List<Piece> items = new ArrayList<>();
        /** 售价覆盖（meta.sellPrice；精英继承被合并副本的最高价；-1 = 用数据表价）。 */
        public int soldPrice = -1;
        /** 朝向 0=UP,1=RIGHT,2=DOWN,3=LEFT（默认 RIGHT）。 */
        public int dir = AutoChessPositions.DEFAULT_DIR;
        /**
         * 道具/装备在「装备行」的 position（0..-4；与手牌同命名空间）。2026-12-19 真机修正：
         * 官方 046 实测装备**不会离开 positions**（装备后仍在 equipChess + positions，pos 保持 0），
         * 客户端 327 也会继续上报已装备道具的位置；这里记住该槽位，供 Prep.positions 复用。
         * {@link Integer#MIN_VALUE} = 未记录（未装备道具由 temp 下标推导；已装备兜底 0）。
         */
        public int equipPos = Integer.MIN_VALUE;
        /** 召唤物归属（P1）。 */
        public int ownerUid = 0;
        public int count = 1;

        public boolean isChess() {
            return "chess".equals(kind);
        }

        public boolean isItem() {
            return "item".equals(kind);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("instId", instId);
            o.put("kind", kind);
            o.put("id", id);
            o.put("poolCopies", poolCopies);
            JSONArray its = new JSONArray();
            for (Piece it : items) {
                its.add(it.toJson());
            }
            o.put("items", its);
            o.put("soldPrice", soldPrice);
            o.put("dir", dir);
            o.put("ownerUid", ownerUid);
            o.put("count", count);
            return o;
        }

        public static Piece fromJson(JSONObject o) {
            Piece p = new Piece();
            p.instId = o.getIntValue("instId");
            p.kind = o.getString("kind") == null ? "chess" : o.getString("kind");
            p.id = o.getString("id") == null ? "" : o.getString("id");
            p.poolCopies = o.getIntValue("poolCopies");
            p.items = new ArrayList<>();
            JSONArray its = o.getJSONArray("items");
            if (its != null) {
                for (int i = 0; i < its.size(); i++) {
                    JSONObject io = its.getJSONObject(i);
                    if (io != null) {
                        p.items.add(fromJson(io));
                    }
                }
            }
            p.soldPrice = o.containsKey("soldPrice") ? o.getIntValue("soldPrice") : -1;
            p.dir = AutoChessPositions.normDir(o.getIntValue("dir"));
            p.ownerUid = o.getIntValue("ownerUid");
            p.count = o.containsKey("count") && o.getIntValue("count") > 0 ? o.getIntValue("count") : 1;
            return p;
        }
    }

    /** 奖励/特殊商品（晋升 3 选 1 等）。 */
    public static final class Offer {
        public int tier;
        /** "merge"（晋升奖励）| "item" | "special" ... */
        public String source = "merge";
        public String label;
        public List<OfferSlot> slots = new ArrayList<>();
        /** 可选取次数（默认 1；促销券类 >1 为 P1）。 */
        public int picks = 1;
        public int taken = 0;
        /** 应在第几个 prep 结束时过期（MVP 简化：见 AutoChessRules.finishRound / 回合结束清空）。 */
        public int due = 0;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("tier", tier);
            o.put("source", source);
            if (label != null) {
                o.put("label", label);
            }
            JSONArray a = new JSONArray();
            for (OfferSlot s : slots) {
                a.add(s.toJson());
            }
            o.put("slots", a);
            o.put("picks", picks);
            o.put("taken", taken);
            o.put("due", due);
            return o;
        }

        public static Offer fromJson(JSONObject o) {
            Offer f = new Offer();
            f.tier = o.getIntValue("tier");
            f.source = o.getString("source") == null ? "merge" : o.getString("source");
            f.label = o.getString("label");
            f.picks = o.containsKey("picks") ? o.getIntValue("picks") : 1;
            f.taken = o.getIntValue("taken");
            f.due = o.getIntValue("due");
            f.slots = new ArrayList<>();
            JSONArray a = o.getJSONArray("slots");
            if (a != null) {
                for (int i = 0; i < a.size(); i++) {
                    f.slots.add(OfferSlot.fromJson(a.getJSONObject(i)));
                }
            }
            return f;
        }
    }

    public static final class OfferSlot {
        public String kind = "chess";
        public String id = "";
        public int price = 0;
        public boolean sold = false;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("kind", kind);
            o.put("id", id);
            o.put("price", price);
            o.put("sold", sold);
            return o;
        }

        public static OfferSlot fromJson(JSONObject o) {
            OfferSlot s = new OfferSlot();
            s.kind = o.getString("kind") == null ? "chess" : o.getString("kind");
            s.id = o.getString("id") == null ? "" : o.getString("id");
            s.price = o.getIntValue("price");
            s.sold = o.getBooleanValue("sold");
            return s;
        }
    }

    /** 盟约计算状态（302/306 的 bond 行 + 语义字段）。 */
    public static final class BondView {
        public String bondId = "";
        public int bondIdentifier;
        /** 是否激活（已含模式禁用门槛：被模式静态禁用的盟约恒 false）。 */
        public boolean isActive;
        /** 永久层数（stackPersistCnt；层数效果 P1，MVP 恒 0 除非显式写入）。 */
        public int stackPersistCnt;
        /** 临时层数（stackTmpCnt；P1，MVP 恒 0）。 */
        public int stackTmpCnt;
        /** 在场/计数成员数（charCnt）。 */
        public int charCnt;
        /** 达到的档位数（0..thresholds.length）。 */
        public int tier;
        /** 逐字冗余 layers（= stackPersistCnt）。 */
        public int layers;
        /** 调和（maniShip）给该盟约的 +1 计数（无则 0）。 */
        public int harmony;
        /** 是否属于该模式静态关闭的盟约（仅供 306/视图判断；仍出现在 26 条里）。 */
        public boolean off;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("bondId", bondId);
            o.put("bondIdentifier", bondIdentifier);
            o.put("isActive", isActive);
            o.put("stackPersistCnt", stackPersistCnt);
            o.put("stackTmpCnt", stackTmpCnt);
            o.put("charCnt", charCnt);
            o.put("tier", tier);
            o.put("layers", layers);
            o.put("harmony", harmony);
            o.put("off", off);
            return o;
        }

        public static BondView fromJson(JSONObject o) {
            BondView b = new BondView();
            b.bondId = o.getString("bondId") == null ? "" : o.getString("bondId");
            b.bondIdentifier = o.getIntValue("bondIdentifier");
            b.isActive = o.getBooleanValue("isActive");
            b.stackPersistCnt = o.getIntValue("stackPersistCnt");
            b.stackTmpCnt = o.getIntValue("stackTmpCnt");
            b.charCnt = o.getIntValue("charCnt");
            b.tier = o.getIntValue("tier");
            b.layers = o.getIntValue("layers");
            b.harmony = o.getIntValue("harmony");
            b.off = o.getBooleanValue("off");
            return b;
        }
    }

    /** 上一场战斗结果/上报缓存（311/313）。 */
    public static final class BattleInfo {
        public int round = 0;
        public boolean reported = false;
        /** 计入 LP 的漏怪数（已含 hpCost 上报值；cap 前）。 */
        public int counted = 0;
        /** 本场实际扣的 LP（= leakLoss + overtimeLoss，且不超过剩余 lp）。 */
        public int hpCost = 0;
        /** 漏怪部分扣的 LP（≤ lpCapPerRound=10）。 */
        public int leakLoss = 0;
        /** 加时/额外扣的 LP（Boss 超时等，不受 lpCapPerRound 限制）。 */
        public int overtimeLoss = 0;
        public int escapedCount = 0;
        public int escapedTokenCount = 0;
        public int killedCount = 0;
        public int escapedKilled = 0;
        /** 上报的 Boss 剩余血量（-1 = 未上报）。 */
        public int bossHp = -1;
        public int bossDamage = 0;
        public boolean bossDefeated = false;
        public boolean perfect = true;
        /** 本回合自己有漏怪（即使被联防救回、counted=0/hpCost=0）→ 完美连胜必须清零。 */
        public boolean leaked = false;
        /** 上报来源："311"（自战）| "313"（协防）| "manual" 等。 */
        public String source = "";

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("round", round);
            o.put("reported", reported);
            o.put("counted", counted);
            o.put("hpCost", hpCost);
            o.put("leakLoss", leakLoss);
            o.put("overtimeLoss", overtimeLoss);
            o.put("escapedCount", escapedCount);
            o.put("escapedTokenCount", escapedTokenCount);
            o.put("killedCount", killedCount);
            o.put("escapedKilled", escapedKilled);
            o.put("bossHp", bossHp);
            o.put("bossDamage", bossDamage);
            o.put("bossDefeated", bossDefeated);
            o.put("perfect", perfect);
            o.put("leaked", leaked);
            o.put("source", source);
            return o;
        }

        public static BattleInfo fromJson(JSONObject o) {
            BattleInfo b = new BattleInfo();
            if (o == null) {
                return b;
            }
            b.round = o.getIntValue("round");
            b.reported = o.getBooleanValue("reported");
            b.counted = o.getIntValue("counted");
            b.hpCost = o.getIntValue("hpCost");
            b.leakLoss = o.getIntValue("leakLoss");
            b.overtimeLoss = o.getIntValue("overtimeLoss");
            b.escapedCount = o.getIntValue("escapedCount");
            b.escapedTokenCount = o.getIntValue("escapedTokenCount");
            b.killedCount = o.getIntValue("killedCount");
            b.escapedKilled = o.getIntValue("escapedKilled");
            b.bossHp = o.containsKey("bossHp") ? o.getIntValue("bossHp") : -1;
            b.bossDamage = o.getIntValue("bossDamage");
            b.bossDefeated = o.getBooleanValue("bossDefeated");
            b.perfect = !o.containsKey("perfect") || o.getBooleanValue("perfect");
            b.leaked = o.getBooleanValue("leaked");
            b.source = o.getString("source") == null ? "" : o.getString("source");
            return b;
        }
    }
}
