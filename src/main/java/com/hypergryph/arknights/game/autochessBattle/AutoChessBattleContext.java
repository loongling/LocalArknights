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
        /** AutoChessPlayerConnectState：1=ONLINE 2=MISS_CONN(掉线可重连) 3=QUIT(主动退出，不再计入) */
        public int connectState = 1;
        /** 2026-12-21：主动退出多人对局（105/603/quit），不再参与后续准备/战斗/协战/结算 */
        public boolean quit = false;
        /** 完美连胜（连续 0 漏怪回合数）—— 310/302 玩家块 r7（「完美连胜{0}」左侧提示） */
        public int perfectStreak = 0;
        /** 已完成回合数（= 规则 state.round - 1）—— 玩家块 r8（官方抓包逐回合 +1，全房间同值） */
        public int roundsDone = 0;

        /** 该玩家拥有的干员 id 集合（棋子池来源，register 时从存档填充） */
        public java.util.Set<String> ownedCharIds = new java.util.HashSet<>();
        /** 本玩家实际可用的棋子池：账号已拥有干员对应的棋子 ∩ 账号官方 chessSquad（若无 squad 则仅按拥有） */
        public final java.util.Set<String> allowedChess = new java.util.HashSet<>();
        /** 房间服 831 选中的自定义队伍（DIY chessId 列表，仅含账号 chessSquad 里 type=3 的条目） */
        public final List<String> diyChessIds = new ArrayList<>();
        /** 房间选中的 DIY chessId → 账号 chessSquad[type=3] 条目（charId/skin/skillIndex/currentEquip/cultivateEffect） */
        public final java.util.Map<String, com.alibaba.fastjson.JSONObject> diySquad =
                new java.util.LinkedHashMap<>();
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
        /** 官方 300/规则池允许的棋子（全体玩家 allowedChess 并集；空=不过滤，兼容离线测试） */
        public final java.util.Set<String> allowedChess = new java.util.HashSet<>();
        /** 单人规程：802 的两个禁约选项组（核心组 + addon）与玩家选中的组号（0/1，-1=未选）。 */
        public final List<List<String>> optionGroups = new ArrayList<>();
        public final List<String> addonBonds = new ArrayList<>();
        public int chosenGroup = -1;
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
            for (List<String> g : plan.banOptionGroups) {
                ctx.optionGroups.add(new ArrayList<>(g));
            }
            ctx.addonBonds.addAll(plan.soloAddonBonds);
            boolean solo = ctx.modeId != null && ctx.modeId.startsWith("mode_single_");
            if (solo) {
                // 单人：禁约以玩家选中的选项组 + addon 为准（规则引擎按 optionGroups 重建池）。
                // 2026-12-21：进程重启后内存 SOLO_GROUP 丢失，必须从账号 season.soloGroup 读回选组；
                // 否则 default=1 会切到另一组禁约 → 选组禁用的干员变成可买/可上场。
                int chosen;
                if (com.hypergryph.arknights.game.autochessRoom.RoomServer.SOLO_GROUP.containsKey(teamId)) {
                    chosen = com.hypergryph.arknights.game.autochessRoom.RoomServer.soloGroup(teamId);
                } else {
                    Integer saved = null;
                    try {
                        Object own = room == null ? null : room.get("ownerUid");
                        if (own instanceof Number) {
                            saved = com.hypergryph.arknights.game.autoChessPerm.loadSoloGroup(((Number) own).longValue());
                        }
                    } catch (Exception ignored) {
                    }
                    if (saved != null) {
                        chosen = saved;
                        com.hypergryph.arknights.game.autochessRoom.RoomServer.SOLO_GROUP.put(teamId, chosen);
                        ArknightsApplication.LOGGER.info("[autochess][battle] 恢复单人禁约选组 team={} group={}（来自账号存档）",
                                teamId, chosen);
                    } else {
                        chosen = com.hypergryph.arknights.game.autochessRoom.RoomServer.soloGroup(teamId);
                    }
                }
                ctx.chosenGroup = chosen;
                ctx.bannedBonds.clear();
                ctx.bannedChess.clear();
                if (ctx.chosenGroup >= 0 && ctx.chosenGroup < plan.bondChoiceGroups.size()) {
                    ctx.bannedBonds.addAll(plan.bondChoiceGroups.get(ctx.chosenGroup));
                }
                ctx.bannedBonds.addAll(plan.soloAddonBonds);
            } else {
                ctx.bannedBonds.addAll(plan.bannedBonds);
                ctx.bannedChess.addAll(plan.bannedChess);
            }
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
                    fillDiySelection(teamId, p);
                    ctx.players.add(p);
                }
            }
            for (Player p : ctx.players) {
                ctx.allowedChess.addAll(p.allowedChess);
            }
            if (!ctx.allowedChess.isEmpty()) {
                ArknightsApplication.LOGGER.info("[autochess][battle] 规则池白名单(拥有干员∩官方chessSquad) team={} 共 {} 枚",
                        teamId, ctx.allowedChess.size());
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
            // 可用棋子 = 账号官方 chessSquad（客户端只认官方 chessSquad + 账号已有干员；
            // squad 里的助战/未拥有棋子必须原样进 300 squad，否则客户端商店/棋盘解析不到 → ERROR 卡）。
            // 账号没有 chessSquad 时才退回「已拥有干员对应的棋子」。
            com.alibaba.fastjson.JSONObject ap = user.getJSONObject("autochessPerm");
            com.alibaba.fastjson.JSONObject seasons = ap == null ? null : ap.getJSONObject("seasons");
            com.alibaba.fastjson.JSONObject season = seasons == null ? null : seasons.getJSONObject("act3autochess");
            com.alibaba.fastjson.JSONObject squad = season == null ? null : season.getJSONObject("chessSquad");
            int squadN = squad == null ? 0 : squad.size();
            // 普通棋子走账号 chessSquad；type=3 DIY 槽位不在这里进池 —— 只认房间服 831 选中的自定义队伍
            // （fillDiySelection 把选中的 DIY 加进 allowedChess / diySquad；与官方 300 squad 只含已选 DIY 一致）
            java.util.Set<String> nonDiy = new java.util.HashSet<>();
            if (squad != null) {
                for (String k : squad.keySet()) {
                    com.alibaba.fastjson.JSONObject e = squad.getJSONObject(k);
                    if (e != null && e.getIntValue("type") == 3) {
                        continue;
                    }
                    nonDiy.add(k);
                }
            }
            if (!nonDiy.isEmpty()) {
                p.allowedChess.addAll(Op300.chessPoolOfAllowed(nonDiy));
            } else if (squad == null || squad.isEmpty()) {
                p.allowedChess.addAll(Op300.chessPoolOf(p.ownedCharIds));
            }
            ArknightsApplication.LOGGER.info("[autochess][battle] 玩家 {} 拥有干员 {} 个，官方 chessSquad {} 条（非 DIY {} 条），可用棋子池 {} 枚",
                    p.uidStr, p.ownedCharIds.size(), squadN, nonDiy.size(), p.allowedChess.size());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 读取玩家干员失败 uid="
                    + p.uidStr + ": " + e);
        }
    }

    /**
     * 房间服 831「自选编队」→ 对局上下文：把该玩家选中的 DIY 棋子 identifier 反查成 chessId，
     * 从账号 chessSquad 取 type=3 条目放进 diySquad，并加入 allowedChess（300 squad / 规则商店白名单）。
     * 未选中的 DIY 槽位不进 allowedChess（只认房间选择；无 831 选择时 = 不带 DIY）。
     */
    private static void fillDiySelection(String teamId, Player p) {
        if (p == null || teamId == null) {
            return;
        }
        try {
            int[] ids = com.hypergryph.arknights.game.autochessRoom.RoomServer.diyChessIdentifiers(teamId, p.uid);
            if (ids == null || ids.length == 0) {
                return;
            }
            String json = com.hypergryph.arknights.core.dao.userDao.queryUserJsonByUid(p.uid);
            if (json == null || json.isEmpty()) {
                return;
            }
            com.alibaba.fastjson.JSONObject user = com.alibaba.fastjson.JSON.parseObject(json);
            com.alibaba.fastjson.JSONObject ap = user == null ? null : user.getJSONObject("autochessPerm");
            com.alibaba.fastjson.JSONObject seasons = ap == null ? null : ap.getJSONObject("seasons");
            com.alibaba.fastjson.JSONObject season = seasons == null ? null : seasons.getJSONObject("act3autochess");
            com.alibaba.fastjson.JSONObject squad = season == null ? null : season.getJSONObject("chessSquad");
            java.util.List<Integer> resolvedIds = new java.util.ArrayList<>();
            for (int id : ids) {
                String chessId = Op300.chessIdOfIdentifier(id);
                if (chessId == null) {
                    continue;
                }
                com.alibaba.fastjson.JSONObject e = squad == null ? null : squad.getJSONObject(chessId);
                if (e == null || e.getIntValue("type") != 3) {
                    continue;                       // 只认账号 chessSquad 里真实配置的 type=3 DIY
                }
                if (!p.diyChessIds.contains(chessId)) {
                    p.diyChessIds.add(chessId);
                    p.diySquad.put(chessId, e);
                    p.allowedChess.add(chessId);
                    resolvedIds.add(id);
                }
            }
            ArknightsApplication.LOGGER.info("[autochess][battle] 玩家 {} 房间 831 自选编队：identifiers={} → DIY {} 枚 {}（diySquad={}）",
                    p.uidStr, ids.length, p.diyChessIds.size(), p.diyChessIds, p.diySquad.keySet());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] 读取房间自选编队失败 uid="
                    + (p == null ? null : p.uidStr) + ": " + e);
        }
    }

    /**
     * 2026-12-21：从 DB 恢复的规则快照重建 6101 上下文（重连/服重启后房间表可能已过期）。
     * 玩家列表/模式/关卡/Boss/种子/禁约都取自快照；allowedChess 仍按账号 chessSquad 重算（供 300 bannedUnits/展示）。
     */
    public static Ctx adoptFromRules(com.hypergryph.arknights.game.autochessBattle.rules.AutoChessRules r,
                                    String sceneId) {
        if (r == null || r.state() == null) {
            return null;
        }
        try {
            com.hypergryph.arknights.game.autochessBattle.rules.AutoChessMatchState st = r.state();
            Ctx ctx = new Ctx();
            ctx.teamId = sceneId;
            ctx.sceneId = sceneId;
            ctx.modeId = normMode(st.modeId);
            ctx.difficulty = st.difficulty;
            ctx.stageId = st.stageId;
            ctx.bossId = st.bossId;
            ctx.hiddenBossId = st.hiddenBossId;
            ctx.stageSeed = (int) st.seed;
            AutoChessPlan plan = AutoChessPlan.forTeam(sceneId, ctx.modeId);
            ctx.plan = plan;
            ctx.optionGroups.clear();
            if (st.bondChoiceGroups != null && !st.bondChoiceGroups.isEmpty()) {
                for (List<String> g : st.bondChoiceGroups) {
                    ctx.optionGroups.add(new ArrayList<>(g));
                }
            } else {
                for (List<String> g : plan.banOptionGroups) {
                    ctx.optionGroups.add(new ArrayList<>(g));
                }
            }
            ctx.addonBonds.clear();
            if (st.bondAddonBonds != null) {
                ctx.addonBonds.addAll(st.bondAddonBonds);
            } else {
                ctx.addonBonds.addAll(plan.soloAddonBonds);
            }
            ctx.chosenGroup = st.bondGroupPicked;
            ctx.bannedBonds.clear();
            if (st.disabledBonds != null) {
                ctx.bannedBonds.addAll(st.disabledBonds);
            }
            ctx.bannedChess.clear();
            if (st.bannedChess != null) {
                ctx.bannedChess.addAll(st.bannedChess);
            }
            ctx.inactiveEnemyKeys.clear();
            if (st.bannedEnemyKeys != null) {
                ctx.inactiveEnemyKeys.addAll(st.bannedEnemyKeys);
            }
            for (com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState ps : st.players) {
                if (ps == null || ps.uid == null) {
                    continue;
                }
                Player p = new Player();
                p.uidStr = ps.uid;
                try {
                    p.uid = Long.parseLong(ps.uid);
                } catch (Exception ignore) {
                    p.uid = 0L;
                }
                p.nick = ps.nickname == null ? "" : ps.nickname;
                p.bandId = ps.bandId == null ? "" : ps.bandId;
                p.hp = Math.max(0, ps.lp);
                p.dead = !ps.alive;
                fillOwnedChars(p);
                // 快照里的房间 831 自选 DIY 队伍（重连重建上下文时继续进 300 squad）
                if (ps.diyChess != null && !ps.diyChess.isEmpty()) {
                    try {
                        String json = com.hypergryph.arknights.core.dao.userDao.queryUserJsonByUid(p.uid);
                        com.alibaba.fastjson.JSONObject user = json == null || json.isEmpty() ? null
                                : com.alibaba.fastjson.JSON.parseObject(json);
                        com.alibaba.fastjson.JSONObject ap = user == null ? null : user.getJSONObject("autochessPerm");
                        com.alibaba.fastjson.JSONObject seasons = ap == null ? null : ap.getJSONObject("seasons");
                        com.alibaba.fastjson.JSONObject season = seasons == null ? null : seasons.getJSONObject("act3autochess");
                        com.alibaba.fastjson.JSONObject squad = season == null ? null : season.getJSONObject("chessSquad");
                        for (String chessId : ps.diyChess) {
                            com.alibaba.fastjson.JSONObject e = squad == null || chessId == null ? null : squad.getJSONObject(chessId);
                            if (e != null && e.getIntValue("type") == 3 && !p.diyChessIds.contains(chessId)) {
                                p.diyChessIds.add(chessId);
                                p.diySquad.put(chessId, e);
                                p.allowedChess.add(chessId);
                            }
                        }
                    } catch (Exception ignore) {
                    }
                }
                ctx.players.add(p);
            }
            BY_TEAM.put(sceneId, ctx);
            for (Player p : ctx.players) {
                if (p.uid > 0) {
                    BY_UID.put(p.uid, ctx);
                }
            }
            return ctx;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][battle] adoptFromRules 失败 team=" + sceneId + ": " + e);
            return null;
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
                // 2026-12-21：服重启后旧对局行/旧房间还在库里，但内存规则/上下文已丢——不能「重新登记」
                // 把上一局复活成新局（round 会从 1 重开、禁约选组会丢）；直接清理掉，让客户端回大厅重开。
                try {
                    Map<String, Object> bRow = com.hypergryph.arknights.core.dao.autochessBattleDao.queryByTeam(teamId);
                    boolean stale = false;
                    if (bRow != null) {
                        boolean ended = bRow.get("endTs") != null
                                || (bRow.get("state") instanceof Number && ((Number) bRow.get("state")).intValue() >= 2);
                        long createTs = bRow.get("createTs") instanceof Number
                                ? ((Number) bRow.get("createTs")).longValue() : 0L;
                        boolean oldProc = createTs < com.hypergryph.arknights.game.autoChessPerm.PROCESS_START_SEC - 5L;
                        boolean hasSnap = com.hypergryph.arknights.core.dao.autochessBattleDao.hasSnapshot(teamId);
                        if (oldProc && hasSnap && !ended) {
                            // 有局内快照：不按房间表重登记（房间可能已过期/信息不全），交给 AUTH 的 restoreFromDb 精确恢复
                            ArknightsApplication.LOGGER.info("[autochess][battle] resolve 旧进程对局有快照 team={} uid={} → 交给快照恢复",
                                    teamId, uid);
                            return null;
                        }
                        stale = ended || (oldProc && !hasSnap);
                    }
                    if (stale) {
                        ArknightsApplication.LOGGER.info("[autochess][battle] resolve 发现过期对局 team={} uid={} → 清理缓存，不复活旧局",
                                teamId, uid);
                        com.hypergryph.arknights.game.autoChessPerm.clearBattleStateForUid(uid, "resolve 过期对局");
                        return null;
                    }
                } catch (Exception ignored) {
                }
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

    /** 2026-12-21：多人退出后解绑该玩家 uid（仍保留 ctx.players 槽位用于 302/310 显示 QUIT） */
    public static void unbindUid(long uid) {
        BY_UID.remove(uid);
    }

    /** 按 uidStr 找玩家（保留槽位，不删列表以免 uidIndex 错位） */
    public static Player playerOf(Ctx ctx, String uid) {
        if (ctx == null || ctx.players == null || uid == null) {
            return null;
        }
        for (Player p : ctx.players) {
            if (p != null && uid.equals(p.uidStr)) {
                return p;
            }
        }
        return null;
    }
}
