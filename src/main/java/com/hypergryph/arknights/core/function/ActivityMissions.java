package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.file.IOTools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.hypergryph.arknights.core.function.ActivityLedger.child;

/** 单次加载的活动表索引。进度属于活动任务，而非可被多期沿用的关卡。 */
public final class ActivityMissions {
    private final JSONObject table;
    private final JSONObject weeklyZones;
    private final Set<String> counters = new HashSet<>();
    private final Map<String, JSONObject> groups = new LinkedHashMap<>();
    private final Map<String, JSONObject> missions = new HashMap<>();
    private final Map<String, Goal> goals = new HashMap<>();

    ActivityMissions(JSONObject table) {
        this(table, weeklyTypes());
    }

    private static JSONObject weeklyTypes() {
        Path path = Path.of(System.getProperty("user.dir"), "data", "excel", "zone_table.json");
        JSONObject zones = Files.isRegularFile(path) ? IOTools.ReadJsonFile(path.toString()) : null;
        return zones == null ? null : zones.getJSONObject("weeklyAdditionInfo");
    }

    ActivityMissions(JSONObject table, JSONObject weeklyZones) {
        this.table = table;
        this.weeklyZones = weeklyZones;
        index(table.getJSONArray("missionGroup"), groups);
        index(table.getJSONArray("missionData"), missions);
        missions.forEach((id, def) -> {
            Goal goal = goalOf(def);
            if (goal != null) {
                goals.put(id, goal);
                if (goal.counter() != null) counters.add(goal.counter());
            }
        });
    }

