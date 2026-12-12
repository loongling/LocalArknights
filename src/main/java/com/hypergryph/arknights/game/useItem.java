package com.hypergryph.arknights.game;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.ArknightsApplication;
import com.hypergryph.arknights.core.dao.UserSnapshot;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/user"})
public class useItem {
    @PostMapping(value = {"/useItem"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useItemApi(@RequestHeader(value = "secret", required = false) String secret,
                                 @RequestBody JSONObject body, HttpServletResponse response,
                                 HttpServletRequest request) {
        return use(secret, body == null ? null : List.of(body), response);
    }

    /** 批量入口与单件共用一份存档快照，所有消耗及理智恢复只提交一次。 */
    @PostMapping(value = {"/useItems"}, produces = {"application/json;charset=UTF-8"})
    public JSONObject useItemsApi(@RequestHeader(value = "secret", required = false) String secret,
                                  @RequestBody JSONObject body, HttpServletResponse response,
                                  HttpServletRequest request) {
        Object entries = body == null ? null : body.get("items");
        return use(secret, entries instanceof List<?> list ? list : null, response);
    }

    private static JSONObject use(String secret, List<?> entries, HttpServletResponse response) {
        List<Account> accounts = userDao.queryAccountBySecret(secret);
        if (accounts.size() != 1) {
            return failure(2, "无法查询到此账户");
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
        if (entries == null || entries.isEmpty()) {
            return failure(1, "items 为空");
        }

        JSONObject user = JSONObject.parseObject(account.getUser());
        JSONArray items = new JSONArray();
        JSONObject consumable = new JSONObject(true);
        JSONObject modified = new JSONObject(true);
        long now = ArknightsApplication.getTimestamp();
        for (Object row : entries) {
            if (!(row instanceof Map<?, ?> entry)) {
                return failure(1, "消耗品参数无效");
            }
            String id = entry.get("itemId") instanceof String value ? value : null;
            String slot = entry.get("instId") == null ? null : entry.get("instId").toString();
            // 兼容省略数量的单件请求；显式 0、负值、小数或超出 int 范围均不得替换为 1。
            int count = entry.containsKey("cnt") ? positiveInt(entry.get("cnt")) : 1;
            JSONObject applied = applyUseItem(user, id, slot, count, now);
            if (applied.containsKey("error")) {
                return applied;
            }
            items.addAll(applied.getJSONArray("items"));
            JSONObject changes = applied.getJSONObject("modified");
            consumable.putAll(changes.getJSONObject("consumable"));
            modified.put("status", changes.getJSONObject("status"));
        }
        if (!UserSnapshot.trySave(account, user)) {
            return UserSnapshot.conflict();
        }
        modified.put("consumable", consumable);
        JSONObject delta = new JSONObject(true);
        delta.put("modified", modified);
        delta.put("deleted", new JSONObject(true));
        JSONObject result = new JSONObject(true);
        result.put("items", items);
        result.put("playerDataDelta", delta);
        return result;
    }

    private static JSONObject failure(int code, String message) {
        JSONObject error = new JSONObject(true);
        error.put("result", code);
        error.put("error", message);
        return error;
    }

    private static int positiveInt(Object raw) {
        try {
            return Math.max(0, Integer.parseInt(String.valueOf(raw)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static JSONObject applyUseItem(JSONObject user, String itemId, String instId, int cnt) {
        return applyUseItem(user, itemId, instId, cnt, ArknightsApplication.getTimestamp());
    }

    private static JSONObject applyUseItem(JSONObject user, String itemId, String instId, int cnt, long now) {
        if (user == null || itemId == null || itemId.isBlank() || instId == null || instId.isBlank() || cnt <= 0) {
            return failure(1, "消耗品参数无效");
        }
        JSONObject meta = ArknightsApplication.itemTable == null ? null
                : ArknightsApplication.itemTable.getJSONObject(itemId);
        String type = meta == null ? null : meta.getString("itemType");
        if (type != null && (type.startsWith("VOUCHER") || "OPTIONAL_VOUCHER_PICK".equals(type)
                || "ITEM_PACK".equals(type) || "MATERIAL_ISSUE_VOUCHER".equals(type))) {
            return failure(1, "该道具需要在仓库中使用: " + itemId + " (" + type + ")");
        }

        // 恢复值与时限来自同一份 item_table；无法确定效果时不能静默扣道具。
        JSONObject supplies = ArknightsApplication.apSupplies;
        JSONObject rule = supplies == null ? null : supplies.getJSONObject(itemId);
        if (!"AP_SUPPLY".equals(type) || rule == null || !itemId.equals(rule.getString("id"))
                || !(rule.get("hasTs") instanceof Boolean timed)) {
            return failure(1, "尚不支持该道具或缺少配置: " + itemId);
        }
        int amount = positiveInt(rule.get("ap"));
        if (amount == 0) {
            return failure(1, "无效的理智恢复量");
        }
        JSONObject consumable = user.getJSONObject("consumable");
        JSONObject stack = consumable == null ? null : consumable.getJSONObject(itemId);
        JSONObject slot = stack == null ? null : stack.getJSONObject(instId);
        if (slot == null) {
            return failure(1, "没有这个消耗品实例: " + itemId + "/" + instId);
        }
        if (timed) {
            try {
                if (Long.parseLong(slot.getString("ts")) <= now) {
                    return failure(1, "该理智补给已过期或缺少有效期限");
                }
            } catch (NumberFormatException e) {
                return failure(1, "该理智补给缺少有效期限");
            }
        }
        int have = positiveInt(slot.get("count"));
        if (have < cnt) {
            return failure(1, "数量不足: 有 " + have + "，要用 " + cnt);
        }
        JSONObject status = user.getJSONObject("status");
        if (status == null || status.get("ap") == null) {
            return failure(1, "缺少理智数据");
        }
        // 先在副本上结算自然恢复，校验失败时不改变计时器或库存。
        JSONObject next = new JSONObject(true);
        next.putAll(status);
        quest.settleNaturalAp(next, now);
        long gain = (long) amount * cnt;
        long total = next.getLongValue("ap") + gain;
        if (gain > Integer.MAX_VALUE || total > Integer.MAX_VALUE || total < 0) {
            return failure(1, "理智数值超出范围");
        }

        // 用尽后保留 count=0 的实例。增量按整个 itemId 的槽位表返回，deleted 为空。
        slot.put("count", have - cnt);
        JSONObject changedStatus = new JSONObject(true);
        changedStatus.put("ap", (int) total);
        changedStatus.put("lastApAddTime", next.getLongValue("lastApAddTime"));
        status.putAll(changedStatus);
        JSONObject changedConsumable = new JSONObject(true);
        changedConsumable.put(itemId, stack);
        JSONObject modified = new JSONObject(true);
        modified.put("consumable", changedConsumable);
        modified.put("status", changedStatus);

        JSONObject grant = new JSONObject(true);
        grant.put("type", "AP_GAMEPLAY");
        grant.put("id", "AP_GAMEPLAY");
        grant.put("count", (int) gain);
        JSONArray items = new JSONArray();
        items.add(grant);
        JSONObject out = new JSONObject(true);
        out.put("items", items);
        out.put("modified", modified);
        out.put("deleted", null);
        return out;
    }
}
