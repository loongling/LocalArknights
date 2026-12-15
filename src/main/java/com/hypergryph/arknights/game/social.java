package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.card.NameCardBuilder;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.core.pojo.SearchUidList;
import com.hypergryph.arknights.core.pojo.UserInfo;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

@RestController
@RequestMapping("/social")
public class social {

    /** 业务早退分支也要带 playerDataDelta。 */
    private static JSONObject withEmptyDelta(JSONObject out) {
        if (out != null && !out.containsKey("playerDataDelta")) {
            JSONObject delta = new JSONObject(true);
            delta.put("modified", new JSONObject(true));
            delta.put("deleted", new JSONObject(true));
            out.put("playerDataDelta", delta);
        }
        return out;
    }


    @PostMapping("/sendFriendRequest")
    public JSONObject sendFriendRequest(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/sendFriendRequest");
        ArknightsApplication.LOGGER.info("sendFriendRequest:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        long myUid = account.getUid();
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            // 账号锁 + 锁内重读（auth 本身会重新查库并 parse 存档，即锁内重读）
            JSONObject freshHolder = new JSONObject();
            Account freshAccount = auth(secret, response, freshHolder);
            if (freshAccount == null) {
                return (JSONObject) freshHolder.remove("__error");
            }
            account = freshAccount;
            holder = freshHolder;

            String friendId = jsonBody.getString("friendId");
            Object battleOriginRaw = jsonBody.get("battleOrigin");

            if (friendId == null || friendId.trim().isEmpty()) {
                response.setStatus(400);
                return createErrorResponse(222, "validation", "\"friendId\" is required");
            }
            if (battleOriginRaw instanceof String && ((String) battleOriginRaw).trim().isEmpty()) {
                response.setStatus(400);
                return createErrorResponse(222, "validation", "\"battleOrigin\" is not allowed to be empty");
            }

            long targetUid;
            try {
                targetUid = Long.parseLong(friendId.trim());
            } catch (NumberFormatException e) {
                return sendFriendResult(3);
            }
            if (targetUid <= 0 || targetUid == myUid) {
                return sendFriendResult(3);
            }
            if (userDao.queryAccountByUid(targetUid).isEmpty()) {
                ArknightsApplication.LOGGER.info("[social] 好友申请目标 {} 不存在", targetUid);
                return sendFriendResult(3);
            }

            JSONObject myFriend = loadFriend(myUid);
            int existing = relationOf(myFriend, targetUid);
            if (existing == REL_FRIEND) {
                return sendFriendResult(1);
            }
            if (existing == REL_SENT) {
                return sendFriendResult(2);
            }

            // 去重：已有同方向记录就不再追加
            if (requestDirectionOf(myFriend, targetUid) != 0) {
                appendRequest(myFriend, targetUid, 0);
                userDao.setFriendData(myUid, myFriend);
            } else if (!hasRequestFrom(myFriend, targetUid, 0)) {
                appendRequest(myFriend, targetUid, 0);
                userDao.setFriendData(myUid, myFriend);
            }

            JSONObject targetFriend = loadFriend(targetUid);
            if (!hasRequestFrom(targetFriend, myUid, 1)) {
                appendRequest(targetFriend, myUid, 1);
                userDao.setFriendData(targetUid, targetFriend);
            }
            // 接收方红点实时置位（原来要等对方重登才亮）
            syncFriendRequestFlag(targetUid);

            ArknightsApplication.LOGGER.info("[social] {} -> {} 好友申请已写入双方 request", myUid, targetUid);

            JSONObject myUser = holder.getJSONObject("user");
            JSONObject modified = new JSONObject(true);
            JSONArray pmSendReq = myUser == null ? null
                    : com.hypergryph.arknights.core.function.MedalHelper
                            .syncAndPutDelta(myUser, modified, null);
            if (myUser != null && modified.containsKey("medal")) {
                userDao.setUserData(myUid, myUser);
            }

            JSONObject out = new JSONObject(true);
            out.put("result", 0);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            out.put("playerDataDelta", playerDataDelta);
            if (pmSendReq != null && !pmSendReq.isEmpty()) {
                out.put("pushMessage", pmSendReq);
            }
            return out;
        }
    }

    private static JSONObject sendFriendResult(int result) {
        JSONObject out = new JSONObject(true);
        out.put("result", result);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", playerDataDelta);
        return out;
    }

    private static void appendRequest(JSONObject friend, long uid, int direction) {
        JSONArray requests = friend.getJSONArray("request");
        if (requests == null) {
            requests = new JSONArray();
            friend.put("request", requests);
        }
        JSONObject item = new JSONObject(true);
        item.put("uid", String.valueOf(uid));
        item.put("direction", direction);
        item.put("ts", ArknightsApplication.getTimestamp());
        requests.add(item);
    }