    private static void index(JSONArray rows, Map<String, JSONObject> target) {
        for (int i = 0; rows != null && i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row != null && "ACTIVITY".equals(row.getString("type")) && row.getString("id") != null) {
                target.put(row.getString("id"), row);
            }
        }
    }

    boolean uses(JSONObject source) { return table == source; }
    JSONObject mission(String id) { return missions.get(id); }
    JSONObject group(String id) { return groups.get(id); }
    boolean tracks(String id) { return goals.containsKey(id); }

    private JSONObject info(String id) {
        JSONObject basic = table.getJSONObject("basicInfo");
        return basic == null ? null : basic.getJSONObject(id);
    }

    private boolean available(String id, long now) {
        JSONObject g = groups.get(id);
        return g != null && ActivityLedger.open(info(id), now, true)
                && now >= g.getLongValue("startTs")
                && (g.getLongValue("endTs") <= 0 || now <= g.getLongValue("endTs"));
    }

    // 只识别已有服务端事件能提供全部输入的参数形态。不同期的计数不能由全局通关次数推断。
    private record Goal(Set<String> stages, int target, int stars, String counter) {
        int history(JSONObject user) {
            if (counter != null) return -1;
            JSONObject dungeon = user.getJSONObject("dungeon");
            JSONObject records = dungeon == null ? null : dungeon.getJSONObject("stages");
            if (records == null) {
                return 0;
            }
            long total = 0;
            for (String id : stages) {
                JSONObject stage = records.getJSONObject(id);
                if (stage == null) {
                    continue;
                }
                int state = stage.getIntValue("state");
                int times = stage.getIntValue("completeTimes");
                if (state < stars || state < 2) {
                    continue;
                }
                // 历史最高星级只能证明至少一次达标，不能把之前的低星通关都算作三星。
                total += stars > 2 ? 1 : Math.max(1, times);
                if (total >= target) {
                    return target;
                }
            }
            return (int) total;
        }
    }

    private static Goal goalOf(JSONObject def) {
        String template = def.getString("template");
        JSONArray p = def.getJSONArray("param");
        if (p == null || template == null || p.size() < 2) return null;
        String mode = p.getString(0);
        String arg = p.getString(1);
        int size = p.size();
        boolean simple = "0".equals(mode);
        boolean byId = "1".equals(mode);
        try {
            switch (template) {
                case "CompleteStage" -> {
                    if (!simple || size != 3 || arg == null || arg.isBlank()) return null;
                    return goal(Set.of(arg), p.getString(2), null);
                }
                case "CompleteMainStage" -> {
                    if (simple && size == 3 && "2".equals(arg)) return goal(Set.of(), p.getString(2), "paidMain");
                    if (!byId || arg == null || arg.isBlank() || !(size == 2 || size == 3 && "2".equals(p.getString(2)))) return null;
                    // 与主线难度联动相同：仅在表内实际存在高难度关卡时才纳入。
                    Set<String> ids = new HashSet<>();
                    ids.add(arg);
                    JSONObject stages = ArknightsApplication.stageTable;
                    if (stages != null && (arg.startsWith("main_") || arg.startsWith("easy_"))) {
                        String suffix = arg.substring(5);
                        for (String prefix : new String[]{"main_", "tough_"}) {
                            JSONObject cfg = stages.getJSONObject(prefix + suffix);
                            String kind = "main_".equals(prefix) ? "NORMAL" : "TOUGH";
                            if (cfg != null && kind.equals(cfg.getString("diffGroup"))) ids.add(prefix + suffix);
                        }
                    }
                    return new Goal(ids, 1, 2, null);
                }
                case "CompleteDailyStage" -> {
                    return byId && size == 3 && "MATERIAL".equals(arg) ? goal(Set.of(), p.getString(2), "material") : null;
                }
                case "CostAp", "SendClue", "GainIntimacy" -> {
                    if ("CostAp".equals(template) && !hasReward(def)) return null;
                    return simple && size == 2 ? goal(Set.of(), arg, template) : null;
                }
                case "StartInfoShare", "DeliveryOrder" -> {
                    return byId && size == 2 ? goal(Set.of(), arg, template) : null;
                }
                case "CompleteStageAnyType", "CompleteStageOrCampaign", "EnemyKillInAnyStage" -> {
                    if (!simple || !(size == 2 || size == 3 && "2".equals(p.getString(2)))) return null;
                    String event = "CompleteStageOrCampaign".equals(template) ? "CompleteStageAnyType" : template;
                    return goal(Set.of(), arg, event);
                }
                case "NormalGacha" -> {
                    return simple && size == 3 && "-1".equals(arg) ? goal(Set.of(), p.getString(2), template) : null;
                }
            }
        } catch (NumberFormatException invalid) {
            return null;
        }
        boolean any = "CompleteAnyStage".equals(template);
        if ((!any && !"CompleteStageAct".equals(template)) || p == null || p.size() < 3
                || p.getString(1) == null) {
            return null;
        }
        int target;
        int stars;
        try {
            target = any ? 1 : Integer.parseInt(p.getString(2));
            stars = any ? Integer.parseInt(p.getString(2)) : p.size() >= 4 ? Integer.parseInt(p.getString(3)) : 2;
        } catch (NumberFormatException badParams) {
            return null;
        }
        Set<String> ids = new HashSet<>();
        for (String raw : p.getString(1).split("\\^")) {
            if (!raw.isBlank()) {
                ids.add(raw.trim()); // #f# 是突袭关卡 ID 的一部分
            }
        }
        return ids.isEmpty() || target < 1 || stars < 1 || stars > 3 ? null : new Goal(ids, target, stars, null);
    }

    private static Goal goal(Set<String> ids, String target, String counter) {
        int n = Integer.parseInt(target);
        return n > 0 ? new Goal(ids, n, 2, counter) : null;
    }

    private static boolean hasReward(JSONObject def) {
        JSONArray rows = def.getJSONArray("rewards");
        for (int i = 0; rows != null && i < rows.size(); i++) {
            JSONObject r = rows.getJSONObject(i);
            if (r != null && r.getString("type") != null && !"NONE".equals(r.getString("type"))) return true;
        }
        return false;
    }

    static int historicalValue(JSONObject user, JSONObject def) {
        Goal goal = goalOf(def);
        return goal == null ? -1 : goal.history(user);
    }

    /** 登录与关卡结算共用；仅建立已实现的任务。复刻不继承原期的次数和最高星。 */
    JSONArray sync(JSONObject user, long now, String stageId, int stars) {
        String event = null;
        JSONObject stages = ArknightsApplication.stageTable;
        JSONObject cfg = stages == null || stageId == null ? null : stages.getJSONObject(stageId);
        if (cfg != null && stars >= 2) {
            if ("MAIN".equals(cfg.getString("stageType")) && cfg.getIntValue("apCost") > 0) {
                event = "paidMain";
            } else if ("DAILY".equals(cfg.getString("stageType")) && weeklyZones != null) {
                JSONObject zone = weeklyZones.getJSONObject(cfg.getString("zoneId"));
                if (zone != null && "MATERIAL".equals(zone.getString("type"))) event = "material";
            }
        }
        return sync(user, now, stageId, stars, null, event, 1);
    }

    JSONArray count(JSONObject user, long now, String event, int delta) {
        if (delta <= 0 || event == null || !counters.contains(event)) return new JSONArray();
        return sync(user, now, null, 0, null, event, delta);
    }

    private JSONArray sync(JSONObject user, long now, String stageId, int stars, String onlyAct, String event, int delta) {
        JSONArray became = new JSONArray();
        for (String actId : groups.keySet()) {
            if ((onlyAct != null && !onlyAct.equals(actId)) || !available(actId, now)) {
                continue;
            }
            JSONObject info = info(actId);
            ActivityLedger.syncWallet(user, info, actId);
            boolean running = ActivityLedger.open(info, now, false);
            boolean rerun = info.getBooleanValue("isReplicate");
            JSONArray ids = groups.get(actId).getJSONArray("missionIds");
            for (int i = 0; ids != null && i < ids.size(); i++) {
                String id = ids.getString(i);
                JSONObject def = missions.get(id);
                Goal goal = goals.get(id);
                if (goal == null || !actId.equals(def.getString("missionGroup"))
                        || (event != null && stageId == null && !event.equals(goal.counter()))) {
                    continue;
                }
                JSONObject root = child(user, "mission");
                JSONObject bucket = child(child(root, "missions"), "ACTIVITY");
                child(root, "missionGroups").putIfAbsent(actId, 0);
                JSONObject node = child(bucket, id);
                if (node.getIntValue("state") == 3) {
                    continue;
                }
                JSONArray progress = node.getJSONArray("progress");
                if (progress == null || progress.isEmpty()) {
                    progress = new JSONArray();
                    progress.add(new JSONObject(true));
                    node.put("progress", progress);
                }
                node.put("state", 2);
                JSONObject p = progress.getJSONObject(0);
                int before = Math.max(0, Math.min(p.getIntValue("value"), goal.target()));
                int value = before;
                long cutoff = def.getLongValue("countEndTs");
                if (running && (cutoff <= 0 || now <= cutoff)) {
                    if (goal.counter() != null && goal.counter().equals(event)) {
                        value = (int) Math.min(goal.target(), (long) value + delta);
                    } else if (stageId != null && stars >= goal.stars() && stars >= 2
                            && goal.stages().contains(stageId) && value < goal.target()) {
                        value++;
                    }
                    // 原期旧存档缺失任务时补算；事件已更新关卡记录，取最大值而不重复相加。
                    if (goal.counter() == null && !rerun && value < goal.target()) {
                        value = Math.max(value, goal.history(user));
                    }
                }
                p.put("target", goal.target());
                p.put("value", value);
                if (before < goal.target() && value == goal.target()) {
                    became.add(id);
                }
            }
        }
        return became;
    }

    public enum Scope { ONE, ALL, GROUP }
    public record Claim(JSONObject user, JSONArray items, JSONArray claimed) {}

    private static boolean claimable(JSONObject node) {
        if (node == null || node.getIntValue("state") != 2) {
            return false;
        }
        JSONArray progress = node.getJSONArray("progress");
        if (progress == null || progress.isEmpty()) {
            return false;
        }
        for (int i = 0; i < progress.size(); i++) {
            JSONObject p = progress.getJSONObject(i);
            if (p == null || p.getIntValue("target") <= 0 || p.getIntValue("value") < p.getIntValue("target")) {
                return false;
            }
        }
        return true;
    }

    /** 只操作本次请求私有的存档副本。任一奖励无法完整入账时丢弃整次结果，不落库。 */
    public Claim claim(String save, Scope scope, String selectedId, String requestedAct, long now) {
        if (scope == null || selectedId == null || selectedId.isBlank()) {
            throw new IllegalArgumentException("缺少活动、任务或任务组 ID");
        }
        JSONObject selected = scope == Scope.ONE ? missions.get(selectedId) : null;
        String actId = selectedId;
        if (scope == Scope.ONE) {
            actId = selected == null ? null : selected.getString("missionGroup");
        }
        if (actId == null || !available(actId, now) || (requestedAct != null && !actId.equals(requestedAct))) {
            throw new IllegalArgumentException("活动不存在、期次不符或不在领奖期");
        }
        JSONObject group = groups.get(actId);
        JSONArray ids = group.getJSONArray("missionIds");
        if (ids == null || ids.isEmpty() || scope == Scope.ONE && !ids.contains(selectedId)) {
            throw new IllegalArgumentException("活动任务组配置不完整");
        }
        JSONObject user = JSONObject.parseObject(save);
        sync(user, now, null, 0, actId, null, 0);
        JSONObject root = child(user, "mission");
        JSONObject flags = child(root, "missionGroups");
        JSONObject bucket = child(child(root, "missions"), "ACTIVITY");
        JSONArray items = new JSONArray();
        JSONArray claimed = new JSONArray();
        boolean allClaimed = true;
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.getString(i);
            JSONObject def = missions.get(id);
            if (def == null || !actId.equals(def.getString("missionGroup"))) {
                throw new IllegalArgumentException("活动任务与任务组不匹配");
            }
            JSONObject node = bucket.getJSONObject(id);
            if ((scope == Scope.ALL || scope == Scope.ONE && selectedId.equals(id)) && claimable(node)) {
                MissionHelper.grantActivityRewards(user, def.getJSONArray("rewards"), table, actId, now, items);
                node.put("state", 3);
                claimed.add(id);
            }
            allClaimed &= node != null && node.getIntValue("state") == 3;
        }
        JSONArray bonus = group.getJSONArray("rewards");
        boolean hasBonus = bonus != null && !bonus.isEmpty();
        if (scope == Scope.GROUP) {
            if (!allClaimed || !hasBonus || flags.getIntValue(actId) != 0) {
                throw new IllegalArgumentException("该活动组没有可领取的阶段奖励");
            }
            MissionHelper.grantActivityRewards(user, bonus, table, actId, now, items);
            flags.put(actId, 1);
        } else if (claimed.isEmpty()) {
            throw new IllegalArgumentException("没有可领取的活动任务");
        } else if (allClaimed && !hasBonus) {
            flags.put(actId, 1);
        }
        ActivityLedger.syncWallet(user, info(actId), actId);
        return new Claim(user, items, claimed);
    }
}
