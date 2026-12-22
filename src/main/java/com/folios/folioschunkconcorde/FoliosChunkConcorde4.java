package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-JVM Density Graph, Sound Interval Upper-Bound & BaseHeight Engine (Concorde v7.0.0).
 */
public final class FoliosChunkConcorde4 {
    private FoliosChunkConcorde4() { }

    public interface RandomStateDuck {
        RouterProfile concorde$getProfile();
        void concorde$setProfile(RouterProfile profile);
        NoiseRouter concorde$getRawRouter();
        void concorde$setRawRouter(NoiseRouter raw);
        int concorde$getGenId();
    }

    private static final AtomicInteger NEXT_GEN_ID = new AtomicInteger(1);
    private static volatile int LAST_PURE_COUNT = 0;
    private static final int MAX_DAG_DEPTH = 256;
    private static final double PRELIM_THRESHOLD = 25.0 / 64.0; // 0.390625

    public static int nextGenId() {
        return NEXT_GEN_ID.getAndIncrement();
    }

    public static int lastPureCount() {
        return LAST_PURE_COUNT;
    }

    /* =========================================================================
     * 1. CONSERVATIVE FQN + NOISEHOLDER PURITY CLASSIFICATION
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

    private static final Set<String> NOISE_LEAF_CLASSES = Set.of(
            "ShiftA",
            "ShiftB",
            "Shift",
            "Noise",
            "ShiftedNoise",
            "WeirdScaledSampler"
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

    private static final class RecordInfo {
        final RecordComponent[] components;
        final Method[] accessors;
        final Constructor<?> ctor;

        RecordInfo(Class<?> cls) {
            this.components = cls.getRecordComponents();
            this.accessors = new Method[components.length];
            Class<?>[] paramTypes = new Class<?>[components.length];
            for (int i = 0; i < components.length; i++) {
                Method acc = components[i].getAccessor();
                try {
                    acc.setAccessible(true);
                } catch (Throwable ignored) { }
                this.accessors[i] = acc;
                paramTypes[i] = components[i].getType();
            }
            Constructor<?> c = null;
            try {
                c = cls.getDeclaredConstructor(paramTypes);
                c.setAccessible(true);
            } catch (Throwable ignored) { }
            this.ctor = c;
        }
    }

    private static final ClassValue<RecordInfo> RECORD_INFO = new ClassValue<>() {
        @Override
        protected RecordInfo computeValue(Class<?> type) {
            return type.isRecord() ? new RecordInfo(type) : null;
        }
    };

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
            if (p instanceof Enum<?> e) return e.ordinal() + 17;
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
            return Objects.equals(noiseData, k.noiseData) && noiseInstance == k.noiseInstance;
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(noiseData) + System.identityHashCode(noiseInstance);
        }
    }

    private static StructuralKey buildStructuralKey(DensityFunction node, RecordInfo info) {
        if (info == null) return null;
        int len = info.accessors.length;
        Object[] parts = new Object[len];
        try {
            for (int i = 0; i < len; i++) {
                Object v = info.accessors[i].invoke(node);
                if (v != null && v.getClass().isArray()) return null;
                if (v instanceof List<?> list && !list.isEmpty()) return null;
                if (v instanceof DensityFunction.NoiseHolder nh) {
                    if (nh.noise() == null) return null;
                    parts[i] = new NoiseKey(nh.noiseData(), nh.noise());
                } else {
                    parts[i] = v;
                }
            }
            return new StructuralKey(node.getClass(), parts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* =========================================================================
     * 2. ROUTER PROFILE (Single-flight compile + raw router preservation + O(V+E) DAG walk)
     * ========================================================================= */
    public static final class RouterProfile {
        public final NoiseRouter rawRouter;
        public final NoiseRouter optimizedRouter;
        public final Set<DensityFunction> pureNodes;
        public final boolean hasAggressiveJaggedness;
        public final boolean initialDensityConstantOrLow;
        public final boolean hasOpaqueFinalDensity;
        public final int dedupedCount;
        public final int pureCount;
        public final int configVersion;