    /** 该方向是否已存在申请记录（用于去重） */
    private static boolean hasRequestFrom(JSONObject friend, long uid, int direction) {
        JSONArray requests = friend.getJSONArray("request");
        if (requests == null) {
            return false;
        }
        for (int i = 0; i < requests.size(); i++) {
            Object entry = requests.get(i);
            if (entry instanceof JSONObject) {
                JSONObject o = (JSONObject) entry;
                if (friendUidOf(entry) == uid && o.getIntValue("direction") == direction) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int requestDirectionOf(JSONObject friend, long uid) {
        JSONArray requests = friend.getJSONArray("request");
        if (requests == null) {
            return -1;
        }
        for (int i = 0; i < requests.size(); i++) {
            Object entry = requests.get(i);
            if (friendUidOf(entry) != uid) {
                continue;
            }
            if (entry instanceof JSONObject) {
                return ((JSONObject) entry).getIntValue("direction");
            }
            return 0;           // 老数据没有 direction，按"我发的"处理
        }
        return -1;
    }

    @PostMapping("/searchPlayer")
    public JSONObject searchPlayer(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/searchPlayer");
        ArknightsApplication.LOGGER.info("searchPlayer:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }

        JSONArray idList = jsonBody.getJSONArray("idList");
        JSONArray players = new JSONArray();
        JSONArray friendStatusList = new JSONArray();
        JSONArray resultIdList = new JSONArray();

        JSONObject friend = loadFriend(account.getUid());

        if (idList != null) {
            for (int i = 0; i < idList.size(); i++) {
                long uid;
                try {
                    uid = Long.parseLong(String.valueOf(idList.get(i)).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                if (uid <= 0) {
                    continue;
                }
                JSONObject player = buildPlayerProfile(uid);
                if (player == null) {
                    continue;           // 查不到就不进结果，官方也是只回存在的
                }
                players.add(player);
                resultIdList.add(String.valueOf(uid));
                friendStatusList.add(wireFriendStatus(friend, uid));
            }
        }

        ArknightsApplication.LOGGER.info("[social] searchPlayer 请求 {} 个，命中 {} 个",
                idList == null ? 0 : idList.size(), players.size());

        JSONObject out = new JSONObject(true);
        out.put("players", players);
        out.put("friendStatusList", friendStatusList);
        out.put("resultIdList", resultIdList);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", playerDataDelta);
        return out;
    }

    private static final int REL_NONE = 0;
    private static final int REL_FRIEND = 1;
    private static final int REL_SENT = 2;
    private static final int REL_INCOMING = 3;

    private static int relationOf(JSONObject friend, long uid) {
        if (isFriend(friend, uid)) {
            return REL_FRIEND;
        }
        int direction = requestDirectionOf(friend, uid);
        if (direction == 0) {
            return REL_SENT;
        }
        if (direction == 1) {
            return REL_INCOMING;
        }
        return REL_NONE;
    }

    /**
     * Torappu.FriendStatus：NONE=-1, NORMAL=0, ALREADY_SEND=1, ALREADY_ADD=2。
     * 原实现只返回 2/0，导致「已发出申请」在客户端仍显示可加好友。
     */
    private static int wireFriendStatus(JSONObject friend, long uid) {
        switch (relationOf(friend, uid)) {
            case REL_FRIEND:
                return 2;                 // ALREADY_ADD
            case REL_SENT:
                return 1;                 // ALREADY_SEND
            default:
                return 0;                 // NORMAL（含对方申请我，客户端另走请求列表）
        }
    }

    /**
     * 是否存在「收到的」好友申请（direction == 1）。
     * 发送方自己在 request 里写的是 direction=0，不能算红点，否则发出申请的人自己会亮红点。
     */
    public static boolean hasIncomingFriendRequest(JSONObject friendJson) {
        if (friendJson == null) {
            return false;
        }
        JSONArray requests = friendJson.getJSONArray("request");
        if (requests == null || requests.isEmpty()) {
            return false;
        }
        for (int i = 0; i < requests.size(); i++) {
            Object entry = requests.get(i);
            if (!(entry instanceof JSONObject)) {
                continue;
            }
            if (((JSONObject) entry).getIntValue("direction") == 1) {
                return true;
            }
        }
        return false;
    }

    /** 按 uid 查库判断是否有收到的好友申请（friend 存在 account.friend 列，不在 user 里） */
    public static boolean hasIncomingFriendRequestOf(long uid) {
        try {
            List<UserInfo> infos = userDao.queryUserInfo(uid);
            if (infos.isEmpty()) {
                return false;
            }
            String raw = infos.get(0).getFriend();
            if (raw == null || raw.trim().isEmpty()) {
                return false;
            }
            return hasIncomingFriendRequest(JSONObject.parseObject(raw));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[social] 查询好友申请失败 uid={}: {}", uid, e.toString());
            return false;
        }
    }

    /** 把 pushFlags.hasFriendRequest 同步到指定玩家（收到申请时置 1，处理完后置 0） */
    public static void syncFriendRequestFlag(long uid) {
        try {
            List<Account> accs = userDao.queryAccountByUid(uid);
            if (accs.isEmpty()) {
                return;
            }
            Account acc = accs.get(0);
            JSONObject userData = JSONObject.parseObject(acc.getUser());
            if (userData == null) {
                return;
            }
            int want = hasIncomingFriendRequestOf(uid) ? 1 : 0;
            JSONObject flags = userData.getJSONObject("pushFlags");
            if (flags == null) {
                flags = new JSONObject(true);
                userData.put("pushFlags", flags);
            }
            if (flags.getIntValue("hasFriendRequest") != want) {
                flags.put("hasFriendRequest", want);
                userDao.setUserData(uid, userData);
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[social] 同步好友申请红点失败 uid={}: {}", uid, e.toString());
        }
    }

    private JSONObject buildPlayerProfile(long uid) {
        // 完整档案（助战干员详情 / board / teamV2 / 名片皮肤 / 合法生日 / 蚀刻章）统一由
        // NameCardBuilder 组装，避免这里退回残缺版本导致客户端名片解析异常。
        try {
            JSONObject full = com.hypergryph.arknights.core.card.NameCardBuilder
                    .buildFriendDetail(uid, false);
            if (full != null) {
                return full;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[social] NameCardBuilder 组装失败 uid={}: {}",
                    uid, e.toString());
        }
        // 回落：极少数账号 status 解析失败时仍给出结构完整的占位档案
        List<UserInfo> infos = userDao.queryUserInfo(uid);
        if (infos.isEmpty()) {
            return null;
        }
        UserInfo info = infos.get(0);
        JSONObject status;
        try {
            status = JSONObject.parseObject(info.getStatus());
        } catch (Exception e) {
            return null;
        }
        if (status == null) {
            return null;
        }

        JSONArray assist = new JSONArray();
        try {
            if (info.getSocialAssistCharList() != null) {
                JSONArray parsed = JSON.parseArray(info.getSocialAssistCharList());
                if (parsed != null && !parsed.isEmpty()) {
                    assist = parsed;
                }
            }
        } catch (Exception ignored) {
        }
        if (assist.isEmpty()) {
            assist.add(null);
        }

        // 名片皮肤：与官服一致（tmpl 至少含默认模板，按抓包对齐）
        JSONObject skin = com.hypergryph.arknights.core.card.NameCardBuilder
                .buildNameCardSkin(null);

        JSONObject medalBoard = new JSONObject(true);
        medalBoard.put("type", "EMPTY");
        medalBoard.put("custom", null);
        medalBoard.put("template", null);

        JSONObject birthday = new JSONObject(true);
        // month=0 是非法日期，客户端会卡住；给一个合法占位（1 月 1 日）
        birthday.put("month", 1);
        birthday.put("day", 1);

        JSONObject equipStatus = new JSONObject(true);
        equipStatus.put("unlockCnt", 0);
        equipStatus.put("limitedEquipCnt", 0);
        equipStatus.put("level3EquipCnt", 0);
        equipStatus.put("equipCharCnt", 0);
        equipStatus.put("limitedCharCnt", 0);

        JSONObject avatar = null;
        try {
            avatar = JSON.parseObject(String.valueOf(status.get("avatar")));
        } catch (Exception ignored) {
        }
        if (avatar == null) {
            avatar = new JSONObject(true);
        }

        JSONObject player = new JSONObject(true);
        player.put("nickName", status.getString("nickName"));
        player.put("nickNumber", status.getString("nickNumber"));
        player.put("uid", String.valueOf(uid));
        player.put("secretary", status.getString("secretary"));
        player.put("secretarySkinId", status.getString("secretarySkinId"));
        player.put("secretarySkinSp", status.getBooleanValue("secretarySkinSp"));
        player.put("friendNumLimit", status.getIntValue("friendNumLimit"));
        player.put("serverName", status.getString("serverName"));
        player.put("level", status.getIntValue("level"));
        player.put("avatarId", status.getString("avatarId"));
        player.put("avatar", avatar);
        player.put("assistCharList", assist);
        player.put("lastOnlineTime", status.getLongValue("lastOnlineTs"));
        player.put("medalBoard", medalBoard);
        player.put("birthday", birthday);
        player.put("equipStatus", equipStatus);
        player.put("activity", new JSONObject(true));
        player.put("magazineBoard", new JSONArray());
        player.put("friendPrivate", 0);
        player.put("skin", skin);
        return player;
    }

    @PostMapping("/getSortListInfo")
    public JSONObject getSortListInfo(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/getSortListInfo");
        ArknightsApplication.LOGGER.info("getSortListInfo:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        long myUid = account.getUid();

        int type = jsonBody.getIntValue("type");
        JSONObject param = jsonBody.getJSONObject("param");

        JSONArray result = new JSONArray();
        JSONArray starFriendList = new JSONArray();

        switch (type) {
            case 0: {                       // SEARCH_FRIEND：只认 param.nickName
                String nickName = param == null ? null : param.getString("nickName");
                if (nickName == null || nickName.trim().isEmpty()) {
                    response.setStatus(400);
                    return createErrorResponse(222, "validation", "param.nickName is required");
                }
                    // 支持数字 UID / 昵称#编号 / 单独编号 / 双输入框（原来只按昵称模糊匹配，
                    // 输入 10000001 或 Doctor#1234 必然 0 命中）
                    String nickNumber = param.getString("nickNumber");
                    List<SearchUidList> hits = userDao.searchPlayersSmart(nickName, nickNumber);
                ArknightsApplication.LOGGER.info("[social] 搜索 {} 命中 {} 个账号", nickName, hits.size());
                for (SearchUidList hit : hits) {
                    if (hit.getUid() == myUid) {
                        continue;           // 官方搜索结果不含自己
                    }
                    JSONObject vm = buildFriendViewModel(hit.getUid(), false);
                    if (vm != null) {
                        result.add(vm);
                    }
                }
                break;
            }

            case 1: {
                JSONObject friend = loadFriend(myUid);
                JSONArray list = friend.getJSONArray("list");
                if (list != null) {
                    for (int i = 0; i < list.size(); i++) {
                        long uid = friendUidOf(list.get(i));
                        if (uid <= 0) {
                            continue;
                        }
                        JSONObject vm = buildFriendViewModel(uid, true);
                        if (vm != null) {
                            result.add(vm);
                        }
                    }
                }
                JSONArray stars = friend.getJSONArray("star");
                if (stars != null) {
                    for (int i = 0; i < stars.size(); i++) {
                        long uid = friendUidOf(stars.get(i));
                        if (uid > 0) {
                            starFriendList.add(String.valueOf(uid));
                        }
                    }
                }
                break;
            }

            case 2: {
                JSONObject friend = loadFriend(myUid);
                JSONArray requests = friend.getJSONArray("request");
                if (requests != null) {
                    for (int i = 0; i < requests.size(); i++) {
                        Object entry = requests.get(i);
                        long uid = friendUidOf(entry);
                        if (uid <= 0) {
                            continue;
                        }
                        int direction = entry instanceof JSONObject
                                ? ((JSONObject) entry).getIntValue("direction") : 0;
                        if (direction != 1) {
                            continue;           // 我发出去的申请不在这个列表里
                        }
                        // 官方实测：申请列表只回 uid，详情另外走 getFriendRequestList
                        JSONObject item = new JSONObject(true);
                        item.put("uid", String.valueOf(uid));
                        result.add(item);
                    }
                }
                break;
            }

            default:
                ArknightsApplication.LOGGER.warn("[social] 未知 getSortListInfo type={}，返回空列表", type);
                break;
        }

        JSONObject out = new JSONObject(true);
        out.put("result", result);
        if (type == 1) {
            out.put("starFriendList", starFriendList);
        }
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", playerDataDelta);
        return out;
    }

    private JSONObject buildFriendViewModel(long uid, boolean recentVisited) {
        List<UserInfo> infos = userDao.queryUserInfo(uid);
        if (infos.isEmpty()) {
            return null;
        }
        JSONObject status;
        try {
            status = JSONObject.parseObject(infos.get(0).getStatus());
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[social] uid={} 的 status 解析失败: {}", uid, e.toString());
            return null;
        }
        if (status == null) {
            status = new JSONObject(true);
        }
        JSONObject vm = new JSONObject(true);
        vm.put("uid", String.valueOf(uid));
        vm.put("level", status.getIntValue("level"));
        vm.put("infoShare", 0);
        vm.put("infoShareVisited", 0);
        vm.put("recentVisited", recentVisited);
        vm.put("lastOnlineTime", status.getLongValue("lastOnlineTs"));
        vm.put("activity", new JSONObject(true));
        return vm;
    }

    private JSONObject loadFriend(long uid) {
        try {
            List<UserInfo> infos = userDao.queryUserInfo(uid);
            if (!infos.isEmpty() && infos.get(0).getFriend() != null) {
                JSONObject friend = JSONObject.parseObject(infos.get(0).getFriend());
                if (friend != null) {
                    return friend;
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[social] uid={} 的 friend 列解析失败: {}", uid, e.toString());
        }
        JSONObject empty = new JSONObject(true);
        empty.put("list", new JSONArray());
        empty.put("request", new JSONArray());
        return empty;
    }

    private static long friendUidOf(Object entry) {
        if (entry == null) {
            return -1;
        }
        if (entry instanceof Number) {
            return ((Number) entry).longValue();
        }
        if (entry instanceof JSONObject) {
            return ((JSONObject) entry).getLongValue("uid");
        }
        try {
            return Long.parseLong(String.valueOf(entry).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @PostMapping("/setAssistCharList")
    public JSONObject setAssistCharList(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/setAssistCharList");
        ArknightsApplication.LOGGER.info("setAssistCharList:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        JSONObject userData = holder.getJSONObject("user");
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            // 账号锁 + 锁内重读（auth 本身会重新查库并 parse 存档，即锁内重读）
            JSONObject freshHolder = new JSONObject();
            Account freshAccount = auth(secret, response, freshHolder);
            if (freshAccount == null) {
                return (JSONObject) freshHolder.remove("__error");
            }
            account = freshAccount;
            holder = freshHolder;
            userData = freshHolder.getJSONObject("user");

            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);
            JSONArray incoming = jsonBody.getJSONArray("assistCharList");
            if (incoming == null) {
                response.setStatus(400);
                return createErrorResponse(222, "validation", "assistCharList is required");
            }

            JSONObject troop = userData.getJSONObject("troop");
            JSONObject chars = troop == null ? null : troop.getJSONObject("chars");

            JSONArray stored = new JSONArray();
            for (int i = 0; i < incoming.size(); i++) {
                Object raw = incoming.get(i);
                if (raw == null) {
                    stored.add(null);
                    continue;
                }
                JSONObject entry;
                if (raw instanceof JSONObject) {
                    entry = (JSONObject) raw;
                } else if (raw instanceof java.util.Map) {
                    entry = (JSONObject) JSON.toJSON(raw);
                } else {
                    response.setStatus(400);
                    return createErrorResponse(222, "validation",
                            "assistCharList[" + i + "] must be object or null");
                }
                int charInstId = entry.getIntValue("charInstId");
                if (charInstId <= 0) {
                    response.setStatus(400);
                    return createErrorResponse(222, "validation",
                            "assistCharList[" + i + "].charInstId is invalid");
                }
                if (chars == null || chars.getJSONObject(String.valueOf(charInstId)) == null) {
                    response.setStatus(400);
                    ArknightsApplication.LOGGER.warn("[social] 未拥有干员 instId={}，拒绝设置助战", charInstId);
                    return createErrorResponse(5847, "invalid parameter",
                            "charRotation assistCharList char not owned: " + charInstId);
                }
                JSONObject owned = chars.getJSONObject(String.valueOf(charInstId));
                JSONObject clean = new JSONObject(true);
                clean.put("charInstId", charInstId);
                // 模板干员的 defaultSkillIndex 在 patch 里（基节点是 -1）
                int skillIndex = com.hypergryph.arknights.core.work.processArray.getDefaultSkillIndex(owned);
                clean.put("skillIndex", Math.max(0, skillIndex));   // 模板干员会返回 -1，兜底成 0
                String currentEquip = owned.getString("currentEquip");
                clean.put("currentEquip", (currentEquip == null || currentEquip.isEmpty()) ? null : currentEquip);
                stored.add(clean);
            }

            JSONObject social = userData.getJSONObject("social");
            if (social == null) {
                social = new JSONObject(true);
                userData.put("social", social);
            }
            social.put("assistCharList", stored);
            com.hypergryph.arknights.core.function.MissionHelper.addProgress(userData, "SetAssistCharList", 1);

            // 同步到 account.assistCharList 列（按职业分组），quest/getAssistList
            // 给好友/路人展示助战时读的就是这一列；以前没人写，所以助战永远是空的。
            try {
                JSONObject byProfession = new JSONObject(true);
                for (int i = 0; i < stored.size(); i++) {
                    JSONObject slot = stored.getJSONObject(i);
                    if (slot == null) {
                        continue;
                    }
                    int instId = slot.getIntValue("charInstId");
                    JSONObject owned = chars == null ? null : chars.getJSONObject(String.valueOf(instId));
                    if (owned == null) {
                        continue;
                    }
                    String charId = owned.getString("charId");
                    JSONObject charCfg = ArknightsApplication.characterJson.getJSONObject(charId);
                    String profession = charCfg == null ? null : charCfg.getString("profession");
                    if (profession == null) {
                        continue;
                    }
                    JSONArray bucket = byProfession.getJSONArray(profession);
                    if (bucket == null) {
                        bucket = new JSONArray();
                        byProfession.put(profession, bucket);
                    }
                    JSONObject one = new JSONObject(true);
                    one.put("charId", charId);
                    one.put("charInstId", String.valueOf(instId));
                    one.put("skillIndex", Math.max(0, slot.getIntValue("skillIndex")));
                    one.put("currentEquip", slot.getString("currentEquip"));
                    bucket.add(one);
                }
                userDao.setAssistCharListData(account.getUid(), byProfession);
                ArknightsApplication.LOGGER.info("[social] account.assistCharList 已同步: {}", byProfession);
            } catch (Exception e) {
                ArknightsApplication.LOGGER.warn("[social] 同步 account.assistCharList 失败: {}", e.toString());
            }

            ArknightsApplication.LOGGER.info("[social] assistCharList -> {}", stored);

            JSONObject socialDelta = new JSONObject(true);
            socialDelta.put("assistCharList", stored);
            JSONObject modified = new JSONObject(true);
            modified.put("social", socialDelta);

            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
            JSONArray pmAssist = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(account.getUid(), userData);

            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject result = new JSONObject(true);
            result.put("playerDataDelta", playerDataDelta);
            if (pmAssist != null && !pmAssist.isEmpty()) {
                result.put("pushMessage", pmAssist);
            }
            return result;
        }
    }

    public static int repairAssistColumn(JSONObject userData, long uid) {
        try {
            java.util.List<com.hypergryph.arknights.core.pojo.UserInfo> infos = userDao.queryUserInfo(uid);
            String current = infos == null || infos.isEmpty() ? null : infos.get(0).getAssistCharList();
            boolean empty = current == null || current.trim().isEmpty() || "{}".equals(current.trim())
                    || "null".equals(current.trim()) || "[]".equals(current.trim());
            if (!empty) {
                return 0;
            }
            JSONObject social = userData.getJSONObject("social");
            JSONArray slots = social == null ? null : social.getJSONArray("assistCharList");
            JSONObject chars = userData.getJSONObject("troop") == null ? null
                    : userData.getJSONObject("troop").getJSONObject("chars");
            if (slots == null || slots.isEmpty() || chars == null) {
                return 0;
            }
            JSONObject byProfession = new JSONObject(true);
            int n = 0;
            for (int i = 0; i < slots.size(); i++) {
                JSONObject slot = slots.getJSONObject(i);
                if (slot == null) {
                    continue;
                }
                int instId = slot.getIntValue("charInstId");
                JSONObject owned = chars.getJSONObject(String.valueOf(instId));
                if (owned == null) {
                    continue;
                }
                String charId = owned.getString("charId");
                JSONObject cfg = ArknightsApplication.characterJson.getJSONObject(charId);
                String profession = cfg == null ? null : cfg.getString("profession");
                if (profession == null) {
                    continue;
                }
                JSONArray bucket = byProfession.getJSONArray(profession);
                if (bucket == null) {
                    bucket = new JSONArray();
                    byProfession.put(profession, bucket);
                }
                JSONObject one = new JSONObject(true);
                one.put("charId", charId);
                one.put("charInstId", String.valueOf(instId));
                one.put("skillIndex", Math.max(0, slot.getIntValue("skillIndex")));
                one.put("currentEquip", slot.getString("currentEquip"));
                bucket.add(one);
                n++;
            }
            if (n == 0) {
                return 0;
            }
            userDao.setAssistCharListData(uid, byProfession);
            ArknightsApplication.LOGGER.info("[social] 自愈 account.assistCharList（uid={}）: {}", uid, byProfession);
            return 1;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[social] 自愈 assistCharList 列失败: {}", e.toString());
            return 0;
        }
    }

    @PostMapping("/processFriendRequest")
    public JSONObject processFriendRequest(@RequestHeader(value = "secret", required = false) String secret,
                                           @RequestBody JSONObject jsonBody,
                                           HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/processFriendRequest");
        ArknightsApplication.LOGGER.info("processFriendRequest:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        long myUid = account.getUid();
        JSONObject userData = holder.getJSONObject("user");
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            // 账号锁 + 锁内重读（auth 本身会重新查库并 parse 存档，即锁内重读）
            JSONObject freshHolder = new JSONObject();
            Account freshAccount = auth(secret, response, freshHolder);
            if (freshAccount == null) {
                return (JSONObject) freshHolder.remove("__error");
            }
            account = freshAccount;
            holder = freshHolder;
            userData = freshHolder.getJSONObject("user");

            int action = jsonBody.getIntValue("action");
            long targetUid = parseUid(jsonBody.getString("friendId"));
            if (targetUid <= 0 || targetUid == myUid) {
                return processFriendResult(1, loadFriend(myUid), userData, myUid, false);
            }

            JSONObject myFriend = loadFriend(myUid);
            if (requestDirectionOf(myFriend, targetUid) < 0) {
                ArknightsApplication.LOGGER.info("[social] {} 没有来自 {} 的待处理申请", myUid, targetUid);
                return processFriendResult(1, myFriend, userData, myUid, false);
            }

            JSONObject targetFriend = loadFriend(targetUid);
            removeRequest(myFriend, targetUid);
            removeRequest(targetFriend, myUid);

            if (action == 1) {
                addFriend(myFriend, targetUid);
                addFriend(targetFriend, myUid);
                ArknightsApplication.LOGGER.info("[social] {} 同意 {} 的好友申请", myUid, targetUid);
            } else {
                ArknightsApplication.LOGGER.info("[social] {} 拒绝 {} 的好友申请", myUid, targetUid);
            }

            userDao.setFriendData(myUid, myFriend);
            userDao.setFriendData(targetUid, targetFriend);
            return processFriendResult(0, myFriend, userData, myUid, true);
        }
    }

    private JSONObject processFriendResult(int result, JSONObject myFriend, JSONObject userData,
                                           long uid, boolean savePushFlags) {
        int friendNum = countFriends(myFriend);
        int hasFriendRequest = hasIncomingRequest(myFriend) ? 1 : 0;

        JSONObject pushFlags = userData.getJSONObject("pushFlags");
        if (pushFlags == null) {
            pushFlags = new JSONObject(true);
            userData.put("pushFlags", pushFlags);
        }
        pushFlags.put("hasFriendRequest", hasFriendRequest);

        JSONObject flagsDelta = new JSONObject(true);
        flagsDelta.put("hasFriendRequest", hasFriendRequest);
        JSONObject modified = new JSONObject(true);
        modified.put("pushFlags", flagsDelta);
        JSONArray pmFriend = savePushFlags
                ? com.hypergryph.arknights.core.function.MedalHelper.syncAndPutDelta(userData, modified, null)
                : null;
        if (savePushFlags) {
            userDao.setUserData(uid, userData);
        }
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        JSONObject out = new JSONObject(true);
        out.put("result", result);
        out.put("friendNum", friendNum);
        out.put("playerDataDelta", playerDataDelta);
        if (pmFriend != null && !pmFriend.isEmpty()) {
            out.put("pushMessage", pmFriend);
        }
        return out;
    }

    @PostMapping("/deleteFriend")
    public JSONObject deleteFriend(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/deleteFriend");
        ArknightsApplication.LOGGER.info("deleteFriend:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        long myUid = account.getUid();
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            // 账号锁 + 锁内重读（auth 本身会重新查库并 parse 存档，即锁内重读）
            JSONObject freshHolder = new JSONObject();
            Account freshAccount = auth(secret, response, freshHolder);
            if (freshAccount == null) {
                return (JSONObject) freshHolder.remove("__error");
            }
            account = freshAccount;
            holder = freshHolder;
            long targetUid = parseUid(jsonBody.getString("friendId"));

            JSONObject myFriend = loadFriend(myUid);
            if (targetUid <= 0 || !removeFriend(myFriend, targetUid)) {
                return simpleResult(1);
            }
            userDao.setFriendData(myUid, myFriend);

            if (targetUid != myUid) {
                JSONObject targetFriend = loadFriend(targetUid);
                removeFriend(targetFriend, myUid);
                userDao.setFriendData(targetUid, targetFriend);
            }

            ArknightsApplication.LOGGER.info("[social] {} 删除了好友 {}", myUid, targetUid);
            return simpleResult(0);
        }
    }

    @PostMapping("/getFriendAndRequestSendList")
    public JSONObject getFriendAndRequestSendList(@RequestHeader(value = "secret", required = false) String secret,
                                                  @RequestBody(required = false) JSONObject jsonBody,
                                                  HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/getFriendAndRequestSendList");

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        JSONObject friend = loadFriend(account.getUid());

        JSONArray friendsList = new JSONArray();
        JSONArray list = friend.getJSONArray("list");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                long uid = friendUidOf(list.get(i));
                if (uid <= 0) {
                    continue;
                }
                JSONObject simple = new JSONObject(true);
                simple.put("uid", String.valueOf(uid));
                // 官方实测：没有备注时是 null，不是 ""
                String alias = aliasOf(friend, uid);
                simple.put("friendAlias", alias.isEmpty() ? null : alias);
                friendsList.add(simple);
            }
        }

        JSONArray requestSendIdList = new JSONArray();
        JSONArray requests = friend.getJSONArray("request");
        if (requests != null) {
            for (int i = 0; i < requests.size(); i++) {
                Object entry = requests.get(i);
                int direction = entry instanceof JSONObject
                        ? ((JSONObject) entry).getIntValue("direction") : 0;
                long uid = friendUidOf(entry);
                if (uid > 0 && direction == 0) {
                    requestSendIdList.add(String.valueOf(uid));
                }
            }
        }

        JSONObject out = new JSONObject(true);
        out.put("friendsList", friendsList);
        out.put("requestSendIdList", requestSendIdList);
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    @PostMapping("/getFriendList")
    public JSONObject getFriendList(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/getFriendList");

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        JSONArray idList = jsonBody.getJSONArray("idList");
        if (idList == null) {
            response.setStatus(400);
            return createErrorResponse(222, "validation", "\"idList\" is required");
        }
        JSONObject friend = loadFriend(account.getUid());

        JSONArray friends = new JSONArray();
        JSONArray aliases = new JSONArray();
        JSONArray resultIdList = new JSONArray();
        for (int i = 0; i < idList.size(); i++) {
            long uid = parseUid(String.valueOf(idList.get(i)));
            if (uid <= 0) {
                continue;
            }
            JSONObject data = buildFriendDetail(uid, true);
            if (data == null) {
                continue;
            }
            friends.add(data);
            aliases.add(aliasOf(friend, uid));
            resultIdList.add(String.valueOf(uid));
        }

        JSONObject out = new JSONObject(true);
        out.put("friends", friends);
        out.put("friendAlias", aliases);
        out.put("resultIdList", resultIdList);
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    @PostMapping("/getFriendRequestList")
    public JSONObject getFriendRequestList(@RequestHeader(value = "secret", required = false) String secret,
                                           @RequestBody JSONObject jsonBody,
                                           HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/getFriendRequestList");

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        JSONArray idList = jsonBody.getJSONArray("idList");
        if (idList == null) {
            response.setStatus(400);
            return createErrorResponse(222, "validation", "\"idList\" is required");
        }

        JSONArray requestList = new JSONArray();
        JSONArray resultIdList = new JSONArray();
        for (int i = 0; i < idList.size(); i++) {
            long uid = parseUid(String.valueOf(idList.get(i)));
            if (uid <= 0) {
                continue;
            }
            JSONObject data = buildFriendDetail(uid, false);
            if (data == null) {
                continue;
            }
            requestList.add(data);
            resultIdList.add(String.valueOf(uid));
        }

        JSONObject out = new JSONObject(true);
        out.put("requestList", requestList);
        out.put("resultIdList", resultIdList);
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    @PostMapping("/setStarFriendList")
    public JSONObject setStarFriendList(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/setStarFriendList");
        ArknightsApplication.LOGGER.info("setStarFriendList:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        long myUid = account.getUid();
        JSONObject userData = holder.getJSONObject("user");
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            // 账号锁 + 锁内重读（auth 本身会重新查库并 parse 存档，即锁内重读）
            JSONObject freshHolder = new JSONObject();
            Account freshAccount = auth(secret, response, freshHolder);
            if (freshAccount == null) {
                return (JSONObject) freshHolder.remove("__error");
            }
            account = freshAccount;
            holder = freshHolder;
            userData = freshHolder.getJSONObject("user");

            JSONArray idList = jsonBody.getJSONArray("idList");
            JSONArray newIdList = new JSONArray();
            if (idList != null) {
                for (int i = 0; i < idList.size(); i++) {
                    long uid = parseUid(String.valueOf(idList.get(i)));
                    if (uid > 0) {
                        newIdList.add(String.valueOf(uid));
                    }
                }
            }

            JSONObject friend = loadFriend(myUid);
            friend.put("star", newIdList);
            userDao.setFriendData(myUid, friend);

            JSONObject modified = new JSONObject(true);
            if (newIdList.isEmpty()) {
                JSONObject social = userData.getJSONObject("social");
                if (social == null) {
                    social = new JSONObject(true);
                    userData.put("social", social);
                }
                social.put("starFriendFlag", 1);
                userDao.setUserData(myUid, userData);

                JSONObject socialDelta = new JSONObject(true);
                socialDelta.put("starFriendFlag", 1);
                modified.put("social", socialDelta);
            }
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));

            JSONObject out = new JSONObject(true);
            out.put("result", 0);
            out.put("newIdList", newIdList);
            out.put("playerDataDelta", playerDataDelta);
            return out;
        }
    }

    @PostMapping("/setFriendAlias")
    public JSONObject setFriendAlias(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody JSONObject jsonBody,
                                     HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/setFriendAlias");
        ArknightsApplication.LOGGER.info("setFriendAlias:" + jsonBody);

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return (JSONObject) holder.remove("__error");
        }
        long myUid = account.getUid();
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            // 账号锁 + 锁内重读（auth 本身会重新查库并 parse 存档，即锁内重读）
            JSONObject freshHolder = new JSONObject();
            Account freshAccount = auth(secret, response, freshHolder);
            if (freshAccount == null) {
                return (JSONObject) freshHolder.remove("__error");
            }
            account = freshAccount;
            holder = freshHolder;
            long targetUid = parseUid(jsonBody.getString("friendId"));
            String alias = jsonBody.getString("alias");

            JSONObject friend = loadFriend(myUid);
            if (targetUid <= 0 || !isFriend(friend, targetUid)) {
                return simpleResult(6);
            }
            JSONObject aliases = friend.getJSONObject("alias");
            if (aliases == null) {
                aliases = new JSONObject(true);
                friend.put("alias", aliases);
            }
            if (alias == null || alias.isEmpty()) {
                aliases.remove(String.valueOf(targetUid));
            } else {
                aliases.put(String.valueOf(targetUid), alias);
            }
            userDao.setFriendData(myUid, friend);
            return simpleResult(0);
        }
    }


    private static JSONObject simpleResult(int result) {
        JSONObject out = new JSONObject(true);
        out.put("result", result);
        out.put("playerDataDelta", emptyDelta());
        return out;
    }

    private static long parseUid(String value) {
        if (value == null) {
            return -1;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static boolean isFriend(JSONObject friend, long uid) {
        JSONArray list = friend.getJSONArray("list");
        if (list == null) {
            return false;
        }
        for (int i = 0; i < list.size(); i++) {
            if (friendUidOf(list.get(i)) == uid) {
                return true;
            }
        }
        return false;
    }

    private static void addFriend(JSONObject friend, long uid) {
        JSONArray list = friend.getJSONArray("list");
        if (list == null) {
            list = new JSONArray();
            friend.put("list", list);
        }
        if (!isFriend(friend, uid)) {
            list.add(String.valueOf(uid));
        }
    }

    private static boolean removeFriend(JSONObject friend, long uid) {
        JSONArray list = friend.getJSONArray("list");
        if (list == null) {
            return false;
        }
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (friendUidOf(list.get(i)) == uid) {
                list.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private static void removeRequest(JSONObject friend, long uid) {
        JSONArray requests = friend.getJSONArray("request");
        if (requests == null) {
            return;
        }
        for (int i = requests.size() - 1; i >= 0; i--) {
            if (friendUidOf(requests.get(i)) == uid) {
                requests.remove(i);
            }
        }
    }

    private static int countFriends(JSONObject friend) {
        JSONArray list = friend.getJSONArray("list");
        return list == null ? 0 : list.size();
    }

    private static boolean hasIncomingRequest(JSONObject friend) {
        JSONArray requests = friend.getJSONArray("request");
        if (requests == null) {
            return false;
        }
        for (int i = 0; i < requests.size(); i++) {
            Object entry = requests.get(i);
            int direction = entry instanceof JSONObject
                    ? ((JSONObject) entry).getIntValue("direction") : 0;
            if (direction == 1) {
                return true;
            }
        }
        return false;
    }

    private static String aliasOf(JSONObject friend, long uid) {
        JSONObject aliases = friend.getJSONObject("alias");
        if (aliases == null) {
            return "";
        }
        String alias = aliases.getString(String.valueOf(uid));
        return alias == null ? "" : alias;
    }

    private JSONObject buildFriendDetail(long uid, boolean withRecentVisited) {
        return NameCardBuilder.buildFriendDetail(uid, withRecentVisited);
    }
    private Account auth(String secret, HttpServletResponse response, JSONObject holder) {
        if (!ArknightsApplication.enableServer) {
            response.setStatus(400);
            holder.put("__error", createErrorResponse(400, "服务器维护中"));
            return null;
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            response.setStatus(401);
            holder.put("__error", createErrorResponse(2, "账户验证失败"));
            return null;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(403);
            holder.put("__error", createErrorResponse(403, "账号已被封禁"));
            return null;
        }
        holder.put("user", JSONObject.parseObject(account.getUser()));
        return account;
    }

    private JSONObject createErrorResponse(int code, String msg) {
        JSONObject result = new JSONObject(true);
        result.put("result", code);
        result.put("msg", msg);
        result.put("message", "server error");
        return result;
    }

    private JSONObject createErrorResponse(int code, String msg, String info) {
        JSONObject result = new JSONObject(true);
        result.put("code", code);
        result.put("msg", msg);
        result.put("info", info);
        result.put("message", "server error");
        return result;
    }

    @PostMapping("/receiveSocialPoint")
    public JSONObject receiveSocialPoint(@RequestHeader(value = "secret", required = false) String secret,
                                         HttpServletRequest request, HttpServletResponse response) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /social/receiveSocialPoint");

        JSONObject holder = new JSONObject();
        Account account = auth(secret, response, holder);
        if (account == null) {
            return holder;
        }

        // 写接口统一账号级锁 + 锁内重读，防并发把 canReceive 领取两次
        synchronized (ArknightsApplication.userLock(account.getUid())) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh != null && fresh.size() == 1) {
                account = fresh.get(0);
            }
            return doReceiveSocialPointLocked(account);
        }
    }

    /** 锁内实现：调用方已持有 userLock(uid)，account 为锁内重读的最新存档 */
    private JSONObject doReceiveSocialPointLocked(Account account) {
        JSONObject userData = JSONObject.parseObject(account.getUser());
        JSONObject socialNode = userData.getJSONObject("social");
        if (socialNode == null) {
            socialNode = new JSONObject(true);
            userData.put("social", socialNode);
        }
        JSONObject yesterday = socialNode.getJSONObject("yesterdayReward");
        if (yesterday == null) {
            yesterday = new JSONObject(true);
            yesterday.put("canReceive", 0);
            yesterday.put("assistAmount", 0);
            yesterday.put("comfortAmount", 0);
            yesterday.put("first", 0);
            socialNode.put("yesterdayReward", yesterday);
        }

        JSONArray rewardList = new JSONArray();
        JSONObject out = new JSONObject(true);
        if (yesterday.getIntValue("canReceive") != 1) {
            out.put("reward", rewardList);
            out.put("playerDataDelta", emptyDelta());
            return out;
        }

        // 官服口径 = 昨日宿舍氛围 + 助战被使用信用（yesterdayReward.assistAmount +
        // comfortAmount），不是写死 16 份。抓包实证据（parsed/007_11、parsed_1723/012_04、
        // parsed_rlv2_1103/009_13）：reward.count 分别是 16 / 16 / 40，即真实累加值，不是常量。
        int assistAmount = Math.max(0, yesterday.getIntValue("assistAmount"));
        int comfortAmount = Math.max(0, yesterday.getIntValue("comfortAmount"));
        int gain = assistAmount + comfortAmount;
        if (gain <= 0) {
            // 首日 / 无宿舍无助战的兜底：官服新号首日实测 16，此处给 20 保底（文档口径），
            // 单次发放上限 creditLimit（gamedata_const.creditLimit = 300）
            gain = 20;
        }
        int creditLimit = 300;
        try {
            String gcRaw = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                    System.getProperty("user.dir") + "/data/excel/gamedata_const.json")),
                    java.nio.charset.StandardCharsets.UTF_8);
            JSONObject gc = JSONObject.parseObject(gcRaw);
            if (gc != null && gc.getIntValue("creditLimit") > 0) {
                creditLimit = gc.getIntValue("creditLimit");
            }
        } catch (Exception ignored) {
        }
        gain = Math.min(creditLimit, gain);
        yesterday.put("canReceive", 0);
        yesterday.put("first", 0);
        yesterday.put("assistAmount", 0);
        yesterday.put("comfortAmount", 0);

        JSONObject status = userData.getJSONObject("status");
        int socialPoint = status.getIntValue("socialPoint") + gain;
        status.put("socialPoint", socialPoint);

        JSONObject item = new JSONObject(true);
        item.put("id", "SOCIAL_PT");
        item.put("type", "SOCIAL_PT");
        item.put("count", gain);
        rewardList.add(item);

        // 领取信用：p0="1" 是「领取信用次数」+1；p0="0" 是「累计获得信用点」+gain
        com.hypergryph.arknights.core.function.MissionHelper.addProgressFiltered(userData, "ReceiveSocialPoint", "1", null, 1);
        com.hypergryph.arknights.core.function.MissionHelper.addProgressFiltered(userData, "ReceiveSocialPoint", "0", null, gain);
        String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(userData);

        JSONObject statusDelta = new JSONObject(true);
        statusDelta.put("socialPoint", socialPoint);
        // 官服抓包（parsed/007_11、parsed_1723/012_04）只回 {canReceive:0}；
        // 文档要求把重置后的四个字段完整回传，客户端对多余字段无副作用，这里按文档补齐。
        JSONObject yesterdayDelta = new JSONObject(true);
        yesterdayDelta.put("canReceive", 0);
        yesterdayDelta.put("first", 0);
        yesterdayDelta.put("assistAmount", 0);
        yesterdayDelta.put("comfortAmount", 0);

        JSONObject modified = new JSONObject(true);
        modified.put("status", statusDelta);
        JSONObject socialDelta = new JSONObject(true);
        socialDelta.put("yesterdayReward", yesterdayDelta);
        modified.put("social", socialDelta);

        // 实时重算任务并把 mission/openServerV3 增量带给客户端
        com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(userData, modified, missionSnap);
        JSONArray pmSocialPt = com.hypergryph.arknights.core.function.MedalHelper
                .syncAndPutDelta(userData, modified, null);
        userDao.setUserData(account.getUid(), userData);

        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        out.put("reward", rewardList);
        out.put("playerDataDelta", playerDataDelta);
        if (pmSocialPt != null && !pmSocialPt.isEmpty()) {
            out.put("pushMessage", pmSocialPt);
        }
        ArknightsApplication.LOGGER.info("[social] uid={} 领取信用 +{} → {}", account.getUid(), gain, socialPoint);
        return out;
    }

    private static JSONObject emptyDelta() {
        JSONObject delta = new JSONObject(true);
        delta.put("modified", new JSONObject(true));
        delta.put("deleted", new JSONObject(true));
        return delta;
    }

    /**
     * 取指定玩家的名片 + 好友状态（2.8.01 客户端名片页/搜索卡片会调）。
     * 请求体宽容解析：{@code uid} / {@code targetUid} / {@code friendUid} 均可。
     */
    @PostMapping("/getNameCardWithStatus")
    public JSONObject getNameCardWithStatus(@RequestHeader(value = "secret", required = false) String secret,
                                            @RequestBody(required = false) JSONObject jsonBody,
                                            HttpServletRequest request, HttpServletResponse response) {
        long targetUid = 0L;
        if (jsonBody != null) {
            targetUid = jsonBody.getLongValue("uid");
            if (targetUid <= 0) {
                targetUid = jsonBody.getLongValue("targetUid");
            }
            if (targetUid <= 0) {
                targetUid = jsonBody.getLongValue("friendUid");
            }
        }
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /social/getNameCardWithStatus uid=" + targetUid);
        JSONObject out = new JSONObject(true);
        if (targetUid <= 0) {
            out.put("result", 1);
            out.put("error", "uid 不能为空");
            return withEmptyDelta(out);
        }
        List<Account> mine = userDao.queryAccountBySecret(secret);
        if (mine.isEmpty()) {
            out.put("result", 2);
            out.put("error", "无法查询到此账户");
            return withEmptyDelta(out);
        }
        long myUid = mine.get(0).getUid();
        JSONObject profile = com.hypergryph.arknights.core.card.NameCardBuilder
                .buildFriendDetail(targetUid, true);
        if (profile == null) {
            out.put("result", 1);
            out.put("error", "目标玩家不存在: " + targetUid);
            return withEmptyDelta(out);
        }
        JSONObject friend = loadFriend(myUid);
        out.put("player", profile);
        out.put("friendStatus", wireFriendStatus(friend, targetUid));
        out.put("result", 0);
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", new JSONObject(true));
        playerDataDelta.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", playerDataDelta);
        return out;
    }

    /**
     * 设置要展示的蚀刻章（自定义布局 / 模板组）。
     * 请求体宽容解析：{@code type}（CUSTOM/TEMPLATE/EMPTY）+ {@code custom} / {@code template}。
     */
    @PostMapping("/setCardShowMedal")
    public JSONObject setCardShowMedal(@RequestHeader(value = "secret", required = false) String secret,
                                       @RequestBody(required = false) JSONObject jsonBody,
                                       HttpServletRequest request, HttpServletResponse response) {
        String type = jsonBody == null ? "EMPTY" : jsonBody.getString("type");
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /social/setCardShowMedal type=" + type);
        JSONObject out = new JSONObject(true);
        List<Account> mine = userDao.queryAccountBySecret(secret);
        if (mine.isEmpty()) {
            out.put("result", 2);
            out.put("error", "无法查询到此账户");
            return withEmptyDelta(out);
        }
        synchronized (ArknightsApplication.userLock(mine.get(0).getUid())) {
            // 账号锁 + 锁内重读
            mine = userDao.queryAccountBySecret(secret);
            if (mine.isEmpty()) {
                out.put("result", 2);
                out.put("error", "无法查询到此账户");
                return withEmptyDelta(out);
            }
            Account acc = mine.get(0);
            JSONObject userData = JSONObject.parseObject(acc.getUser());
            JSONObject social = userData.getJSONObject("social");
            if (social == null) {
                social = new JSONObject(true);
                userData.put("social", social);
            }
            JSONObject board = social.getJSONObject("medalBoard");
            if (board == null) {
                board = new JSONObject(true);
                social.put("medalBoard", board);
            }
            if (type == null) {
                type = "EMPTY";
            }
            board.put("type", type);
            if ("CUSTOM".equals(type)) {
                board.put("custom", jsonBody.get("custom"));
                board.put("template", null);
            } else if ("TEMPLATE".equals(type)) {
                board.put("template", jsonBody.get("template"));
                board.put("custom", null);
            } else {
                board.put("custom", null);
                board.put("template", null);
            }
            JSONObject modified = new JSONObject(true);
            JSONObject socialDelta = new JSONObject(true);
            socialDelta.put("medalBoard", board);
            modified.put("social", socialDelta);
            JSONArray pmBoard = com.hypergryph.arknights.core.function.MedalHelper
                    .syncAndPutDelta(userData, modified, null);
            userDao.setUserData(acc.getUid(), userData);
            out.put("result", 0);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            out.put("playerDataDelta", playerDataDelta);
            if (pmBoard != null && !pmBoard.isEmpty()) {
                out.put("pushMessage", pmBoard);
            }
            return out;
        }
    }

}
