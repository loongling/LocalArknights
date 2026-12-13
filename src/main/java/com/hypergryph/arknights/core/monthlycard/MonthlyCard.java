package com.hypergryph.arknights.core.monthlycard;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 月卡（每月寻访组合包 / monthlySub）。
 *
 * 数据来源：
 *   data/shop/GPGoodList.json 的 monthlySub[0]：
 *     {"goodId":"GP_mCard_1","displayName":"月卡","cardId":"mCard_1","currencyUnit":"CASH","price":30,
 *      "items":[{"id":"4002","count":6,"type":"DIAMOND"}],              ← 购买立刻给 6 至纯源石
 *      "dailyBonus":[{"id":"4003","count":200,"type":"DIAMOND_SHD"},    ← 每天 200 合成玉
 *                    {"id":"ap_supply_lt_80","count":1,"type":"AP_SUPPLY"}]}  ← 每天 1 个 80 理智药
 *
 *   data/excel/checkin_table.json 的 monthlySubItem（ArknightsApplication.monthlyPass）：
 *     mCard_1 → [ {groupId, startTime, endTime, items[]}, ... ]          ← 按时间段区分的每日奖励
 *
 * 玩家状态字段（status）：
 *   monthlySubscriptionStartTime / monthlySubscriptionEndTime / tipMonthlyCardExpireTs
 *
 * 每日奖励用 userData.localMonthlySub.lastGrantDay（yyyyMMdd）做去重标记，
 * （**不能**写 userData.monthlySub：客户端里 PlayerMonthlySub.lastGrantTs 是
 *   Dictionary<string, PlayerMonthlySubPer>，写成数字会让 /account/syncData 反序列化失败 → 身份同步失败 30000）
 * 因为 status 里没有官方对应的字段；多出来的未知键客户端会忽略。
 */
public final class MonthlyCard {

    /** 月卡时长（天） */
    public static final int DURATION_DAYS = 30;

    /**
     * 官服日历时区：{@code Asia/Shanghai}（old5/06）。
     *
     * <p>月卡「每天一次」领取、到期展示一律按东八区切日，**不能**用 JVM 默认时区
     * （服务器跑 UTC 时会整体错 8 小时）。切日口径与签到模块
     * {@code checkCanCheckIn.checkInDayIndex} 一致：先按东八区，再减 4 小时取日期。
     */
    public static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");

    /** 官服每日切日小时（04:00），与签到/周期商店保持一致 */
    public static final int RESET_HOUR = 4;

    private MonthlyCard() {
    }

    /** 取 status 节点；缺失时补建，避免空存档买月卡/发奖 NPE（old5/06：月卡 500） */
    private static JSONObject ensureStatus(JSONObject userData) {
        if (userData == null) {
            return null;
        }
        JSONObject status = userData.getJSONObject("status");
        if (status == null) {
            status = new JSONObject(true);
            userData.put("status", status);
        }
        return status;
    }

    /**
     * 取 consumable 节点；{@code "consumable": null} 或节点缺失时补建成空对象。
     *
     * <p>月卡每日奖励里的 80 理智顶液走 {@code processArray} 的 T=5 分支，
     * 那里会无条件解引用 {@code user.consumable}；节点为 null 时直接 NPE，
     * 表现为买月卡 / 领月卡奖励 500（old5/06）。
     */
    public static JSONObject ensureConsumable(JSONObject userData) {
        if (userData == null) {
            return null;
        }
        JSONObject consumable = userData.getJSONObject("consumable");
        if (consumable == null) {
            consumable = new JSONObject(true);
            userData.put("consumable", consumable);
        }
        return consumable;
    }

    /**
     * 清掉「空消耗品桶」外壳，例如 {@code "ap_supply_lt_80": {}} 或桶内 {@code "1": {}}。
     *
     * <p>这种空壳会被 {@code containsKey} 误判成「已持有」，接着取槽位对象得到 null → NPE。
     * 发奖前删掉空壳，让 processArray 走「新建合法槽位」分支重建（old5/06）。
     */
    public static void dropEmptyConsumableBucket(JSONObject userData, String itemId) {
        if (itemId == null) {
            return;
        }
        JSONObject consumable = ensureConsumable(userData);
        if (consumable == null) {
            return;
        }
        JSONObject bucket = consumable.getJSONObject(itemId);
        if (bucket == null) {
            return;
        }
        boolean hasRealSlot = false;
        for (String slotKey : new java.util.ArrayList<>(bucket.keySet())) {
            Object slot = bucket.get(slotKey);
            if (slot instanceof JSONObject && ((JSONObject) slot).containsKey("count")) {
                hasRealSlot = true;
            } else {
                bucket.remove(slotKey);       // 没有 count 的空壳槽位
            }
        }
        if (!hasRealSlot) {
            consumable.remove(itemId);        // 整个桶都是空壳 → 删掉重建
        }
    }

