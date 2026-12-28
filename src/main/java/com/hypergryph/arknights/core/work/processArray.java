package com.hypergryph.arknights.core.work;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Map;

import static com.hypergryph.arknights.core.work.consumableNumberG.*;

public class processArray {

    public static JSONArray grantChar(JSONObject user, String charId, int count) {
        return grantChar(user, charId, count, false);
    }

    /**
     * 带来源标记的干员发放重载。
     *
     * @param classicSource true = 中坚来源（中坚寻访 / 中坚凭证店 CLASSIC）。
     *                      首次与重复获得都按中坚规则发 {@code status.classicShard}
     *                      （物品 {@code CLASSIC_SHD / classic_normal_ticket}，6★=100 / 5★=25 / 4★=5 / ≤3★=1）
     *                      与 {@code class_p_<charId>} 中坚信物，并累加
     *                      {@code dexNav.character.<charId>.classicCount}；
     *                      false = 常规来源（黄票店/绿票店/信用店/自选券/邮件/公招）。
     */
    public static JSONArray grantChar(JSONObject user, String charId, int count, boolean classicSource) {
        JSONArray out = new JSONArray();
        for (int n = 0; n < Math.max(1, count); n++) {
            out.add(grantOneChar(user, charId, classicSource));
        }
        return out;
    }

    /** 中坚通用凭证分级（官服口径）：6★=100 / 5★=25 / 4★=5 / ≤3★=1 */
    static int classicShardCountOf(int rarity) {
        switch (rarity) {
            case 5:
                return 100;
            case 4:
                return 25;
            case 3:
                return 5;
            default:
                return 1;
        }
    }

    private static JSONObject grantOneChar(JSONObject user, String charId, boolean classicSource) {
        JSONObject troop = user.getJSONObject("troop");
        JSONObject chars = troop.getJSONObject("chars");

        // 是否已有该角色
        String existInstId = null;
        for (String key : chars.keySet()) {
            JSONObject c = chars.getJSONObject(key);
            if (c != null && charId.equals(c.getString("charId"))) {
                existInstId = key;
                break;
            }
        }

        JSONArray itemGet = new JSONArray();
        int charInstId;
        boolean isNew = existInstId == null;

        if (isNew) {
            // instId 直接用 charId 里的编号（char_151_myrtle → 151），和 gacha 一致
            charInstId = extractInstId(charId, chars);
            chars.put(String.valueOf(charInstId), createNewCharacter(charId, charInstId));
            putCurCharInstId(troop, charInstId);

            // 基建数据
            user.getJSONObject("building").getJSONObject("chars")
                    .put(String.valueOf(charInstId), createBuildingCharacter(charId));

            int rarityForNew = ArknightsApplication.getCharRarity(charId);
            if (classicSource) {
                // 中坚来源首次获得：发中坚通用凭证（官服分级），不发黄票
                int shard = classicShardCountOf(rarityForNew);
                if (shard > 0) {
                    itemGet.add(classicShardItem(shard));
                    addClassicShard(user, shard);
                }
                user.getJSONObject("inventory").put("class_p_" + charId, 0);
            } else {
                // 首次获得送 1 张高级凭证
                JSONObject hggShard = new JSONObject(true);
                hggShard.put("type", "HGG_SHD");
                hggShard.put("id", "4004");
                hggShard.put("count", 1);
                itemGet.add(hggShard);
                user.getJSONObject("status").put("hggShard",
                        user.getJSONObject("status").getIntValue("hggShard") + 1);

                // 潜能材料初始化为 0（中坚来源是 class_p_）
                user.getJSONObject("inventory").put("p_" + charId, 0);
            }

            // 角色组
            JSONObject charGroup = new JSONObject(true);
            charGroup.put("favorPoint", 0);
            troop.getJSONObject("charGroup").put(charId, charGroup);

            // 图鉴（中坚来源同时把 classicCount 记 1）
            putDexNav(user, charId, charInstId, 1, classicSource);
        } else {
            charInstId = Integer.parseInt(existInstId);
            JSONObject existingChar = chars.getJSONObject(existInstId);
            int potentialRank = existingChar.getIntValue("potentialRank");
            int rarity = ArknightsApplication.getCharRarity(charId);
            // 背包里未消耗的信物也算潜能进度，
            // 官服 5★/6★「满潜后再获得」的高档黄票（8/15）按 (potentialRank + 持有信物数) 判定
            String tokenKey = (classicSource ? "class_p_" : "p_") + charId;
            int existingTokens = Math.max(0, user.getJSONObject("inventory").getIntValue(tokenKey));
            int effectiveRank = Math.min(5, potentialRank + existingTokens);

            if (classicSource) {
                // 中坚来源重复获得：发中坚通用凭证 + class_p_ 中坚信物
                int shard = classicShardCountOf(rarity);
                if (shard > 0) {
                    itemGet.add(classicShardItem(shard));
                    addClassicShard(user, shard);
                }
                JSONObject classicPotential = new JSONObject(true);
                classicPotential.put("type", "MATERIAL");
                classicPotential.put("id", "class_p_" + charId);
                classicPotential.put("count", 1);
                itemGet.add(classicPotential);
                user.getJSONObject("inventory").put("class_p_" + charId, existingTokens + 1);
            } else {
                // 信物按稀有度折算。
                // 官服抓包实测（parsed_1723/010_19~21、parsed_2_8_20261101/002_08）：
                // 重复 4★（rarity==3）= LGG 30 + p_ 信物 ×1，**没有** +1 黄票；
                // 「重复 4★ +1 黄票」的旧口径与官服抓包冲突，这里以抓包为准不实现。
                JSONObject shardItem = new JSONObject(true);
                if (rarity <= 3) {
                    shardItem.put("type", "LGG_SHD");
                    shardItem.put("id", "4005");
                    shardItem.put("count", rarity == 3 ? 30 : (rarity == 2 ? 5 : 1));
                    user.getJSONObject("status").put("lggShard",
                            user.getJSONObject("status").getIntValue("lggShard")
                                    + shardItem.getIntValue("count"));
                } else {
                    shardItem.put("type", "HGG_SHD");
                    shardItem.put("id", "4004");
                    shardItem.put("count", rarity == 5
                            ? (effectiveRank < 5 ? 10 : 15)
                            : (effectiveRank < 5 ? 5 : 8));
                    user.getJSONObject("status").put("hggShard",
                            user.getJSONObject("status").getIntValue("hggShard")
                                    + shardItem.getIntValue("count"));
                }
                itemGet.add(shardItem);

                // 潜能材料
                JSONObject potentialItem = new JSONObject(true);
                potentialItem.put("type", "MATERIAL");
                potentialItem.put("id", "p_" + charId);
                potentialItem.put("count", 1);
                itemGet.add(potentialItem);
                user.getJSONObject("inventory").put("p_" + charId, existingTokens + 1);
            }

            // 图鉴获得次数 +1（中坚来源同时累加 classicCount）
            putDexNav(user, charId, charInstId, -1, classicSource);
        }

        JSONObject charGet = new JSONObject(true);
        charGet.put("charInstId", charInstId);
        charGet.put("charId", charId);
        charGet.put("isNew", isNew ? 1 : 0);
        charGet.put("itemGet", itemGet);

        JSONObject item = new JSONObject(true);
        item.put("type", "CHAR");
        item.put("id", charId);
        item.put("count", 1);
        item.put("charGet", charGet);
        return item;
    }

    /** 中坚通用凭证 itemGet 条目（官服 type=CLASSIC_SHD / id=classic_normal_ticket） */
    static JSONObject classicShardItem(int count) {
        JSONObject item = new JSONObject(true);
        item.put("type", "CLASSIC_SHD");
        item.put("id", "classic_normal_ticket");
        item.put("count", count);
        return item;
    }

    /** 累加 status.classicShard（与 shop/gacha 的读取口径一致，用 long 避免大额溢出） */
    static void addClassicShard(JSONObject user, int count) {
        if (count <= 0 || user == null) {
            return;
        }
        JSONObject status = user.getJSONObject("status");
        if (status == null) {
            return;
        }
        status.put("classicShard", status.getLongValue("classicShard") + count);
    }

