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
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
 * 危机合约 V2（/crisisV2/*）全 7 路由实现。
 * 支持多赛季数据加载（默认 crisis_v2_season_5_1），可通过 config.json -> crisisV2.season 切换赛季。
 */
@RestController
@RequestMapping({"/crisisV2"})
public class crisisV2 {

    private static final String DEFAULT_SEASON = "crisis_v2_season_5_1";
    private static final String[] REWARD_SNAPSHOT_NODES = {
            "status", "inventory", "consumable", "troop", "skin", "building",
            "dexNav", "homeTheme", "background", "avatar", "emoticon", "nameCardStyle"
    };

    private static volatile Map<String, JSONObject> SEASON_CACHE = null;
    private static final ConcurrentHashMap<Long, ActiveBattle> ACTIVE_BATTLES = new ConcurrentHashMap<>();

    private static final class ActiveBattle {
        final String battleId;
        final String seasonId;
        final String mapId;
        final List<String> runeSlots;
        final JSONObject assistFriend;
        final JSONObject squad;
        final long ts;

        ActiveBattle(String battleId, String seasonId, String mapId, List<String> runeSlots,
                     JSONObject assistFriend, JSONObject squad, long ts) {
            this.battleId = battleId;
            this.seasonId = seasonId;
            this.mapId = mapId;
            this.runeSlots = runeSlots;
            this.assistFriend = assistFriend;
            this.squad = squad;
            this.ts = ts;
        }
    }

    /** 加载 data/crisisv2/*.json（兼容 info 外壳与脱壳结构，同 seasonId 优先取完整 5 图版） */
    private static Map<String, JSONObject> seasonCache() {
        Map<String, JSONObject> cached = SEASON_CACHE;
        if (cached != null) {
            return cached;
        }
        synchronized (crisisV2.class) {
            if (SEASON_CACHE != null) {
                return SEASON_CACHE;
            }
            Map<String, JSONObject> byKey = new LinkedHashMap<>();
            Map<String, Integer> detailCountBySeason = new HashMap<>();
            Map<String, Long> sizeBySeason = new HashMap<>();

            File[] dirs = {
                    new File(System.getProperty("user.dir") + "/data/crisisv2"),
                    new File(System.getProperty("user.dir") + "/LocalArknights_rootlocation/data/crisisv2")
            };
            for (File dir : dirs) {
                if (!dir.isDirectory()) {
                    continue;
                }
                File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
                if (files == null) {
                    continue;
                }
                for (File f : files) {
                    try {
                        String rawText = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                        JSONObject raw = JSONObject.parseObject(rawText);
                        if (raw == null) {
                            continue;
                        }
                        JSONObject info = (raw.containsKey("info") && raw.get("info") instanceof JSONObject)
                                ? raw.getJSONObject("info") : raw;
                        String sid = info.getString("seasonId");
                        if (sid == null || sid.isEmpty()) {
                            continue;
                        }
                        String alias = f.getName().substring(0, f.getName().length() - 5);
                        byKey.putIfAbsent(alias, info);

                        JSONObject details = info.getJSONObject("mapDetailDataMap");
                        int detCnt = details == null ? 0 : details.size();
                        long fSize = f.length();
                        int prevCnt = detailCountBySeason.getOrDefault(sid, -1);
                        long prevSize = sizeBySeason.getOrDefault(sid, -1L);
                        // 同 seasonId（如 cc3.json 与 crisis_v2_season_3_1.json）优先保留完整地图版
                        if (detCnt > prevCnt || (detCnt == prevCnt && fSize > prevSize)) {
                            byKey.put(sid, info);
                            detailCountBySeason.put(sid, detCnt);
                            sizeBySeason.put(sid, fSize);
                        }
                    } catch (Exception e) {
                        ArknightsApplication.LOGGER.warn("[crisisV2] 加载 {} 失败: {}", f.getName(), e.toString());
                    }
                }
            }
            SEASON_CACHE = byKey;
            ArknightsApplication.LOGGER.info("[crisisV2] 已加载危机合约数据索引 {} 项", byKey.size());
            return SEASON_CACHE;
        }
    }

