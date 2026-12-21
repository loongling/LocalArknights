package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 2026-12-20 特勤干员（Special Operator）支持（依据官服抓包 2612201656-1797756994）：
 *
 * <ul>
 *   <li>数据源 {@code data/excel/special_operator_table.json}：
 *       {@code operatorBasicData}（2 名：电弧 char_4195_radian→rogue_5、机械师 char_4230_mcnist→rogue_6）、
 *       {@code operatorDetailData}（specialOperatorExpMap 每级经验 / nodeUnlockData 节点 /
 *       skillNodeData / uniEquipNodeData）、{@code nodeUnlockMissionData}（节点解锁任务，已带 mcnist_/radian_ 前缀）、
 *       {@code nodeUnlockMissionGroup}；</li>
 *   <li>存档结构：{@code troop.chars.<instId>}（特勤干员作为 troop 干员，instId = 现有最大 +1，官服首次 79）、
 *       {@code troop.spOperator[charId][nodeType][nodeId] = {id,state,type}}、
 *       {@code mission.missions.SPECIAL_OPERATOR.<任务>}（节点任务，state=2/3）、
 *       {@code mission.missions.SPECIAL_OPERATOR_WEEKLY.<soWeekTask_*>}、
 *       {@code mission.pinnedSpecialOperator}、{@code mission.missionGroups.<charId|soWeekTask_g_N>}；</li>
 *   <li>官服流程：RL 战令奖励 CHAR 发机械师（instId 79）→ 初始化 spOperator/任务/每周任务；
 *       RL 结算按探索得分×27 转特勤经验（char exp/level，expMap 每级消耗）并推进 SPECIAL_OPERATOR 节点任务；
 *       节点任务达成后 {@code /troop/SpecialOperatorUnlockNode} 解锁节点（任务 state=3、spOperator 节点 state=1、
 *       EVOLVE 节点提升 char.evolvePhase/技能解锁/自动节点、返回 spOperator+char+mission delta）；
 *       {@code /troop/pinSpecialOperator} 写 mission.pinnedSpecialOperator。</li>
 * </ul>
 */
public final class SpecialOperatorHelper {
    private static volatile JSONObject SO_TABLE;
    private static volatile JSONObject MISSION_TABLE;
    private static final int SO_EXP_PER_SCORE = 27;   // 官服抓包：score=138 → 特勤总经验 3726（=3472+254）

    private SpecialOperatorHelper() {
    }

    private static JSONObject loadJson(String rel) {
        try {
            String path = System.getProperty("user.dir") + "/" + rel;
            return JSONObject.parseObject(new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[specialOperator] 读取 {} 失败: {}", rel, e.toString());
            return null;
        }
    }

    public static JSONObject table() {
        if (SO_TABLE == null) {
            synchronized (SpecialOperatorHelper.class) {
                if (SO_TABLE == null) {
                    JSONObject t = loadJson("data/excel/special_operator_table.json");
                    SO_TABLE = t == null ? new JSONObject(true) : t;
                }
            }
        }
        return SO_TABLE;
    }

    public static JSONObject missionTable() {
        if (MISSION_TABLE == null) {
            synchronized (SpecialOperatorHelper.class) {
                if (MISSION_TABLE == null) {
                    JSONObject t = loadJson("data/excel/mission_table.json");
                    MISSION_TABLE = t == null ? new JSONObject(true) : t;
                }
            }
        }
        return MISSION_TABLE;
    }

    private static JSONObject obj(JSONObject o, String k) {
        if (o == null) {
            return null;
        }
        JSONObject v = o.getJSONObject(k);
        return v == null ? null : v;
    }

    private static JSONObject ensure(JSONObject parent, String key) {
        JSONObject v = parent.getJSONObject(key);
        if (v == null) {
            v = new JSONObject(true);
            parent.put(key, v);
        }
        return v;
    }

    public static JSONObject basic() {
        return obj(table(), "operatorBasicData");
    }

    public static JSONObject details() {
        return obj(table(), "operatorDetailData");
    }

    public static JSONObject missionDefs() {
        return obj(table(), "nodeUnlockMissionData");
    }

    public static JSONObject missionGroupsDef() {
        return obj(table(), "nodeUnlockMissionGroup");
    }

    public static boolean isSpecial(String charId) {
        return charId != null && basic() != null && basic().containsKey(charId);
    }

    public static String charForTheme(String theme) {
        JSONObject b = basic();
        if (b == null || theme == null) {
            return null;
        }
        for (String charId : b.keySet()) {
            JSONObject o = b.getJSONObject(charId);
            if (o != null && theme.equals(o.getString("targetId"))) {
                return charId;
            }
        }
        return null;
    }

    public static String themeForChar(String charId) {
        JSONObject o = basic() == null || charId == null ? null : basic().getJSONObject(charId);
        return o == null ? null : o.getString("targetId");
    }

    public static JSONObject detailOf(String charId) {
        JSONObject d = details();
        return d == null || charId == null ? null : d.getJSONObject(charId);
    }

    public static JSONObject nodeUnlockData(String charId) {
        JSONObject d = detailOf(charId);
        return d == null ? null : d.getJSONObject("nodeUnlockData");
    }

    /** 每周特勤任务组：rogue_5 → soWeekTask_g_1（电弧）；rogue_6 → soWeekTask_g_2（机械师）。 */
    public static String weekGroupForTheme(String theme) {
        if ("rogue_5".equals(theme)) {
            return "soWeekTask_g_1";
        }
        if ("rogue_6".equals(theme)) {
            return "soWeekTask_g_2";
        }
        return null;
    }

    public static String themeForWeekGroup(String group) {
        if ("soWeekTask_g_1".equals(group)) {
            return "rogue_5";
        }
        if ("soWeekTask_g_2".equals(group)) {
            return "rogue_6";
        }
        return null;
    }

    // ── 通用小工具 ────────────────────────────────────────────────────────

    public static String instIdOfChar(JSONObject user, String charId) {
        JSONObject chars = troopChars(user);
        if (chars == null || charId == null) {
            return null;
        }
        for (String k : chars.keySet()) {
            JSONObject c = chars.getJSONObject(k);
            if (c != null && charId.equals(c.getString("charId"))) {
                return k;
            }
        }
        return null;
    }

    public static JSONObject charObj(JSONObject user, String charId) {
        String inst = instIdOfChar(user, charId);
        return inst == null ? null : troopChars(user).getJSONObject(inst);
    }

    public static String charIdForInst(JSONObject user, String instId) {
        if (instId == null || instId.isEmpty()) {
            return null;
        }
        JSONObject chars = troopChars(user);
        if (chars == null) {
            return null;
        }
        JSONObject c = chars.getJSONObject(instId);
        if (c != null) {
            String cid = c.getString("charId");
            if (isSpecial(cid)) {
                return cid;
            }
        }
        if (isSpecial(instId)) {
            return instId;
        }
        // 兜底：按 charId 找已拥有实例（客户端可能传 charId）
        for (String k : chars.keySet()) {
            JSONObject ch = chars.getJSONObject(k);
            if (ch != null && instId.equals(ch.getString("charId")) && isSpecial(instId)) {
                return instId;
            }
        }
        return null;
    }

    private static JSONObject troopChars(JSONObject user) {
        JSONObject troop = user == null ? null : user.getJSONObject("troop");
        return troop == null ? null : troop.getJSONObject("chars");
    }

    private static JSONObject missionRoot(JSONObject user) {
        JSONObject mission = user.getJSONObject("mission");
        if (mission == null) {
            mission = new JSONObject(true);
            user.put("mission", mission);
        }
        return mission;
    }

    private static JSONObject missionBucket(JSONObject user, String type, boolean create) {
        JSONObject mission = missionRoot(user);
        JSONObject missions = mission.getJSONObject("missions");
        if (missions == null) {
            if (!create) {
                return null;
            }
            missions = new JSONObject(true);
            mission.put("missions", missions);
        }
        JSONObject b = missions.getJSONObject(type);
        if (b == null && create) {
            b = new JSONObject(true);
            missions.put(type, b);
        }
        return b;
    }

    private static int phaseIndex(String phase) {
        if (phase == null) {
            return 0;
        }
        switch (phase) {
            case "PHASE_1":
                return 1;
            case "PHASE_2":
                return 2;
            default:
                return 0;
        }
    }

    private static List<Integer> nums(JSONArray arr) {
        List<Integer> out = new ArrayList<>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.size(); i++) {
            Object v = arr.get(i);
            if (v instanceof Number) {
                out.add(((Number) v).intValue());
            } else if (v != null) {
                try {
                    out.add(Integer.parseInt(String.valueOf(v).trim()));
                } catch (Exception ignore) {
                }
            }
        }
        return out;
    }

