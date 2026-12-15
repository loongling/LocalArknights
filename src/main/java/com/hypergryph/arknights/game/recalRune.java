package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.decrypt.Utils;
import com.hypergryph.arknights.core.function.MedalHelper;
import com.hypergryph.arknights.core.function.MissionHelper;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.core.work.processArray;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 全息作战矩阵（/recalRune/*）全 3 路由实现。
 * 数据源：data/excel/crisis_v2_table.json -> recalRuneData（2 赛季共 8 关）。
 */
@RestController
@RequestMapping({"/recalRune"})
public class recalRune {

    private static final String[] REWARD_SNAPSHOT_NODES = {
            "status", "inventory", "consumable", "troop", "skin", "building",
            "dexNav", "homeTheme", "background", "avatar", "emoticon", "nameCardStyle", "collection"
    };

    private static volatile JSONObject RECAL_RUNE_DATA = null;
    private static final ConcurrentHashMap<Long, ActiveBattle> ACTIVE_BATTLES = new ConcurrentHashMap<>();

    private static final class ActiveBattle {
        final String battleId;
        final String seasonId;
        final String stageId;
        final List<String> runes;
        final boolean usedAssist;
        final long ts;

        ActiveBattle(String battleId, String seasonId, String stageId, List<String> runes,
                     boolean usedAssist, long ts) {
            this.battleId = battleId;
            this.seasonId = seasonId;
            this.stageId = stageId;
            this.runes = runes;
            this.usedAssist = usedAssist;
            this.ts = ts;
        }
    }

    private static JSONObject recalRuneData() {
        JSONObject cached = RECAL_RUNE_DATA;
        if (cached != null) {
            return cached;
        }
        synchronized (recalRune.class) {
            if (RECAL_RUNE_DATA != null) {
                return RECAL_RUNE_DATA;
            }
            JSONObject out = new JSONObject(true);
            String[] candidates = {
                    System.getProperty("user.dir") + "/data/excel/crisis_v2_table.json",
                    System.getProperty("user.dir") + "/LocalArknights_rootlocation/data/excel/crisis_v2_table.json"
            };
            for (String path : candidates) {
                try {
                    if (!new java.io.File(path).isFile()) {
                        continue;
                    }
                    JSONObject table = ArknightsApplication.readJsonLenient(path);
                    JSONObject rr = table == null ? null : table.getJSONObject("recalRuneData");
                    if (rr != null) {
                        out = rr;
                        break;
                    }
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[recalRune] 读取 {} 失败: {}", path, e.toString());
                }
            }
            RECAL_RUNE_DATA = out;
            return RECAL_RUNE_DATA;
        }
    }

    /**
     * 登录 /account/syncData 或业务操作前自愈玩家 user.recalRune（2 赛季 8 关），绝不覆盖已有进度。
     */
    public static boolean ensureUserRecalRune(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        boolean changed = false;
        JSONObject rr = userData.getJSONObject("recalRune");
        if (rr == null) {
            rr = new JSONObject(true);
            userData.put("recalRune", rr);
            changed = true;
        }
        JSONObject seasonsNode = rr.getJSONObject("seasons");
        if (seasonsNode == null) {
            seasonsNode = new JSONObject(true);
            rr.put("seasons", seasonsNode);
            changed = true;
        }
        JSONObject cfgSeasons = recalRuneData().getJSONObject("seasons");
        if (cfgSeasons != null) {
            for (String sid : cfgSeasons.keySet()) {
                JSONObject sCfg = cfgSeasons.getJSONObject(sid);
                if (sCfg == null) continue;
                JSONObject sNode = seasonsNode.getJSONObject(sid);
                if (sNode == null) {
                    sNode = new JSONObject(true);
                    sNode.put("stage", new JSONObject(true));
                    JSONObject rw = new JSONObject(true);
                    rw.put("junior", 0);
                    rw.put("senior", 0);
                    sNode.put("reward", rw);
                    seasonsNode.put(sid, sNode);
                    changed = true;
                }
                JSONObject stgNode = sNode.getJSONObject("stage");
                if (stgNode == null) {
                    stgNode = new JSONObject(true);
                    sNode.put("stage", stgNode);
                    changed = true;
                }
                if (sNode.getJSONObject("reward") == null) {
                    JSONObject rw = new JSONObject(true);
                    rw.put("junior", 0);
                    rw.put("senior", 0);
                    sNode.put("reward", rw);
                    changed = true;
                }
                JSONObject cfgStages = sCfg.getJSONObject("stages");
                if (cfgStages != null) {
                    for (String stgId : cfgStages.keySet()) {
                        JSONObject one = stgNode.getJSONObject(stgId);
                        if (one == null) {
                            one = new JSONObject(true);
                            one.put("state", 0);
                            one.put("record", 0);
                            one.put("runes", new JSONArray());
                            stgNode.put(stgId, one);
                            changed = true;
                        } else if (one.getIntValue("state") > 1) {
                            // PlayerRecalRuneStage.State: 0=NO_PASS, 1=PASSED
                            one.put("state", 1);
                            changed = true;
                        }
                    }
                }
            }
        }
        return changed;
    }

