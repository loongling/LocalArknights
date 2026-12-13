package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 按**真实战斗数据**推进模组解锁任务（{@code user.equipment.missions}）。
 *
 * <p>数据来源（/quest/battleFinish 解密后的 BattleData）：
 * <ul>
 *   <li>{@code battleData.stats.charList[instId][6]} —— 6 槽伤害：0=NONE 1=物理 2=魔法 3=真实 4=治疗 5=元素</li>
 *   <li>{@code charList[instId][5]} —— 元素破条次数</li>
 *   <li>{@code charStats} —— 按干员的 {@code SPAWN}/{@code DEAD}/{@code WITHDRAW}</li>
 *   <li>{@code skillTrigStats} —— 按「技能×干员」的释放次数</li>
 *   <li>{@code extraBattleInfo} —— 键形如 {@code KILL_COUNT,<charId>}、{@code OUTPUT_DAMAGE_TOTAL,<charId>}、
 *       {@code DEATHDETAIL,<charId>,<enemyTag|enemyId>}、{@code SIMPLE,<enemyId>,fall_down}</li>
 * </ul>
 *
 * <p>只推进「参数能可靠解析」的模板；解析不出来的一律跳过（绝不瞎加），
 * 这样不会把任务推到错误方向。
 */
public final class checkBattleEquipUlk {

    private checkBattleEquipUlk() {
    }

    /** uniequip_table.missionList 懒加载 */
    private static volatile JSONObject MISSION_TABLE = null;

