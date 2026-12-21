package com.hypergryph.arknights.game.autochessBattle;

import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessBonds;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessData;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessMatchState;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPositions;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 2026-12-19：规则状态 → 6101 原生 Prep（{@link AutoChessBattleFrames.Prep}）适配器。
 *
 * <p>302 f7 / 306 / 354 三者正文同构（{@code AutoChessBattlePreparationStatus}），统一由这里生成，
 * 保证同一玩家同一时刻三处一致。字段语义按 046 实测 + 给定 native 仓库 {@code protocol.py}：
 * <ul>
 *   <li>{@code charChess}：全部 CHAR（上阵 + 手牌 + 暂存；含精英/普通），{@code equipInstIds} 指向已穿戴装备；</li>
 *   <li>{@code equipChess}：全部 EQUIP 类道具（已穿戴 + 手牌/装备区未穿戴）；{@code trapChess}：非 EQUIP 道具（MVP 空）；</li>
 *   <li>{@code positions}：上阵 CHAR（棋盘 {@code (row<<16)|col}）+ 手牌 CHAR（{@code -handSlot}，0..-9）+ 装备区/手牌 EQUIP
 *       （{@code -tempSlot}，0..-4，chessType=1）；已穿戴装备不进 positions（只在 charChess.equipInstIds）；</li>
 *   <li>{@code bonds}：按模式 {@code activeBondIdList}（funny 18 / normal 26），含真实 isActive/charCnt/层数；</li>
 *   <li>{@code store}：真实 level/coin/upgradePrice/refreshPrice/freeRefreshCnt/specialRefresh/goods/refreshSeq；</li>
 *   <li>{@code playerSkillStatus.skillId}：策略图标 {@code band.effectId}（aceffect_band_*）。</li>
 * </ul>
 */
public final class AutoChessPrepAdapter {

    private AutoChessPrepAdapter() {
    }

