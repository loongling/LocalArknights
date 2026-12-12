package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.core.work.processArray;

import static com.hypergryph.arknights.game.GrowthRules.number;

/** A specialization is bound to one form, skill and level even if the active form later changes. */
final class TrainingSession {
    private TrainingSession() {}
    private static final String BINDING = "_localTraining";
    private static final long CATCH_UP_LIMIT = 600; // same offline window as other base operations
    enum Step { NONE, ADVANCED, COMPLETED }

    static JSONObject rooms(JSONObject building) {
        JSONObject rooms = building == null ? null : building.getJSONObject("rooms");
        return rooms == null ? null : rooms.getJSONObject("TRAINING");
    }

    static int running(JSONObject room) {
        JSONObject trainee = room == null ? null : room.getJSONObject("trainee");
        return trainee != null && trainee.getIntValue("state") == 1 ? number(trainee.get("charInstId")) : -1;
    }

    private static String formOf(JSONObject operator) {
        String form = operator.getString("currentTmpl");
        return form == null || form.isEmpty() ? operator.getString("charId") : form;
    }

    private static JSONObject skillAt(JSONObject operator, String form, int index) {
        JSONObject forms = operator.getJSONObject("tmpl");
        JSONObject selected = forms != null && !forms.isEmpty() ? forms.getJSONObject(form)
                : form != null && form.equals(operator.getString("charId")) ? operator : null;
        JSONArray skills = selected == null ? null : selected.getJSONArray("skills");
        return skills == null || index < 0 || index >= skills.size() ? null : skills.getJSONObject(index);
    }

    static String begin(JSONObject user, JSONObject room, String slotId, int index,
                        TrainingModifiers modifiers, long now, JSONObject inventoryDelta) {
        JSONObject slots = user.getJSONObject("building").getJSONObject("roomSlots");
        JSONObject slot = slots == null ? null : slots.getJSONObject(slotId);
        if (slot == null || slot.getIntValue("state") != 2 || !"TRAINING".equals(slot.getString("roomId"))) {
            return "训练室尚未建成";
        }
        JSONObject trainee = room.getJSONObject("trainee");
        if (trainee == null || trainee.getIntValue("state") != 3) return "学员不在空闲状态";
        int instId = number(trainee.get("charInstId"));
        JSONObject operator = user.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(instId));
        if (operator == null || instId <= 0) return "训练学员不存在";
        String form = formOf(operator);
        JSONObject definition = processArray.charDef(form);
        JSONArray skills = definition == null ? null : definition.getJSONArray("skills");
        JSONObject skill = skillAt(operator, form, index);
        if (skill == null || skills == null || index >= skills.size()) return "技能不存在";
        JSONObject skillDef = skills.getJSONObject(index);
        String id = skill.getString("skillId");
        if (id == null || !id.equals(skillDef.getString("skillId")) || number(skill.get("unlock")) != 1) {
            return "技能未解锁或与干员模板不匹配";
        }
        JSONArray regular = definition.getJSONArray("allSkillLvlup");
        if (regular == null || regular.isEmpty() || number(operator.get("mainSkillLvl")) < regular.size() + 1) {
            return "普通技能等级未达到专精要求";
        }
        JSONArray levels = skillDef.getJSONArray("levelUpCostCond");
        int current = number(skill.get("specializeLevel"));
        if (levels == null || current < 0 || current >= levels.size()) return "技能已满专精或等级无效";
        if (modifiers == null || current + 1 > modifiers.roomLimit(number(slot.get("level")))) {
            return "训练室等级不足";
        }
        JSONObject recipe = levels.getJSONObject(current);
        JSONObject condition = recipe.getJSONObject("unlockCond");
        if (condition == null || !GrowthRules.eligible(operator, condition.getString("phase"), condition.get("level"))) {
            return "干员精英阶段或等级不足";
        }
        int duration = number(recipe.get("lvlUpTime"));
        if (duration <= 0) return "专精时长配置无效";
        String problem = GrowthRules.charge(user, recipe.getJSONArray("levelUpCost"), inventoryDelta, null);
        if (problem != null) return problem;

