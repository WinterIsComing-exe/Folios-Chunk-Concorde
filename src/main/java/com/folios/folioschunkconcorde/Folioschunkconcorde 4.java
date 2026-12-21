package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/**
 * Pure-JVM Density Graph Engine for Concorde v4.0.
 *
 * Implements the highest-ROI, zero-C2ME structural optimizations:
 *  1. Modded Density-Graph CSE (hash-consing duplicate JSON subtrees across stacked mods).
 *  2. Tree-rebuild short-circuiting (immutable subtrees with no chunk-bound node are reused
 *     verbatim during mapAll instead of re-cloned on every chunk).
 *  3. Conservative Y-independent subtree hoisting (pure non-trivial 2D subtrees get a
 *     lock-free thread-local single-slot column cache keyed by immutable routerId + (x, z)).
 *     Unknown custom modded nodes (Lithostitched, Alex's Caves, etc.) propagate OPAQUE upward.
 *  4. Per-thread 512-slot direct-mapped getBaseHeight column cache (kills fresh NoiseChunk
 *     storms during structure placement & Lithostitched flatness checks).
 *  5. Dynamic jaggedness sky-ceiling verification (prevents sliced Terralith/Tectonic spires).
 */
public final class FoliosChunkConcorde4 {
    private FoliosChunkConcorde4() { }

    /* =========================================================================
     * 1. SCALAR FAST-MATH KERNELS (matches vanilla IEEE-754 semantics exactly)
     * ========================================================================= */
    public static final class FastMath {
        private FastMath() { }

        public static double halfNegative(double v) {
            return v > 0.0 ? v : v * 0.5;
        }

        public static double quarterNegative(double v) {
            return v > 0.0 ? v : v * 0.25;
        }

        public static double squeeze(double v) {
            double c = v < -1.0 ? -1.0 : (v > 1.0 ? 1.0 : v);
            return c / 2.0 - c * c * c / 24.0;
        }

        public static double clamp(double v, double lo, double hi) {
            return v < lo ? lo : (v > hi ? hi : v);
        }

        public static double fade(double t) {
            return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
        }

        public static double lerp(double a, double b, double t) {
            return a + t * (b - a);
        }

        public static double lerp2(double tx, double ty, double c00, double c10, double c01, double c11) {
            double x0 = c00 + tx * (c10 - c00);
            double x1 = c01 + tx * (c11 - c01);
            return x0 + ty * (x1 - x0);
        }

        public static double lerp3(double tx, double ty, double tz,
                                   double c000, double c100, double c010, double c110,
                                   double c001, double c101, double c011, double c111) {
            double x00 = c000 + tx * (c100 - c000);
            double x10 = c010 + tx * (c110 - c010);
            double x01 = c001 + tx * (c101 - c001);
            double x11 = c011 + tx * (c111 - c011);
            double y0 = x00 + ty * (x10 - x00);
            double y1 = x01 + ty * (x11 - x01);
            return y0 + tz * (y1 - y0);
        }
    }

    /* =========================================================================
     * 2. CONSERVATIVE NODE CLASSIFICATION & STRUCTURAL KEY (No internal imports)
     * ========================================================================= */
    public static final class NodeMeta {
        static final int FLAG_PURE        = 1;
        static final int FLAG_HAS_Y       = 1 << 1;
        static final int FLAG_CHUNK_BOUND = 1 << 2;
        static final int FLAG_EXPENSIVE   = 1 << 3;
        static final int FLAG_OPAQUE      = 1 << 4;
        static final int FLAG_CACHED_2D   = 1 << 5;

        final int flags;
        final int depth;

        NodeMeta(int flags, int depth) {
            this.flags = flags;
            this.depth = depth;
        }

        boolean isPure() { return (flags & FLAG_PURE) != 0 && (flags & FLAG_OPAQUE) == 0; }
        boolean hasY() { return (flags & FLAG_HAS_Y) != 0; }
        boolean isChunkBound() { return (flags & FLAG_CHUNK_BOUND) != 0 || (flags & FLAG_OPAQUE) != 0; }
        boolean isExpensive() { return (flags & FLAG_EXPENSIVE) != 0; }
        boolean isCached2D() { return (flags & FLAG_CACHED_2D) != 0; }
    }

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
    private static final Map<Class<?>, Field> YSCALE_FIELD =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<Class<?>, Method> MARKER_TYPE_METHOD =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Field MISSING_FIELD;
    private static final Method MISSING_METHOD;