    public static AutoChessBattleFrames.Prep build(AutoChessData gd, AutoChessMatchState st, AutoChessPlayerState ps) {
        AutoChessBattleFrames.Prep prep = new AutoChessBattleFrames.Prep();
        if (gd == null || ps == null) {
            return prep;
        }
        String modeId = st == null || st.modeId == null || st.modeId.isEmpty() ? "mode_multi_funny" : st.modeId;
        int round = st == null ? 1 : Math.max(1, st.round);

        prep.uidIndex = Math.max(1, ps.index);
        prep.hp = Math.max(0, Math.min(Short.MAX_VALUE, ps.lp));
        prep.round = round;
        prep.maxDeploymentCnt = Math.max(1, Math.min(255, ps.maxDeployCap(gd.deployCap(modeId))));

        // ── store ─────────────────────────────────────────────────────────────
        AutoChessPlayerState.Shop sh = ps.shop;
        prep.store.level = Math.max(1, Math.min(6, sh.level));
        prep.store.coin = Math.max(0, Math.min(255, ps.funds));
        prep.store.upgradePrice = sh.level >= gd.maxShopLevel(modeId) ? 0
                : Math.max(0, Math.min(255, sh.upgradePrice));
        prep.store.refreshPrice = Math.max(0, Math.min(255,
                sh.freeRefreshCnt > 0 ? 0 : gd.refreshPrice(modeId)));
        prep.store.isSpecialGoods = 0;
        prep.store.freeRefreshCnt = Math.max(0, Math.min(127, sh.freeRefreshCnt));
        prep.store.specialRefresh = sh.specialRefresh;
        prep.store.refreshSeq = sh.refreshSeq & 0xFF;
        // 2026-12-19：3 合 1 晋升奖励（p.offers，例如 3 个同名干员合成精锐 → 晋升奖励 3 选 1）接入 Prep：
        // 旧实现恒 isSpecialGoods=0 且只写普通商店 4 格 → 客户端看不到「晋升奖励」、也不会发 317 isSpecial=1
        // 领奖；规则层 p.offers 一直挂着，奖励领不到（晋升 3 选 1 等于没做）。
        // 官方语义（T93 golden / rules.prepOf）：offers 非空时 store.isSpecialGoods=1（COMB），goods = 奖励 3 槽（price 0）。
        AutoChessPlayerState.Offer offer = (ps.offers != null && !ps.offers.isEmpty()) ? ps.offers.get(0) : null;
        if (offer != null && offer.slots != null) {
            prep.store.isSpecialGoods = 1;
            for (int i = 0; i < offer.slots.size(); i++) {
                AutoChessPlayerState.OfferSlot s = offer.slots.get(i);
                if (s == null || s.sold || s.id == null || s.id.isEmpty()) {
                    continue;
                }
                AutoChessBattleFrames.StoreGood sg = new AutoChessBattleFrames.StoreGood();
                sg.slotId = i;
                sg.price = Math.max(0, Math.min(255, s.price));
                sg.chessIdentifier = gd.identifierOf(s.id);
                sg.isFrozen = false;
                prep.store.goods.add(sg);
            }
        } else if (sh.slots != null) {
            for (int i = 0; i < sh.slots.size(); i++) {
                AutoChessPlayerState.Good g = sh.slots.get(i);
                if (g == null || g.sold || g.id == null || g.id.isEmpty()) {
                    continue;
                }
                AutoChessBattleFrames.StoreGood sg = new AutoChessBattleFrames.StoreGood();
                sg.slotId = i;
                sg.price = Math.max(0, Math.min(255, g.price));
                sg.chessIdentifier = gd.identifierOf(g.id);
                sg.isFrozen = g.isFrozen;
                prep.store.goods.add(sg);
            }
        }

        // ── 收集全部棋子/道具 ─────────────────────────────────────────────────
        // 2026-12-20 真机修正（对照官方 046 4P 回放 f7）：equipChess 含全部道具、trapChess 恒空；
        // positions = **未穿戴**道具(装备行 0..-4, t=1) + 干员；已穿戴道具**不在 positions**，
        // 只在 equipChess 与 charChess.equipInstIds（客户端据此画在干员身上、不占装备放置区）。
        //   equipChess = 所有 EQUIP 道具（已装备 + 未装备）；trapChess = 非 EQUIP 道具（V3_1_1 恒空）；
        //   charChess.equipInstIds = 已穿戴道具。
        List<AutoChessPlayerState.Piece> chessPieces = new ArrayList<>();
        List<AutoChessPlayerState.Piece> itemPieces = new ArrayList<>();   // 全部道具（equipChess）
        List<AutoChessPlayerState.Piece> trapPieces = new ArrayList<>();   // 非 EQUIP 道具（trapChess；V3_1_1 恒空）
        Set<Integer> itemSeen = new HashSet<>();
        java.util.Map<Integer, Integer> itemPos = new java.util.HashMap<>(); // instId → 装备行 position；无位置不入表
        final int NO_POS = Integer.MIN_VALUE;

        // board：干员 + 其已装备道具
        if (ps.board != null) {
            for (Map.Entry<String, AutoChessPlayerState.Piece> e : ps.board.entrySet()) {
                AutoChessPlayerState.Piece p = e.getValue();
                if (p == null) {
                    continue;
                }
                chessPieces.add(p);
                collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos, NO_POS);
            }
        }
        // hand（常规手牌：规程=干员；兼容道具）
        for (int i = 0; i < ps.hand.length; i++) {
            AutoChessPlayerState.Piece p = ps.hand[i];
            if (p == null) {
                continue;
            }
            if ("chess".equals(p.kind)) {
                chessPieces.add(p);
                collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos, NO_POS);
            } else {
                collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos,
                        AutoChessPositions.encodeHand(i));
            }
        }
        // temp（规程装备区 0..4；兼容 chess）
        for (int i = 0; i < ps.temp.length; i++) {
            AutoChessPlayerState.Piece p = ps.temp[i];
            if (p == null) {
                continue;
            }
            if ("chess".equals(p.kind)) {
                chessPieces.add(p);
                collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos, NO_POS);
            } else {
                // V3_1_1 装备行 position 用 0..-4（与手牌同命名空间，靠 chessType=2 区分），
                // 方向与 temp 下标相反：temp[4] → 0，temp[0] → -4（真机 item pos=h0 t=2）。
                collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos,
                        i - (ps.temp.length - 1));
            }
        }
        // stash（不可见暂存：进 charChess/equipChess，不进 positions）
        if (ps.stash != null) {
            for (AutoChessPlayerState.Piece p : ps.stash) {
                if (p == null) {
                    continue;
                }
                if ("chess".equals(p.kind)) {
                    chessPieces.add(p);
                    collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos, NO_POS);
                } else {
                    collectItems(gd, p, itemPieces, trapPieces, itemSeen, itemPos, NO_POS);
                }
            }
        }

        // ── 已穿戴道具集合：官方 046 f7 实测「已穿戴道具不在 positions，只在 equipChess + charChess.equipInstIds」──
        // 之前误以为已穿戴道具仍留在 positions（pos 0）→ 真机表现为「给干员装备后道具还在装备放置区」。
        Set<Integer> wornInstIds = new HashSet<>();
        for (AutoChessPlayerState.Piece cp : chessPieces) {
            if (cp.items != null) {
                for (AutoChessPlayerState.Piece it : cp.items) {
                    if (it != null) {
                        wornInstIds.add(it.instId);
                    }
                }
            }
        }

        // ── positions：先**未穿戴**道具（装备行 0..-4，t=1 EQUIP），后干员（官方 046 顺序：装备行道具在干员前） ──
        // 2026-12-19 真机修正：旧实现直接沿用 temp 下标 / equipPos，会出现「已装备道具在 -4、新买道具也在 -4」
        // 的 position 撞车 → 客户端两条道具互相覆盖（新装备不见、拖旧装备后新装备冒出来旧装备消失、干员消失）。
        // 现在统一分配：未穿戴道具保留已有 equipPos 优先，其余按 0..-4 取空位；已穿戴道具不进 positions、不占槽。
        java.util.Map<Integer, AutoChessPlayerState.Piece> slotOwner = new java.util.HashMap<>();
        for (AutoChessPlayerState.Piece it : itemPieces) {        // 先保留已有合法位置（未穿戴且已摆过的道具）
            if (wornInstIds.contains(it.instId)) {
                continue;
            }
            boolean inRow = it.equipPos != Integer.MIN_VALUE || itemPos.containsKey(it.instId);
            int ep = it.equipPos;
            if (inRow && ep <= 0 && ep >= -4 && !slotOwner.containsKey(-ep)) {
                slotOwner.put(-ep, it);
            }
        }
        int scan = 0;
        for (AutoChessPlayerState.Piece it : itemPieces) {        // 其余找空位；无空位 → 不进 positions（暂存）
            if (wornInstIds.contains(it.instId)) {                // 已穿戴：不占装备行位置
                it.equipPos = Integer.MIN_VALUE;
                continue;
            }
            boolean inRow = it.equipPos != Integer.MIN_VALUE || itemPos.containsKey(it.instId);
            if (!inRow) {
                it.equipPos = Integer.MIN_VALUE;
                continue;
            }
            boolean kept = false;
            for (AutoChessPlayerState.Piece o : slotOwner.values()) {
                if (o == it) {
                    kept = true;
                    break;
                }
            }
            if (kept) {
                continue;
            }
            while (scan < 5 && slotOwner.containsKey(scan)) {
                scan++;
            }
            if (scan < 5) {
                slotOwner.put(scan, it);
                it.equipPos = -scan;
                scan++;
            } else {
                it.equipPos = Integer.MIN_VALUE;
            }
        }
        for (AutoChessPlayerState.Piece it : itemPieces) {
            if (wornInstIds.contains(it.instId)) {                 // 已穿戴道具不上装备放置区（只在 equipChess/charChess）
                continue;
            }
            if (it.equipPos == Integer.MIN_VALUE || it.equipPos > 0 || it.equipPos < -4) {
                continue;
            }
            prep.positions.add(posUnit(it, it.equipPos, pieceType(gd, it)));
        }
        if (ps.board != null) {
            for (Map.Entry<String, AutoChessPlayerState.Piece> e : ps.board.entrySet()) {
                AutoChessPlayerState.Piece p = e.getValue();
                if (p != null) {
                    prep.positions.add(posUnit(p, boardPosition(e.getKey()), 0));
                }
            }
        }
        for (int i = 0; i < ps.hand.length; i++) {
            AutoChessPlayerState.Piece p = ps.hand[i];
            if (p != null && "chess".equals(p.kind)) {
                prep.positions.add(posUnit(p, AutoChessPositions.encodeHand(i), 0));
            }
        }
        for (int i = 0; i < ps.temp.length; i++) {
            AutoChessPlayerState.Piece p = ps.temp[i];
            if (p != null && "chess".equals(p.kind)) {
                prep.positions.add(posUnit(p, AutoChessPositions.encodeHand(i), 0));
            }
        }

        // ── charChess ─────────────────────────────────────────────────────────
        for (AutoChessPlayerState.Piece p : chessPieces) {
            AutoChessBattleFrames.CharChess cc = new AutoChessBattleFrames.CharChess();
            cc.instId = p.instId;
            cc.chessIdentifier = gd.identifierOf(p.id);
            if (p.items != null && !p.items.isEmpty()) {
                int[] eq = new int[p.items.size()];
                for (int k = 0; k < eq.length; k++) {
                    eq[k] = p.items.get(k).instId;
                }
                cc.equipInstIds = eq;
            }
            cc.bondMaxAdd = 0;
            int sold = p.soldPrice >= 0 ? p.soldPrice : gd.sellPrice(modeId, gd.baseIdOf(p.id));
            cc.soldPrice = Math.max(0, Math.min(255, sold));
            prep.charChess.add(cc);
        }
        // ── equipChess / trapChess ────────────────────────────────────────────
        for (AutoChessPlayerState.Piece p : itemPieces) {
            prep.equipChess.add(new AutoChessBattleFrames.EquipChess(p.instId, gd.identifierOf(p.id)));
        }
        for (AutoChessPlayerState.Piece p : trapPieces) {
            prep.trapChess.add(new AutoChessBattleFrames.EquipChess(p.instId, gd.identifierOf(p.id)));
        }

        // ── bonds（按模式 18/26 条；真实 isActive/charCnt/层数） ──────────────
        List<AutoChessPlayerState.BondView> bvs = AutoChessBonds.compute(gd, modeId, ps);
        List<AutoChessPlayerState.BondView> view = AutoChessBonds.modeActiveView(gd, modeId, ps);
        if (view != null) {
            for (AutoChessPlayerState.BondView b : view) {
                AutoChessBattleFrames.Bond bond = new AutoChessBattleFrames.Bond();
                bond.bondIdentifier = b.bondIdentifier & 0xFF;
                bond.isActive = b.isActive;
                bond.stackPersistCnt = Math.max(0, Math.min(Short.MAX_VALUE, b.stackPersistCnt));
                bond.stackTmpCnt = Math.max(0, Math.min(Short.MAX_VALUE, b.stackTmpCnt));
                bond.charCnt = Math.max(0, Math.min(255, b.charCnt));
                prep.bonds.add(bond);
            }
        }

        // ── selfChoice（MVP 空；有 offers 时由 P1 接入） ───────────────────────
        // 保持 prep.selfChoice 默认（options 空 → 线上仅 u16 0）。
        prep.roundAnalytics.coinCost = Math.max(0, Math.min(255, ps.roundSpends));

        // ── playerSkillStatus：策略图标 = band.effectId ───────────────────────
        String eff = gd.bandEffectId(ps.bandId);
        if (eff == null || eff.isEmpty()) {
            eff = gd.bandEffectId(gd.defaultBandId());
        }
        prep.playerSkillStatus.skillId = eff == null ? "" : eff;
        prep.playerSkillStatus.isActive = true;
        prep.playerSkillStatus.cost = 0;
        prep.playerSkillStatus.usedCount = 0;
        prep.playerSkillStatus.limitedCount = 0;
        prep.playerSkillStatus.availableRound = 0;
        prep.playerSkillStatus.unlockCurValue = 1;
        prep.playerSkillStatus.unlockTarValue = 1;
        return prep;
    }

    /** 收集 holder（干员/道具容器）自身（非干员时）与其已装备道具 → equipChess/trapChess/位置。 */
    private static void collectItems(AutoChessData gd, AutoChessPlayerState.Piece holder,
                                     List<AutoChessPlayerState.Piece> equip,
                                     List<AutoChessPlayerState.Piece> trap,
                                     Set<Integer> seen, java.util.Map<Integer, Integer> itemPos,
                                     int defaultPos) {
        if (holder == null) {
            return;
        }
        if (holder.items != null) {
            for (AutoChessPlayerState.Piece it : holder.items) {
                addItem(gd, it, equip, trap, seen, itemPos, defaultPos);
            }
        }
        if (!"chess".equals(holder.kind)) {
            addItem(gd, holder, equip, trap, seen, itemPos, defaultPos);
        }
    }

    private static void addItem(AutoChessData gd, AutoChessPlayerState.Piece it,
                                List<AutoChessPlayerState.Piece> equip,
                                List<AutoChessPlayerState.Piece> trap,
                                Set<Integer> seen, java.util.Map<Integer, Integer> itemPos,
                                int defaultPos) {
        if (it == null || "chess".equals(it.kind) || seen.contains(it.instId)) {
            return;
        }
        seen.add(it.instId);
        com.alibaba.fastjson.JSONObject rec = gd.item(it.id);
        String type = rec == null ? null : rec.getString("itemType");
        if (type == null || "EQUIP".equals(type)) {
            equip.add(it);
            if (defaultPos != Integer.MIN_VALUE) {
                itemPos.put(it.instId, defaultPos);
            }
        } else {
            trap.add(it);
        }
    }

    // ── 内部工具 ──────────────────────────────────────────────────────────────

    private static void collectTop(AutoChessData gd, AutoChessPlayerState.Piece p,
                                   List<AutoChessPlayerState.Piece> chess,
                                   List<AutoChessPlayerState.Piece> equip,
                                   List<AutoChessPlayerState.Piece> trap,
                                   Set<Integer> equipSeen) {
        if (p == null) {
            return;
        }
        if ("chess".equals(p.kind)) {
            chess.add(p);
        } else {
            // 顶层道具 = 未穿戴（装备行/手牌/暂存）→ trapChess；已穿戴的在 collectEquipped → equipChess
            trap.add(p);
        }
    }

    private static void collectEquipped(AutoChessData gd, AutoChessPlayerState.Piece holder,
                                        List<AutoChessPlayerState.Piece> equip,
                                        List<AutoChessPlayerState.Piece> trap,
                                        Set<Integer> equipSeen) {
        if (holder == null || holder.items == null) {
            return;
        }
        for (AutoChessPlayerState.Piece it : holder.items) {
            if (it == null) {
                continue;
            }
            if (equipSeen.add(it.instId)) {
                equip.add(it);
            }
        }
    }

    /** 是否 EQUIP 类（items.json 全为 EQUIP；非 EQUIP 道具/魔法 P1）。 */
    private static boolean isEquip(AutoChessData gd, String itemId) {
        try {
            return gd.isShopItem(itemId) || (gd.item(itemId) != null
                    && "EQUIP".equals(gd.item(itemId).getString("itemType")));
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * chessType = 客户端 ChessInst 类型枚举（反汇编 ChessInst.get_isCharacter/isEquip/isMagic/isToken 实锤）：
     * **0=CHAR 干员、1=EQUIP 装备、2=MAGIC 道具、3=TOKEN 召唤物**。
     *
     * <p>2026-12-19 二次真机修正：此前按「327 回显 t=2」把 EQUIP 也写成 2 是错的 —— 客户端 `AutoChessDragState`
     * 按 inst 的 `isEquip`(type==1) 决定拖到干员身上是 `_EquipCharacter`（发 323）还是 `_UseMagic`；写 2 后
     * 装备被当成 MAGIC，拖到干员格永远走 magic 校验失败 → **不会发 323、无法给干员上装备**。
     * 官方 046 的装备行道具正是 `t=1`（V3_1 与 V3_1_1 同枚举）；327 之前回显 2 是因为我们 Prep 先写了 2。
     * 现在：`equipChess` 里的 EQUIP 道具 → 1；`trapChess` 里的非 EQUIP（MAGIC）→ 2。
     */
    private static int pieceType(AutoChessData gd, AutoChessPlayerState.Piece p) {
        if (p == null || "chess".equals(p.kind)) {
            return 0;
        }
        if ("token".equals(p.kind)) {
            return 3;
        }
        com.alibaba.fastjson.JSONObject rec = gd.item(p.id);
        String it = rec == null ? null : rec.getString("itemType");
        if (it == null || "EQUIP".equals(it)) {
            return 1;
        }
        return 2;
    }

    private static AutoChessBattleFrames.PosUnit posUnit(AutoChessPlayerState.Piece p, int position, int chessType) {
        AutoChessBattleFrames.PosUnit u = new AutoChessBattleFrames.PosUnit();
        u.instId = p.instId;
        u.position = position;
        u.direction = AutoChessPositions.normDir(p.dir);
        u.chessType = chessType;
        return u;
    }

    private static int boardPosition(String key) {
        try {
            int[] rc = AutoChessPositions.parseTileKey(key);
            return AutoChessPositions.encodeBoard(rc[0], rc[1]);
        } catch (Exception e) {
            return 0;
        }
    }
}