    private static int lastNum(JSONArray arr) {
        List<Integer> n = nums(arr);
        return n.isEmpty() ? 0 : n.get(n.size() - 1);
    }

    /** 节点任务目标值（按官服 SPECIAL_OPERATOR 任务进度 target 反推）。 */
    public static int taskTarget(String taskId) {
        JSONObject defs = missionDefs();
        JSONObject def = defs == null || taskId == null ? null : defs.getJSONObject(taskId);
        if (def == null) {
            return 1;
        }
        String tpl = def.getString("template");
        JSONArray p = def.getJSONArray("param");
        if (tpl == null) {
            return Math.max(1, lastNum(p));
        }
        switch (tpl) {
            case "Rlv2PassZoneSpec":
            case "Rlv2EndingWithBandChar":
            case "Rlv2EliteBattleWithChar":
            case "Rlv2EndingModeGrade":
                return 1;
            case "Rlv2EndingWithCandleChar":
                return Math.max(1, lastNum(p));
            case "Rlv2GainItem":
                if (p != null && p.size() > 1 && p.get(1) instanceof Number) {
                    return Math.max(1, p.getIntValue(1));
                }
                return Math.max(1, lastNum(p));
            default:
                return Math.max(1, lastNum(p));
        }
    }

    // ── 特勤干员创建 / 初始化 ─────────────────────────────────────────────

    public static int allocInstId(JSONObject user) {
        JSONObject chars = troopChars(user);
        int max = 0;
        if (chars != null) {
            for (String k : chars.keySet()) {
                try {
                    max = Math.max(max, Integer.parseInt(k));
                } catch (Exception ignore) {
                }
            }
        }
        return max + 1;
    }

    private static String shortName(String charId) {
        int i = charId == null ? -1 : charId.lastIndexOf('_');
        return i >= 0 ? charId.substring(i + 1) : String.valueOf(charId);
    }

    public static JSONObject createSpecialChar(String charId, int instId) {
        JSONObject c = new JSONObject(true);
        String shortId = shortName(charId);
        JSONObject detail = detailOf(charId);
        c.put("instId", instId);
        c.put("charId", charId);
        c.put("favorPoint", 0);
        c.put("potentialRank", 0);
        c.put("mainSkillLvl", 1);
        c.put("skin", charId + "#1");
        c.put("level", 1);
        c.put("exp", 0);
        c.put("evolvePhase", 0);
        c.put("defaultSkillIndex", 0);
        c.put("gainTime", ArknightsApplication.getTimestamp());

        JSONArray skills = new JSONArray();
        List<String> skillKeys = new ArrayList<>();
        JSONObject skillNode = detail == null ? null : detail.getJSONObject("skillNodeData");
        if (skillNode != null) {
            for (String k : skillNode.keySet()) {
                JSONObject n = skillNode.getJSONObject(k);
                String sk = n == null ? null : n.getString("skillKey");
                if (sk != null && !skillKeys.contains(sk)) {
                    skillKeys.add(sk);
                }
            }
        }
        if (skillKeys.isEmpty()) {
            skillKeys.add("skchr_" + shortId + "_1");
            skillKeys.add("skchr_" + shortId + "_2");
            skillKeys.add("skchr_" + shortId + "_3");
        }
        java.util.Collections.sort(skillKeys);
        for (int i = 0; i < skillKeys.size(); i++) {
            JSONObject s = new JSONObject(true);
            s.put("skillId", skillKeys.get(i));
            s.put("unlock", i == 0 ? 1 : 0);
            s.put("state", 0);
            s.put("specializeLevel", 0);
            s.put("completeUpgradeTime", -1);
            skills.add(s);
        }
        c.put("skills", skills);
        c.put("voiceLan", "CN_MANDARIN");
        c.put("currentEquip", null);

        JSONObject equip = new JSONObject(true);
        List<String> equipIds = new ArrayList<>();
        JSONObject equipNode = detail == null ? null : detail.getJSONObject("uniEquipNodeData");
        if (equipNode != null) {
            for (String k : equipNode.keySet()) {
                JSONObject n = equipNode.getJSONObject(k);
                String eq = n == null ? null : n.getString("uniEquipId");
                if (eq != null && !equipIds.contains(eq)) {
                    equipIds.add(eq);
                }
            }
        }
        if (equipIds.isEmpty()) {
            equipIds.add("uniequip_001_" + shortId);
            equipIds.add("uniequip_002_" + shortId);
        }
        java.util.Collections.sort(equipIds);
        for (int i = 0; i < equipIds.size(); i++) {
            JSONObject e = new JSONObject(true);
            e.put("hide", 1);
            e.put("locked", i == 0 ? 0 : 1);
            e.put("level", 1);
            equip.put(equipIds.get(i), e);
        }
        c.put("equip", equip);
        return c;
    }

    private static JSONObject createBuildingChar(String charId, long ts) {
        JSONObject b = new JSONObject(true);
        b.put("charId", charId);
        b.put("lastApAddTime", ts);
        b.put("ap", 8640000);
        b.put("roomSlotId", "");
        b.put("index", -1);
        b.put("changeScale", 0);
        JSONObject bubble = new JSONObject(true);
        for (String k : new String[]{"normal", "assist", "private"}) {
            JSONObject x = new JSONObject(true);
            x.put("add", -1);
            x.put("ts", 0);
            bubble.put(k, x);
        }
        b.put("bubble", bubble);
        b.put("workTime", 0);
        b.put("privateRooms", new JSONArray());
        return b;
    }

    private static JSONObject nodeMap(JSONObject user, String charId) {
        JSONObject troop = ensure(user, "troop");
        JSONObject sp = ensure(troop, "spOperator");
        return ensure(sp, charId);
    }

    private static JSONObject findNode(JSONObject charMap, String nodeId) {
        if (charMap == null || nodeId == null) {
            return null;
        }
        for (String type : charMap.keySet()) {
            JSONObject typeMap = charMap.getJSONObject(type);
            if (typeMap != null) {
                JSONObject n = typeMap.getJSONObject(nodeId);
                if (n != null) {
                    return n;
                }
            }
        }
        return null;
    }

    private static int nodeState(JSONObject charMap, String nodeId) {
        JSONObject n = findNode(charMap, nodeId);
        return n == null ? 0 : n.getIntValue("state");
    }

