package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 复刻（retro）模块。
 * <p>
 * 契约来自官服抓包 captures/2612101842：
 * <pre>
 * POST /retro/unlockRetroBlock   {"retroId":"permanent_sub_7_Ending_A_Grand_Overture"}
 *   → {"playerDataDelta":{"modified":{"retro":{"coin":1,
 *        "block":{"permanent_sub_7_…":{"locked":0,"open":1}}}},"deleted":{}}}
 * </pre>
 * 每次解锁消耗 {@code retro_table.retroUnlockCost}（=1）个 retro coin；
 * 存档节点结构（官服 syncData 实测）：{@code {coin, supplement, block, trail, lst, nst, rewardPerm}}。
 */
@RestController
@RequestMapping("/retro")
public class retro {

    /** 领奖增量需要回传的节点（官服这几类都会变） */
    private static final String[] RETRO_DIFF_NODES = {
            "inventory", "consumable", "skin", "medal", "building", "dexNav", "gallery",
            "homeTheme", "background", "avatar", "nameCardStyle", "charRotation"
    };

    /** 读 retro_table 的解锁消耗（缺省 1） */
    private static int unlockCost() {
        try {
            JSONObject table = ArknightsApplication.retroTable;
            if (table != null) {
                return Math.max(1, table.getIntValue("retroUnlockCost"));
            }
        } catch (Exception ignored) {
        }
        return 1;
    }

    /** 读 retro_table 的初始 coin（缺省 2） */
    private static int initCoin() {
        try {
            JSONObject table = ArknightsApplication.retroTable;
            if (table != null && table.containsKey("initRetroCoin")) {
                return Math.max(0, table.getIntValue("initRetroCoin"));
            }
        } catch (Exception ignored) {
        }
        return 2;
    }

    /** 官服城时区：所有周期切换都按北京时间 04:00 */
    private static final ZoneId CN = ZoneId.of("Asia/Shanghai");