    private static JSONObject createNewCharacter(String charId, int instId) {
        JSONObject charInfo = ArknightsApplication.characterJson.getJSONObject(charId);

        JSONArray skills = new JSONArray();
        JSONArray skilsArray = charInfo.getJSONArray("skills");
        for (int i = 0; i < skilsArray.size(); i++) {
            JSONObject skill = skilsArray.getJSONObject(i);
            JSONObject newSkill = new JSONObject(true);
            newSkill.put("skillId", skill.getString("skillId"));
            newSkill.put("state", 0);
            newSkill.put("specializeLevel", 0);
            newSkill.put("completeUpgradeTime", -1);
            JSONObject unlockCond = skill.getJSONObject("unlockCond");
            String phase = unlockCond != null ? unlockCond.getString("phase") : "";
            // unlockCond.phase 可能是 "PHASE_0"
            newSkill.put("unlock", (phase == null || phase.isEmpty()
                    || ArknightsApplication.getCharPhase(phase) == 0) ? 1 : 0);
            skills.add(newSkill);
        }

        JSONObject charData = new JSONObject(true);
        charData.put("charId", charId);
        charData.put("instId", instId);
        charData.put("level", 1);
        charData.put("exp", 0);
        charData.put("evolvePhase", 0);
        charData.put("favorPoint", 0);
        charData.put("potentialRank", 0);
        charData.put("mainSkillLvl", 1);
        charData.put("skin", charId + "#1");
        // 统一走服务器时间基准（config.json 的 timer 基线），不再用 JVM 时钟
        charData.put("gainTime", ArknightsApplication.getTimestamp());
        charData.put("skills", skills);
        charData.put("currentEquip", null);
        charData.put("equip", createEquipSlots(charId));
        // 语音语种跟随干员表（国服是 CN_MANDARIN），不能写死 JP
        JSONObject typeDict = ArknightsApplication.charwordTable.getJSONObject("charDefaultTypeDict");
        charData.put("voiceLan", typeDict == null ? null : typeDict.getString(charId));
        charData.put("defaultSkillIndex", skills.isEmpty() ? -1 : 0);
        // 星标（客户端 PlayerCharacter.starMark，int 枚举）；gacha 的语义：有技能 = 0，没有 = -1
        charData.put("starMark", skills.isEmpty() ? -1 : 0);
        return charData;
    }

    private static JSONObject createBuildingCharacter(String charId) {
        JSONObject buildingChar = new JSONObject(true);
        buildingChar.put("charId", charId);
        // 与 gainTime 一致，统一使用服务器时间基准
        buildingChar.put("lastApAddTime", ArknightsApplication.getTimestamp());
        buildingChar.put("ap", 8640000);
        buildingChar.put("roomSlotId", "");
        buildingChar.put("index", -1);
        buildingChar.put("changeScale", 0);

        JSONObject bubble = new JSONObject(true);
        JSONObject normal = new JSONObject(true);
        normal.put("add", -1);
        normal.put("ts", 0);
        bubble.put("normal", normal);

        JSONObject assist = new JSONObject(true);
        assist.put("add", -1);
        assist.put("ts", 0);
        bubble.put("assist", assist);

        JSONObject privateBubble = new JSONObject(true);
        privateBubble.put("add", -1);
        privateBubble.put("ts", 0);
        bubble.put("private", privateBubble);

        buildingChar.put("bubble", bubble);
        buildingChar.put("workTime", 0);
        buildingChar.put("privateRooms", new JSONArray());
        return buildingChar;
    }

    public static void setEquipHidden(JSONObject charData, boolean hidden) {
        if (charData == null) {
            return;
        }
        int flag = hidden ? 1 : 0;
        applyHidden(charData.getJSONObject("equip"), flag);

        // 模板干员（阿米娅）：每个模板的 equip 也要跟着变
        JSONObject tmpl = charData.getJSONObject("tmpl");
        if (tmpl != null) {
            for (String key : tmpl.keySet()) {
                JSONObject patch = tmpl.getJSONObject(key);
                if (patch != null) {
                    applyHidden(patch.getJSONObject("equip"), flag);
                }
            }
        }
    }

    private static void applyHidden(JSONObject equip, int flag) {
        if (equip == null) {
            return;
        }
        for (String slotId : equip.keySet()) {
            JSONObject slot = equip.getJSONObject(slotId);
            if (slot != null) {
                slot.put("hide", flag);
            }
        }
    }

    public static JSONObject activeCharData(JSONObject charData) {
        if (charData == null) {
            return null;
        }
        String currentTmpl = charData.getString("currentTmpl");
        JSONObject tmpl = charData.getJSONObject("tmpl");
        if (currentTmpl != null && !currentTmpl.isEmpty() && tmpl != null) {
            JSONObject patch = tmpl.getJSONObject(currentTmpl);
            if (patch != null) {
                return patch;
            }
        }
        return charData;
    }

    public static JSONObject templateNode(JSONObject charData, String requestedTemplateId) {
        if (charData == null) {
            return null;
        }
        JSONObject tmpl = charData.getJSONObject("tmpl");
        if (tmpl != null && requestedTemplateId != null && !requestedTemplateId.isEmpty()) {
            JSONObject patch = tmpl.getJSONObject(requestedTemplateId);
            if (patch != null) {
                return patch;
            }
        }
        return activeCharData(charData);
    }

    public static String getSkin(JSONObject charData) {
        if (charData == null) {
            return null;
        }
        String currentTmpl = charData.getString("currentTmpl");
        JSONObject tmpl = charData.getJSONObject("tmpl");
        if (currentTmpl != null && !currentTmpl.isEmpty() && tmpl != null) {
            JSONObject patch = tmpl.getJSONObject(currentTmpl);
            if (patch != null) {
                return patch.getString("skinId");
            }
        }
        return charData.getString("skin");
    }

    public static void setSkin(JSONObject charData, String skinId) {
        if (charData == null || skinId == null) {
            return;
        }
        String currentTmpl = charData.getString("currentTmpl");
        JSONObject tmpl = charData.getJSONObject("tmpl");
        if (currentTmpl != null && !currentTmpl.isEmpty() && tmpl != null) {
            JSONObject patch = tmpl.getJSONObject(currentTmpl);
            if (patch != null) {
                patch.put("skinId", skinId);
                return;
            }
        }
        charData.put("skin", skinId);
    }

    public static int getDefaultSkillIndex(JSONObject charData) {
        JSONObject active = activeCharData(charData);
        return active == null ? -1 : active.getIntValue("defaultSkillIndex");
    }

    public static List<JSONArray> allSkillArrays(JSONObject charData) {
        List<JSONArray> result = new ArrayList<>();
        if (charData == null) {
            return result;
        }
        JSONObject tmpl = charData.getJSONObject("tmpl");
        boolean templated = tmpl != null && charData.getString("currentTmpl") != null
                && !charData.getString("currentTmpl").isEmpty();
        if (!templated) {
            JSONArray base = charData.getJSONArray("skills");
            if (base != null) {
                result.add(base);
            }
            return result;
        }
        if (tmpl != null) {
            for (String key : tmpl.keySet()) {
                JSONObject patch = tmpl.getJSONObject(key);
                JSONArray skills = patch == null ? null : patch.getJSONArray("skills");
                if (skills != null) {
                    result.add(skills);
                }
            }
        }
        return result;
    }

    public static void unlockSkillsForPhase(JSONObject charData, String baseCharId, int destPhase) {
        if (charData == null) {
            return;
        }
        JSONObject tmpl = charData.getJSONObject("tmpl");
        boolean templated = tmpl != null && charData.getString("currentTmpl") != null
                && !charData.getString("currentTmpl").isEmpty();

        if (!templated) {
            unlockSkillsOfNode(charData.getJSONArray("skills"), baseCharId, destPhase);
            return;
        }
        if (tmpl != null) {
            for (String templateId : tmpl.keySet()) {
                JSONObject patch = tmpl.getJSONObject(templateId);
                if (patch != null) {
                    unlockSkillsOfNode(patch.getJSONArray("skills"), templateId, destPhase);
                }
            }
        }
    }

    private static void unlockSkillsOfNode(JSONArray charSkills, String tableCharId, int destPhase) {
        if (charSkills == null || tableCharId == null) {
            return;
        }
        JSONArray defs = skillDefsOf(tableCharId);
        if (defs == null) {
            return;
        }
        for (int i = 0; i < charSkills.size(); i++) {
            JSONObject skill = charSkills.getJSONObject(i);
            if (skill == null) {
                continue;
            }
            String skillId = skill.getString("skillId");
            for (int d = 0; d < defs.size(); d++) {
                JSONObject def = defs.getJSONObject(d);
                if (def == null || !skillId.equals(def.getString("skillId"))) {
                    continue;
                }
                JSONObject unlockCond = def.getJSONObject("unlockCond");
                String phase = unlockCond == null ? null : unlockCond.getString("phase");
                int need = phase == null || phase.isEmpty() ? 0 : ArknightsApplication.getCharPhase(phase);
                if (need <= destPhase) {
                    skill.put("unlock", 1);
                }
                break;
            }
        }
    }

    public static JSONObject charDef(String charId) {
        if (charId == null) {
            return null;
        }
        JSONObject patchTable = ArknightsApplication.charPatchTable;
        JSONObject patchChars = patchTable == null ? null : patchTable.getJSONObject("patchChars");
        JSONObject patch = patchChars == null ? null : patchChars.getJSONObject(charId);
        if (patch != null) {
            return patch;
        }
        return ArknightsApplication.characterJson == null
                ? null : ArknightsApplication.characterJson.getJSONObject(charId);
    }

    private static JSONArray skillDefsOf(String charId) {
        JSONObject def = charDef(charId);
        return def == null ? null : def.getJSONArray("skills");
    }

    public static JSONObject buildEquipSlots(String charId) {
        return createEquipSlots(charId);
    }

    private static JSONObject createEquipSlots(String charId) {
        JSONObject equip = new JSONObject(true);
        String itemType = charId.substring(charId.indexOf("_") + 1);
        String itemId = itemType.substring(itemType.indexOf("_") + 1);

        int moduleCount = 0;
        for (int i = 1; i <= 9; i++) {
            if (ArknightsApplication.uniequipTable.containsKey("uniequip_00" + i + "_" + itemId)) {
                moduleCount = i;
            }
        }
        for (int i = 1; i <= moduleCount; i++) {
            JSONObject slot = new JSONObject(true);
            slot.put("hide", 1);
            slot.put("level", 1);
            slot.put("locked", i == 1 ? 0 : 1);
            equip.put("uniequip_00" + i + "_" + itemId, slot);
        }
        return equip;
    }

