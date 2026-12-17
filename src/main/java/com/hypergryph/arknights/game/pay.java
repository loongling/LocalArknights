package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.orderIdDao;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hypergryph.arknights.core.monthlycard.MonthlyCard.findGood;
import static com.hypergryph.arknights.core.work.checkAccount.checkAccount;
import static com.hypergryph.arknights.core.work.getProduct.diamondPriceOf;
import static com.hypergryph.arknights.core.work.getProduct.getCashGood;
import static com.hypergryph.arknights.core.work.getProduct.getProduct;
import static com.hypergryph.arknights.core.work.getProduct.isDiamondGood;
import static com.hypergryph.arknights.core.work.getProduct.spendDiamond;

@RestController
@RequestMapping({"/pay"})
public class pay {

    /** config.json 未配置 pay.time 时的兜底轮询次数（与默认 config 保持一致）。 */
    private static final int DEFAULT_REQUIRED_TIMES = 3;

    /**
     * config.json → pay 节点；serverConfig / pay 缺失或类型异常统一返回 null。
     *
     * <p>所有读取 pay 配置的入口都先过这里，避免启动未加载完配置时 {@code serverConfig.pay}
     * 为 null 直接抛 NPE（收银台卡死 / 500 的另一条路径）。
     */
    private static JSONObject payConfig() {
        try {
            JSONObject cfg = ArknightsApplication.serverConfig;
            return cfg == null ? null : cfg.getJSONObject("pay");
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[pay] 读取 serverConfig.pay 失败，按未配置处理: {}", e.toString());
            return null;
        }
    }