        JSONObject link = new JSONObject(true);
        link.put("form", form);
        link.put("skillId", id);
        link.put("level", current + 1);
        room.put(BINDING, link);
        room.put("state", 1);
        room.put("lastUpdateTime", now);
        trainee.put("state", 1);
        trainee.put("targetSkill", index);
        trainee.put("processPoint", duration);
        refresh(user, room, modifiers);
        return null;
    }

    /** Called on assignment, start, sync, repair and completion. Never adds to a prior speed. */
    static TrainingModifiers.Rate refresh(JSONObject user, JSONObject room, TrainingModifiers modifiers) {
        JSONObject trainee = room.getJSONObject("trainee");
        JSONObject trainer = room.getJSONObject("trainer");
        int trainerId = trainer == null ? -1 : number(trainer.get("charInstId"));
        int traineeId = trainee == null ? -1 : number(trainee.get("charInstId"));
        boolean active = running(room) > 0;
        if (trainer != null) trainer.put("state", trainerId > 0 ? (active ? 1 : 3) : 0);
        TrainingModifiers.Rate rate = new TrainingModifiers.Rate(0, 0);
        if (traineeId > 0 && modifiers != null) {
            JSONObject op = user.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(traineeId));
            if (op != null) {
                JSONObject link = room.getJSONObject(BINDING);
                String form = link == null ? formOf(op) : link.getString("form");
                int target = 0;
                if (active) {
                    JSONObject skill = skillAt(op, form, number(trainee.get("targetSkill")));
                    if (skill != null) target = number(skill.get("specializeLevel")) + 1;
                }
                rate = modifiers.rate(user, trainerId, form, target);
            }
        }
        JSONObject buff = room.getJSONObject("buff");
        if (buff == null) {
            buff = new JSONObject(true);
            room.put("buff", buff);
        }
        buff.put("speed", rate.bonusPercent() / 100.0);
        buff.put("apCost", -100 * (1 + rate.extraMoodCost()));
        if (trainee != null) trainee.put("speed", rate.speed());
        return rate;
    }

    private static long secondsFor(long hundredths, TrainingModifiers.Rate rate) {
        long speed = 100L + rate.bonusPercent();
        return (hundredths + speed - 1) / speed;
    }

    // Shared by ordinary sync, direct completion and changing staff; never double-debit the same interval.
    private static void spendMood(JSONObject worker, long seconds, int cost, long now, boolean finished) {
        if (worker == null || !worker.containsKey("ap")) return;
        long ap = Math.max(0, worker.getLongValue("ap") - seconds * cost);
        worker.put("ap", ap);
        worker.put("changeScale", finished || ap == 0 ? 0 : -cost);
        worker.put("workTime", worker.getLongValue("workTime") + seconds);
        worker.put("lastApAddTime", now);
    }

    static Step advance(JSONObject user, JSONObject room, TrainingModifiers modifiers, long now) {
        int instId = running(room);
        if (instId <= 0) return Step.NONE;
        JSONObject op = user.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(instId));
        JSONObject trainee = room.getJSONObject("trainee");
        JSONObject link = room.getJSONObject(BINDING);
        int points = number(trainee.get("processPoint"));
        if (op == null || points < 0) return Step.NONE;

        // Old saves have no binding. Keep their remaining points and lock the current form on first tick.
        String form = link == null ? formOf(op) : link.getString("form");
        int index = number(trainee.get("targetSkill"));
        JSONObject skill = skillAt(op, form, index);
        JSONObject def = processArray.charDef(form);
        JSONArray skills = def == null ? null : def.getJSONArray("skills");
        if (skill == null || skills == null || index >= skills.size()) return Step.NONE;
        JSONObject skillDef = skills.getJSONObject(index);
        JSONArray levels = skillDef.getJSONArray("levelUpCostCond");
        String id = skill.getString("skillId");
        int current = number(skill.get("specializeLevel"));
        if (id == null || !id.equals(skillDef.getString("skillId")) || levels == null
                || current < 0 || current >= levels.size()) return Step.NONE;
        if (link != null && (!id.equals(link.getString("skillId")) || number(link.get("level")) != current + 1)) {
            return Step.NONE;
        }
        if (link == null) {
            link = new JSONObject(true);
            link.put("form", form);
            link.put("skillId", id);
            link.put("level", current + 1);
            room.put(BINDING, link);
        }
        TrainingModifiers.Rate rate = refresh(user, room, modifiers);
        long last = room.getLongValue("lastUpdateTime");
        long elapsed = last <= 0 || last > now ? 0 : Math.min(CATCH_UP_LIMIT, now - last);
        // Keep integral points on the wire, but carry hundredths across short syncs and trainer changes.
        long carry = Math.max(0, Math.min(99, link.getIntValue("hundredths")));
        long earned = carry;
        long remaining = Math.max(0, 100L * points - carry);
        JSONObject staff = user.getJSONObject("building").getJSONObject("chars");
        JSONObject trainer = room.getJSONObject("trainer");
        JSONObject assistant = trainer == null || staff == null ? null : staff.getJSONObject(trainer.getString("charInstId"));
        JSONObject student = staff == null ? null : staff.getJSONObject(String.valueOf(instId));
        long busy = Math.min(elapsed, secondsFor(remaining, rate));
        int moodCost = 100 * (1 + rate.extraMoodCost());
        if (assistant != null && assistant.containsKey("ap")) {
            long available = Math.max(0, assistant.getLongValue("ap"));
            busy = Math.min(busy, (available + moodCost - 1) / moodCost);
        }
        earned += busy * (100L + rate.bonusPercent());
        spendMood(assistant, busy, moodCost, now, earned >= 100L * points);
        if (busy < elapsed && earned < 100L * points) {
            // The teacher ran out of morale during this interval. The remaining
            // time uses the unassisted rate (including any control-room bonus).
            rate = refresh(user, room, modifiers);
            long unassisted = Math.min(elapsed - busy, secondsFor(100L * points - earned, rate));
            earned += unassisted * (100L + rate.bonusPercent());
            busy += unassisted;
        }
        spendMood(student, busy, 100, now, earned >= 100L * points);
        room.put("lastUpdateTime", now);
        if (points > earned / 100) {
            link.put("hundredths", earned % 100);
            trainee.put("processPoint", points - earned / 100);
            if (assistant != null && assistant.getIntValue("ap") == 0) refresh(user, room, modifiers);
            return Step.ADVANCED;
        }

        skill.put("specializeLevel", current + 1);
        skill.put("completeUpgradeTime", -1);
        room.remove(BINDING);
        room.put("state", 0);
        trainee.put("processPoint", 0);
        trainee.put("targetSkill", -1);
        trainee.put("state", 3);
        refresh(user, room, modifiers);
        return Step.COMPLETED;
    }
}