    /**
     * 该博士等级下的 retro coin 上限。
     * retro_table.retroCoinMaxOfLevels = {"0": 2, "60": 3} —— 取「不高于当前等级的最大门槛」。
     */
    public static int maxCoinForLevel(int level) {
        int max = initCoin();
        try {
            JSONObject table = ArknightsApplication.retroTable;
            JSONObject conf = table == null ? null : table.getJSONObject("retroCoinMaxOfLevels");
            if (conf != null) {
                for (String key : conf.keySet()) {
                    int gate;
                    try {
                        gate = Integer.parseInt(key.trim());
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    if (level >= gate) {
                        max = Math.max(max, conf.getIntValue(key));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return Math.max(1, max);
    }

    /**
     * 每次补充机会实际发放的结晶数量。
     * 官服：Lv.&lt;60 每次 2 个、Lv.≥60 每次 3 个；数据里 {@code retroCoinPerWeek = 3}
     * 是「≥60 级的发放量」，低等级时被持有上限压到 2。
     * 因此实际发放 = min(retroCoinPerWeek, 该等级持有上限)。
     */
    public static int coinGrantPerWeek(int level) {
        int max = maxCoinForLevel(level);
        int perWeek = max;
        try {
            JSONObject table = ArknightsApplication.retroTable;
            if (table != null && table.containsKey("retroCoinPerWeek")) {
                perWeek = Math.max(1, table.getIntValue("retroCoinPerWeek"));
            }
        } catch (Exception ignored) {
        }
        return Math.min(perWeek, max);
    }

    /** 本周起点：本周一 04:00（北京时间）的秒级时间戳 */
    public static long weekStartTs(long now) {
        ZonedDateTime shifted = Instant.ofEpochSecond(now).atZone(CN).minusHours(4);
        LocalDate monday = shifted.toLocalDate().with(DayOfWeek.MONDAY);
        return monday.atTime(4, 0).atZone(CN).toEpochSecond();
    }

    /**
     * 每周补给同步 + 登录自动领取。
     * <ul>
     *   <li>跨周（{@code supplementWeek} 与本周起点不同）→ supplement 重置为 1</li>
     *   <li>coin 超过当前等级上限 → 压回上限</li>
     *   <li>supplement &gt; 0 且 coin &lt; 上限 → 自动补满，supplement 归零</li>
     * </ul>
     * @return 是否改动了存档
     */
    public static boolean syncRetroWeekly(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        JSONObject status = userData.getJSONObject("status");
        int level = status == null ? 1 : status.getIntValue("level");
        int max = maxCoinForLevel(level);
        JSONObject retro = retroNodeOf(userData);
        long now = ArknightsApplication.getTimestamp();
        long weekStart = weekStartTs(now);
        boolean changed = false;

        // ① 跨周 → 补给刷新为 1
        if (retro.getLongValue("supplementWeek") != weekStart) {
            retro.put("supplementWeek", weekStart);
            retro.put("supplement", 1);
            changed = true;
        }

        // ② 上限压制（等级未到 60 却拿了 3 个、或改过等级）
        int coin = retro.getIntValue("coin");
        if (coin > max) {
            retro.put("coin", max);
            coin = max;
            changed = true;
        }

        // ③ 有缺口且本周补给未领 → 自动领取「本次发放量」，再夹到持有上限
        //    官方：每周 1 次补充机会，Lv.<60 每次 2 个、Lv.≥60 每次 3 个，超上限部分不保留
        if (retro.getIntValue("supplement") > 0 && coin < max) {
            int grant = coinGrantPerWeek(level);
            int newCoin = Math.min(max, coin + grant);
            retro.put("coin", newCoin);
            retro.put("supplement", 0);
            changed = true;
            ArknightsApplication.LOGGER.info(
                    "[retro] 周补给自动领取：Lv.{} 发放 {} 个（上限 {}），coin {} → {}，supplement 归零",
                    level, grant, max, coin, newCoin);
        }
        return changed;
    }

    /** 取 retro 节点（不存在则按官服结构初始化） */
    private static JSONObject retroNodeOf(JSONObject userData) {
        JSONObject retro = userData.getJSONObject("retro");
        if (retro == null) {
            retro = new JSONObject(true);
            JSONObject st = userData.getJSONObject("status");
            retro.put("coin", maxCoinForLevel(st == null ? 1 : st.getIntValue("level")));
            retro.put("supplement", 1);
            retro.put("block", new JSONObject(true));
            retro.put("trail", new JSONObject(true));
            retro.put("lst", new JSONObject(true));
            retro.put("nst", new JSONObject(true));
            retro.put("rewardPerm", 0);
            userData.put("retro", retro);
        }
        if (retro.getJSONObject("block") == null) {
            retro.put("block", new JSONObject(true));
        }
        return retro;
    }

    @PostMapping(value = {"/unlockRetroBlock"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockRetroBlock(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject jsonBody,
                                       HttpServletRequest request, HttpServletResponse response) {
        String retroId = jsonBody == null ? null : jsonBody.getString("retroId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /retro/unlockRetroBlock retroId=" + retroId);

        JSONObject result = new JSONObject(true);
        if (retroId == null || retroId.isEmpty()) {
            result.put("result", 1);
            result.put("error", "retroId 不能为空");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（记录修复解锁/足迹领奖都是「先读后写」）
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts.size() != 1) {
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            if (accounts.size() != 1) {
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }

            JSONObject userData = JSONObject.parseObject(account.getUser());
            // 先结算周补给（跨周刷新 + 有缺口自动补满），再判断够不够解锁
            syncRetroWeekly(userData);
            JSONObject retroNode = retroNodeOf(userData);
            JSONObject block = retroNode.getJSONObject("block");
            JSONObject item = block.getJSONObject(retroId);
            if (item != null && item.getIntValue("locked") == 0) {
                result.put("result", 1);
                result.put("error", "该复刻区块已解锁");
                return result;
            }
            int cost = unlockCost();
            int coin = retroNode.getIntValue("coin");
            if (coin < cost) {
                result.put("result", 1);
                result.put("error", "情报凭证不足: 需要 " + cost + " 现有 " + coin);
                return result;
            }
            retroNode.put("coin", coin - cost);
            if (item == null) {
                item = new JSONObject(true);
                block.put(retroId, item);
            }
            item.put("locked", 0);
            item.put("open", 1);

            // 响应与官服一致：只带 coin 与该 block
            JSONObject retroDelta = new JSONObject(true);
            retroDelta.put("coin", retroNode.getIntValue("coin"));
            JSONObject blockDelta = new JSONObject(true);
            JSONObject one = new JSONObject(true);
            one.put("locked", item.getIntValue("locked"));
            one.put("open", item.getIntValue("open"));
            blockDelta.put(retroId, one);
            retroDelta.put("block", blockDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("retro", retroDelta);
            JSONArray pmUnlock = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("playerDataDelta", playerDataDelta);
            if (pmUnlock != null && !pmUnlock.isEmpty()) {
                result.put("pushMessage", pmUnlock);
            }
            ArknightsApplication.LOGGER.info("[retro] 解锁 {}，消耗 {} 情报凭证，剩余 {}",
                    retroId, cost, retroNode.getIntValue("coin"));
            return result;
        }
    }

    /**
     * 领取复刻「足迹」奖励（B 服抓包 captures/2612101941）：
     * <pre>
     * 请求 {"retroId":"permanent_sub_2_A_Walk_In_The_Dust","rewardId":"trailReward_sub_2_1"}
     * 响应 {"items":[{"type":"CHAR","id":"char_304_zebra","count":1,"charGet":{…}}],
     *       "playerDataDelta":{"modified":{"retro":{"trail":{retroId:{rewardId:1}}},
     *                                     "troop":{…},"status":{…}}}}
     * </pre>
     * 奖励定义在 {@code retro_table.retroTrailList[retroId].trailRewardList}
     * （{trailRewardId, starCount, rewardItem:{id,count,type}}）。
     */
    /** 取 retro_table 里某字典下的某 id 定义 */
    private static JSONObject tableDef(JSONObject table, String dictName, String id) {
        if (table == null || id == null) {
            return null;
        }
        JSONObject dict = table.getJSONObject(dictName);
        return dict == null ? null : dict.getJSONObject(id);
    }

    /** 复刻区块是否已开放（retroActList.<id>.startTime 已到） */
    static boolean isRetroBlockOpen(JSONObject table, String retroId, long now) {
        JSONObject act = tableDef(table, "retroActList", retroId);
        return act != null
                && retroId.equals(act.getString("retroId"))
                && act.getLongValue("startTime") > 0
                && act.getLongValue("startTime") <= now;
    }

    /** 关卡是否在记录修复的开放期内（stageValidInfo.startTs/endTs） */
    private static boolean stageInRepairWindow(JSONObject table, String stageId, long now) {
        JSONObject period = tableDef(table, "stageValidInfo", stageId);
        if (period == null) {
            return false;
        }
        Long start = period.getLong("startTs");
        Long end = period.getLong("endTs");
        if (start == null || start > now) {
            return false;
        }
        return end == null || end == -1L || now <= end;
    }

    /** 存档里该关的星级（2..4 有效，其余 0） */
    private static int recordedStars(JSONObject dungeon, String stageId) {
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        JSONObject record = stages == null ? null : stages.getJSONObject(stageId);
        if (record == null) {
            return 0;
        }
        String recorded = record.getString("stageId");
        if (recorded != null && !stageId.equals(recorded)) {
            return 0;
        }
        long state = record.getLongValue("state");
        return state >= 2 && state <= 4 ? (int) state : 0;
    }

    /** 本次计入集合：表里有定义 + 属该 retro 的 zone + 非纯剧情 + 在开放期内 */
    static java.util.Set<String> eligibleRepairStages(JSONObject table, String retroId,
                                                      JSONObject trailDef, long now) {
        java.util.Set<String> eligible = new java.util.LinkedHashSet<>();
        JSONArray listed = trailDef == null ? null : trailDef.getJSONArray("stageList");
        JSONObject zoneToRetro = table == null ? null : table.getJSONObject("zoneToRetro");
        if (listed == null || zoneToRetro == null) {
            return eligible;
        }
        for (int i = 0; i < listed.size(); i++) {
            String stageId = listed.getString(i);
            if (stageId == null) {
                continue;
            }
            JSONObject stage = tableDef(table, "stageList", stageId);
            if (stage == null || !stageId.equals(stage.getString("stageId"))) {
                continue;
            }
            if (!retroId.equals(zoneToRetro.getString(stage.getString("zoneId")))) {
                continue;
            }
            if (stage.getBooleanValue("isStoryOnly")) {
                continue;
            }
            if (!stageInRepairWindow(table, stageId, now)) {
                continue;
            }
            eligible.add(stageId);
        }
        return eligible;
    }

    /** 突袭关「前置已三星」：unlockCondition 里 COMPLETE 指向的普通关也在集合内且 3 星 */
    private static boolean challengeBaseCleared(JSONObject challenge, JSONObject dungeon,
                                                java.util.Set<String> eligible) {
        JSONArray conditions = challenge.getJSONArray("unlockCondition");
        String selfId = challenge.getString("stageId");
        if (conditions == null || selfId == null) {
            return false;
        }
        for (int i = 0; i < conditions.size(); i++) {
            JSONObject cond = conditions.getJSONObject(i);
            if (cond == null || !"COMPLETE".equals(cond.getString("completeState"))) {
                continue;
            }
            String base = cond.getString("stageId");
            if (base != null && !selfId.equals(base) && eligible.contains(base)
                    && recordedStars(dungeon, base) >= 3) {
                return true;
            }
        }
        return false;
    }

    /** 本次记录修复累计星数（用于和 trailRewardList.starCount 比较） */
    static int earnedTrailStars(JSONObject table, String retroId, JSONObject trailDef,
                                JSONObject dungeon, long now) {
        java.util.Set<String> eligible = eligibleRepairStages(table, retroId, trailDef, now);
        int total = 0;
        for (String stageId : eligible) {
            JSONObject stage = tableDef(table, "stageList", stageId);
            if (stage == null) {
                continue;
            }
            int stars = recordedStars(dungeon, stageId);
            String difficulty = stage.getString("difficulty");
            if ("NORMAL".equals(difficulty) && stars >= 2) {
                total += Math.min(stars, 3);
            } else if ("FOUR_STAR".equals(difficulty) && stars >= 3
                    && challengeBaseCleared(stage, dungeon, eligible)) {
                total += 1;
            }
        }
        return total;
    }

    @PostMapping(value = {"/getRetroTrailReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getRetroTrailReward(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        String retroId = jsonBody == null ? null : jsonBody.getString("retroId");
        String rewardId = jsonBody == null ? null : jsonBody.getString("rewardId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /retro/getRetroTrailReward retroId=" + retroId + " rewardId=" + rewardId);

        JSONObject result = new JSONObject(true);
        if (retroId == null || rewardId == null) {
            result.put("result", 1);
            result.put("error", "retroId / rewardId 不能为空");
            return result;
        }
        JSONObject table = ArknightsApplication.retroTable;
        JSONObject trailList = table == null ? null : table.getJSONObject("retroTrailList");
        JSONObject trailDef = trailList == null ? null : trailList.getJSONObject(retroId);
        JSONArray rewardDefs = trailDef == null ? null : trailDef.getJSONArray("trailRewardList");
        JSONObject rewardDef = null;
        if (rewardDefs != null) {
            for (int i = 0; i < rewardDefs.size(); i++) {
                JSONObject d = rewardDefs.getJSONObject(i);
                if (d == null || d.getString("trailRewardId") == null) {
                    result.put("result", 1);
                    result.put("error", "足迹奖励配置不完整: " + retroId);
                    return result;
                }
                if (rewardId.equals(d.getString("trailRewardId"))) {
                    if (rewardDef != null) {
                        result.put("result", 1);
                        result.put("error", "足迹奖励配置重复: " + rewardId);
                        return result;
                    }
                    rewardDef = d;
                }
            }
        }
        if (rewardDef == null) {
            result.put("result", 1);
            result.put("error", "未知的足迹奖励: " + retroId + " / " + rewardId);
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        synchronized (ArknightsApplication.userLock(accounts.get(0).getUid())) {
            // 账号锁 + 锁内重读（记录修复解锁/足迹领奖都是「先读后写」）
            accounts = userDao.queryAccountBySecret(secret);
            if (accounts.size() != 1) {
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            if (accounts.size() != 1) {
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            Account account = accounts.get(0);
            if (account.getBan() == 1L) {
                response.setStatus(500);
                JSONObject banned = new JSONObject(true);
                banned.put("statusCode", 403);
                banned.put("error", "Bad Request");
                banned.put("message", "error");
                return banned;
            }
            JSONObject userData = JSONObject.parseObject(account.getUser());
            JSONObject retroNode = retroNodeOf(userData);
            JSONObject trail = retroNode.getJSONObject("trail");
            if (trail == null) {
                trail = new JSONObject(true);
                retroNode.put("trail", trail);
            }
            JSONObject got = trail.getJSONObject(retroId);
            if (got == null) {
                got = new JSONObject(true);
                trail.put(retroId, got);
            }
            if (got.getIntValue(rewardId) == 1) {
                result.put("result", 1);
                result.put("error", "该足迹奖励已领取");
                return result;
            }

            // 记录修复：先按表校验区块开放与累计星数，够了才发奖
            long rewardNow = ArknightsApplication.getTimestamp();
            if (!isRetroBlockOpen(table, retroId, rewardNow)) {
                result.put("result", 1);
                result.put("error", "该复刻区块尚未开放: " + retroId);
                return result;
            }
            int needStars = rewardDef.getIntValue("starCount");
            int haveStars = earnedTrailStars(table, retroId, trailDef,
                    userData.getJSONObject("dungeon"), rewardNow);
            if (needStars > 0 && haveStars < needStars) {
                result.put("result", 1);
                result.put("error", "记录修复进度不足: " + haveStars + "/" + needStars);
                return result;
            }

            // 发奖
            // 领奖前快照：用于算完整增量
            java.util.Map<String, String> retroBefore = new java.util.HashMap<>();
            for (String n : RETRO_DIFF_NODES) {
                JSONObject v = userData.getJSONObject(n);
                if (v != null) {
                    retroBefore.put(n, v.toJSONString());
                }
            }
            String retroMissionSnap =
                    com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONObject rewardItem = rewardDef.getJSONObject("rewardItem");
            JSONArray items = new JSONArray();
            JSONObject troopDelta = null;
            if (rewardItem != null) {
                String type = rewardItem.getString("type");
                String id = rewardItem.getString("id");
                int count = Math.max(1, rewardItem.getIntValue("count"));
                if ("CHAR".equals(type)) {
                    JSONArray charGets = com.hypergryph.arknights.core.work.processArray
                            .grantChar(userData, id, count);
                    JSONObject item = new JSONObject(true);
                    item.put("type", "CHAR");
                    item.put("id", id);
                    item.put("count", count);
                    if (charGets != null && !charGets.isEmpty()) {
                        item.put("charGet", charGets.getJSONObject(0));
                    }
                    items.add(item);
                    // 把新增干员带进增量
                    troopDelta = new JSONObject(true);
                    JSONObject charsDelta = new JSONObject(true);
                    JSONObject troop = userData.getJSONObject("troop");
                    if (charGets != null) {
                        for (int i = 0; i < charGets.size(); i++) {
                            JSONObject cg = charGets.getJSONObject(i);
                            String instId = cg.getString("charInstId");
                            if (instId != null && troop.getJSONObject("chars").getJSONObject(instId) != null) {
                                charsDelta.put(instId, troop.getJSONObject("chars").getJSONObject(instId));
                            }
                        }
                    }
                    troopDelta.put("chars", charsDelta);
                } else {
                    com.hypergryph.arknights.core.work.processArray
                            .handleUserDataChange(rewardItem, userData, account.getUid(), 0);
                    JSONObject item = new JSONObject(true);
                    item.put("type", type);
                    item.put("id", id);
                    item.put("count", count);
                    items.add(item);
                }
                // CHAR 与普通奖励两条路都要刷新干员蚀刻章计数
                com.hypergryph.arknights.core.work.processArray.updateCharNumMedals(userData);
            }
            got.put(rewardId, 1);

            // 响应
            JSONObject oneTrail = new JSONObject(true);
            JSONObject trailDelta = new JSONObject(true);
            trailDelta.put(retroId, new JSONObject(true));
            // 把该 retro 下所有 reward 的领取状态一起带上（与抓包一致：全部 5 个字段）
            JSONObject all = new JSONObject(true);
            if (rewardDefs != null) {
                for (int i = 0; i < rewardDefs.size(); i++) {
                    String rid = rewardDefs.getJSONObject(i).getString("trailRewardId");
                    all.put(rid, rid.equals(rewardId) ? 1 : got.getIntValue(rid));
                }
            }
            trailDelta.put(retroId, all);
            oneTrail.put("trail", trailDelta);

            JSONObject modified = new JSONObject(true);
            modified.put("retro", oneTrail);
            if (troopDelta != null && !troopDelta.isEmpty()) {
                modified.put("troop", troopDelta);
            }
            // 完整增量：对领奖前快照逐节点求差（原来只手工回传 hggShard/lggShard，skin/medal/inventory 全丢）
            JSONObject status = userData.getJSONObject("status");
            if (status != null) {
                JSONObject statusDelta = new JSONObject(true);
                statusDelta.put("hggShard", status.getIntValue("hggShard"));
                statusDelta.put("lggShard", status.getIntValue("lggShard"));
                if (status.containsKey("classicShard")) {
                    statusDelta.put("classicShard", status.getLongValue("classicShard"));
                }
                modified.put("status", statusDelta);
            }
            for (String node : RETRO_DIFF_NODES) {
                String before = retroBefore.get(node);
                JSONObject nowNode = userData.getJSONObject(node);
                if (nowNode == null) {
                    continue;
                }
                JSONObject d = before == null
                        ? JSONObject.parseObject(nowNode.toJSONString(), JSONObject.class)
                        : com.hypergryph.arknights.core.monthlycard.MonthlyCard.diff(before, nowNode);
                if (d != null && !d.isEmpty() && !"status".equals(node)) {
                    JSONObject exist = modified.getJSONObject(node);
                    if (exist == null) {
                        modified.put(node, d);
                    } else {
                        exist.putAll(d);
                    }
                }
            }

            com.hypergryph.arknights.core.function.MissionHelper
                    .syncAndPutDelta(userData, modified, retroMissionSnap);
            JSONArray pmTrail = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("items", items);
            result.put("playerDataDelta", playerDataDelta);
            if (pmTrail != null && !pmTrail.isEmpty()) {
                result.put("pushMessage", pmTrail);
            }
            ArknightsApplication.LOGGER.info("[retro] 领取足迹奖励 {} / {} → {}", retroId, rewardId,
                    items.toJSONString());
            return result;
        }
    }

    /**
     * 记录修复区块 / 足迹节点自愈。
     *
     * <p>官方存档 {@code retro.block} 含 {@code retro_table.retroActList} 的全部区块（46 条，
     * 含第 35/36 部插曲别传 {@code permanent_sidestory_35_Ratracing_Our_Steps} /
     * {@code permanent_sidestory_36_Unrealized_Realities}）；老存档或默认模板缺条目时，
     * 客户端「记录修复」页面会缺入口。本方法按表补建 {@code {locked:1, open:1}}（仍需结晶解锁），
     * 并按 {@code retroTrailList} 补建 {@code retro.trail[retroId] = {trailRewardId:0}}。
     *
     * <p>挂载点：登录自愈链（{@code account.syncData}）调用一次即可，幂等。
     *
     * @return 补建的区块数
     */
    public static int syncRetroBlocks(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject table = ArknightsApplication.retroTable;
        JSONObject actList = table == null ? null : table.getJSONObject("retroActList");
        if (actList == null) {
            return 0;
        }
        JSONObject retro = retroNodeOf(userData);
        JSONObject block = retro.getJSONObject("block");
        if (block == null) {
            block = new JSONObject(true);
            retro.put("block", block);
        }
        JSONObject trail = retro.getJSONObject("trail");
        if (trail == null) {
            trail = new JSONObject(true);
            retro.put("trail", trail);
        }
        long now = ArknightsApplication.getTimestamp();
        int fixed = 0;
        for (String retroId : actList.keySet()) {
            JSONObject act = actList.getJSONObject(retroId);
            if (act == null) {
                continue;
            }
            if (block.getJSONObject(retroId) == null) {
                JSONObject item = new JSONObject(true);
                item.put("locked", 1);
                item.put("open", 1);
                block.put(retroId, item);
                fixed++;
            }
            // 足迹节点：该区块有足迹奖励定义且存档里还没有时补建（全部 0 = 未领取）
            JSONObject trailDef = tableDef(table, "retroTrailList", retroId);
            JSONArray rewards = trailDef == null ? null : trailDef.getJSONArray("trailRewardList");
            if (rewards != null && !rewards.isEmpty() && trail.getJSONObject(retroId) == null) {
                JSONObject got = new JSONObject(true);
                for (int i = 0; i < rewards.size(); i++) {
                    JSONObject r = rewards.getJSONObject(i);
                    String rid = r == null ? null : r.getString("trailRewardId");
                    if (rid != null) {
                        got.put(rid, 0);
                    }
                }
                trail.put(retroId, got);
            }
        }
        if (fixed > 0) {
            ArknightsApplication.LOGGER.info("[retro] 区块自愈补建 {} 个（表内共 {} 个，now={}）",
                    fixed, actList.size(), now);
        }
        return fixed;
    }

    /**
     * 领取记录修复「通行奖励」（客户端路由 {@code /retro/getRetroPassReward}，
     * IL2CPP dump：{@code Torappu.Network.ServiceCode::RETRO_PASS_REWARD}）。
     *
     * <p><b>UNVERIFIED</b>：官服抓包/存档中该端点的请求体与响应体均未采集到
     * （{@code retro_table.stageList[*].stageDropInfo.passRewards} 全为 null，
     * 存档只有 {@code retro.rewardPerm} 这个列表字段）。这里实现为：
     * 校验区块已解锁 → 把该 retroId 记入 {@code retro.rewardPerm}（幂等）→ 返回空奖励增量。
     * 待后续抓包核对真实奖励来源后，只需替换本方法内的发奖部分。
     */
    @PostMapping(value = {"/getRetroPassReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getRetroPassReward(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject jsonBody,
                                         HttpServletRequest request, HttpServletResponse response) {
        String retroId = jsonBody == null ? null : jsonBody.getString("retroId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /retro/getRetroPassReward retroId=" + retroId);
        JSONObject result = new JSONObject(true);
        if (retroId == null || retroId.isEmpty()) {
            result.put("result", 1);
            result.put("error", "retroId 不能为空");
            return result;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }
        final String retroIdFinal = retroId;
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject retroNode = retroNodeOf(userData);
            JSONObject block = retroNode.getJSONObject("block");
            JSONObject item = block == null ? null : block.getJSONObject(retroIdFinal);
            if (item == null || item.getIntValue("locked") != 0) {
                result.put("result", 1);
                result.put("error", "该复刻区块尚未解锁: " + retroIdFinal);
                return result;
            }
            // rewardPerm 归一化成数组（默认模板里可能是空数组，老节点也可能是 0）
            Object rawPerm = retroNode.get("rewardPerm");
            JSONArray perm;
            if (rawPerm instanceof JSONArray) {
                perm = (JSONArray) rawPerm;
            } else {
                perm = new JSONArray();
            }
            boolean exists = false;
            for (int i = 0; i < perm.size(); i++) {
                if (retroIdFinal.equals(String.valueOf(perm.get(i)))) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                perm.add(retroIdFinal);
            }
            retroNode.put("rewardPerm", perm);

            JSONObject retroDelta = new JSONObject(true);
            retroDelta.put("rewardPerm", perm);
            JSONObject modified = new JSONObject(true);
            modified.put("retro", retroDelta);
            JSONArray pmPass = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(uid, userData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            result.put("result", 0);
            result.put("items", new JSONArray());
            result.put("playerDataDelta", playerDataDelta);
            if (pmPass != null && !pmPass.isEmpty()) {
                result.put("pushMessage", pmPass);
            }
            ArknightsApplication.LOGGER.info("[retro] 通行奖励 {} 已记录（rewardPerm={}）",
                    retroIdFinal, perm);
            return result;
        }
    }
}
