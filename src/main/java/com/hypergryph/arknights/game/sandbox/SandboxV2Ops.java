package com.hypergryph.arknights.game.sandbox;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.TEMPLATE;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.TOPIC;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.asArray;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.asInt;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.asObject;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.asString;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.deepCopy;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.deepCopyValue;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.dig;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.jsonText;
import static com.hypergryph.arknights.game.sandbox.SandboxV2Engine.now;

/**
 * 生息演算 V2「沙洲遗闻」10 端点业务实现（{@link SandboxV2Engine#apply} 调用）。
 *
 * <p>数据来源：{@code sandbox_perm_table.json} 的 {@code detail.SANDBOX_V2.sandbox_1}
 * （craftItemData / itemTrapData / rewardConfigData / eventData / eventSceneData / eventChoiceData /
 * rushEnemyData / basicConst / stageData / baseUpdate / drinkMatData / tutorialData）+
 * {@code data/sandbox/sandboxV2_tutorial.json}（教学局初始态/关卡布局/剧本参数，官方 S2 16 步抓包提取）。
 *
 * <p>官方 16 步回放（S2）逐条对照的近似/固定项（详见 work/tmp/sandbox2/v2/report.md）：
 * <ul>
 *   <li>{@code battleStart.battleId}：随机 UUID（官方 uuid v1，每次不同）；</li>
 *   <li>{@code battleFinish.randomRewards}：官方由客户端加密 {@code data} 结算/随机决定，无法从请求还原；
 *       教学局按抓包固定（普通战斗 gold×2；敌袭战 gold×40 + beef×2）；</li>
 *   <li>{@code eventChoice} 奖励：官方随机（55–65 赤金）；教学奇遇按抓包固定 59；</li>
 *   <li>{@code extract} 的 food 折算：抓包无 food 样本，近似按每份 60 饮料；</li>
 *   <li>{@code battleFinish} 的支援道具消耗：抓包仅 1 例（constructItems tactical_16=2 → 库存 3→2），
 *       按「消耗 = n - floor(n*withdrawRatio/100)」（90% 撤离返还）近似；</li>
 *   <li>狩猎关 {@code actionKill}：排除 killedEnemies 中第 3 位=1 的非狩猎目标（教学关观察）。</li>
 * </ul>
 */
final class SandboxV2Ops {
    private SandboxV2Ops() {
    }

    static final class Ctx {
        final JSONObject userData;
        JSONObject sp;
        JSONObject state;
        final JSONObject body;
        final JSONObject table;
        final JSONObject tutorial;
        final JSONObject extras = new JSONObject(true);
        JSONArray push;
        boolean fullState;
        final List<String> medalChanged = new ArrayList<>();

        Ctx(JSONObject userData, JSONObject sp, JSONObject state, JSONObject body,
            JSONObject table, JSONObject tutorial) {
            this.userData = userData;
            this.sp = sp;
            this.state = state;
            this.body = body;
            this.table = table;
            this.tutorial = tutorial;
        }
    }

    static void dispatch(Ctx c, String ep) {
        switch (ep) {
            case "createGame":
                createGame(c);
                break;
            case "guideLoad":
                guideLoad(c);
                break;
            case "battleStart":
                battleStart(c);
                break;
            case "battleFinish":
                battleFinish(c);
                break;
            case "extract":
                extract(c);
                break;
            case "nextDay":
                nextDay(c);
                break;
            case "build":
                build(c);
                break;
            case "homeBuildSave":
                homeBuildSave(c);
                break;
            case "eventChoice":
                eventChoice(c);
                break;
            case "settleGame":
                settleGame(c);
                break;
            default:
                break;
        }
    }

    // =====================================================================================
    // createGame
    // =====================================================================================

    /**
     * 开启教学局：以 {@code tutorial.state}（官方 createGame 后的运行态）为模板，
     * 保留账号已有图鉴/成就（collect），叠加 createGame 固定图鉴音乐、派生成就（baseLv=1）、
     * 时间戳（status.ts / archive.loadTs = now）。
     */
    static void createGame(Ctx c) {
        JSONObject tState = c.tutorial == null ? null : asObject(c.tutorial.get("state"));
        JSONObject before = c.state;
        JSONObject newState;
        if (tState != null) {
            newState = deepCopy(tState);
            JSONObject fresh = SandboxV2Engine.freshState();
            JSONObject freshCollect = asObject(fresh.get("collect"));
            JSONObject prevCollect = before == null ? null : asObject(before.get("collect"));
            JSONObject collect = prevCollect != null ? deepCopy(prevCollect) : deepCopy(freshCollect);
            collect = normalizeCollect(collect, freshCollect);
            newState.put("collect", collect);
        } else {
            // 兜底（tutorial 配置缺失）：fresh + 基础初始化，保证不 NPE
            newState = SandboxV2Engine.freshState();
            JSONObject game = obj(obj(newState, "main"), "game");
            game.put("day", 1);
            game.put("ap", 2);
            game.put("maxAp", 2);
        }
        long ts = now();
        JSONObject status = obj(newState, "status");
        status.put("state", 1);
        status.put("ts", ts);
        status.put("isGuide", true);
        JSONObject archive = obj(newState, "archive");
        archive.put("loadTs", ts);
        JSONArray createMusic = tutArr(c, "createMusic");
        if (createMusic != null) {
            for (Object m : createMusic) {
                addMusic(newState, String.valueOf(m));
            }
        }
        refreshDerivedAchievements(c, newState);
        setState(c, newState);
        // pushMessage：教学开局固定 5 条（track6 配方 / track9 / 区域解锁 / 2 首音乐）
        JSONArray createPush = tutArr(c, "createPush");
        if (createPush != null) {
            c.push = cpArr(createPush);
        }
    }

    /** 保证 collect 基本结构（complete/pending/achievement/music）存在；缺失用 fresh 补齐。 */
    private static JSONObject normalizeCollect(JSONObject collect, JSONObject fresh) {
        if (collect == null) {
            return fresh == null ? new JSONObject(true) : deepCopy(fresh);
        }
        JSONObject freshComplete = fresh == null ? null : asObject(fresh.get("complete"));
        JSONObject freshPending = fresh == null ? null : asObject(fresh.get("pending"));
        JSONObject complete = asObject(collect.get("complete"));
        if (complete == null) {
            complete = freshComplete == null ? new JSONObject(true) : deepCopy(freshComplete);
            collect.put("complete", complete);
        } else {
            if (!complete.containsKey("music")) {
                JSONArray m = freshComplete == null ? null : asArray(freshComplete.get("music"));
                complete.put("music", m == null ? new JSONArray() : cpArr(m));
            }
            if (!complete.containsKey("achievement")) {
                JSONArray a = freshComplete == null ? null : asArray(freshComplete.get("achievement"));
                complete.put("achievement", a == null ? new JSONArray() : cpArr(a));
            }
            if (!complete.containsKey("quest")) {
                complete.put("quest", new JSONArray());
            }
        }
        JSONObject pending = asObject(collect.get("pending"));
        if (pending == null) {
            pending = freshPending == null ? new JSONObject(true) : deepCopy(freshPending);
            collect.put("pending", pending);
        } else if (!pending.containsKey("achievement")) {
            JSONObject a = freshPending == null ? null : asObject(freshPending.get("achievement"));
            pending.put("achievement", a == null ? new JSONObject(true) : deepCopy(a));
        }
        return collect;
    }

    // =====================================================================================
    // guideLoad
    // =====================================================================================

    /**
     * 官方 guideLoad：每次返回 17 个顶层键全量 + collect.pending.achievement 的 35 项固定子集（非 diff）。
     * 副作用：第 2 日起若尚无后舍 NPC（npc_market_zumama，key="null"）则补建（官方 step15 观察）。
     */
    static void guideLoad(Ctx c) {
        if (c.state == null) {
            return;
        }
        ensureMarketNpc(c);
        c.fullState = true;
    }

    /** guideLoad 的 state 投影：17 键全量 + collect 子集（顺序按官方 delta）。 */
    static JSONObject fullStateProjection(Ctx c) {
        JSONObject state = c.state;
        JSONObject out = new JSONObject(true);
        String[] keys = {"status", "base", "main", "buff", "riftInfo", "quest", "mission", "troop",
                "cook", "build", "bag", "tech", "bank", "supply", "shop", "collect", "challenge", "racing"};
        for (String k : keys) {
            if ("collect".equals(k)) {
                out.put(k, guideCollect(c));
            } else {
                out.put(k, deepCopyValue(state.get(k)));
            }
        }
        return out;
    }

    private static JSONObject guideCollect(Ctx c) {
        JSONObject out = new JSONObject(true);
        JSONObject pending = new JSONObject(true);
        JSONObject ach = new JSONObject(true);
        JSONObject allAch = asObject(dig(c.state, "collect", "pending", "achievement"));
        JSONArray ids = tutArr(c, "guideAchievements");
        if (allAch != null) {
            if (ids != null) {
                Set<String> want = new HashSet<>();
                for (Object o : ids) {
                    want.add(String.valueOf(o));
                }
                // 按状态里的成就顺序过滤（与官方下发顺序一致）
                for (String id : allAch.keySet()) {
                    if (want.contains(id)) {
                        ach.put(id, deepCopyValue(allAch.get(id)));
                    }
                }
            } else {
                for (String id : allAch.keySet()) {
                    ach.put(id, deepCopyValue(allAch.get(id)));
                }
            }
        }
        pending.put("achievement", ach);
        out.put("pending", pending);
        return out;
    }