    static JSONObject missionTable() {
        JSONObject cached = MISSION_TABLE;
        if (cached != null) {
            return cached;
        }
        JSONObject out = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/uniequip_table.json";
            JSONObject table = JSONObject.parseObject(new String(
                    Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
            JSONObject missions = table == null ? null : table.getJSONObject("missionList");
            if (missions != null) {
                out = missions;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[equipUlk] 读取 missionList 失败: {}", e.toString());
        }
        MISSION_TABLE = out;
        return out;
    }

    /** 一场战斗里与模组任务相关的度量 */
    static final class Metrics {
        final Map<String, double[]> damage = new HashMap<>();      // charId -> [物理, 魔法, 真实]
        final Map<String, Double> heal = new HashMap<>();          // charId -> 治疗
        final Map<String, Double> element = new HashMap<>();       // charId -> 元素破条（全部元素合计）
        final Map<String, double[]> elementSlot = new HashMap<>(); // charId -> [SANITY..ANGER]（elemType-1）
        final Map<String, Double> outputDamage = new HashMap<>();  // OUTPUT_DAMAGE_TOTAL,<charId>
        final Map<String, Double> epBreak = new HashMap<>();       // OUTOUT_EP_BREAK_CNT,<charId>
        final Map<String, Double> elementDamage = new HashMap<>(); // OUTOUT_ELEMENT_DAMAGE_TOTAL,<charId>
        final Map<String, Double> kills = new HashMap<>();         // charId -> 击杀数
        final Map<String, Double> spawn = new HashMap<>();         // charId -> 部署次数
        final Map<String, Double> skillCast = new HashMap<>();     // charId -> 技能释放总次数
        final Map<String, Double> skillCastBySkill = new HashMap<>(); // "charId|skillId" -> 次数
        final Map<String, Double> deathDetail = new HashMap<>();   // "DEATHDETAIL,<charId>,<suffix>" -> 次数
        final Set<String> squadCharIds = new HashSet<>();           // 编队 charId（不含 token_）
        double fallDown = 0;                                       // SIMPLE,*,fall_down 合计
        double deaths = 0;                                         // 全队被击倒次数
        int completeState = 0;                                     // 本场星级

        double damageOf(String charId) {
            double[] d = damage.get(charId);
            return d == null ? 0 : d[0] + d[1] + d[2];
        }
    }

    /** 从一场战斗里抽取度量；charList 的 instId 用存档映射成 charId */
    static Metrics collect(JSONObject userData, JSONObject battleData) {
        Metrics m = new Metrics();
        JSONObject stats = battleData == null ? null
                : (battleData.getJSONObject("battleData") == null ? null
                   : battleData.getJSONObject("battleData").getJSONObject("stats"));
        if (stats == null) {
            return m;
        }
        Map<String, String> instToChar = new HashMap<>();
        JSONObject troop = userData == null ? null : userData.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars != null) {
            for (String inst : chars.keySet()) {
                JSONObject c = chars.getJSONObject(inst);
                if (c != null && c.getString("charId") != null) {
                    instToChar.put(inst, c.getString("charId"));
                }
            }
        }

        JSONObject charList = stats.getJSONObject("charList");
        if (charList != null) {
            for (String inst : charList.keySet()) {
                String charId = instToChar.get(inst);
                if (charId == null) {
                    continue;
                }
                JSONArray arr = charList.getJSONArray(inst);
                if (arr == null || arr.size() < 7) {
                    continue;
                }
                JSONArray six = arr.getJSONArray(6);
                if (six != null && six.size() == 6) {
                    double[] d = m.damage.computeIfAbsent(charId, k -> new double[3]);
                    d[0] += six.getDoubleValue(1);
                    d[1] += six.getDoubleValue(2);
                    d[2] += six.getDoubleValue(3);
                    m.heal.merge(charId, six.getDoubleValue(4), Double::sum);
                    // 元素伤害单独统计，不能混进「元素破条次数」（old5/03）
                    m.elementDamage.merge(charId, six.getDoubleValue(5), Double::sum);
                }
                JSONArray five = arr.getJSONArray(5);
                if (five != null) {
                    double[] slots = m.elementSlot.computeIfAbsent(charId, k -> new double[5]);
                    double sum = 0;
                    for (int i = 0; i < five.size() && i < 5; i++) {
                        double v = five.getDoubleValue(i);
                        slots[i] += v;
                        sum += v;
                    }
                    if (sum > 0) {
                        m.element.merge(charId, sum, Double::sum);
                    }
                }
            }
        }

        m.completeState = battleData.getIntValue("completeState");

        JSONArray idList = stats.getJSONArray("idList");
        if (idList != null) {
            for (int i = 0; i < idList.size(); i++) {
                String charId = idList.getString(i);
                if (charId != null && !charId.startsWith("token_")) {
                    m.squadCharIds.add(charId);
                }
            }
        }
        if (m.squadCharIds.isEmpty()) {
            // idList 缺失时退化：用 charList 映射出的 charId 当编队
            m.squadCharIds.addAll(m.damage.keySet());
        }

        JSONArray charStats = stats.getJSONArray("charStats");
        if (charStats != null) {
            for (int i = 0; i < charStats.size(); i++) {
                JSONObject one = charStats.getJSONObject(i);
                if (one == null) {
                    continue;
                }
                JSONObject key = one.getJSONObject("Key");
                if (key == null) {
                    continue;
                }
                String charId = key.getString("charId");
                String counter = key.getString("counterType");
                if ("SPAWN".equals(counter) && charId != null) {
                    m.spawn.merge(charId, (double) one.getIntValue("Value"), Double::sum);
                } else if ("DEAD".equals(counter)) {
                    m.deaths += one.getIntValue("Value");
                }
            }
        }

        JSONArray skillTrig = stats.getJSONArray("skillTrigStats");
        if (skillTrig != null) {
            for (int i = 0; i < skillTrig.size(); i++) {
                JSONObject one = skillTrig.getJSONObject(i);
                if (one == null) {
                    continue;
                }
                JSONObject key = one.getJSONObject("Key");
                String charId = key == null ? null : key.getString("charId");
                String skillId = key == null ? null : key.getString("skillId");
                if (charId != null) {
                    double v = one.getIntValue("Value");
                    m.skillCast.merge(charId, v, Double::sum);
                    if (skillId != null) {
                        m.skillCastBySkill.merge(charId + "|" + skillId, v, Double::sum);
                    }
                }
            }
        }

        JSONObject info = stats.getJSONObject("extraBattleInfo");
        if (info != null) {
            for (String key : info.keySet()) {
                double v = info.getDoubleValue(key);
                if (key.startsWith("KILL_COUNT,")) {
                    m.kills.merge(key.substring("KILL_COUNT,".length()), v, Double::sum);
                } else if (key.startsWith("SPAWN,")) {
                    m.spawn.merge(key.substring("SPAWN,".length()), v, Double::sum);
                } else if (key.startsWith("DEATHDETAIL,")) {
                    m.deathDetail.merge(key, v, Double::sum);
                } else if (key.startsWith("SIMPLE,") && key.endsWith(",fall_down")) {
                    m.fallDown += v;
                } else if (key.startsWith("OUTPUT_DAMAGE_TOTAL,")) {
                    m.outputDamage.merge(key.substring("OUTPUT_DAMAGE_TOTAL,".length()), v, Double::sum);
                } else if (key.startsWith("OUTOUT_EP_BREAK_CNT,") || key.startsWith("OUTPUT_EP_BREAK_CNT,")) {
                    int at = key.indexOf(',');
                    m.epBreak.merge(key.substring(at + 1), v, Double::sum);
                } else if (key.startsWith("OUTOUT_ELEMENT_DAMAGE_TOTAL,")
                        || key.startsWith("OUTPUT_ELEMENT_DAMAGE_TOTAL,")) {
                    int at = key.indexOf(',');
                    m.elementDamage.merge(key.substring(at + 1), v, Double::sum);
                }
            }
        }
        return m;
    }

    /** 参数里的关卡 id（形如 main_03-08 / sub_05-1-1 / act37side_01 / tr_12 / wk_kc_3） */
    private static String stageIdIn(JSONArray params) {
        if (params == null) {
            return null;
        }
        for (int i = 0; i < params.size(); i++) {
            String s = params.getString(i);
            if (s != null && (s.startsWith("main_") || s.startsWith("sub_") || s.startsWith("act")
                    || s.startsWith("tr_") || s.startsWith("wk_") || s.startsWith("guide_"))) {
                return s;
            }
        }
        return null;
    }

    /** 条件键（DEATHDETAIL,... / SIMPLE,...） */
    private static String condKeyIn(JSONArray params) {
        if (params == null) {
            return null;
        }
        for (int i = 0; i < params.size(); i++) {
            String s = params.getString(i);
            if (s != null && (s.startsWith("DEATHDETAIL,") || s.startsWith("SIMPLE,"))) {
                return s;
            }
        }
        return null;
    }

    /** 条件键的实际值 */
    private static double condValue(Metrics m, String key) {
        if (key == null) {
            return 0;
        }
        if (key.startsWith("DEATHDETAIL,")) {
            if (key.endsWith(",fall_down")) {
                return m.fallDown;
            }
            Double v = m.deathDetail.get(key);
            if (v != null) {
                return v;
            }
            // 通配：DEATHDETAIL,<charId>,<suffix> 里 suffix 用 ';' 分隔多选
            return 0;
        }
        if (key.startsWith("SIMPLE,") || key.contains("fall_down")) {
            return m.fallDown;
        }
        return 0;
    }

    /** 把字符串安全转成 int（非法返回 0） */
    private static int parseNum(String v) {
        if (v == null) {
            return 0;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 参数里最大的数字（给缺失 target 的任务兜底用） */
    private static int maxNum(JSONArray params) {
        int best = 0;
        if (params == null) {
            return 0;
        }
        for (int i = 0; i < params.size(); i++) {
            String s = params.getString(i);
            if (s == null) {
                continue;
            }
            try {
                best = Math.max(best, Integer.parseInt(s.trim()));
            } catch (NumberFormatException ignored) {
                // 非数字跳过
            }
        }
        return best;
    }

    /** 取参数里第 n 个数字（跳过非数字项） */
    private static int numAt(JSONArray params, int nth) {
        int seen = 0;
        for (int i = 0; i < params.size(); i++) {
            String s = params.getString(i);
            if (s == null) {
                continue;
            }
            try {
                int v = Integer.parseInt(s.trim());
                if (seen == nth) {
                    return v;
                }
                seen++;
            } catch (NumberFormatException ignored) {
                // 非数字跳过
            }
        }
        return 0;
    }

    /** 干员的职业（character_table.profession） */
    private static String professionOf(String charId) {
        JSONObject def = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        return def == null ? null : def.getString("profession");
    }

    /** 干员的位置（MELEE / RANGED） */
    private static String positionOf(String charId) {
        JSONObject def = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        if (def == null) {
            return null;
        }
        String pos = def.getString("position");
        return pos == null ? null : pos.toUpperCase();
    }

    /**
     * 解析 {@code "13,TANK"} / {@code "13,PIONEER;13,SNIPER"} 这类「其他成员中该组人数上限」约束。
     * 13 视为不限。返回 true 表示满足。
     */
    static boolean squadLimitOk(Metrics m, String targetCharId, String spec, boolean byPosition) {
        if (spec == null || spec.isEmpty()) {
            return true;
        }
        for (String part : spec.split(";")) {
            if (part.isEmpty()) {
                continue;
            }
            String[] kv = part.split(",");
            int limit;
            String group;
            if (kv.length >= 2) {
                try {
                    limit = Integer.parseInt(kv[0].trim());
                } catch (NumberFormatException e) {
                    limit = 13;
                }
                group = kv[1].trim().toUpperCase();
            } else {
                // 只有组名：视为「不得编入」
                limit = 0;
                group = kv[0].trim().toUpperCase();
            }
            if (limit >= 13) {
                continue;      // 不限
            }
            int count = 0;
            for (String other : m.squadCharIds) {
                if (other.equals(targetCharId)) {
                    continue;
                }
                String v = byPosition ? positionOf(other) : professionOf(other);
                if (group.equals(v)) {
                    count++;
                }
            }
            if (count > limit) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code "MEDIC;TANK"} 这类「其他成员不得含这些职业」约束。
     */
    static boolean squadExcludeOk(Metrics m, String targetCharId, String spec) {
        if (spec == null || spec.isEmpty()) {
            return true;
        }
        for (String part : spec.split(";")) {
            String group = part.trim().toUpperCase();
            if (group.isEmpty()) {
                continue;
            }
            for (String other : m.squadCharIds) {
                if (other.equals(targetCharId)) {
                    continue;
                }
                if (group.equals(professionOf(other))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 单个任务在本次战斗里应推进多少（0 表示不推进）。
     * 只处理参数能可靠解析的模板。
     */
    static int deltaOf(String template, JSONArray params, String battleStage, Metrics m) {
        if (template == null || params == null) {
            return 0;
        }
        String stage = stageIdIn(params);
        boolean stageOk = stage == null || stage.equals(battleStage);
        String condKey = condKeyIn(params);

        switch (template) {
            case "EquipmentDamageTotal": {
                // [charId, N, ...]
                String charId = params.getString(0);
                int need = numAt(params, 0);
                if (charId == null || need <= 0) {
                    return 0;
                }
                // 「由 X 造成 N 伤害」以 extraBattleInfo 的输出伤害为准；没有该键才用 charList[6] 求和
                double dealt = m.outputDamage.containsKey(charId)
                        ? m.outputDamage.get(charId) : m.damageOf(charId);
                int got = (int) Math.floor(Math.abs(dealt));
                return got >= need ? need : got;
            }
            case "EquipmentBattleCharDamage": {
                // [次数, charId, N]
                String charId = params.getString(1);
                int need = numAt(params, 1);
                return charId != null && need > 0 && m.damageOf(charId) >= need ? 1 : 0;
            }
            case "EquipmentCharKilled":
            case "EquipmentBattleCharKilled": {
                String charId = params.size() > 0 && params.getString(0) != null
                        && params.getString(0).startsWith("char_") ? params.getString(0) : params.getString(1);
                int need = numAt(params, params.size() > 1 ? 1 : 0);
                if (charId == null || need <= 0) {
                    return 0;
                }
                double got = m.kills.getOrDefault(charId, 0.0);
                return got >= need ? 1 : 0;
            }
            case "EquipmentCharKilledStage": {
                // [星级, stageId, charId, N, ...]
                String charId = params.getString(2);
                int need = numAt(params, 0);      // 第一个数字是星级，第二个才是击杀数
                int killsNeed = numAt(params, 1);
                if (charId == null || killsNeed <= 0) {
                    return 0;
                }
                return stageOk && m.kills.getOrDefault(charId, 0.0) >= killsNeed ? 1 : 0;
            }
            case "EquipmentDeployTotal": {
                // [N, charId, ...]
                String charId = params.getString(1);
                int need = numAt(params, 0);
                if (charId == null || need <= 0) {
                    return 0;
                }
                double deployed = m.spawn.getOrDefault(charId, 0.0);
                return deployed >= need ? (int) deployed : 0;
            }
            case "EquipmentDeployStage": {
                // [星级, stageId, charId, N?]
                if (!stageOk) {
                    return 0;
                }
                String charId = params.getString(2);
                return charId != null && m.spawn.getOrDefault(charId, 0.0) >= 1 ? 1 : 0;
            }
            case "EquipmentSkillCastStage": {
                // 实测参数: [星级, stageId, skillId, 次数, charId]
                int starNeed = parseNum(params.getString(0));
                String wantStage = params.getString(1);
                String skillId = params.getString(2);
                int need = params.size() > 3 ? parseNum(params.getString(3)) : 0;
                String charId = params.size() > 4 ? params.getString(4) : null;
                if (charId == null || !charId.startsWith("char_") || need <= 0) {
                    return 0;
                }
                if (wantStage != null && !wantStage.equals(battleStage)) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;      // 星级不够（通关星级由 completeState 反映）
                }
                double casts = skillId == null
                        ? m.skillCast.getOrDefault(charId, 0.0)
                        : m.skillCastBySkill.getOrDefault(charId + "|" + skillId, 0.0);
                return casts >= need ? 1 : 0;
            }
            case "EquipmentSkillCast":
            case "EquipmentSkillCastBattle": {
                // 这两种是「任意关卡/单场内释放 N 次」：参数里有 charId 与次数，
                // 若还给了 skillId 则只算该技能
                String charId = null;
                String skillId = null;
                for (int i = 0; i < params.size(); i++) {
                    String p = params.getString(i);
                    if (p == null) {
                        continue;
                    }
                    if (p.startsWith("char_")) {
                        charId = p;
                    } else if (p.startsWith("sk")) {
                        skillId = p;
                    }
                }
                int need = numAt(params, "EquipmentSkillCastStage".equals(template) ? 3 : 0);
                if (charId == null || need <= 0 || !stageOk) {
                    return 0;
                }
                double casts = skillId == null
                        ? m.skillCast.getOrDefault(charId, 0.0)
                        : m.skillCastBySkill.getOrDefault(charId + "|" + skillId, 0.0);
                return casts >= need ? 1 : 0;
            }
            case "EquipmentEventTotal": {
                // [charId, 条件键, N]
                int need = numAt(params, 0);
                double got = condValue(m, condKey);
                if (need <= 0) {
                    return 0;
                }
                return got >= need ? 1 : 0;
            }
            case "EquipmentEventBattleMore":
            case "EquipmentEventStageMore": {
                // [次数, (stageId), charId, 条件键, N]
                int need = numAt(params, numAt(params, 0) > 0 ? 1 : 0);
                if (need <= 0) {
                    need = numAt(params, 1);
                }
                if (!stageOk || need <= 0) {
                    return 0;
                }
                return condValue(m, condKey) >= need ? 1 : 0;
            }
            case "EquipmentEventStageKill": {
                // [星级, stageId, charId, N, 条件键, M]
                int killsNeed = numAt(params, 1);
                int condNeed = numAt(params, 2);
                String charId = params.getString(2);
                if (!stageOk || charId == null) {
                    return 0;
                }
                boolean killOk = killsNeed <= 0 || m.kills.getOrDefault(charId, 0.0) >= killsNeed;
                boolean condOk = condNeed <= 0 || condValue(m, condKey) >= condNeed;
                return killOk && condOk ? 1 : 0;
            }
            case "EquipmentElementBurst": {
                // 实测参数: ['char_id', N, elemType]，elemType 1=神经 2=侵蚀 3=灼燃 4=凋亡
                String charId = params.getString(0);
                int need = params.size() > 1 ? parseNum(params.getString(1)) : 0;
                int elemType = params.size() > 2 ? parseNum(params.getString(2)) : 0;
                if (charId == null || !charId.startsWith("char_") || need <= 0) {
                    return 0;
                }
                // charList[5] = CharAdvancedStats.outputEpBreakCnt（长 5，按元素分槽，索引 = elemType-1）
                double[] slots = m.elementSlot.get(charId);
                double got = 0;
                if (elemType >= 1 && elemType <= 5 && slots != null) {
                    got = slots[elemType - 1];
                } else if (elemType < 1) {
                    got = m.element.getOrDefault(charId, 0.0);   // 没给元素类型才用合计
                }
                if (got <= 0) {
                    // 回退到 extraBattleInfo 的上报版（只有合计，分不出元素，但聊胜于无）
                    got = m.epBreak.getOrDefault(charId, 0.0);
                }
                // 「累计造成 N 次」是计数型：按实际次数推进（record 会按 target 截断）
                return got >= need ? (int) got : 0;
            }
            case "EquipmentSquadNoAnyDead":
            case "EquipmentSquadNum":
            case "EquipmentSquadPro":
            case "EquipmentSquadProEx":
            case "EquipmentSquadPos": {
                // 公共前置：3 星（param[0]）+ 指定关卡（param[1]）+ 编入并上场（param[2]）
                if (!stageOk) {
                    return 0;
                }
                int needStar = numAt(params, 0);
                if (needStar > 0 && m.completeState < needStar) {
                    return 0;
                }
                String targetCharId = params.getString(2);
                if (targetCharId == null || targetCharId.isEmpty()) {
                    return 0;
                }
                if (!m.squadCharIds.contains(targetCharId)) {
                    return 0;      // 没编入
                }
                if (m.spawn.getOrDefault(targetCharId, 0.0) < 1) {
                    return 0;      // 编入但没上场
                }
                String spec = params.size() > 3 ? params.getString(3) : null;
                switch (template) {
                    case "EquipmentSquadNoAnyDead":
                        return m.deaths == 0 ? 1 : 0;
                    case "EquipmentSquadNum": {
                        int limit = spec == null ? 0 : 0;
                        try {
                            limit = Integer.parseInt(spec == null ? "0" : spec.trim());
                        } catch (NumberFormatException e) {
                            return 0;
                        }
                        int others = Math.max(0, m.squadCharIds.size() - 1);
                        return others <= limit ? 1 : 0;
                    }
                    case "EquipmentSquadPos":
                        return squadLimitOk(m, targetCharId, spec, true) ? 1 : 0;
                    case "EquipmentSquadPro":
                        return squadLimitOk(m, targetCharId, spec, false) ? 1 : 0;
                    case "EquipmentSquadProEx":
                        return squadExcludeOk(m, targetCharId, spec) ? 1 : 0;
                    default:
                        return 0;
                }
            }
            default:
                return 0;      // 未覆盖的模板：不推进
        }
    }

    /**
     * 按一场战斗推进所有可算的模组任务。
     *
     * @return 本次实际推进的任务条数
     */
    /** 只关心条数的入口 */
    public static int record(JSONObject userData, JSONObject battleData) {
        return record(userData, battleData, null);
    }

    /**
     * 推进模组任务，并把「变化的任务」写进 {@code changedOut.missions.<missionId> = {value, target}}，
     * 供 playerDataDelta.modified.equipment 下发（与官服一致：只发变化项）。
     *
     * @param changedOut 可为 null
     * @return 变化的任务条数
     */
    public static int record(JSONObject userData, JSONObject battleData, JSONObject changedOut) {
        if (userData == null || battleData == null) {
            return 0;
        }
        JSONObject missionsDef = missionTable();
        JSONObject equipDict = ArknightsApplication.uniequipTable;
        if (missionsDef.isEmpty() || equipDict == null || equipDict.isEmpty()) {
            return 0;
        }
        // 失败结算不推进模组任务（completeState: 1=失败，2/3=通关）
        if (battleData.getIntValue("completeState") == 1) {
            return 0;
        }
        String battleStage = battleData.getString("stageId");
        Metrics metrics = collect(userData, battleData);
        if (metrics.damage.isEmpty() && metrics.kills.isEmpty() && metrics.spawn.isEmpty()
                && metrics.skillCast.isEmpty() && metrics.fallDown == 0 && metrics.deathDetail.isEmpty()) {
            return 0;      // 没有任何可用度量
        }

        JSONObject equipment = userData.getJSONObject("equipment");
        if (equipment == null) {
            equipment = new JSONObject(true);
            userData.put("equipment", equipment);
        }
        JSONObject tracked = equipment.getJSONObject("missions");
        if (tracked == null) {
            tracked = new JSONObject(true);
            equipment.put("missions", tracked);
        }

        int changed = 0;
        for (String equipId : equipDict.keySet()) {
            JSONObject def = equipDict.getJSONObject(equipId);
            if (def == null || !def.getBooleanValue("hasUnlockMission")) {
                continue;
            }
            JSONArray list = def.getJSONArray("missionList");
            if (list == null) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                String missionId = list.getString(i);
                if (missionId == null) {
                    continue;
                }
                JSONObject mdef = missionsDef.getJSONObject(missionId);
                if (mdef == null) {
                    continue;
                }
                int delta = deltaOf(mdef.getString("template"), mdef.getJSONArray("paramList"),
                        battleStage, metrics);
                if (delta <= 0) {
                    continue;
                }
                JSONObject record = tracked.getJSONObject(missionId);
                if (record == null) {
                    record = new JSONObject(true);
                    record.put("value", 0);
                    record.put("target", 0);
                    tracked.put(missionId, record);
                }
                int target = record.getIntValue("target");
                int value = record.getIntValue("value");
                if (target <= 0) {
                    // target 缺失时用参数里的最大数字兜底（通常是门槛值）
                    target = Math.max(1, maxNum(mdef.getJSONArray("paramList")));
                    record.put("target", target);
                }
                if (value >= target) {
                    continue;
                }
                int next = Math.min(target, value + delta);
                if (next != value) {
                    record.put("value", next);
                    changed++;
                    if (changedOut != null) {
                        JSONObject missions = changedOut.getJSONObject("missions");
                        if (missions == null) {
                            missions = new JSONObject(true);
                            changedOut.put("missions", missions);
                        }
                        JSONObject one = new JSONObject(true);
                        one.put("value", next);
                        one.put("target", target);
                        missions.put(missionId, one);
                    }
                }
            }
        }
        if (changed > 0) {
            ArknightsApplication.LOGGER.info("[equipUlk] 关卡 {} 推进了 {} 条模组任务", battleStage, changed);
        }
        return changed;
    }
}
