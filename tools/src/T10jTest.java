import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** #10 三.2 日志/错误文案乱码清理。 */
public class T10jTest {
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
        String src = new String(Files.readAllBytes(Paths.get(
                System.getProperty("user.dir"),
                "../src/main/java/com/hypergryph/arknights/game/building.java")), StandardCharsets.UTF_8);

        // 只允许「正则里的 个?」这一处带问号的中文字面量
        Pattern p = Pattern.compile("\"([^\"\\n]*[\\u4e00-\\u9fa5]\\?[^\"\\n]*)\"");
        Matcher m = p.matcher(src);
        List<String> left = new ArrayList<>();
        while (m.find()) {
            left.add(m.group(1));
        }
        check("只剩正则里的「个?」", left.size() == 1, left.toString());
        check("剩下的是订单上限正则",
                left.size() == 1 && left.get(0).contains("订单上限"), left.toString());

        // 关键日志已可读
        check("无人机恢复日志可读", src.contains("[building] 无人机恢复 {}/{}"), "");
        check("会客室线索交流日志可读", src.contains("会客室线索交流开始"), "");
        check("制造站容量日志可读", src.contains("制造站 {} 仓库容量"), "");
        check("贸易站出单日志可读", src.contains("贸易站出单 +{}"), "");
        check("错误消息「没有会客室」", src.contains("没有会客室"), "");
        check("错误消息「无此房间」", src.contains("无此房间: "), "");
        check("debug 放行日志可读", src.contains("debug 放行: "), "");

        // 功能性字符串不能被误改
        check("无人机关键词仍是「无人」", src.contains("desc.contains(\"无人\")"), "");
        check("订单上限正则保留 个?", src.contains("个?\\\\s*订单上限") || src.contains("个?\\s*订单上限"), "");

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
