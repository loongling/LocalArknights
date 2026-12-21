package com.hypergryph.arknights.core.function;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public final class RogueMapGen {
    
    private static final String SEED_ALPHABET = "0123456789AEIOUaeiou";

    private RogueMapGen() {
    }

    // 生成 20 位字符集随机串
    public static String randomSeedPart() {
        Random r = new Random();
        return randomSeedPart(r);
    }

    // 用指定随机源生成 20 位 seed（供地图生成复用同一序列）
    private static String randomSeedPart(Random r) {
        StringBuilder sb = new StringBuilder(20);
        for (int i = 0; i < 20; i++) {
            sb.append(SEED_ALPHABET.charAt(r.nextInt(SEED_ALPHABET.length())));
        }
        return sb.toString();
    }

    // 校验 seed 是否合法（20 位官方字符集 + 可选 ,theme,grade 后缀）
    public static boolean isValidSeed(String seed) {
        if (seed == null || seed.isEmpty()) {
            return false;
        }
        String part = seed.contains(",") ? seed.substring(0, seed.indexOf(',')) : seed;
        if (part.length() != 20) {
            return false;
        }
        for (int i = 0; i < part.length(); i++) {
            if (SEED_ALPHABET.indexOf(part.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    // 完整 seed：<20 位>,<theme>,<modeGrade>
    public static String makeSeed(String theme, int modeGrade) {
        return randomSeedPart() + "," + theme + "," + modeGrade;
    }

    public static List<String> nodeTypeNames(String theme) {
        List<String> out = new ArrayList<>();
        JSONObject details = themeDetails(theme);
        JSONObject nodeTypeData = details == null ? null : details.getJSONObject("nodeTypeData");
        if (nodeTypeData == null) {
            out.add("BATTLE_NORMAL");
            out.add("BATTLE_ELITE");
            out.add("BATTLE_BOSS");
            out.add("SHOP");
            out.add("REST");
            out.add("INCIDENT");
            out.add("TREASURE");
            return out;
        }
        out.addAll(nodeTypeData.keySet());
        return out;
    }

    /**
     * rogue_6 节点位值 —— 以客户端 GA（global-metadata.dat v29）中
     * Torappu.RoguelikeEventType 枚举常量为准（metadata 自定义 varint+zigzag
     * 默认值编码已解码，30 个单值与官服抓包表逐项吻合）：
     *   0 NONE, 1 BATTLE_NORMAL, 2 BATTLE_ELITE, 4 BATTLE_BOSS, 8 SHOP, 16 REST,
     *   32 INCIDENT, 64 TREASURE, 128 ENTERTAINMENT, 256 UNKNOWN, 512 WISH,
     *   1024 SACRIFICE, 2048 EXPEDITION, 4096 BATTLE_SHOP, 8192 PORTAL,
     *   16384 MISSION, 32768 STORY, 65536 STORY_HIDDEN, 131072 ALCHEMY,
     *   262144 DUEL, 524288 STASHED_RECRUIT, 1048576 SPECIAL_ZONE,
     *   2097152 SCRAP_SHOP, 4194304 DOOR, 8388608 FINAL, 16777216 EVACUATE,
     *   33554432 EMPLOY, 67108864 LIGHT, 134217728 BATTLE_SAVAGE, 268435456 EMPTY
     * 枚举内组合位（同样从 metadata 解出）：
     *   BATTLES = 0x08000007 (BN|BE|BB|BATTLE_SAVAGE)
     *   CHOICES = 0x019DEEF0
     *   EVENTS  = 0x17FDFEF8
     *   ALL     = 0x1FFDFEFF (全量 - ALCHEMY - UNKNOWN)
     */
    private static final java.util.Map<String, Integer> ROGUE6_BITS = new java.util.HashMap<>();
    static {
        ROGUE6_BITS.put("NONE", 0);
        ROGUE6_BITS.put("BATTLE_NORMAL", 1);
        ROGUE6_BITS.put("BATTLE_ELITE", 2);
        ROGUE6_BITS.put("BATTLE_BOSS", 4);
        ROGUE6_BITS.put("SHOP", 8);
        ROGUE6_BITS.put("REST", 16);
        ROGUE6_BITS.put("INCIDENT", 32);
        ROGUE6_BITS.put("TREASURE", 64);
        ROGUE6_BITS.put("ENTERTAINMENT", 128);
        ROGUE6_BITS.put("UNKNOWN", 256);
        ROGUE6_BITS.put("BATTLE", 256); // 旧名兼容，正式枚举名是 UNKNOWN
        ROGUE6_BITS.put("WISH", 512);
        ROGUE6_BITS.put("SACRIFICE", 1024);
        ROGUE6_BITS.put("EXPEDITION", 2048);
        ROGUE6_BITS.put("BATTLE_SHOP", 4096);
        ROGUE6_BITS.put("PORTAL", 8192);
        ROGUE6_BITS.put("MISSION", 16384);
        ROGUE6_BITS.put("STORY", 32768);
        ROGUE6_BITS.put("STORY_HIDDEN", 65536);
        ROGUE6_BITS.put("ALCHEMY", 131072);
        ROGUE6_BITS.put("DUEL", 262144);
        ROGUE6_BITS.put("STASHED_RECRUIT", 524288);
        ROGUE6_BITS.put("SPECIAL_ZONE", 1048576);
        ROGUE6_BITS.put("SCRAP_SHOP", 2097152);
        ROGUE6_BITS.put("DOOR", 4194304);
        ROGUE6_BITS.put("FINAL", 8388608);
        ROGUE6_BITS.put("EVACUATE", 16777216);
        ROGUE6_BITS.put("EMPLOY", 33554432);
        ROGUE6_BITS.put("LIGHT", 67108864);
        ROGUE6_BITS.put("BATTLE_SAVAGE", 134217728);
        ROGUE6_BITS.put("EMPTY", 268435456);
    }

    /** 校验指定节点类型名是否在当前主题的 nodeTypeData 白名单内 */
    public static boolean isAllowedNodeType(String theme, String typeName) {
        if (typeName == null || typeName.isEmpty()) {
            return false;
        }
        List<String> names = nodeTypeNames(theme);
        return names != null && names.contains(typeName);
    }

    /** 若节点类型名不在当前主题白名单内，安全降级为 INCIDENT */
    public static String sanitizeNodeType(String theme, String typeName) {
        if (isAllowedNodeType(theme, typeName)) {
            return typeName;
        }
        return "INCIDENT";
    }

    /** 校验指定节点位值是否在当前主题的 nodeTypeData 白名单内 */
    public static boolean isAllowedNodeType(String theme, int bit) {
        String name = BIT_TO_NAME.get(bit);
        return isAllowedNodeType(theme, name);
    }

    /** 若节点位值不在当前主题白名单内，安全降级为 INCIDENT(32) */
    public static int sanitizeNodeType(String theme, int bit) {
        if (isAllowedNodeType(theme, bit)) {
            return bit;
        }
        int inc = typeBit(theme, "INCIDENT");
        return inc != 0 ? inc : 32;
    }

    public static int typeBit(String theme, String typeName) {
        if (typeName == null) {
            return 0;
        }
        if ("rogue_6".equals(theme) && ROGUE6_BITS.containsKey(typeName)) {
            return ROGUE6_BITS.get(typeName);
        }
        // GA metadata：Torappu.RoguelikeEventType 位值对 rogue_1~6 全主题通用
        // （nodeTypeData 的键顺序 ≠ 位值，旧实现按 1<<idx 算是错的）
        Integer universal = ENUM_BITS.get(typeName);
        if (universal != null) {
            return universal;
        }
        List<String> names = nodeTypeNames(theme);
        int idx = names.indexOf(typeName);
        return idx < 0 ? 0 : (1 << idx);
    }

    /** GA metadata Torappu.RoguelikeEventType 枚举名 → 位值（全主题通用，2026-11-11 解码实证） */
    private static final java.util.Map<String, Integer> ENUM_BITS = new java.util.HashMap<>();
    static {
        ENUM_BITS.put("NONE", 0);
        ENUM_BITS.put("BATTLE_NORMAL", 1);
        ENUM_BITS.put("BATTLE_ELITE", 2);
        ENUM_BITS.put("BATTLE_BOSS", 4);
        ENUM_BITS.put("SHOP", 8);
        ENUM_BITS.put("REST", 16);
        ENUM_BITS.put("INCIDENT", 32);
        ENUM_BITS.put("TREASURE", 64);
        ENUM_BITS.put("ENTERTAINMENT", 128);
        ENUM_BITS.put("UNKNOWN", 256);
        ENUM_BITS.put("WISH", 512);
        ENUM_BITS.put("SACRIFICE", 1024);
        ENUM_BITS.put("EXPEDITION", 2048);
        ENUM_BITS.put("BATTLE_SHOP", 4096);
        ENUM_BITS.put("PORTAL", 8192);
        ENUM_BITS.put("MISSION", 16384);
        ENUM_BITS.put("STORY", 32768);
        ENUM_BITS.put("STORY_HIDDEN", 65536);
        ENUM_BITS.put("ALCHEMY", 131072);
        ENUM_BITS.put("DUEL", 262144);
        ENUM_BITS.put("STASHED_RECRUIT", 524288);
        ENUM_BITS.put("SPECIAL_ZONE", 1048576);
        ENUM_BITS.put("SCRAP_SHOP", 2097152);
        ENUM_BITS.put("DOOR", 4194304);
        ENUM_BITS.put("FINAL", 8388608);
        ENUM_BITS.put("EVACUATE", 16777216);
        ENUM_BITS.put("EMPLOY", 33554432);
        ENUM_BITS.put("LIGHT", 67108864);
        ENUM_BITS.put("BATTLE_SAVAGE", 134217728);
        ENUM_BITS.put("EMPTY", 268435456);
    }

    /** 全局枚举位值 → 节点类型名反查表 */
    private static final java.util.Map<Integer, String> BIT_TO_NAME = new java.util.HashMap<>();
    static {
        for (java.util.Map.Entry<String, Integer> e : ENUM_BITS.entrySet()) {
            BIT_TO_NAME.put(e.getValue(), e.getKey());
        }
    }

    /** 该主题的节点是否带 refresh（刷新）信息：目前只有萨米（rogue_4）观测到 */
    private static boolean refreshEnabled(String theme) {
        return "rogue_4".equals(theme);
    }

    private static JSONObject themeDetails(String theme) {
        if (ArknightsApplication.roguelikeTopicTable == null) {
            return null;
        }
        JSONObject details = ArknightsApplication.roguelikeTopicTable.getJSONObject("details");
        return details == null ? null : details.getJSONObject(theme);
    }

    private static String stagePrefix(String theme) {
        switch (theme == null ? "" : theme) {
            case "rogue_2":
                return "ro2";
            case "rogue_3":
                return "ro3";
            case "rogue_4":
                return "ro4";
            case "rogue_5":
                return "ro5";
            case "rogue_6":
                return "ro6";
            default:
                return "ro1";
        }
    }

    /**
     * 官方该主题、该层的战斗关卡池（ro6_n_1_2 / ro6_e_1_1 这种），按尾号排序。
     * 官方每层 n/e 关卡数（抓包统计）：rogue_6 = 4/6/7/9/9/2/2，rogue_1 = 5/5/8/8/8/2。
     * 之前直接拼 ro6_n_3_15 这种不存在的 id，客户端开局找不到关卡。
     */
    private static java.util.List<String> stagePool(String theme, int level, boolean elite) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONObject details = themeDetails(theme);
        JSONObject stages = details == null ? null : details.getJSONObject("stages");
        if (stages == null) {
            return out;
        }
        String prefix = stagePrefix(theme) + (elite ? "_e_" : "_n_") + level + "_";
        java.util.TreeMap<Integer, String> bySeq = new java.util.TreeMap<>();
        for (String id : stages.keySet()) {
            if (!id.startsWith(prefix)) {
                continue;
            }
            String tail = id.substring(prefix.length());
            if (!tail.matches("\\d+")) {
                continue;
            }
            try {
                bySeq.put(Integer.parseInt(tail), id);
            } catch (Exception ignored) {
            }
        }
        out.addAll(bySeq.values());
        return out;
    }

    private static String stageId(String theme, int level, int seq) {
        return pickStage(theme, level, seq, false);
    }

    private static String pickStage(String theme, int level, int seq, boolean elite) {
        java.util.List<String> pool = stagePool(theme, level, elite);
        if (pool.isEmpty() && elite) {
            pool = stagePool(theme, level, false);
        }
        if (pool.isEmpty()) {
            return stagePrefix(theme) + (elite ? "_e_" : "_n_") + level + "_" + seq;
        }
        return pool.get(Math.floorMod(seq - 1, pool.size()));
    }

    private static JSONObject ZONE_POOL;

    private static synchronized JSONObject zonePool() {
        if (ZONE_POOL == null) {
            String path = System.getProperty("user.dir") + "/data/rlv2_zones.json";
            try {
                ZONE_POOL = JSONObject.parseObject(
                        new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                                java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[rlv2] 读取 rlv2_zones.json 失败: {}", e.toString());
                ZONE_POOL = new JSONObject(true);
            }
        }
        return ZONE_POOL;
    }

    /**
     * 该主题的**正常**区域模板，按序号排序：zone_1, zone_2, zone_3 ...
     * zone_portal_normal_* 是传送门子区域，不属于关卡进度序列，必须排除
     * （之前按 1000+level-1 直接取，导致第 4 关拿到传送门图、后面整体错位）
     */
    private static java.util.List<JSONObject> normalTemplates(String theme) {
        java.util.List<JSONObject> out = new java.util.ArrayList<>();
        JSONObject themeZones = zonePool().getJSONObject(theme == null ? "" : theme);
        if (themeZones == null) {
            return out;
        }
        java.util.TreeMap<Integer, JSONObject> byOrder = new java.util.TreeMap<>();
        for (String k : themeZones.keySet()) {
            JSONObject z = themeZones.getJSONObject(k);
            String id = z == null ? null : z.getString("id");
            if (id == null || !id.matches("zone_\\d+")) {
                continue;
            }
            int order;
            try {
                order = Integer.parseInt(id.substring("zone_".length()));
            } catch (Exception e) {
                continue;
            }
            byOrder.put(order, z);
        }
        for (java.util.Map.Entry<Integer, JSONObject> e : byOrder.entrySet()) {
            out.add(JSONObject.parseObject(e.getValue().toJSONString()));
        }
        return out;
    }

    /** 取某主题某个官方区域模板的干净副本（侧层/隐藏层如 r2 zone_7 绀碧摇篮 用）；找不到返回 null */
    public static JSONObject cleanTemplate(String theme, String zoneId) {
        JSONObject themeZones = zonePool().getJSONObject(theme == null ? "" : theme);
        if (themeZones == null || zoneId == null) {
            return null;
        }
        for (String k : themeZones.keySet()) {
            JSONObject z = themeZones.getJSONObject(k);
            if (z != null && zoneId.equals(z.getString("id"))) {
                return JSONObject.parseObject(z.toJSONString());
            }
        }
        return null;
    }

    private static JSONObject officialZone(String theme, int level) {
        java.util.List<JSONObject> list = normalTemplates(theme);
        // 按 zone.id == "zone_<level>" 取模板，而不是按 list 下标：
        // r2 的 1005 是 zone_7（绀碧摇篮侧层），第6层应是 zone_6 幽海丛林（无模板 → 生成器）；
        // 若按下标取，第6层会错拿 zone_7。
        JSONObject zone = null;
        String wantId = "zone_" + level;
        for (JSONObject z : list) {
            if (z != null && wantId.equals(z.getString("id"))) {
                zone = z;
                break;
            }
        }
        if (zone == null) {
            return null;
        }
        // 只有 rogue_6 网格图是四邻接；r1–r5 官方线状图**本来就有跨列斜边** (dx=1, dy=±1..±3)，
        // 之前对所有主题调用 sanitizeEdges/linkOrthogonal 会把每张 r1–r5 图重写成四邻接、加反向边、丢 key 边！
        if ("rogue_6".equals(theme)) {
            sanitizeEdges(zone);
        }
        return zone;
    }

    /** 模板里若有非四邻接的边，按四邻接重建（干净模板原样不动，保证与官服一致） */
    private static void sanitizeEdges(JSONObject zone) {
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n == null ? null : n.getJSONObject("pos");
            JSONArray next = n == null ? null : n.getJSONArray("next");
            if (pos == null || next == null) {
                continue;
            }
            for (int i = 0; i < next.size(); i++) {
                JSONObject t = next.getJSONObject(i);
                int d = Math.abs(t.getIntValue("x") - pos.getIntValue("x"))
                        + Math.abs(t.getIntValue("y") - pos.getIntValue("y"));
                if (d != 1) {
                    ArknightsApplication.LOGGER.info("[rlv2] 模板 {} 存在斜边，按四邻接重建", zone.getString("id"));
                    linkOrthogonal(nodes);
                    return;
                }
            }
        }
    }

    private static int deepestOfficiaLevel(String theme) {
        return normalTemplates(theme).size();
    }

    /** 官方该主题一共几个区域（rogue_1=6 / rogue_2=7 / rogue_3=7 / rogue_4=8 / rogue_5=8 / rogue_6=7） */
    public static int officialZoneCount(String theme) {
        JSONObject details = themeDetails(theme);
        JSONObject zones = details == null ? null : details.getJSONObject("zones");
        if (zones == null) {
            return 0;
        }
        int n = 0;
        for (String k : zones.keySet()) {
            if (k.matches("zone_\\d+")) {
                n++;
            }
        }
        return n;
    }

    /**
     * 官服的网格地图：`next` 只连**上下左右相邻**的格子（四邻接），不会斜着连。
     * 实测样本（rogue_3 首层 8 节点）：
     *   (0,0)→(1,0)；(0,1)→(1,1)；(1,0)→(0,0),(1,1)；(1,1)→(0,1),(1,0)
     * 这里统一按四邻接重建所有 next。
     */
    private static void linkOrthogonal(JSONObject nodes) {
        java.util.Set<String> alive = new java.util.HashSet<>();
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n == null ? null : n.getJSONObject("pos");
            if (pos != null) {
                alive.add(pos.getIntValue("x") + "," + pos.getIntValue("y"));
            }
        }
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            int x = pos.getIntValue("x");
            int y = pos.getIntValue("y");
            JSONArray next = new JSONArray();
            for (int[] d : dirs) {
                if (alive.contains((x + d[0]) + "," + (y + d[1]))) {
                    JSONObject p = new JSONObject(true);
                    p.put("x", x + d[0]);
                    p.put("y", y + d[1]);
                    next.add(p);
                }
            }
            n.put("next", next);
        }
    }

    /** EMPTY 节点位（官服 nodeTypeData 里 EMPTY 实测 268435456） */
    private static final int EMPTY_BIT = 268435456;

    /**
     * 官服抓包的区域是"打了一半"的快照：可能整个缺起点节点，或者 x=0 的节点是 EMPTY（空洞）。
     * 客户端把玩家放在空洞节点上就会报「非法位置」，地图整块不渲染。
     * 这里保证 x=0 至少有一个非 EMPTY 节点；没有就把节点整体右移一列，补一个真正的入口节点。
     */
    /**
     * 官服抓包的区域是"打了一半"的快照：常常整块缺起点节点，x=0 的节点还是 EMPTY 空洞。
     * 客户端（RL06DataUtil.ParseRoute）会按 next 逐列算行走路径，
     * 空洞/后向边/断链都会导致 "[rl06] _CalculateWalkPath fail, path find path"→ 无法移动。
     * 这里重建成合法的前向网格：
     *   ① 丢掉 EMPTY 空洞节点
     *   ② 剩余节点整体左移到 x=1 起（保持列内顺序）
     *   ③ next 只保留「正前方一列且目标存在」的边；空的话连到前一列最近节点
     *   ④ 补入口 index="0" pos=(0,0) type=BATTLE_NORMAL + stageId，next=第 1 列全部节点
     */
    private static JSONObject ensureLegalEntry(JSONObject zone, String theme, int level) {
        JSONObject nodes = zone == null ? null : zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return zone;
        }
        // ① 去掉 EMPTY 空洞
        java.util.List<String> drop = new java.util.ArrayList<>();
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            if (n == null || n.getIntValue("type") == EMPTY_BIT) {
                drop.add(k);
            }
        }
        for (String k : drop) {
            nodes.remove(k);
        }
        // 抓包快照里的 fts 是「别人打到一半」的痕迹，新局必须清掉，否则地图一进来就有已访问节点
        for (String k : nodes.keySet()) {
            nodes.getJSONObject(k).remove("fts");
        }
        if (nodes.isEmpty()) {
            return zone;
        }
        // ② 整体左移到 x=1 起
        int minX = Integer.MAX_VALUE;
        for (String k : nodes.keySet()) {
            minX = Math.min(minX, nodes.getJSONObject(k).getJSONObject("pos").getIntValue("x"));
        }
        int shift = 1 - minX;
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            pos.put("x", pos.getIntValue("x") + shift);
        }
        // ③ 四邻接连边（官服只连上下左右，不斜连）
        linkOrthogonal(nodes);
        // ④ 入口节点
        java.util.List<JSONObject> colOne = null;
        for (String nk : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(nk);
            JSONObject pos = n.getJSONObject("pos");
            if (pos.getIntValue("x") == 1 && pos.getIntValue("y") == 0) {
                if (colOne == null) {
                    colOne = new java.util.ArrayList<>();
                }
                colOne.add(n);
            }
            if (pos.getIntValue("x") == 1) {
                n.put("visibility", 1);
            }
        }
        JSONArray entryNext = new JSONArray();
        JSONObject east = new JSONObject(true);
        east.put("x", 1);
        east.put("y", 0);
        // 入口在 (0,0)：只连正右方 (1,0)（若存在），符合四邻接
        if (nodes.getJSONObject("100") != null) {
            entryNext.add(east);
        }
        JSONObject entry = new JSONObject(true);
        entry.put("index", "0");
        JSONObject epos = new JSONObject(true);
        epos.put("x", 0);
        epos.put("y", 0);
        entry.put("pos", epos);
        entry.put("next", entryNext);
        entry.put("type", typeBit(theme, "BATTLE_NORMAL"));
        entry.put("visibility", 1);
        entry.put("stage", stageId(theme, level, 1));
        nodes.put("0", entry);
        linkOrthogonal(nodes);
        ArknightsApplication.LOGGER.info("[rlv2] 区域重建为四邻接网格（去空洞 {} 个）", drop.size());
        return zone;
    }

    private static JSONObject mirrorZone(JSONObject src, int level) {
        JSONObject out = JSONObject.parseObject(src.toJSONString());
        JSONObject nodes = out.getJSONObject("nodes");
        if (nodes == null) {
            return out;
        }
        // 原实现按「每列自己的 maxY」翻 y，同一列内的边还好，跨列的边因为两列 maxY 不同
        // 就被翻成了斜的（(0,0)→(1,1) 这种）。改成刚体反射：全图统一 maxY。
        int maxY = 0;
        for (String k : nodes.keySet()) {
            JSONObject pos = nodes.getJSONObject(k).getJSONObject("pos");
            maxY = Math.max(maxY, pos.getIntValue("y"));
        }
        JSONObject rebuilt = new JSONObject(true);
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n.getJSONObject("pos");
            int x = pos.getIntValue("x");
            int ny = maxY - pos.getIntValue("y");
            pos.put("y", ny);
            n.remove("fts");
            // index 必须和 pos 对得上（官服 index = x*100 + y），否则客户端按 index 找不到格子
            String index = String.valueOf(x * 100 + ny);
            n.put("index", index);
            rebuilt.put(index, n);
        }
        // 边跟着反射一起翻，之后按四邻接重建（顺带清掉指向不存在格子的悬空边）
        for (String k : rebuilt.keySet()) {
            JSONObject n = rebuilt.getJSONObject(k);
            JSONArray next = n.getJSONArray("next");
            if (next == null) {
                continue;
            }
            for (int i = 0; i < next.size(); i++) {
                JSONObject e = next.getJSONObject(i);
                e.put("y", maxY - e.getIntValue("y"));
            }
        }
        out.put("nodes", rebuilt);
        linkOrthogonal(rebuilt);
        out.put("id", "zone_" + level);
        out.put("index", 1000 + (level - 1));
        return out;
    }

    /**
     * 「局外 buff 没解锁就不该生成」的节点类型（数据来自 roguelike_topic_table 的
     * customizeData.<theme>.commonDevelopment.developments[*].rawDesc「探险中会出现“XX”节点」）：
     *   rogue_3_outbuff_5 平衡互惠   → SACRIFICE（失与得）
     *   rogue_3_outbuff_6 灵性经验   → PORTAL（树篱之途）
     *   rogue_3_outbuff_7 正相观察   → EXPEDITION（先行一步）
     *   rogue_4_outbuff_7 通解玄秘   → PORTAL（思维边界）
     *   rogue_4_outbuff_8 卷曲裂隙   → EXPEDITION（先行一步）
     *   rogue_4_outbuff_9 置换现实   → SACRIFICE（失与得）
     *   rogue_5_outbuff_7《先忧篇》  → EXPEDITION（先行一步）
     *   rogue_5_outbuff_8《论道篇》  → DUEL（狭路相逢）
     *   rogue_6_outbuff_7 育儿袋     → PORTAL（误入奇境）
     *   rogue_6_outbuff_9 眼睛       → EXPEDITION（先行一步）
     * rogue_1 / rogue_2 没有这套局外节点解锁（buffDesc 为空、developments 里也没有「会出现」描述）。
     */
    private static java.util.Map<String, java.util.Map<String, String>> gatedNodeTable() {
        java.util.Map<String, java.util.Map<String, String>> t = new java.util.HashMap<>();
        java.util.Map<String, String> r3 = new java.util.HashMap<>();
        r3.put("SACRIFICE", "rogue_3_outbuff_5");
        r3.put("PORTAL", "rogue_3_outbuff_6");
        r3.put("EXPEDITION", "rogue_3_outbuff_7");
        t.put("rogue_3", r3);
        java.util.Map<String, String> r4 = new java.util.HashMap<>();
        r4.put("PORTAL", "rogue_4_outbuff_7");
        r4.put("EXPEDITION", "rogue_4_outbuff_8");
        r4.put("SACRIFICE", "rogue_4_outbuff_9");
        t.put("rogue_4", r4);
        java.util.Map<String, String> r5 = new java.util.HashMap<>();
        r5.put("EXPEDITION", "rogue_5_outbuff_7");
        r5.put("DUEL", "rogue_5_outbuff_8");
        t.put("rogue_5", r5);
        java.util.Map<String, String> r6 = new java.util.HashMap<>();
        r6.put("PORTAL", "rogue_6_outbuff_7");
        r6.put("EXPEDITION", "rogue_6_outbuff_9");
        t.put("rogue_6", r6);
        return t;
    }

    /** 该主题下「已解锁」的门控节点类型名集合 */
    private static java.util.Set<String> allowedGatedTypes(String theme, java.util.Set<String> unlockedBuffs) {
        java.util.Map<String, String> gated = gatedNodeTable().get(theme == null ? "" : theme);
        java.util.Set<String> allowed = new java.util.HashSet<>();
        if (gated == null || gated.isEmpty()) {
            return allowed;
        }
        for (java.util.Map.Entry<String, String> e : gated.entrySet()) {
            if (unlockedBuffs != null && unlockedBuffs.contains(e.getValue())) {
                allowed.add(e.getKey());
            }
        }
        return allowed;
    }

    /**
     * 去掉「局外 buff 未解锁」的节点类型：
     * 模板是官服（已有进度）的快照，里面可能有 PORTAL / EXPEDITION 等；没解锁就改成普通作战
     * （有 stage 保留，没有就按层补一个真实关卡），并保持四邻接结构不变。
     */
    private static void stripGatedNodes(JSONObject zone, String theme, int level,
            java.util.Set<String> unlockedBuffs) {
        if (zone == null) {
            return;
        }
        java.util.Map<String, String> gated = gatedNodeTable().get(theme == null ? "" : theme);
        if (gated == null || gated.isEmpty()) {
            return;
        }
        java.util.Set<String> allowed = allowedGatedTypes(theme, unlockedBuffs);
        java.util.Set<Integer> gatedBits = new java.util.HashSet<>();
        for (String name : gated.keySet()) {
            if (allowed.contains(name)) {
                continue;
            }
            int bit = typeBit(theme, name);
            if (bit != 0) {
                gatedBits.add(bit);
            }
        }
        if (gatedBits.isEmpty()) {
            return;
        }
        JSONObject nodes = zone.getJSONObject("nodes");
        if (nodes == null) {
            return;
        }
        int battleBit = typeBit(theme, "BATTLE_NORMAL");
        int incidentBit = typeBit(theme, "INCIDENT");
        int fixed = 0;
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            if (n == null || !gatedBits.contains(n.getIntValue("type"))) {
                continue;
            }
            // 有 stage（先行一步会带关卡）→ 当普通作战；没有 → 当不期而遇
            String stage = n.getString("stage");
            if (stage == null || stage.isEmpty()) {
                n.put("type", incidentBit != 0 ? incidentBit : battleBit);
                n.remove("stage");
            } else {
                n.put("type", battleBit != 0 ? battleBit : 1);
            }
            fixed++;
        }
        if (fixed > 0) {
            ArknightsApplication.LOGGER.info("[rlv2] {} 第 {} 层：{} 个节点因局外 buff 未解锁被替换（已解锁={}）",
                    theme, level, fixed, allowed);
        }
    }

    // ───────────────────── 2026-12-20 r1–r5 线状地图生成器（PRTS 规则 + 抓包实测）─────────────────────
    // 层规格：cols=列数, rows=最大行数, min/maxNodes=节点数范围, exitCount=末列出口数, exitType=出口位值名,
    // entries=入口列类型（按顺序），required=中间列至少出现一次的类型。
    private static final class LinSpec {
        int cols, rows, minNodes, maxNodes, exitCount;
        String exitType;
        String[] entries;
        String[] required;

        LinSpec(int cols, int rows, int minNodes, int maxNodes, int exitCount, String exitType,
                String[] entries, String... required) {
            this.cols = cols;
            this.rows = Math.max(rows, Math.max(entries == null ? 1 : entries.length, exitCount));
            this.minNodes = minNodes;
            this.maxNodes = maxNodes;
            this.exitCount = exitCount;
            this.exitType = exitType;
            this.entries = entries == null ? new String[]{"BATTLE_NORMAL"} : entries;
            this.required = required;
        }
    }

    private static LinSpec linearSpec(String theme, int level) {
        int lv = Math.max(1, Math.min(8, level));
        switch (theme == null ? "" : theme) {
            case "rogue_1":
                switch (lv) {
                    case 1: return new LinSpec(4, 3, 6, 8, 1, "SHOP", new String[]{"BATTLE_NORMAL"});
                    case 2: return new LinSpec(4, 3, 8, 9, 2, "TREASURE", new String[]{"INCIDENT", "INCIDENT"});
                    case 3: return new LinSpec(6, 3, 12, 14, 1, "BATTLE_BOSS", new String[]{"INCIDENT", "INCIDENT"});
                    case 4: return new LinSpec(6, 3, 13, 14, 2, "TREASURE", new String[]{"INCIDENT", "BATTLE_NORMAL"});
                    case 5: return new LinSpec(7, 3, 13, 16, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT"});
                    default: return new LinSpec(4, 2, 5, 7, 1, "BATTLE_BOSS", new String[]{"SHOP"});
                }
            case "rogue_2":
                switch (lv) {
                    case 1: return new LinSpec(5, 3, 7, 9, 1, "BATTLE_SHOP", new String[]{"BATTLE_NORMAL"});
                    case 2: return new LinSpec(5, 3, 9, 11, 2, "WISH", new String[]{"BATTLE_NORMAL", "INCIDENT"});
                    case 3: return new LinSpec(6, 4, 12, 15, 1, "BATTLE_BOSS", new String[]{"INCIDENT", "BATTLE_NORMAL"});
                    case 4: return new LinSpec(6, 4, 13, 15, 2, "WISH", new String[]{"INCIDENT", "BATTLE_NORMAL"});
                    case 5: return new LinSpec(7, 3, 13, 16, 1, "BATTLE_BOSS", new String[]{"INCIDENT", "INCIDENT"});
                    case 6: return new LinSpec(4, 2, 5, 8, 1, "BATTLE_BOSS", new String[]{"BATTLE_SHOP"});
                    default: return new LinSpec(4, 2, 5, 7, 1, "BATTLE_BOSS", new String[]{"WISH", "WISH"});
                }
            case "rogue_3":
                switch (lv) {
                    case 1: return new LinSpec(4, 3, 8, 10, 2, "BATTLE_SHOP", new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL"});
                    case 2: return new LinSpec(4, 3, 9, 11, 2, "WISH", new String[]{"INCIDENT", "BATTLE_NORMAL"});
                    case 3: return new LinSpec(5, 4, 11, 14, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT", "BATTLE_NORMAL"});
                    case 4: return new LinSpec(5, 4, 13, 16, 3, "WISH", new String[]{"BATTLE_NORMAL", "INCIDENT", "BATTLE_NORMAL"});
                    case 5: return new LinSpec(6, 4, 15, 18, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT", "BATTLE_NORMAL"}, "STORY");
                    case 6: return new LinSpec(4, 2, 7, 10, 1, "BATTLE_BOSS", new String[]{"BATTLE_SHOP"});
                    default: return new LinSpec(5, 2, 9, 12, 1, "BATTLE_BOSS", new String[]{"BATTLE_SHOP"});
                }
            case "rogue_4":
                switch (lv) {
                    case 1: return new LinSpec(4, 3, 8, 9, 1, "BATTLE_SHOP", new String[]{"INCIDENT", "BATTLE_NORMAL"});
                    case 2: return new LinSpec(5, 3, 10, 11, 1, "ALCHEMY", new String[]{"STORY"});
                    case 3: return new LinSpec(6, 4, 18, 20, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT", "INCIDENT"}, "SACRIFICE");
                    case 4: return new LinSpec(6, 4, 14, 18, 1, "ALCHEMY", new String[]{"BATTLE_NORMAL", "INCIDENT", "INCIDENT"});
                    case 5: return new LinSpec(8, 4, 20, 26, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT", "INCIDENT"}, "DUEL", "PORTAL");
                    case 6: return new LinSpec(5, 3, 12, 16, 1, "BATTLE_BOSS", new String[]{"BATTLE_SHOP"});
                    case 7: return new LinSpec(4, 2, 7, 10, 1, "BATTLE_BOSS", new String[]{"BATTLE_SHOP"});
                    default: return new LinSpec(2, 1, 2, 2, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL"});
                }
            case "rogue_5":
                switch (lv) {
                    case 1: return new LinSpec(4, 3, 8, 9, 1, "SPECIAL_ZONE", new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL"});
                    case 2: return new LinSpec(4, 4, 11, 12, 2, "WISH", new String[]{"STASHED_RECRUIT", "STASHED_RECRUIT"});
                    case 3: return new LinSpec(5, 4, 14, 16, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT", "INCIDENT"});
                    case 4: return new LinSpec(5, 4, 13, 17, 2, "SPECIAL_ZONE", new String[]{"BATTLE_NORMAL", "INCIDENT"});
                    case 5: return new LinSpec(6, 4, 15, 18, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT", "INCIDENT"}, "STORY");
                    case 6: return new LinSpec(5, 3, 12, 15, 1, "BATTLE_BOSS", new String[]{"BATTLE_NORMAL", "INCIDENT"});
                    case 7: return new LinSpec(6, 3, 12, 16, 1, "BATTLE_BOSS", new String[]{"STASHED_RECRUIT"});
                    default: return new LinSpec(2, 1, 2, 2, 1, "BATTLE_BOSS", new String[]{"STORY"});
                }
            default:
                return null;
        }
    }

    private static String[] linearPool(String theme) {
        switch (theme == null ? "" : theme) {
            case "rogue_1":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT",
                        "REST", "ENTERTAINMENT", "SHOP", "TREASURE"};
            case "rogue_2":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT",
                        "REST", "ENTERTAINMENT", "BATTLE_SHOP", "SACRIFICE", "EXPEDITION", "MISSION", "PORTAL", "WISH"};
            case "rogue_3":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT",
                        "REST", "ENTERTAINMENT", "BATTLE_SHOP", "WISH", "SACRIFICE", "EXPEDITION", "PORTAL", "STORY"};
            case "rogue_4":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT",
                        "REST", "BATTLE_SHOP", "WISH", "SACRIFICE", "EXPEDITION", "PORTAL", "ALCHEMY", "DUEL", "STORY"};
            case "rogue_5":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "INCIDENT", "INCIDENT",
                        "REST", "BATTLE_SHOP", "WISH", "SACRIFICE", "EXPEDITION", "STASHED_RECRUIT", "DUEL", "STORY", "SPECIAL_ZONE"};
            default:
                return new String[]{"BATTLE_NORMAL", "INCIDENT"};
        }
    }

    private static int linearCap(int bit) {
        switch (bit) {
            case 8:      // SHOP
            case 64:     // TREASURE
            case 512:    // WISH
            case 1024:   // SACRIFICE
            case 2048:   // EXPEDITION
            case 8192:   // PORTAL
            case 16384:  // MISSION
            case 32768:  // STORY
            case 131072: // ALCHEMY
            case 262144: // DUEL
            case 1048576:// SPECIAL_ZONE
                return 1;
            case 16:     // REST
            case 128:    // ENTERTAINMENT
            case 524288: // STASHED_RECRUIT
                return 2;
            case 4096:   // BATTLE_SHOP
                return 2;
            case 2:      // ELITE
                return 2;
            default:
                return Integer.MAX_VALUE;
        }
    }

    /** 侧层/隐藏侧层通用构造：按列给出节点类型序列（PRTS 排布），相邻列全连接，最右列 zone_end */
    private static JSONObject buildSideZone(String theme, String id, String[][] cols) {
        JSONObject nodes = new JSONObject(true);
        JSONArray posList = new JSONArray();
        int n = cols.length;
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < cols[x].length; y++) {
                JSONObject nd = new JSONObject(true);
                nd.put("index", String.valueOf(x * 100 + y));
                JSONObject p = new JSONObject(true);
                p.put("x", x);
                p.put("y", y);
                nd.put("pos", p);
                JSONArray nx = new JSONArray();
                if (x < n - 1) {
                    for (int y2 = 0; y2 < cols[x + 1].length; y2++) {
                        JSONObject e = new JSONObject(true);
                        e.put("x", x + 1);
                        e.put("y", y2);
                        nx.add(e);
                    }
                }
                nd.put("next", nx);
                nd.put("type", typeBit(theme, cols[x][y]));
                if (x == n - 1) {
                    nd.put("zone_end", true);
                }
                nodes.put(String.valueOf(x * 100 + y), nd);
            }
        }
        JSONObject z = new JSONObject(true);
        z.put("id", id);
        z.put("index", 1000);
        z.put("variation", new JSONArray());
        z.put("type", 0);
        z.put("nodes", nodes);
        return z;
    }

    /** r6 误入奇境·黑潭侧层（简化 PRTS 推演：4 列 6 节点，终点 BOSS；独立 AP，通关返回原层） */
    public static JSONObject generateR6PortalZone(String seed, int level) {
        String[][] cols = {
                {"BATTLE_NORMAL", "INCIDENT"},
                {"BATTLE_ELITE", "REST"},
                {"SHOP"},
                {"BATTLE_BOSS"}};
        JSONObject z = buildSideZone("rogue_6", "zone_portal_normal_" + Math.max(1, level) + "_1", cols);
        z.put("index", 1000);
        return z;
    }

    /**
     * r3 深埋迷境（PRTS 排布 ①–⑧ 推演；官方样本 zone_s_3_2a_6 已另存模板）。
     * 树篱之途进入后按 seed 选一种；通过该层返回进入时的区域/节点。
     *  ① 3诡意行商→3诡意行商；② 2不期而遇/失与得→2同；③ 2非战斗→2非战斗→2非战斗；
     *  ④ 2战斗→3非战斗→不期而遇/兴致盎然；⑤ 2战斗→2非战斗→不期而遇/兴致盎然；
     *  ⑥ 2战斗→2~3战斗→2不期而遇；⑦ 3战斗→1得偿所愿；⑧ 3战斗。
     */
    public static JSONObject generateR3DeepForest(String seed) {
        String[][] cols;
        int idx = Math.floorMod(seed == null ? 0 : seed.hashCode(), 8);
        switch (idx) {
            case 0:
                cols = new String[][]{{"SHOP", "SHOP", "SHOP"}, {"SHOP", "SHOP", "SHOP"}};
                break;
            case 1:
                // PRTS ②：2个不期而遇/失与得 → 2个不期而遇/失与得（取不期而遇，避免失与得场景未抓包）
                cols = new String[][]{{"INCIDENT", "INCIDENT"}, {"INCIDENT", "INCIDENT"}};
                break;
            case 2:
                cols = new String[][]{{"INCIDENT", "REST"}, {"INCIDENT", "REST"}, {"INCIDENT", "REST"}};
                break;
            case 3:
                cols = new String[][]{{"BATTLE_NORMAL", "BATTLE_NORMAL"}, {"INCIDENT", "REST", "SHOP"}, {"INCIDENT"}};
                break;
            case 4:
                cols = new String[][]{{"BATTLE_NORMAL", "BATTLE_NORMAL"}, {"INCIDENT", "REST"}, {"INCIDENT"}};
                break;
            case 5:
                cols = new String[][]{{"BATTLE_NORMAL", "BATTLE_NORMAL"}, {"BATTLE_NORMAL", "BATTLE_ELITE"},
                        {"INCIDENT", "INCIDENT"}};
                break;
            case 6:
                cols = new String[][]{{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL"}, {"WISH"}};
                break;
            default:
                cols = new String[][]{{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL"}};
                break;
        }
        return buildSideZone("rogue_3", "zone_s_3_" + (idx + 1) + "a_6", cols);
    }

    /**
     * r4 诡谲断章（PRTS 固定排布 ①–④；special=时光凯旋 2紧急→2命运所指→BOSS）。
     *  ① 安全的角落→诡意行商→2战斗→不期而遇(温暖余韵)
     *  ② 狭路相逢→得偿所愿→紧急作战
     *  ③ 2普通作战→得偿所愿→紧急作战
     *  ④ 普通作战→得偿所愿→紧急作战
     *  special（待诉说的真相/时光凯旋）：2紧急作战→2命运所指→险路恶敌
     */
    public static JSONObject generateR4Portal(String seed, boolean special) {
        if (special) {
            return buildSideZone("rogue_4", "zone_portal_travel_1", new String[][]{
                    {"BATTLE_ELITE", "BATTLE_ELITE"}, {"STORY", "STORY"}, {"BATTLE_BOSS"}});
        }
        int idx = Math.floorMod(seed == null ? 0 : seed.hashCode(), 4);
        String[][] cols;
        switch (idx) {
            case 0:
                cols = new String[][]{{"REST"}, {"BATTLE_SHOP"}, {"BATTLE_NORMAL", "BATTLE_ELITE"}, {"INCIDENT"}};
                break;
            case 1:
                cols = new String[][]{{"DUEL"}, {"WISH"}, {"BATTLE_ELITE"}};
                break;
            case 2:
                cols = new String[][]{{"BATTLE_NORMAL", "BATTLE_NORMAL"}, {"WISH"}, {"BATTLE_ELITE"}};
                break;
            default:
                cols = new String[][]{{"BATTLE_NORMAL"}, {"WISH"}, {"BATTLE_ELITE"}};
                break;
        }
        return buildSideZone("rogue_4", "zone_portal_normal_" + (idx + 1), cols);
    }

    /**
     * 结局层/隐藏层固定排布（PRTS 原稿；这些层不是随机形状，必须按固定节点序列生成）：
     *  r1 f6 渴欲大厅：商店→安全角落→1战斗→险路恶敌
     *  r2 f6 幽海丛林：商店→安全角落→1战斗→险路恶敌
     *  r3 f6 远见之构：商店→2非战斗→2战斗→险路恶敌；f7 永恒之尘：商店→命运所指→战斗→命运所指→险路恶敌
     *  r4 f6 辉光天顶 / f7 逍遥兰若：商店→2非战斗→2战斗→2去伪存真→险路恶敌；f8 无终安息：仅 1 个险路恶敌
     *  r5 f6 始末陵：2非战斗→1~2非战斗→1~2战斗→1~2命运所指→险路恶敌；
     *     f7 明灭顶：指点迷津→战斗→误入奇境(特)→诡意行商→命运所指→险路恶敌；f8 来去处：命运所指→险路恶敌
     */
    private static String[][] linearFixedColumns(String theme, int level) {
        switch (theme == null ? "" : theme) {
            case "rogue_1":
                if (level == 6) {
                    return new String[][]{{"SHOP"}, {"REST"}, {"BATTLE_NORMAL"}, {"BATTLE_BOSS"}};
                }
                break;
            case "rogue_2":
                if (level == 6) {
                    return new String[][]{{"BATTLE_SHOP"}, {"REST"}, {"BATTLE_NORMAL"}, {"BATTLE_BOSS"}};
                }
                break;
            case "rogue_3":
                if (level == 6) {
                    return new String[][]{{"BATTLE_SHOP"}, {"INCIDENT", "REST"},
                            {"BATTLE_NORMAL", "BATTLE_ELITE"}, {"BATTLE_BOSS"}};
                }
                if (level == 7) {
                    return new String[][]{{"BATTLE_SHOP"}, {"STORY"}, {"BATTLE_NORMAL"}, {"STORY"}, {"BATTLE_BOSS"}};
                }
                break;
            case "rogue_4":
                if (level == 6 || level == 7) {
                    return new String[][]{{"BATTLE_SHOP"}, {"REST", "INCIDENT"},
                            {"BATTLE_NORMAL", "BATTLE_ELITE"}, {"ALCHEMY", "ALCHEMY"}, {"BATTLE_BOSS"}};
                }
                if (level == 8) {
                    return new String[][]{{"BATTLE_BOSS"}};
                }
                break;
            case "rogue_5":
                if (level == 6) {
                    return new String[][]{{"INCIDENT", "REST"}, {"INCIDENT", "INCIDENT"},
                            {"BATTLE_NORMAL", "BATTLE_NORMAL"}, {"STORY", "STORY"}, {"BATTLE_BOSS"}};
                }
                if (level == 7) {
                    return new String[][]{{"STASHED_RECRUIT"}, {"BATTLE_NORMAL"}, {"SPECIAL_ZONE"},
                            {"BATTLE_SHOP"}, {"STORY"}, {"BATTLE_BOSS"}};
                }
                if (level == 8) {
                    return new String[][]{{"STORY"}, {"BATTLE_BOSS"}};
                }
                break;
            default:
                break;
        }
        return null;
    }

    /**
     * r1–r5 线状地图生成（替代旧的 generateGridZone）：分层 DAG（列 x=0..N-1；前向边 dx=1，dy 允许 0/±1/±2/±3 斜边；
     * 同列 (0,±1) 为 key 边，r2 另有跨列 key 长跳；末列出口带 zone_end；入口按层固定；不重建四邻接）。
     */
    public static JSONObject generateLinearZone(String seed, String theme, int level,
            java.util.Set<String> unlockedBuffs) {
        if (theme == null || "rogue_6".equals(theme)) {
            return null;
        }
        LinSpec sp = linearSpec(theme, level);
        if (sp == null) {
            return null;
        }
        String[][] fixedCols = linearFixedColumns(theme, level);
        int n = fixedCols != null ? fixedCols.length : Math.max(1, sp.cols);
        Random rnd = new Random((seed == null ? 12345L : seed.hashCode()) * 31L + level * 7919L + 17L);
        int[] cnt = new int[n];
        cnt[0] = Math.min(sp.entries.length, sp.rows);
        if (n == 1) {
            cnt[0] = sp.exitCount;
        } else {
            cnt[n - 1] = sp.exitCount;
        }
        int midTotal = 0;
        for (int x = 1; x < n - 1; x++) {
            cnt[x] = 1 + rnd.nextInt(3); // 1..3（必要时下面调整）
        }
        for (int x = 1; x < n - 1; x++) {
            midTotal += cnt[x];
        }
        int total = cnt[0] + cnt[n - 1] + midTotal;
        // 调整中间列节点数，使总数落在 [minNodes, maxNodes]
        int guard = 0;
        while (total < sp.minNodes && guard++ < 200) {
            int x = 1 + rnd.nextInt(Math.max(1, n - 2));
            if (x >= n - 1) {
                x = 1;
            }
            if (cnt[x] < sp.rows && cnt[x] < 4) {
                cnt[x]++;
                total++;
            } else {
                boolean grew = false;
                for (int k = 1; k < n - 1; k++) {
                    if (cnt[k] < sp.rows && cnt[k] < 4) {
                        cnt[k]++;
                        total++;
                        grew = true;
                        break;
                    }
                }
                if (!grew) {
                    break;
                }
            }
        }
        guard = 0;
        while (total > sp.maxNodes && guard++ < 200) {
            int x = 1 + rnd.nextInt(Math.max(1, n - 2));
            if (x >= n - 1) {
                x = 1;
            }
            if (cnt[x] > 1) {
                cnt[x]--;
                total--;
            } else {
                boolean shrank = false;
                for (int k = 1; k < n - 1; k++) {
                    if (cnt[k] > 1) {
                        cnt[k]--;
                        total--;
                        shrank = true;
                        break;
                    }
                }
                if (!shrank) {
                    break;
                }
            }
        }
        // 每列 y 集合（入口/出口从 0 连续；中间列为连续段）
        java.util.List<java.util.List<Integer>> ys = new java.util.ArrayList<>();
        for (int x = 0; x < n; x++) {
            java.util.List<Integer> list = new java.util.ArrayList<>();
            int c = Math.max(1, Math.min(cnt[x], sp.rows));
            int start = 0;
            if (x > 0 && x < n - 1) {
                start = rnd.nextInt(Math.max(1, sp.rows - c + 1));
            }
            for (int k = 0; k < c; k++) {
                list.add(Math.min(sp.rows - 1, start + k));
            }
            ys.add(list);
        }
        if (fixedCols != null) {
            // 固定排布层（结局层/隐藏层）：列数/每列节点数/节点 y 都由 PRTS 固定序列决定
            n = fixedCols.length;
            cnt = new int[n];
            ys = new java.util.ArrayList<>();
            for (int x = 0; x < n; x++) {
                cnt[x] = fixedCols[x].length;
                java.util.List<Integer> list = new java.util.ArrayList<>();
                for (int k = 0; k < cnt[x]; k++) {
                    list.add(k);
                }
                ys.add(list);
            }
        }
        String[] pool = linearPool(theme);
        java.util.Map<Integer, Integer> usedCap = new java.util.HashMap<>();
        java.util.Set<String> allowedGated = allowedGatedTypes(theme, unlockedBuffs);
        java.util.Map<String, String> gated = gatedNodeTable().get(theme == null ? "" : theme);
        int exitBit = typeBit(theme, sp.exitType);
        JSONObject nodes = new JSONObject(true);
        java.util.List<java.util.List<String>> keysByCol = new java.util.ArrayList<>();
        for (int x = 0; x < n; x++) {
            java.util.List<String> colKeys = new java.util.ArrayList<>();
            for (int yi = 0; yi < ys.get(x).size(); yi++) {
                int y = ys.get(x).get(yi);
                String index = String.valueOf(x * 100 + y);
                String typeName;
                if (fixedCols != null && x < fixedCols.length && yi < fixedCols[x].length) {
                    typeName = fixedCols[x][yi];
                } else if (n == 1) {
                    typeName = sp.exitType;
                } else if (x == 0) {
                    typeName = sp.entries[Math.min(yi, sp.entries.length - 1)];
                } else if (x == n - 1) {
                    typeName = sp.exitType;
                } else {
                    typeName = null;
                    for (int attempt = 0; attempt < 40; attempt++) {
                        String cand = pool[rnd.nextInt(pool.length)];
                        if (gated != null && gated.containsKey(cand) && !allowedGated.contains(cand)) {
                            continue;
                        }
                        int bit = typeBit(theme, cand);
                        // 出口位值若作为内部类型：与其出口同类型时限制 1 个（r2/r3 WISH 等除外）
                        int cap = linearCap(bit);
                        if (cand.equals(sp.exitType) && !"WISH".equals(cand)) {
                            cap = 0;
                        } else if (cand.equals(sp.exitType) && "WISH".equals(cand)) {
                            cap = 1;
                        }
                        if (bit == exitBit && !"WISH".equals(cand)) {
                            cap = Math.min(cap, 0);
                        }
                        if (usedCap.getOrDefault(bit, 0) >= cap) {
                            continue;
                        }
                        typeName = cand;
                        usedCap.put(bit, usedCap.getOrDefault(bit, 0) + 1);
                        break;
                    }
                    if (typeName == null) {
                        typeName = "BATTLE_NORMAL";
                    }
                }
                int bit = typeBit(theme, typeName);
                JSONObject nd = new JSONObject(true);
                nd.put("index", index);
                JSONObject pos = new JSONObject(true);
                pos.put("x", x);
                pos.put("y", y);
                nd.put("pos", pos);
                nd.put("next", new JSONArray());
                nd.put("type", bit);
                nodes.put(index, nd);
                colKeys.add(index);
            }
            keysByCol.add(colKeys);
        }
        // 中间列「至少出现」类型（替换一个非入口/非出口节点）
        if (sp.required != null && n > 2) {
            for (String req : sp.required) {
                int reqBit = typeBit(theme, req);
                boolean present = false;
                for (String k : nodes.keySet()) {
                    if (nodes.getJSONObject(k).getIntValue("type") == reqBit) {
                        present = true;
                        break;
                    }
                }
                if (!present) {
                    for (int x = 1; x < n - 1 && !present; x++) {
                        for (String k : keysByCol.get(x)) {
                            JSONObject nd = nodes.getJSONObject(k);
                            if (nd.getIntValue("type") != reqBit) {
                                nd.put("type", reqBit);
                                present = true;
                                break;
                            }
                        }
                    }
                }
            }
        }
        // 前向边（dx=1，允许斜边 dy=0,±1,±2,±3）+ r2 跨列 key 长跳
        for (int x = 0; x < n - 1; x++) {
            java.util.List<Integer> srcYs = ys.get(x);
            java.util.List<Integer> dstYs = ys.get(x + 1);
            java.util.Set<Integer> incoming = new java.util.HashSet<>();
            for (int srcY : srcYs) {
                String srcKey = String.valueOf(x * 100 + srcY);
                JSONObject src = nodes.getJSONObject(srcKey);
                JSONArray next = src.getJSONArray("next");
                java.util.LinkedHashSet<Integer> targets = new java.util.LinkedHashSet<>();
                // ① 同 y 优先，其次最近 y
                Integer best = null;
                int bestD = 99;
                for (int dy : dstYs) {
                    int d = Math.abs(dy - srcY);
                    if (d < bestD) {
                        bestD = d;
                        best = dy;
                    }
                }
                if (best != null) {
                    targets.add(best);
                }
                // ② 相邻/随机第二、第三条（官服常见 1~3 条；斜边合法）
                int extra = rnd.nextDouble() < 0.65 ? 1 : 0;
                if (rnd.nextDouble() < 0.30) {
                    extra++;
                }
                java.util.List<Integer> candidates = new java.util.ArrayList<>(dstYs);
                java.util.Collections.shuffle(candidates, rnd);
                for (int dy : candidates) {
                    if (targets.size() >= 1 + extra) {
                        break;
                    }
                    targets.add(dy);
                }
                // r2：额外生成跨列 key 长跳 (1,±2/±3)
                if ("rogue_2".equals(theme) && sp.rows >= 3 && rnd.nextDouble() < 0.35) {
                    for (int dy : dstYs) {
                        if (Math.abs(dy - srcY) >= 2) {
                            targets.add(dy);
                            break;
                        }
                    }
                }
                for (int t : targets) {
                    JSONObject e = new JSONObject(true);
                    e.put("x", x + 1);
                    e.put("y", t);
                    if ("rogue_2".equals(theme) && Math.abs(t - srcY) >= 2) {
                        e.put("key", true);
                    }
                    next.add(e);
                    incoming.add(t);
                }
            }
            // 保证下一列每个节点都有入边
            for (int dstY : dstYs) {
                if (incoming.contains(dstY)) {
                    continue;
                }
                int bestSrc = srcYs.get(0);
                int bestD = 99;
                for (int s : srcYs) {
                    int d = Math.abs(s - dstY);
                    if (d < bestD) {
                        bestD = d;
                        bestSrc = s;
                    }
                }
                JSONObject src = nodes.getJSONObject(String.valueOf(x * 100 + bestSrc));
                JSONObject e = new JSONObject(true);
                e.put("x", x + 1);
                e.put("y", dstY);
                if ("rogue_2".equals(theme) && Math.abs(dstY - bestSrc) >= 2) {
                    e.put("key", true);
                }
                src.getJSONArray("next").add(e);
                incoming.add(dstY);
            }
        }
        // 同列 key 边 (0,±1)：r2/r3/r4/r5 有，r1 无；仅非出口列
        if (!"rogue_1".equals(theme)) {
            double p = "rogue_2".equals(theme) ? 0.25 : 0.55;
            for (int x = 0; x < n - 1; x++) {
                java.util.List<Integer> colYs = new java.util.ArrayList<>(ys.get(x));
                java.util.Collections.sort(colYs);
                for (int i = 0; i + 1 < colYs.size(); i++) {
                    int y1 = colYs.get(i);
                    int y2 = colYs.get(i + 1);
                    if (y2 - y1 != 1 || rnd.nextDouble() > p) {
                        continue;
                    }
                    JSONObject n1 = nodes.getJSONObject(String.valueOf(x * 100 + y1));
                    JSONObject n2 = nodes.getJSONObject(String.valueOf(x * 100 + y2));
                    if (hasNextPos(n1, x, y2) || hasNextPos(n2, x, y1)) {
                        continue;
                    }
                    JSONObject e1 = new JSONObject(true);
                    e1.put("x", x);
                    e1.put("y", y2);
                    e1.put("key", true);
                    n1.getJSONArray("next").add(e1);
                    JSONObject e2 = new JSONObject(true);
                    e2.put("x", x);
                    e2.put("y", y1);
                    e2.put("key", true);
                    n2.getJSONArray("next").add(e2);
                }
            }
        }
        // 出口列：zone_end=true, next=[]（并在清空后保持其它节点 next 不变）
        for (String k : keysByCol.get(n - 1)) {
            JSONObject nd = nodes.getJSONObject(k);
            nd.put("next", new JSONArray());
            nd.put("zone_end", true);
        }
        JSONObject zone = new JSONObject(true);
        String zid;
        if ("rogue_2".equals(theme) && level == 7) {
            zid = "zone_7";
        } else if ("rogue_2".equals(theme) && level == 6) {
            zid = "zone_6";
        } else {
            zid = "zone_" + level;
        }
        zone.put("id", zid);
        zone.put("index", 1000 + level - 1);
        zone.put("type", 0);
        zone.put("nodes", nodes);
        zone.put("variation", new JSONArray());
        return zone;
    }

    private static boolean hasNextPos(JSONObject node, int x, int y) {
        JSONArray next = node == null ? null : node.getJSONArray("next");
        if (next == null) {
            return false;
        }
        for (int i = 0; i < next.size(); i++) {
            JSONObject e = next.getJSONObject(i);
            if (e.getIntValue("x") == x && e.getIntValue("y") == y) {
                return true;
            }
        }
        return false;
    }

    public static JSONObject generateZone(String seed, String theme, int level) {
        return generateZone(seed, theme, level, null);
    }

    /**
     * @param unlockedBuffs 玩家局外成长里已解锁的 buff id（user.rlv2.outer.&lt;theme&gt;.buff.unlocked 的键）；
     *                      null = 不做门控
     */
    public static JSONObject generateZone(String seed, String theme, int level,
            java.util.Set<String> unlockedBuffs) {
        // 官方该主题总层数上限：超过就夹回去（别真的无限往下盖图）
        int zoneCount = officialZoneCount(theme);
        if (zoneCount > 0 && level > zoneCount) {
            ArknightsApplication.LOGGER.info("[rlv2] {} 只有 {} 层，请求第 {} 层 → 夹到第 {} 层",
                    theme, zoneCount, level, zoneCount);
            level = zoneCount;
        }
        // ① 该层有官方抓包拓扑 → 直接用（最高保真）
        JSONObject official = officialZone(theme, level);
        if (official != null) {
            stripGatedNodes(official, theme, level, unlockedBuffs);
            normalizeLinearZone(official, theme, level);
            return official;
        }
        // ② r1–r5 没有干净模板的层 → 线状分层生成器（DAG + 斜边 + key 边 + 逐层出口；不再用网格生成器）
        if (!"rogue_6".equals(theme)) {
            JSONObject linear = generateLinearZone(seed, theme, level, unlockedBuffs);
            if (linear != null) {
                stripGatedNodes(linear, theme, level, unlockedBuffs);
                normalizeLinearZone(linear, theme, level);
                return linear;
            }
        }
        // ②b r6 / 其它网格主题：按主题配方生成网格
        JSONObject generated = generateGridZone(seed, theme, level, unlockedBuffs);
        if (generated != null) {
            stripGatedNodes(generated, theme, level, unlockedBuffs);
            normalizeLinearZone(generated, theme, level);
            return generated;
        }
        // ③ 兼容兜底：模板镜像（只有主题配方缺失时才会走到）
        java.util.List<JSONObject> bases = normalTemplates(theme);
        if (!bases.isEmpty()) {
            int offset = level - bases.size();
            int idx = bases.size() - 1 - (offset % 2 == 1 ? 1 : 0);
            idx = Math.max(0, Math.min(bases.size() - 1, idx));
            JSONObject mirrored = mirrorZone(bases.get(idx), level);
            stripGatedNodes(mirrored, theme, level, unlockedBuffs);
            normalizeLinearZone(mirrored, theme, level);
            return mirrored;
        }
        return null;
    }

    /**
     * 2026-12-20 r1–r5 线状地图规范化（官服抓包实证）：
     * - 最右列节点即层出口，必须带 zone_end=true（本地 r2/r3/r4/r5 模板把该字段丢了，导致
     *   isZoneEndAt/isZoneEnd 恒 false、打完后无法进下一层）；非最右列清掉 zone_end。
     * - 出口节点 next=[]。
     * - rogue_4（刷新/reroll）每节点带 refresh={usedCount:0,count:1,cost:1}；
     *   rogue_5（界园 CN 38.7.61）每节点带 refresh={usedCount:0,count:99,cost:1}。
     */
    public static JSONObject normalizeLinearZone(JSONObject zone, String theme, int level) {
        if (zone == null || "rogue_6".equals(theme)) {
            return zone;
        }
        String zid = zone.getString("id");
        if (zid != null && zid.startsWith("zone_sky")) {
            return zone; // 岁兽残识/今昔境：平面图，无 zone_end/refresh，不按线状图规范化
        }
        JSONObject nodes = zone.getJSONObject("nodes");
        if (nodes == null || nodes.isEmpty()) {
            return zone;
        }
        int maxX = Integer.MIN_VALUE;
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n == null ? null : n.getJSONObject("pos");
            if (pos != null) {
                maxX = Math.max(maxX, pos.getIntValue("x"));
            }
        }
        for (String k : nodes.keySet()) {
            JSONObject n = nodes.getJSONObject(k);
            JSONObject pos = n == null ? null : n.getJSONObject("pos");
            if (pos == null) {
                continue;
            }
            if (pos.getIntValue("x") == maxX) {
                n.put("zone_end", true);
                n.put("next", new JSONArray());
            } else {
                n.remove("zone_end");
            }
            int ntype = n.getIntValue("type");
            boolean isExit = n.getBooleanValue("zone_end");
            if ("rogue_4".equals(theme) && !n.containsKey("refresh")) {
                // 官服：r4 除 STORY/ALCHEMY/BOSS 出口外带 refresh（BATTLE_SHOP 出口也带）
                boolean skip = ntype == 32768 || ntype == 131072 || (isExit && ntype == 4);
                if (!skip) {
                    JSONObject r = new JSONObject(true);
                    r.put("usedCount", 0);
                    r.put("count", 1);
                    r.put("cost", 1);
                    n.put("refresh", r);
                }
            } else if ("rogue_5".equals(theme) && !n.containsKey("refresh")) {
                // 官服：r5 除指点迷津/误入奇境/出口外带 refresh（count=99）
                boolean skip = isExit || ntype == 524288 || ntype == 1048576;
                if (!skip) {
                    JSONObject r = new JSONObject(true);
                    r.put("usedCount", 0);
                    r.put("count", 99);
                    r.put("cost", 1);
                    n.put("refresh", r);
                }
            }
        }
        return zone;
    }

    /* ───────── rogue_1~5 主题网格配方（官服抓包布局 + nodeTypeData + 层数表，2026-11-15） ───────── */

    /** 每层规模 {cols, rows, minNodes, maxNodes}；超出配表的层取最后一档 */
    private static int[] p15Shape(String theme, int level) {
        switch (theme == null ? "" : theme) {
            case "rogue_1": // 傀影与猩红孤钻（6 层）
                return p15Pick(level, new int[][]{{4, 3, 6, 7}, {4, 3, 8, 9}, {5, 3, 10, 12},
                        {6, 3, 12, 13}, {6, 4, 14, 16}, {3, 3, 5, 6}});
            case "rogue_2": // 水月与深蓝之树（7 层）
                return p15Pick(level, new int[][]{{5, 3, 7, 9}, {5, 3, 9, 11}, {5, 4, 12, 15},
                        {6, 4, 13, 15}, {6, 4, 13, 15}, {5, 4, 11, 14}, {3, 3, 5, 6}});
            case "rogue_3": // 探索者的银凇止境·萨米（7 层）
                return p15Pick(level, new int[][]{{5, 3, 8, 12}, {5, 3, 9, 11}, {7, 4, 19, 21},
                        {7, 4, 22, 25}, {7, 5, 26, 29}, {8, 5, 30, 33}, {4, 3, 8, 12}});
            case "rogue_4": // 沙洲遗楼（8 层）
                return p15Pick(level, new int[][]{{5, 3, 8, 10}, {6, 4, 10, 15}, {8, 5, 27, 31},
                        {8, 5, 28, 32}, {9, 5, 30, 34}, {9, 5, 32, 36}, {7, 5, 20, 26}, {4, 4, 10, 14}});
            case "rogue_5": // 界园志异（8 层）
                return p15Pick(level, new int[][]{{5, 3, 9, 11}, {6, 4, 13, 15}, {6, 4, 15, 17},
                        {7, 4, 16, 19}, {6, 4, 13, 16}, {6, 4, 15, 18}, {4, 4, 10, 13}, {4, 3, 6, 8}});
            default:
                return null;
        }
    }

    private static int[] p15Pick(int level, int[][] table) {
        return table[Math.max(0, Math.min(table.length - 1, level - 1))];
    }

    /** 主题入口位值（0 = 无特殊入口格，官服 R1/R2 首格就是普通节点） */
    private static int p15Entrance(String theme) {
        switch (theme == null ? "" : theme) {
            case "rogue_3":
                return 32768;   // STORY（萨米 z2 抓包实证）
            case "rogue_5":
                return 524288;  // STASHED_RECRUIT（界园 z2 抓包实证）
            default:
                return 0;
        }
    }

    /**
     * 主题出口位值（各主题复用不同合法枚举值做出口伪节点）：
     * 傀影=猩红宝箱三选一(64) / 水月=深蓝之树抉择(512) / 萨米=故事(32768) /
     * 沙洲遗楼=首领(4) / 界园=特区(1048576)
     */
    private static int p15Exit(String theme) {
        switch (theme == null ? "" : theme) {
            case "rogue_1":
                return 64;
            case "rogue_2":
                return 512;
            case "rogue_3":
                return 32768;
            case "rogue_4":
                return 4;
            case "rogue_5":
                return 1048576;
            default:
                return 8388608;
        }
    }

    private static int p15ExitCount(String theme) {
        switch (theme == null ? "" : theme) {
            case "rogue_1":
            case "rogue_2":
            case "rogue_3":
                return 2;
            default:
                return 1;
        }
    }

    /** 主题类型池（全部来自该主题 nodeTypeData 合法白名单） */
    private static String[] p15Pool(String theme) {
        switch (theme == null ? "" : theme) {
            case "rogue_1":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "INCIDENT",
                        "SHOP", "REST", "ENTERTAINMENT"};
            case "rogue_2":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "REST", "ENTERTAINMENT",
                        "BATTLE_SHOP", "SACRIFICE", "EXPEDITION", "MISSION"};
            case "rogue_3":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "REST", "WISH",
                        "SACRIFICE", "EXPEDITION", "BATTLE_SHOP", "PORTAL",
                        "ENTERTAINMENT", "STORY"};
            case "rogue_4":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "BATTLE_ELITE", "INCIDENT", "INCIDENT", "REST",
                        "WISH", "SACRIFICE", "EXPEDITION", "BATTLE_SHOP", "PORTAL",
                        "ALCHEMY", "DUEL"};
            case "rogue_5":
                return new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                        "BATTLE_ELITE", "INCIDENT", "INCIDENT", "REST", "WISH",
                        "SACRIFICE", "EXPEDITION", "BATTLE_SHOP", "BATTLE_SHOP",
                        "DUEL", "PORTAL"};
            default:
                return new String[]{"BATTLE_NORMAL", "INCIDENT"};
        }
    }

    /** 稀有类单层上限（官服统计：多数特殊节点每层 0~1，商店类 0~2） */
    private static int p15Cap(int bit) {
        switch (bit) {
            case 16:            // REST
            case 128:           // ENTERTAINMENT
            case 512:           // WISH
            case 1024:          // SACRIFICE
            case 2048:          // EXPEDITION
            case 8192:          // PORTAL
            case 16384:         // MISSION
            case 65536:         // STORY_HIDDEN
            case 131072:        // ALCHEMY
            case 262144:        // DUEL
                return 1;
            case 8:             // SHOP
            case 4096:          // BATTLE_SHOP
                return 2;
            case 2:             // BATTLE_ELITE
                return 2;
            default:
                return Integer.MAX_VALUE;
        }
    }

    /**
     * rogue_1~5 无模板层的主题化网格生成。
     * 形态与官服一致：近满矩形随机去格保连通、四邻接双向边、出口带 zone_end；
     * rogue_4（沙洲遗楼）带 UNKNOWN 迷雾与 EMPTY 空洞（抓包 z3 实证）。
     */
    public static JSONObject generateGridZone(String seed, String theme, int level,
            java.util.Set<String> unlockedBuffs) {
        int[] sp = p15Shape(theme, level);
        if (sp == null) {
            return null;
        }
        java.util.Random rnd = new java.util.Random(
                (seed == null ? 12345L : seed.hashCode()) * 31L + level * 7919L);

        // rogue_1~5 = 线状路线 DAG（官服 rogue_1 抓包存在斜边：节点 (0,0)->(1,0)/(1,1)），
        // 不是自由网格：首列入口 1 格 → 中间列每列 1~rows 格 → 末列出口 1~2 格（zone_end）。
        // pos 只是客户端画路线图的坐标；斜边是合法的分支路线。
        int exits = p15ExitCount(theme);
        int rows = Math.max(3, sp[1]);
        int cols = sp[0];
        int midCols = cols - 2;
        int budget = sp[2] + rnd.nextInt(Math.max(1, sp[3] - sp[2] + 1)) - 1 - exits;
        budget = Math.max(midCols, Math.min(midCols * rows, budget));

        // 每列节点数：首列 1、末列 exits、中间列分预算（每列 1~rows）
        int[] colN = new int[cols];
        colN[0] = 1;
        colN[cols - 1] = exits;
        int left = midCols;
        for (int c = 1; c <= midCols; c++) {
            int avg = Math.max(1, budget / left);
            int n = Math.min(rows, Math.max(1, avg + rnd.nextInt(3) - 1));
            n = Math.min(n, budget - (left - 1));
            colN[c] = Math.max(1, n);
            budget -= colN[c];
            left--;
        }
        for (int c = 1; c <= midCols && budget > 0; c++) {
            int add = Math.min(budget, rows - colN[c]);
            colN[c] += add;
            budget -= add;
        }
        for (int c = 1; c <= midCols && budget < 0; c++) {
            int sub = Math.min(-budget, colN[c] - 1);
            colN[c] -= sub;
            budget += sub;
        }

        // 铺节点：每列 y 去重随机
        java.util.List<int[]> colNodes = new java.util.ArrayList<>(); // {x, y}
        JSONObject nodes = new JSONObject(true);
        int entranceBit = p15Entrance(theme);
        for (int x = 0; x < cols; x++) {
            java.util.List<Integer> ys = new java.util.ArrayList<>();
            for (int y = 0; y < rows; y++) {
                ys.add(y);
            }
            java.util.Collections.shuffle(ys, rnd);
            for (int i = 0; i < colN[x]; i++) {
                colNodes.add(new int[]{x, ys.get(i)});
            }
        }
        // 入口（rogue_3=STORY / rogue_5=STRC，其余首格普通作战——官服实证）
        nodes.put(gKey(0, colNodes.get(0)[1]),
                gNode(0, colNodes.get(0)[1], entranceBit != 0 ? entranceBit : 1, 0));
        // 出口（主题化位值 + zone_end）
        int exitBit = p15Exit(theme);
        for (int[] c : colNodes) {
            if (c[0] == cols - 1) {
                nodes.put(gKey(c[0], c[1]), gNode(c[0], c[1], exitBit, 0, true));
            }
        }
        // 中间列按主题池填充（稀有类上限 + 局外门控）
        java.util.Map<Integer, Integer> placed = new java.util.HashMap<>();
        java.util.Set<String> allowed = allowedGatedTypes(theme, unlockedBuffs);
        java.util.Map<String, String> gated = gatedNodeTable().get(theme == null ? "" : theme);
        String[] pool = p15Pool(theme);
        boolean refresh = "rogue_4".equals(theme);
        for (int[] c : colNodes) {
            if (c[0] == 0 || c[0] == cols - 1) {
                continue;
            }
            String name = sanitizeNodeType(theme, pool[rnd.nextInt(pool.length)]);
            if (gated != null && gated.containsKey(name) && !allowed.contains(name)) {
                name = "INCIDENT";
            }
            int bit = sanitizeNodeType(theme, typeBit(theme, name));
            if (placed.getOrDefault(bit, 0) >= p15Cap(bit)) {
                bit = typeBit(theme, "INCIDENT");
            }
            placed.merge(bit, 1, Integer::sum);
            JSONObject n = gNode(c[0], c[1], bit, 0);
            if (refresh) {
                JSONObject rf = new JSONObject(true);
                rf.put("usedCount", 0);
                rf.put("count", 1);
                rf.put("cost", 1);
                n.put("refresh", rf);
            }
            nodes.put(gKey(c[0], c[1]), n);
        }

        // 连边（线状 DAG）：本列每个节点连到下一列 y 最近格，30% 再连次近格（分支）；
        // 下一列每个节点保证 ≥1 条入边（斜边合法——官服 rogue_1 抓包实证）
        java.util.Map<Integer, java.util.List<int[]>> byCol = new java.util.HashMap<>();
        for (int[] c : colNodes) {
            byCol.computeIfAbsent(c[0], k -> new java.util.ArrayList<>()).add(c);
        }
        for (int x = 0; x < cols - 1; x++) {
            java.util.List<int[]> cur = byCol.get(x);
            java.util.List<int[]> nxt = byCol.getOrDefault(x + 1, new java.util.ArrayList<>());
            java.util.Set<String> linked = new java.util.HashSet<>();
            for (int[] a : cur) {
                java.util.List<int[]> order = new java.util.ArrayList<>(nxt);
                order.sort(java.util.Comparator.comparingInt(b -> Math.abs(b[1] - a[1])));
                gLink(nodes, a, order.get(0));
                linked.add(gKey(order.get(0)[0], order.get(0)[1]));
                if (order.size() > 1 && rnd.nextInt(100) < 30) {
                    gLink(nodes, a, order.get(1));
                }
            }
            for (int[] b : nxt) {
                if (!linked.contains(gKey(b[0], b[1]))) {
                    java.util.List<int[]> order = new java.util.ArrayList<>(cur);
                    order.sort(java.util.Comparator.comparingInt(a -> Math.abs(a[1] - b[1])));
                    gLink(nodes, order.get(0), b);
                }
            }
        }

        // once 节点（官服 gameConst.onceNodeTypeList，如水月=PORTAL/MISSION 各 1）
        JSONObject details = themeDetails(theme);
        JSONObject gameConst = details == null ? null : details.getJSONObject("gameConst");
        JSONArray onceList = gameConst == null ? null : gameConst.getJSONArray("onceNodeTypeList");
        if (onceList != null && !onceList.isEmpty()) {
            for (int oi = 0; oi < onceList.size(); oi++) {
                int onceBit = typeBit(theme, onceList.getString(oi));
                if (onceBit == 0 || placed.getOrDefault(onceBit, 0) > 0) {
                    continue;
                }
                for (String k : nodes.keySet()) {
                    JSONObject n = nodes.getJSONObject(k);
                    if (n.getIntValue("type") == typeBit(theme, "INCIDENT")
                            && !n.getBooleanValue("zone_end")) {
                        n.put("type", onceBit);
                        placed.merge(onceBit, 1, Integer::sum);
                        break;
                    }
                }
            }
        }

        JSONObject zone = new JSONObject(true);
        zone.put("id", "zone_" + level);
        zone.put("index", 1000 + (level - 1));
        zone.put("nodes", nodes);
        zone.put("variation", new JSONArray());
        zone.put("type", 0);
        return zone;
    }

    private static String gKey(int x, int y) {
        return String.valueOf(x * 100 + y);
    }

    private static JSONObject gNode(int x, int y, int type, int visibility) {
        return gNode(x, y, type, visibility, false);
    }

    private static JSONObject gNode(int x, int y, int type, int visibility, boolean zoneEnd) {
        JSONObject n = new JSONObject(true);
        n.put("index", gKey(x, y));
        JSONObject pos = new JSONObject(true);
        pos.put("x", x);
        pos.put("y", y);
        n.put("pos", pos);
        n.put("next", new JSONArray());
        n.put("type", type);
        n.put("visibility", visibility);
        if (zoneEnd) {
            n.put("zone_end", true);
        }
        return n;
    }

    private static int gNeighbor(boolean[][] cell, int x, int y) {
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int c = 0;
        for (int[] d : dirs) {
            int nx = x + d[0];
            int ny = y + d[1];
            if (nx >= 0 && nx < cell[0].length && ny >= 0 && ny < cell.length && cell[ny][nx]) {
                c++;
            }
        }
        return c;
    }

    private static boolean gConnected(boolean[][] cell, int sx, int sy) {
        int rows = cell.length;
        int cols = cell[0].length;
        int total = 0;
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (cell[y][x]) {
                    total++;
                }
            }
        }
        if (!cell[sy][sx]) {
            return total == 0;
        }
        boolean[][] seen = new boolean[rows][cols];
        java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
        q.add(new int[]{sx, sy});
        seen[sy][sx] = true;
        int got = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!q.isEmpty()) {
            int[] c = q.poll();
            got++;
            for (int[] d : dirs) {
                int nx = c[0] + d[0];
                int ny = c[1] + d[1];
                if (nx >= 0 && nx < cols && ny >= 0 && ny < rows
                        && cell[ny][nx] && !seen[ny][nx]) {
                    seen[ny][nx] = true;
                    q.add(new int[]{nx, ny});
                }
            }
        }
        return got == total;
    }

    /** 线状 DAG 连边：a 的 next 追加 b 的坐标（rogue_1~5 用，允许斜向分支） */
    private static void gLink(JSONObject nodes, int[] a, int[] b) {
        JSONObject na = nodes.getJSONObject(gKey(a[0], a[1]));
        if (na == null) {
            return;
        }
        JSONArray next = na.getJSONArray("next");
        for (int i = 0; i < next.size(); i++) {
            JSONObject t = next.getJSONObject(i);
            if (t.getIntValue("x") == b[0] && t.getIntValue("y") == b[1]) {
                return;
            }
        }
        JSONObject t = new JSONObject(true);
        t.put("x", b[0]);
        t.put("y", b[1]);
        next.add(t);
    }

    /**
     * rogue_6（沉沦者的黑流树海）专用网格地图生成器（嵌在 MapGen 里的独立生成逻辑）。
     *
     * 依据（三源闭环，2026-11-11）：
     *  ① 官服抓包 zone_1000~1006 构成统计（37/30/23/8/5/2/2 份快照，
     *     扫描脚本 work/tools/_scratch/scan_r6_layouts.py）；
     *  ② PRTS「沉沦者的黑流树海」节点出场层限制（密道成对/羽瞰点每层1个/恶敌层无其它安全出口）；
     *  ③ GA metadata Torappu.RoguelikeEventType 位值（全部常量实证）。
     *
     * 官服地图形态：近满矩形随机去格（~30-40% 林间空地+缺格），四邻接双向边，
     * 入口 = x=0 的 EMPTY 格（vis 0），出口带 zone_end=true；
     * 未定型格 type=256（vis 1，靠近后由服务端 resolveFrontierNodes 定型）。
     */
    public static class R6MapGen {

        // —— 位值（GA metadata 实证）——
        public static final int BATTLE_NORMAL = 1;
        public static final int BATTLE_ELITE = 2;
        public static final int BATTLE_BOSS = 4;
        public static final int SHOP = 8;
        public static final int REST = 16;
        public static final int INCIDENT = 32;
        public static final int UNKNOWN = 256;             // 未定型占位
        public static final int WISH = 512;
        public static final int SACRIFICE = 1024;
        public static final int EXPEDITION = 2048;
        public static final int BATTLE_SHOP = 4096;
        public static final int PORTAL = 8192;
        public static final int STORY = 32768;
        public static final int STORY_HIDDEN = 65536;      // 命运所指
        public static final int ALCHEMY = 131072;
        public static final int DUEL = 262144;
        public static final int SCRAP_SHOP = 2097152;
        public static final int DOOR = 4194304;            // 曲折密道（成对传送）
        public static final int FINAL = 8388608;           // 险路尽头
        public static final int EVACUATE = 16777216;       // 险路小径
        public static final int EMPLOY = 33554432;
        public static final int LIGHT = 67108864;          // 羽瞰点
        public static final int BATTLE_SAVAGE = 134217728; // 险路恶敌
        public static final int EMPTY = 268435456;         // 林间空地/空洞

        /** 局外成长门控（roguelike_topic_table customizeData：未解锁不出现） */
        private static final String GATE_PORTAL = "rogue_6_outbuff_7";     // 育儿袋 → 误入奇境
        private static final String GATE_EXPEDITION = "rogue_6_outbuff_9"; // 眼睛 → 先行一步

        private R6MapGen() {
        }

        /** 每层配方（抓包统计，★=几乎必出）：cols×rows / 节点数 / UNK 数 / 空洞数 */
        private static final class Spec {
            final int cols;
            final int rows;
            final int minNodes;
            final int maxNodes;
            final int minUnk;
            final int maxUnk;
            final int minHoles;
            final int maxHoles;
            /** 固定特殊节点（每层必放的类型，DOOR 出现 2 次即成对） */
            final int[] fixed;
            /** 出口类型（FINAL / BATTLE_BOSS / BATTLE_SAVAGE=恶敌层无其它安全出口） */
            final int exitType;
            /** 出口数量 */
            final int exits;
            /** 险路小径 EVACUATE 个数 */
            final int evacuates;
            /** 其余格子的加权池 */
            final String[] pool;

            Spec(int cols, int rows, int minNodes, int maxNodes, int minUnk, int maxUnk,
                    int minHoles, int maxHoles, int[] fixed, int exitType, int exits,
                    int evacuates, String[] pool) {
                this.cols = cols;
                this.rows = rows;
                this.minNodes = minNodes;
                this.maxNodes = maxNodes;
                this.minUnk = minUnk;
                this.maxUnk = maxUnk;
                this.minHoles = minHoles;
                this.maxHoles = maxHoles;
                this.fixed = fixed;
                this.exitType = exitType;
                this.exits = exits;
                this.evacuates = evacuates;
                this.pool = pool;
            }
        }

        /*
         * 每层规格（官方快照实测）：
         *  L1 1000: 5×3   11~13 格  FIN×2(出口)   无 LIGHT/DOOR              空洞 3~4
         *  L2 1001: 6×5   16~20 格  FIN×2(出口)   LIGHT 1                    空洞 5~6
         *  L3 1002: 8×6   27~31 格  BB×1(出口)    DOOR 2 + LIGHT 1 + BSHOP 1 空洞 8~11
         *  L4 1003: 8×5   28~32 格  FIN×3(出口)   DOOR 2 + LIGHT 1 + REST 1  空洞 9~11
         *  L5 1004: 8×5   36~40 格  SAVG×1(出口)  DOOR 2 + LIGHT 1 + EVAC 1  空洞 12~16
         *  L6 1005: 10×5  38~40 格  SAVG×1(出口)  DOOR 2 + LIGHT 1 + PORT 1 + EMP 1 + BB 1 空洞 14~16
         *  L7 1006: 4×4    9~11 格  FIN×1(出口)   小型结局层                 空洞 4~5
         * 出场层限制（PRTS）：REST≠I；DUEL/PORT/DOOR≠I、II、VI；SACR/EMP≠I、VI；EXPD≠I、V、VI
         * （L6 抓包实测含 PORT/DUEL，以抓包为准保留低权重项）
         */
        private static Spec spec(int level) {
            switch (level) {
                case 2:
                    return new Spec(6, 5, 16, 20, 2, 6, 4, 5,
                            new int[]{LIGHT}, FINAL, 2, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                                "INCIDENT", "INCIDENT", "BATTLE_SHOP", "SCRAP_SHOP",
                                "WISH", "SACRIFICE", "REST", "BATTLE_BOSS", "BATTLE_SAVAGE"});
                case 3:
                    return new Spec(8, 6, 27, 31, 5, 9, 7, 10,
                            new int[]{DOOR, LIGHT, BATTLE_SHOP}, BATTLE_BOSS, 1, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_ELITE",
                                "INCIDENT", "INCIDENT", "WISH", "SACRIFICE", "EXPEDITION",
                                "PORTAL", "DUEL", "SCRAP_SHOP", "EMPLOY", "REST", "BATTLE_SAVAGE"});
                case 4:
                    return new Spec(8, 5, 28, 32, 5, 10, 8, 10,
                            new int[]{DOOR, LIGHT, REST}, FINAL, 3, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "INCIDENT", "INCIDENT",
                                "WISH", "SACRIFICE", "EXPEDITION", "PORTAL",
                                "SCRAP_SHOP", "EMPLOY", "DUEL", "BATTLE_SAVAGE"});
                case 5:
                    // 官服 2150 实证：L5 出口是 BATTLE_BOSS(ro6_b_4)，无固定 EVACUATE；BATTLE_SAVAGE 改随机池
                    return new Spec(8, 5, 36, 40, 8, 16, 11, 15,
                            new int[]{DOOR, LIGHT}, BATTLE_BOSS, 1, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_ELITE",
                                "BATTLE_BOSS", "INCIDENT", "INCIDENT", "WISH", "WISH",
                                "SACRIFICE", "PORTAL", "DUEL", "EMPLOY", "SCRAP_SHOP",
                                "BATTLE_SHOP", "BATTLE_SAVAGE"});
                case 6:
                    return new Spec(10, 5, 38, 40, 8, 13, 13, 15,
                            new int[]{DOOR, LIGHT, PORTAL, EMPLOY, BATTLE_BOSS},
                            BATTLE_SAVAGE, 1, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_ELITE", "INCIDENT",
                                "DUEL", "WISH"});
                case 7:
                    return new Spec(4, 4, 9, 11, 2, 3, 3, 4,
                            new int[0], FINAL, 1, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                                "INCIDENT"});
                case 1:
                default:
                    return new Spec(5, 3, 11, 13, 1, 3, 2, 3,
                            new int[0], FINAL, 2, 0,
                            new String[]{"BATTLE_NORMAL", "BATTLE_NORMAL", "BATTLE_NORMAL",
                                "BATTLE_ELITE", "INCIDENT", "INCIDENT",
                                "BATTLE_SHOP", "WISH"});
            }
        }

        /**
         * 生成 rogue_6 第 level 层。
         *
         * @param seed          局种子（只影响随机序列，保证同一局可复现）
         * @param level         层号 1..7
         * @param unlockedBuffs 玩家局外成长已解锁 buff id；null = 全部按已解锁处理
         */
        public static JSONObject generateZone(String seed, int level,
                java.util.Set<String> unlockedBuffs) {
            return generateZone(seed, level, unlockedBuffs, java.util.Collections.emptySet());
        }

        /**
         * 带结局持有物感知的生成（PRTS 层级判定）：
         *   第Ⅴ层持【沙盘α+β】→ 追加 1 个「命运所指」（结局2 的「修正结果」选项）；
         *   第Ⅵ层恒追加 1 个「命运所指」（结局3/4 的「险路恶敌」选项）。
         *
         * @param finalRelics 本局已获 final 系收藏品 id（rlv2.rogue6FinalRelics）
         */
        public static JSONObject generateZone(String seed, int level,
                java.util.Set<String> unlockedBuffs, java.util.Set<String> finalRelics) {
            return generateZone(seed, level, unlockedBuffs, finalRelics, java.util.Collections.emptySet());
        }

        /**
         * 带局内特征（feature）感知的生成：结局2 前置 `rogue_6_end_2_preEvent_done` 未完成且持 final_1 时，
         * 第 2/3/4 层各给 1 个 INCIDENT 附 `rogue_6_bubble_02`（参考数据 zone_into_node_attach_buff，limit=1）。
         */
        public static JSONObject generateZone(String seed, int level,
                java.util.Set<String> unlockedBuffs, java.util.Set<String> finalRelics,
                java.util.Set<String> features) {
            int lv = Math.max(1, Math.min(7, level));
            Spec sp = spec(lv);
            boolean sandbox = finalRelics != null
                    && finalRelics.contains("rogue_6_relic_final_1")
                    && finalRelics.contains("rogue_6_relic_final_2");
            if (lv == 5 && sandbox) {
                // PRTS：持沙盘α+β 抵达第Ⅴ层时刷新 3 个命运所指（2 个「好奇心与死」+ 1 个「窥视箱中」）
                int[] old = sp.fixed;
                int[] grown = new int[old.length + 3];
                System.arraycopy(old, 0, grown, 0, old.length);
                grown[old.length] = STORY_HIDDEN;
                grown[old.length + 1] = STORY_HIDDEN;
                grown[old.length + 2] = STORY_HIDDEN;
                sp = new Spec(sp.cols, sp.rows, sp.minNodes, sp.maxNodes, sp.minUnk, sp.maxUnk,
                        sp.minHoles, sp.maxHoles, grown, sp.exitType, sp.exits, sp.evacuates,
                        sp.pool);
            } else if (lv == 6) {
                int[] old = sp.fixed;
                int[] grown = new int[old.length + 1];
                System.arraycopy(old, 0, grown, 0, old.length);
                grown[old.length] = STORY_HIDDEN;   // 第Ⅵ层「命运所指」（结局3/4）
                sp = new Spec(sp.cols, sp.rows, sp.minNodes, sp.maxNodes, sp.minUnk, sp.maxUnk,
                        sp.minHoles, sp.maxHoles, grown, sp.exitType, sp.exits, sp.evacuates,
                        sp.pool);
            }
            java.util.Random rnd = new java.util.Random(
                    (seed == null ? 0L : seed.hashCode()) * 97L + lv * 7919L);

            // ── 1. 官方形态：近满矩形随机去格（保持连通） ──
            boolean[][] cell = new boolean[sp.rows][sp.cols];
            for (int y = 0; y < sp.rows; y++) {
                for (int x = 0; x < sp.cols; x++) {
                    cell[y][x] = true;
                }
            }
            int entryY = sp.rows / 2;
            int target = sp.minNodes + rnd.nextInt(sp.maxNodes - sp.minNodes + 1);
            target = Math.min(target, sp.cols * sp.rows - sp.exits - sp.evacuates - 1);
            int toRemove = sp.cols * sp.rows - target;
            java.util.List<int[]> cand = new java.util.ArrayList<>();
            for (int y = 0; y < sp.rows; y++) {
                for (int x = 0; x < sp.cols; x++) {
                    if (x == 0 && y == entryY) {
                        continue;   // 入口永不删
                    }
                    cand.add(new int[]{x, y});
                }
            }
            // 倾向先删角落/边缘（邻居少的格子），官方 blob 边缘参差
            cand.sort(java.util.Comparator
                    .comparingInt((int[] c) -> neighborCount(cell, c[0], c[1])));
            java.util.Collections.shuffle(cand, rnd);
            for (int[] c : cand) {
                if (toRemove <= 0) {
                    break;
                }
                cell[c[1]][c[0]] = false;
                if (!connected(cell, 0, entryY)) {
                    cell[c[1]][c[0]] = true;   // 会断图 → 恢复
                } else {
                    toRemove--;
                }
            }

            java.util.List<int[]> cells = new java.util.ArrayList<>();
            for (int y = 0; y < sp.rows; y++) {
                for (int x = 0; x < sp.cols; x++) {
                    if (cell[y][x]) {
                        cells.add(new int[]{x, y});
                    }
                }
            }

            // ── 2. 选出口：最右列（不够再向左找）；EVACUATE 放最左列 ──
            java.util.Set<String> used = new java.util.LinkedHashSet<>();
            used.add(key(0, entryY));

            java.util.List<int[]> exits = new java.util.ArrayList<>();
            for (int x = sp.cols - 1; x >= 0 && exits.size() < sp.exits; x--) {
                java.util.List<Integer> colYs = new java.util.ArrayList<>();
                for (int y = 0; y < sp.rows; y++) {
                    if (cell[y][x] && !used.contains(key(x, y))) {
                        colYs.add(y);
                    }
                }
                java.util.Collections.shuffle(colYs, rnd);
                while (!colYs.isEmpty() && exits.size() < sp.exits) {
                    int y = colYs.remove(0);
                    exits.add(new int[]{x, y});
                    used.add(key(x, y));
                }
            }

            java.util.List<int[]> evacCells = new java.util.ArrayList<>();
            for (int i = 0; i < sp.evacuates; i++) {
                java.util.List<Integer> colYs = new java.util.ArrayList<>();
                for (int y = 0; y < sp.rows; y++) {
                    if (y != entryY && cell[y][0] && !used.contains(key(0, y))) {
                        colYs.add(y);
                    }
                }
                java.util.Collections.shuffle(colYs, rnd);
                if (!colYs.isEmpty()) {
                    int y = colYs.get(0);
                    evacCells.add(new int[]{0, y});
                    used.add(key(0, y));
                }
            }

            // ── 3. 剩余自由格 ──
            java.util.List<int[]> free = new java.util.ArrayList<>();
            for (int[] c : cells) {
                if (!used.contains(key(c[0], c[1]))) {
                    free.add(c);
                }
            }
            java.util.Collections.shuffle(free, rnd);

            // 空洞 / UNK 配额（不够就夹到剩余格数）
            int holes = sp.minHoles + rnd.nextInt(sp.maxHoles - sp.minHoles + 1);
            int unk = sp.minUnk + rnd.nextInt(sp.maxUnk - sp.minUnk + 1);
            int budget = free.size();
            unk = Math.min(unk, Math.max(0, budget / 3));
            holes = Math.max(0, Math.min(holes, budget - unk));

            // ── 4. 组装节点 ──
            JSONObject nodes = new JSONObject(true);
            nodes.put(key(0, entryY), node(0, entryY, EMPTY, 0));
            for (int[] c : exits) {
                nodes.put(key(c[0], c[1]), node(c[0], c[1], sp.exitType, 0, true));
            }
            for (int[] c : evacCells) {
                nodes.put(key(c[0], c[1]), node(c[0], c[1], EVACUATE, 0, true));
            }

            // 固定特殊节点（DOOR 成对：第一个随机 + 第二个取相距最远的自由格）
            java.util.ArrayDeque<Integer> fx = new java.util.ArrayDeque<>();
            for (int t : sp.fixed) {
                if (t == PORTAL && !gateOpen(unlockedBuffs, GATE_PORTAL)) {
                    continue;
                }
                fx.add(t);
            }
            while (!fx.isEmpty() && !free.isEmpty()) {
                int t = fx.poll();
                int[] spot = free.remove(0);
                nodes.put(key(spot[0], spot[1]), node(spot[0], spot[1], t, 0));
                if (t == DOOR && !free.isEmpty()) {
                    int[] far = free.get(0);
                    int bestD = -1;
                    for (int[] c : free) {
                        int d = Math.abs(c[0] - spot[0]) + Math.abs(c[1] - spot[1]);
                        if (d > bestD) {
                            bestD = d;
                            far = c;
                        }
                    }
                    free.remove(far);
                    nodes.put(key(far[0], far[1]), node(far[0], far[1], DOOR, 0));
                }
            }

            // L5 持沙盘：3 个命运所指中 1 个为「窥视箱中」（_end2Box），其余 2 个为「好奇心与死」（_end1Fate）
            if (lv == 5 && sandbox) {
                boolean boxed = false;
                for (String k : nodes.keySet()) {
                    JSONObject n0 = nodes.getJSONObject(k);
                    if (n0 != null && n0.getIntValue("type") == STORY_HIDDEN) {
                        if (!boxed) {
                            n0.put("_end2Box", true);
                            boxed = true;
                        } else {
                            n0.put("_end1Fate", true);
                        }
                    }
                }
            }

            // 空洞（vis 0）与未定型（vis 1，靠近后由 resolveFrontierNodes 定型）
            for (int i = 0; i < holes && !free.isEmpty(); i++) {
                int[] c = free.remove(0);
                nodes.put(key(c[0], c[1]), node(c[0], c[1], EMPTY, 0));
            }
            for (int i = 0; i < unk && !free.isEmpty(); i++) {
                int[] c = free.remove(0);
                nodes.put(key(c[0], c[1]), node(c[0], c[1], UNKNOWN, 1));
            }
            // 稀有类容量（官服每层 0~1，商店类 0~2），先统计已放的固定节点
            java.util.Map<Integer, Integer> placed = new java.util.HashMap<>();
            for (String k : nodes.keySet()) {
                placed.merge(nodes.getJSONObject(k).getIntValue("type"), 1, Integer::sum);
            }
            // 剩余按池加权填充
            for (int[] c : free) {
                String rawName = sp.pool[rnd.nextInt(sp.pool.length)];
                // BATTLE_SAVAGE 不在 nodeTypeData 白名单里（由 mod 注入），不能走 sanitize 降级成 INCIDENT
                String name = "BATTLE_SAVAGE".equals(rawName) ? rawName : sanitizeNodeType("rogue_6", rawName);
                if ("PORTAL".equals(name) && !gateOpen(unlockedBuffs, GATE_PORTAL)) {
                    name = "INCIDENT";
                }
                if ("EXPEDITION".equals(name) && !gateOpen(unlockedBuffs, GATE_EXPEDITION)) {
                    name = "INCIDENT";
                }
                int bit = bitOf(name);
                int cap = capOf(bit);
                for (int t = 0; t < 4 && placed.getOrDefault(bit, 0) >= cap; t++) {
                    name = "INCIDENT";
                    bit = INCIDENT;
                }
                placed.merge(bit, 1, Integer::sum);
                nodes.put(key(c[0], c[1]), node(c[0], c[1], bit, 0));
            }

            // ── 4a. 居民据点 BATTLE_SAVAGE：周边 1~3 个“流窜居民”标记（attach: rogue_6_bubble_0X）──
            // 被占据节点变为战斗（ro6_t_8 强买强卖 / ro6_t_9 进退趋同），据点胜利后全清并恢复原节点。
            {
                java.util.List<int[]> savages = new java.util.ArrayList<>();
                for (String k : nodes.keySet()) {
                    JSONObject n0 = nodes.getJSONObject(k);
                    if (n0 != null && n0.getIntValue("type") == BATTLE_SAVAGE) {
                        JSONObject p0 = n0.getJSONObject("pos");
                        if (p0 != null) {
                            savages.add(new int[]{p0.getIntValue("x"), p0.getIntValue("y")});
                        }
                    }
                }
                java.util.Set<String> occupied = new java.util.HashSet<>();
                for (int[] sv : savages) {
                    java.util.List<JSONObject> bubbleCand = new java.util.ArrayList<>();
                    for (String k : nodes.keySet()) {
                        if (occupied.contains(k)) {
                            continue;
                        }
                        JSONObject n0 = nodes.getJSONObject(k);
                        JSONObject p0 = n0 == null ? null : n0.getJSONObject("pos");
                        if (p0 == null) {
                            continue;
                        }
                        int man = Math.abs(p0.getIntValue("x") - sv[0]) + Math.abs(p0.getIntValue("y") - sv[1]);
                        if (man != 1) {
                            continue;
                        }
                        int t0 = n0.getIntValue("type");
                        // 只占据普通可交互节点，不碰出口/特殊/空洞/未定型/据点自身
                        if (t0 == BATTLE_NORMAL || t0 == BATTLE_ELITE || t0 == INCIDENT || t0 == REST
                                || t0 == EXPEDITION || t0 == WISH || t0 == SACRIFICE || t0 == BATTLE_SHOP) {
                            bubbleCand.add(n0);
                        }
                    }
                    if (bubbleCand.isEmpty()) {
                        // 邻格全是特殊/空洞时，退而占据同区域其它普通节点（仍保证 1~3 个流窜居民）
                        for (String k : nodes.keySet()) {
                            if (occupied.contains(k)) {
                                continue;
                            }
                            JSONObject n0 = nodes.getJSONObject(k);
                            if (n0 == null || n0.getIntValue("type") == BATTLE_SAVAGE) {
                                continue;
                            }
                            int t0 = n0.getIntValue("type");
                            if (t0 == BATTLE_NORMAL || t0 == BATTLE_ELITE || t0 == INCIDENT || t0 == REST
                                    || t0 == EXPEDITION || t0 == WISH || t0 == SACRIFICE || t0 == BATTLE_SHOP) {
                                bubbleCand.add(n0);
                            }
                        }
                    }
                    java.util.Collections.shuffle(bubbleCand, rnd);
                    int nMark = Math.min(bubbleCand.size(), 1 + rnd.nextInt(3)); // 1~3 个
                    for (int i = 0; i < nMark; i++) {
                        JSONObject n0 = bubbleCand.get(i);
                        JSONArray at = new JSONArray();
                        at.add("rogue_6_bubble_0" + (1 + rnd.nextInt(7)));
                        n0.put("attach", at);
                        n0.put("_origType", n0.getIntValue("type"));
                        if (n0.containsKey("stage") && n0.getString("stage") != null) {
                            n0.put("_origStage", n0.getString("stage"));
                        }
                        n0.put("type", BATTLE_NORMAL);
                        n0.put("stage", rnd.nextBoolean() ? "ro6_t_8" : "ro6_t_9");
                        occupied.add(key(n0.getJSONObject("pos").getIntValue("x"), n0.getJSONObject("pos").getIntValue("y")));
                    }
                }
            }

            // ── 4a-2. 结局2 前置：持 final_1 且未完成 rogue_6_end_2_preEvent_done 时，
            //          第 2/3/4 层各 1 个 INCIDENT 附 rogue_6_bubble_02（zone_into_node_attach_buff，limit=1）
            if (finalRelics != null && finalRelics.contains("rogue_6_relic_final_1")
                    && (features == null || !features.contains("rogue_6_end_2_preEvent_done"))
                    && lv >= 2 && lv <= 4) {
                for (String k : nodes.keySet()) {
                    JSONObject n0 = nodes.getJSONObject(k);
                    if (n0 == null || n0.getIntValue("type") != INCIDENT) {
                        continue;
                    }
                    if (n0.getJSONArray("attach") != null && !n0.getJSONArray("attach").isEmpty()) {
                        continue;
                    }
                    JSONArray at = new JSONArray();
                    at.add("rogue_6_bubble_02");
                    n0.put("attach", at);
                    n0.put("_ending2Attach", true);
                    n0.put("_origType", INCIDENT);
                    if (n0.containsKey("stage") && n0.getString("stage") != null) {
                        n0.put("_origStage", n0.getString("stage"));
                    }
                    n0.put("type", BATTLE_NORMAL);
                    n0.put("stage", "ro6_t_8");
                    break; // limit=1
                }
            }

            // ── 4b. 羽瞰点 LIGHT 生成时揭示：自身 + 曼哈顿≤1 邻格；邻格若还是 256 占位则定型为事件 ──
            {
                java.util.List<int[]> lights = new java.util.ArrayList<>();
                for (String k : nodes.keySet()) {
                    JSONObject n0 = nodes.getJSONObject(k);
                    if (n0 != null && n0.getIntValue("type") == LIGHT) {
                        JSONObject p0 = n0.getJSONObject("pos");
                        if (p0 != null) {
                            lights.add(new int[]{p0.getIntValue("x"), p0.getIntValue("y")});
                        }
                        n0.put("visibility", 0);
                    }
                }
                for (int[] lp : lights) {
                    for (String k : nodes.keySet()) {
                        JSONObject n0 = nodes.getJSONObject(k);
                        JSONObject p0 = n0 == null ? null : n0.getJSONObject("pos");
                        if (p0 == null) {
                            continue;
                        }
                        int man = Math.abs(p0.getIntValue("x") - lp[0]) + Math.abs(p0.getIntValue("y") - lp[1]);
                        if (man <= 1) {
                            if (n0.getIntValue("type") == 256) {
                                n0.put("type", INCIDENT);
                            }
                            n0.put("visibility", 0);
                        }
                    }
                }
            }

            // ── 4c. 熄日余径（island 子区）：持【谒日之祈】final_7 且未获【祭日之契】final_8 时，
            //        第 III 层起在主区域右侧隔 2 格生成不连通子区（≥6 节点）；无法徒步进入，必须用加工品/载具（FULL_MAP）。
            if (finalRelics != null && finalRelics.contains("rogue_6_relic_final_7")
                    && !finalRelics.contains("rogue_6_relic_final_8") && lv >= 3) {
                int x0 = sp.cols + 1; // 与主区域最近列 x=cols-1 相距 2 格
                int nextLv = Math.min(6, lv + 1); // 余径作战隶属“所在层的下一层”
                int[][] isl = {
                        {x0, 0, BATTLE_NORMAL, 0}, {x0, 1, INCIDENT, 0},
                        {x0 + 1, 0, BATTLE_ELITE, 0}, {x0 + 1, 1, REST, 0},
                        {x0 + 2, 0, BATTLE_NORMAL, 0}, {x0 + 2, 1, INCIDENT, 1}};
                String[] islStages = {
                        "ro6_n_" + nextLv + "_1", null,
                        "ro6_e_" + nextLv + "_1", null,
                        "ro6_n_" + nextLv + "_2", "ro6_s_1"};
                for (int ii = 0; ii < isl.length; ii++) {
                    int[] c = isl[ii];
                    JSONObject n = node(c[0], c[1], c[2], 0);
                    n.put("island", true);
                    if (islStages[ii] != null) {
                        n.put("stage", islStages[ii]);
                    }
                    if (c[3] == 1) {
                        // 熄日余径·命运所指：大红按钮事件（scene_ro6_end4_enter）
                        n.put("_bigButton", true);
                        n.put("_origType", INCIDENT);
                    }
                    nodes.put(key(c[0], c[1]), n);
                }
            }

            // ── 5. 四邻接双向连边（官服 next 就是全部相邻格） ──
            linkOrthogonal(nodes);

            JSONObject zone = new JSONObject(true);
            zone.put("id", "zone_" + lv);
            zone.put("index", 1000 + lv - 1);
            zone.put("nodes", nodes);
            zone.put("variation", new JSONArray());
            zone.put("type", 0);
            return zone;
        }

        // ───────────────────────── helpers ─────────────────────────

        private static boolean gateOpen(java.util.Set<String> unlockedBuffs, String buff) {
            return unlockedBuffs == null || unlockedBuffs.contains(buff);
        }

        private static int bitOf(String name) {
            if ("BATTLE_NORMAL".equals(name)) {
                return BATTLE_NORMAL;
            }
            if ("BATTLE_ELITE".equals(name)) {
                return BATTLE_ELITE;
            }
            if ("BATTLE_BOSS".equals(name)) {
                return BATTLE_BOSS;
            }
            if ("REST".equals(name)) {
                return REST;
            }
            if ("WISH".equals(name)) {
                return WISH;
            }
            if ("SACRIFICE".equals(name)) {
                return SACRIFICE;
            }
            if ("EXPEDITION".equals(name)) {
                return EXPEDITION;
            }
            if ("BATTLE_SHOP".equals(name)) {
                return BATTLE_SHOP;
            }
            if ("PORTAL".equals(name)) {
                return PORTAL;
            }
            if ("STORY".equals(name)) {
                return STORY;
            }
            if ("STORY_HIDDEN".equals(name)) {
                return STORY_HIDDEN;
            }
            if ("DUEL".equals(name)) {
                return DUEL;
            }
            if ("SCRAP_SHOP".equals(name)) {
                return SCRAP_SHOP;
            }
            if ("EMPLOY".equals(name)) {
                return EMPLOY;
            }
            if ("BATTLE_SAVAGE".equals(name)) {
                return BATTLE_SAVAGE;
            }
            return INCIDENT;
        }

        /** 单层稀有类上限（官服统计） */
        private static int capOf(int bit) {
            if (bit == REST || bit == WISH || bit == SACRIFICE || bit == EMPLOY
                    || bit == DUEL || bit == EXPEDITION || bit == PORTAL) {
                return 1;
            }
            if (bit == BATTLE_SHOP || bit == SCRAP_SHOP) {
                return 2;
            }
            return Integer.MAX_VALUE;
        }

        private static String key(int x, int y) {
            return String.valueOf(x * 100 + y);
        }

        private static JSONObject node(int x, int y, int type, int visibility) {
            return node(x, y, type, visibility, false);
        }

        private static JSONObject node(int x, int y, int type, int visibility, boolean zoneEnd) {
            int safeVis = visibility;
            if (type == EMPTY) {
                safeVis = 0;
            } else if (type == UNKNOWN) {
                safeVis = (visibility == 1 || visibility == 2) ? visibility : 1;
            }
            JSONObject n = new JSONObject(true);
            n.put("index", key(x, y));
            JSONObject pos = new JSONObject(true);
            pos.put("x", x);
            pos.put("y", y);
            n.put("pos", pos);
            n.put("next", new JSONArray());
            n.put("type", type);
            n.put("visibility", safeVis);
            if (zoneEnd) {
                n.put("zone_end", true);
            }
            return n;
        }

        /** 四邻接双向连边 */
        private static void linkOrthogonal(JSONObject nodes) {
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (String k : nodes.keySet()) {
                JSONObject n = nodes.getJSONObject(k);
                JSONObject pos = n.getJSONObject("pos");
                int x = pos.getIntValue("x");
                int y = pos.getIntValue("y");
                JSONArray next = new JSONArray();
                for (int[] d : dirs) {
                    String tk = key(x + d[0], y + d[1]);
                    if (nodes.containsKey(tk)) {
                        JSONObject p = new JSONObject(true);
                        p.put("x", x + d[0]);
                        p.put("y", y + d[1]);
                        next.add(p);
                    }
                }
                n.put("next", next);
            }
        }

        private static int neighborCount(boolean[][] cell, int x, int y) {
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            int c = 0;
            for (int[] d : dirs) {
                int nx = x + d[0];
                int ny = y + d[1];
                if (nx >= 0 && nx < cell[0].length && ny >= 0 && ny < cell.length && cell[ny][nx]) {
                    c++;
                }
            }
            return c;
        }

        /** 从 (sx,sy) BFS，判断现存格是否全部连通 */
        private static boolean connected(boolean[][] cell, int sx, int sy) {
            int rows = cell.length;
            int cols = cell[0].length;
            int total = 0;
            for (int y = 0; y < rows; y++) {
                for (int x = 0; x < cols; x++) {
                    if (cell[y][x]) {
                        total++;
                    }
                }
            }
            if (!cell[sy][sx]) {
                return total == 0;
            }
            boolean[][] seen = new boolean[rows][cols];
            java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
            q.add(new int[]{sx, sy});
            seen[sy][sx] = true;
            int got = 0;
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            while (!q.isEmpty()) {
                int[] c = q.poll();
                got++;
                for (int[] d : dirs) {
                    int nx = c[0] + d[0];
                    int ny = c[1] + d[1];
                    if (nx >= 0 && nx < cols && ny >= 0 && ny < rows
                            && cell[ny][nx] && !seen[ny][nx]) {
                        seen[ny][nx] = true;
                        q.add(new int[]{nx, ny});
                    }
                }
            }
            return got == total;
        }
    }
}
