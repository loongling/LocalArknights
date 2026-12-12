package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.game.ModuleBattle.Actor;
import com.hypergryph.arknights.game.ModuleBattle.Kind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntBiFunction;

import static com.hypergryph.arknights.game.GrowthRules.number;
import static com.hypergryph.arknights.game.ModuleBattle.Kind.*;
import static com.hypergryph.arknights.game.ModuleBattle.object;

/**
 * Strict, data-driven subset of uniequip_table.missionList. No text scraping.
 * EventStageMore, EventStageKill, EventTotal and EventBattleMore require
 * separate event-selector semantics (e.g. enemy tags and cause of death).
 * They are deliberately not approximated by aggregate kills or generic casts.
 * With the Dec. 2026 snapshot: 28/32 template types, 829/986 rows understood;
 * 357/493 mission-bearing modules have complete rule sets (714 rows).
 * This is rule coverage, not evidence that a simulation emitted any events.
 */
record ModuleRule(String id, String criteria, int target, String stage, ToIntBiFunction<Actor, List<Actor>> measure) {
    private static final Set<String> JOBS = Set.of("PIONEER", "WARRIOR", "TANK", "SNIPER",
            "CASTER", "MEDIC", "SUPPORT", "SPECIAL");

    /** The existing growth gate requires ALL tasks as soon as ANY task is
     * tracked. Never start tracking half a module if another row is unknown. */
    static List<ModuleRule> group(JSONObject op, String form, JSONObject slots, String module) {
        JSONObject def = object(ArknightsApplication.uniequipTable, module);
        JSONObject slot = object(slots, module);
        if (op == null || def == null || slot == null || number(slot.get("locked")) != 1
                || !module.equals(def.get("uniEquipId")) || !"ADVANCED".equals(def.get("type"))
                || !Boolean.TRUE.equals(def.get("hasUnlockMission"))
                || !(def.get("charId") instanceof String owner) || !owner.equals(op.get("charId"))
                || !form.equals(def.get("tmplId") == null ? owner : def.get("tmplId"))
                || !GrowthRules.eligible(op, def.getString("showEvolvePhase"), def.get("showLevel"))
                || !(def.get("missionList") instanceof JSONArray ids) || ids.isEmpty()) return List.of();
        List<ModuleRule> rules = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object key : ids) {
            if (!(key instanceof String id) || id.isBlank() || !seen.add(id)) return List.of();
            JSONObject row = object(ArknightsApplication.uniequipMissionTable, id);
            if (row == null || !module.equals(row.get("uniEquipId")) || !id.equals(row.get("uniEquipMissionId"))) {
                return List.of();
            }
            ModuleRule rule = compile(id, row, form);
            if (rule == null) return List.of();
            rules.add(rule);
        }
        return rules;
    }

    int score(Actor actor, Collection<Actor> team, String stageId, int stars) {
        if (!actor.deployed() || actor.member.support() || stars < 2 || stars > 3
                || stage != null && (!stage.equals(stageId) || stars != 3)) return 0;
        List<Actor> others = team.stream().filter(a -> a != actor).toList();
        return Math.min(target, measure.applyAsInt(actor, others));
    }

    static ModuleRule compile(String id, JSONObject row, String form) {
        if (!(row.get("template") instanceof String template) || !(row.get("paramList") instanceof JSONArray values)) {
            return null;
        }
        String[] p = new String[values.size()];
        for (int i = 0; i < p.length; i++) {
            if (!(values.get(i) instanceof String value) || value.isBlank()) return null;
            p[i] = value;
        }
        String stage = null;
        int target;
        ToIntBiFunction<Actor, List<Actor>> measure;
        try {
            // For each supported template check the exact arity, owner and numeric domains.
            // "Stage" is not a reliable indicator: DeployStage and SquadProStage count battles.
            switch (template) {
                case "EquipmentSkillCast" -> {
                    require(p.length == 4 && form.equals(p[0]) && form.equals(p[3]));
                    target = positive(p[2]);
                    measure = total(CAST, ids(p[1], form, true), 0);
                }
                case "EquipmentSkillCastBattle" -> {
                    require(p.length == 4 && form.equals(p[3]));
                    target = positive(p[0]);
                    measure = total(CAST, ids(p[1], form, true), positive(p[2]));
                }
                case "EquipmentCharKilled", "EquipmentDamageTotalWithToken" -> {
                    require(p.length == 3 && form.equals(p[2]));
                    target = positive(p[1]);
                    measure = total(template.equals("EquipmentCharKilled") ? KILL : DAMAGE, ids(p[0], form, false), 0);
                }
                case "EquipmentDamageTotal", "EquipmentDamageTypeTotal", "EquipmentElementBurst" -> {
                    require(p.length == 3 && form.equals(p[0]));
                    target = positive(p[1]);
                    measure = channel(template, p[2], form, 0);
                }
                case "EquipmentDeployTotal" -> {
                    require(p.length == 3 && form.equals(p[2]));
                    target = positive(p[0]);
                    measure = total(DEPLOY, ids(p[1], form, false), 0);
                }
                case "EquipmentDeployStage" -> {
                    require(p.length == 4 && form.equals(p[3]));
                    target = positive(p[0]);
                    measure = total(DEPLOY, ids(p[2], form, false), positive(p[1]));
                }
                case "EquipmentBattleCharKilled", "EquipmentBattleCharDamage" -> {
                    require(p.length == 3 && p[1].split(",", -1)[0].equals(form));
                    target = positive(p[0]);
                    measure = total(template.endsWith("Killed") ? KILL : DAMAGE,
                            ids(p[1].replace(',', ';'), form, false), positive(p[2]));
                }
                case "EquipmentDeployCharOrder" -> {
                    require(p.length == 3 && form.equals(p[2]) && "1".equals(p[1]));
                    target = positive(p[0]);
                    measure = (a, others) -> a.first() ? 1 : 0;
                }
                case "EquipmentDeployCharAndKillCnt" -> {
                    require(p.length == 5 && form.equals(p[2]) && form.equals(p[3]));
                    target = positive(p[0]);
                    int deploys = positive(p[1]), kills = positive(p[4]);
                    measure = (a, others) -> a.count(DEPLOY, form) >= deploys && a.count(KILL, form) >= kills ? 1 : 0;
                }
                case "EquipmentSquadProStage", "EquipmentSquadStarStage" -> {
                    require(p.length == 3 && form.equals(p[1]));
                    target = positive(p[0]);
                    measure = squad(template, p[2]);
                }
                default -> {
                    require(p.length >= 3 && "3".equals(p[0]) && p[1].equals(row.get("jumpStageId")));
                    stage = p[1];
                    target = 1;
                    measure = stageCondition(template, p, form);
                }
            }
            require(stage != null || row.get("jumpStageId") == null);
            return new ModuleRule(id, template + values.toJSONString(), target, stage, measure);
        } catch (IllegalArgumentException badRule) {
            return null;
        }
    }

    private static ToIntBiFunction<Actor, List<Actor>> stageCondition(String template, String[] p, String form) {
        if (template.equals("EquipmentSkillCastStage") || template.equals("EquipmentCharKilledStage")) {
            require(p.length == 5 && form.equals(p[4]));
            boolean skill = template.equals("EquipmentSkillCastStage");
            return total(skill ? CAST : KILL, ids(p[2], form, skill), positive(p[3]));
        }
        require(form.equals(p[2]));
        if (template.equals("EquipmentSquadNoAnyDead")) {
            require(p.length == 3);
            return (a, others) -> !a.defeated() && others.stream().noneMatch(Actor::defeated) ? 1 : 0;
        }
        if (template.equals("EquipmentDamageStage") || template.equals("EquipmentDamageTypeStage")
                || template.equals("EquipmentElementBurstStage")) {
            require(p.length == 5);
            return channel(template, p[4], form, positive(p[3]));
        }
        require(p.length == 4);
        return switch (template) {
            case "EquipmentSquadNum" -> {
                int max = nonnegative(p[3]);
                yield (a, others) -> others.size() <= max ? 1 : 0;
            }
            case "EquipmentStageDeployCntAndSpec" -> {
                int max = nonnegative(p[3]);
                yield (a, others) -> others.stream().filter(Actor::deployed).count() <= max ? 1 : 0;
            }
            case "EquipmentDeployOneNoEvac" -> {
                require("1".equals(p[3]));
                yield (a, others) -> a.first() && a.stayed() ? 1 : 0;
            }
            case "EquipmentSquadProEx" -> {
                Set<String> excluded = Set.of(p[3].split(";", -1));
                require(JOBS.containsAll(excluded));
                yield (a, others) -> others.stream().allMatch(o -> o.definition.get("profession") instanceof String job
                        && JOBS.contains(job) && !excluded.contains(job)) ? 1 : 0;
            }
            case "EquipmentSquadPro", "EquipmentSquadPos", "EquipmentSquadStar" -> squad(template, p[3]);
            default -> throw new IllegalArgumentException();
        };
    }

    private static ToIntBiFunction<Actor, List<Actor>> squad(String template, String spec) {
        boolean star = template.contains("Star");
        String attribute = star ? "rarity" : template.endsWith("Pos") ? "position" : "profession";
        Map<String, Integer> limits = new HashMap<>();
        for (String token : spec.split(";", -1)) {
            String[] pair = token.split(",", -1);
            require(pair.length == 2);
            String name = pair[1];
            if (star) require(positive(name) <= 6);
            else if (attribute.equals("position")) require(Set.of("MELEE", "RANGED").contains(name));
            else require(JOBS.contains(name));
            require(limits.put(star ? "TIER_" + name : name, nonnegative(pair[0])) == null);
        }
        return (a, others) -> {
            Map<String, Integer> used = new HashMap<>();
            for (Actor member : others) {
                String value = member.definition.getString(attribute);
                if (!limits.containsKey(value) || used.merge(value, 1, Integer::sum) > limits.get(value)) return 0;
            }
            return 1;
        };
    }

    static boolean skill(String key) {
        return key.startsWith("skchr_") || key.startsWith("skcom_");
    }

    private static Set<String> ids(String value, String form, boolean skills) {
        Set<String> keys = Set.of(value.split(";", -1));
        for (String key : keys) {
            require(skills ? skill(key) : key.equals(form) || key.startsWith("token_"));
        }
        return keys;
    }

    private static ToIntBiFunction<Actor, List<Actor>> channel(String type, String key, String form, int threshold) {
        if (type.contains("Burst")) {
            require(positive(key) <= 5);
            return total(BURST, Set.of(key), threshold);
        }
        if (type.contains("DamageType")) {
            require("5".equals(key));
            return total(DAMAGE_TYPE, Set.of(key), threshold);
        }
        if ("0".equals(key)) return total(DAMAGE, Set.of(form), threshold);
        require(Set.of("1", "4").contains(key));
        return total(IMPAIRMENT, Set.of(key), threshold);
    }

    private static ToIntBiFunction<Actor, List<Actor>> total(Kind kind, Set<String> keys, int threshold) {
        return (a, others) -> {
            int sum = a.sum(kind, keys);
            return threshold == 0 ? sum : (sum >= threshold ? 1 : 0);
        };
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException();
    }
    private static int nonnegative(String text) {
        int value = number(text);
        require(value >= 0 && Integer.toString(value).equals(text));
        return value;
    }
    private static int positive(String text) {
        int value = nonnegative(text);
        require(value > 0);
        return value;
    }
}