    // =====================================================================================
    // battleStart
    // =====================================================================================

    /**
     * 进入战斗：AP 扣 stageData.actionCost（敌袭用 actionCostEnemyRush）；stage.state=0→1；
     * 教学关卡挂 NPC；usedChar 追加小队干员；饮料扣 drinkCostOnce × 编队档位
     * （空队 emptySquadDrinkCost / 人数≤miniSquadCharCapacity 用 miniSquadDrinkCost / 否则 normalSquadDrinkCost）；
     * 教学敌袭战（驻扎地）开启全局 rune；节点音乐入图鉴；教程任务推进。
     */
    static void battleStart(Ctx c) {
        JSONObject state = c.state;
        JSONObject body = c.body;
        String nodeId = asString(body.get("nodeId"), "");
        int squadIdx = asInt(body.get("squadIdx"), 0);
        boolean enemyRush = isEnemyRush(c, nodeId);

        c.extras.put("battleId", UUID.randomUUID().toString());
        c.extras.put("isEnemyRush", enemyRush);
        c.extras.put("shinyAnimals", new JSONObject(true));
        c.extras.put("shinyUniEnemy", new JSONArray());
        c.extras.put("lureInsect", new JSONArray());
        c.extras.put("extraRunes", new JSONArray());

        JSONObject main = obj(state, "main");
        JSONObject mapNodeMap = asObject(main.get("map"));
        JSONObject mapNodes = mapNodeMap == null ? null : asObject(mapNodeMap.get("node"));
        JSONObject stageRoot = asObject(main.get("stage"));
        JSONObject stageNodes = stageRoot == null ? null : asObject(stageRoot.get("node"));
        JSONObject mapNode = mapNodes == null ? null : asObject(mapNodes.get(nodeId));
        JSONObject stage = stageNodes == null ? null : asObject(stageNodes.get(nodeId));
        if (mapNode == null || stage == null) {
            return; // 非法节点：不改状态（仍返回结构化附加字段）
        }
        String stageId = asString(stage.get("id"), asString(mapNode.get("stageId"), ""));
        JSONObject t = v2t(c);

        // AP 消耗
        int cost = 1;
        JSONObject stageData = asObject(asObject(t.get("stageData")) == null ? null
                : asObject(t.get("stageData")).get(stageId));
        if (stageData != null) {
            int ac = asInt(stageData.get("actionCost"), 1);
            int arc = asInt(stageData.get("actionCostEnemyRush"), ac);
            cost = enemyRush ? (arc > 0 ? arc : ac) : (ac > 0 ? ac : 1);
        }
        JSONObject game = obj(main, "game");
        game.put("ap", Math.max(0, asInt(game.get("ap"), 0) - cost));

        // 关卡进入战斗
        stage.put("state", 1);

        // 教学关 NPC（battleStart 挂上，battleFinish 删除）
        JSONObject npcs = asObject(tutObj(c, "tutorialNpcs"));
        JSONObject npcCfg = npcs == null ? null : asObject(npcs.get(nodeId));
        if (npcCfg != null) {
            JSONObject npc = new JSONObject(true);
            npc.put("instId", asInt(npcCfg.get("instId"), 0));
            npc.put("id", asString(npcCfg.get("npcId"), ""));
            npc.put("type", 0);
            npc.put("enable", true);
            npc.put("day", -1);
            JSONObject dialog = new JSONObject(true);
            dialog.put("1", new JSONObject(true));
            npc.put("dialog", dialog);
            npc.put("badge", 0);
            JSONObject src = new JSONObject(true);
            src.put("type", 1);
            src.put("id", asString(npcCfg.get("questId"), ""));
            npc.put("src", src);
            JSONArray arr = new JSONArray();
            arr.add(npc);
            JSONObject npcRoot = obj(main, "npc");
            JSONObject npcNodes = obj(npcRoot, "node");
            npcNodes.put(nodeId, arr);
        }

        // 上阵干员追加（去重）
        JSONObject troop = obj(state, "troop");
        JSONArray used = arr(troop, "usedChar");
        JSONArray squads = asArray(troop.get("squad"));
        JSONObject squad = squads != null && squadIdx >= 0 && squadIdx < squads.size()
                ? asObject(squads.get(squadIdx)) : null;
        JSONArray slots = squad == null ? null : asArray(squad.get("slots"));
        int size = slots == null ? 0 : slots.size();
        if (slots != null) {
            for (int i = 0; i < slots.size(); i++) {
                JSONObject sl = asObject(slots.get(i));
                if (sl == null) {
                    continue;
                }
                int cid = asInt(sl.get("charInstId"), -1);
                if (cid > 0 && !used.contains(cid)) {
                    used.add(cid);
                }
            }
        }

        // 能量饮料消耗
        JSONObject basic = asObject(t.get("basicConst"));
        int drinkOnce = basic == null ? 60 : asInt(basic.get("drinkCostOnce"), 60);
        int miniCap = basic == null ? 6 : asInt(basic.get("miniSquadCharCapacity"), 6);
        int miniCost = basic == null ? 2 : asInt(basic.get("miniSquadDrinkCost"), 2);
        int normalCost = basic == null ? 3 : asInt(basic.get("normalSquadDrinkCost"), 3);
        int emptyCost = basic == null ? 2 : asInt(basic.get("emptySquadDrinkCost"), 2);
        int per = size <= 0 ? emptyCost : (size <= miniCap ? miniCost : normalCost);
        JSONObject cook = obj(state, "cook");
        cook.put("drink", Math.max(0, asInt(cook.get("drink"), 0) - drinkOnce * per));

        // 教学敌袭战（驻扎地）：开启全局教程 rune（runeDatas.sandbox_1_tutorial "用于新手局播教程"）
        String mapId = asString(game.get("mapId"), "");
        if (enemyRush && "sandbox_1_tutorial".equals(mapId)) {
            JSONObject rune = obj(obj(state, "buff"), "rune");
            JSONArray global = new JSONArray();
            global.add("sandbox_1_tutorial");
            rune.put("global", global);
        }

        // 节点音乐入图鉴 + pushMessage track11
        JSONObject nodeMusic = asObject(tutObj(c, "nodeMusic"));
        String music = nodeMusic == null ? null : asString(nodeMusic.get(nodeId), null);
        if (music != null && addMusic(state, music)) {
            pushMusic(c, music);
        }

        advanceQuest(c);
    }

    // =====================================================================================
    // battleFinish
    // =====================================================================================

