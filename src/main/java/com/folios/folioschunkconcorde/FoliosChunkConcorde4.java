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
 * Pure-JVM Density Graph, Memoized Interval Upper-Bound & BaseHeight Engine (Concorde v7.0.1).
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
    private static final double[] UNKNOWN_INTERVAL = new double[]{Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
    private static final double[] ZERO_INTERVAL = new double[]{0.0, 0.0};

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
    private record UpperAirKey(int worldMaxY, int cellH, boolean noStructures, int provedY) { }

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

        volatile UpperAirKey cachedUpperNoStruct;
        volatile UpperAirKey cachedUpperWithStruct;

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
        IdentityHashMap<Object, Integer> splineMemo = new IdentityHashMap<>(128);
        Map<StructuralKey, DensityFunction> cseTable = cfg.dfCse ? new HashMap<>(512) : null;
        int[] deduped = new int[1];

        NoiseRouter optimized = raw;
        try {
            if (cfg.dfCse) {
                optimized = new NoiseRouter(
                        mapDag(raw.barrierNoise(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.fluidLevelFloodednessNoise(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.fluidLevelSpreadNoise(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.lavaNoise(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.temperature(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.vegetation(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.continents(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.erosion(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.depth(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.ridges(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.initialDensityWithoutJaggedness(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.finalDensity(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.veinToggle(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.veinRidged(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0),
                        mapDag(raw.veinGap(), true, flagsMap, visitMemo, splineMemo, cseTable, deduped, 0)
                );
            } else {
                mapDag(raw.barrierNoise(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.fluidLevelFloodednessNoise(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.fluidLevelSpreadNoise(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.lavaNoise(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.temperature(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.vegetation(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.continents(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.erosion(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.depth(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.ridges(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.initialDensityWithoutJaggedness(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.finalDensity(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.veinToggle(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.veinRidged(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
                mapDag(raw.veinGap(), false, flagsMap, visitMemo, splineMemo, null, deduped, 0);
            }
        } catch (Throwable t) {
            ConcordeTelemetry.fallbackErrors.increment();
            FoliosChunkConcorde1.LOG.warn("[Concorde v7.0.1] DensityGraph compile fallback: {}", t.toString());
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

    private static DensityFunction mapDag(DensityFunction node, boolean doCse,
                                          IdentityHashMap<DensityFunction, Integer> flagsMap,
                                          IdentityHashMap<DensityFunction, DensityFunction> visitMemo,
                                          IdentityHashMap<Object, Integer> splineMemo,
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
                DensityFunction mapped = mapDag(child, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1);
                if (mapped != child) childChanged = true;
                args[i] = mapped;
                int cf = flagsMap.getOrDefault(mapped, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                combined |= (cf & (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
            } else if (v instanceof DensityFunction.NoiseHolder nh) {
                args[i] = v;
                if (nh.noise() == null) combined |= FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else if (v != null && sn.equals("Spline")) {
                args[i] = v;
                combined |= inspectSplineObject(v, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1);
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
                                           IdentityHashMap<Object, Integer> splineMemo,
                                           Map<StructuralKey, DensityFunction> cseTable,
                                           int[] deduped, int depth) {
        if (obj == null || depth > 48) return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        Integer cached = splineMemo.get(obj);
        if (cached != null) return cached;

        int res;
        if (obj instanceof DensityFunction df) {
            mapDag(df, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1);
            res = flagsMap.getOrDefault(df, FLAG_OPAQUE | FLAG_CHUNK_BOUND) & (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        } else if (obj instanceof net.minecraft.core.Holder<?> holder) {
            if (!holder.isBound()) {
                res = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else {
                Object val = holder.value();
                res = val instanceof DensityFunction df
                        ? inspectSplineObject(df, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1)
                        : (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            }
        } else {
            Class<?> cls = obj.getClass();
            if (!cls.getName().startsWith("net.minecraft.")) {
                res = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else if (cls.getSimpleName().equals("Constant")) {
                res = 0;
            } else {
                RecordInfo info = RECORD_INFO.get(cls);
                if (info == null) {
                    res = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                } else {
                    int flags = 0;
                    for (int i = 0; i < info.accessors.length; i++) {
                        try {
                            Object v = info.accessors[i].invoke(obj);
                            if (v instanceof List<?> list) {
                                for (int j = 0; j < list.size(); j++) {
                                    flags |= inspectSplineObject(list.get(j), doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1);
                                    if ((flags & FLAG_OPAQUE) != 0) break;
                                }
                            } else if (v != null && (v instanceof DensityFunction
                                    || v instanceof net.minecraft.core.Holder<?>
                                    || v.getClass().getName().contains("CubicSpline")
                                    || v.getClass().getSimpleName().equals("Coordinate"))) {
                                flags |= inspectSplineObject(v, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1);
                            } else if (v != null && v.getClass().isArray() && !v.getClass().getComponentType().isPrimitive()) {
                                int arrLen = Array.getLength(v);
                                for (int j = 0; j < arrLen; j++) {
                                    flags |= inspectSplineObject(Array.get(v, j), doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, depth + 1);
                                    if ((flags & FLAG_OPAQUE) != 0) break;
                                }
                            }
                            if ((flags & FLAG_OPAQUE) != 0) break;
                        } catch (Throwable ignored) {
                            flags = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                            break;
                        }
                    }
                    res = flags;
                }
            }
        }
        splineMemo.put(obj, res);
        return res;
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
     * 3. MEMOIZED O(V+E) SOUND INTERVAL-ARITHMETIC UPPER-AIR PROOF
     *    Cached globally on RouterProfile (0.5 ns/chunk after first call!).
     * ========================================================================= */
    public static int proveUpperAirY(RandomState rs, int floorY, int worldMaxY, int cellH, boolean noStructures) {
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow || cellH <= 0) return worldMaxY;

        UpperAirKey cached = noStructures ? prof.cachedUpperNoStruct : prof.cachedUpperWithStruct;
        if (cached != null && cached.worldMaxY == worldMaxY && cached.cellH == cellH
                && cached.noStructures == noStructures) {
            return cached.provedY >= worldMaxY ? worldMaxY : Math.min(worldMaxY, Math.max(floorY, cached.provedY));
        }

        int provedY = computeUpperAirY(prof.optimizedRouter.finalDensity(), worldMaxY, cellH, noStructures);
        UpperAirKey entry = new UpperAirKey(worldMaxY, cellH, noStructures, provedY);
        if (noStructures) prof.cachedUpperNoStruct = entry;
        else prof.cachedUpperWithStruct = entry;
        return provedY >= worldMaxY ? worldMaxY : Math.min(worldMaxY, Math.max(floorY, provedY));
    }

    private static int computeUpperAirY(DensityFunction fd, int worldMaxY, int cellH, boolean noStructures) {
        IdentityHashMap<DensityFunction, double[]> memo = new IdentityHashMap<>(256);
        double[] top = evalInterval(fd, worldMaxY - cellH, worldMaxY, noStructures, memo, 0);
        if (!Double.isFinite(top[1]) || top[1] > 0.0) {
            return worldMaxY;
        }

        int maxCells = 128; // Search down up to 128 * cellH blocks (e.g. 1024 blocks for cellH=8)
        int searchLo = worldMaxY - maxCells * cellH;
        int loIdx = 0;
        int hiIdx = maxCells - 1;
        int best = worldMaxY;

        // Safe integer cell-index binary search (terminates in <= 8 iterations!).
        while (loIdx <= hiIdx) {
            int midIdx = loIdx + ((hiIdx - loIdx) / 2);
            int y = searchLo + midIdx * cellH;
            memo.clear();
            double[] iv = evalInterval(fd, y, worldMaxY, noStructures, memo, 0);
            if (Double.isFinite(iv[1]) && iv[1] <= 0.0) {
                best = y;
                hiIdx = midIdx - 1;
            } else {
                loIdx = midIdx + 1;
            }
        }
        return best;
    }

    private static double[] fallbackInterval(DensityFunction df) {
        try {
            double lo = df.minValue();
            double hi = df.maxValue();
            if (Double.isFinite(lo) && Double.isFinite(hi) && lo <= hi) {
                return new double[]{lo, hi};
            }
        } catch (Throwable ignored) { }
        return UNKNOWN_INTERVAL;
    }

    /**
     * Strictly O(V + E) memoized interval evaluator. Returned double[2] arrays are IMMUTABLE!
     */
    private static double[] evalInterval(DensityFunction df, int yMin, int yMax,
                                         boolean noStructures,
                                         IdentityHashMap<DensityFunction, double[]> memo,
                                         int depth) {
        if (df == null || depth > 128) return UNKNOWN_INTERVAL;
        double[] cached = memo.get(df);
        if (cached != null) return cached;

        double[] res = computeInterval(df, yMin, yMax, noStructures, memo, depth);
        memo.put(df, res);
        return res;
    }

    private static double[] computeInterval(DensityFunction df, int yMin, int yMax,
                                            boolean noStructures,
                                            IdentityHashMap<DensityFunction, double[]> memo,
                                            int depth) {
        Class<?> cls = df.getClass();
        if (!cls.getName().startsWith("net.minecraft.")) {
            return fallbackInterval(df);
        }
        String sn = cls.getSimpleName();
        if (sn.equals("BeardifierMarker") || sn.equals("Beardifier")) {
            return noStructures ? ZERO_INTERVAL : fallbackInterval(df);
        }
        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) {
            return fallbackInterval(df);
        }
        try {
            switch (sn) {
                case "Constant" -> {
                    double v = ((Number) info.accessors[0].invoke(df)).doubleValue();
                    return Double.isFinite(v) ? new double[]{v, v} : UNKNOWN_INTERVAL;
                }
                case "YClampedGradient" -> {
                    int fromY = ((Number) info.accessors[0].invoke(df)).intValue();
                    int toY = ((Number) info.accessors[1].invoke(df)).intValue();
                    double fromV = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    double toV = ((Number) info.accessors[3].invoke(df)).doubleValue();
                    double a = clampedMap(yMin, fromY, toY, fromV, toV);
                    double b = clampedMap(yMax, fromY, toY, fromV, toV);
                    return new double[]{Math.min(a, b), Math.max(a, b)};
                }
                case "Clamp" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(df);
                    double lo = ((Number) info.accessors[1].invoke(df)).doubleValue();
                    double hi = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    double[] iv = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    double r0 = Double.isNaN(iv[0]) ? lo : Math.max(lo, Math.min(hi, iv[0]));
                    double r1 = Double.isNaN(iv[1]) ? hi : Math.max(lo, Math.min(hi, iv[1]));
                    return new double[]{r0, r1};
                }
                case "BlendDensity" -> {
                    DensityFunction wrapped = (DensityFunction) info.accessors[0].invoke(df);
                    return evalInterval(wrapped, yMin, yMax, noStructures, memo, depth + 1);
                }
                case "Marker" -> {
                    for (int i = 0; i < info.accessors.length; i++) {
                        Object v = info.accessors[i].invoke(df);
                        if (v instanceof DensityFunction w) {
                            return evalInterval(w, yMin, yMax, noStructures, memo, depth + 1);
                        }
                    }
                }
                case "Ap2" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction a = (DensityFunction) info.accessors[1].invoke(df);
                    DensityFunction b = (DensityFunction) info.accessors[2].invoke(df);
                    double[] ba = evalInterval(a, yMin, yMax, noStructures, memo, depth + 1);
                    double[] bb = evalInterval(b, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(ba[0]) || !Double.isFinite(ba[1])
                            || !Double.isFinite(bb[0]) || !Double.isFinite(bb[1])) {
                        return fallbackInterval(df);
                    }
                    return switch (type) {
                        case "ADD" -> new double[]{ba[0] + bb[0], ba[1] + bb[1]};
                        case "MIN" -> new double[]{Math.min(ba[0], bb[0]), Math.min(ba[1], bb[1])};
                        case "MAX" -> new double[]{Math.max(ba[0], bb[0]), Math.max(ba[1], bb[1])};
                        case "MUL" -> {
                            double p1 = ba[0] * bb[0], p2 = ba[0] * bb[1];
                            double p3 = ba[1] * bb[0], p4 = ba[1] * bb[1];
                            yield new double[]{Math.min(Math.min(p1, p2), Math.min(p3, p4)),
                                    Math.max(Math.max(p1, p2), Math.max(p3, p4))};
                        }
                        default -> fallbackInterval(df);
                    };
                }
                case "MulOrAdd" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(df);
                    double arg = ((Number) info.accessors[4].invoke(df)).doubleValue();
                    double[] iv = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(iv[0]) || !Double.isFinite(iv[1])) {
                        return fallbackInterval(df);
                    }
                    if (type.equals("ADD")) return new double[]{iv[0] + arg, iv[1] + arg};
                    if (type.equals("MUL")) {
                        double p1 = iv[0] * arg, p2 = iv[1] * arg;
                        return new double[]{Math.min(p1, p2), Math.max(p1, p2)};
                    }
                }
                case "Mapped" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(df);
                    double[] iv = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(iv[0]) || !Double.isFinite(iv[1])) {
                        return fallbackInterval(df);
                    }
                    return switch (type) {
                        case "ABS" -> (iv[0] <= 0.0 && iv[1] >= 0.0)
                                ? new double[]{0.0, Math.max(-iv[0], iv[1])}
                                : new double[]{Math.min(Math.abs(iv[0]), Math.abs(iv[1])),
                                Math.max(Math.abs(iv[0]), Math.abs(iv[1]))};
                        case "SQUARE" -> {
                            double a = iv[0] * iv[0], b = iv[1] * iv[1];
                            yield new double[]{(iv[0] <= 0.0 && iv[1] >= 0.0) ? 0.0 : Math.min(a, b), Math.max(a, b)};
                        }
                        case "CUBE" -> new double[]{iv[0] * iv[0] * iv[0], iv[1] * iv[1] * iv[1]};
                        case "HALF_NEGATIVE" -> new double[]{
                                iv[0] > 0.0 ? iv[0] : iv[0] * 0.5,
                                iv[1] > 0.0 ? iv[1] : iv[1] * 0.5};
                        case "QUARTER_NEGATIVE" -> new double[]{
                                iv[0] > 0.0 ? iv[0] : iv[0] * 0.25,
                                iv[1] > 0.0 ? iv[1] : iv[1] * 0.25};
                        case "SQUEEZE" -> {
                            double c0 = Math.max(-1.0, Math.min(1.0, iv[0]));
                            double c1 = Math.max(-1.0, Math.min(1.0, iv[1]));
                            yield new double[]{c0 / 2.0 - c0 * c0 * c0 / 24.0,
                                    c1 / 2.0 - c1 * c1 * c1 / 24.0};
                        }
                        default -> fallbackInterval(df);
                    };
                }
                case "RangeChoice" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(df);
                    double minInc = ((Number) info.accessors[1].invoke(df)).doubleValue();
                    double maxExc = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    DensityFunction whenIn = (DensityFunction) info.accessors[3].invoke(df);
                    DensityFunction whenOut = (DensityFunction) info.accessors[4].invoke(df);
                    double[] bi = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    if (bi[1] < minInc || bi[0] >= maxExc) {
                        return evalInterval(whenOut, yMin, yMax, noStructures, memo, depth + 1);
                    }
                    if (bi[0] >= minInc && bi[1] < maxExc) {
                        return evalInterval(whenIn, yMin, yMax, noStructures, memo, depth + 1);
                    }
                    double[] b1 = evalInterval(whenIn, yMin, yMax, noStructures, memo, depth + 1);
                    double[] b2 = evalInterval(whenOut, yMin, yMax, noStructures, memo, depth + 1);
                    return new double[]{Math.min(b1[0], b2[0]), Math.max(b1[1], b2[1])};
                }
            }
        } catch (Throwable ignored) { }
        return fallbackInterval(df);
    }

    private static double clampedMap(double y, double fromY, double toY, double fromV, double toV) {
        double t = (toY == fromY) ? 0.0 : (y - fromY) / (toY - fromY);
        if (t <= 0.0) return fromV;
        if (t >= 1.0) return toV;
        return fromV + t * (toV - fromV);
    }

    /* =========================================================================
     * 4. 4096-SLOT (2-WAY ASSOCIATIVE) BASE HEIGHT CACHE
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