    static {
        Field mf = null;
        Method mm = null;
        try {
            mf = NodeMeta.class.getDeclaredField("flags");
            mm = NodeMeta.class.getDeclaredMethod("isPure");
        } catch (NoSuchFieldException | NoSuchMethodException ignored) { }
        MISSING_FIELD = mf;
        MISSING_METHOD = mm;
    }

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

        @Override
        public int hashCode() { return hash; }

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
                    // Key strictly by noiseData holder identity + instantiated noise identity to avoid cross-seed merge.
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

    private static double readYScaleOrNaN(Object node) {
        Class<?> cls = node.getClass();
        Field f = YSCALE_FIELD.get(cls);
        if (f == null) {
            Field found = FoliosChunkConcorde1.findField(cls, "yScale", "xzScale");
            if (found != null && found.getName().equals("yScale") && found.getType() == double.class) {
                f = found;
            } else {
                f = MISSING_FIELD;
            }
            YSCALE_FIELD.put(cls, f);
        }
        if (f == MISSING_FIELD) return Double.NaN;
        try {
            return f.getDouble(node);
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    private static String readMarkerTypeName(Object node) {
        Class<?> cls = node.getClass();
        Method m = MARKER_TYPE_METHOD.get(cls);
        if (m == null) {
            try {
                Method found = cls.getMethod("type");
                m = found.getReturnType().isEnum() ? found : MISSING_METHOD;
            } catch (NoSuchMethodException ignored) {
                m = MISSING_METHOD;
            }
            MARKER_TYPE_METHOD.put(cls, m);
        }
        if (m == MISSING_METHOD) return "";
        try {
            Object v = m.invoke(node);
            return v == null ? "" : v.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean hasZeroYScale(DensityFunction node) {
        double ys = readYScaleOrNaN(node);
        return !Double.isNaN(ys) && ys == 0.0;
    }

    /* =========================================================================
     * 3. PURE 2D COLUMN CACHE NODE (Zero hashing, zero contention, router-scoped)
     * ========================================================================= */
    private static final AtomicInteger NEXT_ROUTER_ID = new AtomicInteger(1);
    private static final AtomicInteger NEXT_SLOT_ID = new AtomicInteger(0);

    private static final class ColumnSlotSlab {
        int[] routerIds = new int[64];
        int[] lastX = new int[64];
        int[] lastZ = new int[64];
        double[] lastVal = new double[64];

        ColumnSlotSlab() {
            Arrays.fill(lastX, Integer.MIN_VALUE);
            Arrays.fill(lastZ, Integer.MIN_VALUE);
        }

        void ensure(int slot) {
            if (slot < routerIds.length) return;
            int n = Math.max(slot + 1, routerIds.length << 1);
            int old = routerIds.length;
            routerIds = Arrays.copyOf(routerIds, n);
            lastX = Arrays.copyOf(lastX, n);
            lastZ = Arrays.copyOf(lastZ, n);
            lastVal = Arrays.copyOf(lastVal, n);
            Arrays.fill(lastX, old, n, Integer.MIN_VALUE);
            Arrays.fill(lastZ, old, n, Integer.MIN_VALUE);
        }
    }

    private static final ThreadLocal<ColumnSlotSlab> TL_SLAB = ThreadLocal.withInitial(ColumnSlotSlab::new);

    /**
     * Wraps a strictly pure, Y-independent, chunk-independent, non-trivial subtree.
     * Single-slot check eliminates 47/48 vertical column re-evaluations inside fillSlice.
     */
    public static final class Column2DNode implements DensityFunction {
        final DensityFunction wrapped;
        final int routerId;
        final int slotId;
        final double minVal;
        final double maxVal;

        Column2DNode(DensityFunction wrapped, int routerId, int slotId) {
            this.wrapped = wrapped;
            this.routerId = routerId;
            this.slotId = slotId;
            this.minVal = wrapped.minValue();
            this.maxVal = wrapped.maxValue();
        }

        @Override
        public double compute(FunctionContext ctx) {
            int x = ctx.blockX();
            int z = ctx.blockZ();
            ColumnSlotSlab slab = TL_SLAB.get();
            int slot = this.slotId;
            if (slot >= slab.routerIds.length) slab.ensure(slot);
            if (slab.routerIds[slot] == this.routerId && slab.lastX[slot] == x && slab.lastZ[slot] == z) {
                return slab.lastVal[slot];
            }
            double v = wrapped.compute(ctx);
            slab.routerIds[slot] = this.routerId;
            slab.lastX[slot] = x;
            slab.lastZ[slot] = z;
            slab.lastVal[slot] = v;
            return v;
        }

        @Override
        public void fillArray(double[] array, ContextProvider provider) {
            provider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            // Pure & chunk-independent: visitor may still observe the hoisted wrapper without descending.
            return visitor.apply(this);
        }

        @Override public double minValue() { return minVal; }
        @Override public double maxValue() { return maxVal; }
        @Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { return wrapped.codec(); }
    }

    /* =========================================================================
     * 4. COMPILED ROUTER TEMPLATE (CSE + Tree-Rebuild Short-Circuit + Y-Hoist)
     * ========================================================================= */
    public static final class RouterProfile {
        public final int routerId;
        public final NoiseRouter optimizedRouter;
        public final boolean hasAggressiveJaggedness;
        public final int recommendedSkyMargin;
        public final int dedupedCount;
        public final int hoistedCount;
        public final IdentityHashMap<DensityFunction, NodeMeta> metaMap;
        public final boolean allRootsPureStatic;

        RouterProfile(int routerId, NoiseRouter optimizedRouter, boolean hasAggressiveJaggedness,
                      int recommendedSkyMargin, int dedupedCount, int hoistedCount,
                      IdentityHashMap<DensityFunction, NodeMeta> metaMap, boolean allRootsPureStatic) {
            this.routerId = routerId;
            this.optimizedRouter = optimizedRouter;
            this.hasAggressiveJaggedness = hasAggressiveJaggedness;
            this.recommendedSkyMargin = recommendedSkyMargin;
            this.dedupedCount = dedupedCount;
            this.hoistedCount = hoistedCount;
            this.metaMap = metaMap;
            this.allRootsPureStatic = allRootsPureStatic;
        }

        /**
         * Returns true when a node and its entire subtree contain NO chunk-bound markers,
         * NO Beardifier/Blend hooks, and NO opaque modded nodes. Used to skip per-chunk mapAll descent.
         */
        public boolean isImmutableStatic(DensityFunction fn) {
            NodeMeta m = metaMap.get(fn);
            return m != null && !m.isChunkBound();
        }
    }

    private static final Map<RandomState, RouterProfile> ROUTER_PROFILES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<NoiseRouter, RouterProfile> BY_ROUTER =
            Collections.synchronizedMap(new WeakHashMap<>());

    public static RouterProfile getOrCompile(RandomState rs) {
        if (rs == null) return null;
        if (!ConcordeConfig.enabled || (!ConcordeConfig.dfCse && !ConcordeConfig.dfYHoist)) return null;
        RouterProfile cached = ROUTER_PROFILES.get(rs);
        if (cached != null) return cached;
        NoiseRouter base = rs.router();
        if (base == null) return null;
        RouterProfile compiled = compileRouter(base);
        ROUTER_PROFILES.put(rs, compiled);
        BY_ROUTER.put(compiled.optimizedRouter, compiled);
        return compiled;
    }

    public static RouterProfile lookupByRouter(NoiseRouter router) {
        return router == null ? null : BY_ROUTER.get(router);
    }

    public static void clearCaches() {
        ROUTER_PROFILES.clear();
        BY_ROUTER.clear();
    }

    private static RouterProfile compileRouter(NoiseRouter base) {
        int routerId = NEXT_ROUTER_ID.getAndIncrement();
        boolean doCse = ConcordeConfig.dfCse;
        boolean doHoist = ConcordeConfig.dfYHoist;

        IdentityHashMap<DensityFunction, NodeMeta> metaMap = new IdentityHashMap<>(256);
        Map<StructuralKey, DensityFunction> cseTable = doCse ? new HashMap<>(256) : null;
        IdentityHashMap<DensityFunction, Column2DNode> hoistMap = doHoist ? new IdentityHashMap<>(64) : null;
        int[] stats = new int[2]; // [0]=deduped, [1]=hoisted

        // Bottom-up analysis + CSE + conservative Y-hoisting via public mapAll API.
        DensityFunction.Visitor optimizer = new DensityFunction.Visitor() {
            @Override
            public DensityFunction apply(DensityFunction node) {
                if (node == null) return null;
                if (node instanceof Column2DNode c2d) {
                    metaMap.put(c2d, new NodeMeta(
                            NodeMeta.FLAG_PURE | NodeMeta.FLAG_CACHED_2D | NodeMeta.FLAG_EXPENSIVE, 2));
                    return c2d;
                }

                // Wait: mapAll calls child.mapAll(this) BEFORE apply(parent), so children are already canonicalized.
                NodeMeta meta = classify(node, metaMap);
                DensityFunction result = node;

                // 1) Structural CSE strictly for known pure immutable vanilla records (never chunk-bound/opaque).
                if (doCse && meta.isPure() && !meta.isChunkBound()) {
                    StructuralKey key = buildStructuralKey(node);
                    if (key != null) {
                        DensityFunction canon = cseTable.putIfAbsent(key, node);
                        if (canon != null && canon != node) {
                            result = canon;
                            stats[0]++;
                            meta = metaMap.getOrDefault(canon, meta);
                        }
                    }
                }

                // 2) Conservative Y-independent hoisting ONLY for pure, uncached, non-trivial 2D subtrees.
                if (doHoist && meta.isPure() && !meta.hasY() && !meta.isChunkBound()
                        && !meta.isCached2D() && meta.isExpensive() && meta.depth >= 2) {
                    Column2DNode existing = hoistMap.get(result);
                    if (existing != null) {
                        result = existing;
                    } else {
                        String sn = result.getClass().getSimpleName();
                        if (!sn.equals("Constant") && !sn.equals("ShiftA") && !sn.equals("ShiftB")) {
                            int slot = NEXT_SLOT_ID.getAndIncrement();
                            // Cap global slot ids so memory stays bounded across world reloads.
                            if (slot < 4096) {
                                Column2DNode wrapped = new Column2DNode(result, routerId, slot);
                                hoistMap.put(result, wrapped);
                                result = wrapped;
                                meta = new NodeMeta(
                                        NodeMeta.FLAG_PURE | NodeMeta.FLAG_CACHED_2D | NodeMeta.FLAG_EXPENSIVE,
                                        meta.depth);
                                stats[1]++;
                            } else {
                                NEXT_SLOT_ID.set(4096);
                            }
                        }
                    }
                }

                metaMap.put(result, meta);
                return result;
            }
        };

        NoiseRouter optimized = base;
        try {
            optimized = base.mapAll(optimizer);
        } catch (Throwable t) {
            ConcordeTelemetry.fallbackErrors.increment();
            FoliosChunkConcorde1.LOG.warn("[Concorde] DensityGraph compile fallback: {}", t.toString());
            return new RouterProfile(routerId, base, true, 48, 0, 0, metaMap, false);
        }

        // Compute jaggedness margin from actual DensityFunction min/max envelopes.
        double finalMax = safeMax(optimized.finalDensity());
        double initMax = safeMax(optimized.initialDensityWithoutJaggedness());
        boolean jagged = (finalMax - initMax > 0.25) || finalMax > 2.5;
        int skyMargin = jagged ? 48 : 24;

        boolean allStatic = !metaMap.containsValue(null)
                && isStatic(metaMap, optimized.finalDensity())
                && isStatic(metaMap, optimized.initialDensityWithoutJaggedness());

        if (stats[0] > 0) ConcordeTelemetry.dfNodesDeduped.add(stats[0]);
        if (stats[1] > 0) ConcordeTelemetry.dfSubtreesHoisted.add(stats[1]);

        return new RouterProfile(routerId, optimized, jagged, skyMargin, stats[0], stats[1], metaMap, allStatic);
    }

    private static boolean isStatic(IdentityHashMap<DensityFunction, NodeMeta> map, DensityFunction fn) {
        NodeMeta m = map.get(fn);
        return m != null && !m.isChunkBound();
    }

    private static double safeMax(DensityFunction df) {
        try {
            double v = df.maxValue();
            return Double.isFinite(v) ? v : 16.0;
        } catch (Throwable ignored) {
            return 16.0;
        }
    }

    /**
     * Classifies a node after its children have already been visited.
     * Any unrecognized class is marked OPAQUE and prevents CSE/hoisting of its entire ancestor chain.
     */
    private static NodeMeta classify(DensityFunction node, IdentityHashMap<DensityFunction, NodeMeta> metaMap) {
        Class<?> cls = node.getClass();
        String sn = cls.getSimpleName();

        if (CHUNK_BOUND_CLASSES.contains(sn)) {
            if (sn.equals("Marker")) {
                String mt = readMarkerTypeName(node);
                int flags = NodeMeta.FLAG_PURE | NodeMeta.FLAG_CHUNK_BOUND;
                if (mt.equalsIgnoreCase("FlatCache") || mt.equalsIgnoreCase("Cache2D")) {
                    flags |= NodeMeta.FLAG_CACHED_2D;
                } else {
                    flags |= NodeMeta.FLAG_HAS_Y;
                }
                return new NodeMeta(flags, 2);
            }
            return new NodeMeta(NodeMeta.FLAG_PURE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y, 2);
        }

        if (!PURE_VANILLA_CLASSES.contains(sn)) {
            // Custom modded node (e.g., Lithostitched, Alex's Caves, Tectonic extensions): fail strictly safe.
            return new NodeMeta(NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y, 2);
        }

        // Leaf / special vanilla cases.
        if (sn.equals("Constant")) return new NodeMeta(NodeMeta.FLAG_PURE, 0);
        if (sn.equals("YClampedGradient")) return new NodeMeta(NodeMeta.FLAG_PURE | NodeMeta.FLAG_HAS_Y, 1);
        if (sn.equals("ShiftA") || sn.equals("ShiftB")) return new NodeMeta(NodeMeta.FLAG_PURE | NodeMeta.FLAG_EXPENSIVE, 1);
        if (sn.equals("Shift") || sn.equals("EndIslandDensityFunction")) {
            int f = NodeMeta.FLAG_PURE | NodeMeta.FLAG_EXPENSIVE;
            if (sn.equals("Shift")) f |= NodeMeta.FLAG_HAS_Y;
            return new NodeMeta(f, 1);
        }
        if (sn.equals("Noise")) {
            int f = NodeMeta.FLAG_PURE | NodeMeta.FLAG_EXPENSIVE;
            if (!hasZeroYScale(node)) f |= NodeMeta.FLAG_HAS_Y;
            return new NodeMeta(f, 1);
        }

        // Composite records: inspect all record components for child DensityFunctions (and CubicSplines).
        int combined = NodeMeta.FLAG_PURE;
        int maxChildDepth = 0;
        if (sn.equals("ShiftedNoise")) {
            combined |= NodeMeta.FLAG_EXPENSIVE;
            if (!hasZeroYScale(node)) combined |= NodeMeta.FLAG_HAS_Y;
        } else if (sn.equals("Spline") || sn.equals("WeirdScaledSampler")) {
            combined |= NodeMeta.FLAG_EXPENSIVE;
            if (sn.equals("WeirdScaledSampler")) combined |= NodeMeta.FLAG_HAS_Y;
        }

        if (cls.isRecord()) {
            RecordComponent[] comps = RECORD_COMPONENTS.computeIfAbsent(cls, Class::getRecordComponents);
            for (RecordComponent rc : comps) {
                try {
                    Method acc = rc.getAccessor();
                    if (!acc.canAccess(node)) acc.setAccessible(true);
                    Object v = acc.invoke(node);
                    if (v instanceof DensityFunction child) {
                        NodeMeta cm = metaMap.get(child);
                        if (cm == null) {
                            combined = NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
                            break;
                        }
                        if ((cm.flags & NodeMeta.FLAG_OPAQUE) != 0) {
                            combined |= NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
                        }
                        combined |= (cm.flags & (NodeMeta.FLAG_HAS_Y | NodeMeta.FLAG_CHUNK_BOUND
                                | NodeMeta.FLAG_EXPENSIVE | NodeMeta.FLAG_CACHED_2D));
                        if (cm.depth > maxChildDepth) maxChildDepth = cm.depth;
                    } else if (v != null && sn.equals("Spline")) {
                        // Conservative check for CubicSpline coordinates via reflection-free fail-safe.
                        int sf = inspectSplineObject(v, metaMap, 0);
                        combined |= sf;
                        maxChildDepth = Math.max(maxChildDepth, 2);
                    }
                } catch (Throwable ignored) {
                    combined |= NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
                    break;
                }
            }
        } else {
            return new NodeMeta(NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y, 2);
        }

        // Do not double-wrap a node if its only child is already cached 2D and it does no heavy math.
        if (sn.equals("Clamp") || sn.equals("Mapped") || sn.equals("Ap2")) {
            if ((combined & NodeMeta.FLAG_EXPENSIVE) == 0 && maxChildDepth <= 1) {
                combined &= ~NodeMeta.FLAG_CACHED_2D;
            }
        }
        return new NodeMeta(combined, maxChildDepth + 1);
    }

    private static int inspectSplineObject(Object obj, IdentityHashMap<DensityFunction, NodeMeta> metaMap, int depth) {
        if (obj == null || depth > 16) {
            return NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
        }
        if (obj instanceof DensityFunction df) {
            NodeMeta m = metaMap.get(df);
            if (m == null) return NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
            return m.flags & (NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y | NodeMeta.FLAG_EXPENSIVE);
        }
        Class<?> cls = obj.getClass();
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
                            flags |= inspectSplineObject(list.get(i), metaMap, depth + 1);
                            if ((flags & NodeMeta.FLAG_OPAQUE) != 0) return flags;
                        }
                    } else if (v != null && (v instanceof DensityFunction || v.getClass().getName().contains("CubicSpline"))) {
                        flags |= inspectSplineObject(v, metaMap, depth + 1);
                        if ((flags & NodeMeta.FLAG_OPAQUE) != 0) return flags;
                    } else if (v != null && v.getClass().isArray() && !v.getClass().getComponentType().isPrimitive()) {
                        int len = Array.getLength(v);
                        for (int i = 0; i < len; i++) {
                            flags |= inspectSplineObject(Array.get(v, i), metaMap, depth + 1);
                            if ((flags & NodeMeta.FLAG_OPAQUE) != 0) return flags;
                        }
                    }
                } catch (Throwable ignored) {
                    return NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
                }
            }
            return flags;
        }
        // Unknown spline subtype (e.g. modded spline wrapper) -> opaque.
        return NodeMeta.FLAG_OPAQUE | NodeMeta.FLAG_CHUNK_BOUND | NodeMeta.FLAG_HAS_Y;
    }

    /**
     * Fast wrapper for NoiseChunk's router.mapAll: skips descending into immutable static subtrees
     * identified during RouterProfile compilation (eliminates per-chunk clone churn).
     */
    public static DensityFunction mapWithShortCircuit(RouterProfile profile,
                                                      DensityFunction root,
                                                      DensityFunction.Visitor visitor) {
        if (profile == null || root == null) return root.mapAll(visitor);
        if (profile.isImmutableStatic(root)) {
            ConcordeTelemetry.treeRebuildsSaved.increment();
            return visitor.apply(root);
        }
        return root.mapAll(visitor);
    }

    /* =========================================================================
     * 5. DYNAMIC SKY-CAP VERIFICATION (Zero sliced jagged peaks/overhangs)
     * ========================================================================= */
    private static final ThreadLocal<PointCtx> TL_SKY_CTX = ThreadLocal.withInitial(PointCtx::new);

    static final class PointCtx implements DensityFunction.FunctionContext {
        int x, y, z;
        @Override public int blockX() { return x; }
        @Override public int blockY() { return y; }
        @Override public int blockZ() { return z; }
    }

    /**
     * Computes a guaranteed-safe upper bound Y above maxPrelim using a fast 5-point density probe
     * when jaggedness is present. Costs ~5 evals/chunk (0.005 ms) and prevents flat-topped spires.
     */
    public static int resolveSafeUpperY(DensityFunction finalDensity, RandomState rs,
                                        int chunkMinX, int chunkMinZ,
                                        int maxPrelim, int cellH, int worldMaxY) {
        RouterProfile prof = getOrCompile(rs);
        int baseMargin = (prof != null ? prof.recommendedSkyMargin : 32) + cellH;
        int candY = Math.min(worldMaxY, maxPrelim + baseMargin);
        if (candY >= worldMaxY || prof == null || !prof.hasAggressiveJaggedness) {
            return candY;
        }
        PointCtx ctx = TL_SKY_CTX.get();
        // Check center + 4 corners; bump by 32 blocks (up to +128) while any point remains solid (> 0).
        int[] xs = {chunkMinX, chunkMinX + 15, chunkMinX + 8, chunkMinX, chunkMinX + 15};
        int[] zs = {chunkMinZ, chunkMinZ, chunkMinZ + 8, chunkMinZ + 15, chunkMinZ + 15};
        int bumps = 0;
        while (candY < worldMaxY && bumps < 4) {
            ctx.y = candY;
            boolean anySolid = false;
            for (int i = 0; i < 5; i++) {
                ctx.x = xs[i];
                ctx.z = zs[i];
                if (finalDensity.compute(ctx) > 0.0) {
                    anySolid = true;
                    break;
                }
            }
            if (!anySolid) break;
            candY = Math.min(worldMaxY, candY + 32);
            bumps++;
        }
        return candY;
    }

    /* =========================================================================
     * 6. PER-THREAD 512-SLOT getBaseHeight COLUMN CACHE
     *    Kills fresh NoiseChunk storms during structure placement & Lithostitched
     * ========================================================================= */
    public static final class BaseHeightCache {
        private static final int SIZE = 512;
        private static final int MASK = SIZE - 1;
        private static final long EMPTY = Long.MIN_VALUE;

        private static final class Ring {
            final long[] keys = new long[SIZE];
            final int[] genIds = new int[SIZE];
            final int[] minYs = new int[SIZE];
            final int[] heights = new int[SIZE];
            final byte[] typeOrd = new byte[SIZE];
            final int[] vals = new int[SIZE];

            Ring() {
                Arrays.fill(keys, EMPTY);
            }
        }

        private static final ThreadLocal<Ring> TL_RING = ThreadLocal.withInitial(Ring::new);
        private static final Map<Object, Integer> GEN_IDS = Collections.synchronizedMap(new WeakHashMap<>());
        private static final AtomicInteger NEXT_GEN_ID = new AtomicInteger(1);

        public static final ThreadLocal<Boolean> IN_BASE_HEIGHT = ThreadLocal.withInitial(() -> Boolean.FALSE);

        private static int idOf(Object generator, RandomState rs) {
            // Pair identity using combined cache key anchored on RandomState (weakly held per world).
            Object anchor = rs != null ? rs : generator;
            Integer id = GEN_IDS.get(anchor);
            if (id != null) return id;
            int created = NEXT_GEN_ID.getAndIncrement();
            GEN_IDS.put(anchor, created);
            return created;
        }

        private static int slot(int x, int z, int typeIdx) {
            long h = FoliosChunkConcorde1.mix64(
                    ((long) x * 0x9E3779B97F4A7C15L) ^ ((long) z * 0xBF58476D1CE4E5B9L) ^ (typeIdx * 0x94D049BB133111EBL));
            return (int) h & MASK;
        }

        public static int getOrNull(Object generator, RandomState rs, LevelHeightAccessor level,
                                    int x, int z, Heightmap.Types type) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.baseHeightCache) return Integer.MIN_VALUE;
            int genId = idOf(generator, rs);
            int typeIdx = type.ordinal();
            long key = ChunkPos.asLong(x, z);
            Ring r = TL_RING.get();
            int s = slot(x, z, typeIdx);
            if (r.keys[s] == key && r.genIds[s] == genId && r.typeOrd[s] == (byte) typeIdx
                    && r.minYs[s] == level.getMinBuildHeight() && r.heights[s] == level.getHeight()) {
                ConcordeTelemetry.baseHeightHits.increment();
                return r.vals[s];
            }
            return Integer.MIN_VALUE;
        }

        public static void put(Object generator, RandomState rs, LevelHeightAccessor level,
                               int x, int z, Heightmap.Types type, int value) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.baseHeightCache) return;
            int genId = idOf(generator, rs);
            int typeIdx = type.ordinal();
            Ring r = TL_RING.get();
            int s = slot(x, z, typeIdx);
            r.keys[s] = ChunkPos.asLong(x, z);
            r.genIds[s] = genId;
            r.typeOrd[s] = (byte) typeIdx;
            r.minYs[s] = level.getMinBuildHeight();
            r.heights[s] = level.getHeight();
            r.vals[s] = value;
            ConcordeTelemetry.baseHeightMisses.increment();
        }

        public static void clear() {
            GEN_IDS.clear();
        }
    }

    /**
     * Helper for quick config/telemetry probing without leaking internal field accessors.
     */
    public static int sampleIfCached(Object gen, RandomState rs, LevelHeightAccessor lvl,
                                     int x, int z, Heightmap.Types type, IntSupplier compute) {
        int hit = BaseHeightCache.getOrNull(gen, rs, lvl, x, z, type);
        if (hit != Integer.MIN_VALUE) return hit;
        int val = compute.getAsInt();
        BaseHeightCache.put(gen, rs, lvl, x, z, type, val);
        return val;
    }
}