    /**
     * 战斗结算（请求无 nodeId：取 stage.node 中 state==1 的进行中关卡）：
     * <ul>
     *   <li>常规关：map.node/stage.state → 2，view=exploredMap；敌袭战（驻扎地）不改 state；</li>
     *   <li>资源关：entityStatus → collect（isDead 时 count[0]=0）；actionKill=[]；</li>
     *   <li>狩猎关：entityDroppedThisLevel 扣减 hunt 剩余；actionKill=狩猎击杀；</li>
     *   <li>驻扎地：placedItems → building（hpRatio≤0 移除，否则更新血量）；</li>
     *   <li>奖励：资源采集量（collect 减少量，含被摧毁实体全额）+ entityDropped 中非 collect 实体/敌人；
     *       randomRewards 教学局固定；</li>
     *   <li>支援道具 constructItems 扣减 build.tactical；敌袭清理 + enemyRushCount=[击杀,总数] + rune 清空；</li>
     *   <li>教学：完成 sandbox_1_36 后生成 er_1 敌袭；解锁相邻 depth+1 节点（含关卡布局/奇遇节点）；</li>
     *   <li>dexNav：该关敌人图鉴新增；教程任务推进。</li>
     * </ul>
     */
    static void battleFinish(Ctx c) {
        JSONObject state = c.state;
        JSONObject body = c.body;
        JSONObject sv = asObject(body.get("sandboxV2Data"));
        if (sv == null) {
            sv = new JSONObject(true);
        }
        c.extras.put("success", true);
        c.extras.put("rewards", new JSONArray());
        c.extras.put("randomRewards", new JSONArray());
        c.extras.put("costItems", new JSONArray());
        c.extras.put("isEnemyRush", false);
        c.extras.put("enemyRushCount", new JSONArray());

        String nodeId = activeStageKey(c);
        if (nodeId == null) {
            return;
        }
        JSONObject main = obj(state, "main");
        JSONObject mapNodeMap = asObject(main.get("map"));
        JSONObject mapNodes = mapNodeMap == null ? null : asObject(mapNodeMap.get("node"));
        JSONObject stageRoot = asObject(main.get("stage"));
        JSONObject stageNodes = stageRoot == null ? null : asObject(stageRoot.get("node"));
        JSONObject mapNode = mapNodes == null ? null : asObject(mapNodes.get(nodeId));
        JSONObject stage = stageNodes == null ? null : asObject(stageNodes.get(nodeId));
        if (mapNode == null || stage == null) {
            return;
        }
        String stageId = asString(stage.get("id"), asString(mapNode.get("stageId"), ""));
        boolean enemyRush = isEnemyRush(c, nodeId);
        c.extras.put("isEnemyRush", enemyRush);
        JSONObject t = v2t(c);

        // 1) 节点/关卡状态
        if (!enemyRush) {
            stage.put("state", 2);
            mapNode.put("state", 2);
        }
        Object explored = sv.get("exploredMap");
        if (explored instanceof String) {
            stage.put("view", explored);
        }

        // 2) 实体状态 → collect / hunt / building
        JSONArray entityStatus = asArray(sv.get("entityStatus"));
        JSONArray killed = asArray(sv.get("killedEnemies"));
        JSONArray hunt = asArray(stage.get("hunt"));
        JSONArray collect = asArray(stage.get("collect"));
        if (collect != null) {
            applyEntityStatus(stage, entityStatus);
            stage.put("actionKill", new JSONArray());
        } else if (hunt != null) {
            applyHuntDrops(stage, asObject(sv.get("entityDroppedThisLevel")));
            stage.put("actionKill", filterHuntKills(killed));
        }
        if (stage.containsKey("building")) {
            applyPlacedItems(stage, asArray(sv.get("placedItems")));
        }

        // 3) 清除战斗 NPC
        JSONObject npcRoot = asObject(main.get("npc"));
        JSONObject npcNodes = npcRoot == null ? null : asObject(npcRoot.get("node"));
        if (npcNodes != null && npcNodes.containsKey(nodeId)) {
            npcNodes.remove(nodeId);
        }

        // 4) 奖励（资源采集 + 敌人掉落）+ 随机奖励
        JSONArray rewards = computeRewards(c, stage, sv);
        for (int i = 0; i < rewards.size(); i++) {
            JSONObject r = asObject(rewards.get(i));
            if (r != null) {
                addItem(c, state, asString(r.get("id"), ""), asInt(r.get("count"), 0));
            }
        }
        JSONArray randomRewards = computeRandomRewards(c, enemyRush);
        for (int i = 0; i < randomRewards.size(); i++) {
            JSONObject r = asObject(randomRewards.get(i));
            if (r != null) {
                addItem(c, state, asString(r.get("id"), ""), asInt(r.get("count"), 0));
            }
        }

        // 5) 支援道具消耗（constructItems）
        applyConstructItems(c, state, sv, t);

        // 6) 图鉴：该关新遇敌人（需在敌袭清理前取 groupKey）
        updateDexNav(c, state, stageId, enemyRush, sv, stage);

        // 7) 敌袭：计数 + 清理 + rune 清空
        JSONObject rushEnemies = asObject(sv.get("rushEnemies"));
        if (enemyRush) {
            int first = 0;
            int total = 0;
            JSONObject enemy = asObject(main.get("enemy"));
            JSONObject erMap = enemy == null ? null : asObject(enemy.get("enemyRush"));
            if (rushEnemies != null) {
                for (String g : rushEnemies.keySet()) {
                    JSONArray vals = asArray(rushEnemies.get(g));
                    if (vals != null) {
                        for (Object v : vals) {
                            first += asInt(v, 0);
                        }
                    }
                    JSONObject entry = erMap == null ? null : asObject(erMap.get(g));
                    JSONArray enemies = entry == null ? null : asArray(entry.get("enemy"));
                    if (enemies != null) {
                        for (Object e : enemies) {
                            JSONArray pair = asArray(e);
                            if (pair != null && pair.size() > 0) {
                                total += asInt(pair.get(0), 0);
                            }
                        }
                    }
                }
            }
            JSONArray cnt = new JSONArray();
            cnt.add(first);
            cnt.add(total);
            c.extras.put("enemyRushCount", cnt);
            if (erMap != null && rushEnemies != null) {
                for (String g : rushEnemies.keySet()) {
                    erMap.remove(g);
                }
            }
            JSONObject rune = asObject(dig(state, "buff", "rune"));
            if (rune != null) {
                rune.put("global", new JSONArray());
            }
        }

        // 8) 教学敌袭生成（完成 n9985/sandbox_1_36 后出 er_1：path [nF6AB, n3839], day 1）
        JSONObject rushSpawn = tutObj(c, "rushSpawn");
        if (rushSpawn != null && stageId.equals(asString(rushSpawn.get("stageId"), ""))) {
            JSONObject enemy = obj(main, "enemy");
            JSONObject er = obj(enemy, "enemyRush");
            String key = asString(rushSpawn.get("entryKey"), "er_1");
            JSONObject entry = asObject(rushSpawn.get("entry"));
            if (entry != null && !er.containsKey(key)) {
                er.put(key, deepCopy(entry));
            }
        }

        // 9) 解锁下一节点（相邻且 depth+1 的未解锁节点）
        unlockNextNodes(c, nodeId);

        // 10) 教程任务推进
        advanceQuest(c);

        c.extras.put("rewards", rewards);
        c.extras.put("randomRewards", randomRewards);
    }

    /** 进行中的关卡：stage.node 中 state==1 的节点（battleStart 置 1）；无返回 null。 */
    private static String activeStageKey(Ctx c) {
        JSONObject stageNodes = asObject(dig(c.state, "main", "stage", "node"));
        if (stageNodes == null) {
            return null;
        }
        for (String k : stageNodes.keySet()) {
            JSONObject st = asObject(stageNodes.get(k));
            if (st != null && asInt(st.get("state"), 0) == 1) {
                return k;
            }
        }
        return null;
    }

    /** 资源关：entityStatus → collect 实体状态（isDead 时 count[0]=0；保留 count[1] 总量）。 */
    private static void applyEntityStatus(JSONObject stage, JSONArray entityStatus) {
        JSONArray collect = asArray(stage.get("collect"));
        if (collect == null || entityStatus == null) {
            return;
        }
        for (Object eo : entityStatus) {
            JSONObject e = asObject(eo);
            if (e == null) {
                continue;
            }
            JSONObject key = asObject(e.get("key"));
            JSONObject val = asObject(e.get("value"));
            if (key == null || val == null) {
                continue;
            }
            String entityId = asString(key.get("entityId"), "");
            JSONObject pos = asObject(key.get("position"));
            int row = pos == null ? -1 : asInt(pos.get("row"), -1);
            int col = pos == null ? -1 : asInt(pos.get("col"), -1);
            int idx = findCollect(collect, entityId, row, col);
            if (idx < 0) {
                continue;
            }
            JSONObject ce = asObject(collect.get(idx));
            if (ce == null) {
                continue;
            }
            boolean dead = asInt(val.get("isDead"), 0) != 0;
            JSONArray oldCnt = asArray(ce.get("count"));
            int total = oldCnt != null && oldCnt.size() > 1 ? asInt(oldCnt.get(1), 0) : 0;
            JSONArray cnt = asArray(val.get("count"));
            if (cnt != null && cnt.size() > 1) {
                total = asInt(cnt.get(1), total);
            }
            int remain = 0;
            if (!dead) {
                remain = cnt != null && cnt.size() > 0 ? asInt(cnt.get(0), 0) : 0;
            }
            JSONArray nc = new JSONArray();
            nc.add(remain);
            nc.add(total);
            ce.put("count", nc);
            ce.put("hpRatio", asInt(val.get("hpRatio"), asInt(ce.get("hpRatio"), 0)));
            ce.put("isDead", dead ? 1 : 0);
            ce.put("extraParam", asInt(val.get("extraParam"), 0));
        }
    }

    private static int findCollect(JSONArray collect, String entityId, int row, int col) {
        for (int i = 0; i < collect.size(); i++) {
            JSONObject ce = asObject(collect.get(i));
            if (ce == null) {
                continue;
            }
            if (!entityId.equals(asString(ce.get("key"), ""))) {
                continue;
            }
            JSONArray ps = asArray(ce.get("pos"));
            if (ps != null && ps.size() > 1 && asInt(ps.get(0), -1) == row && asInt(ps.get(1), -1) == col) {
                return i;
            }
        }
        return -1;
    }

    /** 狩猎关：entityDroppedThisLevel 中与 hunt 条目同 key 的掉落数，扣减 hunt[i].count[0]。 */
    private static void applyHuntDrops(JSONObject stage, JSONObject dropped) {
        JSONArray hunt = asArray(stage.get("hunt"));
        if (hunt == null || dropped == null) {
            return;
        }
        for (int i = 0; i < hunt.size(); i++) {
            JSONObject h = asObject(hunt.get(i));
            if (h == null) {
                continue;
            }
            String key = asString(h.get("key"), "");
            int d = dropped.containsKey(key) ? asInt(dropped.get(key), 0) : 0;
            if (d <= 0) {
                continue;
            }
            JSONArray cnt = asArray(h.get("count"));
            if (cnt != null && cnt.size() > 0) {
                cnt.set(0, Math.max(0, asInt(cnt.get(0), 0) - d));
            }
        }
    }

