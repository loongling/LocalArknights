package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.file.IOTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** The same prerequisite checks are used on a live clear, a story and a save repair. */
final class QuestProgression {
    static final Set<String> MAIN = Set.of("MAIN", "SUB", "SPECIAL_STORY");
    static final Set<String> REGULAR = Set.of("MAIN", "SUB", "SPECIAL_STORY", "DAILY", "ACTIVITY");

    private final JSONObject user;
    private final JSONObject stages;
    private final JSONObject table;
    private final JSONObject zones;
    private final JSONObject retro;
    private final long now;
    private final JSONArray ids;
    private final JSONArray entries;

    private static JSONObject zoneTable;
    private static long zoneTableTs;

    private static synchronized JSONObject loadZones() {
        long version = ArknightsApplication.lastReloadTs;
        if (zoneTable == null || zoneTableTs != version) {
            Path file = Path.of(System.getProperty("user.dir"), "data", "excel", "zone_table.json");
            JSONObject loaded = Files.isRegularFile(file) ? IOTools.ReadJsonFile(file.toString()) : null;
            zoneTable = loaded == null ? new JSONObject() : loaded;
            zoneTableTs = version;
        }
        return zoneTable;
    }

    static QuestProgression forSave(JSONObject user, JSONArray ids, JSONArray entries) {
        return new QuestProgression(user, ArknightsApplication.stageTable, loadZones(),
                ArknightsApplication.retroTable, ArknightsApplication.getTimestamp(), ids, entries);
    }

    QuestProgression(JSONObject user, JSONObject table, JSONObject zones, JSONObject retro,
                     long now, JSONArray ids, JSONArray entries) {
        this.user = user;
        JSONObject dungeon = user == null ? null : user.getJSONObject("dungeon");
        stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        this.table = table;
        this.zones = zones;
        this.retro = retro;
        this.now = now;
        this.ids = ids;
        this.entries = entries;
    }

    private static List<String> sorted(JSONObject object) {
        if (object == null) return Collections.emptyList();
        List<String> keys = new ArrayList<>(object.keySet());
        Collections.sort(keys);
        return keys;
    }

    private int state(String id) {
        JSONObject entry = stages == null || id == null ? null : stages.getJSONObject(id);
        return entry == null ? 0 : entry.getIntValue("state");
    }

    boolean meets(JSONArray conditions) {
        if (conditions == null || conditions.isEmpty()) return false;
        for (int i = 0; i < conditions.size(); i++) {
            JSONObject condition = conditions.getJSONObject(i);
            if (condition == null || table == null || condition.getString("stageId") == null
                    || !table.containsKey(condition.getString("stageId"))) return false;
            String rule = condition.getString("completeState");
            int value = state(condition.getString("stageId"));
            if ("PASS".equals(rule)) {
                if (value < 2) return false;
            } else if ("COMPLETE".equals(rule)) {
                if (value < 3) return false;
            } else {
                return false;
            }
        }
        return true;
    }

    private boolean unlockedRetro(String id) {
        JSONObject list = retro == null ? null : retro.getJSONObject("stageList");
        JSONObject stage = list == null ? null : list.getJSONObject(id);
        JSONObject map = retro == null ? null : retro.getJSONObject("zoneToRetro");
        String key = stage == null || map == null ? null : map.getString(stage.getString("zoneId"));
        JSONObject owned = user.getJSONObject("retro");
        JSONObject blocks = owned == null ? null : owned.getJSONObject("block");
        JSONObject block = key == null || blocks == null ? null : blocks.getJSONObject(key);
        return block != null && Integer.valueOf(0).equals(block.getInteger("locked"));
    }

    private boolean withinWindow(String id, JSONObject cfg) {
        String zone = cfg.getString("zoneId");
        if ("ACTIVITY".equals(cfg.getString("stageType"))) {
            JSONObject periods = zones == null ? null : zones.getJSONObject("zoneValidInfo");
            JSONObject period = periods == null || zone == null ? null : periods.getJSONObject(zone);
            // Historical stages may still be available in an unlocked permanent block.
            if (period != null) {
                long end = period.getLongValue("endTs");
                return now >= period.getLongValue("startTs") && (end == -1 || now <= end)
                        || unlockedRetro(id);
            }
        } else if ("MAIN".equals(cfg.getString("stageType"))) {
            JSONObject lines = zones == null ? null : zones.getJSONObject("mainlineAdditionInfo");
            JSONObject line = lines == null || zone == null ? null : lines.getJSONObject(zone);
            if (line != null && line.getLongValue("zoneOpenTime") > now) return false;
        }
        return true;
    }

    boolean canStart(String id) {
        if (id == null || table == null || stages == null || stages.getJSONObject(id) == null) return false;
        JSONObject cfg = table.getJSONObject(id);
        if (cfg == null || !withinWindow(id, cfg)) return false;
        JSONArray conditions = cfg.getJSONArray("unlockCondition");
        // Retain already-earned clears on imported saves, but not unopened stale hard-mode records.
        return state(id) >= 2 || conditions == null || conditions.isEmpty() || meets(conditions);
    }