    /** 在 GPGoodList 里递归找 goodId 对应的商品 */
    public static JSONObject findGood(String goodId) {
        if (goodId == null || goodId.isEmpty()) {
            return null;
        }
        JSONObject list = ArknightsApplication.GPGoodList;
        if (list == null) {
            return null;
        }
        return findGoodIn(list, goodId);
    }

    private static JSONObject findGoodIn(Object node, String goodId) {
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.size(); i++) {
                JSONObject found = findGoodIn(arr.get(i), goodId);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        if (!(node instanceof JSONObject)) {
            return null;
        }
        JSONObject obj = (JSONObject) node;
        if (goodId.equals(obj.getString("goodId"))) {
            return obj;
        }
        for (String key : obj.keySet()) {
            JSONObject found = findGoodIn(obj.get(key), goodId);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** 是否月卡类商品（带 cardId） */
    public static boolean isMonthlyCard(JSONObject good) {
        return good != null && good.getString("cardId") != null;
    }

    /**
     * 激活/续期月卡：从 max(现在, 当前到期时间) 起算，加 30 天。
     * @return 新的到期时间
     */
    public static long activate(JSONObject userData, long nowTs) {
        // status 缺失时补建（空存档 / 首次购买），避免 NPE
        JSONObject status = ensureStatus(userData);
        if (status == null) {
            return 0L;
        }
        long curEnd = status.getLongValue("monthlySubscriptionEndTime");
        long curStart = status.getLongValue("monthlySubscriptionStartTime");
        // 到期时间按 epoch 秒累加：Asia/Shanghai 无夏令时，30 * 86400 与「官服日 04:00」切日等价
        long base = Math.max(nowTs, curEnd);
        long newEnd = base + DURATION_DAYS * 86400L;
        if (curStart <= 0) {
            status.put("monthlySubscriptionStartTime", nowTs);
        }
        status.put("monthlySubscriptionEndTime", newEnd);
        status.put("tipMonthlyCardExpireTs", newEnd);
        return newEnd;
    }

    /** 订阅是否生效中 */
    public static boolean isActive(JSONObject userData, long nowTs) {
        JSONObject status = userData == null ? null : userData.getJSONObject("status");
        if (status == null) {
            return false;
        }
        return status.getLongValue("monthlySubscriptionStartTime") > 0
                && status.getLongValue("monthlySubscriptionEndTime") > nowTs;
    }

    /**
     * 预测"激活一张月卡 + 发当天奖励"之后 status 会变成什么样（不改动数据）。
     * 供 delta 构造使用：handleModifiedBuild 在真正写入之前就要把增量拼出来。
     */
    public static JSONObject planStatusDelta(JSONObject userData, String cardId, long nowTs) {
        JSONObject delta = new JSONObject(true);
        JSONObject status = userData == null ? null : userData.getJSONObject("status");
        if (status == null) {
            return delta;
        }
        long curStart = status.getLongValue("monthlySubscriptionStartTime");
        long curEnd = status.getLongValue("monthlySubscriptionEndTime");
        long newEnd = Math.max(nowTs, curEnd) + DURATION_DAYS * 86400L;
        if (curStart <= 0) {
            delta.put("monthlySubscriptionStartTime", nowTs);
        }
        delta.put("monthlySubscriptionEndTime", newEnd);
        delta.put("tipMonthlyCardExpireTs", newEnd);

        // 激活后一定处于生效中；当天没发过就会有每日奖励
        JSONObject sub = userData.getJSONObject("localMonthlySub");
        boolean grantedToday = sub != null && sub.getIntValue("lastGrantDay") == dayIndex(nowTs);
        if (!grantedToday) {
            JSONArray items = dailyItems(cardId, nowTs);
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String type = item.getString("type");
                    int count = item.getIntValue("count");
                    if ("DIAMOND_SHD".equals(type)) {
                        delta.put("diamondShard", status.getIntValue("diamondShard") + count);
                    } else if ("DIAMOND".equals(type)) {
                        delta.put("androidDiamond", status.getIntValue("androidDiamond") + count);
                        delta.put("iosDiamond", status.getIntValue("iosDiamond") + count);
                    } else if ("GOLD".equals(type)) {
                        delta.put("gold", status.getIntValue("gold") + count);
                    }
                }
            }
        }
        return delta;
    }

