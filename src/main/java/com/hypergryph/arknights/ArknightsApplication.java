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
    public static JSONObject RepGoodList;
    public static JSONObject FurniGoodList;
    public static JSONObject SocialGoodList;
    public static JSONObject AllProductList;
    public static JSONObject unlockActivity;
    public static JSONObject buildingData;
    public static JSONObject storyTable;
    public static JSONObject CAMPAIGN_TABLE;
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
        LOGGER.info("服务端版本 v0.5.1.5 Beta");
        LOGGER.info("客户端版本1: CN Android 2.7.81");
        LOGGER.info("客户端版本2: CN Windows 2.7.81:");
        LOGGER.info("客户端版本3: Global Android 37.7.41");
        LOGGER.info("构建时间 2026年10月19日 12:00:00");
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
        if (ArknightsApplication.serverConfig.getJSONObject("char").getBoolean("disableEquipUlk")) {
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
            case "FURN" -> 11;          // 家具
            case "CHAR_SKIN" -> 12;      // 时装
            case "EMOTICON_SET" -> 13;   // 表情
            case "NAME_CARD_SKIN" -> 14; // 名片皮肤
            default -> -1;
        };
    }

    public static long getTimestamp() {
        // 读取 JSON 配置中的时间字符串
        String ts = serverConfig.getJSONObject("timer").getString("set_server_time");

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
    public static JSONObject newStageRecord(String stageId) {
        JSONObject rec = new JSONObject(true);
        rec.put("stageId", stageId);
        rec.put("completeTimes", 0);
        rec.put("startTimes", 0);
        rec.put("practiceTimes", 0);
        rec.put("state", 0);
        rec.put("hasBattleReplay", 0);
        rec.put("noCostCnt", 0);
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
        mainStage = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/battle/stage.json").getJSONObject("MainStage");
        activityStage = buildActivityStage();
        retroStage = buildRetroStage();
        CAMPAIGN_TABLE = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/excel/campaign_table.json");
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
        campaignRewards = IOTools.ReadJsonFile(System.getProperty("user.dir") + "/data/battle/campaignRewards.json").getJSONObject("equipDict");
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
        mainStage = new JSONObject();
        activityStage = new JSONObject();
        normalGachaData = new JSONObject();
        uniequipTable = new JSONObject();
        charPatchTable = new JSONObject();
        retroTable = new JSONObject();
        skinGoodList = new JSONObject();
        skinTable = new JSONObject();
        charwordTable = new JSONObject();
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
        ClassicGoodList = new JSONObject();
        storyTable = new JSONObject();
        campaignRewards = new JSONObject();
        ConsoleCommandManager = new CommandManager();
        Sender = () -> {
            return "Console";
        };
    }
}