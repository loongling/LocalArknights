import com.alibaba.fastjson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 修 autochessPerm：
 *   - 有 autochessPerm 的账号：只把 latestVersion 改成 V3_1_1
 *   - 完全没有 autochessPerm 的账号：整块从 defaultSyncData.json 补进去
 * 默认数据里的 latestVersion 已先行改成 V3_1_1。
 *   java FixAutochessVersion           # 只检查
 *   java FixAutochessVersion --apply
 */
public class FixAutochessVersion {

    static final String URL = "jdbc:mysql://10.60.116.201:3306/arknights?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    static final String DEFAULT_FILE = "C:/javacode/LocalArknights/LocalArknights_rootlocation/data/defaultSyncData.json";
    static final String NEW_VER = "V3_1_1";
    static final String ROOT = "$.autochessPerm";
    static final String VER = "$.autochessPerm.latestVersion";

    public static void main(String[] args) throws Exception {
        boolean apply = false;
        for (String a : args) {
            if ("--apply".equals(a)) {
                apply = true;
            }
        }

        JSONObject def = JSON.parseObject(new String(Files.readAllBytes(Paths.get(DEFAULT_FILE)), StandardCharsets.UTF_8));
        if (def.containsKey("user")) {
            def = def.getJSONObject("user");
        }
        JSONObject defAc = def.getJSONObject("autochessPerm");
        if (defAc == null) {
            System.err.println("defaultSyncData.json 里没有 autochessPerm");
            return;
        }
        System.out.println("默认数据 autochessPerm.latestVersion = " + defAc.getString("latestVersion")
                + "，字段数 " + defAc.size());

        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        Path bakDir = Paths.get("C:/javacode/LocalArknights/tools/backup_ac_fix_" + stamp);

        try (Connection c = DriverManager.getConnection(URL, "ark", "Passwd")) {
            System.out.println("\n当前状态：");
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT `uid`,"
                         + " JSON_EXTRACT(`user`, '" + ROOT + "') IS NOT NULL,"
                         + " JSON_UNQUOTE(JSON_EXTRACT(`user`, '" + VER + "'))"
                         + " FROM `account` ORDER BY `uid`")) {
                while (r.next()) {
                    System.out.printf("  uid=%d  有autochessPerm=%s  latestVersion=%s%n",
                            r.getLong(1), r.getBoolean(2), r.getString(3));
                }
            }

            if (!apply) {
                System.out.println("\n（只检查，未写入；加 --apply 执行）");
                return;
            }

            Files.createDirectories(bakDir);
            int dumped = 0;
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT `uid`, `user` FROM `account`")) {
                while (r.next()) {
                    String json = r.getString(2);
                    if (json != null) {
                        Files.write(bakDir.resolve(r.getLong(1) + ".json"), json.getBytes(StandardCharsets.UTF_8));
                        dumped++;
                    }
                }
            }
            System.out.println("\n已备份 " + dumped + " 个账号 → " + bakDir);

            // 1) 有 → 只改版本号
            String sql1 = "UPDATE `account` SET `user` = JSON_SET(`user`, ?, ?)"
                    + " WHERE JSON_EXTRACT(`user`, ?) IS NOT NULL";
            try (PreparedStatement p = c.prepareStatement(sql1)) {
                p.setString(1, VER);
                p.setString(2, NEW_VER);
                p.setString(3, ROOT);
                System.out.println("只改版本号：影响 " + p.executeUpdate() + " 行");
            }

            // 2) 没有 → 整块补（先建父节点再设值，MySQL 的 JSON_SET 不会自动建中间层）
            String sql2 = "UPDATE `account` SET `user` = JSON_SET(`user`, ?, CAST(? AS JSON))"
                    + " WHERE JSON_EXTRACT(`user`, ?) IS NULL";
            try (PreparedStatement p = c.prepareStatement(sql2)) {
                p.setString(1, ROOT);
                p.setString(2, defAc.toJSONString());
                p.setString(3, ROOT);
                System.out.println("整块补 autochessPerm：影响 " + p.executeUpdate() + " 行");
            }

            System.out.println("\n复核：");
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT `uid`,"
                         + " JSON_EXTRACT(`user`, '" + ROOT + "') IS NOT NULL,"
                         + " JSON_UNQUOTE(JSON_EXTRACT(`user`, '" + VER + "'))"
                         + " FROM `account` ORDER BY `uid`")) {
                while (r.next()) {
                    System.out.printf("  uid=%d  有autochessPerm=%s  latestVersion=%s%n",
                            r.getLong(1), r.getBoolean(2), r.getString(3));
                }
            }
        }
    }
}
