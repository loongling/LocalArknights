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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
        int n = players == null ? 0 : Math.min(4, players.size());
        // enemyKey 目前不写进 302（roundEnemies 的结构还没解出来），保留形参供后续接入
        ByteBuf p = Unpooled.buffer(96 + n * 14);
        p.writeByte(selfIndex);
        p.writeByte(kind);
        p.writeByte(round);
        p.writeLong(System.currentTimeMillis() / 1000L);   // u64 大端时间戳
        p.writeShort(n);
        int phaseState = (kind == 3) ? 2 : 4;          // 准备=2，战斗/结算=4（实测 col6）
        for (int i = 0; i < n; i++) {
            writePlayerBlock(p, players.get(i), i + 1, phaseState);
        }
        // runtimePlayers 之后是 SceneStatus 剩下的 10 个字段：
        //   5 roundEnemies  6 specialPreparation  7 preparationStatus  8 bossRoundDetail
        //   9 selfBattleInfos 10 helpBattleInfo 11 bossBattleInfo
        //  12 lastBattleResult 13 settleBattleResult 14 globalBattleEffects
        // 其中「每人的盟约」在战斗里是由 SceneStatus 的 strategyDecisionBrief 下发的
        // （和房间 802 的第 9 字段同一个类），只写 op300 的 profile 不够 ——
        // 客户端拿不到 brief 就只显示名字、没有盟约图案。
        // 注意：SceneStatus 的第 9 字段是 **selfBattleInfos**（不是 strategyDecisionBrief，
        // 后者属于房间 802 的 AutoChessTeamStatus）。实测官服 302 尾部里，
        // 4 个玩家各有一个约 270 字节的块，块内含 `aceffect_band_<n>`（盟约效果 id），
        // 偏移 +288/+558/+827/+1097。这条块还没解开，先统一写空列表。
        byte[] injected = tail302Of();
        if (injected != null && injected.length > 0) {
            p.writeBytes(injected);          // 实验：直接接官方尾部字节
            ArknightsApplication.LOGGER.info("[autochess][battle] 302 使用注入尾部 "
                    + injected.length + "B（round=" + round + " kind=" + kind + "）");
            return p;
        }
        if (!rich302()) {
            p.writeShort(0);
            return p;
        }
        // 5. roundEnemies：u16 组数 + 每组 [u8 level | str16 enemyId | u8 idx | u8 cnt | u8 round]
        java.util.List<Object[]> enemies = Op300.roundEnemiesOf(round);
        if (enemies == null || enemies.isEmpty()) {
            p.writeShort(0);
        } else {
            p.writeShort(enemies.size());
            for (int i = 0; i < enemies.size(); i++) {
                Object[] e = enemies.get(i);
                p.writeByte(Math.min(9, 3 + round / 4));            // level
                AutoChessProtocol.writeStr(p, String.valueOf(e[0])); // enemyId
                p.writeByte(i);                                      // 组下标
                p.writeByte(Math.min(255, ((Number) e[1]).intValue())); // 数量
                p.writeByte(round);                                  // 回合
            }
        }
        // 6..14：客户端用 ReadNullable 读这些字段（1 字节「是否有值」），
        // 所以空值必须是 **1 个字节 0**，不能写 u16。
        for (int f = 6; f <= 14; f++) {
            p.writeByte(0);
        }
        return p;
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
            byte[] out = Op300.synth(bc, mode, stage, boss1, "boss_10");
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

    /** 推一帧 310（棋盘状态）。受 autoWave 控制，与 302 同开关。 */
    static void pushBoardStatus(ChannelHandlerContext ctx, String teamId, AutoChessBattleContext.Ctx bc) {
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
                        build310One(i + 1, hp, 3));
            }
            if (ps.isEmpty()) {
                broadcast(teamId, ctx, AutoChessProtocol.BOARD_STATUS, build310One(1, 25, 3));
            }
            ArknightsApplication.LOGGER.info("[autochess][battle] 推 310 × " + Math.max(1, ps.size())
                    + "（每玩家一帧 16B）");
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 推 310 失败: {}", e.toString());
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

    /** 出现「装备入池」(kind 2) 的回合：server.autochess.kind2Rounds，默认不发 */
    static java.util.Set<Integer> kind2Rounds() {
        return roundsOf("kind2Rounds");
    }

    /** 出现「机变」(kind 5) 的回合：server.autochess.kind5Rounds，默认不发 */
    static java.util.Set<Integer> kind5Rounds() {
        return roundsOf("kind5Rounds");
    }

    /**
     * 某一回合要推的 302 kind 序列（实测自官服抓包 39 帧，14 回合合计正好 39）。
     * 顺序即发送顺序。
     */
    static int[] kindsOf(int round) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (kind2Rounds().contains(round)) {
            out.add(2);                       // 装备入池在进攻之前
        }
        // 官服实测：每回合固定 3 帧 302，第二字节依次 3/4/5
        //   3 = 准备（发敌人组）4 = 战斗  5 = 结算
        // 之前只发 3/4，缺 5 → 客户端一直显示「正在等待当前阶段结束」
        out.add(3);
        out.add(4);
        out.add(5);
        if (round == 14) {
            out.add(6);                       // 最终领袖轮
            out.add(7);                       // Boss 轮
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) {
            r[i] = out.get(i);
        }
        return r;
    }

    /** 阶段之间的间隔（毫秒）：server.autochess.stepDelayMs，默认 8000 */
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

    /**
     * 推一整回合：按 kindsOf 的顺序**错开时间**逐帧发 302，每帧后跟一帧 310。
     *
     * <p>之前是 for 循环一次性发完，客户端在同一瞬间收到「进攻+休整」两帧，
     * 根本没有可操作的准备阶段 —— 表现就是「只能自动」。
     * 现在每帧间隔 {@link #stepDelayMs()}，玩家的商店/摆位操作才有窗口。
     */
    static void pushRound(ChannelHandlerContext ctx, String teamId, String uid,
                          AutoChessBattleContext.Ctx bc, int round) {
        int[] kinds = kindsOf(round);
        long gap = stepDelayMs();
        for (int i = 0; i < kinds.length; i++) {
            final int kind = kinds[i];
            long delay = i * gap;
            if (delay <= 0) {
                pushStep(ctx, teamId, uid, bc, round, kind);
                continue;
            }
            ctx.executor().schedule(() -> {
                if (!ctx.channel().isActive()) {
                    return;
                }
                pushStep(ctx, teamId, uid, bc, round, kind);
            }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        ArknightsApplication.LOGGER.info("[autochess][battle] 回合 " + round + " 共 " + kinds.length
                + " 个阶段，间隔 " + gap + "ms（team=" + teamId + "）");
    }

    /** 推一帧 302（kind=3 进攻波次），round 取当前值 */
    static void pushWave(ChannelHandlerContext ctx, String teamId, String uid,
                         AutoChessBattleContext.Ctx bc, int round) {
        pushStep(ctx, teamId, uid, bc, round, 3);
    }

    /** 推指定 kind 的一帧 302（kind=3/6/7 才带 enemyKey） */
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
        ByteBuf p = build302(selfIndex, kind, round, players, needEnemy ? enemyKey : null);
        broadcast(teamId, ctx, AutoChessProtocol.STEP, p);
        ArknightsApplication.LOGGER.info("[autochess][battle] 推送 302 round={} kind={} self={} enemy={} team={}",
                round, kind, selfIndex, needEnemy ? enemyKey : null, teamId);
        // 302 之后紧跟一帧 310（官服 302:310 ≈ 39:182，约 1:4.7）
        pushBoardStatus(ctx, teamId, bc);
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
     * 302 是否写「富尾部」（第 5..14 字段）。server.autochess.rich302，默认 **false**。
     *
     * <p>默认关：只写一个 u16 0，行为与之前一致（客户端能正常推进回合）。
     * 打开后写 roundEnemies 等字段 —— 目前结构还在验证，可能导致客户端卡阶段。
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

    /** 该模式该回合的战场配置（来自 autochessWave 表；查不到返回 null） */
    static java.util.Map<String, Object> waveOf(String modeId, int round) {
        try {
            java.util.List<java.util.Map<String, Object>> rows =
                    com.hypergryph.arknights.core.dao.autochessWaveDao.listByRound(modeId, round);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 查波次配置失败 mode={} round={}: {}",
                    modeId, round, e.toString());
            return null;
        }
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
                        // 300 之后按抓包顺序推第一波 302（开关控制）
                        if (autoWave() && teamId != null) {
                            ROUNDS.put(teamId, 1);
                            pushRound(ctx, teamId, uid, bc, 1);
                        }
                    }
                    case 307 -> {                                 // 307：请求全量同步（1 字节 00/01）
                        // 官服抓包：c2s 307 → s2c 300(16031B) + 310
                        AutoChessBattleContext.Ctx bc3 = null;
                        try {
                            bc3 = AutoChessBattleContext.resolve(Long.parseLong(uid));
                        } catch (Exception ignored) {
                        }
                        ArknightsApplication.LOGGER.info("[autochess][battle] 307 全量同步请求 uid="
                                + uid + " team=" + teamId);
                        byte[] op300 = op300For(bc3, uid);
                        if (op300 != null) {
                            ByteBuf p300 = Unpooled.buffer(op300.length);
                            p300.writeBytes(op300);
                            send(ctx, AutoChessProtocol.ALL_STATE, p300);
                        }
                        pushBoardStatus(ctx, teamId, bc3);
                    }
                    case AutoChessProtocol.ROUND_NEXT -> {       // 376：客户端回合推进
                        int next = ROUNDS.getOrDefault(teamId, 1) + 1;
                        ROUNDS.put(teamId, next);
                        ArknightsApplication.LOGGER.info("[autochess][battle] 收到 376 回合推进 → round={} uid={} team={}",
                                next, uid, teamId);
                        if (autoWave() && teamId != null) {
                            AutoChessBattleContext.Ctx bc2 = null;
                            try {
                                bc2 = AutoChessBattleContext.resolve(Long.parseLong(uid));
                            } catch (Exception ignored) {
                            }
                            pushRound(ctx, teamId, uid, bc2, next);
                        }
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
                    case 378 ->                                     // 378：结算请求，379 由回放给出
                            ArknightsApplication.LOGGER.info("[autochess][battle] 378 结算请求 uid=" + uid);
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
    }
}
