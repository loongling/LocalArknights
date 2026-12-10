import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Method;

/** #13 制造站技能按 targets 精确匹配配方产品。 */
public class T13dTest {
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
        Class<?> b = Class.forName("com.hypergryph.arknights.game.building");
        b.getMethod("createRoomNode", String.class, int.class).invoke(null, "MANUFACTURE", 1);

        Method sum = b.getDeclaredMethod("sumBuffEfficiency", JSONObject.class, String.class, String.class);
        sum.setAccessible(true);
        Method ftype = b.getDeclaredMethod("manufactFormulaType", String.class);
        ftype.setAccessible(true);

        // 配方 1 = F_EXP，配方 4 = F_GOLD
        String t1 = (String) ftype.invoke(null, "1");
        String t4 = (String) ftype.invoke(null, "4");
        check("配方1 → F_EXP", "F_EXP".equals(t1), "got=" + t1);
        check("配方4 → F_GOLD", "F_GOLD".equals(t4), "got=" + t4);

        // char_286_cast3 的 manu_formula_spd[010] targets=[F_EXP]
        JSONObject tc = new JSONObject(true);
        tc.put("charId", "char_286_cast3");
        tc.put("evolvePhase", 0);
        tc.put("level", 30);

        double exp = (double) sum.invoke(null, tc, "MANUFACTURE", "F_EXP");
        double gold = (double) sum.invoke(null, tc, "MANUFACTURE", "F_GOLD");
        double none = (double) sum.invoke(null, tc, "MANUFACTURE", null);
        check("F_EXP 配方下 +0.30", Math.abs(exp - 0.30) < 1e-6, "exp=" + exp);
        check("F_GOLD 配方下不计入", Math.abs(gold) < 1e-9, "gold=" + gold);
        check("不限定 target 时计入（向后兼容）", Math.abs(none - 0.30) < 1e-6, "none=" + none);

        System.out.println("\n结果: PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
