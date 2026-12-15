package com.hypergryph.arknights.game.autochessBattle;

import com.hypergryph.arknights.ArknightsApplication;
import com.alibaba.fastjson.JSONObject;

import com.hypergryph.arknights.game.autochessRoom.AutoChessProtocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.MessageToByteEncoder;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** 卫戍协议对局服（config: server.autochess.multiServer，默认 6101） */
@Component
public class AutoChessBattleServer implements InitializingBean, DisposableBean {

    private EventLoopGroup boss;
    private EventLoopGroup worker;
    private int port;

    @Override
    public void afterPropertiesSet() throws Exception {
        port = AutoChessProtocol.port("multiServer", 6101);
        boss = new NioEventLoopGroup(1);
        worker = new NioEventLoopGroup();
        ServerBootstrap b = new ServerBootstrap();
        b.group(boss, worker)
                .channel(NioServerSocketChannel.class)
                .option(ChannelOption.SO_BACKLOG, 128)
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline()
                                .addLast(new LengthFieldBasedFrameDecoder(1 << 20, 0, 4, 4, 4))
                                .addLast(new Encoder())
                                .addLast(new Handler());
                    }
                });
        b.bind(port).sync();
        ArknightsApplication.LOGGER.info("[autochess] battle server listening on " + port);
    }

    @Override
    public void destroy() {
        if (boss != null) {
            boss.shutdownGracefully();
        }
        if (worker != null) {
            worker.shutdownGracefully();
        }
    }

    static class Encoder extends MessageToByteEncoder<Object[]> {
        @Override
        protected void encode(ChannelHandlerContext ctx, Object[] msg, ByteBuf out) {
            int op = (Integer) msg[0];
            ByteBuf payload = (ByteBuf) msg[1];
            int len = payload == null ? 0 : payload.readableBytes();
            out.writeInt(len);
            out.writeInt(op);
            if (len > 0) {
                out.writeBytes(payload);
                payload.release();
            }
        }
    }

    static void send(ChannelHandlerContext ctx, int op, ByteBuf payload) {
        ctx.writeAndFlush(new Object[]{op, payload});
    }

    /** 同一局的连接分组：328 这类"广播"要发给房间里所有人，不只发给自己 */
    static final Map<String, io.netty.channel.group.ChannelGroup> BATTLES =
            new ConcurrentHashMap<>();

    static void join(String teamId, ChannelHandlerContext ctx) {
        if (teamId == null) {
            return;
        }
        BATTLES.computeIfAbsent(teamId, k -> new io.netty.channel.group.DefaultChannelGroup(
                io.netty.util.concurrent.GlobalEventExecutor.INSTANCE)).add(ctx.channel());
    }

    static void broadcast(String teamId, ChannelHandlerContext fallback, int op, ByteBuf payload) {
        io.netty.channel.group.ChannelGroup g = teamId == null ? null : BATTLES.get(teamId);
        if (g == null || g.isEmpty()) {
            send(fallback, op, payload);
            return;
        }
        byte[] raw = new byte[payload.readableBytes()];
        payload.getBytes(payload.readerIndex(), raw);
        payload.release();
        for (io.netty.channel.Channel ch : g) {
            if (!ch.isActive()) {
                continue;
            }
            ByteBuf p = Unpooled.buffer(raw.length);
            p.writeBytes(raw);
            ch.writeAndFlush(new Object[]{op, p});
        }
    }

    // ── 战斗服专属 s2c/c2s opcode（AutoChessProtocol 里没有的；抓包 046 实测） ─────
    /** 306 = ACBattlePreparationStatusDn：单玩家 Prep 块（自视角；阶段变化时下发） */
    static final int PREP_STATUS = 306;
    /** 317 = 客户端请求自己的 Prep 状态（[u32 requestId][u16 mask]）→ 354 */
    static final int PREP_REQUEST = 317;
    /** 332 = SP_PREPARE 选人确认：[u8 uidIndex][u8 choice][u32 0][u32 ts][u8 seq]（11B） */
    static final int SP_CHOICE = 332;
    /** 354 = ACScenePreparationStatusResp：i32 requestId | u8 code | u16 tag | Prep 块 */
    static final int PREP_RESPONSE = 354;
    /**
     * 313 = c2s 战斗结果上报（漏怪列表）：[u8 round][...][u8 escapedCnt]...（046/00 抓包每回合 1 次，
     * 含 {@code enemy_xxx} 字符串；实测漏怪条数是同回合 roundEnemies 的子集）。收到 → 推 kind5/下一回合。
     */
    static final int BATTLE_REPORT = 313;
    /** 315 = c2s PreparationReadyUp（空包）：准备完成/就绪；全队都收到 315 → 立即推 kind4（否则等准备超时） */
    static final int PREP_READY = 315;
    /** 363 = 对局内表情请求 C→S：[str16 emoteId][str16 textId] */
    static final int EMOTE_REQ = 363;
    /** 364 = 对局内表情广播 S→C：[str16 uid][str16 emoteId][str16 textId] */
    static final int EMOTE_PUSH = 364;
    /** 366 = ACBattleBroadcastDn 小 ack：u8 uidIndex | u16 code | u16 strCnt | strs | u16 intCnt | u32s */
    static final int BROADCAST_ACK = 366;
    /** 348 tick 间隔（官服 10Hz，duration=100ms） */
    static final long TICK_MS = 100L;
    /** 348 的 seq 计数器（每队一份；Boss 战期间 0 起严格 +1） */
    static final Map<String, java.util.concurrent.atomic.AtomicInteger> TICK_SEQ = new ConcurrentHashMap<>();
    /** 348 tick 定时器（每队一份） */
    static final Map<String, java.util.concurrent.ScheduledFuture<?>> TICK_TASKS = new ConcurrentHashMap<>();
    /** channel → 该连接对应的 uid（306 这类「只发本人」的帧要按 uid 定位连接） */
    static final Map<io.netty.channel.Channel, String> CHANNEL_UID = new ConcurrentHashMap<>();

    // ═══════════════════════════════════════════════════════════════════════
    // A. 302 kind 状态机（kind 2 = SP_PREPARE / 商店升级；kind 5 = 战斗结算事件）
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * 每队一份的 302 kind 状态。
     *
     * <p>旧实现用「固定回合表 / 配置集合」决定 kind 2 / 5，两局实测不一致（§34.145）：
     * <ul>
     *   <li><b>kind 2（SP_PREPARE）</b>：用 046 全量 c2s+s2c 核对后，**恰好等于
     *       {@code autochessWave.isSpPrepare} 的回合** —— normal 模式 {6,9}、funny 模式 {3,9}，
     *       两局 302 kind 序列完全对上（比「按 shopLv 升级」更准：回放里 r2..r13 每回合都有人升级，
     *       但 kind 2 只在 SP 回合出现）。同时保留任务要求的 shopLv 跟踪：
     *       任一玩家商店等级上升（升级/商店刷新）也会置 {@link #pendingKind2}，下一次 302 前补 kind 2。</li>
     *   <li><b>kind 5（HELP_BATTLE 协战）</b>：事件驱动 —— 只有「战斗结算事件」到达
     *       （c2s {@code 378} 结算请求 / 战斗阶段结束定时器 / {@link #noteBattleSettled}）才发；
     *       SP 回合与最终 Boss 回合不发（回放 normal r6/r9/r14 都没有 kind 5）。</li>
     * </ul>
     */
    public static final class KindState {
        /** 下标 = uidIndex(1..4)，0 表示尚未观测 */
        public final int[] shopLv = new int[5];
        /** 已通过 366 0x0002 广播过商店升级的等级（下标=uidIndex；0=未广播） */
        public final int[] shopLvNotified = new int[5];
        /** 商店升级/刷新事件 → 下次 302 前插 kind 2 */
        public boolean pendingKind2;
        /** 战斗结算事件 → 当前/下次 302 末尾插 kind 5 */
        public boolean pendingKind5;
        /** 本回合已发过 kind 5 的回合号（防重复），-1 = 无 */
        public int kind5SentRound = -1;
        /** 本回合已发过 kind 4（战斗）的回合号（378 提前到达时判断能否立刻补 5），-1 = 无 */
        public int kind4SentRound = -1;
        /** 最近一次 pushRound 的回合 */
        public int lastRound;

        // ── 回合节奏（task-32）：准备等 315 ready/超时 → 战斗等 313/超时 → kind5 后等 376 ──
        /** 当前阶段，见 {@link #PHASE_IDLE} 等常量 */
        public int phase = PHASE_IDLE;
        /** 当前阶段所属回合（-1 = 无） */
        public int phaseRound = -1;
        /** 准备阶段已 ready 的玩家 uid（c2s 315；按 uid 去重） */
        public final Set<String> readyUids = new java.util.HashSet<>();
        /** 已 AUTH 的玩家 uid（首回合等全员 AUTH 后只推一次；宽限超时兜底） */
        public final Set<String> authedUids = new java.util.HashSet<>();
        /** 本回合是否强制发 kind5（kind5Rounds 配置 / 回合开始时 pendingKind5） */
        public boolean forcedKind5;
        /**
         * 当前回合 313 上报的漏怪数（{@code body[5]}；task-32 续）。仅当 &gt;0 才推 kind5；
         * f10 {@code helpBattleInfo.escapedEnemies} 按它写条数（0 = 没漏怪，不出现 state5）。
         */
        public int pendingEscapedCount;
        /** 首回合启动宽限定时器（AUTH 未齐时兜底） */
        public ScheduledFuture<?> startTimer;
        /** 准备阶段超时定时器（kind3 → kind4/kind6） */
        public ScheduledFuture<?> prepTimer;
        /** 战斗阶段兜底定时器（kind4/kind6 → kind5/kind7/下一回合） */
        public ScheduledFuture<?> battleTimer;
        /** kind5/kind7 之后等待 376 的兜底推进定时器 */
        public ScheduledFuture<?> advanceTimer;
    }

    /** 空闲（未启动/已结束） */
    static final int PHASE_IDLE = 0;
    /** 准备阶段：kind2/kind3 已发，等 c2s 315 全队 ready 或 normalPhaseTime 超时 */
    static final int PHASE_PREP = 3;
    /** 战斗阶段：kind4（普通）/kind6（Boss）已发，等 c2s 313 战斗结果或兜底超时 */
    static final int PHASE_BATTLE = 4;
    /** 已推 kind5（HELP_BATTLE）或 kind7（SETTLE），等待 c2s 376 推进下一回合（兜底计时） */
    static final int PHASE_SETTLED = 5;
    /** 正在切到下一回合（占位，防 376 与兜底定时器并发重复推进） */
    static final int PHASE_ADVANCING = 6;
    /** 对局结束（本模式回合已走完） */
    static final int PHASE_END = 9;

    static final Map<String, KindState> KIND_STATES = new ConcurrentHashMap<>();

    /** 取（必要时创建）某队的 kind 状态 */
    public static KindState kindState(String teamId) {
        return KIND_STATES.computeIfAbsent(teamId == null ? "__none__" : teamId, k -> new KindState());
    }

    /** 队伍解散/对局结束时清掉状态（ROUNDS、定时器与 tick 一并清） */
    public static void clearKindState(String teamId) {
        KindState st = KIND_STATES.remove(teamId == null ? "__none__" : teamId);
        if (st != null) {
            cancelPacingTimers(st);
        }
        ROUNDS.remove(teamId);
        stopTick(teamId);
    }

    /** 取消某队所有节奏定时器（准备/战斗/推进/首回合宽限） */
    static void cancelPacingTimers(KindState st) {
        if (st == null) {
            return;
        }
        synchronized (st) {
            cancelFuture(st.startTimer);
            cancelFuture(st.prepTimer);
            cancelFuture(st.battleTimer);
            cancelFuture(st.advanceTimer);
            st.startTimer = null;
            st.prepTimer = null;
            st.battleTimer = null;
            st.advanceTimer = null;
        }
    }

    /**
     * 纯函数：由状态推导某回合 302 的 kind 序列（顺序即发送顺序，离线可测）。
     *
     * <pre>
     *   SP 回合 或 商店等级变化 : 以 2 开头（SP_PREPARE / 装备入池）
     *   准备 / 战斗非最终回合   : 3, 4 [, 5（战斗结算事件到达时）]
     *   最终 Boss 回合           : 3, 6, 7（无 4/5；实测 A/B 两局 r14 都是 3,6,7）
     * </pre>
     *
     * @param round       回合号
     * @param spRound     autochessWave.isSpPrepare 回合（SP_PREPARE）
     * @param shopChanged 有玩家 shopLv 上升（升级/商店刷新事件）
     * @param settleEvent 战斗结算事件已到达（378 结算请求 / 战斗阶段结束）
     * @param bossRound   最终 Boss 回合（6=最终领袖轮，7=Boss 轮）
     */
    public static List<Integer> kindsFor(int round, boolean spRound, boolean shopChanged,
                                         boolean settleEvent, boolean bossRound) {
        List<Integer> out = new ArrayList<>();
        if (spRound || shopChanged) {
            out.add(2);
        }
        out.add(3);
        if (bossRound || round >= 14) {
            out.add(6);
            out.add(7);
            return out;
        }
        out.add(4);
        // SP 回合不吃 kind 5（回放 normal r6/r9 均无 HELP_BATTLE）；Boss 回合已提前返回
        if (settleEvent && !spRound) {
            out.add(5);
        }
        return out;
    }

    /** 读某队状态 + 本局上下文，推导本回合 kind 序列（运行时入口） */
    static List<Integer> kindsOfTeam(String teamId, int round, AutoChessBattleContext.Ctx bc) {
        KindState st = kindState(teamId);
        String mode = AutoChessBattleContext.normMode(bc == null ? null : bc.modeId);
        boolean shopChanged = observeShopLv(st, bc);
        boolean spRound = isSpPrepareRound(mode, round) || kind2Rounds().contains(round);
        boolean bossRound = isBossRound(mode, round);
        boolean settleForced = kind5Rounds().contains(round);
        boolean settle = settleForced
                || (st.pendingKind5 && helpBattle() && !spRound && !bossRound);
        st.pendingKind2 = false;   // 本次消费（触发都已在 kinds 里体现）
        st.pendingKind5 = false;
        return kindsFor(round, spRound, shopChanged, settle, bossRound);
    }

    /** 比较并更新各玩家 shopLv；任一上升 → 返回 true（商店升级/刷新事件） */
    static boolean observeShopLv(KindState st, AutoChessBattleContext.Ctx bc) {
        if (bc == null || bc.players == null || bc.players.isEmpty()) {
            return false;
        }
        boolean changed = false;
        int n = Math.min(4, bc.players.size());
        for (int i = 0; i < n; i++) {
            AutoChessBattleContext.Player pl = bc.players.get(i);
            int lv = pl == null ? 1 : Math.max(1, pl.shopLv);
            int idx = i + 1;
            if (st.shopLv[idx] > 0 && lv > st.shopLv[idx]) {
                changed = true;
                ArknightsApplication.LOGGER.info("[autochess][battle] 商店升级事件 uidIndex=" + idx
                        + " shopLv " + st.shopLv[idx] + "→" + lv + "（下次 302 前插 kind 2）");
            }
            st.shopLv[idx] = lv;
        }
        return changed;
    }

    /** 外部事件入口：把某玩家商店等级改成 newLv（升级/商店刷新时刻）；下一次 pushRound 插 kind 2 */
    public static void noteShopUpgrade(String teamId, long uid, int newLv) {
        AutoChessBattleContext.Ctx bc = AutoChessBattleContext.byTeam(teamId);
        if (bc != null && bc.players != null) {
            for (AutoChessBattleContext.Player pl : bc.players) {
                if (pl != null && pl.uid == uid) {
                    pl.shopLv = Math.max(1, newLv);
                    break;
                }
            }
        }
        kindState(teamId).pendingKind2 = true;
    }

    /** 外部事件入口：商店刷新（等级不变也视为入池事件）→ 下一次 302 前插 kind 2 */
    public static void noteShopRefresh(String teamId) {
        kindState(teamId).pendingKind2 = true;
    }

    /** 战斗结算事件：378 结算请求 / 战斗阶段结束定时器 都会调；下一次/当前回合末尾补 kind 5 */
    public static void noteBattleSettled(String teamId) {
        kindState(teamId).pendingKind5 = true;
        ArknightsApplication.LOGGER.info("[autochess][battle] 战斗结算事件 team=" + teamId + " → kind 5 待发");
    }

    /** 是否发 kind 5（HELP_BATTLE）：server.autochess.helpBattle，缺省 true；显式 false 可关 */
    static boolean helpBattle() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            if (ac == null) {
                return true;
            }
            Object v = ac.get("helpBattle");
            return v == null || ac.getBooleanValue("helpBattle");
        } catch (Exception e) {
            return true;
        }
    }


    /**
     * 生成 op302（玩家状态 / 波次下发）。
     *
     * 结构（110 帧实抓包反推，见笔记 §34.104）：
     * <pre>
     * [u8 uidIndex][u8 kind][u8 round][u64 ts]
     * [u16 玩家数]
     * 玩家块 × N，每块 14 字节：
     *   uidIndex | gameFinish | 1 | shopLv | 0 | hp | state | streak1 | streak2 | bool9 | 0 | 0 | 0 | 0
     * [u16 0]
     * [u16 len + "enemy_xxx"]     ← kind=3 进攻波次时的敌人 id
     * </pre>
     *
     * @param selfIndex 接收者的 uidIndex（1..N）
     * @param kind      2=装备入池 3=进攻波次 4=休整 5=机变 6=最终领袖轮 7=Boss轮
     * @param round     回合号（1..14）
     * @param players   本局玩家（按对局内顺序，index 从 1 开始）
     * @param enemyKey  本波敌人 id（kind=3/6/7 用，可为 null）
     */
    /**
     * 写一个 14 字节玩家块（302 与 310 共用）。
     * 布局实测自官服抓包：uidIndex, gameFinish, 1, shopLv, 0, hp, state, streak1, streak2, bool9, 0, 0, 0, 0
     */
    static void writePlayerBlock(ByteBuf p, AutoChessBattleContext.Player pl, int index) {
        writePlayerBlock(p, pl, index, 4);
    }

    /**
     * 带阶段状态的玩家块。
     *
     * <p>实测（41 帧逐列统计）：{@code col6} 随阶段变化 —— 阶段 3(准备)=2，阶段 4/5=4。
     * 之前写死 4，导致「准备阶段」被客户端当成「战斗中」，于是它一直等阶段结束。
     */
    static void writePlayerBlock(ByteBuf p, AutoChessBattleContext.Player pl, int index, int state) {
        p.writeByte(index);                                          // r0 uidIndex
        p.writeByte(0);                                              // r1 gameFinish
        p.writeByte(1);                                              // r2 常量 1
        p.writeByte(pl == null ? 1 : Math.max(1, pl.shopLv));        // r3 shopLv 1..6
        p.writeByte(0);                                              // r4 填充
        p.writeByte(pl == null || pl.hp <= 0 ? 0 : pl.hp);           // r5 hp（存活时恒 >0）
        p.writeByte(state);                                          // r6 state（3=准备→2，4/5→4）
        p.writeByte(0);                                              // r7 streak1
        p.writeByte(0);                                              // r8 streak2
        p.writeByte(0);                                              // r9 bool9
        p.writeByte(0);                                              // r10
        p.writeByte(0);                                              // r11
        p.writeByte(0);                                              // r12
        p.writeByte(0);                                              // r13
    }

    /**
     * 310（BOARD_STATUS）= u16 玩家数 + N × 14 字节玩家块，**没有尾部 u16、没有 enemyKey**。
     * 实测：58 = 2 + 14×4，头部恒为 {@code 00 04}。
     */
    static ByteBuf build310(java.util.List<AutoChessBattleContext.Player> players) {
        int n = players == null ? 0 : Math.min(4, players.size());
        ByteBuf p = Unpooled.buffer(2 + n * 14);
        p.writeShort(n);
        for (int i = 0; i < n; i++) {
            writePlayerBlock(p, players.get(i), i + 1);
        }
        return p;
    }

    static ByteBuf build302(int selfIndex, int kind, int round,
                            java.util.List<AutoChessBattleContext.Player> players, String enemyKey) {
        return build302Full(selfIndex, kind, round, players, enemyKey, null, null);
    }

    /**
     * 生成 op302（AutoChessBattleSceneChangeStatusDn = AutoChessBattleSceneStatus）。
     *
     * <p>头部：{@code [u8 selfIndex][u8 state=kind][u8 round][u64 forceEndTs][u16 nPlayers]}
     * + n × 14B runtimePlayers 块。
     *
     * <p>尾部（§34.193–§34.195 + _S_8_11 定稿；41 帧整条尾部 100% 消费完）：
     * <pre>
     *  5 roundEnemies        u16 cnt + 组 × (u8 enemyType | str16 enemyKey | u8 actionIndex | u8 count | u8 round)
     *  6 specialPreparation  u16 cnt + cnt × SpPreparationInfo（见 writeSpecialPreparation）
     *  7 preparationStatus   u16 cnt + 每人 Prep 块（见 writePrepBlock）
     *  8 bossRoundDetail     u16 cnt + cnt × {isHiddenBoss u8, bossId str16, hp i16, groupInfos…}
     *  9 selfBattleInfos     u16 cnt + cnt × {playerIndex u8, enemyInfos…}
     * 10 helpBattleInfo      u16 cnt + cnt × {escapedEnemies…, players…}
     * 11 bossBattleInfo      u16 cnt + cnt × {group, bossHp, enemyCount, enemyGroup…, players…}
     * 12 lastBattleResult    u16 cnt + cnt × (u8 uidIndex | u16 hpCost)
     * 13 settleBattleResult  u16 cnt + cnt × {settleState u8, bossRecords…}   ← 是列表，不是标量！
     * 14 globalBattleEffects u16 cnt + cnt × (str16 effectId | u32 effectParam)
     * </pre>
     *
     * <p>生成策略：8（仅 r14 的 kind 3/6）、12、13（仅 kind 7）按 _S_8_11 实测形状生成；
     * 9（仅 kind=4）、10（仅 kind=5）、11（仅 kind=6 且 round>=14）按官服实测结构确定性生成：
     * f5/f9/f10/f11 的敌人数据全部走 {@link Op300#roundEnemiesOf(int, String)}（**按 mode 选槽位调度**，
     * normal 房间不再是 funny 调度）；f7 / f10 / f11 的部署块共用 {@link #writeDeploymentBody}
     * （task-32 起为空部署：charChess/equipChess/trapChess/positions 全空，仅保留 bonds 26 条）；
     * f10 players=队友、{@code escapedEnemies} 条数 = 313 上报的漏怪数（task-32 续；>0 才发 kind5）。
     * 尾部默认按状态生成；旧的 {@code tail302Hex} 固定字节只有在
     * {@code server.autochess.tail302Inject=true} 时才注入（见 {@link #tail302Inject()}）。
     *
     * @param modeId 模式 id（决定 SP 选项/商店表/敌人调度；null → mode_multi_funny）
     * @param bossId 首领 id（r14 的 bossRoundDetail / settleBattleResult 用；null/空 → boss_11）
     */
    static ByteBuf build302Full(int selfIndex, int kind, int round,
                                java.util.List<AutoChessBattleContext.Player> players, String enemyKey,
                                String modeId, String bossId) {
        return build302Full(selfIndex, kind, round, players, enemyKey, modeId, bossId, 0);
    }

    /**
     * 全参版（task-32 续）：多一个 {@code escapedCount} —— 当前回合 313 上报的漏怪数（kind5 的 f10
     * escapedEnemies 条数）。旧 7 参重载等价 escapedCount=0（保留给旧脚本/测试反射）。
     *
     * @param modeId        模式 id（f5/f9/f10/f11 的 {@code Op300.roundEnemiesOf(round, mode)} 同源；null → funny）
     * @param bossId        首领 id（null/空 → boss_11）
     * @param escapedCount  漏怪数（仅 kind=5 用；0 → f10 escapedEnemies 空）
     */
    static ByteBuf build302Full(int selfIndex, int kind, int round,
                                java.util.List<AutoChessBattleContext.Player> players, String enemyKey,
                                String modeId, String bossId, int escapedCount) {
        int n = players == null ? 0 : Math.min(4, players.size());
        ByteBuf p = Unpooled.buffer(512 + n * 320);
        p.writeByte(selfIndex);
        p.writeByte(kind);
        p.writeByte(round);
        p.writeLong(System.currentTimeMillis() / 1000L);   // forceEndTs（u64 秒级时间戳）
        p.writeShort(n);
        // 玩家块 r6：SP/准备=2，战斗/协战/Boss/结算=4（实测 41 帧逐列：kind2/3→2，kind4/5/6/7→4）
        int phaseState = (kind == 2 || kind == 3) ? 2 : 4;
        for (int i = 0; i < n; i++) {
            writePlayerBlock(p, players.get(i), i + 1, phaseState);
        }
        // ── 尾部（§34.193–§34.195）：按状态生成 ──
        if (tail302Inject()) {
            byte[] injected = tail302Of();
            if (injected != null && injected.length > 0) {
                p.writeBytes(injected);          // 对照实验：原样接官方尾部字节
                ArknightsApplication.LOGGER.info("[autochess][battle] 302 使用注入尾部 "
                        + injected.length + "B（round=" + round + " kind=" + kind + "）");
                return p;
            }
        }
        if (!rich302()) {
            p.writeShort(0);
            return p;
        }
        String mode = AutoChessBattleContext.normMode(modeId);
        String boss = bossIdOf(bossId);
        writeRoundEnemies(p, round, kind, mode);                  // 字段 5
        writeSpecialPreparation(p, kind, round, n, mode);         // 字段 6
        writePreparationStatus(p, kind, round, players, n, mode); // 字段 7
        writeBossRoundDetail(p, kind, round, boss, n);            // 字段 8
        writeSelfBattleInfos(p, kind, round, n, mode);            // 字段 9（仅 kind=4；mode 同源）
        writeHelpBattleInfo(p, kind, round, players, n, selfIndex, mode, escapedCount); // 字段 10（仅 kind=5；escaped=313 count）
        writeBossBattleInfo(p, kind, round, players, n, mode);    // 字段 11（仅 r14 的 kind=6；mode 同源）
        writeLastBattleResult(p, kind, round, n);                 // 字段 12
        writeSettleBattleResult(p, kind, boss);                   // 字段 13
        writeGlobalBattleEffects(p, round);                       // 字段 14
        return p;
    }

    /** 首领 id：ctx.bossId 非空用它，否则 boss_11（与 Op300.synth 的缺省一致） */
    static String bossIdOf(String bossId) {
        if (bossId != null) {
            String b = bossId.trim();
            if (!b.isEmpty() && !"null".equalsIgnoreCase(b)) {
                return b;
            }
        }
        return "boss_11";
    }

    /**
     * 字段 8 bossRoundDetail（_S_8_11：r14 的 state3 与 state6 各 1 条、26B、逐字节相同）：
     * {@code u16 cnt + cnt×{isHiddenBoss u8, bossId str16, hp i16, groupInfos: u16 cnt + cnt×{group u8, players: u16 cnt + cnt×u8}}}。
     *
     * <p>仅最终回合（round >= 14）的 kind 3/6 写 1 条；其余阶段 u16 0。
     * 生成规则：isHiddenBoss=0、bossId、hp=98（回放样本值；UNKNOWN：是否随模式/人数变化未验证）、
     * 2 组（group1=偶数 uidIndex、group2=奇数 uidIndex，与回放 4 人样本 [{1:[2,4]},{2:[1,3]}] 一致）。
     */
    static void writeBossRoundDetail(ByteBuf p, int kind, int round, String bossId, int n) {
        if (!(round >= 14 && (kind == 3 || kind == 6))) {
            p.writeShort(0);
            return;
        }
        p.writeShort(1);                     // 1 × BossRoundInfo
        p.writeByte(0);                      // isHiddenBoss
        AutoChessProtocol.writeStr(p, bossId);
        p.writeShort(98);                    // hp i16（回放样本值；UNKNOWN）
        List<Integer> g1 = new ArrayList<>();
        List<Integer> g2 = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            if (i % 2 == 0) {
                g1.add(i);
            } else {
                g2.add(i);
            }
        }
        int groups = (g1.isEmpty() ? 0 : 1) + (g2.isEmpty() ? 0 : 1);
        p.writeShort(groups);
        if (!g1.isEmpty()) {
            p.writeByte(1);                  // group 1 = 偶数 uidIndex（回放 [2,4]）
            p.writeShort(g1.size());
            for (int u : g1) {
                p.writeByte(u);
            }
        }
        if (!g2.isEmpty()) {
            p.writeByte(2);                  // group 2 = 奇数 uidIndex（回放 [1,3]）
            p.writeShort(g2.size());
            for (int u : g2) {
                p.writeByte(u);
            }
        }
    }

    /**
     * 字段 9 selfBattleInfos：**仅 kind=4（BATTLE）非空**（官服 13 帧 state4 实测）。
     *
     * <pre>
     * u16 n + n × { playerIndex u8,
     *               enemyInfos: u16 cnt + cnt × { enemyId str16, actionIndex u8,
     *                                             effectInstId u32,
     *                                             instIdList: u16 cnt + cnt×u32 } }
     * </pre>
     *
     * <p>playerIndex=1..n；每个玩家的 enemyInfos 与同回合字段 5 的 roundEnemies 同源
     * （{@link Op300#roundEnemiesOf(int, String)}，**按 mode 选槽位调度**）；actionIndex 按组序 0..；
     * effectInstId=0；instIdList 从 {@code round*1000+100} 起按「玩家→敌人组」顺序严格递增（同帧唯一、单调）。
     */
    static void writeSelfBattleInfos(ByteBuf p, int kind, int round, int n, String modeId) {
        if (kind != 4 || n <= 0) {
            p.writeShort(0);
            return;
        }
        List<Object[]> enemies = Op300.roundEnemiesOf(round, modeId);
        if (enemies == null || enemies.isEmpty()) {
            p.writeShort(0);
            return;
        }
        p.writeShort(n);                                     // n × SelfBattleInfo
        int nextInst = round * 1000 + 100;                   // 回放 r1=122.. / r2=146..，这里用确定性起点
        for (int uidIndex = 1; uidIndex <= n; uidIndex++) {
            p.writeByte(uidIndex);                           // playerIndex
            p.writeShort(enemies.size());                    // enemyInfos
            for (int i = 0; i < enemies.size(); i++) {
                Object[] e = enemies.get(i);
                int cnt = Math.min(255, Math.max(0, ((Number) e[1]).intValue()));
                AutoChessProtocol.writeStr(p, String.valueOf(e[0]));  // enemyId = roundEnemies.enemyKey
                p.writeByte(i);                                       // actionIndex
                p.writeInt(0);                                        // effectInstId（实测恒 0）
                p.writeShort(cnt);                                    // instIdList
                for (int k = 0; k < cnt; k++) {
                    p.writeInt(nextInst++);
                }
            }
        }
    }

    /**
     * f10 的 help 玩家下标：**来帮忙的队友**（不含自己，按玩家 uid 升序取第 1 个）。
     * <ul>
     *   <li>2 人房：另一个玩家（唯一队友）；</li>
     *   <li>4 人房：其余玩家中 uid 最小的 1 个；</li>
     *   <li>1 人房：没有队友 → 空列表（线格式合法）。</li>
     * </ul>
     *
     * @param selfIndex 该 302 帧的 selfIndex（1..n）；用于排除自己
     * @param players   本局玩家（index 从 1 开始，按对局内顺序）
     */
    static int[] helpPlayerIndexes(int n, int selfIndex,
                                   List<AutoChessBattleContext.Player> players) {
        if (n <= 1) {
            return new int[0];
        }
        List<Integer> others = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (i + 1 != selfIndex) {
                others.add(i);
            }
        }
        if (others.isEmpty()) {
            return new int[0];
        }
        // 按 uid 升序（uid 缺失/相同则按 uidIndex）取第一个队友
        others.sort((a, b) -> {
            long ua = (players != null && a < players.size() && players.get(a) != null)
                    ? players.get(a).uid : Long.MAX_VALUE;
            long ub = (players != null && b < players.size() && players.get(b) != null)
                    ? players.get(b).uid : Long.MAX_VALUE;
            return ua != ub ? Long.compare(ua, ub) : Integer.compare(a, b);
        });
        return new int[]{others.get(0)};
    }

    /**
     * 字段 10 helpBattleInfo：**仅 kind=5（HELP_BATTLE）非空**（官服 10 帧 state5 实测）。
     *
     * <pre>
     * u16 1 + { escapedEnemies: u16 cnt + cnt × { ownerPlayerIndex u8, enemyId str16,
     *                                            enemyInstId u32, isToken u8, isSpecial u8 },
     *           players: u16 cnt + cnt × { deployment: PlayerDeploymentInfo,
     *                                      charBattleStatusList: u16 cnt + cnt × { instId u32,
     *                                        hpRatio u8, spRatio u8, respawnRatio u8 } } }
     * </pre>
     *
     * <p>help 语义（用户 2026-12-15 口径 + lvldata 反汇编 / 313 探针结论；task-32 续）：
     * 漏掉的怪由「完美战斗」的队友来帮忙——成功当下不扣 hp，只扣没挡下的那部分。
     * <ul>
     *   <li><b>escapedEnemies = 当前回合 313 上报的漏怪数</b>（{@code body[5]}，与官服 state5 逐回合一致：
     *       5,4,1,2,13,19,1,6,15,12 等；**state5 只在有漏怪（count&gt;0）时出现**，没有 escaped=0 的 state5）。
     *       每条 {@code {ownerPlayerIndex(1..n 轮流), enemyId(同回合 roundEnemies enemyKey 循环; 无则 ""),
     *       enemyInstId(500000+round*1000+i*17 唯一), isToken=0, isSpecial=0}}；
     *       f10 非空 → 客户端 {@code PrepareLevelForHelpBattle} 不会走 "Empty help battle data" 空分支；</li>
     *   <li><b>players = 队友</b>：{@link #helpPlayerIndexes}（2 人房=另一个玩家；4 人房=其余玩家中 uid 最小者）；</li>
     *   <li><b>deployment 与 f7 同源</b>（当前无合成部署 → charChess/positions/equip/trap 全空，bonds 26 条保留）；
     *       charBattleStatusList 随部署为空（0 条；线格式合法）。</li>
     * </ul>
     *
     * @param escapedCount 313 上报的漏怪数（仅 kind5 有效；0 → escapedEnemies 空列表）
     * @param modeId       模式 id（{@code Op300.roundEnemiesOf(round, mode)} 取 enemyId；null → funny）
     */
    static void writeHelpBattleInfo(ByteBuf p, int kind, int round,
                                    List<AutoChessBattleContext.Player> players, int n, int selfIndex,
                                    String modeId, int escapedCount) {
        if (kind != 5 || n <= 0) {
            p.writeShort(0);
            return;
        }
        int esc = Math.max(0, escapedCount);
        p.writeShort(1);                                     // 1 × HelpBattleInfo
        p.writeShort(esc);                                   // escapedEnemies：与 313 漏怪数一致
        if (esc > 0) {
            // enemyId 取同回合 roundEnemies 的 enemyKey 按条循环（mode 与 f5/f9/f11 同源；无则 ""）
            List<String> keys = new ArrayList<>();
            List<Object[]> enemies = Op300.roundEnemiesOf(round, modeId);
            if (enemies != null) {
                for (Object[] e : enemies) {
                    if (e != null && e[0] != null) {
                        keys.add(String.valueOf(e[0]));
                    }
                }
            }
            for (int i = 0; i < esc; i++) {
                p.writeByte((i % n) + 1);                    // ownerPlayerIndex：1..n 轮流
                AutoChessProtocol.writeStr(p, keys.isEmpty() ? "" : keys.get(i % keys.size())); // enemyId
                p.writeInt(500000 + round * 1000 + i * 17);  // enemyInstId：全对局唯一（round 分段）
                p.writeByte(0);                              // isToken
                p.writeByte(0);                              // isSpecial
            }
        }
        int[] idxs = helpPlayerIndexes(n, selfIndex, players);
        p.writeShort(idxs.length);                           // players = 来帮忙的队友
        for (int idx : idxs) {
            int uidIndex = idx + 1;
            AutoChessBattleContext.Player pl = players == null ? null : players.get(idx);
            writeDeployment(p, pl, uidIndex);                // deployment（与 f7 同构同值；当前为空）
            p.writeShort(0);                                 // charBattleStatusList（空：无部署单位 → 0 条，合法）
        }
    }

    /**
     * 字段 11 bossBattleInfo：**仅 kind=6（BOSS_BATTLE）且 round>=14 非空**（官服 r14 帧 39 实测）。
     *
     * <pre>
     * u16 1 + { group u8, bossHp u32, enemyCount u16 | enemyGroup: u16 cnt +
     *   cnt × { playerGroup u8, enemyId str16, actionIndex u8, effectInstId u32,
     *           instIdList: u16 cnt + cnt×u32 } | players: u16 cnt + cnt × PlayerDeploymentInfo }
     * </pre>
     *
     * <p>group=2、bossHp=3199980（回放 r14 样本值，UNKNOWN：真实血量未建模）；
     * enemyGroup 用 r14 的 roundEnemies 展开（每条一个 enemyId/actionIndex，instId 从 1000 起顺序）；
     * enemyCount=Σ instIdList（官方 169 = Σ168+1，UNKNOWN，取 Σ）；playerGroup 按组序 1/2 交替；
     * players = n 个 deployment（**纯 PlayerDeploymentInfo，无 charBattleStatusList**；
     * 注意与字段 10 的 players 元素不同）。
     */
    static void writeBossBattleInfo(ByteBuf p, int kind, int round,
                                    List<AutoChessBattleContext.Player> players, int n, String modeId) {
        if (!(kind == 6 && round >= 14) || n <= 0) {
            p.writeShort(0);
            return;
        }
        List<Object[]> enemies = Op300.roundEnemiesOf(round, modeId);
        if (enemies == null) {
            enemies = List.of();
        }
        int total = 0;
        for (Object[] e : enemies) {
            total += Math.min(255, Math.max(0, ((Number) e[1]).intValue()));
        }
        p.writeShort(1);                                     // 1 × BossBattleInfo
        p.writeByte(2);                                      // group（与 f8 的两组 / 回放样本一致）
        p.writeInt(3199980);                                 // bossHp u32（回放样本值；UNKNOWN）
        p.writeShort(total);                                 // enemyCount u16 = Σ instIdList
        p.writeShort(enemies.size());                        // enemyGroup
        int nextInst = 1000;                                 // 回放从 1110 起；这里从 1000 起顺序分配
        for (int i = 0; i < enemies.size(); i++) {
            Object[] e = enemies.get(i);
            int cnt = Math.min(255, Math.max(0, ((Number) e[1]).intValue()));
            p.writeByte((i % 2) + 1);                        // playerGroup（1/2 交替；UNKNOWN）
            AutoChessProtocol.writeStr(p, String.valueOf(e[0]));  // enemyId
            p.writeByte(i);                                       // actionIndex
            p.writeInt(0);                                        // effectInstId
            p.writeShort(cnt);                                    // instIdList
            for (int k = 0; k < cnt; k++) {
                p.writeInt(nextInst++);
            }
        }
        p.writeShort(n);                                     // players：n × 纯 deployment
        for (int i = 0; i < n; i++) {
            writeDeployment(p, players == null ? null : players.get(i), i + 1);
        }
    }

    /**
     * 字段 12 lastBattleResult：{@code u16 cnt + cnt×(u8 uidIndex | u16 hpCost)}（3B/条，hpCost 实测恒 0）。
     * 实测非空：kind 2（SP_PREPARE）、kind 7（SETTLE）、kind 3 且 round >= 2（上一回合结果）；
     * kind 4/5/6 与第 1 回合准备阶段为空（u16 0）。
     */
    static void writeLastBattleResult(ByteBuf p, int kind, int round, int n) {
        boolean has = (kind == 2) || (kind == 7) || (kind == 3 && round >= 2);
        if (!has) {
            p.writeShort(0);
            return;
        }
        p.writeShort(n);
        for (int i = 1; i <= n; i++) {
            p.writeByte(i);                  // uidIndex（1..n 排列；回放里顺序随帧旋转）
            p.writeShort(0);                 // hpCost（实测恒 0；UNKNOWN：真实扣血未建模）
        }
    }

    /**
     * 字段 13 settleBattleResult：**是列表**（_S_8_11 修正）：
     * {@code u16 cnt + cnt×{settleState u8, bossRecords: u16 cnt + cnt×{bossId str16, isDead u8, isHiddenBoss u8}}}。
     *
     * <p>仅 kind 7（SETTLE）写 1 条：settleState=1(SUCCESS)、bossRecords=[(bossId, isDead=1, isHiddenBoss=0)]
     * （回放 r14 结算帧 16B，boss_11）。其余阶段写 u16 0。
     */
    static void writeSettleBattleResult(ByteBuf p, int kind, String bossId) {
        if (kind != 7) {
            p.writeShort(0);
            return;
        }
        p.writeShort(1);                     // 1 × SettleInfo
        p.writeByte(1);                      // settleState = 1 (SUCCESS)
        p.writeShort(1);                     // 1 bossRecord
        AutoChessProtocol.writeStr(p, bossId);
        p.writeByte(1);                      // isDead
        p.writeByte(0);                      // isHiddenBoss
    }

    // ── 302 尾部各字段的写端（宽度全部来自 §34.193–§34.195 的实测/反汇编） ──────────

    /**
     * 写字段 5 roundEnemies：仅准备阶段（kind=3）带敌人组，其余阶段空列表（实测 41/41）。
     *
     * <p>enemyType 用 {@code Op300.slotEnemyTypeId}（与 op300 sceneDetail 的 roundEnemies 同一套
     * 槽位调度），与官服 41 帧 f5 逐回合核对一致（r1=3, r2=3, r3=8, r4=8, r5=1, r6=9, r7=3, r8=1,
     * r9=8, r10=9, r11=9, r12=1, r13=1, r14=1）；旧的 {@code min(9, 3 + round/4)} 在 r3/r4/r8 起对不上。
     */
    static void writeRoundEnemies(ByteBuf p, int round, int kind) {
        writeRoundEnemies(p, round, kind, null);
    }

    static void writeRoundEnemies(ByteBuf p, int round, int kind, String modeId) {
        if (kind != 3) {
            p.writeShort(0);
            return;
        }
        List<Object[]> enemies = Op300.roundEnemiesOf(round, modeId);
        if (enemies == null || enemies.isEmpty()) {
            p.writeShort(0);
            return;
        }
        int enemyType = f5EnemyType(round, modeId);
        p.writeShort(enemies.size());
        for (int i = 0; i < enemies.size(); i++) {
            Object[] e = enemies.get(i);
            p.writeByte(enemyType);                                  // enemyType / level
            AutoChessProtocol.writeStr(p, String.valueOf(e[0]));     // enemyKey
            p.writeByte(i);                                          // actionIndex
            p.writeByte(Math.min(255, ((Number) e[1]).intValue()));  // count
            p.writeByte(round);                                      // round
        }
    }

    /** 该回合的 enemyType：lane 调度表（Op300.slotEnemyTypeId，与 op300 sceneDetail 同源） */
    static int f5EnemyType(int round, String modeId) {
        String mode = AutoChessBattleContext.normMode(modeId);
        int rounds = Op300.roundCountOf(mode);
        return Op300.slotEnemyTypeId(round, rounds, Op300.enemyTypesOf());
    }

    /**
     * 写字段 6 specialPreparation（**本轮新解**：两帧 SP_PREPARE 样本 f392/f694 正好消费到 field7 起点）：
     *
     * <pre>
     * u16 count + count × SpPreparationInfo {
     *   u16 optionsCnt + options × (str16 unitId | u8 slotId | u8 price)
     *   u16 playersQueueCnt + playersQueue × (u8 uidIndex | u8 choice)
     *   str16 spId | u64 finTs | u8 currQueueIndex | u8 isCoopSelection
     * }
     * </pre>
     *
     * <p>仅 kind=2（SP_PREPARE 回合）非空；其余写 u16 0。选项按 V3_1 表生成：
     * EQUIP_FREE 取 trapShopChessDatas 的 {@code chess_item_*}，BUFF_SELECT 取 effectInfoDataDict
     * 的 {@code allybuff_select_*}；spId 取 effectChoiceInfoDict 的 choiceEventId。
     */
    static void writeSpecialPreparation(ByteBuf p, int kind, int round, int nPlayers, String modeId) {
        if (kind != 2) {
            p.writeShort(0);
            return;
        }
        String spId = spChoiceEventOf(round);
        String[] opts = spOptionsOf(spId, round);
        if (opts == null || opts.length == 0) {
            p.writeShort(0);
            return;
        }
        p.writeShort(1);                    // 1 × SpPreparationInfo
        p.writeShort(opts.length);          // options
        for (int i = 0; i < opts.length; i++) {
            AutoChessProtocol.writeStr(p, opts[i]);
            p.writeByte(i);                 // slotId
            p.writeByte(0);                 // price（机变选项免费；实测恒 0）
        }
        p.writeShort(nPlayers);             // playersQueue
        for (int k = 0; k < nPlayers; k++) {
            // 轮流选：按回合旋转的确定顺序（实测两帧为随机排列；这里取确定顺序保证可复现）
            p.writeByte(((round + k) % Math.max(1, nPlayers)) + 1);
            p.writeByte(0);                 // choice：默认选第 0 项（与 332 的 choice=0 一致）
        }
        AutoChessProtocol.writeStr(p, spId);
        p.writeLong(System.currentTimeMillis() / 1000L + spPhaseSeconds(modeId));  // finTs(u64)
        p.writeByte(0);                     // currQueueIndex
        p.writeByte(0);                     // isCoopSelection
    }

    /**
     * SP 回合的机变事件（choiceEventId）：normal r6 = artifact_paid_1（EQUIP_FREE，chess_item_*）、
     * r9 = buff_select_3（BUFF_SELECT，allybuff_select_*）；funny r3 = chess_item_*（EQUIP_FREE）。
     * 规则：SP 回合按回合段选事件；两帧样本与表均能对上。
     */
    static String spChoiceEventOf(int round) {
        return round <= 6 ? "artifact_paid_1" : "buff_select_3";
    }

    /** 机变选项（6 个）：从 V3_1 表按回合确定性地取；表缺失时退回实测样本 id */
    static String[] spOptionsOf(String spId, int round) {
        boolean buff = "buff_select_3".equals(spId) || (spId != null && spId.startsWith("buff_select"));
        List<String> pool = new ArrayList<>();
        try {
            com.alibaba.fastjson.JSONObject node = actNode();
            if (buff) {
                com.alibaba.fastjson.JSONObject eff = node.getJSONObject("effectInfoDataDict");
                if (eff != null) {
                    for (String k : new java.util.TreeSet<>(eff.keySet())) {
                        if (k.startsWith("allybuff_select_")) {
                            pool.add(k);
                        }
                    }
                }
            } else {
                com.alibaba.fastjson.JSONObject trap = node.getJSONObject("trapShopChessDatas");
                if (trap != null) {
                    for (String k : new java.util.TreeSet<>(trap.keySet())) {
                        if (k.startsWith("chess_item_")) {
                            pool.add(k);
                        }
                    }
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 生成 SP 选项失败: " + e);
        }
        if (pool.isEmpty()) {
            pool.addAll(buff
                    ? List.of("allybuff_select_3", "allybuff_select_7_1", "allybuff_select_7_4",
                            "allybuff_select_18", "allybuff_select_1", "allybuff_select_2_1")
                    : List.of("chess_item_3_11_e_a", "chess_item_6_09_e_a", "chess_item_6_11_e_a",
                            "chess_item_3_16_e_a", "chess_item_1_03_e_a", "chess_item_6_02_e_a"));
        }
        int n = Math.min(6, pool.size());
        String[] out = new String[n];
        int start = pool.isEmpty() ? 0 : (int) ((round * 7L + 3) % pool.size());
        for (int i = 0; i < n; i++) {
            out[i] = pool.get((start + i) % pool.size());
        }
        return out;
    }

    /** 机变阶段时长（秒）：modeDataDict[mode].specialPhaseTime（缺省 16） */
    static int spPhaseSeconds(String modeId) {
        try {
            com.alibaba.fastjson.JSONObject md = actNode().getJSONObject("modeDataDict");
            com.alibaba.fastjson.JSONObject m = md == null ? null : md.getJSONObject(modeId);
            if (m != null && m.get("specialPhaseTime") != null) {
                return Math.max(1, m.getIntValue("specialPhaseTime"));
            }
        } catch (Exception ignore) {
        }
        return 16;
    }

    /**
     * 写字段 7 preparationStatus：u16 人数 + 每人一个 Prep 块（宽度表见 §34.195）。
     * 实测：kind=7（SETTLE）帧 prepCnt=0；其余阶段（2/3/4/5/6）都是 nPlayers 个块。
     *
     * <p><b>去掉合成部署（task-32）</b>：旧实现用「每玩家 2 棋子 + 2 位置」造出地图上凭空多 2 个干员
     * （用户明确不要）→ 现在 f7 块与 f10/f11 的 deployment 统一写空 charChess/equipChess/trapChess/
     * positions，仅保留 bonds 26 条；真实棋盘由后续商店/摆位协议（371/335/327…）驱动。
     */
    static void writePreparationStatus(ByteBuf p, int kind, int round,
                                       List<AutoChessBattleContext.Player> players, int n, String modeId) {
        int count = (kind == 7) ? 0 : n;
        p.writeShort(count);
        for (int i = 0; i < count; i++) {
            writePrepBlock(p, players.get(i), i + 1, round, modeId);
        }
    }

    /**
     * 单个 Prep 块（AutoChessBattlePreparationStatus；读序 = 客户端 Read 顺序，§34.195）：
     *
     * <pre>
     * uidIndex u8 | hp i16 | round u8
     * store : u8 level | u8 coin | u8 upgradePrice | u8 refreshPrice | u8 isSpecialGoods
     *         | u8 freeRefreshCnt | u8 specialRefresh | u16 goodsCnt
     *         | goodsCnt × (u8 slotId | u8 price | i16 chessIdentifier | u8 isFrozen) | u8 refreshSeq
     *         → 10 + 5×goodsCnt
     * charChess : u16 cnt + cnt × (u32 instId | u16 nEquip | nEquip×u32 | i16 chessId | i16 bondMaxAdd | u8 soldPrice)
     *             → 11B + 4×nEquip/条
     * equipChess / trapChess : u16 cnt + cnt × (u32 instId | i16 chessIdentifier)          → 6B/条
     * positions : u16 cnt + cnt × (u32 instId | u32 pos | u8 direction | u8 chessType)    → 10B/条（不是旧 16B）
     * bonds : u16 cnt + cnt × (u8 isActive | i16 stackPersist | i16 stackTmp | u8 bondIdentifier | u8 charCnt) → 7B/条
     * selfChoice : u16 optionsCnt + options × (str16 unitId | u8 slotId | u8 price) [+ str16 id if options 非空]
     * maxDeploymentCnt : u8
     * effectEnemies : u16 cnt + cnt × (u32 | str16 | u8 | u32 | u8)
     * roundAnalytics : u16 cnt + cnt × (i16 chessIdentifier | u8 count) + u8 coinCost
     * effectStatus : u16 cnt + cnt × (u32 instId | u8 instType | str16 tag | u16 cnt | cnt×u8)
     * battleSpecialEffects : u16 cnt + cnt × (str16 effectId | u32 effectParam)
     * playerSkillStatus : str16 skillId | u8 isActive | u8 cost | u8 usedCount | u8 limitedCount
     *                     | u8 availableRound | u32 unlockCurValue | u32 unlockTarValue   [串后 13B]
     * </pre>
     *
     * <p>本服没有棋盘/商店业务状态 → 商店 goods 写空（宽度仍在代码里体现）；盟约图案由
     * {@code playerSkillStatus.skillId = Op300.bandEffectId(bandId)}（aceffect_band_*）下发；
     * bonds 写 26 条全 inactive（与官服「26 条恒存在」的形状一致）。
     * charChess/equip/trap/positions **恒空**（不合成部署；见 {@link #writeDeploymentBody}）。
     */
    static void writePrepBlock(ByteBuf p, AutoChessBattleContext.Player pl, int uidIndex,
                               int round, String modeId) {
        int hp = pl == null || pl.hp <= 0 ? 0 : pl.hp;
        p.writeByte(uidIndex);
        p.writeShort(hp);                                   // hp i16
        p.writeByte(round);
        int shopLv = pl == null ? 1 : Math.max(1, Math.min(6, pl.shopLv));
        // store（单个对象，非 list）：10 + 5×goodsCnt；本服无商店业务状态 → goodsCnt=0
        p.writeByte(shopLv);                                // level
        p.writeByte(0);                                     // coin（UNKNOWN：金币轨迹未建模）
        p.writeByte(shopUpgradePrice(modeId, shopLv));      // upgradePrice
        p.writeByte(shopRefreshPrice());                    // refreshPrice
        p.writeByte(0);                                     // isSpecialGoods
        p.writeByte(0);                                     // freeRefreshCnt
        p.writeByte(0);                                     // specialRefresh
        p.writeShort(0);                                    // goodsCnt
        p.writeByte(1);                                     // refreshSeq（初始 1，与 306/354 同源）
        writeDeploymentBody(p, pl, uidIndex);               // 空 charChess/equip/trap/positions + bonds 26
        p.writeShort(0);                                    // selfChoice.options（空时无 id）
        p.writeByte(maxDeploymentCnt());                    // maxDeploymentCnt（表值 8）
        p.writeShort(0);                                    // effectEnemies（空）
        p.writeShort(0);                                    // roundAnalytics.chessGained（空）
        p.writeByte(0);                                     // roundAnalytics.coinCost
        p.writeShort(0);                                    // effectStatus（空）
        p.writeShort(0);                                    // battleSpecialEffects（空）
        // playerSkillStatus：盟约图标 = band 的 effectId（aceffect_band_*）
        String eff = pl == null ? "" : Op300.bandEffectId(pl.bandId);
        AutoChessProtocol.writeStr(p, eff == null ? "" : eff);
        p.writeByte(1);                                     // isActive
        p.writeByte(0);                                     // cost
        p.writeByte(0);                                     // usedCount
        p.writeByte(0);                                     // limitedCount
        p.writeByte(0);                                     // availableRound
        p.writeInt(1);                                      // unlockCurValue
        p.writeInt(1);                                      // unlockTarValue
    }

    /**
     * 兼容旧 6 参签名：{@code withDeployment} 已废弃（task-32 起不再合成部署），
     * 行为与 5 参 {@link #writePrepBlock(ByteBuf, AutoChessBattleContext.Player, int, int, String)} 完全一致。
     */
    static void writePrepBlock(ByteBuf p, AutoChessBattleContext.Player pl, int uidIndex,
                               int round, String modeId, boolean withDeployment) {
        writePrepBlock(p, pl, uidIndex, round, modeId);
    }

    /** bonds：bondIdentifier 1..N（N = bondInfoDict 26 条）全 inactive；7B/条 */
    static void writeBonds(ByteBuf p) {
        int n = bondCount();
        p.writeShort(n);
        for (int id = 1; id <= n; id++) {
            p.writeByte(0);     // isActive
            p.writeShort(0);    // stackPersistCnt i16
            p.writeShort(0);    // stackTmpCnt i16
            p.writeByte(id);    // bondIdentifier
            p.writeByte(0);     // charCnt
        }
    }

    // ── 部署块（f7 的 Prep 块 / f10 / f11 共用；task-32 起**不合成部署**） ──────────────

    /**
     * 写部署块体（charChess / equipChess / trapChess / positions / bonds，**不含 uidIndex**）：
     * f7 的 Prep 块与 f10/f11 的 PlayerDeploymentInfo 共用（同一玩家同构同值）。
     *
     * <p><b>task-32 去掉合成部署</b>：旧实现给每名玩家硬塞 2 个 charChess + 2 个 positions
     * （instId 2011/2012…、position x=5,y=6/7），导致「第 2 回合起地图上凭空出现 2 个干员」的假象，
     * 用户明确不要。现在 charChess / equipChess / trapChess / positions **全部写空**：
     * <pre>
     * charChess: u16 0
     * equipChess / trapChess: u16 0
     * positions: u16 0
     * bonds: 26 × 7B（保留，与官服「26 条恒存在」一致）
     * </pre>
     * 空列表线格式合法；真实棋盘由后续商店/摆位协议（371/335/327…）驱动。
     */
    static void writeDeploymentBody(ByteBuf p, AutoChessBattleContext.Player pl, int uidIndex) {
        p.writeShort(0);                                    // charChess（空：不合成部署）
        p.writeShort(0);                                    // equipChess（空）
        p.writeShort(0);                                    // trapChess（空）
        p.writeShort(0);                                    // positions（空；元素 10B）
        writeBonds(p);                                      // bonds 26 条保留
    }

    /** PlayerDeploymentInfo：uidIndex u8 + {@link #writeDeploymentBody}（f10/f11 用） */
    static void writeDeployment(ByteBuf p, AutoChessBattleContext.Player pl, int uidIndex) {
        p.writeByte(uidIndex);
        writeDeploymentBody(p, pl, uidIndex);
    }

    /**
     * 全局敌人效果表（§_S_effect 41 帧统计）：效果随回合累积、同回合各阶段集合一致；
     * effectParam 是实例 id（跨帧恒定、随首次出现回合单调递增）。
     * 每项 = {首次生效回合, effectId, effectParam}；按 addRound ≤ round 输出。
     */
    static final Object[][] GLOBAL_EFFECTS = {
            {1, "aceffect_enemy_4", 113},
            {2, "aceffect_enemy_7", 138},
            {4, "aceffect_enemy_7", 198},
            {5, "aceffect_enemy_2", 234},
            {6, "aceffect_enemy_2", 329},
            {7, "aceffect_enemy_12", 403},
            {8, "aceffect_enemy_14", 509},
            {9, "aceffect_enemy_13", 615},
            {10, "aceffect_enemy_2", 680},
            {11, "aceffect_enemy_13", 735},
            {12, "aceffect_enemy_13", 799},
            {13, "aceffect_enemy_20", 972},
    };

    /** 写字段 14 globalBattleEffects：u16 count + count × (str16 effectId | u32 effectParam) */
    static void writeGlobalBattleEffects(ByteBuf p, int round) {
        int cnt = 0;
        for (Object[] e : GLOBAL_EFFECTS) {
            if (((Number) e[0]).intValue() <= round) {
                cnt++;
            }
        }
        p.writeShort(cnt);
        for (Object[] e : GLOBAL_EFFECTS) {
            if (((Number) e[0]).intValue() <= round) {
                AutoChessProtocol.writeStr(p, String.valueOf(e[1]));
                p.writeInt(((Number) e[2]).intValue());
            }
        }
    }

    // ── V3_1 活动表读取（SP 选项 / 商店价 / 部署上限 / 盟约条数；只读、缓存） ──────

    /** V3_1 活动节点缓存（回放数据对应 V3_1 时代，§34.194；缺失时取版本最大） */
    private static volatile com.alibaba.fastjson.JSONObject ACT_NODE;

    static com.alibaba.fastjson.JSONObject actNode() {
        com.alibaba.fastjson.JSONObject n = ACT_NODE;
        if (n != null) {
            return n;
        }
        synchronized (AutoChessBattleServer.class) {
            if (ACT_NODE != null) {
                return ACT_NODE;
            }
            com.alibaba.fastjson.JSONObject out = new com.alibaba.fastjson.JSONObject(true);
            try {
                java.nio.file.Path path = java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data/excel/activity_table.json");
                com.alibaba.fastjson.JSONObject root = com.alibaba.fastjson.JSON.parseObject(
                        new String(java.nio.file.Files.readAllBytes(path),
                                java.nio.charset.StandardCharsets.UTF_8));
                com.alibaba.fastjson.JSONObject act = root == null ? null : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                if (act != null) {
                    com.alibaba.fastjson.JSONObject v = act.getJSONObject("V3_1");
                    if (v == null) {
                        String best = null;
                        for (String k : act.keySet()) {
                            if (best == null || k.compareTo(best) > 0) {
                                best = k;
                            }
                        }
                        v = best == null ? null : act.getJSONObject(best);
                    }
                    if (v != null) {
                        out = v;
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 读取 activity_table V3_1 失败: " + e);
            }
            ACT_NODE = out;
            return out;
        }
    }

    /** 商店升级价：shopLevelDataDict[mode][lv].initialUpgradePrice（缺省 0） */
    static int shopUpgradePrice(String modeId, int shopLv) {
        try {
            com.alibaba.fastjson.JSONObject m = actNode().getJSONObject("shopLevelDataDict");
            m = m == null ? null : m.getJSONObject(modeId);
            com.alibaba.fastjson.JSONObject lv = m == null ? null : m.getJSONObject(String.valueOf(shopLv));
            if (lv != null && lv.get("initialUpgradePrice") != null) {
                return Math.max(0, Math.min(255, lv.getIntValue("initialUpgradePrice")));
            }
        } catch (Exception ignore) {
        }
        return 0;
    }

    /** 商店刷新价：constData.shopRefreshPrice（缺省 1） */
    static int shopRefreshPrice() {
        try {
            com.alibaba.fastjson.JSONObject c = actNode().getJSONObject("constData");
            if (c != null && c.get("shopRefreshPrice") != null) {
                return Math.max(0, Math.min(255, c.getIntValue("shopRefreshPrice")));
            }
        } catch (Exception ignore) {
        }
        return 1;
    }

    /** 部署上限：constData.maxBattleChessCnt（缺省 8） */
    static int maxDeploymentCnt() {
        try {
            com.alibaba.fastjson.JSONObject c = actNode().getJSONObject("constData");
            if (c != null && c.get("maxBattleChessCnt") != null) {
                return Math.max(1, Math.min(255, c.getIntValue("maxBattleChessCnt")));
            }
        } catch (Exception ignore) {
        }
        return 8;
    }

    /** 盟约条数：bondInfoDict 的条数（26；缺省 26） */
    static int bondCount() {
        try {
            com.alibaba.fastjson.JSONObject b = actNode().getJSONObject("bondInfoDict");
            if (b != null && b.size() > 0) {
                return Math.min(255, b.size());
            }
        } catch (Exception ignore) {
        }
        return 26;
    }

    /**
     * 本局下发的 op300：**只从零合成**，不读任何回放文件。
     *
     * <p>自检不过时返回 null，由调用方兜底到 {@code buildAllState}（也是合成数据）。
     */
    static byte[] op300For(AutoChessBattleContext.Ctx bc, String self) {
        try {
            String mode = AutoChessBattleContext.normMode(bc == null ? null : bc.modeId);
            String stage = bc == null || bc.stageId == null ? "act3autochess_m01" : bc.stageId;
            String boss1 = bc == null || bc.bossId == null || bc.bossId.isEmpty()
                    ? "boss_11" : bc.bossId;
            // 官方 op300 是「按接收者自视角」生成的（obUidIndex / runtimePlayers.connectState 跟着 self 走）：
            // self 在 players 里的下标 + 1；找不到就退回 1（与旧行为一致）
            int selfIdx = 1;
            if (bc != null && bc.players != null && self != null) {
                for (int i = 0; i < bc.players.size(); i++) {
                    AutoChessBattleContext.Player pl = bc.players.get(i);
                    if (pl != null && self.equals(pl.uidStr)) {
                        selfIdx = i + 1;
                        break;
                    }
                }
            }
            byte[] out = Op300.synth(bc, mode, stage, boss1, "boss_10", selfIdx);
            if (Op300.synthSelfCheck(out)) {
                ArknightsApplication.LOGGER.info("[autochess][battle] 合成 op300 人数="
                        + (bc == null || bc.players == null ? 0 : bc.players.size())
                        + " 长度=" + out.length + "B self=" + self);
                return out;
            }
            ArknightsApplication.LOGGER.warn("[autochess][battle] 合成 op300 自检失败，改用 buildAllState");
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 合成 op300 异常: " + e);
        }
        return null;
    }

    /** 是否自动推波次：server.autochess.autoWave（默认 false） */
    static boolean autoWave() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            if (ac == null) {
                return true;                 // 没配置也要推：回放删了之后没有别的驱动源
            }
            // 显式写 false 才关；缺省（null）= 开
            Object v = ac.get("autoWave");
            if (v == null) {
                return true;
            }
            return ac.getBooleanValue("autoWave");
        } catch (Exception e) {
            return true;
        }
    }

    /** 每场对局当前回合：teamId → round */
    static final Map<String, Integer> ROUNDS = new ConcurrentHashMap<>();

    /**
     * 官服 310 的**单玩家** 16 字节帧（实测逐帧对照）：
     *
     * <pre>
     * 00 01 01 00 01 01 00 17 03 00 00 00 00 00 00 00
     *          ↑uidIndex      ↑hp(u16)  ↑state
     * </pre>
     *
     * 官方开局是「每个玩家一帧」（4 人 = 4 帧），不是一帧里塞 N 个块。
     */
    static ByteBuf build310One(int uidIndex, int hp, int state) {
        ByteBuf p = Unpooled.buffer(16);
        p.writeByte(0);            // 0
        p.writeByte(1);            // 1
        p.writeByte(uidIndex);     // 2 uidIndex
        p.writeByte(0);            // 3
        p.writeByte(1);            // 4
        p.writeByte(1);            // 5
        p.writeShort(hp);          // 6..7 hp
        p.writeByte(state);        // 8 state
        for (int i = 9; i < 16; i++) {
            p.writeByte(0);
        }
        return p;
    }

    /** 推一帧 310（棋盘状态）。受 autoWave 控制，与 302 同开关。state 缺省 3（旧行为）。 */
    static void pushBoardStatus(ChannelHandlerContext ctx, String teamId, AutoChessBattleContext.Ctx bc) {
        pushBoardStatus(ctx, teamId, bc, 3);
    }

    /**
     * 推 310（每玩家一帧 16B）+ 紧跟一帧 366 小 ack（{@code 0x0012}，参数=uidIndex）。
     *
     * <p>046 回放：366 的 0x0012（36 帧）与 0x0002（18 帧）都紧跟在 310 之后；这里对每帧 310
     * 补一条 0x0012（玩家状态类广播）。state：SP/准备=2，战斗/协战/Boss/结算=4。
     */
    static void pushBoardStatus(ChannelHandlerContext ctx, String teamId, AutoChessBattleContext.Ctx bc,
                                int state) {
        if (!autoWave()) {
            return;
        }
        try {
            java.util.List<AutoChessBattleContext.Player> ps =
                    bc == null || bc.players == null ? java.util.List.of() : bc.players;
            // 官服：每个玩家一帧 16 字节
            for (int i = 0; i < ps.size(); i++) {
                AutoChessBattleContext.Player pl = ps.get(i);
                int hp = pl == null || pl.hp <= 0 ? 25 : pl.hp;
                broadcast(teamId, ctx, AutoChessProtocol.BOARD_STATUS,
                        build310One(i + 1, hp, state));
                // 366 小 ack：玩家状态类（0x0012，int 参数 = uidIndex）
                broadcast(teamId, ctx, BROADCAST_ACK,
                        AutoChessBattleFrames.build366(i + 1, 0x0012, i + 1));
            }
            if (ps.isEmpty()) {
                broadcast(teamId, ctx, AutoChessProtocol.BOARD_STATUS, build310One(1, 25, state));
                broadcast(teamId, ctx, BROADCAST_ACK,
                        AutoChessBattleFrames.build366(1, 0x0012, 1));
            }
            ArknightsApplication.LOGGER.info("[autochess][battle] 推 310 × " + Math.max(1, ps.size())
                    + "（每玩家一帧 16B，state=" + state + "）+ 366 ack × " + Math.max(1, ps.size()));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 推 310 失败: {}", e.toString());
        }
    }

    /** uid 在 ctx.players 里的 uidIndex（1..n；找不到默认 1） */
    static int selfIndexOf(AutoChessBattleContext.Ctx bc, String uid) {
        if (bc != null && bc.players != null && uid != null) {
            for (int i = 0; i < bc.players.size(); i++) {
                AutoChessBattleContext.Player pl = bc.players.get(i);
                if (pl != null && uid.equals(pl.uidStr)) {
                    return Math.min(4, i + 1);
                }
            }
        }
        return 1;
    }

    /** 只发给某个 uid 对应连接的帧（306 是「自视角」Prep 块，不能群发给所有人） */
    static void sendToUid(String teamId, String uid, int op, ByteBuf payload) {
        if (uid == null || payload == null) {
            if (payload != null) {
                payload.release();
            }
            return;
        }
        io.netty.channel.group.ChannelGroup g = teamId == null ? null : BATTLES.get(teamId);
        if (g == null || g.isEmpty()) {
            payload.release();
            return;
        }
        byte[] raw = new byte[payload.readableBytes()];
        payload.getBytes(payload.readerIndex(), raw);
        payload.release();
        for (io.netty.channel.Channel ch : g) {
            if (ch.isActive() && uid.equals(CHANNEL_UID.get(ch))) {
                ByteBuf p = Unpooled.buffer(raw.length);
                p.writeBytes(raw);
                ch.writeAndFlush(new Object[]{op, p});
            }
        }
    }

    /**
     * 读 server.autochess.&lt;key&gt; 的逗号分隔回合列表（如 "3,6,9"），空/缺失返回空集。
     *
     * <p>依据：两局实测 kind 2 / kind 5 出现回合不同（A: kind2={3,9}、kind5 缺 2,3,7,10,11；
     * B: kind2={6,9}、kind5 缺 10,14），说明它们**按局内事件触发**，不能写成固定回合。
     * 因此默认都不发（只发稳定的 kind 3/4 与第 14 回合的 6/7），需要时在配置里指定。
     */
    static java.util.Set<Integer> roundsOf(String key) {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            String v = ac == null ? null : ac.getString(key);
            if (v == null || v.trim().isEmpty()) {
                return java.util.Set.of();
            }
            java.util.Set<Integer> out = new java.util.TreeSet<>();
            for (String one : v.split(",")) {
                try {
                    out.add(Integer.parseInt(one.trim()));
                } catch (NumberFormatException ignored) {
                    // 忽略非法项
                }
            }
            return out;
        } catch (Exception e) {
            return java.util.Set.of();
        }
    }

    /**
     * 强制插 kind 2 的回合：server.autochess.kind2Rounds（**可选覆盖**，默认空）。
     *
     * <p>正常驱动不靠它：kind 2 = {@code autochessWave.isSpPrepare} 回合（normal {6,9}、funny {3,9}）
     * 或 {@link KindState#pendingKind2}（商店升级/刷新事件）。这个配置只用于强制指定/对照实验。
     */
    static java.util.Set<Integer> kind2Rounds() {
        return roundsOf("kind2Rounds");
    }

    /**
     * 强制插 kind 5 的回合：server.autochess.kind5Rounds（**可选覆盖**，默认空）。
     *
     * <p>正常驱动是事件式的（战斗结算事件 → {@link KindState#pendingKind5}）；这个配置只用于强制指定。
     */
    static java.util.Set<Integer> kind5Rounds() {
        return roundsOf("kind5Rounds");
    }

    /**
     * 离线/兼容入口：没有队伍上下文时用「配置里显式指定的 kind2/kind5 回合」，默认视为
     * 结算事件已到达 → 普通回合 [3,4,5]、最终回合 [3,6,7]。
     *
     * <p>运行时应调用 {@link #kindsFor(int, boolean, boolean, boolean, boolean)}（纯函数、可单测）
     * 或 {@link #kindsOfTeam(String, int, AutoChessBattleContext.Ctx)}（读队伍状态）。
     */
    static int[] kindsOf(int round) {
        java.util.Set<Integer> k5 = kind5Rounds();
        boolean settle = k5.isEmpty() || k5.contains(round);
        List<Integer> out = kindsFor(round, kind2Rounds().contains(round), false, settle, round >= 14);
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) {
            r[i] = out.get(i);
        }
        return r;
    }

    /**
     * 阶段之间的间隔（毫秒）：server.autochess.stepDelayMs，默认 8000。
     *
     * <p>task-32 起**不再**用它决定 kind3→kind4（旧实现固定 8s 强推 kind4，准备阶段被跳过）；
     * 现在只用于 kind2（SP/商店升级）→ kind3 的错开（给 332 选人确认留时间，实际取 2.5~4s）。
     */
    static long stepDelayMs() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            if (ac != null && ac.get("stepDelayMs") != null) {
                return Math.max(500L, ac.getLongValue("stepDelayMs"));
            }
        } catch (Exception ignore) {
        }
        return 8000L;
    }

    // ═════════════════════════════════════════════════════════════════════════
    // 回合节奏（task-32）：准备等 315 ready / normalPhaseTime 超时 → kind4；
    // 战斗等 313 战斗结果 / 兜底超时 → kind5（SP 不推 5 → 直接下一回合）；376 只在结算后推进。
    // ═════════════════════════════════════════════════════════════════════════

    /** 读 server.autochess 节点；缺省返回 null（只读，不创建） */
    private static JSONObject autochessConfig() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            return server == null ? null : server.getJSONObject("autochess");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 准备阶段时长（秒）：
     * <ol>
     *   <li>{@code server.autochess.normalPhaseTime} 显式覆盖（测试/调参用）；</li>
     *   <li>activity_table 的 {@code turnInfoDataDict[mode][round].normalPhaseTime}：实测 V3_1 数据在
     *       根节点 {@code autoChessData} 下（任务描述的 {@code activity.AUTOCHESS.act3autochess.V3_1}
     *       路径也兼容）；</li>
     *   <li>查不到 → 65s。</li>
     * </ol>
     * 实测 multi normal/funny：r1-3=65, r4-5=95, r6=100, r7-8=105, r9-12=125, r13=150, r14-15=195。
     */
    static int normalPhaseSeconds(String modeId, int round) {
        try {
            JSONObject ac = autochessConfig();
            if (ac != null && ac.get("normalPhaseTime") != null) {
                return Math.max(1, ac.getIntValue("normalPhaseTime"));
            }
        } catch (Exception ignore) {
        }
        try {
            String mode = AutoChessBattleContext.normMode(modeId);
            JSONObject t = turnInfoDataDict();
            JSONObject m = t == null ? null : t.getJSONObject(mode);
            JSONObject r = m == null ? null : m.getJSONObject(String.valueOf(round));
            if (r != null && r.get("normalPhaseTime") != null) {
                return Math.max(1, r.getIntValue("normalPhaseTime"));
            }
        } catch (Exception ignore) {
        }
        return 65;
    }

    /** 战斗结果兜底超时（毫秒）：server.autochess.battleFallbackMs，默认 30000（防 313 丢失卡死） */
    static long battleFallbackMs() {
        try {
            JSONObject ac = autochessConfig();
            if (ac != null && ac.get("battleFallbackMs") != null) {
                return Math.max(500L, ac.getLongValue("battleFallbackMs"));
            }
        } catch (Exception ignore) {
        }
        return 30000L;
    }

    /**
     * Boss 战（kind6 → kind7）兜底超时（毫秒）：server.autochess.bossBattleFallbackMs，默认 90000。
     * 官服 r14 Boss 战约 72s（348 tick 717 帧 / 10Hz），比普通回合长得多；若客户端不发 313/378，
     * 用独立兜底避免 30s 就把 Boss 战提前结算。
     */
    static long bossBattleFallbackMs() {
        try {
            JSONObject ac = autochessConfig();
            if (ac != null && ac.get("bossBattleFallbackMs") != null) {
                return Math.max(500L, ac.getLongValue("bossBattleFallbackMs"));
            }
        } catch (Exception ignore) {
        }
        return 90000L;
    }

    /** kind5/kind7 之后等待 376 的兜底推进（毫秒）：server.autochess.advanceFallbackMs，默认 20000（防 376 丢失卡死） */
    static long advanceFallbackMs() {
        try {
            JSONObject ac = autochessConfig();
            if (ac != null && ac.get("advanceFallbackMs") != null) {
                return Math.max(500L, ac.getLongValue("advanceFallbackMs"));
            }
        } catch (Exception ignore) {
        }
        return 20000L;
    }

    /** 首回合等全员 AUTH 的宽限（毫秒）：server.autochess.authStartGraceMs，默认 3000 */
    static long authStartGraceMs() {
        try {
            JSONObject ac = autochessConfig();
            if (ac != null && ac.get("authStartGraceMs") != null) {
                return Math.max(0L, ac.getLongValue("authStartGraceMs"));
            }
        } catch (Exception ignore) {
        }
        return 3000L;
    }

    /** turnInfoDataDict 缓存（activity_table.json；mode → round → {normalPhaseTime,...}） */
    private static volatile JSONObject TURN_INFO;

    static JSONObject turnInfoDataDict() {
        JSONObject cached = TURN_INFO;
        if (cached != null) {
            return cached;
        }
        synchronized (AutoChessBattleServer.class) {
            if (TURN_INFO != null) {
                return TURN_INFO;
            }
            JSONObject out = new JSONObject(true);
            try {
                Path path = Paths.get(System.getProperty("user.dir"), "data", "excel", "activity_table.json");
                JSONObject root = com.alibaba.fastjson.JSON.parseObject(
                        new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
                // 1) 任务给的路径：activity.AUTOCHESS.act3autochess.V3_1.turnInfoDataDict
                JSONObject act = root == null ? null : root.getJSONObject("activity");
                act = act == null ? null : act.getJSONObject("AUTOCHESS");
                act = act == null ? null : act.getJSONObject("act3autochess");
                JSONObject v = act == null ? null : act.getJSONObject("V3_1");
                JSONObject t = v == null ? null : v.getJSONObject("turnInfoDataDict");
                // 2) 实测 V3_1 数据在根节点 autoChessData 下
                if (t == null) {
                    JSONObject acd = root == null ? null : root.getJSONObject("autoChessData");
                    t = acd == null ? null : acd.getJSONObject("turnInfoDataDict");
                }
                if (t != null && !t.isEmpty()) {
                    out = t;
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 读取 turnInfoDataDict 失败: " + e);
            }
            TURN_INFO = out;
            return out;
        }
    }

    /** 取消定时器（null 安全） */
    static void cancelFuture(ScheduledFuture<?> f) {
        if (f != null) {
            f.cancel(false);
        }
    }

    /** 队内玩家数 */
    static int teamSize(AutoChessBattleContext.Ctx bc) {
        return bc == null || bc.players == null ? 0 : bc.players.size();
    }

    /** 队里是否还有活跃连接（定时器回调用：触发者断线也能继续推进；无人则不再推） */
    static boolean anyActive(String teamId) {
        if (teamId == null) {
            return false;
        }
        io.netty.channel.group.ChannelGroup g = BATTLES.get(teamId);
        if (g == null || g.isEmpty()) {
            return false;
        }
        for (io.netty.channel.Channel ch : g) {
            if (ch.isActive()) {
                return true;
            }
        }
        return false;
    }

    /** 按 uid 字符串解析本局上下文（失败/缺失返回 null） */
    static AutoChessBattleContext.Ctx resolveCtx(String uid) {
        if (uid == null) {
            return null;
        }
        try {
            return AutoChessBattleContext.resolve(Long.parseLong(uid));
        } catch (Exception ignore) {
            return null;
        }
    }

    /** 已 ready 的队内玩家数（只数 bc.players 里的 uid，同一玩家重复 315 只算 1 个） */
    static int readyCount(KindState st, AutoChessBattleContext.Ctx bc) {
        if (st == null || bc == null || bc.players == null) {
            return 0;
        }
        int c = 0;
        for (AutoChessBattleContext.Player pl : bc.players) {
            if (pl != null && pl.uidStr != null && st.readyUids.contains(pl.uidStr)) {
                c++;
            }
        }
        return c;
    }

    /** 阶段名（日志用） */
    static String phaseName(int phase) {
        switch (phase) {
            case PHASE_PREP:
                return "准备阶段";
            case PHASE_BATTLE:
                return "战斗阶段";
            case PHASE_SETTLED:
                return "已结算等待推进";
            case PHASE_ADVANCING:
                return "推进下一回合中";
            case PHASE_END:
                return "对局结束";
            default:
                return "空闲";
        }
    }

    /** 阶段 → 310/302 玩家块 state（准备=2，战斗/协战/结算=4；未知回退 3） */
    static int phaseState(int phase) {
        if (phase == PHASE_PREP) {
            return 2;
        }
        if (phase == PHASE_BATTLE || phase == PHASE_SETTLED || phase == PHASE_ADVANCING) {
            return 4;
        }
        return 3;
    }

    /**
     * c2s 313 首字节 = 回合号（046 实测：01/02/03…0d；r2=4 条漏怪、r3=1 条…）；不足 1B 返回 -1。
     */
    static int battleReportRound(ByteBuf body) {
        if (body == null || body.readableBytes() < 1) {
            return -1;
        }
        int r = body.getUnsignedByte(body.readerIndex());
        return (r >= 1 && r <= 99) ? r : -1;
    }

    /**
     * c2s 313 偏移 5 的**漏怪条数**（escapedCount，u8；与官服 state5 escapedEnemies 条数逐回合吻合：
     * r1=5, r2=4, r3=1, r4=2, r5=13, r7=19, r8=1, r11=6, r12=15, r13=12）。不足 6B 返回 -1（按 0 处理）。
     * 该数量决定是否推 kind5（&gt;0 才推）以及 f10 escapedEnemies 写多少条。
     */
    static int battleReportCount(ByteBuf body) {
        if (body == null || body.readableBytes() < 6) {
            return -1;
        }
        return body.getUnsignedByte(body.readerIndex() + 5);
    }

    /** payload 是否含 ASCII 子串（日志用：313 是否含 enemy_ 字符串；不消费 readerIndex） */
    static boolean containsAscii(ByteBuf body, String needle) {
        if (body == null || needle == null || needle.isEmpty()) {
            return false;
        }
        int len = body.readableBytes();
        byte[] b = new byte[len];
        body.getBytes(body.readerIndex(), b);
        byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + n.length <= b.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (b[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * AUTH 后的首回合启动（task-32 **AUTH 只推一次首回合**）：
     * <ul>
     *   <li>记录本队已 AUTH 的玩家；**全员 AUTH 后只启动一次**（kind3 只广播一次 → 每个玩家各收 1 帧，
     *       不再出现「两个玩家各自 AUTH 各推一遍 r1 kind3/kind4」的重复帧）；</li>
     *   <li>队友迟迟未 AUTH（掉线/慢加载）→ {@code authStartGraceMs}（默认 3s）后兜底启动，避免永远不进准备；</li>
     *   <li>回合已在跑（晚到/重连）→ 不重推首回合。</li>
     * </ul>
     */
    static void onAuthPacing(ChannelHandlerContext ctx, String teamId, String uid,
                             AutoChessBattleContext.Ctx bc) {
        KindState st = kindState(teamId);
        int n = teamSize(bc);
        boolean allAuthed;
        synchronized (st) {
            if (uid != null) {
                st.authedUids.add(uid);
            }
            allAuthed = n > 0;
            if (allAuthed && bc != null && bc.players != null) {
                for (AutoChessBattleContext.Player pl : bc.players) {
                    if (pl == null || pl.uidStr == null || !st.authedUids.contains(pl.uidStr)) {
                        allAuthed = false;
                        break;
                    }
                }
            }
            if (!allAuthed && st.startTimer == null && ROUNDS.get(teamId) == null) {
                long grace = authStartGraceMs();
                st.startTimer = ctx.executor().schedule(() -> {
                    if (!anyActive(teamId)) {
                        return;
                    }
                    startFirstRound(ctx, teamId, uid, bc, "AUTH 宽限 " + grace + "ms 到期（未全员 AUTH）");
                }, grace, TimeUnit.MILLISECONDS);
            }
        }
        if (ROUNDS.get(teamId) != null) {
            ArknightsApplication.LOGGER.info("[autochess][battle] AUTH 晚到/重连 uid={}：回合 {} 已在运行（phase={}），"
                    + "不重推首回合 kind3/kind4（team={}）", uid, ROUNDS.getOrDefault(teamId, 1),
                    st.phase, teamId);
            return;
        }
        if (allAuthed) {
            startFirstRound(ctx, teamId, uid, bc, "全员已 AUTH（" + st.authedUids.size() + "/" + n + "）");
        } else {
            ArknightsApplication.LOGGER.info("[autochess][battle] AUTH 记录 uid={}（已 AUTH {}/{}），"
                    + "等其余玩家 AUTH 后只推一次首回合（team={}）", uid, st.authedUids.size(), n, teamId);
        }
    }

    /** 只启动一次首回合（per-team guard：ROUNDS.putIfAbsent 返回 null 才推） */
    static void startFirstRound(ChannelHandlerContext ctx, String teamId, String uid,
                                AutoChessBattleContext.Ctx bc, String reason) {
        KindState st = kindState(teamId);
        synchronized (st) {
            cancelFuture(st.startTimer);
            st.startTimer = null;
            if (ROUNDS.putIfAbsent(teamId, 1) != null) {
                return;                       // 已被其它线程/玩家启动 → 不重推
            }
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 首回合启动（{}）uid={} team={} mode={} 人数={} → "
                + "只推一次 r1 kind3", reason, uid, teamId,
                AutoChessBattleContext.normMode(bc == null ? null : bc.modeId), teamSize(bc));
        pushRound(ctx, teamId, uid, bc, 1);
    }

    /**
     * 推一整回合（**只推准备阶段**）：先发 kind2（SP/商店升级，可选）与 kind3（进攻波次），
     * 然后等待准备完成：c2s 315 全队 ready（{@link #onReadyUp}）或 normalPhaseTime 秒超时
     * （{@link #armPrepWait}）→ {@link #startBattle} 推 kind4（普通）/kind6（Boss）。
     * 战斗结束后由 c2s 313 / 兜底计时 → {@link #onBattleReported} 推 kind5（普通）/kind7（Boss）
     * 或直接准备下一回合（SP）。
     *
     * <p>不再用固定 stepDelayMs 强推 kind4（旧实现 8s 后无论是否 ready 都进战斗，准备阶段被跳过）。
     */
    static void pushRound(ChannelHandlerContext ctx, String teamId, String uid,
                          AutoChessBattleContext.Ctx bc, int round) {
        KindState st = kindState(teamId);
        ROUNDS.put(teamId, round);
        cancelPacingTimers(st);
        synchronized (st) {
            st.lastRound = round;
            st.phase = PHASE_IDLE;
            st.phaseRound = round;
            st.readyUids.clear();
            st.kind5SentRound = -1;
            st.kind4SentRound = -1;
        }
        List<Integer> kinds = kindsOfTeam(teamId, round, bc);
        boolean has2 = kinds.contains(2);
        boolean has3 = kinds.contains(3);
        synchronized (st) {
            st.forcedKind5 = kind5Rounds().contains(round) || kinds.contains(5);
        }
        long gap = has2 && has3 ? Math.max(2500L, Math.min(stepDelayMs(), 4000L)) : 0L;
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 准备开始 kinds={} gap={}ms team={}", round, kinds, gap, teamId);
        if (has2) {
            pushStep(ctx, teamId, uid, bc, round, 2);
        }
        if (has3 && gap > 0L) {
            ctx.executor().schedule(() -> {
                if (!anyActive(teamId)) {
                    return;
                }
                synchronized (st) {
                    if (st.phase != PHASE_IDLE || st.phaseRound != round) {
                        return;
                    }
                }
                pushStep(ctx, teamId, uid, bc, round, 3);
                armPrepWait(ctx, teamId, uid, bc, round);
            }, gap, TimeUnit.MILLISECONDS);
        } else if (has3) {
            pushStep(ctx, teamId, uid, bc, round, 3);
            armPrepWait(ctx, teamId, uid, bc, round);
        }
    }

    /**
     * 准备阶段等待：kind3 发出后挂 normalPhaseTime 秒超时（兜底）；期间收到 c2s 315 → {@link #onReadyUp}，
     * 全队 ready 立刻 {@link #startBattle}（提前结束等待并取消本定时器）。
     */
    static void armPrepWait(ChannelHandlerContext ctx, String teamId, String uid,
                            AutoChessBattleContext.Ctx bc, int round) {
        KindState st = kindState(teamId);
        String mode = AutoChessBattleContext.normMode(bc == null ? null : bc.modeId);
        int secs = normalPhaseSeconds(mode, round);
        synchronized (st) {
            cancelFuture(st.prepTimer);
            st.phase = PHASE_PREP;
            st.phaseRound = round;
            st.pendingEscapedCount = 0;      // 新回合准备开始：清掉上一回合的漏怪数
            st.prepTimer = ctx.executor().schedule(() -> {
                if (!anyActive(teamId)) {
                    return;
                }
                synchronized (st) {
                    if (st.phase != PHASE_PREP || st.phaseRound != round) {
                        return;
                    }
                }
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 准备超时（{}s，ready {}/{}）→ 推 kind4",
                        round, secs, readyCount(st, bc), teamSize(bc));
                startBattle(ctx, teamId, uid, bc, round, "准备超时 " + secs + "s");
            }, secs * 1000L, TimeUnit.MILLISECONDS);
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 进入准备阶段：等 c2s 315 全队 ready（当前 {}/{}）"
                + " 或 {}s 超时（team={}）", round, readyCount(st, bc), teamSize(bc), secs, teamId);
    }

    /**
     * 准备完成（全队 315 ready 或 normalPhaseTime 超时）→ 推 kind4（普通回合）/ kind6（Boss 回合），
     * 并挂战斗兜底计时（等 c2s 313 战斗结果上报）。
     */
    static void startBattle(ChannelHandlerContext ctx, String teamId, String uid,
                            AutoChessBattleContext.Ctx bc, int round, String reason) {
        KindState st = kindState(teamId);
        String mode = AutoChessBattleContext.normMode(bc == null ? null : bc.modeId);
        boolean boss = isBossRound(mode, round) || round >= 14;
        synchronized (st) {
            if (st.phase != PHASE_PREP || st.phaseRound != round) {
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 准备完成信号（{}）到达但当前 phase={}，忽略",
                        round, reason, st.phase);
                return;
            }
            cancelFuture(st.prepTimer);
            st.prepTimer = null;
            st.phase = PHASE_BATTLE;
            st.phaseRound = round;
        }
        int battleKind = boss ? 6 : 4;
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 准备完成（{}，ready {}/{}）→ 推 kind{}（{}，team={}）",
                round, reason, readyCount(st, bc), teamSize(bc), battleKind,
                boss ? "BOSS_BATTLE" : "BATTLE", teamId);
        pushStep(ctx, teamId, uid, bc, round, battleKind);
        armBattleWait(ctx, teamId, uid, bc, round, battleKind);
    }

    /** 战斗阶段等待：等 c2s 313（战斗结果上报）或兜底计时（普通 round 30s / Boss 90s）→ {@link #onBattleReported} */
    static void armBattleWait(ChannelHandlerContext ctx, String teamId, String uid,
                              AutoChessBattleContext.Ctx bc, int round, int battleKind) {
        KindState st = kindState(teamId);
        long ms = battleKind == 6 ? bossBattleFallbackMs() : battleFallbackMs();
        synchronized (st) {
            cancelFuture(st.battleTimer);
            st.battleTimer = ctx.executor().schedule(() -> {
                if (!anyActive(teamId)) {
                    return;
                }
                synchronized (st) {
                    if (st.phase != PHASE_BATTLE || st.phaseRound != round) {
                        return;
                    }
                }
                // 超时兜底（没收到 313）→ escapedCount=0：不推 kind5，直接下一回合（Boss 仍推 kind7）
                onBattleReported(ctx, teamId, uid, bc, round, 0, "战斗兜底超时 " + ms + "ms（未收到 313）");
            }, ms, TimeUnit.MILLISECONDS);
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 进入战斗阶段（kind{}）：等 c2s 313 战斗结果上报"
                + " 或 {}ms 兜底（team={}）", round, battleKind, ms, teamId);
    }

    /**
     * c2s 315（PreparationReadyUp，空包）：记录该玩家 ready；**全队 ready** → 立即 {@link #startBattle} 推 kind4。
     * 不在准备阶段（战斗/结算中）到达的 315 只记日志、忽略（不会提前推进或重复发 kind4）。
     */
    static void onReadyUp(ChannelHandlerContext ctx, String teamId, String uid,
                          AutoChessBattleContext.Ctx bc, int round, int bodyLen) {
        KindState st = kindState(teamId);
        boolean inPrep;
        boolean allReady;
        int ready;
        int n = teamSize(bc);
        synchronized (st) {
            inPrep = st.phase == PHASE_PREP && st.phaseRound == round;
            if (inPrep && uid != null) {
                st.readyUids.add(uid);
            }
            ready = readyCount(st, bc);
            allReady = inPrep && n > 0 && ready >= n;
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 收到 315 ready uid={} len={}：回合 {} ready {}/{}"
                + "（phase={}，team={}）", uid, bodyLen, round, ready, n, phaseName(st.phase), teamId);
        if (!inPrep) {
            ArknightsApplication.LOGGER.info("[autochess][battle] 315 到达时不在准备阶段（phase={} phaseRound={}），忽略",
                    phaseName(st.phase), st.phaseRound);
            return;
        }
        if (allReady) {
            startBattle(ctx, teamId, uid, bc, round, "全队 ready(" + n + "/" + n + ")");
        }
    }

    /**
     * 战斗结果上报（c2s 313 / 378 结算请求 / 战斗兜底超时）：
     * <ul>
     *   <li><b>escapedCount &gt; 0</b>（313 的 {@code body[5]} = 漏怪数）：普通非 SP 回合推 kind5
     *       （HELP_BATTLE），数量存进 {@link KindState#pendingEscapedCount} 供 f10 escapedEnemies 写条数；
     *       → {@link #PHASE_SETTLED}，等 376 / 兜底推进；</li>
     *   <li><b>escapedCount == 0</b>（没漏怪）：**不推 kind5**（官服没有 escaped=0 的 state5；省掉
     *       "Empty help battle data" 空分支），像 SP 回合一样直接准备下一回合 kind3；</li>
     *   <li>SP 回合（r6/r9）：**不推 kind5**（即使 escapedCount&gt;0；SP 回合没有联防），直接下一回合；</li>
     *   <li>Boss 回合：推 kind7（SETTLE）→ 等 376 / 兜底推进（escapedCount 不参与）；</li>
     *   <li>超时兜底（无 313）按 escapedCount=0 处理；378（无漏怪数）也按 0 处理；</li>
     *   <li>不在战斗阶段（准备中/已结算/对局结束）到达的信号：忽略，不提前推进。</li>
     * </ul>
     *
     * @param escapedCount 漏怪数（313 {@code body[5]}；无 313 / 378 / 超时兜底 = 0）
     */
    static void onBattleReported(ChannelHandlerContext ctx, String teamId, String uid,
                                 AutoChessBattleContext.Ctx bc, int round, int escapedCount, String source) {
        KindState st = kindState(teamId);
        String mode = AutoChessBattleContext.normMode(bc == null ? null : bc.modeId);
        boolean spRound = isSpPrepareRound(mode, round) || kind2Rounds().contains(round);
        boolean bossRound = isBossRound(mode, round) || round >= 14;
        int esc = Math.max(0, escapedCount);
        boolean want5;
        synchronized (st) {
            want5 = !bossRound && esc > 0 && (st.forcedKind5 || (!spRound && helpBattle()));
            if (st.phase != PHASE_BATTLE || st.phaseRound != round) {
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 战斗结果信号（{}，escapedCount={}）到达但当前 phase={}"
                        + "（phaseRound={}），忽略（不提前推 kind5/下一回合）", round, source, esc, phaseName(st.phase), st.phaseRound);
                return;
            }
            cancelFuture(st.battleTimer);
            st.battleTimer = null;
            if (bossRound) {
                st.phase = PHASE_SETTLED;
                st.phaseRound = round;
                st.pendingEscapedCount = 0;
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 战斗结果上报（{}，Boss 回合，escapedCount={}）→ 推 kind7（SETTLE）",
                        round, source, esc);
                pushStep(ctx, teamId, uid, bc, round, 7);
                armAdvanceFallback(ctx, teamId, uid, bc, round);
                return;
            }
            if (want5) {
                st.phase = PHASE_SETTLED;
                st.phaseRound = round;
                st.kind5SentRound = round;
                st.pendingEscapedCount = esc;
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 战斗结果上报（{}）escapedCount={} → 推 kind5"
                        + "（HELP_BATTLE，escapedEnemies={} 条，帮助者=队友；team={}）", round, source, esc, esc, teamId);
                pushStep(ctx, teamId, uid, bc, round, 5);
                armAdvanceFallback(ctx, teamId, uid, bc, round);
                return;
            }
            // escapedCount==0（没漏怪）/ SP 回合 / helpBattle=false → 不推 kind5，直接准备下一回合 kind3
            st.phase = PHASE_ADVANCING;
            st.phaseRound = round;
            st.pendingEscapedCount = 0;
            cancelFuture(st.advanceTimer);
            st.advanceTimer = null;
            String why = esc == 0 ? "无漏怪（escapedCount=0）" : (spRound ? "SP 回合" : "helpBattle=false");
            ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 战斗结果上报（{}）escapedCount={} → {}，不推 kind5，直接准备下一回合",
                    round, source, esc, why);
        }
        String why = esc == 0 ? "无漏怪（escapedCount=0）不推 kind5"
                : (spRound ? "SP 回合不推 kind5" : "helpBattle=false");
        finishAdvance(ctx, teamId, uid, bc, round, why);
    }

    /**
     * 推进到下一回合准备（round+1）：只在当前回合**已结算**（{@link #PHASE_SETTLED}，即 kind5/kind7 已发）
     * 时生效；准备/战斗中调用直接忽略（不提前推进）。SP 回合的直接推进走 {@link #onBattleReported} → finishAdvance。
     */
    static void advanceToNextRound(ChannelHandlerContext ctx, String teamId, String uid,
                                   AutoChessBattleContext.Ctx bc, int round, String reason) {
        KindState st = kindState(teamId);
        synchronized (st) {
            if (st.phase != PHASE_SETTLED) {
                ArknightsApplication.LOGGER.info("[autochess][battle] 忽略推进回合 {}（{}）：当前 phase={}（准备/战斗中不得提前推进）",
                        round, reason, phaseName(st.phase));
                return;
            }
            st.phase = PHASE_ADVANCING;
            cancelFuture(st.advanceTimer);
            st.advanceTimer = null;
        }
        finishAdvance(ctx, teamId, uid, bc, round, reason);
    }

    /** phase 已置 ADVANCING 后：切到下一回合准备（round+1）；超出本模式回合数 → 对局结束 */
    static void finishAdvance(ChannelHandlerContext ctx, String teamId, String uid,
                              AutoChessBattleContext.Ctx bc, int round, String reason) {
        KindState st = kindState(teamId);
        int next = round + 1;
        int total = Op300.roundCountOf(AutoChessBattleContext.normMode(bc == null ? null : bc.modeId));
        synchronized (st) {
            if (next > total) {
                st.phase = PHASE_END;
                st.phaseRound = round;
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 结束（{}），已达本模式回合数 {} → 对局结束（team={}）",
                        round, reason, total, teamId);
                return;
            }
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} → 回合 {}（{}；team={}）",
                round, next, reason, teamId);
        pushRound(ctx, teamId, uid, bc, next);
    }

    /** kind5/kind7 之后等待 c2s 376 推进下一回合；超时（advanceFallbackMs）兜底推进，防 376 丢失卡死 */
    static void armAdvanceFallback(ChannelHandlerContext ctx, String teamId, String uid,
                                   AutoChessBattleContext.Ctx bc, int round) {
        KindState st = kindState(teamId);
        long ms = advanceFallbackMs();
        synchronized (st) {
            cancelFuture(st.advanceTimer);
            st.advanceTimer = ctx.executor().schedule(() -> {
                if (!anyActive(teamId)) {
                    return;
                }
                synchronized (st) {
                    if (st.phase != PHASE_SETTLED || st.phaseRound != round) {
                        return;
                    }
                    cancelFuture(st.advanceTimer);
                    st.advanceTimer = null;
                }
                ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 等待 c2s 376 超时（{}ms）→ 兜底推进下一回合",
                        round, ms);
                advanceToNextRound(ctx, teamId, uid, bc, round, "等待 376 超时兜底");
            }, ms, TimeUnit.MILLISECONDS);
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 {} 已结算（kind5/7 已发）：等 c2s 376 推进下一回合，"
                + "{}ms 兜底（team={}）", round, ms, teamId);
    }

    /**
     * 旧的事件入口（保留兼容）：378 结算请求 → 视为战斗结果上报；与 313 走同一状态机，
     * 只在战斗阶段生效（准备/已结算/对局结束忽略，不提前推进）。
     * 378 是空包、没有漏怪数 → escapedCount=0（不推 kind5；Boss 仍推 kind7）。
     */
    static void onBattleSettled(ChannelHandlerContext ctx, String teamId, String uid,
                                AutoChessBattleContext.Ctx bc, int round) {
        onBattleReported(ctx, teamId, uid, bc, round, 0, "onBattleSettled/378");
    }

    /** 全量同步（307 语义）：重发 300（当前对局全量状态）+ 310 棋盘状态；不推进回合 */
    static void syncAllState(ChannelHandlerContext ctx, String teamId, String uid,
                             AutoChessBattleContext.Ctx bc) {
        byte[] op300 = op300For(bc, uid);
        if (op300 != null) {
            ByteBuf p300 = Unpooled.buffer(op300.length);
            p300.writeBytes(op300);
            send(ctx, AutoChessProtocol.ALL_STATE, p300);
        }
        int state = phaseState(kindState(teamId).phase);
        pushBoardStatus(ctx, teamId, bc, state);
    }

    // ── 348 每 tick 增量流（官方只在 Boss 战 kind 6 → kind 7 之间发：717 帧 / 10Hz） ──

    /** 最小合法 348（ACBattleStepDn）：u32 seq | u32 duration(100) | u16 nActions(0) = 10B */
    static ByteBuf build348Tick(int seq) {
        return AutoChessBattleFrames.build348(seq);
    }

    /** 开 348 tick 流（Boss 战开始，kind=6 时调用）；每 100ms 广播一帧 seq 严格 +1 */
    static void startTick(ChannelHandlerContext ctx, String teamId) {
        if (teamId == null) {
            return;
        }
        stopTick(teamId);
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger(0);
        TICK_SEQ.put(teamId, seq);
        java.util.concurrent.ScheduledFuture<?> f = ctx.executor().scheduleAtFixedRate(() -> {
            try {
                // stopTick 已摘掉 TICK_SEQ → 到点但已被取消的 tick 直接忽略（避免 kind 7 之后多一帧）
                if (!TICK_SEQ.containsKey(teamId) || !ctx.channel().isActive()) {
                    if (!ctx.channel().isActive()) {
                        stopTick(teamId);
                    }
                    return;
                }
                int s = seq.getAndIncrement();
                broadcast(teamId, ctx, AutoChessProtocol.CHAR_STATUS, build348Tick(s));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 348 tick 异常: {}", e.toString());
                stopTick(teamId);
            }
        }, 0L, TICK_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        TICK_TASKS.put(teamId, f);
        ArknightsApplication.LOGGER.info("[autochess][battle] 348 tick 流启动（100ms/tick）team=" + teamId);
    }

    /** 停 348 tick 流（Boss 战结束 kind=7 / 队伍清理） */
    static void stopTick(String teamId) {
        if (teamId == null) {
            return;
        }
        java.util.concurrent.ScheduledFuture<?> f = TICK_TASKS.remove(teamId);
        if (f != null) {
            f.cancel(false);
        }
        TICK_SEQ.remove(teamId);
        ArknightsApplication.LOGGER.info("[autochess][battle] 348 tick 流停止 team={} future={}",
                teamId, f != null ? "已取消" : "无");
    }

    /** 推一帧 302（kind=3 准备/进攻波次），round 取当前值 */
    static void pushWave(ChannelHandlerContext ctx, String teamId, String uid,
                         AutoChessBattleContext.Ctx bc, int round) {
        pushStep(ctx, teamId, uid, bc, round, 3);
    }

    /** 推指定 kind 的一帧 302（kind=3/6/7 带 enemyKey；kind=2 走 SP 生成） */
    static void pushStep(ChannelHandlerContext ctx, String teamId, String uid,
                         AutoChessBattleContext.Ctx bc, int round, int kind) {
        int selfIndex = 1;
        java.util.List<AutoChessBattleContext.Player> players =
                bc == null ? new java.util.ArrayList<>() : bc.players;
        for (int i = 0; i < players.size(); i++) {
            if (players.get(i) != null && uid != null && uid.equals(players.get(i).uidStr)) {
                selfIndex = i + 1;
                break;
            }
        }
        String modeId = AutoChessBattleContext.normMode(bc == null ? null : bc.modeId);
        java.util.Map<String, Object> wave = waveOf(modeId, round);
        String enemyKey = null;
        if (wave != null && wave.get("levelId") != null) {
            String levelId = String.valueOf(wave.get("levelId"));
            int slash = levelId.lastIndexOf('/');
            enemyKey = slash >= 0 ? levelId.substring(slash + 1) : levelId;
        }
        boolean needEnemy = (kind == 3 || kind == 6 || kind == 7);
        // kind 7 = SETTLE：在推 302 之前先停 348 tick（Boss 战结束，tick 不落在 kind 7 之后）
        if (kind == 7) {
            stopTick(teamId);
        }
        // kind=3 之前先发 366 0x0010（7B 无参；回放 4 帧里都紧挨 302 kind=3 之前，语义疑「准备/开战广播」）
        if (kind == 3 && teamId != null) {
            broadcast(teamId, ctx, BROADCAST_ACK, AutoChessBattleFrames.build366(1, 0x0010));
        }
        // kind=5：f10 escapedEnemies 条数 = 本回合 313 上报的漏怪数（存于 team 状态；>0 才推 kind5）
        int escapedCount = (kind == 5) ? kindState(teamId).pendingEscapedCount : 0;
        ByteBuf p = build302Full(selfIndex, kind, round, players, needEnemy ? enemyKey : null, modeId,
                bossIdOf(bc == null ? null : bc.bossId), escapedCount);
        broadcast(teamId, ctx, AutoChessProtocol.STEP, p);
        ArknightsApplication.LOGGER.info("[autochess][battle] 推送 302 round={} kind={} self={} enemy={} escaped={} team={}",
                round, kind, selfIndex, needEnemy ? enemyKey : null, escapedCount, teamId);
        KindState st = kindState(teamId);
        if (kind == 4 || kind == 6) {
            synchronized (st) {
                st.kind4SentRound = round;
            }
        }
        // 302 之后紧跟一帧 310（官服 302:310 ≈ 39:182，约 1:4.7）+ 366 0x0012 ack
        int state = (kind == 2 || kind == 3) ? 2 : 4;
        pushBoardStatus(ctx, teamId, bc, state);
        // 306 = 自视角 Prep 快照：阶段变化时下发（每个玩家只收自己那一份）
        pushSelfPreps(ctx, teamId, bc, round, modeId);
        // 366 0x0002 = 商店升级广播（int 参数 = 新商店等级）
        pushShopUpgradeAcks(ctx, teamId, bc);
        // kind 2 = SP_PREPARE：按 playersQueue 顺序补 332 选人确认（choice=0，与 302 的 SP 块一致）
        if (kind == 2) {
            pushSpChoices(ctx, teamId, bc, round);
        }
        // kind 6 = BOSS_BATTLE：开 348 tick 流（回放 717 帧全在 6→7 之间）；kind 7 的停 tick 已在前面做
        if (kind == 6) {
            startTick(ctx, teamId);
        }
    }

    /**
     * 306（自视角 Prep 快照 ACBattlePreparationStatusDn）：每个玩家只收自己那一份。
     *
     * <p>046 回放里 56 帧 306 全是 uidIndex=1（捕获端就是 uidIndex=1）→ 只发本人，不能群发；
     * 这里按 {@code CHANNEL_UID} 定位每个玩家自己的连接。Prep 模型用 AutoChessBattleFrames.prepFor
     * 的默认值（与 302 的 Prep 块同源：hp/shopLv/band effectId/26 条 inactive bonds/空列表）。
     */
    static void pushSelfPreps(ChannelHandlerContext ctx, String teamId, AutoChessBattleContext.Ctx bc,
                              int round, String modeId) {
        if (bc == null || bc.players == null || teamId == null) {
            return;
        }
        int n = Math.min(4, bc.players.size());
        int maxDep = maxDeploymentCnt();
        for (int i = 0; i < n; i++) {
            AutoChessBattleContext.Player pl = bc.players.get(i);
            if (pl == null || pl.uidStr == null) {
                continue;
            }
            try {
                ByteBuf p = AutoChessBattleFrames.build306(bc, i + 1, round, 0, maxDep);
                sendToUid(teamId, pl.uidStr, PREP_STATUS, p);
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 推 306 失败 uidIndex={}: {}",
                        i + 1, e.toString());
            }
        }
    }

    /** 366 0x0002 = 商店升级广播（int 参数 = 新商店等级）；玩家 shopLv 上升时每级一条 */
    static void pushShopUpgradeAcks(ChannelHandlerContext ctx, String teamId, AutoChessBattleContext.Ctx bc) {
        if (teamId == null || bc == null || bc.players == null) {
            return;
        }
        KindState st = kindState(teamId);
        int n = Math.min(4, bc.players.size());
        for (int i = 0; i < n; i++) {
            AutoChessBattleContext.Player pl = bc.players.get(i);
            int lv = pl == null ? 1 : Math.max(1, pl.shopLv);
            if (st.shopLvNotified[i + 1] == 0) {
                st.shopLvNotified[i + 1] = lv;   // 首次只记基线，不广播
                continue;
            }
            while (st.shopLvNotified[i + 1] < lv) {
                st.shopLvNotified[i + 1]++;
                broadcast(teamId, ctx, BROADCAST_ACK,
                        AutoChessBattleFrames.build366(i + 1, 0x0002, st.shopLvNotified[i + 1]));
                ArknightsApplication.LOGGER.info("[autochess][battle] 推 366 商店升级 uidIndex={} → lv{}",
                        i + 1, st.shopLvNotified[i + 1]);
            }
        }
    }

    /**
     * 332 = SP_PREPARE 选人确认（AutoChessBattleSceneSpPreparationPickDn）：
     * {@code u8 uidIndex | u8 choice | u64 finTs | u8 currQueueIndex}（11B）。
     * 按 302 里 specialPreparation.playersQueue 的同一顺序（{@code ((round+k)%n)+1}）逐个发，
     * currQueueIndex = 1..n；choice 默认 0（与 302 的 playersQueue choice=0 一致）。
     */
    static void pushSpChoices(ChannelHandlerContext ctx, String teamId, AutoChessBattleContext.Ctx bc, int round) {
        if (bc == null || bc.players == null || teamId == null) {
            return;
        }
        int n = Math.min(4, bc.players.size());
        if (n <= 0) {
            return;
        }
        String mode = AutoChessBattleContext.normMode(bc.modeId);
        long finTs = System.currentTimeMillis() / 1000L + spPhaseSeconds(mode);
        final int choice = 0;
        for (int k = 0; k < n; k++) {
            final int uidIndex = ((round + k) % n) + 1;
            final int queueIdx = k + 1;
            long delay = 800L + k * 400L;
            ctx.executor().schedule(() -> {
                if (!ctx.channel().isActive()) {
                    return;
                }
                broadcast(teamId, ctx, SP_CHOICE,
                        AutoChessBattleFrames.build332(uidIndex, choice, queueIdx, finTs));
                ArknightsApplication.LOGGER.info(
                        "[autochess][battle] 推 332 SP 选人 uidIndex={} choice={} queue={} round={}",
                        uidIndex, choice, queueIdx, round);
            }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    /** 读 server.autochess.tail302Hex（十六进制），作为 302 的尾部原样字节；空表示不用 */
    static byte[] tail302Of() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            String hex = ac == null ? null : ac.getString("tail302Hex");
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

    /**
     * 是否启用旧的「官方尾部原样注入」：server.autochess.tail302Inject，默认 **false**。
     *
     * <p>{@code tail302Hex} 里存的是 r1/phase3 那一条固定尾部（1164B），按状态生成后不再默认注入；
     * 只有显式打开这个开关才用（对照实验）。
     */
    static boolean tail302Inject() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            return ac != null && ac.getBooleanValue("tail302Inject");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 302 是否写「富尾部」（第 5..14 字段）。server.autochess.rich302，默认 **true**。
     *
     * <p>默认按 §34.193–§34.195 生成完整尾部；显式写 false 才退回旧的「只写一个 u16 0」。
     */
    static boolean rich302() {
        try {
            JSONObject server = ArknightsApplication.serverConfig == null ? null
                    : ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            if (ac == null) {
                return true;
            }
            Object v = ac.get("rich302");
            return v == null || ac.getBooleanValue("rich302");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 该模式该回合的全部波次行。优先查 autochessWave 表；库未就绪/为空时退回
     * activity_table 的 {@code battleDataDict[mode][round]}（同一份数据源，字段 levelId/bossId/isSpPrepare）。
     */
    static List<Map<String, Object>> wavesOf(String modeId, int round) {
        try {
            List<Map<String, Object>> rows =
                    com.hypergryph.arknights.core.dao.autochessWaveDao.listByRound(modeId, round);
            if (rows != null && !rows.isEmpty()) {
                return rows;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.debug("[autochess][battle] autochessWave 不可用（{}），退回 activity_table",
                    e.toString());
        }
        return wavesFromTable(modeId, round);
    }

    /** 从 activity_table V3_1 的 battleDataDict[mode][round] 读波次（离线/DB 未就绪时的兜底） */
    static List<Map<String, Object>> wavesFromTable(String modeId, int round) {
        try {
            com.alibaba.fastjson.JSONObject bd = actNode().getJSONObject("battleDataDict");
            com.alibaba.fastjson.JSONObject m = bd == null ? null : bd.getJSONObject(modeId);
            com.alibaba.fastjson.JSONArray arr = m == null ? null : m.getJSONArray(String.valueOf(round));
            if (arr == null || arr.isEmpty()) {
                return List.of();
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) {
                com.alibaba.fastjson.JSONObject o = arr.getJSONObject(i);
                if (o != null) {
                    out.add(new java.util.LinkedHashMap<>(o));
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 该模式该回合的战场配置（来自 autochessWave 表；查不到返回 null） */
    static java.util.Map<String, Object> waveOf(String modeId, int round) {
        List<Map<String, Object>> rows = wavesOf(modeId, round);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 是否 SP_PREPARE（机变/特殊准备）回合：直接读 {@code autochessWave.isSpPrepare}。
     * 实测：normal {6,9}、funny {3,9} —— 与 046 回放 / 005 抓包两局 302 kind 2 完全吻合。
     */
    public static boolean isSpPrepareRound(String modeId, int round) {
        for (Map<String, Object> row : wavesOf(modeId, round)) {
            Object v = row == null ? null : row.get("isSpPrepare");
            if (v instanceof Boolean ? (Boolean) v : (v instanceof Number && ((Number) v).intValue() != 0)) {
                return true;
            }
        }
        return false;
    }

    /** 是否最终 Boss 回合：波次表里带非空 bossId（第 14 回合起；查不到表时由 round>=14 兜底） */
    public static boolean isBossRound(String modeId, int round) {
        for (Map<String, Object> row : wavesOf(modeId, round)) {
            Object b = row == null ? null : row.get("bossId");
            if (b != null) {
                String s = String.valueOf(b).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s) && !"0".equals(s)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * op=6 SERVER_TIME：14 字节 {@code u32 0 | u32 秒级时间戳 | u32 0 | u16 0}。
     *
     * <p>抓包实测值 {@code 00000000 6afc325e 00000000 0000}；官方在 AUTH 之后、
     * op300 之前发这一帧，我们之前漏了。
     */
    static ByteBuf buildServerTime() {
        ByteBuf p = Unpooled.buffer(14);
        p.writeInt(0);
        p.writeInt((int) (System.currentTimeMillis() / 1000L));
        p.writeInt(0);
        p.writeShort(0);
        return p;
    }

    /** 最小可用 300：1 名玩家、空编队；回放文件缺失时的兜底 */
    static ByteBuf buildAllState(String uid, String mode, String stage, String boss, int stageSeed) {
        ByteBuf p = Unpooled.buffer(256);
        AutoChessProtocol.writeStr(p, mode);
        AutoChessProtocol.writeStr(p, stage);
        AutoChessProtocol.writeStr(p, boss);
        AutoChessProtocol.writeStr(p, "");
        // stageSeed：客户端据此决定抽哪张地图，必须是 createBattle 时生成的那个种子
        // （原来写的是当前时间戳，会导致每次进入地图都不一样/与实际对局不符）
        p.writeInt(stageSeed != 0 ? stageSeed : (int) (System.currentTimeMillis() / 1000L));
        p.writeByte(1);
        p.writeShort(0);
        p.writeShort(1);
        AutoChessProtocol.writeStr(p, uid);
        p.writeByte(1);
        p.writeShort(0);
        AutoChessProtocol.writeStr(p, "band_dance");
        AutoChessProtocol.writeStr(p, "player");
        AutoChessProtocol.writeStr(p, "0000");
        AutoChessProtocol.writeStr(p, "ICON");
        AutoChessProtocol.writeStr(p, "avatar_def_10");
        AutoChessProtocol.writeStr(p, "char_002_amiya");
        AutoChessProtocol.writeStr(p, "char_002_amiya#1");
        p.writeByte(0);
        p.writeInt(1);
        AutoChessProtocol.writeStr(p, "nc_rhodes_default");
        p.writeInt(0);
        AutoChessProtocol.writeStr(p, "ac_n_initial");
        p.writeShort(0);
        return p;
    }

    /** 录制回放：把抓包里的整局 s2c 帧按节奏重放（[op][len][payload] 连续存放） */

    class Handler extends SimpleChannelInboundHandler<ByteBuf> {

        private String uid;
        private String teamId;

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, ByteBuf in) {
            if (in.readableBytes() < 4) {
                return;
            }
            int op = in.readInt();
            ByteBuf body = in.readSlice(in.readableBytes());
            try {
                switch (op) {
                    case AutoChessProtocol.HB_C2S -> {
                        ByteBuf p = Unpooled.buffer(body.readableBytes());
                        p.writeBytes(body);
                        send(ctx, AutoChessProtocol.HB_S2C, p);
                    }
                    case AutoChessProtocol.AUTH -> {
                        uid = AutoChessProtocol.readStr(body);
                        AutoChessBattleContext.Ctx bc = null;
                        try {
                            bc = AutoChessBattleContext.resolve(Long.parseLong(uid));
                        } catch (Exception ignore) {
                        }
                        int want = bc == null ? 0 : bc.players.size();
                        teamId = bc == null ? null : bc.teamId;
                        join(teamId, ctx);
                        if (uid != null) {
                            CHANNEL_UID.put(ctx.channel(), uid);
                        }
                        ArknightsApplication.LOGGER.info("[autochess][battle] auth uid=" + uid
                                + " bodyLen=" + body.readableBytes()
                                + " 上下文=" + (bc == null ? "无" : ("team=" + bc.teamId
                                + " mode=" + bc.modeId + " 人数=" + want)));
                        // 官方顺序：AUTH → SERVER_TIME(6) → ALL_STATE(300)
                        send(ctx, AutoChessProtocol.SERVER_TIME, buildServerTime());
                        byte[] op300 = op300For(bc, uid);
                        if (op300 != null) {
                            ByteBuf p300 = Unpooled.buffer(op300.length);
                            p300.writeBytes(op300);
                            send(ctx, AutoChessProtocol.ALL_STATE, p300);
                        } else {
                            send(ctx, AutoChessProtocol.ALL_STATE, buildAllState(uid,
                                    AutoChessBattleContext.normMode(bc == null ? null : bc.modeId),
                                    bc == null ? "act3autochess_m01" : bc.stageId,
                                    bc == null ? "boss_1" : bc.bossId,
                                    bc == null ? 0 : bc.stageSeed));
                        }
                        // 300 之后首回合只推一次（task-32）：全员 AUTH 后启动；第二个玩家 AUTH 不再重推 kind3/kind4
                        if (autoWave() && teamId != null) {
                            onAuthPacing(ctx, teamId, uid, bc);
                        }
                    }
                    case 307 -> {                                 // 307：请求全量同步（1 字节 00/01）
                        // 官服抓包：c2s 307 → s2c 300(16031B) + 310
                        AutoChessBattleContext.Ctx bc3 = resolveCtx(uid);
                        ArknightsApplication.LOGGER.info("[autochess][battle] 307 全量同步请求 uid="
                                + uid + " team=" + teamId);
                        syncAllState(ctx, teamId, uid, bc3);
                    }
                    case AutoChessProtocol.ROUND_NEXT -> {       // 376：客户端回合推进（7B）
                        // task-32：只在当前回合已结算（kind5/kind7 已发）时推进；准备/战斗中不得提前推进 → 只做同步
                        KindState st376 = kindState(teamId);
                        AutoChessBattleContext.Ctx bc2 = resolveCtx(uid);
                        int cur = ROUNDS.getOrDefault(teamId, 1);
                        int next = ROUNDS.getOrDefault(teamId, 1) + 1;
                        boolean canAdvance;
                        synchronized (st376) {
                            canAdvance = st376.phase == PHASE_SETTLED && st376.phaseRound == cur;
                            if (canAdvance) {
                                st376.phase = PHASE_ADVANCING;
                                cancelFuture(st376.advanceTimer);
                                st376.advanceTimer = null;
                            }
                        }
                        if (!canAdvance) {
                            ArknightsApplication.LOGGER.info("[autochess][battle] 收到 376 回合推进但当前仍在回合 {} 的{}"
                                    + "（phase={}，phaseRound={}）→ 不得提前推进，只做全量同步(300+310) uid={} team={}",
                                    cur, phaseName(st376.phase), st376.phase, st376.phaseRound, uid, teamId);
                            syncAllState(ctx, teamId, uid, bc2);
                        } else {
                            ArknightsApplication.LOGGER.info("[autochess][battle] 收到 376 回合推进 → round {} → {} uid={} team={}",
                                    cur, next, uid, teamId);
                            finishAdvance(ctx, teamId, uid, bc2, cur, "c2s 376 回合推进");
                        }
                    }
                    case BATTLE_REPORT -> {                      // 313：c2s 战斗结果上报（漏怪清单；body[0]=round，body[5]=escapedCount）
                        int reportRound = battleReportRound(body);
                        int reportCnt = battleReportCount(body);
                        int escapedCount = Math.max(0, reportCnt);   // 不足 6B / -1 → 视为没漏怪
                        int cur = ROUNDS.getOrDefault(teamId, 1);
                        boolean hasEnemy = containsAscii(body, "enemy_");
                        ArknightsApplication.LOGGER.info("[autochess][battle] 收到 313 战斗结果上报 uid={} len={} round={}"
                                + " escapedCount={} 含enemy_={} 当前round={} team={}",
                                uid, body.readableBytes(), reportRound, escapedCount, hasEnemy, cur, teamId);
                        if (teamId == null) {
                            break;
                        }
                        AutoChessBattleContext.Ctx bcR = resolveCtx(uid);
                        if (reportRound > 0 && reportRound != cur) {
                            ArknightsApplication.LOGGER.info("[autochess][battle] 313 上报回合 {} 与当前回合 {} 不一致 → 忽略",
                                    reportRound, cur);
                            break;
                        }
                        // 313 只在战斗阶段生效（准备/已结算忽略，不提前推 kind5/下一回合）；escapedCount 决定是否推 kind5
                        onBattleReported(ctx, teamId, uid, bcR, cur, escapedCount, "c2s 313 战斗结果上报");
                    }
                    case PREP_READY -> {                         // 315：c2s PreparationReadyUp（空包 0B）
                        int cur = ROUNDS.getOrDefault(teamId, 1);
                        AutoChessBattleContext.Ctx bcReady = resolveCtx(uid);
                        onReadyUp(ctx, teamId, uid, bcReady, cur, body.readableBytes());
                    }
                    // 唯一的三对「请求→应答」：327→328 走位、319→320 确认、378→379 结算
                    case AutoChessProtocol.CHANGE_POS -> {          // 327 → 328
                        // 327 = [u16 type][u8 n][n×10B 实体条目]；328 = [u16 0x0001][u8 n][同样的条目]
                        if (body.readableBytes() < 3) {
                            ArknightsApplication.LOGGER.warn("[autochess][battle] 327 太短 len="
                                    + body.readableBytes());
                            return;
                        }
                        body.readUnsignedShort();                    // 327 的 type，丢弃
                        int n = body.readUnsignedByte();
                        int entries = body.readableBytes();
                        ByteBuf p = Unpooled.buffer(3 + entries);
                        p.writeShort(1);                             // 328 头部固定 0x0001
                        p.writeByte(n);
                        p.writeBytes(body);
                        broadcast(teamId, ctx, AutoChessProtocol.BROADCAST, p);
                        ArknightsApplication.LOGGER.info("[autochess][battle] 327→328 n=" + n
                                + " 条目字节=" + entries + " uid=" + uid + " team=" + teamId);
                        // 走位变更后补一帧 310，让客户端刷新棋盘
                        pushBoardStatus(ctx, teamId, AutoChessBattleContext.byTeam(teamId));
                    }
                    case 319 -> {                                   // 319 → 320
                        ByteBuf p = Unpooled.buffer(body.readableBytes() + 1);
                        p.writeByte(1);                             // 320 头部固定 0x01
                        p.writeBytes(body);
                        send(ctx, 320, p);
                        ArknightsApplication.LOGGER.info("[autochess][battle] 319→320 len="
                                + body.readableBytes() + " uid=" + uid);
                    }
                    case PREP_REQUEST -> {                          // 317 → 354（请求自己的 Prep 状态）
                        // c2s 317 = [u32 requestId][u16 mask]；s2c 354 = i32 requestId | u8 code | u16 1 | Prep
                        if (body.readableBytes() < 6) {
                            ArknightsApplication.LOGGER.warn("[autochess][battle] 317 太短 len="
                                    + body.readableBytes());
                            return;
                        }
                        int requestId = body.readInt();
                        int mask = body.readUnsignedShort();
                        AutoChessBattleContext.Ctx bc4 = null;
                        try {
                            bc4 = AutoChessBattleContext.resolve(Long.parseLong(uid));
                        } catch (Exception ignored) {
                        }
                        int self = selfIndexOf(bc4, uid);
                        int round = ROUNDS.getOrDefault(teamId, 1);
                        ByteBuf resp = AutoChessBattleFrames.build354(requestId, 0, bc4, self, round,
                                0, maxDeploymentCnt());
                        send(ctx, PREP_RESPONSE, resp);
                        ArknightsApplication.LOGGER.info("[autochess][battle] 317→354 requestId={} mask={} self={} round={} uid={}",
                                requestId, mask, self, round, uid);
                    }
                    case EMOTE_REQ -> {                             // 363 → 364（对局内表情/聊天广播）
                        // c2s 363 = [str16 emoteId][str16 textId]；s2c 364 = [str16 uid][str16 emoteId][str16 textId]
                        try {
                            String emoteId = AutoChessProtocol.readStr(body);
                            String textId = AutoChessProtocol.readStr(body);
                            broadcast(teamId, ctx, EMOTE_PUSH,
                                    AutoChessBattleFrames.build364(uid == null ? "" : uid, emoteId, textId));
                            ArknightsApplication.LOGGER.info("[autochess][battle] 363→364 uid={} emote={} text={}",
                                    uid, emoteId, textId);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][battle] 363 解析失败 len={}: {}",
                                    body.readableBytes(), e.toString());
                        }
                    }
                    case 378 -> {                                   // 378：结算请求（空包，无漏怪数→escapedCount=0；只在战斗阶段生效）
                        ArknightsApplication.LOGGER.info("[autochess][battle] 378 结算请求 uid=" + uid
                                + " team=" + teamId + "（escapedCount=0：普通轮不推 kind5；Boss 仍推 kind7）");
                        if (teamId != null) {
                            AutoChessBattleContext.Ctx bc5 = resolveCtx(uid);
                            int cur = ROUNDS.getOrDefault(teamId, 1);
                            onBattleSettled(ctx, teamId, uid, bc5, cur);
                        }
                    }
                    default -> {
                        StringBuilder hx = new StringBuilder();
                        int dumpN = Math.min(body.readableBytes(), 96);
                        for (int i = 0; i < dumpN; i++) {
                            hx.append(String.format("%02x", body.getByte(body.readerIndex() + i)));
                        }
                        ArknightsApplication.LOGGER.info("[autochess][battle] 未处理 op=" + op
                                + " len=" + body.readableBytes()
                                + " hex" + (body.readableBytes() > 96 ? "(96)" : "") + "=" + hx);
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[autochess][battle] op=" + op + " error: " + e);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ctx.close();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            CHANNEL_UID.remove(ctx.channel());
            super.channelInactive(ctx);
        }
    }
}
