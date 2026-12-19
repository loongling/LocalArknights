package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 开局计划（关卡/特训类型/Boss/回合类型调度/每回合敌人 pick）与每回合敌人组生成
 *
 * <p><b>RNG</b>：{@code rngSetup = createRng(deriveSeed(seed, "setup"))}；调度流由 setup 流的内部状态再派生
 * （{@code deriveSeed(rngSetup.state(), "waves:schedule")}）。{@code rngShop} 是独立流（{@code deriveSeed(seed,"shop")}）。
 *
 * <p>生成顺序（必须与上游一致，否则黄金样本对不上）：
 * <ol>
 *   <li>关卡：按 {@code mode.stages} 里 active 且 weight>0 的加权抽（即使外部指定 stage，也消费这次抽取）。</li>
 *   <li>特训类型：involveRandom 类型按名排序 → 洗牌 → 取 n（联机 3 / 单人 2）→ 按 sortId 升序 = {@code factions}。</li>
 *   <li>Boss：{@code mode.bossWeights} 加权抽；隐藏 Boss 仅当模式有 hiddenRound 时按 {@code hiddenBossWeights} 抽。</li>
 *   <li>调度：每个选中类型占 count 个槽（单人取 countSingle），SPECIAL 填满 maxLevelCnt(15)，洗牌。</li>
 *   <li>每回合 pick：weighted 选 entry（按类型 + 前后半场），再均匀抽 normal / elite 附件键。</li>
 * </ol>
 */
public final class AutoChessWaves {
    private static final String ACLOON = "enemy_9012_acloon";
    private static final int MAX_ACTION_UNITS = 50;
    private static final int DEFAULT_MAX_LEVEL_CNT = 15;
    private static final double MIN_ACTION_INTERVAL_RATIO = 0.05;

    private AutoChessWaves() {
    }

    // ── 数据模型 ─────────────────────────────────────────────────────────────

    /** 单回合的敌人类型 pick（{@code pickRoundEntry}）。 */
    public static final class RoundPick {
        public int round;
        /** SPECIAL / FLY / TIMES / ELEMENT / DOT / INVISIBLE / REFLECTION / CRITIC / REBORN。 */
        public String type = "SPECIAL";
        /** 特殊敌人 entry key（enemy_*）。 */
        public String key = "";
        public String normal;
        public String elite;
        public boolean fly;
        public boolean firstHalf;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("round", round);
            o.put("type", type);
            o.put("key", key);
            if (normal != null) {
                o.put("normal", normal);
            }
            if (elite != null) {
                o.put("elite", elite);
            }
            o.put("fly", fly);
            o.put("firstHalf", firstHalf);
            return o;
        }

