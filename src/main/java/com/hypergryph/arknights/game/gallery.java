package com.hypergryph.arknights.game;

import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 形艺特辑（画册 / gallery）模块。
 *
 * <p>契约来自 2.8.01 客户端 {@code global-metadata.dat}：
 * <pre>
 * POST /gallery/saveDiyMagazineV2   {"magazine": ArtMagazineLeafData}            → 仅 playerDataDelta
 * POST /gallery/saveDiyMagazineV1   {"magazine": ..., "thumbnail": "base64"}     → 仅 playerDataDelta
 * POST /gallery/changeMagazineSquad {"squad": [leafId, ...]}                     → 仅 playerDataDelta
 * </pre>
 *
 * <p>{@code ArtMagazineLeafData = {leafId, decorList: [元素], charSkin: 元素}}；
 * 元素 {@code ArtMagazineLeafElementData = {id, type, sub(int), pos([x,y]), scale}}。
 *
 * <p>存档节点（官服 syncData 实测）：
 * {@code gallery = {firstRewards, leafMap, magazineSquad, collectionRewards, stickerMap}}，
 * 其中 {@code leafMap.<leafId> = {getTs, leafId, version, charSkin, decorList}}。
 */
@RestController
@RequestMapping("/gallery")
public class gallery {

    /** display_meta_table.magazineLeafData.leafMap（懒加载缓存） */
    private static volatile JSONObject magazineLeafMapCache = null;

    /** 读画册页定义（11 页）；读不到返回空对象 */
    static JSONObject magazineLeafMap() {
        JSONObject cached = magazineLeafMapCache;
        if (cached != null) {
            return cached;
        }
        JSONObject leaves = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/display_meta_table.json";
            JSONObject meta = JSONObject.parseObject(
                    new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
            JSONObject leafData = meta == null ? null : meta.getJSONObject("magazineLeafData");
            JSONObject map = leafData == null ? null : leafData.getJSONObject("leafMap");
            if (map != null) {
                leaves = map;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[gallery] 读取 magazineLeafData 失败: {}", e.toString());
        }
        magazineLeafMapCache = leaves;
        return leaves;
    }

    /**
     * 规整单个版面元素：只保留官服字段，{@code pos} 统一成 [x, y] 双精度，
     * 缺 id 的元素直接丢弃（返回 null）。
     */
    static JSONObject normalizeElement(JSONObject src) {
        if (src == null) {
            return null;
        }
        String id = src.getString("id");
        if (id == null || id.isEmpty()) {
            return null;
        }
        JSONObject out = new JSONObject(true);
        out.put("id", id);
        String type = src.getString("type");
        out.put("type", type == null ? "" : type);
        out.put("sub", src.getIntValue("sub"));
        JSONArray pos = src.getJSONArray("pos");
        JSONArray normalizedPos = new JSONArray();
        if (pos != null && pos.size() >= 2) {
            normalizedPos.add(pos.getDoubleValue(0));
            normalizedPos.add(pos.getDoubleValue(1));
        } else {
            normalizedPos.add(0.0d);
            normalizedPos.add(0.0d);
        }
        out.put("pos", normalizedPos);
        out.put("scale", src.getDoubleValue("scale"));
        return out;
    }

    /**
     * 把客户端的 {@code ArtMagazineLeafData} 写进 {@code gallery.leafMap}。
     *
     * @return 写好的 leaf 节点；参数非法或该页不存在于画册定义时返回 null
     */
    static JSONObject applyMagazine(JSONObject gallery, JSONObject magazine) {
        if (gallery == null || magazine == null) {
            return null;
        }
        String leafId = magazine.getString("leafId");
        if (leafId == null || leafId.isEmpty()) {
            return null;
        }
        JSONObject leafDefs = magazineLeafMap();
        if (!leafDefs.isEmpty() && !leafDefs.containsKey(leafId)) {
            // 画册定义里没有这一页 —— 拒绝，避免客户端塞任意 id
            return null;
        }
        JSONObject leafMap = gallery.getJSONObject("leafMap");
        if (leafMap == null) {
            leafMap = new JSONObject(true);
            gallery.put("leafMap", leafMap);
        }
        JSONObject leaf = leafMap.getJSONObject(leafId);
        boolean created = leaf == null;
        if (created) {
            // 本服可能还没发放过该页（首次编辑）：补一条基础记录，getTs 记当前时间
            leaf = new JSONObject(true);
            leaf.put("getTs", ArknightsApplication.getTimestamp());
            leaf.put("leafId", leafId);
            leaf.put("version", 0);
            leaf.put("charSkin", null);
            leaf.put("decorList", new JSONArray());
            leafMap.put(leafId, leaf);
        }

        JSONObject charSkin = normalizeElement(magazine.getJSONObject("charSkin"));
        leaf.put("charSkin", charSkin);

        JSONArray decorSrc = magazine.getJSONArray("decorList");
        JSONArray decor = new JSONArray();
        if (decorSrc != null) {
            for (int i = 0; i < decorSrc.size(); i++) {
                JSONObject one = normalizeElement(decorSrc.getJSONObject(i));
                if (one != null) {
                    decor.add(one);
                }
            }
        }
        leaf.put("decorList", decor);
        leaf.put("leafId", leafId);
        leaf.put("version", leaf.getIntValue("version") + 1);
        return leaf;
    }

    /** 过滤出「已拥有 + 去重」的页 id，保持客户端顺序 */
    static JSONArray filterOwnedSquad(JSONArray squad, JSONObject leafMap) {
        JSONArray out = new JSONArray();
        if (squad == null || leafMap == null) {
            return out;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < squad.size(); i++) {
            String leafId = squad.getString(i);
            if (leafId == null || leafId.isEmpty()) {
                continue;
            }
            if (!leafMap.containsKey(leafId)) {
                continue;
            }
            if (!seen.add(leafId)) {
                continue;
            }
            out.add(leafId);
        }
        return out;
    }

    /** display_meta_table.json（懒加载） */
    private static volatile JSONObject displayMetaCache = null;

    /** item_table.json 的 itemPackInfos（懒加载） */
    private static volatile JSONObject itemPackCache = null;

    static JSONObject displayMeta() {
        JSONObject cached = displayMetaCache;
        if (cached != null) {
            return cached;
        }
        JSONObject meta = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/display_meta_table.json";
            meta = JSONObject.parseObject(
                    new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[gallery] 读取 display_meta_table 失败: {}", e.toString());
        }
        displayMetaCache = meta;
        return meta;
    }

    static JSONObject itemPacks() {
        JSONObject cached = itemPackCache;
        if (cached != null) {
            return cached;
        }
        JSONObject packs = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/item_table.json";
            JSONObject table = JSONObject.parseObject(
                    new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8));
            JSONObject infos = table == null ? null : table.getJSONObject("itemPackInfos");
            if (infos != null) {
                packs = infos;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[gallery] 读取 itemPackInfos 失败: {}", e.toString());
        }
        itemPackCache = packs;
        return packs;
    }

