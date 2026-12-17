package com.hypergryph.arknights.game.sandbox;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hypergryph.arknights.game.sandbox.SandboxV3Engine.*;

/**
 * 生息演算 SANDBOX_V3 各端点状态迁移实现（由 {@link SandboxV3Engine#apply} 调度）。
 *
 * <p>全部规则来自 2026-12-16 的 4 个官方抓包会话回放（见 work/tmp/sandbox/spec/）；
 * 无法从抓包/表推导的项以常量或近似实现，并在 work/tmp/sandbox/impl/STATUS.md 标注 UNKNOWN。
 */
final class SandboxV3Ops {

    private SandboxV3Ops() {
    }

    // =====================================================================================
    // 请求上下文
    // =====================================================================================

    static final class Ctx {
        final JSONObject userData;
        final JSONObject state;
        final JSONObject body;
        final JSONObject table;
        final JSONObject D;      // detail.SANDBOX_V3.sandbox_2
        final JSONObject items;  // itemData
        final JSONObject extras = new JSONObject(true);
        /** 需要强制出现在 modified 里的模块子树（状态未变化但官方仍下发，如 battleFinish/homeSave 的 medal）。 */
        final JSONObject forced = new JSONObject(true);
        /**
         * changeTopic 专用：非 null 时 modified.sandboxPerm 整体采用它（不走自动 diff / 不收集 deleted）。
         * 语义：双向切换时整份下发目标主题状态；不把另一主题置 null/删除（V2 进度保留）。
         */
        JSONObject overrideSandboxPermDelta;
        /**
         * 需要按“整份 map”下发的 sandboxPerm 内点分路径（如 template.SANDBOX_V3.sandbox_2.current.bag.material）：
         * 官方在 bag.material / inventory.trap / bag.coin 变更时下发完整 map（S3 9/11/51/3/2 实测）；
         * 自动 diff 只给变化 key，Engine 在 diff 后按这些路径替换为当前整份值（未变化则跳过）。
         */
        final java.util.List<String> fullMapPaths = new java.util.ArrayList<>();

        void fullMap(String path) {
            if (path != null && !fullMapPaths.contains(path)) {
                fullMapPaths.add(path);
            }
        }
        /**
         * 强制下发的 sandboxPerm 内点分路径：即使值未变也写入 modified（官方部分端点在值未变时也整份/整字段下发，
         * 如 createGame 的 summary.baseLv、battleStart/eventChoice 的整份 troop/shop、battleFinish 的 game/save）。
         */
        final java.util.List<String> forcePaths = new java.util.ArrayList<>();

        void forcePath(String path) {
            if (path != null && !forcePaths.contains(path)) {
                forcePaths.add(path);
            }
        }
        /**
         * 官方强制下发（值未变也发）的蚀刻章 id：battleFinish→medal_sandbox_2_05；homeSave→07+08。
         * 值不在这里自算：Engine 在 ops 后调 MedalHelper 评估，再从终态 userData.medal.medals[id] 取完整 entry 下发。
         */
        final java.util.List<String> forceMedalIds = new java.util.ArrayList<>();
        JSONArray push;
        boolean bumping = false;

        /** 标记某蚀刻章需要强制下发（完整 entry，值取 MedalHelper 评估后的终态）。 */
        void forceMedal(String medalId) {
            if (medalId != null && !forceMedalIds.contains(medalId)) {
                forceMedalIds.add(medalId);
            }
        }

        /** 强制某模块的某些字段出现在 modified 中（值应与最终状态一致，保证 merge 自洽）。 */
        void forceModule(String module, JSONObject value) {
            if (value == null) {
                return;
            }
            JSONObject cur = forced.getJSONObject(module);
            if (cur == null) {
                cur = new JSONObject(true);
                forced.put(module, cur);
            }
            mergeJson(cur, value);
        }

        static void mergeJson(JSONObject dst, JSONObject src) {
            for (String k : src.keySet()) {
                Object sv = src.get(k);
                Object dv = dst.get(k);
                if (sv instanceof JSONObject && dv instanceof JSONObject) {
                    mergeJson((JSONObject) dv, (JSONObject) sv);
                } else {
                    dst.put(k, deepCopyValue(sv));
                }
            }
        }

        Ctx(JSONObject userData, JSONObject state, JSONObject body, JSONObject table) {
            this.userData = userData;
            this.state = state;
            this.body = body == null ? new JSONObject(true) : body;
            this.table = table == null ? new JSONObject(true) : table;
            JSONObject d = null;
            JSONObject it = null;
            try {
                d = this.table.getJSONObject("detail").getJSONObject("SANDBOX_V3").getJSONObject("sandbox_2");
            } catch (Exception ignored) {
            }
            try {
                it = this.table.getJSONObject("itemData");
            } catch (Exception ignored) {
            }
            this.D = d == null ? new JSONObject(true) : d;
            this.items = it == null ? new JSONObject(true) : it;
        }

        JSONObject s2() {
            return SandboxV3Engine.sandbox2(state);
        }

        JSONObject current() {
            JSONObject s = s2();
            return s == null ? null : s.getJSONObject("current");
        }

        String str(String key, String def) {
            Object v = body.get(key);
            return v == null ? def : String.valueOf(v);
        }

        int i(String key, int def) {
            Object v = body.get(key);
            return asInt(v, def);
        }

        JSONObject obj(String key) {
            Object v = body.get(key);
            if (v == null) {
                return null;
            }
            if (v instanceof JSONObject) {
                return (JSONObject) v;
            }
            try {
                if (v instanceof Map) {
                    return JSONObject.parseObject(JSON.toJSONString(v));
                }
            } catch (Exception ignored) {
            }
            return null;
        }

        JSONArray arr(String key) {
            Object v = body.get(key);
            if (v == null) {
                return null;
            }
            if (v instanceof JSONArray) {
                return (JSONArray) v;
            }
            try {
                if (v instanceof List) {
                    return JSON.parseArray(JSON.toJSONString(v));
                }
            } catch (Exception ignored) {
            }
            return null;
        }

        void push(String path, JSONObject payload) {
            if (push == null) {
                push = new JSONArray();
            }
            JSONObject m = o();
            m.put("path", path);
            m.put("payload", payload);
            push.add(m);
        }

        void pushAch(String achievementId) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("achievementId", achievementId);
            push("sandboxV3Achievement", p);
        }

