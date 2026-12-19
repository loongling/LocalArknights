package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONObject;

/**
 * 规则操作结果：{@code ok} + 错误码 + 人读消息 + 变更明细（{@link JSONObject}）。
 *
 * <p>约定：<b>失败不改变状态</b>（规则方法先校验后写入）；{@code changes} 只描述本次实际发生的变更，
 * 供 lead 组装 306/354/328/320/366 等回包（例如 {@code buy} 的 changes 含 price/slot/acquired/merged）。
 * 错误码字符串与上游 {@code shared/constants.js ERR} 对齐（BAD_TARGET / NO_FUNDS / HAND_FULL / BAD_TILE /
 * BOARD_FULL / MAX_LEVEL / WRONG_PHASE / ELIMINATED / SOLD_OUT / STOCK_EXHAUSTED / TEMP_NOT_EMPTY ...）。
 */
public final class AutoChessResult {
    // ── 错误码（与上游 ERR.* 对齐；新增的以 * 标注） ─────────────────────────────
    public static final String OK = "OK";
    public static final String BAD_TARGET = "BAD_TARGET";
    public static final String BAD_TILE = "BAD_TILE";
    public static final String SOLD_OUT = "SOLD_OUT";
    public static final String NO_FUNDS = "NO_FUNDS";
    public static final String HAND_FULL = "HAND_FULL";
    public static final String BOARD_FULL = "BOARD_FULL";
    public static final String MAX_LEVEL = "MAX_LEVEL";
    public static final String WRONG_PHASE = "WRONG_PHASE";
    public static final String ELIMINATED = "ELIMINATED";
    public static final String TEMP_NOT_EMPTY = "TEMP_NOT_EMPTY";
    public static final String STOCK_EXHAUSTED = "STOCK_EXHAUSTED";
    /** 未知/不存在的玩家 uid。 */
    public static final String UNKNOWN_PLAYER = "UNKNOWN_PLAYER";
    /** 未知模式/关卡/棋子/道具/盟约等数据 id。 */
    public static final String UNKNOWN_DATA = "UNKNOWN_DATA";
    /** 对局未初始化 / 已结束 / 回合不匹配。 */
    public static final String NOT_INITIALIZED = "NOT_INITIALIZED";
    public static final String GAME_OVER = "GAME_OVER";
    public static final String ROUND_MISMATCH = "ROUND_MISMATCH";
    /** 重复的 311/313 上报（内容不一致）。 */
    public static final String DUPLICATE_REPORT = "DUPLICATE_REPORT";
    /** 特殊商品（晋升奖励/机变等）不可用或槽位越界。 */
    public static final String SPECIAL_NOT_AVAILABLE = "SPECIAL_NOT_AVAILABLE";
    /** 位置/实例校验失败（instId 不属于该玩家、重复位置、手牌/上阵越界等）。 */
    public static final String INVALID_POSITION = "INVALID_POSITION";
    /** 机变/自选选择：MVP 仅记录/占位，未实现效果。 */
    public static final String NOT_IMPLEMENTED = "NOT_IMPLEMENTED";

    public final boolean ok;
    public final String code;
    public final String message;
    public final JSONObject changes;

    private AutoChessResult(boolean ok, String code, String message, JSONObject changes) {
        this.ok = ok;
        this.code = code == null ? (ok ? OK : "ERROR") : code;
        this.message = message == null ? "" : message;
        this.changes = changes == null ? new JSONObject() : changes;
    }

    public static AutoChessResult ok() {
        return new AutoChessResult(true, OK, "", new JSONObject());
    }

    public static AutoChessResult ok(String code, String message, JSONObject changes) {
        return new AutoChessResult(true, code == null ? OK : code, message, changes);
    }

    public static AutoChessResult ok(JSONObject changes) {
        return new AutoChessResult(true, OK, "", changes);
    }

    public static AutoChessResult fail(String code, String message) {
        return new AutoChessResult(false, code, message, new JSONObject());
    }

    public static AutoChessResult fail(String code, String message, JSONObject changes) {
        return new AutoChessResult(false, code, message, changes);
    }

    /** 取 changes 里的对象字段（链式赋值用）；不存在则创建。 */
    public JSONObject changeObject(String key) {
        JSONObject o = changes.getJSONObject(key);
        if (o == null) {
            o = new JSONObject();
            changes.put(key, o);
        }
        return o;
    }

    public AutoChessResult put(String key, Object value) {
        changes.put(key, value);
        return this;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        o.put("ok", ok);
        o.put("code", code);
        o.put("message", message);
        o.put("changes", changes);
        return o;
    }

    @Override
    public String toString() {
        return "AutoChessResult{" + (ok ? "ok" : "FAIL") + " code=" + code
                + (message.isEmpty() ? "" : " msg=" + message) + " changes=" + changes + "}";
    }
}
