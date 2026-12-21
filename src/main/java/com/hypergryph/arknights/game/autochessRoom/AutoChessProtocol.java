package com.hypergryph.arknights.game.autochessRoom;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.nio.charset.StandardCharsets;

/** 卫戍协议 TCP 帧与基础类型。帧: [u32 长度][u32 opcode][payload] */
public final class AutoChessProtocol {

    public static final int HB_C2S = 1;
    public static final int HB_S2C = 2;
    public static final int AUTH = 5;
    public static final int SERVER_TIME = 6;
    public static final int ROOM_CLOSE = 604;
    public static final int EMOTE_C2S = 615;
    public static final int EMOTE_S2C = 616;
    public static final int ROOM_SNAPSHOT = 802;
    public static final int PLAYER_EVENT = 804;
    public static final int READY = 805;
    public static final int START = 807;
    /** V3_1_1 单人规程：选项组选择（C2S，1 字节组号 0/1）/ 回执（S2C，同值） */
    public static final int SINGLE_OPTION = 829;
    public static final int SINGLE_OPTION_ACK = 830;
    /** V3_1_1 单人规程：房间结束通知（S2C，1 字节 0） */
    public static final int SINGLE_ROOM_END = 618;
    /** 多人房：开始搜索/匹配（C2S，空包；AutoChessTeamStartMatchUp） */
    public static final int START_MATCH = 813;
    /** 多人房：搜索队友的模式（C2S 1 字节 opt；S2C 820 回执；AutoChessTeamChangeMatchOption） */
    public static final int CHANGE_MATCH_OPTION = 819;
    public static final int CHANGE_MATCH_OPTION_DN = 820;
    /** 多人房：是否搜索队友（C2S 1 字节 bool；S2C 828 回执；AutoChessTeamChangeMatchFlag） */
    public static final int CHANGE_MATCH_FLAG = 827;
    public static final int CHANGE_MATCH_FLAG_DN = 828;
    public static final int PICK_BAND = 809;
    public static final int BAND_SYNC = 810;
    public static final int IDLE_ACTION = 815;
    public static final int PICK_MODE = 817;
    public static final int MODE_SYNC = 818;
    public static final int KICK = 823;
    public static final int NAME_CARD = 824;
    public static final int FINISH_CONFIRM = 831;
    public static final int FINISH_ACK = 832;
    public static final int ALL_STATE = 300;
    public static final int STEP = 302;
    public static final int BOARD_STATUS = 310;
    public static final int CHANGE_POS = 327;
    public static final int BROADCAST = 328;
    public static final int UNIT_ACTION = 335;
    public static final int CHAR_STATUS = 348;
    public static final int KILL_ENEMY = 371;
    public static final int ROUND_NEXT = 376;
    public static final int SETTLE = 379;

    private AutoChessProtocol() {
    }

    public static ByteBuf frame(int opcode, ByteBuf payload) {
        int len = payload == null ? 0 : payload.readableBytes();
        ByteBuf out = Unpooled.buffer(len + 8);
        out.writeInt(len);
        out.writeInt(opcode);
        if (len > 0) {
            out.writeBytes(payload);
        }
        return out;
    }

    public static String readStr(ByteBuf in) {
        int n = in.readUnsignedShort();
        byte[] b = new byte[n];
        in.readBytes(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    public static void writeStr(ByteBuf out, String s) {
        byte[] b = s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
        out.writeShort(b.length);
        out.writeBytes(b);
    }

    /** 读取 serverConfig 中 server.autochess.<key> */
    public static int port(String key, int def) {
        try {
            JSONObject server = ArknightsApplication.serverConfig.getJSONObject("server");
            if (server == null) {
                return def;
            }
            JSONObject ac = server.getJSONObject("autochess");
            if (ac == null || !ac.containsKey(key)) {
                return def;
            }
            return ac.getIntValue(key);
        } catch (Exception e) {
            return def;
        }
    }
}