        RouterProfile(NoiseRouter rawRouter, NoiseRouter optimizedRouter,
                      Set<DensityFunction> pureNodes, boolean hasAggressiveJaggedness,
                      boolean initialDensityConstantOrLow, boolean hasOpaqueFinalDensity,
                      int dedupedCount, int pureCount, int configVersion) {
            this.rawRouter = rawRouter;
            this.optimizedRouter = optimizedRouter;
            this.pureNodes = pureNodes;
            this.hasAggressiveJaggedness = hasAggressiveJaggedness;
            this.initialDensityConstantOrLow = initialDensityConstantOrLow;
            this.hasOpaqueFinalDensity = hasOpaqueFinalDensity;
            this.dedupedCount = dedupedCount;
            this.pureCount = pureCount;
            this.configVersion = configVersion;
        }
    }

    private static final ThreadLocal<Boolean> TL_COMPILING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static boolean isCompiling() {
        return Boolean.TRUE.equals(TL_COMPILING.get());
    }

    public static RouterProfile getOrCompile(RandomState rs) {
        if (rs == null) return null;
        ConfigSnapshot cfg = ConcordeConfig.current();
        if (!cfg.enabled || (!cfg.dfCse && !cfg.wrapShortCircuit && !cfg.noiseBanding)) return null;
        if (!((Object) rs instanceof RandomStateDuck duck)) return null;

        RouterProfile cached = duck.concorde$getProfile();
        if (cached != null && cached.configVersion == cfg.version) return cached;
        if (isCompiling()) return cached;

        synchronized (rs) {
            cfg = ConcordeConfig.current();
            cached = duck.concorde$getProfile();
            if (cached != null && cached.configVersion == cfg.version) return cached;

            TL_COMPILING.set(Boolean.TRUE);
            try {
                NoiseRouter raw = duck.concorde$getRawRouter();
                if (raw == null) {
                    raw = rs.router();
                    if (raw == null) return null;
                    duck.concorde$setRawRouter(raw);
                }
                RouterProfile compiled = compileRouter(raw, cfg);
                duck.concorde$setProfile(compiled);
                if (compiled.pureCount > LAST_PURE_COUNT) LAST_PURE_COUNT = compiled.pureCount;
                return compiled;
            } finally {
                TL_COMPILING.set(Boolean.FALSE);
            }
        }
    }

    public static RouterProfile getProfileSnapshot(RandomState rs) {
        if (rs == null) return null;
        return getOrCompile(rs);
    }

    public static Set<DensityFunction> pureNodesOf(RandomState rs) {
        ConfigSnapshot cfg = ConcordeConfig.current();
        if (!cfg.enabled || !cfg.wrapShortCircuit || rs == null) return null;
        RouterProfile p = getOrCompile(rs);
        return p != null ? p.pureNodes : null;
    }

    public static void clearCaches() {
        LAST_PURE_COUNT = 0;
    }