    private static boolean autoCond(JSONObject node, JSONObject charObj) {
        if (node == null || charObj == null) {
            return false;
        }
        int phase = charObj.getIntValue("evolvePhase");
        int level = charObj.getIntValue("level");
        if (phaseIndex(node.getString("unlockEvolvePhase")) > phase) {
            return false;
        }
        int needLevel = node.getIntValue("unlockLevel");
        if (needLevel > 0 && level < needLevel) {
            return false;
        }
        return true;
    }

    private static void recomputeNodes(JSONObject user, String charId, JSONObject charObj) {
        JSONObject nodes = nodeUnlockData(charId);
        if (nodes == null) {
            return;
        }
        JSONObject charMap = nodeMap(user, charId);
        JSONObject tasks = missionBucket(user, "SPECIAL_OPERATOR", false);
        // 两轮：先按 tasks/自动条件置 1，再处理 frontNodeId 依赖
        for (int round = 0; round < 3; round++) {
            for (String nodeId : nodes.keySet()) {
                JSONObject def = nodes.getJSONObject(nodeId);
                if (def == null) {
                    continue;
                }
                String type = def.getString("nodeType");
                if (type == null) {
                    type = "UNKNOWN";
                }
                JSONObject typeMap = ensure(charMap, type);
                JSONObject node = typeMap.getJSONObject(nodeId);
                if (node == null) {
                    node = new JSONObject(true);
                    node.put("id", nodeId);
                    node.put("state", 0);
                    node.put("type", type);
                    typeMap.put(nodeId, node);
                }
                if (node.getIntValue("state") == 1) {
                    continue;
                }
                String taskId = def.getString("unlockTaskId");
                boolean on = false;
                if (taskId != null && tasks != null) {
                    JSONObject t = tasks.getJSONObject(taskId);
                    if (t != null && t.getIntValue("state") == 3) {
                        on = true;
                    }
                }
                if (!on && def.getBooleanValue("ifAutoUnlock") && autoCond(def, charObj)) {
                    String front = def.getString("frontNodeId");
                    on = front == null || front.isEmpty() || nodeState(charMap, front) == 1;
                }
                if (on) {
                    node.put("state", 1);
                }
            }
        }
    }

    /** 按已确认的 UNIEQUIP 节点同步 char.equip 的 locked/level（uniequip_001 初始即 locked=0，其余需节点）。 */
    private static void syncEquipState(JSONObject user, String charId, JSONObject charObj) {
        if (charObj == null) {
            return;
        }
        JSONObject equip = charObj.getJSONObject("equip");
        JSONObject detail = detailOf(charId);
        JSONObject equipNodes = detail == null ? null : detail.getJSONObject("uniEquipNodeData");
        if (equip == null || equipNodes == null) {
            return;
        }
        JSONObject charMap = nodeMap(user, charId);
        java.util.Map<String, Integer> maxLevel = new java.util.HashMap<>();
        java.util.Map<String, Boolean> confirmed = new java.util.HashMap<>();
        for (String nodeId : equipNodes.keySet()) {
            JSONObject n = equipNodes.getJSONObject(nodeId);
            if (n == null) {
                continue;
            }
            String eq = n.getString("uniEquipId");
            if (eq == null) {
                continue;
            }
            int lv = Math.max(1, n.getIntValue("equipLevel"));
            if (nodeState(charMap, nodeId) == 1) {
                confirmed.put(eq, true);
                maxLevel.put(eq, Math.max(maxLevel.getOrDefault(eq, 1), lv));
            }
        }
        int idx = 0;
        for (String eq : equip.keySet()) {
            JSONObject slot = equip.getJSONObject(eq);
            if (slot == null) {
                idx++;
                continue;
            }
            boolean on = confirmed.getOrDefault(eq, false);
            slot.put("hide", 1);
            slot.put("locked", (idx == 0 || on) ? 0 : 1);
            slot.put("level", on ? maxLevel.getOrDefault(eq, 1) : 1);
            idx++;
        }
    }

    /** 初始化/补齐特勤干员的 spOperator、SPECIAL_OPERATOR / SPECIAL_OPERATOR_WEEKLY 任务、missionGroups、pinned。 */
    public static void ensureState(JSONObject user, String charId) {
        if (!isSpecial(charId)) {
            return;
        }
        JSONObject charObj = charObj(user, charId);
        if (charObj == null) {
            return;
        }
        JSONObject nodes = nodeUnlockData(charId);
        JSONObject charMap = nodeMap(user, charId);
        if (nodes != null) {
            for (String nodeId : nodes.keySet()) {
                JSONObject def = nodes.getJSONObject(nodeId);
                if (def == null) {
                    continue;
                }
                String type = def.getString("nodeType");
                if (type == null) {
                    type = "UNKNOWN";
                }
                JSONObject typeMap = ensure(charMap, type);
                if (!typeMap.containsKey(nodeId)) {
                    JSONObject node = new JSONObject(true);
                    node.put("id", nodeId);
                    node.put("state", 0);
                    node.put("type", type);
                    typeMap.put(nodeId, node);
                }
            }
        }
        recomputeNodes(user, charId, charObj);
        syncEquipState(user, charId, charObj);

        JSONObject mission = missionRoot(user);
        JSONObject missions = ensure(mission, "missions");
        JSONObject groups = ensure(mission, "missionGroups");
        JSONObject soBucket = ensure(missions, "SPECIAL_OPERATOR");
        JSONObject mg = missionGroupsDef() == null ? null : missionGroupsDef().getJSONObject(charId);
        JSONArray taskIds = mg == null ? null : mg.getJSONArray("missionIds");
        if (taskIds != null) {
            for (int i = 0; i < taskIds.size(); i++) {
                String tid = taskIds.getString(i);
                if (tid == null || tid.isEmpty() || soBucket.containsKey(tid)) {
                    continue;
                }
                JSONObject t = new JSONObject(true);
                t.put("state", 2);
                JSONArray ps = new JSONArray();
                JSONObject p = new JSONObject(true);
                p.put("target", taskTarget(tid));
                p.put("value", 0);
                ps.add(p);
                t.put("progress", ps);
                soBucket.put(tid, t);
            }
        }
        if (!groups.containsKey(charId)) {
            groups.put(charId, 0);
        }

        String theme = themeForChar(charId);
        String weekGroup = weekGroupForTheme(theme);
        if (weekGroup != null) {
            JSONObject wt = ensure(missions, "SPECIAL_OPERATOR_WEEKLY");
            JSONObject wg = missionTable().getJSONObject("soCharMissionGroupInfo") == null ? null
                    : missionTable().getJSONObject("soCharMissionGroupInfo").getJSONObject(weekGroup);
            JSONArray wids = wg == null ? null : wg.getJSONArray("missionIds");
            JSONObject mdefs = missionTable().getJSONObject("missions");
            if (wids != null) {
                for (int i = 0; i < wids.size(); i++) {
                    String wid = wids.getString(i);
                    if (wid == null || wid.isEmpty() || wt.containsKey(wid)) {
                        continue;
                    }
                    int target = 1;
                    JSONObject def = mdefs == null ? null : mdefs.getJSONObject(wid);
                    if (def != null) {
                        target = Math.max(1, lastNum(def.getJSONArray("param")));
                    }
                    JSONObject t = new JSONObject(true);
                    t.put("state", 2);
                    JSONArray ps = new JSONArray();
                    JSONObject p = new JSONObject(true);
                    p.put("target", target);
                    p.put("value", 0);
                    ps.add(p);
                    t.put("progress", ps);
                    wt.put(wid, t);
                }
            }
            if (!groups.containsKey(weekGroup)) {
                groups.put(weekGroup, 0);
            }
        }

        // 置顶：当前 pinned 不是“已拥有的特勤干员”时，指向本次获得的
        String pinned = mission.getString("pinnedSpecialOperator");
        if (pinned == null || !isSpecial(pinned) || instIdOfChar(user, pinned) == null) {
            mission.put("pinnedSpecialOperator", charId);
        }
        recomputeGroups(user, charId);
    }

