package com.hypergryph.arknights.game.autochessRoom;

import com.hypergryph.arknights.ArknightsApplication;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.MessageToByteEncoder;
import io.netty.util.concurrent.GlobalEventExecutor;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 卫戍协议房间服（config: server.autochess.room，默认 6001） */
@Component
public class RoomServer implements InitializingBean, DisposableBean {

    private EventLoopGroup boss;
    private EventLoopGroup worker;
    private int port;

    private static final Map<String, ChannelGroup> ROOMS = new ConcurrentHashMap<>();
    /** 802 头部两个标志字节（官方=createTeam 的 matchOpt / matchFlag；单人 1,1） */
    public static final Map<String, int[]> MATCH_FLAGS = new ConcurrentHashMap<>();
    /** 单人规程：玩家选中的禁约选项组（0/1；默认 1） */
    public static final Map<String, Integer> SOLO_GROUP = new ConcurrentHashMap<>();

    /**
     * 802 头部两个标志字节（官方 38.7.61 实测顺序）：
     *   [0] = matchFlag（是否搜索队友，对应客户端 827；createTeam.matchFlag）
     *   [1] = modeRange/matchOpt（搜索队友的模式，对应客户端 819；createTeam.matchOpt）
     */
    public static void rememberMatchFlags(String teamId, int matchOpt, int matchFlag) {
        if (teamId != null) {
            MATCH_FLAGS.put(teamId, new int[]{matchFlag == 0 ? 0 : 1, matchOpt == 0 ? 0 : 1});
        }
    }

    static int[] matchFlagsOf(String teamId) {
        int[] f = teamId == null ? null : MATCH_FLAGS.get(teamId);
        if (f == null) {
            f = new int[]{1, 1};   // 新客户端 createTeam 缺省 matchFlag=1 / matchOpt=1
            if (teamId != null) {
                MATCH_FLAGS.put(teamId, f);
            }
        }
        return f;
    }

    public static int soloGroup(String teamId) {
        Integer v = teamId == null ? null : SOLO_GROUP.get(teamId);
        return v == null ? 1 : v;
    }

    /** 该房间当前是否还有在线 TCP 连接（服重启/全员退出后为 false；用于识别假恢复）。 */
    public static boolean hasLiveRoom(String teamId) {
        if (teamId == null) {
            return false;
        }
        ChannelGroup g = ROOMS.get(teamId);
        return g != null && !g.isEmpty();
    }

    /** 房间过期检查定时器 */
    private java.util.concurrent.ScheduledExecutorService expiryTimer;
    /** 每个连接上挂的 uid，供主动推送时重建快照用 */
    static final io.netty.util.AttributeKey<String> UID_KEY =
            io.netty.util.AttributeKey.valueOf("autochess.uid");

