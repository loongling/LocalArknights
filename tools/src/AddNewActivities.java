import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 把 2.8 新活动补进 account.user（MySQL JSON 列），只加不改。
 *   java AddNewActivities            # 只检查
 *   java AddNewActivities --apply    # 执行（先备份每个账号的 user 列）
 *
 * 新增的两个活动（来自官服 _syncData.json）：
 *   activity.TYPE_ACT46SIDE.act46sre  = {"coin":0,"favorList":[],"game":null,"outerOpen":false,"monoStages":{}}
 *   activity.TYPE_ACT9D0.act56side    = {"coin":0,"favorList":["char_4152_morphs","char_4240_roland","char_4241_renatu"],"news":{}}
 */
public class AddNewActivities {

    static final String URL = "jdbc:mysql://10.60.116.201:3306/arknights?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    static final String USER = "ark";
    static final String PASS = "Passwd";

    static final String[][] ADDS = {
            {"$.activity.TYPE_ACT46SIDE.act46sre",
                    "{\"coin\":0,\"favorList\":[],\"game\":null,\"outerOpen\":false,\"monoStages\":{}}"},
            {"$.activity.TYPE_ACT9D0.act56side",
                    "{\"coin\":0,\"favorList\":[\"char_4152_morphs\",\"char_4240_roland\",\"char_4241_renatu\"],\"news\":{}}"},
    };

    public static void main(String[] args) throws Exception {
        boolean apply = false;
        for (String a : args) {
            if ("--apply".equals(a)) {
                apply = true;
            }
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        Path bakDir = Paths.get("C:/javacode/LocalArknights/tools/backup_account_user_" + stamp);

        try (Connection c = DriverManager.getConnection(URL, USER, PASS)) {
            int total = 0;
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT COUNT(*) FROM `account`")) {
                if (r.next()) {
                    total = r.getInt(1);
                }
            }
            System.out.println("account 行数: " + total);

            // 检查现状
            for (String[] add : ADDS) {
                String sql = "SELECT COUNT(*) FROM `account` WHERE JSON_EXTRACT(`user`, ?) IS NOT NULL";
                try (PreparedStatement p = c.prepareStatement(sql)) {
                    p.setString(1, add[0]);
                    try (ResultSet r = p.executeQuery()) {
                        if (r.next()) {
                            System.out.printf("  已有 %-46s : %d / %d%n", add[0], r.getInt(1), total);
                        }
                    }
                }
            }

            if (!apply) {
                System.out.println("\n（只检查，未写入；加 --apply 执行）");
                return;
            }

            // 备份
            Files.createDirectories(bakDir);
            int dumped = 0;
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT `uid`, `user` FROM `account`")) {
                while (r.next()) {
                    long uid = r.getLong(1);
                    String json = r.getString(2);
                    if (json != null) {
                        Files.write(bakDir.resolve(uid + ".json"), json.getBytes(StandardCharsets.UTF_8));
                        dumped++;
                    }
                }
            }
            System.out.println("\n已备份 " + dumped + " 个账号的 user → " + bakDir);

            // 逐条 JSON_SET（只在缺失时写，绝不覆盖已有值）
            // 注意：MySQL 的 JSON_SET 不会自动创建中间层对象，
            // 所以先把父节点 COALESCE 出来，再设子节点（同一条语句里左到右生效）
            for (String[] add : ADDS) {
                String path = add[0];
                int cut = path.lastIndexOf('.');
                String parent = cut > 2 ? path.substring(0, cut) : null;
                String sql;
                if (parent != null && parent.lastIndexOf('.') > 2) {
                    sql = "UPDATE `account` SET `user` = JSON_SET(`user`,"
                            + " ?, COALESCE(JSON_EXTRACT(`user`, ?), JSON_OBJECT()),"
                            + " ?, CAST(? AS JSON))"
                            + " WHERE JSON_EXTRACT(`user`, ?) IS NULL";
                } else {
                    sql = "UPDATE `account` SET `user` = JSON_SET(`user`, ?, CAST(? AS JSON))"
                            + " WHERE JSON_EXTRACT(`user`, ?) IS NULL";
                }
                try (PreparedStatement p = c.prepareStatement(sql)) {
                    if (parent != null && parent.lastIndexOf('.') > 2) {
                        p.setString(1, parent);
                        p.setString(2, parent);
                        p.setString(3, path);
                        p.setString(4, add[1]);
                        p.setString(5, path);
                    } else {
                        p.setString(1, path);
                        p.setString(2, add[1]);
                        p.setString(3, path);
                    }
                    int n = p.executeUpdate();
                    System.out.printf("  写入 %-46s 影响 %d 行%s%n", path, n,
                            parent != null && parent.lastIndexOf('.') > 2 ? "（含补父节点 " + parent + "）" : "");
                }
            }

            // 复核
            System.out.println("\n复核:");
            for (String[] add : ADDS) {
                String sql = "SELECT COUNT(*) FROM `account` WHERE JSON_EXTRACT(`user`, ?) IS NOT NULL";
                try (PreparedStatement p = c.prepareStatement(sql)) {
                    p.setString(1, add[0]);
                    try (ResultSet r = p.executeQuery()) {
                        if (r.next()) {
                            System.out.printf("  %-46s : %d / %d%n", add[0], r.getInt(1), total);
                        }
                    }
                }
            }
            // 抽样看一个账号
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery(
                         "SELECT `uid`, JSON_EXTRACT(`user`,'$.activity.TYPE_ACT46SIDE.act46sre'),"
                                 + " JSON_EXTRACT(`user`,'$.activity.TYPE_ACT9D0.act56side')"
                                 + " FROM `account` LIMIT 3")) {
                while (r.next()) {
                    System.out.println("  uid=" + r.getLong(1) + "  act46sre=" + r.getString(2)
                            + "  act56side=" + r.getString(3));
                }
            }
        }
    }
}
