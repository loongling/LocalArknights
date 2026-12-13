package com.hypergryph.arknights.core.shop;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.Calendar;
import java.util.TimeZone;

public final class PeriodicShopReset {

    private static final int RESET_HOUR = 4;
    /** 官服口径：所有周期重置按北京时间 04:00 切日/周/月（原来用 JVM 默认时区，
     *  服务器跑 UTC 时周重置会晚 8 小时） */
    private static final TimeZone SHANGHAI = TimeZone.getTimeZone("Asia/Shanghai");

    private PeriodicShopReset() {
    }

    private static Calendar calendar(long epochSecond, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(epochSecond * 1000L);
        return c;
    }

    private static long shiftByResetHour(long epochSecond) {
        return epochSecond - RESET_HOUR * 3600L;
    }

    public static long weekIndex(long epochSecond) {
        TimeZone tz = SHANGHAI;
        Calendar c = calendar(shiftByResetHour(epochSecond), tz);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        int dow = c.get(Calendar.DAY_OF_WEEK);          // 1=周日 … 7=周六
        int sinceMonday = (dow + 5) % 7;                // 周一=0 … 周日=6
        c.add(Calendar.DAY_OF_YEAR, -sinceMonday);
        return c.getTimeInMillis() / 1000L;
    }

    public static long monthIndex(long epochSecond) {
        Calendar c = calendar(shiftByResetHour(epochSecond), SHANGHAI);
        return (long) c.get(Calendar.YEAR) * 100L + (c.get(Calendar.MONTH) + 1);
    }

    public static long secondsToNextWeeklyReset(long epochSecond) {
        return weekIndex(epochSecond) + 7 * 86400L + RESET_HOUR * 3600L - epochSecond;
    }

    public static long secondsToNextMonthlyReset(long epochSecond) {
        TimeZone tz = SHANGHAI;
        Calendar c = calendar(shiftByResetHour(epochSecond), tz);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.MONTH, 1);
        return c.getTimeInMillis() / 1000L + RESET_HOUR * 3600L - epochSecond;
    }

    public static boolean resetIfNeeded(JSONObject userData) {
        if (userData == null) {
            return false;
        }
        JSONObject shop = userData.getJSONObject("shop");
        if (shop == null) {
            return false;
        }
        JSONObject gp = shop.getJSONObject("GP");

        JSONObject periodic = userData.getJSONObject("periodicShop");
        if (periodic == null) {
            periodic = new JSONObject(true);
            userData.put("periodicShop", periodic);
        }

        long now = System.currentTimeMillis() / 1000L;
        long week = weekIndex(now);
        long month = monthIndex(now);
        boolean changed = false;

        // 周礼包
        JSONObject weekly = gp == null ? null : gp.getJSONObject("weekly");
        if (weekly != null && periodic.getLongValue("weeklyResetAt") != week) {
            weekly.put("info", new JSONArray());
            String groupId = currentGroupId("weeklyGroup");
            if (groupId != null) {
                weekly.put("curGroupId", groupId);
            }
            periodic.put("weeklyResetAt", week);
            changed = true;
            ArknightsApplication.LOGGER.info("[shop] 周礼包商店已重置（week={}，下次 {} 秒后）",
                    week, secondsToNextWeeklyReset(now));
        }

        // 月礼包 + 月度凭证店（old6/02 二.1）
        if (periodic.getLongValue("monthlyResetAt") != month) {
            JSONObject monthly = gp == null ? null : gp.getJSONObject("monthly");
            if (monthly != null) {
                monthly.put("info", new JSONArray());
                String groupId = currentGroupId("monthlyGroup");
                if (groupId != null) {
                    monthly.put("curGroupId", groupId);
                }
            }
            // 资质凭证店（LS）：档位回退到基础组、累计消耗与当月限购清零
            resetLowShop(shop);
            // 黄票店（HS）与中坚凭证店（CLASSIC）：清空当月限购记录
            clearInfo(shop, "HS");
            clearInfo(shop, "CLASSIC");
            periodic.put("monthlyResetAt", month);
            changed = true;
            ArknightsApplication.LOGGER.info("[shop] 月度礼包/资质凭证店/黄票店/中坚凭证店已重置"
                    + "（month={}，下次 {} 秒后）", month, secondsToNextMonthlyReset(now));
        }

        return changed;
    }

    /**
     * 资质凭证店（LS）月度重置：
     * <ul>
     *   <li>{@code curGroupId} 回到 {@code groupsInfo} 里 {@code lggThreshold} 最小的基础档
     *       （官方存档格式是 {@code lggShdShopnumber92_Group_1}，即「店号_Group_档位」，
     *       不是硬编码的 lggGroup1）；{@code curShopId} 同步为店号；</li>
     *   <li>{@code info} 清空（限购额度刷新）；</li>
     *   <li>{@code lggCostTotal}（当月累计消耗，决定档位）清零，否则下一次打开商店
     *       {@code refreshLowShopGroup} 会按旧累计值立刻把档位推回去，等于没重置。</li>
     * </ul>
     */
    private static void resetLowShop(JSONObject shop) {
        JSONObject ls = shop.getJSONObject("LS");
        if (ls == null) {
            ls = new JSONObject(true);
            shop.put("LS", ls);
        }
        String baseGroup = baseLowGroupId();
        if (baseGroup != null) {
            ls.put("curGroupId", baseGroup);
            int idx = baseGroup.indexOf("_Group");
            if (idx > 0) {
                ls.put("curShopId", baseGroup.substring(0, idx));
            }
        }
        ls.put("info", new JSONArray());
        ls.put("lggCostTotal", 0);
    }

    /** LowGoodList.groupsInfo 里 lggThreshold 最小（基础档）的 groupId */
    private static String baseLowGroupId() {
        try {
            JSONObject low = ArknightsApplication.LowGoodList;
            JSONArray groups = low == null ? null : low.getJSONArray("groupsInfo");
            if (groups == null || groups.isEmpty()) {
                return null;
            }
            String best = null;
            int bestThreshold = Integer.MAX_VALUE;
            for (int i = 0; i < groups.size(); i++) {
                JSONObject g = groups.getJSONObject(i);
                if (g == null) {
                    continue;
                }
                String groupId = g.getString("groupId");
                int threshold = g.getIntValue("lggThreshold");
                if (groupId != null && threshold < bestThreshold) {
                    bestThreshold = threshold;
                    best = groupId;
                }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** 清空某凭证店的当月限购记录（保持 {"curShopId","info","progressInfo"} 节点形状） */
    private static void clearInfo(JSONObject shop, String shopKey) {
        JSONObject node = shop.getJSONObject(shopKey);
        if (node == null) {
            node = new JSONObject(true);
            node.put("curShopId", "");
            node.put("info", new JSONArray());
            node.put("progressInfo", new JSONObject(true));
            shop.put(shopKey, node);
            return;
        }
        node.put("info", new JSONArray());
    }

    private static String currentGroupId(String node) {
        try {
            JSONObject gp = ArknightsApplication.GPGoodList;
            JSONObject group = gp == null ? null : gp.getJSONObject(node);
            return group == null ? null : group.getString("groupId");
        } catch (Exception e) {
            return null;
        }
    }
}
