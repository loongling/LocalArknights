import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #08 物品类型映射与入账路由（T=4/11/12/13/14）。 */
public class T08bTest {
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
        Method t = app.getMethod("checkCheckInItemType", String.class);

        System.out.println("== 新增类型映射 ==");
        Object[][] cases = {
                {"CLASSIC_SHD", 4}, {"EXTERMINATION_AGENT", 5}, {"ITEM_PACK", 2},
                {"VOUCHER_SKIN", 5}, {"VOUCHER_CGACHA", 3}, {"VOUCHER_MGACHA", 3},
                {"VOUCHER_FULL_POTENTIAL", 5}, {"LIMITED_TKT_GACHA_10", 3},
                {"FURN", 11}, {"CHAR_SKIN", 12}, {"EMOTICON_SET", 13},
                {"NAME_CARD_SKIN", 14},
        };
        for (Object[] c : cases) {
            int got = (int) t.invoke(null, c[0]);
            check(String.format("%-24s → %d", c[0], c[1]), got == (int) c[1], "got=" + got);
        }
        check("LGG_SHD 仍为 4", (int) t.invoke(null, "LGG_SHD") == 4, "");
        check("TKT_RECRUIT 仍为 3", (int) t.invoke(null, "TKT_RECRUIT") == 3, "");
        check("MATERIAL 仍为 2", (int) t.invoke(null, "MATERIAL") == 2, "");

        System.out.println("\n== T=4 入账（handleUserDataChange）==");
        Class<?> pa = Class.forName("com.hypergryph.arknights.core.work.processArray");
        Method change = pa.getMethod("handleUserDataChange",
                JSONObject.class, JSONObject.class, long.class, int.class);
        JSONObject user = new JSONObject(true);
        JSONObject status = new JSONObject(true);
        status.put("lggShard", 100);
        status.put("hggShard", 5);
        status.put("classicShard", 0);
        user.put("status", status);
        user.put("inventory", new JSONObject(true));
        user.put("building", new JSONObject(true));
        user.put("skin", new JSONObject(true));

        JSONObject obj = new JSONObject(true);
        obj.put("type", "LGG_SHD");
        obj.put("id", "4005");
        obj.put("count", 30);
        change.invoke(null, obj, user, 1L, 0);
        check("LGG_SHD → status.lggShard 100+30=130",
                user.getJSONObject("status").getIntValue("lggShard") == 130,
                "" + user.getJSONObject("status").getIntValue("lggShard"));

        obj.put("type", "CLASSIC_SHD");
        obj.put("count", 7);
        change.invoke(null, obj, user, 1L, 0);
        check("CLASSIC_SHD → status.classicShard 0+7=7",
                user.getJSONObject("status").getIntValue("classicShard") == 7,
                "" + user.getJSONObject("status").getIntValue("classicShard"));

        System.out.println("\n== T=11 家具 ==");
        obj = new JSONObject(true);
        obj.put("type", "FURN");
        obj.put("id", "furni_1");
        obj.put("count", 1);
        change.invoke(null, obj, user, 1L, 0);
        check("FURN → building.furniture.furni_1 = 1",
                user.getJSONObject("building").getJSONObject("furniture").getIntValue("furni_1") == 1,
                "");

        System.out.println("\n== T=12 时装 ==");
        obj = new JSONObject(true);
        obj.put("type", "CHAR_SKIN");
        obj.put("id", "char_002_amiya@skin_1");
        obj.put("count", 1);
        change.invoke(null, obj, user, 1L, 0);
        check("CHAR_SKIN → skin.characterSkins 记录",
                user.getJSONObject("skin").getJSONObject("characterSkins")
                        .getIntValue("char_002_amiya@skin_1") == 1, "");

        System.out.println("\n== T=13/14 兜底入 inventory ==");
        obj = new JSONObject(true);
        obj.put("type", "EMOTICON_SET");
        obj.put("id", "emote_1");
        obj.put("count", 2);
        change.invoke(null, obj, user, 1L, 0);
        check("EMOTICON_SET → inventory 不丢",
                user.getJSONObject("inventory").getIntValue("emote_1") == 2, "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
