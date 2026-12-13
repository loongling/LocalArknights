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

    /**
     * 曾经误当成「magic」的常量 —— 其实是某局抓包里的 {@code stageSeed}（每局随机）。
     * 现在只作为文档保留，实际值来自 {@code Ctx.stageSeed}。
     */
    static final int SEED_SAMPLE = (int) 0x908d6aeeL;

    /** uidIndex 之后紧跟 bannedBonds 的 u16 计数，高字节恒 0（10 条实测） */
    static final int BANNED_HIGH_BYTE = 0;

    /** 官方 10 个盟约（顺序实测自抓包） */
    static final String[] BANDS = {
            "kazimierzShip", "deputShip", "preciShip", "egirShip", "sargonShip",
            "skillfulShip", "arcaneShip", "swiftShip", "iberiaShip", "lethaniaShip",
    };

    /**
     * 从零合成一份 op300：头部完全按官方语法生成，**不依赖任何回放模板**。
     *
     * <p>当前快照段留空（长度 0）。快照的语义仍在逆向中，留空是为了先验证
     * 「客户端能否接受我们自己生成的头部」；字段语法见类注释。
     *
     * @param ctx 本局上下文（玩家 uid/名片/棋子池来源），为 null 时生成 0 人
     * @param mode / stage / boss1 / boss2 四个字符串
     * @return op300 payload
     */
    static byte[] synth(AutoChessBattleContext.Ctx ctx,
                        String mode, String stage, String boss1, String boss2) {
        ByteBuf out = Unpooled.buffer(1024);
        writeStr(out, mode);
        writeStr(out, stage);
        writeStr(out, boss1);
        writeStr(out, boss2);
        int seed = ctx == null || ctx.stageSeed == 0
                ? (int) (System.currentTimeMillis() / 1000L) : ctx.stageSeed;
        out.writeInt(seed);                        // 4. stageSeed（每局随机，取 Ctx）
        out.writeByte(1);                          // 5. uidIndex = 1（每连接单玩家视角）
        out.writeShort(BANDS.length);              // 6. bannedBonds 计数
        for (String b : BANDS) {
            writeStr(out, b);
        }
        java.util.List<AutoChessBattleContext.Player> ps =
                ctx == null || ctx.players == null ? java.util.List.of() : ctx.players;
        out.writeShort(ps.size());
        for (int k = 0; k < ps.size(); k++) {
            AutoChessBattleContext.Player p = ps.get(k);
            writeStr(out, p == null ? null : p.uidStr);
            out.writeByte(k + 1);                      // flag = uidIndex
            java.util.List<String> pool = chessPoolOf(p == null
                    ? java.util.Set.of() : p.ownedCharIds);
            out.writeShort(pool.size());               // nChess：由拥有干员映射
            for (String chessId : pool) {
                writeChessEntry(out, chessId);
            }
            // profile：官服 7 串实测 = band, nick, nickNumber, avatarType, avatarId, secretary, skin
            //   P2: band_dance / killer / 3276 / ICON / avatar_def_10 / char_373_lionhd / char_373_lionhd#1
            //   P3: band_amiya / 灵九心 / 3576 / (空) / (空) / char_243_waaifu / char_243_waaifu#2
            // 注意：**skin 必须属于 secretary**，否则客户端加载不到立绘/头像 → 战斗 HUD 里只剩名字没有图案。
            String sec = p == null ? null : p.secretary;
            String skin = p == null ? null : p.skin;
            String avType = p == null ? null : p.avatarType;
            String av = p == null ? null : p.avatar;
            if (sec == null || sec.isEmpty()) {
                sec = "char_002_amiya";
            }
            if (skin == null || skin.isEmpty()
                    || !(skin.startsWith(sec + "#") || skin.startsWith(sec + "@"))) {
                skin = sec + "#1";
            }
            if (avType == null) {
                avType = "ICON";
            }
            if (av == null || av.isEmpty() || "0".equals(av)) {
                av = "avatar_def_10";
            }
            writeStr(out, p == null ? null : p.bandId);
            writeStr(out, p == null ? null : p.nick);
            writeStr(out, p == null ? null : p.num);
            writeStr(out, avType);
            writeStr(out, av);
            writeStr(out, sec);
            writeStr(out, skin);
            com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                    "[autochess][battle] profile[" + k + "] band=" + (p == null ? null : p.bandId)
                            + " nick=" + (p == null ? null : p.nick)
                            + " num=" + (p == null ? null : p.num)
                            + " avType=" + avType + " av=" + av
                            + " sec=" + sec + " skin=" + skin);
            out.writeShort(0);                         // e1
            out.writeShort(0);                         // e2
            out.writeByte(0);                          // unk
            writeStr(out, "nc_rhodes_default");         // bg
            out.writeByte(0);                          // unk2
            writeStr(out, "ac_n_initial");             // ac
            writeSlots(out, pool, k, BANDS);            // 盟约 → 棋子序号
        }
        // 8. sceneDetail（AutoChessBattleSceneStatus）：auto=自己生成 / hex=配置注入 / off=不写
        String sdMode = sceneDetailMode();
        byte[] sceneDetail;
        if ("off".equals(sdMode)) {
            sceneDetail = null;
        } else if ("hex".equals(sdMode)) {
            sceneDetail = sceneDetailOf();
        } else {
            sceneDetail = buildSceneStatus(ctx, ps);
        }
        if (sceneDetail != null && sceneDetail.length > 0) {
            out.writeBytes(sceneDetail);
        }
        // 9. enemyTypes：u16 计数 + n × str16（实测 REBORN / TIMES / CRITIC）
        String[] types = enemyTypesOf();
        out.writeShort(types.length);
        for (String t : types) {
            writeStr(out, t);
        }
        byte[] res = new byte[out.readableBytes()];
        out.getBytes(out.readerIndex(), res);
        out.release();
        LAST_SCENE_DETAIL_LEN = sceneDetail == null ? 0 : sceneDetail.length;
        com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                "[autochess][battle] 合成 op300：人数=" + ps.size() + " 长度=" + res.length
                        + "B sceneDetail=" + LAST_SCENE_DETAIL_LEN
                        + "B(" + sdMode + ") enemyTypes=" + types.length);
        return res;
    }

    /** 最近一次 synth 写的 sceneDetail 长度（自检用） */
    private static volatile int LAST_SCENE_DETAIL_LEN = 0;

    static int lastSceneDetailLen() {
        return LAST_SCENE_DETAIL_LEN;
    }

    /** 默认敌人词条（实测自抓包） */
    static final String[] DEFAULT_ENEMY_TYPES = {"REBORN", "TIMES", "CRITIC"};

    /** 读 server.autochess.enemyTypes（逗号分隔）覆盖默认值 */
    static String[] enemyTypesOf() {
        try {
            com.alibaba.fastjson.JSONObject cfg =
                    com.hypergryph.arknights.ArknightsApplication.serverConfig;
            com.alibaba.fastjson.JSONObject server = cfg == null ? null : cfg.getJSONObject("server");
            com.alibaba.fastjson.JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            String v = ac == null ? null : ac.getString("enemyTypes");
            if (v == null || v.trim().isEmpty()) {
                return DEFAULT_ENEMY_TYPES;
            }
            java.util.List<String> list = new java.util.ArrayList<>();
            for (String one : v.split(",")) {
                if (!one.trim().isEmpty()) {
                    list.add(one.trim());
                }
            }
            return list.isEmpty() ? DEFAULT_ENEMY_TYPES : list.toArray(new String[0]);
        } catch (Exception e) {
            return DEFAULT_ENEMY_TYPES;
        }
    }

    /**
     * 生成 sceneDetail（= {@code AutoChessBattleSceneStatus}）。
     *
     * <p>字段宽度依据 §34.98 的反汇编（sbyte/int32/u8/int64 + list），元素类
     * {@code AutoChessBattlePlayerRuntimeInfo} 的 10 个字段宽度仍是推测；
     * 末尾 10 个字段先统一写「空列表（u16 0）」，靠客户端日志逐步校正。
     */
    static byte[] buildSceneStatus(AutoChessBattleContext.Ctx ctx,
                                   java.util.List<AutoChessBattleContext.Player> ps) {
        ByteBuf out = Unpooled.buffer(256);
        // 头 11 字节（实测：u8 obUidIndex | u8 state | u8 round | i64 forceEndTs）
        out.writeByte(1);                                   // 0 obUidIndex
        out.writeByte(1);                                   // 1 state
        out.writeByte(1);                                   // 2 round
        out.writeLong(System.currentTimeMillis() / 1000L + 2400L); // 3 forceEndTs
        int n = ps == null ? 0 : ps.size();
        out.writeShort(n);                                  // 4 runtimePlayers 计数
        // 元素实测 14 字节，抓包里 4 条分别是：
        //   04 00 00 01 00×10 / 01 00 01 01 00×10 / 02 00 00 01 00×10 / 03 00 00 01 00×10
        // 即 uidIndex | gameFinish=0 | connectState(自己=1，他人=0) | shopLv=1 | 其余 10 字节全 0。
        // 注意：与 302 的玩家块**不同**（302 的 r2 恒为 1、hp 在 r5），不能复用。
        for (int i = 0; i < n; i++) {
            AutoChessBattleContext.Player p = ps.get(i);
            out.writeByte(i + 1);                                   // uidIndex
            out.writeByte(0);                                       // gameFinish
            out.writeByte(i == 0 ? 1 : 0);                          // connectState
            out.writeByte(p == null ? 1 : Math.max(1, p.shopLv));   // shopLv
            for (int z = 0; z < 10; z++) {                          // 其余字段：全 0
                out.writeByte(0);
            }
        }
        // 5..14：先全部当空列表写（u16 0），靠客户端日志校正
        for (int k = 5; k <= 14; k++) {
            out.writeShort(0);
        }
        byte[] res = new byte[out.readableBytes()];
        out.getBytes(out.readerIndex(), res);
        out.release();
        return res;
    }

    /** sceneDetail 的生成模式：auto（默认，自己生成）/ hex（用配置）/ off（不写） */
    static String sceneDetailMode() {
        try {
            com.alibaba.fastjson.JSONObject cfg =
                    com.hypergryph.arknights.ArknightsApplication.serverConfig;
            com.alibaba.fastjson.JSONObject server = cfg == null ? null : cfg.getJSONObject("server");
            com.alibaba.fastjson.JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            String m = ac == null ? null : ac.getString("sceneDetailMode");
            return m == null || m.trim().isEmpty() ? "auto" : m.trim().toLowerCase();
        } catch (Exception e) {
            return "auto";
        }
    }

    /** 读 server.autochess.sceneDetailHex（十六进制）作为 sceneDetail 段；空表示不写 */
    static byte[] sceneDetailOf() {
        try {
            com.alibaba.fastjson.JSONObject cfg =
                    com.hypergryph.arknights.ArknightsApplication.serverConfig;
            com.alibaba.fastjson.JSONObject server = cfg == null ? null : cfg.getJSONObject("server");
            com.alibaba.fastjson.JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            String hex = ac == null ? null : ac.getString("sceneDetailHex");
            if (hex == null || hex.trim().isEmpty()) {
                return null;
            }
            hex = hex.trim();
            if (hex.length() % 2 != 0) {
                return null;
            }
            byte[] out = new byte[hex.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** 自校验（默认 sceneDetail 长度为 0） */
    static boolean synthSelfCheck(byte[] payload) {
        return synthSelfCheck(payload, LAST_SCENE_DETAIL_LEN);
    }

    /**
     * 自校验：合成结果必须能被自家解析器完整读回，且尾部无残留。
     *
     * @param sceneDetailLen sceneDetail 段的字节数（语法未解，只能按长度跳过）
     */
    static boolean synthSelfCheck(byte[] payload, int sceneDetailLen) {
        if (payload == null) {
            return false;
        }
        try {
            int players = playerCount(payload);
            if (players < 0 || players > 8) {
                return false;
            }
            R r = new R(payload);
            r.skipStr();
            r.skipStr();
            r.skipStr();
            r.skipStr();
            r.i += 4;                              // stageSeed（每局不同，不校验值）
            if (r.u8() != 1) {
                return false;                      // uidIndex
            }
            int nb = r.u16();
            if (nb != BANDS.length) {
                return false;
            }
            for (int i = 0; i < nb; i++) {
                r.skipStr();
            }
            int np = r.u16();
            for (int k = 0; k < np; k++) {
                r.skipStr();
                r.u8();
                int nChess = r.u16();
                for (int c = 0; c < nChess; c++) {
                    for (int i = 0; i < 6; i++) {
                        r.skipStr();
                    }
                    r.u8();
                    r.u8();
                    r.u16();
                    int nbx = r.u8();
                    for (int i = 0; i < nbx; i++) {
                        r.skipStr();
                    }
                    r.u8();
                }
                for (int i = 0; i < 7; i++) {
                    r.skipStr();
                }
                r.u16();
                r.u16();
                r.u8();
                r.skipStr();
                r.u8();
                r.skipStr();
                int nslots = r.u16();
                for (int i = 0; i < nslots; i++) {
                    r.skipStr();
                    int m = r.u16();
                    r.i += m * 2;
                }
            }
            r.i += Math.max(0, sceneDetailLen);         // 8. sceneDetail（按长度跳过）
            int nTypes = r.u16();                       // 9. enemyTypes
            for (int i = 0; i < nTypes; i++) {
                r.skipStr();
            }
            boolean ok = r.i == payload.length;
            if (!ok) {
                System.err.println("[autochess] synthSelfCheck 偏移不符: 读完 " + r.i + " / 总长 " + payload.length);
            }
            return ok;
        } catch (Exception e) {
            System.err.println("[autochess] synthSelfCheck 异常: " + e);
            return false;
        }
    }

    /**
     * 写一条 chessEntry：6×str16 + u8 a + u8 b + u16 c + u8 nb + nb×str16 + u8 trail。
     *
     * <p>字段取值：chessId 来自池子；charId / defaultUniEquipId 来自 charShopChessDatas；
     * skin 用 {@code charId + "#1"}（抓包实测形态）；a=1、b=0、c=256、trail=0 是目前抓包里
     * 「已解锁未精炼」的常见组合（a 实测有 0/1/2/4，c 实测 0/256/512，规则仍未完全定死）。
     */
    static void writeChessEntry(ByteBuf out, String chessId) {
        com.alibaba.fastjson.JSONObject e = shopChessTable().getJSONObject(chessId);
        String charId = e == null ? "" : String.valueOf(e.getString("charId"));
        String uniequip = e == null ? "" : String.valueOf(e.getString("defaultUniEquipId"));
        if ("null".equals(uniequip)) {
            uniequip = "";
        }
        writeStr(out, chessId);
        writeStr(out, charId);
        writeStr(out, "");                          // variant
        writeStr(out, "");                          // 装备格 1
        writeStr(out, uniequip);
        writeStr(out, charId.isEmpty() ? "" : charId + "#1");
        out.writeByte(1);                           // a
        out.writeByte(0);                           // b
        out.writeShort(256);                        // c
        out.writeByte(0);                           // nb
        out.writeByte(0);                           // trail
    }

    private static void writeStr(ByteBuf out, String v) {
        byte[] b = (v == null ? "" : v).getBytes(StandardCharsets.UTF_8);
        out.writeShort(b.length);
        out.writeBytes(b);
    }

    /** 只读解析器（自校验用） */
    static final class R {
        final byte[] b;
        int i;

        R(byte[] b) {
            this.b = b;
        }

        int u8() {
            return b[i++] & 0xff;
        }

        int u16() {
            int v = ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
            i += 2;
            return v;
        }

        long u32() {
            long v = ((long) (b[i] & 0xff) << 24) | ((b[i + 1] & 0xff) << 16)
                    | ((b[i + 2] & 0xff) << 8) | (b[i + 3] & 0xff);
            i += 4;
            return v;
        }

        void skipStr() {
            int n = u16();
            i += n;
        }
    }

    /** chessId → {charId, chessType, isHidden, goldenChessId, …}，懒加载自 activity_table */
    private static volatile com.alibaba.fastjson.JSONObject SHOP_CHESS = null;

    /**
     * 读 {@code activity_table.activity.AUTOCHESS.act3autochess.<ver>.charShopChessDatas}。
     *
     * <p>这张表是 chessId → charId 的唯一来源（实测 155 条：PRESET 76 / NORMAL 67 / DIY 12），
     * 已验证 {@code chess_char_1_01_a → char_4207_branch} 与抓包 op300 完全一致。
     */
    static com.alibaba.fastjson.JSONObject shopChessTable() {
        com.alibaba.fastjson.JSONObject t = SHOP_CHESS;
        if (t != null) {
            return t;
        }
        synchronized (Op300.class) {
            if (SHOP_CHESS != null) {
                return SHOP_CHESS;
            }
            com.alibaba.fastjson.JSONObject out = new com.alibaba.fastjson.JSONObject(true);
            try {
                java.nio.file.Path p = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                String txt = new String(java.nio.file.Files.readAllBytes(p),
                        java.nio.charset.StandardCharsets.UTF_8);
                com.alibaba.fastjson.JSONObject root =
                        com.alibaba.fastjson.JSON.parseObject(txt);
                com.alibaba.fastjson.JSONObject act = root == null ? null
                        : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    String bestKey = null;
                    for (String k : act.keySet()) {
                        if (bestKey == null || k.compareTo(bestKey) > 0) {
                            bestKey = k;
                        }
                    }
                    com.alibaba.fastjson.JSONObject best =
                            bestKey == null ? null : act.getJSONObject(bestKey);
                    com.alibaba.fastjson.JSONObject shop =
                            best == null ? null : best.getJSONObject("charShopChessDatas");
                    if (shop != null) {
                        out = shop;
                    }
                }
                com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                        "[autochess] charShopChessDatas 载入 {} 条", out.size());
            } catch (Exception e) {
                com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                        "[autochess] 读取 charShopChessDatas 失败: " + e);
            }
            SHOP_CHESS = out;
            return out;
        }
    }

    /** chessId → {identifier, bondIds, …}，懒加载自 charChessDataDict */
    private static volatile com.alibaba.fastjson.JSONObject CHESS_DATA = null;

    static com.alibaba.fastjson.JSONObject chessDataTable() {
        com.alibaba.fastjson.JSONObject t = CHESS_DATA;
        if (t != null) {
            return t;
        }
        synchronized (Op300.class) {
            if (CHESS_DATA != null) {
                return CHESS_DATA;
            }
            com.alibaba.fastjson.JSONObject out = new com.alibaba.fastjson.JSONObject(true);
            try {
                java.nio.file.Path p = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                String txt = new String(java.nio.file.Files.readAllBytes(p),
                        java.nio.charset.StandardCharsets.UTF_8);
                com.alibaba.fastjson.JSONObject root =
                        com.alibaba.fastjson.JSON.parseObject(txt);
                com.alibaba.fastjson.JSONObject act = root == null ? null
                        : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    String bestKey = null;
                    for (String k : act.keySet()) {
                        if (bestKey == null || k.compareTo(bestKey) > 0) {
                            bestKey = k;
                        }
                    }
                    com.alibaba.fastjson.JSONObject best =
                            bestKey == null ? null : act.getJSONObject(bestKey);
                    com.alibaba.fastjson.JSONObject d =
                            best == null ? null : best.getJSONObject("charChessDataDict");
                    if (d != null) {
                        out = d;
                    }
                }
                com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                        "[autochess] charChessDataDict 载入 {} 条", out.size());
            } catch (Exception e) {
                com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                        "[autochess] 读取 charChessDataDict 失败: " + e);
            }
            CHESS_DATA = out;
            return out;
        }
    }

    /**
     * 写 profile 的 slots：{@code u16 nSlots} + nSlots × { str16 band, u16 n, n × u16 identifier }。
     *
     * <p>规则（抓包核对）：每个 band 列出**该玩家池子里** bondIds 含该 band 的棋子的
     * {@code identifier}。抓包里那些「表中有、抓包没有」的 id 恰好都是 {@code _b}（黄金）变体，
     * 说明只列 a 版；band 顺序按玩家序号轮转（实测各玩家的 slots 首项不同）。
     */
    static void writeSlots(ByteBuf out, java.util.List<String> pool, int playerIdx,
                           String[] bands) {
        com.alibaba.fastjson.JSONObject data = chessDataTable();
        // band -> 该玩家池内 identifier 列表（保持池子顺序）
        java.util.Map<String, java.util.List<Integer>> map = new java.util.LinkedHashMap<>();
        for (String chessId : pool) {
            com.alibaba.fastjson.JSONObject e = data.getJSONObject(chessId);
            if (e == null) {
                continue;
            }
            Integer ident = e.getInteger("identifier");
            if (ident == null) {
                continue;
            }
            com.alibaba.fastjson.JSONArray bonds = e.getJSONArray("bondIds");
            if (bonds == null) {
                continue;
            }
            for (int i = 0; i < bonds.size(); i++) {
                String band = bonds.getString(i);
                if (band != null) {
                    map.computeIfAbsent(band, k -> new java.util.ArrayList<>()).add(ident);
                }
            }
        }
        java.util.List<String> order = new java.util.ArrayList<>();
        for (int i = 0; i < bands.length; i++) {
            order.add(bands[(i + Math.max(0, playerIdx)) % bands.length]);
        }
        out.writeShort(order.size());
        for (String band : order) {
            java.util.List<Integer> ids = map.get(band);
            writeStr(out, band);
            if (ids == null) {
                out.writeShort(0);
            } else {
                out.writeShort(ids.size());
                for (Integer id : ids) {
                    out.writeShort(id);
                }
            }
        }
    }

    /** enemyInfoDict 缓存（FLY/GROUND/... → 敌人 id 列表） */
    private static volatile com.alibaba.fastjson.JSONObject ENEMY_INFO = null;

    static com.alibaba.fastjson.JSONObject enemyInfoTable() {
        com.alibaba.fastjson.JSONObject t = ENEMY_INFO;
        if (t != null) {
            return t;
        }
        synchronized (Op300.class) {
            if (ENEMY_INFO != null) {
                return ENEMY_INFO;
            }
            com.alibaba.fastjson.JSONObject out = new com.alibaba.fastjson.JSONObject(true);
            try {
                java.nio.file.Path p = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                com.alibaba.fastjson.JSONObject root = com.alibaba.fastjson.JSON.parseObject(
                        new String(java.nio.file.Files.readAllBytes(p),
                                java.nio.charset.StandardCharsets.UTF_8));
                com.alibaba.fastjson.JSONObject act = root == null ? null
                        : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    String bestKey = null;
                    for (String k : act.keySet()) {
                        if (bestKey == null || k.compareTo(bestKey) > 0) {
                            bestKey = k;
                        }
                    }
                    com.alibaba.fastjson.JSONObject best =
                            bestKey == null ? null : act.getJSONObject(bestKey);
                    com.alibaba.fastjson.JSONObject e =
                            best == null ? null : best.getJSONObject("enemyInfoDict");
                    if (e != null) {
                        out = e;
                    }
                }
            } catch (Exception e) {
                com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                        "[autochess] 读取 enemyInfoDict 失败: " + e);
            }
            ENEMY_INFO = out;
            return out;
        }
    }

    /**
     * 第 round 回合的敌人组：{@code [[enemyId, count], …]}。
     *
     * <p>数据来自 `activity_table.enemyInfoDict`（9 组敌人池）。按回合确定性地选池与数量，
     * 不依赖任何回放文件。返回 null 表示表缺失（调用方写空列表）。
     */
    static java.util.List<Object[]> roundEnemiesOf(int round) {
        com.alibaba.fastjson.JSONObject t = enemyInfoTable();
        if (t == null || t.isEmpty()) {
            return null;
        }
        java.util.List<String> cats = new java.util.ArrayList<>(t.keySet());
        java.util.Collections.sort(cats);
        String cat = cats.get(Math.max(0, (round - 1)) % cats.size());
        com.alibaba.fastjson.JSONArray pool = t.getJSONArray(cat);
        if (pool == null || pool.isEmpty()) {
            return null;
        }
        int cnt = Math.min(pool.size(), 2);
        int per = 2 + Math.max(0, (round - 1) / 3);
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < cnt; i++) {
            out.add(new Object[]{pool.getString(i), per});
        }
        return out;
    }

    /** bandId → 初始血量（bandDataListDict[bandId].totalHp，缺省 25） */
    static volatile com.alibaba.fastjson.JSONObject BAND_TABLE = null;

    static com.alibaba.fastjson.JSONObject bandTable() {
        com.alibaba.fastjson.JSONObject t = BAND_TABLE;
        if (t != null) {
            return t;
        }
        synchronized (Op300.class) {
            if (BAND_TABLE != null) {
                return BAND_TABLE;
            }
            com.alibaba.fastjson.JSONObject out = new com.alibaba.fastjson.JSONObject(true);
            try {
                java.nio.file.Path p = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                com.alibaba.fastjson.JSONObject root = com.alibaba.fastjson.JSON.parseObject(
                        new String(java.nio.file.Files.readAllBytes(p),
                                java.nio.charset.StandardCharsets.UTF_8));
                com.alibaba.fastjson.JSONObject act = root == null ? null
                        : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    String bestKey = null;
                    for (String k : act.keySet()) {
                        if (bestKey == null || k.compareTo(bestKey) > 0) {
                            bestKey = k;
                        }
                    }
                    com.alibaba.fastjson.JSONObject best =
                            bestKey == null ? null : act.getJSONObject(bestKey);
                    com.alibaba.fastjson.JSONObject bd =
                            best == null ? null : best.getJSONObject("bandDataListDict");
                    if (bd != null) {
                        out = bd;
                    }
                }
            } catch (Exception e) {
                com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                        "[autochess] 读取 bandDataListDict 失败: " + e);
            }
            BAND_TABLE = out;
            return out;
        }
    }

    /**
     * 盟约决定初始血量：{@code bandDataListDict[bandId].totalHp}（表里 20~40）。
     *
     * <p>实测 302 的玩家块里 HP 就是 22~28，与各自盟约的 totalHp 对应；
     * 我们之前对所有玩家写死 25，导致「盟约和 HP 没绑定」。
     */
    static int bandHp(String bandId) {
        if (bandId == null || bandId.isEmpty()) {
            return 25;
        }
        com.alibaba.fastjson.JSONObject e = bandTable().getJSONObject(bandId);
        if (e == null || e.get("totalHp") == null) {
            return 25;
        }
        return e.getIntValue("totalHp");
    }

    /**
     * 盟约 → 战斗里的效果 id（{@code bandDataListDict[bandId].effectId}，形如 {@code aceffect_band_104}）。
     *
     * <p>实测 302 的 {@code selfBattleInfos} 每人块里带一个 {@code aceffect_band_*},
     * 战斗 HUD 的盟约就是靠它渲染的（不是 profile 里的 {@code band_*}）。
     */
    static String bandEffectId(String bandId) {
        if (bandId == null || bandId.isEmpty()) {
            return "";
        }
        com.alibaba.fastjson.JSONObject e = bandTable().getJSONObject(bandId);
        if (e == null) {
            return "";
        }
        String eff = e.getString("effectId");
        return eff == null ? "" : eff;
    }

    /**
     * 玩家拥有的干员 → 棋子池（chessId 列表，按表内顺序）。
     *
     * <p>规则（依据抓包核对：300 干员的账号实测池子 85 条，本方法用当月名册算得 87，
     * 差的 2 个是两次快照之间新获得的干员）：取 {@code charShopChessDatas} 里
     * {@code charId} 属于该玩家、且 {@code isHidden != true}、{@code chessType != "DIY"} 的条目。
     */
    static java.util.List<String> chessPoolOf(java.util.Collection<String> ownedCharIds) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (ownedCharIds == null || ownedCharIds.isEmpty()) {
            return out;
        }
        java.util.Set<String> owned = new java.util.HashSet<>(ownedCharIds);
        com.alibaba.fastjson.JSONObject shop = shopChessTable();
        for (String chessId : shop.keySet()) {
            com.alibaba.fastjson.JSONObject e = shop.getJSONObject(chessId);
            if (e == null || e.getBooleanValue("isHidden")) {
                continue;
            }
            if ("DIY".equals(e.getString("chessType"))) {
                continue;
            }
            String charId = e.getString("charId");
            if (charId != null && owned.contains(charId)) {
                out.add(chessId);
            }
        }
        return out;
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
