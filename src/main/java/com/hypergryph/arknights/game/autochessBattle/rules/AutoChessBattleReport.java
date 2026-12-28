package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 311（自战结束）/ 313（协防结束）上报的规则输入（lead 在 {@code AutoChessBattleServer} 解析 311/313 后填充）。
 *
 * <p><b>参数约定</b>（与 ac-data 核对的公式一致）：
 * <ul>
 *   <li><b>普通回合</b>：漏怪数 {@code counted = counted>=0 ? counted : escapedIds.size()+escapedTokenIds.size()}；
 *       {@code hpCost>=0} 时直接用 {@code hpCost} 作为漏怪数（313/客户端已算好）；损失 = {@code min(lpCapPerRound=10, counted)}。
 *       每只漏怪扣 1 LP（普通怪 lpr 恒 1，不用 lpr 字段）。</li>
 *   <li><b>Boss / 隐秘回合</b>：团队 LP 合并。漏怪损失优先取 {@code escapedLpr>=0}（上报漏怪的 lpr 合计，普通怪 1 /
 *       Boss {@code bosses[].lpr} / {@code enemies[].stats.lpr}），否则 {@code hpCost>=0}，否则退回 {@code min(10, counted)}（MVP 兜底，
 *       <b>[ASSUMED]</b>）；不受 lpCapPerRound 限制。加时 = {@code bossTimeoutHpCost} +
 *       {@code floor(bossOvertimeSeconds - bossOvertimeAfter) * drainPerSec}（>150 秒后每真实秒 1 点，[ASSUMED] 按真实秒）。
 *       团队损失按剩余团队 LP 等比例（最大余数法）回写各存活玩家。</li>
 *   <li><b>Boss 血量</b>：{@code bossHp>=0} 时以其为剩余血量；否则 {@code bossDamage>0} 时从共享池扣减；
 *       {@code bossDefeated} 或剩余 ≤0 → 本回合 Boss 被击败。</li>
 * </ul>
 */
public final class AutoChessBattleReport {
    /** 上报回合（-1 = 使用对局当前回合）。 */
    public int round = -1;
    /** 311 escapedInstIds / 313 escapedEnemies 的 instId。 */
    public List<Integer> escapedIds = new ArrayList<>();
    /** 漏掉的召唤物 instId（计入 counted，每只 1 LP）。 */
    public List<Integer> escapedTokenIds = new ArrayList<>();
    /** 击杀记录（仅统计/透传；可为空）。 */
    public List<Integer> killedInstIds = new ArrayList<>();
    /** 显式漏怪 LP 损失（313 的 hpCost / 客户端上报；-1 = 由漏怪数推导）。 */
    public int hpCost = -1;
    /** 显式计入的漏怪条数（-1 = 由 escapedIds+escapedTokenIds 推导；普通回合每只 1 LP）。 */
    public int counted = -1;
    /** Boss 轮：上报漏怪的 lpr 合计（-1 = 未提供；普通怪 1、Boss lpr、enemies[].stats.lpr）。 */
    public int escapedLpr = -1;
    /** Boss 加时：真实秒（-1 = 未提供；> bossOvertimeAfter(150) 后每秒扣 drainPerSec）。 */
    public int bossOvertimeSeconds = -1;
    /** Boss 加时：显式扣的 LP（例如客户端上报的超时扣血）。 */
    public int bossTimeoutHpCost = 0;
    /** 上报的 Boss 剩余血量（-1 = 未上报）。 */
    public int bossHp = -1;
    /** 本次上报对 Boss 造成的伤害（bossHp 未提供时从共享池扣）。 */
    public int bossDamage = 0;
    /** Boss 已被击败（客户端/311 明确给出）。 */
    public boolean bossDefeated = false;
    /** 完美作战覆盖（null = 按 counted==0 && loss==0 推导）。 */
    public Boolean perfect;
    /** 本回合自己战斗有漏怪（即使之后被联防/协战救回 killed 完，完美连胜也要清零）。 */
    public boolean leaked = false;
    /** 来源："311"（自战）| "313"（协防）| "manual"。 */
    public String source = "311";

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        o.put("round", round);
        JSONArray a = new JSONArray();
        a.addAll(escapedIds);
        o.put("escapedIds", a);
        JSONArray b = new JSONArray();
        b.addAll(escapedTokenIds);
        o.put("escapedTokenIds", b);
        JSONArray c = new JSONArray();
        c.addAll(killedInstIds);
        o.put("killedInstIds", c);
        o.put("hpCost", hpCost);
        o.put("counted", counted);
        o.put("escapedLpr", escapedLpr);
        o.put("bossOvertimeSeconds", bossOvertimeSeconds);
        o.put("bossTimeoutHpCost", bossTimeoutHpCost);
        o.put("bossHp", bossHp);
        o.put("bossDamage", bossDamage);
        o.put("bossDefeated", bossDefeated);
        if (perfect != null) {
            o.put("perfect", perfect);
        }
        o.put("leaked", leaked);
        o.put("source", source);
        return o;
    }

    public static AutoChessBattleReport fromJson(JSONObject o) {
        AutoChessBattleReport r = new AutoChessBattleReport();
        if (o == null) {
            return r;
        }
        r.round = o.containsKey("round") ? o.getIntValue("round") : -1;
        r.escapedIds = intList(o.getJSONArray("escapedIds"));
        r.escapedTokenIds = intList(o.getJSONArray("escapedTokenIds"));
        r.killedInstIds = intList(o.getJSONArray("killedInstIds"));
        r.hpCost = o.containsKey("hpCost") ? o.getIntValue("hpCost") : -1;
        r.counted = o.containsKey("counted") ? o.getIntValue("counted") : -1;
        r.escapedLpr = o.containsKey("escapedLpr") ? o.getIntValue("escapedLpr") : -1;
        r.bossOvertimeSeconds = o.containsKey("bossOvertimeSeconds") ? o.getIntValue("bossOvertimeSeconds") : -1;
        r.bossTimeoutHpCost = o.getIntValue("bossTimeoutHpCost");
        r.bossHp = o.containsKey("bossHp") ? o.getIntValue("bossHp") : -1;
        r.bossDamage = o.getIntValue("bossDamage");
        r.bossDefeated = o.getBooleanValue("bossDefeated");
        r.perfect = o.containsKey("perfect") ? o.getBooleanValue("perfect") : null;
        r.leaked = o.getBooleanValue("leaked");
        r.source = o.getString("source") == null ? "311" : o.getString("source");
        return r;
    }

    private static List<Integer> intList(JSONArray a) {
        List<Integer> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.size(); i++) {
                if (a.get(i) instanceof Number) {
                    out.add(a.getIntValue(i));
                }
            }
        }
        return out;
    }
}
