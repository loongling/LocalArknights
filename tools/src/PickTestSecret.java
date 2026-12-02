import java.sql.*;

/** 取测试账号 10000000 的 secret（本机测试库），用于验证收藏接口。 */
public class PickTestSecret {
    public static void main(String[] a) throws Exception {
        String url = "jdbc:mysql://10.60.116.201:3306/arknights?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
        try (Connection c = DriverManager.getConnection(url, "ark", "Passwd")) {
            try (PreparedStatement p = c.prepareStatement(
                    "SELECT `uid`,`secret` FROM `account` WHERE `uid` IN (10000000,10000001) LIMIT 2")) {
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        System.out.println(r.getLong(1) + "\t" + r.getString(2));
                    }
                }
            }
        }
    }
}
