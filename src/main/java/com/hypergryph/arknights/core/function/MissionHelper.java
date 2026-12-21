package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class MissionHelper {

    private static JSONObject TABLE;

    private MissionHelper() {
    }

    public static synchronized JSONObject table() {
        if (TABLE == null) {
            String path = System.getProperty("user.dir") + "/data/excel/mission_table.json";
            try {
                String content = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
                TABLE = JSONObject.parseObject(content);
            } catch (IOException e) {
                ArknightsApplication.LOGGER.error("[MissionHelper] 读取 {} 失败: {}", path, e.toString());
                TABLE = new JSONObject();
            }
        }
        return TABLE;
    }

    public static JSONObject entry(String missionId) {
        if (missionId == null) {
            return null;
        }
        JSONObject missions = table().getJSONObject("missions");
        JSONObject e = missions == null ? null : missions.getJSONObject(missionId);
        if (e != null) {
            return e;
        }
        // 新服开启活动 V3 的见习任务（newguide_*）不在 mission_table，而是在 open_server_table 里
        JSONObject openServer = openServerMission(missionId);
        if (openServer != null) {
            return openServer;
        }
        // SideStory / 支线故事集的活动任务（3777 条）在 activity_table.missionData
        return activityMission(missionId);
    }


    private static JSONObject ACTIVITY_MISSIONS;
    private static JSONObject ACTIVITY_GROUPS;

    /** activity_table.json 的 missionData（3777 条）与 missionGroup（133 组），list → map by id */
    private static synchronized void loadActivityTable() {
        if (ACTIVITY_MISSIONS != null) {
            return;
        }
        ACTIVITY_MISSIONS = new JSONObject(true);
        ACTIVITY_GROUPS = new JSONObject(true);
        String path = System.getProperty("user.dir") + "/data/excel/activity_table.json";
        try {
            JSONObject table = JSONObject.parseObject(
                    new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                            java.nio.charset.StandardCharsets.UTF_8));
            JSONArray missions = table.getJSONArray("missionData");
            if (missions != null) {
                for (int i = 0; i < missions.size(); i++) {
                    JSONObject m = missions.getJSONObject(i);
                    if (m != null && m.getString("id") != null) {
                        ACTIVITY_MISSIONS.put(m.getString("id"), m);
                    }
                }
            }
            JSONArray groups = table.getJSONArray("missionGroup");
            if (groups != null) {
                for (int i = 0; i < groups.size(); i++) {
                    JSONObject g = groups.getJSONObject(i);
                    if (g != null && g.getString("id") != null) {
                        ACTIVITY_GROUPS.put(g.getString("id"), g);
                    }
                }
            }
            ArknightsApplication.LOGGER.info("[MissionHelper] activity_table 索引：{} 条任务 / {} 个组",
                    ACTIVITY_MISSIONS.size(), ACTIVITY_GROUPS.size());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MissionHelper] 读取 activity_table.json 失败: {}", e.toString());
        }
    }

    /** 活动任务定义（没有则 null） */
    public static JSONObject activityMission(String missionId) {
        loadActivityTable();
        return ACTIVITY_MISSIONS.getJSONObject(missionId);
    }

    /** 活动任务组定义（没有则 null） */
    public static JSONObject activityGroup(String groupId) {
        loadActivityTable();
        return ACTIVITY_GROUPS.getJSONObject(groupId);
    }

    private static JSONObject OPEN_SERVER_V3_MISSIONS;

    private static synchronized JSONObject openServerMissions() {
        if (OPEN_SERVER_V3_MISSIONS == null) {
            String path = System.getProperty("user.dir") + "/data/excel/open_server_table.json";
            try {
                JSONObject table = JSONObject.parseObject(
                        new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                                java.nio.charset.StandardCharsets.UTF_8));
                JSONObject data = table.getJSONObject("openServerV3Data");
                OPEN_SERVER_V3_MISSIONS = data == null ? new JSONObject(true) : data.getJSONObject("missionData");
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[MissionHelper] 读取 open_server_table.json 失败", e);
            }
            if (OPEN_SERVER_V3_MISSIONS == null) {
                OPEN_SERVER_V3_MISSIONS = new JSONObject(true);
            }
        }
        return OPEN_SERVER_V3_MISSIONS;
    }

    private static JSONObject openServerMission(String missionId) {
        JSONObject m = openServerMissions().getJSONObject(missionId);
        if (m == null) {
            return null;
        }
        if (m.getString("type") == null) {
            m.put("type", "GUIDE_V3");
        }
        return m;
    }

    public static String typeOf(String missionId) {
        JSONObject e = entry(missionId);
        return e == null ? null : e.getString("type");
    }


    private static JSONObject missionRoot(JSONObject user) {
        return user.getJSONObject("mission");
    }

    public static JSONObject missionsOfType(JSONObject user, String type, boolean create) {
        JSONObject root = missionRoot(user);
        JSONObject missions = root.getJSONObject("missions");
        if (missions == null) {
            // 空存档（新建号/被清空）时补上 missions 节点，避免调用方 NPE
            missions = new JSONObject(true);
            root.put("missions", missions);
        }
        JSONObject bucket = missions.getJSONObject(type);
        if (bucket == null && create) {
            bucket = new JSONObject(true);
            missions.put(type, bucket);
        }
        return bucket;
    }

    public static JSONObject nodeOf(JSONObject user, String missionId) {
        String type = typeOf(missionId);
        if (type == null) {
            return null;
        }
        JSONObject bucket = missionsOfType(user, type, false);
        return bucket == null ? null : bucket.getJSONObject(missionId);
    }

    public static int stateOf(JSONObject user, String missionId) {
        JSONObject node = nodeOf(user, missionId);
        return node == null ? 0 : node.getIntValue("state");
    }

    private static int stageStateOf(JSONObject user, String stageId) {
        JSONObject dungeon = user.getJSONObject("dungeon");
        if (dungeon == null) {
            return 0;
        }
        JSONObject stages = dungeon.getJSONObject("stages");
        if (stages == null || !stages.containsKey(stageId)) {
            return 0;
        }
        return stages.getJSONObject(stageId).getIntValue("state");
    }

    /** 任务组节点（missionGroups.<groupId>） */
    public static JSONObject groupNode(String groupId) {
        if (groupId == null) {
            return null;
        }
        JSONObject groups = table().getJSONObject("missionGroups");
        JSONObject g = groups == null ? null : groups.getJSONObject(groupId);
        if (g != null) {
            return g;
        }
        // 活动任务组（133 个）在 activity_table.missionGroup
        return activityGroup(groupId);
    }

    /** 该组内所有任务是否都已领取（state=3） */
    public static boolean isGroupComplete(JSONObject user, String groupId) {
        JSONObject group = groupNode(groupId);
        if (group == null) {
            return true;
        }
        JSONArray ids = group.getJSONArray("missionIds");
        if (ids == null || ids.isEmpty()) {
            return true;
        }
        for (int i = 0; i < ids.size(); i++) {
            if (stateOf(user, ids.getString(i)) != 3) {
                return false;
            }
        }
        return true;
    }

    public static boolean isUnlocked(JSONObject user, String missionId) {
        JSONObject e = entry(missionId);
        if (e == null) {
            return false;
        }

        // 1) 前置任务必须都已领取
        JSONArray pre = e.getJSONArray("preMissionIds");
        if (pre != null) {
            for (int i = 0; i < pre.size(); i++) {
                if (stateOf(user, pre.getString(i)) != 3) {
                    return false;
                }
            }
        }

        // 2) 任务组前置：missionGroups.<组>.preMissionGroup 必须整组领取完
        //    否则主线/支线会提前露出（客户端挂出幽灵红点气泡）
        String groupId = e.getString("missionGroup");
        JSONObject group = groupNode(groupId);
        String preGroup = group == null ? null : group.getString("preMissionGroup");
        if (preGroup != null && !preGroup.isEmpty() && !isGroupComplete(user, preGroup)) {
            return false;
        }

        // 3) 关卡条件
        String cond = e.getString("unlockCondition");
        if ("StageCondition".equals(cond)) {
            JSONArray p = e.getJSONArray("unlockParam");
            if (p == null || p.size() < 2) {
                return true;
            }
            int minState = p.getIntValue(0);
            String stageId = p.getString(1);
            if (stageStateOf(user, stageId) < minState) {
                return false;
            }
        }
        // 未识别的 unlockCondition 不阻塞；null 表示无条件
        return true;
    }

    public static JSONObject setProgress(JSONObject user, String missionId, int target, int value) {
        String type = typeOf(missionId);
        if (type == null) {
            type = "MAIN";
        }

        JSONObject node = new JSONObject(true);
        node.put("state", 2);

        JSONObject p = new JSONObject(true);
        p.put("target", target);
        p.put("value", value);
        JSONArray progress = new JSONArray();
        progress.add(p);
        node.put("progress", progress);

        missionsOfType(user, type, true).put(missionId, node);
        markGroup(user, missionId, 0);
        return node;
    }

    public static JSONObject setClaimable(JSONObject user, String missionId) {
        return setProgress(user, missionId, 1, 1);
    }

    public static JSONObject setInProgress(JSONObject user, String missionId) {
        return setProgress(user, missionId, 1, 0);
    }

    public static void setClaimed(JSONObject user, String missionId) {
        String type = typeOf(missionId);
        if (type == null) {
            type = "MAIN";
        }
        JSONObject node = new JSONObject(true);
        node.put("state", 3);

        JSONObject old = nodeOf(user, missionId);
        JSONArray oldProgress = old == null ? null : old.getJSONArray("progress");

        JSONArray progress = new JSONArray();
        if (oldProgress != null && !oldProgress.isEmpty()) {
            for (int i = 0; i < oldProgress.size(); i++) {
                JSONObject p = oldProgress.getJSONObject(i);
                JSONObject np = new JSONObject(true);
                np.put("target", p.getIntValue("target"));
                np.put("value", p.getIntValue("target"));   // 拉满
                progress.add(np);
            }
        } else {
            JSONObject p = new JSONObject(true);
            p.put("target", 1);
            p.put("value", 1);
            progress.add(p);
        }
        node.put("progress", progress);

        missionsOfType(user, type, true).put(missionId, node);
        // 不能因为「领了一条」就把整组标完成：
        //   MAIN/SUB 需要组内全部子任务 state == 3 才置 1；
        //   GUIDE 组的 1 只能由 confirmMissionGroup 领完阶段大奖后写入
        syncMissionGroupFlag(user, missionId);
    }

    /**
     * 按组内实际完成情况同步 missionGroups[groupId] 标记。
     * 原来 setClaimed 直接 markGroup(..., 1)，会让「领完 sub_7 就把 sub_g_2 标完成」，
     * 阶段大奖与幽灵红点问题都由此而来。
     */
    private static void syncMissionGroupFlag(JSONObject user, String missionId) {
        JSONObject e = entry(missionId);
        if (e == null) {
            return;
        }
        String groupId = e.getString("missionGroup");
        if (groupId == null || groupId.isEmpty()) {
            return;
        }
        JSONObject groupDef = groupNode(groupId);
        String groupType = groupDef == null ? null : groupDef.getString("type");
        if ("GUIDE".equals(groupType)) {
            return;                          // 见习阶段组：等 confirmMissionGroup
        }
        if (isGroupComplete(user, groupId)) {
            JSONObject root = missionRoot(user);
            JSONObject groups = root.getJSONObject("missionGroups");
            if (groups == null) {
                groups = new JSONObject(true);
                root.put("missionGroups", groups);
            }
            groups.put(groupId, 1);
        }
    }


    /** MAIN 组串行序号（main_k → k），用于判断「越级通关」 */
    private static int mainOrderOf(String missionId) {
        if (missionId == null || !missionId.startsWith("main_")) {
            return -1;
        }
        try {
            return Integer.parseInt(missionId.substring("main_".length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static boolean progressFull(JSONObject node) {
        if (node == null) {
            return false;
        }
        JSONArray progress = node.getJSONArray("progress");
        if (progress == null || progress.isEmpty()) {
            return false;
        }
        for (int i = 0; i < progress.size(); i++) {
            JSONObject p = progress.getJSONObject(i);
            if (p.getIntValue("value") < p.getIntValue("target")) {
                return false;
            }
        }
        return true;
    }

    /**
     * 存档自愈：历史 bug 下玩家可能「领了 main_7 而 main_6 还卡在 state=2(1/1)」，
     * 客户端外层红点会一直统计到它（幽灵「1」气泡）。这里把被越过的已完成任务补成 state=3。
     *
     * @return 修复的任务条数
     */
    public static int healStrandedMainMissions(JSONObject user) {
        JSONObject bucket = missionsOfType(user, "MAIN", false);
        if (bucket == null || bucket.isEmpty()) {
            return 0;
        }
        int maxReached = -1;
        for (String id : bucket.keySet()) {
            JSONObject node = bucket.getJSONObject(id);
            if (node != null && node.getIntValue("state") == 3) {
                maxReached = Math.max(maxReached, mainOrderOf(id));
            }
        }
        if (maxReached < 0) {
            return 0;
        }
        int healed = 0;
        for (String id : new ArrayList<>(bucket.keySet())) {
            int order = mainOrderOf(id);
            JSONObject node = bucket.getJSONObject(id);
            if (node == null || order < 0 || order >= maxReached) {
                continue;
            }
            if (node.getIntValue("state") == 2 && progressFull(node)) {
                node.put("state", 3);
                healed++;
            }
        }
        if (healed > 0) {
            ArknightsApplication.LOGGER.info("[mission] 自愈越级遗留主线任务 {} 条（max={}）",
                    healed, maxReached);
        }
        return healed;
    }

    /**
     * 修复 missionGroups 标记：MAIN/SUB 组按「组内是否全部 state==3」重算；
     * GUIDE 组不动（它的 1 只由 confirmMissionGroup 写）。
     *
     * @return 被修正的组数
     */
    public static int repairMissionGroups(JSONObject user) {
        JSONObject root = missionRoot(user);
        JSONObject groups = root.getJSONObject("missionGroups");
        if (groups == null) {
            return 0;
        }
        JSONObject tableGroups = table().getJSONObject("missionGroups");
        if (tableGroups == null) {
            return 0;
        }
        int fixed = 0;
        for (String groupId : new ArrayList<>(tableGroups.keySet())) {
            JSONObject def = tableGroups.getJSONObject(groupId);
            String groupType = def == null ? null : def.getString("type");
            if ("GUIDE".equals(groupType)) {
                continue;
            }
            boolean complete = isGroupComplete(user, groupId);
            int flag = groups.getIntValue(groupId);
            int want = complete ? 1 : 0;
            if (flag != want) {
                groups.put(groupId, want);
                fixed++;
            }
        }
        if (fixed > 0) {
            ArknightsApplication.LOGGER.info("[mission] 修复任务组标记 {} 个", fixed);
        }
        return fixed;
    }

    public static int repairClaimedMissions(JSONObject user) {
        JSONObject root = user.getJSONObject("mission");
        if (root == null) {
            return 0;
        }
        JSONObject missions = root.getJSONObject("missions");
        if (missions == null) {
            return 0;
        }
        int fixed = 0;
        for (String type : missions.keySet()) {
            JSONObject bucket = missions.getJSONObject(type);
            if (bucket == null) {
                continue;
            }
            for (String id : new ArrayList<>(bucket.keySet())) {
                JSONObject node = bucket.getJSONObject(id);
                if (node == null || node.getIntValue("state") != 3) {
                    continue;
                }
                JSONArray progress = node.getJSONArray("progress");
                if (progress != null && !progress.isEmpty()) {
                    continue;
                }
                JSONObject p = new JSONObject(true);
                p.put("target", 1);
                p.put("value", 1);
                JSONArray arr = new JSONArray();
                arr.add(p);
                node.put("progress", arr);
                fixed++;
            }
        }
        if (fixed > 0) {
            ArknightsApplication.LOGGER.info("[MissionHelper] 修复 {} 条已领取任务缺失的 progress", fixed);
        }
        return fixed;
    }

    public static void setState(JSONObject user, String missionId, int state) {
        String type = typeOf(missionId);
        if (type == null) {
            type = "SUB";
        }
        JSONObject node = new JSONObject(true);
        node.put("state", state);
        JSONObject p = new JSONObject(true);
        p.put("target", 1);
        p.put("value", 0);
        JSONArray progress = new JSONArray();
        progress.add(p);
        node.put("progress", progress);
        missionsOfType(user, type, true).put(missionId, node);
    }

    public static void ensureSubMissionGroup(JSONObject user, String groupId) {
        JSONObject missions = table().getJSONObject("missions");
        if (missions == null || groupId == null) {
            return;
        }
        List<String> ids = new ArrayList<>();
        for (String id : missions.keySet()) {
            JSONObject e = missions.getJSONObject(id);
            if (e != null && "SUB".equals(e.getString("type")) && groupId.equals(e.getString("missionGroup"))) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        ids.sort((a, b) -> {
            int na = suffixOf(a);
            int nb = suffixOf(b);
            return na != nb ? Integer.compare(na, nb) : a.compareTo(b);
        });

        JSONObject bucket = missionsOfType(user, "SUB", true);
        boolean firstActivated = false;
        for (String id : ids) {
            JSONObject existing = bucket.getJSONObject(id);
            if (existing != null) {
                if (existing.getIntValue("state") >= 2) {
                    firstActivated = true;
                }
                continue;
            }
            if (!firstActivated) {
                setState(user, id, 2);
                firstActivated = true;
            } else {
                setState(user, id, 1);
            }
        }
        markGroup(user, ids.get(0), 0);
        ArknightsApplication.LOGGER.info("[MissionHelper] 初始化新手任务组 {}: {}", groupId, ids);
    }

    public static void ensureNewbieSubMissions(JSONObject user) {
        JSONObject sub = missionsOfType(user, "SUB", false);
        if (sub != null && !sub.isEmpty()) {
            return;
        }
        ensureSubMissionGroup(user, "sub_g_1");
    }

    private static Map<String, List<String>> SUB_GROUPS;

    private static synchronized Map<String, List<String>> subGroups() {
        if (SUB_GROUPS == null) {
            Map<String, List<String>> map = new HashMap<>();
            JSONObject missions = table().getJSONObject("missions");
            if (missions != null) {
                for (String id : missions.keySet()) {
                    JSONObject e = missions.getJSONObject(id);
                    if (e == null || !"SUB".equals(e.getString("type"))) {
                        continue;
                    }
                    String g = e.getString("missionGroup");
                    if (g == null) {
                        g = "(none)";
                    }
                    map.computeIfAbsent(g, k -> new ArrayList<>()).add(id);
                }
                for (List<String> list : map.values()) {
                    list.sort((a, b) -> {
                        int na = suffixOf(a);
                        int nb = suffixOf(b);
                        return na != nb ? Integer.compare(na, nb) : a.compareTo(b);
                    });
                }
            }
            SUB_GROUPS = map;
            ArknightsApplication.LOGGER.info("[MissionHelper] SUB 组共 {} 个", map.size());
        }
        return SUB_GROUPS;
    }

    public static JSONArray unlockSubGroups(JSONObject user) {
        JSONArray created = new JSONArray();

        for (Map.Entry<String, List<String>> groupEntry : subGroups().entrySet()) {
            String group = groupEntry.getKey();
            List<String> ids = groupEntry.getValue();
            if (ids == null || ids.isEmpty()) {
                continue;
            }

            String headId = ids.get(0);

            // 组已存在 → 跳过（每轮重新取，因为上一轮可能刚创建了 SUB 桶）
            JSONObject bucket = missionsOfType(user, "SUB", false);
            if (bucket != null && bucket.containsKey(headId)) {
                continue;
            }

            JSONObject head = entry(headId);
            if (head == null) {
                continue;
            }

            String cond = head.getString("unlockCondition");
            JSONArray pre = head.getJSONArray("preMissionIds");
            boolean gated = (cond != null) || (pre != null && !pre.isEmpty());
            if (!gated) {
                continue;   // 无门槛组交给别处触发
            }
            if (!isUnlocked(user, headId)) {
                continue;
            }

            ensureSubMissionGroup(user, group);
            refreshMission(user, headId);
            created.add(group);
            ArknightsApplication.LOGGER.info("[MissionHelper] 解锁 SUB 组 {}（{} {}）",
                    group, cond, head.getJSONArray("unlockParam"));
        }
        return created;
    }

    public static void syncSubMissions(JSONObject user) {
        ensureNewbieSubMissions(user);
        unlockSubGroups(user);
    }

    private static void markGroup(JSONObject user, String missionId, int value) {
        JSONObject root = missionRoot(user);
        JSONObject groups = root.getJSONObject("missionGroups");
        if (groups == null) {
            groups = new JSONObject(true);
            root.put("missionGroups", groups);
        }
        JSONObject e = entry(missionId);
        String group = (e == null || e.getString("missionGroup") == null) ? missionId : e.getString("missionGroup");
        groups.put(group, value);
    }

    public static String nextMissionId(JSONObject user, String missionId) {
        if (missionId == null) {
            return null;
        }
        JSONObject e = entry(missionId);
        String type = e == null ? null : e.getString("type");

        // 1) 表里若显式给了 nextMissionIds，优先用
        if (e != null) {
            JSONArray explicit = e.getJSONArray("nextMissionIds");
            if (explicit != null && !explicit.isEmpty()) {
                String id = explicit.getString(0);
                return isUnlocked(user, id) ? id : null;
            }
        }

        // 2) 数字后缀 +1
        int us = missionId.lastIndexOf('_');
        if (us < 0) {
            return null;
        }
        String prefix = missionId.substring(0, us + 1);
        int n;
        try {
            n = Integer.parseInt(missionId.substring(us + 1));
        } catch (NumberFormatException ex) {
            return null;
        }
        String candidate = prefix + (n + 1);
        JSONObject ce = entry(candidate);
        if (ce == null) {
            return null;
        }
        if (type != null && !type.equals(ce.getString("type"))) {
            return null;
        }
        if (stateOf(user, candidate) == 3) {
            return null;   // 已领取
        }
        return isUnlocked(user, candidate) ? candidate : null;
    }

    public static String firstUnlockedUnclaimed(JSONObject user, String type) {
        JSONObject missions = table().getJSONObject("missions");
        if (missions == null) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        for (String id : missions.keySet()) {
            JSONObject e = missions.getJSONObject(id);
            if (e != null && type.equals(e.getString("type"))) {
                ids.add(id);
            }
        }
        ids.sort((a, b) -> {
            int na = suffixOf(a);
            int nb = suffixOf(b);
            return na != nb ? Integer.compare(na, nb) : a.compareTo(b);
        });
        for (String id : ids) {
            if (stateOf(user, id) == 3) {
                continue;
            }
            if (isUnlocked(user, id)) {
                return id;
            }
        }
        return null;
    }

    private static int suffixOf(String id) {
        int us = id.lastIndexOf('_');
        if (us < 0) {
            return Integer.MAX_VALUE;
        }
        try {
            return Integer.parseInt(id.substring(us + 1));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    public static JSONArray grantRewards(JSONObject user, String missionId) {
        JSONArray items = new JSONArray();
        JSONObject e = entry(missionId);
        if (e == null) {
            return items;
        }
        JSONArray rewards = e.getJSONArray("rewards");
        if (rewards == null) {
            return items;
        }

        JSONObject inventory = user.getJSONObject("inventory");
        JSONObject status = user.getJSONObject("status");

        for (int i = 0; i < rewards.size(); i++) {
            JSONObject r = rewards.getJSONObject(i);
            grantOneReward(r, user, items);
        }
        return items;
    }

    /**
     * 活动代币入账：{@code user.activity.<活动类型>.<actId>.coin}（与 templateShop 读取路径一致）。
     * 物品 id 形如 {@code act56side_token_gift} → actId = 前缀到 {@code _token} 之前。
     */
    static boolean grantActivityCoin(JSONObject user, String itemId, int count) {
        if (user == null || itemId == null) {
            return false;
        }
        int idx = itemId.indexOf("_token");
        String actId = idx > 0 ? itemId.substring(0, idx) : null;
        if (actId == null || !actId.startsWith("act")) {
            // 前缀规则覆盖不到的非前缀代币（44 个）：用 activity_table.activityItems 反查
            actId = activityActIdOfItem(itemId);
        }
        if (actId == null || actId.isEmpty()) {
            return false;
        }
        JSONObject activity = user.getJSONObject("activity");
        if (activity == null) {
            return false;
        }
        for (String actType : activity.keySet()) {
            JSONObject bucket = activity.getJSONObject(actType);
            if (bucket == null) {
                continue;
            }
            JSONObject act = bucket.getJSONObject(actId);
            if (act == null) {
                continue;
            }
            act.put("coin", act.getIntValue("coin") + count);
            return true;
        }
        return false;
    }

    private static void grantOneReward(JSONObject r, JSONObject user, JSONArray items) {
        String type = r.getString("type");
        String id = r.getString("id");
        int count = r.getIntValue("count");
        JSONObject status = user.getJSONObject("status");
        JSONObject inventory = user.getJSONObject("inventory");

        // 见习笔记：不进背包，直接累计到 V3 里程碑积分
        if ("OPEN_SERVER_CREDIT".equals(type)) {
            JSONObject v3 = user.getJSONObject("openServerV3");
            if (v3 == null) {
                v3 = new JSONObject(true);
                user.put("openServerV3", v3);
            }
            JSONObject missionNode = v3.getJSONObject("mission");
            if (missionNode == null) {
                missionNode = new JSONObject(true);
                v3.put("mission", missionNode);
            }
            JSONObject milestone = missionNode.getJSONObject("milestone");
            if (milestone == null) {
                milestone = new JSONObject(true);
                milestone.put("groupId", "new_bp_g_1");
                milestone.put("point", 0);
                milestone.put("got", new JSONArray());
                missionNode.put("milestone", milestone);
            }
            milestone.put("point", milestone.getIntValue("point") + count);
            JSONObject shown = new JSONObject(true);
            shown.put("type", type);
            shown.put("id", id);
            shown.put("count", count);
            items.add(shown);
            ArknightsApplication.LOGGER.info("[MissionHelper] 见习笔记 +{} → V3 积分 {}", count,
                    milestone.getIntValue("point"));
            return;
        }

        // 物资补给箱：展开内容物
        if ("ITEM_PACK".equals(type)) {
            JSONObject pack = itemPackInfos() == null ? null : itemPackInfos().getJSONObject(id);
            JSONArray content = pack == null ? null : pack.getJSONArray("content");
            if (content != null) {
                for (int t = 0; t < Math.max(1, count); t++) {
                    for (int i = 0; i < content.size(); i++) {
                        grantOneReward(content.getJSONObject(i), user, items);
                    }
                }
                return;
            }
            ArknightsApplication.LOGGER.warn("[MissionHelper] 未知礼包 {}", id);
            return;
        }

        // 干员：交给 processArray（T==7 会往 items 里塞 charGet）
        if ("CHAR".equals(type)) {
            JSONObject grant = new JSONObject(true);
            grant.put("type", type);
            grant.put("id", id);
            grant.put("count", count);
            com.hypergryph.arknights.core.work.processArray.handleUserDataChange(grant, user, 0L, -1, items);
            return;
        }

        JSONObject item = new JSONObject(true);
        item.put("type", type);
        item.put("id", id);
        item.put("count", count);
        items.add(item);



        if ("GOLD".equals(type)) {
            status.put("gold", status.getLongValue("gold") + count);
        } else if ("DIAMOND".equals(type) || "DIAMOND_SHD".equals(type)) {
            status.put("diamondShard", status.getIntValue("diamondShard") + count);
        } else if ("TKT_RECRUIT".equals(type)) {
            status.put("recruitLicense", status.getIntValue("recruitLicense") + count);
        } else if ("TKT_GACHA".equals(type)) {
            status.put("gachaTicket", status.getIntValue("gachaTicket") + count);
        } else if ("TKT_GACHA_10".equals(type)) {
            status.put("tenGachaTicket", status.getIntValue("tenGachaTicket") + count);
        } else if ("TKT_INST_FIN".equals(type)) {
            status.put("instantFinishTicket", status.getIntValue("instantFinishTicket") + count);
        } else if ("LGG_SHD".equals(type)) {
            status.put("lggShard", status.getIntValue("lggShard") + count);
        } else if ("SOCIAL_PT".equals(type)) {
            status.put("socialPoint", status.getIntValue("socialPoint") + count);
        } else if ("CHAR_SKIN".equals(type)) {
            // 皮肤进 skin 节点，不进背包
            JSONObject skin = user.getJSONObject("skin");
            if (skin == null) {
                skin = new JSONObject(true);
                user.put("skin", skin);
            }
            JSONObject owned = skin.getJSONObject("characterSkins");
            if (owned == null) {
                owned = new JSONObject(true);
                skin.put("characterSkins", owned);
            }
            owned.put(id, 1);
            JSONObject ts = skin.getJSONObject("skinTs");
            if (ts == null) {
                ts = new JSONObject(true);
                skin.put("skinTs", ts);
            }
            ts.put(id, System.currentTimeMillis() / 1000L);
        } else if ("FURN".equals(type)) {
            // 家具进基建家具表
            JSONObject building = user.getJSONObject("building");
            if (building != null) {
                JSONObject furniture = building.getJSONObject("furniture");
                if (furniture == null) {
                    furniture = new JSONObject(true);
                    building.put("furniture", furniture);
                }
                JSONObject node = furniture.getJSONObject(id);
                if (node == null) {
                    node = new JSONObject(true);
                    node.put("count", 0);
                    node.put("inUse", 0);
                    furniture.put(id, node);
                }
                node.put("count", node.getIntValue("count") + count);
            }
        } else if ("ACTIVITY_ITEM".equals(type)) {
            // 活动商店代币：必须落到 user.activity.<类型>.<actId>.coin，
            // 原来会掉进通用 inventory，导致活动商店显示 0 代币
            if (!grantActivityCoin(user, id, count)) {
                ArknightsApplication.LOGGER.warn("[MissionHelper] 活动代币找不到活动节点: {}", id);
            }
        } else if ("NONE".equals(type)) {
            // 空占位奖励（活动表里有 NONE 条目），忽略
        } else {
            if (inventory == null) {
                inventory = new JSONObject(true);
                user.put("inventory", inventory);
            }
            inventory.put(id, inventory.getIntValue(id) + count);
        }
    }

    private static JSONObject ITEM_PACK_INFOS;

    private static synchronized JSONObject itemPackInfos() {
        if (ITEM_PACK_INFOS == null) {
            String path = System.getProperty("user.dir") + "/data/excel/item_table.json";
            try {
                JSONObject itemTable = JSONObject.parseObject(
                        new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                                java.nio.charset.StandardCharsets.UTF_8));
                ITEM_PACK_INFOS = itemTable.getJSONObject("itemPackInfos");
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[MissionHelper] 读取 item_table.json 失败", e);
            }
            if (ITEM_PACK_INFOS == null) {
                ITEM_PACK_INFOS = new JSONObject(true);
            }
        }
        return ITEM_PACK_INFOS;
    }

    /**
     * 自愈：确保玩家存档里有 V3 见习任务（GUIDE_V3）与里程碑积分节点。
     * 这些任务的条件在表里只有文字描述（没有 template/param），私服按「可直接完成」处理，
     * 领奖后会通过 OPEN_SERVER_CREDIT 累加里程碑积分。
     */
    
    /** activity_table.activityItems 的反转索引：itemId → actId（169 组） */
    private static JSONObject ACTIVITY_ITEM_TO_ACT;

    private static synchronized void loadActivityItemIndex() {
        if (ACTIVITY_ITEM_TO_ACT != null) {
            return;
        }
        ACTIVITY_ITEM_TO_ACT = new JSONObject(true);
        String path = System.getProperty("user.dir") + "/data/excel/activity_table.json";
        try {
            JSONObject table = JSONObject.parseObject(
                    new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                            java.nio.charset.StandardCharsets.UTF_8));
            // 结构：activityItems = { actId: [itemId, ...] }
            JSONObject items = table == null ? null : table.getJSONObject("activityItems");
            if (items != null) {
                for (String actId : items.keySet()) {
                    JSONArray list = items.getJSONArray(actId);
                    if (list == null) {
                        continue;
                    }
                    for (int i = 0; i < list.size(); i++) {
                        String itemId = list.getString(i);
                        if (itemId != null && !itemId.isEmpty()) {
                            ACTIVITY_ITEM_TO_ACT.put(itemId, actId);
                        }
                    }
                }
            }
            ArknightsApplication.LOGGER.info("[MissionHelper] 活动代币反查索引 {} 条", ACTIVITY_ITEM_TO_ACT.size());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MissionHelper] 读取 activityItems 失败: {}", e.toString());
        }
    }

    /**
     * ACTIVITY_ITEM 代币 id → actId 反查（前缀规则覆盖不到的非前缀代币）。
     * 数据源：activity_table.activityItems（{actId: [itemId...]}，已反转）。
     */
    private static String activityActIdOfItem(String itemId) {
        if (itemId == null) {
            return null;
        }
        loadActivityItemIndex();
        return ACTIVITY_ITEM_TO_ACT.getString(itemId);
    }

public static boolean ensureGuideV3(JSONObject user) {
        if (user == null) {
            return false;
        }
        JSONObject root = user.getJSONObject("mission");
        if (root == null) {
            root = new JSONObject(true);
            user.put("mission", root);
        }
        JSONObject missions = root.getJSONObject("missions");
        if (missions == null) {
            missions = new JSONObject(true);
            root.put("missions", missions);
        }
        JSONObject bucket = missions.getJSONObject("GUIDE_V3");
        boolean changed = false;
        if (bucket == null) {
            bucket = new JSONObject(true);
            missions.put("GUIDE_V3", bucket);
            changed = true;
        }
        JSONObject data = openServerMissions();
        for (String id : data.keySet()) {
            if (bucket.containsKey(id)) {
                continue;
            }
            JSONObject node = new JSONObject(true);
            node.put("state", 1);            // 先按未解锁建，随后 refreshGuideV3 按条件解锁
            JSONArray progress = new JSONArray();
            JSONObject p = new JSONObject(true);
            p.put("target", 1);
            p.put("value", 0);
            progress.add(p);
            node.put("progress", progress);
            bucket.put(id, node);
            changed = true;
        }
        // 里程碑积分节点
        JSONObject v3 = user.getJSONObject("openServerV3");
        if (v3 == null) {
            v3 = new JSONObject(true);
            user.put("openServerV3", v3);
            changed = true;
        }
        JSONObject missionNode = v3.getJSONObject("mission");
        if (missionNode == null) {
            missionNode = new JSONObject(true);
            v3.put("mission", missionNode);
            changed = true;
        }
        JSONObject milestone = missionNode.getJSONObject("milestone");
        if (milestone == null) {
            milestone = new JSONObject(true);
            milestone.put("groupId", "new_bp_g_1");
            milestone.put("point", 0);
            milestone.put("got", new JSONArray());
            missionNode.put("milestone", milestone);
            changed = true;
        }
        JSONObject checkIn = v3.getJSONObject("checkIn");
        if (checkIn == null) {
            checkIn = new JSONObject(true);
            checkIn.put("groupId", "new_login_g_1");
            checkIn.put("history", new JSONArray());
            v3.put("checkIn", checkIn);
            changed = true;
        }
        if (checkIn.getString("groupId") == null || checkIn.getString("groupId").isEmpty()) {
            checkIn.put("groupId", "new_login_g_1");
            changed = true;
        }
        JSONArray historyArr = checkIn.getJSONArray("history");
        if (historyArr == null) {
            historyArr = new JSONArray();
            checkIn.put("history", historyArr);
            changed = true;
        }
        // 补齐时给「第 1 天可领」的初始状态（history: 0=已领, 1=未领）
        if (historyArr.isEmpty()) {
            historyArr.add(1);
            changed = true;
        }
        if (v3.getJSONObject("fullOpen") == null) {
            JSONObject fo = new JSONObject(true);
            fo.put("today", false);
            fo.put("remain", 0);
            v3.put("fullOpen", fo);
            changed = true;
        }
        JSONObject missionGroups = root.getJSONObject("missionGroups");
        if (missionGroups == null) {
            missionGroups = new JSONObject(true);
            root.put("missionGroups", missionGroups);
            changed = true;
        }
        if (!missionGroups.containsKey("newguide_g_1") || missionGroups.getIntValue("newguide_g_1") != 1) {
            missionGroups.put("newguide_g_1", 1);
            changed = true;
        }
        // 清掉历史遗留的 newguide_g_2..6 = 0（客户端里这些阶段应当「不存在」，而不是 0）
        for (String stale : new String[]{"newguide_g_2", "newguide_g_3", "newguide_g_4",
                "newguide_g_5", "newguide_g_6"}) {
            if (missionGroups.containsKey(stale) && missionGroups.getIntValue(stale) == 0) {
                missionGroups.remove(stale);
                changed = true;
            }
        }
        if (refreshGuideV3(user)) {
            changed = true;
        }
        return changed;
    }

    public static JSONObject claimAndAdvance(JSONObject user, String missionId) {
        setClaimed(user, missionId);
        JSONArray items = grantRewards(user, missionId);

        String next = nextMissionId(user, missionId);
        if (next != null) {
            // 官服行为：下一个任务变「进行中」，progress=[{target:1, value:0}]
            setInProgress(user, next);
            // 若该任务的达成条件此刻已满足（比如关卡早就打过），立即推进到可领取
            refreshMission(user, next);
        }

        // 领取主线任务时按官服初始化「新手任务」SUB（haveSubMissionToUnlock）
        JSONObject claimedEntry = entry(missionId);
        if (claimedEntry != null && claimedEntry.getBooleanValue("haveSubMissionToUnlock")) {
            syncSubMissions(user);
        }

        JSONObject out = new JSONObject(true);
        out.put("claimed", missionId);
        out.put("next", next);
        out.put("items", items);
        return out;
    }

    public static int evaluateValue(JSONObject user, JSONObject entry) {
        if (entry == null) {
            return -1;
        }
        String template = entry.getString("template");
        JSONArray param = entry.getJSONArray("param");
        if (template == null || param == null) {
            return -1;
        }

        // CompleteMainStage 在 mission_table 里有 2 参数（["1","main_00-01"]，38 条）
        // 与 3 参数（["1","main_00-01","1"]，34 条）两种，长度门槛必须按 2 判，
        // 否则那 38 条任务永远返回 0
        if ("CompleteMainStage".equals(template) && param.size() >= 2) {
            String stageId = param.getString(1);
            int target = param.size() >= 3 ? intOrDefault(param.getString(2), 1) : 1;
            return Math.min(stageCompleteTimes(user, stageId), Math.max(1, target));
        }

        if ("CompleteAnyStage".equals(template) && param.size() >= 3) {
            // param = [_, "stageA^stageB^...", 需要的通关评价]
            // 评价 2 = 通关，3 = 三星通关（如「在资源收集中以3星评价完成…」）。
            // 达成条件：列表里任意一关达到该评价即可（客户端显示 0/1）。
            String joined = param.getString(1);
            int needState = intOrDefault(param.getString(2), 2);
            if (needState > 3) {
                needState = 3;
            }
            if (joined != null) {
                for (String s : joined.split("\\^")) {
                    if (stageStateOf(user, s) >= needState) {
                        return 1;
                    }
                }
            }
            return 0;
        }

        // 活动关卡累计通关（1214 条）：param = [0, "stageA^stageB#f#^…", 需要次数]
        if ("CompleteStageAct".equals(template) && param.size() >= 3) {
            String joined = param.getString(1);
            int need = Math.max(1, intOrDefault(param.getString(2), 1));
            int total = 0;
            if (joined != null) {
                for (String raw : joined.split("\\^")) {
                    String sid = raw.replace("#f#", "").trim();
                    if (!sid.isEmpty()) {
                        total += stageCompleteTimes(user, sid);
                    }
                }
            }
            return Math.min(total, need);
        }

        if ("HasChar".equals(template) && param.size() >= 5) {
            // param = [_, 需要数量, ?, 需要的等级, 需要的星级, 职业(ALL=不限)]
            // 例：将任意一个3星干员提升到10级 → [0,1,0,10,3,ALL]
            int needCount = Math.max(1, intOrDefault(param.getString(1), 1));
            int needLevel = intOrDefault(param.getString(3), 1);
            int needRarity = intOrDefault(param.getString(4), 0);
            String profession = param.size() > 5 ? param.getString(5) : "ALL";
            JSONObject chars = user.getJSONObject("troop") == null ? null : user.getJSONObject("troop").getJSONObject("chars");
            if (chars == null) {
                return 0;
            }
            int matched = 0;
            for (String key : chars.keySet()) {
                JSONObject c = chars.getJSONObject(key);
                if (c == null || c.getIntValue("level") < needLevel) {
                    continue;
                }
                String charId = c.getString("charId");
                JSONObject cfg = ArknightsApplication.characterJson.getJSONObject(charId);
                if (cfg == null) {
                    continue;
                }
                int rarity = rarityOf(cfg.getString("rarity"));
                // 指定星级时必须精确匹配（原来用 rarity < needRarity，
                // 会让「拥有 1 名 3 星干员」被 6 星干员满足）
                if (needRarity > 0 && rarity != needRarity) {
                    continue;
                }
                if (profession != null && !"ALL".equals(profession)
                        && !profession.equals(cfg.getString("profession"))) {
                    continue;
                }
                matched++;
                if (matched >= needCount) {
                    return 1;
                }
            }
            return 0;
        }

        if ("HasRoom".equals(template) && param.size() >= 4) {
            int needLevel = intOrDefault(param.getString(2), 1);
            String roomType = param.getString(3);
            JSONObject slots = user.getJSONObject("building").getJSONObject("roomSlots");
            for (String slotId : slots.keySet()) {
                JSONObject slot = slots.getJSONObject(slotId);
                if (roomType.equals(slot.getString("roomId"))
                        && slot.getIntValue("level") >= needLevel
                        && slot.getIntValue("state") == 2) {
                    return 1;
                }
            }
            return 0;
        }

        // ---- 以下为状态达标型模板（param[0]=="1"），由状态评估而非事件累加 ----
        String p0 = param.getString(0);

        if ("CompleteStage".equals(template) && param.size() >= 3) {
            String stageId = param.getString(1);
            int need = intOrDefault(param.getString(2), 1);
            return Math.min(stageCompleteTimes(user, stageId), need);
        }

        if ("UpgradePlayer".equals(template) && param.size() >= 2) {
            int need = intOrDefault(param.getString(1), 1);
            JSONObject status = user.getJSONObject("status");
            int level = status == null ? 0 : status.getIntValue("level");
            return Math.min(level, need);
        }

        if ("CharIntimacy".equals(template) && param.size() >= 3) {
            int needCount = Math.max(1, intOrDefault(param.getString(1), 1));
            int needPercent = intOrDefault(param.getString(2), 1);
            JSONObject chars = user.getJSONObject("troop") == null ? null
                    : user.getJSONObject("troop").getJSONObject("chars");
            if (chars == null) {
                return 0;
            }
            int matched = 0;
            for (String key : chars.keySet()) {
                JSONObject c = chars.getJSONObject(key);
                if (c != null && favorPercentOf(c) >= needPercent) {
                    matched++;
                }
            }
            return matched >= needCount ? 1 : 0;
        }

        if ("UpgradeChar".equals(template) && "1".equals(p0) && param.size() >= 4) {
            int needCount = Math.max(1, intOrDefault(param.getString(1), 1));
            int needLevel = intOrDefault(param.getString(3), 1);
            return countChars(user, c -> c.getIntValue("level") >= needLevel
                    || c.getIntValue("evolvePhase") >= 1, needCount);
        }

        if ("EvolveChar".equals(template) && "1".equals(p0) && param.size() >= 3) {
            int needCount = Math.max(1, intOrDefault(param.getString(1), 1));
            int needPhase = intOrDefault(param.getString(2), 1);
            return countChars(user, c -> c.getIntValue("evolvePhase") >= needPhase, needCount);
        }

        if ("BoostPotential".equals(template) && "1".equals(p0) && param.size() >= 3) {
            int needCount = Math.max(1, intOrDefault(param.getString(1), 1));
            // 配置里潜能是 1 基（2 = 潜能2），存档 potentialRank 是 0 基
            int needRank = Math.max(0, intOrDefault(param.getString(2), 1) - 1);
            return countChars(user, c -> c.getIntValue("potentialRank") >= needRank, needCount);
        }

        if ("UpgradeSkill".equals(template) && "1".equals(p0) && param.size() >= 2) {
            int need = intOrDefault(param.getString(1), 1);
            return countChars(user, c -> c.getIntValue("mainSkillLvl") >= need, 1);
        }

        if ("UpgradeSpecialization".equals(template) && "1".equals(p0) && param.size() >= 2) {
            int need = intOrDefault(param.getString(1), 1);
            return countChars(user, c -> maxSpecializeLevel(c) >= need, 1);
        }

        if ("DiyComfort".equals(template) && param.size() >= 2) {
            JSONObject dorms = user.getJSONObject("building") == null ? null
                    : user.getJSONObject("building").getJSONObject("rooms");
            dorms = dorms == null ? null : dorms.getJSONObject("DORMITORY");
            int total = 0;
            int best = 0;
            if (dorms != null) {
                for (String k : dorms.keySet()) {
                    JSONObject node = dorms.getJSONObject(k);
                    if (node == null) {
                        continue;
                    }
                    int comfort = node.getIntValue("comfort");
                    total += comfort;
                    if (comfort > best) {
                        best = comfort;
                    }
                }
            }
            if ("1".equals(p0)) {
                // 宿舍总氛围值
                int need = intOrDefault(param.getString(1), 1);
                return Math.min(total, need);
            }
            // 单间氛围值达标数量
            int needCount = Math.max(1, intOrDefault(param.getString(1), 1));
            int needComfort = param.size() >= 3 ? intOrDefault(param.getString(2), 1) : 1;
            int matched = 0;
            if (dorms != null) {
                for (String k : dorms.keySet()) {
                    JSONObject node = dorms.getJSONObject(k);
                    if (node != null && node.getIntValue("comfort") >= needComfort) {
                        matched++;
                    }
                }
            }
            return matched >= needCount ? 1 : 0;
        }

        if ("HasEquipment".equals(template) && param.size() >= 4) {
            // param = [0, "4^5^6"(星级), "1^2^3"(模组等级), 需要数量]
            java.util.Set<Integer> rarities = parseIntSet(param.getString(1));
            java.util.Set<Integer> levels = parseIntSet(param.getString(2));
            int needCount = Math.max(1, intOrDefault(param.getString(3), 1));
            JSONObject chars = user.getJSONObject("troop") == null ? null
                    : user.getJSONObject("troop").getJSONObject("chars");
            if (chars == null) {
                return 0;
            }
            int matched = 0;
            for (String key : chars.keySet()) {
                JSONObject c = chars.getJSONObject(key);
                if (c == null) {
                    continue;
                }
                JSONObject cfg = ArknightsApplication.characterJson.getJSONObject(c.getString("charId"));
                int rarity = cfg == null ? 0 : rarityOf(cfg.getString("rarity"));
                if (!rarities.isEmpty() && !rarities.contains(rarity)) {
                    continue;
                }
                JSONObject equip = c.getJSONObject("equip");
                boolean ok = false;
                if (equip != null) {
                    for (String ek : equip.keySet()) {
                        JSONObject e = equip.getJSONObject(ek);
                        if (e == null || e.getIntValue("locked") != 0) {
                            continue;      // 未解锁
                        }
                        int lv = e.getIntValue("level");
                        if (levels.isEmpty() || levels.contains(lv)) {
                            ok = true;
                            break;
                        }
                    }
                }
                if (ok) {
                    matched++;
                    if (matched >= needCount) {
                        return 1;
                    }
                }
            }
            return 0;
        }

        // ── 设置类 / 剿灭类：#02 复查要求的最后 5 个模板 ──

        // 安排一名基建副手：building.assist 里存在 >= 0 的干员
        if ("SetBuildingAssist".equals(template)) {
            JSONObject building = user.getJSONObject("building");
            JSONArray assist = building == null ? null : building.getJSONArray("assist");
            if (assist == null) {
                return 0;
            }
            for (int i = 0; i < assist.size(); i++) {
                if (assist.getIntValue(i) >= 0) {
                    return 1;
                }
            }
            return 0;
        }

        // 好友界面支援单位页签设置助战干员：social.assistCharList 至少 needCnt 个
        if ("SetAssistCharList".equals(template)) {
            int needCnt = param.size() >= 2 ? Math.max(1, intOrDefault(param.getString(1), 1)) : 1;
            JSONObject social = user.getJSONObject("social");
            JSONArray list = social == null ? null : social.getJSONArray("assistCharList");
            int n = 0;
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    Object o = list.get(i);
                    if (o instanceof JSONObject && ((JSONObject) o).getIntValue("charInstId") > 0) {
                        n++;
                    }
                }
            }
            return Math.min(n, needCnt) >= needCnt ? 1 : 0;
        }

        // 同一编队含指定职业各一个：param[1] 形如 "PIONEER#SNIPER#MEDIC#TANK"
        if ("SquadFormation".equals(template)) {
            String joined = param.size() >= 2 ? param.getString(1) : null;
            if (joined == null || joined.isEmpty()) {
                return 0;
            }
            String[] need = joined.split("#");
            JSONObject troop = user.getJSONObject("troop");
            JSONObject squads = troop == null ? null : troop.getJSONObject("squads");
            JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
            if (squads == null || chars == null) {
                return 0;
            }
            for (String squadId : squads.keySet()) {
                JSONArray ids = squads.getJSONObject(squadId).getJSONArray("charInstIds");
                if (ids == null || ids.isEmpty()) {
                    continue;
                }
                java.util.Set<String> professions = new java.util.HashSet<>();
                for (int i = 0; i < ids.size(); i++) {
                    JSONObject c = chars.getJSONObject(String.valueOf(ids.getIntValue(i)));
                    if (c == null) {
                        continue;
                    }
                    JSONObject cfg = ArknightsApplication.characterJson == null ? null
                            : ArknightsApplication.characterJson.getJSONObject(c.getString("charId"));
                    if (cfg != null && cfg.getString("profession") != null) {
                        professions.add(cfg.getString("profession"));
                    }
                }
                boolean all = true;
                for (String p : need) {
                    if (!professions.contains(p)) {
                        all = false;
                        break;
                    }
                }
                if (all) {
                    return 1;
                }
            }
            return 0;
        }

        // 获得任意剿灭的全部进度奖励：instances[*].breakReward 已领取
        if ("CompleteBreakReward".equals(template)) {
            JSONObject campaigns = user.getJSONObject("campaignsV2");
            JSONObject inst = campaigns == null ? null : campaigns.getJSONObject("instances");
            if (inst == null) {
                return 0;
            }
            for (String stageId : inst.keySet()) {
                JSONObject node = inst.getJSONObject(stageId);
                if (node != null && node.getIntValue("breakReward") > 0) {
                    return 1;
                }
            }
            return 0;
        }

        // 完成 1 次剿灭作战：任一 instance 有歼灭记录或通关次数
        if ("CompleteCampaign".equals(template)) {
            JSONObject campaigns = user.getJSONObject("campaignsV2");
            JSONObject inst = campaigns == null ? null : campaigns.getJSONObject("instances");
            if (inst == null) {
                return 0;
            }
            for (String stageId : inst.keySet()) {
                JSONObject node = inst.getJSONObject(stageId);
                if (node != null && (node.getIntValue("maxKills") > 0
                        || node.getIntValue("completeTimes") > 0)) {
                    return 1;
                }
            }
            return 0;
        }

        return -1;
    }

    /** "1^2^3" → {1,2,3} */
    private static java.util.Set<Integer> parseIntSet(String s) {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        if (s == null || s.isEmpty()) {
            return out;
        }
        for (String part : s.split("\\^")) {
            try {
                out.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
    private static int countChars(JSONObject user, java.util.function.Predicate<JSONObject> test, int needCount) {
        JSONObject chars = user.getJSONObject("troop") == null ? null
                : user.getJSONObject("troop").getJSONObject("chars");
        if (chars == null) {
            return 0;
        }
        int matched = 0;
        for (String key : chars.keySet()) {
            JSONObject c = chars.getJSONObject(key);
            if (c != null && test.test(c)) {
                matched++;
                if (matched >= needCount) {
                    return 1;
                }
            }
        }
        return 0;
    }

    /** favorPoint → 信赖百分比（0~100，255 点 = 100%） */
    private static int favorPercentOf(JSONObject c) {
        int fp = c.getIntValue("favorPoint");
        if (fp <= 0) {
            return 0;
        }
        int percent = (int) Math.floor(fp * 100.0 / 255.0);
        return Math.min(100, percent);
    }

    /** 干员最高专精等级（兼容升变阿米娅：顶层 skills 可能为空，真实技能在 tmpl 下） */
    private static int maxSpecializeLevel(JSONObject c) {
        int best = 0;
        JSONArray skills = c.getJSONArray("skills");
        if (skills != null) {
            for (int i = 0; i < skills.size(); i++) {
                JSONObject s = skills.getJSONObject(i);
                if (s != null) {
                    best = Math.max(best, s.getIntValue("specializeLevel"));
                }
            }
        }
        JSONObject tmpl = c.getJSONObject("tmpl");
        if (tmpl != null) {
            for (String key : tmpl.keySet()) {
                JSONObject t = tmpl.getJSONObject(key);
                JSONArray ts = t == null ? null : t.getJSONArray("skills");
                if (ts != null) {
                    for (int i = 0; i < ts.size(); i++) {
                        JSONObject s = ts.getJSONObject(i);
                        if (s != null) {
                            best = Math.max(best, s.getIntValue("specializeLevel"));
                        }
                    }
                }
            }
        }
        return best;
    }

    public static boolean refreshMission(JSONObject user, String missionId) {
        JSONObject node = nodeOf(user, missionId);
        if (node == null || node.getIntValue("state") != 2) {
            return false;
        }
        JSONObject e = entry(missionId);
        int value = evaluateValue(user, e);
        if (value < 0) {
            return false;   // 模板不支持，保持原样
        }

        JSONArray progress = node.getJSONArray("progress");
        if (progress == null || progress.isEmpty()) {
            return false;
        }
        JSONObject p = progress.getJSONObject(0);
        int target = p.getIntValue("target");
        String template = e == null ? null : e.getString("template");
        if ("CompleteAnyStage".equals(template) || "HasChar".equals(template)) {
            // 这两种模板是「满足即 1」，target 归一成 1，避免历史存档里 target=3 导致永远完不成
            target = 1;
            p.put("target", 1);
        }
        p.put("value", Math.min(value, target));
        return p.getIntValue("value") >= target;
    }

    private static int stageCompleteTimes(JSONObject user, String stageId) {
        JSONObject dungeon = user.getJSONObject("dungeon");
        if (dungeon == null) {
            return 0;
        }
        JSONObject stages = dungeon.getJSONObject("stages");
        if (stages == null || !stages.containsKey(stageId)) {
            return 0;
        }
        return stages.getJSONObject(stageId).getIntValue("completeTimes");
    }

    private static int rarityOf(String rarity) {
        if (rarity == null) {
            return 0;
        }
        int idx = rarity.lastIndexOf('_');
        try {
            return Integer.parseInt(rarity.substring(idx + 1));
        } catch (Exception e) {
            return 0;
        }
    }
    private static int intOrDefault(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    public static JSONArray refreshActiveMissions(JSONObject user) {
        JSONArray became = new JSONArray();
        JSONObject root = user.getJSONObject("mission");
        if (root == null) {
            return became;
        }
        JSONObject missions = root.getJSONObject("missions");
        if (missions == null) {
            return became;
        }

        // 老存档可能没有 SUB 新手任务，导致任务页 OnStart 越界崩溃 —— 登录时补齐
        // 并按 unlockCondition 逐组解锁（sub_g_2 需 main_00-04 通关 之类）
        repairClaimedMissions(user);
        syncSubMissions(user);
        // 已解锁但卡在 state=1（未开始）的任务晋升为进行中
        promoteUnlocked(user);

        for (String type : missions.keySet()) {
            JSONObject bucket = missions.getJSONObject(type);
            if (bucket == null) {
                continue;
            }
            // 先收集，避免边遍历边改
            List<String> ids = new ArrayList<>(bucket.keySet());
            for (String id : ids) {
                JSONObject node = bucket.getJSONObject(id);
                if (node == null || node.getIntValue("state") != 2) {
                    continue;
                }
                if (!isUnlocked(user, id)) {
                    continue;
                }
                if (refreshMission(user, id)) {
                    became.add(id);
                }
            }
        }
        return became;
    }

    /**
     * 带战斗上下文的重载（#06 要求）：统一处理通关 / 星级 / 演习 / 代理指挥四类模板。
     *
     * @param completeState 本次评价（2 = 通关，3 = 三星）
     * @param isPractice    演习
     * @param isReplay      代理指挥
     */
    public static JSONArray onStageCleared(JSONObject user, String stageId, int completeTimes,
                                           int completeState, boolean isPractice, boolean isReplay) {
        // 演习不推进正式关卡任务（官方语义），必须在调用 3 参版本之前返回
        if (isPractice) {
            return new JSONArray();
        }
        JSONArray touched = onStageCleared(user, stageId, completeTimes);
        // 代理指挥通关
        if (isReplay) {
            mergeTouched(touched, addProgress(user, "StageWithReplay", 1));
        }
        // CompleteStage 的 p0 约定：2 = 通关、3 = 三星、4 = 演习
        String p0 = completeState >= 3 ? "3" : "2";
        mergeTouched(touched, addProgressFiltered(user, "CompleteStage", p0, stageId, 1));
        if (completeState >= 3) {
            mergeTouched(touched, addProgressFiltered(user, "CompleteStage", "2", stageId, 1));
        }
        return touched;
    }

    private static void mergeTouched(JSONArray target, JSONArray more) {
        if (target == null || more == null) {
            return;
        }
        for (int i = 0; i < more.size(); i++) {
            String id = more.getString(i);
            if (id != null && !target.contains(id)) {
                target.add(id);
            }
        }
    }

    public static JSONArray onStageCleared(JSONObject user, String stageId, int completeTimes) {
        JSONArray touched = new JSONArray();
        JSONObject missions = table().getJSONObject("missions");
        if (missions == null || stageId == null) {
            return touched;
        }

        for (String missionId : missions.keySet()) {
            JSONObject e = missions.getJSONObject(missionId);
            if (e == null) {
                continue;
            }
            String template = e.getString("template");
            JSONArray param = e.getJSONArray("param");
            if (param == null || param.size() < 3) {
                continue;
            }

            boolean hit = false;
            if ("CompleteMainStage".equals(template)) {
                hit = stageId.equals(param.getString(1));
            } else if ("CompleteAnyStage".equals(template)) {
                String joined = param.getString(1);
                if (joined != null) {
                    for (String s : joined.split("\\^")) {
                        if (stageId.equals(s)) {
                            hit = true;
                            break;
                        }
                    }
                }
            } else {
                continue;
            }
            if (!hit) {
                continue;
            }

            if (stateOf(user, missionId) == 3) {
                continue;   // 已领取
            }
            if (!isUnlocked(user, missionId)) {
                continue;   // 解锁条件未满足
            }

            int target;
            try {
                target = Integer.parseInt(param.getString(2));
            } catch (Exception ex) {
                target = 1;
            }
            int value = Math.min(completeTimes, target);
            setProgress(user, missionId, target, value);
            if (value >= target) {
                touched.add(missionId);
                ArknightsApplication.LOGGER.info("[MissionHelper] {} 达成（{} {}/{}）", missionId, stageId, value, target);
            }
        }

        // 活动关卡累计通关：本关在 param[1] 列表里就重算一次（CompleteStageAct）
        for (String missionId : missions.keySet()) {
            JSONObject e = missions.getJSONObject(missionId);
            if (e == null || !"CompleteStageAct".equals(e.getString("template"))) {
                continue;
            }
            JSONArray p = e.getJSONArray("param");
            if (p == null || p.size() < 3) {
                continue;
            }
            String joined = p.getString(1);
            boolean hit = false;
            if (joined != null) {
                for (String raw : joined.split("\\^")) {
                    if (stageId.equals(raw.replace("#f#", "").trim())) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit || stateOf(user, missionId) == 3 || !isUnlocked(user, missionId)) {
                continue;
            }
            int need = Math.max(1, intOrDefault(p.getString(2), 1));
            int total = 0;
            if (joined != null) {
                for (String raw : joined.split("\\^")) {
                    String sid = raw.replace("#f#", "").trim();
                    if (!sid.isEmpty()) {
                        total += stageCompleteTimes(user, sid);
                    }
                }
            }
            setProgress(user, missionId, need, Math.min(total, need));
            if (total >= need) {
                touched.add(missionId);
            }
        }

        // 关卡推进后可能满足某些 SUB 组的 unlockCondition（StageCondition）→ 逐组解锁
        syncSubMissions(user);

        return touched;
    }

    /** 状态达标型模板：param[0]=="1" 时表示「拥有满足条件的干员/宿舍」，不能按操作次数累加 */
    private static final java.util.Set<String> STATE_TEMPLATES = new java.util.HashSet<>(java.util.Arrays.asList(
            "UpgradeChar", "UpgradeSkill", "BoostPotential", "EvolveChar", "DiyComfort", "UpgradeSpecialization"));

    public static boolean isStateTypeMission(JSONObject e) {
        if (e == null) {
            return false;
        }
        String t = e.getString("template");
        if (t == null || !STATE_TEMPLATES.contains(t)) {
            return false;
        }
        JSONArray p = e.getJSONArray("param");
        return p != null && p.size() > 0 && "1".equals(p.getString(0));
    }

    /**
     * 按 param[0] / param[2] 过滤后再累加进度。
     * 用于「凭证商店 vs 信用商店」「累计信用点 vs 领取次数」这类共用模板的任务。
     *
     * @param p0Filter   要求 param[0] 等于该值；null 表示不过滤
     * @param itemFilter 要求 param[2] 等于该值；null 表示不过滤
     */
    public static JSONArray addProgressFiltered(JSONObject user, String template, String p0Filter,
                                                String itemFilter, int delta) {
        JSONArray touched = new JSONArray();
        if (user == null || template == null || delta <= 0) {
            return touched;
        }
        JSONObject root = user.getJSONObject("mission");
        JSONObject missionsTable = table().getJSONObject("missions");
        if (root == null || missionsTable == null) {
            return touched;
        }
        for (String missionId : missionsTable.keySet()) {
            JSONObject e = missionsTable.getJSONObject(missionId);
            if (e == null || !template.equals(e.getString("template"))) {
                continue;
            }
            JSONArray param = e.getJSONArray("param");
            if (p0Filter != null) {
                if (param == null || param.size() < 1 || !p0Filter.equals(param.getString(0))) {
                    continue;
                }
            }
            if (itemFilter != null) {
                if (param == null || param.size() < 3 || !itemFilter.equals(param.getString(2))) {
                    continue;
                }
            }
            if (isStateTypeMission(e)) {
                continue;
            }
            JSONObject node = nodeOf(user, missionId);
            if (node == null || node.getIntValue("state") != 2) {
                continue;
            }
            JSONArray progress = node.getJSONArray("progress");
            if (progress == null || progress.isEmpty()) {
                continue;
            }
            JSONObject p = progress.getJSONObject(0);
            int target = p.getIntValue("target");
            int value = p.getIntValue("value");
            if (target <= 0 || value >= target) {
                continue;
            }
            int nv = Math.min(target, value + delta);
            p.put("value", nv);
            if (nv >= target) {
                touched.add(missionId);
                ArknightsApplication.LOGGER.info("[MissionHelper] {} 达成（{} p0={} {}/{}）",
                        missionId, template, p0Filter, nv, target);
            }
        }
        return touched;
    }

    // ==================== 领奖后的反向依赖推进 ====================

    private static Map<String, List<String>> PRE_DEPENDENTS;
    private static Map<String, List<String>> GROUP_DEPENDENTS;

    /** 构建反向依赖图：前置任务 → 依赖它的任务；前置任务组 → 该组内任务 */
    private static synchronized void buildDependents() {
        if (PRE_DEPENDENTS != null) {
            return;
        }
        Map<String, List<String>> pre = new java.util.HashMap<>();
        Map<String, List<String>> grp = new java.util.HashMap<>();
        JSONObject missions = table().getJSONObject("missions");
        if (missions != null) {
            for (String id : missions.keySet()) {
                JSONObject e = missions.getJSONObject(id);
                if (e == null) {
                    continue;
                }
                JSONArray p = e.getJSONArray("preMissionIds");
                if (p != null) {
                    for (int i = 0; i < p.size(); i++) {
                        pre.computeIfAbsent(p.getString(i), k -> new ArrayList<>()).add(id);
                    }
                }
            }
        }
        JSONObject groups = table().getJSONObject("missionGroups");
        if (groups != null) {
            for (String gid : groups.keySet()) {
                JSONObject g = groups.getJSONObject(gid);
                if (g == null) {
                    continue;
                }
                String pg = g.getString("preMissionGroup");
                if (pg != null && !pg.isEmpty()) {
                    JSONArray ids = g.getJSONArray("missionIds");
                    if (ids != null) {
                        for (int i = 0; i < ids.size(); i++) {
                            grp.computeIfAbsent(pg, k -> new ArrayList<>()).add(ids.getString(i));
                        }
                    }
                }
            }
        }
        PRE_DEPENDENTS = pre;
        GROUP_DEPENDENTS = grp;
    }

    /** 把已解锁但处于 state=1（未开始）的任务晋升为 state=2（进行中） */
    public static int promoteUnlocked(JSONObject user) {
        JSONObject root = user == null ? null : user.getJSONObject("mission");
        JSONObject missions = root == null ? null : root.getJSONObject("missions");
        if (missions == null) {
            return 0;
        }
        int fixed = 0;
        for (String type : new ArrayList<>(missions.keySet())) {
            // 2026-12-20（fork Darkmet98 07fa768 的 GUIDE_V3 修复）：
            // V3 见习任务由 ensureGuideV3/refreshGuideV3 管（state=1 锁定组 / state=2 进行中 / 进度由 refreshGuideV3 算）。
            // 通用推进会把 state=1 的 GUIDE_V3 节点 setProgress 成 state=2/progress=0 → 每次 syncData 清零进度/改错状态。
            if ("GUIDE_V3".equals(type)) {
                continue;
            }
            JSONObject bucket = missions.getJSONObject(type);
            if (bucket == null) {
                continue;
            }
            for (String id : new ArrayList<>(bucket.keySet())) {
                JSONObject node = bucket.getJSONObject(id);
                if (node == null || node.getIntValue("state") != 1) {
                    continue;
                }
                if (isUnlocked(user, id)) {
                    setProgress(user, id, 1, 0);
                    fixed++;
                }
            }
        }
        return fixed;
    }

    /**
     * 领取某条任务后的链式推进：沿反向依赖图把后继任务（含支线组）解锁为进行中。
     *
     * @return 被激活的任务 id 列表
     */
    public static JSONArray advanceAfterClaim(JSONObject user, String claimedId) {
        buildDependents();
        JSONArray activated = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(claimedId);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String dep : PRE_DEPENDENTS.getOrDefault(cur, java.util.Collections.emptyList())) {
                if (seen.add(dep) && stateOf(user, dep) == 0 && isUnlocked(user, dep)) {
                    setProgress(user, dep, 1, 0);
                    activated.add(dep);
                    queue.add(dep);
                }
            }
            for (String dep : GROUP_DEPENDENTS.getOrDefault(cur, java.util.Collections.emptyList())) {
                if (seen.add(dep) && stateOf(user, dep) == 0 && isUnlocked(user, dep)) {
                    setProgress(user, dep, 1, 0);
                    activated.add(dep);
                    queue.add(dep);
                }
            }
        }
        return activated;
    }



    /**
     * 「单次最高值」型任务（如 BattleWithEnemyKill：单次作战歼灭数）：
     * 只把进度抬到历史最大值，不做累加。
     *
     * @param itemFilter 要求任务 param[1] 是它的前缀（null 表示不过滤）
     */
    public static JSONArray setMaxProgress(JSONObject user, String template, String itemFilter, int value) {
        JSONArray touched = new JSONArray();
        if (user == null || template == null || value <= 0) {
            return touched;
        }
        JSONObject missionsTable = table().getJSONObject("missions");
        if (missionsTable == null) {
            return touched;
        }
        for (String missionId : missionsTable.keySet()) {
            JSONObject e = missionsTable.getJSONObject(missionId);
            if (e == null || !template.equals(e.getString("template"))) {
                continue;
            }
            JSONArray param = e.getJSONArray("param");
            if (itemFilter != null) {
                if (param == null || param.size() < 2) {
                    continue;
                }
                String key = param.getString(1);
                if (key == null || !itemFilter.startsWith(key)) {
                    continue;
                }
            }
            JSONObject node = nodeOf(user, missionId);
            if (node == null || node.getIntValue("state") != 2) {
                continue;
            }
            JSONArray progress = node.getJSONArray("progress");
            if (progress == null || progress.isEmpty()) {
                continue;
            }
            JSONObject p = progress.getJSONObject(0);
            int target = p.getIntValue("target");
            if (value <= p.getIntValue("value")) {
                continue;
            }
            int nv = Math.min(target, value);
            p.put("value", nv);
            if (nv >= target) {
                touched.add(missionId);
                ArknightsApplication.LOGGER.info("[MissionHelper] {} 达成（{} 单次最高 {}）", missionId, template, nv);
            }
        }
        return touched;
    }

    /** 阶段组领奖状态：0=未领，1=已领 */
    public static int groupClaimState(JSONObject user, String groupId) {
        JSONObject root = user == null ? null : user.getJSONObject("mission");
        JSONObject groups = root == null ? null : root.getJSONObject("missionGroups");
        return groups == null ? 0 : groups.getIntValue(groupId);
    }

    /** 标记阶段组已领奖 */
    public static void markGroupClaimed(JSONObject user, String groupId) {
        JSONObject root = user == null ? null : user.getJSONObject("mission");
        if (root == null) {
            return;
        }
        JSONObject groups = root.getJSONObject("missionGroups");
        if (groups == null) {
            groups = new JSONObject(true);
            root.put("missionGroups", groups);
        }
        groups.put(groupId, 1);
    }

    /** 发放阶段组大奖（missionGroups.&lt;id&gt;.rewards） */
    public static JSONArray grantGroupRewards(JSONObject user, String groupId) {
        JSONArray items = new JSONArray();
        JSONObject group = groupNode(groupId);
        if (group == null) {
            return items;
        }
        JSONArray rewards = group.getJSONArray("rewards");
        if (rewards == null) {
            return items;
        }
        for (int i = 0; i < rewards.size(); i++) {
            grantOneReward(rewards.getJSONObject(i), user, items);
        }
        return items;
    }

    // ==================== 实时任务重算与增量下发 ====================

    /** 记录操作前的任务状态快照（mission + openServerV3），配合 syncAndPutDelta 判定是否需要下发 */
    public static String snapshotMission(JSONObject user) {
        if (user == null) {
            return "";
        }
        JSONObject snap = new JSONObject(true);
        snap.put("mission", user.getJSONObject("mission"));
        snap.put("openServerV3", user.getJSONObject("openServerV3"));
        return snap.toJSONString();
    }

    /**
     * 统一执行「实时重算 + 增量下发」：
     * 先跑 refreshActiveMissions / refreshGuideV3，再把变化过的 mission / openServerV3 写进 modified。
     * 客户端靠 playerDataDelta.modified 增量刷新任务界面，否则要重登才看得到进度。
     *
     * @return 是否有任务相关变化
     */
    /**
     * 2026-12-20：只挑出「与快照相比发生变化的单个任务节点」的 mission delta（官服 battleStart 口径：
     * 扣 AP 推进 CostAp 时只回 SPECIAL_OPERATOR_WEEKLY / WEEKLY 等变化任务，而不是整棵 mission）。
     */
    public static JSONObject diffMissionTaskNodes(String beforeJson, JSONObject user) {
        JSONObject out = new JSONObject(true);
        if (beforeJson == null || user == null || user.getJSONObject("mission") == null) {
            return out;
        }
        JSONObject before;
        try {
            before = JSONObject.parseObject(beforeJson);
        } catch (Exception e) {
            return out;
        }
        JSONObject aMs = user.getJSONObject("mission").getJSONObject("missions");
        if (aMs == null) {
            return out;
        }
        JSONObject bMs = before == null ? null : before.getJSONObject("missions");
        JSONObject outMs = new JSONObject(true);
        for (String bucket : aMs.keySet()) {
            JSONObject aB = aMs.getJSONObject(bucket);
            if (aB == null) {
                continue;
            }
            JSONObject bB = bMs == null ? null : bMs.getJSONObject(bucket);
            JSONObject outB = new JSONObject(true);
            for (String id : aB.keySet()) {
                JSONObject n = aB.getJSONObject(id);
                JSONObject bn = bB == null ? null : bB.getJSONObject(id);
                if (n != null && (bn == null || !bn.equals(n))) {
                    outB.put(id, JSONObject.parseObject(n.toJSONString()));
                }
            }
            if (!outB.isEmpty()) {
                outMs.put(bucket, outB);
            }
        }
        if (!outMs.isEmpty()) {
            out.put("missions", outMs);
        }
        // missionGroups 变化（如 soWeekTask_g_N 0→1）也带上
        JSONObject aG = user.getJSONObject("mission").getJSONObject("missionGroups");
        JSONObject bG = before == null ? null : before.getJSONObject("missionGroups");
        if (aG != null) {
            JSONObject outG = new JSONObject(true);
            for (String k : aG.keySet()) {
                int av = aG.getIntValue(k);
                int bv = bG == null ? 0 : bG.getIntValue(k);
                if (av != bv) {
                    outG.put(k, av);
                }
            }
            if (!outG.isEmpty()) {
                out.put("missionGroups", outG);
            }
        }
        return out;
    }

    public static boolean syncAndPutDelta(JSONObject user, JSONObject modified, String beforeJson) {
        if (user == null || modified == null) {
            return false;
        }
        try {
            refreshActiveMissions(user);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MissionHelper] refreshActiveMissions 异常: {}", e.toString());
        }
        try {
            refreshGuideV3(user);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MissionHelper] refreshGuideV3 异常: {}", e.toString());
        }
        JSONObject after = new JSONObject(true);
        after.put("mission", user.getJSONObject("mission"));
        after.put("openServerV3", user.getJSONObject("openServerV3"));
        String afterJson = after.toJSONString();
        if (beforeJson != null && beforeJson.equals(afterJson)) {
            return false;
        }
        if (user.getJSONObject("mission") != null) {
            modified.put("mission", user.getJSONObject("mission"));
        }
        if (user.getJSONObject("openServerV3") != null) {
            modified.put("openServerV3", user.getJSONObject("openServerV3"));
        }
        return true;
    }

    public static JSONArray addProgress(JSONObject user, String template, int delta) {
        JSONArray touched = new JSONArray();
        if (user == null || template == null || delta <= 0) {
            return touched;
        }
        JSONObject root = user.getJSONObject("mission");
        if (root == null) {
            return touched;
        }
        JSONObject missionsTable = table().getJSONObject("missions");
        if (missionsTable == null) {
            return touched;
        }
        for (String missionId : missionsTable.keySet()) {
            JSONObject e = missionsTable.getJSONObject(missionId);
            if (e == null || !template.equals(e.getString("template"))) {
                continue;
            }
            // 状态达标型任务（param[0]=="1"）不走事件累加，改由状态评估重算，
            // 否则「升级任意 1 个 1 级干员」会给「等级提升至 30 级」类任务错误 +1
            if (isStateTypeMission(e)) {
                continue;
            }
            JSONObject node = nodeOf(user, missionId);
            if (node == null || node.getIntValue("state") != 2) {
                continue;
            }
            JSONArray progress = node.getJSONArray("progress");
            if (progress == null || progress.isEmpty()) {
                continue;
            }
            JSONObject p = progress.getJSONObject(0);
            int target = p.getIntValue("target");
            int value = p.getIntValue("value");
            if (target <= 0 || value >= target) {
                continue;
            }
            int nv = Math.min(target, value + delta);
            p.put("value", nv);
            if (nv >= target) {
                touched.add(missionId);
                ArknightsApplication.LOGGER.info("[MissionHelper] {} 达成（{} {}/{}）", missionId, template, nv, target);
            }
        }
        return touched;
    }

    public static JSONArray grantPointRewards(JSONObject user, String type) {
        JSONArray gained = new JSONArray();
        if (user == null || type == null) {
            return gained;
        }
        JSONObject root = user.getJSONObject("mission");
        if (root == null) {
            return gained;
        }
        JSONObject mr = root.getJSONObject("missionRewards");
        if (mr == null) {
            mr = new JSONObject(true);
            root.put("missionRewards", mr);
        }
        String pointKey = "DAILY".equals(type) ? "dailyPoint" : "weeklyPoint";
        int points = mr.getIntValue(pointKey);
        JSONObject rewardsNode = mr.getJSONObject("rewards");
        if (rewardsNode == null) {
            rewardsNode = new JSONObject(true);
            mr.put("rewards", rewardsNode);
        }
        JSONObject bucket = rewardsNode.getJSONObject(type);
        if (bucket == null) {
            bucket = new JSONObject(true);
            rewardsNode.put(type, bucket);
        }

        JSONObject rewardTable = "DAILY".equals(type) ? table().getJSONObject("periodicalRewards")
                : table().getJSONObject("weeklyRewards");
        if (rewardTable == null) {
            return gained;
        }
        // 只按「玩家存档里已初始化的那一期」的档位来算（bucket 的 key 就是当期档位 id），
        // 否则会把历史上所有期的档位混在一起，累计阈值立刻爆掉。
        List<JSONObject> ladder = new ArrayList<>();
        for (String id : bucket.keySet()) {
            JSONObject r = rewardTable.getJSONObject(id);
            if (r == null || !type.equals(r.getString("type"))) {
                continue;
            }
            ladder.add(r);
        }
        ladder.sort((a, b) -> Integer.compare(a.getIntValue("sortIndex"), b.getIntValue("sortIndex")));

        long now = System.currentTimeMillis() / 1000L;
        for (JSONObject r : ladder) {
            String id = r.getString("id");
            long endTime = r.getLongValue("endTime");
            if (endTime > 0 && now > endTime) {
                continue;    // 这一期已过期
            }
            if (bucket.getIntValue(id) == 1) {
                continue;
            }
            // 每一档消耗自己的 periodicalPointCost，领完就扣（够就扣，不够也照发）
            // 每一档消耗自己的 periodicalPointCost；**点数不够不能领**（否则一次完成日常会把整条阶梯领光）
            int cost = r.getIntValue("periodicalPointCost");
            if (points < cost) {
                break;   // 阶梯按 sortIndex 递增，后面更贵，直接停
            }
            points -= cost;
            JSONArray rs = r.getJSONArray("rewards");
            if (rs != null) {
                for (int i = 0; i < rs.size(); i++) {
                    JSONObject one = rs.getJSONObject(i);
                    JSONObject grant = new JSONObject(true);
                    grant.put("id", one.getString("id"));
                    grant.put("type", one.getString("type"));
                    grant.put("count", one.getIntValue("count"));
                    com.hypergryph.arknights.core.work.processArray.handleUserDataChange(grant, user, 0L, -1, null);
                    gained.add(grant);
                }
            }
            bucket.put(id, 1);
            mr.put(pointKey, points);
            ArknightsApplication.LOGGER.info("[MissionHelper] {} 点数里程碑 {} 已发放（剩余点数 {}）", type, id, points);
        }
        mr.put(pointKey, points);
        return gained;
    }

    public static JSONArray exchangePointRewards(JSONObject user, String type, JSONArray wanted) {
        JSONArray gained = new JSONArray();
        JSONObject root = user == null ? null : user.getJSONObject("mission");
        if (root == null || type == null || wanted == null) {
            return gained;
        }
        JSONObject mr = root.getJSONObject("missionRewards");
        if (mr == null) {
            return gained;
        }
        String pointKey = "DAILY".equals(type) ? "dailyPoint" : "weeklyPoint";
        int points = mr.getIntValue(pointKey);
        JSONObject rewardsNode = mr.getJSONObject("rewards");
        if (rewardsNode == null) {
            rewardsNode = new JSONObject(true);
            mr.put("rewards", rewardsNode);
        }
        JSONObject bucket = rewardsNode.getJSONObject(type);
        if (bucket == null) {
            bucket = new JSONObject(true);
            rewardsNode.put(type, bucket);
        }
        JSONObject rewardTable = "DAILY".equals(type) ? table().getJSONObject("periodicalRewards")
                : table().getJSONObject("weeklyRewards");
        if (rewardTable == null) {
            return gained;
        }
        // 当期档位 = 存档里已初始化的 key ∪ 客户端点名要的 rewardId（后者可能还没初始化）
        java.util.Set<String> ladderIds = new java.util.LinkedHashSet<>(bucket.keySet());
        for (int i = 0; i < wanted.size(); i++) {
            Object w = wanted.get(i);
            if (w != null && !(w instanceof Number)) {
                ladderIds.add(String.valueOf(w));
            }
        }
        List<JSONObject> ladder = new ArrayList<>();
        for (String id : ladderIds) {
            JSONObject r = rewardTable.getJSONObject(id);
            if (r != null && type.equals(r.getString("type"))) {
                ladder.add(r);
                if (!bucket.containsKey(id)) {
                    bucket.put(id, 0);      // 补一条当期记录
                }
            }
        }
        ladder.sort((a, b) -> Integer.compare(a.getIntValue("sortIndex"), b.getIntValue("sortIndex")));

        java.util.Set<String> targets = new java.util.LinkedHashSet<>();
        for (int i = 0; i < wanted.size(); i++) {
            Object w = wanted.get(i);
            if (w instanceof Number) {
                int idx = ((Number) w).intValue();
                if (idx >= 0 && idx < ladder.size()) {
                    targets.add(ladder.get(idx).getString("id"));
                }
            } else if (w != null) {
                targets.add(String.valueOf(w));
            }
        }
        if (targets.isEmpty()) {
            return gained;
        }

        long now = System.currentTimeMillis() / 1000L;
        for (JSONObject r : ladder) {
            String id = r.getString("id");
            long endTime = r.getLongValue("endTime");
            if (endTime > 0 && now > endTime) {
                continue;
            }
            if (!targets.contains(id)) {
                continue;
            }
            if (bucket.getIntValue(id) == 1) {
                // 已经领过：把奖励内容原样回显到 items（不重复发货），
                // 否则客户端会因为「items 为空」判定领取失败而一直重试刷「获取物资」。
                JSONArray echo = r.getJSONArray("rewards");
                if (echo != null) {
                    for (int i = 0; i < echo.size(); i++) {
                        JSONObject one = echo.getJSONObject(i);
                        JSONObject shown = new JSONObject(true);
                        shown.put("id", one.getString("id"));
                        shown.put("type", one.getString("type"));
                        shown.put("count", one.getIntValue("count"));
                        gained.add(shown);
                    }
                }
                continue;
            }
            // 每档消耗自己的点数（够就扣，不够也照发 —— 私服不卡点数，
            // 否则客户端会一直重试同一个档位导致「获取物资」弹窗刷屏）
            int cost = r.getIntValue("periodicalPointCost");
            if (points < cost) {
                ArknightsApplication.LOGGER.info("[MissionHelper] 兑换 {} 点数不足（需 {}，有 {}），跳过", id, cost, points);
                continue;
            }
            points -= cost;
            JSONArray rs = r.getJSONArray("rewards");
            if (rs != null) {
                for (int i = 0; i < rs.size(); i++) {
                    JSONObject one = rs.getJSONObject(i);
                    JSONObject grant = new JSONObject(true);
                    grant.put("id", one.getString("id"));
                    grant.put("type", one.getString("type"));
                    grant.put("count", one.getIntValue("count"));
                    com.hypergryph.arknights.core.work.processArray.handleUserDataChange(grant, user, 0L, -1, null);
                    gained.add(grant);
                }
            }
            bucket.put(id, 1);
            mr.put(pointKey, points);
            ArknightsApplication.LOGGER.info("[MissionHelper] 兑换 {} 档位 {}（消耗 {}，剩余 {}）", type, id, cost, points);
        }
        mr.put(pointKey, points);
        return gained;
    }

    public static int addPoint(JSONObject user, String missionId) {
        JSONObject e = entry(missionId);
        int point = e == null ? 0 : e.getIntValue("periodicalPoint");
        if (point <= 0) {
            return 0;
        }
        JSONObject root = user.getJSONObject("mission");
        JSONObject mr = root.getJSONObject("missionRewards");
        if (mr == null) {
            mr = new JSONObject(true);
            root.put("missionRewards", mr);
        }
        String type = e.getString("type");
        String pointKey = "DAILY".equals(type) ? "dailyPoint" : "weeklyPoint";
        mr.put(pointKey, mr.getIntValue(pointKey) + point);
        return point;
    }

    /** 服务器固定用 Asia/Shanghai 判断 04:00 边界，避免 JVM 时区是 UTC 时错位 8 小时 */
    private static java.util.Calendar shanghaiCalendar() {
        return java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
    }

    public static long todayResetTs() {
        java.util.Calendar c = shanghaiCalendar();
        c.set(java.util.Calendar.HOUR_OF_DAY, 4);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        long ts = c.getTimeInMillis() / 1000L;
        long now = System.currentTimeMillis() / 1000L;
        if (ts > now) {
            ts -= 86400L;
        }
        return ts;
    }

    public static long weekResetTs() {
        long day = todayResetTs();
        java.util.Calendar c = shanghaiCalendar();
        c.setTimeInMillis(day * 1000L);
        int dow = c.get(java.util.Calendar.DAY_OF_WEEK);   // 周日=1 … 周六=7
        int back = (dow == java.util.Calendar.SUNDAY) ? 6 : dow - java.util.Calendar.MONDAY;
        return day - back * 86400L;
    }

    public static int guideV3Value(JSONObject user, JSONObject def) {
        if (user == null || def == null) {
            return 0;
        }
        String jumpType = def.getString("jumpType");
        String place = def.getString("jumpPlace");
        String desc = def.getString("description") == null ? "" : def.getString("description");
        JSONObject dungeon = user.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");

        if ("MAIN_STAGE".equals(jumpType)) {
            if (stages == null) {
                return 0;
            }
            if (desc.contains("突袭")) {
                for (String id : stages.keySet()) {
                    if (id.startsWith("main_00-") && id.endsWith("#s")
                            && stages.getJSONObject(id).getIntValue("state") >= 2) {
                        return 1;
                    }
                }
                return 0;
            }
            return stageState(stages, place) >= 2 ? 1 : 0;
        }

        if ("NONE".equals(jumpType)) {
            int need = parseIntAfter(desc, "博士等级达到", "级");
            if (need > 0) {
                return user.getJSONObject("status").getIntValue("level") >= need ? 1 : 0;
            }
            return 0;
        }

        if ("WEEKLY".equals(jumpType)) {
            if (stages == null) {
                return 0;
            }
            if (desc.contains("芯片")) {
                for (String id : stages.keySet()) {
                    if (id.startsWith("pro_") && stages.getJSONObject(id).getIntValue("state") >= 2) {
                        return 1;
                    }
                }
                return 0;
            }
            int diff = parseIntAfter(desc, "难度", "的");
            if (diff > 0) {
                String[] prefixes = {"wk_melee_", "wk_armor_", "wk_kc_", "wk_toxic_", "wk_fly_",
                        "pro_a_", "pro_b_", "pro_c_", "pro_d_"};
                for (String p : prefixes) {
                    String id = p + diff;
                    if (stages.containsKey(id) && stages.getJSONObject(id).getIntValue("state") >= 2) {
                        return 1;
                    }
                }
            }
            return 0;
        }

        if ("SHOP".equals(jumpType)) {
            JSONObject shop = user.getJSONObject("shop");
            if (shop == null) {
                return 0;
            }
            // 只统计「凭证交易所」(LS/HS/CLASSIC/ES)。
            // 原来遍历整个 shop 节点，会把 GP（组合包商城）、SOCIAL（信用商店）、
            // FURNI（家具店）的购买也算成凭证交易所购买。
            for (String shopId : new String[]{"LS", "HS", "CLASSIC", "ES"}) {
                JSONObject node = shop.getJSONObject(shopId);
                if (node == null) {
                    continue;
                }
                java.util.Map<String, Integer> bought = new java.util.HashMap<>();
                collectGoodsBought(node, bought);
                for (Integer v : bought.values()) {
                    if (v != null && v > 0) {
                        return 1;
                    }
                }
            }
            return 0;
        }

        if ("BUILDING".equals(jumpType)) {
            JSONObject building = user.getJSONObject("building");
            if (building == null) {
                return 0;
            }
            if (desc.contains("专精")) {
                JSONObject chars = user.getJSONObject("troop") == null ? null
                        : user.getJSONObject("troop").getJSONObject("chars");
                if (chars == null) {
                    return 0;
                }
                for (String k : chars.keySet()) {
                    JSONArray skills = chars.getJSONObject(k).getJSONArray("skills");
                    if (skills == null) {
                        continue;
                    }
                    for (int i = 0; i < skills.size(); i++) {
                        if (skills.getJSONObject(i).getIntValue("specializeLevel") > 0) {
                            return 1;
                        }
                    }
                }
                return 0;
            }
            int need = parseIntAfter(desc, "中枢升级至LV.", "");
            if (need > 0) {
                JSONObject slots = building.getJSONObject("roomSlots");
                if (slots == null) {
                    return 0;
                }
                for (String id : slots.keySet()) {
                    JSONObject slot = slots.getJSONObject(id);
                    if ("CONTROL".equals(slot.getString("roomId")) && slot.getIntValue("level") >= need) {
                        return 1;
                    }
                }
            }
            return 0;
        }

        if ("CAMPAIGN_STAGE".equals(jumpType)) {
            JSONObject v2 = user.getJSONObject("campaignsV2");
            JSONObject instances = v2 == null ? null : v2.getJSONObject("instances");
            if (instances == null) {
                return 0;
            }
            for (String campId : instances.keySet()) {
                JSONObject one = instances.getJSONObject(campId);
                if (one == null) {
                    continue;
                }
                if (desc.contains("100名")) {
                    if (one.getIntValue("maxKills") >= 100) {
                        return 1;
                    }
                } else if (desc.contains("全部进度奖励")) {
                    JSONArray status = one.getJSONArray("rewardStatus");
                    if (status != null && !status.isEmpty()) {
                        boolean all = true;
                        for (int i = 0; i < status.size(); i++) {
                            if (status.getIntValue(i) != 1) {
                                all = false;
                                break;
                            }
                        }
                        if (all) {
                            return 1;
                        }
                    }
                }
            }
            return 0;
        }

        if ("CHAR_REPO".equals(jumpType)) {
            JSONObject chars = user.getJSONObject("troop") == null ? null
                    : user.getJSONObject("troop").getJSONObject("chars");
            if (chars == null) {
                return 0;
            }
            int needCount = Math.max(1, parseIntAfter(desc, "任意", "名"));
            int needLevel = parseIntAfter(desc, "等级提升至", "级");
            int needRank = parseIntAfter(desc, "Rank", "");
            int eliteStage = parseIntAfter(desc, "精英", "阶段");
            int eliteLevel = parseIntAfter(desc, "阶段", "级");
            // "精英N阶段…提升至M级" 里 parseIntAfter("阶段","级") 会在「等·级」处被截断，
            // 这里用正则精确解析，避免阶段+等级条件被降级成纯等级判断
            java.util.regex.Matcher me = java.util.regex.Pattern
                    .compile("精英\\s*(\\d)\\s*阶段.*?提升至\\s*(\\d+)\\s*级").matcher(desc);
            if (me.find()) {
                eliteStage = Integer.parseInt(me.group(1));
                eliteLevel = Integer.parseInt(me.group(2));
            }
            int matched = 0;
            for (String k : chars.keySet()) {
                JSONObject c = chars.getJSONObject(k);
                if (c == null) {
                    continue;
                }
                int level = c.getIntValue("level");
                int evolve = c.getIntValue("evolvePhase");
                boolean ok;
                if (needRank > 0) {
                    ok = c.getIntValue("mainSkillLvl") >= needRank;
                } else if (eliteLevel > 0) {
                    // 精英化后 level 会重置为 1：只要阶段更高，即视为已满足该阶段等级要求
                    int needEvolve = Math.max(1, eliteStage);
                    ok = evolve > needEvolve || (evolve == needEvolve && level >= eliteLevel);
                } else if (desc.contains("精英化")) {
                    ok = evolve >= 1;
                } else if (needLevel > 0) {
                    // 未限定精英阶段：已精一/精二说明此前已越过低阶段等级上限；
                    // 但描述里若点名了具体精英阶段（含"阶段"），必须按阶段+等级精确判定
                    ok = level >= needLevel || (!desc.contains("阶段") && evolve >= 1);
                } else {
                    ok = false;
                }
                if (ok) {
                    matched++;
                    if (matched >= needCount) {
                        return 1;
                    }
                }
            }
            return 0;
        }
        return 0;
    }

    private static void collectGoodsBought(Object node, java.util.Map<String, Integer> out) {
        if (node == null) {
            return;
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.size(); i++) {
                Object o = arr.get(i);
                if (o instanceof JSONObject && ((JSONObject) o).getString("id") != null) {
                    out.merge(((JSONObject) o).getString("id"), ((JSONObject) o).getIntValue("count"), Integer::sum);
                } else {
                    collectGoodsBought(o, out);
                }
            }
            return;
        }
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String k : obj.keySet()) {
                Object v = obj.get(k);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    collectGoodsBought(v, out);
                }
            }
        }
    }

    private static int stageState(JSONObject stages, String stageId) {
        if (stages == null || stageId == null) {
            return 0;
        }
        JSONObject s = stages.getJSONObject(stageId);
        if (s == null) {
            return 0;
        }
        return s.getIntValue("state");
    }

    private static int parseIntAfter(String desc, String prefix, String suffix) {
        try {
            int i = desc.indexOf(prefix);
            if (i < 0) {
                return 0;
            }
            int from = i + prefix.length();
            int end = desc.length();
            if (suffix != null && !suffix.isEmpty()) {
                int j = desc.indexOf(suffix, from);
                if (j > from) {
                    end = j;
                }
            }
            StringBuilder sb = new StringBuilder();
            for (int k = from; k < end; k++) {
                char c = desc.charAt(k);
                if (c >= '0' && c <= '9') {
                    sb.append(c);
                } else if (sb.length() > 0) {
                    break;
                }
            }
            return sb.length() == 0 ? 0 : Integer.parseInt(sb.toString());
        } catch (Exception e) {
            return 0;
        }
    }

    public static boolean refreshGuideV3(JSONObject user) {
        if (user == null) {
            return false;
        }
        ArknightsApplication.LOGGER.info("[V3见习] refresh 被调用");
        JSONObject bucket = missionsOfType(user, "GUIDE_V3", false);
        if (bucket == null || bucket.isEmpty()) {
            return false;
        }
        JSONObject defs = openServerMissions();
        // 计算每组的 NORMAL 任务是否已全部领取
        java.util.Map<String, Boolean> groupClaimed = new java.util.HashMap<>();
        java.util.Map<String, java.util.List<String>> groups = new java.util.LinkedHashMap<>();
        for (String id : defs.keySet()) {
            JSONObject def = defs.getJSONObject(id);
            String g = def.getString("missionGroup");
            groups.computeIfAbsent(g, k -> new java.util.ArrayList<>()).add(id);
        }
        java.util.List<String> groupOrder = new java.util.ArrayList<>(groups.keySet());
        groupOrder.sort(String::compareTo);

        boolean changed = false;
        java.util.Map<String, Integer> groupDone = new java.util.HashMap<>();
        for (String g : groupOrder) {
            boolean allClaimed = true;
            for (String id : groups.get(g)) {
                JSONObject def = defs.getJSONObject(id);
                if (!"NORMAL".equals(def.getString("openServerMissionType"))) {
                    continue;
                }
                JSONObject node = bucket.getJSONObject(id);
                if (node == null || node.getIntValue("state") != 3) {
                    allClaimed = false;
                    break;
                }
            }
            groupDone.put(g, allClaimed ? 1 : 0);
        }

        boolean prevDone = true;
        for (String g : groupOrder) {
            // 阶段页签开关就是 mission.missionGroups[newguide_g_N]：1=开放，0=锁定
            writeMissionGroup(user, g, prevDone ? 1 : 0);
            for (String id : groups.get(g)) {
                JSONObject node = bucket.getJSONObject(id);
                if (node == null || node.getIntValue("state") == 3) {
                    continue;
                }
                JSONObject def = defs.getJSONObject(id);
                int value = guideV3Value(user, def);
                int newState = prevDone ? 2 : 1;
                JSONArray progress = node.getJSONArray("progress");
                if (progress == null || progress.isEmpty()) {
                    progress = new JSONArray();
                    JSONObject p = new JSONObject(true);
                    p.put("target", 1);
                    p.put("value", 0);
                    progress.add(p);
                    node.put("progress", progress);
                    changed = true;
                }
                JSONObject p = progress.getJSONObject(0);
                if (p.getIntValue("target") != 1) {
                    p.put("target", 1);
                    changed = true;
                }
                int oldValue = p.getIntValue("value");
                if (oldValue != value) {
                    p.put("value", value);
                    changed = true;
                    ArknightsApplication.LOGGER.info("[V3见习] {} 进度 {} → {}", id, oldValue, value);
                }
                if (node.getIntValue("state") != newState) {
                    node.put("state", newState);
                    changed = true;
                }
            }
            prevDone = prevDone && groupDone.getOrDefault(g, 0) == 1;
        }
        if (recomputeV3Point(user)) {
            changed = true;
        }
        return changed;
    }

    private static boolean writeMissionGroup(JSONObject user, String groupId, int open) {
        if (open != 1) {
            return false;                       // 锁定阶段不建 key
        }
        JSONObject mission = user.getJSONObject("mission");
        if (mission == null) {
            mission = new JSONObject(true);
            user.put("mission", mission);
        }
        JSONObject groups = mission.getJSONObject("missionGroups");
        if (groups == null) {
            groups = new JSONObject(true);
            mission.put("missionGroups", groups);
        }
        if (groups.containsKey(groupId) && groups.getIntValue(groupId) == 1) {
            return false;
        }
        groups.put(groupId, 1);
        ArknightsApplication.LOGGER.info("[V3见习] 阶段 {} 解锁", groupId);
        return true;
    }

    public static boolean recomputeV3Point(JSONObject user) {
        if (user == null) {
            return false;
        }
        JSONObject v3 = user.getJSONObject("openServerV3");
        if (v3 == null) {
            return false;
        }
        JSONObject missionNode = v3.getJSONObject("mission");
        if (missionNode == null) {
            missionNode = new JSONObject(true);
            v3.put("mission", missionNode);
        }
        JSONObject milestone = missionNode.getJSONObject("milestone");
        if (milestone == null) {
            milestone = new JSONObject(true);
            milestone.put("groupId", "new_bp_g_1");
            milestone.put("point", 0);
            milestone.put("got", new JSONArray());
            missionNode.put("milestone", milestone);
        }
        JSONObject bucket = missionsOfType(user, "GUIDE_V3", false);
        JSONObject defs = openServerMissions();
        int total = 0;
        if (bucket != null) {
            for (String id : bucket.keySet()) {
                JSONObject node = bucket.getJSONObject(id);
                if (node == null || node.getIntValue("state") != 3) {
                    continue;
                }
                JSONObject def = defs.getJSONObject(id);
                JSONArray rewards = def == null ? null : def.getJSONArray("rewards");
                if (rewards == null) {
                    continue;
                }
                for (int k = 0; k < rewards.size(); k++) {
                    JSONObject r = rewards.getJSONObject(k);
                    if ("OPEN_SERVER_CREDIT".equals(r.getString("type"))) {
                        total += r.getIntValue("count");
                    }
                }
            }
        }
        int old = milestone.getIntValue("point");
        if (old != total) {
            milestone.put("point", total);
            ArknightsApplication.LOGGER.info("[V3见习] 积分重算 {} → {}", old, total);
            return true;
        }
        return false;
    }

    public static boolean dailyCheckInV3(JSONObject user) {
        if (user == null) {
            return false;
        }
        JSONObject v3 = user.getJSONObject("openServerV3");
        if (v3 == null) {
            return false;
        }
        JSONObject checkIn = v3.getJSONObject("checkIn");
        if (checkIn == null) {
            return false;
        }
        JSONArray history = checkIn.getJSONArray("history");
        if (history == null) {
            history = new JSONArray();
            checkIn.put("history", history);
        }
        String groupId = checkIn.getString("groupId");
        if (groupId == null || groupId.isEmpty()) {
            groupId = "new_login_g_1";
            checkIn.put("groupId", groupId);
        }
        int total = 14;
        try {
            JSONObject table = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                            System.getProperty("user.dir") + "/data/excel/open_server_table.json")),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONArray list = table.getJSONObject("openServerV3Data")
                    .getJSONObject("checkInData").getJSONObject(groupId).getJSONArray("checkInItemList");
            if (list != null && !list.isEmpty()) {
                total = list.size();
            }
        } catch (Exception ignored) {
        }
        if (history.size() >= total) {
            return false;
        }
        boolean hasUnclaimed = false;
        for (int i = 0; i < history.size(); i++) {
            Integer v = history.getInteger(i);
            if (v != null && v == 1) {
                hasUnclaimed = true;
                break;
            }
        }
        if (hasUnclaimed) {
            return false;
        }
        history.add(1);
        ArknightsApplication.LOGGER.info("[MissionHelper] V3 签到解锁第 {} 天（未领取）", history.size());
        return true;
    }
    public static void forceResetGroup(JSONObject user, String type) {
        resetGroup(user, type);
    }
    private static void resetGroup(JSONObject user, String type) {
        JSONObject bucket = missionsOfType(user, type, false);
        if (bucket == null) {
            return;
        }
        for (String id : new ArrayList<>(bucket.keySet())) {
            JSONObject node = bucket.getJSONObject(id);
            if (node == null) {
                continue;
            }
            JSONArray progress = node.getJSONArray("progress");
            int target = 1;
            if (progress != null && !progress.isEmpty()) {
                target = Math.max(1, progress.getJSONObject(0).getIntValue("target"));
            } else {
                JSONObject e = entry(id);
                JSONArray param = e == null ? null : e.getJSONArray("param");
                if (param != null && param.size() >= 2) {
                    target = Math.max(1, intOrDefault(param.getString(1), 1));
                }
            }
            JSONArray fresh = new JSONArray();
            JSONObject p = new JSONObject(true);
            p.put("target", target);
            p.put("value", 0);
            fresh.add(p);
            node.put("progress", fresh);
            // 前置没做完的保持「未解锁(1)」，否则会把整条每周任务链一次性全放开
            node.put("state", isUnlocked(user, id) ? 2 : 1);
        }
        // 点数与里程碑领取状态一起清空
        JSONObject root = user.getJSONObject("mission");
        JSONObject mr = root.getJSONObject("missionRewards");
        if (mr != null) {
            mr.put("DAILY".equals(type) ? "dailyPoint" : "weeklyPoint", 0);
            JSONObject rewards = mr.getJSONObject("rewards");
            if (rewards != null) {
                JSONObject group = rewards.getJSONObject(type);
                if (group != null) {
                    for (String rid : new ArrayList<>(group.keySet())) {
                        group.put(rid, 0);
                    }
                }
            }
        }
    }

    public static boolean resetPeriodicalMissions(JSONObject user) {
        JSONObject root = user == null ? null : user.getJSONObject("mission");
        if (root == null) {
            return false;
        }
        boolean changed = false;
        long today = todayResetTs();
        long lastDaily = root.getLongValue("lastDailyReset");
        if (lastDaily < today) {
            resetGroup(user, "DAILY");
            root.put("lastDailyReset", today);
            changed = true;
            ArknightsApplication.LOGGER.info("[MissionHelper] 每日任务已重置（本地 {}）", today);
        }
        long week = weekResetTs();
        long lastWeekly = root.getLongValue("lastWeeklyReset");
        if (lastWeekly < week) {
            resetGroup(user, "WEEKLY");
            root.put("lastWeeklyReset", week);
            changed = true;
            ArknightsApplication.LOGGER.info("[MissionHelper] 每周任务已重置（本地 {}）", week);
        }
        return changed;
    }
}
