package com.hypergryph.arknights.core.dao;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.List;
import java.util.Map;

/**
 * 卫戍协议「波次配置」表。
 *
 * 客户端 op302（玩家状态/波次下发）需要知道每一回合用哪个战场、哪个 Boss、是否特殊准备；
 * 这些原本散落在 activity_table.json 的
 * {@code activity.AUTOCHESS.act3autochess.<version>.battleDataDict[modeId][round]} 里。
 *
 * 为了让对局服能直接查，落成一张表：
 *   autochessWave(modeId, round, sortId, levelId, bossId, isSpPrepare)
 * 首次启动时从 activity_table 导入（{@link #seedFromActivityTable}），之后以库为准。
 */
public class autochessWaveDao {

    /** 当前使用的赛季版本（与客户端 act3autochess 一致） */
    public static final String ACT_ID = "act3autochess";

    public autochessWaveDao() {
    }

    public static int insertTable() {
        String sql = "CREATE TABLE IF NOT EXISTS `autochessWave` (\n"
                + "  `modeId`      VARCHAR(64) NOT NULL COMMENT 'mode_multi_* / mode_single_*',\n"
                + "  `round`       INT         NOT NULL COMMENT '回合号 1..N',\n"
                + "  `sortId`      INT         NOT NULL DEFAULT 0 COMMENT '同回合内的第几个战场',\n"
                + "  `levelId`     VARCHAR(128) NULL    COMMENT 'Activities/ACT3AUTOCHESS/level_xxx',\n"
                + "  `bossId`      VARCHAR(64)  NULL    COMMENT 'Boss 轮才有',\n"
                + "  `isSpPrepare` TINYINT      NOT NULL DEFAULT 0 COMMENT '是否特殊准备回合',\n"
                + "  PRIMARY KEY (`modeId`, `round`, `sortId`),\n"
                + "  KEY `idx_mode_round` (`modeId`, `round`)\n"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;";
        return ArknightsApplication.jdbcTemplate.update(sql);
    }

    /** 该模式该回合的战场列表（按 sortId） */
    public static List<Map<String, Object>> listByRound(String modeId, int round) {
        String sql = "SELECT * FROM `autochessWave` WHERE `modeId` = ? AND `round` = ? ORDER BY `sortId`";
        return ArknightsApplication.jdbcTemplate.queryForList(sql, modeId, round);
    }

    /** 该模式全部回合（用于校验导入是否完整） */
    public static List<Map<String, Object>> listByMode(String modeId) {
        String sql = "SELECT * FROM `autochessWave` WHERE `modeId` = ? ORDER BY `round`, `sortId`";
        return ArknightsApplication.jdbcTemplate.queryForList(sql, modeId);
    }

    public static int count() {
        try {
            Integer n = ArknightsApplication.jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM `autochessWave`", Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return -1;
        }
    }

    public static int upsert(String modeId, int round, int sortId, String levelId,
                             String bossId, boolean isSpPrepare) {
        String sql = "INSERT INTO `autochessWave` (`modeId`,`round`,`sortId`,`levelId`,`bossId`,`isSpPrepare`) "
                + "VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE `levelId`=VALUES(`levelId`), "
                + "`bossId`=VALUES(`bossId`), `isSpPrepare`=VALUES(`isSpPrepare`)";
        return ArknightsApplication.jdbcTemplate.update(sql, modeId, round, sortId, levelId,
                bossId, isSpPrepare ? 1 : 0);
    }

    /**
     * 首次启动时从 activity_table.json 导入波次配置。
     * 数据位置：{@code activity.AUTOCHESS.act3autochess.<version>.battleDataDict[modeId][round]}
     * = [{levelId, bossId, isSpPrepare}, ...]
     *
     * @return 导入条数（库非空时直接返回 0）
     */
    public static int seedFromActivityTable() {
        if (count() > 0) {
            return 0;
        }
        JSONObject table;
        try {
            java.nio.file.Path path = java.nio.file.Paths.get(
                    System.getProperty("user.dir"), "data/excel/activity_table.json");
            table = JSONObject.parseObject(new String(java.nio.file.Files.readAllBytes(path),
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess] 读取 activity_table.json 失败: {}", e.toString());
            return 0;
        }
        try {
            JSONObject act = table.getJSONObject("activity");
            JSONObject auto = act == null ? null : act.getJSONObject("AUTOCHESS");
            JSONObject season = auto == null ? null : auto.getJSONObject(ACT_ID);
            if (season == null) {
                ArknightsApplication.LOGGER.warn("[autochess] activity_table 里没有 {} 段", ACT_ID);
                return 0;
            }
            // 取版本号最大的那一份（V3_1 / V3_1_1 → 用 V3_1_1）
            String useVersion = null;
            for (String v : season.keySet()) {
                if (useVersion == null || v.compareTo(useVersion) > 0) {
                    useVersion = v;
                }
            }
            JSONObject node = useVersion == null ? null : season.getJSONObject(useVersion);
            JSONObject battleData = node == null ? null : node.getJSONObject("battleDataDict");
            if (battleData == null) {
                ArknightsApplication.LOGGER.warn("[autochess] {} 里没有 battleDataDict", useVersion);
                return 0;
            }
            int inserted = 0;
            for (String modeId : battleData.keySet()) {
                JSONObject byRound = battleData.getJSONObject(modeId);
                if (byRound == null) {
                    continue;
                }
                for (String roundKey : byRound.keySet()) {
                    int round;
                    try {
                        round = Integer.parseInt(roundKey);
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    JSONArray list = byRound.getJSONArray(roundKey);
                    if (list == null) {
                        continue;
                    }
                    for (int i = 0; i < list.size(); i++) {
                        JSONObject one = list.getJSONObject(i);
                        if (one == null) {
                            continue;
                        }
                        upsert(modeId, round, i, one.getString("levelId"),
                                one.getString("bossId"), one.getBooleanValue("isSpPrepare"));
                        inserted++;
                    }
                }
            }
            ArknightsApplication.LOGGER.info("[autochess] 波次配置已导入 {} 条（版本 {}，{} 个模式）",
                    inserted, useVersion, battleData.size());
            return inserted;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[autochess] 波次配置导入失败: {}", e.toString());
            return 0;
        }
    }
}