    private static JSONObject emptyDelta() {
        JSONObject d = new JSONObject(true);
        d.put("modified", new JSONObject(true));
        d.put("deleted", new JSONObject(true));
        return d;
    }

    private static JSONObject badAccount() {
        JSONObject err = new JSONObject(true);
        err.put("result", 2);
        err.put("error", "无法查询到此账户");
        return err;
    }

    private static JSONObject banned(HttpServletResponse response) {
        response.setStatus(500);
        JSONObject err = new JSONObject(true);
        err.put("statusCode", 403);
        err.put("error", "Bad Request");
        err.put("message", "error");
        return err;
    }

    // ==================== 1. POST /recalRune/battleStart ====================

    @PostMapping(value = {"/battleStart"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleStart(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            String seasonId = body == null ? null : body.getString("seasonId");
            String stageId = body == null ? null : body.getString("stageId");
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                    + "] /recalRune/battleStart seasonId=" + seasonId + " stageId=" + stageId);
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                return badAccount();
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                return banned(response);
            }
            List<String> runes = new ArrayList<>();
            JSONArray rawRunes = body == null ? null : body.getJSONArray("runes");
            if (rawRunes != null) {
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < rawRunes.size(); i++) {
                    String r = rawRunes.getString(i);
                    if (r != null && !r.isEmpty() && seen.add(r)) {
                        runes.add(r);
                    }
                }
            }
            String battleId = UUID.randomUUID().toString();
            JSONObject assistObj = body == null ? null : body.getJSONObject("assistFriend");
            boolean usedAssist = assistObj != null && !assistObj.isEmpty();
            ACTIVE_BATTLES.put(account.getUid(), new ActiveBattle(
                    battleId, seasonId, stageId, runes, usedAssist, ArknightsApplication.getTimestamp()));