    /**
     * 狩猎关 actionKill：killedEnemies 中排除「非狩猎目标」（教学关 nF6AB 观察：第 3 位=1 的项
     * 不计入 actionKill；官方 actionKill=[[0,0,6,1],[0,0,4,1]]）。
     */
    private static JSONArray filterHuntKills(JSONArray killed) {
        JSONArray out = new JSONArray();
        if (killed == null) {
            return out;
        }
        for (Object eo : killed) {
            JSONArray row = asArray(eo);
            if (row == null) {
                continue;
            }
            int idx = row.size() >= 3 ? asInt(row.get(2), -1) : -1;
            if (idx == 1) {
                continue;
            }
            out.add(cpArr(row));
        }
        return out;
    }

    /** 驻扎地：placedItems → building（hpRatio≤0 移除；否则更新 hpRatio；未找到则追加）。 */
    private static void applyPlacedItems(JSONObject stage, JSONArray placed) {
        JSONArray building = asArray(stage.get("building"));
        if (building == null || placed == null) {
            return;
        }
        for (Object po : placed) {
            JSONObject p = asObject(po);
            if (p == null) {
                continue;
            }
            JSONObject key = asObject(p.get("key"));
            JSONObject val = asObject(p.get("value"));
            if (key == null || val == null) {
                continue;
            }
            String itemId = asString(key.get("itemId"), "");
            JSONObject pos = asObject(key.get("position"));
            int row = pos == null ? -1 : asInt(pos.get("row"), -1);
            int col = pos == null ? -1 : asInt(pos.get("col"), -1);
            if (row < 0 || col < 0) {
                continue;
            }
            int hp = asInt(val.get("hpRatio"), 10000);
            int dir = asInt(val.get("direction"), 0);
            int found = findBuildingAt(building, row, col);
            if (hp <= 0) {
                if (found >= 0) {
                    building.remove(found);
                }
            } else if (found >= 0) {
                JSONObject b = asObject(building.get(found));
                if (b != null) {
                    b.put("hpRatio", hp);
                }
            } else {
                JSONObject nb = new JSONObject(true);
                nb.put("key", itemId);
                JSONArray ps = new JSONArray();
                ps.add(row);
                ps.add(col);
                nb.put("pos", ps);
                nb.put("hpRatio", hp);
                nb.put("dir", dir);
                building.add(nb);
            }
        }
    }