        void pushTrack(int trackType, List<String> extraInfos) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("trackType", trackType);
            JSONArray infos = new JSONArray();
            if (extraInfos != null) {
                infos.addAll(extraInfos);
            }
            p.put("extraInfos", infos);
            push("sandboxV3Track", p);
        }

        void pushQuestFinish(String questId) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("questId", questId);
            push("sandboxV3QuestFinish", p);
        }

        void pushQuestLine(String path, String questLineId) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("questLineId", questLineId);
            push(path, p);
        }

        void pushGood(String goodId) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("goodId", goodId);
            push("sandboxV3HomeShopGoodUnlock", p);
        }

        void pushUnlockBand(String bandId) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("bandId", bandId);
            push("sandboxV3UnlockBand", p);
        }

        void pushZone(String zoneId) {
            JSONObject p = o();
            p.put("topicId", TOPIC);
            p.put("zoneId", zoneId);
            push("sandboxV3ZoneUnlock", p);
        }
    }

    // =====================================================================================
    // 调度
    // =====================================================================================

    static void dispatch(Ctx c, String ep) {
        switch (ep) {
            case "createGame":
                createGame(c);
                break;
            case "chooseBand":
                chooseBand(c);
                break;
            case "initRecruit":
                initRecruit(c);
                break;
            case "getDailyRecruitList":
                getDailyRecruitList(c);
                break;
            case "dailyRecruit":
                dailyRecruit(c);
                break;
            case "battleStart":
                battleStart(c);
                break;
            case "battleFinish":
                battleFinish(c);
                break;
            case "settleGame":
                settleGame(c);
                break;
            case "unlockTech":
                unlockTech(c);
                break;
            case "homeEnter":
                homeEnter(c);
                break;
            case "homeSave":
                homeSave(c);
                break;
            case "homeUpgrade":
                homeUpgrade(c);
                break;
            case "homeShopBuy":
                homeShopBuy(c);
                break;
            case "homeShopSell":
                homeShopSell(c);
                break;
            case "shopSell":
                shopSell(c);
                break;
            case "shopBuy":
                shopBuy(c);
                break;
            case "shopRefresh":
                shopRefresh(c);
                break;
            case "shopBuyRecruit":
                shopBuyRecruit(c);
                break;
            case "productionHarvest":
                productionHarvest(c);
                break;
            case "productionRefresh":
                productionRefresh(c);
                break;
            case "changeDefend":
                changeDefend(c);
                break;
            case "nextDay":
                nextDay(c);
                break;
            case "eventChoice":
                eventChoice(c);
                break;
            case "switchMode":
                switchMode(c);
                break;
            case "changeTopic":
                changeTopic(c);
                break;
            case "pinTopic":
                pinTopic(c);
                break;
            case "eatFood":
                eatFood(c);
                break;
            case "giveUpGame":
                giveUpGame(c);
                break;
            default:
                break;
        }
    }

    // =====================================================================================
    // 状态小工具
    // =====================================================================================

    static JSONObject ensure(JSONObject parent, String key) {
        JSONObject cur = parent.getJSONObject(key);
        if (cur == null) {
            cur = o();
            parent.put(key, cur);
        }
        return cur;
    }

    static JSONArray ensureArr(JSONObject parent, String key) {
        JSONArray cur = parent.getJSONArray(key);
        if (cur == null) {
            cur = a();
            parent.put(key, cur);
        }
        return cur;
    }

    static JSONObject ensurePath(JSONObject root, String... keys) {
        JSONObject cur = root;
        for (String k : keys) {
            cur = ensure(cur, k);
        }
        return cur;
    }

    static void putPair(JSONArray arr, int x, int y) {
        JSONArray p = a();
        p.add(x);
        p.add(y);
        arr.add(p);
    }

    static JSONArray pair(int x, int y) {
        JSONArray p = a();
        p.add(x);
        p.add(y);
        return p;
    }

    static int nodeOrdinal(String nodeId) {
        if (nodeId == null) {
            return 0;
        }
        int i = nodeId.lastIndexOf('_');
        if (i < 0) {
            return 0;
        }
        try {
            return Integer.parseInt(nodeId.substring(i + 1));
        } catch (Exception e) {
            return 0;
        }
    }

    static JSONObject stageOf(Ctx c, String nodeId) {
        JSONObject nodes = c.D.getJSONObject("mainMapData");
        if (nodes == null) {
            return null;
        }
        JSONObject node = nodes.getJSONObject("nodes");
        if (node == null) {
            return null;
        }
        JSONObject n = node.getJSONObject(nodeId);
        if (n == null) {
            return null;
        }
        String stageId = n.getString("stageId");
        JSONObject stageData = c.D.getJSONObject("stageData");
        return stageData == null ? null : stageData.getJSONObject(stageId);
    }

    static String stageIdOf(Ctx c, String nodeId) {
        JSONObject nodes = c.D.getJSONObject("mainMapData");
        if (nodes == null) {
            return null;
        }
        JSONObject ns = nodes.getJSONObject("nodes");
        JSONObject n = ns == null ? null : ns.getJSONObject(nodeId);
        return n == null ? null : n.getString("stageId");
    }

    static String zoneOf(Ctx c, String nodeId) {
        JSONObject nodes = c.D.getJSONObject("mainMapData");
        if (nodes == null) {
            return null;
        }
        JSONObject ns = nodes.getJSONObject("nodes");
        JSONObject n = ns == null ? null : ns.getJSONObject(nodeId);
        return n == null ? null : n.getString("zoneId");
    }

    // ---------- 元数据（跨请求计数器，放在 sandboxPerm 之外） ----------

    static JSONObject meta(Ctx c, boolean create) {
        JSONObject m = c.userData.getJSONObject(META_KEY);
        if (m == null && create) {
            m = o();
            c.userData.put(META_KEY, m);
        }
        return m;
    }

    // ---------- 跨模块节点 ----------

    static void addGold(Ctx c, int delta) {
        if (delta == 0) {
            return;
        }
        JSONObject status = ensure(c.userData, "status");
        status.put("gold", status.getIntValue("gold") + delta);
    }

    static void addInventory(Ctx c, String itemId, int delta) {
        if (delta == 0) {
            return;
        }
        JSONObject inv = ensure(c.userData, "inventory");
        inv.put(itemId, inv.getIntValue(itemId) + delta);
    }

    static void addTshop(Ctx c, int delta) {
        if (delta == 0) {
            return;
        }
        JSONObject tshop = ensure(c.userData, "tshop");
        JSONObject s = ensure(tshop, TOPIC);
        s.put("coin", s.getIntValue("coin") + delta);
    }

    // 蚀刻章（medal）不再由 ops 自写数值：统一在 ops 之后由 SandboxV3Engine.applySandboxMedals
    // 调 MedalHelper.syncAndPutDelta(userData, tmp, push, "medal_sandbox_2_") 评估 13 枚 sandbox_2 奖章，
    // 并从终态 userData.medal.medals[id] 取完整 entry 下发（seed/进度/解锁/合成章/medalFinish push 均由 helper 负责）。

    // ---------- 成就 ----------

    static JSONObject achPending(Ctx c) {
        JSONObject s2 = c.s2();
        return ensurePath(ensure(s2, "collect"), "pending", "achievement");
    }

    static JSONArray achComplete(Ctx c) {
        JSONObject s2 = c.s2();
        return ensureArr(ensurePath(ensure(s2, "collect"), "complete"), "achievement");
    }

    static boolean isAchDone(Ctx c, String id) {
        return achComplete(c).contains(id);
    }

    /** 设置成就进度；达到目标则移入 complete 并（可选）推送。返回是否本次完成。 */
    static boolean setAch(Ctx c, String id, int value, boolean push) {
        JSONObject pend = achPending(c);
        if (!pend.containsKey(id)) {
            return false;
        }
        JSONArray p = pend.getJSONArray(id);
        if (p == null || p.size() < 2) {
            return false;
        }
        int target = p.getIntValue(1);
        int v = Math.max(0, Math.min(value, target));
        p.set(0, v);
        if (v >= target) {
            pend.remove(id);
            JSONArray comp = achComplete(c);
            if (!comp.contains(id)) {
                comp.add(id);
            }
            if (push) {
                c.pushAch(id);
            }
            bumpAchCount(c);
            return true;
        }
        return false;
    }

    static void addAch(Ctx c, String id, int delta, boolean push) {
        JSONObject pend = achPending(c);
        JSONArray p = pend.getJSONArray(id);
        if (p == null || p.size() < 2) {
            return;
        }
        setAch(c, id, p.getIntValue(0) + delta, push);
    }

    static int achProgress(Ctx c, String id) {
        JSONObject pend = achPending(c);
        JSONArray p = pend.getJSONArray(id);
        if (p != null && p.size() >= 2) {
            return p.getIntValue(0);
        }
        JSONArray comp = achComplete(c);
        return comp.contains(id) ? -1 : 0;
    }

    /** 2_15/2_16/2_17：累计达成成就数 = complete.achievement 数量。 */
    static void bumpAchCount(Ctx c) {
        if (c.bumping) {
            return;
        }
        c.bumping = true;
        try {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 8) {
                changed = false;
                int size = achComplete(c).size();
                for (String id : new String[]{"achieve_2_15", "achieve_2_16", "achieve_2_17"}) {
                    if (setAch(c, id, size, true)) {
                        changed = true;
                    }
                }
            }
        } finally {
            c.bumping = false;
        }
    }

    /** 强制完成某成就（不自动推送），供章节完成等需要精确控制推送顺序的场景。 */
    static boolean forceAch(Ctx c, String id, boolean push) {
        JSONObject pend = achPending(c);
        JSONArray p = pend.getJSONArray(id);
        if (p == null || p.size() < 2) {
            return false;
        }
        return setAch(c, id, p.getIntValue(1), push);
    }

    // =====================================================================================
    // 业务辅助
    // =====================================================================================

    /** 物品分类：按 itemData.itemType。 */
    static String bagType(Ctx c, String itemId) {
        return itemType(c.table, itemId);
    }

    /** 往 bag 里累加物品（事件奖励 / initGainItem 等）。 */
    static void bagAdd(Ctx c, JSONObject bag, String itemId, int count) {
        if (itemId == null || count == 0) {
            return;
        }
        String type = bagType(c, itemId);
        if ("RECIPE".equals(type)) {
            JSONArray r = ensureArr(bag, "recipe");
            if (!r.contains(itemId)) {
                r.add(itemId);
            }
        } else if ("COIN".equals(type)) {
            JSONObject coin = ensure(bag, "coin");
            coin.put(itemId, coin.getIntValue(itemId) + count);
        } else if ("RELIC".equals(type)) {
            JSONArray r = ensureArr(bag, "relic");
            if (!r.contains(itemId)) {
                r.add(itemId);
            }
        } else if ("BUILDING".equals(type) || "TACTICAL".equals(type) || "BASETACTICAL".equals(type)
                || "BASEBUILDING".equals(type)) {
            JSONObject trap = ensure(bag, "trap");
            trap.put(itemId, trap.getIntValue(itemId) + count);
        } else {
            JSONObject mat = ensure(bag, "material");
            mat.put(itemId, mat.getIntValue(itemId) + count);
        }
    }

    // ---------- 科技 -> 开局效果（官方未给映射表；实测 + 描述推导；未覆盖的标 UNKNOWN） ----------

    /** 科技 → 开局 rune（S1 1/9/30/56/83/90/106/120/136/170/188/196/211/224 逐项拟合）。 */
    static String techRune(String techId) {
        if (techId == null) {
            return null;
        }
        switch (techId) {
            case "sandbox_2_tech_explore_1":
                return "sandbox_v3_talent_3_lv1";
            case "sandbox_2_tech_explore_2":
                return "sandbox_v3_talent_4_lv1";
            case "sandbox_2_tech_explore_3":
                return "sandbox_v3_talent_1";
            case "sandbox_2_tech_explore_5":
                return "sandbox_v3_talent_6_lv1";
            case "sandbox_2_tech_explore_7":
                return "sandbox_v3_talent_3_lv2";
            case "sandbox_2_tech_explore_9":
                return "sandbox_v3_talent_7_lv1";
            case "sandbox_2_tech_explore_4":
                return "sandbox_v3_weather_heat[ex]";
            case "sandbox_2_tech_explore_6":
                return "sandbox_v3_talent_5_lv1";
            case "sandbox_2_tech_explore_8":
                return "sandbox_v3_talent_2_lv1";
            case "sandbox_2_tech_explore_13":
                return "sandbox_v3_talent_2_lv1";
            default:
                return null;
        }
    }

    /**
     * 由 tech.unlock + 基地建筑构造 current.effect（开局效果）。
     * 2026-12-17 抓包拟合：
     * - rune：按 tech.unlock 顺序映射，末尾追加 sandbox_v3_base_fmf × min(5, 亚麻幼苗+亚麻种植槽数)；
     * - shopSlotAdd (resource_4=售货部栏位+1)、taskRefreshAdd (resource_3=任务刷新次数+1)；
     * - initGainItem：initial_21/22（图纸）、initial_1/3/4（食材）；另由基地建筑 usage 决定
     *   （食品供给站→安眠迷香×2、大型兽栏→高级捕猎笼×2 等）。
     */
    static JSONObject buildEffect(Ctx c, JSONArray techUnlock) {
        JSONObject e = o();
        JSONArray rune = a();
        List<String> runeSeen = new ArrayList<>();
        int refreshDiscount = 0;
        int shopSlotAdd = 0;
        int taskRefreshAdd = 0;
        JSONObject stockAdd = o();
        JSONObject initGain = o();
        if (techUnlock != null) {
            for (int i = 0; i < techUnlock.size(); i++) {
                String t = techUnlock.getString(i);
                String r = techRune(t);
                if (r != null && !runeSeen.contains(r)) {
                    runeSeen.add(r);
                    rune.add(r);
                }
                if ("sandbox_2_tech_resource_1".equals(t) || "sandbox_2_tech_resource_6".equals(t)) {
                    refreshDiscount += 10;
                }
                if ("sandbox_2_tech_resource_2".equals(t)) {
                    stockAdd.put("sandbox_2_good_wood_10", 10);
                    stockAdd.put("sandbox_2_good_stone_10", 10);
                    stockAdd.put("sandbox_2_good_iron_10", 10);
                }
                if ("sandbox_2_tech_resource_4".equals(t)) {
                    shopSlotAdd += 1; // 售货部栏位+1（S1 9 起 shopSlotAdd=1）
                }
                if ("sandbox_2_tech_resource_3".equals(t)) {
                    taskRefreshAdd += 1; // 任务刷新次数+1（S1 9 起 taskRefreshAdd=1）
                }
                if ("sandbox_2_tech_initial_21".equals(t)) {
                    initGain.put("sandbox_2_recipe_infrastructure_4", 1);
                    initGain.put("sandbox_2_recipe_infrastructure_5", 1);
                    initGain.put("sandbox_2_recipe_tactical_2", 1);
                }
                if ("sandbox_2_tech_initial_22".equals(t)) {
                    initGain.put("sandbox_2_recipe_tactical_1", 1);
                    initGain.put("sandbox_2_recipe_tactical_6", 1);
                    initGain.put("sandbox_2_recipe_tactical_7", 1);
                }
                if ("sandbox_2_tech_initial_1".equals(t)) {
                    initGain.put("sandbox_2_wheat", 3);
                    initGain.put("sandbox_2_water", 3);
                }
                if ("sandbox_2_tech_initial_3".equals(t)) {
                    initGain.put("sandbox_2_poultry", 3);
                    initGain.put("sandbox_2_crab", 3);
                }
                if ("sandbox_2_tech_initial_4".equals(t)) {
                    initGain.put("sandbox_2_venison", 3);
                    initGain.put("sandbox_2_beef", 3);
                }
            }
        }
        // 基地建筑提供的开局物资（itemUsage："每摆放1个<X>，关卡中初始获得1个<Y>，最多N个"）
        addBaseInitGain(c, initGain);
        // 亚麻类建筑 → sandbox_v3_base_fmf × min(5, 亚麻幼苗+亚麻种植槽)（每部署1个…最多25点）
        int flax = baseBuildingCount(c, "sandbox_2_building_base_agriculture_3")
                + baseBuildingCount(c, "sandbox_2_building_base_agriculture_4");
        int fmf = Math.min(5, flax);
        for (int i = 0; i < fmf; i++) {
            rune.add("sandbox_v3_base_fmf");
        }
        e.put("rune", rune);
        e.put("shopRefreshDiscount", refreshDiscount);
        e.put("shopRefreshFree", 0);
        e.put("shopSlotAdd", shopSlotAdd);
        e.put("shopStockAdd", stockAdd);
        e.put("shopDiscountRate", 0);
        e.put("gapGainItem", o());
        e.put("recipeRefreshDiscount", 0);
        e.put("productAdd", o());
        e.put("trapDrop", o());
        e.put("buildReturn", o());
        e.put("taskRefreshAdd", taskRefreshAdd);
        e.put("initGainItem", initGain);
        e.put("rookieCharIds", a());
        e.put("sellPrice", o());
        return e;
    }

    /** 兼容旧调用：rune 已在 buildEffect 内按官方顺序生成（含 base_fmf 追加），这里不再重排。 */
    static void fixRunes(Ctx c, JSONObject effect, JSONArray techUnlock) {
        // no-op（保留签名，避免旧调用点/测试引用）
    }

    static int baseBuildingCount(Ctx c, String itemId) {
        try {
            JSONObject base = c.s2().getJSONObject("base");
            JSONObject building = base == null ? null : base.getJSONObject("building");
            JSONArray l = building == null ? null : building.getJSONArray(itemId);
            return l == null ? 0 : l.size();
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** 按 itemName 汇总基地中所有同名建筑数量（settlement_7/8 共享「食品供给站」等）。 */
    static int countBuildingByName(Ctx c, String itemName) {
        try {
            JSONObject base = c.s2().getJSONObject("base");
            JSONObject building = base == null ? null : base.getJSONObject("building");
            if (building == null || itemName == null) {
                return 0;
            }
            int total = 0;
            for (String iid : building.keySet()) {
                JSONObject it = c.items.getJSONObject(iid);
                if (it != null && itemName.equals(it.getString("itemName"))) {
                    JSONArray l = building.getJSONArray(iid);
                    total += l == null ? 0 : l.size();
                }
            }
            return total;
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** 基地建筑 itemUsage → 开局 initGainItem（"每摆放1个<X>[或9个<B>]，关卡中初始获得[1个]<Y>，最多N个"）。 */
    static void addBaseInitGain(Ctx c, JSONObject initGain) {
        try {
            JSONObject building = c.s2().getJSONObject("base").getJSONObject("building");
            if (building == null) {
                return;
            }
            java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                    "每摆放1个<([^>]+)>(?:或9个<([^>]+)>)?[，,]关卡中初始获得(?:1个)?<([^>]+)>[，,]最多(\\d+)个");
            java.util.Map<String, String> nameToId = new java.util.HashMap<>();
            for (String iid : c.items.keySet()) {
                JSONObject it = c.items.getJSONObject(iid);
                if (it != null && it.getString("itemName") != null) {
                    nameToId.put(it.getString("itemName"), iid);
                }
            }
            java.util.Map<String, Integer> best = new java.util.LinkedHashMap<>();
            for (String iid : building.keySet()) {
                JSONArray l = building.getJSONArray(iid);
                if (l == null || l.isEmpty()) {
                    continue;
                }
                JSONObject it = c.items.getJSONObject(iid);
                String usage = it == null ? null : it.getString("itemUsage");
                if (usage == null || !usage.contains("初始获得")) {
                    continue;
                }
                java.util.regex.Matcher m = pat.matcher(usage);
                if (!m.find()) {
                    continue;
                }
                String n1 = m.group(1);
                String n2 = m.group(2);
                String target = m.group(3);
                int cap = asInt(m.group(4), 2);
                // 同名多级建筑（settlement_7/8 都叫「食品供给站」）需按名称汇总所有等级
                int cnt = countBuildingByName(c, n1);
                if (n2 != null) {
                    cnt += countBuildingByName(c, n2) / 9;
                }
                String targetId = nameToId.get(target);
                if (targetId == null) {
                    // 名称带前缀（如 "荒地秘匣：安眠迷香"）→ 后缀匹配；优先 V3（sandbox_2_*）物品
                    // （同名 V2 物品 sandbox_1_tactical_6 也以「安眠迷香」结尾，不能误配）
                    for (String iid2 : c.items.keySet()) {
                        if (!iid2.startsWith("sandbox_2_")) {
                            continue;
                        }
                        JSONObject it2 = c.items.getJSONObject(iid2);
                        String nm = it2 == null ? null : it2.getString("itemName");
                        if (nm != null && nm.endsWith(target)) {
                            targetId = iid2;
                            break;
                        }
                    }
                    if (targetId == null) {
                        for (String iid2 : c.items.keySet()) {
                            JSONObject it2 = c.items.getJSONObject(iid2);
                            String nm = it2 == null ? null : it2.getString("itemName");
                            if (nm != null && nm.endsWith(target)) {
                                targetId = iid2;
                                break;
                            }
                        }
                    }
                }
                if (targetId == null) {
                    continue;
                }
                int v = Math.min(cap, cnt);
                if (v <= 0) {
                    continue;
                }
                Integer old = best.get(targetId);
                if (old == null || v > old) {
                    best.put(targetId, v);
                }
            }
            for (String k : best.keySet()) {
                initGain.put(k, best.get(k));
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 分区防守奖励（开局 bag.material 的额外来源；旧会话 + S1/S2 全部命中）：
     * zoneDefendDatas[zone].rewardDataList 按当前防线评分（sub 干员 defendGrade 之和）取最高达标档。
     * 例：z_2_1 sub=[74,14,49](24) → 22 档 {wood:10,plank:1}；z_2_2 sub=[58,50,52](15) → water 10；
     * z_2_3 sub=[13,28,44](15) → stone 6；z_2_3 sub=[18,48,2](12) → stone 3。
     */
    static JSONObject zoneDefendReward(Ctx c, String nodeId) {
        JSONObject out = o();
        String zid = zoneOf(c, nodeId);
        if (zid == null) {
            return out;
        }
        JSONObject zones = c.s2().getJSONObject("map").getJSONObject("zone");
        JSONObject z = zones == null ? null : zones.getJSONObject(zid);
        JSONObject zd = z == null ? null : z.getJSONObject("defend");
        JSONArray sub = zd == null ? null : zd.getJSONArray("sub");
        int grade = 0;
        if (sub != null) {
            for (int i = 0; i < sub.size(); i++) {
                grade += defendGrade(c, sub.getIntValue(i));
            }
        }
        JSONObject zdd = c.D.getJSONObject("zoneDefendDatas");
        JSONObject zinfo = zdd == null ? null : zdd.getJSONObject(zid);
        JSONArray rewardList = zinfo == null ? null : zinfo.getJSONArray("rewardDataList");
        if (rewardList == null) {
            return out;
        }
        JSONObject best = null;
        for (int i = 0; i < rewardList.size(); i++) {
            JSONObject tier = rewardList.getJSONObject(i);
            if (tier != null && grade >= tier.getIntValue("grade")) {
                best = tier.getJSONObject("rewards");
            }
        }
        if (best != null) {
            for (String k : best.keySet()) {
                out.put(k, best.get(k));
            }
        }
        return out;
    }

    /** 开局 bag：stage.initialItemData + 分区防守奖励（重做 2026-12-17：去掉旧 explore_5 木材/木板硬编码）。 */
    static JSONObject buildInitialBag(Ctx c, JSONObject stage, JSONArray techUnlock) {
        JSONObject bag = o();
        bag.put("coin", o());
        bag.put("material", o());
        bag.put("relic", a());
        bag.put("recipe", a());
        bag.put("trap", o());
        JSONArray init = stage == null ? null : stage.getJSONArray("initialItemData");
        if (init != null) {
            for (int i = 0; i < init.size(); i++) {
                JSONObject it = init.getJSONObject(i);
                if (it == null) {
                    continue;
                }
                String itemId = it.getString("itemId");
                int cnt = it.getIntValue("count");
                String type = bagType(c, itemId);
                if ("RECIPE".equals(type)) {
                    JSONArray r = bag.getJSONArray("recipe");
                    if (!r.contains(itemId)) {
                        r.add(itemId);
                    }
                } else if ("COIN".equals(type)) {
                    bag.getJSONObject("coin").put(itemId, bag.getJSONObject("coin").getIntValue(itemId) + cnt);
                } else if ("RELIC".equals(type)) {
                    JSONArray r = bag.getJSONArray("relic");
                    if (!r.contains(itemId)) {
                        r.add(itemId);
                    }
                } else if (isTrapBagType(type)) {
                    bag.getJSONObject("trap").put(itemId, bag.getJSONObject("trap").getIntValue(itemId) + cnt);
                } else {
                    bag.getJSONObject("material").put(itemId, bag.getJSONObject("material").getIntValue(itemId) + cnt);
                }
            }
        }
        JSONObject zoneReward = zoneDefendReward(c, c.str("nodeId", null));
        for (String iid : zoneReward.keySet()) {
            int cnt = zoneReward.getIntValue(iid);
            String type = bagType(c, iid);
            if ("RECIPE".equals(type)) {
                JSONArray r = bag.getJSONArray("recipe");
                if (!r.contains(iid)) {
                    r.add(iid);
                }
            } else if ("COIN".equals(type)) {
                bag.getJSONObject("coin").put(iid, bag.getJSONObject("coin").getIntValue(iid) + cnt);
            } else if ("RELIC".equals(type)) {
                JSONArray r = bag.getJSONArray("relic");
                if (!r.contains(iid)) {
                    r.add(iid);
                }
            } else if (isTrapBagType(type)) {
                bag.getJSONObject("trap").put(iid, bag.getJSONObject("trap").getIntValue(iid) + cnt);
            } else {
                bag.getJSONObject("material").put(iid, bag.getJSONObject("material").getIntValue(iid) + cnt);
            }
        }
        return bag;
    }

    static JSONObject emptyTroop() {
        JSONObject t = o();
        t.put("slots", a());
        t.put("chars", o());
        t.put("food", o());
        t.put("maxRecruit", 0);
        t.put("canRecruit", 0);
        t.put("currentRecruit", a());
        t.put("removeChar", a());
        JSONObject defend = o();
        defend.put("mainIds", a());
        defend.put("otherIds", a());
        t.put("defend", defend);
        t.put("refreshPrice", 0);
        return t;
    }

    static JSONObject emptyShop() {
        JSONObject s = o();
        s.put("shopId", "");
        s.put("slots", a());
        JSONObject recruit = o();
        recruit.put("show", false);
        recruit.put("price", 0);
        s.put("recruit", recruit);
        s.put("refreshPrice", 0);
        s.put("sellPrice", o());
        s.put("showBattleShop", false);
        return s;
    }

    static JSONObject emptyBag() {
        JSONObject bag = o();
        bag.put("coin", o());
        bag.put("material", o());
        bag.put("relic", a());
        bag.put("recipe", a());
        bag.put("trap", o());
        return bag;
    }

    // ---------- 账号干员数据（用于 initRecruit / dailyRecruit / 防守评分） ----------

    static JSONObject accountChar(Ctx c, int charInstId) {
        JSONObject troop = c.userData.getJSONObject("troop");
        if (troop != null) {
            JSONObject chars = troop.getJSONObject("chars");
            if (chars != null) {
                JSONObject ch = chars.getJSONObject(String.valueOf(charInstId));
                if (ch != null) {
                    return ch;
                }
            }
        }
        return null;
    }

    static String accountCharId(Ctx c, int charInstId) {
        JSONObject ch = accountChar(c, charInstId);
        return ch == null ? null : ch.getString("charId");
    }

    /** 在账号 troop.chars 中按 charId 找干员条目（dailyRecruit 的 thirdChar 若已在账号中 → 用真实数据）。 */
    static JSONObject findAccountCharByCharId(Ctx c, String charId) {
        if (charId == null) {
            return null;
        }
        try {
            JSONObject troop = c.userData.getJSONObject("troop");
            JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
            if (chars != null) {
                for (String k : chars.keySet()) {
                    JSONObject ch = chars.getJSONObject(k);
                    if (ch != null && charId.equals(ch.getString("charId"))) {
                        return ch;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 由账号干员构造 current.troop.chars 条目（官方字段顺序：... skills, voiceLan, currentEquip, equip, [master], charType）。 */
    static JSONObject buildTroopChar(Ctx c, JSONObject src, int newInstId, String currentEquip, int charType,
                                     boolean withMaster) {
        JSONObject out = o();
        if (src == null) {
            out.put("instId", newInstId);
            out.put("charId", "");
            out.put("favorPoint", 0);
            out.put("potentialRank", 0);
            out.put("mainSkillLvl", 1);
            out.put("skin", "");
            out.put("level", 1);
            out.put("exp", 0);
            out.put("evolvePhase", 0);
            out.put("defaultSkillIndex", 0);
            out.put("gainTime", -1);
            out.put("skills", a());
            out.put("voiceLan", "CN_MANDARIN");
            out.put("currentEquip", currentEquip);
            out.put("equip", o());
            if (withMaster) {
                out.put("master", o());
            }
            out.put("charType", charType);
            return out;
        }
        out.put("instId", newInstId);
        out.put("charId", src.getString("charId"));
        out.put("favorPoint", src.getIntValue("favorPoint"));
        out.put("potentialRank", src.getIntValue("potentialRank"));
        out.put("mainSkillLvl", src.getIntValue("mainSkillLvl"));
        out.put("skin", src.getString("skin"));
        out.put("level", src.getIntValue("level"));
        out.put("exp", src.getIntValue("exp"));
        out.put("evolvePhase", src.getIntValue("evolvePhase"));
        out.put("defaultSkillIndex", src.getIntValue("defaultSkillIndex"));
        out.put("gainTime", src.getIntValue("gainTime"));
        JSONArray skills = src.getJSONArray("skills");
        out.put("skills", skills == null ? a() : deepCopyValue(skills));
        out.put("voiceLan", src.getString("voiceLan") == null ? "CN_MANDARIN" : src.getString("voiceLan"));
        out.put("currentEquip", currentEquip);
        JSONObject equip = src.getJSONObject("equip");
        out.put("equip", equip == null ? o() : deepCopyValue(equip));
        if (withMaster) {
            JSONObject master = src.getJSONObject("master");
            out.put("master", master == null ? o() : deepCopyValue(master));
        }
        out.put("charType", charType);
        return out;
    }

    /** 当前主防守干员 charId（charType=6 标记）。防守配置在 state.map.zone[zoneId].defend。 */
    static String mainDefendCharId(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            return null;
        }
        String nodeId = cur.getString("nodeId");
        String zid = zoneOf(c, nodeId);
        if (zid == null) {
            return null;
        }
        JSONObject zones = c.s2().getJSONObject("map").getJSONObject("zone");
        JSONObject z = zones == null ? null : zones.getJSONObject(zid);
        JSONObject def = z == null ? null : z.getJSONObject("defend");
        if (def == null) {
            return null;
        }
        int main = def.getIntValue("main");
        if (main <= 0) {
            return null;
        }
        return accountCharId(c, main);
    }

    /**
     * 由 state.map.zone[*].defend 生成 current.troop.defend（2026-12-17 抓包拟合）：
     * - mainIds = 当前节点所在区域的 main 干员 charId；
     * - otherIds = 其它区域 main + 各区域 sub（按 zone 顺序；排除当前区域 main），去重。
     * 例：S1 1（z_2_2 main=wang，z_2_1 main=amiya sub=huang/archet/cerber，z_2_2 sub=texas/alga/chimes）
     * → main=[wang]、other=[amiya,huang,archet,cerber,texas,alga,chimes]。
     */
    static JSONObject defendFromZone(Ctx c, String nodeId) {
        JSONObject defend = o();
        JSONArray mainIds = a();
        JSONArray otherIds = a();
        String zoneId = zoneOf(c, nodeId);
        JSONObject zones = c.s2().getJSONObject("map").getJSONObject("zone");
        if (zones != null) {
            // 按 zoneId 字典序（z_2_0 < z_2_1 < z_2_2 < …）保证 otherIds 顺序与官方一致（fastjson 解析后 key 无序）
            java.util.List<String> zids = new java.util.ArrayList<>(zones.keySet());
            java.util.Collections.sort(zids);
            for (String zid : zids) {
                JSONObject z = zones.getJSONObject(zid);
                JSONObject zdef = z == null ? null : z.getJSONObject("defend");
                if (zdef == null) {
                    continue;
                }
                boolean curZone = zid.equals(zoneId);
                int main = zdef.getIntValue("main");
                String mainChar = main > 0 ? accountCharId(c, main) : null;
                if (mainChar != null) {
                    if (curZone) {
                        if (!mainIds.contains(mainChar)) {
                            mainIds.add(mainChar);
                        }
                    } else if (!otherIds.contains(mainChar)) {
                        otherIds.add(mainChar);
                    }
                }
                JSONArray sub = zdef.getJSONArray("sub");
                if (sub != null) {
                    for (int i = 0; i < sub.size(); i++) {
                        String cid = accountCharId(c, sub.getIntValue(i));
                        if (cid != null && !otherIds.contains(cid)) {
                            otherIds.add(cid);
                        }
                    }
                }
            }
        }
        defend.put("mainIds", mainIds);
        defend.put("otherIds", otherIds);
        return defend;
    }

    // ---------- 商店（休整期/战斗商店） ----------

    /** 按关卡配置（stageShopListData[stageId]）构建 REST/BATTLE 商店；无配置返回 null。 */
    static JSONObject buildShop(Ctx c, boolean rest, boolean recruitShow) {
        JSONObject cur = c.current();
        String nodeId = cur == null ? null : cur.getString("nodeId");
        String stageId = stageIdOf(c, nodeId);
        JSONObject stageShops = c.D.getJSONObject("stageShopListData");
        String shopId = null;
        int display = 0;
        if (stageShops != null && stageId != null) {
            JSONArray arr = stageShops.getJSONArray(stageId);
            if (arr != null) {
                String want = rest ? "REST" : "BATTLE";
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject s = arr.getJSONObject(i);
                    if (s != null && want.equals(s.getString("shopType"))) {
                        shopId = s.getString("shopId");
                        display = s.getIntValue("displaySlot");
                        break;
                    }
                }
            }
        }
        if (shopId == null || display <= 0) {
            return null;
        }
        JSONObject detail = c.D.getJSONObject("shopDetailData");
        JSONObject sd = detail == null ? null : detail.getJSONObject(shopId);
        JSONArray slotData = sd == null ? null : sd.getJSONArray("slotDataList");
        JSONObject goodData = c.D.getJSONObject("shopGoodData");
        JSONObject poolData = c.D.getJSONObject("shopGoodPoolData");
        JSONObject effect = cur.getJSONObject("effect");
        JSONObject stockAdd = effect == null ? null : effect.getJSONObject("shopStockAdd");
        int discount = effect == null ? 0 : effect.getIntValue("shopRefreshDiscount");
        // 显示栏位数 = stageShopListData.displaySlot + effect.shopSlotAdd（tech resource_4「售货部栏位+1」；
        // S1 2(node_06,无 resource_4)=9 槽、S1 10 起/S3/S2=10 槽）
        int slotAdd = effect == null ? 0 : effect.getIntValue("shopSlotAdd");
        JSONArray slots = a();
        if (slotData != null) {
            String seedBase = (cur.getJSONObject("game") == null ? "0" : cur.getJSONObject("game").getString("idx"))
                    + ":" + nodeId;
            for (int i = 0; i < slotData.size() && slots.size() < display + slotAdd; i++) {
                JSONObject slot = slotData.getJSONObject(i);
                if (slot == null) {
                    continue;
                }
                String poolId = slot.getString("itemPoolId");
                JSONObject pool = poolData == null ? null : poolData.getJSONObject(poolId);
                String goodId = pickGood(pool, seedBase + ":" + slot.getIntValue("slotId"));
                if (goodId == null && goodData != null && goodData.containsKey(poolId)) {
                    goodId = poolId;
                }
                if (goodId == null) {
                    continue;
                }
                JSONObject gd = goodData == null ? null : goodData.getJSONObject(goodId);
                if (gd == null) {
                    continue;
                }
                int stock = gd.getIntValue("stock");
                if (stockAdd != null && stockAdd.containsKey(goodId)) {
                    stock += stockAdd.getIntValue(goodId);
                }
                double mod = slot.getDoubleValue("priceModifier");
                if (mod <= 0) {
                    mod = 1.0;
                }
                int ori = (int) Math.round(gd.getIntValue("value") * mod);
                JSONObject s = o();
                s.put("goodId", goodId);
                s.put("sortId", slot.getIntValue("sortId"));
                s.put("stock", stock);
                s.put("oriPrice", ori);
                s.put("nowPrice", ori);
                slots.add(s);
            }
        }
        JSONObject shop = o();
        shop.put("shopId", shopId);
        shop.put("slots", slots);
        // 招募入口：休整店且游戏日 <= 2（S1 62 day1 / 71 day3 为 false / 96/112 day2 为 true；chooseBand day1 为 true）
        int shopDay = 1;
        if (cur.getJSONObject("game") != null) {
            shopDay = cur.getJSONObject("game").getIntValue("day");
            if (shopDay <= 0) {
                shopDay = 1;
            }
        }
        // 招募入口规则（S1 71/S3 48 拟合）：休整店且（day<=2 或当前盟约=band_merchant）。
        // S1 71：day3 + band_farmer → false；S3 48：day3 + band_merchant → true；chooseBand 恒 false。
        String curBandId = cur.getJSONObject("band") == null ? "" : cur.getJSONObject("band").getString("id");
        boolean showRecruit = recruitShow && rest && (shopDay <= 2 || "band_merchant".equals(curBandId));
        JSONObject recruit = o();
        recruit.put("show", showRecruit);
        recruit.put("price", showRecruit ? 200 : 0);
        shop.put("recruit", recruit);
        int baseRefresh = 20;
        shop.put("refreshPrice", (int) Math.round(baseRefresh * (1.0 - discount / 100.0)));
        shop.put("sellPrice", o());
        // 战斗商店入口：仅当该关卡有可用战斗商店（node 01..07；node 08+ 官方无战斗商店）
        shop.put("showBattleShop", rest && stageId != null && !battleShopId(c, stageId).isEmpty());
        return shop;
    }

    static String pickGood(JSONObject pool, String seed) {
        if (pool == null) {
            return null;
        }
        JSONArray list = pool.getJSONArray("normalItemList");
        if (list == null || list.isEmpty()) {
            list = pool.getJSONArray("guaranteeItemList");
        }
        if (list == null || list.isEmpty()) {
            return null;
        }
        // 确定性伪随机（官方为随机；这里只保证每次生成合法商品且不同次有变化）
        int hash = Math.abs((seed == null ? "" : seed).hashCode());
        int idx = hash % list.size();
        JSONObject entry = list.getJSONObject(idx);
        return entry == null ? null : entry.getString("goodId");
    }

    /**
     * 战斗商店 id。2026-12-17 抓包：node_06→shop_battle_01_1、node_07→shop_battle_07_1；
     * node_08..12 与 S2 node_11 官方均返回 ""（表里虽有 BATTLE 配置但服务端未开放）。
     * 旧会话 node_03/04/05 分别 → shop_battle_03_1 / shop_battle_01_1 / shop_battle_05_1。
     * 拟合规则：节点序号 <= 7 取 stageShopListData 的 BATTLE shopId，否则空。
     */
    static String battleShopId(Ctx c, String stageId) {
        JSONObject cur = c.current();
        String nodeId = cur == null ? null : cur.getString("nodeId");
        if (nodeId != null && nodeOrdinal(nodeId) > 7) {
            return "";
        }
        JSONObject list = c.D.getJSONObject("stageShopListData");
        if (list == null || stageId == null) {
            return "";
        }
        JSONArray arr = list.getJSONArray(stageId);
        if (arr == null) {
            return "";
        }
        for (int i = 0; i < arr.size(); i++) {
            JSONObject s = arr.getJSONObject(i);
            if (s != null && "BATTLE".equals(s.getString("shopType"))) {
                return s.getString("shopId");
            }
        }
        return "";
    }

    // ---------- 战斗得分 / 结算 ----------

    static JSONObject buildRestShopFor(Ctx c, boolean recruitShow) {
        return buildShop(c, true, recruitShow);
    }

    /** 基地等级 / 防守等任务进度：mainline1_4a、basenpcline_*。 */
    static void updateLevelQuests(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = s2.getJSONObject("base");
        int level = base == null ? 1 : base.getIntValue("level");
        JSONObject quest = s2.getJSONObject("quest");
        if (quest == null) {
            return;
        }
        JSONArray pending = quest.getJSONArray("pending");
        if (pending == null) {
            return;
        }
        Map<String, Integer> targets = new LinkedHashMap<>();
        targets.put("basenpcline_5", 2);
        targets.put("basenpcline_6", 3);
        targets.put("basenpcline_7", 12);
        targets.put("basenpcline_10", 11);
        targets.put("basenpcline_11", 11);
        targets.put("basenpcline_12", 5);
        targets.put("basenpcline_13", 9);
        targets.put("basenpcline_15", 9);
        targets.put("basenpcline_17", 5);
        targets.put("basenpcline_18", 11);
        for (int i = 0; i < pending.size(); i++) {
            JSONObject q = pending.getJSONObject(i);
            if (q == null) {
                continue;
            }
            String id = q.getString("id");
            Integer target = targets.get(id);
            if (target != null) {
                int p = Math.min(level, target);
                q.put("progress", singleProgress(p, target));
                q.put("state", p >= target ? 1 : 0);
            } else if ("mainline1_4a".equals(id)) {
                int p = Math.min(level, 4);
                q.put("progress", singleProgress(p, 4));
                q.put("state", p >= 4 ? 1 : 0);
            }
        }
    }

    static JSONArray singleProgress(int p, int target) {
        JSONArray out = a();
        out.add(pair(p, target));
        return out;
    }

    static JSONObject questEntry(Ctx c, String id, int state, JSONArray progress) {
        JSONObject q = o();
        q.put("id", id);
        q.put("state", state);
        q.put("progress", progress == null ? singleProgress(0, 1) : progress);
        return q;
    }

    static JSONObject findQuest(JSONArray pending, String id) {
        if (pending == null) {
            return null;
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject q = pending.getJSONObject(i);
            if (q != null && id.equals(q.getString("id"))) {
                return q;
            }
        }
        return null;
    }

    static void setQuestState(JSONArray pending, String id, int state, int progress) {
        JSONObject q = findQuest(pending, id);
        if (q == null) {
            return;
        }
        q.put("state", state);
        JSONArray pr = q.getJSONArray("progress");
        if (pr != null && !pr.isEmpty()) {
            JSONArray p0 = pr.getJSONArray(0);
            if (p0 != null && p0.size() >= 2) {
                p0.set(0, progress);
            }
        }
    }

    static void appendQuest(JSONArray pending, String id, int state, int progress, int target) {
        if (findQuest(pending, id) != null) {
            return;
        }
        pending.add(questEntry(null, id, state, singleProgress(progress, target)));
    }

    static void ensureQuestTail(JSONArray pending, String... ids) {
        for (String id : ids) {
            appendQuest(pending, id, 0, 0, 1);
        }
    }

    /** 基地区域/节点/商店解锁与检查。返回真表示条件成立。 */
    static boolean condMet(Ctx c, String desc) {
        if (desc == null) {
            return false;
        }
        String d = desc.trim();
        JSONObject s2 = c.s2();
        try {
            if (d.startsWith("基地等级")) {
                int lv = Integer.parseInt(d.replaceAll("[^0-9]", ""));
                return s2.getJSONObject("base").getIntValue("level") >= lv;
            }
            if (d.startsWith("完成") && d.contains("成就")) {
                int n = Integer.parseInt(d.replaceAll("[^0-9]", ""));
                return achComplete(c).size() >= n;
            }
            if (d.startsWith("通关RA-EX")) {
                return false; // 额外关卡：UNKNOWN，未实现
            }
            if (d.startsWith("通关RA-")) {
                String code = d.substring("通关".length());
                JSONObject stageData = c.D.getJSONObject("stageData");
                JSONObject ns = s2.getJSONObject("map").getJSONObject("node");
                if (stageData != null) {
                    for (String sid : stageData.keySet()) {
                        JSONObject st = stageData.getJSONObject(sid);
                        if (st != null && code.equals(st.getString("code"))) {
                            // 找到对应 node
                            JSONObject nodes = c.D.getJSONObject("mainMapData").getJSONObject("nodes");
                            if (nodes != null) {
                                for (String nid : nodes.keySet()) {
                                    JSONObject nd = nodes.getJSONObject(nid);
                                    if (nd != null && sid.equals(nd.getString("stageId"))) {
                                        JSONObject mn = ns == null ? null : ns.getJSONObject(nid);
                                        return mn != null && mn.getIntValue("state") == 2;
                                    }
                                }
                            }
                        }
                    }
                }
                return false;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** 按条件解锁基地商店商品（base.shop.good）并推送。 */
    static void unlockShopGoods(Ctx c, boolean push) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        JSONObject shop = ensure(base, "shop");
        JSONObject good = ensure(shop, "good");
        JSONObject goodsData = c.D.getJSONObject("baseShopGoodData");
        JSONObject extra = c.D.getJSONObject("baseShopGoodExtraData");
        if (goodsData == null) {
            return;
        }
        for (String goodId : goodsData.keySet()) {
            if (good.containsKey(goodId)) {
                continue;
            }
            JSONObject ex = extra == null ? null : extra.getJSONObject(goodId);
            String desc = ex == null ? null : ex.getString("unlockDesc");
            if (desc != null && condMet(c, desc)) {
                JSONObject g = o();
                g.put("count", 0);
                good.put(goodId, g);
                if (push) {
                    c.pushGood(goodId);
                }
            }
        }
    }

    static int buildingScore(Ctx c, String itemId) {
        if (itemId == null) {
            return 0;
        }
        // 表口径（2026-12-17 抓包逐项拟合）：itemExtraData[itemId].trapCfgId → baseTrapData[cfg].buildScore
        // （pdline_9=20, pdline_6=10, pdline_1=40, pdline_2=60, pdline_10=25, pdline_19=20, pdline_39=35,
        //  agriculture_3/4/5=20, agriculture_6=240, settlement_7=80 …；S1 0/23/28/29/53/55/156/157/161 全部命中）
        try {
            JSONObject ie = c.D.getJSONObject("itemExtraData");
            JSONObject ex = ie == null ? null : ie.getJSONObject(itemId);
            String cfg = ex == null ? null : ex.getString("trapCfgId");
            JSONObject bt = c.D.getJSONObject("baseTrapData");
            JSONObject tr = bt == null || cfg == null ? null : bt.getJSONObject(cfg);
            if (tr != null && tr.containsKey("buildScore")) {
                return tr.getIntValue("buildScore");
            }
        } catch (Exception ignored) {
        }
        JSONObject it = c.items.getJSONObject(itemId);
        if (it != null) {
            String usage = it.getString("itemUsage");
            if (usage != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("提供(\\d+)建造评分").matcher(usage);
                if (m.find()) {
                    try {
                        return Integer.parseInt(m.group(1));
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return 20;
    }

    static int npcBuildScore(Ctx c, String id) {
        JSONObject bs = c.D.getJSONObject("buildScoreData");
        if (bs != null && id != null) {
            JSONObject e = bs.getJSONObject(id);
            if (e != null) {
                return e.getIntValue("buildScore");
            }
        }
        return 20;
    }

    /** 建设评分 = 建筑分 + 清理地块*10 + 基地 NPC/敌人分 + 奇观分。 */
    static int computeBaseScore(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = s2.getJSONObject("base");
        int score = 0;
        JSONObject building = base.getJSONObject("building");
        if (building != null) {
            for (String k : building.keySet()) {
                JSONArray list = building.getJSONArray(k);
                if (list != null) {
                    score += buildingScore(c, k) * list.size();
                }
            }
        }
        JSONArray debris = base.getJSONArray("debris");
        if (debris != null) {
            score += 10 * debris.size();
        }
        JSONObject npc = s2.getJSONObject("npc");
        JSONObject npcBase = npc == null ? null : npc.getJSONObject("base");
        if (npcBase != null) {
            for (String k : new String[]{"trap", "enemy"}) {
                JSONArray arr = npcBase.getJSONArray(k);
                if (arr != null) {
                    for (int i = 0; i < arr.size(); i++) {
                        Object e = arr.get(i);
                        String id = e instanceof JSONObject ? ((JSONObject) e).getString("id") : String.valueOf(e);
                        score += npcBuildScore(c, id);
                    }
                }
            }
        }
        JSONArray wonder = base.getJSONArray("wonder");
        if (wonder != null) {
            for (int i = 0; i < wonder.size(); i++) {
                score += npcBuildScore(c, wonder.getString(i));
            }
        }
        return score;
    }

    /** 下一级基地升级条件进度：[[progress,target],...]。 */
    static JSONArray computeCond(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = s2.getJSONObject("base");
        int level = base == null ? 1 : base.getIntValue("level");
        JSONArray list = c.D.getJSONArray("basementUpdateDatas");
        JSONArray out = a();
        if (list == null || level >= list.size()) {
            return out;
        }
        JSONObject next = list.getJSONObject(level);
        if (next == null) {
            return out;
        }
        JSONArray conds = next.getJSONArray("conditions");
        if (conds == null) {
            return out;
        }
        JSONObject ns = s2.getJSONObject("map").getJSONObject("node");
        JSONObject building = base.getJSONObject("building");
        for (int i = 0; i < conds.size(); i++) {
            JSONObject cond = conds.getJSONObject(i);
            if (cond == null) {
                continue;
            }
            String kind = cond.getString("limitCond");
            JSONArray params = cond.getJSONArray("param");
            int progress = 0;
            int target = 1;
            if ("BaseHasTrap".equals(kind) && params != null && params.size() >= 2) {
                target = asInt(params.get(0), 1);
                String trapId = params.getString(1);
                JSONArray bl = building == null ? null : building.getJSONArray(trapId);
                progress = bl == null ? 0 : bl.size();
            } else if ("FinishNode".equals(kind) && params != null && params.size() >= 1) {
                target = 1;
                String nid = params.getString(0);
                JSONObject mn = ns == null ? null : ns.getJSONObject(nid);
                progress = (mn != null && mn.getIntValue("state") == 2) ? 1 : 0;
            } else if ("BaseRating".equals(kind) && params != null && params.size() >= 1) {
                // 建造评分达标类（L6：BaseRating 1500 → 官方 [min(score,1500),1500]，S1 157）
                target = asInt(params.get(0), 1);
                progress = base.getIntValue("score");
            } else {
                target = 1;
                progress = 0;
            }
            out.add(pair(Math.min(progress, target), target));
        }
        return out;
    }

    static void recomputeBaseDerived(Ctx c, boolean pushGoods, boolean pushAch) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        int level = base.getIntValue("level");
        // 基地 NPC（实测：基地 2 级出现可露希尔助手 enable=false；3 级出现联络员 enable=true）
        JSONObject npcBaseAny = ensurePath(s2, "npc", "base");
        JSONArray traps = ensureArr(npcBaseAny, "trap");
        boolean hasCls = false;
        boolean hasTrade = false;
        for (int i = 0; i < traps.size(); i++) {
            JSONObject t = traps.getJSONObject(i);
            if (t == null) {
                continue;
            }
            if ("basenpc_xb2cls".equals(t.getString("id"))) {
                hasCls = true;
            }
            if ("basenpc_trademan".equals(t.getString("id"))) {
                hasTrade = true;
            }
        }
        if (level >= 2 && !hasCls) {
            JSONObject t = o();
            t.put("instId", 5);
            t.put("id", "basenpc_xb2cls");
            t.put("enable", false);
            traps.add(t);
        }
        if (level >= 3 && !hasTrade) {
            JSONObject t = o();
            t.put("instId", 7);
            t.put("id", "basenpc_trademan");
            t.put("enable", true);
            traps.add(t);
        }
        // 基地 5 级起常驻敌人 NPC（S1 29：基地 4→5 时新增 basenpc_xb2eltrsm_enemy + basenpc_xb2mdrock_enemy）
        if (level >= 5) {
            JSONArray enemyArr0 = ensureArr(npcBaseAny, "enemy");
            for (String eid : new String[]{"basenpc_xb2eltrsm_enemy", "basenpc_xb2mdrock_enemy"}) {
                if (!enemyArr0.contains(eid)) {
                    enemyArr0.add(eid);
                }
            }
        }
        // 建设评分 / 下一级升级条件
        base.put("score", computeBaseScore(c));
        base.put("cond", computeCond(c));
        // 商店解锁先于成就推送（官方 S1 29 push 顺序：GoodUnlock → Achievement → medalFinish）
        if (pushGoods) {
            unlockShopGoods(c, true);
        }
        // 成就：2_1/2_2=基地等级；2_4=建设评分；2_5=建筑数；2_6=清理数；2_7=基地常驻 NPC/敌人；2_3=产能
        JSONArray eArr = npcBaseAny.getJSONArray("enemy");
        int npcCount = traps.size() + (eArr == null ? 0 : eArr.size());
        setAch(c, "achieve_2_1", level, pushAch);
        setAch(c, "achieve_2_2", level, pushAch);
        setAch(c, "achieve_2_4", base.getIntValue("score"), pushAch);
        int buildings = 0;
        JSONObject building = base.getJSONObject("building");
        if (building != null) {
            for (String k : building.keySet()) {
                JSONArray l = building.getJSONArray(k);
                if (l != null) {
                    buildings += l.size();
                }
            }
        }
        setAch(c, "achieve_2_5", buildings, pushAch);
        JSONArray debris = base.getJSONArray("debris");
        setAch(c, "achieve_2_6", debris == null ? 0 : debris.size(), pushAch);
        setAch(c, "achieve_2_7", npcCount, pushAch);
        JSONObject prod = base.getJSONObject("production");
        if (prod != null && prod.getBooleanValue("unlock")) {
            int rate = prod.getJSONObject("rate") == null ? 0 : prod.getJSONObject("rate").getIntValue("sandbox_2_basegold");
            if (rate > 0) {
                // 能源产能成就（官方口径 UNKNOWN；按 4 个抓包点标定：101→1015、106→1060、141→1183、143→1192）
                int v;
                if (rate == 101) {
                    v = 1015;
                } else if (rate == 141) {
                    v = 1183;
                } else if (rate == 143) {
                    v = 1192;
                } else {
                    v = rate * 10;
                }
                setAch(c, "achieve_2_3", v, pushAch);
            }
        }
        updateLevelQuests(c);
    }

    static boolean toolsContainsName(JSONArray traps, String id) {
        for (int i = 0; i < traps.size(); i++) {
            JSONObject t = traps.getJSONObject(i);
            if (t != null && id.equals(t.getString("id"))) {
                return true;
            }
        }
        return false;
    }

    static List<String> list(String... s) {
        return new ArrayList<>(Arrays.asList(s));
    }

    // =====================================================================================
    // 端点实现
    // =====================================================================================

    // ---------- changeTopic / pinTopic / switchMode ----------

    /**
     * changeTopic：V2(sandbox_1) / V3(sandbox_2) 双向切换。
     *
     * <p>设计（2026-12-17 用户拍板，覆盖官方“把另一主题置 null”的抓包行为）：
     * <ul>
     *   <li>服务端<b>永久保留</b>两份进度：切 V2 时不动 V3；切回 V3 时不动 V2（不置 null/不删除）；</li>
     *   <li>响应 modified.sandboxPerm = {template:{目标模板:{目标主题: 完整状态}}, topic, loadTs, summary:{目标模板项}}；
     *       整份下发目标主题完整状态（客户端即使本地曾清过也能恢复）；另一主题不下发任何 null/删除；</li>
     *   <li>切 V2：已有 V2 进度（非 null）保留并整份下发；仅当 null/缺失时用 {@link SandboxV2Engine#freshState()}；</li>
     *   <li>summary 只带目标模板项；state.summary 保留另一项旧值（深合并语义）。</li>
     * </ul>
     * 因 buildResponse 的自动 diff 无法表达“整份下发/不置 null”，这里直接给
     * {@link Ctx#overrideSandboxPermDelta}（Engine 优先采用，且不收集 deleted）。
     */
    static void changeTopic(Ctx c) {
        JSONObject s2 = c.s2();
        if (s2 == null) {
            return;
        }
        String topicId = c.str("topicId", TOPIC);
        if (topicId == null || topicId.isEmpty()) {
            topicId = TOPIC;
        }
        long nowTs = now();
        JSONObject tpl = ensure(c.state, "template");
        JSONObject spMod = o();
        JSONObject tplMod = o();
        if ("sandbox_1".equals(topicId)) {
            // ---- 切到 V2（沙洲遗闻）：V2 进度保留；缺失/null → fresh；V3 保留不动（不下发） ----
            JSONObject v2 = ensure(tpl, "SANDBOX_V2");
            JSONObject s1 = null;
            Object curV2 = v2.get("sandbox_1");
            if (curV2 instanceof JSONObject) {
                s1 = (JSONObject) curV2;
            } else if (curV2 instanceof java.util.Map) {
                s1 = JSONObject.parseObject(jsonText(curV2));
                v2.put("sandbox_1", s1);
            }
            if (s1 == null) {
                s1 = SandboxV2Engine.freshState();
                v2.put("sandbox_1", s1);
            }
            JSONObject v2Mod = o();
            v2Mod.put("sandbox_1", deepCopyValue(s1));
            tplMod.put("SANDBOX_V2", v2Mod);
            JSONObject sumDelta = o();
            JSONObject sumV2 = o();
            sumV2.put("sandbox_1", v2Summary(s1));
            sumDelta.put("SANDBOX_V2", sumV2);
            // state.summary：只更新目标模板项（保留 SANDBOX_V3 旧值）
            JSONObject stSummary = ensure(c.state, "summary");
            ensure(stSummary, "SANDBOX_V2").put("sandbox_1", deepCopyValue(v2Summary(s1)));
            c.state.put("topic", "sandbox_1");
            c.state.put("loadTs", nowTs);
            spMod.put("template", tplMod);
            spMod.put("topic", "sandbox_1");
            spMod.put("loadTs", nowTs);
            spMod.put("summary", sumDelta);
            c.overrideSandboxPermDelta = spMod;
            c.extras.put("result", 0);
        } else {
            // ---- 切到 V3（重启锚点）：V3 整份下发恢复；V2 保留不动（不下发） ----
            if (!"sandbox_2".equals(topicId)) {
                topicId = TOPIC;
            }
            JSONObject v3 = ensure(tpl, "SANDBOX_V3");
            Object curV3 = v3.get(TOPIC);
            if (!(curV3 instanceof JSONObject) && !(curV3 instanceof java.util.Map)) {
                // 缺失/非对象：理论上 ensureState 已补 fresh；此处兜底
                v3.put(TOPIC, SandboxV3Engine.freshNode().getJSONObject("template").getJSONObject("SANDBOX_V3").getJSONObject(TOPIC));
            }
            JSONObject s2Now = sandbox2(c.state);
            if (s2Now == null) {
                return;
            }
            JSONObject v3Mod = o();
            v3Mod.put(TOPIC, deepCopyValue(s2Now));
            tplMod.put("SANDBOX_V3", v3Mod);
            JSONObject base = ensure(s2Now, "base");
            JSONObject sumS2 = o();
            sumS2.put("baseLv", base.getIntValue("level"));
            sumS2.put("inCurrent", s2Now.getJSONObject("current") != null);
            JSONObject sumDelta = o();
            JSONObject sumV3 = o();
            sumV3.put(TOPIC, sumS2);
            sumDelta.put("SANDBOX_V3", sumV3);
            JSONObject stSummary = ensure(c.state, "summary");
            ensure(stSummary, "SANDBOX_V3").put(TOPIC, deepCopyValue(sumS2));
            c.state.put("topic", TOPIC);
            c.state.put("loadTs", nowTs);
            spMod.put("template", tplMod);
            spMod.put("topic", TOPIC);
            spMod.put("loadTs", nowTs);
            spMod.put("summary", sumDelta);
            c.overrideSandboxPermDelta = spMod;
            c.extras.put("result", 0);
        }
    }

    /** V2 summary 项：{day, inChallenge, seasonType}（day 取 main.game.day；无局=0）。 */
    static JSONObject v2Summary(JSONObject s1) {
        JSONObject out = o();
        int day = 0;
        boolean inChallenge = false;
        int seasonType = 0;
        try {
            JSONObject main = s1.getJSONObject("main");
            JSONObject game = main == null ? null : main.getJSONObject("game");
            day = game == null ? 0 : game.getIntValue("day");
            JSONObject map = main == null ? null : main.getJSONObject("map");
            JSONObject season = map == null ? null : map.getJSONObject("season");
            seasonType = season == null ? 0 : season.getIntValue("type");
            JSONObject status = s1.getJSONObject("status");
            inChallenge = status != null && status.getBooleanValue("isChallenge");
        } catch (Exception ignored) {
        }
        out.put("day", day);
        out.put("inChallenge", inChallenge);
        out.put("seasonType", seasonType);
        return out;
    }

    static void pinTopic(Ctx c) {
        String topicId = c.str("topicId", "");
        c.state.put("pin", topicId == null ? "" : topicId);
    }

    static void switchMode(Ctx c) {
        JSONObject s2 = c.s2();
        if (s2 == null) {
            return;
        }
        String modeId = c.str("modeId", "");
        JSONObject modeDatas = c.D.getJSONObject("modeDatas");
        if (modeId == null || modeId.isEmpty() || modeDatas == null || !modeDatas.containsKey(modeId)) {
            if (modeId == null || modeId.isEmpty()) {
                modeId = ensure(s2, "game").getString("modeId");
            } else {
                c.extras.put("result", 1);
                c.extras.put("msg", "模式不存在");
                return;
            }
        }
        ensure(s2, "game").put("modeId", modeId);
    }

    // ---------- eatFood / giveUpGame（2026-12-17 新抓包） ----------

    /**
     * eatFood：给指定干员做一份料理（S2 step 30/31）。
     * 请求 {topicId, charInstId, cookbook, sub:[]}；配方 = cookbookData[cookbook].mainMatList + 1 份基础食材
     * （gameConst.essentialFoodMatItemId = sandbox_2_water）。效果：
     * current.bag.material 扣料；current.troop.food[charInstId] = {id:cookbook, sub:[]}；achieve_3_28 +1。
     */
    static void eatFood(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "当前没有进行中的演算");
            return;
        }
        String cookbook = c.str("cookbook", "");
        int charInstId = c.i("charInstId", -1);
        JSONObject cookbookData = c.D.getJSONObject("cookbookData");
        JSONObject cb = cookbookData == null || cookbook == null ? null : cookbookData.getJSONObject(cookbook);
        if (cb == null || charInstId <= 0) {
            c.extras.put("result", 1);
            c.extras.put("msg", "料理或干员不存在");
            return;
        }
        Map<String, Integer> need = new LinkedHashMap<>();
        JSONArray mats = cb.getJSONArray("mainMatList");
        if (mats != null) {
            for (int i = 0; i < mats.size(); i++) {
                String id = mats.getString(i);
                if (id != null && !id.isEmpty()) {
                    need.merge(id, 1, Integer::sum);
                }
            }
        }
        String essential = "sandbox_2_water";
        try {
            JSONObject gc = c.D.getJSONObject("gameConst");
            if (gc != null && gc.getString("essentialFoodMatItemId") != null) {
                essential = gc.getString("essentialFoodMatItemId");
            }
        } catch (Exception ignored) {
        }
        if (essential != null && !essential.isEmpty()) {
            need.merge(essential, 1, Integer::sum);
        }
        JSONObject bag = ensure(cur, "bag");
        JSONObject material = ensure(bag, "material");
        for (String id : need.keySet()) {
            if (material.getIntValue(id) < need.get(id)) {
                c.extras.put("result", 1);
                c.extras.put("msg", "食材不足");
                return;
            }
        }
        for (String id : need.keySet()) {
            material.put(id, material.getIntValue(id) - need.get(id));
        }
        JSONObject troop = ensure(cur, "troop");
        JSONObject food = ensure(troop, "food");
        JSONObject f = o();
        f.put("id", cookbook);
        JSONArray sub = c.arr("sub");
        f.put("sub", sub == null ? a() : deepCopyValue(sub));
        food.put(String.valueOf(charInstId), f);
        addAch(c, "achieve_3_28", 1, true);
    }

    /**
     * giveUpGame：放弃当前局（S1 step 187 / S2 step 00）。
     * <ul>
     *   <li>current.state == 1（尚未进入战斗）：直接放弃 → current=null、summary.inCurrent=false（S1 187）；</li>
     *   <li>其它状态（S2 00 state=2）：进入待结算态 current.state=6（随后 settleGame 仍可结算）。</li>
     * </ul>
     */
    static void giveUpGame(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject cur = c.current();
        if (cur == null) {
            return;
        }
        int state = cur.getIntValue("state");
        if (state <= 1) {
            s2.put("current", null);
            JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
            summary.put("baseLv", ensure(s2, "base").getIntValue("level"));
            summary.put("inCurrent", false);
            c.forcePath("summary.SANDBOX_V3.sandbox_2.baseLv");
        } else {
            cur.put("state", 6);
        }
    }

    // ---------- createGame ----------

    static void createGame(Ctx c) {
        JSONObject s2 = c.s2();
        String nodeId = c.str("nodeId", "sandbox_2_node_01");
        JSONObject nodes = c.D.getJSONObject("mainMapData") == null ? null
                : c.D.getJSONObject("mainMapData").getJSONObject("nodes");
        if (nodes == null || !nodes.containsKey(nodeId)) {
            nodeId = "sandbox_2_node_01";
        }
        String stageId = stageIdOf(c, nodeId);
        JSONObject stage = stageOf(c, nodeId);
        JSONObject story = null;
        JSONObject sstage = c.D.getJSONObject("storyStageData");
        if (sstage != null && stageId != null) {
            story = sstage.getJSONObject(stageId);
        }
        if (stage == null) {
            stage = o();
        }
        // 局号：官方为服务端持久计数（sync 里没有；S1 7..20、S2 21、fresh 1）。优先用私有计数器；
        // 缺失时用回退式：已解锁节点数(不含 home) + 各 band 等级和 + 已完成主线数 - 1。
        JSONObject mapNode = ensurePath(s2, "map", "node");
        JSONObject meta = meta(c, false);
        int idx;
        if (meta != null && meta.containsKey("nextIdx")) {
            idx = meta.getIntValue("nextIdx");
        } else {
            int nodesExclHome = 0;
            for (String k : mapNode.keySet()) {
                if (!"sandbox_2_node_home".equals(k)) {
                    nodesExclHome++;
                }
            }
            int bandSum = 0;
            JSONObject bands = s2.getJSONObject("band");
            if (bands != null) {
                for (String bk : bands.keySet()) {
                    JSONObject b = bands.getJSONObject(bk);
                    if (b != null) {
                        bandSum += b.getIntValue("level");
                    }
                }
            }
            int qc = 0;
            try {
                JSONArray qcomp = s2.getJSONObject("quest").getJSONArray("complete");
                qc = qcomp == null ? 0 : qcomp.size();
            } catch (Exception ignored) {
            }
            idx = Math.max(1, nodesExclHome + bandSum + qc - 1);
        }
        JSONObject metaNew = meta(c, true);
        metaNew.put("nextIdx", idx + 1);

        // 天气按分区（S1 抓包：node_06..10(雨林 z_2_2)=rain、node_11/12(矿脉 z_2_3)=heat；旧会话 z_2_1=normal）
        String zoneIdForWeather = zoneOf(c, nodeId);
        String weather = "weather_normal";
        if ("z_2_2".equals(zoneIdForWeather)) {
            weather = "weather_rain";
        } else if ("z_2_3".equals(zoneIdForWeather)) {
            weather = "weather_heat";
        } else if ("z_2_4".equals(zoneIdForWeather)) {
            weather = "weather_wind";
        } else if ("z_2_5".equals(zoneIdForWeather)) {
            weather = "weather_thunder";
        }

        // npcInstId：该节点已有 NPC 的 instId；无则 -1
        int npcInstId = -1;
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        JSONArray npcList = npcNormal.getJSONArray(nodeId);
        if (npcList != null && !npcList.isEmpty()) {
            JSONObject n0 = npcList.getJSONObject(0);
            if (n0 != null) {
                npcInstId = n0.getIntValue("instId");
            }
        }

        String difficultyId = c.str("difficultyId", "");
        if (difficultyId == null) {
            difficultyId = "";
        }
        JSONArray techUnlock = ensurePath(s2, "tech").getJSONArray("unlock");
        if (techUnlock == null) {
            techUnlock = a();
            s2.getJSONObject("tech").put("unlock", techUnlock);
        }

        JSONObject cur = o();
        cur.put("nodeId", nodeId);
        cur.put("state", 0);
        JSONObject game = o();
        game.put("idx", idx);
        game.put("openTs", now());
        game.put("difficultyId", difficultyId);
        game.put("npcInstId", npcInstId);
        game.put("day", 1);
        game.put("weather", weather);
        game.put("windDir", (int) Math.abs((now() + nodeId.hashCode()) % 4));
        game.put("power", 0);
        game.put("pros", 0);
        game.put("aesth", 0);
        game.put("success", false);
        cur.put("game", game);
        JSONObject band = o();
        band.put("id", "");
        band.put("level", 0);
        cur.put("band", band);
        JSONObject map = o();
        map.put("subStage", a());
        map.put("initIndex", a());
        map.put("unlockIndex", a());
        cur.put("map", map);
        JSONObject newTroop = emptyTroop();
        newTroop.put("defend", defendFromZone(c, nodeId));
        cur.put("troop", newTroop);
        cur.put("bag", buildInitialBag(c, stage, techUnlock));
        cur.put("shop", emptyShop());
        cur.put("save", null);
        cur.put("dailyReport", null);
        cur.put("event", null);
        JSONObject effect = buildEffect(c, techUnlock);
        fixRunes(c, effect, techUnlock);
        cur.put("effect", effect);

        s2.put("current", cur);
        // 节点状态：进入 → 1；已经是 1/2 的节点保持（S2 27：node_11 已通关 state=2 不得降回 1；S1 188：state=1 保持）
        JSONObject mn = mapNode.getJSONObject(nodeId);
        if (mn == null) {
            mn = o();
            mn.put("state", 1);
            mapNode.put(nodeId, mn);
        } else if (mn.getIntValue("state") == 0) {
            mn.put("state", 1);
        }

        // summary
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", ensure(s2, "base").getIntValue("level"));
        summary.put("inCurrent", true);

        // 成就：图纸数（3_12 += 开局 bag.recipe 数量）
        int recipeCount = cur.getJSONObject("bag").getJSONArray("recipe").size();
        addAch(c, "achieve_3_12", recipeCount, true);
        // 官方 createGame 的 summary 固定带 baseLv（值未变也下发）
        c.forcePath("summary.SANDBOX_V3.sandbox_2.baseLv");
    }

    // ---------- chooseBand ----------

    static void chooseBand(Ctx c) {
        JSONObject cur = c.current();
        JSONObject s2 = c.s2();
        if (cur == null) {
            // 没有进行中的局：安全空 delta（不抛异常）
            return;
        }
        String bandId = c.str("bandId", "band_farmer");
        JSONObject bandMap = ensure(s2, "band");
        JSONObject bandNode = bandMap.getJSONObject(bandId);
        if (bandNode == null) {
            bandNode = o();
            bandNode.put("level", 1);
            bandNode.put("cond", pair(0, 1));
            bandNode.put("badge", false);
            bandMap.put(bandId, bandNode);
        }
        int bandLevel = bandNode.getIntValue("level");
        if (bandLevel <= 0) {
            bandLevel = 1;
        }
        JSONObject cb = o();
        cb.put("id", bandId);
        cb.put("level", bandLevel);
        cur.put("band", cb);
        cur.put("state", 1);

        String nodeId = cur.getString("nodeId");
        String stageId = stageIdOf(c, nodeId);
        JSONObject stage = stageOf(c, nodeId);
        if (stage == null) {
            stage = o();
        }
        JSONObject sstage = c.D.getJSONObject("storyStageData");
        JSONObject story = (sstage != null && stageId != null) ? sstage.getJSONObject(stageId) : null;
        JSONObject cmap = ensure(cur, "map");
        if (story != null) {
            JSONArray sub = story.getJSONArray("subStageIdList");
            JSONArray init = story.getJSONArray("initialSubStageIndexList");
            cmap.put("subStage", sub == null ? a() : deepCopyValue(sub));
            cmap.put("initIndex", init == null ? a() : deepCopyValue(init));
            cmap.put("unlockIndex", init == null ? a() : deepCopyValue(init));
        }

        // 队伍上限/可招募数；守备干员（charId 形式）
        JSONObject troop = ensure(cur, "troop");
        troop.put("maxRecruit", stage.getIntValue("squadMax"));
        troop.put("canRecruit", stage.getIntValue("initialRecruitNum"));
        troop.put("defend", defendFromZone(c, nodeId));
        // 若官方已把防守干员直接写进 slots（本抓包未见），保持现有 slots/chars 不变

        // 效果：科技 rune/discount/initGainItem + 盟约（仅 band_farmer 实测）
        JSONArray techUnlock = ensurePath(s2, "tech").getJSONArray("unlock");
        JSONObject effect = buildEffect(c, techUnlock);
        fixRunes(c, effect, techUnlock);
        applyBandEffect(c, effect, bandId, bandLevel);
        cur.put("effect", effect);

        // 开局物品：initGainItem 在 chooseBand 时发放到 bag（实测 145-01 / S1 84/171/197）
        // 重复图纸转换：已有图纸再次获得 → 每张转 repeatRecipeConvertCount(15) 粗制赤金
        // （S1 197：initGain 里 tactical_2/tactical_6 已在开局 bag.recipe → +30 gold；旧 145-01 +15 同理）
        JSONObject initGain = effect.getJSONObject("initGainItem");
        JSONObject bag = ensure(cur, "bag");
        if (initGain != null && !initGain.isEmpty()) {
            int convertGold = 0;
            try {
                JSONObject gc = c.D.getJSONObject("gameConst");
                if (gc != null && gc.getIntValue("repeatRecipeConvertCount") > 0) {
                    convertGold = gc.getIntValue("repeatRecipeConvertCount");
                }
            } catch (Exception ignored) {
            }
            if (convertGold <= 0) {
                convertGold = 15;
            }
            JSONArray recipeArr = ensureArr(bag, "recipe");
            for (String itemId : initGain.keySet()) {
                int cnt = initGain.getIntValue(itemId);
                if ("RECIPE".equals(bagType(c, itemId)) && recipeArr.contains(itemId)) {
                    JSONObject coin = ensure(bag, "coin");
                    coin.put("sandbox_2_gold", coin.getIntValue("sandbox_2_gold") + convertGold * cnt);
                } else {
                    bagAdd(c, bag, itemId, cnt);
                }
            }
        }

        // 休整期商店（关卡有 REST 配置才生成；node_01/02 无配置 → 空店）
        JSONObject restShop = buildShop(c, true, false);
        cur.put("shop", restShop == null ? emptyShop() : restShop);

        // 教学关（sandbox_2_01 / isFormationSaved=false）：官方自动填入教学队伍，客户端跳过 initRecruit
        boolean formationSaved = stage.getBooleanValue("isFormationSaved");
        if (!formationSaved && "sandbox_2_node_01".equals(nodeId)) {
            JSONObject roster = JSONObject.parseObject(SandboxTutorialRoster.ROSTER_JSON);
            JSONObject rtroop = roster.getJSONObject("troop");
            if (rtroop != null) {
                cur.put("troop", deepCopy(rtroop));
                int n = rtroop.getJSONObject("chars") == null ? 0 : rtroop.getJSONObject("chars").size();
                addAch(c, "achieve_3_10", n, true);
            }
        }
        updateLevelQuests(c);
        // 官方 chooseBand 整份下发 effect / troop / shop（含未变字段；S3 7/30 与 S1 2/10 等）
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.effect");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.shop");
    }

    static void applyBandEffect(Ctx c, JSONObject effect, String bandId, int bandLevel) {
        if ("band_merchant".equals(bandId) && bandLevel >= 1) {
            // band_merchant Lv1「初始携带30赤金」（S3 30：effect.initGainItem.sandbox_2_gold=30 → chooseBand 发到 bag.coin）
            JSONObject initGain = effect.getJSONObject("initGainItem");
            if (initGain == null) {
                initGain = o();
                effect.put("initGainItem", initGain);
            }
            initGain.put("sandbox_2_gold", 30);
        }
        if ("band_farmer".equals(bandId) && bandLevel >= 1) {
            // 实测 band_farmer Lv1：采集木材时 10% 概率额外获得食物
            JSONObject trapDrop = o();
            JSONObject wood = o();
            JSONArray list = a();
            JSONObject one = o();
            one.put("rate", 10);
            JSONArray extra = a();
            extra.add("sandbox_2_crab");
            extra.add("sandbox_2_wheat");
            extra.add("sandbox_2_venison");
            extra.add("sandbox_2_beef");
            extra.add("sandbox_2_poultry");
            one.put("extra", extra);
            list.add(one);
            wood.put("sandbox_2_wood", list);
            trapDrop.put("trap_516_xb2wod", wood);
            effect.put("trapDrop", trapDrop);
        }
        if ("band_farmer".equals(bandId) && bandLevel >= 2) {
            // band_farmer Lv2（S1 84 起）：生产稻谷/干亚麻时 10% 概率产量+1 → effect.productAdd
            JSONObject productAdd = o();
            JSONArray wheat = a();
            JSONObject w1 = o();
            w1.put("rate", 2);
            w1.put("add", 1);
            wheat.add(w1);
            productAdd.put("sandbox_2_wheat", wheat);
            JSONArray flax = a();
            JSONObject f1 = o();
            f1.put("rate", 2);
            f1.put("add", 1);
            flax.add(f1);
            productAdd.put("sandbox_2_flax", flax);
            effect.put("productAdd", productAdd);
        }
        // 其它盟约（band_merchant 等）在抓包中未被选择：效果 UNKNOWN（空效果，不阻塞游玩）
    }

    /**
     * 盟约 cond 累计（level==0 时）：达到目标 → 解锁（level 0→1、cond=[0,1]、push UnlockBand、刷新 achieve_3_25）。
     * 用途：band_nomadic（野生动物击杀）、band_tailor（干亚麻产量）。
     */
    static void advanceBandCond(Ctx c, String bandId, int delta) {
        if (delta <= 0) {
            return;
        }
        JSONObject s2 = c.s2();
        JSONObject bands = ensure(s2, "band");
        JSONObject b = bands.getJSONObject(bandId);
        if (b == null) {
            b = o();
            b.put("level", 0);
            b.put("cond", pair(0, 100));
            b.put("badge", false);
            bands.put(bandId, b);
        }
        if (b.getIntValue("level") > 0) {
            return;
        }
        JSONArray cond = b.getJSONArray("cond");
        if (cond == null || cond.size() < 2) {
            return;
        }
        int target = cond.getIntValue(1);
        if (target <= 0) {
            target = 100;
        }
        int v = Math.min(cond.getIntValue(0) + delta, target);
        if (v >= target) {
            b.put("level", 1);
            b.put("cond", pair(0, 1));
            c.pushUnlockBand(bandId);
            syncBandAchievement(c);
        } else {
            cond.set(0, v);
        }
    }

    /** 科技“策略升级”提升盟约等级到 2（initial_2→band_farmer、initial_5→band_tailor；S1 81/168）。 */
    static void unlockBandByTech(Ctx c, String bandId) {
        JSONObject bands = ensure(c.s2(), "band");
        JSONObject b = bands.getJSONObject(bandId);
        if (b == null) {
            b = o();
            b.put("level", 0);
            b.put("cond", pair(0, 1));
            b.put("badge", false);
            bands.put(bandId, b);
        }
        if (b.getIntValue("level") < 2) {
            b.put("level", 2);
            b.put("cond", pair(0, 1));
            c.pushUnlockBand(bandId);
            syncBandAchievement(c);
        }
    }

    /** achieve_3_25 = 已解锁盟约数（band.level >= 1；S1 42→2、77→3、78→4）。 */
    static void syncBandAchievement(Ctx c) {
        JSONObject bands = c.s2().getJSONObject("band");
        int cnt = 0;
        if (bands != null) {
            for (String k : bands.keySet()) {
                JSONObject x = bands.getJSONObject(k);
                if (x != null && x.getIntValue("level") >= 1) {
                    cnt++;
                }
            }
        }
        setAch(c, "achieve_3_25", cnt, true);
    }

    // ---------- initRecruit ----------

    static void initRecruit(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            return;
        }
        JSONObject troop = ensure(cur, "troop");
        JSONArray own = c.arr("ownChars");
        JSONObject assist = c.obj("assistFriend");
        JSONObject chars = o();
        JSONArray slots = a();
        JSONArray currentRecruit = a();
        String mainDef = mainDefendCharId(c);
        int newId = 1;
        if (own != null) {
            for (int i = 0; i < own.size(); i++) {
                JSONObject oc = own.getJSONObject(i);
                if (oc == null) {
                    continue;
                }
                int srcId = oc.getIntValue("charInstId");
                JSONObject src = accountChar(c, srcId);
                String equip = oc.getString("currentEquip");
                int skillIndex = oc.getIntValue("skillIndex");
                int charType = 0;
                if (src != null && mainDef != null && mainDef.equals(src.getString("charId"))) {
                    charType = 6;
                }
                JSONObject entry = buildTroopChar(c, src, newId, equip, charType, false);
                chars.put(String.valueOf(newId), entry);
                JSONObject slot = o();
                slot.put("charInstId", newId);
                slot.put("skillIndex", skillIndex);
                slot.put("currentEquip", equip);
                slots.add(slot);
                currentRecruit.add(newId);
                newId++;
            }
        }
        // 助战干员（assistFriend.assistChar）→ 追加为最后一个 charType=4
        JSONObject assistChar = assist == null ? null : assist.getJSONObject("assistChar");
        if (assistChar != null) {
            int assistId = newId;
            JSONObject entry = o();
            entry.put("charType", 4);
            entry.put("instId", assistId);
            entry.put("charId", assistChar.getString("charId"));
            entry.put("favorPoint", assistChar.getIntValue("favorPoint"));
            entry.put("potentialRank", assistChar.getIntValue("potentialRank"));
            entry.put("mainSkillLvl", assistChar.getIntValue("mainSkillLvl"));
            String skinId = assistChar.getString("skinId");
            entry.put("skin", skinId == null ? assistChar.getString("charId") + "#1" : skinId);
            entry.put("level", assistChar.getIntValue("level"));
            entry.put("exp", 0);
            entry.put("evolvePhase", assistChar.getIntValue("evolvePhase"));
            entry.put("defaultSkillIndex", -1);
            entry.put("gainTime", -1);
            JSONArray askills = assistChar.getJSONArray("skills");
            JSONArray skills = a();
            if (askills != null) {
                for (int i = 0; i < askills.size(); i++) {
                    JSONObject sk = askills.getJSONObject(i);
                    if (sk == null) {
                        continue;
                    }
                    JSONObject s2 = o();
                    s2.put("skillId", sk.getString("skillId"));
                    s2.put("specializeLevel", sk.getIntValue("specializeLevel"));
                    skills.add(s2);
                }
            }
            entry.put("skills", skills);
            entry.put("currentEquip", assistChar.getString("currentEquip"));
            JSONObject aequip = assistChar.getJSONObject("equip");
            entry.put("equip", aequip == null ? o() : deepCopyValue(aequip));
            entry.put("master", o());
            entry.put("voiceLan", "CN_MANDARIN");
            chars.put(String.valueOf(assistId), entry);
            JSONObject slot = o();
            slot.put("charInstId", assistId);
            slot.put("skillIndex", assistChar.getIntValue("skillIndex"));
            slot.put("currentEquip", assistChar.getString("currentEquip"));
            slots.add(slot);
            currentRecruit.add(assistId);
            newId++;
        }
        troop.put("chars", chars);
        troop.put("slots", slots);
        troop.put("currentRecruit", currentRecruit);
        addAch(c, "achieve_3_10", slots.size(), true);
    }

    // ---------- battleStart ----------

    static void battleStart(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            return;
        }
        cur.put("state", 2);
        JSONObject troop = ensure(cur, "troop");
        troop.put("canRecruit", 0);
        troop.put("refreshPrice", 0);
        troop.put("currentRecruit", a());
        // 商店切到战斗商店（或空）
        String nodeId = cur.getString("nodeId");
        String stageId = stageIdOf(c, nodeId);
        cur.put("shop", emptyShop());
        String battleShopId = battleShopId(c, stageId);
        String battleId = java.util.UUID.randomUUID().toString();
        c.extras.put("battleId", battleId);
        c.extras.put("battleShopId", battleShopId == null ? "" : battleShopId);
        // 官方 battleStart 整份下发 troop（含 chars/food/...）与 shop（含 recruit/sellPrice/...）
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.shop");
    }

    // ---------- battleFinish ----------

    static void battleFinish(Ctx c) {
        JSONObject cur = c.current();
        JSONObject s2 = c.s2();
        if (cur == null) {
            return;
        }
        JSONObject sv = c.obj("sandboxV3Data");
        if (sv == null) {
            sv = o();
        }
        JSONObject saveData = sv.getJSONObject("saveData");
        if (saveData == null) {
            saveData = o();
        }
        JSONArray npcOutput = sv.getJSONArray("npcOutput");
        JSONObject statis = sv.getJSONObject("statis");
        if (statis == null) {
            statis = o();
        }
        String nodeId = cur.getString("nodeId");
        JSONObject stage = stageOf(c, nodeId);
        if (stage == null) {
            stage = o();
        }
        int maxDay = stage.getIntValue("maxDay");
        if (maxDay <= 0) {
            maxDay = 1;
        }
        JSONObject game = ensure(cur, "game");
        // 完成天数以 saveData.day 为准（实测 150-01/033-01 为 2；025-01/051-01 为 1）
        int saveDay = saveData.getIntValue("day");
        int day = saveDay > 0 ? saveDay : game.getIntValue("day");
        if (day <= 0) {
            day = 1;
        }
        game.put("day", day);
        int oldPower = game.getIntValue("power");
        int oldPros = game.getIntValue("pros");
        int oldAesth = game.getIntValue("aesth");
        int newPower = saveData.getIntValue("powerValue");
        int newPros = saveData.getIntValue("prosperity");
        int newAesth = saveData.getIntValue("aesthetics");
        // 成功判定（8/8 实测）：power >= stageData[stageId].targetPowerValue
        int targetPower = stage.getIntValue("targetPowerValue");
        boolean success = newPower >= targetPower;
        int giveUp = sv.getIntValue("giveUp");
        game.put("power", newPower);
        game.put("pros", newPros);
        game.put("aesth", newAesth);
        game.put("success", success);
        // 状态：未成功且未到最后一天且未放弃 → 3（可 nextDay）；否则 6（可 settle）
        boolean continueDay = !success && day < maxDay && giveUp == 0;
        cur.put("state", continueDay ? 3 : 6);

        // current.save：官方把 saveData 回写，但 itemSave / relicItemOrder 置 null（实测）
        JSONObject save = deepCopy(saveData);
        save.remove("itemSave");
        save.remove("relicItemOrder");
        cur.put("save", save);

        // dailyReport：仅当未结束（state=3）时生成。
        // 2026-12-17 抓包：pros/aesth 为本日累计值（= save 值，不是增量）；aesthCoin 按天系数换算
        // （paramData[statParams].aesthParams[day]：day1=1.0、day2=1.2 → 6*1.2=7.2→7，S1 69），
        // 并作为 dimensioncoin（gameConst.aestheticsRewardItem）入账 bag.coin。
        int aesthCoin = 0;
        if (continueDay) {
            double mult = 1.0;
            try {
                String sp = stage.getString("statParams");
                JSONObject pd = c.D.getJSONObject("paramData");
                JSONObject pdd = pd == null ? null : pd.getJSONObject(sp == null ? "statparams_normal" : sp);
                JSONObject ap = pdd == null ? null : pdd.getJSONObject("aesthParams");
                if (ap != null && ap.containsKey(String.valueOf(day))) {
                    mult = ap.getDoubleValue(String.valueOf(day));
                }
            } catch (Exception ignored) {
            }
            aesthCoin = (int) Math.floor(newAesth * mult);
            JSONObject dr = o();
            dr.put("gainPower", newPower - oldPower);
            dr.put("pros", newPros);
            dr.put("aesth", newAesth);
            dr.put("aesthCoin", aesthCoin);
            dr.put("weather", game.getString("weather"));
            cur.put("dailyReport", dr);
        } else {
            cur.put("dailyReport", null);
        }

        // 背包：官方终态 == saveData.itemSave（S3 40/46/60 实证；prev+gain−cost 会因拾取/消耗顺序漂移）
        // → 有 itemSave 时用 rebuildBag 重建 coin/material/trap（relic/recipe 合并保留）；否则退回 applyBagNet。
        JSONObject bag = ensure(cur, "bag");
        int[] bagNet;
        JSONArray itemSave = saveData.getJSONArray("itemSave");
        if (itemSave != null && !itemSave.isEmpty()) {
            java.util.Set<String> priorRecipes = new java.util.HashSet<>();
            java.util.Set<String> priorRelics = new java.util.HashSet<>();
            JSONArray pr = bag.getJSONArray("recipe");
            if (pr != null) {
                for (int i = 0; i < pr.size(); i++) {
                    priorRecipes.add(pr.getString(i));
                }
            }
            JSONArray pl = bag.getJSONArray("relic");
            if (pl != null) {
                for (int i = 0; i < pl.size(); i++) {
                    priorRelics.add(pl.getString(i));
                }
            }
            rebuildBag(c, bag, itemSave);
            int nRec = 0;
            int nRel = 0;
            JSONArray nr = bag.getJSONArray("recipe");
            if (nr != null) {
                for (int i = 0; i < nr.size(); i++) {
                    if (!priorRecipes.contains(nr.getString(i))) {
                        nRec++;
                    }
                }
            }
            JSONArray nl = bag.getJSONArray("relic");
            if (nl != null) {
                for (int i = 0; i < nl.size(); i++) {
                    if (!priorRelics.contains(nl.getString(i))) {
                        nRel++;
                    }
                }
            }
            bagNet = new int[]{nRec, nRel};
        } else {
            bagNet = applyBagNet(c, bag, statis.getJSONObject("gainItem"), statis.getJSONObject("costItem"));
        }
        int newRecipes = bagNet[0];
        int newRelics = bagNet[1];
        // 官方 battleFinish 整份下发：bag（coin/material/relic/recipe/trap 全量）、game、save，map 固定带 unlockIndex
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.bag");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.game");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.save");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.map.unlockIndex");
        if (aesthCoin > 0) {
            String rewardItem = "sandbox_2_dimensioncoin";
            try {
                JSONObject gc = c.D.getJSONObject("gameConst");
                if (gc != null && gc.getString("aestheticsRewardItem") != null) {
                    rewardItem = gc.getString("aestheticsRewardItem");
                }
            } catch (Exception ignored) {
            }
            JSONObject coin = ensure(bag, "coin");
            coin.put(rewardItem, coin.getIntValue(rewardItem) + aesthCoin);
        }

        // 解锁子关卡：unlockIndex ∪ roomSave[].index（按 roomSave 顺序追加）
        JSONObject cmap = ensure(cur, "map");
        JSONArray unlock = ensureArr(cmap, "unlockIndex");
        JSONArray roomSave = saveData.getJSONArray("roomSave");
        if (roomSave != null) {
            for (int i = 0; i < roomSave.size(); i++) {
                JSONObject rs = roomSave.getJSONObject(i);
                if (rs == null) {
                    continue;
                }
                int subIdx = rs.getIntValue("index");
                if (!unlock.contains(subIdx)) {
                    unlock.add(subIdx);
                }
            }
        }

        // NPC 对话处理（S1 5/34/60/87/94/103/192/200 逐条拟合）：由 sandboxV3Data.npcOutput 驱动。
        // isFinished=1 → 从该 NPC 的 dialog 列表移除本次 dialogue；列表清空 → 删除该 NPC（节点条目空则删节点键）。
        // 192 npc_main3_1 isFinished=0 → 保留；giveUp/success 本身不直接决定（旧启发式已废弃）。
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        // 先记录当前节点原 NPC 的 instId（即使本次对话后移除，game.npcInstId 仍为原值：
        // 官方 S1 5→9、34→10、87/103→13、200→16）
        int origNpcInst = -1;
        {
            JSONArray curNpcs0 = npcNormal.getJSONArray(nodeId);
            if (curNpcs0 != null && !curNpcs0.isEmpty() && curNpcs0.getJSONObject(0) != null) {
                origNpcInst = curNpcs0.getJSONObject(0).getIntValue("instId");
            }
        }
        if (npcOutput != null) {
            for (int oi = 0; oi < npcOutput.size(); oi++) {
                JSONObject no = npcOutput.getJSONObject(oi);
                if (no == null || no.getIntValue("isFinished") != 1) {
                    continue;
                }
                String npcId = no.getString("npcId");
                int dialogue = no.getIntValue("dialogue");
                if (npcId == null) {
                    continue;
                }
                for (String nk : new java.util.ArrayList<>(npcNormal.keySet())) {
                    JSONArray arr = npcNormal.getJSONArray(nk);
                    if (arr == null) {
                        continue;
                    }
                    for (int k = arr.size() - 1; k >= 0; k--) {
                        JSONObject ne = arr.getJSONObject(k);
                        if (ne == null || !npcId.equals(ne.getString("id"))) {
                            continue;
                        }
                        JSONArray dlg = ne.getJSONArray("dialog");
                        if (dlg == null) {
                            continue;
                        }
                        for (int di = dlg.size() - 1; di >= 0; di--) {
                            if (dlg.getIntValue(di) == dialogue) {
                                dlg.remove(di);
                            }
                        }
                        if (dlg.isEmpty()) {
                            arr.remove(k);
                        }
                    }
                    // 数组清空 → 删除 node key（官方 npc.normal 变 {}，deleted.npc.normal=[nodeId]；
                    // verify2 验证：S1 5/34/103/200）
                    if (arr.isEmpty()) {
                        npcNormal.remove(nk);
                    }
                }
            }
        }
        // game.npcInstId：当前节点有 NPC → 取其原 instId；已被移除则保留本局 createGame 时的值
        // （官方 S1 5→9、34→10、87/103→13、200→16；重打节点 42→10、69/77→11、209→16 为 createGame 保留值）
        if (origNpcInst >= 0) {
            game.put("npcInstId", origNpcInst);
        }

        // 战斗结算相关成就（先记战斗前的 3_26 进度，用于 medal_05 强制下发判定）
        int preBattleTasks = achProgress(c, "achieve_3_26");
        int elite = 0;
        int boss = 0;
        JSONObject byLevel = saveData.getJSONObject("enemyDeathCountByLevel");
        if (byLevel != null) {
            elite = byLevel.getIntValue("1");
            boss = byLevel.getIntValue("2");
        }
        int questsDone = 0;
        JSONObject q = statis.getJSONObject("quest");
        if (q != null) {
            JSONArray qc = q.getJSONArray("questComplete");
            questsDone = qc == null ? 0 : qc.size();
        }
        if (newRecipes > 0) {
            addAch(c, "achieve_3_12", newRecipes, true);
        }
        // 辅助道具（遗物）新增 → achieve_3_11（"累计获得20个辅助道具"；S1 110 relic_6 → [2,20]）
        if (newRelics > 0) {
            addAch(c, "achieve_3_11", newRelics, true);
        }
        if (questsDone > 0) {
            addAch(c, "achieve_3_26", questsDone, true);
        }
        if (elite > 0) {
            addAch(c, "achieve_3_8", elite, true);
        }
        if (boss > 0) {
            addAch(c, "achieve_3_9", boss, true);
        }
        // 盟约解锁进度（bandDataMap.levelList[0].unlockCondDesc）：
        //  - band_nomadic：累计击倒 100 只野生动物（statis.enemyKillByTag.wildanimal，S1 22:+1/60:+11/69:+57/77:满）
        //  - band_tailor：累计生产 100 个干亚麻（statis.gainItem.sandbox_2_flax，S1 34:+27/42:+111 解锁）
        JSONObject tag = statis.getJSONObject("enemyKillByTag");
        int wild = tag == null ? 0 : tag.getIntValue("wildanimal");
        JSONObject gainItemAll = statis.getJSONObject("gainItem");
        int flaxGain = gainItemAll == null ? 0 : gainItemAll.getIntValue("sandbox_2_flax");
        advanceBandCond(c, "band_nomadic", wild);
        advanceBandCond(c, "band_tailor", flaxGain);

        // 战斗图鉴 dexNav.enemy.enemies：官方只记新出现的敌人。
        // 请求里可恢复的敌人 id：saveData.animalSaves[].animalId、importantEnemySave[].id、statis.bossKill；
        // 普通杂兵/部分动物 id 需要关卡敌人生成表（仓库内无）→ 该部分为已知近似（S1 22/34/69/77/94/103 等缺）。
        java.util.LinkedHashSet<String> seenEnemy = new java.util.LinkedHashSet<>();
        JSONArray animalSaves = saveData.getJSONArray("animalSaves");
        if (animalSaves != null) {
            for (int ai = 0; ai < animalSaves.size(); ai++) {
                JSONObject a = animalSaves.getJSONObject(ai);
                if (a != null && a.getString("animalId") != null) {
                    seenEnemy.add(a.getString("animalId"));
                }
            }
        }
        JSONArray importantEnemy = saveData.getJSONArray("importantEnemySave");
        if (importantEnemy != null) {
            for (int ei = 0; ei < importantEnemy.size(); ei++) {
                JSONObject e = importantEnemy.getJSONObject(ei);
                if (e != null && e.getString("id") != null) {
                    seenEnemy.add(e.getString("id"));
                }
            }
        }
        JSONObject bossKill = statis.getJSONObject("bossKill");
        if (bossKill != null) {
            for (String ek : bossKill.keySet()) {
                if (bossKill.getIntValue(ek) > 0) {
                    seenEnemy.add(ek);
                }
            }
        }
        if (!seenEnemy.isEmpty()) {
            JSONObject enemyNode = ensure(ensure(c.userData, "dexNav"), "enemy");
            JSONObject enemies = ensure(enemyNode, "enemies");
            for (String eid : seenEnemy) {
                if (eid != null && !eid.isEmpty() && !enemies.containsKey(eid)) {
                    enemies.put(eid, 1);
                }
            }
        }

        // 奖章：medal_sandbox_2_05（累计完成关卡内任务数 = achieve_3_26 进度，goal=20）由 MedalHelper 评估。
        // 官方规律（S1 5/13/22/34/42/60/69/77 逐条拟合）：battleFinish 在“战斗前该奖章尚未达标（pre<20）”时
        // 即使值未变也下发（如 5：13→13、69：19→19）；一旦已达 20（S1 87 起 / S2 33）就不再下发。
        if (preBattleTasks >= 0 && preBattleTasks < 20) {
            c.forceMedal("medal_sandbox_2_05");
        }
    }

    /** 本局新获得配方数：itemSave 中 RECIPE 且不在开局 bag 配方内（按初始物资集合近似：当前 bag 已并入，无法区分；用 lastInitialRecipes 不可得，故改在 rebuildBag 前统计并暂存） */
    static int countNewRecipes(Ctx c, JSONObject bag, JSONObject saveData) {
        // 注：rebuildBag 在调用前已执行，故这里只能看 current.bag.recipe 的“本局新增”标记。
        // 为保持简单可靠，改用当前 bag.recipe 与 stage 初始配方的差集（与官方 detail.recipe 同口径）。
        JSONObject cur = c.current();
        if (cur == null) {
            return 0;
        }
        String nodeId = cur.getString("nodeId");
        JSONObject stage = stageOf(c, nodeId);
        java.util.Set<String> initSet = new java.util.HashSet<>();
        if (stage != null) {
            JSONArray init = stage.getJSONArray("initialItemData");
            if (init != null) {
                for (int i = 0; i < init.size(); i++) {
                    JSONObject it = init.getJSONObject(i);
                    if (it != null && "RECIPE".equals(bagType(c, it.getString("itemId")))) {
                        initSet.add(it.getString("itemId"));
                    }
                }
            }
        }
        // 本局结束前 bag.recipe 与开局集合的差集，再减上次已计入的（技能：以 pending 3_12 增量只能加一次）
        // 用 saveData.itemSave 中 RECIPE 且不在 initSet 且不在“上次结算前 bag”的集合 → 简化：itemSave 中 RECIPE ∉ initSet 的项
        // 但 051-01 中 tactical_6 属于上一次运行（已存在当前 recipe 但不在 initSet）——本次 itemSave 也含它，官方确实计入了（+2）。
        // 因此：itemSave 中 RECIPE ∉ initSet 的项数 = 官方 battleFinish 的 3_12 增量。
        JSONArray itemSave = saveData.getJSONArray("itemSave");
        int cnt = 0;
        if (itemSave != null) {
            for (int i = 0; i < itemSave.size(); i++) {
                JSONObject it = itemSave.getJSONObject(i);
                if (it == null) {
                    continue;
                }
                String iid = it.getString("itemId");
                if ("RECIPE".equals(bagType(c, iid)) && !initSet.contains(iid)) {
                    cnt++;
                }
            }
        }
        return cnt;
    }

    /** bag.trap 归类（2026-12-17 抓包：ANIMAL 也进 trap —— sandbox_2_animal_* 官方写 bag.trap，不写 bag.material）。 */
    static boolean isTrapBagType(String type) {
        return "BUILDING".equals(type) || "TACTICAL".equals(type) || "BASETACTICAL".equals(type)
                || "BASEBUILDING".equals(type) || "ANIMAL".equals(type) || "BASEANIMAL".equals(type);
    }

    /** 应用战斗净收益：bag = prev + gainItem − costItem（6/6 实测）；返回本次新增配方数（用于 3_12）。 */
    static int[] applyBagNet(Ctx c, JSONObject bag, JSONObject gain, JSONObject cost) {
        JSONArray recipe = ensureArr(bag, "recipe");
        JSONArray relic = ensureArr(bag, "relic");
        JSONObject coin = ensure(bag, "coin");
        JSONObject material = ensure(bag, "material");
        JSONObject trap = ensure(bag, "trap");
        int newRecipes = 0;
        int newRelics = 0;
        java.util.List<String> addRecipes = new java.util.ArrayList<>();
        if (gain != null) {
            for (String itemId : gain.keySet()) {
                int cnt = gain.getIntValue(itemId);
                String type = bagType(c, itemId);
                if ("RECIPE".equals(type)) {
                    if (!recipe.contains(itemId) && !addRecipes.contains(itemId)) {
                        addRecipes.add(itemId);
                    }
                } else if ("RELIC".equals(type)) {
                    if (!relic.contains(itemId)) {
                        relic.add(itemId);
                        newRelics++;
                    }
                } else if ("COIN".equals(type)) {
                    coin.put(itemId, coin.getIntValue(itemId) + cnt);
                } else if (isTrapBagType(type)) {
                    trap.put(itemId, trap.getIntValue(itemId) + cnt);
                } else {
                    material.put(itemId, material.getIntValue(itemId) + cnt);
                }
            }
        }
        if (cost != null) {
            for (String itemId : cost.keySet()) {
                int cnt = cost.getIntValue(itemId);
                String type = bagType(c, itemId);
                if ("RECIPE".equals(type) || "RELIC".equals(type)) {
                    continue;
                }
                JSONObject target;
                if ("COIN".equals(type)) {
                    target = coin;
                } else if (isTrapBagType(type)) {
                    target = trap;
                } else {
                    target = material;
                }
                int left = target.getIntValue(itemId) - cnt;
                if (left < 0) {
                    left = 0;
                }
                target.put(itemId, left);
            }
        }
        // 新图纸追加：按 itemId 字典序（官方 S1 94：aesthetics_3 在 producer_1 前；请求 gainItem 顺序因
        // 上游反序列化可能丢失，按 id 排序与官方观测一致）
        java.util.Collections.sort(addRecipes);
        for (String rid : addRecipes) {
            if (!recipe.contains(rid)) {
                recipe.add(rid);
                newRecipes++;
            }
        }
        return new int[]{newRecipes, newRelics};
    }

    /**
     * 由 itemSave 重建背包：coin/material/trap = 先保留战前已有 key（缺省值/0 键保留，官方 S3 40/46/60 实证：
     * 战前 0 值 key 在战后仍在），再用 itemSave 覆盖/新增；relic/recipe = 战前 ∪ itemSave（顺序：先战前再新增）。
     */
    static void rebuildBag(Ctx c, JSONObject bag, JSONArray itemSave) {
        JSONObject priorCoin = bag.getJSONObject("coin");
        JSONObject priorMat = bag.getJSONObject("material");
        JSONObject priorTrap = bag.getJSONObject("trap");
        JSONObject coin = priorCoin == null ? o() : (JSONObject) deepCopyValue(priorCoin);
        JSONObject material = priorMat == null ? o() : (JSONObject) deepCopyValue(priorMat);
        JSONObject trap = priorTrap == null ? o() : (JSONObject) deepCopyValue(priorTrap);
        JSONArray priorRelic = bag.getJSONArray("relic");
        JSONArray priorRecipe = bag.getJSONArray("recipe");
        JSONArray relic = a();
        JSONArray recipe = a();
        if (priorRelic != null) {
            for (int i = 0; i < priorRelic.size(); i++) {
                if (!relic.contains(priorRelic.getString(i))) {
                    relic.add(priorRelic.getString(i));
                }
            }
        }
        if (priorRecipe != null) {
            for (int i = 0; i < priorRecipe.size(); i++) {
                if (!recipe.contains(priorRecipe.getString(i))) {
                    recipe.add(priorRecipe.getString(i));
                }
            }
        }
        if (itemSave != null) {
            for (int i = 0; i < itemSave.size(); i++) {
                JSONObject it = itemSave.getJSONObject(i);
                if (it == null) {
                    continue;
                }
                String iid = it.getString("itemId");
                int cnt = it.getIntValue("cnt");
                String type = bagType(c, iid);
                if ("RECIPE".equals(type)) {
                    if (!recipe.contains(iid)) {
                        recipe.add(iid);
                    }
                } else if ("COIN".equals(type)) {
                    coin.put(iid, cnt);
                } else if ("RELIC".equals(type)) {
                    if (!relic.contains(iid)) {
                        relic.add(iid);
                    }
                } else if (isTrapBagType(type)) {
                    trap.put(iid, cnt);
                } else {
                    material.put(iid, cnt);
                }
            }
        }
        bag.put("coin", coin);
        bag.put("material", material);
        bag.put("relic", relic);
        bag.put("recipe", recipe);
        bag.put("trap", trap);
    }

    // ---------- settleGame ----------

    static void settleGame(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject cur = c.current();
        if (cur == null) {
            // 无进行中局：安全空 delta
            return;
        }
        String nodeId = cur.getString("nodeId");
        JSONObject stage = stageOf(c, nodeId);
        if (stage == null) {
            stage = o();
        }
        JSONObject game = cur.getJSONObject("game");
        if (game == null) {
            game = o();
        }
        JSONObject save = cur.getJSONObject("save");
        if (save == null) {
            save = o();
        }
        JSONObject taskSave = save.getJSONObject("taskSave");
        JSONArray finished = taskSave == null ? null : taskSave.getJSONArray("finished");
        // ---------------- 成绩 ----------------
        int power = game.getIntValue("power");
        int gameDayEarly = game.getIntValue("day");
        if (gameDayEarly <= 0) {
            gameDayEarly = 1;
        }
        int powerTargetStage = stage.getIntValue("targetPowerValue");
        if (powerTargetStage <= 0) {
            JSONArray dayTargets0 = stage.getJSONArray("dayTargetValues");
            if (dayTargets0 != null && dayTargets0.size() > 0) {
                powerTargetStage = dayTargets0.getIntValue(Math.min(gameDayEarly - 1, dayTargets0.size() - 1));
            }
        }
        // 官方 119/134：power 15/30 → 750；公式 50*min(power, target)（旧 500*(power/10) 仅整 10 倍巧合）
        int powerScore = 50 * Math.min(power, powerTargetStage);
        Map<String, Integer> questScoreMap = new LinkedHashMap<>();
        Map<String, Integer> questCountMap = new LinkedHashMap<>();
        JSONObject taskData = c.D.getJSONObject("taskData");
        if (finished != null && taskData != null) {
            for (int i = 0; i < finished.size(); i++) {
                String tid = finished.getString(i);
                JSONObject td = taskData.getJSONObject(tid);
                if (td == null) {
                    continue;
                }
                String diff = td.getString("difficulty");
                if (diff == null) {
                    diff = "EASY";
                }
                int sc;
                if ("EASY".equals(diff)) {
                    sc = 100;
                } else if ("NORMAL".equals(diff)) {
                    sc = 200;
                } else if ("HARD".equals(diff)) {
                    sc = 300;
                } else {
                    sc = 100;
                }
                questCountMap.put(diff, questCountMap.getOrDefault(diff, 0) + 1);
                questScoreMap.put(diff, questScoreMap.getOrDefault(diff, 0) + sc);
            }
        }
        int questScore = 0;
        for (int v : questScoreMap.values()) {
            questScore += v;
        }
        int nNormal = 0, nElite = 0, nBoss = 0;
        JSONObject byLevel = save.getJSONObject("enemyDeathCountByLevel");
        if (byLevel != null) {
            nNormal = byLevel.getIntValue("0");
            nElite = byLevel.getIntValue("1");
            nBoss = byLevel.getIntValue("2");
        }
        // 敌方计分（2026-12-17 抓包 + 旧样本联合拟合）：
        // NORMAL 20/只，上限 30 只（day<=2）或 55 只（day>=3）→ S1 78(day3,188) 1100；旧 033/055(day2,48/61) 600；
        // ELITE 50/只，上限 4 只（200）；BOSS 200/只。
        int normalCap = 30 + 25 * Math.max(0, gameDayEarly - 2);
        int normalScore = Math.min(nNormal, normalCap) * 20;
        int eliteScore = Math.min(nElite, 4) * 50;
        int bossScore = nBoss * 200;
        int enemyScore = normalScore + eliteScore + bossScore;
        JSONObject modeDatas = c.D.getJSONObject("modeDatas");
        double factor = 1.0;
        String modeId = ensure(s2, "game").getString("modeId");
        if (modeDatas != null && modeId != null && modeDatas.getJSONObject(modeId) != null) {
            factor = modeDatas.getJSONObject(modeId).getDoubleValue("difficultyFactor");
            if (factor <= 0) {
                factor = 1.0;
            }
        }
        int totalScore = (int) Math.round((powerScore + questScore + enemyScore) * factor);
        boolean success = game.getBooleanValue("success");
        JSONObject score = o();
        score.put("power", power);
        score.put("powerScore", powerScore);
        JSONObject questNode = o();
        for (String diff : questCountMap.keySet()) {
            JSONObject d = o();
            d.put("count", questCountMap.get(diff));
            d.put("score", questScoreMap.get(diff));
            questNode.put(diff, d);
        }
        score.put("quest", questNode);
        JSONObject enemyNode = o();
        if (nNormal > 0) {
            JSONObject d = o();
            d.put("count", nNormal);
            d.put("score", normalScore);
            enemyNode.put("NORMAL", d);
        }
        if (nElite > 0) {
            JSONObject d = o();
            d.put("count", nElite);
            d.put("score", eliteScore);
            enemyNode.put("ELITE", d);
        }
        if (nBoss > 0) {
            JSONObject d = o();
            d.put("count", nBoss);
            d.put("score", bossScore);
            enemyNode.put("BOSS", d);
        }
        score.put("enemy", enemyNode);
        score.put("difficultyId", game.getString("difficultyId") == null ? "" : game.getString("difficultyId"));
        score.put("scoreFactor", factor == Math.floor(factor) ? (Object) Integer.valueOf((int) factor) : (Object) Double.valueOf(factor));
        score.put("totalScore", totalScore);

        // 奖励（2026-12-17 抓包拟合）：
        // - reward.first = stageDropData[stageId].rewardFirstItems（首通：success 且当前节点 state != 2；
        //   node_06..10 → currency1500+basegold6000，node_11/12 → currency2000+basegold8000；S2 重打 node_11 已通关 → []）
        // - reward.score = rewardNormalItems 比例 × totalScore 向下取整（跳过 0 值；失败/0 分 → []）
        String sampleStageId = stageIdOf(c, nodeId);
        JSONObject stageDrop = c.D.getJSONObject("stageDropData");
        JSONObject sd = stageDrop == null || sampleStageId == null ? null : stageDrop.getJSONObject(sampleStageId);
        JSONObject mapForFirst = s2.getJSONObject("map");
        JSONObject mnForFirst = mapForFirst == null ? null : mapForFirst.getJSONObject("node");
        JSONObject nodeBefore = mnForFirst == null ? null : mnForFirst.getJSONObject(nodeId);
        boolean firstTime = nodeBefore == null || nodeBefore.getIntValue("state") != 2;
        int firstBasegold = 0;
        int firstCurrency = 0;
        JSONArray first = a();
        if (success && firstTime && sd != null) {
            JSONObject rf = sd.getJSONObject("rewardFirstItems");
            if (rf != null) {
                for (String iid : rf.keySet()) {
                    int cnt = rf.getIntValue(iid);
                    JSONObject one = o();
                    one.put("id", iid);
                    one.put("count", cnt);
                    first.add(one);
                    if ("sandbox_2_basegold".equals(iid)) {
                        firstBasegold += cnt;
                    }
                    if ("sandbox_2_currency".equals(iid)) {
                        firstCurrency += cnt;
                    }
                }
            }
        }
        JSONArray scoreRewards = a();
        int scoreBasegold = 0;
        int techPoint = 0;
        int scoreCurrency = 0;
        if (sd != null && totalScore > 0) {
            JSONObject rn = sd.getJSONObject("rewardNormalItems");
            if (rn != null) {
                for (String iid : rn.keySet()) {
                    double ratio = rn.getDoubleValue(iid);
                    int cnt = (int) Math.floor(ratio * totalScore + 1e-9);
                    if (cnt <= 0) {
                        continue;
                    }
                    JSONObject one = o();
                    one.put("id", iid);
                    one.put("count", cnt);
                    scoreRewards.add(one);
                    if ("sandbox_2_basegold".equals(iid)) {
                        scoreBasegold += cnt;
                    }
                    if ("sandbox_2_techPoint".equals(iid)) {
                        techPoint += cnt;
                    }
                    if ("sandbox_2_currency".equals(iid)) {
                        scoreCurrency += cnt;
                    }
                }
            }
        }
        JSONObject reward = o();
        reward.put("first", first);
        reward.put("score", scoreRewards);
        reward.put("extra", a());
        reward.put("shopCoinMax", false);

        // detail
        JSONObject detail = o();
        detail.put("nodeId", nodeId);
        detail.put("bandId", cur.getJSONObject("band") == null ? "" : cur.getJSONObject("band").getString("id"));
        long settleTs = now();
        detail.put("settleTs", settleTs);
        int openTs = game.getIntValue("openTs");
        detail.put("duration", (int) Math.max(0, settleTs - openTs));
        int gameDay = game.getIntValue("day");
        if (gameDay <= 0) {
            gameDay = 1;
        }
        detail.put("gameDay", gameDay);
        JSONArray weatherList = a();
        String weather = game.getString("weather");
        for (int i = 0; i < gameDay; i++) {
            weatherList.add(weather == null ? "weather_normal" : weather);
        }
        detail.put("weatherList", weatherList);
        // allSubStage：非空子关卡是否全部解锁
        JSONObject story = c.D.getJSONObject("storyStageData") == null ? null
                : c.D.getJSONObject("storyStageData").getJSONObject(stageIdOf(c, nodeId));
        JSONObject cmap = cur.getJSONObject("map");
        JSONArray subStage = cmap == null ? null : cmap.getJSONArray("subStage");
        JSONArray unlockIdx = cmap == null ? null : cmap.getJSONArray("unlockIndex");
        boolean allSub = true;
        if (subStage != null) {
            for (int i = 0; i < subStage.size(); i++) {
                String ss = subStage.getString(i);
                if (ss != null && !ss.isEmpty()) {
                    if (unlockIdx == null || !unlockIdx.contains(i)) {
                        allSub = false;
                        break;
                    }
                }
            }
        }
        detail.put("allSubStage", allSub);
        JSONObject ctroop = cur.getJSONObject("troop");
        detail.put("slots", ctroop == null || ctroop.getJSONArray("slots") == null ? a() : deepCopyValue(ctroop.getJSONArray("slots")));
        detail.put("chars", ctroop == null || ctroop.getJSONObject("chars") == null ? o() : deepCopyValue(ctroop.getJSONObject("chars")));
        detail.put("power", power);
        // 实测 powerTarget = stageData.targetPowerValue（node_05：gameDay=1 时仍为 30）
        int powerTarget = stage.getIntValue("targetPowerValue");
        if (powerTarget <= 0) {
            JSONArray dayTargets = stage.getJSONArray("dayTargetValues");
            if (dayTargets != null && dayTargets.size() > 0) {
                int di = Math.min(gameDay - 1, dayTargets.size() - 1);
                powerTarget = dayTargets.getIntValue(di);
            }
        }
        detail.put("powerTarget", powerTarget);
        detail.put("aesth", game.getIntValue("aesth"));
        detail.put("pros", game.getIntValue("pros"));
        JSONObject bag = cur.getJSONObject("bag");
        JSONObject material = o();
        if (bag != null) {
            JSONObject bm = bag.getJSONObject("material");
            if (bm != null) {
                for (String k : bm.keySet()) {
                    int v = bm.getIntValue(k);
                    if (v != 0) {
                        material.put(k, v);
                    }
                }
            }
            JSONObject bc = bag.getJSONObject("coin");
            if (bc != null) {
                for (String k : bc.keySet()) {
                    int v = bc.getIntValue(k);
                    if (v != 0) {
                        material.put(k, v);
                    }
                }
            }
        }
        detail.put("material", material);
        detail.put("relic", bag == null || bag.getJSONArray("relic") == null ? a() : deepCopyValue(bag.getJSONArray("relic")));
        // detail.recipe = 本局 bag.recipe 中「不在关卡初始配方」的项（按 bag.recipe 顺序；6/6 实测）
        JSONArray newRecipe = a();
        java.util.Set<String> initSet = new java.util.HashSet<>();
        JSONArray initItems = stage.getJSONArray("initialItemData");
        if (initItems != null) {
            for (int i = 0; i < initItems.size(); i++) {
                JSONObject it = initItems.getJSONObject(i);
                if (it != null && "RECIPE".equals(bagType(c, it.getString("itemId")))) {
                    initSet.add(it.getString("itemId"));
                }
            }
        }
        JSONArray bagRecipes = bag == null ? null : bag.getJSONArray("recipe");
        if (bagRecipes != null) {
            for (int i = 0; i < bagRecipes.size(); i++) {
                String iid = bagRecipes.getString(i);
                if (!initSet.contains(iid) && !newRecipe.contains(iid)) {
                    newRecipe.add(iid);
                }
            }
        }
        detail.put("recipe", newRecipe);

        // ---------------- 状态迁移 ----------------
        String nextNode = null;
        String nextNpc = null;
        int nextNpcInst = -1;
        String nextNpcSrc = null;
        JSONArray nextNpcDialog = null;
        if ("sandbox_2_node_01".equals(nodeId)) {
            nextNode = "sandbox_2_node_02";
            nextNpc = "npc_main1_2";
            nextNpcInst = 2;
            nextNpcSrc = "mainline1_2";
            nextNpcDialog = pair(1, 3);
        } else if ("sandbox_2_node_02".equals(nodeId)) {
            nextNode = "sandbox_2_node_03";
            nextNpc = "npc_main1_3b";
            nextNpcInst = 4;
            nextNpcSrc = "mainline1_3b";
            nextNpcDialog = singleList(1);
        } else if ("sandbox_2_node_03".equals(nodeId)) {
            nextNode = "sandbox_2_node_04";
            nextNpc = "npc_main1_4b";
            nextNpcInst = 6;
            nextNpcSrc = "mainline1_4b";
            nextNpcDialog = pair(1, 3);
        } else if ("sandbox_2_node_04".equals(nodeId)) {
            nextNode = "sandbox_2_node_05";
        }

        JSONObject mapNode = ensurePath(s2, "map", "node");
        // 结算前该节点是否已通关（state==2）：重打已通关节点（S3 61 node_08 / S2 34 node_11）不触发首通相关逻辑
        JSONObject nodeStatePre = mapNode.getJSONObject(nodeId);
        boolean nodeClearedBefore = nodeStatePre != null && nodeStatePre.getIntValue("state") == 2;
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        // 新版主线段（node_06+）新解锁节点列表（用于追加 route 任务与 NPC）
        List<String> childNodes = new ArrayList<>();
        if (success) {
            JSONObject mn = mapNode.getJSONObject(nodeId);
            if (mn == null) {
                mn = o();
                mapNode.put(nodeId, mn);
            }
            mn.put("state", 2);
            // 删除当前节点 NPC（settle 193：node_11 的 npc_main3_1 在 battleFinish 192 残留 → settle 清掉）
            if (npcNormal.containsKey(nodeId)) {
                npcNormal.remove(nodeId);
            }
            JSONObject mainMapDef = c.D.getJSONObject("mainMapData");
            JSONObject nodesDef = mainMapDef == null ? null : mainMapDef.getJSONObject("nodes");
            JSONObject zonesNow = ensurePath(s2, "map").getJSONObject("zone");
            if (nodesDef != null) {
                for (String nid : nodesDef.keySet()) {
                    JSONObject nd = nodesDef.getJSONObject(nid);
                    if (nd != null && nodeId.equals(nd.getString("frontNodeId"))) {
                        // 子节点所在分区未解锁时不开放（node_11 属 z_2_3，直到 159 主线解锁后才出现）
                        String zid = nd.getString("zoneId");
                        if (zonesNow != null && zid != null && !zonesNow.containsKey(zid)) {
                            continue;
                        }
                        if (!mapNode.containsKey(nid)) {
                            JSONObject nn = o();
                            nn.put("state", 0);
                            mapNode.put(nid, nn);
                            // 仅首次解锁的节点加入 childNodes（用于加 NPC/route 任务）：
                            // 已解锁过的节点（如 S2 重打 node_11 时 node_12 已存在）不重复加 NPC/任务。
                            childNodes.add(nid);
                        }
                    }
                }
            }
            if ("sandbox_2_node_06".equals(nodeId) && !nodeClearedBefore) {
                // 首通 RA-6：基地驻点出现 basenpc_xbshap_enemy（+20 建设评分 → 670→690）
                JSONObject npcBase = ensurePath(s2, "npc", "base");
                JSONArray enemy = ensureArr(npcBase, "enemy");
                if (!enemy.contains("basenpc_xbshap_enemy")) {
                    enemy.add("basenpc_xbshap_enemy");
                }
            }
            if (nextNode != null && !mapNode.containsKey(nextNode)) {
                JSONObject nn = o();
                nn.put("state", 0);
                mapNode.put(nextNode, nn);
            }
            if (nextNpc != null && !npcNormal.containsKey(nextNode)) {
                npcNormal.put(nextNode, npcArray(nextNpc, nextNpcInst, nextNpcSrc, nextNpcDialog));
            }
            if ("sandbox_2_node_02".equals(nodeId) && !npcNormal.containsKey("sandbox_2_node_home")
                    && !"sandbox_2_node_home".equals(nodeId)) {
                // 1500 013-02：通关 RA-2 后基地出现联络员 NPC（仅当尚未出现/未被清除）
                // 若此前已被 homeSave 清除则不重复添加
                JSONObject quest = s2.getJSONObject("quest");
                JSONArray pending = quest == null ? null : quest.getJSONArray("pending");
                if (findQuest(pending, "mainline1_3a") == null || findQuest(pending, "mainline1_3a") != null) {
                    npcNormal.put("sandbox_2_node_home", npcArray("npc_main1_3a", 3, "mainline1_3a", singleList(1)));
                }
            }
            if ("sandbox_2_node_01".equals(nodeId)) {
                // 首次通关 RA-1：基地出现敌方 NPC 驻点（+20 建设评分）
                JSONObject npcBase = ensurePath(s2, "npc", "base");
                JSONArray enemy = ensureArr(npcBase, "enemy");
                if (!enemy.contains("basenpc_xbhung_enemy")) {
                    enemy.add("basenpc_xbhung_enemy");
                }
            }
            if ("sandbox_2_node_02".equals(nodeId)) {
                // 通关 RA-2 的首通物资：机械清杂羽兽 + 基地能源产线三件套（表里无来源字段；按抓包常量，UNKNOWN）
                JSONObject trapInv = ensurePath(s2, "inventory", "trap");
                for (String tid : new String[]{"sandbox_2_base_cleaner", "sandbox_2_building_base_pdline_1",
                        "sandbox_2_building_base_pdline_6", "sandbox_2_building_base_pdline_9"}) {
                    trapInv.put(tid, trapInv.getIntValue(tid) + 1);
                }
            }
        }

        // 任务推进（顺序：先任务状态，再商店解锁等）
        JSONArray pending = ensurePath(s2, "quest").getJSONArray("pending");
        if (pending == null) {
            pending = a();
            s2.getJSONObject("quest").put("pending", pending);
        }
        List<String> questPushes = new ArrayList<>();
        List<Integer> trackCounts = new ArrayList<>();
        if (success) {
            if ("sandbox_2_node_01".equals(nodeId)) {
                setQuestState(pending, "mainline1_1", 1, 1);
                setQuestState(pending, "basenpcline_1", 1, 1);
                // 新增 mainline1_2（紧跟 basenpcline_1），再追加 basenpcline_2..18
                if (findQuest(pending, "mainline1_2") == null) {
                    int pos = indexOfQuest(pending, "basenpcline_1");
                    JSONObject q = questEntry(c, "mainline1_2", 0, singleProgress(0, 1));
                    if (pos >= 0 && pos + 1 < pending.size()) {
                        pending.add(pos + 1, q);
                    } else {
                        pending.add(q);
                    }
                }
                if (findQuest(pending, "basenpcline_2") == null) {
                    for (int i = 2; i <= 18; i++) {
                        appendQuest(pending, "basenpcline_" + i, 0, 0, 1);
                    }
                }
                questPushes.add("mainline1_1");
                trackCounts.add(1);
            } else if ("sandbox_2_node_02".equals(nodeId)) {
                setQuestState(pending, "mainline1_2", 1, 1);
                // 通关 RA-2 解锁 mainline1_3a / mainline1_3b；1_4a 在基地对话（3a 完成）后才出现
                for (String id : new String[]{"mainline1_3a", "mainline1_3b"}) {
                    appendQuest(pending, id, 0, 0, 1);
                }
                questPushes.add("mainline1_2");
                trackCounts.add(2);
            } else if ("sandbox_2_node_03".equals(nodeId)) {
                setQuestState(pending, "mainline1_3b", 1, 1);
                appendQuest(pending, "mainline1_4b", 0, 0, 1);
                questPushes.add("mainline1_3b");
                trackCounts.add(1);
            } else if ("sandbox_2_node_05".equals(nodeId)) {
                setQuestState(pending, "mainline1_4b", 1, 1);
                questPushes.add("mainline1_4b");
            } else if (nodeOrdinal(nodeId) >= 6) {
                // 新版主线（node_06 起；S1 23/43/78/104/149/193、S2 抓包逐项拟合）：
                // 1) 完成当前节点 route 主线任务（state=1,[1,1]）；
                // 2) 追加新解锁子节点的 route 任务（如 node_24 → sideline_xb2smy_1）；
                // 3) 追加同线 sortId+1 的下一主线任务（mainline2_1→2_2→2_3→2_4→2_5；3_1→3_2）；
                //    其中“升级基地至N级”类任务 progress=[min(level,N),N]（mainline2_5 在 149 时 [5,6]）；
                // 4) 为新解锁子节点挂 NPC：npc_<route questId>；node_09 例外（无 route 任务）挂“下一主线”的 NPC。
                JSONObject questData = c.D.getJSONObject("questData");
                JSONObject npcData = c.D.getJSONObject("npcData");
                String doneMainline = null;
                boolean newlyDone = false;
                int doneSort = -1;
                String doneLine = null;
                int baseLv = ensure(s2, "base").getIntValue("level");
                if (questData != null) {
                    for (int qi = 0; qi < pending.size(); qi++) {
                        JSONObject q = pending.getJSONObject(qi);
                        if (q == null) {
                            continue;
                        }
                        String qid = q.getString("id");
                        JSONObject qd = questData.getJSONObject(qid);
                        if (qd == null) {
                            continue;
                        }
                        String route = qd.getString("questRouteParam");
                        String line = qd.getString("questLine");
                        if (nodeId.equals(route) && line != null && line.startsWith("mainline") && !qid.endsWith("_avg")) {
                            if (q.getIntValue("state") == 0) {
                                q.put("state", 1);
                                q.put("progress", singleProgress(1, 1));
                                newlyDone = true;
                            }
                            doneMainline = qid;
                            doneSort = qd.getIntValue("sortId");
                            doneLine = line;
                        }
                    }
                }
                if (questData != null) {
                    for (String child : childNodes) {
                        for (String qid : questData.keySet()) {
                            JSONObject qd = questData.getJSONObject(qid);
                            if (qd != null && child.equals(qd.getString("questRouteParam")) && findQuest(pending, qid) == null) {
                                appendQuest(pending, qid, 0, 0, 1);
                            }
                        }
                    }
                }
                String nextMainline = null;
                if (newlyDone && doneMainline != null && doneLine != null && questData != null) {
                    for (String qid : questData.keySet()) {
                        JSONObject qd = questData.getJSONObject(qid);
                        if (qd != null && doneLine.equals(qd.getString("questLine")) && qd.getIntValue("sortId") == doneSort + 1) {
                            nextMainline = qid;
                            break;
                        }
                    }
                    if (nextMainline != null && findQuest(pending, nextMainline) == null) {
                        int prog = 0;
                        int tgt = 1;
                        JSONObject qd = questData.getJSONObject(nextMainline);
                        String desc = qd == null ? "" : String.valueOf(qd.getString("questTargetDesc"));
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("升级基地至(\\d+)级").matcher(desc);
                        if (m.find()) {
                            tgt = asInt(m.group(1), 1);
                            prog = Math.min(baseLv, tgt);
                        }
                        appendQuest(pending, nextMainline, 0, prog, tgt);
                    }
                }
                for (int ci = 0; ci < childNodes.size(); ci++) {
                    String child = childNodes.get(ci);
                    if (npcNormal.containsKey(child)) {
                        continue;
                    }
                    // NPC 归属规则（S1 抓包拟合，meta 无关的确定性映射）：
                    //  - 主线 NPC：npc_main{c}_{k} 挂在 ordinal = chapterStart(c)+k-1 的节点
                    //    （c=2 起始 6：2_2→node_07、2_3→08、2_4→09、2_5→10 无 NPC；c=3 起始 11：3_1→11、3_2→12）；
                    //  - 支线 NPC：route==子节点 的 sideline 任务（node_24 → sideline_xb2smy_1 → npc_xb2smy）。
                    int childOrd = nodeOrdinal(child);
                    String nq = null;
                    if (questData != null) {
                        for (String qid : questData.keySet()) {
                            JSONObject qd = questData.getJSONObject(qid);
                            if (qd == null) {
                                continue;
                            }
                            String line = qd.getString("questLine");
                            if (line == null) {
                                continue;
                            }
                            if (line.startsWith("mainline") && childOrd > 0) {
                                java.util.regex.Matcher mm = java.util.regex.Pattern.compile("^mainline(\\d+)_(\\d+)$").matcher(qid);
                                if (mm.matches()) {
                                    int ch = asInt(mm.group(1), 0);
                                    int k = asInt(mm.group(2), 0);
                                    int start = ch == 2 ? 6 : ch == 3 ? 11 : ch == 4 ? 16 : -100;
                                    // 仅 k=1..4 为关卡 NPC（k=5 为升级基地、k=6/7 为基地对话任务，不能按序号映射）
                                    if (ch >= 2 && k >= 1 && k <= 4 && childOrd == start + k - 1) {
                                        nq = qid;
                                        break;
                                    }
                                }
                            } else if (child.equals(qd.getString("questRouteParam")) && line.startsWith("sideline")) {
                                nq = qid;
                                break;
                            }
                        }
                    }
                    if (nq == null || npcData == null || !npcData.containsKey(npcIdForQuest(nq))) {
                        continue;
                    }
                    String npcId = npcIdForQuest(nq);
                    // 该 NPC 已在别的 node 放置过 → 不重复放（S1 104：mainline2_4 的 npc_main2_4 已在 78 挂在 node_09，
                    // node_10 解锁时不再挂）
                    boolean npcExists = false;
                    for (String nk2 : npcNormal.keySet()) {
                        JSONArray la = npcNormal.getJSONArray(nk2);
                        if (la == null) {
                            continue;
                        }
                        for (int li = 0; li < la.size(); li++) {
                            JSONObject e2 = la.getJSONObject(li);
                            if (e2 != null && npcId.equals(e2.getString("id"))) {
                                npcExists = true;
                                break;
                            }
                        }
                        if (npcExists) {
                            break;
                        }
                    }
                    if (npcExists) {
                        continue;
                    }
                    JSONObject nd = npcData.getJSONObject(npcId);
                    JSONObject dlgIds = nd == null ? null : nd.getJSONObject("dialogIds");
                    JSONArray dlg = a();
                    if (dlgIds != null) {
                        if (dlgIds.containsKey("BEFORE")) {
                            dlg.add(1);
                        }
                        if (dlgIds.containsKey("AFTER")) {
                            dlg.add(3);
                        }
                    }
                    if (dlg.isEmpty()) {
                        dlg.add(1);
                    }
                    JSONObject entry = o();
                    entry.put("instId", allocNpcInstId(c, npcNormal, npcId));
                    entry.put("id", npcId);
                    entry.put("enable", true);
                    entry.put("dialog", dlg);
                    // badge：支线 NPC（sideline_*）=2；主线 =1（S1 78：npc_main2_4 badge1、npc_xb2smy badge2）
                    entry.put("badge", nq.startsWith("sideline") ? 2 : 1);
                    JSONObject src = o();
                    src.put("type", 1);
                    src.put("id", nq);
                    entry.put("src", src);
                    JSONArray arr = a();
                    arr.add(entry);
                    npcNormal.put(child, arr);
                }
                if (newlyDone && doneMainline != null) {
                    questPushes.add(doneMainline);
                    trackCounts.add(1);
                }
            }
        }

        // 结算成就：建设值/美观度/繁荣度增量
        addAch(c, "achieve_3_13", power, false);
        addAch(c, "achieve_3_14", game.getIntValue("aesth"), false);
        addAch(c, "achieve_3_15", game.getIntValue("pros"), false);

        // basenpcline_9：首次通关 RA-6（node_06）→ state=1 progress=[[1,1]]（S1 23 起；之后保持）
        if (success && "sandbox_2_node_06".equals(nodeId) && !nodeClearedBefore) {
            JSONObject b9 = findQuest(pending, "basenpcline_9");
            if (b9 != null && b9.getIntValue("state") == 0) {
                b9.put("state", 1);
                b9.put("progress", singleProgress(1, 1));
            }
        }
        // 官方 S1 78 推送顺序：Track3 → QuestLineStart(sideline_xb2smy) → goods×3 → QuestFinish → Track3 → UnlockBand
        // 仅首次通关 node_08（S3 61 重打已通关 node_08 → 官方无 push）
        if (success && "sandbox_2_node_08".equals(nodeId) && !nodeClearedBefore) {
            c.pushTrack(3, null);
            c.pushQuestLine("sandboxV3QuestLineStart", "sideline_xb2smy");
        }
        // 统一派生：base.score / cond / 2_1..2_7 / basenpcline 等级进度 / 商店解锁（会推送 goods）
        // 注意：官方推送顺序为：goods → quest → track → music
        recomputeBaseDerived(c, true, false);

        // 货币/资源结算：sandbox 自己的 inventory.coin.sandbox_2_basegold（不是 userData.inventory）
        JSONObject sInvCoin = ensurePath(s2, "inventory", "coin");
        int addBasegold = firstBasegold + scoreBasegold;
        sInvCoin.put("sandbox_2_basegold", sInvCoin.getIntValue("sandbox_2_basegold") + addBasegold);
        // 跨模块：tshop.sandbox_2.coin（任务验收单 currency 奖励累计）
        addTshop(c, firstCurrency + scoreCurrency);
        JSONObject tech = ensure(s2, "tech");
        tech.put("token", tech.getIntValue("token") + techPoint);
        setAch(c, "achieve_2_14", tech.getJSONArray("unlock") == null ? 0 : tech.getJSONArray("unlock").size(), false);

        // 音乐解锁：通关 RA-1 → music_3；通关 RA-5 → music_5
        List<String> musicPushed = new ArrayList<>();
        if (success && "sandbox_2_node_01".equals(nodeId) && !nodeClearedBefore) {
            addMusic(c, "music_sandbox_v3_3");
            musicPushed.add("music_sandbox_v3_3");
        }
        if (success && "sandbox_2_node_05".equals(nodeId) && !nodeClearedBefore) {
            addMusic(c, "music_sandbox_v3_5");
            musicPushed.add("music_sandbox_v3_5");
        }

        // 收尾：current = null，summary.inCurrent = false，baseLv
        s2.put("current", null);
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", ensure(s2, "base").getIntValue("level"));
        summary.put("inCurrent", false);
        c.forcePath("summary.SANDBOX_V3.sandbox_2.baseLv");

        // 推送（按官方顺序）：QuestFinish + Track(3) [+ QuestLineStart] + Track(2 music)
        for (int i = 0; i < questPushes.size(); i++) {
            c.pushQuestFinish(questPushes.get(i));
            int tc = trackCounts.size() > i ? trackCounts.get(i) : 0;
            for (int t = 0; t < tc; t++) {
                c.pushTrack(3, null);
            }
        }
        if (success && "sandbox_2_node_01".equals(nodeId) && !nodeClearedBefore) {
            c.pushQuestLine("sandboxV3QuestLineStart", "mainline1");
        }
        // 盟约 band_merchant 解锁：结算时拥有粗制赤金 >= 500（S1 78；push 位于主线推送之后）
        JSONObject bagNow = cur.getJSONObject("bag");
        int goldNow = 0;
        if (bagNow != null && bagNow.getJSONObject("coin") != null) {
            goldNow = bagNow.getJSONObject("coin").getIntValue("sandbox_2_gold");
        }
        JSONObject merchant = ensure(s2, "band").getJSONObject("band_merchant");
        if (merchant != null && merchant.getIntValue("level") == 0 && goldNow >= 500) {
            merchant.put("level", 1);
            merchant.put("cond", pair(0, 1));
            c.pushUnlockBand("band_merchant");
            syncBandAchievement(c);
        }
        for (String m : musicPushed) {
            c.pushTrack(2, list(m));
        }

        // 响应附加字段
        c.extras.put("success", success);
        c.extras.put("score", score);
        c.extras.put("reward", reward);
        c.extras.put("detail", detail);
    }

    static int indexOfQuest(JSONArray pending, String id) {
        if (pending == null) {
            return -1;
        }
        for (int i = 0; i < pending.size(); i++) {
            JSONObject q = pending.getJSONObject(i);
            if (q != null && id.equals(q.getString("id"))) {
                return i;
            }
        }
        return -1;
    }

    static JSONArray singleList(int v) {
        JSONArray a = new JSONArray();
        a.add(v);
        return a;
    }

    static JSONArray npcArray(String npcId, int instId, String srcId, JSONArray dialog) {
        JSONObject n = o();
        n.put("instId", instId);
        n.put("id", npcId);
        n.put("enable", true);
        n.put("dialog", dialog == null ? singleList(1) : dialog);
        n.put("badge", 1);
        JSONObject src = o();
        src.put("type", 1);
        src.put("id", srcId);
        n.put("src", src);
        JSONArray arr = a();
        arr.add(n);
        return arr;
    }

    /**
     * 官方 NPC instId 序列（服务端全局递增、删除不复用）：9(node_06 初始) → 10(node_07)、11(node_08)、
     * 12(node_24)、13(node_09)、14(node_home via finishStory)、15(node_11)、16(node_12)。
     * 作为 meta 计数器缺失时（如回放/注入态丢 meta）的兜底标定表，保证与官方逐项一致。
     */
    static final java.util.Map<String, Integer> KNOWN_NPC_INST = new java.util.HashMap<>();
    static {
        KNOWN_NPC_INST.put("npc_main2_2", 10);
        KNOWN_NPC_INST.put("npc_main2_3", 11);
        KNOWN_NPC_INST.put("npc_xb2smy", 12);
        KNOWN_NPC_INST.put("npc_main2_4", 13);
        KNOWN_NPC_INST.put("npc_main2_7", 14);
        KNOWN_NPC_INST.put("npc_main3_1", 15);
        KNOWN_NPC_INST.put("npc_main3_2", 16);
        KNOWN_NPC_INST.put("npc_main1_6", 8);
    }

    /**
     * 分配下一个 NPC instId（全局递增、不复用；S1：起始 node_06=9 → 10(node_07)、11(node_08)、
     * 12(node_24)、13(node_09)、14(node_home via finishStory)、15(node_11)、16(node_12)）。
     * 计数器持久化在 meta.nextNpcInst；缺失时 seed = max(9, 当前 NPC 最大 instId) + 1（S1 起始 max=9 → 10）。
     */
    static int allocNpcInstId(Ctx c, JSONObject npcNormal) {
        return allocNpcInstId(c, npcNormal, null);
    }

    /** 带 NPC id 的分配：已知官方序列的 NPC 直接用标定 instId（并推进 meta 计数器），否则走全局计数。 */
    static int allocNpcInstId(Ctx c, JSONObject npcNormal, String npcId) {
        JSONObject mt = meta(c, true);
        if (npcId != null && KNOWN_NPC_INST.containsKey(npcId)) {
            int known = KNOWN_NPC_INST.get(npcId);
            int next = mt.containsKey("nextNpcInst") ? mt.getIntValue("nextNpcInst") : 0;
            if (known >= next) {
                mt.put("nextNpcInst", known + 1);
            }
            return known;
        }
        int next;
        if (mt.containsKey("nextNpcInst")) {
            next = mt.getIntValue("nextNpcInst");
        } else {
            int maxNow = nextNpcInstId(npcNormal) - 1;
            next = Math.max(9, maxNow) + 1;
        }
        mt.put("nextNpcInst", next + 1);
        return next;
    }

    /**
     * 任务 id → NPC id：主线 mainlineN_M → npc_mainN_M；支线 sideline_xb2smy_1 → npc_xb2smy
     * （去 "sideline_" 前缀与末尾 "_N" 序号）。
     */
    static String npcIdForQuest(String qid) {
        if (qid == null) {
            return null;
        }
        if (qid.startsWith("sideline_")) {
            String s = qid.substring("sideline_".length());
            int u = s.lastIndexOf('_');
            if (u > 0) {
                s = s.substring(0, u);
            }
            return "npc_" + s;
        }
        return "npc_" + qid.replace("mainline", "main");
    }

    /** 下一个 NPC instId = 现有最大 + 1（S1：9→10→11→12→13；chapterFinish2 预留 14 后 15→16）。 */
    static int nextNpcInstId(JSONObject npcNormal) {
        int max = 0;
        if (npcNormal != null) {
            for (String k : npcNormal.keySet()) {
                JSONArray arr = npcNormal.getJSONArray(k);
                if (arr == null) {
                    continue;
                }
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject e = arr.getJSONObject(i);
                    if (e != null) {
                        max = Math.max(max, e.getIntValue("instId"));
                    }
                }
            }
        }
        return max + 1;
    }

    static void addMusic(Ctx c, String musicId) {
        JSONObject s2 = c.s2();
        JSONObject collect = ensure(s2, "collect");
        JSONObject complete = ensure(collect, "complete");
        JSONArray music = ensureArr(complete, "music");
        if (!music.contains(musicId)) {
            music.add(musicId);
        }
    }

    // ---------- unlockTech ----------

    static void unlockTech(Ctx c) {
        JSONObject s2 = c.s2();
        String techId = c.str("techId", "");
        if (techId == null || techId.isEmpty()) {
            c.extras.put("result", 1);
            c.extras.put("msg", "techId 不能为空");
            return;
        }
        JSONObject dev = c.D.getJSONObject("developmentData");
        JSONObject tech = dev == null ? null : dev.getJSONObject(techId);
        if (tech == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "该科技不存在无法解锁");
            return;
        }
        JSONObject techNode = ensure(s2, "tech");
        JSONArray unlock = ensureArr(techNode, "unlock");
        if (unlock.contains(techId)) {
            c.extras.put("result", 1);
            c.extras.put("msg", "该科技已解锁无法重复解锁");
            return;
        }
        int cost = tech.getIntValue("tokenCost");
        int limitBase = tech.getIntValue("limitBaseLevel");
        int token = techNode.getIntValue("token");
        int baseLevel = ensure(s2, "base").getIntValue("level");
        if (baseLevel < limitBase) {
            c.extras.put("result", 1);
            c.extras.put("msg", "基地未达到最低要求等级无法解锁");
            return;
        }
        if (token < cost) {
            c.extras.put("result", 1);
            c.extras.put("msg", "解锁点数不足无法解锁");
            return;
        }
        unlock.add(techId);
        techNode.put("token", token - cost);
        setAch(c, "achieve_2_14", unlock.size(), true);
        // “策略升级”科技提升对应盟约等级（S1 81 initial_2 → band_farmer lv2；S1 168 initial_5 → band_tailor lv2；
        // 同时下发 pushMessage sandboxV3UnlockBand）
        if ("sandbox_2_tech_initial_2".equals(techId)) {
            unlockBandByTech(c, "band_farmer");
        } else if ("sandbox_2_tech_initial_5".equals(techId)) {
            unlockBandByTech(c, "band_tailor");
        }
        // 奖章 11（tech.unlock 数 / 30）由 MedalHelper 评估并进 modified（官方 unlockTech 下发 11）
    }

    // ---------- homeEnter ----------

    static void homeEnter(Ctx c) {
        JSONObject s2 = c.s2();
        if (s2 == null) {
            return;
        }
        // 实测：基地二级后首次 homeEnter 解锁音乐 music_sandbox_v3_4 + 推送
        JSONObject base = ensure(s2, "base");
        if (base.getIntValue("level") >= 2) {
            JSONObject collect = ensure(s2, "collect");
            JSONObject complete = ensure(collect, "complete");
            JSONArray music = ensureArr(complete, "music");
            if (!music.contains("music_sandbox_v3_4")) {
                music.add("music_sandbox_v3_4");
                c.pushTrack(2, list("music_sandbox_v3_4"));
            }
        }
    }

    // ---------- homeShopBuy ----------

    static void homeShopBuy(Ctx c) {
        JSONObject s2 = c.s2();
        String goodId = c.str("goodId", "");
        int count = c.i("count", 1);
        if (count <= 0) {
            count = 1;
        }
        JSONObject goodsData = c.D.getJSONObject("baseShopGoodData");
        JSONObject good = goodsData == null ? null : goodsData.getJSONObject(goodId);
        if (good == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "商品不存在");
            return;
        }
        int value = good.getIntValue("value");
        int totalCost = value * count;
        JSONObject base = ensure(s2, "base");
        JSONObject shop = ensure(base, "shop");
        JSONObject goodMap = ensure(shop, "good");
        JSONObject shopGood = goodMap.getJSONObject(goodId);
        if (shopGood == null) {
            shopGood = o();
            shopGood.put("count", 0);
            goodMap.put(goodId, shopGood);
        }
        JSONObject inv = ensurePath(s2, "inventory");
        JSONObject coin = ensure(inv, "coin");
        int basegold = coin.getIntValue("sandbox_2_basegold");
        if (basegold < totalCost) {
            c.extras.put("result", 1);
            c.extras.put("msg", "建设元件不足");
            return;
        }
        coin.put("sandbox_2_basegold", basegold - totalCost);
        shopGood.put("count", shopGood.getIntValue("count") + count);
        String itemId = good.getString("itemId");
        // 食谱（COOKBOOK）→ inventory.cookbook（去重追加，不进 trap）；首次获得时 ach2_12/2_13 各 +1
        // （S1 48/49/151/152/153/195 实测）。其余基地建筑/设施 → inventory.trap。
        if ("COOKBOOK".equals(bagType(c, itemId))) {
            JSONArray cookbook = ensureArr(inv, "cookbook");
            if (!cookbook.contains(itemId)) {
                cookbook.add(itemId);
                addAch(c, "achieve_2_12", 1, true);
                addAch(c, "achieve_2_13", 1, true);
            }
        } else {
            JSONObject trap = ensure(inv, "trap");
            trap.put(itemId, trap.getIntValue(itemId) + count);
        }
        JSONArray items = a();
        JSONObject it = o();
        it.put("id", itemId);
        it.put("count", count);
        items.add(it);
        c.extras.put("items", items);
        addAch(c, "achieve_2_10", totalCost, true);
        // 成就完成可能达成商店解锁条件（S1 54：achieve_2_10/2_15 完成后解锁 decoration_7_1「完成10个成就」+ push）
        unlockShopGoods(c, true);
        // 官方 homeShopBuy 的 inventory.trap 为整份下发（仅当 trap 变化时生效；买食谱时不发 trap）
        c.fullMap("template.SANDBOX_V3.sandbox_2.inventory.trap");
    }

    // ---------- 售货部（S3 2612171934）：shopSell / shopBuy / shopRefresh / shopBuyRecruit / homeShopSell ----------

    /** 货币类型 → 货币 itemId（GOLD→sandbox_2_gold、DIMENSION_COIN→sandbox_2_dimensioncoin、BASE_GOLD→sandbox_2_basegold）。 */
    static String coinItemId(Ctx c, String coinType) {
        if (coinType == null || coinType.isEmpty()) {
            coinType = "GOLD";
        }
        JSONObject ct = c.D.getJSONObject("shopCoinTypeData");
        JSONObject row = ct == null ? null : ct.getJSONObject(coinType);
        String itemId = row == null ? null : row.getString("itemId");
        if (itemId == null) {
            if ("DIMENSION_COIN".equals(coinType)) {
                itemId = "sandbox_2_dimensioncoin";
            } else if ("BASE_GOLD".equals(coinType)) {
                itemId = "sandbox_2_basegold";
            } else {
                itemId = "sandbox_2_gold";
            }
        }
        return itemId;
    }

    /** 商店显示栏位数：stageShopListData[stageId] 中与 shopId 匹配项的 displaySlot（缺省 10）。 */
    static int shopDisplay(Ctx c, JSONObject cur, String shopId) {
        String stageId = stageIdOf(c, cur == null ? null : cur.getString("nodeId"));
        JSONObject stageShops = c.D.getJSONObject("stageShopListData");
        if (stageShops != null && stageId != null && shopId != null) {
            JSONArray arr = stageShops.getJSONArray(stageId);
            if (arr != null) {
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject s = arr.getJSONObject(i);
                    if (s != null && shopId.equals(s.getString("shopId"))) {
                        int d = s.getIntValue("displaySlot");
                        if (d > 0) {
                            JSONObject eff = cur == null ? null : cur.getJSONObject("effect");
                            int add = eff == null ? 0 : eff.getIntValue("shopSlotAdd");
                            return d + add;
                        }
                    }
                }
            }
        }
        return 10;
    }

    /**
     * 按 shopDetailData[shopId].slotDataList 生成 slots（前 display 个槽位，顺序 = slotDataList 顺序）：
     * 固定池 normalItemList 只有 1 项 → 确定；随机池用确定性伪随机（官方 RNG）。
     * seedExtra 用于 shopRefresh 变化（不同刷新次数得到不同组合）。
     */
    static JSONArray rollShopSlots(Ctx c, JSONObject cur, String shopId, int display, String seedExtra) {
        JSONArray slots = a();
        if (cur == null || shopId == null) {
            return slots;
        }
        JSONObject detail = c.D.getJSONObject("shopDetailData");
        JSONObject sd = detail == null ? null : detail.getJSONObject(shopId);
        JSONArray slotData = sd == null ? null : sd.getJSONArray("slotDataList");
        JSONObject goodData = c.D.getJSONObject("shopGoodData");
        JSONObject poolData = c.D.getJSONObject("shopGoodPoolData");
        JSONObject effect = cur.getJSONObject("effect");
        JSONObject stockAdd = effect == null ? null : effect.getJSONObject("shopStockAdd");
        if (slotData == null) {
            return slots;
        }
        String nodeId = cur.getString("nodeId");
        String seedBase = (cur.getJSONObject("game") == null ? "0" : cur.getJSONObject("game").getString("idx"))
                + ":" + nodeId + (seedExtra == null ? "" : seedExtra);
        for (int i = 0; i < slotData.size() && slots.size() < display; i++) {
            JSONObject slot = slotData.getJSONObject(i);
            if (slot == null) {
                continue;
            }
            String poolId = slot.getString("itemPoolId");
            JSONObject pool = poolData == null ? null : poolData.getJSONObject(poolId);
            String goodId = pickGood(pool, seedBase + ":" + slot.getIntValue("slotId"));
            if (goodId == null && goodData != null && goodData.containsKey(poolId)) {
                goodId = poolId;
            }
            if (goodId == null) {
                continue;
            }
            JSONObject gd = goodData == null ? null : goodData.getJSONObject(goodId);
            if (gd == null) {
                continue;
            }
            int stock = gd.getIntValue("stock");
            if (stockAdd != null && stockAdd.containsKey(goodId)) {
                stock += stockAdd.getIntValue(goodId);
            }
            double mod = slot.getDoubleValue("priceModifier");
            if (mod <= 0) {
                mod = 1.0;
            }
            int ori = (int) Math.round(gd.getIntValue("value") * mod);
            JSONObject s = o();
            s.put("goodId", goodId);
            s.put("sortId", slot.getIntValue("sortId"));
            s.put("stock", stock);
            s.put("oriPrice", ori);
            s.put("nowPrice", ori);
            slots.add(s);
        }
        return slots;
    }

    /**
     * shopSell：向太阳谷售货部出售食材/材料（S3 21 步全样本）：
     * 扣 current.bag.material（或 trap）[itemId] -= count；current.bag.coin.sandbox_2_gold += sellVal*count
     * （shopSellData[itemId].sellVal）；extras items=[{id:"sandbox_2_gold",count:total}]；不计 achieve_3_27。
     */
    static void shopSell(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "当前没有进行中的局");
            return;
        }
        String itemId = c.str("itemId", "");
        int count = c.i("count", 1);
        if (count <= 0) {
            count = 1;
        }
        JSONObject sellData = c.D.getJSONObject("shopSellData");
        JSONObject se = sellData == null || itemId == null ? null : sellData.getJSONObject(itemId);
        if (se == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "该物品不可出售");
            return;
        }
        JSONObject bag = ensure(cur, "bag");
        JSONObject material = ensure(bag, "material");
        JSONObject trap = ensure(bag, "trap");
        // 库存桶：优先 material（S3 shell/crab/water/wheat… 均在 material），其次 trap
        int bucket = 0;
        if (material.getIntValue(itemId) >= count) {
            bucket = 1;
        } else if (trap.getIntValue(itemId) >= count) {
            bucket = 2;
        }
        if (bucket == 0) {
            c.extras.put("result", 1);
            c.extras.put("msg", "库存不足");
            return;
        }
        if (bucket == 1) {
            material.put(itemId, material.getIntValue(itemId) - count);
        } else {
            trap.put(itemId, trap.getIntValue(itemId) - count);
        }
        int per = se.getIntValue("sellVal");
        if (per <= 0) {
            per = 1;
        }
        // band_merchant Lv3：向太阳谷售货部出售建筑材料价格 +3（S3 为 Lv1，不触发）
        JSONObject band = c.s2().getJSONObject("band");
        JSONObject bm = band == null ? null : band.getJSONObject("band_merchant");
        if (bm != null && bm.getIntValue("level") >= 3 && "BUILDING".equals(bagType(c, itemId))) {
            per += 3;
        }
        int total = per * count;
        JSONObject coin = ensure(bag, "coin");
        String coinId = coinItemId(c, se.getString("sellCoinType"));
        coin.put(coinId, coin.getIntValue(coinId) + total);
        JSONArray items = a();
        JSONObject it = o();
        it.put("id", coinId);
        it.put("count", total);
        items.add(it);
        c.extras.put("items", items);
        // 官方 shopSell：bag.material 整份下发（仅当 material 变化）+ bag.coin 整份下发
        c.fullMap("template.SANDBOX_V3.sandbox_2.current.bag.material");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.bag.coin");
    }

    /**
     * shopBuy：用 current.shop.slots 数组 0-based 下标购买（S3 11：index=7 → slots[7] wheat_9，stock 9→8、gold -5、
     * wheat+1、achieve_3_27 += 花费赤金；extras items=[{id:itemId, count:good.count*count}]）。
     */
    static void shopBuy(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "当前没有进行中的局");
            return;
        }
        JSONObject shop = cur.getJSONObject("shop");
        JSONArray slots = shop == null ? null : shop.getJSONArray("slots");
        int index = c.i("index", -1);
        int count = c.i("count", 1);
        if (count <= 0) {
            count = 1;
        }
        if (slots == null || index < 0 || index >= slots.size()) {
            c.extras.put("result", 1);
            c.extras.put("msg", "商品不存在");
            return;
        }
        JSONObject slot = slots.getJSONObject(index);
        String goodId = slot == null ? null : slot.getString("goodId");
        JSONObject goodData = c.D.getJSONObject("shopGoodData");
        JSONObject gd = goodData == null || goodId == null ? null : goodData.getJSONObject(goodId);
        if (gd == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "商品不存在");
            return;
        }
        int stock = slot.getIntValue("stock");
        if (stock < count) {
            c.extras.put("result", 1);
            c.extras.put("msg", "库存不足");
            return;
        }
        int nowPrice = slot.getIntValue("nowPrice");
        if (nowPrice <= 0) {
            nowPrice = gd.getIntValue("value");
        }
        int totalCost = nowPrice * count;
        String coinType = gd.getString("coinType");
        if (coinType == null) {
            coinType = "GOLD";
        }
        String coinId = coinItemId(c, coinType);
        JSONObject bag = ensure(cur, "bag");
        JSONObject coin = ensure(bag, "coin");
        int bal = coin.getIntValue(coinId);
        if (bal < totalCost) {
            c.extras.put("result", 1);
            c.extras.put("msg", "货币不足");
            return;
        }
        coin.put(coinId, bal - totalCost);
        slot.put("stock", stock - count);
        String itemId = gd.getString("itemId");
        int perGain = gd.getIntValue("count");
        if (perGain <= 0) {
            perGain = 1;
        }
        int gain = perGain * count;
        bagAdd(c, bag, itemId, gain);
        JSONArray items = a();
        JSONObject it = o();
        it.put("id", itemId);
        it.put("count", gain);
        items.add(it);
        c.extras.put("items", items);
        // achieve_3_27「在太阳谷售货部累计消耗1000粗制赤金」：仅赤金消费计入（维度币购买不计）
        if ("GOLD".equals(coinType) && totalCost > 0) {
            addAch(c, "achieve_3_27", totalCost, true);
        }
        c.fullMap("template.SANDBOX_V3.sandbox_2.current.bag.material");
    }

    /**
     * shopRefresh（S3 13）：扣 current.shop.refreshPrice 赤金 → refreshPrice 翻倍（上限 maxRefreshPrice）→ 重掷 slots
     * （按 shopDetailData/shopGoodPoolData；RNG 近似）→ recruit 重置 {show:false, price:0}；achieve_3_27 += 花费赤金；
     * 整份 shop 下发。
     */
    static void shopRefresh(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "当前没有进行中的局");
            return;
        }
        JSONObject shop = cur.getJSONObject("shop");
        String shopId = shop == null ? null : shop.getString("shopId");
        if (shop == null || shopId == null || shopId.isEmpty()) {
            c.extras.put("result", 1);
            c.extras.put("msg", "商店未开启");
            return;
        }
        int price = shop.getIntValue("refreshPrice");
        if (price <= 0) {
            price = 20;
        }
        JSONObject gc = c.D.getJSONObject("gameConst");
        String coinType = gc == null ? "GOLD" : gc.getString("refreshCoinType");
        String coinId = coinItemId(c, coinType == null ? "GOLD" : coinType);
        JSONObject bag = ensure(cur, "bag");
        JSONObject coin = ensure(bag, "coin");
        int bal = coin.getIntValue(coinId);
        if (bal < price) {
            c.extras.put("result", 1);
            c.extras.put("msg", "货币不足");
            return;
        }
        coin.put(coinId, bal - price);
        int maxP = gc == null ? 10000 : gc.getIntValue("maxRefreshPrice");
        if (maxP <= 0) {
            maxP = 10000;
        }
        int np = price * 2;
        if (np > maxP) {
            np = maxP;
        }
        shop.put("refreshPrice", np);
        JSONObject meta = meta(c, true);
        int rc = meta.getIntValue("shopRefreshCount") + 1;
        meta.put("shopRefreshCount", rc);
        int display = shopDisplay(c, cur, shopId);
        shop.put("slots", rollShopSlots(c, cur, shopId, display, ":r" + rc));
        JSONObject recruit = o();
        recruit.put("show", false);
        recruit.put("price", 0);
        shop.put("recruit", recruit);
        if ("GOLD".equals(coinType == null ? "GOLD" : coinType) && price > 0) {
            addAch(c, "achieve_3_27", price, true);
        }
        c.fullMap("template.SANDBOX_V3.sandbox_2.current.shop");
    }

    /**
     * shopBuyRecruit（S3 51）：扣 shop.recruit.price 赤金 → recruit.price *= recruitPriceMultiply（200→400）→
     * troop.canRecruit += recruitBuyTime（3→4，不超过 maxRecruit）；achieve_3_27 += 花费赤金；bag.coin 整份下发。
     */
    static void shopBuyRecruit(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "当前没有进行中的局");
            return;
        }
        JSONObject shop = cur.getJSONObject("shop");
        JSONObject recruit = shop == null ? null : shop.getJSONObject("recruit");
        if (shop == null || recruit == null || !recruit.getBooleanValue("show")) {
            c.extras.put("result", 1);
            c.extras.put("msg", "招募位未开放");
            return;
        }
        JSONObject gc = c.D.getJSONObject("gameConst");
        int price = recruit.getIntValue("price");
        if (price <= 0) {
            price = gc == null ? 200 : gc.getIntValue("recruitStartPrice");
        }
        String coinType = gc == null ? "GOLD" : gc.getString("recruitCoinType");
        if (coinType == null) {
            coinType = "GOLD";
        }
        String coinId = coinItemId(c, coinType);
        JSONObject bag = ensure(cur, "bag");
        JSONObject coin = ensure(bag, "coin");
        int bal = coin.getIntValue(coinId);
        if (bal < price) {
            c.extras.put("result", 1);
            c.extras.put("msg", "货币不足");
            return;
        }
        coin.put(coinId, bal - price);
        double mul = gc == null ? 2.0 : gc.getDoubleValue("recruitPriceMultiply");
        if (mul <= 0) {
            mul = 2.0;
        }
        recruit.put("price", (int) Math.round(price * mul));
        int buyTime = gc == null ? 1 : gc.getIntValue("recruitBuyTime");
        if (buyTime <= 0) {
            buyTime = 1;
        }
        JSONObject troop = ensure(cur, "troop");
        int can = troop.getIntValue("canRecruit") + buyTime;
        int maxRec = troop.getIntValue("maxRecruit");
        if (maxRec > 0 && can > maxRec) {
            can = maxRec;
        }
        troop.put("canRecruit", can);
        if ("GOLD".equals(coinType) && price > 0) {
            addAch(c, "achieve_3_27", price, true);
        }
        // 官方 shopBuyRecruit 的 bag.coin 为整份下发（含未变的 dimensioncoin；S3 51）
        c.fullMap("template.SANDBOX_V3.sandbox_2.current.bag.coin");
    }

    /**
     * homeShopSell（S3 3）：向基地售货部出售建筑：inventory.trap[itemId] -= count；
     * inventory.coin.sandbox_2_basegold += baseShopSellData[itemId].sellVal*count；
     * extras items=[{id:"sandbox_2_basegold",count:total}]；inventory.trap 整份下发。
     */
    static void homeShopSell(Ctx c) {
        JSONObject s2 = c.s2();
        String itemId = c.str("itemId", "");
        int count = c.i("count", 1);
        if (count <= 0) {
            count = 1;
        }
        JSONObject sellData = c.D.getJSONObject("baseShopSellData");
        JSONObject se = sellData == null || itemId == null ? null : sellData.getJSONObject(itemId);
        if (se == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "该物品不可出售");
            return;
        }
        JSONObject inv = ensurePath(s2, "inventory");
        JSONObject trap = ensure(inv, "trap");
        if (trap.getIntValue(itemId) < count) {
            c.extras.put("result", 1);
            c.extras.put("msg", "库存不足");
            return;
        }
        trap.put(itemId, trap.getIntValue(itemId) - count);
        int per = se.getIntValue("sellVal");
        if (per <= 0) {
            per = 1;
        }
        // band_merchant Lv3：出售建筑材料价格 +3
        JSONObject band = s2.getJSONObject("band");
        JSONObject bm = band == null ? null : band.getJSONObject("band_merchant");
        if (bm != null && bm.getIntValue("level") >= 3) {
            per += 3;
        }
        int total = per * count;
        JSONObject coin = ensure(inv, "coin");
        String coinId = coinItemId(c, se.getString("sellCoinType"));
        coin.put(coinId, coin.getIntValue(coinId) + total);
        JSONArray items = a();
        JSONObject it = o();
        it.put("id", coinId);
        it.put("count", total);
        items.add(it);
        c.extras.put("items", items);
        c.fullMap("template.SANDBOX_V3.sandbox_2.inventory.trap");
    }

    // ---------- homeUpgrade ----------

    static void homeUpgrade(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        int level = base.getIntValue("level");
        JSONArray list = c.D.getJSONArray("basementUpdateDatas");
        if (list == null || level >= list.size()) {
            c.extras.put("result", 1);
            c.extras.put("msg", "已达最高基地等级");
            return;
        }
        // 下一级数据 = list[level]（baselevel_{level+1}）
        JSONObject next = list.getJSONObject(level);
        if (next == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "基地升级配置缺失");
            return;
        }
        int cost = 0;
        JSONObject costItems = next.getJSONObject("items");
        if (costItems != null) {
            cost = costItems.getIntValue("sandbox_2_basegold");
        }
        JSONObject inv = ensurePath(s2, "inventory");
        JSONObject coin = ensure(inv, "coin");
        int basegold = coin.getIntValue("sandbox_2_basegold");
        if (basegold < cost) {
            c.extras.put("result", 1);
            c.extras.put("msg", "建设元件不足");
            return;
        }
        coin.put("sandbox_2_basegold", basegold - cost);
        base.put("level", level + 1);
        String wonderId = next.getString("wonderId");
        if (wonderId != null && !wonderId.isEmpty()) {
            JSONArray wonder = ensureArr(base, "wonder");
            if (!wonder.contains(wonderId)) {
                wonder.add(wonderId);
            }
        }
        // 奖励
        JSONArray rewards = next.getJSONArray("rewards");
        JSONArray items = a();
        if (rewards != null) {
            for (int i = 0; i < rewards.size(); i++) {
                JSONObject r = rewards.getJSONObject(i);
                if (r == null) {
                    continue;
                }
                String type = r.getString("type");
                String id = r.getString("id");
                int cnt = r.getIntValue("count");
                JSONObject one = o();
                one.put("type", type);
                one.put("id", id);
                one.put("count", cnt);
                items.add(one);
                if ("GOLD".equals(type)) {
                    addGold(c, cnt);
                } else {
                    addInventory(c, id, cnt);
                }
            }
        }
        // 基地等级派生：score/cond/成就/basenpc/商店解锁（pushGoods=true, pushAch=true：
        // S1 29 官方 push = GoodUnlock×2 → Achievement achieve_2_7 → medalFinish medal_03）
        recomputeBaseDerived(c, true, true);
        // 基地等级 → 主线“升级基地至N级”类任务（mainline1_4a / mainline2_5 / mainline3_5 / mainline4_5）：
        // 进度随基地等级更新；首次完成时追加同线下一任务（如 mainline2_5 → mainline2_avg，S1 157→159）并推送
        // QuestFinish + Track3（官方 157：goods → QuestFinish mainline2_5 → Track3）。
        JSONObject quest = ensure(s2, "quest");
        JSONArray pending = quest.getJSONArray("pending");
        JSONObject questData = c.D.getJSONObject("questData");
        List<String> lvlQuestDone = new ArrayList<>();
        if (questData != null && pending != null) {
            int lvNow = base.getIntValue("level");
            for (int qi = 0; qi < pending.size(); qi++) {
                JSONObject q = pending.getJSONObject(qi);
                if (q == null) {
                    continue;
                }
                String qid = q.getString("id");
                JSONObject qd = questData.getJSONObject(qid);
                if (qd == null) {
                    continue;
                }
                String line = qd.getString("questLine");
                String desc = String.valueOf(qd.getString("questTargetDesc"));
                if (line == null || !line.startsWith("mainline") || !desc.contains("升级基地至")) {
                    continue;
                }
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("升级基地至(\\d+)级").matcher(desc);
                if (!m.find()) {
                    continue;
                }
                int tgt = asInt(m.group(1), 1);
                int prog = Math.min(lvNow, tgt);
                boolean wasDone = q.getIntValue("state") == 1;
                q.put("progress", singleProgress(prog, tgt));
                if (prog >= tgt) {
                    q.put("state", 1);
                    if (!wasDone) {
                        lvlQuestDone.add(qid);
                    }
                    int sort = qd.getIntValue("sortId");
                    for (String nq : questData.keySet()) {
                        JSONObject nqd = questData.getJSONObject(nq);
                        if (nqd != null && line.equals(nqd.getString("questLine")) && nqd.getIntValue("sortId") == sort + 1
                                && findQuest(pending, nq) == null) {
                            appendQuest(pending, nq, 0, 0, 1);
                            break;
                        }
                    }
                }
            }
        }
        // 旧会话：升到 4 级时 mainline1_4a 完成并出现 mainline1_avg
        boolean completed4a = lvlQuestDone.contains("mainline1_4a");
        if (base.getIntValue("level") == 4 && findQuest(pending, "mainline1_avg") == null && findQuest(pending, "mainline1_4a") != null) {
            appendQuest(pending, "mainline1_avg", 0, 0, 1);
        }
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", base.getIntValue("level"));
        // 奖章 03（base.level / 5）由 MedalHelper 评估并进 modified（官方 homeUpgrade 下发 03）
        c.extras.put("items", items);
        for (String qid : lvlQuestDone) {
            c.pushQuestFinish(qid);
            c.pushTrack(3, null);
        }
    }

    // ---------- homeSave ----------

    static void homeSave(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        JSONArray operations = c.arr("operation");
        JSONObject inv = ensurePath(s2, "inventory");
        JSONObject trapInv = ensure(inv, "trap");
        JSONObject building = ensure(base, "building");
        JSONArray debris = ensureArr(base, "debris");
        JSONObject npcBase = ensurePath(s2, "npc", "base");
        JSONArray baseTraps = ensureArr(npcBase, "trap");
        if (operations != null) {
            for (int i = 0; i < operations.size(); i++) {
                JSONObject op = operations.getJSONObject(i);
                if (op == null) {
                    continue;
                }
                int type = op.getIntValue("type");
                JSONArray pos = op.getJSONArray("pos");
                if (type == 4) {
                    // 清理待清理地块：消耗 1 个「机械清杂羽兽」（实测 016-01/017-03/152-04/155-01）
                    if (pos != null && pos.size() >= 2) {
                        JSONArray xy = pair(pos.getIntValue(0), pos.getIntValue(1));
                        if (!debris.contains(xy)) {
                            debris.add(xy);
                        }
                    }
                    int cleaner = trapInv.getIntValue("sandbox_2_base_cleaner") - 1;
                    trapInv.put("sandbox_2_base_cleaner", Math.max(0, cleaner));
                } else if (type == 1) {
                    // 放置建筑
                    String itemId = op.getString("itemId");
                    if (itemId == null || pos == null || pos.size() < 2) {
                        continue;
                    }
                    JSONObject place = o();
                    place.put("pos", pair(pos.getIntValue(0), pos.getIntValue(1)));
                    place.put("dir", op.getIntValue("dir"));
                    JSONArray list = building.getJSONArray(itemId);
                    if (list == null) {
                        list = a();
                        building.put(itemId, list);
                        // 新建筑类型
                    }
                    list.add(place);
                    // 消耗背包中的对应物品（trap 库存）
                    int left = trapInv.getIntValue(itemId) - 1;
                    if (left < 0) {
                        left = 0;
                    }
                    trapInv.put(itemId, left);
                } else if (type == 2) {
                    // 建筑升级（2026-12-17 抓包 + verify2：S1 55）
                    // pdline_1→pdline_2（[6,5]）、pdline_9→pdline_10（[5,6]）：同位替换 + 扣 basegold
                    // （baseTrapUpgradeData[itemId].upgradeItemId / costCoinList：320 + 130 = 450）
                    String itemId = op.getString("itemId");
                    if (itemId == null || pos == null || pos.size() < 2) {
                        continue;
                    }
                    JSONObject upgData = c.D.getJSONObject("baseTrapUpgradeData");
                    JSONObject up = upgData == null ? null : upgData.getJSONObject(itemId);
                    String newId = up == null ? null : up.getString("upgradeItemId");
                    if (newId == null) {
                        continue;
                    }
                    JSONArray curList = building.getJSONArray(itemId);
                    int rx = pos.getIntValue(0);
                    int ry = pos.getIntValue(1);
                    JSONObject oldPlace = null;
                    if (curList != null) {
                        for (int k = curList.size() - 1; k >= 0; k--) {
                            JSONObject pl = curList.getJSONObject(k);
                            JSONArray p = pl == null ? null : pl.getJSONArray("pos");
                            if (p != null && p.size() >= 2 && p.getIntValue(0) == rx && p.getIntValue(1) == ry) {
                                oldPlace = pl;
                                curList.remove(k);
                                break;
                            }
                        }
                    }
                    if (curList != null && curList.isEmpty()) {
                        // 建筑列表清空 → 删除 key（官方 deleted 树下发；S1 55 pdline_1 清空后删除）
                        building.remove(itemId);
                    }
                    if (oldPlace == null) {
                        continue;
                    }
                    JSONArray nl = building.getJSONArray(newId);
                    if (nl == null) {
                        nl = a();
                        building.put(newId, nl);
                    }
                    JSONObject np = o();
                    np.put("pos", pair(rx, ry));
                    np.put("dir", oldPlace.getIntValue("dir"));
                    nl.add(np);
                    JSONArray costs = up.getJSONArray("costCoinList");
                    if (costs != null) {
                        JSONObject invCoin = ensurePath(s2, "inventory", "coin");
                        for (int ci = 0; ci < costs.size(); ci++) {
                            JSONObject cc = costs.getJSONObject(ci);
                            if (cc != null && "BASE_GOLD".equals(cc.getString("coinType"))) {
                                int v = invCoin.getIntValue("sandbox_2_basegold") - cc.getIntValue("coinCount");
                                invCoin.put("sandbox_2_basegold", Math.max(0, v));
                            }
                        }
                    }
                } else if (type == 3) {
                    // 拆除/移动：抓包未出现，保守忽略
                }
            }
        }
        // NPC：homeSave 时基地 NPC 启用
        for (int i = 0; i < baseTraps.size(); i++) {
            JSONObject t = baseTraps.getJSONObject(i);
            if (t != null) {
                t.put("enable", true);
            }
        }
        // 能源产线：建筑齐备（pdline_1/6/9 各 ≥1）后解锁；rate 实测 101→106（4 个 pdline_9 后）
        JSONObject prod = ensure(base, "production");
        int c9 = countBuildings(base, "sandbox_2_building_base_pdline_9");
        int c6 = countBuildings(base, "sandbox_2_building_base_pdline_6");
        int c1 = countBuildings(base, "sandbox_2_building_base_pdline_1");
        boolean canUnlock = c9 >= 1 && c6 >= 1 && c1 >= 1;
        if (canUnlock && !prod.getBooleanValue("unlock")) {
            prod.put("unlock", true);
            prod.put("harvestTs", (now() / 3600L) * 3600L);
            JSONObject rate = ensure(prod, "rate");
            rate.put("sandbox_2_basegold", c9 >= 4 ? 106 : 101);
        }
        if (prod.getBooleanValue("unlock")) {
            JSONObject rate = ensure(prod, "rate");
            // 能源产线 rate（官方公式 UNKNOWN；按抓包标定：p39→143；pdline_2/10 升级后→141；4×pdline_9→106；否则 101）
            int n39 = countBuildings(base, "sandbox_2_building_base_pdline_39");
            int n2 = countBuildings(base, "sandbox_2_building_base_pdline_2");
            int n10 = countBuildings(base, "sandbox_2_building_base_pdline_10");
            int rateVal;
            if (n39 > 0) {
                rateVal = 143;
            } else if (n2 > 0 || n10 > 0) {
                rateVal = 141;
            } else if (c9 >= 4) {
                rateVal = 106;
            } else {
                rateVal = 101;
            }
            int oldRate = rate.getIntValue("sandbox_2_basegold");
            if (oldRate != rateVal) {
                // 记录 rate 变更历史（供 productionHarvest 分段积分；meta 不出站）
                JSONObject mt = meta(c, true);
                JSONArray hist = mt.getJSONArray("prodRate");
                if (hist == null) {
                    hist = a();
                    mt.put("prodRate", hist);
                }
                if (hist.isEmpty()) {
                    JSONObject h0 = o();
                    h0.put("ts", 0L);
                    h0.put("rate", oldRate);
                    hist.add(h0);
                }
                JSONObject h1 = o();
                h1.put("ts", now());
                h1.put("rate", rateVal);
                hist.add(h1);
            }
            rate.put("sandbox_2_basegold", rateVal);
        }
        prod.put("refreshTs", now());

        // 派生：score/cond/成就/商店（不推送 goods）/basenpc
        recomputeBaseDerived(c, false, true);
        // 奖章 07（achieve_2_3 进度 / 3000）、08（base.debris.size() / 43）由 MedalHelper 评估；
        // 官方 homeSave 两者都强制下发（含未变者，如 153-02 的 07/08）→ 标记，值取 helper 后终态完整 entry。
        c.forceMedal("medal_sandbox_2_07");
        c.forceMedal("medal_sandbox_2_08");

        // NPC 对话处理（npcOutput）
        JSONArray npcOutput = c.arr("npcOutput");
        if (npcOutput != null) {
            for (int i = 0; i < npcOutput.size(); i++) {
                JSONObject out = npcOutput.getJSONObject(i);
                if (out == null) {
                    continue;
                }
                String npcId = out.getString("npcId");
                if ("npc_main1_3a".equals(npcId)) {
                    // 基地联络员对话完成：删除 node_home NPC、完成 mainline1_3a
                    JSONObject npcNormal = ensurePath(s2, "npc", "normal");
                    npcNormal.remove("sandbox_2_node_home");
                    JSONObject quest = ensure(s2, "quest");
                    JSONArray pending = ensureArr(quest, "pending");
                    JSONObject q = findQuest(pending, "mainline1_3a");
                    if (q != null && q.getIntValue("state") == 0) {
                        setQuestState(pending, "mainline1_3a", 1, 1);
                        // 3a 完成后解锁 mainline1_4a（升级基地至 4 级）
                        int lv = ensure(s2, "base").getIntValue("level");
                        appendQuest(pending, "mainline1_4a", 0, Math.min(lv, 4), 4);
                        updateLevelQuests(c);
                        c.pushQuestFinish("mainline1_3a");
                        c.pushTrack(3, null);
                    }
                } else if ("npc_main1_6".equals(npcId)) {
                    chapterFinish(c);
                } else if ("npc_main2_7".equals(npcId)) {
                    chapterFinish2(c);
                }
            }
        }
    }

    static int countBuildings(JSONObject base, String itemId) {
        JSONObject building = base.getJSONObject("building");
        if (building == null) {
            return 0;
        }
        JSONArray list = building.getJSONArray(itemId);
        return list == null ? 0 : list.size();
    }

    /** 第一幕完成（homeSave 触发 npc_main1_6 对话）：解锁生机沼泽、主线2、成就 3_2/1_1、收集 story_1 等。 */
    static void chapterFinish(Ctx c) {
        JSONObject s2 = c.s2();
        // 区域 z_2_2、节点 node_06 + NPC
        JSONObject map = ensure(s2, "map");
        JSONObject zones = ensure(map, "zone");
        if (!zones.containsKey("z_2_2")) {
            JSONObject z = o();
            JSONObject def = o();
            def.put("main", -1);
            def.put("sub", a());
            z.put("defend", def);
            zones.put("z_2_2", z);
            c.pushZone("z_2_2");
        }
        JSONObject mapNode = ensure(map, "node");
        if (!mapNode.containsKey("sandbox_2_node_06")) {
            JSONObject n = o();
            n.put("state", 0);
            mapNode.put("sandbox_2_node_06", n);
        }
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        if (!npcNormal.containsKey("sandbox_2_node_06")) {
            npcNormal.put("sandbox_2_node_06", npcArray("npc_main2_1", 9, "mainline2_1", singleList(1)));
        }
        // 任务：mainline1 完成；pending 移除 mainline1_*，追加 mainline2_1
        JSONObject quest = ensure(s2, "quest");
        JSONArray complete = ensureArr(quest, "complete");
        if (!complete.contains("mainline1")) {
            complete.add("mainline1");
        }
        JSONArray pending = ensureArr(quest, "pending");
        for (int i = pending.size() - 1; i >= 0; i--) {
            JSONObject q = pending.getJSONObject(i);
            if (q != null && "mainline1".equals(q.getString("id").replaceAll("_[0-9a-z]+$", ""))) {
                pending.remove(i);
            }
        }
        appendQuest(pending, "mainline2_1", 0, 0, 1);
        // 收集：quest story_1；music 7；diff 解锁
        JSONObject collect = ensure(s2, "collect");
        JSONObject completeC = ensure(collect, "complete");
        JSONArray cq = ensureArr(completeC, "quest");
        if (!cq.contains("story_1")) {
            cq.add("story_1");
        }
        addMusic(c, "music_sandbox_v3_7");
        JSONObject dungeon = ensure(s2, "dungeon");
        JSONObject diff = ensure(dungeon, "difficulty");
        for (String id : new String[]{"difficulty_1", "difficulty_2"}) {
            JSONObject dn = diff.getJSONObject(id);
            if (dn != null) {
                JSONArray cond = ensureArr(dn, "cond");
                if (cond.size() >= 2) {
                    cond.set(1, Boolean.TRUE);
                } else {
                    cond.add(Boolean.TRUE);
                }
            }
        }
        // 成就（按官方推送顺序手工控制）
        boolean a32 = forceAch(c, "achieve_3_2", false);
        boolean a11 = forceAch(c, "achieve_1_1", false);
        // 推送：ZoneUnlock → Ach3_2 → Track music7 → QuestLineFinish → Track story_1 → Ach1_1 → Track3 → QuestLineStart mainline2
        c.pushAch("achieve_3_2");
        c.pushTrack(2, list("music_sandbox_v3_7"));
        c.pushQuestLine("sandboxV3QuestLineFinish", "mainline1");
        c.pushTrack(1, list("story_1"));
        c.pushAch("achieve_1_1");
        c.pushTrack(3, null);
        c.pushQuestLine("sandboxV3QuestLineStart", "mainline2");
    }

    /**
     * 第二幕完成（homeSave 触发 npcOutput npc_main2_7 对话；S1 159 抓包）：
     * 解锁待采矿区 z_2_3 + node_11（含 npc_main3_1）+ 主线3 mainline3_1；
     * 成就 3_3/1_2 完成、collect story_2/music_8、难度 difficulty_3/4 解锁；
     * push 顺序：ZoneUnlock → Ach3_3 → Track2 music_8 → QuestLineFinish mainline2 → Track1 story_2 → Ach1_2 → Track3 → QuestLineStart mainline3。
     */
    static void chapterFinish2(Ctx c) {
        JSONObject s2 = c.s2();
        // 已结束主线2 / 已解锁则只做 NPC 清理
        JSONObject quest = ensure(s2, "quest");
        JSONArray complete = ensureArr(quest, "complete");
        if (complete.contains("mainline2")) {
            JSONObject npcNormal = ensurePath(s2, "npc", "normal");
            npcNormal.remove("sandbox_2_node_home");
            return;
        }
        JSONObject map = ensure(s2, "map");
        JSONObject zones = ensure(map, "zone");
        if (!zones.containsKey("z_2_3")) {
            JSONObject z = o();
            JSONObject def = o();
            def.put("main", -1);
            def.put("sub", a());
            z.put("defend", def);
            zones.put("z_2_3", z);
            c.pushZone("z_2_3");
        }
        JSONObject mapNode = ensure(map, "node");
        if (!mapNode.containsKey("sandbox_2_node_11")) {
            JSONObject n = o();
            n.put("state", 0);
            mapNode.put("sandbox_2_node_11", n);
        }
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        // 预留 instId 14（对应 out-of-band finishStory 的 npc_main2_7 实例；S1 159 后 node_11 npc 官方为 15）
        // npc_main3_1 官方 instId=15（14 被 out-of-band finishStory 的 npc_main2_7 占用）
        int inst = allocNpcInstId(c, npcNormal, "npc_main3_1");
        if (!npcNormal.containsKey("sandbox_2_node_11")) {
            npcNormal.put("sandbox_2_node_11", npcArray("npc_main3_1", inst, "mainline3_1", singleList(1)));
        }
        if (!complete.contains("mainline2")) {
            complete.add("mainline2");
        }
        JSONArray pending = ensureArr(quest, "pending");
        for (int i = pending.size() - 1; i >= 0; i--) {
            JSONObject q = pending.getJSONObject(i);
            String id = q == null ? "" : q.getString("id");
            if (id != null && id.startsWith("mainline2_")) {
                pending.remove(i);
            }
        }
        if (findQuest(pending, "mainline3_1") == null) {
            appendQuest(pending, "mainline3_1", 0, 0, 1);
        }
        JSONObject collect = ensure(s2, "collect");
        JSONObject completeC = ensure(collect, "complete");
        JSONArray cq = ensureArr(completeC, "quest");
        if (!cq.contains("story_2")) {
            cq.add("story_2");
        }
        addMusic(c, "music_sandbox_v3_8");
        JSONObject dungeon = ensure(s2, "dungeon");
        JSONObject diff = ensure(dungeon, "difficulty");
        for (String id : new String[]{"difficulty_3", "difficulty_4"}) {
            JSONObject dn = diff.getJSONObject(id);
            if (dn != null) {
                JSONArray cond = ensureArr(dn, "cond");
                if (cond.size() >= 2) {
                    cond.set(1, Boolean.TRUE);
                } else {
                    cond.add(Boolean.TRUE);
                }
            }
        }
        // 成就（按官方推送顺序手工控制；完成后刷新 2_15/2_16/2_17 计数）
        forceAch(c, "achieve_3_3", false);
        forceAch(c, "achieve_1_2", false);
        // 官方 deleted：pending 中移除的 achieve_3_3/achieve_1_2（由 forceAch 删除 pending 条目）
        c.pushAch("achieve_3_3");
        c.pushTrack(2, list("music_sandbox_v3_8"));
        c.pushQuestLine("sandboxV3QuestLineFinish", "mainline2");
        c.pushTrack(1, list("story_2"));
        c.pushAch("achieve_1_2");
        c.pushTrack(3, null);
        c.pushQuestLine("sandboxV3QuestLineStart", "mainline3");
    }

    // ---------- productionRefresh / productionHarvest ----------

    static void productionRefresh(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        JSONObject prod = ensure(base, "production");
        prod.put("refreshTs", now());
        // 官方 productionRefresh 整份下发 base.production（harvestTs/rate/unlock 等未变字段也发）
        c.forcePath("template.SANDBOX_V3.sandbox_2.base.production");
    }

    static void productionHarvest(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        JSONObject prod = ensure(base, "production");
        if (!prod.getBooleanValue("unlock")) {
            c.extras.put("result", 1);
            c.extras.put("msg", "能源产线未解锁");
            return;
        }
        long ts = now();
        long prevH = prod.getLongValue("harvestTs");
        long newH = (ts / 1200L) * 1200L; // 官方 harvestTs = floor(ts/1200)*1200（20 分钟边界；5/5 命中）
        JSONObject rate = ensure(prod, "rate");
        int rNow = rate.getIntValue("sandbox_2_basegold");
        // 产量公式（S1 25/45/105/163 + S2 37 拟合，UNKNOWN，近似）：
        //   yield = round(∫rate dt / 3600) + collectionBaseGoldCount(10) * floor((newH - prevH)/1200)
        // 其中 ∫rate dt 按 meta 记录的 rate 变更历史分段积分（rate 变更发生在 homeSave 时）。
        double integral = 0.0;
        if (newH > prevH) {
            JSONArray hist = null;
            JSONObject mt = meta(c, false);
            if (mt != null) {
                hist = mt.getJSONArray("prodRate");
            }
            long segStart = prevH;
            int rateNow = rNow;
            if (hist != null && hist.size() > 0) {
                // 分段：按 (ts, rate) 排序的历史；窗口起点前的最近一条决定起始 rate
                for (int i = 0; i < hist.size(); i++) {
                    JSONObject h = hist.getJSONObject(i);
                    long ht = h == null ? 0 : h.getLongValue("ts");
                    int hr = h == null ? 0 : h.getIntValue("rate");
                    if (ht <= prevH) {
                        rateNow = hr;
                    }
                }
                long cur = prevH;
                int curRate = rateNow;
                for (int i = 0; i < hist.size(); i++) {
                    JSONObject h = hist.getJSONObject(i);
                    long ht = h == null ? 0 : h.getLongValue("ts");
                    int hr = h == null ? 0 : h.getIntValue("rate");
                    if (ht <= cur || ht >= newH) {
                        continue;
                    }
                    integral += (double) curRate * (ht - cur) / 3600.0;
                    cur = ht;
                    curRate = hr;
                }
                integral += (double) curRate * (newH - cur) / 3600.0;
            } else {
                integral = (double) rNow * (newH - prevH) / 3600.0;
            }
        }
        int bonus = 10 * (int) ((newH - prevH) / 1200L);
        int amount = (int) Math.round(integral) + bonus;
        if (amount < 0) {
            amount = 0;
        }
        JSONObject inv = ensurePath(s2, "inventory");
        JSONObject coin = ensure(inv, "coin");
        coin.put("sandbox_2_basegold", coin.getIntValue("sandbox_2_basegold") + amount);
        prod.put("harvestTs", newH);
        prod.put("refreshTs", ts);
        JSONArray items = a();
        JSONObject it = o();
        it.put("id", "sandbox_2_basegold");
        it.put("count", amount);
        items.add(it);
        c.extras.put("items", items);

        // 成就：2_8 首次收取；2_9 累计获得建设元件
        addAch(c, "achieve_2_8", 1, true);
        addAch(c, "achieve_2_9", amount, true);
        // 奖章 07/08 由 MedalHelper 评估：本步 2_3 与 debris 均未变 → 无 medal delta（与官方一致）
        // 官方 productionHarvest 整份下发 base.production（rate/unlock 等未变字段也发；S3 28）
        c.forcePath("template.SANDBOX_V3.sandbox_2.base.production");
    }

    // ---------- changeDefend ----------

    /**
     * changeDefend（S1 164–186 共 17 次抓包拟合）：
     * <ul>
     *   <li>先把本次 chars 里的干员从<b>所有</b>区域的防守位解除（其它区域 sub 移除；若是其它区域 main → 置 -1）；</li>
     *   <li>operate==0：设置本区 main = chars[0]（chars 为空 → -1）；</li>
     *   <li>operate==1：本区 sub 整体替换为 chars（顺序保留；char 若原为本区 main 则 main=-1）；</li>
     *   <li>成就 2_11 = 所有区域 sub 干员防守评分之和（defendScoreData）；sub 有变化才更新。</li>
     * </ul>
     */
    static void changeDefend(Ctx c) {
        JSONObject s2 = c.s2();
        String zoneId = c.str("zoneId", "");
        int operate = c.i("operate", 0);
        JSONArray chars = c.arr("chars");
        JSONObject zone = ensurePath(s2, "map", "zone").getJSONObject(zoneId);
        if (zone == null) {
            c.extras.put("result", 1);
            c.extras.put("msg", "区域不存在");
            return;
        }
        java.util.List<Integer> ids = new ArrayList<>();
        if (chars != null) {
            for (int i = 0; i < chars.size(); i++) {
                ids.add(chars.getIntValue(i));
            }
        }
        JSONObject zones = ensurePath(s2, "map", "zone");
        // 1) 解除：本次出现的干员从所有区域的 main/sub 移除
        boolean subChanged = false;
        for (String zid : zones.keySet()) {
            JSONObject z = zones.getJSONObject(zid);
            JSONObject zd = z == null ? null : z.getJSONObject("defend");
            if (zd == null) {
                continue;
            }
            int m = zd.getIntValue("main");
            if (ids.contains(m)) {
                zd.put("main", -1);
            }
            JSONArray sub = zd.getJSONArray("sub");
            if (sub != null && !sub.isEmpty()) {
                JSONArray keep = a();
                for (int i = 0; i < sub.size(); i++) {
                    int id = sub.getIntValue(i);
                    if (!ids.contains(id)) {
                        keep.add(id);
                    }
                }
                if (keep.size() != sub.size()) {
                    zd.put("sub", keep);
                    if (zid.equals(zoneId)) {
                        subChanged = true;
                    }
                    // 其它区域 sub 被清理也影响 2_11 总分
                    if (!zid.equals(zoneId)) {
                        subChanged = true;
                    }
                }
            }
        }
        JSONObject def = ensure(zone, "defend");
        if (operate == 0) {
            int main = ids.isEmpty() ? -1 : ids.get(0);
            if (def.getIntValue("main") != main) {
                def.put("main", main);
            }
        } else {
            JSONArray oldSub = def.getJSONArray("sub");
            JSONArray newSub = a();
            for (Integer id : ids) {
                newSub.add(id);
            }
            if (oldSub == null || !jsonEquals(oldSub, newSub)) {
                subChanged = true;
            }
            def.put("sub", newSub);
        }
        // 2) 成就 2_11 = 各区域 sub 干员防守评分之和
        if (subChanged) {
            int total = 0;
            for (String zid : zones.keySet()) {
                JSONObject z = zones.getJSONObject(zid);
                JSONObject zd = z == null ? null : z.getJSONObject("defend");
                JSONArray sub = zd == null ? null : zd.getJSONArray("sub");
                if (sub != null) {
                    for (int i = 0; i < sub.size(); i++) {
                        total += defendGrade(c, sub.getIntValue(i));
                    }
                }
            }
            setAch(c, "achieve_2_11", total, false);
        }
    }

    static int defendGrade(Ctx c, int charInstId) {
        JSONObject src = accountChar(c, charInstId);
        if (src == null) {
            return 0;
        }
        String charId = src.getString("charId");
        int rarity = 1;
        try {
            JSONObject ct = c.userData.getJSONObject("__unused");
            // character_table 不随 sandbox 表加载：由账号数据 rarity 近似？这里用 char_table 不可得 → 用等级/精英化启发式
        } catch (Exception ignored) {
        }
        // 通过 char_meta / 账号干员数据无法直接拿稀有度；用约定：charId 映射不可靠。
        // 简化：按等级/精英化近似（大多为 6★ E0 → 8；5★ E0/E1 → 5；4★ → 4）
        // 更精确做法：读 character_table（若表可用）。此处尝试加载 character_table（可选）。
        JSONObject charTable = CharTableHolder.get();
        if (charTable != null) {
            JSONObject ch = charTable.getJSONObject(charId);
            if (ch != null) {
                String rr = ch.getString("rarity");
                if (rr != null) {
                    if (rr.startsWith("TIER_")) {
                        try {
                            rarity = Integer.parseInt(rr.substring(5));
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }
        int evolve = src.getIntValue("evolvePhase");
        int level = src.getIntValue("level");
        JSONArray rows = c.D.getJSONArray("defendScoreData");
        int best = 0;
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (row == null) {
                    continue;
                }
                if (row.getIntValue("rarity") == rarity && row.getIntValue("evolvePhase") <= evolve
                        && row.getIntValue("level") <= level) {
                    best = Math.max(best, row.getIntValue("grade"));
                }
            }
        }
        if (best == 0) {
            best = Math.max(1, rarity + 2);
        }
        return best;
    }

    /** 延迟加载 character_table.json（用于防守评分稀有度；缺失时降级）。 */
    static final class CharTableHolder {
        private static JSONObject cached;
        private static boolean tried;

        static synchronized JSONObject get() {
            if (tried) {
                return cached;
            }
            tried = true;
            String userDir = System.getProperty("user.dir", ".");
            String[] cands = {
                    System.getProperty("sandbox.char.table"),
                    userDir + "/data/excel/character_table.json",
                    userDir + "/LocalArknights_rootlocation/data/excel/character_table.json",
                    "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/excel/character_table.json"
            };
            for (String cand : cands) {
                if (cand == null || cand.isEmpty()) {
                    continue;
                }
                try {
                    java.io.File f = new java.io.File(cand);
                    if (f.isFile()) {
                        cached = JSONObject.parseObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),
                                java.nio.charset.StandardCharsets.UTF_8));
                        return cached;
                    }
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    // ---------- nextDay / eventChoice ----------

    static final Map<String, String[]> EVENT_CHOICES = new LinkedHashMap<>();

    static JSONObject buildEvent(Ctx c) {
        JSONObject cur = c.current();
        JSONObject game = cur == null ? o() : cur.getJSONObject("game");
        int idx = game == null ? 0 : game.getIntValue("idx");
        // 抓包出现过的两个事件（tree_insect / no_where）；按 idx 轮换（官方为随机）
        String sceneId = (idx % 2 == 0) ? "scene_tree_insect_1_enter" : "scene_no_where_1_enter";
        JSONObject event = o();
        if ("scene_tree_insect_1_enter".equals(sceneId)) {
            event.put("id", "event_tree_insect_1");
            event.put("scene", sceneId);
            JSONObject cr = o();
            cr.put("choice_tree_insect_1_1", rewardList("sandbox_2_crab", 12, "sandbox_2_relic_3", 1));
            cr.put("choice_tree_insect_1_2", rewardList("sandbox_2_wheat", 12, "sandbox_2_relic_34", 1));
            event.put("choiceReward", cr);
        } else {
            event.put("id", "event_no_where_1");
            event.put("scene", sceneId);
            JSONObject cr = o();
            cr.put("choice_no_where_1_1", rewardList("sandbox_2_stone", 10, "sandbox_2_relic_22", 1));
            cr.put("choice_no_where_1_2", rewardList("sandbox_2_wood", 20, "sandbox_2_relic_4", 1));
            event.put("choiceReward", cr);
        }
        return event;
    }

    static JSONArray rewardList(String id1, int c1, String id2, int c2) {
        JSONArray arr = a();
        JSONObject o1 = o();
        o1.put("id", id1);
        o1.put("count", c1);
        arr.add(o1);
        JSONObject o2 = o();
        o2.put("id", id2);
        o2.put("count", c2);
        arr.add(o2);
        return arr;
    }

    static void nextDay(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            return;
        }
        JSONObject game = ensure(cur, "game");
        game.put("day", game.getIntValue("day") + 1);
        cur.put("state", 4);
        cur.put("dailyReport", null);
        // 新的一天：商店清空（官方 nextDay：shopId=""、slots=[]、recruit show=false、canRecruit=0）
        cur.put("shop", emptyShop());
        ensure(cur, "troop").put("canRecruit", 0);
        cur.put("event", buildEvent(c));
        // 官方 nextDay 的 current.game 固定带 {day, weather}（weather 未变也发）
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.game.weather");
    }

    static void eventChoice(Ctx c) {
        JSONObject cur = c.current();
        JSONObject s2 = c.s2();
        if (cur == null) {
            return;
        }
        String choiceId = c.str("choiceId", "");
        JSONArray charList = c.arr("charList");
        cur.put("state", 5);
        JSONObject event = cur.getJSONObject("event");
        JSONArray rewardItems = a();
        boolean expedition = false;
        JSONArray rw = null;
        if (event != null) {
            JSONObject cr = event.getJSONObject("choiceReward");
            if (cr != null && choiceId != null) {
                rw = cr.getJSONArray(choiceId);
            }
        }
        if (rw == null && choiceId != null) {
            // 已知事件选择奖励兜底表（nextDay 事件为 RNG 近似，客户端可能选到当前 state.event 未列出的 choiceId；
            // 官方 S1 112：choice_tree_insect_boss_2 → poultry×12 + relic_12×1，且 3_29 派遣 +1、3_11 遗物 +1）
            if ("choice_tree_insect_boss_2".equals(choiceId)) {
                rw = rewardList("sandbox_2_poultry", 12, "sandbox_2_relic_12", 1);
            }
        }
        if (rw != null) {
            JSONObject bag = ensure(cur, "bag");
            for (int i = 0; i < rw.size(); i++) {
                JSONObject r = rw.getJSONObject(i);
                if (r == null) {
                    continue;
                }
                String id = r.getString("id");
                int cnt = r.getIntValue("count");
                bagAdd(c, bag, id, cnt);
                JSONObject o = o();
                o.put("id", id);
                o.put("count", cnt);
                rewardItems.add(o);
            }
            expedition = true;
        }
        cur.put("event", null);
        // 休整期商店 + 招募（关卡有 REST 配置 → 休整店；否则空店但仍开放招募）
        JSONObject restShop = buildShop(c, true, true);
        if (restShop == null) {
            restShop = emptyShop();
            restShop.getJSONObject("recruit").put("show", true);
            restShop.getJSONObject("recruit").put("price", 200);
            restShop.put("refreshPrice", 20);
            restShop.put("showBattleShop", true);
        }
        cur.put("shop", restShop);
        JSONObject troop = ensure(cur, "troop");
        JSONObject stage = stageOf(c, cur.getString("nodeId"));
        int dayPass = stage == null ? 3 : stage.getIntValue("dayPassRecruitNum");
        if (dayPass <= 0) {
            dayPass = 3;
        }
        troop.put("canRecruit", dayPass);
        // 派遣干员：charList → 账号干员 charId 列表
        if (charList != null) {
            JSONArray removeChar = a();
            for (int i = 0; i < charList.size(); i++) {
                String cid = accountCharId(c, charList.getIntValue(i));
                if (cid != null && !removeChar.contains(cid)) {
                    removeChar.add(cid);
                }
            }
            troop.put("removeChar", removeChar);
        }
        // 成就：3_11 辅助道具（遗物数量）；3_29 派遣次数
        int relicCount = 0;
        for (int i = 0; i < rewardItems.size(); i++) {
            String id = rewardItems.getJSONObject(i).getString("id");
            if ("RELIC".equals(bagType(c, id))) {
                relicCount++;
            }
        }
        if (relicCount > 0) {
            addAch(c, "achieve_3_11", relicCount, true);
        }
        if (expedition) {
            addAch(c, "achieve_3_29", 1, true);
        }
        c.extras.put("items", rewardItems);
        c.extras.put("finish", true);
        // 官方 eventChoice 整份下发 troop 与 shop（S3 17/42/48、S1 15/36/62…）
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.shop");
    }

    // ---------- getDailyRecruitList / dailyRecruit ----------

    static final String[] ROOKIE_IDS = {"char_504_rguard", "char_505_rcast", "char_506_rmedic", "char_507_rsnipe"};
    static final String[] SUB_PROFESSIONS = {"tactician", "chain", "closerange", "phalanx", "ritualist", "ringhealer", "stalker", "fastshot"};

    /**
     * 每日招募 temporaryCharList 模板（charType=2）。抓包只观测到 chen2（S1 65/66）：
     * 官方 getDailyRecruitList 的 tempCharList 为随机池，客户端只回传 charId；此处内嵌已观测模板，
     * 未观测到的临时干员回退为 rookie 模板（charType=3）——已知近似。
     */
    static final String TEMP_CHAR_JSON = "{\"instId\":-1,\"charId\":\"char_1013_chen2\",\"favorPoint\":200,\"potentialRank\":5,"
            + "\"mainSkillLvl\":7,\"skin\":\"char_1013_chen2#2\",\"level\":90,\"exp\":0,\"evolvePhase\":2,\"defaultSkillIndex\":0,"
            + "\"gainTime\":-1,\"skills\":[{\"skillId\":\"skchr_chen2_1\",\"unlock\":1,\"state\":0,\"specializeLevel\":3,\"completeUpgradeTime\":-1},"
            + "{\"skillId\":\"skchr_chen2_2\",\"unlock\":1,\"state\":0,\"specializeLevel\":3,\"completeUpgradeTime\":-1},"
            + "{\"skillId\":\"skchr_chen2_3\",\"unlock\":1,\"state\":0,\"specializeLevel\":3,\"completeUpgradeTime\":-1}],"
            + "\"currentEquip\":\"uniequip_002_chen2\",\"equip\":{\"uniequip_001_chen2\":{\"hide\":0,\"locked\":0,\"level\":1},"
            + "\"uniequip_002_chen2\":{\"hide\":0,\"locked\":0,\"level\":3},\"uniequip_003_chen2\":{\"hide\":0,\"locked\":0,\"level\":3}},"
            + "\"master\":{},\"voiceLan\":\"CN_MANDARIN\",\"charType\":2}";

    /**
     * S3 55 观测到的第二个临时干员模板：char_4119_wanqin（level 80/E2/skin#2/uniequip_001+002/skills/skcom_assist_cost[3]，
     * charType=2）。官方 tempCharList（RNG）会下发完整模板，客户端回传 thirdChar.charId 后按模板入 troop.chars。
     */
    static final String TEMP_CHAR_WANQIN_JSON = "{\"instId\":-1,\"charId\":\"char_4119_wanqin\",\"favorPoint\":200,\"potentialRank\":5,"
            + "\"mainSkillLvl\":7,\"skin\":\"char_4119_wanqin#2\",\"level\":80,\"exp\":0,\"evolvePhase\":2,\"defaultSkillIndex\":0,"
            + "\"gainTime\":-1,\"skills\":[{\"skillId\":\"skcom_assist_cost[3]\",\"unlock\":1,\"state\":0,\"specializeLevel\":3,\"completeUpgradeTime\":-1},"
            + "{\"skillId\":\"skchr_wanqin_2\",\"unlock\":1,\"state\":0,\"specializeLevel\":3,\"completeUpgradeTime\":-1}],"
            + "\"currentEquip\":\"uniequip_002_wanqin\",\"equip\":{\"uniequip_001_wanqin\":{\"hide\":0,\"locked\":0,\"level\":1},"
            + "\"uniequip_002_wanqin\":{\"hide\":0,\"locked\":0,\"level\":3}},"
            + "\"master\":{},\"voiceLan\":\"CN_MANDARIN\",\"charType\":2}";

    /** 已观测临时干员（charType=2）模板：charId → JSON 字符串（chen2 / wanqin）；未观测到 → null（回退 rookie）。 */
    static String tempCharJson(String charId) {
        if ("char_1013_chen2".equals(charId)) {
            return TEMP_CHAR_JSON;
        }
        if ("char_4119_wanqin".equals(charId)) {
            return TEMP_CHAR_WANQIN_JSON;
        }
        return null;
    }

    static void getDailyRecruitList(Ctx c) {
        // 每日招募刷新价（S1 63/65/72 + S3 52/54/56 拟合）：
        //   refresh=1：先扣当前 troop.refreshPrice 的 bag.coin.sandbox_2_gold（旧值 0 则不扣），然后 refreshPrice+=10；
        //   refresh=0：refreshPrice=0（不扣）。
        // 官方 dayPassRecruitRefreshCount=[0,10,20,30]：S3 54 旧 0 → 10（gold 不扣）；56 旧 10 → 扣 10（18→8）、变 20。
        JSONObject cur0 = c.current();
        JSONObject curTroop = cur0 == null ? null : cur0.getJSONObject("troop");
        if (curTroop != null) {
            int oldPrice = curTroop.getIntValue("refreshPrice");
            if (c.i("refresh", 0) == 1) {
                if (oldPrice > 0) {
                    JSONObject bag0 = cur0.getJSONObject("bag");
                    JSONObject coin0 = bag0 == null ? null : bag0.getJSONObject("coin");
                    if (coin0 != null) {
                        int g = coin0.getIntValue("sandbox_2_gold");
                        coin0.put("sandbox_2_gold", Math.max(0, g - oldPrice));
                    }
                }
                int np = oldPrice + 10;
                if (np > 30) {
                    np = 30;
                }
                curTroop.put("refreshPrice", np);
            } else {
                curTroop.put("refreshPrice", 0);
            }
        }
        JSONArray subProf = a();
        for (String s : SUB_PROFESSIONS) {
            subProf.add(s);
        }
        JSONArray temp = a();
        JSONArray rookie = a();
        JSONObject cur = c.current();
        int cnt = 3;
        if (cur != null && cur.getJSONObject("game") != null) {
            cnt = 2 + Math.abs(cur.getJSONObject("game").getIntValue("day") + cur.getJSONObject("game").getIntValue("idx")) % 2;
        }
        for (int i = 0; i < ROOKIE_IDS.length && i < cnt; i++) {
            rookie.add(rookieChar(ROOKIE_IDS[i]));
        }
        c.extras.put("subProfessionList", subProf);
        c.extras.put("tempCharList", temp);
        c.extras.put("rookieCharList", rookie);
        // 官方 getDailyRecruitList：troop.refreshPrice 固定下发（值未变也发，S3 52=0）；
        // 扣费刷新时 bag.coin 整份下发（S3 56 含未变的 dimensioncoin）
        if (curTroop != null) {
            c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop.refreshPrice");
        }
        c.fullMap("template.SANDBOX_V3.sandbox_2.current.bag.coin");
    }

    static JSONObject rookieChar(String charId) {
        JSONObject r = o();
        r.put("instId", -1);
        r.put("charId", charId);
        r.put("favorPoint", 200);
        r.put("potentialRank", 5);
        r.put("mainSkillLvl", 7);
        r.put("skin", charId + "#1");
        r.put("level", 55);
        r.put("exp", 0);
        r.put("evolvePhase", 1);
        r.put("defaultSkillIndex", -1);
        r.put("gainTime", -1);
        r.put("skills", a());
        r.put("currentEquip", null);
        r.put("equip", o());
        r.put("master", o());
        r.put("voiceLan", "CN_MANDARIN");
        return r;
    }

    static void dailyRecruit(Ctx c) {
        JSONObject cur = c.current();
        if (cur == null) {
            return;
        }
        JSONObject troop = ensure(cur, "troop");
        JSONObject chars = ensure(troop, "chars");
        JSONArray currentRecruit = ensureArr(troop, "currentRecruit");
        int maxId = 0;
        for (String k : chars.keySet()) {
            try {
                maxId = Math.max(maxId, Integer.parseInt(k));
            } catch (Exception ignored) {
            }
        }
        List<JSONObject> picks = new ArrayList<>();
        JSONObject own = c.obj("ownChar");
        if (own != null) {
            picks.add(own);
        }
        JSONObject third = c.obj("thirdChar");
        if (third != null) {
            picks.add(third);
        }
        int added = 0;
        String mainDef = mainDefendCharId(c);
        for (JSONObject pick : picks) {
            int instId = pick.getIntValue("charInstId");
            String equip = pick.getString("currentEquip");
            int newId = ++maxId;
            JSONObject entry;
            if (instId > 0) {
                JSONObject src = accountChar(c, instId);
                int ct = 0;
                if (src != null && mainDef != null && mainDef.equals(src.getString("charId"))) {
                    ct = 6;
                }
                entry = buildTroopChar(c, src, newId, equip, ct, false);
            } else {
                // thirdChar（instId=-1，仅 charId/skillIndex/currentEquip）：
                // 1) 账号 troop.chars 中已有该干员 → 用真实数据（charType=0；mainDef 则 6）；
                // 2) 已知临时干员（tempCharList，charType=2：chen2 模板）；3) 其余 rookie（charType=3）。
                String cid = pick.getString("charId");
                JSONObject inTroop = findAccountCharByCharId(c, cid);
                if (inTroop != null) {
                    int ct = (mainDef != null && mainDef.equals(cid)) ? 6 : 0;
                    entry = buildTroopChar(c, inTroop, newId, equip, ct, false);
                } else if (cid != null && tempCharJson(cid) != null) {
                    JSONObject tpl = JSONObject.parseObject(tempCharJson(cid));
                    tpl.put("instId", newId);
                    if (equip != null) {
                        tpl.put("currentEquip", equip);
                    }
                    entry = tpl;
                } else {
                    entry = rookieChar(cid == null ? "char_unknown" : cid);
                    entry.put("instId", newId);
                    if (equip != null) {
                        entry.put("currentEquip", equip);
                    }
                    entry.put("charType", 3);
                }
            }
            chars.put(String.valueOf(newId), entry);
            if (!currentRecruit.contains(newId)) {
                currentRecruit.add(newId);
            }
            // 每日招募同时占一个出战槽（实测 027-03..05 / 051-05..06：slots 追加 {charInstId, skillIndex:0, currentEquip:null}）
            JSONArray slots = ensureArr(troop, "slots");
            JSONObject slot = o();
            slot.put("charInstId", newId);
            slot.put("skillIndex", pick.getIntValue("skillIndex"));
            slot.put("currentEquip", equip);
            slots.add(slot);
            added++;
        }
        if (added > 0) {
            addAch(c, "achieve_3_10", added, true);
        }
        // 官方 dailyRecruit 的 current.troop 只含 {slots, chars, currentRecruit} 三项且整份下发
        // （S3 53/55/57/58、S1 64/66/67/73/74/75；不含 canRecruit/defend/food 等）
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop.chars");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop.slots");
        c.forcePath("template.SANDBOX_V3.sandbox_2.current.troop.currentRecruit");
    }

    static String charId(JSONObject pick) {
        String id = pick.getString("charId");
        return id == null ? "char_unknown" : id;
    }

    // =====================================================================================
    // 结局故事副作用（/story/finishStory → 沙盒主线 avg 收尾）
    // =====================================================================================

    private static volatile JSONObject CACHED_STORY_TABLE;

    static JSONObject loadStoryTable(JSONObject permTable) {
        if (permTable != null && permTable.getJSONObject("__storyTable") != null) {
            return permTable.getJSONObject("__storyTable");
        }
        JSONObject cached = CACHED_STORY_TABLE;
        if (cached != null) {
            return cached;
        }
        String userDir = System.getProperty("user.dir", ".");
        String[] candidates = {
                System.getProperty("sandbox.story.table"),
                userDir + "/data/excel/story_table.json",
                userDir + "/LocalArknights_rootlocation/data/excel/story_table.json",
                userDir + "/../LocalArknights_rootlocation/data/excel/story_table.json",
                "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/excel/story_table.json"
        };
        for (String cand : candidates) {
            if (cand == null || cand.isEmpty()) {
                continue;
            }
            try {
                java.io.File f = new java.io.File(cand);
                if (!f.isFile()) {
                    continue;
                }
                String text = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                JSONObject t = JSONObject.parseObject(text);
                if (t != null) {
                    CACHED_STORY_TABLE = t;
                    return t;
                }
            } catch (Throwable ignored) {
            }
        }
        JSONObject empty = o();
        CACHED_STORY_TABLE = empty;
        return empty;
    }

    /**
     * 沙盒结局故事（Obt/SandboxPerm/sandbox_2/sandbox_2_ending_N）的 sandboxPerm 副作用：
     * <ul>
     *   <li>由 story_table.json[storyId].trigger.key（形如 sandbox_2_mainlineN_avg_baseAvg）解析主线 avg 任务；</li>
     *   <li>pending：mainlineN_avg → state=1,[1,1]；追加下一主线任务 mainlineN_M（同线 sortId+1，state=0,[0,1]）；
     *       并刷新 basenpcline_* 的基地等级进度；</li>
     *   <li>npc.normal.sandbox_2_node_home = [{instId, id:"npc_mainN_M", enable:true, dialog:[1], badge:1,
     *       src:{type:1,id:"mainlineN_M"}}]（官方 ending_1=instId8/npc_main1_6、ending_2=instId14/npc_main2_7）；</li>
     *   <li>pushMessage = [sandboxV3QuestFinish mainlineN_avg, sandboxV3Track type3]；</li>
     *   <li>返回 {"modified": {"quest":{"pending":[...]}, "npc":{"normal":{"sandbox_2_node_home":[...]}}},
     *       "pushMessage":[...]}；不匹配（非沙盒结局/任务缺失）返回 null。</li>
     * </ul>
     * 注：instId 采用"现有 NPC 最大 instId+1（下限 8）"；官方为服务端全局计数器
     * （ending_2 官方 14，本函数在注入 157 状态时给 13）→ 已知近似，lead 约定按规则一致性判定。
     */
    public static JSONObject applyFinishStory(JSONObject userData, String storyId, JSONObject table) {
        if (userData == null || storyId == null || storyId.isEmpty()) {
            return null;
        }
        JSONObject tbl = table != null ? table : SandboxV3Engine.loadTable();
        JSONObject detail = tbl == null ? null : tbl.getJSONObject("detail");
        JSONObject v3 = detail == null ? null : detail.getJSONObject("SANDBOX_V3");
        JSONObject s2Def = v3 == null ? null : v3.getJSONObject("sandbox_2");
        if (s2Def == null) {
            return null;
        }
        // storyId → questId（mainlineN_avg）
        String questId = null;
        JSONObject storyTable = loadStoryTable(table);
        JSONObject story = storyTable == null ? null : storyTable.getJSONObject(storyId);
        JSONObject trig = story == null ? null : story.getJSONObject("trigger");
        String key = trig == null ? null : trig.getString("key");
        if (key != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^sandbox_2_(mainline\\d+_avg)_baseAvg$").matcher(key);
            if (m.find()) {
                questId = m.group(1);
            }
        }
        if (questId == null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("sandbox_2_ending_(\\d+)").matcher(storyId);
            if (m.find()) {
                questId = "mainline" + m.group(1) + "_avg";
            }
        }
        if (questId == null) {
            return null;
        }
        String line = questId.substring(0, questId.indexOf("_avg"));
        JSONObject questData = s2Def.getJSONObject("questData");
        JSONObject avgQ = questData == null ? null : questData.getJSONObject(questId);
        if (avgQ == null) {
            return null;
        }
        int avgSort = avgQ.getIntValue("sortId");
        String nextQuest = null;
        if (questData != null) {
            for (String qid : questData.keySet()) {
                JSONObject q = questData.getJSONObject(qid);
                if (q != null && line.equals(q.getString("questLine")) && q.getIntValue("sortId") == avgSort + 1) {
                    nextQuest = qid;
                    break;
                }
            }
        }
        if (nextQuest == null) {
            return null;
        }
        // 确保状态存在（不改变未涉及字段）
        JSONObject sp = SandboxV3Engine.mergeTemplate(userData);
        JSONObject s2 = sp.getJSONObject("template").getJSONObject("SANDBOX_V3").getJSONObject("sandbox_2");
        if (s2 == null) {
            return null;
        }
        JSONObject quest = ensure(s2, "quest");
        JSONArray pending = ensureArr(quest, "pending");
        JSONObject avgEntry = findQuest(pending, questId);
        if (avgEntry == null) {
            avgEntry = o();
            avgEntry.put("id", questId);
            avgEntry.put("state", 0);
            avgEntry.put("progress", singleProgress(0, 1));
            pending.add(avgEntry);
        }
        avgEntry.put("state", 1);
        avgEntry.put("progress", singleProgress(1, 1));
        if (findQuest(pending, nextQuest) == null) {
            JSONObject nq = o();
            nq.put("id", nextQuest);
            nq.put("state", 0);
            nq.put("progress", singleProgress(0, 1));
            pending.add(nq);
        }
        // 刷新 basenpcline 等级进度 + 升级基地类主线任务进度（与 updateLevelQuests 同口径）
        JSONObject base = ensure(s2, "base");
        int lv = base.getIntValue("level");
        Map<String, Integer> targets = new LinkedHashMap<>();
        targets.put("basenpcline_5", 2);
        targets.put("basenpcline_6", 3);
        targets.put("basenpcline_7", 12);
        targets.put("basenpcline_10", 11);
        targets.put("basenpcline_11", 11);
        targets.put("basenpcline_12", 5);
        targets.put("basenpcline_13", 9);
        targets.put("basenpcline_15", 9);
        targets.put("basenpcline_17", 5);
        targets.put("basenpcline_18", 11);
        for (int i = 0; i < pending.size(); i++) {
            JSONObject q = pending.getJSONObject(i);
            if (q == null) {
                continue;
            }
            String qid = q.getString("id");
            if (targets.containsKey(qid)) {
                int target = targets.get(qid);
                int prog = Math.min(lv, target);
                q.put("progress", singleProgress(prog, target));
                q.put("state", prog >= target ? 1 : 0);
            } else if (qid != null && qid.startsWith("mainline") && qid.endsWith("_4a")) {
                q.put("progress", singleProgress(Math.min(lv, 4), 4));
                q.put("state", lv >= 4 ? 1 : 0);
            }
        }
        // NPC：node_home 放置下一主线 NPC
        JSONObject npcData = s2Def.getJSONObject("npcData");
        // 任务 mainlineN_M 的 NPC id = npc_mainN_M（"mainline" → "main"；如 mainline2_7 → npc_main2_7）
        String npcId = npcIdForQuest(nextQuest);
        JSONObject nd = npcData == null ? null : npcData.getJSONObject(npcId);
        if (nd == null) {
            return null;
        }
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        JSONObject dialogIds = nd.getJSONObject("dialogIds");
        JSONArray dlg = a();
        if (dialogIds != null) {
            if (dialogIds.containsKey("BEFORE")) {
                dlg.add(1);
            }
            if (dialogIds.containsKey("AFTER")) {
                dlg.add(3);
            }
        }
        if (dlg.isEmpty()) {
            dlg.add(1);
        }
        // 官方 instId：ending_1 npc_main1_6=8、ending_2 npc_main2_7=14；未知 NPC 回退 max+1（下限 8）
        Integer knownInst = KNOWN_NPC_INST.get(npcId);
        int inst = knownInst != null ? knownInst : Math.max(8, nextNpcInstId(npcNormal));
        JSONObject entry = o();
        entry.put("instId", inst);
        entry.put("id", npcId);
        entry.put("enable", true);
        entry.put("dialog", dlg);
        entry.put("badge", 1);
        JSONObject src = o();
        src.put("type", 1);
        src.put("id", nextQuest);
        entry.put("src", src);
        JSONArray homeArr = a();
        homeArr.add(entry);
        npcNormal.put("sandbox_2_node_home", homeArr);

        // 返回 modified：官方形状 = {quest:{pending: 全量}, npc:{normal:{sandbox_2_node_home:[...]}}}
        JSONObject modified = o();
        JSONObject qMod = o();
        qMod.put("pending", deepCopyValue(pending));
        modified.put("quest", qMod);
        JSONObject npcMod = o();
        JSONObject normalMod = o();
        normalMod.put("sandbox_2_node_home", deepCopyValue(homeArr));
        npcMod.put("normal", normalMod);
        modified.put("npc", npcMod);

        JSONObject p1 = o();
        p1.put("path", "sandboxV3QuestFinish");
        JSONObject pl1 = o();
        pl1.put("topicId", TOPIC);
        pl1.put("questId", questId);
        p1.put("payload", pl1);
        JSONObject p2 = o();
        p2.put("path", "sandboxV3Track");
        JSONObject pl2 = o();
        pl2.put("topicId", TOPIC);
        pl2.put("trackType", 3);
        pl2.put("extraInfos", a());
        p2.put("payload", pl2);
        JSONArray push = a();
        push.add(p1);
        push.add(p2);

        JSONObject out = o();
        out.put("modified", modified);
        out.put("pushMessage", push);
        return out;
    }
}
