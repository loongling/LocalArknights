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
                    if (setAch(c, id, size, false)) {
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

    static String techRune(String techId) {
        if (techId == null) {
            return null;
        }
        switch (techId) {
            case "sandbox_2_tech_explore_1":
            case "sandbox_2_tech_explore_7":
                return "sandbox_v3_talent_3_lv1";
            case "sandbox_2_tech_explore_2":
            case "sandbox_2_tech_explore_11":
                return "sandbox_v3_talent_4_lv1";
            case "sandbox_2_tech_explore_3":
            case "sandbox_2_tech_explore_13":
                return "sandbox_v3_talent_2_lv1";
            case "sandbox_2_tech_explore_5":
            case "sandbox_2_tech_explore_14":
                return "sandbox_v3_talent_6_lv1";
            case "sandbox_2_tech_explore_6":
            case "sandbox_2_tech_explore_10":
                return "sandbox_v3_talent_5_lv1";
            case "sandbox_2_tech_explore_8":
                return "sandbox_v3_talent_2_lv1";
            case "sandbox_2_tech_explore_9":
            case "sandbox_2_tech_explore_16":
                return "sandbox_v3_talent_7_lv1";
            case "sandbox_2_tech_explore_18":
                return "sandbox_v3_talent_8";
            default:
                return null;
        }
    }

    /** 由 tech.unlock 构造 current.effect（开局效果）。 */
    static JSONObject buildEffect(Ctx c, JSONArray techUnlock) {
        JSONObject e = o();
        JSONArray rune = a();
        List<String> runeSeen = new ArrayList<>();
        int refreshDiscount = 0;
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
                if ("sandbox_2_tech_explore_3".equals(t)) {
                    // 实测 1541 007-01：explore_3 → sandbox_v3_talent_1（基站修复）；覆盖上面映射
                    // （在 017-08 抓包中 rune 为 [3_lv1,4_lv1,talent_1]）
                }
                if ("sandbox_2_tech_resource_1".equals(t) || "sandbox_2_tech_resource_6".equals(t)) {
                    refreshDiscount += 10;
                }
                if ("sandbox_2_tech_resource_2".equals(t)) {
                    stockAdd.put("sandbox_2_good_wood_10", 10);
                    stockAdd.put("sandbox_2_good_stone_10", 10);
                    stockAdd.put("sandbox_2_good_iron_10", 10);
                }
                if ("sandbox_2_tech_initial_21".equals(t)) {
                    initGain.put("sandbox_2_recipe_infrastructure_4", 1);
                    initGain.put("sandbox_2_recipe_infrastructure_5", 1);
                    initGain.put("sandbox_2_recipe_tactical_2", 1);
                }
            }
        }
        e.put("rune", rune);
        e.put("shopRefreshDiscount", refreshDiscount);
        e.put("shopRefreshFree", 0);
        e.put("shopSlotAdd", 0);
        e.put("shopStockAdd", stockAdd);
        e.put("shopDiscountRate", 0);
        e.put("gapGainItem", o());
        e.put("recipeRefreshDiscount", 0);
        e.put("productAdd", o());
        e.put("trapDrop", o());
        e.put("buildReturn", o());
        e.put("taskRefreshAdd", 0);
        e.put("initGainItem", initGain);
        e.put("rookieCharIds", a());
        e.put("sellPrice", o());
        return e;
    }

    /** explore_3 的 rune 实测为 sandbox_v3_talent_1；在 buildEffect 后修正（避免 switch 重复）。 */
    static void fixRunes(Ctx c, JSONObject effect, JSONArray techUnlock) {
        if (techUnlock == null) {
            return;
        }
        JSONArray rune = effect.getJSONArray("rune");
        if (rune == null) {
            return;
        }
        List<String> seen = new ArrayList<>();
        JSONArray out = a();
        for (int i = 0; i < techUnlock.size(); i++) {
            String t = techUnlock.getString(i);
            String r;
            if ("sandbox_2_tech_explore_3".equals(t)) {
                r = "sandbox_v3_talent_1";
            } else if ("sandbox_2_tech_explore_13".equals(t)) {
                r = "sandbox_v3_talent_2_lv1";
            } else {
                r = techRune(t);
            }
            if (r != null && !seen.contains(r)) {
                seen.add(r);
                out.add(r);
            }
        }
        effect.put("rune", out);
    }

    /** 开局 bag：stage.initialItemData + 科技初始物资（explore_5 → 木材10/木板1，实测 036-06/144-01）。 */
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
                } else if ("BUILDING".equals(type) || "TACTICAL".equals(type)) {
                    bag.getJSONObject("trap").put(itemId, bag.getJSONObject("trap").getIntValue(itemId) + cnt);
                } else {
                    bag.getJSONObject("material").put(itemId, bag.getJSONObject("material").getIntValue(itemId) + cnt);
                }
            }
        }
        // 科技初始物资：explore_5（采集增量技术）实测附带 木材10+木板1（见 036-06/144-01）
        if (techUnlock != null && techUnlock.contains("sandbox_2_tech_explore_5")) {
            JSONObject mat = bag.getJSONObject("material");
            mat.put("sandbox_2_wood", mat.getIntValue("sandbox_2_wood") + 10);
            mat.put("sandbox_2_plank", mat.getIntValue("sandbox_2_plank") + 1);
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

    /** 由 state.map.zone[zoneId].defend 生成 current.troop.defend（charInstId → 账号干员 charId）。 */
    static JSONObject defendFromZone(Ctx c, String nodeId) {
        JSONObject defend = o();
        JSONArray mainIds = a();
        JSONArray otherIds = a();
        String zoneId = zoneOf(c, nodeId);
        JSONObject zones = c.s2().getJSONObject("map").getJSONObject("zone");
        JSONObject zone = (zoneId == null || zones == null) ? null : zones.getJSONObject(zoneId);
        JSONObject zdef = zone == null ? null : zone.getJSONObject("defend");
        if (zdef != null) {
            int main = zdef.getIntValue("main");
            String mainChar = main > 0 ? accountCharId(c, main) : null;
            if (mainChar != null) {
                mainIds.add(mainChar);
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
        JSONArray slots = a();
        if (slotData != null) {
            String seedBase = (cur.getJSONObject("game") == null ? "0" : cur.getJSONObject("game").getString("idx"))
                    + ":" + nodeId;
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
        }
        JSONObject shop = o();
        shop.put("shopId", shopId);
        shop.put("slots", slots);
        JSONObject recruit = o();
        recruit.put("show", recruitShow);
        recruit.put("price", recruitShow ? 200 : 0);
        shop.put("recruit", recruit);
        int baseRefresh = 20;
        shop.put("refreshPrice", (int) Math.round(baseRefresh * (1.0 - discount / 100.0)));
        shop.put("sellPrice", o());
        shop.put("showBattleShop", rest);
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

    static String battleShopId(Ctx c, String stageId) {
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
        // 实测反推（抓包）：pdline_6/pdline_9=15，pdline_1=40（其余默认 20）
        if (itemId.endsWith("base_pdline_6") || itemId.endsWith("base_pdline_9")) {
            return 15;
        }
        if (itemId.endsWith("base_pdline_1")) {
            return 40;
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
        // 建设评分 / 下一级升级条件
        base.put("score", computeBaseScore(c));
        base.put("cond", computeCond(c));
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
                // 实测：rate=101 时 2_3=1015，rate=106 时 2_3=1060（官方口径 UNKNOWN，按抓包常量近似）
                int v = (rate == 101) ? 1015 : rate * 10;
                setAch(c, "achieve_2_3", v, pushAch);
            }
        }
        updateLevelQuests(c);
        if (pushGoods) {
            unlockShopGoods(c, true);
        }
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

    static void changeTopic(Ctx c) {
        JSONObject s2 = c.s2();
        if (s2 == null) {
            return;
        }
        String topicId = c.str("topicId", TOPIC);
        if (topicId.isEmpty()) {
            topicId = TOPIC;
        }
        c.state.put("topic", topicId);
        c.state.put("loadTs", now());
        c.extras.put("result", 0);
        // V2（沙洲遗闻）下架：官方 1538 changeTopic 把 template.SANDBOX_V2.sandbox_1 置 null
        // （键仍保留：{"sandbox_1": null}；fresh 模板同形）。V3 已有进度保持不重置。
        JSONObject tpl = ensure(c.state, "template");
        JSONObject v2 = ensure(tpl, "SANDBOX_V2");
        v2.put("sandbox_1", null);
        // 确保 SANDBOX_V3.sandbox_2 模板存在（空账号 → 全量 fresh）；已有进度保持
        JSONObject base = ensure(s2, "base");
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", base.getIntValue("level"));
        summary.put("inCurrent", s2.getJSONObject("current") != null);
        // 其它节点/树：老账号深补齐已由 ensureState 完成；保持简单，不改动进度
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
        // 局号：优先用私有计数器；缺失时由 map.node 推回（1 + 已开始节点数）
        JSONObject mapNode = ensurePath(s2, "map", "node");
        JSONObject meta = meta(c, false);
        int idx;
        if (meta != null && meta.containsKey("nextIdx")) {
            idx = meta.getIntValue("nextIdx");
        } else {
            idx = 1;
            for (String k : mapNode.keySet()) {
                JSONObject n = mapNode.getJSONObject(k);
                if (n != null && n.getIntValue("state") != 0) {
                    idx++;
                }
            }
        }
        JSONObject metaNew = meta(c, true);
        metaNew.put("nextIdx", idx + 1);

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
        game.put("weather", "weather_normal");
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
        // 节点状态：进入 → 1
        JSONObject mn = mapNode.getJSONObject(nodeId);
        if (mn == null) {
            mn = o();
            mapNode.put(nodeId, mn);
        }
        mn.put("state", 1);

        // summary
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", ensure(s2, "base").getIntValue("level"));
        summary.put("inCurrent", true);

        // 成就：图纸数（3_12 += 开局 bag.recipe 数量）
        int recipeCount = cur.getJSONObject("bag").getJSONArray("recipe").size();
        addAch(c, "achieve_3_12", recipeCount, true);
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

        // 开局物品：initGainItem 在 chooseBand 时发放到 bag（实测 145-01）
        JSONObject initGain = effect.getJSONObject("initGainItem");
        JSONObject bag = ensure(cur, "bag");
        if (initGain != null && !initGain.isEmpty()) {
            for (String itemId : initGain.keySet()) {
                bagAdd(c, bag, itemId, initGain.getIntValue(itemId));
            }
            // 实测 145-01：携带初始图纸时同时获得 15 粗制赤金（UNKNOWN 来源，按 initGainItem 非空触发）
            JSONObject coin = ensure(bag, "coin");
            coin.put("sandbox_2_gold", coin.getIntValue("sandbox_2_gold") + 15);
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
    }

    static void applyBandEffect(Ctx c, JSONObject effect, String bandId, int bandLevel) {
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
        // 其它盟约（band_merchant 等）在抓包中未被选择：效果 UNKNOWN（空效果，不阻塞游玩）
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
        troop.put("currentRecruit", a());
        // 商店切到战斗商店（或空）
        String nodeId = cur.getString("nodeId");
        String stageId = stageIdOf(c, nodeId);
        cur.put("shop", emptyShop());
        String battleShopId = battleShopId(c, stageId);
        String battleId = java.util.UUID.randomUUID().toString();
        c.extras.put("battleId", battleId);
        c.extras.put("battleShopId", battleShopId == null ? "" : battleShopId);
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

        // dailyReport：仅当未结束（state=3）时生成
        if (continueDay) {
            JSONObject dr = o();
            dr.put("gainPower", newPower - oldPower);
            dr.put("pros", newPros - oldPros);
            dr.put("aesth", newAesth - oldAesth);
            dr.put("aesthCoin", 0);
            dr.put("weather", game.getString("weather"));
            cur.put("dailyReport", dr);
        } else {
            cur.put("dailyReport", null);
        }

        // 背包（6/6 实测）：bag = prev + statis.gainItem − statis.costItem
        // （recipe/relic 为集合追加；material/coin/trap 为数量增减，净 0 也保留 key）
        JSONObject bag = ensure(cur, "bag");
        int newRecipes = applyBagNet(c, bag, statis.getJSONObject("gainItem"), statis.getJSONObject("costItem"));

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

        // NPC 处理（实测规律）：
        //  - success（通关）→ 删除本节点 NPC（014/013/015/055-01）；
        //  - 未通关但可继续下一天（state=3）→ 对话推进：dialog 去掉第一项（025/051：[1,3]→[3]）；
        //  - 未通关且本局结束（state=6，033-01）→ NPC 保持不动。
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        JSONArray nodeNpcs = npcNormal.getJSONArray(nodeId);
        if (nodeNpcs != null && !nodeNpcs.isEmpty()) {
            if (success) {
                npcNormal.remove(nodeId);
            } else if (continueDay) {
                JSONObject n0 = nodeNpcs.getJSONObject(0);
                JSONArray dialog = n0 == null ? null : n0.getJSONArray("dialog");
                if (dialog != null && dialog.size() > 1) {
                    JSONArray rest = a();
                    for (int i = 1; i < dialog.size(); i++) {
                        rest.add(dialog.get(i));
                    }
                    n0.put("dialog", rest);
                }
                // 只剩最后一个对话（[3]）时保持不动（051-01 实测；通关时才删）
            }
        }

        // 战斗结算相关成就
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
        if (questsDone > 0) {
            addAch(c, "achieve_3_26", questsDone, true);
        }
        if (elite > 0) {
            addAch(c, "achieve_3_8", elite, true);
        }
        if (boss > 0) {
            addAch(c, "achieve_3_9", boss, true);
        }
        // 盟约解锁进度：band_nomadic = 累计击败野兽数（statis.enemyKillByTag.wildanimal）
        JSONObject tag = statis.getJSONObject("enemyKillByTag");
        int wild = tag == null ? 0 : tag.getIntValue("wildanimal");
        if (wild > 0) {
            JSONObject nomadic = ensure(s2, "band").getJSONObject("band_nomadic");
            if (nomadic != null) {
                JSONArray cond = nomadic.getJSONArray("cond");
                if (cond != null && cond.size() >= 2) {
                    int target = cond.getIntValue(1);
                    int v = Math.min(cond.getIntValue(0) + wild, target);
                    cond.set(0, v);
                }
            }
        }
        // 奖章：medal_sandbox_2_05（累计完成关卡内任务数 = achieve_3_26 进度）由 MedalHelper 评估；
        // 官方 battleFinish 即使值未变也强制下发（033-01）→ 这里只标记，Engine 从 helper 后终态取完整 entry 下发。
        c.forceMedal("medal_sandbox_2_05");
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

    /** 应用战斗净收益：bag = prev + gainItem − costItem（6/6 实测）；返回本次新增配方数（用于 3_12）。 */
    static int applyBagNet(Ctx c, JSONObject bag, JSONObject gain, JSONObject cost) {
        JSONArray recipe = ensureArr(bag, "recipe");
        JSONArray relic = ensureArr(bag, "relic");
        JSONObject coin = ensure(bag, "coin");
        JSONObject material = ensure(bag, "material");
        JSONObject trap = ensure(bag, "trap");
        int newRecipes = 0;
        if (gain != null) {
            for (String itemId : gain.keySet()) {
                int cnt = gain.getIntValue(itemId);
                String type = bagType(c, itemId);
                if ("RECIPE".equals(type)) {
                    if (!recipe.contains(itemId)) {
                        recipe.add(itemId);
                        newRecipes++;
                    }
                } else if ("RELIC".equals(type)) {
                    if (!relic.contains(itemId)) {
                        relic.add(itemId);
                    }
                } else if ("COIN".equals(type)) {
                    coin.put(itemId, coin.getIntValue(itemId) + cnt);
                } else if ("BUILDING".equals(type) || "TACTICAL".equals(type) || "BASETACTICAL".equals(type)
                        || "BASEBUILDING".equals(type)) {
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
                } else if ("BUILDING".equals(type) || "TACTICAL".equals(type) || "BASETACTICAL".equals(type)
                        || "BASEBUILDING".equals(type)) {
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
        return newRecipes;
    }

    /** 由 itemSave 重建背包（coin/material/trap 替换；relic/recipe 合并保留）。 */
    static void rebuildBag(Ctx c, JSONObject bag, JSONArray itemSave) {
        JSONObject coin = o();
        JSONObject material = o();
        JSONObject trap = o();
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
                } else if ("BUILDING".equals(type) || "TACTICAL".equals(type) || "BASETACTICAL".equals(type)
                        || "BASEBUILDING".equals(type)) {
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
        int powerScore = 500 * (power / 10);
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
        int normalScore = Math.min(nNormal * 20, 600);
        int eliteScore = nElite * 50;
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
        score.put("scoreFactor", factor);
        score.put("totalScore", totalScore);

        // 奖励
        int ord = nodeOrdinal(nodeId);
        int firstBase;
        if (ord <= 1) {
            firstBase = 500;
        } else if (ord <= 3) {
            firstBase = 2000;
        } else {
            firstBase = 4000;
        }
        JSONArray first = a();
        if (success) {
            JSONObject cur1 = o();
            cur1.put("id", "sandbox_2_currency");
            cur1.put("count", 1500);
            first.add(cur1);
            JSONObject bg = o();
            bg.put("id", "sandbox_2_basegold");
            bg.put("count", firstBase);
            first.add(bg);
        }
        int scoreBasegold = (int) Math.floor(totalScore * 0.6 + 1e-9);
        int techPoint = totalScore / 500;
        int scoreCurrency = (int) Math.floor(totalScore * 0.15);
        JSONArray scoreRewards = a();
        JSONObject r1 = o();
        r1.put("id", "sandbox_2_basegold");
        r1.put("count", scoreBasegold);
        scoreRewards.add(r1);
        JSONObject r2 = o();
        r2.put("id", "sandbox_2_techPoint");
        r2.put("count", techPoint);
        scoreRewards.add(r2);
        JSONObject r3 = o();
        r3.put("id", "sandbox_2_currency");
        r3.put("count", scoreCurrency);
        scoreRewards.add(r3);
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
        JSONObject npcNormal = ensurePath(s2, "npc", "normal");
        if (success) {
            JSONObject mn = mapNode.getJSONObject(nodeId);
            if (mn == null) {
                mn = o();
                mapNode.put(nodeId, mn);
            }
            mn.put("state", 2);
            // 成功通过节点 → 解锁下一节点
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
            }
        }

        // 结算成就：建设值/美观度/繁荣度增量
        addAch(c, "achieve_3_13", power, false);
        addAch(c, "achieve_3_14", game.getIntValue("aesth"), false);
        addAch(c, "achieve_3_15", game.getIntValue("pros"), false);

        // 统一派生：base.score / cond / 2_1..2_7 / basenpcline 等级进度 / 商店解锁（会推送 goods）
        // 注意：官方推送顺序为：goods → quest → track → music
        recomputeBaseDerived(c, true, false);

        // 货币/资源结算：sandbox 自己的 inventory.coin.sandbox_2_basegold（不是 userData.inventory）
        JSONObject sInvCoin = ensurePath(s2, "inventory", "coin");
        int addBasegold = (success ? firstBase : 0) + scoreBasegold;
        sInvCoin.put("sandbox_2_basegold", sInvCoin.getIntValue("sandbox_2_basegold") + addBasegold);
        // 跨模块：tshop.sandbox_2.coin（任务验收单 currency 奖励累计）
        addTshop(c, (success ? 1500 : 0) + scoreCurrency);
        JSONObject tech = ensure(s2, "tech");
        tech.put("token", tech.getIntValue("token") + techPoint);
        setAch(c, "achieve_2_14", tech.getJSONArray("unlock") == null ? 0 : tech.getJSONArray("unlock").size(), false);

        // 音乐解锁：通关 RA-1 → music_3；通关 RA-5 → music_5
        List<String> musicPushed = new ArrayList<>();
        if (success && "sandbox_2_node_01".equals(nodeId)) {
            addMusic(c, "music_sandbox_v3_3");
            musicPushed.add("music_sandbox_v3_3");
        }
        if (success && "sandbox_2_node_05".equals(nodeId)) {
            addMusic(c, "music_sandbox_v3_5");
            musicPushed.add("music_sandbox_v3_5");
        }

        // 收尾：current = null，summary.inCurrent = false，baseLv
        s2.put("current", null);
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", ensure(s2, "base").getIntValue("level"));
        summary.put("inCurrent", false);

        // 推送（按官方顺序）：QuestFinish + Track(3) [+ QuestLineStart] + Track(2 music)
        for (int i = 0; i < questPushes.size(); i++) {
            c.pushQuestFinish(questPushes.get(i));
            int tc = trackCounts.size() > i ? trackCounts.get(i) : 0;
            for (int t = 0; t < tc; t++) {
                c.pushTrack(3, null);
            }
        }
        if (success && "sandbox_2_node_01".equals(nodeId)) {
            c.pushQuestLine("sandboxV3QuestLineStart", "mainline1");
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
        // 基地建筑/设施类 → inventory.trap；其余按类型
        JSONObject trap = ensure(inv, "trap");
        trap.put(itemId, trap.getIntValue(itemId) + count);
        JSONArray items = a();
        JSONObject it = o();
        it.put("id", itemId);
        it.put("count", count);
        items.add(it);
        c.extras.put("items", items);
        addAch(c, "achieve_2_10", totalCost, true);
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
        // 基地等级派生：score/cond/成就/basenpc/商店解锁
        recomputeBaseDerived(c, true, false);
        // 基地等级 → mainline1_4a 完成推送；升到 4 级同时出现 mainline1_avg（第一幕收尾对话）
        JSONObject quest = ensure(s2, "quest");
        JSONArray pending = quest.getJSONArray("pending");
        JSONObject q4a = findQuest(pending, "mainline1_4a");
        boolean completed4a = false;
        if (q4a != null && q4a.getIntValue("state") == 1) {
            // 本次升级刚好达到 4 级
            if (base.getIntValue("level") == 4) {
                completed4a = true;
            }
        }
        if (base.getIntValue("level") == 4) {
            appendQuest(pending, "mainline1_avg", 0, 0, 1);
        }
        JSONObject summary = ensurePath(c.state, "summary", "SANDBOX_V3", "sandbox_2");
        summary.put("baseLv", base.getIntValue("level"));
        // 奖章 03（base.level / 5）由 MedalHelper 评估并进 modified（官方 homeUpgrade 下发 03）
        c.extras.put("items", items);
        if (completed4a) {
            c.pushQuestFinish("mainline1_4a");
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
                } else if (type == 2 || type == 3) {
                    // 拆除/移动：UNKNOWN（抓包未出现）；保守忽略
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
            if (c9 >= 4) {
                rate.put("sandbox_2_basegold", 106);
            } else if (rate.getIntValue("sandbox_2_basegold") <= 0) {
                rate.put("sandbox_2_basegold", 101);
            }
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

    // ---------- productionRefresh / productionHarvest ----------

    static void productionRefresh(Ctx c) {
        JSONObject s2 = c.s2();
        JSONObject base = ensure(s2, "base");
        JSONObject prod = ensure(base, "production");
        prod.put("refreshTs", now());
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
        long harvestTs = prod.getLongValue("harvestTs");
        JSONObject rate = ensure(prod, "rate");
        int r = rate.getIntValue("sandbox_2_basegold");
        long elapsed = Math.max(0, ts - harvestTs);
        int amount = (int) (elapsed * r / 3600L);
        // 至少 1？官方按累计时间计算；这里保留 0 的情况
        JSONObject inv = ensurePath(s2, "inventory");
        JSONObject coin = ensure(inv, "coin");
        coin.put("sandbox_2_basegold", coin.getIntValue("sandbox_2_basegold") + amount);
        // 实测 harvestTs = floor(now/600)*600（10 分钟边界；4/4）
        prod.put("harvestTs", (ts / 600L) * 600L);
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
    }

    // ---------- changeDefend ----------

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
        JSONObject def = ensure(zone, "defend");
        int added = 0;
        if (operate == 0) {
            int main = -1;
            if (chars != null && !chars.isEmpty()) {
                main = chars.getIntValue(0);
            }
            def.put("main", main);
        } else {
            JSONArray sub = ensureArr(def, "sub");
            if (chars != null) {
                for (int i = 0; i < chars.size(); i++) {
                    int instId = chars.getIntValue(i);
                    if (!sub.contains(instId)) {
                        sub.add(instId);
                        added++;
                    }
                }
            }
        }
        // 成就 2_11 = 各区域 sub 干员防守评分之和（grade 查 defendScoreData）
        if (added > 0) {
            int total = 0;
            JSONObject zones = s2.getJSONObject("map").getJSONObject("zone");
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
        cur.put("event", buildEvent(c));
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
        if (event != null) {
            JSONObject cr = event.getJSONObject("choiceReward");
            if (cr != null && choiceId != null) {
                JSONArray rw = cr.getJSONArray(choiceId);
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
            }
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
    }

    // ---------- getDailyRecruitList / dailyRecruit ----------

    static final String[] ROOKIE_IDS = {"char_504_rguard", "char_505_rcast", "char_506_rmedic", "char_507_rsnipe"};
    static final String[] SUB_PROFESSIONS = {"tactician", "chain", "closerange", "phalanx", "ritualist", "ringhealer", "stalker", "fastshot"};

    static void getDailyRecruitList(Ctx c) {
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
                // 干员不在账号中（如 rookie：instId=-1 + charId 等字段）
                JSONObject src = o();
                src.put("charId", pick.getString("charId"));
                src.put("favorPoint", pick.getIntValue("favorPoint"));
                src.put("potentialRank", pick.getIntValue("potentialRank"));
                src.put("mainSkillLvl", pick.getIntValue("mainSkillLvl"));
                src.put("skin", charId(pick) + "#1");
                src.put("level", pick.getIntValue("level"));
                src.put("exp", pick.getIntValue("exp"));
                src.put("evolvePhase", pick.getIntValue("evolvePhase"));
                src.put("defaultSkillIndex", pick.getIntValue("defaultSkillIndex"));
                src.put("gainTime", pick.getIntValue("gainTime"));
                src.put("skills", pick.getJSONArray("skills") == null ? a() : pick.getJSONArray("skills"));
                src.put("voiceLan", "CN_MANDARIN");
                src.put("equip", pick.getJSONObject("equip") == null ? o() : pick.getJSONObject("equip"));
                entry = buildTroopChar(c, src, newId, equip, 0, true);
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
    }

    static String charId(JSONObject pick) {
        String id = pick.getString("charId");
        return id == null ? "char_unknown" : id;
    }
}
