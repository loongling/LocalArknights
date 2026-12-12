package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.work.processArray;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Training is asymmetric: only the assistant provides a buff, to a specific trainee. */
final class TrainingModifiers {
    private final JSONObject training;
    private final JSONObject operators;
    private final JSONObject buffs;
    private final JSONObject terms;
    private final JSONObject branches;

    TrainingModifiers(JSONObject training, JSONObject operators, JSONObject buffs,
                      JSONObject terms, JSONObject branches) {
        this.training = training;
        this.operators = operators;
        this.buffs = buffs;
        this.terms = terms;
        this.branches = branches;
    }

    static TrainingModifiers load(JSONObject building) {
        return new TrainingModifiers(building.getJSONObject("trainingData"), building.getJSONObject("chars"),
                building.getJSONObject("buffs"), section("gamedata_const", "termDescriptionDict"),
                section("uniequip_table", "subProfDict"));
    }

    private static JSONObject section(String file, String key) {
        try {
            Path path = Path.of(System.getProperty("user.dir"), "data", "excel", file + ".json");
            return JSONObject.parseObject(Files.readString(path)).getJSONObject(key);
        } catch (IOException | RuntimeException e) {
            ArknightsApplication.LOGGER.warn("[training] {} unavailable; skipping associated bonuses", key);
            return null;
        }
    }

    int roomLimit(int roomLevel) {
        JSONArray phases = training == null ? null : training.getJSONArray("phases");
        if (phases == null || roomLevel < 1 || roomLevel > phases.size()) return 0;
        return phases.getJSONObject(roomLevel - 1).getIntValue("specSkillLvlLimit");
    }

    record Rate(int bonusPercent, int extraMoodCost) {
        double speed() { return (100 + bonusPercent) / 100.0; }
    }

    // Only the base percent and profession list are structured. Match known CN
    // condition clauses, never a generic "first number" in the description.
    private static final Pattern MASTERY = Pattern.compile("训练专精技能至(\\d+)级");
    private static final Pattern SPECIALTY = Pattern.compile("分支为([^，]+)，");
    private static final Pattern BONUS = Pattern.compile("训练速度(?:额外)?\\+(\\d{1,3})%");
    private static final Pattern ROSTER = Pattern.compile("每名<\\$(cc\\.(?:g|tag)\\.[\\w]+)>");
    private static final Pattern COUNT = Pattern.compile("训练速度\\+(\\d{1,3})%（最多生效(\\d{1,2})名）");
    private static final Pattern MOOD = Pattern.compile("心情每小时消耗\\+(\\d{1,2})");

    Rate rate(JSONObject user, int trainerId, String traineeForm, int targetLevel) {
        JSONObject building = user.getJSONObject("building");
        JSONObject roster = user.getJSONObject("troop").getJSONObject("chars");
        JSONObject trainee = processArray.charDef(traineeForm);
        if (trainee == null || building == null || roster == null) return new Rate(0, 0);
        int percent = targetLevel > 0 ? controlBonus(building, roster) : 0;
        JSONObject trainer = roster.getJSONObject(String.valueOf(trainerId));
        if (trainerId <= 0 || trainer == null || !hasMood(building, trainerId)) return new Rate(percent, 0);
        if (training != null) percent += (int) Math.round(training.getDoubleValue("basicSpeedBuff") * 100);
        int mood = 0;
        for (JSONObject buff : activeBuffs(trainer, "TRAINING")) {
            String id = buff.getString("buffId");
            if (id == null) continue;
            JSONArray targets = buff.getJSONArray("targets");
            if (targets != null && !targets.isEmpty() && !targets.contains(trainee.getString("profession"))) continue;
            String raw = buff.getString("description");
            String description = raw == null ? "" : raw.replaceAll("<[^>]+>", "");
            Matcher level = MASTERY.matcher(description);
            boolean limited = level.find();
            boolean matches = limited && GrowthRules.number(level.group(1)) == targetLevel;
            Matcher cost = MOOD.matcher(description);
            if (targetLevel > 0 && (!limited || matches) && cost.find()) mood += Integer.parseInt(cost.group(1));
            if (!id.startsWith("train_spd")) continue;

            Matcher group = ROSTER.matcher(raw == null ? "" : raw);
            if (group.find()) {
                Matcher count = COUNT.matcher(description);
                if (count.find()) {
                    int members = stationedMembers(building, roster, group.group(1));
                    percent += Math.min(members, Integer.parseInt(count.group(2))) * Integer.parseInt(count.group(1));
                }
                continue;
            }
            // Saved counters for ambient resources and one-shot effects are not
            // ordinary speed buffs. Don't invent a permanent percent for them.
            if (id.startsWith("train_spd_bd") || id.startsWith("train_spd_reduceTime")) continue;

            int base = Math.max(0, buff.getIntValue("efficiency"));
            Matcher branch = SPECIALTY.matcher(description);
            boolean byBranch = branch.find();
            boolean branchMatched = byBranch && branchMatches(trainee, branch.group(1));
            if (id.startsWith("train_spd_branches")) {
                if (branchMatched) percent += base;
                continue;
            }
            percent += base;
            if (matches || branchMatched) {
                Matcher extra = BONUS.matcher(description);
                while (extra.find()) {
                    if (extra.group().contains("额外") || base == 0) percent += Integer.parseInt(extra.group(1));
                }
            }
        }
        return new Rate(percent, mood);
    }