    public static void recomputeGroups(JSONObject user, String charId) {
        if (!isSpecial(charId)) {
            return;
        }
        JSONObject mission = missionRoot(user);
        JSONObject groups = ensure(mission, "missionGroups");
        JSONObject missions = mission.getJSONObject("missions");
        JSONObject soBucket = missions == null ? null : missions.getJSONObject("SPECIAL_OPERATOR");
        JSONObject mg = missionGroupsDef() == null ? null : missionGroupsDef().getJSONObject(charId);
        JSONArray ids = mg == null ? null : mg.getJSONArray("missionIds");
        if (soBucket != null && ids != null) {
            boolean all = !ids.isEmpty();
            for (int i = 0; i < ids.size(); i++) {
                JSONObject t = soBucket.getJSONObject(ids.getString(i));
                if (t == null || t.getIntValue("state") != 3) {
                    all = false;
                    break;
                }
            }
            groups.put(charId, all ? 1 : 0);
        }
        String weekGroup = weekGroupForTheme(themeForChar(charId));
        if (weekGroup != null) {
            JSONObject wBucket = missions == null ? null : missions.getJSONObject("SPECIAL_OPERATOR_WEEKLY");
            JSONObject wg = missionTable().getJSONObject("soCharMissionGroupInfo") == null ? null
                    : missionTable().getJSONObject("soCharMissionGroupInfo").getJSONObject(weekGroup);
            JSONArray wids = wg == null ? null : wg.getJSONArray("missionIds");
            if (wBucket != null && wids != null) {
                boolean all = !wids.isEmpty();
                for (int i = 0; i < wids.size(); i++) {
                    JSONObject t = wBucket.getJSONObject(wids.getString(i));
                    if (t == null || t.getIntValue("state") != 3) {
                        all = false;
                        break;
                    }
                }
                groups.put(weekGroup, all ? 1 : 0);
            }
        }
    }

    // ── 获取：RL 战令 CHAR 奖励 ──────────────────────────────────────────

    /**
     * 发放特勤干员（官服 007-01 /rlv2/battlePass/getReward：机械师 instId=79）：
     * 写 troop.chars[instId] 完整实例、charGroup、building.chars、dexNav.character/teamV2、
     * spOperator 全节点（state=0/自动节点=1）、SPECIAL_OPERATOR 29 任务、SPECIAL_OPERATOR_WEEKLY 3 任务、
     * missionGroups、pinnedSpecialOperator、status.hggShard+1；items 回 {type:CHAR,...,charGet{...}}。
     */
    public static JSONObject grantSpecialOperator(JSONObject user, String charId, JSONArray itemsOut) {
        if (!isSpecial(charId)) {
            return null;
        }
        JSONObject troop = ensure(user, "troop");
        JSONObject chars = ensure(troop, "chars");
        JSONObject item = new JSONObject(true);
        item.put("type", "CHAR");
        item.put("id", charId);
        item.put("count", 1);
        JSONObject charGet = new JSONObject(true);
        charGet.put("charId", charId);

        String existing = instIdOfChar(user, charId);
        if (existing != null) {
            // 重复获得特勤干员：按已有干员重复发信物/HGG 处理（bp_level_1 实际只领一次）
            charGet.put("isNew", 0);
            JSONArray itemGet = new JSONArray();
            JSONObject hgg = new JSONObject(true);
            hgg.put("type", "HGG_SHD");
            hgg.put("id", "4004");
            hgg.put("count", 5);
            itemGet.add(hgg);
            charGet.put("itemGet", itemGet);
            charGet.put("charInstId", Integer.parseInt(existing));
            JSONObject status = ensure(user, "status");
            status.put("hggShard", status.getIntValue("hggShard") + 5);
            item.put("charGet", charGet);
            if (itemsOut != null) {
                itemsOut.add(item);
            }
            return item;
        }

        long ts = ArknightsApplication.getTimestamp();
        int instId = allocInstId(user);
        JSONObject charObj = createSpecialChar(charId, instId);
        charObj.put("gainTime", ts);
        JSONObject charGroup = ensure(troop, "charGroup");
        JSONObject cg = new JSONObject(true);
        cg.put("favorPoint", 0);
        charGroup.put(charId, cg);
        chars.put(String.valueOf(instId), charObj);
        troop.put("curCharInstId", instId);

        JSONObject building = ensure(user, "building");
        JSONObject bChars = ensure(building, "chars");
        bChars.put(String.valueOf(instId), createBuildingChar(charId, ts));
        JSONObject bGroup = ensure(building, "charGroup");
        JSONObject bg = new JSONObject(true);
        bg.put("favorPoint", 0);
        bGroup.put(charId, bg);

        JSONObject dexNav = ensure(user, "dexNav");
        JSONObject dexChar = ensure(dexNav, "character");
        JSONObject de = new JSONObject(true);
        de.put("charInstId", instId);
        de.put("count", 1);
        de.put("classicCount", 0);
        dexChar.put(charId, de);
        JSONObject teamV2 = dexNav.getJSONObject("teamV2");
        if (teamV2 != null) {
            for (String team : new String[]{"rhodes", "elite"}) {
                JSONObject tm = teamV2.getJSONObject(team);
                if (tm != null) {
                    tm.put(String.valueOf(instId), 1);
                }
            }
        }

        JSONObject status = ensure(user, "status");
        status.put("hggShard", status.getIntValue("hggShard") + 1);

        ensureState(user, charId);

        JSONArray itemGet = new JSONArray();
        JSONObject hgg = new JSONObject(true);
        hgg.put("type", "HGG_SHD");
        hgg.put("id", "4004");
        hgg.put("count", 1);
        itemGet.add(hgg);
        charGet.put("isNew", 1);
        charGet.put("itemGet", itemGet);
        charGet.put("charInstId", instId);
        item.put("charGet", charGet);
        if (itemsOut != null) {
            itemsOut.add(item);
        }
        return item;
    }

    // ── 旧存档自愈：已领过 RL 战令 bp_level_1 但旧服务没发成特勤干员 ─────────

