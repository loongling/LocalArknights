package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.core.work.processArray;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/campaignV2"})
public class campaignV2 {

    // 每周合成玉上限的初始值（只用于补老存档缺失字段，正常读 user.campaignsV2.campaignTotalFee）
    private static final int DEFAULT_WEEKLY_CAP = 1200;
    // 每局奖励 / 分档（理智返还、合成玉）现在全部来自 data/battle/campaignRewards.json
    // uid → 正在打的关卡（battleFinish 只有 data，靠它找 stageId）
    private static final Map<Long, String> LAST_BATTLE = new ConcurrentHashMap<>();
    private static volatile JSONObject CAMPAIGN_TABLE = null;


    private static JSONObject emptyDelta() {
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        return delta;
    }

    private static JSONObject stateOf(JSONObject userData) {
        return userData.getJSONObject("campaignsV2");
    }


    /** 当前开放的剿灭委托 id 集合（campaignsV2.open 里的字符串与数组元素） */
    static java.util.Set<String> openCampaignStages(JSONObject userData) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        JSONObject camp = stateOf(userData);
        JSONObject open = camp == null ? null : camp.getJSONObject("open");
        if (open == null) {
            return out;
        }
        for (String key : open.keySet()) {
            Object value = open.get(key);
            if (value instanceof String text) {
                if (!text.isEmpty()) {
                    out.add(text);
                }
            } else if (value instanceof JSONArray array) {
                for (int i = 0; i < array.size(); i++) {
                    String item = array.getString(i);
                    if (item != null && !item.isEmpty()) {
                        out.add(item);
                    }
                }
            }
        }
        return out;
    }

    /**
     * 单图最高歼灭数：只统计「当前开放 + 常规规模」的委托，取各图 {@code maxKills} 的最大值。
     * 不跨图累加（额外任务要求的是单次作战歼灭数）。
     */
    static int maxSingleStageKills(JSONObject userData) {
        JSONObject camp = stateOf(userData);
        JSONObject instances = camp == null ? null : camp.getJSONObject("instances");
        if (instances == null) {
            return 0;
        }
        java.util.Set<String> open = openCampaignStages(userData);
        JSONObject campaignsNode = campaignTable().getJSONObject("campaigns");
        int best = 0;
        for (String stageId : instances.keySet()) {
            if (!open.isEmpty() && !open.contains(stageId)) {
                continue;
            }
            JSONObject cfg = campaignsNode == null ? null : campaignsNode.getJSONObject(stageId);
            if (cfg != null && cfg.getBooleanValue("isSmallScale")) {
                continue;      // 小规模委托不计入额外任务
            }
            JSONObject one = instances.getJSONObject(stageId);
            if (one == null) {
                continue;
            }
            best = Math.max(best, one.getIntValue("maxKills"));
        }
        return best;
    }

    /**
     * 额外任务专用的「单次作战最高歼灭数」：**不按当前 open 过滤**。
     *
     * <p>用 {@link #maxSingleStageKills}（带 open 过滤）会导致轮换切图后，
     * 已经达标过的玩家丢失一次性里程碑资格。
     */
    static int maxKillsAllStages(JSONObject userData) {
        JSONObject camp = stateOf(userData);
        JSONObject instances = camp == null ? null : camp.getJSONObject("instances");
        if (instances == null) {
            return 0;
        }
        JSONObject campaignsNode = campaignTable() == null ? null
                : campaignTable().getJSONObject("campaigns");
        int best = 0;
        for (String stageId : instances.keySet()) {
            JSONObject cfg = campaignsNode == null ? null : campaignsNode.getJSONObject(stageId);
            if (cfg != null && cfg.getBooleanValue("isSmallScale")) {
                continue;                       // 小规模委托不计入额外任务
            }
            JSONObject one = instances.getJSONObject(stageId);
            if (one == null || one.getIntValue("maxKills") <= best) {
                continue;
            }
            best = one.getIntValue("maxKills");
        }
        return best;
    }

    /**
     * 剿灭额外任务状态推进：单图歼灭数达标时把 {@code 0(未达成)} 推进为 {@code 1(可领取)}。
     * 已领取（2）不回退；门槛读 {@code campaign_table.campaignMissions[missionId].param[0]}。
     */
    static boolean refreshExMissions(JSONObject userData) {
        JSONObject camp = stateOf(userData);
        if (camp == null) {
            return false;
        }
        JSONObject missions = camp.getJSONObject("missions");
        if (missions == null) {
            missions = new JSONObject(true);
            camp.put("missions", missions);
        }
        JSONObject table = campaignTable();
        JSONObject cfgMissions = table == null ? null : table.getJSONObject("campaignMissions");
        int best = maxKillsAllStages(userData);
        boolean changed = false;
        for (int i = 1; i <= 4; i++) {
            String id = "exterminateActivity_" + i;
            int need = 100 * i + 100;           // 兜底 200/300/400/500
            JSONObject cfg = cfgMissions == null ? null : cfgMissions.getJSONObject(id);
            if (cfg != null) {
                JSONArray param = cfg.getJSONArray("param");
                if (param != null && !param.isEmpty()) {
                    need = param.getIntValue(0);
                }
            }
            int cur = missions.getIntValue(id);
            if (cur == 0 && best >= need) {
                missions.put(id, 1);
                changed = true;
                ArknightsApplication.LOGGER.info("[campaignV2] 额外任务 {} 达成（单次最高 {} >= {}）→ 可领取",
                        id, best, need);
            }
        }
        return changed;
    }


    /** 额外任务的门槛（常规规模 = param[0]） */
    static int exMissionRequirement(JSONObject missionDef) {
        JSONArray param = missionDef == null ? null : missionDef.getJSONArray("param");
        return param == null || param.isEmpty() ? 0 : Math.max(0, param.getIntValue(0));
    }

    private static JSONObject instanceOf(JSONObject userData, String stageId) {
        JSONObject camp = stateOf(userData);
        if (camp == null) {
            camp = new JSONObject(true);
            userData.put("campaignsV2", camp);
        }
        JSONObject inst = camp.getJSONObject("instances");
        if (inst == null) {
            inst = new JSONObject(true);
            camp.put("instances", inst);
        }
        JSONObject one = inst.getJSONObject(stageId);
        if (one == null) {
            one = new JSONObject(true);
            one.put("maxKills", 0);
            JSONArray rs = new JSONArray();
            for (int i = 0; i < 8; i++) {
                rs.add(0);
            }
            one.put("rewardStatus", rs);
            inst.put(stageId, one);
        }
        return one;
    }

    private static boolean stageUnlocked(JSONObject userData, String stageId) {
        JSONObject dungeon = userData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        return stages != null && stages.containsKey(stageId);
    }

    private static int apCostOf(String stageId) {
        try {
            JSONObject st = ArknightsApplication.stageTable.getJSONObject(stageId);
            if (st != null && st.getIntValue("apCost") > 0) {
                return st.getIntValue("apCost");
            }
        } catch (Exception ignored) {
        }
        return 20;
    }

    private static JSONArray grantItems(JSONArray rewards, JSONObject userData, JSONObject modified) {
        JSONObject statusBefore = userData.getJSONObject("status") == null ? new JSONObject(true)
                : com.alibaba.fastjson.JSON.parseObject(userData.getJSONObject("status").toJSONString());
        JSONObject invBefore = userData.getJSONObject("inventory") == null ? new JSONObject(true)
                : com.alibaba.fastjson.JSON.parseObject(userData.getJSONObject("inventory").toJSONString());
        JSONArray granted = new JSONArray();
        for (int i = 0; i < rewards.size(); i++) {
            JSONObject it = rewards.getJSONObject(i);
            JSONObject grant = new JSONObject(true);
            grant.put("id", it.getString("id"));
            grant.put("type", it.getString("type"));
            grant.put("count", it.getIntValue("count"));
            processArray.handleUserDataChange(grant, userData, 0L, -1, null);
            granted.add(grant);
        }
        JSONObject statusNow = userData.getJSONObject("status");
        if (statusNow != null && !statusNow.toJSONString().equals(statusBefore.toJSONString())) {
            modified.put("status", statusNow);
        }
        JSONObject invNow = userData.getJSONObject("inventory");
        if (invNow != null && !invNow.toJSONString().equals(invBefore.toJSONString())) {
            modified.put("inventory", invNow);
        }
        return granted;
    }

    private static JSONObject decryptBattleData(String hex, String status) {
        try {
            String LOG_TOKEN_KEY = "pM6Umv*^hVQuB6t&";
            String md5 = org.springframework.util.DigestUtils
                    .md5DigestAsHex((LOG_TOKEN_KEY + status).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] key = hexToBytes(md5);
            byte[] iv = hexToBytes(hex.substring(hex.length() - 32));
            byte[] body = hexToBytes(hex.substring(0, hex.length() - 32));
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(key, "AES"),
                    new javax.crypto.spec.IvParameterSpec(iv));
            byte[] dec = cipher.doFinal(body);
            int last = -1;
            for (int i = dec.length - 1; i >= 0; i--) {
                if (dec[i] == '}') {
                    last = i;
                    break;
                }
            }
            if (last < 0) {
                return null;
            }
            return JSONObject.parseObject(new String(dec, 0, last + 1, java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[campaignV2] 解密对战数据失败: {}", e.toString());
            return null;
        }
    }

    private static byte[] hexToBytes(String hex) {
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** campaign_table.json 缓存（破关档位 breakLadders 用） */
    private static JSONObject campaignTable() {
        if (CAMPAIGN_TABLE != null) {
            return CAMPAIGN_TABLE;
        }
        synchronized (campaignV2.class) {
            if (CAMPAIGN_TABLE != null) {
                return CAMPAIGN_TABLE;
            }
            JSONObject t = new JSONObject(true);
            try {
                String path = System.getProperty("user.dir") + "/data/excel/campaign_table.json";
                t = JSONObject.parseObject(new String(
                        java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                        java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[campaignV2] 读取 campaign_table.json 失败: {}", e.toString());
            }
            CAMPAIGN_TABLE = t;
            return t;
        }
    }

    /** 每局剿灭奖励配置缓存（data/battle/campaignRewards.json） */
    private static volatile JSONObject REWARDS_CACHE = null;

    private static JSONObject rewardsTable() {
        if (REWARDS_CACHE != null) {
            return REWARDS_CACHE;
        }
        synchronized (campaignV2.class) {
            if (REWARDS_CACHE != null) {
                return REWARDS_CACHE;
            }
            JSONObject t = new JSONObject(true);
            try {
                String path = System.getProperty("user.dir") + "/data/battle/campaignRewards.json";
                JSONObject raw = JSONObject.parseObject(new String(
                        java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                        java.nio.charset.StandardCharsets.UTF_8));
                JSONObject ct = raw == null ? null : raw.getJSONObject("CampaignReward");
                if (ct != null) {
                    t = ct;
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[campaignV2] 读取 campaignRewards.json 失败: {}", e.toString());
            }
            REWARDS_CACHE = t;
            return t;
        }
    }

    /**
     * 取某关的奖励配置，优先级由低到高：
     *   default（每局固定奖励、合成玉道具）
     *   → rotateTemplate（只有 camp_r_* 轮换关才套用）
     *   → <stageId>（该关专属，永久开放的 camp_01/02/03 走这里）
     * 这样永久开放的关卡永远只吃自己那份标准，不会被轮换模板覆盖。
     */
    private static JSONObject rewardConfig(String stageId) {
        JSONObject t = rewardsTable();
        JSONObject merged = new JSONObject(true);
        JSONObject def = t.getJSONObject("default");
        if (def != null) {
            merged.putAll(def);
        }
        if (stageId != null && stageId.startsWith("camp_r_")) {
            JSONObject rotate = t.getJSONObject("rotateTemplate");
            if (rotate != null) {
                merged.putAll(rotate);
            }
        }
        if (stageId != null) {
            JSONObject own = t.getJSONObject(stageId);
            if (own != null) {
                merged.putAll(own);
            }
        }
        return merged;
    }

    /** 时间窗表里选当前条目：命中窗口优先，其次最近已开启，最后取最早一条 */
    private static JSONObject pickActiveWindow(JSONArray times, long now) {
        if (times == null || times.isEmpty()) {
            return null;
        }
        JSONObject latestStarted = null;
        JSONObject earliest = null;
        for (int i = 0; i < times.size(); i++) {
            JSONObject e = times.getJSONObject(i);
            if (e == null) {
                continue;
            }
            long s = e.getLongValue("startTs");
            long t = e.getLongValue("endTs");
            if (s <= now && now <= t) {
                return e;
            }
            if (s <= now && (latestStarted == null || s > latestStarted.getLongValue("startTs"))) {
                latestStarted = e;
            }
            if (earliest == null || s < earliest.getLongValue("startTs")) {
                earliest = e;
            }
        }
        return latestStarted != null ? latestStarted : earliest;
    }

    /** 按 groupId 在时间窗表里查条目 */
    private static JSONObject findWindow(JSONArray times, String groupId) {
        if (times == null || groupId == null || groupId.isEmpty()) {
            return null;
        }
        for (int i = 0; i < times.size(); i++) {
            JSONObject e = times.getJSONObject(i);
            if (e != null && groupId.equals(e.getString("groupId"))) {
                return e;
            }
        }
        return null;
    }

    private static boolean windowActive(JSONObject e, long now) {
        return e != null && e.getLongValue("startTs") <= now && now <= e.getLongValue("endTs");
    }

    /** 值不同才写入，返回是否变更 */
    private static boolean putIfDiff(JSONObject target, String key, String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        if (value.equals(target.getString(key))) {
            return false;
        }
        target.put(key, value);
        return true;
    }

    private static void addStageIds(java.util.Set<String> out, JSONArray arr) {
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            if (s != null && !s.isEmpty()) {
                out.add(s);
            }
        }
    }

    /**
     * 剿灭轮换/训练场/周常同步（登录自愈链每次 syncData 都会跑）。
     *
     * <p>关键点：
     * <ol>
     *   <li>统一用 {@link ArknightsApplication#getTimestamp()}，便于测试与时间基准切换</li>
     *   <li>按 {@code campaign_table.json} 的时间窗自动校准 {@code open.rotate/rGroup/tGroup/tAllOpen}，
     *       配置里的期次一旦过期就换成当前生效期次（例如 group_tr_75 → group_tr_77）</li>
     *   <li>保证 {@code open.training} 与当前 {@code tGroup} 的 stages 严格一致</li>
     *   <li>按 campaign 全量表补齐 {@code instances}（缺 camp_r_34 时客户端进剿灭会卡死）</li>
     *   <li>兜底 {@code campaignTotalFee/campaignCurrentFee/sweepMaxKills/missions}</li>
     * </ol>
     */
    public static boolean syncRotationAndWeekly(JSONObject userData) {
        boolean changed = false;
        JSONObject camp = stateOf(userData);
        if (camp == null) {
            camp = new JSONObject(true);
            userData.put("campaignsV2", camp);
            changed = true;
        }
        JSONObject open = camp.getJSONObject("open");
        if (open == null) {
            open = new JSONObject(true);
            camp.put("open", open);
            changed = true;
        }

        JSONObject cfg = ArknightsApplication.serverConfig == null ? null
                : ArknightsApplication.serverConfig.getJSONObject("campaign");
        long now = ArknightsApplication.getTimestamp();
        JSONObject table = campaignTable();
        JSONArray rotateTimes = table == null ? null : table.getJSONArray("campaignRotateStageOpenTimes");
        JSONArray trTimes = table == null ? null : table.getJSONArray("campaignTrainingStageOpenTimes");
        JSONArray allTimes = table == null ? null : table.getJSONArray("campaignTrainingAllOpenTimes");

        // ① 永久关卡（配置优先）
        if (cfg != null) {
            JSONArray perm = cfg.getJSONArray("permanent");
            if (perm != null) {
                JSONArray cur = open.getJSONArray("permanent");
                if (cur == null || !cur.toJSONString().equals(perm.toJSONString())) {
                    open.put("permanent", perm);
                    changed = true;
                }
            }
        }

        // ② 轮换图：配置期次仍有效就保留，否则按时间表校准
        JSONObject actRotate = pickActiveWindow(rotateTimes, now);
        String wantRotate = cfg == null ? null : cfg.getString("rotate");
        String wantRGroup = cfg == null ? null : cfg.getString("rGroup");
        if (actRotate != null && !windowActive(findWindow(rotateTimes, wantRGroup), now)) {
            ArknightsApplication.LOGGER.info("[campaignV2] open.rotate 按时间表同步为 {}（{}，原 {}/{}）",
                    actRotate.getString("stageId"), actRotate.getString("groupId"),
                    wantRotate, wantRGroup);
            wantRotate = actRotate.getString("stageId");
            wantRGroup = actRotate.getString("groupId");
        }
        changed |= putIfDiff(open, "rotate", wantRotate);
        changed |= putIfDiff(open, "rGroup", wantRGroup);

        // ③ 训练场：tGroup 与 open.training 必须严格一致
        JSONObject actTraining = pickActiveWindow(trTimes, now);
        String wantTGroup = cfg == null ? null : cfg.getString("tGroup");
        JSONObject useTraining;
        if (actTraining != null) {
            JSONObject cfgWin = findWindow(trTimes, wantTGroup);
            useTraining = windowActive(cfgWin, now) ? cfgWin : actTraining;
        } else {
            useTraining = findWindow(trTimes, wantTGroup);
        }
        if (useTraining != null) {
            String gid = useTraining.getString("groupId");
            if (gid != null && !gid.isEmpty() && !gid.equals(open.getString("tGroup"))) {
                ArknightsApplication.LOGGER.info("[campaignV2] open.tGroup 同步为 {}（原 {}）",
                        gid, open.getString("tGroup"));
                open.put("tGroup", gid);
                changed = true;
            }
            JSONArray stages = useTraining.getJSONArray("stages");
            if (stages != null && !stages.toJSONString().equals(
                    open.getJSONArray("training") == null ? "" : open.getJSONArray("training").toJSONString())) {
                open.put("training", stages);
                changed = true;
            }
        }

        // ④ 全开期次：没有生效窗口时必须写成 **null**（官服 2026-12-13 实测 open.tAllOpen=null），
        //    原来 putIfDiff 拒绝 null/空串，导致永远保持一个已过期的 group 名（audit-a FAIL2）
        JSONObject actAll = pickActiveWindow(allTimes, now);
        boolean allOpenActive = actAll != null && windowActive(actAll, now);
        String wantAll = cfg == null ? null : cfg.getString("tAllOpen");
        if (allOpenActive && !windowActive(findWindow(allTimes, wantAll), now)) {
            wantAll = actAll.getString("groupId");
        }
        if (allOpenActive) {
            changed |= putIfDiff(open, "tAllOpen", wantAll);
        } else if (open.get("tAllOpen") != null) {
            open.put("tAllOpen", null);
            changed = true;
            ArknightsApplication.LOGGER.info("[campaignV2] open.tAllOpen 无生效期次 → 置 null（原 {}）",
                    open.get("tAllOpen"));
        }
        // 全开期：训练场 open.training 要展开成全量（官服 11-16 实测 33 项），不再是单期的 11 项
        if (allOpenActive && table != null) {
            JSONObject campaigns = table.getJSONObject("campaigns");
            if (campaigns != null) {
                java.util.List<String> all = new java.util.ArrayList<>();
                for (String sid : campaigns.keySet()) {
                    JSONObject c = campaigns.getJSONObject(sid);
                    if (c != null && c.getBooleanValue("isSmallScale")) {
                        continue;                       // 小规模委托不进训练场
                    }
                    if (sid.startsWith("camp_r_")) {
                        all.add(sid);
                    }
                }
                java.util.Collections.sort(all);
                JSONArray full = new JSONArray();
                full.addAll(all);
                JSONArray cur = open.getJSONArray("training");
                if (cur == null || !cur.toJSONString().equals(full.toJSONString())) {
                    open.put("training", full);
                    changed = true;
                    ArknightsApplication.LOGGER.info("[campaignV2] 全开期：open.training 展开为 {} 项", full.size());
                }
            }
        }

        // ⑤ instances 补齐（全量表 + 当前 open 下所有 stageId）
        JSONObject instances = camp.getJSONObject("instances");
        if (instances == null) {
            instances = new JSONObject(true);
            camp.put("instances", instances);
            changed = true;
        }
        java.util.LinkedHashSet<String> need = new java.util.LinkedHashSet<>();
        if (table != null) {
            JSONObject campaigns = table.getJSONObject("campaigns");
            if (campaigns != null) {
                need.addAll(campaigns.keySet());
            }
        }
        addStageIds(need, open.getJSONArray("permanent"));
        addStageIds(need, open.getJSONArray("training"));
        addStageIds(need, open.getJSONArray("campaignZoneMapData") == null ? null : null);
        if (wantRotate != null && !wantRotate.isEmpty()) {
            need.add(wantRotate);
        }
        java.util.List<String> added = new java.util.ArrayList<>();
        for (String id : need) {
            if (instances.containsKey(id)) {
                continue;
            }
            JSONObject one = new JSONObject(true);
            one.put("maxKills", 0);
            JSONArray rw = new JSONArray();
            for (int i = 0; i < 8; i++) {
                rw.add(0);
            }
            one.put("rewardStatus", rw);
            instances.put(id, one);
            added.add(id);
        }
        if (!added.isEmpty()) {
            ArknightsApplication.LOGGER.info("[campaignV2] 补齐缺失 instances 条目: {}", added);
            changed = true;
        }

        // ⑥ 兜底字段
        if (!camp.containsKey("campaignTotalFee")) {
            camp.put("campaignTotalFee", 1200);
            changed = true;
        }
        if (!camp.containsKey("campaignCurrentFee")) {
            camp.put("campaignCurrentFee", 0);
            changed = true;
        }
        if (!camp.containsKey("sweepMaxKills")) {
            camp.put("sweepMaxKills", new JSONObject(true));
            changed = true;
        }
        JSONObject missions = camp.getJSONObject("missions");
        if (missions == null) {
            missions = new JSONObject(true);
            camp.put("missions", missions);
            changed = true;
        }
        for (int i = 1; i <= 4; i++) {
            String key = "exterminateActivity_" + i;
            if (!missions.containsKey(key)) {
                missions.put(key, 0);
                changed = true;
            }
        }

        // ⑦ 每周刷新（只清本周进度，不动上限）
        //    对齐 Asia/Shanghai 每周一 04:00。原实现是「上次刷新时刻 + 7*86400」的滑动窗口，
        //    会随玩家首次登录时刻漂移；官服是周一 04:00 全服统一重置。复用 retro.weekStartTs 的周一 04:00 口径。
        long weekStart = com.hypergryph.arknights.game.retro.weekStartTs(now);
        long last = camp.getLongValue("lastRefreshTs");
        if (last <= 0) {
            camp.put("lastRefreshTs", weekStart);
            changed = true;
        } else {
            long lastWeekStart = com.hypergryph.arknights.game.retro.weekStartTs(last);
            if (weekStart > lastWeekStart) {
                long skippedWeeks = Math.max(1L, (weekStart - lastWeekStart) / (7L * 86400L));
                camp.put("campaignCurrentFee", 0);
                camp.put("lastRefreshTs", weekStart);
                ArknightsApplication.LOGGER.info("[campaignV2] 剿灭周刷新（周一 04:00）：本周合成玉进度归零（跳过 {} 周），上限保持 {}",
                        skippedWeeks, camp.getIntValue("campaignTotalFee"));
                changed = true;
            }
        }

        // ⑧ 额外任务 0 → 1 点亮（登录自愈也刷新）
        changed |= refreshExMissions(userData);
        return changed;
    }

    /**
     * 结算用的歼灭数：扫荡（sweep）没有实战数据，取「上报值」与「历史最高」的较大者，
     * 避免代理扫荡永远按 0 击杀只拿最低档。
     */
    static int effectiveSweepKills(int reportedKills, int maxKills, boolean sweep) {
        int reported = Math.max(0, reportedKills);
        int best = Math.max(0, maxKills);
        return sweep ? Math.max(reported, best) : reported;
    }

    private static JSONObject settle(JSONObject userData, String stageId, int kills, boolean sweep) {
        // 任务快照：结算末尾统一重算并比对，决定是否下发任务增量
        String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
        syncRotationAndWeekly(userData);
        JSONObject camp = stateOf(userData);
        if (camp == null) {
            camp = new JSONObject(true);
            userData.put("campaignsV2", camp);
        }
        int before = camp.getIntValue("campaignCurrentFee");
        JSONObject cfg = rewardConfig(stageId);
        // 周上限只存在存档里（campaignsV2.campaignTotalFee），
        // 只有老存档缺这个字段时才补一个初始值（官服初始 1200）。
        int total = camp.getIntValue("campaignTotalFee");
        if (total <= 0) {
            total = DEFAULT_WEEKLY_CAP;
            camp.put("campaignTotalFee", total);
        }
        JSONObject inst = instanceOf(userData, stageId);
        // 扫荡没有实际战斗数据（kills=0），必须按历史最高歼灭数结算，
        // 否则奖励档位恒定最低档、EnemyKillInAnyStage 也 +0
        int effKills = effectiveSweepKills(kills, inst.getIntValue("maxKills"), sweep);
        if (effKills > inst.getIntValue("maxKills")) {
            inst.put("maxKills", effKills);
        }
        kills = effKills;
        // 额外任务点亮必须放在 maxKills 落库之后，否则「刚好达标的那一局」不会即时点亮
        // （audit-b F1：原来在函数开头调用，响应里 maxKills 已更新但 missions 仍是 0）
        refreshExMissions(userData);

        // 每局奖励表来自 data/battle/campaignRewards.json：
        //   tiers             歼灭数档位门槛（全局）
        //   apReturnByCost    按关卡 apCost 查理智返还表（所有剿灭通用）
        //   <stageId>.shards  该关每档合成玉；没配就是 0（只退理智）
        JSONArray tierCfg = cfg.getJSONArray("tiers");
        if (tierCfg == null) {
            tierCfg = rewardsTable().getJSONArray("tiers");
        }
        int tier = 0;
        if (tierCfg != null) {
            for (int i = 0; i < tierCfg.size(); i++) {
                if (kills >= tierCfg.getIntValue(i)) {
                    tier = i;
                }
            }
        }
        int apReturn = 0;
        JSONObject apByCost = rewardsTable().getJSONObject("apReturnByCost");
        if (apByCost != null) {
            JSONArray apArr = apByCost.getJSONArray(String.valueOf(apCostOf(stageId)));
            if (apArr != null && tier < apArr.size()) {
                apReturn = apArr.getIntValue(tier);
            }
        }
        int tierShards = 0;
        JSONArray shardArr = cfg.getJSONArray("shards");
        if (shardArr != null && tier < shardArr.size()) {
            tierShards = shardArr.getIntValue(tier);
        }
        int shardCount = Math.min(tierShards, Math.max(0, total - before));
        int after = before + shardCount;
        camp.put("campaignCurrentFee", after);

        JSONObject modified = new JSONObject(true);
        JSONArray rewards = new JSONArray();
        JSONArray rewardCfg = cfg.getJSONArray("rewards");
        if (rewardCfg != null) {
            for (int i = 0; i < rewardCfg.size(); i++) {
                JSONObject r = rewardCfg.getJSONObject(i);
                JSONObject one = new JSONObject(true);
                one.put("id", r.getString("id"));
                one.put("type", r.getString("type"));
                one.put("count", r.getIntValue("count"));
                rewards.add(one);
            }
        }
        grantItems(rewards, userData, modified);

        JSONArray diamond = new JSONArray();
        if (shardCount > 0) {
            JSONObject shardCfg = cfg.getJSONObject("shardItem");
            JSONObject shard = new JSONObject(true);
            shard.put("id", shardCfg == null ? "4003" : shardCfg.getString("id"));
            shard.put("type", shardCfg == null ? "DIAMOND_SHD" : shardCfg.getString("type"));
            shard.put("count", shardCount);
            diamond.add(shard);
            grantItems(diamond, userData, modified);
        }
        // 理智返还
        if (apReturn > 0) {
            JSONObject statusNode = userData.getJSONObject("status");
            int maxAp = statusNode.getIntValue("maxAp");
            int curAp = statusNode.getIntValue("ap");
            int newAp = maxAp > 0 ? Math.min(maxAp, curAp + apReturn) : curAp + apReturn;
            statusNode.put("ap", newAp);
            JSONObject statusDelta = new JSONObject(true);
            statusDelta.put("ap", newAp);
            statusDelta.put("lastApAddTime", statusNode.getLongValue("lastApAddTime"));
            modified.put("status", statusDelta);
        }

        modified.put("campaignsV2", camp);

        // 官服存档里剿灭关通关后是：{"completeTimes":0,"startTimes":0,"state":2,"hasBattleReplay":1}
        // （剿灭没有三星概念，state 固定记 2；completeTimes/startTimes 不动）
        JSONObject dungeon = userData.getJSONObject("dungeon");
        if (dungeon == null) {
            dungeon = new JSONObject(true);
            userData.put("dungeon", dungeon);
        }
        JSONObject dungeonStages = dungeon.getJSONObject("stages");
        if (dungeonStages == null) {
            dungeonStages = new JSONObject(true);
            dungeon.put("stages", dungeonStages);
        }
        JSONObject entry = dungeonStages.getJSONObject(stageId);
        if (entry == null) {
            entry = new JSONObject(true);
            entry.put("stageId", stageId);
            entry.put("completeTimes", 0);
            entry.put("startTimes", 0);
            entry.put("practiceTimes", 0);
            entry.put("state", 0);
            entry.put("hasBattleReplay", 0);
            dungeonStages.put(stageId, entry);
        }
        if (entry.getIntValue("state") < 2) {
            entry.put("state", 2);
        }
        entry.put("hasBattleReplay", 1);

        // 通关剿灭后按条件解锁其它剿灭关（camp_03 ← 通关 camp_02、camp_r_* ← 通关 main_02-08）
        JSONArray unlocked = new JSONArray();
        com.hypergryph.arknights.game.quest.unlockCampaignByConditions(userData, unlocked, null);
        com.hypergryph.arknights.game.quest.unlockCampaignStages(userData, unlocked, null);

        // 每日/周任务：剿灭也算「通关任意关卡」并计入击杀
        com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "CompleteStageAnyType", 1);
        com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "EnemyKillInAnyStage", kills);
        // 新服开启活动 V3：剿灭结算后重算见习任务（单次歼灭 100 / 全部进度奖励 都看剿灭数据）
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(userData);
        if (!unlocked.isEmpty()) {
            JSONObject dungeonDelta = new JSONObject(true);
            dungeonDelta.put("campaigns", new JSONObject(true));
            JSONObject stagesDelta = new JSONObject(true);
            for (int i = 0; i < unlocked.size(); i++) {
                String id = unlocked.getString(i);
                stagesDelta.put(id, dungeonStages.getJSONObject(id));
            }
            dungeonDelta.put("stages", stagesDelta);
            modified.put("dungeon", dungeonDelta);
            ArknightsApplication.LOGGER.info("[campaignV2] 通关 {} 解锁 {} 张剿灭图: {}", stageId, unlocked.size(),
                    unlocked);
        }

        // 实时重算任务并把 mission/openServerV3 增量带给客户端
        com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
        JSONArray pmCamp = com.hypergryph.arknights.core.function.MedalHelper
                .syncAndPutDelta(userData, modified, null);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));

        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("apFailReturn", apReturn);
        result.put("rewards", rewards);
        result.put("unusualRewards", new JSONArray());
        result.put("additionalRewards", new JSONArray());
        result.put("diamondMaterialRewards", diamond);
        result.put("furnitureRewards", new JSONArray());
        result.put("currentFeeBefore", before);
        result.put("currentFeeAfter", after);
        result.put("unlockStages", unlocked);
        result.put("playerDataDelta", delta);
        if (pmCamp != null && !pmCamp.isEmpty()) {
            result.put("pushMessage", pmCamp);
        }
        ArknightsApplication.LOGGER.info("[campaignV2] {} 结算 {} kills={} 档位={} 理智返还={} 合成玉 {}->{}",
                sweep ? "扫荡" : "作战", stageId, kills, tier, apReturn, before, after);
        return result;
    }

    @PostMapping(value = {"/battleStart"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleStart(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.isEmpty()) {
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("playerDataDelta", emptyDelta());
            return err;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（并发扫荡/开战会互相踩理智、周上限与代理卡库存）
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.isEmpty()) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            Account account = accounts.get(0);
            JSONObject userData = JSONObject.parseObject(account.getUser());
            String stageId = body == null ? null : body.getString("stageId");
            ArknightsApplication.LOGGER.info("[campaignV2] battleStart uid={} stage={}", account.getUid(), stageId);
            if (stageId == null || !stageUnlocked(userData, stageId)) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            int cost = apCostOf(stageId);
            JSONObject status = userData.getJSONObject("status");
            // 先结算自然恢复（保留不足 6 分钟余数），再判断理智是否足够
            quest.settleNaturalAp(status, ArknightsApplication.getTimestamp());
            int ap = status.getIntValue("ap");
            if (ap < cost) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", "理智不足");
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            int newAp = Math.max(0, ap - cost);
            status.put("ap", newAp);

            JSONObject stages = userData.getJSONObject("dungeon").getJSONObject("stages");
            JSONObject entry = stages.getJSONObject(stageId);
            if (entry != null) {
                entry.put("startTimes", entry.getIntValue("startTimes") + 1);
            }
            LAST_BATTLE.put(account.getUid(), stageId);
            userDao.setUserData(account.getUid(), userData);

            JSONObject statusDelta = new JSONObject(true);
            statusDelta.put("ap", newAp);
            statusDelta.put("lastApAddTime", status.getLongValue("lastApAddTime"));
            JSONObject modified = new JSONObject(true);
            modified.put("status", statusDelta);
            JSONObject delta = new JSONObject(true);
            delta.put("modified", modified);
            delta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("battleId", java.util.UUID.randomUUID().toString());
            result.put("playerDataDelta", delta);
            return result;
        }
    }

    @PostMapping(value = {"/battleFinish"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.isEmpty()) {
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("playerDataDelta", emptyDelta());
            return err;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（并发扫荡/开战会互相踩理智、周上限与代理卡库存）
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.isEmpty()) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            Account account = accounts.get(0);
            JSONObject userData = JSONObject.parseObject(account.getUser());
            String stageId = LAST_BATTLE.remove(account.getUid());
            int kills = 0;
            int completeState = 0;
            String dataHex = body == null ? null : body.getString("data");
            if (dataHex != null && !dataHex.isEmpty()) {
                // 解开对战数据，拿真实 stageId / killCnt / completeState
                try {
                    JSONObject bd = decryptBattleData(dataHex,
                            userData.getJSONObject("pushFlags").getString("status"));
                    if (bd != null) {
                        if (bd.getString("stageId") != null) {
                            stageId = bd.getString("stageId");
                        }
                        kills = bd.getIntValue("killCnt");
                        completeState = bd.getIntValue("completeState");
                    }
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[campaignV2] battleFinish 解密失败: {}", e.toString());
                }
            }
            if (stageId == null && body != null) {
                stageId = body.getString("stageId");
            }
            ArknightsApplication.LOGGER.info("[campaignV2] battleFinish uid={} stage={} kills={} state={}", account.getUid(),
                    stageId, kills, completeState);
            if (stageId == null || !stageUnlocked(userData, stageId)) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            JSONObject result = settle(userData, stageId, kills, false);
            // 剿灭任务埋点：单次最高歼灭数（不累加）+ 三星期满通关
            com.hypergryph.arknights.core.function.MissionHelper.setMaxProgress(
                    userData, "BattleWithEnemyKill", stageId, kills);
            if (completeState == 3) {
                com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "CompleteCampaign", 1);
            }
            userDao.setUserData(account.getUid(), userData);
            return result;
        }
    }

    @PostMapping(value = {"/battleSweep"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleSweep(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.isEmpty()) {
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("playerDataDelta", emptyDelta());
            return err;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（并发扫荡/开战会互相踩理智、周上限与代理卡库存）
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.isEmpty()) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            Account account = accounts.get(0);
            JSONObject userData = JSONObject.parseObject(account.getUser());
            String stageId = body == null ? null : body.getString("stageId");
            String itemId = body == null ? null : body.getString("itemId");
            int instId = body == null ? -1 : body.getIntValue("instId");
            ArknightsApplication.LOGGER.info("[campaignV2] battleSweep uid={} stage={} item={} inst={}",
                    account.getUid(), stageId, itemId, instId);
            // 扫荡前先结算自然恢复，避免结算时用陈旧理智值
            quest.settleNaturalAp(userData.getJSONObject("status"), ArknightsApplication.getTimestamp());
            if (stageId == null || !stageUnlocked(userData, stageId)) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            // ── 扫荡必须消耗「剿灭代理卡」EXTERMINATION_AGENT，且过期槽位不可用 ──
            JSONObject consumable = userData.getJSONObject("consumable");
            if (consumable == null) {
                consumable = new JSONObject(true);
                userData.put("consumable", consumable);
            }
            String agentId = (itemId == null || itemId.isEmpty()) ? "EXTERMINATION_AGENT" : itemId;
            JSONObject byId = consumable.getJSONObject(agentId);
            JSONObject itemNode = null;
            String slotKey = null;
            if (byId != null) {
                if (instId >= 0) {
                    itemNode = byId.getJSONObject(String.valueOf(instId));
                    if (itemNode != null) {
                        slotKey = String.valueOf(instId);
                    }
                }
                if (itemNode == null) {
                    // 客户端没带 instId（或该槽位不存在）：退化取第一个有库存的槽位
                    for (String k : byId.keySet()) {
                        JSONObject one = byId.getJSONObject(k);
                        if (one != null && one.getIntValue("count") > 0) {
                            itemNode = one;
                            slotKey = k;
                            break;
                        }
                    }
                }
            }
            long sweepNow = ArknightsApplication.getTimestamp();
            long expireTs = itemNode == null ? 0L : itemNode.getLongValue("ts");
            boolean expired = expireTs > 0 && sweepNow >= expireTs;
            if (itemNode == null || itemNode.getIntValue("count") <= 0 || expired) {
                ArknightsApplication.LOGGER.info("[campaignV2] battleSweep 拒绝：{} 代理卡不可用（slot={} ts={} now={}）",
                        agentId, slotKey, expireTs, sweepNow);
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", expired ? "代理卡已过期" : "剿灭代理卡不足");
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            JSONObject result = settle(userData, stageId, 0, true);
            // 扣 1 张代理卡并把槽位增量下发（官服槽位形状 {ts,count}，count 归 0 时槽位仍保留）
            int left = Math.max(0, itemNode.getIntValue("count") - 1);
            itemNode.put("count", left);
            JSONObject consDelta = new JSONObject(true);
            JSONObject one = new JSONObject(true);
            JSONObject slot = new JSONObject(true);
            slot.put("ts", itemNode.getLongValue("ts"));
            slot.put("count", left);
            one.put(slotKey, slot);
            consDelta.put(agentId, one);
            ((JSONObject) result.getJSONObject("playerDataDelta").getJSONObject("modified"))
                    .put("consumable", consDelta);
            userDao.setUserData(account.getUid(), userData);
            return result;
        }
    }

    @PostMapping(value = {"/getBreakReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getBreakReward(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject body,
                                     HttpServletRequest request) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.isEmpty()) {
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("items", new JSONArray());
            err.put("playerDataDelta", emptyDelta());
            return err;
        }
        long uidForLock = accounts.get(0).getUid();
        synchronized (ArknightsApplication.userLock(uidForLock)) {
        // 锁内重读：并发请求可能已经改过 rewardStatus
        accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.isEmpty()) {
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("items", new JSONArray());
            err.put("playerDataDelta", emptyDelta());
            return err;
        }
        Account account = accounts.get(0);
        JSONObject userData = JSONObject.parseObject(account.getUser());
        String stageId = body == null ? null : body.getString("stageId");
        JSONArray indexList = body == null ? null : body.getJSONArray("indexList");
        ArknightsApplication.LOGGER.info("[campaignV2] getBreakReward uid={} stage={} index={}", account.getUid(),
                stageId, indexList);
        JSONObject inst = stageId == null ? null : instanceOf(userData, stageId);
        JSONArray rewardStatus = inst == null ? null : inst.getJSONArray("rewardStatus");
        JSONObject stageCfg = null;
        if (stageId != null) {
            JSONObject campaignsNode = campaignTable().getJSONObject("campaigns");
            if (campaignsNode != null) {
                stageCfg = campaignsNode.getJSONObject(stageId);
            }
        }
        JSONArray ladders = stageCfg == null ? null : stageCfg.getJSONArray("breakLadders");
        int maxKills = inst == null ? 0 : inst.getIntValue("maxKills");
        JSONObject modified = new JSONObject(true);
        JSONArray items = new JSONArray();
        if (indexList != null) {
            for (int i = 0; i < indexList.size(); i++) {
                int idx = indexList.getIntValue(i);
                if (rewardStatus == null || idx < 0 || idx >= rewardStatus.size()) {
                    continue;
                }
                if (rewardStatus.getIntValue(idx) == 1) {
                    continue;
                }
                if (ladders != null && idx < ladders.size()) {
                    int need = ladders.getJSONObject(idx).getIntValue("killCnt");
                    if (maxKills < need) {
                        ArknightsApplication.LOGGER.info("[campaignV2] getBreakReward 拒绝：{} 第 {} 档需要 {} 击杀，当前最高 {}",
                                stageId, idx, need, maxKills);
                        continue;
                    }
                }
                rewardStatus.set(idx, 1);
                JSONArray got = new JSONArray();
                if (ladders != null && idx < ladders.size()) {
                    JSONArray rs = ladders.getJSONObject(idx).getJSONArray("rewards");
                    if (rs != null) {
                        for (int k = 0; k < rs.size(); k++) {
                            JSONObject r = rs.getJSONObject(k);
                            JSONObject one = new JSONObject(true);
                            one.put("id", r.getString("id"));
                            one.put("type", r.getString("type"));
                            one.put("count", r.getIntValue("count"));
                            got.add(one);
                        }
                    }
                    // breakFeeAdd：领这一档会给「每周合成玉获取上限」加多少
                    int feeAdd = ladders.getJSONObject(idx).getIntValue("breakFeeAdd");
                    if (feeAdd > 0) {
                        JSONObject campNode = stateOf(userData);
                        if (campNode != null) {
                            int oldTotal = campNode.getIntValue("campaignTotalFee");
                            campNode.put("campaignTotalFee", oldTotal + feeAdd);
                            ArknightsApplication.LOGGER.info("[campaignV2] {} 第 {} 档 breakFeeAdd={} 周上限 {} → {}",
                                    stageId, idx, feeAdd, oldTotal, oldTotal + feeAdd);
                        }
                    }
                }
                grantItems(got, userData, modified);
                for (int k = 0; k < got.size(); k++) {
                    items.add(got.getJSONObject(k));
                }
            }
        }
        JSONObject camp = stateOf(userData);
        if (camp != null) {
            modified.put("campaignsV2", camp);
        }
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("items", items);
        result.put("playerDataDelta", delta);
        // 「完成」判定：该图所有档位都已领取（且档位表数量对得上）才推进任务
        boolean allClaimed = rewardStatus != null && !rewardStatus.isEmpty()
                && (ladders == null || rewardStatus.size() >= ladders.size());
        if (allClaimed) {
            for (int i = 0; i < rewardStatus.size(); i++) {
                if (rewardStatus.getIntValue(i) != 1) {
                    allClaimed = false;
                    break;
                }
            }
        }
        if (allClaimed) {
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "CompleteBreakReward", 1);
            ArknightsApplication.LOGGER.info("[campaignV2] {} 全部档位已领取，标记完成", stageId);
        }
        JSONArray pmBreak = com.hypergryph.arknights.core.function.MedalHelper
                .syncAndPutDelta(userData, modified, null);
        if (pmBreak != null && !pmBreak.isEmpty()) {
            result.put("pushMessage", pmBreak);
        }
        userDao.setUserData(account.getUid(), userData);
        return result;
        }
    }

    @PostMapping(value = {"/getExMissionReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getExMissionReward(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request) {
        ArknightsApplication.LOGGER.info("[campaignV2] getExMissionReward body={}",
                body == null ? "{}" : body.toJSONString());
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.isEmpty()) {
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("items", new JSONArray());
            err.put("playerDataDelta", emptyDelta());
            return err;
        }
        long uid = accounts.get(0).getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.isEmpty()) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("items", new JSONArray());
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            Account account = accounts.get(0);
            JSONObject userData = JSONObject.parseObject(account.getUser());
            String missionId = body == null ? null : body.getString("missionId");

            JSONObject missionsDef = campaignTable().getJSONObject("campaignMissions");
            JSONObject def = missionId == null || missionsDef == null ? null
                    : missionsDef.getJSONObject(missionId);
            if (def == null) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", "未知的额外任务: " + missionId);
                err.put("items", new JSONArray());
                err.put("playerDataDelta", emptyDelta());
                return err;
            }

            JSONObject camp = stateOf(userData);
            if (camp == null) {
                camp = new JSONObject(true);
                userData.put("campaignsV2", camp);
            }
            JSONObject missions = camp.getJSONObject("missions");
            if (missions == null) {
                missions = new JSONObject(true);
                camp.put("missions", missions);
            }
            // 官服存档里「已领取」是 2（0=未达成 / 1=可领取 / 2=已领取），兼容历史写成 1 的数据
            // 0=未达成 1=可领取 2=已领取；只有 >=2 才是「已领取」
            if (missions.getIntValue(missionId) >= 2) {
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", "该额外任务已领取: " + missionId);
                err.put("items", new JSONArray());
                err.put("playerDataDelta", emptyDelta());
                return err;
            }

            int need = exMissionRequirement(def);
            // 用全量统计：轮换换图后，已经达标过的一次性里程碑仍要能领（audit-b F2）
            int best = maxKillsAllStages(userData);
            if (need > 0 && best < need) {
                ArknightsApplication.LOGGER.info("[campaignV2] {} 拒绝：需要单次 {} 歼灭，当前最高 {}",
                        missionId, need, best);
                JSONObject err = new JSONObject(true);
                err.put("result", 1);
                err.put("error", "歼灭数不足: " + best + "/" + need);
                err.put("items", new JSONArray());
                err.put("playerDataDelta", emptyDelta());
                return err;
            }
            missions.put(missionId, 2);      // 与官服一致：2 = 已领取
            // 额外任务的奖励是「提高每周合成玉获取上限」，与直接发放合成玉分开记账
            int feeAdd = def.getIntValue("breakFeeAdd");
            if (feeAdd > 0) {
                camp.put("campaignTotalFee", camp.getIntValue("campaignTotalFee") + feeAdd);
            }
            JSONObject modified = new JSONObject(true);
            modified.put("campaignsV2", camp);
            JSONArray pmEx = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);
            ArknightsApplication.LOGGER.info("[campaignV2] 额外任务 {} 领取：单图最高 {} / 门槛 {}，周上限 +{}",
                    missionId, best, need, feeAdd);
            JSONObject delta = new JSONObject(true);
            delta.put("modified", modified);
            delta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("items", new JSONArray());
            result.put("playerDataDelta", delta);
            if (pmEx != null && !pmEx.isEmpty()) {
                result.put("pushMessage", pmEx);
            }
            return result;
        }
    }

    @PostMapping(value = {"/**"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject fallback(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject body,
                               HttpServletRequest request) {
        ArknightsApplication.LOGGER.warn("[campaignV2][未实现] {} body={}", request.getRequestURI(),
                body == null ? "{}" : body.toJSONString());
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("playerDataDelta", emptyDelta());
        return result;
    }
}
