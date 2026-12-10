import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/**
 * 离线逻辑测试：#13 自然回体结算 + #14 回收站推进。
 * 通过反射调用被测静态方法，不启动 Spring / MySQL。
 */
public class T13Test {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name + (detail.isEmpty() ? "" : "   " + detail));
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "   " + detail);
        }
    }

    private static Method m(Class<?> c, String name, Class<?>... args) throws Exception {
        Method mm = c.getDeclaredMethod(name, args);
        mm.setAccessible(true);
        return mm;
    }

    public static void main(String[] argv) throws Exception {
        System.out.println("== 1. quest.settleNaturalAp ==");
        Class<?> q = Class.forName("com.hypergryph.arknights.game.quest");
        Method settle = m(q, "settleNaturalAp", JSONObject.class, long.class);

        long now = 1_800_000_000L;
        // A: 1000 秒前，10/100 → +2，余数 280 保留
        JSONObject s = new JSONObject(true);
        s.put("ap", 10);
        s.put("maxAp", 100);
        s.put("lastApAddTime", now - 1000);
        settle.invoke(null, s, now);
        check("A 不满上限：+2 且保留余数", s.getIntValue("ap") == 12 && s.getLongValue("lastApAddTime") == now - 280,
                "ap=" + s.getIntValue("ap") + " last=" + s.getLongValue("lastApAddTime"));

        // B: 99/100，1000 秒前 → 回满，计时点归零到现在
        JSONObject b = new JSONObject(true);
        b.put("ap", 99);
        b.put("maxAp", 100);
        b.put("lastApAddTime", now - 1000);
        settle.invoke(null, b, now);
        check("B 到上限：回满且计时点=now", b.getIntValue("ap") == 100 && b.getLongValue("lastApAddTime") == now,
                "ap=" + b.getIntValue("ap") + " last=" + b.getLongValue("lastApAddTime"));

        // C: 已满体力，久未登录 → 不涨，计时点归零
        JSONObject c = new JSONObject(true);
        c.put("ap", 100);
        c.put("maxAp", 100);
        c.put("lastApAddTime", now - 100000);
        settle.invoke(null, c, now);
        check("C 满理智：不涨且计时点=now", c.getIntValue("ap") == 100 && c.getLongValue("lastApAddTime") == now,
                "ap=" + c.getIntValue("ap"));

        // D: 不足 360 秒 → 不涨、余数保持（lastApAddTime 不变）
        JSONObject d = new JSONObject(true);
        d.put("ap", 5);
        d.put("maxAp", 100);
        d.put("lastApAddTime", now - 100);
        settle.invoke(null, d, now);
        check("D 不足 6 分钟：不涨且计时点不动", d.getIntValue("ap") == 5 && d.getLongValue("lastApAddTime") == now - 100,
                "ap=" + d.getIntValue("ap"));

        System.out.println("\n== 2. building 回收站 ==");
        Class<?> bld = Class.forName("com.hypergryph.arknights.game.building");
        m(bld, "loadLayout").invoke(null);

        int cap3 = (int) m(bld, "recycleCapacity", int.class).invoke(null, 3);
        int total = (int) m(bld, "recycleTimeRequirement").invoke(null);
        long limit = (long) m(bld, "recycleBoostLimit").invoke(null);
        check("capacity(Lv3)=5", cap3 == 5, "cap=" + cap3);
        check("totalPoint=172800", total == 172800, "total=" + total);
        check("boostLimit=691200", limit == 691200L, "limit=" + limit);

        JSONObject node = (JSONObject) m(bld, "defaultRoomData", String.class, int.class, long.class)
                .invoke(null, "RECYCLE", 3, now);
        boolean fields = node.containsKey("curPoint") && node.containsKey("totalPoint")
                && node.containsKey("capacity") && node.containsKey("productList")
                && node.containsKey("boostRemainTime") && node.containsKey("poolId");
        check("defaultRoomData(RECYCLE) 字段齐全", fields, node.keySet().toString());

        // 推进：totalPoint 调小到 100；Lv3 基础速率 1.2 → 150s 走 180 点，产出 1 件后剩 80 点
        JSONObject r = (JSONObject) m(bld, "defaultRoomData", String.class, int.class, long.class)
                .invoke(null, "RECYCLE", 3, now - 150);
        r.put("state", 1);
        r.put("totalPoint", 100);
        r.put("curPoint", 0);
        m(bld, "advanceRecycle", JSONObject.class, int.class, long.class).invoke(null, r, 3, now);
        JSONArray pl = r.getJSONArray("productList");
        double expectCur = 150 * r.getDoubleValue("speed") - 100;
        check("150s 按 Lv3 速率产出 1 件并结转余点",
                pl != null && pl.size() == 1 && Math.abs(r.getDoubleValue("curPoint") - expectCur) < 0.01,
                "products=" + (pl == null ? -1 : pl.size()) + " cur=" + r.getDoubleValue("curPoint")
                        + " expect=" + expectCur + " speed=" + r.getDoubleValue("speed"));

        // 满仓停产：productList 达到容量（Lv3=5）→ state 应为 0 且不再增产
        JSONObject f = (JSONObject) m(bld, "defaultRoomData", String.class, int.class, long.class)
                .invoke(null, "RECYCLE", 3, now - 500);
        f.put("state", 1);
        f.put("totalPoint", 100);
        f.put("curPoint", 0);
        JSONArray full = new JSONArray();
        for (int i = 0; i < f.getIntValue("capacity"); i++) {
            JSONObject p = new JSONObject(true);
            p.put("itemId", "30012");
            p.put("count", 1);
            full.add(p);
        }
        f.put("productList", full);
        m(bld, "advanceRecycle", JSONObject.class, int.class, long.class).invoke(null, f, 3, now);
        check("满仓（capacity/capacity）停止生产",
                f.getIntValue("state") == 0 && f.getJSONArray("productList").size() == f.getIntValue("capacity"),
                "state=" + f.getIntValue("state") + " size=" + f.getJSONArray("productList").size()
                        + "/" + f.getIntValue("capacity"));

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
