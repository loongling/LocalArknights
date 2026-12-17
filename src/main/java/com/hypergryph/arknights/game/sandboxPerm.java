package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import com.hypergryph.arknights.game.sandbox.SandboxV3Engine;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

/**
 * 生息演算（sandboxPerm）控制器：只负责鉴权 / 账号锁 / 读档 / 调引擎 / 写库 / 日志。
 * 全部状态迁移在纯逻辑引擎 {@link SandboxV3Engine}（com.hypergryph.arknights.game.sandbox）里。
 *
 * <p>已实现端点（38，每个端点一个独立 {@code @PostMapping} 方法）：
 * <ul>
 *   <li>26 个 /sandboxPerm/sandboxV3 下端点：createGame, chooseBand, initRecruit, getDailyRecruitList,
 *       dailyRecruit, battleStart, battleFinish, settleGame, unlockTech, homeEnter, homeSave,
 *       homeUpgrade, homeShopBuy, homeShopSell, shopBuy, shopBuyRecruit, shopRefresh, shopSell,
 *       productionHarvest, productionRefresh, changeDefend, nextDay, eventChoice, eatFood,
 *       giveUpGame, switchMode</li>
 *   <li>10 个 /sandboxPerm/sandboxV2 下端点（沙洲遗闻）：createGame, guideLoad, battleStart, battleFinish,
 *       extract, nextDay, build, homeBuildSave, eventChoice, settleGame</li>
 *   <li>/sandboxPerm/changeTopic、/sandboxPerm/pinTopic</li>
 * </ul>
 * 未抓到的 /sandboxPerm 路径返回安全空 delta（不 404/500）。
 *
 * <p>说明：21 个端点全部拆成独立方法（每个方法硬编码自己的 endpoint 名调 {@link #handle}），
 * 仅结构拆分；路由、请求/响应、鉴权、账号锁、日志、写库与拆分前完全一致，逻辑未变。
 */
@RestController
@RequestMapping("/sandboxPerm")
public class sandboxPerm {

    // =====================================================================================
    // 19 个 /sandboxPerm/sandboxV3 端点（一个端点一个方法；逻辑统一走 handle）
    // =====================================================================================