    /** 预测激活一张月卡之后 inventory 会变成什么样（目前只有理智药这种堆叠物品） */
    public static JSONObject planInventoryDelta(JSONObject userData, String cardId, long nowTs) {
        JSONObject delta = new JSONObject(true);
        JSONObject status = userData == null ? null : userData.getJSONObject("status");
        JSONObject inventory = userData == null ? null : userData.getJSONObject("inventory");
        if (status == null || inventory == null) {
            return delta;
        }
        JSONObject sub = userData.getJSONObject("localMonthlySub");
        if (sub != null && sub.getIntValue("lastGrantDay") == dayIndex(nowTs)) {
            return delta;               // 今天已经发过
        }
        JSONArray items = dailyItems(cardId, nowTs);
        if (items == null) {
            return delta;
        }
        for (int i = 0; i < items.size(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (item == null || !"AP_SUPPLY".equals(item.getString("type"))) {
                continue;
            }
            String id = item.getString("id");
            delta.put(id, inventory.getIntValue(id) + item.getIntValue("count"));
        }
        return delta;
    }

    /** 剩余天数（向上取整，已过期返回 0） */
    public static int remainingDays(JSONObject userData, long nowTs) {
        JSONObject status = userData == null ? null : userData.getJSONObject("status");
        if (status == null) {
            return 0;
        }
        long end = status.getLongValue("monthlySubscriptionEndTime");
        if (end <= nowTs) {
            return 0;
        }
        return (int) Math.ceil((end - nowTs) / 86400.0);
    }

    /**
     * 发放当日月卡奖励（每天一次）。
     *
     * 调用点：/user/checkIn —— 客户端 CheckInResponse 的 subscriptionRewards 就是月卡奖励，
     * 所以必须和签到一起发，不能放在登录里（登录不发不会有弹窗）。
     *
     * @return 实际发放的物品列表（ItemModel: {type,id,count}），没发就是空数组
     */
    public static JSONArray grantDailyBonus(JSONObject userData, String cardId) {
        JSONArray sink = new JSONArray();
        if (userData == null) {
            return sink;
        }
        long nowTs = ArknightsApplication.getTimestamp();
        if (!isActive(userData, nowTs)) {
            return sink;
        }
        // 空消耗品桶兜底（old5/06）：status / consumable 缺失时先补建，
        // 否则下面 processArray 的 T=5（AP_SUPPLY）分支会直接 NPE → 月卡发奖 500
        ensureStatus(userData);
        ensureConsumable(userData);

        int today = dayIndex(nowTs);
        JSONObject sub = userData.getJSONObject("localMonthlySub");
        if (sub == null) {
            sub = new JSONObject(true);
            userData.put("localMonthlySub", sub);
        }
        if (sub.getIntValue("lastGrantDay") == today) {
            return sink;                // 今天已经发过
        }

        JSONArray items = dailyItems(cardId, nowTs);
        if (items == null || items.isEmpty()) {
            ArknightsApplication.LOGGER.warn("[monthlycard] 找不到每日奖励定义（cardId={}）", cardId);
            return sink;
        }

        // 和商店/礼包走同一条入账通道（processArray），不再用 Admin.GM_GiveItem
        for (int i = 0; i < items.size(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (item == null) {
                continue;
            }
            JSONObject grant = new JSONObject(true);
            grant.put("id", item.getString("id"));
            grant.put("type", item.getString("type"));
            grant.put("count", item.getIntValue("count"));

            // 理智药这类走 consumable 的物品：先把「空壳桶」清掉，避免下游误判成已持有
            String type = item.getString("type");
            String id = item.getString("id");
            if ("AP_SUPPLY".equalsIgnoreCase(type == null ? "" : type.trim())
                    || (id != null && id.startsWith("ap_supply"))) {
                dropEmptyConsumableBucket(userData, id);
            }

            try {
                com.hypergryph.arknights.core.work.processArray
                        .handleUserDataChange(grant, userData, 0L, 0);
                sink.add(grant);
            } catch (RuntimeException e) {
                // 单件入账失败只跳过该件并告警，绝不让 /user/checkIn 或买月卡整体 500
                ArknightsApplication.LOGGER.warn("[monthlycard] 每日奖励入账失败，跳过 item={} err={}",
                        grant.toJSONString(), e.toString());
            }
        }
        // 无论单件是否成功都标记今天已发：否则坏存档会每次请求都重复 500
        sub.put("lastGrantDay", today);
        sub.put("lastGrantTs", nowTs);
        ArknightsApplication.LOGGER.info("[monthlycard] 发放每日奖励 {} 项: {}", sink.size(), sink.toJSONString());
        return sink;
    }

    /**
     * 取当前时间段生效的每日奖励。
     * 优先用 checkin_table.monthlySubItem（按 startTime/endTime 分档），
     * 取不到再退回 GPGoodList 里该商品的 dailyBonus。
     */
    public static JSONArray dailyItems(String cardId, long nowTs) {
        JSONObject monthlyPass = ArknightsApplication.monthlyPass;
        if (monthlyPass != null && cardId != null) {
            JSONArray groups = monthlyPass.getJSONArray(cardId);
            if (groups != null) {
                for (int i = 0; i < groups.size(); i++) {
                    JSONObject group = groups.getJSONObject(i);
                    if (group == null) {
                        continue;
                    }
                    long start = group.getLongValue("startTime");
                    long end = group.getLongValue("endTime");
                    if (nowTs >= start && nowTs <= end) {
                        JSONArray items = group.getJSONArray("items");
                        if (items != null && !items.isEmpty()) {
                            return items;
                        }
                    }
                }
            }
        }
        // 回退：GPGoodList 里的 dailyBonus
        if (cardId != null) {
            JSONObject good = findGoodByCardId(cardId);
            if (good != null) {
                return good.getJSONArray("dailyBonus");
            }
        }
        return null;
    }

    /** 按 cardId 找月卡商品 */
    public static JSONObject findGoodByCardId(String cardId) {
        JSONObject list = ArknightsApplication.GPGoodList;
        JSONArray subs = list == null ? null : list.getJSONArray("localMonthlySub");
        if (subs == null) {
            return null;
        }
        for (int i = 0; i < subs.size(); i++) {
            JSONObject good = subs.getJSONObject(i);
            if (good != null && cardId.equals(good.getString("cardId"))) {
                return good;
            }
        }
        return null;
    }

    /** 当前月卡商品的 cardId（默认 mCard_1） */
    public static String currentCardId() {
        JSONObject list = ArknightsApplication.GPGoodList;
        JSONArray subs = list == null ? null : list.getJSONArray("localMonthlySub");
        if (subs != null && !subs.isEmpty()) {
            JSONObject first = subs.getJSONObject(0);
            if (first != null && first.getString("cardId") != null) {
                return first.getString("cardId");
            }
        }
        // checkin_table.currentMonthlySubId 也可作为兜底
        return "mCard_1";
    }

    /**
     * 本地日期 yyyyMMdd，用于「每天一次」去重。
     * <p>
     * 必须按官服口径：Asia/Shanghai + 每日 04:00 切日（old5/06 统一时区）。
     * 原来用 {@code Calendar.getInstance()}（JVM 默认时区、00:00 切日）：
     * 服务器跑在 UTC 时会在北京 08:00 才翻页，且 00:00~04:00 领奖会被算成「新的一天」。
     * 现在与签到模块 {@code checkCanCheckIn.checkInDayIndex} 同一口径，只在这里转成
     * 存档沿用的 yyyyMMdd 整数（老存档的 lastGrantDay 格式不变）。
     */
    private static int dayIndex(long ts) {
        LocalDate d = Instant.ofEpochSecond(ts)
                .atZone(CN_ZONE)
                .minusHours(RESET_HOUR)
                .toLocalDate();
        return d.getYear() * 10000 + d.getMonthValue() * 100 + d.getDayOfMonth();
    }

    /**
     * 对比「变更前的 JSON 快照」和当前对象，返回变化的键。
     * 用于构造 playerDataDelta.modified（只下发改动字段）。
     */
    public static JSONObject diff(String beforeJson, JSONObject after) {
        JSONObject delta = new JSONObject(true);
        if (after == null) {
            return delta;
        }
        JSONObject before = null;
        try {
            before = JSONObject.parseObject(beforeJson);
        } catch (Exception ignored) {
        }
        for (String key : after.keySet()) {
            Object now = after.get(key);
            Object old = before == null ? null : before.get(key);
            if (old == null ? now != null : !old.equals(now)) {
                delta.put(key, now);
            }
        }
        return delta;
    }
}