        public static RoundPick fromJson(JSONObject o) {
            if (o == null) {
                return null;
            }
            RoundPick p = new RoundPick();
            p.round = o.getIntValue("round");
            p.type = o.getString("type") == null ? "SPECIAL" : o.getString("type");
            p.key = o.getString("key") == null ? "" : o.getString("key");
            p.normal = o.getString("normal");
            p.elite = o.getString("elite");
            p.fly = o.getBooleanValue("fly");
            p.firstHalf = o.getBooleanValue("firstHalf");
            return p;
        }
    }

    /** 302 f5 / 303 的 {@code AutoChessBattleRoundEnemyInfo} 行（5 字段）。 */
    public static final class RoundEnemy {
        /** 敌人分类序号 1..9（按 pick 的 type；SPECIAL=1, FLY=2, TIMES=3, ELEMENT=4, DOT=5, INVISIBLE=6, REFLECTION=7, CRITIC=8, REBORN=9）。 */
        public int enemyType;
        public String enemyKey = "";
        public int actionIndex;
        public int count;
        public int round;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("enemyType", enemyType);
            o.put("enemyKey", enemyKey);
            o.put("actionIndex", actionIndex);
            o.put("count", count);
            o.put("round", round);
            return o;
        }

        public static RoundEnemy fromJson(JSONObject o) {
            RoundEnemy e = new RoundEnemy();
            e.enemyType = o.getIntValue("enemyType");
            e.enemyKey = o.getString("enemyKey") == null ? "" : o.getString("enemyKey");
            e.actionIndex = o.getIntValue("actionIndex");
            e.count = o.getIntValue("count");
            e.round = o.getIntValue("round");
            return e;
        }
    }

    /** 开局计划（setupMatchWaves 的产物，可序列化；外部显式指定 stage/boss 时覆盖对应字段）。 */
    public static final class Setup {
        public String stageId;
        public List<String> factions = new ArrayList<>();
        public String bossId;
        public String hiddenBossId;
        public List<String> typeSlots = new ArrayList<>();
        /** 下标 = 回合（0 占位 null；1..typeSlots.size()）。 */
        public List<RoundPick> picks = new ArrayList<>();
        /** setup 流在抽完 stage/factions/boss 后的内部状态（uint32）；禁盟约抽样从该状态续抽（与上游同一流）。 */
        public long rngSetupState;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("stageId", stageId);
            JSONArray fa = new JSONArray();
            fa.addAll(factions);
            o.put("factions", fa);
            if (bossId != null) {
                o.put("bossId", bossId);
            }
            if (hiddenBossId != null) {
                o.put("hiddenBossId", hiddenBossId);
            }
            JSONArray ts = new JSONArray();
            ts.addAll(typeSlots);
            o.put("typeSlots", ts);
            JSONArray ps = new JSONArray();
            for (RoundPick p : picks) {
                ps.add(p == null ? null : p.toJson());
            }
            o.put("picks", ps);
            o.put("rngSetupState", rngSetupState);
            return o;
        }

        public static Setup fromJson(JSONObject o) {
            Setup s = new Setup();
            if (o == null) {
                return s;
            }
            s.stageId = o.getString("stageId");
            JSONArray fa = o.getJSONArray("factions");
            if (fa != null) {
                for (int i = 0; i < fa.size(); i++) {
                    s.factions.add(fa.getString(i));
                }
            }
            s.bossId = o.getString("bossId");
            s.hiddenBossId = o.getString("hiddenBossId");
            JSONArray ts = o.getJSONArray("typeSlots");
            if (ts != null) {
                for (int i = 0; i < ts.size(); i++) {
                    s.typeSlots.add(ts.getString(i));
                }
            }
            JSONArray ps = o.getJSONArray("picks");
            if (ps != null) {
                for (int i = 0; i < ps.size(); i++) {
                    s.picks.add(RoundPick.fromJson(ps.getJSONObject(i)));
                }
            }
            s.rngSetupState = o.getLongValue("rngSetupState");
            return s;
        }
    }

    // ── 开局计划 ─────────────────────────────────────────────────────────────

    /**
     * 生成开局计划（消费一个独立的 setup RNG 流）。
     *
     * @param stageOverride       外部（6001/802/AutoChessPlan）指定的关卡；null/空 = 用引擎抽到的
     * @param bossOverride        外部指定的 Boss；null/空 = 用引擎抽到的
     * @param hiddenBossOverride  外部指定的隐藏 Boss；null/空 = 用引擎抽到的
     * @param extraInactiveEnemies 外部追加的禁敌 key（与 mode.inactiveEnemyKeys 并集；影响 pick 的 SPECIAL entry 过滤）
     */
    public static Setup setup(AutoChessData gd, String modeId, long seed, String stageOverride, String bossOverride,
                              String hiddenBossOverride, Set<String> extraInactiveEnemies) {
        AutoChessRng rng = AutoChessRng.create(AutoChessRng.deriveSeed(seed, "setup"));
        JSONObject mode = gd.mode(modeId);
        if (mode == null) {
            throw new IllegalArgumentException("未知模式: " + modeId);
        }
        Setup s = new Setup();

        // 1) 关卡（始终消费一次加权抽取，保证外部指定时 RNG 流仍与上游一致）
        List<Object[]> stagePairs = new ArrayList<>();
        JSONArray modeStages = mode.getJSONArray("stages");
        if (modeStages != null) {
            for (int i = 0; i < modeStages.size(); i++) {
                String id = modeStages.getString(i);
                JSONObject st = gd.stage(id);
                if (st != null && (!st.containsKey("active") || st.getBooleanValue("active"))
                        && st.get("weight") instanceof Number && st.getDoubleValue("weight") > 0) {
                    stagePairs.add(new Object[]{id, st.getDoubleValue("weight")});
                }
            }
        }
        String pickedStage = stagePairs.isEmpty() ? null : weightedPick(rng, stagePairs);
        if (pickedStage == null) {
            List<String> any = new ArrayList<>();
            for (String id : gd.stages().keySet()) {
                JSONObject st = gd.stage(id);
                if (st != null && st.getBooleanValue("active")) {
                    any.add(id);
                }
            }
            Collections.sort(any);
            pickedStage = any.isEmpty() ? null : any.get(0);
        }
        s.stageId = (stageOverride != null && !stageOverride.isEmpty()) ? stageOverride : pickedStage;

        // 2) 特训类型
        JSONObject gen = gd.factions().getJSONObject("generation");
        JSONObject types = gd.factions().getJSONObject("types");
        int n = specialTypeCount(gd, gen, modeId);
        List<String> random = new ArrayList<>();
        if (types != null) {
            for (String t : types.keySet()) {
                JSONObject row = types.getJSONObject(t);
                if (row != null && row.getBooleanValue("involveRandom")) {
                    random.add(row.getString("type") == null ? t : row.getString("type"));
                }
            }
        }
        Collections.sort(random);
        rng.shuffle(random);
        List<String> chosen = new ArrayList<>(random.subList(0, Math.min(n, random.size())));
        List<String> factions = new ArrayList<>(chosen);
        // sortId 升序（稳定排序；缺省 9）
        factions.sort(Comparator.comparingInt(t -> {
            JSONObject row = types == null ? null : types.getJSONObject(t);
            return row != null && row.get("sortId") instanceof Number ? row.getIntValue("sortId") : 9;
        }));
        s.factions = factions;

        // 3) Boss / 隐藏 Boss
        List<Object[]> bw = gd.bossWeights(modeId, false);
        String pickedBoss = bw.isEmpty() ? null : weightedPick(rng, bw);
        String pickedHidden = null;
        List<Object[]> hw = gd.bossWeights(modeId, true);
        if (!hw.isEmpty() && gd.hiddenRound(modeId) > 0) {
            pickedHidden = weightedPick(rng, hw);
        }
        s.bossId = (bossOverride != null && !bossOverride.isEmpty()) ? bossOverride : pickedBoss;
        s.hiddenBossId = (hiddenBossOverride != null && !hiddenBossOverride.isEmpty()) ? hiddenBossOverride : pickedHidden;

        // setup 流状态（stage/factions/boss 抽完）——禁盟约抽样从该状态续抽（与上游同一流）
        s.rngSetupState = rng.getState();

        // 4) 调度流 = setup 流当前状态派生
        AutoChessRng srng = AutoChessRng.create(AutoChessRng.deriveSeed(rng.getState(), "waves:schedule"));
        s.typeSlots = makeTypeSchedule(gd, srng, chosen, gen, modeId);
        // 5) 每回合 pick
        Set<String> inactive = new HashSet<>(gd.inactiveEnemyKeys(modeId));
        if (extraInactiveEnemies != null) {
            inactive.addAll(extraInactiveEnemies);
        }
        s.picks = new ArrayList<>();
        s.picks.add(null);
        for (int r = 1; r <= s.typeSlots.size(); r++) {
            s.picks.add(pickRoundEntry(gd, srng, s.typeSlots.get(r - 1), r, inactive));
        }
        return s;
    }

    /** 便捷：不指定任何外部计划（纯引擎抽取，用于黄金对拍/测试）。 */
    public static Setup setup(AutoChessData gd, String modeId, long seed) {
        return setup(gd, modeId, seed, null, null, null, null);
    }

    /** 单/联机取不同特训类型数（单人有 specialEnemyNumSingle 时用它）。 */
    private static int specialTypeCount(AutoChessData gd, JSONObject gen, String modeId) {
        if (gen == null) {
            return 3;
        }
        if (gd.isSolo(modeId) && gen.get("specialEnemyNumSingle") instanceof Number && gen.getIntValue("specialEnemyNumSingle") > 0) {
            return gen.getIntValue("specialEnemyNumSingle");
        }
        return gen.get("specialEnemyNum") instanceof Number ? gen.getIntValue("specialEnemyNum") : 3;
    }

    private static int typeCount(AutoChessData gd, JSONObject types, String type, String modeId) {
        JSONObject row = types == null ? null : types.getJSONObject(type);
        if (gd.isSolo(modeId) && row != null && row.get("countSingle") instanceof Number && row.getIntValue("countSingle") > 0) {
            return row.getIntValue("countSingle");
        }
        return row != null && row.get("count") instanceof Number && row.getIntValue("count") > 0 ? row.getIntValue("count") : 3;
    }

    private static List<String> makeTypeSchedule(AutoChessData gd, AutoChessRng rng, List<String> chosen, JSONObject gen, String modeId) {
        JSONObject types = gd.factions().getJSONObject("types");
        int max = 15;
        if (gen != null && gen.get("maxLevelCnt") instanceof Number && gen.getIntValue("maxLevelCnt") > 0) {
            max = Math.min(256, gen.getIntValue("maxLevelCnt"));
        }
        String fill = "SPECIAL";
        if (gen != null) {
            if (gen.getString("fillType") != null && !gen.getString("fillType").isEmpty()) {
                fill = gen.getString("fillType");
            } else if (gen.getString("alwaysIncludedType") != null && !gen.getString("alwaysIncludedType").isEmpty()) {
                fill = gen.getString("alwaysIncludedType");
            }
        }
        List<String> slots = new ArrayList<>();
        for (String t : chosen) {
            int n = typeCount(gd, types, t, modeId);
            for (int i = 0; i < n && slots.size() < max; i++) {
                slots.add(t);
            }
        }
        while (slots.size() < max) {
            slots.add(fill);
        }
        rng.shuffle(slots);
        return slots;
    }

    // —— 依赖 modeId 的版本（特判 solo 的 countSingle / specialEnemyNumSingle）——
    // 为避免改动主流程签名，setup 内部通过临时字段传递 modeId（见 setup(modeId)）：
    // 采用重载私有实现，保持对外 API 简洁。

    private static String pickKey(AutoChessData gd, AutoChessRng rng, JSONArray list) {
        if (list == null) {
            return null;
        }
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Object x = list.get(i);
            String k = null;
            if (x instanceof String) {
                k = (String) x;
            } else if (x instanceof JSONObject) {
                k = ((JSONObject) x).getString("key");
            }
            if (k != null && !ACLOON.equals(k) && gd.enemy(k) != null) {
                keys.add(k);
            }
        }
        if (keys.isEmpty()) {
            return null;
        }
        return keys.get((int) Math.floor(rng.next() * keys.size()));
    }

    /** 单回合 pick（client {@code _GenerateRandomEnemyData}）；{@code inactive} = 模式静态禁敌 ∪ 额外禁敌。 */
    public static RoundPick pickRoundEntry(AutoChessData gd, AutoChessRng rng, String type, int round, Set<String> inactive) {
        int firstHalfMax = DEFAULT_MAX_LEVEL_CNT / 2;
        JSONObject gen = gd.factions().getJSONObject("generation");
        if (gen != null && gen.get("firstHalfMaxRound") instanceof Number && gen.getIntValue("firstHalfMaxRound") > 0) {
            firstHalfMax = gen.getIntValue("firstHalfMaxRound");
        } else if (gen != null && gen.get("maxLevelCnt") instanceof Number && gen.getIntValue("maxLevelCnt") > 0) {
            firstHalfMax = gen.getIntValue("maxLevelCnt") / 2;
        }
        boolean half = round <= firstHalfMax;
        Set<String> off = inactive == null ? new HashSet<>() : inactive;
        JSONObject entries = gd.factions().getJSONObject("entries");
        List<JSONObject> cands = new ArrayList<>();
        if (entries != null) {
            for (String k : entries.keySet()) {
                JSONObject e = entries.getJSONObject(k);
                if (e == null || e.getString("key") == null) {
                    continue;
                }
                String ek = e.getString("key");
                if (type.equals(e.getString("type")) && e.getBooleanValue("firstHalf") == half
                        && !ACLOON.equals(ek) && gd.enemy(ek) != null && !off.contains(ek)) {
                    cands.add(e);
                }
            }
        }
        cands.sort(Comparator.comparing(e -> e.getString("key")));
        if (cands.isEmpty() && !"SPECIAL".equals(type)) {
            return pickRoundEntry(gd, rng, "SPECIAL", round, off);
        }
        if (cands.isEmpty()) {
            return null;
        }
        List<Object[]> pairs = new ArrayList<>();
        for (int i = 0; i < cands.size(); i++) {
            double w = cands.get(i).get("weight") instanceof Number ? cands.get(i).getDoubleValue("weight") : 1.0;
            pairs.add(new Object[]{i, w});
        }
        int idx = (Integer) weightedPick(rng, pairs);
        JSONObject e = cands.get(Math.max(0, Math.min(cands.size() - 1, idx)));
        RoundPick p = new RoundPick();
        p.round = round;
        p.type = e.getString("type");
        p.key = e.getString("key");
        p.normal = pickKey(gd, rng, e.getJSONArray("N"));
        p.elite = pickKey(gd, rng, e.getJSONArray("E"));
        p.fly = e.get("fly") instanceof Boolean ? e.getBooleanValue("fly") : gd.isFlyKey(p.key);
        p.firstHalf = half;
        return p;
    }

    // ── 加权抽 ───────────────────────────────────────────────────────────────

    /** 上游 {@code weightedPick(rng, pairs)}：pairs = [value, weight]；返回选中的 value。 */
    public static <T> T weightedPick(AutoChessRng rng, List<Object[]> pairs) {
        double total = 0;
        for (Object[] p : pairs) {
            total += Math.max(0, ((Number) p[1]).doubleValue());
        }
        if (total <= 0) {
            return pairs.isEmpty() ? null : cast(pairs.get(0)[0]);
        }
        double r = rng.next() * total;
        for (Object[] p : pairs) {
            r -= Math.max(0, ((Number) p[1]).doubleValue());
            if (r < 0) {
                return cast(p[0]);
            }
        }
        return cast(pairs.get(pairs.size() - 1)[0]);
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object o) {
        return (T) o;
    }

    // ── 每回合敌人组（302 f5 / 303 兜底） ────────────────────────────────────

    /**
     * 第 round 回合使用的波次模板 id：普通回合取 {@code rounds[r].template}；Boss/隐秘回合取
     * {@code bossTemplates[bossId]}（隐藏回合用 hiddenBossId；无匹配取首个）；单人优先 {@code _s} 变体、联机去掉 {@code _s}。
     */
    public static String waveTemplateId(AutoChessData gd, String modeId, Setup setup, int round) {
        JSONObject rc = gd.roundCfg(modeId, round);
        if (rc == null) {
            return null;
        }
        boolean isBoss = rc.getBooleanValue("isBoss");
        boolean isHidden = rc.getBooleanValue("isHidden");
        String templateId;
        if (isBoss) {
            String bossForRound = isHidden ? setup.hiddenBossId : setup.bossId;
            JSONObject map = rc.getJSONObject("bossTemplates");
            templateId = map == null ? null : map.getString(bossForRound);
            if (templateId == null && map != null) {
                for (String k : map.keySet()) {
                    if (map.getString(k) != null) {
                        templateId = map.getString(k);
                        break;
                    }
                }
            }
            boolean solo = gd.isSolo(modeId);
            if (templateId != null && solo && !templateId.endsWith("_s") && gd.wave(templateId + "_s") != null) {
                templateId = templateId + "_s";
            }
            if (templateId != null && !solo && templateId.endsWith("_s") && gd.wave(templateId.substring(0, templateId.length() - 2)) != null) {
                templateId = templateId.substring(0, templateId.length() - 2);
            }
        } else {
            templateId = rc.getString("template");
        }
        return templateId;
    }

    /** 第 round 回合的敌人组行（enemyType/enemyKey/actionIndex/count/round）。 */
    public static List<RoundEnemy> roundEnemies(AutoChessData gd, String modeId, Setup setup, int round) {
        List<RoundEnemy> out = new ArrayList<>();
        JSONObject rc = gd.roundCfg(modeId, round);
        if (rc == null) {
            return out;
        }
        boolean isBoss = rc.getBooleanValue("isBoss");
        boolean isHidden = rc.getBooleanValue("isHidden");
        RoundPick pick = round >= 0 && round < setup.picks.size() ? setup.picks.get(round) : null;
        int typeId = pick != null ? AutoChessData.enemyTypeId(pick.type) : 1;

        String templateId = waveTemplateId(gd, modeId, setup, round);
        if (templateId == null || gd.wave(templateId) == null) {
            return out;
        }
        JSONObject tpl = gd.wave(templateId);
        JSONObject gen = gd.factions().getJSONObject("generation");
        Map<String, JSONObject> ph = placeholders(gd, gen);
        boolean leader = "boss".equals(tpl.getString("kind")) || "hidden".equals(tpl.getString("kind"));
        JSONArray list = tpl.getJSONArray("spawns");
        if (list == null) {
            return out;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject s = list.getJSONObject(i);
            if (s == null) {
                continue;
            }
            String action = s.getString("action");
            if (action != null && !"SPAWN".equalsIgnoreCase(action)) {
                continue;
            }
            String key0 = s.getString("key");
            if (key0 == null) {
                key0 = s.getString("enemyKey");
            }
            if (key0 == null || key0.isEmpty() || ACLOON.equals(key0)) {
                continue;
            }
            String tag = s.getString("tag");
            boolean isBossTag = "boss".equals(tag);
            boolean isPart = "part".equals(tag);
            int n = s.get("count") instanceof Number ? Math.max(1, Math.min(MAX_ACTION_UNITS, s.getIntValue("count"))) : 1;
            double interval = s.get("interval") instanceof Number ? Math.max(0, s.getDoubleValue("interval")) : 0;
            double window = n * interval;
            String key = key0;
            int count = n;
            JSONObject p = (!isBossTag && !isPart) ? ph.get(key0) : null;
            if (p != null && pick != null) {
                String cls = p.getString("cls");
                String newKey = "special".equals(cls) ? pick.key : "elite".equals(cls) ? pick.elite : pick.normal;
                if (newKey != null && !newKey.isEmpty() && gd.enemy(newKey) != null) {
                    boolean pfly = p.getBooleanValue("fly");
                    if (gd.isFlyKey(newKey) != pfly) {
                        // 移动方式不符：不生成、不下发、不预览
                        continue;
                    }
                    count = replacedCount(gd, key0, n, newKey);
                    // 步长只影响 spawn 时间，不影响 roundEnemies 行
                    key = newKey;
                }
            }
            if (gd.enemy(key) == null) {
                continue;
            }
            boolean badTag = isBossTag || isPart || s.getBooleanValue("unharmful");
            boolean group = s.containsKey("group") && s.get("group") != null;
            if (badTag || group || leader && isBossTag) {
                continue;
            }
            RoundEnemy e = new RoundEnemy();
            e.enemyType = typeId;
            e.enemyKey = key;
            e.actionIndex = i;
            e.count = count;
            e.round = round;
            out.add(e);
        }
        return out;
    }

    private static Map<String, JSONObject> placeholders(AutoChessData gd, JSONObject gen) {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        JSONObject ph = gen == null ? null : gen.getJSONObject("placeholders");
        if (ph != null && !ph.isEmpty()) {
            for (String k : ph.keySet()) {
                JSONObject row = ph.getJSONObject(k);
                if (row != null) {
                    out.put(k, row);
                }
            }
            return out;
        }
        // 回退：templateSlots（slot → placeholder key）
        JSONObject ts = gd.factions().getJSONObject("templateSlots");
        if (ts != null) {
            for (String slot : ts.keySet()) {
                String key = ts.getString(slot);
                JSONObject row = new JSONObject();
                row.put("slot", slot);
                row.put("cls", slot.startsWith("N") ? "normal" : slot.startsWith("E") ? "elite" : "special");
                row.put("fly", slot.endsWith("F"));
                out.put(key, row);
            }
        }
        return out;
    }

    /** C# {@code Math.Round(double)}：银行家舍入（half-to-even）。 */
    public static double roundHalfEven(double x) {
        return Math.rint(x);
    }

    /**
     * 占位敌人被替换后的数量：{@code clamp(roundHalfEven(f32(f32(n*P(tpl))/f(tpl)) / f32(P(new)/f(new))), min, max)}。
     * （f = beFactor；P = attrPower；min/max 来自 factions.generation.minReplacedEnemyCount=1 / maxReplacedEnemyCount=5）
     */
    public static int replacedCount(AutoChessData gd, String tplKey, int n, String newKey) {
        JSONObject gen = gd.factions().getJSONObject("generation");
        int min = 1, max = 5;
        if (gen != null) {
            if (gen.get("minReplacedEnemyCount") instanceof Number) {
                min = Math.max(1, Math.min(MAX_ACTION_UNITS, gen.getIntValue("minReplacedEnemyCount")));
            }
            if (gen.get("maxReplacedEnemyCount") instanceof Number) {
                max = Math.max(1, Math.min(MAX_ACTION_UNITS, gen.getIntValue("maxReplacedEnemyCount")));
            }
        }
        float origin = (float) ((double) n * gd.attrPower(tplKey));
        origin = (float) ((double) origin / gd.beFactorOf(tplKey));
        float unit = (float) ((double) gd.attrPower(newKey) / gd.beFactorOf(newKey));
        if (!(unit > 0)) {
            return min;
        }
        float ratio = (float) ((double) origin / unit);
        int c = (int) roundHalfEven(ratio);
        return Math.max(min, Math.min(max, c));
    }
}