    /**
     * 判定"已支付"所需的轮询次数：客户端每调一次 /pay/order/v1/state 记一次 times，
     * {@code times >= requiredTimes} 即视为支付确认完成（config.json → pay.time）。
     */
    private static int requiredTimes() {
        try {
            JSONObject payCfg = payConfig();
            int time = payCfg == null ? 0 : payCfg.getIntValue("time");
            return time > 0 ? time : DEFAULT_REQUIRED_TIMES;
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[pay] 读取 pay.time 失败，按默认 {} 处理: {}",
                    DEFAULT_REQUIRED_TIMES, e.toString());
            return DEFAULT_REQUIRED_TIMES;
        }
    }

    /**
     * 最近「已确认发货」的订单号缓存（orderId → confirm 时间戳）。
     *
     * <p>confirmOrder 发货成功后会删除 orders 行；但 HGSDK 的支付链路是：
     * {@code /pay/order/v2/check/{payment} → /pay/order/v1/state?orderId=}，
     * 若客户端轮询（pollUnconfirmedOrders→confirmOrder）抢在 SDK 的 orderState 之前把订单核销掉，
     * 之后 state 查不到订单会返回 101（未支付）导致 SDK 重试 35s 后弹「支付结果获取超时」。
     * 记住已核销订单后，state/check 对这类订单直接回 {@code status:0}（已支付已回调），SDK 正常收尾。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> CONFIRMED_ORDERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long CONFIRMED_KEEP_MS = 15 * 60 * 1000L;

    private static void rememberConfirmed(String orderId) {
        if (orderId == null || orderId.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (CONFIRMED_ORDERS.size() > 4096) {
            CONFIRMED_ORDERS.entrySet().removeIf(e -> now - e.getValue() > CONFIRMED_KEEP_MS);
        }
        CONFIRMED_ORDERS.put(orderId, now);
    }

    private static boolean isRecentlyConfirmed(String orderId) {
        if (orderId == null || orderId.isEmpty()) {
            return false;
        }
        Long ts = CONFIRMED_ORDERS.get(orderId);
        return ts != null && System.currentTimeMillis() - ts <= CONFIRMED_KEEP_MS;
    }

    /** 首充双倍开关（config.json → pay.cashDoubleCount），配置缺失按关闭处理。 */
    private static boolean doubleCountEnabled() {
        try {
            JSONObject payCfg = payConfig();
            return payCfg != null && payCfg.getBooleanValue("cashDoubleCount");
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[pay] 读取 pay.cashDoubleCount 失败，按关闭处理: {}", e.toString());
            return false;
        }
    }

    /**
     * 首充双倍核销：同一充值档位（product_id）只生效一次。
     *
     * <p>核销标记写在 {@code status.firstChargeFlags}（客户端对 status 里多出来的未知键会忽略，
     * 见 MonthlyCard 类注释），键为 product_id，值为 1。
     *
     * @return true = 本次是首充，可享受双倍；false = 已核销过 / 参数非法
     */
    private static boolean markFirstChargeOnce(JSONObject status, String productId) {
        if (status == null || productId == null || productId.isEmpty()) {
            return false;
        }
        JSONObject flags = status.getJSONObject("firstChargeFlags");
        if (flags == null) {
            flags = new JSONObject(true);
            status.put("firstChargeFlags", flags);
        }
        if (flags.containsKey(productId)) {
            return false;
        }
        flags.put(productId, 1);
        return true;
    }

    private static JSONObject playerDelta(JSONObject modified) {
        JSONObject playerDataDelta = new JSONObject(true);
        playerDataDelta.put("modified", modified == null ? new JSONObject(true) : modified);
        playerDataDelta.put("deleted", new JSONObject(true));
        return playerDataDelta;
    }

    private static JSONObject statusDelta(JSONObject status) {
        JSONObject delta = new JSONObject(true);
        delta.put("androidDiamond", status.getIntValue("androidDiamond"));
        delta.put("iosDiamond", status.getIntValue("iosDiamond"));
        return delta;
    }

    @PostMapping(value = "/createOrder",
            produces = "application/json;charset=UTF-8")
    public JSONObject createOrder(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /pay/createOrder");
        ArknightsApplication.LOGGER.info("Received JSON: " + (JsonBody == null ? "{}" : JsonBody.toJSONString()));
        // secret 判空：缺失时直接给明确错误，避免后续 queryUidBySecret(null) / userLock(-1) 的歧义行为
        if (secret == null || secret.isEmpty()) {
            ArknightsApplication.LOGGER.warn("[pay] createOrder 缺少 secret，拒绝建单");
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("error", "账户验证失败");
            return err;
        }
        String GoodId = JsonBody == null ? null : JsonBody.getString("goodId");
        int storeId = JsonBody == null ? 0 : JsonBody.getIntValue("storeId");
        JSONObject product = getProduct(storeId);
        if (product == null) {
            ArknightsApplication.LOGGER.warn("[pay] createOrder 未知 storeId={} goodId={}", storeId, GoodId);
            JSONObject err = new JSONObject(true);
            err.put("result", 1);
            err.put("error", "商品不存在: storeId=" + storeId);
            return err;
        }
        int requiredTimes = requiredTimes();
        String productId = product.getString("product_id");
        String pName = product.getString("name");
        int price = product.getIntValue("price");
        String phone = userDao.queryPhoneBySecret(secret);
        long uid = userDao.queryUidBySecret(secret);
        long create_time = ArknightsApplication.getTimestamp();
        String orderId;
        // 账号级锁：清理挂单 + 生成唯一订单号 + 落库必须原子，避免并发下单撞号/误删
        synchronized (ArknightsApplication.userLock(uid)) {
            // 只清理「未支付」的废弃挂单；已支付但还没被 confirmOrder 发货的订单必须保留。
            // 旧实现最多只清一条，且删除条件过宽，会在玩家付款后、发货前把订单删掉（吞单）。
            int cleaned = orderIdDao.deleteUnpaidBySecret(secret, requiredTimes);
            if (cleaned > 0) {
                ArknightsApplication.LOGGER.info("[pay] createOrder 清理未支付挂单 {} 条（secret 尾号 {}）",
                        cleaned, tail(secret));
            }
            // 同一秒内重复下单时 order_id 会撞号：追加序号保证每个订单号唯一，避免 confirmOrder 取错单/删错单
            String baseOrderId = create_time + (phone == null ? "" : phone);
            orderId = baseOrderId;
            for (int seq = 1; orderIdDao.queryAllByOrderId(orderId) != null && seq < 1000; seq++) {
                orderId = baseOrderId + "-" + seq;
            }
            orderIdDao.UpdateTable(secret, orderId, GoodId, storeId, price, pName, 0, create_time);
        }

        JSONObject result = new JSONObject(true);
        JSONObject extension = new JSONObject();
        extension.put("appCode", "7318def77669979d");
        extension.put("amount", price);
        extension.put("productName", pName);
        JSONObject ext2 = new JSONObject();
        ext2.put("appStoreProductId", GoodId);
        ext2.put("harmonyProductId", GoodId);
        extension.put("uid", uid);
        extension.put("outOrderId", orderId);
        extension.put("ts", create_time);
        ext2.put("platform", 2);
        ext2.put("sign", "0cf6ed10808afa887cab5ab747e11e1e");
        extension.put("extension", ext2);
        result.put("orderId", orderId);
        result.put("extension", JSON.toJSONString(extension));
        result.put("result", 0);
        result.put("alertMinor", 0);
        result.put("playerDataDelta", playerDelta(new JSONObject()));

        ArknightsApplication.LOGGER.info("[pay] createOrder secret 尾号 {} 新订单 {}（{} / {}），已支付待确认订单保留",
                tail(secret), orderId, productId, GoodId);
        return result;
    };

    @GetMapping("/order/v1/state")
    public JSONObject getOrderState(@RequestParam(value = "orderId", required = false) String orderId,
                                    HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /pay/order/v1/state");
        JSONObject result = new JSONObject(true);
        // orderId 判空：缺失 / 空串时直接回 status=101，不让 Spring 抛 400、也不让下游 NPE
        if (orderId == null || orderId.trim().isEmpty()) {
            result.put("status", 101);
            result.put("msg", "订单不存在");
            ArknightsApplication.LOGGER.warn("[pay] order/v1/state 缺少 orderId 参数");
            return result;
        }
        orderId = orderId.trim();
        JSONObject order = orderIdDao.queryAllByOrderId(orderId);
        if (order == null) {
            // 已由 confirmOrder 核销（可能被 pollUnconfirmedOrders 抢先确认）→ 对 SDK 视为已支付已回调
            if (isRecentlyConfirmed(orderId)) {
                result.put("status", 0);
                result.put("msg", "已支付已回调");
                result.put("type", "A");
                result.put("data", new JSONObject());
                ArknightsApplication.LOGGER.info("[pay] order/v1/state 订单 {} 已核销 → status=0（SDK 收尾）", orderId);
                return result;
            }
            // 旧实现这里会直接 NPE 500（吞单/卡收银台的直接原因之一）
            result.put("status", 101);
            result.put("msg", "订单不存在");
            ArknightsApplication.LOGGER.warn("[pay] order/v1/state 查不到订单 {}", orderId);
            return result;
        }
        JSONObject data = new JSONObject();
        data.put("productName", order.getString("product_name"));
        data.put("amount", order.getInteger("price"));
        data.put("createTime", order.getLong("create_at"));
        data.put("productType", 2);
        data.put("appCode", "7318def77669979d");
        data.put("orderId", orderId);
        data.put("orderType", 0);
        data.put("pc", 1);
        result.put("data", data);
        result.put("type", "A");

        int requiredTimes = requiredTimes();
        if (order.getIntValue("times") < requiredTimes) {
            // 每轮询一次推进一格"支付进度"，累计到 requiredTimes 视为支付到账
            result.put("status", 101);
            result.put("msg", "未支付");
            orderIdDao.updateTimes(orderId);
            return result;
        }
        result.put("status", 0);
        result.put("msg", "已支付已回调");
        return result;
    }

    /**
     * HGSDK v2 支付结果查询（Android / PC 端 微信、支付宝、AppStore 支付轮询）。
     *
     * <pre>POST /pay/order/v2/check/wechat  {"orderId":"..."}
     * POST /pay/order/v2/check/alipay  {"orderId":"..."}</pre>
     *
     * <p>契约来自 HGSDK 反编译（旧版 APK smali `PayAction.checkOrder` / `PayAction$4` /
     * `Utils.getResponseFromJson`；PC 端 hgsdk.dll 同款路径 `SDKConst$UrlInfo.orderCheck = "/pay/order/v2/check/{payment}"`）：
     * <ul>
     *   <li>SDK POST body 只有 {@code {"orderId":"<orderId>"}}；</li>
     *   <li>回包按 {@code Utils$ResponseData {status:int, msg:String, type:String, data:String}} 解析；</li>
     *   <li>{@code status == 0} → SDK 紧接着 GET {@code /pay/order/v1/state?orderId=...}（orderState）拿最终结果；</li>
     *   <li>{@code status != 0} → SDK 立刻按 300101 (PAY_CHECK_ORDER_ERROR) 弹「支付结果提交失败」对话框，不再重试。</li>
     * </ul>
     *
     * <p>本服没有真实支付渠道，订单在 {@code /user/pay/order/v2/create/app_product/{alipay|wechat}}
     * 就已预置为已支付（{@code times >= requiredTimes}），所以「订单存在」即回 {@code status:0}，
     * 让 SDK 进入 orderState 轮询：已支付 → 立即 status=0 成功；未支付（PC 网页/扫码）→
     * {@code /pay/order/v1/state} 每次推进 times，累计到 {@code requiredTimes} 后 status=0 成功。
     * 订单不存在但刚被 confirmOrder 核销（poll 抢先）→ 同样回 {@code status:0}，state 也回 0 收尾；
     * 其它查不到的 orderId 回 {@code status:101}（SDK 按失败处理）。
     */
    @PostMapping(value = {"/order/v2/check/wechat", "/order/v2/check/alipay", "/order/v2/check/appstore"},
            produces = "application/json;charset=UTF-8")
    public JSONObject checkOrderV2(@RequestHeader(value = "secret", required = false) String secret,
                                   @RequestBody(required = false) JSONObject JsonBody,
                                   @RequestParam(value = "orderId", required = false) String orderIdParam,
                                   HttpServletRequest request, HttpServletResponse response) {
        String uri = request == null ? "" : request.getRequestURI();
        String payment = uri == null ? "" : uri.substring(uri.lastIndexOf('/') + 1);
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /pay/order/v2/check/" + payment
                + " body=" + (JsonBody == null ? "{}" : JsonBody.toJSONString()));

        String orderId = JsonBody == null ? null : JsonBody.getString("orderId");
        // 兼容 body 被包一层 {"body":"<json 字符串>"}（HGSDK 部分接口响应/请求会这样包）
        if ((orderId == null || orderId.isEmpty()) && JsonBody != null) {
            String wrapped = JsonBody.getString("body");
            if (wrapped != null && wrapped.trim().startsWith("{")) {
                try {
                    JSONObject inner = JSONObject.parseObject(wrapped);
                    orderId = inner == null ? null : inner.getString("orderId");
                } catch (Exception ignored) {
                }
            }
        }
        if ((orderId == null || orderId.isEmpty()) && orderIdParam != null) {
            orderId = orderIdParam;
        }
        if (orderId != null) {
            orderId = orderId.trim();
        }

        // SDK Utils$ResponseData：status(int) + msg(String) 必需；type 可选；data 为字符串（可空）
        JSONObject result = new JSONObject(true);
        result.put("status", 101);
        result.put("msg", "订单不存在");
        result.put("type", "A");
        result.put("data", "");

        if (orderId == null || orderId.isEmpty()) {
            result.put("msg", "缺少 orderId");
            ArknightsApplication.LOGGER.warn("[pay] order/v2/check/{} 缺少 orderId", payment);
            return result;
        }
        JSONObject order = orderIdDao.queryAllByOrderId(orderId);
        if (order == null && isRecentlyConfirmed(orderId)) {
            result.put("status", 0);
            result.put("msg", "已支付已回调");
            ArknightsApplication.LOGGER.info("[pay] order/v2/check/{} orderId={} 已核销 → status=0（SDK 成功收尾）",
                    payment, orderId);
            return result;
        }
        if (order == null) {
            ArknightsApplication.LOGGER.warn("[pay] order/v2/check/{} 查不到订单 {}", payment, orderId);
            return result;
        }
        // 订单存在 → status=0，交由 /pay/order/v1/state 返回最终支付状态（未付则 state 推进 times 并返回 101 重试）
        result.put("status", 0);
        result.put("msg", "ok");
        ArknightsApplication.LOGGER.info("[pay] order/v2/check/{} orderId={} → status=0（times={}/{}）",
                payment, orderId, order.getIntValue("times"), requiredTimes());
        return result;
    }

    /**
     * 确认订单并发货。
     *
     * <p>防吞单闭环（顺序不可颠倒）：
     * <ol>
     *   <li>按 orderId 查单（查不到直接返回，<b>不删表</b>）；</li>
     *   <li>校验订单归属 + {@code times >= requiredTimes}（确认已支付，否则拒发且<b>不删单</b>）；</li>
     *   <li>按订单行里的 store_id / good_id 定位商品（不依赖"账号最新一单"，避免多单串号）；</li>
     *   <li>发奖（源石充值做首充双倍核销；组合包先校验售罄/源石余额）→ 落库；</li>
     *   <li>最后才删除订单行；任何一步失败都保留订单，客户端可重试，不会吞单。</li>
     * </ol>
     */
    @PostMapping(
            value = "/confirmOrder",
            produces = "application/json;charset=UTF-8"
    )
    public JSONObject confirmOrder(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /pay/confirmOrder");
        ArknightsApplication.LOGGER.info("Received JSON: " + (JsonBody == null ? "{}" : JsonBody.toJSONString()));
        if (!checkAccount(secret)) {
            return new JSONObject();
        }
        JSONObject result = new JSONObject(true);
        result.put("result", 1);
        String orderId = JsonBody == null ? null : JsonBody.getString("orderId");
        if (orderId == null || orderId.isEmpty()) {
            // 兼容只带 secret 的调用：取该账号最近一笔订单（查到多单也不再乱删）
            List<JSONObject> orders = orderIdDao.queryAllListBySecret(secret);
            if (!orders.isEmpty()) {
                orderId = orders.get(orders.size() - 1).getString("order_id");
            }
        }
        if (orderId == null || orderId.isEmpty()) {
            result.put("error", "订单不存在");
            return result;
        }

        long uid = userDao.queryUidBySecret(secret);
        synchronized (ArknightsApplication.userLock(uid)) {
            // ---- 1. 查单 ----
            JSONObject order = orderIdDao.queryAllByOrderId(orderId);
            if (order == null) {
                result.put("error", "订单不存在或已发货");
                ArknightsApplication.LOGGER.warn("[pay] confirmOrder 订单 {} 不存在（可能已发货）", orderId);
                return result;
            }
            if (!Objects.equals(order.getString("secret"), secret)) {
                ArknightsApplication.LOGGER.warn("[pay] confirmOrder 越权：secret 尾号 {} 试图确认他人订单 {}",
                        tail(secret), orderId);
                result.put("error", "订单归属校验失败");
                return result;
            }

            // ---- 2. 确认已支付（未确认前绝不删单、绝不发货）----
            int requiredTimes = requiredTimes();
            int times = order.getIntValue("times");
            if (times < requiredTimes) {
                ArknightsApplication.LOGGER.warn("[pay] confirmOrder 拒绝未支付订单 {}（times={}/{}），保留订单",
                        orderId, times, requiredTimes);
                result.put("error", "订单尚未确认支付（" + times + "/" + requiredTimes + "）");
                return result;
            }

            // ---- 3. 按订单行定位商品，不依赖"账号最新一单" ----
            int storeId = order.getIntValue("store_id");
            String GoodId = order.getString("good_id");
            JSONObject product = getProduct(storeId);
            if (product == null) {
                result.put("error", "商品不存在: storeId=" + storeId);
                return result;
            }
            String productId = product.getString("product_id");
            int productType = ArknightsApplication.resolveGoodType(productId);

            List<Account> Accounts = userDao.queryAccountBySecret(secret);
            if (Accounts.size() != 1) {
                result.put("error", "无法查询到此账户");
                return result;
            }
            Account account = Accounts.get(0);
            JSONObject user = JSON.parseObject(account.getUser());
            JSONObject status = user.getJSONObject("status");
            if (status == null) {
                status = new JSONObject(true);
                user.put("status", status);
            }
            JSONObject modified = new JSONObject(true);
            JSONArray items = new JSONArray();

            if (productType == 0) {
                // ---- 现金充值：发至纯源石（双端同步入账，首充双倍只核销一次）----
                JSONObject cash = getCashGood(productId);
                if (cash == null) {
                    result.put("error", "未知充值档位: " + productId);
                    return result;
                }
                int normalAmount = cash.getIntValue("diamondNum") + cash.getIntValue("plusNum");
                int amount = normalAmount;
                boolean doubled = false;
                int doubleCount = cash.getIntValue("doubleCount");
                if (doubleCountEnabled() && doubleCount > 0 && markFirstChargeOnce(status, productId)) {
                    amount = doubleCount;
                    doubled = true;
                }
                if (amount <= 0) {
                    result.put("error", "充值档位数量异常: " + productId);
                    return result;
                }
                int android = status.getIntValue("androidDiamond") + amount;
                int ios = status.getIntValue("iosDiamond") + amount;
                status.put("androidDiamond", android);
                status.put("iosDiamond", ios);
                modified.put("status", statusDelta(status));

                JSONObject receiveItem = new JSONObject(true);
                // 官方 confirmOrder 回包：receiveItems.items[].id 是字符串 "4002"（legacy-ark confirm_result.json）
                receiveItem.put("id", "4002");
                receiveItem.put("count", amount);
                receiveItem.put("type", "DIAMOND");
                items.add(receiveItem);

                // 采购记录：官方 confirmOrder 会更新 shop.CASH.info（累计购买数量，见 legacy-ark confirm_result.json）
                JSONObject ushop = user.getJSONObject("shop");
                if (ushop == null) {
                    ushop = new JSONObject(true);
                    user.put("shop", ushop);
                }
                JSONObject cashNode = ushop.getJSONObject("CASH");
                if (cashNode == null) {
                    cashNode = new JSONObject(true);
                    ushop.put("CASH", cashNode);
                }
                JSONArray cashInfo = cashNode.getJSONArray("info");
                if (cashInfo == null) {
                    cashInfo = new JSONArray();
                    cashNode.put("info", cashInfo);
                }
                boolean cashFound = false;
                for (int ci = 0; ci < cashInfo.size(); ci++) {
                    JSONObject rec = cashInfo.getJSONObject(ci);
                    if (rec != null && GoodId != null && GoodId.equals(rec.getString("id"))) {
                        rec.put("count", rec.getIntValue("count") + 1);
                        cashFound = true;
                        break;
                    }
                }
                if (!cashFound) {
                    JSONObject rec = new JSONObject(true);
                    rec.put("id", GoodId);
                    rec.put("count", 1);
                    cashInfo.add(rec);
                }
                JSONObject cashDelta = new JSONObject(true);
                cashDelta.put("info", cashInfo);
                JSONObject shopDelta = new JSONObject(true);
                shopDelta.put("CASH", cashDelta);
                modified.put("shop", shopDelta);

                // ---- 4/5. 先落库发奖，成功后才删订单 ----
                JSONArray pmCash = com.hypergryph.arknights.core.function.MedalHelper
                        .syncAndPutDelta(user, modified, null);
                userDao.setUserData(account.getUid(), user);
                int deleted = orderIdDao.DelTable(orderId);
                // 记住已核销订单：SDK 的 check/orderState 可能在轮询确认之后才到，仍应视为已支付
                rememberConfirmed(orderId);
                if (deleted <= 0) {
                    ArknightsApplication.LOGGER.warn("[pay] confirmOrder 订单 {} 发货后回收行数为 0（可能并发已回收）",
                            orderId);
                }
                JSONObject receiveItems = new JSONObject();
                receiveItems.put("items", items);
                JSONArray orderIdList = new JSONArray();
                orderIdList.add(orderId);
                result.put("result", 0);
                result.put("goodId", GoodId);
                result.put("receiveItems", receiveItems);
                result.put("orderIdList", orderIdList);
                result.put("playerDataDelta", playerDelta(modified));
                if (pmCash != null && !pmCash.isEmpty()) {
                    result.put("pushMessage", pmCash);
                }
                ArknightsApplication.LOGGER.info("[pay] uid={} 订单 {} 发源石 {}（android={} ios={}，首充双倍={}）",
                        account.getUid(), orderId, amount, android, ios, doubled);
                return result;
            }

            if (productType == 1) {
                // ---- 组合包 / 月卡 ----
                JSONObject good = findGood(productId);
                if (good == null) {
                    result.put("error", "未知商品: " + productId);
                    ArknightsApplication.LOGGER.warn("[pay] confirmOrder 找不到商品 {}，保留订单 {}", productId, orderId);
                    return result;
                }
                String[] gpPath = com.hypergryph.arknights.core.shop.ShopPurchase.gpShopPath(productId);
                if (gpPath != null) {
                    String soldOut = com.hypergryph.arknights.core.shop.ShopPurchase
                            .checkAvailCount(good, user, gpPath, productId, 1);
                    if (soldOut != null) {
                        result.put("error", soldOut);
                        ArknightsApplication.LOGGER.warn("[pay] confirmOrder: {}，保留订单 {}", soldOut, orderId);
                        return result;
                    }
                }

                // 源石定价礼包（GPGoodList 里 currencyUnit=DIAMOND）必须双端同步扣源石，任一不足即拒绝
                if (isDiamondGood(good)) {
                    int cost = diamondPriceOf(good);
                    if (cost > 0 && !spendDiamond(status, cost)) {
                        result.put("error", "至纯源石不足：双端各需 " + cost
                                + "，当前 android=" + status.getIntValue("androidDiamond")
                                + " ios=" + status.getIntValue("iosDiamond"));
                        ArknightsApplication.LOGGER.warn("[pay] confirmOrder 源石不足，拒绝发货并保留订单 {}（{}）",
                                orderId, productId);
                        return result;
                    }
                    modified.put("status", statusDelta(status));
                }

                JSONArray granted = com.hypergryph.arknights.core.shop.GPGoodGrant
                        .grant(user, good, uid, modified);
                items = granted == null ? new JSONArray() : granted;

                JSONArray pmGp = com.hypergryph.arknights.core.function.MedalHelper
                        .syncAndPutDelta(user, modified, null);
                userDao.setUserData(uid, user);
                orderIdDao.DelTable(orderId);
                // 记住已核销订单（GP 组合包/月卡）：SDK 的 check/orderState 后到也视为已支付
                rememberConfirmed(orderId);

                JSONObject receiveItems = new JSONObject();
                receiveItems.put("items", items);
                result.put("result", 0);
                result.put("goodId", GoodId);
                result.put("receiveItems", receiveItems);
                result.put("playerDataDelta", playerDelta(modified));
                if (pmGp != null && !pmGp.isEmpty()) {
                    result.put("pushMessage", pmGp);
                }
                ArknightsApplication.LOGGER.info("[pay] uid={} 订单 {} 发放 {} 项，modified={}",
                        uid, orderId, items.size(), modified.toJSONString());
                return result;
            }

            result.put("error", "未知商品类型: " + productId);
            ArknightsApplication.LOGGER.warn("[pay] confirmOrder 未知商品类型 {}（订单 {}），保留订单",
                    productId, orderId);
            return result;
        }
    }

    @PostMapping(
            value = "/getUnconfirmedOrderIdList",
            produces = "application/json;charset=UTF-8"
    )
    public Map<String, Object> getUnconfirmOrderId(@RequestHeader(value = "secret", required = false)String secret,@RequestBody JSONObject JsonBody, HttpServletResponse response, HttpServletRequest request) {
        String clientIp = ArknightsApplication.getIpAddr(request);
        ArknightsApplication.LOGGER.info("[/" + clientIp + "] /pay/getUnconfirmedOrderIdList");
        ArknightsApplication.LOGGER.info("Received JSON: " + (JsonBody == null ? "{}" : JsonBody.toJSONString()));

        JSONObject result = new JSONObject(true); // true 保持字段顺序

        try {
            JSONArray orderIdArray = paidUnconfirmedOrderIds(secret);
            result.put("orderIdList", orderIdArray);

            // 4. 构建 pushMessage
            JSONArray pushMessageArray = buildPushMessage();
            result.put("pushMessage", pushMessageArray);

            // 5. 构建 playerDataDelta
            JSONObject playerDataDelta = buildPlayerDataDelta();
            result.put("playerDataDelta", playerDataDelta);

            ArknightsApplication.LOGGER.info("Response: " + result.toJSONString());

        } catch (Exception e) {
            ArknightsApplication.LOGGER.error("Error processing request", e);
            // 返回空数据
            result.put("orderIdList", new JSONArray());
            result.put("pushMessage", new JSONArray());
            result.put("playerDataDelta", buildEmptyPlayerDataDelta());
        }
        return result;
    }

    private JSONArray buildPushMessage() {
        JSONArray pushMessageArray = new JSONArray();

        JSONObject dataPayload = new JSONObject();
        dataPayload.put("content", "Welcome to Local Arknights!这是一个开源项目,如果你为它付费了,那你一定被骗了");
        dataPayload.put("loop", 3);
        dataPayload.put("majorVersion", "455");

        JSONObject payload = new JSONObject();
        payload.put("data", dataPayload.toJSONString());

        JSONObject pushItem = new JSONObject();
        pushItem.put("path", "flushAlerts");
        pushItem.put("payload", payload);

        pushMessageArray.add(pushItem);

        return pushMessageArray;
    }

    private JSONObject buildPlayerDataDelta() {
        JSONObject playerDataDelta = new JSONObject();
        playerDataDelta.put("modified", new JSONObject());
        playerDataDelta.put("deleted", new JSONObject());
        return playerDataDelta;
    }

    private JSONObject buildEmptyPlayerDataDelta() {
        JSONObject delta = new JSONObject();
        delta.put("modified", new JSONObject());
        delta.put("deleted", new JSONObject());
        return delta;
    }

    /**
     * 该账号「已支付但尚未确认发货」的订单号列表。
     *
     * <p>只读不删：轮询阶段绝不能删表，订单统一由 confirmOrder 发货成功后核销，
     * 否则客户端紧接着调 confirmOrder 会因查不到订单而 500（吞单）。
     */
    private static JSONArray paidUnconfirmedOrderIds(String secret) {
        JSONArray orderIds = new JSONArray();
        int requiredTimes = requiredTimes();
        for (JSONObject order : orderIdDao.queryAllListBySecret(secret)) {
            if (order == null) {
                continue;
            }
            String orderId = order.getString("order_id");
            if (orderId == null || orderId.isEmpty()) {
                continue;
            }
            if (order.getIntValue("times") >= requiredTimes) {
                orderIds.add(orderId);
            }
        }
        return orderIds;
    }

    private static String tail(String secret) {
        if (secret == null) {
            return "null";
        }
        return secret.length() <= 6 ? secret : secret.substring(secret.length() - 6);
    }

    /**
     * 未确认订单轮询（官服 / B 服客户端每几十秒调一次，抓包里出现 30 次）。
     * <pre>POST /pay/pollUnconfirmedOrders {} → {"orderList":[{"id":"<orderId>","type":"UNREDEEMED"}]}</pre>
     *
     * <p>客户端把 {@code orderList} 反序列化为 {@code List<UnconfirmedOrderInfo>}，而
     * {@code UnconfirmedOrderInfo = { id: string, type: UnconfirmedOrderSourceType{UNREDEEMED, PLATFORM} }}
     * （IL2CPP global-metadata 实测）。之前这里直接返回订单号字符串数组，客户端每次轮询都会抛
     * {@code Cannot convert "..." to Torappu.UnconfirmedOrderInfo}；修复后客户端
     * {@code UnconfirmedOrderConsumeSystem} 会拿 {@code UNREDEEMED} 的订单调 {@code /pay/confirmOrder} 领取。
     *
     * <p>只返回「已支付、待确认」的订单，不下发任何存档增量，也不删表。
     */
    @PostMapping(value = {"/pollUnconfirmedOrders"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject pollUnconfirmedOrders(@RequestHeader(value = "secret", required = false) String secret,
                                            HttpServletRequest request, HttpServletResponse response) {
        ArknightsApplication.LOGGER.info("[" + "/" + ArknightsApplication.getIpAddr(request)
                + "] /pay/pollUnconfirmedOrders");
        JSONObject result = new JSONObject(true);
        try {
            result.put("orderList", unconfirmedOrderInfos(secret));
        } catch (Exception e) {
            ArknightsApplication.LOGGER.warn("[pay] pollUnconfirmedOrders 查询失败: {}", e.toString());
            result.put("orderList", new JSONArray());
        }
        return result;
    }

    /**
     * 未确认订单对象列表：{@code [{"id": "<orderId>", "type": "UNREDEEMED"}]}（官方 UnconfirmedOrderInfo 形状）。
     * 「已支付未发货」订单属于 UNREDEEMED（未领取/未发货）→ 客户端会自动调 confirmOrder 领取。
     */
    private static JSONArray unconfirmedOrderInfos(String secret) {
        JSONArray out = new JSONArray();
        int requiredTimes = requiredTimes();
        for (JSONObject order : orderIdDao.queryAllListBySecret(secret)) {
            if (order == null) {
                continue;
            }
            String orderId = order.getString("order_id");
            if (orderId == null || orderId.isEmpty()) {
                continue;
            }
            if (order.getIntValue("times") >= requiredTimes) {
                JSONObject info = new JSONObject(true);
                info.put("id", orderId);
                info.put("type", "UNREDEEMED");
                out.add(info);
            }
        }
        return out;
    }

}