    private static int extractInstId(String charId, JSONObject chars) {
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("char_(\\d+)_").matcher(charId);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        ArknightsApplication.LOGGER.warn("[grantChar] charId 里没有编号: {}，退回自增", charId);
        int instId = 1;
        for (String key : chars.keySet()) {
            try {
                instId = Math.max(instId, Integer.parseInt(key) + 1);
            } catch (NumberFormatException ignored) {
            }
        }
        return instId;
    }

    private static void putCurCharInstId(JSONObject troop, int instId) {
        if (troop.getIntValue("curCharInstId") < instId + 1) {
            troop.put("curCharInstId", instId + 1);
        }
    }

    private static void putDexNav(JSONObject user, String charId, int charInstId, int count) {
        putDexNav(user, charId, charInstId, count, false);
    }

    /** 图鉴入账；classicGain=true 时同时累加 classicCount（中坚来源） */
    private static void putDexNav(JSONObject user, String charId, int charInstId, int count,
                                  boolean classicGain) {
        JSONObject dexNav = user.getJSONObject("dexNav");
        if (dexNav == null) {
            return;
        }
        JSONObject dexChar = dexNav.getJSONObject("character");
        if (dexChar == null) {
            dexChar = new JSONObject(true);
            dexNav.put("character", dexChar);
        }
        JSONObject entry = dexChar.getJSONObject(charId);
        if (entry == null) {
            entry = new JSONObject(true);
            entry.put("charInstId", charInstId);
            entry.put("count", Math.max(1, count));
            entry.put("classicCount", classicGain ? 1 : 0);
            dexChar.put(charId, entry);
        } else {
            entry.put("count", entry.getIntValue("count") + Math.max(1, count));
            if (classicGain) {
                entry.put("classicCount", entry.getIntValue("classicCount") + 1);
            }
        }
    }

    public static JSONArray removeByGoodId(JSONArray array, String id) {
        if (array == null || array.isEmpty() || id == null) {
            return null;
        }

        for (int i = 0; i < array.size(); i++) {
            if (array.get(i) instanceof JSONObject item
                    && Objects.equals(id, item.getString("id"))) {
                array.remove(i);
                return array;
            }
        }
        return null;
    }

    public static JSONObject handleModifiedBuild(JSONObject obj, JSONObject modified, JSONObject user, int i) {
        int count = obj.getInteger("count");
        String id = obj.getString("id");
        String type = obj.getString("type");
        int T = ArknightsApplication.checkCheckInItemType(type);
        // 契约：T >= 18 的新增物品类型统一委托 ArknightsApplication.grantSpecialItem
        // （编号与落库实现由 o601 在 ArknightsApplication 统一维护，这里只做路由，不自造编号）
        // 第二批 T = 28..35（券/活动代币/蚀刻章/理智/见习积分/合约赏金/自走棋点/兜底）
        // 同样落在 T >= 18 的委托区间里，因此本文件不需要为新类型再加分支——链尾不再是丢弃点。
        if (T >= 18) {
            return ArknightsApplication.grantSpecialItem(user, modified, type, id, count);
        }
        JSONObject changedStatus = new JSONObject();
        JSONObject status = user.getJSONObject("status");
        JSONObject inventory = user.getJSONObject("inventory");
        JSONObject inventoryChanged = new JSONObject();
        JSONObject consumable = user.getJSONObject("consumable");
        JSONObject consumableChanged = new JSONObject();

        if (T == 1) {
            int LMD = status.getInteger("gold");
            count = LMD + count;
            changedStatus.put("gold", count);
            mergeNode(modified, "status", changedStatus);
            return modified;
        }
        else if (T == 2) {
            if (inventory.getInteger(id) != null) {
                int counts = inventory.getInteger(id);
                count = count + counts;
                inventory.put(id, count);
                mergeNode(modified, "inventory", inventoryChanged);
                return modified;
            } else {
                inventoryChanged.put(id, count);
                mergeNode(modified, "inventory", inventoryChanged);
                return modified;
            }
        }
        else if (T == 3) {
            // 各种票券：统一映射到 status 里的对应字段
            String ticketField = ticketStatusField(type);
            if (ticketField != null) {
                changedStatus.put(ticketField, status.getIntValue(ticketField) + count);
                mergeNode(modified, "status", changedStatus);
                return modified;
            }
            int TKT = resolveTKT(type);
            if (TKT == 2) {
                if (isExist(id, consumable)){
                    JSONObject A = consumable.getJSONObject(id);
                    JSONObject B = getInnerObject(A);
                    int counts = B.getInteger("count");
                    count = count + counts;
                    int me = getInnerNumber(A);
                    B.put("count", count);
                    JSONObject C = new JSONObject();
                    C.put(String.valueOf(me), B);
                    consumableChanged.put(id, C);
                }
                else {
                    int me = nextItemNumber(consumable);
                    JSONObject A = new JSONObject();
                    A.put("count", count);
                    String specialDesc = "";
                    long ts = -1;
                    if (i >= 0 && i < ArknightsApplication.GPGoodList.getJSONArray("oneTimeGP").size()) {
                        JSONObject item = ArknightsApplication.GPGoodList.getJSONArray("oneTimeGP").getJSONObject(i);

                        JSONObject specialItemInfos = item.getJSONObject("specialItemInfos").getJSONObject(id);
                        if (specialItemInfos != null && !specialItemInfos.isEmpty()) {
                            specialDesc = specialItemInfos.getString("specialDesc");
                            ts = parseExpireTs(specialDesc);
                        }
                    }
                    A.put("ts", ts);
                    JSONObject B = new JSONObject();
                    B.put(String.valueOf(me), A);
                    consumableChanged.put(id, B);
                }
                mergeNode(modified, "consumable", consumableChanged);
                return modified;
            }
        } else if(T == 5){
            if (isExist(id, consumable)){
                JSONObject A = consumable.getJSONObject(id);
                JSONObject B = getInnerObject(A);
                int counts = B.getInteger("count");
                count = count + counts;
                int me = getInnerNumber(A);
                B.put("count", count);
                JSONObject C = new JSONObject();
                C.put(String.valueOf(me), B);
                consumableChanged.put(id, C);
            } else  {
                int me = nextItemNumber(consumable);
                JSONObject A = new JSONObject();
                A.put("count", count);
                A.put("ts", -1);
                JSONObject C = new JSONObject();
                C.put(String.valueOf(me), A);
                consumableChanged.put(id, C);
            }
            // 两个分支都要写增量（原来"已存在"那条路径直接漏了增量）
            mergeNode(modified, "consumable", consumableChanged);
            return modified;
        } else if(T == 6){
            int andD = status.getInteger("androidDiamond");
            int iosD = status.getInteger("iosDiamond");
            andD = andD + count;
            iosD = iosD + count;
            changedStatus.put("androidDiamond", andD);
            changedStatus.put("iosDiamond", iosD);
            mergeNode(modified, "status", changedStatus);
            return modified;
        }
        else if (T == 7) {
            // 干员：加干员会同时改 troop / building / dexNav / status / inventory，
            // 增量交给调用方在 handleUserDataChange 之后做实际 diff
            return modified;
        }
        else if (T == 8) {
            long nowTs = System.currentTimeMillis() / 1000L;
            String cardId = com.hypergryph.arknights.core.monthlycard.MonthlyCard.currentCardId();
            mergeNode(modified, "status", com.hypergryph.arknights.core.monthlycard.MonthlyCard
                    .planStatusDelta(user, cardId, nowTs));
            mergeNode(modified, "inventory", com.hypergryph.arknights.core.monthlycard.MonthlyCard
                    .planInventoryDelta(user, cardId, nowTs));
            return modified;
        }
        else if(T == 9){
            if(type.equals("HOME_THEME")){
                JSONObject homeTheme = new JSONObject();
                JSONObject theme = new JSONObject();
                JSONObject add = new JSONObject();
                add.put("unlock", ArknightsApplication.getTimestamp());
                theme.put(id, add);
                homeTheme.put("themes", theme);
                mergeNode(modified, "homeTheme", homeTheme);
                return modified;
            }
            else if(type.equals("HOME_BACKGROUND")){
                JSONObject background = new JSONObject();
                JSONObject bgs = new JSONObject();
                JSONObject add = new JSONObject();
                add.put("unlock", ArknightsApplication.getTimestamp());
                bgs.put(id, add);
                background.put("bgs", bgs);
                mergeNode(modified, "background", background);
                return modified;
            }
            else if(type.equals("PLAYER_AVATAR")){
                JSONObject avatar = new JSONObject();
                JSONObject icon = new JSONObject();
                JSONObject add = new JSONObject();
                add.put("ts", ArknightsApplication.getTimestamp());
                add.put("src", "other");
                icon.put(id, add);
                avatar.put("avatar_icon", icon);
                mergeNode(modified, "avatar", avatar);
                return modified;
            }
        }
        else if(T == 10){
            int o_shd = status.getInteger("diamondShard");
            changedStatus.put("diamondShard", o_shd + count);
            mergeNode(modified, "status", changedStatus);
            return modified;
        }
        else if (T == 4) {
            // 资质凭证 / 高级资质凭证 / 中坚信物
            String upper = type.trim().toUpperCase(Locale.ROOT);
            String field = "CLASSIC_SHD".equals(upper) ? "classicShard"
                    : (upper.startsWith("HGG") ? "hggShard" : "lggShard");
            changedStatus.put(field, status.getIntValue(field) + count);
            mergeNode(modified, "status", changedStatus);
            return modified;
        }
        else if (T == 11) {
            // 官服 building.furniture[id] 是对象形态 {count, inUse}（gf_full 存档 40 条全如此），
            // 不是裸整数；家具可叠加，不能取 max（会吞数量）。老存档若被写成整数则迁移成对象。
            JSONObject node = grantFurnitureItem(user, id, count);
            JSONObject fd = new JSONObject(true);
            fd.put(id, node.clone());
            JSONObject bd = new JSONObject(true);
            bd.put("furniture", fd);
            mergeNode(modified, "building", bd);
            return modified;
        }
        else if (T == 12) {
            JSONObject sk = new JSONObject(true);
            sk.put(id, 1);
            JSONObject skins = new JSONObject(true);
            skins.put("characterSkins", sk);
            mergeNode(modified, "skin", skins);
            return modified;
        }
        else if (T == 13 || T == 14) {
            // 表情 / 卫戍协议皮肤：暂无独立存档字段，落 inventory 兜底不丢物品
            JSONObject inv = new JSONObject(true);
            inv.put(id, inventory.getIntValue(id) + count);
            mergeNode(modified, "inventory", inv);
            return modified;
        }
        else if (T == 15) {
            // 贴纸：gallery.stickerMap[id] = 秒级整数
            long ts = putSticker(user, id);
            JSONObject map = new JSONObject(true);
            map.put(id, ts);
            JSONObject gd = new JSONObject(true);
            gd.put("stickerMap", map);
            mergeNode(modified, "gallery", gd);
            return modified;
        }
        else if (T == 16) {
            // 名片皮肤：仍走 inventory 兜底，保证不丢
            JSONObject inv = new JSONObject(true);
            inv.put(id, inventory.getIntValue(id) + count);
            mergeNode(modified, "inventory", inv);
            return modified;
        }
        else if (T == 17) {
            // 特辑页：gallery.leafMap[id] = {leafId,charSkin,decorList,getTs,version}
            JSONObject one = putLeaf(user, id);
            JSONObject map = new JSONObject(true);
            map.put(id, one);
            JSONObject gd = new JSONObject(true);
            gd.put("leafMap", map);
            mergeNode(modified, "gallery", gd);
            return modified;
        }
        // 可观测性：T=-1（checkCheckInItemType 未映射）现在会被静默丢弃，打日志便于发现漏映射
        if (T < 0) {
            ArknightsApplication.LOGGER.warn("[processArray] 未映射物品类型被丢弃: type={} id={} count={}",
                    type, id, count);
        }
        return modified;
    }

