package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.hypergryph.arknights.game.GrowthRules.number;

/**
 * In-process boundary for an authoritative local battle engine. The network
 * client, its stats, replay and editable squad are NOT such an engine. A build
 * without a trusted producer leaves the old, untracked unlock policy intact.
 *
 * The producer must supply the complete roster and ordered events, including
 * supports and losses, not just positive counters. Seal on the detached save
 * for the open reservation and commit through UserSnapshot. Only bounded
 * credits are retained, never the event stream or any client-provided record.
 */
final class ModuleBattle {
    private ModuleBattle() {}
    private static final String SEALED = "_moduleCredits";
    private static final Set<String> STAGES = Set.of("MAIN", "SUB", "DAILY", "ACTIVITY");

    record Member(int instance, String form, boolean support) {}
    // DEPLOY/KILL/DAMAGE use the actor or one of its own summoned units as key.
    // CAST uses skill ID. The three typed channels use independent table codes.
    enum Kind { DEPLOY, RETREAT, DEFEAT, CAST, KILL, DAMAGE, IMPAIRMENT, DAMAGE_TYPE, BURST }
    record Event(String form, Kind kind, String key, int amount) {}
    record Report(String battleId, String stage, int stars, List<Member> members, List<Event> events) {
        Report {
            members = List.copyOf(members);
            events = List.copyOf(events);
        }
    }

