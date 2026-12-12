package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.LinkedHashMap;
import java.util.Map;

/** Rules operate on a detached account snapshot. A rejected action must not debit it. */
final class GrowthRules {
    private GrowthRules() {}

    enum Operation { UNLOCK, SELECT, UPGRADE }

    static int number(Object value) {
        if (value == null) return -1;
        try {
            int result = Integer.parseInt(value.toString());
            return result < 0 ? -1 : result;
        } catch (NumberFormatException e) {
            return -1; // avoid FastJSON wrapping oversized integers or truncating fractional counts
        }
    }

    static boolean eligible(JSONObject operator, String requiredPhase, Object requiredLevel) {
        if (operator == null || requiredPhase == null) return false;
        int phase = number(requiredPhase.startsWith("PHASE_") ? requiredPhase.substring(6) : requiredPhase);
        int level = number(requiredLevel);
        int actualPhase = number(operator.get("evolvePhase"));
        int actualLevel = number(operator.get("level"));
        return phase >= 0 && level >= 0 && actualLevel > 0
                && (actualPhase > phase || actualPhase == phase && actualLevel >= level);
    }

    static JSONObject error(String message) {
        JSONObject rejected = new JSONObject(true);
        rejected.put("result", 1);
        rejected.put("error", message);
        return rejected;
    }

    /** A null statusDelta denotes an inventory-only recipe (specialization). */
    static String charge(JSONObject user, JSONArray costs, JSONObject inventoryDelta, JSONObject statusDelta) {
        if (costs == null || costs.isEmpty()) return "缺少材料配置，不能直接扣费或发放";
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (Object row : costs) {
            if (!(row instanceof JSONObject item)) return "消耗配置无效";
            String id = item.getString("id");
            String type = item.getString("type");
            int count = number(item.get("count"));
            if (id == null || id.isBlank() || count <= 0) return "消耗配置无效";
            if ("4001".equals(id) || "GOLD".equals(type)) {
                if (statusDelta == null || !"4001".equals(id) || !"GOLD".equals(type)) return "龙门币配置无效";
            } else if (!"MATERIAL".equals(type)) {
                return "暂不支持的消耗类型";
            }
            int before = totals.getOrDefault(id, 0);
            if (count > Integer.MAX_VALUE - before) return "材料消耗溢出";
            totals.put(id, before + count);
        }
        JSONObject inventory = user.getJSONObject("inventory");
        JSONObject status = user.getJSONObject("status");
        for (Map.Entry<String, Integer> entry : totals.entrySet()) {
            String id = entry.getKey();
            boolean gold = "4001".equals(id);
            JSONObject source = gold ? status : inventory;
            if (source == null || number(source.get(gold ? "gold" : id)) < entry.getValue()) {
                return (gold ? "龙门币不足" : "材料不足: " + id) + "（需要 " + entry.getValue() + "）";
            }
        }
        totals.forEach((id, count) -> {
            boolean gold = "4001".equals(id);
            JSONObject source = gold ? status : inventory;
            String key = gold ? "gold" : id;
            int left = number(source.get(key)) - count;
            source.put(key, left);
            (gold ? statusDelta : inventoryDelta).put(key, left);
        });
        return null;
    }