    /**
     * 旧版本 /rlv2/battlePass/getReward 领 bp_level_1 时，特勤干员不在 char_table，
     * 只会在 inventory 留下 char_4230_mcnist=1 之类的脏数据，troop.chars/spOperator/SPECIAL_OPERATOR 全缺。
     * 2026-12-20 上线后：对已领过该主题 bp_level_1 的存档补发特勤干员并初始化状态（幂等）；
     * 对已拥有但状态残缺的存档调用 ensureState 自愈。syncData 登录时调用。
     */
    public static int backfillClaimedBattlePass(JSONObject user) {
        if (user == null || basic() == null) {
            return 0;
        }
        int changed = 0;
        JSONObject inv = user.getJSONObject("inventory");
        for (String charId : basic().keySet()) {
            String theme = themeForChar(charId);
            if (theme == null) {
                continue;
            }
            String inst = instIdOfChar(user, charId);
            if (inst != null) {
                JSONObject spNode = user.getJSONObject("troop") == null ? null
                        : user.getJSONObject("troop").getJSONObject("spOperator");
                JSONObject ms = user.getJSONObject("mission") == null ? null
                        : user.getJSONObject("mission").getJSONObject("missions");
                boolean broken = spNode == null || spNode.getJSONObject(charId) == null
                        || ms == null || ms.getJSONObject("SPECIAL_OPERATOR") == null
                        || ms.getJSONObject("SPECIAL_OPERATOR").isEmpty();
                if (broken) {
                    ensureState(user, charId);
                    changed++;
                    ArknightsApplication.LOGGER.info("[specialOperator] backfill 自愈已有干员 {} 的 spOperator/任务状态", charId);
                }
                if (inv != null && inv.containsKey(charId)) {
                    inv.remove(charId);
                    changed++;
                }
                continue;
            }
            JSONObject rlv2 = user.getJSONObject("rlv2");
            JSONObject outer = rlv2 == null ? null : rlv2.getJSONObject("outer");
            JSONObject th = outer == null ? null : outer.getJSONObject(theme);
            JSONObject bp = th == null ? null : th.getJSONObject("bp");
            JSONObject reward = bp == null ? null : bp.getJSONObject("reward");
            if (reward == null || reward.getIntValue("bp_level_1") != 1) {
                continue;
            }
            // 旧版把 CHAR 误落到 inventory[charId]=1；清掉脏数据，按官服发成 troop 干员
            if (inv != null && inv.containsKey(charId)) {
                inv.remove(charId);
            }
            JSONArray items = new JSONArray();
            JSONObject echo = grantSpecialOperator(user, charId, items);
            if (echo != null) {
                changed++;
                ArknightsApplication.LOGGER.info("[specialOperator] backfill 已领 {} bp_level_1 但缺特勤干员 → 补发 {}",
                        theme, echo.toJSONString());
            }
        }
        return changed;
    }

    // ── /troop/SpecialOperatorUnlockNode ─────────────────────────────────

    /**
     * 官服 052-05：请求 {instId:"79", nodeId:"mcnist_n_evolve_1"} →
     * delta：mission.missions.SPECIAL_OPERATOR.{task:{state:3}} +
     *        troop.spOperator.{charId:整张节点表} + troop.chars.{instId:完整干员} + medal；
     * EVOLVE 节点会提升 evolvePhase、解锁对应技能/装备/自动节点（如 n_evolve_1 → 精英1 + skill2_1/talent1_1）。
     */
    public static JSONObject unlockNode(JSONObject user, String instId, String nodeId) {
        JSONObject out = new JSONObject(true);
        String charId = charIdForInst(user, instId);
        if (charId == null) {
            out.put("error", "未知的特勤干员 instId: " + instId);
            return out;
        }
        JSONObject nodes = nodeUnlockData(charId);
        JSONObject nodeDef = nodes == null ? null : nodes.getJSONObject(nodeId);
        if (nodeDef == null) {
            out.put("error", "未知的节点: " + nodeId);
            return out;
        }
        String instStr = instIdOfChar(user, charId);
        JSONObject charObj = instStr == null ? null : troopChars(user).getJSONObject(instStr);
        if (charObj == null) {
            out.put("error", "未拥有特勤干员: " + charId);
            return out;
        }
        ensureState(user, charId);
        JSONObject charMap = nodeMap(user, charId);
        if (nodeState(charMap, nodeId) == 1) {
            out.put("modified", new JSONObject(true));
            return out;
        }
        String nodeType = nodeDef.getString("nodeType");
        if (nodeType == null) {
            nodeType = "UNKNOWN";
        }
        // 前置节点
        String front = nodeDef.getString("frontNodeId");
        if (front != null && !front.isEmpty() && nodeState(charMap, front) != 1) {
            out.put("error", "前置节点未解锁: " + front);
            return out;
        }
        // 等级/精英阶段门槛
        int needPhase = phaseIndex(nodeDef.getString("unlockEvolvePhase"));
        int needLevel = nodeDef.getIntValue("unlockLevel");
        int curPhase = charObj.getIntValue("evolvePhase");
        int curLevel = charObj.getIntValue("level");
        boolean isEvolve = "EVOLVE".equals(nodeType);
        if (needPhase > curPhase || (isEvolve && needPhase != curPhase)) {
            out.put("error", "精英阶段不足（需要 " + needPhase + "，当前 " + curPhase + "）");
            return out;
        }
        if (needLevel > 0 && curLevel < needLevel) {
            out.put("error", "等级不足（需要 " + needLevel + "，当前 " + curLevel + "）");
            return out;
        }
        // 解锁任务：必须已达成（state=2 且 progress.value >= target）
        String taskId = nodeDef.getString("unlockTaskId");
        JSONObject task = null;
        if (taskId != null && !taskId.isEmpty()) {
            JSONObject bucket = missionBucket(user, "SPECIAL_OPERATOR", false);
            task = bucket == null ? null : bucket.getJSONObject(taskId);
            if (task == null) {
                out.put("error", "缺少解锁任务: " + taskId);
                return out;
            }
            int st = task.getIntValue("state");
            if (st != 2 && st != 3) {
                out.put("error", "任务未完成: " + taskId);
                return out;
            }
            if (st == 2) {
                JSONArray ps = task.getJSONArray("progress");
                JSONObject p = ps == null || ps.isEmpty() ? null : ps.getJSONObject(0);
                if (p == null || p.getIntValue("value") < p.getIntValue("target")) {
                    out.put("error", "任务未达成: " + taskId);
                    return out;
                }
            }
        }

        JSONObject modified = new JSONObject(true);
        JSONObject groupsBefore = JSONObject.parseObject(missionRoot(user).getJSONObject("missionGroups").toJSONString());
        // 官服 052-05：spOperator delta 只回「本次状态变化的节点」（evolve_1/skill2_1/talent1_1），客户端做深合并
        java.util.Map<String, Integer> nodeBefore = new java.util.LinkedHashMap<>();
        for (String t : charMap.keySet()) {
            JSONObject tm = charMap.getJSONObject(t);
            if (tm == null) {
                continue;
            }
            for (String nid : tm.keySet()) {
                JSONObject n = tm.getJSONObject(nid);
                nodeBefore.put(nid, n == null ? 0 : n.getIntValue("state"));
            }
        }

        // 1) 节点置 1
        JSONObject typeMap = ensure(charMap, nodeType);
        JSONObject node = typeMap.getJSONObject(nodeId);
        if (node == null) {
            node = new JSONObject(true);
            node.put("id", nodeId);
            node.put("type", nodeType);
            typeMap.put(nodeId, node);
        }
        node.put("state", 1);

        // 2) 任务 state=3（官服 delta 仅该任务 {state:3}）
        if (task != null) {
            task.put("state", 3);
            JSONObject mDelta = new JSONObject(true);
            JSONObject missionsD = new JSONObject(true);
            JSONObject soD = new JSONObject(true);
            JSONObject tD = new JSONObject(true);
            tD.put("state", 3);
            soD.put(taskId, tD);
            missionsD.put("SPECIAL_OPERATOR", soD);
            mDelta.put("missions", missionsD);
            modified.put("mission", mDelta);
        }

        // 3) EVOLVE：提升精英阶段、重置等级/经验（官服 052-05：char 79 level=1 exp=0 evolvePhase=1）、解锁技能/装备
        if (isEvolve) {
            int newPhase = needPhase + 1;
            charObj.put("evolvePhase", newPhase);
            charObj.put("level", 1);
            charObj.put("exp", 0);
            JSONArray skills = charObj.getJSONArray("skills");
            if (skills != null) {
                for (int i = 0; i < skills.size(); i++) {
                    JSONObject s = skills.getJSONObject(i);
                    if (s != null && i <= newPhase) {
                        s.put("unlock", 1);
                    }
                }
            }
            JSONObject equip = charObj.getJSONObject("equip");
            if (equip != null) {
                int idx = 0;
                for (String eq : equip.keySet()) {
                    JSONObject e = equip.getJSONObject(eq);
                    if (e != null) {
                        e.put("locked", (idx == 0 || newPhase >= idx + 1) ? 0 : 1);
                        e.put("hide", 1);
                        e.put("level", 1);
                    }
                    idx++;
                }
            }
        }
        // 统一重算一次：任务 state=3 的节点、自动节点（若本次解锁了其 frontNode）都置 1，不降级已解锁节点
        recomputeNodes(user, charId, charObj);
        syncEquipState(user, charId, charObj);

        recomputeGroups(user, charId);
        JSONObject groupsAfter = missionRoot(user).getJSONObject("missionGroups");
        if (groupsAfter != null && groupsBefore != null) {
            JSONObject gd = new JSONObject(true);
            for (String k : groupsAfter.keySet()) {
                if (groupsAfter.getIntValue(k) != groupsBefore.getIntValue(k)) {
                    gd.put(k, groupsAfter.getIntValue(k));
                }
            }
            if (!gd.isEmpty()) {
                JSONObject m = modified.getJSONObject("mission");
                if (m == null) {
                    m = new JSONObject(true);
                    modified.put("mission", m);
                }
                m.put("missionGroups", gd);
            }
        }

        // 4) troop delta：spOperator 仅变化节点（同官服 052-05）+ chars[instId] 完整干员
        JSONObject changedMap = new JSONObject(true);
        for (String t : charMap.keySet()) {
            JSONObject tm = charMap.getJSONObject(t);
            if (tm == null) {
                continue;
            }
            JSONObject td = new JSONObject(true);
            for (String nid : tm.keySet()) {
                JSONObject n = tm.getJSONObject(nid);
                int ns = n == null ? 0 : n.getIntValue("state");
                int bs = nodeBefore.getOrDefault(nid, -1);
                if (ns != bs) {
                    td.put(nid, JSONObject.parseObject(n.toJSONString()));
                }
            }
            if (!td.isEmpty()) {
                changedMap.put(t, td);
            }
        }
        if (changedMap.isEmpty()) {
            // 极端兜底：没有变化也回全表（正常不会走到）
            changedMap = JSONObject.parseObject(charMap.toJSONString());
        }
        JSONObject troopD = new JSONObject(true);
        JSONObject spD = new JSONObject(true);
        spD.put(charId, changedMap);
        troopD.put("spOperator", spD);
        JSONObject charsD = new JSONObject(true);
        charsD.put(instStr, JSONObject.parseObject(charObj.toJSONString()));
        troopD.put("chars", charsD);
        modified.put("troop", troopD);
        out.put("modified", modified);
        return out;
    }

