package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按真实战斗数据推进模组解锁任务（{@code user.equipment.missions}），完整覆盖 uniequip_table 全部 32 种模板。
 *
 * <p>数据来源（/quest/battleFinish 解密后的 BattleData）：
 * <ul>
 *   <li>{@code battleData.stats.charList[instId][6]} —— 6 槽伤害：0=NONE 1=物理 2=魔法 3=真实 4=治疗 5=元素</li>
 *   <li>{@code charList[instId][5]} —— 元素破条次数（长 5，索引 = elemType - 1）</li>
 *   <li>{@code charStats} —— 按干员的 {@code SPAWN}/{@code DEAD}/{@code WITHDRAW}</li>
 *   <li>{@code skillTrigStats} —— 按「技能×干员」的释放次数</li>
 *   <li>{@code extraBattleInfo} —— 键形如 {@code KILL_COUNT,<charId>}、{@code OUTPUT_DAMAGE_TOTAL,<charId>}、
 *       {@code OUTOUT_ELEMENT_DAMAGE_TOTAL,<charId>}、{@code DEATHDETAIL,<charId>,<enemyTag|enemyId>}、
 *       {@code SIMPLE,<enemyId>,fall_down}</li>
 *   <li>{@code journal.logs} —— 部署顺序线索（用于 EquipmentDeployCharOrder / EquipmentDeployOneNoEvac）</li>
 * </ul>
 */
public final class checkBattleEquipUlk {

    private checkBattleEquipUlk() {
    }

    /** uniequip_table.missionList 懒加载 */
    private static volatile JSONObject MISSION_TABLE = null;

