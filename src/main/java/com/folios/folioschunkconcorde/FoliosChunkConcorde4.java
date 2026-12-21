package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lean Pure-JVM Density Graph & BaseHeight Engine (Concorde v5.0-P1).
 *
 *  - Zero-lock RandomStateDuck storage (eliminates synchronized WeakHashMap contention).
 *  - Memoized structural CSE + immutable identity-set pureNodes for O(1) NoiseChunk.wrap
 *    short-circuiting (skips cloning, deep record hashCode(), and spline re-validation).
 *  - 4096-slot (2-way associative) per-thread BaseHeightCache keyed by duck genId.
 */
public final class FoliosChunkConcorde4 {
    private FoliosChunkConcorde4() { }

    public interface RandomStateDuck {
        RouterProfile concorde$getProfile();
        void concorde$setProfile(RouterProfile profile);
        int concorde$getGenId();
    }

    private static final AtomicInteger NEXT_GEN_ID = new AtomicInteger(1);

    public static int nextGenId() {
        return NEXT_GEN_ID.getAndIncrement();
    }

    /* =========================================================================
     * 1. CONSERVATIVE FQN + SPLINE.COORDINATE PURITY CLASSIFICATION
     * ========================================================================= */
    private static final int FLAG_PURE        = 1;
    private static final int FLAG_CHUNK_BOUND = 1 << 1;
    private static final int FLAG_OPAQUE      = 1 << 2;

    private static final Set<String> PURE_VANILLA_CLASSES = Set.of(
            "Constant",
            "Ap2",
            "Mapped",
            "Clamp",
            "RangeChoice",
            "Spline",
            "YClampedGradient",
            "ShiftA",
            "ShiftB",
            "Shift",
            "Noise",
            "ShiftedNoise",
            "WeirdScaledSampler",
            "MulOrAdd",
            "EndIslandDensityFunction"
    );

    private static final Set<String> CHUNK_BOUND_CLASSES = Set.of(
            "Marker",
            "BlendAlpha",
            "BlendOffset",
            "BlendDensity",
            "BeardifierMarker",
            "Beardifier",
            "HolderHolder"
    );

