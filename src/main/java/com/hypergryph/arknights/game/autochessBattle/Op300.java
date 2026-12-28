package com.hypergryph.arknights.game.autochessBattle;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;

/**
 * op300（{@code AutoChessBattleSceneAllStateSyncDn}）的解析 / 改写 / 从零合成。
 *
 * <p>官方 schema（C# 类 {@code AutoChessBattleAllStateSyncData} 字段序 + 抓包逐字节核对，
 * 见 {@code work/notes/_S_op300.md} / §34.154–§34.195）：
 * <pre>
 * str16  modeId
 * str16  stageId
 * str16  bossId
 * str16  hiddenBossId
 * i32    stageSeed
 * u8     uidIndex
 * list   bannedBonds              u16 n + n × str16
 * list   staticPlayers            u16 n + n × AutoChessBattlePlayerStaticInfo
 *        PlayerStaticInfo = str16 uid | u8 index | list squad
 *                         | str16 bandId | PlayerCardInfo | str16 autoChessSkin
 *                         | list bannedUnits
 *        SquadSlot        = 6×str16(chessId,charId,tmplId,cultivateEffectId,currentEquip,skinId)
 *                         | u8 type(AutoChessCharType) | u8 potentialRank
 *                         | u16 skillIndex(LE) | u8 nb + nb×str16 bondList | u8 isBanned
 *        PlayerCardInfo   = 6×str16(bandId 之后的 nickName,nickNumber,avatarType,avatarId,
 *                                   secretary,secretarySkinId)
 *                         | u8 secretarySkinSp | i32 level | str16 nameCardSkin
 *                         | u8 nameCardSkinTmpl | str16 autoChessSkin
 *                         | list bannedUnits = u16 n + n×(str16 bondId | u16 m | m×u16 identifier)
 * sceneDetail  AutoChessBattleSceneStatus（op302 的负载，同一套线格式；下面 buildSceneStatus）
 * list   enemyTypes               u16 n + n × str16
 * </pre>
 *
 * <p>关键实测（官方 4 人 normal 回放 op300 = 33930B；2 人 funny = 16031B）：
 * <ul>
 *   <li>stageSeed 是每局种子（不是 magic）；uidIndex=1；bannedBonds normal=10 条 / funny=2 条。</li>
 *   <li>staticPlayers：normal 4 人 squad 都是同一套 84 枚固定棋子（47 PRESET + 37 NORMAL）
 *       + 各自 DIY 1 枚；funny 为 48 PRESET + 37 NORMAL + 各自 DIY。squad 是**固定名册**
 *       （与玩家拥有干员无关），每枚棋子的 {@code type} 表示该玩家这一格用「自有 / 备用 /
 *       助战 / DIY / 预设」哪种来源；{@code bannedUnits[band]} = 该 band 全部 a 版棋子
 *       减去该玩家 squad 中属于该 band 的棋子。</li>
 *   <li>op300 的 sceneDetail（1111B，normal 4 人）与 op302 负载同为
 *       {@code AutoChessBattleSceneStatus}：初始 state=1/round=1；roundEnemies 每回合一条
 *       （只带 enemyType 与 round）；preparationStatus 每玩家一块「空商店 + 26 条 0 值盟约」；
 *       其余字段 0/空。2 人 funny 为 499B（14 回合、18 盟约）。</li>
 * </ul>
 *
 * <p>表的版本：回放对应 {@code V3_1}（§34.194：{@code chess_char_4_21_a → char_609_acguad}
 * 只在 V3_1 成立）。V3_1_1 的 identifier 有重排（如 208 变成别的棋子），不要用。
 */
public final class Op300 {

    /** 曾经误当成「magic」的常量 —— 其实是某局抓包里的 {@code stageSeed}（每局随机），仅作文档保留。 */
    static final int SEED_SAMPLE = (int) 0x908d6aeeL;

    /** 官方 normal 回放里 bannedBonds 的 10 个盟约（顺序实测自抓包）。 */
    static final String[] BANDS = {
            "kazimierzShip", "deputShip", "preciShip", "egirShip", "sargonShip",
            "skillfulShip", "arcaneShip", "swiftShip", "iberiaShip", "lethaniaShip",
    };

    /** 官方 funny 回放里 bannedBonds 的 2 个盟约（无 teamId 时的兜底）。 */
    static final String[] FUNNY_BANS = {"arcaneShip", "visiShip"};

    /**
     * 可被禁用的盟约全集（21 个），与 {@code RoomServer.BOND_IDS} 的 key 集**逐项一致且已字典序**。
     * 无 teamId 时只用 BANDS；有 teamId 时复刻 RoomServer 的确定性抽取，保证 802 与 op300 一致。
     */
    static final String[] BAN_POOL = {
            "arcaneShip", "deputShip", "docShip", "egirShip", "iberiaShip", "indomShip",
            "kazimierzShip", "kjeragShip", "lethaniaShip", "miraShip", "preciShip", "raidShip",
            "sargonShip", "siracusaShip", "skillfulShip", "steadShip", "swiftShip", "ursusShip",
            "victoriaShip", "visiShip", "yanShip",
    };

    /** 默认敌人词条（实测自 normal 抓包；funny 样本是 INVISIBLE/ELEMENT/CRITIC，可由配置覆盖）。 */
    static final String[] DEFAULT_ENEMY_TYPES = {"REBORN", "TIMES", "CRITIC"};

    /**
     * 特殊敌人类型顺序 —— {@code specialEnemyRandomTypeDict} 的 key 序；{@code enemyType} 是它的
     * 1-based 序号（SPECIAL=1, FLY=2, TIMES=3, ELEMENT=4, DOT=5, INVISIBLE=6, REFLECTION=7,
     * CRITIC=8, REBORN=9）。已用 302 的 15 个回合敌人 key 反查分类，26 条全部吻合。
     */
    static final String[] ENEMY_TYPE_ORDER = {
            "SPECIAL", "FLY", "TIMES", "ELEMENT", "DOT", "INVISIBLE", "REFLECTION", "CRITIC", "REBORN",
    };

    /**
     * 初始 sceneDetail 的 roundEnemies 调度（normal 抓包实测）：槽位字母对应 enemyTypes 下标，
     * '-' 表示 SPECIAL(1)。normal 4 人样本：B B C C S A B S C A A S S S S（15 回合）。
     * 与 302 各回合实际敌人类型逐回合对照完全一致。
     */
    private static final int[] SCHED_NORMAL = {1, 1, 2, 2, -1, 0, 1, -1, 2, 0, 0, -1, -1, -1, -1};

    /** funny 2 人样本的调度：B S A B A S S S B C C A C S（14 回合）。 */
    private static final int[] SCHED_FUNNY = {1, -1, 0, 1, 0, -1, -1, -1, 1, 2, 2, 0, 2, -1};

    private final byte[] in;
    private final ByteBuf out;
    private int i;

    private Op300(byte[] in) {
        this.in = in;
        this.out = Unpooled.buffer(in.length + 1024);
    }

    // ════════════════════════════════════════════════════════════════════
    //  模板改写（rebuild）：保留模板其余字节，只换玩家身份
    // ════════════════════════════════════════════════════════════════════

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
     * 这等价于验证 skip 语法（官方字段序、chessEntry、profile、bannedUnits）没有走错位。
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

    // ════════════════════════════════════════════════════════════════════
    //  从零合成（synth）
    // ════════════════════════════════════════════════════════════════════

    /**
     * 从零合成一份 op300：9 段全部按官方语法生成，**不依赖任何回放模板**。
     *
     * @param ctx 本局上下文（玩家 uid/名片/棋子池/teamId 来源），为 null 时生成 0 人
     * @param mode / stage / boss1 / boss2 四个字符串
     * @return op300 payload
     */
    static byte[] synth(AutoChessBattleContext.Ctx ctx,
                        String mode, String stage, String boss1, String boss2) {
        return synth(ctx, mode, stage, boss1, boss2, 1);
    }

