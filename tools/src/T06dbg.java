import com.alibaba.fastjson.*;
public class T06dbg {
    public static void main(String[] a) throws Exception {
        Class<?> app = Class.forName("com.hypergryph.arknights.ArknightsApplication");
        Object cj = app.getField("characterJson").get(null);
        System.out.println("characterJson null? " + (cj == null));
        if (cj != null) {
            JSONObject j = (JSONObject) cj;
            System.out.println("size=" + j.size());
            JSONObject amiya = j.getJSONObject("char_002_amiya");
            System.out.println("amiya=" + (amiya == null ? "null" : amiya.getString("rarity")));
        }
    }
}
