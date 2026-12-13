package com.hypergryph.arknights.core.shop;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.monthlycard.MonthlyCard;
import com.hypergryph.arknights.core.work.processArray;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 礼包发放（GP 商店 / 支付确认共用）。
 *
 * <p><b>防双发（old5/06 第 3 条）</b>：
 * {@code processArray.handleModifiedBuild} 是「边算增量边写存档」的实现——
 * T=2 材料、T=3 限定券、T=5 消耗品、T=15 贴纸、T=17 特辑页都会直接修改 {@code userData}；
 * 再叠加一次真正入账的 {@code handleUserDataChange} 就等于发了两份
 * （最典型：已持有的材料数量被 ×2）。
 *
 * <p>现在只调用一次 {@code handleUserDataChange} 真正入账；增量改为
 * 「发放前后对 {@link #SNAPSHOT_NODES} 做深拷贝快照 + {@link MonthlyCard#diff} 求差异」，
 * 因此 {@code playerDataDelta.modified} 里每个键都是发放后的<b>最终值</b>，不会重复累加。
 */
public final class GPGoodGrant {

    /**
     * 参与「发放前 / 发放后」快照差异的存档节点（物品与月卡发放可能写到的全部节点）。
     *
     * <ul>
     *   <li>{@code status} —— 龙门币 / 合成玉 / 至纯源石 / 各类凭证 / 月卡订阅时间（T=1,4,6,10、月卡）</li>
     *   <li>{@code inventory} —— 材料等堆叠物（T=2,13,16）</li>
     *   <li>{@code consumable} —— 消耗品桶：限定寻访券（T=3）、理智药 / 券（T=5）</li>
     *   <li>{@code troop} / {@code building} / {@code dexNav} —— 干员（T=7）入账联动：干员表、基建角色、图鉴</li>
     *   <li>{@code skin} —— 时装（T=12）</li>
     *   <li>{@code gallery} —— 贴纸 / 特辑页（T=15,17）</li>
     *   <li>{@code homeTheme} / {@code background} / {@code avatar} —— 主题 / 背景 / 头像（T=9）</li>
     * </ul>
     *
     * <p>节点发放前不存在、发放后新建的（如首次写 {@code gallery}、{@code consumable}）也会下发。
     */
    private static final String[] SNAPSHOT_NODES = {
            "status", "inventory", "consumable", "troop", "building",
            "skin", "gallery", "dexNav", "homeTheme", "background", "avatar"
    };

    private GPGoodGrant() {
    }

    /** 深拷贝快照：node → JSON 字符串，与 userData 完全脱钩，避免后续原地写入污染基准 */
    private static Map<String, String> snapshot(JSONObject userData) {
        Map<String, String> snapshot = new LinkedHashMap<>();
        if (userData == null) {
            return snapshot;
        }
        for (String node : SNAPSHOT_NODES) {
            JSONObject obj = userData.getJSONObject(node);
            if (obj != null) {
                snapshot.put(node, obj.toJSONString());
            }
        }
        return snapshot;
    }

    /**
     * 发放结束后对比快照，把发生变化的节点以 {@link MonthlyCard#diff}（按键求差异）合并进 modified。
     * 用 mergeNode 合并而不是整体覆盖，避免抹掉调用方已经放进去的增量（如支付/商店扣费）。
     */
    private static void mergeDiff(JSONObject modified, JSONObject userData,
                                  Map<String, String> before) {
        if (modified == null || userData == null) {
            return;
        }
        for (String node : SNAPSHOT_NODES) {
            JSONObject now = userData.getJSONObject(node);
            if (now == null) {
                continue;
            }
            JSONObject delta = MonthlyCard.diff(before.get(node), now);
            if (!delta.isEmpty()) {
                ShopPurchase.mergeNode(modified, node, delta);
            }
        }
    }

    /**
     * 兜底建好 processArray 入账时无条件解引用的基础节点。
     * 空消耗品桶 / null 节点会让 T=3、T=5 分支 NPE（old5/06 月卡 500 的同类根因）。
     */
    private static void ensureBaseNodes(JSONObject userData) {
        if (userData == null) {
            return;
        }
        ensureObject(userData, "status");
        ensureObject(userData, "inventory");
        ensureObject(userData, "consumable");
    }

    private static void ensureObject(JSONObject userData, String node) {
        if (userData.getJSONObject(node) == null) {
            userData.put(node, new JSONObject(true));
        }
    }

    public static JSONArray grant(JSONObject userData, JSONObject good, long uid, JSONObject modified) {
        String goodId = good == null ? null : good.getString("goodId");
        JSONArray items = good == null ? null : good.getJSONArray("items");
        // receiveItems 回显：先深拷贝一份，回给客户端的内容与存档互不影响
        JSONArray echo = items == null ? new JSONArray() : JSONObject.parseArray(items.toJSONString());

        if (userData == null) {
            return echo;
        }
        ensureBaseNodes(userData);

        // ① 发放前：深拷贝快照（作为 modified 的差异基准）
        Map<String, String> before = snapshot(userData);

        // ② 真正入账：只调用 handleUserDataChange 一次（它才是写存档的那一支）
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                JSONObject item = items.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                int kind = ArknightsApplication.checkCheckInItemType(item.getString("type"));
                if (kind < 0) {
                    ArknightsApplication.LOGGER.warn(
                            "[shop] 类型 {} 未实现入账（goodId={} id={} count={}）",
                            item.getString("type"), goodId, item.getString("id"),
                            item.getIntValue("count"));
                }
                // 第五个参数收集需要回给客户端的物品（干员的 charGet 就在里面）
                processArray.handleUserDataChange(item, userData, uid, i, echo);
            }
        }

        long nowTs = System.currentTimeMillis() / 1000L;

        // ③ 月卡本体（带 cardId 的）：订阅字段 + 当天每日奖励；delta 全部交给末尾快照差异
        if (MonthlyCard.isMonthlyCard(good)) {
            String cardId = good.getString("cardId");
            long newEnd = MonthlyCard.activate(userData, nowTs);
            MonthlyCard.grantDailyBonus(userData, cardId);
            ArknightsApplication.LOGGER.info("[shop] uid={} 购买月卡 {}，到期 {}（剩余 {} 天）",
                    uid, goodId, newEnd, MonthlyCard.remainingDays(userData, nowTs));
        }

        // ④ 采购记录（月卡可重复购买，gpShopPath 返回 null）
        String[] path = ShopPurchase.gpShopPath(goodId);
        if (path != null) {
            ShopPurchase.recordPurchase(modified, userData, path, goodId, 1, null, 0);
            if ("weekly".equals(path[1])) {
                JSONObject weekly = ArknightsApplication.GPGoodList.getJSONObject("weeklyGroup");
                ShopPurchase.setCurGroupId(modified, userData, path, weekly == null ? null : weekly.getString("groupId"));
            } else if ("monthly".equals(path[1])) {
                JSONObject monthly = ArknightsApplication.GPGoodList.getJSONObject("monthlyGroup");
                ShopPurchase.setCurGroupId(modified, userData, path, monthly == null ? null : monthly.getString("groupId"));
            }
        }

        // ⑤ 发放后：快照差异 → modified（每个键只出现最终值，不会二次累加）
        mergeDiff(modified, userData, before);

        return echo;
    }
}