    static final class Actor {
        final Member member;
        final JSONObject definition;
        private final Map<Kind, Map<String, Integer>> sums = new HashMap<>();
        private boolean active;
        private int first;
        Actor(Member member, JSONObject definition) {
            this.member = member;
            this.definition = definition;
        }
        boolean deployed() { return first > 0; }
        boolean first() { return first == 1; }
        boolean defeated() { return count(Kind.DEFEAT, member.form) != 0; }
        boolean stayed() { return !defeated() && count(Kind.RETREAT, member.form) == 0; }
        int count(Kind kind, String key) {
            return sums.getOrDefault(kind, Map.of()).getOrDefault(key, 0);
        }
        int sum(Kind kind, Set<String> keys) {
            long total = 0;
            for (String key : keys) total += count(kind, key);
            return (int) Math.min(Integer.MAX_VALUE, total);
        }
        private boolean accept(Event e, int order) {
            if (e.kind == null || e.amount <= 0 || e.key == null || e.key.isBlank()) return false;
            boolean self = member.form.equals(e.key);
            if (e.kind == Kind.DEPLOY && self) {
                if (active || e.amount != 1) return false;
                if (first == 0) first = order;
                active = true;
            } else {
                if (!active) return false;
                switch (e.kind) {
                    case DEPLOY -> { if (!e.key.startsWith("token_")) return false; }
                    case RETREAT, DEFEAT -> {
                        if (!self || e.amount != 1) return false;
                        active = false;
                    }
                    case DAMAGE, KILL -> {
                        if (!self && (!e.key.startsWith("token_") || count(Kind.DEPLOY, e.key) == 0)) return false;
                    }
                    case CAST -> { if (!ModuleRule.skill(e.key)) return false; }
                    default -> { if (number(e.key) < 1) return false; }
                }
            }
            sums.computeIfAbsent(e.kind, k -> new HashMap<>()).merge(e.key, e.amount,
                    (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
            return true;
        }
    }

    static JSONObject object(JSONObject parent, String key) {
        return parent != null && key != null && parent.get(key) instanceof JSONObject o ? o : null;
    }

    private static JSONObject operator(JSONObject user, int instance) {
        return object(object(object(user, "troop"), "chars"), Integer.toString(instance));
    }

    private static JSONObject form(JSONObject op, String id) {
        if (op == null || id == null || id.isBlank()) return null;
        String active = op.getString("currentTmpl");
        if (active == null || active.isBlank()) active = op.getString("charId");
        if (!id.equals(active)) return null;
        JSONObject forms = object(op, "tmpl");
        return forms == null || forms.isEmpty() ? (id.equals(op.get("charId")) ? op : null) : object(forms, id);
    }

    private static Map<String, Actor> roster(JSONObject user, Report report, boolean assist) {
        Map<String, Actor> team = new LinkedHashMap<>();
        int supports = 0;
        for (Member m : report.members) {
            if (m.form == null || m.form.isBlank() || team.containsKey(m.form)) return Map.of();
            if (m.support) {
                if (m.instance != 0 || ++supports > 1) return Map.of();
            } else if (m.instance < 1 || form(operator(user, m.instance), m.form) == null) {
                return Map.of();
            }
            JSONObject def = object(ArknightsApplication.characterJson, m.form);
            if (def == null) def = object(object(ArknightsApplication.charPatchTable, "patchChars"), m.form);
            if (def == null) return Map.of();
            team.put(m.form, new Actor(m, def));
        }
        if (assist != (supports == 1)) return Map.of();
        int order = 1;
        for (Event e : report.events) {
            Actor actor = team.get(e.form);
            if (actor == null || !actor.accept(e, order)) return Map.of();
            if (e.kind == Kind.DEPLOY && e.form.equals(e.key)) order++;
        }
        return team;
    }

    private static boolean eligible(JSONObject pending, String stage, int stars) {
        JSONObject config = object(ArknightsApplication.serverConfig, "battle");
        JSONObject def = object(ArknightsApplication.stageTable, stage);
        return pending != null && stage != null && stage.equals(pending.get("stageId"))
                && stars >= 2 && stars <= 3 && def != null && stage.equals(def.get("stageId"))
                && def.get("stageType") instanceof String type
                && STAGES.contains(type) && !def.getBooleanValue("isStoryOnly")
                && config != null && !config.getBooleanValue("debug")
                && !pending.getBooleanValue("practice") && !pending.getBooleanValue("replay");
    }

    /** Call only from trusted Java code; no HTTP binding or raw report JSON. */
    static boolean seal(JSONObject user, Report report) {
        if (user == null || report == null) return false;
        JSONObject pending = QuestBattle.reservation(user, report.battleId);
        if (!eligible(pending, report.stage, report.stars) || pending.containsKey(SEALED)) return false;
        Map<String, Actor> team = roster(user, report, pending.getBooleanValue("assist"));
        if (team.isEmpty()) return false;
        JSONObject gains = new JSONObject(true);
        for (Actor actor : team.values()) {
            Member m = actor.member;
            if (m.support || !actor.deployed()) continue;
            JSONObject op = operator(user, m.instance);
            JSONObject slots = object(form(op, m.form), "equip");
            if (slots == null) continue;
            for (String id : slots.keySet()) {
                List<ModuleRule> group = ModuleRule.group(op, m.form, slots, id);
                for (ModuleRule rule : group) {
                    int add = rule.score(actor, team.values(), report.stage, report.stars);
                    if (add == 0) continue;
                    JSONObject gain = new JSONObject(true);
                    gain.put("instance", m.instance);
                    gain.put("form", m.form);
                    gain.put("module", id);
                    gain.put("criteria", rule.criteria());
                    gain.put("amount", add);
                    gains.put(rule.id(), gain);
                }
            }
        }
        JSONObject sealed = new JSONObject(true);
        sealed.put("battleId", report.battleId);
        sealed.put("stage", report.stage);
        sealed.put("stars", report.stars);
        sealed.put("gains", gains);
        pending.put(SEALED, sealed);
        return true;
    }

    /** Called after QuestBattle.finish consumes this exact reservation, before its single CAS. */
    static JSONObject consume(JSONObject user, JSONObject reservation, QuestBattle.Finish result) {
        JSONObject sealed = object(reservation, SEALED);
        if (sealed == null || result.practice() || result.replay() ||
                !eligible(reservation, result.stageId(), result.stars())) return null;
        reservation.remove(SEALED);
        if (!Objects.equals(sealed.get("battleId"), reservation.get("battleId"))
                || !result.stageId().equals(sealed.get("stage")) || number(sealed.get("stars")) != result.stars()) return null;
        JSONObject gains = object(sealed, "gains");
        if (gains == null || gains.isEmpty()) return null;
        JSONObject equipment = object(user, "equipment");
        if (equipment == null && user.containsKey("equipment")) return null;
        if (equipment == null) equipment = new JSONObject(true);
        JSONObject missions = object(equipment, "missions");
        if (missions == null && equipment.containsKey("missions")) return null;
        if (missions == null) missions = new JSONObject(true);
        JSONObject changed = new JSONObject(true);
        for (String key : gains.keySet()) {
            JSONObject gain = object(gains, key);
            if (gain == null || !(gain.get("form") instanceof String form)
                    || !(gain.get("module") instanceof String module)) continue;
            int instance = number(gain.get("instance"));
            int amount = number(gain.get("amount"));
            if (instance < 1 || amount < 1) continue;
            JSONObject op = operator(user, instance);
            JSONObject slots = object(form(op, form), "equip");
            for (ModuleRule rule : ModuleRule.group(op, form, slots, module)) {
                if (!rule.id().equals(key) || !rule.criteria().equals(gain.get("criteria"))
                        || amount > rule.target()) continue;
                JSONObject next = advance(missions, rule, amount);
                if (next != null) changed.put(key, next);
            }
        }
        if (changed.isEmpty()) return null;
        missions.putAll(changed);
        equipment.put("missions", missions);
        user.put("equipment", equipment);
        JSONObject delta = new JSONObject(true);
        delta.put("missions", changed);
        return delta;
    }

    private static JSONObject advance(JSONObject missions, ModuleRule rule, int amount) {
        JSONObject record = object(missions, rule.id());
        JSONObject part;
        int before = 0;
        if (record == null) {
            if (missions.containsKey(rule.id())) return null;
            record = new JSONObject(true);
            record.put("state", 2);
            part = new JSONObject(true);
            part.put("target", rule.target());
            JSONArray progress = new JSONArray();
            progress.add(part);
            record.put("progress", progress);
        } else {
            if (number(record.get("state")) != 2 || !(record.get("progress") instanceof JSONArray progress)
                    || progress.size() != 1 || !(progress.get(0) instanceof JSONObject existing)
                    || number(existing.get("target")) != rule.target()) return null;
            part = existing;
            before = number(part.get("value"));
            if (before < 0 || before >= rule.target()) return null;
        }
        part.put("value", (int) Math.min(rule.target(), (long) before + amount));
        return record;
    }
}