    private static RouterProfile compileRouter(NoiseRouter raw, ConfigSnapshot cfg) {
        IdentityHashMap<DensityFunction, Integer> flagsMap = new IdentityHashMap<>(512);
        IdentityHashMap<DensityFunction, DensityFunction> visitMemo = new IdentityHashMap<>(512);
        Map<StructuralKey, DensityFunction> cseTable = cfg.dfCse ? new HashMap<>(512) : null;
        int[] deduped = new int[1];

        NoiseRouter optimized = raw;
        try {
            if (cfg.dfCse) {
                optimized = new NoiseRouter(
                        mapDag(raw.barrierNoise(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.fluidLevelFloodednessNoise(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.fluidLevelSpreadNoise(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.lavaNoise(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.temperature(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.vegetation(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.continents(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.erosion(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.depth(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.ridges(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.initialDensityWithoutJaggedness(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.finalDensity(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.veinToggle(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.veinRidged(), true, flagsMap, visitMemo, cseTable, deduped, 0),
                        mapDag(raw.veinGap(), true, flagsMap, visitMemo, cseTable, deduped, 0)
                );
            } else {
                mapDag(raw.barrierNoise(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.fluidLevelFloodednessNoise(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.fluidLevelSpreadNoise(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.lavaNoise(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.temperature(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.vegetation(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.continents(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.erosion(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.depth(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.ridges(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.initialDensityWithoutJaggedness(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.finalDensity(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.veinToggle(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.veinRidged(), false, flagsMap, visitMemo, null, deduped, 0);
                mapDag(raw.veinGap(), false, flagsMap, visitMemo, null, deduped, 0);
            }
        } catch (Throwable t) {
            ConcordeTelemetry.fallbackErrors.increment();
            FoliosChunkConcorde1.LOG.warn("[Concorde v7.0] DensityGraph compile fallback: {}", t.toString());
            return new RouterProfile(raw, raw, null, true, true, true, 0, 0, cfg.version);
        }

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
        boolean initConstOrLow = !Double.isFinite(initMax) || initMax <= PRELIM_THRESHOLD;
        int finalFlags = flagsMap.getOrDefault(optimized.finalDensity(), FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        boolean opaqueFinal = (finalFlags & FLAG_OPAQUE) != 0;

        if (deduped[0] > 0) ConcordeTelemetry.dfNodesDeduped.add(deduped[0]);
        return new RouterProfile(raw, optimized, pureSet.isEmpty() ? null : pureSet,
                jagged, initConstOrLow, opaqueFinal, deduped[0], pureSet.size(), cfg.version);
    }

    /**
     * Pre-check recursive DAG traversal — strictly O(V + E), fixing vanilla mapAll()
     * post-order wrapper re-allocation blowups on shared ancestors.
     */
    private static DensityFunction mapDag(DensityFunction node, boolean doCse,
                                          IdentityHashMap<DensityFunction, Integer> flagsMap,
                                          IdentityHashMap<DensityFunction, DensityFunction> visitMemo,
                                          Map<StructuralKey, DensityFunction> cseTable,
                                          int[] deduped, int depth) {
        if (node == null) return null;
        DensityFunction memo = visitMemo.get(node);
        if (memo != null) return memo;
        if (depth > MAX_DAG_DEPTH) {
            flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, node);
            return node;
        }

        Class<?> cls = node.getClass();
        String fqn = cls.getName();
        if (!fqn.startsWith("net.minecraft.")) {
            flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, node);
            return node;
        }

        String sn = cls.getSimpleName();
        boolean isChunkBound = CHUNK_BOUND_CLASSES.contains(sn);
        boolean isPureClass = PURE_VANILLA_CLASSES.contains(sn);
        if (!isChunkBound && !isPureClass) {
            flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, node);
            return node;
        }

        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) {
            int f = isChunkBound ? (FLAG_PURE | FLAG_CHUNK_BOUND)
                    : (sn.equals("EndIslandDensityFunction") ? FLAG_PURE : (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
            flagsMap.put(node, f);
            visitMemo.put(node, node);
            return node;
        }

        // Leaf classes: still verify NoiseHolder.noise() != null!
        if (sn.equals("Constant") || sn.equals("YClampedGradient") || NOISE_LEAF_CLASSES.contains(sn)) {
            int f = FLAG_PURE;
            for (int i = 0; i < info.accessors.length; i++) {
                try {
                    Object v = info.accessors[i].invoke(node);
                    if (v instanceof DensityFunction.NoiseHolder nh && nh.noise() == null) {
                        f = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                        break;
                    }
                } catch (Throwable ignored) {
                    f = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                    break;
                }
            }
            DensityFunction result = node;
            if (doCse && f == FLAG_PURE && cseTable != null) {
                StructuralKey key = buildStructuralKey(node, info);
                if (key != null) {
                    DensityFunction canon = cseTable.putIfAbsent(key, node);
                    if (canon != null && canon != node) {
                        result = canon;
                        deduped[0]++;
                    }
                }
            }
            flagsMap.put(result, f);
            visitMemo.put(node, result);
            if (result != node) visitMemo.put(result, result);
            return result;
        }

        int len = info.accessors.length;
        Object[] args = new Object[len];
        boolean childChanged = false;
        int combined = isChunkBound ? (FLAG_PURE | FLAG_CHUNK_BOUND) : FLAG_PURE;

        for (int i = 0; i < len; i++) {
            Object v;
            try {
                v = info.accessors[i].invoke(node);
            } catch (Throwable ignored) {
                flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                visitMemo.put(node, node);
                return node;
            }
            if (v instanceof DensityFunction child) {
                DensityFunction mapped = mapDag(child, doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1);
                if (mapped != child) childChanged = true;
                args[i] = mapped;
                int cf = flagsMap.getOrDefault(mapped, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                combined |= (cf & (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
            } else if (v instanceof DensityFunction.NoiseHolder nh) {
                args[i] = v;
                if (nh.noise() == null) combined |= FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else if (v != null && sn.equals("Spline")) {
                args[i] = v;
                combined |= inspectSplineObject(v, doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1);
            } else {
                args[i] = v;
            }
        }

        DensityFunction rebuilt = node;
        if (doCse && childChanged && info.ctor != null && !sn.equals("Spline")) {
            try {
                rebuilt = (DensityFunction) info.ctor.newInstance(args);
            } catch (Throwable ignored) {
                rebuilt = node;
            }
        }

        DensityFunction result = rebuilt;
        if (doCse && cseTable != null && (combined & FLAG_PURE) != 0
                && (combined & (FLAG_CHUNK_BOUND | FLAG_OPAQUE)) == 0) {
            StructuralKey key = buildStructuralKey(rebuilt, info);
            if (key != null) {
                DensityFunction canon = cseTable.putIfAbsent(key, rebuilt);
                if (canon != null && canon != rebuilt) {
                    result = canon;
                    deduped[0]++;
                    combined = flagsMap.getOrDefault(canon, combined);
                }
            }
        }

        flagsMap.put(result, combined);
        visitMemo.put(node, result);
        if (rebuilt != node) visitMemo.put(rebuilt, result);
        if (result != node) visitMemo.put(result, result);
        return result;
    }

    private static int inspectSplineObject(Object obj, boolean doCse,
                                           IdentityHashMap<DensityFunction, Integer> flagsMap,
                                           IdentityHashMap<DensityFunction, DensityFunction> visitMemo,
                                           Map<StructuralKey, DensityFunction> cseTable,
                                           int[] deduped, int depth) {
        if (obj == null || depth > 48) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        if (obj instanceof DensityFunction df) {
            mapDag(df, doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1);
            int f = flagsMap.getOrDefault(df, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            return f & (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        }
        if (obj instanceof net.minecraft.core.Holder<?> holder) {
            if (!holder.isBound()) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            Object val = holder.value();
            return val instanceof DensityFunction df
                    ? inspectSplineObject(df, doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1)
                    : (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        }
        Class<?> cls = obj.getClass();
        String fqn = cls.getName();
        if (!fqn.startsWith("net.minecraft.")) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        if (cls.getSimpleName().equals("Constant")) return 0;

        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        int flags = 0;
        for (int i = 0; i < info.accessors.length; i++) {
            try {
                Object v = info.accessors[i].invoke(obj);
                if (v instanceof List<?> list) {
                    for (int j = 0; j < list.size(); j++) {
                        flags |= inspectSplineObject(list.get(j), doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1);
                        if ((flags & FLAG_OPAQUE) != 0) return flags;
                    }
                } else if (v != null && (v instanceof DensityFunction
                        || v instanceof net.minecraft.core.Holder<?>
                        || v.getClass().getName().contains("CubicSpline")
                        || v.getClass().getSimpleName().equals("Coordinate"))) {
                    flags |= inspectSplineObject(v, doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1);
                    if ((flags & FLAG_OPAQUE) != 0) return flags;
                } else if (v != null && v.getClass().isArray() && !v.getClass().getComponentType().isPrimitive()) {
                    int arrLen = Array.getLength(v);
                    for (int j = 0; j < arrLen; j++) {
                        flags |= inspectSplineObject(Array.get(v, j), doCse, flagsMap, visitMemo, cseTable, deduped, depth + 1);
                        if ((flags & FLAG_OPAQUE) != 0) return flags;
                    }
                }
            } catch (Throwable ignored) {
                return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            }
        }
        return flags;
    }

    private static double safeMax(DensityFunction df) {
        try {
            double v = df.maxValue();
            return Double.isFinite(v) ? v : Double.POSITIVE_INFINITY;
        } catch (Throwable ignored) {
            return Double.POSITIVE_INFINITY;
        }
    }

    public static int initialUpperY(RandomState rs, int maxPrelim, int cellH, int worldMaxY) {
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow) return worldMaxY;
        ConfigSnapshot cfg = ConcordeConfig.current();
        int margin = (cfg.jaggedGuard && prof.hasAggressiveJaggedness) ? 24 : 16;
        return Math.min(worldMaxY, maxPrelim + margin + cellH);
    }

    /* =========================================================================
     * 3. SOUND INTERVAL-ARITHMETIC UPPER-AIR PROOF
     *    If proveUpperAirY(...) returns y < worldMaxY, finalDensity is
     *    mathematically guaranteed <= 0.0 for ALL (x, y', z) with y' >= y.
     *    (No floating islands, overhangs, or sky arches can ever exist above y!)
     * ========================================================================= */
    public static int proveUpperAirY(RandomState rs, int floorY, int worldMaxY, int cellH, boolean noStructures) {
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow) return worldMaxY;
        DensityFunction fd = prof.optimizedRouter.finalDensity();
        double[] out = new double[2];
        // Quick check at the top slice first
        evalInterval(fd, worldMaxY - cellH, worldMaxY, noStructures, out, 0);
        if (!(out[1] <= 0.0) || Double.isNaN(out[1])) return worldMaxY;

        int lo = Math.max(floorY, worldMaxY - 4096);
        int hi = worldMaxY;
        // Binary search lowest cell-aligned Y such that [y, worldMaxY] has max <= 0.0
        int best = worldMaxY;
        while (lo <= hi) {
            int mid = ((lo + hi) >>> 1);
            int aligned = mid - Math.floorMod(mid, cellH);
            if (aligned < floorY) aligned = floorY;
            evalInterval(fd, aligned, worldMaxY, noStructures, out, 0);
            if (Double.isFinite(out[1]) && out[1] <= 0.0) {
                best = aligned;
                if (aligned <= floorY) break;
                hi = aligned - cellH;
            } else {
                lo = aligned + cellH;
            }
        }
        return Math.min(worldMaxY, best);
    }

    private static void fallbackInterval(DensityFunction df, double[] out) {
        try {
            double lo = df.minValue();
            double hi = df.maxValue();
            if (Double.isFinite(lo) && Double.isFinite(hi) && lo <= hi) {
                out[0] = lo;
                out[1] = hi;
                return;
            }
        } catch (Throwable ignored) { }
        out[0] = Double.NEGATIVE_INFINITY;
        out[1] = Double.POSITIVE_INFINITY;
    }

    private static void evalInterval(DensityFunction df, int yMin, int yMax,
                                     boolean noStructures, double[] out, int depth) {
        if (df == null || depth > 96) {
            out[0] = Double.NEGATIVE_INFINITY;
            out[1] = Double.POSITIVE_INFINITY;
            return;
        }
        Class<?> cls = df.getClass();
        String fqn = cls.getName();
        if (!fqn.startsWith("net.minecraft.")) {
            fallbackInterval(df, out);
            return;
        }
        String sn = cls.getSimpleName();
        if (sn.equals("BeardifierMarker") || sn.equals("Beardifier")) {
            if (noStructures) {
                out[0] = 0.0;
                out[1] = 0.0;
                return;
            }
            fallbackInterval(df, out);
            return;
        }
        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) {
            fallbackInterval(df, out);
            return;
        }
        try {
            switch (sn) {
                case "Constant" -> {
                    double v = ((Number) info.accessors[0].invoke(df)).doubleValue();
                    out[0] = v;
                    out[1] = v;
                    return;
                }
                case "YClampedGradient" -> {
                    int fromY = ((Number) info.accessors[0].invoke(df)).intValue();
                    int toY = ((Number) info.accessors[1].invoke(df)).intValue();
                    double fromV = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    double toV = ((Number) info.accessors[3].invoke(df)).doubleValue();
                    double a = clampedMap(yMin, fromY, toY, fromV, toV);
                    double b = clampedMap(yMax, fromY, toY, fromV, toV);
                    out[0] = Math.min(a, b);
                    out[1] = Math.max(a, b);
                    return;
                }
                case "Clamp" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(df);
                    double lo = ((Number) info.accessors[1].invoke(df)).doubleValue();
                    double hi = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    evalInterval(in, yMin, yMax, noStructures, out, depth + 1);
                    out[0] = Math.max(lo, Math.min(hi, out[0]));
                    out[1] = Math.max(lo, Math.min(hi, out[1]));
                    return;
                }
                case "Marker", "BlendDensity" -> {
                    if (sn.equals("BlendDensity")) {
                        // Safe only when Blender.empty() (verified by caller)
                        DensityFunction wrapped = (DensityFunction) info.accessors[0].invoke(df);
                        evalInterval(wrapped, yMin, yMax, noStructures, out, depth + 1);
                        return;
                    }
                    // Marker(type, wrapped)
                    for (int i = 0; i < info.accessors.length; i++) {
                        Object v = info.accessors[i].invoke(df);
                        if (v instanceof DensityFunction w) {
                            evalInterval(w, yMin, yMax, noStructures, out, depth + 1);
                            return;
                        }
                    }
                }
                case "Ap2" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction a = (DensityFunction) info.accessors[1].invoke(df);
                    DensityFunction b = (DensityFunction) info.accessors[2].invoke(df);
                    double[] ba = new double[2];
                    double[] bb = new double[2];
                    evalInterval(a, yMin, yMax, noStructures, ba, depth + 1);
                    evalInterval(b, yMin, yMax, noStructures, bb, depth + 1);
                    if (!Double.isFinite(ba[0]) || !Double.isFinite(ba[1])
                            || !Double.isFinite(bb[0]) || !Double.isFinite(bb[1])) {
                        fallbackInterval(df, out);
                        return;
                    }
                    switch (type) {
                        case "ADD" -> { out[0] = ba[0] + bb[0]; out[1] = ba[1] + bb[1]; return; }
                        case "MIN" -> { out[0] = Math.min(ba[0], bb[0]); out[1] = Math.min(ba[1], bb[1]); return; }
                        case "MAX" -> { out[0] = Math.max(ba[0], bb[0]); out[1] = Math.max(ba[1], bb[1]); return; }
                        case "MUL" -> {
                            double p1 = ba[0] * bb[0], p2 = ba[0] * bb[1];
                            double p3 = ba[1] * bb[0], p4 = ba[1] * bb[1];
                            out[0] = Math.min(Math.min(p1, p2), Math.min(p3, p4));
                            out[1] = Math.max(Math.max(p1, p2), Math.max(p3, p4));
                            return;
                        }
                    }
                }
                case "MulOrAdd" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(df);
                    double arg = ((Number) info.accessors[4].invoke(df)).doubleValue();
                    evalInterval(in, yMin, yMax, noStructures, out, depth + 1);
                    if (!Double.isFinite(out[0]) || !Double.isFinite(out[1])) {
                        fallbackInterval(df, out);
                        return;
                    }
                    if (type.equals("ADD")) {
                        out[0] += arg;
                        out[1] += arg;
                        return;
                    }
                    if (type.equals("MUL")) {
                        double p1 = out[0] * arg, p2 = out[1] * arg;
                        out[0] = Math.min(p1, p2);
                        out[1] = Math.max(p1, p2);
                        return;
                    }
                }
                case "Mapped" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(df);
                    evalInterval(in, yMin, yMax, noStructures, out, depth + 1);
                    if (!Double.isFinite(out[0]) || !Double.isFinite(out[1])) {
                        fallbackInterval(df, out);
                        return;
                    }
                    switch (type) {
                        case "ABS" -> {
                            if (out[0] <= 0.0 && out[1] >= 0.0) {
                                out[1] = Math.max(-out[0], out[1]);
                                out[0] = 0.0;
                            } else {
                                double a = Math.abs(out[0]), b = Math.abs(out[1]);
                                out[0] = Math.min(a, b);
                                out[1] = Math.max(a, b);
                            }
                            return;
                        }
                        case "SQUARE" -> {
                            double a = out[0] * out[0], b = out[1] * out[1];
                            out[0] = (out[0] <= 0.0 && out[1] >= 0.0) ? 0.0 : Math.min(a, b);
                            out[1] = Math.max(a, b);
                            return;
                        }
                        case "CUBE" -> {
                            out[0] = out[0] * out[0] * out[0];
                            out[1] = out[1] * out[1] * out[1];
                            return;
                        }
                        case "HALF_NEGATIVE" -> {
                            out[0] = out[0] > 0.0 ? out[0] : out[0] * 0.5;
                            out[1] = out[1] > 0.0 ? out[1] : out[1] * 0.5;
                            return;
                        }
                        case "QUARTER_NEGATIVE" -> {
                            out[0] = out[0] > 0.0 ? out[0] : out[0] * 0.25;
                            out[1] = out[1] > 0.0 ? out[1] : out[1] * 0.25;
                            return;
                        }
                        case "SQUEEZE" -> {
                            double c0 = Math.max(-1.0, Math.min(1.0, out[0]));
                            double c1 = Math.max(-1.0, Math.min(1.0, out[1]));
                            out[0] = c0 / 2.0 - c0 * c0 * c0 / 24.0;
                            out[1] = c1 / 2.0 - c1 * c1 * c1 / 24.0;
                            return;
                        }
                    }
                }
                case "RangeChoice" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(df);
                    double minInc = ((Number) info.accessors[1].invoke(df)).doubleValue();
                    double maxExc = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    DensityFunction whenIn = (DensityFunction) info.accessors[3].invoke(df);
                    DensityFunction whenOut = (DensityFunction) info.accessors[4].invoke(df);
                    double[] bi = new double[2];
                    evalInterval(in, yMin, yMax, noStructures, bi, depth + 1);
                    if (bi[1] < minInc || bi[0] >= maxExc) {
                        evalInterval(whenOut, yMin, yMax, noStructures, out, depth + 1);
                        return;
                    }
                    if (bi[0] >= minInc && bi[1] < maxExc) {
                        evalInterval(whenIn, yMin, yMax, noStructures, out, depth + 1);
                        return;
                    }
                    double[] b1 = new double[2], b2 = new double[2];
                    evalInterval(whenIn, yMin, yMax, noStructures, b1, depth + 1);
                    evalInterval(whenOut, yMin, yMax, noStructures, b2, depth + 1);
                    out[0] = Math.min(b1[0], b2[0]);
                    out[1] = Math.max(b1[1], b2[1]);
                    return;
                }
            }
        } catch (Throwable ignored) { }
        fallbackInterval(df, out);
    }

    private static double clampedMap(double y, double fromY, double toY, double fromV, double toV) {
        double t = (toY == fromY) ? 0.0 : (y - fromY) / (toY - fromY);
        if (t <= 0.0) return fromV;
        if (t >= 1.0) return toV;
        return fromV + t * (toV - fromV);
    }

    /* =========================================================================
     * 4. 4096-SLOT (2-WAY ASSOCIATIVE) BASE HEIGHT CACHE
     *    Fixes: generator identity, (0, Integer.MIN_VALUE) key collision,
     *    epoch-based real clear(), consistent put() checks & miss accounting.
     * ========================================================================= */
    public static final class BaseHeightCache {
        private static final int BUCKETS = 2048;
        private static final int MASK = BUCKETS - 1;
        private static final int SLOTS = BUCKETS * 2;
        private static final AtomicInteger EPOCH = new AtomicInteger(1);

        private static final class Ring {
            final long[] keys = new long[SLOTS];
            final int[] epochs = new int[SLOTS]; // 0 == empty
            final int[] genIds = new int[SLOTS];
            final int[] genHashes = new int[SLOTS];
            final int[] minYs = new int[SLOTS];
            final int[] heights = new int[SLOTS];
            final byte[] typeOrd = new byte[SLOTS];
            final int[] vals = new int[SLOTS];
            final byte[] lru = new byte[BUCKETS];
        }

        private static final ThreadLocal<Ring> TL_RING = ThreadLocal.withInitial(Ring::new);

        private static int idOf(Object generator, RandomState rs) {
            if ((Object) rs instanceof RandomStateDuck duck) return duck.concorde$getGenId();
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
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.baseHeightCache) return Integer.MIN_VALUE;
            int epoch = EPOCH.get();
            int genId = idOf(generator, rs);
            int genHash = System.identityHashCode(generator);
            int typeIdx = type.ordinal();
            long key = ChunkPos.asLong(x, z);
            int minY = level.getMinBuildHeight();
            int h = level.getHeight();
            Ring r = TL_RING.get();
            int b = bucket(x, z, typeIdx);
            int s0 = b << 1;
            if (r.epochs[s0] == epoch && r.keys[s0] == key && r.genIds[s0] == genId
                    && r.genHashes[s0] == genHash && r.typeOrd[s0] == (byte) typeIdx
                    && r.minYs[s0] == minY && r.heights[s0] == h) {
                r.lru[b] = 1;
                ConcordeTelemetry.baseHeightHits.increment();
                return r.vals[s0];
            }
            int s1 = s0 | 1;
            if (r.epochs[s1] == epoch && r.keys[s1] == key && r.genIds[s1] == genId
                    && r.genHashes[s1] == genHash && r.typeOrd[s1] == (byte) typeIdx
                    && r.minYs[s1] == minY && r.heights[s1] == h) {
                r.lru[b] = 0;
                ConcordeTelemetry.baseHeightHits.increment();
                return r.vals[s1];
            }
            return Integer.MIN_VALUE;
        }

        public static void put(Object generator, RandomState rs, LevelHeightAccessor level,
                               int x, int z, Heightmap.Types type, int value) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.baseHeightCache) return;
            int epoch = EPOCH.get();
            int genId = idOf(generator, rs);
            int genHash = System.identityHashCode(generator);
            int typeIdx = type.ordinal();
            long key = ChunkPos.asLong(x, z);
            int minY = level.getMinBuildHeight();
            int h = level.getHeight();
            Ring r = TL_RING.get();
            int b = bucket(x, z, typeIdx);
            int s0 = b << 1;
            int s1 = s0 | 1;
            int slot;
            boolean isOverwrite = false;
            if (r.epochs[s0] == epoch && r.keys[s0] == key && r.genIds[s0] == genId
                    && r.genHashes[s0] == genHash && r.typeOrd[s0] == (byte) typeIdx
                    && r.minYs[s0] == minY && r.heights[s0] == h) {
                slot = s0;
                isOverwrite = true;
            } else if (r.epochs[s1] == epoch && r.keys[s1] == key && r.genIds[s1] == genId
                    && r.genHashes[s1] == genHash && r.typeOrd[s1] == (byte) typeIdx
                    && r.minYs[s1] == minY && r.heights[s1] == h) {
                slot = s1;
                isOverwrite = true;
            } else {
                slot = (r.lru[b] == 0) ? s0 : s1;
            }
            r.lru[b] = (byte) ((slot & 1) ^ 1);
            r.epochs[slot] = epoch;
            r.keys[slot] = key;
            r.genIds[slot] = genId;
            r.genHashes[slot] = genHash;
            r.typeOrd[slot] = (byte) typeIdx;
            r.minYs[slot] = minY;
            r.heights[slot] = h;
            r.vals[slot] = value;
            if (!isOverwrite) ConcordeTelemetry.baseHeightMisses.increment();
        }

        public static void clear() {
            EPOCH.incrementAndGet();
        }
    }
}