            JSONObject out = new JSONObject(true);
            out.put("result", 0);
            out.put("battleId", battleId);
            out.put("playerDataDelta", emptyDelta());
            return out;
        });
        return res != null ? res : badAccount();
    }

    // ==================== 2. POST /recalRune/battleFinish ====================

    @PostMapping(value = {"/battleFinish"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /recalRune/battleFinish");
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                return badAccount();
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                return banned(response);
            }
            long uid = account.getUid();
            JSONObject userData = JSONObject.parseObject(account.getUser());
            ensureUserRecalRune(userData);

            ActiveBattle active = ACTIVE_BATTLES.remove(uid);
            String seasonId = active != null ? active.seasonId : (body == null ? null : body.getString("seasonId"));
            String stageId = active != null ? active.stageId : (body == null ? null : body.getString("stageId"));
            List<String> selectedRunes = active != null ? new ArrayList<>(active.runes) : new ArrayList<>();
            if (selectedRunes.isEmpty() && body != null && body.getJSONArray("runes") != null) {
                JSONArray reqRunes = body.getJSONArray("runes");
                for (int i = 0; i < reqRunes.size(); i++) {
                    String r = reqRunes.getString(i);
                    if (r != null && !r.isEmpty()) {
                        selectedRunes.add(r);
                    }
                }
            }

            String dataHex = body == null ? null : body.getString("data");
            String battleLogRaw = body == null ? null : body.getString("battleLog");
            String hexCandidate = (dataHex != null && !dataHex.isEmpty()) ? dataHex
                    : (isHexString(battleLogRaw) ? battleLogRaw : null);
            JSONObject battleData = null;
            JSONObject replayJson = null;
            int completeState = 0;
            if (hexCandidate != null && !hexCandidate.isEmpty()) {
                try {
                    JSONObject pf = userData.getJSONObject("pushFlags");
                    String pfKey = pf == null ? null : pf.getString("status");
                    if (pfKey != null && !pfKey.isEmpty()) {
                        try {
                            battleData = Utils.BattleData_decrypt(hexCandidate, pfKey);
                        } catch (Exception ignored) {
                        }
                    }
                    if (battleData == null) {
                        JSONObject stNode = userData.getJSONObject("status");
                        long lastOnline = stNode == null ? 0L : stNode.getLongValue("lastOnlineTs");
                        if (lastOnline > 0L) {
                            battleData = Utils.BattleData_decrypt(hexCandidate, String.valueOf(lastOnline));
                        }
                    }
                    if (battleData != null) {
                        completeState = battleData.getIntValue("completeState");
                        if (stageId == null || stageId.isEmpty()) {
                            String bdStage = battleData.getString("stageId");
                            if (bdStage != null && !bdStage.isEmpty()) {
                                stageId = bdStage;
                            }
                        }
                        if (selectedRunes.isEmpty()) {
                            JSONObject bdInner = battleData.getJSONObject("battleData");
                            JSONArray bdRunes = battleData.getJSONArray("runes");
                            if (bdRunes == null && bdInner != null) {
                                bdRunes = bdInner.getJSONArray("runes");
                            }
                            if (bdRunes != null) {
                                for (int i = 0; i < bdRunes.size(); i++) {
                                    String r = bdRunes.getString(i);
                                    if (r != null && !r.isEmpty()) {
                                        selectedRunes.add(r);
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[recalRune] battleFinish data 解密失败: {}", e.toString());
                }
            }
            if (battleLogRaw != null && !battleLogRaw.isEmpty() && !isHexString(battleLogRaw)) {
                try {
                    replayJson = Utils.BattleReplay_decrypt(battleLogRaw);
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[recalRune] battleFinish battleLog 解压失败: {}", e.toString());
                }
            }
            if (replayJson != null) {
                JSONObject journal = replayJson.getJSONObject("journal");
                JSONObject meta = journal == null ? null : journal.getJSONObject("metadata");
                if (completeState == 0 && meta != null && meta.containsKey("gameResult")) {
                    completeState = meta.getIntValue("gameResult") == 1 ? 3 : 1;
                }
                if ((stageId == null || stageId.isEmpty()) && meta != null) {
                    String rStage = meta.getString("stageId");
                    if (rStage != null && !rStage.isEmpty()) {
                        stageId = rStage;
                    }
                }
                if (selectedRunes.isEmpty() && journal != null) {
                    JSONArray jRunes = journal.getJSONArray("runeList");
                    if (jRunes != null) {
                        for (int i = 0; i < jRunes.size(); i++) {
                            String r = jRunes.getString(i);
                            if (r != null && !r.isEmpty()) {
                                selectedRunes.add(r);
                            }
                        }
                    }
                }
            }
            if ((seasonId == null || seasonId.isEmpty()) && stageId != null && !stageId.isEmpty()) {
                JSONObject cfgSeasonsLookup = recalRuneData().getJSONObject("seasons");
                if (cfgSeasonsLookup != null) {
                    for (String sid : cfgSeasonsLookup.keySet()) {
                        JSONObject sc = cfgSeasonsLookup.getJSONObject(sid);
                        JSONObject stgs = sc == null ? null : sc.getJSONObject("stages");
                        if (stgs != null && stgs.containsKey(stageId)) {
                            seasonId = sid;
                            break;
                        }
                    }
                }
            }

            long now = ArknightsApplication.getTimestamp();
            int hp = extractRemainingHp(battleData, replayJson);

            if (completeState < 2 || seasonId == null || stageId == null) {
                JSONArray failRunesArr = new JSONArray();
                failRunesArr.addAll(selectedRunes);
                JSONObject failOut = new JSONObject(true);
                failOut.put("seasonId", seasonId == null ? "" : seasonId);
                failOut.put("stageId", stageId == null ? "" : stageId);
                failOut.put("state", 0);
                failOut.put("score", 0);
                failOut.put("newRecord", false);
                failOut.put("runes", failRunesArr);
                failOut.put("hp", hp);
                failOut.put("ts", now);
                failOut.put("playerDataDelta", emptyDelta());
                return failOut;
            }

            int score = 0;
            JSONObject cfgSeasons = recalRuneData().getJSONObject("seasons");
            JSONObject sCfg = cfgSeasons == null ? null : cfgSeasons.getJSONObject(seasonId);
            JSONObject stgCfg = sCfg == null || sCfg.getJSONObject("stages") == null
                    ? null : sCfg.getJSONObject("stages").getJSONObject(stageId);
            JSONObject runesCfg = stgCfg == null ? null : stgCfg.getJSONObject("runes");

            List<String> validRunes = new ArrayList<>();
            Set<String> dedupRunes = new HashSet<>();
            JSONArray runRunesArr = new JSONArray();
            for (String r : selectedRunes) {
                if (r == null || r.isEmpty() || !dedupRunes.add(r)) {
                    continue;
                }
                validRunes.add(r);
                runRunesArr.add(r);
                if (runesCfg != null && runesCfg.getJSONObject(r) != null) {
                    score += runesCfg.getJSONObject(r).getIntValue("score");
                }
            }

            JSONObject rr = userData.getJSONObject("recalRune");
            JSONObject sNode = rr.getJSONObject("seasons").getJSONObject(seasonId);
            if (sNode == null) {
                sNode = new JSONObject(true);
                sNode.put("stage", new JSONObject(true));
                JSONObject rw = new JSONObject(true);
                rw.put("junior", 0);
                rw.put("senior", 0);
                sNode.put("reward", rw);
                rr.getJSONObject("seasons").put(seasonId, sNode);
            }
            JSONObject stgRec = sNode.getJSONObject("stage").getJSONObject(stageId);
            if (stgRec == null) {
                stgRec = new JSONObject(true);
                stgRec.put("state", 0);
                stgRec.put("record", 0);
                stgRec.put("runes", new JSONArray());
                sNode.getJSONObject("stage").put(stageId, stgRec);
            }
            int oldRecord = stgRec.getIntValue("record");
            boolean newRecord = score > oldRecord;
            // PlayerRecalRuneStage.State: 0=NO_PASS, 1=PASSED
            stgRec.put("state", 1);
            if (newRecord) {
                stgRec.put("record", score);
            }
            JSONArray savedRunes = stgRec.getJSONArray("runes");
            if (savedRunes == null) {
                savedRunes = new JSONArray();
                stgRec.put("runes", savedRunes);
            }
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < savedRunes.size(); i++) {
                seen.add(savedRunes.getString(i));
            }
            for (String r : validRunes) {
                if (seen.add(r)) {
                    savedRunes.add(r);
                }
            }

            JSONObject modified = new JSONObject(true);
            modified.put("recalRune", rr);

            String missionSnap = MissionHelper.snapshotMission(userData);
            int killCnt = battleData == null ? 0 : Math.max(0, battleData.getIntValue("killCnt"));
            if (killCnt > 0) {
                MissionHelper.addProgress(userData, "EnemyKillInAnyStage", killCnt);
            }
            MissionHelper.addProgress(userData, "CompleteStageAnyType", 1);
            boolean usedAssist = active != null && active.usedAssist;
            if (usedAssist) {
                MissionHelper.addProgress(userData, "StageWithAssistChar", 1);
            }
            MissionHelper.syncAndPutDelta(userData, modified, missionSnap);

            JSONArray medalPush = MedalHelper.syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);

            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));

            JSONObject out = new JSONObject(true);
            out.put("seasonId", seasonId);
            out.put("stageId", stageId);
            out.put("state", 1);
            out.put("score", score);
            out.put("newRecord", newRecord);
            out.put("runes", runRunesArr);
            out.put("hp", hp);
            out.put("ts", now);
            out.put("playerDataDelta", pdd);
            if (medalPush != null && !medalPush.isEmpty()) {
                out.put("pushMessage", medalPush);
            }
            return out;
        });
        return res != null ? res : badAccount();
    }

    private static boolean isHexString(String s) {
        if (s == null || s.length() < 64 || (s.length() & 1) != 0) {
            return false;
        }
        int checkLen = Math.min(s.length(), 32);
        for (int i = 0; i < checkLen; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static int extractRemainingHp(JSONObject battleData, JSONObject replayJson) {
        if (battleData != null) {
            JSONObject inner = battleData.getJSONObject("battleData");
            JSONObject stats = inner == null ? null : inner.getJSONObject("stats");
            if (stats != null && stats.containsKey("leftHp")) {
                return Math.max(0, stats.getIntValue("leftHp"));
            }
            if (battleData.containsKey("lifePoint")) {
                return Math.max(0, battleData.getIntValue("lifePoint"));
            }
        }
        if (replayJson != null) {
            JSONObject journal = replayJson.getJSONObject("journal");
            JSONObject meta = journal == null ? null : journal.getJSONObject("metadata");
            if (meta != null && meta.containsKey("remainingLifePoint")) {
                return Math.max(0, meta.getIntValue("remainingLifePoint"));
            }
        }
        return 0;
    }

    // ==================== 3. POST /recalRune/gainSeasonReward ====================

    @PostMapping(value = {"/gainSeasonReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gainSeasonReward(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject body,
                                       HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            String seasonId = body == null ? null : body.getString("seasonId");
            String rewardType = body == null ? null : String.valueOf(body.get("rewardType"));
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                    + "] /recalRune/gainSeasonReward seasonId=" + seasonId + " rewardType=" + rewardType);
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                return badAccount();
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                return banned(response);
            }
            long uid = account.getUid();
            JSONObject userData = JSONObject.parseObject(account.getUser());
            ensureUserRecalRune(userData);

            boolean isSenior = "SENIOR".equalsIgnoreCase(rewardType) || "1".equals(rewardType);
            String rwField = isSenior ? "senior" : "junior";
            String cfgRwKey = isSenior ? "seniorReward" : "juniorReward";
            String scoreKey = isSenior ? "seniorMedalScore" : "juniorMedalScore";

            JSONObject cfgSeasons = recalRuneData().getJSONObject("seasons");
            JSONObject sCfg = (cfgSeasons == null || seasonId == null) ? null : cfgSeasons.getJSONObject(seasonId);
            JSONObject rr = userData.getJSONObject("recalRune");
            JSONObject sNode = seasonId == null ? null : rr.getJSONObject("seasons").getJSONObject(seasonId);
            JSONArray items = new JSONArray();
            JSONObject modified = new JSONObject(true);
            JSONArray medalPush = null;

            if (sCfg != null && sNode != null) {
                JSONObject rwStatus = sNode.getJSONObject("reward");
                if (rwStatus != null && rwStatus.getIntValue(rwField) == 0) {
                    JSONObject constData = recalRuneData().getJSONObject("constData");
                    String countKey = isSenior ? "seniorRewardMedalCount" : "juniorRewardMedalCount";
                    int needCount = constData == null ? 0 : constData.getIntValue(countKey);
                    if (needCount <= 0) {
                        needCount = 3;
                    }
                    int metCount = 0;
                    JSONObject cfgStages = sCfg.getJSONObject("stages");
                    JSONObject userStages = sNode.getJSONObject("stage");
                    if (cfgStages != null) {
                        for (String stgId : cfgStages.keySet()) {
                            JSONObject sc = cfgStages.getJSONObject(stgId);
                            int needScore = sc == null ? 0 : sc.getIntValue(scoreKey);
                            JSONObject us = userStages == null ? null : userStages.getJSONObject(stgId);
                            int gotScore = us == null ? 0 : us.getIntValue("record");
                            if (us != null && gotScore >= needScore
                                    && (needScore > 0 || us.getIntValue("state") >= 1)) {
                                metCount++;
                            }
                        }
                    }
                    if (metCount >= needCount) {
                        JSONObject rwObj = sCfg.getJSONObject(cfgRwKey);
                        if (rwObj != null) {
                            String missionSnapRw = MissionHelper.snapshotMission(userData);
                            Map<String, String> beforeSnap = snapshotRewardNodes(userData);
                            int kind = ArknightsApplication.checkCheckInItemType(rwObj.getString("type"));
                            if (kind == 7) {
                                processArray.handleUserDataChange(rwObj, userData, uid, 0, items);
                            } else {
                                processArray.handleUserDataChange(rwObj, userData, uid, 0, null);
                                JSONObject got = new JSONObject(true);
                                got.put("id", rwObj.getString("id"));
                                got.put("type", rwObj.getString("type"));
                                got.put("count", rwObj.getIntValue("count"));
                                items.add(got);
                            }
                            rwStatus.put(rwField, 1);
                            modified.put("recalRune", rr);
                            mergeRewardSnapshotDiff(modified, userData, beforeSnap);
                            MissionHelper.syncAndPutDelta(userData, modified, missionSnapRw);
                            medalPush = MedalHelper.syncAndPutDelta(userData, modified, null);
                            userDao.setUserData(uid, userData);
                        }
                    }
                }
            }

            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            out.put("items", items);
            out.put("playerDataDelta", pdd);
            if (medalPush != null && !medalPush.isEmpty()) {
                out.put("pushMessage", medalPush);
            }
            return out;
        });
        return res != null ? res : badAccount();
    }

    private static Map<String, String> snapshotRewardNodes(JSONObject userData) {
        Map<String, String> snap = new HashMap<>();
        for (String node : REWARD_SNAPSHOT_NODES) {
            Object v = userData.get(node);
            snap.put(node, v == null ? null : JSON.toJSONString(v));
        }
        return snap;
    }

    private static JSONObject sanitizeBuildingForDelta(JSONObject building) {
        if (building == null) {
            return null;
        }
        JSONObject copy = new JSONObject(true);
        for (String k : building.keySet()) {
            if (k != null && !k.startsWith("_")) {
                copy.put(k, building.get(k));
            }
        }
        return copy;
    }

    private static void mergeRewardSnapshotDiff(JSONObject modified, JSONObject userData, Map<String, String> before) {
        for (String node : REWARD_SNAPSHOT_NODES) {
            Object v = userData.get(node);
            String after = v == null ? null : JSON.toJSONString(v);
            String prev = before.get(node);
            if (after != null && !after.equals(prev)) {
                if ("building".equals(node) && v instanceof JSONObject) {
                    modified.put(node, sanitizeBuildingForDelta((JSONObject) v));
                } else {
                    modified.put(node, v);
                }
            }
        }
    }
}
