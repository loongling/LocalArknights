package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 棋盘坐标 / 手牌槽编码 / 可部署格判定。
 *
 * <p><b>编码</b>（与任务约定、给定仓库 {@code protocol.py} 一致）：
 * <ul>
 *   <li>棋盘格：{@code position = (row << 16) + col}（row 高 16 位，col 低 16 位）；{@code row ∈ 9..12}，{@code col ∈ 2..10}。</li>
 *   <li>手牌/装备区/临时位：{@code position <= 0}，约定 {@code position = -slotIndex}；槽位 0..9 为常规手牌
 *       （规程 equipHand 时装备占 0..4 的装备行），-10..-14 为隐藏暂存。即 {@code slotIndex = -position}。</li>
 * </ul>
 * <b>[ASSUMED]</b>：客户端 327 对“手牌格”的实际编码（0..-9 / -10..-14 的映射方向）尚未由抓包逐字节钉死；
 * 这里用自洽编码 {@code slot = -position}，往返一致。若 ac-proto 实机确认不同（例如 0 是最右格），只需改
 * {@link #handIndex(int)} / {@link #encodeHand(int)} 两个函数，其余逻辑无需动；lead 也可直接按抓包值调用
 * {@code movePositions} 的特化重载。
 *
 * <p><b>方向</b>：{@code Torappu.Direction}：0=UP, 1=RIGHT, 2=DOWN, 3=LEFT；默认 RIGHT(1)。
 */
public final class AutoChessPositions {
    private AutoChessPositions() {
    }

    // ── 棋盘区域（自己的半场；行 9..12，列 2..10） ─────────────────────────────
    public static final int FIELD_ROW0 = 9;
    public static final int FIELD_ROW1 = 12;
    public static final int FIELD_COL0 = 2;
    public static final int FIELD_COL1 = 10;
    /** 老板面：自己半场在关卡 19 行的第 2..5 行（board row = boss row + 7）；右半场列镜像 col → 20 - col。 */
    public static final int BOARD_ROWS_ABOVE_BOSS = 7;
    public static final int BOSS_MIRROR_COL = 20;

    public static final int DIR_UP = 0;
    public static final int DIR_RIGHT = 1;
    public static final int DIR_DOWN = 2;
    public static final int DIR_LEFT = 3;
    public static final int DEFAULT_DIR = DIR_RIGHT;
    public static final String[] DIR_NAMES = {"UP", "RIGHT", "DOWN", "LEFT"};

    /** 手牌可见槽位数（规程：常规手牌 10；装备区 5 = temp 0..4）。 */
    public static final int HAND_SIZE = 10;
    public static final int TEMP_VISIBLE_SIZE = 5;
    /** 手牌编码上界（0..-9 常规；-10..-14 暂存）。 */
    public static final int HAND_POS_MIN = -14;

    // ── 坐标编解码 ────────────────────────────────────────────────────────────

    public static int encodeBoard(int row, int col) {
        return ((row & 0xFFFF) << 16) | (col & 0xFFFF);
    }

    public static int rowOf(int position) {
        return position >> 16;
    }

    public static int colOf(int position) {
        return position & 0xFFFF;
    }

    /** position 是否指向棋盘格（正数）。手牌/装备/暂存槽为非正数。 */
    public static boolean isBoardPosition(int position) {
        return position > 0;
    }

    /**
     * 非正 position → 槽位下标（0..14）。约定 {@code slot = -position}。
     * 0 → 槽 0；-1 → 槽 1；…；-9 → 槽 9（常规手牌）；-10..-14 → 暂存/隐藏位。
     */
    public static int handIndex(int position) {
        return -position;
    }

    /** 槽位下标 → 手牌编码（{@code -slot}）。 */
    public static int encodeHand(int slotIndex) {
        return -slotIndex;
    }

    /**
     * 2026-12-19 真机修正：客户端 327/302 f7 的**己方半场坐标 = 关卡原始行 2..5（+高台行 1）**，
     * 列 3..8（左半场）或 11..16（右半场）——即 stages.json 的 {@code deployTiles.bossLeft/bossRight}
     * 原始坐标（046 4p：rows 2..5/cols 3..8；V3_1_1 真机 2p：rows 3..5/cols 4..8）。旧实现只认
     * `normal` 行 9..12（把 bossLeft 映射为 +7 后的棋盘行）→ 真机 327 全部 `位置越界` 被拒。
     * 兼容旧测试/旧坐标：仍接受 normal 行 9..12 × 列 2..10。
     */
    public static boolean inField(int row, int col) {
        if (row >= 1 && row <= 5 && ((col >= 3 && col <= 8) || (col >= 11 && col <= 16))) {
            return true;
        }
        return row >= FIELD_ROW0 && row <= FIELD_ROW1 && col >= FIELD_COL0 && col <= FIELD_COL1;
    }

    /**
     * 2026-12-19：客户端实际棋盘坐标的可部署表（与客户端同源）：
     * 直接合并 {@code deployTiles.{normal,bossLeft,bossRight}} 的原始 {@code melee}/{@code rangedOnly} 坐标
     * （stages.json 里 bossLeft/bossRight 已是**原始行列**，无需 +7 / 镜像），再按 devices 套用
     * crate/mound 移除、platform→ranged、waterPlatform→melee；{@code changedByDevices} 中未映射格补为 melee。
     * 结果覆盖：己方半场 rows 1..5 × cols 3..8 / 11..16（真机）与 rows 9..12 × cols 2..10（旧坐标）。
     */
    public static Map<String, String> buildDeployMapRaw(JSONObject stage) {
        Map<String, String> map = new HashMap<>();
        if (stage == null) {
            return map;
        }
        JSONObject dt = stage.getJSONObject("deployTiles");
        if (dt != null) {
            String[] fields = {"normal", "bossLeft", "bossRight"};
            for (String f : fields) {
                JSONObject fo = dt.getJSONObject(f);
                if (fo == null) {
                    continue;
                }
                addTiles(map, fo.getJSONArray("melee"), "melee");
                addTiles(map, fo.getJSONArray("rangedOnly"), "ranged");
            }
            // devices 可改变格子：按原始坐标套用（pos 即关卡原始行列）
            JSONArray devices = stage.getJSONArray("devices");
            if (devices != null) {
                for (int i = 0; i < devices.size(); i++) {
                    JSONObject d = devices.getJSONObject(i);
                    if (d == null) {
                        continue;
                    }
                    JSONArray pos = d.getJSONArray("pos");
                    if (pos == null || pos.size() < 2) {
                        continue;
                    }
                    int r = pos.getIntValue(0), c = pos.getIntValue(1);
                    if (!inField(r, c)) {
                        continue;
                    }
                    boolean active;
                    if (d.containsKey("active") && d.get("active") instanceof Boolean) {
                        active = d.getBooleanValue("active");
                    } else {
                        active = !d.getBooleanValue("hidden");
                    }
                    if (!active) {
                        continue;
                    }
                    String role = d.getString("role");
                    String k = tileKey(r, c);
                    if ("crate".equals(role) || "mound".equals(role)) {
                        map.remove(k);
                    } else if ("platform".equals(role)) {
                        map.put(k, "ranged");
                    } else if ("waterPlatform".equals(role)) {
                        map.put(k, "melee");
                    }
                }
            }
            // changedByDevices 仅作参考：devices 已按 role 处理（crate/mound 移除、platform/waterPlatform 改写）；
            // 不再兜底补 melee，避免把被移除的格重新加回可部署表。
        }
        return map;
    }

    private static void addTiles(Map<String, String> map, JSONArray arr, String cls) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JSONArray rc = arr.getJSONArray(i);
            if (rc == null || rc.size() < 2) {
                continue;
            }
            int r = rc.getIntValue(0), c = rc.getIntValue(1);
            map.put(tileKey(r, c), cls);
        }
    }

    public static String tileKey(int row, int col) {
        return row + "," + col;
    }

    public static int[] parseTileKey(String key) {
        int i = key.indexOf(',');
        if (i < 0) {
            return new int[]{Integer.parseInt(key), -1};
        }
        return new int[]{Integer.parseInt(key.substring(0, i)), Integer.parseInt(key.substring(i + 1))};
    }

    /** 方向名（0..3 → UP/RIGHT/DOWN/LEFT；越界回退 RIGHT）。 */
    public static String dirName(int dir) {
        return dir >= 0 && dir < DIR_NAMES.length ? DIR_NAMES[dir] : "RIGHT";
    }

    /** 方向名 → 码（大小写不敏感；非法 → 默认 RIGHT）。 */
    public static int dirCode(String name) {
        if (name != null) {
            for (int i = 0; i < DIR_NAMES.length; i++) {
                if (DIR_NAMES[i].equalsIgnoreCase(name.trim())) {
                    return i;
                }
            }
        }
        return DEFAULT_DIR;
    }

    public static int normDir(int dir) {
        return dir >= 0 && dir <= 3 ? dir : DEFAULT_DIR;
    }

    // ── 可部署格（deploy map） ─────────────────────────────────────────────────

    /** 棋盘格 → 'melee' | 'ranged'（不可部署的不入表）。 */
    public static Map<String, String> buildDeployMap(JSONObject stage) {
        return buildDeployMap(stage, "normal");
    }

    /**
     * 由 stages.json 的关卡布局算可部署格。field：{@code normal} | {@code bossL} | {@code bossR}。
     * 规则（对上游 board.js 的重写）：LOW + buildable ALL/MELEE → melee；HIGH + buildable ALL/RANGED 或
     * LOW + buildable RANGED → ranged；其余不可部署。设备：crate/mound 移除、platform → ranged、
     * waterPlatform → melee。stage 为 null 时退化为“除第 9 列外全部近战位”。
     */
    public static Map<String, String> buildDeployMap(JSONObject stage, String field) {
        Map<String, String> map = new HashMap<>();
        String f = "bossL".equals(field) || "bossR".equals(field) ? field : "normal";
        String[] rows = null;
        JSONObject legend = null;
        if (stage != null) {
            JSONArray ra = stage.getJSONArray("rows");
            if (ra != null) {
                rows = new String[ra.size()];
                for (int i = 0; i < ra.size(); i++) {
                    rows[i] = ra.getString(i);
                }
            }
            legend = stage.getJSONObject("tiles");
        }
        for (int r = FIELD_ROW0; r <= FIELD_ROW1; r++) {
            for (int c = FIELD_COL0; c <= FIELD_COL1; c++) {
                int[] st = fieldTile(f, r, c);
                String cls = null;
                if (rows == null) {
                    if (stage == null) {
                        cls = c == 9 ? null : "melee";
                    }
                } else {
                    String line = st[0] >= 0 && st[0] < rows.length ? rows[st[0]] : null;
                    if (line != null && st[1] >= 0 && st[1] < line.length()) {
                        String g = String.valueOf(line.charAt(st[1]));
                        JSONObject t = legend != null ? legend.getJSONObject(g) : null;
                        if (t != null) {
                            String b = t.getString("buildable");
                            String h = t.getString("height");
                            if ("LOW".equals(h) && ("ALL".equals(b) || "MELEE".equals(b))) {
                                cls = "melee";
                            } else if (("HIGH".equals(h) && ("ALL".equals(b) || "RANGED".equals(b)))
                                    || ("LOW".equals(h) && "RANGED".equals(b))) {
                                cls = "ranged";
                            }
                        }
                    }
                }
                if (cls != null) {
                    map.put(tileKey(r, c), cls);
                }
            }
        }
        if (stage != null) {
            JSONArray devices = stage.getJSONArray("devices");
            if (devices != null) {
                for (int i = 0; i < devices.size(); i++) {
                    JSONObject d = devices.getJSONObject(i);
                    if (d == null) {
                        continue;
                    }
                    JSONArray pos = d.getJSONArray("pos");
                    if (pos == null || pos.size() < 2) {
                        continue;
                    }
                    int[] bt = boardTileOf(f, pos.getIntValue(0), pos.getIntValue(1));
                    int r = bt[0], c = bt[1];
                    if (!inField(r, c)) {
                        continue;
                    }
                    boolean active;
                    if (d.containsKey("active") && d.get("active") instanceof Boolean) {
                        active = d.getBooleanValue("active");
                    } else {
                        active = !d.getBooleanValue("hidden");
                    }
                    if (!active) {
                        continue;
                    }
                    String role = d.getString("role");
                    String k = tileKey(r, c);
                    if ("crate".equals(role) || "mound".equals(role)) {
                        map.remove(k);
                    } else if ("platform".equals(role)) {
                        map.put(k, "ranged");
                    } else if ("waterPlatform".equals(role)) {
                        map.put(k, "melee");
                    }
                }
            }
        }
        return map;
    }

    /** 棋盘格 → 关卡格（field: normal / bossL / bossR）。 */
    public static int[] fieldTile(String field, int r, int c) {
        if ("bossL".equals(field)) {
            return new int[]{r - BOARD_ROWS_ABOVE_BOSS, c};
        }
        if ("bossR".equals(field)) {
            return new int[]{r - BOARD_ROWS_ABOVE_BOSS, BOSS_MIRROR_COL - c};
        }
        return new int[]{r, c};
    }

    /** 关卡格 → 棋盘格。 */
    public static int[] boardTileOf(String field, int r, int c) {
        if ("bossL".equals(field)) {
            return new int[]{r + BOARD_ROWS_ABOVE_BOSS, c};
        }
        if ("bossR".equals(field)) {
            return new int[]{r + BOARD_ROWS_ABOVE_BOSS, BOSS_MIRROR_COL - c};
        }
        return new int[]{r, c};
    }

    /**
     * 棋子/装置的部署位类：{@code melee} | {@code ranged} | {@code all} | {@code high}。
     * 取 {@code position} 字段：MELEE → melee；RANGED/其它 → all（可站近战位与高台）；令牌 rangedTilesOnly → high。
     * <b>[ASSUMED/P1]</b>：「可以放置于远程位」的近战干员（钩索师/推击手分支）未按特质放宽，按 MELEE 处理。
     */
    public static String positionClass(JSONObject rec) {
        if (rec == null) {
            return "all";
        }
        if (rec.getBooleanValue("rangedTilesOnly")) {
            return "high";
        }
        String p = rec.getString("position");
        if (p == null) {
            return "all";
        }
        p = p.toUpperCase();
        if ("MELEE".equals(p)) {
            return "melee";
        }
        if ("RANGED".equals(p)) {
            return "all";
        }
        return "all";
    }

    /** 该类单位能否站在 (r, c)（map 来自 {@link #buildDeployMap}）。 */
    public static boolean canPlace(Map<String, String> map, String posClass, int r, int c) {
        if (!inField(r, c)) {
            return false;
        }
        String cls = map.get(tileKey(r, c));
        if (cls == null) {
            return false;
        }
        if ("melee".equals(posClass)) {
            return "melee".equals(cls);
        }
        if ("high".equals(posClass)) {
            return "ranged".equals(cls);
        }
        return true; // ranged / all
    }

    // ── 槽位辅助 ─────────────────────────────────────────────────────────────

    /** 从右往左找第一个空槽（对应上游 freeSlot：下标大的优先），无空位返回 -1。 */
    public static int freeSlot(Object[] arr) {
        if (arr == null) {
            return -1;
        }
        for (int i = arr.length - 1; i >= 0; i--) {
            if (arr[i] == null) {
                return i;
            }
        }
        return -1;
    }

    /** 棋盘阅读序排序：行大在前（row desc），同列从左到右（col asc）。 */
    public static int compareReadingOrder(int r1, int c1, int r2, int c2) {
        if (r1 != r2) {
            return Integer.compare(r2, r1);
        }
        return Integer.compare(c1, c2);
    }

    /** 合并落点顺序（对应上游 mergeTile）：列小优先（左列先），同列行大优先。 */
    public static int compareDeployOrder(int r1, int c1, int r2, int c2) {
        if (c1 != c2) {
            return Integer.compare(c1, c2);
        }
        return Integer.compare(r2, r1);
    }

    // ── 327/328 PosUnit DTO ───────────────────────────────────────────────────

    /**
     * {@code AutoChessBattleChessPosUnitInfo}（10B，与 {@code AutoChessBattleFrames.PosUnit} 同构）：
     * {@code instId u32 | position i32 | direction u8 | chessType u8}。
     * lead 可直接把 Frames.PosUnit 转成此对象，或使用 {@link #fromFrames(List)}。
     */
    public static final class PosUnit {
        public int instId;
        /** 棋盘格：{@code (row<<16)+col}；手牌/装备/暂存：{@code <=0}（{@code slot = -position}）。 */
        public int position;
        /** 0=UP,1=RIGHT,2=DOWN,3=LEFT。 */
        public int direction = DEFAULT_DIR;
        /** 0=CHAR(干员), 1=EQUIP(装备), 3=TOKEN；本引擎的棋子统一 0。 */
        public int chessType = 0;

        public PosUnit() {
        }

        public PosUnit(int instId, int position) {
            this(instId, position, DEFAULT_DIR, 0);
        }

        public PosUnit(int instId, int position, int direction, int chessType) {
            this.instId = instId;
            this.position = position;
            this.direction = direction;
            this.chessType = chessType;
        }

        public PosUnit copy() {
            return new PosUnit(instId, position, direction, chessType);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("instId", instId);
            o.put("position", position);
            o.put("direction", direction);
            o.put("chessType", chessType);
            return o;
        }

        public static PosUnit fromJson(JSONObject o) {
            PosUnit p = new PosUnit();
            p.instId = o.getIntValue("instId");
            p.position = o.getIntValue("position");
            p.direction = o.containsKey("direction") ? o.getIntValue("direction") : DEFAULT_DIR;
            p.chessType = o.containsKey("chessType") ? o.getIntValue("chessType") : 0;
            return p;
        }

        @Override
        public String toString() {
            return "PosUnit{inst=" + instId + ",pos=" + position + ",dir=" + direction + ",type=" + chessType + "}";
        }
    }

    /**
     * 便捷解析：从 327 正文（已去掉帧头）里读 {@code u8 deployCount | u8 0 | u8 n | n×PosUnit(10B)}，
     * 返回 PosUnit 列表（按大端字节序；与本地 302 帧一致）。lead 若已在 Frames 解析，可直接用自身结果。
     */
    public static List<PosUnit> parse327(byte[] payload) {
        List<PosUnit> out = new ArrayList<>();
        if (payload == null || payload.length < 3) {
            return out;
        }
        int n = payload[2] & 0xFF;
        int off = 3;
        for (int i = 0; i < n && off + 10 <= payload.length; i++, off += 10) {
            int instId = readInt(payload, off);
            int position = readInt(payload, off + 4);
            int direction = payload[off + 8] & 0xFF;
            int chessType = payload[off + 9] & 0xFF;
            out.add(new PosUnit(instId, position, direction, chessType));
        }
        return out;
    }

    private static int readInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    /**
     * 把 327 的 PosUnit 列表做<strong>基础结构校验</strong>（instId 唯一、棋盘目标格不重复、手牌槽 0..14、方向 0..3）。
     * 归属/地块合法性/部署上限/槽位占用由 {@code AutoChessRules.movePositions} 校验（越界行/列会得到 BAD_TILE；
     * 手牌槽的“同容器冲突”也由那里按棋子/装备分别判定——规程 equipHand 时干员手牌与装备行是两套槽，可同序号）。
     *
     * <p>2026-12-22 真机：部分干员带召唤物（TOKEN，chessType=3）时，客户端 327 会在同一 instId 上同时报
     * CHAR(0)（干员新站位）与 TOKEN(3)（召唤物位置，常见 pos=0/h0）；旧实现把 instId 当全局唯一 →
     * `duplicate instId 24` 直接拒绝 → 表现为「有些干员放不上去」。本引擎不建模 TOKEN，这里忽略 TOKEN 条目；
     * 其余条目按 (instId, chessType) 去重（同一实体类型重复仍报错），CHAR+EQUIP 同 instId 由 movePositions 选匹配项。
     * 返回错误文本或 null。
     */
    public static String validatePosUnits(List<PosUnit> units) {
        if (units == null) {
            return "null units";
        }
        Set<String> seenInst = new HashSet<>();
        Set<String> seenTiles = new HashSet<>();
        for (PosUnit u : units) {
            if (u == null) {
                return "null unit";
            }
            if (u.chessType == 3) {
                continue;                       // TOKEN（召唤物）：不建模、不占格、不参与唯一性校验
            }
            if (!seenInst.add(u.instId + ":" + u.chessType)) {
                return "duplicate instId " + u.instId;
            }
            if (u.direction < 0 || u.direction > 3) {
                return "bad direction " + u.direction + " for inst " + u.instId;
            }
            if (u.position > 0) {
                int r = rowOf(u.position), c = colOf(u.position);
                if (!seenTiles.add(tileKey(r, c))) {
                    return "duplicate tile (" + r + "," + c + ")";
                }
            } else {
                int slot = handIndex(u.position);
                if (slot < 0 || slot > 14) {
                    return "bad hand slot " + u.position + " for inst " + u.instId;
                }
            }
        }
        return null;
    }
}