    /**
     * 展开奖励列表：ITEM_PACK 按 {@code itemPackInfos.<packId>.content} 递归展开，
     * 其余原样保留。返回元素为 {@code {id, count, type}}。
     */
    static JSONArray expandRewards(JSONArray rewardList) {
        JSONArray out = new JSONArray();
        if (rewardList == null) {
            return out;
        }
        JSONObject packs = itemPacks();
        for (int i = 0; i < rewardList.size(); i++) {
            JSONObject one = rewardList.getJSONObject(i);
            if (one == null) {
                continue;
            }
            String type = one.getString("type");
            if ("ITEM_PACK".equals(type)) {
                JSONObject pack = packs.getJSONObject(one.getString("id"));
                JSONArray content = pack == null ? null : pack.getJSONArray("content");
                if (content != null) {
                    out.addAll(expandRewards(content));
                }
                continue;
            }
            out.add(one);
        }
        return out;
    }

    /**
     * 发放一条画册类奖励：
     * MAGAZINE_LEAF → 在 leafMap 建初始页（已拥有则不覆盖玩家排版）；
     * STICKER → stickerMap[id] = 秒级时间戳（官服是裸整型，不是 {"ts":...}）。
     *
     * @return 是否真的产生了变化
     */
    static boolean grantGalleryReward(JSONObject gallery, JSONObject reward, long now) {
        if (gallery == null || reward == null) {
            return false;
        }
        String type = reward.getString("type");
        String id = reward.getString("id");
        if (id == null || type == null) {
            return false;
        }
        if ("MAGAZINE_LEAF".equals(type)) {
            JSONObject leafMap = gallery.getJSONObject("leafMap");
            if (leafMap == null) {
                leafMap = new JSONObject(true);
                gallery.put("leafMap", leafMap);
            }
            if (leafMap.containsKey(id)) {
                return false;
            }
            JSONObject leaf = new JSONObject(true);
            leaf.put("getTs", now);
            leaf.put("leafId", id);
            leaf.put("version", 0);
            leaf.put("charSkin", null);
            leaf.put("decorList", new JSONArray());
            leafMap.put(id, leaf);
            return true;
        }
        if ("STICKER".equals(type)) {
            JSONObject stickerMap = gallery.getJSONObject("stickerMap");
            if (stickerMap == null) {
                stickerMap = new JSONObject(true);
                gallery.put("stickerMap", stickerMap);
            }
            stickerMap.put(id, now);
            return true;
        }
        return false;
    }

