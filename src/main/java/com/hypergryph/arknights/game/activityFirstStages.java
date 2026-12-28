package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 2026-12-22：全活动「第一关」解锁自愈。
 *
 * <p>问题：retro（记录修复/别传/插曲）里区块解锁后客户端出现「进入剧情」，但点进去提示「未解锁」——
 * 因为这些活动的第一关（通常是 {@code actXXside_st01} 剧情关，少数老活动是 {@code act9d0_01}/{@code a001_01}/{@code st_15-01} 等）
 * 不在玩家存档 {@code dungeon.stages} 里；客户端以存档里是否存在该关记录判断「已解锁」。
 *
 * <p>本类按游戏表自动推导**所有活动（含全部 46 个记录修复区块 + 当前/历史活动）的第一关**：
 * <ul>
 *   <li>活动分组优先用 {@code activity_table.zoneToActivity}（zone→activity），记录修复区块用
 *       {@code retro_table.zoneToRetro}（retroId→zone）；</li>
 *   <li>取该活动编号最小的 zone（zone1），再在 zone 内取第一关：
 *       剧情关（{@code isStoryOnly=true}）自然序最小 → 否则 {@code _01}/{@code -01} 类自然序最小 →
 *       否则无同活动前置条件的关自然序最小；</li>
 *   <li>没有 zoneToActivity 的老活动（如 act4d0/act6d5/act7d5/act11d7，关卡挂在主线 zone 下）按
 *       stageId 前缀补一套；跳过主线 {@code act1mainss}（主线靠正常推图）；</li>
 *   <li>全表推导结果缓存（{@code lastReloadTs} 变化时重算）。</li>
 * </ul>
 *
 * <p>挂载点：{@code account.syncData} / {@code account.syncStatus} 自愈（补建缺失的第一关记录，state=0 表示已解锁未通关，
 * 不改动已有记录/已通关状态）；{@code data/defaultSyncData.json} 模板也预置同一批第一关，新号建号即带。
 */
public final class activityFirstStages {

    private activityFirstStages() {
    }

    private static volatile List<String> CACHED = null;
    private static volatile long CACHED_RELOAD_TS = Long.MIN_VALUE;

    private static void log(String fmt, Object... args) {
        try {
            ArknightsApplication.LOGGER.info(fmt, args);
        } catch (Exception ignore) {
        }
    }

    private static void logWarn(String fmt, Object... args) {
        try {
            ArknightsApplication.LOGGER.warn(fmt, args);
        } catch (Exception ignore) {
        }
    }

    // ------------------------------------------------------------------
    // 自然序比较（act9d0_01 < act10d5_01；st_15-01 等）
    // ------------------------------------------------------------------