    private static int findBuildingAt(JSONArray building, int row, int col) {
        for (int i = 0; i < building.size(); i++) {
            JSONObject b = asObject(building.get(i));
            if (b == null) {
                continue;
            }
            JSONArray ps = asArray(b.get("pos"));
            if (ps != null && ps.size() > 1 && asInt(ps.get(0), -1) == row && asInt(ps.get(1), -1) == col) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 奖励：按表顺序（trapRewardDict → enemyRewardDict，不依赖请求 JSON 的 key 顺序）汇总：
     * <ul>
     *   <li>trapRewardDict 且该陷阱在 stage.collect 中 → 采集量 = Σ(count[1] - count[0])（被摧毁实体 count[0]=0 全额）；</li>
     *   <li>trapRewardDict 但不在 collect（如玩家放置的抽水泵 trap_403_wfactory）→ 掉落数 × 单份奖励数；</li>
     *   <li>enemyRewardDict → 掉落数 × 单份奖励数（e.g. enemy_7004_xbdeer×2 → venison×2）。</li>
     * </ul>
     * 抓包顺序：step14 → [wood 29, water 8]（trapRewardDict 中 xbwood 在 wfactory 之前）；step6 → [venison 2]。
     */
    private static JSONArray computeRewards(Ctx c, JSONObject stage, JSONObject sv) {
        JSONArray out = new JSONArray();
        JSONObject t = v2t(c);
        JSONObject rc = asObject(t.get("rewardConfigData"));
        JSONObject trapReward = rc == null ? null : asObject(rc.get("trapRewardDict"));
        JSONObject enemyReward = rc == null ? null : asObject(rc.get("enemyRewardDict"));
        JSONObject dropped = asObject(sv.get("entityDroppedThisLevel"));
        Map<String, Integer> acc = new LinkedHashMap<>();
        if (trapReward != null) {
            for (String trapId : trapReward.keySet()) {
                JSONObject tr = asObject(trapReward.get(trapId));
                if (tr == null) {
                    continue;
                }
                String itemId = asString(tr.get("rewardItemId"), "");
                if (itemId.isEmpty()) {
                    continue;
                }
                int n = dropped == null ? 0 : asInt(dropped.get(trapId), 0);
                int add = 0;
                if (collectHasTrap(stage, trapId)) {
                    add = harvestOf(stage, trapId);
                } else if (n > 0) {
                    add = n * Math.max(1, asInt(tr.get("count"), 1));
                }
                if (add > 0) {
                    acc.merge(itemId, add, Integer::sum);
                }
            }
        }
        if (enemyReward != null && dropped != null) {
            for (String enemyId : enemyReward.keySet()) {
                int n = asInt(dropped.get(enemyId), 0);
                if (n <= 0) {
                    continue;
                }
                JSONObject er = asObject(enemyReward.get(enemyId));
                if (er == null) {
                    continue;
                }
                String itemId = asString(er.get("rewardItemId"), "");
                if (itemId.isEmpty()) {
                    continue;
                }
                int add = n * Math.max(1, asInt(er.get("count"), 1));
                if (add > 0) {
                    acc.merge(itemId, add, Integer::sum);
                }
            }
        }
        for (Map.Entry<String, Integer> en : acc.entrySet()) {
            JSONObject r = new JSONObject(true);
            r.put("id", en.getKey());
            r.put("count", en.getValue());
            out.add(r);
        }
        return out;
    }

    private static boolean collectHasTrap(JSONObject stage, String trapId) {
        JSONArray collect = stage == null ? null : asArray(stage.get("collect"));
        if (collect == null) {
            return false;
        }
        for (int i = 0; i < collect.size(); i++) {
            JSONObject ce = asObject(collect.get(i));
            if (ce != null && trapId.equals(asString(ce.get("key"), ""))) {
                return true;
            }
        }
        return false;
    }

    /** 采集量 = Σ(count[1] - count[0])（对已更新后的 collect 计算；被摧毁实体 count[0]=0 → 全额）。 */
    private static int harvestOf(JSONObject stage, String trapId) {
        JSONArray collect = stage == null ? null : asArray(stage.get("collect"));
        if (collect == null) {
            return 0;
        }
        int sum = 0;
        for (int i = 0; i < collect.size(); i++) {
            JSONObject ce = asObject(collect.get(i));
            if (ce == null || !trapId.equals(asString(ce.get("key"), ""))) {
                continue;
            }
            JSONArray cnt = asArray(ce.get("count"));
            if (cnt != null && cnt.size() > 1) {
                sum += Math.max(0, asInt(cnt.get(1), 0) - asInt(cnt.get(0), 0));
            }
        }
        return sum;
    }

    /**
     * 随机奖励：官方由客户端加密 {@code data} 结算（无法从请求还原）；教学局按抓包固定：
     * 普通战斗 [{gold,2}]；敌袭战 [{gold,40},{beef,2}]。
     */
    private static JSONArray computeRandomRewards(Ctx c, boolean enemyRush) {
        JSONObject rr = tutObj(c, "randomRewards");
        JSONArray src = rr == null ? null : asArray(rr.get(enemyRush ? "rush" : "normal"));
        return src == null ? new JSONArray() : cpArr(src);
    }

    /**
     * 支援道具 constructItems {itemId: n} → 扣减 build.tactical[itemId]。
     * 抓包仅 1 例：constructItems {tactical_16: 2} → 库存 3→2；按「消耗 = n - floor(n*withdrawRatio/100)」
     * （craftItemData.withdrawRatio=90 → 撤离返还 90%，至少消耗 1）近似。
     */
    private static void applyConstructItems(Ctx c, JSONObject state, JSONObject sv, JSONObject t) {
        JSONObject ci = asObject(sv.get("constructItems"));
        if (ci == null || ci.isEmpty()) {
            return;
        }
        JSONObject craftData = asObject(t.get("craftItemData"));
        JSONObject build = obj(state, "build");
        JSONObject tactical = obj(build, "tactical");
        for (String key : ci.keySet()) {
            int n = asInt(ci.get(key), 0);
            if (n <= 0) {
                continue;
            }
            JSONObject craft = craftData == null ? null : asObject(craftData.get(key));
            int withdraw = craft == null ? 90 : asInt(craft.get("withdrawRatio"), 90);
            int consume = n - (n * withdraw) / 100;
            if (consume < 1) {
                consume = 1;
            }
            int cur = asInt(tactical.get(key), 0);
            if (cur <= 0) {
                continue;
            }
            tactical.put(key, Math.max(0, cur - consume));
        }
    }

    /**
     * dexNav.enemy.enemies：把该关「敌人图鉴」中尚未记录的敌人置 1（值恒为 1）。
     * 名单：教学关=配置 enemyRosters[stageId]；敌袭战=敌袭组（rushEnemyData.rushEnemyGroupConfigs.NORMAL
     * 的 groupKey 对应组，按组内出现顺序去重）；兜底=entityDropped 中 enemy_* / hunt 列表。
     */
    private static void updateDexNav(Ctx c, JSONObject state, String stageId, boolean enemyRush,
                                     JSONObject sv, JSONObject stage) {
        JSONObject dex = asObject(c.userData.get("dexNav"));
        JSONObject enemy = dex == null ? null : asObject(dex.get("enemy"));
        JSONObject enemies = enemy == null ? null : asObject(enemy.get("enemies"));
        if (enemies == null) {
            return;
        }
        List<String> roster = new ArrayList<>();
        if (enemyRush) {
            JSONObject t = v2t(c);
            JSONArray groups = asArray(dig(t, "rushEnemyData", "rushEnemyGroupConfigs", "NORMAL"));
            JSONObject erMap = asObject(dig(state, "main", "enemy", "enemyRush"));
            Set<String> groupKeys = new LinkedHashSet<>();
            if (erMap != null) {
                for (String k : erMap.keySet()) {
                    JSONObject e = asObject(erMap.get(k));
                    String gk = e == null ? "" : asString(e.get("groupKey"), "");
                    if (!gk.isEmpty()) {
                        groupKeys.add(gk);
                    }
                }
            }
            if (groups != null) {
                // rushEnemyGroupConfigs.NORMAL = [{enemyGroupKey, enemy:[{enemyKey,count,...}]}, ...]
                for (Object go : groups) {
                    JSONObject g = asObject(go);
                    if (g == null || !groupKeys.contains(asString(g.get("enemyGroupKey"), ""))) {
                        continue;
                    }
                    JSONArray en = asArray(g.get("enemy"));
                    if (en == null) {
                        continue;
                    }
                    for (Object eo : en) {
                        JSONObject e = asObject(eo);
                        String ek = e == null ? "" : asString(e.get("enemyKey"), "");
                        if (!ek.isEmpty() && !roster.contains(ek)) {
                            roster.add(ek);
                        }
                    }
                }
            }
        } else {
            JSONObject rosters = asObject(tutObj(c, "enemyRosters"));
            JSONArray r = rosters == null ? null : asArray(rosters.get(stageId));
            if (r != null) {
                for (Object o : r) {
                    String ek = String.valueOf(o);
                    if (!roster.contains(ek)) {
                        roster.add(ek);
                    }
                }
            }
            if (roster.isEmpty() && stage != null) {
                JSONArray hunt = asArray(stage.get("hunt"));
                if (hunt != null) {
                    for (Object h : hunt) {
                        JSONObject ho = asObject(h);
                        String ek = ho == null ? "" : asString(ho.get("key"), "");
                        if (!ek.isEmpty() && !roster.contains(ek)) {
                            roster.add(ek);
                        }
                    }
                }
            }
        }
        JSONObject dropped = asObject(sv.get("entityDroppedThisLevel"));
        if (dropped != null) {
            for (String k : dropped.keySet()) {
                if (k.startsWith("enemy_") && !roster.contains(k)) {
                    roster.add(k);
                }
            }
        }
        for (String ek : roster) {
            if (!enemies.containsKey(ek)) {
                enemies.put(ek, 1);
            }
        }
    }

    /**
     * 解锁下一节点：node.relate.adj 中 state==0 且 depth==node.depth+1 的相邻节点 → state=1，
     * 并从教学配置写入关卡初始布局（stageLayouts）与奇遇节点（eventNodes）。
     */
    private static void unlockNextNodes(Ctx c, String nodeId) {
        JSONObject state = c.state;
        JSONObject mapNodes = asObject(dig(state, "main", "map", "node"));
        JSONObject node = mapNodes == null ? null : asObject(mapNodes.get(nodeId));
        JSONObject relate = node == null ? null : asObject(node.get("relate"));
        if (relate == null) {
            return;
        }
        int depth = asInt(relate.get("depth"), 0);
        JSONArray adj = asArray(relate.get("adj"));
        if (adj == null) {
            return;
        }
        JSONObject stageMap = obj(obj(obj(state, "main"), "stage"), "node");
        JSONObject eventMap = obj(obj(obj(state, "main"), "event"), "node");
        JSONObject layouts = asObject(tutObj(c, "stageLayouts"));
        JSONObject eventNodes = asObject(tutObj(c, "eventNodes"));
        for (Object ao : adj) {
            String nid = String.valueOf(ao);
            JSONObject an = asObject(mapNodes.get(nid));
            if (an == null || asInt(an.get("state"), 0) != 0) {
                continue;
            }
            JSONObject ar = asObject(an.get("relate"));
            if (ar == null || asInt(ar.get("depth"), -1) != depth + 1) {
                continue;
            }
            an.put("state", 1);
            JSONObject layout = layouts == null ? null : asObject(layouts.get(nid));
            if (layout != null) {
                stageMap.put(nid, deepCopy(layout));
            }
            JSONArray ev = eventNodes == null ? null : asArray(eventNodes.get(nid));
            if (ev != null) {
                eventMap.put(nid, cpArr(ev));
            }
        }
    }

    // =====================================================================================
    // extract（食材/食品 → 能量饮料）
    // =====================================================================================

    /**
     * 食材转化：material 按 drinkMatData[id].count 折算饮料并扣背包；food 近似按每份 drinkCostOnce 折算；
     * 响应 item={staminaItemId, count=饮料/drinkCostOnce}；教程任务推进。
     */
    static void extract(Ctx c) {
        JSONObject state = c.state;
        JSONObject body = c.body;
        JSONObject t = v2t(c);
        JSONObject basic = asObject(t.get("basicConst"));
        int drinkOnce = basic == null ? 60 : Math.max(1, asInt(basic.get("drinkCostOnce"), 60));
        String staminaId = basic == null ? "sandbox_1_stamina" : asString(basic.get("staminaItemId"), "sandbox_1_stamina");
        JSONObject drinkMat = asObject(t.get("drinkMatData"));
        JSONObject bag = obj(state, "bag");
        JSONObject mat = obj(bag, "material");
        JSONObject cook = obj(state, "cook");
        JSONObject foodBag = asObject(cook.get("food"));
        int total = 0;
        JSONArray material = asArray(body.get("material"));
        if (material != null) {
            for (Object mo : material) {
                JSONObject m = asObject(mo);
                if (m == null) {
                    continue;
                }
                String id = asString(m.get("id"), "");
                int cnt = asInt(m.get("count"), 0);
                if (id.isEmpty() || cnt <= 0) {
                    continue;
                }
                int cur = asInt(mat.get(id), 0);
                int take = Math.min(cur, cnt);
                if (take <= 0) {
                    continue;
                }
                JSONObject dm = drinkMat == null ? null : asObject(drinkMat.get(id));
                int per = dm == null ? 0 : asInt(dm.get("count"), 0);
                mat.put(id, cur - take);
                total += per * take;
            }
        }
        JSONArray food = asArray(body.get("food"));
        if (food != null && foodBag != null) {
            for (Object fo : food) {
                JSONObject f = asObject(fo);
                if (f == null) {
                    continue;
                }
                String id = asString(f.get("id"), "");
                int cnt = asInt(f.get("count"), 0);
                if (id.isEmpty() || cnt <= 0) {
                    continue;
                }
                int cur = asInt(foodBag.get(id), 0);
                int take = Math.min(cur, cnt);
                if (take <= 0) {
                    continue;
                }
                foodBag.put(id, cur - take);
                // 近似：抓包无 food 样本；食品按每份 drinkCostOnce 折算
                total += drinkOnce * take;
            }
        }
        cook.put("drink", asInt(cook.get("drink"), 0) + total);
        JSONObject item = new JSONObject(true);
        item.put("id", staminaId);
        item.put("count", total / drinkOnce);
        c.extras.put("item", item);
        advanceQuest(c);
    }

    // =====================================================================================
    // nextDay
    // =====================================================================================

    /**
     * 进入下一日：day+1、AP 回满、season.remain-1、base.upgradeProgress（DayCross 条件：度过日数=day-1）、
     * report.daily={isLoad:false, fromDay:旧day, seasonChange:false, mission:null, baseProduct:[]}、
     * usedChar 清空、敌袭推进（day--；归零则 state=1 且 path 收缩到目标节点）、后舍 NPC 重掷、教程任务推进。
     */
    static void nextDay(Ctx c) {
        JSONObject state = c.state;
        JSONObject main = obj(state, "main");
        JSONObject game = obj(main, "game");
        int oldDay = asInt(game.get("day"), 0);
        int newDay = oldDay + 1;
        game.put("day", newDay);
        game.put("ap", asInt(game.get("maxAp"), 0));
        JSONObject map = obj(main, "map");
        JSONObject season = obj(map, "season");
        season.put("remain", Math.max(0, asInt(season.get("remain"), 0) - 1));
        updateBaseUpgradeProgress(c, newDay);
        JSONObject report = obj(main, "report");
        JSONObject daily = new JSONObject(true);
        daily.put("isLoad", false);
        daily.put("fromDay", oldDay);
        daily.put("seasonChange", false);
        daily.put("mission", null);
        daily.put("baseProduct", new JSONArray());
        report.put("daily", daily);
        JSONObject troop = obj(state, "troop");
        troop.put("usedChar", new JSONArray());
        // 敌袭推进
        JSONObject enemy = asObject(main.get("enemy"));
        JSONObject er = enemy == null ? null : asObject(enemy.get("enemyRush"));
        if (er != null) {
            for (String k : er.keySet()) {
                JSONObject e = asObject(er.get(k));
                if (e == null || asInt(e.get("state"), 0) != 0) {
                    continue;
                }
                int d = asInt(e.get("day"), 0);
                JSONArray path = asArray(e.get("path"));
                if (d > 1) {
                    e.put("day", d - 1);
                    if (path != null && path.size() > 1) {
                        JSONArray np = new JSONArray();
                        for (int i = 1; i < path.size(); i++) {
                            np.add(path.get(i));
                        }
                        e.put("path", np);
                    }
                } else {
                    e.put("day", 0);
                    e.put("state", 1);
                    if (path != null && path.size() > 1) {
                        JSONArray np = new JSONArray();
                        np.add(path.get(path.size() - 1));
                        e.put("path", np);
                    }
                }
            }
        }
        rerollMarketNpc(c, newDay);
        advanceQuest(c);
    }

    /** base.upgradeProgress：下一级 baseUpdate[baseLv] 首个 DayCross 条件按「度过日数 = day-1」计算进度。 */
    private static void updateBaseUpgradeProgress(Ctx c, int newDay) {
        JSONObject state = c.state;
        JSONObject base = obj(state, "base");
        int baseLv = asInt(base.get("baseLv"), 0);
        JSONObject t = v2t(c);
        JSONArray baseUpdate = asArray(t.get("baseUpdate"));
        if (baseUpdate == null || baseLv < 0 || baseLv >= baseUpdate.size()) {
            return;
        }
        JSONObject nextCfg = asObject(baseUpdate.get(baseLv));
        if (nextCfg == null) {
            return;
        }
        JSONArray conds = asArray(nextCfg.get("conditions"));
        if (conds == null || conds.isEmpty()) {
            return;
        }
        JSONObject cond = asObject(conds.get(0));
        if (cond == null || !"DayCross".equals(asString(cond.get("limitCond"), ""))) {
            return;
        }
        JSONArray params = asArray(cond.get("param"));
        int target = params != null && params.size() > 0 ? asInt(params.get(0), 1) : 1;
        if (target <= 0) {
            target = 1;
        }
        int prog = Math.min(Math.max(newDay - 1, 0), target);
        JSONArray up = new JSONArray();
        JSONArray pair = new JSONArray();
        pair.add(prog);
        pair.add(target);
        up.add(pair);
        base.put("upgradeProgress", up);
    }

    /** 后舍 NPC（npc_market_zumama，挂 key="null"）：第 2 日起若不存在则补建（instId=2*day-1）。 */
    private static void ensureMarketNpc(Ctx c) {
        JSONObject mc = asObject(tutObj(c, "marketNpc"));
        if (mc == null) {
            return;
        }
        int day = asInt(dig(c.state, "main", "game", "day"), 0);
        int fromDay = asInt(mc.get("fromDay"), 2);
        if (day < fromDay) {
            return;
        }
        String nodeKey = asString(mc.get("nodeKey"), "null");
        String mid = asString(mc.get("id"), "");
        JSONObject main = obj(c.state, "main");
        JSONObject npcRoot = obj(main, "npc");
        JSONObject npcNodes = obj(npcRoot, "node");
        JSONArray arr = asArray(npcNodes.get(nodeKey));
        if (arr != null) {
            for (Object eo : arr) {
                JSONObject e = asObject(eo);
                if (e != null && mid.equals(asString(e.get("id"), ""))) {
                    return;
                }
            }
        }
        JSONObject npc = new JSONObject(true);
        npc.put("instId", 2 * day - 1);
        npc.put("id", mid);
        npc.put("type", 1);
        npc.put("enable", true);
        npc.put("day", asInt(mc.get("day"), 1));
        npc.put("dialog", mc.get("dialog") == null ? new JSONObject(true) : deepCopyValue(mc.get("dialog")));
        npc.put("badge", 0);
        JSONObject src = new JSONObject(true);
        src.put("type", 2);
        src.put("id", "");
        npc.put("src", src);
        if (arr == null) {
            arr = new JSONArray();
            npcNodes.put(nodeKey, arr);
        }
        arr.add(npc);
    }

    /** 后舍 NPC 重掷：若已存在，instId 更新为 2*newDay-1（抓包 day2→3、day3→5）。 */
    private static void rerollMarketNpc(Ctx c, int newDay) {
        JSONObject mc = asObject(tutObj(c, "marketNpc"));
        if (mc == null) {
            return;
        }
        String nodeKey = asString(mc.get("nodeKey"), "null");
        String mid = asString(mc.get("id"), "");
        JSONObject npcNodes = asObject(dig(c.state, "main", "npc", "node"));
        JSONArray arr = npcNodes == null ? null : asArray(npcNodes.get(nodeKey));
        if (arr == null) {
            return;
        }
        for (Object eo : arr) {
            JSONObject e = asObject(eo);
            if (e != null && mid.equals(asString(e.get("id"), ""))) {
                e.put("instId", 2 * newDay - 1);
            }
        }
    }

    // =====================================================================================
    // build
    // =====================================================================================

    /**
     * 组装物品：按 craftItemData.materialItems × count 扣材料；产出 = count × outputRatio；
     * 累加 build.book[itemId] 与 build.building / build.tactical（itemTrapData.itemType）；
     * autoSquad=1 时把物品追加到全部小队 tools（≤ toolCntLimitInSquad）；响应 item+toSquad；教程任务推进。
     */
    static void build(Ctx c) {
        JSONObject state = c.state;
        JSONObject body = c.body;
        String itemId = asString(body.get("itemId"), "");
        int count = asInt(body.get("count"), 1);
        if (count <= 0) {
            count = 1;
        }
        JSONObject t = v2t(c);
        JSONObject craftData = asObject(t.get("craftItemData"));
        JSONObject craft = craftData == null ? null : asObject(craftData.get(itemId));
        JSONObject bag = obj(state, "bag");
        JSONObject mat = obj(bag, "material");
        if (craft != null) {
            JSONObject mats = asObject(craft.get("materialItems"));
            if (mats != null) {
                for (String m : mats.keySet()) {
                    int need = asInt(mats.get(m), 0) * count;
                    int cur = asInt(mat.get(m), 0);
                    mat.put(m, Math.max(0, cur - need));
                }
            }
        }
        int outRatio = craft == null ? 1 : asInt(craft.get("outputRatio"), 1);
        if (outRatio <= 0) {
            outRatio = 1;
        }
        int produced = count * outRatio;
        String type = "";
        JSONObject trapData = asObject(t.get("itemTrapData"));
        JSONObject itd = trapData == null ? null : asObject(trapData.get(itemId));
        if (itd != null) {
            type = asString(itd.get("itemType"), "");
        }
        if (type.isEmpty() && craft != null) {
            String ct = asString(craft.get("type"), "");
            type = "TACTICAL".equals(ct) ? "TACTICAL" : "BUILDING";
        }
        JSONObject build = obj(state, "build");
        JSONObject book = obj(build, "book");
        JSONObject inv = "TACTICAL".equals(type) ? obj(build, "tactical") : obj(build, "building");
        book.put(itemId, asInt(book.get(itemId), 0) + produced);
        inv.put(itemId, asInt(inv.get(itemId), 0) + produced);
        boolean toSquad = asInt(body.get("autoSquad"), 0) == 1;
        JSONObject basic = asObject(t.get("basicConst"));
        int toolLimit = basic == null ? 15 : asInt(basic.get("toolCntLimitInSquad"), 15);
        if (toSquad) {
            JSONObject troop = obj(state, "troop");
            JSONArray squads = asArray(troop.get("squad"));
            if (squads != null) {
                for (int i = 0; i < squads.size(); i++) {
                    JSONObject sq = asObject(squads.get(i));
                    if (sq == null) {
                        continue;
                    }
                    JSONArray tools = asArray(sq.get("tools"));
                    if (tools == null) {
                        tools = new JSONArray();
                        sq.put("tools", tools);
                    }
                    if (!tools.contains(itemId) && (toolLimit <= 0 || tools.size() < toolLimit)) {
                        tools.add(itemId);
                    }
                }
            }
        }
        JSONObject item = new JSONObject(true);
        item.put("id", itemId);
        item.put("count", produced);
        c.extras.put("item", item);
        c.extras.put("toSquad", toSquad);
        advanceQuest(c);
    }

    // =====================================================================================
    // homeBuildSave
    // =====================================================================================

    /**
     * 驻扎地建造保存：operation[{type:1, pos:{row,col}, dir, buildingId}] → 在 stage.building 加入
     * {key, pos:[row,col], hpRatio:10000, dir}，并扣 build.building[buildingId]（保留 0 值键）；
     * 无 buildingId 的操作按位置拆除（未抓包，保守实现，返还库存）；确保 stage.animal 存在；教程任务推进。
     */
    static void homeBuildSave(Ctx c) {
        JSONObject state = c.state;
        JSONObject body = c.body;
        String nodeId = asString(body.get("nodeId"), "");
        JSONObject stage = asObject(dig(state, "main", "stage", "node", nodeId));
        if (stage == null) {
            return;
        }
        JSONArray building = asArray(stage.get("building"));
        if (building == null) {
            building = new JSONArray();
            stage.put("building", building);
        }
        JSONObject build = obj(state, "build");
        JSONObject inv = obj(build, "building");
        JSONArray ops = asArray(body.get("operation"));
        if (ops != null) {
            for (Object oo : ops) {
                JSONObject op = asObject(oo);
                if (op == null) {
                    continue;
                }
                JSONObject pos = asObject(op.get("pos"));
                int row = pos == null ? -1 : asInt(pos.get("row"), -1);
                int col = pos == null ? -1 : asInt(pos.get("col"), -1);
                if (row < 0 || col < 0) {
                    continue;
                }
                String bid = asString(op.get("buildingId"), "");
                int dir = asInt(op.get("dir"), 0);
                int existing = findBuildingAt(building, row, col);
                if (!bid.isEmpty()) {
                    if (existing >= 0) {
                        building.remove(existing);
                    }
                    JSONObject e = new JSONObject(true);
                    e.put("key", bid);
                    JSONArray ps = new JSONArray();
                    ps.add(row);
                    ps.add(col);
                    e.put("pos", ps);
                    e.put("hpRatio", 10000);
                    e.put("dir", dir);
                    building.add(e);
                    int cur = asInt(inv.get(bid), 0);
                    inv.put(bid, Math.max(0, cur - 1));
                } else if (existing >= 0) {
                    JSONObject old = asObject(building.get(existing));
                    String oldKey = old == null ? "" : asString(old.get("key"), "");
                    building.remove(existing);
                    if (!oldKey.isEmpty()) {
                        inv.put(oldKey, asInt(inv.get(oldKey), 0) + 1);
                    }
                }
            }
        }
        if (!stage.containsKey("animal")) {
            stage.put("animal", new JSONArray());
        }
        // 捕捉动物（catchedAnimals）：抓包为空；非空时原样并入 stage.animal
        JSONObject ca = asObject(body.get("catchedAnimals"));
        if (ca != null && !ca.isEmpty()) {
            JSONArray animal = arr(stage, "animal");
            for (String k : ca.keySet()) {
                JSONObject e = new JSONObject(true);
                e.put("key", k);
                e.put("value", deepCopyValue(ca.get(k)));
                animal.add(e);
            }
        }
        advanceQuest(c);
    }

    // =====================================================================================
    // eventChoice
    // =====================================================================================

    /**
     * 奇遇选择：costAction 扣 AP；
     * <ul>
     *   <li>NEXT 且存在 next scene（"scene_" + choiceId 去掉 "choice_" 前缀）→ 切换 scene，发奖（教学固定）；</li>
     *   <li>否则结束奇遇：event.state=1、scene=""、map.node.state=2、教程任务推进、奇遇计数成就（achieve_3_14）+1；</li>
     * </ul>
     * 响应 success/items/finish。
     */
    static void eventChoice(Ctx c) {
        JSONObject state = c.state;
        JSONObject body = c.body;
        String nodeId = asString(body.get("nodeId"), "");
        String eventId = asString(body.get("eventId"), "");
        String choiceId = asString(body.get("choiceId"), "");
        JSONObject t = v2t(c);
        JSONObject choices = asObject(t.get("eventChoiceData"));
        JSONObject scenes = asObject(t.get("eventSceneData"));
        JSONObject choice = choices == null ? null : asObject(choices.get(choiceId));

        c.extras.put("success", false);
        c.extras.put("items", new JSONArray());
        c.extras.put("finish", false);

        JSONObject evMap = asObject(dig(state, "main", "event", "node"));
        JSONArray evArr = evMap == null ? null : asArray(evMap.get(nodeId));
        JSONObject ev = null;
        if (evArr != null) {
            for (Object eo : evArr) {
                JSONObject e = asObject(eo);
                if (e != null && (eventId.isEmpty() || eventId.equals(asString(e.get("id"), "")))) {
                    ev = e;
                    break;
                }
            }
        }
        if (ev == null || choice == null) {
            return;
        }
        int cost = asInt(choice.get("costAction"), 0);
        JSONObject main = obj(state, "main");
        JSONObject game = obj(main, "game");
        if (cost > 0) {
            game.put("ap", Math.max(0, asInt(game.get("ap"), 0) - cost));
        }
        String type = asString(choice.get("type"), "");
        String nextScene = null;
        if ("NEXT".equals(type)) {
            String suffix = choiceId.startsWith("choice_") ? choiceId.substring("choice_".length()) : choiceId;
            String cand = "scene_" + suffix;
            if (scenes != null && scenes.containsKey(cand)) {
                nextScene = cand;
            }
        }
        boolean finish = nextScene == null;
        JSONArray items = new JSONArray();
        if (!finish) {
            ev.put("scene", nextScene);
            ev.put("state", 0);
            JSONObject er = asObject(tutObj(c, "eventRewards"));
            JSONArray reward = er == null ? null : asArray(er.get(choiceId));
            if (reward != null) {
                for (Object ro : reward) {
                    JSONObject r = asObject(ro);
                    if (r == null) {
                        continue;
                    }
                    String id = asString(r.get("id"), "");
                    int cnt = asInt(r.get("count"), 0);
                    if (id.isEmpty() || cnt == 0) {
                        continue;
                    }
                    addItem(c, state, id, cnt);
                    JSONObject it = new JSONObject(true);
                    it.put("id", id);
                    it.put("count", cnt);
                    items.add(it);
                }
            }
        } else {
            ev.put("scene", "");
            ev.put("state", 1);
            JSONObject mapNodes = asObject(dig(main, "map", "node"));
            JSONObject mn = mapNodes == null ? null : asObject(mapNodes.get(nodeId));
            if (mn != null) {
                mn.put("state", 2);
            }
            advanceQuest(c);
            bumpEventCounter(c, state);
        }
        c.extras.put("success", true);
        c.extras.put("items", items);
        c.extras.put("finish", finish);
    }

    /** 奇遇完成计数成就（achieve_3_14 累计完成20次奇遇）：进度 +1（不超过目标）。 */
    private static void bumpEventCounter(Ctx c, JSONObject state) {
        String id = asString(tutObj(c, "eventFinishCounterAchievement"), "achieve_3_14");
        JSONObject ach = asObject(dig(state, "collect", "pending", "achievement"));
        if (ach == null) {
            return;
        }
        JSONArray cur = asArray(ach.get(id));
        if (cur == null || cur.size() < 2) {
            return;
        }
        int c0 = asInt(cur.get(0), 0);
        int target = asInt(cur.get(1), 20);
        if (c0 >= target) {
            return;
        }
        JSONArray nv = new JSONArray();
        nv.add(c0 + 1);
        nv.add(target);
        ach.put(id, nv);
    }

    // =====================================================================================
    // settleGame
    // =====================================================================================

    /**
     * 结算：回到 fresh 空局态，但
     * <ul>
     *   <li>status.isGuide=false（保留「教学已过」）；</li>
     *   <li>troop.squad 保留 totalSquadCnt 个空编队；</li>
     *   <li>build.book 清空（官方结算后 book={}，与 fresh 的 5 个初始配方键不同）；</li>
     *   <li>collect 保留本局累积（图鉴/音乐/成就计数）；派生(baseLv)成就进度按 baseLv=0 重置。</li>
     * </ul>
     */
    static void settleGame(Ctx c) {
        JSONObject before = c.state;
        JSONObject newState = SandboxV2Engine.freshState();
        JSONObject status = obj(newState, "status");
        status.put("state", 0);
        status.put("ts", 0);
        status.put("isGuide", false);
        JSONObject archive = obj(newState, "archive");
        archive.put("loadTs", 0);
        int cnt = 8;
        JSONObject basic = asObject(v2t(c).get("basicConst"));
        if (basic != null) {
            cnt = Math.max(0, asInt(basic.get("totalSquadCnt"), 8));
        }
        JSONArray squads = new JSONArray();
        for (int i = 0; i < cnt; i++) {
            JSONObject sq = new JSONObject(true);
            sq.put("slots", new JSONArray());
            sq.put("tools", new JSONArray());
            squads.add(sq);
        }
        obj(newState, "troop").put("squad", squads);
        obj(newState, "build").put("book", new JSONObject(true));
        JSONObject collect = before == null ? null : asObject(before.get("collect"));
        if (collect != null) {
            newState.put("collect", deepCopy(collect));
        }
        refreshDerivedAchievements(c, newState);
        setState(c, newState);
    }

    // =====================================================================================
    // 任务链 / 成就 / 物品 / 音乐 / push
    // =====================================================================================

    private static JSONArray trainingQuestList(Ctx c) {
        JSONArray list = tutArr(c, "trainingQuestList");
        if (list == null) {
            list = asArray(dig(v2t(c), "tutorialData", "basicConst", "trainingQuestList"));
        }
        return list;
    }

    /**
     * 教程任务推进：完成最后一个 state==0 的教程任务（state=1, progress=[[1,1]], progIdx=0），
     * 按 trainingQuestList 追加下一条（state=0, progress=[[0,target]], progIdx=-1；末条 training_11 target=99999）。
     * 当前任务不在教程链中（非教学局）时不处理。
     */
    static void advanceQuest(Ctx c) {
        JSONObject state = c.state;
        if (state == null) {
            return;
        }
        JSONObject quest = obj(state, "quest");
        JSONArray pending = arr(quest, "pending");
        int idx = -1;
        for (int i = 0; i < pending.size(); i++) {
            JSONObject q = asObject(pending.get(i));
            if (q != null && asInt(q.get("state"), 0) == 0) {
                idx = i;
            }
        }
        if (idx < 0) {
            return;
        }
        JSONObject cur = asObject(pending.get(idx));
        if (cur == null) {
            return;
        }
        String curId = asString(cur.get("id"), "");
        JSONArray list = trainingQuestList(c);
        if (list == null || !list.contains(curId)) {
            return;
        }
        cur.put("state", 1);
        JSONArray p = new JSONArray();
        JSONArray pair = new JSONArray();
        pair.add(1);
        pair.add(1);
        p.add(pair);
        cur.put("progress", p);
        cur.put("progIdx", 0);
        int pos = list.indexOf(curId);
        if (pos >= 0 && pos + 1 < list.size()) {
            String nextId = String.valueOf(list.get(pos + 1));
            boolean exists = false;
            for (int i = 0; i < pending.size(); i++) {
                JSONObject q = asObject(pending.get(i));
                if (q != null && nextId.equals(asString(q.get("id"), ""))) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                int target = (pos + 1 == list.size() - 1) ? 99999 : 1;
                JSONObject nq = new JSONObject(true);
                nq.put("id", nextId);
                nq.put("state", 0);
                JSONArray np = new JSONArray();
                JSONArray npair = new JSONArray();
                npair.add(0);
                npair.add(target);
                np.add(npair);
                nq.put("progress", np);
                nq.put("progIdx", -1);
                pending.add(nq);
            }
        }
    }

    /**
     * 派生（baseLv 型）成就进度刷新：achieve_2_1 / 2_2 / 2_20 的进度 = min(baseLv, target)。
     * createGame(baseLv=1) → 1；settleGame(baseLv=0) → 0。其余成就（如 achieve_3_14 事件计数）不动。
     */
    private static void refreshDerivedAchievements(Ctx c, JSONObject state) {
        JSONObject collect = asObject(state.get("collect"));
        JSONObject pending = collect == null ? null : asObject(collect.get("pending"));
        JSONObject ach = pending == null ? null : asObject(pending.get("achievement"));
        if (ach == null) {
            return;
        }
        JSONObject derived = asObject(tutObj(c, "derivedAchievements"));
        if (derived == null) {
            return;
        }
        int baseLv = asInt(dig(state, "base", "baseLv"), 0);
        for (String id : derived.keySet()) {
            JSONObject cfg = asObject(derived.get(id));
            if (cfg == null || !cfg.containsKey("baseLvTarget")) {
                continue;
            }
            JSONArray cur = asArray(ach.get(id));
            if (cur == null || cur.size() < 2) {
                continue;
            }
            int target = asInt(cur.get(1), asInt(cfg.get("baseLvTarget"), 1));
            int prog = Math.min(Math.max(baseLv, 0), target);
            if (cur.get(0) instanceof Number && ((Number) cur.get(0)).intValue() == prog) {
                continue;
            }
            JSONArray nv = new JSONArray();
            nv.add(prog);
            nv.add(target);
            ach.put(id, nv);
        }
    }

    /** 物品入账：COIN → bank.coin；其余 → bag.material。 */
    private static void addItem(Ctx c, JSONObject state, String itemId, int count) {
        if (itemId == null || itemId.isEmpty() || count == 0) {
            return;
        }
        JSONObject items = asObject(c.table.get("itemData"));
        JSONObject it = items == null ? null : asObject(items.get(itemId));
        String type = it == null ? "" : asString(it.get("itemType"), "");
        if ("COIN".equals(type)) {
            JSONObject bank = obj(state, "bank");
            JSONObject coin = obj(bank, "coin");
            coin.put(itemId, asInt(coin.get(itemId), 0) + count);
        } else {
            JSONObject bag = obj(state, "bag");
            JSONObject mat = obj(bag, "material");
            mat.put(itemId, asInt(mat.get(itemId), 0) + count);
        }
    }

    /** 图鉴音乐：collect.complete.music 追加（去重）；返回是否新增。 */
    private static boolean addMusic(JSONObject state, String musicId) {
        if (musicId == null || musicId.isEmpty()) {
            return false;
        }
        JSONObject collect = asObject(state.get("collect"));
        if (collect == null) {
            return false;
        }
        JSONObject complete = asObject(collect.get("complete"));
        if (complete == null) {
            complete = new JSONObject(true);
            collect.put("complete", complete);
        }
        JSONArray music = asArray(complete.get("music"));
        if (music == null) {
            music = new JSONArray();
            complete.put("music", music);
        }
        if (music.contains(musicId)) {
            return false;
        }
        music.add(musicId);
        return true;
    }

    private static void pushAdd(Ctx c, JSONObject msg) {
        if (c.push == null) {
            c.push = new JSONArray();
        }
        c.push.add(msg);
    }

    private static void pushTrack(Ctx c, int trackType, JSONArray extraInfos) {
        JSONObject payload = new JSONObject(true);
        payload.put("topicId", TOPIC);
        payload.put("trackType", trackType);
        payload.put("extraInfos", extraInfos);
        JSONObject msg = new JSONObject(true);
        msg.put("path", "sandboxV2Track");
        msg.put("payload", payload);
        pushAdd(c, msg);
    }

    private static void pushMusic(Ctx c, String musicId) {
        JSONArray ex = new JSONArray();
        ex.add(musicId);
        pushTrack(c, 11, ex);
    }

    /** 恢复 state 到 sandboxPerm.template.SANDBOX_V2.sandbox_1（createGame/settleGame 替换整个状态对象）。 */
    private static void setState(Ctx c, JSONObject newState) {
        if (c.sp == null) {
            c.sp = asObject(c.userData.get("sandboxPerm"));
            if (c.sp == null) {
                c.sp = new JSONObject(true);
                c.sp.put("pin", "");
                c.sp.put("topic", TOPIC);
                c.sp.put("loadTs", 0);
                c.sp.put("summary", new JSONObject(true));
                c.sp.put("template", new JSONObject(true));
                c.userData.put("sandboxPerm", c.sp);
            }
        }
        JSONObject tpl = obj(c.sp, "template");
        JSONObject v2 = obj(tpl, TEMPLATE);
        v2.put("sandbox_1", newState);
        c.state = newState;
    }

    // =====================================================================================
    // 小工具
    // =====================================================================================

    /** 表格 {@code detail.SANDBOX_V2.sandbox_1}（缺失返回空对象）。 */
    private static JSONObject v2t(Ctx c) {
        JSONObject d = asObject(dig(c.table, "detail", "SANDBOX_V2", "sandbox_1"));
        return d == null ? new JSONObject(true) : d;
    }

    private static JSONObject tutObj(Ctx c, String key) {
        if (c.tutorial == null) {
            return null;
        }
        return asObject(c.tutorial.get(key));
    }

    private static JSONArray tutArr(Ctx c, String key) {
        if (c.tutorial == null) {
            return null;
        }
        return asArray(c.tutorial.get(key));
    }

    private static JSONObject obj(JSONObject parent, String key) {
        if (parent == null) {
            return new JSONObject(true);
        }
        JSONObject o = asObject(parent.get(key));
        if (o == null) {
            o = new JSONObject(true);
            parent.put(key, o);
        }
        return o;
    }

    private static JSONArray arr(JSONObject parent, String key) {
        if (parent == null) {
            return new JSONArray();
        }
        JSONArray a = asArray(parent.get(key));
        if (a == null) {
            a = new JSONArray();
            parent.put(key, a);
        }
        return a;
    }

    private static JSONArray cpArr(JSONArray a) {
        if (a == null) {
            return null;
        }
        try {
            JSONArray out = JSON.parseArray(jsonText(a));
            return out == null ? new JSONArray() : out;
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    /** 当前节点是否为敌袭目标：main.enemy.enemyRush 任一 entry.path 包含 nodeId。 */
    private static boolean isEnemyRush(Ctx c, String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) {
            return false;
        }
        JSONObject er = asObject(dig(c.state, "main", "enemy", "enemyRush"));
        if (er == null) {
            return false;
        }
        for (String k : er.keySet()) {
            JSONObject e = asObject(er.get(k));
            if (e == null) {
                continue;
            }
            JSONArray path = asArray(e.get("path"));
            if (path != null && path.contains(nodeId)) {
                return true;
            }
        }
        return false;
    }
}
