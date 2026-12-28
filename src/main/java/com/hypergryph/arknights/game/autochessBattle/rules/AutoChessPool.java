package com.hypergryph.arknights.game.autochessBattle.rules;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * 共享有限棋池（全队共用；对上游 {@code server/match/pool.js SharedPool} 的 Java 重写）。
 *
 * <p>模型：
 * <ul>
 *   <li>每个可见（非隐藏/非自选/非 DIY）且未被本局禁用的基础干员有 {@code cap} 份
 *       （{@code config.economy.poolCopies[tier]}：T1 12/T2 14/T3 18/T4 16/T5 8/T6 5；联机 ×2；支持按 id 覆盖）。</li>
 *   <li>{@code left = cap − 占用}（可为负：商店已展示的卡仍可购买 → 透支；未来 roll 只取 {@code left > 0} 的棋）。</li>
 *   <li>持有：普通棋占 1 份，精英占 3 份（{@code goldenCopies}）；每件持有物记住 {@code poolCopies}，卖出/淘汰/销毁按实际份数归还。</li>
 *   <li><b>copy-weighted</b> roll：每个棋位从“剩余份数”里均匀抽 1 份（同轮可重复）。抽卡序列 = {@code visibleChess} 字典序，
 *       累加 {@code left} 后按 {@code rng.next()*Σleft} 落点（与上游逐位一致）。</li>
 * </ul>
 * 序列化：{@link #toJson()} / {@link #fromJson(JSONObject)}（保留负的 left，以便重连后续跑）。
 */
public final class AutoChessPool {
    public static final class Entry {
        public String baseId = "";
        public int cap;
        public int left;
        public int tier;

        public Entry() {
        }

        public Entry(String baseId, int cap, int left, int tier) {
            this.baseId = baseId;
            this.cap = cap;
            this.left = left;
            this.tier = tier;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("cap", cap);
            o.put("left", left);
            o.put("tier", tier);
            return o;
        }
    }

    /** 池内棋（插入顺序 = visibleChess 字典序，roll 依赖此顺序）。 */
    public final Map<String, Entry> entries = new LinkedHashMap<>();
    /** 本局禁用的基础干员（升序）。 */
    public final Set<String> banned = new TreeSet<>();

    public AutoChessPool() {
    }

    /** 由数据 + 模式 + 禁用列表建池（只收 visibleChess 中 cap>0 且未禁用的）。 */
    public static AutoChessPool create(AutoChessData gd, String modeId, Collection<String> banned) {
        AutoChessPool pool = new AutoChessPool();
        Set<String> ban = banned == null ? new TreeSet<>() : new TreeSet<>(banned);
        pool.banned.addAll(ban);
        for (String id : gd.visibleChess()) {
            if (ban.contains(id) || !gd.isPlayableChess(id)) {
                continue;                       // 无角色数据/模型（如 char_1037_amiya3）不进池，避免商店/道具召出卡死
            }
            int cap = gd.poolCopies(modeId, id);
            if (cap <= 0) {
                continue;
            }
            pool.entries.put(id, new Entry(id, cap, cap, gd.tierOf(id)));
        }
        return pool;
    }

    /**
     * 2026-12-22：把房间 831 选中的自定义队伍（DIY）加入共享棋池（character 池）。
     * 与普通棋完全同规则：按 tier 受商店等级限制、按份数 copy-weighted 随机出店、可被购买/合成/售出归还；
     * 不强制上架、不轮换。已存在 / cap≤0 忽略。
     */
    public void addEntry(String baseId, int cap, int tier) {
        if (baseId == null || baseId.isEmpty() || cap <= 0 || entries.containsKey(baseId)) {
            return;
        }
        entries.put(baseId, new Entry(baseId, cap, cap, tier));
    }

    public boolean has(String baseId) {
        return entries.containsKey(baseId);
    }

    public int cap(String baseId) {
        Entry e = entries.get(baseId);
        return e == null ? 0 : e.cap;
    }

    /** 对外可见的剩余份数（负值截为 0）。 */
    public int left(String baseId) {
        Entry e = entries.get(baseId);
        return e == null ? 0 : Math.max(0, e.left);
    }

    /** 原始 left（可为负；诊断/序列化用）。 */
    public int rawLeft(String baseId) {
        Entry e = entries.get(baseId);
        return e == null ? 0 : e.left;
    }

    /**
     * 取 n 份。{@code overdraw=false} 时最多取到剩余（负值截 0）；{@code overdraw=true}（购买已展示的卡/合成补差）
     * 直接扣，允许 left 变负。返回实际取的份数（不在池/空池/非正 n → 0）。
     */
    public int take(String baseId, int n, boolean overdraw) {
        Entry e = entries.get(baseId);
        if (e == null || n <= 0) {
            return 0;
        }
        int k = overdraw ? n : Math.min(Math.max(0, e.left), n);
        e.left -= k;
        return k;
    }

    /** 归还 n 份（不超过 cap；返回实际归还数）。 */
    public int give(String baseId, int n) {
        Entry e = entries.get(baseId);
        if (e == null || n <= 0) {
            return 0;
        }
        int k = Math.min(e.cap - e.left, n);
        if (k < 0) {
            k = 0;
        }
        e.left += k;
        return k;
    }

    /** 棋池剩余份数的 tier 占比（仅 tier ≤ maxTier 且 left>0；键升序）。 */
    public Map<Integer, Double> tierShares(int maxTier) {
        Map<Integer, Integer> t = new java.util.TreeMap<>();
        int total = 0;
        for (Entry e : entries.values()) {
            if (e.tier > maxTier || e.left <= 0) {
                continue;
            }
            t.merge(e.tier, e.left, Integer::sum);
            total += e.left;
        }
        Map<Integer, Double> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> en : t.entrySet()) {
            out.put(en.getKey(), total > 0 ? (double) en.getValue() / total : 0.0);
        }
        return out;
    }

    /**
     * 按份数加权抽 1 个基础棋子 id（copy-weighted）。
     *
     * @param rng      rngShop 流
     * @param maxTier  商店等级（tier ≤ maxTier）
     * @param exactTier 非 null 时只抽该 tier（晋升奖励用）
     * @param filter    额外过滤（可 null）；为 null 时允许全部
     * @return 基础棋子 id；没有可抽的返回 null
     */
    public String roll(AutoChessRng rng, int maxTier, Integer exactTier, Predicate<String> filter) {
        List<Entry> el = new ArrayList<>();
        int total = 0;
        for (Entry e : entries.values()) {
            if (e.left <= 0) {
                continue;
            }
            if (exactTier != null ? e.tier != exactTier : e.tier > maxTier) {
                continue;
            }
            if (filter != null && !filter.test(e.baseId)) {
                continue;
            }
            el.add(e);
            total += e.left;
        }
        if (total <= 0) {
            return null;
        }
        double r = rng.next() * total;
        for (Entry e : el) {
            r -= e.left;
            if (r < 0) {
                return e.baseId;
            }
        }
        return el.get(el.size() - 1).baseId;
    }

    /** 便捷：按当前商店等级抽（无额外过滤）。 */
    public String roll(AutoChessRng rng, int maxTier) {
        return roll(rng, maxTier, null, null);
    }

    /** 剩余总份数（负值截 0）。 */
    public int totalLeft() {
        int n = 0;
        for (Entry e : entries.values()) {
            n += Math.max(0, e.left);
        }
        return n;
    }

    /**
     * 快照：{@code entries} 用<strong>有序数组</strong>（[{id,cap,left,tier}, ...]）保存 —— roll 的抽样顺序 = entries 插入顺序
     * （= visibleChess 字典序），若用 JSONObject 存会被 HashMap 打乱导致重连后商店抽卡顺序与上游不一致。
     */
    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        JSONArray es = new JSONArray();
        for (Map.Entry<String, Entry> en : entries.entrySet()) {
            Entry e = en.getValue();
            JSONObject row = new JSONObject();
            row.put("id", e.baseId);
            row.put("cap", e.cap);
            row.put("left", e.left);
            row.put("tier", e.tier);
            es.add(row);
        }
        o.put("entries", es);
        JSONArray b = new JSONArray();
        b.addAll(banned);
        o.put("banned", b);
        return o;
    }

    public static AutoChessPool fromJson(JSONObject o) {
        AutoChessPool p = new AutoChessPool();
        if (o == null) {
            return p;
        }
        Object raw = o.get("entries");
        if (raw instanceof JSONArray) {
            JSONArray es = (JSONArray) raw;
            for (int i = 0; i < es.size(); i++) {
                JSONObject e = es.getJSONObject(i);
                if (e == null) {
                    continue;
                }
                String id = e.getString("id");
                if (id == null) {
                    continue;
                }
                p.entries.put(id, new Entry(id, e.getIntValue("cap"), e.getIntValue("left"), e.getIntValue("tier")));
            }
        } else if (raw instanceof JSONObject) {
            // 兼容旧格式（对象键 = id；顺序不保证，仅兜底）
            JSONObject es = (JSONObject) raw;
            for (String id : es.keySet()) {
                JSONObject e = es.getJSONObject(id);
                if (e == null) {
                    continue;
                }
                p.entries.put(id, new Entry(id, e.getIntValue("cap"), e.getIntValue("left"), e.getIntValue("tier")));
            }
        }
        JSONArray b = o.getJSONArray("banned");
        if (b != null) {
            for (int i = 0; i < b.size(); i++) {
                p.banned.add(b.getString(i));
            }
        }
        return p;
    }
}
