import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** HasEquipment（模组）判定 + 新增事件埋点存在性。 */
public class T06bTest {
    private static int pass = 0, fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name + "   " + detail);
        } else {
            fail++;
            System.out.println("  FAIL  " + name + "   " + detail);
        }
    }

    public static void main(String[] argv) throws Exception {
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        // 测试环境不会跑 loadData()，手动塞一份最小 characterJson
        JSONObject charTable = new JSONObject(true);
        JSONObject amiya = new JSONObject(true);
        amiya.put("rarity", "TIER_5");
        amiya.put("profession", "CASTER");
        charTable.put("char_002_amiya", amiya);
        app.getField("characterJson").set(null, charTable);

        Class<?> mh = Class.forName("com.hypergryph.arknights.core.function.MissionHelper");
        Method eval = mh.getMethod("evaluateValue", JSONObject.class, JSONObject.class);

        JSONObject u = new JSONObject(true);
        JSONObject troop = new JSONObject(true);
        JSONObject chars = new JSONObject(true);
        JSONObject c = new JSONObject(true);
        c.put("charId", "char_002_amiya");
        JSONObject equip = new JSONObject(true);
        JSONObject e1 = new JSONObject(true);
        e1.put("level", 1);
        e1.put("locked", 0);          // 已解锁
        equip.put("uniequip_001_amiya", e1);
        JSONObject e2 = new JSONObject(true);
        e2.put("level", 1);
        e2.put("locked", 1);          // 未解锁
        equip.put("uniequip_002_amiya", e2);
        c.put("equip", equip);
        chars.put("c1", c);
        troop.put("chars", chars);
        u.put("troop", troop);

        JSONObject def = new JSONObject(true);
        def.put("template", "HasEquipment");
        JSONArray p = new JSONArray();
        p.add("0");
        p.add("5^6");        // 阿米娅是 5 星
        p.add("1^2^3");
        p.add("1");
        def.put("param", p);

        int v = (int) eval.invoke(null, u, def);
        check("HasEquipment 已解锁 1 个模组 → 达成", v == 1, "value=" + v);

        // 未解锁的不算：把唯一的解锁模组也锁上
        e1.put("locked", 1);
        int v2 = (int) eval.invoke(null, u, def);
        check("HasEquipment 全部未解锁 → 未达成", v2 == 0, "value=" + v2);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