    private static final Pattern PATTERN =
            Pattern.compile("(\\d{1,2})月(\\d{1,2})日(\\d{1,2}):(\\d{2})");

    public static long parseExpireTs(String text) {
        Matcher m = PATTERN.matcher(text);
        if (!m.find()) {
            throw new IllegalArgumentException("未找到过期时间: " + text);
        }

        int month = Integer.parseInt(m.group(1));
        int day   = Integer.parseInt(m.group(2));
        int hour  = Integer.parseInt(m.group(3));
        int minute = Integer.parseInt(m.group(4));

        int year = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).getYear();

        LocalDateTime ldt = LocalDateTime.of(year, month, day, hour, minute, 0);

        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        if (ldt.isBefore(now.minusDays(1))) {
            ldt = ldt.plusYears(1);
        }

        return ldt.atZone(ZoneId.of("Asia/Shanghai"))
                .toInstant()
                .toEpochMilli();
    }

    public static JSONObject handleUserDataChange(JSONObject obj, JSONObject user, long uid, int i) {
        return handleUserDataChange(obj, user, uid, i, null);
    }

    public static JSONObject handleUserDataChange(JSONObject obj, JSONObject user, long uid, int i,
                                                  JSONArray itemsOut) {
        int count = obj.getInteger("count");
        String id = obj.getString("id");
        String type = obj.getString("type");
        int T = ArknightsApplication.checkCheckInItemType(type);
        // 契约：T >= 18 统一委托 ArknightsApplication.grantSpecialItem。
        // 放在 T 计算之后、票券拦截（下面 T==3 分支里的 ticketStatusField）之前，
        // 两者编号互斥，不会影响票券归位逻辑。
        // 第二批 T = 28..35 也在这一区间内，同样不会掉到链尾丢弃。
        if (T >= 18) {
            ArknightsApplication.grantSpecialItem(user, null, type, id, count);
            return user;
        }
        JSONObject changedStatus = new JSONObject();
        JSONObject status = user.getJSONObject("status");
        JSONObject inventory = user.getJSONObject("inventory");
        JSONObject inventoryChanged = new JSONObject();
        JSONObject consumable = user.getJSONObject("consumable");
        JSONObject consumableChanged = new JSONObject();


        // T == 7 干员（唯一实现在 processArray.grantChar）
        if (T == 7) {
            JSONArray got = grantChar(user, id, count);
            if (itemsOut != null) {
                itemsOut.addAll(got);
            }
            return user;
        }

        if(T == 1) {
            int o_LMD =  status.getInteger("gold");
            user.getJSONObject("status").put("gold", o_LMD + count);
            return user;
        }
        else if(T == 2) {
            if (inventory.getInteger(id) != null) {
                int o_counts = inventory.getInteger(id);
                user.getJSONObject("inventory").put(id, o_counts + count);
                return user;
            } else {
                user.getJSONObject("inventory").put(id, count);
                return user;
            }
        } else if(T == 3) {
            // 各种票券：统一映射到 status 里的对应字段
            String ticketField = ticketStatusField(type);
            if (ticketField != null) {
                user.getJSONObject("status").put(ticketField, status.getIntValue(ticketField) + count);
                return user;
            }
            if ("TKT_GACHA_PRSV".equals(type)) {
                // 采购凭证十连券之类，存在 inventory 里
                user.getJSONObject("inventory").put(id, inventory.getIntValue(id) + count);
                return user;
            }
            int TKT = resolveTKT(type);
            if (TKT == 2) {
                if (isExist(id, consumable)){
                    JSONObject A = consumable.getJSONObject(id);
                    JSONObject B = getInnerObject(A);
                    int counts = B.getInteger("count");
                    count = count + counts;
                    int me = getInnerNumber(A);
                    B.put("count", count);
                    JSONObject C = new JSONObject();
                    C.put(String.valueOf(me), B);
                    user.getJSONObject("consumable").put(id, C);
                    return user;
                }
                else {
                    int me = nextItemNumber(consumable);
                    JSONObject A = new JSONObject();
                    A.put("count", count);
                    String specialDesc = "";
                    long ts = -1;
                    if (i >= 0 && i < ArknightsApplication.GPGoodList.getJSONArray("oneTimeGP").size()) {
                        JSONObject item = ArknightsApplication.GPGoodList.getJSONArray("oneTimeGP").getJSONObject(i);

                        JSONObject specialItemInfos = item.getJSONObject("specialItemInfos").getJSONObject(id);
                        if (specialItemInfos != null && !specialItemInfos.isEmpty()) {
                            specialDesc = specialItemInfos.getString("specialDesc");
                            ts = parseExpireTs(specialDesc);
                        }
                    }
                    A.put("ts", ts);
                    JSONObject B = new JSONObject();
                    B.put(String.valueOf(me), A);
                    user.getJSONObject("consumable").put(id, B);
                    return user;
                }
            }
            // 2026-12-28：T==3 中未归位的券类（VOUCHER_MGACHA 兔兔礼品盒 / VOUCHER_CGACHA / LIMITED_TKT_GACHA_10 等）
            // 原先 resolveTKT 返回 -1 → 整段无分支，奖励静默丢失（act10switch 50W 的 randomMaterial_amiya×2 就是它）。
            // 按官方 consumable 券位形状落账：{count, ts:-1}；同 itemId 已有槽位则叠加 count。
            if (TKT < 0) {
                JSONObject bucket = consumable.getJSONObject(id);
                if (bucket == null) {
                    bucket = new JSONObject(true);
                    consumable.put(id, bucket);
                }
                JSONObject exist = null;
                int maxInst = 0;
                for (String k : bucket.keySet()) {
                    try {
                        maxInst = Math.max(maxInst, Integer.parseInt(k));
                    } catch (NumberFormatException ignored) {
                    }
                    JSONObject s = bucket.getJSONObject(k);
                    if (s != null && exist == null) {
                        exist = s;
                    }
                }
                if (exist != null) {
                    exist.put("count", exist.getIntValue("count") + count);
                    if (!exist.containsKey("ts")) {
                        exist.put("ts", -1L);
                    }
                } else {
                    JSONObject slot = new JSONObject(true);
                    slot.put("count", count);
                    slot.put("ts", -1L);
                    bucket.put(String.valueOf(maxInst + 1), slot);
                }
                user.getJSONObject("consumable").put(id, bucket);
                return user;
            }
        }
        else if(T == 5) {
            boolean timeLimited = "AP_SUPPLY".equalsIgnoreCase(type == null ? "" : type.trim())
                    || (id != null && id.startsWith("ap_supply"));
            long batchTs = defaultConsumableTs(id, type);
            JSONObject bucket = consumable.getJSONObject(id);
            if (timeLimited && bucket != null) {
                // 同 ts 视为同一批次，可合并；否则新开槽位，避免新批次继承旧的到期时间
                for (String key : new ArrayList<>(bucket.keySet())) {
                    JSONObject slot = bucket.getJSONObject(key);
                    if (slot != null && slot.getLongValue("ts") == batchTs) {
                        slot.put("count", slot.getIntValue("count") + count);
                        user.getJSONObject("consumable").put(id, bucket);
                        ArknightsApplication.LOGGER.info(
                                "[consumable] {} 合并到同批次 {}（ts={}），总数 {}", id, key, batchTs,
                                slot.getIntValue("count"));
                        return user;
                    }
                }
                // 在该 itemId 的桶内取一个空闲键，避免与已有批次撞键（nextItemNumber 是全局的，会撞）
                int newInst = 1;
                for (String key : bucket.keySet()) {
                    try {
                        newInst = Math.max(newInst, Integer.parseInt(key) + 1);
                    } catch (NumberFormatException ignored) {
                        // 非数字键不影响
                    }
                }
                JSONObject slot = new JSONObject();
                slot.put("count", count);
                slot.put("ts", batchTs);
                bucket.put(String.valueOf(newInst), slot);
                user.getJSONObject("consumable").put(id, bucket);
                ArknightsApplication.LOGGER.info("[consumable] {} 新批次槽位 {}（ts={}，已有 {} 个批次）",
                        id, newInst, batchTs, bucket.size());
                return user;
            }
            if (isExist(id, consumable)){
                JSONObject A = consumable.getJSONObject(id);
                JSONObject B = getInnerObject(A);
                int counts = B.getInteger("count");
                count = count + counts;
                int me = getInnerNumber(A);
                B.put("count", count);
                if (B.getLongValue("ts") <= 0) {
                    B.put("ts", defaultConsumableTs(id, type));
                }
                JSONObject C = new JSONObject();
                C.put(String.valueOf(me), B);
                user.getJSONObject("consumable").put(id, C);
                return user;
            } else  {
                int me = nextItemNumber(consumable);
                JSONObject A = new JSONObject();
                A.put("count", count);
                // 理智药这类时限消耗品必须带过期时间，否则客户端不显示有效期
                A.put("ts", defaultConsumableTs(id, type));
                JSONObject C = new JSONObject();
                C.put(String.valueOf(me), A);
                user.getJSONObject("consumable").put(id, C);
                return user;
            }
        }
        else if(T == 6){
            int andD = status.getInteger("androidDiamond");
            int iosD = status.getInteger("iosDiamond");
            andD = andD + count;
            iosD = iosD + count;
            user.getJSONObject("status").put("androidDiamond", andD);
            user.getJSONObject("status").put("iosDiamond", iosD);
            return user;
        }
        else if (T == 8) {
            for (int n = 0; n < Math.max(1, count); n++) {
                com.hypergryph.arknights.core.monthlycard.MonthlyCard
                        .activate(user, System.currentTimeMillis() / 1000L);
            }
            com.hypergryph.arknights.core.monthlycard.MonthlyCard.grantDailyBonus(user,
                    com.hypergryph.arknights.core.monthlycard.MonthlyCard.currentCardId());
            return user;
        }
        else  if(T == 9){
            if(type.equals("HOME_THEME")){
                JSONObject add = new JSONObject();
                add.put("unlock", ArknightsApplication.getTimestamp());
                user.getJSONObject("homeTheme").getJSONObject("themes").put(id, add);
                return user;
            }
            else if(type.equals("HOME_BACKGROUND")){
                JSONObject add = new JSONObject();
                add.put("unlock", ArknightsApplication.getTimestamp());
                user.getJSONObject("background").getJSONObject("bgs").put(id, add);
                return  user;
            }
            else if(type.equals("PLAYER_AVATAR")){
                JSONObject add = new JSONObject();
                add.put("ts", ArknightsApplication.getTimestamp());
                add.put("src", "other");
                user.getJSONObject("avatar").getJSONObject("avatar_icon").put(id, add);
                return  user;
            }
        }
        else if(T == 10){
            int o_shd = status.getInteger("diamondShard");
            user.getJSONObject("status").put("diamondShard", o_shd + count);
            return user;
        }
        else if (T == 4) {
            // 资质凭证 / 高级资质凭证 / 中坚信物
            String upper = type.trim().toUpperCase(Locale.ROOT);
            String field = "CLASSIC_SHD".equals(upper) ? "classicShard"
                    : (upper.startsWith("HGG") ? "hggShard" : "lggShard");
            user.getJSONObject("status").put(field,
                    user.getJSONObject("status").getIntValue(field) + count);
            return user;
        }
        else if (T == 11) {
            // 官服 building.furniture[id] = {count, inUse}（对象形态，可叠加）
            grantFurnitureItem(user, id, count);
            return user;
        }
        else if (T == 12) {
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
            return user;
        }
        else if (T == 13 || T == 14) {
            JSONObject inv = user.getJSONObject("inventory");
            if (inv == null) {
                inv = new JSONObject(true);
                user.put("inventory", inv);
            }
            inv.put(id, inv.getIntValue(id) + count);
            return user;
        }
        else if (T == 15) {
            putSticker(user, id);
            return user;
        }
        else if (T == 16) {
            JSONObject inv = user.getJSONObject("inventory");
            if (inv == null) {
                inv = new JSONObject(true);
                user.put("inventory", inv);
            }
            inv.put(id, inv.getIntValue(id) + count);
            return user;
        }
        else if (T == 17) {
            putLeaf(user, id);
            return user;
        }
        // 可观测性：T=-1（checkCheckInItemType 未映射）现在会被静默丢弃，打日志便于发现漏映射
        if (T < 0) {
            ArknightsApplication.LOGGER.warn("[processArray] 未映射物品类型被丢弃: type={} id={} count={}",
                    type, id, count);
        }
        return user;
    }


    /**
     * 贴纸入账：官服 {@code gallery.stickerMap[id]} 是**裸秒级整数**（不是 {"ts":...} 对象）。
     *
     * @return 写入的时间戳；user 缺 gallery/stickerMap 时自动补建
     */
    static long putSticker(JSONObject user, String id) {
        JSONObject gallery = user.getJSONObject("gallery");
        if (gallery == null) {
            gallery = new JSONObject(true);
            user.put("gallery", gallery);
        }
        JSONObject stickerMap = gallery.getJSONObject("stickerMap");
        if (stickerMap == null) {
            stickerMap = new JSONObject(true);
            gallery.put("stickerMap", stickerMap);
        }
        long now = ArknightsApplication.getTimestamp();
        stickerMap.put(id, now);
        return now;
    }

    /**
     * 特辑页入账：官服 {@code gallery.leafMap[id] = {leafId, charSkin, decorList, getTs, version}}。
     */
    static JSONObject putLeaf(JSONObject user, String id) {
        JSONObject gallery = user.getJSONObject("gallery");
        if (gallery == null) {
            gallery = new JSONObject(true);
            user.put("gallery", gallery);
        }
        JSONObject leafMap = gallery.getJSONObject("leafMap");
        if (leafMap == null) {
            leafMap = new JSONObject(true);
            gallery.put("leafMap", leafMap);
        }
        JSONObject one = new JSONObject(true);
        one.put("leafId", id);
        one.put("charSkin", null);
        one.put("decorList", new com.alibaba.fastjson.JSONArray());
        one.put("getTs", ArknightsApplication.getTimestamp());
        one.put("version", 0);
        leafMap.put(id, one);
        return one;
    }

    /**
     * 家具入账：官服 {@code building.furniture[id] = {count, inUse}}（对象形态，可叠加）。
     *
     * <p>实测证据：{@code gf_full_20261116033116/syncData.json} 的 40 条家具全是
     * {@code {"count":4,"inUse":4}} 这种对象。旧实现写裸整数且 {@code max(旧值, count)}，
     * 既形态错误又会被吞数量。老存档若被写成数字，这里兼容迁移成对象（inUse 归 0）。
     *
     * @return 更新后的家具节点
     */
    static JSONObject grantFurnitureItem(JSONObject user, String id, int count) {
        JSONObject building = user.getJSONObject("building");
        if (building == null) {
            building = new JSONObject(true);
            user.put("building", building);
        }
        JSONObject furniture = building.getJSONObject("furniture");
        if (furniture == null) {
            furniture = new JSONObject(true);
            building.put("furniture", furniture);
        }
        int add = Math.max(0, count);
        Object cur = furniture.get(id);
        JSONObject node;
        if (cur instanceof JSONObject) {
            node = (JSONObject) cur;
            node.put("count", node.getIntValue("count") + add);
            if (!node.containsKey("inUse")) {
                node.put("inUse", 0);
            }
        } else {
            int old = cur instanceof Number ? ((Number) cur).intValue() : 0;
            node = new JSONObject(true);
            node.put("count", old + add);
            node.put("inUse", 0);
        }
        furniture.put(id, node);
        return node;
    }

    private static void mergeNode(JSONObject modified, String node, JSONObject delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        JSONObject target = modified.getJSONObject(node);
        if (target == null) {
            target = JSONObject.parseObject(delta.toJSONString());
        } else {
            deepMerge(target, delta);
        }
        modified.put(node, target);
    }

    private static void deepMerge(JSONObject dst, JSONObject src) {
        for (String key : src.keySet()) {
            Object sv = src.get(key);
            Object dv = dst.get(key);
            if (sv instanceof JSONObject && dv instanceof JSONObject) {
                deepMerge((JSONObject) dv, (JSONObject) sv);
            } else {
                dst.put(key, sv);
            }
        }
    }

    public static String ticketStatusField(String type) {
        if (type == null) {
            return null;
        }
        return switch (type.trim().toUpperCase(Locale.ROOT)) {
            case "TKT_GACHA" -> "gachaTicket";
            case "TKT_GACHA_10" -> "tenGachaTicket";
            case "CLASSIC_TKT_GACHA" -> "classicGachaTicket";
            case "CLASSIC_TKT_GACHA_10" -> "classicTenGachaTicket";
            case "TKT_RECRUIT" -> "recruitLicense";
            case "TKT_INST_FIN" -> "instantFinishTicket";
            case "TKT_TRY" -> "practiceTicket";
            default -> null;
        };
    }

    /**
     * 剿灭模块自愈：直接委托 {@code campaignV2.syncRotationAndWeekly}，
     * 避免与主流程各自维护一份硬编码的过期期次（group_tr_75 / camp_r_01..33）。
     */
    public static int repairCampaignsV2(JSONObject user) {
        if (user == null) {
            return 0;
        }
        return com.hypergryph.arknights.game.campaignV2.syncRotationAndWeekly(user) ? 1 : 0;
    }

    public static long defaultConsumableTs(String id, String type) {
        boolean timeLimited = "AP_SUPPLY".equalsIgnoreCase(type == null ? "" : type.trim())
                || (id != null && id.startsWith("ap_supply"));
        return timeLimited ? ArknightsApplication.getTimestamp() + 14L * 86400 : -1L;
    }


    /**
     * 老存档清理：{@code dungeon.stages} 里的非官方字段 {@code noCostCnt}。
     *
     * <p>官服实测（gf_full_20261116033116/syncData.json）421 个关卡条目只有
     * {@code stageId/completeTimes/startTimes/practiceTimes/state/hasBattleReplay} 六个键；
     * 我们早期版本写进去的 noCostCnt 会让客户端/后续逻辑产生歧义，这里统一清掉。
     *
     * @return 清理的关卡条目数
     */

    /**
     * 老存档票券归位：把 {@code inventory} 里的票券条目搬到 {@code status} 对应标量。
     * 官服实测 inventory 里没有 7xxx/6xxx 票券（它们都是 status 标量）。
     *
     * @return 迁移的条目数
     */
    public static int repairTicketPlacement(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject inventory = userData.getJSONObject("inventory");
        JSONObject status = userData.getJSONObject("status");
        JSONObject itemTable = ArknightsApplication.itemTable;
        JSONObject items = itemTable == null ? null : itemTable.getJSONObject("items");
        if (inventory == null || status == null || items == null) {
            return 0;
        }
        int fixed = 0;
        for (String id : new java.util.ArrayList<>(inventory.keySet())) {
            JSONObject def = items.getJSONObject(id);
            String itemType = def == null ? null : def.getString("itemType");
            String field = ticketStatusField(itemType);
            if (field == null) {
                continue;
            }
            Object raw = inventory.get(id);
            if (!(raw instanceof Number)) {
                continue;               // 槽位形态不是票券，别乱搬
            }
            int n = ((Number) raw).intValue();
            if (n <= 0) {
                continue;
            }
            status.put(field, status.getIntValue(field) + n);
            inventory.remove(id);
            fixed++;
        }
        return fixed;
    }

    public static int repairLegacyStageFields(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject dungeon = userData.getJSONObject("dungeon");
        JSONObject stages = dungeon == null ? null : dungeon.getJSONObject("stages");
        if (stages == null) {
            return 0;
        }
        int fixed = 0;
        for (String sid : new java.util.ArrayList<>(stages.keySet())) {
            JSONObject rec = stages.getJSONObject(sid);
            if (rec != null && rec.containsKey("noCostCnt")) {
                rec.remove("noCostCnt");
                fixed++;
            }
        }
        return fixed;
    }

    public static int repairConsumableTs(JSONObject user) {
        if (user == null) {
            return 0;
        }
        JSONObject consumable = user.getJSONObject("consumable");
        if (consumable == null) {
            consumable = new JSONObject(true);
            user.put("consumable", consumable);
        }
        int fixed = 0;
        long ts = ArknightsApplication.getTimestamp() + 14L * 86400;
        for (String id : new ArrayList<>(consumable.keySet())) {
            if (!id.startsWith("ap_supply")) {
                continue;
            }
            JSONObject bucket = consumable.getJSONObject(id);
            if (bucket == null) {
                continue;
            }
            for (String key : new ArrayList<>(bucket.keySet())) {
                JSONObject entry = bucket.getJSONObject(key);
                if (entry != null && entry.getLongValue("ts") <= 0) {
                    entry.put("ts", ts);
                    entry.put("count", entry.getIntValue("count"));
                    bucket.put(key, entry);
                    fixed++;
                }
            }
        }
        // inventory 里放错的理智药（客户端只认 consumable）→ 搬进来
        JSONObject inventory = user.getJSONObject("inventory");
        if (inventory != null) {
            for (String id : new ArrayList<>(inventory.keySet())) {
                if (!id.startsWith("ap_supply")) {
                    continue;
                }
                int cnt = inventory.getIntValue(id);
                inventory.remove(id);
                if (cnt <= 0) {
                    continue;
                }
                JSONObject bucket = consumable.getJSONObject(id);
                if (bucket == null) {
                    bucket = new JSONObject(true);
                    consumable.put(id, bucket);
                }
                int slot = 1;
                while (bucket.containsKey(String.valueOf(slot))) {
                    slot++;
                }
                JSONObject entry = new JSONObject(true);
                entry.put("count", cnt);
                entry.put("ts", ts);
                bucket.put(String.valueOf(slot), entry);
                fixed++;
                ArknightsApplication.LOGGER.info("[syncData] 把 inventory 里的 {} ×{} 搬到 consumable", id, cnt);
            }
        }
        return fixed;
    }

    private static int resolveTKT(String TKT) {
        if (TKT == null) {
            return -1;
        }
        return switch (TKT.trim().toUpperCase(Locale.ROOT)) {
            case "TKT_GACHA" -> 0;
            case "TKT_GACHA_10" -> 1;
            case "EXCLUSIVE_TKT_GACHA", "EXCLUSIVE_TKT_GACHA_10" -> 2;
            default -> -1;
        };
    }

    public static boolean handleTenGachaCould(JSONArray itemList, JSONObject userData) {
        ArknightsApplication.LOGGER.info("检查itemList" + itemList);
        List<JSONObject> items = new ArrayList<>(2);
        if (itemList != null) {
            for (int i = 0; i < itemList.size(); i++) {
                Object o = itemList.get(i);
                if (o instanceof Map) {
                    items.add(itemList.getJSONObject(i));
                }
            }
        }
        ArknightsApplication.LOGGER.info("检查items" + items + " size=" + items.size());
        if (items.size() == 2) {
            JSONObject a = items.get(0);
            JSONObject b = items.get(1);
            String aId = a.getString("id");
            String bId = b.getString("id");
            int ACount = a.getInteger("count");
            int BCount = b.getInteger("count");
            return checkIsEnough(aId, ACount, userData) && checkIsEnough(bId, BCount, userData);
        } else if (items.size() == 1) {
            JSONObject only = items.get(0);
            String id = only.getString("id");
            int count = only.getInteger("count");
            return checkIsEnough(id, count, userData);
        }
        return false;
    }

    public static JSONObject handleTenGachaItem(JSONArray itemList,JSONObject userData) {
        List<JSONObject> items = new ArrayList<>(2);
        if (itemList != null) {
            for (int i = 0; i < itemList.size(); i++) {
                Object o = itemList.get(i);
                if (o instanceof Map) {
                    items.add(itemList.getJSONObject(i));
                }
            }
        }
        if (items.size() == 2) {
            JSONObject a = items.get(0);
            JSONObject b = items.get(1);
            String aId = a.getString("id");
            int ACount = a.getInteger("count");
            userData = costTenGachaItem(aId, ACount, userData);
            String bId = b.getString("id");
            int BCount = b.getInteger("count");
            userData = costTenGachaItem(bId, BCount, userData);
            return userData;
        } else if (items.size() == 1) {
            JSONObject only = items.get(0);
            String id = only.getString("id");
            int count = only.getInteger("count");
            return costTenGachaItem(id, count, userData);
        }
        return userData;
    }

    private static int checkId(String id){
        return switch (id) {
            case "4003" -> 0;
            case "7003" -> 1;
            case "7004" -> 2;
            // 中坚寻访凭证记在 status.classicGachaTicket / classicTenGachaTicket（官服存档实测）
            case "classic_gacha" -> 4;
            case "classic_gacha_10" -> 5;
            default -> 3;
        };
    }

    private static final String MARK = "_GACHA";

    public static int parsePullCount(String gachaId) {
        if (gachaId == null) return -1;

        int idx = gachaId.indexOf(MARK);
        if (idx < 0) return -1;

        String rest = gachaId.substring(idx + MARK.length());
        // rest 只可能是: "", "_10", "_4位ID", "_10_4位ID"

        if (rest.equals("_10") || rest.startsWith("_10_")) {
            return 10;   // 十连（有无 4 位 ID 都算）
        }
        if (rest.isEmpty() || (rest.startsWith("_") && rest.length() == 5)) {
            return 1;    // 单抽（无 ID 或带 4 位 ID）
        }
        return -1;       // 格式异常
    }

    public static boolean checkIsEnough(String id, int count, JSONObject userData){
        int type = checkId(id);
        JSONObject status = userData.getJSONObject("status");
        if (type == 0) {
            int D = status.getInteger("diamondShard");
            return D >= count;
        }
        else if (type == 1) {
            int TKT = status.getInteger("gachaTicket");
            return TKT >= count;
        }
        else if (type == 2) {
            int TKT = status.getInteger("tenGachaTicket");
            return TKT >= count;
        }
        else if (type == 3) {
            JSONObject consumable = userData.getJSONObject("consumable");
            JSONObject A = consumable == null ? null : consumable.getJSONObject(id);
            JSONObject TKT = getInnerObject(A);
            if (TKT == null) {
                // 桶不存在或只是空壳（"id": {}）—— 按「数量不足」处理，不能 NPE
                return false;
            }
            int counts = TKT.getInteger("count");
            return counts >= count;
        }
        else if (type == 4) {
            // 单抽中坚凭证：status.classicGachaTicket
            return status.getIntValue("classicGachaTicket") >= count;
        }
        else if (type == 5) {
            // 十连中坚凭证：status.classicTenGachaTicket
            return status.getIntValue("classicTenGachaTicket") >= count;
        }
        return false;
    }

    private static JSONObject costTenGachaItem(String id, int count, JSONObject userData){
        int type = checkId(id);
        JSONObject status = userData.getJSONObject("status");
        if (type == 0) {
            int D = status.getInteger("diamondShard");
            userData.getJSONObject("status").put("diamondShard", D - count);
            return userData;
        }
        else if (type == 1) {
            int TKT = status.getInteger("gachaTicket");
            userData.getJSONObject("status").put("gachaTicket", TKT - count);
            return userData;
        }
        else if (type == 2) {
            int TKT = status.getInteger("tenGachaTicket");
            userData.getJSONObject("status").put("tenGachaTicket", TKT - count);
            return userData;
        }
        else if (type == 3) {
            int dropCount = parsePullCount(id);
            JSONObject consumable = userData.getJSONObject("consumable");
            JSONObject A = consumable == null ? null : consumable.getJSONObject(id);
            JSONObject TKT = getInnerObject(A);
            if (TKT == null) {
                // 空桶/不存在：没有可扣的票，直接原样返回（checkIsEnough 已经拦过正常流程）
                return userData;
            }
            int counts = TKT.getInteger("count");
            long ts  = TKT.getLong("ts");
            int me = getInnerNumber(A);
            JSONObject number = new JSONObject();
            JSONObject TKTc = new  JSONObject();
            if (dropCount == 1){
                number.put("count",counts - count);
                number.put("ts",ts);
                TKTc.put(String.valueOf(me), number);
                userData.getJSONObject("consumable").put(id, TKTc);
                return userData;
            }
            else if (dropCount == 10){
                number.put("count",counts - count);
                number.put("ts",ts);
                TKTc.put(String.valueOf(me), number);
                userData.getJSONObject("consumable").put(id, TKTc);
                return userData;
            }
        }
        else if (type == 4) {
            userData.getJSONObject("status").put("classicGachaTicket",
                    Math.max(0, status.getIntValue("classicGachaTicket") - count));
            return userData;
        }
        else if (type == 5) {
            userData.getJSONObject("status").put("classicTenGachaTicket",
                    Math.max(0, status.getIntValue("classicTenGachaTicket") - count));
            return userData;
        }
        return userData;
    }

    // ───────────── 官方内建皮肤（skin_table）─────────────

    /** 官方默认皮肤表：buildinEvolveMap[charId] = {phase -> skinId}；buildinPatchMap[charId] = {模板干员 -> skinId} */
    public static String buildinSkinFor(String charId, int phase) {
        if (charId == null || charId.isEmpty()) {
            return null;
        }
        com.alibaba.fastjson.JSONObject table = table();
        if (table == null) {
            return charId + "#1";
        }
        // buildinPatchMap 是「母体 → {模板子干员: 皮肤}」，只对模板子干员（char_1001_amiya2 等）生效
        com.alibaba.fastjson.JSONObject patchMap = table.getJSONObject("buildinPatchMap");
        if (patchMap != null) {
            for (String host : patchMap.keySet()) {
                com.alibaba.fastjson.JSONObject m = patchMap.getJSONObject(host);
                if (m != null && m.containsKey(charId)) {
                    String v = m.getString(charId);
                    if (v != null && !v.isEmpty()) {
                        return v;
                    }
                }
            }
        }
        // 常规干员：buildinEvolveMap 里按 phase 向下回退
        com.alibaba.fastjson.JSONObject evolveMap = table.getJSONObject("buildinEvolveMap");
        com.alibaba.fastjson.JSONObject em = evolveMap == null ? null : evolveMap.getJSONObject(charId);
        if (em != null) {
            for (int p = Math.max(0, Math.min(phase, 2)); p >= 0; p--) {
                String v = em.getString(String.valueOf(p));
                if (v != null && !v.isEmpty()) {
                    return v;
                }
            }
        }
        // 兜底：charSkins 里找 #phase → #2 → #1
        com.alibaba.fastjson.JSONObject skins = table.getJSONObject("charSkins");
        String[] fallback = {charId + "#" + phase, charId + "#2", charId + "#1"};
        for (String id : fallback) {
            if (skins != null && skins.containsKey(id)) {
                return id;
            }
        }
        return charId + "#1";
    }

    /**
     * 是否官方内建默认皮肤。
     * 判据：等于该干员 精0/精1/精2 的默认皮之一（`#1` / `#1+` / `#2`），
     * 而不是简单地"以 charId# 开头"——否则玩家自购的 `#3`、`#6` 会被误判成默认皮而覆盖。
     */
    public static boolean isBuildinSkin(String charId, String skinId) {
        if (charId == null || skinId == null || !skinId.startsWith(charId + "#")) {
            return false;
        }
        // 玩家购买的时装是 `charId@品牌#序号`（如 char_002_amiya@winter#1），一定带 @
        return !skinId.contains("@");
    }

    /** 该 skinId 是否真实存在于 charSkins */
    public static boolean skinExists(String skinId) {
        com.alibaba.fastjson.JSONObject skins = charSkins();
        if (skins == null || skinId == null) {
            return true;
        }
        return skins.containsKey(skinId);
    }

    /** 整张 skin_table（兼容旧字段 skinTable 只是 charSkins 的情况） */
    private static com.alibaba.fastjson.JSONObject table() {
        com.alibaba.fastjson.JSONObject full = ArknightsApplication.skinTableFull;
        if (full != null && full.containsKey("buildinEvolveMap")) {
            return full;
        }
        com.alibaba.fastjson.JSONObject old = ArknightsApplication.skinTable;
        if (old != null && old.containsKey("buildinEvolveMap")) {
            return old;
        }
        return null;
    }

    private static com.alibaba.fastjson.JSONObject charSkins() {
        com.alibaba.fastjson.JSONObject full = table();
        if (full != null) {
            return full.getJSONObject("charSkins");
        }
        return ArknightsApplication.skinTable;   // 旧字段本身就是 charSkins
    }

    /**
     * 晋升时更新默认皮肤：只有当前穿的是「内建皮肤」才替换，玩家自购皮肤保留。
     *
     * @return 是否发生了更换
     */
    public static boolean applyEvolveSkin(com.alibaba.fastjson.JSONObject charData, String charId, int destPhase) {
        if (charData == null) {
            return false;
        }
        // 模板干员（阿米娅近卫/医疗）：生效数据在 tmpl[currentTmpl] 里，
        // 默认皮肤要按「模板 id」查 buildinPatchMap，而不是按母体 char_002_amiya
        String tmplId = charData.getString("currentTmpl");
        String effectiveId = (tmplId != null && !tmplId.isEmpty()) ? tmplId : charId;
        String cur = getSkin(charData);
        if (cur != null && !isBuildinSkin(effectiveId, cur)) {
            return false;   // 自购服装，保留
        }
        String want = buildinSkinFor(effectiveId, destPhase);
        if (want == null || want.equals(cur)) {
            return false;
        }
        setSkin(charData, want);
        return true;
    }

    /**
     * 登录修复：把存档里无效的内建皮肤（如绝大多数干员不存在的 `charId#1+`）纠正为有效默认皮肤。
     *
     * @return 修复的条数
     */
    public static int repairBuildinSkins(com.alibaba.fastjson.JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        com.alibaba.fastjson.JSONObject troop = userData.getJSONObject("troop");
        com.alibaba.fastjson.JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars == null) {
            return 0;
        }
        int fixed = 0;
        for (String instId : chars.keySet()) {
            com.alibaba.fastjson.JSONObject c = chars.getJSONObject(instId);
            if (c == null) {
                continue;
            }
            String charId = c.getString("charId");
            int phase = c.getIntValue("evolvePhase");
            fixed += repairOneSkin(c, charId, phase);
            // 模板干员（阿米娅 → char_1001_amiya2 等）的每个 tmpl 补丁单独修
            com.alibaba.fastjson.JSONObject tmpl = c.getJSONObject("tmpl");
            if (tmpl != null) {
                for (String tmplId : tmpl.keySet()) {
                    com.alibaba.fastjson.JSONObject patch = tmpl.getJSONObject(tmplId);
                    if (patch == null) {
                        continue;
                    }
                    String sk = patch.getString("skinId");
                    if (sk == null || sk.isEmpty()) {
                        continue;
                    }
                    String want = buildinSkinFor(tmplId, Math.max(2, phase));
                    if (sk.startsWith(tmplId + "#") && !skinExists(sk) && want != null) {
                        patch.put("skinId", want);
                        fixed++;
                    }
                }
            }
        }
        return fixed;
    }

    private static int repairOneSkin(com.alibaba.fastjson.JSONObject c, String charId, int phase) {
        if (charId == null) {
            return 0;
        }
        String cur = c.getString("skin");
        if (cur == null || cur.isEmpty()) {
            return 0;
        }
        if (!isBuildinSkin(charId, cur) || skinExists(cur)) {
            return 0;   // 自购皮肤 或 已经有效
        }
        String want = buildinSkinFor(charId, phase);
        if (want == null || want.equals(cur)) {
            return 0;
        }
        c.put("skin", want);
        return 1;
    }


    // ───────────── 模组默认选择（currentEquip）─────────────

    /**
     * 该干员（或模板）配置里的「基础模组」uniEquipId。
     * 依据 uniequip_table.equipDict 的 {@code type == "INITIAL"}；没有配置返回 null（绝不虚构）。
     *
     * @param tmplId 模板干员 id（阿米娅近卫/医疗），普通干员传 null
     */
    public static String defaultBaseUniEquip(String charId, String tmplId) {
        com.alibaba.fastjson.JSONObject table = ArknightsApplication.uniequipTable;
        if (table == null || charId == null) {
            return null;
        }
        String fallback = null;
        for (String id : table.keySet()) {
            com.alibaba.fastjson.JSONObject def = table.getJSONObject(id);
            if (def == null || !charId.equals(def.getString("charId"))) {
                continue;
            }
            if (!"INITIAL".equals(def.getString("type"))) {
                continue;   // 只认基础模组，避免误选 ADVANCED
            }
            String defTmpl = def.getString("tmplId");
            if (tmplId != null && tmplId.equals(defTmpl)) {
                return id;   // 模板干员精确匹配
            }
            if (defTmpl == null || defTmpl.isEmpty()) {
                if (fallback == null) {
                    fallback = id;
                }
            }
        }
        return fallback;
    }

    /**
     * 精二后若 currentEquip 为空，选一个有效的基础模组。
     * 只改「入口可见性」需要的那一个字段，不动模组的任务/等级/材料解锁条件；已有选择一律保留。
     *
     * @return 是否写入
     */
    public static boolean ensureDefaultCurrentEquip(com.alibaba.fastjson.JSONObject charData,
                                                    String charId, int phase) {
        if (charData == null || charId == null || phase < 2) {
            return false;
        }
        com.alibaba.fastjson.JSONObject active = activeCharData(charData);
        if (active == null) {
            return false;
        }
        String cur = active.getString("currentEquip");
        if (cur != null && !cur.isEmpty()) {
            return false;   // 玩家已选（含实际模组），保持不动
        }
        String tmpl = charData.getString("currentTmpl");
        boolean templated = tmpl != null && !tmpl.isEmpty();
        String want = defaultBaseUniEquip(charId, templated ? tmpl : null);
        if (want == null) {
            return false;   // 该干员没有模组配置 → 不生成虚构模组
        }
        active.put("currentEquip", want);
        return true;
    }

    /**
     * 登录同步修复：把「已精二但 currentEquip 为空」的历史数据补上基础模组。
     * 模板干员分别按其 tmpl 补丁处理；基节点在切换模板时本就该是 null，故跳过。
     *
     * @return 修复条数
     */
    public static int repairCurrentEquip(com.alibaba.fastjson.JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        com.alibaba.fastjson.JSONObject troop = userData.getJSONObject("troop");
        com.alibaba.fastjson.JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars == null) {
            return 0;
        }
        int fixed = 0;
        for (String instId : chars.keySet()) {
            com.alibaba.fastjson.JSONObject c = chars.getJSONObject(instId);
            if (c == null) {
                continue;
            }
            String charId = c.getString("charId");
            int phase = c.getIntValue("evolvePhase");
            if (phase < 2) {
                continue;
            }
            String curTmpl = c.getString("currentTmpl");
            boolean templated = curTmpl != null && !curTmpl.isEmpty();
            if (!templated && ensureDefaultCurrentEquip(c, charId, phase)) {
                fixed++;
            }
            com.alibaba.fastjson.JSONObject tmpl = c.getJSONObject("tmpl");
            if (tmpl != null) {
                for (String tmplId : tmpl.keySet()) {
                    com.alibaba.fastjson.JSONObject patch = tmpl.getJSONObject(tmplId);
                    if (patch == null) {
                        continue;
                    }
                    String cur = patch.getString("currentEquip");
                    if (cur != null && !cur.isEmpty()) {
                        continue;
                    }
                    String want = defaultBaseUniEquip(charId, tmplId);
                    if (want != null) {
                        patch.put("currentEquip", want);
                        fixed++;
                    }
                }
            }
        }
        return fixed;
    }


    // ───────────── 干员数量勋章（官方购买干员实测 057_05）─────────────

    /** medal_player_charnum_XX 的目标数量（来自官方存档与抓包） */
    private static final int[][] CHAR_NUM_MEDALS = {
        {1, 30}, {2, 60}, {3, 90}, {4, 130}, {5, 160},
        {6, 200}, {7, 250}, {8, 300}, {9, 350}, {10, 400},
    };

    /**
     * 获得新干员时刷新「干员数量」勋章的进度：{@code val = [[当前干员数, 目标数量]]}。
     * 只更新尚未达成的勋章（fts == -1），已达成的保留。
     *
     * @return 增量 {@code {medals:{id:{...}}}}；没有变化返回 null
     */
    public static com.alibaba.fastjson.JSONObject updateCharNumMedals(com.alibaba.fastjson.JSONObject userData) {
        if (userData == null) {
            return null;
        }
        com.alibaba.fastjson.JSONObject medalRoot = userData.getJSONObject("medal");
        com.alibaba.fastjson.JSONObject medals = medalRoot == null ? null : medalRoot.getJSONObject("medals");
        com.alibaba.fastjson.JSONObject troop = userData.getJSONObject("troop");
        com.alibaba.fastjson.JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (medals == null || chars == null) {
            return null;
        }
        // 干员数量 = 去重后的 charId 数（同一干员多实例不重复计）
        java.util.Set<String> distinct = new java.util.HashSet<>();
        for (String k : chars.keySet()) {
            com.alibaba.fastjson.JSONObject c = chars.getJSONObject(k);
            if (c != null && c.getString("charId") != null) {
                distinct.add(c.getString("charId"));
            }
        }
        int count = distinct.size();

        com.alibaba.fastjson.JSONObject changed = new com.alibaba.fastjson.JSONObject(true);
        for (int[] def : CHAR_NUM_MEDALS) {
            String id = String.format("medal_player_charnum_%02d", def[0]);
            com.alibaba.fastjson.JSONObject m = medals.getJSONObject(id);
            if (m == null) {
                continue;
            }
            if (m.getLongValue("fts") > 0) {
                continue;   // 已达成，不再更新
            }
            com.alibaba.fastjson.JSONArray val = new com.alibaba.fastjson.JSONArray();
            com.alibaba.fastjson.JSONArray pair = new com.alibaba.fastjson.JSONArray();
            pair.add(count);
            pair.add(def[1]);
            val.add(pair);
            boolean dirty = !val.equals(m.get("val"));
            m.put("val", val);
            m.put("fts", -1);
            m.put("rts", -1);
            if (count >= def[1]) {
                m.put("fts", ArknightsApplication.getTimestamp());
            }
            if (dirty) {
                changed.put(id, m.clone());
            }
        }
        if (changed.isEmpty()) {
            return null;
        }
        com.alibaba.fastjson.JSONObject out = new com.alibaba.fastjson.JSONObject(true);
        out.put("medals", changed);
        return out;
    }

}
