package com.folios.folioschunkconcorde;

import net.minecraft.world.level.levelgen.synth.SimplexNoise;

/**
 * Remembers the two things the End island function keeps asking for again.
 *
 * <p>Far from the world centre, one vanilla height evaluation samples the island noise at 625 grid points, and the
 * next evaluation samples nearly the same points. Both caches hold values the game computed itself, keyed by the exact
 * coordinates, so the terrain cannot differ: {@code heights} maps a queried position to the function's result, and
 * {@code cells} maps a grid point to its noise value. Each thread has its own copy, so no thread can see another's
 * half-written entry.
 */
public final class EndIslandCache {
    private static final int BITS = 7;
    private static final int MASK = (1 << BITS) - 1;
    private static final int SIZE = 1 << (2 * BITS);
    private static final ThreadLocal<EndIslandCache> LAST = new ThreadLocal<>();

    private final SimplexNoise noise;
    private final long[] cellKeys = emptyKeys();
    private final double[] cellValues = new double[SIZE];
    private final long[] heightKeys = emptyKeys();
    private final float[] heightValues = new float[SIZE];

    private EndIslandCache(SimplexNoise noise) {
        this.noise = noise;
    }

    /** This thread's cache for this noise; a thread that changes world starts an empty one. */
    public static EndIslandCache of(SimplexNoise noise) {
        EndIslandCache cache = LAST.get();
        if (cache == null || cache.noise != noise) {
            cache = new EndIslandCache(noise);
            LAST.set(cache);
        }
        return cache;
    }

    /** Keys that no lookup can match: each names a column that belongs in a different slot. */
    private static long[] emptyKeys() {
        long[] keys = new long[SIZE];
        for (int slot = 0; slot < SIZE; slot++) keys[slot] = key(((slot >>> BITS) + 1) & MASK, 0);
        return keys;
    }

    public static int slot(int x, int z) {
        return ((x & MASK) << BITS) | (z & MASK);
    }

    public static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    public boolean hasCell(int slot, long key) {
        return cellKeys[slot] == key;
    }

    public double cell(int slot) {
        return cellValues[slot];
    }

    public void putCell(int slot, long key, double value) {
        cellValues[slot] = value;
        cellKeys[slot] = key;
    }

    public boolean hasHeight(int slot, long key) {
        return heightKeys[slot] == key;
    }

    public float height(int slot) {
        return heightValues[slot];
    }

    public void putHeight(int slot, long key, float value) {
        heightValues[slot] = value;
        heightKeys[slot] = key;
    }
}
