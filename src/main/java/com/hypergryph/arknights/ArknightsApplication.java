package com.hypergryph.arknights;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.core.dao.*;
import com.hypergryph.arknights.command.CommandManager;
import com.hypergryph.arknights.command.ICommandSender;
import com.hypergryph.arknights.core.file.IOTools;
import com.hypergryph.arknights.core.function.randomPwd;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import javax.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@SpringBootApplication(
        exclude = {DataSourceAutoConfiguration.class}
)
public class ArknightsApplication {
    public static final Logger LOGGER = LogManager.getLogger();
    public static JdbcTemplate jdbcTemplate = null;
    public static JSONObject serverConfig = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/config.json");
    public static boolean enableServer;
    public static JSONObject checkIn;
    public static JSONObject openServer;
    public static JSONObject monthlyPass;
    public static JSONObject DefaultSyncData;
    public static JSONObject characterJson;
    public static JSONObject roguelikeTopicTable;
    public static JSONObject roguelikeTable;
    public static JSONObject stageTable;
    public static JSONObject itemTable;
    public static JSONObject mainStage;
    /** 活动关卡解锁链（data/battle/stage.json 的 Activity 段 + 由 stage_table.unlockCondition 自动补全） */
    public static JSONObject activityStage;
    /** 别传（retro）关卡解锁链：由 retro_table.stageList 的 unlockCondition 反查得到 */
    public static JSONObject retroStage;
    public static JSONObject campaignStages;   // data/battle/campaignStages.json → CampaignStage（非永久剿灭关）
    public static JSONObject normalGachaData;
    public static JSONObject uniequipTable;
    public static JSONObject charPatchTable;   // char_patch_table.json（阿米娅三套模板）
    public static JSONObject retroTable;        // retro_table.json（复刻区块/情报道具）
    public static JSONObject mailTable;        // data/mail/mail_table.json（本地邮件定义）
    public static JSONObject skinGoodList;
    public static JSONObject skinTable;        // 仅 charSkins 表（历史用法）
    public static JSONObject skinTableFull;    // 整张 skin_table.json（buildinEvolveMap/buildinPatchMap 在这里）
    public static JSONObject charwordTable;
    public static JSONObject CrisisData;
    public static JSONObject CrisisV2Data;
    public static JSONArray CashGoodList;
    public static JSONObject GPGoodList;
    public static JSONObject LowGoodList;
    public static JSONObject HighGoodList;
    public static JSONObject ExtraGoodList;
    public static JSONObject LMTGSGoodList;
    public static JSONObject EPGSGoodList;
    public static JSONObject sandBoxPermTable;
    public static JSONObject RepGoodList;
    public static JSONObject FurniGoodList;
    public static JSONObject SocialGoodList;
    public static JSONObject AllProductList;
    public static JSONObject unlockActivity;
    public static JSONObject buildingData;
    /** building_data.json -> customData.furnitures：家具定义（分解产物 processedProductId/Count、canBeDestroy） */
    public static JSONObject buildingFurnitureData;
    public static JSONObject storyTable;
    public static JSONObject CAMPAIGN_TABLE;
    /**
     * item_table.json 整表：18 类奖励路由需要
     * {@code uniCollectionInfo / favorCharacters / activityPotentialCharacters} 等子节点，
     * 原来的 {@link #itemTable} 只是 {@code items} 字典，拿不到这些。
     */
    public static JSONObject itemTableFull;
    /** gamedata_const.json：博士升级经验表/理智表、信赖上限等常量 */
    public static JSONObject gamedataConst;
    /** char_meta_table.json：异格任务 spCharMissions */
    public static JSONObject charMetaTable;
    /** medal_table.json：蚀刻章定义 medalList */
    public static JSONObject medalTable;
    /** handbook_info_table.json：势力任务 teamMissionList（团队收集奖励） */
    public static JSONObject handbookInfoTable;
    /** favor_table.json：maxFavor 等 */
    public static JSONObject favorTable;
    /** story_review_table.json：故事集（storyreview）分组/奖励定义 */
    public static JSONObject storyReviewTable;
    /** story_review_meta_table.json：故事集试炼/轨迹奖励（miniActTrialData） */
    public static JSONObject storyReviewMetaTable;
    public static JSONObject campaignRewards;
    public static JSONObject ClassicGoodList;
    public static CommandManager ConsoleCommandManager;
    public static ICommandSender Sender;

    public ArknightsApplication() {
    }

    public static void main(String[] args) throws Exception {
        String host = serverConfig.getJSONObject("database").getString("host");
        String port = serverConfig.getJSONObject("database").getString("port");
        String dbname = serverConfig.getJSONObject("database").getString("dbname");
        String username = serverConfig.getJSONObject("database").getString("user");
        String password = serverConfig.getJSONObject("database").getString("password");
        String extra = serverConfig.getJSONObject("database").getString("extra");
        DriverManagerDataSource DataSource = new DriverManagerDataSource();
        DataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        DataSource.setUrl("jdbc:mysql://" + host + ":" + port + "/" + dbname + "?" + extra);
        DataSource.setUsername(username);
        DataSource.setPassword(password);
        jdbcTemplate = new JdbcTemplate(DataSource);
        SpringApplication springApplication = new SpringApplication(new Class[]{ArknightsApplication.class});
        springApplication.setBannerMode(Banner.Mode.OFF);
        String[] disabledCommands = new String[]{"--server.port=" + serverConfig.getJSONObject("server").getString("https"), "--spring.profiles.active=default"};
        String[] fullArgs = StringUtils.concatenateStringArrays(args, disabledCommands);
        springApplication.run(fullArgs);
        reloadServerConfig();
        String MysqlVersion = null;
        LOGGER.info("检测数据库版本中...");

        try {
            MysqlVersion = userDao.queryMysqlVersion();
        } catch (Exception var13) {
            LOGGER.error("无法连接至Mysql数据库");
            System.exit(0);
        }

        if (Integer.valueOf(MysqlVersion.substring(0, 1)) < 8) {
            LOGGER.error("Mysql版本需要 >= 8.0");
            LOGGER.error("请升级后重试");
            System.exit(0);
        }

        LOGGER.info("数据库版本 " + MysqlVersion);
        LOGGER.info("服务端版本 v0.6.6.0 Beta");
        LOGGER.info("客户端版本1: CN Android 2.8.01");
        LOGGER.info("客户端版本2: CN Windows 2.8.01");
        LOGGER.info("客户端版本3: Global Android 37.7.41");
        LOGGER.info("构建时间 2026年12月16日");
        if (serverConfig.getJSONObject("server").getString("GMKey") == null || serverConfig.getJSONObject("server").getString("GMKey").isEmpty()) {
            serverConfig.getJSONObject("server").put("GMKey", randomPwd.getRandomPwd(64));
            IOTools.SaveJsonFile(System.getProperty("user.dir") + "/config.json", serverConfig);
            LOGGER.info("已随机生成新的管理员密钥");
        }

        LOGGER.info("管理员密钥 " + serverConfig.getJSONObject("server").getString("GMKey"));
        if (userDao.tableExists("account").isEmpty()) {
            userDao.insertTable();
            LOGGER.info("玩家数据库不存在，已生成");
        }

        if (userDao.tableExists("mail").isEmpty()) {
            mailDao.insertTable();
            LOGGER.info("邮件数据库不存在，已生成");
        }

        if(orderIdDao.tableExists("orders").isEmpty()) {
            orderIdDao.insertTable();
            LOGGER.info("订单数据库不存在，已生成");
        }

        if(userDao.tableExists("autochessRoom").isEmpty()) {
            autochessRoomDao.insertTable();
            LOGGER.info("卫戍协议房间数据库不存在，已生成");
        }

        if(userDao.tableExists("autochessBattle").isEmpty()) {
            autochessBattleDao.insertTable();
            LOGGER.info("卫戍协议战斗服务数据库不存在，已生成");
        } else {
            // 2026-12-21：老库补 snapshot 列（局内快照落库/重连恢复）+ 清理残留 autochessBattlePlayer
            autochessBattleDao.ensureSchema();
        }

        if(userDao.tableExists("community").isEmpty()) {
            communityDao.insertTable();
            LOGGER.info("社区服务数据库不存在，已生成");
        }

        // 卫戍协议波次配置（每回合战场/Boss）：表不存在就建，空表则从 activity_table 导入
        if(userDao.tableExists("autochessWave").isEmpty()) {
            autochessWaveDao.insertTable();
            LOGGER.info("卫戍协议波次数据库不存在，已生成");
        }
        try {
            int seeded = autochessWaveDao.seedFromActivityTable();
            if (seeded > 0) {
                LOGGER.info("卫戍协议波次配置已导入 " + seeded + " 条");
            }
        } catch (Exception e) {
            LOGGER.warn("卫戍协议波次配置导入失败: " + e);
        }

        com.alibaba.fastjson.JSONObject startupCharCfg = ArknightsApplication.serverConfig == null ? null
                : ArknightsApplication.serverConfig.getJSONObject("char");
        boolean disableEquipUlk = startupCharCfg != null && startupCharCfg.getBooleanValue("disableEquipUlk");
        if (disableEquipUlk) {
            LOGGER.warn("警告，检测到已开启模组解锁条件全解锁，请注意此操作不可逆");
        }

        getTimestamp();
        LOGGER.info("服务端更新日志:");
        LOGGER.info("启动完成! 如果需要获取帮助,请输入 \"help\"");
        (new console()).start();
    }