    static JSONObject equipment(JSONObject user, JSONObject body, JSONObject table, Operation action) {
        int instId = number(body.get("charInstId"));
        String id = body.getString("equipId");
        JSONObject troop = user.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject operator = chars == null || instId <= 0 ? null : chars.getJSONObject(String.valueOf(instId));
        JSONObject def = table == null || id == null || id.isBlank() ? null : table.getJSONObject(id);
        if (operator == null || def == null || !id.equals(def.getString("uniEquipId"))) {
            return error("干员或模组不存在");
        }
        String charId = operator.getString("charId");
        if (charId == null || !charId.equals(def.getString("charId"))) return error("模组不属于该干员");

        // The base form has tmplId=null in equipDict, but is keyed by the base charId in tmpl.
        String form = body.getString("templateId");
        if (form == null || form.isEmpty()) form = operator.getString("currentTmpl");
        if (form == null || form.isEmpty()) form = charId;
        String owner = def.getString("tmplId");
        if (!form.equals(owner == null || owner.isEmpty() ? charId : owner)) return error("模组与干员模板不匹配");
        JSONObject forms = operator.getJSONObject("tmpl");
        JSONObject node = forms == null || forms.isEmpty()
                ? (charId.equals(form) ? operator : null) : forms.getJSONObject(form);
        JSONObject slots = node == null ? null : node.getJSONObject("equip");
        JSONObject slot = slots == null ? null : slots.getJSONObject(id);
        if (slot == null) return error("该模组槽不存在或模板尚未解锁");
        int locked = number(slot.get("locked"));
        if (action == Operation.UNLOCK ? locked != 1 : locked != 0) {
            return error(action == Operation.UNLOCK ? "模组已解锁或状态异常" : "该模组尚未解锁");
        }

        JSONObject modified = new JSONObject(true);
        if (action == Operation.SELECT) {
            // Existing unlocks survive table updates and do not pay or replay missions on selection.
            node.put("currentEquip", id);
        } else {
            if (!"ADVANCED".equals(def.getString("type"))) return error("基础模组不能解锁或升级");
            if (!eligible(operator, def.getString("unlockEvolvePhase"), def.get("unlockLevel"))) {
                return error("精英阶段或干员等级不足");
            }
            int target = action == Operation.UNLOCK ? 1 : number(body.get("targetLevel"));
            int current = number(slot.get("level"));
            if (action == Operation.UPGRADE && (current < 1 || target < 2 || current != target - 1)) {
                return error("模组必须逐级升级");
            }
            String level = String.valueOf(target);
            JSONObject favors = def.getJSONObject("unlockFavors");
            int favor = favors == null ? -1 : number(favors.get(level));
            if (favor < 0) return error("模组已满级或该等级未配置");
            if (favor > 0 && number(operator.get("favorPoint")) < favor) return error("干员信赖值不足");
            if (action == Operation.UNLOCK && !missionsPermitUnlock(user, def)) return error("模组解锁任务未完成");
            JSONObject recipes = def.getJSONObject("itemCost");
            JSONArray costs = recipes == null ? null : recipes.getJSONArray(level);
            JSONObject inventory = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            String problem = charge(user, costs, inventory, status);
            if (problem != null) return error(problem);
            slot.put("locked", 0);
            slot.put("level", target);
            if (!inventory.isEmpty()) modified.put("inventory", inventory);
            if (!status.isEmpty()) modified.put("status", status);
        }
        JSONObject changedChars = new JSONObject(true);
        changedChars.put(String.valueOf(instId), operator);
        JSONObject changedTroop = new JSONObject(true);
        changedTroop.put("chars", changedChars);
        modified.put("troop", changedTroop);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        result.put("playerDataDelta", delta);
        return result;
    }

    /**
     * The local battle model has no per-operator deployment/kill/cast event source.
     * Don't invent those events or mark untracked missions complete. For compatibility
     * with old saves, apply the task gate once any record for this module exists.
     */
    private static boolean missionsPermitUnlock(JSONObject user, JSONObject def) {
        JSONArray ids = def.getJSONArray("missionList");
        if (ids == null || ids.isEmpty()) return !def.getBooleanValue("hasUnlockMission");
        JSONObject equipment = user.getJSONObject("equipment");
        JSONObject records = equipment == null ? null : equipment.getJSONObject("missions");
        if (records == null || ids.stream().noneMatch(records::containsKey)) {
            ArknightsApplication.LOGGER.debug("[module] {}: no tracked local mission records", def.getString("uniEquipId"));
            return true;
        }
        for (Object id : ids) {
            if (!(records.get(id) instanceof JSONObject record)) return false;
            if (number(record.get("state")) == 3) continue;
            if (number(record.get("state")) != 2 || !(record.get("progress") instanceof JSONArray progress)
                    || progress.isEmpty()) return false;
            for (Object part : progress) {
                if (!(part instanceof JSONObject p)) return false;
                int target = number(p.get("target"));
                if (target <= 0 || number(p.get("value")) < target) return false;
            }
        }
        return true;
    }
}