    /** 该套组里玩家已拥有（且属于本服可识别类型）的物品数量 */
    static int countOwnedSetItems(JSONObject userData, JSONObject set) {
        if (userData == null || set == null) {
            return 0;
        }
        JSONArray items = set.getJSONArray("items");
        if (items == null) {
            return 0;
        }
        int owned = 0;
        for (int i = 0; i < items.size(); i++) {
            JSONObject it = items.getJSONObject(i);
            if (it == null) {
                continue;
            }
            String itemId = it.getString("itemId");
            String itemType = it.getString("itemType");
            if (itemId == null || itemType == null) {
                continue;
            }
            if (ownsItem(userData, itemType, itemId)) {
                owned++;
            }
        }
        return owned;
    }

    /** 判断玩家是否拥有某类展品（按官服存档节点） */
    static boolean ownsItem(JSONObject userData, String itemType, String itemId) {
        try {
            switch (itemType) {
                case "HOME_THEME": {
                    JSONObject themed = userData.getJSONObject("homeTheme");
                    JSONObject list = themed == null ? null : themed.getJSONObject("themeList");
                    if (list != null) {
                        return list.containsKey(itemId);
                    }
                    JSONObject bg = userData.getJSONObject("homeBackground");
                    return bg != null && bg.containsKey(itemId);
                }
                case "HOME_BACKGROUND": {
                    JSONObject bg = userData.getJSONObject("homeBackground");
                    JSONObject list = bg == null ? null : bg.getJSONObject("bgList");
                    if (list != null) {
                        return list.containsKey(itemId);
                    }
                    return bg != null && bg.containsKey(itemId);
                }
                case "PLAYER_AVATAR": {
                    JSONObject avatar = userData.getJSONObject("avatar");
                    JSONObject list = avatar == null ? null : avatar.getJSONObject("avatarList");
                    if (list != null) {
                        return list.containsKey(itemId);
                    }
                    return avatar != null && avatar.containsKey(itemId);
                }
                case "CHAR_SKIN": {
                    JSONObject skin = userData.getJSONObject("skin");
                    JSONObject skins = skin == null ? null : skin.getJSONObject("charSkins");
                    return skins != null && skins.containsKey(itemId);
                }
                case "NAME_CARD_SKIN": {
                    JSONObject style = userData.getJSONObject("nameCardStyle");
                    JSONObject skin = style == null ? null : style.getJSONObject("skin");
                    JSONArray state = skin == null ? null : skin.getJSONArray("state");
                    if (state == null) {
                        return false;
                    }
                    for (int i = 0; i < state.size(); i++) {
                        if (itemId.equals(state.getString(i))) {
                            return true;
                        }
                    }
                    return false;
                }
                default:
                    return false;
            }
        } catch (Exception e) {
            return false;
        }
    }

    /** 取（必要时创建）gallery 节点，字段与官服存档一致 */
    private static JSONObject galleryNodeOf(JSONObject userData) {
        JSONObject gallery = userData.getJSONObject("gallery");
        if (gallery == null) {
            gallery = new JSONObject(true);
            gallery.put("firstRewards", 0);
            gallery.put("leafMap", new JSONObject(true));
            gallery.put("magazineSquad", new JSONArray());
            gallery.put("collectionRewards", new JSONObject(true));
            gallery.put("stickerMap", new JSONObject(true));
            userData.put("gallery", gallery);
        }
        if (gallery.getJSONObject("leafMap") == null) {
            gallery.put("leafMap", new JSONObject(true));
        }
        JSONObject stickerMap = gallery.getJSONObject("stickerMap");
        if (stickerMap == null) {
            stickerMap = new JSONObject(true);
            gallery.put("stickerMap", stickerMap);
        } else {
            // 历史数据可能写成 {"ts": 秒}，官服是裸整型；就地迁移
            boolean needFix = false;
            for (String key : stickerMap.keySet()) {
                Object v = stickerMap.get(key);
                if (v instanceof JSONObject) {
                    needFix = true;
                    break;
                }
            }
            if (needFix) {
                for (String key : new java.util.ArrayList<>(stickerMap.keySet())) {
                    Object v = stickerMap.get(key);
                    if (v instanceof JSONObject) {
                        stickerMap.put(key, ((JSONObject) v).getLongValue("ts"));
                    }
                }
            }
        }
        if (gallery.getJSONObject("collectionRewards") == null) {
            gallery.put("collectionRewards", new JSONObject(true));
        }
        return gallery;
    }

