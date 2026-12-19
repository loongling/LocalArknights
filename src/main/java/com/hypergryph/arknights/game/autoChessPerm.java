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
                    result.put("battleInfo", battleInfo);
                    ArknightsApplication.LOGGER.info("[autoChessPerm] syncInfo 带对局恢复信息: {}",
                            battleInfo.toJSONString());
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
            try {
                row = com.hypergryph.arknights.core.dao.autochessBattleDao.queryLatestFinished(uid);
                if (row != null && row.get("result") != null) {
                    battleReport = JSONObject.parseObject(String.valueOf(row.get("result")));
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[autoChessPerm] 读取战报失败: {}", e.toString());
            }
        }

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
                        com.hypergryph.arknights.core.dao.autochessBattleDao
                                .finishBattle(sceneId, merged.toJSONString());
                        JSONObject season = acpSeason(userSyncData, activityId);
                        season.remove("battleInfo");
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
                try {
                    java.util.Map<String, Object> row =
                            com.hypergryph.arknights.core.dao.autochessBattleDao.queryBattle(sceneId);
                    if (row != null && row.get("modeId") != null) {
                        modeId = String.valueOf(row.get("modeId"));
                    }
                } catch (Exception ignored) {
                }
                JSONObject battleInfo = new JSONObject(true);
                battleInfo.put("modeId", modeId);
                battleInfo.put("gameId", sceneId);
                battleInfo.put("status", 2);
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
        String server = ArknightsApplication.serverConfig.getJSONObject("server").getString("ip") + ":" + ArknightsApplication.serverConfig.getJSONObject("server").getJSONObject("autochess").getString("room");
        String teamId = randomTeamId();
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
        JSONObject activityId = new JSONObject();
        activityId.put(actId, team1);
        JSONObject seasons = new JSONObject();
        seasons.put("seasons", activityId);
        modified.put("autochessPerm", seasons);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        result.put("result", 0);
        result.put("playerDataDelta", playerDataDelta);
        result.put("team", team);
        // 老存档缺 autochessPerm/seasons/<actId> 时链式解引用会 500（audit-d）
        JSONObject acpRoot = ensurePath(userSyncData, "autochessPerm");
        ensurePath(acpRoot, "seasons", actId).put("team", team1);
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
        String address = server.getString("ip") + ":" + server.getJSONObject("autochess").getString("room");

        JSONObject team = new JSONObject();
        team.put("teamId", teamId);
        team.put("serverAddress", address);
        team.put("serverToken", secret);

        JSONObject teamInfo = new JSONObject();
        teamInfo.put("teamId", teamId);
        Object startTs = room.get("createTs");
        teamInfo.put("startTs", startTs == null ? (new java.util.Date()).getTime() / 1000L
                : ((Number) startTs).longValue());
        teamInfo.put("type", 2);
        teamInfo.put("teamType", 2);

        JSONObject act = new JSONObject();
        act.put(actId == null ? "act3autochess" : actId, teamInfo);
        JSONObject seasons = new JSONObject();
        seasons.put("seasons", act);
        JSONObject modified = new JSONObject(true);
        modified.put("autochessPerm", seasons);

        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        result.put("result", 0);
        result.put("team", team);
        result.put("playerDataDelta", playerDataDelta);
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
     * 从棋池移除一个棋子。
     * <pre>POST {"actId":"act3autochess","chessId":"chess_char_3_02_a"}</pre>
     * 响应只带 team 与 chessSquad（与官服一致）。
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
        JSONObject userSyncData = JSONObject.parseObject(account.getUser());
        JSONObject season = acpSeason(userSyncData, actId);
        JSONObject squad = chessSquadOf(season);
        JSONObject removed = squad.getJSONObject(chessId);
        squad.remove(chessId);
        userDao.setUserData(account.getUid(), userSyncData);

        // 官服语义：modified.chessSquad 只放「本次被移除的那一条」，客户端按端点语义删除
        JSONObject removedOnly = new JSONObject(true);
        if (removed != null) {
            removedOnly.put(chessId, removed);
        }
        JSONObject delta = new JSONObject(true);
        if (season.getJSONObject("team") != null) {
            delta.put("team", season.getJSONObject("team"));
        }
        delta.put("chessSquad", removedOnly);
        JSONObject result = acpDelta(actId, delta);
        result.put("result", 0);
        ArknightsApplication.LOGGER.info("[autoChessPerm] 移除棋池 {}（原 charId={}），现 {} 个",
                chessId, removed == null ? "-" : removed.getString("charId"), squad.size());
        return result;
    }

    /**
     * 设置 DIY 棋子池。
     * <pre>POST {"actId":"act3autochess","diyChessPool":{
     *   "chess_char_6_diy1_a":{"skillIndex":0,"currentEquip":"uniequip_001_cerber",
     *                          "diyChar":"char_2013_cerber","origChessId":null}}}</pre>
     * 写入 chessSquad，type=3 表示 DIY 槽位。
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
        JSONObject userSyncData = JSONObject.parseObject(account.getUser());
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
            ArknightsApplication.LOGGER.info("[autoChessPerm] DIY 棋子 {} → {}（{}）",
                    chessId, diyChar, src.getString("currentEquip"));
        }
        userDao.setUserData(account.getUid(), userSyncData);

        // 旧版本遗留的 DIY 槽位（type=3 且不在本次提交里）要删掉，并通过 deleted 告知客户端
        JSONArray staleDiy = new JSONArray();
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
        userDao.setUserData(account.getUid(), userSyncData);

        JSONObject delta = new JSONObject(true);
        delta.put("chessSquad", squad);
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
        result.put("result", 0);
        return result;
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

}
