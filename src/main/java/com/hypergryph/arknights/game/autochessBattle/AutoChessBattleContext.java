package com.hypergryph.arknights.game.autochessBattle;

import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.autochessRoomDao;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 对战服（6101）要用的「本局真实数据」：房间成员名片 + 模式/关卡/Boss。
 *
 * 由房间服在进入 state=8（客户端开始连 6101）时 {@link #register(String)} 落进来，
 * 对战服在 AUTH(5) 时按 uid 反查。同一 JVM，直接内存共享。
 *
 * 之前对战服是「盲放抓包」，op300 里的玩家 uid/昵称/头像全是录制那局的，
 * 客户端认不出自己是谁；这里把真实名片替换进去。
 */
public final class AutoChessBattleContext {

    /**
     * 把房间表里的 modeId 归一成客户端认识的 {@code mode_*}。
     *
     * <p>房间表里存的是活动 id（{@code act3autochess}），客户端拿它去查
     * {@code activity.AUTOCHESS.act3autochess.battleDataDict[<modeId>]} 会报
     * 「Invalid battleDataDict for mode :act3autochess」（客户端日志实测），
     * 所以下发前必须转成真实的模式 id。
     */
    public static String normMode(String modeId) {
        if (modeId == null || modeId.trim().isEmpty()) {
            return "mode_multi_funny";
        }
        String m = modeId.trim();
        if (m.startsWith("mode_")) {
            return m;
        }
        // 活动 id / 其它脏值：按人数兜底到多人普通（2 人房用 funny 更稳）
        return "mode_multi_funny";
    }

    /** 一名玩家的名片字段（全部是 802/300 里能直接用的原始字符串） */
    public static final class Player {
        public long uid;
        public String uidStr;
        public String nick = "龙灵";
        public String num = "1029";
        public String avatarType = "ICON";
        public String avatar = "avatar_def_10";
        public String secretary = "char_002_amiya";
        public String skin = "char_002_amiya#1";
        public String bandId = "";
        /** op302 玩家块字段：目标生命值（PRTS 初始 18~28）、商店等级、是否已淘汰 */
        public int hp = 25;
        public int shopLv = 1;
        public boolean dead = false;

        /** 该玩家拥有的干员 id 集合（棋子池来源，register 时从存档填充） */
        public java.util.Set<String> ownedCharIds = new java.util.HashSet<>();
    }

    /** 一局的对战上下文 */
    public static final class Ctx {
        public String teamId;
        public String modeId = "mode_multi_funny";
        public String stageId = "act3autochess_m01";
        public String bossId = "";
        /** 2026-12-19：开局计划（模式/难度/地图/Boss/禁用盟约/被禁棋子/种子）——802/300/规则同源 */
        public AutoChessPlan plan;
        public String hiddenBossId = "";
        public String difficulty = "FUNNY";
        public final List<String> bannedBonds = new ArrayList<>();
        public final java.util.Set<String> bannedChess = new java.util.HashSet<>();
        public final java.util.Set<String> inactiveEnemyKeys = new java.util.HashSet<>();
        /** 对局号与地图种子：来自 autochessBattle 表（无行时用计划值），op300 的 stageSeed 字段用它 */
        public String sceneId;
        public int stageSeed;
        public final List<Player> players = new ArrayList<>();
    }

    private static final Map<String, Ctx> BY_TEAM = new ConcurrentHashMap<>();
    private static final Map<Long, Ctx> BY_UID = new ConcurrentHashMap<>();

    private AutoChessBattleContext() {
    }

    /** 房间服进入 state=8 时调用：从库里读出本局成员与模式，登记到对战服 */
    public static void register(String teamId) {
        if (teamId == null) {
            return;
        }
        try {
            Map<String, Object> room = autochessRoomDao.queryRoom(teamId);
            Ctx ctx = new Ctx();
            ctx.teamId = teamId;
            if (room != null) {
                Object m = room.get("modeId");
                if (m != null && !String.valueOf(m).isEmpty()) {
                    ctx.modeId = normMode(String.valueOf(m));
                }
                Object s = room.get("stageId");
                if (s != null && !String.valueOf(s).isEmpty()) {
                    ctx.stageId = String.valueOf(s);
                }
                Object b = room.get("bossId");
                if (b != null) {
                    ctx.bossId = String.valueOf(b);
                }
            }
            // 2026-12-19：按 teamId + 真实模式算开局计划（与 RoomServer 802 同源、确定性）
            AutoChessPlan plan = AutoChessPlan.forTeam(teamId, ctx.modeId);
            ctx.plan = plan;
            ctx.modeId = plan.modeId;
            ctx.difficulty = plan.difficulty;
            ctx.stageId = plan.stageId;
            ctx.bossId = plan.bossId;
            ctx.hiddenBossId = plan.hiddenBossId;
            ctx.stageSeed = plan.stageSeed;
            ctx.sceneId = teamId;
            ctx.bannedBonds.addAll(plan.bannedBonds);
            ctx.bannedChess.addAll(plan.bannedChess);
            ctx.inactiveEnemyKeys.addAll(plan.inactiveEnemyKeys);
            // 对局号与地图种子在 autochessBattle 表（若已建行则以它为准），用于 op300 的 stageSeed
            try {
                Map<String, Object> battle =
                        com.hypergryph.arknights.core.dao.autochessBattleDao.queryByTeam(teamId);
                if (battle != null) {
                    Object sc = battle.get("sceneId");
                    if (sc != null && !String.valueOf(sc).isEmpty()) {
                        ctx.sceneId = String.valueOf(sc);
                    }
                    Object seed = battle.get("stageSeed");
                    if (seed instanceof Number && ((Number) seed).intValue() != 0) {
                        ctx.stageSeed = ((Number) seed).intValue();
                    }
                    Object sm = battle.get("stageId");
                    if (sm != null && !String.valueOf(sm).isEmpty()) {
                        ctx.stageId = String.valueOf(sm);
                    }
                    Object bm = battle.get("bossId");
                    if (bm != null && !String.valueOf(bm).isEmpty()) {
                        ctx.bossId = String.valueOf(bm);
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][battle] 读对局种子失败 team=" + teamId);
            }
            List<Map<String, Object>> rows = autochessRoomDao.queryPlayers(teamId);
            if (rows != null) {
                for (Map<String, Object> r : rows) {
                    if (r.get("uid") == null) {
                        continue;
                    }
                    long uid = ((Number) r.get("uid")).longValue();
                    Player p = new Player();
                    p.uid = uid;
                    p.uidStr = String.valueOf(uid);
                    Object band = r.get("bandId");
                    p.bandId = band == null ? "" : String.valueOf(band);
                    fillCard(p);
                    // 盟约决定初始血量
                    p.hp = com.hypergryph.arknights.game.autochessBattle.Op300.bandHp(p.bandId);
                    fillOwnedChars(p);
                    ctx.players.add(p);
                }
            }
            BY_TEAM.put(teamId, ctx);
            for (Player p : ctx.players) {
                BY_UID.put(p.uid, ctx);
            }
            StringBuilder sb = new StringBuilder();
            for (Player p : ctx.players) {
                sb.append('[').append(p.uidStr).append(' ').append(p.nick)
                        .append(" band=").append(p.bandId).append(']');
            }
            ArknightsApplication.LOGGER.info("[autochess][battle] 登记本局上下文 team=" + teamId
                    + " mode=" + ctx.modeId + " stage=" + ctx.stageId + " boss=" + ctx.bossId
                    + " scene=" + ctx.sceneId + " seed=" + ctx.stageSeed
                    + " 玩家=" + ctx.players.size() + " " + sb);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 登记本局上下文失败 team=" + teamId, e);
        }
    }

    private static void fillCard(Player p) {
        String[] c = com.hypergryph.arknights.game.autochessRoom.RoomServer.cardOf(p.uid);
        if (c == null) {
            return;
        }
        if (c[0] != null && !c[0].isEmpty()) { p.nick = c[0]; }
        if (c[1] != null && !c[1].isEmpty() && !"-1".equals(c[1])) { p.num = c[1]; }
        if (c[2] != null && !c[2].isEmpty()) { p.avatarType = c[2]; }
        if (c[3] != null && !c[3].isEmpty() && !"0".equals(c[3])) { p.avatar = c[3]; }
        if (c[4] != null && !c[4].isEmpty()) { p.secretary = c[4]; }
        if (c[5] != null && !c[5].isEmpty()) { p.skin = c[5]; }
    }

    /** 从存档里取出该玩家拥有的干员 id（棋子池用） */
    private static void fillOwnedChars(Player p) {
        try {
            String json = com.hypergryph.arknights.core.dao.userDao.queryUserJsonByUid(p.uid);
            if (json == null || json.isEmpty()) {
                return;
            }
            com.alibaba.fastjson.JSONObject user =
                    com.alibaba.fastjson.JSON.parseObject(json);
            com.alibaba.fastjson.JSONObject troop =
                    user == null ? null : user.getJSONObject("troop");
            com.alibaba.fastjson.JSONObject chars =
                    troop == null ? null : troop.getJSONObject("chars");
            if (chars == null) {
                return;
            }
            for (String inst : chars.keySet()) {
                com.alibaba.fastjson.JSONObject c = chars.getJSONObject(inst);
                String cid = c == null ? null : c.getString("charId");
                if (cid != null && !cid.isEmpty()) {
                    p.ownedCharIds.add(cid);
                }
            }
            ArknightsApplication.LOGGER.info("[autochess][battle] 玩家 {} 拥有干员 {} 个",
                    p.uidStr, p.ownedCharIds.size());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 读取玩家干员失败 uid="
                    + p.uidStr + ": " + e);
        }
    }

    /** 按 uid 找本局上下文；找不到说明房间数据没登记（比如服重启过） */
    public static Ctx byUid(long uid) {
        return BY_UID.get(uid);
    }

    /** 缓存里没有就去库里反查一次（服重启后也能接上），成功则顺手登记整间房 */
    public static Ctx resolve(long uid) {
        Ctx c = BY_UID.get(uid);
        if (c != null) {
            return c;
        }
        try {
            String teamId = autochessRoomDao.findTeamByUid(uid);
            if (teamId != null) {
                ArknightsApplication.LOGGER.info("[autochess][battle] 缓存未命中，从库里反查到 team="
                        + teamId + " uid=" + uid + "，重新登记");
                register(teamId);
                return BY_UID.get(uid);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 反查房间失败 uid=" + uid, e);
        }
        return null;
    }

    public static Ctx byTeam(String teamId) {
        return teamId == null ? null : BY_TEAM.get(teamId);
    }

    public static void clear(String teamId) {
        Ctx ctx = teamId == null ? null : BY_TEAM.remove(teamId);
        if (ctx != null) {
            for (Player p : ctx.players) {
                BY_UID.remove(p.uid);
            }
        }
    }
}