    private static final Map<Class<?>, RecordComponent[]> RECORD_COMPONENTS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private static final class StructuralKey {
        final Class<?> cls;
        final Object[] parts;
        final int hash;

        StructuralKey(Class<?> cls, Object[] parts) {
            this.cls = cls;
            this.parts = parts;
            int h = cls.hashCode();
            for (Object p : parts) {
                h = 31 * h + partHash(p);
            }
            this.hash = h;
        }

        private static int partHash(Object p) {
            if (p == null) return 0;
            if (p instanceof Double d) return Long.hashCode(Double.doubleToRawLongBits(d));
            if (p instanceof Float f) return Float.floatToRawIntBits(f);
            if (p instanceof DensityFunction) return System.identityHashCode(p);
            if (p instanceof Enum<?>) return ((Enum<?>) p).ordinal() + 17;
            return p.hashCode();
        }

        @Override public int hashCode() { return hash; }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof StructuralKey k) || this.cls != k.cls || this.hash != k.hash) return false;
            if (this.parts.length != k.parts.length) return false;
            for (int i = 0; i < parts.length; i++) {
                Object a = parts[i], b = k.parts[i];
                if (a == b) continue;
                if (a == null || b == null) return false;
                if (a instanceof Double da && b instanceof Double db) {
                    if (Double.doubleToRawLongBits(da) != Double.doubleToRawLongBits(db)) return false;
                } else if (a instanceof Float fa && b instanceof Float fb) {
                    if (Float.floatToRawIntBits(fa) != Float.floatToRawIntBits(fb)) return false;
                } else if (a instanceof DensityFunction || b instanceof DensityFunction) {
                    return false;
                } else if (!a.equals(b)) {
                    return false;
                }
            }
            return true;
        }
    }

    private record NoiseKey(Object noiseData, Object noiseInstance) {
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof NoiseKey k)) return false;
            return noiseData.equals(k.noiseData) && noiseInstance == k.noiseInstance;
        }

        @Override
        public int hashCode() {
            return 31 * noiseData.hashCode() + System.identityHashCode(noiseInstance);
        }
    }

    private static StructuralKey buildStructuralKey(DensityFunction node) {
        Class<?> cls = node.getClass();
        if (!cls.isRecord()) return null;
        RecordComponent[] comps = RECORD_COMPONENTS.computeIfAbsent(cls, Class::getRecordComponents);
        Object[] parts = new Object[comps.length];
        try {
            for (int i = 0; i < comps.length; i++) {
                Method acc = comps[i].getAccessor();
                if (!acc.canAccess(node)) acc.setAccessible(true);
                Object v = acc.invoke(node);
                if (v != null && v.getClass().isArray()) return null;
                if (v instanceof List<?> list && !list.isEmpty()) return null;
                if (v instanceof DensityFunction.NoiseHolder nh) {
                    parts[i] = new NoiseKey(nh.noiseData(), nh.noise());
                } else {
                    parts[i] = v;
                }
            }
            return new StructuralKey(cls, parts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* =========================================================================
     * 2. ROUTER PROFILE (CSE + PURE-SUBTREE IDENTITY SET FOR NoiseChunk.wrap)
     * ========================================================================= */
    public static final class RouterProfile {
        public final NoiseRouter optimizedRouter;
        public final Set<DensityFunction> pureNodes;
        public final boolean hasAggressiveJaggedness;
        public final int dedupedCount;
        public final int pureCount;
        public final int configVersion;

        RouterProfile(NoiseRouter optimizedRouter, Set<DensityFunction> pureNodes,
                      boolean hasAggressiveJaggedness, int dedupedCount,
                      int pureCount, int configVersion) {
            this.optimizedRouter = optimizedRouter;
            this.pureNodes = pureNodes;
            this.hasAggressiveJaggedness = hasAggressiveJaggedness;
            this.dedupedCount = dedupedCount;
            this.pureCount = pureCount;
            this.configVersion = configVersion;
        }
    }

    private static final ThreadLocal<Boolean> TL_COMPILING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static RouterProfile getOrCompile(RandomState rs) {
        if (rs == null) return null;
        int cfgVer = ConcordeConfig.configVersion;
        if (rs instanceof RandomStateDuck duck) {
            RouterProfile cached = duck.concorde$getProfile();
            if (cached != null && cached.configVersion == cfgVer) return cached;
            if (Boolean.TRUE.equals(TL_COMPILING.get())) return cached;
            TL_COMPILING.set(Boolean.TRUE);
            try {
                // Re-check after setting guard
                cached = duck.concorde$getProfile();
                if (cached != null && cached.configVersion == cfgVer) return cached;
                NoiseRouter base = rs.router();
                if (base == null) return null;
                RouterProfile compiled = compileRouter(base, cfgVer);
                duck.concorde$setProfile(compiled);
                return compiled;
            } finally {
                TL_COMPILING.set(Boolean.FALSE);
            }
        }
        return null;
    }

    public static Set<DensityFunction> pureNodesOf(RandomState rs) {
        if (!ConcordeConfig.enabled || !ConcordeConfig.wrapShortCircuit || rs == null) return null;
        RouterProfile p = (rs instanceof RandomStateDuck duck) ? duck.concorde$getProfile() : getOrCompile(rs);
        if (p == null || p.configVersion != ConcordeConfig.configVersion) {
            p = getOrCompile(rs);
        }
        return p != null ? p.pureNodes : null;
    }

    public static void clearCaches() {
        // Duck fields self-invalidate on ConcordeConfig.configVersion bump.
    }

    private static RouterProfile compileRouter(NoiseRouter base, int cfgVer) {
        IdentityHashMap<DensityFunction, Integer> flagsMap = new IdentityHashMap<>(512);
        IdentityHashMap<DensityFunction, DensityFunction> visitMemo = new IdentityHashMap<>(512);
        Map<StructuralKey, DensityFunction> cseTable = new HashMap<>(512);
        boolean doCse = ConcordeConfig.dfCse;
        int[] deduped = new int[1];

        DensityFunction.Visitor optimizer = node -> {
            if (node == null) return null;
            DensityFunction memo = visitMemo.get(node);
            if (memo != null) return memo;

            int flags = classify(node, flagsMap);
            DensityFunction result = node;

            if (doCse && (flags & FLAG_PURE) != 0 && (flags & (FLAG_CHUNK_BOUND | FLAG_OPAQUE)) == 0) {
                StructuralKey key = buildStructuralKey(node);
                if (key != null) {
                    DensityFunction canon = cseTable.putIfAbsent(key, node);
                    if (canon != null && canon != node) {
                        result = canon;
                        deduped[0]++;
                        flags = flagsMap.getOrDefault(canon, flags);
                    }
                }
            }
            flagsMap.put(result, flags);
            visitMemo.put(node, result);
            if (result != node) visitMemo.put(result, result);
            return result;
        };

        NoiseRouter optimized = base;
        try {
            if (doCse) {
                optimized = base.mapAll(optimizer);
            } else {
                // Purity scan only (no rewriting) so wrapShortCircuit still works when dfCse=false.
                base.mapAll(node -> {
                    if (node == null) return null;
                    if (!flagsMap.containsKey(node)) {
                        flagsMap.put(node, classify(node, flagsMap));
                    }
                    return node;
                });
            }
        } catch (Throwable t) {
            ConcordeTelemetry.fallbackErrors.increment();
            FoliosChunkConcorde1.LOG.warn("[Concorde] DensityGraph compile fallback: {}", t.toString());
            return new RouterProfile(base, null, true, 0, 0, cfgVer);
        }

        // Build immutable identity-hashed pure node set (read-only across all worker threads).
        Set<DensityFunction> pureSet = Collections.newSetFromMap(new IdentityHashMap<>(flagsMap.size()));
        for (Map.Entry<DensityFunction, Integer> e : flagsMap.entrySet()) {
            int f = e.getValue();
            if ((f & FLAG_PURE) != 0 && (f & (FLAG_CHUNK_BOUND | FLAG_OPAQUE)) == 0) {
                pureSet.add(e.getKey());
            }
        }

        double finalMax = safeMax(optimized.finalDensity());
        double initMax = safeMax(optimized.initialDensityWithoutJaggedness());
        boolean jagged = (finalMax - initMax > 0.25) || finalMax > 2.5;
        if (deduped[0] > 0) ConcordeTelemetry.dfNodesDeduped.add(deduped[0]);
        return new RouterProfile(optimized, pureSet.isEmpty() ? null : pureSet,
                jagged, deduped[0], pureSet.size(), cfgVer);
    }

    private static double safeMax(DensityFunction df) {
        try {
            double v = df.maxValue();
            return Double.isFinite(v) ? v : 16.0;
        } catch (Throwable ignored) {
            return 16.0;
        }
    }

    private static int classify(DensityFunction node, IdentityHashMap<DensityFunction, Integer> flagsMap) {
        Class<?> cls = node.getClass();
        String fqn = cls.getName();
        if (!fqn.startsWith("net.minecraft.")) {
            return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        }
        String sn = cls.getSimpleName();
        if (CHUNK_BOUND_CLASSES.contains(sn)) {
            return FLAG_PURE | FLAG_CHUNK_BOUND;
        }
        if (!PURE_VANILLA_CLASSES.contains(sn)) {
            return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        }
        if (sn.equals("Constant") || sn.equals("YClampedGradient")
                || sn.equals("ShiftA") || sn.equals("ShiftB")
                || sn.equals("Shift") || sn.equals("Noise")
                || sn.equals("EndIslandDensityFunction")) {
            return FLAG_PURE;
        }

        if (!cls.isRecord()) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        int combined = FLAG_PURE;
        RecordComponent[] comps = RECORD_COMPONENTS.computeIfAbsent(cls, Class::getRecordComponents);
        for (RecordComponent rc : comps) {
            try {
                Method acc = rc.getAccessor();
                if (!acc.canAccess(node)) acc.setAccessible(true);
                Object v = acc.invoke(node);
                if (v instanceof DensityFunction child) {
                    Integer cf = flagsMap.get(child);
                    if (cf == null) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                    combined |= (cf & (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
                } else if (v != null && sn.equals("Spline")) {
                    combined |= inspectSplineObject(v, flagsMap, 0);
                }
            } catch (Throwable ignored) {
                return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            }
        }
        return combined;
    }

    private static int inspectSplineObject(Object obj, IdentityHashMap<DensityFunction, Integer> flagsMap, int depth) {
        if (obj == null || depth > 16) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        if (obj instanceof DensityFunction df) {
            Integer f = flagsMap.get(df);
            return f == null ? (FLAG_OPAQUE | FLAG_CHUNK_BOUND) : (f & (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
        }
        if (obj instanceof net.minecraft.core.Holder<?> holder) {
            Object val = holder.value();
            return val instanceof DensityFunction df
                    ? inspectSplineObject(df, flagsMap, depth + 1)
                    : (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        }
        Class<?> cls = obj.getClass();
        String fqn = cls.getName();
        if (!fqn.startsWith("net.minecraft.")) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        String sn = cls.getSimpleName();
        if (sn.equals("Constant")) return 0;

        int flags = 0;
        if (cls.isRecord()) {
            RecordComponent[] comps = RECORD_COMPONENTS.computeIfAbsent(cls, Class::getRecordComponents);
            for (RecordComponent rc : comps) {
                try {
                    Method acc = rc.getAccessor();
                    if (!acc.canAccess(obj)) acc.setAccessible(true);
                    Object v = acc.invoke(obj);
                    if (v instanceof List<?> list) {
                        for (int i = 0; i < list.size(); i++) {
                            flags |= inspectSplineObject(list.get(i), flagsMap, depth + 1);
                            if ((flags & FLAG_OPAQUE) != 0) return flags;
                        }
                    } else if (v != null && (v instanceof DensityFunction
                            || v instanceof net.minecraft.core.Holder<?>
                            || v.getClass().getName().contains("CubicSpline")
                            || v.getClass().getSimpleName().equals("Coordinate"))) {
                        flags |= inspectSplineObject(v, flagsMap, depth + 1);
                        if ((flags & FLAG_OPAQUE) != 0) return flags;
                    } else if (v != null && v.getClass().isArray() && !v.getClass().getComponentType().isPrimitive()) {
                        int len = Array.getLength(v);
                        for (int i = 0; i < len; i++) {
                            flags |= inspectSplineObject(Array.get(v, i), flagsMap, depth + 1);
                            if ((flags & FLAG_OPAQUE) != 0) return flags;
                        }
                    }
                } catch (Throwable ignored) {
                    return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                }
            }
            return flags;
        }
        return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
    }

    /**
     * Tight initial upper bound paired with NoiseGenDoFillMixin's top-plane spire
     * sentinel extension (guarantees zero clipped Tectonic/Terralith peaks).
     */
    public static int initialUpperY(RandomState rs, int maxPrelim, int cellH, int worldMaxY) {
        if (!ConcordeConfig.jaggedGuard) {
            return Math.min(worldMaxY, maxPrelim + 16 + cellH);
        }
        RouterProfile prof = getOrCompile(rs);
        int margin = (prof != null && prof.hasAggressiveJaggedness) ? 24 : 16;
        return Math.min(worldMaxY, maxPrelim + margin + cellH);
    }

    /* =========================================================================
     * 3. 4096-SLOT (2-WAY ASSOCIATIVE) BASE HEIGHT CACHE (DUCK genId, NO MAP)
     * ========================================================================= */
    public static final class BaseHeightCache {
        private static final int BUCKETS = 2048;
        private static final int MASK = BUCKETS - 1;
        private static final int SLOTS = BUCKETS * 2;
        private static final long EMPTY = Long.MIN_VALUE;

        private static final class Ring {
            final long[] keys = new long[SLOTS];
            final int[] genIds = new int[SLOTS];
            final int[] minYs = new int[SLOTS];
            final int[] heights = new int[SLOTS];
            final byte[] typeOrd = new byte[SLOTS];
            final int[] vals = new int[SLOTS];
            final byte[] lru = new byte[BUCKETS];

            Ring() {
                Arrays.fill(keys, EMPTY);
            }
        }

        private static final ThreadLocal<Ring> TL_RING = ThreadLocal.withInitial(Ring::new);

        private static int idOf(Object generator, RandomState rs) {
            if (rs instanceof RandomStateDuck duck) return duck.concorde$getGenId();
            return System.identityHashCode(rs != null ? rs : generator);
        }

        private static int bucket(int x, int z, int typeIdx) {
            long h = FoliosChunkConcorde1.mix64(
                    ((long) x * 0x9E3779B97F4A7C15L)
                            ^ ((long) z * 0xBF58476D1CE4E5B9L)
                            ^ (typeIdx * 0x94D049BB133111EBL));
            return (int) h & MASK;
        }

        public static int getOrNull(Object generator, RandomState rs, LevelHeightAccessor level,
                                    int x, int z, Heightmap.Types type) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.baseHeightCache) return Integer.MIN_VALUE;
            int genId = idOf(generator, rs);
            int typeIdx = type.ordinal();
            long key = ChunkPos.asLong(x, z);
            int minY = level.getMinBuildHeight();
            int h = level.getHeight();
            Ring r = TL_RING.get();
            int b = bucket(x, z, typeIdx);
            int s0 = b << 1;
            if (r.keys[s0] == key && r.genIds[s0] == genId && r.typeOrd[s0] == (byte) typeIdx
                    && r.minYs[s0] == minY && r.heights[s0] == h) {
                r.lru[b] = 1;
                ConcordeTelemetry.baseHeightHits.increment();
                return r.vals[s0];
            }
            int s1 = s0 | 1;
            if (r.keys[s1] == key && r.genIds[s1] == genId && r.typeOrd[s1] == (byte) typeIdx
                    && r.minYs[s1] == minY && r.heights[s1] == h) {
                r.lru[b] = 0;
                ConcordeTelemetry.baseHeightHits.increment();
                return r.vals[s1];
            }
            return Integer.MIN_VALUE;
        }

        public static void put(Object generator, RandomState rs, LevelHeightAccessor level,
                               int x, int z, Heightmap.Types type, int value) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.baseHeightCache) return;
            int genId = idOf(generator, rs);
            int typeIdx = type.ordinal();
            long key = ChunkPos.asLong(x, z);
            int minY = level.getMinBuildHeight();
            int h = level.getHeight();
            Ring r = TL_RING.get();
            int b = bucket(x, z, typeIdx);
            int s0 = b << 1;
            int s1 = s0 | 1;
            int slot;
            if (r.keys[s0] == key && r.genIds[s0] == genId && r.typeOrd[s0] == (byte) typeIdx) {
                slot = s0;
            } else if (r.keys[s1] == key && r.genIds[s1] == genId && r.typeOrd[s1] == (byte) typeIdx) {
                slot = s1;
            } else {
                slot = (r.lru[b] == 0) ? s0 : s1;
            }
            r.lru[b] = (byte) ((slot & 1) ^ 1);
            r.keys[slot] = key;
            r.genIds[slot] = genId;
            r.typeOrd[slot] = (byte) typeIdx;
            r.minYs[slot] = minY;
            r.heights[slot] = h;
            r.vals[slot] = value;
            ConcordeTelemetry.baseHeightMisses.increment();
        }

        public static void clear() {
            // Per-thread rings self-refresh naturally via genId / bounds checks.
        }
    }
}
