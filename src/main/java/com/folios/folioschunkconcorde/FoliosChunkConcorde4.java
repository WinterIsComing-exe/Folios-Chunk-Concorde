package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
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
import java.util.Arrays;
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
    private static final java.util.concurrent.atomic.AtomicBoolean EXPLAINED = new java.util.concurrent.atomic.AtomicBoolean();
    private static final AtomicInteger WARN_COUNT = new AtomicInteger(0);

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
    public static final class FastImprovedNoise {
        static final Field F_P = FoliosChunkConcorde1.findField(ImprovedNoise.class, "p");
        static final Field F_XO = FoliosChunkConcorde1.findField(ImprovedNoise.class, "xo");
        static final Field F_YO = FoliosChunkConcorde1.findField(ImprovedNoise.class, "yo");
        static final Field F_ZO = FoliosChunkConcorde1.findField(ImprovedNoise.class, "zo");
        public static final int[] FAILED_P512 = new int[0];
        public static int[] buildP512(ImprovedNoise oct) {
            if (oct == null || oct.getClass() != ImprovedNoise.class || F_P == null) return FAILED_P512;
            try {
                byte[] raw = (byte[]) F_P.get(oct); if (raw == null || raw.length != 256) return FAILED_P512;
                int[] p512 = new int[512];
                for (int i = 0; i < 256; i++) { int v = raw[i] & 255; p512[i] = v; p512[i + 256] = v; }
                return p512;
            } catch (Throwable ignored) { return FAILED_P512; }
        }
        /** SimplexNoise.GRADIENT, padded to four entries per direction. */
        private static final double[] GRAD = {
             1, 1, 0, 0,  -1, 1, 0, 0,   1,-1, 0, 0,  -1,-1, 0, 0,
             1, 0, 1, 0,  -1, 0, 1, 0,   1, 0,-1, 0,  -1, 0,-1, 0,
             0, 1, 1, 0,   0,-1, 1, 0,   0, 1,-1, 0,   0,-1,-1, 0,
             1, 1, 0, 0,   0,-1, 1, 0,  -1, 1, 0, 0,   0,-1,-1, 0};
        /* Multiply through a table, as vanilla does: selecting signs with branches
           mispredicts on the (effectively random) hash bits. */
        static double gradDot(int h, double x, double y, double z) {
            int m = (h & 15) << 2;
            return GRAD[m] * x + GRAD[m | 1] * y + GRAD[m | 2] * z;
        }
        static double ss(double t) { return t * t * t * (t * (t * 6.0 - 15.0) + 10.0); }
        static double lerpAt(int[] p, int o, int xi, int yi, int zi, double fx, double fyg, double fz, double sx, double sy, double sz) {
            int i = p[o + xi], j = p[o + xi + 1], k = p[o + i + yi], l = p[o + i + yi + 1], i1 = p[o + j + yi], j1 = p[o + j + yi + 1];
            return Mth.lerp3(sx, sy, sz,
                gradDot(p[o + k + zi], fx, fyg, fz), gradDot(p[o + i1 + zi], fx - 1.0, fyg, fz),
                gradDot(p[o + l + zi], fx, fyg - 1.0, fz), gradDot(p[o + j1 + zi], fx - 1.0, fyg - 1.0, fz),
                gradDot(p[o + k + zi + 1], fx, fyg, fz - 1.0), gradDot(p[o + i1 + zi + 1], fx - 1.0, fyg, fz - 1.0),
                gradDot(p[o + l + zi + 1], fx, fyg - 1.0, fz - 1.0), gradDot(p[o + j1 + zi + 1], fx - 1.0, fyg - 1.0, fz - 1.0));
        }
        public static double sample(int[] p, int o, double x, double y, double z, double xo, double yo, double zo, double ys, double ym) {
            double d0 = x + xo, d1 = y + yo, d2 = z + zo;
            int ix = Mth.floor(d0), iy = Mth.floor(d1), iz = Mth.floor(d2);
            double fx = d0 - ix, fy = d1 - iy, fz = d2 - iz, d6 = 0.0;
            if (ys != 0.0) { double d7 = (ym >= 0.0 && ym < fy) ? ym : fy; d6 = Mth.floor(d7 / ys + (double) 1.0E-7F) * ys; }
            return lerpAt(p, o, ix & 255, iy & 255, iz & 255, fx, fy - d6, fz, ss(fx), ss(fy), ss(fz));
        }
    }
    public static final class FastPerlinSampler {
        static final Field F_LV = FoliosChunkConcorde1.findField(PerlinNoise.class, "noiseLevels");
        static final Field F_AM = FoliosChunkConcorde1.findField(PerlinNoise.class, "amplitudes");
        static final Field F_IF = FoliosChunkConcorde1.findField(PerlinNoise.class, "lowestFreqInputFactor");
        static final Field F_VF = FoliosChunkConcorde1.findField(PerlinNoise.class, "lowestFreqValueFactor");
        public static final FastPerlinSampler FAILED = new FastPerlinSampler(new int[0], new double[0], new double[0], new double[0], new double[0], new double[0], new double[0]);
        final int[] pPool; final int[] yi0; final double[] xs, ys, zs, inf, ws, vf, fy0, sy0; final int n;
        FastPerlinSampler(int[] pPool, double[] xs, double[] ys, double[] zs, double[] inf, double[] ws, double[] vf) {
            this.vf = vf;
            this.pPool = pPool; this.xs = xs; this.ys = ys; this.zs = zs; this.inf = inf; this.ws = ws; this.n = ws.length;
            this.yi0 = new int[n]; this.fy0 = new double[n]; this.sy0 = new double[n];
            for (int i = 0; i < n; i++) { int iy = Mth.floor(ys[i]); double f = ys[i] - iy; yi0[i] = iy & 255; fy0[i] = f; sy0[i] = FastImprovedNoise.ss(f); }
        }
        public static FastPerlinSampler of(PerlinNoise pn) {
            if (pn == null || pn.getClass() != PerlinNoise.class || F_LV == null || F_AM == null || F_IF == null || F_VF == null
                    || FastImprovedNoise.F_XO == null || FastImprovedNoise.F_YO == null || FastImprovedNoise.F_ZO == null) return FAILED;
            try {
                ImprovedNoise[] lv = (ImprovedNoise[]) F_LV.get(pn); DoubleList am = (DoubleList) F_AM.get(pn);
                double d1 = F_IF.getDouble(pn), d2 = F_VF.getDouble(pn);
                if (lv == null || am == null || am.size() < lv.length) return FAILED;
                int c = 0; double s2 = d2;
                for (int i = 0; i < lv.length; i++) { if (lv[i] != null && am.getDouble(i) * s2 != 0.0) c++; s2 /= 2.0; }
                int[] pool = new int[c << 9]; double[] xs = new double[c], ys = new double[c], zs = new double[c], inf = new double[c], ws = new double[c], vf = new double[c];
                int k = 0;
                for (int i = 0; i < lv.length; i++) {
                    ImprovedNoise o = lv[i]; double w = am.getDouble(i);
                    if (o != null && w * d2 != 0.0) {
                        int[] q = FastImprovedNoise.buildP512(o); if (q.length != 512) return FAILED;
                        System.arraycopy(q, 0, pool, k << 9, 512);
                        xs[k] = FastImprovedNoise.F_XO.getDouble(o); ys[k] = FastImprovedNoise.F_YO.getDouble(o);
                        zs[k] = FastImprovedNoise.F_ZO.getDouble(o); inf[k] = d1; ws[k] = w; vf[k] = d2; k++;
                    }
                    d1 *= 2.0; d2 /= 2.0;
                }
                return new FastPerlinSampler(pool, xs, ys, zs, inf, ws, vf);
            } catch (Throwable ignored) { return FAILED; }
        }
        static double wf(double v) { return (v > -1.6777215E7 && v < 1.6777215E7) ? v : v - (double) Mth.lfloor(v / 3.3554432E7 + 0.5) * 3.3554432E7; }
        public double sampleY0(double x, double z) {
            int[] p = pPool;
            if (n == 1) { double f=inf[0],d0=wf(x*f)+xs[0],d2=wf(z*f)+zs[0]; int ix=Mth.floor(d0),iz=Mth.floor(d2); double fx=d0-ix,fz=d2-iz; return ws[0]*FastImprovedNoise.lerpAt(p,0,ix&255,yi0[0],iz&255,fx,fy0[0],fz,FastImprovedNoise.ss(fx),sy0[0],FastImprovedNoise.ss(fz))*vf[0]; }
            if (n == 2) { double f0=inf[0],a0=wf(x*f0)+xs[0],b0=wf(z*f0)+zs[0],f1=inf[1],a1=wf(x*f1)+xs[1],b1=wf(z*f1)+zs[1]; int x0=Mth.floor(a0),z0=Mth.floor(b0),x1=Mth.floor(a1),z1=Mth.floor(b1); double fx0=a0-x0,fz0=b0-z0,fx1=a1-x1,fz1=b1-z1; return ws[0]*FastImprovedNoise.lerpAt(p,0,x0&255,yi0[0],z0&255,fx0,fy0[0],fz0,FastImprovedNoise.ss(fx0),sy0[0],FastImprovedNoise.ss(fz0))*vf[0]+ws[1]*FastImprovedNoise.lerpAt(p,512,x1&255,yi0[1],z1&255,fx1,fy0[1],fz1,FastImprovedNoise.ss(fx1),sy0[1],FastImprovedNoise.ss(fz1))*vf[1]; }
            double sum = 0.0;
            for (int i = 0; i < n; i++) {
                double f = inf[i], d0 = wf(x * f) + xs[i], d2 = wf(z * f) + zs[i];
                int ix = Mth.floor(d0), iz = Mth.floor(d2); double fx = d0 - ix, fz = d2 - iz;
                sum += ws[i] * FastImprovedNoise.lerpAt(p, i << 9, ix & 255, yi0[i], iz & 255, fx, fy0[i], fz, FastImprovedNoise.ss(fx), sy0[i], FastImprovedNoise.ss(fz)) * vf[i];
            }
            return sum;
        }
        public double sample3(double x, double y, double z) {
            if (y == 0.0) return sampleY0(x, z);
            double sum = 0.0; int[] p = pPool;
            for (int i = 0; i < n; i++) {
                double f = inf[i], d0 = wf(x * f) + xs[i], d1 = wf(y * f) + ys[i], d2 = wf(z * f) + zs[i];
                int ix = Mth.floor(d0), iy = Mth.floor(d1), iz = Mth.floor(d2); double fx = d0 - ix, fy = d1 - iy, fz = d2 - iz;
                sum += ws[i] * FastImprovedNoise.lerpAt(p, i << 9, ix & 255, iy & 255, iz & 255, fx, fy, fz, FastImprovedNoise.ss(fx), FastImprovedNoise.ss(fy), FastImprovedNoise.ss(fz)) * vf[i];
            }
            return sum;
        }
        public double sample6(double x, double y, double z, double yS, double yM, boolean fixY) {
            if (yS == 0.0 && !fixY) return sample3(x, y, z);
            double sum = 0.0; int[] p = pPool;
            for (int i = 0; i < n; i++) { double f = inf[i]; sum += ws[i] * FastImprovedNoise.sample(p, i << 9, wf(x * f), fixY ? -ys[i] : wf(y * f), wf(z * f), xs[i], ys[i], zs[i], yS * f, yM * f) * vf[i]; }
            return sum;
        }
    }
    public static final class FastNoiseSampler {
        private static final double IF = 1.0181268882175227D;
        private static final Field F_1 = FoliosChunkConcorde1.findField(NormalNoise.class, "first");
        private static final Field F_2 = FoliosChunkConcorde1.findField(NormalNoise.class, "second");
        private static final Field F_V = FoliosChunkConcorde1.findField(NormalNoise.class, "valueFactor");
        private final NormalNoise fb; private final double fac; private final FastPerlinSampler p1, p2;
        private FastNoiseSampler(NormalNoise fb, double fac, FastPerlinSampler p1, FastPerlinSampler p2) { this.fb = fb; this.fac = fac; this.p1 = p1; this.p2 = p2; }
        boolean isUnrolled() { return fb == null && p1 != null && p2 != null; }
        public static FastNoiseSampler of(NormalNoise nn) {
            if (nn == null) return null;
            try {
                if (nn.getClass() != NormalNoise.class || F_1 == null || F_2 == null || F_V == null) return new FastNoiseSampler(nn, 1.0, null, null);
                FastPerlinSampler a = FastPerlinSampler.of((PerlinNoise) F_1.get(nn)), b = FastPerlinSampler.of((PerlinNoise) F_2.get(nn));
                if (a == FastPerlinSampler.FAILED || b == FastPerlinSampler.FAILED) return new FastNoiseSampler(nn, 1.0, null, null);
                return new FastNoiseSampler(null, F_V.getDouble(nn), a, b);
            } catch (Throwable ignored) { return new FastNoiseSampler(nn, 1.0, null, null); }
        }
        public double sampleY0(double x, double z) { return fb != null ? fb.getValue(x, 0.0, z) : (p1.sampleY0(x, z) + p2.sampleY0(x * IF, z * IF)) * fac; }
        public double sample(double x, double y, double z) { return fb != null ? fb.getValue(x, y, z) : (p1.sample3(x, y, z) + p2.sample3(x * IF, y * IF, z * IF)) * fac; }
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
        EXPLAINED.set(false);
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
                /* Keyed by equals, like NoiseChunk's own wrap cache, so equal subtrees stay shared. */
                Map<DensityFunction, DensityFunction> compMemo = new HashMap<>(512);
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
                if (WARN_COUNT.getAndIncrement() < 8) {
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
    public static double evalWeirdRarity(int k, double v) {
        if (k == 1) return v < -0.5 ? 0.75 : (v < 0.0 ? 1.0 : (v < 0.5 ? 1.5 : 2.0));
        return v < -0.75 ? 0.5 : (v < -0.5 ? 0.75 : (v < 0.5 ? 1.0 : (v < 0.75 ? 2.0 : 3.0)));
    }
    public interface ColumnCompiledDf extends DensityFunction {
        boolean concorde$canColumn();
        void concorde$evalColumn(double[] out, int lo, int hi, int bx, int yLo, int cellH, int bz);
    }
    public static final class MutCtx implements DensityFunction.FunctionContext {
        public int x, y, z;
        @Override public int blockX() { return x; }
        @Override public int blockY() { return y; }
        @Override public int blockZ() { return z; }
    }
    public static final class RegSlab {
        public double[] r = new double[128]; public int[] st = new int[32]; public int g = 1;
        public final MutCtx ctx = new MutCtx(); SlabFrame owner;
        void ensure(int nr, int ns) {
            if (r.length < nr) r = new double[Math.max(nr, r.length << 1)];
            if (st.length < ns) st = new int[Math.max(ns, st.length << 1)];
        }
        public void release() { owner.depth--; }
    }
            static final class SlabFrame {
        int depth; RegSlab[] pool = new RegSlab[32];
        RegSlab get(int nr, int ns) {
            int d = depth++; if (d >= pool.length) pool = Arrays.copyOf(pool, Math.max(d + 1, pool.length << 1));
            RegSlab x = pool[d]; if (x == null) { x = new RegSlab(); x.owner = this; pool[d] = x; }
            x.ensure(nr, ns); if (++x.g == 0) { Arrays.fill(x.st, 0); x.g = 1; }
            return x;
        }
    }
    private static final ThreadLocal<SlabFrame> TL_SLAB = ThreadLocal.withInitial(SlabFrame::new);
    public static RegSlab acquireSlab(int nr, int ns) { return TL_SLAB.get().get(nr, ns); }
    public static int bumpGen(RegSlab s) { if (++s.g == 0) { Arrays.fill(s.st, 0); s.g = 1; } return s.g; }

    public static final class FlatSpline {
        public final int coordReg; public final float[] locs, derivs, leafVals;
        public final FlatSpline[] children; public final int[] childIdx;
        FlatSpline(int cr, float[] l, float[] d, float[] lv, FlatSpline[] ch, int[] ci) {
            coordReg = cr; locs = l; derivs = d; leafVals = lv; children = ch; childIdx = ci;
        }
        public float eval(double[] r) {
            float c = (float) r[coordReg]; float[] l = locs; int n = l.length, last = n - 1, idx;
            if (Float.isNaN(c)) idx = last;
            else if (n <= 8) { int i = 0; while (i < n && c >= l[i]) i++; idx = i - 1; }
            else { int lo = 0, hi = n; while (hi > lo) { int m = lo + ((hi - lo) >>> 1); if (c < l[m]) hi = m; else lo = m + 1; } idx = lo - 1; }
            if (idx < 0) { float v = childIdx[0] >= 0 ? children[childIdx[0]].eval(r) : leafVals[0], d = derivs[0]; return d == 0.0F ? v : v + d * (c - l[0]); }
            if (idx == last) { float v = childIdx[last] >= 0 ? children[childIdx[last]].eval(r) : leafVals[last], d = derivs[last]; return d == 0.0F ? v : v + d * (c - l[last]); }
            float x0 = l[idx], x1 = l[idx + 1], dx = x1 - x0;
            float v0 = childIdx[idx] >= 0 ? children[childIdx[idx]].eval(r) : leafVals[idx];
            if (dx == 0.0F) return v0;
            float v1 = childIdx[idx + 1] >= 0 ? children[childIdx[idx + 1]].eval(r) : leafVals[idx + 1];
            float t = (c - x0) / dx, a = derivs[idx] * dx - (v1 - v0), b = -derivs[idx + 1] * dx + (v1 - v0);
            return Mth.lerp(t, v0, v1) + t * (1.0F - t) * Mth.lerp(t, a, b);
        }
    }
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
        if (out != self && out instanceof BaseCompiledDf next && self instanceof BaseCompiledDf previous) {
            next.flatLazy = previous.flatLazy;
            next.depIndex = previous.depIndex;
        }
        return visitor.apply(out);
    }

    public abstract static class BaseCompiledDf implements ColumnCompiledDf, CompiledDfHandle {
        protected final DensityFunction template; protected final DensityFunction[] deps, flats;
        protected final FastNoiseSampler[] noises; protected final FlatSpline[] splines;
        protected final boolean colSafe, hasLazy; protected final int nr, ns;
        protected BaseCompiledDf(DensityFunction t,DensityFunction[] d,FastNoiseSampler[] n,FlatSpline[] sp,DensityFunction[] f,boolean cs,int nr,int ns,boolean hl){template=t;deps=d;noises=n;splines=sp;flats=f;colSafe=cs;this.nr=nr;this.ns=ns;hasLazy=hl;}
        protected abstract void eval2D(DensityFunction.FunctionContext ctx,int bx,int by,int bz,double[] r,int[] st,int g);
        protected abstract double eval3D(DensityFunction.FunctionContext ctx,int bx,int by,int bz,double[] r,int[] st,int g);
        @Override public final double compute(FunctionContext ctx){RegSlab sl=acquireSlab(nr,ns);try{int x=ctx.blockX(),y=ctx.blockY(),z=ctx.blockZ();eval2D(ctx,x,y,z,sl.r,sl.st,sl.g);return eval3D(ctx,x,y,z,sl.r,sl.st,sl.g);}finally{sl.release();}}
        @Override public final void concorde$evalColumn(double[] out,int lo,int hi,int bx,int yLo,int cellH,int bz){RegSlab sl=acquireSlab(nr,ns);try{MutCtx mc=sl.ctx;mc.x=bx;mc.y=0;mc.z=bz;eval2D(mc,bx,0,bz,sl.r,sl.st,sl.g);for(int i=lo;i<=hi;i++){int by=yLo+(i-lo)*cellH;mc.y=by;out[i]=eval3D(mc,bx,by,bz,sl.r,sl.st,hasLazy?bumpGen(sl):sl.g);}}finally{sl.release();}}
        /* Lazy slots of height-independent nodes; their values survive a step up the column. */
        int[] flatLazy=new int[0];
        /* Template node -> index in deps of the function that evaluates it. Keyed by
           identity and built once, so chunks never hash whole function trees. */
        Map<DensityFunction,Integer> depIndex=Collections.emptyMap();
        DensityFunction concorde$template(){return template;}
        Map<DensityFunction,Integer> concorde$depIndex(){return depIndex;}
        /* Column walk with the caller's own context: the 2D part runs once, then one
           column$next per height. Same operations as compute(), so same results. */
        public final RegSlab column$begin(FunctionContext ctx){RegSlab sl=acquireSlab(nr,ns);boolean ok=false;try{eval2D(ctx,ctx.blockX(),ctx.blockY(),ctx.blockZ(),sl.r,sl.st,sl.g);ok=true;return sl;}finally{if(!ok)sl.release();}}
        public final double column$next(RegSlab sl,FunctionContext ctx){
            int g=sl.g;
            if(hasLazy){int previous=g;g=bumpGen(sl);for(int slot:flatLazy)if(sl.st[slot]==previous)sl.st[slot]=g;}
            return eval3D(ctx,ctx.blockX(),ctx.blockY(),ctx.blockZ(),sl.r,sl.st,g);
        }
        @Override public DensityFunction[] concorde$deps(){return deps;}
        @Override public void fillArray(double[] a,ContextProvider cp){cp.fillAllDirectly(a,this);}
        @Override public DensityFunction mapAll(Visitor v){return compiledMapAll(this,v);}
        @Override public double minValue(){return template.minValue();}
        @Override public double maxValue(){return template.maxValue();}
        @Override public net.minecraft.util.KeyDispatchDataCodec<? extends DensityFunction> codec(){return template.codec();}
        @Override public boolean concorde$canColumn(){return colSafe;}
        /* NoiseChunk shares one cache between equal functions. Compiled copies of the
           same function over equal inputs must compare equal or every use gets its own. */
        @Override public final boolean equals(Object o){
            if(o==this)return true;
            if(o==null||o.getClass()!=getClass())return false;
            BaseCompiledDf other=(BaseCompiledDf)o;
            return template==other.template&&Arrays.equals(deps,other.deps)&&Arrays.equals(flats,other.flats);
        }
        @Override public final int hashCode(){return 31*System.identityHashCode(template)+Arrays.hashCode(deps);}
    }
    private static final class DfCompiler implements Opcodes {
        static final int MAX_NODES=160,SEG_SIZE=20,DX=1,DY=2,DZ=4,DDEP=8;
        static final int O_CONST=0,O_YGR=1,O_CLM=2,O_MAP=3,O_MA=4,O_AP2=5,O_RNG=6,O_NOI=7,O_SHN=8,O_SA=9,O_SB=10,O_SH=11,O_WRD=12,O_SPL=13,O_DEP=14,O_FLT=15;
        static final String PKG="com/folios/folioschunkconcorde",C4=PKG+"/FoliosChunkConcorde4",BASE=C4+"$BaseCompiledDf";
        static final String DF="net/minecraft/world/level/levelgen/DensityFunction",DFD="L"+DF+";",CTX=DF+"$FunctionContext",CTXD="L"+CTX+";";
        static final String SPC=DF+"$SinglePointContext",SMP=C4+"$FastNoiseSampler",SMPD="L"+SMP+";",SPL=C4+"$FlatSpline",SPLD="L"+SPL+";";
        static final String SLB=C4+"$RegSlab",SLBD="L"+SLB+";",MUT=C4+"$MutCtx",MUTD="L"+MUT+";";
        static final AtomicInteger SEQ = new AtomicInteger(1);
        static final class Ir{final int id,op;int aux,mask,li=-1,c0=-1,c1=-1,c2=-1;double k0,k1;boolean uncond,lazy,inReach;int[]ex;Ir(int i,int o){id=i;op=o;}}
        static final class Build{
            final List<Ir> nodes=new ArrayList<>(32); final Map<DensityFunction,Ir> memo=new HashMap<>(32);
            final List<DensityFunction> deps=new ArrayList<>(8),flats=new ArrayList<>(4); final Map<DensityFunction,Integer> depI=new HashMap<>(8);
            final List<FastNoiseSampler> noises=new ArrayList<>(8); final IdentityHashMap<NormalNoise,Integer> noiI=new IdentityHashMap<>(8);
            final List<FlatSpline> splines=new ArrayList<>(4); final IdentityHashMap<NormalNoise,FastNoiseSampler> nc;
            final Set<DensityFunction> pure; final Map<DensityFunction,DensityFunction> cm; final int[] cc; final int bd; boolean colSafe=true; DensityFunction self;
            Build(Set<DensityFunction> p,Map<DensityFunction,DensityFunction> cm,IdentityHashMap<NormalNoise,FastNoiseSampler> nc,int[] cc,int bd){pure=p;this.cm=cm;this.nc=nc;this.cc=cc;this.bd=bd;}
            Ir mk(int op){Ir n=new Ir(nodes.size(),op);nodes.add(n);return n;}
            int addN(NormalNoise nn){Integer k=noiI.get(nn);if(k!=null)return k;int i=noises.size();noiI.put(nn,i);noises.add(nc.computeIfAbsent(nn,FastNoiseSampler::of));return i;}
            static int depMask(DensityFunction d){return heightFree(d,0)?(DX|DZ):(DDEP|7);}
            /* True only for shapes vanilla itself treats as independent of blockY. */
            static boolean heightFree(DensityFunction d,int depth){
                if(d instanceof BaseCompiledDf compiled)return heightFree(compiled.template,depth+1);
                if(d==null||depth>48||!d.getClass().getName().startsWith("net.minecraft."))return false;
                RecordInfo ri=RECORD_INFO.get(d.getClass());if(ri==null)return false;
                try{
                    Object[] v=new Object[ri.accessors.length];for(int i=0;i<v.length;i++)v[i]=ri.accessors[i].invoke(d);
                    switch(d.getClass().getSimpleName()){
                        case"Constant","ShiftA","ShiftB","BlendAlpha","BlendOffset"->{return true;}
                        case"Marker"->{
                            for(Object o:v)if(o instanceof Enum<?> e){String t=e.name().toUpperCase(Locale.ROOT).replace("_","");
                                /* FlatCache always samples at y=0. Cache2D only remembers by x and z, so its input decides. */
                                if(t.equals("FLATCACHE"))return true;
                                if(!t.equals("CACHEONCE")&&!t.equals("CACHE2D"))return false;}
                            for(Object o:v)if(o instanceof DensityFunction w)return heightFree(w,depth+1);
                            return false;
                        }
                        case"HolderHolder"->{return v[0] instanceof Holder<?> h&&h.isBound()&&h.value() instanceof DensityFunction c&&heightFree(c,depth+1);}
                        case"Noise"->{return ((Number)v[2]).doubleValue()==0.0;}
                        case"ShiftedNoise"->{return ((Number)v[4]).doubleValue()==0.0&&heightFree((DensityFunction)v[0],depth+1)&&heightFree((DensityFunction)v[1],depth+1)&&heightFree((DensityFunction)v[2],depth+1);}
                        case"Clamp","Mapped","MulOrAdd","Ap2","RangeChoice"->{for(Object o:v)if(o instanceof DensityFunction c&&!heightFree(c,depth+1))return false;return true;}
                        case"Spline"->{return heightFreeSpline(v[0],depth+1);}
                        default->{return false;}
                    }
                }catch(Throwable t){return false;}
            }
            static boolean heightFreeSpline(Object spline,int depth)throws Exception{
                if(spline==null||depth>48)return false;
                RecordInfo ri=RECORD_INFO.get(spline.getClass());if(ri==null)return false;
                String kind=spline.getClass().getSimpleName();
                if(kind.equals("Constant"))return true;
                if(!kind.equals("Multipoint"))return false;
                for(int i=0;i<ri.accessors.length;i++){
                    Class<?> type=ri.components[i].getType();
                    if(type.isPrimitive()||type.isArray())continue;
                    Object value=ri.accessors[i].invoke(spline);
                    if(value instanceof List<?> children){for(Object child:children)if(!heightFreeSpline(child,depth+1))return false;continue;}
                    RecordInfo coord=RECORD_INFO.get(value.getClass());
                    if(coord==null||coord.accessors.length!=1)return false;
                    if(!(coord.accessors[0].invoke(value) instanceof Holder<?> h&&h.isBound()&&h.value() instanceof DensityFunction c&&heightFree(c,depth+1)))return false;
                }
                return true;
            }
            boolean isInterpMarker(DensityFunction d){if(!d.getClass().getSimpleName().equals("Marker"))return false;RecordInfo r=RECORD_INFO.get(d.getClass());if(r==null)return true;try{for(int i=0;i<r.accessors.length;i++){Object v=r.accessors[i].invoke(d);if(v instanceof Enum<?>e)return e.name().equalsIgnoreCase("Interpolated");}}catch(Throwable ignored){}return true;}
            Ir dep(DensityFunction d){if(isInterpMarker(d))colSafe=false;Integer k=depI.get(d);if(k!=null){Ir n=mk(O_DEP);n.aux=k;n.mask=depMask(d);return n;}/* A root that cannot be lowered is its own dependency; recursing on it
               would only burn the depth budget and leave its children uncompiled. */
            int idx=deps.size();deps.add(d==self?d:compileRoot(d,pure,cm,nc,cc,bd+1));depI.put(d,idx);Ir n=mk(O_DEP);n.aux=idx;n.mask=depMask(d);return n;}
            /* Off on purpose. A flat spline evaluates every coordinate it can reach up
               front, while vanilla only evaluates the branch it takes; turning this on
               cost Terralith+Tectonic about a quarter of its throughput. */
            static final boolean FLATTEN_SPLINES=false;
            FlatSpline lowerSp(Object o,List<Integer> used,int depth){
                if(!FLATTEN_SPLINES||o==null||depth>24||!o.getClass().getName().startsWith("net.minecraft."))return null;
                RecordInfo ri=RECORD_INFO.get(o.getClass());if(ri==null||!o.getClass().getSimpleName().equals("Multipoint"))return null;
                try{
                    float[]locs=null,der=null;List<?>vals=null;Object coord=null;
                    for(int i=0;i<ri.components.length;i++){Class<?>ct=ri.components[i].getType();Object v=ri.accessors[i].invoke(o);if(ct==float[].class){if(locs==null)locs=(float[])v;else der=(float[])v;}else if(List.class.isAssignableFrom(ct))vals=(List<?>)v;else coord=v;}
                    if(locs==null||der==null||vals==null||coord==null||locs.length==0||locs.length!=der.length||locs.length!=vals.size())return null;
                    RecordInfo ci=RECORD_INFO.get(coord.getClass());if(ci==null||ci.accessors.length!=1)return null;
                    if(!(ci.accessors[0].invoke(coord) instanceof Holder<?>h)||!h.isBound()||!(h.value() instanceof DensityFunction cdf))return null;
                    Ir cn=lower(cdf,depth+1);if(cn==null)return null;if(!used.contains(cn.id))used.add(cn.id);
                    int n=locs.length;float[]lv=new float[n];int[]chI=new int[n];List<FlatSpline>chL=new ArrayList<>();
                    for(int i=0;i<n;i++){
                        Object e=vals.get(i);
                        if(e!=null&&e.getClass().getSimpleName().equals("Constant")&&e.getClass().getName().startsWith("net.minecraft.")){RecordInfo ei=RECORD_INFO.get(e.getClass());if(ei==null||ei.accessors.length!=1)return null;lv[i]=((Number)ei.accessors[0].invoke(e)).floatValue();chI[i]=-1;}
                        else{FlatSpline sub=lowerSp(e,used,depth+1);if(sub==null)return null;chI[i]=chL.size();chL.add(sub);}
                    }
                    return new FlatSpline(cn.id,locs,der,lv,chL.toArray(new FlatSpline[0]),chI);
                }catch(Throwable t){return null;}
            }
            Ir lower(DensityFunction df,int d){
                if(df==null)return null;Ir hit=memo.get(df);if(hit!=null)return hit;
                if(d>64||nodes.size()>=MAX_NODES||!df.getClass().getName().startsWith("net.minecraft."))return dep(df);
                RecordInfo ri=RECORD_INFO.get(df.getClass());if(ri==null)return dep(df);
                String sn=df.getClass().getSimpleName();Ir out=null;
                try{switch(sn){
                    case"Constant"->{out=mk(O_CONST);out.k0=((Number)ri.accessors[0].invoke(df)).doubleValue();}
                    case"HolderHolder"->out=(ri.accessors[0].invoke(df) instanceof Holder<?>h&&h.isBound()&&h.value() instanceof DensityFunction ch)?lower(ch,d+1):dep(df);
                                                            case "Marker" -> {
                        String mt = null; DensityFunction w = null;
                        for (int i = 0; i < ri.accessors.length; i++) {
                            Object v = ri.accessors[i].invoke(df);
                            if (v instanceof Enum<?> e) mt = e.name().toUpperCase(Locale.ROOT);
                            else if (v instanceof DensityFunction wd) w = wd;
                        }
                        if (mt == null || w == null) out = dep(df);
                        else if (mt.equals("CACHEONCE") || mt.equals("CACHE_ONCE") || mt.equals("CACHEALLINCELL") || mt.equals("CACHE_ALL_IN_CELL")) out = lower(w, d + 1);
                        else out = dep(df);
                    }
                    case"YClampedGradient"->{
                        int fy=((Number)ri.accessors[0].invoke(df)).intValue(),ty=((Number)ri.accessors[1].invoke(df)).intValue();
                        double fv=((Number)ri.accessors[2].invoke(df)).doubleValue(),tv=((Number)ri.accessors[3].invoke(df)).doubleValue();
                        if(fv==tv||fy==ty){out=mk(O_CONST);out.k0=fv;}else{out=mk(O_YGR);out.aux=fy;out.c0=ty;out.k0=fv;out.k1=tv;out.mask=DY;}
                    }
                    case"Clamp"->{Ir a=lower((DensityFunction)ri.accessors[0].invoke(df),d+1);out=mk(O_CLM);out.c0=a.id;out.k0=((Number)ri.accessors[1].invoke(df)).doubleValue();out.k1=((Number)ri.accessors[2].invoke(df)).doubleValue();out.mask=a.mask;}
                    case"Mapped"->{int m=switch(String.valueOf(ri.accessors[0].invoke(df))){case"ABS"->1;case"SQUARE"->2;case"CUBE"->3;case"HALF_NEGATIVE"->4;case"QUARTER_NEGATIVE"->5;case"SQUEEZE"->6;default->-1;};if(m<0)out=dep(df);else{Ir a=lower((DensityFunction)ri.accessors[1].invoke(df),d+1);out=mk(O_MAP);out.aux=m;out.c0=a.id;out.mask=a.mask;}}
                    case"MulOrAdd"->{String t=String.valueOf(ri.accessors[0].invoke(df));Ir a=lower((DensityFunction)ri.accessors[1].invoke(df),d+1);out=mk(O_MA);out.aux=t.equals("ADD")?0:1;out.c0=a.id;out.k0=((Number)ri.accessors[4].invoke(df)).doubleValue();out.mask=a.mask;}
                    case"Ap2"->{int ak=switch(String.valueOf(ri.accessors[0].invoke(df))){case"ADD"->0;case"MUL"->1;case"MIN"->2;case"MAX"->3;default->-1;};/* Compiled min/max compute both sides; vanilla skips b when a is outside b's declared range, which only matches if that range is right. */if(ak<0||(ak>=2&&!CellAirBounds.boundsTrusted(ri.accessors[2].invoke(df),new IdentityHashMap<>(),0)))out=dep(df);else{Ir a=lower((DensityFunction)ri.accessors[1].invoke(df),d+1),b=lower((DensityFunction)ri.accessors[2].invoke(df),d+1);out=mk(O_AP2);out.aux=ak;out.c0=a.id;out.c1=b.id;out.mask=a.mask|b.mask;}}
                    case"RangeChoice"->{Ir a=lower((DensityFunction)ri.accessors[0].invoke(df),d+1),b=lower((DensityFunction)ri.accessors[3].invoke(df),d+1),c=lower((DensityFunction)ri.accessors[4].invoke(df),d+1);out=mk(O_RNG);out.c0=a.id;out.c1=b.id;out.c2=c.id;out.k0=((Number)ri.accessors[1].invoke(df)).doubleValue();out.k1=((Number)ri.accessors[2].invoke(df)).doubleValue();out.mask=a.mask|b.mask|c.mask;}
                    case"Noise"->{DensityFunction.NoiseHolder nh=(DensityFunction.NoiseHolder)ri.accessors[0].invoke(df);if(nh.noise()==null)out=dep(df);else{out=mk(O_NOI);out.aux=addN(nh.noise());out.k0=((Number)ri.accessors[1].invoke(df)).doubleValue();out.k1=((Number)ri.accessors[2].invoke(df)).doubleValue();out.mask=out.k1==0.0?(DX|DZ):(DX|DY|DZ);}}
                    case"ShiftedNoise"->{DensityFunction.NoiseHolder nh=(DensityFunction.NoiseHolder)ri.accessors[5].invoke(df);if(nh.noise()==null)out=dep(df);else{Ir sx=lower((DensityFunction)ri.accessors[0].invoke(df),d+1),sy=lower((DensityFunction)ri.accessors[1].invoke(df),d+1),sz=lower((DensityFunction)ri.accessors[2].invoke(df),d+1);out=mk(O_SHN);out.aux=addN(nh.noise());out.c0=sx.id;out.c1=sy.id;out.c2=sz.id;out.k0=((Number)ri.accessors[3].invoke(df)).doubleValue();out.k1=((Number)ri.accessors[4].invoke(df)).doubleValue();out.mask=sx.mask|sy.mask|sz.mask|(out.k1==0.0?(DX|DZ):(DX|DY|DZ));}}
                    case"ShiftA","ShiftB","Shift"->{DensityFunction.NoiseHolder nh=(DensityFunction.NoiseHolder)ri.accessors[0].invoke(df);out=nh.noise()==null?dep(df):mk(sn.equals("ShiftA")?O_SA:(sn.equals("ShiftB")?O_SB:O_SH));if(out.op!=O_DEP){out.aux=addN(nh.noise());out.mask=sn.equals("Shift")?(DX|DY|DZ):(DX|DZ);}}
                    case"WeirdScaledSampler"->{int wk=-1;DensityFunction wi=null;DensityFunction.NoiseHolder nh=null;for(int i=0;i<ri.components.length;i++){Class<?>ct=ri.components[i].getType();Object v=ri.accessors[i].invoke(df);if(DensityFunction.class.isAssignableFrom(ct))wi=(DensityFunction)v;else if(ct==DensityFunction.NoiseHolder.class)nh=(DensityFunction.NoiseHolder)v;else if(ct.isEnum()){String e=String.valueOf(v);wk=e.equals("TYPE1")?1:(e.equals("TYPE2")?2:-1);}}if(wk<0||wi==null||nh==null||nh.noise()==null)out=dep(df);else{Ir a=lower(wi,d+1);out=mk(O_WRD);out.aux=addN(nh.noise());out.c0=a.id;out.k0=wk;out.mask=DX|DY|DZ|a.mask;}}
                    case"Spline"->{List<Integer>used=new ArrayList<>(4);Object sp=ri.accessors[0].invoke(df);if(sp!=null&&sp.getClass().getSimpleName().equals("Constant")&&sp.getClass().getName().startsWith("net.minecraft.")){RecordInfo ei=RECORD_INFO.get(sp.getClass());out=mk(O_CONST);out.k0=((Number)ei.accessors[0].invoke(sp)).floatValue();}else{FlatSpline fs=lowerSp(sp,used,d+1);if(fs==null)out=dep(df);else{out=mk(O_SPL);out.aux=splines.size();splines.add(fs);out.ex=new int[used.size()];int m=0;for(int z=0;z<used.size();z++){int u=used.get(z);out.ex[z]=u;m|=nodes.get(u).mask;}out.mask=m;}}}
                    default->out=dep(df);
                }}catch(Throwable t){out=dep(df);}
                if(out==null)out=dep(df);memo.put(df,out);return out;
            }
        }
        @SuppressWarnings({"unchecked","rawtypes"})
        static <C,I extends ToFloatFunction<C>> CubicSpline<C,I> compSpKids(CubicSpline<C,I> cs,Set<DensityFunction> pure,Map<DensityFunction,DensityFunction> memo,IdentityHashMap<NormalNoise,FastNoiseSampler> nc,int[] cc,int d){
            return cs.mapAll((CubicSpline.CoordinateVisitor<I>) coord -> {
                RecordInfo ci=RECORD_INFO.get(coord.getClass()); if(ci==null||ci.ctor==null||ci.accessors.length!=1)return coord;
                try{Object rh=ci.accessors[0].invoke(coord);if(rh instanceof Holder<?>h&&h.isBound()&&h.value() instanceof DensityFunction ch){DensityFunction c=compileRoot(ch,pure,memo,nc,cc,d+1);if(c!=ch&&h.kind()==Holder.Kind.DIRECT)return(I)ci.ctor.newInstance(Holder.direct(c));}}catch(Throwable ignored){}
                return coord;
            });
        }
        @SuppressWarnings({"unchecked","rawtypes"})
        static DensityFunction compileKids(DensityFunction node,Set<DensityFunction> pure,Map<DensityFunction,DensityFunction> memo,IdentityHashMap<NormalNoise,FastNoiseSampler> nc,int[] cc,int d){
            if(node==null||d>MAX_DAG_DEPTH)return node; Class<?>cls=node.getClass(); String fqn=cls.getName();
            if(fqn.startsWith("net.minecraft.")&&cls.getSimpleName().equals("Spline")){
                RecordInfo ri=RECORD_INFO.get(cls); if(ri==null||ri.ctor==null)return node;
                try{CubicSpline<?,?>cs=(CubicSpline<?,?>)ri.accessors[0].invoke(node),rc=compSpKids((CubicSpline)cs,pure,memo,nc,cc,d);if(rc!=cs)return(DensityFunction)ri.ctor.newInstance(rc);}catch(Throwable ignored){} return node;
            }
            RecordInfo ri=RECORD_INFO.get(cls); if(ri==null||ri.ctor==null)return node;
            boolean isHH=fqn.equals("net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder"),chg=false; Object[]args=new Object[ri.accessors.length];
            for(int i=0;i<ri.accessors.length;i++){try{Object v=ri.accessors[i].invoke(node);
                if(v instanceof DensityFunction ch){DensityFunction c=compileRoot(ch,pure,memo,nc,cc,d+1);if(c!=ch)chg=true;args[i]=c;}
                else if(v instanceof Holder<?>h&&h.isBound()&&h.value() instanceof DensityFunction ch){DensityFunction c=compileRoot(ch,pure,memo,nc,cc,d+1);if(c!=ch&&(isHH||h.kind()==Holder.Kind.DIRECT)){chg=true;args[i]=Holder.direct(c);}else args[i]=v;}
                else args[i]=v;
            }catch(Throwable ignored){return node;}}
            if(chg)try{return(DensityFunction)ri.ctor.newInstance(args);}catch(Throwable ignored){}
            return node;
        }
        static DensityFunction compileRoot(DensityFunction node,Set<DensityFunction>pure,Map<DensityFunction,DensityFunction>memo,IdentityHashMap<NormalNoise,FastNoiseSampler>nc,int[]cc,int depth){
            if(node==null||depth>MAX_DAG_DEPTH)return node;DensityFunction hit=memo.get(node);if(hit!=null)return hit;
            Build b=new Build(pure,memo,nc,cc,depth);b.self=node;Ir root=b.lower(node,0);
            int useful=0; for(Ir n:b.nodes)if(n.op!=O_CONST&&n.op!=O_DEP)useful++;
            if(root==null||(b.noises.isEmpty()&&b.splines.isEmpty()&&useful<6)){DensityFunction ck=compileKids(node,pure,memo,nc,cc,depth);memo.put(node,ck);if(ck!=node)memo.put(ck,ck);return ck;}
            markUncond(b.nodes,root,new boolean[b.nodes.size()]);markReach(b.nodes,root,new boolean[b.nodes.size()]);
            int lc=0;List<Ir>u2=new ArrayList<>(),u3=new ArrayList<>(),lzs=new ArrayList<>();
            for(Ir n:b.nodes){if(!n.inReach||n.op==O_CONST)continue;if(n.uncond){if((n.mask&(DY|DDEP))==0)u2.add(n);else u3.add(n);}else{n.lazy=true;n.li=lc++;lzs.add(n);}}
            try{
                DensityFunction comp=emit(node,b,root,u2,u3,lzs,lc);
                ((BaseCompiledDf)comp).flatLazy=lzs.stream().filter(n->(n.mask&(DY|DDEP))==0).mapToInt(n->n.li).toArray();
                IdentityHashMap<DensityFunction,Integer>index=new IdentityHashMap<>();indexDeps(node,b.depI,index,Collections.newSetFromMap(new IdentityHashMap<>()),0);((BaseCompiledDf)comp).depIndex=index;
                if(!verify(node,comp,b.colSafe)){if(WARN_COUNT.getAndIncrement()<8)FoliosChunkConcorde1.LOG.warn("[Concorde v2] DF self-test failed for {}, using AST.",node.getClass().getSimpleName());DensityFunction ck=compileKids(node,pure,memo,nc,cc,depth);memo.put(node,ck);return ck;}
                if(b.deps.isEmpty()&&b.flats.isEmpty())pure.add(comp);cc[0]++;memo.put(node,comp);memo.put(comp,comp);return comp;
            }catch(Throwable t){if(WARN_COUNT.getAndIncrement()<8)FoliosChunkConcorde1.LOG.warn("[Concorde v3] DF emit fallback for {}:",node.getClass().getSimpleName(),t);memo.put(node,node);return node;}
        }
        static void indexDeps(DensityFunction node,Map<DensityFunction,Integer>deps,Map<DensityFunction,Integer>index,Set<DensityFunction>seen,int depth){
            if(node==null||depth>64||!seen.add(node))return;
            Integer k=depth==0?null:deps.get(node);if(k!=null){index.put(node,k);return;}
            RecordInfo ri=RECORD_INFO.get(node.getClass());if(ri==null)return;
            try{for(int i=0;i<ri.accessors.length;i++){Object v=ri.accessors[i].invoke(node);if(v instanceof Holder<?>h&&h.isBound())v=h.value();if(v instanceof DensityFunction child)indexDeps(child,deps,index,seen,depth+1);}}catch(Throwable ignored){}
        }
        static void markUncond(List<Ir>all,Ir n,boolean[]v){if(n==null||v[n.id])return;v[n.id]=true;n.uncond=true;switch(n.op){case O_CLM,O_MAP,O_MA,O_WRD,O_RNG->markUncond(all,all.get(n.c0),v);case O_AP2->{markUncond(all,all.get(n.c0),v);if(n.aux!=1)markUncond(all,all.get(n.c1),v);}case O_SHN->{markUncond(all,all.get(n.c0),v);markUncond(all,all.get(n.c1),v);markUncond(all,all.get(n.c2),v);}case O_SPL->{for(int u:n.ex)markUncond(all,all.get(u),v);}}}
        static void markReach(List<Ir>all,Ir n,boolean[]v){if(n==null||v[n.id])return;v[n.id]=true;n.inReach=true;switch(n.op){case O_CLM,O_MAP,O_MA,O_WRD->markReach(all,all.get(n.c0),v);case O_AP2->{markReach(all,all.get(n.c0),v);markReach(all,all.get(n.c1),v);}case O_RNG,O_SHN->{markReach(all,all.get(n.c0),v);markReach(all,all.get(n.c1),v);markReach(all,all.get(n.c2),v);}case O_SPL->{for(int u:n.ex)markReach(all,all.get(u),v);}}}
        static boolean verify(DensityFunction van,DensityFunction cmp,boolean colSafe){
            long seed=0x9E3779B97F4A7C15L;
            for(int i=0;i<256;i++){
                int x=i<4?(i==0?0:(i==1?15:(i==2?-16:15000))):(int)((seed=FoliosChunkConcorde1.mix64(seed+i))%20000),y=i<4?(i*64-64):((int)((seed=FoliosChunkConcorde1.mix64(seed))&383)-64),z=i<4?(i==0?0:-15000):(int)((seed=FoliosChunkConcorde1.mix64(seed))%20000);
                var ctx=new DensityFunction.SinglePointContext(x,y,z);double a=van.compute(ctx),b=cmp.compute(ctx);
                if(Double.isNaN(a)!=Double.isNaN(b)||(!Double.isNaN(a)&&Math.abs(a-b)>1e-9*Math.max(1.0,Math.abs(a))))return false;
            }
            if(colSafe&&cmp instanceof ColumnCompiledDf col){
                double[]out=new double[16];col.concorde$evalColumn(out,0,15,-64,-64,8,128);
                for(int i=0;i<16;i++){double a=van.compute(new DensityFunction.SinglePointContext(-64,-64+i*8,128));if(Double.isNaN(a)!=Double.isNaN(out[i])||(!Double.isNaN(a)&&Math.abs(a-out[i])>1e-9*Math.max(1.0,Math.abs(a))))return false;}
            }
            if(cmp instanceof BaseCompiledDf walked){
                for(int column=0;column<4;column++){
                    MutCtx at=new MutCtx();at.x=column*37-64;at.z=128-column*53;at.y=-64;
                    RegSlab slab=walked.column$begin(at);
                    try{for(int i=0;i<24;i++){at.y=-64+i*13;double a=van.compute(new DensityFunction.SinglePointContext(at.x,at.y,at.z)),b=walked.column$next(slab,at);
                        if(Double.isNaN(a)!=Double.isNaN(b)||(!Double.isNaN(a)&&Math.abs(a-b)>1e-9*Math.max(1.0,Math.abs(a))))return false;}}
                    finally{slab.release();}
                }
            }
            return true;
        }
        static DensityFunction emit(DensityFunction rootDf,Build b,Ir root,List<Ir>u2,List<Ir>u3,List<Ir>lzs,int lc)throws Throwable{
            String cn=PKG+"/ConcordeDf$"+SEQ.getAndIncrement(),sSig="("+CTXD+"III[D[II)V",lSig="("+CTXD+"III[D[II)D",iSig="("+DFD+"["+DFD+"["+SMPD+"["+SPLD+"["+DFD+"ZIIZ)V";
            ClassWriter cw=new ClassWriter(ClassWriter.COMPUTE_FRAMES|ClassWriter.COMPUTE_MAXS){@Override protected String getCommonSuperClass(String t1,String t2){try{ClassLoader cl=FoliosChunkConcorde4.class.getClassLoader();Class<?>c=Class.forName(t1.replace('/','.'),false,cl),d=Class.forName(t2.replace('/','.'),false,cl);if(c.isAssignableFrom(d))return t1;if(d.isAssignableFrom(c))return t2;if(c.isInterface()||d.isInterface())return"java/lang/Object";do{c=c.getSuperclass();}while(c!=null&&!c.isAssignableFrom(d));return c==null?"java/lang/Object":c.getName().replace('.','/');}catch(Throwable ig){return"java/lang/Object";}}};
            cw.visit(V21,ACC_PUBLIC|ACC_FINAL|ACC_SUPER,cn,null,BASE,null);
            MethodVisitor mv=cw.visitMethod(ACC_PUBLIC,"<init>",iSig,null,null);mv.visitCode();mv.visitVarInsn(ALOAD,0);for(int i=1;i<=9;i++)mv.visitVarInsn(i>=6?ILOAD:ALOAD,i);mv.visitMethodInsn(INVOKESPECIAL,BASE,"<init>",iSig,false);mv.visitInsn(RETURN);mv.visitMaxs(0,0);mv.visitEnd();
            mv=cw.visitMethod(ACC_PUBLIC,"concorde$withDeps","(["+DFD+")"+DFD,null,null);mv.visitCode();mv.visitTypeInsn(NEW,cn);mv.visitInsn(DUP);
            mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"template",DFD);mv.visitVarInsn(ALOAD,1);
            mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"noises","["+SMPD);mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"splines","["+SPLD);mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"flats","["+DFD);
            mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"colSafe","Z");mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"nr","I");mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"ns","I");mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"hasLazy","Z");
            mv.visitMethodInsn(INVOKESPECIAL,cn,"<init>",iSig,false);mv.visitInsn(ARETURN);mv.visitMaxs(0,0);mv.visitEnd();
            int n2=(u2.size()+SEG_SIZE-1)/SEG_SIZE,n3=(u3.size()+SEG_SIZE-1)/SEG_SIZE;
            for(int k=0;k<n2;k++)emitSeg(cw,cn,"s2_"+k,sSig,lSig,b.nodes,u2,k*SEG_SIZE,Math.min(u2.size(),(k+1)*SEG_SIZE));
            for(int k=0;k<n3;k++)emitSeg(cw,cn,"s3_"+k,sSig,lSig,b.nodes,u3,k*SEG_SIZE,Math.min(u3.size(),(k+1)*SEG_SIZE));
            for(Ir n:lzs){mv=cw.visitMethod(ACC_PRIVATE,"l_"+n.id,lSig,null,null);mv.visitCode();Label miss=new Label();mv.visitVarInsn(ALOAD,6);mv.visitLdcInsn(n.li);mv.visitInsn(IALOAD);mv.visitVarInsn(ILOAD,7);mv.visitJumpInsn(IF_ICMPNE,miss);mv.visitVarInsn(ALOAD,5);mv.visitLdcInsn(n.id);mv.visitInsn(DALOAD);mv.visitInsn(DRETURN);mv.visitLabel(miss);emitOp(mv,cn,lSig,b.nodes,n);mv.visitVarInsn(DSTORE,8);mv.visitVarInsn(ALOAD,5);mv.visitLdcInsn(n.id);mv.visitVarInsn(DLOAD,8);mv.visitInsn(DASTORE);mv.visitVarInsn(ALOAD,6);mv.visitLdcInsn(n.li);mv.visitVarInsn(ILOAD,7);mv.visitInsn(IASTORE);mv.visitVarInsn(DLOAD,8);mv.visitInsn(DRETURN);mv.visitMaxs(0,0);mv.visitEnd();}
            mv=cw.visitMethod(ACC_PROTECTED,"eval2D",sSig,null,null);mv.visitCode();
            for(int k=0;k<n2;k++){mv.visitVarInsn(ALOAD,0);mv.visitVarInsn(ALOAD,1);mv.visitVarInsn(ILOAD,2);mv.visitVarInsn(ILOAD,3);mv.visitVarInsn(ILOAD,4);mv.visitVarInsn(ALOAD,5);mv.visitVarInsn(ALOAD,6);mv.visitVarInsn(ILOAD,7);mv.visitMethodInsn(INVOKESPECIAL,cn,"s2_"+k,sSig,false);}
            mv.visitInsn(RETURN);mv.visitMaxs(0,0);mv.visitEnd();
            mv=cw.visitMethod(ACC_PROTECTED,"eval3D",lSig,null,null);mv.visitCode();
            if(root.op==O_CONST)mv.visitLdcInsn(root.k0);else{for(int k=0;k<n3;k++){mv.visitVarInsn(ALOAD,0);mv.visitVarInsn(ALOAD,1);mv.visitVarInsn(ILOAD,2);mv.visitVarInsn(ILOAD,3);mv.visitVarInsn(ILOAD,4);mv.visitVarInsn(ALOAD,5);mv.visitVarInsn(ALOAD,6);mv.visitVarInsn(ILOAD,7);mv.visitMethodInsn(INVOKESPECIAL,cn,"s3_"+k,sSig,false);}emitLd(mv,cn,lSig,b.nodes,root,1,5,6,7,2,3,4);}
            mv.visitInsn(DRETURN);mv.visitMaxs(0,0);mv.visitEnd();cw.visitEnd();
            Class<?>hc=MethodHandles.lookup().defineHiddenClass(cw.toByteArray(),true,MethodHandles.Lookup.ClassOption.NESTMATE).lookupClass();
            return(DensityFunction)hc.getDeclaredConstructor(DensityFunction.class,DensityFunction[].class,FastNoiseSampler[].class,FlatSpline[].class,DensityFunction[].class,boolean.class,int.class,int.class,boolean.class).newInstance(rootDf,b.deps.toArray(new DensityFunction[0]),b.noises.toArray(new FastNoiseSampler[0]),b.splines.toArray(new FlatSpline[0]),b.flats.toArray(new DensityFunction[0]),b.colSafe,b.nodes.size(),Math.max(1,lc),lc>0);
        }        static void emitSeg(ClassWriter cw,String cn,String mn,String sSig,String lSig,List<Ir>all,List<Ir>seg,int lo,int hi){
            MethodVisitor mv=cw.visitMethod(ACC_PRIVATE,mn,sSig,null,null);mv.visitCode();
            for(int i=lo;i<hi;i++){Ir n=seg.get(i);mv.visitVarInsn(ALOAD,5);mv.visitLdcInsn(n.id);emitOp(mv,cn,lSig,all,n);mv.visitInsn(DASTORE);}
            mv.visitInsn(RETURN);mv.visitMaxs(0,0);mv.visitEnd();
        }
        static void emitLd(MethodVisitor mv,String cn,String lSig,List<Ir>all,Ir n,int ctxS,int rS,int stS,int gS,int xS,int yS,int zS){
            if(n.op==O_CONST)mv.visitLdcInsn(n.k0);
            else if(n.lazy){mv.visitVarInsn(ALOAD,0);mv.visitVarInsn(ALOAD,ctxS);mv.visitVarInsn(ILOAD,xS);mv.visitVarInsn(ILOAD,yS);mv.visitVarInsn(ILOAD,zS);mv.visitVarInsn(ALOAD,rS);mv.visitVarInsn(ALOAD,stS);mv.visitVarInsn(ILOAD,gS);mv.visitMethodInsn(INVOKESPECIAL,cn,"l_"+n.id,lSig,false);}
            else{mv.visitVarInsn(ALOAD,rS);mv.visitLdcInsn(n.id);mv.visitInsn(DALOAD);}
        }
        static void emitOp(MethodVisitor mv,String cn,String lSig,List<Ir>all,Ir n){
            switch(n.op){
                case O_CONST->mv.visitLdcInsn(n.k0);
                case O_YGR->{mv.visitVarInsn(ILOAD,3);mv.visitInsn(I2D);mv.visitLdcInsn((double)n.aux);mv.visitLdcInsn((double)n.c0);mv.visitLdcInsn(n.k0);mv.visitLdcInsn(n.k1);mv.visitMethodInsn(INVOKESTATIC,"net/minecraft/util/Mth","clampedMap","(DDDDD)D",false);}
                case O_CLM->{emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);mv.visitLdcInsn(n.k0);mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math","max","(DD)D",false);mv.visitLdcInsn(n.k1);mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math","min","(DD)D",false);}
                case O_MAP->{emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);switch(n.aux){case 1->mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math","abs","(D)D",false);case 2->{mv.visitInsn(DUP2);mv.visitInsn(DMUL);}case 3->{mv.visitInsn(DUP2);mv.visitInsn(DUP2);mv.visitInsn(DMUL);mv.visitInsn(DMUL);}case 4,5->{Label d=new Label();mv.visitInsn(DUP2);mv.visitInsn(DCONST_0);mv.visitInsn(DCMPL);mv.visitJumpInsn(IFGT,d);mv.visitLdcInsn(n.aux==4?0.5D:0.25D);mv.visitInsn(DMUL);mv.visitLabel(d);}case 6->{mv.visitLdcInsn(-1.0D);mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math","max","(DD)D",false);mv.visitLdcInsn(1.0D);mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math","min","(DD)D",false);mv.visitInsn(DUP2);mv.visitLdcInsn(2.0D);mv.visitInsn(DDIV);mv.visitInsn(DUP2_X2);mv.visitInsn(POP2);mv.visitInsn(DUP2);mv.visitInsn(DUP2);mv.visitInsn(DMUL);mv.visitInsn(DMUL);mv.visitLdcInsn(24.0D);mv.visitInsn(DDIV);mv.visitInsn(DSUB);}}}
                case O_MA->{emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);mv.visitLdcInsn(n.k0);mv.visitInsn(n.aux==0?DADD:DMUL);}
                case O_AP2->{emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);if(n.aux==1){Label nz=new Label(),dn=new Label();mv.visitInsn(DUP2);mv.visitInsn(DCONST_0);mv.visitInsn(DCMPL);mv.visitJumpInsn(IFNE,nz);mv.visitInsn(POP2);mv.visitInsn(DCONST_0);mv.visitJumpInsn(GOTO,dn);mv.visitLabel(nz);emitLd(mv,cn,lSig,all,all.get(n.c1),1,5,6,7,2,3,4);mv.visitInsn(DMUL);mv.visitLabel(dn);}else{emitLd(mv,cn,lSig,all,all.get(n.c1),1,5,6,7,2,3,4);if(n.aux==0)mv.visitInsn(DADD);else mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math",n.aux==2?"min":"max","(DD)D",false);}}
                case O_RNG->{Label op=new Label(),ou=new Label(),dn=new Label();emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);mv.visitInsn(DUP2);mv.visitLdcInsn(n.k0);mv.visitInsn(DCMPL);mv.visitJumpInsn(IFLT,op);mv.visitLdcInsn(n.k1);mv.visitInsn(DCMPG);mv.visitJumpInsn(IFGE,ou);emitLd(mv,cn,lSig,all,all.get(n.c1),1,5,6,7,2,3,4);mv.visitJumpInsn(GOTO,dn);mv.visitLabel(op);mv.visitInsn(POP2);mv.visitLabel(ou);emitLd(mv,cn,lSig,all,all.get(n.c2),1,5,6,7,2,3,4);mv.visitLabel(dn);}
                case O_NOI->{mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"noises","["+SMPD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);mv.visitVarInsn(ILOAD,2);mv.visitInsn(I2D);mv.visitLdcInsn(n.k0);mv.visitInsn(DMUL);if(n.k1==0.0){mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitLdcInsn(n.k0);mv.visitInsn(DMUL);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,"sampleY0","(DD)D",false);}else{mv.visitVarInsn(ILOAD,3);mv.visitInsn(I2D);mv.visitLdcInsn(n.k1);mv.visitInsn(DMUL);mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitLdcInsn(n.k0);mv.visitInsn(DMUL);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,"sample","(DDD)D",false);}}
                case O_SHN->{boolean y0=n.k1==0.0&&all.get(n.c1).op==O_CONST&&all.get(n.c1).k0==0.0;mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"noises","["+SMPD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);mv.visitVarInsn(ILOAD,2);mv.visitInsn(I2D);mv.visitLdcInsn(n.k0);mv.visitInsn(DMUL);emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);mv.visitInsn(DADD);if(!y0){mv.visitVarInsn(ILOAD,3);mv.visitInsn(I2D);mv.visitLdcInsn(n.k1);mv.visitInsn(DMUL);emitLd(mv,cn,lSig,all,all.get(n.c1),1,5,6,7,2,3,4);mv.visitInsn(DADD);}mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitLdcInsn(n.k0);mv.visitInsn(DMUL);emitLd(mv,cn,lSig,all,all.get(n.c2),1,5,6,7,2,3,4);mv.visitInsn(DADD);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,y0?"sampleY0":"sample",y0?"(DD)D":"(DDD)D",false);}
                case O_SA,O_SB,O_SH->{mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"noises","["+SMPD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);if(n.op==O_SA){mv.visitVarInsn(ILOAD,2);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,"sampleY0","(DD)D",false);}else if(n.op==O_SB){mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitVarInsn(ILOAD,2);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitInsn(DCONST_0);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,"sample","(DDD)D",false);}else{mv.visitVarInsn(ILOAD,2);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitVarInsn(ILOAD,3);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitLdcInsn(0.25D);mv.visitInsn(DMUL);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,"sample","(DDD)D",false);}mv.visitLdcInsn(4.0D);mv.visitInsn(DMUL);}
                case O_WRD->{emitLd(mv,cn,lSig,all,all.get(n.c0),1,5,6,7,2,3,4);mv.visitVarInsn(DSTORE,8);mv.visitLdcInsn((int)n.k0);mv.visitVarInsn(DLOAD,8);mv.visitMethodInsn(INVOKESTATIC,C4,"evalWeirdRarity","(ID)D",false);mv.visitVarInsn(DSTORE,8);mv.visitVarInsn(DLOAD,8);mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"noises","["+SMPD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);mv.visitVarInsn(ILOAD,2);mv.visitInsn(I2D);mv.visitVarInsn(DLOAD,8);mv.visitInsn(DDIV);mv.visitVarInsn(ILOAD,3);mv.visitInsn(I2D);mv.visitVarInsn(DLOAD,8);mv.visitInsn(DDIV);mv.visitVarInsn(ILOAD,4);mv.visitInsn(I2D);mv.visitVarInsn(DLOAD,8);mv.visitInsn(DDIV);mv.visitMethodInsn(INVOKEVIRTUAL,SMP,"sample","(DDD)D",false);mv.visitMethodInsn(INVOKESTATIC,"java/lang/Math","abs","(D)D",false);mv.visitInsn(DMUL);}
                case O_SPL->{for(int cr:n.ex){Ir cn2=all.get(cr);if(cn2.op==O_CONST||cn2.lazy){mv.visitVarInsn(ALOAD,5);mv.visitLdcInsn(cr);emitLd(mv,cn,lSig,all,cn2,1,5,6,7,2,3,4);mv.visitInsn(DASTORE);}}mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"splines","["+SPLD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);mv.visitVarInsn(ALOAD,5);mv.visitMethodInsn(INVOKEVIRTUAL,SPL,"eval","([D)F",false);mv.visitInsn(F2D);}
                case O_DEP->{mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"deps","["+DFD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);mv.visitVarInsn(ALOAD,1);mv.visitMethodInsn(INVOKEINTERFACE,DF,"compute","("+CTXD+")D",true);}
                case O_FLT->{mv.visitVarInsn(ALOAD,0);mv.visitFieldInsn(GETFIELD,BASE,"flats","["+DFD);mv.visitLdcInsn(n.aux);mv.visitInsn(AALOAD);mv.visitTypeInsn(NEW,SPC);mv.visitInsn(DUP);mv.visitVarInsn(ILOAD,2);mv.visitLdcInsn(-4);mv.visitInsn(IAND);mv.visitInsn(ICONST_0);mv.visitVarInsn(ILOAD,4);mv.visitLdcInsn(-4);mv.visitInsn(IAND);mv.visitMethodInsn(INVOKESPECIAL,SPC,"<init>","(III)V",false);mv.visitMethodInsn(INVOKEINTERFACE,DF,"compute","("+CTXD+")D",true);}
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

    /**
     * Guessed ceiling, used only with unsafeHeightShortcut=true. It is not a
     * proof: terrain further above the surface than the margin is lost.
     */
    public static int initialUpperY(RandomState rs, int maxPrelim, int cellH, int worldMaxY) {
        if (maxPrelim >= worldMaxY) return worldMaxY;
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow) return worldMaxY;
        ConfigSnapshot cfg = ConcordeConfig.current();
        int margin = (cfg.jaggedGuard && prof.hasAggressiveJaggedness) ? 24 : 16;
        long cand = (long) maxPrelim + (long) margin + (long) cellH;
        return (int) Math.min((long) worldMaxY, cand);
    }

    /**
     * Per-chunk state of the air proof. 2D terrain values (continents, erosion,
     * offset, factor, jaggedness...) sit behind flat_cache, so their exact values
     * on this chunk's 5x5 quart grid are the only ones generation can read.
     */
    private static final class ProofCtx {
        final int x0, z0;
        final IdentityHashMap<DensityFunction, double[]> flat = new IdentityHashMap<>(16);
        ProofCtx(int x0, int z0) { this.x0 = x0; this.z0 = z0; }
        final IdentityHashMap<Object, Boolean> trust = new IdentityHashMap<>(32);

        double[] flatRange(DensityFunction wrapped) {
            double[] range = flat.get(wrapped);
            if (range != null) return range;
            double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            boolean finite = true;
            for (int gx = 0; gx <= 4; gx++) {
                for (int gz = 0; gz <= 4; gz++) {
                    double v = wrapped.compute(new DensityFunction.SinglePointContext(x0 + gx * 4, 0, z0 + gz * 4));
                    if (!Double.isFinite(v)) finite = false;
                    lo = Math.min(lo, v);
                    hi = Math.max(hi, v);
                }
            }
            range = finite ? new double[]{lo, hi} : UNKNOWN_INTERVAL;
            flat.put(wrapped, range);
            return range;
        }
    }

    /**
     * Largest magnitude of one ImprovedNoise sample is 1.536 even with y smearing;
     * BlendedNoise's weighted sum of them is below that. Vanilla declares a far
     * looser maxValue() for it, which would make the proof useless.
     */
    private static final double[] BLENDED_NOISE_INTERVAL = new double[]{-1.6, 1.6};

    /**
     * Lowest cell boundary at or above {@code floorY} from which every density
     * sample of this chunk is provably not positive, or {@code worldMaxY}.
     * The caller accounts for beardifiers and fluids through {@code floorY}.
     */
    public static int proveUpperAirY(RandomState rs, int chunkMinX, int chunkMinZ, int floorY,
                                     int worldMaxY, int cellH) {
        RouterProfile prof = getOrCompile(rs);
        if (prof == null || prof.initialDensityConstantOrLow || cellH <= 0) return worldMaxY;
        ProofCtx ctx = new ProofCtx(chunkMinX, chunkMinZ);
        IdentityHashMap<DensityFunction, double[]> memo = new IdentityHashMap<>(256);
        int lo = Math.floorDiv(floorY + cellH - 1, cellH);
        int hi = Math.floorDiv(worldMaxY, cellH) - 1;
        int best = worldMaxY;
        while (lo <= hi) {
            int mid = lo + ((hi - lo) >> 1);
            memo.clear();
            double[] iv = evalInterval(prof.astFinalDensity, mid * cellH, worldMaxY, ctx, memo, 0);
            if (Double.isFinite(iv[1]) && iv[1] <= 0.0) {
                best = mid * cellH;
                hi = mid - 1;
            } else {
                lo = mid + 1;
            }
        }
        if (best >= worldMaxY && EXPLAINED.compareAndSet(false, true)) {
            StringBuilder why = new StringBuilder();
            explain(prof.astFinalDensity, worldMaxY - cellH, worldMaxY, ctx, why, 0, new int[]{60});
            LAST_INTV_FAIL = "top";
            FoliosChunkConcorde1.LOG.warn("[Concorde] air proof fails below the world top for this noise router; "
                    + "upper air is computed normally. Bounding nodes:{}", why);
        }
        return best;
    }

    /** Lists, once, the nodes whose upper bound keeps the top of the world from being provably air. */
    private static void explain(DensityFunction df, int yMin, int yMax, ProofCtx ctx,
                                StringBuilder out, int depth, int[] budget) {
        if (df == null || depth > 48 || budget[0]-- <= 0) return;
        double[] iv = evalInterval(df, yMin, yMax, ctx, new IdentityHashMap<>(32), 0);
        if (iv[1] <= 0.0) return;
        RecordInfo info = RECORD_INFO.get(df.getClass());
        out.append(String.format(Locale.ROOT, "%n[Concorde proof] %s%s [%.3f, %.3f]",
                ". ".repeat(depth), df.getClass().getSimpleName(), iv[0], iv[1]));
        if (info == null) return;
        try {
            for (var accessor : info.accessors) {
                Object child = accessor.invoke(df);
                if (child instanceof Holder<?> holder && holder.isBound()) child = holder.value();
                if (child instanceof DensityFunction next) explain(next, yMin, yMax, ctx, out, depth + 1, budget);
                else if (child instanceof Enum<?> kind) out.append(' ').append(kind.name());
            }
        } catch (Throwable ignored) { }
    }

    private static double[] fallbackInterval(DensityFunction df, ProofCtx ctx) {
        if (!CellAirBounds.boundsTrusted(df, ctx.trust, 0)) {
            LAST_INTV_FAIL = "untrusted:" + df.getClass().getSimpleName();
            return UNKNOWN_INTERVAL;
        }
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
                                         ProofCtx ctx,
                                         IdentityHashMap<DensityFunction, double[]> memo,
                                         int depth) {
        if (df == null || depth > 128) {
            LAST_INTV_FAIL = "depth";
            return UNKNOWN_INTERVAL;
        }
        double[] cached = memo.get(df);
        if (cached != null) return cached;

        double[] res = computeInterval(df, yMin, yMax, ctx, memo, depth);
        memo.put(df, res);
        return res;
    }

    private static double[] computeInterval(DensityFunction df, int yMin, int yMax,
                                            ProofCtx ctx,
                                            IdentityHashMap<DensityFunction, double[]> memo,
                                            int depth) {
        Class<?> cls = df.getClass();
        if (!cls.getName().startsWith("net.minecraft.")) {
            LAST_INTV_FAIL = "mod:" + cls.getSimpleName();
            return UNKNOWN_INTERVAL;
        }
        String sn = cls.getSimpleName();
        if (sn.equals("BeardifierMarker") || sn.equals("Beardifier")) {
            return ZERO_INTERVAL;
        }
        if (sn.equals("BlendedNoise")) return BLENDED_NOISE_INTERVAL;
        // The proof only runs without old-chunk blending.
        if (sn.equals("BlendAlpha")) return new double[]{1.0, 1.0};
        if (sn.equals("BlendOffset")) return ZERO_INTERVAL;
        RecordInfo info = RECORD_INFO.get(cls);
        if (info == null) {
            return fallbackInterval(df, ctx);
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
                    double[] iv = evalInterval(in, yMin, yMax, ctx, memo, depth + 1);
                    double r0 = Double.isNaN(iv[0]) ? lo : Math.max(lo, Math.min(hi, iv[0]));
                    double r1 = Double.isNaN(iv[1]) ? hi : Math.max(lo, Math.min(hi, iv[1]));
                    return new double[]{Math.min(r0, r1), Math.max(r0, r1)};
                }
                case "BlendDensity" -> {
                    DensityFunction wrapped = (DensityFunction) info.accessors[0].invoke(df);
                    return evalInterval(wrapped, yMin, yMax, ctx, memo, depth + 1);
                }
                case "HolderHolder" -> {
                    Object v = info.accessors[0].invoke(df);
                    if (v instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction w) {
                        return evalInterval(w, yMin, yMax, ctx, memo, depth + 1);
                    }
                    LAST_INTV_FAIL = "unboundHolder";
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
                        return ctx.flatRange(wrapped);
                    }
                    if ((up.equals("CACHE2D") || up.equals("CACHE_2D")) && !DfCompiler.Build.heightFree(wrapped, 0)) {
                        LAST_INTV_FAIL = "cache2d-over-height";
                        return fallbackInterval(wrapped, ctx);
                    }
                    if (up.equals("INTERPOLATED") || up.equals("CACHE2D") || up.equals("CACHE_2D")
                            || up.equals("CACHEONCE") || up.equals("CACHE_ONCE")
                            || up.equals("CACHEALLINCELL") || up.equals("CACHE_ALL_IN_CELL")) {
                        return evalInterval(wrapped, yMin, yMax, ctx, memo, depth + 1);
                    }
                    LAST_INTV_FAIL = "marker:" + mType;
                    return UNKNOWN_INTERVAL;
                }
                case "Ap2" -> {
                    String type = String.valueOf(info.accessors[0].invoke(df));
                    DensityFunction a = (DensityFunction) info.accessors[1].invoke(df);
                    DensityFunction b = (DensityFunction) info.accessors[2].invoke(df);
                    double[] ba = evalInterval(a, yMin, yMax, ctx, memo, depth + 1);
                    double[] bb = evalInterval(b, yMin, yMax, ctx, memo, depth + 1);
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
                    double[] iv = evalInterval(in, yMin, yMax, ctx, memo, depth + 1);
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
                    double[] iv = evalInterval(in, yMin, yMax, ctx, memo, depth + 1);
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
                    double[] bi = evalInterval(in, yMin, yMax, ctx, memo, depth + 1);
                    if (Double.isFinite(bi[0]) && Double.isFinite(bi[1])) {
                        if (bi[1] < minInc || bi[0] >= maxExc) {
                            return evalInterval(whenOut, yMin, yMax, ctx, memo, depth + 1);
                        }
                        if (bi[0] >= minInc && bi[1] < maxExc) {
                            return evalInterval(whenIn, yMin, yMax, ctx, memo, depth + 1);
                        }
                    }
                    double[] b1 = evalInterval(whenIn, yMin, yMax, ctx, memo, depth + 1);
                    double[] b2 = evalInterval(whenOut, yMin, yMax, ctx, memo, depth + 1);
                    if (!Double.isFinite(b1[0]) || !Double.isFinite(b1[1])
                            || !Double.isFinite(b2[0]) || !Double.isFinite(b2[1])) {
                        return UNKNOWN_INTERVAL;
                    }
                    return new double[]{Math.min(b1[0], b2[0]), Math.max(b1[1], b2[1])};
                }
            }
        } catch (Throwable ignored) {
            LAST_INTV_FAIL = "err:" + sn;
            return UNKNOWN_INTERVAL;
        }
        return fallbackInterval(df, ctx);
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
