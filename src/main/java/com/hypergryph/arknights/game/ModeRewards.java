package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.work.processArray;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Award only known mode items, on a private save. The caller must discard that
 * copy if a definition fails or the snapshot no longer matches the database.
 */
final class ModeRewards {
    private ModeRewards() {}
    private static final Pattern CHARACTER = Pattern.compile("char_([0-9]+)_.+");
    private static JSONObject itemMeta;
    private static long itemVersion;

    // ArknightsApplication.itemTable stores only items, not the three related maps.
    private static synchronized JSONObject metadata(String key, String id) {
        long version = ArknightsApplication.lastReloadTs;
        if (itemMeta == null || version != itemVersion) {
            Path path = Path.of(System.getProperty("user.dir"), "data", "excel", "item_table.json");
            try {
                JSONObject table = JSONObject.parseObject(Files.readString(path));
                JSONObject subset = new JSONObject();
                for (String name : List.of("uniCollectionInfo", "activityPotentialCharacters", "fullPotentialCharacters")) {
                    subset.put(name, table.getJSONObject(name));
                }
                itemMeta = subset;
                itemVersion = version;
            } catch (IOException ex) {
                throw new IllegalArgumentException("物品扩展表不可用");
            }
        }
        JSONObject map = itemMeta.getJSONObject(key);
        JSONObject config = map == null || id == null ? null : map.getJSONObject(id);
        if (config == null) throw new IllegalArgumentException("物品扩展配置缺失");
        return config;
    }

