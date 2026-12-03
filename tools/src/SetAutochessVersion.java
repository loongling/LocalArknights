import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 把 autochessPerm.latestVersion 从 V3_1 升到 V3_1_1（2.8.01 官服的值）。
 * 只改这一个字段，其余不动。
 *   java SetAutochessVersion           # 只检查
 *   java SetAutochessVersion --apply
 */
public class SetAutochessVersion {

    static final String URL = "jdbc:mysql://10.60.116.201:3306/arknights?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    static final String NEW_VER = "V3_1_1";
    static final String PATH = "$.autochessPerm.latestVersion";

    public static void main(String[] args) throws Exception {
        boolean apply = false;
        for (String a : args) {
            if ("--apply".equals(a)) {
                apply = true;
            }
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        Path bakDir = Paths.get("C:/javacode/LocalArknights/tools/backup_ac_ver_" + stamp);

        try (Connection c = DriverManager.getConnection(URL, "ark", "Passwd")) {
            System.out.println("当前各账号的 " + PATH + "：");
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT `uid`, JSON_UNQUOTE(JSON_EXTRACT(`user`, '" + PATH + "'))"
                         + " FROM `account` ORDER BY `uid`")) {
                while (r.next()) {
                    System.out.printf("  uid=%d  %s%n", r.getLong(1), r.getString(2));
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

            String sql = "UPDATE `account` SET `user` = JSON_SET(`user`, ?, ?)"
                    + " WHERE JSON_EXTRACT(`user`, ?) IS NOT NULL";
            try (PreparedStatement p = c.prepareStatement(sql)) {
                p.setString(1, PATH);
                p.setString(2, NEW_VER);
                p.setString(3, PATH);
                int n = p.executeUpdate();
                System.out.println("更新 " + PATH + " → " + NEW_VER + "，影响 " + n + " 行");
            }

            System.out.println("\n复核：");
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT `uid`, JSON_UNQUOTE(JSON_EXTRACT(`user`, '" + PATH + "'))"
                         + " FROM `account` ORDER BY `uid`")) {
                while (r.next()) {
                    System.out.printf("  uid=%d  %s%n", r.getLong(1), r.getString(2));
                }
            }
        }
    }
}
