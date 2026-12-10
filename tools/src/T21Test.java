import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 第三阶段 #01：好友搜索 / ALREADY_SEND / 收到申请判定 / 蚀刻章转换。 */
public class T21Test {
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

    private static String src(String rel) throws Exception {
        return new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"), rel)), StandardCharsets.UTF_8);
    }

    public static void main(String[] argv) throws Exception {
        Class<?> social = Class.forName("com.hypergryph.arknights.game.social");

        System.out.println("== wireFriendStatus（Torappu.FriendStatus）==");
        Method wire = social.getDeclaredMethod("wireFriendStatus", JSONObject.class, long.class);
        wire.setAccessible(true);
        JSONObject friend = new JSONObject(true);
        JSONArray list = new JSONArray();
        JSONObject f1 = new JSONObject(true);
        f1.put("uid", "10000002");
        list.add(f1);
        friend.put("list", list);
        JSONArray reqs = new JSONArray();
        JSONObject r1 = new JSONObject(true);
        r1.put("uid", "10000003");
        r1.put("direction", 0);
        reqs.add(r1);
        JSONObject r2 = new JSONObject(true);
        r2.put("uid", "10000004");
        r2.put("direction", 1);
        reqs.add(r2);
        friend.put("request", reqs);

        check("已是好友 → 2 (ALREADY_ADD)", (int) wire.invoke(null, friend, 10000002L) == 2,
                "" + wire.invoke(null, friend, 10000002L));
        check("我发出申请 → 1 (ALREADY_SEND)", (int) wire.invoke(null, friend, 10000003L) == 1,
                "" + wire.invoke(null, friend, 10000003L));
        check("对方申请我 → 0 (NORMAL)", (int) wire.invoke(null, friend, 10000004L) == 0,
                "" + wire.invoke(null, friend, 10000004L));
        check("陌生人 → 0 (NORMAL)", (int) wire.invoke(null, friend, 99999999L) == 0, "");

        System.out.println("\n== hasIncomingFriendRequest（只认 direction==1）==");
        Method hasIn = social.getMethod("hasIncomingFriendRequest", JSONObject.class);
        check("request 含 direction=1 → true", (boolean) hasIn.invoke(null, friend), "");
        JSONObject onlySent = new JSONObject(true);
        JSONArray onlySentReqs = new JSONArray();
        JSONObject s1 = new JSONObject(true);
        s1.put("uid", "10000005");
        s1.put("direction", 0);
        onlySentReqs.add(s1);
        onlySent.put("request", onlySentReqs);
        check("只有我发出的（direction=0）→ false（发送方不该亮红点）",
                !(boolean) hasIn.invoke(null, onlySent), "");
        check("null → false", !(boolean) hasIn.invoke(null, (Object) null), "");
        JSONObject noReq = new JSONObject(true);
        check("没有 request 字段 → false", !(boolean) hasIn.invoke(null, noReq), "");

        System.out.println("\n== NameCardBuilder.buildFriendMedalBoard ==");
        Class<?> ncb = Class.forName("com.hypergryph.arknights.core.card.NameCardBuilder");
        Method conv = ncb.getMethod("buildFriendMedalBoard", JSONObject.class);
        JSONObject empty = (JSONObject) conv.invoke(null, (Object) null);
        check("null → type=EMPTY", "EMPTY".equals(empty.getString("type")), "");

        JSONObject custom = new JSONObject(true);
        custom.put("type", "CUSTOM");
        custom.put("custom", "AB12");
        JSONObject c1 = (JSONObject) conv.invoke(null, custom);
        check("CUSTOM 字符串索引 → custom.layout 数组",
                c1.getJSONObject("custom") != null
                        && c1.getJSONObject("custom").getJSONArray("layout").size() == 4,
                c1.toJSONString());

        JSONObject tmpl = new JSONObject(true);
        tmpl.put("type", "TEMPLATE");
        tmpl.put("template", "group_1");
        JSONObject t1 = (JSONObject) conv.invoke(null, tmpl);
        check("TEMPLATE 字符串 → template={groupId,medalList}",
                t1.getJSONObject("template") != null
                        && "group_1".equals(t1.getJSONObject("template").getString("groupId"))
                        && t1.getJSONObject("template").getJSONArray("medalList") != null,
                t1.toJSONString());

        System.out.println("\n== 源码断言 ==");
        String ss = src("../src/main/java/com/hypergryph/arknights/game/social.java");
        check("getSortListInfo 接入 searchPlayersSmart", ss.contains("searchPlayersSmart"), "");
        check("sendFriendRequest 去重", ss.contains("hasRequestFrom"), "");
        check("发送申请后同步目标红点", ss.contains("syncFriendRequestFlag(targetUid)"), "");
        check("buildPlayerProfile 复用 NameCardBuilder",
                ss.contains("NameCardBuilder\n                    .buildFriendDetail(uid, false)")
                        || ss.contains("buildFriendDetail(uid, false)"), "");
        check("有 /getNameCardWithStatus", ss.contains("/getNameCardWithStatus"), "");
        check("有 /setCardShowMedal", ss.contains("/setCardShowMedal"), "");

        String ud = src("../src/main/java/com/hypergryph/arknights/core/dao/userDao.java");
        check("userDao 有 searchPlayersSmart", ud.contains("searchPlayersSmart"), "");
        check("搜索用 ->> 解包（不再用 ->）",
                ud.contains("user ->> '$.status.nickName'"), "");
        check("搜索用 LOWER 不区分大小写", ud.contains("LOWER(user ->> '$.status.nickName')"), "");
        check("LIKE 通配符已转义", ud.contains("escapeLike"), "");

        String qs = src("../src/main/java/com/hypergryph/arknights/game/quest.java");
        check("starFriendAssistList 有填充", qs.contains("starFriendAssistList.add(entry)"), "");

        String acc = src("../src/main/java/com/hypergryph/arknights/game/account.java");
        check("account 有 calibrateFriendRequestFlag", acc.contains("calibrateFriendRequestFlag"), "");

        String ncbSrc = src("../src/main/java/com/hypergryph/arknights/core/card/NameCardBuilder.java");
        check("buildFriendDetail 用转换后的 medalBoard",
                ncbSrc.contains("buildFriendMedalBoard("), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
