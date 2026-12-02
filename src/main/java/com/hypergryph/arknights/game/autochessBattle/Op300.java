package com.hypergryph.arknights.game.autochessBattle;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;

/**
 * op300（对局初始化）的模板改写器。
 *
 * 不做整包重新序列化，而是「按语法走一遍、顺手把要换的字段换掉、其余字节原样搬」，
 * 这样只要 skip 逻辑对，输出就必然和模板同构，风险比重新组装小得多。
 *
 * 语法（4 份官服样本逐字节 round-trip 验证过）：
 * <pre>
 * str16 mode | str16 stage | str16 boss[2] | u32 0x908d6aee | u16 x
 * | u8 nBands + nBands×str16
 * | u16 nPlayers
 * | nPlayers × { str16 uid | u8 flag | u16 nChess | nChess×chessEntry | profile }
 * | 初始局面快照（原样保留）
 * </pre>
 * chessEntry = 6×str16 + u8 + u8 + u16 + u8 + n×str16 + u8
 * profile    = str16 band|nick|num|tag|avatar|char|skin, u16 e1, u16 e2, u8, str16 bg, u8, str16 ac,
 *              u16 nSlots, nSlots×(str16 bandId, u16 nIdx, nIdx×u16)
 */
final class Op300 {

    private final byte[] in;
    private final ByteBuf out;
    private int i;

    private Op300(byte[] in) {
        this.in = in;
        this.out = Unpooled.buffer(in.length + 1024);
    }

