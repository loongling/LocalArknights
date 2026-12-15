package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.decrypt.Utils;
import com.hypergryph.arknights.core.pojo.Account;

import java.awt.image.AreaAveragingScaleFilter;
import java.text.DecimalFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

import static com.hypergryph.arknights.ArknightsApplication.getCharRarity;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;

@RestController
@RequestMapping({"/charBuild"})
public class charBuild {
    public charBuild() {
    }

    @PostMapping(
            value = {"/upgradeChar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject UpgradeChar(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody JSONObject JsonBody,
                                  HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/upgradeChar");
        ArknightsApplication.LOGGER.info("UC:" + JsonBody);
        return doUpgradeChar(secret, JsonBody, response);
    }

    // ─────────────────────── 升级干员（喂作战记录） ───────────────────────

    private static JSONObject upgradeError(String msg) {
        JSONObject result = new JSONObject(true);
        result.put("result", 1);
        result.put("error", msg);
        return result;
    }

    /** gamedata_const 里的升级经验/龙门币表（前导 0 补齐：index = 当前等级） */
    private static volatile JSONObject LEVEL_TABLE_CACHE = null;

    private static JSONObject levelTable() {
        if (LEVEL_TABLE_CACHE != null) {
            return LEVEL_TABLE_CACHE;
        }
        synchronized (charBuild.class) {
            if (LEVEL_TABLE_CACHE != null) {
                return LEVEL_TABLE_CACHE;
            }
            JSONObject t = new JSONObject(true);
            try {
                String raw = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                        System.getProperty("user.dir") + "/data/excel/gamedata_const.json")),
                        java.nio.charset.StandardCharsets.UTF_8);
                JSONObject gc = JSONObject.parseObject(raw);
                if (gc != null) {
                    t = gc;
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[charBuild] 读取 gamedata_const 失败: {}", e.toString());
            }
            LEVEL_TABLE_CACHE = t;
            return t;
        }
    }

    /** 取 phase 的等级经验表（index 0 补 0，使「升到 L 级所需累计经验 = sum(map[0..L-1])」成立） */
    private static long[] expMapOf(int phase) {
        JSONObject t = levelTable();
        JSONArray dims = t.getJSONArray("characterExpMap");
        JSONArray raw = dims == null || dims.isEmpty() ? null
                : dims.getJSONArray(Math.max(0, Math.min(phase, dims.size() - 1)));
        int n = raw == null ? 0 : raw.size();
        long[] map = new long[n + 1];
        for (int i = 0; i < n; i++) {
            int v = raw.getIntValue(i);
            map[i + 1] = v < 0 ? 0 : v;
        }
        return map;
    }

    private static long[] costMapOf(int phase) {
        JSONObject t = levelTable();
        JSONArray dims = t.getJSONArray("characterUpgradeCostMap");
        JSONArray raw = dims == null || dims.isEmpty() ? null
                : dims.getJSONArray(Math.max(0, Math.min(phase, dims.size() - 1)));
        int n = raw == null ? 0 : raw.size();
        long[] map = new long[n + 1];
        for (int i = 0; i < n; i++) {
            int v = raw.getIntValue(i);
            map[i + 1] = v < 0 ? 0 : v;
        }
        return map;
    }

    /** 当前精英阶段真实等级上限：character_table.<charId>.phases[evolvePhase].maxLevel */
    static int phaseMaxLevel(String charId, int evolvePhase) {
        try {
            JSONObject def = ArknightsApplication.characterJson.getJSONObject(charId);
            JSONArray phases = def == null ? null : def.getJSONArray("phases");
            if (phases == null || phases.isEmpty()) {
                return 0;
            }
            int idx = Math.max(0, Math.min(evolvePhase, phases.size() - 1));
            return phases.getJSONObject(idx).getIntValue("maxLevel");
        } catch (Exception e) {
            return 0;
        }
    }

    private static int expValueOfItem(String itemId) {
        if (itemId == null) {
            return 0;
        }
        switch (itemId) {
            case "2001":
                return 200;
            case "2002":
                return 400;
            case "2003":
                return 1000;
            case "2004":
                return 2000;
            default:
                return 0;
        }
    }

    private static long sumRange(long[] map, int upTo) {
        long sum = 0;
        for (int i = 0; i < upTo && i < map.length; i++) {
            sum += map[i];
        }
        return sum;
    }

    /** 当前等级部分经验对应的龙门币：round(costMap[level] * exp / expMap[level]) */
    private static long partialCost(long[] costMap, long[] expMap, int level, int exp) {
        if (exp <= 0 || level <= 0 || level >= expMap.length || level >= costMap.length) {
            return 0;
        }
        if (expMap[level] <= 0) {
            return 0;
        }
        return Math.round((double) costMap[level] * (double) exp / (double) expMap[level]);
    }

    /**
     * 干员喂卡升级。
     *
     * <p>相对旧实现的修正：
     * <ol>
     *   <li>当前精英阶段等级上限取自 {@code character_table.<charId>.phases[evolvePhase].maxLevel}
     *       （旧实现按稀有度写死 50/80/90 等，跨表不一致）；已满级直接拒绝且 0 消耗；</li>
     *   <li>按传入 {@code expMats} 顺序**只消耗达到满级所需的张数**，多余作战记录不白吞；</li>
     *   <li>龙门币严格按实际吸收的有效经验从 (level, exp) 计到 (lv, ep)（官方
     *       {@code characterExpMap} / {@code characterUpgradeCostMap} 口径）；</li>
     *   <li>先校验材料与龙门币充足，再扣库存（旧实现会扣成负数）。</li>
     * </ol>
     */
    private JSONObject doUpgradeChar(String secret, JSONObject JsonBody, HttpServletResponse response) {
        if (!checkAccount(secret)) {
            createError(secret, response);
            return null;
        }
        int charInstId = JsonBody.getIntValue("charInstId");
        JSONArray expMats = JsonBody.getJSONArray("expMats");
        if (expMats == null) {
            expMats = new JSONArray();
        }
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts == null || Accounts.size() != 1) {
            return upgradeError("无法查询到此账户");
        }
        Long uid = ((Account) Accounts.get(0)).getUid();
        // 写接口统一账号级锁 + 锁内重读存档
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : Accounts.get(0);
            JSONObject UserSyncData = JSONObject.parseObject(latest.getUser());
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper
                    .snapshotMission(UserSyncData);
            JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                    .getJSONObject(String.valueOf(charInstId));
            if (chars == null) {
                return upgradeError("干员不存在: charInstId=" + charInstId);
            }
            String charid = chars.getString("charId");
            int evolvePhase = Math.max(0, chars.getIntValue("evolvePhase"));
            int level = Math.max(1, chars.getIntValue("level"));
            int exp = Math.max(0, chars.getIntValue("exp"));

            int maxLevel = phaseMaxLevel(charid, evolvePhase);
            if (maxLevel <= 0) {
                return upgradeError("干员表缺少等级上限: " + charid + " phase " + evolvePhase);
            }
            if (level >= maxLevel) {
                // 已满级：直接拒绝，0 消耗（旧实现会白吞作战记录）
                ArknightsApplication.LOGGER.info("[charBuild] uid={} {} 已满级 Lv.{}（上限 {}），拒绝喂卡",
                        uid, charid, level, maxLevel);
                return upgradeError("该干员已达当前精英阶段等级上限 Lv." + maxLevel);
            }
            long[] expMap = expMapOf(evolvePhase);
            long[] costMap = costMapOf(evolvePhase);
            if (expMap.length <= maxLevel) {
                return upgradeError("等级经验表长度不足: " + charid + " map=" + expMap.length + " max=" + maxLevel);
            }
            long targetCum = sumRange(expMap, maxLevel);           // 满级累计经验
            long currentCum = sumRange(expMap, level) + exp;       // 当前累计经验
            long maxNeedExp = Math.max(0L, targetCum - currentCum);

            // ① 只吃掉到满级所需的材料（按客户端传入顺序）
            JSONObject inv = UserSyncData.getJSONObject("inventory");
            java.util.LinkedHashMap<String, Integer> useCount = new java.util.LinkedHashMap<>();
            long rem = maxNeedExp;
            long addExp = 0;
            for (int i = 0; i < expMats.size() && rem > 0; i++) {
                JSONObject mat = expMats.getJSONObject(i);
                if (mat == null) {
                    continue;
                }
                String itemid = mat.getString("id");
                int perUnit = expValueOfItem(itemid);
                if (perUnit <= 0) {
                    continue;   // 不认识的升级材料不消耗（旧实现会扣掉数量但不加经验）
                }
                int count = Math.max(0, mat.getIntValue("count"));
                int available = Math.max(0, inv.getIntValue(itemid));
                long needItems = (rem + perUnit - 1) / perUnit;
                int want = (int) Math.min(Math.min(count, available), needItems);
                if (want <= 0) {
                    continue;
                }
                Integer prev = useCount.get(itemid);
                useCount.put(itemid, (prev == null ? 0 : prev) + want);
                addExp += (long) perUnit * want;
                rem -= (long) perUnit * want;
            }
            long absorbed = Math.min(addExp, maxNeedExp);   // 实际吸收的有效经验

            // ② 计算新等级/经验
            int lv;
            int ep;
            long addedCum = currentCum + absorbed;
            if (addedCum >= targetCum) {
                lv = maxLevel;
                ep = 0;
            } else {
                lv = level;
                ep = exp;
                long acc = 0;
                for (int i = 0; i < maxLevel; i++) {
                    acc += expMap[i];
                    if (addedCum < acc) {
                        lv = i;
                        ep = (int) Math.max(0, expMap[i] - (acc - addedCum));
                        break;
                    }
                }
            }

            // ③ 龙门币：按实际吸收的有效经验计费
            long costCur = sumRange(costMap, level) + partialCost(costMap, expMap, level, exp);
            long costNew = sumRange(costMap, lv) + partialCost(costMap, expMap, lv, ep);
            long upgradeCost = Math.max(0L, costNew - costCur);

            // ④ 先验充足（材料在不在、金币够不够），再扣
            for (java.util.Map.Entry<String, Integer> e : useCount.entrySet()) {
                if (inv.getIntValue(e.getKey()) < e.getValue()) {
                    return upgradeError("作战记录不足: " + e.getKey() + " 需要 " + e.getValue()
                            + "，当前 " + inv.getIntValue(e.getKey()));
                }
            }
            JSONObject status = UserSyncData.getJSONObject("status");
            long gold = status.getLongValue("gold");
            if (upgradeCost > 0 && gold < upgradeCost) {
                return upgradeError("龙门币不足: 需要 " + upgradeCost + "，当前 " + gold);
            }

            // ⑤ 扣材料 / 扣龙门币 / 写等级
            JSONObject inventory = new JSONObject(true);
            for (java.util.Map.Entry<String, Integer> e : useCount.entrySet()) {
                int left = inv.getIntValue(e.getKey()) - e.getValue();
                inv.put(e.getKey(), left);
                inventory.put(e.getKey(), left);
            }
            if (upgradeCost > 0) {
                status.put("gold", gold - upgradeCost);
            }
            chars.put("level", lv);
            chars.put("exp", ep);

            com.hypergryph.arknights.core.function.MissionHelper.addProgress(UserSyncData, "UpgradeChar", 1);
            com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);

            JSONObject result = new JSONObject(true);
            JSONObject modified = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            JSONObject troop = new JSONObject(true);
            JSONObject charss = new JSONObject(true);
            JSONObject chars_id = new JSONObject(true);
            JSONObject statusDelta = new JSONObject(true);
            statusDelta.put("gold", status.getIntValue("gold"));
            chars_id.put("exp", ep);
            chars_id.put("level", lv);
            chars_id.put("favorPoint", chars.getIntValue("favorPoint"));
            charss.put(String.valueOf(charInstId), chars_id);
            troop.put("chars", charss);
            modified.put("troop", troop);
            modified.put("status", statusDelta);
            modified.put("inventory", inventory);
            playerDataDelta.put("deleted", new JSONObject(true));
            com.hypergryph.arknights.core.function.MissionHelper
                    .syncAndPutDelta(UserSyncData, modified, missionSnap);
            JSONArray pmUpgrade = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(uid, UserSyncData);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            mergePushMessages(result, pmUpgrade);
            ArknightsApplication.LOGGER.info("[charBuild] uid={} {} 喂卡 Lv.{}({}) -> Lv.{}({})，"
                            + "吸收经验 {}，龙门币 -{}",
                    uid, charid, level, exp, lv, ep, absorbed, upgradeCost);
            return result;
        }
    }

    /** 技能可达到的最高等级：基础 1 级 + allSkillLvlup 档数 */
    static int maxSkillLevel(JSONArray allSkillLvlup) {
        return 1 + (allSkillLvlup == null ? 0 : allSkillLvlup.size());
    }

    /** 只能一级一级升，且不能超过上限 */
    static boolean canUpgradeSkill(int currentLevel, int targetLevel, JSONArray allSkillLvlup) {
        return targetLevel == currentLevel + 1 && targetLevel <= maxSkillLevel(allSkillLvlup);
    }

    /**
     * 取该干员「当前生效」的技能专精消耗表：升变阿米娅等带 currentTmpl 的干员
     * 要读模板节点（processArray.activeCharData），没有模板数据时回退到原始定义。
     */
    static JSONArray skillLvlupTable(JSONObject tchar, String charId) {
        JSONObject active = com.hypergryph.arknights.core.work.processArray.activeCharData(tchar);
        JSONArray fromTmpl = active == null ? null : active.getJSONArray("allSkillLvlup");
        if (fromTmpl != null && !fromTmpl.isEmpty()) {
            return fromTmpl;
        }
        JSONObject cfg = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        return cfg == null ? null : cfg.getJSONArray("allSkillLvlup");
    }

    @PostMapping(
            value = {"/upgradeSkill"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject UpgradeSkill(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 技能升级/charBuild/upgradeSkill");
        int charInstId = JsonBody.getIntValue("charInstId");
        int targetLevel = JsonBody.getIntValue("targetLevel");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject inventory = new JSONObject(true);
                    JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
                    String charid = chars.getString("charId");
                    // 升变阿米娅等带 currentTmpl 的干员要读模板的专精消耗表
                    JSONArray allSkillLvlup = skillLvlupTable(chars, charid);
                    int currentSkillLevel = chars.getIntValue("mainSkillLvl");
                    if (currentSkillLevel <= 0) {
                        currentSkillLevel = 1;
                    }
                    if (!canUpgradeSkill(currentSkillLevel, targetLevel, allSkillLvlup)) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "技能专精只能逐级提升，当前 " + currentSkillLevel
                                + " → 目标 " + targetLevel + "，上限 " + maxSkillLevel(allSkillLvlup));
                        return bad;
                    }
                    JSONArray costList = allSkillLvlup.getJSONObject(targetLevel - 2).getJSONArray("lvlUpCost");
                    // 先整体校验材料，避免扣一半就报错
                    if (costList != null) {
                        JSONObject inv = UserSyncData.getJSONObject("inventory");
                        for (int l = 0; l < costList.size(); l++) {
                            String itemid = costList.getJSONObject(l).getString("id");
                            int need = costList.getJSONObject(l).getIntValue("count");
                            if (inv.getIntValue(itemid) < need) {
                                JSONObject bad = new JSONObject(true);
                                bad.put("result", 1);
                                bad.put("error", "材料不足: " + itemid + " 需要 " + need
                                        + " 现有 " + inv.getIntValue(itemid));
                                return bad;
                            }
                        }
                        for (int l = 0; l < costList.size(); l++) {
                            String itemid = costList.getJSONObject(l).getString("id");
                            int count = costList.getJSONObject(l).getIntValue("count");
                            inv.put(itemid, inv.getIntValue(itemid) - count);
                            inventory.put(itemid, inv.getIntValue(itemid));
                        }
                    }

                    UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)).put("mainSkillLvl", targetLevel);
                    com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject charss = new JSONObject(true);
                    JSONObject chars_id = new JSONObject(true);
                    chars_id.put("mainSkillLvl", targetLevel);
                    charss.put(String.valueOf(charInstId), chars_id);
                    troop.put("chars", charss);
                    modified.put("troop", troop);
                    modified.put("inventory", inventory);
                    JSONArray pmSkill = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    userDao.setUserData(uid, UserSyncData);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    mergePushMessages(result, pmSkill);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/setDefaultSkill"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SetDefaultSkill(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 设置技能 /charBuild/setDefaultSkill");
        int charInstId = JsonBody.getIntValue("charInstId");
        // getInteger 返回 Integer，请求体缺 defaultSkillIndex 时拆箱 NPE（500）
        int defaultSkillIndex = JsonBody.getIntValue("defaultSkillIndex");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject defSkillChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                            .getJSONObject(String.valueOf(charInstId));
                    if (defSkillChar == null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "没有这个干员: " + charInstId);
                        return bad;
                    }
                    // 每个模板各自记 defaultSkillIndex（官方实测：术师 2 / 近卫 1 / 医疗 1）
                    com.hypergryph.arknights.core.work.processArray
                            .activeCharData(defSkillChar).put("defaultSkillIndex", defaultSkillIndex);
                    com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
                    // 官方只回 {defaultSkillIndex}
                    JSONObject dsiDelta = new JSONObject(true);
                    if (defSkillChar.getJSONObject("tmpl") != null) {
                        dsiDelta.put("tmpl", defSkillChar.getJSONObject("tmpl"));
                    } else {
                        dsiDelta.put("defaultSkillIndex", defaultSkillIndex);
                    }
                    JSONObject result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject chars = new JSONObject(true);
                    chars.put(String.valueOf(charInstId), dsiDelta);
                    troop.put("chars", chars);
                    modified.put("troop", troop);
                    JSONArray pmDefSkill = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    userDao.setUserData(uid, UserSyncData);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    mergePushMessages(result, pmDefSkill);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/boostPotential"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject BoostPotential(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "]  /charBuild/boostPotential");
        int charInstId = JsonBody.getIntValue("charInstId");
        int targetRank = JsonBody.getInteger("targetRank");
        String itemId = JsonBody.getString("itemId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject bpChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                            .getJSONObject(String.valueOf(charInstId));
                    if (bpChar == null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "没有这个干员: " + charInstId);
                        return bad;
                    }
                    // 活动潜能只能给指定干员用
                    String owner = potentialOwnerOf(itemId);
                    String bpCharId = bpChar.getString("charId");
                    if (owner != null && bpCharId != null && !owner.equals(bpCharId)) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "该潜能道具只能用于 " + owner + "，不能用于 " + bpCharId);
                        ArknightsApplication.LOGGER.info("[charBuild] boostPotential 拒绝：{} 属于 {}，目标 {}",
                                itemId, owner, bpCharId);
                        return bad;
                    }
                    // 持有数量（缺物品时原来会把背包扣成负数）
                    int bpNeed = potentialCostOf(itemId);
                    int bpHave = UserSyncData.getJSONObject("inventory").getIntValue(itemId);
                    if (bpHave < bpNeed) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "潜能道具不足: " + itemId + " 需要 " + bpNeed + "，只有 " + bpHave);
                        return bad;
                    }
                    // 潜力上限 1..5（满潜 5），越界直接拒绝
                    if (targetRank < 1 || targetRank > 5) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "潜能等级越界: " + targetRank);
                        return bad;
                    }
                    // 不能跳级
                    int bpCurRank = bpChar.getIntValue("potentialRank");
                    if (targetRank != bpCurRank + 1) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "潜能等级不连续：当前 " + bpCurRank + "，请求 " + targetRank);
                        return bad;
                    }
                    UserSyncData.getJSONObject("inventory").put(itemId, bpHave - bpNeed);

                    bpChar.put("potentialRank", targetRank);
                    com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject inventory = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject chars = new JSONObject(true);
                    JSONObject charid = new JSONObject(true);
                    charid.put("potentialRank", targetRank);
                    chars.put(String.valueOf(charInstId), charid);
                    troop.put("chars", chars);
                    inventory.put(itemId, UserSyncData.getJSONObject("inventory").getIntValue(itemId));
                    modified.put("inventory", inventory);
                    modified.put("troop", troop);
                    JSONArray pmPot = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    userDao.setUserData(uid, UserSyncData);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    result.put("result", 1);
                    mergePushMessages(result, pmPot);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/evolveChar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject EvolveChar(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/evolveChar");
        int charInstId = JsonBody.getIntValue("charInstId");
        int destEvolvePhase = JsonBody.getIntValue("destEvolvePhase");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
                    if (chars == null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "没有这个干员: " + charInstId);
                        return bad;
                    }
                    JSONObject inventory = new JSONObject(true);
                    String charid = chars.getString("charId");
                    int rarity = getCharRarity(charid);
                    JSONObject charCfg = ArknightsApplication.characterJson == null ? null
                            : ArknightsApplication.characterJson.getJSONObject(String.valueOf(charid));
                    if (charCfg == null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "干员表缺少该干员: " + charid);
                        return bad;
                    }
                    JSONArray phases = charCfg.getJSONArray("phases");
                    if (phases == null || phases.isEmpty()) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "干员表缺少精英化阶段: " + charid);
                        return bad;
                    }

                    // 精二/精一都得真实存在（12F 这种只有 E0 的干员，phase 表长度就是 1）
                    if (destEvolvePhase < 0 || destEvolvePhase >= phases.size()) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", charid + " 没有精" + destEvolvePhase + "（最多精" + (phases.size() - 1) + "）");
                        return bad;
                    }

                    // 进化消耗（材料 + 龙门币）先整体校验，再扣，避免「扣一半就报错」把存档扣坏
                    JSONObject phaseDef = phases.getJSONObject(destEvolvePhase);
                    JSONArray evolveCost = phaseDef == null ? null : phaseDef.getJSONArray("evolveCost");
                    java.util.LinkedHashMap<String, Integer> evolveNeed = new java.util.LinkedHashMap<>();
                    JSONObject invNode = UserSyncData.getJSONObject("inventory");
                    if (evolveCost != null) {
                        for (int l = 0; l < evolveCost.size(); l++) {
                            String itemid = evolveCost.getJSONObject(l).getString("id");
                            int need = evolveCost.getJSONObject(l).getIntValue("count");
                            if (itemid == null || need <= 0) {
                                continue;
                            }
                            Integer prev = evolveNeed.get(itemid);
                            evolveNeed.put(itemid, (prev == null ? 0 : prev) + need);
                        }
                    }
                    for (java.util.Map.Entry<String, Integer> e : evolveNeed.entrySet()) {
                        int have = invNode == null ? 0 : invNode.getIntValue(e.getKey());
                        if (have < e.getValue()) {
                            JSONObject bad = new JSONObject(true);
                            bad.put("result", 1);
                            bad.put("error", "材料不足: " + e.getKey() + " 需要 " + e.getValue() + " 现有 " + have);
                            return bad;
                        }
                    }
                    int goldNeed = evolveGoldCost(rarity, destEvolvePhase);
                    JSONObject statusNode = UserSyncData.getJSONObject("status");
                    int gold = statusNode.getIntValue("gold");
                    if (gold < goldNeed) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "龙门币不足: 精" + destEvolvePhase + " 需要 " + goldNeed + " 现有 " + gold);
                        return bad;
                    }
                    // 校验通过：扣材料 + 扣龙门币
                    for (java.util.Map.Entry<String, Integer> e : evolveNeed.entrySet()) {
                        int left = invNode.getIntValue(e.getKey()) - e.getValue();
                        invNode.put(e.getKey(), left);
                        inventory.put(e.getKey(), left);
                    }
                    gold -= goldNeed;

                    JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
                    String charId = tchar.getString("charId");
                    String skinAtStart = com.hypergryph.arknights.core.work.processArray.getSkin(tchar);
                    if (destEvolvePhase == 1) {

                        // 精一默认皮肤：按 skin_table.buildinEvolveMap 选（只有阿米娅有 #1+，其余仍是 #1）
                        com.hypergryph.arknights.core.work.processArray.applyEvolveSkin(tchar, charId, 1);

                        // 按 skillId 去静态表查 phase；模板干员的基节点 skills 是空的，要连模板一起解锁
                        com.hypergryph.arknights.core.work.processArray
                                .unlockSkillsForPhase(tchar, charId, 1);
                    } else if (destEvolvePhase == 2) {

                        // 精二默认皮肤：同样按 skin_table 选（没有 #2 的干员保持 #1，避免立绘丢失）
                        com.hypergryph.arknights.core.work.processArray.applyEvolveSkin(tchar, charId, 2);

                        com.hypergryph.arknights.core.work.processArray
                                .unlockSkillsForPhase(tchar, charId, 2);

                        // 精二后模组槽变成可见：官方 300 个干员实测 hide = (evolvePhase>=2 ? 0 : 1)
                        com.hypergryph.arknights.core.work.processArray.setEquipHidden(tchar, false);
                        // 客户端 haveAvailEquip 需要 currentEquip 非空；为空时选配置里的基础模组
                        // （只影响「模组系统入口」，不动具体模组的解锁条件）
                        if (com.hypergryph.arknights.core.work.processArray
                                .ensureDefaultCurrentEquip(tchar, charId, 2)) {
                            ArknightsApplication.LOGGER.info("[charBuild] {} 精二补默认基础模组 currentEquip", charId);
                        }
                    }

                    boolean skinChanged = !java.util.Objects.equals(
                            skinAtStart, com.hypergryph.arknights.core.work.processArray.getSkin(tchar));
                    UserSyncData.getJSONObject("status").put("gold", gold);
                    tchar.put("evolvePhase", destEvolvePhase);
                    tchar.put("level", 1);
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject status = new JSONObject(true);
                    status.put("gold", gold);
                    JSONObject charss = new JSONObject(true);
                    JSONObject evolveDelta;
                    // 始终回传完整干员数据：否则「服装没变」时漏传 skills/equips，客户端技能与装备不刷新
                    evolveDelta = tchar;
                    charss.put(String.valueOf(charInstId), evolveDelta);
                    troop.put("chars", charss);
                    modified.put("troop", troop);
                    modified.put("inventory", inventory);
                    modified.put("status", status);
                    JSONArray pmEvolve = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    userDao.setUserData(uid, UserSyncData);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    mergePushMessages(result, pmEvolve);
                    return result;
                }
            }
        }
    }


    /** 特训券星级：VOUCHER_ELITE_II_6 / VOUCHER_LEVELMAX_5 … → 6 / 5；非券或解析失败 -1 */
    static int voucherRarity(String itemType) {
        if (itemType == null) {
            return -1;
        }
        int i = itemType.lastIndexOf('_');
        if (i < 0 || i + 1 >= itemType.length()) {
            return -1;
        }
        try {
            return Integer.parseInt(itemType.substring(i + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 精二直升券使用后应达到的精英阶段：至少精英二，封顶该干员的最高阶段 */
    static int destPhaseForEliteVoucher(int curPhase, int maxPhase) {
        int cap = Math.max(0, maxPhase);
        return Math.min(cap, 2);
    }

    /**
     * 精英化龙门币消耗（charBuild 表口径，沿用本仓库原硬编码值）。
     * 精一：3★ 10k / 4★ 15k / 5★ 20k / 6★ 30k；精二：4★ 60k / 5★ 120k / 6★ 180k。
     */
    static int evolveGoldCost(int rarity, int destPhase) {
        if (destPhase == 1) {
            if (rarity == 2) {
                return 10000;
            }
            if (rarity == 3) {
                return 15000;
            }
            if (rarity == 4) {
                return 20000;
            }
            if (rarity == 5) {
                return 30000;
            }
            return 0;
        }
        if (destPhase == 2) {
            if (rarity == 3) {
                return 60000;
            }
            if (rarity == 4) {
                return 120000;
            }
            if (rarity == 5) {
                return 180000;
            }
            return 0;
        }
        return 0;
    }


    /** 查 itemId 的 itemType（item_table 缺失时返回 null） */
    private static String itemTypeOf(String itemId) {
        if (itemId == null || ArknightsApplication.itemTable == null) {
            return null;
        }
        JSONObject meta = ArknightsApplication.itemTable.getJSONObject(itemId);
        return meta == null ? null : meta.getString("itemType");
    }

    /** 校验特训券：类型前缀 + 星级必须匹配干员 */
    private static String checkTrainingVoucher(String itemId, String needPrefix, JSONObject tchar) {
        String itemType = itemTypeOf(itemId);
        if (itemType == null || !itemType.startsWith(needPrefix)) {
            return "道具类型不对（需要 " + needPrefix + "*）：" + itemId + " -> " + itemType;
        }
        int voucherRarity = voucherRarity(itemType);
        String charId = tchar.getString("charId");
        JSONObject cfg = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        int charRarity = 0;
        if (cfg != null) {
            String r = cfg.getString("rarity");
            int idx = r == null ? -1 : r.lastIndexOf('_');
            if (idx > 0) {
                try {
                    charRarity = Integer.parseInt(r.substring(idx + 1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (voucherRarity > 0 && charRarity > 0 && voucherRarity != charRarity) {
            return "券星级与干员不符：券 " + voucherRarity + "★ / 干员 " + charRarity + "★";
        }
        return null;
    }

    @PostMapping(
            value = {"/evolveCharUseItem"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject evolveCharUseItem(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/evolveCharUseItem");
        int charInstId = JsonBody.getIntValue("charInstId");
        String itemId = JsonBody.getString("itemId");
        int instId = JsonBody.getIntValue("instId");

        JSONObject result = new JSONObject(true);
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
            Account account = (Account)Accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }

            JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
            JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
            if (tchar == null) {
                result.put("result", 1);
                result.put("error", "没有这个干员: " + charInstId);
                return result;
            }

            // 必须是精二直升券，且星级与干员匹配（原先任何消耗品都能触发升阶）
            String voucherErr = checkTrainingVoucher(itemId, "VOUCHER_ELITE_II", tchar);
            if (voucherErr != null) {
                result.put("result", 1);
                result.put("error", voucherErr);
                return result;
            }

            String charId = tchar.getString("charId");
            int curPhase = tchar.getIntValue("evolvePhase");
            int maxPhase = 0;
            JSONArray charPhases = ArknightsApplication.characterJson.getJSONObject(charId).getJSONArray("phases");
            if (charPhases != null) {
                maxPhase = Math.max(0, charPhases.size() - 1);
            }
            if (curPhase >= maxPhase) {
                result.put("result", 1);
                result.put("error", charId + " 已经到最高精英阶段（精" + maxPhase + "），不能用精二直升凭证");
                return result;
            }
            JSONObject consumableDelta = spendConsumable(UserSyncData, itemId, instId);
            if (consumableDelta == null) {
                result.put("result", 1);
                result.put("error", "没有这件特训装置: " + itemId + " / instId=" + instId);
                return result;
            }
            // 精二直升：一张券直接到精英二（而非只 +1 阶）
            int destPhase = destPhaseForEliteVoucher(curPhase, maxPhase);
            // 按 skin_table 选有效默认皮肤（自购服装保留），再解锁技能/模组槽
            com.hypergryph.arknights.core.work.processArray.applyEvolveSkin(tchar, charId, destPhase);
            com.hypergryph.arknights.core.work.processArray.unlockSkillsForPhase(tchar, charId, destPhase);
            if (destPhase >= 2) {
                com.hypergryph.arknights.core.work.processArray.setEquipHidden(tchar, false);
                com.hypergryph.arknights.core.work.processArray
                        .ensureDefaultCurrentEquip(tchar, charId, destPhase);
            }
            tchar.put("evolvePhase", destPhase);
            com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);

            JSONObject charss = new JSONObject(true);
            charss.put(String.valueOf(charInstId), tchar);
            JSONObject troop = new JSONObject(true);
            troop.put("chars", charss);

            JSONObject modified = new JSONObject(true);
            modified.put("consumable", consumableDelta);
            modified.put("troop", troop);
            JSONArray pmEvolveItem = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(account.getUid(), UserSyncData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            mergePushMessages(result, pmEvolveItem);
            ArknightsApplication.LOGGER.info("[evolveCharUseItem] {} ({}) 精二，消耗 {}/{}", charId, charInstId, itemId, instId);
            return result;
        }
    }

    @PostMapping(
            value = {"/upgradeCharLevelMaxUseItem"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject upgradeCharLevelMaxUseItem(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/upgradeCharLevelMaxUseItem");
        // 官方字段：charInsId / itemInsId；兼容带 t 的写法
        int charInstId = JsonBody.containsKey("charInsId") ? JsonBody.getIntValue("charInsId") : JsonBody.getIntValue("charInstId");
        String itemId = JsonBody.getString("itemId");
        int instId = JsonBody.containsKey("itemInsId") ? JsonBody.getIntValue("itemInsId") : JsonBody.getIntValue("instId");

        JSONObject result = new JSONObject(true);
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
            Account account = (Account)Accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }

            JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
            JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
            if (tchar == null) {
                result.put("result", 1);
                result.put("error", "没有这个干员: " + charInstId);
                return result;
            }

            // 必须是等级特训券且星级匹配（原先任意消耗品都能顶到满级）
            String lvErr = checkTrainingVoucher(itemId, "VOUCHER_LEVELMAX", tchar);
            if (lvErr != null) {
                result.put("result", 1);
                result.put("error", lvErr);
                return result;
            }

            JSONObject consumableDelta = spendConsumable(UserSyncData, itemId, instId);
            if (consumableDelta == null) {
                result.put("result", 1);
                result.put("error", "没有这件特训装置: " + itemId + " / instId=" + instId);
                return result;
            }

            String charId = tchar.getString("charId");
            int phase = tchar.getIntValue("evolvePhase");
            int maxLevel = maxLevelOf(charId, phase);
            tchar.put("level", maxLevel);
            tchar.put("exp", 0);
            com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);

            JSONObject charDelta = new JSONObject(true);
            charDelta.put("level", maxLevel);
            charDelta.put("exp", 0);
            JSONObject charss = new JSONObject(true);
            charss.put(String.valueOf(charInstId), charDelta);
            JSONObject troop = new JSONObject(true);
            troop.put("chars", charss);

            JSONObject modified = new JSONObject(true);
            modified.put("consumable", consumableDelta);
            modified.put("troop", troop);
            JSONArray pmLvMax = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(account.getUid(), UserSyncData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            mergePushMessages(result, pmLvMax);
            ArknightsApplication.LOGGER.info("[upgradeCharLevelMaxUseItem] {} ({}) -> 精{} 满级 {}", charId, charInstId, phase, maxLevel);
            return result;
        }
    }

    private static JSONObject spendConsumable(JSONObject UserSyncData, String itemId, int instId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        if (consumable == null) {
            return null;
        }
        JSONObject byInst = consumable.getJSONObject(itemId);
        if (byInst == null) {
            return null;
        }
        JSONObject inst = byInst.getJSONObject(String.valueOf(instId));
        if (inst == null || inst.getIntValue("count") <= 0) {
            return null;
        }
        inst.put("count", 0);
        inst.put("ts", -1);

        JSONObject after = new JSONObject(true);
        after.put("ts", -1);
        after.put("count", 0);
        JSONObject oneInst = new JSONObject(true);
        oneInst.put(String.valueOf(instId), after);
        JSONObject delta = new JSONObject(true);
        delta.put(itemId, oneInst);
        return delta;
    }

    private static int maxLevelOf(String charId, int phase) {
        try {
            JSONObject def = ArknightsApplication.characterJson.getJSONObject(charId);
            JSONArray phases = def == null ? null : def.getJSONArray("phases");
            if (phases != null && phase >= 0 && phase < phases.size()) {
                int max = phases.getJSONObject(phase).getIntValue("maxLevel");
                if (max > 0) {
                    return max;
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[charBuild] 取 {} 精{} 等级上限失败: {}", charId, phase, e.toString());
        }
        // 兜底：按精英阶段取最常见的上限
        return phase >= 2 ? 90 : (phase == 1 ? 80 : 50);
    }

    @PostMapping(
            value = {"/changeCharSkin"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject ChangeCharSkin(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/changeCharSkin");
        int charInstId = JsonBody.getIntValue("charInstId");
        String skinId = JsonBody.getString("skinId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject skinChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                            .getJSONObject(String.valueOf(charInstId));
                    if (skinChar == null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "干员不存在: " + charInstId);
                        return bad;
                    }
                    // 基节点字段是 skin，模板 patch 里叫 skinId
                    com.hypergryph.arknights.core.work.processArray.setSkin(skinChar, skinId);
                    userDao.setUserData(uid, UserSyncData);
                    // 官方只回变更字段（2026-10-27 实测 103 B）：
                    //   非模板干员 -> {"skin": "..."}；模板干员 -> 整个 tmpl（skinId 在 patch 里）
                    JSONObject skinDelta = new JSONObject(true);
                    if (skinChar.getJSONObject("tmpl") != null) {
                        skinDelta.put("tmpl", skinChar.getJSONObject("tmpl"));
                    } else {
                        skinDelta.put("skin", skinId);
                    }
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject chars = new JSONObject(true);
                    chars.put(String.valueOf(charInstId), skinDelta);
                    troop.put("chars", chars);
                    modified.put("troop", troop);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/setCharVoiceLan"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject setCharVoiceLan(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/setCharVoiceLan");
        JSONArray charList = JsonBody.getJSONArray("charList");
        String voiceLan = JsonBody.getString("voiceLan");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject allChars = UserSyncData.getJSONObject("troop").getJSONObject("chars");
                    JSONObject charsDelta = new JSONObject(true);
                    if (charList != null && allChars != null) {
                        for (int i = 0; i < charList.size(); ++i) {
                            String key = charList.getString(i);
                            JSONObject ch = key == null ? null : allChars.getJSONObject(key);
                            if (ch != null) {
                                ch.put("voiceLan", voiceLan);
                                JSONObject oneDelta = new JSONObject(true);
                                oneDelta.put("voiceLan", voiceLan);
                                charsDelta.put(key, oneDelta);
                            }
                        }
                    }

                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    troop.put("chars", charsDelta);
                    modified.put("troop", troop);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/batchSetCharVoiceLan"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject batchSetCharVoiceLan(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/batchSetCharVoiceLan");
        String voiceLan = JsonBody.getString("voiceLan");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject voiceLangDict = ArknightsApplication.charwordTable.getJSONObject("voiceLangDict");
                    JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars");
                    JSONObject charsDelta = new JSONObject(true);
                    if (chars != null) {
                        Iterator var12 = chars.entrySet().iterator();
                        while (var12.hasNext()) {
                            Map.Entry entry = (Map.Entry) var12.next();
                            String instKey = entry.getKey().toString();
                            JSONObject ch = chars.getJSONObject(instKey);
                            if (ch == null) {
                                continue;
                            }
                            String charId = ch.getString("charId");
                            if (voiceLangDict != null && voiceLangDict.containsKey(charId)) {
                                JSONObject cvDictionary = voiceLangDict.getJSONObject(charId).getJSONObject("dict");
                                if (cvDictionary != null && cvDictionary.containsKey(voiceLan)) {
                                    if (!voiceLan.equals(ch.getString("voiceLan"))) {
                                        ch.put("voiceLan", voiceLan);
                                        JSONObject oneDelta = new JSONObject(true);
                                        oneDelta.put("voiceLan", voiceLan);
                                        charsDelta.put(instKey, oneDelta);
                                    }
                                }
                            }
                        }
                    }

                    UserSyncData.getJSONObject("status").put("globalVoiceLan", voiceLan);
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    if (!charsDelta.isEmpty()) {
                        JSONObject troopDelta = new JSONObject(true);
                        troopDelta.put("chars", charsDelta);
                        modified.put("troop", troopDelta);
                    }
                    JSONObject stDelta = new JSONObject(true);
                    stDelta.put("globalVoiceLan", voiceLan);
                    modified.put("status", stDelta);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    result.put("result", 0);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/unlockEquipment"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject unlockEquipment(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/unlockEquipment");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        String equipId = JsonBody.getString("equipId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject unlockChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                            .getJSONObject(String.valueOf(charInstId));
                    // 模板干员（阿米娅）的 equip 在 tmpl[currentTmpl] 里，基节点是空对象
                    JSONObject unlockTarget = com.hypergryph.arknights.core.work.processArray
                            .activeCharData(unlockChar);
                    if (unlockTarget.getJSONObject("equip") == null) {
                        unlockTarget.put("equip", new JSONObject(true));
                    }
                    JSONObject eqSlot = unlockTarget.getJSONObject("equip").getJSONObject(equipId);
                    if (eqSlot == null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "没有这个模组槽: " + equipId);
                        return bad;
                    }
                    if (eqSlot.getIntValue("locked") == 0) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "该模组已解锁");
                        return bad;
                    }
                    // 解锁条件：归属 / 精英阶段 / 等级 / 信赖
                    String condError = checkEquipUnlockConditions(unlockChar, unlockTarget, equipId);
                    if (condError == null) {
                        condError = checkEquipMissions(UserSyncData,
                                ArknightsApplication.uniequipTable == null ? null
                                        : ArknightsApplication.uniequipTable.getJSONObject(equipId));
                    }
                    if (condError != null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", condError);
                        ArknightsApplication.LOGGER.info("[charBuild] unlockEquipment 拒绝 {}: {}", equipId, condError);
                        return bad;
                    }

                    // 扣解锁消耗：uniequip_table.equipDict[equipId].itemCost["1"]
                    JSONObject invDelta = new JSONObject(true);
                    JSONObject statDelta = new JSONObject(true);
                    String costError = consumeEquipCost(UserSyncData, equipId, 1, invDelta, statDelta);
                    if (costError != null) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", costError);
                        return bad;
                    }

                    eqSlot.put("locked", 0);
                    eqSlot.put("level", 1);

                    JSONObject result = new JSONObject(true);
                    result.put("result", 0);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject chars = new JSONObject(true);
                    chars.put(String.valueOf(charInstId), UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)));
                    troop.put("chars", chars);
                    modified.put("troop", troop);
                    if (!invDelta.isEmpty()) {
                        modified.put("inventory", invDelta);
                    }
                    if (!statDelta.isEmpty()) {
                        modified.put("status", statDelta);
                    }
                    JSONArray pmUnlockEq = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    userDao.setUserData(uid, UserSyncData);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    mergePushMessages(result, pmUnlockEq);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/setEquipment"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject setEquipment(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/setEquipment");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        String equipId = JsonBody.getString("equipId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject setChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                            .getJSONObject(String.valueOf(charInstId));
                    // 客户端会带 templateId（非模板干员为 null），有就按它写，没有才回落到 currentTmpl
                    JSONObject setTarget = com.hypergryph.arknights.core.work.processArray
                            .templateNode(setChar, templateId);
                    setTarget.put("currentEquip", equipId);
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    result.put("result", 0);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject chars = new JSONObject(true);
                    chars.put(String.valueOf(charInstId), UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)));
                    troop.put("chars", chars);
                    modified.put("troop", troop);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/upgradeEquipment"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject upgradeEquipment(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /charBuild/upgradeEquipment");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        String equipId = JsonBody.getString("equipId");
        int targetLevel = JsonBody.getIntValue("targetLevel");

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
            Long uid = ((Account)Accounts.get(0)).getUid();
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }

            JSONObject UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
            JSONObject upChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                    .getJSONObject(String.valueOf(charInstId));
            JSONObject upTarget = com.hypergryph.arknights.core.work.processArray
                    .templateNode(upChar, templateId);

            JSONObject upEquipMap = upTarget.getJSONObject("equip");
            JSONObject upSlot = upEquipMap == null ? null : upEquipMap.getJSONObject(equipId);
            if (upSlot == null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "没有这个模组槽: " + equipId);
                return bad;
            }
            if (upSlot.getIntValue("locked") != 0) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "该模组尚未解锁");
                return bad;
            }
            int curLevel = upSlot.getIntValue("level");
            if (targetLevel != curLevel + 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", "等级不连续：当前 " + curLevel + "，请求 " + targetLevel);
                return bad;
            }

            // 消耗 = equipDict[equipId].itemCost[targetLevel]
            JSONObject invDelta = new JSONObject(true);
            JSONObject statDelta = new JSONObject(true);
            String costError = consumeEquipCost(UserSyncData, equipId, targetLevel, invDelta, statDelta);
            if (costError != null) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 1);
                bad.put("error", costError);
                return bad;
            }

            upSlot.put("level", targetLevel);

            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            JSONObject modified = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            JSONObject troop = new JSONObject(true);
            JSONObject chars = new JSONObject(true);
            // 官方回整个干员对象（含 equip），照做
            chars.put(String.valueOf(charInstId), UserSyncData.getJSONObject("troop").getJSONObject("chars")
                    .getJSONObject(String.valueOf(charInstId)));
            troop.put("chars", chars);
            modified.put("troop", troop);
            if (!invDelta.isEmpty()) {
                modified.put("inventory", invDelta);
            }
            if (!statDelta.isEmpty()) {
                modified.put("status", statDelta);
            }
            JSONArray pmUpEq = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(uid, UserSyncData);
            playerDataDelta.put("deleted", new JSONObject(true));
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            mergePushMessages(result, pmUpEq);
            return result;
        }
    }

    /**
     * 模组解锁条件：归属、精英阶段、等级、信赖。
     *
     * <p>数据来自 {@code uniequip_table.equipDict}（{@code ArknightsApplication.uniequipTable} 就是这个字典）：
     * {@code charId} / {@code unlockEvolvePhase} / {@code unlockLevel} / {@code unlockFavors}。
     *
     * @return 不满足时的原因；满足返回 null
     */
    static String checkEquipUnlockConditions(JSONObject charData, JSONObject activeNode, String equipId) {
        JSONObject dict = ArknightsApplication.uniequipTable;
        JSONObject def = dict == null || equipId == null ? null : dict.getJSONObject(equipId);
        if (def == null) {
            return "找不到该模组的配置: " + equipId;
        }
        String belong = def.getString("charId");
        String charId = charData == null ? null : charData.getString("charId");
        if (belong != null && charId != null && !belong.equals(charId)) {
            return "该模组不属于此干员: " + equipId + " 属于 " + belong;
        }
        String phaseText = def.getString("unlockEvolvePhase");
        int needPhase = 0;
        if (phaseText != null && !phaseText.isEmpty()) {
            try {
                needPhase = ArknightsApplication.getCharPhase(phaseText);
            } catch (NumberFormatException e) {
                needPhase = 0;
            }
        }
        int havePhase = activeNode != null && activeNode.containsKey("evolvePhase")
                ? activeNode.getIntValue("evolvePhase")
                : (charData == null ? 0 : charData.getIntValue("evolvePhase"));
        if (havePhase < needPhase) {
            return "精英阶段不足：需要精" + needPhase + "，当前精" + havePhase;
        }
        int needLevel = def.getIntValue("unlockLevel");
        int haveLevel = activeNode != null && activeNode.containsKey("level")
                ? activeNode.getIntValue("level")
                : (charData == null ? 0 : charData.getIntValue("level"));
        if (needLevel > 0 && haveLevel < needLevel) {
            return "等级不足：需要 " + needLevel + " 级，当前 " + haveLevel + " 级";
        }
        int needFavor = favorRequiredFor(def, 1);
        int haveFavor = charData == null ? 0 : charData.getIntValue("favorPoint");
        if (needFavor > 0 && haveFavor < needFavor) {
            return "信赖不足：需要 " + needFavor + "，当前 " + haveFavor;
        }
        return null;
    }

    /**
     * {@code unlockFavors} 是按模组等级分的对象（如 {@code {"1":0,"2":2732,"3":10070}}），
     * 取目标等级那一档；缺省或非对象时按 0。
     */
    static int favorRequiredFor(JSONObject equipDef, int targetLevel) {
        if (equipDef == null) {
            return 0;
        }
        Object raw = equipDef.get("unlockFavors");
        if (raw instanceof JSONObject favors) {
            return Math.max(0, favors.getIntValue(String.valueOf(targetLevel)));
        }
        if (raw instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        return 0;
    }

    /** 合并同名材料（itemCost 里同一 id 可能分多条，必须先求和再核对库存） */
    private static java.util.Map<String, Integer> mergeCostItems(JSONArray cost) {
        java.util.Map<String, Integer> merged = new java.util.LinkedHashMap<>();
        if (cost == null) {
            return merged;
        }
        for (int i = 0; i < cost.size(); i++) {
            JSONObject item = cost.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String id = item.getString("id");
            if (id == null) {
                continue;
            }
            merged.merge(id, Math.max(0, item.getIntValue("count")), Integer::sum);
        }
        return merged;
    }

    /** config.json 的 char.disableEquipUlk：true 表示关闭模组解锁任务门槛 */
    static boolean disableEquipUlk() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject ch = cfg == null ? null : cfg.getJSONObject("char");
            return ch != null && ch.getBooleanValue("disableEquipUlk");
        } catch (Exception e) {
            return false;
        }
    }

    /** uniequip_table.missionList 的懒加载缓存（ArknightsApplication.uniequipTable 只有 equipDict） */
    private static JSONObject UNIEQUIP_MISSIONS_CACHE = null;

    static synchronized JSONObject uniequipMissionTable() {
        if (UNIEQUIP_MISSIONS_CACHE != null) {
            return UNIEQUIP_MISSIONS_CACHE;
        }
        JSONObject out = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/uniequip_table.json";
            JSONObject table = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject missions = table == null ? null : table.getJSONObject("missionList");
            if (missions != null) {
                out = missions;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[charBuild] 读取 uniequip_table.missionList 失败: {}", e.toString());
        }
        UNIEQUIP_MISSIONS_CACHE = out;
        return out;
    }

    /**
     * 模组任务的目标值，统一交由 checkBattleEquipUlk.targetOf 计算。
     */
    static int missionTargetOf(JSONObject missionDef) {
        return com.hypergryph.arknights.core.function.checkBattleEquipUlk.targetOf(missionDef);
    }

    /**
     * 为老存档补齐模组任务 0/target 占位，并按目标值定义校准老存档中错置的 target，不覆盖已有真实进度。
     *
     * @return 本次新增或校准的任务条数
     */
    public static int repairEquipMissions(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject dict = ArknightsApplication.uniequipTable;
        if (dict == null || dict.isEmpty()) {
            return 0;
        }
        JSONObject missionsDef = uniequipMissionTable();
        if (missionsDef.isEmpty()) {
            return 0;
        }
        JSONObject equipment = userData.getJSONObject("equipment");
        if (equipment == null) {
            equipment = new JSONObject(true);
            userData.put("equipment", equipment);
        }
        JSONObject tracked = equipment.getJSONObject("missions");
        if (tracked == null) {
            tracked = new JSONObject(true);
            equipment.put("missions", tracked);
        }
        int added = 0;
        boolean skipUlk = disableEquipUlk();
        for (String equipId : new java.util.ArrayList<>(dict.keySet())) {
            JSONObject def = dict.getJSONObject(equipId);
            if (def == null || !def.getBooleanValue("hasUnlockMission")) {
                continue;
            }
            JSONArray list = def.getJSONArray("missionList");
            if (list == null) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                String missionId = list.getString(i);
                if (missionId == null) {
                    continue;
                }
                int expectedTarget = missionTargetOf(missionsDef.getJSONObject(missionId));
                JSONObject existing = tracked.getJSONObject(missionId);
                if (existing == null) {
                    JSONObject record = new JSONObject(true);
                    record.put("value", 0);
                    record.put("target", expectedTarget);
                    tracked.put(missionId, record);
                    added++;
                } else if (!skipUlk && expectedTarget > 0) {
                    int curTarget = existing.getIntValue("target");
                    if (curTarget != expectedTarget) {
                        int curVal = existing.getIntValue("value");
                        existing.put("target", expectedTarget);
                        if (curVal > expectedTarget) {
                            existing.put("value", expectedTarget);
                        }
                        added++;
                    }
                }
            }
        }
        if (disableEquipUlk()) {
            int relaxed = 0;
            for (String mid : new java.util.ArrayList<>(tracked.keySet())) {
                JSONObject r = tracked.getJSONObject(mid);
                if (r == null) {
                    continue;
                }
                int v = r.getIntValue("value");
                if (r.getIntValue("target") != v) {
                    r.put("target", v);
                    relaxed++;
                }
            }
            if (relaxed > 0) {
                ArknightsApplication.LOGGER.info("[charBuild] char.disableEquipUlk=true，{} 条模组任务 target 已对齐 value",
                        relaxed);
            }
            added += relaxed;
        }
        if (added > 0) {
            ArknightsApplication.LOGGER.info("[charBuild] 模组任务补齐/校准 {} 条（共 {} 条）", added, tracked.size());
        }
        return added;
    }

    static String checkEquipMissions(JSONObject userData, JSONObject equipDef) {
        if (equipDef == null || !equipDef.getBooleanValue("hasUnlockMission")) {
            return null;
        }
        if (disableEquipUlk()) {
            return null;
        }
        com.alibaba.fastjson.JSONArray missions = equipDef.getJSONArray("missionList");
        if (missions == null || missions.isEmpty()) {
            return null;
        }
        JSONObject equipment = userData == null ? null : userData.getJSONObject("equipment");
        JSONObject tracked = equipment == null ? null : equipment.getJSONObject("missions");
        java.util.List<String> unfinished = new java.util.ArrayList<>();
        int known = 0;
        for (int i = 0; i < missions.size(); i++) {
            String missionId = missions.getString(i);
            if (missionId == null) {
                continue;
            }
            JSONObject record = tracked == null ? null : tracked.getJSONObject(missionId);
            if (record == null) {
                continue;                 // 没有记录 → 未追踪
            }
            known++;
            int value = record.getIntValue("value");
            int target = record.getIntValue("target");
            if (target > 0 && value < target) {
                unfinished.add(missionId + " " + value + "/" + target);
            }
        }
        if (known == 0) {
            ArknightsApplication.LOGGER.info("[charBuild] 模组 {} 的任务进度尚未追踪，暂不拦截解锁",
                    equipDef.getString("uniEquipId"));
            return null;
        }
        if (!unfinished.isEmpty()) {
            return "模组任务未完成: " + String.join("，", unfinished);
        }
        return null;
    }

    /**
     * 潜能道具指定的干员：活动潜能的权威映射在
     * {@code uniequip_table.retroTrailList.<retroId>.relatedFullPotentialItemId → relatedChar}；
     * 没有该映射时退化为 id 里的 {@code _char_<xxx>} 段。都不匹配返回 null（表示不限干员）。
     */
    static String potentialOwnerOf(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        JSONObject uniequipTable = ArknightsApplication.uniequipTable;
        // ArknightsApplication.uniequipTable 是 equipDict，所以活动表要从别处取
        JSONObject retroTable = ArknightsApplication.retroTable;
        JSONObject trails = retroTable == null ? null : retroTable.getJSONObject("retroTrailList");
        if (trails != null) {
            for (String retroId : trails.keySet()) {
                JSONObject trail = trails.getJSONObject(retroId);
                if (trail == null) {
                    continue;
                }
                String mapped = trail.getString("relatedFullPotentialItemId");
                if (mapped == null || mapped.isEmpty()) {
                    // 实测 retro_table.retroTrailList 里真正带道具 id 的是 fullPotentialItemId
                    mapped = trail.getString("fullPotentialItemId");
                }
                String relatedChar = trail.getString("relatedChar");
                if (itemId.equals(mapped) && relatedChar != null && relatedChar.startsWith("char_")) {
                    return relatedChar;
                }
            }
        }
        int at = itemId.indexOf("_char_");
        if (at >= 0) {
            String suffix = itemId.substring(at + 1);      // 保留 "char_"
            return suffix.startsWith("char_") ? suffix : "char_" + suffix;
        }
        return uniequipTable == null ? null : null;
    }

    /** 潜能道具单次消耗数量：指定干员的信物 1 件，通用信物 4 件 */
    static int potentialCostOf(String itemId) {
        return itemId != null && itemId.indexOf("_char_") >= 0 ? 1 : 4;
    }

    private String consumeEquipCost(JSONObject UserSyncData, String equipId, int level,
                                    JSONObject invDelta, JSONObject statDelta) {
        JSONObject equipDict = ArknightsApplication.uniequipTable;
        JSONObject def = equipDict == null ? null : equipDict.getJSONObject(equipId);
        if (def == null) {
            return "模组表里没有 " + equipId;
        }
        JSONObject itemCost = def.getJSONObject("itemCost");
        JSONArray cost = itemCost == null ? null : itemCost.getJSONArray(String.valueOf(level));
        if (cost == null || cost.isEmpty()) {
            return "模组表里没有第 " + level + " 级的消耗";
        }
        // 先把同一 id 的多条合并，再统一核对，避免「各自够、合计不够」扣成负数
        int goldNeed = 0;
        java.util.Map<String, Integer> materialNeed = new java.util.LinkedHashMap<>();
        for (int i = 0; i < cost.size(); i++) {
            JSONObject item = cost.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String id = item.getString("id");
            String type = item.getString("type");
            int need = Math.max(0, item.getIntValue("count"));
            if ("GOLD".equals(type) || "4001".equals(id)) {
                goldNeed += need;
            } else if (id != null) {
                materialNeed.merge(id, need, Integer::sum);
            }
        }
        if (goldNeed > 0 && UserSyncData.getJSONObject("status").getIntValue("gold") < goldNeed) {
            return "龙门币不足（需要 " + goldNeed + "）";
        }
        for (java.util.Map.Entry<String, Integer> e : materialNeed.entrySet()) {
            int have = UserSyncData.getJSONObject("inventory").getIntValue(e.getKey());
            if (have < e.getValue()) {
                return "材料不足: " + e.getKey() + " 需要 " + e.getValue() + "，只有 " + have;
            }
        }
        if (goldNeed > 0) {
            int left = UserSyncData.getJSONObject("status").getIntValue("gold") - goldNeed;
            UserSyncData.getJSONObject("status").put("gold", left);
            statDelta.put("gold", left);
        }
        for (java.util.Map.Entry<String, Integer> e : materialNeed.entrySet()) {
            int left = UserSyncData.getJSONObject("inventory").getIntValue(e.getKey()) - e.getValue();
            UserSyncData.getJSONObject("inventory").put(e.getKey(), left);
            invDelta.put(e.getKey(), left);
        }
        return null;
    }

    @PostMapping(
            value = {"/addonStory/unlock"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject addonStoryUnlock(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/addonStory/unlock");
        String charId = JsonBody.getString("charId");
        String storyId = JsonBody.getString("storyId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject story = new JSONObject(true);
                    story.put("fts", (new Date()).getTime() / 1000L);
                    story.put("rts", (new Date()).getTime() / 1000L);
                    JSONObject addon = UserSyncData.getJSONObject("troop").getJSONObject("addon");
                    JSONObject char_data = new JSONObject(true);
                    JSONObject story_1;
                    if (addon.containsKey(charId)) {
                        if (addon.getJSONObject(charId).containsKey("story")) {
                            addon.getJSONObject(charId).getJSONObject("story").put(storyId, story);
                            UserSyncData.getJSONObject("troop").put("addon", addon);
                        } else {
                            story_1 = new JSONObject(true);
                            story_1.put(storyId, story);
                            char_data = addon.getJSONObject(charId);
                            char_data.put("story", story_1);
                            addon.put(charId, char_data);
                            UserSyncData.getJSONObject("troop").put("addon", addon);
                        }
                    } else {
                        story_1 = new JSONObject(true);
                        story_1.put(storyId, story);
                        char_data.put("story", story_1);
                        addon.put(charId, char_data);
                        UserSyncData.getJSONObject("troop").put("addon", addon);
                    }

                    story_1 = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    troop.put("addon", addon);
                    modified.put("troop", troop);
                    JSONArray pmStory = com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(UserSyncData, modified, null);
                    userDao.setUserData(uid, UserSyncData);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    story_1.put("playerDataDelta", playerDataDelta);
                    mergePushMessages(story_1, pmStory);
                    return story_1;
                }
            }
        }
    }

    @PostMapping(
            value = {"/addonStage/battleStart"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject addonStageBattleStart(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/addonStage/battleStart");
        String charId = JsonBody.getString("charId");
        String stageId = JsonBody.getString("stageId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject story = new JSONObject(true);
                    story.put("fts", -1);
                    story.put("rts", -1);
                    story.put("startTime", (Object)null);
                    story.put("startTimes", 0);
                    story.put("state", 0);
                    JSONObject addon = UserSyncData.getJSONObject("troop").getJSONObject("addon");
                    JSONObject result;
                    // 只补齐缺失节点，不能重建 char 节点 —— 原来三个分支都用只含 stage 的
                    // 新对象 put 回去，会把已解锁的密录（story）整个冲掉
                    JSONObject charNode = addon.getJSONObject(charId);
                    if (charNode == null) {
                        charNode = new JSONObject(true);
                        addon.put(charId, charNode);
                    }
                    JSONObject stageNode = charNode.getJSONObject("stage");
                    if (stageNode == null) {
                        stageNode = new JSONObject(true);
                        charNode.put("stage", stageNode);
                    }
                    if (!stageNode.containsKey(stageId)) {
                        stageNode.put(stageId, story);
                    }
                    UserSyncData.getJSONObject("troop").put("addon", addon);

                    if (UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId).getJSONObject("stage").getJSONObject(stageId).getIntValue("state") != 3) {
                        UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId).getJSONObject("stage").getJSONObject(stageId).put("state", 1);
                    }

                    userDao.setUserData(uid, UserSyncData);
                    result = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    troop.put("addon", addon);
                    modified.put("troop", troop);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    result.put("battleId", charId + "&" + stageId);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/addonStage/battleFinish"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject addonStageBattleFinish(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/addonStage/battleFinish");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject BattleData = Utils.BattleData_decrypt(JsonBody.getString("data"), UserSyncData.getJSONObject("pushFlags").getString("status"));
                    String stageId = BattleData.getString("battleId").substring(BattleData.getString("battleId").indexOf("&") + 1);
                    String charId = BattleData.getString("battleId").substring(0, BattleData.getString("battleId").indexOf("&"));
                    JSONObject stageData = UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId).getJSONObject("stage").getJSONObject(stageId);
                    int DropRate = ArknightsApplication.serverConfig.getJSONObject("battle").getIntValue("dropRate");
                    int completeState = BattleData.getIntValue("completeState");
                    if (ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug")) {
                        completeState = 3;
                    }

                    JSONArray firstRewards = new JSONArray();
                    JSONObject diamondShard;
                    JSONObject result;
                    JSONObject playerDataDelta;
                    JSONObject modified;
                    JSONObject troop;
                    if (completeState == 1) {
                        if (stageData.getIntValue("state") != 3) {
                            stageData.put("state", completeState);
                        }

                        diamondShard = new JSONObject(true);
                        result = new JSONObject(true);
                        playerDataDelta = new JSONObject(true);
                        modified = new JSONObject(true);
                        troop = new JSONObject(true);
                        troop.put(charId, UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId));
                        modified.put("addon", troop);
                        playerDataDelta.put("troop", modified);
                        playerDataDelta.put("deleted", new JSONObject(true));
                        // 失败也要落库：原来直接 return，悖论模拟的失败进度会丢
                        userDao.setUserData(uid, UserSyncData);
                        result.put("modified", playerDataDelta);
                        diamondShard.put("playerDataDelta", result);
                        diamondShard.put("firstRewards", firstRewards);
                        diamondShard.put("result", 0);
                        return diamondShard;
                    } else if (stageData.getIntValue("state") == 3) {
                        diamondShard = new JSONObject(true);
                        result = new JSONObject(true);
                        playerDataDelta = new JSONObject(true);
                        modified = new JSONObject(true);
                        troop = new JSONObject(true);
                        troop.put(charId, UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId));
                        modified.put("addon", troop);
                        playerDataDelta.put("troop", modified);
                        playerDataDelta.put("deleted", new JSONObject(true));
                        result.put("modified", playerDataDelta);
                        diamondShard.put("playerDataDelta", result);
                        diamondShard.put("firstRewards", firstRewards);
                        diamondShard.put("result", 0);
                        return diamondShard;
                    } else {
                        diamondShard = new JSONObject(true);
                        diamondShard.put("count", 200 * DropRate);
                        diamondShard.put("id", "4003");
                        diamondShard.put("type", "DIAMOND_SHD");
                        firstRewards.add(diamondShard);
                        UserSyncData.getJSONObject("status").put("diamondShard", UserSyncData.getJSONObject("status").getIntValue("diamondShard") + 200 * DropRate);
                        stageData.put("state", completeState);
                        stageData.put("fts", (new Date()).getTime() / 1000L);
                        stageData.put("rts", (new Date()).getTime() / 1000L);
                        result = new JSONObject(true);
                        playerDataDelta = new JSONObject(true);
                        modified = new JSONObject(true);
                        troop = new JSONObject(true);
                        JSONObject addon = new JSONObject(true);
                        addon.put(charId, UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId));
                        troop.put("addon", addon);
                        modified.put("troop", troop);
                        // 首通 200 合成玉要实时下发给客户端（原来只改了存档，modified 里没有 status）
                        JSONObject statusDelta = new JSONObject(true);
                        statusDelta.put("diamondShard",
                                UserSyncData.getJSONObject("status").getIntValue("diamondShard"));
                        modified.put("status", statusDelta);
                        JSONArray pmStage = com.hypergryph.arknights.core.function.MedalHelper
                                .syncAndPutDelta(UserSyncData, modified, null);
                        userDao.setUserData(uid, UserSyncData);
                        playerDataDelta.put("modified", modified);
                        playerDataDelta.put("deleted", new JSONObject(true));
                        result.put("playerDataDelta", playerDataDelta);
                        result.put("firstRewards", firstRewards);
                        result.put("result", 0);
                        mergePushMessages(result, pmStage);
                        return result;
                    }
                }
            }
        }
    }

    @PostMapping(
            value = {"/changeCharTemplate"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeCharTemplate(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/changeCharTemplate");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（锁外读到的那份 Account 不能用，否则锁形同虚设）
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
                Long uid = ((Account)Accounts.get(0)).getUid();
                JSONObject UserSyncData;
                if (((Account)Accounts.get(0)).getBan() == 1L) {
                    response.setStatus(500);
                    UserSyncData = new JSONObject(true);
                    UserSyncData.put("statusCode", 403);
                    UserSyncData.put("error", "Bad Request");
                    UserSyncData.put("message", "error");
                    return UserSyncData;
                } else {
                    UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                    JSONObject tmplChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                            .getJSONObject(String.valueOf(charInstId));
                if (tmplChar == null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "没有这个干员: " + charInstId);
                    return bad;
                }
                    JSONObject tmplMap = tmplChar.getJSONObject("tmpl");
                    if (templateId == null || templateId.isEmpty()) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "templateId 不能为空");
                        return bad;
                    }
                    // 只能切到已解锁的模板：模板 patch 是通关对应关卡时由 AmiyaTemplate 建出来的
                    if (tmplMap == null || !tmplMap.containsKey(templateId)) {
                        JSONObject bad = new JSONObject(true);
                        bad.put("result", 1);
                        bad.put("error", "该模板尚未解锁: " + templateId);
                        return bad;
                    }
                    if (!templateId.equals(tmplChar.getString("currentTmpl"))) {
                        tmplChar.put("currentTmpl", templateId);
                    }
                    userDao.setUserData(uid, UserSyncData);
                    JSONObject result = new JSONObject(true);
                    JSONObject modified = new JSONObject(true);
                    JSONObject playerDataDelta = new JSONObject(true);
                    JSONObject troop = new JSONObject(true);
                    JSONObject chars = new JSONObject(true);
                    // 官方只回 currentTmpl，tmpl / equip / skin / skills 一律不动（2026-10-27 实测）
                    JSONObject tmplDelta = new JSONObject(true);
                    tmplDelta.put("currentTmpl", templateId);
                    chars.put(String.valueOf(charInstId), tmplDelta);
                    troop.put("chars", chars);
                    modified.put("troop", troop);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    return result;
                }
            }
        }
    }

    // ═════════════════ 异格任务 / 皮肤特效状态 / 技能特训装置 ═════════════════

    /**
     * 异格任务条件校验：{@code char_meta_table.spCharMissions[charId][missionId].condType}。
     *
     * <p>国服 2.8.01 表里 20 个干员 40 条任务全部是 {@code EVOLVE_PHASE}，
     * {@code param = [最少精英阶段, 最少等级]}（例：char_263_skadi 的 _1 → [1,80] = 精一满级；
     * char_1011_lava2 的 _1 → [2,1] = 精二）。
     *
     * @return 未达成时的错误文案；null = 已达成
     */
    private static String spCharMissionCondError(JSONObject def, JSONObject tchar) {
        if (def == null || tchar == null) {
            return "任务或干员数据缺失";
        }
        String condType = def.getString("condType");
        if (condType == null || "NONE".equals(condType) || !"EVOLVE_PHASE".equals(condType)) {
            return null;    // 目前表里只有 EVOLVE_PHASE；其它条件类型不阻塞领取
        }
        JSONArray param = def.getJSONArray("param");
        if (param == null || param.size() < 2) {
            return null;
        }
        int needPhase = param.getIntValue(0);
        int needLevel = param.getIntValue(1);
        int phase = Math.max(0, tchar.getIntValue("evolvePhase"));
        int level = Math.max(0, tchar.getIntValue("level"));
        if (phase < needPhase || level < needLevel) {
            return "条件未达成：需要精" + needPhase + " Lv." + needLevel + "，当前精" + phase + " Lv." + level;
        }
        return null;
    }

    /**
     * 登录自愈重算异格任务状态 0(UNCOMPLETE) → 1(FULLFILLED)。
     *
     * <p>客户端 {@code Torappu.PlayerTroop} 的 {@code charMission} 是
     * {@code Dictionary<charId, Dictionary<missionId, CharMissionState>>}，
     * {@code CharMissionState} 枚举为 0=UNCOMPLETE / 1=FULLFILLED / 2=COMPLETE。
     * 条件达成后置 1，客户端才会出现「领取」按钮；领取（getSpCharMissionReward）后置 2。
     *
     * @return 点亮的任务数
     */
    public static int syncSpCharMissionStates(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject allMissions = ArknightsApplication.charMetaTable == null ? null
                : ArknightsApplication.charMetaTable.getJSONObject("spCharMissions");
        JSONObject troop = userData.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (allMissions == null || chars == null) {
            return 0;
        }
        JSONObject charMission = troop.getJSONObject("charMission");
        if (charMission == null) {
            charMission = new JSONObject(true);
            troop.put("charMission", charMission);
        }
        int fixed = 0;
        for (String charId : allMissions.keySet()) {
            JSONObject missions = allMissions.getJSONObject(charId);
            if (missions == null || missions.isEmpty()) {
                continue;
            }
            JSONObject owned = null;
            for (String key : chars.keySet()) {
                JSONObject c = chars.getJSONObject(key);
                if (c != null && charId.equals(c.getString("charId"))) {
                    owned = c;
                    break;
                }
            }
            if (owned == null) {
                continue;   // 没这名干员：不建节点（官方存档也只给已拥有的异格干员建）
            }
            JSONObject done = charMission.getJSONObject(charId);
            if (done == null) {
                done = new JSONObject(true);
                charMission.put(charId, done);
            }
            for (String missionId : missions.keySet()) {
                if (done.getIntValue(missionId) != 0) {
                    continue;   // 1=已点亮待领取 / 2=已领取
                }
                if (spCharMissionCondError(missions.getJSONObject(missionId), owned) == null) {
                    done.put(missionId, 1);
                    fixed++;
                }
            }
        }
        return fixed;
    }

    @PostMapping(
            value = {"/getSpCharMissionReward"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject getSpCharMissionReward(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/getSpCharMissionReward");
        // 客户端请求契约（IL2CPP dump Torappu.GetSpCharMissionRewardRequest）：{charId, missionId}
        String charId = JsonBody == null ? null : JsonBody.getString("charId");
        String missionId = JsonBody == null ? null : JsonBody.getString("missionId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
            Account account = (Account) Accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }
            JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
            if (charId == null || missionId == null) {
                return upgradeError("charId / missionId 不能为空");
            }
            JSONObject allMissions = ArknightsApplication.charMetaTable == null ? null
                    : ArknightsApplication.charMetaTable.getJSONObject("spCharMissions");
            JSONObject byChar = allMissions == null ? null : allMissions.getJSONObject(charId);
            JSONObject def = byChar == null ? null : byChar.getJSONObject(missionId);
            if (def == null) {
                return upgradeError("异格任务不存在: " + charId + "/" + missionId);
            }
            JSONObject troop = UserSyncData.getJSONObject("troop");
            JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
            JSONObject tchar = null;
            if (chars != null) {
                for (String key : chars.keySet()) {
                    JSONObject c = chars.getJSONObject(key);
                    if (c != null && charId.equals(c.getString("charId"))) {
                        tchar = c;
                        break;
                    }
                }
            }
            if (tchar == null) {
                return upgradeError("未拥有该干员: " + charId);
            }
            JSONObject charMission = troop.getJSONObject("charMission");
            if (charMission == null) {
                charMission = new JSONObject(true);
                troop.put("charMission", charMission);
            }
            JSONObject done = charMission.getJSONObject(charId);
            if (done == null) {
                done = new JSONObject(true);
                charMission.put(charId, done);
            }
            if (done.getIntValue(missionId) == 2) {
                // 已领取：幂等返回空奖励（并发重试不会重复发）
                JSONObject ok = new JSONObject(true);
                ok.put("result", 0);
                ok.put("items", new JSONArray());
                JSONObject emptyDelta = new JSONObject(true);
                emptyDelta.put("modified", new JSONObject(true));
                emptyDelta.put("deleted", new JSONObject(true));
                ok.put("playerDataDelta", emptyDelta);
                ArknightsApplication.LOGGER.info("[getSpCharMissionReward] uid={} {}/{} 已领取，幂等返回",
                        account.getUid(), charId, missionId);
                return ok;
            }
            String condErr = spCharMissionCondError(def, tchar);
            if (condErr != null) {
                return upgradeError(condErr);
            }
            java.util.Map<String, String> before = ArknightsApplication.snapshotNodes(UserSyncData,
                    "inventory", "consumable", "status", "troop", "skin", "dexNav");
            JSONArray items = ArknightsApplication.grantRewardList(UserSyncData, account.getUid(),
                    def.getJSONArray("rewards"));
            done.put(missionId, 2);
            JSONObject modified = ArknightsApplication.diffNodes(UserSyncData, before,
                    "inventory", "consumable", "status", "troop", "skin", "dexNav");
            JSONObject troopDelta = modified.getJSONObject("troop");
            if (troopDelta == null) {
                troopDelta = new JSONObject(true);
                modified.put("troop", troopDelta);
            }
            JSONObject charMissionDelta = new JSONObject(true);
            JSONObject oneChar = new JSONObject(true);
            oneChar.put(missionId, 2);
            charMissionDelta.put(charId, oneChar);
            troopDelta.put("charMission", charMissionDelta);
            JSONArray pmSp = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(account.getUid(), UserSyncData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            mergePushMessages(result, pmSp);
            ArknightsApplication.LOGGER.info("[getSpCharMissionReward] uid={} {}/{} 领取异格任务奖励 {} 项",
                    account.getUid(), charId, missionId, items.size());
            return result;
        }
    }

    @PostMapping(
            value = {"/changeSkinSpState"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeSkinSpState(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/changeSkinSpState");
        // 客户端请求契约（IL2CPP dump Torappu.ChangeCharSkinSpStateRequest）：{skinId, isSpecial}
        String skinId = JsonBody == null ? null : JsonBody.getString("skinId");
        boolean isSpecial = JsonBody != null && JsonBody.getBooleanValue("isSpecial");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
            Account account = (Account) Accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }
            JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
            if (skinId == null || skinId.isEmpty()) {
                return upgradeError("skinId 不能为空");
            }
            java.util.Map<String, String> before = ArknightsApplication.snapshotNodes(UserSyncData,
                    "skin", "status");
            JSONObject skin = UserSyncData.getJSONObject("skin");
            if (skin == null) {
                skin = new JSONObject(true);
                UserSyncData.put("skin", skin);
            }
            // 官方 PlayerSkins.skinSp 是 ListDict<String, Boolean>：{skinId: 是否特效态}
            JSONObject skinSp = skin.getJSONObject("skinSp");
            if (skinSp == null) {
                skinSp = new JSONObject(true);
                skin.put("skinSp", skinSp);
            }
            skinSp.put(skinId, isSpecial);
            // 官方 PlayerStatus 有 secretarySkinId / secretarySkinSp：正在展示的助理皮肤特效要同步
            JSONObject status = UserSyncData.getJSONObject("status");
            if (status != null && skinId.equals(status.getString("secretarySkinId"))) {
                status.put("secretarySkinSp", isSpecial);
            }
            userDao.setUserData(account.getUid(), UserSyncData);
            JSONObject modified = ArknightsApplication.diffNodes(UserSyncData, before, "skin", "status");
            if (modified.getJSONObject("skin") == null) {
                JSONObject skinDelta = new JSONObject(true);
                JSONObject spDelta = new JSONObject(true);
                spDelta.put(skinId, isSpecial);
                skinDelta.put("skinSp", spDelta);
                modified.put("skin", skinDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("playerDataDelta", playerDataDelta);
            ArknightsApplication.LOGGER.info("[changeSkinSpState] uid={} skin={} isSpecial={}",
                    account.getUid(), skinId, isSpecial);
            return result;
        }
    }

    @PostMapping(
            value = {"/upgradeSpecializedSkillUseItem"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject upgradeSpecializedSkillUseItem(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/upgradeSpecializedSkillUseItem");
        // 客户端请求契约（IL2CPP dump Torappu.UpgradeSpecializedSkillUseItemRequest）：
        // {charInsId, skillIndex, itemId, itemInsId}；兼容 charInstId / instId 写法
        int charInsId = JsonBody == null ? 0
                : (JsonBody.containsKey("charInsId") ? JsonBody.getIntValue("charInsId") : JsonBody.getIntValue("charInstId"));
        int skillIndex = JsonBody == null ? 0 : JsonBody.getIntValue("skillIndex");
        String itemId = JsonBody == null ? null : JsonBody.getString("itemId");
        int itemInsId = JsonBody == null ? -1
                : (JsonBody.containsKey("itemInsId") ? JsonBody.getIntValue("itemInsId") : JsonBody.getIntValue("instId"));
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(Accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读
            Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                JSONObject bad = new JSONObject(true);
                bad.put("result", 2);
                bad.put("error", "无法查询到此账户");
                return bad;
            }
            Account account = (Account) Accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }
            JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
            JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                    .getJSONObject(String.valueOf(charInsId));
            if (tchar == null) {
                return upgradeError("没有这个干员: " + charInsId);
            }
            // 必须是技能专精特训券（VOUCHER_SKILL_SPECIALLEVELMAX_4/5/6）且星级匹配
            String voucherErr = checkTrainingVoucher(itemId, "VOUCHER_SKILL_SPECIALLEVELMAX", tchar);
            if (voucherErr != null) {
                return upgradeError(voucherErr);
            }
            // 兼容阿米娅 char_patch_table 模板：currentTmpl 生效时技能在 tmpl[currentTmpl].skills，
            // 基节点 skills 是空数组（见 AmiyaTemplate.unlock）
            JSONObject active = com.hypergryph.arknights.core.work.processArray.activeCharData(tchar);
            JSONArray skills = active == null ? null : active.getJSONArray("skills");
            if (skills == null || skillIndex < 0 || skillIndex >= skills.size()) {
                return upgradeError("技能下标越界: " + skillIndex + "（共 " + (skills == null ? 0 : skills.size()) + " 个技能）");
            }
            JSONObject skill = skills.getJSONObject(skillIndex);
            if (skill == null) {
                return upgradeError("没有这个技能: " + skillIndex);
            }
            if (skill.getIntValue("unlock") != 1) {
                return upgradeError("技能未解锁: " + skill.getString("skillId"));
            }
            if (skill.getIntValue("specializeLevel") >= 3) {
                return upgradeError("该技能已专三: " + skill.getString("skillId"));
            }
            JSONObject consumableDelta = spendConsumable(UserSyncData, itemId, itemInsId);
            if (consumableDelta == null) {
                return upgradeError("没有这件特训装置: " + itemId + " / instId=" + itemInsId);
            }
            // 特训装置：技能直升专三（specializeLevel 0..3，3 = 专三）
            skill.put("specializeLevel", 3);
            skill.put("completeUpgradeTime", -1);
            com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
            JSONObject charDelta = new JSONObject(true);
            if (tchar.getJSONObject("tmpl") != null) {
                charDelta.put("tmpl", tchar.getJSONObject("tmpl"));
            } else {
                charDelta.put("skills", skills);
            }
            JSONObject charss = new JSONObject(true);
            charss.put(String.valueOf(charInsId), charDelta);
            JSONObject troop = new JSONObject(true);
            troop.put("chars", charss);
            JSONObject modified = new JSONObject(true);
            modified.put("consumable", consumableDelta);
            modified.put("troop", troop);
            JSONArray pmSpec = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(UserSyncData, modified, null);
            userDao.setUserData(account.getUid(), UserSyncData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            mergePushMessages(result, pmSpec);
            ArknightsApplication.LOGGER.info("[upgradeSpecializedSkillUseItem] {} ({}) 技能 {} 专三，消耗 {}/{}",
                    tchar.getString("charId"), charInsId, skill.getString("skillId"), itemId, itemInsId);
            return result;
        }
    }

    private static void mergePushMessages(JSONObject result, JSONArray pm) {
        if (result == null || pm == null || pm.isEmpty()) {
            return;
        }
        JSONArray existing = result.getJSONArray("pushMessage");
        if (existing == null) {
            result.put("pushMessage", pm);
        } else {
            existing.addAll(pm);
        }
    }

}