    public static JSONObject missionTable() {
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

    /**
     * 按 uniequip_table 全部 32 种模板精确计算存档目标值（target）。
     * 供 charBuild.missionTargetOf、repairEquipMissions 及战斗结算自愈共用。
     */
    public static int targetOf(JSONObject missionDef) {
        if (missionDef == null) {
            return 1;
        }
        String template = missionDef.getString("template");
        JSONArray params = missionDef.getJSONArray("paramList");
        if (template == null || params == null || params.isEmpty()) {
            return 1;
        }
        switch (template) {
            // 单局指定关卡达标型（进度条均为 0/1）
            case "EquipmentCharKilledStage":
            case "EquipmentDamageStage":
            case "EquipmentDamageTypeStage":
            case "EquipmentDeployOneNoEvac":
            case "EquipmentElementBurstStage":
            case "EquipmentEventStageKill":
            case "EquipmentEventStageMore":
            case "EquipmentSkillCastStage":
            case "EquipmentSquadNoAnyDead":
            case "EquipmentSquadNum":
            case "EquipmentSquadPos":
            case "EquipmentSquadPro":
            case "EquipmentSquadProEx":
            case "EquipmentSquadStar":
            case "EquipmentStageDeployCntAndSpec":
                return 1;
            // 多局达标计数型（param[0] 为要求局数）
            case "EquipmentBattleCharDamage":
            case "EquipmentBattleCharKilled":
            case "EquipmentDeployCharAndKillCnt":
            case "EquipmentDeployCharOrder":
            case "EquipmentDeployStage":
            case "EquipmentEventBattleMore":
            case "EquipmentSkillCastBattle":
            case "EquipmentSquadProStage":
            case "EquipmentSquadStarStage":
            // 累计召唤型（param[0] 为累计次数）
            case "EquipmentDeployTotal": {
                int v = parseNum(params.getString(0));
                return v > 0 ? v : 1;
            }
            // 累计数值型（param[1] 为目标值）
            case "EquipmentCharKilled":
            case "EquipmentDamageTotal":
            case "EquipmentDamageTotalWithToken":
            case "EquipmentDamageTypeTotal":
            case "EquipmentElementBurst": {
                int v = params.size() > 1 ? parseNum(params.getString(1)) : 0;
                return v > 0 ? v : 1;
            }
            // 累计事件/技能释放型（param[2] 为目标值）
            case "EquipmentEventTotal":
            case "EquipmentSkillCast": {
                int v = params.size() > 2 ? parseNum(params.getString(2)) : 0;
                return v > 0 ? v : 1;
            }
            default: {
                int best = maxNum(params);
                return best > 0 ? best : 1;
            }
        }
    }

    enum SquadMode {
        PRO, POS, STAR
    }

    /** 一场战斗里与模组任务相关的度量 */
    static final class Metrics {
        final Map<String, double[]> damage = new HashMap<>();      // charId -> [物理, 魔法, 真实]
        final Map<String, Double> heal = new HashMap<>();          // charId -> 治疗
        final Map<String, Double> elementDmg = new HashMap<>();    // charId -> charList[6][5] 元素伤害
        final Map<String, Double> element = new HashMap<>();       // charId -> 元素破条（全部元素合计）
        final Map<String, double[]> elementSlot = new HashMap<>(); // charId -> [SANITY..ANGER]（elemType-1）
        final Map<String, Double> outputDamage = new HashMap<>();  // OUTPUT_DAMAGE_TOTAL,<charId>
        final Map<String, Double> epBreak = new HashMap<>();       // OUTOUT_EP_BREAK_CNT,<charId>
        final Map<String, Double> elementDamage = new HashMap<>(); // OUTOUT_ELEMENT_DAMAGE_TOTAL,<charId>
        final Map<String, Double> kills = new HashMap<>();         // charId -> 击杀数
        final Map<String, Double> spawn = new HashMap<>();         // charId -> 部署次数
        final Map<String, Double> withdraw = new HashMap<>();      // charId -> 撤退次数
        final Map<String, Double> charDead = new HashMap<>();      // charId -> 被击倒次数
        final Map<String, Double> skillCast = new HashMap<>();     // charId -> 技能释放总次数
        final Map<String, Double> skillCastBySkill = new HashMap<>(); // "charId|skillId" -> 次数
        final Map<String, Double> deathDetail = new HashMap<>();   // "DEATHDETAIL,<charId>,<suffix>" -> 次数
        final Set<String> squadCharIds = new HashSet<>();          // 编队 charId（不含 token_，可含助战）
        final List<String> deployOrder = new ArrayList<>();        // 局内非 token_ 我方干员部署顺序
        String assistCharId = null;                                // 本场助战干员 charId（非助战任务排除）
        double fallDown = 0;                                       // SIMPLE,*,fall_down 合计
        double deaths = 0;                                         // 全队被击倒次数
        int completeState = 0;                                     // 本场星级

        double damageOf(String charId) {
            double[] d = damage.get(charId);
            return d == null ? 0 : d[0] + d[1] + d[2];
        }

        double damageByType(String charId, int dmgType) {
            if (dmgType == 5) {
                double v = elementDmg.getOrDefault(charId, 0.0);
                return v > 0 ? v : elementDamage.getOrDefault(charId, 0.0);
            }
            if (dmgType == 4) {
                // 部分凋亡/元素伤害关卡 param[4]=4，优先读元素伤害，再回退治疗/总伤害
                double el = elementDmg.getOrDefault(charId, 0.0);
                if (el <= 0) {
                    el = elementDamage.getOrDefault(charId, 0.0);
                }
                if (el > 0) {
                    return el;
                }
                return heal.getOrDefault(charId, 0.0);
            }
            if (dmgType >= 1 && dmgType <= 3) {
                double[] d = damage.get(charId);
                return d == null ? 0 : d[dmgType - 1];
            }
            return outputDamage.containsKey(charId) ? outputDamage.get(charId) : damageOf(charId);
        }

        boolean isAssist(String charId) {
            return assistCharId != null && !assistCharId.isEmpty() && assistCharId.equals(charId);
        }

        String deployedAtOrder(int oneBasedOrder) {
            if (oneBasedOrder <= 0) {
                return null;
            }
            if (oneBasedOrder <= deployOrder.size()) {
                return deployOrder.get(oneBasedOrder - 1);
            }
            // 兜底：若战报未携带 journal，且整场仅部署了 1 名非 token_ 干员，则该干员必为第 1 位部署
            if (oneBasedOrder == 1 && deployOrder.isEmpty()) {
                String sole = null;
                int nonTokenCnt = 0;
                for (Map.Entry<String, Double> e : spawn.entrySet()) {
                    String cid = e.getKey();
                    if (cid != null && !cid.startsWith("token_") && e.getValue() != null && e.getValue() >= 1.0) {
                        sole = cid;
                        nonTokenCnt++;
                    }
                }
                if (nonTokenCnt == 1) {
                    return sole;
                }
            }
            return null;
        }
    }

    /** 从一场战斗里抽取度量；charList 的 instId 用存档映射成 charId */
    static Metrics collect(JSONObject userData, JSONObject battleData) {
        return collect(userData, battleData, null);
    }

    static Metrics collect(JSONObject userData, JSONObject battleData, String assistCharId) {
        Metrics m = new Metrics();
        m.assistCharId = assistCharId;
        JSONObject inner = battleData == null ? null : battleData.getJSONObject("battleData");
        JSONObject stats = inner == null ? null : inner.getJSONObject("stats");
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
                    // six[5] 为元素伤害（ELEMENT），独立存入 elementDmg，不混入破条次数 m.element
                    double elemDmg = six.getDoubleValue(5);
                    if (elemDmg > 0) {
                        m.elementDmg.merge(charId, elemDmg, Double::sum);
                    }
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
            m.squadCharIds.addAll(m.damage.keySet());
        }
        if (assistCharId != null && !assistCharId.isEmpty() && !assistCharId.startsWith("token_")) {
            m.squadCharIds.add(assistCharId);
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
                int val = one.getIntValue("Value");
                if ("SPAWN".equals(counter) && charId != null) {
                    m.spawn.merge(charId, (double) val, Double::sum);
                } else if ("DEAD".equals(counter)) {
                    m.deaths += val;
                    if (charId != null) {
                        m.charDead.merge(charId, (double) val, Double::sum);
                    }
                } else if ("WITHDRAW".equals(counter) && charId != null) {
                    m.withdraw.merge(charId, (double) val, Double::sum);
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

        // 解析 battleData.journal.logs 中的手动部署顺序（仅取非 token_ 的 char_）
        parseDeployOrder(inner, m);
        return m;
    }

    private static void parseDeployOrder(JSONObject innerBattleData, Metrics m) {
        if (innerBattleData == null) {
            return;
        }
        JSONObject journal = innerBattleData.getJSONObject("journal");
        if (journal == null) {
            return;
        }
        JSONArray logs = journal.getJSONArray("logs");
        if (logs == null || logs.isEmpty()) {
            return;
        }
        for (int i = 0; i < logs.size(); i++) {
            JSONObject entry = logs.getJSONObject(i);
            if (entry == null) {
                continue;
            }
            String opType = entry.getString("opType");
            String type = entry.getString("type");
            boolean isDeployLog = "UNIT_BORN".equals(opType) || "PLAYER_OPERATION".equals(opType)
                    || "DEPLOY".equals(opType) || "SPAWN".equals(opType)
                    || "UNIT_BORN".equals(type) || "DEPLOY".equals(type);
            if (!isDeployLog) {
                continue;
            }
            if (entry.getBooleanValue("notManuallySpawn") || entry.getBooleanValue("isAuto")) {
                continue;
            }
            String cid = entry.getString("charId");
            if (cid == null) {
                cid = entry.getString("unitId");
            }
            if (cid == null) {
                JSONObject data = entry.getJSONObject("data");
                if (data != null) {
                    cid = data.getString("charId");
                    if (cid == null) {
                        cid = data.getString("unitId");
                    }
                }
            }
            if (cid != null && cid.startsWith("char_")) {
                m.deployOrder.add(cid);
            }
        }
    }

    /** 参数里的关卡 id（形如 main_03-08 / sub_05-1-1 / act37side_01 / a001_06 / a003_07 / tr_12 / wk_kc_3） */
    private static String stageIdIn(JSONArray params) {
        if (params == null) {
            return null;
        }
        for (int i = 0; i < params.size(); i++) {
            String s = params.getString(i);
            if (s != null && (s.startsWith("main_") || s.startsWith("sub_") || s.startsWith("act")
                    || s.startsWith("tr_") || s.startsWith("wk_") || s.startsWith("guide_")
                    || s.matches("^a\\d+_.*"))) {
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

    /** 条件键的实际值（支持 DEATHDETAIL 多条件 ';' 求和，以及 SIMPLE fall_down） */
    private static double condValue(Metrics m, String key) {
        if (key == null) {
            return 0;
        }
        if (key.startsWith("DEATHDETAIL,")) {
            if (key.endsWith(",fall_down")) {
                return m.fallDown;
            }
            Double exact = m.deathDetail.get(key);
            if (exact != null) {
                return exact;
            }
            // 按 DEATHDETAIL,<charId>,<suffix> 拆分，支持 suffix 用 ';' 分隔多选
            int firstComma = key.indexOf(',');
            int secondComma = firstComma >= 0 ? key.indexOf(',', firstComma + 1) : -1;
            if (secondComma > firstComma) {
                String prefix = key.substring(0, secondComma + 1);
                String suffix = key.substring(secondComma + 1);
                if (suffix.contains(";")) {
                    double sum = 0;
                    for (String part : suffix.split(";")) {
                        String p = part.trim();
                        if (p.isEmpty()) {
                            continue;
                        }
                        sum += m.deathDetail.getOrDefault(prefix + p, 0.0);
                    }
                    return sum;
                }
            }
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

    /** 参数里最大的数字（兜底用） */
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
            }
        }
        return best;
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

    /** 干员星级字符串（character_table.rarity: "TIER_1"~"TIER_6" -> "1"~"6"，兼容 0~5 整数） */
    private static String rarityStarOf(String charId) {
        JSONObject def = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        if (def == null) {
            return null;
        }
        Object raw = def.get("rarity");
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number) {
            int n = ((Number) raw).intValue();
            return String.valueOf(n + 1);
        }
        String s = raw.toString().trim().toUpperCase();
        if (s.startsWith("TIER_")) {
            return s.substring("TIER_".length());
        }
        try {
            int n = Integer.parseInt(s);
            return String.valueOf(n <= 5 ? n + 1 : n);
        } catch (NumberFormatException e) {
            return s;
        }
    }

    private static double sumSkillCasts(Metrics m, String charId, String skillSpec) {
        if (skillSpec == null || skillSpec.isEmpty()) {
            return m.skillCast.getOrDefault(charId, 0.0);
        }
        double sum = 0;
        for (String sk : skillSpec.split(";")) {
            String s = sk.trim();
            if (!s.isEmpty()) {
                sum += m.skillCastBySkill.getOrDefault(charId + "|" + s, 0.0);
            }
        }
        return sum;
    }

    private static double sumSpawn(Metrics m, String idSpec) {
        if (idSpec == null || idSpec.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (String id : idSpec.split(";")) {
            String s = id.trim();
            if (!s.isEmpty()) {
                sum += m.spawn.getOrDefault(s, 0.0);
            }
        }
        return sum;
    }

    /**
     * 解析 {@code "1,PIONEER"} / {@code "13,3"} / {@code "999,WARRIOR"} / {@code "13,PIONEER;13,SNIPER"}：
     * 语义为「其他成员只能属于列出的白名单组，且各组人数不超过 limit（13/999 表示不限人数，但仍受白名单约束）」。
     * 若某项仅写组名（无逗号）或 limit &lt;= 0，视为禁止编入该组。
     */
    static boolean squadLimitOk(Metrics m, String targetCharId, String spec, SquadMode mode) {
        if (spec == null || spec.isEmpty()) {
            return true;
        }
        Map<String, Integer> whitelistCaps = new LinkedHashMap<>();
        Set<String> forbidden = new HashSet<>();
        for (String part : spec.split(";")) {
            if (part.isEmpty()) {
                continue;
            }
            String[] kv = part.split(",");
            if (kv.length >= 2) {
                int limit = parseNum(kv[0]);
                String group = kv[1].trim().toUpperCase();
                if (group.isEmpty()) {
                    continue;
                }
                if (limit <= 0) {
                    forbidden.add(group);
                } else {
                    whitelistCaps.put(group, limit);
                }
            } else {
                String group = kv[0].trim().toUpperCase();
                if (!group.isEmpty()) {
                    forbidden.add(group);
                }
            }
        }

        Map<String, Integer> counts = new HashMap<>();
        for (String other : m.squadCharIds) {
            if (other.equals(targetCharId)) {
                continue;
            }
            String val;
            if (mode == SquadMode.POS) {
                val = positionOf(other);
            } else if (mode == SquadMode.STAR) {
                val = rarityStarOf(other);
            } else {
                val = professionOf(other);
            }
            if (val != null) {
                val = val.toUpperCase();
            }
            if (val != null && forbidden.contains(val)) {
                return false;
            }
            if (!whitelistCaps.isEmpty()) {
                if (val == null || !whitelistCaps.containsKey(val)) {
                    return false;
                }
                counts.merge(val, 1, Integer::sum);
            }
        }

        for (Map.Entry<String, Integer> e : whitelistCaps.entrySet()) {
            int limit = e.getValue();
            if (limit < 13 && counts.getOrDefault(e.getKey(), 0) > limit) {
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
     * 完整支持 uniequip_table 全部 32 种模板。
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
                // [charId, dmgNeed, dmgType(0)]
                String charId = params.getString(0);
                int dmgType = params.size() > 2 ? parseNum(params.getString(2)) : 0;
                if (charId == null || m.isAssist(charId)) {
                    return 0;
                }
                double dealt = m.damageByType(charId, dmgType);
                return (int) Math.floor(Math.abs(dealt));
            }
            case "EquipmentDamageTotalWithToken": {
                // [charId;tokenIds, dmgNeed, ownerCharId]
                String ids = params.getString(0);
                String owner = params.size() > 2 ? params.getString(2) : null;
                if (ids == null || (owner != null && m.isAssist(owner))) {
                    return 0;
                }
                double sum = 0;
                for (String id : ids.split(";")) {
                    String s = id.trim();
                    if (s.isEmpty()) {
                        continue;
                    }
                    if (m.isAssist(s)) {
                        return 0;
                    }
                    if (m.outputDamage.containsKey(s)) {
                        sum += Math.abs(m.outputDamage.get(s));
                    } else {
                        sum += Math.abs(m.damageOf(s));
                    }
                }
                return (int) Math.floor(sum);
            }
            case "EquipmentDamageTypeTotal": {
                // [charId, dmgNeed, dmgType(5=元素)]
                String charId = params.getString(0);
                int dmgType = params.size() > 2 ? parseNum(params.getString(2)) : 5;
                if (charId == null || m.isAssist(charId)) {
                    return 0;
                }
                return (int) Math.floor(Math.abs(m.damageByType(charId, dmgType)));
            }
            case "EquipmentDamageStage":
            case "EquipmentDamageTypeStage": {
                // [starNeed, stageId, charId, dmgNeed, dmgTypeFlag]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int dmgNeed = params.size() > 3 ? parseNum(params.getString(3)) : 0;
                int dmgType = params.size() > 4 ? parseNum(params.getString(4)) : 0;
                if (!stageOk || charId == null || m.isAssist(charId) || dmgNeed <= 0) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                if (m.spawn.getOrDefault(charId, 0.0) < 1) {
                    return 0;
                }
                return Math.abs(m.damageByType(charId, dmgType)) >= dmgNeed ? 1 : 0;
            }
            case "EquipmentBattleCharDamage": {
                // [timesNeed, charId, dmgNeed]
                String charId = params.size() > 1 ? params.getString(1) : null;
                int need = params.size() > 2 ? parseNum(params.getString(2)) : 0;
                if (charId == null || m.isAssist(charId) || need <= 0) {
                    return 0;
                }
                double dealt = m.outputDamage.containsKey(charId)
                        ? m.outputDamage.get(charId) : m.damageOf(charId);
                return Math.abs(dealt) >= need ? 1 : 0;
            }
            case "EquipmentCharKilled": {
                // 累计歼灭型: [charId, totalNeed, charId]
                String charId = params.getString(0);
                if (charId == null || m.isAssist(charId)) {
                    return 0;
                }
                return (int) Math.floor(m.kills.getOrDefault(charId, 0.0));
            }
            case "EquipmentBattleCharKilled": {
                // 单局达标型: [timesNeed, charId, killNeed]
                String charId = params.size() > 1 ? params.getString(1) : null;
                int need = params.size() > 2 ? parseNum(params.getString(2)) : 0;
                if (charId == null || m.isAssist(charId) || need <= 0) {
                    return 0;
                }
                return m.kills.getOrDefault(charId, 0.0) >= need ? 1 : 0;
            }
            case "EquipmentCharKilledStage": {
                // [starNeed, stageId, charId, killsNeed, ...]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int killsNeed = params.size() > 3 ? parseNum(params.getString(3)) : 0;
                if (!stageOk || charId == null || m.isAssist(charId) || killsNeed <= 0) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                return m.kills.getOrDefault(charId, 0.0) >= killsNeed ? 1 : 0;
            }
            case "EquipmentDeployTotal": {
                // 累计部署/召唤型: [totalNeed, charIdOrTokenIds, ownerCharId]
                String idSpec = params.size() > 1 ? params.getString(1) : null;
                String owner = params.size() > 2 ? params.getString(2) : null;
                if (idSpec == null || (owner != null && m.isAssist(owner)) || m.isAssist(idSpec)) {
                    return 0;
                }
                return (int) Math.floor(sumSpawn(m, idSpec));
            }
            case "EquipmentDeployStage": {
                // 单局至少召唤 N 回: [timesNeed, deployNeed, tokenIds, ownerCharId]
                int deployNeed = params.size() > 1 ? parseNum(params.getString(1)) : 1;
                String idSpec = params.size() > 2 ? params.getString(2) : null;
                String owner = params.size() > 3 ? params.getString(3) : null;
                if (!stageOk || idSpec == null || deployNeed <= 0) {
                    return 0;
                }
                if ((owner != null && m.isAssist(owner)) || m.isAssist(idSpec)) {
                    return 0;
                }
                return sumSpawn(m, idSpec) >= deployNeed ? 1 : 0;
            }
            case "EquipmentDeployCharAndKillCnt": {
                // [timesNeed, deployNeed, charId, charId, killNeed]
                int deployNeed = params.size() > 1 ? parseNum(params.getString(1)) : 1;
                String charId = params.size() > 2 ? params.getString(2) : null;
                int killNeed = params.size() > 4 ? parseNum(params.getString(4)) : 0;
                if (charId == null || m.isAssist(charId) || deployNeed <= 0) {
                    return 0;
                }
                return m.spawn.getOrDefault(charId, 0.0) >= deployNeed
                        && m.kills.getOrDefault(charId, 0.0) >= killNeed ? 1 : 0;
            }
            case "EquipmentDeployCharOrder": {
                // [timesNeed, orderIdx(1), charId]
                int orderIdx = params.size() > 1 ? parseNum(params.getString(1)) : 1;
                String charId = params.size() > 2 ? params.getString(2) : null;
                if (charId == null || m.isAssist(charId) || m.spawn.getOrDefault(charId, 0.0) < 1) {
                    return 0;
                }
                String deployed = m.deployedAtOrder(orderIdx);
                return charId.equals(deployed) ? 1 : 0;
            }
            case "EquipmentDeployOneNoEvac": {
                // [starNeed, stageId, charId, orderIdx(1)]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int orderIdx = params.size() > 3 ? parseNum(params.getString(3)) : 1;
                if (!stageOk || charId == null || m.isAssist(charId)) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                if (m.spawn.getOrDefault(charId, 0.0) < 1) {
                    return 0;
                }
                if (m.withdraw.getOrDefault(charId, 0.0) > 0 || m.charDead.getOrDefault(charId, 0.0) > 0) {
                    return 0;
                }
                String deployed = m.deployedAtOrder(orderIdx);
                return charId.equals(deployed) ? 1 : 0;
            }
            case "EquipmentStageDeployCntAndSpec": {
                // [starNeed, stageId, charId, maxOtherDeployed]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int maxOther = params.size() > 3 ? parseNum(params.getString(3)) : -1;
                if (!stageOk || charId == null || m.isAssist(charId) || maxOther < 0) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                if (m.spawn.getOrDefault(charId, 0.0) < 1) {
                    return 0;
                }
                int otherDeployed = 0;
                for (Map.Entry<String, Double> e : m.spawn.entrySet()) {
                    String cid = e.getKey();
                    if (cid == null || cid.startsWith("token_") || cid.equals(charId)) {
                        continue;
                    }
                    if (e.getValue() != null && e.getValue() >= 1.0) {
                        otherDeployed++;
                    }
                }
                return otherDeployed <= maxOther ? 1 : 0;
            }
            case "EquipmentSkillCastStage": {
                // [starNeed, stageId, skillId(支持;), need, charId]
                int starNeed = parseNum(params.getString(0));
                String wantStage = params.size() > 1 ? params.getString(1) : null;
                String skillId = params.size() > 2 ? params.getString(2) : null;
                int need = params.size() > 3 ? parseNum(params.getString(3)) : 0;
                String charId = params.size() > 4 ? params.getString(4) : null;
                if (charId == null || !charId.startsWith("char_") || m.isAssist(charId) || need <= 0) {
                    return 0;
                }
                if (wantStage != null && !wantStage.equals(battleStage)) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                return sumSkillCasts(m, charId, skillId) >= need ? 1 : 0;
            }
            case "EquipmentSkillCast": {
                // 累计释放技能型: [charId, skillId(支持;), totalNeed, charId]
                String charId = params.getString(0);
                String skillId = params.size() > 1 ? params.getString(1) : null;
                if (charId == null || m.isAssist(charId)) {
                    return 0;
                }
                return (int) Math.floor(sumSkillCasts(m, charId, skillId));
            }
            case "EquipmentSkillCastBattle": {
                // 多局单场释放型: [timesNeed, skillId(支持;), perBattleNeed, charId]
                String skillId = params.size() > 1 ? params.getString(1) : null;
                int perNeed = params.size() > 2 ? parseNum(params.getString(2)) : 1;
                String charId = params.size() > 3 ? params.getString(3) : null;
                if (charId == null || m.isAssist(charId) || perNeed <= 0) {
                    return 0;
                }
                return sumSkillCasts(m, charId, skillId) >= perNeed ? 1 : 0;
            }
            case "EquipmentEventTotal": {
                // 累计事件型: [charId, condKey, totalNeed]
                String charId = params.getString(0);
                if (charId != null && m.isAssist(charId)) {
                    return 0;
                }
                return (int) Math.floor(condValue(m, condKey));
            }
            case "EquipmentEventBattleMore": {
                // [timesNeed, charId, condKey, perBattleNeed]
                String charId = params.size() > 1 ? params.getString(1) : null;
                int need = params.size() > 3 ? parseNum(params.getString(3)) : 0;
                if (charId != null && m.isAssist(charId)) {
                    return 0;
                }
                if (need <= 0) {
                    return 0;
                }
                return condValue(m, condKey) >= need ? 1 : 0;
            }
            case "EquipmentEventStageMore": {
                // [starNeed, stageId, charId, condKey, need]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int need = params.size() > 4 ? parseNum(params.getString(4)) : 0;
                if (!stageOk || need <= 0 || (charId != null && m.isAssist(charId))) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                return condValue(m, condKey) >= need ? 1 : 0;
            }
            case "EquipmentEventStageKill": {
                // [starNeed, stageId, charId, killsNeed, condKey, condNeed]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int killsNeed = params.size() > 3 ? parseNum(params.getString(3)) : 0;
                int condNeed = params.size() > 5 ? parseNum(params.getString(5)) : 0;
                if (!stageOk || charId == null || m.isAssist(charId)) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                boolean killOk = killsNeed <= 0 || m.kills.getOrDefault(charId, 0.0) >= killsNeed;
                boolean condOk = condNeed <= 0 || condValue(m, condKey) >= condNeed;
                return killOk && condOk ? 1 : 0;
            }
            case "EquipmentElementBurst": {
                // 累计元素爆发型: ['char_id', totalNeed, elemType]
                String charId = params.getString(0);
                int elemType = params.size() > 2 ? parseNum(params.getString(2)) : 0;
                if (charId == null || !charId.startsWith("char_") || m.isAssist(charId)) {
                    return 0;
                }
                double[] slots = m.elementSlot.get(charId);
                double got = 0;
                if (elemType >= 1 && elemType <= 5 && slots != null) {
                    got = slots[elemType - 1];
                } else if (elemType < 1) {
                    got = m.element.getOrDefault(charId, 0.0);
                }
                if (got <= 0) {
                    got = m.epBreak.getOrDefault(charId, 0.0);
                }
                return (int) Math.floor(got);
            }
            case "EquipmentElementBurstStage": {
                // [starNeed, stageId, charId, burstNeed, elemType]
                int starNeed = parseNum(params.getString(0));
                String charId = params.size() > 2 ? params.getString(2) : null;
                int burstNeed = params.size() > 3 ? parseNum(params.getString(3)) : 1;
                int elemType = params.size() > 4 ? parseNum(params.getString(4)) : 0;
                if (!stageOk || charId == null || m.isAssist(charId) || burstNeed <= 0) {
                    return 0;
                }
                if (starNeed > 0 && m.completeState < starNeed) {
                    return 0;
                }
                if (m.spawn.getOrDefault(charId, 0.0) < 1) {
                    return 0;
                }
                double[] slots = m.elementSlot.get(charId);
                double got = 0;
                if (elemType >= 1 && elemType <= 5 && slots != null) {
                    got = slots[elemType - 1];
                } else if (elemType < 1) {
                    got = m.element.getOrDefault(charId, 0.0);
                }
                if (got <= 0) {
                    got = m.epBreak.getOrDefault(charId, 0.0);
                }
                return got >= burstNeed ? 1 : 0;
            }
            case "EquipmentSquadProStage":
            case "EquipmentSquadStarStage": {
                // 多局编队限制型: [timesNeed, charId, "999,WARRIOR" | "999,3"]
                String targetCharId = params.size() > 1 ? params.getString(1) : null;
                String spec = params.size() > 2 ? params.getString(2) : null;
                if (targetCharId == null || targetCharId.isEmpty() || m.isAssist(targetCharId)) {
                    return 0;
                }
                if (!m.squadCharIds.contains(targetCharId) || m.spawn.getOrDefault(targetCharId, 0.0) < 1) {
                    return 0;
                }
                SquadMode mode = "EquipmentSquadStarStage".equals(template) ? SquadMode.STAR : SquadMode.PRO;
                return squadLimitOk(m, targetCharId, spec, mode) ? 1 : 0;
            }
            case "EquipmentSquadNoAnyDead":
            case "EquipmentSquadNum":
            case "EquipmentSquadPro":
            case "EquipmentSquadProEx":
            case "EquipmentSquadPos":
            case "EquipmentSquadStar": {
                // 公共前置：3 星（param[0]）+ 指定关卡（param[1]）+ 编入非助战干员并上场（param[2]）
                if (!stageOk) {
                    return 0;
                }
                int needStar = parseNum(params.getString(0));
                if (needStar > 0 && m.completeState < needStar) {
                    return 0;
                }
                String targetCharId = params.size() > 2 ? params.getString(2) : null;
                if (targetCharId == null || targetCharId.isEmpty() || m.isAssist(targetCharId)) {
                    return 0;
                }
                if (!m.squadCharIds.contains(targetCharId) || m.spawn.getOrDefault(targetCharId, 0.0) < 1) {
                    return 0;
                }
                String spec = params.size() > 3 ? params.getString(3) : null;
                switch (template) {
                    case "EquipmentSquadNoAnyDead":
                        return m.deaths == 0 ? 1 : 0;
                    case "EquipmentSquadNum": {
                        int limit = parseNum(spec);
                        if (spec == null || spec.trim().isEmpty()) {
                            return 0;
                        }
                        int others = Math.max(0, m.squadCharIds.size() - 1);
                        return others <= limit ? 1 : 0;
                    }
                    case "EquipmentSquadPos":
                        return squadLimitOk(m, targetCharId, spec, SquadMode.POS) ? 1 : 0;
                    case "EquipmentSquadPro":
                        return squadLimitOk(m, targetCharId, spec, SquadMode.PRO) ? 1 : 0;
                    case "EquipmentSquadStar":
                        return squadLimitOk(m, targetCharId, spec, SquadMode.STAR) ? 1 : 0;
                    case "EquipmentSquadProEx":
                        return squadExcludeOk(m, targetCharId, spec) ? 1 : 0;
                    default:
                        return 0;
                }
            }
            default:
                return 0;
        }
    }

    /** 只关心条数的入口 */
    public static int record(JSONObject userData, JSONObject battleData) {
        return record(userData, battleData, null, null);
    }

    public static int record(JSONObject userData, JSONObject battleData, JSONObject changedOut) {
        return record(userData, battleData, changedOut, null);
    }

    /**
     * 推进模组任务，并把「变化的任务」写进 {@code changedOut.missions.<missionId> = {value, target}}，
     * 供 playerDataDelta.modified.equipment 下发（只发变化项）。
     */
    public static int record(JSONObject userData, JSONObject battleData, JSONObject changedOut, String assistCharId) {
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
        Metrics metrics = collect(userData, battleData, assistCharId);
        if (metrics.damage.isEmpty() && metrics.kills.isEmpty() && metrics.spawn.isEmpty()
                && metrics.skillCast.isEmpty() && metrics.fallDown == 0 && metrics.deathDetail.isEmpty()
                && metrics.outputDamage.isEmpty()
                && metrics.elementDmg.isEmpty() && metrics.elementDamage.isEmpty()) {
            return 0;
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
                int expectedTarget = targetOf(mdef);
                JSONObject record = tracked.getJSONObject(missionId);
                if (record == null) {
                    record = new JSONObject(true);
                    record.put("value", 0);
                    record.put("target", expectedTarget);
                    tracked.put(missionId, record);
                }
                int target = record.getIntValue("target");
                int value = record.getIntValue("value");
                // 自愈老存档中错置的 target（如 EquipmentSkillCast/EventTotal 被置 1，或单局关卡型被置 3）
                if (target != expectedTarget && expectedTarget > 0) {
                    target = expectedTarget;
                    record.put("target", target);
                    if (value > target) {
                        value = target;
                    }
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
