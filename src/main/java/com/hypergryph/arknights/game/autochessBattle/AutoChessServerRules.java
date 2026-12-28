package com.hypergryph.arknights.game.autochessBattle;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessBattleReport;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessData;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessMatchState;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessPlayerState;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessResult;
import com.hypergryph.arknights.game.autochessBattle.rules.AutoChessRules;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 2026-12-19：6101 服务器 ↔ 规则引擎（{@code rules.AutoChessRules}）的会话桥。
 *
 * <p>每队一份 {@link AutoChessRules}（内存持有；快照可存 DB/重连）。负责：
 * <ul>
 *   <li>用 {@link AutoChessPlan}（与 802/300 同源）初始化对局（init）并开 R1（startRound(1)）；</li>
 *   <li>把规则状态同步回 {@link AutoChessBattleContext.Player}（hp/shopLv/bandId/dead）供 302 玩家块/310 使用；</li>
 *   <li>生成 {@link AutoChessBattleFrames.Prep}（经 {@link AutoChessPrepAdapter}）供 302 f7 / 306 / 354 使用；</li>
 *   <li>回合结算：把 311/313 上报转 {@link AutoChessBattleReport} 喂给规则，再 finishRound。</li>
 * </ul>
 */
public final class AutoChessServerRules {

    private static final Map<String, AutoChessRules> RULES = new ConcurrentHashMap<>();

    private AutoChessServerRules() {
    }

    public static String dataDir() {
        return Paths.get(System.getProperty("user.dir"), "data", "autochess").toString();
    }

    public static AutoChessRules get(String teamId) {
        return teamId == null ? null : RULES.get(teamId);
    }

    public static AutoChessMatchState state(String teamId) {
        AutoChessRules r = get(teamId);
        return r == null ? null : r.state();
    }

    public static void remove(String teamId) {
        if (teamId != null) {
            RULES.remove(teamId);
        }
    }