    /**
     * 用本局真实名片替换模板里的玩家身份；玩家数量与模板不一致时原样返回（并记日志）。
     *
     * @param tpl 抓包里的 op300 payload
     * @param ctx 本局上下文（可为 null）
     * @param self 连接的 uid，仅用于日志
     * @return 新的 op300 payload；失败时返回 tpl
     */
    static byte[] rebuild(byte[] tpl, AutoChessBattleContext.Ctx ctx, String self) {
        if (tpl == null || tpl.length < 32) {
            return tpl;
        }
        try {
            return rebuildStrict(tpl, ctx, self);
        } catch (Exception e) {
            com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                    "[autochess][battle] op300 改写失败，回退原包: " + e);
            return tpl;
        }
    }

    /** 同 {@link #rebuild} 但失败直接抛（自检用，避免「异常 → 返回原包 → 看起来相等」的假 PASS） */
    static byte[] rebuildStrict(byte[] tpl, AutoChessBattleContext.Ctx ctx, String self) {
        Op300 r = new Op300(tpl);
        try {
            return r.doRebuild(ctx, self);
        } finally {
            if (r.out.refCnt() > 0) {
                r.out.release();
            }
        }
    }

    /**
     * 自检：不替换任何字段时，改写结果必须与原包逐字节相同。
     * 这等价于验证 skip 语法（str16 长度、chessEntry、profile 槽位表）没有走错位。
     */
    static boolean selfCheck(byte[] tpl) {
        if (tpl == null) {
            return false;
        }
        try {
            byte[] back = rebuildStrict(tpl, null, "selfcheck");
            return java.util.Arrays.equals(tpl, back);
        } catch (Exception e) {
            com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                    "[autochess][battle] op300 语法自检异常: " + e);
            return false;
        }
    }

    /** 只读出模板里的 nPlayers，用于选回放文件 */
    static int playerCount(byte[] tpl) {        if (tpl == null) {
            return 0;
        }
        try {
            Op300 r = new Op300(tpl);
            r.skipStr();
            r.skipStr();
            r.skipStr();
            r.skipStr();
            r.i += 4;                       // magic
            r.i += 2;                       // x
            int nb = r.in[r.i] & 0xff;
            r.i += 1;
            for (int k = 0; k < nb; k++) {
                r.skipStr();
            }
            return r.u16();
        } catch (Exception e) {
            return 0;
        }
    }

    // ── 基础读写（读数只推进 i，写由调用方决定） ─────────────────

    private int u8() {
        return in[i++] & 0xff;
    }

    private int u16() {
        int v = ((in[i] & 0xff) << 8) | (in[i + 1] & 0xff);
        i += 2;
        return v;
    }

    private void skip(int n) {
        out.writeBytes(in, i, n);
        i += n;
    }

    private void skipStr() {
        int n = u16();
        i += n;
    }

    /** str16：v 为 null 时原样搬，否则换成 v */
    private void str(String v) {
        int n = u16();
        if (v == null) {
            out.writeShort(n);
            out.writeBytes(in, i, n);
        } else {
            byte[] b = v.getBytes(StandardCharsets.UTF_8);
            out.writeShort(b.length);
            out.writeBytes(b);
        }
        i += n;
    }

    private void copyU8() {
        out.writeByte(u8());
    }

    private void copyU16() {
        out.writeShort(u16());
    }

    // ── 结构 ────────────────────────────────────────────────────

    private byte[] doRebuild(AutoChessBattleContext.Ctx ctx, String self) {
        str(null);                      // mode（保持模板：要和回放的推送一致）
        str(null);                      // stage
        str(null);                      // boss1
        str(null);                      // boss2
        skip(4);                        // magic
        skip(2);                        // x
        int nBands = u8();
        out.writeByte(nBands);
        for (int k = 0; k < nBands; k++) {
            str(null);
        }
        int nPlayers = u16();
        out.writeShort(nPlayers);

        boolean canSwap = ctx != null && ctx.players.size() == nPlayers;
        if (ctx != null && !canSwap) {
            com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                    "[autochess][battle] 房间人数 " + ctx.players.size() + " ≠ 回放模板人数 " + nPlayers
                            + "，op300 身份不做替换（self=" + self + "）");
        }
        for (int k = 0; k < nPlayers; k++) {
            AutoChessBattleContext.Player p = canSwap ? ctx.players.get(k) : null;
            str(p == null ? null : p.uidStr);        // uid
            copyU8();                                // flag
            int nChess = u16();
            out.writeShort(nChess);
            for (int c = 0; c < nChess; c++) {
                chessEntry();
            }
            profile(p);
        }
        // 初始局面快照：原样搬完
        skip(in.length - i);
        byte[] res = new byte[out.readableBytes()];
        out.getBytes(out.readerIndex(), res);
        out.release();
        com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                "[autochess][battle] op300 改写完成 self=" + self + " 人数=" + nPlayers
                        + " 模板 " + in.length + "B → " + res.length + "B"
                        + (canSwap ? "（已替换真实名片）" : "（未替换）"));
        return res;
    }

    private void chessEntry() {
        for (int k = 0; k < 6; k++) {       // chessId, charId, variant, equipA, equipB, skin
            str(null);
        }
        copyU8();                            // a
        copyU8();                            // b
        copyU16();                           // c
        int nb = u8();
        out.writeByte(nb);
        for (int k = 0; k < nb; k++) {
            str(null);                       // 自制/自选盟约名
        }
        copyU8();                            // trail
    }

    private void profile(AutoChessBattleContext.Player p) {
        str(p == null ? null : p.bandId);        // band
        str(p == null ? null : p.nick);          // nick
        str(p == null ? null : p.num);           // nickNumber
        str(p == null ? null : p.avatarType);    // avatarType（官服恒为 "ICON"）
        str(p == null ? null : p.avatar);        // avatarId
        str(p == null ? null : p.secretary);     // 看板干员
        str(p == null ? null : p.skin);          // 看板皮肤
        copyU16();                               // e1（官服 0x0100/0x0200）
        copyU16();                               // e2
        copyU8();                                // unk
        str(null);                               // bg
        copyU8();                                // unk2
        str(null);                               // ac
        int n = u16();
        out.writeShort(n);
        for (int k = 0; k < n; k++) {
            str(null);                           // 盟约 id
            int m = u16();
            out.writeShort(m);
            for (int j = 0; j < m; j++) {
                copyU16();                       // 棋子序号
            }
        }
    }
}