    private static JSONObject deltaOf(String key, Object value) {
        JSONObject galleryDelta = new JSONObject(true);
        galleryDelta.put(key, value);
        JSONObject modified = new JSONObject(true);
        modified.put("gallery", galleryDelta);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    private static JSONObject errorOf(String message) {
        JSONObject bad = new JSONObject(true);
        bad.put("result", 1);
        bad.put("error", message);
        return bad;
    }

    @PostMapping(value = {"/saveDiyMagazineV2"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject saveDiyMagazineV2(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        return saveDiyMagazine(secret, jsonBody, request, response, false);
    }

    @PostMapping(value = {"/saveDiyMagazineV1"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject saveDiyMagazineV1(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        // V1 多带一个 base64 缩略图，本服不托管缩略图，直接忽略
        return saveDiyMagazine(secret, jsonBody, request, response, true);
    }

    private JSONObject saveDiyMagazine(String secret, JSONObject jsonBody,
                                       HttpServletRequest request, HttpServletResponse response,
                                       boolean withThumbnail) {
        JSONObject magazine = jsonBody == null ? null : jsonBody.getJSONObject("magazine");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /gallery/saveDiyMagazineV" + (withThumbnail ? "1" : "2")
                + " leafId=" + (magazine == null ? null : magazine.getString("leafId")));
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        if (magazine == null) {
            return errorOf("缺少 magazine");
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // old6/01 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latest.getUser());
            JSONObject gallery = galleryNodeOf(userData);
            JSONObject leaf = applyMagazine(gallery, magazine);
            if (leaf == null) {
                return errorOf("特辑页不存在或未经拥有: " + magazine.getString("leafId"));
            }
            userDao.setUserData(uid, userData);

            JSONObject leafMapDelta = new JSONObject(true);
            leafMapDelta.put(leaf.getString("leafId"), leaf);
            ArknightsApplication.LOGGER.info("[gallery] 保存特辑页 {}（version={}，decor={}）",
                    leaf.getString("leafId"), leaf.getIntValue("version"),
                    leaf.getJSONArray("decorList").size());
            return deltaOf("leafMap", leafMapDelta);
        }
    }

    @PostMapping(value = {"/changeMagazineSquad"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject changeMagazineSquad(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        JSONArray squad = jsonBody == null ? null : jsonBody.getJSONArray("squad");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /gallery/changeMagazineSquad squad=" + squad);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        if (squad == null) {
            return errorOf("缺少 squad");
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // old6/01 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latest.getUser());
            JSONObject gallery = galleryNodeOf(userData);
            JSONArray filtered = filterOwnedSquad(squad, gallery.getJSONObject("leafMap"));
            gallery.put("magazineSquad", filtered);
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[gallery] 特辑页编队写入 {} 页", filtered.size());
            return deltaOf("magazineSquad", filtered);
        }
    }

    /** 带 rewards 的响应：{playerDataDelta:{modified:{gallery},deleted:{}}, rewards:[...]} */
    private static JSONObject withRewards(JSONObject gallery, JSONArray rewards) {
        JSONObject galleryDelta = new JSONObject(true);
        galleryDelta.put("leafMap", gallery.getJSONObject("leafMap"));
        galleryDelta.put("stickerMap", gallery.getJSONObject("stickerMap"));
        galleryDelta.put("magazineSquad", gallery.getJSONArray("magazineSquad"));
        galleryDelta.put("firstRewards", gallery.getIntValue("firstRewards"));
        galleryDelta.put("collectionRewards", gallery.getJSONObject("collectionRewards"));
        JSONObject modified = new JSONObject(true);
        modified.put("gallery", galleryDelta);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("playerDataDelta", playerDataDelta);
        result.put("rewards", rewards == null ? new JSONArray() : rewards);
        return result;
    }

    /**
     * 领取形艺特辑创刊号：按 {@code magazineLeafData.constData.sysUnlockRewards} 发放，
     * 展开 ITEM_PACK 后解锁初始特辑页与贴纸，置 {@code firstRewards = 1}（幂等）。
     */
    @PostMapping(value = {"/getFirstRewards"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getFirstRewards(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /gallery/getFirstRewards");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // old6/01 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latest.getUser());
            JSONObject gallery = galleryNodeOf(userData);
            if (gallery.getIntValue("firstRewards") == 1) {
                // 已领过：保持幂等，不再发奖
                return withRewards(gallery, new JSONArray());
            }
            long now = ArknightsApplication.getTimestamp();
            JSONObject leafData = displayMeta().getJSONObject("magazineLeafData");
            JSONObject constData = leafData == null ? null : leafData.getJSONObject("constData");
            JSONArray expanded = expandRewards(constData == null ? null
                    : constData.getJSONArray("sysUnlockRewards"));
            JSONArray granted = new JSONArray();
            for (int i = 0; i < expanded.size(); i++) {
                JSONObject one = expanded.getJSONObject(i);
                if (grantGalleryReward(gallery, one, now)) {
                    granted.add(one);
                }
            }
            gallery.put("firstRewards", 1);
            JSONArray squad = gallery.getJSONArray("magazineSquad");
            if (squad == null) {
                squad = new JSONArray();
                gallery.put("magazineSquad", squad);
            }
            if (squad.isEmpty()) {
                String defaultLeaf = constData == null ? null : constData.getString("defaultLeafId");
                squad.add(defaultLeaf == null || defaultLeaf.isEmpty() ? "leaf_default" : defaultLeaf);
            }
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[gallery] 创刊号领取完成：发放 {} 项，firstRewards=1", granted.size());
            return withRewards(gallery, granted);
        }
    }

    /**
     * 领取套组收藏奖励：按 {@code artGalleryCollectData.collectionSets.<setId>.missionList.<missionId>}
     * 校验持有数（HOME_THEME / HOME_BACKGROUND / PLAYER_AVATAR / CHAR_SKIN / NAME_CARD_SKIN），
     * 达标后发放 rewardList 并记 {@code collectionRewards.<missionId> = 1}（幂等）。
     */
    @PostMapping(value = {"/getCollectionRewards"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject getCollectionRewards(@RequestHeader(value = "secret", required = false) String secret,
                                           @RequestBody(required = false) JSONObject jsonBody,
                                           HttpServletRequest request, HttpServletResponse response) {
        String setId = jsonBody == null ? null : jsonBody.getString("setId");
        String missionId = jsonBody == null ? null : jsonBody.getString("missionId");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /gallery/getCollectionRewards set={} mission={}", setId, missionId);
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        JSONObject chapter = displayMeta().getJSONObject("artGalleryCollectData");
        JSONObject sets = chapter == null ? null : chapter.getJSONObject("collectionSets");
        JSONObject set = setId == null || sets == null ? null : sets.getJSONObject(setId);
        JSONObject missions = set == null ? null : set.getJSONObject("missionList");
        JSONObject mission = missionId == null || missions == null ? null : missions.getJSONObject(missionId);
        if (mission == null) {
            return errorOf("套组奖励不存在: " + setId + "/" + missionId);
        }
        Account account = userDao.queryAccountBySecret(secret).get(0);
        Long uid = account.getUid();
        // old6/01 账号级并发锁 + 锁内重读最新存档，避免并发请求各自整份回写互相覆盖
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : account;
            JSONObject userData = JSONObject.parseObject(latest.getUser());
            JSONObject gallery = galleryNodeOf(userData);
            JSONObject collections = gallery.getJSONObject("collectionRewards");
            if (collections.getIntValue(missionId) == 1) {
                return withRewards(gallery, new JSONArray());
            }
            int require = mission.getIntValue("requireItemCount");
            int owned = countOwnedSetItems(userData, set);
            if (owned < require) {
                ArknightsApplication.LOGGER.info("[gallery] 套组 {} 持有不足：{}/{}", setId, owned, require);
                return errorOf("收藏数量不足: " + owned + "/" + require);
            }
            long now = ArknightsApplication.getTimestamp();
            JSONArray expanded = expandRewards(mission.getJSONArray("rewardList"));
            JSONArray granted = new JSONArray();
            for (int i = 0; i < expanded.size(); i++) {
                JSONObject one = expanded.getJSONObject(i);
                if (grantGalleryReward(gallery, one, now)) {
                    granted.add(one);
                } else {
                    granted.add(one);   // 非画册类（材料等）也要在响应里返回给客户端
                }
            }
            collections.put(missionId, 1);
            userDao.setUserData(uid, userData);
            ArknightsApplication.LOGGER.info("[gallery] 套组奖励领取 {}：发放 {} 项（持有 {}/{}）",
                    missionId, granted.size(), owned, require);
            return withRewards(gallery, granted);
        }
    }
}
