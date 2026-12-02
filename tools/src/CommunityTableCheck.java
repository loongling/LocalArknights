import java.sql.*;

/** 用裸 JDBC 验证 communityDao 的 DDL / upsert / select 语句在真库上成立。 */
public class CommunityTableCheck {

    static final String URL = "jdbc:mysql://10.60.116.201:3306/arknights"
            + "?useSSL=false&useUnicode=true&characterEncoding=utf-8"
            + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    static final String USER = "ark";
    static final String PASS = "Passwd";

    public static void main(String[] a) throws Exception {
        try (Connection c = DriverManager.getConnection(URL, USER, PASS)) {
            System.out.println("连接 OK: " + c.getMetaData().getDatabaseProductVersion());

            String ddl = "CREATE TABLE IF NOT EXISTS `community` (\n"
                    + "  `uid`       BIGINT NOT NULL COMMENT '玩家 uid',\n"
                    + "  `likePosts` TEXT   NULL     COMMENT '收藏/点赞过的帖子 id（JSON 数组）',\n"
                    + "  PRIMARY KEY (`uid`)\n"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;";
            try (Statement s = c.createStatement()) {
                s.executeUpdate(ddl);
                System.out.println("CREATE TABLE OK");
            }

            System.out.println("\n表结构:");
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SHOW COLUMNS FROM `community`")) {
                while (r.next()) {
                    System.out.printf("  %-10s %-12s null=%s key=%s%n",
                            r.getString("Field"), r.getString("Type"),
                            r.getString("Null"), r.getString("Key"));
                }
            }

            String upsert = "INSERT INTO `community` (`uid`,`likePosts`) VALUES (?,?) "
                    + "ON DUPLICATE KEY UPDATE `likePosts` = VALUES(`likePosts`)";
            long testUid = 9999990001L;
            try (PreparedStatement p = c.prepareStatement(upsert)) {
                p.setLong(1, testUid);
                p.setString(2, "[\"post-A\",\"post-B\"]");
                p.executeUpdate();
                System.out.println("\nUPSERT OK（写入 [post-A, post-B]）");
            }
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT `likePosts` FROM `community` WHERE `uid` = ? LIMIT 1")) {
                p.setLong(1, testUid);
                try (ResultSet r = p.executeQuery()) {
                    if (r.next()) {
                        System.out.println("SELECT OK: " + r.getString(1));
                    }
                }
            }
            try (PreparedStatement p = c.prepareStatement("DELETE FROM `community` WHERE `uid` = ?")) {
                p.setLong(1, testUid);
                System.out.println("清理测试行: " + p.executeUpdate() + " 行");
            }
        }
    }
}