    // ── /troop/pinSpecialOperator ────────────────────────────────────────

    public static JSONObject pinSpecialOperator(JSONObject user, String instId) {
        JSONObject out = new JSONObject(true);
        String charId = charIdForInst(user, instId);
        if (charId == null) {
            out.put("error", "未知的特勤干员 instId: " + instId);
            return out;
        }
        JSONObject mission = missionRoot(user);
        String before = mission.getString("pinnedSpecialOperator");
        if (charId.equals(before)) {
            out.put("modified", new JSONObject(true));
            return out;
        }
        mission.put("pinnedSpecialOperator", charId);
        JSONObject m = new JSONObject(true);
        m.put("pinnedSpecialOperator", charId);
        JSONObject modified = new JSONObject(true);
        modified.put("mission", m);
        out.put("modified", modified);
        return out;
    }

    // ── 特勤经验（expMap 每级消耗；50 级封顶 exp 归 0） ──────────────────

    public static int[] addExp(JSONObject user, String charId, int add) {
        JSONObject c = charObj(user, charId);
        if (c == null) {
            return new int[]{0, 0};
        }
        JSONObject detail = detailOf(charId);
        JSONArray maps = detail == null ? null : detail.getJSONArray("specialOperatorExpMap");
        int phase = Math.max(0, Math.min(2, c.getIntValue("evolvePhase")));
        JSONArray expMap = maps != null && phase < maps.size() ? maps.getJSONArray(phase) : null;
        int level = Math.max(1, c.getIntValue("level"));
        int exp = Math.max(0, c.getIntValue("exp")) + Math.max(0, add);
        if (expMap == null) {
            c.put("exp", exp);
            return new int[]{level, exp};
        }
        boolean capped = false;
        while (true) {
            int idx = level - 1;
            if (idx >= expMap.size() || expMap.getIntValue(idx) <= 0) {
                capped = true;      // 达到当前精英阶段等级上限
                break;
            }
            int need = expMap.getIntValue(idx);
            if (exp < need) {
                break;
            }
            exp -= need;
            level++;
        }
        if (capped) {
            exp = 0;
        }
        c.put("level", level);
        c.put("exp", exp);
        return new int[]{level, exp};
    }

    /**
     * 特勤周常 confirmMission 的 SO_CHAR_EXP 奖励：把 SO 经验加到对应主题的特勤干员（电弧/机械师）。
     * 返回 {charId, instId, exp, level}；未拥有对应特勤干员时返回 null（由调用方保留原物品）。
     */
    public static JSONObject applyMissionSOExp(JSONObject user, String missionId, int exp) {
        if (user == null || missionId == null || exp <= 0) {
            return null;
        }
        JSONObject mdefs = missionTable().getJSONObject("missions");
        JSONObject def = mdefs == null ? null : mdefs.getJSONObject(missionId);
        String group = def == null ? null : def.getString("missionGroup");
        String theme = themeForWeekGroup(group);
        if (theme == null) {
            return null;
        }
        String charId = charForTheme(theme);
        if (charId == null) {
            return null;
        }
        String instId = instIdOfChar(user, charId);
        if (instId == null) {
            return null;
        }
        int[] lv = addExp(user, charId, exp);
        // 从 inventory 扣掉被通用 grantRewards 错加进来的 SO_CHAR_EXP
        JSONObject inv = user.getJSONObject("inventory");
        if (inv != null && inv.containsKey("so_char_exp_1")) {
            int nv = inv.getIntValue("so_char_exp_1") - exp;
            if (nv > 0) {
                inv.put("so_char_exp_1", nv);
            } else {
                inv.remove("so_char_exp_1");
            }
        }
        recomputeGroups(user, charId);
        JSONObject out = new JSONObject(true);
        out.put("charId", charId);
        out.put("instId", instId);
        out.put("level", lv[0]);
        out.put("exp", lv[1]);
        return out;
    }

    // ── RL 结算：特勤经验 + 节点任务进度 ─────────────────────────────────

