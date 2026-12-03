import java.sql.*;

/** 找存用户数据的那张表及其列。 */
public class ShowUserTables {
    public static void main(String[] a) throws Exception {
        String url = "jdbc:mysql://10.60.116.201:3306/arknights?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
        try (Connection c = DriverManager.getConnection(url, "ark", "Passwd")) {
            DatabaseMetaData md = c.getMetaData();
            try (ResultSet t = md.getTables(c.getCatalog(), null, "%", new String[]{"TABLE"})) {
                while (t.next()) {
                    String name = t.getString("TABLE_NAME");
                    StringBuilder cols = new StringBuilder();
                    try (ResultSet r = md.getColumns(c.getCatalog(), null, name, "%")) {
                        while (r.next()) {
                            cols.append(r.getString("COLUMN_NAME")).append(':').append(r.getString("TYPE_NAME")).append(' ');
                        }
                    }
                    System.out.println(name + "  |  " + cols);
                }
            }
        }
    }
}
