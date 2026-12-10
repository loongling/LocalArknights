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

    /** 最小可用 300：1 名玩家、空编队；回放文件缺失时的兜底 */
    static ByteBuf buildAllState(String uid, String mode, String stage, String boss) {
        ByteBuf p = Unpooled.buffer(256);
        AutoChessProtocol.writeStr(p, mode);
        AutoChessProtocol.writeStr(p, stage);
        AutoChessProtocol.writeStr(p, boss);
        AutoChessProtocol.writeStr(p, "");
        p.writeInt((int) (System.currentTimeMillis() / 1000L));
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
    static final class Replay {
        static final class Data {
            byte[] bytes;
            List<int[]> frames = new ArrayList<>();   // [op, payloadOffset, payloadLen]
            byte[] op300;                            // 模板
            int nPlayers;
            boolean selfCheckOk;
        }

        static final Map<String, Data> CACHE = new ConcurrentHashMap<>();

        static final String F4 = "act3autochess_battle_replay_4p.bin";
        static final String F2 = "act3autochess_battle_replay_2p.bin";
        static final String FOLD = "act3autochess_battle_replay.bin";

        /** 回放搜索路径：配置优先（server.autochess.battleReplayDir），再退回几个默认位置 */
        static List<java.nio.file.Path> searchPaths(String name) {
            List<java.nio.file.Path> out = new ArrayList<>();
            java.nio.file.Path cwd = java.nio.file.Paths.get(System.getProperty("user.dir"));
            try {
                JSONObject server = ArknightsApplication.serverConfig == null ? null
                        : ArknightsApplication.serverConfig.getJSONObject("server");
                JSONObject ac = server == null ? null : server.getJSONObject("autochess");
                String dir = ac == null ? null : ac.getString("battleReplayDir");
                if (dir != null && !dir.isEmpty()) {
                    java.nio.file.Path p = java.nio.file.Paths.get(dir);
                    if (!p.isAbsolute()) {
                        p = cwd.resolve(dir);
                    }
                    out.add(p.resolve(name));
                }
            } catch (Exception ignore) {
            }
            out.add(cwd.resolve("replay").resolve(name));
            out.add(cwd.resolve("..").resolve("replay").resolve(name));
            out.add(cwd.resolve("work").resolve("replay").resolve(name));
            return out;
        }

        static synchronized Data load(String name) {
            Data cached = CACHE.get(name);
            if (cached != null) {
                return cached;
            }
            try {
                java.nio.file.Path p = null;
                List<java.nio.file.Path> tried = searchPaths(name);
                for (java.nio.file.Path cand : tried) {
                    if (java.nio.file.Files.exists(cand)) {
                        p = cand.toRealPath();
                        break;
                    }
                }
                if (p == null) {
                    ArknightsApplication.LOGGER.warn("[autochess][battle] 回放 " + name + " 找不到，试过: " + tried);
                    return null;
                }
                Data d = new Data();
                d.bytes = java.nio.file.Files.readAllBytes(p);
                int i = 0;
                while (i + 8 <= d.bytes.length) {
                    int op = ((d.bytes[i] & 0xff) << 24) | ((d.bytes[i + 1] & 0xff) << 16)
                            | ((d.bytes[i + 2] & 0xff) << 8) | (d.bytes[i + 3] & 0xff);
                    int len = ((d.bytes[i + 4] & 0xff) << 24) | ((d.bytes[i + 5] & 0xff) << 16)
                            | ((d.bytes[i + 6] & 0xff) << 8) | (d.bytes[i + 7] & 0xff);
                    if (len < 0 || i + 8 + len > d.bytes.length) {
                        break;
                    }
                    if (op == AutoChessProtocol.ALL_STATE && d.op300 == null) {
                        d.op300 = java.util.Arrays.copyOfRange(d.bytes, i + 8, i + 8 + len);
                        d.nPlayers = Op300.playerCount(d.op300);
                    }
                    d.frames.add(new int[]{op, i + 8, len});
                    i += 8 + len;
                }
                CACHE.put(name, d);
                boolean ok = Op300.selfCheck(d.op300);
                ArknightsApplication.LOGGER.info("[autochess][battle] 回放已加载: " + p
                        + " 帧数=" + d.frames.size() + " 大小=" + d.bytes.length
                        + " 模板人数=" + d.nPlayers
                        + " op300 语法自检=" + (ok ? "PASS" : "FAIL(改写会错位，已禁用替换)"));
                d.selfCheckOk = ok;
                return d;
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 回放加载失败: " + name, e);
                return null;
            }
        }

        /** 按人数挑回放：2 人局用 2 人局样本，其余用 4 人局样本 */
        static Data pick(int nPlayers, String self) {
            String name = (nPlayers == 2) ? F2 : F4;
            Data d = load(name);
            if (d == null) {
                d = load(FOLD);
                name = FOLD;
            }
            if (d == null) {
                return null;
            }
            if (d.nPlayers > 0 && nPlayers > 0 && d.nPlayers != nPlayers) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 房间 " + nPlayers
                        + " 人，但回放样本是 " + d.nPlayers + " 人（" + name + "），先按样本放（self=" + self + "）");
            }
            return d;
        }

        /**
         * 按 100ms 节奏回放。
         * 跳过：心跳(2)、服务器时间(6)、以及 320/328 —— 这三类里的 320/328 是「请求应答」，
         * 改由 handleReply 针对客户端真实请求即时回，避免用录制时的旧坐标覆盖玩家刚做的操作。
         */
        static void start(ChannelHandlerContext ctx, Data d, String self, AutoChessBattleContext.Ctx bc) {
            if (d == null) {
                return;
            }
            List<int[]> queue = new ArrayList<>();
            for (int[] fr : d.frames) {
                int op = fr[0];
                if (op == AutoChessProtocol.HB_S2C || op == AutoChessProtocol.SERVER_TIME) {
                    continue;
                }
                if (op == 320 || op == AutoChessProtocol.BROADCAST) {
                    continue;
                }
                queue.add(fr);
            }
            byte[] op300 = (!d.selfCheckOk || bc == null) ? d.op300 : Op300.rebuild(d.op300, bc, self);
            ArknightsApplication.LOGGER.info("[autochess][battle] 开始回放 " + queue.size()
                    + " 帧（去掉心跳/320/328），op300 " + (d.op300 == null ? 0 : d.op300.length)
                    + "B → " + (op300 == null ? 0 : op300.length) + "B");
            for (int i = 0; i < queue.size(); i++) {
                int[] fr = queue.get(i);
                long delay = (long) i * 100L;
                ctx.executor().schedule(() -> {
                    if (!ctx.channel().isActive()) {
                        return;
                    }
                    if (fr[0] == AutoChessProtocol.ALL_STATE && op300 != null) {
                        ByteBuf p = Unpooled.buffer(op300.length);
                        p.writeBytes(op300);
                        send(ctx, AutoChessProtocol.ALL_STATE, p);
                        return;
                    }
                    ByteBuf p = Unpooled.buffer(fr[2]);
                    p.writeBytes(d.bytes, fr[1], fr[2]);
                    send(ctx, fr[0], p);
                }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
            }
        }
    }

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
                        Replay.Data d = Replay.pick(want, uid);
                        if (d != null) {
                            Replay.start(ctx, d, uid, bc);
                        } else {
                            send(ctx, AutoChessProtocol.ALL_STATE, buildAllState(uid,
                                    bc == null ? "mode_multi_funny" : bc.modeId,
                                    bc == null ? "act3autochess_m01" : bc.stageId,
                                    bc == null ? "boss_1" : bc.bossId));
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
                    default -> ArknightsApplication.LOGGER.info("[autochess][battle] 单向 op=" + op
                            + " len=" + body.readableBytes());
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
