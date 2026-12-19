package com.hypergryph.arknights.game.autochessBattle.rules;

import java.util.Collections;
import java.util.List;

/**
 * 卫戍协议（V3_1_1 规程）确定性 RNG
 * {@code deriveSeed} <b>逐位一致</b>，用于黄金样本对拍。
 *
 * <p><b>算法说明（重要）</b>：任务简报里写的是 "xorshift32"，但上游 {@code server/sim/rng.js} 的实际实现是
 * <b>mulberry32</b>（{@code s += 0x6d2b79f5; t = imul(t ^ t>>>15, t|1); t ^= t + imul(t ^ t>>>7, t|61); return (t ^ t>>>14)>>>0 / 2^32}）。
 * 黄金样本由上游 Node 模块直接产出，因此 Java 侧按<strong>实际上游算法</strong>实现（mulberry32 + deriveSeed），
 * 否则无法对拍。{@code deriveSeed(seed, salt)} 也与上游同式（FNV 风格混入 + 0x9e3779b1 乘法 + 移位）。
 *
 * <p>线程安全：不保证；每个对局/流各自一个实例。
 */
public final class AutoChessRng {
    /** 默认种子（seed 0 时上游取 0x9e3779b9）。 */
    public static final long DEFAULT_SEED = 0x9e3779b9L;

    private long state; // uint32 stored in a long (0 .. 0xFFFFFFFF)

    public AutoChessRng(long seed) {
        long s = seed & 0xFFFFFFFFL;
        this.state = s == 0 ? DEFAULT_SEED : s;
    }

    private AutoChessRng(long state, boolean raw) {
        this.state = state & 0xFFFFFFFFL;
    }

    /** 上游 {@code createRng(seed)}：seed 强制 uint32，0 → 0x9e3779b9。 */
    public static AutoChessRng create(long seed) {
        return new AutoChessRng(seed);
    }

    /** 从内部状态直接重建（对应上游 {@code rngFromState}，允许状态 0）。 */
    public static AutoChessRng fromState(long state) {
        return new AutoChessRng(state, true);
    }

    /**
     * 上游 {@code deriveSeed(seed, salt)}：确定性派生独立流。
     * <pre>
     * h = (seed>>>0) ^ 0x85ebca6b
     * for c in salt: h = imul(h ^ c, 0x9e3779b1); h ^= h >>> 13
     * return h >>> 0
     * </pre>
     */
    public static long deriveSeed(long seed, String salt) {
        long h = ((seed & 0xFFFFFFFFL) ^ 0x85ebca6bL) & 0xFFFFFFFFL;
        String s = salt == null ? "" : salt;
        for (int i = 0; i < s.length(); i++) {
            h = imul(h ^ (s.charAt(i) & 0xFFFFFFFFL), 0x9e3779b1L) & 0xFFFFFFFFL;
            h = (h ^ (h >>> 13)) & 0xFFFFFFFFL;
        }
        return h & 0xFFFFFFFFL;
    }

    /** JS {@code Math.imul(a, b)} 的低 32 位（等价于 (a*b) mod 2^32，符号不影响位模式）。 */
    private static long imul(long a, long b) {
        return (a * b) & 0xFFFFFFFFL;
    }

    /** 下一个 [0,1) 浮点（mulberry32）。 */
    public double next() {
        state = (state + 0x6d2b79f5L) & 0xFFFFFFFFL;
        long t = state;
        t = imul(t ^ (t >>> 15), t | 1L) & 0xFFFFFFFFL;
        t = (t ^ ((t + imul(t ^ (t >>> 7), t | 61L)) & 0xFFFFFFFFL)) & 0xFFFFFFFFL;
        return ((t ^ (t >>> 14)) & 0xFFFFFFFFL) / 4294967296.0;
    }

    /** [0, n) 整数（对应上游 {@code rng.int(n)}）。 */
    public int nextInt(int n) {
        return (int) Math.floor(next() * Math.max(0, n));
    }

    /** 原地 Fisher–Yates 洗牌（对应上游 {@code rng.shuffle(arr)}，返回同一列表）。 */
    public <T> List<T> shuffle(List<T> arr) {
        if (arr == null) {
            return null;
        }
        for (int i = arr.size() - 1; i > 0; i--) {
            int j = (int) Math.floor(next() * (i + 1));
            Collections.swap(arr, i, j);
        }
        return arr;
    }

    /** 当前内部状态（uint32）。可存入对局快照以续跑同一流。 */
    public long getState() {
        return state & 0xFFFFFFFFL;
    }

    public void setState(long state) {
        this.state = state & 0xFFFFFFFFL;
    }

    /** 同位置独立副本（对应上游 {@code rng.clone()}）。 */
    public AutoChessRng cloneRng() {
        return fromState(state);
    }

    /** 刷新/重连：按给定状态恢复同一流。 */
    public static AutoChessRng restore(long state) {
        return fromState(state);
    }
}