    static JSONObject child(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    static int amount(Object value) {
        if (value instanceof Integer n && n >= 0) return n;
        if (value instanceof Long n && n >= 0 && n <= Integer.MAX_VALUE) return n.intValue();
        throw new IllegalArgumentException("奖励数量或进度无效");
    }

    private static int quantity(JSONObject node, String key) {
        return node.containsKey(key) ? amount(node.get(key)) : 0;
    }

    private static String idOf(JSONObject item) {
        if (item == null || !(item.get("id") instanceof String id) || id.isBlank()
                || !(item.get("type") instanceof String) || amount(item.get("count")) == 0) {
            throw new IllegalArgumentException("奖励定义无效");
        }
        return id;
    }

    private static void credit(JSONObject user, JSONObject modified, String node, String field, int count) {
        JSONObject target = child(user, node);
        int balance = Math.addExact(quantity(target, field), count);
        target.put(field, balance);
        child(modified, node).put(field, balance);
    }

    /** Shared by the seven item types used in the current campaign ladders. */
    static void grantBreakItem(JSONObject item, JSONObject user, JSONObject modified, long now) {
        String id = idOf(item);
        int count = item.getIntValue("count");
        switch (item.getString("type")) {
            case "MATERIAL", "CARD_EXP" -> credit(user, modified, "inventory", id, count);
            case "GOLD" -> credit(user, modified, "status", "gold", count);
            case "DIAMOND_SHD" -> credit(user, modified, "status", "diamondShard", count);
            case "LGG_SHD" -> credit(user, modified, "status", "lggShard", count);
            case "HGG_SHD" -> credit(user, modified, "status", "hggShard", count);
            case "FURN" -> furniture(item, user, modified, now);
            default -> throw new IllegalArgumentException("不支持的剿灭奖励类型");
        }
    }

    /** All current trail and break furniture is unique. Top up missing copies; never reset inUse. */
    private static boolean furniture(JSONObject item, JSONObject user, JSONObject modified, long now) {
        String id = idOf(item);
        if (!"FURN".equals(item.getString("type"))) throw new IllegalArgumentException("家具包数据无效");
        JSONObject building = child(user, "building");
        JSONObject inventory = child(building, "furniture");
        Object old = inventory.get(id);
        // Older mode rewards wrote a number instead of a {count,inUse} record.
        JSONObject record = old instanceof JSONObject node ? node : new JSONObject(true);
        int current = old instanceof Number ? amount(old) : quantity(record, "count");
        int target = item.getIntValue("count");
        if (current >= target) return false;
        record.put("count", target);
        record.putIfAbsent("inUse", 0);
        inventory.put(id, record);
        child(child(building, "solution"), "furnitureTs").put(id, now);
        JSONObject patch = child(modified, "building");
        child(patch, "furniture").put(id, record);
        child(child(patch, "solution"), "furnitureTs").put(id, now);
        return true;
    }

    static JSONArray grantTrail(JSONObject item, JSONObject trail, JSONObject user, JSONObject modified, long now) {
        String id = idOf(item);
        if (item.getIntValue("count") != 1) throw new IllegalArgumentException("足迹奖励数量无效");
        JSONArray items = new JSONArray();
        switch (item.getString("type")) {
            case "UNI_COLLECTION" -> {
                JSONObject config = metadata("uniCollectionInfo", id);
                JSONArray entries = config.getJSONArray("uniqueItem");
                if (!id.equals(config.getString("uniCollectionItemId")) || entries == null || entries.isEmpty()) {
                    throw new IllegalArgumentException("家具包配置无效");
                }
                boolean changed = false;
                for (int i = 0; i < entries.size(); i++) {
                    changed |= furniture(entries.getJSONObject(i), user, modified, now);
                }
                if (!changed) throw new IllegalArgumentException("家具包已全部拥有");
            }
            case "FURN" -> {
                if (!furniture(item, user, modified, now)) throw new IllegalArgumentException("家具已拥有");
            }
            case "CHAR_SKIN" -> {
                JSONObject skin = child(user, "skin");
                if (child(skin, "characterSkins").getIntValue(id) > 0) throw new IllegalArgumentException("时装已拥有");
                for (JSONObject out : List.of(skin, child(modified, "skin"))) {
                    child(out, "characterSkins").put(id, 1);
                    child(out, "skinTs").put(id, now);
                }
            }
            case "PLAYER_AVATAR" -> {
                JSONObject avatars = child(child(user, "avatar"), "avatar_icon");
                if (avatars.containsKey(id)) throw new IllegalArgumentException("头像已拥有");
                JSONObject icon = new JSONObject(true);
                icon.put("ts", now);
                icon.put("src", "other");
                avatars.put(id, icon);
                child(child(modified, "avatar"), "avatar_icon").put(id, icon);
            }
            case "CHAR" -> {
                if (!id.equals(trail.getString("relatedChar"))) throw new IllegalArgumentException("干员配置不匹配");
                return grantOperator(user, modified, id);
            }
            case "ACTIVITY_POTENTIAL" -> {
                String charId = metadata("activityPotentialCharacters", id).getString("charId");
                if (charId == null || !charId.equals(trail.getString("relatedChar"))) {
                    throw new IllegalArgumentException("活动潜能配置不匹配");
                }
                JSONObject chars = child(child(user, "troop"), "chars");
                String key = instance(chars, charId);
                if (key == null) return grantOperator(user, modified, charId);
                JSONObject operator = chars.getJSONObject(key);
                int rank = quantity(operator, "potentialRank");
                if (rank >= maxRank(charId)) throw new IllegalArgumentException("干员已满潜");
                operator.put("potentialRank", rank + 1);
                child(child(modified, "troop"), "chars").put(key, operator);
            }
            case "VOUCHER_FULL_POTENTIAL" -> {
                String charId = trail.getString("relatedChar");
                if (!id.equals(trail.getString("fullPotentialItemId"))
                        || !id.equals(metadata("fullPotentialCharacters", charId).getString("itemId"))) {
                    throw new IllegalArgumentException("私人信件配置不匹配");
                }
                JSONObject chars = child(child(user, "troop"), "chars");
                String key = instance(chars, charId);
                // ruleData: a letter for a max-potential operator opens immediately; tokens are retained.
                if (key == null || quantity(chars.getJSONObject(key), "potentialRank") < maxRank(charId)) {
                    JSONObject consumables = child(user, "consumable");
                    JSONObject existing = consumables.getJSONObject(id);
                    if (existing != null && !existing.isEmpty()) throw new IllegalArgumentException("私人信件已拥有");
                    processArray.handleUserDataChange(item, user, 0L, -1);
                    child(modified, "consumable").put(id, consumables.getJSONObject(id));
                }
            }
            default -> throw new IllegalArgumentException("不支持的足迹奖励类型");
        }
        items.add(item.clone());
        return items;
    }

    private static String instance(JSONObject chars, String id) {
        for (String key : chars.keySet()) {
            if (id.equals(chars.getJSONObject(key).getString("charId"))) return key;
        }
        return null;
    }

    private static int maxRank(String id) {
        JSONObject defs = ArknightsApplication.characterJson;
        JSONObject config = defs == null ? null : defs.getJSONObject(id);
        if (config == null || config.getIntValue("maxPotentialLevel") <= 0) {
            throw new IllegalArgumentException("干员配置缺失");
        }
        return amount(config.get("maxPotentialLevel"));
    }

    private static JSONArray grantOperator(JSONObject user, JSONObject modified, String id) {
        maxRank(id); // Verify the operator exists before invoking the common grant path.
        JSONObject troop = child(user, "troop");
        JSONObject chars = child(troop, "chars");
        Matcher matcher = CHARACTER.matcher(id);
        if (!matcher.matches() || instance(chars, id) == null && chars.containsKey(matcher.group(1))) {
            throw new IllegalArgumentException("干员编号冲突");
        }
        JSONObject building = child(user, "building");
        JSONObject status = child(user, "status");
        JSONObject inventory = child(user, "inventory");
        JSONObject dex = child(child(user, "dexNav"), "character");
        child(building, "chars");
        child(troop, "charGroup");
        String token = "p_" + id;
        int previousTokens = quantity(inventory, token);
        // grantChar already returns complete item records containing a single charGet.
        JSONArray result = processArray.grantChar(user, id, 1);
        if (quantity(inventory, token) < previousTokens) inventory.put(token, previousTokens);
        String key = result.getJSONObject(0).getJSONObject("charGet").getString("charInstId");
        JSONObject changed = child(modified, "troop");
        child(changed, "chars").put(key, chars.getJSONObject(key));
        if (troop.containsKey("curCharInstId")) changed.put("curCharInstId", troop.get("curCharInstId"));
        if (troop.getJSONObject("charGroup").containsKey(id)) {
            child(changed, "charGroup").put(id, troop.getJSONObject("charGroup").get(id));
        }
        if (building.getJSONObject("chars").containsKey(key)) {
            child(child(modified, "building"), "chars").put(key, building.getJSONObject("chars").get(key));
        }
        child(child(modified, "dexNav"), "character").put(id, dex.get(id));
        for (String field : List.of("hggShard", "lggShard")) {
            if (status.containsKey(field)) child(modified, "status").put(field, quantity(status, field));
        }
        child(modified, "inventory").put(token, quantity(inventory, token));
        return result;
    }
}