    /**
     * 官服 021-02 /rlv2/gameSettle：
     *  - 特勤经验 = 探索得分 × 27（score=138 → 总经验 3726 → level18/exp254）；
     *  - spOperatorInfo=[{expBefore,lvlBefore,expAfter,lvlAfter,instId}]；
     *  - 按本局 record 推进 SPECIAL_OPERATOR 节点任务（到达层数/节点类型/零件/招募等模板）。
     */
    public static JSONObject settleRlv2(JSONObject user, String theme, int score, JSONObject record) {
        return settleRlv2(user, theme, score, record, null, false, null, -1, null, null);
    }

    public static JSONObject settleRlv2(JSONObject user, String theme, int score, JSONObject record,
                                        JSONObject themeOuter, boolean success, String ending,
                                        int modeGrade, String runMode, String bandId) {
        if (user == null || theme == null) {
            return null;
        }
        String charId = charForTheme(theme);
        if (charId == null) {
            return null;
        }
        String instId = instIdOfChar(user, charId);
        if (instId == null) {
            return null;
        }
        ensureState(user, charId);
        JSONObject c = charObj(user, charId);
        int lvlBefore = c == null ? 1 : c.getIntValue("level");
        int expBefore = c == null ? 0 : c.getIntValue("exp");
        int gain = Math.max(0, score) * SO_EXP_PER_SCORE;
        int[] after = addExp(user, charId, gain);
        JSONObject info = new JSONObject(true);
        info.put("expBefore", expBefore);
        info.put("lvlBefore", lvlBefore);
        info.put("expAfter", after[1]);
        info.put("lvlAfter", after[0]);
        info.put("instId", Integer.parseInt(instId));
        JSONArray infos = new JSONArray();
        infos.add(info);

        JSONObject troopDelta = new JSONObject(true);
        JSONObject chD = new JSONObject(true);
        chD.put("exp", after[1]);
        chD.put("level", after[0]);
        troopDelta.put(instId, chD);

        // 节点任务进度
        JSONObject bucket = missionBucket(user, "SPECIAL_OPERATOR", false);
        JSONObject mg = missionGroupsDef() == null ? null : missionGroupsDef().getJSONObject(charId);
        JSONArray ids = mg == null ? null : mg.getJSONArray("missionIds");
        JSONObject missionDelta = new JSONObject(true);
        boolean missionChanged = false;
        if (bucket != null && ids != null) {
            for (int i = 0; i < ids.size(); i++) {
                String tid = ids.getString(i);
                JSONObject t = bucket.getJSONObject(tid);
                if (t == null || t.getIntValue("state") != 2) {
                    continue;
                }
                int target = taskTarget(tid);
                int eval = evalTask(tid, record, theme, score, themeOuter, success, ending, modeGrade, runMode, bandId);
                int val = Math.min(target, Math.max(0, eval));
                JSONArray ps = t.getJSONArray("progress");
                if (ps == null || ps.isEmpty()) {
                    continue;
                }
                JSONObject p = ps.getJSONObject(0);
                int old = p.getIntValue("value");
                int nv = Math.max(old, Math.min(target, val));
                if (nv != old || p.getIntValue("target") != target) {
                    p.put("target", target);
                    p.put("value", nv);
                    JSONObject tD = new JSONObject(true);
                    JSONArray pD = new JSONArray();
                    JSONObject pd = new JSONObject(true);
                    pd.put("target", target);
                    pd.put("value", nv);
                    pD.add(pd);
                    tD.put("progress", pD);
                    missionDelta.put(tid, tD);
                    missionChanged = true;
                }
            }
        }
        recomputeGroups(user, charId);
        JSONObject out = new JSONObject(true);
        out.put("spOperatorInfo", infos);
        out.put("troopDelta", troopDelta);
        out.put("missionDelta", missionDelta);
        out.put("missionChanged", missionChanged);
        return out;
    }

    private static int countNodeTypes(JSONObject record, String typesCsv) {
        JSONObject map = record == null ? null : record.getJSONObject("cntArrivedNodeType");
        if (map == null && record != null) {
            map = record.getJSONObject("cntNodeByType");
        }
        if (typesCsv == null || typesCsv.isEmpty()) {
            return 0;
        }
        int sum = 0;
        boolean battleFallbackUsed = false;
        String[] types = typesCsv.split(",");
        for (String t : types) {
            String tt = t.trim();
            if (tt.isEmpty()) {
                continue;
            }
            if (map != null && map.get(tt) instanceof Number) {
                sum += map.getIntValue(tt);
            } else if (record != null && tt.startsWith("BATTLE") && !battleFallbackUsed) {
                // 本地旧 record 可能只有 cntBattleNormal/Elite/Boss（无 cntArrivedNodeType 明细），只兜底一次
                sum += record.getIntValue("cntBattleNormal") + record.getIntValue("cntBattleElite")
                        + record.getIntValue("cntBattleBoss");
                battleFallbackUsed = true;
            }
        }
        return sum;
    }

    private static int mapSum(JSONObject m) {
        int s = 0;
        if (m != null) {
            for (String k : m.keySet()) {
                Object v = m.get(k);
                if (v instanceof Number) {
                    s += ((Number) v).intValue();
                }
            }
        }
        return s;
    }