    /**
     * 同 {@link #synth(Ctx, String, String, String, String)}，但指定「接收者自己的 uidIndex」。
     *
     * <p>官方 op300 是按接收者自视角生成的：2 人 funny 样本里收到包的玩家是 uidIndex=2，
     * 其 {@code obUidIndex}/{@code uidIndex}=2、{@code runtimePlayers} 的 connectState=1 在
     * uidIndex=2 那一条。当前 5 参版本固定 1（服务端广播同一份）；若要按人发，调用本重载并传
     * {@code self 在 ctx.players 中的下标 + 1} 即可（{@link #buildSceneStatus(Ctx,List,String,int)} 同步）。
     */
    static byte[] synth(AutoChessBattleContext.Ctx ctx,
                        String mode, String stage, String boss1, String boss2, int selfIndex) {
        String modeN = AutoChessBattleContext.normMode(mode);
        int selfIdx = Math.max(1, selfIndex);
        ByteBuf out = Unpooled.buffer(4096);
        writeStr(out, mode);
        writeStr(out, stage);
        writeStr(out, boss1);
        writeStr(out, boss2);
        int seed = ctx == null || ctx.stageSeed == 0
                ? (int) (System.currentTimeMillis() / 1000L) : ctx.stageSeed;
        out.writeInt(seed);                        // 4. stageSeed（每局随机，取 Ctx）
        out.writeByte(selfIdx & 0xff);             // 5. uidIndex（接收者自己的序号；默认 1）
        java.util.List<String> bans = bannedBondsOf(ctx, modeN);
        out.writeShort(bans.size());               // 6. bannedBonds 计数
        for (String b : bans) {
            writeStr(out, b);
        }
        java.util.List<AutoChessBattleContext.Player> ps =
                ctx == null || ctx.players == null ? java.util.List.of() : ctx.players;
        out.writeShort(ps.size());                 // 7. staticPlayers 计数
        for (int k = 0; k < ps.size(); k++) {
            AutoChessBattleContext.Player p = ps.get(k);
            Acct acct = accountOf(p);
            writeStr(out, p == null ? null : p.uidStr);
            out.writeByte(k + 1);                  // index = uidIndex
            java.util.List<String> pool = p != null && !p.allowedChess.isEmpty()
                    ? chessPoolOfAllowed(p.allowedChess)
                    : chessPoolOf(p == null ? java.util.Set.of() : p.ownedCharIds);
            out.writeShort(pool.size());           // squad 条数（= nChess）
            for (String chessId : pool) {
                writeChessEntry(out, chessId, buildOf(acct, chessId),
                        p == null ? null : p.diySquad.get(chessId));
            }
            // ── profile：bandId + PlayerCardInfo + autoChessSkin + bannedUnits ──
            // 官方 7 串：band, nick, nickNumber, avatarType, avatarId, secretary, secretarySkinId
            String sec = p == null ? null : p.secretary;
            String skin = p == null ? null : p.skin;
            String avType = p == null ? null : p.avatarType;
            String av = p == null ? null : p.avatar;
            if (sec == null || sec.isEmpty()) {
                sec = "char_002_amiya";
            }
            if (skin == null || skin.isEmpty()) {
                skin = sec + "#1";
            }
            // secretarySkinSp = 看板皮肤是否为「非本体」形态（异格/SP）：
            // 官方 P1 sec=char_002_amiya / skin=char_1001_amiya2@sale#16 → 1；
            // P0 char_1045_svash2@sale#20 与本体同名 → 0；其余 0。取皮肤基名与 secretary 比较。
            int secSkinSp = sec.isEmpty() || skinBase(skin).equals(sec) ? 0 : 1;
            if (avType == null) {
                avType = "ICON";
            }
            if (av == null || av.isEmpty() || "0".equals(av)) {
                av = "avatar_def_10";
            }
            String band = p == null ? null : p.bandId;
            if (band == null || band.isEmpty()) {
                band = "band_damaztic";            // 802 的默认盟约（未选策略时）
            }
            writeStr(out, band);
            writeStr(out, p == null ? null : p.nick);
            writeStr(out, p == null ? null : p.num);
            writeStr(out, avType);
            writeStr(out, av);
            writeStr(out, sec);
            writeStr(out, skin);
            out.writeByte(secSkinSp);              // secretarySkinSp（bool；看板皮肤非本体形态）
            out.writeInt(acct.level);              // level（i32；官方 111/89/15/18 = 账号等级）
            writeStr(out, acct.nameCardSkin);      // nameCardSkin（账号 nameCardStyle.skin.selected）
            out.writeByte(0);                      // nameCardSkinTmpl（u8；官方 4 人全 0）
            // autoChessSkin：各玩家自己的 autochessPerm.skinSelect（官方 P0/P1=ac_n_iron、P2/P3=ac_n_initial
            // 即各自选择的终端主题；2026-12-22 起不再写死 ac_n_initial）
            writeStr(out, acct.autoChessSkin);
            writeBannedUnits(out, pool, bans, acct);
            com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                    "[autochess][battle] profile[" + k + "] band=" + band
                            + " nick=" + (p == null ? null : p.nick)
                            + " num=" + (p == null ? null : p.num)
                            + " avType=" + avType + " av=" + av
                            + " sec=" + sec + " skin=" + skin
                            + " level=" + acct.level + " bg=" + acct.nameCardSkin
                            + " acSkin=" + acct.autoChessSkin
                            + " squad=" + pool.size() + " bannedBonds=" + bans.size());
        }
        // 8. sceneDetail（AutoChessBattleSceneStatus）：注入优先，其次 auto，off 不写
        String sdMode = sceneDetailMode();
        byte[] sceneDetail;
        byte[] injected = sceneDetailOf();
        if ("off".equals(sdMode)) {
            sceneDetail = null;
        } else if (injected != null && injected.length > 0) {
            sceneDetail = injected;                // sceneDetailHex 注入优先（任何模式，只要配了）
        } else if ("hex".equals(sdMode)) {
            sceneDetail = null;                    // hex 模式但没配/配错 → 不写（保持旧行为）
        } else {
            sceneDetail = buildSceneStatus(ctx, ps, modeN, selfIdx);
            if (sceneDetail != null) {
                try {
                    int end = sceneStatusEnd(sceneDetail, 0);
                    if (end != sceneDetail.length) {
                        com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                                "[autochess][battle] 合成 sceneDetail 自检偏移不符: 读完 " + end
                                        + " / 总长 " + sceneDetail.length);
                    }
                } catch (Exception e) {
                    com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                            "[autochess][battle] 合成 sceneDetail 自检异常: " + e);
                }
            }
        }
        if (sceneDetail != null && sceneDetail.length > 0) {
            out.writeBytes(sceneDetail);
        }
        // 9. enemyTypes：u16 计数 + n × str16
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
                        + "B bannedBonds=" + bans.size()
                        + " sceneDetail=" + LAST_SCENE_DETAIL_LEN
                        + "B(" + sdMode + ") enemyTypes=" + types.length);
        return res;
    }

    /** 最近一次 synth 写的 sceneDetail 长度（自检用） */
    private static volatile int LAST_SCENE_DETAIL_LEN = 0;

    static int lastSceneDetailLen() {
        return LAST_SCENE_DETAIL_LEN;
    }

    // ════════════════════════════════════════════════════════════════════
    //  sceneDetail = AutoChessBattleSceneStatus
    // ════════════════════════════════════════════════════════════════════

    /**
     * 生成初始 sceneDetail（= {@code AutoChessBattleSceneStatus}，op302 的负载同构）。
     *
     * <p>官方 op300 的初始局面（normal 4 人 = 1111B；funny 2 人 = 499B）：
     * <pre>
     *  0 obUidIndex      sbyte = 1
     *  1 state           u8    = 1（初始化）
     *  2 round           u8    = 1
     *  3 forceEndTs      i64   = 当前秒级时间戳（302 各帧也是「当前时间」）
     *  4 runtimePlayers  u16 n + n×(u8 uidIndex|u8 gameFinish|u8 connectState|u8 shopLv|
     *                             i16 hp|u8 state|u8 streak|u8 hpNotChanged|u8 hpChanged|i32 bossDamage)
     *  5 roundEnemies    u16 n + n×(u8 enemyType|str16 enemyKey=""|sbyte actionIndex=0|u8 count=0|u8 round)
     *  6 specialPreparation  null（u16 0）
     *  7 preparationStatus   u16 n + n×每人块（见 writeInitPrepBlock）
     *  8 bossRoundDetail     null（u16 0）
     *  9 selfBattleInfos     u16 0
     * 10 helpBattleInfo      null（u16 0）
     * 11 bossBattleInfo      null（u16 0）
     * 12 lastBattleResult    u16 0
     * 13 settleBattleResult  null（u16 0）
     * 14 globalBattleEffects u16 0
     * </pre>
     * 「nullable 单对象」在线上是 {@code u16 count(0/1) + count×对象}（不是 1 字节标志；
     * §34.187/§34.188 的 1 字节猜测已被 41/41 帧 + 1111B 样本推翻）。
     */
    static byte[] buildSceneStatus(AutoChessBattleContext.Ctx ctx,
                                   java.util.List<AutoChessBattleContext.Player> ps) {
        return buildSceneStatus(ctx, ps, ctx == null ? null : ctx.modeId, 1);
    }

    static byte[] buildSceneStatus(AutoChessBattleContext.Ctx ctx,
                                   java.util.List<AutoChessBattleContext.Player> ps,
                                   String mode) {
        return buildSceneStatus(ctx, ps, mode, 1);
    }

    static byte[] buildSceneStatus(AutoChessBattleContext.Ctx ctx,
                                   java.util.List<AutoChessBattleContext.Player> ps,
                                   String mode, int selfIndex) {
        String modeN = AutoChessBattleContext.normMode(mode);
        int n = ps == null ? 0 : ps.size();
        int selfIdx = n <= 0 ? 1 : Math.min(Math.max(1, selfIndex), n);
        ByteBuf out = Unpooled.buffer(1024);
        // ── 头 11 字节 ──
        out.writeByte(selfIdx);                             // 0 obUidIndex = 接收者自己
        out.writeByte(1);                                   // 1 state = 1
        out.writeByte(1);                                   // 2 round = 1
        out.writeLong(System.currentTimeMillis() / 1000L);  // 3 forceEndTs = now（官方即当前时间）
        // ── 4 runtimePlayers：14B/人 ──
        out.writeShort(n);
        for (int i = 0; i < n; i++) {
            out.writeByte(i + 1);                           // uidIndex
            out.writeByte(0);                               // gameFinish
            out.writeByte(i + 1 == selfIdx ? 1 : 0);        // connectState（自己=1，他人=0）
            out.writeByte(1);                               // shopLv（初始 1）
            out.writeShort(0);                              // hp（初始 0）
            out.writeByte(0);                               // state
            out.writeByte(0);                               // streak
            out.writeByte(0);                               // hpNotChangedStreak
            out.writeByte(0);                               // hpChangedStreak
            out.writeInt(0);                                // bossDamage
        }
        // ── 5 roundEnemies：每回合一条（只带 enemyType + round）──
        int rounds = roundCountOf(modeN);
        String[] types = enemyTypesOf();
        out.writeShort(rounds);
        for (int r = 1; r <= rounds; r++) {
            out.writeByte(slotEnemyTypeId(r, rounds, types)); // enemyType
            out.writeShort(0);                              // enemyKey = ""
            out.writeByte(0);                               // actionIndex
            out.writeByte(0);                               // count
            out.writeByte(r);                               // round
        }
        // ── 6 specialPreparation：null ──
        out.writeShort(0);
        // ── 7 preparationStatus：每人一块 ──
        out.writeShort(n);
        for (int i = 0; i < n; i++) {
            writeInitPrepBlock(out, i + 1, 1, modeN);
        }
        // ── 8..14：8 null / 9 空列表 / 10 null / 11 null / 12 空列表 / 13 null / 14 空列表
        out.writeShort(0);      // bossRoundDetail
        out.writeShort(0);      // selfBattleInfos
        out.writeShort(0);      // helpBattleInfo
        out.writeShort(0);      // bossBattleInfo
        out.writeShort(0);      // lastBattleResult
        out.writeShort(0);      // settleBattleResult
        out.writeShort(0);      // globalBattleEffects
        byte[] res = new byte[out.readableBytes()];
        out.getBytes(out.readerIndex(), res);
        out.release();
        return res;
    }

    /**
     * 初始准备块（AutoChessBattlePreparationStatus）。官方初始态（op300 的 4 块完全一致）：
     * uidIndex | hp=0(i16) | round=1 | store{level=1,其余 0,goods 空} | 5 个空列表 |
     * bonds = 该模式 activeBondIdList 的全部盟约（normal 26 / funny 18）且值全 0 |
     * selfChoice 空 | maxDeploymentCnt=0 | effectEnemies 空 | roundAnalytics 空 |
     * effectStatus 空 | battleSpecialEffects 空 | playerSkillStatus 全空。
     */
    private static void writeInitPrepBlock(ByteBuf out, int uidIndex, int round, String mode) {
        out.writeByte(uidIndex);
        out.writeShort(0);                 // hp（初始 0）
        out.writeByte(round);
        // store（StoreInfo）：level | coin | upgradePrice | refreshPrice | isSpecialGoods
        //                   | freeRefreshCnt | specialRefresh | goods | refreshSeq
        out.writeByte(1);                  // level = 1
        out.writeByte(0);                  // coin
        out.writeByte(0);                  // upgradePrice
        out.writeByte(0);                  // refreshPrice
        out.writeByte(0);                  // isSpecialGoods
        out.writeByte(0);                  // freeRefreshCnt
        out.writeByte(0);                  // specialRefresh
        out.writeShort(0);                 // goods 空
        out.writeByte(0);                  // refreshSeq
        out.writeShort(0);                 // charChess 空
        out.writeShort(0);                 // equipChess 空
        out.writeShort(0);                 // trapChess 空
        out.writeShort(0);                 // positions 空
        int[] bonds = activeBondIds(mode);
        out.writeShort(bonds.length);      // bonds（ChessBondInfo 7B/条）
        for (int id : bonds) {
            out.writeByte(0);              // isActive
            out.writeShort(0);             // stackPersistCnt
            out.writeShort(0);             // stackTmpCnt
            out.writeByte(id & 0xff);      // bondIdentifier
            out.writeByte(0);              // charCnt
        }
        out.writeShort(0);                 // selfChoice（nullable 单对象 → 0）
        out.writeByte(0);                  // maxDeploymentCnt
        out.writeShort(0);                 // effectEnemies 空
        out.writeShort(0);                 // roundAnalytics.chessGained 空
        out.writeByte(0);                  // roundAnalytics.coinCost
        out.writeShort(0);                 // effectStatus 空
        out.writeShort(0);                 // battleSpecialEffects 空
        // playerSkillStatus（struct）：skillId | isActive(bool) | cost | usedCount | limitedCount
        //   | availableRound | unlockCurValue(i32) | unlockTarValue(i32)
        writeStr(out, "");
        out.writeByte(0);                  // isActive
        out.writeByte(0);                  // cost
        out.writeByte(0);                  // usedCount
        out.writeByte(0);                  // limitedCount
        out.writeByte(0);                  // availableRound
        out.writeInt(0);                   // unlockCurValue
        out.writeInt(0);                   // unlockTarValue
    }

    /** 该模式回合数：{@code battleDataDict[mode]} 的回合 key 数（normal 15 / funny 14 / training 4）。 */
    static int roundCountOf(String mode) {
        String m = AutoChessBattleContext.normMode(mode);
        JSONObject bd = tableOf("battleDataDict").getJSONObject(m);
        if (bd != null && !bd.isEmpty()) {
            return bd.size();
        }
        if (m.contains("funny")) {
            return 14;
        }
        if (m.contains("training")) {
            return 4;
        }
        return 15;
    }

    /**
     * 回合 → enemyType（1..9）。用抓包反推的「槽位调度」：槽 0/1/2 = enemyTypes 对应下标，
     * -1 = SPECIAL(1)。normal 15 回合、funny 14 回合两套实测调度。
     */
    static int slotEnemyTypeId(int round, int rounds, String[] types) {
        int[] sched = rounds >= 15 ? SCHED_NORMAL : (rounds >= 8 ? SCHED_FUNNY : SCHED_NORMAL);
        int idx = Math.max(0, round - 1);
        int slot = idx < sched.length ? sched[idx] : -1;
        if (slot < 0) {
            return 1;                       // SPECIAL
        }
        if (types == null || slot >= types.length) {
            return 1;
        }
        return enemyTypeId(types[slot]);
    }

    /** 敌人词条名 → enemyType 序号（1-based，SPECIAL=1 … REBORN=9）；未知 → 1。 */
    static int enemyTypeId(String name) {
        if (name == null) {
            return 1;
        }
        String n = name.trim();
        // 以常量表为准（= V3_1 specialEnemyRandomTypeDict 的 key 序，已用 302 敌人 key 反查逐条验证）；
        // 不依赖 JSON 对象的 key 遍历顺序（fastjson 默认 JSONObject 是 HashMap，序不稳定）。
        for (int k = 0; k < ENEMY_TYPE_ORDER.length; k++) {
            if (ENEMY_TYPE_ORDER[k].equalsIgnoreCase(n)) {
                return k + 1;
            }
        }
        return 1;
    }

    /**
     * 该模式可用的盟约 identifier 列表（升序）：
     * {@code modeDataDict[mode].activeBondIdList} → {@code bondInfoDict[bond].identifier}。
     * normal = 26 条（1..26）、funny = 18 条；官方 1111B 样本的 bonds 是它们的乱序排列。
     */
    static int[] activeBondIds(String mode) {
        String m = AutoChessBattleContext.normMode(mode);
        JSONObject md = tableOf("modeDataDict").getJSONObject(m);
        JSONArray arr = md == null ? null : md.getJSONArray("activeBondIdList");
        JSONObject bi = tableOf("bondInfoDict");
        java.util.TreeSet<Integer> ids = new java.util.TreeSet<>();
        if (arr != null) {
            for (int k = 0; k < arr.size(); k++) {
                JSONObject e = bi.getJSONObject(arr.getString(k));
                if (e != null && e.get("identifier") != null) {
                    ids.add(e.getInteger("identifier"));
                }
            }
        }
        if (ids.isEmpty()) {
            for (String k : bi.keySet()) {
                JSONObject e = bi.getJSONObject(k);
                if (e != null && e.get("identifier") != null) {
                    ids.add(e.getInteger("identifier"));
                }
            }
        }
        if (ids.isEmpty()) {
            for (int k = 1; k <= 26; k++) {
                ids.add(k);
            }
        }
        int[] out = new int[ids.size()];
        int p = 0;
        for (int id : ids) {
            out[p++] = id;
        }
        return out;
    }

    // ════════════════════════════════════════════════════════════════════
    //  staticPlayers：squad / chessEntry / profile / bannedUnits
    // ════════════════════════════════════════════════════════════════════

    /** 一条 squad 棋子的账号侧数据（来自 user JSON 的 troop.chars）。 */
    static final class Build {
        int evolvePhase;
        int potentialRank;
        int level;
        String skin;
    }

    /** 一名玩家的账号侧数据（等级 / 名片皮肤 / 干员练度）。 */
    static final class Acct {
        int level;
        String nameCardSkin = "nc_rhodes_default";
        /** 卫戍协议终端主题（autochessPerm.skinSelect；缺省 ac_n_initial），写入 op300 profile.autoChessSkin */
        String autoChessSkin = "ac_n_initial";
        java.util.Map<String, Build> chars = new java.util.HashMap<>();
    }

    private static final java.util.concurrent.ConcurrentHashMap<Long, Object[]> ACCT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long ACCT_TTL_MS = 120_000L;

    /** chooseSkin 后立刻失效该账号的 Op300 缓存（否则最多 120s 仍旧主题）。 */
    public static void invalidateAccount(long uid) {
        ACCT_CACHE.remove(uid);
    }

    /** 读该玩家存档里的等级/名片皮肤/干员练度；uids 无效或存档不可读时返回空对象（不抛）。 */
    static Acct accountOf(AutoChessBattleContext.Player p) {
        Acct empty = new Acct();
        if (p == null || p.uid <= 0) {
            return empty;
        }
        long uid = p.uid;
        Object[] hit = ACCT_CACHE.get(uid);
        long now = System.currentTimeMillis();
        if (hit != null && now - (Long) hit[0] < ACCT_TTL_MS) {
            return (Acct) hit[1];
        }
        Acct a = new Acct();
        try {
            String json = com.hypergryph.arknights.core.dao.userDao.queryUserJsonByUid(uid);
            if (json == null || json.isEmpty()) {
                return empty;
            }
            JSONObject user = JSON.parseObject(json);
            if (user == null) {
                return empty;
            }
            JSONObject st = user.getJSONObject("status");
            if (st != null) {
                a.level = Math.max(0, st.getIntValue("level"));
            }
            JSONObject ncs = user.getJSONObject("nameCardStyle");
            if (ncs != null) {
                JSONObject sk = ncs.getJSONObject("skin");
                String sel = sk == null ? null : sk.getString("selected");
                if (sel != null && !sel.isEmpty()) {
                    a.nameCardSkin = sel;
                }
            }
            // 卫戍协议终端主题：autochessPerm.skinSelect（未选/缺失回退 ac_n_initial）
            JSONObject acp = user.getJSONObject("autochessPerm");
            String acSkin = acp == null ? null : acp.getString("skinSelect");
            if (acSkin != null && !acSkin.isEmpty()) {
                a.autoChessSkin = acSkin;
            }
            JSONObject troop = user.getJSONObject("troop");
            JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
            if (chars != null) {
                for (String inst : chars.keySet()) {
                    JSONObject c = chars.getJSONObject(inst);
                    if (c == null) {
                        continue;
                    }
                    String cid = c.getString("charId");
                    if (cid == null || cid.isEmpty()) {
                        continue;
                    }
                    Build b = new Build();
                    b.evolvePhase = c.getIntValue("evolvePhase");
                    b.potentialRank = c.getIntValue("potentialRank");
                    b.level = c.getIntValue("level");
                    b.skin = c.getString("skin");
                    Build old = a.chars.get(cid);
                    if (old == null || betterBuild(b, old)) {
                        a.chars.put(cid, b);
                    }
                }
            }
        } catch (Exception e) {
            com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                    "[autochess][battle] 读账号数据失败 uid=" + uid + ": " + e);
            return empty;
        }
        ACCT_CACHE.put(uid, new Object[]{now, a});
        return a;
    }

    private static boolean betterBuild(Build a, Build b) {
        if (a.evolvePhase != b.evolvePhase) {
            return a.evolvePhase > b.evolvePhase;
        }
        if (a.level != b.level) {
            return a.level > b.level;
        }
        return a.potentialRank > b.potentialRank;
    }

    /** 取该棋子默认干员（charId）的账号练度；无则 null。 */
    private static Build buildOf(Acct acct, String chessId) {
        if (acct == null || acct.chars.isEmpty()) {
            return null;
        }
        JSONObject e = shopChessTable().getJSONObject(chessId);
        String charId = e == null ? null : e.getString("charId");
        return charId == null ? null : acct.chars.get(charId);
    }

    /**
     * 写一条 squad slot（AutoChessBattleSquadSlot）。
     *
     * <p>线上字段序（注意与 C# 声明顺序不同，已用 41 帧 + 1111B 样本 + 反汇编验证）：
     * <pre>
     *  str16 chessId | str16 charId | str16 tmplId | str16 cultivateEffectId
     *  str16 currentEquip | str16 skinId
     *  u8 type(AutoChessCharType) | u8 potentialRank | u16 skillIndex(LE: 写成 [idx, 0])
     *  u8 nb + nb×str16 bondList | u8 isBanned
     * </pre>
     *
     * <p>取值规则（官方 338 条 squad 统计）：
     * <ul>
     *   <li>{@code type}：0=OWN、1=BACK_UP（charId=backupCharId）、2=ASSIST_BY_FRIEND、
     *       3=DIY、4=PRESET。本服 squad 由「玩家拥有的默认干员」映射而来 → 一律 OWN(0)
     *       （官方 OWN 的 121/126 条 skillIndex=defaultSkillIndex、potentialRank 0..5）。</li>
     *   <li>{@code charId/tmplId/currentEquip}：取 {@code charShopChessDatas} 的默认值
     *       （官方 OWN 的 tmplId 338/338 等于 default；equip 用 defaultUniEquipId）。</li>
     *   <li>{@code cultivateEffectId}：OWN 才有值，按账号精英阶段：未精英→aceffect_char_1、
     *       精英1→aceffect_char_2、精英2→aceffect_char_4（满级 60）/aceffect_char_3。</li>
     *   <li>{@code potentialRank}：账号该干员潜能（0..5）；无账号数据 → 0。</li>
     *   <li>{@code skillIndex}：默认技能下标（defaultSkillIndex，官方 293/338 吻合；
     *       其余是玩家手选技能，本服无编队界面 → 用默认）。</li>
     *   <li>{@code skinId}：账号皮肤（若属于 charId/tmplId），否则 tmplId#1 / charId#1。</li>
     * </ul>
     */
    static void writeChessEntry(ByteBuf out, String chessId, Build build) {
        writeChessEntry(out, chessId, build, null);
    }

    /**
     * 写一条 squad slot；{@code diy} 为账号 chessSquad 的 type=3 DIY 条目时按 DIY 写：
     * type=3、charId=diyChar、cultivateEffect/skillIndex/currentEquip/skin/potentialRank 取编队条目
     * （房间 831 选中的自定义队伍，官方 300 的 squad 里 DIY 正是这样出现）。
     */
    static void writeChessEntry(ByteBuf out, String chessId, Build build, JSONObject diy) {
        if (diy != null && diy.getIntValue("type") == 3) {
            String charId = nz(diy.getString("charId"));
            String equip = nz(diy.getString("currentEquip"));
            String skin = nz(diy.getString("skin"));
            if (skin.isEmpty() && !charId.isEmpty()) {
                skin = charId + "#2";
            }
            String cultivate = nz(diy.getString("cultivateEffect"));
            if (cultivate.isEmpty()) {
                cultivate = "aceffect_char_1";
            }
            int skill = clamp(diy.getIntValue("skillIndex"), 0, 65535);
            writeStr(out, chessId);
            writeStr(out, charId);
            writeStr(out, "");                         // tmplId
            writeStr(out, cultivate);
            writeStr(out, equip);
            writeStr(out, skin);
            out.writeByte(3);                          // type = DIY
            out.writeByte(clamp(diy.getIntValue("potentialRank"), 0, 255));
            out.writeByte(skill & 0xFF);               // skillIndex 低字节
            out.writeByte((skill >> 8) & 0xFF);         // skillIndex 高字节
            out.writeByte(0);                          // nb = bondList 空（DIY 先按空；角色数据由客户端解析）
            out.writeByte(0);                          // isBanned
            return;
        }
        JSONObject e = shopChessTable().getJSONObject(chessId);
        String charId = e == null ? "" : nz(e.getString("charId"));
        String tmplId = e == null ? "" : nz(e.getString("tmplId"));
        String equip = e == null ? "" : nz(e.getString("defaultUniEquipId"));
        int skillIdx = e == null ? 0 : e.getIntValue("defaultSkillIndex");
        String base = tmplId.isEmpty() ? charId : tmplId;
        String skin = base.isEmpty() ? "" : base + "#1";
        int pot = 0;
        String cultivate = "aceffect_char_1";          // 无账号数据时按「未精英化」
        if (build != null) {
            pot = clamp(build.potentialRank, 0, 255);
            int ph = clamp(build.evolvePhase, 0, 2);
            if (ph <= 0) {
                cultivate = "aceffect_char_1";
            } else if (ph == 1) {
                cultivate = "aceffect_char_2";
            } else {
                cultivate = build.level >= 60 ? "aceffect_char_4" : "aceffect_char_3";
            }
            String acctSkin = nz(build.skin);
            if (!acctSkin.isEmpty()) {
                if (acctSkin.startsWith(base + "#") || acctSkin.startsWith(base + "@")) {
                    skin = acctSkin;
                } else if (tmplId.isEmpty()
                        && (acctSkin.startsWith(charId + "#") || acctSkin.startsWith(charId + "@"))) {
                    skin = acctSkin;
                }
            }
        }
        writeStr(out, chessId);
        writeStr(out, charId);
        writeStr(out, tmplId);
        writeStr(out, cultivate);
        writeStr(out, equip);
        writeStr(out, skin);
        out.writeByte(0);                              // type = OWN
        out.writeByte(pot);                            // potentialRank
        out.writeByte(clamp(skillIdx, 0, 255));        // skillIndex 低字节
        out.writeByte(0);                              // skillIndex 高字节（u16 LE）
        out.writeByte(0);                              // nb = bondList 空（DIY 才有）
        out.writeByte(0);                              // isBanned
    }

    /**
     * 写 profile 的 bannedUnits（= {@code List<AutoChessBattlePlayerStaticInfo.bannedUnits>}）。
     *
     * <p>规则（4 人 normal 40 格 + 2 人 funny 4 格逐项核对）：对每个被禁盟约 band：
     * {@code bannedUnits[band]} = 该 band 全部 a 版棋子（按 chessId 排序）减去该玩家 squad
     * 里属于该 band 的棋子。即「这个玩家在 ban 列表里缺哪些棋子」。
     * 唯一偏差：normal 的 player0/sargonShip 官方多一个 288（DIY 编号错位，见笔记 UNKNOWN）。
     */
    static void writeBannedUnits(ByteBuf out, java.util.List<String> squad,
                                 java.util.List<String> bannedBonds, Acct acct) {
        out.writeShort(bannedBonds.size());
        java.util.Set<Integer> own = new java.util.HashSet<>();
        JSONObject data = chessDataTable();
        for (String cid : squad) {
            JSONObject e = data.getJSONObject(cid);
            if (e != null && e.get("identifier") != null) {
                own.add(e.getInteger("identifier"));
            }
        }
        for (String band : bannedBonds) {
            writeStr(out, band);
            int[] all = bandChessIds(band);
            int[] rest = new int[all.length];
            int n = 0;
            for (int id : all) {
                if (!own.contains(id)) {
                    rest[n++] = id;
                }
            }
            out.writeShort(n);
            for (int k = 0; k < n; k++) {
                out.writeShort(rest[k]);
            }
        }
    }

    /** 一个盟约的全部 a 版 identifier，按 chessId 升序（官方 bannedUnits 列表顺序实测如此）。 */
    static int[] bandChessIds(String band) {
        if (band == null || band.isEmpty()) {
            return new int[0];
        }
        JSONObject data = chessDataTable();
        JSONObject bi = tableOf("bondInfoDict").getJSONObject(band);
        java.util.TreeSet<String> cids = new java.util.TreeSet<>();
        if (bi != null) {
            JSONArray cl = bi.getJSONArray("chessIdList");
            if (cl != null) {
                for (int k = 0; k < cl.size(); k++) {
                    String cid = cl.getString(k);
                    if (cid != null && data.getJSONObject(cid) != null) {
                        cids.add(cid);
                    }
                }
            }
        }
        if (cids.isEmpty()) {
            for (String cid : data.keySet()) {
                JSONObject e = data.getJSONObject(cid);
                JSONArray bonds = e == null ? null : e.getJSONArray("bondIds");
                if (bonds == null) {
                    continue;
                }
                for (int k = 0; k < bonds.size(); k++) {
                    if (band.equals(bonds.getString(k))) {
                        cids.add(cid);
                        break;
                    }
                }
            }
        }
        java.util.List<Integer> ids = new java.util.ArrayList<>();
        for (String cid : cids) {
            JSONObject e = data.getJSONObject(cid);
            if (e == null || e.getBooleanValue("isGolden")) {
                continue;
            }
            Integer ident = e.getInteger("identifier");
            if (ident != null) {
                ids.add(ident);
            }
        }
        int[] out = new int[ids.size()];
        for (int k = 0; k < out.length; k++) {
            out[k] = ids.get(k);
        }
        return out;
    }

    /**
     * 本局被禁盟约（{@code bannedBonds}）。
     * <ol>
     *   <li>配置 {@code server.autochess.bannedBonds}（逗号分隔）优先；</li>
     *   <li>否则有 {@code ctx.teamId} 时复刻 {@code RoomServer} 的确定性抽取
     *       （21 个盟约字典序 → {@code Random(teamId.hashCode()*1000003L+17)} shuffle →
     *       取前 N；normal/hard/abyss = 10，其余 = 2），保证 802 与 op300 一致；</li>
     *   <li>否则（测试/ctx=null）用官方样本兜底：normal/hard/abyss → BANDS(10)，
     *       其余 → FUNNY_BANS(2)。</li>
     * </ol>
     */
    static java.util.List<String> bannedBondsOf(AutoChessBattleContext.Ctx ctx, String mode) {
        // 2026-12-19：优先用本局计划（与 802 同源，V3_1_1 config.bans 生成）
        if (ctx != null && !ctx.bannedBonds.isEmpty()) {
            // 单人规程：选中的核心选项组 + addon（由 Context 按玩家选择落定）
            return new java.util.ArrayList<>(ctx.bannedBonds);
        }
        if (ctx != null && ctx.plan != null && !ctx.plan.bannedBonds.isEmpty()) {
            return new java.util.ArrayList<>(ctx.plan.bannedBonds);
        }
        String cfg = cfgString("bannedBonds");
        if (cfg != null && !cfg.trim().isEmpty()) {
            java.util.List<String> out = new java.util.ArrayList<>();
            for (String one : cfg.split(",")) {
                String s = one.trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        String m = AutoChessBattleContext.normMode(mode);
        int want = banCountOf(m);
        if (ctx != null && ctx.teamId != null && !ctx.teamId.isEmpty()) {
            java.util.List<String> pool = new java.util.ArrayList<>(java.util.Arrays.asList(BAN_POOL));
            java.util.Collections.shuffle(pool, new java.util.Random(
                    (long) ctx.teamId.hashCode() * 1000003L + 17L));
            return new java.util.ArrayList<>(pool.subList(0, Math.min(want, pool.size())));
        }
        if (want >= 10) {
            return java.util.Arrays.asList(BANDS);
        }
        return java.util.Arrays.asList(FUNNY_BANS);
    }

    /** 官服 802 样本统计：funny 2 条 / normal,hard,abyss 10 条（与 RoomServer.banCountOf 一致）。 */
    static int banCountOf(String mode) {
        String m = AutoChessBattleContext.normMode(mode);
        if (m.contains("normal") || m.contains("hard") || m.contains("abyss")) {
            return 10;
        }
        return 2;
    }

    /**
     * 棋子池（chessId 列表，按表内顺序）—— **2026-12-19 真机修正：全量商店棋，不再按账号 owned 过滤**。
     *
     * <p>真机问题：规则引擎的商店池 = 全部 visible 商店棋（约 144 枚），但旧实现这里只收「账号 troop.chars 里拥有的
     * 干员」，本地账号常见缺 dry/老干员（如 char_127_estell / char_143_ghost / char_325_bison）→ 300 的 squad /
     * chessEntry 里没有 `chess_char_1_02_a` / `1_03_a` / `1_14_a`；规则照常把它们抽进商店 → 客户端查不到该棋的
     * chessEntry/charId/skin → 商店卡片显示「未知商品」，买下后进战斗 `BattleDataConverter` 取 CharacterData 得到
     * 空 key → `GameDataException: Failed to get CharacterData: [], patch []` + NullReferenceException → 该客户端
     * 战斗加载失败、永远不发 311（表现就是「准备了却不开始战斗 / 一个客户端收不到东西」，另一个正常）。
     *
     * <p>现在 squad = 全部非 DIY 的 {@code charShopChessDatas}（含 isHidden 的 3_23_a/5_22_a 等，官方 squad 也含）；
     * 无账号练度的棋由 {@link #writeChessEntry} 走表默认值（charId/defaultUniEquipId/base#1 skin / 未精英 aceffect_char_1）。
     * 这样规则商店能抽到的每一枚棋都在 300 squad 里，客户端都能解析。
     */
    static java.util.List<String> chessPoolOf(java.util.Collection<String> ownedCharIds) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONObject shop = shopChessTable();
        // 按玩家已拥有干员过滤（官方 squad = 玩家干员对应的棋子池，不是全表）；
        // 注意：不能跳过 isHidden —— 官方 4 人 squad 都含 2 条 isHidden PRESET
        // （chess_char_3_23_a / chess_char_5_22_a），跳过的话永远比官服少 2 枚（84→82）。
        java.util.Set<String> owned = ownedCharIds == null
                ? java.util.Collections.emptySet() : new java.util.HashSet<>(ownedCharIds);
        if (owned.isEmpty()) {
            return out;
        }
        for (String chessId : shop.keySet()) {
            JSONObject e = shop.getJSONObject(chessId);
            if (e == null) {
                continue;
            }
            if ("DIY".equals(e.getString("chessType"))) {
                continue;
            }
            String charId = e.getString("charId");
            if (charId != null && !charId.isEmpty() && owned.contains(charId)) {
                out.add(chessId);
            }
        }
        return out;
    }

    /** 按账号官方 chessSquad ∩ 已拥有干员 的允许集合生成 300 squad（顺序与 charShopChessDatas 一致） */
    static java.util.List<String> chessPoolOfAllowed(java.util.Collection<String> allowedChessIds) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (allowedChessIds == null || allowedChessIds.isEmpty()) {
            return out;
        }
        java.util.Set<String> allow = new java.util.HashSet<>(allowedChessIds);
        JSONObject shop = shopChessTable();
        for (String chessId : shop.keySet()) {
            if (allow.contains(chessId)) {
                out.add(chessId);
            }
        }
        return out;
    }

    // ════════════════════════════════════════════════════════════════════
    //  自检
    // ════════════════════════════════════════════════════════════════════

    /** 自校验（sceneDetail 长度取最近一次 synth 写入的） */
    static boolean synthSelfCheck(byte[] payload) {
        return synthSelfCheck(payload, LAST_SCENE_DETAIL_LEN);
    }

    /**
     * 自校验：合成结果必须能被严格解析器完整读回，且尾部无残留。
     *
     * @param sceneDetailLen sceneDetail 段的字节数（auto 段由 {@link #sceneStatusEnd} 另行校验；
     *                       注入段（hex）语法未知，只能按长度跳过）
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
            int uidIdx = r.u8();                   // uidIndex（接收者序号 1..8）
            if (uidIdx < 1 || uidIdx > 8) {
                return false;
            }
            int nb = r.u16();
            if (nb < 0 || nb > 64) {
                return false;
            }
            for (int k = 0; k < nb; k++) {
                r.skipStr();
            }
            int np = r.u16();
            if (np != players || np > 8) {
                return false;
            }
            for (int k = 0; k < np; k++) {
                r.skipStr();                       // uid
                r.u8();                            // index
                int nChess = r.u16();
                for (int c = 0; c < nChess; c++) {
                    for (int q = 0; q < 6; q++) {
                        r.skipStr();
                    }
                    r.u8();                        // type
                    r.u8();                        // potentialRank
                    r.u16();                       // skillIndex
                    int nbx = r.u8();
                    for (int q = 0; q < nbx; q++) {
                        r.skipStr();
                    }
                    r.u8();                        // isBanned
                }
                // PlayerCardInfo 6 串（bandId 已在 index 之后? 不：bandId 在 squad 之后）
                r.skipStr();                       // bandId
                for (int q = 0; q < 6; q++) {
                    r.skipStr();                   // nick/nickNumber/avatarType/avatarId/secretary/skin
                }
                r.i += 1;                          // secretarySkinSp
                r.i += 4;                          // level i32
                r.skipStr();                       // nameCardSkin
                r.i += 1;                          // nameCardSkinTmpl u8
                r.skipStr();                       // autoChessSkin
                int nB = r.u16();                  // bannedUnits
                for (int q = 0; q < nB; q++) {
                    r.skipStr();                   // bondId
                    int m = r.u16();
                    r.i += m * 2;                  // identifier[] u16
                }
            }
            r.i += Math.max(0, sceneDetailLen);    // 8. sceneDetail
            int nTypes = r.u16();                  // 9. enemyTypes
            if (nTypes < 0 || nTypes > 32) {
                return false;
            }
            for (int q = 0; q < nTypes; q++) {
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

    /** 只读出模板里的 nPlayers（官方 schema：4 串 + i32 seed + u8 uidIndex + u16 nBands + strings + u16） */
    static int playerCount(byte[] tpl) {
        if (tpl == null) {
            return 0;
        }
        try {
            R r = new R(tpl);
            r.skipStr();
            r.skipStr();
            r.skipStr();
            r.skipStr();
            r.i += 4;                              // stageSeed
            r.i += 1;                              // uidIndex
            int nb = r.u16();
            if (nb < 0 || nb > 64) {
                return 0;
            }
            for (int k = 0; k < nb; k++) {
                r.skipStr();
            }
            return r.u16();
        } catch (Exception e) {
            return 0;
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  AutoChessBattleSceneStatus 严格解析器（自检 / 逆向验证用）
    // ════════════════════════════════════════════════════════════════════

    /**
     * 从 {@code from} 起严格解析一个 AutoChessBattleSceneStatus，返回消费到的偏移。
     * 与官方类字段序 / 反汇编 / 41 帧 op302 + 1111B sceneDetail 全部一致；任何越界或字段不符会抛异常。
     * 供自检与离线 harness 复用（op302 负载本身就是 SceneStatus，可直接传 payload）。
     */
    static int sceneStatusEnd(byte[] b, int from) {
        R r = new R(b, from);
        r.u8();                                    // obUidIndex (sbyte)
        r.u8();                                    // state
        r.u8();                                    // round
        r.i += 8;                                  // forceEndTs i64
        skipRuntimePlayers(r);
        skipRoundEnemies(r);
        skipNullable(r, Op300::skipSpPrep);
        skipPrepList(r);
        skipNullable(r, Op300::skipBossRoundInfo);
        skipList(r, Op300::skipSelfBattleInfo);
        skipNullable(r, Op300::skipHelpBattleInfo);
        skipNullable(r, Op300::skipBossBattleInfo);
        skipList(r, Op300::skipLastBattleResult);
        skipNullable(r, Op300::skipSettleInfo);
        skipList(r, Op300::skipSpecialEffect);
        return r.i;
    }

    private interface Skip {
        void skip(R r);
    }

    private static void skipList(R r, Skip one) {
        int n = r.u16();
        for (int k = 0; k < n; k++) {
            one.skip(r);
        }
    }

    /** 「nullable 单对象」线上 = u16 count(0/1) + count × 对象。 */
    private static void skipNullable(R r, Skip one) {
        int n = r.u16();
        for (int k = 0; k < n; k++) {
            one.skip(r);
        }
    }

    private static void skipRuntimePlayers(R r) {
        int n = r.u16();
        for (int k = 0; k < n; k++) {
            r.i += 10;                             // uidIndex,gameFinish,connectState,shopLv,hp(2),state,streak,hpNot,hpChanged
            r.i += 4;                              // bossDamage i32
        }
    }

    private static void skipRoundEnemies(R r) {
        int n = r.u16();
        for (int k = 0; k < n; k++) {
            r.u8();                                // enemyType
            r.skipStr();                           // enemyKey
            r.i += 3;                              // actionIndex,count,round
        }
    }

    private static void skipSpSlot(R r) {
        r.skipStr();
        r.i += 2;                                  // slotId,price
    }

    private static void skipSpPlayer(R r) {
        r.i += 2;                                  // uidIndex,choice(sbyte)
    }

    private static void skipSpPrep(R r) {
        skipList(r, Op300::skipSpSlot);            // options
        skipList(r, Op300::skipSpPlayer);          // playersQueue
        r.skipStr();                               // spId
        r.i += 8;                                  // finTs i64
        r.i += 2;                                  // currQueueIndex sbyte + isCoopSelection bool
    }

    private static void skipStoreGood(R r) {
        r.i += 5;                                  // slotId u8, price u8, chessIdentifier i16, isFrozen bool
    }

    private static void skipStore(R r) {
        r.i += 7;                                  // level,coin,upgrade,refresh,isSpecial,free,special
        skipList(r, Op300::skipStoreGood);         // goods
        r.i += 1;                                  // refreshSeq
    }

    private static void skipIntList(R r) {
        int n = r.u16();
        r.i += n * 4;
    }

    private static void skipCharChess(R r) {
        r.i += 4;                                  // instId i32
        skipIntList(r);                            // equipInstIds
        r.i += 5;                                  // chessIdentifier i16, bondMaxAdd i16, soldPrice u8
    }

    private static void skipEquipOrTrap(R r) {
        r.i += 6;                                  // instId i32, chessIdentifier i16
    }

    private static void skipPosUnit(R r) {
        r.i += 10;                                 // instId i32, position i32, direction u8, chessType u8
    }

    private static void skipBond(R r) {
        r.i += 7;                                  // isActive, stackPersist i16, stackTmp i16, bondId, charCnt
    }

    private static void skipSelfChoice(R r) {
        skipList(r, Op300::skipSpSlot);            // options
        r.skipStr();                               // id
    }

    private static void skipEffectEnemy(R r) {
        r.i += 4;                                  // effectInstId
        r.skipStr();                               // enemyId
        r.i += 1;                                  // count
        r.i += 4;                                  // fixedPosition
        r.i += 1;                                  // coin
    }

    private static void skipChessCount(R r) {
        r.i += 3;                                  // chessIdentifier i16, count u8
    }

    private static void skipRoundAnalytics(R r) {
        skipList(r, Op300::skipChessCount);        // chessGained
        r.i += 1;                                  // coinCost
    }

    private static void skipEffectProgress(R r) {
        r.i += 5;                                  // instId i32, instType u8
        r.skipStr();                               // tag
        skipIntList(r);                            // values
    }

    private static void skipEffectStatus(R r) {
        skipList(r, Op300::skipEffectProgress);    // progressStatuses
    }

    private static void skipSpecialEffect(R r) {
        r.skipStr();                               // effectId
        r.i += 4;                                  // effectParam
    }

    private static void skipSkillStatus(R r) {
        r.skipStr();                               // skillId
        r.i += 5;                                  // isActive bool, cost, usedCount, limitedCount, availableRound
        r.i += 8;                                  // unlockCurValue i32, unlockTarValue i32
    }

    private static void skipPrepBlock(R r) {
        r.i += 4;                                  // uidIndex u8, hp i16, round u8
        skipStore(r);
        skipList(r, Op300::skipCharChess);         // charChess
        skipList(r, Op300::skipEquipOrTrap);       // equipChess
        skipList(r, Op300::skipEquipOrTrap);       // trapChess
        skipList(r, Op300::skipPosUnit);           // positions
        skipList(r, Op300::skipBond);              // bonds
        skipNullable(r, Op300::skipSelfChoice);    // selfChoice
        r.i += 1;                                  // maxDeploymentCnt
        skipList(r, Op300::skipEffectEnemy);       // effectEnemies
        skipRoundAnalytics(r);
        skipEffectStatus(r);
        skipList(r, Op300::skipSpecialEffect);     // battleSpecialEffects
        skipSkillStatus(r);                        // playerSkillStatus
    }

    private static void skipPrepList(R r) {
        int n = r.u16();
        for (int k = 0; k < n; k++) {
            skipPrepBlock(r);
        }
    }

    private static void skipBossGroup(R r) {
        r.u8();                                    // group
        int n = r.u16();                           // players: List<byte>（ReadByteList2）
        r.i += n;
    }

    private static void skipBossRoundInfo(R r) {
        r.i += 1;                                  // isHiddenBoss bool
        r.skipStr();                               // bossId
        r.i += 2;                                  // hp i16
        skipList(r, Op300::skipBossGroup);         // groupInfos
    }

    private static void skipSelfBattleEnemy(R r) {
        r.skipStr();                               // enemyId
        r.i += 1;                                  // actionIndex sbyte
        r.i += 4;                                  // effectInstId i32
        skipIntList(r);                            // instIdList
    }

    private static void skipSelfBattleInfo(R r) {
        r.i += 1;                                  // playerIndex
        skipList(r, Op300::skipSelfBattleEnemy);
    }

    private static void skipEscapedEnemy(R r) {
        r.i += 1;                                  // ownerPlayerIndex
        r.skipStr();                               // enemyId
        r.i += 4;                                  // enemyInstId
        r.i += 2;                                  // isToken,isSpecial
    }

    private static void skipDeployment(R r) {
        r.i += 1;                                  // uidIndex
        skipList(r, Op300::skipCharChess);
        skipList(r, Op300::skipEquipOrTrap);
        skipList(r, Op300::skipEquipOrTrap);
        skipList(r, Op300::skipPosUnit);
        skipList(r, Op300::skipBond);
    }

    private static void skipCharBattleStatus(R r) {
        r.i += 7;                                  // instId i32, hpRatio, spRatio, respawnRatio
    }

    private static void skipHelpPlayer(R r) {
        skipDeployment(r);
        skipList(r, Op300::skipCharBattleStatus);
    }

    private static void skipHelpBattleInfo(R r) {
        skipList(r, Op300::skipEscapedEnemy);
        skipList(r, Op300::skipHelpPlayer);
    }

    private static void skipBossEnemyUnit(R r) {
        r.i += 1;                                  // playerGroup
        r.skipStr();                               // enemyId
        r.i += 1;                                  // actionIndex sbyte
        r.i += 4;                                  // effectInstId
        skipIntList(r);                            // instIdList
    }

    private static void skipBossBattleInfo(R r) {
        r.i += 5;                                  // group u8 + bossHp i32
        r.i += 2;                                  // enemyCount i16
        skipList(r, Op300::skipBossEnemyUnit);     // enemyGroup
        skipList(r, Op300::skipDeployment);        // players
    }

    private static void skipLastBattleResult(R r) {
        r.i += 3;                                  // uidIndex u8, hpCost i16
    }

    private static void skipSettleRecord(R r) {
        r.skipStr();                               // bossId
        r.i += 2;                                  // isDead, isHiddenBoss
    }

    private static void skipSettleInfo(R r) {
        r.i += 1;                                  // settleState
        skipList(r, Op300::skipSettleRecord);      // bossRecords
    }

    // ════════════════════════════════════════════════════════════════════
    //  配置
    // ════════════════════════════════════════════════════════════════════

    /** 读 server.autochess.enemyTypes（逗号分隔）覆盖默认值 */
    static String[] enemyTypesOf() {
        String v = cfgString("enemyTypes");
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
    }

    /** sceneDetail 的生成模式：auto（默认，自己生成）/ hex（用配置）/ off（不写） */
    static String sceneDetailMode() {
        String m = cfgString("sceneDetailMode");
        return m == null || m.trim().isEmpty() ? "auto" : m.trim().toLowerCase();
    }

    /** 读 server.autochess.sceneDetailHex（十六进制）作为 sceneDetail 段；空/非法表示不写 */
    static byte[] sceneDetailOf() {
        String hex = cfgString("sceneDetailHex");
        if (hex == null || hex.trim().isEmpty()) {
            return null;
        }
        hex = hex.trim();
        if (hex.length() % 2 != 0) {
            return null;
        }
        try {
            byte[] out = new byte[hex.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** 读 server.autochess.* 下的一个字符串配置 */
    static String cfgString(String key) {
        try {
            JSONObject cfg = com.hypergryph.arknights.ArknightsApplication.serverConfig;
            JSONObject server = cfg == null ? null : cfg.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            return ac == null ? null : ac.getString(key);
        } catch (Exception e) {
            return null;
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  表加载（统一一次 parse，版本固定 V3_1_1；2026-12-19 起不再兼容 V3_1）
    // ════════════════════════════════════════════════════════════════════

    private static volatile JSONObject ACT_NODE = null;
    private static final java.util.concurrent.ConcurrentHashMap<String, JSONObject> TABLE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {@code activity.AUTOCHESS.act3autochess.V3_1_1}（当前线上「规程·第三期下半」，2026-12-02 起；
     * 若无 V3_1_1 再取字典序最大）。
     *
     * <p>V3_1_1 相对 V3_1 有 98 个棋子 identifier 重排、道具/羁绊/策略/Boss 更新；本服客户端已是
     * V3_1_1（{@code versionInfoDict} 自 2026-12-02 生效），按用户口径只做 V3_1_1，不兼容 V3_1。
     */
    static JSONObject actNode() {
        JSONObject t = ACT_NODE;
        if (t != null) {
            return t;
        }
        synchronized (Op300.class) {
            if (ACT_NODE != null) {
                return ACT_NODE;
            }
            JSONObject out = new JSONObject(true);
            String ver = "(none)";
            try {
                java.nio.file.Path p = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                // Feature.OrderedField：保留 JSON 文件里的 key 顺序（shop 表顺序 / 敌人分类顺序要用）
                JSONObject root = JSON.parseObject(new String(
                        java.nio.file.Files.readAllBytes(p), StandardCharsets.UTF_8),
                        com.alibaba.fastjson.parser.Feature.OrderedField);
                JSONObject act = root == null ? null : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    JSONObject best = act.getJSONObject("V3_1_1");
                    if (best != null) {
                        ver = "V3_1_1";
                    } else {
                        String bestKey = null;
                        for (String k : act.keySet()) {
                            if (bestKey == null || k.compareTo(bestKey) > 0) {
                                bestKey = k;
                            }
                        }
                        best = bestKey == null ? null : act.getJSONObject(bestKey);
                        ver = bestKey;
                    }
                    if (best != null) {
                        out = best;
                    }
                }
                com.hypergryph.arknights.ArknightsApplication.LOGGER.info(
                        "[autochess] act3autochess 表载入版本 {}", ver);
            } catch (Exception e) {
                com.hypergryph.arknights.ArknightsApplication.LOGGER.warn(
                        "[autochess] 读取 activity_table 失败: " + e);
            }
            ACT_NODE = out;
            return out;
        }
    }

    /** actNode 下的一个子表（缺失返回空 JSONObject，不返回 null）。 */
    static JSONObject tableOf(String key) {
        JSONObject t = TABLE_CACHE.get(key);
        if (t != null) {
            return t;
        }
        JSONObject raw = actNode().getJSONObject(key);
        JSONObject val = raw == null ? new JSONObject(true) : raw;
        TABLE_CACHE.putIfAbsent(key, val);
        return val;
    }

    /** chessId → {charId, tmplId, chessType, isHidden, defaultUniEquipId, defaultSkillIndex, …} */
    static JSONObject shopChessTable() {
        return tableOf("charShopChessDatas");
    }

    /**
     * 2026-12-22：卫戍协议编队 HTTP（autoChessPerm）用——chessId → charShopChessDatas 表项。
     * 字段：charId（助战版）/ defaultSkillIndex / defaultUniEquipId；backupCharId / backupCharSkillIndex /
     * backupCharUniEquipId / backupCharPotRank（移除助战后的自有版）。
     */
    public static JSONObject autoChessShopEntry(String chessId) {
        return chessId == null ? null : shopChessTable().getJSONObject(chessId);
    }

    /** chessId → {identifier, isGolden, bondIds, …} */
    static JSONObject chessDataTable() {
        return tableOf("charChessDataDict");
    }

    private static volatile java.util.Map<Integer, String> IDENT_TO_CHESS = null;

    /**
     * 2026-12-22：房间服 831 自选编队（DIY）identifier → chessId（charChessDataDict 反查；V3_1_1）。
     * 例如 294 → chess_char_6_diy1_a、288 → chess_char_5_diy1_a；找不到返回 null。
     */
    public static String chessIdOfIdentifier(int identifier) {
        java.util.Map<Integer, String> map = IDENT_TO_CHESS;
        if (map == null) {
            synchronized (Op300.class) {
                map = IDENT_TO_CHESS;
                if (map == null) {
                    map = new java.util.HashMap<>();
                    JSONObject cd = chessDataTable();
                    for (String cid : cd.keySet()) {
                        JSONObject e = cd.getJSONObject(cid);
                        if (e != null && e.get("identifier") instanceof Number) {
                            map.putIfAbsent(e.getIntValue("identifier"), cid);
                        }
                    }
                    IDENT_TO_CHESS = map;
                }
            }
        }
        return map.get(identifier);
    }

    /** 敌人分类 → 敌人 id 列表（9 类；enemyType 的 1-based 序号见 specialEnemyRandomTypeDict） */
    static JSONObject enemyInfoTable() {
        return tableOf("enemyInfoDict");
    }

    /** bandId → {totalHp, effectId, identifier, …} */
    static JSONObject bandTable() {
        return tableOf("bandDataListDict");
    }

    /** bandId → {identifier, chessIdList, …} */
    static JSONObject bondInfoTable() {
        return tableOf("bondInfoDict");
    }

    // ════════════════════════════════════════════════════════════════════
    //  其它表驱动工具（302 / 302 尾部 / 血量 / 敌人组）
    // ════════════════════════════════════════════════════════════════════

    /**
     * 官方抓包每回合 f5 {@code roundEnemies} 的敌组数（r1..r14；normal 4 人回放与 funny 2 人回放
     * 逐项相同）：{@code 2,2,2,4,6,6,7,8,9,9,11,14,13,10}；r>14 兜底 10。
     *
     * <p>证据：官方 302 state3 的 f5 逐回合组数；r1 TIMES 的 key = enemy_1007_slime / enemy_1195_sfyin，
     * r3 CRITIC = enemy_1428_lrsoul / enemy_1429_lrwzrd … 与 {@code enemyInfoDict[分类]} 一致。
     * 旧实现恒 2 组、且按 enemyInfoDict key 字典序轮转（r1 取到 CRITIC 键却写 TIMES），已确认错配。
     */
    static final int[] F5_GROUP_COUNTS = {2, 2, 2, 4, 6, 6, 7, 8, 9, 9, 11, 14, 13, 10};

    /**
     * 1 参 {@link #roundEnemiesOf(int)} 的默认模式 = ctx 默认 / 房间表归一后的
     * {@code mode_multi_funny}（14 回合、SCHED_FUNNY 调度）。
     */
    static final String DEFAULT_ENEMY_MODE = "mode_multi_funny";

    /**
     * 第 round 回合的敌人组：{@code [[enemyId, count], …]}（302 f5 / f9 / f11 共用；不依赖回放）。
     *
     * <p>与官方对齐的两点：
     * <ul>
     *   <li><b>分类与键一致</b>：先按「槽位调度」求出该回合 enemyType（1..9），再只从
     *       {@code enemyInfoDict[该分类]} 池里取 enemyKey —— 官方 f5 的 enemyKey 都来自与
     *       enemyType 匹配的分类（r1 TIMES→enemy_1195_sfyin 等）；</li>
     *   <li><b>敌组数</b>：按官方逐回合调度 {@link #F5_GROUP_COUNTS}（r1..r14 = 2..10 组）；</li>
     *   <li>每组数量沿用 {@code 2 + (round-1)/3}（T69 要求 r7 首组数量 > r1）。</li>
     * </ul>
     *
     * <p>1 参重载不知道 mode，默认按 {@link #DEFAULT_ENEMY_MODE}（funny，14 回合）。
     * 非 funny 模式请改用 {@link #roundEnemiesOf(int, String)}，并保证调用方写 f5 enemyType 时
     * 用的是同一个 mode，否则分类仍会错配（当前 AutoChessBattleServer 的 f9/f11 只传 round）。
     */
    static java.util.List<Object[]> roundEnemiesOf(int round) {
        return roundEnemiesOf(round, null);
    }

    /**
     * 同 {@link #roundEnemiesOf(int)}，但按 {@code modeId} 选槽位调度（null/空 → 默认 funny）。
     * 调用方须保证 {@code modeId} 与 f5 写 enemyType 时用的 mode 相同。
     */
    static java.util.List<Object[]> roundEnemiesOf(int round, String modeId) {
        JSONObject t = enemyInfoTable();
        if (t == null || t.isEmpty()) {
            return null;
        }
        int r = Math.max(1, round);
        String mode = AutoChessBattleContext.normMode(
                (modeId == null || modeId.trim().isEmpty()) ? DEFAULT_ENEMY_MODE : modeId);
        int rounds = roundCountOf(mode);
        int type = slotEnemyTypeId(r, rounds, enemyTypesOf());
        String cat = ENEMY_TYPE_ORDER[Math.max(0, Math.min(ENEMY_TYPE_ORDER.length - 1, type - 1))];
        JSONArray pool = t.getJSONArray(cat);
        if (pool == null || pool.isEmpty()) {
            // 分类池缺失（非常规配置）：退回字典序第一个非空池，保证非空
            java.util.List<String> cats = new java.util.ArrayList<>(t.keySet());
            java.util.Collections.sort(cats);
            for (String c : cats) {
                JSONArray p = t.getJSONArray(c);
                if (p != null && !p.isEmpty()) {
                    pool = p;
                    break;
                }
            }
        }
        if (pool == null || pool.isEmpty()) {
            return null;
        }
        int n = F5_GROUP_COUNTS[Math.min(r - 1, F5_GROUP_COUNTS.length - 1)];
        // 池内优先取「基础版」key（不带 _2 后缀；官方 r1/r7 用的是 enemy_1195_sfyin、
        // enemy_1197_sfshu 等基础版），不够再退 _2 变体；每回合轮用前 3 个（官方也常重复 2~3 个 key）。
        java.util.List<String> base = new java.util.ArrayList<>();
        java.util.List<String> alt = new java.util.ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            String k = pool.getString(i);
            if (k == null || k.isEmpty()) {
                continue;
            }
            if (k.endsWith("_2")) {
                alt.add(k);
            } else {
                base.add(k);
            }
        }
        java.util.List<String> pick = base.isEmpty() ? alt : base;
        if (pick.isEmpty()) {
            return null;
        }
        int featured = Math.min(pick.size(), 3);
        int per = 2 + Math.max(0, (r - 1) / 3);
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new Object[]{pick.get(i % featured), per});
        }
        return out;
    }

    /** bandId → 初始血量（bandDataListDict[bandId].totalHp，缺省 25） */
    static int bandHp(String bandId) {
        if (bandId == null || bandId.isEmpty()) {
            return 25;
        }
        JSONObject e = bandTable().getJSONObject(bandId);
        if (e == null || e.get("totalHp") == null) {
            return 25;
        }
        return e.getIntValue("totalHp");
    }

    /** 盟约 → 效果 id（{@code bandDataListDict[bandId].effectId}，如 {@code aceffect_band_104}） */
    static String bandEffectId(String bandId) {
        if (bandId == null || bandId.isEmpty()) {
            return "";
        }
        JSONObject e = bandTable().getJSONObject(bandId);
        if (e == null) {
            return "";
        }
        String eff = e.getString("effectId");
        return eff == null ? "" : eff;
    }

    // ════════════════════════════════════════════════════════════════════
    //  模板改写实现
    // ════════════════════════════════════════════════════════════════════

    private byte[] doRebuild(AutoChessBattleContext.Ctx ctx, String self) {
        str(null);                      // mode（保持模板：要和回放的推送一致）
        str(null);                      // stage
        str(null);                      // boss1
        str(null);                      // boss2
        skip(4);                        // 4. stageSeed（保留模板值）
        copyU8();                       // 5. uidIndex
        int nBands = u16();             // 6. bannedBonds（u16 计数）
        out.writeShort(nBands);
        for (int k = 0; k < nBands; k++) {
            str(null);
        }
        int nPlayers = u16();           // 7. staticPlayers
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
            copyU8();                                // index
            int nChess = u16();
            out.writeShort(nChess);
            for (int c = 0; c < nChess; c++) {
                chessEntry();
            }
            profile(p);
        }
        // 8. sceneDetail + 9. enemyTypes：原样搬完（语法不同，保持模板字节）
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
        for (int k = 0; k < 6; k++) {       // chessId, charId, tmplId, cultivateEffectId, currentEquip, skinId
            str(null);
        }
        copyU8();                            // type
        copyU8();                            // potentialRank
        copyU16();                           // skillIndex
        int nb = u8();
        out.writeByte(nb);
        for (int k = 0; k < nb; k++) {
            str(null);                       // bondList（仅 DIY 非空）
        }
        copyU8();                            // isBanned
    }

    private void profile(AutoChessBattleContext.Player p) {
        str(p == null ? null : p.bandId);                // bandId
        // PlayerCardInfo：6 串
        str(p == null ? null : p.nick);                  // nickName
        str(p == null ? null : p.num);                   // nickNumber
        str(p == null ? null : p.avatarType);            // avatarType（官服多为 "ICON"，可空）
        str(p == null ? null : p.avatar);                // avatarId
        str(p == null ? null : p.secretary);             // secretary
        str(p == null ? null : p.skin);                  // secretarySkinId
        copyU8();                                        // secretarySkinSp
        skip(4);                                         // level i32
        str(null);                                       // nameCardSkin
        copyU8();                                        // nameCardSkinTmpl
        str(null);                                       // autoChessSkin
        int n = u16();                                   // bannedUnits
        out.writeShort(n);
        for (int k = 0; k < n; k++) {
            str(null);                                   // bondId
            int m = u16();
            out.writeShort(m);
            for (int j = 0; j < m; j++) {
                copyU16();                               // identifier
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  基础读写
    // ════════════════════════════════════════════════════════════════════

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

    private static void writeStr(ByteBuf out, String v) {
        byte[] b = (v == null ? "" : v).getBytes(StandardCharsets.UTF_8);
        out.writeShort(b.length);
        out.writeBytes(b);
    }

    /** 字符串归一：null / "null" → ""（fastjson 的 getString 对 JSON null 会返回 "null"） */
    private static String nz(String v) {
        return v == null || "null".equals(v) ? "" : v;
    }

    /** 皮肤 id 的干员基名：{@code char_xxx#2} / {@code char_xxx@skin#3} → {@code char_xxx} */
    private static String skinBase(String skin) {
        if (skin == null) {
            return "";
        }
        int cut = skin.length();
        int h = skin.indexOf('#');
        int a = skin.indexOf('@');
        if (h >= 0) {
            cut = Math.min(cut, h);
        }
        if (a >= 0) {
            cut = Math.min(cut, a);
        }
        return skin.substring(0, cut);
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 只读解析器（自检 / sceneStatusEnd 用） */
    static final class R {
        final byte[] b;
        int i;

        R(byte[] b) {
            this.b = b;
            this.i = 0;
        }

        R(byte[] b, int i) {
            this.b = b;
            this.i = i;
        }

        private void need(int n) {
            if (i < 0 || n < 0 || i + n > b.length) {
                throw new ArrayIndexOutOfBoundsException(
                        "read " + n + " at " + i + " / len " + b.length);
            }
        }

        int u8() {
            need(1);
            return b[i++] & 0xff;
        }

        int u16() {
            need(2);
            int v = ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff);
            i += 2;
            return v;
        }

        long u32() {
            need(4);
            long v = ((long) (b[i] & 0xff) << 24) | ((b[i + 1] & 0xff) << 16)
                    | ((b[i + 2] & 0xff) << 8) | (b[i + 3] & 0xff);
            i += 4;
            return v;
        }

        long i64() {
            need(8);
            long v = 0;
            for (int k = 0; k < 8; k++) {
                v = (v << 8) | (b[i + k] & 0xff);
            }
            i += 8;
            return v;
        }

        void skipStr() {
            int n = u16();
            need(n);
            i += n;
        }
    }
}
