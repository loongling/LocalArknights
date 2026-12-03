import com.alibaba.fastjson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 校验：只多了两个活动节点，其它字段一个都没变。 */
public class VerifyActivityAdd {
    static final String URL = "jdbc:mysql://10.60.116.201:3306/arknights?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    static final String BAK = "C:/javacode/LocalArknights/tools/backup_account_user_20261203_181831";

    static List<String> flatten(JSONObject o, String prefix, List<String> out) {
        for (String k : new TreeSet<>(o.keySet())) {
            Object v = o.get(k);
            String p = prefix.isEmpty() ? k : prefix + "." + k;
            if (v instanceof JSONObject) {
                flatten((JSONObject) v, p, out);
            } else {
                out.add(p + "=" + JSON.toJSONString(v));
            }
        }
        return out;
    }

    public static void main(String[] a) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, "ark", "Passwd");
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT `uid`, `user` FROM `account` ORDER BY `uid`")) {
            while (r.next()) {
                long uid = r.getLong(1);
                Path bak = Paths.get(BAK, uid + ".json");
                if (!Files.exists(bak)) {
                    continue;
                }
                JSONObject before = JSON.parseObject(new String(Files.readAllBytes(bak), StandardCharsets.UTF_8));
                JSONObject after = JSON.parseObject(r.getString(2));

                List<String> fb = flatten(before, "", new ArrayList<>());
                List<String> fa = flatten(after, "", new ArrayList<>());
                Set<String> sb = new TreeSet<>(fb), sa = new TreeSet<>(fa);

                Set<String> added = new TreeSet<>(sa);
                added.removeAll(sb);
                Set<String> removed = new TreeSet<>(sb);
                removed.removeAll(sa);

                System.out.println("uid=" + uid + "  叶子节点 " + sb.size() + " → " + sa.size());
                System.out.println("  新增 " + added.size() + " 项:");
                for (String x : added) {
                    System.out.println("    + " + (x.length() > 150 ? x.substring(0, 150) + "…" : x));
                }
                System.out.println("  丢失/被改 " + removed.size() + " 项" + (removed.isEmpty() ? "  ✓" : ":"));
                for (String x : removed) {
                    System.out.println("    - " + (x.length() > 150 ? x.substring(0, 150) + "…" : x));
                }
            }
        }
    }
}