    /** 按任务模板 + 本局 record 计算进度增量值（不做 target 截断；由调用方 min）。 */
    private static int evalTask(String taskId, JSONObject record, String theme, int score,
                                JSONObject themeOuter, boolean success, String ending,
                                int modeGrade, String runMode, String bandId) {
        JSONObject defs = missionDefs();
        JSONObject def = defs == null ? null : defs.getJSONObject(taskId);
        if (def == null || record == null) {
            return 0;
        }
        String tpl = def.getString("template");
        JSONArray p = def.getJSONArray("param");
        if (tpl == null) {
            return 0;
        }
        switch (tpl) {
            case "Rlv2PassZoneSpec": {
                // 到达第 N 层（param 末尾 zone_N；zone_2=到达3层、zone_4=到达5层）
                int zoneN = 0;
                if (p != null) {
                    for (int i = p.size() - 1; i >= 0; i--) {
                        String s = String.valueOf(p.get(i));
                        if (s.startsWith("zone_")) {
                            try {
                                zoneN = Integer.parseInt(s.substring(5));
                            } catch (Exception ignore) {
                            }
                            break;
                        }
                    }
                }
                return record.getIntValue("cntZone") >= zoneN + 1 ? 1 : 0;
            }
            case "Rlv2PassNodeSpec": {
                String types = p != null && p.size() >= 2 ? String.valueOf(p.get(p.size() - 2)) : "";
                return countNodeTypes(record, types);
            }
            case "Rlv2GainItem": {
                String itemType = p != null && p.size() >= 1 ? String.valueOf(p.get(p.size() - 1)) : "";
                if ("SCRAP".equalsIgnoreCase(itemType)) {
                    return mapSum(record.getJSONObject("scrapCounter"));
                }
                return 0;
            }
            case "Rlv2MoveCostAp": {
                for (String k : new String[]{"cntMoveCostAp", "moveCostAp", "cntMoveCost", "moveCost"}) {
                    if (record.containsKey(k)) {
                        return record.getIntValue(k);
                    }
                }
                return 0;
            }
            case "Rlv2RecruitSpecificChar":
            case "Rlv2UpgradeSpecificChar": {
                String charId = p != null && p.size() >= 3 ? p.getString(2) : null;
                JSONArray tc = record.getJSONArray("troopChars");
                int cnt = 0;
                if (tc != null && charId != null) {
                    for (int i = 0; i < tc.size(); i++) {
                        JSONObject one = tc.getJSONObject(i);
                        if (one != null && charId.equals(one.getString("charId"))) {
                            cnt++;
                        }
                    }
                }
                return cnt;
            }
            case "Rlv2MeetBandit": {
                if (record.containsKey("cntSettleBandit")) {
                    return record.getIntValue("cntSettleBandit");
                }
                if (record.containsKey("cntMeetBandit")) {
                    return record.getIntValue("cntMeetBandit");
                }
                return 0;
            }
            case "Rlv2ShopRecycle": {
                if (record.containsKey("cntShopRecycleProfit")) {
                    return mapSum(record.getJSONObject("cntShopRecycleProfit"));
                }
                if (record.containsKey("cntShopRecycleCount")) {
                    return mapSum(record.getJSONObject("cntShopRecycleCount"));
                }
                return 0;
            }
            case "Rlv2CandleTimes": {
                for (String k : new String[]{"cntCandleTimes", "cntCandleChar"}) {
                    if (record.containsKey(k)) {
                        return record.getIntValue(k);
                    }
                }
                return 0;
            }
            case "Rlv2SpZoneSteps": {
                for (String k : new String[]{"cntSpZoneSteps", "cntSpZoneStep"}) {
                    if (record.containsKey(k)) {
                        return record.getIntValue(k);
                    }
                }
                return 0;
            }
            case "Rlv2BandGradeCnt": {
                // 保密等级·N 及以上通关任意结局；累计使用 K 个分队（target=K）
                if (!success || themeOuter == null || p == null || p.size() < 3) {
                    return 0;
                }
                int grade = parseIntSafe(String.valueOf(p.get(2)), 0);
                if (modeGrade < grade) {
                    return 0;
                }
                return distinctBands(themeOuter);
            }
            case "Rlv2EndingBandGradeCnt": {
                // 保密等级·N 及以上，累计用 K 个分队达成指定结局
                if (!success || themeOuter == null || p == null || p.size() < 5) {
                    return 0;
                }
                int grade = parseIntSafe(String.valueOf(p.get(2)), 0);
                String endingId = String.valueOf(p.get(4));
                if (modeGrade < grade || ending == null || !ending.equals(endingId)) {
                    return 0;
                }
                return bandsWithEnding(themeOuter, endingId);
            }
            case "Rlv2EndingWithBandChar": {
                // 使用指定分队招募指定特勤干员并达成任意结局
                if (!success || ending == null || ending.isEmpty() || p == null || p.size() < 6) {
                    return 0;
                }
                String bandsCsv = String.valueOf(p.get(4));
                String charId = String.valueOf(p.get(5));
                boolean bandOk = false;
                if (bandId != null && !bandId.isEmpty()) {
                    for (String b : bandsCsv.split(",")) {
                        if (bandId.equals(b.trim())) {
                            bandOk = true;
                            break;
                        }
                    }
                }
                return bandOk && hasChar(record, charId) ? 1 : 0;
            }
            case "Rlv2EndingWithCharPassSpBattle": {
                // 招募 charId，通过至少 N 次“祸乱”战斗节点并达成指定结局
                if (!success || ending == null || p == null || p.size() < 7) {
                    return 0;
                }
                String charId = String.valueOf(p.get(4));
                int need = parseIntSafe(String.valueOf(p.get(5)), 0);
                String endingId = String.valueOf(p.get(6));
                if (!ending.equals(endingId) || !hasChar(record, charId)) {
                    return 0;
                }
                return spBattleCount(record) >= need ? Math.max(1, need) : 0;
            }
            case "Rlv2EndingWithCandleChar": {
                // 招募 charId，令至少 N 名干员成为伺烛客并达成指定结局（N=0 表示只需结局+干员）
                if (!success || ending == null || p == null || p.size() < 7) {
                    return 0;
                }
                String charId = String.valueOf(p.get(4));
                int candleNeed = parseIntSafe(String.valueOf(p.get(5)), 0);
                String endingId = String.valueOf(p.get(6));
                if (!ending.equals(endingId) || !hasChar(record, charId)) {
                    return 0;
                }
                int candles = record.getIntValue("cntCandleChar");
                return candles >= candleNeed ? Math.max(1, candleNeed) : 0;
            }
            case "Rlv2EndingModeGrade": {
                // 保密等级·N 及以上达成指定结局
                if (!success || ending == null || p == null || p.size() < 5) {
                    return 0;
                }
                int grade = parseIntSafe(String.valueOf(p.get(3)), 0);
                String endingId = String.valueOf(p.get(4));
                return modeGrade >= grade && ending.equals(endingId) ? 1 : 0;
            }
            case "Rlv2EliteBattleWithChar": {
                // 招募 charId 并通关任意紧急作战
                if (p == null || p.size() < 5) {
                    return 0;
                }
                String charId = String.valueOf(p.get(4));
                if (!hasChar(record, charId)) {
                    return 0;
                }
                int elite = record.getIntValue("cntBattleElite");
                if (elite <= 0) {
                    elite = countNodeTypes(record, "BATTLE_ELITE");
                }
                return elite > 0 ? 1 : 0;
            }
            case "Rlv2StageSimpleEventMore":
            case "Rlv2SettleGame":
            case "Rlv2SettleGameTimes":
            default:
                if (record.containsKey("cntSettleGame")) {
                    return record.getIntValue("cntSettleGame");
                }
                return 0;
        }
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean hasChar(JSONObject record, String charId) {
        if (record == null || charId == null) {
            return false;
        }
        JSONArray tc = record.getJSONArray("troopChars");
        if (tc != null) {
            for (int i = 0; i < tc.size(); i++) {
                JSONObject one = tc.getJSONObject(i);
                if (one != null && charId.equals(one.getString("charId"))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** theme.record.bandCnt = { bandId: { endingId: count } } 中通关过的分队数。 */
    private static int distinctBands(JSONObject themeOuter) {
        JSONObject rec = themeOuter == null ? null : themeOuter.getJSONObject("record");
        JSONObject bandCnt = rec == null ? null : rec.getJSONObject("bandCnt");
        if (bandCnt == null) {
            return 0;
        }
        int n = 0;
        for (String band : bandCnt.keySet()) {
            JSONObject e = bandCnt.getJSONObject(band);
            if (e != null && !e.isEmpty()) {
                boolean any = false;
                for (String ending : e.keySet()) {
                    if (e.getIntValue(ending) > 0) {
                        any = true;
                        break;
                    }
                }
                if (any) {
                    n++;
                }
            }
        }
        return n;
    }

    private static int bandsWithEnding(JSONObject themeOuter, String endingId) {
        JSONObject rec = themeOuter == null ? null : themeOuter.getJSONObject("record");
        JSONObject bandCnt = rec == null ? null : rec.getJSONObject("bandCnt");
        if (bandCnt == null || endingId == null) {
            return 0;
        }
        int n = 0;
        for (String band : bandCnt.keySet()) {
            JSONObject e = bandCnt.getJSONObject(band);
            if (e != null && e.getIntValue(endingId) > 0) {
                n++;
            }
        }
        return n;
    }

    private static int spBattleCount(JSONObject record) {
        if (record == null) {
            return 0;
        }
        int n = 0;
        JSONObject by = record.getJSONObject("cntArrivedNodeType");
        if (by == null) {
            by = record.getJSONObject("cntNodeByType");
        }
        if (by != null) {
            for (String k : by.keySet()) {
                if (k.contains("SAVAGE") || k.contains("HARD") || "BATTLE".equals(k)) {
                    n += by.getIntValue(k);
                }
            }
        }
        return n;
    }
}
