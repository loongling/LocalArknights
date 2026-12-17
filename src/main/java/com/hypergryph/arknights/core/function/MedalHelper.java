package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 全局蚀刻章自动点亮与老存档回溯自愈引擎。
 * 严格遵循 Torappu.PlayerMedal / Torappu.PlayerPerMedal 契约：
 * - user.medal.medals.<medalId> = {"id": medalId, "val": [[cur, goal]] (套组母章为[]), "fts": ts/-1, "rts": ts/-1}
 * - 镀层章作为独立 <medalId> 键存储，且要求 originMedal 已达成后才点亮
 * - 保护已有 fts > 0 的老蚀刻章，绝不覆盖其原有 fts / rts
 */
public final class MedalHelper {

    private MedalHelper() {
    }

    private static final class MedalDef {
        final String medalId;
        final String template;
        final String[] unlockParam;
        final String[] preMedalIdList;
        final String originMedal;
        final String advancedMedal;

        MedalDef(String medalId, String template, String[] unlockParam,
                 String[] preMedalIdList, String originMedal, String advancedMedal) {
            this.medalId = medalId;
            this.template = template;
            this.unlockParam = unlockParam;
            this.preMedalIdList = preMedalIdList;
            this.originMedal = originMedal;
            this.advancedMedal = advancedMedal;
        }
    }

    private static volatile List<MedalDef> ALL_MEDALS;
    private static volatile List<MedalDef> BASE_A_MEDALS;
    private static volatile List<MedalDef> TRIMMED_A_MEDALS;
    private static volatile List<MedalDef> COMPOSITE_MEDALS;
    private static volatile Map<String, List<MedalDef>> BY_TEMPLATE;

    private static volatile List<List<String>> FURNITURE_THEMES;
    private static volatile Map<String, List<String>> STORY_GROUP_STORIES;
    private static volatile Map<String, int[]> TOWER_LEVEL_COUNTS;
    private static volatile Map<String, List<int[]>> RLV2_MILESTONES;
    /** 生息演算 SANDBOX_V3：baseTrapData 的 itemId → trapType（装饰/产线/农业…）映射（按需加载）。 */
    private static volatile Map<String, String> SBX3_TRAP_ITEM_TYPE;

    /** 生息演算 SANDBOX_V3 13 枚蚀刻章 id 前缀（seed 与沙盒端点专用评估范围）。 */
    public static final String SANDBOX_V3_MEDAL_PREFIX = "medal_sandbox_2_";

