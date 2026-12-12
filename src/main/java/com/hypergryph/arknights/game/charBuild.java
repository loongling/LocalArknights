package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.decrypt.Utils;
import com.hypergryph.arknights.core.pojo.Account;

import java.awt.image.AreaAveragingScaleFilter;
import java.text.DecimalFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

import static com.hypergryph.arknights.ArknightsApplication.getCharRarity;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.checkAccount.createError;

@RestController
@RequestMapping({"/charBuild"})
public class charBuild {
    public charBuild() {
    }

    @PostMapping(
            value = {"/upgradeChar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject UpgradeChar(@RequestHeader(value = "secret", required = false)String secret, @RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/upgradeChar");
        ArknightsApplication.LOGGER.info("UC:" + JsonBody);
        int charInstId = JsonBody.getIntValue("charInstId");
        JSONArray expMats = JsonBody.getJSONArray("expMats");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (checkAccount(secret)) {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
            // 任务快照：方法末尾 syncAndPutDelta 用它与操作后状态比对
            String missionSnap = com.hypergryph.arknights.core.function.MissionHelper.snapshotMission(UserSyncData);
            JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
            String charid = chars.getString("charId");
            int evolvePhase = chars.getIntValue("evolvePhase");
            int level = chars.getIntValue("level");
            int exp = chars.getIntValue("exp");
            JSONObject inventory = new JSONObject(true);
            int AddExp = 0;

            int rarity;
            String itemid;
            for(rarity = 0; rarity < expMats.size(); ++rarity) {
                itemid = expMats.getJSONObject(rarity).getString("id");
                int count = expMats.getJSONObject(rarity).getInteger("count");
                if (itemid.equals("2001")) {
                    AddExp += 200 * count;
                } else if (itemid.equals("2002")) {
                    AddExp += 400 * count;
                } else if (itemid.equals("2003")) {
                    AddExp += 1000 * count;
                } else if (itemid.equals("2004")) {
                    AddExp += 2000 * count;
                }

                UserSyncData.getJSONObject("inventory").put(itemid, UserSyncData.getJSONObject("inventory").getIntValue(itemid) - count);
                inventory.put(itemid, UserSyncData.getJSONObject("inventory").getIntValue(itemid));
            }

            rarity =  getCharRarity(charid);
            itemid = "[0,100,117,134,151,168,185,202,219,236,253,270,287,304,321,338,355,372,389,406,423,440,457,474,491,508,525,542,559,574,589,605,621,637,653,669,685,701,716,724,739,749,759,770,783,804,820,836,852,888,-1]";
            String e_0_cost = "[0,30,36,43,50,57,65,73,81,90,99,108,118,128,138,149,160,182,206,231,258,286,315,346,378,411,446,482,520,557,595,635,677,720,764,809,856,904,952,992,1042,1086,1131,1178,1229,1294,1353,1413,1474,1572,-1]";
            String evolve_1 = "[0,120,172,224,276,328,380,432,484,536,588,640,692,744,796,848,900,952,1004,1056,1108,1160,1212,1264,1316,1368,1420,1472,1524,1576,1628,1706,1784,1862,1940,2018,2096,2174,2252,2330,2408,2584,2760,2936,3112,3288,3464,3640,3816,3992,4168,4344,4520,4696,4890,5326,6019,6312,6505,6838,7391,7657,7823,8089,8355,8621,8887,9153,9419,9605,9951,10448,10945,11442,11939,12436,12933,13430,13927,14549,-1]";
            String e_1_cost = "[0,48,71,95,120,146,173,201,231,262,293,326,361,396,432,470,508,548,589,631,675,719,765,811,859,908,958,1010,1062,1116,1171,1245,1322,1400,1480,1562,1645,1731,1817,1906,1996,2171,2349,2531,2717,2907,3100,3298,3499,3705,3914,4127,4344,4565,4807,5294,6049,6413,6681,7098,7753,8116,8378,8752,9132,9518,9909,10306,10709,11027,11533,12224,12926,13639,14363,15097,15843,16599,17367,18303,-1]";
            String evolve_2 = "[0,191,303,415,527,639,751,863,975,1087,1199,1311,1423,1535,1647,1759,1871,1983,2095,2207,2319,2431,2543,2655,2767,2879,2991,3103,3215,3327,3439,3602,3765,3928,4091,4254,4417,4580,4743,4906,5069,5232,5395,5558,5721,5884,6047,6210,6373,6536,6699,6902,7105,7308,7511,7714,7917,8120,8323,8526,8729,9163,9597,10031,10465,10899,11333,11767,12201,12729,13069,13747,14425,15103,15781,16459,17137,17815,18493,19171,19849,21105,22361,23617,24873,26129,27385,28641,29897,31143,-1]";
            String e_2_cost = "[0,76,124,173,225,279,334,392,451,513,577,642,710,780,851,925,1001,1079,1159,1240,1324,1410,1498,1588,1680,1773,1869,1967,2067,2169,2273,2413,2556,2702,2851,3003,3158,3316,3477,3640,3807,3976,4149,4324,4502,4684,4868,5055,5245,5438,5634,5867,6103,6343,6587,6835,7086,7340,7599,7861,8127,8613,9108,9610,10120,10637,11163,11696,12238,12882,13343,14159,14988,15828,16681,17545,18422,19311,20213,21126,22092,23722,25380,27065,28778,30519,32287,34083,35906,37745,-1]";
            JSONArray characterExpMap = new JSONArray();
            JSONArray characterUpgradeCostMap = new JSONArray();
            int List = 0;
            int lv = 0;
            int ep = 0;
            if (evolvePhase == 0) {
                characterExpMap = JSONArray.parseArray(itemid);
                characterUpgradeCostMap = JSONArray.parseArray(e_0_cost);
            } else if (evolvePhase == 1) {
                characterExpMap = JSONArray.parseArray(evolve_1);
                characterUpgradeCostMap = JSONArray.parseArray(e_1_cost);
            } else if (evolvePhase == 2) {
                characterExpMap = JSONArray.parseArray(evolve_2);
                characterUpgradeCostMap = JSONArray.parseArray(e_2_cost);
            }

            int levelexp;
            int AddedExp;
            int i;
            if (rarity == 5) {
                levelexp = 0;

                for(AddedExp = 0; AddedExp < characterExpMap.size(); ++AddedExp) {
                    List += characterExpMap.getIntValue(AddedExp);
                    if (level == AddedExp + 1) {
                        levelexp = List;
                        break;
                    }
                }

                List = 0;
                AddedExp = levelexp + exp + AddExp;

                for(i = 0; i < characterExpMap.size(); ++i) {
                    List += characterExpMap.getIntValue(i);
                    if (AddedExp < List) {
                        lv = i;
                        ep = characterExpMap.getIntValue(i) - (List - AddedExp);
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }

                    if (evolvePhase == 0) {
                        if (AddedExp >= 24400) {
                            lv = 50;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 1) {
                        if (AddedExp >= 337000) {
                            lv = 80;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 2 && AddedExp >= 750000) {
                        lv = 90;
                        ep = 0;
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }
                }
            } else if (rarity == 4) {
                levelexp = 0;

                for(AddedExp = 0; AddedExp < characterExpMap.size(); ++AddedExp) {
                    List += characterExpMap.getIntValue(AddedExp);
                    if (level == AddedExp + 1) {
                        levelexp = List;
                        break;
                    }
                }

                List = 0;
                AddedExp = levelexp + exp + AddExp;

                for(i = 0; i < characterExpMap.size(); ++i) {
                    List += characterExpMap.getIntValue(i);
                    if (AddedExp < List) {
                        lv = i;
                        ep = characterExpMap.getIntValue(i) - (List - AddedExp);
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }

                    if (evolvePhase == 0) {
                        if (AddedExp >= 24400) {
                            lv = 50;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 1) {
                        if (AddedExp >= 215000) {
                            lv = 70;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 2 && AddedExp >= 495000) {
                        lv = 80;
                        ep = 0;
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }
                }
            } else if (rarity == 3) {
                levelexp = 0;

                for(AddedExp = 0; AddedExp < characterExpMap.size(); ++AddedExp) {
                    List += characterExpMap.getIntValue(AddedExp);
                    if (level == AddedExp + 1) {
                        levelexp = List;
                        break;
                    }
                }

                List = 0;
                AddedExp = levelexp + exp + AddExp;

                for(i = 0; i < characterExpMap.size(); ++i) {
                    List += characterExpMap.getIntValue(i);
                    if (AddedExp < List) {
                        lv = i;
                        ep = characterExpMap.getIntValue(i) - (List - AddedExp);
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }

                    if (evolvePhase == 0) {
                        if (AddedExp >= 20200) {
                            lv = 45;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 1) {
                        if (AddedExp >= 130000) {
                            lv = 60;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 2 && AddedExp >= 333800) {
                        lv = 70;
                        ep = 0;
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }
                }
            } else if (rarity == 2) {
                levelexp = 0;

                for(AddedExp = 0; AddedExp < characterExpMap.size(); ++AddedExp) {
                    List += characterExpMap.getIntValue(AddedExp);
                    if (level == AddedExp + 1) {
                        levelexp = List;
                        break;
                    }
                }

                List = 0;
                AddedExp = levelexp + exp + AddExp;

                for(i = 0; i < characterExpMap.size(); ++i) {
                    List += characterExpMap.getIntValue(i);
                    if (AddedExp < List) {
                        lv = i;
                        ep = characterExpMap.getIntValue(i) - (List - AddedExp);
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }

                    if (evolvePhase == 0) {
                        if (AddedExp >= 16400) {
                            lv = 40;
                            ep = 0;
                            chars.put("level", lv);
                            chars.put("exp", ep);
                            break;
                        }
                    } else if (evolvePhase == 1 && AddedExp >= 99000) {
                        lv = 55;
                        ep = 0;
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }
                }
            } else if (rarity == 1) {
                levelexp = 0;

                for(AddedExp = 0; AddedExp < characterExpMap.size(); ++AddedExp) {
                    List += characterExpMap.getIntValue(AddedExp);
                    if (level == AddedExp + 1) {
                        levelexp = List;
                        break;
                    }
                }

                List = 0;
                AddedExp = levelexp + exp + AddExp;

                for(i = 0; i < characterExpMap.size(); ++i) {
                    List += characterExpMap.getIntValue(i);
                    if (AddedExp < List) {
                        lv = i;
                        ep = characterExpMap.getIntValue(i) - (List - AddedExp);
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }

                    if (evolvePhase == 0 && AddedExp >= 9800) {
                        lv = 30;
                        ep = 0;
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }
                }
            } else if (rarity == 0) {
                levelexp = 0;

                for(AddedExp = 0; AddedExp < characterExpMap.size(); ++AddedExp) {
                    List += characterExpMap.getIntValue(AddedExp);
                    if (level == AddedExp + 1) {
                        levelexp = List;
                        break;
                    }
                }

                List = 0;
                AddedExp = levelexp + exp + AddExp;

                for(i = 0; i < characterExpMap.size(); ++i) {
                    List += characterExpMap.getIntValue(i);
                    if (AddedExp < List) {
                        lv = i;
                        ep = characterExpMap.getIntValue(i) - (List - AddedExp);
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }

                    if (evolvePhase == 0 && AddedExp >= 9800) {
                        lv = 30;
                        ep = 0;
                        chars.put("level", lv);
                        chars.put("exp", ep);
                        break;
                    }
                }
            }

            levelexp = 0;
            AddedExp = Math.round(Float.parseFloat((new DecimalFormat("0.00")).format((double)((float)characterUpgradeCostMap.getIntValue(level) * (float)exp / (float)characterExpMap.getIntValue(level)))));

            for(i = 0; i < level; ++i) {
                levelexp += characterUpgradeCostMap.getIntValue(i);
            }

            i = 0;
            int addExpCost = Math.round(Float.parseFloat((new DecimalFormat("0.00")).format((double)((float)characterUpgradeCostMap.getIntValue(chars.getIntValue("level")) * (float)chars.getIntValue("exp") / (float)characterExpMap.getIntValue(chars.getIntValue("level"))))));

            int UpgradeCost;
            for(UpgradeCost = 0; UpgradeCost < chars.getIntValue("level"); ++UpgradeCost) {
                i += characterUpgradeCostMap.getIntValue(UpgradeCost);
            }

            UpgradeCost = i + addExpCost - (levelexp + AddedExp);
            UserSyncData.getJSONObject("status").put("gold", UserSyncData.getJSONObject("status").getIntValue("gold") - UpgradeCost);
        com.hypergryph.arknights.core.function.MissionHelper.addProgress(UserSyncData, "UpgradeChar", 1);
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
            userDao.setUserData(uid, UserSyncData);
            JSONObject result = new JSONObject(true);
            JSONObject modified = new JSONObject(true);
            JSONObject playerDataDelta = new JSONObject(true);
            JSONObject troop = new JSONObject(true);
            JSONObject charss = new JSONObject(true);
            JSONObject chars_id = new JSONObject(true);
            JSONObject status = new JSONObject(true);
            status.put("gold", UserSyncData.getJSONObject("status").getIntValue("gold"));
            chars_id.put("exp", ep);
            chars_id.put("level", lv);
            chars_id.put("favorPoint", chars.getIntValue("favorPoint"));
            charss.put(String.valueOf(charInstId), chars_id);
            troop.put("chars", charss);
            modified.put("troop", troop);
            modified.put("status", status);
            modified.put("inventory", inventory);
            playerDataDelta.put("deleted", new JSONObject(true));
            // 实时重算任务并把 mission/openServerV3 增量带给客户端
            com.hypergryph.arknights.core.function.MissionHelper.syncAndPutDelta(UserSyncData, modified, missionSnap);
            playerDataDelta.put("modified", modified);
            result.put("playerDataDelta", playerDataDelta);
            result.put("result", 0);
            return result;
        }
        else {
            createError(secret, response);
        }
        return null;
    }

    /** 技能可达到的最高等级：基础 1 级 + allSkillLvlup 档数 */
    static int maxSkillLevel(JSONArray allSkillLvlup) {
        return 1 + (allSkillLvlup == null ? 0 : allSkillLvlup.size());
    }

    /** 只能一级一级升，且不能超过上限 */
    static boolean canUpgradeSkill(int currentLevel, int targetLevel, JSONArray allSkillLvlup) {
        return targetLevel == currentLevel + 1 && targetLevel <= maxSkillLevel(allSkillLvlup);
    }

    /**
     * 取该干员「当前生效」的技能专精消耗表：升变阿米娅等带 currentTmpl 的干员
     * 要读模板节点（processArray.activeCharData），没有模板数据时回退到原始定义。
     */
    static JSONArray skillLvlupTable(JSONObject tchar, String charId) {
        JSONObject active = com.hypergryph.arknights.core.work.processArray.activeCharData(tchar);
        JSONArray fromTmpl = active == null ? null : active.getJSONArray("allSkillLvlup");
        if (fromTmpl != null && !fromTmpl.isEmpty()) {
            return fromTmpl;
        }
        JSONObject cfg = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        return cfg == null ? null : cfg.getJSONArray("allSkillLvlup");
    }

    @PostMapping(
            value = {"/upgradeSkill"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject UpgradeSkill(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 技能升级/charBuild/upgradeSkill");
        int charInstId = JsonBody.getIntValue("charInstId");
        int targetLevel = JsonBody.getIntValue("targetLevel");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject inventory = new JSONObject(true);
                JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
                String charid = chars.getString("charId");
                // 升变阿米娅等带 currentTmpl 的干员要读模板的专精消耗表
                JSONArray allSkillLvlup = skillLvlupTable(chars, charid);
                int currentSkillLevel = chars.getIntValue("mainSkillLvl");
                if (currentSkillLevel <= 0) {
                    currentSkillLevel = 1;
                }
                if (!canUpgradeSkill(currentSkillLevel, targetLevel, allSkillLvlup)) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "技能专精只能逐级提升，当前 " + currentSkillLevel
                            + " → 目标 " + targetLevel + "，上限 " + maxSkillLevel(allSkillLvlup));
                    return bad;
                }
                JSONArray costList = allSkillLvlup.getJSONObject(targetLevel - 2).getJSONArray("lvlUpCost");
                // 先整体校验材料，避免扣一半就报错
                if (costList != null) {
                    JSONObject inv = UserSyncData.getJSONObject("inventory");
                    for (int l = 0; l < costList.size(); l++) {
                        String itemid = costList.getJSONObject(l).getString("id");
                        int need = costList.getJSONObject(l).getIntValue("count");
                        if (inv.getIntValue(itemid) < need) {
                            JSONObject bad = new JSONObject(true);
                            bad.put("result", 1);
                            bad.put("error", "材料不足: " + itemid + " 需要 " + need
                                    + " 现有 " + inv.getIntValue(itemid));
                            return bad;
                        }
                    }
                    for (int l = 0; l < costList.size(); l++) {
                        String itemid = costList.getJSONObject(l).getString("id");
                        int count = costList.getJSONObject(l).getIntValue("count");
                        inv.put(itemid, inv.getIntValue(itemid) - count);
                        inventory.put(itemid, inv.getIntValue(itemid));
                    }
                }

                UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)).put("mainSkillLvl", targetLevel);
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject charss = new JSONObject(true);
                JSONObject chars_id = new JSONObject(true);
                chars_id.put("mainSkillLvl", targetLevel);
                charss.put(String.valueOf(charInstId), chars_id);
                troop.put("chars", charss);
                modified.put("troop", troop);
                modified.put("inventory", inventory);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/setDefaultSkill"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject SetDefaultSkill(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] 设置技能 /charBuild/setDefaultSkill");
        int charInstId = JsonBody.getIntValue("charInstId");
        int defaultSkillIndex = JsonBody.getInteger("defaultSkillIndex");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject defSkillChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                        .getJSONObject(String.valueOf(charInstId));
                // 每个模板各自记 defaultSkillIndex（官方实测：术师 2 / 近卫 1 / 医疗 1）
                com.hypergryph.arknights.core.work.processArray
                        .activeCharData(defSkillChar).put("defaultSkillIndex", defaultSkillIndex);
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
                userDao.setUserData(uid, UserSyncData);
                // 官方只回 {defaultSkillIndex}
                JSONObject dsiDelta = new JSONObject(true);
                if (defSkillChar.getJSONObject("tmpl") != null) {
                    dsiDelta.put("tmpl", defSkillChar.getJSONObject("tmpl"));
                } else {
                    dsiDelta.put("defaultSkillIndex", defaultSkillIndex);
                }
                JSONObject result = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject chars = new JSONObject(true);
                chars.put(String.valueOf(charInstId), dsiDelta);
                troop.put("chars", chars);
                modified.put("troop", troop);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/boostPotential"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject BoostPotential(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "]  /charBuild/boostPotential");
        int charInstId = JsonBody.getIntValue("charInstId");
        int targetRank = JsonBody.getInteger("targetRank");
        String itemId = JsonBody.getString("itemId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject bpChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                        .getJSONObject(String.valueOf(charInstId));
                if (bpChar == null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "没有这个干员: " + charInstId);
                    return bad;
                }
                // 活动潜能只能给指定干员用
                String owner = potentialOwnerOf(itemId);
                String bpCharId = bpChar.getString("charId");
                if (owner != null && bpCharId != null && !owner.equals(bpCharId)) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "该潜能道具只能用于 " + owner + "，不能用于 " + bpCharId);
                    ArknightsApplication.LOGGER.info("[charBuild] boostPotential 拒绝：{} 属于 {}，目标 {}",
                            itemId, owner, bpCharId);
                    return bad;
                }
                // 持有数量（缺物品时原来会把背包扣成负数）
                int bpNeed = potentialCostOf(itemId);
                int bpHave = UserSyncData.getJSONObject("inventory").getIntValue(itemId);
                if (bpHave < bpNeed) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "潜能道具不足: " + itemId + " 需要 " + bpNeed + "，只有 " + bpHave);
                    return bad;
                }
                // 不能跳级
                int bpCurRank = bpChar.getIntValue("potentialRank");
                if (targetRank != bpCurRank + 1) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "潜能等级不连续：当前 " + bpCurRank + "，请求 " + targetRank);
                    return bad;
                }
                UserSyncData.getJSONObject("inventory").put(itemId, bpHave - bpNeed);

                bpChar.put("potentialRank", targetRank);
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject inventory = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject chars = new JSONObject(true);
                JSONObject charid = new JSONObject(true);
                charid.put("potentialRank", targetRank);
                chars.put(String.valueOf(charInstId), charid);
                troop.put("chars", chars);
                inventory.put(itemId, UserSyncData.getJSONObject("inventory").getIntValue(itemId));
                modified.put("inventory", inventory);
                modified.put("troop", troop);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                result.put("result", 1);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/evolveChar"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject EvolveChar(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/evolveChar");
        int charInstId = JsonBody.getIntValue("charInstId");
        int destEvolvePhase = JsonBody.getIntValue("destEvolvePhase");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
                JSONObject inventory = new JSONObject(true);
                String charid = chars.getString("charId");
                int rarity = getCharRarity(charid);
                JSONArray phases = ArknightsApplication.characterJson.getJSONObject(String.valueOf(charid)).getJSONArray("phases");
                JSONArray skills = ArknightsApplication.characterJson.getJSONObject(String.valueOf(charid)).getJSONArray("skills");

                // 精二/精一都得真实存在（12F 这种只有 E0 的干员，phase 表长度就是 1）
                if (destEvolvePhase < 0 || destEvolvePhase >= phases.size()) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", charid + " 没有精" + destEvolvePhase + "（最多精" + (phases.size() - 1) + "）");
                    return bad;
                }

                int gold;
                int i;
                for(gold = 0; gold < phases.size(); ++gold) {
                    if (destEvolvePhase == gold) {
                        JSONArray evolveCost = phases.getJSONObject(gold).getJSONArray("evolveCost");

                        for(int l = 0; l < evolveCost.size(); ++l) {
                            String itemid = evolveCost.getJSONObject(l).getString("id");
                            i = evolveCost.getJSONObject(l).getIntValue("count");
                            UserSyncData.getJSONObject("inventory").put(itemid, UserSyncData.getJSONObject("inventory").getIntValue(itemid) - i);
                            inventory.put(itemid, UserSyncData.getJSONObject("inventory").getIntValue(itemid));
                        }
                    }
                }

                gold = UserSyncData.getJSONObject("status").getIntValue("gold");
                JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
                String charId = tchar.getString("charId");
                String skinAtStart = com.hypergryph.arknights.core.work.processArray.getSkin(tchar);
                if (destEvolvePhase == 1) {
                    if (rarity == 2) {
                        gold -= 10000;
                    } else if (rarity == 3) {
                        gold -= 15000;
                    } else if (rarity == 4) {
                        gold -= 20000;
                    } else if (rarity == 5) {
                        gold -= 30000;
                    }

                    // 精一默认皮肤：按 skin_table.buildinEvolveMap 选（只有阿米娅有 #1+，其余仍是 #1）
                    com.hypergryph.arknights.core.work.processArray.applyEvolveSkin(tchar, charId, 1);

                    // 按 skillId 去静态表查 phase；模板干员的基节点 skills 是空的，要连模板一起解锁
                    com.hypergryph.arknights.core.work.processArray
                            .unlockSkillsForPhase(tchar, charId, 1);
                } else if (destEvolvePhase == 2) {
                    if (rarity == 3) {
                        gold -= 60000;
                    } else if (rarity == 4) {
                        gold -= 120000;
                    } else if (rarity == 5) {
                        gold -= 180000;
                    }

                    // 精二默认皮肤：同样按 skin_table 选（没有 #2 的干员保持 #1，避免立绘丢失）
                    com.hypergryph.arknights.core.work.processArray.applyEvolveSkin(tchar, charId, 2);

                    com.hypergryph.arknights.core.work.processArray
                            .unlockSkillsForPhase(tchar, charId, 2);

                    // 精二后模组槽变成可见：官方 300 个干员实测 hide = (evolvePhase>=2 ? 0 : 1)
                    com.hypergryph.arknights.core.work.processArray.setEquipHidden(tchar, false);
                    // 客户端 haveAvailEquip 需要 currentEquip 非空；为空时选配置里的基础模组
                    // （只影响「模组系统入口」，不动具体模组的解锁条件）
                    if (com.hypergryph.arknights.core.work.processArray
                            .ensureDefaultCurrentEquip(tchar, charId, 2)) {
                        ArknightsApplication.LOGGER.info("[charBuild] {} 精二补默认基础模组 currentEquip", charId);
                    }
                }

                boolean skinChanged = !java.util.Objects.equals(
                        skinAtStart, com.hypergryph.arknights.core.work.processArray.getSkin(tchar));
                UserSyncData.getJSONObject("status").put("gold", gold);
                tchar.put("evolvePhase", destEvolvePhase);
                tchar.put("level", 1);
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject status = new JSONObject(true);
                status.put("gold", gold);
                JSONObject charss = new JSONObject(true);
                JSONObject evolveDelta;
                // 始终回传完整干员数据：否则「服装没变」时漏传 skills/equips，客户端技能与装备不刷新
                evolveDelta = tchar;
                charss.put(String.valueOf(charInstId), evolveDelta);
                troop.put("chars", charss);
                modified.put("troop", troop);
                modified.put("inventory", inventory);
                modified.put("status", status);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }


    /** 特训券星级：VOUCHER_ELITE_II_6 / VOUCHER_LEVELMAX_5 … → 6 / 5；非券或解析失败 -1 */
    static int voucherRarity(String itemType) {
        if (itemType == null) {
            return -1;
        }
        int i = itemType.lastIndexOf('_');
        if (i < 0 || i + 1 >= itemType.length()) {
            return -1;
        }
        try {
            return Integer.parseInt(itemType.substring(i + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 精二直升券使用后应达到的精英阶段：至少精英二，封顶该干员的最高阶段 */
    static int destPhaseForEliteVoucher(int curPhase, int maxPhase) {
        int cap = Math.max(0, maxPhase);
        return Math.min(cap, 2);
    }

    /** 查 itemId 的 itemType（item_table 缺失时返回 null） */
    private static String itemTypeOf(String itemId) {
        if (itemId == null || ArknightsApplication.itemTable == null) {
            return null;
        }
        JSONObject meta = ArknightsApplication.itemTable.getJSONObject(itemId);
        return meta == null ? null : meta.getString("itemType");
    }

    /** 校验特训券：类型前缀 + 星级必须匹配干员 */
    private static String checkTrainingVoucher(String itemId, String needPrefix, JSONObject tchar) {
        String itemType = itemTypeOf(itemId);
        if (itemType == null || !itemType.startsWith(needPrefix)) {
            return "道具类型不对（需要 " + needPrefix + "*）：" + itemId + " -> " + itemType;
        }
        int voucherRarity = voucherRarity(itemType);
        String charId = tchar.getString("charId");
        JSONObject cfg = ArknightsApplication.characterJson == null ? null
                : ArknightsApplication.characterJson.getJSONObject(charId);
        int charRarity = 0;
        if (cfg != null) {
            String r = cfg.getString("rarity");
            int idx = r == null ? -1 : r.lastIndexOf('_');
            if (idx > 0) {
                try {
                    charRarity = Integer.parseInt(r.substring(idx + 1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (voucherRarity > 0 && charRarity > 0 && voucherRarity != charRarity) {
            return "券星级与干员不符：券 " + voucherRarity + "★ / 干员 " + charRarity + "★";
        }
        return null;
    }

    @PostMapping(
            value = {"/evolveCharUseItem"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject evolveCharUseItem(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/evolveCharUseItem");
        int charInstId = JsonBody.getIntValue("charInstId");
        String itemId = JsonBody.getString("itemId");
        int instId = JsonBody.getIntValue("instId");

        JSONObject result = new JSONObject(true);
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = (Account)Accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }

        JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
        JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
        if (tchar == null) {
            result.put("result", 1);
            result.put("error", "没有这个干员: " + charInstId);
            return result;
        }

        // 必须是精二直升券，且星级与干员匹配（原先任何消耗品都能触发升阶）
        String voucherErr = checkTrainingVoucher(itemId, "VOUCHER_ELITE_II", tchar);
        if (voucherErr != null) {
            result.put("result", 1);
            result.put("error", voucherErr);
            return result;
        }

        String charId = tchar.getString("charId");
        int curPhase = tchar.getIntValue("evolvePhase");
        int maxPhase = 0;
        JSONArray charPhases = ArknightsApplication.characterJson.getJSONObject(charId).getJSONArray("phases");
        if (charPhases != null) {
            maxPhase = Math.max(0, charPhases.size() - 1);
        }
        if (curPhase >= maxPhase) {
            result.put("result", 1);
            result.put("error", charId + " 已经到最高精英阶段（精" + maxPhase + "），不能用精二直升凭证");
            return result;
        }
        JSONObject consumableDelta = spendConsumable(UserSyncData, itemId, instId);
        if (consumableDelta == null) {
            result.put("result", 1);
            result.put("error", "没有这件特训装置: " + itemId + " / instId=" + instId);
            return result;
        }
        // 精二直升：一张券直接到精英二（而非只 +1 阶）
        int destPhase = destPhaseForEliteVoucher(curPhase, maxPhase);
        // 按 skin_table 选有效默认皮肤（自购服装保留），再解锁技能/模组槽
        com.hypergryph.arknights.core.work.processArray.applyEvolveSkin(tchar, charId, destPhase);
        com.hypergryph.arknights.core.work.processArray.unlockSkillsForPhase(tchar, charId, destPhase);
        if (destPhase >= 2) {
            com.hypergryph.arknights.core.work.processArray.setEquipHidden(tchar, false);
            com.hypergryph.arknights.core.work.processArray
                    .ensureDefaultCurrentEquip(tchar, charId, destPhase);
        }
        tchar.put("evolvePhase", destPhase);
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
        userDao.setUserData(account.getUid(), UserSyncData);

        JSONObject charss = new JSONObject(true);
        charss.put(String.valueOf(charInstId), tchar);
        JSONObject troop = new JSONObject(true);
        troop.put("chars", charss);

        JSONObject modified = new JSONObject(true);
        modified.put("consumable", consumableDelta);
        modified.put("troop", troop);

        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        result.put("playerDataDelta", playerDataDelta);
        result.put("result", 0);
        ArknightsApplication.LOGGER.info("[evolveCharUseItem] {} ({}) 精二，消耗 {}/{}", charId, charInstId, itemId, instId);
        return result;
    }

    @PostMapping(
            value = {"/upgradeCharLevelMaxUseItem"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject upgradeCharLevelMaxUseItem(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/upgradeCharLevelMaxUseItem");
        // 官方字段：charInsId / itemInsId；兼容带 t 的写法
        int charInstId = JsonBody.containsKey("charInsId") ? JsonBody.getIntValue("charInsId") : JsonBody.getIntValue("charInstId");
        String itemId = JsonBody.getString("itemId");
        int instId = JsonBody.containsKey("itemInsId") ? JsonBody.getIntValue("itemInsId") : JsonBody.getIntValue("instId");

        JSONObject result = new JSONObject(true);
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Account account = (Account)Accounts.get(0);
        if (account.getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }

        JSONObject UserSyncData = JSONObject.parseObject(account.getUser());
        JSONObject tchar = UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId));
        if (tchar == null) {
            result.put("result", 1);
            result.put("error", "没有这个干员: " + charInstId);
            return result;
        }

        // 必须是等级特训券且星级匹配（原先任意消耗品都能顶到满级）
        String lvErr = checkTrainingVoucher(itemId, "VOUCHER_LEVELMAX", tchar);
        if (lvErr != null) {
            result.put("result", 1);
            result.put("error", lvErr);
            return result;
        }

        JSONObject consumableDelta = spendConsumable(UserSyncData, itemId, instId);
        if (consumableDelta == null) {
            result.put("result", 1);
            result.put("error", "没有这件特训装置: " + itemId + " / instId=" + instId);
            return result;
        }

        String charId = tchar.getString("charId");
        int phase = tchar.getIntValue("evolvePhase");
        int maxLevel = maxLevelOf(charId, phase);
        tchar.put("level", maxLevel);
        tchar.put("exp", 0);
        com.hypergryph.arknights.core.function.MissionHelper.refreshGuideV3(UserSyncData);
        userDao.setUserData(account.getUid(), UserSyncData);

        JSONObject charDelta = new JSONObject(true);
        charDelta.put("level", maxLevel);
        charDelta.put("exp", 0);
        JSONObject charss = new JSONObject(true);
        charss.put(String.valueOf(charInstId), charDelta);
        JSONObject troop = new JSONObject(true);
        troop.put("chars", charss);

        JSONObject modified = new JSONObject(true);
        modified.put("consumable", consumableDelta);
        modified.put("troop", troop);

        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified);
        playerDataDelta.put("deleted", new JSONObject(true));

        result.put("playerDataDelta", playerDataDelta);
        result.put("result", 0);
        ArknightsApplication.LOGGER.info("[upgradeCharLevelMaxUseItem] {} ({}) -> 精{} 满级 {}", charId, charInstId, phase, maxLevel);
        return result;
    }

    private static JSONObject spendConsumable(JSONObject UserSyncData, String itemId, int instId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        JSONObject consumable = UserSyncData.getJSONObject("consumable");
        if (consumable == null) {
            return null;
        }
        JSONObject byInst = consumable.getJSONObject(itemId);
        if (byInst == null) {
            return null;
        }
        JSONObject inst = byInst.getJSONObject(String.valueOf(instId));
        if (inst == null || inst.getIntValue("count") <= 0) {
            return null;
        }
        inst.put("count", 0);
        inst.put("ts", -1);

        JSONObject after = new JSONObject(true);
        after.put("ts", -1);
        after.put("count", 0);
        JSONObject oneInst = new JSONObject(true);
        oneInst.put(String.valueOf(instId), after);
        JSONObject delta = new JSONObject(true);
        delta.put(itemId, oneInst);
        return delta;
    }

    private static int maxLevelOf(String charId, int phase) {
        try {
            JSONObject def = ArknightsApplication.characterJson.getJSONObject(charId);
            JSONArray phases = def == null ? null : def.getJSONArray("phases");
            if (phases != null && phase >= 0 && phase < phases.size()) {
                int max = phases.getJSONObject(phase).getIntValue("maxLevel");
                if (max > 0) {
                    return max;
                }
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[charBuild] 取 {} 精{} 等级上限失败: {}", charId, phase, e.toString());
        }
        // 兜底：按精英阶段取最常见的上限
        return phase >= 2 ? 90 : (phase == 1 ? 80 : 50);
    }

    @PostMapping(
            value = {"/changeCharSkin"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject ChangeCharSkin(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/changeCharSkin");
        int charInstId = JsonBody.getIntValue("charInstId");
        String skinId = JsonBody.getString("skinId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject skinChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                        .getJSONObject(String.valueOf(charInstId));
                // 基节点字段是 skin，模板 patch 里叫 skinId
                com.hypergryph.arknights.core.work.processArray.setSkin(skinChar, skinId);
                userDao.setUserData(uid, UserSyncData);
                // 官方只回变更字段（2026-10-27 实测 103 B）：
                //   非模板干员 -> {"skin": "..."}；模板干员 -> 整个 tmpl（skinId 在 patch 里）
                JSONObject skinDelta = new JSONObject(true);
                if (skinChar.getJSONObject("tmpl") != null) {
                    skinDelta.put("tmpl", skinChar.getJSONObject("tmpl"));
                } else {
                    skinDelta.put("skin", skinId);
                }
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject chars = new JSONObject(true);
                chars.put(String.valueOf(charInstId), skinDelta);
                troop.put("chars", chars);
                modified.put("troop", troop);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/setCharVoiceLan"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject setCharVoiceLan(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/setCharVoiceLan");
        JSONArray charList = JsonBody.getJSONArray("charList");
        String voiceLan = JsonBody.getString("voiceLan");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());

                for(int i = 0; i < charList.size(); ++i) {
                    UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(charList.getString(i)).put("voiceLan", voiceLan);
                }

                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                troop.put("chars", UserSyncData.getJSONObject("troop").getJSONObject("chars"));
                modified.put("troop", troop);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/batchSetCharVoiceLan"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject batchSetCharVoiceLan(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/batchSetCharVoiceLan");
        String voiceLan = JsonBody.getString("voiceLan");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject voiceLangDict = ArknightsApplication.charwordTable.getJSONObject("voiceLangDict");
                JSONObject chars = UserSyncData.getJSONObject("troop").getJSONObject("chars");
                Iterator var12 = chars.entrySet().iterator();

                JSONObject cvDictionary;
                while(var12.hasNext()) {
                    Map.Entry entry = (Map.Entry)var12.next();
                    String charId = chars.getJSONObject(entry.getKey().toString()).getString("charId");
                    if (voiceLangDict.containsKey(charId)) {
                        cvDictionary = voiceLangDict.getJSONObject(charId).getJSONObject("dict");
                        if (cvDictionary.containsKey(voiceLan)) {
                            chars.getJSONObject(entry.getKey().toString()).put("voiceLan", voiceLan);
                        }
                    }
                }

                UserSyncData.getJSONObject("status").put("globalVoiceLan", voiceLan);
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                cvDictionary = new JSONObject(true);
                cvDictionary.put("chars", chars);
                modified.put("troop", cvDictionary);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                result.put("result", 0);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/unlockEquipment"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject unlockEquipment(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/unlockEquipment");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        String equipId = JsonBody.getString("equipId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject unlockChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                        .getJSONObject(String.valueOf(charInstId));
                // 模板干员（阿米娅）的 equip 在 tmpl[currentTmpl] 里，基节点是空对象
                JSONObject unlockTarget = com.hypergryph.arknights.core.work.processArray
                        .activeCharData(unlockChar);
                if (unlockTarget.getJSONObject("equip") == null) {
                    unlockTarget.put("equip", new JSONObject(true));
                }
                JSONObject eqSlot = unlockTarget.getJSONObject("equip").getJSONObject(equipId);
                if (eqSlot == null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "没有这个模组槽: " + equipId);
                    return bad;
                }
                if (eqSlot.getIntValue("locked") == 0) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "该模组已解锁");
                    return bad;
                }
                // 解锁条件：归属 / 精英阶段 / 等级 / 信赖
                String condError = checkEquipUnlockConditions(unlockChar, unlockTarget, equipId);
                if (condError == null) {
                    condError = checkEquipMissions(UserSyncData,
                            ArknightsApplication.uniequipTable == null ? null
                                    : ArknightsApplication.uniequipTable.getJSONObject(equipId));
                }
                if (condError != null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", condError);
                    ArknightsApplication.LOGGER.info("[charBuild] unlockEquipment 拒绝 {}: {}", equipId, condError);
                    return bad;
                }

                // 扣解锁消耗：uniequip_table.equipDict[equipId].itemCost["1"]
                JSONObject invDelta = new JSONObject(true);
                JSONObject statDelta = new JSONObject(true);
                String costError = consumeEquipCost(UserSyncData, equipId, 1, invDelta, statDelta);
                if (costError != null) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", costError);
                    return bad;
                }

                eqSlot.put("locked", 0);
                eqSlot.put("level", 1);
                userDao.setUserData(uid, UserSyncData);

                JSONObject result = new JSONObject(true);
                result.put("result", 0);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject chars = new JSONObject(true);
                chars.put(String.valueOf(charInstId), UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)));
                troop.put("chars", chars);
                modified.put("troop", troop);
                if (!invDelta.isEmpty()) {
                    modified.put("inventory", invDelta);
                }
                if (!statDelta.isEmpty()) {
                    modified.put("status", statDelta);
                }
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/setEquipment"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject setEquipment(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/setEquipment");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        String equipId = JsonBody.getString("equipId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject setChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                        .getJSONObject(String.valueOf(charInstId));
                // 客户端会带 templateId（非模板干员为 null），有就按它写，没有才回落到 currentTmpl
                JSONObject setTarget = com.hypergryph.arknights.core.work.processArray
                        .templateNode(setChar, templateId);
                setTarget.put("currentEquip", equipId);
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                result.put("result", 0);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject chars = new JSONObject(true);
                chars.put(String.valueOf(charInstId), UserSyncData.getJSONObject("troop").getJSONObject("chars").getJSONObject(String.valueOf(charInstId)));
                troop.put("chars", chars);
                modified.put("troop", troop);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/upgradeEquipment"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject upgradeEquipment(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[" + "/" + clientIp + "] /charBuild/upgradeEquipment");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        String equipId = JsonBody.getString("equipId");
        int targetLevel = JsonBody.getIntValue("targetLevel");

        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        }
        Long uid = ((Account)Accounts.get(0)).getUid();
        if (((Account)Accounts.get(0)).getBan() == 1L) {
            response.setStatus(500);
            JSONObject banned = new JSONObject(true);
            banned.put("statusCode", 403);
            banned.put("error", "Bad Request");
            banned.put("message", "error");
            return banned;
        }

        JSONObject UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
        JSONObject upChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                .getJSONObject(String.valueOf(charInstId));
        JSONObject upTarget = com.hypergryph.arknights.core.work.processArray
                .templateNode(upChar, templateId);

        JSONObject upEquipMap = upTarget.getJSONObject("equip");
        JSONObject upSlot = upEquipMap == null ? null : upEquipMap.getJSONObject(equipId);
        if (upSlot == null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "没有这个模组槽: " + equipId);
            return bad;
        }
        if (upSlot.getIntValue("locked") != 0) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "该模组尚未解锁");
            return bad;
        }
        int curLevel = upSlot.getIntValue("level");
        if (targetLevel != curLevel + 1) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", "等级不连续：当前 " + curLevel + "，请求 " + targetLevel);
            return bad;
        }

        // 消耗 = equipDict[equipId].itemCost[targetLevel]
        JSONObject invDelta = new JSONObject(true);
        JSONObject statDelta = new JSONObject(true);
        String costError = consumeEquipCost(UserSyncData, equipId, targetLevel, invDelta, statDelta);
        if (costError != null) {
            JSONObject bad = new JSONObject(true);
            bad.put("result", 1);
            bad.put("error", costError);
            return bad;
        }

        upSlot.put("level", targetLevel);
        userDao.setUserData(uid, UserSyncData);

        JSONObject result = new JSONObject(true);
        result.put("result", 0);
        JSONObject modified = new JSONObject(true);
        JSONObject playerDataDelta = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject chars = new JSONObject(true);
        // 官方回整个干员对象（含 equip），照做
        chars.put(String.valueOf(charInstId), UserSyncData.getJSONObject("troop").getJSONObject("chars")
                .getJSONObject(String.valueOf(charInstId)));
        troop.put("chars", chars);
        modified.put("troop", troop);
        if (!invDelta.isEmpty()) {
            modified.put("inventory", invDelta);
        }
        if (!statDelta.isEmpty()) {
            modified.put("status", statDelta);
        }
        playerDataDelta.put("deleted", new JSONObject(true));
        playerDataDelta.put("modified", modified);
        result.put("playerDataDelta", playerDataDelta);
        return result;
    }

    /**
     * 模组解锁条件：归属、精英阶段、等级、信赖。
     *
     * <p>数据来自 {@code uniequip_table.equipDict}（{@code ArknightsApplication.uniequipTable} 就是这个字典）：
     * {@code charId} / {@code unlockEvolvePhase} / {@code unlockLevel} / {@code unlockFavors}。
     *
     * @return 不满足时的原因；满足返回 null
     */
    static String checkEquipUnlockConditions(JSONObject charData, JSONObject activeNode, String equipId) {
        JSONObject dict = ArknightsApplication.uniequipTable;
        JSONObject def = dict == null || equipId == null ? null : dict.getJSONObject(equipId);
        if (def == null) {
            return "找不到该模组的配置: " + equipId;
        }
        String belong = def.getString("charId");
        String charId = charData == null ? null : charData.getString("charId");
        if (belong != null && charId != null && !belong.equals(charId)) {
            return "该模组不属于此干员: " + equipId + " 属于 " + belong;
        }
        String phaseText = def.getString("unlockEvolvePhase");
        int needPhase = 0;
        if (phaseText != null && !phaseText.isEmpty()) {
            try {
                needPhase = ArknightsApplication.getCharPhase(phaseText);
            } catch (NumberFormatException e) {
                needPhase = 0;
            }
        }
        int havePhase = activeNode != null && activeNode.containsKey("evolvePhase")
                ? activeNode.getIntValue("evolvePhase")
                : (charData == null ? 0 : charData.getIntValue("evolvePhase"));
        if (havePhase < needPhase) {
            return "精英阶段不足：需要精" + needPhase + "，当前精" + havePhase;
        }
        int needLevel = def.getIntValue("unlockLevel");
        int haveLevel = activeNode != null && activeNode.containsKey("level")
                ? activeNode.getIntValue("level")
                : (charData == null ? 0 : charData.getIntValue("level"));
        if (needLevel > 0 && haveLevel < needLevel) {
            return "等级不足：需要 " + needLevel + " 级，当前 " + haveLevel + " 级";
        }
        int needFavor = favorRequiredFor(def, 1);
        int haveFavor = charData == null ? 0 : charData.getIntValue("favorPoint");
        if (needFavor > 0 && haveFavor < needFavor) {
            return "信赖不足：需要 " + needFavor + "，当前 " + haveFavor;
        }
        return null;
    }

    /**
     * {@code unlockFavors} 是按模组等级分的对象（如 {@code {"1":0,"2":2732,"3":10070}}），
     * 取目标等级那一档；缺省或非对象时按 0。
     */
    static int favorRequiredFor(JSONObject equipDef, int targetLevel) {
        if (equipDef == null) {
            return 0;
        }
        Object raw = equipDef.get("unlockFavors");
        if (raw instanceof JSONObject favors) {
            return Math.max(0, favors.getIntValue(String.valueOf(targetLevel)));
        }
        if (raw instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        return 0;
    }

    /** 合并同名材料（itemCost 里同一 id 可能分多条，必须先求和再核对库存） */
    private static java.util.Map<String, Integer> mergeCostItems(JSONArray cost) {
        java.util.Map<String, Integer> merged = new java.util.LinkedHashMap<>();
        if (cost == null) {
            return merged;
        }
        for (int i = 0; i < cost.size(); i++) {
            JSONObject item = cost.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String id = item.getString("id");
            if (id == null) {
                continue;
            }
            merged.merge(id, Math.max(0, item.getIntValue("count")), Integer::sum);
        }
        return merged;
    }

    /** config.json 的 char.disableEquipUlk：true 表示关闭模组解锁任务门槛 */
    static boolean disableEquipUlk() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            JSONObject ch = cfg == null ? null : cfg.getJSONObject("char");
            return ch != null && ch.getBooleanValue("disableEquipUlk");
        } catch (Exception e) {
            return false;
        }
    }

    /** uniequip_table.missionList 的懒加载缓存（ArknightsApplication.uniequipTable 只有 equipDict） */
    private static JSONObject UNIEQUIP_MISSIONS_CACHE = null;

    static synchronized JSONObject uniequipMissionTable() {
        if (UNIEQUIP_MISSIONS_CACHE != null) {
            return UNIEQUIP_MISSIONS_CACHE;
        }
        JSONObject out = new JSONObject();
        try {
            String path = System.getProperty("user.dir") + "/data/excel/uniequip_table.json";
            JSONObject table = JSONObject.parseObject(new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(path)),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONObject missions = table == null ? null : table.getJSONObject("missionList");
            if (missions != null) {
                out = missions;
            }
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[charBuild] 读取 uniequip_table.missionList 失败: {}", e.toString());
        }
        UNIEQUIP_MISSIONS_CACHE = out;
        return out;
    }

    /**
     * 一个模组任务的目标值（用于写入 {@code target}）。
     * {@code paramList[0]} 是 charId 时取 {@code paramList[1]}，否则取 {@code paramList[0]}；都不是数字则 1。
     */
    static int missionTargetOf(JSONObject missionDef) {
        JSONArray params = missionDef == null ? null : missionDef.getJSONArray("paramList");
        if (params == null || params.isEmpty()) {
            return 1;
        }
        String first = params.getString(0);
        String candidate = first;
        if (first != null && first.startsWith("char_")) {
            candidate = params.getString(1);
        }
        if (candidate != null) {
            try {
                int v = Integer.parseInt(candidate.trim());
                if (v > 0) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
                // 落到下面的默认值
            }
        }
        return 1;
    }

    /**
     * 把所有「带解锁任务的模组」的任务补进 {@code equipment.missions}，按已完成写入（value = target）。
     *
     * <p>不覆盖已有记录（保留真实进度），因此可反复调用。
     *
     * @return 本次新增的任务条数
     */
    public static int repairEquipMissions(JSONObject userData) {
        if (userData == null) {
            return 0;
        }
        JSONObject dict = ArknightsApplication.uniequipTable;
        if (dict == null || dict.isEmpty()) {
            return 0;
        }
        JSONObject missionsDef = uniequipMissionTable();
        if (missionsDef.isEmpty()) {
            return 0;
        }
        JSONObject equipment = userData.getJSONObject("equipment");
        if (equipment == null) {
            equipment = new JSONObject(true);
            userData.put("equipment", equipment);
        }
        JSONObject tracked = equipment.getJSONObject("missions");
        if (tracked == null) {
            tracked = new JSONObject(true);
            equipment.put("missions", tracked);
        }
        int added = 0;
        for (String equipId : new java.util.ArrayList<>(dict.keySet())) {
            JSONObject def = dict.getJSONObject(equipId);
            if (def == null || !def.getBooleanValue("hasUnlockMission")) {
                continue;
            }
            JSONArray list = def.getJSONArray("missionList");
            if (list == null) {
                continue;
            }
            for (int i = 0; i < list.size(); i++) {
                String missionId = list.getString(i);
                if (missionId == null || tracked.getJSONObject(missionId) != null) {
                    continue;      // 已有记录：保留玩家真实进度
                }
                int target = missionTargetOf(missionsDef.getJSONObject(missionId));
                JSONObject record = new JSONObject(true);
                // 只建「0/target」占位，真实进度由 checkBattleEquipUlk 按战斗推进；
                // 绝不写 value=target，否则会把所有模组任务一上来就标满
                record.put("value", 0);
                record.put("target", target);
                tracked.put(missionId, record);
                added++;
            }
        }
        // 配置 char.disableEquipUlk = true 时，关闭模组解锁任务门槛：
        // 把 target 写成与 value 相同（不改 value），任务即视为达标，解锁不再被拦
        if (disableEquipUlk()) {
            int relaxed = 0;
            for (String mid : new java.util.ArrayList<>(tracked.keySet())) {
                JSONObject r = tracked.getJSONObject(mid);
                if (r == null) {
                    continue;
                }
                int v = r.getIntValue("value");
                if (r.getIntValue("target") != v) {
                    r.put("target", v);
                    relaxed++;
                }
            }
            if (relaxed > 0) {
                ArknightsApplication.LOGGER.info("[charBuild] char.disableEquipUlk=true，{} 条模组任务 target 已对齐 value",
                        relaxed);
            }
            added += relaxed;
        }
        if (added > 0) {
            ArknightsApplication.LOGGER.info("[charBuild] 模组任务补齐 {} 条（共 {} 条）", added, tracked.size());
        }
        return added;
    }

    /**
     * 模组解锁任务是否已完成。
     *
     * <p>进度在 {@code user.equipment.missions.<missionId> = {value, target}}（官服存档实测）。
     * 若存档里一个相关任务记录都没有（本服尚未累积模组任务进度），返回 null 不拦截，
     * 否则会把所有带任务的模组永久锁死。
     *
     * @return 未完成原因；通过或无法判定时返回 null
     */
    static String checkEquipMissions(JSONObject userData, JSONObject equipDef) {
        if (equipDef == null || !equipDef.getBooleanValue("hasUnlockMission")) {
            return null;
        }
        com.alibaba.fastjson.JSONArray missions = equipDef.getJSONArray("missionList");
        if (missions == null || missions.isEmpty()) {
            return null;
        }
        JSONObject equipment = userData == null ? null : userData.getJSONObject("equipment");
        JSONObject tracked = equipment == null ? null : equipment.getJSONObject("missions");
        java.util.List<String> unfinished = new java.util.ArrayList<>();
        int known = 0;
        for (int i = 0; i < missions.size(); i++) {
            String missionId = missions.getString(i);
            if (missionId == null) {
                continue;
            }
            JSONObject record = tracked == null ? null : tracked.getJSONObject(missionId);
            if (record == null) {
                continue;                 // 没有记录 → 未追踪
            }
            known++;
            int value = record.getIntValue("value");
            int target = record.getIntValue("target");
            if (target > 0 && value < target) {
                unfinished.add(missionId + " " + value + "/" + target);
            }
        }
        if (known == 0) {
            ArknightsApplication.LOGGER.info("[charBuild] 模组 {} 的任务进度尚未追踪，暂不拦截解锁",
                    equipDef.getString("uniEquipId"));
            return null;
        }
        if (!unfinished.isEmpty()) {
            return "模组任务未完成: " + String.join("，", unfinished);
        }
        return null;
    }

    /**
     * 潜能道具指定的干员：活动潜能的权威映射在
     * {@code uniequip_table.retroTrailList.<retroId>.relatedFullPotentialItemId → relatedChar}；
     * 没有该映射时退化为 id 里的 {@code _char_<xxx>} 段。都不匹配返回 null（表示不限干员）。
     */
    static String potentialOwnerOf(String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        JSONObject uniequipTable = ArknightsApplication.uniequipTable;
        // ArknightsApplication.uniequipTable 是 equipDict，所以活动表要从别处取
        JSONObject retroTable = ArknightsApplication.retroTable;
        JSONObject trails = retroTable == null ? null : retroTable.getJSONObject("retroTrailList");
        if (trails != null) {
            for (String retroId : trails.keySet()) {
                JSONObject trail = trails.getJSONObject(retroId);
                if (trail == null) {
                    continue;
                }
                String mapped = trail.getString("relatedFullPotentialItemId");
                if (mapped == null || mapped.isEmpty()) {
                    // 实测 retro_table.retroTrailList 里真正带道具 id 的是 fullPotentialItemId
                    mapped = trail.getString("fullPotentialItemId");
                }
                String relatedChar = trail.getString("relatedChar");
                if (itemId.equals(mapped) && relatedChar != null && relatedChar.startsWith("char_")) {
                    return relatedChar;
                }
            }
        }
        int at = itemId.indexOf("_char_");
        if (at >= 0) {
            String suffix = itemId.substring(at + 1);      // 保留 "char_"
            return suffix.startsWith("char_") ? suffix : "char_" + suffix;
        }
        return uniequipTable == null ? null : null;
    }

    /** 潜能道具单次消耗数量：指定干员的信物 1 件，通用信物 4 件 */
    static int potentialCostOf(String itemId) {
        return itemId != null && itemId.indexOf("_char_") >= 0 ? 1 : 4;
    }

    private String consumeEquipCost(JSONObject UserSyncData, String equipId, int level,
                                    JSONObject invDelta, JSONObject statDelta) {
        JSONObject equipDict = ArknightsApplication.uniequipTable;
        JSONObject def = equipDict == null ? null : equipDict.getJSONObject(equipId);
        if (def == null) {
            return "模组表里没有 " + equipId;
        }
        JSONObject itemCost = def.getJSONObject("itemCost");
        JSONArray cost = itemCost == null ? null : itemCost.getJSONArray(String.valueOf(level));
        if (cost == null || cost.isEmpty()) {
            return "模组表里没有第 " + level + " 级的消耗";
        }
        // 先把同一 id 的多条合并，再统一核对，避免「各自够、合计不够」扣成负数
        int goldNeed = 0;
        java.util.Map<String, Integer> materialNeed = new java.util.LinkedHashMap<>();
        for (int i = 0; i < cost.size(); i++) {
            JSONObject item = cost.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String id = item.getString("id");
            String type = item.getString("type");
            int need = Math.max(0, item.getIntValue("count"));
            if ("GOLD".equals(type) || "4001".equals(id)) {
                goldNeed += need;
            } else if (id != null) {
                materialNeed.merge(id, need, Integer::sum);
            }
        }
        if (goldNeed > 0 && UserSyncData.getJSONObject("status").getIntValue("gold") < goldNeed) {
            return "龙门币不足（需要 " + goldNeed + "）";
        }
        for (java.util.Map.Entry<String, Integer> e : materialNeed.entrySet()) {
            int have = UserSyncData.getJSONObject("inventory").getIntValue(e.getKey());
            if (have < e.getValue()) {
                return "材料不足: " + e.getKey() + " 需要 " + e.getValue() + "，只有 " + have;
            }
        }
        if (goldNeed > 0) {
            int left = UserSyncData.getJSONObject("status").getIntValue("gold") - goldNeed;
            UserSyncData.getJSONObject("status").put("gold", left);
            statDelta.put("gold", left);
        }
        for (java.util.Map.Entry<String, Integer> e : materialNeed.entrySet()) {
            int left = UserSyncData.getJSONObject("inventory").getIntValue(e.getKey()) - e.getValue();
            UserSyncData.getJSONObject("inventory").put(e.getKey(), left);
            invDelta.put(e.getKey(), left);
        }
        return null;
    }

    @PostMapping(
            value = {"/addonStory/unlock"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject addonStoryUnlock(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/addonStory/unlock");
        String charId = JsonBody.getString("charId");
        String storyId = JsonBody.getString("storyId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject story = new JSONObject(true);
                story.put("fts", (new Date()).getTime() / 1000L);
                story.put("rts", (new Date()).getTime() / 1000L);
                JSONObject addon = UserSyncData.getJSONObject("troop").getJSONObject("addon");
                JSONObject char_data = new JSONObject(true);
                JSONObject story_1;
                if (addon.containsKey(charId)) {
                    if (addon.getJSONObject(charId).containsKey("story")) {
                        addon.getJSONObject(charId).getJSONObject("story").put(storyId, story);
                        UserSyncData.getJSONObject("troop").put("addon", addon);
                    } else {
                        story_1 = new JSONObject(true);
                        story_1.put(storyId, story);
                        char_data = addon.getJSONObject(charId);
                        char_data.put("story", story_1);
                        addon.put(charId, char_data);
                        UserSyncData.getJSONObject("troop").put("addon", addon);
                    }
                } else {
                    story_1 = new JSONObject(true);
                    story_1.put(storyId, story);
                    char_data.put("story", story_1);
                    addon.put(charId, char_data);
                    UserSyncData.getJSONObject("troop").put("addon", addon);
                }

                userDao.setUserData(uid, UserSyncData);
                story_1 = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                troop.put("addon", addon);
                modified.put("troop", troop);
                playerDataDelta.put("modified", modified);
                story_1.put("playerDataDelta", playerDataDelta);
                return story_1;
            }
        }
    }

    @PostMapping(
            value = {"/addonStage/battleStart"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject addonStageBattleStart(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/addonStage/battleStart");
        String charId = JsonBody.getString("charId");
        String stageId = JsonBody.getString("stageId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject story = new JSONObject(true);
                story.put("fts", -1);
                story.put("rts", -1);
                story.put("startTime", (Object)null);
                story.put("startTimes", 0);
                story.put("state", 0);
                JSONObject addon = UserSyncData.getJSONObject("troop").getJSONObject("addon");
                JSONObject result;
                // 只补齐缺失节点，不能重建 char 节点 —— 原来三个分支都用只含 stage 的
                // 新对象 put 回去，会把已解锁的密录（story）整个冲掉
                JSONObject charNode = addon.getJSONObject(charId);
                if (charNode == null) {
                    charNode = new JSONObject(true);
                    addon.put(charId, charNode);
                }
                JSONObject stageNode = charNode.getJSONObject("stage");
                if (stageNode == null) {
                    stageNode = new JSONObject(true);
                    charNode.put("stage", stageNode);
                }
                if (!stageNode.containsKey(stageId)) {
                    stageNode.put(stageId, story);
                }
                UserSyncData.getJSONObject("troop").put("addon", addon);

                if (UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId).getJSONObject("stage").getJSONObject(stageId).getIntValue("state") != 3) {
                    UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId).getJSONObject("stage").getJSONObject(stageId).put("state", 1);
                }

                userDao.setUserData(uid, UserSyncData);
                result = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                troop.put("addon", addon);
                modified.put("troop", troop);
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                result.put("battleId", charId + "&" + stageId);
                return result;
            }
        }
    }

    @PostMapping(
            value = {"/addonStage/battleFinish"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject addonStageBattleFinish(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/addonStage/battleFinish");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject BattleData = Utils.BattleData_decrypt(JsonBody.getString("data"), UserSyncData.getJSONObject("pushFlags").getString("status"));
                String stageId = BattleData.getString("battleId").substring(BattleData.getString("battleId").indexOf("&") + 1);
                String charId = BattleData.getString("battleId").substring(0, BattleData.getString("battleId").indexOf("&"));
                JSONObject stageData = UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId).getJSONObject("stage").getJSONObject(stageId);
                int DropRate = ArknightsApplication.serverConfig.getJSONObject("battle").getIntValue("dropRate");
                int completeState = BattleData.getIntValue("completeState");
                if (ArknightsApplication.serverConfig.getJSONObject("battle").getBooleanValue("debug")) {
                    completeState = 3;
                }

                JSONArray firstRewards = new JSONArray();
                JSONObject diamondShard;
                JSONObject result;
                JSONObject playerDataDelta;
                JSONObject modified;
                JSONObject troop;
                if (completeState == 1) {
                    if (stageData.getIntValue("state") != 3) {
                        stageData.put("state", completeState);
                    }

                    diamondShard = new JSONObject(true);
                    result = new JSONObject(true);
                    playerDataDelta = new JSONObject(true);
                    modified = new JSONObject(true);
                    troop = new JSONObject(true);
                    troop.put(charId, UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId));
                    modified.put("addon", troop);
                    playerDataDelta.put("troop", modified);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    // 失败也要落库：原来直接 return，悖论模拟的失败进度会丢
                    userDao.setUserData(uid, UserSyncData);
                    result.put("modified", playerDataDelta);
                    diamondShard.put("playerDataDelta", result);
                    diamondShard.put("firstRewards", firstRewards);
                    diamondShard.put("result", 0);
                    return diamondShard;
                } else if (stageData.getIntValue("state") == 3) {
                    diamondShard = new JSONObject(true);
                    result = new JSONObject(true);
                    playerDataDelta = new JSONObject(true);
                    modified = new JSONObject(true);
                    troop = new JSONObject(true);
                    troop.put(charId, UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId));
                    modified.put("addon", troop);
                    playerDataDelta.put("troop", modified);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    result.put("modified", playerDataDelta);
                    diamondShard.put("playerDataDelta", result);
                    diamondShard.put("firstRewards", firstRewards);
                    diamondShard.put("result", 0);
                    return diamondShard;
                } else {
                    diamondShard = new JSONObject(true);
                    diamondShard.put("count", 200 * DropRate);
                    diamondShard.put("id", "4003");
                    diamondShard.put("type", "DIAMOND_SHD");
                    firstRewards.add(diamondShard);
                    UserSyncData.getJSONObject("status").put("diamondShard", UserSyncData.getJSONObject("status").getIntValue("diamondShard") + 200 * DropRate);
                    stageData.put("state", completeState);
                    stageData.put("fts", (new Date()).getTime() / 1000L);
                    stageData.put("rts", (new Date()).getTime() / 1000L);
                    userDao.setUserData(uid, UserSyncData);
                    result = new JSONObject(true);
                    playerDataDelta = new JSONObject(true);
                    modified = new JSONObject(true);
                    troop = new JSONObject(true);
                    JSONObject addon = new JSONObject(true);
                    addon.put(charId, UserSyncData.getJSONObject("troop").getJSONObject("addon").getJSONObject(charId));
                    troop.put("addon", addon);
                    modified.put("troop", troop);
                    // 首通 200 合成玉要实时下发给客户端（原来只改了存档，modified 里没有 status）
                    JSONObject statusDelta = new JSONObject(true);
                    statusDelta.put("diamondShard",
                            UserSyncData.getJSONObject("status").getIntValue("diamondShard"));
                    modified.put("status", statusDelta);
                    playerDataDelta.put("modified", modified);
                    playerDataDelta.put("deleted", new JSONObject(true));
                    result.put("playerDataDelta", playerDataDelta);
                    result.put("firstRewards", firstRewards);
                    result.put("result", 0);
                    return result;
                }
            }
        }
    }

    @PostMapping(
            value = {"/changeCharTemplate"},
            produces = {"application/json;charset=UTF-8"}
    )
    public JSONObject changeCharTemplate(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /charBuild/changeCharTemplate");
        int charInstId = JsonBody.getIntValue("charInstId");
        String templateId = JsonBody.getString("templateId");
        List<Account> Accounts = userDao.queryAccountBySecret(secret);
        if (Accounts.size() != 1) {
            JSONObject result = new JSONObject(true);
            result.put("result", 2);
            result.put("error", "无法查询到此账户");
            return result;
        } else {
            Long uid = ((Account)Accounts.get(0)).getUid();
            JSONObject UserSyncData;
            if (((Account)Accounts.get(0)).getBan() == 1L) {
                response.setStatus(500);
                UserSyncData = new JSONObject(true);
                UserSyncData.put("statusCode", 403);
                UserSyncData.put("error", "Bad Request");
                UserSyncData.put("message", "error");
                return UserSyncData;
            } else {
                UserSyncData = JSONObject.parseObject(((Account)Accounts.get(0)).getUser());
                JSONObject tmplChar = UserSyncData.getJSONObject("troop").getJSONObject("chars")
                        .getJSONObject(String.valueOf(charInstId));
                JSONObject tmplMap = tmplChar.getJSONObject("tmpl");
                if (templateId == null || templateId.isEmpty()) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "templateId 不能为空");
                    return bad;
                }
                // 只能切到已解锁的模板：模板 patch 是通关对应关卡时由 AmiyaTemplate 建出来的
                if (tmplMap == null || !tmplMap.containsKey(templateId)) {
                    JSONObject bad = new JSONObject(true);
                    bad.put("result", 1);
                    bad.put("error", "该模板尚未解锁: " + templateId);
                    return bad;
                }
                if (!templateId.equals(tmplChar.getString("currentTmpl"))) {
                    tmplChar.put("currentTmpl", templateId);
                }
                userDao.setUserData(uid, UserSyncData);
                JSONObject result = new JSONObject(true);
                JSONObject modified = new JSONObject(true);
                JSONObject playerDataDelta = new JSONObject(true);
                JSONObject troop = new JSONObject(true);
                JSONObject chars = new JSONObject(true);
                // 官方只回 currentTmpl，tmpl / equip / skin / skills 一律不动（2026-10-27 实测）
                JSONObject tmplDelta = new JSONObject(true);
                tmplDelta.put("currentTmpl", templateId);
                chars.put(String.valueOf(charInstId), tmplDelta);
                troop.put("chars", chars);
                modified.put("troop", troop);
                playerDataDelta.put("deleted", new JSONObject(true));
                playerDataDelta.put("modified", modified);
                result.put("playerDataDelta", playerDataDelta);
                return result;
            }
        }
    }
}