    @Override
    public void afterPropertiesSet() throws Exception {
        port = AutoChessProtocol.port("room", 6001);
        int singlePort = AutoChessProtocol.port("singleRoom", 6000);
        boss = new NioEventLoopGroup(1);
        worker = new NioEventLoopGroup();
        // 多人房 6001 + 单人（独立模拟）房 6000 共用同一套 Handler/房间表
        java.util.LinkedHashSet<Integer> ports = new java.util.LinkedHashSet<>();
        ports.add(port);
        ports.add(singlePort);
        for (int p : ports) {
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
                                    .addLast(new FrameEncoder())
                                    .addLast(new Handler());
                        }
                    });
            try {
                b.bind(p).sync();
                ArknightsApplication.LOGGER.info("[autochess] room server listening on " + p);
            } catch (Exception be) {
                // 6000 是单人备用端口：若被官服抓包桥/capture-kit 占用则跳过；
                // 802 实际对外通告的是 6001（主端口），不影响客户端连入。
                if (p == port) {
                    throw be;
                }
                ArknightsApplication.LOGGER.warn("[autochess] room 备用端口 " + p
                        + " 绑定失败（可能被抓包桥占用），继续使用主端口 " + port + ": " + be.getMessage());
            }
        }

        // 每 10 秒检查一次房间是否过期（到点主动解散并通知房内玩家）
        expiryTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread th = new Thread(r, "autochess-room-expiry");
            th.setDaemon(true);
            return th;
        });
        expiryTimer.scheduleAtFixedRate(RoomServer::expireRooms, 10, 10,
                java.util.concurrent.TimeUnit.SECONDS);
    }

    @Override
    public void destroy() {
        if (expiryTimer != null) {
            expiryTimer.shutdownNow();
        }
        if (boss != null) {
            boss.shutdownGracefully();
        }
        if (worker != null) {
            worker.shutdownGracefully();
        }
    }

    /** 调试用：原样打印客户端发来的字节，不解析、不断开 */
    static class RawLogger extends io.netty.channel.ChannelInboundHandlerAdapter {
        private int n = 0;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            io.netty.buffer.ByteBuf buf = (io.netty.buffer.ByteBuf) msg;
            int len = buf.readableBytes();
            int op = len >= 8 ? buf.getInt(buf.readerIndex() + 4) : -1;
            boolean hb = (op == 1 && len <= 24);        // 心跳不打印，避免刷屏
            if (!hb) {
                n++;
                int hl = Math.min(len, 80);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < hl; i++) {
                    sb.append(String.format("%02x ", buf.getByte(buf.readerIndex() + i)));
                }
                ArknightsApplication.LOGGER.info("[autochess][room] RX op=" + op
                        + " bytes=" + len + " : " + sb);
            }
            buf.release();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ArknightsApplication.LOGGER.warn("[autochess][room] raw error: " + cause);
            ctx.close();
        }
    }

    static class FrameEncoder extends MessageToByteEncoder<Object[]> {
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
        // 全量记录下行（心跳 op=1 除外），用来对照官服 state=7 之后到底还发了什么
        if (op != AutoChessProtocol.HB_S2C) {
            StringBuilder hx = new StringBuilder();
            int n = payload == null ? 0 : Math.min(payload.readableBytes(), 64);
            if (payload != null) {
                for (int i = 0; i < n; i++) {
                    hx.append(String.format("%02x", payload.getByte(payload.readerIndex() + i)));
                }
            }
            ArknightsApplication.LOGGER.info("[autochess][room] S2C op=" + op + " len="
                    + (payload == null ? 0 : payload.readableBytes()) + " hex=" + hx);
        }
        ctx.writeAndFlush(new Object[]{op, payload});
    }

    class Handler extends SimpleChannelInboundHandler<ByteBuf> {

        private String roomId;
        private String uid;

        private int frameCount = 0;

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, ByteBuf in) {
            // 调试：打印前几帧的原始字节，用于校准帧格式
            if (frameCount < 3) {
                frameCount++;
                int n = Math.min(in.readableBytes(), 64);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < n; i++) {
                    sb.append(String.format("%02x ", in.getByte(in.readerIndex() + i)));
                }
                ArknightsApplication.LOGGER.info("[autochess][room] RAW frame#" + frameCount
                        + " len=" + in.readableBytes() + " : " + sb);
            }
            if (in.readableBytes() < 4) {
                return;
            }
            int op = in.readInt();
            ByteBuf body = in.readSlice(in.readableBytes());
            // 全量记录上行 opcode + 前 64 字节，用来看 3/3 编队等未实现阶段客户端发什么
            if (op != AutoChessProtocol.HB_C2S) {
                StringBuilder rxb = new StringBuilder();
                for (int i = 0; i < Math.min(body.readableBytes(), 64); i++) {
                    rxb.append(String.format("%02x", body.getByte(body.readerIndex() + i)));
                }
                ArknightsApplication.LOGGER.info("[autochess][room] C2S op=" + op + " len="
                        + body.readableBytes() + " hex=" + rxb + " uid=" + uid);
            }
            try {
                switch (op) {
                    case AutoChessProtocol.HB_C2S -> {
                        ByteBuf p = Unpooled.buffer(body.readableBytes());
                        p.writeBytes(body);
                        send(ctx, AutoChessProtocol.HB_S2C, p);
                    }
                    case AutoChessProtocol.AUTH -> {
                        uid = AutoChessProtocol.readStr(body);
                        String teamId = AutoChessProtocol.readStr(body);
                        String token = AutoChessProtocol.readStr(body);
                        roomId = teamId;
                        ChannelGroup grp = ROOMS.computeIfAbsent(teamId,
                        k -> new DefaultChannelGroup(GlobalEventExecutor.INSTANCE));
                // 同一 uid 重连时，旧 channel 可能还留在组里（客户端断线重连很常见）。
                // 不剔除就会出现「广播计数对、但某个人收不到」的怪现象。
                String myUid = ctx.channel().attr(UID_KEY).get();
                if (myUid != null) {
                    java.util.List<io.netty.channel.Channel> stale = new java.util.ArrayList<>();
                    for (io.netty.channel.Channel c : grp) {
                        if (c == ctx.channel()) {
                            continue;
                        }
                        String cu = c.attr(UID_KEY).get();
                        if (myUid.equals(cu) || !c.isActive()) {
                            stale.add(c);
                        }
                    }
                    for (io.netty.channel.Channel c : stale) {
                        grp.remove(c);
                        ArknightsApplication.LOGGER.info("[autochess][room] 剔除旧连接 uid="
                                + c.attr(UID_KEY).get() + " active=" + c.isActive());
                    }
                }
                grp.add(ctx.channel());
                        ArknightsApplication.LOGGER.info("[autochess][room] auth uid=" + uid + " team=" + teamId);
                        // 客户端重新进房间时把房间拉回 state=1（官服一局结束后也是回 1）。
                        // 否则上一次对局残留的 state=10 会让新进房的人直接看到"已开始"，禁用界面永远不出现。
                        boolean soloAuth = false;
                        try {
                            java.util.Map<String, Object> rm0 =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
                            // 只在「对局中/结算」之后重置回空闲。
                            // 之前是 state != 1 就重置，结果任何人重连/进房都会把
                            // 已经开始的 5/6/10 阶段打回 1 → 客户端被弹回房间，然后又被重新开始。
                            if (rm0 != null && rm0.get("modeId") != null) {
                                soloAuth = String.valueOf(rm0.get("modeId")).startsWith("mode_single_");
                            }
                            if (rm0 != null && rm0.get("state") != null) {
                                int old = ((Number) rm0.get("state")).intValue();
                                if (soloAuth) {
                                    // 单人规程（官方 237）：进房先 802 state=4，紧接着自动进 state=5（禁用盟约）
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, 4);
                                    clearReady(teamId);
                                    if (!MATCH_FLAGS.containsKey(teamId)) {
                                        MATCH_FLAGS.put(teamId, new int[]{1, 1});
                                    }
                                } else if (old >= 7) {
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, 1);
                                    ArknightsApplication.LOGGER.info("[autochess][room] 对局结束重置 state " + old + " → 1 team=" + teamId);
                                }
                            }
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 进房重置 state 失败", e);
                        }
                        // 官服结构: u32 0 | u32 时间戳 | u32 0 | u16 0
                        ByteBuf p = Unpooled.buffer(14);
                        p.writeInt(0);
                        p.writeInt((int) (System.currentTimeMillis() / 1000L));
                        p.writeInt(0);
                        p.writeShort(0);
                        send(ctx, AutoChessProtocol.SERVER_TIME, p);

                        // 802 房间快照
                        try {
                            ctx.channel().attr(UID_KEY).set(uid);
                            if (soloAuth) {
                                ByteBuf s4 = buildSnapshot(uid, teamId);
                                send(ctx, AutoChessProtocol.ROOM_SNAPSHOT, s4);
                                ArknightsApplication.LOGGER.info("[autochess][room] 802(single state=4) sent uid=" + uid
                                        + " team=" + teamId + " len=" + s4.readableBytes());
                                // 单人无需等待准备：官方直接自动进入 state=5（禁用盟约阶段）
                                com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, 5);
                                clearReady(teamId);
                                ByteBuf s5 = buildSnapshot(uid, teamId);
                                send(ctx, AutoChessProtocol.ROOM_SNAPSHOT, s5);
                                ArknightsApplication.LOGGER.info("[autochess][room] 802(single state=5) sent uid=" + uid
                                        + " team=" + teamId + " len=" + s5.readableBytes());
                            } else {
                                ByteBuf snap = buildSnapshot(uid, teamId);
                                send(ctx, AutoChessProtocol.ROOM_SNAPSHOT, snap);
                                ArknightsApplication.LOGGER.info("[autochess][room] 802 sent uid=" + uid
                                        + " team=" + teamId + " len=" + snap.readableBytes());
                            }
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.error("[autochess][room] 802 build failed", e);
                        }
                    }
                    case 833 -> {   // 833 = 取消准备：把 ready 置 0 并回推快照
                        try {
                            com.hypergryph.arknights.core.dao.autochessRoomDao.setReady(
                                    roomId, Long.parseLong(uid), false);
                        } catch (Exception ignore) {
                        }
                        ArknightsApplication.LOGGER.info("[autochess][room] 833 取消准备 uid=" + uid);
                        // 官服实测（004 帧 885/886）：取消准备走 804 type=0，不推 802
                        pushEvent(roomId, 0, 0, uid);
                    }
                    case 802 -> {   // 非房主在阶段内用 802 发「确认」（房主用 807）
                        int st = 1;
                        try {
                            java.util.Map<String, Object> rm =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(roomId);
                            if (rm != null && rm.get("state") != null) {
                                st = ((Number) rm.get("state")).intValue();
                            }
                        } catch (Exception ignore) {
                        }
                        ArknightsApplication.LOGGER.info("[autochess][room] 确认(802) uid=" + uid
                                + " state=" + st + " len=" + body.readableBytes());
                        if (st >= 5) {
                            confirmPhase(roomId, uid, st);
                        }
                    }
                    case AutoChessProtocol.START_MATCH -> {   // 813：多人房开始搜索/匹配（AutoChessTeamStartMatchUp）
                        ArknightsApplication.LOGGER.info("[autochess][room] 813 开始搜索/匹配 uid=" + uid + " team=" + roomId);
                        try {
                            int stm = 1;
                            java.util.Map<String, Object> rmm =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(roomId);
                            if (rmm != null && rmm.get("state") != null) {
                                stm = ((Number) rmm.get("state")).intValue();
                            }
                            if (stm <= 1) {
                                // 本地私服：不排队，直接视为匹配成功进入禁用阶段（等价于官方匹配成功后的 state=5）
                                com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(roomId, 5);
                                clearReady(roomId);
                                pushToRoom(roomId);
                                ctx.executor().schedule(() -> advanceIf(roomId, 5, 6, "禁用阶段倒计时"),
                                        180000, java.util.concurrent.TimeUnit.MILLISECONDS);
                                ctx.executor().schedule(() -> advanceIf(roomId, 6, 10, "策略阶段兜底"),
                                        300000, java.util.concurrent.TimeUnit.MILLISECONDS);
                            }
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 813 处理失败", e);
                        }
                    }
                    case AutoChessProtocol.CHANGE_MATCH_OPTION -> {   // 819：搜索队友的模式（opt 0/1）
                        int v = body.readableBytes() > 0 ? body.readUnsignedByte() : 0;
                        int[] f = matchFlagsOf(roomId);
                        f[1] = v == 0 ? 0 : 1;
                        ArknightsApplication.LOGGER.info("[autochess][room] 819 搜索模式(modeRange) uid=" + uid
                                + " → " + f[1] + " team=" + roomId);
                        ByteBuf ack = Unpooled.buffer(1);
                        ack.writeByte(f[1]);
                        broadcast(roomId, AutoChessProtocol.CHANGE_MATCH_OPTION_DN, ack);
                        pushToRoom(roomId);   // 802 头第 2 字节同步
                    }
                    case AutoChessProtocol.CHANGE_MATCH_FLAG -> {   // 827：是否搜索队友（matchFlag 0/1）
                        int v = body.readableBytes() > 0 ? body.readUnsignedByte() : 0;
                        int[] f = matchFlagsOf(roomId);
                        f[0] = v == 0 ? 0 : 1;
                        ArknightsApplication.LOGGER.info("[autochess][room] 827 是否搜索队友(matchFlag) uid=" + uid
                                + " → " + f[0] + " team=" + roomId);
                        ByteBuf ack = Unpooled.buffer(1);
                        ack.writeByte(f[0]);
                        broadcast(roomId, AutoChessProtocol.CHANGE_MATCH_FLAG_DN, ack);
                        pushToRoom(roomId);   // 802 头第 1 字节同步
                    }
                    case AutoChessProtocol.SINGLE_OPTION -> {   // 829：单人规程选禁约选项组（0/1）
                        int v = body.readableBytes() > 0 ? body.readUnsignedByte() : 0;
                        int g = v == 0 ? 0 : 1;
                        boolean changed = true;
                        Integer prev = roomId == null ? null : SOLO_GROUP.get(roomId);
                        if (prev != null && prev == g) {
                            changed = false;   // 官方 237：连续重复的 829 01 只回一次 830 01
                        }
                        if (roomId != null) {
                            SOLO_GROUP.put(roomId, g);
                        }
                        // 2026-12-21：选组必须落账号（跨服重启保留）；否则重连后 soloGroup 默认 1，
                        // 禁约会切到另一组 → 选组禁用的干员反而在商店/池里出现。
                        try {
                            com.hypergryph.arknights.game.autoChessPerm.saveSoloGroup(Long.parseLong(uid), g);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 保存单人选项组失败 uid=" + uid + ": " + e);
                        }
                        ArknightsApplication.LOGGER.info("[autochess][room] 829 单人选项组 uid=" + uid
                                + " value=" + v + " group=" + g + (changed ? "" : "（重复，不回执）"));
                        if (changed) {
                            ByteBuf ack = Unpooled.buffer(1);
                            ack.writeByte(v);
                            send(ctx, AutoChessProtocol.SINGLE_OPTION_ACK, ack);
                        }
                    }
                    case AutoChessProtocol.READY -> {   // 805：成员=准备；房主=开始游戏
                        int readyVal = body.readableBytes() > 0 ? body.readUnsignedByte() : 1;
                        boolean rdy = readyVal != 0;

                        // 房主不会发"准备"（客户端固定显示已就绪），
                        // 他点「协议启动」发的也是 805 → 这里按开始游戏处理
                        boolean isOwner = false;
                        int curState = 1;
                        try {
                            java.util.Map<String, Object> room =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(roomId);
                            if (room != null && room.get("ownerUid") != null) {
                                isOwner = ((Number) room.get("ownerUid")).longValue() == Long.parseLong(uid);
                            }
                            if (room != null && room.get("state") != null) {
                                curState = ((Number) room.get("state")).intValue();
                            }
                        } catch (Exception ignore) {
                        }
                        // state=5（禁用盟约阶段）里的 805 是「我确认了」：
                        // 所有人确认 → 立刻进 6；否则等定时器兜底
                        if (curState == 5) {
                            ArknightsApplication.LOGGER.info("[autochess][room] 禁用阶段确认 uid=" + uid);
                            int readyN = 0, total = 0;
                            try {
                                com.hypergryph.arknights.core.dao.autochessRoomDao.setReady(
                                        roomId, Long.parseLong(uid), true);
                                java.util.List<java.util.Map<String, Object>> ps =
                                        com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(roomId);
                                if (ps != null) {
                                    total = ps.size();
                                    for (java.util.Map<String, Object> m : ps) {
                                        if (m.get("ready") != null && ((Number) m.get("ready")).intValue() == 1) {
                                            readyN++;
                                        }
                                    }
                                }
                            } catch (Exception e) {
                                ArknightsApplication.LOGGER.warn("[autochess][room] 禁用确认落库失败", e);
                            }
                            ArknightsApplication.LOGGER.info("[autochess][room] 禁用确认进度 " + readyN + "/" + total);
                            final String team5 = roomId;
                            if (total > 0 && readyN >= total) {
                                try {
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(team5, 6);
                                } catch (Exception ignore) {
                                }
                                ArknightsApplication.LOGGER.info("[autochess][room] 全员确认禁用 → state=6 team=" + team5);
                                ctx.executor().schedule(() -> advanceIf(team5, 6, 10, "策略阶段倒计时"), 120000, java.util.concurrent.TimeUnit.MILLISECONDS);
                            }
                            pushToRoom(team5);
                            return;
                        }
                        if (isOwner && rdy) {
                            // 房主按的也是「准备」(805)，不是"开始游戏"。
                            // 官服：全员 ready 之后房间才进 state=5；不能房主一个人点了就开局。
                            // 所以这里只是把他记成已准备，然后走下面统一的"全员就绪 → 5"逻辑。
                            ArknightsApplication.LOGGER.info("[autochess][room] 房主准备(805) team=" + roomId);
                        }
                        ArknightsApplication.LOGGER.info("[autochess][room] 准备 uid=" + uid + " ready=" + rdy);
                        // 幂等：状态没变就不要回推 802，
                        // 否则会形成"收到 802 → 客户端重发 805 → 再推 802"的死循环
                        boolean changed = true;
                        try {
                            long puid = Long.parseLong(uid);
                            java.util.Map<String, Object> prev =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayer(roomId, puid);
                            if (prev != null && prev.get("ready") != null) {
                                changed = (((Number) prev.get("ready")).intValue() == 1) != rdy;
                            }
                            if (changed) {
                                com.hypergryph.arknights.core.dao.autochessRoomDao.setReady(roomId, puid, rdy);
                            }
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] setReady 失败", e);
                        }
                        if (!changed) {
                            ArknightsApplication.LOGGER.info("[autochess][room] 准备状态未变化 uid="
                                    + uid + " ready=" + rdy);
                            // 之前这里直接 return，导致「已就位」永远不刷新
                            // （客户端靠 804 的 N/M 计数，进来时若库里已经是 ready=1 就一条都不发）
                            if (rdy) {
                                // 只重发 804 事件；不要推 802 快照（会把客户端的 N/M 计数冲回 0）
                                pushEvent(roomId, 1, 0, uid);
                            }
                            return;
                        }
                        // 官服：全员 ready 之后房间才进入 state=5（禁用盟约阶段）。
                        // 所以这里统计"已准备人数"，够了才推进；不够就只刷新 802。
                        int readyCount = 0;
                        int totalCount = 0;
                        try {
                            java.util.List<java.util.Map<String, Object>> ps =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(roomId);
                            if (ps != null) {
                                totalCount = ps.size();
                                for (java.util.Map<String, Object> m : ps) {
                                    Object r = m.get("ready");
                                    if (r != null && ((Number) r).intValue() == 1) { readyCount++; }
                                }
                            }
                            ArknightsApplication.LOGGER.info("[autochess][room] 准备情况 ready="
                                    + readyCount + "/" + totalCount + " team=" + roomId);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 统计准备情况失败", e);
                        }
                        boolean allReady = (totalCount > 0 && readyCount >= totalCount);
                        // 官服实测（2612211300-1797829255 帧 22-26；2611171848-1794912497 帧 17-31）：
                        //   有人准备但未齐 → 只发 804 type=1（不发 802 快照！）
                        //   全员齐 → 先 804 type=1（最后一人），再 802 state=5
                        // 之前每次准备都 pushToRoom(802)：客户端收到 802 快照会把「已就位 N/M」
                        // 归零（服务端仍认为已准备）→ 第一个人点准备后又变回「待准备」，
                        // 再点一次连第二个人的准备显示也掉了。
                        if (rdy) {
                            pushEvent(roomId, 1, 0, uid);
                        }
                        if (allReady) {
                            try {
                                com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(roomId, 5);
                                clearReady(roomId);
                            } catch (Exception ignore) {
                            }
                            ArknightsApplication.LOGGER.info("[autochess][room] 全员准备完毕 → state=5（禁用盟约阶段） team=" + roomId);
                            pushToRoom(roomId);      // 802(state=5)
                            final String team5 = roomId;
                            ctx.executor().schedule(() -> advanceIf(team5, 5, 6, "禁用阶段倒计时"), 180000, java.util.concurrent.TimeUnit.MILLISECONDS);
                            ctx.executor().schedule(() -> advanceIf(team5, 6, 10, "策略阶段兜底"), 300000, java.util.concurrent.TimeUnit.MILLISECONDS);
                        }
                    }
                    case AutoChessProtocol.START, AutoChessProtocol.IDLE_ACTION,
                         AutoChessProtocol.FINISH_CONFIRM -> {
                        ArknightsApplication.LOGGER.info("[autochess][room] op=" + op + " uid=" + uid
                                + (op == AutoChessProtocol.START ? "（开始游戏，等客户端连对局服 " + port + "）" : ""));
                        if (op == AutoChessProtocol.START) {
                            // 807 在客户端是「准备就绪 / 确认」按钮，会每隔 ~2 秒重发一次。
                            // 按当前阶段分流，否则会一直把 state 打回 5（界面卡住 + 弹回房间）。
                            final String team = roomId;
                            int st = 1;
                            try {
                                java.util.Map<String, Object> rm =
                                        com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(team);
                                if (rm != null && rm.get("state") != null) {
                                    st = ((Number) rm.get("state")).intValue();
                                }
                            } catch (Exception ignore) {
                            }
                            if (st <= 1) {
                                // 房间阶段：房主点开始 → 进入禁用盟约阶段
                                try {
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(team, 5);
                                    clearReady(team);
                                } catch (Exception ignore) {
                                }
                                ArknightsApplication.LOGGER.info("[autochess][room] 房主协议启动 → state=5（禁用盟约阶段） team=" + team);
                                pushToRoom(team);
                                ctx.executor().schedule(() -> advanceIf(team, 5, 6, "禁用阶段倒计时"), 180000, java.util.concurrent.TimeUnit.MILLISECONDS);
                                ctx.executor().schedule(() -> advanceIf(team, 6, 10, "策略阶段兜底"), 300000, java.util.concurrent.TimeUnit.MILLISECONDS);
                            } else if (st == 6 && isSoloRoom(team)) {
                                // 单人规程：state=6 必须由 809 选策略推进；忽略 807 重发（官方 237 只发一次 807）
                                ArknightsApplication.LOGGER.info("[autochess][room] 单人 state=6 忽略 807 重发 uid=" + uid);
                            } else {
                                // 阶段内：这是「本阶段我确认了」
                                confirmPhase(team, uid, st);
                            }
                            return;
                        }
                        if (op == AutoChessProtocol.FINISH_CONFIRM) {
                            // 831 = 自选编队：u16 count + u16 × chessIdentifier
                            boolean soloGo = false;
                            try {
                                if (body.readableBytes() >= 2) {
                                    int n = body.readUnsignedShort();
                                    int[] ids = new int[Math.min(n, body.readableBytes() / 2)];
                                    for (int i = 0; i < ids.length; i++) { ids[i] = body.readUnsignedShort(); }
                                    if (n == 0) {
                                        DIY_CHESS.remove(diyKey(roomId, uid));
                                    } else {
                                        DIY_CHESS.put(diyKey(roomId, uid), ids);
                                    }
                                    StringBuilder sb = new StringBuilder();
                                    for (int id : ids) { sb.append(id).append(' '); }
                                    ArknightsApplication.LOGGER.info("[autochess][room] 自选编队 uid=" + uid
                                            + " n=" + n + " ids=" + sb);
                                    // 3/3 里点「准备」提交的就是 831（带编队）→ 同时算本阶段确认
                                    int st83 = 1;
                                    java.util.Map<String, Object> rm83 =
                                            com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(roomId);
                                    if (rm83 != null && rm83.get("state") != null) {
                                        st83 = ((Number) rm83.get("state")).intValue();
                                    }
                                    boolean solo = false;
                                    try {
                                        if (rm83 != null && rm83.get("modeId") != null) {
                                            solo = String.valueOf(rm83.get("modeId")).startsWith("mode_single_");
                                        }
                                    } catch (Exception ignore) {
                                    }
                                    if (st83 == 10 && solo) {
                                        // 官方 237：单人 831 之后先回 832，再 804/state7/state8/618；
                                        // state=10 快照已在选策略时推过，这里不再重复推
                                        soloGo = true;
                                    } else if (st83 == 10) {
                                        // 官服实测（2612211300-1797829255 016 帧 37/39/40）：
                                        //   831 之后只回 832 + 广播 804 type=12（阶段确认事件），
                                        //   不推 802 快照；全员确认后才推 802(state=8)。
                                        // 旧实现每次 831（客户端会 ~2s 重发）都 pushToRoom(802)，
                                        // 客户端收到快照把「已就位 N/M」归零 → 3/3 编队阶段计数被冲掉。
                                        confirmPhase(roomId, uid, 10);
                                    } else {
                                        // 非 state=10 的 831（其它阶段带编队提交）沿用快照刷新
                                        pushToRoom(roomId);
                                    }
                                }
                            } catch (Exception e) {
                                ArknightsApplication.LOGGER.warn("[autochess][room] 831 解析失败", e);
                            }
                            // 832 = AutoChessTeamDiyChooseReadyDn
                            //   元数据：只有 selectedIdentifiers，**没有 uid**
                            //   → 官服是「回给选择者本人」的回显；广播给别人会被误当成自己选的。
                            //   别人的编队靠 802 快照（每玩家块里的 diyChessIdentifiers）同步。
                            ByteBuf ack = Unpooled.buffer(64);
                            int[] cur = DIY_CHESS.get(diyKey(roomId, uid));
                            int cn = cur == null ? 0 : cur.length;
                            ack.writeShort(cn);
                            for (int i = 0; i < cn; i++) { ack.writeShort(cur[i]); }
                            send(ctx, AutoChessProtocol.FINISH_ACK, ack);
                            if (soloGo) {
                                soloStartBattle(ctx, roomId, uid);
                            }
                        }
                    }
                    case AutoChessProtocol.PICK_BAND -> {
                        // 先打原始字节：客户端选的策略/盟约到底放在哪个偏移，只能看字节
                        StringBuilder raw = new StringBuilder();
                        for (int i = 0; i < Math.min(body.readableBytes(), 64); i++) {
                            raw.append(String.format("%02x", body.getByte(body.readerIndex() + i)));
                        }
                        ArknightsApplication.LOGGER.info("[autochess][room] 809 raw len="
                                + body.readableBytes() + " hex=" + raw);
                        // 实测 payload: 00 00 0a "band_amiya"
                        //   = u16 0（未知/保留） + u8 len + bandId
                        // 之前用 readStr 按 u16 长度读，读到 0 就变空串了
                        body.skipBytes(2);
                        int blen = body.readableBytes() > 0 ? body.readUnsignedByte() : 0;
                        byte[] bb = new byte[Math.min(blen, body.readableBytes())];
                        body.readBytes(bb);
                        String band = new String(bb, java.nio.charset.StandardCharsets.UTF_8);
                        ArknightsApplication.LOGGER.info("[autochess][room] pick band=" + band);
                        // 官服 810 实测结构（103~125B）：
                        //   u32 0 | u32 ts | u8 flag | str16 选择者uid | u16 选中序号
                        //   然后每个成员一条：str16 uid | str16 bandId | u32 0
                        // 落库：把选中的盟约写进该玩家的 bandId，810 里要用它回显
                        try {
                            com.hypergryph.arknights.core.dao.autochessRoomDao.setBand(
                                    roomId, Long.parseLong(uid), band);
                            // 落库后立刻回读整张玩家表：出「2/3」时能直接看出谁没写上
                            StringBuilder st8 = new StringBuilder();
                            java.util.List<java.util.Map<String, Object>> chk =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(roomId);
                            if (chk != null) {
                                for (java.util.Map<String, Object> m8 : chk) {
                                    Object u8 = m8.get("uid");
                                    Object b8 = m8.get("bandId");
                                    st8.append('[').append(u8).append('=')
                                            .append(b8 == null ? "null" : b8).append(']');
                                }
                            }
                            ArknightsApplication.LOGGER.info("[autochess][room] 策略落库后成员表 "
                                    + st8 + " （本次 " + uid + " → " + band + "）");
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] setBand 失败 uid=" + uid, e);
                        }
                        boolean soloPick = isSoloRoom(roomId);
                        ByteBuf p = Unpooled.buffer(256);
                        if (soloPick) {
                            // 官服 237 帧 26（810，40B）：u32 0 | u32 ts | u32 0 | u8 flag(1) | str16 uid | str16 bandId | u32 4
                            p.writeInt(0);
                            p.writeInt((int) (System.currentTimeMillis() / 1000L));
                            p.writeInt(0);
                            p.writeByte(1);
                            AutoChessProtocol.writeStr(p, uid);
                            AutoChessProtocol.writeStr(p, band);
                            p.writeInt(4);
                        } else {
                            p.writeInt(0);
                            p.writeInt((int) (System.currentTimeMillis() / 1000L));
                            p.writeByte(1);                    // flag=1：已选择
                            AutoChessProtocol.writeStr(p, uid);
                            p.writeShort(membersCountFor(roomId));   // u16 成员数（不是"下标"）
                            try {
                                java.util.List<java.util.Map<String, Object>> ps =
                                        com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(roomId);
                                if (ps != null) {
                                    for (java.util.Map<String, Object> m : ps) {
                                        long pu = ((Number) m.get("uid")).longValue();
                                        String bnd = m.get("bandId") == null ? "" : String.valueOf(m.get("bandId"));
                                        if (bnd == null) { bnd = ""; }
                                        AutoChessProtocol.writeStr(p, String.valueOf(pu));
                                        AutoChessProtocol.writeStr(p, bnd);
                                        p.writeInt(0);
                                    }
                                }
                            } catch (Exception e) {
                                AutoChessProtocol.writeStr(p, uid);
                                AutoChessProtocol.writeStr(p, band);
                                p.writeInt(0);
                            }
                        }
                        broadcast(roomId, AutoChessProtocol.BAND_SYNC, p);
                        if (!soloPick) {
                            pushToRoom(roomId);    // 多人：选完立刻刷新快照，currUID 轮到下一个人
                        }
                        // 所有人都选完 → 进 3/3（state=10）。之前缺这一步，两个人都选完后就卡在 2/3。
                        try {
                            int st6 = 1;
                            java.util.Map<String, Object> rm6 =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(roomId);
                            if (rm6 != null && rm6.get("state") != null) {
                                st6 = ((Number) rm6.get("state")).intValue();
                            }
                            if (st6 == 6) {
                                java.util.List<java.util.Map<String, Object>> ps6 =
                                        com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(roomId);
                                boolean allPicked = ps6 != null && !ps6.isEmpty();
                                if (ps6 != null) {
                                    for (java.util.Map<String, Object> m : ps6) {
                                        String bd = m.get("bandId") == null ? "" : String.valueOf(m.get("bandId"));
                                        if (bd == null || bd.isEmpty()) { allPicked = false; break; }
                                    }
                                }
                                if (allPicked) {
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(roomId, 10);
                                    clearReady(roomId);       // 进 3/3 必须清 ready，否则一进去就显示已准备
                                    ArknightsApplication.LOGGER.info("[autochess][room] 全员选完策略 → state=10 team=" + roomId);
                                    pushToRoom(roomId);
                                    // 这里不再批量发 804 type=12：它表示「该玩家确认了编队」，
                                    // 批量发会让 3/3 一进去就显示已准备。改到 confirmPhase 里逐人发。
                                }
                            }
                        } catch (Exception ignore) {
                        }
                    }
                    case AutoChessProtocol.PICK_MODE -> {
                        String mode = AutoChessProtocol.readStr(body);
                        ArknightsApplication.LOGGER.info("[autochess][room] pick mode=" + mode);
                        // 2026-12-19：把房间选择的真实模式落库（802/6101/规则引擎都以 room.modeId 为准）
                        try {
                            if (mode != null && mode.startsWith("mode_") && roomId != null) {
                                com.hypergryph.arknights.core.dao.autochessRoomDao.updateMode(roomId, mode);
                            }
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 落库模式失败: " + e);
                        }
                        ByteBuf p = Unpooled.buffer();
                        AutoChessProtocol.writeStr(p, mode);
                        broadcast(roomId, AutoChessProtocol.MODE_SYNC, p);
                        pushToRoom(roomId);   // 802.modeId 同步刷新（客户端改模式后立刻看到新房间模式）
                    }
                    case AutoChessProtocol.EMOTE_C2S -> {
                        // 2026-12-20 真机：615 = [str16 emojiGroup][str16 emojiId]；
                        // 616 ChatDn = [str16 uid][str16 emojiGroup][str16 emojiId]（官方 004 抓包）。
                        // 旧实现原样回显 615 → 客户端把 emojiGroup 当 uid 读 → Parse protocol [ChatDn] failed!616
                        // (ByteArray out of range)。这里补上发送者 uid 前缀。
                        try {
                            String emojiGroup = AutoChessProtocol.readStr(body);
                            String emojiId = AutoChessProtocol.readStr(body);
                            ByteBuf p = Unpooled.buffer(32 + body.readableBytes());
                            AutoChessProtocol.writeStr(p, uid == null ? "" : uid);
                            AutoChessProtocol.writeStr(p, emojiGroup);
                            AutoChessProtocol.writeStr(p, emojiId);
                            broadcast(roomId, AutoChessProtocol.EMOTE_S2C, p);
                            ArknightsApplication.LOGGER.info("[autochess][room] 615→616 emote uid={} group={} id={} room={}",
                                    uid, emojiGroup, emojiId, roomId);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 615 emote 解析失败 len={}: {}",
                                    body.readableBytes(), e.toString());
                        }
                    }
                    case 105 -> {   // 105 = 退出前通知（退出 TCP 帧）：回 110(07) 并关闭连接
                        ArknightsApplication.LOGGER.info("[autochess][room] 105 退出前通知 uid=" + uid + " room=" + roomId + " → 回 110(0x07) 并关闭 TCP");
                        ByteBuf p110 = Unpooled.buffer(1);
                        p110.writeByte(0x07);
                        send(ctx, 110, p110);
                        ctx.flush();
                        ctx.executor().schedule(() -> ctx.close(), 150, java.util.concurrent.TimeUnit.MILLISECONDS);
                    }
                    case 603 -> {   // ACTeamLeaveUp：离开或解散房间
                        long leaver = -1L;
                        try { leaver = Long.parseLong(uid); } catch (Exception ignore) { }
                        long ownerUid = 0L;
                        try {
                            java.util.Map<String, Object> room =
                                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(roomId);
                            if (room != null && room.get("ownerUid") != null) {
                                ownerUid = ((Number) room.get("ownerUid")).longValue();
                            }
                        } catch (Exception ignore) {
                        }

                        boolean inBattle603 = false;
                        try {
                            inBattle603 = com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.byTeam(roomId) != null
                                    || com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.get(roomId) != null;
                        } catch (Exception ignore) {
                        }
                        if (inBattle603) {
                            // 2026-12-21：对局中退出（603）——只移出退出者；通知剩余玩家并让对局继续；
                            // 退出者的战斗不再计入（mark QUIT/gameFinish=1/hp=0），不再 604 广播/关全房间。
                            boolean cont = false;
                            try {
                                cont = com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                                        .hasOtherActivePlayers(roomId, leaver);
                            } catch (Exception ignore) {
                            }
                            ArknightsApplication.LOGGER.info("[autochess][room] 对局中退出(603) uid={} team={} 其他存活={} → 仅移出自己并同步剩余玩家",
                                    uid, roomId, cont);
                            try {
                                com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer.handlePlayerExit(
                                        ctx, roomId, uid, "603 房间退出", false);
                            } catch (Exception eB) {
                                ArknightsApplication.LOGGER.warn("[autochess][room] 603 通知对局服退出失败: {}", eB.toString());
                            }
                            try {
                                com.hypergryph.arknights.game.autoChessPerm.clearPlayerBattleInfoOnly(leaver, "603 房间退出");
                            } catch (Exception ignore) {
                            }
                            // 先把自己从房间广播组移除，再移出 DB + 给剩余成员推 802；只给退出者回 6/604 并关它自己
                            ChannelGroup g603 = ROOMS.get(roomId);
                            if (g603 != null) {
                                g603.remove(ctx.channel());
                            }
                            leaveRoomOnBattleExit(roomId, uid);
                            send(ctx, 6, sixPayload());
                            send(ctx, AutoChessProtocol.ROOM_CLOSE, Unpooled.buffer(0));
                            ctx.executor().schedule(() -> ctx.close(), 300, java.util.concurrent.TimeUnit.MILLISECONDS);
                        } else if (leaver == ownerUid) {
                            // 房主退出 → 解散整个房间
                            ArknightsApplication.LOGGER.info("[autochess][room] 房主解散房间 team=" + roomId);
                            ByteBuf p = Unpooled.buffer(0);   // 官服 604 是空 payload
                            broadcast(roomId, AutoChessProtocol.ROOM_CLOSE, p);
                            try {
                                com.hypergryph.arknights.core.dao.autochessRoomDao.deleteRoom(roomId);
                            } catch (Exception ignore) {
                            }
                            ChannelGroup g = roomId == null ? null : ROOMS.remove(roomId);
                            if (g != null) {
                                // 给 604 一点时间刷出去，再关闭整组连接
                                ctx.executor().schedule(() -> g.close(), 500, java.util.concurrent.TimeUnit.MILLISECONDS);
                            }
                        } else {
                            // 普通成员退出 → 只把自己移出，房间保留
                            ArknightsApplication.LOGGER.info("[autochess][room] 成员退出 uid=" + uid + " team=" + roomId);
                            try {
                                com.hypergryph.arknights.core.dao.autochessRoomDao.leaveRoom(roomId, leaver);
                            } catch (Exception ignore) {
                            }
                            // 先给房间（含自己）发 804 type=0「玩家离开」，再刷新 802，
                            // 最后延迟关闭连接——立刻 close 会让客户端一直在等这条回包
                            // 官服实测：603 之后是 op=6 → 802 → 604(空)，客户端靠这三条回到房间列表
                            send(ctx, 6, sixPayload());
                            pushToRoom(roomId);
                            ByteBuf close = Unpooled.buffer(0);
                            send(ctx, AutoChessProtocol.ROOM_CLOSE, close);
                            ChannelGroup g = ROOMS.get(roomId);
                            if (g != null) { g.remove(ctx.channel()); }
                            ctx.executor().schedule(() -> ctx.close(), 300,
                                    java.util.concurrent.TimeUnit.MILLISECONDS);
                        }
                    }
                    case AutoChessProtocol.KICK -> {   // 823：[u32 flag][u16 len]uid
                        try {
                            int flag = body.readInt();
                            String targetUid = AutoChessProtocol.readStr(body);
                            ArknightsApplication.LOGGER.info("[autochess][room] 踢人(823) by=" + uid
                                    + " target=" + targetUid + " flag=" + flag);
                            kickPlayer(roomId, targetUid);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 踢人(823) 失败", e);
                        }
                    }
                    case 617 -> {   // 617：[u16 len]uid —— 本客户端实际使用的踢人
                        try {
                            String targetUid = AutoChessProtocol.readStr(body);
                            ArknightsApplication.LOGGER.info("[autochess][room] 踢人(617) by=" + uid
                                    + " target=" + targetUid);
                            kickPlayer(roomId, targetUid);
                        } catch (Exception e) {
                            ArknightsApplication.LOGGER.warn("[autochess][room] 踢人(617) 失败", e);
                        }
                    }
                    default -> {
                        int n = Math.min(body.readableBytes(), 64);
                        byte[] dump = new byte[n];
                        body.getBytes(body.readerIndex(), dump);
                        StringBuilder sb = new StringBuilder();
                        for (byte x : dump) { sb.append(String.format("%02x ", x)); }
                        ArknightsApplication.LOGGER.info("[autochess][room] unhandled op=" + op
                                + " len=" + body.readableBytes() + " hex=" + sb.toString().trim());
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[autochess][room] op=" + op + " error: " + e);
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (roomId != null) {
                ChannelGroup g = ROOMS.get(roomId);
                if (g != null) {
                    g.remove(ctx.channel());
                    if (g.isEmpty()) {
                        ROOMS.remove(roomId);
                    }
                }
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            ArknightsApplication.LOGGER.warn("[autochess][room] handler error: " + cause);
            ctx.close();
        }
    }

    /** 写 u32 长度前缀字符串（802 的 modeId 用这种） */
    private static void wStr32(ByteBuf b, String s) {
        byte[] d = s == null ? new byte[0] : s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.writeInt(d.length);
        b.writeBytes(d);
    }

    /**
     * 构建 802 房间快照。
     * 结构依据官服 194B 单人样本 + 2126B 四人样本逆向。
     *   u32 0 | u32 ts | u8 1 | str32(modeId) | str16(uid) | u32 0 | u16 玩家数
     *   每玩家: uid/nick/nickNumber/"ICON"/avatar/secretary/secretarySkin + 2×u8
     *           + nameCardSkin + u32 tmpl + u32 0 + str16(bandId)
     *   尾部: u16 0 | str16(sceneId) | str16(地址) | str16(token)
     *         | u32 0 | u32 ts | u32 0 | u8 玩家数 | 每玩家(uid+band+u32) | str16(stageId)
     */

    /** 扫描过期房间：到点广播 604 解散，并清理数据库与连接。 */
    private static void expireRooms() {
        long now = System.currentTimeMillis() / 1000L;
        for (String teamId : new java.util.ArrayList<>(ROOMS.keySet())) {
            try {
                java.util.Map<String, Object> room =
                        com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
                long expireTs = (room != null && room.get("expireTs") != null)
                        ? ((Number) room.get("expireTs")).longValue() : 0L;
                boolean expired = (room == null) || (expireTs > 0 && expireTs <= now);
                if (!expired) {
                    continue;
                }
                ArknightsApplication.LOGGER.info("[autochess][room] 房间过期解散 team=" + teamId
                        + " expireTs=" + expireTs + " now=" + now);
                ChannelGroup g = ROOMS.remove(teamId);
                if (g != null) {
                    // 先广播 604，给写操作留时间再关闭
                    try {
                        ByteBuf p = Unpooled.buffer(1);
                        p.writeByte(0);
                        g.writeAndFlush(new Object[]{AutoChessProtocol.ROOM_CLOSE, p});
                    } catch (Exception ignore) {
                    }
                    for (io.netty.channel.Channel ch : g) {
                        ch.eventLoop().schedule(() -> ch.close(), 500,
                                java.util.concurrent.TimeUnit.MILLISECONDS);
                    }
                }
                try {
                    com.hypergryph.arknights.core.dao.autochessRoomDao.deleteRoom(teamId);
                } catch (Exception ignore) {
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][room] 过期检查失败 team=" + teamId, e);
            }
        }

        // 顺带清理数据库里没有连接的僵尸房间（例如服务重启前遗留的）
        try {
            int n = com.hypergryph.arknights.core.dao.autochessRoomDao.deleteExpired();
            if (n > 0) {
                ArknightsApplication.LOGGER.info("[autochess][room] 清理数据库过期房间 " + n + " 个");
            }
        } catch (Exception ignore) {
        }
        // 2026-12-21：顺带清理过期对局 + 已结束/过期/无主的 autochessBattlePlayer 行（旧实现只增不删）
        try {
            com.hypergryph.arknights.core.dao.autochessBattleDao.deleteExpired();
            int np = com.hypergryph.arknights.core.dao.autochessBattleDao.cleanupBattlePlayers();
            if (np > 0) {
                ArknightsApplication.LOGGER.info("[autochess][room] 清理历史参战玩家行 " + np + " 条");
            }
        } catch (Exception ignore) {
        }
    }

    /**
     * 2026-12-21：对局中玩家退出（105/603）——只把退出者移出房间；若退出者是房主则把房主移交给
     * 仍在房间里的队友（不再解散房间/给其他玩家发 604 关连接）；给剩余成员推最新 802。
     */
    public static void leaveRoomOnBattleExit(String teamId, String uidStr) {
        if (teamId == null || uidStr == null) {
            return;
        }
        long leaver;
        try {
            leaver = Long.parseLong(uidStr);
        } catch (Exception e) {
            return;
        }
        long ownerUid = 0L;
        try {
            java.util.Map<String, Object> room =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (room == null) {
                return;
            }
            if (room.get("ownerUid") != null) {
                ownerUid = ((Number) room.get("ownerUid")).longValue();
            }
            com.hypergryph.arknights.core.dao.autochessRoomDao.leaveRoom(teamId, leaver);
            if (leaver == ownerUid) {
                long newOwner = 0L;
                java.util.List<java.util.Map<String, Object>> ps =
                        com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(teamId);
                if (ps != null) {
                    for (java.util.Map<String, Object> p : ps) {
                        if (p != null && p.get("uid") instanceof Number
                                && ((Number) p.get("uid")).longValue() != leaver) {
                            newOwner = ((Number) p.get("uid")).longValue();
                            break;
                        }
                    }
                }
                if (newOwner > 0L) {
                    com.hypergryph.arknights.core.dao.autochessRoomDao.setOwner(teamId, newOwner);
                    ArknightsApplication.LOGGER.info("[autochess][room] 对局中房主退出 → 房主移交给 {} team={}", newOwner, teamId);
                }
            }
            pushToRoom(teamId);
            ArknightsApplication.LOGGER.info("[autochess][room] 对局中玩家退出已移出房间 uid={} team={}（剩余成员已推 802，房间保留）",
                    uidStr, teamId);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][room] 对局中退出移房失败 uid=" + uidStr + " team=" + teamId + ": " + e);
        }
    }

    /** 踢人：移出房间 + 通知被踢者（604）+ 通知剩余成员刷新 */
    private static void kickPlayer(String teamId, String targetUid) {
        try {
            long tuid = Long.parseLong(targetUid);
            com.hypergryph.arknights.core.dao.autochessRoomDao.leaveRoom(teamId, tuid);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][room] 踢人落库失败", e);
        }
        ChannelGroup g = ROOMS.get(teamId);
        boolean found = false;
        if (g != null) {
            for (io.netty.channel.Channel ch : g) {
                if (targetUid.equals(ch.attr(UID_KEY).get())) {
                    found = true;
                    ByteBuf p = Unpooled.buffer(1);
                    p.writeByte(0);
                    ch.writeAndFlush(new Object[]{AutoChessProtocol.ROOM_CLOSE, p})
                      .addListener(io.netty.channel.ChannelFutureListener.CLOSE);
                    break;
                }
            }
        }
        if (!found) {
            ArknightsApplication.LOGGER.warn("[autochess][room] 踢人 未找到目标连接 target=" + targetUid);
        }
        pushToRoom(teamId);
    }

    /** 供 HTTP 层（joinTeam 等）调用：把最新的 802 推给房间里所有人 */
    public static void pushToRoom(String teamId) {
        ChannelGroup g = teamId == null ? null : ROOMS.get(teamId);
        if (g == null || g.isEmpty()) {
            return;
        }
        for (io.netty.channel.Channel ch : g) {
            String uid = ch.attr(UID_KEY).get();
            if (uid == null) {
                continue;
            }
            try {
                ByteBuf snap = buildSnapshot(uid, teamId);
                int len = snap.readableBytes();
                // 打全量 hex（最多 512B）：802 的尾部（每玩家 diyChessIdentifiers）从未被
                // 抓包验证过（历史样本都被截断到 64B），出问题时靠这段对比官服
                StringBuilder hx = new StringBuilder();
                int dumpN = Math.min(len, 512);
                for (int i = 0; i < dumpN; i++) {
                    hx.append(String.format("%02x", snap.getByte(snap.readerIndex() + i)));
                }
                ch.writeAndFlush(new Object[]{AutoChessProtocol.ROOM_SNAPSHOT, snap});
                ArknightsApplication.LOGGER.info("[autochess][room] 推送 802 uid=" + uid
                        + " team=" + teamId + " len=" + len + " hex" + (len > 512 ? "(512)" : "") + "=" + hx);
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][room] 推送 802 失败 uid=" + uid, e);
            }
        }
    }

    /** 写一个玩家的 MsgAutoChessPlayerStatus（20 字段），数据取自该玩家自己的 user */
    // ===== 本局禁用（bannedOptions）数据：从官服 802 抓包反向提取（work/refs/autochess_ban_observed.json）
    // 键=盟约 id，值=该盟约下被禁用的 chessIdentifier 列表
    private static final java.util.LinkedHashMap<String, int[]> BOND_IDS = new java.util.LinkedHashMap<>();
    static {
        put("arcaneShip",    8, 18, 34, 66, 100, 120, 136, 152, 158, 162, 184, 248, 250);
        put("deputShip",     90, 140, 194, 196, 272, 282, 284);
        put("docShip",       82, 172, 226, 266);
        put("egirShip",      70, 72, 74, 76, 78, 80, 82, 84, 86, 282);
        put("iberiaShip",    22, 24, 26, 28, 30, 32, 34, 36, 160, 238);
        put("indomShip",     12, 52, 78, 88, 134, 156, 168, 178, 186, 228);
        put("kazimierzShip", 88, 90, 92, 94, 96, 98, 100, 190, 208, 236);
        put("kjeragShip",    56, 58, 60, 62, 64, 66, 68, 130, 190);
        put("lethaniaShip",  0, 2, 4, 6, 8, 10, 100, 102, 190, 276);
        put("miraShip",      20, 128, 146, 154, 234, 256, 280);
        put("preciShip",     4, 26, 58, 94, 108, 140, 144, 152, 180, 230, 270);
        put("raidShip",      74, 92, 98, 112, 158, 178, 198, 200, 264);
        put("sargonShip",    6, 46, 48, 50, 52, 54, 142, 230, 242, 248, 288);
        put("siracusaShip",  102, 104, 106, 108, 110, 112, 114, 134, 256, 268, 286);
        put("skillfulShip",  54, 86, 118, 154, 156, 180, 204, 232, 254, 284);
        put("steadShip",     2, 48, 72, 130, 164, 168);
        put("swiftShip",     6, 36, 44, 148, 150, 236, 244);
        put("ursusShip",     12, 14, 16, 18, 20, 240, 250, 252, 254, 260, 290, 291, 293, 294, 297);
        put("victoriaShip",  44, 116, 118, 120, 122, 124, 126, 128, 214, 286, 287, 293);
        put("visiShip",      10, 42, 136, 148, 208, 210, 214, 274);
        put("yanShip",       38, 40, 42, 44, 192, 206, 222, 224, 232, 258, 286, 287, 288, 289, 293, 296);
    }
    private static void put(String k, int... v) { BOND_IDS.put(k, v); }

    // 官服样本统计（194 份可完整解析的 802）：
    //   mode_multi_funny  → 每玩家 2 条禁用盟约
    //   mode_multi_normal → 10 条
    //   mode_multi_hard   → 10 条
    private static int banCountOf(String modeId) {
        if (modeId == null) { return 2; }
        if (modeId.contains("normal") || modeId.contains("hard") || modeId.contains("abyss")) { return 10; }
        return 2;
    }
    // 官服各模式 bossId 池（样本统计）
    private static final String[] BOSS_FUNNY  = {"boss_1", "boss_2", "boss_3", "boss_12", "boss_13"};
    private static final String[] BOSS_NORMAL = {"boss_6", "boss_7", "boss_11"};
    private static final String[] BOSS_HARD   = {"boss_11"};
    private static String[] bossPoolOf(String modeId) {
        if (modeId == null) { return BOSS_FUNNY; }
        if (modeId.contains("hard") || modeId.contains("abyss")) { return BOSS_HARD; }
        if (modeId.contains("normal")) { return BOSS_NORMAL; }
        return BOSS_FUNNY;
    }
    // 官服 monsterKeys 池（8 选 3）
    private static final String[] MONSTER_POOL =
            {"CRITIC", "FLY", "DOT", "REFLECTION", "INVISIBLE", "ELEMENT", "TIMES", "REBORN"};


    /** 某房间某阶段已经确认过的 uid（挡客户端 807 重发） */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.Set<String>> CONFIRMED =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 上次对重复确认回包的时间（节流用） */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> LAST_REPLY =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 阶段内的「准备就绪 / 确认」：所有人都确认才推进；重复点击不会重复推送。 */
    /**
     * 单人规程收尾（官方抓包 237 完整时序）：
     * 832 回执之后 → 804 type12 → 802 state=7（scene 空）→ register 上下文 → 802 state=8（scene=对局服地址）
     * → op618(0) 单人房间结束 → 断房连接；客户端随后连 6100/6101 打对局。
     */
    private static void soloStartBattle(ChannelHandlerContext ctx, String teamId, String uid) {
        try {
            pushEvent(teamId, 12, 0, uid);
            com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, 7);
            pushToRoom(teamId);
            ArknightsApplication.LOGGER.info("[autochess][room] 单人：802 state=7 已推 team=" + teamId);
            // 客户端马上要连对局服（singleBattle），先登记本局上下文
            com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.register(teamId);
            com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, 8);
            pushToRoom(teamId);
            ArknightsApplication.LOGGER.info("[autochess][room] 单人：802 state=8（含 scene/对局服地址）已推 team=" + teamId);
            ByteBuf end = Unpooled.buffer(1);
            end.writeByte(0);
            send(ctx, AutoChessProtocol.SINGLE_ROOM_END, end);
            ctx.executor().schedule(() -> {
                try {
                    ctx.close();
                } catch (Exception ignore) {
                }
            }, 800, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][room] soloStartBattle 失败 team=" + teamId, e);
        }
    }

    private static void confirmPhase(String teamId, String uid, int st) {
        long puid;
        try {
            puid = Long.parseLong(uid);
        } catch (Exception e) {
            return;
        }
        // 客户端会把 807 疯狂重发（0.3~2 秒一次），这里用内存缓存挡掉，
        // 否则每次都打 3 条 SQL，既慢又可能把客户端卡住
        String key = teamId + "#" + st;
        java.util.Set<String> seen = CONFIRMED.computeIfAbsent(
                key, k -> java.util.concurrent.ConcurrentHashMap.newKeySet());
        if (!seen.add(uid)) {
            // 客户端点完会一直重发（0.2~2 秒一次），说明它在等回包。
            // 这里节流回一个 802，既给它"已收到"的反馈，又不会变成死循环。
            return;
        }
        boolean already = false;
        int readyN = 0;
        int total = 0;
        try {
            java.util.Map<String, Object> prev =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayer(teamId, puid);
            if (prev != null && prev.get("ready") != null) {
                already = ((Number) prev.get("ready")).intValue() == 1;
            }
            if (!already) {
                com.hypergryph.arknights.core.dao.autochessRoomDao.setReady(teamId, puid, true);
            }
            java.util.List<java.util.Map<String, Object>> ps =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(teamId);
            if (ps != null) {
                total = ps.size();
                for (java.util.Map<String, Object> m : ps) {
                    if (m.get("ready") != null && ((Number) m.get("ready")).intValue() == 1) {
                        readyN++;
                    }
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][room] 阶段确认落库失败", e);
            return;
        }
        ArknightsApplication.LOGGER.info("[autochess][room] 阶段确认 state=" + st + " uid=" + uid
                + " " + readyN + "/" + total + (already ? "（重复点击）" : ""));
        // 逐人发确认事件：禁用/策略阶段用 type=6，编队阶段(state=10)用 type=12
        pushEvent(teamId, (st == 10) ? 12 : 6, 0, uid);
        if (total > 0 && readyN >= total) {
            int next = (st == 5) ? 6 : (st == 6) ? 10 : (st == 10) ? 8 : st;   // 实验：进 8 看客户端是否连 6101
            if (next != st) {
                try {
                    com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, next);
                    clearReady(teamId);
                } catch (Exception ignore) {
                }
                ArknightsApplication.LOGGER.info("[autochess][room] 全员确认 → state=" + next + " team=" + teamId);
                if (next == 8) {
                    // 客户端马上要连 6101，先把本局真实成员/模式登记给对战服
                    com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.register(teamId);
                }
                pushToRoom(teamId);
                // 官服 state=10 之后每个成员一条 804 type=12（编队确认）
                if (next == 10) {
                    try {
                        java.util.List<java.util.Map<String, Object>> ps3 =
                                com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(teamId);
                        if (ps3 != null) {
                            for (java.util.Map<String, Object> m : ps3) {
                                if (m.get("uid") != null) {
                                    pushEvent(teamId, 12, 0, String.valueOf(((Number) m.get("uid")).longValue()));
                                }
                            }
                        }
                    } catch (Exception ignore) {
                    }
                }
            }
            return;
        }
        // 这里【不再推 802】：state=5 的快照里 player.state 恒为 5，
        // 推一次就会把客户端刚显示的 "1/2" 覆盖回 0/2（表现为闪一下又弹回去）。
        // 阶段内只靠 804 type=6 更新计数；推进阶段时才推 802。
    }

    /** 只有当前 state 符合预期才推进，避免过期定时器把阶段乱跳。 */
    private static boolean advanceIf(String teamId, int expect, int next, String label) {
        try {
            java.util.Map<String, Object> rm =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (rm == null || rm.get("state") == null) { return false; }
            int st = ((Number) rm.get("state")).intValue();
            if (st != expect) {
                ArknightsApplication.LOGGER.info("[autochess][room] " + label + " 跳过（当前 state="
                        + st + " 期望 " + expect + "） team=" + teamId);
                return false;
            }
            com.hypergryph.arknights.core.dao.autochessRoomDao.updateState(teamId, next);
            ArknightsApplication.LOGGER.info("[autochess][room] " + label + " → state=" + next + " team=" + teamId);
            if (next == 8) {
                com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.register(teamId);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][room] advanceIf 失败", e);
            return false;
        }
        pushToRoom(teamId);
        return true;
    }

    // 玩家块里的 state 是「阶段枚举」，不是 ready 布尔。官服 218 份 802 实测：
    //   team 1  → player.state ∈ {0 空闲, 1 已准备, 10 已选位}
    //   team 5  → 5    team 6  → 7    team 10 → 11
    //   team 7  → 12   team 8  → 9
    // 之前直接写 ready?1:0，state=5 时客户端读到 0/1 就显示「已就绪」并且不再发确认包。
    private static int playerStateFor(int teamState, boolean ready) {
        switch (teamState) {
            case 4:  return 4;   // 单人规程初始 state=4（官服 237 帧 16：player.state=4）
            case 5:  return 5;
            case 6:  return 7;
            case 10: return 11;
            case 7:  return 12;
            case 8:  return 9;
            default: return ready ? 1 : 0;
        }
    }

    /** 进入 state=5 时清掉所有人的 ready，让"确认禁用"从 0/N 开始计。 */
    private static void clearReady(String teamId) {
        try {
            java.util.List<java.util.Map<String, Object>> ps =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(teamId);
            if (ps == null) { return; }
            for (java.util.Map<String, Object> m : ps) {
                if (m.get("uid") != null) {
                    com.hypergryph.arknights.core.dao.autochessRoomDao.setReady(
                            teamId, ((Number) m.get("uid")).longValue(), false);
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][room] clearReady 失败", e);
        }
    }

    private static void writePlayerBlock(ByteBuf b, String teamId, long playerUid, long now, boolean ready,
                                         String bandId, int teamState,
                                         java.util.List<java.util.List<String>> banGroups,
                                         java.util.Map<String, int[]> bannedOptions, int selectedGroup) {
        com.alibaba.fastjson.JSONObject u = null;
        try {
            u = userJsonCached(playerUid);
        } catch (Exception ignore) {
        }
        com.alibaba.fastjson.JSONObject st = u == null ? null : u.getJSONObject("status");

        String uid = String.valueOf(playerUid);
        String nick = st == null ? null : st.getString("nickName");
        if (nick == null || nick.isEmpty()) { nick = "博士"; }
        String num = st == null ? null : st.getString("nickNumber");
        if (num == null || num.isEmpty() || "-1".equals(num)) { num = "0000"; }

        String avatarType = "ICON";
        String avatar = null;
        if (st != null) {
            com.alibaba.fastjson.JSONObject av = st.getJSONObject("avatar");
            if (av != null) {
                String at = av.getString("type");
                String aid = av.getString("id");
                if (at != null && !at.isEmpty()) { avatarType = at; }
                if (aid != null && !aid.isEmpty()) { avatar = aid; }
            }
            if (avatar == null) {
                String a2 = st.getString("avatarId");
                if (a2 != null && !a2.isEmpty() && !"0".equals(a2)) { avatar = a2; }
            }
        }
        if (avatar == null) { avatar = "avatar_def_10"; }

        String sec = st == null ? "char_002_amiya" : st.getString("secretary");
        String skin = st == null ? "char_002_amiya#1" : st.getString("secretarySkinId");
        int level = st == null ? 1 : st.getIntValue("level");
        String cardSkin = "nc_rhodes_default";
        if (u != null && u.getJSONObject("nameCardStyle") != null
                && u.getJSONObject("nameCardStyle").getJSONObject("skin") != null) {
            String s = u.getJSONObject("nameCardStyle").getJSONObject("skin").getString("selected");
            if (s != null && !s.isEmpty()) { cardSkin = s; }
        }

        AutoChessProtocol.writeStr(b, uid);
        AutoChessProtocol.writeStr(b, nick);
        AutoChessProtocol.writeStr(b, num);
        AutoChessProtocol.writeStr(b, avatarType);
        AutoChessProtocol.writeStr(b, avatar);
        AutoChessProtocol.writeStr(b, sec);
        AutoChessProtocol.writeStr(b, skin);
        b.writeByte(0);                                    // secretarySkinSp
        AutoChessProtocol.writeStr(b, cardSkin);           // nameCardSkinId
        b.writeInt(0);                                     // nameCardSkinTmpl
        // 官服 V3_1_1（237 帧 16/17/23）：未选策略时 bandId 写成空串（旧版本曾写 band_damaztic 默认值）
        String bandStr = bandId == null ? "" : bandId;
        byte[] band = bandStr.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.writeByte(band.length);                          // bandId（u8 长度）
        b.writeBytes(band);
        b.writeInt(level);                                 // level
        // state：阶段枚举，不是 ready 布尔。
        // 策略阶段（6）必须区分「已选/未选」——官服的 7=待选、8=已选；
        // 之前所有人恒为 7，别人就看不到你已经选完了（界面一直 2/3）。
        int pstate = playerStateFor(teamState, ready);
        if (teamState == 6) {
            // 用「库里真实的 bandId 是否为空」判断，不能用写出去的 bandStr（它有默认值）
            boolean picked = bandId != null && !bandId.isEmpty();
            pstate = picked ? 8 : 7;
        }
        b.writeByte(pstate);
        b.writeByte(0);                                    // connState
        b.writeInt((int) now);                             // jointTs
        b.writeInt(0);                                     // medalCount
        b.writeByte(0);                                    // gsChannel
        b.writeByte(teamState >= 5 && selectedGroup >= 0 ? selectedGroup : 0);   // currentOptionId（单人=选中的禁约组）
        // bannedOptions：结构由官服 802 逐字节验证（194/218 份样本可完整解析到帧尾）。
        //   u16 optionN（官服恒为 1）→ 每条 option: u8 flag(0) + u16 unitN + unitN × [u16-len bondId][u16 n][n × u16 chessIdentifier]
        //   optionN=0 时后面不再有 u8 flag（state=1 的样本只有 4 个 0 字节）
        // 上一版少了 "u16 optionN + u8 flag" 这 3 个字节，客户端从此处开始错位 → 禁用界面永远不显示
        if (teamState >= 5 && banGroups != null && !banGroups.isEmpty()) {
            b.writeShort(banGroups.size());                // optionN（单人规程 = 2 组；多人 = 1 组）
            for (int gi = 0; gi < banGroups.size(); gi++) {
                java.util.List<String> grp = banGroups.get(gi);
                // 官服 237 帧 17：两组 flag = (0,1)（选项索引；选中组走 currentOptionId）
                b.writeByte(gi & 0xFF);
                b.writeShort(grp.size());                  // unitN
                for (String bn : grp) {
                    AutoChessProtocol.writeStr(b, bn);
                    int[] ids = bannedOptions == null ? null : bannedOptions.get(bn);
                    if (ids == null) { ids = new int[0]; }
                    b.writeShort(ids.length);
                    for (int id : ids) { b.writeShort(id); }
                }
            }
        } else {
            b.writeShort(0);                               // optionN = 0
        }
        int[] diy = DIY_CHESS.get(diyKey(teamId, String.valueOf(playerUid)));
        if (diy == null || diy.length == 0) {
            b.writeShort(0);                               // diyChessIdentifiers（未选）
        } else {
            b.writeShort(diy.length);
            for (int id : diy) { b.writeShort(id); }
        }
    }

    /** 每玩家自选编队（831 上行）：key = teamId + ":" + uid */
    static final java.util.concurrent.ConcurrentHashMap<String, int[]> DIY_CHESS =
            new java.util.concurrent.ConcurrentHashMap<>();

    static String diyKey(String teamId, String uid) { return teamId + ":" + uid; }

    /**
     * 房间服 831「自选编队」选中的 DIY 棋子 identifier 列表（副本；未选返回空数组）。
     * 供对局服登记上下文时写入 Player.diyChessIdentifiers / rules 商店池。
     */
    public static int[] diyChessIdentifiers(String teamId, long uid) {
        int[] v = DIY_CHESS.get(diyKey(teamId, String.valueOf(uid)));
        return v == null ? new int[0] : v.clone();
    }

    /** 官服 603 之后回的 op=6：u32 0 + u32 ts + u32 0 + u16 0 */
    static ByteBuf sixPayload() {
        ByteBuf p = Unpooled.buffer(14);
        p.writeInt(0);
        p.writeInt((int) (System.currentTimeMillis() / 1000L));
        p.writeInt(0);
        p.writeShort(0);
        return p;
    }

    /** 是否单人规程房（mode_single_*） */
    static boolean isSoloRoom(String teamId) {
        try {
            java.util.Map<String, Object> rm =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            return rm != null && rm.get("modeId") != null
                    && String.valueOf(rm.get("modeId")).startsWith("mode_single_");
        } catch (Exception e) {
            return false;
        }
    }

    /** 房间成员数（810 表头用） */
    static int membersCountFor(String teamId) {
        try {
            java.util.List<java.util.Map<String, Object>> ps =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(teamId);
            return ps == null ? 1 : ps.size();
        } catch (Exception e) {
            return 1;
        }
    }

    /** 账户 user JSON 的短缓存：802 每次推送要给每个玩家查一次库，实测是最大的卡顿来源 */
    private static final java.util.concurrent.ConcurrentHashMap<Long, Object[]> USER_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    static com.alibaba.fastjson.JSONObject userJsonCached(long uid) {
        long nowMs = System.currentTimeMillis();
        Object[] e = USER_CACHE.get(uid);
        if (e != null && nowMs - (Long) e[1] < 3000L) {
            return (com.alibaba.fastjson.JSONObject) e[0];
        }
        com.alibaba.fastjson.JSONObject j = null;
        try {
            java.util.List<com.hypergryph.arknights.core.pojo.Account> accs =
                    com.hypergryph.arknights.core.dao.userDao.queryAccountByUid(uid);
            if (accs != null && !accs.isEmpty()) {
                j = com.alibaba.fastjson.JSONObject.parseObject(accs.get(0).getUser());
            }
        } catch (Exception ignore) {
        }
        if (j != null) {
            USER_CACHE.put(uid, new Object[]{j, nowMs});
        }
        return j;
    }

    /**
     * 玩家名片字段，给对战服（6101）拼 op300 用。
     * 顺序：[nickName, nickNumber, avatarType, avatarId, secretary, secretarySkinId]
     * 取值口径与 802 的 {@link #writePlayerBlock} 保持一致，避免房间列表和战场里显示不一样。
     */
    public static String[] cardOf(long uid) {
        com.alibaba.fastjson.JSONObject u;
        try {
            u = userJsonCached(uid);
        } catch (Exception e) {
            return null;
        }
        com.alibaba.fastjson.JSONObject st = u == null ? null : u.getJSONObject("status");
        String nick = st == null ? null : st.getString("nickName");
        if (nick == null || nick.isEmpty()) { nick = "博士"; }
        String num = st == null ? null : st.getString("nickNumber");
        if (num == null || num.isEmpty() || "-1".equals(num)) { num = "0000"; }

        String avatarType = "ICON";
        String avatar = null;
        if (st != null) {
            com.alibaba.fastjson.JSONObject av = st.getJSONObject("avatar");
            if (av != null) {
                String at = av.getString("type");
                String aid = av.getString("id");
                if (at != null && !at.isEmpty()) { avatarType = at; }
                if (aid != null && !aid.isEmpty()) { avatar = aid; }
            }
            if (avatar == null) {
                String a2 = st.getString("avatarId");
                if (a2 != null && !a2.isEmpty() && !"0".equals(a2)) { avatar = a2; }
            }
        }
        if (avatar == null) { avatar = "avatar_def_10"; }

        String sec = st == null ? "char_002_amiya" : st.getString("secretary");
        if (sec == null || sec.isEmpty()) { sec = "char_002_amiya"; }
        String skin = st == null ? "char_002_amiya#1" : st.getString("secretarySkinId");
        if (skin == null || skin.isEmpty()) { skin = "char_002_amiya#1"; }
        return new String[]{nick, num, avatarType, avatar, sec, skin};
    }

    private static ByteBuf buildSnapshot(String uid, String teamId) {
        ByteBuf b = Unpooled.buffer(512);
        long now = System.currentTimeMillis() / 1000L;

        com.alibaba.fastjson.JSONObject user = null;
        try {
            user = userJsonCached(Long.parseLong(uid));
        } catch (Exception ignore) {
        }
        com.alibaba.fastjson.JSONObject status = user == null ? null : user.getJSONObject("status");
        String nick = status == null ? "博士" : status.getString("nickName");
        if (nick == null || nick.isEmpty()) {
            nick = "博士";
        }
        String nickNum = status == null ? null : status.getString("nickNumber");
        if (nickNum == null || nickNum.isEmpty() || "-1".equals(nickNum)) {
            nickNum = "0000";
        }
        // 头像优先取 status.avatar {type,id}，其次 status.avatarId，最后兜底
        String avatarType = "ICON";
        String avatar = null;
        if (status != null) {
            com.alibaba.fastjson.JSONObject av = status.getJSONObject("avatar");
            if (av != null) {
                String at = av.getString("type");
                String aid = av.getString("id");
                if (at != null && !at.isEmpty()) { avatarType = at; }
                if (aid != null && !aid.isEmpty()) { avatar = aid; }
            }
            if (avatar == null) {
                String aid2 = status.getString("avatarId");
                if (aid2 != null && !aid2.isEmpty() && !"0".equals(aid2)) { avatar = aid2; }
            }
        }
        if (avatar == null) { avatar = "avatar_def_10"; }
        String secretary = status == null ? "char_002_amiya" : status.getString("secretary");
        String secretarySkin = status == null ? "char_002_amiya#1" : status.getString("secretarySkinId");
        int level = status == null ? 1 : status.getIntValue("level");
        String cardSkin = "nc_rhodes_default";
        if (user != null && user.getJSONObject("nameCardStyle") != null
                && user.getJSONObject("nameCardStyle").getJSONObject("skin") != null) {
            String s = user.getJSONObject("nameCardStyle").getJSONObject("skin").getString("selected");
            if (s != null && !s.isEmpty()) {
                cardSkin = s;
            }
        }

        String sceneId = (teamId == null || teamId.isEmpty()) ? "loongling10029" : teamId;
        // 对局服地址：必须是对外可达的 IP（MuMu 里 127.0.0.1 是模拟器自己）
        String ip = "127.0.0.1";
        try {
            com.alibaba.fastjson.JSONObject srv = ArknightsApplication.serverConfig.getJSONObject("server");
            if (srv != null && srv.getString("ip") != null) {
                ip = srv.getString("ip");
            }
        } catch (Exception ignore) {
        }
        // 对局服地址：模拟器里用 127.0.0.1（adb reverse 已把 6101 映射到主机），
        // 用 LAN IP 在 MuMu 的 NAT 下可能连不通
        String addr = ip + ":" + AutoChessProtocol.port("multiServer", 6101);
        // token = 64 位 hex + "-" + 时间戳（对齐官服 175/176 号样本）
        String token = java.util.UUID.randomUUID().toString().replace("-", "")
                + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 32)
                + "-" + now;

        // ===== AutoChessTeamStatus =====
        // state 从库里读：1 空闲 / 5 禁用盟约 / 6 全员准备 / 10 开局准备 / 7 对局中 / 8 结算
        int teamState = 1;
        try {
            java.util.Map<String, Object> rm =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (rm != null && rm.get("state") != null) {
                teamState = ((Number) rm.get("state")).intValue();
            }
            if (teamState <= 0) {
                teamState = 1;      // 0 不是合法状态，兜底成 1（空闲）
            }
        } catch (Exception ignore) {
        }
        // teamStateEndTs：客户端的倒计时读的就是这个字段（不是 brief 里的 roundFinTs）。
        // 所以阶段内必须给「本阶段结束时间」，否则会显示房间 TTL（600s/900s）。
        //   5 = 禁用盟约阶段 120s；6 = 准备阶段 60s；10 = 策略阶段 120s；其余用房间 expireTs
        long endTs = now + 900L;
        try {
            java.util.Map<String, Object> room =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (room != null && room.get("expireTs") != null) {
                endTs = ((Number) room.get("expireTs")).longValue();
            }
        } catch (Exception ignore) {
        }
        if (teamState == 5) {
            endTs = now + 120L;
        } else if (teamState == 6) {
            endTs = now + 60L;
        } else if (teamState == 10) {
            endTs = now + 120L;
        }
        // 房间表里可能存的是活动 id（act3autochess），统一归一成 mode_*
        String roomModeRaw = null;
        try {
            java.util.Map<String, Object> rm0 =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (rm0 != null && rm0.get("modeId") != null) {
                roomModeRaw = String.valueOf(rm0.get("modeId"));
            }
        } catch (Exception ignore) {
        }
        String modeIdHeader = com.hypergryph.arknights.game.autochessBattle
                .AutoChessBattleContext.normMode(roomModeRaw);
        boolean solo = modeIdHeader.startsWith("mode_single_");
        // 对局服：单人也复用已配置/已验证可达的 multiServer（6101，同样监听 6100 以兼容官方单人抓包端口）
        int[] mf = matchFlagsOf(teamId);
        int flag1 = mf[0];   // matchFlag（是否搜索队友）
        int flag2 = mf[1];   // modeRange/matchOpt（搜索队友的模式）
        b.writeLong(endTs);                                // teamStateEndTs
        b.writeByte(teamState);                            // state (AutoChessTeamState)
        b.writeByte(flag1);                                // 头部标志字节 1（= createTeam.matchOpt）
        b.writeByte(flag2);                                // 头部标志字节 2（= createTeam.matchFlag）
        byte[] modeIdBytes = modeIdHeader.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.writeShort(modeIdBytes.length);                  // modeId（u16 长度前缀，与官方 237 帧一致）
        b.writeBytes(modeIdBytes);
        // ownerUid：取房间房主
        long ownerUid = 0L;
        java.util.List<java.util.Map<String, Object>> members = null;
        try {
            java.util.Map<String, Object> room =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (room != null && room.get("ownerUid") != null) {
                ownerUid = ((Number) room.get("ownerUid")).longValue();
            }
            members = com.hypergryph.arknights.core.dao.autochessRoomDao.queryPlayers(teamId);
        } catch (Exception ignore) {
        }
        if (ownerUid == 0L) {
            try { ownerUid = Long.parseLong(uid); } catch (Exception ignore) { }
        }
        AutoChessProtocol.writeStr(b, String.valueOf(ownerUid));   // ownerUid
        // ===== 本局计划（2026-12-19）：V3_1_1 数据驱动、与 6101 Context/规则同源 =====
        // modeId 必须和对局服 op300 下发的完全一致，否则客户端按 802 的模式算禁用数
        // 会和 battle 里查 battleDataDict 用到的模式对不上
        String modeId = com.hypergryph.arknights.game.autochessBattle
                .AutoChessBattleContext.normMode(roomModeRaw);
        com.hypergryph.arknights.game.autochessBattle.AutoChessPlan plan =
                com.hypergryph.arknights.game.autochessBattle.AutoChessPlan.forTeam(teamId, modeId);
        modeId = plan.modeId;
        // 禁用盟约：V3_1_1 多人 1 组（config.bans[difficulty]）；单人规程 2 组（核心二选一 + addon）。
        // 注意：多人只有 option 0，currentOptionId 必须是 0；写默认的 1 会让客户端找不到选项 →
        // 1/3 确认本局信息左侧的「禁用盟约」列表整块空白（单人 2 组才用 0/1）。
        int selectedGroup = solo ? soloGroup(teamId) : 0;
        java.util.List<java.util.List<String>> banGroups = new java.util.ArrayList<>();
        if (teamState >= 5) {
            if (solo && !plan.banOptionGroups.isEmpty()) {
                for (java.util.List<String> g : plan.banOptionGroups) {
                    banGroups.add(new java.util.ArrayList<>(g));
                }
            } else if (!plan.bannedBonds.isEmpty()) {
                banGroups.add(new java.util.ArrayList<>(plan.bannedBonds));
            }
        }
        // monsterKeys：官服 8 选 3，state=1 时为空，state>=5 才有（plan 内确定性生成）
        if (teamState >= 5) {
            b.writeShort(plan.monsterKeys.size());
            for (String mk : plan.monsterKeys) {
                AutoChessProtocol.writeStr(b, mk);
            }
        } else {
            b.writeShort(0);
        }
        // bossId：按 config.modes[mode].bossWeights 加权（funny/normal/hard/abyss 见 V3_1_1 config）
        String bossId = (teamState >= 5) ? plan.bossId : "";
        AutoChessProtocol.writeStr(b, bossId);                     // bossId

        if (members == null || members.isEmpty()) {
            members = new java.util.ArrayList<>();
            java.util.Map<String, Object> self = new java.util.HashMap<>();
            self.put("uid", ownerUid);
            self.put("seatIndex", 1);
            members.add(self);
        }
        b.writeShort(members.size());                              // players 数量
        for (java.util.Map<String, Object> m : members) {
            long puid = ((Number) m.get("uid")).longValue();
            boolean rdy = m.get("ready") != null && ((Number) m.get("ready")).intValue() == 1;
            String bandId = m.get("bandId") == null ? "" : String.valueOf(m.get("bandId"));
            writePlayerBlock(b, teamId, puid, now, rdy, bandId, teamState,
                    banGroups, plan.bannedOptions, selectedGroup);
        }

        // ===== STSceneInfo scene =====
        // 官服新客户端（237 帧 27/30/32）：state=10/7 时 scene 为空，state=8 才带 sceneID/address/token
        if (teamState == 8) {
            AutoChessProtocol.writeStr(b, sceneId);        // sceneID
            AutoChessProtocol.writeStr(b, addr);           // address（官服样本就是 127.0.0.1:6101）
            AutoChessProtocol.writeStr(b, token);          // token（40 位 hex）
        } else {
            // 官服 state=7 的样本里这三个字段全是空串
            AutoChessProtocol.writeStr(b, "");
            AutoChessProtocol.writeStr(b, "");
            AutoChessProtocol.writeStr(b, "");
        }

        // ===== StrategyDecisionBrief =====
        b.writeLong(teamState < 6 ? 0L : now + (teamState == 5 ? 120L : 60L));  // roundFinTs（state<6 时官服为 0）
        b.writeByte(0);                                    // canSkip（0=必须选择，否则客户端会跳过 ban/策略阶段）
        // currUID：轮到谁做策略选择（默认房主）
        // currUID = 当前轮到谁选（官服按随机顺序，选过的不会重复）
        // 取第一个 bandId 还是空的成员；都选完了就用房主
        String currUid = String.valueOf(ownerUid);
        boolean allPicked = true;
        if (teamState < 6) {
            currUid = "";
        } else for (java.util.Map<String, Object> m : members) {
            String bd = m.get("bandId") == null ? "" : String.valueOf(m.get("bandId"));
            if (bd == null || bd.isEmpty()) {
                allPicked = false;
                currUid = String.valueOf(((Number) m.get("uid")).longValue());
                break;
            }
        }
        if (allPicked) {
            currUid = "";        // 所有人都选完了：没有"轮到谁"，否则会弹回第一个人继续选
        }
        AutoChessProtocol.writeStr(b, currUid);            // 3. currUID（StrategyDecisionBrief 只有 4 个字段）
        // 注意：这里原本多写了一个空 str16（= 2 个 0 字节），但元数据里
        // StrategyDecisionBrief = { roundFinTs, canSkip, currUID, choices }，
        // 紧跟 currUID 的应当是 choices 的 u16 计数，多这 2 字节会让整段后移 → 客户端整段作废。
        // choices：[str16 uid][u8 len bandId][u32 idx]
        // 只在选策略/编队阶段(state>=10)下发，房间阶段必须是 0 条
        if (teamState < 6) {
            b.writeShort(0);
            // 新客户端（V3_1_1）：tail 不再有 matchFlag 字节，choices 后直接 stageId
            AutoChessProtocol.writeStr(b, teamState >= 5 ? plan.stageId : "");
            return b;
        }
        // ===== StrategyDecisionBrief.choices =====
        //   StrategyDecisionBrief = { roundFinTs, canSkip, currUID, choices }
        //   元素类是 MsgStrategyChoice = { uid, strategy, passCnt }（客户端日志点名：
        //   解析失败在 MsgStrategyChoice.Read），所以每条是
        //     str16 uid + str16 strategy（未选=空串） + u8 passCnt
        b.writeShort(members.size());                      // 4. choices 计数
        for (java.util.Map<String, Object> m : members) {
            long puid = ((Number) m.get("uid")).longValue();
            String bd = m.get("bandId") == null ? "" : String.valueOf(m.get("bandId"));
            AutoChessProtocol.writeStr(b, String.valueOf(puid));   // uid
            AutoChessProtocol.writeStr(b, bd);                     // strategy（真实策略 id）
            b.writeInt(bd == null || bd.isEmpty() ? 0 : 4);        // passCnt（官服 237：已选策略=4，未选=0）
        }

        // 新客户端（V3_1_1）：tail 不再有 matchFlag 字节，choices 后直接 stageId
        AutoChessProtocol.writeStr(b, plan.stageId);       // 10. stageId（2026-12-19：与 6101/计划同源）

        // 调试：把实际发出的 802 字节打出来，便于和官服样本 diff
        if (teamState >= 1) {
            int n = Math.min(b.readableBytes(), 1600);
            byte[] dump = new byte[n];
            b.getBytes(b.readerIndex(), dump);
            StringBuilder sb = new StringBuilder();
            for (byte x : dump) { sb.append(String.format("%02x", x)); }
            ArknightsApplication.LOGGER.info("[autochess][room] 802(state=" + teamState
                    + ") len=" + b.readableBytes() + " hex=" + sb);
        }

        return b;
    }

    /** 804 玩家事件：官服实测报文 = u8 type + u16 param + u8 len + uid（共 13B）
     *  type=1 成员状态同步（有人准备）  type=6 全员准备完成  type=12 编队确认
     *  客户端「已就位 N/M」就是靠这个刷新的，只推 802 它不会更新。 */
    static void pushEvent(String roomId, int type, int param, String uidStr) {
        if (roomId == null || uidStr == null) { return; }
        ByteBuf p = Unpooled.buffer(16);
        p.writeByte(type);
        p.writeShort(param);
        byte[] ub = uidStr.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        p.writeByte(ub.length);
        p.writeBytes(ub);
        byte[] copy = new byte[p.readableBytes()];
        p.getBytes(p.readerIndex(), copy);
        p.release();
        ChannelGroup g = ROOMS.get(roomId);
        if (g == null) { return; }
        int sent = 0;
        for (var ch : g) {
            ch.writeAndFlush(new Object[]{AutoChessProtocol.PLAYER_EVENT, Unpooled.wrappedBuffer(copy.clone())});
            sent++;
        }
        StringBuilder hx = new StringBuilder();
        for (int i = 0; i < Math.min(copy.length, 24); i++) {
            hx.append(String.format("%02x", copy[i]));
        }
        ArknightsApplication.LOGGER.info("[autochess][room] TX op=804 type=" + type + " → " + sent
                + " 个连接 hex=" + hx);
    }

    private void broadcast(String roomId, int op, ByteBuf payload) {
        if (roomId == null) {
            return;
        }
        ChannelGroup g = ROOMS.get(roomId);
        if (g == null) {
            return;
        }
        byte[] copy = new byte[payload.readableBytes()];
        payload.getBytes(payload.readerIndex(), copy);
        int sent = 0;
        StringBuilder who = new StringBuilder();
        for (var ch : g) {
            if (!ch.isActive()) {
                who.append("[dead:").append(ch.attr(UID_KEY).get()).append(']');
                continue;
            }
            ch.writeAndFlush(new Object[]{op, Unpooled.wrappedBuffer(copy.clone())});
            who.append('[').append(ch.attr(UID_KEY).get()).append(']');
            sent++;
        }
        StringBuilder hx = new StringBuilder();
        for (int i = 0; i < Math.min(copy.length, 24); i++) {
            hx.append(String.format("%02x", copy[i]));
        }
        ArknightsApplication.LOGGER.info("[autochess][room] TX op=" + op + " → " + sent
                + " 个连接 " + who + " hex=" + hx);
        payload.release();
    }
}