    private static void ensureLoaded() {
        if (ALL_MEDALS != null && !ALL_MEDALS.isEmpty()) {
            return;
        }
        synchronized (MedalHelper.class) {
            if (ALL_MEDALS != null && !ALL_MEDALS.isEmpty()) {
                return;
            }
            List<MedalDef> all = new ArrayList<>();
            List<MedalDef> baseA = new ArrayList<>();
            List<MedalDef> trimmedA = new ArrayList<>();
            List<MedalDef> composite = new ArrayList<>();
            Map<String, List<MedalDef>> byTpl = new HashMap<>();

            JSONObject table = ArknightsApplication.medalTable;
            JSONArray list = table == null ? null : table.getJSONArray("medalList");
            if (list == null || list.isEmpty()) {
                table = readExcelJson("medal_table.json");
                list = table == null ? null : table.getJSONArray("medalList");
            }
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    JSONObject m = list.getJSONObject(i);
                    if (m == null) continue;
                    String medalId = m.getString("medalId");
                    if (medalId == null || medalId.isEmpty()) continue;
                    String template = m.getString("template");
                    if (template == null) template = "";
                    String[] params = toStringArray(m.getJSONArray("unlockParam"));
                    String[] preList = toStringArray(m.getJSONArray("preMedalIdList"));
                    String originMedal = m.getString("originMedal");
                    if (originMedal != null && originMedal.isEmpty()) originMedal = null;
                    String advancedMedal = m.getString("advancedMedal");
                    if (advancedMedal != null && advancedMedal.isEmpty()) advancedMedal = null;

                    MedalDef def = new MedalDef(medalId, template, params, preList, originMedal, advancedMedal);
                    all.add(def);
                    byTpl.computeIfAbsent(template, k -> new ArrayList<>()).add(def);

                    if (template.isEmpty() || "None".equals(template)) {
                        if (preList.length > 0) {
                            composite.add(def);
                        }
                    } else if (isClassATemplate(template)) {
                        if (originMedal != null) {
                            trimmedA.add(def);
                        } else {
                            baseA.add(def);
                        }
                    }
                }
            }
            if (all.isEmpty()) {
                return;
            }
            BASE_A_MEDALS = baseA;
            TRIMMED_A_MEDALS = trimmedA;
            COMPOSITE_MEDALS = composite;
            BY_TEMPLATE = byTpl;
            ALL_MEDALS = all;
        }
    }

    private static boolean isClassATemplate(String t) {
        switch (t) {
            case "CharStoryUnlock":
            case "PassStageSome":
            case "PassStoryStageSome":
            case "PassTower":
            case "GotCharsBeforeTime":
            case "GotChars":
            case "GotItemBeforeTime":
            case "CampaignsComplete":
            case "CampaignsDiamondLimit":
            case "UnlockStoryGroup":
            case "CharEvolveCount":
            case "CharFavorCount":
            case "CharPotential":
            case "CharNum":
            case "CharSkillSpecCount":
            case "CharSkillCount":
            case "JoinGameDays":
            case "GainSixStarGroupPoint":
            case "BuildingGotFurnitureThemeCount":
            case "PlayerLevel":
            case "TotalCheckinCount":
            case "CharEvolvePhase":
            case "Rlv2BpLevel":
            case "Rlv2CollectRelic":
            case "Rlv2EndingCollect":
            case "Rlv2UnlockBand":
            case "Rlv2GetTeamReward":
            case "Rlv2EndingWithModeGrade":
            case "Rlv2PassNode":
            case "Rlv2PassNodeStrict":
            case "Rlv2PassZone":
            case "Rlv2Recruit":
            case "Rlv2FinishBattleWithSpecChar":
            case "Rlv2GainCapsule":
            case "Rlv2CompleteNodeMission":
            case "Rlv2TotemResonance":
            case "PermUpgrade":
            case "UseAlchemy":
            case "Rlv2CopperDraw":
            case "Rlv2SpecialZoneEnter":
            case "Rlv2MoveByScrap":
            case "Rlv2KillWeather":
            case "CrisisV2DimScoreTotal":
            case "CrisisV2DimScoreSome":
            case "CrisisV2NodeSome":
            case "CrisisV2UseAssist":
            case "RecalRuneStageScoreSome":
            // ---- 生息演算 SANDBOX_V3（重启锚点 / sandbox_2）13 枚蚀刻章 ----
            case "Sbv3BaseUpgrade":
            case "Sbv3QuestFinish":
            case "Sbv3BattleTaskCount":
            case "Sbv3GainCookbook":
            case "Sbv3ElectricScore":
            case "Sbv3ClearDebris":
            case "Sbv3PassDungeon":
            case "Sbv3DeployBuilding":
            case "Sbv3TechUnlock":
            case "Sbv3DungeonKillEnemyType":
                return true;
            default:
                return false;
        }
    }

    private static String[] toStringArray(JSONArray arr) {
        if (arr == null || arr.isEmpty()) {
            return new String[0];
        }
        String[] res = new String[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            res[i] = s == null ? "" : s;
        }
        return res;
    }

    private static int parseInt(String s, int defVal) {
        if (s == null || s.isEmpty()) return defVal;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return defVal;
        }
    }

    private static JSONObject readExcelJson(String filename) {
        String userDir = System.getProperty("user.dir");
        String[] candidates = {
                userDir + "/data/excel/" + filename,
                userDir + "/LocalArknights_rootlocation/data/excel/" + filename
        };
        for (String path : candidates) {
            try {
                if (!Files.exists(Paths.get(path))) {
                    continue;
                }
                JSONObject obj = ArknightsApplication.readJsonLenient(path);
                if (obj != null && !obj.isEmpty()) {
                    return obj;
                }
                String content = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
                obj = JSONObject.parseObject(content);
                if (obj != null && !obj.isEmpty()) {
                    return obj;
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[MedalHelper] 读取 {} 失败: {}", path, e.toString());
            }
        }
        return new JSONObject();
    }

    private static List<List<String>> furnitureThemes() {
        if (FURNITURE_THEMES != null) {
            return FURNITURE_THEMES;
        }
        synchronized (MedalHelper.class) {
            if (FURNITURE_THEMES != null) {
                return FURNITURE_THEMES;
            }
            List<List<String>> list = new ArrayList<>();
            JSONObject bd = readExcelJson("building_data.json");
            JSONObject customData = bd == null ? null : bd.getJSONObject("customData");
            JSONObject themes = customData == null ? null : customData.getJSONObject("themes");
            if (themes != null) {
                for (String tid : themes.keySet()) {
                    JSONObject theme = themes.getJSONObject(tid);
                    JSONArray furns = theme == null ? null : theme.getJSONArray("furnitures");
                    if (furns == null || furns.isEmpty()) continue;
                    List<String> fids = new ArrayList<>(furns.size());
                    for (int i = 0; i < furns.size(); i++) {
                        String fid = furns.getString(i);
                        if (fid != null && !fid.isEmpty()) {
                            fids.add(fid);
                        }
                    }
                    if (!fids.isEmpty()) {
                        list.add(fids);
                    }
                }
            }
            FURNITURE_THEMES = list;
            return FURNITURE_THEMES;
        }
    }

    private static Map<String, List<String>> storyGroupStories() {
        if (STORY_GROUP_STORIES != null) {
            return STORY_GROUP_STORIES;
        }
        synchronized (MedalHelper.class) {
            if (STORY_GROUP_STORIES != null) {
                return STORY_GROUP_STORIES;
            }
            Map<String, List<String>> map = new HashMap<>();
            JSONObject srt = ArknightsApplication.storyReviewTable;
            if (srt == null || srt.isEmpty()) {
                srt = readExcelJson("story_review_table.json");
            }
            if (srt != null) {
                for (String gid : srt.keySet()) {
                    JSONObject g = srt.getJSONObject(gid);
                    JSONArray infos = g == null ? null : g.getJSONArray("infoUnlockDatas");
                    if (infos == null || infos.isEmpty()) continue;
                    List<String> sids = new ArrayList<>(infos.size());
                    for (int i = 0; i < infos.size(); i++) {
                        JSONObject item = infos.getJSONObject(i);
                        String sid = item == null ? null : item.getString("storyId");
                        if (sid != null && !sid.isEmpty()) {
                            sids.add(sid);
                        }
                    }
                    if (!sids.isEmpty()) {
                        map.put(gid, sids);
                    }
                }
            }
            STORY_GROUP_STORIES = map;
            return STORY_GROUP_STORIES;
        }
    }

    private static Map<String, int[]> towerLevelCounts() {
        if (TOWER_LEVEL_COUNTS != null) {
            return TOWER_LEVEL_COUNTS;
        }
        synchronized (MedalHelper.class) {
            if (TOWER_LEVEL_COUNTS != null) {
                return TOWER_LEVEL_COUNTS;
            }
            Map<String, int[]> map = new HashMap<>();
            JSONObject tt = readExcelJson("climb_tower_table.json");
            JSONObject towers = tt == null ? null : tt.getJSONObject("towers");
            if (towers != null) {
                for (String tid : towers.keySet()) {
                    JSONObject t = towers.getJSONObject(tid);
                    if (t == null) continue;
                    JSONArray levels = t.getJSONArray("levels");
                    JSONArray hardLevels = t.getJSONArray("hardLevels");
                    int norm = levels == null ? 0 : levels.size();
                    int hard = hardLevels == null ? 0 : hardLevels.size();
                    map.put(tid, new int[]{norm, hard});
                }
            }
            TOWER_LEVEL_COUNTS = map;
            return TOWER_LEVEL_COUNTS;
        }
    }

    private static Map<String, List<int[]>> rlv2Milestones() {
        if (RLV2_MILESTONES != null && !RLV2_MILESTONES.isEmpty()) {
            return RLV2_MILESTONES;
        }
        synchronized (MedalHelper.class) {
            if (RLV2_MILESTONES != null && !RLV2_MILESTONES.isEmpty()) {
                return RLV2_MILESTONES;
            }
            Map<String, List<int[]>> map = new HashMap<>();
            JSONObject rtt = ArknightsApplication.roguelikeTopicTable;
            JSONObject details = rtt == null ? null : rtt.getJSONObject("details");
            if (details == null || details.isEmpty()) {
                rtt = readExcelJson("roguelike_topic_table.json");
                details = rtt == null ? null : rtt.getJSONObject("details");
            }
            if (details != null) {
                for (String theme : details.keySet()) {
                    JSONObject det = details.getJSONObject(theme);
                    JSONArray ms = det == null ? null : det.getJSONArray("milestones");
                    if (ms == null || ms.isEmpty()) continue;
                    List<int[]> pairs = new ArrayList<>(ms.size());
                    for (int i = 0; i < ms.size(); i++) {
                        JSONObject m = ms.getJSONObject(i);
                        if (m == null) continue;
                        pairs.add(new int[]{m.getIntValue("level"), m.getIntValue("tokenNum")});
                    }
                    map.put(theme, pairs);
                }
            }
            if (!map.isEmpty()) {
                RLV2_MILESTONES = map;
            }
            return map;
        }
    }

    private static int favorPercentOf(int favorPoint) {
        JSONObject favorTable = ArknightsApplication.favorTable;
        JSONArray frames = favorTable == null ? null : favorTable.getJSONArray("favorFrames");
        if (frames == null || frames.isEmpty()) {
            return 0;
        }
        int pct = 0;
        for (int i = 0; i < frames.size(); i++) {
            JSONObject frame = frames.getJSONObject(i);
            JSONObject data = frame == null ? null : frame.getJSONObject("data");
            if (data == null) continue;
            if (favorPoint >= data.getIntValue("favorPoint")) {
                pct = data.getIntValue("percent");
            } else {
                break;
            }
        }
        return pct;
    }

    /**
     * 预计算一次玩家全局状态快照，避免重复扫描干员/家具/剧情表。
     */
    private static final class EvalContext {
        final long nowTs;
        final JSONObject status;
        final JSONObject troop;
        final JSONObject troopAddon;
        final JSONObject dungeon;
        final JSONObject stages;
        final JSONObject sixStarGroups;
        final JSONObject towerOuterTowers;
        final JSONObject campaignsV2;
        final JSONObject campaignInstances;
        final JSONObject skinChars;
        final JSONObject bgBgs;
        final JSONObject homeThemes;
        final JSONObject furniture;
        final JSONObject avatarIcons;
        final JSONObject inventory;
        final JSONObject checkIn;
        final JSONObject storyGroups;
        final JSONObject rlv2Outer;
        final JSONObject crisisV2Seasons;
        final JSONObject recalRuneSeasons;
        /** 生息演算 SANDBOX_V3：userData.sandboxPerm 与引擎私有计数节点 sandboxPermMeta（bossKillsByDiff 等）。 */
        final JSONObject sandboxPerm;
        final JSONObject sandboxPermMeta;

        final Map<String, JSONObject> charByCharId = new HashMap<>();
        final int[] evolveGe = new int[4];
        final Map<Integer, Integer> favorPctGeCache = new HashMap<>();
        final Map<Integer, Integer> skillLvlGeCache = new HashMap<>();
        final Map<Integer, Integer> skillSpecGeCache = new HashMap<>();
        int furnitureThemeCount = -1;

        EvalContext(JSONObject userData, long nowTs) {
            this.nowTs = nowTs;
            this.status = optObj(userData, "status");
            this.troop = optObj(userData, "troop");
            this.troopAddon = optObj(troop, "addon");
            this.dungeon = optObj(userData, "dungeon");
            this.stages = optObj(dungeon, "stages");
            JSONObject sixStar = optObj(dungeon, "sixStar");
            this.sixStarGroups = optObj(sixStar, "groups");
            JSONObject tower = optObj(userData, "tower");
            JSONObject towerOuter = optObj(tower, "outer");
            this.towerOuterTowers = optObj(towerOuter, "towers");
            this.campaignsV2 = optObj(userData, "campaignsV2");
            this.campaignInstances = optObj(campaignsV2, "instances");
            JSONObject skin = optObj(userData, "skin");
            this.skinChars = optObj(skin, "characterSkins");
            JSONObject bg = optObj(userData, "background");
            this.bgBgs = optObj(bg, "bgs");
            JSONObject ht = optObj(userData, "homeTheme");
            this.homeThemes = optObj(ht, "themes");
            JSONObject building = optObj(userData, "building");
            this.furniture = optObj(building, "furniture");
            JSONObject avatar = optObj(userData, "avatar");
            this.avatarIcons = optObj(avatar, "avatar_icon");
            this.inventory = optObj(userData, "inventory");
            this.checkIn = optObj(userData, "checkIn");
            JSONObject sr = optObj(userData, "storyreview");
            this.storyGroups = optObj(sr, "groups");
            JSONObject rlv2 = optObj(userData, "rlv2");
            this.rlv2Outer = optObj(rlv2, "outer");
            JSONObject crisisV2 = optObj(userData, "crisisV2");
            this.crisisV2Seasons = optObj(crisisV2, "seasons");
            JSONObject recalRune = optObj(userData, "recalRune");
            this.recalRuneSeasons = optObj(recalRune, "seasons");
            this.sandboxPerm = optObj(userData, "sandboxPerm");
            this.sandboxPermMeta = optObj(userData, "sandboxPermMeta");

            JSONObject chars = optObj(troop, "chars");
            if (chars != null) {
                for (String key : chars.keySet()) {
                    JSONObject c = optObj(chars, key);
                    if (c == null) continue;
                    String cid = c.getString("charId");
                    if (cid == null || cid.isEmpty()) continue;
                    JSONObject prev = charByCharId.get(cid);
                    if (prev == null || optInt(c, "evolvePhase") > optInt(prev, "evolvePhase")
                            || optInt(c, "potentialRank") > optInt(prev, "potentialRank")) {
                        charByCharId.put(cid, c);
                    }
                }
            }
            for (JSONObject c : charByCharId.values()) {
                int ep = optInt(c, "evolvePhase");
                for (int p = 0; p <= Math.min(ep, 3); p++) {
                    evolveGe[p]++;
                }
            }
        }

        int countFavorPctGe(int needPct) {
            Integer cached = favorPctGeCache.get(needPct);
            if (cached != null) return cached;
            int cnt = 0;
            for (JSONObject c : charByCharId.values()) {
                if (favorPercentOf(optInt(c, "favorPoint")) >= needPct) {
                    cnt++;
                }
            }
            favorPctGeCache.put(needPct, cnt);
            return cnt;
        }

        int countMainSkillLvlGe(int needLvl) {
            Integer cached = skillLvlGeCache.get(needLvl);
            if (cached != null) return cached;
            int cnt = 0;
            for (JSONObject c : charByCharId.values()) {
                if (optInt(c, "mainSkillLvl") >= needLvl) {
                    cnt++;
                }
            }
            skillLvlGeCache.put(needLvl, cnt);
            return cnt;
        }

        int countSkillSpecLvlGe(int needSpecLvl) {
            Integer cached = skillSpecGeCache.get(needSpecLvl);
            if (cached != null) return cached;
            int cnt = 0;
            for (JSONObject c : charByCharId.values()) {
                Set<String> seenSkills = new HashSet<>();
                JSONArray skills = optArr(c, "skills");
                if (skills != null) {
                    for (int i = 0; i < skills.size(); i++) {
                        Object rawSk = skills.get(i);
                        if (!(rawSk instanceof JSONObject)) continue;
                        JSONObject sk = (JSONObject) rawSk;
                        String sid = sk.getString("skillId");
                        if (sid != null && !seenSkills.add(sid)) continue;
                        if (optInt(sk, "specializeLevel") >= needSpecLvl) {
                            cnt++;
                        }
                    }
                }
                // 兼容升变干员（如阿米娅多模板）tmpl 下的技能专精
                JSONObject tmpl = optObj(c, "tmpl");
                if (tmpl != null) {
                    for (String tmplKey : tmpl.keySet()) {
                        JSONObject patch = optObj(tmpl, tmplKey);
                        JSONArray tSkills = optArr(patch, "skills");
                        if (tSkills == null) continue;
                        for (int i = 0; i < tSkills.size(); i++) {
                            Object rawSk = tSkills.get(i);
                            if (!(rawSk instanceof JSONObject)) continue;
                            JSONObject sk = (JSONObject) rawSk;
                            String sid = sk.getString("skillId");
                            if (sid != null && !seenSkills.add(sid)) continue;
                            if (optInt(sk, "specializeLevel") >= needSpecLvl) {
                                cnt++;
                            }
                        }
                    }
                }
            }
            skillSpecGeCache.put(needSpecLvl, cnt);
            return cnt;
        }

        /**
         * 生息演算 SANDBOX_V3 主题节点：userData.sandboxPerm.template.SANDBOX_V3.&lt;topic&gt;
         * （sandbox_2 = 重启锚点）；任意层级缺失返回 null（不抛异常）。
         */
        JSONObject sandboxV3(String topic) {
            if (topic == null || topic.isEmpty() || sandboxPerm == null) return null;
            JSONObject tpl = optObj(sandboxPerm, "template");
            JSONObject v3 = optObj(tpl, "SANDBOX_V3");
            return optObj(v3, topic);
        }

        int countFurnitureThemes() {
            if (furnitureThemeCount >= 0) return furnitureThemeCount;
            if (furniture == null || furniture.isEmpty()) {
                furnitureThemeCount = 0;
                return 0;
            }
            int cnt = 0;
            for (List<String> themeFurns : furnitureThemes()) {
                boolean allOwned = true;
                for (String fid : themeFurns) {
                    JSONObject fObj = optObj(furniture, fid);
                    if (fObj == null || optInt(fObj, "count") <= 0) {
                        allOwned = false;
                        break;
                    }
                }
                if (allOwned) {
                    cnt++;
                }
            }
            furnitureThemeCount = cnt;
            return cnt;
        }
    }

    private static JSONObject ensureMedalsMap(JSONObject userData) {
        JSONObject medalNode = optObj(userData, "medal");
        if (medalNode == null) {
            medalNode = new JSONObject(true);
            userData.put("medal", medalNode);
        }
        JSONObject medals = optObj(medalNode, "medals");
        if (medals == null) {
            medals = new JSONObject(true);
            medalNode.put("medals", medals);
        }
        return medals;
    }

    private static boolean isUnlocked(JSONObject medals, String medalId) {
        if (medals == null || medalId == null || medalId.isEmpty()) return false;
        JSONObject m = optObj(medals, medalId);
        return m != null && optLong(m, "fts") > 0;
    }

    private static JSONArray buildVal(int cur, int goal) {
        JSONArray val = new JSONArray();
        JSONArray pair = new JSONArray();
        pair.add(cur);
        pair.add(goal);
        val.add(pair);
        return val;
    }

    private static boolean valEquals(JSONArray existingVal, int cur, int goal) {
        if (existingVal == null || existingVal.size() != 1) return false;
        Object first = existingVal.get(0);
        if (!(first instanceof JSONArray)) return false;
        JSONArray pair = (JSONArray) first;
        if (pair.size() != 2) return false;
        return optIntAt(pair, 0) == cur && optIntAt(pair, 1) == goal;
    }

    /**
     * 评估单枚 A 类蚀刻章，返回 [cur, goal]，返回 null 表示参数无效或跳过。
     */
    private static int[] evalClassA(MedalDef def, EvalContext ctx) {
        String[] p = def.unlockParam;
        switch (def.template) {
            case "CharStoryUnlock": {
                if (p.length < 2) return null;
                JSONObject charAddon = ctx.troopAddon == null ? null : ctx.troopAddon.getJSONObject(p[0]);
                JSONObject stories = charAddon == null ? null : charAddon.getJSONObject("story");
                JSONObject st = optObj(stories, p[1]);
                boolean ok = st != null && (optLong(st, "fts") > 0 || !st.isEmpty());
                return new int[]{ok ? 1 : 0, 1};
            }
            case "PassStageSome": {
                if (p.length < 2) return null;
                int starNeed = parseInt(p[0], 2);
                String[] stageIds = p[1].split(";");
                int validLen = 0;
                int matched = 0;
                for (String sid : stageIds) {
                    if (sid == null || sid.isEmpty()) continue;
                    validLen++;
                    JSONObject st = optObj(ctx.stages, sid);
                    if (st != null && optInt(st, "state") >= starNeed) {
                        matched++;
                    }
                }
                if (validLen == 0) return null;
                int goal = p.length >= 3 ? Math.max(1, parseInt(p[2], validLen)) : validLen;
                return new int[]{Math.min(matched, goal), goal};
            }
            case "PassStoryStageSome": {
                if (p.length < 1) return null;
                String[] stageIds = p[0].split(";");
                int validLen = 0;
                int matched = 0;
                for (String sid : stageIds) {
                    if (sid == null || sid.isEmpty()) continue;
                    validLen++;
                    JSONObject st = optObj(ctx.stages, sid);
                    if (st != null && optInt(st, "state") >= 2) {
                        matched++;
                    }
                }
                if (validLen == 0) return null;
                int goal = p.length >= 2 ? Math.max(1, parseInt(p[1], validLen)) : validLen;
                return new int[]{Math.min(matched, goal), goal};
            }
            case "PassTower": {
                if (p.length < 1) return null;
                String towerId = p[0];
                int noMistake = p.length >= 2 ? parseInt(p[1], 0) : 0;
                int isHard = p.length >= 3 ? parseInt(p[2], 0) : 0;
                JSONObject rec = ctx.towerOuterTowers == null ? null : ctx.towerOuterTowers.getJSONObject(towerId);
                if (rec == null) return new int[]{0, 1};
                int[] counts = towerLevelCounts().get(towerId);
                int normCnt = counts == null ? 0 : counts[0];
                int hardCnt = counts == null ? 0 : counts[1];
                boolean passed;
                if (isHard > 0) {
                    passed = hardCnt > 0 ? optInt(rec, "hardBest") >= hardCnt : optInt(rec, "hardBest") > 0;
                } else if (noMistake > 0) {
                    passed = rec.getBooleanValue("canSweep");
                } else {
                    passed = rec.getBooleanValue("unlockHard")
                            || (normCnt > 0 ? optInt(rec, "best") >= normCnt : optInt(rec, "best") > 0);
                }
                return new int[]{passed ? 1 : 0, 1};
            }
            case "GotCharsBeforeTime":
            case "GotChars": {
                if (p.length < 1) return null;
                String[] charIds = p[0].split(";");
                int validLen = 0;
                int matched = 0;
                for (String cid : charIds) {
                    if (cid == null || cid.isEmpty()) continue;
                    validLen++;
                    if (ctx.charByCharId.containsKey(cid)) {
                        matched++;
                    }
                }
                if (validLen == 0) return null;
                return new int[]{matched, validLen};
            }
            case "GotItemBeforeTime": {
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                String itemId = p[1];
                boolean owned = hasItem(ctx, itemId, goal);
                return new int[]{owned ? goal : 0, goal};
            }
            case "CampaignsComplete": {
                if (p.length < 1) return null;
                JSONObject inst = ctx.campaignInstances == null ? null : ctx.campaignInstances.getJSONObject(p[0]);
                JSONArray rs = inst == null ? null : inst.getJSONArray("rewardStatus");
                boolean ok = false;
                if (rs != null && !rs.isEmpty()) {
                    ok = true;
                    for (int i = 0; i < rs.size(); i++) {
                        if (optIntAt(rs, i) != 1) {
                            ok = false;
                            break;
                        }
                    }
                }
                return new int[]{ok ? 1 : 0, 1};
            }
            case "CampaignsDiamondLimit": {
                if (p.length < 1) return null;
                int goal = Math.max(1, parseInt(p[0], 1800));
                int fee = optInt(ctx.campaignsV2, "campaignTotalFee");
                return new int[]{Math.min(Math.max(0, fee), goal), goal};
            }
            case "UnlockStoryGroup": {
                if (p.length < 1) return null;
                List<String> expected = storyGroupStories().get(p[0]);
                if (expected == null || expected.isEmpty()) return null;
                JSONObject groupObj = ctx.storyGroups == null ? null : ctx.storyGroups.getJSONObject(p[0]);
                if (groupObj == null) return new int[]{0, expected.size()};
                Set<String> unlocked = new HashSet<>();
                Object storiesObj = groupObj.get("stories");
                if (storiesObj instanceof JSONArray) {
                    JSONArray arr = (JSONArray) storiesObj;
                    for (int i = 0; i < arr.size(); i++) {
                        JSONObject item = arr.getJSONObject(i);
                        String sid = item == null ? null : item.getString("id");
                        if (sid != null) unlocked.add(sid);
                    }
                } else if (storiesObj instanceof JSONObject) {
                    unlocked.addAll(((JSONObject) storiesObj).keySet());
                }
                int matched = 0;
                for (String sid : expected) {
                    if (unlocked.contains(sid)) matched++;
                }
                return new int[]{matched, expected.size()};
            }
            case "CharEvolveCount": {
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                int needPhase = parseInt(p[1], 1);
                int cnt = (needPhase >= 0 && needPhase < ctx.evolveGe.length) ? ctx.evolveGe[needPhase] : 0;
                return new int[]{Math.min(cnt, goal), goal};
            }
            case "CharFavorCount": {
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                int needPct = parseInt(p[1], 100);
                return new int[]{Math.min(ctx.countFavorPctGe(needPct), goal), goal};
            }
            case "CharPotential": {
                if (p.length < 2) return null;
                String[] charIds = p[0].split(";");
                int needPot = parseInt(p[1], 5);
                int validLen = 0;
                int matched = 0;
                for (String cid : charIds) {
                    if (cid == null || cid.isEmpty()) continue;
                    validLen++;
                    JSONObject c = ctx.charByCharId.get(cid);
                    if (c != null && optInt(c, "potentialRank") >= needPot) {
                        matched++;
                    }
                }
                if (validLen == 0) return null;
                return new int[]{matched, validLen};
            }
            case "CharNum": {
                if (p.length < 1) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                return new int[]{Math.min(ctx.charByCharId.size(), goal), goal};
            }
            case "CharSkillSpecCount": {
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                int needSpecLvl = parseInt(p[1], 3);
                return new int[]{Math.min(ctx.countSkillSpecLvlGe(needSpecLvl), goal), goal};
            }
            case "CharSkillCount": {
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                int needLvl = parseInt(p[1], 7);
                return new int[]{Math.min(ctx.countMainSkillLvlGe(needLvl), goal), goal};
            }
            case "JoinGameDays": {
                if (p.length < 1) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                long regTs = optLong(ctx.status, "registerTs");
                int days = (regTs > 0 && ctx.nowTs >= regTs) ? (int) ((ctx.nowTs - regTs) / 86400L) : 0;
                return new int[]{Math.min(Math.max(0, days), goal), goal};
            }
            case "GainSixStarGroupPoint": {
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 1));
                JSONObject grp = optObj(ctx.sixStarGroups, p[0]);
                int pt = optInt(grp, "point");
                return new int[]{Math.min(Math.max(0, pt), goal), goal};
            }
            case "BuildingGotFurnitureThemeCount": {
                if (p.length < 1) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                return new int[]{Math.min(ctx.countFurnitureThemes(), goal), goal};
            }
            case "PlayerLevel": {
                if (p.length < 1) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                int lv = optInt(ctx.status, "level");
                return new int[]{Math.min(Math.max(0, lv), goal), goal};
            }
            case "TotalCheckinCount": {
                if (p.length < 1) return null;
                int goal = Math.max(1, parseInt(p[0], 1));
                int cnt = optInt(ctx.checkIn, "showCount");
                return new int[]{Math.min(Math.max(0, cnt), goal), goal};
            }
            case "CharEvolvePhase": {
                if (p.length < 2) return null;
                int needPhase = parseInt(p[1], 2);
                JSONObject c = ctx.charByCharId.get(p[0]);
                boolean ok = c != null && optInt(c, "evolvePhase") >= needPhase;
                return new int[]{ok ? 1 : 0, 1};
            }
            // ==================== 集成战略（全 6 代 76 枚） ====================
            case "Rlv2BpLevel": {
                if (p.length < 2) return null;
                String theme = p[0];
                int goal = Math.max(1, parseInt(p[1], 65));
                JSONObject themeObj = optObj(ctx.rlv2Outer, theme);
                JSONObject bp = optObj(themeObj, "bp");
                if (bp == null) return new int[]{0, goal};
                int point = optInt(bp, "point");
                int lv = 0;
                List<int[]> milestones = rlv2Milestones().get(theme);
                if (milestones != null) {
                    for (int[] ms : milestones) {
                        if (point >= ms[1] && ms[0] > lv) {
                            lv = ms[0];
                        }
                    }
                }
                JSONObject reward = bp.getJSONObject("reward");
                if (reward != null && reward.size() > lv) {
                    lv = reward.size();
                }
                return new int[]{Math.min(lv, goal), goal};
            }
            case "Rlv2CollectRelic": {
                if (p.length < 2) return null;
                String theme = p[0];
                int goal = Math.max(1, parseInt(p[1], 100));
                JSONObject themeObj = ctx.rlv2Outer == null ? null : ctx.rlv2Outer.getJSONObject(theme);
                JSONObject collect = themeObj == null ? null : themeObj.getJSONObject("collect");
                JSONObject relic = collect == null ? null : collect.getJSONObject("relic");
                int cnt = countStateGe1(relic);
                return new int[]{Math.min(cnt, goal), goal};
            }
            case "Rlv2EndingCollect": {
                if (p.length < 2) return null;
                String theme = p[0];
                int goal = Math.max(1, parseInt(p[1], 2));
                JSONObject themeObj = optObj(ctx.rlv2Outer, theme);
                if (themeObj == null) return new int[]{0, goal};
                Set<String> bookKeys = new HashSet<>();
                JSONObject collect = optObj(themeObj, "collect");
                JSONObject endBook = optObj(collect, "endBook");
                if (endBook != null) {
                    for (String k : endBook.keySet()) {
                        Object v = endBook.get(k);
                        if (v instanceof JSONObject) {
                            if (optInt((JSONObject) v, "state") >= 1) bookKeys.add(k);
                        } else if (safeInt(v) > 0) {
                            bookKeys.add(k);
                        }
                    }
                }
                int cntBook = bookKeys.size();
                int cntRec = 0;
                JSONObject record = optObj(themeObj, "record");
                JSONObject endingCnt = optObj(record, "endingCnt");
                if (endingCnt != null) {
                    Set<String> distinctEndings = new HashSet<>();
                    collectPositiveNestedKeys(endingCnt, distinctEndings);
                    cntRec = distinctEndings.size();
                }
                int cnt = Math.max(cntBook, cntRec);
                return new int[]{Math.min(cnt, goal), goal};
            }
            case "Rlv2UnlockBand": {
                if (p.length < 2) return null;
                String theme = p[0];
                int goal = Math.max(1, parseInt(p[1], 4));
                JSONObject themeObj = ctx.rlv2Outer == null ? null : ctx.rlv2Outer.getJSONObject(theme);
                JSONObject collect = themeObj == null ? null : themeObj.getJSONObject("collect");
                JSONObject band = collect == null ? null : collect.getJSONObject("band");
                int cnt = countStateGe1(band);
                return new int[]{Math.min(cnt, goal), goal};
            }
            case "Rlv2GetTeamReward": {
                if (p.length < 2) return null;
                String theme = p[0];
                int goal = Math.max(1, parseInt(p[1], 3));
                JSONObject themeObj = ctx.rlv2Outer == null ? null : ctx.rlv2Outer.getJSONObject(theme);
                JSONObject monthTeam = themeObj == null ? null : themeObj.getJSONObject("monthTeam");
                JSONObject reward = monthTeam == null ? null : monthTeam.getJSONObject("reward");
                int cnt = reward == null ? 0 : reward.size();
                return new int[]{Math.min(cnt, goal), goal};
            }
            case "Rlv2EndingWithModeGrade": {
                if (p.length < 3) return null;
                String theme = p[0];
                String[] modes = p[1].split("[,;]");
                int targetGrade = parseInt(p[2], 4);
                JSONObject themeObj = ctx.rlv2Outer == null ? null : ctx.rlv2Outer.getJSONObject(theme);
                JSONObject collect = themeObj == null ? null : themeObj.getJSONObject("collect");
                JSONObject modeGrade = collect == null ? null : collect.getJSONObject("modeGrade");
                boolean ok = false;
                if (modeGrade != null) {
                    for (String mode : modes) {
                        if (mode == null || mode.trim().isEmpty()) continue;
                        JSONObject grades = modeGrade.getJSONObject(mode.trim());
                        if (grades == null) continue;
                        for (String gKey : grades.keySet()) {
                            int g = parseInt(gKey, -1);
                            if (g >= targetGrade) {
                                JSONObject gObj = optObj(grades, gKey);
                                if (gObj != null && optInt(gObj, "state") >= 2) {
                                    ok = true;
                                    break;
                                }
                            }
                        }
                        if (ok) break;
                    }
                }
                return new int[]{ok ? 1 : 0, 1};
            }
            case "Rlv2PassNode":
                return evalRlv2MedalCnt(ctx, p, "passNode", 1);
            case "Rlv2PassNodeStrict":
                return evalRlv2MedalCnt(ctx, p, "passNodeStrict", 1);
            case "Rlv2PassZone":
                return evalRlv2MedalCnt(ctx, p, "passZone3", 2);
            case "Rlv2Recruit":
                return evalRlv2MedalCnt(ctx, p, "recruit", 1);
            case "Rlv2FinishBattleWithSpecChar":
                return evalRlv2MedalCnt(ctx, p, "specCharWin", 3);
            case "Rlv2GainCapsule":
                return evalRlv2MedalCnt(ctx, p, "gainCapsule", 1);
            case "Rlv2CompleteNodeMission":
                return evalRlv2MedalCnt(ctx, p, "completeMission", 1);
            case "Rlv2TotemResonance":
                return evalRlv2MedalCnt(ctx, p, "totemResonance", 1);
            case "PermUpgrade":
                return evalRlv2MedalCnt(ctx, p, "permUpgrade", 1);
            case "UseAlchemy":
                return evalRlv2MedalCnt(ctx, p, "useAlchemy", 1);
            case "Rlv2CopperDraw":
                return evalRlv2MedalCnt(ctx, p, "copperDraw", 1);
            case "Rlv2SpecialZoneEnter":
                return evalRlv2MedalCnt(ctx, p, "specialZoneEnter", 1);
            case "Rlv2MoveByScrap":
                return evalRlv2MedalCnt(ctx, p, "moveByScrap", 1);
            case "Rlv2KillWeather":
                return evalRlv2MedalCnt(ctx, p, "killWeather", 1);
            // ==================== 危机合约 V2 与全息作战矩阵（73 枚） ====================
            case "CrisisV2DimScoreTotal": {
                if (p.length < 4) return null;
                String seasonId = p[0];
                String rawMapId = p[1];
                String[] dims = p[2].split(";");
                int goal = Math.max(1, parseInt(p[3], 300));
                JSONObject season = ctx.crisisV2Seasons == null ? null : ctx.crisisV2Seasons.getJSONObject(seasonId);
                JSONObject permMap = resolveCrisisV2PermanentMap(season, rawMapId);
                if (permMap == null) return new int[]{0, goal};
                int sumDims = sumCrisisV2DimScores(permMap.get("scoreSingle"), dims);
                int totalScore = readCrisisV2ScoreTotal(permMap.get("scoreTotal"));
                int cur = Math.max(sumDims, totalScore);
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "CrisisV2DimScoreSome": {
                if (p.length < 4) return null;
                String seasonId = p[0];
                String rawMapId = p[1];
                String[] dims = p[2].split(";");
                int goal = Math.max(1, parseInt(p[3], 100));
                JSONObject season = ctx.crisisV2Seasons == null ? null : ctx.crisisV2Seasons.getJSONObject(seasonId);
                JSONObject permMap = resolveCrisisV2PermanentMap(season, rawMapId);
                if (permMap == null) return new int[]{0, goal};
                int maxDim = maxCrisisV2DimScore(permMap.get("scoreSingle"), dims);
                return new int[]{Math.min(Math.max(0, maxDim), goal), goal};
            }
            case "CrisisV2NodeSome": {
                if (p.length < 3) return null;
                String seasonId = p[0];
                String[] tokens = p[1].split(";");
                int goal = Math.max(1, parseInt(p[2], 1));
                JSONObject season = ctx.crisisV2Seasons == null ? null : ctx.crisisV2Seasons.getJSONObject(seasonId);
                if (season == null) return new int[]{0, goal};
                int matched = 0;
                for (String token : tokens) {
                    if (token == null || token.isEmpty()) continue;
                    if (isCrisisV2NodeDone(season, token)) {
                        matched++;
                    }
                }
                return new int[]{Math.min(matched, goal), goal};
            }
            case "CrisisV2UseAssist": {
                if (p.length < 2) return null;
                String seasonId = p[0];
                int goal = Math.max(1, parseInt(p[1], 5));
                JSONObject season = ctx.crisisV2Seasons == null ? null : ctx.crisisV2Seasons.getJSONObject(seasonId);
                int cnt = readCrisisV2AssistCount(season);
                return new int[]{Math.min(Math.max(0, cnt), goal), goal};
            }
            case "RecalRuneStageScoreSome": {
                if (p.length < 3) return null;
                String seasonId = p[0];
                String stageId = p[1];
                int goal = Math.max(1, parseInt(p[2], 8));
                JSONObject season = ctx.recalRuneSeasons == null ? null : ctx.recalRuneSeasons.getJSONObject(seasonId);
                if (season == null) return new int[]{0, goal};
                JSONObject stages = season.getJSONObject("stage");
                if (stages == null) stages = season.getJSONObject("stages");
                if (stages == null) return new int[]{0, goal};
                JSONObject st = optObj(stages, stageId);
                if (st == null && stageId.startsWith("level_")) {
                    st = optObj(stages, stageId.substring("level_".length()));
                }
                int rec = optInt(st, "record");
                return new int[]{Math.min(Math.max(0, rec), goal), goal};
            }
            // ==================== 生息演算 SANDBOX_V3（sandbox_2）13 枚蚀刻章 ====================
            case "Sbv3BaseUpgrade": {
                // unlockParam = [topic, goal]；进度 = base.level
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 5));
                JSONObject st = ctx.sandboxV3(p[0]);
                int cur = st == null ? 0 : optInt(optObj(st, "base"), "level");
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "Sbv3QuestFinish": {
                // unlockParam = [topic, questId]；quest.pending 中 state>=1 或 quest.complete 含该 id → 1/1
                if (p.length < 2) return null;
                JSONObject st = ctx.sandboxV3(p[0]);
                return new int[]{sbx3QuestDone(st, p[1]) ? 1 : 0, 1};
            }
            case "Sbv3BattleTaskCount": {
                // unlockParam = [topic, goal]；进度 = collect.pending.achievement.achieve_3_26[0]（任务完成数）
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 20));
                JSONObject st = ctx.sandboxV3(p[0]);
                return new int[]{sbx3AchievementProgress(st, "achieve_3_26", goal), goal};
            }
            case "Sbv3GainCookbook": {
                // unlockParam = [topic, goal]；进度 = 食谱总数（S1 48/49/151/152/153/195 抓包：val=5/6/7/8/9/10 ==
                // inventory.cookbook.size()）；初始 4 个基础食谱时 val 保持 0（官方起始 0、首个新食谱后直接跳到 5）。
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 10));
                JSONObject st = ctx.sandboxV3(p[0]);
                int cur = 0;
                if (st != null) {
                    JSONObject inv = optObj(st, "inventory");
                    JSONArray cb = inv == null ? null : optArr(inv, "cookbook");
                    int n = cb == null ? 0 : cb.size();
                    cur = n <= 4 ? 0 : n;
                }
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "Sbv3ElectricScore": {
                // unlockParam = [topic, goal]；进度 = achieve_2_3[0]（能源产能累计；实测 101→1015、106→1060）
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 3000));
                JSONObject st = ctx.sandboxV3(p[0]);
                return new int[]{sbx3AchievementProgress(st, "achieve_2_3", goal), goal};
            }
            case "Sbv3ClearDebris": {
                // unlockParam = [topic, goal]；进度 = base.debris.size()（已清理地块数）
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 43));
                JSONObject st = ctx.sandboxV3(p[0]);
                int cur = 0;
                if (st != null) {
                    JSONArray debris = optArr(optObj(st, "base"), "debris");
                    cur = debris == null ? 0 : debris.size();
                }
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "Sbv3PassDungeon": {
                // unlockParam = [topic, goal, minDifficulty]；UNKNOWN：抓包 val 恒 0。
                // 暂取 max(0, #{dungeon.difficulty.*.state>=1} - 1)（初始 difficulty_0.state=1 → 0）
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 3));
                JSONObject st = ctx.sandboxV3(p[0]);
                int cur = 0;
                if (st != null) {
                    JSONObject dun = optObj(st, "dungeon");
                    int built = countStateGe1(dun == null ? null : optObj(dun, "difficulty"));
                    cur = Math.max(0, built - 1);
                }
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "Sbv3DeployBuilding": {
                // unlockParam = [topic, trapType, goal]；进度 = base.building 中该 trapType 的不同建筑数
                if (p.length < 3) return null;
                int goal = Math.max(1, parseInt(p[2], 3));
                JSONObject st = ctx.sandboxV3(p[0]);
                int cur = sbx3DeployBuildingCount(st, p[1]);
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "Sbv3TechUnlock": {
                // unlockParam = [topic, goal]；进度 = tech.unlock.size()
                if (p.length < 2) return null;
                int goal = Math.max(1, parseInt(p[1], 30));
                JSONObject st = ctx.sandboxV3(p[0]);
                int cur = 0;
                if (st != null) {
                    JSONArray unlock = optArr(optObj(st, "tech"), "unlock");
                    cur = unlock == null ? 0 : unlock.size();
                }
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            case "Sbv3DungeonKillEnemyType": {
                // unlockParam = [topic, minDifficulty, enemyType, goal]；
                // UNKNOWN：待开发区(dungeon)战斗未模拟 → 读 userData.sandboxPermMeta.bossKillsByDiff（difficulty → 累计 BOSS 击杀），缺省 0
                if (p.length < 4) return null;
                int goal = Math.max(1, parseInt(p[3], 3));
                int minDiff = parseInt(p[1], 0);
                int cur = sbx3BossKills(ctx.sandboxPermMeta, minDiff);
                return new int[]{Math.min(Math.max(0, cur), goal), goal};
            }
            default:
                return null;
        }
    }

    // ==================== 生息演算 SANDBOX_V3 奖章评估辅助（null 安全，任何缺节点都不抛异常） ====================

    /** 是否生息演算 SANDBOX_V3 奖章（medal_sandbox_2_ 前缀，共 13 枚）。 */
    private static boolean isSandboxV3MedalId(String medalId) {
        return medalId != null && medalId.startsWith(SANDBOX_V3_MEDAL_PREFIX);
    }

    /**
     * 沙盒 V3 成就进度：collect.pending.achievement.&lt;id&gt; = [cur, goal]；若已在 complete.achievement 则视为达标。
     * 返回 clamp 到 [0, goal] 的当前值；缺节点返回 0。
     */
    private static int sbx3AchievementProgress(JSONObject st, String achId, int goal) {
        if (st == null || achId == null || achId.isEmpty()) return 0;
        JSONObject collect = optObj(st, "collect");
        if (collect == null) return 0;
        JSONObject pending = optObj(collect, "pending");
        JSONObject achPending = optObj(pending, "achievement");
        JSONArray p = achPending == null ? null : optArr(achPending, achId);
        if (p != null && !p.isEmpty()) {
            return Math.min(goal, Math.max(0, optIntAt(p, 0)));
        }
        JSONObject complete = optObj(collect, "complete");
        JSONArray completeAch = complete == null ? null : optArr(complete, "achievement");
        if (completeAch != null && completeAch.contains(achId)) return goal;
        return 0;
    }

    /** 沙盒 V3 任务是否完成：quest.pending 里 id 匹配且 state>=1，或 quest.complete 含该 id。 */
    private static boolean sbx3QuestDone(JSONObject st, String questId) {
        if (st == null || questId == null || questId.isEmpty()) return false;
        JSONObject quest = optObj(st, "quest");
        if (quest == null) return false;
        JSONArray pending = optArr(quest, "pending");
        if (pending != null) {
            for (int i = 0; i < pending.size(); i++) {
                Object raw = pending.get(i);
                if (!(raw instanceof JSONObject)) continue;
                JSONObject q = (JSONObject) raw;
                if (questId.equals(q.getString("id")) && optInt(q, "state") >= 1) return true;
            }
        }
        Object complete = quest.get("complete");
        if (complete instanceof JSONArray) {
            return ((JSONArray) complete).contains(questId);
        }
        if (complete instanceof JSONObject) {
            return ((JSONObject) complete).containsKey(questId);
        }
        return false;
    }

    /** 沙盒 V3：base.building 中属于指定 trapType 的不同建筑（itemId）数量。 */
    private static int sbx3DeployBuildingCount(JSONObject st, String trapType) {
        if (st == null || trapType == null || trapType.isEmpty()) return 0;
        JSONObject base = optObj(st, "base");
        JSONObject building = base == null ? null : optObj(base, "building");
        if (building == null || building.isEmpty()) return 0;
        Map<String, String> itemToType = sandboxBaseTrapItemTypes();
        int cnt = 0;
        for (String itemId : building.keySet()) {
            Object v = building.get(itemId);
            int placed = 0;
            if (v instanceof JSONArray) {
                placed = ((JSONArray) v).size();
            } else {
                placed = safeInt(v);
            }
            if (placed <= 0) continue;
            String type = itemToType.get(itemId);
            // 未知 itemId 不计数（避免把非建筑物资算进装饰类）
            if (type != null && trapType.equals(type)) {
                cnt++;
            }
        }
        return cnt;
    }

    /** baseTrapData：itemId → trapType（表缺失时返回空 map，安全降级为 0 进度）。 */
    private static Map<String, String> sandboxBaseTrapItemTypes() {
        Map<String, String> cached = SBX3_TRAP_ITEM_TYPE;
        if (cached != null) return cached;
        synchronized (MedalHelper.class) {
            if (SBX3_TRAP_ITEM_TYPE != null) return SBX3_TRAP_ITEM_TYPE;
            Map<String, String> map = new HashMap<>();
            try {
                JSONObject tbl = readExcelJson("sandbox_perm_table.json");
                JSONObject detail = tbl == null ? null : optObj(tbl, "detail");
                JSONObject v3 = detail == null ? null : optObj(detail, "SANDBOX_V3");
                JSONObject s2 = v3 == null ? null : optObj(v3, "sandbox_2");
                JSONObject baseTrap = s2 == null ? null : optObj(s2, "baseTrapData");
                if (baseTrap != null) {
                    for (String k : baseTrap.keySet()) {
                        JSONObject t = optObj(baseTrap, k);
                        if (t == null) continue;
                        String itemId = t.getString("itemId");
                        String trapType = t.getString("trapType");
                        if (itemId != null && !itemId.isEmpty() && trapType != null && !trapType.isEmpty()) {
                            map.put(itemId, trapType);
                        }
                    }
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[MedalHelper] 读取 sandbox baseTrapData 失败: {}", e.toString());
            }
            SBX3_TRAP_ITEM_TYPE = map;
            return map;
        }
    }

    /**
     * 沙盒 V3 待开发区 BOSS 击杀累计：userData.sandboxPermMeta.bossKillsByDiff = {difficulty: count}，
     * 返回 difficulty >= minDifficulty 的累计数（缺省/节点缺失 = 0）。
     * 注：待开发区战斗尚未在沙盒引擎中模拟，该字段当前不会被写入（UNKNOWN，留待 dungeon 实现）。
     */
    private static int sbx3BossKills(JSONObject meta, int minDifficulty) {
        if (meta == null) return 0;
        JSONObject byDiff = optObj(meta, "bossKillsByDiff");
        if (byDiff == null || byDiff.isEmpty()) return 0;
        int sum = 0;
        for (String k : byDiff.keySet()) {
            int d = parseInt(k, -1);
            if (d >= 0 && d >= minDifficulty) {
                sum += Math.max(0, safeInt(byDiff.get(k)));
            }
        }
        return sum;
    }

    private static int[] evalRlv2MedalCnt(EvalContext ctx, String[] p, String cntKey, int goalIdx) {
        if (p.length <= goalIdx) return null;
        String theme = p[0];
        int goal = Math.max(1, parseInt(p[goalIdx], 1));
        JSONObject themeObj = ctx.rlv2Outer == null ? null : ctx.rlv2Outer.getJSONObject(theme);
        JSONObject record = themeObj == null ? null : themeObj.getJSONObject("record");
        JSONObject medalCnt = record == null ? null : record.getJSONObject("medalCnt");
        int cur = medalCnt == null ? 0 : safeInt(medalCnt.get(cntKey));
        return new int[]{Math.min(Math.max(0, cur), goal), goal};
    }

    private static String stripLevelPrefix(String mapId) {
        if (mapId == null) return "";
        return mapId.startsWith("level_") ? mapId.substring("level_".length()) : mapId;
    }

    private static JSONObject resolveCrisisV2PermanentMap(JSONObject season, String rawMapId) {
        if (season == null) return null;
        JSONObject perm = season.getJSONObject("permanent");
        if (perm == null) return null;
        String stripped = stripLevelPrefix(rawMapId);
        if (perm.get(stripped) instanceof JSONObject) {
            return perm.getJSONObject(stripped);
        }
        if (rawMapId != null && perm.get(rawMapId) instanceof JSONObject) {
            return perm.getJSONObject(rawMapId);
        }
        return perm;
    }

    private static int readCrisisV2ScoreTotal(Object scoreTotalObj) {
        if (scoreTotalObj instanceof Number) {
            return ((Number) scoreTotalObj).intValue();
        }
        if (scoreTotalObj instanceof JSONArray) {
            JSONArray arr = (JSONArray) scoreTotalObj;
            int sum = 0;
            for (int i = 0; i < arr.size(); i++) {
                sum += Math.max(0, optIntAt(arr, i));
            }
            return sum;
        }
        return 0;
    }

    private static int readDimScore(Object scoreSingleObj, int dimIdx) {
        if (scoreSingleObj instanceof JSONArray) {
            return optIntAt((JSONArray) scoreSingleObj, dimIdx);
        }
        if (scoreSingleObj instanceof JSONObject) {
            return optInt((JSONObject) scoreSingleObj, String.valueOf(dimIdx));
        }
        return 0;
    }

    private static int sumCrisisV2DimScores(Object scoreSingleObj, String[] dims) {
        if (scoreSingleObj == null || dims == null) return 0;
        int sum = 0;
        for (String d : dims) {
            int idx = parseInt(d, -1);
            if (idx >= 0) {
                sum += Math.max(0, readDimScore(scoreSingleObj, idx));
            }
        }
        return sum;
    }

    private static int maxCrisisV2DimScore(Object scoreSingleObj, String[] dims) {
        if (scoreSingleObj == null || dims == null) return 0;
        int max = 0;
        for (String d : dims) {
            int idx = parseInt(d, -1);
            if (idx >= 0) {
                int v = readDimScore(scoreSingleObj, idx);
                if (v > max) max = v;
            }
        }
        return max;
    }

    private static boolean isCrisisV2NodeValueDone(Object v) {
        if (v == null) return false;
        if (v instanceof Number) {
            return ((Number) v).intValue() >= 1;
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        if (v instanceof String) {
            String s = ((String) v).trim().toUpperCase();
            return "COMPLETED".equals(s) || "CLAIMED".equals(s) || "ACTIVED".equals(s)
                    || "ACTIVE".equals(s) || "COMPLETE".equals(s)
                    || "FINISHED".equals(s) || "1".equals(s) || "2".equals(s);
        }
        if (v instanceof JSONObject) {
            JSONObject obj = (JSONObject) v;
            if (isCrisisV2NodeValueDone(obj.get("state"))) return true;
            return isCrisisV2NodeValueDone(obj.get("status"));
        }
        return false;
    }

    private static boolean isCrisisV2NodeDone(JSONObject season, String token) {
        int sep = token.indexOf('^');
        String rawMapId = sep >= 0 ? token.substring(0, sep) : "";
        String nodeId = sep >= 0 ? token.substring(sep + 1) : token;
        String strippedMapId = stripLevelPrefix(rawMapId);

        JSONObject mapObj = null;
        JSONObject temp = season.getJSONObject("temporary");
        if (temp != null && !strippedMapId.isEmpty()) {
            if (temp.get(strippedMapId) instanceof JSONObject) {
                mapObj = temp.getJSONObject(strippedMapId);
            } else if (temp.get(rawMapId) instanceof JSONObject) {
                mapObj = temp.getJSONObject(rawMapId);
            }
        }
        if (mapObj == null) {
            JSONObject perm = season.getJSONObject("permanent");
            if (perm != null) {
                if (!strippedMapId.isEmpty() && perm.get(strippedMapId) instanceof JSONObject) {
                    mapObj = perm.getJSONObject(strippedMapId);
                } else if (!rawMapId.isEmpty() && perm.get(rawMapId) instanceof JSONObject) {
                    mapObj = perm.getJSONObject(rawMapId);
                } else if (strippedMapId.isEmpty() || strippedMapId.endsWith("-01")) {
                    mapObj = perm;
                }
            }
        }
        if (mapObj == null) return false;

        String[] buckets = {"runePack", "challenge", "reward"};
        for (String bucketName : buckets) {
            JSONObject bucket = mapObj.getJSONObject(bucketName);
            if (bucket == null) continue;
            if (isCrisisV2NodeValueDone(bucket.get(nodeId))) return true;
            if (isCrisisV2NodeValueDone(bucket.get(token))) return true;
        }
        return false;
    }

    private static int readCrisisV2AssistCount(JSONObject season) {
        if (season == null) return 0;
        Object socialObj = season.get("social");
        if (socialObj instanceof Number) {
            return ((Number) socialObj).intValue();
        }
        if (socialObj instanceof JSONObject) {
            JSONObject s = (JSONObject) socialObj;
            if (s.containsKey("assistCnt")) return optInt(s, "assistCnt");
            if (s.containsKey("assistCount")) return optInt(s, "assistCount");
            if (s.containsKey("cnt")) return optInt(s, "cnt");
            if (s.containsKey("count")) return optInt(s, "count");
        }
        return 0;
    }

    private static JSONObject optObj(JSONObject obj, String key) {
        if (obj == null || key == null) return null;
        Object v = obj.get(key);
        return (v instanceof JSONObject) ? (JSONObject) v : null;
    }

    private static JSONArray optArr(JSONObject obj, String key) {
        if (obj == null || key == null) return null;
        Object v = obj.get(key);
        return (v instanceof JSONArray) ? (JSONArray) v : null;
    }

    private static int optInt(JSONObject obj, String key) {
        if (obj == null || key == null) return 0;
        return safeInt(obj.get(key));
    }

    private static int optIntAt(JSONArray arr, int idx) {
        if (arr == null || idx < 0 || idx >= arr.size()) return 0;
        return safeInt(arr.get(idx));
    }

    private static long optLong(JSONObject obj, String key) {
        if (obj == null || key == null) return 0L;
        Object v = obj.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof Boolean) return ((Boolean) v) ? 1L : 0L;
        if (v instanceof String) {
            try {
                return Long.parseLong(((String) v).trim());
            } catch (Exception ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static int safeInt(Object v) {
        if (v == null) return 0;
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof String) return parseInt(((String) v).trim(), 0);
        if (v instanceof JSONObject) {
            JSONObject obj = (JSONObject) v;
            int sum = 0;
            for (String k : obj.keySet()) {
                sum += Math.max(0, safeInt(obj.get(k)));
            }
            return sum;
        }
        if (v instanceof JSONArray) {
            return ((JSONArray) v).size();
        }
        return 0;
    }

    /**
     * 兼容两层嵌套（如 endingCnt = {"EASY":{"ro2_ending_1":1}}）与扁平结构，收集所有正计数对应的唯一叶子键。
     */
    private static void collectPositiveNestedKeys(JSONObject map, Set<String> out) {
        if (map == null || out == null) return;
        for (String k : map.keySet()) {
            Object v = map.get(k);
            if (v instanceof JSONObject) {
                JSONObject sub = (JSONObject) v;
                if (sub.containsKey("state") && !(sub.get("state") instanceof JSONObject)) {
                    if (safeInt(sub.get("state")) >= 1) {
                        out.add(k);
                    }
                } else {
                    collectPositiveNestedKeys(sub, out);
                }
            } else if (safeInt(v) > 0) {
                out.add(k);
            }
        }
    }

    private static int countStateGe1(JSONObject map) {
        if (map == null || map.isEmpty()) return 0;
        int cnt = 0;
        for (String k : map.keySet()) {
            Object v = map.get(k);
            if (v instanceof JSONObject) {
                if (safeInt(((JSONObject) v).get("state")) >= 1) {
                    cnt++;
                }
            } else if (safeInt(v) >= 1) {
                cnt++;
            }
        }
        return cnt;
    }

    private static boolean hasItem(EvalContext ctx, String itemId, int goal) {
        if (itemId == null || itemId.isEmpty()) return false;
        if (itemId.contains("@")) {
            return ctx.skinChars != null && optInt(ctx.skinChars, itemId) > 0;
        }
        if (itemId.startsWith("bg_")) {
            JSONObject bg = optObj(ctx.bgBgs, itemId);
            return bg != null && optLong(bg, "unlock") > 0;
        }
        if (itemId.startsWith("tm_")) {
            JSONObject tm = optObj(ctx.homeThemes, itemId);
            return tm != null && optLong(tm, "unlock") > 0;
        }
        if (itemId.startsWith("furni_")) {
            JSONObject f = optObj(ctx.furniture, itemId);
            return f != null && optInt(f, "count") >= goal;
        }
        if (itemId.startsWith("avatar_")) {
            return ctx.avatarIcons != null && ctx.avatarIcons.get(itemId) != null;
        }
        if (ctx.inventory != null && optInt(ctx.inventory, itemId) >= goal) {
            return true;
        }
        // 信物被消耗用于提升潜能时的兜底回溯（如 p_char_405_absin）
        if (itemId.startsWith("p_char_")) {
            String cid = itemId.substring(2);
            JSONObject c = ctx.charByCharId.get(cid);
            if (c != null && optInt(c, "potentialRank") >= goal) {
                return true;
            }
        }
        return false;
    }

    private static void applyEvalResult(MedalDef def, int cur, int goal, long nowTs,
                                        JSONObject medals, Map<String, JSONObject> changed,
                                        List<String> newlyUnlocked) {
        JSONObject existing = optObj(medals, def.medalId);
        // 保护已有数据：fts > 0 已解锁的老蚀刻章绝不覆盖 fts / rts
        if (existing != null && optLong(existing, "fts") > 0) {
            return;
        }
        boolean originOk = def.originMedal == null || isUnlocked(medals, def.originMedal);
        if (cur >= goal && originOk) {
            JSONObject entry = new JSONObject(true);
            entry.put("id", def.medalId);
            entry.put("val", buildVal(goal, goal));
            entry.put("fts", nowTs);
            entry.put("rts", -1);
            medals.put(def.medalId, entry);
            changed.put(def.medalId, entry);
            newlyUnlocked.add(def.medalId);
            return;
        }
        // 未达成：仅当进度 > 0 或节点已存在且进度变化时更新，避免写入大量 0/goal 噪声节点。
        // 例外：生息演算 SANDBOX_V3 奖章（medal_sandbox_2_ 前缀）即使进度 0 也要落节点 ——
        // 官方 sync 初始 13 枚齐全（01 val=[]、其余 val=[[0,goal]]、fts/rts=-1）。
        // 仅限该前缀，其它 ~1500 枚保持“0 不写”行为不变。
        int clamped = Math.min(Math.max(0, cur), goal);
        if (clamped == 0 && existing == null && !isSandboxV3MedalId(def.medalId)) {
            return;
        }
        if (existing != null && valEquals(existing.getJSONArray("val"), clamped, goal)) {
            return;
        }
        JSONObject entry = new JSONObject(true);
        entry.put("id", def.medalId);
        entry.put("val", buildVal(clamped, goal));
        entry.put("fts", -1);
        entry.put("rts", -1);
        medals.put(def.medalId, entry);
        changed.put(def.medalId, entry);
    }

    private static void propagateCompositeMedals(long nowTs, JSONObject medals,
                                                 Map<String, JSONObject> changed,
                                                 List<String> newlyUnlocked,
                                                 String medalIdPrefix) {
        if (COMPOSITE_MEDALS == null || COMPOSITE_MEDALS.isEmpty()) return;
        for (int round = 0; round < 10; round++) {
            boolean anyUnlocked = false;
            for (MedalDef def : COMPOSITE_MEDALS) {
                // 前缀过滤：沙盒端点只评估/解锁 sandbox_2 合成章，避免误触发其它套组母章
                if (medalIdPrefix != null && !def.medalId.startsWith(medalIdPrefix)) continue;
                if (isUnlocked(medals, def.medalId)) continue;
                if (def.originMedal != null && !isUnlocked(medals, def.originMedal)) continue;
                boolean allPreOk = true;
                for (String preId : def.preMedalIdList) {
                    if (!isUnlocked(medals, preId)) {
                        allPreOk = false;
                        break;
                    }
                }
                if (allPreOk) {
                    JSONObject entry = new JSONObject(true);
                    entry.put("id", def.medalId);
                    entry.put("val", new JSONArray());
                    entry.put("fts", nowTs);
                    entry.put("rts", -1);
                    medals.put(def.medalId, entry);
                    changed.put(def.medalId, entry);
                    newlyUnlocked.add(def.medalId);
                    anyUnlocked = true;
                }
            }
            if (!anyUnlocked) break;
        }
    }

    /**
     * 生息演算 SANDBOX_V3 合成章（medal_sandbox_2_01）：前置未齐时也先落空 val 节点
     * （官方 sync 初始：val=[]、fts/rts=-1）。只处理该前缀；若已解锁（fts&gt;0）或已有节点则不覆盖。
     */
    private static void seedSandboxCompositeMedals(JSONObject medals, Map<String, JSONObject> changed) {
        if (medals == null || COMPOSITE_MEDALS == null || COMPOSITE_MEDALS.isEmpty()) return;
        for (MedalDef def : COMPOSITE_MEDALS) {
            if (!isSandboxV3MedalId(def.medalId)) continue;
            if (medals.containsKey(def.medalId)) continue;
            JSONObject entry = new JSONObject(true);
            entry.put("id", def.medalId);
            entry.put("val", new JSONArray());
            entry.put("fts", -1);
            entry.put("rts", -1);
            medals.put(def.medalId, entry);
            changed.put(def.medalId, entry);
        }
    }

    /**
     * 评估所有（或指定前缀的）A 类蚀刻章并回填进度 / 解锁。
     *
     * @param medalIdPrefix 非空时只评估 medalId 以该前缀开头的奖章（沙盒端点传 {@link #SANDBOX_V3_MEDAL_PREFIX}，
     *                      只写 13 枚 sandbox_2 奖章，绝不动其它奖章）；null = 全部（登录回溯 / 通用业务）。
     */
    private static void evaluateAllClassA(JSONObject userData, Map<String, JSONObject> changed,
                                          List<String> newlyUnlocked, String medalIdPrefix) {
        if (userData == null) return;
        ensureLoaded();
        if (ALL_MEDALS == null || ALL_MEDALS.isEmpty()) return;

        long nowTs = ArknightsApplication.getTimestamp();
        JSONObject medals = ensureMedalsMap(userData);
        EvalContext ctx = new EvalContext(userData, nowTs);

        for (MedalDef def : BASE_A_MEDALS) {
            if (medalIdPrefix != null && !def.medalId.startsWith(medalIdPrefix)) continue;
            if (isUnlocked(medals, def.medalId)) continue;
            try {
                int[] res = evalClassA(def, ctx);
                if (res != null) {
                    applyEvalResult(def, res[0], res[1], nowTs, medals, changed, newlyUnlocked);
                }
            } catch (Exception ex) {
                ArknightsApplication.LOGGER.warn("[MedalHelper] 评估蚀刻章 {}({}) 异常: {}",
                        def.medalId, def.template, ex.toString());
            }
        }
        for (MedalDef def : TRIMMED_A_MEDALS) {
            if (medalIdPrefix != null && !def.medalId.startsWith(medalIdPrefix)) continue;
            if (isUnlocked(medals, def.medalId)) continue;
            try {
                int[] res = evalClassA(def, ctx);
                if (res != null) {
                    applyEvalResult(def, res[0], res[1], nowTs, medals, changed, newlyUnlocked);
                }
            } catch (Exception ex) {
                ArknightsApplication.LOGGER.warn("[MedalHelper] 评估镀层蚀刻章 {}({}) 异常: {}",
                        def.medalId, def.template, ex.toString());
            }
        }
        propagateCompositeMedals(nowTs, medals, changed, newlyUnlocked, medalIdPrefix);
        // 沙盒合成章 seed（只对 medal_sandbox_2_ 前缀；登录回溯与沙盒端点都会补齐）
        seedSandboxCompositeMedals(medals, changed);
    }

    private static void mergeMedalDelta(JSONObject modified, Map<String, JSONObject> changed) {
        if (modified == null || changed.isEmpty()) return;
        JSONObject medalDelta = modified.getJSONObject("medal");
        if (medalDelta == null) {
            medalDelta = new JSONObject(true);
            modified.put("medal", medalDelta);
        }
        JSONObject medalsDelta = medalDelta.getJSONObject("medals");
        if (medalsDelta == null) {
            medalsDelta = new JSONObject(true);
            medalDelta.put("medals", medalsDelta);
        }
        for (Map.Entry<String, JSONObject> e : changed.entrySet()) {
            medalsDelta.put(e.getKey(), e.getValue());
        }
    }

    private static JSONArray appendMedalFinishPush(JSONArray existingPushMessage, List<String> newlyUnlocked) {
        if (newlyUnlocked == null || newlyUnlocked.isEmpty()) {
            return existingPushMessage;
        }
        JSONArray push = existingPushMessage == null ? new JSONArray() : existingPushMessage;
        for (int i = 0; i < push.size(); i++) {
            JSONObject item = push.getJSONObject(i);
            if (item != null && "medalFinish".equals(item.getString("path"))) {
                JSONObject payload = item.getJSONObject("payload");
                if (payload == null) {
                    payload = new JSONObject(true);
                    item.put("payload", payload);
                }
                JSONArray idList = payload.getJSONArray("idList");
                if (idList == null) {
                    idList = new JSONArray();
                    payload.put("idList", idList);
                }
                for (String mid : newlyUnlocked) {
                    if (!idList.contains(mid)) {
                        idList.add(mid);
                    }
                }
                return push;
            }
        }
        JSONObject msg = new JSONObject(true);
        msg.put("path", "medalFinish");
        JSONObject payload = new JSONObject(true);
        JSONArray idList = new JSONArray();
        idList.addAll(newlyUnlocked);
        payload.put("idList", idList);
        msg.put("payload", payload);
        push.add(msg);
        return push;
    }

    /**
     * 登录 /account/syncData 时调用：静默回溯补亮所有已达成蚀刻章（不生成 pushMessage）。
     * 返回 true 表示有新增解锁或进度更新，调用方应落库 userDao.setUserData。
     */
    public static boolean syncOnLogin(JSONObject userData) {
        try {
            Map<String, JSONObject> changed = new LinkedHashMap<>();
            List<String> newlyUnlocked = new ArrayList<>();
            evaluateAllClassA(userData, changed, newlyUnlocked, null);
            return !changed.isEmpty();
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MedalHelper] syncOnLogin 异常: {}", e.toString());
            return false;
        }
    }

    /**
     * 业务接口落库前调用：自动检测并点亮新达成或进度变化的蚀刻章，
     * 将增量写入 modified.medal.medals.<medalId>，并将本次新达成的 medalId 追加到 pushMessage。
     */
    public static JSONArray syncAndPutDelta(JSONObject userData, JSONObject modified, JSONArray existingPushMessage) {
        return syncAndPutDelta(userData, modified, existingPushMessage, null);
    }

    /**
     * 仅评估指定前缀的 A 类蚀刻章（medalIdPrefix=null 表示全部），其余与三参版本一致。
     * 生息演算沙盒端点传 {@link #SANDBOX_V3_MEDAL_PREFIX}：只写 13 枚 sandbox_2 奖章。
     * 原因：通用评估会在官方存档上改写 ~470 枚其它奖章的进度（MedalHelper 自身口径），
     * 而官方沙盒响应只下发 sandbox_2 奖章；沙盒端点做前缀过滤可保证其它奖章零变化。
     */
    public static JSONArray syncAndPutDelta(JSONObject userData, JSONObject modified, JSONArray existingPushMessage,
                                            String medalIdPrefix) {
        try {
            Map<String, JSONObject> changed = new LinkedHashMap<>();
            List<String> newlyUnlocked = new ArrayList<>();
            evaluateAllClassA(userData, changed, newlyUnlocked, medalIdPrefix);
            mergeMedalDelta(modified, changed);
            return appendMedalFinishPush(existingPushMessage, newlyUnlocked);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MedalHelper] syncAndPutDelta({}) 异常: {}", medalIdPrefix, e.toString());
            return existingPushMessage;
        }
    }

    /** 兼容三参传入时间戳的重载 */
    public static JSONArray syncAndPutDelta(JSONObject userData, JSONObject modified, long ignoredTs) {
        return syncAndPutDelta(userData, modified, (JSONArray) null);
    }

    // ==================== B 类增量计数通用辅助方法 ====================

    private static JSONArray advanceCounterTemplate(JSONObject userData, String template, int addCnt,
                                                    JSONObject modified, JSONArray existingPushMessage) {
        if (userData == null || addCnt <= 0) return existingPushMessage;
        try {
            ensureLoaded();
            List<MedalDef> defs = BY_TEMPLATE == null ? Collections.emptyList()
                    : BY_TEMPLATE.getOrDefault(template, Collections.emptyList());
            if (defs.isEmpty()) return existingPushMessage;

            long nowTs = ArknightsApplication.getTimestamp();
            JSONObject medals = ensureMedalsMap(userData);
            Map<String, JSONObject> changed = new LinkedHashMap<>();
            List<String> newlyUnlocked = new ArrayList<>();

            for (MedalDef def : defs) {
                if (isUnlocked(medals, def.medalId)) continue;
                int goal = def.unlockParam.length >= 1 ? Math.max(1, parseInt(def.unlockParam[0], 1)) : 1;
                int cur = readCurrentVal(medals.getJSONObject(def.medalId));
                int next = Math.min(cur + addCnt, goal);
                applyEvalResult(def, next, goal, nowTs, medals, changed, newlyUnlocked);
            }
            if (!newlyUnlocked.isEmpty()) {
                propagateCompositeMedals(nowTs, medals, changed, newlyUnlocked, null);
            }
            mergeMedalDelta(modified, changed);
            return appendMedalFinishPush(existingPushMessage, newlyUnlocked);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MedalHelper] advanceCounterTemplate({}) 异常: {}", template, e.toString());
            return existingPushMessage;
        }
    }

    private static int readCurrentVal(JSONObject entry) {
        if (entry == null) return 0;
        JSONArray val = optArr(entry, "val");
        if (val == null || val.isEmpty()) return 0;
        Object first = val.get(0);
        if (!(first instanceof JSONArray)) return 0;
        JSONArray pair = (JSONArray) first;
        if (pair.isEmpty()) return 0;
        return Math.max(0, optIntAt(pair, 0));
    }

    /** 公开招募完成（RecruitCount，12 枚） */
    public static boolean onNormalRecruitFinished(JSONObject userData, int addCnt) {
        return advanceCounterTemplate(userData, "RecruitCount", addCnt, null, null) != null;
    }

    public static JSONArray onNormalRecruitFinished(JSONObject userData, int addCnt,
                                                    JSONObject modified, JSONArray existingPushMessage) {
        return advanceCounterTemplate(userData, "RecruitCount", addCnt, modified, existingPushMessage);
    }

    /** 制造站收取产物（BuildingManufactureProductTimes，5 枚） */
    public static boolean onManufactureProduce(JSONObject userData, int addTimes) {
        return advanceCounterTemplate(userData, "BuildingManufactureProductTimes", addTimes, null, null) != null;
    }

    public static JSONArray onManufactureProduce(JSONObject userData, int addTimes,
                                                 JSONObject modified, JSONArray existingPushMessage) {
        return advanceCounterTemplate(userData, "BuildingManufactureProductTimes", addTimes, modified, existingPushMessage);
    }

    /** 加工站/基建回收产物（BuildingRecycleProductCount，4 枚） */
    public static boolean onWorkshopRecycle(JSONObject userData, int addCnt) {
        return advanceCounterTemplate(userData, "BuildingRecycleProductCount", addCnt, null, null) != null;
    }

    public static JSONArray onWorkshopRecycle(JSONObject userData, int addCnt,
                                              JSONObject modified, JSONArray existingPushMessage) {
        return advanceCounterTemplate(userData, "BuildingRecycleProductCount", addCnt, modified, existingPushMessage);
    }

    /** 满潜干员溢出信物（FullPotentialOverflow，1 枚） */
    public static JSONArray onFullPotentialOverflow(JSONObject userData, int addCnt,
                                                    JSONObject modified, JSONArray existingPushMessage) {
        return advanceCounterTemplate(userData, "FullPotentialOverflow", addCnt, modified, existingPushMessage);
    }

    /** 加工站加工精英材料配方（BuildingWorkshopSynthesisGroupByID，4 枚，按 F_EVOLVE 配方去重计数） */
    public static JSONArray onWorkshopEvolveSynthesis(JSONObject userData, String formulaId,
                                                      JSONObject modified, JSONArray existingPushMessage) {
        if (userData == null || formulaId == null || formulaId.isEmpty()) return existingPushMessage;
        try {
            JSONObject formulas = ArknightsApplication.buildingData;
            JSONObject f = formulas == null ? null : formulas.getJSONObject(formulaId);
            String fType = f == null ? null : f.getString("formulaType");
            if (!"F_EVOLVE".equals(fType)) {
                return existingPushMessage;
            }
            // 存在顶层 _medalMeta.evolveFormulas（不污染 building 节点，syncData 下发前由 account.java 剥离）
            JSONObject meta = userData.getJSONObject("_medalMeta");
            if (meta == null) {
                meta = new JSONObject(true);
                userData.put("_medalMeta", meta);
            }
            JSONArray seen = meta.getJSONArray("evolveFormulas");
            if (seen == null) {
                seen = new JSONArray();
                JSONObject building = userData.getJSONObject("building");
                if (building != null) {
                    Object legacy = building.remove("_medalEvolveFormulas");
                    if (legacy instanceof JSONArray) {
                        seen.addAll((JSONArray) legacy);
                    }
                }
                meta.put("evolveFormulas", seen);
            }
            if (seen.contains(formulaId)) {
                return existingPushMessage;
            }
            seen.add(formulaId);
            return advanceCounterTemplate(userData, "BuildingWorkshopSynthesisGroupByID", 1, modified, existingPushMessage);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[MedalHelper] onWorkshopEvolveSynthesis 异常: {}", e.toString());
            return existingPushMessage;
        }
    }

    public static void onWorkshopEvolveSynthesis(JSONObject userData, String formulaId) {
        onWorkshopEvolveSynthesis(userData, formulaId, null, null);
    }
}