    /** Only known targets. Hand-written edges may supplement, never override, table prerequisites. */
    private boolean add(String id, boolean explicitEdge) {
        if (id == null || id.isBlank() || stages == null || stages.containsKey(id) || table == null) return false;
        JSONObject cfg = table.getJSONObject(id);
        if (cfg == null) return false;
        JSONArray conditions = cfg.getJSONArray("unlockCondition");
        if ((conditions == null || conditions.isEmpty()) ? !explicitEdge : !meets(conditions)) return false;
        if (!withinWindow(id, cfg)) return false;
        JSONObject entry = ArknightsApplication.newStageRecord(id);
        entry.put("noCostCnt", Math.max(0, cfg.getIntValue("apProtectTimes")));
        stages.put(id, entry);
        publish(id, entry);
        if ("MAIN".equals(cfg.getString("stageType"))) quest.maybeAdvanceMainStageProgress(user, id);
        return true;
    }

    private void publish(String id, JSONObject entry) {
        if (ids != null && !ids.contains(id)) ids.add(id);
        if (entries != null) entries.add(entry);
    }

    int manual(String id, JSONObject edges) {
        int stars = state(id);
        if (stars < 2 || edges == null || table == null || !table.containsKey(id)) return 0;
        int added = 0;
        for (String key : List.of("next", "sub", "star", "hard")) {
            if (stars < 3 && ("star".equals(key) || "hard".equals(key))) continue;
            if (add(edges.getString(key), true)) added++;
        }
        return added;
    }

    int manualAll(JSONObject chains) {
        int added = 0;
        if (chains != null) {
            for (String id : sorted(stages)) added += manual(id, chains.getJSONObject(id));
        }
        return added;
    }

    int conditions(Set<String> types) {
        if (stages == null || table == null) return 0;
        int added = 0;
        // Unlocking adds state=0, so it cannot itself satisfy PASS/COMPLETE.
        // All companion clear marks are applied before this single pass.
        for (String id : sorted(table)) {
            if (stages.containsKey(id)) continue;
            JSONObject cfg = table.getJSONObject(id);
            String type = cfg == null ? null : cfg.getString("stageType");
            if (type != null && types.contains(type) && add(id, false)) added++;
        }
        return added;
    }

    /** Chapter starts such as st_12-01 have no unlockCondition; zone_table gives the predecessor. */
    int chapters() {
        JSONObject lines = zones == null ? null : zones.getJSONObject("mainlineAdditionInfo");
        int added = 0;
        for (String zone : sorted(lines)) {
            JSONObject line = lines.getJSONObject(zone);
            if (line == null || line.getLongValue("zoneOpenTime") > now) continue;
            String previous = line.getString("preposedZoneId");
            JSONObject prev = previous == null ? null : lines.getJSONObject(previous);
            String previousEnd = prev == null ? null : prev.getString("endStageId");
            String start = line.getString("startStageId");
            if (previousEnd != null && state(previousEnd) >= 2 && add(start, true)) {
                added++;
                JSONObject status = user.getJSONObject("status");
                if (status != null && previousEnd.equals(status.getString("mainStageProgress"))) {
                    status.put("mainStageProgress", start);
                }
            }
        }
        return added;
    }

    int campaign(JSONObject chains) {
        int added = 0;
        for (String id : sorted(chains)) {
            JSONObject cfg = chains.getJSONObject(id);
            if (cfg != null && state(cfg.getString("unlock")) >= 2 && add(id, true)) added++;
        }
        return added;
    }

    int companions(String id) {
        if (id == null || table == null || state(id) < 2) return 0;
        JSONObject source = table.getJSONObject(id);
        if (source == null) return 0;
        String kind = source.getString("diffGroup");
        boolean tough = "TOUGH".equals(kind) && id.startsWith("tough_");
        if (!tough && !("NORMAL".equals(kind) && id.startsWith("main_"))) return 0;
        String suffix = id.substring(id.indexOf('_') + 1);
        int best = Math.min(3, state(id));
        int marked = 0;
        for (String prefix : tough ? List.of("main_", "easy_") : List.of("easy_")) {
            String target = prefix + suffix;
            JSONObject cfg = table.getJSONObject(target);
            String expected = "easy_".equals(prefix) ? "EASY" : "NORMAL";
            if (cfg == null || !expected.equals(cfg.getString("diffGroup")) || state(target) >= best) continue;
            JSONObject entry = stages.getJSONObject(target);
            if (entry == null) {
                entry = ArknightsApplication.newStageRecord(target);
                stages.put(target, entry);
            }
            entry.put("state", best);
            entry.put("completeTimes", Math.max(1, entry.getIntValue("completeTimes")));
            publish(target, entry);
            marked++;
        }
        return marked;
    }

    int[] repair(JSONObject chains) {
        int marked = 0;
        for (String id : sorted(stages)) marked += companions(id);
        int unlocked = manualAll(chains) + chapters() + conditions(REGULAR);
        return new int[]{marked, unlocked};
    }
}