    public static String getIpAddr(HttpServletRequest request) {
        String ipAddress = null;

        try {
            ipAddress = request.getHeader("x-forwarded-for");
            if (ipAddress == null || ipAddress.length() == 0 || "unknown".equalsIgnoreCase(ipAddress)) {
                ipAddress = request.getHeader("Proxy-Client-IP");
            }

            if (ipAddress == null || ipAddress.length() == 0 || "unknown".equalsIgnoreCase(ipAddress)) {
                ipAddress = request.getHeader("WL-Proxy-Client-IP");
            }

            if (ipAddress == null || ipAddress.length() == 0 || "unknown".equalsIgnoreCase(ipAddress)) {
                ipAddress = request.getRemoteAddr();
                if (ipAddress.equals("127.0.0.1")) {
                    try {
                        ipAddress = InetAddress.getLocalHost().getHostAddress();
                    } catch (UnknownHostException var3) {
                        UnknownHostException e = var3;
                        e.printStackTrace();
                    }
                }
            }

            if (ipAddress != null) {
                return ipAddress.contains(",") ? ipAddress.split(",")[0] : ipAddress;
            } else {
                return "";
            }
        } catch (Exception var4) {
            Exception e = var4;
            e.printStackTrace();
            return "";
        }
    }

    public static int checkCheckInItemType(String item_type) {
        if (item_type == null) {
            return -1;
        }
        return switch (item_type.trim().toUpperCase(Locale.ROOT)) {
            case "GOLD" -> 1;
            case "CARD_EXP", "MATERIAL" -> 2;
            case "TKT_RECRUIT", "TKT_INST_FIN", "TKT_GACHA", "CLASSIC_TKT_GACHA_10", "TKT_GACHA_10",
                 "EXCLUSIVE_TKT_GACHA", "EXCLUSIVE_TKT_GACHA_10",
                 "CLASSIC_TKT_GACHA", "TKT_GACHA_PRSV", "TKT_TRY" -> 3;
            case "LGG_SHD", "HGG_SHD" -> 4;
            case "VOUCHER_PICK", "OPTIONAL_VOUCHER_PICK", "MATERIAL_ISSUE_VOUCHER", "VOUCHER_LEVELMAX_5",
                 "VOUCHER_ELITE_II_5", "VOUCHER_ELITE_II_4", "VOUCHER_ELITE_II_6", "RENAMING_CARD", "AP_SUPPLY" -> 5;
            case "DIAMOND" -> 6;
            case "CHAR" -> 7;
            case "CLASSIC_SHD" -> 4;      // 中坚信物（与资质凭证同类）
            case "MCARD_VOUCHER" -> 8;
            case "VOUCHER_CGACHA", "VOUCHER_MGACHA", "LIMITED_TKT_GACHA_10" -> 3;   // 寻访券类
            case "EXTERMINATION_AGENT", "VOUCHER_SKIN", "VOUCHER_FULL_POTENTIAL" -> 5; // 消耗品/券
            case "ITEM_PACK" -> 2;                                                      // 材料盒按材料入账
            case "HOME_THEME", "HOME_BACKGROUND", "PLAYER_AVATAR"-> 9;
            case "DIAMOND_SHD" -> 10;
            case "FURN" -> 11;             // 家具
            case "CHAR_SKIN" -> 12;        // 时装
            case "EMOTICON_SET" -> 13;     // 表情
            case "AUTOCHESS_SKIN" -> 14;   // 卫戍协议皮肤
            case "STICKER" -> 15;          // 贴纸（gallery.stickerMap）
            case "NAME_CARD_SKIN" -> 16;   // 名片皮肤
            case "MAGAZINE_LEAF" -> 17;    // 特辑页（gallery.leafMap）
            // ── 18 类漏映射奖励（T = 18..27），落库统一由 grantSpecialItem 实现 ──
            // 18：各类代币（EPGS/LMTGS/REP）→ inventory[itemId]；
            //     CLASSIC_FES_PICK_TIER_5/6 → consumable 槽位；LINKAGE_TKT_GACHA(_10) → status 标量
            case "EPGS_COIN", "LMTGS_COIN", "REP_COIN",
                 "CLASSIC_FES_PICK_TIER_5", "CLASSIC_FES_PICK_TIER_6",
                 "LINKAGE_TKT_GACHA", "LINKAGE_TKT_GACHA_10" -> 18;
            case "SOCIAL_PT" -> 19;           // → status.socialPoint
            case "AP_GAMEPLAY" -> 20;         // → status.ap（满体刷新 lastApAddTime）
            case "EXP_PLAYER" -> 21;          // → status.exp（按 gamedata_const 升级）
            case "RETRO_COIN" -> 22;          // → retro.coin
            case "CRS_SHOP_COIN_V2" -> 23;    // → crisisV2.shop.coin
            case "LIMITED_BUFF" -> 24;        // → limitedBuff.inventory[itemId]
            case "UNI_COLLECTION" -> 25;      // 家具收藏包：按 uniCollectionInfo 展开到 building.furniture
            case "FAVOR_ADD_ITEM" -> 26;      // → troop.chars[*].favorPoint
            case "ACTIVITY_POTENTIAL" -> 27;  // → inventory["p_"+charId]
            // T=2 安全兜底：官方未抓到真实节点，先按材料进 inventory，绝不静默吞奖
            case "RL_COIN", "SANDBOX_TOKEN" -> 2;
            // ── 第二批：T = 28..35（券/活动代币/蚀刻章/理智/见习积分/合约赏金/自走棋点/兜底）──
            // 28：券类 → consumable[itemId][slot] = {count, ts:-1}
            //     官服 consumable 实测：voucher_skill_specialLevelMax_4/_5、voucher_levelmax_5、voucher_skin 都在消费券槽位；
            //     item_table 里这 8 种 classifyType 全是 CONSUME，与 consumable 落点一致。
            case "VOUCHER_LEVELMAX_4", "VOUCHER_LEVELMAX_6",
                 "VOUCHER_SKILL_SPECIALLEVELMAX_4", "VOUCHER_SKILL_SPECIALLEVELMAX_5",
                 "VOUCHER_SKILL_SPECIALLEVELMAX_6", "VOUCHER_SKIN_V2",
                 "RANDOM_VOUCHER_SKIN", "GIFTPACKAGE_TKT" -> 28;
            // 29：活动代币 → activity.<活动类型>.<actId>.coin
            //     官服实测：activity.TYPE_ACT55SIDE.act55side.coin / TYPE_ACT9D0.act56side.coin；
            //     ACTIVITY_COIN（1stact）原先落 T=2 的 inventory 兜底，现按官方口径归位活动节点。
            case "ACTIVITY_ITEM", "ACTIVITY_COIN" -> 29;
            // 30：蚀刻章 → medal.medals[<id>] = {id, val, fts, rts:-1}（官服 medal 节点实测）
            case "MEDAL" -> 30;
            // 31：干员理智药（item_table usage「开袋即食」）→ status.ap（Admin.GM_GiveItem 同口径 60/100/200）
            case "AP_ITEM" -> 31;
            // 32：见习笔记 → openServerV3.mission.milestone.point（MissionHelper.grantOneReward 同口径）
            case "OPEN_SERVER_CREDIT" -> 32;
            // 33：危机合约「合约赏金」→ crisis.shop.coin（官服 crisis.shop.coin 实测）
            case "CRS_SHOP_COIN" -> 33;
            // 34：自走棋任务点数 → autochessPerm.seasons.<actId>.missionPoint.point（官服实测）
            case "AUTOCHESS_MISSION_POINT" -> 34;
            // 35：官方节点未抓到 → inventory 整数兜底，绝不静默吞奖（落点 UNVERIFIED）
            case "AP_BASE", "RETURN_CREDIT", "RETURN_PROGRESS", "NEW_PROGRESS",
                 "SO_CHAR_EXP", "PLOT_ITEM", "ET_STAGE", "CRS_RUNE_COIN" -> 35;
            default -> -1;
        };
    }

    private static final java.util.concurrent.ConcurrentHashMap<Long, Object> USER_LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 账号级并发锁：同一 uid 的写操作（抽卡 / 换玉 / 物品消耗…）串行化。
     *
     * <p>典型竞态：{@code /user/exchangeDiamondShard} 碎石换玉后立刻十连，
     * 抽卡侧读到旧存档会把余额覆盖回去。
     */
    public static Object userLock(Long uid) {
        return USER_LOCKS.computeIfAbsent(uid == null ? Long.valueOf(-1L) : uid, k -> new Object());
    }