    /** 首次需要时创建规则引擎并 init（不 startRound）；随后由 {@link #ensureStarted} 开 R1。 */
    public static AutoChessRules rulesFor(String teamId, AutoChessBattleContext.Ctx bc) {
        if (teamId == null || bc == null) {
            return null;
        }
        AutoChessRules r = RULES.get(teamId);
        if (r != null) {
            return r;
        }
        synchronized (AutoChessServerRules.class) {
            r = RULES.get(teamId);
            if (r != null) {
                return r;
            }
            // 2026-12-21：内存无规则但 DB 有本局快照（服重启/缓存被清）→ 直接恢复，不要重新 init 覆盖进度
            try {
                String snap = com.hypergryph.arknights.core.dao.autochessBattleDao.loadSnapshot(teamId);
                if (snap != null && !snap.isEmpty()) {
                    JSONObject wrap = JSONObject.parseObject(snap);
                    JSONObject rj = wrap == null ? null : wrap.getJSONObject("rules");
                    AutoChessRules restored = rj != null
                            ? AutoChessRules.fromJson(dataDir(), rj.toJSONString())
                            : AutoChessRules.fromJson(dataDir(), snap);
                    if (restored.state() != null && restored.state().round > 0 && !restored.state().ended) {
                        RULES.put(teamId, restored);
                        String ph = wrap == null ? "PREP" : wrap.getString("phase");
                        AutoChessBattleServer.restoreRuntimeFromSnapshot(teamId, ph, restored.state().round);
                        ArknightsApplication.LOGGER.info("[autochess][rules] rulesFor 恢复快照 team={} round={} phase={}",
                                teamId, restored.state().round, ph);
                        return restored;
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][rules] rulesFor 尝试恢复快照失败 team=" + teamId + ": " + e);
            }
            try {
                r = new AutoChessRules(dataDir());
                AutoChessRules.InitConfig cfg = new AutoChessRules.InitConfig();
                cfg.teamId = teamId;
                cfg.modeId = AutoChessBattleContext.normMode(bc.modeId);
                cfg.stageId = bc.stageId;
                cfg.bossId = bc.bossId;
                cfg.hiddenBossId = bc.hiddenBossId;
                cfg.stageSeed = (bc.stageSeed & 0xFFFFFFFFL);
                boolean soloChoice = bc.modeId != null && bc.modeId.startsWith("mode_single_")
                        && bc.optionGroups != null && !bc.optionGroups.isEmpty();
                if (soloChoice) {
                    // 单人规程：禁约由「两个选项组 + addon + 选中组」决定，规则引擎据此重建池
                    cfg.bondChoiceGroups = new ArrayList<>();
                    for (java.util.List<String> g : bc.optionGroups) {
                        cfg.bondChoiceGroups.add(new ArrayList<>(g));
                    }
                    cfg.addonBonds = new ArrayList<>(bc.addonBonds);
                    cfg.bondGroupPicked = bc.chosenGroup;
                    cfg.bannedBonds = null;
                    cfg.bannedChess = null;
                } else {
                    cfg.bannedBonds = new ArrayList<>(bc.bannedBonds);
                    cfg.bannedChess = bannedChessBaseList(bc);
                }
                cfg.bannedEnemyKeys = new ArrayList<>(bc.inactiveEnemyKeys);
                // 干员过滤器：只允许玩家已拥有干员（∩ 官方 chessSquad）对应的棋子进池，避免客户端缺干员/棋子数据
                if (bc.allowedChess != null && !bc.allowedChess.isEmpty()) {
                    cfg.allowedChess = new ArrayList<>(bc.allowedChess);
                }
                int i = 0;
                for (AutoChessBattleContext.Player pl : bc.players) {
                    if (pl == null || pl.uidStr == null) {
                        continue;
                    }
                    i++;
                    AutoChessRules.InitPlayer ip = new AutoChessRules.InitPlayer(pl.uidStr, i, pl.nick,
                            pl.bandId == null ? "" : pl.bandId, pl.hp);
                    // 房间 831 选中的自定义队伍（DIY）→ 规则商店
                    if (pl.diyChessIds != null && !pl.diyChessIds.isEmpty()) {
                        ip.diyChess = new ArrayList<>(pl.diyChessIds);
                    }
                    cfg.players.add(ip);
                }
                AutoChessResult res = r.init(cfg);
                ArknightsApplication.LOGGER.info("[autochess][rules] init team={} ok={} code={} msg={} | {}",
                        teamId, res.ok, res.code, res.message, bc.plan == null ? "" : bc.plan.summary());
                if (res.ok) {
                    RULES.put(teamId, r);
                } else {
                    ArknightsApplication.LOGGER.warn("[autochess][rules] init 失败 team={} code={} msg={}",
                            teamId, res.code, res.message);
                    return null;
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autochess][rules] 创建规则引擎失败 team=" + teamId, e);
                return null;
            }
        }
        return r;
    }

    /** 计算被禁棋子（只传基础/可见棋，规则池按 baseId 过滤；含 golden 也无害）。 */
    private static List<String> bannedChessBaseList(AutoChessBattleContext.Ctx bc) {
        List<String> out = new ArrayList<>();
        if (bc.bannedChess != null) {
            out.addAll(bc.bannedChess);
        }
        return out;
    }

    /**
     * 确保对局已 init 且 R1 已开（幂等）：init → startRound(1) → 同步 ctx。
     * 供 {@code startFirstRound} / AUTH 后调用。
     */
    public static AutoChessRules ensureStarted(String teamId, AutoChessBattleContext.Ctx bc) {
        AutoChessRules r = rulesFor(teamId, bc);
        if (r == null) {
            return null;
        }
        AutoChessMatchState st = r.state();
        if (st != null && st.round == 0) {
            AutoChessResult res = r.startRound(1);
            ArknightsApplication.LOGGER.info("[autochess][rules] startRound(1) team={} ok={} code={} msg={}",
                    teamId, res.ok, res.code, res.message);
        }
        syncCtx(bc, r);
        // 建 autochessBattle 行（结算/重连用；幂等；失败不影响对局）
        ensureBattleRow(teamId, bc);
        updateRoundRow(teamId, st == null ? 1 : Math.max(1, st.round));
        return r;
    }

    /** 推进到指定回合（幂等）：规则 state.round < round 时 startRound(round)（正常由 finishRound 自增，此兜底）。 */
    public static void ensureRound(String teamId, AutoChessBattleContext.Ctx bc, int round) {
        AutoChessRules r = get(teamId);
        if (r == null) {
            return;
        }
        AutoChessMatchState st = r.state();
        if (st != null && !st.ended && st.round < round) {
            AutoChessResult res = r.startRound(round);
            ArknightsApplication.LOGGER.info("[autochess][rules] ensureRound({}) team={} ok={} code={} msg={}",
                    round, teamId, res.ok, res.code, res.message);
        }
        syncCtx(bc, r);
        updateRoundRow(teamId, round);
    }

    /** 规则状态 → 6101 上下文玩家（hp/shopLv/bandId/dead）。 */
    public static void syncCtx(AutoChessBattleContext.Ctx bc, AutoChessRules r) {
        if (bc == null || r == null) {
            return;
        }
        AutoChessMatchState st = r.state();
        if (st == null) {
            return;
        }
        for (AutoChessBattleContext.Player pl : bc.players) {
            if (pl == null || pl.uidStr == null) {
                continue;
            }
            AutoChessPlayerState ps = st.player(pl.uidStr);
            if (ps == null) {
                continue;
            }
            pl.hp = Math.max(0, ps.lp);
            pl.shopLv = Math.max(1, Math.min(6, ps.shop.level));
            if (ps.bandId != null && !ps.bandId.isEmpty()) {
                pl.bandId = ps.bandId;
            }
            pl.dead = !ps.alive;
            // 完美连胜 / 已完成回合数（喂给 310/302 玩家块 r7/r8 → 客户端左侧「完美连胜{0}」提示）
            pl.perfectStreak = Math.max(0, ps.perfectStreak);
            pl.roundsDone = Math.max(0, st.round - 1);
            if (ps.lastLayerMilestones != null && !ps.lastLayerMilestones.isEmpty()) {
                ArknightsApplication.LOGGER.info("[autochess][rules] 层数里程碑触发 team={} uid={} round={} rows={}",
                        bc.teamId, pl.uidStr, st.round, ps.lastLayerMilestones.toJSONString());
                ps.lastLayerMilestones.clear();
            }
        }
        // 2026-12-21：规则状态变更后做防抖落库（快照包含棋盘/商店/资金/HP/盟约层数/boss HP 等，重连恢复用）
        if (st.round > 0 && !st.ended) {
            markSnapshotDirty(bc.teamId);
        }
    }

    /** 该玩家当前 Prep（302 f7 / 306 / 354 同源）；无规则/无玩家 → null。 */
    public static AutoChessBattleFrames.Prep prepForIndex(String teamId, int uidIndex) {
        AutoChessRules r = get(teamId);
        if (r == null || r.state() == null) {
            return null;
        }
        AutoChessPlayerState ps = r.state().playerByIndex(uidIndex);
        if (ps == null) {
            return null;
        }
        try {
            return AutoChessPrepAdapter.build(r.data(), r.state(), ps);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][rules] 构建 Prep 失败 team=" + teamId
                    + " uidIndex=" + uidIndex + ": " + e);
            return null;
        }
    }

    public static AutoChessBattleFrames.Prep prepForUid(String teamId, String uid) {
        AutoChessRules r = get(teamId);
        if (r == null || r.state() == null || uid == null) {
            return null;
        }
        AutoChessPlayerState ps = r.state().player(uid);
        if (ps == null) {
            return null;
        }
        return AutoChessPrepAdapter.build(r.data(), r.state(), ps);
    }

    // ── DB：autochessBattle / autochessBattlePlayer（结算/reconnect 用；失败只记日志） ──

    /** 开局建 autochessBattle 行 + 每个玩家 autochessBattlePlayer 行（幂等）。返回 sceneId（=teamId）。 */
    public static String ensureBattleRow(String teamId, AutoChessBattleContext.Ctx bc) {
        if (teamId == null || bc == null) {
            return null;
        }
        try {
            String mapId = com.hypergryph.arknights.core.dao.autochessBattleDao.pickMapId(
                    bc.modeId, bc.stageId, bc.stageSeed);
            com.hypergryph.arknights.core.dao.autochessBattleDao.createBattle(
                    teamId, teamId, bc.modeId, bc.stageId, mapId, bc.bossId, bc.stageSeed, 7200);
            for (AutoChessBattleContext.Player pl : bc.players) {
                if (pl == null || pl.uidStr == null) {
                    continue;
                }
                com.hypergryph.arknights.core.dao.autochessBattleDao.joinBattle(
                        teamId, pl.uid, "rules-" + pl.uidStr);
                com.hypergryph.arknights.core.dao.autochessBattleDao.setHp(teamId, pl.uid, pl.hp);
            }
            ArknightsApplication.LOGGER.info("[autochess][rules] autochessBattle 行已建/更新 team={} mode={} stage={} map={} boss={} seed=0x{} 玩家={}",
                    teamId, bc.modeId, bc.stageId, mapId, bc.bossId, Integer.toHexString(bc.stageSeed), bc.players.size());
            return teamId;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][rules] 建 autochessBattle 行失败 team=" + teamId + ": " + e);
            return null;
        }
    }

    public static void updateRoundRow(String teamId, int round) {
        if (teamId == null) {
            return;
        }
        try {
            com.hypergryph.arknights.core.dao.autochessBattleDao.updateRound(teamId, round);
        } catch (Exception ignore) {
        }
    }

    // ── 2026-12-21：局内状态落库（重连恢复）──────────────────────────────────

    /** 防抖落库调度器（单线程守护；每次状态变更 600ms 后合并写一次）。 */
    private static final java.util.concurrent.ScheduledExecutorService SNAP_EXEC =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "autochess-snapshot");
                t.setDaemon(true);
                return t;
            });
    private static final Map<String, java.util.concurrent.ScheduledFuture<?>> SNAP_PENDING = new ConcurrentHashMap<>();
    private static final Map<String, Long> SNAP_LAST_LOG = new ConcurrentHashMap<>();

    /** 标记状态脏 → 防抖落库（安全时机：每个动作处理完 600ms 后；不阻塞客户端链路）。 */
    public static void markSnapshotDirty(String teamId) {
        if (teamId == null) {
            return;
        }
        AutoChessRules r = RULES.get(teamId);
        if (r == null || r.state() == null || r.state().round <= 0 || r.state().ended) {
            return;
        }
        SNAP_PENDING.computeIfAbsent(teamId, k -> {
            try {
                return SNAP_EXEC.schedule(() -> {
                    SNAP_PENDING.remove(k);
                    saveSnapshotNow(k);
                }, 600L, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                return null;
            }
        });
    }

    /**
     * 立即落库（同步；用于 进战斗前 / 回合切换 / 断线 / 主动放弃等关键点）。
     * 包装格式：{@code {v:1, phase:"PREP|BATTLE|...", round, ts, rules:<AutoChessRules.toJson()>}}；
     * rules 快照已含玩家棋盘/手牌/商店/资金/HP/盟约层数(stackPersistCnt/tmp)/boss 剩余血量。
     */
    public static void saveSnapshotNow(String teamId) {
        if (teamId == null) {
            return;
        }
        AutoChessRules r = RULES.get(teamId);
        if (r == null || r.state() == null || r.state().round <= 0 || r.state().ended) {
            return;
        }
        try {
            AutoChessMatchState st = r.state();
            String phase = AutoChessBattleServer.phaseNameSafe(teamId);
            int round = Math.max(st.round, AutoChessBattleServer.roundOf(teamId));
            JSONObject wrap = new JSONObject(true);
            wrap.put("v", 1);
            wrap.put("phase", phase);
            wrap.put("round", round);
            wrap.put("ts", System.currentTimeMillis() / 1000L);
            wrap.put("rules", r.toJson());
            String json = wrap.toJSONString();
            int n = com.hypergryph.arknights.core.dao.autochessBattleDao.saveSnapshot(teamId, json);
            if (n > 0) {
                for (AutoChessPlayerState ps : st.players) {
                    try {
                        long uid = Long.parseLong(ps.uid);
                        com.hypergryph.arknights.core.dao.autochessBattleDao.setHp(teamId, uid, Math.max(0, ps.lp));
                    } catch (Exception ignore) {
                    }
                }
                updateRoundRow(teamId, round);
                long now = System.currentTimeMillis();
                Long last = SNAP_LAST_LOG.get(teamId);
                if (last == null || now - last > 5000L) {
                    SNAP_LAST_LOG.put(teamId, now);
                    ArknightsApplication.LOGGER.info("[autochess][rules] 快照落库 team={} round={} phase={} bytes={} 玩家={}",
                            teamId, round, phase, json.length(), st.players.size());
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][rules] 快照落库失败 team=" + teamId + ": " + e);
        }
    }

    /** 从 DB 快照恢复对局（服重启/内存上下文丢失后的重连）：重建 ctx + rules，并回填运行时 round/phase。 */
    public static AutoChessBattleContext.Ctx restoreFromDb(long uid, String preferScene) {
        try {
            Map<String, Object> row = null;
            if (preferScene != null && !preferScene.isEmpty()) {
                Map<String, Object> cand = com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(preferScene);
                if (cand != null && cand.get("endTs") == null
                        && !(cand.get("state") instanceof Number && ((Number) cand.get("state")).intValue() >= 2)
                        && cand.get("expireTs") instanceof Number
                        && ((Number) cand.get("expireTs")).longValue() > System.currentTimeMillis() / 1000L) {
                    row = cand;
                }
            }
            if (row == null) {
                row = com.hypergryph.arknights.core.dao.autochessBattleDao.findActiveBattleByUid(uid);
            }
            if (row == null) {
                return null;
            }
            String sceneId = row.get("sceneId") == null ? preferScene : String.valueOf(row.get("sceneId"));
            if (sceneId == null || sceneId.isEmpty()) {
                return null;
            }
            String snap = com.hypergryph.arknights.core.dao.autochessBattleDao.loadSnapshot(sceneId);
            if (snap == null || snap.isEmpty()) {
                ArknightsApplication.LOGGER.info("[autochess][rules] 快照恢复失败 team={} uid={}：无 snapshot",
                        sceneId, uid);
                return null;
            }
            JSONObject wrap = JSONObject.parseObject(snap);
            JSONObject rulesJson = wrap == null ? null : wrap.getJSONObject("rules");
            AutoChessRules r = rulesJson != null
                    ? AutoChessRules.fromJson(dataDir(), rulesJson.toJSONString())
                    : AutoChessRules.fromJson(dataDir(), snap);
            if (r.state() == null || r.state().round <= 0) {
                return null;
            }
            AutoChessBattleContext.Ctx bc = AutoChessBattleContext.adoptFromRules(r, sceneId);
            if (bc == null) {
                return null;
            }
            RULES.put(sceneId, r);
            String phase = wrap == null ? "PREP" : wrap.getString("phase");
            int round = r.state().round;
            AutoChessBattleServer.restoreRuntimeFromSnapshot(sceneId, phase, round);
            syncCtx(bc, r);
            ArknightsApplication.LOGGER.info("[autochess][rules] 快照恢复成功 team={} uid={} round={} phase={} 玩家={} bytes={}",
                    sceneId, uid, round, phase, bc.players.size(), snap.length());
            return bc;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][rules] 快照恢复异常 uid=" + uid + ": " + e);
            return null;
        }
    }

    /** 规则侧结束：把结果摘要写进 autochessBattle.result 并 state=2（若客户端 multiBattleFinish 后续再写会 merge）。 */
    public static void finishBattleRow(String teamId, AutoChessBattleContext.Ctx bc) {
        AutoChessMatchState st = state(teamId);
        if (st == null || teamId == null) {
            return;
        }
        try {
            JSONObject res = buildResultJson(teamId, bc, st, null);
            com.hypergryph.arknights.core.dao.autochessBattleDao.finishBattle(teamId, res.toJSONString());
            ArknightsApplication.LOGGER.info("[autochess][rules] finishBattle 落库 team={} teamWin={} killCnt={}",
                    teamId, res.getBooleanValue("teamWin"), res.getIntValue("killCnt"));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess][rules] finishBattle 落库失败 team=" + teamId + ": " + e);
        }
    }

    /** 结算用：按 uid 读账号 user JSON（失败返回 null，不抛）。 */
    private static JSONObject settleUser(String uid) {
        try {
            if (uid == null || uid.isEmpty()) {
                return null;
            }
            String s = userDao.queryUserJsonByUid(Long.parseLong(uid));
            return s == null || s.isEmpty() ? null : JSONObject.parseObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** 结算名片（2026-12-22）：官方 teamInfo[].card 用真实账号数据（旧实现全硬编码 0000/120/DEFAULT → 全员一张空卡）。 */
    public static JSONObject buildSettleCard(String uid, String fallbackNick) {
        JSONObject u = settleUser(uid);
        JSONObject st = u == null ? null : u.getJSONObject("status");
        JSONObject card = new JSONObject(true);
        // 官方 card 字段顺序：titleList, level, nickname, nicknameNumber, avatarType, avatarId, nameCardSkinId,
        //                     secretary, secretarySkinId, [secretarySkinSp=true 才出现], trophyNum
        JSONArray titles = new JSONArray();
        try {
            JSONArray t = st == null ? null : st.getJSONArray("titleList");
            if (t == null && u != null) {
                JSONObject ncs = u.getJSONObject("nameCardStyle");
                if (ncs != null) {
                    t = ncs.getJSONArray("titleList");
                    if (t == null) {
                        t = ncs.getJSONArray("titles");
                    }
                }
            }
            if (t != null) {
                titles.addAll(t);
            }
        } catch (Exception ignore) {
        }
        card.put("titleList", titles);
        int level = st == null ? 1 : st.getIntValue("level");
        if (level <= 0) {
            level = 1;
        }
        card.put("level", level);
        String nick = st == null ? null : st.getString("nickName");
        if (nick == null || nick.isEmpty()) {
            nick = fallbackNick == null ? "" : fallbackNick;
        }
        card.put("nickname", nick);
        String num = st == null ? null : st.getString("nickNumber");
        card.put("nicknameNumber", num == null ? "" : num);
        JSONObject av = st == null ? null : st.getJSONObject("avatar");
        String avType = "";
        String avId = "";
        if (av != null) {
            avType = av.getString("type") == null ? "" : av.getString("type");
            avId = av.getString("id") == null ? "" : av.getString("id");
        }
        card.put("avatarType", avType);
        card.put("avatarId", avId);
        String nc = "nc_rhodes_default";
        try {
            JSONObject ncs = u == null ? null : u.getJSONObject("nameCardStyle");
            JSONObject skin = ncs == null ? null : ncs.getJSONObject("skin");
            String sel = skin == null ? null : skin.getString("selected");
            if (sel != null && !sel.isEmpty()) {
                nc = sel;
            }
        } catch (Exception ignore) {
        }
        card.put("nameCardSkinId", nc);
        String sec = st == null ? null : st.getString("secretary");
        if (sec == null || sec.isEmpty()) {
            sec = "char_002_amiya";
        }
        String secSkin = st == null ? null : st.getString("secretarySkinId");
        if (secSkin == null || secSkin.isEmpty()) {
            secSkin = sec + "#1";
        }
        boolean sp = st != null && st.getBooleanValue("secretarySkinSp");
        if (!sp && secSkin != null && sec != null) {
            String base = secSkin;
            int cut = base.length();
            int h = base.indexOf('#');
            int a = base.indexOf('@');
            if (h >= 0) {
                cut = Math.min(cut, h);
            }
            if (a >= 0) {
                cut = Math.min(cut, a);
            }
            base = base.substring(0, cut);
            if (!base.isEmpty() && !base.equals(sec)) {
                sp = true;
            }
        }
        card.put("secretary", sec);
        card.put("secretarySkinId", secSkin);
        if (sp) {
            // 官方仅当非默认皮肤时带 secretarySkinSp=true；默认时不带该键
            card.put("secretarySkinSp", true);
        }
        int trophy = 0;
        try {
            JSONObject acp = u == null ? null : u.getJSONObject("autochessPerm");
            JSONObject seasons = acp == null ? null : acp.getJSONObject("seasons");
            JSONObject season = seasons == null ? null : seasons.getJSONObject("act3autochess");
            if (season != null) {
                trophy = season.getIntValue("trophyNum");
            } else if (acp != null) {
                trophy = acp.getIntValue("trophyNum");
            }
        } catch (Exception ignore) {
        }
        card.put("trophyNum", Math.max(0, trophy));
        return card;
    }

    /**
     * 结算 onStageChars（2026-12-22）：按该玩家自己的棋盘生成，带官方字段 charId/tmplId/skin/type/equipId。
     * 旧实现只给 p1 且缺 charId/skin → 所有队友共用 p1 的、客户端显示空白。
     */
    public static JSONArray buildOnStageCharsFor(String teamId, AutoChessPlayerState ps) {
        JSONArray out = new JSONArray();
        if (ps == null || ps.board == null || ps.uid == null) {
            return out;
        }
        JSONObject u = settleUser(ps.uid);
        JSONObject squad = null;
        try {
            JSONObject acp = u == null ? null : u.getJSONObject("autochessPerm");
            JSONObject seasons = acp == null ? null : acp.getJSONObject("seasons");
            JSONObject season = seasons == null ? null : seasons.getJSONObject("act3autochess");
            squad = season == null ? null : season.getJSONObject("chessSquad");
        } catch (Exception ignore) {
        }
        AutoChessRules r = get(teamId);
        AutoChessData gd = r == null ? null : r.data();
        try {
            for (AutoChessPlayerState.Piece pc : ps.board.values()) {
                if (pc == null || !"chess".equals(pc.kind)) {
                    continue;
                }
                String cid = pc.id;
                String base = cid;
                if (gd != null) {
                    base = gd.baseIdOf(cid);
                } else if (cid != null && cid.endsWith("_b")) {
                    base = cid.substring(0, cid.length() - 2) + "_a";
                }
                JSONObject sq = null;
                if (squad != null) {
                    sq = squad.getJSONObject(cid);
                    if (sq == null && base != null) {
                        sq = squad.getJSONObject(base);
                    }
                }
                boolean diy = sq != null && sq.getIntValue("type") == 3;
                String charId = null;
                String skin = null;
                if (sq != null) {
                    charId = sq.getString("charId");
                    skin = sq.getString("skin");
                }
                if (!diy) {
                    if (charId == null || charId.isEmpty()) {
                        JSONObject shop = Op300.autoChessShopEntry(base);
                        if (shop == null) {
                            shop = Op300.autoChessShopEntry(cid);
                        }
                        if (shop != null) {
                            charId = shop.getString("charId");
                        }
                    }
                    if (charId == null || charId.isEmpty()) {
                        JSONObject c = gd == null ? null : gd.chess(cid);
                        if (c != null) {
                            charId = c.getString("charId");
                        }
                    }
                }
                if (charId == null) {
                    charId = "";
                }
                if (skin == null || skin.isEmpty()) {
                    skin = charId.isEmpty() ? "" : charId + "#1";
                }
                JSONObject oc = new JSONObject(true);
                oc.put("chessId", cid);
                JSONArray eq = new JSONArray();
                if (pc.items != null) {
                    for (AutoChessPlayerState.Piece it : pc.items) {
                        if (it != null && it.id != null) {
                            eq.add(it.id);
                        }
                    }
                }
                oc.put("equipId", eq);
                oc.put("type", sq == null ? 0 : sq.getIntValue("type"));
                oc.put("charId", charId);
                oc.put("tmplId", null);
                oc.put("skin", skin);
                out.add(oc);
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    /** 结算 onStageBond：该玩家当前激活盟约（bondId + layer=stackPersistCnt），与官方 onStageBond 同形。 */
    public static JSONArray buildOnStageBondFor(AutoChessPlayerState ps) {
        JSONArray out = new JSONArray();
        if (ps == null || ps.bonds == null) {
            return out;
        }
        try {
            for (AutoChessPlayerState.BondView bv : ps.bonds) {
                if (bv != null && bv.isActive) {
                    JSONObject ob = new JSONObject(true);
                    ob.put("bondId", bv.bondId);
                    ob.put("layer", Math.max(0, bv.stackPersistCnt));
                    out.add(ob);
                }
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    /**
     * 2026-12-22：结算时按调用者 uid 取“他自己”的 onStageChars/onStageBond/bandId。
     * 优先用内存规则状态（刚打完仍在）→ 其次 DB 战报的 onStageByUid → 无则 null（调用方回退旧字段）。
     */
    public static JSONObject onStageForCaller(String teamId, String uid, JSONObject storedResult) {
        if (uid == null || uid.isEmpty()) {
            return null;
        }
        AutoChessMatchState st = state(teamId);
        if (st != null && st.players != null) {
            for (AutoChessPlayerState ps : st.players) {
                if (ps != null && uid.equals(ps.uid)) {
                    JSONObject one = new JSONObject(true);
                    one.put("onStageChars", buildOnStageCharsFor(teamId, ps));
                    one.put("onStageBond", buildOnStageBondFor(ps));
                    one.put("bandId", ps.bandId == null ? "" : ps.bandId);
                    return one;
                }
            }
        }
        if (storedResult != null) {
            JSONObject by = storedResult.getJSONObject("onStageByUid");
            if (by != null) {
                JSONObject one = by.getJSONObject(uid);
                if (one != null) {
                    return one;
                }
            }
        }
        return null;
    }

    /**
     * 2026-12-22：teamInfo 真实名片重建（旧战报/旧行自愈）：每名玩家从 account.user 读
     * nicknameNumber/level/avatar/nameCard/secretary/trophyNum/titleList；channel 缺省 2；
     * gameCode 旧字符串 PASS/DEAD → 官方整型 2/1/0。
     */
    public static JSONArray enrichSettleTeamInfo(JSONArray old) {
        JSONArray out = new JSONArray();
        if (old == null) {
            return out;
        }
        for (int i = 0; i < old.size(); i++) {
            JSONObject pi = old.getJSONObject(i);
            if (pi == null) {
                continue;
            }
            JSONObject n = new JSONObject(true);
            String uid = pi.getString("uid");
            n.put("uid", uid);
            n.put("uidIndex", pi.getIntValue("uidIndex"));
            int ch = pi.getIntValue("channel");
            n.put("channel", ch == 0 ? 2 : ch);
            int pr = pi.getIntValue("passRound");
            n.put("passRound", pr);
            Object gc = pi.get("gameCode");
            int code;
            if (gc instanceof Number) {
                code = ((Number) gc).intValue();
            } else {
                String s = String.valueOf(gc);
                if ("PASS".equals(s)) {
                    code = 2;
                } else if ("DEAD".equals(s)) {
                    code = pr > 0 ? 1 : 0;
                } else {
                    try {
                        code = Integer.parseInt(s);
                    } catch (Exception e) {
                        code = pr > 0 ? 1 : 0;
                    }
                }
            }
            n.put("gameCode", code);
            JSONObject oldCard = pi.getJSONObject("card");
            String nick = oldCard == null ? null : oldCard.getString("nickname");
            n.put("card", buildSettleCard(uid, nick));
            out.add(n);
        }
        return out;
    }

    /** 2026-12-22：旧战报 onStageChars 缺 charId/skin/tmplId/type 时，按 uid 的 chessSquad + 商店表补齐。 */
    public static JSONArray enrichOnStageChars(String uid, JSONArray old) {
        JSONArray out = new JSONArray();
        if (old == null) {
            return out;
        }
        JSONObject u = settleUser(uid);
        JSONObject squad = null;
        try {
            JSONObject acp = u == null ? null : u.getJSONObject("autochessPerm");
            JSONObject seasons = acp == null ? null : acp.getJSONObject("seasons");
            JSONObject season = seasons == null ? null : seasons.getJSONObject("act3autochess");
            squad = season == null ? null : season.getJSONObject("chessSquad");
        } catch (Exception ignore) {
        }
        for (int i = 0; i < old.size(); i++) {
            JSONObject oc = old.getJSONObject(i);
            if (oc == null) {
                continue;
            }
            String cid = oc.getString("chessId");
            String base = cid;
            if (cid != null && cid.endsWith("_b")) {
                base = cid.substring(0, cid.length() - 2) + "_a";
            }
            JSONObject sq = null;
            if (squad != null) {
                sq = squad.getJSONObject(cid);
                if (sq == null && base != null) {
                    sq = squad.getJSONObject(base);
                }
            }
            JSONObject shop = Op300.autoChessShopEntry(base);
            if (shop == null) {
                shop = Op300.autoChessShopEntry(cid);
            }
            String charId = oc.getString("charId");
            if (charId == null || charId.isEmpty()) {
                if (sq != null) {
                    charId = sq.getString("charId");
                }
                if ((charId == null || charId.isEmpty()) && shop != null) {
                    charId = shop.getString("charId");
                }
            }
            if (charId == null) {
                charId = "";
            }
            String skin = oc.getString("skin");
            if (skin == null || skin.isEmpty()) {
                if (sq != null && sq.getString("skin") != null && !sq.getString("skin").isEmpty()) {
                    skin = sq.getString("skin");
                } else {
                    skin = charId.isEmpty() ? "" : charId + "#1";
                }
            }
            JSONObject n = new JSONObject(true);
            n.put("chessId", cid);
            JSONArray eq = oc.getJSONArray("equipId");
            n.put("equipId", eq == null ? new JSONArray() : eq);
            int type = oc.getIntValue("type");
            if (type == 0 && sq != null) {
                // 旧实现 onStageChars 恒写 type=0；能从 chessSquad 补真实类型（4=PRESET/3=DIY/…）
                type = sq.getIntValue("type");
            }
            n.put("type", type);
            n.put("charId", charId);
            n.put("tmplId", oc.get("tmplId"));
            n.put("skin", skin);
            out.add(n);
        }
        return out;
    }

    /**
     * 构造结算战报（settleGame 读 autochessBattle.result）：在规则 result 基础上补
     * {@code teamWin/killCnt/completeState/modeId/bandId/bossRecord/onStageChars/onStageBond/teamInfo/beginTs/endTs/gameFinished/isViolation}；
     * {@code base} 非空（客户端解密战报）时以它为底合并（保留其 killCnt/stageId/completeState 等）。
     */
    public static JSONObject buildResultJson(String teamId, AutoChessBattleContext.Ctx bc,
                                             AutoChessMatchState st, JSONObject base) {
        JSONObject out = base == null ? new JSONObject(true) : new JSONObject(true);
        if (base != null) {
            out.putAll(base);
        }
        if (st == null) {
            st = state(teamId);
        }
        if (st == null) {
            return out;
        }
        long now = System.currentTimeMillis() / 1000L;
        boolean win = false;
        int roundsPassed = Math.max(0, st.round - 1);
        int killSum = 0;
        int alive = 0;
        String bandId = "";
        if (st.result != null) {
            win = st.result.getBooleanValue("success") || st.result.getBooleanValue("victory")
                    || st.result.getBooleanValue("hiddenCleared");
            if (st.result.containsKey("roundsPassed")) {
                roundsPassed = st.result.getIntValue("roundsPassed");
            }
        }
        if (st.bossDefeated || st.bossBaselineDefeated || st.hiddenCleared) {
            win = true;
        }
        JSONArray bossRecords = new JSONArray();
        if (st.bossBaselineDefeated && st.bossId != null && !st.bossId.isEmpty()) {
            JSONObject br = new JSONObject(true);
            br.put("bossId", st.bossId);
            br.put("isHiddenBoss", false);
            br.put("isDead", true);
            bossRecords.add(br);
        }
        if (st.hiddenCleared && st.hiddenBossId != null && !st.hiddenBossId.isEmpty()) {
            JSONObject br = new JSONObject(true);
            br.put("bossId", st.hiddenBossId);
            br.put("isHiddenBoss", true);
            br.put("isDead", true);
            bossRecords.add(br);
        }
        JSONArray onStageChars = new JSONArray();
        JSONArray onStageBond = new JSONArray();
        JSONArray teamInfo = new JSONArray();
        JSONObject onStageByUid = new JSONObject(true);
        boolean effectiveWin = win || (base != null && base.getBooleanValue("teamWin"));
        boolean topOnStageSet = false;
        if (st.players != null) {
            for (AutoChessPlayerState ps : st.players) {
                killSum += Math.max(0, ps.kills);
                if (ps.alive) {
                    alive++;
                }
                if (bandId.isEmpty() && ps.bandId != null) {
                    bandId = ps.bandId;
                }
                // 2026-12-22：每名玩家自己的 onStageChars/onStageBond（旧实现只给 p1 → 所有队友共用 p1 的）
                JSONArray pChars = buildOnStageCharsFor(teamId, ps);
                JSONArray pBonds = buildOnStageBondFor(ps);
                int passRound = effectiveWin ? roundsPassed
                        : (ps.alive ? roundsPassed : Math.max(0, ps.eliminatedRound > 0 ? ps.eliminatedRound - 1 : 0));
                int gameCode = effectiveWin ? 2 : (passRound > 0 ? 1 : 0);
                JSONObject pi = new JSONObject(true);
                pi.put("uid", ps.uid);
                pi.put("uidIndex", ps.index);
                pi.put("channel", 2);
                pi.put("passRound", passRound);
                pi.put("gameCode", gameCode);
                // 2026-12-22：真实名片（nicknameNumber/level/avatar/nameCard/secretary/trophyNum…）；
                // 旧实现除 nickname 外全是硬编码 0000/120/DEFAULT → 结算里“名字对、其它空白、所有队友一张卡”。
                pi.put("card", buildSettleCard(ps.uid, ps.nickname));
                teamInfo.add(pi);
                if (ps.uid != null) {
                    JSONObject one = new JSONObject(true);
                    one.put("onStageChars", pChars);
                    one.put("onStageBond", pBonds);
                    one.put("bandId", ps.bandId == null ? "" : ps.bandId);
                    one.put("passRound", passRound);
                    one.put("gameCode", gameCode);
                    onStageByUid.put(ps.uid, one);
                }
                if (!topOnStageSet || ps.index == 1) {
                    onStageChars = pChars;
                    onStageBond = pBonds;
                    topOnStageSet = true;
                }
            }
        }
        boolean finished = st.ended || AutoChessMatchState.PHASE_RESULT.equals(st.phase)
                || (base != null && base.getBooleanValue("gameFinished"));
        out.put("modeId", st.modeId);
        out.put("stageId", st.stageId);
        out.put("bandId", bandId.isEmpty() ? "band_takecare" : bandId);
        out.put("teamWin", win || (base != null && base.getBooleanValue("teamWin")));
        out.put("gameFinished", finished);
        out.put("isViolation", base != null && base.getBooleanValue("isViolation"));
        out.put("killCnt", Math.max(out.getIntValue("killCnt"), killSum));
        out.put("completeState", win ? 2 : 1);
        out.put("bossRecord", bossRecords);
        out.put("onStageChars", onStageChars);
        out.put("onStageBond", onStageBond);
        out.put("teamInfo", teamInfo);
        // 每名玩家自己的 onStageChars/onStageBond/bandId（settleGame 按调用者 uid 覆盖，实现“各看各的”）；
        // 存 DB 的 result 里保留，服重启后也能按 uid 取回。
        out.put("onStageByUid", onStageByUid);
        out.put("roundsPassed", roundsPassed);
        if (!out.containsKey("beginTs")) {
            out.put("beginTs", out.containsKey("endTs") ? out.getLongValue("endTs") - 60 : now - 60);
        }
        if (!out.containsKey("endTs")) {
            out.put("endTs", now);
        }
        if (st.result != null && st.result.containsKey("reason")) {
            out.put("reason", st.result.getString("reason"));
        }
        return out;
    }

    /** 把客户端 multiBattleFinish 解密战报合并进已存的 result（保留我们补的 teamWin/bossRecord/onStageX/teamInfo 等）。 */
    public static JSONObject mergeClientReport(String teamId, AutoChessBattleContext.Ctx bc, JSONObject client) {
        JSONObject base = client == null ? new JSONObject(true) : client;
        return buildResultJson(teamId, bc, state(teamId), base);
    }

    /** 当前规则回合（无规则 → -1）。 */
    public static int roundOf(String teamId) {
        AutoChessMatchState st = state(teamId);
        return st == null ? -1 : st.round;
    }

    /** 对局是否已结束（rules ended / RESULT）。 */
    public static boolean ended(String teamId) {
        AutoChessMatchState st = state(teamId);
        return st != null && (st.ended || AutoChessMatchState.PHASE_RESULT.equals(st.phase));
    }
}