    private boolean branchMatches(JSONObject trainee, String names) {
        JSONObject branch = branches == null ? null : branches.getJSONObject(trainee.getString("subProfessionId"));
        if (branch == null) return false;
        for (String name : names.split("或")) if (name.equals(branch.getString("subProfessionName"))) return true;
        return false;
    }

    private static boolean hasMood(JSONObject building, int instId) {
        JSONObject chars = building.getJSONObject("chars");
        JSONObject entry = chars == null ? null : chars.getJSONObject(String.valueOf(instId));
        return entry == null || !entry.containsKey("ap") || entry.getIntValue("ap") > 0;
    }

    private List<JSONObject> activeBuffs(JSONObject operator, String room) {
        List<JSONObject> active = new ArrayList<>();
        JSONObject info = operators == null ? null : operators.getJSONObject(operator.getString("charId"));
        JSONArray groups = info == null ? null : info.getJSONArray("buffChar");
        if (groups == null || buffs == null) return active;
        for (Object group : groups) {
            if (!(group instanceof JSONObject row) || !(row.get("buffData") instanceof JSONArray levels)) continue;
            // The last unlocked entry replaces its predecessors within the group.
            for (int i = levels.size() - 1; i >= 0; i--) {
                JSONObject entry = levels.getJSONObject(i);
                if (entry == null) continue;
                JSONObject cond = entry.getJSONObject("cond");
                if (cond != null && !GrowthRules.eligible(operator, cond.getString("phase"), cond.get("level"))) continue;
                JSONObject buff = buffs.getJSONObject(entry.getString("buffId"));
                if (buff != null && room.equals(buff.getString("roomType"))) active.add(buff);
                break;
            }
        }
        return active;
    }

    private int controlBonus(JSONObject building, JSONObject roster) {
        int best = 0;
        for (int id : stationed(building, true)) {
            JSONObject operator = roster.getJSONObject(String.valueOf(id));
            if (operator == null || !hasMood(building, id)) continue;
            for (JSONObject buff : activeBuffs(operator, "CONTROL")) {
                String key = buff.getString("buffId");
                String raw = buff.getString("description");
                if (key == null || !key.startsWith("control_train_spd[") || raw == null) continue;
                Matcher percent = BONUS.matcher(raw.replaceAll("<[^>]+>", ""));
                if (percent.find()) best = Math.max(best, Integer.parseInt(percent.group(1)));
            }
        }
        return best;
    }

    private int stationedMembers(JSONObject building, JSONObject roster, String termId) {
        JSONObject term = terms == null ? null : terms.getJSONObject(termId);
        String desc = term == null ? null : term.getString("description");
        if (desc == null || !desc.startsWith("包含以下干员\n")) return 0;
        // The config's term roster can differ from a nation/group ID (including alternate forms).
        List<String> names = List.of(desc.substring(desc.indexOf('\n') + 1).trim().split("、"));
        int count = 0;
        for (int id : stationed(building, false)) {
            JSONObject operator = roster.getJSONObject(String.valueOf(id));
            JSONObject def = operator == null ? null : processArray.charDef(operator.getString("charId"));
            if (def != null && def.getString("name") != null && names.contains(def.getString("name"))) count++;
        }
        return count;
    }

    private static Set<Integer> stationed(JSONObject building, boolean controlOnly) {
        Set<Integer> ids = new HashSet<>();
        JSONObject slots = building.getJSONObject("roomSlots");
        if (slots == null) return ids;
        for (Object value : slots.values()) {
            if (!(value instanceof JSONObject slot) || slot.getIntValue("state") != 2) continue;
            String room = slot.getString("roomId");
            if (room == null || "PRIVATE".equals(room) || controlOnly && !"CONTROL".equals(room)) continue;
            JSONArray members = slot.getJSONArray("charInstIds");
            if (members == null) continue;
            for (Object member : members) {
                int id = GrowthRules.number(member);
                if (id > 0) ids.add(id);
            }
        }
        return ids;
    }
}