    /**
     * 通用「锁内重读」工具：按 secret 查账号 → 取 uid 账号锁 → 在锁内执行 action。
     *
     * <p>写法约定：{@code action} 里必须<b>重新</b> {@code queryAccountBySecret(secret)} 读档，
     * 不能复用锁外读到的那份 Account，否则锁等于白加。
     *
     * @return action 的结果；查不到唯一账号时返回 null（调用方按"账号不存在"处理）
     */
    public static JSONObject withUserLock(String secret, java.util.function.Supplier<JSONObject> action) {
        if (action == null) {
            return null;
        }
        List<com.hypergryph.arknights.core.pojo.Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts == null || accounts.size() != 1) {
            return null;
        }
        Long uid = accounts.get(0).getUid();
        synchronized (userLock(uid)) {
            return action.get();
        }
    }

    // ─────────────────────── 18 类漏映射奖励统一落库 ───────────────────────

    private static JSONObject ensureObject(JSONObject parent, String key) {
        JSONObject node = parent.getJSONObject(key);
        if (node == null) {
            node = new JSONObject(true);
            parent.put(key, node);
        }
        return node;
    }

    /** 把 delta 深合并进 modified[node]（modified 为 null 时只改 user，不生成增量） */
    private static void putNode(JSONObject modified, String node, JSONObject delta) {
        if (modified == null || delta == null || delta.isEmpty()) {
            return;
        }
        JSONObject target = modified.getJSONObject(node);
        if (target == null) {
            modified.put(node, JSONObject.parseObject(delta.toJSONString()));
            return;
        }
        for (String key : delta.keySet()) {
            Object sv = delta.get(key);
            Object dv = target.get(key);
            if (sv instanceof JSONObject && dv instanceof JSONObject) {
                JSONObject dst = (JSONObject) dv;
                JSONObject src = (JSONObject) sv;
                for (String k2 : src.keySet()) {
                    dst.put(k2, src.get(k2));
                }
            } else {
                target.put(key, sv);
            }
        }
    }

    private static void inventoryAdd(JSONObject user, JSONObject modified, String id, int count) {
        JSONObject inventory = ensureObject(user, "inventory");
        int total = inventory.getIntValue(id) + count;
        inventory.put(id, total);
        JSONObject delta = new JSONObject(true);
        delta.put(id, total);
        putNode(modified, "inventory", delta);
    }

    private static void statusAdd(JSONObject user, JSONObject modified, String field, int count) {
        JSONObject status = ensureObject(user, "status");
        int total = status.getIntValue(field) + count;
        status.put(field, total);
        JSONObject delta = new JSONObject(true);
        delta.put(field, total);
        putNode(modified, "status", delta);
    }

    /**
     * 券类进 consumable 槽位：{@code consumable[itemId][instId] = {count, ts}}。
     * ts 固定 -1（非时限券），同 ts 槽位复用，不同则新开槽位。
     */
    private static void consumableAdd(JSONObject user, JSONObject modified, String id, int count) {
        JSONObject consumable = ensureObject(user, "consumable");
        JSONObject bucket = consumable.getJSONObject(id);
        if (bucket == null) {
            bucket = new JSONObject(true);
        }
        long ts = -1L;
        String slotKey = null;
        for (String key : bucket.keySet()) {
            JSONObject slot = bucket.getJSONObject(key);
            if (slot != null && slot.getLongValue("ts") == ts) {
                slotKey = key;
                break;
            }
        }
        if (slotKey == null) {
            int next = 0;
            for (String key : bucket.keySet()) {
                try {
                    next = Math.max(next, Integer.parseInt(key) + 1);
                } catch (NumberFormatException ignored) {
                    // 非数字键不影响编号
                }
            }
            slotKey = String.valueOf(next);
            JSONObject slot = new JSONObject(true);
            slot.put("count", count);
            slot.put("ts", ts);
            bucket.put(slotKey, slot);
        } else {
            JSONObject slot = bucket.getJSONObject(slotKey);
            slot.put("count", slot.getIntValue("count") + count);
        }
        consumable.put(id, bucket);
        JSONObject slot = bucket.getJSONObject(slotKey);
        JSONObject slotDelta = new JSONObject(true);
        slotDelta.put("count", slot.getIntValue("count"));
        slotDelta.put("ts", slot.getLongValue("ts"));
        JSONObject bucketDelta = new JSONObject(true);
        bucketDelta.put(slotKey, slotDelta);
        JSONObject consumableDelta = new JSONObject(true);
        consumableDelta.put(id, bucketDelta);
        putNode(modified, "consumable", consumableDelta);
    }

    /** AP_GAMEPLAY：加理智，满体刷新 lastApAddTime（官方 2.8.01 语义） */
    private static void grantAp(JSONObject user, JSONObject modified, int count) {
        JSONObject status = ensureObject(user, "status");
        int maxAp = status.getIntValue("maxAp");
        int ap = status.getIntValue("ap") + count;
        boolean full = maxAp > 0 && ap >= maxAp;
        if (full) {
            ap = maxAp;
        }
        status.put("ap", ap);
        JSONObject delta = new JSONObject(true);
        delta.put("ap", ap);
        if (full) {
            long now = getTimestamp();
            status.put("lastApAddTime", now);
            delta.put("lastApAddTime", now);
        }
        putNode(modified, "status", delta);
    }

    /** EXP_PLAYER：加博士经验并按 gamedata_const 连升多级，同步提升 maxAp / 回体 */
    private static void grantPlayerExp(JSONObject user, JSONObject modified, int count) {
        JSONObject status = ensureObject(user, "status");
        int maxLevel = gamedataConst == null ? 120 : Math.max(1, gamedataConst.getIntValue("maxPlayerLevel"));
        int level = status.getIntValue("level");
        if (level >= maxLevel) {
            // 满级后经验不再增长（官方行为：多余经验直接作废）
            return;
        }
        JSONArray expMap = gamedataConst == null ? null : gamedataConst.getJSONArray("playerExpMap");
        int exp = status.getIntValue("exp") + count;
        JSONObject delta = new JSONObject(true);
        while (expMap != null && level < maxLevel && level - 1 >= 0 && level - 1 < expMap.size()) {
            int need = expMap.getIntValue(level - 1);
            if (need <= 0 || exp < need) {
                break;
            }
            exp -= need;
            level++;
            int newMaxAp = com.hypergryph.arknights.game.quest.expectedMaxApForLevel(level);
            int apGain = com.hypergryph.arknights.game.quest.baseApForLevel(level);
            status.put("maxAp", newMaxAp);
            if (level >= maxLevel) {
                exp = 0;
            } else {
                status.put("ap", status.getIntValue("ap") + apGain);
            }
            status.put("lastApAddTime", getTimestamp());
            delta.put("maxAp", newMaxAp);
            delta.put("ap", status.getIntValue("ap"));
            delta.put("lastApAddTime", status.getLongValue("lastApAddTime"));
        }
        status.put("level", level);
        status.put("exp", exp);
        delta.put("level", level);
        delta.put("exp", exp);
        putNode(modified, "status", delta);
    }

    /** FAVOR_ADD_ITEM：按 item_table.favorCharacters 给指定干员加信赖 */
    private static void grantFavor(JSONObject user, JSONObject modified, String id, int count) {
        JSONObject map = itemTableFull == null ? null : itemTableFull.getJSONObject("favorCharacters");
        JSONObject def = map == null ? null : map.getJSONObject(id);
        if (def == null) {
            return;
        }
        String charId = def.getString("charId");
        if (charId == null) {
            return;
        }
        int amt = def.getIntValue("favorAddAmt");
        if (amt <= 0) {
            amt = 1;
        }
        // 上限取 favor_table.maxFavor（官方表 25570）；文档写的 20000 作兜底
        int cap = favorTable == null ? 20000
                : (favorTable.getIntValue("maxFavor") > 0 ? favorTable.getIntValue("maxFavor") : 20000);
        JSONObject troop = ensureObject(user, "troop");
        JSONObject chars = ensureObject(troop, "chars");
        JSONObject charDeltas = new JSONObject(true);
        for (String instId : chars.keySet()) {
            JSONObject c = chars.getJSONObject(instId);
            if (c == null || !charId.equals(c.getString("charId"))) {
                continue;
            }
            int total = Math.min(cap, c.getIntValue("favorPoint") + amt * count);
            c.put("favorPoint", total);
            JSONObject one = new JSONObject(true);
            one.put("favorPoint", total);
            charDeltas.put(instId, one);
        }
        if (!charDeltas.isEmpty()) {
            JSONObject troopDelta = new JSONObject(true);
            troopDelta.put("chars", charDeltas);
            putNode(modified, "troop", troopDelta);
        }
    }

    /** ACTIVITY_POTENTIAL：按 item_table.activityPotentialCharacters 发对应潜能道具 inventory["p_"+charId] */
    private static void grantActivityPotential(JSONObject user, JSONObject modified, String id, int count) {
        JSONObject map = itemTableFull == null ? null : itemTableFull.getJSONObject("activityPotentialCharacters");
        JSONObject def = map == null ? null : map.getJSONObject(id);
        String charId = def == null ? null : def.getString("charId");
        if (charId == null) {
            return;
        }
        inventoryAdd(user, modified, "p_" + charId, count);
    }

    /** UNI_COLLECTION：按 item_table.uniCollectionInfo[id].uniqueItem 展开成家具写入 building */
    private static void grantUniCollection(JSONObject user, JSONObject modified, String id, int count) {
        JSONObject map = itemTableFull == null ? null : itemTableFull.getJSONObject("uniCollectionInfo");
        JSONObject def = map == null ? null : map.getJSONObject(id);
        JSONArray uniq = def == null ? null : def.getJSONArray("uniqueItem");
        if (uniq == null || uniq.isEmpty()) {
            return;
        }
        JSONObject building = ensureObject(user, "building");
        JSONObject furniture = ensureObject(building, "furniture");
        JSONObject solution = ensureObject(building, "solution");
        JSONObject furnitureTs = ensureObject(solution, "furnitureTs");
        long now = getTimestamp();
        JSONObject furniDelta = new JSONObject(true);
        JSONObject tsDelta = new JSONObject(true);
        for (int i = 0; i < uniq.size(); i++) {
            JSONObject it = uniq.getJSONObject(i);
            if (it == null) {
                continue;
            }
            String furnId = it.getString("id");
            if (furnId == null || furnId.isEmpty()) {
                continue;
            }
            int add = it.getIntValue("count");
            if (add <= 0) {
                add = 1;
            }
            JSONObject slot = furniture.getJSONObject(furnId);
            if (slot == null) {
                slot = new JSONObject(true);
                slot.put("inUse", 0);
            }
            int total = slot.getIntValue("count") + add * count;
            slot.put("count", total);
            furniture.put(furnId, slot);
            JSONObject one = new JSONObject(true);
            one.put("count", total);
            one.put("inUse", slot.getIntValue("inUse"));
            furniDelta.put(furnId, one);
            furnitureTs.put(furnId, now);
            tsDelta.put(furnId, now);
        }
        JSONObject solutionDelta = new JSONObject(true);
        solutionDelta.put("furnitureTs", tsDelta);
        JSONObject buildingDelta = new JSONObject(true);
        buildingDelta.put("furniture", furniDelta);
        buildingDelta.put("solution", solutionDelta);
        putNode(modified, "building", buildingDelta);
    }

    // ─────────────────── 第二批物品类型落库（T = 28..35） ───────────────────

    /**
     * itemId → {活动类型, actId}（T=29 活动代币用）。
     *
     * <p>证据链按可信度排序：
     * <ol>
     *   <li>{@code activity_table.activityItems}：官方 actId → itemId[] 映射，296 个 ACTIVITY_ITEM 里 286 个直接命中
     *       （例 {@code act55side_token_record → TYPE_ACT55SIDE/act55side}）；</li>
     *   <li>{@code activity_table.basicInfo} 最长前缀（例 {@code act1sandbox_milestone_point → act1sandbox}）；</li>
     *   <li>都推不出 → null（调用方落 {@code activity.default.<itemId>.coin} 并 WARN 标 UNVERIFIED）。</li>
     * </ol>
     */
    private static String[] resolveActivityOfItem(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        JSONObject table;
        try {
            table = com.hypergryph.arknights.game.activity.activityTable();
        } catch (Throwable ignored) {
            return null;
        }
        if (table == null) {
            return null;
        }
        JSONObject basic = table.getJSONObject("basicInfo");
        JSONObject actItems = table.getJSONObject("activityItems");
        if (actItems != null) {
            for (String actId : actItems.keySet()) {
                JSONArray ids = actItems.getJSONArray(actId);
                if (ids == null) {
                    continue;
                }
                for (int i = 0; i < ids.size(); i++) {
                    if (!itemId.equals(ids.getString(i))) {
                        continue;
                    }
                    JSONObject info = basic == null ? null : basic.getJSONObject(actId);
                    String type = info == null ? null : info.getString("type");
                    if (type != null) {
                        return new String[]{type, actId};
                    }
                }
            }
        }
        if (basic != null) {
            String best = null;
            for (String k : basic.keySet()) {
                if (itemId.equals(k) || itemId.startsWith(k + "_")) {
                    if (best == null || k.length() > best.length()) {
                        best = k;
                    }
                }
            }
            if (best != null) {
                JSONObject info = basic.getJSONObject(best);
                String type = info == null ? null : info.getString("type");
                if (type != null) {
                    return new String[]{type, best};
                }
            }
        }
        return null;
    }

    /** 整节点写入 modified：活动/合约/自走棋这类多层嵌套节点，部分增量会把兄弟字段冲掉 */
    private static void putWholeNode(JSONObject modified, String node, JSONObject value) {
        if (modified == null || value == null) {
            return;
        }
        modified.put(node, JSONObject.parseObject(value.toJSONString()));
    }

    /** T=29：活动代币 {@code user.activity.<类型>.<actId>.coin += count}（与 quest/templateShop 的读取路径一致） */
    private static void grantActivityCoin(JSONObject user, JSONObject modified, String id, int count) {
        String[] at = resolveActivityOfItem(id);
        String type;
        String actId;
        if (at == null) {
            // 两张官方表都推不出（例：tarot_1..8 只是 act54side 的卡牌，不是货币）
            // → 落 activity.default.<itemId>.coin 保证不丢；该落点 UNVERIFIED
            LOGGER.warn("[grantSpecialItem] 活动代币推不出 actId，落 activity.default.{}（UNVERIFIED 落点）", id);
            type = "default";
            actId = id;
        } else {
            type = at[0];
            actId = at[1];
        }
        JSONObject activity = ensureObject(user, "activity");
        JSONObject group = ensureObject(activity, type);
        JSONObject st = group.getJSONObject(actId);
        if (st == null) {
            st = new JSONObject(true);
            st.put("coin", 0);
            group.put(actId, st);
        }
        int total = st.getIntValue("coin") + count;
        st.put("coin", total);
        JSONObject state = new JSONObject(true);
        state.put("coin", total);
        JSONObject groupDelta = new JSONObject(true);
        groupDelta.put(actId, state);
        JSONObject nodeDelta = new JSONObject(true);
        nodeDelta.put(type, groupDelta);
        putNode(modified, "activity", nodeDelta);
        LOGGER.info("[grantSpecialItem] 活动代币 {} x{} → activity.{}.{}.coin = {}", id, count, type, actId, total);
    }

    /** medal_table.medalList（数组形态）按 medalId 找定义；找不到返回 null */
    private static JSONObject medalDefOf(String medalId) {
        JSONArray list = medalTable == null ? null : medalTable.getJSONArray("medalList");
        if (list == null || medalId == null) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            JSONObject m = list.getJSONObject(i);
            if (m != null && medalId.equals(m.getString("medalId"))) {
                return m;
            }
        }
        return null;
    }

    /**
     * 蚀刻章解锁目标值。官服 val 实测：无模板 → {@code []}；有模板 → {@code [[cur,target]]}。
     * 模板末位若为小整数（{@code ActivityCoinCost 2400}、{@code MissionCompleteSome 25}）取它；
     * 时间戳这类大数忽略，退回 1。
     */
    private static int medalTarget(JSONObject def) {
        if (def == null || def.getString("template") == null) {
            return 0;
        }
        JSONArray params = def.getJSONArray("unlockParam");
        if (params != null) {
            for (int i = params.size() - 1; i >= 0; i--) {
                String s = params.getString(i);
                if (s == null) {
                    continue;
                }
                try {
                    int v = Integer.parseInt(s.trim());
                    if (v > 0 && v <= 100000) {
                        return v;
                    }
                } catch (NumberFormatException ignored) {
                    // 非数字参数跳过
                }
            }
        }
        return 1;
    }

    /** T=30：蚀刻章 {@code medal.medals[id] = {id, val, fts, rts:-1}}（官服 medal 节点实测形态） */
    private static void grantMedal(JSONObject user, JSONObject modified, String id) {
        JSONObject medalRoot = ensureObject(user, "medal");
        JSONObject medals = ensureObject(medalRoot, "medals");
        if (medalRoot.getJSONObject("custom") == null) {
            JSONObject custom = new JSONObject(true);
            custom.put("currentIndex", null);
            custom.put("customs", new JSONObject(true));
            medalRoot.put("custom", custom);
        }
        JSONObject own = medals.getJSONObject(id);
        if (own != null && own.getLongValue("fts") > 0) {
            LOGGER.info("[grantSpecialItem] 蚀刻章 {} 已获得，跳过重复发放", id);
            return;
        }
        JSONObject def = medalDefOf(id);
        int target = medalTarget(def);
        JSONObject one = new JSONObject(true);
        one.put("id", id);
        JSONArray val = new JSONArray();
        if (target > 0) {
            JSONArray pair = new JSONArray();
            pair.add(target);
            pair.add(target);
            val.add(pair);
        }
        one.put("val", val);
        one.put("fts", getTimestamp());
        one.put("rts", -1);
        medals.put(id, one);
        JSONObject medalsDelta = new JSONObject(true);
        medalsDelta.put(id, JSONObject.parseObject(one.toJSONString()));
        JSONObject nodeDelta = new JSONObject(true);
        nodeDelta.put("medals", medalsDelta);
        putNode(modified, "medal", nodeDelta);
        LOGGER.info("[grantSpecialItem] 蚀刻章 {} 解锁（模板={}，val={}）", id,
                def == null ? "?" : def.getString("template"), val.toJSONString());
    }

    /**
     * AP_ITEM 单件回复理智：官方没有可查的表，沿用 {@code Admin.GM_GiveItem} 同口径
     * （{@code ap_item_SEC_60} 60、{@code ap_item_CaH_200} 200、干员饼干 100），
     * 避免 GM 发奖与游戏内发奖两套语义漂移。
     */
    private static int apPerItem(String id) {
        if (id == null) {
            return 100;
        }
        if (id.contains("200")) {
            return 200;
        }
        if (id.contains("60")) {
            return 60;
        }
        return 100;
    }

    /** T=32：见习笔记 → openServerV3.mission.milestone.point（与 MissionHelper.grantOneReward 同口径） */
    private static void grantOpenServerCredit(JSONObject user, JSONObject modified, int count) {
        JSONObject v3 = ensureObject(user, "openServerV3");
        JSONObject mission = ensureObject(v3, "mission");
        JSONObject milestone = mission.getJSONObject("milestone");
        if (milestone == null) {
            milestone = new JSONObject(true);
            milestone.put("groupId", "new_bp_g_1");
            milestone.put("point", 0);
            milestone.put("got", new JSONArray());
            mission.put("milestone", milestone);
        }
        int total = milestone.getIntValue("point") + count;
        milestone.put("point", total);
        putWholeNode(modified, "openServerV3", v3);
        LOGGER.info("[grantSpecialItem] 见习笔记 x{} → openServerV3 见习积分 {}", count, total);
    }

    /** T=33：危机合约「合约赏金」→ crisis.shop.coin（官服 crisis.shop.coin 实测） */
    private static void grantCrisisShopCoin(JSONObject user, JSONObject modified, int count) {
        JSONObject crisis = ensureObject(user, "crisis");
        JSONObject shop = ensureObject(crisis, "shop");
        int total = shop.getIntValue("coin") + count;
        shop.put("coin", total);
        putWholeNode(modified, "crisis", crisis);
        LOGGER.info("[grantSpecialItem] 合约赏金 +{} → crisis.shop.coin = {}", count, total);
    }

    /**
     * T=34：自走棋任务点数 → {@code autochessPerm.seasons.<actId>.missionPoint.point}。
     * 官服实测 seasons.act3autochess.missionPoint = {point, recv:[]}；找不到赛季节点就退回 inventory，保证不丢。
     */
    private static void grantAutochessMissionPoint(JSONObject user, JSONObject modified, String id, int count) {
        JSONObject perm = user.getJSONObject("autochessPerm");
        JSONObject seasons = perm == null ? null : perm.getJSONObject("seasons");
        String actId = null;
        if (seasons != null) {
            for (String k : seasons.keySet()) {
                JSONObject season = seasons.getJSONObject(k);
                if (season != null && season.getJSONObject("missionPoint") != null) {
                    actId = k;
                    break;
                }
            }
        }
        if (actId == null) {
            LOGGER.warn("[grantSpecialItem] autochessPerm 无赛季 missionPoint 节点，{} x{} 退回 inventory（UNVERIFIED 落点）",
                    id, count);
            inventoryAdd(user, modified, id, count);
            return;
        }
        JSONObject mp = seasons.getJSONObject(actId).getJSONObject("missionPoint");
        int total = mp.getIntValue("point") + count;
        mp.put("point", total);
        putWholeNode(modified, "autochessPerm", perm);
        LOGGER.info("[grantSpecialItem] 自走棋任务点 +{} → autochessPerm.seasons.{}.missionPoint.point = {}",
                count, actId, total);
    }

    /**
     * 18 类漏映射奖励的统一落库入口。
     *
     * <p>{@code processArray} 对 {@code T >= 18} 直接委托本方法（两条链各一处），
     * 这样"类型判定"（checkCheckInItemType）和"落库语义"只有一份实现，不会两处漂移。
     *
     * @param user     用户存档（会被就地修改）
     * @param modified 需要回给客户端的 playerDataDelta.modified；传 null 表示只改存档
     * @param type     奖励类型的原始字符串（客户端 itemGet 里的 type）
     * @param id       奖励 itemId
     * @param count    数量
     * @return 同一个 modified（便于链式 return）
     */
    public static JSONObject grantSpecialItem(JSONObject user, JSONObject modified, String type, String id, int count) {
        if (user == null || type == null || id == null || count <= 0) {
            return modified;
        }
        String t = type.trim().toUpperCase(Locale.ROOT);
        switch (t) {
            case "EPGS_COIN", "LMTGS_COIN", "REP_COIN" -> inventoryAdd(user, modified, id, count);
            case "CLASSIC_FES_PICK_TIER_5", "CLASSIC_FES_PICK_TIER_6" -> consumableAdd(user, modified, id, count);
            case "LINKAGE_TKT_GACHA" -> statusAdd(user, modified, "gachaTicket", count);
            case "LINKAGE_TKT_GACHA_10" -> statusAdd(user, modified, "tenGachaTicket", count);
            case "SOCIAL_PT" -> statusAdd(user, modified, "socialPoint", count);
            case "AP_GAMEPLAY" -> grantAp(user, modified, count);
            case "EXP_PLAYER" -> grantPlayerExp(user, modified, count);
            case "RETRO_COIN" -> {
                JSONObject retro = ensureObject(user, "retro");
                int total = retro.getIntValue("coin") + count;
                retro.put("coin", total);
                JSONObject delta = new JSONObject(true);
                delta.put("coin", total);
                putNode(modified, "retro", delta);
            }
            case "CRS_SHOP_COIN_V2" -> {
                JSONObject crisisV2 = ensureObject(user, "crisisV2");
                JSONObject shop = ensureObject(crisisV2, "shop");
                int total = shop.getIntValue("coin") + count;
                shop.put("coin", total);
                JSONObject shopDelta = new JSONObject(true);
                shopDelta.put("coin", total);
                JSONObject nodeDelta = new JSONObject(true);
                nodeDelta.put("shop", shopDelta);
                putNode(modified, "crisisV2", nodeDelta);
            }
            case "LIMITED_BUFF" -> {
                JSONObject limitedBuff = ensureObject(user, "limitedBuff");
                JSONObject inv = ensureObject(limitedBuff, "inventory");
                int total = inv.getIntValue(id) + count;
                inv.put(id, total);
                JSONObject invDelta = new JSONObject(true);
                invDelta.put(id, total);
                JSONObject nodeDelta = new JSONObject(true);
                nodeDelta.put("inventory", invDelta);
                putNode(modified, "limitedBuff", nodeDelta);
            }
            case "UNI_COLLECTION" -> grantUniCollection(user, modified, id, count);
            case "FAVOR_ADD_ITEM" -> grantFavor(user, modified, id, count);
            case "ACTIVITY_POTENTIAL" -> grantActivityPotential(user, modified, id, count);
            // ── 第二批（T = 28..35）：落库语义同样只有这一份实现 ──
            // 28：券类 → consumable 槽位（同 ts=-1 槽位复用，与 T=5 券类一致）
            case "VOUCHER_LEVELMAX_4", "VOUCHER_LEVELMAX_6",
                 "VOUCHER_SKILL_SPECIALLEVELMAX_4", "VOUCHER_SKILL_SPECIALLEVELMAX_5",
                 "VOUCHER_SKILL_SPECIALLEVELMAX_6", "VOUCHER_SKIN_V2",
                 "RANDOM_VOUCHER_SKIN", "GIFTPACKAGE_TKT" -> consumableAdd(user, modified, id, count);
            case "ACTIVITY_ITEM", "ACTIVITY_COIN" -> grantActivityCoin(user, modified, id, count);
            case "MEDAL" -> grantMedal(user, modified, id);
            case "AP_ITEM" -> grantAp(user, modified, apPerItem(id) * count);
            case "OPEN_SERVER_CREDIT" -> grantOpenServerCredit(user, modified, count);
            case "CRS_SHOP_COIN" -> grantCrisisShopCoin(user, modified, count);
            case "AUTOCHESS_MISSION_POINT" -> grantAutochessMissionPoint(user, modified, id, count);
            case "AP_BASE", "RETURN_CREDIT", "RETURN_PROGRESS", "NEW_PROGRESS",
                 "SO_CHAR_EXP", "PLOT_ITEM", "ET_STAGE", "CRS_RUNE_COIN" ->
                    inventoryAdd(user, modified, id, count);
            default -> {
                // 非 18 类（T<=17 由 processArray 自己处理；未知类型记录后交回调用方）
                LOGGER.warn("[grantSpecialItem] 未识别的奖励类型 type={} id={} count={}", type, id, count);
                return modified;
            }
        }
        return modified;
    }

    // ─────────────────────── 领奖通用工具（15+ 常用接口共用） ───────────────────────

    /** 领奖前快照：把指定节点的当前 JSON 串存下来，领奖后用 diffNodes 求差 */
    public static java.util.Map<String, String> snapshotNodes(JSONObject user, String... nodes) {
        java.util.Map<String, String> snap = new java.util.HashMap<>();
        if (user == null || nodes == null) {
            return snap;
        }
        for (String n : nodes) {
            JSONObject v = user.getJSONObject(n);
            if (v != null) {
                snap.put(n, v.toJSONString());
            }
        }
        return snap;
    }

    /** 领奖后逐节点求差，生成 playerDataDelta.modified 片段（只返回真正变化的节点） */
    public static JSONObject diffNodes(JSONObject user, java.util.Map<String, String> before, String... nodes) {
        JSONObject modified = new JSONObject(true);
        if (user == null || nodes == null) {
            return modified;
        }
        for (String node : nodes) {
            JSONObject now = user.getJSONObject(node);
            if (now == null) {
                continue;
            }
            String old = before == null ? null : before.get(node);
            JSONObject d = old == null
                    ? JSONObject.parseObject(now.toJSONString())
                    : com.hypergryph.arknights.core.monthlycard.MonthlyCard.diff(old, now);
            if (d != null && !d.isEmpty()) {
                modified.put(node, d);
            }
        }
        return modified;
    }

    /** 家具入账：官服 building.furniture[id] = {count, inUse}，数量累加而不是覆盖 */
    private static void grantFurniture(JSONObject user, String furnId, int count) {
        JSONObject building = ensureObject(user, "building");
        JSONObject furniture = ensureObject(building, "furniture");
        JSONObject slot = furniture.getJSONObject(furnId);
        if (slot == null) {
            slot = new JSONObject(true);
            slot.put("inUse", 0);
        }
        slot.put("count", slot.getIntValue("count") + count);
        furniture.put(furnId, slot);
        JSONObject solution = ensureObject(building, "solution");
        JSONObject furnitureTs = ensureObject(solution, "furnitureTs");
        furnitureTs.put(furnId, getTimestamp());
    }

    /**
     * 领奖通用入口：按 {@code [{id,count,type}]} 逐条发放。
     *
     * <p>分流规则：
     * <ul>
     *   <li>CHAR → processArray.grantChar（唯一实现）</li>
     *   <li>FURN → building.furniture 对象形态（不是裸整型）</li>
     *   <li>T &gt;= 18 的 18 类特殊奖励 → grantSpecialItem</li>
     *   <li>其余 → processArray.handleUserDataChange（T &lt;= 17 的既有实现）</li>
     * </ul>
     *
     * @return 回给客户端的 items 数组
     */
    public static JSONArray grantRewardList(JSONObject user, long uid, JSONArray rewards) {
        JSONArray items = new JSONArray();
        if (user == null || rewards == null) {
            return items;
        }
        for (int i = 0; i < rewards.size(); i++) {
            JSONObject r = rewards.getJSONObject(i);
            if (r == null) {
                continue;
            }
            String id = r.getString("id");
            String type = r.getString("type");
            if (id == null || type == null) {
                continue;
            }
            int count = r.getIntValue("count");
            if (count <= 0) {
                count = 1;
            }
            JSONObject item = new JSONObject(true);
            item.put("type", type);
            item.put("id", id);
            item.put("count", count);
            if ("CHAR".equalsIgnoreCase(type)) {
                JSONArray got = com.hypergryph.arknights.core.work.processArray.grantChar(user, id, count);
                if (got != null && !got.isEmpty()) {
                    item.put("charGet", got.getJSONObject(0));
                }
            } else if ("FURN".equalsIgnoreCase(type)) {
                grantFurniture(user, id, count);
            } else if (checkCheckInItemType(type) >= 18) {
                grantSpecialItem(user, null, type, id, count);
            } else {
                JSONObject one = new JSONObject(true);
                one.put("id", id);
                one.put("type", type);
                one.put("count", count);
                com.hypergryph.arknights.core.work.processArray.handleUserDataChange(one, user, uid, 0);
            }
            items.add(item);
        }
        return items;
    }

    public static long getTimestamp() {
        // 读取 JSON 配置中的时间字符串（config.json 缺 timer 节点时按当前时间走，避免 NPE）
        com.alibaba.fastjson.JSONObject cfg = serverConfig;
        com.alibaba.fastjson.JSONObject timer = cfg == null ? null : cfg.getJSONObject("timer");
        String ts = timer == null ? null : timer.getString("set_server_time");

        // 处理 null 或空字符串情况
        if (ts == null || ts.isEmpty()) {
            return System.currentTimeMillis() / 1000L; // 返回当前时间戳（秒）
        }

        try {
            long timestamp = Long.parseLong(ts);
            // 如果是秒级时间戳（10位）或毫秒级（13位）
            if (timestamp > 0) {
                if (timestamp > 9999999999L) {
                    // 毫秒级时间戳（13位）
                    LOGGER.info("使用毫秒时间戳: {}", timestamp);
                    return timestamp / 1000L;
                } else {
                    // 秒级时间戳（10位）
                    LOGGER.info("使用秒时间戳: {}", timestamp);
                    return timestamp;
                }
            }
        } catch (NumberFormatException ignored) {
            // 不是纯数字，继续尝试解析为时间字符串
        }

        List<String> timeFormats = List.of(
                "yyyy/MM/dd HH:mm:ss",
                "ddMMyyyy HH:mm:ss",
                "dd-MM-yyyy HH:mm:ss",
                "yyyy-MM-dd HH:mm:ss",
                "yyyyMMdd HH:mm:ss"
        );

        for (String format : timeFormats) {
            try {
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern(format);
                LocalDateTime dt = LocalDateTime.parse(ts, formatter);
                long unixTime = dt.atZone(ZoneId.systemDefault()).toEpochSecond(); // 转换为 Unix 时间戳（秒）
                return unixTime == -1 ? System.currentTimeMillis() / 1000L : unixTime; // -1 时返回真实时间
            } catch (Exception ignored) {
            }
        }
        return System.currentTimeMillis() / 1000L;
    }
    // 绑定 IP -> secret
    /*
        public static final ConcurrentHashMap<String, String> IP_SECRET_MAP = new ConcurrentHashMap<>();

        public static void addSecretForIP (String ip, String secret){
            IP_SECRET_MAP.put(ip, secret);
        }
     */

    public static int getCharRarity(String charId) {
        String rarity = characterJson.getJSONObject(charId).getString("rarity");
        return Integer.parseInt(rarity.substring(5)) - 1;
    }

    public static int resolveGoodType(String product_id){
        if (product_id == null) return -1;
        if (product_id.startsWith("CS")) return 0;
        if (product_id.startsWith("GP")) return 1;
        return -1;
    }

    public static int getCharPhase(String phase) {
        if (phase.startsWith("PHASE_")) {
            return Integer.parseInt(phase.substring(6));
        }
        return Integer.parseInt(phase);
    }

    public static int getMissionId(String mission) {
        if (mission.startsWith("main_")) {
            return Integer.parseInt(mission.substring(5));
        }
        else if (mission.startsWith("sub_")) {
            return Integer.parseInt(mission.substring(4));
        }
        else if (mission.startsWith("guide_")) {
            return Integer.parseInt(mission.substring(6));
        }
        else if (mission.startsWith("daily_")) {
            return Integer.parseInt(mission.substring(6));
        }
        return Integer.parseInt(mission);
    }

    @Configuration
    public class WebConfig implements WebMvcConfigurer {

        @Autowired
        private HttpRequestLoggerInterceptor requestLoggerInterceptor;

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(requestLoggerInterceptor);
        }

        // 把所有请求包装成 ContentCachingRequestWrapper，使 afterCompletion 能读到 body
        @Bean
        public FilterRegistrationBean<OncePerRequestFilter> contentCachingFilter() {
            OncePerRequestFilter filter = new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
                    if (request instanceof ContentCachingRequestWrapper) {
                        filterChain.doFilter(request, response);
                    } else {
                        filterChain.doFilter(new ContentCachingRequestWrapper(request), response);
                    }
                }
            };
            FilterRegistrationBean<OncePerRequestFilter> bean = new FilterRegistrationBean<>(filter);
            bean.addUrlPatterns("/*");
            bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return bean;
        }
    }


    // 获取 secret
    /* 暂停使用
    public static String getSecretByIP(String ip) {
        return IP_SECRET_MAP.get(ip);
    }
    */

    /**
     * 活动关卡解锁链：{stageId: {next, star, sub, hard}}
     * 数据来源：
     *   1) data/battle/stage.json 的 "Activity" 段（手写，优先）
     *   2) stage_table 的 unlockCondition 反查（自动补全，绝大多数活动关靠这里）
     *      act55side_02.unlockCondition = [{stageId: act55side_01, completeState: PASS}]
     *      → act55side_01.next = act55side_02
     */
    public static JSONObject buildActivityStage() {
        JSONObject out = new JSONObject(true);
        try {
            JSONObject file = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/battle/stage.json");
            JSONObject manual = file == null ? null : file.getJSONObject("Activity");
            if (manual != null) {
                for (String k : manual.keySet()) {
                    JSONObject one = manual.getJSONObject(k);
                    out.put(k, one == null ? new JSONObject(true) : one);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[activityStage] 读 stage.json 的 Activity 段失败: {}", e.toString());
        }
        if (stageTable == null) {
            return out;
        }
        int auto = 0;
        for (String cur : stageTable.keySet()) {
            JSONObject cfg = stageTable.getJSONObject(cur);
            JSONArray cond = cfg == null ? null : cfg.getJSONArray("unlockCondition");
            if (cond == null || cond.isEmpty()) {
                continue;
            }
            // 只认「前置通关」的活动关
            for (int i = 0; i < cond.size(); i++) {
                JSONObject c = cond.getJSONObject(i);
                String prev = c == null ? null : c.getString("stageId");
                if (prev == null || "PASS".equals(c.getString("completeState")) == false) {
                    continue;
                }
                if (!prev.startsWith("act") || !cur.startsWith("act")) {
                    continue;
                }
                JSONObject prevNode = out.getJSONObject(prev);
                if (prevNode == null) {
                    prevNode = new JSONObject(true);
                    prevNode.put("next", (Object) null);
                    prevNode.put("star", (Object) null);
                    prevNode.put("sub", (Object) null);
                    prevNode.put("hard", (Object) null);
                    out.put(prev, prevNode);
                }
                if (prevNode.getString("next") == null) {
                    prevNode.put("next", cur);
                    auto++;
                }
            }
        }
        LOGGER.info("[activityStage] 活动解锁链 {} 条（自动补全 next {} 条）", out.size(), auto);
        return out;
    }

    public static JSONObject buildRetroStage() {
        JSONObject out = new JSONObject(true);
        JSONObject stageList;
        try {
            JSONObject raw = readJsonLenient(System.getProperty("user.dir") + "/data/excel/retro_table.json");
            stageList = raw == null ? null : raw.getJSONObject("stageList");
        } catch (Exception e) {
            LOGGER.warn("[retroStage] 读 retro_table.stageList 失败: {}", e.toString());
            return out;
        }
        if (stageList == null) {
            LOGGER.warn("[retroStage] retro_table 里没有 stageList");
            return out;
        }
        int auto = 0;
        for (String cur : stageList.keySet()) {
            JSONObject cfg = stageList.getJSONObject(cur);
            JSONArray cond = cfg == null ? null : cfg.getJSONArray("unlockCondition");
            if (cond == null || cond.isEmpty()) {
                continue;
            }
            for (int i = 0; i < cond.size(); i++) {
                JSONObject c = cond.getJSONObject(i);
                String prev = c == null ? null : c.getString("stageId");
                if (prev == null || !"PASS".equals(c.getString("completeState"))) {
                    continue;
                }
                if (!stageList.containsKey(prev)) {
                    continue;   // 前置在主线/活动里，别传内部不串
                }
                JSONObject node = out.getJSONObject(prev);
                if (node == null) {
                    node = new JSONObject(true);
                    node.put("next", (Object) null);
                    node.put("star", (Object) null);
                    node.put("sub", (Object) null);
                    node.put("hard", (Object) null);
                    out.put(prev, node);
                }
                if (node.getString("next") == null) {
                    node.put("next", cur);
                    auto++;
                }
            }
        }
        // 让所有 retro 关卡都有节点（终端关也需要一条记录，便于查询）
        for (String sid : stageList.keySet()) {
            if (!out.containsKey(sid)) {
                JSONObject node = new JSONObject(true);
                JSONObject cfg = stageList.getJSONObject(sid);
                String hard = cfg == null ? null : cfg.getString("hardStagedId");
                node.put("next", (Object) null);
                node.put("star", (Object) null);
                node.put("sub", (Object) null);
                node.put("hard", hard);
                out.put(sid, node);
            }
        }
        LOGGER.info("[retroStage] 别传解锁链 {} 条（自动补全 next {} 条）", out.size(), auto);
        return out;
    }

    public static JSONObject resolveStageChain(String stageId, boolean isRetro) {
        if (stageId == null) {
            return null;
        }
        JSONObject node;
        if (isRetro && retroStage != null) {
            node = retroStage.getJSONObject(stageId);
            if (node != null) {
                return node;
            }
        }
        if (stageId.startsWith("act") && activityStage != null) {
            node = activityStage.getJSONObject(stageId);
            if (node != null) {
                return node;
            }
        }
        if (mainStage != null) {
            node = mainStage.getJSONObject(stageId);
            if (node != null) {
                return node;
            }
        }
        // 兜底：活动链里找一次（例如 act 关没进 activityStage 但进了别的分支）
        if (activityStage != null) {
            node = activityStage.getJSONObject(stageId);
            if (node != null) {
                return node;
            }
        }
        if (retroStage != null) {
            return retroStage.getJSONObject(stageId);
        }
        return null;
    }

    /** 新建一条空的关卡记录（关卡不在用户数据里时用） */


    /**
     * 用 {@code data/defaultSyncData.json} 生成**新账号**存档，并把「时间相关」字段按当前时间归一。
     *
     * <p>模板里的 {@code checkIn.checkInGroupId}、{@code campaignsV2.open.*}、保全赛季、ACT9D0/tshop、
     * 记录修复区块都是「写模板时那一刻」的快照；如果直接沿用，新号会拿到过期值（要等首次 syncData 自愈才修正，
     * 中途客户端会看到过期签到组/剿灭期次）。这里在**建号时**就调一遍已有的自愈函数，保证新建即正确。
     *
     * @return 新账号 user 存档（深拷贝，不会污染 DefaultSyncData 模板）
     */
    public static JSONObject newUserDataFromTemplate() {
        if (DefaultSyncData == null) {
            return new JSONObject(true);
        }
        JSONObject userData = JSONObject.parseObject(DefaultSyncData.toJSONString());
        long now = getTimestamp();
        JSONObject status = userData.getJSONObject("status");
        if (status != null) {
            status.put("registerTs", now);
            status.put("lastApAddTime", now);
        }
        // 签到组：按 checkin_table 的真实时间窗解析（模板值会随时间过期）
        try {
            String group = com.hypergryph.arknights.core.work.checkNeedChangeGroup
                    .resolveActiveGroup(now);
            JSONObject checkIn = userData.getJSONObject("checkIn");
            if (checkIn != null && group != null && !group.isEmpty()) {
                checkIn.put("checkInGroupId", group);
                checkIn.put("checkInRewardIndex", 0);
                checkIn.put("checkInHistory", new JSONArray());
            }
        } catch (Exception e) {
            LOGGER.warn("[newUser] 签到组归一到当前期次失败: {}", e.toString());
        }
        // 剿灭：周轮换/实例/全开期次
        try {
            com.hypergryph.arknights.game.campaignV2.syncRotationAndWeekly(userData);
        } catch (Exception e) {
            LOGGER.warn("[newUser] 剿灭期次同步失败: {}", e.toString());
        }
        // 活动 TYPE_ACT9D0 + tshop 模板商店
        try {
            com.hypergryph.arknights.game.account.repairActiveAct9D0AndTshop(userData, now);
        } catch (Exception e) {
            LOGGER.warn("[newUser] ACT9D0/tshop 补齐失败: {}", e.toString());
        }
        // 保全派驻赛季
        try {
            com.hypergryph.arknights.game.tower.syncSeason(userData, now);
        } catch (Exception e) {
            LOGGER.warn("[newUser] 保全赛季同步失败: {}", e.toString());
        }
        // 记录修复区块/足迹
        try {
            com.hypergryph.arknights.game.retro.syncRetroBlocks(userData);
        } catch (Exception e) {
            LOGGER.warn("[newUser] 记录修复区块同步失败: {}", e.toString());
        }
        // 全活动第一关（dungeon.stages 补建；模板已有也走一遍，防止模板/表更新后漏项）
        try {
            int fs = com.hypergryph.arknights.game.activityFirstStages.repair(userData);
            if (fs > 0) {
                LOGGER.info("[newUser] 补建全活动第一关 {} 个", fs);
            }
        } catch (Exception e) {
            LOGGER.warn("[newUser] 全活动第一关补建失败: {}", e.toString());
        }
        // 卫戍协议终端主题（非限时主题补进 autochessPerm.skins）
        try {
            int acs = com.hypergryph.arknights.game.autoChessPerm.syncAutochessSkins(userData);
            if (acs > 0) {
                LOGGER.info("[newUser] 卫戍协议主题自愈 {} 项", acs);
            }
        } catch (Exception e) {
            LOGGER.warn("[newUser] 卫戍协议主题自愈失败: {}", e.toString());
        }
        return userData;
    }

    public static JSONObject newStageRecord(String stageId) {
        JSONObject rec = new JSONObject(true);
        rec.put("stageId", stageId);
        rec.put("completeTimes", 0);
        rec.put("startTimes", 0);
        rec.put("practiceTimes", 0);
        rec.put("state", 0);
        rec.put("hasBattleReplay", 0);
        // 官服 dungeon.stages 只有这 6 个键，没有 noCostCnt（audit-d 实测 421 关字段普查）
        return rec;
    }

    public static JSONObject readJsonLenient(String path) {
        try {
            return IOTools.ReadJsonFile(path);
        } catch (Exception first) {
            try {
                String text = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                        java.nio.charset.StandardCharsets.UTF_8);
                java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                        "((?:\"(?:[^\"\\\\]|\\\\.)*\")\\s*:\\s*)(?=(?:\"(?:[^\"\\\\]|\\\\.)*\")\\s*:)");
                java.util.regex.Matcher m = p.matcher(text);
                StringBuilder sb = new StringBuilder();
                int fixed = 0;
                int last = 0;
                while (m.find()) {
                    sb.append(text, last, m.start());
                    sb.append(m.group(1)).append('{');
                    last = m.end();
                    fixed++;
                }
                sb.append(text.substring(last));
                return JSONObject.parseObject(sb.toString(), com.alibaba.fastjson.parser.Feature.OrderedField);
            } catch (Exception second) {
                return new JSONObject();
            }
        }
    }

    public static volatile long lastReloadMs = 0;

    public static volatile long lastReloadTs = 0;

    public static void reloadServerConfig() {
        long startTime = System.currentTimeMillis();
        LOGGER.info("载入服务器配置...");
        serverConfig = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/config.json");
        enableServer = serverConfig.getJSONObject("server").getBooleanValue("enableServer");
        LOGGER.info("载入游戏数据...");
        ClassicGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/ClassicGoodList.json");
        checkIn = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/checkin_table.json").getJSONObject("groups");
        monthlyPass = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/checkin_table.json").getJSONObject("monthlySubItem");
        openServer = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/open_server_table.json");
        DefaultSyncData = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/defaultSyncData.json");
        characterJson = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/character_table.json");
        storyTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/story_table.json");
        roguelikeTopicTable = readJsonLenient(System.getProperty("user.dir") + "/data/excel/roguelike_topic_table.json");
        roguelikeTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/roguelike_table.json");
        stageTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/stage_table.json").getJSONObject("stages");
        itemTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/item_table.json").getJSONObject("items");
        // 18 类奖励路由要用的整表 / 常量表
        itemTableFull = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/item_table.json");
        gamedataConst = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/gamedata_const.json");
        charMetaTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/char_meta_table.json");
        medalTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/medal_table.json");
        handbookInfoTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/handbook_info_table.json");
        favorTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/favor_table.json");
        storyReviewTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/story_review_table.json");
        storyReviewMetaTable = readJsonLenient(System.getProperty("user.dir") + "/data/excel/story_review_meta_table.json");
        mainStage = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/battle/stage.json").getJSONObject("MainStage");
        activityStage = buildActivityStage();
        retroStage = buildRetroStage();
        CAMPAIGN_TABLE = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/campaign_table.json");
        sandBoxPermTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/sandbox_perm_table.json");
        try {
            JSONObject campaignRaw = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/battle/campaignStages.json");
            campaignStages = campaignRaw == null ? new JSONObject() : campaignRaw.getJSONObject("CampaignStage");
            if (campaignStages == null) {
                campaignStages = new JSONObject();
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[init] campaignStages.json 读取失败: " + e.toString());
            campaignStages = new JSONObject();
        }
        // 官服 campaignRewards.json 顶层键是 CampaignReward（原实现误取 equipDict → 恒为 null，audit-c/06-1）
        JSONObject campaignRewardsRaw = IOTools.ReadJsonFile(
                System.getProperty("user.dir") + "/data/battle/campaignRewards.json");
        campaignRewards = campaignRewardsRaw == null ? null
                : (campaignRewardsRaw.getJSONObject("CampaignReward") != null
                        ? campaignRewardsRaw.getJSONObject("CampaignReward")
                        : campaignRewardsRaw);
        LOGGER.info("[init] campaignRewards 节点数 {}", campaignRewards == null ? 0 : campaignRewards.size());
        uniequipTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/uniequip_table.json").getJSONObject("equipDict");
        charPatchTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/char_patch_table.json");
        retroTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/retro_table.json");
        com.hypergryph.arknights.core.voucher.VoucherTable.load();
        mailTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/mail/mail_table.json");
        skinGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/SkinGoodList.json");
        JSONObject skinTableAll = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/skin_table.json");
        skinTableFull = skinTableAll;
        skinTable = skinTableAll.getJSONObject("charSkins");
        charwordTable = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/charword_table.json");
        CashGoodList = IOTools.ReadJsonArray(System.getProperty("user.dir") + "/data/shop/CashGoodList.json");
        GPGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/GPGoodList.json");
        normalGachaData = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/normalGacha.json");
        LowGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/LowGoodList.json");
        HighGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/HighGoodList.json");
        ExtraGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/ExtraGoodList.json");
        LMTGSGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/LMTGSGoodList.json");
        EPGSGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/EPGSGoodList.json");
        RepGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/RepGoodList.json");
        FurniGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/FurniGoodList.json");
        SocialGoodList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/SocialGoodList.json");
        AllProductList = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/shop/AllProductList.json");
        CrisisData = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/crisis/cc12.json");
        CrisisV2Data = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/crisisv2/cc3.json");
        buildingData = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/building_data.json").getJSONObject("workshopFormulas");
        try {
            JSONObject buildingFull = IOTools.ReadJsonFile(
                    System.getProperty("user.dir") + "/data/excel/building_data.json");
            JSONObject custom = buildingFull == null ? null : buildingFull.getJSONObject("customData");
            buildingFurnitureData = custom == null ? null : custom.getJSONObject("furnitures");
        } catch (Exception e) {
            LOGGER.warn("[init] building_data.customData.furnitures 读取失败: " + e.toString());
            buildingFurnitureData = null;
        }
        if (buildingFurnitureData == null) {
            buildingFurnitureData = new JSONObject();
        }
        long endTime = System.currentTimeMillis();
        lastReloadMs = endTime - startTime;
        lastReloadTs = endTime / 1000L;
        LOGGER.info("载入完成，耗时：{}ms（config + 全部 JSON 表 + 商店数据 + 券池）", lastReloadMs);
    }

    static {
        enableServer = serverConfig.getJSONObject("server").getBooleanValue("enableServer");
        DefaultSyncData = new JSONObject();
        checkIn = new JSONObject();
        monthlyPass = new JSONObject();
        openServer = new JSONObject();
        characterJson = new JSONObject();
        roguelikeTopicTable = new JSONObject();
        roguelikeTable = new JSONObject();
        stageTable = new JSONObject();
        itemTable = new JSONObject();
        itemTableFull = new JSONObject();
        gamedataConst = new JSONObject();
        charMetaTable = new JSONObject();
        medalTable = new JSONObject();
        handbookInfoTable = new JSONObject();
        favorTable = new JSONObject();
        storyReviewTable = new JSONObject();
        storyReviewMetaTable = new JSONObject();
        mainStage = new JSONObject();
        activityStage = new JSONObject();
        normalGachaData = new JSONObject();
        uniequipTable = new JSONObject();
        charPatchTable = new JSONObject();
        retroTable = new JSONObject();
        skinGoodList = new JSONObject();
        skinTable = new JSONObject();
        charwordTable = new JSONObject();
        sandBoxPermTable = new JSONObject();
        CrisisData = new JSONObject();
        CrisisV2Data = new JSONObject();
        CashGoodList = new JSONArray();
        GPGoodList = new JSONObject();
        LowGoodList = new JSONObject();
        HighGoodList = new JSONObject();
        ExtraGoodList = new JSONObject();
        LMTGSGoodList = new JSONObject();
        EPGSGoodList = new JSONObject();
        RepGoodList = new JSONObject();
        FurniGoodList = new JSONObject();
        SocialGoodList = new JSONObject();
        AllProductList = new JSONObject();
        unlockActivity = new JSONObject();
        buildingData = new JSONObject();
        buildingFurnitureData = new JSONObject();
        ClassicGoodList = new JSONObject();
        storyTable = new JSONObject();
        campaignRewards = new JSONObject();
        ConsoleCommandManager = new CommandManager();
        Sender = () -> {
            return "Console";
        };
    }
}