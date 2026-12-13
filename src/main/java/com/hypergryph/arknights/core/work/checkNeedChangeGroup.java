package com.hypergryph.arknights.core.work;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

/**
 * 每月签到组判定（old6/02 一.2）。
 *
 * <p>官服 {@code data/excel/checkin_table.json → groups} 里每组都带真实时间窗
 * {@code signStartTime} / {@code signEndTime}（北京时间每月 1 日 04:00 ~ 次月 1 日 03:59），
 * 不能再靠「组 ID 末尾数字 +1」硬推（旧实现只在 id 上自增，跨月既不查时间窗，
 * 也不会在跨入新月时清空 {@code checkInHistory}，且表尾 2028-01-01 之后会越界生成假组 ID）。
 */
public final class checkNeedChangeGroup {

    private static final int RESET_HOUR = 4;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private checkNeedChangeGroup() {}

    public static int getMonthKey(long epochSecond) {
        LocalDate d = businessDate(epochSecond);
        return d.getYear() * 100 + d.getMonthValue();
    }

    public static boolean needChange(long lastLoginTime, long nowLoginTime) {
        if (lastLoginTime <= 0L) {
            return true;
        }
        return getMonthKey(nowLoginTime) > getMonthKey(lastLoginTime);
    }

    private static final Pattern PREFIX_NUM = Pattern.compile("^(.*?)(\\d+)$");

    public static String nextGroupId(String groupId) {
        if (groupId == null) return null;
        Matcher m = PREFIX_NUM.matcher(groupId);
        if (!m.matches()) {
            return groupId;
        }
        String prefix = m.group(1);
        String numStr = m.group(2);
        int width = numStr.length();
        int num = Integer.parseInt(numStr);
        int next = (num <= 0) ? 1 : num + 1;

        return prefix + String.format("%0" + width + "d", next);
    }

    // ───────────────────── old6/02 一.2：按真实时间窗取当月签到组 ─────────────────────

    /** 业务日（东八区 04:00 切日）：北京时间减 4 小时后的日期 */
    public static LocalDate businessDate(long epochSecond) {
        return Instant.ofEpochSecond(epochSecond).atZone(ZONE).minusHours(RESET_HOUR).toLocalDate();
    }

    /** 本月已经过的「04:00 业务日」天数（含当天，1~31） */
    public static int daysElapsedInMonth(long epochSecond) {
        return businessDate(epochSecond).getDayOfMonth();
    }

    /** 表尾兜底：signin101（1 月）… signin112（12 月），按业务月份循环复用 */
    private static final int FALLBACK_FIRST_NUM = 101;
    private static final int FALLBACK_LAST_NUM = 112;

    private static volatile JSONObject GROUPS_CACHE = null;
    private static volatile long GROUPS_CACHE_TS = -1L;

    private static JSONObject groupsTable() {
        long ts = ArknightsApplication.lastReloadTs;
        if (GROUPS_CACHE != null && GROUPS_CACHE_TS == ts) {
            return GROUPS_CACHE;
        }
        synchronized (checkNeedChangeGroup.class) {
            if (GROUPS_CACHE != null && GROUPS_CACHE_TS == ts) {
                return GROUPS_CACHE;
            }
            JSONObject groups = new JSONObject(true);
            try {
                String raw = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                        System.getProperty("user.dir") + "/data/excel/checkin_table.json")),
                        java.nio.charset.StandardCharsets.UTF_8);
                if (raw.startsWith("\uFEFF")) {
                    raw = raw.substring(1);
                }
                JSONObject table = JSONObject.parseObject(raw,
                        com.alibaba.fastjson.parser.Feature.OrderedField);
                JSONObject g = table == null ? null : table.getJSONObject("groups");
                if (g != null) {
                    groups = g;
                }
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[checkin] 读取 checkin_table.json 失败: {}", e.toString());
            }
            GROUPS_CACHE = groups;
            GROUPS_CACHE_TS = ts;
            return groups;
        }
    }

    /**
     * 当前生效的签到组 ID：
     * <ol>
     *   <li>按 {@code groups.<id>.signStartTime <= now <= signEndTime} 精确命中；</li>
     *   <li>命中不到（超过表内最后一组 2028-01-01 04:00 上限）时，按业务月份 1..12
     *       循环复用 {@code signin101..signin112}，永不生成越界组 ID；</li>
     *   <li>早于表首组则取表内最早一组。</li>
     * </ol>
     */
    public static String resolveActiveGroup(long nowSec) {
        JSONObject groups = groupsTable();
        String earliest = null;
        long earliestStart = Long.MAX_VALUE;
        String latest = null;
        long latestStart = Long.MIN_VALUE;
        if (groups != null) {
            for (String key : groups.keySet()) {
                JSONObject g = groups.getJSONObject(key);
                if (g == null) {
                    continue;
                }
                long start = g.getLongValue("signStartTime");
                long end = g.getLongValue("signEndTime");
                if (start > 0 && start < earliestStart) {
                    earliestStart = start;
                    earliest = key;
                }
                if (start > latestStart) {
                    latestStart = start;
                    latest = key;
                }
                if (start > 0 && end > 0 && start <= nowSec && nowSec <= end) {
                    return key;
                }
            }
        }
        if (earliest != null && nowSec < earliestStart) {
            return earliest;
        }
        int month = businessDate(nowSec).getMonthValue();
        int num = FALLBACK_FIRST_NUM + (month - 1);
        if (num < FALLBACK_FIRST_NUM) {
            num = FALLBACK_FIRST_NUM;
        }
        if (num > FALLBACK_LAST_NUM) {
            num = FALLBACK_LAST_NUM;
        }
        String fallback = "signin" + num;
        if (groups != null && groups.containsKey(fallback)) {
            return fallback;
        }
        return latest != null ? latest : null;
    }
}