    static int compareNatural(String a, String b) {
        if (a == null) {
            return b == null ? 0 : -1;
        }
        if (b == null) {
            return 1;
        }
        int i = 0;
        int j = 0;
        int na = a.length();
        int nb = b.length();
        while (i < na && j < nb) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i;
                int sj = j;
                while (i < na && Character.isDigit(a.charAt(i))) {
                    i++;
                }
                while (j < nb && Character.isDigit(b.charAt(j))) {
                    j++;
                }
                String da = a.substring(si, i).replaceFirst("^0+(?=\\d)", "");
                String db = b.substring(sj, j).replaceFirst("^0+(?=\\d)", "");
                if (da.length() != db.length()) {
                    return da.length() < db.length() ? -1 : 1;
                }
                int cmp = da.compareTo(db);
                if (cmp != 0) {
                    return cmp < 0 ? -1 : 1;
                }
            } else {
                if (ca != cb) {
                    return ca < cb ? -1 : 1;
                }
                i++;
                j++;
            }
        }
        if (i < na) {
            return 1;
        }
        if (j < nb) {
            return -1;
        }
        return a.compareTo(b);
    }

    private static final Comparator<String> NAT = activityFirstStages::compareNatural;

    private static String minNatural(List<String> list) {
        String best = null;
        for (String s : list) {
            if (s == null) {
                continue;
            }
            if (best == null || compareNatural(s, best) < 0) {
                best = s;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------
    // 表加载（优先用已加载静态表；单测/未初始化时读文件）
    // ------------------------------------------------------------------

    private static JSONObject readJson(String rel) {
        try {
            String text = new String(Files.readAllBytes(Paths.get(
                    System.getProperty("user.dir"), rel.replace('/', java.io.File.separatorChar))),
                    StandardCharsets.UTF_8);
            return JSONObject.parseObject(text);
        } catch (Exception e) {
            logWarn("[activityFirstStages] 读表失败 {}: {}", rel, e.toString());
            return null;
        }
    }

    private static JSONObject stagesTable() {
        JSONObject st = ArknightsApplication.stageTable;
        if (st != null && !st.isEmpty()) {
            return st;
        }
        JSONObject raw = readJson("data/excel/stage_table.json");
        return raw == null ? null : raw.getJSONObject("stages");
    }

    private static JSONObject retroTable() {
        JSONObject rt = ArknightsApplication.retroTable;
        if (rt != null && !rt.isEmpty()) {
            return rt;
        }
        return readJson("data/excel/retro_table.json");
    }

    private static JSONObject zoneToActivity() {
        JSONObject raw = readJson("data/excel/activity_table.json");
        return raw == null ? null : raw.getJSONObject("zoneToActivity");
    }

    /** stageId 前缀（下划线前）；没有下划线返回自身。 */
    private static String prefixOf(String stageId) {
        if (stageId == null) {
            return "";
        }
        int i = stageId.indexOf('_');
        return i > 0 ? stageId.substring(0, i) : stageId;
    }

    /**
     * 在一个活动（或记录修复区块）的第一个 zone 里挑「第一关」：
     * 剧情关优先（isStoryOnly，自然序最小）→ 否则 _01/-01 类（自然序最小）→ 否则无同活动前置条件（自然序最小）→ 兜底自然序最小。
     */
    static String pickFirstStage(JSONObject stages, List<String> candidates, String fallbackPrefix) {
        if (stages == null || candidates == null || candidates.isEmpty()) {
            return null;
        }
        List<String> plain = new ArrayList<>();
        for (String s : candidates) {
            if (s != null && !s.contains("#f#")) {
                plain.add(s);
            }
        }
        if (plain.isEmpty()) {
            for (String s : candidates) {
                if (s != null) {
                    plain.add(s);
                }
            }
        }
        // 1) 剧情关优先
        List<String> story = new ArrayList<>();
        for (String s : plain) {
            JSONObject cfg = stages.getJSONObject(s);
            if (cfg != null && cfg.getBooleanValue("isStoryOnly")) {
                story.add(s);
            }
        }
        if (!story.isEmpty()) {
            return minNatural(story);
        }
        // 2) _01 / -01（排除 _ex/_s/_tr/_m/_t 等子关）
        List<String> base = new ArrayList<>();
        for (String s : plain) {
            if (s.matches(".*(_|-)(0?1)([a-z]?)$") && !s.matches(".*_(ex|s|tr|m|t)\\d.*")) {
                base.add(s);
            }
        }
        if (!base.isEmpty()) {
            return minNatural(base);
        }
        // 3) 无同活动前置条件的关（unlockCondition 不引用同前缀 stageId）
        List<String> free = new ArrayList<>();
        String pref = fallbackPrefix == null || fallbackPrefix.isEmpty()
                ? prefixOf(plain.get(0)) : fallbackPrefix;
        for (String s : plain) {
            JSONObject cfg = stages.getJSONObject(s);
            JSONArray cond = cfg == null ? null : cfg.getJSONArray("unlockCondition");
            boolean blockedInAct = false;
            if (cond != null) {
                for (int i = 0; i < cond.size(); i++) {
                    JSONObject c = cond.getJSONObject(i);
                    String dep = c == null ? null : c.getString("stageId");
                    if (dep != null && dep.startsWith(pref)) {
                        blockedInAct = true;
                        break;
                    }
                }
            }
            if (!blockedInAct) {
                free.add(s);
            }
        }
        return minNatural(free.isEmpty() ? plain : free);
    }

    /** 按 zone→分组 表，为每个分组取「编号最小 zone 的第一关」。 */
    private static void collectByGroup(JSONObject stages, JSONObject zoneToGroup,
                                       Set<String> skipGroups, Map<String, String> out) {
        if (stages == null || zoneToGroup == null) {
            return;
        }
        Map<String, Map<String, List<String>>> groupZones = new LinkedHashMap<>();
        for (String sid : stages.keySet()) {
            JSONObject cfg = stages.getJSONObject(sid);
            if (cfg == null) {
                continue;
            }
            String z = cfg.getString("zoneId");
            String g = z == null ? null : zoneToGroup.getString(z);
            if (g == null || g.isEmpty()) {
                continue;
            }
            if (skipGroups != null && skipGroups.contains(g)) {
                continue;
            }
            Map<String, List<String>> zones = groupZones.computeIfAbsent(g, k -> new LinkedHashMap<>());
            zones.computeIfAbsent(z, k -> new ArrayList<>()).add(sid);
        }
        for (Map.Entry<String, Map<String, List<String>>> ge : groupZones.entrySet()) {
            String bestZone = null;
            for (String z : ge.getValue().keySet()) {
                if (bestZone == null || compareNatural(z, bestZone) < 0) {
                    bestZone = z;
                }
            }
            if (bestZone == null) {
                continue;
            }
            String pick = pickFirstStage(stages, ge.getValue().get(bestZone), prefixOf(
                    ge.getValue().get(bestZone).get(0)));
            if (pick != null) {
                out.put(ge.getKey(), pick);
            }
        }
    }

    /**
     * 自动推导所有活动第一关（110 个左右；全表缓存，reload 后失效）。
     * 结果按自然序排序、去重。
     */
    public static List<String> all() {
        long ts = Long.MIN_VALUE;
        try {
            ts = ArknightsApplication.lastReloadTs;
        } catch (Exception ignore) {
        }
        List<String> cached = CACHED;
        if (cached != null && CACHED_RELOAD_TS == ts) {
            return cached;
        }
        synchronized (activityFirstStages.class) {
            cached = CACHED;
            if (cached != null && CACHED_RELOAD_TS == ts) {
                return cached;
            }
            List<String> built = buildAll();
            CACHED = built;
            CACHED_RELOAD_TS = ts;
            return built;
        }
    }

    private static List<String> buildAll() {
        JSONObject stages = stagesTable();
        if (stages == null || stages.isEmpty()) {
            logWarn("[activityFirstStages] stage_table 为空，跳过推导");
            return Collections.emptyList();
        }
        Map<String, String> out = new LinkedHashMap<>();

        // ① 当前/历史活动：activity_table.zoneToActivity（跳过主线 act1mainss）
        Set<String> skip = new LinkedHashSet<>();
        skip.add("act1mainss");
        collectByGroup(stages, zoneToActivity(), skip, out);

        // ② 记录修复（retro）全部 46 个区块：retro_table.zoneToRetro
        JSONObject rt = retroTable();
        JSONObject retroStages = rt == null ? null : rt.getJSONObject("stageList");
        JSONObject z2r = rt == null ? null : rt.getJSONObject("zoneToRetro");
        if (retroStages != null && z2r != null) {
            Map<String, Map<String, List<String>>> retroZones = new LinkedHashMap<>();
            for (String sid : retroStages.keySet()) {
                JSONObject cfg = retroStages.getJSONObject(sid);
                String z = cfg == null ? null : cfg.getString("zoneId");
                String rid = z == null ? null : z2r.getString(z);
                if (rid == null || rid.isEmpty()) {
                    continue;
                }
                retroZones.computeIfAbsent(rid, k -> new LinkedHashMap<>())
                        .computeIfAbsent(z, k -> new ArrayList<>()).add(sid);
            }
            for (Map.Entry<String, Map<String, List<String>>> ge : retroZones.entrySet()) {
                String bestZone = null;
                for (String z : ge.getValue().keySet()) {
                    if (bestZone == null || compareNatural(z, bestZone) < 0) {
                        bestZone = z;
                    }
                }
                if (bestZone == null) {
                    continue;
                }
                List<String> cand = ge.getValue().get(bestZone);
                String pick = pickFirstStage(stages, cand, prefixOf(cand.get(0)));
                if (pick != null) {
                    out.put("retro:" + ge.getKey(), pick);
                }
            }
        }

        // ③ 老活动兜底：没有 zoneToActivity 映射（关卡挂在 main_X zone 下）的 act 前缀，如 act4d0/act6d5/act7d5/act11d7
        Set<String> coveredPrefixes = new LinkedHashSet<>();
        for (String v : out.values()) {
            coveredPrefixes.add(prefixOf(v));
        }
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        for (String sid : stages.keySet()) {
            JSONObject cfg = stages.getJSONObject(sid);
            if (cfg == null || !"ACTIVITY".equals(cfg.getString("stageType"))) {
                continue;
            }
            int us = sid.indexOf('_');
            if (us <= 0) {
                continue;
            }
            String pref = sid.substring(0, us);
            if (pref.indexOf('-') >= 0 || coveredPrefixes.contains(pref) || skip.contains(pref)) {
                continue;
            }
            legacy.computeIfAbsent(pref, k -> new ArrayList<>()).add(sid);
        }
        for (Map.Entry<String, List<String>> e : legacy.entrySet()) {
            String pick = pickFirstStage(stages, e.getValue(), e.getKey());
            if (pick != null) {
                out.put("legacy:" + e.getKey(), pick);
            }
        }

        TreeSet<String> uniq = new TreeSet<>(NAT);
        uniq.addAll(out.values());
        List<String> res = new ArrayList<>(uniq);
        log("[activityFirstStages] 全活动第一关 {} 个（活动/记录修复/老活动分组 {}）", res.size(), out.size());
        return res;
    }

    /** 仅测试/诊断用：返回 分组→第一关 映射。 */
    public static Map<String, String> mapping() {
        List<String> ids = all();
        Map<String, String> m = new LinkedHashMap<>();
        for (String id : ids) {
            m.put(id, id);
        }
        return m;
    }

    /**
     * 修复玩家存档：把缺失的「全活动第一关」记录补进 {@code dungeon.stages}（state=0 已解锁未通关）。
     * <ul>
     *   <li>已存在的关卡记录一律不动（不覆盖已通关/已三星进度）；</li>
     *   <li>幂等：补完后再次调用返回 0；</li>
     *   <li>{@code dungeon}/{@code stages} 缺失时自动创建。</li>
     * </ul>
     * @return 本次新增的第一关记录数
     */
    public static int repair(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        List<String> firstStages;
        try {
            firstStages = all();
        } catch (Exception e) {
            logWarn("[activityFirstStages] 推导第一关失败: {}", e.toString());
            return 0;
        }
        if (firstStages == null || firstStages.isEmpty()) {
            return 0;
        }
        JSONObject dungeon = userData.getJSONObject("dungeon");
        if (dungeon == null) {
            dungeon = new JSONObject(true);
            userData.put("dungeon", dungeon);
        }
        JSONObject stages = dungeon.getJSONObject("stages");
        if (stages == null) {
            stages = new JSONObject(true);
            dungeon.put("stages", stages);
        }
        int fixed = 0;
        List<String> added = new ArrayList<>();
        for (String sid : firstStages) {
            Object existing = stages.get(sid);
            if (existing instanceof JSONObject) {
                continue;
            }
            JSONObject rec = ArknightsApplication.newStageRecord(sid);
            stages.put(sid, rec);
            fixed++;
            if (added.size() < 12) {
                added.add(sid);
            }
        }
        if (fixed > 0) {
            log("[activityFirstStages] 补建全活动第一关 {} 个（共 {} 个；示例 {}）", fixed, firstStages.size(), added);
        }
        return fixed;
    }
}
