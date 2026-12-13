package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.orderIdDao;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.Date;
import java.util.List;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.hypergryph.arknights.ArknightsApplication.*;
import static com.hypergryph.arknights.core.monthlycard.MonthlyCard.*;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;

@RestController
@RequestMapping({"/user"})
public class users {

    /** 官服 gamedata_const.json：1 颗至纯源石固定恢复 135 理智（自五周年扩容起不再随 maxAp 浮动） */
    private static final int ONE_DIAMOND_AP = 135;

    /** 官服 gamedata_const.json：理智达到该值后禁止碎石 */
    private static final int AP_BUY_THRESHOLD = 999;

    private static final Logger LOGGER = LogManager.getLogger();

    public users() {
    }

    @PostMapping(
            value = {"bindNickName"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject bindNickName(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/bindNickName");
        if (checkAccount(secret)) {
            String nickName = JsonBody.getString("nickName");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (nickName.length() > 8) {
                UserSyncData = new JSONObject(true);
                UserSyncData.put("result", 1);
                return UserSyncData;
            } else if (nickName.indexOf("/") != -1) {
                UserSyncData = new JSONObject(true);
                UserSyncData.put("result", 2);
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
                String nickNumber = String.format("%04d", userDao.queryNickName(nickName).size() + 1);
                UserSyncData.getJSONObject("status").put("nickNumber", nickNumber);
                UserSyncData.getJSONObject("status").put("uid", uid);
                UserSyncData.getJSONObject("status").put("nickName", nickName);
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                playerDataDelta.put("deleted", new JSONObject(true));
                JSONObject modified = new JSONObject(true);
                JSONObject status = new JSONObject(true);
                status.put("nickName", nickName);
                modified.put("status", status);
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/rebindNickName"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject reBindNickName(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/rebindNickName");
        if (checkAccount(secret)) {
            String nickName = JsonBody.getString("nickName");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) Accounts.get(0)).getUid();
            JSONObject UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
            UserSyncData.getJSONObject("status").put("nickName", nickName);
            UserSyncData.getJSONObject("inventory").put("renamingCard", UserSyncData.getJSONObject("inventory").getIntValue("renamingCard") - 1);
            userDao.setUserData(uid, UserSyncData);
            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject modified = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            JSONObject inventory = new JSONObject(true);
            inventory.put("renamingCard", UserSyncData.getJSONObject("inventory").getIntValue("renamingCard"));
            status.put("nickName", nickName);
            modified.put("status", status);
            modified.put("inventory", inventory);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/bindBirthday"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject bindBirthday(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/bindBirthday");
        if (checkAccount(secret)) {
            LOGGER.info(JsonBody);
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/exchangeDiamondShard"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject exchangeDiamondShard(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/exchangeDiamondShard");
        if (checkAccount(secret)) {
            int count = JsonBody.getIntValue("count");
            List<Account> seed = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) seed.get(0)).getUid();
            // 账号级锁 + 锁内重读：碎石换玉与抽卡并发时不会互相覆盖余额（old5/04）
            synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            JSONObject UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
            JSONObject result;
            if (count <= 0) {
                result = new JSONObject(true);
                result.put("result", 1);
                result.put("errMsg", "兑换数量非法");
                return result;
            }
            // 双端源石必须同步检查与扣减（任一边不足即拒绝，避免单边变负）
            if (!com.hypergryph.arknights.game.shop.spendDiamond(UserSyncData.getJSONObject("status"), count)) {
                result = new JSONObject(true);
                result.put("result", 1);
                result.put("errMsg", "剩余源石无法兑换合成玉");
                return result;
            } else {
                UserSyncData.getJSONObject("status").put("diamondShard", UserSyncData.getJSONObject("status").getIntValue("diamondShard") + count * 180);
                userDao.setUserData(uid, UserSyncData);
                result = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                playerDataDelta.put("deleted", new JSONObject(true));
                JSONObject modified = new JSONObject(true);
                JSONObject status = new JSONObject(true);
                status.put("androidDiamond", UserSyncData.getJSONObject("status").getIntValue("androidDiamond"));
                status.put("iosDiamond", UserSyncData.getJSONObject("status").getIntValue("iosDiamond"));
                status.put("diamondShard", UserSyncData.getJSONObject("status").getIntValue("diamondShard"));
                modified.put("status", status);
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
            }   // synchronized (userLock)
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/changeResume"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeResume(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/changeResume");
        if (checkAccount(secret)) {
            String resume = JsonBody.getString("resume");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) Accounts.get(0)).getUid();
            JSONObject UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
            UserSyncData.getJSONObject("status").put("resume", resume);
            userDao.setUserData(uid, UserSyncData);
            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject modified = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            status.put("resume", UserSyncData.getJSONObject("status").getString("resume"));
            modified.put("status", status);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/changeSecretary"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeSecretary(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/changeSecretary");
        if (checkAccount(secret)) {
            int charInstId = JsonBody.getIntValue("charInstId");
            String skinId = JsonBody.getString("skinId");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) Accounts.get(0)).getUid();
            JSONObject UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
            UserSyncData.getJSONObject("status").put("secretary", UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)).getString("charId"));
            UserSyncData.getJSONObject("status").put("secretarySkinId", skinId);
            userDao.setUserData(uid, UserSyncData);
            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject modified = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            status.put("secretary", UserSyncData.getJSONObject("status").getString("secretary"));
            status.put("secretarySkinId", UserSyncData.getJSONObject("status").getString("secretarySkinId"));
            modified.put("status", status);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/buyAp"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject buyAp(@RequestHeader(value = "secret", required = false)String secret,HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/buyAp");
        if (checkAccount(secret)) {
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
            int nowTime = (int) ((new Date()).getTime() / 1000L);
            // 先结算自然恢复（保留不足 6 分钟的余数），再石回满
            quest.settleNaturalAp(UserSyncData.getJSONObject("status"), nowTime);
            // 碎石换理智：次数上限 + 源石余额都必须校验（原先两者都没检查，
            // buyApRemainTimes 只是原值写回，等于无限碎石且源石可扣成负数）
            JSONObject apStatus = UserSyncData.getJSONObject("status");
            if (apStatus.getIntValue("buyApRemainTimes") <= 0) {
                JSONObject deny = new JSONObject(true);
                deny.put("result", 1);
                deny.put("error", "碎石次数已用完");
                return deny;
            }
            int curAp = apStatus.getIntValue("ap");
            if (curAp + ONE_DIAMOND_AP > AP_BUY_THRESHOLD) {
                JSONObject deny = new JSONObject(true);
                deny.put("result", 1);
                deny.put("error", "理智已达 " + curAp + "，超过 " + AP_BUY_THRESHOLD + " 后不能碎石恢复");
                return deny;
            }
            if (!com.hypergryph.arknights.game.shop.spendDiamond(apStatus, 1)) {
                JSONObject deny = new JSONObject(true);
                deny.put("result", 1);
                deny.put("error", "源石不足");
                return deny;
            }
            // 官服固定 +135（不是 + maxAp）
            apStatus.put("ap", curAp + ONE_DIAMOND_AP);
            apStatus.put("lastApAddTime", nowTime);
            apStatus.put("buyApRemainTimes", apStatus.getIntValue("buyApRemainTimes") - 1);
            userDao.setUserData(uid, UserSyncData);
            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject modified = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            status.put("androidDiamond", UserSyncData.getJSONObject("status").getIntValue("androidDiamond"));
            status.put("iosDiamond", UserSyncData.getJSONObject("status").getIntValue("iosDiamond"));
            status.put("ap", UserSyncData.getJSONObject("status").getIntValue("ap"));
            status.put("lastApAddTime", UserSyncData.getJSONObject("status").getIntValue("lastApAddTime"));
            status.put("buyApRemainTimes", UserSyncData.getJSONObject("status").getIntValue("buyApRemainTimes"));
            modified.put("status", status);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            return result;
        } else {
            createError(secret, response);
        }
        return null;
    }

    @PostMapping(
            value = {"/changeAvatar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeAvatar(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/changeAvatar");
        if (checkAccount(secret)) {
            String id = JsonBody.getString("id");
            String type = JsonBody.getString("type");
            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            Long uid = ((Account) Accounts.get(0)).getUid();
            JSONObject UserSyncData = JSONObject.parseObject(((Account) Accounts.get(0)).getUser());
            UserSyncData.getJSONObject("status").getJSONObject("avatar").put("id", id);
            UserSyncData.getJSONObject("status").getJSONObject("avatar").put("type", type);
            userDao.setUserData(uid, UserSyncData);
            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject modified = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            status.put("avatar", UserSyncData.getJSONObject("status").getJSONObject("avatar"));
            modified.put("status", status);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    /**
     * 把签到得到的蚀刻章原地合并进 user.medal.medals，保留玩家其它所有章。
     * （原实现用只含 3 个签到章的对象整体覆盖，等于每次签到清空全部蚀刻章）
     */
    static void mergeCheckInMedals(JSONObject userData, JSONObject medalCJ) {
        if (userData == null || medalCJ == null || medalCJ.isEmpty()) {
            return;
        }
        JSONObject medal = userData.getJSONObject("medal");
        if (medal == null) {
            medal = new JSONObject(true);
            userData.put("medal", medal);
        }
        JSONObject medals = medal.getJSONObject("medals");
        if (medals == null) {
            medals = new JSONObject(true);
            medal.put("medals", medals);
        }
        for (String key : medalCJ.keySet()) {
            medals.put(key, medalCJ.get(key));
        }
    }

    @PostMapping(
            value = {"/checkIn"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject checkIn(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] 签到 /user/checkIn");
        LOGGER.info("checkIn:" + JsonBody);
        if (checkAccount(secret)) {
            List<Account> accounts = userDao.queryAccountBySecret(secret);
            Account account = accounts.get(0);
            JSONObject result = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            JSONObject userData = JSONObject.parseObject(account.getUser());
            JSONObject checkInU = userData.getJSONObject("checkIn");
            int showCount = checkInU.getInteger("showCount");
            showCount = showCount + 1;
            JSONObject status = userData.getJSONObject("status");
            JSONObject medal = userData.getJSONObject("medal");
            JSONObject inventory = userData.getJSONObject("inventory");
            JSONArray checkInHistory = checkInU.getJSONArray("checkInHistory");
            int checkInRewardIndex = checkInU.getInteger("checkInRewardIndex");
            checkInRewardIndex = checkInRewardIndex + 1;
            JSONArray signInRewards = new JSONArray();
            String checkInGroupId = checkInU.getString("checkInGroupId");
            JSONArray checkInTable = checkIn.getJSONObject(checkInGroupId).getJSONArray("items");
            long ts = ArknightsApplication.getTimestamp();
            int n = checkInHistory.size() + 1;
            JSONObject nextRecord = null;
            if (checkInU != null && n >= 1 && n <= checkInTable.size()) {
                nextRecord = checkInTable.getJSONObject(n - 1);
            }
            if (nextRecord == null || nextRecord.getString("itemType") == null) {
                nextRecord = new JSONObject();
                nextRecord.put("itemId", "4001");
                nextRecord.put("itemType", "GOLD");
                nextRecord.put("count", 2000);
            }
            String itemType = nextRecord.getString("itemType");
            int type = checkCheckInItemType(itemType);
            checkInHistory.add(0);
            int medalC;
            JSONObject medalCJ = new JSONObject();
            userData.getJSONObject("status").put("lastCheckInTs", ts);
            if (showCount < 2001) {
                medalC = 1;
                JSONArray inner_1 = new JSONArray();
                JSONArray inner_2 = new JSONArray();
                JSONArray inner_3 = new JSONArray();
                inner_1.add(showCount);
                inner_2.add(showCount);
                inner_3.add(showCount);
                inner_1.add(360);
                inner_2.add(1000);
                inner_3.add(2000);
                JSONArray val1 = new JSONArray();
                JSONArray val2 = new JSONArray();
                JSONArray val3 = new JSONArray();
                val1.add(inner_1);
                val2.add(inner_2);
                val3.add(inner_3);
                JSONObject medal_player_login_01 = new JSONObject();
                JSONObject medal_player_login_02 = new JSONObject();
                JSONObject medal_player_login_03 = new JSONObject();
                medal_player_login_01.put("id", "medal_player_login_01");
                medal_player_login_01.put("val", val1);
                medal_player_login_01.put("fts", -1);
                medal_player_login_01.put("rts", -1);
                medal_player_login_02.put("id", "medal_player_login_02");
                medal_player_login_02.put("val", val2);
                medal_player_login_02.put("fts", -1);
                medal_player_login_02.put("rts", -1);
                medal_player_login_03.put("id", "medal_player_login_03");
                medal_player_login_03.put("val", val3);
                medal_player_login_03.put("fts", -1);
                medal_player_login_03.put("rts", -1);
                if (showCount < 360) {
                    medalCJ.put("medal_player_login_01", medal_player_login_01);
                    medalCJ.put("medal_player_login_02", medal_player_login_02);
                    medalCJ.put("medal_player_login_03", medal_player_login_03);
                } else if (showCount == 360) {
                    medal_player_login_01.put("id", "medal_player_login_01");
                    medal_player_login_01.put("val", val1);
                    medal_player_login_01.put("fts", ts);
                    medal_player_login_01.put("rts", -1);
                    medalCJ.put("medal_player_login_01", medal_player_login_01);
                    medalCJ.put("medal_player_login_02", medal_player_login_02);
                    medalCJ.put("medal_player_login_03", medal_player_login_03);
                } else if (showCount <= 999) {
                    medalCJ.put("medal_player_login_02", medal_player_login_02);
                    medalCJ.put("medal_player_login_03", medal_player_login_03);
                } else if (showCount == 1000) {
                    medal_player_login_02.put("id", "medal_player_login_02");
                    medal_player_login_02.put("val", val2);
                    medal_player_login_02.put("fts", ts);
                    medal_player_login_02.put("rts", -1);
                    medalCJ.put("medal_player_login_02", medal_player_login_02);
                    medalCJ.put("medal_player_login_03", medal_player_login_03);
                } else if (showCount <= 1999) {
                    medalCJ.put("medal_player_login_03", medal_player_login_03);
                } else {
                    medal_player_login_03.put("id", "medal_player_login_03");
                    medal_player_login_03.put("val", val3);
                    medal_player_login_03.put("fts", ts);
                    medal_player_login_03.put("rts", -1);
                    medalCJ.put("medal_player_login_03", medal_player_login_03);
                }
            } else {
                medalC = 0;
            }
            userData.getJSONObject("checkIn").put("canCheckIn", 0);
            userData.getJSONObject("checkIn").put("checkInHistory", checkInHistory);
            userData.getJSONObject("checkIn").put("showCount", showCount);
            userData.getJSONObject("checkIn").put("checkInRewardIndex", checkInRewardIndex);
            JSONObject changedStatus = new JSONObject();
            JSONObject changedSignIn = new JSONObject();
            changedSignIn.put("canCheckIn", 0);
            changedSignIn.put("checkInHistory", checkInHistory);
            changedSignIn.put("showCount", showCount + 1);
            String typeI = nextRecord.getString("itemType");
            String itemId = nextRecord.getString("itemId");
            int counts = Integer.parseInt(nextRecord.getString("count"));
            JSONObject item = new JSONObject();
            item.put("id", itemId);
            item.put("type", typeI);
            item.put("count", counts);
            signInRewards.add(item);

            JSONArray subscriptionRewards;
            JSONObject subStatusDelta = new JSONObject();
            JSONObject subInventoryDelta = new JSONObject();
            try {
                String statusBefore = status.toJSONString();
                String inventoryBefore = inventory == null ? "{}" : inventory.toJSONString();
                subscriptionRewards = grantDailyBonus(userData,
                                currentCardId());
                subStatusDelta = diff(statusBefore, status);
                subInventoryDelta = diff(inventoryBefore, inventory);
                if (!subStatusDelta.isEmpty()) {
                    for (String key : subStatusDelta.keySet()) {
                        changedStatus.put(key, subStatusDelta.get(key));
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[monthlycard] 签到发放月卡奖励失败: {}", e.toString());
                subscriptionRewards = new JSONArray();
            }

            result.put("signInRewards", signInRewards);
            result.put("subscriptionRewards", subscriptionRewards);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject modified = new JSONObject();
            modified.put("checkIn", changedSignIn);
            if (!subInventoryDelta.isEmpty()) {
                modified.put("inventory", subInventoryDelta);
            }
            if (!subStatusDelta.isEmpty()) {
                modified.put("status", subStatusDelta);
            }
            if (type == 1) {
                int count = Integer.parseInt(nextRecord.getString("count"));
                int money = status.getInteger("gold");
                int total = money + count;
                userData.getJSONObject("status").put("gold", total);
                changedStatus.put("gold", total);
                modified.put("status", changedStatus);
                if (medalC == 0) {
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                } else {
                    // 只把本次变化的签到章合并进原有 medals，不能整体覆盖
                    mergeCheckInMedals(userData, medalCJ);
                    JSONObject medalDelta = new JSONObject();
                    medalDelta.put("medals", medalCJ);      // 增量只带变化的章，单层结构
                    modified.put("medal", medalDelta);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    // mergeCheckInMedals 已写回 userData，这里不再覆盖
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                }
            } else if (type == 2) {
                JSONObject inventoryU = new JSONObject();
                if (inventory.getInteger(itemId) != null) {
                    int count = inventory.getInteger(itemId);
                    count = count + counts;
                    inventory.put(itemId, count);
                    userData.put("inventory", inventory);
                    inventoryU.put(itemId, count);
                } else {
                    inventory.put(itemId, counts);
                    userData.put("inventory", inventory);
                    inventoryU.put(itemId, counts);
                }
                modified.put("inventory", inventoryU);
                if (medalC == 0) {
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                } else {
                    mergeCheckInMedals(userData, medalCJ);
                    JSONObject medalDelta = new JSONObject();
                    medalDelta.put("medals", medalCJ);
                    modified.put("medal", medalDelta);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                }
            } else if (type == 3) {
                int solvedTKT = resolveTKT(typeI);
                if (solvedTKT == 1) {
                    int count = status.getInteger("instantFinishTicket");
                    count = count + counts;
                    status.put("instantFinishTicket", count);
                    userData.put("status", status);
                    changedStatus.put("instantFinishTicket", count);
                    modified.put("status", changedStatus);
                } else if (solvedTKT == 2) {
                    int count = status.getInteger("recruitLicense");
                    count = count + counts;
                    status.put("recruitLicense", count);
                    userData.put("status", status);
                    changedStatus.put("recruitLicense", count);
                } else if (solvedTKT == 3) {
                    int count = status.getInteger("gachaTicket");
                    count = count + counts;
                    status.put("gachaTicket", count);
                    userData.put("status", status);
                    changedStatus.put("gachaTicket", count);
                }
                if (medalC == 0) {
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                } else {
                    mergeCheckInMedals(userData, medalCJ);
                    JSONObject medalDelta = new JSONObject();
                    medalDelta.put("medals", medalCJ);
                    modified.put("medal", medalDelta);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                }
            } else if (type == 4) {
                int solvedSHD = resolveSHD(typeI);
                if (solvedSHD == 1) {
                    int count = status.getInteger("lggShard");
                    count = count + counts;
                    status.put("lggShard", count);
                    userData.put("status", status);
                    changedStatus.put("lggShard", count);
                    modified.put("status", changedStatus);
                } else if (solvedSHD == 2) {
                    int count = status.getInteger("hggShard");
                    count = count + counts;
                    status.put("hggShard", count);
                    userData.put("status", status);
                    changedStatus.put("hggShard", count);
                    modified.put("status", changedStatus);
                }
                if (medalC == 0) {
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                } else {
                    mergeCheckInMedals(userData, medalCJ);
                    JSONObject medalDelta = new JSONObject();
                    medalDelta.put("medals", medalCJ);
                    modified.put("medal", medalDelta);
                    playerDataDelta.put("modified", modified);
                    result.put("playerDataDelta", playerDataDelta);
                    userDao.setUserData(account.getUid(), userData);
                    return result;
                }
            }
        }
        else {
            createError(secret, response);
        }
        return new JSONObject();
    }

    private int resolveTKT(String TKT){
        return switch (TKT) {
            case "TKT_INST_FIN" -> 1;
            case "TKT_RECRUIT" -> 2;
            case "TKT_GACHA" -> 3;
            default -> -1;
        };
    }

    private int resolveSHD(String SHD){
        return switch (SHD) {
            case "LGG_SHD" -> 1;
            case "HGG_SHD" -> 2;
            default -> -1;
        };
    }

    /** config.json → pay.time 缺失 / 异常时的兜底轮询次数（与 game/pay.java 的 DEFAULT_REQUIRED_TIMES 一致）。 */
    private static final int DEFAULT_PAY_REQUIRED_TIMES = 3;

    /** 微信 AppId 模拟值：必须与 app/v1/config 下发的 wechatAppId 一致（app.java /app/v1/config）。 */
    private static final String MOCK_WECHAT_APP_ID = "wx0ae7fb63d830f7c1";

    /** PC 扫码支付占位二维码：安卓端不使用，仅保持 PC 收银台下发的扩展字段不变。 */
    private static final String MOCK_QR_CODE_URL = "https://www.bilibili.com/video/BV1GJ411x7h7?vd_source=20f25237f2fb61a571818a58c8769fc9";

    /** 模拟签名（不做任何校验，客户端不验签，仅满足 WeChatPayData.fromJson 必填字段）。 */
    private static final String MOCK_PAY_SIGN = "0cf6ed10808afa887cab5ab747e11e1e";

    /**
     * 判定"已支付"所需的轮询次数：config.json -> pay.time。
     *
     * <p>与 game/pay.java 的 requiredTimes() 同源；serverConfig / pay 节点缺失或非法时
     * 一律按 {@link #DEFAULT_PAY_REQUIRED_TIMES} 兜底，绝不 NPE。
     */
    private static int payRequiredTimes() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject payCfg = cfg == null ? null : cfg.getJSONObject("pay");
            int time = payCfg == null ? 0 : payCfg.getIntValue("time");
            return time > 0 ? time : DEFAULT_PAY_REQUIRED_TIMES;
        } catch (Exception e) {
            LOGGER.warn("[users][pay] 读取 pay.time 失败，按默认 {} 处理: {}", DEFAULT_PAY_REQUIRED_TIMES, e.toString());
            return DEFAULT_PAY_REQUIRED_TIMES;
        }
    }

    /**
     * 解析本次请求要操作的订单：优先按请求体 orderId 查单，其次解析 signParams.outOrderId
     * （建单接口），最后按 secret 回退到该账号最近一单（PC 旧客户端）。
     *
     * <p>全链路判空：任何一步查不到都返回 null，由调用方给出明确错误响应，
     * 绝不把 null 继续往下传去触发 NPE（收银台卡死 / 500 的直接原因之一）。
     */
    private JSONObject resolvePayOrder(String secret, JSONObject JsonBody) {
        String orderId = null;
        if (JsonBody != null) {
            orderId = JsonBody.getString("orderId");
            if (orderId == null || orderId.isEmpty()) {
                String signParams = JsonBody.getString("signParams");
                if (signParams != null && !signParams.isEmpty()) {
                    try {
                        JSONObject sign = JSONObject.parseObject(signParams);
                        if (sign != null) {
                            orderId = sign.getString("outOrderId");
                        }
                    } catch (Exception e) {
                        LOGGER.warn("[users][pay] signParams 解析失败，回退按 secret 查单: {}", e.toString());
                    }
                }
            }
        }
        if (orderId != null && !orderId.isEmpty()) {
            JSONObject order = orderIdDao.queryAllByOrderId(orderId);
            if (order != null) {
                // 归属校验：orderId 必须属于当前 secret；不匹配时回退到 secret 兜底，避免串单
                if (secret == null || secret.isEmpty() || secret.equals(order.getString("secret"))) {
                    return order;
                }
                LOGGER.warn("[users][pay] orderId {} 与当前 secret 不匹配，回退按 secret 查单", orderId);
            }
        }
        if (secret == null || secret.isEmpty()) {
            return null;
        }
        return orderIdDao.queryAllBySecret(secret);
    }

    /**
     * 安卓收银台订单就绪：把订单 times 直接推进到 >= requiredTimes。
     *
     * <p>安卓端 SDK 只调用一次 /pay/order/v1/state 就发货，不走 PC 的 3 次轮询；
     * 因此只在检测到安卓特征（alipayMethod 为 0/1，或带 wechatAppId）时预置，
     * PC 扫码（alipayMethod = 2）保持原有轮询体验不变。
     */
    private void markOrderReadyForAndroid(String orderId, int requiredTimes) {
        if (orderId == null || orderId.isEmpty() || requiredTimes <= 0) {
            return;
        }
        try {
            int times = orderIdDao.checkTimes(orderId);
            if (times >= requiredTimes) {
                return;
            }
            for (int i = times; i < requiredTimes; i++) {
                orderIdDao.updateTimes(orderId);
            }
            LOGGER.info("[users][pay] 安卓端订单 {} 预置就绪：times {} -> {}", orderId, times, requiredTimes);
        } catch (Exception e) {
            // 预置失败不影响下单响应：PC 轮询仍会推进，安卓端重试 /pay/order/v1/state 也可自愈
            LOGGER.warn("[users][pay] 安卓端订单 {} 预置就绪失败（不影响下单）: {}", orderId, e.toString());
        }
    }

    /** 安卓支付宝特征：extra.alipayMethod 存在且 != 2（0/1 = 安卓 App SDK；2 = PC 网页支付）。 */
    private boolean isAndroidAlipay(JSONObject JsonBody) {
        if (JsonBody == null) {
            return false;
        }
        JSONObject extra = JsonBody.getJSONObject("extra");
        if (extra == null || !extra.containsKey("alipayMethod")) {
            return false;
        }
        return extra.getIntValue("alipayMethod") != 2;
    }

    /** 安卓微信特征：请求体 extra 带 wechatAppId（PC 端不会下发该字段）。 */
    private boolean isAndroidWeChat(JSONObject JsonBody) {
        if (JsonBody == null) {
            return false;
        }
        JSONObject extra = JsonBody.getJSONObject("extra");
        if (extra == null) {
            return false;
        }
        String wechatAppId = extra.getString("wechatAppId");
        return wechatAppId != null && !wechatAppId.isEmpty();
    }

    /** 支付链路统一错误响应（status 非 0 但结构完整，收银台不会因为 500 卡死）。 */
    private JSONObject payError(String msg) {
        JSONObject result = new JSONObject(true);
        result.put("data", new JSONObject(true));
        result.put("msg", msg);
        result.put("status", 1);
        result.put("type", "A");
        return result;
    }

    @PostMapping(
            value = "/pay/order/v2/create/app_product",
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject createAppProduct(@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/pay/order/v2/create/app_product");
        LOGGER.info("createAppProduct:" + JsonBody);
        String secret = JsonBody == null ? null : JsonBody.getString("token");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        // 建单优先按请求体 orderId / signParams.outOrderId 查单，查不到再按 secret 兜底
        JSONObject order = resolvePayOrder(secret, JsonBody);
        if (order == null) {
            LOGGER.warn("[users][pay] createAppProduct 查不到订单，返回明确错误（不再 NPE 500）");
            return payError("订单不存在");
        }
        String orderId = order.getString("order_id");
        if (orderId == null || orderId.isEmpty()) {
            return payError("订单不存在");
        }
        JSONObject result = new JSONObject(true);
        JSONObject data = new JSONObject();
        JSONArray payment = new JSONArray();
        JSONObject alipay = new JSONObject();
        JSONObject wechat = new JSONObject();
        int price = order.getIntValue("price");
        String productName = order.getString("product_name");
        data.put("orderId", orderId);
        data.put("amount", price);
        data.put("productName", productName);
        alipay.put("key", "alipay");
        alipay.put("recommend", true);
        alipay.put("discount", false);
        wechat.put("key", "wechat");
        wechat.put("recommend", false);
        wechat.put("discount", false);
        payment.add(alipay);
        payment.add(wechat);
        data.put("payment", payment);
        data.put("displayMode", 0);
        result.put("data", data);
        result.put("msg", "ok");
        result.put("status", 0);
        result.put("type", "A");
        return result;
    }

    @PostMapping(
            value = "/pay/order/v2/create/app_product/alipay",
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject createBillByAlipay(@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/pay/order/v2/create/app_product/alipay");
        String secret = JsonBody == null ? null : JsonBody.getString("token");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        JSONObject order = resolvePayOrder(secret, JsonBody);
        if (order == null) {
            LOGGER.warn("[users][pay] alipay 查不到订单，返回明确错误（不再 NPE 500）");
            return payError("订单不存在");
        }
        String orderId = order.getString("order_id");
        if (orderId == null || orderId.isEmpty()) {
            return payError("订单不存在");
        }
        // data.extension 必须是 JSONObject（不是字符串、也不是 Map）：
        //   Android AliPayData.fromJson 需要 orderId / qs / returnUrl；
        //   HGSDKPagePayFragment.onPageStarted 检测 URL 含 "/pay/success" 即自动回调成功；
        //   PC 扫码收银台继续读 qrCodeUrl。
        JSONObject extension = new JSONObject();
        extension.put("orderId", orderId);
        extension.put("qs", "mock=/pay/success&out_trade_no=" + orderId);
        extension.put("returnUrl", "/pay/success");
        extension.put("qrCodeUrl", MOCK_QR_CODE_URL);
        // 安卓特征（alipayMethod 为 0/1）：预置订单就绪，单次 /pay/order/v1/state 即可发货
        if (isAndroidAlipay(JsonBody)) {
            markOrderReadyForAndroid(orderId, payRequiredTimes());
        }
        JSONObject result = new JSONObject(true);
        JSONObject data = new JSONObject();
        data.put("extension", extension);
        data.put("billOrderId", orderId);
        data.put("expireTime", 600);
        result.put("data", data);
        result.put("msg", "ok");
        result.put("status", 0);
        result.put("type", "A");
        return result;
    }

    @PostMapping(
            value = "/pay/order/v2/create/app_product/wechat",
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject createBillByWeChat(@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/pay/order/v2/create/app_product/wechat");
        String secret = JsonBody == null ? null : JsonBody.getString("token");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        JSONObject order = resolvePayOrder(secret, JsonBody);
        if (order == null) {
            LOGGER.warn("[users][pay] wechat 查不到订单，返回明确错误（不再 NPE 500）");
            return payError("订单不存在");
        }
        String orderId = order.getString("order_id");
        if (orderId == null || orderId.isEmpty()) {
            return payError("订单不存在");
        }
        // data.extension 必须是 JSONObject：补齐 WeChatPayData.fromJson 的 8 个必填字段
        // （orderId / appid / partnerid / prepayid / package / noncestr / timestamp / sign），
        // 同时保留 PC 扫码用的 qrCodeUrl。
        long timestamp = order.getLongValue("create_at");
        if (timestamp <= 0) {
            timestamp = System.currentTimeMillis() / 1000L;
        }
        JSONObject extension = new JSONObject();
        extension.put("orderId", orderId);
        extension.put("appid", MOCK_WECHAT_APP_ID);
        extension.put("partnerid", "1900000109");
        extension.put("prepayid", "wx" + orderId);
        extension.put("package", "Sign=WXPay");
        extension.put("noncestr", "mock" + orderId);
        extension.put("timestamp", String.valueOf(timestamp));
        extension.put("sign", MOCK_PAY_SIGN);
        extension.put("qrCodeUrl", MOCK_QR_CODE_URL);
        // 安卓微信特征（extra.wechatAppId）：同样预置订单就绪，避免安卓端单次 state 卡 times=0
        if (isAndroidWeChat(JsonBody)) {
            markOrderReadyForAndroid(orderId, payRequiredTimes());
        }
        JSONObject result = new JSONObject(true);
        JSONObject data = new JSONObject();
        data.put("extension", extension);
        data.put("billOrderId", orderId);
        data.put("expireTime", 600);
        result.put("data", data);
        result.put("msg", "ok");
        result.put("status", 0);
        result.put("type", "A");
        return result;
    }

    /**
     * 势力收集奖励（old6/01 新增，客户端路由 {@code /user/receiveTeamCollectionReward}，
     * IL2CPP dump：{@code Torappu.Network.ServiceCode::RECEIVE_TEAMCOLLECTION_REWARD}）。
     *
     * <p>数据来源：{@code handbook_info_table.teamMissionList}（13 条，形如
     * {@code {id, sort, powerId:"action4", item:{id,count,type:FURN}, favorPoint:400}}）：
     * 把玩家已拥有、且 {@code character_table[charId].teamId == powerId} 的干员信赖值求和，
     * ≥ {@code favorPoint} 即可领奖，领取后写 {@code collectionReward.team[rewardId] = 1}（幂等）。
     */
    @PostMapping(
            value = "/receiveTeamCollectionReward",
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject receiveTeamCollectionReward(@RequestHeader(value = "secret", required = false) String secret,
                                                  @RequestBody(required = false) JSONObject jsonBody,
                                                  HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        LOGGER.info("[/" + clientIp + "] /user/receiveTeamCollectionReward");
        if (!checkAccount(secret)) {
            return createError(secret, response);
        }
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }
        String onlyPowerId = jsonBody == null ? null : jsonBody.getString("powerId");
        if (onlyPowerId == null || onlyPowerId.isEmpty()) {
            onlyPowerId = jsonBody == null ? null : jsonBody.getString("teamId");
        }
        final String powerIdFilter = onlyPowerId;
        final Long uid = account.getUid();
        synchronized (ArknightsApplication.userLock(uid)) {
            List<Account> fresh = userDao.queryAccountBySecret(secret);
            if (fresh.size() != 1) {
                JSONObject result = new JSONObject(true);
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                return result;
            }
            JSONObject userData = JSONObject.parseObject(fresh.get(0).getUser());
            JSONObject collectionReward = userData.getJSONObject("collectionReward");
            if (collectionReward == null) {
                collectionReward = new JSONObject(true);
                userData.put("collectionReward", collectionReward);
            }
            JSONObject claimed = collectionReward.getJSONObject("team");
            if (claimed == null) {
                claimed = new JSONObject(true);
                collectionReward.put("team", claimed);
            }
            JSONObject missionList = ArknightsApplication.handbookInfoTable == null ? null
                    : ArknightsApplication.handbookInfoTable.getJSONObject("teamMissionList");
            if (missionList == null) {
                JSONObject result = new JSONObject(true);
                result.put("result", 0);
                result.put("rewards", new JSONArray());
                return result;
            }
            JSONObject troop = userData.getJSONObject("troop");
            JSONObject chars = troop == null ? null : troop.getJSONObject("chars");
            JSONObject charTable = ArknightsApplication.characterJson;
            java.util.Map<String, String> before = ArknightsApplication.snapshotNodes(userData,
                    new String[]{"inventory", "consumable", "status", "troop", "building", "skin",
                            "gallery", "background", "homeTheme", "avatar", "nameCardStyle",
                            "charRotation", "dexNav", "collectionReward"});
            JSONArray granted = new JSONArray();
            JSONObject teamDelta = new JSONObject(true);
            for (String rewardId : missionList.keySet()) {
                JSONObject mission = missionList.getJSONObject(rewardId);
                if (mission == null) {
                    continue;
                }
                String powerId = mission.getString("powerId");
                if (powerId == null) {
                    continue;
                }
                if (powerIdFilter != null && !powerIdFilter.isEmpty() && !powerIdFilter.equals(powerId)) {
                    continue;
                }
                if (claimed.getIntValue(rewardId) > 0) {
                    continue;
                }
                // 聚合该势力（teamId）下已拥有干员的信赖值
                int totalFavor = 0;
                if (chars != null) {
                    for (String instId : chars.keySet()) {
                        JSONObject c = chars.getJSONObject(instId);
                        if (c == null) {
                            continue;
                        }
                        String charId = c.getString("charId");
                        JSONObject charDef = charTable == null ? null : charTable.getJSONObject(charId);
                        if (charDef == null || !powerId.equals(charDef.getString("teamId"))) {
                            continue;
                        }
                        totalFavor += c.getIntValue("favorPoint");
                    }
                }
                int need = mission.getIntValue("favorPoint");
                if (totalFavor < need) {
                    continue;
                }
                JSONObject item = mission.getJSONObject("item");
                JSONArray rewards = new JSONArray();
                if (item != null) {
                    rewards.add(item);
                }
                JSONArray got = ArknightsApplication.grantRewardList(userData, uid, rewards);
                for (int i = 0; i < got.size(); i++) {
                    granted.add(got.get(i));
                }
                claimed.put(rewardId, 1);
                teamDelta.put(rewardId, 1);
                LOGGER.info("[users] 势力收集奖励 {}（{}，信赖 {}/{}）已领取",
                        rewardId, powerId, totalFavor, need);
            }
            JSONObject modified;
            if (granted.isEmpty()) {
                modified = new JSONObject(true);
            } else {
                com.hypergryph.arknights.core.work.processArray.updateCharNumMedals(userData);
                modified = ArknightsApplication.diffNodes(userData, before,
                        new String[]{"inventory", "consumable", "status", "troop", "building", "skin",
                                "gallery", "background", "homeTheme", "avatar", "nameCardStyle",
                                "charRotation", "dexNav", "collectionReward"});
            }
            JSONObject collectionDelta = new JSONObject(true);
            collectionDelta.put("team", teamDelta);
            modified.put("collectionReward", collectionDelta);
            userDao.setUserData(uid, userData);
            JSONObject playerDataDelta = new JSONObject(true);
            playerDataDelta.put("modified", modified);
            playerDataDelta.put("deleted", new JSONObject(true));
            JSONObject result = new JSONObject(true);
            result.put("result", 0);
            result.put("rewards", granted);
            result.put("playerDataDelta", playerDataDelta);
            return result;
        }
    }
}

