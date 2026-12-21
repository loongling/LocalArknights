package com.hypergryph.arknights.core.dao;

import com.hypergryph.arknights.ArknightsApplication;

import java.util.List;
import java.util.Map;

/**
 * 2026-12-21：卫戍协议「邀请好友」HTTP 持久化（官方 2612211300 抓包）。
 *
 * <pre>
 *   POST /invite/sendInvite        {inviteId, inviteType, toUid}
 *   POST /invite/refreshInviteList {inviteId, inviteType}
 *   POST /invite/processInvite     {inviteId, inviteType, fromUid, fromIdx, operate}
 * </pre>
 *
 * 邀请记录挂在收件人 toUid 名下：fromIdx = 收件人列表里的序号（客户端 processInvite 原样回传），
 * msg = ["&lt;发件人当前 teamId&gt;"]；收件人接受后客户端再调 /autoChessPerm/joinTeam 加入该 teamId。
 */
public class autochessInviteDao {

    private static volatile boolean tableReady = false;

    public static synchronized void ensureTable() {
        if (tableReady) {
            return;
        }
        try {
            ArknightsApplication.jdbcTemplate.execute(
                    "CREATE TABLE IF NOT EXISTS `autochessInvite` (\n"
                            + "  `id`          BIGINT       NOT NULL AUTO_INCREMENT,\n"
                            + "  `inviteId`    VARCHAR(64)  NOT NULL,\n"
                            + "  `inviteType`  VARCHAR(32)  NOT NULL,\n"
                            + "  `toUid`       BIGINT       NOT NULL COMMENT '收件人',\n"
                            + "  `fromUid`     BIGINT       NOT NULL COMMENT '发件人',\n"
                            + "  `fromIdx`     INT          NOT NULL COMMENT '收件人列表序号（processInvite.fromIdx）',\n"
                            + "  `msg`         TEXT         NULL     COMMENT 'msg JSON 数组，如 [\"teamId\"]',\n"
                            + "  `ts`          BIGINT       NOT NULL,\n"
                            + "  PRIMARY KEY (`id`),\n"
                            + "  KEY `idx_to` (`toUid`,`inviteId`,`inviteType`),\n"
                            + "  KEY `idx_from` (`fromUid`)\n"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin");
            tableReady = true;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[invite] 建 autochessInvite 表失败: {}", e.toString());
        }
    }

    /** 收件人列表里的下一个序号（idx）：当前最大值 +1（空则 1）。 */
    public static int nextIdx(long toUid, String inviteId, String inviteType) {
        ensureTable();
        try {
            Integer mx = ArknightsApplication.jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(`fromIdx`),0) FROM `autochessInvite` WHERE `toUid`=? AND `inviteId`=? AND `inviteType`=?",
                    Integer.class, toUid, inviteId, inviteType);
            return (mx == null ? 0 : mx) + 1;
        } catch (Exception e) {
            return 1;
        }
    }

    /** 发送邀请：同一发件人→收件人同活动只保留最新一条（避免重复邀请刷屏）。 */
    public static int add(long toUid, long fromUid, String inviteId, String inviteType, int fromIdx, String msgJson, long ts) {
        ensureTable();
        try {
            ArknightsApplication.jdbcTemplate.update(
                    "DELETE FROM `autochessInvite` WHERE `toUid`=? AND `fromUid`=? AND `inviteId`=? AND `inviteType`=?",
                    toUid, fromUid, inviteId, inviteType);
            return ArknightsApplication.jdbcTemplate.update(
                    "INSERT INTO `autochessInvite` (`inviteId`,`inviteType`,`toUid`,`fromUid`,`fromIdx`,`msg`,`ts`) VALUES (?,?,?,?,?,?,?)",
                    inviteId, inviteType, toUid, fromUid, fromIdx, msgJson, ts);
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[invite] 写邀请失败: {}", e.toString());
            return 0;
        }
    }

    /** 收件人的待处理邀请列表（按 idx 升序）。 */
    public static List<Map<String, Object>> listByToUid(long toUid, String inviteId, String inviteType) {
        ensureTable();
        try {
            return ArknightsApplication.jdbcTemplate.queryForList(
                    "SELECT * FROM `autochessInvite` WHERE `toUid`=? AND `inviteId`=? AND `inviteType`=? ORDER BY `fromIdx` ASC, `id` ASC",
                    toUid, inviteId, inviteType);
        } catch (Exception e) {
            return java.util.Collections.emptyList();
        }
    }

    /** 处理邀请：匹配 toUid+fromUid(+fromIdx) 删除；fromIdx<=0 时按 fromUid 删。 */
    public static int remove(long toUid, long fromUid, int fromIdx, String inviteId, String inviteType) {
        ensureTable();
        try {
            if (fromIdx > 0) {
                int n = ArknightsApplication.jdbcTemplate.update(
                        "DELETE FROM `autochessInvite` WHERE `toUid`=? AND `fromUid`=? AND `fromIdx`=? AND `inviteId`=? AND `inviteType`=?",
                        toUid, fromUid, fromIdx, inviteId, inviteType);
                if (n > 0) {
                    return n;
                }
            }
            return ArknightsApplication.jdbcTemplate.update(
                    "DELETE FROM `autochessInvite` WHERE `toUid`=? AND `fromUid`=? AND `inviteId`=? AND `inviteType`=?",
                    toUid, fromUid, inviteId, inviteType);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 清理过期邀请（默认 2 小时）。 */
    public static int cleanup(long maxAgeSec) {
        ensureTable();
        try {
            long cutoff = System.currentTimeMillis() / 1000L - Math.max(60L, maxAgeSec);
            return ArknightsApplication.jdbcTemplate.update("DELETE FROM `autochessInvite` WHERE `ts` < ?", cutoff);
        } catch (Exception e) {
            return 0;
        }
    }
}