    public static String activeSeasonKey() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject c2 = cfg == null ? null : cfg.getJSONObject("crisisV2");
            if (c2 != null) {
                String s = c2.getString("season");
                if (s != null && !s.trim().isEmpty()) {
                    return s.trim();
                }
            }
        } catch (Exception ignored) {
        }
        return DEFAULT_SEASON;
    }

    public static JSONObject activeSeasonRawInfo() {
        Map<String, JSONObject> cache = seasonCache();
        String key = activeSeasonKey();
        JSONObject info = cache.get(key);
        if (info == null) {
            info = cache.get(DEFAULT_SEASON);
        }
        if (info == null && !cache.isEmpty()) {
            info = cache.values().iterator().next();
        }
        return info;
    }

    public static String activeSeasonId() {
        JSONObject info = activeSeasonRawInfo();
        return info == null ? DEFAULT_SEASON : info.getString("seasonId");
    }

    /** 深拷贝并展宽轮换图 TEMPORARY 与每日词条时间窗，保证单赛季 5 张图处于可打可领奖窗口 */
    private static JSONObject buildWidenedInfo(JSONObject rawInfo, long now) {
        JSONObject copy = JSONObject.parseObject(rawInfo.toJSONString());
        JSONObject stages = copy.getJSONObject("mapStageDataMap");
        if (stages != null) {
            for (String mid : stages.keySet()) {
                JSONObject stg = stages.getJSONObject(mid);
                if (stg == null) {
                    continue;
                }
                if ("TEMPORARY".equals(stg.getString("stageType"))) {
                    stg.put("startTime", now - 86400L);
                    stg.put("rewardEndTime", now + 86400L * 30L);
                }
            }
        }
        JSONObject details = copy.getJSONObject("mapDetailDataMap");
        if (details != null) {
            for (String mid : details.keySet()) {
                JSONObject det = details.getJSONObject(mid);
                JSONObject daily = det == null ? null : det.getJSONObject("dailyRuneUnlcokDataMap");
                if (daily != null) {
                    for (String nid : daily.keySet()) {
                        JSONObject d = daily.getJSONObject(nid);
                        if (d != null) {
                            d.put("startTs", now - 86400L);
                        }
                    }
                }
            }
        }
        return copy;
    }

    /**
     * 登录 /account/syncData 或业务操作前自愈玩家 user.crisisV2 结构，绝不覆盖已有进度。
     */
    public static boolean ensureUserCrisisV2(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        boolean changed = false;
        JSONObject info = activeSeasonRawInfo();
        String seasonId = info == null ? DEFAULT_SEASON : info.getString("seasonId");

        JSONObject c2 = userData.getJSONObject("crisisV2");
        if (c2 == null) {
            c2 = new JSONObject(true);
            userData.put("crisisV2", c2);
            changed = true;
        }
        if (!seasonId.equals(c2.getString("current"))) {
            c2.put("current", seasonId);
            changed = true;
        }
        if (!c2.containsKey("nst")) {
            c2.put("nst", -1);
            changed = true;
        }
        if (!c2.containsKey("newRecordTs")) {
            c2.put("newRecordTs", -1);
            changed = true;
        }
        JSONObject seasons = c2.getJSONObject("seasons");
        if (seasons == null) {
            seasons = new JSONObject(true);
            c2.put("seasons", seasons);
            changed = true;
        }
        JSONObject sNode = seasons.getJSONObject(seasonId);
        if (sNode == null) {
            sNode = new JSONObject(true);
            sNode.put("coin", 0);
            sNode.put("social", createEmptySocialInfo(0));
            sNode.put("permanent", createEmptyPermanentMapRecord());
            sNode.put("temporary", new JSONObject(true));
            seasons.put(seasonId, sNode);
            changed = true;
        }
        JSONObject perm = sNode.getJSONObject("permanent");
        if (perm == null || (!perm.containsKey("scoreSingle") && !perm.containsKey("scoreTotal"))) {
            perm = createEmptyPermanentMapRecord();
            sNode.put("permanent", perm);
            changed = true;
        }
        JSONObject temp = sNode.getJSONObject("temporary");
        if (temp == null) {
            temp = new JSONObject(true);
            sNode.put("temporary", temp);
            changed = true;
        }
        if (info != null) {
            JSONObject mapStages = info.getJSONObject("mapStageDataMap");
            if (mapStages != null) {
                for (String mid : mapStages.keySet()) {
                    JSONObject stg = mapStages.getJSONObject(mid);
                    if (stg == null) {
                        continue;
                    }
                    if (!"PERMANENT".equals(stg.getString("stageType"))) {
                        if (!temp.containsKey(mid)) {
                            temp.put(mid, createEmptyBasicMapRecord());
                            changed = true;
                        }
                    }
                }
            }
        }
        // 全量自愈 seasons 下各赛季强类型字段（social 对象、scoreTotal 数组、state 0/1、reward 对象、迁移 permanent.snapshot）
        for (String sid : new ArrayList<>(seasons.keySet())) {
            JSONObject sn = seasons.getJSONObject(sid);
            if (sn == null) {
                continue;
            }
            Object rawSocial = sn.get("social");
            if (!(rawSocial instanceof JSONObject)) {
                int oldCnt = rawSocial instanceof Number ? ((Number) rawSocial).intValue() : 0;
                sn.put("social", createEmptySocialInfo(oldCnt));
                changed = true;
            } else {
                JSONObject soc = (JSONObject) rawSocial;
                if (!soc.containsKey("assistCnt")) {
                    soc.put("assistCnt", 0);
                    changed = true;
                }
                if (!soc.containsKey("maxPnt")) {
                    soc.put("maxPnt", -1);
                    changed = true;
                }
                if (!(soc.get("chars") instanceof JSONArray)) {
                    soc.put("chars", new JSONArray());
                    changed = true;
                }
            }
            JSONObject pMap = sn.getJSONObject("permanent");
            if (pMap != null) {
                if (healMapRecord(pMap, true)) {
                    changed = true;
                }
                if (pMap.containsKey("snapshot")) {
                    Object legacySnap = pMap.remove("snapshot");
                    if (legacySnap instanceof JSONObject) {
                        JSONObject snaps = userData.getJSONObject("_crisisV2Snapshots");
                        if (snaps == null) {
                            snaps = new JSONObject(true);
                            userData.put("_crisisV2Snapshots", snaps);
                        }
                        if (!snaps.containsKey(sid)) {
                            snaps.put(sid, legacySnap);
                        }
                    }
                    changed = true;
                }
            }
            JSONObject tBucket = sn.getJSONObject("temporary");
            if (tBucket != null) {
                for (String tmid : new ArrayList<>(tBucket.keySet())) {
                    JSONObject tm = tBucket.getJSONObject(tmid);
                    if (tm != null && healMapRecord(tm, false)) {
                        changed = true;
                    }
                }
            }
        }
        JSONObject shop = c2.getJSONObject("shop");
        if (shop == null) {
            shop = new JSONObject(true);
            shop.put("coin", 0);
            shop.put("info", new JSONArray());
            shop.put("progressInfo", defaultProgressInfo());
            c2.put("shop", shop);
            changed = true;
        } else {
            if (!shop.containsKey("coin")) {
                shop.put("coin", 0);
                changed = true;
            }
            if (shop.getJSONArray("info") == null) {
                shop.put("info", new JSONArray());
                changed = true;
            }
            if (shop.getJSONObject("progressInfo") == null) {
                shop.put("progressInfo", defaultProgressInfo());
                changed = true;
            }
        }
        return changed;
    }

    private static JSONObject createEmptySocialInfo(int assistCnt) {
        JSONObject soc = new JSONObject(true);
        soc.put("assistCnt", Math.max(0, assistCnt));
        soc.put("maxPnt", -1);
        soc.put("chars", new JSONArray());
        return soc;
    }

    private static boolean healMapRecord(JSONObject mRec, boolean isPerm) {
        boolean changed = false;
        Object rawSt = mRec.get("state");
        if (rawSt instanceof Number && ((Number) rawSt).intValue() > 1) {
            mRec.put("state", 1);
            changed = true;
        }
        Object rawTotal = mRec.get("scoreTotal");
        if (!(rawTotal instanceof JSONArray)) {
            JSONArray fixed = new JSONArray();
            if (rawTotal instanceof Number && ((Number) rawTotal).intValue() > 0) {
                fixed.add(((Number) rawTotal).intValue());
            }
            mRec.put("scoreTotal", fixed);
            changed = true;
        }
        if (isPerm) {
            if (!(mRec.get("scoreSingle") instanceof JSONArray)) {
                mRec.put("scoreSingle", new JSONArray());
                changed = true;
            }
            JSONObject rwNode = mRec.getJSONObject("reward");
            if (rwNode != null) {
                for (String rid : new ArrayList<>(rwNode.keySet())) {
                    Object rv = rwNode.get(rid);
                    if (!(rv instanceof JSONObject)) {
                        JSONObject wrapped = new JSONObject(true);
                        wrapped.put("state", rv == null ? "INACTIVE" : String.valueOf(rv));
                        wrapped.put("progress", 1);
                        rwNode.put(rid, wrapped);
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private static JSONObject createEmptyBasicMapRecord() {
        JSONObject m = new JSONObject(true);
        m.put("state", 0);
        m.put("scoreTotal", new JSONArray());
        m.put("rune", new JSONObject(true));
        m.put("challenge", new JSONObject(true));
        return m;
    }

    private static JSONObject createEmptyPermanentMapRecord() {
        JSONObject m = createEmptyBasicMapRecord();
        m.put("scoreSingle", new JSONArray());
        m.put("comment", new JSONArray());
        m.put("exRunes", new JSONObject(true));
        m.put("runePack", new JSONObject(true));
        m.put("reward", new JSONObject(true));
        return m;
    }

    private static JSONObject defaultProgressInfo() {
        JSONObject p = new JSONObject(true);
        for (String key : new String[]{
                "char_bibeak_progress", "char_folivo_progress",
                "char_tuye_progress", "char_erato_progress"}) {
            JSONObject one = new JSONObject(true);
            one.put("count", 0);
            one.put("order", 1);
            p.put(key, one);
        }
        return p;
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

    // ==================== 1. POST /crisisV2/getInfo ====================

    @PostMapping(value = {"/getInfo"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getInfo(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject body,
                              HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /crisisV2/getInfo");
        long now = ArknightsApplication.getTimestamp();
        JSONObject raw = activeSeasonRawInfo();
        JSONObject out = new JSONObject(true);
        out.put("info", raw == null ? new JSONObject(true) : buildWidenedInfo(raw, now));
        out.put("ts", now);
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    // ==================== 2. POST /crisisV2/getSnapshot ====================

    @PostMapping(value = {"/getSnapshot"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getSnapshot(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /crisisV2/getSnapshot");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            return badAccount();
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            return banned(response);
        }
        JSONObject userData = JSONObject.parseObject(account.getUser());
        ensureUserCrisisV2(userData);
        String seasonId = activeSeasonId();
        JSONObject snaps = userData.getJSONObject("_crisisV2Snapshots");
        JSONObject savedSnap = snaps == null ? null : snaps.getJSONObject(seasonId);
        JSONObject simpleObj = savedSnap == null ? null : savedSnap.getJSONObject("simpleData");
        JSONObject detailObj = savedSnap == null ? null : savedSnap.getJSONObject("detailData");
        JSONObject out = new JSONObject(true);
        out.put("simpleData", simpleObj != null ? simpleObj : new JSONObject(true));
        out.put("detailData", detailObj != null ? detailObj : new JSONObject(true));
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    // ==================== 3. POST /crisisV2/battleStart ====================

    @PostMapping(value = {"/battleStart"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleStart(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            String mapId = body == null ? null : body.getString("mapId");
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                    + "] /crisisV2/battleStart mapId=" + mapId);
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                return badAccount();
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                return banned(response);
            }
            List<String> runeSlots = new ArrayList<>();
            JSONArray rawSlots = body == null ? null : body.getJSONArray("runeSlots");
            if (rawSlots != null) {
                for (int i = 0; i < rawSlots.size(); i++) {
                    String s = rawSlots.getString(i);
                    if (s != null && !s.isEmpty()) {
                        runeSlots.add(s);
                    }
                }
            }
            String battleId = UUID.randomUUID().toString();
            String seasonId = activeSeasonId();
            JSONObject assistFriend = body == null ? null : body.getJSONObject("assistFriend");
            JSONObject squad = body == null ? null : body.getJSONObject("squad");
            ACTIVE_BATTLES.put(account.getUid(), new ActiveBattle(
                    battleId, seasonId, mapId, runeSlots, assistFriend, squad, ArknightsApplication.getTimestamp()));

            JSONObject out = new JSONObject(true);
            out.put("result", 0);
            out.put("battleId", battleId);
            out.put("isApProtect", false);
            out.put("apFailReturn", 0);
            out.put("playerDataDelta", emptyDelta());
            return out;
        });
        return res != null ? res : badAccount();
    }

    // ==================== 4. POST /crisisV2/battleFinish ====================

    @PostMapping(value = {"/battleFinish"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /crisisV2/battleFinish");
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
            if (userData == null) {
                userData = new JSONObject(true);
            }
            ensureUserCrisisV2(userData);

            ActiveBattle active = ACTIVE_BATTLES.remove(uid);
            String seasonId = active != null ? active.seasonId : activeSeasonId();
            String mapId = (body != null && body.getString("mapId") != null)
                    ? body.getString("mapId") : (active == null ? null : active.mapId);
            List<String> runeSlots = active != null ? new ArrayList<>(active.runeSlots) : new ArrayList<>();
            if (runeSlots.isEmpty() && body != null) {
                JSONArray reqSlots = body.getJSONArray("runeSlots") != null
                        ? body.getJSONArray("runeSlots") : body.getJSONArray("runes");
                if (reqSlots != null) {
                    for (int i = 0; i < reqSlots.size(); i++) {
                        String s = reqSlots.getString(i);
                        if (s != null && !s.isEmpty()) {
                            runeSlots.add(s);
                        }
                    }
                }
            }

            String dataHex = body == null ? null : body.getString("data");
            String battleLogRaw = body == null ? null : body.getString("battleLog");
            JSONObject battleData = null;
            JSONObject replayJson = null;
            int completeState = 0;

            String hexCandidate = (dataHex != null && !dataHex.isEmpty()) ? dataHex
                    : (isHexString(battleLogRaw) ? battleLogRaw : null);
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
                    }
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[crisisV2] battleFinish data 解密失败: {}", e.toString());
                }
            }
            if (battleLogRaw != null && !battleLogRaw.isEmpty() && !isHexString(battleLogRaw)) {
                try {
                    replayJson = Utils.BattleReplay_decrypt(battleLogRaw);
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[crisisV2] battleFinish battleLog 解压失败: {}", e.toString());
                }
            }
            if (completeState == 0 && body != null && body.getJSONObject("battleData") != null) {
                if (battleData == null) {
                    battleData = body.getJSONObject("battleData");
                }
                completeState = body.getJSONObject("battleData").getIntValue("completeState");
            }
            if (battleData != null) {
                if (mapId == null || mapId.isEmpty()) {
                    String bdMap = battleData.getString("mapId");
                    if (bdMap == null || bdMap.isEmpty()) {
                        bdMap = battleData.getString("stageId");
                    }
                    if (bdMap != null && !bdMap.isEmpty()) {
                        mapId = bdMap;
                    }
                }
                if (runeSlots.isEmpty()) {
                    JSONArray bdSlots = battleData.getJSONArray("runeSlots");
                    if (bdSlots == null) {
                        bdSlots = battleData.getJSONArray("runes");
                    }
                    JSONObject innerBd = battleData.getJSONObject("battleData");
                    if (bdSlots == null && innerBd != null) {
                        bdSlots = innerBd.getJSONArray("runeSlots") != null
                                ? innerBd.getJSONArray("runeSlots") : innerBd.getJSONArray("runes");
                    }
                    if (bdSlots != null) {
                        for (int i = 0; i < bdSlots.size(); i++) {
                            String s = bdSlots.getString(i);
                            if (s != null && !s.isEmpty()) {
                                runeSlots.add(s);
                            }
                        }
                    }
                }
            }
            if (replayJson != null) {
                JSONObject journal = replayJson.getJSONObject("journal");
                JSONObject meta = journal == null ? null : journal.getJSONObject("metadata");
                if (completeState == 0 && meta != null && meta.containsKey("gameResult")) {
                    completeState = meta.getIntValue("gameResult") == 1 ? 3 : 1;
                }
                if ((mapId == null || mapId.isEmpty()) && meta != null) {
                    String rStage = meta.getString("stageId");
                    if (rStage != null && !rStage.isEmpty()) {
                        mapId = rStage;
                    }
                }
                if (runeSlots.isEmpty() && journal != null) {
                    JSONArray jRunes = journal.getJSONArray("runeList");
                    if (jRunes != null) {
                        for (int i = 0; i < jRunes.size(); i++) {
                            String s = jRunes.getString(i);
                            if (s != null && !s.isEmpty()) {
                                runeSlots.add(s);
                            }
                        }
                    }
                }
            }
            boolean debugWin = ArknightsApplication.serverConfig != null
                    && ArknightsApplication.serverConfig.getJSONObject("battle") != null
                    && ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug");
            if (debugWin && completeState < 2) {
                completeState = 3;
            }

            long now = ArknightsApplication.getTimestamp();
            JSONObject rawInfo = activeSeasonRawInfo();
            JSONObject mapStages = rawInfo == null ? null : rawInfo.getJSONObject("mapStageDataMap");
            JSONObject mapDetails = rawInfo == null ? null : rawInfo.getJSONObject("mapDetailDataMap");
            if (mapId != null && mapStages != null && !mapStages.containsKey(mapId)) {
                for (String mid : mapStages.keySet()) {
                    JSONObject stg = mapStages.getJSONObject(mid);
                    if (stg != null && mapId.equals(stg.getString("stageId"))) {
                        mapId = mid;
                        break;
                    }
                }
            }
            if ((mapId == null || mapId.isEmpty()) && mapStages != null && !mapStages.isEmpty()) {
                mapId = mapStages.keySet().iterator().next();
            }
            JSONObject mapStg = (mapStages == null || mapId == null) ? null : mapStages.getJSONObject(mapId);
            JSONObject mapDet = (mapDetails == null || mapId == null) ? null : mapDetails.getJSONObject(mapId);
            boolean isPerm = mapStg == null || "PERMANENT".equals(mapStg.getString("stageType"));

            JSONObject c2 = userData.getJSONObject("crisisV2");
            JSONObject seasonsMap = c2.getJSONObject("seasons");
            if (seasonsMap == null) {
                seasonsMap = new JSONObject(true);
                c2.put("seasons", seasonsMap);
            }
            JSONObject seasonNode = seasonsMap.getJSONObject(seasonId);
            if (seasonNode == null) {
                seasonNode = new JSONObject(true);
                seasonNode.put("coin", 0);
                seasonNode.put("social", createEmptySocialInfo(0));
                seasonNode.put("permanent", createEmptyPermanentMapRecord());
                seasonNode.put("temporary", new JSONObject(true));
                seasonsMap.put(seasonId, seasonNode);
            }
            JSONObject mRec;
            if (isPerm) {
                mRec = seasonNode.getJSONObject("permanent");
                if (mRec == null) {
                    mRec = createEmptyPermanentMapRecord();
                    seasonNode.put("permanent", mRec);
                }
            } else {
                JSONObject tempBucket = seasonNode.getJSONObject("temporary");
                if (tempBucket == null) {
                    tempBucket = new JSONObject(true);
                    seasonNode.put("temporary", tempBucket);
                }
                mRec = tempBucket.getJSONObject(mapId);
                if (mRec == null) {
                    mRec = createEmptyBasicMapRecord();
                    tempBucket.put(mapId, mRec);
                }
            }

            JSONArray oldScoreRecord = isPerm
                    ? copyIntArray6(mRec.getJSONArray("scoreSingle"))
                    : copyIntArray6(mRec.getJSONArray("scoreTotal"));
            boolean hadRecord = mRec.getJSONArray("scoreTotal") != null && !mRec.getJSONArray("scoreTotal").isEmpty();
            int oldTotal = sumIntArray(mRec.get("scoreTotal"));
            JSONArray oldComments = mRec.getJSONArray("comment") == null
                    ? new JSONArray() : JSONArray.parseArray(mRec.getJSONArray("comment").toJSONString());

            JSONObject recRunesBefore = mRec.getJSONObject("rune");
            int oldRuneCount = recRunesBefore == null ? 0 : recRunesBefore.size();

            // 失败分支：返回长 2 数组 [oldRuneCount, 0]
            if (completeState < 2) {
                JSONArray failRuneCnt = new JSONArray();
                failRuneCnt.add(oldRuneCount);
                failRuneCnt.add(0);
                JSONObject failOut = new JSONObject(true);
                failOut.put("result", 0);
                failOut.put("mapId", mapId);
                failOut.put("scoreRecord", oldScoreRecord);
                failOut.put("scoreCurrent", zeroSix());
                failOut.put("isNewRecord", false);
                failOut.put("commentNew", new JSONArray());
                failOut.put("commentOld", oldComments);
                failOut.put("runeCount", failRuneCnt);
                failOut.put("ts", now);
                failOut.put("runeIds", new JSONArray());
                failOut.put("playerDataDelta", emptyDelta());
                return failOut;
            }

            // 1) 计算 6 维评分与词条记录（RuneState: FINISH）
            int[] dimScores = new int[6];
            JSONArray runeIds = new JSONArray();
            Set<String> slotSet = new HashSet<>();
            JSONObject nodeMap = mapDet == null ? null : mapDet.getJSONObject("nodeDataMap");
            JSONObject runeMap = mapDet == null ? null : mapDet.getJSONObject("runeDataMap");
            JSONObject recRunes = mRec.getJSONObject("rune");
            if (recRunes == null) {
                recRunes = new JSONObject(true);
                mRec.put("rune", recRunes);
            }
            for (String slotId : runeSlots) {
                if (slotId == null || slotId.isEmpty() || !slotSet.add(slotId)) {
                    continue;
                }
                JSONObject nd = nodeMap == null ? null : nodeMap.getJSONObject(slotId);
                String runeId = nd == null ? slotId : nd.getString("runeId");
                if (runeId == null || runeId.isEmpty()) {
                    continue;
                }
                runeIds.add(runeId);
                recRunes.put(slotId, "FINISH");
                JSONObject rd = runeMap == null ? null : runeMap.getJSONObject(runeId);
                if (rd != null) {
                    int dim = rd.getIntValue("dimension");
                    int sc = rd.getIntValue("score");
                    if (dim >= 0 && dim < 6) {
                        dimScores[dim] += sc;
                    }
                }
            }

            int totalCurrent = 0;
            JSONArray scoreCurrent = new JSONArray();
            JSONArray newScoreSingle = new JSONArray();
            for (int i = 0; i < 6; i++) {
                scoreCurrent.add(dimScores[i]);
                totalCurrent += dimScores[i];
                newScoreSingle.add(Math.max(oldScoreRecord.getIntValue(i), dimScores[i]));
            }
            JSONArray runeCountArr = new JSONArray();
            runeCountArr.add(oldRuneCount);
            runeCountArr.add(slotSet.size());
            boolean isNewRecord = !hadRecord || totalCurrent > oldTotal;
            // BasicMapInfo.state 为 bool（0/1）
            mRec.put("state", 1);
            if (isPerm) {
                mRec.put("scoreSingle", newScoreSingle);
            }
            if (isNewRecord) {
                mRec.put("scoreTotal", JSONArray.parseArray(scoreCurrent.toJSONString()));
                c2.put("newRecordTs", now);
            }

            // 2) 解锁指标集（BagState: COMPLETED）、挑战节点（NodeState: ACTIVED）与跨局累计赏金节点（NodeState: ACTIVED）
            JSONObject bagMap = mapDet == null ? null : mapDet.getJSONObject("bagDataMap");
            JSONObject recRunePack = isPerm ? mRec.getJSONObject("runePack") : null;
            if (isPerm && recRunePack == null) {
                recRunePack = new JSONObject(true);
                mRec.put("runePack", recRunePack);
            }
            if (isPerm && bagMap != null && nodeMap != null) {
                Map<String, Set<String>> packSlots = new HashMap<>();
                for (String nid : nodeMap.keySet()) {
                    JSONObject nd = nodeMap.getJSONObject(nid);
                    if (nd == null) continue;
                    String pid = nd.getString("slotPackId");
                    if (pid != null && !pid.isEmpty() && nd.getString("runeId") != null) {
                        packSlots.computeIfAbsent(pid, k -> new HashSet<>()).add(nid);
                    }
                }
                for (String packId : bagMap.keySet()) {
                    Set<String> reqSlots = packSlots.get(packId);
                    if (reqSlots != null && !reqSlots.isEmpty() && slotSet.containsAll(reqSlots)) {
                        if (!"CLAIMED".equals(recRunePack.getString(packId))) {
                            recRunePack.put(packId, "COMPLETED");
                        }
                    }
                }
            }

            JSONObject chalMap = mapDet == null ? null : mapDet.getJSONObject("challengeNodeDataMap");
            JSONObject recChal = mRec.getJSONObject("challenge");
            if (recChal == null) {
                recChal = new JSONObject(true);
                mRec.put("challenge", recChal);
            }
            if (chalMap != null) {
                for (String cid : chalMap.keySet()) {
                    JSONObject ch = chalMap.getJSONObject(cid);
                    if (ch == null || "CLAIMED".equals(recChal.getString(cid))) {
                        continue;
                    }
                    if (checkChallengeSatisfied(ch, dimScores, slotSet)) {
                        recChal.put(cid, "ACTIVED");
                    }
                }
            }

            // 按跨局累计已完成指标集解锁常驻赏金节点（PermanentMapInfo.reward 为 {state, progress}）
            JSONObject rwMap = mapDet == null ? null : mapDet.getJSONObject("rewardNodeDataMap");
            JSONObject recRw = isPerm ? mRec.getJSONObject("reward") : null;
            if (isPerm && recRw == null) {
                recRw = new JSONObject(true);
                mRec.put("reward", recRw);
            }
            if (isPerm && rwMap != null) {
                Set<String> doneBags = new HashSet<>();
                if (recRunePack != null) {
                    for (String pid : recRunePack.keySet()) {
                        String st = recRunePack.getString(pid);
                        if ("COMPLETED".equals(st) || "CLAIMED".equals(st)) {
                            doneBags.add(pid);
                        }
                    }
                }
                for (String rid : rwMap.keySet()) {
                    JSONObject rw = rwMap.getJSONObject(rid);
                    if (rw == null) {
                        continue;
                    }
                    Object prevRwObj = recRw.get(rid);
                    String prevState = (prevRwObj instanceof JSONObject)
                            ? ((JSONObject) prevRwObj).getString("state")
                            : (prevRwObj == null ? null : String.valueOf(prevRwObj));
                    if ("CLAIMED".equals(prevState) || "ACTIVED".equals(prevState)) {
                        continue;
                    }
                    JSONArray reqBags = rw.getJSONArray("requestBagIdList");
                    int reqCnt = rw.getIntValue("requestBagCnt");
                    int hit = 0;
                    boolean ok = false;
                    if (reqBags != null && !reqBags.isEmpty()) {
                        for (int i = 0; i < reqBags.size(); i++) {
                            if (doneBags.contains(reqBags.getString(i))) {
                                hit++;
                            }
                        }
                        ok = hit >= (reqCnt > 0 ? reqCnt : reqBags.size());
                    } else if (reqCnt > 0) {
                        hit = doneBags.size();
                        ok = hit >= reqCnt;
                    }
                    if (ok) {
                        JSONObject rwInfo = new JSONObject(true);
                        rwInfo.put("state", "ACTIVED");
                        rwInfo.put("progress", hit);
                        recRw.put(rid, rwInfo);
                    }
                }
            }

            // 3) 评估 9 类评价标签（commentDataMap）
            JSONArray commentNew = new JSONArray();
            Set<String> oldCommentSet = new HashSet<>();
            for (int i = 0; i < oldComments.size(); i++) {
                oldCommentSet.add(oldComments.getString(i));
            }
            JSONObject commentMap = mapDet == null ? null : mapDet.getJSONObject("commentDataMap");
            if (commentMap != null) {
                for (String cmId : commentMap.keySet()) {
                    JSONObject cm = commentMap.getJSONObject(cmId);
                    if (cm == null) continue;
                    if (evaluateComment(cm, dimScores, slotSet, battleData)) {
                        if (!oldCommentSet.contains(cmId)) {
                            commentNew.add(cmId);
                            oldCommentSet.add(cmId);
                            JSONArray curC = mRec.getJSONArray("comment");
                            if (curC == null) {
                                curC = new JSONArray();
                                mRec.put("comment", curC);
                            }
                            curC.add(cmId);
                        }
                    }
                }
            }

            // 4) 助战通关计数（PlayerCrisisSocialInfo: {assistCnt, maxPnt, chars}）
            if (active != null && active.assistFriend != null) {
                JSONObject soc = seasonNode.getJSONObject("social");
                if (soc == null) {
                    soc = createEmptySocialInfo(0);
                    seasonNode.put("social", soc);
                }
                soc.put("assistCnt", soc.getIntValue("assistCnt") + 1);
                soc.put("maxPnt", Math.max(soc.getIntValue("maxPnt"), totalCurrent));
                String assistCid = active.assistFriend.getString("charId");
                if (assistCid == null && active.assistFriend.getJSONObject("assistChar") != null) {
                    assistCid = active.assistFriend.getJSONObject("assistChar").getString("charId");
                }
                if (assistCid != null && !assistCid.isEmpty()) {
                    JSONArray socChars = soc.getJSONArray("chars");
                    if (socChars == null) {
                        socChars = new JSONArray();
                        soc.put("chars", socChars);
                    }
                    boolean found = false;
                    for (int i = 0; i < socChars.size(); i++) {
                        JSONObject sc = socChars.getJSONObject(i);
                        if (sc != null && assistCid.equals(sc.getString("charId"))) {
                            sc.put("cnt", sc.getIntValue("cnt") + 1);
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        JSONObject sc = new JSONObject(true);
                        sc.put("charId", assistCid);
                        sc.put("cnt", 1);
                        socChars.add(sc);
                    }
                }
            }

            // 5) 保存常驻图最近通关快照至顶层 _crisisV2Snapshots（避免写入 permanent 污染 syncData）
            if (isPerm && mapId != null) {
                JSONObject snap = new JSONObject(true);
                JSONObject simpleEntry = new JSONObject(true);
                JSONArray squadCharList = new JSONArray();
                JSONArray sharedSquadArr = new JSONArray();
                if (active != null && active.squad != null && active.squad.getJSONArray("slots") != null) {
                    JSONArray sls = active.squad.getJSONArray("slots");
                    JSONObject chars = userData.getJSONObject("troop") == null ? null
                            : userData.getJSONObject("troop").getJSONObject("chars");
                    for (int i = 0; i < sls.size(); i++) {
                        JSONObject sl = sls.getJSONObject(i);
                        if (sl == null) continue;
                        String iid = String.valueOf(sl.getIntValue("charInstId"));
                        JSONObject ch = chars == null ? null : chars.getJSONObject(iid);
                        if (ch != null && ch.getString("charId") != null) {
                            JSONObject sc = new JSONObject(true);
                            sc.put("charId", ch.getString("charId"));
                            sc.put("currTmplId", ch.getString("currentTmpl"));
                            squadCharList.add(sc);
                            JSONObject shared = new JSONObject(true);
                            shared.put("charId", ch.getString("charId"));
                            shared.put("potentialRank", ch.getIntValue("potentialRank"));
                            shared.put("mainSkillLvl", ch.getIntValue("mainSkillLvl"));
                            shared.put("evolvePhase", ch.getIntValue("evolvePhase"));
                            shared.put("level", ch.getIntValue("level"));
                            shared.put("favorPoint", ch.getIntValue("favorPoint"));
                            shared.put("skinId", processArray.getSkin(ch));
                            shared.put("skillIndex", sl.getIntValue("skillIndex"));
                            shared.put("currentEquip", sl.getString("currentEquip"));
                            if (ch.getJSONArray("skills") != null) shared.put("skills", ch.getJSONArray("skills"));
                            if (ch.getJSONObject("equip") != null) shared.put("equip", ch.getJSONObject("equip"));
                            if (ch.getString("currentTmpl") != null) shared.put("currentTmpl", ch.getString("currentTmpl"));
                            if (ch.getJSONObject("tmpl") != null) shared.put("tmpl", ch.getJSONObject("tmpl"));
                            sharedSquadArr.add(shared);
                        }
                    }
                }
                String assistSkinId = "";
                if (active != null && active.assistFriend != null) {
                    JSONObject ac = active.assistFriend.getJSONObject("assistChar");
                    if (ac != null && ac.getString("skinId") != null) {
                        assistSkinId = ac.getString("skinId");
                    } else if (ac != null && ac.getString("skin") != null) {
                        assistSkinId = ac.getString("skin");
                    }
                }
                simpleEntry.put("squadCharList", squadCharList);
                simpleEntry.put("assistSkinId", assistSkinId);
                simpleEntry.put("scoreCurrent", scoreCurrent);
                simpleEntry.put("oldCommentIdList", oldComments);
                simpleEntry.put("newCommentIdList", commentNew);
                simpleEntry.put("runeIdList", runeIds);
                simpleEntry.put("ts", now);

                JSONObject detailEntry = new JSONObject(true);
                detailEntry.put("leftHp", extractRemainingHp(battleData, replayJson));
                detailEntry.put("scoreRecord", newScoreSingle);
                detailEntry.put("squad", sharedSquadArr);
                detailEntry.put("assistFriend", active == null ? null : active.assistFriend);
                detailEntry.put("scoreCurrent", scoreCurrent);
                detailEntry.put("oldCommentIdList", oldComments);
                detailEntry.put("newCommentIdList", commentNew);
                detailEntry.put("runeIdList", runeIds);
                detailEntry.put("ts", now);

                JSONObject simpleDict = new JSONObject(true);
                simpleDict.put(mapId, simpleEntry);
                JSONObject detailDict = new JSONObject(true);
                detailDict.put(mapId, detailEntry);
                snap.put("simpleData", simpleDict);
                snap.put("detailData", detailDict);

                JSONObject snaps = userData.getJSONObject("_crisisV2Snapshots");
                if (snaps == null) {
                    snaps = new JSONObject(true);
                    userData.put("_crisisV2Snapshots", snaps);
                }
                snaps.put(seasonId, snap);
            }

            JSONObject modified = new JSONObject(true);
            modified.put("crisisV2", c2);

            String missionSnap = MissionHelper.snapshotMission(userData);
            int killCnt = battleData == null ? 0 : Math.max(0, battleData.getIntValue("killCnt"));
            if (killCnt > 0) {
                MissionHelper.addProgress(userData, "EnemyKillInAnyStage", killCnt);
            }
            MissionHelper.addProgress(userData, "CompleteStageAnyType", 1);
            boolean usedAssist = active != null && active.assistFriend != null;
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
            out.put("result", 0);
            out.put("mapId", mapId);
            out.put("scoreRecord", newScoreSingle);
            out.put("scoreCurrent", scoreCurrent);
            out.put("isNewRecord", isNewRecord);
            out.put("commentNew", commentNew);
            out.put("commentOld", oldComments);
            out.put("runeCount", runeCountArr);
            out.put("ts", now);
            out.put("runeIds", runeIds);
            out.put("playerDataDelta", pdd);
            if (medalPush != null && !medalPush.isEmpty()) {
                out.put("pushMessage", medalPush);
            }
            return out;
        });
        return res != null ? res : badAccount();
    }

    private static boolean checkChallengeSatisfied(JSONObject ch, int[] dimScores, Set<String> slotSet) {
        String mType = ch.getString("missionType");
        JSONArray params = ch.getJSONArray("missionParamList");
        if ("PassWithDimScore".equals(mType) && params != null && params.size() >= 2) {
            int sum = 0;
            String dims = params.getString(0);
            int target = parseIntSafe(params.getString(1));
            if (dims != null) {
                for (String d : dims.split(";")) {
                    int idx = parseIntSafe(d);
                    if (idx >= 0 && idx < 6) {
                        sum += dimScores[idx];
                    }
                }
            }
            return sum >= target;
        }
        if ("PassWithRunes".equals(mType) && params != null && params.size() >= 2) {
            String slots = params.getString(0);
            int need = parseIntSafe(params.getString(1));
            int hit = 0;
            if (slots != null) {
                for (String s : slots.split(";")) {
                    if (slotSet.contains(s.trim())) {
                        hit++;
                    }
                }
            }
            return hit >= need;
        }
        return false;
    }

    private static boolean evaluateComment(JSONObject cm, int[] dimScores, Set<String> slotSet, JSONObject battleData) {
        String cond = cm.getString("condition");
        JSONArray params = cm.getJSONArray("paramList");
        if (cond == null || params == null) {
            return false;
        }
        JSONObject inner = battleData == null ? null : battleData.getJSONObject("battleData");
        JSONObject stats = inner == null ? null : inner.getJSONObject("stats");
        JSONObject extra = stats == null ? null : stats.getJSONObject("extraBattleInfo");

        switch (cond) {
            case "PassWithDimensionScoreMore": {
                if (params.size() < 2) return false;
                int dim = parseIntSafe(params.getString(0));
                int need = parseIntSafe(params.getString(1));
                return dim >= 0 && dim < dimScores.length && dimScores[dim] >= need;
            }
            case "PassWithDeployLess": {
                int maxDeploy = parseIntSafe(params.getString(0));
                int deployed = countDeployedChars(stats);
                return deployed > 0 && deployed <= maxDeploy;
            }
            case "PassWithDeployMore": {
                int minDeploy = parseIntSafe(params.getString(0));
                return countDeployedChars(stats) >= minDeploy;
            }
            case "PassWithEventLess": {
                if (params.size() < 2) return false;
                double v = lookupExtraEvent(extra, params.getString(0));
                return v <= parseDoubleSafe(params.getString(1));
            }
            case "PassWithEventMore": {
                if (params.size() < 2) return false;
                double v = lookupExtraEvent(extra, params.getString(0));
                return v >= parseDoubleSafe(params.getString(1));
            }
            case "PassWithSpecProf": {
                if (params.size() < 2 || stats == null) return false;
                String prof = params.getString(0);
                int need = parseIntSafe(params.getString(1));
                JSONArray idList = stats.getJSONArray("idList");
                int cnt = 0;
                if (idList != null && ArknightsApplication.characterJson != null) {
                    for (int i = 0; i < idList.size(); i++) {
                        JSONObject cdef = ArknightsApplication.characterJson.getJSONObject(idList.getString(i));
                        if (cdef != null && prof.equalsIgnoreCase(cdef.getString("profession"))) {
                            cnt++;
                        }
                    }
                }
                return cnt >= need;
            }
            case "KillWithSpecSlot": {
                if (params.size() < 4) return false;
                String slot = params.getString(0);
                String enemyId = params.getString(2);
                int need = parseIntSafe(params.getString(3));
                if (!slotSet.contains(slot)) return false;
                return countEnemyKills(stats, enemyId) >= need;
            }
            case "PassWithAttrAllLess":
            case "PassWithAttrExistMore": {
                if (params.size() < 2 || extra == null) return false;
                double v = lookupExtraEvent(extra, params.getString(0));
                double th = parseDoubleSafe(params.getString(1));
                return "PassWithAttrAllLess".equals(cond) ? (v <= th) : (v >= th);
            }
            default:
                return false;
        }
    }

    private static int countDeployedChars(JSONObject stats) {
        if (stats == null) return 0;
        int total = 0;
        JSONArray cs = stats.getJSONArray("charStats");
        if (cs != null) {
            for (int i = 0; i < cs.size(); i++) {
                JSONObject o = cs.getJSONObject(i);
                JSONObject k = o == null ? null : o.getJSONObject("Key");
                if (k != null && "SPAWN".equals(k.getString("counterType"))) {
                    String cid = k.getString("charId");
                    if (cid != null && !cid.startsWith("token_")) {
                        total += o.getIntValue("Value");
                    }
                }
            }
        }
        return total;
    }

    private static int countEnemyKills(JSONObject stats, String enemyId) {
        if (stats == null || enemyId == null) return 0;
        int total = 0;
        JSONArray es = stats.getJSONArray("enemyStats");
        if (es != null) {
            for (int i = 0; i < es.size(); i++) {
                JSONObject o = es.getJSONObject(i);
                JSONObject k = o == null ? null : o.getJSONObject("Key");
                if (k != null && enemyId.equals(k.getString("enemyId")) && "HP_ZERO".equals(k.getString("counterType"))) {
                    total += o.getIntValue("Value");
                }
            }
        }
        return total;
    }

    private static double lookupExtraEvent(JSONObject extra, String key) {
        if (extra == null || key == null) return 0;
        if (extra.containsKey(key)) return extra.getDoubleValue(key);
        for (String k : extra.keySet()) {
            if (k.contains(key)) {
                return extra.getDoubleValue(k);
            }
        }
        return 0;
    }

    // ==================== 5. POST /crisisV2/confirmMissions ====================

    @PostMapping(value = {"/confirmMissions"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmMissions(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject body,
                                      HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                    + "] /crisisV2/confirmMissions body=" + body);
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
            ensureUserCrisisV2(userData);

            String seasonId = activeSeasonId();
            JSONObject rawInfo = activeSeasonRawInfo();
            JSONObject mapStages = rawInfo == null ? null : rawInfo.getJSONObject("mapStageDataMap");
            JSONObject mapDetails = rawInfo == null ? null : rawInfo.getJSONObject("mapDetailDataMap");
            JSONObject c2 = userData.getJSONObject("crisisV2");
            JSONObject seasonNode = c2.getJSONObject("seasons").getJSONObject(seasonId);

            String reqMapId = body == null ? null : body.getString("mapId");
            JSONArray missionsArr = body == null ? null : body.getJSONArray("missions");
            Set<String> wantedPacks = new HashSet<>();
            Set<String> wantedChals = new HashSet<>();
            Set<String> wantedTreasures = new HashSet<>();
            boolean hasExplicitMissions = missionsArr != null && !missionsArr.isEmpty();
            if (hasExplicitMissions) {
                for (int i = 0; i < missionsArr.size(); i++) {
                    JSONObject mo = missionsArr.getJSONObject(i);
                    if (mo == null) continue;
                    String mid = mo.getString("id");
                    String mtype = mo.getString("type");
                    if (mid == null || mid.isEmpty()) continue;
                    if ("RUNEPACK".equalsIgnoreCase(mtype)) {
                        wantedPacks.add(mid);
                    } else if ("CHALLENGE".equalsIgnoreCase(mtype)) {
                        wantedChals.add(mid);
                    } else if ("TREASURE".equalsIgnoreCase(mtype) || "REWARD".equalsIgnoreCase(mtype)) {
                        wantedTreasures.add(mid);
                    } else {
                        wantedPacks.add(mid);
                        wantedChals.add(mid);
                        wantedTreasures.add(mid);
                    }
                }
            }

            String missionSnap = MissionHelper.snapshotMission(userData);
            Map<String, String> beforeSnap = snapshotRewardNodes(userData);
            JSONArray rewards = new JSONArray();
            boolean changed = false;

            String permMapId = null;
            if (mapStages != null) {
                for (String k : mapStages.keySet()) {
                    JSONObject s = mapStages.getJSONObject(k);
                    if (s != null && "PERMANENT".equals(s.getString("stageType"))) {
                        permMapId = k;
                        break;
                    }
                }
            }

            // 1) 主测试地 permanent
            if (permMapId != null && (reqMapId == null || reqMapId.isEmpty() || permMapId.equals(reqMapId))) {
                JSONObject mRec = seasonNode.getJSONObject("permanent");
                JSONObject mDet = mapDetails == null ? null : mapDetails.getJSONObject(permMapId);
                if (mRec != null && mDet != null) {
                    JSONObject recPacks = mRec.getJSONObject("runePack");
                    JSONObject bagMap = mDet.getJSONObject("bagDataMap");
                    if (recPacks != null && bagMap != null) {
                        for (String pid : new ArrayList<>(recPacks.keySet())) {
                            if (!"COMPLETED".equals(recPacks.getString(pid))) continue;
                            if (hasExplicitMissions && !wantedPacks.contains(pid)) continue;
                            JSONObject bDef = bagMap.getJSONObject(pid);
                            grantRewardArray(bDef == null ? null : bDef.getJSONArray("slotPackRewards"), userData, uid, rewards);
                            recPacks.put(pid, "CLAIMED");
                            changed = true;
                        }
                    }
                    JSONObject recChals = mRec.getJSONObject("challenge");
                    JSONObject chalMap = mDet.getJSONObject("challengeNodeDataMap");
                    if (recChals != null && chalMap != null) {
                        for (String cid : new ArrayList<>(recChals.keySet())) {
                            if (!"ACTIVED".equals(recChals.getString(cid))) continue;
                            if (hasExplicitMissions && !wantedChals.contains(cid)) continue;
                            JSONObject cDef = chalMap.getJSONObject(cid);
                            JSONArray rwList = cDef == null ? null : cDef.getJSONArray("rewardList");
                            if (rwList != null) {
                                for (int i = 0; i < rwList.size(); i++) {
                                    JSONObject wrap = rwList.getJSONObject(i);
                                    grantSingleReward(wrap == null ? null : wrap.getJSONObject("reward"), userData, uid, rewards);
                                }
                            }
                            recChals.put(cid, "CLAIMED");
                            changed = true;
                        }
                    }
                    JSONObject recRws = mRec.getJSONObject("reward");
                    JSONObject rwMap = mDet.getJSONObject("rewardNodeDataMap");
                    if (recRws != null && rwMap != null) {
                        for (String rid : new ArrayList<>(recRws.keySet())) {
                            Object rwVal = recRws.get(rid);
                            String rwState = (rwVal instanceof JSONObject)
                                    ? ((JSONObject) rwVal).getString("state")
                                    : (rwVal == null ? null : String.valueOf(rwVal));
                            if (!"ACTIVED".equals(rwState)) continue;
                            if (hasExplicitMissions && !wantedTreasures.contains(rid)) continue;
                            JSONObject rDef = rwMap.getJSONObject(rid);
                            grantSingleReward(rDef == null ? null : rDef.getJSONObject("reward"), userData, uid, rewards);
                            if (rwVal instanceof JSONObject) {
                                ((JSONObject) rwVal).put("state", "CLAIMED");
                            } else {
                                JSONObject rwObj = new JSONObject(true);
                                rwObj.put("state", "CLAIMED");
                                rwObj.put("progress", 1);
                                recRws.put(rid, rwObj);
                            }
                            changed = true;
                        }
                    }
                }
            }

            // 2) 轮换图 temporary[mapId]
            JSONObject tempBucket = seasonNode.getJSONObject("temporary");
            if (tempBucket != null) {
                for (String mid : tempBucket.keySet()) {
                    if (reqMapId != null && !reqMapId.isEmpty() && !mid.equals(reqMapId)) continue;
                    JSONObject mRec = tempBucket.getJSONObject(mid);
                    JSONObject mDet = mapDetails == null ? null : mapDetails.getJSONObject(mid);
                    if (mRec == null || mDet == null) continue;
                    JSONObject recChals = mRec.getJSONObject("challenge");
                    JSONObject chalMap = mDet.getJSONObject("challengeNodeDataMap");
                    if (recChals != null && chalMap != null) {
                        for (String cid : new ArrayList<>(recChals.keySet())) {
                            if (!"ACTIVED".equals(recChals.getString(cid))) continue;
                            if (hasExplicitMissions && !wantedChals.contains(cid)) continue;
                            JSONObject cDef = chalMap.getJSONObject(cid);
                            JSONArray rwList = cDef == null ? null : cDef.getJSONArray("rewardList");
                            if (rwList != null) {
                                for (int i = 0; i < rwList.size(); i++) {
                                    JSONObject wrap = rwList.getJSONObject(i);
                                    grantSingleReward(wrap == null ? null : wrap.getJSONObject("reward"), userData, uid, rewards);
                                }
                            }
                            recChals.put(cid, "CLAIMED");
                            changed = true;
                        }
                    }
                }
            }

            JSONObject modified = new JSONObject(true);
            JSONArray medalPush = null;
            if (changed) {
                modified.put("crisisV2", c2);
                mergeRewardSnapshotDiff(modified, userData, beforeSnap);
                MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
                medalPush = MedalHelper.syncAndPutDelta(userData, modified, null);
                userDao.setUserData(uid, userData);
            }
            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            out.put("rewards", rewards);
            out.put("playerDataDelta", pdd);
            if (medalPush != null && !medalPush.isEmpty()) {
                out.put("pushMessage", medalPush);
            }
            return out;
        });
        return res != null ? res : badAccount();
    }

    // ==================== 6 & 7. POST /crisisV2/getGoodList & /buyGood ====================

    @PostMapping(value = {"/getGoodList"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getGoodList(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /crisisV2/getGoodList");
        JSONObject shopData = buildShopGoodList();
        JSONObject out = new JSONObject(true);
        out.put("permanent", shopData.getJSONArray("permanent"));
        out.put("season", shopData.getJSONArray("season"));
        out.put("progressGoodList", shopData.getJSONObject("progressGoodList"));
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    @PostMapping(value = {"/buyGood"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject buyGood(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject body,
                              HttpServletRequest request, HttpServletResponse response) {
        JSONObject res = ArknightsApplication.withUserLock(secret, () -> {
            String goodId = body == null ? null : body.getString("goodId");
            int count = (body != null && body.containsKey("count")) ? Math.max(1, body.getIntValue("count")) : 1;
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                    + "] /crisisV2/buyGood goodId=" + goodId + " count=" + count);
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
            ensureUserCrisisV2(userData);

            JSONObject shopData = buildShopGoodList();
            JSONObject goodDef = findShopGood(shopData, goodId);
            if (goodDef == null) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", "商品不存在: " + goodId);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }

            JSONObject c2 = userData.getJSONObject("crisisV2");
            JSONObject shopNode = c2.getJSONObject("shop");
            int price = Math.max(0, goodDef.getIntValue("price")) * count;
            int curCoin = shopNode.getIntValue("coin");
            if (curCoin < price) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", "晶体合约赏金不足");
                err.put("playerDataDelta", emptyDelta());
                return err;
            }

            String missionSnapBuy = MissionHelper.snapshotMission(userData);
            Map<String, String> beforeSnap = snapshotRewardNodes(userData);
            shopNode.put("coin", curCoin - price);

            JSONArray items = new JSONArray();
            JSONObject itemDef = goodDef.getJSONObject("item");
            if (itemDef != null) {
                JSONObject grant = new JSONObject(true);
                grant.put("id", itemDef.getString("id"));
                grant.put("type", itemDef.getString("type"));
                grant.put("count", Math.max(1, itemDef.getIntValue("count")) * count);
                grantSingleReward(grant, userData, uid, items);
            }

            // 更新购买记录
            String effectiveGoodId = goodDef.getString("goodId") != null ? goodDef.getString("goodId") : goodId;
            JSONObject progressInfo = shopNode.getJSONObject("progressInfo");
            if (progressInfo != null && effectiveGoodId != null && progressInfo.containsKey(effectiveGoodId)) {
                JSONObject pEntry = progressInfo.getJSONObject(effectiveGoodId);
                if (pEntry != null) {
                    pEntry.put("count", pEntry.getIntValue("count") + count);
                    pEntry.put("order", pEntry.getIntValue("order") + 1);
                }
            } else {
                JSONArray infoArr = shopNode.getJSONArray("info");
                if (infoArr == null) {
                    infoArr = new JSONArray();
                    shopNode.put("info", infoArr);
                }
                boolean updated = false;
                for (int i = 0; i < infoArr.size(); i++) {
                    JSONObject entry = infoArr.getJSONObject(i);
                    if (entry != null && goodId != null && goodId.equals(entry.getString("id"))) {
                        entry.put("count", entry.getIntValue("count") + count);
                        updated = true;
                        break;
                    }
                }
                if (!updated && goodId != null) {
                    JSONObject entry = new JSONObject(true);
                    entry.put("id", goodId);
                    entry.put("count", count);
                    infoArr.add(entry);
                }
            }

            JSONObject modified = new JSONObject(true);
            modified.put("crisisV2", c2);
            mergeRewardSnapshotDiff(modified, userData, beforeSnap);
            MissionHelper.syncAndPutDelta(userData, modified, missionSnapBuy);
            JSONArray medalPush = MedalHelper.syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);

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

    private static JSONObject buildShopGoodList() {
        JSONObject out = new JSONObject(true);
        JSONArray perm = new JSONArray();
        String currentShopSeasonId = activeSeasonId();
        if (currentShopSeasonId == null || currentShopSeasonId.isEmpty()) {
            currentShopSeasonId = DEFAULT_SEASON;
        }
        // 常驻特设兑换所：9 款复刻皮肤
        String[][] skins = {
                {"good_cs_0_0_skin1", "char_274_astesi@epoque#23", "980"},
                {"good_cs_0_0_skin2", "char_366_acdrop@whirlwind#4", "980"},
                {"good_cs_0_0_skin3", "char_356_broca@marthe#4", "980"},
                {"good_cs_0_0_skin4", "char_378_asbest@whirlwind#3", "980"},
                {"good_cs_0_0_skin5", "char_225_haak@nian#5", "980"},
                {"good_cs_0_0_skin6", "char_171_bldsk@summer#7", "980"},
                {"good_cs_0_0_skin7", "char_129_bluep@marthe#3", "980"},
                {"good_cs_0_0_skin8", "char_222_bpipe@race#1", "980"},
                {"good_cs_0_0_skin9", "char_215_mantic@epoque#4", "980"}
        };
        for (int i = 0; i < skins.length; i++) {
            String[] sk = skins[i];
            JSONObject g = new JSONObject(true);
            g.put("goodId", sk[0]);
            g.put("seasonId", currentShopSeasonId);
            JSONObject item = new JSONObject(true);
            item.put("id", sk[1]);
            item.put("count", 1);
            item.put("type", "CHAR_SKIN");
            g.put("item", item);
            g.put("progressGoodId", null);
            g.put("title", "None");
            g.put("itemSupplyTime", -1);
            g.put("goodType", "NORMAL");
            g.put("slotId1", 15);
            g.put("slotId2", skins.length - i);
            g.put("price", Integer.parseInt(sk[2]));
            perm.add(g);
        }
        // 常驻特设兑换所：14 档职业印记材料
        String[][] materials = {
                {"good_cs_0_0_material1", "tier6_pioneer", "750", "13", "6"},
                {"good_cs_0_0_material2", "tier6_guard", "750", "13", "5"},
                {"good_cs_0_0_material3", "tier6_sniper", "750", "13", "4"},
                {"good_cs_0_0_material4", "tier6_caster", "750", "13", "3"},
                {"good_cs_0_0_material5", "tier6_supporter", "750", "13", "2"},
                {"good_cs_0_0_material6", "tier6_special", "750", "13", "1"},
                {"good_cs_0_0_material7", "tier5_pioneer", "200", "11", "8"},
                {"good_cs_0_0_material8", "tier5_guard", "200", "11", "7"},
                {"good_cs_0_0_material9", "tier5_tank", "200", "11", "6"},
                {"good_cs_0_0_material10", "tier5_sniper", "200", "11", "5"},
                {"good_cs_0_0_material11", "tier5_caster", "200", "11", "4"},
                {"good_cs_0_0_material12", "tier5_medic", "200", "11", "3"},
                {"good_cs_0_0_material13", "tier5_supporter", "200", "11", "2"},
                {"good_cs_0_0_material14", "tier5_special", "200", "11", "1"}
        };
        for (String[] mat : materials) {
            JSONObject g = new JSONObject(true);
            g.put("goodId", mat[0]);
            g.put("seasonId", currentShopSeasonId);
            JSONObject item = new JSONObject(true);
            item.put("id", mat[1]);
            item.put("count", 1);
            item.put("type", "MATERIAL");
            g.put("item", item);
            g.put("progressGoodId", null);
            g.put("title", "None");
            g.put("itemSupplyTime", -1);
            g.put("goodType", "NORMAL");
            g.put("slotId1", Integer.parseInt(mat[3]));
            g.put("slotId2", Integer.parseInt(mat[4]));
            g.put("price", Integer.parseInt(mat[2]));
            perm.add(g);
        }
        // 4 位合约干员进度商店入口
        String[][] progEntries = {
                {"good_cs_0_0_erato", "char_erato_progress", "4"},
                {"good_cs_0_0_tuye", "char_tuye_progress", "3"},
                {"good_cs_0_0_folivo", "char_folivo_progress", "2"},
                {"good_cs_0_0_bibeak", "char_bibeak_progress", "1"}
        };
        for (String[] pe : progEntries) {
            JSONObject g = new JSONObject(true);
            g.put("goodId", pe[0]);
            g.put("seasonId", currentShopSeasonId);
            g.put("item", null);
            g.put("progressGoodId", pe[1]);
            g.put("title", "None");
            g.put("itemSupplyTime", -1);
            g.put("goodType", "PROGRESS");
            g.put("slotId1", 20);
            g.put("slotId2", Integer.parseInt(pe[2]));
            g.put("price", 0);
            perm.add(g);
        }

        out.put("permanent", perm);
        out.put("season", buildActiveSeasonGoods());
        out.put("progressGoodList", buildDefaultProgressGoodList());
        return out;
    }

    private static JSONArray buildActiveSeasonGoods() {
        JSONArray seasonArr = new JSONArray();
        JSONObject raw = activeSeasonRawInfo();
        JSONObject details = raw == null ? null : raw.getJSONObject("mapDetailDataMap");
        int sIdx = 1;
        if (details != null) {
            for (String mid : details.keySet()) {
                JSONObject detObj = details.getJSONObject(mid);
                if (detObj == null) continue;
                JSONObject rwMap = detObj.getJSONObject("rewardNodeDataMap");
                if (rwMap == null) continue;
                for (String rid : rwMap.keySet()) {
                    JSONObject rDef = rwMap.getJSONObject(rid);
                    if (rDef == null) continue;
                    String goodId = rDef.getString("goodId");
                    JSONObject rwItem = rDef.getJSONObject("reward");
                    if (goodId == null || goodId.isEmpty() || rwItem == null) continue;
                    JSONObject g = new JSONObject(true);
                    g.put("goodId", goodId);
                    g.put("slotId", sIdx++);
                    g.put("rarity", 4);
                    g.put("price", rDef.getIntValue("price") > 0 ? rDef.getIntValue("price") : 300);
                    g.put("item", rwItem);
                    seasonArr.add(g);
                }
            }
        }
        return seasonArr;
    }

    private static JSONObject buildDefaultProgressGoodList() {
        JSONObject progressObj = new JSONObject(true);
        String[][] progOps = {
                {"char_bibeak_progress", "char_252_bibeak", "柏喙"},
                {"char_folivo_progress", "char_336_folivo", "稀音"},
                {"char_tuye_progress", "char_402_tuye", "图耶"},
                {"char_erato_progress", "char_4043_erato", "埃拉托"}
        };
        for (String[] op : progOps) {
            JSONArray tiers = new JSONArray();
            JSONObject pg = new JSONObject(true);
            pg.put("goodId", op[0]);
            pg.put("order", 1);
            pg.put("price", 980);
            pg.put("displayName", op[2]);
            JSONObject item = new JSONObject(true);
            item.put("id", op[1]);
            item.put("count", 1);
            item.put("type", "CHAR");
            pg.put("item", item);
            tiers.add(pg);
            progressObj.put(op[0], tiers);
        }
        return progressObj;
    }

    private static JSONObject findShopGood(JSONObject shop, String goodId) {
        if (shop == null || goodId == null || goodId.isEmpty()) return null;
        for (String key : new String[]{"permanent", "season"}) {
            JSONArray arr = shop.getJSONArray(key);
            if (arr == null) continue;
            for (int i = 0; i < arr.size(); i++) {
                JSONObject g = arr.getJSONObject(i);
                if (g != null && goodId.equals(g.getString("goodId"))) {
                    if (g.getJSONObject("item") == null && g.getString("progressGoodId") != null) {
                        JSONObject pgMap = shop.getJSONObject("progressGoodList");
                        JSONArray tiers = pgMap == null ? null : pgMap.getJSONArray(g.getString("progressGoodId"));
                        if (tiers != null && !tiers.isEmpty()) {
                            return tiers.getJSONObject(0);
                        }
                    }
                    return g;
                }
            }
        }
        JSONObject pgMap = shop.getJSONObject("progressGoodList");
        if (pgMap != null) {
            JSONArray tiers = pgMap.getJSONArray(goodId);
            if (tiers != null && !tiers.isEmpty()) {
                return tiers.getJSONObject(0);
            }
        }
        return null;
    }

    // ==================== 通用发奖与快照 diff ====================

    private static void grantRewardArray(JSONArray arr, JSONObject userData, long uid, JSONArray itemsOut) {
        if (arr == null) return;
        for (int i = 0; i < arr.size(); i++) {
            grantSingleReward(arr.getJSONObject(i), userData, uid, itemsOut);
        }
    }

    private static void grantSingleReward(JSONObject rw, JSONObject userData, long uid, JSONArray itemsOut) {
        if (rw == null) return;
        String type = rw.getString("type");
        String id = rw.getString("id");
        int count = rw.getIntValue("count");
        if (count <= 0) return;

        // 危机合约赏金 CRS_SHOP_COIN_V2 直接入 user.crisisV2.shop.coin
        if ("CRS_SHOP_COIN_V2".equals(type) || "CRISIS_SHOP_COIN_V2".equals(id)) {
            JSONObject c2Node = userData.getJSONObject("crisisV2");
            if (c2Node == null) {
                ensureUserCrisisV2(userData);
                c2Node = userData.getJSONObject("crisisV2");
            }
            JSONObject shop = c2Node == null ? null : c2Node.getJSONObject("shop");
            if (shop != null) {
                shop.put("coin", shop.getIntValue("coin") + count);
            }
            JSONObject got = new JSONObject(true);
            got.put("id", id == null ? "CRISIS_SHOP_COIN_V2" : id);
            got.put("type", "CRS_SHOP_COIN_V2");
            got.put("count", count);
            itemsOut.add(got);
            return;
        }
        int kind = ArknightsApplication.checkCheckInItemType(type);
        if (kind == 7) {
            processArray.handleUserDataChange(rw, userData, uid, 0, itemsOut);
        } else {
            processArray.handleUserDataChange(rw, userData, uid, 0, null);
            JSONObject got = new JSONObject(true);
            got.put("id", id);
            got.put("type", type);
            got.put("count", count);
            itemsOut.add(got);
        }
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

    private static int sumIntArray(Object obj) {
        if (obj instanceof Number) {
            return ((Number) obj).intValue();
        }
        if (obj instanceof JSONArray) {
            JSONArray arr = (JSONArray) obj;
            int sum = 0;
            for (int i = 0; i < arr.size(); i++) {
                sum += arr.getIntValue(i);
            }
            return sum;
        }
        return 0;
    }

    private static JSONArray zeroSix() {
        JSONArray a = new JSONArray();
        for (int i = 0; i < 6; i++) a.add(0);
        return a;
    }

    private static JSONArray copyIntArray6(JSONArray src) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < 6; i++) {
            out.add(src != null && i < src.size() ? src.getIntValue(i) : 0);
        }
        return out;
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
                return Math.max(1, stats.getIntValue("leftHp"));
            }
            if (battleData.containsKey("lifePoint")) {
                return Math.max(1, battleData.getIntValue("lifePoint"));
            }
        }
        if (replayJson != null) {
            JSONObject journal = replayJson.getJSONObject("journal");
            JSONObject meta = journal == null ? null : journal.getJSONObject("metadata");
            if (meta != null && meta.containsKey("remainingLifePoint")) {
                return Math.max(1, meta.getIntValue("remainingLifePoint"));
            }
        }
        return 1;
    }

    private static int parseIntSafe(String s) {
        if (s == null) return 0;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double parseDoubleSafe(String s) {
        if (s == null) return 0;
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