    @PostMapping(value = "/sandboxV3/createGame", produces = {"application/json;charset=UTF-8"})
    public JSONObject createGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        return handle("createGame", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/chooseBand", produces = {"application/json;charset=UTF-8"})
    public JSONObject chooseBand(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        return handle("chooseBand", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/initRecruit", produces = {"application/json;charset=UTF-8"})
    public JSONObject initRecruit(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("initRecruit", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/getDailyRecruitList", produces = {"application/json;charset=UTF-8"})
    public JSONObject getDailyRecruitList(@RequestHeader(value = "secret", required = false) String secret,
                                          @RequestBody(required = false) JSONObject jsonBody,
                                          HttpServletRequest request, HttpServletResponse response) {
        return handle("getDailyRecruitList", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/dailyRecruit", produces = {"application/json;charset=UTF-8"})
    public JSONObject dailyRecruit(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return handle("dailyRecruit", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/battleStart", produces = {"application/json;charset=UTF-8"})
    public JSONObject battleStart(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("battleStart", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/battleFinish", produces = {"application/json;charset=UTF-8"})
    public JSONObject battleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return handle("battleFinish", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/settleGame", produces = {"application/json;charset=UTF-8"})
    public JSONObject settleGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        return handle("settleGame", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/unlockTech", produces = {"application/json;charset=UTF-8"})
    public JSONObject unlockTech(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        return handle("unlockTech", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/homeEnter", produces = {"application/json;charset=UTF-8"})
    public JSONObject homeEnter(@RequestHeader(value = "secret", required = false) String secret,
                                @RequestBody(required = false) JSONObject jsonBody,
                                HttpServletRequest request, HttpServletResponse response) {
        return handle("homeEnter", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/homeSave", produces = {"application/json;charset=UTF-8"})
    public JSONObject homeSave(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        return handle("homeSave", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/homeUpgrade", produces = {"application/json;charset=UTF-8"})
    public JSONObject homeUpgrade(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("homeUpgrade", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/homeShopBuy", produces = {"application/json;charset=UTF-8"})
    public JSONObject homeShopBuy(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("homeShopBuy", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/productionHarvest", produces = {"application/json;charset=UTF-8"})
    public JSONObject productionHarvest(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        return handle("productionHarvest", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/productionRefresh", produces = {"application/json;charset=UTF-8"})
    public JSONObject productionRefresh(@RequestHeader(value = "secret", required = false) String secret,
                                        @RequestBody(required = false) JSONObject jsonBody,
                                        HttpServletRequest request, HttpServletResponse response) {
        return handle("productionRefresh", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/changeDefend", produces = {"application/json;charset=UTF-8"})
    public JSONObject changeDefend(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return handle("changeDefend", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/nextDay", produces = {"application/json;charset=UTF-8"})
    public JSONObject nextDay(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject jsonBody,
                              HttpServletRequest request, HttpServletResponse response) {
        return handle("nextDay", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/eventChoice", produces = {"application/json;charset=UTF-8"})
    public JSONObject eventChoice(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("eventChoice", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/switchMode", produces = {"application/json;charset=UTF-8"})
    public JSONObject switchMode(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        return handle("switchMode", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/eatFood", produces = {"application/json;charset=UTF-8"})
    public JSONObject eatFood(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject jsonBody,
                              HttpServletRequest request, HttpServletResponse response) {
        return handle("eatFood", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/giveUpGame", produces = {"application/json;charset=UTF-8"})
    public JSONObject giveUpGame(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody(required = false) JSONObject jsonBody,
                                 HttpServletRequest request, HttpServletResponse response) {
        return handle("giveUpGame", secret, jsonBody, request, response);
    }

    // ---- V3 商店族（2026-12-17 19:34 新抓包 2612171934 覆盖：此前未抓到） ----

    @PostMapping(value = "/sandboxV3/homeShopSell", produces = {"application/json;charset=UTF-8"})
    public JSONObject homeShopSell(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return handle("homeShopSell", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/shopSell", produces = {"application/json;charset=UTF-8"})
    public JSONObject shopSell(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        return handle("shopSell", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/shopBuy", produces = {"application/json;charset=UTF-8"})
    public JSONObject shopBuy(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject jsonBody,
                              HttpServletRequest request, HttpServletResponse response) {
        return handle("shopBuy", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/shopRefresh", produces = {"application/json;charset=UTF-8"})
    public JSONObject shopRefresh(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("shopRefresh", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV3/shopBuyRecruit", produces = {"application/json;charset=UTF-8"})
    public JSONObject shopBuyRecruit(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject jsonBody,
                                     HttpServletRequest request, HttpServletResponse response) {
        return handle("shopBuyRecruit", secret, jsonBody, request, response);
    }

    // =====================================================================================
    // 10 个 /sandboxPerm/sandboxV2 端点（沙洲遗闻 / SANDBOX_V2 / sandbox_1；2026-12-17 抓包新增）
    // =====================================================================================

    @PostMapping(value = "/sandboxV2/createGame", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2CreateGame(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/createGame", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/guideLoad", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2GuideLoad(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/guideLoad", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/battleStart", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2BattleStart(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/battleStart", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/battleFinish", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2BattleFinish(@RequestHeader(value = "secret", required = false) String secret,
                                     @RequestBody(required = false) JSONObject jsonBody,
                                     HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/battleFinish", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/extract", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2Extract(@RequestHeader(value = "secret", required = false) String secret,
                                @RequestBody(required = false) JSONObject jsonBody,
                                HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/extract", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/nextDay", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2NextDay(@RequestHeader(value = "secret", required = false) String secret,
                                @RequestBody(required = false) JSONObject jsonBody,
                                HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/nextDay", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/build", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2Build(@RequestHeader(value = "secret", required = false) String secret,
                              @RequestBody(required = false) JSONObject jsonBody,
                              HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/build", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/homeBuildSave", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2HomeBuildSave(@RequestHeader(value = "secret", required = false) String secret,
                                      @RequestBody(required = false) JSONObject jsonBody,
                                      HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/homeBuildSave", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/eventChoice", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2EventChoice(@RequestHeader(value = "secret", required = false) String secret,
                                    @RequestBody(required = false) JSONObject jsonBody,
                                    HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/eventChoice", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/sandboxV2/settleGame", produces = {"application/json;charset=UTF-8"})
    public JSONObject v2SettleGame(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject jsonBody,
                                   HttpServletRequest request, HttpServletResponse response) {
        return handle("sandboxV2/settleGame", secret, jsonBody, request, response);
    }

    // =====================================================================================
    // 主题端点（V2/V3 共用；同样一个端点一个方法）：/sandboxPerm/changeTopic、/sandboxPerm/pinTopic
    // =====================================================================================

    @PostMapping(value = "/changeTopic", produces = {"application/json;charset=UTF-8"})
    public JSONObject changeTopic(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody(required = false) JSONObject jsonBody,
                                  HttpServletRequest request, HttpServletResponse response) {
        return handle("changeTopic", secret, jsonBody, request, response);
    }

    @PostMapping(value = "/pinTopic", produces = {"application/json;charset=UTF-8"})
    public JSONObject pinTopic(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        return handle("pinTopic", secret, jsonBody, request, response);
    }

    // =====================================================================================
    // 兜底：sandboxV2 与其它未抓到的 /sandboxPerm 路径（安全空 delta，不 404/500）
    // =====================================================================================

    // 通配路径 = 斜杠 + 双星号（拆成字符串拼接写，避免源码里出现块注释起始符，静态扫描工具误判注释范围）
    @PostMapping(value = {"/" + "**"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject fallback(@RequestHeader(value = "secret", required = false) String secret,
                               @RequestBody(required = false) JSONObject jsonBody,
                               HttpServletRequest request, HttpServletResponse response) {
        String uri = request.getRequestURI();
        ArknightsApplication.LOGGER.info("[sandboxPerm] 未实现端点兜底 {}（返回空 delta） body={}", uri, jsonBody);
        JSONObject out = new JSONObject(true);
        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", new JSONObject(true));
        pdd.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", pdd);
        // 少数查询型端点可能期待 result 字段：统一给 0 无害
        out.put("result", 0);
        return out;
    }

    // =====================================================================================
    // 公共处理：secret → 账号 → 账号锁 → 锁内重读 → 引擎 → setUserData → 返回
    // =====================================================================================

    private JSONObject handle(String ep, String secret, JSONObject jsonBody,
                              HttpServletRequest request, HttpServletResponse response) {
        JSONObject result = new JSONObject(true);
        try {
            JSONObject body = normalizeBody(jsonBody);
            String ip = "";
            try {
                ip = ArknightsApplication.getIpAddr(request);
            } catch (Throwable ignored) {
            }
            ArknightsApplication.LOGGER.info("[/" + ip + "] /sandboxPerm/" + ep + " body={}", body);

            List<Account> accounts = userDao.queryAccountBySecret(secret);
            if (accounts == null || accounts.size() != 1) {
                result.put("result", 2);
                result.put("error", "无法查询到此账户");
                ArknightsApplication.LOGGER.warn("[sandboxPerm] {} 账户查询失败（secret 无效或重复）", ep);
                return result;
            }
            Account account = accounts.get(0);
            Long uid = account.getUid();
            synchronized (ArknightsApplication.userLock(uid)) {
                // 锁内重读，避免并发请求各自整份回写互相覆盖
                List<Account> fresh = userDao.queryAccountBySecret(secret);
                Account latest = (fresh != null && fresh.size() == 1) ? fresh.get(0) : account;
                JSONObject userData = JSONObject.parseObject(latest.getUser(), Feature.OrderedField);
                if (userData == null) {
                    userData = new JSONObject(true);
                }
                JSONObject resp;
                if (ep != null && ep.startsWith("sandboxV2/")) {
                    // 沙洲遗闻（SANDBOX_V2 / sandbox_1）走独立 V2 引擎：ep 去掉前缀
                    resp = com.hypergryph.arknights.game.sandbox.SandboxV2Engine.apply(
                            userData, ep.substring("sandboxV2/".length()), body);
                } else {
                    resp = SandboxV3Engine.apply(userData, ep, body);
                }
                // 若引擎返回错误（未改状态），不写库
                if (!isErrorResult(resp)) {
                    userDao.setUserData(uid, userData);
                } else {
                    ArknightsApplication.LOGGER.info("[sandboxPerm] {} 返回错误（未写库）: {}", ep, resp.toJSONString());
                }
                ArknightsApplication.LOGGER.info("[sandboxPerm] {} uid={} done respKeys={}", ep, uid,
                        resp == null ? "null" : resp.keySet().toString());
                return resp == null ? emptyDelta() : resp;
            }
        } catch (Throwable t) {
            ArknightsApplication.LOGGER.error("[sandboxPerm] {} 处理异常: {}", ep, t.toString(), t);
            JSONObject err = emptyDelta();
            err.put("result", 1);
            err.put("error", "sandbox handle error");
            return err;
        }
    }

    private static boolean isErrorResult(JSONObject resp) {
        if (resp == null || !resp.containsKey("result")) {
            return false;
        }
        try {
            return resp.getIntValue("result") != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static JSONObject emptyDelta() {
        JSONObject out = new JSONObject(true);
        JSONObject pdd = new JSONObject(true);
        pdd.put("modified", new JSONObject(true));
        pdd.put("deleted", new JSONObject(true));
        out.put("playerDataDelta", pdd);
        return out;
    }

    /** fastjson 归一化：@RequestBody 嵌套可能是 LinkedHashMap/ArrayList，统一转成 JSONObject/JSONArray（保留 null 值）。 */
    private static JSONObject normalizeBody(JSONObject src) {
        if (src == null) {
            return new JSONObject(true);
        }
        try {
            JSONObject out = JSONObject.parseObject(JSON.toJSONString(src, SerializerFeature.WriteMapNullValue,
                    SerializerFeature.DisableCircularReferenceDetect), Feature.OrderedField);
            return out == null ? new JSONObject(true) : out;
        } catch (Throwable t) {
            return new JSONObject(true);
        }
    }
}
