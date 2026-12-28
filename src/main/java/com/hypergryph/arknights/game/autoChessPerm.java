package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Date;
import java.util.List;

@RestController
@RequestMapping("/autoChessPerm")
public class autoChessPerm {

    /**
     * 逐级取子对象，缺失就补建。用于老存档自愈，避免 {@code a.getJSONObject(x).getJSONObject(y)} 链式空指针。
     */
    static JSONObject ensurePath(JSONObject root, String... keys) {
        JSONObject cur = root;
        for (String k : keys) {
            if (k == null || k.isEmpty()) {
                continue;
            }
            JSONObject next = cur.getJSONObject(k);
            if (next == null) {
                next = new JSONObject(true);
                cur.put(k, next);
            }
            cur = next;
        }
        return cur;
    }


    // ── 2026-12-22 卫戍协议终端主题（autochess skin：ac_n_initial / ac_n_iron / ac_s_closur）────────────
    private static volatile JSONObject AC_SKIN_DATA_DICT = null;
    private static volatile long AC_SKIN_DATA_TS = Long.MIN_VALUE;

    /** 读 activity_table.autoChessData.skinDataDict（按 lastReloadTs 缓存）；读不到时兜底内置两个常驻主题。 */
    static JSONObject autochessSkinDict() {
        long ts = Long.MIN_VALUE;
        try {
            ts = ArknightsApplication.lastReloadTs;
        } catch (Exception ignore) {
        }
        JSONObject c = AC_SKIN_DATA_DICT;
        if (c != null && AC_SKIN_DATA_TS == ts) {
            return c;
        }
        synchronized (autoChessPerm.class) {
            c = AC_SKIN_DATA_DICT;
            if (c != null && AC_SKIN_DATA_TS == ts) {
                return c;
            }
            JSONObject dict = null;
            try {
                String text = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                        System.getProperty("user.dir"), "data", "excel", "activity_table.json")),
                        java.nio.charset.StandardCharsets.UTF_8);
                JSONObject table = JSONObject.parseObject(text);
                JSONObject acd = table == null ? null : table.getJSONObject("autoChessData");
                dict = acd == null ? null : acd.getJSONObject("skinDataDict");
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] 读 autoChessData.skinDataDict 失败: {}", e.toString());
            }
            if (dict == null || dict.isEmpty()) {
                dict = new JSONObject(true);
                JSONObject i0 = new JSONObject(true);
                i0.put("id", "ac_n_initial");
                i0.put("isTimeLimit", false);
                dict.put("ac_n_initial", i0);
                JSONObject i1 = new JSONObject(true);
                i1.put("id", "ac_n_iron");
                i1.put("isTimeLimit", false);
                dict.put("ac_n_iron", i1);
            }
            AC_SKIN_DATA_DICT = dict;
            AC_SKIN_DATA_TS = ts;
            return dict;
        }
    }

    /** 默认卫戍协议主题（skinConsts.defaultAutoChessSkinId；缺省 ac_n_initial）。 */
    public static String defaultAutochessSkinId() {
        return "ac_n_initial";
    }

    /** 该 skinId 是否是已知的卫戍协议终端主题。 */
    public static boolean isKnownAutochessSkin(String skinId) {
        return skinId != null && !skinId.isEmpty() && autochessSkinDict().containsKey(skinId);
    }

    /** inventory 里是否持有该主题道具（数量 > 0；兼容整数 / {count} 对象）。 */
    static boolean inventoryHasSkin(JSONObject userData, String skinId) {
        if (userData == null || skinId == null || skinId.isEmpty()) {
            return false;
        }
        JSONObject inv = userData.getJSONObject("inventory");
        if (inv == null || !inv.containsKey(skinId)) {
            return false;
        }
        Object v = inv.get(skinId);
        if (v instanceof Number) {
            return ((Number) v).intValue() > 0;
        }
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            if (o.get("count") instanceof Number) {
                return o.getIntValue("count") > 0;
            }
            return !o.isEmpty();
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        return v != null;
    }

    /**
     * 卫戍协议主题自愈（syncData/syncStatus/新号 + chooseSkin 前）——<b>不再按表白送，只按 inventory 补发</b>：
     * <ul>
     *   <li>默认主题 {@code ac_n_initial} 永远补进 {@code autochessPerm.skins}（unlockTs=0）；</li>
     *   <li><b>不再按表自动补齐 ac_n_iron / 任何非限时主题</b>：只有 {@code user.inventory[skinId]}
     *       存在且数量 &gt; 0 且 skins 还没有时才“补发”进 {@code skins}（{unlockTs=now, voiceLan:"NONE"}）；</li>
     *   <li>已有 skins 条目一律保留（不因 inventory 没有就删——官方/历史已拥有的主题如 ac_n_iron 继续有效）；</li>
     *   <li>{@code skinSelect} 为空/不在已拥有主题里 → 归一到默认主题。</li>
     * </ul>
     * 幂等；{@code defaultSyncData} 只预置 ac_n_initial（不含 ac_n_iron）。
     * @return 改动数（0=无需改动）
     */
    public static int syncAutochessSkins(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        int changed = 0;
        try {
            JSONObject acp = userData.getJSONObject("autochessPerm");
            if (acp == null) {
                acp = new JSONObject(true);
                userData.put("autochessPerm", acp);
                changed++;
            }
            JSONObject skins = acp.getJSONObject("skins");
            if (skins == null) {
                skins = new JSONObject(true);
                acp.put("skins", skins);
                changed++;
            }
            JSONObject dict = autochessSkinDict();
            long now = ArknightsApplication.getTimestamp();
            String def = defaultAutochessSkinId();
            java.util.List<String> granted = new java.util.ArrayList<>();
            // 默认主题永远可用
            if (skins.getJSONObject(def) == null) {
                JSONObject e = new JSONObject(true);
                e.put("unlockTs", 0L);
                e.put("voiceLan", "NONE");
                skins.put(def, e);
                changed++;
                granted.add(def);
            }
            // 只按 inventory 补发（ac_n_iron 不再白送）；已有主题不删
            for (String sid : dict.keySet()) {
                if (sid == null || sid.isEmpty() || def.equals(sid)) {
                    continue;
                }
                if (skins.getJSONObject(sid) != null) {
                    continue;
                }
                if (inventoryHasSkin(userData, sid)) {
                    JSONObject e = new JSONObject(true);
                    e.put("unlockTs", now);
                    e.put("voiceLan", "NONE");
                    skins.put(sid, e);
                    changed++;
                    granted.add(sid);
                }
            }
            String sel = acp.getString("skinSelect");
            if (sel == null || sel.isEmpty() || skins.getJSONObject(sel) == null) {
                acp.put("skinSelect", def);
                changed++;
            }
            if (!granted.isEmpty()) {
                ArknightsApplication.LOGGER.info("[autoChessPerm] 卫戍协议主题自愈：inventory 补发 {}（当前 skinSelect={}）",
                        granted, acp.getString("skinSelect"));
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] syncAutochessSkins 失败: {}", e.toString());
        }
        return changed;
    }

    /** 单人对局已走 quitGame 的 uid（settleGame 据此按「主动退出」结算：gameFinished=true / 无奖励） */
    private static final java.util.Set<Long> QUIT_UIDS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 2026-12-21：多人对局中已主动退出（QUIT）的 uid —— 其后续 multiBattleFinish/quitGame/settleGame
     * 只能清自己、返回空结算，绝不能结束/删除仍有人继续的团队对局。
     */
    private static final java.util.Set<Long> MULTI_QUIT_UIDS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Map<Long, String> MULTI_QUIT_SCENE = new java.util.concurrent.ConcurrentHashMap<>();

    public static void markMultiQuit(long uid) {
        MULTI_QUIT_UIDS.add(uid);
    }

    public static void markMultiQuit(long uid, String sceneId) {
        MULTI_QUIT_UIDS.add(uid);
        if (sceneId != null && !sceneId.isEmpty()) {
            MULTI_QUIT_SCENE.put(uid, sceneId);
        }
    }

    static void clearMultiQuitMark(long uid) {
        MULTI_QUIT_UIDS.remove(uid);
        MULTI_QUIT_SCENE.remove(uid);
    }

    /**
     * 只清该玩家自己的恢复状态（battleInfo/team/soloGroup + 自己在 autochessBattlePlayer 的行），
     * 不影响同队其他玩家、不结束对局行、不清 ctx/rules/房间。
     */
    public static void clearPlayerBattleInfoOnly(long uid, String reason) {
        try {
            List<Account> accounts = userDao.queryAccountByUid(uid);
            if (accounts.size() != 1) {
                return;
            }
            Account account = accounts.get(0);
            JSONObject userSyncData = JSONObject.parseObject(account.getUser());
            JSONObject season = acpSeason(userSyncData, "act3autochess");
            JSONObject oldBi = season == null ? null : season.getJSONObject("battleInfo");
            String gameId = oldBi == null ? null : oldBi.getString("gameId");
            if (gameId != null && !gameId.isEmpty()) {
                MULTI_QUIT_SCENE.putIfAbsent(uid, gameId);
            }
            if (season != null) {
                season.remove("battleInfo");
                season.remove("team");
                season.remove("soloGroup");
            }
            userDao.setUserData(uid, userSyncData);
            if (gameId != null && !gameId.isEmpty()) {
                try {
                    com.hypergryph.arknights.core.dao.autochessBattleDao.deleteBattlePlayer(gameId, uid);
                } catch (Exception ignore) {
                }
            }
            ArknightsApplication.LOGGER.info("[autoChessPerm] 已清理玩家个人对局状态（保留团队对局） uid={} gameId={} 原因={}",
                    uid, gameId, reason);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] clearPlayerBattleInfoOnly 失败 uid={}: {}", uid, e.toString());
        }
    }

    @PostMapping(
            value = {"/syncInfo"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject syncInfo(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 同步卫戍协议数据/autoChessPerm/syncInfo");
        ArknightsApplication.LOGGER.info("ACP syncInfo:" + jsonBody);
        String actId = jsonBody.getString("actId");
        JSONObject result = new JSONObject();
        JSONObject playerDataDelta = new JSONObject();
        JSONObject modified = new JSONObject();
        playerDataDelta.put("deleted", new JSONObject());
        JSONObject autochessPerm = new JSONObject();
        JSONObject seasons = new JSONObject();
        JSONObject IDs = new JSONObject();
        IDs.put("soldOut", false);
        seasons.put(actId, IDs);
        autochessPerm.put("seasons", seasons);
        modified.put("autochessPerm", autochessPerm);
        playerDataDelta.put("modified", modified);
        result.put("playerDataDelta", playerDataDelta);
        result.put("diyChanged", new JSONArray());
        result.put("changed", new JSONArray());
        // 对局恢复：官服在对局进行中会带 battleInfo（实测
        // {"modeId":"mode_multi_normal","gameId":"dk9718h35ebh3a","status":2,"curRound":0}）
        // 本地没有真实匹配服，只在存档里已记录 battleInfo 时原样下发，不凭空捏造
        try {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts.size() == 1) {
                JSONObject userSyncData = JSONObject.parseObject(accounts.get(0).getUser());
                JSONObject acp = userSyncData.getJSONObject("autochessPerm");
                JSONObject seasonsNode = acp == null ? null : acp.getJSONObject("seasons");
                JSONObject seasonNode = seasonsNode == null ? null : seasonsNode.getJSONObject(actId);
                JSONObject battleInfo = seasonNode == null ? null : seasonNode.getJSONObject("battleInfo");
                if (battleInfo != null && !battleInfo.isEmpty()) {
                    // 2026-12-21 真机：对局已结束/服重启丢内存/上局残留的 battleInfo 必须自愈清掉，
                    // 否则客户端永远停在「对局恢复」，联机模式进不去、局外放弃也清不掉。
                    String staleReason = staleBattleReason(battleInfo);
                    if (staleReason != null) {
                        long uid0 = accounts.get(0).getUid();
                        ArknightsApplication.LOGGER.info("[autoChessPerm] syncInfo 清理过期对局 battleInfo={} 原因={}",
                                battleInfo.toJSONString(), staleReason);
                        clearBattleStateForUid(uid0, "syncInfo 自愈: " + staleReason);
                    } else {
                        result.put("battleInfo", battleInfo);
                        ArknightsApplication.LOGGER.info("[autoChessPerm] syncInfo 带对局恢复信息: {}",
                                battleInfo.toJSONString());
                    }
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] syncInfo 读取 battleInfo 失败: {}",
                    e.toString());
        }
        return result;
        //TODO 此数据应该按账号同步，但数据少尚不知道如何同步
    }

    @PostMapping(
            value = {"/startGuideBattle"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject startGuideBattle(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 开始卫戍协议教程关/autoChessPerm/startGuideBattle");
        ArknightsApplication.LOGGER.info("ACP GuidaStart:" + jsonBody);

        String stageId = jsonBody.getString("stageId");

        JSONObject result = new JSONObject();
        result.put("result", 0);
        result.put("battleId", java.util.UUID.randomUUID().toString());

        JSONObject playerDataDelta = new JSONObject();
        playerDataDelta.put("modified", new JSONObject());
        playerDataDelta.put("deleted", new JSONObject());
        result.put("playerDataDelta", playerDataDelta);

        ArknightsApplication.LOGGER.info("ACP GuideStart -> battleId=" + result.getString("battleId") + " stage=" + stageId);
        return result;
    }

    @PostMapping(
            value = {"/finishGuideBattle"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject finishGuideBattle(@RequestHeader(value = "secret", required = false) String secret, @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 结束卫戍协议教程关/autoChessPerm/finishGuideBattle");
        String activityId = jsonBody.getString("activityId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        JSONObject result = new JSONObject(true);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        JSONArray pushMessage = new JSONArray();
        JSONObject userSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
        Long uid = ((Account)Accounts.get(0)).getUid();
        // 老存档可能整个缺 autochessPerm / seasons.<actId> / mode / mode_training_2 / trainingModeFin，
        // 逐级 ensurePath 兜底，绝不链式解引用（否则教程关结算直接 500 空指针）
        if (activityId == null || activityId.isEmpty()) {
            activityId = "act3autochess";
        }
        if (userSyncData.getJSONObject("autochessPerm") == null) {
            userSyncData.put("autochessPerm", new JSONObject(true));
        }
        JSONObject autochessPerm = userSyncData.getJSONObject("autochessPerm");
        JSONObject permSeason = ensurePath(autochessPerm, "seasons", activityId);
        JSONObject permMode = ensurePath(permSeason, "mode");
        JSONObject trainMode2 = ensurePath(permMode, "mode_training_2");
        int cnt = trainMode2.getIntValue("completeCnt");
        trainMode2.put("completeCnt", cnt + 1);
        if (cnt == 0) {
            ensurePath(permMode, "mode_multi_funny").put("unlock", true);
            ensurePath(permMode, "mode_single_funny").put("unlock", true);
            ensurePath(permMode, "mode_single_1").put("unlock", true);
            ensurePath(autochessPerm, "trainingModeFin").put("mode_training_2", 1);
            JSONObject autoChessSeasonUnlockMode1 =new JSONObject();
            JSONObject autoChessSeasonUnlockMode2 =new JSONObject();
            JSONObject autoChessSeasonUnlockMode3 =new JSONObject();
            JSONObject payload1 = new JSONObject();
            JSONObject payload2 = new JSONObject();
            JSONObject payload3 = new JSONObject();
            payload1.put("actId",activityId);
            payload2.put("actId",activityId);
            payload3.put("actId",activityId);
            payload1.put("modeId","mode_multi_funny");
            payload2.put("modeId","mode_single_funny");
            payload3.put("modeId","mode_single_1");
            autoChessSeasonUnlockMode1.put("path", "autoChessSeasonUnlockMode");
            autoChessSeasonUnlockMode2.put("path", "autoChessSeasonUnlockMode");
            autoChessSeasonUnlockMode3.put("path", "autoChessSeasonUnlockMode");
            autoChessSeasonUnlockMode1.put("payload", payload1);
            autoChessSeasonUnlockMode2.put("payload", payload2);
            autoChessSeasonUnlockMode3.put("payload", payload3);
            pushMessage.add(autoChessSeasonUnlockMode1);
            pushMessage.add(autoChessSeasonUnlockMode2);
            pushMessage.add(autoChessSeasonUnlockMode3);
        } else{
            JSONObject trainFin = ensurePath(autochessPerm, "trainingModeFin");
            int TCnt = trainFin.getIntValue("mode_training_2");
            trainFin.put("mode_training_2", TCnt + 1);
        }
        userSyncData.put("autochessPerm", autochessPerm);
        userDao.setUserData(uid, userSyncData);
        JSONObject modified = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        modified.put("autochessPerm", autochessPerm);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("result", 0);
        result.put("playerDataDelta", playerDataDelta);
        result.put("pushMessage", pushMessage);
        return result;
    }

    @PostMapping(
            value = {"/startMatch"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject startMatch(@RequestHeader(value = "secret", required = false) String secret, @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 开始卫戍协议匹配 /autoChessPerm/startMatch");
        JSONObject result = new JSONObject(true);
        return result;
    }

    /**
     * 单人模式退出（客户端 AutoChessQuitGameRequest {activityId, gameId}）。
     * 点「放弃/退出」→ 对局服 372 → HTTP quitGame；返回 result + playerDataDelta + battleInfo，
     * 客户端据此清掉进行中的 battleInfo 并回到外层主页。幂等：重复调用都返回成功。
     */
    @PostMapping(
            value = {"/quitGame", "/quitGame2"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject quitGame(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 单人模式退出 /autoChessPerm/quitGame " + jsonBody);
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        String activityId = jsonBody == null || jsonBody.getString("activityId") == null
                ? "act3autochess" : jsonBody.getString("activityId");
        String gameId = jsonBody == null ? null : jsonBody.getString("gameId");
        String modeId = null;
        if (gameId != null && !gameId.isEmpty()) {
            try {
                java.util.Map<String, Object> brow =
                        com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(gameId);
                if (brow != null && brow.get("modeId") != null) {
                    modeId = String.valueOf(brow.get("modeId"));
                }
            } catch (Exception ignore) {
            }
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() == 1) {
            Account account = accounts.get(0);
            JSONObject userSyncData = JSONObject.parseObject(account.getUser());
            JSONObject season = acpSeason(userSyncData, activityId);
            JSONObject team = season.getJSONObject("team");
            if ((modeId == null || modeId.isEmpty()) && team != null) {
                modeId = team.getString("modeId");
            }
            JSONObject oldBi = season.getJSONObject("battleInfo");
            if ((modeId == null || modeId.isEmpty()) && oldBi != null) {
                modeId = oldBi.getString("modeId");
            }
            if (modeId == null || modeId.isEmpty()) {
                modeId = "mode_single_1";
            }
            // 官服 quitGame 响应（2612202333 抓包）：
            // {"result":0,"battleInfo":{"modeId":"mode_single_1","gameId":"<sceneId>","status":2,"curRound":0},
            //  "playerDataDelta":{"modified":{},"deleted":{}}}
            JSONObject outBi = new JSONObject(true);
            outBi.put("modeId", modeId);
            outBi.put("gameId", gameId == null ? "" : gameId);
            outBi.put("status", 2);
            outBi.put("curRound", 0);
            result.put("battleInfo", outBi);
            // 2026-12-21：多人对局中还有人存活时，某一人的 quitGame 不能结束整队对局/清队友状态
            long uidQ = account.getUid();
            boolean multiContinueQ = false;
            try {
                if (gameId != null && !gameId.isEmpty()) {
                    multiContinueQ = com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                            .hasOtherActivePlayers(gameId, uidQ);
                }
            } catch (Exception ignore) {
            }
            if (multiContinueQ) {
                try {
                    if (!com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                            .isPlayerQuit(gameId, uidQ)) {
                        com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                                .handleExitFromHttp(gameId, uidQ, "多人 quitGame 退出");
                    }
                } catch (Exception ignore) {
                }
                clearPlayerBattleInfoOnly(uidQ, "多人 quitGame 退出");
                ArknightsApplication.LOGGER.info("[autoChessPerm] quitGame 多人局中退出：仅清个人状态，团队对局继续 uid={} gameId={}",
                        uidQ, gameId);
            } else {
                // 清掉进行中的 team / battleInfo；之后 syncInfo 不再带 battleInfo
                season.remove("battleInfo");
                season.remove("team");
                userDao.setUserData(account.getUid(), userSyncData);
                QUIT_UIDS.add(account.getUid());
                // 2026-12-21：真正「放弃」才结束对局（暂退只有 372+multiBattleFinish，不会到这里）。
                // 若之前暂退时暂存过客户端战报（result），以它为底补 quit 标记；并清运行时不删参战玩家行（settleGame 还要用）。
                if (gameId != null && !gameId.isEmpty()) {
                    try {
                        java.util.Map<String, Object> rowQ =
                                com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(gameId);
                        if (rowQ != null && rowQ.get("endTs") == null) {
                            String pending = com.hypergryph.arknights.core.dao.autochessBattleDao.loadResult(gameId);
                            JSONObject fin = null;
                            if (pending != null && !pending.isEmpty()) {
                                try {
                                    fin = JSONObject.parseObject(pending);
                                } catch (Exception ignore) {
                                }
                            }
                            if (fin == null) {
                                fin = new JSONObject(true);
                            }
                            fin.put("gameFinished", true);
                            fin.put("teamWin", false);
                            fin.put("killCnt", 0);
                            fin.put("giveUp", true);
                            fin.put("interrupt", true);
                            com.hypergryph.arknights.core.dao.autochessBattleDao.finishBattle(
                                    gameId, fin.toJSONString());
                            ArknightsApplication.LOGGER.info("[autoChessPerm] quitGame 结束对局并落结算 gameId={}（暂存战报={}）",
                                    gameId, pending != null && !pending.isEmpty());
                        }
                        com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.clear(gameId);
                        com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.remove(gameId);
                        com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer.clearKindState(gameId);
                        com.hypergryph.arknights.game.autochessRoom.RoomServer.SOLO_GROUP.remove(gameId);
                        // 单人房 quitGame 收尾：同时删房间行（否则残留 15 分钟、还占 autochessRoom）
                        if (modeId != null && modeId.startsWith("mode_single_")) {
                            com.hypergryph.arknights.core.dao.autochessRoomDao.deleteRoom(gameId);
                        }
                    } catch (Exception eQ) {
                        ArknightsApplication.LOGGER.warn("[autoChessPerm] quitGame 结束对局失败 gameId={}: {}",
                                gameId, eQ.toString());
                    }
                }
                ArknightsApplication.LOGGER.info("[autoChessPerm] quitGame 完成 uid={} gameId={} mode={}",
                        account.getUid(), gameId, modeId);
            }
        } else if (gameId != null) {
            JSONObject outBi = new JSONObject(true);
            outBi.put("modeId", modeId == null ? "mode_single_1" : modeId);
            outBi.put("gameId", gameId);
            outBi.put("status", 2);
            outBi.put("curRound", 0);
            result.put("battleInfo", outBi);
        }
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    @PostMapping(
            value = {"/settleGame"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject settleGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 卫戍结算 /autoChessPerm/settleGame " + jsonBody);
        // 官服 gameSettleData 字段：modeId/bandId/startTs/endTs/gameFinished/teamWin/
        //                        isViolation/bossRecord/onStageChars/onStageBond/teamInfo/recordInfos
        String activityId = jsonBody == null ? "act3autochess" : jsonBody.getString("activityId");
        long now = System.currentTimeMillis() / 1000L;

        // 奖励系数（可配置，官方公式未公开，默认值保守）
        int coinPerKill = 10;
        int trophyPerWin = 1;
        try {
            JSONObject server = ArknightsApplication.serverConfig.getJSONObject("server");
            JSONObject ac = server == null ? null : server.getJSONObject("autochess");
            if (ac != null) {
                coinPerKill = Math.max(0, ac.getIntValue("farmCoinPerKill") == 0
                        ? 10 : ac.getIntValue("farmCoinPerKill"));
                trophyPerWin = Math.max(0, ac.containsKey("trophyPerWin")
                        ? ac.getIntValue("trophyPerWin") : 1);
            }
        } catch (Exception ignored) {
        }

        // 取最近一场已解密战报
        JSONObject battleReport = null;
        java.util.Map<String, Object> row = null;
        JSONObject userSyncData = null;
        long uid = 0L;
        String secretErr = null;
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            secretErr = "账户验证失败";
        } else {
            Account account = accounts.get(0);
            uid = account.getUid();
            userSyncData = JSONObject.parseObject(account.getUser());
            // 2026-12-21：多人对局中已退出的玩家调 settleGame → 返回空结算，绝不能 queryLatestFinished/删队友玩家行
            try {
                JSONObject season0 = acpSeason(userSyncData, activityId);
                JSONObject bi0 = season0 == null ? null : season0.getJSONObject("battleInfo");
                String scene0 = bi0 == null ? null : bi0.getString("gameId");
                if (scene0 == null || scene0.isEmpty()) {
                    scene0 = MULTI_QUIT_SCENE.get(uid);
                }
                boolean markedQ = MULTI_QUIT_UIDS.contains(uid);
                boolean activeQ = scene0 != null && !scene0.isEmpty()
                        && com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                        .isQuitWithTeamActive(scene0, uid);
                if ((markedQ || activeQ) && scene0 != null && !scene0.isEmpty()) {
                    String mqMode = bi0 == null ? null : bi0.getString("modeId");
                    String mqBand = "band_amiya";
                    long mqStart = now - 60L;
                    try {
                        com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.Ctx cMq =
                                com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.byTeam(scene0);
                        if (cMq != null) {
                            if (mqMode == null || mqMode.isEmpty()) {
                                mqMode = cMq.modeId;
                            }
                            com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.Player pMq =
                                    com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.playerOf(
                                            cMq, String.valueOf(uid));
                            if (pMq != null && pMq.bandId != null && !pMq.bandId.isEmpty()) {
                                mqBand = pMq.bandId;
                            }
                        }
                        if (season0.getJSONObject("team") != null
                                && season0.getJSONObject("team").getLongValue("startTs") > 0L) {
                            mqStart = season0.getJSONObject("team").getLongValue("startTs");
                        }
                    } catch (Exception ignore) {
                    }
                    if (mqMode == null || mqMode.isEmpty()) {
                        mqMode = "mode_multi_funny";
                    }
                    JSONObject gq = new JSONObject(true);
                    gq.put("modeId", mqMode);
                    gq.put("bandId", mqBand);
                    gq.put("startTs", mqStart);
                    gq.put("endTs", now);
                    gq.put("gameFinished", false);
                    gq.put("teamWin", false);
                    gq.put("isViolation", false);
                    gq.put("bossRecord", new com.alibaba.fastjson.JSONArray());
                    gq.put("onStageChars", new com.alibaba.fastjson.JSONArray());
                    gq.put("onStageBond", new com.alibaba.fastjson.JSONArray());
                    gq.put("teamInfo", new com.alibaba.fastjson.JSONArray());
                    JSONObject rq = new JSONObject(true);
                    rq.put("trophy", 0);
                    rq.put("farmCoinDelta", 0);
                    rq.put("farmCoin", 0);
                    gq.put("recordInfos", rq);
                    JSONObject outQ = new JSONObject(true);
                    outQ.put("result", 0);
                    outQ.put("gameSettleData", gq);
                    JSONObject dq = new JSONObject(true);
                    dq.put("modified", new JSONObject(true));
                    dq.put("deleted", new JSONObject(true));
                    outQ.put("playerDataDelta", dq);
                    clearPlayerBattleInfoOnly(uid, "多人退出 settleGame");
                    ArknightsApplication.LOGGER.info("[autoChessPerm] settleGame 多人退出者 uid={} scene={} → 返回空结算（不影响仍在进行的团队对局）",
                            uid, scene0);
                    return outQ;
                }
            } catch (Exception eMq) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] settleGame 多人退出判定异常 uid={}: {}", uid, eMq.toString());
            }
            try {
                row = com.hypergryph.arknights.core.dao.autochessBattleDao.queryLatestFinished(uid);
                if (row != null && row.get("result") != null) {
                    battleReport = JSONObject.parseObject(String.valueOf(row.get("result")));
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] 读取战报失败: {}", e.toString());
            }
        }

        boolean quitGame = uid != 0L && QUIT_UIDS.remove(uid);
        JSONObject g = new JSONObject(true);
        long startTs = now - 1800;
        long endTs = now;
        boolean teamWin = false;
        boolean gameFinished = true;
        int killCnt = 0;
        JSONObject rec = new JSONObject(true);

        if (battleReport != null) {
            // 战报字段在不同版本可能不同，逐个宽容取值
            startTs = battleReport.getLongValue("beginTs") > 0
                    ? battleReport.getLongValue("beginTs") : startTs;
            endTs = battleReport.getLongValue("endTs") > 0
                    ? battleReport.getLongValue("endTs") : now;
            teamWin = battleReport.getBooleanValue("teamWin")
                    || battleReport.getIntValue("completeState") >= 3;
            gameFinished = battleReport.containsKey("gameFinished")
                    ? battleReport.getBooleanValue("gameFinished") : true;
            killCnt = battleReport.getIntValue("killCnt");
            g.put("modeId", battleReport.getString("modeId") != null
                    ? battleReport.getString("modeId") : String.valueOf(row.get("modeId")));
            g.put("bandId", battleReport.getString("bandId") == null
                    ? "band_amiya" : battleReport.getString("bandId"));
            g.put("isViolation", battleReport.getBooleanValue("isViolation"));
            g.put("bossRecord", battleReport.getJSONArray("bossRecord") == null
                    ? new com.alibaba.fastjson.JSONArray() : battleReport.getJSONArray("bossRecord"));
            g.put("onStageChars", battleReport.getJSONArray("onStageChars") == null
                    ? new com.alibaba.fastjson.JSONArray() : battleReport.getJSONArray("onStageChars"));
            g.put("onStageBond", battleReport.getJSONArray("onStageBond") == null
                    ? new com.alibaba.fastjson.JSONArray() : battleReport.getJSONArray("onStageBond"));
            g.put("teamInfo", battleReport.getJSONArray("teamInfo") == null
                    ? new com.alibaba.fastjson.JSONArray() : battleReport.getJSONArray("teamInfo"));
            // 2026-12-22：真实名片（nicknameNumber/level/avatar/nameCard/secretary/trophyNum…；旧实现硬编码 0000/120/DEFAULT）
            // + 每名玩家只看自己的 onStageChars/onStageBond/bandId（旧实现只给 p1，所有队友共用 p1 的上阵图/盟约）。
            try {
                g.put("teamInfo", com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules
                        .enrichSettleTeamInfo(g.getJSONArray("teamInfo")));
            } catch (Exception eTi) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] settleGame 重建 teamInfo 失败: {}", eTi.toString());
            }
            try {
                String sceneForStage = row.get("sceneId") == null ? null : String.valueOf(row.get("sceneId"));
                com.alibaba.fastjson.JSONObject mine =
                        com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules
                                .onStageForCaller(sceneForStage, String.valueOf(uid), battleReport);
                if (mine != null) {
                    if (mine.getJSONArray("onStageChars") != null) {
                        g.put("onStageChars", mine.getJSONArray("onStageChars"));
                    }
                    if (mine.getJSONArray("onStageBond") != null) {
                        g.put("onStageBond", mine.getJSONArray("onStageBond"));
                    }
                    String mb = mine.getString("bandId");
                    if (mb != null && !mb.isEmpty()) {
                        g.put("bandId", mb);
                    }
                } else {
                    g.put("onStageChars", com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules
                            .enrichOnStageChars(String.valueOf(uid), g.getJSONArray("onStageChars")));
                }
            } catch (Exception eSt) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] settleGame 取本玩家 onStage 失败: {}", eSt.toString());
            }
            ArknightsApplication.LOGGER.info("[autoChessPerm] settleGame 用真实战报 scene={} kill={} win={}",
                    row.get("sceneId"), killCnt, teamWin);
        } else {
            // 没有战报：保持和以前一样的保守默认，但不再谎报胜利
            g.put("modeId", "mode_multi_funny");
            g.put("bandId", "band_amiya");
            g.put("isViolation", false);
            g.put("bossRecord", new com.alibaba.fastjson.JSONArray());
            g.put("onStageChars", new com.alibaba.fastjson.JSONArray());
            g.put("onStageBond", new com.alibaba.fastjson.JSONArray());
            g.put("teamInfo", new com.alibaba.fastjson.JSONArray());
        }
        if (quitGame) {
            // 单人主动退出（quitGame 后 settleGame）：官服 gameFinished=true、teamWin=false、无奖励
            gameFinished = true;
            teamWin = false;
            killCnt = 0;
        }
        g.put("startTs", startTs);
        g.put("endTs", endTs);
        g.put("gameFinished", gameFinished);
        g.put("teamWin", teamWin);

        // 奖励结算
        int farmCoinDelta = Math.max(0, killCnt) * coinPerKill;
        int trophy = teamWin ? trophyPerWin : 0;
        int farmCoin = 0;
        int trophyTotal = 0;
        if (userSyncData != null) {
            JSONObject season = acpSeason(userSyncData, activityId);
            farmCoin = season.getIntValue("farmCoin") + farmCoinDelta;
            trophyTotal = season.getIntValue("trophyNum") + trophy;
            season.put("farmCoin", farmCoin);
            season.put("trophyNum", trophyTotal);
            season.remove("battleInfo");
            userDao.setUserData(uid, userSyncData);
        }
        rec.put("trophy", trophy);
        rec.put("farmCoinDelta", farmCoinDelta);
        rec.put("farmCoin", farmCoin);
        g.put("recordInfos", rec);

        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("gameSettleData", g);
        // 2026-12-19（ac-proto）：官方 settleGame 带 playerDataDelta（最小：seasons.{act3autochess}.{farmCoin,trophyNum} 累积值）
        try {
            JSONObject sea = new JSONObject(true);
            sea.put("farmCoin", farmCoin);
            sea.put("trophyNum", trophyTotal);
            JSONObject seasons = new JSONObject(true);
            seasons.put(activityId == null ? "act3autochess" : activityId, sea);
            JSONObject acp = new JSONObject(true);
            acp.put("seasons", seasons);
            JSONObject modified = new JSONObject(true);
            modified.put("autochessPerm", acp);
            JSONObject pdelta = new JSONObject(true);
            pdelta.put("modified", modified);
            pdelta.put("deleted", new JSONObject(true));
            result.put("playerDataDelta", pdelta);
        } catch (Exception ignore) {
        }
        if (secretErr != null) {
            result.put("msg", secretErr);
        }
        // 2026-12-21：结算完成，删掉本局参战玩家行（旧实现 autochessBattlePlayer 只增不删）
        try {
            if (row != null && row.get("sceneId") != null) {
                com.hypergryph.arknights.core.dao.autochessBattleDao.deleteBattlePlayers(
                        String.valueOf(row.get("sceneId")));
            }
        } catch (Exception ignore) {
        }
        ArknightsApplication.LOGGER.info(
                "[autoChessPerm] settleGame 结算完成 kill={} win={} → farmCoin+{}(共{}) trophy+{}",
                killCnt, teamWin, farmCoinDelta, farmCoin, trophy);
        return result;
    }

    @PostMapping(
            value = {"/multiBattleFinish"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject multiBattleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String data = jsonBody == null ? "" : jsonBody.getString("data");
        String activityId = jsonBody == null ? "act3autochess" : jsonBody.getString("activityId");
        String sceneId = jsonBody == null ? null : jsonBody.getString("sceneId");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 卫戍对局结算 /autoChessPerm/multiBattleFinish sceneId="
                + (jsonBody == null ? null : jsonBody.getString("sceneId"))
                + " dataLen=" + (data == null ? 0 : data.length()));

        // 2026-12-21：多人对局中某玩家退出(105)后，客户端仍会发 multiBattleFinish 上报战报。
        // 若团队还有人存活继续：绝不能 finishBattle/清团队 → 只忽略该战报并清退出者个人 battleInfo。
        long callerUidMbf = 0L;
        try {
            List<Account> aMbf = userDao.queryAccountBySecret(secret);
            if (aMbf.size() == 1) {
                callerUidMbf = aMbf.get(0).getUid();
            }
        } catch (Exception ignore) {
        }
        if (sceneId != null && callerUidMbf > 0L) {
            try {
                if (com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                        .hasOtherActivePlayers(sceneId, callerUidMbf)) {
                    ArknightsApplication.LOGGER.info("[autoChessPerm] multiBattleFinish 来自多人对局退出者 scene={} uid={} → 忽略战报、不结束团队对局（仅清个人状态）",
                            sceneId, callerUidMbf);
                    try {
                        if (!com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                                .isPlayerQuit(sceneId, callerUidMbf)) {
                            com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer
                                    .handleExitFromHttp(sceneId, callerUidMbf, "多人放弃 multiBattleFinish");
                        }
                    } catch (Exception ignore) {
                    }
                    clearPlayerBattleInfoOnly(callerUidMbf, "多人放弃 multiBattleFinish");
                    JSONObject outMbf = new JSONObject(true);
                    outMbf.put("result", 0);
                    JSONObject dMbf = new JSONObject(true);
                    dMbf.put("modified", new JSONObject(true));
                    dMbf.put("deleted", new JSONObject(true));
                    outMbf.put("playerDataDelta", dMbf);
                    return outMbf;
                }
            } catch (Exception ignore) {
            }
        }

        // 战报解密：key = md5("pM6Umv*^hVQuB6t&" + login_time)，login_time = pushFlags.status
        if (data != null && !data.isEmpty() && sceneId != null) {
            try {
                List<Account> accounts = userDao.queryAccountBySecret(secret);
                if (accounts.size() == 1) {
                    Account account = accounts.get(0);
                    JSONObject userSyncData = JSONObject.parseObject(account.getUser());
                    long loginTs = userSyncData.getJSONObject("pushFlags").getLongValue("status");
                    JSONObject battle = com.hypergryph.arknights.core.decrypt.Utils
                            .BattleData_decrypt(data, String.valueOf(loginTs));
                    if (battle != null) {
                        // 2026-12-19：客户端解密战报 + 规则侧结果合并（补 teamWin/bossRecord/onStage*/teamInfo/modeId/bandId）
                        JSONObject merged = battle;
                        try {
                            if (com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.state(sceneId) != null) {
                                merged = com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.mergeClientReport(
                                        sceneId,
                                        com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.byTeam(sceneId),
                                        battle);
                            }
                        } catch (Exception me) {
                            ArknightsApplication.LOGGER.warn("[autoChessPerm] 合并规则结果失败 scene={}: {}", sceneId, me.toString());
                        }
                        // 2026-12-21：区分「单人暂退」与「放弃」——
                        //   暂退：372 → multiBattleFinish（客户端报告带 interrupt/giveUp）→ syncInfo 期望还能恢复；
                        //   放弃：随后还有 quitGame → settleGame。
                        // 旧实现这里无条件 finishBattle（state=2/endTs/snapshot=NULL）→ 暂退后 syncInfo 自愈清掉 battleInfo，
                        // 没有恢复数据。现在单人只暂存战报（result），保持对局 active + snapshot；quitGame 才真正结束。
                        String modeId = merged.getString("modeId");
                        if (modeId == null || modeId.isEmpty()) {
                            try {
                                java.util.Map<String, Object> brow =
                                        com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(sceneId);
                                if (brow != null && brow.get("modeId") != null) {
                                    modeId = String.valueOf(brow.get("modeId"));
                                }
                            } catch (Exception ignore) {
                            }
                        }
                        boolean singleModeFinish = modeId != null && modeId.startsWith("mode_single_");
                        if (singleModeFinish) {
                            com.hypergryph.arknights.core.dao.autochessBattleDao
                                    .setPendingResult(sceneId, merged.toJSONString());
                            ArknightsApplication.LOGGER.info("[autoChessPerm] 单人暂退/战报暂存 scene={}（不结束对局，等 quitGame 才结算；snapshot 保留用于恢复）",
                                    sceneId);
                        } else {
                            com.hypergryph.arknights.core.dao.autochessBattleDao
                                    .finishBattle(sceneId, merged.toJSONString());
                        }
                        JSONObject season = acpSeason(userSyncData, activityId);
                        // 官方单人退出时序（2612202333 抓包）：
                        //   372 → multiBattleFinish(返回空 delta) → syncInfo(仍带 battleInfo status=1,curRound=N)
                        //   → quitGame(返回 battleInfo status=2,curRound=0) → settleGame → syncInfo(无 battleInfo)
                        // 暂退时客户端不会发 quitGame，battleInfo/row/snapshot 必须保留；quitGame 才收尾清掉。
                        if (modeId != null && modeId.startsWith("mode_single_")) {
                            JSONObject bi = season.getJSONObject("battleInfo");
                            if (bi == null) {
                                bi = new JSONObject(true);
                                bi.put("modeId", modeId);
                                bi.put("gameId", sceneId);
                            }
                            int curRound = 1;
                            try {
                                com.hypergryph.arknights.game.autochessBattle.rules.AutoChessMatchState ms =
                                        com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.state(sceneId);
                                if (ms != null && ms.round > 0) {
                                    curRound = ms.round;
                                }
                            } catch (Exception ignore) {
                            }
                            bi.put("status", 1);
                            bi.put("curRound", curRound);
                            season.put("battleInfo", bi);
                        } else {
                            season.remove("battleInfo");
                        }
                        userDao.setUserData(account.getUid(), userSyncData);
                        ArknightsApplication.LOGGER.info("[autoChessPerm] 战报解密成功 scene={} 字段={}",
                                sceneId, battle.keySet());
                    } else {
                        ArknightsApplication.LOGGER.warn("[autoChessPerm] 战报解密失败 scene={}（loginTs={}）",
                                sceneId, loginTs);
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] 战报处理异常: {}", e.toString());
            }
        }
        // 兜底（解密失败/空 data 时也要保证单人 battleInfo 状态正确）：
        // 单人在 multiBattleFinish 后、quitGame 前，syncInfo 应带 battleInfo {status:1, curRound:N}
        try {
            if (sceneId != null && !sceneId.isEmpty()) {
                List<Account> accs = userDao.queryAccountBySecret(secret);
                if (accs.size() == 1) {
                    Account acc = accs.get(0);
                    JSONObject usd = JSONObject.parseObject(acc.getUser());
                    JSONObject season = acpSeason(usd, activityId);
                    JSONObject bi = season.getJSONObject("battleInfo");
                    String mode = bi == null ? null : bi.getString("modeId");
                    if (mode == null || mode.isEmpty()) {
                        try {
                            java.util.Map<String, Object> brow =
                                    com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(sceneId);
                            if (brow != null && brow.get("modeId") != null) {
                                mode = String.valueOf(brow.get("modeId"));
                            }
                        } catch (Exception ignore) {
                        }
                    }
                    if (mode != null && mode.startsWith("mode_single_")) {
                        if (bi == null) {
                            bi = new JSONObject(true);
                            bi.put("modeId", mode);
                            bi.put("gameId", sceneId);
                        }
                        int cr = 1;
                        try {
                            com.hypergryph.arknights.game.autochessBattle.rules.AutoChessMatchState ms =
                                    com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.state(sceneId);
                            if (ms != null && ms.round > 0) {
                                cr = ms.round;
                            }
                        } catch (Exception ignore) {
                        }
                        bi.put("status", 1);
                        bi.put("curRound", cr);
                        season.put("battleInfo", bi);
                        userDao.setUserData(acc.getUid(), usd);
                    }
                }
            }
        } catch (Exception ignore) {
        }
        // 官服返回：{"result":0,"playerDataDelta":{"modified":{},"deleted":{}}}
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    @PostMapping(
            value = {"/multiBattleStart"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject multiBattleStart(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 开始卫戍对局 /autoChessPerm/multiBattleStart " + jsonBody);
        String activityId = jsonBody == null ? "act3autochess" : jsonBody.getString("activityId");
        String sceneId = jsonBody == null ? null : jsonBody.getString("sceneId");
        JSONObject modified = new JSONObject(true);

        // 对局进行中：把 battleInfo 写进存档，syncInfo 靠它做「掉线重连恢复」
        if (sceneId != null && !sceneId.isEmpty()) {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts.size() == 1) {
                Account account = accounts.get(0);
                JSONObject userSyncData = JSONObject.parseObject(account.getUser());
                JSONObject season = acpSeason(userSyncData, activityId);
                String modeId = "mode_multi_normal";
                boolean rowActive = false;
                boolean liveMem = false;
                try {
                    java.util.Map<String, Object> row =
                            com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(sceneId);
                    if (row != null && row.get("modeId") != null) {
                        modeId = String.valueOf(row.get("modeId"));
                    } else {
                        // 对局行还没建（客户端 303 晚到/多人生成时序）时，别默认 mode_multi_normal：
                        // 先从内存 ctx 或房间表取真实模式，否则单人会被写成 multi_normal → syncInfo 自愈误清。
                        try {
                            com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.Ctx cM =
                                    com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.byTeam(sceneId);
                            if (cM != null && cM.modeId != null && !cM.modeId.isEmpty()) {
                                modeId = cM.modeId;
                            } else {
                                java.util.Map<String, Object> rm = com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(sceneId);
                                if (rm != null && rm.get("modeId") != null) {
                                    String rmMode = String.valueOf(rm.get("modeId"));
                                    if (rmMode.startsWith("mode_")) {
                                        modeId = rmMode;
                                    }
                                }
                            }
                        } catch (Exception ignore) {
                        }
                    }
                    boolean ended = row == null || row.get("endTs") != null
                            || (row.get("state") instanceof Number && ((Number) row.get("state")).intValue() >= 2);
                    long createTs = row != null && row.get("createTs") instanceof Number
                            ? ((Number) row.get("createTs")).longValue() : 0L;
                    // 2026-12-21：只有本进程创建、未结束的对局才允许写 battleInfo；过期/已结束的旧 scene
                    // （例如服重启后残留的上一局 gameId）绝不能覆盖成 mode_multi_normal，否则会卡死恢复流程。
                    rowActive = !ended && createTs >= PROCESS_START_SEC - 5L;
                    liveMem = com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.byTeam(sceneId) != null
                            || com.hypergryph.arknights.game.autochessRoom.RoomServer.hasLiveRoom(sceneId)
                            || com.hypergryph.arknights.game.autochessRoom.RoomServer.hasLiveRoom(teamIdOfRow(row));
                } catch (Exception ignored) {
                }
                if (!rowActive && !liveMem) {
                    ArknightsApplication.LOGGER.info("[autoChessPerm] multiBattleStart 忽略过期对局 scene={}（无活跃对局行/上下文，清理旧 battleInfo）",
                            sceneId);
                    clearBattleStateForUid(account.getUid(), "multiBattleStart 过期 scene");
                    JSONObject empty = new JSONObject(true);
                    empty.put("modified", new JSONObject(true));
                    empty.put("deleted", new JSONObject(true));
                    JSONObject rejected = new JSONObject(true);
                    rejected.put("result", 0);
                    rejected.put("playerDataDelta", empty);
                    return rejected;
                }
                JSONObject battleInfo = new JSONObject(true);
                battleInfo.put("modeId", modeId);
                battleInfo.put("gameId", sceneId);
                battleInfo.put("status", 1);   // 1=对局进行中/待退出确认；quitGame 后变 2
                battleInfo.put("curRound", 0);
                season.put("battleInfo", battleInfo);
                userDao.setUserData(account.getUid(), userSyncData);
                JSONObject one = new JSONObject(true);
                one.put(activityId, new JSONObject(true));
                JSONObject acp = new JSONObject(true);
                acp.put("seasons", one);
                modified.put("autochessPerm", acp);
                try {
                    com.hypergryph.arknights.core.dao.autochessBattleDao.startBattle(sceneId);
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[autoChessPerm] startBattle 落库失败: {}", e.toString());
                }
                ArknightsApplication.LOGGER.info("[autoChessPerm] 对局开始 scene={} mode={}", sceneId, modeId);
            }
        }
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        result.put("playerDataDelta", delta);
        return result;
    }

    @PostMapping(
            value = {"/createTeam"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject createTeam(@RequestHeader(value = "secret", required = false) String secret, @RequestBody JSONObject jsonBody, HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 创建卫戍协议房间/autoChessPerm/finishGuideBattle");
        JSONObject result = new JSONObject(true);
        JSONObject team = new JSONObject();
        String actId = jsonBody.getString("activityId");
        // 2026-12-19：房间表 modeId 要落客户端选择的真实模式（mode_multi_funny/normal/hard/abyss…），
        // 之前一律写 actId（act3autochess）→ normMode 只能兜底成 funny，选难度无效。
        String reqMode = jsonBody.getString("modeId");
        String roomMode = (reqMode != null && reqMode.startsWith("mode_")) ? reqMode : actId;
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            return createErrorResponse(400, "服务器维护中");
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return createErrorResponse(2, "账户验证失败");
        }

        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            return createErrorResponse(403, "账号已被封禁");
        }
        JSONObject userSyncData = JSONObject.parseObject(((Account)accounts.get(0)).getUser());
        Long uid = ((Account)accounts.get(0)).getUid();
        clearMultiQuitMark(uid);
        boolean soloMode = roomMode.startsWith("mode_single_");
        // 单人房与多人房共用房间服监听（6001 已验证可达；6000 同样监听，官方抓包单人是 6000）
        int roomPort = com.hypergryph.arknights.game.autochessRoom.AutoChessProtocol.port("room", 6001);
        String server = ArknightsApplication.serverConfig.getJSONObject("server").getString("ip") + ":" + roomPort;
        String teamId = randomTeamId();
        com.hypergryph.arknights.game.autochessRoom.RoomServer.rememberMatchFlags(teamId,
                jsonBody.getIntValue("matchOpt"), jsonBody.getIntValue("matchFlag"));
        com.hypergryph.arknights.game.autochessRoom.RoomServer.SOLO_GROUP.remove(teamId);
        for (int i = 0; i < 5; i++) {
            if (com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId) == null) {
                break;
            }
            teamId = randomTeamId();
        }
        // 落库：首次创建时写入 15 分钟有效期；已存在则复用（不刷新时间）
        try {
            java.util.Map<String, Object> existRoom =
                    com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
            if (existRoom == null) {
                com.hypergryph.arknights.core.dao.autochessRoomDao.createRoom(
                        teamId, uid, secret, roomMode, 900);
                ArknightsApplication.LOGGER.info("ACP createTeam 落库: team=" + teamId + " mode=" + roomMode + " ttl=900s");
            } else {
                ArknightsApplication.LOGGER.info("ACP createTeam 复用已有房间: team=" + teamId
                        + " expireTs=" + existRoom.get("expireTs"));
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("ACP createTeam 落库失败", e);
        }
        team.put("serverAddress", server);
        team.put("serverToken", secret);
        team.put("teamId", teamId);
        JSONObject modified = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        JSONObject nameCardStyle = userSyncData.getJSONObject("nameCardStyle");
        modified.put("nameCardStyle", nameCardStyle);
        JSONObject team1 = new JSONObject();
        team1.put("teamId", teamId);
        team1.put("startTs", (new Date()).getTime() / 1000L);
        team1.put("teamType", 2);
        // 官服 236-05/001-09：delta 结构 = autochessPerm.seasons.<actId>.{team:{teamId,startTs,teamType}, protectTs?(单人)}
        JSONObject actNode = new JSONObject();
        actNode.put("team", team1);
        if (soloMode) {
            actNode.put("protectTs", team1.getLongValue("startTs") + 20L);
        }
        JSONObject seasonsNode = new JSONObject();
        seasonsNode.put(actId, actNode);
        JSONObject acpDelta = new JSONObject();
        acpDelta.put("seasons", seasonsNode);
        modified.put("autochessPerm", acpDelta);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("result", 0);
        result.put("playerDataDelta", playerDataDelta);
        result.put("team", team);
        // 老存档缺 autochessPerm/seasons/<actId> 时链式解引用会 500（audit-d）
        JSONObject acpRoot = ensurePath(userSyncData, "autochessPerm");
        JSONObject seasonNode = ensurePath(acpRoot, "seasons", actId);
        seasonNode.put("team", team1);
        if (soloMode) {
            seasonNode.put("protectTs", team1.getLongValue("startTs") + 20L);
        }
        // 2026-12-21：新建房间 = 新开一局，清掉上一局残留的恢复信息 / 单人禁约选择（否则新局会带着旧 battleInfo 或旧选组）
        seasonNode.remove("battleInfo");
        seasonNode.remove("soloGroup");
        userDao.setUserData(uid, userSyncData);
        return result;
    }

    private JSONObject createErrorResponse(int code, String message) {
        JSONObject result = new JSONObject();
        result.put("result", code);
        result.put("msg", message);
        result.put("message", "server error");
        return result;
    }

    // 官服 teamId 字符集实测为 24 个符号（0-9 + a-n），对应 64 位整数的 base24 编码
    private static final char[] TEAM_ID_ALPHABET =
            "0123456789abcdefghijklmn".toCharArray();
    private static final java.security.SecureRandom TEAM_ID_RANDOM = new java.security.SecureRandom();

    /** 14 位 base24 随机串（0-9a-n），与官服 teamId 格式一致 */
    public static String randomTeamId() {
        StringBuilder sb = new StringBuilder(14);
        for (int i = 0; i < 14; i++) {
            sb.append(TEAM_ID_ALPHABET[TEAM_ID_RANDOM.nextInt(TEAM_ID_ALPHABET.length)]);
        }
        return sb.toString();
    }

    @PostMapping(
            value = {"/joinTeam"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject joinTeam(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 加入卫戍协议房间/autoChessPerm/joinTeam");
        ArknightsApplication.LOGGER.info("ACP joinTeam:" + jsonBody);

        JSONObject result = new JSONObject(true);
        String actId = jsonBody.getString("activityId");
        String teamId = jsonBody.getString("teamId");
        if (teamId == null || teamId.isEmpty()) {
            teamId = jsonBody.getString("teamID");
        }

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            return createErrorResponse(2, "账户验证失败");
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        clearMultiQuitMark(uid);

        java.util.Map<String, Object> room =
                com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
        if (room == null) {
            // 房间不存在或已过期
            ArknightsApplication.LOGGER.info("ACP joinTeam 房间不存在: " + teamId);
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("msg", "房间不存在或已过期");
            JSONObject delta = new JSONObject(true);
            delta.put("modified", new JSONObject(true));
            delta.put("deleted", new JSONObject(true));
            err.put("playerDataDelta", delta);
            return err;
        }

        // 2026-12-21：接受邀请加入别人的队伍时，先离开自己旧房间（官方 2612211300：A 建过自己的房 2cd8…，
        // 接受 B 邀请后 joinTeam 98dl…；旧房不留在房间表里当「当前队」）。
        try {
            String oldTeam = com.hypergryph.arknights.core.dao.autochessRoomDao.findTeamByUid(uid);
            if (oldTeam != null && !oldTeam.isEmpty() && !oldTeam.equals(teamId)) {
                com.hypergryph.arknights.core.dao.autochessRoomDao.leaveRoom(oldTeam, uid);
                ArknightsApplication.LOGGER.info("ACP joinTeam 离开旧房: old={} new={} uid={}", oldTeam, teamId, uid);
            }
        } catch (Exception ignore) {
        }

        // 登记成员（每人独立 token）
        try {
            com.hypergryph.arknights.core.dao.autochessRoomDao.joinRoom(teamId, uid, secret, false);
            // 2026-12-19：若建房时 modeId 仍落成活动 id（旧房/旧客户端），加入时按请求的 modeId 修正
            String jm = jsonBody.getString("modeId");
            Object curMode = room.get("modeId");
            if (jm != null && jm.startsWith("mode_")
                    && (curMode == null || !String.valueOf(curMode).startsWith("mode_"))) {
                com.hypergryph.arknights.core.dao.autochessRoomDao.updateMode(teamId, jm);
                ArknightsApplication.LOGGER.info("ACP joinTeam 修正房间模式: team=" + teamId + " mode=" + jm);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("ACP joinTeam 落库失败", e);
        }

        // 有新成员加入 → 主动把最新 802 推给房间里所有人（房主才能立刻看到）
        try {
            com.hypergryph.arknights.game.autochessRoom.RoomServer.pushToRoom(teamId);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("ACP joinTeam 推送 802 失败", e);
        }

        JSONObject server = ArknightsApplication.serverConfig.getJSONObject("server");
        int roomPort = com.hypergryph.arknights.game.autochessRoom.AutoChessProtocol.port("room", 6001);
        String address = server.getString("ip") + ":" + roomPort;
        String actKey = actId == null || actId.isEmpty() ? "act3autochess" : actId;

        JSONObject team = new JSONObject(true);
        team.put("teamId", teamId);
        team.put("serverAddress", address);
        team.put("serverToken", secret);

        // 官服 2612211300 joinTeam 响应/存档：autochessPerm.seasons.<act>.team = {teamId,startTs,teamType:2}
        Object startTs = room.get("createTs");
        long sTs = startTs instanceof Number ? ((Number) startTs).longValue()
                : (new java.util.Date()).getTime() / 1000L;
        JSONObject team1 = new JSONObject(true);
        team1.put("teamId", teamId);
        team1.put("startTs", sTs);
        team1.put("teamType", 2);

        JSONObject userSyncData = JSONObject.parseObject(account.getUser());
        JSONObject nameCardStyle = userSyncData == null ? null : userSyncData.getJSONObject("nameCardStyle");
        JSONObject modified = new JSONObject(true);
        if (nameCardStyle != null) {
            modified.put("nameCardStyle", nameCardStyle);
        }
        JSONObject actNode = new JSONObject(true);
        actNode.put("team", team1);
        JSONObject seasonsNode = new JSONObject(true);
        seasonsNode.put(actKey, actNode);
        JSONObject acpDelta = new JSONObject(true);
        acpDelta.put("seasons", seasonsNode);
        modified.put("autochessPerm", acpDelta);

        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        result.put("result", 0);
        result.put("team", team);
        result.put("playerDataDelta", playerDataDelta);
        // 2026-12-21：加入者存档也要写 team（之前只回 delta 不落库 → 邀请发件人取不到队伍 / syncInfo 不一致）
        if (userSyncData != null) {
            try {
                JSONObject seasonNode = ensurePath(ensurePath(userSyncData, "autochessPerm"), "seasons", actKey);
                seasonNode.put("team", team1);
                seasonNode.remove("battleInfo");
                seasonNode.remove("soloGroup");
                userDao.setUserData(uid, userSyncData);
            } catch (Exception eJT) {
                ArknightsApplication.LOGGER.warn("ACP joinTeam 写存档失败 uid=" + uid + ": " + eJT);
            }
        }
        ArknightsApplication.LOGGER.info("ACP joinTeam ok: team=" + teamId + " uid=" + uid + " addr=" + address);
        return result;
    }

    // ══════════════════════════════════════════════════════════════════
    // 棋池管理 / 联机场景（抓包契约，官方 2.8.01）
    // ══════════════════════════════════════════════════════════════════

    /** 取/建 autochessPerm.seasons[actId] */
    private static JSONObject acpSeason(JSONObject userSyncData, String actId) {
        JSONObject acp = userSyncData.getJSONObject("autochessPerm");
        if (acp == null) {
            acp = new JSONObject(true);
            userSyncData.put("autochessPerm", acp);
        }
        JSONObject seasons = acp.getJSONObject("seasons");
        if (seasons == null) {
            seasons = new JSONObject(true);
            acp.put("seasons", seasons);
        }
        JSONObject node = seasons.getJSONObject(actId);
        if (node == null) {
            node = new JSONObject(true);
            seasons.put(actId, node);
        }
        return node;
    }

    /** 构造 {playerDataDelta:{modified:{autochessPerm:{seasons:{actId:delta}}},deleted:{}}} */
    private static JSONObject acpDelta(String actId, JSONObject delta) {
        JSONObject one = new JSONObject(true);
        one.put(actId, delta);
        JSONObject acp = new JSONObject(true);
        acp.put("seasons", one);
        JSONObject modified = new JSONObject(true);
        modified.put("autochessPerm", acp);
        JSONObject pdd = new JSONObject(true);
        pdd.put("playerDataDelta", new JSONObject(true));
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    /** 取/建赛季的 chessSquad */
    private static JSONObject chessSquadOf(JSONObject season) {
        JSONObject squad = season.getJSONObject("chessSquad");
        if (squad == null) {
            squad = new JSONObject(true);
            season.put("chessSquad", squad);
        }
        return squad;
    }

    private JSONObject acpFail(long uid, String secret, HttpServletResponse response, String msg) {
        JSONObject out = new JSONObject(true);
        out.put("result", 1);
        out.put("msg", msg);
        out.put("message", msg);
        return out;
    }

    /**
     * 2026-12-22 官服抓包 2612221833：卫戍协议换终端主题（皮肤）。
     * <pre>
     * POST /autoChessPerm/chooseSkin {"skinId":"ac_n_iron"}
     * → {"playerDataDelta":{"modified":{"autochessPerm":{"skinSelect":"ac_n_iron"}},"deleted":{}}}
     * </pre>
     * 写 {@code autochessPerm.skinSelect}；可选主题来自 {@code activity_table.autoChessData.skinDataDict}，
     * 必须已拥有（{@code autochessPerm.skins[skinId]}）。{@link #syncAutochessSkins} 只按 inventory 补发主题
     * （inv 里有 ac_n_iron 才会进 skins；不再自动送）；没有 inv/未拥有（如 ac_s_closur）选它会返回失败。
     * 成功后立即失效 Op300 账号缓存，下一场对局 profile.autoChessSkin 即用新主题。
     */
    @PostMapping(value = {"/chooseSkin"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject chooseSkin(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        String skinId = jsonBody == null ? null : jsonBody.getString("skinId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/chooseSkin skinId=" + skinId);
        if (skinId == null || skinId.trim().isEmpty()) {
            return acpFail(0L, secret, response, "skinId 不能为空");
        }
        skinId = skinId.trim();
        if (!ArknightsApplication.enableServer) {
            return acpFail(0L, secret, response, "服务器维护中");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return acpFail(0L, secret, response, "账户验证失败");
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            return createErrorResponse(403, "账号已被封禁");
        }
        final long uid = account.getUid();
        final String target = skinId;
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                return acpFail(0L, secret, response, "账户验证失败");
            }
            JSONObject userData;
            try {
                userData = JSONObject.parseObject(fresh.get(0).getUser());
                if (userData == null) {
                    return acpFail(0L, secret, response, "用户数据损坏");
                }
            } catch (Exception e) {
                return acpFail(0L, secret, response, "用户数据损坏");
            }
            // 先归一 skins / skinSelect（老存档补非限时主题）
            syncAutochessSkins(userData);
            JSONObject acp = ensurePath(userData, "autochessPerm");
            JSONObject skins = acp.getJSONObject("skins");
            JSONObject dict = autochessSkinDict();
            if (dict.getJSONObject(target) == null) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] chooseSkin 未知主题 uid={} skinId={}", uid, target);
                return acpFail(0L, secret, response, "未知的卫戍协议主题: " + target);
            }
            if (skins == null || skins.getJSONObject(target) == null) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] chooseSkin 主题未解锁 uid={} skinId={} owned={}",
                        uid, target, skins == null ? "[]" : skins.keySet());
                return acpFail(0L, secret, response, "该卫戍协议主题尚未解锁: " + target);
            }
            acp.put("skinSelect", target);
            userDao.setUserData(uid, userData);
            // 让下一场 Op300 profile 立即用新主题（账号缓存 TTL 120s，这里主动失效）
            try {
                com.hypergryph.arknights.game.autochessBattle.Op300.invalidateAccount(uid);
            } catch (Exception ignore) {
            }
            JSONObject acpDelta = new JSONObject(true);
            acpDelta.put("skinSelect", target);
            JSONObject modified = new JSONObject(true);
            modified.put("autochessPerm", acpDelta);
            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            out.put("playerDataDelta", pdd);
            ArknightsApplication.LOGGER.info("[autoChessPerm] chooseSkin 成功 uid={} skinSelect={}（已失效 Op300 账号缓存）",
                    uid, target);
            return out;
        }
    }

    /**
     * 2026-12-22 官服抓包 2612221856：卫戍协议编队——把棋池里的槽位恢复为玩家自己的棋子
     * （移除助战/DIY 覆盖）。注意官服语义不是删 key，而是把该 chessId 恢复成 backup 版本：
     * <pre>
     * POST {"actId":"act3autochess","chessId":"chess_char_3_11_a"}
     * → {"playerDataDelta":{"modified":{"autochessPerm":{"seasons":{"act3autochess":{"chessSquad":{
     *      "chess_char_3_11_a":{"chessId":"chess_char_3_11_a","charId":"char_609_acguad","type":1,
     *        "potentialRank":0,"cultivateEffect":null,"skillIndex":2,"currentEquip":"uniequip_002_acguad",
     *        "skin":"char_609_acguad#1","assistInfo":null}}}}}},"deleted":{}}}
     * </pre>
     * 恢复值来自 charShopChessDatas[chessId] 的 backup* 字段
     * （backupCharId / backupCharSkillIndex / backupCharUniEquipId / backupCharPotRank），skin = backupCharId + "#1"。
     */
    @PostMapping(value = {"/removeChessPoolChar"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject removeChessPoolChar(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        String actId = jsonBody == null ? null : jsonBody.getString("actId");
        String chessId = jsonBody == null ? null : jsonBody.getString("chessId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/removeChessPoolChar actId=" + actId + " chessId=" + chessId);
        if (actId == null || chessId == null) {
            return acpFail(0L, secret, response, "actId / chessId 不能为空");
        }
        if (!ArknightsApplication.enableServer) {
            return acpFail(0L, secret, response, "服务器维护中");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return acpFail(0L, secret, response, "账户验证失败");
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            return createErrorResponse(403, "账号已被封禁");
        }
        final long uid = account.getUid();
        JSONObject shopEntry = com.hypergryph.arknights.game.autochessBattle.Op300.autoChessShopEntry(chessId);
        String backupCharId = shopEntry == null ? null : shopEntry.getString("backupCharId");
        JSONObject entryOut = null;
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                return acpFail(0L, secret, response, "账户验证失败");
            }
            JSONObject userSyncData = JSONObject.parseObject(fresh.get(0).getUser());
            if (userSyncData == null) {
                return acpFail(0L, secret, response, "用户数据损坏");
            }
            JSONObject season = acpSeason(userSyncData, actId);
            JSONObject squad = chessSquadOf(season);
            JSONObject old = squad.getJSONObject(chessId);
            if (backupCharId != null && !backupCharId.isEmpty()) {
                JSONObject own = new JSONObject(true);
                own.put("chessId", chessId);
                own.put("charId", backupCharId);
                own.put("type", 1);                      // 1 = 玩家自己的棋子
                own.put("potentialRank", shopEntry.getIntValue("backupCharPotRank"));
                own.put("cultivateEffect", null);
                own.put("skillIndex", shopEntry.getIntValue("backupCharSkillIndex"));
                String equip = shopEntry.getString("backupCharUniEquipId");
                own.put("currentEquip", equip == null || equip.isEmpty() ? null : equip);
                own.put("skin", backupCharId + "#1");
                own.put("assistInfo", null);
                squad.put(chessId, own);
                entryOut = own;
            } else {
                // 表里没有 backup（DIY 槽位 / 未知棋子）：沿用旧语义删掉这一条
                squad.remove(chessId);
                entryOut = old;
            }
            userDao.setUserData(uid, userSyncData);
        }
        // 官服响应：modified.chessSquad 只放「本次变化的这一条」，deleted 为空
        JSONObject changed = new JSONObject(true);
        if (entryOut != null) {
            changed.put(chessId, entryOut);
        }
        JSONObject delta = new JSONObject(true);
        delta.put("chessSquad", changed);
        JSONObject result = acpDelta(actId, delta);
        ArknightsApplication.LOGGER.info("[autoChessPerm] removeChessPoolChar {} → 恢复 charId={}（type={}）",
                chessId, entryOut == null ? "-" : entryOut.getString("charId"),
                entryOut == null ? "-" : entryOut.getIntValue("type"));
        return result;
    }

    /**
     * 2026-12-22 官服抓包 2612221856：卫戍协议编队——设置 DIY 棋子池。
     * <pre>
     * POST {"actId":"act3autochess","diyChessPool":{
     *   "chess_char_6_diy1_a":{"skillIndex":0,"currentEquip":"uniequip_001_cerber",
     *                          "diyChar":"char_2013_cerber","origChessId":null}}}
     * → {"playerDataDelta":{"modified":{"autochessPerm":{"seasons":{"act3autochess":{"chessSquad":{
     *       "chess_char_6_diy1_a":{…,"type":3,"cultivateEffect":"aceffect_char_1","skin":"char_2013_cerber#2",
     *                              "diyBackupChessId":null}}}}},"deleted":{}}}}
     * </pre>
     * modified.chessSquad 只回本次提交的条目；不在本次提交里的旧 type=3 DIY 槽位删掉，走 deleted。
     */
    @PostMapping(value = {"/setChessPoolDiyChar"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setChessPoolDiyChar(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        String actId = jsonBody == null ? null : jsonBody.getString("actId");
        JSONObject diy = jsonBody == null ? null : jsonBody.getJSONObject("diyChessPool");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/setChessPoolDiyChar actId=" + actId
                + " 条目=" + (diy == null ? 0 : diy.size()));
        if (actId == null || diy == null) {
            return acpFail(0L, secret, response, "actId / diyChessPool 不能为空");
        }
        if (!ArknightsApplication.enableServer) {
            return acpFail(0L, secret, response, "服务器维护中");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return acpFail(0L, secret, response, "账户验证失败");
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            return createErrorResponse(403, "账号已被封禁");
        }
        final long uid = account.getUid();
        JSONObject built = new JSONObject(true);
        JSONArray staleDiy = new JSONArray();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                return acpFail(0L, secret, response, "账户验证失败");
            }
            JSONObject userSyncData = JSONObject.parseObject(fresh.get(0).getUser());
            if (userSyncData == null) {
                return acpFail(0L, secret, response, "用户数据损坏");
            }
            JSONObject season = acpSeason(userSyncData, actId);
            JSONObject squad = chessSquadOf(season);
            for (String chessId : diy.keySet()) {
                JSONObject src = diy.getJSONObject(chessId);
                if (src == null) {
                    continue;
                }
                String diyChar = src.getString("diyChar");
                if (diyChar == null || diyChar.isEmpty()) {
                    continue;
                }
                JSONObject item = new JSONObject(true);
                item.put("chessId", chessId);
                item.put("charId", diyChar);
                item.put("type", 3);                     // 3 = DIY 槽位
                item.put("potentialRank", 0);
                // 官服 DIY 棋子固定带 aceffect_char_1
                item.put("cultivateEffect", "aceffect_char_1");
                item.put("skillIndex", src.getIntValue("skillIndex"));
                item.put("currentEquip", src.getString("currentEquip"));
                item.put("skin", diyChar + "#2");
                item.put("diyBackupChessId", src.get("origChessId"));
                squad.put(chessId, item);
                built.put(chessId, item);
                ArknightsApplication.LOGGER.info("[autoChessPerm] DIY 棋子 {} → {}（{}）",
                        chessId, diyChar, src.getString("currentEquip"));
            }
            // 不在本次提交里的旧 DIY 槽位（type=3）删掉，并通过 deleted 告知客户端
            for (String oldChessId : new java.util.ArrayList<>(squad.keySet())) {
                if (diy.containsKey(oldChessId)) {
                    continue;
                }
                JSONObject old = squad.getJSONObject(oldChessId);
                if (old != null && old.getIntValue("type") == 3) {
                    squad.remove(oldChessId);
                    staleDiy.add(oldChessId);
                }
            }
            userDao.setUserData(uid, userSyncData);
        }
        JSONObject delta = new JSONObject(true);
        delta.put("chessSquad", built);
        JSONObject result = acpDelta(actId, delta);
        // 官方响应带 deleted.autochessPerm.seasons[actId].chessSquad = [旧 chessId]
        if (!staleDiy.isEmpty()) {
            JSONObject squadDeleted = new JSONObject(true);
            squadDeleted.put("chessSquad", staleDiy);
            JSONObject seasonDeleted = new JSONObject(true);
            seasonDeleted.put(actId, squadDeleted);
            JSONObject acpDeleted = new JSONObject(true);
            acpDeleted.put("seasons", seasonDeleted);
            JSONObject deleted = new JSONObject(true);
            deleted.put("autochessPerm", acpDeleted);
            result.getJSONObject("playerDataDelta").put("deleted", deleted);
            ArknightsApplication.LOGGER.info("[autoChessPerm] 清理旧 DIY 槽位 {} 个: {}",
                    staleDiy.size(), staleDiy.toJSONString());
        }
        return result;
    }

    /**
     * 2026-12-22 官服抓包 2612221856：卫戍协议编队——给棋子槽设置好友的助战棋。
     * <pre>
     * POST {"actId":"act3autochess","assistChessId":"chess_char_3_11_a","assistUid":"43083173"}
     * → {"playerDataDelta":{"modified":{"autochessPerm":{"seasons":{"act3autochess":{"chessSquad":{
     *      "chess_char_3_11_a":{"chessId":"chess_char_3_11_a","charId":"char_263_skadi","tmplId":null,"type":2,
     *        "potentialRank":0,"cultivateEffect":null,"skillIndex":1,"currentEquip":"uniequip_002_skadi",
     *        "skin":"char_263_skadi#2",
     *        "assistInfo":{"uid":"43083173","nickName":"ヽ备注的情","nickNumber":"1023","alias":""}}}}}}},"deleted":{}}}
     * </pre>
     * 字段来源：charShopChessDatas[assistChessId] 的 charId / defaultSkillIndex / defaultUniEquipId；
     * assistInfo 取好友存档 status（nickName/nickNumber），alias 取我的好友备注（没有则 ""）。
     */
    @PostMapping(value = {"/setChessPoolAssist"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setChessPoolAssist(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        String actId = jsonBody == null ? null : jsonBody.getString("actId");
        String assistChessId = jsonBody == null ? null : jsonBody.getString("assistChessId");
        long assistUid = 0L;
        try {
            assistUid = jsonBody == null ? 0L : jsonBody.getLongValue("assistUid");
        } catch (Exception ignore) {
        }
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/setChessPoolAssist actId=" + actId
                + " assistChessId=" + assistChessId + " assistUid=" + assistUid);
        if (actId == null || assistChessId == null || assistUid <= 0L) {
            return acpFail(0L, secret, response, "actId / assistChessId / assistUid 不能为空");
        }
        if (!ArknightsApplication.enableServer) {
            return acpFail(0L, secret, response, "服务器维护中");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return acpFail(0L, secret, response, "账户验证失败");
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            return createErrorResponse(403, "账号已被封禁");
        }
        final long uid = account.getUid();
        JSONObject shopEntry = com.hypergryph.arknights.game.autochessBattle.Op300.autoChessShopEntry(assistChessId);
        String charId = shopEntry == null ? null : shopEntry.getString("charId");
        if (charId == null || charId.isEmpty()) {
            return acpFail(0L, secret, response, "未知的棋子: " + assistChessId);
        }
        // 助战提供者存檔
        List<Account> fAcc = userDao.queryAccountByUid(assistUid);
        if (fAcc == null || fAcc.isEmpty()) {
            return acpFail(0L, secret, response, "未找到助战玩家: " + assistUid);
        }
        String nickName = "";
        String nickNumber = "";
        try {
            JSONObject fUser = JSONObject.parseObject(fAcc.get(0).getUser());
            JSONObject fStatus = fUser == null ? null : fUser.getJSONObject("status");
            if (fStatus != null) {
                nickName = fStatus.getString("nickName") == null ? "" : fStatus.getString("nickName");
                nickNumber = fStatus.getString("nickNumber") == null ? "" : fStatus.getString("nickNumber");
            }
        } catch (Exception ignore) {
        }
        // 我的好友备注 alias
        String alias = "";
        try {
            JSONObject myFriend = account.getFriend() == null ? null : JSONObject.parseObject(account.getFriend());
            JSONArray fl = myFriend == null ? null : myFriend.getJSONArray("list");
            for (int i = 0; fl != null && i < fl.size(); i++) {
                Object el = fl.get(i);
                long fu = 0L;
                String al = "";
                if (el instanceof JSONObject) {
                    fu = ((JSONObject) el).getLongValue("uid");
                    String a = ((JSONObject) el).getString("alias");
                    if (a != null) {
                        al = a;
                    }
                } else if (el != null) {
                    try {
                        fu = Long.parseLong(String.valueOf(el).trim());
                    } catch (Exception ignore) {
                    }
                }
                if (fu == assistUid) {
                    alias = al;
                    break;
                }
            }
        } catch (Exception ignore) {
        }
        int skillIndex = shopEntry.getIntValue("defaultSkillIndex");
        String equip = shopEntry.getString("defaultUniEquipId");
        JSONObject entry = new JSONObject(true);
        entry.put("chessId", assistChessId);
        entry.put("charId", charId);
        entry.put("tmplId", null);
        entry.put("type", 2);                            // 2 = 好友助战
        entry.put("potentialRank", 0);
        entry.put("cultivateEffect", null);
        entry.put("skillIndex", skillIndex);
        entry.put("currentEquip", equip == null || equip.isEmpty() ? null : equip);
        entry.put("skin", charId + "#2");
        JSONObject assistInfo = new JSONObject(true);
        assistInfo.put("uid", String.valueOf(assistUid));
        assistInfo.put("nickName", nickName);
        assistInfo.put("nickNumber", nickNumber);
        assistInfo.put("alias", alias);
        entry.put("assistInfo", assistInfo);
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                return acpFail(0L, secret, response, "账户验证失败");
            }
            JSONObject userSyncData = JSONObject.parseObject(fresh.get(0).getUser());
            if (userSyncData == null) {
                return acpFail(0L, secret, response, "用户数据损坏");
            }
            JSONObject season = acpSeason(userSyncData, actId);
            JSONObject squad = chessSquadOf(season);
            squad.put(assistChessId, entry);
            userDao.setUserData(uid, userSyncData);
        }
        JSONObject changed = new JSONObject(true);
        changed.put(assistChessId, entry);
        JSONObject delta = new JSONObject(true);
        delta.put("chessSquad", changed);
        JSONObject result = acpDelta(actId, delta);
        ArknightsApplication.LOGGER.info("[autoChessPerm] setChessPoolAssist {} → 助战 {}（uid={} {}）",
                assistChessId, charId, assistUid, nickName);
        return result;
    }

    /**
     * 2026-12-22 官服抓包 2612221856：卫戍协议编队——按干员查好友/路人助战列表。
     * <pre>
     * POST {"actId":"act3autochess","charId":"char_263_skadi"}
     * → {"assistList":[{"uid":"43083173","aliasName":"","nickName":"ヽ备注的情","nickNumber":"1023",
     *      "level":22,"avatarId":"0","avatar":{…},"lastOnlineTime":1797449325,"assistCharList":[…],
     *      "powerScore":85.71875,"isFriend":false,"canRequestFriend":true,"assistSlotIndex":1,
     *      "secretary":"char_209_ardign","secretarySkinId":"char_209_ardign#1","secretarySkinSp":false}],
     *    "playerDataDelta":{"modified":{},"deleted":{}}}
     * </pre>
     * 先列好友，再按干员职业从 account.assistCharList 列里捞路人（SearchAssistCharList），按 charId 过滤。
     */
    @PostMapping(value = {"/getFriendCharAssistList"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getFriendCharAssistList(@RequestHeader(value = "secret", required = false) String secret,
                                              @RequestBody(required = false) JSONObject jsonBody,
                                              HttpServletRequest request, HttpServletResponse response) {
        String actId = jsonBody == null ? null : jsonBody.getString("actId");
        String charId = jsonBody == null ? null : jsonBody.getString("charId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/getFriendCharAssistList actId=" + actId + " charId=" + charId);
        if (actId == null || charId == null || charId.isEmpty()) {
            return acpFail(0L, secret, response, "actId / charId 不能为空");
        }
        if (!ArknightsApplication.enableServer) {
            return acpFail(0L, secret, response, "服务器维护中");
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return acpFail(0L, secret, response, "账户验证失败");
        }
        Account me = accounts.get(0);
        if (me.getBan() == 1L) {
            response.setStatus(500);
            return createErrorResponse(403, "账号已被封禁");
        }
        final long myUid = me.getUid();
        JSONArray assistList = new JSONArray();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        java.util.Set<Long> friendUids = new java.util.HashSet<>();
        // ① 好友
        try {
            JSONObject myFriend = me.getFriend() == null ? null : JSONObject.parseObject(me.getFriend());
            JSONArray list = myFriend == null ? null : myFriend.getJSONArray("list");
            for (int i = 0; list != null && i < list.size(); i++) {
                Object el = list.get(i);
                long fu = 0L;
                String alias = "";
                if (el instanceof JSONObject) {
                    fu = ((JSONObject) el).getLongValue("uid");
                    String a = ((JSONObject) el).getString("alias");
                    if (a != null) {
                        alias = a;
                    }
                } else if (el != null) {
                    try {
                        fu = Long.parseLong(String.valueOf(el).trim());
                    } catch (Exception ignore) {
                    }
                }
                if (fu <= 0 || fu == myUid) {
                    continue;
                }
                friendUids.add(fu);
                if (!seen.add(fu)) {
                    continue;
                }
                JSONObject entry = assistEntryFor(fu, alias, charId, true);
                if (entry != null) {
                    assistList.add(entry);
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] getFriendCharAssistList 好友分支失败: {}", e.toString());
        }
        // ② 路人：按干员职业从 account.assistCharList 列捞，再按 charId 过滤
        String profession = null;
        try {
            JSONObject cfg = ArknightsApplication.characterJson.getJSONObject(charId);
            profession = cfg == null ? null : cfg.getString("profession");
        } catch (Exception ignore) {
        }
        if (profession != null) {
            try {
                List<com.hypergryph.arknights.core.pojo.SearchAssistCharList> cand =
                        userDao.SearchAssistCharList("$." + profession);
                if (cand != null) {
                    for (com.hypergryph.arknights.core.pojo.SearchAssistCharList s : cand) {
                        long u;
                        try {
                            u = s.getUid();
                        } catch (Exception e) {
                            continue;
                        }
                        if (u <= 0 || u == myUid || !seen.add(u)) {
                            continue;
                        }
                        JSONObject entry = assistEntryFor(u, "", charId, friendUids.contains(u));
                        if (entry != null) {
                            assistList.add(entry);
                        }
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] getFriendCharAssistList 路人检索失败: {}", e.toString());
            }
        }
        JSONObject out = new JSONObject(true);
        out.put("assistList", assistList);
        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", new JSONObject(true));
        pdd.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", pdd);
        ArknightsApplication.LOGGER.info("[autoChessPerm] getFriendCharAssistList charId={} → {} 条", charId, assistList.size());
        return out;
    }

    /** 取某 uid 的助战条目（按 charId 匹配）；没有该干员/账号不存在返回 null。 */
    private static JSONObject assistEntryFor(long uid, String alias, String charId, boolean isFriend) {
        try {
            List<com.hypergryph.arknights.core.pojo.UserInfo> infos = userDao.queryUserInfo(uid);
            if (infos == null || infos.isEmpty()) {
                return null;
            }
            com.hypergryph.arknights.core.pojo.UserInfo info = infos.get(0);
            JSONObject status = info.getStatus() == null ? null : JSONObject.parseObject(info.getStatus());
            JSONObject chars = info.getChars() == null ? null : JSONObject.parseObject(info.getChars());
            JSONArray slots = info.getSocialAssistCharList() == null ? null
                    : JSONArray.parseArray(info.getSocialAssistCharList());
            return quest.buildAssistEntryForChar(String.valueOf(uid), alias, status, chars, slots, charId, isFriend);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] 助战条目 {} 组装失败: {}", uid, e.toString());
            return null;
        }
    }

    /**
     * 取联机对局场景地址。
     * <pre>POST {"actId":"act3autochess","gameId":"506fd1en849c26"}
     * → {"result":0,"sceneId":"…","address":"ip:port","token":"…"}</pre>
     * 官服给的是联机服地址；本地服返回自己的 TCP 地址，token 用 uid+gameId+时间戳派生。
     */
    @PostMapping(value = {"/getSceneInfo"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getSceneInfo(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        String actId = jsonBody == null ? "act3autochess" : jsonBody.getString("actId");
        String gameId = jsonBody == null ? null : jsonBody.getString("gameId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/getSceneInfo actId=" + actId + " gameId=" + gameId);
        if (!ArknightsApplication.enableServer) {
            JSONObject out = new JSONObject(true);
            out.put("result", 1);
            out.put("msg", "服务器维护中");
            return out;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject out = new JSONObject(true);
            out.put("result", 2);
            out.put("msg", "账户验证失败");
            return out;
        }
        Account account = accounts.get(0);
        String address;
        try {
            // 2026-12-19 修复：config 的 server 节点没有 port（只有 http/https/autochess），
            // 之前返回 "ip:null"；对局服端口与 RoomServer 802 同源（server.autochess.multiServer，默认 6101）
            JSONObject server = ArknightsApplication.serverConfig.getJSONObject("server");
            address = server.getString("ip") + ":"
                    + com.hypergryph.arknights.game.autochessRoom.AutoChessProtocol.port("multiServer", 6101);
        } catch (Exception e) {
            address = "127.0.0.1:6101";
        }
        long now = ArknightsApplication.getTimestamp();
        String raw = account.getUid() + "|" + (gameId == null ? "" : gameId) + "|" + now;
        String token;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            token = sb + "-" + now;
        } catch (Exception e) {
            token = Long.toHexString(raw.hashCode()) + "-" + now;
        }
        JSONObject out = new JSONObject(true);
        out.put("result", 0);
        out.put("sceneId", gameId == null ? "" : gameId);
        out.put("address", address);
        out.put("token", token);
        JSONObject modified = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", playerDataDelta);
        return out;
    }

    /**
     * 查询匹配状态（客户端在匹配界面轮询）。
     * <pre>POST {"activityId":"act3autochess","needLeave":1} → {"result":1}</pre>
     * result=1 与官服一致（无可用匹配 / 已离开队列）。
     */
    @PostMapping(value = {"/queryMatch"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject queryMatch(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        String activityId = jsonBody == null ? null : jsonBody.getString("activityId");
        int needLeave = jsonBody == null ? 0 : jsonBody.getIntValue("needLeave");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /autoChessPerm/queryMatch activityId=" + activityId + " needLeave=" + needLeave);
        JSONObject out = new JSONObject(true);
        out.put("result", 1);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", playerDataDelta);
        return out;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // 2026-12-21 真机：多人「局外放弃」/ 残留 battleInfo 自愈 / 单人禁约选组跨重启持久化
    // ═══════════════════════════════════════════════════════════════════════

    /** 本进程启动时刻（秒）。用于识别「服重启前遗留的对局」——内存上下文已丢，不能假装还能恢复。 */
    public static final long PROCESS_START_SEC = System.currentTimeMillis() / 1000L;

    /** 进程内唯一的对局表（autochessBattle）行 teamId。 */
    static String teamIdOfRow(java.util.Map<String, Object> row) {
        if (row == null) {
            return null;
        }
        Object t = row.get("teamId");
        if (t != null && !String.valueOf(t).isEmpty()) {
            return String.valueOf(t);
        }
        Object s = row.get("sceneId");
        return s == null ? null : String.valueOf(s);
    }

    /**
     * 客户端「放弃多人模式」时会直接连战斗服发 105（不结算），然后期望 syncInfo 不再带 battleInfo；
     * 另外服重启后内存上下文丢失，旧 battleInfo 也不能再恢复。这里统一清理：账号 season 的
     * battleInfo/team/soloGroup + 战斗行标记放弃 + 房间/上下文/规则缓存释放。
     */
    public static void clearBattleStateForUid(long uid, String reason) {
        clearBattleStateForUid(uid, reason, null);
    }

    /**
     * @param sceneOverride 账号存档里没有 battleInfo 时的兜底对局号（例如 105 放弃时连接已带 teamId/
     *                      或测试/异常路径未走 multiBattleStart）；不能因为存档缺 battleInfo 就漏删 battlePlayer/房间。
     */
    public static void clearBattleStateForUid(long uid, String reason, String sceneOverride) {
        try {
            List<Account> accounts = userDao.queryAccountByUid(uid);
            if (accounts.size() != 1) {
                return;
            }
            Account account = accounts.get(0);
            JSONObject userSyncData = JSONObject.parseObject(account.getUser());
            JSONObject season = acpSeason(userSyncData, "act3autochess");
            JSONObject oldBi = season == null ? null : season.getJSONObject("battleInfo");
            String gameId = oldBi == null ? null : oldBi.getString("gameId");
            if ((gameId == null || gameId.isEmpty()) && sceneOverride != null && !sceneOverride.isEmpty()) {
                gameId = sceneOverride;
            }
            if (season != null) {
                season.remove("battleInfo");
                season.remove("team");
                season.remove("soloGroup");
            }
            userDao.setUserData(uid, userSyncData);
            if (gameId != null && !gameId.isEmpty()) {
                String teamId = gameId;
                try {
                    java.util.Map<String, Object> row =
                            com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(gameId);
                    if (row != null) {
                        String tt = teamIdOfRow(row);
                        if (tt != null && !tt.isEmpty()) {
                            teamId = tt;
                        }
                        Object endTs = row.get("endTs");
                        if (endTs == null) {
                            JSONObject res = new JSONObject(true);
                            res.put("abandoned", true);
                            res.put("reason", reason == null ? "" : reason);
                            com.hypergryph.arknights.core.dao.autochessBattleDao.finishBattle(gameId, res.toJSONString());
                        }
                    }
                    java.util.Map<String, Object> room =
                            com.hypergryph.arknights.core.dao.autochessRoomDao.queryRoom(teamId);
                    if (room != null) {
                        Object owner = room.get("ownerUid");
                        boolean ownerIsMe = owner instanceof Number && ((Number) owner).longValue() == uid;
                        String mode = room.get("modeId") == null ? "" : String.valueOf(room.get("modeId"));
                        if (ownerIsMe || mode.startsWith("mode_single_")) {
                            com.hypergryph.arknights.core.dao.autochessRoomDao.deleteRoom(teamId);
                        } else {
                            com.hypergryph.arknights.core.dao.autochessRoomDao.leaveRoom(teamId, uid);
                        }
                    }
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[autoChessPerm] clearBattleState 清理对局行失败 uid={} game={}: {}",
                            uid, gameId, e.toString());
                }
                try {
                    com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.clear(teamId);
                    com.hypergryph.arknights.game.autochessBattle.AutoChessServerRules.remove(teamId);
                    com.hypergryph.arknights.game.autochessRoom.RoomServer.SOLO_GROUP.remove(teamId);
                    com.hypergryph.arknights.game.autochessRoom.RoomServer.MATCH_FLAGS.remove(teamId);
                    com.hypergryph.arknights.game.autochessBattle.AutoChessBattleServer.clearKindState(teamId);
                } catch (Exception ignored) {
                }
                // 2026-12-21：放弃/过期清理时同步删掉参战玩家行（旧实现从不删）
                try {
                    com.hypergryph.arknights.core.dao.autochessBattleDao.deleteBattlePlayers(gameId);
                } catch (Exception ignored) {
                }
            }
            ArknightsApplication.LOGGER.info("[autoChessPerm] 已清理对局恢复状态 uid={} gameId={} 原因={}",
                    uid, gameId, reason);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] clearBattleState 失败 uid={}: {}", uid, e.toString());
        }
    }

    /** syncInfo 自愈判定：返回 null=仍可恢复；否则返回过期原因。 */
    static String staleBattleReason(JSONObject battleInfo) {
        try {
            String gameId = battleInfo == null ? null : battleInfo.getString("gameId");
            if (gameId == null || gameId.isEmpty()) {
                return "gameId 为空";
            }
            java.util.Map<String, Object> row =
                    com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(gameId);
            if (row == null) {
                return "对局行不存在";
            }
            String rowMode = row.get("modeId") == null ? null : String.valueOf(row.get("modeId"));
            String biMode = battleInfo.getString("modeId");
            if (rowMode != null && biMode != null && !rowMode.equals(biMode)) {
                return "modeId 不一致(" + biMode + " vs " + rowMode + ")";
            }
            if (row.get("endTs") != null) {
                return "对局行已结束 endTs=" + row.get("endTs");
            }
            if (row.get("state") instanceof Number && ((Number) row.get("state")).intValue() >= 2) {
                return "对局行 state=" + row.get("state");
            }
            long createTs = row.get("createTs") instanceof Number ? ((Number) row.get("createTs")).longValue() : 0L;
            long nowSec = System.currentTimeMillis() / 1000L;
            if (row.get("expireTs") instanceof Number && ((Number) row.get("expireTs")).longValue() < nowSec) {
                return "对局行已过期 expireTs=" + row.get("expireTs");
            }
            boolean hasSnap = com.hypergryph.arknights.core.dao.autochessBattleDao.hasSnapshot(gameId);
            // 2026-12-21：有局内快照时，服重启前的对局也允许恢复（重连时按快照重放 302/306）；
            // 只有「无快照 + 上一进程/无活跃上下文」才当作不可恢复的残留清掉。
            if (createTs < PROCESS_START_SEC - 5L && !hasSnap) {
                return "服重启前的旧对局且无快照 createTs=" + createTs + " < start=" + PROCESS_START_SEC;
            }
            String teamId = teamIdOfRow(row);
            boolean live = com.hypergryph.arknights.game.autochessBattle.AutoChessBattleContext.byTeam(gameId) != null
                    || com.hypergryph.arknights.game.autochessRoom.RoomServer.hasLiveRoom(gameId)
                    || com.hypergryph.arknights.game.autochessRoom.RoomServer.hasLiveRoom(teamId);
            if (!live && !hasSnap) {
                long age = nowSec - createTs;
                if (age > 90L) {
                    return "无活跃上下文/房间/快照且已 " + age + "s";
                }
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    /** 829 选单人禁约选项组 → 落账号 season（跨服重启保留，避免重连后被当成另一组）。 */
    public static void saveSoloGroup(long uid, int group) {
        try {
            List<Account> accounts = userDao.queryAccountByUid(uid);
            if (accounts.size() != 1) {
                return;
            }
            Account account = accounts.get(0);
            JSONObject userSyncData = JSONObject.parseObject(account.getUser());
            JSONObject season = acpSeason(userSyncData, "act3autochess");
            season.put("soloGroup", group);
            userDao.setUserData(uid, userSyncData);
            ArknightsApplication.LOGGER.info("[autoChessPerm] 保存单人禁约选组 uid={} group={}", uid, group);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autoChessPerm] saveSoloGroup 失败 uid={}: {}", uid, e.toString());
        }
    }

    /** 读回 829 选组；无记录返回 null。 */
    public static Integer loadSoloGroup(long uid) {
        try {
            List<Account> accounts = userDao.queryAccountByUid(uid);
            if (accounts.size() != 1) {
                return null;
            }
            JSONObject userSyncData = JSONObject.parseObject(accounts.get(0).getUser());
            JSONObject season = acpSeason(userSyncData, "act3autochess");
            Integer g = season == null ? null : season.getInteger("soloGroup");
            return g;
        } catch (Exception e) {
            return null;
        }
    }

}
