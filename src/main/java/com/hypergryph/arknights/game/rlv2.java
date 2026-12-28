package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.function.Rlv2Helper;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

@RestController
@RequestMapping("/rlv2")
public class rlv2 {

    private static final Random RANDOM = new Random();

    private static JSONObject ZONE_TEMPLATES;

    private static synchronized JSONObject zoneTemplates() {
        if (ZONE_TEMPLATES == null) {
            String path = System.getProperty("user.dir") + "/data/rlv2_zones.json";
            try {
                ZONE_TEMPLATES = JSONObject.parseObject(
                        new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.error("[rlv2] 读取 rlv2_zones.json 失败", e);
                ZONE_TEMPLATES = new JSONObject(true);
            }
        }
        return ZONE_TEMPLATES;
    }

    private static JSONObject zoneTemplateFor(int level) {
        JSONObject all = zoneTemplates();
        int index = 1000 + (level - 1);
        JSONObject z = all.getJSONObject(String.valueOf(index));
        if (z != null) {
            return JSONObject.parseObject(z.toJSONString());
        }
        int last = -1;
        for (String k : all.keySet()) {
            try {
                last = Math.max(last, Integer.parseInt(k));
            } catch (Exception ignored) {
            }
        }
        if (last >= 0 && all.getJSONObject(String.valueOf(last)) != null) {
            return JSONObject.parseObject(all.getJSONObject(String.valueOf(last)).toJSONString());
        }
        return new JSONObject(true);
    }

    // ───────── 集成战略招募（官服 007_02~007_08 实测）─────────
    //   chooseInitialRecruitSet {"select":"recruit_group_2"} → 3 张券 state=0 list=[]
    //   activeRecruitTicket    {"id":"t_3"}                  → state=1 list=候选(36/34 个)
    //   recruitChar            {"ticketIndex":"t_3","optionId":"34"} → state=2 list=[] result=选中的那个
    private static final String[][] RECRUIT_GROUP_PROFESSIONS = {
            {"recruit_group_1", "PIONEER", "SNIPER", "SPECIAL"},
            {"recruit_group_2", "TANK", "CASTER", "SNIPER"},
            {"recruit_group_3", "WARRIOR", "SUPPORT", "MEDIC"},
    };

    /** 招募组合 → 该主题的 3 张招募券 id（按职业匹配 recruitTickets） */
    private static java.util.List<String> ticketIdsForGroup(String theme, String group) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONObject details = themeDetails(theme);
        JSONObject tickets = details == null ? null : details.getJSONObject("recruitTickets");
        if (tickets == null || tickets.isEmpty()) {
            return out;
        }
        java.util.List<String> profs = new java.util.ArrayList<>();
        for (String[] g : RECRUIT_GROUP_PROFESSIONS) {
            if (g[0].equals(group)) {
                for (int i = 1; i < g.length; i++) {
                    profs.add(g[i]);
                }
            }
        }
        if (profs.isEmpty()) {
            java.util.List<String> all = new java.util.ArrayList<>(tickets.keySet());
            java.util.Collections.shuffle(all, RANDOM);
            return all.subList(0, Math.min(3, all.size()));
        }
        for (String prof : profs) {
            for (String k : tickets.keySet()) {
                JSONObject t = tickets.getJSONObject(k);
                if (t != null && prof.equals(t.getString("profession"))) {
                    out.add(k);
                    break;
                }
            }
        }
        return out;
    }

    private static int intOrDefault(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    /** 该局队伍里是否已有这个干员（返回现有节点，没找到返回 null） */
    private static JSONObject ownedInRun(JSONObject cur, String charId) {
        JSONObject troop = cur.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars == null) {
            return null;
        }
        for (String k : chars.keySet()) {
            JSONObject one = chars.getJSONObject(k);
            if (one != null && charId.equals(one.getString("charId"))) {
                return one;
            }
        }
        return null;
    }

    /** 这个干员最高能到哪个精英化阶段（1★/2★ 只有 0，3★ 到 1，4★+ 到 2） */
    private static int maxEvolvePhase(String charId) {
        JSONObject table = ArknightsApplication.characterJson;
        JSONObject def = table == null ? null : table.getJSONObject(charId);
        JSONArray phases = def == null ? null : def.getJSONArray("phases");
        if (phases == null || phases.isEmpty()) {
            return 0;
        }
        return phases.size() - 1;
    }

    /** character_table 里某个精英化阶段（0/1/2）的等级上限 */
    private static int maxLevelOfPhase(String charId, int phase) {
        JSONObject table = ArknightsApplication.characterJson;
        JSONObject def = table == null ? null : table.getJSONObject(charId);
        JSONArray phases = def == null ? null : def.getJSONArray("phases");
        if (phases == null || phases.isEmpty()) {
            return 1;
        }
        int idx = Math.max(0, Math.min(phase, phases.size() - 1));
        return Math.max(1, phases.getJSONObject(idx).getIntValue("maxLevel"));
    }

    /**
     * 招募候选的精英化规则（官服抓包实测，同一局内重复招募同一人）：
     *   首次出现 → evolvePhase=1 / isUpgrade=false / upgradeLimited=true
     *   再次出现 → evolvePhase=2 / isUpgrade=true  / upgradeLimited=false
     *   已到 2 → 不再出现在候选里
     */
    private static void applyRecruitPhase(JSONObject cand, JSONObject cur) {
        String charId = cand.getString("charId");
        if (charId == null) {
            cand.put("_skip", true);
            return;
        }
        int maxPhase = maxEvolvePhase(charId);
        JSONObject owned = ownedInRun(cur, charId);
        int ownedPhase = owned == null ? -1 : owned.getIntValue("evolvePhase");
        // 已经到该干员最高阶段（1★/2★ 的首招就是 0）→ 不再出现
        if (owned != null && ownedPhase >= maxPhase) {
            cand.put("_skip", true);
            return;
        }
        int phase = ownedPhase < 0 ? Math.min(1, maxPhase) : Math.min(ownedPhase + 1, maxPhase);
        boolean upgrade = ownedPhase >= 0 && phase > ownedPhase;
        cand.put("evolvePhase", phase);
        cand.put("level", maxLevelOfPhase(charId, phase));
        cand.put("isUpgrade", upgrade);
        cand.put("upgradeLimited", phase < maxPhase);
        cand.put("upgradePhase", upgrade ? 1 : 0);
    }

    /**
     * rogue_6 的网格渲染插件（RL06DungeonGridZonePlugin）要求 player.cursor.position 非空，
     * 否则客户端直接报 "[rl06] _SetNodesCustomViewModelDistance fail ... gets null"，
     * 地图整块不渲染。这里把玩家放到最左列（同列取 y 最小）的节点上。
     */
    private static void placeOnGridEntry(JSONObject cur, JSONObject zone) {
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        JSONObject best = null;
        int bestX = Integer.MAX_VALUE;
        int bestY = Integer.MAX_VALUE;
        for (String nk : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(nk);
            JSONObject pos = n == null ? null : n.getJSONObject("pos");
            if (pos == null || n.getIntValue("type") == 268435456) {
                // EMPTY（空洞）节点不能站人，客户端会报「非法位置」
                continue;
            }
            int x = pos.getIntValue("x");
            int y = pos.getIntValue("y");
            boolean better = x < bestX || (x == bestX && y < bestY);
            if (better) {
                bestX = x;
                bestY = y;
                best = n;
            }
        }
        if (best == null) {
            return;
        }
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        cursor.put("position", best.getJSONObject("pos"));
        best.put("visibility", 1);
        ArknightsApplication.LOGGER.info("[rlv2] 网格入口落点 ({},{})", bestX, bestY);
    }

    /** config.rogue.enableAllChar：true 时招募券候选取「全部干员」而不只是玩家自己的干员库 */
    private static boolean enableAllChar() {
        JSONObject cfg = ArknightsApplication.serverConfig;
        JSONObject rogue = cfg == null ? null : cfg.getJSONObject("rogue");
        return rogue != null && rogue.getBooleanValue("enableAllChar");
    }

    /**
     * 用 character_table 造一个候选干员（未拥有的干员也能出现在券里）。
     * 参照官服候选形态：技能全满（specializeLevel=3）、等级受精英化上限限制。
     */
    private static JSONObject buildCharFromTable(String charId) {
        JSONObject table = ArknightsApplication.characterJson;
        JSONObject def = table == null ? null : table.getJSONObject(charId);
        if (def == null) {
            return null;
        }
        JSONArray phases = def.getJSONArray("phases");
        int phase = phases == null || phases.isEmpty() ? 0 : phases.size() - 1;
        int level = 1;
        if (phases != null && !phases.isEmpty()) {
            JSONObject last = phases.getJSONObject(phases.size() - 1);
            level = Math.max(1, last.getIntValue("maxLevel"));
        }
        JSONObject c = new JSONObject(true);
        c.put("instId", "0");
        c.put("charId", charId);
        c.put("type", "NORMAL");
        c.put("favorPoint", 25570);
        c.put("potentialRank", Math.max(0, def.getIntValue("maxPotentialLevel")));
        c.put("mainSkillLvl", 7);
        c.put("skin", charId + "#1");
        c.put("level", level);
        c.put("exp", 0);
        c.put("evolvePhase", phase);
        c.put("defaultSkillIndex", 0);  // 合法下标（0）
        JSONArray skills = new JSONArray();
        JSONArray defSkills = def.getJSONArray("skills");
        if (defSkills != null) {
            for (int i = 0; i < defSkills.size(); i++) {
                JSONObject sk = defSkills.getJSONObject(i);
                String skillId = sk.getString("skillId");
                if (skillId == null) {
                    continue;
                }
                JSONObject one = new JSONObject(true);
                one.put("skillId", skillId);
                one.put("unlock", 1);
                one.put("state", 0);
                one.put("specializeLevel", 3);
                one.put("completeUpgradeTime", -1);
                skills.add(one);
            }
        }
        c.put("skills", skills);
        c.put("upgradeLimited", false);
        c.put("upgradePhase", 0);
        c.put("isUpgrade", false);
        c.put("isCure", "MEDIC".equals(def.getString("profession")));
        c.put("population", 0);
        c.put("charBuff", new JSONArray());
        c.put("troopInstId", "0");
        c.put("master", new JSONObject(true));
        return c;
    }

    private static String charProfession(String charId) {
        JSONObject table = ArknightsApplication.characterJson;
        JSONObject one = table == null ? null : table.getJSONObject(charId);
        return one == null ? null : one.getString("profession");
    }

    /** 招募券 id → 职业（rogue_2_recruit_ticket_tank → TANK） */
    private static String professionOfTicket(String theme, String ticketId) {
        JSONObject details = themeDetails(theme);
        JSONObject tickets = details == null ? null : details.getJSONObject("recruitTickets");
        JSONObject t = tickets == null || ticketId == null ? null : tickets.getJSONObject(ticketId);
        return t == null ? null : t.getString("profession");
    }


    private static JSONObject bad(String msg, int code) {
        JSONObject o = new JSONObject(true);
        o.put("result", code);
        o.put("error", msg);
        return o;
    }

    /** 递归剥掉以 _ 开头的服务端私有键（不下发给客户端） */
    private static void stripPrivate(JSONObject o) {
        if (o == null) {
            return;
        }
        for (String k : new java.util.ArrayList<>(o.keySet())) {
            if (k.startsWith("_")) {
                o.remove(k);
            } else {
                Object v = o.get(k);
                if (v instanceof JSONObject) {
                    stripPrivate((JSONObject) v);
                }
            }
        }
    }

    /** 下发前兜底：已定型的事件/商店格必须带 realContent.scene（否则客户端画不出图标） */
    private static void ensureScenesOnNodes(JSONObject current) {
        try {
            JSONObject game = current.getJSONObject("game");
            String theme = game == null ? null : game.getString("theme");
            JSONObject zones = current.getJSONObject("map") == null ? null
                    : current.getJSONObject("map").getJSONObject("zones");
            if (theme == null || zones == null) {
                return;
            }
            for (String zk : zones.keySet()) {
                JSONObject zone = zones.getJSONObject(zk);
                JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
                if (nodes == null) {
                    continue;
                }
                for (String nk : nodes.keySet()) {
                    JSONObject n = nodes.getJSONObject(nk);
                    int t = n.getIntValue("type");
                    if (t == 1 || t == 2 || t == 4 || t == 256 || t == 268435456
                            || t == 8388608 || t == 16777216) {
                        continue;
                    }
                    if (n.getJSONObject("realContent") != null) {
                        continue;
                    }
                    String sc = sceneForTypeName(theme, typeNameOf(theme, t), nk);
                    if (sc != null) {
                        JSONObject rc = new JSONObject(true);
                        rc.put("scene", sc);
                        n.put("realContent", rc);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static JSONObject delta(JSONObject current) {
        ensureScenesOnNodes(current);
        stripPrivate(current);
        JSONObject rl = new JSONObject(true);
        // 回到全量下发：之前为省流量只发变化子树，客户端部分接口会报「未知系统错误」
        rl.put("current", current);
        JSONObject modified = new JSONObject(true);
        modified.put("rlv2", rl);
        JSONObject pd = new JSONObject(true);
        pd.put("modified", modified);
        pd.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("playerDataDelta", pd);
        return result;
    }

    private static double choiceChanceSuccess() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject rogue = cfg == null ? null : cfg.getJSONObject("rogue");
            if (rogue != null && rogue.containsKey("choiceChanceSuccess")) {
                return rogue.getDoubleValue("choiceChanceSuccess");
            }
        } catch (Exception ignored) {
        }
        return 0.5;
    }

    private static JSONObject CHOICE_EFFECTS;

    private static synchronized JSONObject choiceEffects() {
        if (CHOICE_EFFECTS == null) {
            String path = System.getProperty("user.dir") + "/data/rlv2_choice_effects.json";
            try {
                CHOICE_EFFECTS = JSONObject.parseObject(
                        new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[rlv2] 读取 rlv2_choice_effects.json 失败: {}", e.toString());
                CHOICE_EFFECTS = new JSONObject(true);
            }
        }
        return CHOICE_EFFECTS;
    }

    private static JSONObject themeDetails(String theme) {
        JSONObject topic = ArknightsApplication.roguelikeTopicTable == null
                ? null : ArknightsApplication.roguelikeTopicTable.getJSONObject("details");
        return topic == null || theme == null ? null : topic.getJSONObject(theme);
    }

    private static JSONObject initConfig(String theme, String mode, int modeGrade) {
        JSONObject details = themeDetails(theme);
        JSONArray init = details == null ? null : details.getJSONArray("init");
        if (init == null) {
            return null;
        }
        JSONObject fallback = null;
        for (int i = 0; i < init.size(); i++) {
            JSONObject one = init.getJSONObject(i);
            if (fallback == null) {
                fallback = one;
            }
            if (!mode.equals(one.getString("modeId"))) {
                continue;
            }
            if (one.getIntValue("modeGrade") == modeGrade) {
                return one;
            }
            fallback = one;
        }
        return fallback;
    }


    /**
     * rogue_6 结局按持有收藏品动态判定（PRTS「沉沦者的黑流树海」结局规则）：
     *   持有【怦然信标】(rogue_6_relic_final_3)            → ro6_ending_3 纠缠，调和
     *   持有【谒日之祈】(_7) 或【祭日之契】(_8)            → ro6_ending_4 旧日重燃
     *   同时持有【沙盘α】(_1)+【沙盘β】(_2)               → ro6_ending_2 维度重构
     *   否则                                               → ro6_ending_1 强制重启（默认）
     */
    private static String resolveEndingRogue6(JSONObject cur, String fallback) {
        try {
            JSONObject rec = cur.getJSONObject("record");
            java.util.Set<String> have = new java.util.HashSet<>();
            Object rl = rec == null ? null : rec.get("relicList");
            if (rl instanceof com.alibaba.fastjson.JSONArray) {
                com.alibaba.fastjson.JSONArray arr = (com.alibaba.fastjson.JSONArray) rl;
                for (int i = 0; i < arr.size(); i++) {
                    Object o = arr.get(i);
                    if (o instanceof JSONObject) {
                        String id = ((JSONObject) o).getString("id");
                        if (id != null) have.add(id);
                    } else if (o instanceof String) {
                        have.add((String) o);
                    }
                }
            } else if (rl instanceof com.alibaba.fastjson.JSONObject) {
                com.alibaba.fastjson.JSONObject obj = (com.alibaba.fastjson.JSONObject) rl;
                for (String k : obj.keySet()) {
                    JSONObject one = obj.getJSONObject(k);
                    String id = one == null ? null : one.getString("id");
                    if (id != null) {
                        have.add(id);
                    }
                }
            }
            if (have.contains("rogue_6_relic_final_3")) {
                return "ro6_ending_3";
            }
            if (have.contains("rogue_6_relic_final_7") || have.contains("rogue_6_relic_final_8")) {
                return "ro6_ending_4";
            }
            if (have.contains("rogue_6_relic_final_1") && have.contains("rogue_6_relic_final_2")) {
                return "ro6_ending_2";
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[rlv2] resolveEndingRogue6 失败: {}", e.toString());
        }
        return fallback != null && !fallback.isEmpty() ? fallback : "ro6_ending_1";
    }


    /** rogue_6：本局已获得的 final 系收藏品 id 集合（record.relicList 兼容数组/对象两种形态） */
    private static java.util.Set<String> rogue6FinalRelics(JSONObject cur) {
        java.util.Set<String> have = new java.util.HashSet<>();
        try {
            JSONObject rec = cur.getJSONObject("record");
            Object rl = rec == null ? null : rec.get("relicList");
            if (rl instanceof com.alibaba.fastjson.JSONArray) {
                com.alibaba.fastjson.JSONArray arr = (com.alibaba.fastjson.JSONArray) rl;
                for (int i = 0; i < arr.size(); i++) {
                    Object o = arr.get(i);
                    if (o instanceof JSONObject) {
                        String id = ((JSONObject) o).getString("id");
                        if (id != null && id.contains("_relic_final_")) {
                            have.add(id);
                        }
                    } else if (o instanceof String) {
                        have.add((String) o);
                    }
                }
            } else if (rl instanceof com.alibaba.fastjson.JSONObject) {
                com.alibaba.fastjson.JSONObject obj = (com.alibaba.fastjson.JSONObject) rl;
                for (String k : obj.keySet()) {
                    JSONObject one = obj.getJSONObject(k);
                    String id = one == null ? null : one.getString("id");
                    if (id != null && id.contains("_relic_final_")) {
                        have.add(id);
                    }
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[rlv2] rogue6FinalRelics 失败: {}", e.toString());
        }
        return have;
    }

    private static String defaultEnding(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject endings = details == null ? null : details.getJSONObject("endings");
        if (endings == null || endings.isEmpty()) {
            return "";
        }
        for (String k : endings.keySet()) {
            JSONObject e = endings.getJSONObject(k);
            String id = e == null ? null : e.getString("id");
            return id == null ? k : id;
        }
        return "";
    }

    private static JSONObject buildChar(JSONObject userData, int population) {
        return buildChar(userData, population, null);
    }

    private static JSONObject buildChar(JSONObject userData, int population, String charId) {
        JSONObject chars = userData.getJSONObject("troop") == null ? null
                : userData.getJSONObject("troop").getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return null;
        }
        JSONObject src = null;
        if (charId != null) {
            for (String k : chars.keySet()) {
                JSONObject one = chars.getJSONObject(k);
                if (charId.equals(one.getString("charId"))) {
                    src = one;
                    break;
                }
            }
        }
        if (src == null) {
            List<String> keys = new ArrayList<>(chars.keySet());
            Collections.shuffle(keys, RANDOM);
            src = chars.getJSONObject(keys.get(0));
        }
        JSONObject c = new JSONObject(true);
        c.put("instId", "0");
        c.put("charId", src.getString("charId"));
        c.put("type", "NORMAL");
        c.put("favorPoint", src.getIntValue("favorPoint"));
        c.put("potentialRank", src.getIntValue("potentialRank"));
        c.put("mainSkillLvl", src.getIntValue("mainSkillLvl"));
        c.put("skin", src.getString("skin"));
        c.put("level", src.getIntValue("level"));
        c.put("exp", src.getIntValue("exp"));
        c.put("evolvePhase", src.getIntValue("evolvePhase"));
        // skills 兜底：队伍节点没有技能数据时用 character_table 补（否则客户端技能格为空会报未知故障）
        JSONArray skillArr = src.getJSONArray("skills");
        if (skillArr == null || skillArr.isEmpty()) {
            skillArr = new JSONArray();
            JSONObject table = ArknightsApplication.characterJson;
            JSONObject def = table == null ? null : table.getJSONObject(c.getString("charId"));
            JSONArray defSkills = def == null ? null : def.getJSONArray("skills");
            if (defSkills != null) {
                for (int si = 0; si < defSkills.size(); si++) {
                    String skillId = defSkills.getJSONObject(si).getString("skillId");
                    if (skillId == null) {
                        continue;
                    }
                    JSONObject one = new JSONObject(true);
                    one.put("skillId", skillId);
                    one.put("unlock", 1);
                    one.put("state", 0);
                    one.put("specializeLevel", 0);
                    one.put("completeUpgradeTime", -1);
                    skillArr.add(one);
                }
            }
        }
        c.put("skills", skillArr);
        // defaultSkillIndex 必须是合法下标（-1 会让客户端技能选择越界 → 未知故障）
        int dsi = src.getIntValue("defaultSkillIndex");
        if (dsi < 0 || dsi >= Math.max(1, skillArr.size())) {
            dsi = 0;
        }
        c.put("defaultSkillIndex", dsi);
        c.put("upgradeLimited", false);
        c.put("upgradePhase", 0);
        c.put("isUpgrade", false);
        c.put("isCure", false);
        c.put("population", population);
        c.put("charBuff", new JSONArray());
        c.put("troopInstId", "0");
        c.put("master", new JSONObject(true));
        return c;
    }

    private static void addRelic(JSONObject cur, String relicId, int count) {
        int addCnt = Math.max(count, 1);
        recInc(cur, "cntGainRelic", addCnt);
        if (relicId != null && !relicId.isEmpty()) {
            recIncMap(cur, "cntGainById", relicId, addCnt);
        }
        JSONObject inv = cur.getJSONObject("inventory");
        JSONObject relic = inv.getJSONObject("relic");
        if (relic == null) {
            relic = new JSONObject(true);
            inv.put("relic", relic);
        }
        int idx = 0;
        while (relic.containsKey("r_" + idx)) {
            idx++;
        }
        JSONObject r = new JSONObject(true);
        r.put("index", "r_" + idx);
        r.put("id", relicId);
        r.put("count", count);
        r.put("ts", ArknightsApplication.getTimestamp());
        relic.put("r_" + idx, r);
        // 结局切换藏品触发 chgEnding=true 并即时替换关底 Boss 关卡
        if (isEndingTriggerRelic(relicId)) {
            JSONObject player = cur.getJSONObject("player");
            if (player != null) {
                player.put("chgEnding", true);
            }
            refreshBossStagesForEndingChange(cur, themeOf(cur));
        }
    }

    private static void enterFirstZone(JSONObject cur) {
        enterZone(null, cur, 1);
    }

    private static void enterFirstZone(JSONObject userData, JSONObject cur) {
        enterZone(userData, cur, 1);
    }

    /** 局外成长里已解锁的 buff（user.rlv2.outer.<theme>.buff.unlocked 的键） */
    private static java.util.Set<String> unlockedDevBuffs(JSONObject userData, String theme) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (userData == null || theme == null) {
            return out;
        }
        JSONObject rlv2 = userData.getJSONObject("rlv2");
        JSONObject outer = rlv2 == null ? null : rlv2.getJSONObject("outer");
        JSONObject themeOuter = outer == null ? null : outer.getJSONObject(theme);
        JSONObject buff = themeOuter == null ? null : themeOuter.getJSONObject("buff");
        JSONObject unlocked = buff == null ? null : buff.getJSONObject("unlocked");
        if (unlocked != null) {
            out.addAll(unlocked.keySet());
        }
        return out;
    }

    private static void enterZone(JSONObject cur, int level) {
        enterZone(null, cur, level);
    }

    /**
     * 把「通用作战节点」type=256 解析成具体类型：按 stage 前缀 → 1 普通 / 2 紧急 / 4 首领。
     * 官方模板里 256 的 stage 既有 ro6_n_* 也有 ro6_e_*，说明 256 只是「待定型」，
     * 直接发给客户端会让它画不出图标（表现为**白色空白方块**）。
     */
    private static void resolveBattleTypes(JSONObject cur) {
        JSONObject zones = cur.getJSONObject("map") == null ? null
                : cur.getJSONObject("map").getJSONObject("zones");
        if (zones == null) {
            return;
        }
        for (String zk : zones.keySet()) {
            JSONObject nodes = zones.getJSONObject(zk).getJSONObject("nodes");
            if (nodes == null) {
                continue;
            }
            for (String nk : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(nk);
                if (n == null || n.getIntValue("type") != 256) {
                    continue;
                }
                String st = n.getString("stage");
                if (st == null || st.isEmpty()) {
                    continue;
                }
                String[] parts = st.split("_");
                String kind = parts.length > 1 ? parts[1] : "";
                if ("e".equals(kind)) {
                    n.put("type", 2);
                } else if ("b".equals(kind)) {
                    n.put("type", 4);
                } else {
                    n.put("type", 1);
                }
            }
        }
    }

    /**
     * 节点类型/关卡重分布：抓包模板只是**某一次**的分布（zone_1 里 6 个作战），
     * 直接照抄会导致「每层全是作战、没有事件」。这里按 seed 重新分配节点类型：
     *   普通层：作战 ~45%、不期而遇 ~22%、安全角落 ~9%、得偿所愿 ~7%、
     *          失与得 ~6%、先行一步 ~6%、误入奇境 ~5%（商店类由模板的 BATTLE_SHOP 保留）
     * 末两列/终点(FINAL)与空洞(EMPTY)保持不动，stage 按新类型从官方关卡池取。
     */
    private static void randomizeNodeTypes(JSONObject cur, JSONObject zone, String theme, int level,
            String seed) {
        JSONObject details = themeDetails(theme);
        if (details == null || zone == null) {
            return;
        }
        JSONObject nodes = zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        java.util.Random rnd = new java.util.Random(
                (seed == null ? 0L : seed.hashCode()) * 131L + level * 10007L);
        String prefix = themePrefix(theme);
        java.util.List<String> normalPool = new java.util.ArrayList<>();
        java.util.List<String> elitePool = new java.util.ArrayList<>();
        JSONObject stages = details.getJSONObject("stages");
        if (stages != null) {
            String np = prefix + "_n_" + level + "_";
            String ep = prefix + "_e_" + level + "_";
            for (String id : stages.keySet()) {
                if (id.startsWith(np)) {
                    normalPool.add(id);
                } else if (id.startsWith(ep)) {
                    elitePool.add(id);
                }
            }
        }
        java.util.Collections.sort(normalPool);
        java.util.Collections.sort(elitePool);

        // 加权类型池（用 RogueMapGen.typeBit 保证位值正确）
        String[] weighted = {
                "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT",
                "REST", "REST",
                "WISH", "SACRIFICE", "EXPEDITION", "PORTAL",
                "BATTLE_ELITE"
        };
        for (String nk : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(nk);
            int curType = n.getIntValue("type");
            // 空洞 / 终点 / 商店类 保持模板原样
            if (curType == 268435456 || curType == 8388608 || curType == 16777216
                    || curType == 4096 || curType == 2097152 || curType == 33554432) {
                continue;
            }
            String name = weighted[rnd.nextInt(weighted.length)];
            int bit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(theme, name);
            if (bit == 0) {
                continue;
            }
            n.put("type", bit);
            n.remove("realContent");
            if ("BATTLE_NORMAL".equals(name) || "BATTLE_ELITE".equals(name)) {
                java.util.List<String> pool = "BATTLE_ELITE".equals(name) && !elitePool.isEmpty()
                        ? elitePool : normalPool;
                if (!pool.isEmpty()) {
                    n.put("stage", pool.get(rnd.nextInt(pool.size())));
                } else {
                    n.remove("stage");
                }
            } else {
                n.remove("stage");
            }
        }
    }

    /** 按当前坐标重建四邻接 next（只连存在且相邻的格子） */
    private static void rebuildNext(JSONObject nodes) {
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            int x = pos.getIntValue("x");
            int y = pos.getIntValue("y");
            JSONArray next = new JSONArray();
            for (String k2 : nodes.keySet()) {
                if (k2.equals(k)) {
                    continue;
                }
                JSONObject p2 = nodes.getJSONObject(k2).getJSONObject("pos");
                int dx = Math.abs(p2.getIntValue("x") - x);
                int dy = Math.abs(p2.getIntValue("y") - y);
                if (dx + dy == 1) {
                    JSONObject t = new JSONObject(true);
                    t.put("x", p2.getIntValue("x"));
                    t.put("y", p2.getIntValue("y"));
                    next.add(t);
                }
            }
            n.put("next", next);
        }
    }

    /**
     * 去掉 EMPTY（268435456）空洞格：
     * 我们的客户端把 type=268435456 的格子画成「白色空白方块」，而官服模板里这种格子很多
     * （zone_1 就有 4 个）。直接把空洞删掉、把它的邻居互相连起来，路径不会断。
     */
    private static JSONObject removeEmptyNodes(JSONObject zone) {
        if (zone == null) {
            return null;
        }
        JSONObject nodes = zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return zone;
        }
        java.util.List<String> empties = new java.util.ArrayList<>();
        for (String k : nodes.keySet()) {
            if (nodes.getJSONObject(k).getIntValue("type") == 268435456) {
                empties.add(k);
            }
        }
        if (empties.isEmpty()) {
            return zone;
        }
        for (String ek : empties) {
            JSONObject e = nodes.getJSONObject(ek);
            JSONObject epos = e.getJSONObject("pos");
            int ex = epos.getIntValue("x");
            int ey = epos.getIntValue("y");
            // 空洞的邻居
            java.util.List<JSONObject> nbPos = new java.util.ArrayList<>();
            for (String k2 : nodes.keySet()) {
                if (k2.equals(ek) || empties.contains(k2)) {
                    continue;
                }
                JSONObject p2 = nodes.getJSONObject(k2).getJSONObject("pos");
                if (Math.abs(p2.getIntValue("x") - ex) + Math.abs(p2.getIntValue("y") - ey) == 1) {
                    nbPos.add(p2);
                }
            }
            // 邻居两两相连（空洞是可通行的中继格）
            for (int i = 0; i < nbPos.size(); i++) {
                for (int j = i + 1; j < nbPos.size(); j++) {
                    JSONObject a = nbPos.get(i);
                    JSONObject b = nbPos.get(j);
                    addNextIfAbsent(nodes, a, b);
                    addNextIfAbsent(nodes, b, a);
                }
            }
            nodes.remove(ek);
        }
        // 删完再按几何重建一次，清掉指向已删除格子的 next
        rebuildNext(nodes);
        // 只保留真正相邻的边（上面补的「跨空洞」边距离为 2，会破坏四邻接）→ 用跳格连通表修正
        return zone;
    }

    private static void addNextIfAbsent(JSONObject nodes, JSONObject from, JSONObject to) {
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            if (pos.getIntValue("x") != from.getIntValue("x") || pos.getIntValue("y") != from.getIntValue("y")) {
                continue;
            }
            JSONArray next = n.getJSONArray("next");
            if (next == null) {
                next = new JSONArray();
                n.put("next", next);
            }
            for (int i = 0; i < next.size(); i++) {
                JSONObject t = next.getJSONObject(i);
                if (t.getIntValue("x") == to.getIntValue("x") && t.getIntValue("y") == to.getIntValue("y")) {
                    return;
                }
            }
            JSONObject t = new JSONObject(true);
            t.put("x", to.getIntValue("x"));
            t.put("y", to.getIntValue("y"));
            next.add(t);
            return;
        }
    }

    /**
     * 同一层抓包模板每局都用 → 地图一模一样。
     * 按 seed + 层数做确定性镜像（水平/垂直），保持四邻接与 index：
     * 同一 seed 稳定，不同 seed 出不同地图。
     */
    /**
     * 同一层抓包模板每局都用 → 地图一模一样。
     * 只做**垂直镜像**（水平镜像会把 FINAL/终点列翻到入口列，玩家会出生在终点格上 → 空白节点/卡住），
     * 再对中间列做「类型洗牌」（保持类型多重集不变、不影响入口列和终点列）。
     * 同一个 seed 结果稳定，不同 seed 布局/节点分布不同。
     */
    private static JSONObject randomizeZone(JSONObject zone, String seed, int level) {
        if (zone == null) {
            return null;
        }
        JSONObject nodes = zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return zone;
        }
        long h = (seed == null ? 0L : seed.hashCode()) * 31L + level * 7919L;
        java.util.Random rnd = new java.util.Random(h);

        int maxX = 0;
        int maxY = 0;
        for (String k : nodes.keySet()) {
            JSONObject pos = nodes.getJSONObject(k).getJSONObject("pos");
            maxX = Math.max(maxX, pos.getIntValue("x"));
            maxY = Math.max(maxY, pos.getIntValue("y"));
        }

        // 垂直镜像（y 轴翻转），x 不变 → 入口仍在最左列、终点仍在最右列
        if (rnd.nextBoolean() && maxY > 0) {
            JSONObject rebuilt = new JSONObject(true);
            for (String k : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(k);
                JSONObject pos = n.getJSONObject("pos");
                int nx = pos.getIntValue("x");
                int ny = maxY - pos.getIntValue("y");
                JSONObject p2 = new JSONObject(true);
                p2.put("x", nx);
                p2.put("y", ny);
                n.put("pos", p2);
                n.remove("realContent");
                String idx = String.valueOf(nx * 100 + ny);
                n.put("index", idx);
                rebuilt.put(idx, n);
            }
            nodes = rebuilt;
            zone.put("nodes", nodes);
            // 关键：镜像/重编号后必须重建 next（四邻接），否则 next 里还是旧坐标
            // → 客户端画出斜线、点击「无法到达」
            rebuildNext(nodes);
        }

        // 中间列类型洗牌：交换若干对节点的 (type, stage, realContent)，入口列/终点列保持不动
        java.util.List<String> interior = new java.util.ArrayList<>();
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            int x = pos.getIntValue("x");
            int type = n.getIntValue("type");
            // 空洞(268435456) 和终点(8388608) 是地图骨架，不能参与洗牌（否则空洞会跑到别的位置，地图很怪）
            if (x > 0 && x < maxX && type != 268435456 && type != 8388608 && type != 16777216) {
                interior.add(k);
            }
        }
        int swaps = interior.size() / 4;
        for (int t = 0; t < swaps; t++) {
            String a = interior.get(rnd.nextInt(interior.size()));
            String b = interior.get(rnd.nextInt(interior.size()));
            if (a.equals(b)) {
                continue;
            }
            JSONObject na = nodes.getJSONObject(a);
            JSONObject nb = nodes.getJSONObject(b);
            Object ta = na.get("type");
            Object sa = na.get("stage");
            Object ra = na.get("realContent");
            na.put("type", nb.get("type"));
            if (nb.get("stage") != null) {
                na.put("stage", nb.get("stage"));
            } else {
                na.remove("stage");
            }
            na.remove("realContent");
            nb.put("type", ta);
            if (sa != null) {
                nb.put("stage", sa);
            } else {
                nb.remove("stage");
            }
            nb.remove("realContent");
        }
        return zone;
    }

    private static void enterZone(JSONObject userData, JSONObject cur, int level) {
        JSONObject map = cur.getJSONObject("map");
        JSONObject zones = map.getJSONObject("zones");
        if (zones == null) {
            zones = new JSONObject(true);
            map.put("zones", zones);
        }
        // 官方最大层数与当前结局链目标上限取最小（支持全 6 代隐藏层及 rogue_6 第 7 层）
        String zTheme = cur.getJSONObject("game").getString("theme");
        int maxFloor = com.hypergryph.arknights.core.function.RogueMapGen.officialZoneCount(zTheme);
        int endingCap = targetMaxFloorForTheme(cur, zTheme);
        if (endingCap > 0 && (maxFloor <= 0 || endingCap < maxFloor)) {
            maxFloor = endingCap;
        }
        if (maxFloor > 0 && level > maxFloor) {
            ArknightsApplication.LOGGER.info("[rlv2] 已到最后一层（{} 层），level={} 不再生成新层", maxFloor, level);
            level = maxFloor;
        }
        // r1–r5 官服 zone.index 按「已创建区域数」顺延（1000 + zones.size()）：
        // r5 进入岁兽残识占 1003 后，第4层就是 1004(zone_4)；r2 侧层 zone_7 出现在 1005 也是这个规则。
        int index;
        if (isLinearTheme(zTheme)) {
            if (level <= 1 && zones.isEmpty()) {
                index = 1000;
            } else {
                index = 1000 + zones.size();
                while (zones.containsKey(String.valueOf(index))) {
                    index++;
                }
            }
        } else {
            index = 1000 + (level - 1);
        }
        String key = String.valueOf(index);
        if (!zones.containsKey(key)) {
            JSONObject game = cur.getJSONObject("game");
            String seed = game == null ? null : game.getString("seed");
            String theme = game == null ? null : game.getString("theme");
            java.util.Set<String> unlocked = unlockedDevBuffs(userData, theme);
            JSONObject genZone;
            if ("rogue_6".equals(theme)) {
                // rogue_6 专用生成器（抓包统计配方 + PRTS 规则，2026-11-11 重写）
                genZone = com.hypergryph.arknights.core.function.RogueMapGen.R6MapGen
                        .generateZone(seed, level, unlocked, rogue6FinalRelics(cur), ownedRunRelics(cur));
            } else {
                genZone = com.hypergryph.arknights.core.function.RogueMapGen
                        .generateZone(seed, theme, level, unlocked);
            }
            if (genZone == null) {
                genZone = com.hypergryph.arknights.core.function.RogueMapGen
                        .generateZone(seed, theme, level, unlocked);
            }
            if (genZone != null) {
                // 动态 index（r5 岁兽残识占 1003 后第4层在 1004；r2 zone_7 在 1005）：以实际 key 为准
                genZone.put("index", index);
                if (genZone.getString("id") == null || genZone.getString("id").isEmpty()) {
                    genZone.put("id", "zone_" + level);
                }
            }
            zones.put(key, genZone);
            if (genZone != null) {
                JSONArray vars = genZone.getJSONArray("variation");
                if (vars != null && !vars.isEmpty()) {
                    recInc(cur, "cntPassFloorVariation", 1);
                }
            }
        }
        recIncMap(cur, "cntZoneEntered", "zone_" + level, 1);
        JSONObject player = cur.getJSONObject("player");
        if (level <= 1) {
            player.put("cleared", new JSONArray());   // 新局重置「已消费节点」表，避免沿用上一局
            cur.remove("_cleared");
            cur.remove("_acc");
        }
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", index);
        String themeNow0 = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
        if (isLinearTheme(themeNow0)) {
            // r1–r5 线状地图：进层后 cursor.position=null、trace 保留、WAIT_MOVE（r2 新层 DICE / r5 DRAW_COPPER 由 helper 处理）
            ensureLinearEntryState(userData, cur, themeNow0, level);
            return;
        }
        player.put("state", "WAIT_MOVE");
        // 官方实测（2026-11-06 抓包 002_16）：进入区域后玩家站在**入口格**上 ——
        // 入口就是 x 最小的节点（rogue_6 首层是 (0,1) 的 EMPTY 格），并且要写 trace，
        // 否则 RL06 网格插件算不了距离、地图整块不渲染。
        JSONObject zoneNow0 = zones.getJSONObject(key);
        JSONObject nodesNow0 = zoneNow0 == null ? null : zoneNow0.getJSONObject("nodes");
        if (nodesNow0 != null && !nodesNow0.isEmpty()) {
            JSONObject entrance = null;
            int minXEntr = Integer.MAX_VALUE;
            // 优先最左列的 EMPTY 格（官服入口就是它），其次最左列非 FINAL/EVACUATE 的格子
            for (String nk : nodesNow0.keySet()) {
                JSONObject n = nodesNow0.getJSONObject(nk);
                JSONObject pos = n == null ? null : n.getJSONObject("pos");
                if (pos == null) {
                    continue;
                }
                int x = pos.getIntValue("x");
                int type = n.getIntValue("type");
                boolean bad = type == 8388608 || type == 16777216;
                if (x < minXEntr || (x == minXEntr && entrance != null && bad)) {
                    if (entrance == null || type == 268435456 || (x == minXEntr && !bad)) {
                        minXEntr = x;
                        entrance = n;
                    }
                }
            }
            if (entrance != null) {
                cursor.put("position", entrance.getJSONObject("pos"));
                JSONArray trace0 = new JSONArray();
                JSONObject tr0 = new JSONObject(true);
                tr0.put("zone", index);
                tr0.put("position", entrance.getJSONObject("pos"));
                trace0.add(tr0);
                player.put("trace", trace0);
                ArknightsApplication.LOGGER.info("[rlv2] 进区域 {} 落点 ({},{})", key, minXEntr,
                        entrance.getJSONObject("pos").getIntValue("y"));
            }
        }
        // 新区域：保证至少有一列可见节点，客户端才有可点的格子
        JSONObject newZone = zones.getJSONObject(key);
        JSONObject newNodes = newZone == null ? null : newZone.getJSONObject("nodes");
        if (newNodes != null && !newNodes.isEmpty()) {
            boolean anyVisible = false;
            int minX = Integer.MAX_VALUE;
            for (String nk : newNodes.keySet()) {
                JSONObject n = newNodes.getJSONObject(nk);
                if (n == null) {
                    continue;
                }
                if (n.getIntValue("visibility") == 1) {
                    anyVisible = true;
                }
                JSONObject pos = n.getJSONObject("pos");
                if (pos != null) {
                    minX = Math.min(minX, pos.getIntValue("x"));
                }
            }
            if (!anyVisible) {
                for (String nk : newNodes.keySet()) {
                    JSONObject n = newNodes.getJSONObject(nk);
                    JSONObject pos = n == null ? null : n.getJSONObject("pos");
                    // 只点亮最左列的**非空洞**节点（EMPTY 点亮会变成白色空白方块）
                    if (pos != null && pos.getIntValue("x") == minX
                            && n.getIntValue("type") != 268435456) {
                        n.put("visibility", 1);
                    }
                }
                ArknightsApplication.LOGGER.info("[rlv2] 新区域 {} 没有可见节点 → 点亮最左列 x={}", key, minX);
            }
        }
        // 网格主题（rogue_6）：RL06 插件要求 cursor.position 非空，否则地图不渲染
        String themeNow = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
        // 新区域生成后立刻同步网格节点与战斗/Boss 关卡
        if (themeNow != null) {
            seedGridZoneModule(cur, themeNow);
            ensureBattleStages(cur, themeNow);
            // r6 每层初始行动力重置（官服实测 L1..L5 = 5,6,7,8,8）；险路小径把剩余行动力带入（base+carry）
            if ("rogue_6".equals(themeNow)) {
                JSONObject gm = cur.getJSONObject("module") == null ? null
                        : cur.getJSONObject("module").getJSONObject("gridZone");
                if (gm != null) {
                    int baseAp = level <= 1 ? 5 : (level == 2 ? 6 : (level == 3 ? 7 : 8));
                    // 【relic_fight_30】进入下一区域行动力 -1（官服 2141 013_03：L2 基础 6 → 实际 5）
                    if (ownedRunRelics(cur).contains("rogue_6_relic_fight_30")) {
                        baseAp = Math.max(1, baseAp - 1);
                    }
                    int carryAp = 0;
                    JSONObject recAp = cur.getJSONObject("record");
                    if (recAp != null) {
                        carryAp = recAp.getIntValue("_carryStep");
                        recAp.remove("_carryStep");
                    }
                    gm.put("stepRemain", baseAp + Math.max(0, carryAp));
                    gm.put("needConfirmStepZero", false);
                }
            }
        }
    }

    private static int currentLevel(JSONObject cur) {
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        int zone = cursor == null ? 0 : cursor.getIntValue("zone");
        // 官服 zone.index 是动态顺延的（r5 sky 占 1003 后第4层是 1004；r2 zone_7 在 1005），
        // 层号以 zone.id（zone_N）为准；岁兽残识 zone_sky_* 取当前最大的数字 zone 层。
        JSONObject zones = cur.getJSONObject("map") == null ? null : cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zNow = zones == null ? null : zones.getJSONObject(String.valueOf(zone));
        String zid = zNow == null ? null : zNow.getString("id");
        if (zid != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^zone_(\\d+)$").matcher(zid);
            if (m.matches()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (Exception ignore) {
                }
            }
            if (zid.startsWith("zone_sky") && zones != null) {
                int maxFloor = 1;
                for (String k : zones.keySet()) {
                    JSONObject zz = zones.getJSONObject(k);
                    String id = zz == null ? null : zz.getString("id");
                    if (id == null) {
                        continue;
                    }
                    java.util.regex.Matcher m2 = java.util.regex.Pattern.compile("^zone_(\\d+)$").matcher(id);
                    if (m2.matches()) {
                        try {
                            maxFloor = Math.max(maxFloor, Integer.parseInt(m2.group(1)));
                        } catch (Exception ignore) {
                        }
                    }
                }
                return maxFloor;
            }
        }
        return zone >= 1000 ? zone - 1000 + 1 : 1;
    }

    // ───────────────────── 2026-12-20 r1–r5 线状地图（官服抓包语义）─────────────────────

    /** r1–r5 为线状分层地图（cursor 初始 position=null；走 next 边；最右列 zone_end 为层出口）；r6 是网格地图。 */
    private static boolean isLinearTheme(String theme) {
        return theme != null && !"rogue_6".equals(theme);
    }

    private static JSONObject currentNodeAtCursor(JSONObject cur) {
        JSONObject player = cur == null ? null : cur.getJSONObject("player");
        JSONObject cursor = player == null ? null : player.getJSONObject("cursor");
        JSONObject pos = cursor == null ? null : cursor.getJSONObject("position");
        return pos == null ? null : nodeAtPos(cur, pos);
    }

    /** 线状地图：当前坐标节点是否层出口（zone_end 优先；模板缺失时兜底最右列 x==maxX）。 */
    private static boolean isLinearExitAt(JSONObject cur, JSONObject pos) {
        if (cur == null || pos == null) {
            return false;
        }
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return false;
        }
        int x = pos.getIntValue("x");
        int y = pos.getIntValue("y");
        int maxX = Integer.MIN_VALUE;
        JSONObject hit = null;
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject p = n == null ? null : n.getJSONObject("pos");
            if (p == null) {
                continue;
            }
            maxX = Math.max(maxX, p.getIntValue("x"));
            if (p.getIntValue("x") == x && p.getIntValue("y") == y) {
                hit = n;
            }
        }
        if (hit == null) {
            return false;
        }
        // 特殊空区（module.sky）没有普通 zone_end；不能用「最右列=出口」兜底（离开空区是回原层而非进下一层）
        return hit.getBooleanValue("zone_end") || (!isSkyZone(z) && x == maxX);
    }

    private static boolean isLinearAtExit(JSONObject cur) {
        JSONObject cursor = cur == null ? null : cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject pos = cursor == null ? null : cursor.getJSONObject("position");
        return isLinearExitAt(cur, pos);
    }

    /** r5 岁兽残识特殊空区（zone1003 / module.sky）节点带 prev/type/state，不走普通线状 next 校验。 */
    private static boolean isSkyZone(JSONObject zone) {
        if (zone == null) {
            return false;
        }
        String id = zone.getString("id");
        if (id != null && id.startsWith("zone_sky")) {
            return true;
        }
        JSONObject nodes = zone.getJSONObject("nodes");
        if (nodes != null) {
            for (String k : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(k);
                if (n != null && n.containsKey("prev")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLinearMoveTargetValidatable(JSONObject cur) {
        JSONObject cursor = cur == null ? null : cur.getJSONObject("player").getJSONObject("cursor");
        if (cursor == null) {
            return true;
        }
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        return !isSkyZone(z);
    }

    private static int nextPendingIndex(JSONArray pending, String prefix) {
        int max = 0;
        if (pending != null) {
            for (int i = 0; i < pending.size(); i++) {
                JSONObject p = pending.getJSONObject(i);
                String idx = p == null ? null : p.getString("index");
                if (idx != null && idx.startsWith(prefix + "_")) {
                    try {
                        max = Math.max(max, Integer.parseInt(idx.substring(prefix.length() + 1)));
                    } catch (Exception ignore) {
                    }
                }
            }
        }
        return max + 1;
    }

    /**
     * 进入线状地图后的初始/新层状态：cursor.position=null、trace 保留（跨层累计，官服 r4 实证）、
     * WAIT_MOVE；并按主题追加：
     *  - rogue_2 新层（非首层）：DICE 待办（官服 GF 2105：zone1001/1002/1003 进入后 pending=DICE）
     *  - rogue_5：DRAW_COPPER 待办（官服 CN 063-15 / 068-21 / 077-17：进新层后先抽铜钱）
     */
    private static void ensureLinearEntryState(JSONObject userData, JSONObject cur, String theme, int level) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("position", null);
        JSONArray trace = player.getJSONArray("trace");
        if (trace == null) {
            player.put("trace", new JSONArray());
        }
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        // 保证新层是线状规范化后的布局（zone_end/refresh）；索引按 cursor.zone（动态顺延），不再假设 1000+level-1
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        if (z != null) {
            com.hypergryph.arknights.core.function.RogueMapGen.normalizeLinearZone(z, theme, level);
        }
        ensureBattleStages(cur, theme);
        if ("rogue_2".equals(theme) && level > 1) {
            pushDiceIfNeeded(cur, theme, player);
        }
        if ("rogue_3".equals(theme)) {
            // 官服 r3：每次进层（含首层）state=PENDING, pending=[PREDICT{predict:{}}]，由 /rlv2/confirmPredict 清除
            JSONArray pend = player.getJSONArray("pending");
            if (pend == null) {
                pend = new JSONArray();
                player.put("pending", pend);
            }
            JSONObject content = new JSONObject(true);
            content.put("predict", new JSONObject(true));
            JSONObject p = new JSONObject(true);
            p.put("index", "e_" + nextPendingIndex(pend, "e"));
            p.put("type", "PREDICT");
            p.put("content", content);
            pend.add(p);
            player.put("state", "PENDING");
        }
        if ("rogue_5".equals(theme)) {
            pushDrawCopperPending(cur, null);
        }
    }

    /**
     * rogue_5 岁兽残识/铜钱抽取待办（官服 063-15/068-21/077-17：pending 为 DRAW_COPPER，content 顶层
     * {copper:[...],divineGroupId,divineEventId,hitReason,exchangeInfo[,rewards]}）。
     * 目前只发最小合法结构（空 copper；客户端/copperDraw 确认后清 pending），后续接铜钱袋抽取。
     */
    private static void pushDrawCopperPending(JSONObject cur, JSONArray rewards) {
        JSONObject player = cur.getJSONObject("player");
        JSONArray pending = player.getJSONArray("pending");
        if (pending == null) {
            pending = new JSONArray();
            player.put("pending", pending);
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject p = pending.getJSONObject(i);
            if (p != null && "DRAW_COPPER".equals(p.getString("type"))) {
                return;
            }
        }
        // 官服 CN 38.7.61：content 是 {drawCopper:{copper:[3 个铜钱袋 key],divineGroupId,divineEventId,hitReason,exchangeInfo[,rewards]}}
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject copper = module.getJSONObject("copper");
        if (copper == null) {
            seedCopperModule(cur, "rogue_5");
            copper = module.getJSONObject("copper");
        }
        JSONArray coins = new JSONArray();
        JSONObject bag = copper == null ? null : copper.getJSONObject("bag");
        if (bag != null) {
            for (String ck : bag.keySet()) {
                JSONObject coin = bag.getJSONObject(ck);
                if (coin == null || coin.getBooleanValue("isDrawn")) {
                    continue;
                }
                if (coins.size() >= 3) {
                    break;
                }
                coin.put("isDrawn", true);
                coins.add(ck);
            }
        }
        JSONObject draw = new JSONObject(true);
        draw.put("copper", coins);
        draw.put("divineGroupId", "rogue_5_nextlevel_1");
        draw.put("divineEventId", "rogue_5_levelEVE_2");
        draw.put("hitReason", new JSONObject(true));
        draw.put("exchangeInfo", new JSONArray());
        if (rewards != null && !rewards.isEmpty()) {
            draw.put("rewards", rewards);
        }
        JSONObject content = new JSONObject(true);
        content.put("drawCopper", draw);
        JSONObject p = new JSONObject(true);
        p.put("index", "e_" + nextPendingIndex(pending, "e"));
        p.put("type", "DRAW_COPPER");
        p.put("content", content);
        pending.add(0, p);
        player.put("pending", pending);
        player.put("state", "PENDING");
    }

    private static void seedSkyModule(JSONObject cur, String theme) {
        if (!"rogue_5".equals(theme)) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        if (module.getJSONObject("sky") == null) {
            JSONObject sky = new JSONObject(true);
            sky.put("zones", new JSONObject(true));
            module.put("sky", sky);
        }
    }

    private static void seedCopperModule(JSONObject cur, String theme) {
        if (!"rogue_5".equals(theme)) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        if (module.getJSONObject("copper") != null) {
            return;
        }
        java.util.List<String> ids = new java.util.ArrayList<>();
        JSONObject mods = themeModules(theme);
        JSONObject copperDef = mods == null ? null : mods.getJSONObject("copper");
        JSONObject copperData = copperDef == null ? null : copperDef.getJSONObject("copperData");
        if (copperData != null) {
            for (String id : copperData.keySet()) {
                if (id.contains("_B_") && id.endsWith("_a")) {
                    ids.add(id);
                }
            }
        }
        java.util.Collections.sort(ids);
        JSONObject bag = new JSONObject(true);
        int now = (int) ArknightsApplication.getTimestamp();
        for (int i = 0; i < 7; i++) {
            String cid;
            if (!ids.isEmpty()) {
                cid = ids.get((i * 3 + 1) % ids.size());
            } else {
                cid = "rogue_5_copper_B_0" + (1 + (i % 9)) + "_a";
            }
            JSONObject coin = new JSONObject(true);
            coin.put("id", cid);
            coin.put("isDrawn", false);
            coin.put("layer", -1);
            coin.put("countDown", -1);
            coin.put("ts", now);
            bag.put("c_" + i, coin);
        }
        JSONObject copper = new JSONObject(true);
        copper.put("bag", bag);
        copper.put("redrawCost", 0);
        copper.put("redrawFreezeCnt", 2);
        module.put("copper", copper);
    }

    /**
     * r1–r5 线状图：通过当前层出口后应进入的下一层（0 = 本局结束/触发结局）。
     * 按 PRTS 结局/隐藏层规则精确路由（不能只用 targetMax 逐层 +1）：
     *  - r1 f5 + 初幕/恍悟 → f6 渴欲大厅；否则结束。
     *  - r2 f5 + 深蓝之心/决心观望犹疑 → f6 幽海丛林(zone_6)；绀碧摇篮(zone_7)是第4层误入奇境的侧层，不是顺序层。
     *  - r3 f5：维度流质→f7 永恒之尘；否则无垠赠礼→f6 远见之构；f6 持有维度流质→f7；否则结束。
     *  - r4 f5：时与光→f6 辉光天顶；否则阿纳萨羯磨→f7 逍遥兰若；否则无终之钥→f8 无终安息；否则结束；
     *         f6/f7 持有无终之钥→f8；f8 → 结束。
     *  - r5 f5：追忆仪+云与漆→f6 始末陵；追忆仪+无墨长卷→f7 明灭顶；仅追忆仪→f8 来去处；
     *         否则云与漆→f6；无墨长卷→f7；f6/f7 持有追忆仪→f8；f8 → 结束。
     */
    private static int nextLinearFloor(JSONObject cur, String theme, int lv) {
        java.util.Set<String> have = ownedRunRelics(cur);
        JSONObject eflags = endingFlags(cur);
        switch (theme == null ? "" : theme) {
            case "rogue_1":
                if (lv == 5 && (have.contains("rogue_1_relic_n02") || have.contains("rogue_1_relic_m21"))) {
                    return 6;
                }
                return 0;
            case "rogue_2":
                if (lv == 5 && (have.contains("rogue_2_relic_curse_8")
                        || have.contains("rogue_2_relic_grace_88") || have.contains("rogue_2_relic_grace_89")
                        || have.contains("rogue_2_relic_grace_90")
                        || eflags.getBooleanValue("ro2_end3") || eflags.getBooleanValue("ro2_end4"))) {
                    return 6;
                }
                return 0;
            case "rogue_3": {
                boolean dim = have.contains("rogue_3_relic_boss_4b");
                boolean gift = have.contains("rogue_3_relic_boss_2");
                if (lv == 5) {
                    if (dim) return 7;
                    if (gift) return 6;
                    return 0;
                }
                if (lv == 6 && dim) {
                    return 7;
                }
                return 0;
            }
            case "rogue_4": {
                boolean time = have.contains("rogue_4_relic_final_4");
                boolean ana = have.contains("rogue_4_relic_final_6");
                boolean key = have.contains("rogue_4_relic_final_11") || have.contains("rogue_4_relic_final_8")
                        || have.contains("rogue_4_relic_final_9") || have.contains("rogue_4_relic_final_10");
                if (lv == 5) {
                    if (time) return 6;
                    if (ana) return 7;
                    if (key) return 8;
                    return 0;
                }
                if ((lv == 6 || lv == 7) && key) {
                    return 8;
                }
                return 0;
            }
            case "rogue_5": {
                boolean mem = have.contains("rogue_5_relic_final_7") || hasAnyPrefix(have, "rogue_5_feature_ending_5")
                        || eflags.getBooleanValue("ro5_end5");
                boolean scroll = have.contains("rogue_5_relic_final_6");
                boolean paint = have.contains("rogue_5_relic_final_1");
                if (lv == 5) {
                    if (mem && paint) return 6;
                    if (mem && scroll) return 7;
                    if (mem) return 8;
                    if (paint) return 6;
                    if (scroll) return 7;
                    return 0;
                }
                if (lv == 6) {
                    if (mem) return 8;
                    if (scroll) return 7;
                    return 0;
                }
                if (lv == 7 && mem) {
                    return 8;
                }
                return 0;
            }
            default:
                return 0;
        }
    }

    /** 线状地图：在出口节点完成内容后进入下一层；最后一层则推 GAME_SETTLE（success=1）。 */
    private static boolean advanceLinearExit(JSONObject userData, JSONObject cur, String theme, String reason) {
        if (!isLinearTheme(theme) || !isLinearAtExit(cur)) {
            return false;
        }
        // r2 绀碧摇篮侧层：出口通关是「返回原区域」，不是顺序进下一层
        if ("rogue_2".equals(theme) && isR2SideZone(cur) && returnFromR2Side(cur)) {
            return true;
        }
        // r3 深埋迷境侧层：出口（type16 REST zone_end）→ 返回树篱之途节点
        if ("rogue_3".equals(theme) && isR3SideZone(cur) && returnFromR3Side(cur)) {
            return true;
        }
        // r4 诡谲断章侧层：事件/商店/紧急作战出口 → 返回进入时节点
        if ("rogue_4".equals(theme) && isR4SideZone(cur) && returnFromR4Side(cur)) {
            return true;
        }
        JSONObject player = cur.getJSONObject("player");
        int lv = currentLevel(cur);
        int nextLv = nextLinearFloor(cur, theme, lv);
        if (nextLv <= 0) {
            String ending = resolveEndingAllThemes(cur, theme, lv, defaultEnding(theme));
            player.put("toEnding", ending);
            JSONObject content = buildGiveUpSettleContent(cur, userData);
            content.put("success", 1);
            JSONObject rr = content.getJSONObject("result");
            if (rr != null) {
                JSONObject bb = rr.getJSONObject("brief");
                if (bb != null) {
                    bb.put("success", 1);
                    bb.put("over", true);
                    bb.put("ending", ending);
                    bb.put("level", lv);
                    bb.put("endZoneId", "zone_" + lv);
                }
            }
            JSONObject settlePend = new JSONObject(true);
            settlePend.put("index", "e_" + (nextPendingIndex(player.getJSONArray("pending"), "e") + 88));
            settlePend.put("type", "GAME_SETTLE");
            settlePend.put("content", content);
            JSONArray pendArr = new JSONArray();
            pendArr.add(settlePend);
            player.put("pending", pendArr);
            player.put("state", "PENDING");
            ArknightsApplication.LOGGER.info("[rlv2] 线状图最后一层（{}，第 {} 层）→ 结局 {}，推 GAME_SETTLE",
                    theme, lv, ending);
            return true;
        }
        ArknightsApplication.LOGGER.info("[rlv2] 线状图层出口（{}，第 {} 层，reason={}）→ 进入第 {} 层",
                theme, lv, reason, nextLv);
        // enterZone 对 r1–r5 已调用 ensureLinearEntryState（含 r2 DICE / r3 PREDICT / r5 DRAW_COPPER），不要重复调用
        enterZone(userData, cur, nextLv);
        return true;
    }

    // ───────────────────── 2026-12-20 rogue_5 岁兽残识（zone_sky_1）特殊空区 ─────────────────────

    private static JSONObject currentZoneObj(JSONObject cur) {
        JSONObject cursor = cur == null ? null : cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject zones = cur == null || cur.getJSONObject("map") == null ? null : cur.getJSONObject("map").getJSONObject("zones");
        return cursor == null || zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
    }

    private static boolean isCurrentSkyZone(JSONObject cur) {
        return isSkyZone(currentZoneObj(cur));
    }

    private static JSONObject SKY_TEMPLATE;

    private static synchronized JSONObject skyTemplate() {
        if (SKY_TEMPLATE == null) {
            String path = System.getProperty("user.dir") + "/data/rlv2_sky_zone.json";
            try {
                SKY_TEMPLATE = JSONObject.parseObject(
                        new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                                java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[rlv2] 读取 rlv2_sky_zone.json 失败: {}", e.toString());
                SKY_TEMPLATE = new JSONObject(true);
            }
        }
        return SKY_TEMPLATE;
    }

    private static JSONObject SKY2_TEMPLATE;

    /** 岁兽残识·今昔境（zone_sky_2）：PRTS 5×5=25 节点，起点在最左列中央 (0,2) */
    private static synchronized JSONObject skyTemplate2() {
        if (SKY2_TEMPLATE == null) {
            JSONObject zone = new JSONObject(true);
            zone.put("id", "zone_sky_2");
            zone.put("index", 1003);
            zone.put("type", 1);
            zone.put("variation", new JSONArray());
            JSONObject nodes = new JSONObject(true);
            int cols = 5, rows = 5;
            for (int x = 0; x < cols; x++) {
                for (int y = 0; y < rows; y++) {
                    JSONObject nd = new JSONObject(true);
                    String k = String.valueOf(x * 100 + y);
                    nd.put("index", k);
                    JSONObject p = new JSONObject(true);
                    p.put("x", x);
                    p.put("y", y);
                    nd.put("pos", p);
                    JSONArray prev = new JSONArray();
                    JSONArray next = new JSONArray();
                    if (x > 0) {
                        JSONObject q = new JSONObject(true);
                        q.put("x", x - 1);
                        q.put("y", y);
                        prev.add(q);
                    }
                    if (x < cols - 1) {
                        JSONObject q = new JSONObject(true);
                        q.put("x", x + 1);
                        q.put("y", y);
                        next.add(q);
                    }
                    if (y > 0) {
                        JSONObject q = new JSONObject(true);
                        q.put("x", x);
                        q.put("y", y - 1);
                        prev.add(q);
                    }
                    if (y < rows - 1) {
                        JSONObject q = new JSONObject(true);
                        q.put("x", x);
                        q.put("y", y + 1);
                        next.add(q);
                    }
                    nd.put("prev", prev);
                    nd.put("next", next);
                    nd.put("type", 0);
                    nodes.put(k, nd);
                }
            }
            zone.put("nodes", nodes);
            SKY2_TEMPLATE = zone;
        }
        return SKY2_TEMPLATE;
    }

    /**
     * 今昔境节点类型（PRTS：在是非境基础上固定种类数量；传说×2、筹谋×1、易与×1、故肆×1、
     * 杂疑/祸乱/拾遗若干；非祸乱可能入卷）。数值对齐 module.sky 位枚举：
     * 1 祸乱、2 强祸乱、4 杂疑、8 起点、16 拾遗、32 易与、64 筹谋、128 传说、512 故肆。
     */
    private static int sky2TypeFor(String key) {
        // 客户端 Torappu.RoguelikeSkyZoneNodeType：ORIGIN=1,BATTLE=2,TRIAL_GATE=4,INCIDENT=8,TREASURE=16,
        // SHOP=32,SACRIFICE=64,ENTERTAINMENT=128,MARKET=256,BATTLE_HARD=512,INCIDENT_BOSS=1024,...
        // 今昔境固定数量（PRTS）：杂疑12、祸乱7（全部 BATTLE_HARD=512）、故肆1、传说2、筹谋1、易与1 + 起点1 = 25
        switch (key == null ? "" : key) {
            case "2": return 1;                                  // 起点 ORIGIN (0,2)
            case "200": case "204": return 8;                    // 传说×2
            case "202": return 32;                               // 易与×1
            case "402": return 64;                               // 筹谋×1
            case "403": return 256;                              // 故肆×1
            case "100": case "300": case "1": case "401":
            case "3": case "104": case "304": return 512;        // 祸乱×7（全部强祸乱 512）
            default: return 4;                                   // 杂疑×12
        }
    }

    private static boolean isSky2Zone(JSONObject z) {
        return z != null && "zone_sky_2".equals(z.getString("id"));
    }

    private static JSONObject skyZoneState(JSONObject cur, int zkey, boolean create) {
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            if (!create) {
                return null;
            }
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject sky = module.getJSONObject("sky");
        if (sky == null) {
            if (!create) {
                return null;
            }
            sky = new JSONObject(true);
            sky.put("zones", new JSONObject(true));
            module.put("sky", sky);
        }
        JSONObject zones = sky.getJSONObject("zones");
        if (zones == null) {
            if (!create) {
                return null;
            }
            zones = new JSONObject(true);
            sky.put("zones", zones);
        }
        JSONObject state = zones.getJSONObject(String.valueOf(zkey));
        if (state == null && create) {
            state = new JSONObject(true);
            state.put("ap", 6);
            state.put("nodes", new JSONObject(true));
            JSONObject pad = new JSONObject(true);
            pad.put("left", 0);
            pad.put("right", 0);
            state.put("mapExPad", pad);
            zones.put(String.valueOf(zkey), state);
        }
        return state;
    }

    /**
     * 岁兽残识节点类型（客户端枚举 Torappu.RoguelikeSkyZoneNodeType）：
     * 1 ORIGIN 起点、2 BATTLE 祸乱、4 TRIAL_GATE 杂疑、8 INCIDENT 传说、16 TREASURE 拾遗、32 SHOP 易与、
     * 64 SACRIFICE 筹谋、128 ENTERTAINMENT 常乐、256 MARKET 故肆、512 BATTLE_HARD 强祸乱、1024/2048 特殊传说。
     * 是非境的 202/301 是传说(8)，302 是起点(1)，303 是拾遗(16)，402/203 是易与(32)，204/403 是杂疑(4)，304 是常乐(128)。
     */
    private static int skyTypeFor(String key) {
        switch (key == null ? "" : key) {
            case "302": return 1;
            case "202": case "301": return 8;
            case "303": return 16;
            case "304": return 128;
            case "402": case "203": return 32;
            case "204": case "403": return 4;
            case "104": case "201": case "300": case "401": return 2;
            default:
                int h = Math.abs((key == null ? "0" : key).hashCode());
                int[] pool = {2, 4, 8, 16, 32, 64, 128, 256, 512};
                return pool[h % pool.length];
        }
    }

    private static String skyStageFor(JSONObject cur, String key) {
        JSONObject details = themeDetails("rogue_5");
        JSONObject stages = details == null ? null : details.getJSONObject("stages");
        if (stages == null) {
            return null;
        }
        java.util.List<String> sv = new java.util.ArrayList<>();
        java.util.List<String> n3 = new java.util.ArrayList<>();
        for (String id : stages.keySet()) {
            if (id.startsWith("ro5_sv_")) {
                sv.add(id);
            } else if (id.startsWith("ro5_n_3_")) {
                n3.add(id);
            }
        }
        java.util.Collections.sort(sv);
        java.util.Collections.sort(n3);
        java.util.List<String> pool = sv.isEmpty() ? n3 : sv;
        if (pool.isEmpty()) {
            return null;
        }
        int h = Math.abs((key == null ? "0" : key).hashCode());
        return pool.get(h % pool.size());
    }

    /** 揭示单个天空节点：module.sky.zones[key].nodes[id] set type/state=1，商店/事件补字段 */
    private static void skyRevealNode(JSONObject cur, int zkey, String nodeKey) {
        JSONObject zone = currentZoneObj(cur);
        if (zone == null) {
            return;
        }
        // 注意：调用时可能刚切层，按 zkey 取 zone
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(zkey));
        if (z == null) {
            return;
        }
        JSONObject state = skyZoneState(cur, zkey, true);
        JSONObject nodes = state.getJSONObject("nodes");
        if (nodes == null) {
            nodes = new JSONObject(true);
            state.put("nodes", nodes);
        }
        JSONObject sn = nodes.getJSONObject(nodeKey);
        if (sn == null) {
            sn = new JSONObject(true);
            nodes.put(nodeKey, sn);
        }
        int oldState = sn.getIntValue("state");
        if (oldState != 0) {
            return;
        }
        int type = sn.getIntValue("type");
        if (type == 0) {
            type = skyTypeFor(nodeKey);
        }
        sn.put("type", type);
        sn.put("state", 1);
        if (type == 16) {
            sn.put("sceneSubType", 5);
        } else if (type == 128) {
            sn.put("sceneSubType", 3);
        } else if (type == 8 || type == 4) {
            sn.put("sceneSubType", 0);
        }
        if (type == 32) {
            sn.put("shopIsEmpty", false);
            sn.put("shopRefreshShow", false);
            sn.put("shopRefreshCnt", 3);
            sn.put("shopRefreshCost", 1);
            sn.put("shopGoodIds", new JSONArray());
        }
        // 战斗节点把 stage 写进 map 节点（官服：401→ro5_sv_6_b 等）
        if (type == 1 || type == 2) {
            JSONObject mn = z.getJSONObject("nodes") == null ? null : z.getJSONObject("nodes").getJSONObject(nodeKey);
            if (mn != null && (mn.getString("stage") == null || mn.getString("stage").isEmpty())) {
                String st = skyStageFor(cur, nodeKey);
                if (st != null) {
                    mn.put("stage", st);
                }
            }
        }
    }

    private static void skyRevealNeighbors(JSONObject cur, int zkey, String nodeKey) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(zkey));
        JSONObject mn = z == null || z.getJSONObject("nodes") == null ? null : z.getJSONObject("nodes").getJSONObject(nodeKey);
        if (mn == null) {
            return;
        }
        for (String field : new String[]{"prev", "next"}) {
            JSONArray arr = mn.getJSONArray(field);
            if (arr == null) {
                continue;
            }
            for (int i = 0; i < arr.size(); i++) {
                JSONObject p = arr.getJSONObject(i);
                if (p == null) {
                    continue;
                }
                skyRevealNode(cur, zkey, String.valueOf(p.getIntValue("x") * 100 + p.getIntValue("y")));
            }
        }
    }

    /**
     * r5 入卷：选定一名干员（请求带 charInstId/instId/charId 则用；否则取 troop 里第一个未入卷的 NORMAL 干员），
     * 记入 record.r5Enrolled、干员标 _r5Enrolled=true（之后不可参与战斗，直到大狩维天回归）。
     * @return 入卷干员 charId；没有可选干员返回 null
     */
    private static String r5EnrollChar(JSONObject cur, JSONObject body) {
        JSONObject troop = cur.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return null;
        }
        String wantInst = body == null ? null : body.getString("charInstId");
        if (wantInst == null && body != null) {
            wantInst = body.getString("instId");
        }
        String wantChar = body == null ? null : body.getString("charId");
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null) {
            rec = new JSONObject(true);
            cur.put("record", rec);
        }
        JSONArray enrolled = rec.getJSONArray("r5Enrolled");
        if (enrolled == null) {
            enrolled = new JSONArray();
            rec.put("r5Enrolled", enrolled);
        }
        JSONObject picked = null;
        String pickedKey = null;
        for (String k : chars.keySet()) {
            JSONObject ch = chars.getJSONObject(k);
            if (ch == null) {
                continue;
            }
            boolean isNormal = ch.getString("type") == null || "NORMAL".equals(ch.getString("type"));
            if (!isNormal || ch.getBooleanValue("_r5Enrolled")) {
                continue;
            }
            if (wantInst != null && wantInst.equals(k)) {
                picked = ch;
                pickedKey = k;
                break;
            }
            if (wantChar != null && wantChar.equals(ch.getString("charId"))) {
                picked = ch;
                pickedKey = k;
                break;
            }
            if (picked == null) {
                picked = ch;
                pickedKey = k;
            }
        }
        if (picked == null) {
            return null;
        }
        // 入卷=暂时离开：从 troop.chars 移除（无法参与后续战斗），完整快照存入 record.r5Enrolled 供回归时恢复
        JSONObject snapshot = JSONObject.parseObject(picked.toJSONString());
        snapshot.remove("_r5Enrolled");
        JSONObject e = new JSONObject(true);
        e.put("instId", pickedKey);
        e.put("charId", picked.getString("charId"));
        e.put("ts", ArknightsApplication.getTimestamp());
        e.put("char", snapshot);
        enrolled.add(e);
        chars.remove(pickedKey);
        ArknightsApplication.LOGGER.info("[rlv2] r5 入卷：{}（instId={}）暂时离队，累计入卷 {} 人",
                picked.getString("charId"), pickedKey, enrolled.size());
        return picked.getString("charId");
    }

    /**
     * r5 大狩维天完成：非入卷干员全部禁用（从 troop.chars 移除），先前入卷干员全部回归（清 _r5Enrolled）。
     */
    private static void r5GrandHuntComplete(JSONObject cur) {
        JSONObject rec = cur.getJSONObject("record");
        JSONArray enrolled = rec == null ? null : rec.getJSONArray("r5Enrolled");
        if (enrolled == null || enrolled.isEmpty()) {
            ArknightsApplication.LOGGER.info("[rlv2] 大狩维天：无入卷干员，跳过禁用/回归");
            return;
        }
        JSONObject troop = cur.getJSONObject("troop");
        if (troop == null) {
            troop = new JSONObject(true);
            cur.put("troop", troop);
        }
        JSONObject chars = troop.getJSONObject("chars");
        if (chars == null) {
            chars = new JSONObject(true);
            troop.put("chars", chars);
        }
        // 1) 入卷干员全部回归（快照恢复 + 进阶嘉奖：evolvePhase+1，最高精英2）
        java.util.Set<String> restoredKeys = new java.util.HashSet<>();
        for (int i = 0; i < enrolled.size(); i++) {
            JSONObject e = enrolled.getJSONObject(i);
            if (e == null) {
                continue;
            }
            String instId = e.getString("instId");
            JSONObject snap = e.getJSONObject("char");
            if (instId == null || snap == null) {
                continue;
            }
            JSONObject ch = JSONObject.parseObject(snap.toJSONString());
            int ev = ch.getIntValue("evolvePhase");
            if (ev < 2) {
                ch.put("evolvePhase", ev + 1);
            }
            ch.put("_r5Promoted", true);
            ch.remove("_r5Enrolled");
            ch.put("instId", instId);
            ch.put("troopInstId", instId);
            chars.put(instId, ch);
            restoredKeys.add(instId);
        }
        // 2) 所有非入卷 NORMAL 干员禁用（从 troop.chars 移除；ASSIST 保留）
        java.util.List<String> removeKeys = new java.util.ArrayList<>();
        for (String k : chars.keySet()) {
            if (restoredKeys.contains(k)) {
                continue;
            }
            JSONObject ch = chars.getJSONObject(k);
            if (ch != null && (ch.getString("type") == null || "NORMAL".equals(ch.getString("type")))) {
                removeKeys.add(k);
            }
        }
        for (String k : removeKeys) {
            chars.remove(k);
        }
        if (rec != null) {
            rec.put("r5Returned", true);
        }
        ArknightsApplication.LOGGER.info("[rlv2] 大狩维天：入卷干员 {} 人回归（进阶嘉奖），非入卷干员 {} 人禁用",
                restoredKeys.size(), removeKeys.size());
    }

    /** r5 误入奇境节点对应的 portal 场景：f1→portal1、f3 中段(202)→portal3、f4→portal2、f7→portal5 */
    private static String r5SpecialZoneScene(JSONObject cur, JSONObject node) {
        int lv = currentLevel(cur);
        String idx = node == null ? null : String.valueOf(node.get("index"));
        // f7 明灭顶的误入奇境是特殊版本「古今交汇」→ 今昔境（scene_ro5_portalboss_enter），不是普通 portal5
        if (lv == 7) {
            return "scene_ro5_portalboss_enter";
        }
        int portal = 1;
        if ("202".equals(idx)) {
            portal = 3;
        } else if (lv == 4) {
            portal = 2;
        } else if (lv == 3) {
            portal = 3;
        }
        JSONObject details = themeDetails("rogue_5");
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        String sid = "scene_ro5_portal" + portal + "_enter";
        if (scenes != null && !scenes.containsKey(sid)) {
            sid = "scene_ro5_portal1_enter";
        }
        return sid;
    }

    /** 进入岁兽残识特殊空区：zone_sky_1（index=1000+zones.size()，占 1003）+ module.sky + 初始揭示 + DRAW_COPPER */
    private static boolean enterSkyZone(JSONObject userData, JSONObject cur, int entryZone, JSONObject entryPos, boolean entryIsExit) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject tpl = skyTemplate();
        if (tpl == null || tpl.isEmpty()) {
            return false;
        }
        JSONObject zone = JSONObject.parseObject(tpl.toJSONString());
        int index = 1000 + zones.size();
        while (zones.containsKey(String.valueOf(index))) {
            index++;
        }
        zone.put("index", index);
        zone.put("id", "zone_sky_1");
        zone.put("type", 1);
        if (zone.getJSONArray("variation") == null) {
            zone.put("variation", new JSONArray());
        }
        zones.put(String.valueOf(index), zone);
        seedSkyModule(cur, "rogue_5");
        JSONObject state = skyZoneState(cur, index, true);
        state.put("ap", 6);
        JSONObject snodes = new JSONObject(true);
        JSONObject mapNodes = zone.getJSONObject("nodes");
        if (mapNodes != null) {
            for (String nk : mapNodes.keySet()) {
                JSONObject sn = new JSONObject(true);
                sn.put("type", 0);
                sn.put("state", 0);
                snodes.put(nk, sn);
            }
        }
        state.put("nodes", snodes);
        JSONObject pad = new JSONObject(true);
        pad.put("left", 0);
        pad.put("right", 0);
        state.put("mapExPad", pad);
        state.put("_entryZone", entryZone);
        state.put("_entryPos", entryPos == null ? null : JSONObject.parseObject(entryPos.toJSONString()));
        state.put("_entryIsExit", entryIsExit);

        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", index);
        cursor.put("position", null);
        player.put("state", "WAIT_MOVE");
        player.put("pending", new JSONArray());
        // 初始揭示：中心 302（state=3）+ 四邻 202/301/303/402（type 8/8/16/32）
        skyRevealNode(cur, index, "302");
        JSONObject sn302 = state.getJSONObject("nodes").getJSONObject("302");
        if (sn302 != null) {
            sn302.put("state", 3);
        }
        skyRevealNeighbors(cur, index, "302");
        // 中心已揭示的四个邻居（若 prev/next 没覆盖全，补上）
        for (String k : new String[]{"202", "301", "303", "402"}) {
            skyRevealNode(cur, index, k);
        }
        pushDrawCopperPending(cur, null);
        ArknightsApplication.LOGGER.info("[rlv2] 进入岁兽残识 zone_sky_1 index={} 入口层={} 坐标={}（isExit={}）",
                index, entryZone, entryPos, entryIsExit);
        return true;
    }

    /**
     * 进入今昔境（zone_sky_2）：PRTS 5×5=25 节点，起点左列中央 (0,2)，起点+四邻揭示；
     * 烛火=baseCandle（古今交汇：融入残识 7 / 燃烛或该考量行动了 6 / 直接 7）；每步消耗1点，耗尽返回。
     */
    private static boolean enterSky2Zone(JSONObject userData, JSONObject cur, int entryZone, JSONObject entryPos, int baseCandle) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject tpl = skyTemplate2();
        if (tpl == null || tpl.isEmpty()) {
            return false;
        }
        JSONObject zone = JSONObject.parseObject(tpl.toJSONString());
        int index = 1000 + zones.size();
        while (zones.containsKey(String.valueOf(index))) {
            index++;
        }
        zone.put("index", index);
        zone.put("id", "zone_sky_2");
        zone.put("type", 1);
        zones.put(String.valueOf(index), zone);
        seedSkyModule(cur, "rogue_5");
        JSONObject state = skyZoneState(cur, index, true);
        state.put("ap", Math.max(1, baseCandle));
        JSONObject snodes = new JSONObject(true);
        JSONObject mapNodes = zone.getJSONObject("nodes");
        if (mapNodes != null) {
            for (String nk : mapNodes.keySet()) {
                JSONObject sn = new JSONObject(true);
                sn.put("type", sky2TypeFor(nk));
                sn.put("state", 0);
                snodes.put(nk, sn);
            }
        }
        state.put("nodes", snodes);
        JSONObject pad = new JSONObject(true);
        pad.put("left", 0);
        pad.put("right", 0);
        state.put("mapExPad", pad);
        state.put("_entryZone", entryZone);
        state.put("_entryPos", entryPos == null ? null : JSONObject.parseObject(entryPos.toJSONString()));
        state.put("_entryIsExit", false);
        state.put("_sky2", true);

        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", index);
        cursor.put("position", null);
        player.put("state", "WAIT_MOVE");
        player.put("pending", new JSONArray());
        // 起点 (0,2)=key "2" 已探明；揭示其相邻四格
        JSONObject snStart = snodes.getJSONObject("2");
        if (snStart != null) {
            snStart.put("type", 8);
            snStart.put("state", 3);
            snStart.put("sceneSubType", 0);
        }
        skyRevealNode(cur, index, "2");
        if (snStart != null) {
            snStart.put("state", 3);
        }
        skyRevealNeighbors(cur, index, "2");
        ArknightsApplication.LOGGER.info("[rlv2] 进入今昔境 zone_sky_2 index={} 烛火={} 入口层={} 坐标={}",
                index, baseCandle, entryZone, entryPos);
        return true;
    }

    /** 天空节点落地后的 pending：战斗=WAIT_MOVE、商店=BATTLE_SHOP、事件=SCENE */
    private static void pushSkyNodePending(JSONObject cur) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        int zkey = cursor.getIntValue("zone");
        JSONObject pos = cursor.getJSONObject("position");
        if (pos == null) {
            player.put("state", "WAIT_MOVE");
            return;
        }
        String nodeKey = String.valueOf(pos.getIntValue("x") * 100 + pos.getIntValue("y"));
        boolean sky2 = isSky2Zone(currentZoneObj(cur));
        JSONObject state = skyZoneState(cur, zkey, true);
        JSONObject nodes = state.getJSONObject("nodes");
        JSONObject sn = nodes == null ? null : nodes.getJSONObject(nodeKey);
        int type = sn == null ? 0 : sn.getIntValue("type");
        player.put("pending", new JSONArray());
        if (type == 1) {
            // ORIGIN 起点：无场景，可直接继续探索
            player.put("state", "WAIT_MOVE");
            return;
        }
        if (type == 2 || type == 512) {
            // BATTLE(2) / BATTLE_HARD(512)：等客户端调 moveAndBattleStart
            JSONObject z = currentZoneObj(cur);
            JSONObject mn = z == null || z.getJSONObject("nodes") == null ? null : z.getJSONObject("nodes").getJSONObject(nodeKey);
            if (mn != null && (mn.getString("stage") == null || mn.getString("stage").isEmpty())) {
                String st = skyStageFor(cur, nodeKey);
                if (st != null) {
                    mn.put("stage", st);
                }
            }
            player.put("state", "WAIT_MOVE");
            return;
        }
        if (type == 32) {
            // SHOP 易与：走商店交互
            JSONArray arr = buildShopPending(cur);
            if (arr != null && !arr.isEmpty()) {
                JSONObject pend = arr.getJSONObject(0);
                JSONObject content = pend.getJSONObject("content");
                if (content != null) {
                    JSONObject shop = content.getJSONObject("shop");
                    if (shop != null) {
                        content.remove("shop");
                        content.put("battleShop", shop);
                        shop.put("id", "zonesky_1_shop_" + nodeKey);
                        shop.put("canBattle", false);
                        shop.put("hasBoss", true);
                        shop.put("refreshCnt", 3);
                        shop.put("refreshCost", 1);
                        shop.put("showRefresh", false);
                        shop.put("refreshMethod", "direct");
                        shop.put("recycleCount", -1);
                        JSONObject bank = shop.getJSONObject("bank");
                        if (bank != null) {
                            bank.put("open", false);
                            bank.put("canPut", false);
                            bank.put("canWithdraw", false);
                            bank.put("cost", 0);
                            bank.put("withdrawLimit", 0);
                        }
                        // 官服 077-19 实证：岁兽残识·易与以「目标生命」为价（priceId=rogue_5_hp，1~5 生命）；
                        // 岁兽残识（sky1）第一个易与以 5 生命原价出售【无封长盒】final_5（ED4 入卷前置）。
                        JSONArray sg = shop.getJSONArray("goods");
                        if (sg != null) {
                            JSONObject recSky = cur.getJSONObject("record");
                            if (recSky == null) {
                                recSky = new JSONObject(true);
                                cur.put("record", recSky);
                            }
                            boolean firstSkyShop = !sky2 && !recSky.getBooleanValue("_r5FirstSkyShop");
                            for (int gi = 0; gi < sg.size(); gi++) {
                                JSONObject gg = sg.getJSONObject(gi);
                                int rawP = Math.max(1, gg.getIntValue("priceCount"));
                                int hpP = Math.max(1, Math.min(5, (rawP + 1) / 2));
                                gg.put("priceId", "rogue_5_hp");
                                gg.put("priceCount", hpP);
                                gg.put("origCost", hpP);
                                gg.put("displayPriceChg", false);
                            }
                            if (firstSkyShop) {
                                JSONObject box = new JSONObject(true);
                                box.put("index", "0");
                                box.put("itemId", "rogue_5_relic_final_5");
                                box.put("count", 1);
                                box.put("priceId", "rogue_5_hp");
                                box.put("priceCount", 5);
                                box.put("origCost", 5);
                                box.put("displayPriceChg", false);
                                box.put("_retainDiscount", 1);
                                JSONArray ng = new JSONArray();
                                ng.add(box);
                                for (int gi = 0; gi < sg.size() && ng.size() < 6; gi++) {
                                    ng.add(sg.getJSONObject(gi));
                                }
                                for (int gi = 0; gi < ng.size(); gi++) {
                                    ng.getJSONObject(gi).put("index", String.valueOf(gi));
                                }
                                shop.put("goods", ng);
                                recSky.put("_r5FirstSkyShop", true);
                                ArknightsApplication.LOGGER.info("[rlv2] 岁兽残识首个易与：上架【无封长盒】final_5（5 目标生命）");
                            }
                        }
                    }
                }
                pend.put("type", "BATTLE_SHOP");
                player.put("pending", arr);
                player.put("state", "PENDING");
                return;
            }
            player.put("state", "WAIT_MOVE");
            return;
        }
        String sid = null;
        if (type == 8) {
            // INCIDENT 传说（spring/res6 两套传说事件）
            sid = "scene_ro5_spring_enter";
        } else if (type == 16) {
            // TREASURE 拾遗
            sid = "scene_ro5_trash5_enter";
        } else if (type == 128) {
            // ENTERTAINMENT 常乐
            sid = "scene_ro5_ent1_enter";
        } else if (type == 64) {
            // SACRIFICE 筹谋
            sid = "scene_ro5_swpp_enter";
        } else if (type == 256) {
            // MARKET 故肆
            sid = "scene_ro5_marketsp_enter";
        } else if (type == 4) {
            // TRIAL_GATE 杂疑：今昔境用 lokksp（入卷/收藏品）；是非境用 lokk24/53
            sid = sky2 ? "scene_ro5_lokksp_enter"
                    : ("204".equals(nodeKey) ? "scene_ro5_lokk53_enter" : "scene_ro5_lokk24_enter");
        }
        if (sid != null) {
            JSONArray scene = buildSceneById(cur, sid);
            if (scene == null) {
                scene = buildSceneByPrefix(cur, sid);
            }
            if (scene != null) {
                player.put("pending", scene);
                player.put("state", "PENDING");
                return;
            }
            ArknightsApplication.LOGGER.warn("[rlv2] 岁兽残识场景构建失败: node={} type={} scene={}", nodeKey, type, sid);
        }
        player.put("state", "WAIT_MOVE");
    }

    /**
     * 完成天空节点（离开场景/商店/战斗奖励后）：set state、ap-1、揭示 prev∪next 邻格；
     * 泉（type8）/ap=0/提前离开 → 返回进入层入口坐标（入口是层出口则直接进下一层），并推 DRAW_COPPER。
     * @return true=已离开天空层（调用方需输出 pushMessage rlv2LeaveSkyZone）
     */
    private static boolean completeSkyNode(JSONObject userData, JSONObject cur, String reason, String choice) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        int zkey = cursor.getIntValue("zone");
        JSONObject z = currentZoneObj(cur);
        if (!isSkyZone(z)) {
            return false;
        }
        JSONObject state = skyZoneState(cur, zkey, false);
        JSONObject pos = cursor.getJSONObject("position");
        if (state == null || pos == null) {
            return false;
        }
        String nodeKey = String.valueOf(pos.getIntValue("x") * 100 + pos.getIntValue("y"));
        JSONObject nodes = state.getJSONObject("nodes");
        JSONObject sn = nodes == null ? null : nodes.getJSONObject(nodeKey);
        int type = sn == null ? 0 : sn.getIntValue("type");
        if (sn != null) {
            // SHOP 易与(32)/SACRIFICE 筹谋(64)/ENTERTAINMENT 常乐(128)/MARKET 故肆(256) 永久开放（state=2）
            sn.put("state", (type == 32 || type == 64 || type == 128 || type == 256) ? 2 : 3);
        }
        int ap = state.getIntValue("ap");
        // 官服实证：choice_ro5_lokk24_2 直接结束场景不扣 ap；今昔境杂疑「离开」choice_ro5_lokksp_2 同理不扣
        boolean noApCost = "choice_ro5_lokk24_2".equals(choice) || "choice_ro5_lokksp_2".equals(choice);
        if (!noApCost && ap > 0) {
            ap--;
        }
        state.put("ap", ap);
        skyRevealNeighbors(cur, zkey, nodeKey);
        boolean sky2Now = isSky2Zone(z);
        // 官方枚举 8=INCIDENT 传说（没有泉节点）：返回只靠烛火耗尽或主动离开
        boolean isSpring = false;
        boolean returnNow = "leave".equals(reason) || isSpring || ap <= 0;
        if (!returnNow) {
            player.put("pending", new JSONArray());
            player.put("state", "WAIT_MOVE");
            return false;
        }
        int entryZone = state.getIntValue("_entryZone");
        if (entryZone < 1000) {
            entryZone = 1000;
        }
        JSONObject entryPos = state.getJSONObject("_entryPos");
        boolean entryIsExit = state.getBooleanValue("_entryIsExit");
        cursor.put("zone", entryZone);
        cursor.put("position", entryPos == null ? null : JSONObject.parseObject(entryPos.toJSONString()));
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        if (entryIsExit) {
            String th = cur.getJSONObject("game").getString("theme");
            ArknightsApplication.LOGGER.info("[rlv2] 岁兽残识返回：入口是层出口 → 推进下一层");
            advanceLinearExit(userData, cur, th, "skyReturn");
        } else if (!sky2Now) {
            // 是非境返回时推 DRAW_COPPER；今昔境（古今交汇）不推铜钱
            pushDrawCopperPending(cur, null);
        }
        ArknightsApplication.LOGGER.info("[rlv2] 离开岁兽残识：返回 zone={} pos={}（ap={}，reason={}）",
                entryZone, entryPos, ap, reason);
        return true;
    }

    private static JSONArray skyLeavePushMessage() {
        JSONObject pm = new JSONObject(true);
        pm.put("path", "rlv2LeaveSkyZone");
        pm.put("payload", new JSONObject(true));
        JSONArray arr = new JSONArray();
        arr.add(pm);
        return arr;
    }

    // ───────────────────── 2026-12-20 rogue_2 绀碧摇篮（zone_7 侧层，误入奇境「瞥视」）─────────────────────

    private static boolean isR2SideZone(JSONObject cur) {
        JSONObject z = currentZoneObj(cur);
        return z != null && "zone_7".equals(z.getString("id"));
    }

    /** 误入奇境 TELEPORT → 进入绀碧摇篮侧层（zone_7，动态 index；通关后返回进入时的区域/节点） */
    private static boolean enterR2SideZone(JSONObject cur) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject tpl = com.hypergryph.arknights.core.function.RogueMapGen.cleanTemplate("rogue_2", "zone_7");
        if (tpl == null) {
            return false;
        }
        int index = 1000 + zones.size();
        while (zones.containsKey(String.valueOf(index))) {
            index++;
        }
        tpl.put("index", index);
        tpl.put("id", "zone_7");
        if (tpl.getJSONArray("variation") == null) {
            tpl.put("variation", new JSONArray());
        }
        zones.put(String.valueOf(index), tpl);
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null) {
            rec = new JSONObject(true);
            cur.put("record", rec);
        }
        rec.put("spPrevZone", cursor.getIntValue("zone"));
        rec.put("spPrevPos", cursor.getJSONObject("position") == null ? null
                : JSONObject.parseObject(cursor.getJSONObject("position").toJSONString()));
        cursor.put("zone", index);
        cursor.put("position", null);
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        ArknightsApplication.LOGGER.info("[rlv2] 进入绀碧摇篮侧层 zone_7 index={} 返回点 zone={} pos={}",
                index, rec.get("spPrevZone"), rec.get("spPrevPos"));
        return true;
    }

    /** 绀碧摇篮 BOSS 通关：返回进入误入奇境时的区域与节点位置（PRTS：通过该层后返回原区域） */
    private static boolean returnFromR2Side(JSONObject cur) {
        if (!isR2SideZone(cur)) {
            return false;
        }
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null || !rec.containsKey("spPrevZone")) {
            return false;
        }
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", rec.getIntValue("spPrevZone"));
        JSONObject prev = rec.getJSONObject("spPrevPos");
        cursor.put("position", prev == null ? null : JSONObject.parseObject(prev.toJSONString()));
        rec.remove("spPrevZone");
        rec.remove("spPrevPos");
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        ArknightsApplication.LOGGER.info("[rlv2] 绀碧摇篮通关 → 返回 zone={} pos={}",
                cursor.getIntValue("zone"), cursor.get("position"));
        return true;
    }

    // ───────────────────── 2026-12-20 rogue_3 深埋迷境（zone_s_* 侧层，树篱之途）─────────────────────

    private static boolean isR3SideZone(JSONObject cur) {
        JSONObject z = currentZoneObj(cur);
        return z != null && z.getString("id") != null && z.getString("id").startsWith("zone_s_");
    }

    /** 树篱之途 TELEPORT（消耗1抗干扰）→ 深埋迷境侧层（PRTS 排布①–⑧推演，按 seed 取一种；通关返回原区域/节点） */
    private static boolean enterR3SideZone(JSONObject cur) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject game = cur.getJSONObject("game");
        String seed = String.valueOf(game == null ? "" : game.get("seed")) + ":r3side:" + zones.size();
        JSONObject tpl = com.hypergryph.arknights.core.function.RogueMapGen.generateR3DeepForest(seed);
        if (tpl == null) {
            tpl = com.hypergryph.arknights.core.function.RogueMapGen.cleanTemplate("rogue_3", "zone_s_3_2a_6");
        }
        if (tpl == null) {
            return false;
        }
        com.hypergryph.arknights.core.function.RogueMapGen.normalizeLinearZone(tpl, "rogue_3", 0);
        int index = 1000 + zones.size();
        while (zones.containsKey(String.valueOf(index))) {
            index++;
        }
        tpl.put("index", index);
        if (tpl.getJSONArray("variation") == null) {
            tpl.put("variation", new JSONArray());
        }
        zones.put(String.valueOf(index), tpl);
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null) {
            rec = new JSONObject(true);
            cur.put("record", rec);
        }
        rec.put("spPrevZone", cursor.getIntValue("zone"));
        rec.put("spPrevPos", cursor.getJSONObject("position") == null ? null
                : JSONObject.parseObject(cursor.getJSONObject("position").toJSONString()));
        cursor.put("zone", index);
        cursor.put("position", null);
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        // PRTS：树上就不能走吗？→ 消耗 1 抗干扰指数（module.vision.value）进入深埋迷境
        JSONObject modR3 = cur.getJSONObject("module");
        JSONObject visR3 = modR3 == null ? null : modR3.getJSONObject("vision");
        if (visR3 != null) {
            visR3.put("value", Math.max(0, visR3.getIntValue("value") - 1));
        }
        ArknightsApplication.LOGGER.info("[rlv2] 进入深埋迷境侧层 {} index={} 返回点 zone={} pos={}",
                tpl.getString("id"), index, rec.get("spPrevZone"), rec.get("spPrevPos"));
        return true;
    }

    /** 深埋迷境走到出口（type16 zone_end）→ 返回树篱之途节点（PRTS：通过该层返回进入时的区域） */
    private static boolean returnFromR3Side(JSONObject cur) {
        if (!isR3SideZone(cur)) {
            return false;
        }
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null || !rec.containsKey("spPrevZone")) {
            return false;
        }
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", rec.getIntValue("spPrevZone"));
        JSONObject prev = rec.getJSONObject("spPrevPos");
        cursor.put("position", prev == null ? null : JSONObject.parseObject(prev.toJSONString()));
        rec.remove("spPrevZone");
        rec.remove("spPrevPos");
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        ArknightsApplication.LOGGER.info("[rlv2] 深埋迷境通关 → 返回 zone={} pos={}",
                cursor.getIntValue("zone"), cursor.get("position"));
        return true;
    }

    // ───────────────────── 2026-12-20 rogue_4 诡谲断章（zone_portal_* 侧层）─────────────────────

    private static boolean isR4SideZone(JSONObject cur) {
        JSONObject z = currentZoneObj(cur);
        String id = z == null ? null : z.getString("id");
        return id != null && (id.startsWith("zone_portal_normal_") || "zone_portal_travel_1".equals(id));
    }

    /**
     * r4 诡谲断章侧层：按 PRTS 固定排布 ①–④（普通「思维边界」/变幻之城）或 special=时光凯旋
     * （待诉说的真相：2紧急作战→2命运所指「扣响异音」→险路恶敌「时光凯旋」）。
     * 通关后返回进入时的节点位置（PRTS：通过该层后返回进入该层时所在节点的位置）。
     */
    private static boolean enterR4SideZone(JSONObject cur, boolean special) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject game = cur.getJSONObject("game");
        String seed = String.valueOf(game == null ? "" : game.get("seed")) + ":r4portal:" + zones.size();
        JSONObject tpl = com.hypergryph.arknights.core.function.RogueMapGen.generateR4Portal(seed, special);
        if (tpl == null) {
            return false;
        }
        int index = 1000 + zones.size();
        while (zones.containsKey(String.valueOf(index))) {
            index++;
        }
        tpl.put("index", index);
        if (tpl.getJSONArray("variation") == null) {
            tpl.put("variation", new JSONArray());
        }
        zones.put(String.valueOf(index), tpl);
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null) {
            rec = new JSONObject(true);
            cur.put("record", rec);
        }
        rec.put("spPrevZone", cursor.getIntValue("zone"));
        rec.put("spPrevPos", cursor.getJSONObject("position") == null ? null
                : JSONObject.parseObject(cursor.getJSONObject("position").toJSONString()));
        cursor.put("zone", index);
        cursor.put("position", null);
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        ArknightsApplication.LOGGER.info("[rlv2] 进入诡谲断章{} {} index={} 返回点 zone={} pos={}",
                special ? "(时光凯旋)" : "", tpl.getString("id"), index, rec.get("spPrevZone"), rec.get("spPrevPos"));
        return true;
    }

    /** 诡谲断章通关（BOSS/紧急作战/事件出口）→ 返回进入时所在节点 */
    private static boolean returnFromR4Side(JSONObject cur) {
        if (!isR4SideZone(cur)) {
            return false;
        }
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null || !rec.containsKey("spPrevZone")) {
            return false;
        }
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", rec.getIntValue("spPrevZone"));
        JSONObject prev = rec.getJSONObject("spPrevPos");
        cursor.put("position", prev == null ? null : JSONObject.parseObject(prev.toJSONString()));
        rec.remove("spPrevZone");
        rec.remove("spPrevPos");
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        ArknightsApplication.LOGGER.info("[rlv2] 诡谲断章通关 → 返回 zone={} pos={}",
                cursor.getIntValue("zone"), cursor.get("position"));
        return true;
    }

    private static void removePending(JSONObject cur, String type) {
        JSONObject player = cur.getJSONObject("player");
        JSONArray pending = player.getJSONArray("pending");
        if (pending == null) {
            return;
        }
        for (int i = 0; i < pending.size(); i++) {
            if (type.equals(pending.getJSONObject(i).getString("type"))) {
                pending.remove(i);
                return;
            }
        }
    }

    // ───────────────────────────── createGame ─────────────────────────────

    @PostMapping(value = {"/createGame"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject createGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        String theme = body == null || body.getString("theme") == null ? "rogue_1" : body.getString("theme");
        String mode = body == null || body.getString("mode") == null ? "EASY" : body.getString("mode");
        int modeGrade = body == null ? 0 : body.getIntValue("modeGrade");
        String predefinedId = body == null ? null : body.getString("predefinedId");
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /rlv2/createGame theme=" + theme
                + " mode=" + mode + " grade=" + modeGrade);

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject rl = userData.getJSONObject("rlv2");

            if (themeDetails(theme) == null) {
                return bad("未知的集成战略主题: " + theme, 1);
            }
            JSONObject cfg = initConfig(theme, mode, modeGrade);
            if (cfg == null) {
                return bad("该难度没有初始配置: " + mode + "/" + modeGrade, 1);
            }

            JSONObject cur = Rlv2Helper.emptyCurrent();
            JSONObject player = cur.getJSONObject("player");
            player.put("state", "INIT");

            JSONObject prop = player.getJSONObject("property");
            prop.put("level", 1);
            prop.put("maxLevel", 10);
            prop.put("exp", 0);
            JSONObject hp = new JSONObject(true);
            hp.put("current", cfg.getIntValue("initialHp"));
            hp.put("max", cfg.getIntValue("initialMaxHp"));
            prop.put("hp", hp);
            prop.put("gold", cfg.getIntValue("initialGold"));
            prop.put("shield", cfg.getIntValue("initialShield"));
            prop.put("capacity", cfg.getIntValue("initialSquadCapacity"));
            JSONObject pop = new JSONObject(true);
            pop.put("cost", 0);
            pop.put("max", cfg.getIntValue("initialPopulation"));
            prop.put("population", pop);
            prop.put("conPerfectBattle", 0);
            // 官方 createGame 就带 hpShowState（缺了客户端血量条不显示）
            prop.put("hpShowState", "NORMAL");

            JSONObject game = cur.getJSONObject("game");
            game.put("mode", mode);
            game.put("predefined", predefinedId);
            game.put("theme", theme);
            // 种子：<20 位 base62>,<theme>,<grade>；同一 seed 生成同一张图
            game.put("seed", com.hypergryph.arknights.core.function.RogueMapGen.makeSeed(theme, modeGrade));
            JSONObject gameOuter = new JSONObject(true);
            gameOuter.put("support", false);
            gameOuter.put("legacy", new JSONArray());
            game.put("outer", gameOuter);
            game.put("start", ArknightsApplication.getTimestamp());
            game.put("modeGrade", modeGrade);
            game.put("equivalentGrade", modeGrade);

            cur.getJSONObject("troop").put("expeditionDetails", new JSONObject(true));
            cur.getJSONObject("inventory").put("exploreTool", new JSONObject(true));

            // 跨局银行余额初始化：从 outer.<theme>.bank.current 读取并同步到局内状态
            JSONObject themeOuterInit = Rlv2Helper.outerTheme(userData, theme);
            int initBankGold = 0;
            if (themeOuterInit != null && themeOuterInit.getJSONObject("bank") != null) {
                initBankGold = Math.max(0, themeOuterInit.getJSONObject("bank").getIntValue("current"));
            }
            JSONObject playerStatusInit = player.getJSONObject("status");
            if (playerStatusInit == null) {
                playerStatusInit = new JSONObject(true);
                player.put("status", playerStatusInit);
            }
            playerStatusInit.put("bankPut", initBankGold);
            JSONObject curStatusInit = new JSONObject(true);
            curStatusInit.put("bankPut", initBankGold);
            cur.put("status", curStatusInit);

            JSONArray pending = new JSONArray();

            // 初始化步骤链（官服抓包归纳：顺序与总步数都随主题/模式变化）
            //   月度小队：TEAM → [MODE_RELIC] → RELIC → RECRUIT
            //   挑战模式：[MODE_RELIC] → RELIC → [EXPLORE_TOOL] → RECRUIT_SET → RECRUIT
            //   常规/简单：[MODE_RELIC] → RELIC → SUPPORT → [EXPLORE_TOOL] → RECRUIT_SET → RECRUIT
            // 每个 step 统一编号 [i+1, n]，index = e_i（官服 022_02 水月 EASY / 006_00 萨米 CHALLENGE 实测）
            java.util.List<JSONObject> chain = new java.util.ArrayList<>();

            if ("MONTH_TEAM".equals(mode) && predefinedId != null && !predefinedId.isEmpty()) {
                JSONObject teamPend = buildInitTeamPending(theme, predefinedId);
                if (teamPend != null) {
                    chain.add(teamPend);
                }
            }

            String modeRelicId = pickModeRelic(theme, mode);
            if (modeRelicId != null) {
                JSONObject p = new JSONObject(true);
                p.put("type", "GAME_INIT_MODE_RELIC");
                JSONObject initModeRelic = new JSONObject(true);
                JSONArray ids = new JSONArray();
                ids.add(modeRelicId);
                initModeRelic.put("items", ids);
                JSONObject content = new JSONObject(true);
                content.put("initModeRelic", initModeRelic);
                p.put("content", content);
                chain.add(p);
            }

            {
                // 开局变体收藏品：候选池 = details.<theme>.init[...] 的 initialBandRelic
                JSONObject p = new JSONObject(true);
                p.put("type", "GAME_INIT_RELIC");
                JSONObject initRelic = new JSONObject(true);
                JSONObject items = new JSONObject(true);
                JSONArray pool = cfg.getJSONArray("initialBandRelic");
                int idx = 0;
                if (pool != null) {
                    // 官方 createGame 只给 6 个候选（002_06 实测 items 数量=6），不是把池子全给
                    java.util.List<String> poolIds = new java.util.ArrayList<>();
                    for (int b = 0; b < pool.size(); b++) {
                        poolIds.add(pool.getString(b));
                    }
                    java.util.Collections.shuffle(poolIds, RANDOM);
                    int pick = Math.min(6, poolIds.size());
                    for (int b = 0; b < pick; b++) {
                        JSONObject one = new JSONObject(true);
                        one.put("id", poolIds.get(b));
                        one.put("count", 1);
                        items.put(String.valueOf(idx++), one);
                    }
                }
                if (idx == 0) {
                    JSONObject one = new JSONObject(true);
                    one.put("id", theme + "_band_1");
                    one.put("count", 1);
                    items.put("0", one);
                }
                initRelic.put("items", items);
                JSONObject content = new JSONObject(true);
                content.put("initRelic", initRelic);
                p.put("content", content);
                chain.add(p);
            }

            // 官方抓包（2026-11-06 002_06 / 003_xx）：rogue_5、rogue_6 的初始化链里没有「起始增益」
            //   rogue_6 NORMAL = MODE_RELIC[1,4] → RELIC[2,4] → RECRUIT_SET[3,4] → RECRUIT[4,4]
            //   rogue_5 NORMAL = RELIC[1,3] → RECRUIT_SET[2,3] → RECRUIT[3,3]
            boolean hasSupportStep = !"rogue_5".equals(theme) && !"rogue_6".equals(theme);
            if (hasSupportStep && !"CHALLENGE".equals(mode) && !"MONTH_TEAM".equals(mode)) {
                JSONObject supportPend = buildInitSupportPending(theme);
                if (supportPend != null) {
                    chain.add(supportPend);
                }
            }

            if (!exploreToolIds(theme).isEmpty()) {
                chain.add(buildInitExploreToolPending(theme, 0));
            }

            if (!"MONTH_TEAM".equals(mode)) {
                {
                    JSONObject p = new JSONObject(true);
                    p.put("type", "GAME_INIT_RECRUIT_SET");
                    JSONObject initRecruitSet = new JSONObject(true);
                    JSONArray option = cfg.getJSONArray("initialRecruitGroup");
                    if (option == null || option.isEmpty()) {
                        option = new JSONArray();
                        option.add("recruit_group_1");
                        option.add("recruit_group_2");
                        option.add("recruit_group_3");
                        option.add("recruit_group_random");
                    }
                    initRecruitSet.put("option", option);
                    JSONObject content = new JSONObject(true);
                    content.put("initRecruitSet", initRecruitSet);
                    p.put("content", content);
                    chain.add(p);
                }
                {
                    JSONObject p = new JSONObject(true);
                    p.put("type", "GAME_INIT_RECRUIT");
                    JSONObject initRecruit = new JSONObject(true);
                    initRecruit.put("tickets", new JSONArray());
                    initRecruit.put("showChar", new JSONArray());
                    // 官服：挑战模式 team = predefinedId，常规/简单为 null
                    initRecruit.put("team", "CHALLENGE".equals(mode) ? predefinedId : null);
                    JSONObject content = new JSONObject(true);
                    content.put("initRecruit", initRecruit);
                    p.put("content", content);
                    chain.add(p);
                }
            }

            int initTotal = chain.size();
            for (int ci = 0; ci < initTotal; ci++) {
                JSONObject p = chain.get(ci);
                p.put("index", "e_" + ci);
                JSONObject content = p.getJSONObject("content");
                if (content != null && !content.isEmpty()) {
                    String key = content.keySet().iterator().next();
                    JSONObject stepBody = content.getJSONObject(key);
                    if (stepBody != null) {
                        JSONArray step = new JSONArray();
                        step.add(ci + 1);
                        step.add(initTotal);
                        stepBody.put("step", step);
                    }
                }
                pending.add(p);
            }

            player.put("pending", pending);
            player.put("toEnding", defaultEnding(theme));

            // rogue_4（萨卡兹）：构想系统 module.fragment —— 开局给几枚碎片，
            // 让 alchemy（解读）/ rerollNode（重掷）有资源可用
            seedFragmentModule(cur, theme);
            seedDiceModule(cur, theme);
            seedScrapModule(cur, theme);
            seedSanModule(cur, theme);
            seedNodeUpgradeModule(cur, theme);
            seedWeatherModule(cur, theme);
            seedGridZoneModule(cur, theme);
            seedSkyModule(cur, theme);
            seedCopperModule(cur, theme);
            rl.put("current", cur);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
            if (themeOuter != null) {
                JSONObject record = themeOuter.getJSONObject("record");
                if (record == null) {
                    record = new JSONObject(true);
                    themeOuter.put("record", record);
                }
                record.put("last", ArknightsApplication.getTimestamp());
            }
            userDao.setUserData(uid, userData);

            JSONObject result = delta(cur);
            JSONObject outerOnly = new JSONObject(true);
            JSONObject themeOnly = new JSONObject(true);
            JSONObject recordOnly = new JSONObject(true);
            recordOnly.put("last", ArknightsApplication.getTimestamp());
            themeOnly.put("record", recordOnly);
            outerOnly.put(theme, themeOnly);
            result.getJSONObject("playerDataDelta").getJSONObject("modified").getJSONObject("rlv2")
                    .put("outer", outerOnly);
            return result;
        }
    }

    /**
     * 开局「模式收藏品」：官服只在部分模式下给一件（抓包实测）
     *   简单 EASY   → *_relic_grace_*（水月）/ *_relic_a*（傀影）
     *   挑战 CHALLENGE → *_relic_legacy_*
     *   月度 MONTH_TEAM → *_relic_m*
     *   常规 NORMAL → 多数不给（返回 null，客户端就不会多出一个空的初始道具步骤）
     */
    private static String pickModeRelic(String theme, String mode) {
        JSONObject details = themeDetails(theme);
        JSONObject relics = details == null ? null : details.getJSONObject("relics");
        if (relics == null || relics.isEmpty()) {
            return null;
        }
        // 简单难度「静音小队」是固定的初始收藏品（官服抓包：傀影 EASY = rogue_1_relic_a01，
        // 水月 EASY = rogue_2_relic_grace_52），不能随机挑，否则客户端显示成别的收藏品
        if ("EASY".equals(mode)) {
            if ("rogue_1".equals(theme) && relics.containsKey("rogue_1_relic_a01")) {
                return "rogue_1_relic_a01";
            }
            if ("rogue_2".equals(theme) && relics.containsKey("rogue_2_relic_grace_52")) {
                return "rogue_2_relic_grace_52";
            }
        }
        // 官服 B服 createGame 实测：黑流树海(rogue_6) 普通难度也有模式固定收藏品
        //   MODE_RELIC[1,5] → RELIC[2,5] → SUPPORT[3,5] → RECRUIT_SET[4,5] → RECRUIT[5,5]
        // 少了第一步客户端 wizard 少一步，会卡在招募/地图之前
        if ("rogue_6".equals(theme) && "NORMAL".equals(mode)
                && relics.containsKey("rogue_6_relic_fight_29")) {
            return "rogue_6_relic_fight_29";
        }
        if ("rogue_3".equals(theme) && "CHALLENGE".equals(mode)
                && relics.containsKey("rogue_3_relic_legacy_30")) {
            return "rogue_3_relic_legacy_30";
        }
        java.util.List<String> prefer = new java.util.ArrayList<>();
        if ("EASY".equals(mode)) {
            prefer.add("_relic_grace_");
            prefer.add("_relic_a");
        } else if ("CHALLENGE".equals(mode)) {
            prefer.add("_relic_legacy_");
            prefer.add("_relic_a");
        } else if ("MONTH_TEAM".equals(mode)) {
            prefer.add("_relic_m");
        } else {
            return null;
        }
        for (String pat : prefer) {
            java.util.List<String> hits = new java.util.ArrayList<>();
            for (String k : relics.keySet()) {
                if (k.contains(pat)) {
                    hits.add(k);
                }
            }
            if (!hits.isEmpty()) {
                return hits.get(RANDOM.nextInt(hits.size()));
            }
        }
        return null;
    }

    private static String firstInitRelic(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject relics = details == null ? null : details.getJSONObject("relics");
        if (relics == null) {
            return theme + "_relic_a01";
        }
        for (String k : relics.keySet()) {
            JSONObject r = relics.getJSONObject(k);
            if (r != null && "INIT".equals(r.getString("type"))) {
                String id = r.getString("id");
                if (id != null && !id.isEmpty()) {
                    return id;
                }
            }
        }
        for (String k : relics.keySet()) {
            JSONObject r = relics.getJSONObject(k);
            if (r != null && r.getString("id") != null) {
                return r.getString("id");
            }
        }
        return theme + "_relic_a01";
    }

    /**
     * 官服语义（2026-11-06 官服抓包实证，seed zone_1）：
     *   type=256 且**无 stage** → 客户端显示「未知的诡秘」（非战斗未定型）
     *   type=256 且**有 stage** → 客户端显示「未知的凶戾」（战斗未定型）
     *   type=1/2/4 已定型 → 直接显示「作战」
     *   268435456=空洞(白格,vis0) / 8388608=险路尽头(vis0)
     * 所以 256 是**占位**：玩家靠近时服务端才把它定成具体类型。
     * 这里每次同步都把「距 cursor 曼哈顿 ≤ 2」的 256 定型：
     *   战斗 55% → type 1/2 + stage，visibility=2（凶戾）
     *   其余 45% → 事件/商店类具体 type，visibility=1（诡秘）
     */
    private static void resolveFrontierNodes(JSONObject cur, String theme) {
        String themeStr = theme == null ? cur.getJSONObject("game").getString("theme") : theme;
        JSONObject details = themeDetails(themeStr);
        JSONObject zones = cur.getJSONObject("map") == null ? null
                : cur.getJSONObject("map").getJSONObject("zones");
        if (details == null || zones == null) {
            return;
        }
        String zid = String.valueOf(cur.getJSONObject("player").getJSONObject("cursor").getIntValue("zone"));
        JSONObject zone = zones.getJSONObject(zid);
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null) {
            return;
        }
        // 官服节点不带 realContent（041_13 实证：事件格 {type:32,visibility:0,fts}），
        // 之前我们写的 realContent.scene 会让客户端按内容渲染，内容结束后节点就空了 → 看起来「消失」
        // （已移除：不再剥离 realContent，官服事件格本来就带 scene）
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position");
        int cx = cursor.getIntValue("x");
        int cy = cursor.getIntValue("y");
        int level = currentLevel(cur);
        String prefix = themePrefix(themeStr);
        JSONObject stages = details.getJSONObject("stages");
        java.util.List<String> normalPool = new java.util.ArrayList<>();
        java.util.List<String> elitePool = new java.util.ArrayList<>();
        if (stages != null) {
            String np = prefix + "_n_" + level + "_";
            String ep = prefix + "_e_" + level + "_";
            for (String id : stages.keySet()) {
                if (id.startsWith(np)) {
                    normalPool.add(id);
                } else if (id.startsWith(ep)) {
                    elitePool.add(id);
                }
            }
        }
        java.util.Collections.sort(normalPool);
        java.util.Collections.sort(elitePool);
        java.util.List<String> eventPool = new java.util.ArrayList<>();
        String[] candidates = level > 1
                ? new String[]{"INCIDENT", "INCIDENT", "INCIDENT", "REST", "SHOP", "TREASURE", "ENTERTAINMENT",
                "WISH", "SACRIFICE", "BATTLE_SHOP", "EXPEDITION", "PORTAL"}
                : new String[]{"INCIDENT", "INCIDENT", "INCIDENT", "REST", "SHOP", "TREASURE", "ENTERTAINMENT",
                "WISH", "SACRIFICE", "BATTLE_SHOP"};
        for (String cand : candidates) {
            if (com.hypergryph.arknights.core.function.RogueMapGen.isAllowedNodeType(themeStr, cand)) {
                eventPool.add(cand);
            }
        }
        if (eventPool.isEmpty()) {
            eventPool.add("INCIDENT");
        }

        for (String nk : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(nk);
            if (n == null || n.getIntValue("type") != 256) {
                continue;
            }
            JSONObject pos = n.getJSONObject("pos");
            int d = Math.abs(pos.getIntValue("x") - cx) + Math.abs(pos.getIntValue("y") - cy);
            java.util.Random rnd = new java.util.Random(
                    (nk + ":" + level + ":" + themeStr).hashCode());
            boolean battle = n.getString("stage") != null && !n.getString("stage").isEmpty();
            if (!battle) {
                if (d > 1) {
                    continue;   // 只有紧邻一格才定型，避免每走一步刷一片图标
                }
                battle = rnd.nextDouble() < 0.55;
            }
            if (battle) {
                boolean elite = rnd.nextDouble() < 0.25;
                java.util.List<String> pool = elite && !elitePool.isEmpty() ? elitePool : normalPool;
                if (pool.isEmpty()) {
                    pool = elitePool.isEmpty() ? normalPool : elitePool;
                }
                if (!pool.isEmpty()) {
                    n.put("stage", pool.get(rnd.nextInt(pool.size())));
                }
                n.put("type", elite ? 2 : 1);
                n.put("visibility", 2);   // 战斗 → 「未知的凶戾」
            } else {
                String name = eventPool.get(rnd.nextInt(eventPool.size()));
                int bit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(themeStr, name);
                if (bit == 0) {
                    bit = 32;
                }
                n.put("type", bit);
                n.remove("stage");
                n.put("visibility", 1);   // 非战斗 → 「未知的诡秘」
            }
        }
    }

    /** 各主题「险路尽头/层出口」的节点位值（抓包实证） */
    private static int exitBitOf(String theme) {
        if (theme == null) {
            return 8388608;
        }
        switch (theme) {
            case "rogue_1":
                return 64;        // 傀影：猩红宝箱三选一（官服 z2 抓包实证）
            case "rogue_2":
                return 512;       // 水月：深蓝之树抉择（官服 z2 抓包实证）
            case "rogue_3":
                return 32768;     // 萨米：STORY（合法节点白名单）
            case "rogue_4":
                return 4;         // 沙洲遗楼：首领（官服 z3 抓包实证）
            case "rogue_5":
                return 1048576;
            case "rogue_6":
                return 8388608;
            default:
                return 8388608;
        }
    }

    private static boolean isZoneEndAt(JSONObject cur, JSONObject position) {
        if (position == null) {
            return false;
        }
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
        if (nodes == null) {
            return false;
        }
        int x = position.getIntValue("x");
        int y = position.getIntValue("y");
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            if (pos != null && pos.getIntValue("x") == x && pos.getIntValue("y") == y) {
                return n.getBooleanValue("zone_end");
            }
        }
        return false;
    }

    @PostMapping(value = {"/gridZone/readStepZero"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gridZoneReadStepZero(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONObject module = cur.getJSONObject("module");
            JSONObject grid = module == null ? null : module.getJSONObject("gridZone");
            if (grid != null) {
                grid.put("needConfirmStepZero", false);
            }
            JSONArray pend = new JSONArray();
            JSONObject one = new JSONObject(true);
            one.put("index", "e_9");
            String themeP = themeOf(cur);
            if ("rogue_6".equals(themeP)) {
                // r6 步数耗尽追猎：注入最右下方追猎战斗节点（官服实证 2141 011_23：L1 节点 503=(5,3)，
                // type=4 BATTLE_BOSS、zone_end=true、stage=ro6_c_1_c、fts 写入；cursor/trace 落到该点，推 BATTLE）
                JSONObject zP = currentZoneObj(cur);
                JSONObject nP = zP == null ? null : zP.getJSONObject("nodes");
                if (nP != null) {
                    int maxX = 0, maxY = 0;
                    for (String k : nP.keySet()) {
                        JSONObject nn = nP.getJSONObject(k);
                        JSONObject pp = nn == null ? null : nn.getJSONObject("pos");
                        if (pp != null) {
                            maxX = Math.max(maxX, pp.getIntValue("x"));
                            maxY = Math.max(maxY, pp.getIntValue("y"));
                        }
                    }
                    int lvP = currentLevel(cur);
                    String stageP = lvP <= 1 ? "ro6_c_1_c" : "ro6_c_" + lvP;
                    JSONObject detailsP = themeDetails("rogue_6");
                    JSONObject stagesP = detailsP == null ? null : detailsP.getJSONObject("stages");
                    if (stagesP != null && !stagesP.containsKey(stageP)) {
                        stageP = stagesP.containsKey("ro6_c_1_c") ? "ro6_c_1_c" : "ro6_c_1";
                    }
                    int px = maxX + 1, py = maxY + 1;
                    JSONObject nodeP = new JSONObject(true);
                    nodeP.put("index", String.valueOf(px * 100 + py));
                    JSONObject posP = new JSONObject(true);
                    posP.put("x", px);
                    posP.put("y", py);
                    nodeP.put("pos", posP);
                    nodeP.put("next", new JSONArray());
                    nodeP.put("type", 4);
                    nodeP.put("zone_end", true);
                    nodeP.put("stage", stageP);
                    nodeP.put("visibility", 0);
                    nodeP.put("fts", ArknightsApplication.getTimestamp());
                    nP.put(String.valueOf(px * 100 + py), nodeP);
                    JSONObject cursorP = player.getJSONObject("cursor");
                    cursorP.put("position", posP);
                    JSONArray traceP = player.getJSONArray("trace");
                    if (traceP == null) {
                        traceP = new JSONArray();
                        player.put("trace", traceP);
                    }
                    JSONObject trP = new JSONObject(true);
                    trP.put("zone", cursorP.getIntValue("zone"));
                    trP.put("position", posP);
                    traceP.add(trP);
                    JSONObject content = new JSONObject(true);
                    JSONObject battle = new JSONObject(true);
                    battle.put("state", 0);
                    content.put("battle", battle);
                    one.put("type", "BATTLE");
                    one.put("content", content);
                    pend.add(one);
                    seedGridZoneModule(cur, "rogue_6");
                    player.put("pending", pend);
                    player.put("state", "PENDING");
                    ArknightsApplication.LOGGER.info("[rlv2] 步数归零追猎：注入节点 {} stage={} → PENDING BATTLE",
                            px * 100 + py, stageP);
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    return delta(cur);
                }
            }
            String nodeType = nodeTypeNameAt(cur, player.getJSONObject("cursor").getJSONObject("position"));
            if (nodeType != null && nodeType.startsWith("BATTLE")) {
                JSONObject content = new JSONObject(true);
                JSONObject battle = new JSONObject(true);
                battle.put("state", 0);
                content.put("battle", battle);
                one.put("type", "BATTLE");
                one.put("content", content);
            } else {
                JSONObject content = new JSONObject(true);
                JSONObject battle = new JSONObject(true);
                battle.put("state", 0);
                content.put("battle", battle);
                one.put("type", "BATTLE");
                one.put("content", content);
            }
            pend.add(one);
            player.put("pending", pend);
            player.put("state", "PENDING");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/gridZone/emptyStep"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gridZoneEmptyStep(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject body,
                                       HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject module = cur.getJSONObject("module");
            JSONObject grid = module == null ? null : module.getJSONObject("gridZone");
            if (grid != null) {
                int remain = Math.max(0, grid.getIntValue("stepRemain") - 1);
                grid.put("stepRemain", remain);
                if (remain == 0) {
                    grid.put("needConfirmStepZero", true);
                }
            }
            cur.getJSONObject("player").put("state", "WAIT_MOVE");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    /** 载具可落点的节点类别判定（node 字段里的类别名 → 节点类型名） */
    private static boolean vehicleNodeCategoryOk(java.util.List<String> categories, String typeName, boolean empty) {
        if (categories == null || categories.isEmpty()) {
            return true;
        }
        if (categories.contains("ALL")) {
            return true;
        }
        if (empty) {
            return categories.contains("EMPTY");
        }
        if (typeName == null) {
            return false;
        }
        if (categories.contains(typeName)) {
            return true;
        }
        boolean battle = "BATTLE_NORMAL".equals(typeName) || "BATTLE_ELITE".equals(typeName)
                || "BATTLE_BOSS".equals(typeName) || "BATTLE_SAVAGE".equals(typeName);
        if (categories.contains("BATTLES") && battle) {
            return true;
        }
        if (categories.contains("EVENTS")) {
            return !battle && !"BATTLE_SHOP".equals(typeName) && !"SCRAP_SHOP".equals(typeName);
        }
        return false;
    }

    /**
     * 载具落点合法性：FULL_MAP 不限格数、FULL_ROW_COL 只同行列、RANGE 按 moveScrapRangeData 的 {row,col} 偏移表；
     * 再叠加 node 类别过滤（ALL / EVENTS / BATTLES / BATTLE_SHOP / SCRAP_SHOP / FINAL / EMPTY …）。
     * 返回 false = 这台载具去不了那个格子。
     */
    private static boolean vehicleTargetAllowed(JSONObject cur, JSONObject targetNode) {
        if (targetNode == null) {
            return false;
        }
        String theme = themeOf(cur);
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        JSONObject vehicle = scrap == null ? null : scrap.getJSONObject("activeVehicle");
        if (vehicle == null || vehicle.getBooleanValue("isWalk")) {
            return false;
        }
        String instId = vehicle.getString("instId");
        JSONObject inv = scrap.getJSONObject("inventory");
        JSONObject item = inv == null || instId == null ? null : inv.getJSONObject(instId);
        String scrapId = item == null ? null : item.getString("id");
        JSONObject mods = themeModules(theme);
        JSONObject scrapData = mods == null ? null : mods.getJSONObject("scrap");
        JSONObject moves = scrapData == null ? null : scrapData.getJSONObject("moveScrapData");
        JSONObject def = moves == null || scrapId == null ? null : moves.getJSONObject(scrapId);
        if (def == null) {
            // 未知载具：不额外限制（客户端自己会拦）
            return true;
        }
        JSONObject from = cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position");
        JSONObject to = targetNode.getJSONObject("pos");
        if (from == null || to == null) {
            return false;
        }
        int dx = to.getIntValue("x") - from.getIntValue("x");
        int dy = to.getIntValue("y") - from.getIntValue("y");
        String rangeType = def.getString("rangeType");
        boolean rangeOk = true;
        if ("FULL_MAP".equals(rangeType)) {
            rangeOk = true;
        } else if ("FULL_ROW_COL".equals(rangeType)) {
            rangeOk = dx == 0 || dy == 0;
        } else if ("RANGE".equals(rangeType)) {
            String rangeId = def.getString("range");
            JSONObject rangeData = scrapData == null ? null : scrapData.getJSONObject("moveScrapRangeData");
            JSONObject rdef = rangeData == null || rangeId == null ? null : rangeData.getJSONObject(rangeId);
            JSONArray grids = rdef == null ? null : rdef.getJSONArray("grids");
            if (grids == null) {
                rangeOk = true;
            } else {
                rangeOk = false;
                for (int i = 0; i < grids.size(); i++) {
                    JSONObject g = grids.getJSONObject(i);
                    if (g.getIntValue("col") == dx && g.getIntValue("row") == dy) {
                        rangeOk = true;
                        break;
                    }
                }
            }
        }
        if (!rangeOk) {
            return false;
        }
        // node 类别过滤
        java.util.List<String> categories = new java.util.ArrayList<>();
        JSONArray nodeArr = def.getJSONArray("node");
        if (nodeArr != null) {
            for (int i = 0; i < nodeArr.size(); i++) {
                categories.add(nodeArr.getString(i));
            }
        }
        int typeBit = targetNode.getIntValue("type");
        boolean empty = typeBit == 268435456;
        String typeName = empty ? null : nodeTypeNameAt(cur, to);
        return vehicleNodeCategoryOk(categories, typeName, empty);
    }

    private static int gridMoveCost(JSONObject cur, JSONObject targetNode) {
        String theme = themeOf(cur);
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        JSONObject vehicle = scrap == null ? null : scrap.getJSONObject("activeVehicle");
        boolean isWalk = vehicle == null || !vehicle.containsKey("isWalk") || vehicle.getBooleanValue("isWalk");
        if (!isWalk) {
            String instId = vehicle.getString("instId");
            JSONObject inv = scrap.getJSONObject("inventory");
            JSONObject item = inv == null || instId == null ? null : inv.getJSONObject(instId);
            int step = 1;
            if (item != null) {
                String scrapId = item.getString("id");
                step = scrapMoveStep(theme, scrapId);
                // 载具全免费（config.rogue.freeVehicle=true）：不计使用次数
                if (!freeRide(cur)) {
                    item.put("useCnt", item.getIntValue("useCnt") + 1);
                }
            }
            return Math.max(0, step);
        }
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject from = cursor.getJSONObject("position");
        JSONObject to = targetNode == null ? null : targetNode.getJSONObject("pos");
        if (from == null || to == null) {
            return 1;
        }
        int dx = Math.abs(from.getIntValue("x") - to.getIntValue("x"));
        int dy = Math.abs(from.getIntValue("y") - to.getIntValue("y"));
        return Math.max(1, dx + dy);
    }

    private static int scrapMoveStep(String theme, String scrapId) {
        JSONObject mods = themeModules(theme);
        JSONObject scrapData = mods == null ? null : mods.getJSONObject("scrap");
        JSONObject moves = scrapData == null ? null : scrapData.getJSONObject("moveScrapData");
        JSONObject def = moves == null || scrapId == null ? null : moves.getJSONObject(scrapId);
        return def == null ? 1 : def.getIntValue("step");
    }

    /**
     * 网格地图（rogue_6 黑流树海）模块同步：把 map.zones 里的节点镜像到
     * module.gridZone.zones.<zoneId>.nodes，并按「已访问 / 可前往 / 未知」写 state。
     * 官服结构：{zones:{zone_1:{nodes:{"0":{content:{},state:0|1|2,show:true,island:false}}}},
     *            stepRemain, needConfirmStepZero}
     * 之前只在 createGame 里同步过一次，那时 map.zones 还是空的 → 客户端拿不到网格数据，地图不渲染。
     */
    private static void seedGridZoneModule(JSONObject cur, String theme) {
        JSONObject mods = themeModules(theme);
        if (mods == null || mods.getJSONObject("gridZone") == null) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject old = module.getJSONObject("gridZone");
        JSONObject grid = new JSONObject(true);
        JSONObject gridZones = new JSONObject(true);

        JSONObject map = cur.getJSONObject("map");
        JSONObject mapZones = map == null ? null : map.getJSONObject("zones");
        JSONObject cursorPos = cur.getJSONObject("player") == null
                || cur.getJSONObject("player").getJSONObject("cursor") == null ? null
                : cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position");
        int curX = cursorPos == null ? Integer.MIN_VALUE : cursorPos.getIntValue("x");
        int curY = cursorPos == null ? Integer.MIN_VALUE : cursorPos.getIntValue("y");

        if (mapZones != null) {
            for (String zk : mapZones.keySet()) {
                JSONObject src = mapZones.getJSONObject(zk);
                if (src == null) {
                    continue;
                }
                JSONObject nodes = src.getJSONObject("nodes");
                JSONObject gNodes = new JSONObject(true);
                java.util.Set<String> visited = new java.util.HashSet<>();
                java.util.Set<String> reachable = new java.util.HashSet<>();
                if (nodes != null) {
                    // 已访问：有 fts 或正好是当前坐标
                    for (String nk : nodes.keySet()) {
                        JSONObject n = nodes.getJSONObject(nk);
                        if (n == null) {
                            continue;
                        }
                        boolean isVisited = n.containsKey("fts");
                        JSONObject pos = n.getJSONObject("pos");
                        if (pos != null && pos.getIntValue("x") == curX && pos.getIntValue("y") == curY) {
                            isVisited = true;
                        }
                        if (isVisited) {
                            visited.add(nk);
                            JSONArray next = n.getJSONArray("next");
                            if (next != null) {
                                for (int i = 0; i < next.size(); i++) {
                                    JSONObject np = next.getJSONObject(i);
                                    reachable.add(np.getIntValue("x") + "," + np.getIntValue("y"));
                                }
                            }
                        }
                    }
                        // 官服：state 2=已走访，1=已揭示未走访，0=未知
                        // 之前这里从不更新（只有 EMPTY 写 2）→ 走一步后相邻格仍是「未揭示」，
                        // 客户端显示成「诡秘的预感」且点不动，事件自然不触发
                        java.util.Set<String> visitedXY = new java.util.HashSet<>();
                        JSONArray traceArr = cur.getJSONObject("player").getJSONArray("trace");
                        if (traceArr != null) {
                            for (int ti = 0; ti < traceArr.size(); ti++) {
                                JSONObject t = traceArr.getJSONObject(ti);
                                JSONObject tp = t == null ? null : t.getJSONObject("position");
                                if (tp != null) {
                                    visitedXY.add(tp.getIntValue("x") + "," + tp.getIntValue("y"));
                                }
                            }
                        }
                        if (cursorPos != null) {
                            visitedXY.add(cursorPos.getIntValue("x") + "," + cursorPos.getIntValue("y"));
                        }
                        java.util.Set<String> nearXY = new java.util.HashSet<>();
                        for (String v : visitedXY) {
                            String[] xy = v.split(",");
                            int vx = Integer.parseInt(xy[0]);
                            int vy = Integer.parseInt(xy[1]);
                            // 揭示半径 2（曼哈顿），官方开局就能看到前方一片而不是只有紧邻一格
                            for (int dx = -2; dx <= 2; dx++) {
                                for (int dy = -2; dy <= 2; dy++) {
                                    if (Math.abs(dx) + Math.abs(dy) <= 2) {
                                        nearXY.add((vx + dx) + "," + (vy + dy));
                                    }
                                }
                            }
                        }
                        for (String nk : nodes.keySet()) {
                            JSONObject n = nodes.getJSONObject(nk);
                            JSONObject npos = n == null ? null : n.getJSONObject("pos");
                            int px = npos == null ? Integer.MIN_VALUE : npos.getIntValue("x");
                            int py = npos == null ? Integer.MIN_VALUE : npos.getIntValue("y");
                            String xy = px + "," + py;
                            boolean isVisitedNow = visitedXY.contains(xy);
                            boolean isNearNow = nearXY.contains(xy);
                            // EMPTY 是「空洞格」：官服里它 state 恒为 2、visibility 恒为 0（不渲染成节点）。
                            // 之前给相邻 EMPTY 写 state=1 → 客户端把它当普通节点画，就是一个白色空白方块！
                            boolean isEmptyNode = n != null && n.getIntValue("type") == 268435456;
                            // 揭示必须是「只增不减」的：官方 visibility 一旦揭示就永久保留。
                            // 之前每次移动都从 trace 重算并写回 0 → 走一步后原先揭示的格子又变回「未揭示」，
                            // 地图看起来像被改写了（这就是「刚走一步地图就变了」的逻辑 bug）
                            int oldState = old != null && old.getJSONObject("zones") != null
                                    && old.getJSONObject("zones").getJSONObject(src.getString("id")) != null
                                    && old.getJSONObject("zones").getJSONObject(src.getString("id"))
                                            .getJSONObject("nodes") != null
                                    && old.getJSONObject("zones").getJSONObject(src.getString("id"))
                                            .getJSONObject("nodes").getJSONObject(nk) != null
                                    ? old.getJSONObject("zones").getJSONObject(src.getString("id"))
                                            .getJSONObject("nodes").getJSONObject(nk).getIntValue("state")
                                    : 0;
                            // 官服实证（041_13）：玩家**正站着**的格 state 仍是 0；只有离开过的格才变 2。
                            // 之前一下脚就写 2 → 客户端把图标当「已消耗」收掉，看起来「一点就消失」
                            boolean standingHere = cursorPos != null
                                    && cursorPos.getIntValue("x") == px && cursorPos.getIntValue("y") == py;
                            // 只给空洞写 2（官服空洞就是 state=2）。
                            // 走访过的普通格**保持 0**：我们的客户端在 state=2 时会把图标收掉（看起来「一离开就消失」），
                            // 官服虽然写 2 但它的 UI 是「变暗」而不是隐藏，这里先保证不消失。
                            // 官服：gz.state=2 只在「退出选项」后出现（041_12），不能由 fts 推（fts 踏入就写，041_10 时 state 仍 0）
                            boolean gzDone = n != null && n.getIntValue("gzDone") > 0;
                            // 官服实证：DOOR 曲折密道 gz.state 恒为 1（不完成、可重复使用）
                            boolean isDoorNode = n != null && n.getIntValue("type") == 4194304;
                            int newState = isDoorNode ? 1 : ((isEmptyNode || gzDone) ? 2 : 0);
                            JSONObject gNode = new JSONObject(true);
                            // 保留上一份 gridZone 里该节点的 content（商店 goods 必须留着，否则商品消失）
                            JSONObject prevContent = null;
                            if (old != null && old.getJSONObject("zones") != null) {
                                JSONObject oz = old.getJSONObject("zones").getJSONObject(src.getString("id"));
                                if (oz != null && oz.getJSONObject("nodes") != null
                                        && oz.getJSONObject("nodes").getJSONObject(nk) != null) {
                                    prevContent = oz.getJSONObject("nodes").getJSONObject(nk)
                                            .getJSONObject("content");
                                }
                            }
                            if (isEmptyNode) {
                                gNode.put("content", new JSONObject(true));
                                gNode.put("state", 2);
                            } else {
                                gNode.put("content", prevContent == null ? new JSONObject(true) : prevContent);
                                // 官服：有内容的已走访格 state=1（商店），没内容的已走访格 state=2
                                boolean hasContent = prevContent != null && !prevContent.isEmpty();
                                gNode.put("state", hasContent && newState == 2 ? 1 : Math.max(oldState, newState));
                            }
                            gNode.put("show", true);
                            gNode.put("island", false);
                            gNodes.put(nk, gNode);
                            if (n != null) {
                                // 官服语义（抓包 035 实证）：
                                //   visibility=0 → 完全揭示（险路尽头/作战/空洞都显示本体图标）
                                //   visibility=1 → 未知的诡秘   visibility=2 → 未知的凶戾
                                // 白块防线：EMPTY 恒 visibility=0；UNKNOWN=256 恒保持 visibility=1|2
                                int typeNow = n.getIntValue("type");
                                int curVis = n.getIntValue("visibility");
                                int vis;
                                if (isEmptyNode || typeNow == 8388608 || typeNow == 16777216) {
                                    vis = 0;                       // 空洞/出口：本体
                                } else if (typeNow == 256) {
                                    vis = (curVis == 1 || curVis == 2) ? curVis : 2;   // 未定型占位：必须 1 或 2
                                } else if (isVisitedNow) {
                                    vis = curVis;                  // 踩上去不改 visibility（改了图标会「消失」）
                                } else {
                                    vis = curVis;                  // 已定型但没走过：保持原值（别每步刷）
                                }
                                n.put("visibility", vis);
                            }
                        }
                    }
                JSONObject gz = new JSONObject(true);
                gz.put("nodes", gNodes);
                gridZones.put(src.getString("id") == null ? ("zone_" + zk) : src.getString("id"), gz);
            }
        }

        grid.put("zones", gridZones);
        boolean noZone = mapZones == null || mapZones.isEmpty();
        grid.put("stepRemain", noZone ? 0
                : (old == null || old.getIntValue("stepRemain") <= 0 ? 5 : old.getIntValue("stepRemain")));
        grid.put("needConfirmStepZero", old != null && old.getBooleanValue("needConfirmStepZero"));
        module.put("gridZone", grid);
        // 每次同步顺手补齐节点 realContent（幂等：已有的不动），保证同一节点的事件固定
        ensureBattleStages(cur, theme);
        // 不再每步提前定型：占位格只在「被点进」时定型（见 resolveClickedPlaceholder）
        // resolveFrontierNodes(cur, theme);
        ArknightsApplication.LOGGER.info("[rlv2] 同步网格地图模块（theme={}，zones={}，节点={}）", theme,
                gridZones.size(), countGridNodes(gridZones));
    }

    private static int countGridNodes(JSONObject gridZones) {
        int n = 0;
        for (String k : gridZones.keySet()) {
            JSONObject z = gridZones.getJSONObject(k);
            JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
            n += nodes == null ? 0 : nodes.size();
        }
        return n;
    }

    @PostMapping(value = {"/upgradeNode"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject upgradeNode(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = themeOf(cur);
            String nodeType = body == null ? null : body.getString("nodeType");
            if (nodeType == null || nodeType.isEmpty()) {
                nodeType = nodeTypeNameAt(cur, cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position"));
            }
            JSONObject player = cur.getJSONObject("player");
            // 官服状态位置：module.nodeUpgrade.nodeTypeInfoMap[<nodeType>].currUpgradeIndex（-1 起）
            JSONObject module0 = cur.getJSONObject("module");
            JSONObject nodeUpgrade = module0 == null ? null : module0.getJSONObject("nodeUpgrade");
            JSONObject infoMap = nodeUpgrade == null ? null : nodeUpgrade.getJSONObject("nodeTypeInfoMap");
            JSONObject info = infoMap == null || nodeType == null ? null : infoMap.getJSONObject(nodeType);
            if (info == null) {
                return bad("该主题没有节点升级模块或节点类型非法", 1);
            }
            int currIdx = info.getIntValue("currUpgradeIndex");
            int currentLevel = currIdx + 1;
            JSONObject step = nodeUpgradeStep(theme, nodeType, currentLevel + 1);
            if (step == null) {
                return bad("该节点没有下一级升级", 1);
            }
            String costItem = step.getString("costItemId");
            int costCount = step.getIntValue("costItemCount");
            // 消耗构想：fragments 里 id 匹配且未使用的，按数量标记 used
            JSONObject module = cur.getJSONObject("module");
            JSONObject fragment = module == null ? null : module.getJSONObject("fragment");
            JSONObject frags = fragment == null ? null : fragment.getJSONObject("fragments");
            int consumed = 0;
            if (frags != null && costItem != null) {
                for (String k : frags.keySet()) {
                    if (consumed >= costCount) {
                        break;
                    }
                    JSONObject f = frags.getJSONObject(k);
                    if (costItem.equals(f.getString("id")) && !f.getBooleanValue("used")) {
                        f.put("used", true);
                        f.put("ei", ArknightsApplication.getTimestamp());
                        consumed++;
                    }
                }
            }
            if (consumed < costCount) {
                return bad("构想不足（需要 " + costCount + " 个 " + costItem + "）", 1);
            }
            info.put("currUpgradeIndex", currIdx + 1);
            recInc(cur, "cntTempUpgrade", 1);
            // 官服实测（012_07）：升 1 级后 module.fragment.limitWeight 16 → 17（负荷临界点提升）
            JSONObject fragModule = module0 == null ? null : module0.getJSONObject("fragment");
            if (fragModule != null) {
                fragModule.put("limitWeight", fragModule.getIntValue("limitWeight") + 1);
            }
            player.put("state", "WAIT_MOVE");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            ArknightsApplication.LOGGER.info("[rlv2] 节点升级 {} → lv{}（{}，消耗 {}×{}）",
                    nodeType, currentLevel + 1, step.getString("upgradeId"), costItem, costCount);
            JSONObject out = delta(cur);
            out.put("result", 1);
            return out;
        }
    }

    private static JSONObject nodeUpgradeStep(String theme, String nodeType, int level) {
        JSONObject mods = themeModules(theme);
        JSONObject nu = mods == null ? null : mods.getJSONObject("nodeUpgrade");
        JSONObject map = nu == null ? null : nu.getJSONObject("nodeUpgradeDataMap");
        JSONObject def = map == null || nodeType == null ? null : map.getJSONObject(nodeType);
        JSONArray list = def == null ? null : def.getJSONArray("permItemList");
        if (list == null) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject it = list.getJSONObject(i);
            if (it.getIntValue("nodeLevel") == level) {
                return it;
            }
        }
        return null;
    }

    /** 该主题的探索道具 id 列表（官方：目前只有 rogue_3 萨米有 6 个） */
    private static java.util.List<String> exploreToolIds(String theme) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONObject details = themeDetails(theme);
        JSONObject tools = details == null ? null : details.getJSONObject("exploreTools");
        if (tools == null) {
            return out;
        }
        for (String k : tools.keySet()) {
            out.add(k);
        }
        java.util.Collections.sort(out);
        return out;
    }

    /**
     * 开局第三步：选择探索道具（萨米）。
     * 官方 006_00 抓包：{"step":[3,5],"items":{"0":{"id":"rogue_3_explore_tool_1","count":1},…共 6 个}}
     */
    private static JSONObject buildInitExploreToolPending(String theme, int total) {
        JSONArray step = new JSONArray();
        step.add(3);
        step.add(total);
        JSONObject items = new JSONObject(true);
        java.util.List<String> ids = exploreToolIds(theme);
        for (int i = 0; i < ids.size(); i++) {
            JSONObject one = new JSONObject(true);
            one.put("id", ids.get(i));
            one.put("count", 1);
            items.put(String.valueOf(i), one);
        }
        JSONObject initExploreTool = new JSONObject(true);
        initExploreTool.put("step", step);
        initExploreTool.put("items", items);
        JSONObject content = new JSONObject(true);
        content.put("initExploreTool", initExploreTool);
        JSONObject pend = new JSONObject(true);
        pend.put("index", "e_2");
        pend.put("type", "GAME_INIT_EXPLORE_TOOL");
        pend.put("content", content);
        return pend;
    }

    /**
     * 选择开局的探索道具（萨米 rogue_3）。对应 pending GAME_INIT_EXPLORE_TOOL。
     * 请求形如 {"itemId":"rogue_3_explore_tool_3"}（也兼容 {"select":"2"} / {"index":2} 的序号形式）。
     */
    @PostMapping(value = {"/chooseInitialExploreTool"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject chooseInitialExploreTool(@RequestHeader(value = "secret", required = false) String secret,
                                               @RequestBody(required = false) JSONObject body,
                                               HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/chooseInitialExploreTool");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = themeOf(cur);

            JSONObject pendingPend = null;
            JSONArray pending = cur.getJSONObject("player").getJSONArray("pending");
            if (pending != null) {
                for (int i = 0; i < pending.size(); i++) {
                    if ("GAME_INIT_EXPLORE_TOOL".equals(pending.getJSONObject(i).getString("type"))) {
                        pendingPend = pending.getJSONObject(i);
                        break;
                    }
                }
            }
            if (pendingPend == null) {
                return bad("当前没有可选的探索道具", 1);
            }
            JSONObject items = pendingPend.getJSONObject("content").getJSONObject("initExploreTool").getJSONObject("items");
            // 官服实测（007_01）：请求 {"select":"1"} —— 序号字符串，对应 items 的键
            String want = null;
            if (body != null) {
                String sel = body.getString("select");
                if (sel == null && body.get("index") != null) {
                    sel = String.valueOf(body.getIntValue("index"));
                }
                if (sel != null) {
                    JSONObject one = items.getJSONObject(sel);
                    want = one == null ? null : one.getString("id");
                }
                if (want == null) {
                    want = body.getString("itemId");
                }
            }
            boolean allowed = false;
            for (String k : items.keySet()) {
                JSONObject one = items.getJSONObject(k);
                if (one != null && want.equals(one.getString("id"))) {
                    allowed = true;
                    break;
                }
            }
            if (want == null || !allowed) {
                return bad("探索道具不在可选中", 1);
            }
            JSONObject inv = cur.getJSONObject("inventory");
            JSONObject exploreTool = inv.getJSONObject("exploreTool");
            if (exploreTool == null) {
                exploreTool = new JSONObject(true);
                inv.put("exploreTool", exploreTool);
            }
            // 官服实测（007_01）：键是 pending 的 index（"e_2"），值只有 index/id/count/ts
            //   inventory.exploreTool = {"e_2":{"index":"e_2","id":"rogue_3_explore_tool_2","count":1,"ts":<ts>}}
            String instId = pendingPend.getString("index") == null ? want : pendingPend.getString("index");
            JSONObject entry = new JSONObject(true);
            entry.put("index", instId);
            entry.put("id", want);
            entry.put("count", 1);
            entry.put("ts", ArknightsApplication.getTimestamp());
            exploreTool.put(instId, entry);
            removePending(cur, "GAME_INIT_EXPLORE_TOOL");
            ArknightsApplication.LOGGER.info("[rlv2] 选择探索道具 {}（instId={}）", want, instId);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    /**
     * 废品鉴定。官方抓包（016_05，rogue_6）：
     *   请求 {"count":2}
     *   → 消耗 count 个 identifyScrapId（moduleConsts.identifyScrapId = rogue_6_scrap_G_01）
     *   → deleted.rlv2.current.module.scrap.inventory = ["s_1","s_2"]
     *   → 鉴定后价值提升（实测 s_4 的 value 2 → 12，2 件各 +5）
     */
    @PostMapping(value = {"/scrap/identify"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject scrapIdentify(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject body,
                                    HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = themeOf(cur);
            int count = body == null ? 1 : Math.max(1, body.getIntValue("count"));
            JSONObject module = cur.getJSONObject("module");
            JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
            JSONArray removed = new JSONArray();
            int upgraded = 0;
            if (scrap != null) {
                JSONObject inv = scrap.getJSONObject("inventory");
                String identifyId = identifyScrapId(theme);
                if (inv != null && identifyId != null) {
                    java.util.List<String> keys = new java.util.ArrayList<>(inv.keySet());
                    for (String k : keys) {
                        if (removed.size() >= count) {
                            break;
                        }
                        if (identifyId.equals(inv.getJSONObject(k).getString("id"))) {
                            inv.remove(k);
                            removed.add(k);
                        }
                    }
                    // 每鉴定 1 件，随机让一件自然物价值 +5（最高 12，与抓包 2→12 的上限一致）
                    JSONObject best = null;
                    for (String k : inv.keySet()) {
                        JSONObject it = inv.getJSONObject(k);
                        if (it.getString("id") != null && it.getString("id").startsWith(theme + "_scrap_G_")) {
                            if (best == null || it.getIntValue("value") > best.getIntValue("value")) {
                                best = it;
                            }
                        }
                    }
                    for (int i = 0; i < removed.size(); i++) {
                        if (best != null) {
                            best.put("value", Math.min(12, best.getIntValue("value") + 5));
                            upgraded++;
                        } else {
                            JSONObject fresh = new JSONObject(true);
                            String instId = "s_" + (inv.size() + 100 + i);
                            fresh.put("instId", instId);
                            fresh.put("id", theme + "_scrap_G_03");
                            fresh.put("value", 5);
                            fresh.put("useCnt", 0);
                            fresh.put("ts", ArknightsApplication.getTimestamp());
                            inv.put(instId, fresh);
                            upgraded++;
                        }
                    }
                }
            }
            recInc(cur, "cntScrapIdentify", removed.size());
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject out = delta(cur);
            if (!removed.isEmpty()) {
                JSONObject invDel = new JSONObject(true);
                invDel.put("inventory", removed);
                JSONObject scrapDel = new JSONObject(true);
                scrapDel.put("scrap", invDel);
                JSONObject moduleDel = new JSONObject(true);
                moduleDel.put("module", scrapDel);
                JSONObject curDel = new JSONObject(true);
                curDel.put("current", moduleDel);
                JSONObject rlDel = new JSONObject(true);
                rlDel.put("rlv2", curDel);
                out.getJSONObject("playerDataDelta").put("deleted", rlDel);
            }
            ArknightsApplication.LOGGER.info("[rlv2] 废品鉴定：消耗 {} 件，提升 {} 次", removed.size(), upgraded);
            return out;
        }
    }

    private static String identifyScrapId(String theme) {
        JSONObject mods = themeModules(theme);
        JSONObject scrapData = mods == null ? null : mods.getJSONObject("scrap");
        JSONObject consts = scrapData == null ? null : scrapData.getJSONObject("moduleConsts");
        return consts == null ? null : consts.getString("identifyScrapId");
    }

    /**
     * 载具全免费开关：config.json → `rogue.freeVehicle: true`
     * true = 所有载具（MOVE 零件）都不消耗行动力、不限使用次数，
     *        但**仍然按该载具自己的 rangeType / range / node 规则校验落点是否合法**。
     */
    private static boolean freeVehicleEnabled() {
        JSONObject cfg = ArkaightsApplicationSafeConfig();
        JSONObject rogue = cfg == null ? null : cfg.getJSONObject("rogue");
        return rogue != null && rogue.getBooleanValue("freeVehicle");
    }

    private static JSONObject ArkaightsApplicationSafeConfig() {
        return ArknightsApplication.serverConfig;
    }

    /** 开局发一辆车（可选）：config.json → rogue.grantVehicle = {"rogue_6":"rogue_6_scrap_M_08"} */
    private static String grantVehicleFor(String theme) {
        JSONObject cfg = ArknightsApplication.serverConfig;
        JSONObject rogue = cfg == null ? null : cfg.getJSONObject("rogue");
        JSONObject grant = rogue == null ? null : rogue.getJSONObject("grantVehicle");
        String id = grant == null || theme == null ? null : grant.getString(theme);
        return id == null || id.isEmpty() ? null : id;
    }

    /** 当前是否「坐着载具」且开了全免费 */
    private static boolean freeRide(JSONObject cur) {
        if (!freeVehicleEnabled()) {
            return false;
        }
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        JSONObject vehicle = scrap == null ? null : scrap.getJSONObject("activeVehicle");
        return vehicle != null && !vehicle.getBooleanValue("isWalk");
    }

    /** 当前载具的移动范围类型（moveScrapData[scrapId].rangeType）；步行返回 null */
    private static String gridVehicleRangeType(JSONObject cur) {
        String theme = themeOf(cur);
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        JSONObject vehicle = scrap == null ? null : scrap.getJSONObject("activeVehicle");
        if (vehicle == null || vehicle.getBooleanValue("isWalk")) {
            return null;
        }
        String instId = vehicle.getString("instId");
        JSONObject inv = scrap.getJSONObject("inventory");
        JSONObject item = inv == null || instId == null ? null : inv.getJSONObject(instId);
        String scrapId = item == null ? null : item.getString("id");
        JSONObject mods = themeModules(theme);
        JSONObject scrapData = mods == null ? null : mods.getJSONObject("scrap");
        JSONObject moves = scrapData == null ? null : scrapData.getJSONObject("moveScrapData");
        JSONObject def = moves == null || scrapId == null ? null : moves.getJSONObject(scrapId);
        return def == null ? null : def.getString("rangeType");
    }

    private static void seedScrapModule(JSONObject cur, String theme) {
        JSONObject mods = themeModules(theme);
        JSONObject scrapData = mods == null ? null : mods.getJSONObject("scrap");
        if (scrapData == null) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject scrap = new JSONObject(true);
        JSONObject vehicle = new JSONObject(true);
        vehicle.put("isWalk", true);
        scrap.put("activeVehicle", vehicle);
        // 官方抓包（2026-11-06 002_06）：开局就带 2 个 G_01 零件，携带上限 10
        JSONObject scrapInv = new JSONObject(true);
        long nowTs = ArknightsApplication.getTimestamp();
        for (int i = 1; i <= 2; i++) {
            JSONObject one = new JSONObject(true);
            String instId = "s_" + i;
            one.put("instId", instId);
            one.put("id", theme + "_scrap_G_01");
            one.put("value", 2);
            one.put("useCnt", 0);
            one.put("ts", nowTs);
            scrapInv.put(instId, one);
        }
        // 自由移动载具（config.rogue.freeVehicle）：开局直接进背包并挂上，全图任意移动 + 0 行动力
        String freeVehicle = grantVehicleFor(theme);
        if (freeVehicle != null) {
            String freeInst = "s_f1";
            JSONObject freeItem = new JSONObject(true);
            freeItem.put("instId", freeInst);
            freeItem.put("id", freeVehicle);
            freeItem.put("value", 0);
            freeItem.put("useCnt", 0);
            freeItem.put("ts", nowTs);
            scrapInv.put(freeInst, freeItem);
            JSONObject freeVeh = new JSONObject(true);
            freeVeh.put("isWalk", false);
            freeVeh.put("instId", freeInst);
            scrap.put("activeVehicle", freeVeh);
            ArknightsApplication.LOGGER.info("[rlv2] 发放自由移动载具 {}（{}）", freeVehicle, freeInst);
        }
        scrap.put("inventory", scrapInv);
        scrap.put("limit", 10);
        module.put("scrap", scrap);
        ArknightsApplication.LOGGER.info("[rlv2] 初始化废品模块（theme={}，limit=10，开局 2 个 G_01）", theme);
    }

    /** 天气模块（rogue_6）：官方 createGame 就带这套空结构 */
    private static void seedWeatherModule(JSONObject cur, String theme) {
        JSONObject mods = themeModules(theme);
        if (mods == null || mods.getJSONObject("weather") == null) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject weather = new JSONObject(true);
        weather.put("currentMain", "");
        weather.put("currentSub", "");
        weather.put("eye", "");
        weather.put("effectArea", new JSONObject(true));
        weather.put("weatherStep", 0);
        module.put("weather", weather);
    }

    @PostMapping(value = {"/scrap/loseScrap"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject scrapLoseScrap(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject body,
                                     HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String instId = body == null ? null : body.getString("instId");
            JSONObject module = cur.getJSONObject("module");
            JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
            JSONArray removed = new JSONArray();
            if (scrap != null && instId != null) {
                JSONObject inv = scrap.getJSONObject("inventory");
                if (inv != null && inv.containsKey(instId)) {
                    inv.remove(instId);
                    removed.add(instId);
                    ArknightsApplication.LOGGER.info("[rlv2] 丢失废品 {}（剩余 {}）", instId, inv.size());
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject out = delta(cur);
            if (!removed.isEmpty()) {
                JSONObject invDel = new JSONObject(true);
                invDel.put("inventory", removed);
                JSONObject scrapDel = new JSONObject(true);
                scrapDel.put("scrap", invDel);
                JSONObject moduleDel = new JSONObject(true);
                moduleDel.put("module", scrapDel);
                JSONObject curDel = new JSONObject(true);
                curDel.put("current", moduleDel);
                JSONObject rlDel = new JSONObject(true);
                rlDel.put("rlv2", curDel);
                JSONObject deleted = new JSONObject(true);
                deleted.put("rlv2", curDel.getJSONObject("rlv2"));
                out.getJSONObject("playerDataDelta").put("deleted", deleted);
            }
            return out;
        }
    }

    private static JSONObject buildInitSupportPending(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        if (scenes == null || choices == null) {
            return null;
        }
        String themeNum = theme.substring(theme.length() - 1);
        String sceneId = "scene_ro" + themeNum + "_startbuff_enter";
        if (!scenes.containsKey(sceneId)) {
            return null;
        }
        String prefix = "choice_ro" + themeNum + "_startbuff_";
        java.util.List<String> pool = new java.util.ArrayList<>();
        for (String cid : choices.keySet()) {
            if (cid.startsWith(prefix)) {
                pool.add(cid);
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        java.util.Collections.shuffle(pool, RANDOM);
        JSONObject choiceMap = new JSONObject(true);
        for (int i = 0; i < Math.min(3, pool.size()); i++) {
            choiceMap.put(pool.get(i), 1);
        }
        JSONObject scene = new JSONObject(true);
        scene.put("id", sceneId);
        scene.put("choices", choiceMap);
        JSONObject initSupport = new JSONObject(true);
        JSONArray step = new JSONArray();
        step.add(3);
        step.add(5);
        initSupport.put("step", step);
        initSupport.put("scene", scene);
        JSONObject content = new JSONObject(true);
        content.put("initSupport", initSupport);
        JSONObject pend = new JSONObject(true);
        pend.put("index", "e_3");
        pend.put("type", "GAME_INIT_SUPPORT");
        pend.put("content", content);
        return pend;
    }

    private static void addMonthTeamChars(JSONObject userData, JSONObject cur, JSONObject initTeamPend) {
        JSONObject content = initTeamPend.getJSONObject("content");
        JSONObject initTeam = content == null ? null : content.getJSONObject("initTeam");
        JSONArray chars = initTeam == null ? null : initTeam.getJSONArray("chars");
        if (chars == null) {
            return;
        }
        JSONObject troop = cur.getJSONObject("troop");
        JSONObject owned = troop.getJSONObject("chars");
        if (owned == null) {
            owned = new JSONObject(true);
            troop.put("chars", owned);
        }
        for (int i = 0; i < chars.size(); i++) {
            String charId = chars.getJSONObject(i).getString("charId");
            if (charId == null) {
                continue;
            }
            // 月度小队干员是「预设满配」，不依赖玩家是否拥有：
            // 官服实测 evolvePhase=1 / level=80 / potentialRank=5 / mainSkillLvl=7 / favorPoint=25570
            JSONObject one = new JSONObject(true);
            one.put("charId", charId);
            one.put("type", "MONTHLY");
            one.put("evolvePhase", 1);
            one.put("level", 80);
            one.put("exp", 0);
            one.put("favorPoint", 25570);
            one.put("potentialRank", 5);
            one.put("mainSkillLvl", 7);
            one.put("skills", new JSONArray());
            one.put("skin", charId + "#2");
            one.put("isUpgrade", false);
            one.put("upgradePhase", 0);
            one.put("population", 6);
            int instId = 1 + owned.size();
            one.put("instId", String.valueOf(instId));
            one.put("troopInstId", String.valueOf(instId));
            owned.put(String.valueOf(instId), one);
            ArknightsApplication.LOGGER.info("[rlv2] 月度小队加入干员 {} (instId={})", charId, instId);
        }
    }

    private static JSONObject buildInitTeamPending(String theme, String predefinedId) {
        JSONObject details = themeDetails(theme);
        JSONObject squads = details == null ? null : details.getJSONObject("monthSquad");
        JSONObject squad = squads == null ? null : squads.getJSONObject(predefinedId);
        if (squad == null) {
            return null;
        }
        JSONObject initTeam = new JSONObject(true);
        JSONArray step = new JSONArray();
        step.add(1);
        step.add(4);
        initTeam.put("step", step);
        JSONArray chars = new JSONArray();
        JSONArray teamChars = squad.getJSONArray("teamChars");
        if (teamChars != null) {
            for (int i = 0; i < teamChars.size(); i++) {
                JSONObject tc = teamChars.getJSONObject(i);
                JSONObject one = new JSONObject(true);
                one.put("charId", tc.getString("teamCharId"));
                one.put("tmplId", null);
                one.put("uniEquipIdOfChar", null);
                one.put("type", "MONTHLY");
                chars.add(one);
            }
        }
        initTeam.put("chars", chars);
        initTeam.put("team", predefinedId);
        JSONObject content = new JSONObject(true);
        content.put("initTeam", initTeam);
        JSONObject pend = new JSONObject(true);
        pend.put("index", "e_0");
        pend.put("type", "GAME_INIT_TEAM");
        pend.put("content", content);
        return pend;
    }

    private static boolean isZoneEnd(JSONObject cur, JSONObject to) {
        JSONObject map = cur.getJSONObject("map");
        JSONObject zones = map == null ? null : map.getJSONObject("zones");
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        int zone = cursor == null ? 0 : cursor.getIntValue("zone");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(zone));
        JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
        if (nodes == null) {
            return false;
        }
        int x = to.getIntValue("x");
        int y = to.getIntValue("y");
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            if (pos == null || pos.getIntValue("x") != x || pos.getIntValue("y") != y) {
                continue;
            }
            return n.getBooleanValue("zone_end");
        }
        return false;
    }

    @PostMapping(value = {"/setSeed"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setSeed(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject body,
                              HttpServletRequest request, HttpServletResponse response) {
        String seed = body == null ? null : body.getString("seed");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/setSeed seed=" + seed);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject game = cur.getJSONObject("game");
            if (game == null || "NONE".equals(game.getString("mode"))) {
                return bad("当前没有进行中的探索", 1);
            }
            if (seed == null || seed.isEmpty()) {
                return bad("缺少 seed", 1);
            }
            if (!com.hypergryph.arknights.core.function.RogueMapGen.isValidSeed(seed)) {
                return bad("预设参数格式不正确（应为 20 位 0-9AEIOUaeiou）", 1);
            }
            if (!seed.contains(",")) {
                seed = seed + "," + game.getString("theme") + "," + game.getIntValue("modeGrade");
            }
            game.put("seed", seed);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    // ───────────────────────────── 初始阶段 ─────────────────────────────

    @PostMapping(value = {"/chooseInitialRelic"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject chooseInitialRelic(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/chooseInitialRelic");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String select = body == null ? "0" : body.getString("select");
            JSONObject game = cur.getJSONObject("game");
            JSONObject cfg = initConfig(game.getString("theme"), game.getString("mode"), game.getIntValue("modeGrade"));
            if (cfg != null) {
                JSONArray bands = cfg.getJSONArray("initialBandRelic");
                int idx = 0;
                try {
                    idx = Integer.parseInt(select);
                } catch (Exception ignored) {
                }
                if (bands != null && idx >= 0 && idx < bands.size()) {
                    String bandId = bands.getString(idx);
                    addRelic(cur, bandId, 1);
                recInc(cur, "cntInitRelic", 1);   // 初始收藏品不计入「获得物品数」
                // 官服 brief.band 就是这件开局变体收藏品（例：rogue_6_band_8）
                JSONObject gOuter = game.getJSONObject("outer");
                if (gOuter == null) {
                    gOuter = new JSONObject(true);
                    game.put("outer", gOuter);
                }
                gOuter.put("band", bandId);
                }
            }
            removePending(cur, "GAME_INIT_RELIC");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/chooseInitialRecruitSet"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject chooseInitialRecruitSet(@RequestHeader(value = "secret", required = false) String secret,
                                              @RequestBody(required = false) JSONObject body,
                                              HttpServletRequest request, HttpServletResponse response) {
        String select = body == null ? null : body.getString("select");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/chooseInitialRecruitSet select=" + select);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            removePending(cur, "GAME_INIT_RECRUIT_SET");

            JSONObject inv = cur.getJSONObject("inventory");
            JSONObject recruit = inv.getJSONObject("recruit");
            if (recruit == null) {
                recruit = new JSONObject(true);
                inv.put("recruit", recruit);
            }
            String theme = cur.getJSONObject("game").getString("theme");
            java.util.List<String> ticketIds = ticketIdsForGroup(theme, select);
            if (ticketIds.isEmpty()) {
                JSONObject allTickets = themeDetails(theme) == null ? null
                        : themeDetails(theme).getJSONObject("recruitTickets");
                if (allTickets != null) {
                    java.util.List<String> keys = new ArrayList<>(allTickets.keySet());
                    java.util.Collections.shuffle(keys, RANDOM);
                    ticketIds = keys.subList(0, Math.min(3, keys.size()));
                }
            }
            // 官服：券初始 state=0（未激活），list 为空；激活后才有候选
            // 官方券号从 t_3 开始（007_02 实测 t_3/t_4/t_5）
            JSONArray newTickets = new JSONArray();
            for (int i = 0; i < ticketIds.size(); i++) {
                JSONObject ticket = new JSONObject(true);
                String index = "t_" + (i + 3);
                newTickets.add(index);
                ticket.put("index", index);
                ticket.put("id", ticketIds.get(i));
                ticket.put("state", 0);
                ticket.put("list", new JSONArray());
                ticket.put("result", null);
                ticket.put("ts", ArknightsApplication.getTimestamp());
                ticket.put("from", "initial");
                ticket.put("mustExtra", 0);
                ticket.put("needAssist", true);
                recruit.put(index, ticket);
            }
            // 关键：把三张券号回填进 GAME_INIT_RECRUIT 待办，客户端靠它渲染初始招募界面
            JSONObject player0 = cur.getJSONObject("player");
            JSONArray pending0 = player0 == null ? null : player0.getJSONArray("pending");
            if (pending0 != null) {
                for (int i = 0; i < pending0.size(); i++) {
                    JSONObject pend0 = pending0.getJSONObject(i);
                    if (!"GAME_INIT_RECRUIT".equals(pend0.getString("type"))) {
                        continue;
                    }
                    JSONObject initRecruit0 = pend0.getJSONObject("content") == null ? null
                            : pend0.getJSONObject("content").getJSONObject("initRecruit");
                    if (initRecruit0 != null) {
                        initRecruit0.put("tickets", newTickets);
                    }
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/activeRecruitTicket"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject activeRecruitTicket(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        String id = body == null ? null : body.getString("id");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/activeRecruitTicket id=" + id);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject recruit = cur.getJSONObject("inventory").getJSONObject("recruit");
            if (recruit != null && id != null) {
                JSONObject ticket = recruit.getJSONObject(id);
                if (ticket != null) {
                    String theme = cur.getJSONObject("game").getString("theme");
                    String prof = professionOfTicket(theme, ticket.getString("id"));
                    JSONObject ownedChars = userData.getJSONObject("troop") == null ? null
                            : userData.getJSONObject("troop").getJSONObject("chars");
                    JSONArray list = new JSONArray();
                    if (enableAllChar()) {
                        // 全干员池：按券的职业过滤 character_table（未拥有的也进候选）
                        JSONObject table = ArknightsApplication.characterJson;
                        java.util.List<String> allIds = new ArrayList<>();
                        if (table != null) {
                            for (String cid : table.keySet()) {
                                if (!cid.startsWith("char_")) {
                                    continue;
                                }
                                JSONObject def = table.getJSONObject(cid);
                                if (def == null || def.getBooleanValue("isNotObtainable")) {
                                    continue;
                                }
                                if (prof != null) {
                                    String cp = def.getString("profession");
                                    if (cp != null && !prof.equals(cp)) {
                                        continue;
                                    }
                                }
                                allIds.add(cid);
                            }
                        }
                        java.util.Collections.shuffle(allIds, RANDOM);
                        for (String cid : allIds) {
                            if (list.size() >= 40) {
                                break;
                            }
                            JSONObject cand = buildCharFromTable(cid);
                            if (cand == null) {
                                continue;
                            }
                            applyRecruitPhase(cand, cur);
                            if (cand.getBooleanValue("_skip")) {
                                continue;
                            }
                            cand.remove("_skip");
                            cand.put("instId", String.valueOf(list.size()));
                            cand.put("troopInstId", "0");
                            // 招募候选的希望价（0/2/3/6 等；已拥有 -2）；客户端展示 + recruitChar 结算都读它
                            cand.put("population", recruitHopeCost(theme, cand.getString("charId"), cur));
                            list.add(cand);
                        }
                    } else if (ownedChars != null && !ownedChars.isEmpty()) {
                        java.util.List<String> keys = new ArrayList<>(ownedChars.keySet());
                        java.util.Collections.shuffle(keys, RANDOM);
                        for (String k : keys) {
                            if (list.size() >= 36) {
                                break;
                            }
                            JSONObject one = ownedChars.getJSONObject(k);
                            String charId = one == null ? null : one.getString("charId");
                            if (charId == null) {
                                continue;
                            }
                            if (prof != null) {
                                String cp = charProfession(charId);
                                if (cp != null && !prof.equals(cp)) {
                                    continue;
                                }
                            }
                            JSONObject cand = buildChar(userData, 0, charId);
                            if (cand == null) {
                                continue;
                            }
                            applyRecruitPhase(cand, cur);
                            if (cand.getBooleanValue("_skip")) {
                                continue;
                            }
                            cand.remove("_skip");
                            cand.put("instId", String.valueOf(list.size()));
                            cand.put("troopInstId", "0");
                            // 招募候选的希望价（0/2/3/6 等；已拥有 -2）；客户端展示 + recruitChar 结算都读它
                            cand.put("population", recruitHopeCost(theme, cand.getString("charId"), cur));
                            list.add(cand);
                        }
                    }
                    ticket.put("state", 1);
                    ticket.put("list", list);
                    // 官服实测：激活后推 RECRUIT 待办（content = {"recruit":{"ticket":"t_3"}}），
                    // 客户端靠它切到候选列表界面；recruitChar 完成后再移除
                    JSONArray pendArr = cur.getJSONObject("player").getJSONArray("pending");
                    if (pendArr == null) {
                        pendArr = new JSONArray();
                        cur.getJSONObject("player").put("pending", pendArr);
                    }
                    int nextIdx = 5;
                    for (int i = 0; i < pendArr.size(); i++) {
                        String ix = pendArr.getJSONObject(i).getString("index");
                        if (ix != null && ix.startsWith("e_")) {
                            nextIdx = Math.max(nextIdx, intOrDefault(ix.substring(2), 5) + 1);
                        }
                    }
                    // 先清掉旧的 RECRUIT 待办，避免重复（重复会让客户端招募界面异常）
                    for (int i = pendArr.size() - 1; i >= 0; i--) {
                        if ("RECRUIT".equals(pendArr.getJSONObject(i).getString("type"))) {
                            pendArr.remove(i);
                        }
                    }
                    JSONObject recruitContent = new JSONObject(true);
                    JSONObject recruitInner = new JSONObject(true);
                    recruitInner.put("ticket", id);
                    recruitContent.put("recruit", recruitInner);
                    JSONObject recruitPend = new JSONObject(true);
                    recruitPend.put("index", "e_" + nextIdx);
                    recruitPend.put("type", "RECRUIT");
                    recruitPend.put("content", recruitContent);
                    pendArr.add(0, recruitPend);
                    ArknightsApplication.LOGGER.info("[rlv2] 激活招募券 {}（{}）→ 候选 {} 个，推出 RECRUIT 待办",
                            id, prof, list.size());
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    /**
     * config.json 开关：buyCharNoCostHope（买/招募干员不消耗希望）。
     * 兼容配置节名 rogue（现网 LocalArknights_rootlocation/config.json）、rouge / roguelike（根目录示例）；
     * 同时兼容旧键名 noCostHope。
     */
    private static boolean noCostHope() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            if (cfg == null) {
                return false;
            }
            for (String sec : new String[]{"rogue", "rouge", "roguelike"}) {
                JSONObject o = cfg.getJSONObject(sec);
                if (o != null && (o.getBooleanValue("buyCharNoCostHope") || o.getBooleanValue("noCostHope"))) {
                    return true;
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[rlv2] 读取 buyCharNoCostHope 配置失败: {}", e.toString());
        }
        return false;
    }

    /**
     * config.json 开关：freeShop=true 时商店所有商品价格清零（全免费）。
     * 节名兼容 rogue / rouge / roguelike。
     */
    private static boolean freeShop() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            if (cfg == null) {
                return false;
            }
            for (String sec : new String[]{"rogue", "rouge", "roguelike"}) {
                JSONObject o = cfg.getJSONObject(sec);
                if (o != null && o.getBooleanValue("freeShop")) {
                    return true;
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[rlv2] 读取 freeShop 配置失败: {}", e.toString());
        }
        return false;
    }

    /**
     * 招募结算希望：官服 population={cost(已用), max(上限)}，招募按候选干员 population 值增加 cost；
     * 当 rogue.noCostHope=true 时不增加（任何干员招募都不消耗希望）。返回实际消耗。
     */
    private static int consumeRecruitHope(JSONObject cur, int rawCost) {
        if (rawCost <= 0) {
            return 0;
        }
        if (noCostHope()) {
            ArknightsApplication.LOGGER.info("[rlv2] buyCharNoCostHope=true：招募 {} 希望不消耗（免希望）", rawCost);
            return 0;
        }
        JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
        JSONObject pop = prop == null ? null : prop.getJSONObject("population");
        if (pop == null) {
            return 0;
        }
        int before = pop.getIntValue("cost");
        pop.put("cost", before + rawCost);
        ArknightsApplication.LOGGER.info("[rlv2] 招募消耗希望 {}（cost {}→{}，max {}）",
                rawCost, before, before + rawCost, pop.getIntValue("max"));
        return rawCost;
    }

    /**
     * 控制台 /rouge grantItem 用：给当前肉鸽局发放物品（收藏品/零件/招募券/通用资源类 itemId）。
     * @return 结果说明；失败返回错误说明
     */
    public static String grantConsoleItem(JSONObject userData, String itemName, int number) {
        if (itemName == null || itemName.isEmpty()) {
            return "itemName 不能为空";
        }
        Rlv2Helper.ensure(userData);
        JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
        String theme = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
        if (theme == null || theme.isEmpty()) {
            return "当前没有进行中的肉鸽";
        }
        int n = Math.max(1, number);
        if (itemName.contains("_relic_") || itemName.startsWith("relic_")) {
            addRelic(cur, itemName, n);
            return "已给予收藏品 " + itemName + " x" + n;
        }
        if (itemName.contains("_scrap_") || itemName.startsWith("scrap_")) {
            int done = 0;
            for (int i = 0; i < n; i++) {
                int before = 0;
                JSONObject inv = cur.getJSONObject("module") == null ? null
                        : cur.getJSONObject("module").getJSONObject("scrap") == null ? null
                        : cur.getJSONObject("module").getJSONObject("scrap").getJSONObject("inventory");
                if (inv != null) {
                    before = inv.size();
                }
                grantScrapById(cur, itemName);
                JSONObject inv2 = cur.getJSONObject("module") == null ? null
                        : cur.getJSONObject("module").getJSONObject("scrap") == null ? null
                        : cur.getJSONObject("module").getJSONObject("scrap").getJSONObject("inventory");
                if (inv2 != null && inv2.size() > before) {
                    done++;
                } else {
                    break;
                }
            }
            return "已给予零件 " + itemName + " x" + done + (done < n ? "（零件箱已满/模块不存在）" : "");
        }
        if (itemName.contains("recruit_ticket") || itemName.contains("upgrade_ticket")) {
            for (int i = 0; i < n; i++) {
                addRecruitTicket(cur, itemName, itemName.contains("upgrade_ticket"));
            }
            return "已给予招募券 " + itemName + " x" + n;
        }
        if (itemName.endsWith("_vision_item")) {
            // r3 抗干扰指数（module.vision.value）
            JSONObject module = cur.getJSONObject("module");
            if (module == null) {
                module = new JSONObject(true);
                cur.put("module", module);
            }
            JSONObject vision = module.getJSONObject("vision");
            if (vision == null) {
                vision = new JSONObject(true);
                vision.put("value", 0);
                vision.put("isMax", false);
                module.put("vision", vision);
            }
            vision.put("value", vision.getIntValue("value") + n);
            return "已给予抗干扰指数 " + itemName + " x" + n + " → vision.value=" + vision.getIntValue("value");
        }
        if (itemName.contains("_totem_")) {
            // r3 图腾（module.totem.totemPiece 追加，index 递增 t_N）
            JSONObject module = cur.getJSONObject("module");
            if (module == null) {
                module = new JSONObject(true);
                cur.put("module", module);
            }
            JSONObject totem = module.getJSONObject("totem");
            if (totem == null) {
                totem = new JSONObject(true);
                totem.put("totemPiece", new JSONArray());
                module.put("totem", totem);
            }
            JSONArray pieces = totem.getJSONArray("totemPiece");
            if (pieces == null) {
                pieces = new JSONArray();
                totem.put("totemPiece", pieces);
            }
            long ts = ArknightsApplication.getTimestamp();
            for (int i = 0; i < n; i++) {
                JSONObject one = new JSONObject(true);
                one.put("id", itemName);
                one.put("index", "t_" + (pieces.size() + 1));
                one.put("used", false);
                one.put("ts", ts);
                pieces.add(one);
            }
            return "已给予图腾 " + itemName + " x" + n + " → totemPiece=" + pieces.size();
        }
        applyShopItem(userData, cur, itemName, n);
        return "已给予物品 " + itemName + " x" + n;
    }

    @PostMapping(value = {"/recruitChar"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject recruitChar(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        // 埋点：招募消耗希望（UsePopulation 任务）
        String ticketIndex = body == null ? null : body.getString("ticketIndex");
        // 官服抓包（2026-11-04 rogue_2）：{"ticketIndex":"t_9","optionId":"8"} —— 选的是券内候选的下标
        String optionId = body == null ? null : body.getString("optionId");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/recruitChar ticket="
                + ticketIndex + " optionId=" + optionId);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject troop = cur.getJSONObject("troop");
            JSONObject chars = troop.getJSONObject("chars");
            if (chars == null) {
                chars = new JSONObject(true);
                troop.put("chars", chars);
            }
            JSONArray outChars = new JSONArray();
            // 官服：optionId 是券内候选列表的下标，选中者的 instId 就等于该下标
            JSONObject newChar = null;
            JSONObject recruit0 = cur.getJSONObject("inventory").getJSONObject("recruit");
            if (recruit0 != null && ticketIndex != null) {
                JSONObject t0 = recruit0.getJSONObject(ticketIndex);
                JSONArray candList = t0 == null ? null : t0.getJSONArray("list");
                int idx = intOrDefault(optionId, -1);
                if (candList != null && idx >= 0 && idx < candList.size()) {
                    newChar = JSONObject.parseObject(candList.getJSONObject(idx).toJSONString());
                }
            }
            if (newChar == null) {
                newChar = buildChar(userData, 0);
            }
            // 官服实证（1206b 002_11 / 168-05）：招募按候选 population 增加 property.population.cost（希望已用），
            // max 不变；config rogue.noCostHope=true 时不增加。入队后的干员实例 population 置 0（与 168-05 一致）。
            int hopeRaw = newChar == null ? 0 : newChar.getIntValue("population");
            int hopePaid = consumeRecruitHope(cur, hopeRaw);
            if (newChar != null) {
                newChar.put("population", 0);
            }
            if (newChar != null) {
                JSONObject existed = ownedInRun(cur, newChar.getString("charId"));
                boolean upgrade = newChar.getBooleanValue("isUpgrade") || existed != null;
                if (existed != null) {
                    // 官服：同名干员再次招募 = 原地精英化升级（队伍条目 instId 不变，upgradePhase 记 1）
                    existed.put("evolvePhase", Math.max(existed.getIntValue("evolvePhase"), newChar.getIntValue("evolvePhase")));
                    existed.put("level", newChar.getIntValue("level"));
                    existed.put("isUpgrade", true);
                    existed.put("upgradeLimited", false);
                    existed.put("upgradePhase", 1);
                    String oldInst = existed.getString("instId") == null
                            ? existed.getString("troopInstId") : existed.getString("instId");
                    newChar.put("instId", optionId == null ? oldInst : optionId);
                    newChar.put("troopInstId", oldInst);
                } else {
                    // 官服 instId 取 optionId；两张券用同一个下标时会撞车，撞了就让位到下一个空位
                    int instId = optionId != null ? intOrDefault(optionId, chars.size()) : chars.size();
                    int guard = 0;
                    while (chars.containsKey(String.valueOf(instId)) && guard++ < 500) {
                        instId++;
                    }
                    newChar.put("instId", String.valueOf(instId));
                    newChar.put("troopInstId", String.valueOf(instId));
                    chars.put(String.valueOf(instId), newChar);
                }
                outChars.add(newChar);
                // 补齐招募/进阶/职业/星级/希望消耗/免费招募/秉烛招募统计埋点
                recInc(cur, "cntRecruitChar", 1);
                if (upgrade) {
                    recInc(cur, "cntUpgradeChar", 1);
                }
                if (hopePaid > 0) {
                    recInc(cur, "cntUsePopulation", hopePaid);
                } else {
                    recInc(cur, "cntRecruitFree", 1);
                }
                String recruitedCid = newChar.getString("charId");
                String recruitedProf = professionOf(recruitedCid);
                if (recruitedProf != null) {
                    recIncMap(cur, "cntRecruitProfession", recruitedProf, 1);
                }
                int rarityIdx = charRarityIndex(recruitedCid);
                if (rarityIdx >= 0) {
                    recIncMap(cur, "cntRecruitRarity", String.valueOf(rarityIdx), 1);
                }
                JSONObject recruit = cur.getJSONObject("inventory").getJSONObject("recruit");
                if (recruit != null && ticketIndex != null) {
                    JSONObject ticket = recruit.getJSONObject(ticketIndex);
                    if (ticket != null) {
                        String tId = ticket.getString("id");
                        if (tId != null && tId.contains("candle")) {
                            recInc(cur, "cntCandleChar", 1);
                        }
                        ticket.put("state", 2);
                        ticket.put("list", new JSONArray());
                        ticket.put("result", newChar);
                    }
                }
                removeRecruitPending(cur);
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("chars", outChars);
            return result;
        }
    }

    @PostMapping(value = {"/recruitAssistChar"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject recruitAssistChar(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject body,
                                        HttpServletRequest request, HttpServletResponse response) {
        // 官服抓包（2026-11-04 rogue_2）：
        // {"ticketIndex":"t_3","profession":"SNIPER","assistUid":"172925215","assistCharId":"char_1035_wisdel"}
        String charId = body == null ? null : body.getString("assistCharId");
        if (charId == null && body != null) {
            charId = body.getString("charId");
        }
        String profession = body == null ? null : body.getString("profession");
        long assistUid = body == null ? 0 : body.getLongValue("assistUid");
        String ticketIndex = body == null ? null : body.getString("ticketIndex");
        if (ticketIndex == null && body != null) {
            ticketIndex = body.getString("index");
        }
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/recruitAssistChar char="
                + charId + " assistUid=" + assistUid + " ticket=" + ticketIndex);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject troop = cur.getJSONObject("troop");
            JSONObject chars = troop.getJSONObject("chars");
            if (chars == null) {
                chars = new JSONObject(true);
                troop.put("chars", chars);
            }
            // 助战干员：优先从好友的存档里取真实数据，取不到就用自己同 id 干员模板
            JSONObject newChar = null;
            if (assistUid > 0) {
                List<Account> friendAccounts = userDao.queryAccountByUid(assistUid);
                if (!friendAccounts.isEmpty()) {
                    JSONObject friendUser = JSONObject.parseObject(friendAccounts.get(0).getUser());
                    if (charId != null) {
                        newChar = buildChar(friendUser, 0, charId);
                    }
                }
            }
            if (newChar == null) {
                newChar = buildChar(userData, 0, charId);
            }
            JSONArray outChars = new JSONArray();
            if (newChar != null) {
                if (charId != null) {
                    newChar.put("charId", charId);
                }
                newChar.put("type", "ASSIST");   // 助战干员（官方 chars[].type = "ASSIST"）
                int instId = chars.size();
                newChar.put("instId", String.valueOf(instId));
                newChar.put("troopInstId", String.valueOf(instId));
                chars.put(String.valueOf(instId), newChar);
                outChars.add(newChar);

                JSONObject recruit = cur.getJSONObject("inventory").getJSONObject("recruit");
                if (recruit != null) {
                    String useKey = ticketIndex;
                    if (useKey == null && !recruit.isEmpty()) {
                        for (String k : recruit.keySet()) {
                            useKey = k;
                        }
                    }
                    if (useKey != null && recruit.getJSONObject(useKey) != null) {
                        JSONObject ticket = recruit.getJSONObject(useKey);
                        ticket.put("state", 2);
                        ticket.put("list", new JSONArray());
                        ticket.put("result", newChar);
                        ticket.put("from", "assist");
                    }
                }
                removeRecruitPending(cur);
                recInc(cur, "cntRecruitAssist", 1);
                recInc(cur, "cntRecruitChar", 1);
                JSONObject prof = cur.getJSONObject("record").getJSONObject("cntRecruitProfession");
                if (prof == null) {
                    prof = new JSONObject(true);
                    cur.getJSONObject("record").put("cntRecruitProfession", prof);
                }
                String profName = professionOf(charId);
                if (profName == null) {
                    profName = profession;   // 请求里带的 profession（官方抓包字段）
                }
                if (profName != null) {
                    prof.put(profName, prof.getIntValue(profName) + 1);
                }
                int assistRarity = charRarityIndex(charId);
                if (assistRarity >= 0) {
                    recIncMap(cur, "cntRecruitRarity", String.valueOf(assistRarity), 1);
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("chars", outChars);
            return result;
        }
    }

    private static String professionOf(String charId) {
        try {
            JSONObject table = ArknightsApplication.characterJson;
            JSONObject c = table == null ? null : table.getJSONObject(charId);
            return c == null ? null : c.getString("profession");
        } catch (Exception e) {
            return null;
        }
    }

    @PostMapping(value = {"/closeRecruitTicket"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject closeRecruitTicket(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        String id = body == null ? null : body.getString("id");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/closeRecruitTicket id=" + id);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject recruit = cur.getJSONObject("inventory").getJSONObject("recruit");
            if (recruit != null && id != null) {
                JSONObject ticket = recruit.getJSONObject(id);
                if (ticket != null) {
                    ticket.put("state", 2);
                    ticket.put("list", new JSONArray());
                    ticket.put("result", null);
                    ticket.put("ts", ArknightsApplication.getTimestamp());
                }
            }
            removeRecruitPending(cur);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    private static String themeOf(JSONObject cur) {
        JSONObject game = cur.getJSONObject("game");
        return game == null ? "" : String.valueOf(game.getString("theme"));
    }

    private static int stashedRecruitLimit(String theme) {
        if ("rogue_5".equals(theme)) {
            return 5;
        }
        if ("rogue_6".equals(theme)) {
            return 3;
        }
        JSONObject details = themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        if (gameConst != null && gameConst.containsKey("stashedRecruitLimit")) {
            int v = gameConst.getIntValue("stashedRecruitLimit");
            if (v > 0) {
                return v;
            }
        }
        return 3;
    }

    @PostMapping(value = {"/stashRecruitTicket"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject stashRecruitTicket(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        String index = body == null ? null : body.getString("index");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/stashRecruitTicket index=" + index);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject inv = cur.getJSONObject("inventory");
            JSONObject recruit = inv.getJSONObject("recruit");
            if (recruit != null && index != null && recruit.containsKey(index)) {
                JSONObject ticket = recruit.getJSONObject(index);
                String itemId = ticket.getString("id");
                ticket.put("state", 2);
                ticket.put("list", new JSONArray());
                ticket.put("result", null);
                ticket.put("ts", ArknightsApplication.getTimestamp());
                // 记入留存列表
                JSONArray stashed = inv.getJSONArray("stashRecruit");
                if (stashed == null) {
                    stashed = new JSONArray();
                    inv.put("stashRecruit", stashed);
                }
                // 官服实测：存进去的是「伺烛客券」变体（id 加 _candle 后缀），并带 stashRecruitLimit
                int limit = inv.getIntValue("stashRecruitLimit");
                if (limit <= 0) {
                    limit = stashedRecruitLimit(themeOf(cur));
                    inv.put("stashRecruitLimit", limit);
                }
                if (itemId != null && stashed.size() < limit) {
                    stashed.add(itemId.endsWith("_candle") ? itemId : itemId + "_candle");
                }
                removeRecruitPending(cur);
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/useStashedTicket"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useStashedTicket(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject body,
                                       HttpServletRequest request, HttpServletResponse response) {
        String itemId = body == null ? null : body.getString("id");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/useStashedTicket id=" + itemId);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject inv = cur.getJSONObject("inventory");
            JSONArray stashed = inv.getJSONArray("stashRecruit");
            boolean found = false;
            if (stashed != null && itemId != null) {
                for (int i = 0; i < stashed.size(); i++) {
                    if (itemId.equals(stashed.getString(i))) {
                        stashed.remove(i);
                        found = true;
                        break;
                    }
                }
            }
            if (found) {
                addRecruitTicket(cur, itemId, false);
                // 弹 RECRUIT 待办
                JSONObject recruit = inv.getJSONObject("recruit");
                String lastIndex = null;
                if (recruit != null && !recruit.isEmpty()) {
                    for (String k : recruit.keySet()) {
                        lastIndex = k;
                    }
                }
                if (lastIndex != null) {
                    JSONObject ticket = recruit.getJSONObject(lastIndex);
                    ticket.put("state", 1);
                    JSONArray pending = cur.getJSONObject("player").getJSONArray("pending");
                    if (pending == null) {
                        pending = new JSONArray();
                        cur.getJSONObject("player").put("pending", pending);
                    }
                    JSONObject content = new JSONObject(true);
                    JSONObject rec = new JSONObject(true);
                    rec.put("ticket", lastIndex);
                    content.put("recruit", rec);
                    JSONObject p = new JSONObject(true);
                    p.put("index", "e_6");
                    p.put("type", "RECRUIT");
                    p.put("content", content);
                    pending.add(0, p);
                    // 官服实测（027_24）：pending 同时带 USE_STASHED_TICKET
                    JSONObject useStash = new JSONObject(true);
                    useStash.put("index", "e_7");
                    useStash.put("type", "USE_STASHED_TICKET");
                    JSONObject uContent = new JSONObject(true);
                    uContent.put("useStashedTicket", new JSONObject(true));
                    useStash.put("content", uContent);
                    pending.add(1, useStash);
                    cur.getJSONObject("player").put("state", "PENDING");
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    private static void grantDiceCount(JSONObject cur, String theme, String choice) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject diceState = module == null ? null : module.getJSONObject("dice");
        if (diceState == null) {
            return;
        }
        JSONObject choiceDef = choiceDef(theme, choice);
        if (choiceDef == null) {
            return;
        }
        JSONObject display = choiceDef.getJSONObject("displayData");
        String itemId = display == null ? null : display.getString("itemId");
        if (itemId == null || !itemId.endsWith("_dice")) {
            return;
        }
        int gain = parseGainCount(choiceDef.getString("description"));
        if (gain > 0) {
            diceState.put("count", diceState.getIntValue("count") + gain);
            ArknightsApplication.LOGGER.info("[rlv2] 事件选项发放掷骰次数 +{} → {}", gain, diceState.getIntValue("count"));
        }
    }

    private static boolean choiceTriggersDice(String theme, String choice) {
        if (choice == null) {
            return false;
        }
        if ("choice_leave".equals(choice)) {
            return true;
        }
        JSONObject def = choiceDef(theme, choice);
        return def != null && "DICE".equalsIgnoreCase(def.getString("leftDecoType"));
    }

    private static JSONObject choiceDef(String theme, String choice) {
        JSONObject details = themeDetails(theme);
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        return choices == null || choice == null ? null : choices.getJSONObject(choice);
    }

    private static int parseGainCount(String desc) {
        if (desc == null) {
            return 0;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<@[^>]*get>\\s*(\\d+)\\s*</>").matcher(desc);
        return m.find() ? Integer.parseInt(m.group(1)) : 1;
    }

    private static void seedDiceModule(JSONObject cur, String theme) {
        JSONObject mods = themeModules(theme);
        JSONObject diceData = mods == null ? null : mods.getJSONObject("dice");
        JSONObject defs = diceData == null ? null : diceData.getJSONObject("dice");
        if (defs == null) {
            return;
        }
        String diceId = theme + "_dice_1";
        if (!defs.containsKey(diceId)) {
            java.util.List<String> keys = new java.util.ArrayList<>(defs.keySet());
            if (keys.isEmpty()) {
                return;
            }
            diceId = keys.get(0);
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject dice = new JSONObject(true);
        dice.put("id", diceId);
        dice.put("count", 1);
        module.put("dice", dice);
        ArknightsApplication.LOGGER.info("[rlv2] 初始化骰子模块 {} count=1（theme={}）", diceId, theme);
    }

    /**
     * 是否为可随机/可售卖的“真收藏品”：relics 表里还混有 band（分队）、feature/end（二结局前置事件/弹窗等
     * 流程标记）与 final（结局收藏品，沙盘β 另行特判注入），这些不能进商店/随机池。
     */
    private static boolean isRealRelicId(String id) {
        if (id == null || !id.contains("_relic_")) {
            return false;
        }
        return !id.contains("_band_") && !id.contains("_feature_") && !id.contains("_end_");
    }

    /** 招募候选干员的希望价：r1–r3 4★2/5★3/6★6；r4–r6 4★0/5★2/6★6；已拥有再招募 -2（不低于 0）。 */
    private static int recruitHopeCost(String theme, String charId, JSONObject cur) {
        String rar = null;
        try {
            JSONObject table = ArknightsApplication.characterJson;
            JSONObject def = table == null || charId == null ? null : table.getJSONObject(charId);
            rar = def == null ? null : def.getString("rarity");
        } catch (Exception ignore) {
        }
        boolean oldTheme = "rogue_1".equals(theme) || "rogue_2".equals(theme) || "rogue_3".equals(theme);
        int base = 0;
        if ("TIER_6".equals(rar)) {
            base = 6;
        } else if ("TIER_5".equals(rar)) {
            base = oldTheme ? 3 : 2;
        } else if ("TIER_4".equals(rar)) {
            base = oldTheme ? 2 : 0;
        }
        if (base > 0 && charId != null && ownedInRun(cur, charId) != null) {
            base = Math.max(0, base - 2);
        }
        return base;
    }

    private static String randomRelicId(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject relics = details == null ? null : details.getJSONObject("relics");
        if (relics == null || relics.isEmpty()) {
            return null;
        }
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (String k : relics.keySet()) {
            String id = relics.getJSONObject(k).getString("id");
            if (isRealRelicId(id) && !id.contains("_final_")) {
                ids.add(id);
            }
        }
        return ids.isEmpty() ? null : ids.get(RANDOM.nextInt(ids.size()));
    }

    private static void removeRecruitPending(JSONObject cur) {
        JSONArray pending = cur.getJSONObject("player").getJSONArray("pending");
        if (pending == null) {
            return;
        }
        for (int i = pending.size() - 1; i >= 0; i--) {
            if ("RECRUIT".equals(pending.getJSONObject(i).getString("type"))) {
                pending.remove(i);
            }
        }
    }

    @PostMapping(value = {"/finishEvent"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject finishEvent(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/finishEvent");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null && !pending.isEmpty()) {
                // 月度小队：消费 GAME_INIT_TEAM 时把固定小队干员加进队伍
                // 官服 018_01：finishEvent 后 troop.chars 多出 type=MONTHLY 的干员
                JSONObject head = pending.getJSONObject(0);
                if (head != null && "GAME_INIT_TEAM".equals(head.getString("type"))) {
                    addMonthTeamChars(userData, cur, head);
                }
                pending.remove(0);
            }
            if (pending == null || pending.isEmpty()) {
                JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
                if (zones == null || zones.isEmpty()) {
                    enterFirstZone(userData, cur);
                } else {
                    player.put("state", "WAIT_MOVE");
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    // ───────────────────────── gridZone（新主题网格地图）─────────────────────────

    @PostMapping(value = {"/gridZone/moveTo"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gridZoneMoveTo(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject body,
                                     HttpServletRequest request, HttpServletResponse response) {
        JSONObject translated = translateRoute(body, secret);
        if (translated == null) {
            return bad("route 无效", 1);
        }
        return moveInternal(secret, translated, false);
    }

    @PostMapping(value = {"/gridZone/moveAndBattleStart"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gridZoneMoveAndBattleStart(@RequestHeader(value = "secret", required = false) String secret,
                                                 @RequestBody(required = false) JSONObject body,
                                                 HttpServletRequest request, HttpServletResponse response) {
        JSONObject translated = translateRoute(body, secret);
        if (translated == null) {
            return bad("route 无效", 1);
        }
        return moveInternal(secret, translated, true);
    }

    private static JSONObject translateRoute(JSONObject body, String secret) {
        if (body == null) {
            return null;
        }
        JSONArray route = body.getJSONArray("route");
        if (route == null || route.isEmpty()) {
            return null;
        }
        String nodeId = route.getString(route.size() - 1);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return null;
        }
        Account account = accounts.get(0);
        JSONObject userData = JSONObject.parseObject(account.getUser());
        Rlv2Helper.ensure(userData);
        JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zone = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        JSONObject node = nodes == null ? null : nodes.getJSONObject(nodeId);
        if (node == null) {
            ArknightsApplication.LOGGER.warn("[rlv2] gridZone 找不到节点 {}", nodeId);
            return null;
        }
        // 官方 route 是整条路径（相邻格逐格走）。逐段校验：每段必须在上一格的 next 里，
        // 否则就是斜穿/跳格，直接拒绝，避免客户端算出非法行走路径。
        // 载具（freeVehicle=true 时任意载具都走这条）：按载具自己的 rangeType/range/node 校验落点，
        // 满足则允许跨格直达；不满足直接拒。步行仍然要求逐格相邻。
        if (freeRide(cur)) {
            if (!vehicleTargetAllowed(cur, node)) {
                ArknightsApplication.LOGGER.warn("[rlv2] 载具({})无法移动到 {}（rangeType={}）",
                        nodeId, node.getJSONObject("pos"), gridVehicleRangeType(cur));
                return null;
            }
        } else if (route.size() > 1) {
            for (int i = 1; i < route.size(); i++) {
                JSONObject from = nodes.getJSONObject(route.getString(i - 1));
                JSONObject toNode = nodes.getJSONObject(route.getString(i));
                if (from == null || toNode == null) {
                    ArknightsApplication.LOGGER.warn("[rlv2] route 路径节点缺失: {}", route);
                    return null;
                }
                JSONObject toPos = toNode.getJSONObject("pos");
                boolean linked = false;
                JSONArray nextArr = from.getJSONArray("next");
                if (nextArr != null) {
                    for (int k = 0; k < nextArr.size(); k++) {
                        JSONObject e = nextArr.getJSONObject(k);
                        if (e.getIntValue("x") == toPos.getIntValue("x")
                                && e.getIntValue("y") == toPos.getIntValue("y")) {
                            linked = true;
                            break;
                        }
                    }
                }
                if (!linked) {
                    ArknightsApplication.LOGGER.warn("[rlv2] route 路径不相邻: {} -> {} ({})",
                            route.getString(i - 1), route.getString(i), route);
                    return null;
                }
            }
        } else if ("rogue_6".equals(themeOf(cur))) {
            // 步行单格 route ["203"]：也必须与当前格相邻（否则可隔空走到熄日余径 island / 跳格）
            JSONObject curPos = cursor.getJSONObject("position");
            JSONObject toPos = node.getJSONObject("pos");
            if (curPos != null && toPos != null) {
                int man = Math.abs(curPos.getIntValue("x") - toPos.getIntValue("x"))
                        + Math.abs(curPos.getIntValue("y") - toPos.getIntValue("y"));
                if (man > 1) {
                    ArknightsApplication.LOGGER.warn("[rlv2] 徒步目标不相邻（{} → {}，曼哈顿 {}），拒绝",
                            curPos, toPos, man);
                    return null;
                }
            }
        }
        // 扣网格行动力。官方实测（15 条抓包 100% 吻合）：
        //   步行 (isWalk=true)      → 扣「曼哈顿距离」步
        //   装了零件 (isWalk=false)  → 扣「零件的 step 值」步（moveScrapData[scrapId].step，0 或 1）
        // 扣步在 moveInternal 里做（translateRoute 只是纯换算，不落库）
        JSONObject out = new JSONObject(true);
        out.put("to", node.getJSONObject("pos"));
        if (body.getString("stageId") != null) {
            out.put("stageId", body.getString("stageId"));
        } else if (node.getString("stage") != null) {
            out.put("stageId", node.getString("stage"));
        }
        out.put("squad", body.getJSONObject("squad"));
        return out;
    }

    // ───────────────────────────── 局内推进 ─────────────────────────────

    @PostMapping(value = {"/moveTo"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject moveTo(@RequestHeader(value = "secret", required = false) String secret,
                             @RequestBody(required = false) JSONObject body,
                             HttpServletRequest request, HttpServletResponse response) {
        return moveInternal(secret, body, false);
    }

    @PostMapping(value = {"/moveAndBattleStart"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject moveAndBattleStart(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        return moveInternal(secret, body, true);
    }

    private JSONObject moveInternal(String secret, JSONObject body, boolean battle) {
        JSONObject to = body == null ? null : body.getJSONObject("to");
        ArknightsApplication.LOGGER.info("[rlv2] /" + (battle ? "moveAndBattleStart" : "moveTo") + " to=" + to);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
            if (zones == null || zones.isEmpty()) {
                enterFirstZone(userData, cur);
            }
            boolean advanced = false;
            boolean teleported = false;
            JSONObject prevPos = player.getJSONObject("cursor").getJSONObject("position");
            boolean wasAtZoneEnd = isZoneEndAt(cur, prevPos);
            boolean linearMove = isLinearTheme(themeOf(cur));
            // 2026-12-20 r1–r5 线状地图移动校验（官服：首次只能落在最左列入口节点；之后只能走当前节点 next，
            // 含 key:true 的同列纵向边；r5 特殊空区 zone1003 走 module.sky 规则：只能点已揭示节点，不校验 next 邻接）
            if (linearMove && to != null && isCurrentSkyZone(cur)) {
                String skyKey = String.valueOf(to.getIntValue("x") * 100 + to.getIntValue("y"));
                JSONObject skyStateV = skyZoneState(cur, player.getJSONObject("cursor").getIntValue("zone"), false);
                JSONObject skyNodeV = skyStateV == null || skyStateV.getJSONObject("nodes") == null ? null
                        : skyStateV.getJSONObject("nodes").getJSONObject(skyKey);
                if (skyNodeV == null || skyNodeV.getIntValue("state") == 0) {
                    ArknightsApplication.LOGGER.warn("[rlv2] 岁兽残识节点 {} 尚未揭示，拒绝移动", skyKey);
                    return bad("该节点尚未揭示", 1);
                }
            }
            if (linearMove && to != null && isLinearMoveTargetValidatable(cur)) {
                JSONObject targetNode = nodeAtPos(cur, to);
                if (targetNode == null) {
                    return bad("目标节点不存在", 1);
                }
                if (prevPos == null) {
                    int minX = Integer.MAX_VALUE;
                    JSONObject cursorNow = player.getJSONObject("cursor");
                    JSONObject zNow = cur.getJSONObject("map").getJSONObject("zones")
                            .getJSONObject(String.valueOf(cursorNow.getIntValue("zone")));
                    JSONObject nodesNow = zNow == null ? null : zNow.getJSONObject("nodes");
                    if (nodesNow != null) {
                        for (String nk : nodesNow.keySet()) {
                            JSONObject p = nodesNow.getJSONObject(nk).getJSONObject("pos");
                            if (p != null) {
                                minX = Math.min(minX, p.getIntValue("x"));
                            }
                        }
                    }
                    if (to.getIntValue("x") != minX) {
                        ArknightsApplication.LOGGER.warn("[rlv2] 线状图首步必须落在最左列 x={}，收到 {}", minX, to);
                        return bad("只能进入最左列的入口节点", 1);
                    }
                } else {
                    JSONObject here = nodeAtPos(cur, prevPos);
                    boolean linked = false;
                    JSONArray nextArr = here == null ? null : here.getJSONArray("next");
                    if (nextArr != null) {
                        for (int k = 0; k < nextArr.size(); k++) {
                            JSONObject e = nextArr.getJSONObject(k);
                            if (e.getIntValue("x") == to.getIntValue("x")
                                    && e.getIntValue("y") == to.getIntValue("y")) {
                                linked = true;
                                break;
                            }
                        }
                    }
                    if (!linked) {
                        ArknightsApplication.LOGGER.warn("[rlv2] 线状图非法移动 {} -> {}", prevPos, to);
                        return bad("该节点不可到达", 1);
                    }
                }
            }
            // /moveTo（非 gridZone 版）也走同一套载具落点校验，避免绕过 translateRoute
            if (to != null && freeRide(cur)) {
                JSONObject targetNodeCheck = nodeAtPos(cur, to);
                if (targetNodeCheck != null && !vehicleTargetAllowed(cur, targetNodeCheck)) {
                    ArknightsApplication.LOGGER.warn("[rlv2] 载具({})无法移动到 {}（被 range/node 规则拒绝）",
                            gridVehicleRangeType(cur), to);
                    return bad("载具无法移动到该位置", 1);
                }
            }
            if (to != null) {
                // 网格行动力：这里才真正扣（translateRoute 里的计算不落库，之前一直白扣）
                JSONObject gridMod = cur.getJSONObject("module") == null ? null
                        : cur.getJSONObject("module").getJSONObject("gridZone");
                if (gridMod != null && "rogue_6".equals(themeOf(cur))) {
                    JSONObject toNodeForCost = nodeAtPos(cur, to);
                    boolean pursuitTarget = toNodeForCost != null && toNodeForCost.getString("stage") != null
                            && toNodeForCost.getString("stage").startsWith("ro6_c_");
                    if (pursuitTarget) {
                        // 步数归零追猎战斗（ro6_c_*）：moveAndBattleStart 落回追猎节点，不再扣行动力/不触发步数确认
                        gridMod.put("needConfirmStepZero", false);
                        ArknightsApplication.LOGGER.info("[rlv2] 追猎战斗落点 {} 不扣行动力", to);
                    } else {
                    int cost = toNodeForCost == null ? 1 : gridMoveCost(cur, toNodeForCost);
                    boolean zeroStepVehicle = freeRide(cur);
                    if (cost <= 0 && !zeroStepVehicle) {
                        cost = 1;
                    }
                    if (zeroStepVehicle) {
                        // 自由载具：不扣行动力，也不触发「步数为 0」确认
                        gridMod.put("needConfirmStepZero", false);
                        ArknightsApplication.LOGGER.info("[rlv2] 自由载具移动（不扣步数），剩余 {}",
                                gridMod.getIntValue("stepRemain"));
                    } else {
                        int remainSteps = Math.max(0, gridMod.getIntValue("stepRemain") - cost);
                        gridMod.put("stepRemain", remainSteps);
                        // 2026-12-20：特勤任务 Rlv2MoveCostAp（累计消耗行动力，抓包 021-02 mcnist_t_master4_2=21）
                        recInc(cur, "cntMoveCostAp", cost);
                        if (remainSteps == 0) {
                            // 落在层出口（FINAL/EVACUATE）时余 0 不触发步数确认（官服 017-19 实证）
                            JSONObject ntZero = nodeAtPos(cur, to);
                            boolean atExitZero = ntZero != null && (ntZero.getIntValue("type") == 8388608
                                    || ntZero.getIntValue("type") == 16777216 || ntZero.getBooleanValue("zone_end"));
                            gridMod.put("needConfirmStepZero", !atExitZero);
                        }
                        ArknightsApplication.LOGGER.info("[rlv2] 网格步数 -{} → {}", cost, remainSteps);
                    }
                    }
                }
                // r6 曲折密道（DOOR 4194304）：终点落在 DOOR 才传送（路线途经不触发；PRTS「徒步跋涉可以越过」）；
                // 行动力只按「走到入口 DOOR 的步数」扣（已在上面按 to=入口 计算），传送本身不额外扣行动力。
                if ("rogue_6".equals(themeOf(cur)) && to != null) {
                    JSONObject doorEntry = nodeAtPos(cur, to);
                    if (doorEntry != null && doorEntry.getIntValue("type") == 4194304) {
                        JSONObject doorPeer = r6DoorPeer(cur, to);
                        if (doorPeer != null) {
                            long doorTs = ArknightsApplication.getTimestamp();
                            JSONObject fromDoorPos = JSONObject.parseObject(to.toJSONString());
                            // 官服实测（parsed_b_rlv2_2150 015_00）：两端 fts 同时间戳；gz.state 恒 1（不写 gzDone）；
                            // trace 依次追加「入口 DOOR → 配对 DOOR」两条；DOOR 到达计数 +2（cntNodeByType.DOOR）。
                            if (doorEntry.getLongValue("fts") == 0) {
                                doorEntry.put("fts", doorTs);
                            }
                            if (doorPeer.getLongValue("fts") == 0) {
                                doorPeer.put("fts", doorTs);
                            }
                            JSONObject peerPos = doorPeer.getJSONObject("pos");
                            if (peerPos != null) {
                                JSONArray traceD = player.getJSONArray("trace");
                                if (traceD == null) {
                                    traceD = new JSONArray();
                                    player.put("trace", traceD);
                                }
                                JSONObject trDoor = new JSONObject(true);
                                trDoor.put("zone", player.getJSONObject("cursor").getIntValue("zone"));
                                trDoor.put("position", fromDoorPos);
                                traceD.add(trDoor);
                                recIncNodeType(cur, "DOOR");
                                recInc(cur, "cntNodeNonEmpty", 1);
                                to = JSONObject.parseObject(peerPos.toJSONString());
                                teleported = true;
                                if (battle) {
                                    battle = false; // 传送落点是 DOOR，不是战斗
                                }
                                ArknightsApplication.LOGGER.info("[rlv2] 曲折密道传送 {} → {}", fromDoorPos, to);
                            }
                        }
                    }
                }
                player.getJSONObject("cursor").put("position", to);
                // 埋点：乘废品载具移动（MoveByScrap）与同列纵向开拓（OpenRoad）
                JSONObject scrapModMove = cur.getJSONObject("module") == null ? null
                        : cur.getJSONObject("module").getJSONObject("scrap");
                JSONObject activeVeh = scrapModMove == null ? null : scrapModMove.getJSONObject("activeVehicle");
                if (activeVeh != null && !activeVeh.getBooleanValue("isWalk")
                        && activeVeh.getString("instId") != null && !activeVeh.getString("instId").isEmpty()) {
                    recInc(cur, "cntMoveByScrap", 1);
                    // 祭日之契（rogue_6_relic_final_8）：加工品移动后损毁（该载具从零件箱移除并切回步行）
                    if ("rogue_6".equals(themeOf(cur)) && ownedRunRelics(cur).contains("rogue_6_relic_final_8")) {
                        String vid = activeVeh.getString("instId");
                        JSONObject invD = scrapModMove.getJSONObject("inventory");
                        if (invD != null && vid != null) {
                            invD.remove(vid);
                        }
                        JSONObject walkV = new JSONObject(true);
                        walkV.put("isWalk", true);
                        scrapModMove.put("activeVehicle", walkV);
                        recInc(cur, "cntScrapDestroyed", 1);
                        ArknightsApplication.LOGGER.info("[rlv2] 祭日之契：加工品 {} 移动后损毁，切回步行", vid);
                    }
                }
                if (prevPos != null && prevPos.getIntValue("x") == to.getIntValue("x")
                        && prevPos.getIntValue("y") != to.getIntValue("y")) {
                    recInc(cur, "cntOpenRoad", 1);
                }
                if ("rogue_6".equals(themeOf(cur))) {
                    // 羽瞰点（LIGHT 67108864）：到达后 +1 行动力，并把周围 12 格（曼哈顿半径 2）节点揭示/定型
                    JSONObject landedL = nodeAtPos(cur, to);
                    if (landedL != null && landedL.getIntValue("type") == 67108864) {
                        JSONObject gm = cur.getJSONObject("module") == null ? null
                                : cur.getJSONObject("module").getJSONObject("gridZone");
                        if (gm != null) {
                            gm.put("stepRemain", gm.getIntValue("stepRemain") + 1);
                        }
                        r6RevealRadius(cur, "rogue_6", 2);
                        ArknightsApplication.LOGGER.info("[rlv2] 羽瞰点：行动力+1，揭示周围12格（半径2）");
                    }
                    seedGridZoneModule(cur, themeOf(cur));
                }
                // 埋点：按节点类型计数（PassNodeType / PassNodeSkyType / 非空节点 / 特殊区进场记录）
                String nodeTypeName = nodeTypeNameAt(cur, to);
                if (nodeTypeName != null) {
                    recIncNodeType(cur, nodeTypeName);
                    if (!"EMPTY".equals(nodeTypeName)) {
                        recInc(cur, "cntNodeNonEmpty", 1);
                    }
                    if ("SPECIAL_ZONE".equals(nodeTypeName)) {
                        recInc(cur, "cntSpecialZoneEnter", 1);
                        JSONObject recSp = cur.getJSONObject("record");
                        if (recSp == null) {
                            recSp = new JSONObject(true);
                            cur.put("record", recSp);
                        }
                        if (prevPos != null) {
                            recSp.put("spPrevZone", player.getJSONObject("cursor").getIntValue("zone"));
                            recSp.put("spPrevPos", JSONObject.parseObject(prevPos.toJSONString()));
                        }
                    }
                }
                {
                    JSONObject movedNode = nodeAtPos(cur, to);
                    if (movedNode != null) {
                        String skyType = movedNode.getString("_skyType");
                        if (skyType == null) {
                            skyType = movedNode.getString("skyType");
                        }
                        if (skyType != null && !skyType.isEmpty() && !skyType.equals(nodeTypeName)) {
                            recIncNodeType(cur, skyType);
                        }
                        if (movedNode.getLongValue("fts") == 0
                                && (movedNode.getBooleanValue("_isSp") || movedNode.getBooleanValue("isSp")
                                || "SPECIAL_ZONE".equals(nodeTypeName) || "rogue_5".equals(themeOf(cur)))) {
                            recInc(cur, "cntSpZoneNodeUnlock", 1);
                        }
                    }
                }
                JSONArray trace = player.getJSONArray("trace");
                if (trace == null) {
                    trace = new JSONArray();
                    player.put("trace", trace);
                }
                // 官服 trace 元素是 {zone, position}，不是裸 {x,y}；
                // 裸坐标会让客户端的网格插件解析失败 → 地图上「点了没反应」
                // 官服实证（041_10）：fts 在**踏入该格**的这一包就写入
                {
                    String zid0 = String.valueOf(player.getJSONObject("cursor").getIntValue("zone"));
                    JSONObject z0 = cur.getJSONObject("map").getJSONObject("zones").getJSONObject(zid0);
                    JSONObject n0 = z0 == null ? null : z0.getJSONObject("nodes")
                            .getJSONObject(to.getIntValue("x") * 100 + to.getIntValue("y") + "");
                    if (n0 != null && n0.getLongValue("fts") == 0) {
                        n0.put("fts", ArknightsApplication.getTimestamp());
                    }
                }
                // 官服实证（041_10）：fts 在踏入该格这一包写入
                {
                    String zid0 = String.valueOf(player.getJSONObject("cursor").getIntValue("zone"));
                    JSONObject z0 = cur.getJSONObject("map").getJSONObject("zones").getJSONObject(zid0);
                    JSONObject n0 = z0 == null ? null : z0.getJSONObject("nodes")
                            .getJSONObject(to.getIntValue("x") * 100 + to.getIntValue("y") + "");
                    if (n0 != null && n0.getLongValue("fts") == 0) {
                        n0.put("fts", ArknightsApplication.getTimestamp());
                    }
                }
                // 追猎战斗落点与当前格相同（cursor 已在追猎节点）：不重复追加 trace（官方 012_00 trace 长度不变）
                boolean samePosMove = prevPos != null && prevPos.getIntValue("x") == to.getIntValue("x")
                        && prevPos.getIntValue("y") == to.getIntValue("y");
                if (!samePosMove) {
                    JSONObject traceEntry = new JSONObject(true);
                    traceEntry.put("zone", player.getJSONObject("cursor").getIntValue("zone"));
                    traceEntry.put("position", to);
                    trace.add(traceEntry);
                }
                // 岁兽残识战斗：官方把 sky 战斗关卡写到 map 节点的 stage（客户端 moveAndBattleStart 带 stageId）
                if (battle && body != null && body.getString("stageId") != null && isCurrentSkyZone(cur)) {
                    JSONObject ndSkyB = nodeAtPos(cur, to);
                    if (ndSkyB != null) {
                        ndSkyB.put("stage", body.getString("stageId"));
                    }
                }
                // ⚠ 已删除「站在终点再走一步就进下一层」：官服是 selectChoice 选 *_final*_数字 才进层，
                // 旧逻辑会把玩家瞬移到新层的旧坐标 → 地图突变、出口消失（2026-11-06 修）
            }
            if (!advanced) {
                if (teleported) {
                    // 曲折密道传送：落点是另一个 DOOR 节点，不触发场景/战斗，直接 WAIT_MOVE 可继续走
                    player.put("state", "WAIT_MOVE");
                    player.put("pending", new JSONArray());
                    if ("rogue_6".equals(themeOf(cur))) {
                        revealAroundCursor(cur, themeOf(cur), 1);
                        seedGridZoneModule(cur, themeOf(cur));
                    }
                } else if (battle) {
                    player.put("state", "PENDING");
                    player.put("pending", buildBattlePending(cur));
                } else {
                    pushNodePending(cur);
                // 走到某格后，紧邻这一圈的未定型格才显现内容（r6 网格；r1–r5 线状图不做可见性揭示）
                if ("rogue_6".equals(themeOf(cur))) {
                    revealAroundCursor(cur, themeOf(cur), 1);
                    seedGridZoneModule(cur, themeOf(cur));
                }
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            if (battle) {
                result.put("battleId", UUID.randomUUID().toString());
            }
            return result;
        }
    }

    /**
     * 到达节点后触发内容。官服实测（gridZone/moveTo 219 条）：
     *   - 战斗节点 → 响应里没有 pending（客户端自己弹「开始作战」，再调 moveAndBattleStart）
     *   - 商店节点 → pending BATTLE_SHOP（54 条）
     *   - 事件节点 → pending SCENE（115 条）
     * 之前只按主题的 SHOP/INCIDENT/REST 位判断，而 rogue_6 没有 SHOP 位（商店是 BATTLE_SHOP/SCRAP_SHOP），
     * 得偿所愿/失与得/先行一步/狭路相逢/命运所指 等也都不匹配 → 踩上去什么都不发生。
     * 改成按节点类型名分类。
     */
    /**
     * 点进「未定型占位(256)」时才定型（只改被点的这一格，避免每走一步刷新整片地图）：
     *   visibility=2（未知的凶戾）→ 战斗：type 1/2 + stage，客户端随后调 moveAndBattleStart
     *   visibility=1（未知的诡秘）→ 事件：不期而遇/安全角落/得偿所愿/失与得/诡意行商 → 推 SCENE
     */
    private static void resolveClickedPlaceholder(JSONObject cur, String theme) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject pos = player.getJSONObject("cursor").getJSONObject("position");
        JSONObject node = nodeAtPos(cur, pos);
        if (node == null || node.getIntValue("type") != 256) {
            return;
        }
        JSONObject details = themeDetails(theme);
        int level = currentLevel(cur);
        String prefix = themePrefix(theme);
        JSONObject stages = details == null ? null : details.getJSONObject("stages");
        java.util.List<String> normalPool = new java.util.ArrayList<>();
        java.util.List<String> elitePool = new java.util.ArrayList<>();
        if (stages != null) {
            String np = prefix + "_n_" + level + "_";
            String ep = prefix + "_e_" + level + "_";
            for (String id : stages.keySet()) {
                if (id.startsWith(np)) {
                    normalPool.add(id);
                } else if (id.startsWith(ep)) {
                    elitePool.add(id);
                }
            }
        }
        java.util.Collections.sort(normalPool);
        java.util.Collections.sort(elitePool);
        java.util.Random rnd = new java.util.Random(
                (String.valueOf(node.get("index")) + ":" + level + ":" + theme).hashCode());
        if (node.getIntValue("visibility") == 2) {
            boolean elite = rnd.nextDouble() < 0.25;
            java.util.List<String> pool = elite && !elitePool.isEmpty() ? elitePool : normalPool;
            if (pool == null || pool.isEmpty()) {
                pool = elitePool.isEmpty() ? normalPool : elitePool;
            }
            if (pool != null && !pool.isEmpty()) {
                node.put("stage", pool.get(rnd.nextInt(pool.size())));
            }
            node.put("type", elite ? 2 : 1);
        } else {
            String[] rawPool = {"INCIDENT", "INCIDENT", "REST", "SHOP", "TREASURE", "ENTERTAINMENT",
                    "WISH", "SACRIFICE", "BATTLE_SHOP"};
            java.util.List<String> validPool = new java.util.ArrayList<>();
            for (String cand : rawPool) {
                if (com.hypergryph.arknights.core.function.RogueMapGen.isAllowedNodeType(theme, cand)) {
                    validPool.add(cand);
                }
            }
            if (validPool.isEmpty()) {
                validPool.add("INCIDENT");
            }
            String name = validPool.get(rnd.nextInt(validPool.size()));
            int bit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(theme, name);
            node.put("type", bit == 0 ? 32 : bit);
            node.remove("stage");
        }
        // 事件/商店类必须带 realContent.scene，否则客户端画不出图标（「点一下就消失」）
        if (node.getIntValue("type") != 1 && node.getIntValue("type") != 2
                && node.getIntValue("type") != 4) {
            String scene = sceneForTypeName(theme, typeNameOf(theme, node.getIntValue("type")),
                    String.valueOf(node.get("index")));
            if (scene != null) {
                JSONObject rc = new JSONObject(true);
                rc.put("scene", scene);
                if (WRITE_REALCONTENT) {
                node.put("realContent", rc);
                }
            }
        }
        node.put("visibility", 0);
        // 官服形态：已定型的事件/商店格必须带 realContent.scene，否则客户端画不出图标
        if (node.getIntValue("type") != 1 && node.getIntValue("type") != 2
                && node.getIntValue("type") != 4) {
            String sc = sceneForTypeName(theme, typeNameOf(theme, node.getIntValue("type")),
                    String.valueOf(node.get("index")));
            if (sc != null) {
                JSONObject rc = new JSONObject(true);
                rc.put("scene", sc);
                node.put("realContent", rc);
                ArknightsApplication.LOGGER.info("[rlv2] 写入 realContent.scene={}", sc);
            }
        }
        ArknightsApplication.LOGGER.info("[rlv2] 点击未定型格 {} → type={}（vis={}）",
                node.get("index"), node.getIntValue("type"), node.getIntValue("visibility"));
    }

    /**
     * 官服实证（抓包 041_05 / 041_09）：
     * 玩家**打完战斗 / 离开场景 / 离开商店**后，服务端一次性把「前方 BFS 深度 2 内」的
     * 未定型格(256) 定型，并把 visibility 置 0（完全揭示）。
     * 也就是说：揭示发生在「结算」时，而不是每次移动时 —— 所以地图不会每步重绘。
     */
    /** 结局分支标记（沙盘α/β、怦然信标、谒日之祈/祭日之契） */
    private static JSONObject endingFlags(JSONObject cur) {
        JSONObject flags = cur.getJSONObject("_endingFlags");
        if (flags == null) {
            flags = new JSONObject(true);
            flags.put("sandbox", false);   // 沙盘α/β（结局2 前提）
            flags.put("beacon", false);    // 怦然信标（结局3 前提，可进第6层）
            flags.put("prayer", false);    // 谒日之祈 + 祭日之契（结局4 前提）
            cur.put("_endingFlags", flags);
        }
        return flags;
    }

    /** 按选择 id 记录结局分支（选项 id 里带关键词就置位） */
    private static void noteEndingChoice(JSONObject cur, String choice) {
        if (choice == null) {
            return;
        }
        String c = choice.toLowerCase();
        JSONObject flags = endingFlags(cur);
        boolean changed = false;
        // 真实数据里没有 sandbox/beacon 字样，结局分支就是 *_end2_* / *_end3_* / *_end4_*
        if (c.contains("_end2")) {
            changed |= !flags.getBooleanValue("sandbox");
            flags.put("sandbox", true);
        }
        if (c.contains("_end3")) {
            changed |= !flags.getBooleanValue("beacon");
            flags.put("beacon", true);
        }
        if (c.contains("_end4")) {
            changed |= !flags.getBooleanValue("prayer");
            flags.put("prayer", true);
            changed |= !flags.getBooleanValue("ro5_end5");
            flags.put("ro5_end5", true);
        }
        if (c.contains("ro2_bossb")) {
            changed |= !flags.getBooleanValue("ro2_end3");
            flags.put("ro2_end3", true);
        }
        if (c.contains("ro2_bossc")) {
            changed |= !flags.getBooleanValue("ro2_end4");
            flags.put("ro2_end4", true);
        }
        if ("choice_ro3_story1_2".equals(c) || c.contains("ro4_end1_") || c.contains("ro5_end1_")) {
            JSONObject rec = cur.getJSONObject("record");
            if (rec == null) {
                rec = new JSONObject(true);
                cur.put("record", rec);
            }
            JSONArray feats = rec.getJSONArray("endingFeatures");
            if (feats == null) {
                feats = new JSONArray();
                rec.put("endingFeatures", feats);
            }
            String th = themeOf(cur);
            String feat = th + "_feature_ending_2";
            if (!feats.contains(feat)) {
                feats.add(feat);
                changed = true;
            }
        }
        if (changed) {
            JSONObject player = cur.getJSONObject("player");
            if (player != null) {
                player.put("chgEnding", true);
            }
            refreshBossStagesForEndingChange(cur, themeOf(cur));
            ArknightsApplication.LOGGER.info("[rlv2] 结局分支标记更新: {}", flags.toJSONString());
        }
    }

    private static void revealAroundCursor(JSONObject cur, String theme, int depth) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        String zid = String.valueOf(cursor.getIntValue("zone"));
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zone = zones == null ? null : zones.getJSONObject(zid);
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null) {
            return;
        }
        // 已走访坐标 = trace + 当前
        java.util.Set<String> visited = new java.util.HashSet<>();
        JSONArray trace = player.getJSONArray("trace");
        if (trace != null) {
            for (int i = 0; i < trace.size(); i++) {
                JSONObject t = trace.getJSONObject(i);
                JSONObject tp = t == null ? null : t.getJSONObject("position");
                Integer tz = t == null ? null : t.getInteger("zone");
                if (tp != null && (tz == null || tz.intValue() == cursor.getIntValue("zone"))) {
                    visited.add(tp.getIntValue("x") + "," + tp.getIntValue("y"));
                }
            }
        }
        JSONObject cp = cursor.getJSONObject("position");
        visited.add(cp.getIntValue("x") + "," + cp.getIntValue("y"));

        int level = currentLevel(cur);
        for (String nk : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(nk);
            if (n == null || n.getIntValue("type") != 256) {
                continue;
            }
            JSONObject pos = n.getJSONObject("pos");
            int x = pos.getIntValue("x");
            int y = pos.getIntValue("y");
            // 与任一走访格直接相邻（四邻接）
            boolean adjacent = visited.contains((x + 1) + "," + y) || visited.contains((x - 1) + "," + y)
                    || visited.contains(x + "," + (y + 1)) || visited.contains(x + "," + (y - 1));
            if (adjacent) {
                resolvePlaceholderNode(n, theme, level);
            }
        }
    }

    // ───────────────────── rogue_6 误入奇境·黑潭侧层（zone_portal_normal_*）─────────────────────

    private static boolean isR6PortalZone(JSONObject cur) {
        JSONObject z = currentZoneObj(cur);
        String id = z == null ? null : z.getString("id");
        return id != null && id.startsWith("zone_portal_normal_");
    }

    /** 扣 1 件加工品（零件箱第一件）；没有则返回 false */
    private static boolean consumeOneScrap(JSONObject cur) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        JSONObject inv = scrap == null ? null : scrap.getJSONObject("inventory");
        if (inv == null || inv.isEmpty()) {
            return false;
        }
        String first = null;
        for (String k : inv.keySet()) {
            first = k;
            break;
        }
        if (first == null) {
            return false;
        }
        inv.remove(first);
        return true;
    }

    /** r6 误入奇境 TELEPORT「成功了」→ 黑潭侧层（扣 1 加工品；独立 AP；通关返回原层节点） */
    private static boolean enterR6PortalZone(JSONObject cur) {
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        int fromZone = cursor.getIntValue("zone");
        JSONObject fromPos = cursor.getJSONObject("position");
        if (!consumeOneScrap(cur)) {
            ArknightsApplication.LOGGER.warn("[rlv2] 黑潭入口：没有可用加工品，拒绝进入");
            return false;
        }
        int level = currentLevel(cur);
        JSONObject tpl = com.hypergryph.arknights.core.function.RogueMapGen.generateR6PortalZone(
                String.valueOf(cur.getJSONObject("game") == null ? "" : cur.getJSONObject("game").get("seed")) + ":portal",
                level);
        if (tpl == null) {
            return false;
        }
        int index = 1000 + zones.size();
        while (zones.containsKey(String.valueOf(index))) {
            index++;
        }
        tpl.put("index", index);
        zones.put(String.valueOf(index), tpl);
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null) {
            rec = new JSONObject(true);
            cur.put("record", rec);
        }
        rec.put("_r6PortalPrevZone", fromZone);
        rec.put("_r6PortalPrevPos", fromPos == null ? null : JSONObject.parseObject(fromPos.toJSONString()));
        JSONObject gm = cur.getJSONObject("module") == null ? null : cur.getJSONObject("module").getJSONObject("gridZone");
        if (gm != null) {
            rec.put("_r6PortalPrevStep", gm.getIntValue("stepRemain"));
        }
        JSONObject entryPos = new JSONObject(true);
        entryPos.put("x", 0);
        entryPos.put("y", 0);
        cursor.put("zone", index);
        cursor.put("position", entryPos);
        JSONArray trace = player.getJSONArray("trace");
        if (trace == null) {
            trace = new JSONArray();
            player.put("trace", trace);
        }
        JSONObject tr = new JSONObject(true);
        tr.put("zone", index);
        tr.put("position", entryPos);
        trace.add(tr);
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        seedGridZoneModule(cur, "rogue_6");
        if (gm != null) {
            gm.put("stepRemain", 6);
            gm.put("needConfirmStepZero", false);
        }
        ArknightsApplication.LOGGER.info("[rlv2] 进入误入奇境黑潭侧层 {} index={} 返回点 zone={} pos={}（扣1加工品）",
                tpl.getString("id"), index, fromZone, fromPos);
        return true;
    }

    /** 黑潭侧层 BOSS 通关 → 返回原层原节点并恢复行动力 */
    private static boolean returnFromR6Portal(JSONObject cur) {
        if (!isR6PortalZone(cur)) {
            return false;
        }
        JSONObject rec = cur.getJSONObject("record");
        if (rec == null || !rec.containsKey("_r6PortalPrevZone")) {
            return false;
        }
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        cursor.put("zone", rec.getIntValue("_r6PortalPrevZone"));
        JSONObject prev = rec.getJSONObject("_r6PortalPrevPos");
        cursor.put("position", prev == null ? null : JSONObject.parseObject(prev.toJSONString()));
        int prevStep = rec.getIntValue("_r6PortalPrevStep");
        rec.remove("_r6PortalPrevZone");
        rec.remove("_r6PortalPrevPos");
        rec.remove("_r6PortalPrevStep");
        player.put("pending", new JSONArray());
        player.put("state", "WAIT_MOVE");
        seedGridZoneModule(cur, "rogue_6");
        JSONObject gm = cur.getJSONObject("module") == null ? null : cur.getJSONObject("module").getJSONObject("gridZone");
        if (gm != null) {
            gm.put("stepRemain", prevStep);
            gm.put("needConfirmStepZero", false);
        }
        ArknightsApplication.LOGGER.info("[rlv2] 黑潭通关 → 返回 zone={} pos={}（行动力恢复 {}）",
                cursor.getIntValue("zone"), cursor.get("position"), prevStep);
        return true;
    }

    // ───────────────────── rogue_6 曲折密道 / 羽瞰点 ─────────────────────

    /** 消耗 1 张留存招募券（r5 焚香点烛/燃烛）；返回是否成功 */
    private static boolean consumeStashTicket(JSONObject cur) {
        JSONObject inv = cur.getJSONObject("inventory");
        JSONArray stashed = inv == null ? null : inv.getJSONArray("stashRecruit");
        if (stashed == null || stashed.isEmpty()) {
            return false;
        }
        String removed = stashed.getString(stashed.size() - 1);
        stashed.remove(stashed.size() - 1);
        ArknightsApplication.LOGGER.info("[rlv2] 消耗 1 张留存招募券 {}（剩 {} 张）", removed, stashed.size());
        return true;
    }

    /** 熄日余径普通战斗胜利的“出土文物？”：从本主题非 final 收藏品里随机取一个 */
    private static String randomIslandRelicId(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject relics = details == null ? null : details.getJSONObject("relics");
        if (relics == null) {
            return null;
        }
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (String k : relics.keySet()) {
            JSONObject one = relics.getJSONObject(k);
            String id = one == null ? null : one.getString("id");
            if (id == null) {
                id = k;
            }
            if (id.contains("_relic_") && !id.contains("_final_")) {
                ids.add(id);
            }
        }
        return ids.isEmpty() ? null : ids.get(RANDOM.nextInt(ids.size()));
    }

    /** 恢复被“流窜居民”占据的节点（清 attach，还原原类型/原 stage） */
    private static void restoreBubbleNode(JSONObject n) {
        if (n == null) {
            return;
        }
        JSONArray at = n.getJSONArray("attach");
        if (at == null || at.isEmpty()) {
            return;
        }
        if (n.containsKey("_origType")) {
            n.put("type", n.getIntValue("_origType"));
            n.remove("_origType");
        }
        if (n.containsKey("_origStage")) {
            n.put("stage", n.getString("_origStage"));
            n.remove("_origStage");
        } else if (n.getString("stage") != null
                && (n.getString("stage").startsWith("ro6_t_8") || n.getString("stage").startsWith("ro6_t_9"))) {
            n.remove("stage");
        }
        n.remove("attach");
    }

    /** 居民据点胜利：驱逐全区域流窜居民，恢复所有被占据节点 */
    private static void clearAllBubbles(JSONObject cur) {
        JSONObject z = currentZoneObj(cur);
        JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
        if (nodes == null) {
            return;
        }
        int n = 0;
        for (String k : nodes.keySet()) {
            JSONObject nd = nodes.getJSONObject(k);
            if (nd != null && nd.getJSONArray("attach") != null && !nd.getJSONArray("attach").isEmpty()) {
                restoreBubbleNode(nd);
                n++;
            }
        }
        if (n > 0) {
            ArknightsApplication.LOGGER.info("[rlv2] 居民据点胜利：驱逐 {} 个流窜居民，恢复节点", n);
        }
    }

    /** r6 加工品入账（FINAL/EVACUATE/事件奖励用；官方 G_01 普通加工品，上限 10） */
    private static void grantScrapOnce(JSONObject cur, String theme) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        if (scrap == null) {
            return;
        }
        JSONObject inv = scrap.getJSONObject("inventory");
        if (inv == null) {
            inv = new JSONObject(true);
            scrap.put("inventory", inv);
        }
        int limit = scrap.getIntValue("limit");
        if (limit <= 0) {
            limit = 10;
        }
        if (inv.size() >= limit) {
            return;
        }
        int n = 1;
        while (inv.containsKey("s_" + n)) {
            n++;
        }
        JSONObject one = new JSONObject(true);
        one.put("instId", "s_" + n);
        one.put("id", theme + "_scrap_G_01");
        one.put("value", 2);
        one.put("useCnt", 0);
        one.put("ts", ArknightsApplication.getTimestamp());
        inv.put("s_" + n, one);
        ArknightsApplication.LOGGER.info("[rlv2] 获得加工品 {}（s_{}）", theme + "_scrap_G_01", n);
    }

    /** 找同一区域内与给定 DOOR 节点成对的另一个 DOOR（按节点 index 升序两两配对；官方 2 个/层） */
    private static JSONObject r6DoorPeer(JSONObject cur, JSONObject doorPos) {
        if (doorPos == null) {
            return null;
        }
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zone = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null) {
            return null;
        }
        java.util.List<String> doorIds = new java.util.ArrayList<>();
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            if (n != null && n.getIntValue("type") == 4194304) {
                doorIds.add(k);
            }
        }
        if (doorIds.size() < 2) {
            return null;
        }
        doorIds.sort((a, b) -> {
            try {
                return Integer.compare(Integer.parseInt(a), Integer.parseInt(b));
            } catch (Exception e) {
                return a.compareTo(b);
            }
        });
        int idx = -1;
        for (int i = 0; i < doorIds.size(); i++) {
            JSONObject n = nodes.getJSONObject(doorIds.get(i));
            JSONObject p = n == null ? null : n.getJSONObject("pos");
            if (p != null && p.getIntValue("x") == doorPos.getIntValue("x")
                    && p.getIntValue("y") == doorPos.getIntValue("y")) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            return null;
        }
        int peer = (idx % 2 == 0) ? idx + 1 : idx - 1;
        if (peer < 0 || peer >= doorIds.size()) {
            return null;
        }
        return nodes.getJSONObject(doorIds.get(peer));
    }

    /** rogue_6 羽瞰点/视野揭示：把光标周围曼哈顿距离 ≤ radius 的未定型格定型并设 visibility=0 */
    private static void r6RevealRadius(JSONObject cur, String theme, int radius) {
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        JSONObject cp = cursor == null ? null : cursor.getJSONObject("position");
        if (cp == null) {
            return;
        }
        JSONObject z = currentZoneObj(cur);
        JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
        if (nodes == null) {
            return;
        }
        int cx = cp.getIntValue("x");
        int cy = cp.getIntValue("y");
        int level = currentLevel(cur);
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject p = n == null ? null : n.getJSONObject("pos");
            if (p == null) {
                continue;
            }
            int man = Math.abs(p.getIntValue("x") - cx) + Math.abs(p.getIntValue("y") - cy);
            if (man > radius) {
                continue;
            }
            if (n.getIntValue("type") == 256) {
                resolvePlaceholderNode(n, theme, level);
            }
            if (n.getIntValue("visibility") != 0) {
                n.put("visibility", 0);
            }
        }
    }

    /** 把一格 256 定型：vis=2（凶戾）→ 战斗；vis=1（诡秘）→ 事件/商店 */
    /** 按类型名挑一个该主题真实存在的 *_enter 场景（确定性：节点 index 哈希） */
    private static String sceneForTypeName(String theme, String typeName, String nodeIndex) {
        JSONObject details = themeDetails(theme);
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        if (scenes == null || typeName == null) {
            return null;
        }
        // 类型 → 场景关键词（rogue_6 实测前缀）
        String[] tokens;
        switch (typeName) {
            case "REST": tokens = new String[]{"_rest_enter", "_rest"}; break;
            case "WISH": tokens = new String[]{"_wish_enter", "_wish"}; break;
            case "SACRIFICE": tokens = new String[]{"_sacrifice1_enter", "_sacrifice"}; break;
            case "EXPEDITION": tokens = new String[]{"_scout_enter", "_scout"}; break;
            case "PORTAL": tokens = new String[]{"_portal", "enter"}; break;
            case "EVACUATE": tokens = new String[]{"_evacuate_enter", "_evacuate"}; break;
            case "FINAL": tokens = new String[]{"_final1_enter", "_final"}; break;
            case "DUEL": tokens = new String[]{"_duel", "enter"}; break;
            case "STORY": tokens = new String[]{"_lokk", "_story", "_fin", "enter"}; break;
            case "INCIDENT": tokens = new String[]{"_normal1_enter", "_surprise_enter", "_relic", "_bomb", "_task", "_sala", "_normal"}; break;
            default: tokens = new String[]{"enter"};
        }
        for (String tok : tokens) {
            for (String k : scenes.keySet()) {
                if (k.contains(tok) && k.endsWith("enter")) {
                    return k;
                }
            }
            for (String k : scenes.keySet()) {
                if (k.contains(tok)) {
                    return k;
                }
            }
        }
        // 兜底：任何 *_enter
        for (String k : scenes.keySet()) {
            if (k.endsWith("_enter")) {
                return k;
            }
        }
        return null;
    }

    private static void resolvePlaceholderNode(JSONObject node, String theme, int level) {
        JSONObject details = themeDetails(theme);
        String prefix = themePrefix(theme);
        JSONObject stages = details == null ? null : details.getJSONObject("stages");
        java.util.List<String> normalPool = new java.util.ArrayList<>();
        java.util.List<String> elitePool = new java.util.ArrayList<>();
        if (stages != null) {
            String np = prefix + "_n_" + level + "_";
            String ep = prefix + "_e_" + level + "_";
            for (String id : stages.keySet()) {
                if (id.startsWith(np)) {
                    normalPool.add(id);
                } else if (id.startsWith(ep)) {
                    elitePool.add(id);
                }
            }
        }
        java.util.Collections.sort(normalPool);
        java.util.Collections.sort(elitePool);
        java.util.Random rnd = new java.util.Random(
                (String.valueOf(node.get("index")) + ":" + level + ":" + theme).hashCode());
        if (node.getIntValue("visibility") == 2) {
            boolean elite = rnd.nextDouble() < 0.25;
            java.util.List<String> pool = elite && !elitePool.isEmpty() ? elitePool : normalPool;
            if (pool == null || pool.isEmpty()) {
                pool = elitePool.isEmpty() ? normalPool : elitePool;
            }
            if (pool != null && !pool.isEmpty()) {
                node.put("stage", pool.get(rnd.nextInt(pool.size())));
            }
            node.put("type", elite ? 2 : 1);
        } else {
            String[] rawPool = {"INCIDENT", "INCIDENT", "REST", "SHOP", "TREASURE", "ENTERTAINMENT",
                    "WISH", "SACRIFICE", "BATTLE_SHOP"};
            java.util.List<String> validPool = new java.util.ArrayList<>();
            for (String cand : rawPool) {
                if (com.hypergryph.arknights.core.function.RogueMapGen.isAllowedNodeType(theme, cand)) {
                    validPool.add(cand);
                }
            }
            if (validPool.isEmpty()) {
                validPool.add("INCIDENT");
            }
            String name = validPool.get(rnd.nextInt(validPool.size()));
            int bit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(theme, name);
            node.put("type", bit == 0 ? 32 : bit);
            node.remove("stage");
        }
        node.put("visibility", 0);   // 揭示后完全可见（官服 200/202/301 都是 vis=0）
    }

    /** 官服标记「已经过」的字段：map.zones.nodes[id].fts = 完成时间戳（抓包 041_05/041_13 实证） */
    /** 实验开关：false = 不写 fts（用于定位「节点消失」的元凶） */
    private static final boolean WRITE_FTS = false;
    /** 实验开关：false = 不写 realContent */
    private static final boolean WRITE_REALCONTENT = true;

    private static void markNodeFinished(JSONObject cur) {
        if (!WRITE_FTS) {
            // 保底：完成的事件格恢复成「未定型」外观 —— 客户端按 type=256 + visibility=1 画「未知的诡秘」，
            // 节点永远可见；是否已消费由服务端 player.cleared 记着。
            JSONObject pl = cur.getJSONObject("player");
            JSONObject ps = pl.getJSONObject("cursor").getJSONObject("position");
            JSONObject nd = nodeAtPos(cur, ps);
            if (nd != null) {
                int t = nd.getIntValue("type");
                if (t != 1 && t != 2 && t != 4 && t != 268435456 && t != 8388608 && t != 16777216) {
                    nd.put("type", 256);
                    nd.put("visibility", 1);
                    nd.remove("fts");
                    nd.remove("realContent");
                }
            }
            return;
        }
        JSONObject player = cur.getJSONObject("player");
        JSONObject pos = player.getJSONObject("cursor").getJSONObject("position");
        JSONObject node = nodeAtPos(cur, pos);
        if (node != null && node.getLongValue("fts") == 0) {
            node.put("fts", ArknightsApplication.getTimestamp());
            ArknightsApplication.LOGGER.info("[rlv2] 节点 {} 完成，写入 fts", node.get("index"));
        }
    }

    /** 把当前格的 gridZone.state 置 2（官服：退出选项时） */
    private static void markCurrentState2(JSONObject cur) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        String zid = String.valueOf(cursor.getIntValue("zone"));
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zone = zones == null ? null : zones.getJSONObject(zid);
        if (zone == null) {
            return;
        }
        String nid = cursor.getJSONObject("position").getIntValue("x") * 100
                + cursor.getJSONObject("position").getIntValue("y") + "";
        JSONObject gz = cur.getJSONObject("module");
        JSONObject gzs = gz == null ? null : gz.getJSONObject("gridZone");
        JSONObject gzZones = gzs == null ? null : gzs.getJSONObject("zones");
        JSONObject gzZone = gzZones == null ? null : gzZones.getJSONObject(zone.getString("id"));
        JSONObject gzNode = gzZone == null ? null : gzZone.getJSONObject("nodes");
        JSONObject target = gzNode == null ? null : gzNode.getJSONObject(nid);
        if (target != null) {
            target.put("state", 2);
        }
        JSONObject mapNode = zone.getJSONObject("nodes").getJSONObject(nid);
        if (mapNode != null) {
            mapNode.put("gzDone", 1);
        }
    }

    /** 节点是否已经完成（有 fts） */
    private static boolean nodeFinished(JSONObject node) {
        return node != null && node.getLongValue("fts") > 0;
    }

    /** 已触发过的节点（防重复触发）：官服靠节点上的 fts 判定 */
    /**
     * 节点去重：记录**在本局 cur 里**（`_cleared`，不下发），因此天然按局隔离，
     * 不会像之前写在 player 上那样跨局残留。
     */
    private static final boolean DEDUPE_ENABLED = true;

    private static boolean markClearedOnce(JSONObject cur, JSONObject pos) {
        if (!DEDUPE_ENABLED) {
            return false;
        }
        JSONArray cleared = cur.getJSONArray("_cleared");
        if (cleared == null) {
            cleared = new JSONArray();
            cur.put("_cleared", cleared);
        }
        // 官服 r1–r5 每层坐标会重复（每层都从 (0,0) 起步）→ 去重键必须带 zone，
        // 否则上层走过的 (2,0) 会让下一层同坐标节点被误判「已触发」而跳过（r4 回放实证）
        int zkey = cur.getJSONObject("player").getJSONObject("cursor").getIntValue("zone");
        String key = zkey + ":" + pos.getIntValue("x") * 100 + pos.getIntValue("y");
        for (int i = 0; i < cleared.size(); i++) {
            if (key.equals(cleared.getString(i))) {
                return true;
            }
        }
        cleared.add(key);
        return false;
    }



    private static void pushNodePending(JSONObject cur) {
        String theme = cur.getJSONObject("game").getString("theme");
        if (isCurrentSkyZone(cur)) {
            pushSkyNodePending(cur);
            return;
        }
        // 点进来的那一格如果是「未定型占位(256)」，此刻才定型（只改这一格）
        resolveClickedPlaceholder(cur, theme);
        JSONObject player = cur.getJSONObject("player");
        JSONObject pos = player.getJSONObject("cursor").getJSONObject("position");
        int type = cursorNodeType(cur);
        String typeName = nodeTypeNameAt(cur, pos);
        boolean empty = type == 268435456;
        // 先清空残留 pending：否则上一节点的 SCENE/BATTLE 会一直挂着，看起来像「节点不触发」或「触发错节点」
        player.put("pending", new JSONArray());

        // r6 曲折密道 / 羽瞰点：节点本身无场景，效果在 moveInternal 落点处理（传送/揭示+行动力），直接 WAIT_MOVE
        if ("rogue_6".equals(theme) && ("DOOR".equals(typeName) || "LIGHT".equals(typeName))) {
            player.put("state", "WAIT_MOVE");
            ArknightsApplication.LOGGER.info("[rlv2] r6 特殊节点 {} 到达 → WAIT_MOVE（传送/羽瞰点效果已在 moveInternal 处理）", typeName);
            return;
        }

        // r5 误入奇境（SPECIAL_ZONE 1048576）：按层/节点选 portal 场景（f1→portal1、f3 202→portal3、f4→portal2、f7→portal5）
        if ("rogue_5".equals(theme) && "SPECIAL_ZONE".equals(typeName)) {
            JSONObject ndSpz = nodeAtPos(cur, pos);
            String sidSpz = r5SpecialZoneScene(cur, ndSpz);
            JSONArray scSpz = buildSceneById(cur, sidSpz);
            if (scSpz == null) {
                scSpz = buildSceneByPrefix(cur, sidSpz);
            }
            if (scSpz != null) {
                player.put("pending", scSpz);
                player.put("state", "PENDING");
                ArknightsApplication.LOGGER.info("[rlv2] r5 误入奇境 → 场景 {}", sidSpz);
                return;
            }
        }

        // r4 去伪存真（ALCHEMY）：进节点先推 ALCHEMY 待办（客户端随后调 /rlv2/alchemy；leave=1 时若是层出口则进下一层）
        if ("ALCHEMY".equals(typeName)) {
            JSONObject alchemy = new JSONObject(true);
            alchemy.put("isEnd", 0);
            alchemy.put("canAlchemy", true);
            JSONObject alcContent = new JSONObject(true);
            alcContent.put("alchemy", alchemy);
            JSONObject alcPend = new JSONObject(true);
            alcPend.put("index", "e_24");
            alcPend.put("type", "ALCHEMY");
            alcPend.put("content", alcContent);
            JSONArray alcArr = new JSONArray();
            alcArr.add(alcPend);
            player.put("pending", alcArr);
            player.put("state", "PENDING");
            ArknightsApplication.LOGGER.info("[rlv2] 落在去伪存真节点 → 推 ALCHEMY 待办");
            return;
        }
        // r5 得偿所愿（WISH）用宝箱场景（scene_ro5_chest_enter）；指点迷津（STASHED_RECRUIT）用营地场景
        if ("rogue_5".equals(theme) && "WISH".equals(typeName)) {
            JSONArray scW = buildSceneById(cur, "scene_ro5_chest_enter");
            if (scW == null) {
                scW = buildSceneByPrefix(cur, "scene_ro5_chest_enter");
            }
            if (scW != null) {
                player.put("pending", scW);
                player.put("state", "PENDING");
                return;
            }
        }
        if ("rogue_5".equals(theme) && "STASHED_RECRUIT".equals(typeName)) {
            JSONArray scS = buildSceneById(cur, "scene_ro5_camp2_enter");
            if (scS == null) {
                scS = buildSceneByPrefix(cur, "scene_ro5_camp2_enter");
            }
            if (scS != null) {
                player.put("pending", scS);
                player.put("state", "PENDING");
                return;
            }
        }

        // r2 误入奇境（PORTAL 8192）：场景 scene_ro2_teleport_enter → 瞥视 → teleport_3 进入绀碧摇篮侧层
        if ("rogue_2".equals(theme) && "PORTAL".equals(typeName)) {
            JSONArray scP = buildSceneById(cur, "scene_ro2_teleport_enter");
            if (scP == null) {
                scP = buildSceneByPrefix(cur, "scene_ro2_teleport_enter");
            }
            if (scP != null) {
                player.put("pending", scP);
                player.put("state", "PENDING");
                return;
            }
        }

        // r3 树篱之途（PORTAL 8192）：场景 scene_ro3_portalsample_enter → 「树上就不能走吗？」TELEPORT → 深埋迷境
        if ("rogue_3".equals(theme) && "PORTAL".equals(typeName)) {
            JSONArray scP3 = buildSceneById(cur, "scene_ro3_portalsample_enter");
            if (scP3 == null) {
                scP3 = buildSceneByPrefix(cur, "scene_ro3_portalsample_enter");
            }
            if (scP3 != null) {
                player.put("pending", scP3);
                player.put("state", "PENDING");
                return;
            }
        }

        // r4 思维边界（PORTAL 8192）：场景 scene_ro4_nportal1_enter → 「进入其中」TELEPORT → 诡谲断章
        if ("rogue_4".equals(theme) && "PORTAL".equals(typeName)) {
            JSONArray scP4 = buildSceneById(cur, "scene_ro4_nportal1_enter");
            if (scP4 == null) {
                scP4 = buildSceneByPrefix(cur, "scene_ro4_nportal1_enter");
            }
            if (scP4 != null) {
                player.put("pending", scP4);
                player.put("state", "PENDING");
                return;
            }
        }

        // r6 L5 命运所指（STORY_HIDDEN，持沙盘α+β 时生成 3 个）：
        //   1 个「窥视箱中」→ scene_ro6_end2_enter；2 个「好奇心与死」→ scene_ro6_end1_enter
        if ("rogue_6".equals(theme) && currentLevel(cur) == 5
                && ("STORY_HIDDEN".equals(typeName) || "STORY".equals(typeName))
                && nodeAtPos(cur, pos) != null && !nodeAtPos(cur, pos).getBooleanValue("_end2Boss")) {
            String fateSid = nodeAtPos(cur, pos).getBooleanValue("_end1Fate")
                    ? "scene_ro6_end1_enter" : "scene_ro6_end2_enter";
            JSONArray sc2 = buildSceneById(cur, fateSid);
            if (sc2 == null) {
                sc2 = buildSceneByPrefix(cur, fateSid);
            }
            if (sc2 != null) {
                player.put("pending", sc2);
                player.put("state", "PENDING");
                return;
            }
        }

        // r6 L6 命运所指（STORY_HIDDEN）：结局3/4「灾厄之口」削弱事件 scene_ro6_end3_enter
        if ("rogue_6".equals(theme) && currentLevel(cur) == 6
                && ("STORY_HIDDEN".equals(typeName) || "STORY".equals(typeName))) {
            JSONArray sc3 = buildSceneById(cur, "scene_ro6_end3_enter");
            if (sc3 == null) {
                sc3 = buildSceneByPrefix(cur, "scene_ro6_end3_enter");
            }
            if (sc3 != null) {
                player.put("pending", sc3);
                player.put("state", "PENDING");
                return;
            }
        }

        // r5 f7 明灭顶·命运所指（STORY 节点 400）：大狩维天 scene_ro5_end4_enter
        if ("rogue_5".equals(theme) && currentLevel(cur) == 7
                && ("STORY".equals(typeName) || "STORY_HIDDEN".equals(typeName))) {
            JSONArray scG = buildSceneById(cur, "scene_ro5_end4_enter");
            if (scG == null) {
                scG = buildSceneByPrefix(cur, "scene_ro5_end4_enter");
            }
            if (scG != null) {
                player.put("pending", scG);
                player.put("state", "PENDING");
                return;
            }
        }

        // r6 误入奇境（PORTAL 8192）：场景 scene_ro6_portal{层}{a/b}_enter（a/b 按节点 index 哈希）
        if ("rogue_6".equals(theme) && "PORTAL".equals(typeName)) {
            int lvP6 = currentLevel(cur);
            String nodeIdx6 = String.valueOf(nodeAtPos(cur, pos) == null ? "0" : nodeAtPos(cur, pos).get("index"));
            String ab = (Math.abs(nodeIdx6.hashCode()) % 2 == 0) ? "a" : "b";
            String sidP6 = "scene_ro6_portal" + lvP6 + ab + "_enter";
            JSONArray scP6 = buildSceneById(cur, sidP6);
            if (scP6 == null) {
                scP6 = buildSceneByPrefix(cur, sidP6);
            }
            if (scP6 != null) {
                player.put("pending", scP6);
                player.put("state", "PENDING");
                return;
            }
        }

        // r6 熄日余径·命运所指（_bigButton）：大红按钮事件 scene_ro6_end4_enter → `_1` → `_3` 进入灰坑 ro6_s_1
        if ("rogue_6".equals(theme) && nodeAtPos(cur, pos) != null && nodeAtPos(cur, pos).getBooleanValue("_bigButton")) {
            JSONArray scB = buildSceneById(cur, "scene_ro6_end4_enter");
            if (scB == null) {
                scB = buildSceneByPrefix(cur, "scene_ro6_end4_enter");
            }
            if (scB != null) {
                player.put("pending", scB);
                player.put("state", "PENDING");
                return;
            }
        }

        // 古堡馈赠（rogue_1 的 TREASURE 位）：官服是进场景（scene_treasure1_enter → choice_treasure1_1 → leave），
        // 离开出口才会进下一层；之前直接发收藏品 + WAIT_MOVE 导致 r1 f2/f4 出口永远卡住。
        int treasureBit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(theme, "TREASURE");
        if (!empty && treasureBit != 0 && type == treasureBit) {
            if ("rogue_1".equals(theme)) {
                int lvT = currentLevel(cur);
                String sidT = lvT <= 2 ? "scene_treasure1_enter" : "scene_treasure2_enter";
                JSONObject detailsT = themeDetails(theme);
                JSONObject scenesT = detailsT == null ? null : detailsT.getJSONObject("choiceScenes");
                if (scenesT != null && !scenesT.containsKey(sidT)) {
                    sidT = "scene_treasure1_enter";
                }
                JSONArray scT = buildSceneById(cur, sidT);
                if (scT == null) {
                    scT = buildSceneByPrefix(cur, sidT);
                }
                if (scT != null) {
                    player.put("pending", scT);
                    player.put("state", "PENDING");
                    return;
                }
            }
            String relic = randomRelic(theme, cur);
            if (relic != null) {
                addRelic(cur, relic, 1);
            }
            player.put("state", "WAIT_MOVE");
            return;
        }

        // r6 专用商店：EMPLOY 应急助力（干员）/ SCRAP_SHOP 秘境行商（零件）
        if ("rogue_6".equals(theme) && ("EMPLOY".equals(typeName) || "SCRAP_SHOP".equals(typeName))) {
            player.put("pending", buildR6SpecialShop(cur, "EMPLOY".equals(typeName) ? "employ" : "scrap"));
            player.put("state", "PENDING");
            return;
        }
        // 商店类：SHOP / BATTLE_SHOP
        if ("SHOP".equals(typeName) || "BATTLE_SHOP".equals(typeName)) {
            player.put("pending", buildShopPending(cur));
            player.put("state", "PENDING");
            return;
        }

        // 战斗类 / 空洞 / 层终点门（8388608）：不在这里起内容，客户端会调 moveAndBattleStart 或直接继续前进
        if ("BATTLE_NORMAL".equals(typeName) || "BATTLE_ELITE".equals(typeName)
                || "BATTLE_BOSS".equals(typeName) || "BATTLE_SAVAGE".equals(typeName)
                || "BATTLE".equals(typeName)) {
            JSONObject bn = nodeAtPos(cur, pos);
            ArknightsApplication.LOGGER.info("[rlv2] 落在作战节点 type={} stage={} visibility={} —— 等客户端调 moveAndBattleStart",
                    bn == null ? -1 : bn.getIntValue("type"),
                    bn == null ? null : bn.getString("stage"), bn == null ? -1 : bn.getIntValue("visibility"));
        }
        if (empty || "BATTLE_NORMAL".equals(typeName) || "BATTLE_ELITE".equals(typeName)
                || "BATTLE_BOSS".equals(typeName) || "BATTLE_SAVAGE".equals(typeName)
                || "BATTLE".equals(typeName)) {
            player.put("state", "WAIT_MOVE");
            return;
        }

        // 未知位兜底：带 stage 的当作战（客户端点它会走 moveAndBattleStart），没 stage 的当事件
        if (typeName == null) {
            JSONObject curNode = nodeAtPos(cur, pos);
            String st = curNode == null ? null : curNode.getString("stage");
            if (st != null && !st.isEmpty()) {
                player.put("state", "WAIT_MOVE");
                return;
            }
            JSONArray fallback = buildScenePending(cur);
            if (fallback != null) {
                player.put("pending", fallback);
                player.put("state", "PENDING");
            } else {
                player.put("state", "WAIT_MOVE");
            }
            return;
        }
        // 险路尽头：官服就开 scene_ro<主题>_final1_enter（抓包 035 实证），
        // 里面选 *_final*_数字 才进下一层（抓包 006_06）
        // ——不要再当空节点跳过，否则「点了不传送」
        // 其余按事件处理（INCIDENT / REST / WISH / SACRIFICE / EXPEDITION / PORTAL /
        // EVACUATE / LIGHT / DOOR …）
        if (markClearedOnce(cur, pos)) {
            ArknightsApplication.LOGGER.info("[rlv2] 节点 {} 已在 cleared 里 → 不再触发", pos);
            player.put("state", "WAIT_MOVE");   // 已经触发过，不重复开事件
            return;
        }
        ArknightsApplication.LOGGER.info("[rlv2] 触发判定：typeName={} cleared未命中，准备建场景", typeName);
        // 兜底：确保事件格带 realContent.scene，否则 buildScenePending 可能返回 null（点了没反应）
        {
            JSONObject nd = nodeAtPos(cur, pos);
            if (nd != null && nd.getJSONObject("realContent") == null) {
                String sc = sceneForTypeName(theme, typeName, String.valueOf(nd.get("index")));
                if (sc != null) {
                    JSONObject rc = new JSONObject(true);
                    rc.put("scene", sc);
                    nd.put("realContent", rc);
                }
            }
        }
        JSONArray scene = buildScenePending(cur);
        if (scene == null) {
            // 兜底：直接用节点 realContent 里的 sceneId 构造 SCENE 待办
            JSONObject nd2 = nodeAtPos(cur, pos);
            JSONObject rc2 = nd2 == null ? null : nd2.getJSONObject("realContent");
            String sid = rc2 == null ? null : rc2.getString("scene");
            if (sid == null) {
                sid = sceneForTypeName(theme, typeName, String.valueOf(nd2 == null ? "0" : nd2.get("index")));
            }
            if (sid != null) {
                scene = buildSceneById(cur, sid);
            }
        }
        if (scene != null) {
            player.put("pending", scene);
            player.put("state", "PENDING");
            ArknightsApplication.LOGGER.info("[rlv2] 已推 SCENE 待办，数量={}", scene.size());
        } else {
            ArknightsApplication.LOGGER.info("[rlv2] 场景构建失败 → WAIT_MOVE（typeName={}）", typeName);
            player.put("state", "WAIT_MOVE");
        }
    }

    private static String nextSceneId(String theme, String choiceId) {
        JSONObject details = themeDetails(theme);
        if (details == null || choiceId == null) {
            return null;
        }
        JSONObject choices = details.getJSONObject("choices");
        JSONObject scenes = details.getJSONObject("choiceScenes");
        JSONObject def = choices == null ? null : choices.getJSONObject(choiceId);
        if (def == null || scenes == null) {
            return null;
        }
        String next = def.getString("nextSceneId");
        if (next == null || next.isEmpty() || !scenes.containsKey(next)) {
            return null;
        }
        return next;
    }

    private static boolean choiceTriggersBattle(String theme, String choiceId) {
        if (choiceId == null) {
            return false;
        }
        JSONObject details = themeDetails(theme);
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        JSONObject def = choices == null ? null : choices.getJSONObject(choiceId);
        if (def == null) {
            return false;
        }
        if ("battle".equalsIgnoreCase(def.getString("icon"))) {
            return true;
        }
        JSONObject display = def.getJSONObject("displayData");
        return display != null && "battle".equalsIgnoreCase(display.getString("funcIconId"));
    }

    /**
     * 2026-12-20：抓包实证的 sceneId → 真实 choices / choiceAdditional / 动态 nextScene 表
     * （来源：CN 38.7.61 抓包 + 历次 GF/B 抓包；文件 data/rlv2_scene_choices.json）。
     * 官方大量「结果场景」并不仅提供 choice_leave：如 scene_ro5_portal1_1 有 portal1_2/portal1_4、
     * scene_ro5_chest_3 有 chest_9/10/5；旧实现把它们一律折叠成 leave → 真实客户端点不到后续选项。
     */
    private static JSONObject SCENE_CHOICES;

    private static synchronized JSONObject sceneChoiceTable() {
        if (SCENE_CHOICES == null) {
            String path = System.getProperty("user.dir") + "/data/rlv2_scene_choices.json";
            try {
                SCENE_CHOICES = JSONObject.parseObject(
                        new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                                java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[rlv2] 读取 rlv2_scene_choices.json 失败: {}", e.toString());
                SCENE_CHOICES = new JSONObject(true);
            }
        }
        return SCENE_CHOICES;
    }

    private static JSONObject sceneChoiceDef(String sceneId) {
        JSONObject table = sceneChoiceTable();
        JSONObject scenes = table == null ? null : table.getJSONObject("scenes");
        return scenes == null || sceneId == null ? null : scenes.getJSONObject(sceneId);
    }

    /** 当前 pending 里的 SCENE id（用于查动态 nextScene 表） */
    private static String currentSceneId(JSONObject cur) {
        JSONObject player = cur == null ? null : cur.getJSONObject("player");
        JSONArray pending = player == null ? null : player.getJSONArray("pending");
        if (pending == null) {
            return null;
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject p = pending.getJSONObject(i);
            if (p == null || !"SCENE".equals(p.getString("type"))) {
                continue;
            }
            JSONObject sc = p.getJSONObject("content") == null ? null : p.getJSONObject("content").getJSONObject("scene");
            if (sc != null && sc.getString("id") != null) {
                return sc.getString("id");
            }
        }
        return null;
    }

    /** 选项后的下一段场景：优先抓包实证的 (当前场景, choice) → nextScene，其次 choices 表 nextSceneId */
    private static String nextSceneForChoice(JSONObject cur, String theme, String choice) {
        String curScene = currentSceneId(cur);
        JSONObject table = sceneChoiceTable();
        JSONObject trans = table == null ? null : table.getJSONObject("transitions");
        if (curScene != null && trans != null) {
            JSONObject m = trans.getJSONObject(curScene);
            if (m != null && m.containsKey(choice)) {
                String ns = m.getString(choice);
                if (ns != null && !ns.isEmpty()) {
                    return ns;
                }
                // 抓包显示该选项后没有新的 SCENE（直接 WAIT_MOVE / 进层 / DRAW_COPPER 等）
                return null;
            }
        }
        return nextSceneId(theme, choice);
    }

    private static JSONArray buildSceneByPrefix(JSONObject cur, String sceneId) {
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        if (choices == null) {
            return null;
        }
        // ① 抓包实证表优先：任何场景（含结果场景）都按官方真实 choices/choiceAdditional 构建
        JSONObject sdef = sceneChoiceDef(sceneId);
        if (sdef != null) {
            JSONArray ids = sdef.getJSONArray("choices");
            if (ids != null && !ids.isEmpty()) {
                JSONObject choiceMap = new JSONObject(true);
                JSONObject additional = new JSONObject(true);
                JSONObject addTable = sdef.getJSONObject("additional");
                for (int i = 0; i < ids.size(); i++) {
                    String cid = ids.getString(i);
                    JSONObject def = choices.getJSONObject(cid);
                    if (def != null && "HIDDEN".equals(def.getString("type"))) {
                        continue;
                    }
                    choiceMap.put(cid, 1);
                    JSONObject extra = new JSONObject(true);
                    JSONObject ex = addTable == null ? null : addTable.getJSONObject(cid);
                    if (ex != null) {
                        extra = JSONObject.parseObject(ex.toJSONString());
                    } else {
                        extra.put("rewards", new JSONArray());
                        extra.put("costs", new JSONArray());
                    }
                    additional.put(cid, extra);
                }
                if (!choiceMap.isEmpty()) {
                    JSONObject scene = new JSONObject(true);
                    scene.put("id", sceneId);
                    scene.put("choices", choiceMap);
                    scene.put("choiceAdditional", additional);
                    JSONObject content = new JSONObject(true);
                    content.put("scene", scene);
                    JSONObject pending = new JSONObject(true);
                    pending.put("index", "e_6");
                    pending.put("type", "SCENE");
                    pending.put("content", content);
                    JSONArray arr = new JSONArray();
                    arr.add(pending);
                    return arr;
                }
            }
        }
        // 官服语义（参考实现实证）：只有 _enter 结尾的是决策页，其余是结果确认页，
        // 结果页仅提供 choice_leave，否则选项的 nextSceneId 会自引用成死循环
        if (!sceneId.endsWith("_enter")) {
            JSONObject leaveMap = new JSONObject(true);
            leaveMap.put("choice_leave", 1);
            JSONObject leaveExtra = new JSONObject(true);
            leaveExtra.put("rewards", new JSONArray());
            leaveExtra.put("costs", new JSONArray());
            JSONObject leaveAdditional = new JSONObject(true);
            leaveAdditional.put("choice_leave", leaveExtra);
            JSONObject sceneLeave = new JSONObject(true);
            sceneLeave.put("id", sceneId);
            sceneLeave.put("choices", leaveMap);
            sceneLeave.put("choiceAdditional", leaveAdditional);
            JSONObject contentLeave = new JSONObject(true);
            contentLeave.put("scene", sceneLeave);
            JSONObject pendingLeave = new JSONObject(true);
            pendingLeave.put("index", "e_6");
            pendingLeave.put("type", "SCENE");
            pendingLeave.put("content", contentLeave);
            JSONArray arrLeave = new JSONArray();
            arrLeave.add(pendingLeave);
            return arrLeave;
        }
        String prefix = sceneId.startsWith("scene_") ? sceneId.substring(6) : sceneId;
        if (prefix.endsWith("_enter")) {
            prefix = prefix.substring(0, prefix.length() - 6);
        }
        String choicePrefix = "choice_" + prefix;
        JSONObject choiceMap = new JSONObject(true);
        JSONObject additional = new JSONObject(true);
        for (String cid : choices.keySet()) {
            if (!cid.startsWith(choicePrefix)) {
                continue;
            }
            JSONObject def = choices.getJSONObject(cid);
            if ("HIDDEN".equals(def.getString("type"))) {
                continue;
            }
            choiceMap.put(cid, 1);
            JSONObject extra = new JSONObject(true);
            extra.put("rewards", new JSONArray());
            extra.put("costs", new JSONArray());
            additional.put(cid, extra);
        }
        if (choiceMap.isEmpty()) {
            choiceMap.put("choice_leave", 1);
            JSONObject extra = new JSONObject(true);
            extra.put("rewards", new JSONArray());
            extra.put("costs", new JSONArray());
            additional.put("choice_leave", extra);
        }
        JSONObject scene = new JSONObject(true);
        scene.put("id", sceneId);
        scene.put("choices", choiceMap);
        scene.put("choiceAdditional", additional);
        JSONObject content = new JSONObject(true);
        content.put("scene", scene);
        JSONObject pending = new JSONObject(true);
        pending.put("index", "e_6");
        pending.put("type", "SCENE");
        pending.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pending);
        return arr;
    }

    /** 普通商店可上架的 RELIC 分类（按官服 168-03 / 1206b / 1104 等抓包实证；不含结局/诅咒/初始类） */
    private static boolean shopRelicCategoryAllowed(String theme, String rest) {
        if (rest == null) {
            return false;
        }
        switch (theme) {
            case "rogue_1":
                // 官服 r1 商店：职业/分队/典训类（p/a/r），不卖 q/n/sp/c/m 等事件/结局遗物
                return rest.startsWith("p") || rest.startsWith("a") || rest.startsWith("r");
            case "rogue_2":
                return rest.startsWith("fight_") || rest.startsWith("grace_");
            case "rogue_3":
                return rest.startsWith("legacy_") || rest.startsWith("boss_");
            case "rogue_4":
                return rest.startsWith("legacy_") || rest.startsWith("fight_")
                        || rest.startsWith("book_") || rest.startsWith("hand_") || rest.startsWith("res_");
            case "rogue_5":
                return rest.startsWith("legacy_") || rest.startsWith("explore_");
            case "rogue_6":
                return rest.startsWith("assign_") || rest.startsWith("legacy_")
                        || rest.startsWith("fight_") || rest.startsWith("cargo_");
            default:
                return false;
        }
    }

    private static int shopRelicPrice(String theme, String rest, String rarity) {
        if (rest != null && rest.startsWith("boss_")) {
            return 1;                          // r3 首领遗物，官服商店 1 源石锭
        }
        if (rest != null && rest.startsWith("hand_")) {
            return 16;
        }
        if ("rogue_5".equals(theme) && rest != null && rest.startsWith("legacy_")) {
            return 4 + 2 * RANDOM.nextInt(3);  // r5 legacy 实测 4/6/8
        }
        if ("SUPER_RARE".equals(rarity)) {
            return 16;
        }
        if ("RARE".equals(rarity)) {
            return 12;
        }
        return 8;
    }

    /**
     * 生成普通商店货物（官服口径，2026-12-21 修）：
     * <ul>
     *   <li>从「全量道具定义」里按主题可上架分类抽取，<b>绝不卖</b> 目标生命(theme_hp)/源石锭(theme_gold)/
     *       希望/人口/护盾等资源货币，也不卖玩家已拥有的遗物；</li>
     *   <li>可上架：各主题指定 RELIC 分类 + 招募券 + 支援道具 + 主题特殊货物
     *       （r4 碎片 fragment、r5 change_copper_*、r6 零件 scrap）；</li>
     *   <li>价格按官服抓包：券 4、支援道具 8、遗物 8/12/16（r3 首领 1、r5 legacy 4/6/8）、碎片 4/6/8、零件 4~12。</li>
     * </ul>
     */
    private static JSONArray generateShopGoods(String theme, JSONObject details, String goldId, int n) {
        JSONArray goods = new JSONArray();
        if (details == null) {
            details = themeDetails(theme);   // 兜底：测试/缺省调用直接用主题全量表
        }
        JSONObject items = details == null ? null : details.getJSONObject("items");
        // 注意：这里传进来的 details 是 roguelike_topic_table 的静态主题定义（relics/recruitTickets 是
        // 全量定义表），不是玩家当前持有的物品；不能拿它当“已拥有”过滤，否则会把所有遗物/支援道具滤空。
        java.util.Set<String> ownedRelicIds = new java.util.HashSet<>();
        java.util.Set<String> ownedToolIds = new java.util.HashSet<>();
        java.util.List<String> relicIds = new java.util.ArrayList<>();
        java.util.List<String> ticketIds = new java.util.ArrayList<>();
        java.util.List<String> toolIds = new java.util.ArrayList<>();
        java.util.List<String> extraIds = new java.util.ArrayList<>();
        if (items != null) {
            String pfx = theme + "_";
            for (String id : items.keySet()) {
                JSONObject it = items.getJSONObject(id);
                if (it == null || id == null || !id.startsWith(pfx)) {
                    continue;
                }
                String type = it.getString("type");
                String rest = id.substring(pfx.length());
                if ("RELIC".equals(type)) {
                    if (rest.startsWith("relic_")) {
                        rest = rest.substring("relic_".length());
                    }
                    if (!shopRelicCategoryAllowed(theme, rest)) {
                        continue;
                    }
                    if (ownedRelicIds.contains(id)) {
                        continue;
                    }
                    relicIds.add(id);
                } else if ("RECRUIT_TICKET".equals(type)) {
                    if (rest.contains("custom")) {
                        continue;
                    }
                    ticketIds.add(id);
                } else if ("ACTIVE_TOOL".equals(type)) {
                    if (ownedToolIds.contains(id)) {
                        continue;
                    }
                    toolIds.add(id);
                } else if ("FRAGMENT".equals(type) && "rogue_4".equals(theme)) {
                    extraIds.add(id);
                } else if ("SCRAP".equals(type) && "rogue_6".equals(theme)) {
                    extraIds.add(id);
                } else if ("rogue_5".equals(theme) && rest.startsWith("change_copper_")) {
                    extraIds.add(id);
                }
            }
        }
        java.util.Set<String> used = new java.util.HashSet<>();
        for (int i = 0; i < n; i++) {
            String itemId = null;
            int price = 8;
            // 类别权重：遗物 45% / 招募券 20% / 支援道具 15% / 主题特殊 20%（某类空则顺延）
            int roll = RANDOM.nextInt(100);
            if (roll < 45 && !relicIds.isEmpty()) {
                itemId = pickUnused(relicIds, used);
                if (itemId != null && itemId.startsWith(theme + "_")) {
                    JSONObject it = items.getJSONObject(itemId);
                    String rest = itemId.substring((theme + "_").length());
                    if (rest.startsWith("relic_")) {
                        rest = rest.substring("relic_".length());
                    }
                    price = shopRelicPrice(theme, rest, it == null ? "NORMAL" : it.getString("rarity"));
                }
            } else if (roll < 65 && !ticketIds.isEmpty()) {
                itemId = pickUnused(ticketIds, used);
                price = 4;
            } else if (roll < 80 && !toolIds.isEmpty()) {
                itemId = pickUnused(toolIds, used);
                price = 8;
            } else if (!extraIds.isEmpty()) {
                itemId = pickUnused(extraIds, used);
                if (itemId != null) {
                    JSONObject it = items.getJSONObject(itemId);
                    String tp = it == null ? "" : String.valueOf(it.getString("type"));
                    if ("FRAGMENT".equals(tp)) {
                        price = 4 + 2 * RANDOM.nextInt(3);   // 4/6/8
                    } else if ("SCRAP".equals(tp)) {
                        price = 4 + 2 * RANDOM.nextInt(5);   // 4/6/8/10/12
                    } else {
                        price = 8;                            // r5 change
                    }
                }
            }
            if (itemId == null) {
                // 兜底：依次从仍可用的池里挑；都空则跳过（不再拿 hp/gold 凑数）
                if (!relicIds.isEmpty()) {
                    itemId = pickUnused(relicIds, used);
                    price = 8;
                } else if (!ticketIds.isEmpty()) {
                    itemId = pickUnused(ticketIds, used);
                    price = 4;
                } else if (!toolIds.isEmpty()) {
                    itemId = pickUnused(toolIds, used);
                    price = 8;
                } else if (!extraIds.isEmpty()) {
                    itemId = pickUnused(extraIds, used);
                    price = 8;
                }
            }
            if (itemId == null) {
                // 表未加载（离线单测/极端兜底）：给主题确实存在的支援道具/招募券，绝不再回退 hp/gold
                if (items == null) {
                    if (i % 2 == 0) {
                        itemId = theme + "_active_tool_" + (1 + (i / 2) % 6);
                        price = 8;
                    } else {
                        itemId = theme + "_recruit_ticket_sniper";
                        price = 4;
                    }
                } else {
                    continue;
                }
            }
            JSONObject good = new JSONObject(true);
            good.put("index", String.valueOf(goods.size()));
            good.put("itemId", itemId);
            good.put("count", 1);
            good.put("priceId", goldId);
            good.put("priceCount", freeShop() ? 0 : price);
            good.put("origCost", price);
            good.put("displayPriceChg", false);
            good.put("_retainDiscount", 1);
            goods.add(good);
        }
        // PRTS：沙盘β「大概率在第Ⅰ层到第Ⅲ层的诡意行商中以 1 源石锭的价格出售」
        // （rogue_6 专用；结局2 维度重构 的关键道具）
        if ("rogue_6".equals(theme) && !goods.isEmpty() && RANDOM.nextInt(100) < 60
                && !ownedRelicIds.contains("rogue_6_relic_final_2")) {
            int slot = RANDOM.nextInt(goods.size());
            JSONObject g2 = goods.getJSONObject(slot);
            g2.put("itemId", "rogue_6_relic_final_2");
            g2.put("count", 1);
            g2.put("priceId", goldId);
            g2.put("priceCount", freeShop() ? 0 : 1);
            g2.put("origCost", 1);
        }
        return goods;
    }

    /** 从候选池随机取一个本次商店尚未用过的 itemId（优先不重复；都重复则允许重复） */
    private static String pickUnused(java.util.List<String> pool, java.util.Set<String> used) {
        if (pool == null || pool.isEmpty()) {
            return null;
        }
        for (int tries = 0; tries < 8; tries++) {
            String id = pool.get(RANDOM.nextInt(pool.size()));
            if (!used.contains(id)) {
                used.add(id);
                return id;
            }
        }
        String id = pool.get(RANDOM.nextInt(pool.size()));
        used.add(id);
        return id;
    }

    private static JSONArray buildShopPending(JSONObject cur) {
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        String goldId = gameConst == null ? theme + "_gold" : gameConst.getString("goldItemId");
        int level = currentLevel(cur);

        JSONArray goods = generateShopGoods(theme, details, goldId, 5);
        // 官服 168-03 实证：r3 商店固定含「抗干扰指数(rogue_3_vision_item)」「预测图腾(rogue_3_totem_R_*)」两类特殊货物
        if ("rogue_3".equals(theme) && goods != null) {
            JSONArray g3 = new JSONArray();
            String[][] sp3 = {{"rogue_3_vision_item", "8", "12"}, {"rogue_3_totem_R_L5", "8", "12"}};
            for (int i = 0; i < sp3.length; i++) {
                JSONObject g = new JSONObject(true);
                g.put("index", String.valueOf(i));
                g.put("itemId", sp3[i][0]);
                g.put("count", 1);
                g.put("priceId", goldId);
                g.put("priceCount", freeShop() ? 0 : intOrDefault(sp3[i][1], 8));
                g.put("origCost", intOrDefault(sp3[i][2], 12));
                g.put("displayPriceChg", true);
                g.put("_retainDiscount", 1);
                g3.add(g);
            }
            int keep = 4;
            for (int i = 0; i < goods.size() && keep > 0; i++, keep--) {
                g3.add(goods.getJSONObject(i));
            }
            for (int i = 0; i < g3.size(); i++) {
                g3.getJSONObject(i).put("index", String.valueOf(i));
            }
            goods = g3;
        }
        Random rnd = null;
        JSONObject relics = null;
        java.util.List<String> relicIds = new java.util.ArrayList<>();
        if (relics != null) {
            for (String k : relics.keySet()) {
                String id = relics.getJSONObject(k).getString("id");
                if (isRealRelicId(id) && !id.contains("_final_")) {
                    relicIds.add(id);
                }
            }
        }
        JSONObject tickets = details == null ? null : details.getJSONObject("recruitTickets");
        java.util.List<String> ticketIds = tickets == null
                ? new java.util.ArrayList<>() : new java.util.ArrayList<>(tickets.keySet());

        // 官服实测（2026-12-20 r3 168-03）：r2+ 商店 pending = BATTLE_SHOP + content.battleShop，
        // bank={open:true,canPut:false,canWithdraw:false,withdraw:0,cost:1,withdrawLimit:12}，id=default_shop。
        // r1 老主题仍用 SHOP + content.shop + 可存取 bank。
        boolean r1Shop = "rogue_1".equals(theme);
        JSONObject bank = new JSONObject(true);
        bank.put("open", true);
        bank.put("canPut", r1Shop);
        bank.put("canWithdraw", r1Shop);
        bank.put("withdraw", 0);
        bank.put("cost", 1);
        if (!r1Shop) {
            bank.put("withdrawLimit", 12);
        }
        if (goods != null) {
            for (int gi = 0; gi < goods.size(); gi++) {
                JSONObject g = goods.getJSONObject(gi);
                g.put("_retainDiscount", 1);
                if (!g.containsKey("displayPriceChg")) {
                    g.put("displayPriceChg", false);
                }
                if (!g.containsKey("origCost")) {
                    g.put("origCost", g.getIntValue("priceCount"));
                }
            }
        }
        JSONObject shop = new JSONObject(true);
        shop.put("bank", bank);
        shop.put("id", r1Shop ? ("zone_" + level + "_shop") : "default_shop");
        shop.put("goods", goods);
        shop.put("_done", false);
        JSONObject content = new JSONObject(true);
        content.put(r1Shop ? "shop" : "battleShop", shop);
        JSONObject pending = new JSONObject(true);
        pending.put("index", "e_3");
        pending.put("type", r1Shop ? "SHOP" : "BATTLE_SHOP");
        pending.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pending);
        return arr;
    }

    /** r6 专用商店：EMPLOY 应急助力（char_* 干员货物）/ SCRAP_SHOP 秘境行商（零件货物）；bank 全关、content.battleShop */
    private static JSONArray buildR6SpecialShop(JSONObject cur, String kind) {
        int level = currentLevel(cur);
        JSONObject details = themeDetails("rogue_6");
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        String goldId = gameConst == null ? "rogue_6_gold" : gameConst.getString("goldItemId");
        JSONArray goods = new JSONArray();
        if ("employ".equals(kind)) {
            String[][] emp = {
                    {"char_510_amedic", "0"}, {"char_509_acast", "0"}, {"char_508_aguard", "0"},
                    {"char_430_fartth", "4"}, {"char_4145_ulpia", "4"}, {"char_1020_reed2", "4"},
                    {"char_4226_veen", "4"}, {"char_1040_blaze2", "4"}};
            for (int i = 0; i < emp.length; i++) {
                int price = intOrDefault(emp[i][1], 4);
                JSONObject g = new JSONObject(true);
                g.put("index", String.valueOf(i));
                g.put("itemId", emp[i][0]);
                g.put("count", 1);
                g.put("priceId", goldId);
                g.put("priceCount", freeShop() ? 0 : price);
                g.put("origCost", price);
                g.put("displayPriceChg", false);
                g.put("_retainDiscount", 1);
                goods.add(g);
            }
        } else {
            String[][] scrap = {
                    {"rogue_6_scrap_M_05", "4"}, {"rogue_6_scrap_M_13", "4"}, {"rogue_6_scrap_G_05", "6"},
                    {"rogue_6_scrap_G_14", "6"}, {"rogue_6_scrap_G_07", "12"}, {"rogue_6_scrap_P_01", "4"}};
            for (int i = 0; i < scrap.length; i++) {
                int price = intOrDefault(scrap[i][1], 4);
                JSONObject g = new JSONObject(true);
                g.put("index", String.valueOf(i));
                g.put("itemId", scrap[i][0]);
                g.put("count", 1);
                g.put("priceId", goldId);
                g.put("priceCount", freeShop() ? 0 : price);
                g.put("origCost", price);
                g.put("displayPriceChg", false);
                g.put("_retainDiscount", 1);
                goods.add(g);
            }
        }
        JSONObject bank = new JSONObject(true);
        bank.put("open", false);
        bank.put("canPut", false);
        bank.put("canWithdraw", false);
        bank.put("withdraw", 0);
        bank.put("cost", 0);
        JSONObject shop = new JSONObject(true);
        shop.put("bank", bank);
        shop.put("id", "zone_" + level + ("employ".equals(kind) ? "_employ" : "_scrap_shop_a"));
        shop.put("goods", goods);
        shop.put("_done", false);
        if ("scrap".equals(kind)) {
            shop.put("recycleCount", 1);
        }
        JSONObject content = new JSONObject(true);
        content.put("battleShop", shop);
        JSONObject pending = new JSONObject(true);
        pending.put("index", "e_3");
        pending.put("type", "BATTLE_SHOP");
        pending.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pending);
        return arr;
    }

    /** 结局/终局/开局/复活 类场景：只能由结局流程打开，普通节点不能抽到 */
    private static boolean isEndingScene(String id) {
        if (id == null) {
            return true;
        }
        if (id.contains("startbuff") || id.contains("_revive")) {
            return true;
        }
        // rogue_6『制图桌』是普通不期而遇事件（scene_ro6_end5_*），不是结局场景
        if (id.contains("_end5_")) {
            return false;
        }
        return java.util.regex.Pattern.compile(".*_end\\d*.*").matcher(id).matches();
    }

    /**
     * 战斗节点必须有 stage：官方模板里有些战斗格 stage 是空的（未揭示），
     * 直接进战斗会拿到 stageId=null → 客户端进不去（表现为「点了没反应」）。
     * 这里按层从官方关卡池里确定性补一个（同节点每次一样）。
     */
    private static void ensureBattleStages(JSONObject cur, String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject stages = details == null ? null : details.getJSONObject("stages");
        JSONObject zones = cur.getJSONObject("map") == null ? null
                : cur.getJSONObject("map").getJSONObject("zones");
        if (stages == null || zones == null) {
            return;
        }
        String prefix = themePrefix(theme);
        for (String zk : zones.keySet()) {
            JSONObject zoneObj = zones.getJSONObject(zk);
            JSONObject nodes = zoneObj == null ? null : zoneObj.getJSONObject("nodes");
            if (nodes == null) {
                continue;
            }
            int zLevel = currentLevel(cur);
            String zoneIdStr = zoneObj.getString("id");
            if (zoneIdStr != null && !zoneIdStr.isEmpty()) {
                java.util.regex.Matcher mStd = java.util.regex.Pattern.compile("^zone_(\\d+)$").matcher(zoneIdStr);
                java.util.regex.Matcher mPortal = java.util.regex.Pattern.compile("^zone_portal_[^_]+_(\\d+)_").matcher(zoneIdStr);
                if (mStd.find()) {
                    zLevel = intOrDefault(mStd.group(1), zLevel);
                } else if (mPortal.find()) {
                    zLevel = intOrDefault(mPortal.group(1), zLevel);
                }
            }
            String normalPrefix = prefix + "_n_" + zLevel + "_";
            String elitePrefix = prefix + "_e_" + zLevel + "_";
            java.util.List<String> normalPool = new java.util.ArrayList<>();
            java.util.List<String> elitePool = new java.util.ArrayList<>();
            for (String id : stages.keySet()) {
                if (id.startsWith(normalPrefix)) {
                    normalPool.add(id);
                } else if (id.startsWith(elitePrefix)) {
                    elitePool.add(id);
                }
            }
            if (normalPool.isEmpty() && elitePool.isEmpty()) {
                // 隐藏层可能没有专属 _n_/_e_，回退到第 5 层普通/精英池
                String fbN = prefix + "_n_5_";
                String fbE = prefix + "_e_5_";
                for (String id : stages.keySet()) {
                    if (id.startsWith(fbN)) {
                        normalPool.add(id);
                    } else if (id.startsWith(fbE)) {
                        elitePool.add(id);
                    }
                }
            }
            java.util.Collections.sort(normalPool);
            java.util.Collections.sort(elitePool);
            for (String nk : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(nk);
                if (n == null) {
                    continue;
                }
                int type = n.getIntValue("type");
                boolean isBoss = type == 4;
                boolean isSavage = type == 134217728;
                boolean isElite = type == 2;
                boolean isNormal = type == 1;
                if (!isNormal && !isElite && !isBoss && !isSavage) {
                    continue;
                }
                String st = n.getString("stage");
                if (st != null && !st.isEmpty()) {
                    // 若是 BOSS/险路恶敌节点但被错塞了非 Boss 关，强制修正为官方 Boss 关
                    if ((isBoss || isSavage) && !st.contains("_b_") && !st.contains("_s_")) {
                        String bossStage = pickBossStageForFloor(cur, theme, zLevel, stages, nk, isSavage);
                        if (bossStage != null) {
                            n.put("stage", bossStage);
                        }
                    }
                    continue;
                }
                if (isBoss || isSavage) {
                    String bossStage = pickBossStageForFloor(cur, theme, zLevel, stages, nk, isSavage);
                    if (bossStage != null) {
                        n.put("stage", bossStage);
                        continue;
                    }
                }
                java.util.List<String> pool = isElite && !elitePool.isEmpty() ? elitePool : normalPool;
                if (pool.isEmpty()) {
                    pool = elitePool;
                }
                if (!pool.isEmpty()) {
                    int h = Math.abs(nk.hashCode());
                    n.put("stage", pool.get(h % pool.size()));
                }
            }
        }
    }

    /** 主题对应的关卡前缀（ro6 / ro5 …） */
    private static String themePrefix(String theme) {
        if (theme == null || theme.length() < 6) {
            return "ro1";
        }
        return "ro" + theme.substring(theme.length() - 1);
    }

    /** 节点在当前层里的 index 键（用来做「同类型不同节点 → 不同事件」的确定性选择） */
    private static String cursorNodeIndex(JSONObject cur) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject pos = player.getJSONObject("cursor").getJSONObject("position");
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zone = zones.getJSONObject(String.valueOf(player.getJSONObject("cursor").getIntValue("zone")));
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null || pos == null) {
            return "0";
        }
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject p = n.getJSONObject("pos");
            if (p != null && p.getIntValue("x") == pos.getIntValue("x")
                    && p.getIntValue("y") == pos.getIntValue("y")) {
                return k;
            }
        }
        return "0";
    }

    /**
     * 给该层每个节点补 `realContent`（官服就是这样：节点的具体内容在生成时定死，存在 map 节点上）。
     * 抓包实证（parsed_b_rlv2_19_1104/005_00）：
     *   type=32(INCIDENT) 节点 302 → realContent={"scene":"scene_ro6_bomb1_enter"}
     * 也有完整形状 {"battle":[],"scene":null,"battleShop":null,"wish":null}。
     * 之前服务器每次随机抽场景 → 同一层所有「不期而遇」都变成同一个事件，换层/回看还会变。
     */
    private static void ensureZoneRealContent(JSONObject cur, String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        JSONObject zones = cur.getJSONObject("map") == null ? null
                : cur.getJSONObject("map").getJSONObject("zones");
        if (zones == null || scenes == null) {
            return;
        }
        for (String zk : zones.keySet()) {
            JSONObject nodes = zones.getJSONObject(zk).getJSONObject("nodes");
            if (nodes == null) {
                continue;
            }
            for (String nk : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(nk);
                if (n == null || (n.getJSONObject("realContent") != null
                        && !n.getJSONObject("realContent").isEmpty())) {
                    continue;
                }
                int type = n.getIntValue("type");
                if (type == 268435456) {
                    continue;
                }
                String typeName = typeNameOf(theme, type);
                // 官服里只有「事件节点」带 realContent={"scene":...}；
                // 战斗/商店节点没有 realContent（我们之前给它们写 {"battle":[...]} / {"battleShop":{}}
                // → 客户端拿它当内容去画图标，画不出来就是白色空白方块）
                boolean battleKind = "BATTLE_NORMAL".equals(typeName) || "BATTLE_ELITE".equals(typeName)
                        || "BATTLE_BOSS".equals(typeName) || "BATTLE_SAVAGE".equals(typeName)
                        || "BATTLE".equals(typeName) || "TREASURE".equals(typeName);
                boolean shopKind = "SHOP".equals(typeName) || "BATTLE_SHOP".equals(typeName)
                        || "SCRAP_SHOP".equals(typeName) || "EMPLOY".equals(typeName);
                if (battleKind || shopKind || "FINAL".equals(typeName) || "EVACUATE".equals(typeName)) {
                    n.remove("realContent");
                } else {
                    String scene = pickSceneForNode(cur, theme, typeName, nk, scenes);
                    if (scene != null) {
                        JSONObject rc = new JSONObject(true);
                        rc.put("scene", scene);
                        if (WRITE_REALCONTENT) {
                        n.put("realContent", rc);
                        }
                    }
                }
            }
        }
    }

    /** 按节点类型挑一个场景；用节点 index 做确定性偏移，保证同一节点每次都是同一个事件 */
    private static String pickSceneForNode(JSONObject cur, String theme, String typeName,
            String nodeIndex, JSONObject scenes) {
        // 结局事件链加权引导：STORY_HIDDEN 必优先刷下一环结局事件，INCIDENT/STORY 按确定性 30% 权重刷出
        if ("STORY_HIDDEN".equalsIgnoreCase(typeName) || "STORY".equalsIgnoreCase(typeName)
                || "INCIDENT".equalsIgnoreCase(typeName)) {
            String nextChainScene = nextEndingChainScene(cur, theme, scenes);
            if (nextChainScene != null) {
                int h0 = nodeIndex == null ? 0 : Math.abs((nodeIndex + ":endchain").hashCode());
                if ("STORY_HIDDEN".equalsIgnoreCase(typeName) || (h0 % 10) < 3) {
                    return nextChainScene;
                }
            }
        }
        String themeNum = theme.substring(theme.length() - 1);
        String[] groups;
        if ("MISSION".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_task"};
        } else if ("WISH".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_wish"};
        } else if ("REST".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_res", "_rest"};
        } else if ("SACRIFICE".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_sacrifice"};
        } else if ("EXPEDITION".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_scout"};
        } else if ("PORTAL".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_portal"};
        } else if ("EVACUATE".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_evacuate"};
        } else if ("DUEL".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_bat"};
        } else if ("FINAL".equalsIgnoreCase(typeName)) {
            groups = new String[]{"_final"};
        } else {
            if ("rogue_6".equals(theme)) {
                groups = new String[]{"_normal", "_surprise", "_relic", "_sala", "_chimera", "_bomb", "_hire", "_end5"};
            } else {
                groups = new String[]{"_normal", "_surprise", "_relic", "_sala", "_chimera", "_bomb", "_hire"};
            }
        }
        java.util.List<String> pool = new java.util.ArrayList<>();
        for (String id : scenes.keySet()) {
            if (isEndingScene(id) || !id.endsWith("_enter")) {
                continue;
            }
            if (id.startsWith("scene_ro" + themeNum + "_")) {
                for (String g : groups) {
                    if (id.contains(g)) {
                        pool.add(id);
                        break;
                    }
                }
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        int h = nodeIndex == null ? 0 : Math.abs(nodeIndex.hashCode());
        return pool.get(h % pool.size());
    }

    private static JSONArray buildScenePending(JSONObject cur) {
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        if (scenes == null || scenes.isEmpty() || choices == null) {
            return null;
        }
        // 主题前缀（新主题 scene_roN_*，老主题 scene_*）
        String themeNum = theme.substring(theme.length() - 1);
        java.util.List<String> candidates = new java.util.ArrayList<>();
        for (String id : scenes.keySet()) {
            if (isEndingScene(id)) {
                continue;
            }
            if (!id.endsWith("_enter")) {
                continue;
            }
            if (id.startsWith("scene_ro" + themeNum + "_")) {
                candidates.add(id);
            }
        }
        if (candidates.isEmpty()) {
            for (String id : scenes.keySet()) {
                if (isEndingScene(id)) {
                    continue;
                }
                if (id.endsWith("_enter")) {
                    candidates.add(id);
                }
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        // 节点类型 → 场景组（按 rogue_6 的 62 个 *_enter 场景名归纳）：
        //   WISH→wish  REST→res/rest  SACRIFICE→sacrifice  EXPEDITION→scout  PORTAL→portal
        //   EVACUATE→evacuate  DUEL→bat  MISSION→task  其余事件→normal/surprise/relic/sala/chimera/bomb/hire
        // 之前只有 MISSION 特判、其它随机 → 普通事件可能抽到 scene_ro6_end3_enter 这类**结局**场景，
        // 客户端流程对不上，表现为「点了节点没反应」
        // 官服语义：场景在生成时就定死并存在节点 realContent 里，直接用
        JSONObject rcNode = nodeAtPos(cur,
                cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position"));
        String realScene = rcNode == null || rcNode.getJSONObject("realContent") == null ? null
                : rcNode.getJSONObject("realContent").getString("scene");
        if (realScene != null && scenes.containsKey(realScene)) {
            return buildSceneById(cur, realScene);
        }
        String nodeType = nodeTypeNameAt(cur,
                cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position"));
        String[] groups;
        if ("MISSION".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_task"};
        } else if ("WISH".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_wish"};
        } else if ("REST".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_res", "_rest"};
        } else if ("SACRIFICE".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_sacrifice"};
        } else if ("EXPEDITION".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_scout"};
        } else if ("PORTAL".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_portal"};
        } else if ("EVACUATE".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_evacuate"};
        } else if ("DUEL".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_bat"};
        } else if ("FINAL".equalsIgnoreCase(nodeType)) {
            groups = new String[]{"_final"};
        } else {
            if ("rogue_6".equals(themeOf(cur))) {
                groups = new String[]{"_normal", "_surprise", "_relic", "_sala", "_chimera", "_bomb", "_hire", "_end5"};
            } else {
                groups = new String[]{"_normal", "_surprise", "_relic", "_sala", "_chimera", "_bomb", "_hire"};
            }
        }
        java.util.List<String> prefer = new java.util.ArrayList<>();
        for (String id : candidates) {
            for (String g : groups) {
                if (id.contains(g)) {
                    prefer.add(id);
                    break;
                }
            }
        }
        if (!prefer.isEmpty()) {
            candidates = prefer;
        } else {
            java.util.List<String> others = new java.util.ArrayList<>();
            for (String id : candidates) {
                if (!id.contains("_task")) {
                    others.add(id);
                }
            }
            if (!others.isEmpty()) {
                candidates = others;
            }
        }
        String sceneId = candidates.get(RANDOM.nextInt(candidates.size()));
        return buildSceneById(cur, sceneId);
    }

    /** 用指定 sceneId 构造 SCENE pending（选项按 choice_<prefix> 过滤） */
    private static JSONArray buildSceneById(JSONObject cur, String sceneId) {
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        if (choices == null || sceneId == null) {
            return null;
        }
        JSONObject sdefExplicit = sceneChoiceDef(sceneId);
        if (sdefExplicit != null && sdefExplicit.getJSONArray("choices") != null
                && !sdefExplicit.getJSONArray("choices").isEmpty()) {
            return buildSceneByPrefix(cur, sceneId);
        }
        String prefix = sceneId.startsWith("scene_") ? sceneId.substring(6) : sceneId;
        if (prefix.endsWith("_enter")) {
            prefix = prefix.substring(0, prefix.length() - 6);
        }
        String choicePrefix = "choice_" + prefix;

        JSONObject choiceMap = new JSONObject(true);
        JSONObject additional = new JSONObject(true);
        boolean missionScene = sceneId.contains("_task_enter");
        for (String cid : choices.keySet()) {
            if (!cid.startsWith(choicePrefix)) {
                continue;
            }
            JSONObject cdef = choices.getJSONObject(cid);
            String ctype = cdef.getString("type");
            if ("HIDDEN".equals(ctype)) {
                continue;
            }
            // 委托选择页只要 4 个 leftDecoType=TASK 的选项；
            // taskreward* 是「完成委托后的奖励」，不能出现在这里（官服只给 4 个）
            if (missionScene) {
                // 委托页 = 3 个 TASK 难度选项 + 1 个 NEXT（关闭终端）
                // 官服抓包 012_12：choice_ro2_task_1..4，其中 task_4 是 type=NEXT / leftDecoType=NONE
                boolean isTask = "TASK".equalsIgnoreCase(cdef.getString("leftDecoType"));
                boolean isNext = "NEXT".equalsIgnoreCase(ctype) && !cid.contains("taskreward");
                if (!isTask && !isNext) {
                    continue;
                }
            } else if (cid.contains("taskreward")) {
                continue;
            }
            choiceMap.put(cid, 1);
            JSONObject extra = new JSONObject(true);
            extra.put("rewards", new JSONArray());
            extra.put("costs", new JSONArray());
            additional.put(cid, extra);
        }
        if (choiceMap.isEmpty()) {
            choiceMap.put("choice_leave", 1);
            JSONObject extra = new JSONObject(true);
            extra.put("rewards", new JSONArray());
            extra.put("costs", new JSONArray());
            additional.put("choice_leave", extra);
        }
        JSONObject scene = new JSONObject(true);
        scene.put("id", sceneId);
        scene.put("choices", choiceMap);
        scene.put("choiceAdditional", additional);
        JSONObject content = new JSONObject(true);
        content.put("scene", scene);
        JSONObject pending = new JSONObject(true);
        pending.put("index", "e_6");
        pending.put("type", "SCENE");
        pending.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pending);
        return arr;
    }

    private static JSONArray buildBattlePending(JSONObject cur) {
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        JSONObject boxInfo = new JSONObject(true);
        String badBox = gameConst == null ? null : gameConst.getString("badBoxTrapId");
        if (badBox != null && !badBox.isEmpty()) {
            boxInfo.put(badBox, 999);
        }
        JSONArray diceRoll = new JSONArray();
        Random rnd = new Random();
        for (int i = 0; i < 99; i++) {
            diceRoll.add(1 + rnd.nextInt(6));
        }
        JSONObject battleObj = new JSONObject(true);
        battleObj.put("state", 1);
        battleObj.put("chestCnt", 999);
        battleObj.put("goldTrapCnt", 999);
        battleObj.put("diceRoll", diceRoll);
        battleObj.put("boxInfo", boxInfo);
        battleObj.put("tmpChar", new JSONArray());
        battleObj.put("sanity", 0);
        // 收藏品战斗/即时 buff 汇总：官服 moveAndBattleStart 的 battle.unKeepBuff = 本局已拥有收藏品各自的 buffs
        // （capture 2150：immediate_reward/bp_reward_increase/char_attribute_mul/unlock_node/... 全量进 unKeepBuff）
        JSONArray unKeep = new JSONArray();
        JSONObject invB = cur.getJSONObject("inventory");
        JSONObject ownedRelics = invB == null ? null : invB.getJSONObject("relic");
        JSONObject relicsTbl = details == null ? null : details.getJSONObject("relics");
        if (ownedRelics != null && relicsTbl != null) {
            for (String rk : ownedRelics.keySet()) {
                JSONObject ro = ownedRelics.getJSONObject(rk);
                String rid = ro == null ? null : ro.getString("id");
                JSONObject rdef = rid == null ? null : relicsTbl.getJSONObject(rid);
                JSONArray rbufs = rdef == null ? null : rdef.getJSONArray("buffs");
                if (rbufs == null) {
                    continue;
                }
                for (int bi = 0; bi < rbufs.size(); bi++) {
                    JSONObject b = rbufs.getJSONObject(bi);
                    if (b != null) {
                        unKeep.add(JSONObject.parseObject(b.toJSONString()));
                    }
                }
            }
        }
        battleObj.put("unKeepBuff", unKeep);
        battleObj.put("seed", rnd.nextInt(0x7FFFFFFF));
        battleObj.put("enemyHpInfo", new JSONObject(true));
        JSONObject content = new JSONObject(true);
        content.put("battle", battleObj);
        JSONObject pending = new JSONObject(true);
        pending.put("index", "e_4");
        pending.put("type", "BATTLE");
        pending.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pending);
        return arr;
    }

    private static int cursorNodeType(JSONObject cur) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject cursor = player.getJSONObject("cursor");
        JSONObject position = cursor == null ? null : cursor.getJSONObject("position");
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject z = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
        JSONObject nodes = z == null ? null : z.getJSONObject("nodes");
        if (position == null || nodes == null) {
            return 0;
        }
        int x = position.getIntValue("x");
        int y = position.getIntValue("y");
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            if (pos != null && pos.getIntValue("x") == x && pos.getIntValue("y") == y) {
                return n.getIntValue("type");
            }
        }
        return 0;
    }

    // 按节点类型算经验（普通 12 / 紧急 24 / 首领 36）
    private static int expGainFor(JSONObject cur, String theme) {
        int type = cursorNodeType(cur);
        int elite = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(theme, "BATTLE_ELITE");
        int boss = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(theme, "BATTLE_BOSS");
        if (boss != 0 && type == boss) {
            return 36;
        }
        if (elite != 0 && type == elite) {
            return 24;
        }
        return 12;
    }

    @PostMapping(value = {"/battleFinish"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/battleFinish");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            int sanityAfter = decreaseSanity(cur, 5);
            // 萨米：生效中的灵感（临时战斗增益）只能通过战斗被消耗 → 结算时清空
            JSONObject fragMod = cur.getJSONObject("module") == null ? null
                    : cur.getJSONObject("module").getJSONObject("fragment");
            if (fragMod != null && fragMod.getJSONObject("currInspiration") != null) {
                ArknightsApplication.LOGGER.info("[rlv2] 灵感已被战斗消耗: {}",
                        fragMod.getJSONObject("currInspiration").getString("id"));
                fragMod.put("currInspiration", null);
            }

            JSONObject meta = null;
            String battleLog = body == null ? null : body.getString("battleLog");
            if (battleLog != null && !battleLog.isEmpty()) {
                try {
                    meta = parseBattleLog(battleLog);
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[rlv2] battleLog 解析失败: {}", e.toString());
                }
            }
            JSONObject decryptedBattleData = null;
            String rawBattleData = body == null ? null : body.getString("data");
            if (rawBattleData != null && !rawBattleData.isEmpty()) {
                try {
                    long loginTime = userData.getJSONObject("status") == null ? 0
                            : userData.getJSONObject("status").getLongValue("lastOnlineTs");
                    decryptedBattleData = com.hypergryph.arknights.core.decrypt.Utils
                            .BattleData_decrypt(rawBattleData, String.valueOf(loginTime));
                } catch (Exception e) {
                    ArknightsApplication.LOGGER.warn("[rlv2] 战报 data 解密失败: {}", e.toString());
                }
            }
            if (decryptedBattleData != null) {
                recordBattleDetailStats(cur, decryptedBattleData);
            }

            JSONObject player = cur.getJSONObject("player");
            JSONObject prop = player.getJSONObject("property");
            int hpBefore = prop.getJSONObject("hp").getIntValue("current");
            boolean win = true;
            int killed = 0;
            int missed = 0;
            int hpDelta = 0;
            if (meta != null) {
                int gameResult = meta.getIntValue("gameResult");
                win = gameResult == 1;
                killed = meta.getIntValue("killedEnemiesCnt");
                missed = meta.getIntValue("missedEnemiesCnt");
                int remain = meta.getIntValue("remainingLifePoint");
                JSONObject hp = prop.getJSONObject("hp");
                hp.put("current", remain);
                hpDelta = remain - hpBefore;
                ArknightsApplication.LOGGER.info("[rlv2] 战斗结算 win={} 击杀={} 漏怪={} 剩余生命={} 关卡={}",
                        win, killed, missed, remain, meta.getString("stageId"));
            }

            // 累积本局战果（官方只在结算时一次性给出 record，这里自己记账）
            JSONObject record = cur.getJSONObject("record");
            if (record == null) {
                record = new JSONObject(true);
                record.put("brief", null);
                cur.put("record", record);
            }
            JSONObject acc = record.getJSONObject("acc");
            if (acc == null) {
                acc = new JSONObject(true);
                acc.put("battles", 0);
                acc.put("win", 0);
                acc.put("lose", 0);
                acc.put("kill", 0);
                acc.put("missed", 0);
                acc.put("perfect", 0);
                record.put("acc", acc);
            }
            acc.put("battles", acc.getIntValue("battles") + 1);
            acc.put("kill", acc.getIntValue("kill") + killed);
            acc.put("missed", acc.getIntValue("missed") + missed);
            // 按关卡 id 计数（月度任务 PassBattleStage 用）
            String stageKey = journalStageId(cur);
            if (stageKey != null) {
                JSONObject record0 = cur.getJSONObject("record");
                if (record0 == null) {
                    record0 = new JSONObject(true);
                    cur.put("record", record0);
                }
                JSONObject byStage = record0.getJSONObject("cntBattleByStage");
                if (byStage == null) {
                    byStage = new JSONObject(true);
                    record0.put("cntBattleByStage", byStage);
                }
                byStage.put(stageKey, byStage.getIntValue(stageKey) + 1);
            }
            if (win) {
                acc.put("win", acc.getIntValue("win") + 1);
                if (missed == 0) {
                    acc.put("perfect", acc.getIntValue("perfect") + 1);
                }
            } else {
                acc.put("lose", acc.getIntValue("lose") + 1);
                // 官服：打输这一下就把本局简报写进 record.brief（over=true, success=0）
                record.put("brief", buildBrief(cur, 0));
            }
            // 官服实测 bp 在局内就涨（结算时 from==to），这里按战斗累积
            if (win) {
                accumulateBp(userData, cur, 5);
                // 按当前节点类型统计普通 / 精英 / BOSS 战斗次数
                String t = cur.getJSONObject("game").getString("theme");
                int curNodeBit = cursorNodeType(cur);
                JSONObject curBattleNode = nodeAtPos(cur, cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position"));
                // r6 熄日余径：灰坑(ro6_s_1)胜利 → 【祭日之契】final_8；普通作战胜利 → 随机“出土文物？”收藏品
                if ("rogue_6".equals(t) && curBattleNode != null) {
                    if ("ro6_s_1".equals(curBattleNode.getString("stage"))) {
                        addRelic(cur, "rogue_6_relic_final_8", 1);
                        curBattleNode.put("_bigButtonDone", true);
                        recInc(cur, "cntBigButton", 1);
                        ArknightsApplication.LOGGER.info("[rlv2] 灰坑通关：获得【祭日之契】rogue_6_relic_final_8（后续熄日余径消失）");
                    } else if (curBattleNode.getBooleanValue("island") && curBattleNode.getIntValue("type") == 1
                            && !curBattleNode.getBooleanValue("_bigButton")) {
                        String rid = randomIslandRelicId("rogue_6");
                        if (rid != null) {
                            addRelic(cur, rid, 1);
                            recInc(cur, "cntIslandRelic", 1);
                            ArknightsApplication.LOGGER.info("[rlv2] 熄日余径战斗胜利：出土文物？→ {}", rid);
                        }
                    }
                }
                // 被流窜居民占据的普通节点：战斗胜利即恢复该节点（原类型/stage），不按据点全清
                if (curBattleNode != null && curBattleNode.getJSONArray("attach") != null
                        && !curBattleNode.getJSONArray("attach").isEmpty() && curNodeBit != 134217728) {
                    restoreBubbleNode(curBattleNode);
                    recInc(cur, "cntBubbleClear", 1);
                    curNodeBit = curBattleNode.getIntValue("type");
                }
                int bossBit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(t, "BATTLE_BOSS");
                int eliteBit = com.hypergryph.arknights.core.function.RogueMapGen.typeBit(t, "BATTLE_ELITE");
                if (bossBit != 0 && curNodeBit == bossBit) {
                    recInc(cur, "cntBattleBoss", 1);
                    record.put("clearedBoss", true);
                    ArknightsApplication.LOGGER.info("[rlv2] 击败 BOSS，标记本局通关");
                } else if (curNodeBit == 134217728) {
                    if ("rogue_6".equals(t) && !(curBattleNode != null && curBattleNode.getBooleanValue("zone_end"))) {
                        // r6 BATTLE_SAVAGE=居民据点（非通关 BOSS）：胜利得奖励并驱逐全区域流窜居民
                        recInc(cur, "cntKillWeather", 1);
                        recInc(cur, "cntSavageWin", 1);
                        clearAllBubbles(cur);
                        ArknightsApplication.LOGGER.info("[rlv2] 击败居民据点，驱逐全区域流窜居民");
                    } else {
                        recInc(cur, "cntBattleBoss", 1);
                        record.put("clearedBoss", true);
                        ArknightsApplication.LOGGER.info("[rlv2] 击败险路恶敌，标记本局通关");
                    }
                } else if (eliteBit != 0 && curNodeBit == eliteBit) {
                    recInc(cur, "cntBattleElite", 1);
                } else {
                    recInc(cur, "cntBattleNormal", 1);
                }
                if (hasThemeSpecCharInTroop(cur, t)) {
                    recInc(cur, "cntSpecCharWin", 1);
                }
            }

            // 经验与升级（官服余数模型：property.exp 是扣除后的余数）
            String theme = cur.getJSONObject("game").getString("theme");
            int expGain = win ? expGainFor(cur, theme) : 0;
            int popMaxUp = 0;
            if (expGain > 0) {
                JSONObject details = themeDetails(theme);
                JSONObject detailConst = details == null ? null : details.getJSONObject("detailConst");
                JSONObject levelTable = detailConst == null ? null : detailConst.getJSONObject("playerLevelTable");
                prop.put("exp", prop.getIntValue("exp") + expGain);
                if (levelTable != null) {
                    while (true) {
                        JSONObject next = levelTable.getJSONObject(String.valueOf(prop.getIntValue("level") + 1));
                        if (next == null) {
                            break;
                        }
                        int need = next.getIntValue("exp");
                        if (prop.getIntValue("exp") < need) {
                            break;
                        }
                        prop.put("exp", prop.getIntValue("exp") - need);
                        prop.put("level", prop.getIntValue("level") + 1);
                        int up = next.getIntValue("populationUp");
                        popMaxUp += up;
                        JSONObject popMax = prop.getJSONObject("population");
                        popMax.put("max", popMax.getIntValue("max") + up);
                    }
                }
            }

            // 战败/生命归零：官服直接推 GAME_SETTLE(success=0)，不再发 BATTLE_REWARD（021-01 r6 / 079-01 r5 实证）
            if (!win || (meta != null && meta.getIntValue("remainingLifePoint") <= 0)) {
                String thL = cur.getJSONObject("game").getString("theme");
                String endingL = defaultEnding(thL);
                player.put("toEnding", endingL);
                player.put("chgEnding", false);
                JSONObject contentL = buildGiveUpSettleContent(cur, userData);
                contentL.put("success", 0);
                JSONObject rrL = contentL.getJSONObject("result");
                if (rrL != null) {
                    JSONObject bbL = rrL.getJSONObject("brief");
                    if (bbL != null) {
                        bbL.put("success", 0);
                        bbL.put("over", true);
                        if (bbL.getString("ending") == null || bbL.getString("ending").isEmpty()) {
                            bbL.put("ending", endingL);
                        }
                    }
                }
                JSONObject pendL = new JSONObject(true);
                pendL.put("index", "e_88");
                pendL.put("type", "GAME_SETTLE");
                pendL.put("content", contentL);
                JSONArray paL = new JSONArray();
                paL.add(pendL);
                player.put("pending", paL);
                player.put("state", "PENDING");
                ArknightsApplication.LOGGER.info("[rlv2] 战斗失败/生命归零（theme={}，win={}）→ 推 GAME_SETTLE(success=0) 结局 {}",
                        thL, win, endingL);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                return delta(cur);
            }

            // 战斗奖励：多选一（官服 wire：BATTLE_REWARD / battleReward）
            JSONObject details2 = themeDetails(theme);
            JSONObject gameConst2 = details2 == null ? null : details2.getJSONObject("gameConst");
            String goldId = gameConst2 == null ? theme + "_gold" : gameConst2.getString("goldItemId");
            // 官服 B服实测（2026-11-04 rogue_6）：三选一 = 金锭 / 招募券 / 收藏品
            JSONArray rewardOptions = new JSONArray();
            for (int gi = 0; gi < 3; gi++) {
                JSONObject group = new JSONObject(true);
                group.put("index", gi);
                JSONArray items = new JSONArray();
                JSONObject one = new JSONObject(true);
                one.put("sub", 0);
                if (gi == 0) {
                    one.put("id", goldId);
                    one.put("count", 2);
                } else if (gi == 1) {
                    JSONObject detailsT = themeDetails(theme);
                    JSONObject tickets = detailsT == null ? null : detailsT.getJSONObject("recruitTickets");
                    if (tickets == null || tickets.isEmpty()) {
                        one.put("id", goldId);
                        one.put("count", 2);
                    } else {
                        java.util.List<String> ids = new java.util.ArrayList<>(tickets.keySet());
                        one.put("id", ids.get(RANDOM.nextInt(ids.size())));
                        one.put("count", 1);
                    }
                } else {
                    String relic = randomRelic(theme, cur);
                    one.put("id", relic == null ? goldId : relic);
                    one.put("count", relic == null ? 3 : 1);
                }
                items.add(one);
                group.put("items", items);
                group.put("done", 0);
                rewardOptions.add(group);
            }
            JSONObject earn = new JSONObject(true);
            earn.put("damage", killed);
            earn.put("hp", hpDelta);
            earn.put("shield", 0);
            earn.put("exp", expGain);
            earn.put("populationMax", popMaxUp);
            earn.put("squadCapacity", 0);
            earn.put("maxHpUp", 0);
            JSONObject battleReward = new JSONObject(true);
            battleReward.put("earn", earn);
            battleReward.put("rewards", rewardOptions);
            battleReward.put("show", "1");
            battleReward.put("state", 0);
            battleReward.put("isPerfect", (meta != null && missed == 0) ? 1 : 0);
            JSONObject rewardContent = new JSONObject(true);
            rewardContent.put("battleReward", battleReward);
            JSONObject rewardPending = new JSONObject(true);
            rewardPending.put("index", "e_5");
            rewardPending.put("type", "BATTLE_REWARD");
            rewardPending.put("content", rewardContent);
            // 商店开战后的处理（官服 012_00 实测）：BATTLE_SHOP 的 canBattle/hasBoss 一律置 false；
            // 商品价格**只有击败老板才清零**（老板跑了就维持原价）。
            // 老板是否被击败只能从 data（AES 加密的战斗统计）里读，靠 enemyStats 的 HP_ZERO 判断。
            if (oldPendingHasType(player, "BATTLE_SHOP")) {
                markShopRobbed(player);
                if (ignoreShopBossKill()) {
                    // config.rogue.ignoreShopBossKill = true → 不看老板，直接免费
                    ArknightsApplication.LOGGER.info("[rlv2] ignoreShopBossKill=true → 商店直接全免费");
                    makeShopFree(player);
                } else {
                    if (decryptedBattleData != null && shopBossDefeated(decryptedBattleData, theme)) {
                        makeShopFree(player);
                    }
                }
            }
            JSONArray pendingArr = new JSONArray();
            pendingArr.add(rewardPending);
            JSONArray oldPending = player.getJSONArray("pending");
            if (oldPending != null) {
                for (int i = 0; i < oldPending.size(); i++) {
                    JSONObject one = oldPending.getJSONObject(i);
                    if ("BATTLE".equals(one.getString("type"))) {
                        continue;
                    }
                    pendingArr.add(one);
                }
            }

            player.put("state", "PENDING");
            player.put("pending", pendingArr);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    private static JSONObject parseBattleLog(String base64) throws Exception {
        byte[] zip = java.util.Base64.getDecoder().decode(base64);
        if (zip.length < 4 || zip[0] != 0x50 || zip[1] != 0x4b) {
            return null;
        }
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                new java.io.ByteArrayInputStream(zip))) {
            java.util.zip.ZipEntry entry = zis.getNextEntry();
            if (entry == null) {
                return null;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = zis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            JSONObject root = JSONObject.parseObject(bos.toString("UTF-8"));
            JSONObject journal = root == null ? null : root.getJSONObject("journal");
            return journal == null ? null : journal.getJSONObject("metadata");
        }
    }

    private static JSONObject buildBrief(JSONObject cur, int success) {
        JSONObject player = cur.getJSONObject("player");
        JSONObject prop = player.getJSONObject("property");
        JSONObject game = cur.getJSONObject("game");
        int level = currentLevel(cur);
        JSONObject brief = new JSONObject(true);
        brief.put("level", level);
        brief.put("over", true);
        brief.put("success", success);
        brief.put("ending", success == 1 && player.getString("toEnding") != null
                ? player.getString("toEnding") : "");
        brief.put("theme", game.getString("theme"));
        brief.put("mode", game.getString("mode"));
        brief.put("predefined", game.getString("predefined"));
        // 官服：brief.band = 开局变体收藏品（createGame/chooseInitialRelic 时记录在 game.outer.band）
        JSONObject briefGameOuter = game.getJSONObject("outer");
        brief.put("band", briefGameOuter == null ? ""
                : (briefGameOuter.getString("band") == null ? "" : briefGameOuter.getString("band")));
        brief.put("startTs", game.getLongValue("start"));
        brief.put("endTs", ArknightsApplication.getTimestamp());
        brief.put("endZoneId", "zone_" + level);
        JSONObject endProp = new JSONObject(true);
        endProp.put("hp", prop.getJSONObject("hp").getIntValue("current"));
        endProp.put("gold", prop.getIntValue("gold"));
        endProp.put("populationCost", prop.getJSONObject("population").getIntValue("cost"));
        endProp.put("populationMax", prop.getJSONObject("population").getIntValue("max"));
        brief.put("endProperty", endProp);
        brief.put("innerMission", false);
        brief.put("modeGrade", game.getIntValue("modeGrade"));
        brief.put("seed", game.getString("seed") == null ? "" : game.getString("seed"));
        return brief;
    }

    @PostMapping(value = {"/chooseBattleReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject chooseBattleReward(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/chooseBattleReward");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            int idx = body == null ? 0 : body.getIntValue("index");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null && !pending.isEmpty()
                    && "BATTLE_REWARD".equals(pending.getJSONObject(0).getString("type"))) {
                JSONObject br = pending.getJSONObject(0).getJSONObject("content").getJSONObject("battleReward");
                JSONArray groups = br.getJSONArray("rewards");
                String theme = cur.getJSONObject("game").getString("theme");
                JSONObject details = themeDetails(theme);
                JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
                String goldId = gameConst == null ? theme + "_gold" : gameConst.getString("goldItemId");
                for (int gi = 0; gi < groups.size(); gi++) {
                    JSONObject group = groups.getJSONObject(gi);
                    if (group.getIntValue("index") != idx || group.getIntValue("done") == 1) {
                        continue;
                    }
                    group.put("done", 1);
                    JSONArray items = group.getJSONArray("items");
                    for (int k = 0; k < items.size(); k++) {
                        JSONObject it = items.getJSONObject(k);
                        String itemId = it.getString("id");
                        int count = it.getIntValue("count");
                        if (count <= 0) {
                            count = 1;
                        }
                        if (goldId != null && goldId.equals(itemId)) {
                            JSONObject prop = player.getJSONObject("property");
                            prop.put("gold", prop.getIntValue("gold") + count);
                            recInc(cur, "cntGainGold", count);
                            continue;
                        }
                        applyShopItem(userData, cur, itemId, count);
                        if (itemId != null && itemId.contains("recruit_ticket")) {
                            // 官服 B服实测：拿到招募券会立刻弹 RECRUIT 待办
                            JSONObject recruit = cur.getJSONObject("inventory").getJSONObject("recruit");
                            if (recruit != null && !recruit.isEmpty()) {
                                String lastKey = null;
                                for (String tk0 : recruit.keySet()) {
                                    lastKey = tk0;
                                }
                                JSONObject tk = recruit.getJSONObject(lastKey);
                                if (tk != null) {
                                    tk.put("state", 1);
                                    pushRecruitPending(cur, lastKey);
                                }
                            }
                        }
                    }
                    break;
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/finishBattleReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject finishBattleReward(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/finishBattleReward");
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            player.put("pending", new JSONArray());
            player.put("state", "WAIT_MOVE");
            // 官服实证：fts 不是结算时写的，而是「离开该格」时写的（见 moveTo）

            // r6 误入奇境黑潭侧层 BOSS 通关 → 返回原层原节点并恢复行动力
            if ("rogue_6".equals(cur.getJSONObject("game").getString("theme")) && isR6PortalZone(cur)
                    && isLinearAtExit(cur)) {
                returnFromR6Portal(cur);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                return delta(cur);
            }
            // r2 绀碧摇篮侧层 BOSS 通关 → 返回进入误入奇境时的区域/节点（不结束、不按顺序进层）
            if ("rogue_2".equals(cur.getJSONObject("game").getString("theme")) && isR2SideZone(cur)
                    && isLinearAtExit(cur)) {
                returnFromR2Side(cur);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                return delta(cur);
            }
            // r4 诡谲断章侧层战斗出口（普通③的紧急作战 / 时光凯旋 BOSS）：领奖后返回进入时节点
            if ("rogue_4".equals(cur.getJSONObject("game").getString("theme")) && isR4SideZone(cur)
                    && isLinearAtExit(cur)) {
                returnFromR4Side(cur);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                return delta(cur);
            }
            // 岁兽残识战斗：领完奖励 → 完成天空节点（ap-1、揭示邻格；ap 归零返回）
            if (isCurrentSkyZone(cur)) {
                boolean retSkyB = completeSkyNode(userData, cur, "battle", null);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                JSONObject skyBattleRes = delta(cur);
                if (retSkyB) {
                    skyBattleRes.put("pushMessage", skyLeavePushMessage());
                }
                return skyBattleRes;
            }
            // 2026-12-20 r1–r5 线状图：出口 BOSS 战斗奖励领完后进下一层/结局（官服 GF 2105：finishBattleReward 后才 zone 1002→1003）
            {
                String thFB = cur.getJSONObject("game").getString("theme");
                if (isLinearTheme(thFB)) {
                    JSONObject posF = cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position");
                    JSONObject ndF = nodeAtPos(cur, posF);
                    int typeF = ndF == null ? 0 : ndF.getIntValue("type");
                    if (ndF != null && (typeF == 4 || typeF == 134217728) && isLinearExitAt(cur, posF)) {
                        advanceLinearExit(userData, cur, thFB, "battleReward");
                    }
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    return delta(cur);
                }
            }
            // 险路恶敌（第3/5层出口）：战斗结算后进下一层（r6 网格图）
            {
                JSONObject pos0 = cur.getJSONObject("player").getJSONObject("cursor").getJSONObject("position");
                JSONObject nd0 = nodeAtPos(cur, pos0);
                // 恶敌出口：第3层官服实证是 BATTLE_BOSS(4)，第5/6层是 BATTLE_SAVAGE(134217728)
                int nd0Type = nd0 == null ? 0 : nd0.getIntValue("type");
                if ("rogue_6".equals(cur.getJSONObject("game").getString("theme"))
                        && nd0 != null && (nd0Type == 134217728 || nd0Type == 4) && nd0.getBooleanValue("zone_end")) {
                    int lv = currentLevel(cur);
                    String th0 = cur.getJSONObject("game").getString("theme");
                    if ("rogue_6".equals(th0) && lv >= 5) {
                        java.util.Set<String> finals0 = rogue6FinalRelics(cur);
                        boolean beacon0 = finals0.contains("rogue_6_relic_final_3");
                        JSONObject eflags0 = endingFlags(cur);
                        boolean prayer0 = eflags0.getBooleanValue("prayer");
                        if (lv < 6 && (beacon0 || prayer0)) {
                            // PRTS：持有【怦然信标】通过第Ⅴ层战斗后 → 进入第Ⅵ层「源流交汇处」
                            ArknightsApplication.LOGGER.info("[rlv2] 第5层BOSS通关且持有信标 → 进入第Ⅵ层（源流交汇处）");
                            enterZone(null, cur, lv + 1);
                            userDao.setUserData(uid, userData);
                            return delta(cur);
                        }
                        // 第Ⅴ层（无信标）或第Ⅵ层 BOSS 打完 = 本局结束 → 推 GAME_SETTLE
                        String planned;
                        if (beacon0) {
                            planned = eflags0.getBooleanValue("prayer") ? "ro6_ending_4" : "ro6_ending_3";
                        } else if (finals0.contains("rogue_6_relic_final_7") || finals0.contains("rogue_6_relic_final_8")) {
                            planned = "ro6_ending_4";
                        } else if (finals0.contains("rogue_6_relic_final_1") && finals0.contains("rogue_6_relic_final_2")) {
                            planned = "ro6_ending_2";
                        } else {
                            planned = "ro6_ending_1";
                        }
                        cur.getJSONObject("player").put("toEnding", planned);
                        JSONObject content0 = buildGiveUpSettleContent(cur, userData);
                        content0.put("success", 1);
                        JSONObject rr0 = content0.getJSONObject("result");
                        if (rr0 != null) {
                            JSONObject bb0 = rr0.getJSONObject("brief");
                            if (bb0 != null) {
                                bb0.put("success", 1);
                                bb0.put("over", true);
                                bb0.put("ending", planned);
                                bb0.put("level", lv);
                                bb0.put("endZoneId", "zone_" + lv);
                            }
                        }
                        JSONObject sp0 = new JSONObject(true);
                        sp0.put("index", "e_88");
                        sp0.put("type", "GAME_SETTLE");
                        sp0.put("content", content0);
                        JSONArray pa0 = new JSONArray();
                        pa0.add(sp0);
                        cur.getJSONObject("player").put("pending", pa0);
                        cur.getJSONObject("player").put("state", "PENDING");
                        ArknightsApplication.LOGGER.info("[rlv2] 第5层险路恶敌通关 → 结局 {}", planned);
                    } else {
                        ArknightsApplication.LOGGER.info("[rlv2] 险路恶敌战斗结束：第 {} 层 → 第 {} 层", lv, lv + 1);
                        enterZone(null, cur, lv + 1);
                    }
                    userDao.setUserData(uid, userData);
                    return delta(cur);
                }
            }
            if ("rogue_6".equals(cur.getJSONObject("game").getString("theme"))) {
                revealAroundCursor(cur, cur.getJSONObject("game").getString("theme"), 2);
                seedGridZoneModule(cur, cur.getJSONObject("game").getString("theme"));
            }
            userDao.setUserData(uid, userData);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/selectChoice"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject selectChoice(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        String choice = body == null ? null : body.getString("choice");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/selectChoice choice=" + choice);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            noteEndingChoice(cur, choice);
            // ── r1–r5 线状图：最右列出口为 FINAL 节点（r3）/ *_final* 选项时，选推进即进下一层/结局；
            //    其他出口（WISH/TREASURE/SHOP/ALCH/SPZ）必须让选项效果正常结算，等 choice_leave/shop leave 再进层 ──
            {
                JSONObject playerE0 = cur.getJSONObject("player");
                String thE0 = cur.getJSONObject("game").getString("theme");
                JSONObject posE0 = playerE0.getJSONObject("cursor").getJSONObject("position");
                JSONObject hereE0 = nodeAtPos(cur, posE0);
                int hereTypeE0 = hereE0 == null ? 0 : hereE0.getIntValue("type");
                if (isLinearTheme(thE0) && choice != null && !isLeaveChoice(cur, choice)
                        && isLinearExitAt(cur, posE0)
                        && (hereTypeE0 == 8388608 || (choice.contains("_final") && !choice.contains("leave")))) {
                    playerE0.put("pending", new JSONArray());
                    if (advanceLinearExit(userData, cur, thE0, "choice:" + choice)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        return delta(cur);
                    }
                }
            }
            // ── r6 险路尽头：在 applyChoiceEffect 之前拦截，任何非 leave 选项都推进/结算 ──
            // （applyChoiceEffect 会先把选项当普通场景选项消费掉 → 之前「选了却不进下一层」）
            {
                JSONObject playerE = cur.getJSONObject("player");
                String thE = cur.getJSONObject("game").getString("theme");
                JSONObject hereE = nodeAtPos(cur, playerE.getJSONObject("cursor").getJSONObject("position"));
                // r6 层出口有两种：险路尽头 FINAL(8388608) 与 险路小径 EVACUATE(16777216)
                boolean atExitE = !isLinearTheme(thE) && hereE != null
                        && (hereE.getIntValue("type") == exitBitOf(thE) || hereE.getIntValue("type") == 16777216);
                // 只有真正的 ZONE_END 选项（final1_3 / evacuate*_4）才进层；其它选项必须走场景链/效果
                if (atExitE && choice != null && isZoneEndChoice(cur, choice)) {
                    boolean evacE = hereE.getIntValue("type") == 16777216;
                    JSONObject gridE = cur.getJSONObject("module") == null ? null
                            : cur.getJSONObject("module").getJSONObject("gridZone");
                    int remainE = gridE == null ? 0 : gridE.getIntValue("stepRemain");
                    if (evacE) {
                        // 险路小径：保留剩余行动力带入下一层（PRTS：可以携带剩余行动力进入下一层）
                        JSONObject recE = cur.getJSONObject("record");
                        if (recE == null) {
                            recE = new JSONObject(true);
                            cur.put("record", recE);
                        }
                        recE.put("_carryStep", remainE);
                    } else {
                        // 险路尽头：剩余行动力转化为等量希望（population.max += stepRemain），再进下一层
                        JSONObject propE = playerE.getJSONObject("property");
                        JSONObject popE = propE == null ? null : propE.getJSONObject("population");
                        if (popE != null && remainE > 0) {
                            popE.put("max", popE.getIntValue("max") + remainE);
                        }
                        if (gridE != null) {
                            gridE.put("stepRemain", 0);
                        }
                        ArknightsApplication.LOGGER.info("[rlv2] 险路尽头：剩余行动力 {} → 希望，pop.max 增加", remainE);
                    }
                    int levelE = currentLevel(cur);
                    int targetMaxE = targetMaxFloorForTheme(cur, thE);
                    String planned = levelE >= targetMaxE
                            ? resolveEndingAllThemes(cur, thE, levelE, defaultEnding(thE))
                            : null;
                    playerE.put("pending", new JSONArray());
                    playerE.put("state", "WAIT_MOVE");
                    if (planned != null) {
                        playerE.put("toEnding", planned);
                        JSONObject content = buildGiveUpSettleContent(cur, userData);
                        content.put("success", 1);
                        JSONObject rr = content.getJSONObject("result");
                        if (rr != null) {
                            JSONObject bb = rr.getJSONObject("brief");
                            if (bb != null) {
                                bb.put("success", 1);
                                bb.put("over", true);
                                bb.put("ending", planned);
                                bb.put("level", levelE);
                                bb.put("endZoneId", "zone_" + levelE);
                            }
                        }
                        JSONObject sp = new JSONObject(true);
                        sp.put("index", "e_88");
                        sp.put("type", "GAME_SETTLE");
                        sp.put("content", content);
                        JSONArray pa = new JSONArray();
                        pa.add(sp);
                        playerE.put("pending", pa);
                        playerE.put("state", "PENDING");
                        ArknightsApplication.LOGGER.info("[rlv2] 出口推进 → 结局 {}（第 {} 层）", planned, levelE);
                    } else {
                        enterZone(userData, cur, levelE + 1);
                        ArknightsApplication.LOGGER.info("[rlv2] 出口推进 → 第 {} 层", levelE + 1);
                    }
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    return delta(cur);
                }
            }
            JSONArray items = applyChoiceEffect(userData, cur, choice);
            JSONObject player = cur.getJSONObject("player");
            // 开局起始增益（GAME_INIT_SUPPORT）：官服实测 selectChoice {"choice":"choice_ro4_startbuff_7"}
            // 即消费该待办（不带 sceneId），否则客户端会一直卡在这个初始化步骤上
            if (choice != null && choice.contains("_startbuff_")) {
                removePending(cur, "GAME_INIT_SUPPORT");
                ArknightsApplication.LOGGER.info("[rlv2] 开局起始增益已选（{}）→ 消费 GAME_INIT_SUPPORT", choice);
                // 官服实测：初始化阶段（state=INIT）的每一步都不改 state，
                // 这里必须直接返回；否则会掉进下面的通用分支把 state 改成 PENDING，
                // 客户端就认为初始化结束 → 招募套餐/招募/进图全都不再出现
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                JSONObject initResult = delta(cur);
                initResult.put("items", items);
                return initResult;
            }

            String theme = cur.getJSONObject("game").getString("theme");

            // ── r5 其他误入奇境 portal（f1 portal1 / f4 portal2 / f7 portal5/6 等）TELEPORT → 岁兽残识 sky1 ──
            //    portal1_2；portal2/4/5/6_3；f4 的两个 SPZ 是 zone_end 出口 → entryIsExit=true，返回时直接推进 f5
            if ("rogue_5".equals(theme) && choice != null
                    && ("choice_ro5_portal1_2".equals(choice) || choice.matches("choice_ro5_portal[2456]_3"))) {
                JSONObject ndP0 = currentNodeAtCursor(cur);
                if (ndP0 != null && ndP0.getIntValue("type") == 1048576) {
                    JSONObject cursorP0 = player.getJSONObject("cursor");
                    int ez0 = cursorP0.getIntValue("zone");
                    JSONObject ep0 = cursorP0.getJSONObject("position");
                    boolean exit0 = ep0 != null && isLinearExitAt(cur, ep0);
                    if (enterSkyZone(userData, cur, ez0, ep0, exit0)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject skyRes0 = delta(cur);
                        skyRes0.put("items", items);
                        return skyRes0;
                    }
                }
            }

            // ── r5 岁兽残识入口：1002 中段误入奇境(202) → 场景 portal3_enter → portal3_1 → portal3_3(TELEPORT)
            //    进入特殊空区 zone_sky_1（index 1003）+ module.sky + DRAW_COPPER ──
            if ("rogue_5".equals(theme) && "choice_ro5_portal3_3".equals(choice)) {
                JSONObject ndP = currentNodeAtCursor(cur);
                if (ndP != null && ndP.getIntValue("type") == 1048576 && !ndP.getBooleanValue("zone_end")) {
                    JSONObject cursorP = player.getJSONObject("cursor");
                    int entryZoneP = cursorP.getIntValue("zone");
                    JSONObject entryPosP = cursorP.getJSONObject("position");
                    if (enterSkyZone(userData, cur, entryZoneP, entryPosP, false)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject skyRes = delta(cur);
                        skyRes.put("items", items);
                        return skyRes;
                    }
                }
            }

            // ── r2 误入奇境「瞥视」→ teleport_3（TELEPORT）进入绀碧摇篮侧层 zone_7 ──
            if ("rogue_2".equals(theme) && "choice_ro2_teleport_3".equals(choice)) {
                JSONObject ndT = currentNodeAtCursor(cur);
                if (ndT != null && ndT.getIntValue("type") == 8192) {
                    if (enterR2SideZone(cur)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject sideRes = delta(cur);
                        sideRes.put("items", items);
                        return sideRes;
                    }
                }
            }

            // ── r3 树篱之途「树上就不能走吗？」→ TELEPORT 进入深埋迷境侧层 ──
            if ("rogue_3".equals(theme) && choice != null && choice.startsWith("choice_ro3_portal")) {
                JSONObject ndT3 = currentNodeAtCursor(cur);
                if (ndT3 != null && ndT3.getIntValue("type") == 8192) {
                    if (enterR3SideZone(cur)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject sideRes3 = delta(cur);
                        sideRes3.put("items", items);
                        return sideRes3;
                    }
                }
            }

            // ── r4 诡谲断章入口：思维边界 nportal/eportal「进入其中」或 变幻之城「我回去了？」(special=时光凯旋) ──
            if ("rogue_4".equals(theme) && choice != null
                    && (choice.startsWith("choice_ro4_nportal") || choice.startsWith("choice_ro4_eportal")
                            || "choice_ro4_normal8_3".equals(choice))) {
                boolean r4Special = "choice_ro4_normal8_3".equals(choice);
                if (enterR4SideZone(cur, r4Special)) {
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject sideRes4 = delta(cur);
                    sideRes4.put("items", items);
                    return sideRes4;
                }
            }

            // ── r5 今昔境入口（f7 明灭顶 误入奇境(特)「古今交汇」）：portal boss 场景 ──
            //    _1 融入残识 +7 烛火；_2 焚香点烛 +6；_4 该考量行动了 +6；_3 睁开双眼—— → 进入 zone_sky_2
            // r5 入卷（ED4 关键）：杂疑 lokksp_3 / 先行一步 scout_4/5 → 首次入卷获得【无墨长卷】final_6
            if ("rogue_5".equals(theme) && ("choice_ro5_lokksp_3".equals(choice)
                    || "choice_ro5_scout_4".equals(choice) || "choice_ro5_scout_5".equals(choice))) {
                java.util.Set<String> haveRj = ownedRunRelics(cur);
                // PRTS：持有【无封长盒】(final_5) 且未持有【云与漆】(final_1) 才能入卷
                if (!haveRj.contains("rogue_5_relic_final_5")) {
                    return bad("需要无封长盒才能入卷", 1);
                }
                if (haveRj.contains("rogue_5_relic_final_1")) {
                    return bad("已持有云与漆，无法入卷", 1);
                }
                String enrChar = r5EnrollChar(cur, body);
                if (enrChar == null) {
                    return bad("没有可入卷的干员", 1);
                }
                if (!haveRj.contains("rogue_5_relic_final_6")) {
                    addRelic(cur, "rogue_5_relic_final_6", 1);
                    ArknightsApplication.LOGGER.info("[rlv2] r5 首次入卷 → 获得无墨长卷 rogue_5_relic_final_6（开启 f7 明灭顶路线）");
                }
                recInc(cur, "cntRujuan", 1);
            }
            // r5 大狩维天（f7 明灭顶·命运所指）：选「我们上吧」结束事件 → 非入卷干员禁用、入卷干员回归
            if ("rogue_5".equals(theme) && ("choice_ro5_end4_3".equals(choice) || "choice_ro5_end4_9".equals(choice))
                    && currentLevel(cur) == 7) {
                r5GrandHuntComplete(cur);
            }
            // r5 误入奇境「焚香点烛」类选项（USE_STASHED_TICKET）：消耗 1 张留存招募券
            if ("rogue_5".equals(theme) && choice != null
                    && (choice.matches("choice_ro5_portal\\d+_2") || "choice_ro5_portalboss_2".equals(choice))) {
                consumeStashTicket(cur);
            }
            if ("rogue_5".equals(theme) && choice != null && choice.startsWith("choice_ro5_portalboss_")) {
                // _5 凝视仪器 / _6 直面祂 仅在持有追忆仪（final_7 / feature_ending_5）时可选
                if (("choice_ro5_portalboss_5".equals(choice) || "choice_ro5_portalboss_6".equals(choice))
                        && !ownedRunRelics(cur).contains("rogue_5_relic_final_7")
                        && !hasAnyPrefix(ownedRunRelics(cur), "rogue_5_feature_ending_5")) {
                    return bad("需要追忆仪", 1);
                }
                JSONObject recPB = cur.getJSONObject("record");
                if (recPB == null) {
                    recPB = new JSONObject(true);
                    cur.put("record", recPB);
                }
                if ("choice_ro5_portalboss_1".equals(choice)) {
                    recPB.put("_candleBase", 7);
                } else if ("choice_ro5_portalboss_2".equals(choice) || "choice_ro5_portalboss_4".equals(choice)) {
                    recPB.put("_candleBase", 6);
                }
                if ("choice_ro5_portalboss_3".equals(choice)) {
                    int baseCandle = recPB.getIntValue("_candleBase");
                    if (baseCandle <= 0) {
                        baseCandle = 7;
                    }
                    recPB.remove("_candleBase");
                    JSONObject cursorPB = player.getJSONObject("cursor");
                    int entryZonePB = cursorPB.getIntValue("zone");
                    JSONObject entryPosPB = cursorPB.getJSONObject("position");
                    if (enterSky2Zone(userData, cur, entryZonePB, entryPosPB, baseCandle)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject sky2Res = delta(cur);
                        sky2Res.put("items", items);
                        return sky2Res;
                    }
                }
            }

            // ── r6 误入奇境（黑潭）：choice_ro6_portal{层}{a/b}_4「成功了」→ 扣 1 加工品进 zone_portal_normal_* ──
            if ("rogue_6".equals(theme) && choice != null && choice.matches("choice_ro6_portal\\d+[ab]_4")) {
                if (enterR6PortalZone(cur)) {
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject r6pRes = delta(cur);
                    r6pRes.put("items", items);
                    return r6pRes;
                }
            }

            // r6 制图桌（end5）：「端详那册精致的图纸」→ 固定获得【生命蓝图】rogue_6_relic_final_10
            if ("rogue_6".equals(theme) && "choice_ro6_end5_3".equals(choice)) {
                addRelic(cur, "rogue_6_relic_final_10", 1);
                recInc(cur, "cntBlueprint", 1);
                ArknightsApplication.LOGGER.info("[rlv2] r6 制图桌：获得【生命蓝图】rogue_6_relic_final_10");
            }
            // r6 结局2「好奇心与死」：消耗 50 源石锭立即标记当前命运所指为「窥视箱中」（_end2Box），之后可再访
            if ("rogue_6".equals(theme) && "choice_ro6_end1_1".equals(choice)) {
                JSONObject ndFate = nodeAtPos(cur, player.getJSONObject("cursor").getJSONObject("position"));
                if (ndFate != null) {
                    ndFate.put("_end2Box", true);
                    ndFate.remove("_end1Fate");
                    ArknightsApplication.LOGGER.info("[rlv2] r6 好奇心与死：花费 50 源石锭将命运所指标记为【窥视箱中】");
                }
            }
            // r6 结局2「窥视箱中」：选「保护证据/这块石板…」→ 当前命运所指节点变为险路恶敌并开战
            //   end2_6 → 混沌源阶理论 ro6_b_5；end2_3（经 _5 持祭日之契）→ 失恒常量 ro6_b_5_b
            if ("rogue_6".equals(theme) && ("choice_ro6_end2_3".equals(choice) || "choice_ro6_end2_6".equals(choice))) {
                JSONObject posE2 = player.getJSONObject("cursor").getJSONObject("position");
                JSONObject ndE2 = nodeAtPos(cur, posE2);
                if (ndE2 != null) {
                    boolean hardE2 = "choice_ro6_end2_3".equals(choice)
                            || (cur.getJSONObject("record") != null
                                && cur.getJSONObject("record").getBooleanValue("_r6HardBoss"));
                    ndE2.put("type", 4);
                    ndE2.put("zone_end", true);
                    ndE2.put("stage", hardE2 ? "ro6_b_5_b" : "ro6_b_5");
                    ndE2.put("_end2Boss", true);
                    JSONObject bc2 = new JSONObject(true);
                    JSONObject b2 = new JSONObject(true);
                    b2.put("state", 0);
                    bc2.put("battle", b2);
                    JSONObject bp2 = new JSONObject(true);
                    bp2.put("index", "e_22");
                    bp2.put("type", "BATTLE");
                    bp2.put("content", bc2);
                    JSONArray ba2 = new JSONArray();
                    ba2.add(bp2);
                    player.put("pending", ba2);
                    player.put("state", "PENDING");
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject bRes2 = delta(cur);
                    bRes2.put("items", items);
                    ArknightsApplication.LOGGER.info("[rlv2] r6 结局2 命运所指 → 险路恶敌 {}（{}）",
                            hardE2 ? "失恒常量" : "混沌源阶理论", hardE2 ? "ro6_b_5_b" : "ro6_b_5");
                    return bRes2;
                }
            }
            // r6 结局2 高难分支：持祭日之契选「等等，这东西不太对劲」→ 后续 L5 首领改用【失恒常量】ro6_b_5_b
            if ("rogue_6".equals(theme) && "choice_ro6_end2_5".equals(choice)) {
                JSONObject recHB = cur.getJSONObject("record");
                if (recHB == null) {
                    recHB = new JSONObject(true);
                    cur.put("record", recHB);
                }
                recHB.put("_r6HardBoss", true);
                ArknightsApplication.LOGGER.info("[rlv2] r6 结局2 高难分支：L5 首领将使用【失恒常量】ro6_b_5_b");
            }
            // ── r6 熄日余径·大红按钮：choice_ro6_end4_3「这下有麻烦了」→ 推 BATTLE（灰坑 ro6_s_1）──
            if ("rogue_6".equals(theme) && "choice_ro6_end4_3".equals(choice)) {
                JSONObject bc = new JSONObject(true);
                JSONObject b = new JSONObject(true);
                b.put("state", 0);
                bc.put("battle", b);
                JSONObject bp = new JSONObject(true);
                bp.put("index", "e_22");
                bp.put("type", "BATTLE");
                bp.put("content", bc);
                JSONArray ba = new JSONArray();
                ba.add(bp);
                player.put("pending", ba);
                player.put("state", "PENDING");
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                JSONObject bRes = delta(cur);
                bRes.put("items", items);
                return bRes;
            }

            // 官服实测（024_26 rogue_3）：选项本身是「进入战斗」→ 推 BATTLE 待办（state:0）
            // 水月（rogue_2）：选项 displayData.itemId 以 _dice 结尾 → 「获得N掷骰次数」（此处只加次数，
            // 掷骰待办在 pending 落定后再推，否则会被场景分支覆盖）
            grantDiceCount(cur, theme, choice);

            // 灯火（san）：选项描述里带「获得N灯火 / 消耗N灯火」→ 直接增减（上限 100）
            // 官服表里 16 个选项带这类文案，例如 choice_ro2_rest_6「获得15灯火」、
            // choice_ro2_bossb2_2「消耗20灯火，获得一件随机收藏品」
            JSONObject choiceDef = choiceDef(theme, choice);
            if (choiceDef != null) {
                int lampDelta = parseLampDelta(choiceDef.getString("description"));
                if (lampDelta != 0) {
                    JSONObject module = cur.getJSONObject("module");
                    JSONObject san = module == null ? null : module.getJSONObject("san");
                    if (san != null) {
                        int now = Math.max(0, Math.min(100, san.getIntValue("sanity") + lampDelta));
                        san.put("sanity", now);
                        ArknightsApplication.LOGGER.info("[rlv2] 灯火 {}（{}）→ {}", lampDelta > 0 ? "+" : "", lampDelta, now);
                    }
                }
                // 获得启示：官服文案「获得启示」→ 授予一个 squadBuff（灯火明亮给强化版）
                if (grantsInspiration(choiceDef.getString("title"), choiceDef.getString("description"))) {
                    grantInspiration(cur, theme);
                }
            }

            // 地区委托：选中 choice_ro2_task_N → 记下难度档与委托 id（官服 record.nodeMission={"rogue_2_task_016":2}）
            if (choice != null && choice.matches("choice_ro\\d+_task_\\d+")) {
                JSONObject rec = cur.getJSONObject("record");
                if (rec == null) {
                    rec = new JSONObject(true);
                    cur.put("record", rec);
                }
                String tierStr = choice.substring(choice.lastIndexOf('_') + 1);
                try {
                    rec.put("pendingTaskTier", Integer.parseInt(tierStr));
                } catch (Exception ignored) {
                }
                rec.put("pendingTaskId", theme + "_task_" + String.format("%03d", 1 + RANDOM.nextInt(99)));
            }

            if (choiceTriggersBattle(theme, choice)) {
                JSONObject battleContent = new JSONObject(true);
                JSONObject battle = new JSONObject(true);
                battle.put("state", 0);
                battleContent.put("battle", battle);
                JSONObject p = new JSONObject(true);
                p.put("index", "e_22");
                p.put("type", "BATTLE");
                p.put("content", battleContent);
                JSONArray arr = new JSONArray();
                arr.add(p);
                player.put("pending", arr);
                player.put("state", "PENDING");
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                JSONObject battleResult = delta(cur);
                battleResult.put("items", items);
                return battleResult;
            }

            // 官方场景链：优先抓包实证 (当前场景, choice) → nextScene，其次 choices 表 nextSceneId
            String nextScene = nextSceneForChoice(cur, theme, choice);
            if (nextScene != null) {
                JSONArray scene = buildSceneByPrefix(cur, nextScene);
                if (scene == null) {
                    scene = buildSceneById(cur, nextScene);
                }
                if (scene != null) {
                    player.put("pending", scene);
                    player.put("state", "PENDING");
                    // 官服 r5：部分选项先抽铜钱再进结果场景（chest_5 → DRAW_COPPER{rewards:[fight_12,res_1]} + SCENE(chest_6)；
                    // res6_16 → DRAW_COPPER + SCENE(res6_9)）
                    if ("rogue_5".equals(theme) && ("choice_ro5_chest_5".equals(choice) || "choice_ro5_res6_16".equals(choice))) {
                        JSONArray drawRw = new JSONArray();
                        if ("choice_ro5_chest_5".equals(choice)) {
                            JSONObject r1 = new JSONObject(true);
                            r1.put("id", "rogue_5_relic_fight_12");
                            r1.put("count", 1);
                            drawRw.add(r1);
                            JSONObject r2 = new JSONObject(true);
                            r2.put("id", "rogue_5_relic_res_1");
                            r2.put("count", 1);
                            drawRw.add(r2);
                        }
                        pushDrawCopperPending(cur, drawRw);
                    }
                    // 官服实测（009_10 rogue_2）：许愿类选项（leftDecoType=DICE）→ pending 变成 ["DICE","SCENE"]
                    if (choiceTriggersDice(theme, choice)) {
                        pushDiceIfNeeded(cur, theme, player);
                    }
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject result = delta(cur);
                    result.put("items", items);
                    return result;
                }
            }

            // 官服实测（006_06 rogue_6）：/rlv2/selectChoice {"choice":"choice_ro6_final1_3"}
            // 直接把 cursor.zone 1001 → 1002，即「在险路尽头场景里选推进」= 进下一层
            if (choice != null && !isLeaveChoice(cur, choice)) {
                JSONObject cursorPos = player.getJSONObject("cursor").getJSONObject("position");
                JSONObject here = nodeAtPos(cur, cursorPos);
                int hereType = here == null ? 0 : here.getIntValue("type");
                String th = cur.getJSONObject("game").getString("theme");
                // 仅 ZONE_END 选项才进层；其它非 leave 选项必须正常走 nextScene/效果（场景链）
                boolean atExit = isZoneEndChoice(cur, choice);
                if (atExit) {
                    int level = currentLevel(cur);
                    int targetMax = targetMaxFloorForTheme(cur, th);
                    String plannedEnding = level >= targetMax
                            ? resolveEndingAllThemes(cur, th, level, defaultEnding(th))
                            : null;
                    if (plannedEnding != null) {
                        String ending = plannedEnding;
                        player.put("toEnding", ending);
                        ArknightsApplication.LOGGER.info("[rlv2] 结局判定：theme={} level={} targetMax={} → {}",
                                th, level, targetMax, ending);
                        JSONObject content = buildGiveUpSettleContent(cur, userData);
                        content.put("success", 1);
                        JSONObject result = content.getJSONObject("result");
                        if (result != null) {
                            JSONObject b = result.getJSONObject("brief");
                            if (b != null) {
                                b.put("success", 1);
                                b.put("over", true);
                                b.put("ending", ending);
                                b.put("level", level);
                                b.put("endZoneId", "zone_" + level);
                            }
                        }
                        JSONObject settlePend = new JSONObject(true);
                        settlePend.put("index", "e_88");
                        settlePend.put("type", "GAME_SETTLE");
                        settlePend.put("content", content);
                        JSONArray pendArr = new JSONArray();
                        pendArr.add(settlePend);
                        player.put("pending", pendArr);
                        player.put("state", "PENDING");
                        ArknightsApplication.LOGGER.info("[rlv2] 第 {} 层（最后一层）通关 → 结局 {}，推 GAME_SETTLE", level, ending);
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject endResult = delta(cur);
                        endResult.put("items", items);
                        return endResult;
                    }
                    ArknightsApplication.LOGGER.info("[rlv2] 险路尽头选择 {}（第 {} 层）→ 进入第 {} 层", choice, level, level + 1);
                    player.put("pending", new JSONArray());
                    player.put("state", "WAIT_MOVE");
                    enterZone(userData, cur, level + 1);
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject advResult = delta(cur);
                    advResult.put("items", items);
                    return advResult;
                }
            }

            boolean leave = isLeaveChoice(cur, choice);
            if (leave) {
                // 岁兽残识：离开事件/泉水场景 → 完成天空节点（ap-1、揭示邻格、泉/ap0 返回原层入口）
                if (isCurrentSkyZone(cur)) {
                    boolean returned = completeSkyNode(userData, cur, "choice_leave", choice);
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject skyChoiceRes = delta(cur);
                    skyChoiceRes.put("items", items);
                    if (returned) {
                        skyChoiceRes.put("pushMessage", skyLeavePushMessage());
                    }
                    return skyChoiceRes;
                }
                player.put("pending", new JSONArray());
                player.put("state", "WAIT_MOVE");
                if (isLinearTheme(theme)) {
                    // r1–r5 线状图：在出口场景（WISH/TREASURE/STORY 等）选「离开」→ 进下一层/结局
                    if (isLinearAtExit(cur) && advanceLinearExit(userData, cur, theme, "choice_leave:" + choice)) {
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        JSONObject advResult = delta(cur);
                        advResult.put("items", items);
                        return advResult;
                    }
                    // r2：离开场景时若还有剩余掷骰次数，会再弹 DICE
                    if (choiceTriggersDice(theme, choice)) {
                        pushDiceIfNeeded(cur, theme, player);
                    }
                } else {
                    // 官服实证（041_12）：退出选项这一包，把当前格的 gridZone.state 置 2（= 已完成 ✓）
                    markCurrentState2(cur);
                    // 官服实证（041_09）：离开场景 → 揭示前方（fts 留到离开该格时再写）
                    revealAroundCursor(cur, theme, 2);
                    seedGridZoneModule(cur, theme);
                    // 官服实测（009_12 rogue_2）：离开场景时若还有剩余掷骰次数，会再弹 DICE
                    if (choiceTriggersDice(theme, choice)) {
                        pushDiceIfNeeded(cur, theme, player);
                    }
                }
            } else {
                player.put("state", "PENDING");
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("items", items);
            return result;
        }
    }

    private static final java.util.Map<String, Object[]> CHOICE_SAMPLES = new java.util.HashMap<>();

    static {
        // choiceId → {itemId, count}
        CHOICE_SAMPLES.put("choice_hp_1", new Object[]{"rogue_1_hp", 3});
        CHOICE_SAMPLES.put("choice_rest_1", new Object[]{"rogue_1_hp", 5});
        CHOICE_SAMPLES.put("choice_ent1_3", new Object[]{"rogue_1_gold", 3});
        CHOICE_SAMPLES.put("choice_blood2_1", new Object[]{"rogue_1_gold", 20});
        CHOICE_SAMPLES.put("choice_up2_1", new Object[]{"rogue_1_upgrade_ticket_all", 1});
        CHOICE_SAMPLES.put("choice_recruit1_2", new Object[]{"rogue_1_recruit_ticket_all", 1});
        CHOICE_SAMPLES.put("choice_treasure1_1", new Object[]{"@relic", 1});
    }

    private static boolean isLeaveChoice(JSONObject cur, String choice) {
        if (choice == null) {
            return true;
        }
        if ("choice_leave".equals(choice)) {
            return true;
        }
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject def = details == null || details.getJSONObject("choices") == null ? null
                : details.getJSONObject("choices").getJSONObject(choice);
        return def != null && "LEAVE".equals(def.getString("type"));
    }

    /** 真正的层出口选项：r6 的 ZONE_END（final1_3 / evacuate*_4）。其它非 leave 选项只是场景链，不能提前进层。 */
    private static boolean isZoneEndChoice(JSONObject cur, String choice) {
        if (choice == null) {
            return false;
        }
        String theme = cur.getJSONObject("game").getString("theme");
        JSONObject details = themeDetails(theme);
        JSONObject def = details == null || details.getJSONObject("choices") == null ? null
                : details.getJSONObject("choices").getJSONObject(choice);
        if (def != null && "ZONE_END".equals(def.getString("type"))) {
            return true;
        }
        return "choice_ro6_final1_3".equals(choice)
                || (choice.startsWith("choice_ro6_evacuate") && choice.endsWith("_4"));
    }

    private static JSONArray applyChoiceEffect(JSONObject userData, JSONObject cur, String choice) {
        JSONArray items = new JSONArray();
        if (choice == null) {
            return items;
        }
        String theme = cur.getJSONObject("game").getString("theme");

        // ① 表驱动结算（覆盖六主题 2000+ 选项，来自描述文本 + 抓包真值）
        JSONObject themeEffects = choiceEffects().getJSONObject(theme);
        JSONObject eff = themeEffects == null ? null : themeEffects.getJSONObject(choice);
        if (eff != null) {
            JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
            JSONObject detailsC = themeDetails(theme);
            JSONObject choiceDef = detailsC == null || detailsC.getJSONObject("choices") == null ? null
                    : detailsC.getJSONObject("choices").getJSONObject(choice);
            String choiceDesc = choiceDef == null ? "" : String.valueOf(choiceDef.getString("description"));

            // 概率类选项：描述里带「几率」→ 按 config.rogue.choiceChanceSuccess 掷骰
            boolean chanceFail = false;
            if (choiceDesc.contains("几率")) {
                double rate = choiceChanceSuccess();
                chanceFail = RANDOM.nextDouble() >= rate;
            }

            JSONArray costs = eff.getJSONArray("costs");
            if (costs != null) {
                for (int i = 0; i < costs.size(); i++) {
                    JSONObject c = costs.getJSONObject(i);
                    String id = c.getString("id");
                    int n = c.getIntValue("count");
                    if (n <= 0) {
                        n = 1;
                    }
                    if (id != null && id.endsWith("_gold")) {
                        prop.put("gold", Math.max(0, prop.getIntValue("gold") - n));
                        recInc(cur, "cntUseGold", n);
                        JSONObject rec = cur.getJSONObject("record");
                        if (rec == null) {
                            rec = new JSONObject(true);
                            rec.put("brief", null);
                            cur.put("record", rec);
                        }
                        rec.put("lastSpendGold", n);   // 供「获得消耗的所有源石锭」使用
                    } else if (id != null && id.endsWith("_hp")) {
                        JSONObject hp = prop.getJSONObject("hp");
                        hp.put("current", Math.max(0, hp.getIntValue("current") - n));
                        recInc(cur, "cntUseHp", n);
                    } else if (id != null && id.endsWith("_population")) {
                        JSONObject pop = prop.getJSONObject("population");
                        pop.put("max", Math.max(0, pop.getIntValue("max") - n));
                    } else if (id != null && (id.endsWith("_key") || id.contains("_key_") || "KEY_POINT".equals(id))) {
                        recInc(cur, "cntUseKey", n);
                        recInc(cur, "cntUseItem", n);
                    } else if (id != null && (id.endsWith("_dice") || "DICE_POINT".equals(id))) {
                        recInc(cur, "cntUseDice", n);
                        recInc(cur, "cntUseItem", n);
                    } else if (id != null && !id.isEmpty()) {
                        recInc(cur, "cntUseItem", n);
                    }
                }
            }
            // 动态量：描述「获得消耗的所有源石锭」→ 退还本次消耗的源石锭
            boolean refundSpent = choiceDesc.contains("获得消耗的所有源石锭");
            JSONArray rewards = eff.getJSONArray("rewards");
            if (refundSpent) {
                JSONObject rec = cur.getJSONObject("record");
                int spent = rec == null ? 0 : rec.getIntValue("lastSpendGold");
                if (spent > 0) {
                    prop.put("gold", prop.getIntValue("gold") + spent);
                    JSONObject one = new JSONObject(true);
                    one.put("id", theme + "_gold");
                    one.put("count", spent);
                    items.add(one);
                    return items;
                }
            }
            if (chanceFail) {
                ArknightsApplication.LOGGER.info("[rlv2] 概率选项 {} 未命中，只结算消耗", choice);
                return items;
            }
            if (rewards != null) {
                for (int i = 0; i < rewards.size(); i++) {
                    JSONObject it = rewards.getJSONObject(i);
                    String id = it.getString("id");
                    int n = it.getIntValue("count");
                    if (n <= 0) {
                        n = 1;
                    }
                    if (id == null) {
                        continue;
                    }
                    applyShopItem(userData, cur, id, n);
                    JSONObject one = new JSONObject(true);
                    one.put("id", id);
                    one.put("count", n);
                    items.add(one);
                }
            }
            if (eff.getBooleanValue("randomRelic")) {
                String relic = randomRelic(theme, cur);
                if (relic != null) {
                    addRelic(cur, relic, 1);
                    JSONObject one = new JSONObject(true);
                    one.put("id", relic);
                    one.put("count", 1);
                    items.add(one);
                }
            }
            if (eff.getBooleanValue("randomTicket")) {
                JSONObject details2 = themeDetails(theme);
                JSONObject tickets = details2 == null ? null : details2.getJSONObject("recruitTickets");
                if (tickets != null && !tickets.isEmpty()) {
                    java.util.List<String> ids = new java.util.ArrayList<>(tickets.keySet());
                    String tid = ids.get(RANDOM.nextInt(ids.size()));
                    addRecruitTicket(cur, tid, false);
                    JSONObject one = new JSONObject(true);
                    one.put("id", tid);
                    one.put("count", 1);
                    items.add(one);
                }
            }
            if (!items.isEmpty() || (costs != null && !costs.isEmpty())) {
                return items;
            }
        }

        JSONObject details = themeDetails(theme);
        JSONObject def = details == null || details.getJSONObject("choices") == null ? null
                : details.getJSONObject("choices").getJSONObject(choice);
        JSONObject display = def == null ? null : def.getJSONObject("displayData");
        String itemId = display == null ? null : display.getString("itemId");
        String func = display == null ? null : display.getString("funcIconId");
        String desc = def == null ? null : def.getString("description");

        String sampleItem = null;
        int count = 0;
        Object[] sample = CHOICE_SAMPLES.get(choice);
        if (sample != null) {
            sampleItem = (String) sample[0];
            count = (Integer) sample[1];
        } else if (desc != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<@[^>]*get>(\\d+)</>").matcher(desc);
            if (m.find()) {
                count = Integer.parseInt(m.group(1));
            }
        }
        if (sampleItem != null) {
            itemId = sampleItem;
        } else if (itemId == null && "hp".equals(func)) {
            itemId = theme + "_hp";
        } else if (itemId == null && "gold".equals(func)) {
            itemId = theme + "_gold";
        } else if (itemId == null && "relic".equals(func)) {
            itemId = "@relic";
        }

        // 消耗（描述里 消耗<@ro.lose>N</>）：按关键词区分 生命/希望/护盾/源石锭
        if (desc != null) {
            if (def != null && "LEAVE".equalsIgnoreCase(def.getString("type"))) {
                return items;
            }
            java.util.regex.Matcher lose = java.util.regex.Pattern
                    .compile("<@[^>]*lose>(\\d+)</>").matcher(desc);
            if (lose.find()) {
                int cost = Integer.parseInt(lose.group(1));
                JSONObject prop0 = cur.getJSONObject("player").getJSONObject("property");
                if (desc.contains("生命")) {
                    JSONObject hp = prop0.getJSONObject("hp");
                    hp.put("current", Math.max(1, hp.getIntValue("current") - cost));
                    recInc(cur, "cntUseHp", cost);
                } else if (desc.contains("希望")) {
                    JSONObject pop = prop0.getJSONObject("population");
                    pop.put("max", Math.max(0, pop.getIntValue("max") - cost));
                } else if (desc.contains("护盾")) {
                    prop0.put("shield", Math.max(0, prop0.getIntValue("shield") - cost));
                } else {
                    prop0.put("gold", Math.max(0, prop0.getIntValue("gold") - cost));
                    recInc(cur, "cntUseGold", cost);
                }
            }
            // 启发式增益兜底：当 itemId 为空时按描述文本识别常见资源标签
            if ((itemId == null || itemId.isEmpty()) && count > 0) {
                JSONObject prop0 = cur.getJSONObject("player").getJSONObject("property");
                if (desc.contains("护盾")) {
                    prop0.put("shield", prop0.getIntValue("shield") + count);
                    return items;
                } else if (desc.contains("希望")) {
                    JSONObject pop = prop0.getJSONObject("population");
                    pop.put("max", pop.getIntValue("max") + count);
                    recInc(cur, "cntGainPopulation", count);
                    return items;
                } else if (desc.contains("目标生命")) {
                    JSONObject hp = prop0.getJSONObject("hp");
                    hp.put("current", hp.getIntValue("current") + count);
                    return items;
                } else if (desc.contains("源石锭")) {
                    prop0.put("gold", prop0.getIntValue("gold") + count);
                    recInc(cur, "cntGainGold", count);
                    return items;
                } else if (desc.contains("坍缩")) {
                    JSONObject mod = cur.getJSONObject("module");
                    JSONObject chaos = mod == null ? null : mod.getJSONObject("chaos");
                    if (chaos != null) {
                        if (desc.contains("减少") || desc.contains("降低") || desc.contains("去除")) {
                            chaos.put("value", Math.max(0, chaos.getIntValue("value") - count));
                            recInc(cur, "cntLoseChaosBuff", 1);
                        } else {
                            chaos.put("value", chaos.getIntValue("value") + count);
                        }
                    }
                    return items;
                } else if (desc.contains("抗干扰")) {
                    JSONObject mod = cur.getJSONObject("module");
                    JSONObject vis = mod == null ? null : mod.getJSONObject("vision");
                    if (vis != null) {
                        vis.put("value", vis.getIntValue("value") + count);
                    }
                    return items;
                }
            }
        }

        if (itemId == null || itemId.isEmpty()) {
            return items;
        }
        JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
        if (itemId.endsWith("_hp")) {
            JSONObject hp = prop.getJSONObject("hp");
            hp.put("current", hp.getIntValue("current") + Math.max(count, 1));
            JSONObject it = new JSONObject(true);
            it.put("id", itemId);
            it.put("count", Math.max(count, 1));
            items.add(it);
        } else if (itemId.endsWith("_gold")) {
            int addG = Math.max(count, 1);
            prop.put("gold", prop.getIntValue("gold") + addG);
            recInc(cur, "cntGainGold", addG);
            JSONObject it = new JSONObject(true);
            it.put("id", itemId);
            it.put("count", addG);
            items.add(it);
        } else if ("@relic".equals(itemId) || itemId.contains("_relic")) {
            if ("@relic".equals(itemId)) {
                String relic = randomRelic(theme, cur);
                if (relic != null) {
                    addRelic(cur, relic, 1);
                    JSONObject it = new JSONObject(true);
                    it.put("id", relic);
                    it.put("count", 1);
                    items.add(it);
                }
            } else {
                addRelic(cur, itemId, Math.max(count, 1));
                JSONObject it = new JSONObject(true);
                it.put("id", itemId);
                it.put("count", Math.max(count, 1));
                items.add(it);
            }
        } else if (itemId.contains("recruit_ticket")) {
            addRecruitTicket(cur, itemId, false);
            JSONObject it = new JSONObject(true);
            it.put("id", itemId);
            it.put("count", Math.max(count, 1));
            items.add(it);
        } else if (itemId.contains("upgrade_ticket")) {
            addRecruitTicket(cur, itemId, true);
            JSONObject it = new JSONObject(true);
            it.put("id", itemId);
            it.put("count", Math.max(count, 1));
            items.add(it);
        } else {
            int addCnt = Math.max(count, 1);
            JSONObject inv = cur.getJSONObject("inventory");
            JSONObject consumable = inv.getJSONObject("consumable");
            if (consumable == null) {
                consumable = new JSONObject(true);
                inv.put("consumable", consumable);
            }
            consumable.put(itemId, consumable.getIntValue(itemId) + addCnt);
            recInc(cur, "cntGainItem", addCnt);
            recIncMap(cur, "cntGainById", itemId, addCnt);
            JSONObject it = new JSONObject(true);
            it.put("id", itemId);
            it.put("count", addCnt);
            items.add(it);
        }
        return items;
    }

    private static String randomRelic(String theme, JSONObject cur) {
        JSONObject details = themeDetails(theme);
        JSONObject relics = details == null ? null : details.getJSONObject("relics");
        if (relics == null || relics.isEmpty()) {
            return null;
        }
        JSONObject owned = cur.getJSONObject("inventory").getJSONObject("relic");
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (String k : relics.keySet()) {
            String id = relics.getJSONObject(k).getString("id");
            if (!isRealRelicId(id) || id.contains("_final_") || id.contains("_relic_a")) {
                continue;
            }
            boolean has = false;
            if (owned != null) {
                for (String ok : owned.keySet()) {
                    if (id.equals(owned.getJSONObject(ok).getString("id"))) {
                        has = true;
                        break;
                    }
                }
            }
            if (!has) {
                ids.add(id);
            }
        }
        return ids.isEmpty() ? null : ids.get(RANDOM.nextInt(ids.size()));
    }

    private static void addRecruitTicket(JSONObject cur, String ticketId, boolean upgrade) {
        JSONObject inv = cur.getJSONObject("inventory");
        JSONObject recruit = inv.getJSONObject("recruit");
        if (recruit == null) {
            recruit = new JSONObject(true);
            inv.put("recruit", recruit);
        }
        int i = recruit.size() + 1;
        String index = "t_" + i;
        while (recruit.containsKey(index)) {
            i++;
            index = "t_" + i;
        }
        JSONObject ticket = new JSONObject(true);
        ticket.put("index", index);
        ticket.put("id", ticketId);
        ticket.put("state", 1);
        ticket.put("list", new JSONArray());
        ticket.put("result", null);
        ticket.put("ts", ArknightsApplication.getTimestamp());
        ticket.put("from", upgrade ? "upgrade" : "choice");
        ticket.put("mustExtra", 0);
        ticket.put("needAssist", false);
        recruit.put(index, ticket);
    }

    @PostMapping(value = {"/shopAction"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject shopAction(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        boolean leave = body != null && body.getIntValue("leave") == 1;
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/shopAction leave=" + leave);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONArray bought = body == null ? null : body.getJSONArray("buy");
            JSONArray recycled = body == null ? null : body.getJSONArray("recycle");
            if (recycled != null && !recycled.isEmpty()) {
                // 卖出：支持收藏品（inventory.relic）与废品零件（module.scrap.inventory）回收
                JSONObject propR = cur.getJSONObject("player").getJSONObject("property");
                JSONObject relicInv = cur.getJSONObject("inventory").getJSONObject("relic");
                JSONObject scrapMod = cur.getJSONObject("module") == null ? null
                        : cur.getJSONObject("module").getJSONObject("scrap");
                JSONObject scrapInv = scrapMod == null ? null : scrapMod.getJSONObject("inventory");
                for (int i = 0; i < recycled.size(); i++) {
                    String key = recycled.getString(i);
                    if (relicInv != null && relicInv.containsKey(key)) {
                        relicInv.remove(key);
                        propR.put("gold", propR.getIntValue("gold") + 3);
                        recInc(cur, "cntGainGold", 3);
                        recInc(cur, "cntShopSell", 1);
                        ArknightsApplication.LOGGER.info("[rlv2] 卖出收藏品 {} → +3 源石锭", key);
                    } else if (scrapInv != null && scrapInv.containsKey(key)) {
                        JSONObject scrapEntry = scrapInv.getJSONObject(key);
                        int sellPrice = scrapEntry == null ? 1 : Math.max(1, scrapEntry.getIntValue("value"));
                        scrapInv.remove(key);
                        propR.put("gold", propR.getIntValue("gold") + sellPrice);
                        recInc(cur, "cntGainGold", sellPrice);
                        recInc(cur, "cntShopSell", 1);
                        recInc(cur, "cntShopSellScrap", 1);
                        ArknightsApplication.LOGGER.info("[rlv2] 卖出零件 {} → +{} 源石锭", key, sellPrice);
                    }
                }
            }
            JSONObject shop = findShop(cur);
            if (shop != null && bought != null && !bought.isEmpty()) {
                JSONArray goods = shop.getJSONArray("goods");
                JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
                // EMPLOY 应急助力：每次进入最多雇佣 3 名（PRTS）；已售出（count=0）的数量计入上限
                boolean employShop = shop.getString("id") != null && shop.getString("id").endsWith("_employ");
                int hiredNow = 0;
                if (employShop && goods != null) {
                    for (int gi = 0; gi < goods.size(); gi++) {
                        if (goods.getJSONObject(gi).getIntValue("count") <= 0) {
                            hiredNow++;
                        }
                    }
                }
                for (int i = 0; i < bought.size(); i++) {
                    String idx = bought.getString(i);
                    JSONObject good = null;
                    if (goods != null) {
                        for (int k = 0; k < goods.size(); k++) {
                            if (idx.equals(goods.getJSONObject(k).getString("index"))) {
                                good = goods.getJSONObject(k);
                                break;
                            }
                        }
                    }
                    if (good == null) {
                        ArknightsApplication.LOGGER.warn("[rlv2] 商店里没有 index={} 的商品", idx);
                        continue;
                    }
                    int count = good.getIntValue("count");
                    // 价格直接取 goods.priceCount：打劫成功的商店里它已经被清零（见 makeShopFree）
                    int price = good.getIntValue("priceCount");
                    if (count <= 0) {
                        ArknightsApplication.LOGGER.warn("[rlv2] 商品 {} 已售罄", idx);
                        continue;
                    }
                    if (employShop && hiredNow >= 3) {
                        ArknightsApplication.LOGGER.warn("[rlv2] EMPLOY 应急助力每次最多雇佣 3 名，忽略 {}", idx);
                        continue;
                    }
                    String buyPriceId = good.getString("priceId");
                    boolean payHp = buyPriceId != null && buyPriceId.endsWith("_hp");
                    if (payHp) {
                        // 岁兽残识·易与：以目标生命支付（不低于 1）
                        JSONObject hpShop = prop.getJSONObject("hp");
                        int hpCur = hpShop == null ? 0 : hpShop.getIntValue("current");
                        if (hpCur - price < 1) {
                            ArknightsApplication.LOGGER.warn("[rlv2] 目标生命不足（{}-{}<1），买不了 {}", hpCur, price, idx);
                            continue;
                        }
                        hpShop.put("current", hpCur - price);
                        recInc(cur, "cntUseHp", price);
                    } else {
                        if (prop.getIntValue("gold") < price) {
                            ArknightsApplication.LOGGER.warn("[rlv2] 源石锭不足，买不了 {}", idx);
                            continue;
                        }
                        prop.put("gold", prop.getIntValue("gold") - price);
                        recInc(cur, "cntUseGold", price);
                    }
                    if (employShop) {
                        hiredNow++;
                    }
                    good.put("count", count - 1);
                    recInc(cur, "cntShopBuy", 1);
                    String itemId = good.getString("itemId");
                    applyShopItem(userData, cur, itemId, 1);
                    ArknightsApplication.LOGGER.info("[rlv2] 商店购买 {} → {}（-{} {}）", itemId, price,
                            payHp ? "目标生命" : "源石锭");
                }
            }
            JSONObject player = cur.getJSONObject("player");
            if (leave) {
                // r5/r6 商店待办类型是 BATTLE_SHOP；r1–r4 部分主题是 SHOP
                removePending(cur, "SHOP");
                removePending(cur, "BATTLE_SHOP");
                // 岁兽残识商店：离开 → 完成天空节点（state=2、ap-1、揭示邻格；ap 归零则返回原层）
                if (isCurrentSkyZone(cur)) {
                    boolean returnedSky = completeSkyNode(userData, cur, "shop", null);
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject skyShopRes = delta(cur);
                    skyShopRes.put("items", new JSONArray());
                    if (returnedSky) {
                        skyShopRes.put("pushMessage", skyLeavePushMessage());
                    }
                    return skyShopRes;
                }
                // 官服实证：r1–r5 线状图最右列出口商店（r1 f1 SHOP / r2 f1、r4 f1 BATTLE_SHOP）离开即进下一层
                String shopTheme = cur.getJSONObject("game").getString("theme");
                if (isLinearTheme(shopTheme) && isLinearAtExit(cur)
                        && advanceLinearExit(userData, cur, shopTheme, "shop")) {
                    userDao.setUserData(uid, userData);
                    com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                    JSONObject advShop = delta(cur);
                    advShop.put("items", new JSONArray());
                    return advShop;
                }
                // 官服 B服 实测（024_22 rogue_3）：离开商店后推 PREDICT 待办 {"predict":{}}
                if (hasPredictModule(cur)) {
                    JSONObject predict = new JSONObject(true);
                    JSONObject content = new JSONObject(true);
                    content.put("predict", predict);
                    JSONObject p = new JSONObject(true);
                    p.put("index", "e_19");
                    p.put("type", "PREDICT");
                    p.put("content", content);
                    JSONArray pending = player.getJSONArray("pending");
                    if (pending == null) {
                        pending = new JSONArray();
                        player.put("pending", pending);
                    }
                    pending.add(p);
                    player.put("state", "PENDING");
                    ArknightsApplication.LOGGER.info("[rlv2] 离开商店 → 推出 PREDICT 待办（theme={}）", shopTheme);
                }
                JSONArray pendAfterShop = player.getJSONArray("pending");
                player.put("state", (pendAfterShop == null || pendAfterShop.isEmpty()) ? "WAIT_MOVE" : "PENDING");
            } else {
                player.put("state", "PENDING");
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("items", new JSONArray());
            return result;
        }
    }
    private static void pushRecruitPending(JSONObject cur, String ticketKey) {
        JSONObject player = cur.getJSONObject("player");
        JSONArray pending = player.getJSONArray("pending");
        if (pending == null) {
            pending = new JSONArray();
            player.put("pending", pending);
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject p = pending.getJSONObject(i);
            if ("RECRUIT".equals(p.getString("type"))) {
                return;   // 已有招募待办，避免重复
            }
        }
        JSONObject rec = new JSONObject(true);
        rec.put("ticket", ticketKey);
        JSONObject content = new JSONObject(true);
        content.put("recruit", rec);
        JSONObject p = new JSONObject(true);
        p.put("index", "e_6");
        p.put("type", "RECRUIT");
        p.put("content", content);
        pending.add(0, p);
        player.put("state", "PENDING");
    }

    private static JSONObject player(JSONObject cur) {
        return cur.getJSONObject("player");
    }

    private static JSONObject themeModules(String theme) {
        if (ArknightsApplication.roguelikeTopicTable == null) {
            return null;
        }
        JSONObject modules = ArknightsApplication.roguelikeTopicTable.getJSONObject("modules");
        return modules == null ? null : modules.getJSONObject(theme);
    }

    private static void pushDiceIfNeeded(JSONObject cur, String theme, JSONObject player) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject diceState = module == null ? null : module.getJSONObject("dice");
        if (diceState == null) {
            return;
        }
        int count = diceState.getIntValue("count");
        if (count <= 0) {
            return;
        }
        JSONObject mods = themeModules(theme);
        JSONObject diceData = mods == null ? null : mods.getJSONObject("dice");
        if (diceData == null) {
            return;
        }
        JSONObject diceDefs = diceData.getJSONObject("dice");
        JSONObject def = diceDefs == null ? null : diceDefs.getJSONObject(diceState.getString("id"));
        int faces = def == null ? 6 : def.getIntValue("diceFaceCount");
        if (faces <= 0) {
            faces = 6;
        }
        int roll = 1 + RANDOM.nextInt(faces);
        JSONObject events = diceData.getJSONObject("diceEvents");
        // 官方规则（6 次抓包验证）：
        //   ① 先定组（每次不同，按上下文/随机）
        //   ② 组内取 dicePointMax >= roll 且最小的那个
        //   例：roll=5 → group_1 命中 e2@5(GOOD)、group_13 命中 e28@5、group_16 命中 e34@5
        java.util.Map<String, java.util.List<JSONObject>> byGroup = new java.util.LinkedHashMap<>();
        if (events != null) {
            for (String key : events.keySet()) {
                JSONObject ev = events.getJSONObject(key);
                String g = ev.getString("diceGroupId");
                byGroup.computeIfAbsent(g, k -> new java.util.ArrayList<>()).add(ev);
            }
        }
        String eventId = null;
        String groupId = null;
        // 官方 sanRanges（rogue_2）：灯火值决定掷骰组
        //   100 → dicegroup_1<通明>；99 → dicegroup_2<摇曳>；49 → dicegroup_3<暗淡>；0 → dicegroup_4<寂灭>
        String sanGroup = diceGroupBySanity(cur, theme);
        if (sanGroup != null && byGroup.containsKey(sanGroup)) {
            int bestMax = Integer.MAX_VALUE;
            for (JSONObject ev : byGroup.get(sanGroup)) {
                int max = ev.getIntValue("dicePointMax");
                if (max >= roll && max < bestMax) {
                    bestMax = max;
                    eventId = ev.getString("diceEventId");
                }
            }
            if (eventId != null) {
                groupId = sanGroup;
            }
        }
        if (!byGroup.isEmpty() && eventId == null) {
            java.util.List<String> groups = new java.util.ArrayList<>(byGroup.keySet());
            // 优先选「本组能匹配到事件」的组，再从中随机
            java.util.List<String> usable = new java.util.ArrayList<>();
            for (String g : groups) {
                int best = Integer.MAX_VALUE;
                for (JSONObject ev : byGroup.get(g)) {
                    int max = ev.getIntValue("dicePointMax");
                    if (max >= roll && max < best) {
                        best = max;
                    }
                }
                if (best != Integer.MAX_VALUE) {
                    usable.add(g);
                }
            }
            java.util.List<String> pool = usable.isEmpty() ? groups : usable;
            groupId = pool.get(RANDOM.nextInt(pool.size()));
            int bestMax = Integer.MAX_VALUE;
            for (JSONObject ev : byGroup.get(groupId)) {
                int max = ev.getIntValue("dicePointMax");
                if (max >= roll && max < bestMax) {
                    bestMax = max;
                    eventId = ev.getString("diceEventId");
                }
            }
        }
        if (eventId == null) {
            return;
        }
        JSONObject result = new JSONObject(true);
        result.put("diceRoll", roll);
        result.put("diceEventId", eventId);
        result.put("diceRuleGroupId", groupId);
        // 官服抓包（diceEve_19 结果 GOOD）里 result 带 reward，表里 diceEvents 没有 reward 字段
        // → 按 diceResultClass 推断：GOOD/BEST 发一件收藏品
        String resultClass = null;
        if (events != null && eventId != null) {
            for (String key : events.keySet()) {
                JSONObject ev = events.getJSONObject(key);
                if (eventId.equals(ev.getString("diceEventId"))) {
                    resultClass = ev.getString("diceResultClass");
                    break;
                }
            }
        }
        if ("GOOD".equalsIgnoreCase(resultClass) || "BEST".equalsIgnoreCase(resultClass)) {
            String relicId = randomRelicId(theme);
            if (relicId != null) {
                JSONArray reward = new JSONArray();
                JSONObject one = new JSONObject(true);
                one.put("id", relicId);
                one.put("type", "ITEM");
                one.put("count", 1);
                reward.add(one);
                result.put("reward", reward);
                addRelic(cur, relicId, 1);
                ArknightsApplication.LOGGER.info("[rlv2] 掷骰 {} → 发收藏品 {}", resultClass, relicId);
            }
        }
        JSONObject dice = new JSONObject(true);
        dice.put("result", result);
        dice.put("rerollCount", 0);
        dice.put("_isSancheck", false);
        dice.put("_done", false);
        dice.put("_history", new JSONArray());
        JSONObject content = new JSONObject(true);
        content.put("dice", dice);
        JSONObject pend = new JSONObject(true);
        pend.put("index", "e_18");
        pend.put("type", "DICE");
        pend.put("content", content);
        JSONArray pending = player.getJSONArray("pending");
        if (pending == null) {
            pending = new JSONArray();
            player.put("pending", pending);
        }
        pending.add(0, pend);
        diceState.put("count", count - 1);
        // 官服 r2：pending 里有 DICE 时 state 必须是 PENDING（之前调用方随后覆盖成 WAIT_MOVE，客户端不弹掷骰）
        player.put("state", "PENDING");
        ArknightsApplication.LOGGER.info("[rlv2] 掷骰 {} 面 → 点数 {} 事件 {}", faces, roll, eventId);
    }

    private static boolean hasPredictModule(JSONObject cur) {
        // 官服实证：PREDICT 是 rogue_3（萨米）专属（B 服 024_22 离开商店推 PREDICT）；
        // r5 的 module.vision 是岁兽残识视野，不产生 PREDICT 待办 → 之前泛化导致 r5 商店离开多推 PREDICT。
        String theme = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
        if ("rogue_3".equals(theme)) {
            return true;
        }
        JSONObject module = cur.getJSONObject("module");
        return module != null && module.getJSONObject("predict") != null;
    }

    private static JSONObject findShop(JSONObject cur) {
        JSONArray pending = cur.getJSONObject("player").getJSONArray("pending");
        if (pending == null) {
            return null;
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject p = pending.getJSONObject(i);
            String type = p.getString("type");
            if (!"SHOP".equals(type) && !"BATTLE_SHOP".equals(type)) {
                continue;
            }
            JSONObject content = p.getJSONObject("content");
            if (content == null) {
                continue;
            }
            JSONObject shop = content.getJSONObject("shop");
            if (shop == null) {
                shop = content.getJSONObject("battleShop");
            }
            if (shop != null) {
                return shop;
            }
        }
        return null;
    }

    /** 商店买入零件：按 itemId 放入 module.scrap.inventory（s_N，容量上限 limit） */
    private static void grantScrapById(JSONObject cur, String itemId) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        if (scrap == null) {
            return;
        }
        JSONObject inv = scrap.getJSONObject("inventory");
        if (inv == null) {
            inv = new JSONObject(true);
            scrap.put("inventory", inv);
        }
        int limit = scrap.getIntValue("limit");
        if (limit <= 0) {
            limit = 10;
        }
        if (inv.size() >= limit) {
            return;
        }
        int n = 1;
        while (inv.containsKey("s_" + n)) {
            n++;
        }
        JSONObject one = new JSONObject(true);
        one.put("instId", "s_" + n);
        one.put("id", itemId);
        one.put("value", 2);
        one.put("useCnt", 0);
        one.put("ts", ArknightsApplication.getTimestamp());
        inv.put("s_" + n, one);
        recInc(cur, "cntGainScrap", 1);
        ArknightsApplication.LOGGER.info("[rlv2] 商店买入零件 {} → s_{}", itemId, n);
    }

    /** EMPLOY 应急助力买入干员：按 char_table 建实例并入队 troop.chars（instId 取下一个空位） */
    private static void recruitEmployChar(JSONObject userData, JSONObject cur, String charId) {
        JSONObject c = buildCharFromTable(charId);
        if (c == null) {
            ArknightsApplication.LOGGER.warn("[rlv2] EMPLOY 干员 {} 在 character_table 中不存在", charId);
            return;
        }
        JSONObject troop = cur.getJSONObject("troop");
        if (troop == null) {
            troop = new JSONObject(true);
            cur.put("troop", troop);
        }
        JSONObject chars = troop.getJSONObject("chars");
        if (chars == null) {
            chars = new JSONObject(true);
            troop.put("chars", chars);
        }
        int instId = 0;
        while (chars.containsKey(String.valueOf(instId)) && instId < 500) {
            instId++;
        }
        c.put("instId", String.valueOf(instId));
        c.put("troopInstId", String.valueOf(instId));
        chars.put(String.valueOf(instId), c);
        recInc(cur, "cntRecruitChar", 1);
        recInc(cur, "cntRecruitFree", 1);
        recIncMap(cur, "cntRecruitProfession", String.valueOf(charProfession(charId)), 1);
        ArknightsApplication.LOGGER.info("[rlv2] EMPLOY 应急助力入职 {} → instId={}", charId, instId);
    }

    private static void applyShopItem(JSONObject userData, JSONObject cur, String itemId, int count) {
        if (itemId == null) {
            return;
        }
        if (itemId.contains("_scrap_")) {
            grantScrapById(cur, itemId);
            return;
        }
        if (itemId.startsWith("char_")) {
            recruitEmployChar(userData, cur, itemId);
            return;
        }
        if (itemId.contains("_relic")) {
            addRelic(cur, itemId, Math.max(count, 1));
            return;
        }
        if (itemId.contains("recruit_ticket") || itemId.contains("upgrade_ticket")) {
            addRecruitTicket(cur, itemId, itemId.contains("upgrade_ticket"));
            return;
        }
        // gameConst 映射：hp / hpmax / shield / gold / hope / capacity / exp
        String theme = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
        JSONObject details = theme == null ? null : themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
        if (gameConst != null) {
            int n = count;
            if (itemId.equals(gameConst.getString("hpItemId"))) {
                JSONObject hp = prop.getJSONObject("hp");
                int v = hp.getIntValue("current") + n;
                if (hp.getIntValue("max") > 0) {
                    v = Math.min(v, hp.getIntValue("max"));
                }
                hp.put("current", Math.max(0, v));
                return;
            }
            if (itemId.equals(gameConst.getString("maxHpItemId"))) {
                JSONObject hp = prop.getJSONObject("hp");
                hp.put("max", Math.max(0, hp.getIntValue("max") + n));
                if (n > 0) {
                    hp.put("current", hp.getIntValue("current") + n);
                }
                return;
            }
            if (itemId.equals(gameConst.getString("shieldItemId"))) {
                prop.put("shield", Math.max(0, prop.getIntValue("shield") + n));
                return;
            }
            if (itemId.equals(gameConst.getString("goldItemId"))) {
                prop.put("gold", Math.max(0, prop.getIntValue("gold") + n));
                if (n > 0) {
                    recInc(cur, "cntGainGold", n);
                }
                return;
            }
            if (itemId.equals(gameConst.getString("populationItemId"))) {
                JSONObject pop = prop.getJSONObject("population");
                pop.put("max", Math.max(0, pop.getIntValue("max") + n));
                if (n > 0) {
                    recInc(cur, "cntGainPopulation", n);
                }
                return;
            }
            if (itemId.equals(gameConst.getString("squadCapacityItemId"))) {
                prop.put("capacity", Math.max(0, prop.getIntValue("capacity") + n));
                return;
            }
            if (itemId.equals(gameConst.getString("expItemId"))) {
                prop.put("exp", Math.max(0, prop.getIntValue("exp") + n));
                return;
            }
        }
        // 兜底：按后缀判断
        if (itemId.endsWith("_hp")) {
            JSONObject hp = prop.getJSONObject("hp");
            hp.put("current", hp.getIntValue("current") + Math.max(count, 1));
        } else if (itemId.endsWith("_gold")) {
            int addG = Math.max(count, 1);
            prop.put("gold", prop.getIntValue("gold") + addG);
            recInc(cur, "cntGainGold", addG);
        } else {
            int addCnt = Math.max(count, 1);
            recIncMap(cur, "cntGainById", itemId, addCnt);
            JSONObject capsules = details == null ? null : details.getJSONObject("capsuleDict");
            JSONObject exploreTools = details == null ? null : details.getJSONObject("exploreTools");
            if ((capsules != null && capsules.containsKey(itemId)) || itemId.contains("_capsule")) {
                recInc(cur, "cntGainCapsule", addCnt);
                recInc(cur, "cntGainItem", addCnt);
                JSONObject buffObj = cur.getJSONObject("buff");
                if (buffObj == null) {
                    buffObj = new JSONObject(true);
                    cur.put("buff", buffObj);
                }
                JSONObject cap = new JSONObject(true);
                cap.put("id", itemId);
                cap.put("ts", ArknightsApplication.getTimestamp());
                buffObj.put("capsule", cap);
                return;
            }
            if ((exploreTools != null && exploreTools.containsKey(itemId))
                    || itemId.contains("_active_tool") || itemId.contains("_explore_tool")) {
                recInc(cur, "cntGainActiveTool", addCnt);
                recInc(cur, "cntGainItem", addCnt);
                JSONObject inv = cur.getJSONObject("inventory");
                JSONObject et = inv.getJSONObject("exploreTool");
                if (et == null) {
                    et = new JSONObject(true);
                    inv.put("exploreTool", et);
                }
                String toolIdx = "et_" + (et.size() + 1);
                JSONObject tEntry = new JSONObject(true);
                tEntry.put("index", toolIdx);
                tEntry.put("id", itemId);
                tEntry.put("ts", ArknightsApplication.getTimestamp());
                et.put(toolIdx, tEntry);
                return;
            }
            recInc(cur, "cntGainItem", addCnt);
            JSONObject inv = cur.getJSONObject("inventory");
            JSONObject consumable = inv.getJSONObject("consumable");
            if (consumable == null) {
                consumable = new JSONObject(true);
                inv.put("consumable", consumable);
            }
            consumable.put(itemId, consumable.getIntValue(itemId) + addCnt);
        }
    }

    /** 按坐标在当前区域里找节点 */
    private static JSONObject nodeAtPos(JSONObject cur, JSONObject pos) {
        if (pos == null) {
            return null;
        }
        JSONObject zones = cur.getJSONObject("map") == null ? null : cur.getJSONObject("map").getJSONObject("zones");
        if (zones == null) {
            return null;
        }
        JSONObject zone = zones.getJSONObject(String.valueOf(cur.getJSONObject("player").getJSONObject("cursor").getIntValue("zone")));
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null) {
            return null;
        }
        for (String key : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(key);
            JSONObject p = n == null ? null : n.getJSONObject("pos");
            if (p != null && p.getIntValue("x") == pos.getIntValue("x")
                    && p.getIntValue("y") == pos.getIntValue("y")) {
                return n;
            }
        }
        return null;
    }

    /**
     * rogue_6 真实节点位值（抓包实证，和 nodeTypeData 的键顺序**不一致**！）：
     *   16→REST(rest_enter×7)  32→INCIDENT(normal1/bomb1/res4/task2 …48 次)
     *   512→WISH(wish_enter×9) 1024→SACRIFICE(sacrifice1_enter×7) 2048→EXPEDITION(scout_enter×11)
     *   4096→BATTLE_SHOP(pending BATTLE_SHOP×34) 8192→PORTAL(portal3a_enter×7)
     *   2097152→SCRAP_SHOP(BATTLE_SHOP×13) 8388608→FINAL(final1_enter×28)
     *   16777216→EVACUATE(evacuate_enter) 268435456→EMPTY(无 pending×17)
     *   1/2/4 = 普通/紧急/首领作战（ro6_n_ / ro6_e_ / ro6_b_ 关卡）
     */
    private static String rogue6TypeName(int type) {
        // GA metadata Torappu.RoguelikeEventType 权威位值（2026-11-11 解码实证）
        switch (type) {
            case 1:
                return "BATTLE_NORMAL";
            case 2:
                return "BATTLE_ELITE";
            case 4:
                return "BATTLE_BOSS";
            case 8:
                return "SHOP";
            case 16:
                return "REST";
            case 32:
                return "INCIDENT";
            case 64:
                return "TREASURE";
            case 128:
                return "ENTERTAINMENT";
            case 256:
                // 未定型占位：具体类型由 stage 前缀/定型结果决定
                return "UNKNOWN";
            case 512:
                return "WISH";
            case 1024:
                return "SACRIFICE";
            case 2048:
                return "EXPEDITION";
            case 4096:
                return "BATTLE_SHOP";
            case 8192:
                return "PORTAL";
            case 16384:
                return "MISSION";
            case 32768:
                return "STORY";
            case 65536:
                return "STORY_HIDDEN";
            case 131072:
                return "ALCHEMY";
            case 262144:
                return "DUEL";
            case 524288:
                return "STASHED_RECRUIT";
            case 1048576:
                return "SPECIAL_ZONE";
            case 2097152:
                return "SCRAP_SHOP";
            case 4194304:
                return "DOOR";
            case 8388608:
                return "FINAL";
            case 16777216:
                return "EVACUATE";
            case 33554432:
                return "EMPLOY";
            case 67108864:
                return "LIGHT";
            case 134217728:
                return "BATTLE_SAVAGE";
            case 268435456:
                return "EMPTY";
            default:
                return null;
        }
    }

    /** 节点位值 → 类型名；全 6 代统一走 Torappu.RoguelikeEventType 全 30 项真实位枚举 */
    private static String typeNameOf(String theme, int type) {
        return rogue6TypeName(type);
    }

    private static String nodeTypeNameAt(JSONObject cur, JSONObject pos) {
        if (pos == null) {
            return null;
        }
        String theme = cur.getJSONObject("game").getString("theme");
        java.util.List<String> names = com.hypergryph.arknights.core.function.RogueMapGen.nodeTypeNames(theme);
        JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
        JSONObject zone = zones == null ? null
                : zones.getJSONObject(String.valueOf(cur.getJSONObject("player").getJSONObject("cursor").getIntValue("zone")));
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null) {
            return null;
        }
        for (String key : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(key);
            JSONObject p = n.getJSONObject("pos");
            if (p == null) {
                continue;
            }
            if (p.getIntValue("x") == pos.getIntValue("x") && p.getIntValue("y") == pos.getIntValue("y")) {
                return typeNameOf(theme, n.getIntValue("type"));
            }
        }
        return null;
    }

    private static String journalStageId(JSONObject cur) {
        JSONArray pending = cur.getJSONObject("player").getJSONArray("pending");
        if (pending == null) {
            return null;
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject p = pending.getJSONObject(i);
            if (!"BATTLE".equals(p.getString("type"))) {
                continue;
            }
            JSONObject content = p.getJSONObject("content");
            JSONObject battle = content == null ? null : content.getJSONObject("battle");
            if (battle == null) {
                continue;
            }
            String stage = battle.getString("stageId");
            if (stage == null) {
                stage = battle.getString("stage");
            }
            if (stage != null) {
                return stage;
            }
        }
        return null;
    }

    private static void recInc(JSONObject cur, String key, int delta) {
        if (cur == null || delta == 0) {
            return;
        }
        JSONObject record = cur.getJSONObject("record");
        if (record == null) {
            record = new JSONObject(true);
            cur.put("record", record);
        }
        record.put(key, record.getIntValue(key) + delta);
    }

    private static void recIncMap(JSONObject cur, String mapKey, String subKey, int delta) {
        if (cur == null || mapKey == null || subKey == null || subKey.isEmpty() || delta == 0) {
            return;
        }
        JSONObject record = cur.getJSONObject("record");
        if (record == null) {
            record = new JSONObject(true);
            cur.put("record", record);
        }
        JSONObject map = record.getJSONObject(mapKey);
        if (map == null) {
            map = new JSONObject(true);
            record.put(mapKey, map);
        }
        map.put(subKey, map.getIntValue(subKey) + delta);
    }

    private static int charRarityIndex(String charId) {
        if (charId == null || ArknightsApplication.characterJson == null) {
            return -1;
        }
        JSONObject def = ArknightsApplication.characterJson.getJSONObject(charId);
        if (def == null) {
            return -1;
        }
        Object raw = def.get("rarity");
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        if (raw instanceof String) {
            String s = (String) raw;
            if (s.startsWith("TIER_")) {
                try {
                    return Integer.parseInt(s.substring(5)) - 1;
                } catch (Exception ignored) {
                }
            }
            try {
                return Integer.parseInt(s);
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    private static void recordBattleDetailStats(JSONObject cur, JSONObject decrypted) {
        if (cur == null || decrypted == null) {
            return;
        }
        JSONObject battleData = decrypted.getJSONObject("battleData");
        JSONObject stats = battleData == null ? null : battleData.getJSONObject("stats");
        if (stats == null) {
            return;
        }
        // 1. CntBattlePawn: 统计 charStats 中非 token_ 的 SPAWN 次数；回退 extraBattleInfo
        int spawned = 0;
        JSONArray charStats = stats.getJSONArray("charStats");
        if (charStats != null) {
            for (int i = 0; i < charStats.size(); i++) {
                JSONObject one = charStats.getJSONObject(i);
                if (one == null) {
                    continue;
                }
                JSONObject key = one.getJSONObject("Key");
                if (key == null || !"SPAWN".equals(key.getString("counterType"))) {
                    continue;
                }
                String cid = key.getString("charId");
                if (cid != null && cid.startsWith("token_")) {
                    continue;
                }
                int val = one.getIntValue("Value");
                if (val > 0) {
                    spawned += val;
                }
            }
        }
        if (spawned == 0) {
            JSONObject extra = stats.getJSONObject("extraBattleInfo");
            if (extra != null) {
                for (String k : extra.keySet()) {
                    if (k != null && k.startsWith("SPAWN,")) {
                        String cid = k.substring("SPAWN,".length());
                        if (!cid.startsWith("token_")) {
                            int val = extra.getIntValue(k);
                            if (val > 0) {
                                spawned += val;
                            }
                        }
                    }
                }
            }
        }
        if (spawned > 0) {
            recInc(cur, "cntBattlePawn", spawned);
        }
        // 2. KillCerternEnemy & ENEMY_KILL_EXCLUDE: 统计 enemyStats 中 HP_ZERO 击杀明细
        JSONArray enemyStats = stats.getJSONArray("enemyStats");
        if (enemyStats != null) {
            for (int i = 0; i < enemyStats.size(); i++) {
                JSONObject one = enemyStats.getJSONObject(i);
                if (one == null) {
                    continue;
                }
                JSONObject key = one.getJSONObject("Key");
                if (key == null || !"HP_ZERO".equals(key.getString("counterType"))) {
                    continue;
                }
                String eid = key.getString("enemyId");
                int val = one.getIntValue("Value");
                if (eid != null && !eid.isEmpty() && val > 0) {
                    recIncMap(cur, "cntKillByEnemy", eid, val);
                }
            }
        }
        // 3. ProtectBox：统计 extraBattleInfo 中保护宝箱/存活装置计数
        int protectBox = 0;
        JSONObject extra = stats.getJSONObject("extraBattleInfo");
        if (extra != null) {
            for (String k : extra.keySet()) {
                if (k == null) {
                    continue;
                }
                String low = k.toLowerCase();
                if (low.contains("protect") || low.contains("chest") || low.contains("box") || low.contains("treasure")) {
                    int val = extra.getIntValue(k);
                    if (val > 0) {
                        protectBox += val;
                    }
                }
            }
        }
        if (protectBox > 0) {
            recInc(cur, "cntProtectBox", protectBox);
        }
    }

    private static void recIncNodeType(JSONObject cur, String typeName) {
        if (cur == null || typeName == null) {
            return;
        }
        JSONObject record = cur.getJSONObject("record");
        if (record == null) {
            record = new JSONObject(true);
            cur.put("record", record);
        }
        JSONObject byType = record.getJSONObject("cntNodeByType");
        if (byType == null) {
            byType = new JSONObject(true);
            record.put("cntNodeByType", byType);
        }
        byType.put(typeName, byType.getIntValue(typeName) + 1);
    }

    private static void accumulateBp(JSONObject userData, JSONObject cur, int score) {
        if (score <= 0) {
            return;
        }
        String theme = cur.getJSONObject("game") == null ? null : cur.getJSONObject("game").getString("theme");
        if (theme == null || theme.isEmpty()) {
            return;
        }
        JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
        if (themeOuter == null) {
            return;
        }
        double bonus = bpBonus(cur, theme);
        int bpGain = (int) Math.round(score * (1.0 + bonus));

        JSONObject bp = themeOuter.getJSONObject("bp");
        if (bp == null) {
            bp = new JSONObject(true);
            bp.put("point", 0);
            bp.put("reward", new JSONObject(true));
            themeOuter.put("bp", bp);
        }
        bp.put("point", bp.getIntValue("point") + bpGain);

        JSONObject buff = themeOuter.getJSONObject("buff");
        if (buff == null) {
            buff = new JSONObject(true);
            buff.put("pointOwned", 0);
            buff.put("pointCost", 0);
            buff.put("unlocked", new JSONObject(true));
            buff.put("score", 0);
            themeOuter.put("buff", buff);
        }
        buff.put("score", buff.getIntValue("score") + score);
        buff.put("pointOwned", computePointOwned(theme, bp.getIntValue("point"), buff.getIntValue("score")));
    }

    private static int layerScore(String theme, int zones) {
        int[] table = "rogue_6".equals(theme)
                ? new int[]{0, 40, 80, 150, 270, 400, 550, 650}
                : new int[]{0, 30, 80, 150, 270, 400, 550, 650};
        int idx = Math.max(0, Math.min(zones - 1, table.length - 1));
        return table[idx];
    }

    private static double difficultyMultiplier(String theme, String mode, int modeGrade) {
        if ("EASY".equals(mode) && !"rogue_3".equals(theme)) {
            return 0.5;   // rogue_3 没有简单难度
        }
        int[] table;
        if ("rogue_3".equals(theme)) {
            table = new int[]{-40, -20, 0, 10, 20, 25, 30, 35, 40, 45, 50, 50, 50, 50, 50, 50};
        } else if ("rogue_1".equals(theme) || "rogue_2".equals(theme)) {
            table = new int[]{0, 5, 10, 15, 20, 30, 40, 50, 50, 50, 50, 50, 50, 50, 50, 50};
        } else {
            table = new int[]{0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 50, 50, 50, 50, 50};
        }
        int g = Math.max(0, Math.min(modeGrade, table.length - 1));
        return 1.0 + table[g] / 100.0;
    }

    private static int officialBaseScore(JSONObject cur, JSONObject record, String mode) {
        String theme = themeOf(cur);
        int zones = record.getIntValue("cntZone");
        int steps = record.getIntValue("cntArrivedNode");
        int normal = record.getIntValue("cntBattleNormal");
        int elite = record.getIntValue("cntBattleElite");
        int boss = record.getIntValue("cntBattleBoss");
        int recruit = record.getIntValue("cntRecruitChar");
        int items = gainedItemCount(cur, record);
        return layerScore(theme, zones) + steps + normal * 10 + elite * 20 + boss * 30
                + recruit * 2 + items * 5;
    }

    private static int gainedItemCount(JSONObject cur, JSONObject record) {
        int sum = -1;          // -1：官方口径不含「初始收藏品」，见下方 initRelic
        boolean any = false;
        if (record != null) {
            // 实测核对（7 个官服样本）：capsuleList 不计入「获得物品数」，含它平均误差 2.91%、不含 1.45%
            for (String key : new String[]{"relicList", "activeToolList", "exploreToolList", "legacyList"}) {
                JSONArray arr = record.getJSONArray(key);
                if (arr != null) {
                    sum += arr.size();
                    any = true;
                }
            }
            // rogue_6 的废品（scrap）也算「战术道具」
            JSONObject scrap = record.getJSONObject("scrapCounter");
            if (scrap != null) {
                for (String k : scrap.keySet()) {
                    sum += scrap.getIntValue(k);
                }
                any = true;
            }
        }
        if (!any) {
            JSONObject inv = cur.getJSONObject("inventory");
            JSONObject relic = inv == null ? null : inv.getJSONObject("relic");
            sum += relic == null ? 0 : relic.size();
        }
        int initRelic = 1;     // 开局选秀给的收藏品（不含进「获得物品数」）
        JSONObject rec = cur.getJSONObject("record");
        if (rec != null && rec.containsKey("cntInitRelic")) {
            initRelic = rec.getIntValue("cntInitRelic");
        }
        return Math.max(0, sum - initRelic + 1);
    }

    private static int rlv2ScoreCap(String theme) {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            if (cfg != null) {
                JSONObject rogue = cfg.getJSONObject("rogue");
                JSONObject caps = rogue == null ? null : rogue.getJSONObject("scoreCap");
                int override = caps == null ? 0 : caps.getIntValue(theme);
                if (override > 0) {
                    return override;
                }
            }
        } catch (Exception ignored) {
        }
        int sum = buffTokenSum(theme);
        if (sum <= 0) {
            return 0;
        }
        int ratio = "rogue_1".equals(theme) ? outerBuffTokenRatio() : 200;
        return sum * ratio;
    }

    private static int computePointOwned(String theme, int bpPoint, int score) {
        int ratioBase;
        int value;
        if ("rogue_1".equals(theme)) {
            ratioBase = outerBuffTokenRatio();
            value = bpPoint;
        } else {
            ratioBase = 200;
            value = score;
        }
        int owned = ratioBase <= 0 ? value : value / ratioBase;
        int cap = buffTokenSum(theme);
        if (cap > 0 && owned > cap) {
            owned = cap;
        }
        return Math.max(0, owned);
    }

    private static int outerBuffTokenRatio() {
        JSONObject constant = ArknightsApplication.roguelikeTopicTable == null ? null
                : ArknightsApplication.roguelikeTopicTable.getJSONObject("constant");
        if (constant != null && constant.getIntValue("outerBuffTokenRatio") > 0) {
            return constant.getIntValue("outerBuffTokenRatio");
        }
        return 10;
    }

    private static double bpBonus(JSONObject cur, String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject relicsTable = details == null ? null : details.getJSONObject("relics");
        JSONObject owned = cur.getJSONObject("inventory") == null ? null
                : cur.getJSONObject("inventory").getJSONObject("relic");
        if (relicsTable == null || owned == null) {
            return 0.0;
        }
        double sum = 0.0;
        for (String k : owned.keySet()) {
            String id = owned.getJSONObject(k).getString("id");
            JSONObject relic = id == null ? null : relicsTable.getJSONObject(id);
            JSONArray buffs = relic == null ? null : relic.getJSONArray("buffs");
            if (buffs == null) {
                continue;
            }
            for (int i = 0; i < buffs.size(); i++) {
                JSONObject b = buffs.getJSONObject(i);
                if (!"bp_reward_increase".equals(b.getString("key"))) {
                    continue;
                }
                JSONArray bb = b.getJSONArray("blackboard");
                if (bb == null) {
                    continue;
                }
                for (int j = 0; j < bb.size(); j++) {
                    JSONObject one = bb.getJSONObject(j);
                    if ("value".equals(one.getString("key"))) {
                        sum += one.getDoubleValue("value");
                    }
                }
            }
        }
        return sum;
    }

    private static int buffTokenSum(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject dc = details == null ? null : details.getJSONObject("detailConst");
        return dc == null ? 0 : dc.getIntValue("outerBuffTokenSum");
    }

    @PostMapping(value = {"/getTicketAssistList"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getTicketAssistList(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        JSONObject out = new JSONObject(true);
        out.put("assistList", new JSONArray());
        out.put("playerDataDelta", new JSONObject(true));
        return out;
    }

    private static java.util.Set<String> bossIds(String theme) {
        java.util.Set<String> out = new java.util.HashSet<>();
        JSONObject details = themeDetails(theme);
        JSONObject gc = details == null ? null : details.getJSONObject("gameConst");
        JSONArray arr = gc == null ? null : gc.getJSONArray("bossIds");
        if (arr != null) {
            for (int i = 0; i < arr.size(); i++) {
                out.add(arr.getString(i));
            }
        }
        return out;
    }

    private static boolean ignoreShopBossKill() {
        JSONObject cfg = ArknightsApplication.serverConfig;
        JSONObject rogue = cfg == null ? null : cfg.getJSONObject("rogue");
        return rogue != null && rogue.getBooleanValue("ignoreShopBossKill");
    }

    private static boolean shopBossDefeated(JSONObject decrypted, String theme) {
        if (decrypted == null) {
            return false;
        }
        JSONObject stats = decrypted.getJSONObject("battleData") == null ? null
                : decrypted.getJSONObject("battleData").getJSONObject("stats");
        JSONArray enemyStats = stats == null ? null : stats.getJSONArray("enemyStats");
        if (enemyStats == null) {
            return false;
        }
        java.util.Set<String> bosses = bossIds(theme);
        for (int i = 0; i < enemyStats.size(); i++) {
            JSONObject one = enemyStats.getJSONObject(i);
            JSONObject key = one.getJSONObject("Key");
            if (key == null) {
                continue;
            }
            String enemyId = key.getString("enemyId");
            if (enemyId == null || !bosses.contains(enemyId)) {
                continue;
            }
            if ("HP_ZERO".equals(key.getString("counterType")) && one.getIntValue("Value") > 0) {
                ArknightsApplication.LOGGER.info("[rlv2] 商店老板 {} 被击败（HP_ZERO={}）", enemyId, one.getIntValue("Value"));
                return true;
            }
        }
        return false;
    }

    private static void makeShopFree(JSONObject player) {
        JSONArray arr = player.getJSONArray("pending");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JSONObject one = arr.getJSONObject(i);
            if (!"BATTLE_SHOP".equals(one.getString("type"))) {
                continue;
            }
            JSONObject shop = one.getJSONObject("content").getJSONObject("battleShop");
            if (shop == null) {
                continue;
            }
            JSONArray goods = shop.getJSONArray("goods");
            if (goods != null) {
                for (int g = 0; g < goods.size(); g++) {
                    goods.getJSONObject(g).put("priceCount", 0);
                }
            }
            ArknightsApplication.LOGGER.info("[rlv2] 商店被打劫：{} 件商品全部免费", goods == null ? 0 : goods.size());
        }
    }

    private static boolean oldPendingHasType(JSONObject player, String type) {
        JSONArray arr = player.getJSONArray("pending");
        if (arr == null) {
            return false;
        }
        for (int i = 0; i < arr.size(); i++) {
            if (type.equals(arr.getJSONObject(i).getString("type"))) {
                return true;
            }
        }
        return false;
    }

    private static void markShopRobbed(JSONObject player) {
        JSONArray arr = player.getJSONArray("pending");
        if (arr == null) {
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JSONObject one = arr.getJSONObject(i);
            if (!"BATTLE_SHOP".equals(one.getString("type"))) {
                continue;
            }
            JSONObject shop = one.getJSONObject("content").getJSONObject("battleShop");
            if (shop == null) {
                continue;
            }
            shop.put("canBattle", false);
            shop.put("hasBoss", false);
            ArknightsApplication.LOGGER.info("[rlv2] 商店已被打劫 → canBattle=false（此后购买免单）");
        }
    }

    @PostMapping(value = {"/shopBattleStart"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject shopBattleStart(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject body,
                                      HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending == null) {
                pending = new JSONArray();
                player.put("pending", pending);
            }
            // 找到商店待办，取出商品列表作为 addExcludeList
            JSONArray exclude = new JSONArray();
            for (int i = 0; i < pending.size(); i++) {
                JSONObject one = pending.getJSONObject(i);
                if (!"BATTLE_SHOP".equals(one.getString("type"))
                        && !"SHOP".equals(one.getString("type"))) {
                    continue;
                }
                JSONObject shop = one.getJSONObject("content").getJSONObject("battleShop");
                if (shop == null) {
                    shop = one.getJSONObject("content").getJSONObject("shop");
                }
                JSONArray goods = shop == null ? null : shop.getJSONArray("goods");
                if (goods != null) {
                    for (int g = 0; g < goods.size(); g++) {
                        String itemId = goods.getJSONObject(g).getString("itemId");
                        if (itemId != null) {
                            exclude.add(itemId);
                        }
                    }
                }
                break;
            }
            JSONObject battle = new JSONObject(true);
            battle.put("state", 0);
            battle.put("addExcludeList", exclude);
            JSONObject battleContent = new JSONObject(true);
            battleContent.put("battle", battle);
            JSONObject battlePend = new JSONObject(true);
            battlePend.put("index", "e_13");
            battlePend.put("type", "BATTLE");
            battlePend.put("content", battleContent);
            // BATTLE 放在队首，商店待办留在后面（官方顺序：BATTLE, BATTLE_SHOP）
            JSONArray next = new JSONArray();
            next.add(battlePend);
            for (int i = 0; i < pending.size(); i++) {
                next.add(pending.getJSONObject(i));
            }
            player.put("pending", next);
            player.put("state", "PENDING");
            ArknightsApplication.LOGGER.info("[rlv2] 商店开战（addExcludeList {} 项）", exclude.size());
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    // ──────────────────── 8 个独立实装的主题专属与通用路由 ────────────────────

    @PostMapping(value = {"/copper/gild"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject copperGild(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            String choice = body == null ? null : body.getString("choice");
            boolean leave = body != null && body.getBooleanValue("leave");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null && !pending.isEmpty()) {
                for (int i = 0; i < pending.size(); i++) {
                    if ("GILD_COPPER".equals(pending.getJSONObject(i).getString("type"))) {
                        pending.remove(i);
                        break;
                    }
                }
            }
            if (!leave && choice != null && !choice.isEmpty()) {
                JSONObject bag = copperBag(cur);
                JSONObject coin = bag == null ? null : bag.getJSONObject(choice);
                if (coin != null) {
                    String oldId = coin.getString("id");
                    String gildId = findGildCopperId(themeOf(cur), oldId);
                    if (gildId != null) {
                        coin.put("id", gildId);
                    }
                    coin.put("ts", ArknightsApplication.getTimestamp());
                    ArknightsApplication.LOGGER.info("[rlv2] 镀金铜钱 {} : {} → {}", choice, oldId, gildId);
                }
            }
            if (pending == null || pending.isEmpty()) {
                player.put("state", "WAIT_MOVE");
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    private static String findGildCopperId(String theme, String oldId) {
        if (oldId == null) {
            return null;
        }
        JSONObject mods = themeModules(theme == null ? "rogue_5" : theme);
        JSONObject copperMod = mods == null ? null : mods.getJSONObject("copper");
        JSONObject copperData = copperMod == null ? null : copperMod.getJSONObject("copperData");
        JSONObject gildTypes = copperMod == null ? null : copperMod.getJSONObject("copperGildTypeData");
        if (copperData == null) {
            return oldId;
        }
        JSONObject oldDef = copperData.getJSONObject(oldId);
        String groupId = oldDef == null ? null : oldDef.getString("groupId");
        if (groupId != null) {
            java.util.List<String> cands = new java.util.ArrayList<>();
            java.util.List<Integer> weights = new java.util.ArrayList<>();
            int totalW = 0;
            for (String k : copperData.keySet()) {
                JSONObject c = copperData.getJSONObject(k);
                if (c == null || !groupId.equals(c.getString("groupId")) || k.equals(oldId)) {
                    continue;
                }
                String gildType = c.getString("gildTypeId");
                if (gildType == null || gildType.isEmpty()) {
                    continue;
                }
                int w = 100;
                if (gildTypes != null && gildTypes.getJSONObject(gildType) != null) {
                    int cfgW = gildTypes.getJSONObject(gildType).getIntValue("weight");
                    if (cfgW > 0) {
                        w = cfgW;
                    }
                }
                cands.add(k);
                weights.add(w);
                totalW += w;
            }
            if (!cands.isEmpty()) {
                int roll = RANDOM.nextInt(Math.max(1, totalW));
                int acc = 0;
                for (int i = 0; i < cands.size(); i++) {
                    acc += weights.get(i);
                    if (roll < acc) {
                        return cands.get(i);
                    }
                }
                return cands.get(cands.size() - 1);
            }
        }
        return oldId;
    }

    @PostMapping(value = {"/copper/redraw"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject copperRedraw(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONObject prop = player.getJSONObject("property");
            JSONArray freezeIndexes = body == null ? null : body.getJSONArray("freezeIndexes");
            java.util.Set<Integer> frozen = new java.util.HashSet<>();
            if (freezeIndexes != null) {
                for (int i = 0; i < freezeIndexes.size(); i++) {
                    frozen.add(freezeIndexes.getIntValue(i));
                }
            }
            // 按 copperDrawFreezeCostCount 扣费锁槽重投
            int costGold = 0;
            JSONObject mods = themeModules(themeOf(cur));
            JSONObject cMod = mods == null ? null : mods.getJSONObject("copper");
            JSONObject mConsts = cMod == null ? null : cMod.getJSONObject("moduleConsts");
            JSONArray costArr = mConsts == null ? null : mConsts.getJSONArray("copperDrawFreezeCostCount");
            if (!frozen.isEmpty()) {
                if (costArr != null && !costArr.isEmpty()) {
                    int idx = Math.min(frozen.size() - 1, costArr.size() - 1);
                    costGold = costArr.getIntValue(idx);
                } else {
                    costGold = frozen.size() == 1 ? 1 : 5;
                }
            }
            if (costGold > 0 && prop != null) {
                prop.put("gold", Math.max(0, prop.getIntValue("gold") - costGold));
                recInc(cur, "cntUseGold", costGold);
            }
            JSONObject bag = copperBag(cur);
            java.util.List<String> bagKeys = bag == null ? new java.util.ArrayList<>()
                    : new java.util.ArrayList<>(bag.keySet());
            JSONArray newCopper = new JSONArray();
            String divineEventId = "";
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null) {
                for (int i = 0; i < pending.size(); i++) {
                    JSONObject p = pending.getJSONObject(i);
                    if (!"DRAW_COPPER".equals(p.getString("type"))) {
                        continue;
                    }
                    JSONObject draw = p.getJSONObject("content") == null ? null
                            : p.getJSONObject("content").getJSONObject("drawCopper");
                    if (draw == null) {
                        continue;
                    }
                    JSONArray oldCoins = draw.getJSONArray("copper");
                    int slots = oldCoins == null || oldCoins.isEmpty() ? Math.min(3, bagKeys.size()) : oldCoins.size();
                    java.util.Set<String> usedKeys = new java.util.HashSet<>();
                    for (int s = 0; s < slots; s++) {
                        if (frozen.contains(s) && oldCoins != null && s < oldCoins.size()) {
                            usedKeys.add(oldCoins.getString(s));
                        }
                    }
                    java.util.List<String> poolKeys = new java.util.ArrayList<>();
                    for (String bk : bagKeys) {
                        if (!usedKeys.contains(bk)) {
                            poolKeys.add(bk);
                        }
                    }
                    java.util.Collections.shuffle(poolKeys, RANDOM);
                    int pCursor = 0;
                    for (int s = 0; s < slots; s++) {
                        if (frozen.contains(s) && oldCoins != null && s < oldCoins.size()) {
                            newCopper.add(oldCoins.getString(s));
                        } else if (pCursor < poolKeys.size()) {
                            newCopper.add(poolKeys.get(pCursor++));
                        } else if (!bagKeys.isEmpty()) {
                            newCopper.add(bagKeys.get(RANDOM.nextInt(bagKeys.size())));
                        }
                    }
                    if (bag != null) {
                        java.util.Set<String> drawnSet = new java.util.HashSet<>();
                        for (int di = 0; di < newCopper.size(); di++) {
                            drawnSet.add(newCopper.getString(di));
                        }
                        for (String bk : bag.keySet()) {
                            JSONObject coinObj = bag.getJSONObject(bk);
                            if (coinObj != null) {
                                coinObj.put("isDrawn", drawnSet.contains(bk));
                            }
                        }
                    }
                    draw.put("copper", newCopper);
                    String oldEv = draw.getString("divineEventId");
                    divineEventId = oldEv == null ? "" : oldEv;
                    break;
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject out = delta(cur);
            out.put("copper", newCopper);
            out.put("divineEventId", divineEventId);
            out.put("hitReason", 0);
            out.put("exchangeInfo", new JSONObject(true));
            return out;
        }
    }

    @PostMapping(value = {"/game/confirmExpeditonReturn", "/game/confirmExpeditionReturn"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmExpeditonReturn(@RequestHeader(value = "secret", required = false) String secret,
                                             @RequestBody(required = false) JSONObject body,
                                             HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject troop = cur.getJSONObject("troop");
            if (troop != null) {
                troop.put("hasExpeditionReturn", false);
                troop.put("expedition", new JSONArray());
                troop.put("expeditionReturn", null);
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/confirmTraderReturn"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmTraderReturn(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject mod = cur.getJSONObject("module");
            if (mod != null && mod.getJSONObject("trader") != null) {
                mod.getJSONObject("trader").put("needConfirmReturn", false);
            }
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null) {
                for (int i = pending.size() - 1; i >= 0; i--) {
                    if ("TRADER_RETURN".equals(pending.getJSONObject(i).getString("type"))) {
                        pending.remove(i);
                    }
                }
                if (pending.isEmpty() && "PENDING".equals(player.getString("state"))) {
                    player.put("state", "WAIT_MOVE");
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/readEndingChange"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject readEndingChange(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject body,
                                       HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            if (player != null) {
                player.put("chgEnding", false);
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/confirmZoneReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmZoneReward(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject body,
                                        HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null) {
                for (int i = pending.size() - 1; i >= 0; i--) {
                    String pt = pending.getJSONObject(i).getString("type");
                    if ("ZONE_REWARD".equals(pt) || "CONFIRM_ZONE_REWARD".equals(pt)) {
                        pending.remove(i);
                    }
                }
                if (pending.isEmpty() && "PENDING".equals(player.getString("state"))) {
                    player.put("state", "WAIT_MOVE");
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/finishGame"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject finishGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject rl = userData.getJSONObject("rlv2");
            JSONObject cur = rl.getJSONObject("current");
            String st = cur == null || cur.getJSONObject("player") == null ? "NONE"
                    : cur.getJSONObject("player").getString("state");
            if (st != null && !"NONE".equals(st)) {
                return endGame(secret, "finishGame");
            }
            rl.put("current", Rlv2Helper.emptyCurrent());
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.clear(account.getUid());
            return delta(rl.getJSONObject("current"));
        }
    }

    @PostMapping(value = {"/specialZone/leave"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject specialZoneLeave(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject body,
                                       HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONObject cursor = player.getJSONObject("cursor");
            // 岁兽残识：/specialZone/leave = 提前离开（烛火清空，按 spring/ap=0 返回）
            if (isCurrentSkyZone(cur)) {
                boolean returnedSz = completeSkyNode(userData, cur, "leave", null);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                JSONObject szRes = delta(cur);
                if (returnedSz) {
                    szRes.put("pushMessage", skyLeavePushMessage());
                }
                return szRes;
            }
            JSONObject rec = cur.getJSONObject("record");
            if (rec != null && rec.containsKey("spPrevZone")) {
                int retZ = rec.getIntValue("spPrevZone");
                if (retZ < 1000) {
                    retZ = 1000;
                }
                cursor.put("zone", retZ);
                JSONObject prevPos = rec.getJSONObject("spPrevPos");
                if (prevPos != null) {
                    cursor.put("position", JSONObject.parseObject(prevPos.toJSONString()));
                }
                rec.remove("spPrevZone");
                rec.remove("spPrevPos");
            }
            player.put("pending", new JSONArray());
            player.put("state", "WAIT_MOVE");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    private static void grantRewardArray(JSONObject userData, JSONObject cur, JSONArray rewards, JSONArray out) {
        if (rewards == null) {
            return;
        }
        for (int i = 0; i < rewards.size(); i++) {
            JSONObject it = rewards.getJSONObject(i);
            if (it == null) {
                continue;
            }
            String itemId = it.getString("id");
            int count = it.getIntValue("count");
            if (count <= 0) {
                count = 1;
            }
            if (itemId == null || itemId.isEmpty()) {
                continue;
            }
            applyShopItem(userData, cur, itemId, count);
            JSONObject one = new JSONObject(true);
            one.put("id", itemId);
            one.put("count", count);
            out.add(one);
        }
    }

    // ───────────────────────────── battlePass ────────────────────────────

    @PostMapping(value = {"/battlePass/getReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battlePassGetReward(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        return battlePassReward(secret, body, false);
    }

    @PostMapping(value = {"/battlePass/buyReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject battlePassBuyReward(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        return battlePassReward(secret, body, true);
    }

    private JSONObject battlePassReward(String secret, JSONObject body, boolean buy) {
        String theme = body == null ? "rogue_1" : body.getString("theme");
        String clientIp = "";
        ArknightsApplication.LOGGER.info("[rlv2] /battlePass/" + (buy ? "buyReward" : "getReward") + " theme=" + theme);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        if (theme == null || theme.isEmpty()) {
            theme = "rogue_1";
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
            if (themeOuter == null) {
                return bad("未知主题: " + theme, 1);
            }
            JSONObject bp = themeOuter.getJSONObject("bp");
            if (bp == null) {
                bp = new JSONObject(true);
                bp.put("point", 0);
                bp.put("reward", new JSONObject(true));
                themeOuter.put("bp", bp);
            }
            JSONObject claimed = bp.getJSONObject("reward");
            if (claimed == null) {
                claimed = new JSONObject(true);
                bp.put("reward", claimed);
            }
            JSONObject status = userData.getJSONObject("status");
            java.util.Map<String, String> beforeSnapshot = snapshotRewardNodes(userData);
            String missionBeforeBp = userData.getJSONObject("mission") == null ? null
                    : userData.getJSONObject("mission").toJSONString();

            JSONArray ids = new JSONArray();
            int cost = 0;
            if (buy) {
                String one = body == null ? null : body.getString("reward");
                if (one == null) {
                    return bad("缺少 reward", 1);
                }
                ids.add(one);
                cost = body.getIntValue("cost");
                if (cost <= 0) {
                    cost = 1;
                }
                JSONArray ms = themeDetails(theme).getJSONArray("milestone");
                if (ms == null || ms.size() == 0) {
                    return bad("Invalid Level", 1);
                }

                int NP = bp.getIntValue("point");
                int now = 0;
                while (now < ms.size() && ms.getJSONObject(now).getIntValue("tokenNum") <= NP) {
                    now++;
                }

                if (now >= ms.size()) {
                    return bad("Invalid Level", 1);
                }

                int nowPoint = now == 0 ? 0 : ms.getJSONObject(now - 1).getIntValue("tokenNum");

                int targetIdx = now + cost - 1;
                if (targetIdx >= ms.size()) {
                    return bad("Invalid Level", 1);
                }
                int targetPoint = ms.getJSONObject(targetIdx).getIntValue("tokenNum");

                int MaxPoint = ms.getJSONObject(ms.size() - 1).getIntValue("tokenNum");
                int newPoint = NP + (targetPoint - nowPoint);

                if (MaxPoint <= newPoint && newPoint < MaxPoint + 400) {
                    newPoint = MaxPoint;
                }

                if (newPoint >= MaxPoint + 400){
                    return bad("Invalid Level", 1);
                }

                int diamond = status == null ? 0 : status.getIntValue("androidDiamond");
                if (diamond < cost) {
                    return bad("石不足（需要 " + cost + "，剩余 " + diamond + "）", 1);
                }
                if (status != null) {
                    status.put("androidDiamond", diamond - cost);
                    status.put("iosDiamond", diamond - cost);
                }
                bp.put("point", newPoint);
            } else {
                JSONArray req = body == null ? null : body.getJSONArray("rewards");
                if (req == null || req.isEmpty()) {
                    return bad("缺少 rewards", 1);
                }
                ids.addAll(req);
            }

            int point = bp.getIntValue("point");
            JSONArray items = new JSONArray();
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.getString(i);
                JSONObject def = milestoneDef(theme, id);
                if (def == null) {
                    ArknightsApplication.LOGGER.warn("[rlv2] 没有这个 bp 奖励定义: {}", id);
                    continue;
                }
                if (claimed.containsKey(id)) {
                    continue;
                }
                int need = def.getIntValue("tokenNum");
                if (point < need) {
                    ArknightsApplication.LOGGER.warn("[rlv2] bp 分数不足领取 {}（需要 {}，当前 {}）", id, need, point);
                    continue;
                }
                // 2026-12-20 真机（官服 007-01 /rlv2/battlePass/getReward rogue_6 bp_level_1）：
                // 特勤干员（机械师 char_4230_mcnist）以 CHAR 奖励发放，需要建 troop.chars[instId=79] + spOperator +
                // SPECIAL_OPERATOR/WEEKLY 任务 + pinnedSpecialOperator；不能走普通 char_table grantChar（表里没有特勤干员）。
                if ("CHAR".equalsIgnoreCase(def.getString("itemType"))
                        && SpecialOperatorHelper.isSpecial(def.getString("itemID"))) {
                    JSONObject echo = SpecialOperatorHelper.grantSpecialOperator(userData, def.getString("itemID"), items);
                    claimed.put(id, 1);
                    ArknightsApplication.LOGGER.info("[rlv2] bp 特勤干员发放 {} → {} team={} uid={}",
                            id, echo == null ? "null" : echo.toJSONString(), theme, uid);
                    continue;
                }
                grantBpItem(userData, uid, i, items, def);
                claimed.put(id, 1);
            }

            // bp 变了就同步 buff（pointOwned = floor(point / ratio)，并被 outerBuffTokenSum 截断）
            if (buy) {
                JSONObject buff = themeOuter.getJSONObject("buff");
                if (buff == null) {
                    buff = new JSONObject(true);
                    buff.put("pointOwned", 0);
                    buff.put("pointCost", 0);
                    buff.put("unlocked", new JSONObject(true));
                    buff.put("score", 0);
                    themeOuter.put("buff", buff);
                }
                int ratio = 10;
                JSONObject constant = ArknightsApplication.roguelikeTopicTable == null ? null
                        : ArknightsApplication.roguelikeTopicTable.getJSONObject("constant");
                if (constant != null && constant.getIntValue("outerBuffTokenRatio") > 0) {
                    ratio = constant.getIntValue("outerBuffTokenRatio");
                }
                int owned = point / ratio;
                int cap = buffTokenSum(theme);
                if (cap > 0 && owned > cap) {
                    owned = cap;
                }
                buff.put("pointOwned", owned);
                buff.put("score", point);
            }

            JSONObject outerOut = new JSONObject(true);
            JSONObject themeOut = new JSONObject(true);
            themeOut.put("bp", bp);
            JSONObject buffOut = themeOuter.getJSONObject("buff");
            if (buy && buffOut != null) {
                themeOut.put("buff", buffOut);
            }
            outerOut.put(theme, themeOut);
            JSONObject rl = new JSONObject(true);
            rl.put("outer", outerOut);
            JSONObject modified = new JSONObject(true);
            modified.put("rlv2", rl);
            mergeRewardSnapshotDiff(modified, userData, beforeSnapshot);
            // 特勤干员发放会改 mission（SPECIAL_OPERATOR / SPECIAL_OPERATOR_WEEKLY / pinned / missionGroups）；
            // mission 不在 REWARD_SNAPSHOT_NODES 里，这里按整节点补进 delta（与 confirmMission 一致，客户端可整体覆盖）。
            if (missionBeforeBp != null) {
                JSONObject missionNow = userData.getJSONObject("mission");
                if (missionNow != null && !missionBeforeBp.equals(missionNow.toJSONString())) {
                    modified.put("mission", missionNow);
                }
            }
            JSONArray pushMsg = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, (JSONArray) null);
            userDao.setUserData(uid, userData);

            JSONObject pd = new JSONObject(true);
            pd.put("modified", modified);
            pd.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("items", items);
            result.put("playerDataDelta", pd);
            if (pushMsg != null && !pushMsg.isEmpty()) {
                result.put("pushMessage", pushMsg);
            }
            return result;
        }
    }

    private static JSONObject milestoneDef(String theme, String id) {
        JSONObject details = themeDetails(theme);
        JSONArray list = details == null ? null : details.getJSONArray("milestones");
        if (list == null) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject one = list.getJSONObject(i);
            if (id.equals(one.getString("id"))) {
                return one;
            }
        }
        return null;
    }

    private static final String[] REWARD_SNAPSHOT_NODES = {
            "status", "inventory", "consumable", "troop", "skin", "building", "dexNav",
            "homeTheme", "background", "avatar", "emoticon", "nameCardStyle", "collection",
            "autochessPerm", "gallery"
    };

    private static java.util.Map<String, String> snapshotRewardNodes(JSONObject userData) {
        java.util.Map<String, String> snap = new java.util.HashMap<>();
        if (userData == null) {
            return snap;
        }
        for (String node : REWARD_SNAPSHOT_NODES) {
            JSONObject obj = userData.getJSONObject(node);
            if (obj != null) {
                snap.put(node, obj.toJSONString());
            }
        }
        return snap;
    }

    private static JSONObject sanitizeBuildingForDelta(JSONObject building) {
        if (building == null) {
            return null;
        }
        JSONObject copy = new JSONObject(true);
        for (String k : building.keySet()) {
            if (k != null && !k.startsWith("_")) {
                copy.put(k, building.get(k));
            }
        }
        return copy;
    }

    private static void mergeRewardSnapshotDiff(JSONObject modified, JSONObject userData,
                                                java.util.Map<String, String> before) {
        if (modified == null || userData == null) {
            return;
        }
        for (String node : REWARD_SNAPSHOT_NODES) {
            JSONObject now = userData.getJSONObject(node);
            if (now == null) {
                continue;
            }
            String oldJson = before.get(node);
            if (oldJson == null) {
                modified.put(node, "building".equals(node) ? sanitizeBuildingForDelta(now) : now);
                continue;
            }
            if ("status".equals(node) || "inventory".equals(node) || "consumable".equals(node)) {
                JSONObject diff = com.hypergryph.arknights.core.monthlycard.MonthlyCard.diff(oldJson, now);
                if (!diff.isEmpty()) {
                    JSONObject dst = modified.getJSONObject(node);
                    if (dst == null) {
                        modified.put(node, diff);
                    } else {
                        dst.putAll(diff);
                    }
                }
            } else if (!now.equals(JSONObject.parseObject(oldJson))) {
                modified.put(node, "building".equals(node) ? sanitizeBuildingForDelta(now) : now);
            }
        }
    }

    private static void grantRewardItemViaProcessArray(JSONObject userData, long uid, int index,
                                                       String type, String itemId, int count, JSONArray echo) {
        if (itemId == null || itemId.isEmpty() || count <= 0) {
            return;
        }
        JSONObject it = new JSONObject(true);
        it.put("type", type);
        it.put("id", itemId);
        it.put("count", count);
        int kind = ArknightsApplication.checkCheckInItemType(type);
        if (kind < 0) {
            ArknightsApplication.LOGGER.warn("[rlv2] 奖励类型 {} 未在 checkCheckInItemType 注册（id={} count={}）",
                    type, itemId, count);
        }
        if (kind == 7) {
            com.hypergryph.arknights.core.work.processArray.handleUserDataChange(it, userData, uid, index, echo);
        } else {
            com.hypergryph.arknights.core.work.processArray.handleUserDataChange(it, userData, uid, index, null);
            if (echo != null) {
                echo.add(JSONObject.parseObject(it.toJSONString()));
            }
        }
    }

    private static void grantBpItem(JSONObject userData, long uid, int index, JSONArray items, JSONObject def) {
        String type = def.getString("itemType");
        String itemId = def.getString("itemID");
        int count = def.getIntValue("itemCount");
        grantRewardItemViaProcessArray(userData, uid, index, type, itemId, count, items);
    }

    // ───────────────────────────── unlockBuff ────────────────────────────

    @PostMapping(value = {"/normal/unlockBuff"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockBuff(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        String theme = body == null ? "rogue_1" : body.getString("theme");
        String buff = body == null ? null : body.getString("buff");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /rlv2/normal/unlockBuff theme=" + theme + " buff=" + buff);

        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        if (theme == null || theme.isEmpty()) {
            theme = "rogue_1";
        }
        if (buff == null || buff.isEmpty()) {
            return bad("缺少 buff", 1);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
            if (themeOuter == null) {
                return bad("未知主题: " + theme, 1);
            }
            JSONObject buffNode = themeOuter.getJSONObject("buff");
            if (buffNode == null) {
                buffNode = new JSONObject(true);
                buffNode.put("pointOwned", 0);
                buffNode.put("pointCost", 0);
                buffNode.put("unlocked", new JSONObject(true));
                buffNode.put("score", 0);
                themeOuter.put("buff", buffNode);
            }
            JSONObject unlocked = buffNode.getJSONObject("unlocked");
            if (unlocked == null) {
                unlocked = new JSONObject(true);
                buffNode.put("unlocked", unlocked);
            }
            int owned = buffNode.getIntValue("pointOwned");
            int cost = buffNode.getIntValue("pointCost");
            int price = buffPrice(theme, buff, owned - cost);
            boolean autoNode = Rlv2Helper.isDifficultyNode(developmentDef(theme, buff));
            if (!autoNode && !unlocked.containsKey(buff)) {
                if (owned - cost < price) {
                    return bad("天赋点不足（需要 " + price + "，剩余 " + (owned - cost) + "）", 1);
                }
                unlocked.put(buff, 1);
                buffNode.put("pointCost", cost + price);
            }
            Rlv2Helper.lightDifficultyNodes(theme, unlocked);
            if (autoNode && !unlocked.containsKey(buff)) {
                return bad("前置节点未点亮", 1);
            }
            JSONObject modified = new JSONObject(true);
            JSONObject rl = new JSONObject(true);
            JSONObject outerOut = new JSONObject(true);
            JSONObject themeOut = new JSONObject(true);
            themeOut.put("buff", buffNode);
            outerOut.put(theme, themeOut);
            rl.put("outer", outerOut);
            modified.put("rlv2", rl);
            JSONArray pushMsg = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, (JSONArray) null);
            userDao.setUserData(uid, userData);

            JSONObject pd = new JSONObject(true);
            pd.put("modified", modified);
            pd.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", pd);
            if (pushMsg != null && !pushMsg.isEmpty()) {
                result.put("pushMessage", pushMsg);
            }
            return result;
        }
    }

    private static JSONObject refreshNodesDeleted(JSONObject cur, int mode) {
        JSONObject deleted = new JSONObject(true);
        JSONObject zonesOut = new JSONObject(true);
        JSONObject map = cur.getJSONObject("map");
        JSONObject zones = map == null ? null : map.getJSONObject("zones");
        if (zones == null) {
            return deleted;
        }
        JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
        String curZone = String.valueOf(cursor.getIntValue("zone"));
        for (String zk : zones.keySet()) {
            if (mode == 0 && !zk.equals(curZone)) {
                continue;
            }
            JSONObject nodes = zones.getJSONObject(zk).getJSONObject("nodes");
            if (nodes == null) {
                continue;
            }
            JSONObject nodesOut = new JSONObject(true);
            for (String nk : nodes.keySet()) {
                JSONObject node = nodes.getJSONObject(nk);
                if (node == null || !node.containsKey("refresh")) {
                    continue;
                }
                node.remove("refresh");
                JSONArray fields = new JSONArray();
                fields.add("refresh");
                nodesOut.put(nk, fields);
            }
            if (!nodesOut.isEmpty()) {
                JSONObject zoneOut = new JSONObject(true);
                zoneOut.put("nodes", nodesOut);
                zonesOut.put(zk, zoneOut);
            }
        }
        if (!zonesOut.isEmpty()) {
            JSONObject mapOut = new JSONObject(true);
            mapOut.put("zones", zonesOut);
            JSONObject curOut = new JSONObject(true);
            curOut.put("map", mapOut);
            deleted.put("rlv2", curOut);
        }
        return deleted;
    }

    private static int buffPrice(String theme, String buffId, int remain) {
        JSONObject dev = developmentDef(theme, buffId);
        if (dev != null && dev.getIntValue("tokenCost") > 0) {
            return dev.getIntValue("tokenCost");
        }
        return 10;
    }

    private static JSONObject developmentDef(String theme, String buffId) {
        JSONObject table = ArknightsApplication.roguelikeTopicTable;
        JSONObject customize = table == null ? null : table.getJSONObject("customizeData");
        JSONObject themeData = customize == null ? null : customize.getJSONObject(theme);
        if (themeData == null) {
            return null;
        }
        // rogue_1 的局外树在 customizeData.<theme>.developments；
        // rogue_3~6 在 customizeData.<theme>.commonDevelopment.developments（之前只查了前者，价格全退化成 10）
        JSONObject devs = themeData.getJSONObject("developments");
        if (devs != null && devs.getJSONObject(buffId) != null) {
            return devs.getJSONObject(buffId);
        }
        JSONObject common = themeData.getJSONObject("commonDevelopment");
        JSONObject commonDevs = common == null ? null : common.getJSONObject("developments");
        return commonDevs == null ? null : commonDevs.getJSONObject(buffId);
    }

    @PostMapping(value = {"/useInspiration"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useInspiration(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject body,
                                     HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = themeOf(cur);

            // 萨米（rogue_4）：useInspiration 的真实语义是「用一枚构想换成灵感」
            // 抓包中的数据形态：module.fragment.fragments = {"f_1":{"index","id","used":false,"weight","value","ei":-1}}
            //   module.fragment.currInspiration = null  ← 灵感槽
            // 参考实现（_refs/openbachelors-roguelike）也是 {"fragmentIndex":"f_N"} → 消耗并回报
            String fragIndex = body == null ? null : body.getString("fragmentIndex");
            JSONObject module = cur.getJSONObject("module");
            JSONObject fragment = module == null ? null : module.getJSONObject("fragment");
            if (fragIndex != null && fragment != null) {
                JSONObject frags = fragment.getJSONObject("fragments");
                JSONObject one = frags == null ? null : frags.getJSONObject(fragIndex);
                if (one == null) {
                    return bad("找不到该构想", 1);
                }
                if (one.getBooleanValue("used")) {
                    return bad("该构想已使用", 1);
                }
                // 表：modules.rogue_4.fragment.fragmentTypeData
                //   IDEA=构想(W_1) / WISH=遗愿(D_xx) / INSPIRATION=灵感(F_xx)
                // 灵感 = 「可以在探索中直接使用以获取临时的战斗增益，同时仅生效一个，仅可通过战斗被消耗」
                // 状态字段 module.fragment.currInspiration（官服样本全是 null，结构按 fragment 对象镜像，推断）
                String fragId = one.getString("id");
                boolean isInspiration = fragId != null && fragId.contains("_fragment_F_");
                if (!isInspiration) {
                    return bad("该构想不是灵感，无法使用", 1);
                }
                one.put("used", true);
                // 官服：构想本体的 ei 保持不变（F_07 仍是 -1），只有 currInspiration.ei 有值
                // 官服实测（020_08 useInspiration {"fragmentIndex":"f_3"}）：
                //   currInspiration = {"instId":"f_3","id":"rogue_4_fragment_F_07","ei":2}
                //   字段名是 instId（不是 index）；构想本体的 ei 保持 -1 不变
                //   ei 的含义仍未确定（该样本 ei=2，同时指挥等级=2，暂按「灵感等级≈指挥等级」推断）
                JSONObject insp = new JSONObject(true);
                insp.put("instId", fragIndex);
                insp.put("id", fragId);
                JSONObject playerNow = cur.getJSONObject("player");
                int instEe = one.getIntValue("ei");
                if (instEe < 0) {
                    // 唯一官服样本：指挥等级 2 → ei 2（推断为灵感等级）
                    instEe = playerNow.getJSONObject("property").getIntValue("level");
                }
                insp.put("ei", instEe);
                fragment.put("currInspiration", insp);
                JSONObject player0 = cur.getJSONObject("player");
                player0.put("state", "WAIT_MOVE");
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                ArknightsApplication.LOGGER.info("[rlv2] 使用灵感（萨米）：构想 {} → currInspiration", fragIndex);
                JSONObject out0 = delta(cur);
                out0.put("result", 1);
                return out0;
            }

            JSONObject details = themeDetails(theme);
            JSONObject pool = details == null ? null : details.getJSONObject("squadBuffData");
            JSONObject buff = cur.getJSONObject("buff");
            if (buff == null) {
                buff = new JSONObject(true);
                buff.put("tmpHP", 0);
                buff.put("capsule", null);
                buff.put("squadBuff", new JSONArray());
                cur.put("buff", buff);
            }
            JSONArray owned = buff.getJSONArray("squadBuff");
            if (owned == null) {
                owned = new JSONArray();
                buff.put("squadBuff", owned);
            }
            java.util.Set<String> have = new java.util.HashSet<>();
            for (int i = 0; i < owned.size(); i++) {
                JSONObject one = owned.getJSONObject(i);
                if (one != null && one.getString("buffId") != null) {
                    have.add(one.getString("buffId"));
                }
            }
            String wanted = body == null ? null : body.getString("id");
            String pick = null;
            if (wanted != null && pool != null && pool.containsKey(wanted) && !have.contains(wanted)) {
                pick = wanted;
            } else if (pool != null) {
                java.util.List<String> candidates = new java.util.ArrayList<>();
                for (String k : pool.keySet()) {
                    if (!have.contains(k)) {
                        candidates.add(k);
                    }
                }
                if (!candidates.isEmpty()) {
                    pick = candidates.get(RANDOM.nextInt(candidates.size()));
                }
            }
            if (pick == null) {
                return bad("没有可获得的启示", 1);
            }
            JSONObject entry = new JSONObject(true);
            entry.put("buffId", pick);
            owned.add(entry);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            ArknightsApplication.LOGGER.info("[rlv2] 使用启示 → {}（当前 {} 个）", pick, owned.size());
            JSONObject result = delta(cur);
            result.put("result", 1);
            return result;
        }
    }

    // ───────────────────────── 月度任务（monthMission）─────────────────────────

    private static JSONObject ensureMonthMission(JSONObject userData, String theme) {
        JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
        if (themeOuter == null) {
            return null;
        }
        JSONObject mission = themeOuter.getJSONObject("mission");
        if (mission != null && mission.getJSONArray("list") != null && !mission.getJSONArray("list").isEmpty()) {
            return mission;
        }
        JSONObject details = themeDetails(theme);
        JSONArray defs = details == null ? null : details.getJSONArray("monthMission");
        if (defs == null || defs.isEmpty()) {
            return null;
        }
        // 按 A / B / C 三类各挑一个（官方同款：每类一个槽位）
        JSONArray list = new JSONArray();
        for (String type : new String[]{"A", "B", "C"}) {
            JSONObject picked = null;
            int totalWeight = 0;
            for (int i = 0; i < defs.size(); i++) {
                JSONObject d = defs.getJSONObject(i);
                if (type.equals(d.getString("taskClass"))) {
                    totalWeight += Math.max(1, d.getIntValue("innerClassWeight"));
                }
            }
            if (totalWeight <= 0) {
                continue;
            }
            int roll = RANDOM.nextInt(totalWeight);
            int acc = 0;
            for (int i = 0; i < defs.size(); i++) {
                JSONObject d = defs.getJSONObject(i);
                if (!type.equals(d.getString("taskClass"))) {
                    continue;
                }
                acc += Math.max(1, d.getIntValue("innerClassWeight"));
                if (roll < acc) {
                    picked = d;
                    break;
                }
            }
            if (picked == null) {
                continue;
            }
            JSONArray params = picked.getJSONArray("paramList");
            int target = 1;
            if (params != null && !params.isEmpty()) {
                try {
                    target = Integer.parseInt(params.getString(0));
                } catch (Exception ignored) {
                }
            }
            JSONObject one = new JSONObject(true);
            one.put("type", type);
            JSONObject m = new JSONObject(true);
            m.put("type", type);
            m.put("tmpl", picked.getString("template"));
            m.put("id", picked.getString("id"));
            m.put("state", 0);
            m.put("target", target);
            m.put("value", 0);
            one.put("mission", m);
            list.add(one);
        }
        mission = new JSONObject(true);
        mission.put("updateId", theme + "_update_1");
        mission.put("refresh", 0);
        mission.put("list", list);
        themeOuter.put("mission", mission);
        return mission;
    }

    /** 从月任务池里挑一个指定类型、且不与现有列表重复的任务定义 */
    private static JSONObject pickMonthMission(String theme, String type, JSONArray exclude) {
        JSONObject details = themeDetails(theme);
        JSONArray defs = details == null ? null : details.getJSONArray("monthMission");
        if (defs == null || defs.isEmpty()) {
            return null;
        }
        java.util.Set<String> used = new java.util.HashSet<>();
        if (exclude != null) {
            for (int i = 0; i < exclude.size(); i++) {
                JSONObject one = exclude.getJSONObject(i);
                JSONObject m = one == null ? null : one.getJSONObject("mission");
                if (m != null && m.getString("id") != null) {
                    used.add(m.getString("id"));
                }
            }
        }
        int totalWeight = 0;
        for (int i = 0; i < defs.size(); i++) {
            JSONObject d = defs.getJSONObject(i);
            if (type.equals(d.getString("taskClass")) && !used.contains(d.getString("id"))) {
                totalWeight += Math.max(1, d.getIntValue("innerClassWeight"));
            }
        }
        if (totalWeight <= 0) {
            return null;
        }
        int roll = RANDOM.nextInt(totalWeight);
        int acc = 0;
        JSONObject picked = null;
        for (int i = 0; i < defs.size(); i++) {
            JSONObject d = defs.getJSONObject(i);
            if (!type.equals(d.getString("taskClass")) || used.contains(d.getString("id"))) {
                continue;
            }
            acc += Math.max(1, d.getIntValue("innerClassWeight"));
            if (roll < acc) {
                picked = d;
                break;
            }
        }
        return picked;
    }

    /**
     * 月委托刷新。官服抓包（2026-11-06 12:5x，connection 007/014）：
     *   POST /rlv2/normal/refreshMission {"theme":"rogue_6","index":0}
     *   → playerDataDelta.modified.rlv2.outer.<theme>.mission = {updateId, refresh: 3→2, list:[4 个]}
     * 只改 outer.<theme>.mission，不动 current。
     */
    @PostMapping(value = {"/normal/refreshMission"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject refreshMonthMission(@RequestHeader(value = "secret", required = false) String secret,
            @RequestBody(required = false) JSONObject body,
            HttpServletRequest request, HttpServletResponse response) {
        String theme = body == null || body.getString("theme") == null ? "rogue_1" : body.getString("theme");
        int index = body == null ? 0 : body.getIntValue("index");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request)
                + "] /rlv2/normal/refreshMission theme=" + theme + " index=" + index);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject mission = ensureMonthMission(userData, theme);
            if (mission == null) {
                return bad("该主题没有月委托", 1);
            }
            int refreshLeft = mission.getIntValue("refresh");
            if (refreshLeft <= 0) {
                return bad("刷新次数不足", 1);
            }
            JSONArray list = mission.getJSONArray("list");
            if (list == null || list.isEmpty()) {
                return bad("月委托列表为空", 1);
            }
            if (index < 0 || index >= list.size()) {
                index = 0;
            }
            String type = list.getJSONObject(index).getString("type");
            JSONObject picked = pickMonthMission(theme, type, list);
            if (picked == null) {
                return bad("没有可刷新的委托", 1);
            }
            JSONArray params = picked.getJSONArray("paramList");
            int target = 1;
            if (params != null && !params.isEmpty()) {
                try {
                    target = Integer.parseInt(params.getString(0));
                } catch (Exception ignored) {
                }
            }
            JSONObject one = new JSONObject(true);
            one.put("type", type);
            JSONObject m = new JSONObject(true);
            m.put("type", type);
            m.put("tmpl", picked.getString("template"));
            m.put("id", picked.getString("id"));
            m.put("state", 0);
            m.put("target", target);
            m.put("value", 0);
            one.put("mission", m);
            list.set(index, one);
            mission.put("refresh", refreshLeft - 1);
            mission.put("list", list);
            JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
            if (themeOuter != null) {
                themeOuter.put("mission", mission);
            }
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[rlv2] 刷新月委托 {}[{}] → {}（剩余刷新 {}）", theme, index,
                    picked.getString("id"), refreshLeft - 1);

            JSONObject out = new JSONObject(true);
            JSONObject pdd = new JSONObject(true);
            JSONObject modified = new JSONObject(true);
            JSONObject rlv2Mod = new JSONObject(true);
            JSONObject outer = new JSONObject(true);
            JSONObject themeObj = new JSONObject(true);
            themeObj.put("mission", mission);
            outer.put(theme, themeObj);
            rlv2Mod.put("outer", outer);
            modified.put("rlv2", rlv2Mod);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject());
            out.put("playerDataDelta", pdd);
            return out;
        }
    }

    private static int missionDelta(JSONObject def, JSONObject record, int level) {
        if (def == null) {
            return 0;
        }
        String tmpl = def.getString("template");
        JSONArray params = def.getJSONArray("paramList");
        String p0 = params != null && params.size() > 0 ? params.getString(0) : null;
        String p1 = params != null && params.size() > 1 ? params.getString(1) : null;
        if (tmpl == null) {
            return 0;
        }
        switch (tmpl) {
            case "PassNode":
                return record.getIntValue("cntArrivedNode");
            case "PassNodeType":              // param0 = 节点类型名（INCIDENT/SHOP/...）
            case "PassNodeSkyType": {
                JSONObject byType = record.getJSONObject("cntNodeByType");
                if (byType == null || p1 == null) {
                    return 0;
                }
                return byType.getIntValue(p1);
            }
            case "KillEnemy":
                return record.getIntValue("cntKillEnemy");
            case "KillBoss": {
                int bossCnt = record.getIntValue("cntBattleBoss");
                if (p1 != null && !p1.isEmpty()) {
                    JSONObject byEnemy = record.getJSONObject("cntKillByEnemy");
                    if (byEnemy != null) {
                        int enemySum = 0;
                        for (String eid : p1.split(",")) {
                            enemySum += byEnemy.getIntValue(eid.trim());
                        }
                        if (enemySum > bossCnt) {
                            return enemySum;
                        }
                    }
                }
                return bossCnt;
            }
            case "GainCharacter":
                return record.getIntValue("cntRecruitChar");
            case "FreeGainCharacter":
                return record.getIntValue("cntRecruitFree");
            case "HelpfulGainCharacter":
                return record.getIntValue("cntRecruitAssist");
            case "GainCerternProfession": {   // param1 = 职业名，逗号分隔
                if (p1 == null) {
                    return 0;
                }
                JSONObject prof = record.getJSONObject("cntRecruitProfession");
                if (prof == null) {
                    return 0;
                }
                int sum = 0;
                for (String one : p1.split(",")) {
                    sum += prof.getIntValue(one.trim());
                }
                return sum;
            }
            case "AccelerateCharacter":
                return record.getIntValue("cntUpgradeChar");
            case "AccelerateLevel":
                return Math.max(0, level - 1);   // 升级次数 = 当前等级 - 1
            case "PassFloor":
                return record.getIntValue("cntZone");
            case "PerfectBattle":
                return record.getIntValue("cntPerfectBattle");
            case "PassBattleStage": {         // param1 = 关卡 id 列表（逗号分隔）
                JSONObject byStage = record.getJSONObject("cntBattleByStage");
                if (byStage == null) {
                    return 0;
                }
                if (p1 == null || p1.isEmpty()) {
                    int sum = 0;
                    for (String k : byStage.keySet()) {
                        sum += byStage.getIntValue(k);
                    }
                    return sum;
                }
                int sum = 0;
                for (String stage : p1.split(",")) {
                    sum += byStage.getIntValue(stage.trim());
                }
                return sum;
            }
            case "UseGold":
                return record.getIntValue("cntUseGold");
            case "SaveGold":
                return record.getIntValue("cntSaveGold");
            case "BuyItemInStore":
                return record.getIntValue("cntShopBuy");
            case "SoldItemInStore":
                if ("SCRAP".equals(p1)) {
                    int sc = record.getIntValue("cntShopSellScrap");
                    return sc > 0 ? sc : record.getIntValue("cntShopSell");
                }
                return record.getIntValue("cntShopSell");
            case "UsePopulation":
                return record.getIntValue("cntUsePopulation");
            case "ProtectBox":
                return record.getIntValue("cntProtectBox");
            case "GainItem":                  // param1 = RELIC / CAPSULE / ACTIVE_TOOL 等
                if ("RELIC".equals(p1)) {
                    return record.getIntValue("cntGainRelic");
                }
                if ("CAPSULE".equals(p1)) {
                    return record.getIntValue("cntGainCapsule");
                }
                if ("ACTIVE_TOOL".equals(p1)) {
                    return record.getIntValue("cntGainActiveTool");
                }
                return record.getIntValue("cntGainItem");
            case "PassEnding":
                return record.getIntValue("cntPassEnding");
            case "CntBattlePawn":
                return record.getIntValue("cntBattlePawn");
            case "UseItem":
                if ("DICE_POINT".equals(p1)) {
                    return record.getIntValue("cntUseDice");
                }
                if ("KEY_POINT".equals(p1)) {
                    return record.getIntValue("cntUseKey");
                }
                return record.getIntValue("cntUseItem");
            case "UseTotem":
                return record.getIntValue("cntUseTotem");
            case "CopperDraw":
                return record.getIntValue("cntCopperDraw");
            case "UseAlchemy":
                return record.getIntValue("cntUseAlchemy");
            case "MoveByScrap":
                return record.getIntValue("cntMoveByScrap");
            case "GrowSeed":
                return record.getIntValue("cntScrapIdentify");
            case "CerternItem": {
                if (p1 == null || p1.isEmpty()) {
                    return 0;
                }
                JSONObject byId = record.getJSONObject("cntGainById");
                return byId == null ? 0 : byId.getIntValue(p1.trim());
            }
            case "KillCerternEnemy": {
                if (p1 == null || p1.isEmpty()) {
                    return 0;
                }
                JSONObject byEnemy = record.getJSONObject("cntKillByEnemy");
                if (byEnemy == null) {
                    return 0;
                }
                int sum = 0;
                for (String eid : p1.split(",")) {
                    sum += byEnemy.getIntValue(eid.trim());
                }
                return sum;
            }
            case "LoseChaosBuff":
                return record.getIntValue("cntLoseChaosBuff");
            case "OpenRoad":
                return record.getIntValue("cntOpenRoad");
            case "TempUpgrade":
                return record.getIntValue("cntTempUpgrade");
            case "CandleCharacter":
                return record.getIntValue("cntCandleChar");
            case "CompleteNodeMission":
                return record.getIntValue("cntCompleteNodeMission");
            case "PassFloorDuringVariation":
                return record.getIntValue("cntPassFloorVariation");
            default:
                return 0;
        }
    }

    private static JSONObject settleMonthMission(JSONObject userData, String theme, JSONObject record, int level, int shopBuy) {
        JSONObject out = new JSONObject(true);
        JSONArray before = new JSONArray();
        JSONArray after = new JSONArray();
        int token = 0;
        JSONObject mission = ensureMonthMission(userData, theme);
        if (mission == null) {
            out.put("before", before);
            out.put("after", after);
            out.put("token", 0);
            return out;
        }
        JSONArray list = mission.getJSONArray("list");
        for (int i = 0; i < list.size(); i++) {
            JSONObject entry = list.getJSONObject(i);
            JSONObject m = entry.getJSONObject("mission");
            if (m == null) {
                continue;
            }
            before.add(JSONObject.parseObject(m.toJSONString()));
            JSONObject defObj = monthMissionDef(theme, m.getString("id"));
            int delta = missionDelta(defObj, record, level);
            int value = m.getIntValue("value") + delta;
            m.put("value", value);
            int target = m.getIntValue("target");
            if (target > 0 && value >= target && m.getIntValue("state") == 0) {
                m.put("state", 1);
                JSONObject def = monthMissionDef(theme, m.getString("id"));
                if (def != null) {
                    token += def.getIntValue("tokenRewardNum");
                }
            }
            after.add(JSONObject.parseObject(m.toJSONString()));
        }
        // 完成任务 → 发放 tokenRewardNum（进 bp.point，与官方「天赋点＝bp 进度」一致）
        if (token > 0) {
            JSONObject themeOuter2 = Rlv2Helper.outerTheme(userData, theme);
            if (themeOuter2 != null) {
                JSONObject bpObj = themeOuter2.getJSONObject("bp");
                if (bpObj == null) {
                    bpObj = new JSONObject(true);
                    bpObj.put("point", 0);
                    bpObj.put("reward", new JSONObject(true));
                    themeOuter2.put("bp", bpObj);
                }
                bpObj.put("point", bpObj.getIntValue("point") + token);
                ArknightsApplication.LOGGER.info("[rlv2] 月度任务完成，发放 {} 点", token);
            }
        }
        out.put("before", before);
        out.put("after", after);
        out.put("token", token);
        return out;
    }

    private static JSONObject monthMissionDef(String theme, String id) {
        JSONObject details = themeDetails(theme);
        JSONArray defs = details == null ? null : details.getJSONArray("monthMission");
        if (defs == null || id == null) {
            return null;
        }
        for (int i = 0; i < defs.size(); i++) {
            JSONObject d = defs.getJSONObject(i);
            if (id.equals(d.getString("id"))) {
                return d;
            }
        }
        return null;
    }

    // ─────────────────── 主题专属机制（照参考实现，含埋点）───────────────────

    @PostMapping(value = {"/useTotem"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useTotem(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject body,
                               HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONArray totems = body == null ? null : body.getJSONArray("totemIndex");
            JSONArray nodes = body == null ? null : body.getJSONArray("nodeIndex");
            int cnt = totems == null ? 0 : totems.size();
            JSONObject module = cur.getJSONObject("module");
            if (module == null) {
                module = new JSONObject(true);
                cur.put("module", module);
            }
            JSONObject chaos = module.getJSONObject("chaos");
            if (chaos == null) {
                chaos = new JSONObject(true);
                chaos.put("level", 0);
                chaos.put("value", 0);
                chaos.put("curMaxValue", 8);
                chaos.put("chaosList", new JSONArray());
                module.put("chaos", chaos);
            }
            // 官服 168-02 实证：请求 totemIndex=["t_1","t_2"] 时 t_1 已 used，仅 t_2 生效 → deltaChaos.dValue=3；
            // 只有本次新使用的图腾才计入增益/计数，并把 totemPiece.used=true、ts 写入。
            JSONObject totemMod = module.getJSONObject("totem");
            JSONArray pieces = totemMod == null ? null : totemMod.getJSONArray("totemPiece");
            int newCnt = 0;
            if (totems != null) {
                long nowTs = ArknightsApplication.getTimestamp();
                for (int ti = 0; ti < totems.size(); ti++) {
                    String tidx = totems.getString(ti);
                    JSONObject piece = null;
                    if (pieces != null) {
                        for (int pi = 0; pi < pieces.size(); pi++) {
                            JSONObject p = pieces.getJSONObject(pi);
                            if (p != null && tidx != null && tidx.equals(p.getString("index"))) {
                                piece = p;
                                break;
                            }
                        }
                    }
                    if (piece != null) {
                        if (piece.getBooleanValue("used")) {
                            continue; // 已使用过的图腾不重复生效
                        }
                        piece.put("used", true);
                        piece.put("ts", nowTs);
                        newCnt++;
                    } else {
                        newCnt++;
                    }
                }
            }
            int dValue = 3 * newCnt;
            int value = chaos.getIntValue("value") + dValue;
            int level = chaos.getIntValue("level");
            int curMax = chaos.getIntValue("curMaxValue");
            if (curMax <= 0) {
                curMax = 8;
            }
            JSONArray chaosList = chaos.getJSONArray("chaosList");
            if (chaosList == null) {
                chaosList = new JSONArray();
            }
            int preLevel = level;
            while (value >= curMax) {
                value -= curMax;
                level++;
                chaosList.add("rogue_3_chaos_" + (6 + level));
            }
            chaos.put("level", level);
            chaos.put("value", value);
            chaos.put("curMaxValue", curMax);
            chaos.put("chaosList", chaosList);
            JSONObject deltaChaos = new JSONObject(true);
            deltaChaos.put("preLevel", preLevel);
            deltaChaos.put("afterLevel", level);
            deltaChaos.put("dValue", dValue);
            JSONArray dChaos = new JSONArray();
            if (level > preLevel) {
                dChaos.add("rogue_3_chaos_" + (6 + level));
            }
            deltaChaos.put("dChaos", dChaos);
            chaos.put("deltaChaos", deltaChaos);

            recInc(cur, "cntUseTotem", newCnt);
            if (newCnt >= 2) {
                recInc(cur, "cntTotemResonance", 1);
            }
            cur.getJSONObject("player").put("state", "WAIT_MOVE");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("nodeIndex", nodes == null ? new JSONArray() : nodes);
            return result;
        }
    }

    @PostMapping(value = {"/alchemy"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject alchemy(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject body,
                              HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            if (body != null && body.getBooleanValue("leave")) {
                player.put("pending", new JSONArray());
                player.put("state", "WAIT_MOVE");
                // r1–r5 线状图：r4 第2层出口即 ALCHEMY 节点（官服 GF 1722：alchemy leave=1 后 zone 1001→1002）
                String thA = cur.getJSONObject("game").getString("theme");
                if (isLinearTheme(thA) && isLinearAtExit(cur)) {
                    advanceLinearExit(userData, cur, thA, "alchemy");
                    JSONArray pa = player.getJSONArray("pending");
                    player.put("state", (pa == null || pa.isEmpty()) ? "WAIT_MOVE" : "PENDING");
                }
                JSONObject deletedOut = refreshNodesDeleted(cur, 1);
                userDao.setUserData(uid, userData);
                com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                JSONObject leaveOut = delta(cur);
                if (deletedOut.containsKey("rlv2")) {
                    JSONObject curDel = new JSONObject(true);
                    curDel.put("current", deletedOut.getJSONObject("rlv2"));
                    JSONObject rlDel = new JSONObject(true);
                    rlDel.put("rlv2", curDel);
                    leaveOut.getJSONObject("playerDataDelta").put("deleted", rlDel);
                }
                return leaveOut;
            }
            String theme = cur.getJSONObject("game").getString("theme");
            JSONArray fragIndex = body == null ? null : body.getJSONArray("fragmentIndex");
            JSONObject module = cur.getJSONObject("module");
            JSONObject fragment = module == null ? null : module.getJSONObject("fragment");
            JSONObject fragments = fragment == null ? null : fragment.getJSONObject("fragments");
            int totalValue = 0;
            if (fragIndex != null && fragments != null) {
                for (int i = 0; i < fragIndex.size(); i++) {
                    String fid = fragIndex.getString(i);
                    JSONObject f = fragments.getJSONObject(fid);
                    if (f != null) {
                        totalValue += f.getIntValue("value");
                        // 官服实测（013_01）：炼金消耗的构想被标 used=true，条目保留，ei 不变
                        f.put("used", true);
                    }
                }
            }
            // 抽收藏品：价值 >= 8 → 终末池（_relic_final_），否则普通池
            JSONObject details = themeDetails(theme);
            JSONObject relics = details == null ? null : details.getJSONObject("relics");
            java.util.List<String> normalPool = new java.util.ArrayList<>();
            java.util.List<String> ssrPool = new java.util.ArrayList<>();
            String relicPfxFinal = theme + "_relic_final_";
            String relicPfxNormal = theme + "_relic_";
            if (relics != null) {
                for (String rid : relics.keySet()) {
                    if (rid.startsWith(relicPfxFinal)) {
                        ssrPool.add(rid);
                    } else if (rid.startsWith(relicPfxNormal)) {
                        normalPool.add(rid);
                    }
                }
            }
            boolean isSsr = totalValue >= 8 && !ssrPool.isEmpty();
            String reward = null;
            if (isSsr) {
                reward = ssrPool.get(RANDOM.nextInt(ssrPool.size()));
            } else if (!normalPool.isEmpty()) {
                reward = normalPool.get(RANDOM.nextInt(normalPool.size()));
            }
            JSONArray items = new JSONArray();
            // 官服实测（013_01）：ALCHEMY_REWARD.items 是 2 件，客户端 alchemyReward{index} 二选一
            java.util.LinkedHashSet<String> picked = new java.util.LinkedHashSet<>();
            if (reward != null) {
                picked.add(reward);
            }
            java.util.List<String> pool2 = isSsr ? ssrPool : normalPool;
            if (pool2 != null && !pool2.isEmpty()) {
                java.util.List<String> shuffled = new java.util.ArrayList<>(pool2);
                java.util.Collections.shuffle(shuffled, RANDOM);
                for (String rid : shuffled) {
                    if (picked.size() >= 2) {
                        break;
                    }
                    picked.add(rid);
                }
            }
            for (String rid : picked) {
                JSONObject one = new JSONObject(true);
                one.put("id", rid);
                one.put("count", 1);
                items.add(one);
            }
            JSONObject alchemyReward = new JSONObject(true);
            alchemyReward.put("items", items);
            alchemyReward.put("isSSR", isSsr);
            alchemyReward.put("isFail", items.isEmpty());
            JSONObject content = new JSONObject(true);
            content.put("alchemyReward", alchemyReward);
            JSONObject pend = new JSONObject(true);
            pend.put("index", "e_25");
            pend.put("type", "ALCHEMY_REWARD");
            pend.put("content", content);
            // 官服实测：奖励之后还挂一条 ALCHEMY（可以继续炼金）
            JSONObject alchemyPend = new JSONObject(true);
            alchemyPend.put("index", "e_24");
            alchemyPend.put("type", "ALCHEMY");
            JSONObject alchemyContent = new JSONObject(true);
            JSONObject alchemyState = new JSONObject(true);
            alchemyState.put("isEnd", 0);
            alchemyState.put("canAlchemy", true);
            alchemyContent.put("alchemy", alchemyState);
            alchemyPend.put("content", alchemyContent);
            JSONArray pendingArr = new JSONArray();
            pendingArr.add(pend);
            pendingArr.add(alchemyPend);
            player.put("pending", pendingArr);
            player.put("state", "PENDING");
            recInc(cur, "cntUseAlchemy", 1);
            JSONObject alchemyDeleted = refreshNodesDeleted(cur, 0);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject alchemyOut = delta(cur);
            if (alchemyDeleted.containsKey("rlv2")) {
                JSONObject curDel = new JSONObject(true);
                curDel.put("current", alchemyDeleted.getJSONObject("rlv2"));
                JSONObject rlDel = new JSONObject(true);
                rlDel.put("rlv2", curDel);
                alchemyOut.getJSONObject("playerDataDelta").put("deleted", rlDel);
            }
            return alchemyOut;
        }
    }

    @PostMapping(value = {"/alchemyReward"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject alchemyReward(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject body,
                                    HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONArray granted = new JSONArray();
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            // 官服实测（013_02）：alchemyReward{index} 是从 items 里二选一，只发选中的那件
            int pick = body == null ? 0 : body.getIntValue("index");
            if (pending != null && !pending.isEmpty()) {
                JSONObject head = pending.getJSONObject(0);
                JSONObject content = head.getJSONObject("content");
                JSONObject reward = content == null ? null : content.getJSONObject("alchemyReward");
                JSONArray items = reward == null ? null : reward.getJSONArray("items");
                if (items != null && pick >= 0 && pick < items.size()) {
                    JSONArray one = new JSONArray();
                    one.add(items.getJSONObject(pick));
                    grantRewardArray(userData, cur, one, granted);
                } else {
                    grantRewardArray(userData, cur, items, granted);
                }
                // 只弹掉 ALCHEMY_REWARD，ALCHEMY（继续炼金）要留在队首
                pending.remove(0);
            }
            if (pending == null || pending.isEmpty()) {
                player.put("state", "WAIT_MOVE");
            } else {
                player.put("state", "PENDING");
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("items", granted);
            return result;
        }
    }

    @PostMapping(value = {"/diceChoice"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject diceChoice(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            JSONArray granted = new JSONArray();
            String choice = body == null ? null : body.getString("choice");
            if (pending != null && !pending.isEmpty()) {
                JSONObject head = pending.getJSONObject(0);
                if ("DICE".equals(head.getString("type"))) {
                    JSONObject dice = head.getJSONObject("content").getJSONObject("dice");
                    if ("REROLL".equals(choice) && dice != null && dice.getIntValue("rerollCount") > 0) {
                        dice.put("rerollCount", dice.getIntValue("rerollCount") - 1);
                        recInc(cur, "cntUseDice", 1);
                        recInc(cur, "cntUseItem", 1);
                        userDao.setUserData(uid, userData);
                        com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
                        return delta(cur);
                    }
                    JSONObject result = dice == null ? null : dice.getJSONObject("result");
                    if (result != null) {
                        grantRewardArray(userData, cur, result.getJSONArray("reward"), granted);
                    }
                    pending.remove(0);
                    if (pending.isEmpty()) {
                        player.put("state", "WAIT_MOVE");
                    }
                    recInc(cur, "cntUseDice", 1);
                    recInc(cur, "cntUseItem", 1);
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("items", granted);
            return result;
        }
    }

    // ─────────────────── 主题专属：废品载具 / 铜钱（照参考实现 + B服抓包结构）───────────────────

    private static JSONObject copperBag(JSONObject cur) {
        JSONObject inv = cur.getJSONObject("inventory");
        if (inv != null && inv.getJSONObject("copper") != null) {
            JSONObject bag = inv.getJSONObject("copper").getJSONObject("bag");
            if (bag != null) {
                return bag;
            }
        }
        JSONObject module = cur.getJSONObject("module");
        if (module != null && module.getJSONObject("copper") != null) {
            return module.getJSONObject("copper").getJSONObject("bag");
        }
        return null;
    }

    @PostMapping(value = {"/scrap/changeVehicle"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject scrapChangeVehicle(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String instId = body == null ? null : body.getString("scrapInstId");
            // 官方抓包：{"scrapInstId":"s_4","toWalk":0} 上车 / {"scrapInstId":"","toWalk":1} 下车步行
            boolean toWalk = false;
            if (body != null) {
                Object tv = body.get("toWalk");
                if (tv instanceof Number) {
                    toWalk = ((Number) tv).intValue() != 0;
                } else {
                    toWalk = body.getBooleanValue("toWalk");
                }
            }
            JSONObject module = cur.getJSONObject("module");
            JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
            if (scrap != null && instId != null) {
                JSONObject vehicle = scrap.getJSONObject("activeVehicle");
                if (vehicle == null) {
                    vehicle = new JSONObject(true);
                    scrap.put("activeVehicle", vehicle);
                }
                if (toWalk) {
                    vehicle.remove("instId");
                    vehicle.put("isWalk", true);
                } else {
                    vehicle.put("isWalk", false);
                    if (instId != null && !instId.isEmpty()) {
                        vehicle.put("instId", instId);
                    }
                }
                JSONObject inv = scrap.getJSONObject("inventory");
                JSONObject item = inv == null ? null : inv.getJSONObject(instId);
                if (item != null) {
                    // 载具全免费时换乘也不计次数（否则客户端会当成一次性道具消耗掉）
                    if (!freeRide(cur)) {
                        item.put("useCnt", item.getIntValue("useCnt") + 1);
                    }
                }
                recInc(cur, "cntUseItem", 1);
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject vehicleOut = delta(cur);
            if (toWalk) {
                // 官服实测：deleted.rlv2.current.module.scrap.activeVehicle = ["instId"]
                JSONArray fields = new JSONArray();
                fields.add("instId");
                JSONObject vehDel = new JSONObject(true);
                vehDel.put("activeVehicle", fields);
                JSONObject scrapDel = new JSONObject(true);
                scrapDel.put("scrap", vehDel);
                JSONObject moduleDel = new JSONObject(true);
                moduleDel.put("module", scrapDel);
                JSONObject curDel = new JSONObject(true);
                curDel.put("current", moduleDel);
                JSONObject rlDel = new JSONObject(true);
                rlDel.put("rlv2", curDel);
                vehicleOut.getJSONObject("playerDataDelta").put("deleted", rlDel);
            }
            return vehicleOut;
        }
    }

    @PostMapping(value = {"/copper/confirmDraw", "/copper/draw"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject copperDraw(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            String theme = cur.getJSONObject("game").getString("theme");
            JSONObject prop = player.getJSONObject("property");
            JSONArray granted = new JSONArray();
            if (pending != null) {
                for (int i = 0; i < pending.size(); i++) {
                    JSONObject p = pending.getJSONObject(i);
                    if (!"DRAW_COPPER".equals(p.getString("type"))) {
                        continue;
                    }
                    JSONObject content = p.getJSONObject("content");
                    JSONObject draw = content == null ? null : content.getJSONObject("drawCopper");
                    // 官服 CN 38.7.61：content 顶层就是 {copper:[...],divineGroupId,...}（无 drawCopper 包裹）
                    if (draw == null) {
                        draw = content;
                    }
                    // 官服 confirmDraw：只消费 DRAW_COPPER 待办；若 drawCopper.rewards 有奖励才发放，绝不按铜钱随机发收藏品
                    JSONArray drawRewards = draw == null ? null : draw.getJSONArray("rewards");
                    if (drawRewards != null) {
                        for (int k = 0; k < drawRewards.size(); k++) {
                            JSONObject it = drawRewards.getJSONObject(k);
                            if (it == null) {
                                continue;
                            }
                            String rid = it.getString("id");
                            int rcount = it.getIntValue("count");
                            if (rcount <= 0) {
                                rcount = 1;
                            }
                            if (rid != null && !rid.isEmpty()) {
                                applyShopItem(userData, cur, rid, rcount);
                                JSONObject one = new JSONObject(true);
                                one.put("id", rid);
                                one.put("count", rcount);
                                granted.add(one);
                            }
                        }
                    }
                    pending.remove(i);
                    i--;
                    recInc(cur, "cntUseCopper", 1);
                    recInc(cur, "cntCopperDraw", 1);
                }
            }
            if (pending == null || pending.isEmpty()) {
                player.put("state", "WAIT_MOVE");
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("items", granted);
            return result;
        }
    }

    @PostMapping(value = {"/copper/change"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject copperChange(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            String index = body == null ? null : body.getString("index");
            JSONObject bag = copperBag(cur);
            if (bag != null && index != null && bag.containsKey(index)) {
                String newCoinId = null;
                JSONArray pending = player.getJSONArray("pending");
                if (pending != null) {
                    for (int i = 0; i < pending.size(); i++) {
                        JSONObject p = pending.getJSONObject(i);
                        if (!"CHANGE_COPPER".equals(p.getString("type"))) {
                            continue;
                        }
                        JSONObject cc = p.getJSONObject("content").getJSONObject("changeCopper");
                        if (cc != null) {
                            newCoinId = cc.getString("newCopper");
                        }
                        pending.remove(i);
                        break;
                    }
                }
                bag.remove(index);
                if (newCoinId == null) {
                    String theme = cur.getJSONObject("game").getString("theme");
                    JSONObject details = themeDetails(theme);
                    JSONObject coins = details == null ? null : details.getJSONObject("coppers");
                    if (coins != null && !coins.isEmpty()) {
                        java.util.List<String> ids = new java.util.ArrayList<>(coins.keySet());
                        newCoinId = ids.get(RANDOM.nextInt(ids.size()));
                    }
                }
                if (newCoinId != null) {
                    int next = bag.size() + 1;
                    String newKey = "c_" + next;
                    while (bag.containsKey(newKey)) {
                        next++;
                        newKey = "c_" + next;
                    }
                    JSONObject entry = new JSONObject(true);
                    entry.put("index", newKey);
                    entry.put("id", newCoinId);
                    entry.put("ts", ArknightsApplication.getTimestamp());
                    bag.put(newKey, entry);
                }
                recInc(cur, "cntUseCopper", 1);
            }
            JSONArray pending2 = player.getJSONArray("pending");
            if (pending2 == null || pending2.isEmpty()) {
                player.put("state", "WAIT_MOVE");
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    // ─────────────────── 主题专属：献祭 / 预测 / 远征（照参考实现 wire 语义）───────────────────

    @PostMapping(value = {"/sacrificeChoice"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject sacrificeChoice(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject body,
                                      HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            String theme = themeOf(cur);
            String choiceId = body == null ? null : body.getString("choice");
            boolean leave = body != null && body.getIntValue("leave") == 1;
            JSONArray removed = new JSONArray();
            if (choiceId != null) {
                JSONObject relicInv = cur.getJSONObject("inventory").getJSONObject("relic");
                if (relicInv != null && relicInv.containsKey(choiceId)) {
                    String relicId = relicInv.getJSONObject(choiceId).getString("id");
                    relicInv.remove(choiceId);
                    removed.add(choiceId);
                    ArknightsApplication.LOGGER.info("[rlv2] 献祭收藏品 {}={}", choiceId, relicId);
                }
            }
            if (leave) {
                player.put("pending", new JSONArray());
                player.put("state", "WAIT_MOVE");
            } else {
                // 官服实测（032_15，rogue_2）：{"choice":"r_12","leave":0}
                //   → pending SCENE scene_ro2_sacrifice_2，choices 为 2 个回礼交易项（实测 sacrifice_5/6）
                //   → deleted.inventory.relic = ["r_12"]
                JSONArray scene = buildSacrificeResultPending(cur, theme);
                if (scene != null) {
                    player.put("pending", scene);
                    player.put("state", "PENDING");
                } else {
                    player.put("pending", new JSONArray());
                    player.put("state", "WAIT_MOVE");
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            if (!removed.isEmpty()) {
                JSONObject relicDel = new JSONObject(true);
                relicDel.put("relic", removed);
                JSONObject invDel = new JSONObject(true);
                invDel.put("inventory", relicDel);
                JSONObject curDel = new JSONObject(true);
                curDel.put("current", invDel);
                JSONObject rlDel = new JSONObject(true);
                rlDel.put("rlv2", curDel);
                result.getJSONObject("playerDataDelta").put("deleted", rlDel);
            }
            return result;
        }
    }

    private static JSONArray buildSacrificeResultPending(JSONObject cur, String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        if (scenes == null || choices == null) {
            return null;
        }
        String themeNum = theme.substring(theme.length() - 1);
        // 官服 2 次样本（r_12 / r_19，都是 rogue_2_relic_fight_*）都是 scene_ro2_sacrifice_2 + {5,6}，
        // 暂定固定为该回礼页；表里没有「献祭物档位 → 场景」的映射字段可查。
        String sceneId = "scene_ro" + themeNum + "_sacrifice_2";
        if (!scenes.containsKey(sceneId)) {
            for (int i = 2; i <= 5; i++) {
                String id = "scene_ro" + themeNum + "_sacrifice_" + i;
                if (scenes.containsKey(id)) {
                    sceneId = id;
                    break;
                }
            }
        }
        String prefix = "choice_ro" + themeNum + "_sacrifice_";
        java.util.List<String> pool = new java.util.ArrayList<>();
        for (String cid : choices.keySet()) {
            if (!cid.startsWith(prefix)) {
                continue;
            }
            JSONObject cdef = choices.getJSONObject(cid);
            if ("SACRIFICE".equals(cdef.getString("type"))) {
                continue;
            }
            if (cid.endsWith("_1") || cid.endsWith("_2")) {
                continue;
            }
            pool.add(cid);
        }
        if (pool.isEmpty()) {
            return null;
        }
        // 官服样本固定给「交换情报」两项（sacrifice_5 / sacrifice_6）
        String p5 = "choice_ro" + themeNum + "_sacrifice_5";
        String p6 = "choice_ro" + themeNum + "_sacrifice_6";
        java.util.List<String> picked = new java.util.ArrayList<>();
        if (pool.contains(p5) && pool.contains(p6)) {
            picked.add(p5);
            picked.add(p6);
        } else {
            java.util.Collections.shuffle(pool, RANDOM);
            for (int i = 0; i < Math.min(2, pool.size()); i++) {
                picked.add(pool.get(i));
            }
        }
        JSONObject choiceMap = new JSONObject(true);
        JSONObject additional = new JSONObject(true);
        for (int i = 0; i < picked.size(); i++) {
            String cid = picked.get(i);
            choiceMap.put(cid, 1);
            JSONObject extra = new JSONObject(true);
            extra.put("rewards", new JSONArray());
            extra.put("costs", new JSONArray());
            additional.put(cid, extra);
        }
        JSONObject scene = new JSONObject(true);
        scene.put("id", sceneId);
        scene.put("choices", choiceMap);
        scene.put("choiceAdditional", additional);
        JSONObject content = new JSONObject(true);
        content.put("scene", scene);
        JSONObject pend = new JSONObject(true);
        pend.put("index", "e_40");
        pend.put("type", "SCENE");
        pend.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pend);
        return arr;
    }

    @PostMapping(value = {"/confirmPredict"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject confirmPredict(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject body,
                                     HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null && !pending.isEmpty()
                    && "PREDICT".equals(pending.getJSONObject(0).getString("type"))) {
                player.put("pending", new JSONArray());
            }
            player.put("state", "WAIT_MOVE");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("result", 1);
            return result;
        }
    }

    @PostMapping(value = {"/expeditionChoice"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject expeditionChoice(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject body,
                                       HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONArray pending = player.getJSONArray("pending");
            if (pending != null && !pending.isEmpty()
                    && "EXPEDITION".equals(pending.getJSONObject(0).getString("type"))) {
                player.put("pending", new JSONArray());
            }
            player.put("state", "WAIT_MOVE");
            JSONArray items = new JSONArray();
            boolean leave = body != null && body.getBooleanValue("leave");
            if (!leave) {
                String theme = cur.getJSONObject("game").getString("theme");
                if ("rogue_6".equals(theme)) {
                    // PRTS：先行一步选「尝试探索树的源头」送出干员 → 返回时带来
                    // 2 希望和收藏品【怦然信标】（结局3 纠缠，调和 的关键道具）
                    addRelic(cur, "rogue_6_relic_final_3", 1);
                    JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
                    prop.put("hope", prop.getIntValue("hope") + 2);
                    JSONObject one = new JSONObject(true);
                    one.put("id", "rogue_6_relic_final_3");
                    one.put("count", 1);
                    items.add(one);
                    ArknightsApplication.LOGGER.info("[rlv2] rogue_6 先行一步 → 干员返回，获得【怦然信标】+2 希望");
                } else {
                    String relic = randomRelic(theme, cur);
                    if (relic != null) {
                        addRelic(cur, relic, 1);
                        JSONObject one = new JSONObject(true);
                        one.put("id", relic);
                        one.put("count", 1);
                        items.add(one);
                    }
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject result = delta(cur);
            result.put("result", 1);
            result.put("items", items);
            return result;
        }
    }

    // ─────────────────── 商店刷新 / 碎片装载 / 丢失碎片 / 放弃（官服 B服 抓包）───────────────────

    @PostMapping(value = {"/refreshShop"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject refreshShop(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject body,
                                  HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = cur.getJSONObject("game").getString("theme");
            JSONObject details = themeDetails(theme);
            JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
            JSONObject shop = findShop(cur);
            if (shop == null) {
                JSONObject out = delta(cur);
                out.put("result", 0);
                return out;
            }
            // 扣刷新消耗
            String costId = gameConst == null ? null : gameConst.getString("shopRefreshCostId");
            if (costId != null && !costId.isEmpty()) {
                JSONObject prop = cur.getJSONObject("player").getJSONObject("property");
                if (costId.equals(theme + "_gold")) {
                    if (prop.getIntValue("gold") < 1) {
                        JSONObject out = delta(cur);
                        out.put("result", 0);
                        return out;
                    }
                    prop.put("gold", prop.getIntValue("gold") - 1);
                } else if (!consumeCost(cur, theme, costId)) {
                    ArknightsApplication.LOGGER.info("[rlv2] 刷新商店失败：{} 不足", costId);
                    JSONObject out = delta(cur);
                    out.put("result", 0);
                    return out;
                }
            }
            String goldId = gameConst == null ? theme + "_gold" : gameConst.getString("goldItemId");
            JSONArray goods = generateShopGoods(theme, details, goldId, 5);
            shop.put("goods", goods);
            shop.put("_done", false);
            if (shop.getJSONObject("bank") != null) {
                shop.getJSONObject("bank").put("withdraw", 0);
            }
            pushDiceIfNeeded(cur, theme, player(cur));
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/refreshShop theme={}", theme);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject out = delta(cur);
            out.put("result", 1);
            return out;
        }
    }

    @PostMapping(value = {"/setTroopCarry"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setTroopCarry(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject body,
                                    HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject module = cur.getJSONObject("module");
            JSONObject fragment = module == null ? null : module.getJSONObject("fragment");
            JSONArray carry = body == null ? null : body.getJSONArray("troopCarry");
            if (fragment != null) {
                JSONObject fragments = fragment.getJSONObject("fragments");
                if (fragments != null) {
                    java.util.Set<String> want = new java.util.HashSet<>();
                    if (carry != null) {
                        for (int i = 0; i < carry.size(); i++) {
                            String idx = carry.getString(i);
                            want.add("f_" + idx);
                            want.add(idx);
                        }
                    }
                    for (String key : fragments.keySet()) {
                        JSONObject f = fragments.getJSONObject(key);
                        boolean used = want.contains(key) || want.contains(String.valueOf(f.getIntValue("index")))
                                || want.contains(f.getString("index"));
                        f.put("used", used);
                        f.put("ei", -1);
                    }
                    int ei = 0;
                    if (carry != null) {
                        for (int i = 0; i < carry.size(); i++) {
                            String idx = carry.getString(i);
                            JSONObject f = fragments.getJSONObject(idx);
                            if (f == null) {
                                f = fragments.getJSONObject("f_" + idx);
                            }
                            if (f != null) {
                                f.put("used", true);
                                f.put("ei", ei++);
                            }
                        }
                    }
                    int total = 0;
                    for (String key : fragments.keySet()) {
                        JSONObject f = fragments.getJSONObject(key);
                        if (f.getBooleanValue("used")) {
                            total += f.getIntValue("weight");
                        }
                    }
                    int limit = fragment.getIntValue("limitWeight");
                    fragment.put("totalWeight", total);
                    fragment.put("overWeight", Math.max(0, total - Math.max(0, limit)));
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/loseFragment"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject loseFragment(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String index = body == null ? null : body.getString("fragmentIndex");
            JSONObject module = cur.getJSONObject("module");
            JSONObject fragment = module == null ? null : module.getJSONObject("fragment");
            JSONObject fragments = fragment == null ? null : fragment.getJSONObject("fragments");
            if (fragments != null && index != null) {
                // 官服实测（parsed_b_rlv2_19_1104/016_00、016_01）：丢构想不是删除条目，
                // 而是把 used 置为 true（条目仍留在 fragments 里，weight 仍计入）
                JSONObject one = fragments.getJSONObject(index);
                if (one == null) {
                    one = fragments.getJSONObject("f_" + index);
                }
                if (one != null) {
                    // 官服：丢弃只改 used，ei 保持不变（016_00 f_7 ei 仍为 -1）
                    one.put("used", true);
                    ArknightsApplication.LOGGER.info("[rlv2] 丢弃构想 {}（{}）→ used=true", index, one.getString("id"));
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/setPinned"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject setPinned(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject body,
                               HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject rl = userData.getJSONObject("rlv2");
            String id = body == null ? null : body.getString("id");
            if (id == null || id.isEmpty()) {
                rl.put("pinned", null);
            } else {
                rl.put("pinned", id);
            }
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/setPinned id=" + id);
            JSONObject modified = new JSONObject(true);
            JSONObject rlv2Delta = new JSONObject(true);
            // 官服：current 的每个字段都下发 null（表示局内无变化）
            JSONObject current = new JSONObject(true);
            for (String k : new String[]{"player", "map", "troop", "inventory", "game", "buff", "record", "module"}) {
                current.put(k, null);
            }
            rlv2Delta.put("current", current);
            rlv2Delta.put("outer", rl.getJSONObject("outer"));
            rlv2Delta.put("pinned", rl.get("pinned"));
            modified.put("rlv2", rlv2Delta);
            JSONObject pdd = new JSONObject(true);
            pdd.put("modified", modified);
            pdd.put("deleted", new JSONObject(true));
            JSONObject out = new JSONObject(true);
            out.put("playerDataDelta", pdd);
            return out;
        }
    }

    // ─────────────────── 地区委托（nodeMission，官服 2026-11-04 抓包）───────────────────

    @PostMapping(value = {"/nodeMission/closeTip"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject nodeMissionCloseTip(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject body,
                                          HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            player.put("pending", new JSONArray());
            player.put("state", "WAIT_MOVE");
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    @PostMapping(value = {"/nodeMission/confirm"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject nodeMissionConfirm(@RequestHeader(value = "secret", required = false) String secret,
                                         @RequestBody(required = false) JSONObject body,
                                         HttpServletRequest request, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = cur.getJSONObject("game").getString("theme");
            JSONObject player = cur.getJSONObject("player");
            int tier = 1;
            JSONObject rec = cur.getJSONObject("record");
            if (rec != null && rec.containsKey("pendingTaskTier")) {
                tier = Math.max(1, Math.min(3, rec.getIntValue("pendingTaskTier")));
            }
            JSONArray scene = buildTaskRewardPending(cur, theme, tier);
            if (scene != null) {
                player.put("pending", scene);
                player.put("state", "PENDING");
            } else {
                player.put("pending", new JSONArray());
                player.put("state", "WAIT_MOVE");
            }
            recInc(cur, "cntCompleteNodeMission", 1);
            // 记录完成的委托（官服 record.nodeMission = {"rogue_2_task_016": 2}）
            if (rec != null) {
                JSONObject nm = rec.getJSONObject("nodeMission");
                if (nm == null) {
                    nm = new JSONObject(true);
                    rec.put("nodeMission", nm);
                }
                String taskId = rec.getString("pendingTaskId");
                if (taskId != null) {
                    nm.put(taskId, nm.getIntValue(taskId) + 1);
                    rec.remove("pendingTaskId");
                }
            }
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            return delta(cur);
        }
    }

    /** 委托奖励三选一：scene_ro{N}_taskreward<tier>_enter + 随机 3 个 taskrewardN_* 选项 */
    private static JSONArray buildTaskRewardPending(JSONObject cur, String theme, int tier) {
        JSONObject details = themeDetails(theme);
        JSONObject scenes = details == null ? null : details.getJSONObject("choiceScenes");
        JSONObject choices = details == null ? null : details.getJSONObject("choices");
        if (scenes == null || choices == null) {
            return null;
        }
        String themeNum = theme.substring(theme.length() - 1);
        String sceneId = "scene_ro" + themeNum + "_taskreward" + tier + "_enter";
        if (!scenes.containsKey(sceneId)) {
            for (String id : scenes.keySet()) {
                if (id.contains("taskreward") && id.endsWith("_enter")) {
                    sceneId = id;
                    break;
                }
            }
        }
        String prefix = "choice_ro" + themeNum + "_taskreward" + tier + "_";
        java.util.List<String> pool = new java.util.ArrayList<>();
        for (String cid : choices.keySet()) {
            if (cid.startsWith(prefix)) {
                pool.add(cid);
            }
        }
        java.util.Collections.shuffle(pool, RANDOM);
        JSONObject choiceMap = new JSONObject(true);
        JSONObject additional = new JSONObject(true);
        int n = Math.min(3, pool.size());
        for (int i = 0; i < n; i++) {
            String cid = pool.get(i);
            choiceMap.put(cid, 1);
            JSONObject extra = new JSONObject(true);
            extra.put("rewards", new JSONArray());
            extra.put("costs", new JSONArray());
            additional.put(cid, extra);
        }
        JSONObject scene = new JSONObject(true);
        scene.put("id", sceneId);
        scene.put("choices", choiceMap);
        scene.put("choiceAdditional", additional);
        scene.put("independent", true);
        JSONObject content = new JSONObject(true);
        content.put("scene", scene);
        JSONObject pend = new JSONObject(true);
        pend.put("index", "e_" + (60 + tier));
        pend.put("type", "SCENE");
        pend.put("content", content);
        JSONArray arr = new JSONArray();
        arr.add(pend);
        return arr;
    }

    // ─────────────────── 节点重掷（rerollNode，仅 rogue_4 开放）───────────────────

    @PostMapping(value = {"/rerollNode"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject rerollNode(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        String nodeIndex = body == null ? null : body.getString("nodeIndex");
        ArknightsApplication.LOGGER.info("[/" + ArknightsApplication.getIpAddr(request) + "] /rlv2/rerollNode node=" + nodeIndex);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            String theme = cur.getJSONObject("game").getString("theme");
            JSONObject details = themeDetails(theme);
            JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
            String costId = gameConst == null ? null : gameConst.getString("refreshNodeItemId");
            if (costId == null || costId.isEmpty()) {
                ArknightsApplication.LOGGER.info("[rlv2] 主题 {} 不开放节点重掷", theme);
                JSONObject out = delta(cur);
                out.put("result", 0);
                return out;
            }
            JSONObject cursor = cur.getJSONObject("player").getJSONObject("cursor");
            JSONObject zones = cur.getJSONObject("map").getJSONObject("zones");
            JSONObject zone = zones == null ? null : zones.getJSONObject(String.valueOf(cursor.getIntValue("zone")));
            JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
            if (nodes == null || nodeIndex == null || !nodes.containsKey(nodeIndex)) {
                JSONObject out = delta(cur);
                out.put("result", 0);
                return out;
            }
            // 扣消耗（构想碎片在 module.fragment.fragments，其余类型退到 inventory）
            if (!consumeCost(cur, theme, costId)) {
                ArknightsApplication.LOGGER.info("[rlv2] 重掷失败：{} 不足", costId);
                JSONObject out = delta(cur);
                out.put("result", 0);
                return out;
            }
            // 按本层分布重抽类型
            JSONObject target = nodes.getJSONObject(nodeIndex);
            int oldType = target.getIntValue("type");
            JSONArray onceTypes = gameConst.getJSONArray("onceNodeTypeList");
            java.util.Map<Integer, Integer> pool = new java.util.LinkedHashMap<>();
            for (String key : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(key);
                if (n.getBooleanValue("zone_end")) {
                    continue;
                }
                int t = n.getIntValue("type");
                if (t <= 0 || t == oldType) {
                    continue;
                }
                String name = nodeTypeName(theme, t);
                if (onceTypes != null && name != null && onceTypes.contains(name)) {
                    continue;
                }
                pool.merge(t, 1, Integer::sum);
            }
            int newType = oldType;
            int total = 0;
            for (int v : pool.values()) {
                total += v;
            }
            if (total > 0) {
                int roll = RANDOM.nextInt(total);
                int acc = 0;
                for (java.util.Map.Entry<Integer, Integer> e : pool.entrySet()) {
                    acc += e.getValue();
                    if (roll < acc) {
                        newType = e.getKey();
                        break;
                    }
                }
            }
            target.put("type", newType);
            ArknightsApplication.LOGGER.info("[rlv2] 重掷节点 {}：{} → {}", nodeIndex, oldType, newType);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject out = delta(cur);
            out.put("result", 1);
            return out;
        }
    }

    private static String nodeTypeName(String theme, int type) {
        java.util.List<String> names = com.hypergryph.arknights.core.function.RogueMapGen.nodeTypeNames(theme);
        for (int i = 0; i < names.size(); i++) {
            if ((1 << i) == type) {
                return names.get(i);
            }
        }
        return null;
    }

    private static void seedFragmentModule(JSONObject cur, String theme) {
        if (!"rogue_4".equals(theme)) {
            return;
        }
        JSONObject details = themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        String costId = gameConst == null ? null : gameConst.getString("refreshNodeItemId");
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject fragment = new JSONObject(true);
        fragment.put("totalWeight", 0);
        fragment.put("limitWeight", 10);
        fragment.put("overWeight", 0);
        JSONObject fragments = new JSONObject(true);
        if (costId != null && !costId.isEmpty()) {
            for (int i = 1; i <= 3; i++) {
                JSONObject one = new JSONObject(true);
                one.put("instId", "f_" + i);
                one.put("id", costId);
                one.put("value", 1);
                one.put("weight", 1);
                one.put("ts", ArknightsApplication.getTimestamp());
                fragments.put("f_" + i, one);
            }
        }
        fragment.put("fragments", fragments);
        fragment.put("troopWeights", new JSONObject(true));
        fragment.put("troopCarry", 0);
        fragment.put("currInspiration", 0);
        module.put("fragment", fragment);
    }

    /** 扣掉一次重掷消耗；构想碎片走 module.fragment.fragments，其它走 inventory */
    private static boolean consumeCost(JSONObject cur, String theme, String costId) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject fragment = module == null ? null : module.getJSONObject("fragment");
        JSONObject fragments = fragment == null ? null : fragment.getJSONObject("fragments");
        if (fragments != null) {
            for (String key : new java.util.ArrayList<>(fragments.keySet())) {
                JSONObject f = fragments.getJSONObject(key);
                String id = f == null ? null : f.getString("id");
                if (costId.equals(id) || costId.equals(key)) {
                    fragments.remove(key);
                    ArknightsApplication.LOGGER.info("[rlv2] 消耗构想碎片 {}", costId);
                    return true;
                }
            }
        }
        JSONObject inv = cur.getJSONObject("inventory");
        for (String bucket : new String[]{"relic", "consumable", "exploreTool"}) {
            JSONObject b = inv.getJSONObject(bucket);
            if (b == null) {
                continue;
            }
            for (String key : new java.util.ArrayList<>(b.keySet())) {
                JSONObject it = b.getJSONObject(key);
                String id = it == null ? null : it.getString("id");
                if (costId.equals(id)) {
                    int c = it.getIntValue("count");
                    if (c > 1) {
                        it.put("count", c - 1);
                    } else {
                        b.remove(key);
                    }
                    return true;
                }
            }
        }
        return false;
    }

    // ───────────────────────── 跨局银行（bankPut / bankWithdraw）─────────────────────────

    @PostMapping(value = {"/bankPut"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject bankPut(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject body,
                              HttpServletRequest request, HttpServletResponse response) {
        return bankMove(secret, true);
    }

    @PostMapping(value = {"/bankWithdraw"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject bankWithdraw(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject body,
                                   HttpServletRequest request, HttpServletResponse response) {
        return bankMove(secret, false);
    }

    private JSONObject bankMove(String secret, boolean put) {
        ArknightsApplication.LOGGER.info("[rlv2] /bank" + (put ? "Put" : "Withdraw"));
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject shop = findShop(cur);
            if (shop == null) {
                return bad("当前不在商店", 1);
            }
            JSONObject bank = shop.getJSONObject("bank");
            if (bank == null) {
                bank = new JSONObject(true);
                bank.put("open", true);
                bank.put("canPut", true);
                bank.put("canWithdraw", true);
                bank.put("withdraw", 0);
                bank.put("cost", 1);
                shop.put("bank", bank);
            }
            int cost = bank.getIntValue("cost");
            if (cost <= 0) {
                cost = 1;
            }
            String theme = cur.getJSONObject("game").getString("theme");
            JSONObject details = themeDetails(theme);
            JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
            int bankMax = gameConst == null ? 999 : gameConst.getIntValue("bankMaxGold");
            if (bankMax <= 0) {
                bankMax = 999;
            }
            int limit = bank.getIntValue("withdrawLimit");
            if (limit <= 0 && gameConst != null) {
                limit = gameConst.getIntValue("bankDrawLimit");
            }

            JSONObject pNode = cur.getJSONObject("player");
            JSONObject prop = pNode.getJSONObject("property");
            JSONObject status = cur.getJSONObject("status");
            if (status == null) {
                status = new JSONObject(true);
                JSONObject ps0 = pNode.getJSONObject("status");
                status.put("bankPut", ps0 == null ? 0 : ps0.getIntValue("bankPut"));
                cur.put("status", status);
            }
            int addedPut = 0;
            if (put) {
                int current = status.getIntValue("bankPut");
                int gold = prop.getIntValue("gold");
                int move = Math.min(cost, gold);
                if (current + move > bankMax) {
                    move = Math.max(0, bankMax - current);
                }
                if (move > 0) {
                    prop.put("gold", gold - move);
                    status.put("bankPut", current + move);
                    status.put("bankTotalPut", status.getIntValue("bankTotalPut") + move);
                    addedPut = move;
                    recInc(cur, "cntSaveGold", move);
                }
            } else {
                int current = status.getIntValue("bankPut");
                int withdrawn = bank.getIntValue("withdraw");
                int move = Math.min(cost, current);
                if (limit > 0 && withdrawn + move > limit) {
                    move = Math.max(0, limit - withdrawn);
                }
                if (move > 0) {
                    prop.put("gold", prop.getIntValue("gold") + move);
                    status.put("bankPut", current - move);
                    bank.put("withdraw", withdrawn + move);
                }
            }
            JSONObject pStatus = pNode.getJSONObject("status");
            if (pStatus != null) {
                pStatus.put("bankPut", status.getIntValue("bankPut"));
            }
            JSONObject outerBank = syncOuterBank(userData, theme, status.getIntValue("bankPut"), addedPut);
            JSONObject out = delta(cur);
            JSONObject modNode = out.getJSONObject("playerDataDelta") == null ? null
                    : out.getJSONObject("playerDataDelta").getJSONObject("modified");
            if (outerBank != null && theme != null && modNode != null) {
                JSONObject rlv2Mod = modNode.getJSONObject("rlv2");
                if (rlv2Mod != null) {
                    JSONObject outerMod = new JSONObject(true);
                    JSONObject themeMod = new JSONObject(true);
                    themeMod.put("bank", outerBank);
                    outerMod.put(theme, themeMod);
                    rlv2Mod.put("outer", outerMod);
                }
            }
            JSONArray bankMedalPush = modNode == null ? null
                    : com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(userData, modNode, (JSONArray) null);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            if (bankMedalPush != null && !bankMedalPush.isEmpty()) {
                out.put("pushMessage", bankMedalPush);
            }
            return out;
        }
    }

    /**
     * 放弃时推的 GAME_SETTLE 内容（官服 B服 009_00 实测结构）：
     *   {success, result:{brief, record, buffBankPut}, detailStr, popReport}
     * 之前这里塞的是空对象 → 客户端放弃后结算界面拿不到 brief/record 直接卡住。
     */
    /** base64(zlib(utf8))：官服 detailStr 就是这个形态（解压后是 {brief,troopChars,initial,zones}） */
    private static String zlibBase64(String text) {
        try {
            byte[] raw = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            java.util.zip.Deflater def = new java.util.zip.Deflater();
            def.setInput(raw);
            def.finish();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!def.finished()) {
                int n = def.deflate(buf);
                bos.write(buf, 0, n);
            }
            def.end();
            return java.util.Base64.getEncoder().encodeToString(bos.toByteArray());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[rlv2] detailStr 压缩失败: {}", e.toString());
            return "";
        }
    }

    /**
     * 修正在途招募券的候选列表：老数据里 1★/2★ 干员被写成 evolvePhase=1，
     * 客户端查属性表 IndexOutOfRange → 干员卡 NRE → 招募界面崩掉。
     * 这里按 character_table 的阶段数夹回去，并把等级改成该阶段上限。
     * 返回是否改动。
     */
    public static boolean fixRecruitListPhases(JSONObject cur) {
        JSONObject inv = cur.getJSONObject("inventory");
        JSONObject recruit = inv == null ? null : inv.getJSONObject("recruit");
        if (recruit == null || recruit.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (String tk : recruit.keySet()) {
            JSONObject ticket = recruit.getJSONObject(tk);
            JSONArray list = ticket == null ? null : ticket.getJSONArray("list");
            if (list == null || list.isEmpty()) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                JSONObject cand = list.getJSONObject(i);
                if (cand == null) {
                    continue;
                }
                String charId = cand.getString("charId");
                if (charId == null) {
                    continue;
                }
                int maxPhase = maxEvolvePhase(charId);
                int ph = Math.min(Math.max(0, cand.getIntValue("evolvePhase")), maxPhase);
                int lv = maxLevelOfPhase(charId, ph);
                if (cand.getIntValue("evolvePhase") != ph || cand.getIntValue("level") != lv) {
                    cand.put("evolvePhase", ph);
                    cand.put("level", lv);
                    changed = true;
                    ArknightsApplication.LOGGER.info("[rlv2] 修正候选 {} 阶段 {}→{} 等级→{}", charId,
                            cand.getIntValue("evolvePhase"), ph, lv);
                }
                if (cand.getIntValue("defaultSkillIndex") < 0) {
                    cand.put("defaultSkillIndex", 0);
                    changed = true;
                }
                if (cand.getJSONArray("skills") == null) {
                    cand.put("skills", new JSONArray());
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * syncData 自愈：修正 rlv2.outer.&lt;theme&gt;.record 里客户端强类型反序列化不接受的字段。
     *
     * <p>官方结构（抓包 parsed_1027 的 syncData）：
     * {@code "bandCnt": {"rogue_1_band_1": {"ro_ending_1": 1}}} —— 即
     * {@code Dictionary<string, Dictionary<string,int>>}（分队 → 结局 → 次数）。
     * 旧实现 {@code updateOuterProgressionOnSettle} 写成了 {@code {"rogue_1_band_3": 1}}，
     * 客户端解析 {@code /account/syncData} 时直接抛
     * {@code ArgumentException: Could not cast or convert from System.Int64 to Dictionary<string,int>}
     * → 登录/重登卡死。这里把历史坏值就地转成嵌套结构（结局 key 取 endingCnt 里的 ro_ending_*，缺省 ro_ending_1）。
     *
     * @return 是否改动过
     */
    public static boolean repairOuterRecords(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        JSONObject rl = userData.getJSONObject("rlv2");
        JSONObject outer = rl == null ? null : rl.getJSONObject("outer");
        if (outer == null) {
            return false;
        }
        boolean changed = false;
        for (String theme : new java.util.ArrayList<>(outer.keySet())) {
            JSONObject t = outer.getJSONObject(theme);
            JSONObject rec = t == null ? null : t.getJSONObject("record");
            if (rec == null) {
                continue;
            }
            JSONObject bandCnt = rec.getJSONObject("bandCnt");
            if (bandCnt == null) {
                continue;
            }
            JSONObject endingCnt = rec.getJSONObject("endingCnt");
            String fallbackEnding = "ro_ending_1";
            if (endingCnt != null && !endingCnt.isEmpty()) {
                for (String ek : endingCnt.keySet()) {
                    if (ek != null && ek.startsWith("ro_ending_")) {
                        fallbackEnding = ek;
                        break;
                    }
                }
            }
            for (String bandId : new java.util.ArrayList<>(bandCnt.keySet())) {
                Object v = bandCnt.get(bandId);
                if (v instanceof JSONObject) {
                    JSONObject inner = (JSONObject) v;
                    for (String ek : new java.util.ArrayList<>(inner.keySet())) {
                        Object iv = inner.get(ek);
                        if (!(iv instanceof Number)) {
                            inner.put(ek, 0);
                            changed = true;
                        }
                    }
                    continue;
                }
                int cnt = 1;
                if (v instanceof Number) {
                    cnt = ((Number) v).intValue();
                }
                JSONObject nested = new JSONObject(true);
                nested.put(fallbackEnding, Math.max(1, cnt));
                bandCnt.put(bandId, nested);
                changed = true;
                ArknightsApplication.LOGGER.info("[rlv2] 修正 bandCnt 结构: {}.{}: {} -> {{\"{}\": {}}}",
                        theme, bandId, String.valueOf(v), fallbackEnding, Math.max(1, cnt));
            }
        }
        return changed;
    }

    /**
     * syncData 里的集成战略自愈：把「卡住」的局内状态修好，客户端才不会卡在结算/待办上。
     *  1) GAME_SETTLE 待办的 content 是空对象（旧版 giveUpGame 的坏数据）→ 用当前局状态重建 brief/record
     *  2) state=PENDING 但 pending 为空 → 放回 WAIT_MOVE（否则客户端一直等一个不存在的待办）
     * 返回是否改动过。
     */
    public static boolean repairCurrent(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        JSONObject rl = userData.getJSONObject("rlv2");
        JSONObject cur = rl == null ? null : rl.getJSONObject("current");
        if (cur == null) {
            return false;
        }
        JSONObject game = cur.getJSONObject("game");
        if (game == null || game.getString("theme") == null || game.getString("theme").isEmpty()) {
            return false;
        }
        JSONObject player = cur.getJSONObject("player");
        if (player == null) {
            return false;
        }
        boolean changed = false;
        // 网格主题（rogue_6）：旧存档 / 早期 createGame 只在空地图时同步过一次，
        // gridZone.zones 是空的 → 客户端地图不渲染。这里补同步。
        JSONObject mapZones = cur.getJSONObject("map") == null ? null
                : cur.getJSONObject("map").getJSONObject("zones");
        JSONObject gridZone = cur.getJSONObject("module") == null ? null
                : cur.getJSONObject("module").getJSONObject("gridZone");
        if (fixRecruitListPhases(cur)) {
            changed = true;
            ArknightsApplication.LOGGER.info("[rlv2] 已修正在途招募券候选的精英化阶段");
        }
        if (mapZones != null && !mapZones.isEmpty()) {
            String repTheme = game.getString("theme");
            JSONObject repMods = themeModules(repTheme);
            boolean gridTheme = repMods != null && repMods.getJSONObject("gridZone") != null;
            JSONObject repCursor = player.getJSONObject("cursor");
            boolean posMissing = false; // 入口格由 enterZone 按官方规则写入，这里不再自动补
            if (posMissing) {
                JSONObject curZone = mapZones.getJSONObject(String.valueOf(repCursor.getIntValue("zone")));
                placeOnGridEntry(cur, curZone);
                changed = true;
            }
            boolean gridEmpty = gridZone == null || gridZone.getJSONObject("zones") == null
                    || gridZone.getJSONObject("zones").isEmpty();
            if (gridEmpty || posMissing) {
                seedGridZoneModule(cur, repTheme);
                changed = true;
                ArknightsApplication.LOGGER.info("[rlv2] 补齐网格地图数据（theme={}）", repTheme);
            }
        }
        JSONArray pending = player.getJSONArray("pending");
        if (pending != null) {
            for (int i = 0; i < pending.size(); i++) {
                JSONObject pend = pending.getJSONObject(i);
                if (pend == null) {
                    continue;
                }
                if (!"GAME_SETTLE".equals(pend.getString("type"))) {
                    continue;
                }
                JSONObject content = pend.getJSONObject("content");
                boolean broken = content == null || content.isEmpty()
                        || content.getJSONObject("result") == null;
                if (broken) {
                    // 旧版 giveUpGame 写下的坏待办：当时其实没结算成功，
                    // 直接把这一局「还」给玩家（清待办 + 回到 WAIT_MOVE），不销毁存档
                    pending.remove(i);
                    i--;
                    player.put("state", "WAIT_MOVE");
                    changed = true;
                    ArknightsApplication.LOGGER.info("[rlv2] 清掉坏的 GAME_SETTLE 待办 → 恢复可行动（theme={}，节点保留）",
                            game.getString("theme"));
                }
            }
            if (pending.isEmpty() && "PENDING".equals(player.getString("state"))) {
                player.put("state", "WAIT_MOVE");
                changed = true;
                ArknightsApplication.LOGGER.info("[rlv2] PENDING 但无待办 → 状态放回 WAIT_MOVE");
            }
        }
        return changed;
    }

    private static JSONObject buildGiveUpSettleContent(JSONObject cur, JSONObject userData) {
        JSONObject game = cur.getJSONObject("game") == null ? new JSONObject(true) : cur.getJSONObject("game");
        JSONObject player = cur.getJSONObject("player");
        JSONObject prop = player == null ? new JSONObject(true) : player.getJSONObject("property");
        JSONObject record0 = cur.getJSONObject("record");
        JSONObject troop = cur.getJSONObject("troop");
        JSONObject inv = cur.getJSONObject("inventory");

        int level = 1;
        if (player != null && player.getJSONObject("cursor") != null) {
            int zone = player.getJSONObject("cursor").getIntValue("zone");
            if (zone >= 1000) {
                level = zone - 999;
            }
        }

        JSONObject endProp = new JSONObject(true);
        endProp.put("hp", prop == null || prop.getJSONObject("hp") == null ? 0 : prop.getJSONObject("hp").getIntValue("current"));
        endProp.put("gold", prop == null ? 0 : prop.getIntValue("gold"));
        endProp.put("populationCost", prop == null || prop.getJSONObject("population") == null ? 0 : prop.getJSONObject("population").getIntValue("cost"));
        endProp.put("populationMax", prop == null || prop.getJSONObject("population") == null ? 0 : prop.getJSONObject("population").getIntValue("max"));
        endProp.put("vision", 0);
        endProp.put("chaos", new JSONArray());

        JSONObject brief = new JSONObject(true);
        brief.put("level", level);
        brief.put("over", true);
        brief.put("success", 0);
        brief.put("ending", "");
        brief.put("theme", game.getString("theme"));
        brief.put("mode", game.getString("mode"));
        brief.put("predefined", game.getString("predefined"));
        JSONObject outer = game.getJSONObject("outer");
        brief.put("band", outer == null || outer.getString("band") == null ? "" : outer.getString("band"));
        brief.put("startTs", game.getLongValue("start"));
        brief.put("endTs", ArknightsApplication.getTimestamp());
        brief.put("endZoneId", "zone_" + level);
        brief.put("endProperty", endProp);
        brief.put("innerMission", false);
        JSONArray imp = new JSONArray();
        imp.add(0);
        imp.add(1);
        brief.put("innerMissionProcess", imp);
        brief.put("innerMissionProcessAddition", new JSONObject(true));
        brief.put("modeGrade", game.getIntValue("modeGrade"));
        brief.put("seed", game.getString("seed") == null ? "" : game.getString("seed"));

        JSONObject record = new JSONObject(true);
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        JSONObject acc0 = record0 == null ? null : record0.getJSONObject("acc");
        int killCnt0 = record0 != null && record0.getIntValue("cntKillEnemy") > 0
                ? record0.getIntValue("cntKillEnemy")
                : (acc0 == null ? 0 : acc0.getIntValue("kill"));
        record.put("cntZone", level);
        record.put("cntBattleNormal", record0 == null ? 0 : record0.getIntValue("cntBattleNormal"));
        record.put("cntBattleElite", record0 == null ? 0 : record0.getIntValue("cntBattleElite"));
        record.put("cntBattleBoss", record0 == null ? 0 : record0.getIntValue("cntBattleBoss"));
        record.put("cntArrivedNode", record0 == null ? 0 : record0.getIntValue("cntArrivedNode"));
        record.put("cntRecruitChar", chars == null ? 0 : chars.size());
        record.put("cntUpgradeChar", record0 == null ? 0 : record0.getIntValue("cntUpgradeChar"));
        record.put("cntKillEnemy", killCnt0);
        record.put("cntShopBuy", record0 == null ? 0 : record0.getIntValue("cntShopBuy"));
        record.put("cntPerfectBattle", acc0 == null ? 0 : acc0.getIntValue("perfect"));
        record.put("cntProtectBox", record0 == null ? 0 : record0.getIntValue("cntProtectBox"));
        record.put("cntRecruitFree", record0 == null ? 0 : record0.getIntValue("cntRecruitFree"));
        record.put("cntRecruitAssist", record0 == null ? 0 : record0.getIntValue("cntRecruitAssist"));
        record.put("cntRecruitNpc", record0 == null ? 0 : record0.getIntValue("cntRecruitNpc"));
        record.put("cntRecruitProfession", record0 != null && record0.getJSONObject("cntRecruitProfession") != null
                ? record0.getJSONObject("cntRecruitProfession") : new JSONObject(true));
        JSONArray troopChars = new JSONArray();
        if (chars != null) {
            for (String k : chars.keySet()) {
                JSONObject one = chars.getJSONObject(k);
                if (one == null) {
                    continue;
                }
                JSONObject c = new JSONObject(true);
                c.put("instId", one.getString("instId") == null ? k : one.getString("instId"));
                c.put("charId", one.getString("charId"));
                c.put("type", one.getString("type") == null ? "NORMAL" : one.getString("type"));
                c.put("upgradePhase", one.getIntValue("upgradePhase"));
                c.put("evolvePhase", one.getIntValue("evolvePhase"));
                c.put("level", one.getIntValue("level"));
                troopChars.add(c);
            }
        }
        record.put("troopChars", troopChars);
        record.put("cntArrivedNodeType", new JSONObject(true));
        JSONArray relicList = new JSONArray();
        JSONObject relics = inv == null ? null : inv.getJSONObject("relic");
        if (relics != null) {
            for (String k : relics.keySet()) {
                String id = relics.getJSONObject(k) == null ? null : relics.getJSONObject(k).getString("id");
                if (id != null) {
                    relicList.add(id);
                }
            }
        }
        record.put("relicList", relicList);
        record.put("capsuleList", new JSONArray());
        record.put("activeToolList", new JSONArray());
        JSONArray toolList = new JSONArray();
        JSONObject tools = inv == null ? null : inv.getJSONObject("exploreTool");
        if (tools != null) {
            for (String k : tools.keySet()) {
                String id = tools.getJSONObject(k) == null ? null : tools.getJSONObject(k).getString("id");
                if (id != null) {
                    toolList.add(id);
                }
            }
        }
        record.put("exploreToolList", toolList);
        JSONArray zones = new JSONArray();
        JSONObject zone = new JSONObject(true);
        zone.put("index", 1000);
        zone.put("zoneId", "zone_" + level);
        zone.put("variation", new JSONArray());
        zones.add(zone);
        record.put("zones", zones);
        record.put("nodeMission", new JSONObject(true));
        // 官服 record 还有 legacyList（传承收藏品）与 scrapCounter（rogue_6 零件计数）
        JSONArray legacyList = new JSONArray();
        JSONObject gameOuter = game.getJSONObject("outer");
        JSONArray legacyArr = gameOuter == null ? null : gameOuter.getJSONArray("legacy");
        if (legacyArr != null) {
            for (int i = 0; i < legacyArr.size(); i++) {
                legacyList.add(legacyArr.get(i));
            }
        }
        record.put("legacyList", legacyList);
        JSONObject scrapCounter = new JSONObject(true);
        JSONObject module = cur.getJSONObject("module");
        JSONObject scrap = module == null ? null : module.getJSONObject("scrap");
        if (scrap != null && scrap.getJSONObject("scrapCounter") != null) {
            scrapCounter = scrap.getJSONObject("scrapCounter");
        }
        record.put("scrapCounter", scrapCounter);

        JSONObject result = new JSONObject(true);
        result.put("brief", brief);
        result.put("record", record);
        result.put("buffBankPut", 0);

        JSONObject content = new JSONObject(true);
        content.put("success", 0);
        content.put("result", result);
        // detailStr：官服是 base64(zlib(JSON))，JSON = {brief, troopChars, initial, zones}
        JSONObject detail = new JSONObject(true);
        detail.put("brief", brief);
        detail.put("troopChars", troopChars);
        JSONObject initial = new JSONObject(true);
        initial.put("mode", game.getString("mode"));
        initial.put("band", outer == null || outer.getString("band") == null ? "" : outer.getString("band"));
        initial.put("relics", relicList);
        initial.put("support", "");
        initial.put("supportMulti", new JSONArray());
        initial.put("recruitSet", "");
        JSONArray recruits = new JSONArray();
        for (int i = 0; i < troopChars.size(); i++) {
            JSONObject c = new JSONObject(true);
            c.put("charId", troopChars.getJSONObject(i).getString("charId"));
            c.put("type", troopChars.getJSONObject(i).getString("type"));
            recruits.add(c);
        }
        initial.put("recruits", recruits);
        detail.put("initial", initial);
        JSONArray detailZones = new JSONArray();
        for (int i = 0; i < zones.size(); i++) {
            JSONObject z = JSONObject.parseObject(zones.getJSONObject(i).toJSONString());
            z.put("pass", false);
            z.put("steps", new JSONArray());
            z.put("snapRecruits", new JSONArray());
            z.put("snapSettleCover", new JSONObject(true));
            z.put("module", new JSONObject(true));
            detailZones.add(z);
        }
        detail.put("zones", detailZones);
        content.put("detailStr", zlibBase64(detail.toJSONString()));
        content.put("popReport", false);
        return content;
    }

    @PostMapping(value = {"/giveUpGame"}, produces = {"application/json;charset=UTF-8"})


    public JSONObject giveUpGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        // 官服语义（B服 2026-11-04 抓包）：放弃 → 推 GAME_SETTLE 待办，客户端随后再调 gameSettle
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject cur = userData.getJSONObject("rlv2").getJSONObject("current");
            JSONObject player = cur.getJSONObject("player");
            JSONObject pend = new JSONObject(true);
            pend.put("index", "e_9");
            pend.put("type", "GAME_SETTLE");
            pend.put("content", buildGiveUpSettleContent(cur, userData));
            JSONArray arr = new JSONArray();
            arr.add(pend);
            player.put("pending", arr);
            player.put("state", "PENDING");
            JSONObject rec = cur.getJSONObject("record");
            if (rec == null) {
                rec = new JSONObject(true);
                cur.put("record", rec);
            }
            rec.put("giveUp", true);
            userDao.setUserData(uid, userData);
            com.hypergryph.arknights.core.dao.RogueRunDao.save(account.getUid(), cur);
            JSONObject out = delta(cur);
            out.put("result", 1);
            return out;
        }
    }

    @PostMapping(value = {"/gameSettle"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject gameSettle(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject body,
                                 HttpServletRequest request, HttpServletResponse response) {
        return endGame(secret, "gameSettle");
    }

    private JSONObject endGame(String secret, String kind) {
        ArknightsApplication.LOGGER.info("[rlv2] /" + kind);
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return bad("无法查询到此账户", 2);
        }
        Account account = accounts.get(0);
        Long uid = account.getUid();
        // 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> freshAccounts = userDao.queryAccountBySecret(secret);
            Account latestAccount = (freshAccounts != null && freshAccounts.size() == 1) ? freshAccounts.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latestAccount.getUser());
            Rlv2Helper.ensure(userData);
            JSONObject rl = userData.getJSONObject("rlv2");
            JSONObject cur = rl.getJSONObject("current");
            JSONObject game = cur.getJSONObject("game");
            String theme = game == null ? null : game.getString("theme");
            boolean giveUp = "giveUpGame".equals(kind);

            int level = currentLevel(cur);
            JSONObject player = cur.getJSONObject("player");
            JSONArray trace = player.getJSONArray("trace");
            int arrived = trace == null ? 0 : trace.size();
            // 通关判定：击败过 BOSS 节点即视为通关（官服 brief.success=1）
            JSONObject recNode0 = cur.getJSONObject("record");
            boolean clearedBoss = recNode0 != null && recNode0.getBooleanValue("clearedBoss");
            // 已经推到 GAME_SETTLE（player.toEnding 有值）= 通关；否则看有没有打过 BOSS
            String endTag = player.getString("toEnding");
            boolean success = clearedBoss || (endTag != null && !endTag.isEmpty());

            // 本局得分：官方 bp = buff.score（失败局不加分），这里成功才给分
            // 得分公式（近似）：官服 2026-11-03 实测一次「打到第 6 层、8 普通 + 1 首领、27 节点、530 击杀」
            // 的失败局，bp 从 229 → 462，即本局 +233；月度小队那局 bp 27 → 27（+0）。
            // PRTS：月度小队 / 深入探索不进行探索分数结算。
            String runMode = game.getString("mode");
            boolean noScoreMode = "MONTH_TEAM".equals(runMode) || game.getString("predefined") != null;
            JSONObject accForScore = cur.getJSONObject("record") == null ? null
                    : cur.getJSONObject("record").getJSONObject("acc");
            int scoreBattles = accForScore == null ? 0 : accForScore.getIntValue("battles");
            int scoreKill = accForScore == null ? 0 : accForScore.getIntValue("kill");
            int scorePerfect = accForScore == null ? 0 : accForScore.getIntValue("perfect");

            JSONObject accObj = null;
            JSONObject recNode = cur.getJSONObject("record");
            if (recNode != null) {
                accObj = recNode.getJSONObject("acc");
                if (accObj != null && accObj.getIntValue("lose") > 0) {
                    success = false;
                }
            }

            JSONObject brief = new JSONObject(true);
            brief.put("level", level);
            brief.put("over", true);
            brief.put("success", success ? 1 : 0);
            String toEnding = player.getString("toEnding");
            if (success && theme != null) {
                toEnding = resolveEndingAllThemes(cur, theme, level, toEnding);
                player.put("toEnding", toEnding);
            }
            brief.put("ending", success && toEnding != null && !toEnding.isEmpty() ? toEnding : "");
            brief.put("theme", theme);
            brief.put("mode", game.getString("mode"));
            brief.put("predefined", game.getString("predefined"));
            // 官服：brief.band = 开局变体收藏品（chooseInitialRelic 记在 game.outer.band）
            JSONObject endGameOuter = game.getJSONObject("outer");
            brief.put("band", endGameOuter == null ? ""
                    : (endGameOuter.getString("band") == null ? "" : endGameOuter.getString("band")));
            brief.put("innerMission", false);
            brief.put("startTs", game.getLongValue("start"));
            brief.put("endTs", ArknightsApplication.getTimestamp());
            brief.put("endZoneId", "zone_" + level);
            JSONObject endProp = new JSONObject(true);
            JSONObject prop = player.getJSONObject("property");
            endProp.put("hp", prop.getJSONObject("hp").getIntValue("current"));
            endProp.put("gold", prop.getIntValue("gold"));
            endProp.put("populationCost", prop.getJSONObject("population").getIntValue("cost"));
            endProp.put("populationMax", prop.getJSONObject("population").getIntValue("max"));
            brief.put("endProperty", endProp);
            brief.put("modeGrade", game.getIntValue("modeGrade"));
            brief.put("seed", game.getString("seed") == null ? "" : game.getString("seed"));

            JSONObject record = new JSONObject(true);
            JSONObject recStat0 = cur.getJSONObject("record");
            int battles = accObj == null ? 0 : accObj.getIntValue("battles");
            int kill = accObj == null ? 0 : accObj.getIntValue("kill");
            int missedEnemies = accObj == null ? 0 : accObj.getIntValue("missed");
            int perfect = accObj == null ? 0 : accObj.getIntValue("perfect");
            int cntBattleNormal = recStat0 == null ? 0 : recStat0.getIntValue("cntBattleNormal");
            int cntBattleElite = recStat0 == null ? 0 : recStat0.getIntValue("cntBattleElite");
            int cntBattleBoss = recStat0 == null ? 0 : recStat0.getIntValue("cntBattleBoss");
            if (cntBattleNormal == 0 && cntBattleElite == 0 && cntBattleBoss == 0 && battles > 0) {
                cntBattleNormal = battles;
            }
            record.put("cntZone", level);
            record.put("cntArrivedNode", arrived);
            record.put("cntBattleNormal", cntBattleNormal);
            record.put("cntBattleElite", cntBattleElite);
            record.put("cntBattleBoss", cntBattleBoss);
            record.put("cntRecruitChar", recStat0 != null && recStat0.getIntValue("cntRecruitChar") > 0
                    ? recStat0.getIntValue("cntRecruitChar")
                    : cur.getJSONObject("troop").getJSONObject("chars").size());
            record.put("cntRecruitAssist", recStat0 == null ? 0 : recStat0.getIntValue("cntRecruitAssist"));
            record.put("cntRecruitFree", recStat0 == null ? 0 : recStat0.getIntValue("cntRecruitFree"));
            record.put("cntRecruitNpc", recStat0 == null ? 0 : recStat0.getIntValue("cntRecruitNpc"));
            if (recStat0 != null && recStat0.getJSONObject("cntRecruitProfession") != null) {
                record.put("cntRecruitProfession", recStat0.getJSONObject("cntRecruitProfession"));
            }
            if (recStat0 != null && recStat0.getJSONObject("cntRecruitRarity") != null) {
                record.put("cntRecruitRarity", recStat0.getJSONObject("cntRecruitRarity"));
            }
            record.put("cntUpgradeChar", recStat0 == null ? 0 : recStat0.getIntValue("cntUpgradeChar"));
            record.put("cntKillEnemy", kill);
            JSONObject recStat = cur.getJSONObject("record");
            record.put("cntShopBuy", recStat == null ? 0 : recStat.getIntValue("cntShopBuy"));
            record.put("cntPerfectBattle", perfect);
            record.put("cntShopSell", recStat == null ? 0 : recStat.getIntValue("cntShopSell"));
            record.put("cntShopSellScrap", recStat == null ? 0 : recStat.getIntValue("cntShopSellScrap"));
            record.put("cntUseGold", recStat == null ? 0 : recStat.getIntValue("cntUseGold"));
            record.put("cntSaveGold", recStat == null ? 0 : recStat.getIntValue("cntSaveGold"));
            record.put("cntGainGold", recStat == null ? 0 : recStat.getIntValue("cntGainGold"));
            record.put("cntGainPopulation", recStat == null ? 0 : recStat.getIntValue("cntGainPopulation"));
            record.put("cntMoveCostAp", recStat == null ? 0 : recStat.getIntValue("cntMoveCostAp"));
            record.put("cntGainRelic", recStat == null ? 0 : recStat.getIntValue("cntGainRelic"));
            record.put("cntInitRelic", recStat == null ? 0 : recStat.getIntValue("cntInitRelic"));
            record.put("cntGainCapsule", recStat == null ? 0 : recStat.getIntValue("cntGainCapsule"));
            record.put("cntGainActiveTool", recStat == null ? 0 : recStat.getIntValue("cntGainActiveTool"));
            record.put("cntGainItem", recStat == null ? 0 : recStat.getIntValue("cntGainItem"));
            record.put("cntUsePopulation", recStat == null ? 0 : recStat.getIntValue("cntUsePopulation"));
            record.put("cntUseTotem", recStat == null ? 0 : recStat.getIntValue("cntUseTotem"));
            record.put("cntUseAlchemy", recStat == null ? 0 : recStat.getIntValue("cntUseAlchemy"));
            record.put("cntUseItem", recStat == null ? 0 : recStat.getIntValue("cntUseItem"));
            record.put("cntUseDice", recStat == null ? 0 : recStat.getIntValue("cntUseDice"));
            record.put("cntUseKey", recStat == null ? 0 : recStat.getIntValue("cntUseKey"));
            record.put("cntUseHp", recStat == null ? 0 : recStat.getIntValue("cntUseHp"));
            record.put("cntUseCopper", recStat == null ? 0 : recStat.getIntValue("cntUseCopper"));
            record.put("cntCopperDraw", recStat == null ? 0 : recStat.getIntValue("cntCopperDraw"));
            record.put("cntMoveByScrap", recStat == null ? 0 : recStat.getIntValue("cntMoveByScrap"));
            record.put("cntScrapIdentify", recStat == null ? 0 : recStat.getIntValue("cntScrapIdentify"));
            record.put("cntBattlePawn", recStat == null ? 0 : recStat.getIntValue("cntBattlePawn"));
            record.put("cntLoseChaosBuff", recStat == null ? 0 : recStat.getIntValue("cntLoseChaosBuff"));
            record.put("cntOpenRoad", recStat == null ? 0 : recStat.getIntValue("cntOpenRoad"));
            record.put("cntTempUpgrade", recStat == null ? 0 : recStat.getIntValue("cntTempUpgrade"));
            record.put("cntCandleChar", recStat == null ? 0 : recStat.getIntValue("cntCandleChar"));
            record.put("cntCompleteNodeMission", recStat == null ? 0 : recStat.getIntValue("cntCompleteNodeMission"));
            record.put("cntPassFloorVariation", recStat == null ? 0 : recStat.getIntValue("cntPassFloorVariation"));
            record.put("cntSpZoneNodeUnlock", recStat == null ? 0 : recStat.getIntValue("cntSpZoneNodeUnlock"));
            if (recStat != null && recStat.getJSONObject("cntBattleByStage") != null) {
                record.put("cntBattleByStage", recStat.getJSONObject("cntBattleByStage"));
            }
            if (recStat != null && recStat.getJSONObject("cntGainById") != null) {
                record.put("cntGainById", recStat.getJSONObject("cntGainById"));
            }
            if (recStat != null && recStat.getJSONObject("cntKillByEnemy") != null) {
                record.put("cntKillByEnemy", recStat.getJSONObject("cntKillByEnemy"));
            }
            if (recStat != null && recStat.getJSONObject("cntZoneEntered") != null) {
                record.put("cntZoneEntered", recStat.getJSONObject("cntZoneEntered"));
            }
            record.put("cntProtectBox", recStat == null ? 0 : recStat.getIntValue("cntProtectBox"));
            record.put("cntPassEnding", success ? 1 : 0);
            // ── 官方探索分数公式 ──
            //   通过层数查表 + 通过步数×1 + 普通战斗×10 + 精英战斗×20 + 领袖战斗×30
            //   + 招募干员×2 + 获得物品×5，求和后 × 难度倍率
            int modeGrade = game.getIntValue("modeGrade");
            int baseScore = officialBaseScore(cur, record, game.getString("mode"));
            double gradeMul = difficultyMultiplier(themeOf(cur), game.getString("mode"), modeGrade);
            int rawScore = (int) Math.round(baseScore * gradeMul);
            int score = noScoreMode ? 0 : rawScore;
            ArknightsApplication.LOGGER.info("[rlv2] 结算算分 mode={} base={} grade={} 倍率={} score={}（战斗{} 击杀{} 节点{} 层{} 完美{} 通关{}）",
                    runMode, baseScore, modeGrade, String.format("%.2f", gradeMul), score,
                    scoreBattles, scoreKill, arrived, level, scorePerfect, success);


            if (recStat != null && recStat.getJSONObject("cntNodeByType") != null) {
                record.put("cntNodeByType", recStat.getJSONObject("cntNodeByType"));
            }

            // 局外：bp / monthMission / buff / bank / collect / record
            String settleTheme = game.getString("theme");
            JSONObject themeOuter = theme == null ? null : Rlv2Helper.outerTheme(userData, theme);
            int bpFrom = 0;
            int bpBeforeMission = 0;
            int bpAfterMission = 0;
            int bpTo = 0;
            int scoreFrom = 0;
            int scoreTo = 0;
            double bonusForHistory = 0.0;
            JSONObject missionResult = null;
            int missionToken = 0;
            if (themeOuter != null) {
                JSONObject bp = themeOuter.getJSONObject("bp");
                if (bp == null) {
                    bp = new JSONObject(true);
                    bp.put("point", 0);
                    bp.put("reward", new JSONObject(true));
                    themeOuter.put("bp", bp);
                }
                bpFrom = bp.getIntValue("point");
                double relicBonus = bpBonus(cur, theme == null ? "" : theme);
                int bpGain = (int) Math.round(score * (1.0 + relicBonus));
                bp.put("point", bpFrom + bpGain);

                // 先结算月度任务，使月度任务奖励的 BP 同步计入 pointOwned 与 outerSummary.missionBp
                bpBeforeMission = bp.getIntValue("point");
                missionResult = settleMonthMission(userData, settleTheme, record, level, 0);
                missionToken = missionResult.getIntValue("token");
                bpAfterMission = bp.getIntValue("point");
                bpTo = bpAfterMission;

                JSONObject buff = themeOuter.getJSONObject("buff");
                if (buff == null) {
                    buff = new JSONObject(true);
                    buff.put("pointOwned", 0);
                    buff.put("pointCost", 0);
                    buff.put("unlocked", new JSONObject(true));
                    buff.put("score", 0);
                    themeOuter.put("buff", buff);
                }
                // buff.score 累加本局得分；pointOwned 按主题规则换算（rogue_1 用 bp/10，其余 score/200）
                scoreFrom = buff.getIntValue("score");
                bonusForHistory = relicBonus;
                int scoreCap = rlv2ScoreCap(theme == null ? "" : theme);
                int scoreNext = scoreFrom + score;
                if (scoreCap > 0 && scoreNext > scoreCap) {
                    scoreNext = scoreCap;
                }
                buff.put("score", scoreNext);
                scoreTo = buff.getIntValue("score");
                buff.put("pointOwned", computePointOwned(theme == null ? "" : theme, bpTo, buff.getIntValue("score")));

                JSONObject rec = themeOuter.getJSONObject("record");
                if (rec == null) {
                    rec = new JSONObject(true);
                    themeOuter.put("record", rec);
                }
                rec.put("last", ArknightsApplication.getTimestamp());

                // 本局拿到的收藏品 → collect 里标记「已获得」
                JSONObject collect = themeOuter.getJSONObject("collect");
                if (collect != null && collect.getJSONObject("relic") != null) {
                    JSONObject owned = cur.getJSONObject("inventory").getJSONObject("relic");
                    JSONObject col = collect.getJSONObject("relic");
                    if (owned != null) {
                        for (String k : owned.keySet()) {
                            String id = owned.getJSONObject(k).getString("id");
                            JSONObject c = id == null ? null : col.getJSONObject(id);
                            if (c != null && c.getIntValue("state") < 1) {
                                c.put("state", 1);
                            }
                        }
                    }
                }

                // 跨局银行写回、难度/结局书/分队解锁、以及 14 项局内肉鸽蚀刻章计数持久化
                JSONObject curStatusEnd = cur.getJSONObject("status");
                if (curStatusEnd == null && player != null) {
                    curStatusEnd = player.getJSONObject("status");
                }
                if (curStatusEnd != null && curStatusEnd.containsKey("bankPut")) {
                    syncOuterBank(userData, theme, curStatusEnd.getIntValue("bankPut"), 0);
                }
                updateOuterProgressionOnSettle(themeOuter, theme, runMode, modeGrade, success,
                        toEnding, brief.getString("band"), record);
                accumulateOuterMedalCounts(themeOuter, cur, theme, runMode, arrived, level, record);
            } else {
                missionResult = settleMonthMission(userData, settleTheme, record, level, 0);
                missionToken = missionResult.getIntValue("token");
            }

            rl.put("current", Rlv2Helper.emptyCurrent());
            // 本局结束：清掉 roguelike_run 里的当前局记录
            com.hypergryph.arknights.core.dao.RogueRunDao.clear(account.getUid());

            JSONObject outerSummary = new JSONObject(true);
            JSONObject mission = new JSONObject(true);
            mission.put("before", missionResult.getJSONArray("before"));
            mission.put("after", missionResult.getJSONArray("after"));
            outerSummary.put("mission", mission);
            String[] bpKeys = {"missionBp", "relicBp", "totemBp", "fragmentBp", "copperBp", "scrapBp"};
            for (String k : bpKeys) {
                JSONObject o = new JSONObject(true);
                if ("missionBp".equals(k)) {
                    o.put("cnt", missionToken);
                    o.put("from", bpBeforeMission);
                    o.put("to", bpAfterMission);
                } else {
                    o.put("cnt", 0);
                    o.put("from", bpFrom);
                    o.put("to", bpTo);
                }
                outerSummary.put(k, o);
            }
            outerSummary.put("relicUnlock", new JSONArray());
            outerSummary.put("totemUnlock", new JSONArray());
            outerSummary.put("fragmentUnlock", new JSONArray());
            outerSummary.put("copperUnlock", new JSONArray());
            outerSummary.put("scrapUnlock", new JSONArray());
            outerSummary.put("gp", 0);
            // 官服 rogue_6 结算带 spOperatorInfo（特殊/助战干员的经验变化），无则空数组
            outerSummary.put("spOperatorInfo", new JSONArray());
            // 2026-12-20 特勤干员：结算前快照 mission，结算后推进 SPECIAL_OPERATOR 节点任务/特勤经验，差量补进 delta
            String preSOMission = userData.getJSONObject("mission") == null ? null
                    : userData.getJSONObject("mission").toJSONString();

            // 集成战略结算任务：soWeekTask_3（指定主题）与 soWeekTask_3_rogue6（任意主题）
            try {
                com.hypergryph.arknights.core.function.MissionHelper
                        .addProgressFiltered(userData, "Rlv2SettleGame", "0", null, 1);
                com.hypergryph.arknights.core.function.MissionHelper
                        .addProgressFiltered(userData, "Rlv2SettleGameTimes", "0", null, 1);
            } catch (Exception ignored) {
            }

            // ── 补齐结算字段 ──
            if (brief.getJSONObject("endProperty") != null) {
                JSONObject ep = brief.getJSONObject("endProperty");
                if (!ep.containsKey("vision")) {
                    ep.put("vision", 0);
                }
                if (!ep.containsKey("chaos")) {
                    ep.put("chaos", new JSONArray());
                }
            }
            if (!brief.containsKey("innerMissionProcess")) {
                JSONArray imp0 = new JSONArray();
                imp0.add(0);
                imp0.add(1);
                brief.put("innerMissionProcess", imp0);
            }
            if (!brief.containsKey("innerMissionProcessAddition")) {
                brief.put("innerMissionProcessAddition", new JSONObject(true));
            }
            JSONObject settleExtra = buildGiveUpSettleContent(cur, userData);
            JSONObject extraRec = settleExtra.getJSONObject("result") == null ? null
                    : settleExtra.getJSONObject("result").getJSONObject("record");
            if (extraRec != null) {
                for (String k : extraRec.keySet()) {
                    if (!record.containsKey(k)) {
                        record.put(k, extraRec.get(k));
                    }
                }
            }

            // game.score（官方结构：detail[7][2] / scoreFactor / score / buff / bp / gp / gpChange / accumulation）
            JSONObject scoreObj = new JSONObject(true);
            JSONArray detail = new JSONArray();
            for (int i = 0; i < 7; i++) {
                JSONArray pair = new JSONArray();
                pair.add(0);
                pair.add(0);
                detail.add(pair);
            }
            scoreObj.put("detail", detail);
            scoreObj.put("scoreFactor", bonusForHistory);
            scoreObj.put("score", score);
            scoreObj.put("buff", 1.0 + bonusForHistory);
            JSONObject bpObj = new JSONObject(true);
            bpObj.put("cnt", Math.max(0, bpTo - bpFrom));
            bpObj.put("from", bpFrom);
            bpObj.put("to", bpTo);
            scoreObj.put("bp", bpObj);
            scoreObj.put("gp", 0);
            JSONArray gpChange = new JSONArray();
            gpChange.add(scoreFrom);
            gpChange.add(scoreTo);
            scoreObj.put("gpChange", gpChange);
            JSONArray accumulation = new JSONArray();
            accumulation.add(scoreFrom);
            accumulation.add(scoreTo);
            scoreObj.put("accumulation", accumulation);

            // record.cntRecruitProfession：按队伍里干员的职业统计
            JSONObject cntProf = record.getJSONObject("cntRecruitProfession");
            if (cntProf == null || cntProf.isEmpty()) {
                JSONObject cp = new JSONObject(true);
                JSONArray tc = record.getJSONArray("troopChars");
                if (tc != null) {
                    for (int i = 0; i < tc.size(); i++) {
                        String cid = tc.getJSONObject(i).getString("charId");
                        String prof = charProfession(cid);
                        if (prof != null) {
                            cp.put(prof, cp.getIntValue(prof) + 1);
                        }
                    }
                }
                record.put("cntRecruitProfession", cp);
            }

            // game.challenge（Torappu.UI.RoguelikeTopic.GameSettleChallenge：before/complete/isHighScore/score/tasks/items）
            java.util.Map<String, String> challengeRewardSnap = snapshotRewardNodes(userData);
            // 特勤干员结算（官服 021-02）：spOperatorInfo + troop.chars[instId].exp/level + SPECIAL_OPERATOR 任务进度
            JSONObject soSettle = SpecialOperatorHelper.settleRlv2(userData,
                    settleTheme == null ? theme : settleTheme, score, record,
                    themeOuter, success, toEnding, modeGrade, runMode, brief.getString("band"));
            if (soSettle != null) {
                outerSummary.put("spOperatorInfo", soSettle.getJSONArray("spOperatorInfo"));
                ArknightsApplication.LOGGER.info("[rlv2] 特勤结算 theme={} score={} spOperatorInfo={}",
                        settleTheme, score, soSettle.getJSONArray("spOperatorInfo").toJSONString());
            }
            JSONObject challengeObj = settleChallengeGame(
                    userData, uid, themeOuter, settleTheme, runMode,
                    game.getString("predefined"), cur, record, brief, level, missedEnemies, rawScore);

            JSONObject gameOut = new JSONObject(true);
            gameOut.put("brief", brief);
            gameOut.put("record", record);
            gameOut.put("score", scoreObj);
            gameOut.put("challenge", challengeObj);
            JSONObject result = delta(rl.getJSONObject("current"));
            JSONObject modForMedal = result.getJSONObject("playerDataDelta") == null ? null
                    : result.getJSONObject("playerDataDelta").getJSONObject("modified");
            JSONArray medalPush = null;
            if (modForMedal != null) {
                mergeRewardSnapshotDiff(modForMedal, userData, challengeRewardSnap);
                // 特勤经验/节点任务/周常进度改了 mission；mission 不在 REWARD_SNAPSHOT_NODES 内，整节点补进 delta
                if (soSettle != null) {
                    JSONObject missionNow = userData.getJSONObject("mission");
                    if (missionNow != null && (preSOMission == null || !preSOMission.equals(missionNow.toJSONString()))) {
                        modForMedal.put("mission", missionNow);
                    }
                }
                // 官服 delta.modified.rlv2.outer.<theme> 带着局外结算（bp/buff/bank/mission/collect/record/challenge）
                JSONObject rlv2Mod = modForMedal.getJSONObject("rlv2");
                if (rlv2Mod != null && themeOuter != null && settleTheme != null && !settleTheme.isEmpty()) {
                    JSONObject outerDelta = new JSONObject(true);
                    JSONObject oneTheme = new JSONObject(true);
                    oneTheme.put("record", themeOuter.getJSONObject("record"));
                    oneTheme.put("bp", themeOuter.getJSONObject("bp"));
                    oneTheme.put("buff", themeOuter.getJSONObject("buff"));
                    oneTheme.put("bank", themeOuter.getJSONObject("bank"));
                    if (themeOuter.getJSONObject("mission") != null) {
                        oneTheme.put("mission", themeOuter.getJSONObject("mission"));
                    }
                    JSONObject collect = themeOuter.getJSONObject("collect");
                    if (collect != null) {
                        oneTheme.put("collect", collect);
                    }
                    oneTheme.put("challenge", themeOuter.getJSONObject("challenge"));
                    outerDelta.put(settleTheme, oneTheme);
                    rlv2Mod.put("outer", outerDelta);
                }
                // 官服 delta.modified 还带 troop.chars（局内招募干员把经验带回本体）
                if (!modForMedal.containsKey("troop")) {
                    JSONObject troopDelta = new JSONObject(true);
                    JSONObject charsDelta = new JSONObject(true);
                    JSONArray tcList = record.getJSONArray("troopChars");
                    if (tcList != null) {
                        for (int i = 0; i < tcList.size(); i++) {
                            JSONObject tc = tcList.getJSONObject(i);
                            String iid = tc.getString("instId");
                            if (iid == null) {
                                continue;
                            }
                            JSONObject ch = new JSONObject(true);
                            ch.put("exp", 0);
                            ch.put("level", tc.getIntValue("level"));
                            charsDelta.put(iid, ch);
                        }
                    }
                    troopDelta.put("chars", charsDelta);
                    modForMedal.put("troop", troopDelta);
                }
                // 实时同步肉鸽蚀刻章增量与 pushMessage
                medalPush = com.hypergryph.arknights.core.function.MedalHelper
                        .syncAndPutDelta(userData, modForMedal, (JSONArray) null);
                if (!modForMedal.containsKey("medal")) {
                    JSONObject medal = new JSONObject(true);
                    medal.put("medals", new JSONObject(true));
                    modForMedal.put("medal", medal);
                }
            }
            userDao.setUserData(uid, userData);
            result.put("game", gameOut);
            result.put("outer", outerSummary);
            if (medalPush != null && !medalPush.isEmpty()) {
                result.put("pushMessage", medalPush);
            }
            return result;
        }
    }

    /**
     * 初始化节点升级模块（萨米 rogue_4）。官服实测（B服 syncData）：
     *   module.nodeUpgrade = {"nodeTypeInfoMap":{
     *     "REST":{"tempUpgrade":"temp_update_3",
     *             "upgradeList":["node_update_1",...,"node_update_5"],
     *             "currUpgradeIndex":4}, ...}}
     * 开局 currUpgradeIndex 应为 -1（尚未升级）。
     */
    private static void seedNodeUpgradeModule(JSONObject cur, String theme) {
        JSONObject mods = themeModules(theme);
        JSONObject nu = mods == null ? null : mods.getJSONObject("nodeUpgrade");
        JSONObject map = nu == null ? null : nu.getJSONObject("nodeUpgradeDataMap");
        if (map == null) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject infoMap = new JSONObject(true);
        for (String nodeType : map.keySet()) {
            JSONObject def = map.getJSONObject(nodeType);
            JSONArray perm = def.getJSONArray("permItemList");
            JSONArray upgradeList = new JSONArray();
            if (perm != null) {
                for (int i = 0; i < perm.size(); i++) {
                    upgradeList.add(perm.getJSONObject(i).getString("upgradeId"));
                }
            }
            // 临时升级：官服每局从 tempItemList 里随机挑一个（实测 temp_update_2/5/9 与 temp_update_3/6/9 两种组合）
            JSONArray tempList = def.getJSONArray("tempItemList");
            String tempId = null;
            if (tempList != null && !tempList.isEmpty()) {
                tempId = tempList.getJSONObject(RANDOM.nextInt(tempList.size())).getString("upgradeId");
            }
            JSONObject info = new JSONObject(true);
            info.put("tempUpgrade", tempId);
            info.put("upgradeList", upgradeList);
            info.put("currUpgradeIndex", -1);
            infoMap.put(nodeType, info);
        }
        JSONObject nodeUpgrade = new JSONObject(true);
        nodeUpgrade.put("nodeTypeInfoMap", infoMap);
        module.put("nodeUpgrade", nodeUpgrade);
    }

    /**
     * 初始化灯火值（水月 sanCheck）。官方抓包：createGame 后
     *   module.san = {"sanity":100}，每次战斗结算 -5，事件可能大幅扣（实测 -30）。
     */
    private static void seedSanModule(JSONObject cur, String theme) {
        JSONObject mods = themeModules(theme);
        if (mods == null || mods.getJSONObject("sanCheck") == null) {
            return;
        }
        JSONObject module = cur.getJSONObject("module");
        if (module == null) {
            module = new JSONObject(true);
            cur.put("module", module);
        }
        JSONObject san = new JSONObject(true);
        san.put("sanity", 100);
        module.put("san", san);
    }

    /** 扣灯火值（下限 0），并返回新值 */
    private static int decreaseSanity(JSONObject cur, int amount) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject san = module == null ? null : module.getJSONObject("san");
        if (san == null) {
            return -1;
        }
        int v = Math.max(0, san.getIntValue("sanity") - amount);
        san.put("sanity", v);
        return v;
    }

    /**
     * 从选项描述里解析灯火（san）增减。官方表里没有数值字段，只有文案：
     *   「获得15灯火」「获得5灯火」「获得40灯火」「获得10灯火」
     *   「消耗10灯火，获得招募券」「消耗20灯火，获得5希望」
     * 返回正负增量；无相关文案返回 0。
     */
    private static int parseLampDelta(String raw) {
        if (raw == null) {
            return 0;
        }
        // 表里的文案带标记，例：消耗<@ro2.lost>20</>灯火 / 获得<@ro2.get>15</>灯火
        String text = raw.replaceAll("<[^>]*>", "");
        java.util.regex.Matcher gain = java.util.regex.Pattern
                .compile("获得\\s*(\\d+)\\s*灯火").matcher(text);
        if (gain.find()) {
            return Integer.parseInt(gain.group(1));
        }
        java.util.regex.Matcher cost = java.util.regex.Pattern
                .compile("消耗\\s*(\\d+)\\s*灯火").matcher(text);
        if (cost.find()) {
            return -Integer.parseInt(cost.group(1));
        }
        return 0;
    }

    /** 是否「获得启示」类选项（表里只有 choice_ro2_liar2_4 一处文案） */
    private static boolean grantsInspiration(String title, String desc) {
        String all = (title == null ? "" : title) + (desc == null ? "" : desc);
        return all.contains("获得启示") || all.contains("获得一个启示");
    }

    /**
     * 授予一个启示。灯火明亮（sanity >= 50）给「+」强化版（virtue_8..14），
     * 否则给基础版（virtue_1..7）。这个分档是推断：官方文案说「明亮的灯火会引导你获得强大的启示」。
     */
    private static String grantInspiration(JSONObject cur, String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject pool = details == null ? null : details.getJSONObject("squadBuffData");
        if (pool == null) {
            return null;
        }
        JSONObject buff = cur.getJSONObject("buff");
        if (buff == null) {
            buff = new JSONObject(true);
            buff.put("tmpHP", 0);
            buff.put("capsule", null);
            buff.put("squadBuff", new JSONArray());
            cur.put("buff", buff);
        }
        JSONArray owned = buff.getJSONArray("squadBuff");
        if (owned == null) {
            owned = new JSONArray();
            buff.put("squadBuff", owned);
        }
        java.util.Set<String> have = new java.util.HashSet<>();
        for (int i = 0; i < owned.size(); i++) {
            JSONObject one = owned.getJSONObject(i);
            if (one != null && one.getString("buffId") != null) {
                have.add(one.getString("buffId"));
            }
        }
        int sanity = currentSanity(cur);
        boolean plus = sanity < 0 || sanity >= 50;
        java.util.List<String> candidates = new java.util.ArrayList<>();
        for (String k : pool.keySet()) {
            if (have.contains(k)) {
                continue;
            }
            int idx = k.lastIndexOf('_');
            int num = 0;
            try {
                num = Integer.parseInt(k.substring(idx + 1));
            } catch (Exception ignored) {
            }
            boolean isPlus = num >= 8;
            if (isPlus == plus) {
                candidates.add(k);
            }
        }
        if (candidates.isEmpty()) {
            for (String k : pool.keySet()) {
                if (!have.contains(k)) {
                    candidates.add(k);
                }
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        String pick = candidates.get(RANDOM.nextInt(candidates.size()));
        JSONObject entry = new JSONObject(true);
        entry.put("buffId", pick);
        owned.add(entry);
        ArknightsApplication.LOGGER.info("[rlv2] 获得启示 {}（灯火={}，共 {} 个）", pick, sanity, owned.size());
        return pick;
    }

    /** 当前灯火值（无该模块返回 -1） */
    private static int currentSanity(JSONObject cur) {
        JSONObject module = cur.getJSONObject("module");
        JSONObject san = module == null ? null : module.getJSONObject("san");
        return san == null ? -1 : san.getIntValue("sanity");

}    /**
     * 按灯火值选掷骰组：取 sanRanges 里第一个 sanity >= sanMax 的档位。
     * 表：modules.<theme>.sanCheck.sanRanges = [{sanMax,diceGroupId,description,...}]
     */
    private static String diceGroupBySanity(JSONObject cur, String theme) {
        int sanity = currentSanity(cur);
        if (sanity < 0) {
            return null;
        }
        JSONObject mods = themeModules(theme);
        JSONObject sanCheck = mods == null ? null : mods.getJSONObject("sanCheck");
        com.alibaba.fastjson.JSONArray ranges = sanCheck == null ? null : sanCheck.getJSONArray("sanRanges");
        if (ranges == null) {
            return null;
        }
        for (int i = 0; i < ranges.size(); i++) {
            JSONObject r = ranges.getJSONObject(i);
            if (sanity >= r.getIntValue("sanMax")) {
                return r.getString("diceGroupId");
            }
        }
        return null;
    }

    // ─────────────────── 深入调查（CHALLENGE）结算、18 类任务判定、首通领奖与解锁链 ───────────────────

    private static JSONObject settleChallengeGame(JSONObject userData, long uid, JSONObject themeOuter,
                                                  String theme, String runMode, String predefinedId,
                                                  JSONObject cur, JSONObject record, JSONObject brief,
                                                  int level, int missedEnemies, int rawScore) {
        JSONObject challengeObj = new JSONObject(true);
        JSONArray grantedItems = new JSONArray();
        JSONArray taskStatuses = new JSONArray();
        challengeObj.put("before", false);
        challengeObj.put("complete", false);
        challengeObj.put("isHighScore", false);
        challengeObj.put("score", 0);
        challengeObj.put("tasks", taskStatuses);
        challengeObj.put("items", grantedItems);

        if (!"CHALLENGE".equals(runMode) || predefinedId == null || predefinedId.isEmpty() || theme == null) {
            return challengeObj;
        }
        JSONObject details = themeDetails(theme);
        JSONObject challenges = details == null ? null : details.getJSONObject("challenges");
        JSONObject challengeDef = challenges == null ? null : challenges.getJSONObject(predefinedId);
        if (challengeDef == null) {
            ArknightsApplication.LOGGER.warn("[rlv2] 深入调查未找到定义 theme={} predefinedId={}", theme, predefinedId);
            return challengeObj;
        }

        // 确保 outer.<theme>.challenge 存档节点完整
        JSONObject challengeOuter = null;
        if (themeOuter != null) {
            challengeOuter = themeOuter.getJSONObject("challenge");
            if (challengeOuter == null) {
                challengeOuter = new JSONObject(true);
                themeOuter.put("challenge", challengeOuter);
            }
            if (challengeOuter.getJSONObject("reward") == null) {
                challengeOuter.put("reward", new JSONObject(true));
            }
            if (challengeOuter.getJSONObject("grade") == null) {
                challengeOuter.put("grade", new JSONObject(true));
            }
            if (challengeOuter.getJSONObject("collect") == null) {
                challengeOuter.put("collect", new JSONObject(true));
            }
            if (challengeOuter.getJSONObject("highScore") == null) {
                challengeOuter.put("highScore", new JSONObject(true));
            }
        }
        JSONObject gradeMap = challengeOuter == null ? null : challengeOuter.getJSONObject("grade");
        JSONObject rewardMap = challengeOuter == null ? null : challengeOuter.getJSONObject("reward");
        JSONObject highScoreMap = challengeOuter == null ? null : challengeOuter.getJSONObject("highScore");

        boolean beforeComplete = gradeMap != null && "COMPLETE".equals(gradeMap.getString(predefinedId));
        JSONObject taskDefs = challengeDef.getJSONObject("challengeTasks");
        JSONObject innerAddition = brief == null ? null : brief.getJSONObject("innerMissionProcessAddition");
        boolean allDone = taskDefs != null && !taskDefs.isEmpty();
        if (taskDefs != null) {
            for (String taskId : taskDefs.keySet()) {
                JSONObject taskDef = taskDefs.getJSONObject(taskId);
                int[] prog = evaluateChallengeTask(taskDef, cur, record, brief, level, missedEnemies);
                int curVal = prog[0];
                int target = Math.max(1, prog[1]);
                if (curVal < target) {
                    allDone = false;
                }
                JSONObject t = new JSONObject(true);
                t.put("taskId", taskId);
                JSONArray pr = new JSONArray();
                pr.add(Math.min(curVal, target));
                pr.add(target);
                t.put("progress", pr);
                taskStatuses.add(t);
                if (innerAddition != null) {
                    JSONArray ip = new JSONArray();
                    ip.add(Math.min(curVal, target));
                    ip.add(target);
                    innerAddition.put(taskId, ip);
                }
            }
        }

        int challengeScore = Math.max(0, rawScore);
        int oldHigh = highScoreMap == null ? 0 : highScoreMap.getIntValue(predefinedId);
        boolean isHighScore = challengeScore > oldHigh;
        if (highScoreMap != null && isHighScore) {
            highScoreMap.put(predefinedId, challengeScore);
        }

        if (allDone && challengeOuter != null) {
            gradeMap.put(predefinedId, "COMPLETE");
            if (!rewardMap.containsKey(predefinedId)) {
                JSONArray rewards = challengeDef.getJSONArray("rewards");
                if (rewards != null) {
                    for (int i = 0; i < rewards.size(); i++) {
                        JSONObject rw = rewards.getJSONObject(i);
                        if (rw == null) {
                            continue;
                        }
                        grantRewardItemViaProcessArray(userData, uid, i,
                                rw.getString("type"), rw.getString("id"), rw.getIntValue("count"), grantedItems);
                    }
                }
                rewardMap.put(predefinedId, 1);
                ArknightsApplication.LOGGER.info("[rlv2] 深入调查 {} 首通完成，发放 {} 项奖励",
                        predefinedId, grantedItems.size());
            }
            unlockNextChallenges(challengeOuter, theme);
        }

        challengeObj.put("before", beforeComplete);
        challengeObj.put("complete", allDone);
        challengeObj.put("isHighScore", isHighScore);
        challengeObj.put("score", challengeScore);
        return challengeObj;
    }

    private static int[] evaluateChallengeTask(JSONObject taskDef, JSONObject cur, JSONObject record,
                                               JSONObject brief, int level, int missedEnemies) {
        if (taskDef == null) {
            return new int[]{0, 1};
        }
        String cc = taskDef.getString("completionClass");
        JSONArray params = taskDef.getJSONArray("completionParams");
        String p0 = params != null && params.size() > 0 ? params.getString(0) : "1";
        String p1 = params != null && params.size() > 1 ? params.getString(1) : null;
        String p2 = params != null && params.size() > 2 ? params.getString(2) : null;
        String p3 = params != null && params.size() > 3 ? params.getString(3) : null;
        int target = Math.max(1, intOrDefault(p0, 1));
        if (cc == null) {
            return new int[]{0, target};
        }
        int val = 0;
        switch (cc) {
            case "NODE_ENTER": {
                JSONObject byType = record.getJSONObject("cntNodeByType");
                if (byType != null && p1 != null) {
                    for (String t : p1.split(",")) {
                        val += byType.getIntValue(t.trim());
                    }
                }
                break;
            }
            case "ZONE_ENTER":
                val = level;
                break;
            case "CERTAIN_ZONE_ENTER": {
                JSONObject entered = record.getJSONObject("cntZoneEntered");
                if (p1 != null) {
                    if (entered != null && entered.getIntValue(p1.trim()) > 0) {
                        val = 1;
                    } else if (p1.startsWith("zone_")) {
                        int needFloor = intOrDefault(p1.substring("zone_".length()), 99);
                        val = level >= needFloor ? 1 : 0;
                    }
                }
                break;
            }
            case "ITEM_COST": {
                if ("GOLD".equals(p1)) {
                    val = record.getIntValue("cntUseGold");
                } else if ("KEY_POINT".equals(p1)) {
                    val = record.getIntValue("cntUseKey");
                } else if ("DICE_POINT".equals(p1)) {
                    val = record.getIntValue("cntUseDice");
                } else if ("HP".equals(p1)) {
                    val = record.getIntValue("cntUseHp");
                } else {
                    val = record.getIntValue("cntUseItem");
                }
                break;
            }
            case "ITEM_GET": {
                if ("POPULATION".equals(p1)) {
                    val = record.getIntValue("cntGainPopulation");
                } else if ("RELIC".equals(p1)) {
                    val = Math.max(0, record.getIntValue("cntGainRelic") - record.getIntValue("cntInitRelic"));
                } else if ("GOLD".equals(p1)) {
                    val = record.getIntValue("cntGainGold");
                } else {
                    val = record.getIntValue("cntGainItem");
                }
                break;
            }
            case "CHAR_RECRUIT": {
                JSONObject byProf = record.getJSONObject("cntRecruitProfession");
                if (byProf != null && p1 != null) {
                    for (String prof : p1.split(",")) {
                        val += byProf.getIntValue(prof.trim());
                    }
                }
                break;
            }
            case "CHAR_RECRUIT_RARITY": {
                JSONObject byRarity = record.getJSONObject("cntRecruitRarity");
                if (p1 != null) {
                    java.util.Set<String> want = new java.util.HashSet<>();
                    for (String r : p1.split(",")) {
                        want.add(r.trim());
                    }
                    if (byRarity != null && !byRarity.isEmpty()) {
                        for (String r : want) {
                            val += byRarity.getIntValue(r);
                        }
                    } else if (cur != null && cur.getJSONObject("troop") != null
                            && cur.getJSONObject("troop").getJSONObject("chars") != null) {
                        JSONObject chars = cur.getJSONObject("troop").getJSONObject("chars");
                        for (String k : chars.keySet()) {
                            JSONObject c = chars.getJSONObject(k);
                            int rIdx = c == null ? -1 : charRarityIndex(c.getString("charId"));
                            if (rIdx >= 0 && want.contains(String.valueOf(rIdx))) {
                                val++;
                            }
                        }
                    }
                }
                break;
            }
            case "ENEMY_ESCAPE":
                val = missedEnemies;
                break;
            case "ENDING_PASS": {
                boolean ok = brief != null && brief.getIntValue("success") == 1;
                if (ok) {
                    String ending = brief.getString("ending");
                    if (p1 == null || p1.isEmpty() || ending == null || ending.isEmpty()) {
                        val = 1;
                    } else {
                        for (String e : p1.split(",")) {
                            if (ending.equals(e.trim())) {
                                val = 1;
                                break;
                            }
                        }
                    }
                }
                break;
            }
            case "ENDING_PROFESSION_PASS": {
                boolean ok = brief != null && brief.getIntValue("success") == 1;
                if (ok) {
                    boolean endingMatch = true;
                    String ending = brief.getString("ending");
                    if (p1 != null && !p1.isEmpty() && ending != null && !ending.isEmpty()) {
                        endingMatch = false;
                        for (String e : p1.split(",")) {
                            if (ending.equals(e.trim())) {
                                endingMatch = true;
                                break;
                            }
                        }
                    }
                    if (endingMatch && p2 != null) {
                        int needCnt = Math.max(1, intOrDefault(p3, 1));
                        int haveProf = 0;
                        if (cur != null && cur.getJSONObject("troop") != null
                                && cur.getJSONObject("troop").getJSONObject("chars") != null) {
                            JSONObject chars = cur.getJSONObject("troop").getJSONObject("chars");
                            for (String k : chars.keySet()) {
                                JSONObject c = chars.getJSONObject(k);
                                String prof = c == null ? null : charProfession(c.getString("charId"));
                                if (p2.trim().equals(prof)) {
                                    haveProf++;
                                }
                            }
                        }
                        if (haveProf >= needCnt) {
                            val = 1;
                        }
                    }
                }
                break;
            }
            case "LEVEL_REACH": {
                JSONObject prop = cur == null || cur.getJSONObject("player") == null ? null
                        : cur.getJSONObject("player").getJSONObject("property");
                val = prop == null ? 1 : prop.getIntValue("level");
                break;
            }
            case "VISION_REACH": {
                int needVision = Math.max(1, intOrDefault(p1, 1));
                int visionVal = 0;
                JSONObject mod = cur == null ? null : cur.getJSONObject("module");
                JSONObject vis = mod == null ? null : mod.getJSONObject("vision");
                if (vis != null) {
                    visionVal = vis.getIntValue("value");
                }
                val = visionVal >= needVision ? 1 : 0;
                break;
            }
            case "ENEMY_KILL":
                val = record.getIntValue("cntKillEnemy");
                break;
            case "TOTEM_USE":
                val = record.getIntValue("cntUseTotem");
                break;
            case "BATTLE_STATE":
                val = record.getIntValue("cntPerfectBattle");
                break;
            case "CERTAIN_ENEMY_KILL": {
                JSONObject byEnemy = record.getJSONObject("cntKillByEnemy");
                if (byEnemy != null && p1 != null) {
                    for (String eid : p1.split(",")) {
                        val += byEnemy.getIntValue(eid.trim());
                    }
                }
                break;
            }
            case "ENEMY_KILL_EXCLUDE": {
                int totalKill = record.getIntValue("cntKillEnemy");
                int excluded = 0;
                JSONObject byEnemy = record.getJSONObject("cntKillByEnemy");
                if (byEnemy != null && p1 != null) {
                    for (String eid : p1.split(",")) {
                        excluded += byEnemy.getIntValue(eid.trim());
                    }
                }
                val = Math.max(0, totalKill - excluded);
                break;
            }
            case "SPZONE_NODE_UNLOCK":
                val = Math.max(record.getIntValue("cntSpZoneNodeUnlock"), record.getIntValue("cntArrivedNode"));
                break;
            default:
                val = 0;
                break;
        }
        return new int[]{Math.max(0, val), target};
    }

    private static void unlockNextChallenges(JSONObject challengeOuter, String theme) {
        if (challengeOuter == null || theme == null) {
            return;
        }
        JSONObject details = themeDetails(theme);
        JSONObject challenges = details == null ? null : details.getJSONObject("challenges");
        JSONObject grade = challengeOuter.getJSONObject("grade");
        if (challenges == null || grade == null) {
            return;
        }
        java.util.Map<String, String> nameToCid = new java.util.HashMap<>();
        java.util.Map<String, Integer> groupCompleted = new java.util.HashMap<>();
        for (String cid : challenges.keySet()) {
            JSONObject c = challenges.getJSONObject(cid);
            if (c == null) {
                continue;
            }
            String cName = c.getString("challengeName");
            if (cName != null && !cName.isEmpty()) {
                nameToCid.put(cName, cid);
            }
            String gName = c.getString("challengeGroupName");
            if (gName != null && !gName.isEmpty() && "COMPLETE".equals(grade.getString(cid))) {
                groupCompleted.put(gName, groupCompleted.getOrDefault(gName, 0) + 1);
            }
        }
        for (String cid : challenges.keySet()) {
            String curState = grade.getString(cid);
            if ("COMPLETE".equals(curState) || "UNLOCKED".equals(curState)) {
                continue;
            }
            JSONObject c = challenges.getJSONObject(cid);
            if (c == null) {
                continue;
            }
            String desc = c.getString("challengeUnlockDesc");
            if (desc == null || desc.isEmpty()) {
                grade.put(cid, "UNLOCKED");
                continue;
            }
            int lt = desc.indexOf('<');
            int gt = desc.indexOf('>', lt + 1);
            if (lt >= 0 && gt > lt + 1) {
                String ref = desc.substring(lt + 1, gt);
                String preCid = nameToCid.get(ref);
                if (preCid != null) {
                    if ("COMPLETE".equals(grade.getString(preCid))) {
                        grade.put(cid, "UNLOCKED");
                        ArknightsApplication.LOGGER.info("[rlv2] 深入调查自动解锁 {}（前置 {} 已完成）", cid, preCid);
                    }
                } else if (groupCompleted.containsKey(ref)) {
                    int need = (desc.contains("三个") || desc.contains("3")) ? 3 : 1;
                    if (groupCompleted.get(ref) >= need) {
                        grade.put(cid, "UNLOCKED");
                        ArknightsApplication.LOGGER.info("[rlv2] 深入调查自动解锁 {}（前置组 {} 完成 {} >= {}）",
                                cid, ref, groupCompleted.get(ref), need);
                    }
                }
            }
        }
    }

    // ─────────────────── 全 6 代 26 结局统一引擎与 Boss 关池分配 ───────────────────

    private static java.util.Set<String> ownedRunRelics(JSONObject cur) {
        java.util.Set<String> have = new java.util.HashSet<>();
        if (cur == null) {
            return have;
        }
        JSONObject inv = cur.getJSONObject("inventory");
        JSONObject relic = inv == null ? null : inv.getJSONObject("relic");
        if (relic != null) {
            for (String k : relic.keySet()) {
                JSONObject r = relic.getJSONObject(k);
                String id = r == null ? null : r.getString("id");
                if (id != null && !id.isEmpty()) {
                    have.add(id);
                }
            }
        }
        JSONObject rec = cur.getJSONObject("record");
        if (rec != null) {
            Object rl = rec.get("relicList");
            if (rl instanceof JSONArray) {
                JSONArray arr = (JSONArray) rl;
                for (int i = 0; i < arr.size(); i++) {
                    Object o = arr.get(i);
                    if (o instanceof JSONObject) {
                        String id = ((JSONObject) o).getString("id");
                        if (id != null) {
                            have.add(id);
                        }
                    } else if (o instanceof String) {
                        have.add((String) o);
                    }
                }
            } else if (rl instanceof JSONObject) {
                JSONObject obj = (JSONObject) rl;
                for (String k : obj.keySet()) {
                    JSONObject one = obj.getJSONObject(k);
                    String id = one == null ? null : one.getString("id");
                    if (id != null) {
                        have.add(id);
                    }
                }
            }
            JSONArray feats = rec.getJSONArray("endingFeatures");
            if (feats != null) {
                for (int i = 0; i < feats.size(); i++) {
                    String f = feats.getString(i);
                    if (f != null) {
                        have.add(f);
                    }
                }
            }
        }
        return have;
    }

    private static boolean hasAnyPrefix(java.util.Set<String> have, String... prefixes) {
        for (String id : have) {
            for (String p : prefixes) {
                if (id.equals(p) || id.startsWith(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isEndingTriggerRelic(String relicId) {
        if (relicId == null || relicId.isEmpty()) {
            return false;
        }
        return relicId.contains("_relic_final_")
                || relicId.contains("_relic_boss_")
                || relicId.contains("_feature_ending_")
                || relicId.contains("_end_2_change")
                || "rogue_1_relic_m16".equals(relicId)
                || "rogue_1_relic_m21".equals(relicId)
                || "rogue_1_relic_n02".equals(relicId)
                || "rogue_2_relic_grace_88".equals(relicId)
                || "rogue_2_relic_grace_89".equals(relicId)
                || "rogue_2_relic_grace_90".equals(relicId)
                || "rogue_2_relic_curse_8".equals(relicId);
    }

    private static int targetMaxFloorForTheme(JSONObject cur, String theme) {
        if (theme == null) {
            return 5;
        }
        java.util.Set<String> have = ownedRunRelics(cur);
        JSONObject eflags = endingFlags(cur);
        switch (theme) {
            case "rogue_1":
                // 常规 5 层；初幕(n02) 或 恍悟(m21) 通过第5层后进入隐藏第6层 渴欲大厅
                if (have.contains("rogue_1_relic_n02") || have.contains("rogue_1_relic_m21")) {
                    return 6;
                }
                return 5;
            case "rogue_2":
                // 常规 5 层；深蓝之心(curse_8→ED3) 或 决心/观望/犹疑(grace_88/89/90→ED4) 通过第5层后进入第6层 幽海丛林(zone_6)
                if (have.contains("rogue_2_relic_curse_8")
                        || have.contains("rogue_2_relic_grace_88") || have.contains("rogue_2_relic_grace_89")
                        || have.contains("rogue_2_relic_grace_90")
                        || eflags.getBooleanValue("ro2_end3") || eflags.getBooleanValue("ro2_end4")) {
                    return 6;
                }
                return 5;
            case "rogue_3":
                // 无垠赠礼(boss_2)→第6层 远见之构；维度流质(boss_4b)→第7层 永恒之尘（第5层可直接进7；第6层拿到则6→7）
                // 注意：路网(boss_2b)/视界邀约(boss_4a) 不是进入层门票，只是前置/结局2机制物
                if (have.contains("rogue_3_relic_boss_4b")) {
                    return 7;
                }
                if (have.contains("rogue_3_relic_boss_2")) {
                    return 6;
                }
                return 5;
            case "rogue_4":
                // 时与光(final_4)→第6层 辉光天顶；阿纳萨羯磨(final_6)→第7层 逍遥兰若；
                // 无终之钥(final_11)→通过当前最终层后进第8层 无终安息
                // 先知长角(final_2)/片瓣(final_5)/终结的*(final_8/9/10) 不单独开层
                if (have.contains("rogue_4_relic_final_11")) {
                    return 8;
                }
                if (have.contains("rogue_4_relic_final_6")) {
                    return 7;
                }
                if (have.contains("rogue_4_relic_final_4")) {
                    return 6;
                }
                return 5;
            case "rogue_5":
                // 云与漆(final_1)→第6层 始末陵；无墨长卷(final_6)→第7层 明灭顶；
                // 追忆仪(final_7 / feature_ending_5* / ro5_end5)→通过当前最终层后进第8层 来去处
                if (hasAnyPrefix(have, "rogue_5_feature_ending_5") || eflags.getBooleanValue("ro5_end5")
                        || have.contains("rogue_5_relic_final_7")) {
                    return 8;
                }
                if (have.contains("rogue_5_relic_final_6")) {
                    return 7;
                }
                if (have.contains("rogue_5_relic_final_1")) {
                    return 6;
                }
                return 5;
            case "rogue_6":
                if (have.contains("rogue_6_relic_final_7") || have.contains("rogue_6_relic_final_8")
                        || eflags.getBooleanValue("prayer")) {
                    return 7;
                }
                if (have.contains("rogue_6_relic_final_3")) {
                    return 6;
                }
                return 5;
            default:
                int official = com.hypergryph.arknights.core.function.RogueMapGen.officialZoneCount(theme);
                return official > 0 ? Math.min(official, 5) : 5;
        }
    }

    private static String resolveEndingAllThemes(JSONObject cur, String theme, int level, String fallback) {
        if (theme == null) {
            return fallback != null && !fallback.isEmpty() ? fallback : "ro_ending_1";
        }
        java.util.Set<String> have = ownedRunRelics(cur);
        JSONObject eflags = endingFlags(cur);
        switch (theme) {
            case "rogue_1":
                // 初幕(n02)→ED4 沉默之章（再启新篇）；恍悟(m21)→ED3 盛大揭幕（诸事不顺）；
                // 残破的玩偶(m16)→ED2 滑稽喜剧（第5层别无所求）
                if (have.contains("rogue_1_relic_n02")) return "ro_ending_4";
                if (have.contains("rogue_1_relic_m21")) return "ro_ending_3";
                if (have.contains("rogue_1_relic_m16")) return "ro_ending_2";
                return "ro_ending_1";
            case "rogue_2":
                // “决心”/“观望”/“犹疑”(grace_88/89/90)→ED4 如星空般深蓝（第5层人之光辉→第6层幽海丛林）
                // 深蓝之心(curse_8)→ED3 息潮的代价（第5层大群所向→第6层）
                // 海潮的气息(grace_83)/骑士线→ED2 静谧时代（第5层命运的宠儿，仍在第5层结束）
                if (eflags.getBooleanValue("ro2_end4") || have.contains("rogue_2_relic_grace_88")
                        || have.contains("rogue_2_relic_grace_89") || have.contains("rogue_2_relic_grace_90")) return "ro2_ending_4";
                if (have.contains("rogue_2_relic_curse_8") || eflags.getBooleanValue("ro2_end3")) return "ro2_ending_3";
                if (have.contains("rogue_2_relic_grace_83") || eflags.getBooleanValue("ro2_end2")
                        || have.contains("rogue_2_relic_grace_84")) return "ro2_ending_2";
                return "ro2_ending_1";
            case "rogue_3":
                // 维度流质(boss_4b)→ED4 终始（永恒之尘）；无垠赠礼(boss_2)→ED3 自深处的一瞥（远见之构）；
                // 树痕之盔(boss_1)→ED2 直至冬夜降临（第5层萨米之熵，仍在第5层结束）
                if (have.contains("rogue_3_relic_boss_4b")) return "ro3_ending_4";
                if (have.contains("rogue_3_relic_boss_2")) return "ro3_ending_3";
                if (have.contains("rogue_3_relic_boss_1") || hasAnyPrefix(have, "rogue_3_feature_ending_2")) return "ro3_ending_2";
                return "ro3_ending_1";
            case "rogue_4":
                // 无终之钥(final_11)→ED5 无瑕之日（无终安息）；
                // 阿纳萨羯磨(final_6)→ED4 遁入阇那（逍遥兰若）；时与光(final_4)→ED3 天使之城（辉光天顶）；
                // 巴别塔誓言(final_1)/尾页报出魔王名讳(feature_ending_2)→ED2 双王记（第5层朝谒，仍在第5层结束）
                if (have.contains("rogue_4_relic_final_11") || have.contains("rogue_4_relic_final_8")
                        || have.contains("rogue_4_relic_final_9") || have.contains("rogue_4_relic_final_10")) return "ro4_ending_5";
                if (have.contains("rogue_4_relic_final_6")) return "ro4_ending_4";
                if (have.contains("rogue_4_relic_final_4")) return "ro4_ending_3";
                if (have.contains("rogue_4_relic_final_1") || hasAnyPrefix(have, "rogue_4_feature_ending_2")) return "ro4_ending_2";
                return "ro4_ending_1";
            case "rogue_5":
                // 追忆仪(final_7 / feature_ending_5*)→ED5 落子无悔（来去处）；
                // 无墨长卷(final_6)→ED4 无中生有（明灭顶）；云与漆(final_1)→ED3 黑白入玄（始末陵）；
                // 隐蝶墨(final_3)/奉碑行仪(feature_ending_2)→ED2 长卷留痕（第5层昔字如烟，仍在第5层结束）
                if (have.contains("rogue_5_relic_final_7") || hasAnyPrefix(have, "rogue_5_feature_ending_5")
                        || eflags.getBooleanValue("ro5_end5")) return "ro5_ending_5";
                if (have.contains("rogue_5_relic_final_6")) return "ro5_ending_4";
                if (have.contains("rogue_5_relic_final_1")) return "ro5_ending_3";
                if (have.contains("rogue_5_relic_final_3") || hasAnyPrefix(have, "rogue_5_feature_ending_2")) return "ro5_ending_2";
                return "ro5_ending_1";
            case "rogue_6":
                if (have.contains("rogue_6_relic_final_7") || have.contains("rogue_6_relic_final_8")
                        || eflags.getBooleanValue("prayer")) return "ro6_ending_4";
                if (have.contains("rogue_6_relic_final_3")) return "ro6_ending_3";
                if (have.contains("rogue_6_relic_final_1") && have.contains("rogue_6_relic_final_2")) return "ro6_ending_2";
                return "ro6_ending_1";
            default:
                return fallback != null && !fallback.isEmpty() ? fallback : defaultEnding(theme);
        }
    }

    private static boolean isEnding2Active(JSONObject cur, String theme) {
        java.util.Set<String> have = ownedRunRelics(cur);
        switch (theme == null ? "" : theme) {
            case "rogue_1": return have.contains("rogue_1_relic_m16");
            case "rogue_2": return have.contains("rogue_2_relic_grace_88") || have.contains("rogue_2_relic_grace_89") || have.contains("rogue_2_relic_grace_90");
            case "rogue_3": return have.contains("rogue_3_relic_boss_1") || hasAnyPrefix(have, "rogue_3_feature_ending_2");
            case "rogue_4": return have.contains("rogue_4_relic_final_1") || hasAnyPrefix(have, "rogue_4_feature_ending_2");
            case "rogue_5": return have.contains("rogue_5_relic_final_4") || hasAnyPrefix(have, "rogue_5_feature_ending_2");
            case "rogue_6": return have.contains("rogue_6_relic_final_1") && have.contains("rogue_6_relic_final_2");
            default: return false;
        }
    }

    private static String pickFirstExistingStage(JSONObject stages, String nodeKey, String... candidates) {
        java.util.List<String> exact = new java.util.ArrayList<>();
        for (String c : candidates) {
            if (stages.containsKey(c)) {
                exact.add(c);
            } else {
                for (String k : stages.keySet()) {
                    if (k.startsWith(c)) {
                        exact.add(k);
                    }
                }
            }
        }
        if (exact.isEmpty()) {
            return null;
        }
        java.util.Collections.sort(exact);
        int h = nodeKey == null ? 0 : Math.abs(nodeKey.hashCode());
        return exact.get(h % exact.size());
    }

    private static String pickBossStageForFloor(JSONObject cur, String theme, int floor,
                                                JSONObject stages, String nodeKey, boolean isSavage) {
        if (stages == null || theme == null) {
            return null;
        }
        // r6 结局2 高难分支（持祭日之契选「等等，这东西不太对劲」）：L5 首领改用【失恒常量】ro6_b_5_b
        if ("rogue_6".equals(theme) && floor == 5 && cur.getJSONObject("record") != null
                && cur.getJSONObject("record").getBooleanValue("_r6HardBoss")
                && stages.containsKey("ro6_b_5_b")) {
            return "ro6_b_5_b";
        }
        String prefix = themePrefix(theme);
        java.util.Set<String> have = ownedRunRelics(cur);
        JSONObject eflags = endingFlags(cur);
        boolean end2 = isEnding2Active(cur, theme);

        if (isSavage && "rogue_6".equals(theme) && floor >= 6) {
            // 第Ⅵ层出口（BATTLE_SAVAGE 位）是结局最终首领：疾/旧日重燃→熄日 ro6_b_7 / 熄日强化 b_7_b；
            // 其余（怦然信标/结局3）→ 畸症 ro6_b_6
            boolean ed4 = have.contains("rogue_6_relic_final_7") || have.contains("rogue_6_relic_final_8");
            String[] bPool = ed4 ? new String[]{"ro6_b_7", "ro6_b_7_b"} : new String[]{"ro6_b_6", "ro6_b_5_b"};
            for (String cand : bPool) {
                if (stages.containsKey(cand)) {
                    return cand;
                }
            }
        }
        if (isSavage && "rogue_6".equals(theme)) {
            // “居民”据点关卡 = ro6_t_10 枯枝 / ro6_t_11 败叶（ro6_s_1 灰坑只属于大红按钮事件）
            String[] tPool = {"ro6_t_10", "ro6_t_11"};
            int tIdx = Math.abs((nodeKey == null ? "0" : nodeKey).hashCode()) % tPool.length;
            for (int k = 0; k < tPool.length; k++) {
                String cand = tPool[(tIdx + k) % tPool.length];
                if (stages.containsKey(cand)) {
                    return cand;
                }
            }
            return stages.containsKey("ro6_s_1") ? "ro6_s_1" : null;
        }
        if (floor <= 3) {
            String picked = pickFirstExistingStage(stages, nodeKey,
                    prefix + "_b_1", prefix + "_b_2", prefix + "_b_3");
            if (picked != null) {
                return picked;
            }
        } else if (floor == 4) {
            String picked = pickFirstExistingStage(stages, nodeKey,
                    prefix + "_b_3", prefix + "_b_2", prefix + "_b_1");
            if (picked != null) {
                return picked;
            }
        } else if (floor == 5) {
            if ("rogue_1".equals(theme)) {
                return pickFirstExistingStage(stages, nodeKey, end2 ? "ro1_b_7" : "ro1_b_6");
            }
            return pickFirstExistingStage(stages, nodeKey, end2 ? prefix + "_b_5" : prefix + "_b_4");
        } else if (floor == 6) {
            if ("rogue_1".equals(theme)) {
                return pickFirstExistingStage(stages, nodeKey, have.contains("rogue_1_relic_n02") ? "ro1_b_9" : "ro1_b_8");
            }
            if ("rogue_2".equals(theme)) {
                return pickFirstExistingStage(stages, nodeKey, eflags.getBooleanValue("ro2_end4") ? "ro2_b_7" : "ro2_b_6");
            }
            return pickFirstExistingStage(stages, nodeKey, prefix + "_b_6");
        } else if (floor == 7) {
            return pickFirstExistingStage(stages, nodeKey, prefix + "_b_7");
        } else if (floor >= 8) {
            if ("rogue_4".equals(theme)) {
                return pickFirstExistingStage(stages, nodeKey, "ro4_b_8", "ro4_b_9");
            }
            if ("rogue_5".equals(theme)) {
                return pickFirstExistingStage(stages, nodeKey, "ro5_b_10", "ro5_b_9_a");
            }
        }
        // 兜底：从该主题全部 isBoss==1 或 _b_ 关卡中确定性选取
        java.util.List<String> allBoss = new java.util.ArrayList<>();
        for (String id : stages.keySet()) {
            JSONObject def = stages.getJSONObject(id);
            if ((def != null && def.getIntValue("isBoss") == 1) || id.contains("_b_")) {
                allBoss.add(id);
            }
        }
        if (allBoss.isEmpty()) {
            return null;
        }
        java.util.Collections.sort(allBoss);
        int h = nodeKey == null ? 0 : Math.abs(nodeKey.hashCode());
        return allBoss.get(h % allBoss.size());
    }

    private static void refreshBossStagesForEndingChange(JSONObject cur, String theme) {
        if (cur == null || theme == null) {
            return;
        }
        JSONObject details = themeDetails(theme);
        JSONObject stages = details == null ? null : details.getJSONObject("stages");
        JSONObject zones = cur.getJSONObject("map") == null ? null
                : cur.getJSONObject("map").getJSONObject("zones");
        if (stages == null || zones == null) {
            return;
        }
        for (String zk : zones.keySet()) {
            JSONObject zObj = zones.getJSONObject(zk);
            int zLevel = currentLevel(cur);
            String zoneIdStr = zObj == null ? null : zObj.getString("id");
            if (zoneIdStr != null && !zoneIdStr.isEmpty()) {
                java.util.regex.Matcher mStd = java.util.regex.Pattern.compile("^zone_(\\d+)$").matcher(zoneIdStr);
                java.util.regex.Matcher mPortal = java.util.regex.Pattern.compile("^zone_portal_[^_]+_(\\d+)_").matcher(zoneIdStr);
                if (mStd.find()) {
                    zLevel = intOrDefault(mStd.group(1), zLevel);
                } else if (mPortal.find()) {
                    zLevel = intOrDefault(mPortal.group(1), zLevel);
                }
            }
            if (zLevel < 5) {
                continue;
            }
            JSONObject nodes = zObj == null ? null : zObj.getJSONObject("nodes");
            if (nodes == null) {
                continue;
            }
            for (String nk : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(nk);
                if (n == null) {
                    continue;
                }
                int t = n.getIntValue("type");
                if (t == 4 || t == 134217728) {
                    String newStage = pickBossStageForFloor(cur, theme, zLevel, stages, nk, t == 134217728);
                    if (newStage != null) {
                        n.put("stage", newStage);
                    }
                }
            }
        }
    }

    private static String nextEndingChainScene(JSONObject cur, String theme, JSONObject scenes) {
        if (cur == null || theme == null || scenes == null) {
            return null;
        }
        java.util.Set<String> have = ownedRunRelics(cur);
        String[] candidates;
        switch (theme) {
            case "rogue_1":
                if (!have.contains("rogue_1_relic_m16")) candidates = new String[]{"scene_hidden1_enter", "scene_hidden2_enter"};
                else if (!have.contains("rogue_1_relic_m21")) candidates = new String[]{"scene_hidden2_enter"};
                else candidates = new String[0];
                break;
            case "rogue_2":
                if (!have.contains("rogue_2_relic_curse_8")) candidates = new String[]{"scene_ro2_bossa1_enter", "scene_ro2_bossb1_enter", "scene_ro2_bossb2_enter", "scene_ro2_bossc2_enter"};
                else candidates = new String[]{"scene_ro2_bossb3_enter", "scene_ro2_bossc3_enter"};
                break;
            case "rogue_3":
                if (!have.contains("rogue_3_relic_boss_1")) candidates = new String[]{"scene_ro3_story1_enter"};
                else candidates = new String[0];
                break;
            case "rogue_4":
                if (!have.contains("rogue_4_relic_final_1")) candidates = new String[]{"scene_ro4_end1_enter", "scene_ro4_end2_enter"};
                else candidates = new String[]{"scene_ro4_end2_enter"};
                break;
            case "rogue_5":
                if (!have.contains("rogue_5_relic_final_4")) candidates = new String[]{"scene_ro5_end1_enter", "scene_ro5_portalboss_enter", "scene_ro5_end4_enter"};
                else candidates = new String[]{"scene_ro5_portalboss_enter", "scene_ro5_end4_enter"};
                break;
            default:
                candidates = new String[0];
                break;
        }
        for (String s : candidates) {
            if (scenes.containsKey(s)) {
                return s;
            }
        }
        return null;
    }

    // ─────────────────── 跨局银行双向同步 / 局外进度落盘 / 14 项肉鸽蚀刻章计数 ───────────────────

    private static boolean hasThemeSpecCharInTroop(JSONObject cur, String theme) {
        if (cur == null || theme == null) {
            return false;
        }
        JSONObject troop = cur.getJSONObject("troop");
        JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
        if (chars == null || chars.isEmpty()) {
            return false;
        }
        for (String k : chars.keySet()) {
            JSONObject c = chars.getJSONObject(k);
            String cid = c == null ? null : c.getString("charId");
            if (cid == null) {
                continue;
            }
            if ("rogue_1".equals(theme) && ("char_512_aprot".equals(cid) || "char_4025_aprot2".equals(cid))) return true;
            if ("rogue_2".equals(theme) && "char_4066_highmo".equals(cid)) return true;
            if ("rogue_3".equals(theme) && "char_4102_threye".equals(cid)) return true;
            if ("rogue_4".equals(theme) && "char_4151_tinman".equals(cid)) return true;
        }
        return false;
    }

    private static JSONObject syncOuterBank(JSONObject userData, String theme, int currentGold, int addPut) {
        if (userData == null || theme == null || theme.isEmpty()) {
            return null;
        }
        JSONObject themeOuter = Rlv2Helper.outerTheme(userData, theme);
        if (themeOuter == null) {
            return null;
        }
        JSONObject bank = themeOuter.getJSONObject("bank");
        if (bank == null) {
            bank = new JSONObject(true);
            bank.put("show", true);
            bank.put("current", 0);
            bank.put("record", 0);
            bank.put("totalPut", 0);
            bank.put("reward", new JSONObject(true));
            themeOuter.put("bank", bank);
        }
        bank.put("show", true);
        int safeCur = Math.max(0, currentGold);
        bank.put("current", safeCur);
        int rec = Math.max(bank.getIntValue("record"), safeCur);
        bank.put("record", rec);
        int totalPut = bank.getIntValue("totalPut") + Math.max(0, addPut);
        bank.put("totalPut", totalPut);
        JSONObject rewardMap = bank.getJSONObject("reward");
        if (rewardMap == null) {
            rewardMap = new JSONObject(true);
            bank.put("reward", rewardMap);
        }
        JSONObject details = themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        String countType = gameConst == null ? "HIGHEST_RECORD" : gameConst.getString("bankRewardCountType");
        int metric = "TOTAL_SUM".equals(countType) ? totalPut : Math.max(rec, safeCur);
        JSONArray bankRewards = details == null ? null : details.getJSONArray("bankRewards");
        if (bankRewards != null) {
            for (int i = 0; i < bankRewards.size(); i++) {
                JSONObject rw = bankRewards.getJSONObject(i);
                if (rw == null) {
                    continue;
                }
                String rwId = rw.getString("rewardId");
                if (rwId == null || rwId.isEmpty()) {
                    rwId = rw.getString("id");
                }
                int need = rw.getIntValue("unlockGoldCnt");
                if (rwId != null && metric >= need && !rewardMap.containsKey(rwId)) {
                    rewardMap.put(rwId, 1);
                }
            }
        }
        return bank;
    }

    private static void updateOuterProgressionOnSettle(JSONObject themeOuter, String theme, String runMode,
                                                       int modeGrade, boolean success, String toEnding,
                                                       String bandId, JSONObject record) {
        if (themeOuter == null || theme == null) {
            return;
        }
        JSONObject collect = themeOuter.getJSONObject("collect");
        if (collect == null) {
            collect = new JSONObject(true);
            themeOuter.put("collect", collect);
        }
        JSONObject modeGradeMap = collect.getJSONObject("modeGrade");
        if (modeGradeMap == null) {
            modeGradeMap = new JSONObject(true);
            collect.put("modeGrade", modeGradeMap);
        }
        // 首局探索/首通解锁 MONTH_TEAM.0 与 CHALLENGE.0
        for (String specialMode : new String[]{"MONTH_TEAM", "CHALLENGE"}) {
            JSONObject sm = modeGradeMap.getJSONObject(specialMode);
            if (sm == null) {
                sm = new JSONObject(true);
                modeGradeMap.put(specialMode, sm);
            }
            JSONObject g0 = sm.getJSONObject("0");
            if (g0 == null || g0.getIntValue("state") < 1) {
                JSONObject u = new JSONObject(true);
                u.put("state", 1);
                sm.put("0", u);
            }
        }
        if (bandId != null && !bandId.isEmpty()) {
            JSONObject bandCol = collect.getJSONObject("band");
            if (bandCol == null) {
                bandCol = new JSONObject(true);
                collect.put("band", bandCol);
            }
            JSONObject b = bandCol.getJSONObject(bandId);
            if (b == null || b.getIntValue("state") < 1) {
                JSONObject nb = new JSONObject(true);
                nb.put("state", 1);
                bandCol.put(bandId, nb);
            }
        }
        JSONObject outerRec = themeOuter.getJSONObject("record");
        if (outerRec == null) {
            outerRec = new JSONObject(true);
            themeOuter.put("record", outerRec);
        }
        if (runMode != null && !runMode.isEmpty()) {
            JSONObject modeCnt = outerRec.getJSONObject("modeCnt");
            if (modeCnt == null) {
                modeCnt = new JSONObject(true);
                outerRec.put("modeCnt", modeCnt);
            }
            modeCnt.put(runMode, modeCnt.getIntValue(runMode) + 1);
        }
        JSONObject byStage = record == null ? null : record.getJSONObject("cntBattleByStage");
        if (byStage != null && !byStage.isEmpty()) {
            JSONObject stageCnt = outerRec.getJSONObject("stageCnt");
            if (stageCnt == null) {
                stageCnt = new JSONObject(true);
                outerRec.put("stageCnt", stageCnt);
            }
            for (String sid : byStage.keySet()) {
                stageCnt.put(sid, stageCnt.getIntValue(sid) + byStage.getIntValue(sid));
            }
        }
        if (!success) {
            return;
        }
        // 分队×结局计数：官方结构 bandCnt = { bandId: { endingId: count } }（客户端 Dictionary<string, Dictionary<string,int>>）。
        // 旧实现写成 bandCnt[bandId] = int → 客户端 /account/syncData 反序列化抛 ArgumentException（卡登录），
        // 故只在通关且带结局时写嵌套结构；历史坏数据由 repairOuterRecords 自愈。
        if (bandId != null && !bandId.isEmpty() && toEnding != null && !toEnding.isEmpty()) {
            JSONObject bandCnt = outerRec.getJSONObject("bandCnt");
            if (bandCnt == null) {
                bandCnt = new JSONObject(true);
                outerRec.put("bandCnt", bandCnt);
            }
            Object existing = bandCnt.get(bandId);
            JSONObject bandEntry = existing instanceof JSONObject ? (JSONObject) existing : new JSONObject(true);
            if (!(existing instanceof JSONObject)) {
                bandCnt.put(bandId, bandEntry);
            }
            bandEntry.put(toEnding, bandEntry.getIntValue(toEnding) + 1);
        }
        // 通关：当前难度置 state=2，并解锁 grade+1 为 state=1
        String modeKey = (runMode == null || runMode.isEmpty()) ? "NORMAL" : runMode;
        JSONObject mg = modeGradeMap.getJSONObject(modeKey);
        if (mg == null) {
            mg = new JSONObject(true);
            modeGradeMap.put(modeKey, mg);
        }
        JSONObject curG = new JSONObject(true);
        curG.put("state", 2);
        mg.put(String.valueOf(modeGrade), curG);
        String nextGradeKey = String.valueOf(modeGrade + 1);
        JSONObject nextG = mg.getJSONObject(nextGradeKey);
        if (nextG == null || nextG.getIntValue("state") < 1) {
            JSONObject u = new JSONObject(true);
            u.put("state", 1);
            mg.put(nextGradeKey, u);
        }
        // 结局计数与结局书解锁
        if (toEnding != null && !toEnding.isEmpty()) {
            JSONObject endingCnt = outerRec.getJSONObject("endingCnt");
            if (endingCnt == null) {
                endingCnt = new JSONObject(true);
                outerRec.put("endingCnt", endingCnt);
            }
            endingCnt.put(toEnding, endingCnt.getIntValue(toEnding) + 1);

            JSONObject endBook = collect.getJSONObject("endBook");
            if (endBook == null) {
                endBook = new JSONObject(true);
                collect.put("endBook", endBook);
            }
            int endIdx = 1;
            int uIdx = toEnding.lastIndexOf('_');
            if (uIdx >= 0 && uIdx + 1 < toEnding.length()) {
                String tail = toEnding.substring(uIdx + 1).toLowerCase();
                if ("a".equals(tail)) {
                    endIdx = 1;
                } else if ("b".equals(tail)) {
                    endIdx = 2;
                } else if ("c".equals(tail)) {
                    endIdx = 3;
                } else if ("d".equals(tail)) {
                    endIdx = 4;
                } else {
                    endIdx = intOrDefault(tail, 1);
                }
            }
            String ebPrefix = "endbook_" + theme + "_" + endIdx;
            JSONObject details = themeDetails(theme);
            JSONObject arch = details == null ? null : details.getJSONObject("archiveComp");
            JSONObject ebGroup = arch == null || arch.getJSONObject("endbook") == null ? null
                    : arch.getJSONObject("endbook").getJSONObject("endbook");
            if (ebGroup != null) {
                for (String ebId : ebGroup.keySet()) {
                    if (ebId.startsWith(ebPrefix)) {
                        JSONObject e = new JSONObject(true);
                        e.put("state", 1);
                        endBook.put(ebId, e);
                    }
                }
            }
        }
    }

    private static void accumulateOuterMedalCounts(JSONObject themeOuter, JSONObject cur, String theme,
                                                   String runMode, int arrived, int level, JSONObject record) {
        if (themeOuter == null || "CHALLENGE".equals(runMode)) {
            return;
        }
        JSONObject outerRec = themeOuter.getJSONObject("record");
        if (outerRec == null) {
            outerRec = new JSONObject(true);
            themeOuter.put("record", outerRec);
        }
        JSONObject mc = outerRec.getJSONObject("medalCnt");
        if (mc == null) {
            mc = new JSONObject(true);
            outerRec.put("medalCnt", mc);
        }
        JSONObject curRec = cur == null ? null : cur.getJSONObject("record");
        int nonEmpty = curRec == null ? arrived : Math.max(curRec.getIntValue("cntNodeNonEmpty"), 0);
        if (nonEmpty == 0 && arrived > 0) {
            nonEmpty = arrived;
        }
        addInt(mc, "passNode", arrived);
        addInt(mc, "passNodeStrict", nonEmpty);
        if (level >= 4) {
            addInt(mc, "passZone3", 1);
        }
        addInt(mc, "recruit", record == null ? 0 : record.getIntValue("cntRecruitChar"));
        addInt(mc, "specCharWin", curRec == null ? 0 : curRec.getIntValue("cntSpecCharWin"));
        addInt(mc, "gainCapsule", record == null ? 0 : record.getIntValue("cntGainCapsule"));
        addInt(mc, "completeMission", record == null ? 0 : record.getIntValue("cntCompleteNodeMission"));
        addInt(mc, "totemResonance", curRec == null ? 0 : curRec.getIntValue("cntTotemResonance"));
        addInt(mc, "permUpgrade", record == null ? 0 : record.getIntValue("cntTempUpgrade"));
        addInt(mc, "useAlchemy", record == null ? 0 : record.getIntValue("cntUseAlchemy"));
        addInt(mc, "copperDraw", record == null ? 0 : record.getIntValue("cntCopperDraw"));
        addInt(mc, "specialZoneEnter", curRec == null ? 0 : curRec.getIntValue("cntSpecialZoneEnter"));
        addInt(mc, "moveByScrap", record == null ? 0 : record.getIntValue("cntMoveByScrap"));
        addInt(mc, "killWeather", curRec == null ? 0 : curRec.getIntValue("cntKillWeather"));
    }

    private static void addInt(JSONObject obj, String key, int delta) {
        if (obj == null || key == null || delta <= 0) {
            return;
        }
        obj.put(key, obj.getIntValue(key) + delta);
    }
}


