package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.ImprovedNoiseAccess;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Holder;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.Mth;
import net.minecraft.util.ToFloatFunction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-JVM Density Graph, ASM Hidden-Class Compiler, FastNoiseSampler (int[512] ImprovedNoise),
 * Sound Interval Upper-Bound & BaseHeight Engine (Concorde v8.0 Phase B3).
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

    public interface CompiledDfHandle {
        DensityFunction[] concorde$deps();
        DensityFunction concorde$withDeps(DensityFunction[] deps);
    }

    private static final AtomicInteger NEXT_GEN_ID = new AtomicInteger(1);
    private static volatile int LAST_PURE_COUNT = 0;
    private static volatile int LAST_DEDUPED_COUNT = 0;
    private static volatile int LAST_COMPILED_COUNT = 0;
    private static volatile String LAST_FAST_NOISE = "0/0";
    private static volatile String LAST_FINAL_CLS = "none";
    private static volatile String LAST_INTV_FAIL = "none";
    private static volatile boolean WARNED_COMPILE = false;

    private static final int MAX_DAG_DEPTH = 256;
    private static final double PRELIM_THRESHOLD = 25.0 / 64.0;
    private static final double[] UNKNOWN_INTERVAL = new double[]{Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
    private static final double[] ZERO_INTERVAL = new double[]{0.0, 0.0};

    public static int nextGenId() { return NEXT_GEN_ID.getAndIncrement(); }
    public static int lastPureCount() { return LAST_PURE_COUNT; }
    public static int lastDedupedCount() { return LAST_DEDUPED_COUNT; }
    public static int lastCompiledCount() { return LAST_COMPILED_COUNT; }
    public static String lastFastNoise() { return LAST_FAST_NOISE; }
    public static String lastFinalCls() { return LAST_FINAL_CLS; }
    public static String lastIntvFail() { return LAST_INTV_FAIL; }

    /* =========================================================================
     * 1. FAST NOISE SAMPLER (Bit-exact IEEE-754 NormalNoise + int[512] ImprovedNoise!)
     * ========================================================================= */
    private static final class FastImprovedNoise {
        private static final Field F_P = FoliosChunkConcorde1.findField(ImprovedNoise.class, "p");
        private static final Field F_XO = FoliosChunkConcorde1.findField(ImprovedNoise.class, "xo");
        private static final Field F_YO = FoliosChunkConcorde1.findField(ImprovedNoise.class, "yo");
        private static final Field F_ZO = FoliosChunkConcorde1.findField(ImprovedNoise.class, "zo");

        private final int[] p512;
        private final double xo, yo, zo;
        private final ImprovedNoiseAccess fallback;

        private FastImprovedNoise(int[] p512, double xo, double yo, double zo, ImprovedNoiseAccess fallback) {
            this.p512 = p512;
            this.xo = xo;
            this.yo = yo;
            this.zo = zo;
            this.fallback = fallback;
        }

        static FastImprovedNoise of(ImprovedNoise oct) {
            ImprovedNoiseAccess acc = ((Object) oct instanceof ImprovedNoiseAccess a) ? a : null;
            if (oct.getClass() != ImprovedNoise.class || F_P == null || F_XO == null || F_YO == null || F_ZO == null) {
                return acc != null ? new FastImprovedNoise(null, 0.0, 0.0, 0.0, acc) : null;
            }
            try {
                byte[] raw = (byte[]) F_P.get(oct);
                if (raw == null || raw.length != 256) {
                    return acc != null ? new FastImprovedNoise(null, 0.0, 0.0, 0.0, acc) : null;
                }
                int[] p512 = new int[512];
                for (int i = 0; i < 256; i++) {
                    int v = raw[i] & 255;
                    p512[i] = v;
                    p512[i + 256] = v;
                }
                return new FastImprovedNoise(p512, F_XO.getDouble(oct), F_YO.getDouble(oct), F_ZO.getDouble(oct), null);
            } catch (Throwable ignored) {
                return acc != null ? new FastImprovedNoise(null, 0.0, 0.0, 0.0, acc) : null;
            }
        }

        private static double gradDot(int hash, double x, double y, double z) {
            return switch (hash & 15) {
                case 0 -> x + y;
                case 1 -> -x + y;
                case 2 -> x - y;
                case 3 -> -x - y;
                case 4 -> x + z;
                case 5 -> -x + z;
                case 6 -> x - z;
                case 7 -> -x - z;
                case 8 -> y + z;
                case 9 -> -y + z;
                case 10 -> y - z;
                case 11 -> -y - z;
                case 12 -> x + y;
                case 13 -> -y + z;
                case 14 -> -x + y;
                default -> -y - z;
            };
        }

        private static double smoothstep(double t) {
            return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
        }

        double noise(double x, double y, double z) {
            if (fallback != null) {
                return fallback.concorde$noise(x, y, z, 0.0, 0.0);
            }
            double d0 = x + xo;
            double d1 = y + yo;
            double d2 = z + zo;
            int ix = Mth.floor(d0);
            int iy = Mth.floor(d1);
            int iz = Mth.floor(d2);
            double fx = d0 - (double) ix;
            double fy = d1 - (double) iy;
            double fz = d2 - (double) iz;

            int[] p = p512;
            int xi = ix & 255;
            int yi = iy & 255;
            int zi = iz & 255;
            int i = p[xi];
            int j = p[xi + 1];
            int k = p[i + yi];
            int l = p[i + yi + 1];
            int i1 = p[j + yi];
            int j1 = p[j + yi + 1];

            double d000 = gradDot(p[k + zi], fx, fy, fz);
            double d100 = gradDot(p[i1 + zi], fx - 1.0, fy, fz);
            double d010 = gradDot(p[l + zi], fx, fy - 1.0, fz);
            double d110 = gradDot(p[j1 + zi], fx - 1.0, fy - 1.0, fz);
            double d001 = gradDot(p[k + zi + 1], fx, fy, fz - 1.0);
            double d101 = gradDot(p[i1 + zi + 1], fx - 1.0, fy, fz - 1.0);
            double d011 = gradDot(p[l + zi + 1], fx, fy - 1.0, fz - 1.0);
            double d111 = gradDot(p[j1 + zi + 1], fx - 1.0, fy - 1.0, fz - 1.0);

            double sx = smoothstep(fx);
            double sy = smoothstep(fy);
            double sz = smoothstep(fz);
            return Mth.lerp3(sx, sy, sz, d000, d100, d010, d110, d001, d101, d011, d111);
        }
    }

    public static final class FastNoiseSampler {
        private static final double INPUT_FACTOR = 1.0181268882175227D;
        private static final Field F_NN_FIRST = FoliosChunkConcorde1.findField(NormalNoise.class, "first");
        private static final Field F_NN_SECOND = FoliosChunkConcorde1.findField(NormalNoise.class, "second");
        private static final Field F_NN_FACTOR = FoliosChunkConcorde1.findField(NormalNoise.class, "valueFactor");
        private static final Field F_PN_LEVELS = FoliosChunkConcorde1.findField(PerlinNoise.class, "noiseLevels");
        private static final Field F_PN_AMPS = FoliosChunkConcorde1.findField(PerlinNoise.class, "amplitudes");
        private static final Field F_PN_INFAC = FoliosChunkConcorde1.findField(PerlinNoise.class, "lowestFreqInputFactor");
        private static final Field F_PN_VALFAC = FoliosChunkConcorde1.findField(PerlinNoise.class, "lowestFreqValueFactor");

        private final NormalNoise fallback;
        private final double nnFactor;
        private final FastImprovedNoise[] oct1;
        private final double[] inFac1;
        private final double[] w1;
        private final FastImprovedNoise[] oct2;
        private final double[] inFac2;
        private final double[] w2;

        private FastNoiseSampler(NormalNoise fallback, double nnFactor,
                                 FastImprovedNoise[] oct1, double[] inFac1, double[] w1,
                                 FastImprovedNoise[] oct2, double[] inFac2, double[] w2) {
            this.fallback = fallback;
            this.nnFactor = nnFactor;
            this.oct1 = oct1;
            this.inFac1 = inFac1;
            this.w1 = w1;
            this.oct2 = oct2;
            this.inFac2 = inFac2;
            this.w2 = w2;
        }

        boolean isUnrolled() { return fallback == null; }

        private record PerlinFlat(FastImprovedNoise[] octs, double[] inFacs, double[] weights) { }

        private static PerlinFlat flattenPerlin(PerlinNoise pn) throws Throwable {
            if (pn == null || F_PN_LEVELS == null || F_PN_AMPS == null || F_PN_INFAC == null || F_PN_VALFAC == null) {
                return null;
            }
            ImprovedNoise[] levels = (ImprovedNoise[]) F_PN_LEVELS.get(pn);
            DoubleList amps = (DoubleList) F_PN_AMPS.get(pn);
            double d1 = F_PN_INFAC.getDouble(pn);
            double d2 = F_PN_VALFAC.getDouble(pn);
            if (levels == null || amps == null) return null;

            List<FastImprovedNoise> octList = new ArrayList<>(levels.length);
            List<Double> inList = new ArrayList<>(levels.length);
            List<Double> wList = new ArrayList<>(levels.length);
            for (int i = 0; i < levels.length; i++) {
                ImprovedNoise oct = levels[i];
                if (oct != null) {
                    FastImprovedNoise fn = FastImprovedNoise.of(oct);
                    if (fn == null) return null;
                    octList.add(fn);
                    inList.add(d1);
                    wList.add(amps.getDouble(i) * d2);
                }
                d1 *= 2.0;
                d2 /= 2.0;
            }
            double[] inf = new double[inList.size()];
            double[] ws = new double[wList.size()];
            for (int i = 0; i < inf.length; i++) {
                inf[i] = inList.get(i);
                ws[i] = wList.get(i);
            }
            return new PerlinFlat(octList.toArray(new FastImprovedNoise[0]), inf, ws);
        }

        public static FastNoiseSampler of(NormalNoise nn) {
            if (nn == null) return null;
            try {
                if (nn.getClass() != NormalNoise.class || F_NN_FIRST == null || F_NN_SECOND == null || F_NN_FACTOR == null) {
                    return new FastNoiseSampler(nn, 1.0, null, null, null, null, null, null);
                }
                PerlinNoise p1 = (PerlinNoise) F_NN_FIRST.get(nn);
                PerlinNoise p2 = (PerlinNoise) F_NN_SECOND.get(nn);
                double fac = F_NN_FACTOR.getDouble(nn);
                PerlinFlat f1 = flattenPerlin(p1);
                PerlinFlat f2 = flattenPerlin(p2);
                if (f1 == null || f2 == null) {
                    return new FastNoiseSampler(nn, 1.0, null, null, null, null, null, null);
                }
                return new FastNoiseSampler(null, fac, f1.octs, f1.inFacs, f1.weights, f2.octs, f2.inFacs, f2.weights);
            } catch (Throwable ignored) {
                return new FastNoiseSampler(nn, 1.0, null, null, null, null, null, null);
            }
        }

        private static double wrapFast(double v) {
            if (v > -1.6777215E7 && v < 1.6777215E7) return v;
            return v - (double) Mth.lfloor(v / 3.3554432E7 + 0.5) * 3.3554432E7;
        }

        public double sample(double x, double y, double z) {
            if (fallback != null) {
                return fallback.getValue(x, y, z);
            }
            double s1 = 0.0;
            for (int i = 0; i < oct1.length; i++) {
                double f = inFac1[i];
                s1 += w1[i] * oct1[i].noise(wrapFast(x * f), wrapFast(y * f), wrapFast(z * f));
            }
            double sx = x * INPUT_FACTOR;
            double sy = y * INPUT_FACTOR;
            double sz = z * INPUT_FACTOR;
            double s2 = 0.0;
            for (int i = 0; i < oct2.length; i++) {
                double f = inFac2[i];
                s2 += w2[i] * oct2[i].noise(wrapFast(sx * f), wrapFast(sy * f), wrapFast(sz * f));
            }
            return (s1 + s2) * nnFactor;
        }
    }

    /* =========================================================================
     * 2. PURITY, RECORD INFO & STRUCTURAL KEYS
     * ========================================================================= */
    private static final int FLAG_PURE        = 1;
    private static final int FLAG_CHUNK_BOUND = 1 << 1;
    private static final int FLAG_OPAQUE      = 1 << 2;

    private static final Set<String> PURE_VANILLA_CLASSES = Set.of(
            "Constant", "Ap2", "Mapped", "Clamp", "RangeChoice", "Spline",
            "YClampedGradient", "ShiftA", "ShiftB", "Shift",
            "Noise", "ShiftedNoise", "WeirdScaledSampler", "MulOrAdd", "EndIslandDensityFunction"
    );

    private static final Set<String> TRUE_LEAF_CLASSES = Set.of(
            "Constant", "YClampedGradient", "ShiftA", "ShiftB", "Shift", "Noise"
    );

    private static final Set<String> CHUNK_BOUND_CLASSES = Set.of(
            "Marker", "BlendAlpha", "BlendOffset", "BlendDensity",
            "BeardifierMarker", "Beardifier", "HolderHolder"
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
                try { acc.setAccessible(true); } catch (Throwable ignored) { }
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
        @Override protected RecordInfo computeValue(Class<?> type) {
            return type.isRecord() ? new RecordInfo(type) : null;
        }
    };

    private static final ClassValue<Field[]> DF_FIELDS = new ClassValue<>() {
        @Override protected Field[] computeValue(Class<?> type) {
            List<Field> list = new ArrayList<>(4);
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    Class<?> ft = f.getType();
                    if (DensityFunction.class.isAssignableFrom(ft)
                            || ft == Object.class
                            || Holder.class.isAssignableFrom(ft)) {
                        try { f.setAccessible(true); list.add(f); } catch (Throwable ignored) { }
                    }
                }
            }
            return list.toArray(new Field[0]);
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
            for (Object p : parts) h = 31 * h + partHash(p);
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
     * 3. ROUTER PROFILE, O(V+E) MAPDAG & SPLINE REBUILD
     * ========================================================================= */
    private record UpperAirKey(int worldMaxY, int cellH, boolean noStructures, int provedY) { }

    public static final class RouterProfile {
        public final NoiseRouter rawRouter;
        public final NoiseRouter optimizedRouter;
        public final DensityFunction astFinalDensity;
        public final Set<DensityFunction> pureNodes;
        public final boolean hasAggressiveJaggedness;
        public final boolean initialDensityConstantOrLow;
        public final boolean hasOpaqueFinalDensity;
        public final boolean hasBeardifier;
        public final int dedupedCount;
        public final int pureCount;
        public final int compiledCount;
        public final int configVersion;

        volatile UpperAirKey cachedUpperNoStruct;
        volatile UpperAirKey cachedUpperWithStruct;

        RouterProfile(NoiseRouter rawRouter, NoiseRouter optimizedRouter, DensityFunction astFinalDensity,
                      Set<DensityFunction> pureNodes, boolean hasAggressiveJaggedness,
                      boolean initialDensityConstantOrLow, boolean hasOpaqueFinalDensity,
                      boolean hasBeardifier, int dedupedCount, int pureCount, int compiledCount, int configVersion) {
            this.rawRouter = rawRouter;
            this.optimizedRouter = optimizedRouter;
            this.astFinalDensity = astFinalDensity;
            this.pureNodes = pureNodes;
            this.hasAggressiveJaggedness = hasAggressiveJaggedness;
            this.initialDensityConstantOrLow = initialDensityConstantOrLow;
            this.hasOpaqueFinalDensity = hasOpaqueFinalDensity;
            this.hasBeardifier = hasBeardifier;
            this.dedupedCount = dedupedCount;
            this.pureCount = pureCount;
            this.compiledCount = compiledCount;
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
                if (compiled.dedupedCount > LAST_DEDUPED_COUNT) LAST_DEDUPED_COUNT = compiled.dedupedCount;
                if (compiled.compiledCount > LAST_COMPILED_COUNT) LAST_COMPILED_COUNT = compiled.compiledCount;
                return compiled;
            } finally {
                TL_COMPILING.set(Boolean.FALSE);
            }
        }
    }

    public static RouterProfile getProfileSnapshot(RandomState rs) {
        return rs == null ? null : getOrCompile(rs);
    }

    public static void clearCaches() {
        LAST_PURE_COUNT = 0;
        LAST_DEDUPED_COUNT = 0;
        LAST_COMPILED_COUNT = 0;
        LAST_FAST_NOISE = "0/0";
        LAST_FINAL_CLS = "none";
        LAST_INTV_FAIL = "none";
    }

    private static RouterProfile compileRouter(NoiseRouter raw, ConfigSnapshot cfg) {
        IdentityHashMap<DensityFunction, Integer> flagsMap = new IdentityHashMap<>(512);
        IdentityHashMap<DensityFunction, DensityFunction> visitMemo = new IdentityHashMap<>(512);
        IdentityHashMap<Object, Integer> splineMemo = new IdentityHashMap<>(128);
        Map<StructuralKey, DensityFunction> cseTable = cfg.dfCse ? new HashMap<>(512) : null;
        int[] deduped = new int[1];

        DensityFunction rBarrier, rFlood, rSpread, rLava, rTemp, rVeg, rCont, rEros, rDepth, rRidges;
        DensityFunction rInit, rFinal, rVeinT, rVeinR, rVeinG;
        boolean[] finalBeard = new boolean[1];

        try {
            boolean cse = cfg.dfCse;
            boolean[] bSink = new boolean[1];
            rBarrier = mapDag(raw.barrierNoise(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rFlood = mapDag(raw.fluidLevelFloodednessNoise(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rSpread = mapDag(raw.fluidLevelSpreadNoise(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rLava = mapDag(raw.lavaNoise(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rTemp = mapDag(raw.temperature(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rVeg = mapDag(raw.vegetation(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rCont = mapDag(raw.continents(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rEros = mapDag(raw.erosion(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rDepth = mapDag(raw.depth(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rRidges = mapDag(raw.ridges(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rInit = mapDag(raw.initialDensityWithoutJaggedness(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rFinal = mapDag(raw.finalDensity(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, finalBeard, 0);
            rVeinT = mapDag(raw.veinToggle(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rVeinR = mapDag(raw.veinRidged(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
            rVeinG = mapDag(raw.veinGap(), cse, flagsMap, visitMemo, splineMemo, cseTable, deduped, bSink, 0);
        } catch (Throwable t) {
            ConcordeTelemetry.fallbackErrors.increment();
            FoliosChunkConcorde1.LOG.warn("[Concorde v8] DensityGraph compile fallback: {}", t.toString());
            return new RouterProfile(raw, raw, raw.finalDensity(), null, true, true, true, true, 0, 0, 0, cfg.version);
        }

        double finalMax = safeMax(rFinal);
        double initMax = safeMax(rInit);
        boolean jagged = (finalMax - initMax > 0.25) || finalMax > 2.5;
        boolean initConstOrLow = !Double.isFinite(initMax) || initMax <= PRELIM_THRESHOLD;
        int finalFlags = flagsMap.getOrDefault(rFinal, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        boolean opaqueFinal = (finalFlags & FLAG_OPAQUE) != 0;
        boolean finalHasBeardifier = finalBeard[0] || opaqueFinal;

        Set<DensityFunction> pureSet = Collections.newSetFromMap(new IdentityHashMap<>(flagsMap.size()));
        for (Map.Entry<DensityFunction, Integer> e : flagsMap.entrySet()) {
            int f = e.getValue();
            if ((f & FLAG_PURE) != 0 && (f & (FLAG_CHUNK_BOUND | FLAG_OPAQUE)) == 0) {
                pureSet.add(e.getKey());
            }
        }

        NoiseRouter optimized = raw;
        int compiledTotal = 0;
        int noiseTotal = 0, noiseUnrolled = 0;
        if (cfg.dfCse) {
            try {
                IdentityHashMap<DensityFunction, DensityFunction> compMemo = new IdentityHashMap<>(512);
                IdentityHashMap<NormalNoise, FastNoiseSampler> noiseCache = new IdentityHashMap<>(64);
                int[] compCount = new int[1];
                optimized = new NoiseRouter(
                        DfCompiler.compileRoot(rBarrier, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rFlood, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rSpread, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rLava, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rTemp, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rVeg, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rCont, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rEros, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rDepth, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rRidges, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rInit, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rFinal, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rVeinT, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rVeinR, pureSet, compMemo, noiseCache, compCount, 0),
                        DfCompiler.compileRoot(rVeinG, pureSet, compMemo, noiseCache, compCount, 0)
                );
                compiledTotal = compCount[0];
                noiseTotal = noiseCache.size();
                for (FastNoiseSampler fns : noiseCache.values()) {
                    if (fns != null && fns.isUnrolled()) noiseUnrolled++;
                }
            } catch (Throwable t) {
                if (!WARNED_COMPILE) {
                    WARNED_COMPILE = true;
                    FoliosChunkConcorde1.LOG.warn("[Concorde v8] ASM DF compiler fallback to AST CSE: {}", t.toString());
                }
                optimized = new NoiseRouter(rBarrier, rFlood, rSpread, rLava, rTemp, rVeg,
                        rCont, rEros, rDepth, rRidges, rInit, rFinal, rVeinT, rVeinR, rVeinG);
            }
        }

        String fnInfo = noiseUnrolled + "/" + noiseTotal;
        String fc = rFinal != null ? rFinal.getClass().getSimpleName() : "null";
        if (compiledTotal > 0 || LAST_FAST_NOISE.equals("0/0")) {
            LAST_FAST_NOISE = fnInfo;
            LAST_FINAL_CLS = fc;
        }
        FoliosChunkConcorde1.LOG.info(
                "[Concorde v{}] DF compile: pure={}, deduped={}, compiled={}, fastNoise={}, finalCls={}, hasBeard={}",
                FoliosChunkConcorde1.MOD_VERSION, pureSet.size(), deduped[0], compiledTotal,
                fnInfo, fc, finalHasBeardifier);

        return new RouterProfile(raw, optimized, rFinal, pureSet.isEmpty() ? null : pureSet,
                jagged, initConstOrLow, opaqueFinal, finalHasBeardifier,
                deduped[0], pureSet.size(), compiledTotal, cfg.version);
    }

    private static DensityFunction mapDag(DensityFunction node, boolean doCse,
                                          IdentityHashMap<DensityFunction, Integer> flagsMap,
                                          IdentityHashMap<DensityFunction, DensityFunction> visitMemo,
                                          IdentityHashMap<Object, Integer> splineMemo,
                                          Map<StructuralKey, DensityFunction> cseTable,
                                          int[] deduped, boolean[] hasBeard, int depth) {
        if (node == null) return null;
        DensityFunction memo = visitMemo.get(node);
        if (memo != null) {
            int f = flagsMap.getOrDefault(memo, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            String snMemo = memo.getClass().getSimpleName();
            if ((f & FLAG_OPAQUE) != 0 || snMemo.equals("BeardifierMarker") || snMemo.equals("Beardifier")) {
                hasBeard[0] = true;
            }
            return memo;
        }
        if (depth > MAX_DAG_DEPTH) {
            hasBeard[0] = true;
            flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, node);
            return node;
        }

        Class<?> cls = node.getClass();
        String fqn = cls.getName();
        if (!fqn.startsWith("net.minecraft.")) {
            hasBeard[0] = true;
            visitMemo.put(node, node);
            RecordInfo modRec = RECORD_INFO.get(cls);
            DensityFunction outNode = node;
            if (modRec != null) {
                Object[] args = new Object[modRec.accessors.length];
                boolean chg = false, failed = false;
                for (int i = 0; i < modRec.accessors.length; i++) {
                    try {
                        Object v = modRec.accessors[i].invoke(node);
                        if (v instanceof DensityFunction child) {
                            DensityFunction m = mapDag(child, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                            if (m != child) chg = true;
                            args[i] = m;
                        } else if (v instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction child) {
                            DensityFunction m = mapDag(child, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                            if (m != child && h.kind() == Holder.Kind.DIRECT) {
                                chg = true;
                                args[i] = Holder.direct(m);
                            } else {
                                args[i] = v;
                            }
                        } else {
                            args[i] = v;
                        }
                    } catch (Throwable ignored) { failed = true; break; }
                }
                if (doCse && chg && !failed && modRec.ctor != null) {
                    try { outNode = (DensityFunction) modRec.ctor.newInstance(args); }
                    catch (Throwable ignored) { outNode = node; }
                }
            } else {
                Field[] dfs = DF_FIELDS.get(cls);
                for (Field f : dfs) {
                    try {
                        Object v = f.get(node);
                        if (v instanceof DensityFunction child) {
                            mapDag(child, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                        } else if (v instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction child) {
                            mapDag(child, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                        }
                    } catch (Throwable ignored) { }
                }
            }
            flagsMap.put(outNode, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, outNode);
            if (outNode != node) visitMemo.put(outNode, outNode);
            return outNode;
        }

        String sn = cls.getSimpleName();
        if (sn.equals("BeardifierMarker") || sn.equals("Beardifier")) {
            hasBeard[0] = true;
            flagsMap.put(node, FLAG_PURE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, node);
            return node;
        }

        boolean isChunkBound = CHUNK_BOUND_CLASSES.contains(sn);
        boolean isPureClass = PURE_VANILLA_CLASSES.contains(sn);
        if (!isChunkBound && !isPureClass) {
            hasBeard[0] = true;
            flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
            visitMemo.put(node, node);
            return node;
        }

        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) {
            int f = isChunkBound ? (FLAG_PURE | FLAG_CHUNK_BOUND)
                    : (sn.equals("EndIslandDensityFunction") ? FLAG_PURE : (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
            if ((f & FLAG_OPAQUE) != 0) hasBeard[0] = true;
            flagsMap.put(node, f);
            visitMemo.put(node, node);
            return node;
        }

        if (TRUE_LEAF_CLASSES.contains(sn)) {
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
                hasBeard[0] = true;
                flagsMap.put(node, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                visitMemo.put(node, node);
                return node;
            }
            if (v instanceof DensityFunction child) {
                DensityFunction mapped = mapDag(child, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                if (mapped != child) childChanged = true;
                args[i] = mapped;
                int cf = flagsMap.getOrDefault(mapped, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                combined |= (cf & (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
            } else if (v instanceof Holder<?> h && sn.equals("HolderHolder")) {
                if (!h.isBound()) {
                    args[i] = v;
                    hasBeard[0] = true;
                    combined |= FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                } else if (h.value() instanceof DensityFunction wrapped) {
                    DensityFunction mapped = mapDag(wrapped, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                    if (mapped != wrapped && h.kind() == Holder.Kind.DIRECT) {
                        childChanged = true;
                        args[i] = Holder.direct(mapped);
                    } else {
                        args[i] = v;
                    }
                    int cf = flagsMap.getOrDefault(mapped, FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                    combined |= (cf & (FLAG_OPAQUE | FLAG_CHUNK_BOUND));
                } else {
                    args[i] = v;
                }
            } else if (v instanceof DensityFunction.NoiseHolder nh) {
                args[i] = v;
                if (nh.noise() == null) combined |= FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else if (v != null && sn.equals("Spline")) {
                args[i] = v;
                combined |= inspectSplineObject(v, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
            } else {
                args[i] = v;
            }
        }

        DensityFunction rebuilt = node;
        if (doCse && sn.equals("Spline") && info.ctor != null && args[0] instanceof CubicSpline<?, ?> cs) {
            CubicSpline<?, ?> mappedSpline = rebuildCubicSpline(cs, visitMemo);
            if (mappedSpline != cs) {
                try { rebuilt = (DensityFunction) info.ctor.newInstance(mappedSpline); }
                catch (Throwable ignored) { rebuilt = node; }
            }
        } else if (doCse && childChanged && info.ctor != null && !sn.equals("Spline")) {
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

        if ((combined & FLAG_OPAQUE) != 0) hasBeard[0] = true;
        flagsMap.put(result, combined);
        visitMemo.put(node, result);
        if (rebuilt != node) visitMemo.put(rebuilt, result);
        if (result != node) visitMemo.put(result, result);
        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CubicSpline<?, ?> rebuildCubicSpline(
            CubicSpline<?, ?> cs, Map<DensityFunction, DensityFunction> replMap) {
        return rebuildCubicSplineTyped((CubicSpline) cs, replMap);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <C, I extends ToFloatFunction<C>> CubicSpline<C, I> rebuildCubicSplineTyped(
            CubicSpline<C, I> cs, Map<DensityFunction, DensityFunction> replMap) {
        try {
            return cs.mapAll((CubicSpline.CoordinateVisitor<I>) coord -> {
                RecordInfo cInfo = RECORD_INFO.get(coord.getClass());
                if (cInfo == null || cInfo.ctor == null || cInfo.accessors.length != 1) return coord;
                try {
                    Object rawH = cInfo.accessors[0].invoke(coord);
                    if (rawH instanceof Holder<?> h && h.kind() == Holder.Kind.DIRECT && h.isBound()
                            && h.value() instanceof DensityFunction df) {
                        DensityFunction mapped = replMap.get(df);
                        if (mapped != null && mapped != df) {
                            return (I) cInfo.ctor.newInstance(Holder.direct(mapped));
                        }
                    }
                } catch (Throwable ignored) { }
                return coord;
            });
        } catch (Throwable ignored) {
            return cs;
        }
    }

    private static int inspectSplineObject(Object obj, boolean doCse,
                                           IdentityHashMap<DensityFunction, Integer> flagsMap,
                                           IdentityHashMap<DensityFunction, DensityFunction> visitMemo,
                                           IdentityHashMap<Object, Integer> splineMemo,
                                           Map<StructuralKey, DensityFunction> cseTable,
                                           int[] deduped, boolean[] hasBeard, int depth) {
        if (obj == null || depth > 48) {
            hasBeard[0] = true;
            return FLAG_OPAQUE | FLAG_CHUNK_BOUND;
        }
        Integer cached = splineMemo.get(obj);
        if (cached != null) return cached;

        int res;
        if (obj instanceof DensityFunction df) {
            DensityFunction mapped = mapDag(df, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
            res = flagsMap.getOrDefault(mapped, FLAG_OPAQUE | FLAG_CHUNK_BOUND) & (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
        } else if (obj instanceof Holder<?> holder) {
            if (!holder.isBound()) {
                hasBeard[0] = true;
                res = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else {
                Object val = holder.value();
                res = val instanceof DensityFunction df
                        ? inspectSplineObject(df, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1)
                        : (FLAG_OPAQUE | FLAG_CHUNK_BOUND);
                if ((res & FLAG_OPAQUE) != 0) hasBeard[0] = true;
            }
        } else {
            Class<?> cls = obj.getClass();
            if (!cls.getName().startsWith("net.minecraft.")) {
                hasBeard[0] = true;
                res = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
            } else if (cls.getSimpleName().equals("Constant")) {
                res = 0;
            } else {
                RecordInfo info = RECORD_INFO.get(cls);
                if (info == null) {
                    hasBeard[0] = true;
                    res = FLAG_OPAQUE | FLAG_CHUNK_BOUND;
                } else {
                    int flags = 0;
                    for (int i = 0; i < info.accessors.length; i++) {
                        try {
                            Object v = info.accessors[i].invoke(obj);
                            if (v instanceof List<?> list) {
                                for (int j = 0; j < list.size(); j++) {
                                    flags |= inspectSplineObject(list.get(j), doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                                }
                            } else if (v != null && (v instanceof DensityFunction
                                    || v instanceof Holder<?>
                                    || v.getClass().getName().contains("CubicSpline")
                                    || v.getClass().getSimpleName().equals("Coordinate"))) {
                                flags |= inspectSplineObject(v, doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                            } else if (v != null && v.getClass().isArray() && !v.getClass().getComponentType().isPrimitive()) {
                                int arrLen = Array.getLength(v);
                                for (int j = 0; j < arrLen; j++) {
                                    flags |= inspectSplineObject(Array.get(v, j), doCse, flagsMap, visitMemo, splineMemo, cseTable, deduped, hasBeard, depth + 1);
                                }
                            }
                        } catch (Throwable ignored) {
                            hasBeard[0] = true;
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

    /* =========================================================================
     * 4. PURE-JVM ASM HIDDEN-CLASS DENSITYFUNCTION COMPILER
     * ========================================================================= */
    public static DensityFunction compiledMapAll(CompiledDfHandle self, DensityFunction.Visitor visitor) {
        DensityFunction[] oldDeps = self.concorde$deps();
        if (oldDeps == null || oldDeps.length == 0) {
            return visitor.apply((DensityFunction) self);
        }
        boolean changed = false;
        DensityFunction[] nextDeps = new DensityFunction[oldDeps.length];
        for (int i = 0; i < oldDeps.length; i++) {
            DensityFunction m = oldDeps[i].mapAll(visitor);
            nextDeps[i] = m;
            if (m != oldDeps[i]) changed = true;
        }
        DensityFunction out = changed ? self.concorde$withDeps(nextDeps) : (DensityFunction) self;
        return visitor.apply(out);
    }

    private static final class DfCompiler implements Opcodes {
        private static final int MAX_ISLAND_NODES = 120;
        private static final String PKG_INTERNAL = "com/folios/folioschunkconcorde";
        private static final String DF_INTERNAL = "net/minecraft/world/level/levelgen/DensityFunction";
        private static final String DF_DESC = "L" + DF_INTERNAL + ";";
        private static final String CTX_INTERNAL = DF_INTERNAL + "$FunctionContext";
        private static final String CTX_DESC = "L" + CTX_INTERNAL + ";";
        private static final String CP_INTERNAL = DF_INTERNAL + "$ContextProvider";
        private static final String CP_DESC = "L" + CP_INTERNAL + ";";
        private static final String VIS_INTERNAL = DF_INTERNAL + "$Visitor";
        private static final String VIS_DESC = "L" + VIS_INTERNAL + ";";
        private static final String HANDLE_INTERNAL = PKG_INTERNAL + "/FoliosChunkConcorde4$CompiledDfHandle";
        private static final String SAMPLER_INTERNAL = PKG_INTERNAL + "/FoliosChunkConcorde4$FastNoiseSampler";
        private static final String SAMPLER_DESC = "L" + SAMPLER_INTERNAL + ";";
        private static final String CONC4_INTERNAL = PKG_INTERNAL + "/FoliosChunkConcorde4";

        private static final AtomicInteger CLASS_SEQ = new AtomicInteger(1);

        private static boolean isCompilableOp(DensityFunction n) {
            if (n == null) return false;
            Class<?> cls = n.getClass();
            if (!cls.getName().startsWith("net.minecraft.")) return false;
            String sn = cls.getSimpleName();
            if (!sn.equals("Constant") && !sn.equals("YClampedGradient") && !sn.equals("Clamp")
                    && !sn.equals("Mapped") && !sn.equals("Ap2") && !sn.equals("MulOrAdd")
                    && !sn.equals("RangeChoice") && !sn.equals("Noise") && !sn.equals("ShiftedNoise")) {
                return false;
            }
            return RECORD_INFO.get(cls) != null;
        }

        private static boolean isSimpleConst(DensityFunction n) {
            String sn = n.getClass().getSimpleName();
            return sn.equals("Constant") || sn.equals("YClampedGradient");
        }

        static DensityFunction compileRoot(DensityFunction node,
                                           Set<DensityFunction> pureSet,
                                           IdentityHashMap<DensityFunction, DensityFunction> memo,
                                           IdentityHashMap<NormalNoise, FastNoiseSampler> noiseCache,
                                           int[] compCount, int depth) {
            if (node == null || depth > MAX_DAG_DEPTH) return node;
            DensityFunction cached = memo.get(node);
            if (cached != null) return cached;

            if (!isCompilableOp(node)) {
                DensityFunction out = compileNonIslandChildren(node, pureSet, memo, noiseCache, compCount, depth);
                memo.put(node, out);
                if (out != node) memo.put(out, out);
                return out;
            }

            IdentityHashMap<DensityFunction, Integer> refCounts = new IdentityHashMap<>(32);
            IdentityHashMap<DensityFunction, Integer> uncondCounts = new IdentityHashMap<>(32);
            List<DensityFunction> depsList = new ArrayList<>(8);
            IdentityHashMap<DensityFunction, Integer> depIdx = new IdentityHashMap<>(8);
            List<FastNoiseSampler> noiseList = new ArrayList<>(8);
            IdentityHashMap<NormalNoise, Integer> noiseIdx = new IdentityHashMap<>(8);
            boolean[] usesCoords = new boolean[1];
            int[] nodeCounter = new int[1];

            scanIsland(node, true, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                    usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);

            if (nodeCounter[0] < 3) {
                DensityFunction out = compileNonIslandChildren(node, pureSet, memo, noiseCache, compCount, depth);
                memo.put(node, out);
                return out;
            }

            try {
                DensityFunction compiled = emitHiddenClass(
                        node, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx, usesCoords[0]);
                if (depsList.isEmpty()) {
                    pureSet.add(compiled);
                }
                compCount[0]++;
                memo.put(node, compiled);
                memo.put(compiled, compiled);
                return compiled;
            } catch (Throwable t) {
                if (!WARNED_COMPILE) {
                    WARNED_COMPILE = true;
                    FoliosChunkConcorde1.LOG.warn("[Concorde v8] Hidden-class emit fallback for {}: {}",
                            node.getClass().getSimpleName(), t.toString());
                }
                memo.put(node, node);
                return node;
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static <C, I extends ToFloatFunction<C>> CubicSpline<C, I> compileSplineTyped(
                CubicSpline<C, I> cs, Set<DensityFunction> pureSet,
                IdentityHashMap<DensityFunction, DensityFunction> memo,
                IdentityHashMap<NormalNoise, FastNoiseSampler> noiseCache,
                int[] compCount, int depth) {
            return cs.mapAll((CubicSpline.CoordinateVisitor<I>) coord -> {
                RecordInfo ci = RECORD_INFO.get(coord.getClass());
                if (ci != null && ci.ctor != null && ci.accessors.length == 1) {
                    try {
                        Object rawH = ci.accessors[0].invoke(coord);
                        if (rawH instanceof Holder<?> h && h.kind() == Holder.Kind.DIRECT && h.isBound()
                                && h.value() instanceof DensityFunction child) {
                            DensityFunction comp = compileRoot(child, pureSet, memo, noiseCache, compCount, depth + 1);
                            if (comp != child) {
                                return (I) ci.ctor.newInstance(Holder.direct(comp));
                            }
                        }
                    } catch (Throwable ignored) { }
                }
                return coord;
            });
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static DensityFunction compileNonIslandChildren(DensityFunction node,
                                                                Set<DensityFunction> pureSet,
                                                                IdentityHashMap<DensityFunction, DensityFunction> memo,
                                                                IdentityHashMap<NormalNoise, FastNoiseSampler> noiseCache,
                                                                int[] compCount, int depth) {
            Class<?> cls = node.getClass();
            String fqn = cls.getName();
            if (fqn.startsWith("net.minecraft.") && cls.getSimpleName().equals("Spline")) {
                RecordInfo info = RECORD_INFO.get(cls);
                if (info == null || info.ctor == null) return node;
                try {
                    CubicSpline<?, ?> cs = (CubicSpline<?, ?>) info.accessors[0].invoke(node);
                    CubicSpline<?, ?> rebuiltCs = compileSplineTyped((CubicSpline) cs, pureSet, memo, noiseCache, compCount, depth);
                    if (rebuiltCs != cs) return (DensityFunction) info.ctor.newInstance(rebuiltCs);
                } catch (Throwable ignored) { }
                return node;
            }

            RecordInfo rec = RECORD_INFO.get(cls);
            if (rec != null && rec.ctor != null) {
                Object[] args = new Object[rec.accessors.length];
                boolean chg = false;
                boolean isHolderHolder = fqn.startsWith("net.minecraft.") && cls.getSimpleName().equals("HolderHolder");
                for (int i = 0; i < rec.accessors.length; i++) {
                    try {
                        Object v = rec.accessors[i].invoke(node);
                        if (v instanceof DensityFunction child) {
                            DensityFunction c = compileRoot(child, pureSet, memo, noiseCache, compCount, depth + 1);
                            if (c != child) chg = true;
                            args[i] = c;
                        } else if (v instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction child) {
                            DensityFunction c = compileRoot(child, pureSet, memo, noiseCache, compCount, depth + 1);
                            if (c != child && h.kind() == Holder.Kind.DIRECT) {
                                chg = true;
                                args[i] = Holder.direct(c);
                            } else {
                                args[i] = v;
                            }
                        } else {
                            args[i] = v;
                        }
                    } catch (Throwable ignored) {
                        return node;
                    }
                }
                if (chg) {
                    try { return (DensityFunction) rec.ctor.newInstance(args); }
                    catch (Throwable ignored) { }
                }
            }
            return node;
        }

        private static void addDep(DensityFunction child, List<DensityFunction> depsList,
                                   IdentityHashMap<DensityFunction, Integer> depIdx,
                                   Set<DensityFunction> pureSet,
                                   IdentityHashMap<DensityFunction, DensityFunction> memo,
                                   IdentityHashMap<NormalNoise, FastNoiseSampler> noiseCache,
                                   int[] compCount, int depth) {
            if (!depIdx.containsKey(child)) {
                DensityFunction compiledChild = compileRoot(child, pureSet, memo, noiseCache, compCount, depth + 1);
                int idx = depsList.size();
                depsList.add(compiledChild);
                depIdx.put(child, idx);
            }
        }

        private static void scanIsland(DensityFunction n, boolean uncond,
                                       IdentityHashMap<DensityFunction, Integer> refCounts,
                                       IdentityHashMap<DensityFunction, Integer> uncondCounts,
                                       List<DensityFunction> depsList,
                                       IdentityHashMap<DensityFunction, Integer> depIdx,
                                       List<FastNoiseSampler> noiseList,
                                       IdentityHashMap<NormalNoise, Integer> noiseIdx,
                                       boolean[] usesCoords, int[] nodeCounter,
                                       Set<DensityFunction> pureSet,
                                       IdentityHashMap<DensityFunction, DensityFunction> memo,
                                       IdentityHashMap<NormalNoise, FastNoiseSampler> noiseCache,
                                       int[] compCount, int depth) {
            if (depIdx.containsKey(n)) return;
            int rc = refCounts.getOrDefault(n, 0);
            if (rc > 0) { refCounts.put(n, rc + 1); if (uncond) uncondCounts.put(n, uncondCounts.getOrDefault(n, 0) + 1); return; }
            if (!isCompilableOp(n) || (!isSimpleConst(n) && nodeCounter[0] >= MAX_ISLAND_NODES)) { addDep(n, depsList, depIdx, pureSet, memo, noiseCache, compCount, depth); return; }
            refCounts.put(n, 1);
            if (uncond) uncondCounts.put(n, uncondCounts.getOrDefault(n, 0) + 1);

            nodeCounter[0]++;
            String sn = n.getClass().getSimpleName();
            RecordInfo info = RECORD_INFO.get(n.getClass());
            try {
                switch (sn) {
                    case "YClampedGradient" -> usesCoords[0] = true;
                    case "Noise" -> {
                        usesCoords[0] = true;
                        DensityFunction.NoiseHolder nh = (DensityFunction.NoiseHolder) info.accessors[0].invoke(n);
                        if (nh.noise() == null) {
                            refCounts.remove(n);
                            nodeCounter[0]--;
                            addDep(n, depsList, depIdx, pureSet, memo, noiseCache, compCount, depth);
                            return;
                        }
                        if (!noiseIdx.containsKey(nh.noise())) {
                            noiseIdx.put(nh.noise(), noiseList.size());
                            noiseList.add(noiseCache.computeIfAbsent(nh.noise(), FastNoiseSampler::of));
                        }
                    }
                    case "ShiftedNoise" -> {
                        usesCoords[0] = true;
                        DensityFunction.NoiseHolder nh = (DensityFunction.NoiseHolder) info.accessors[5].invoke(n);
                        if (nh.noise() == null) {
                            refCounts.remove(n);
                            nodeCounter[0]--;
                            addDep(n, depsList, depIdx, pureSet, memo, noiseCache, compCount, depth);
                            return;
                        }
                        if (!noiseIdx.containsKey(nh.noise())) {
                            noiseIdx.put(nh.noise(), noiseList.size());
                            noiseList.add(noiseCache.computeIfAbsent(nh.noise(), FastNoiseSampler::of));
                        }
                        for (int i = 0; i < 3; i++) {
                            DensityFunction ch = (DensityFunction) info.accessors[i].invoke(n);
                            scanIsland(ch, uncond, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                    usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                        }
                    }
                    case "Clamp", "Mapped", "MulOrAdd" -> {
                        int dfIdx = (sn.equals("Clamp")) ? 0 : 1;
                        DensityFunction ch = (DensityFunction) info.accessors[dfIdx].invoke(n);
                        scanIsland(ch, uncond, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                    }
                    case "Ap2" -> {
                        String type = String.valueOf(info.accessors[0].invoke(n));
                        DensityFunction a = (DensityFunction) info.accessors[1].invoke(n);
                        DensityFunction b = (DensityFunction) info.accessors[2].invoke(n);
                        scanIsland(a, uncond, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                        scanIsland(b, uncond && !type.equals("MUL"), refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                    }
                    case "RangeChoice" -> {
                        DensityFunction in = (DensityFunction) info.accessors[0].invoke(n);
                        DensityFunction whenIn = (DensityFunction) info.accessors[3].invoke(n);
                        DensityFunction whenOut = (DensityFunction) info.accessors[4].invoke(n);
                        scanIsland(in, uncond, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                        scanIsland(whenIn, false, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                        scanIsland(whenOut, false, refCounts, uncondCounts, depsList, depIdx, noiseList, noiseIdx,
                                usesCoords, nodeCounter, pureSet, memo, noiseCache, compCount, depth);
                    }
                }
            } catch (Throwable t) {
                refCounts.remove(n);
                nodeCounter[0]--;
                addDep(n, depsList, depIdx, pureSet, memo, noiseCache, compCount, depth);
            }
        }

        private static DensityFunction emitHiddenClass(
                DensityFunction root,
                IdentityHashMap<DensityFunction, Integer> refCounts,
                IdentityHashMap<DensityFunction, Integer> uncondCounts,
                List<DensityFunction> depsList,
                IdentityHashMap<DensityFunction, Integer> depIdx,
                List<FastNoiseSampler> noiseList,
                IdentityHashMap<NormalNoise, Integer> noiseIdx,
                boolean usesCoords) throws Throwable {

            String clsName = PKG_INTERNAL + "/ConcordeDf$" + CLASS_SEQ.getAndIncrement();
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    try {
                        ClassLoader cl = FoliosChunkConcorde4.class.getClassLoader();
                        Class<?> c = Class.forName(type1.replace('/', '.'), false, cl);
                        Class<?> d = Class.forName(type2.replace('/', '.'), false, cl);
                        if (c.isAssignableFrom(d)) return type1;
                        if (d.isAssignableFrom(c)) return type2;
                        if (c.isInterface() || d.isInterface()) return "java/lang/Object";
                        do { c = c.getSuperclass(); } while (c != null && !c.isAssignableFrom(d));
                        return c == null ? "java/lang/Object" : c.getName().replace('.', '/');
                    } catch (Throwable ignored) {
                        return "java/lang/Object";
                    }
                }
            };

            cw.visit(V21, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, clsName, null, "java/lang/Object",
                    new String[]{DF_INTERNAL, HANDLE_INTERNAL});

            cw.visitField(ACC_PRIVATE | ACC_FINAL, "template", DF_DESC, null, null).visitEnd();
            cw.visitField(ACC_PRIVATE | ACC_FINAL, "deps", "[" + DF_DESC, null, null).visitEnd();
            cw.visitField(ACC_PRIVATE | ACC_FINAL, "noises", "[" + SAMPLER_DESC, null, null).visitEnd();

            MethodVisitor mv = cw.visitMethod(ACC_PUBLIC, "<init>",
                    "(" + DF_DESC + "[" + DF_DESC + "[" + SAMPLER_DESC + ")V", null, null);
            mv.visitCode();
            mv.visitVarInsn(ALOAD, 0);
            mv.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 1); mv.visitFieldInsn(PUTFIELD, clsName, "template", DF_DESC);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 2); mv.visitFieldInsn(PUTFIELD, clsName, "deps", "[" + DF_DESC);
            mv.visitVarInsn(ALOAD, 0); mv.visitVarInsn(ALOAD, 3); mv.visitFieldInsn(PUTFIELD, clsName, "noises", "[" + SAMPLER_DESC);
            mv.visitInsn(RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "concorde$deps", "()[" + DF_DESC, null, null);
            mv.visitCode();
            mv.visitVarInsn(ALOAD, 0);
            mv.visitFieldInsn(GETFIELD, clsName, "deps", "[" + DF_DESC);
            mv.visitInsn(ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "concorde$withDeps", "([" + DF_DESC + ")" + DF_DESC, null, null);
            mv.visitCode();
            mv.visitTypeInsn(NEW, clsName);
            mv.visitInsn(DUP);
            mv.visitVarInsn(ALOAD, 0); mv.visitFieldInsn(GETFIELD, clsName, "template", DF_DESC);
            mv.visitVarInsn(ALOAD, 1);
            mv.visitVarInsn(ALOAD, 0); mv.visitFieldInsn(GETFIELD, clsName, "noises", "[" + SAMPLER_DESC);
            mv.visitMethodInsn(INVOKESPECIAL, clsName, "<init>",
                    "(" + DF_DESC + "[" + DF_DESC + "[" + SAMPLER_DESC + ")V", false);
            mv.visitInsn(ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "fillArray", "([D" + CP_DESC + ")V", null, null);
            mv.visitCode();
            mv.visitVarInsn(ALOAD, 2);
            mv.visitVarInsn(ALOAD, 1);
            mv.visitVarInsn(ALOAD, 0);
            mv.visitMethodInsn(INVOKEINTERFACE, CP_INTERNAL, "fillAllDirectly", "([D" + DF_DESC + ")V", true);
            mv.visitInsn(RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "mapAll", "(" + VIS_DESC + ")" + DF_DESC, null, null);
            mv.visitCode();
            mv.visitVarInsn(ALOAD, 0);
            mv.visitVarInsn(ALOAD, 1);
            mv.visitMethodInsn(INVOKESTATIC, CONC4_INTERNAL, "compiledMapAll",
                    "(L" + HANDLE_INTERNAL + ";" + VIS_DESC + ")" + DF_DESC, false);
            mv.visitInsn(ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            double minV = root.minValue();
            double maxV = root.maxValue();
            mv = cw.visitMethod(ACC_PUBLIC, "minValue", "()D", null, null);
            mv.visitCode(); mv.visitLdcInsn(minV); mv.visitInsn(DRETURN); mv.visitMaxs(0, 0); mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "maxValue", "()D", null, null);
            mv.visitCode(); mv.visitLdcInsn(maxV); mv.visitInsn(DRETURN); mv.visitMaxs(0, 0); mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "codec", "()Lnet/minecraft/util/KeyDispatchDataCodec;", null, null);
            mv.visitCode();
            mv.visitVarInsn(ALOAD, 0);
            mv.visitFieldInsn(GETFIELD, clsName, "template", DF_DESC);
            mv.visitMethodInsn(INVOKEINTERFACE, DF_INTERNAL, "codec",
                    "()Lnet/minecraft/util/KeyDispatchDataCodec;", true);
            mv.visitInsn(ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            mv = cw.visitMethod(ACC_PUBLIC, "compute", "(" + CTX_DESC + ")D", null, null);
            mv.visitCode();
            int nextSlot = 2;
            if (usesCoords) {
                mv.visitVarInsn(ALOAD, 1); mv.visitMethodInsn(INVOKEINTERFACE, CTX_INTERNAL, "blockX", "()I", true); mv.visitVarInsn(ISTORE, 2);
                mv.visitVarInsn(ALOAD, 1); mv.visitMethodInsn(INVOKEINTERFACE, CTX_INTERNAL, "blockY", "()I", true); mv.visitVarInsn(ISTORE, 3);
                mv.visitVarInsn(ALOAD, 1); mv.visitMethodInsn(INVOKEINTERFACE, CTX_INTERNAL, "blockZ", "()I", true); mv.visitVarInsn(ISTORE, 4);
                nextSlot = 5;
            }
            IdentityHashMap<DensityFunction, Integer> cseSlots = new IdentityHashMap<>(16);
            int[] slotBox = { nextSlot };
            emitEval(mv, clsName, root, refCounts, uncondCounts, cseSlots, slotBox, depIdx, noiseIdx);
            mv.visitInsn(DRETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();

            cw.visitEnd();
            byte[] bytes = cw.toByteArray();
            MethodHandles.Lookup lookup = MethodHandles.lookup().defineHiddenClass(
                    bytes, true, MethodHandles.Lookup.ClassOption.NESTMATE);
            Class<?> hidden = lookup.lookupClass();
            Constructor<?> ctor = hidden.getDeclaredConstructor(
                    DensityFunction.class, DensityFunction[].class, FastNoiseSampler[].class);
            DensityFunction[] depsArr = depsList.toArray(new DensityFunction[0]);
            FastNoiseSampler[] noiseArr = noiseList.toArray(new FastNoiseSampler[0]);
            return (DensityFunction) ctor.newInstance(root, depsArr, noiseArr);
        }

        private static void emitEval(MethodVisitor mv, String clsName, DensityFunction n,
                                     IdentityHashMap<DensityFunction, Integer> refCounts,
                                     IdentityHashMap<DensityFunction, Integer> uncondCounts,
                                     IdentityHashMap<DensityFunction, Integer> cseSlots,
                                     int[] nextSlot,
                                     IdentityHashMap<DensityFunction, Integer> depIdx,
                                     IdentityHashMap<NormalNoise, Integer> noiseIdx) throws Throwable {
            Integer existingSlot = cseSlots.get(n);
            if (existingSlot != null) {
                mv.visitVarInsn(DLOAD, existingSlot);
                return;
            }
            boolean storeSlot = !n.getClass().getSimpleName().equals("Constant") && refCounts.getOrDefault(n, 0) >= 2 && uncondCounts.getOrDefault(n, 0) >= 1;
            Integer dIdx = depIdx.get(n);
            if (dIdx != null) {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, clsName, "deps", "[" + DF_DESC);
                mv.visitLdcInsn(dIdx);
                mv.visitInsn(AALOAD);
                mv.visitVarInsn(ALOAD, 1);
                mv.visitMethodInsn(INVOKEINTERFACE, DF_INTERNAL, "compute", "(" + CTX_DESC + ")D", true);
                if (storeSlot) {
                    int s = nextSlot[0]; nextSlot[0] += 2;
                    mv.visitInsn(DUP2); mv.visitVarInsn(DSTORE, s); cseSlots.put(n, s);
                }
                return;
            }

            String sn = n.getClass().getSimpleName();
            RecordInfo info = RECORD_INFO.get(n.getClass());
            switch (sn) {
                case "Constant" -> {
                    double v = ((Number) info.accessors[0].invoke(n)).doubleValue();
                    mv.visitLdcInsn(v);
                }
                case "YClampedGradient" -> {
                    int fromY = ((Number) info.accessors[0].invoke(n)).intValue();
                    int toY = ((Number) info.accessors[1].invoke(n)).intValue();
                    double fromV = ((Number) info.accessors[2].invoke(n)).doubleValue();
                    double toV = ((Number) info.accessors[3].invoke(n)).doubleValue();
                    if (fromV == toV || fromY == toY) {
                        mv.visitLdcInsn(fromV);
                    } else {
                        mv.visitVarInsn(ILOAD, 3);
                        mv.visitInsn(I2D);
                        mv.visitLdcInsn((double) fromY);
                        mv.visitLdcInsn((double) toY);
                        mv.visitLdcInsn(fromV);
                        mv.visitLdcInsn(toV);
                        mv.visitMethodInsn(INVOKESTATIC, "net/minecraft/util/Mth", "clampedMap", "(DDDDD)D", false);
                    }
                }
                case "Clamp" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(n);
                    double lo = ((Number) info.accessors[1].invoke(n)).doubleValue();
                    double hi = ((Number) info.accessors[2].invoke(n)).doubleValue();
                    emitEval(mv, clsName, in, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    mv.visitLdcInsn(lo);
                    mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(DD)D", false);
                    mv.visitLdcInsn(hi);
                    mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "min", "(DD)D", false);
                }
                case "Mapped" -> {
                    String type = String.valueOf(info.accessors[0].invoke(n));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(n);
                    emitEval(mv, clsName, in, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    switch (type) {
                        case "ABS" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "abs", "(D)D", false);
                        case "SQUARE" -> { mv.visitInsn(DUP2); mv.visitInsn(DMUL); }
                        case "CUBE" -> {
                            mv.visitInsn(DUP2); mv.visitInsn(DUP2); mv.visitInsn(DMUL); mv.visitInsn(DMUL);
                        }
                        case "HALF_NEGATIVE" -> {
                            Label done = new Label();
                            mv.visitInsn(DUP2); mv.visitInsn(DCONST_0); mv.visitInsn(DCMPL);
                            mv.visitJumpInsn(IFGT, done);
                            mv.visitLdcInsn(0.5D); mv.visitInsn(DMUL);
                            mv.visitLabel(done);
                        }
                        case "QUARTER_NEGATIVE" -> {
                            Label done = new Label();
                            mv.visitInsn(DUP2); mv.visitInsn(DCONST_0); mv.visitInsn(DCMPL);
                            mv.visitJumpInsn(IFGT, done);
                            mv.visitLdcInsn(0.25D); mv.visitInsn(DMUL);
                            mv.visitLabel(done);
                        }
                        case "SQUEEZE" -> {
                            mv.visitLdcInsn(-1.0D);
                            mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(DD)D", false);
                            mv.visitLdcInsn(1.0D);
                            mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "min", "(DD)D", false);
                            mv.visitInsn(DUP2);
                            mv.visitLdcInsn(2.0D); mv.visitInsn(DDIV);
                            mv.visitInsn(DUP2_X2); mv.visitInsn(POP2);
                            mv.visitInsn(DUP2); mv.visitInsn(DUP2); mv.visitInsn(DMUL); mv.visitInsn(DMUL);
                            mv.visitLdcInsn(24.0D); mv.visitInsn(DDIV);
                            mv.visitInsn(DSUB);
                        }
                        default -> throw new IllegalStateException("Unsupported Mapped type: " + type);
                    }
                }
                case "MulOrAdd" -> {
                    String type = String.valueOf(info.accessors[0].invoke(n));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(n);
                    double arg = ((Number) info.accessors[4].invoke(n)).doubleValue();
                    emitEval(mv, clsName, in, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    mv.visitLdcInsn(arg);
                    mv.visitInsn(type.equals("ADD") ? DADD : DMUL);
                }
                case "Ap2" -> {
                    String type = String.valueOf(info.accessors[0].invoke(n));
                    DensityFunction a = (DensityFunction) info.accessors[1].invoke(n);
                    DensityFunction b = (DensityFunction) info.accessors[2].invoke(n);
                    emitEval(mv, clsName, a, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    switch (type) {
                        case "ADD" -> {
                            emitEval(mv, clsName, b, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                            mv.visitInsn(DADD);
                        }
                        case "MIN" -> {
                            emitEval(mv, clsName, b, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                            mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "min", "(DD)D", false);
                        }
                        case "MAX" -> {
                            emitEval(mv, clsName, b, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                            mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(DD)D", false);
                        }
                        case "MUL" -> {
                            Label notZero = new Label(), done = new Label();
                            mv.visitInsn(DUP2); mv.visitInsn(DCONST_0); mv.visitInsn(DCMPL);
                            mv.visitJumpInsn(IFNE, notZero);
                            mv.visitInsn(POP2);
                            mv.visitInsn(DCONST_0);
                            mv.visitJumpInsn(GOTO, done);
                            mv.visitLabel(notZero);
                            emitEval(mv, clsName, b, refCounts, uncondCounts, new IdentityHashMap<>(cseSlots), nextSlot, depIdx, noiseIdx);
                            mv.visitInsn(DMUL);
                            mv.visitLabel(done);
                        }
                        default -> throw new IllegalStateException("Unsupported Ap2 type: " + type);
                    }
                }
                case "RangeChoice" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(n);
                    double minInc = ((Number) info.accessors[1].invoke(n)).doubleValue();
                    double maxExc = ((Number) info.accessors[2].invoke(n)).doubleValue();
                    DensityFunction whenIn = (DensityFunction) info.accessors[3].invoke(n);
                    DensityFunction whenOut = (DensityFunction) info.accessors[4].invoke(n);
                    Label outRangePop = new Label(), outRange = new Label(), done = new Label();
                    emitEval(mv, clsName, in, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    mv.visitInsn(DUP2);
                    mv.visitLdcInsn(minInc); mv.visitInsn(DCMPL);
                    mv.visitJumpInsn(IFLT, outRangePop);
                    mv.visitLdcInsn(maxExc); mv.visitInsn(DCMPG);
                    mv.visitJumpInsn(IFGE, outRange);
                    emitEval(mv, clsName, whenIn, refCounts, uncondCounts, new IdentityHashMap<>(cseSlots), nextSlot, depIdx, noiseIdx);
                    mv.visitJumpInsn(GOTO, done);
                    mv.visitLabel(outRangePop);
                    mv.visitInsn(POP2);
                    mv.visitLabel(outRange);
                    emitEval(mv, clsName, whenOut, refCounts, uncondCounts, new IdentityHashMap<>(cseSlots), nextSlot, depIdx, noiseIdx);
                    mv.visitLabel(done);
                }
                case "Noise" -> {
                    DensityFunction.NoiseHolder nh = (DensityFunction.NoiseHolder) info.accessors[0].invoke(n);
                    double xzS = ((Number) info.accessors[1].invoke(n)).doubleValue();
                    double yS = ((Number) info.accessors[2].invoke(n)).doubleValue();
                    int ni = noiseIdx.get(nh.noise());
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitFieldInsn(GETFIELD, clsName, "noises", "[" + SAMPLER_DESC);
                    mv.visitLdcInsn(ni);
                    mv.visitInsn(AALOAD);
                    mv.visitVarInsn(ILOAD, 2); mv.visitInsn(I2D); mv.visitLdcInsn(xzS); mv.visitInsn(DMUL);
                    mv.visitVarInsn(ILOAD, 3); mv.visitInsn(I2D); mv.visitLdcInsn(yS); mv.visitInsn(DMUL);
                    mv.visitVarInsn(ILOAD, 4); mv.visitInsn(I2D); mv.visitLdcInsn(xzS); mv.visitInsn(DMUL);
                    mv.visitMethodInsn(INVOKEVIRTUAL, SAMPLER_INTERNAL, "sample", "(DDD)D", false);
                }
                case "ShiftedNoise" -> {
                    DensityFunction sx = (DensityFunction) info.accessors[0].invoke(n);
                    DensityFunction sy = (DensityFunction) info.accessors[1].invoke(n);
                    DensityFunction sz = (DensityFunction) info.accessors[2].invoke(n);
                    double xzS = ((Number) info.accessors[3].invoke(n)).doubleValue();
                    double yS = ((Number) info.accessors[4].invoke(n)).doubleValue();
                    DensityFunction.NoiseHolder nh = (DensityFunction.NoiseHolder) info.accessors[5].invoke(n);
                    int ni = noiseIdx.get(nh.noise());
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitFieldInsn(GETFIELD, clsName, "noises", "[" + SAMPLER_DESC);
                    mv.visitLdcInsn(ni);
                    mv.visitInsn(AALOAD);
                    mv.visitVarInsn(ILOAD, 2); mv.visitInsn(I2D); mv.visitLdcInsn(xzS); mv.visitInsn(DMUL);
                    emitEval(mv, clsName, sx, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    mv.visitInsn(DADD);
                    mv.visitVarInsn(ILOAD, 3); mv.visitInsn(I2D); mv.visitLdcInsn(yS); mv.visitInsn(DMUL);
                    emitEval(mv, clsName, sy, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    mv.visitInsn(DADD);
                    mv.visitVarInsn(ILOAD, 4); mv.visitInsn(I2D); mv.visitLdcInsn(xzS); mv.visitInsn(DMUL);
                    emitEval(mv, clsName, sz, refCounts, uncondCounts, cseSlots, nextSlot, depIdx, noiseIdx);
                    mv.visitInsn(DADD);
                    mv.visitMethodInsn(INVOKEVIRTUAL, SAMPLER_INTERNAL, "sample", "(DDD)D", false);
                }
                default -> throw new IllegalStateException("Unsupported node: " + sn);
            }

            if (storeSlot) {
                int s = nextSlot[0];
                nextSlot[0] += 2;
                mv.visitInsn(DUP2);
                mv.visitVarInsn(DSTORE, s);
                cseSlots.put(n, s);
            }
        }
    }

    /* =========================================================================
     * 5. INTERVAL PROOF & DIAGNOSTICS (Fixed Mojang CamelCase Marker.Type!)
     * ========================================================================= */
    private static double safeMax(DensityFunction df) {
        try {
            double v = df.maxValue();
            return Double.isFinite(v) ? v : Double.POSITIVE_INFINITY;
        } catch (Throwable ignored) {
            return Double.POSITIVE_INFINITY;
        }
    }

    public static int initialUpperY(RandomState rs, int maxPrelim, int cellH, int worldMaxY) {
        if (maxPrelim >= worldMaxY) return worldMaxY;
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow) return worldMaxY;
        ConfigSnapshot cfg = ConcordeConfig.current();
        int margin = (cfg.jaggedGuard && prof.hasAggressiveJaggedness) ? 24 : 16;
        long cand = (long) maxPrelim + (long) margin + (long) cellH;
        return (int) Math.min((long) worldMaxY, cand);
    }

    public static int proveUpperAirY(RandomState rs, int floorY, int worldMaxY, int cellH, boolean noStructures) {
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow || cellH <= 0) return worldMaxY;
        if (!noStructures && prof.hasBeardifier) return worldMaxY;

        UpperAirKey cached = noStructures ? prof.cachedUpperNoStruct : prof.cachedUpperWithStruct;
        if (cached != null && cached.worldMaxY == worldMaxY && cached.cellH == cellH
                && cached.noStructures == noStructures) {
            return cached.provedY >= worldMaxY ? worldMaxY : Math.min(worldMaxY, Math.max(floorY, cached.provedY));
        }

        int provedY = computeUpperAirY(prof.astFinalDensity, worldMaxY, cellH, noStructures);
        UpperAirKey entry = new UpperAirKey(worldMaxY, cellH, noStructures, provedY);
        if (noStructures) prof.cachedUpperNoStruct = entry;
        else prof.cachedUpperWithStruct = entry;
        return provedY >= worldMaxY ? worldMaxY : Math.min(worldMaxY, Math.max(floorY, provedY));
    }

    private static int computeUpperAirY(DensityFunction fd, int worldMaxY, int cellH, boolean noStructures) {
        IdentityHashMap<DensityFunction, double[]> memo = new IdentityHashMap<>(256);
        double[] top = evalInterval(fd, worldMaxY - cellH, worldMaxY, noStructures, memo, 0);
        if (!Double.isFinite(top[1]) || top[1] > 0.0) {
            if (Double.isFinite(top[1]) && top[1] > 0.0) {
                LAST_INTV_FAIL = String.format(Locale.ROOT, "top>0(%.3f)", top[1]);
            }
            return worldMaxY;
        }

        int maxCells = 128;
        int searchLo = worldMaxY - maxCells * cellH;
        int loIdx = 0;
        int hiIdx = maxCells - 1;
        int best = worldMaxY;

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

    private static double[] fallbackInterval(DensityFunction df, boolean noStructures) {
        if (!noStructures) return UNKNOWN_INTERVAL;
        try {
            double lo = df.minValue();
            double hi = df.maxValue();
            if (Double.isFinite(lo) && Double.isFinite(hi) && lo <= hi) {
                return new double[]{lo, hi};
            }
        } catch (Throwable ignored) { }
        LAST_INTV_FAIL = "inf:" + df.getClass().getSimpleName();
        return UNKNOWN_INTERVAL;
    }

    private static double[] evalInterval(DensityFunction df, int yMin, int yMax,
                                         boolean noStructures,
                                         IdentityHashMap<DensityFunction, double[]> memo,
                                         int depth) {
        if (df == null || depth > 128) {
            if (noStructures) LAST_INTV_FAIL = "depth";
            return UNKNOWN_INTERVAL;
        }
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
            if (noStructures) LAST_INTV_FAIL = "mod:" + cls.getSimpleName();
            return UNKNOWN_INTERVAL;
        }
        String sn = cls.getSimpleName();
        if (sn.equals("BeardifierMarker") || sn.equals("Beardifier")) {
            return noStructures ? ZERO_INTERVAL : UNKNOWN_INTERVAL;
        }
        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) {
            return fallbackInterval(df, noStructures);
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
                    if (!Double.isFinite(fromV) || !Double.isFinite(toV)) return UNKNOWN_INTERVAL;
                    double a = clampedMap(yMin, fromY, toY, fromV, toV);
                    double b = clampedMap(yMax, fromY, toY, fromV, toV);
                    return (Double.isFinite(a) && Double.isFinite(b))
                            ? new double[]{Math.min(a, b), Math.max(a, b)} : UNKNOWN_INTERVAL;
                }
                case "Clamp" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(df);
                    double lo = ((Number) info.accessors[1].invoke(df)).doubleValue();
                    double hi = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    if (!Double.isFinite(lo) || !Double.isFinite(hi) || lo > hi) return UNKNOWN_INTERVAL;
                    double[] iv = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    double r0 = Double.isNaN(iv[0]) ? lo : Math.max(lo, Math.min(hi, iv[0]));
                    double r1 = Double.isNaN(iv[1]) ? hi : Math.max(lo, Math.min(hi, iv[1]));
                    return new double[]{Math.min(r0, r1), Math.max(r0, r1)};
                }
                case "BlendDensity" -> {
                    DensityFunction wrapped = (DensityFunction) info.accessors[0].invoke(df);
                    return evalInterval(wrapped, yMin, yMax, noStructures, memo, depth + 1);
                }
                case "HolderHolder" -> {
                    Object v = info.accessors[0].invoke(df);
                    if (v instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction w) {
                        return evalInterval(w, yMin, yMax, noStructures, memo, depth + 1);
                    }
                    if (noStructures) LAST_INTV_FAIL = "unboundHolder";
                    return UNKNOWN_INTERVAL;
                }
                case "Marker" -> {
                    String mType = null;
                    DensityFunction wrapped = null;
                    for (int i = 0; i < info.accessors.length; i++) {
                        Object v = info.accessors[i].invoke(df);
                        if (v instanceof Enum<?> e) mType = e.name();
                        else if (v instanceof DensityFunction w) wrapped = w;
                    }
                    if (wrapped == null || mType == null) return UNKNOWN_INTERVAL;
                    // Mojang MC 1.21.1 Marker.Type enum names are CamelCase (FlatCache, Interpolated, Cache2D, CacheOnce, CacheAllInCell)!
                    String up = mType.toUpperCase(Locale.ROOT);
                    if (up.equals("FLATCACHE") || up.equals("FLAT_CACHE")) {
                        return evalInterval(wrapped, 0, 0, noStructures, (yMin == 0 && yMax == 0) ? memo : new IdentityHashMap<>(32), depth + 1);
                    }
                    if (up.equals("INTERPOLATED") || up.equals("CACHE2D") || up.equals("CACHE_2D")
                            || up.equals("CACHEONCE") || up.equals("CACHE_ONCE")
                            || up.equals("CACHEALLINCELL") || up.equals("CACHE_ALL_IN_CELL")) {
                        return evalInterval(wrapped, yMin, yMax, noStructures, memo, depth + 1);
                    }
                    if (noStructures) LAST_INTV_FAIL = "marker:" + mType;
                    return UNKNOWN_INTERVAL;
                }
                case "Ap2" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction a = (DensityFunction) info.accessors[1].invoke(df);
                    DensityFunction b = (DensityFunction) info.accessors[2].invoke(df);
                    double[] ba = evalInterval(a, yMin, yMax, noStructures, memo, depth + 1);
                    double[] bb = evalInterval(b, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(ba[0]) || !Double.isFinite(ba[1])
                            || !Double.isFinite(bb[0]) || !Double.isFinite(bb[1])) {
                        return UNKNOWN_INTERVAL;
                    }
                    return switch (type) {
                        case "ADD" -> {
                            double r0 = ba[0] + bb[0], r1 = ba[1] + bb[1];
                            yield (Double.isFinite(r0) && Double.isFinite(r1)) ? new double[]{r0, r1} : UNKNOWN_INTERVAL;
                        }
                        case "MIN" -> new double[]{Math.min(ba[0], bb[0]), Math.min(ba[1], bb[1])};
                        case "MAX" -> new double[]{Math.max(ba[0], bb[0]), Math.max(ba[1], bb[1])};
                        case "MUL" -> {
                            double p1 = ba[0] * bb[0], p2 = ba[0] * bb[1];
                            double p3 = ba[1] * bb[0], p4 = ba[1] * bb[1];
                            double r0 = Math.min(Math.min(p1, p2), Math.min(p3, p4));
                            double r1 = Math.max(Math.max(p1, p2), Math.max(p3, p4));
                            yield (Double.isFinite(r0) && Double.isFinite(r1)) ? new double[]{r0, r1} : UNKNOWN_INTERVAL;
                        }
                        default -> UNKNOWN_INTERVAL;
                    };
                }
                case "MulOrAdd" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(df);
                    double arg = ((Number) info.accessors[4].invoke(df)).doubleValue();
                    if (!Double.isFinite(arg)) return UNKNOWN_INTERVAL;
                    double[] iv = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(iv[0]) || !Double.isFinite(iv[1])) return UNKNOWN_INTERVAL;
                    if (type.equals("ADD")) {
                        double r0 = iv[0] + arg, r1 = iv[1] + arg;
                        return (Double.isFinite(r0) && Double.isFinite(r1)) ? new double[]{r0, r1} : UNKNOWN_INTERVAL;
                    }
                    if (type.equals("MUL")) {
                        double p1 = iv[0] * arg, p2 = iv[1] * arg;
                        double r0 = Math.min(p1, p2), r1 = Math.max(p1, p2);
                        return (Double.isFinite(r0) && Double.isFinite(r1)) ? new double[]{r0, r1} : UNKNOWN_INTERVAL;
                    }
                    return UNKNOWN_INTERVAL;
                }
                case "Mapped" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction in = (DensityFunction) info.accessors[1].invoke(df);
                    double[] iv = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(iv[0]) || !Double.isFinite(iv[1])) return UNKNOWN_INTERVAL;
                    return switch (type) {
                        case "ABS" -> (iv[0] <= 0.0 && iv[1] >= 0.0)
                                ? new double[]{0.0, Math.max(-iv[0], iv[1])}
                                : new double[]{Math.min(Math.abs(iv[0]), Math.abs(iv[1])),
                                Math.max(Math.abs(iv[0]), Math.abs(iv[1]))};
                        case "SQUARE" -> {
                            double a = iv[0] * iv[0], b = iv[1] * iv[1];
                            double hi = Math.max(a, b);
                            yield Double.isFinite(hi)
                                    ? new double[]{(iv[0] <= 0.0 && iv[1] >= 0.0) ? 0.0 : Math.min(a, b), hi}
                                    : UNKNOWN_INTERVAL;
                        }
                        case "CUBE" -> {
                            double r0 = iv[0] * iv[0] * iv[0], r1 = iv[1] * iv[1] * iv[1];
                            yield (Double.isFinite(r0) && Double.isFinite(r1)) ? new double[]{r0, r1} : UNKNOWN_INTERVAL;
                        }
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
                        default -> UNKNOWN_INTERVAL;
                    };
                }
                case "RangeChoice" -> {
                    DensityFunction in = (DensityFunction) info.accessors[0].invoke(df);
                    double minInc = ((Number) info.accessors[1].invoke(df)).doubleValue();
                    double maxExc = ((Number) info.accessors[2].invoke(df)).doubleValue();
                    if (!Double.isFinite(minInc) || !Double.isFinite(maxExc)) return UNKNOWN_INTERVAL;
                    DensityFunction whenIn = (DensityFunction) info.accessors[3].invoke(df);
                    DensityFunction whenOut = (DensityFunction) info.accessors[4].invoke(df);
                    double[] bi = evalInterval(in, yMin, yMax, noStructures, memo, depth + 1);
                    if (Double.isFinite(bi[0]) && Double.isFinite(bi[1])) {
                        if (bi[1] < minInc || bi[0] >= maxExc) {
                            return evalInterval(whenOut, yMin, yMax, noStructures, memo, depth + 1);
                        }
                        if (bi[0] >= minInc && bi[1] < maxExc) {
                            return evalInterval(whenIn, yMin, yMax, noStructures, memo, depth + 1);
                        }
                    }
                    double[] b1 = evalInterval(whenIn, yMin, yMax, noStructures, memo, depth + 1);
                    double[] b2 = evalInterval(whenOut, yMin, yMax, noStructures, memo, depth + 1);
                    if (!Double.isFinite(b1[0]) || !Double.isFinite(b1[1])
                            || !Double.isFinite(b2[0]) || !Double.isFinite(b2[1])) {
                        return UNKNOWN_INTERVAL;
                    }
                    return new double[]{Math.min(b1[0], b2[0]), Math.max(b1[1], b2[1])};
                }
            }
        } catch (Throwable ignored) {
            if (noStructures) LAST_INTV_FAIL = "err:" + sn;
            return UNKNOWN_INTERVAL;
        }
        return fallbackInterval(df, noStructures);
    }

    private static double clampedMap(double y, double fromY, double toY, double fromV, double toV) {
        double t = (toY == fromY) ? 0.0 : (y - fromY) / (toY - fromY);
        if (t <= 0.0) return fromV;
        if (t >= 1.0) return toV;
        return fromV + t * (toV - fromV);
    }

    /* =========================================================================
     * 6. 4096-SLOT (2-WAY ASSOCIATIVE) BASE HEIGHT CACHE
     * ========================================================================= */
    public static final class BaseHeightCache {
        private static final int BUCKETS = 2048;
        private static final int MASK = BUCKETS - 1;
        private static final int SLOTS = BUCKETS * 2;
        private static final AtomicInteger EPOCH = new AtomicInteger(1);

        private static final class Ring {
            final long[] keys = new long[SLOTS];
            final int[] epochs = new int[SLOTS];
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
