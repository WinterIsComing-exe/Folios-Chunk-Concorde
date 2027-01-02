package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.BeardifierAccess;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseChunkAccess;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseInterpolatorSlicesAccess;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.core.Holder;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.OreVeinifier;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Proves whole noise cells to be air, or to be the default block, from the
 * values generation has already computed.
 *
 * Every block of a cell interpolates each {@code interpolated} function between
 * that function's eight corner values, so it lies between their minimum and
 * maximum. Carrying those ranges through the rest of the final density gives a
 * bound that holds for all blocks of the cell. Nothing is estimated: a cell whose
 * bounds do not settle the sign is filled the normal way.
 */
public final class CellAirBounds {

    private static volatile boolean rulesLogged;
    private static volatile Boolean hooked;

    /** Aquifer that can say a region holds nothing but air wherever density is not positive. */
    public interface DryAquifer {
        boolean concorde$isDryRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);
    }

    /** NoiseChunk that remembers the function its ore veins are placed from. */
    public interface VeinSource {
        DensityFunction concorde$veinToggle();
    }

    private final Node root;
    /** Boxes the beardifier can change, six ints each: minX, minY, minZ, maxX, maxY, maxZ. */
    private final int[] beards;
    /** {lowest, highest} block y of the cell being bounded. */
    private final int[] span;
    /** Null when the chunk places no ore veins. */
    private final Node vein;
    /** False when the chunk picks blocks with rules other than the aquifer and ore veins. */
    private final boolean knownRules;

    private CellAirBounds(Node root, int[] beards, int[] span, Node vein, boolean knownRules) {
        this.beards = beards;
        this.span = span;
        this.root = root;
        this.vein = vein;
        this.knownRules = knownRules;
    }

    /** Returns null when the chunk's final density does not have the expected shape. */
    public static CellAirBounds of(NoiseChunk chunk) {
        try {
            if (fillHooked()) return null;
            // Blending with old chunks rewrites density, so the corner ranges would not hold.
            if (chunk.getBlender() != Blender.empty()) return null;
            List<?> caches = ((NoiseChunkAccess) (Object) chunk).concorde$getCellCaches();
            if (caches.isEmpty()) return null;
            // Created last in the constructor: cacheAllInCell(finalDensity + beardifier).
            Object last = caches.get(caches.size() - 1);
            if (!(last instanceof DensityFunctions.MarkerOrMarked cache)) return null;
            int[] span = new int[2];
            Builder builder = new Builder(span);
            Node root = builder.build(cache.wrapped(), null, 0);
            if (builder.beards == null || !builder.sawInterpolator) return null;
            DensityFunction toggle = ((VeinSource) (Object) chunk).concorde$veinToggle();
            Node vein = toggle == null ? null : new Builder(span).build(toggle, null, 0);
            Object rules = ((NoiseChunkAccess) (Object) chunk).concorde$getBlockStateRule();
            int count = ruleCount(rules);
            boolean known = count == (toggle == null ? 1 : 2);
            if (!rulesLogged) {
                rulesLogged = true;
                FoliosChunkConcorde1.LOG.info("[Concorde cells] block rules={} oreVeins={} solidCells={}",
                        count, toggle != null, known);
            }
            return new CellAirBounds(root, builder.beards, span, vein, known);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * True when another mod's mixin changes a class that decides which block goes
     * where. Nothing is skipped then, since its changes are not known here.
     */
    public static boolean fillHooked() {
        Boolean known = hooked;
        if (known == null) {
            List<String> found = new ArrayList<>();
            for (Class<?> type : new Class<?>[] {NoiseChunk.class, Beardifier.class, OreVeinifier.class,
                    MaterialRuleList.class, Aquifer.class, DensityFunctions.class, CubicSpline.class}) {
                scan(type, found);
            }
            if (!found.isEmpty()) {
                FoliosChunkConcorde1.LOG.info("[Concorde cells] not skipping cells: {} also change the noise fill", found);
            }
            hooked = known = !found.isEmpty();
        }
        return known;
    }

    private static volatile Boolean biomeHooked;

    /** True when another mod hooks how a block position is turned into a biome. */
    public static boolean biomeLookupHooked() {
        Boolean known = biomeHooked;
        if (known == null) {
            List<String> found = new ArrayList<>();
            foreignMixins(net.minecraft.world.level.biome.BiomeManager.class, found);
            biomeHooked = known = !found.isEmpty();
        }
        return known;
    }

    private static volatile Boolean sectionTracked;

    /**
     * True when another mod patches chunk sections, for example to keep its own
     * block counts. Their counts are then rebuilt after blocks are written directly.
     */
    public static boolean sectionPatched() {
        Boolean known = sectionTracked;
        if (known == null) {
            List<String> found = new ArrayList<>();
            foreignMixins(net.minecraft.world.level.chunk.LevelChunkSection.class, found);
            sectionTracked = known = !found.isEmpty();
        }
        return known;
    }

    /** True when a method of {@code type} was merged by exactly this mixin class. */
    public static boolean merged(Class<?> type, String mixinClass) {
        try {
            for (Method method : type.getDeclaredMethods()) {
                for (Annotation annotation : method.getDeclaredAnnotations()) {
                    if (annotation.annotationType().getName().endsWith(".MixinMerged") && mixinClass.equals(
                            String.valueOf(annotation.annotationType().getMethod("mixin").invoke(annotation)))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /**
     * True when every method another mod merged into {@code type} that takes these
     * parameters first comes from one of the listed mixins.
     */
    public static boolean onlyHookedBy(Class<?> type, List<String> mixins, Class<?>... leading) {
        try {
            for (Method method : type.getDeclaredMethods()) {
                Class<?>[] params = method.getParameterTypes();
                if (params.length < leading.length
                        || !Arrays.equals(params, 0, leading.length, leading, 0, leading.length)) continue;
                for (Annotation annotation : method.getDeclaredAnnotations()) {
                    if (!annotation.annotationType().getName().endsWith(".MixinMerged")) continue;
                    String mixin = String.valueOf(annotation.annotationType().getMethod("mixin").invoke(annotation));
                    if (mixin.startsWith("com.folios.") || mixins.contains(mixin)) continue;
                    FoliosChunkConcorde1.LOG.info("[Concorde] {} also hooks the noise fill step; leaving it as it is", mixin);
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The class and everything declared inside it. */
    private static void scan(Class<?> type, List<String> found) {
        foreignMixins(type, found);
        try {
            for (Class<?> inner : type.getDeclaredClasses()) scan(inner, found);
        } catch (Throwable t) {
            found.add(type.getSimpleName() + " (not inspectable)");
        }
    }

    private static void foreignMixins(Class<?> type, List<String> found) {
        // A class that cannot be inspected counts as changed.
        try {
            for (Method method : type.getDeclaredMethods()) {
                for (Annotation annotation : method.getDeclaredAnnotations()) {
                    if (!annotation.annotationType().getName().endsWith(".MixinMerged")) continue;
                    String mixin = String.valueOf(annotation.annotationType().getMethod("mixin").invoke(annotation));
                    if (mixin.startsWith("com.folios.") || found.contains(mixin)) continue;
                    if (changesBehaviour(method.getName(), mixin)) {
                        found.add(mixin);
                        FoliosChunkConcorde1.LOG.info("[Concorde] {} merged {} into {}",
                                mixin, method.getName(), type.getSimpleName());
                    }
                }
            }
        } catch (Throwable t) {
            found.add(type.getSimpleName() + " (not inspectable)");
        }
    }

    private static final String MODERNFIX = "org.embeddedt.modernfix.common.mixin.perf.";

    /**
     * Patches by other mods to the fill's classes whose code was read and found not
     * to change what a cell comes out as: {mixin class, part of the method name}.
     * Nothing here is needed for Concorde to run; anything not listed only turns
     * cell skipping off.
     */
    private static final String[][] SAME_RESULT = {
            // Swaps the terrain adaptation of a piece as it is added; the list is read after it is built.
            // Also matches the MixinExtras bridge and the "Adaption" spelling of 1.5.x.
            {"dev.worldgen.lithostitched.mixin.common.BeardifierMixin", "$overrideTerrainAdapt"},
            // The same first-non-null loop over the material rules.
            {"io.github.steveplays28.noisium.mixin.ChainedBlockSourceMixin", "calculate"},
            {"za.co.infernos.noisiumed.mixin.ChainedBlockSourceMixin", "calculate"},
            {MODERNFIX + "worldgen_allocation.MaterialRuleListMixin", "calculate"},
            // Reuse of identical density function objects, and biome climate caching.
            {MODERNFIX + "worldgen_allocation.NoiseChunkMixin", "$useMemoizingVisitor"},
            {MODERNFIX + "worldgen_allocation.DensityFunctionsHolderHolderMixin", "$memoizeMapAll"},
            {MODERNFIX + "worldgen_allocation.SplineCoordinateMixin", "$memoizeMapAl"},
            {MODERNFIX + "climate_column_cache.NoiseChunkMixin", "$cacheHeightInvariantClimate"},
            // Remembers what mapAll returned for a function it has already visited.
            {"dev.worldgen.lithostitched.mixin.common.density.DensityFunctionsMapAllMixin", "cacheMapAllSafely"},
            // Faster biome writes. These leave the block counts alone.
            {"io.github.steveplays28.noisium.mixin.ChunkSectionMixin", "fillBiomesFromNoise"},
            {"za.co.infernos.noisiumed.mixin.ChunkSectionMixin", "fillBiomesFromNoise"},
    };

    /** Name prefixes Mixin gives the handlers of injectors, which alter existing code. */
    private static final Pattern INJECTOR = Pattern.compile(
            "(handler|redirect|modify\\w*|localvar|constant|args|wrapOperation|wrapMethod|wrapWithCondition)\\$.*");

    private static boolean changesBehaviour(String method, String mixin) {
        // Accessors, invokers and added helpers carry a mod prefix and change nothing by themselves.
        // A name without one may be an overwrite.
        if (method.indexOf('$') >= 0 && !INJECTOR.matcher(method).matches()) return false;
        for (String[] patch : SAME_RESULT) {
            if (mixin.equals(patch[0]) && method.contains(patch[1])) return false;
        }
        return true;
    }

    /**
     * Highest y the chunk's own beardifier can change, plus a margin. Integer.MIN_VALUE
     * when it holds nothing, Integer.MAX_VALUE when it cannot be read.
     */
    public static int beardTop(NoiseChunk chunk) {
        try {
            List<?> caches = ((NoiseChunkAccess) (Object) chunk).concorde$getCellCaches();
            if (caches.isEmpty()) return Integer.MAX_VALUE;
            if (!(caches.get(caches.size() - 1) instanceof DensityFunctions.MarkerOrMarked cache)) {
                return Integer.MAX_VALUE;
            }
            Beardifier beardifier = findBeardifier(cache.wrapped(), 0);
            if (beardifier == null) return Integer.MAX_VALUE;
            int[] boxes = beardBoxes(beardifier);
            int top = Integer.MIN_VALUE;
            for (int i = 0; i < boxes.length; i += 6) top = Math.max(top, boxes[i + 4]);
            return top;
        } catch (Throwable t) {
            return Integer.MAX_VALUE;
        }
    }

    /** The beardifier is added to the final density, a few nodes below the root at most. */
    private static Beardifier findBeardifier(DensityFunction df, int depth) throws Exception {
        if (df.getClass() == Beardifier.class) return (Beardifier) df;
        if (depth >= 3 || !df.getClass().isRecord()) return null;
        for (Object value : fields(df)) {
            if (value instanceof DensityFunction child) {
                Beardifier found = findBeardifier(child, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** True when the beardifier may add density somewhere inside this block box. */
    public boolean isBearded(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        for (int i = 0; i < beards.length; i += 6) {
            if (maxX >= beards[i] && minX <= beards[i + 3]
                    && maxY >= beards[i + 1] && minY <= beards[i + 4]
                    && maxZ >= beards[i + 2] && minZ <= beards[i + 5]) return true;
        }
        return false;
    }

    /**
     * The boxes around everything this beardifier will read, with a margin of at
     * least twice the 12 blocks its kernel reaches.
     */
    private static int[] beardBoxes(Beardifier beardifier) throws Exception {
        BeardifierAccess access = (BeardifierAccess) (Object) beardifier;
        List<int[]> boxes = new ArrayList<>();
        ObjectListIterator<?> pieces = access.concorde$getPieces();
        while (pieces.hasNext()) {
            // Rigid(box, terrainAdjustment, groundLevelDelta)
            Object[] rigid = fields(pieces.next());
            BoundingBox box = (BoundingBox) rigid[0];
            int delta = ((Number) rigid[2]).intValue();
            boxes.add(new int[] {box.minX() - 24, box.minY() - 32 + Math.min(0, delta), box.minZ() - 24,
                    box.maxX() + 24, box.maxY() + 24 + Math.max(0, delta), box.maxZ() + 24});
        }
        pieces.back(Integer.MAX_VALUE);
        ObjectListIterator<?> junctions = access.concorde$getJunctions();
        while (junctions.hasNext()) {
            JigsawJunction junction = (JigsawJunction) junctions.next();
            int x = junction.getSourceX(), y = junction.getSourceGroundY(), z = junction.getSourceZ();
            boxes.add(new int[] {x - 24, y - 32, z - 24, x + 24, y + 24, z + 24});
        }
        junctions.back(Integer.MAX_VALUE);
        int[] flat = new int[boxes.size() * 6];
        for (int i = 0; i < boxes.size(); i++) System.arraycopy(boxes.get(i), 0, flat, i * 6, 6);
        return flat;
    }

    /** True when the density of every block in this cell is negative, ignoring the beardifier. */
    public boolean isNegative(int cellZ, int cellY, int minY, int maxY) {
        span[0] = minY;
        span[1] = maxY;
        root.eval(cellZ, cellY);
        return root.hi < -1.0E-9;
    }

    /**
     * True when every block of the cell last given to {@link #isNegative} comes
     * out as the default block: density above zero, so the aquifer places
     * nothing, and no ore vein can form.
     */
    public boolean isDefaultBlock(int cellZ, int cellY) {
        int minY = span[0], maxY = span[1];
        if (!knownRules || !(root.lo > 1.0E-9)) return false;
        // Iron veins span y -60..-8 and copper veins y 0..50.
        if (vein == null || maxY < -60 || minY > 50 || (minY > -8 && maxY < 0)) return true;
        vein.eval(cellZ, cellY);
        // Vanilla places nothing while the toggle's size is under 0.4.
        return vein.lo > -0.399999 && vein.hi < 0.399999;
    }

    private static int ruleCount(Object rules) throws Exception {
        if (rules == null || !rules.getClass().isRecord()) return -1;
        Object[] values = fields(rules);
        if (values.length != 1) return -1;
        if (values[0] instanceof List<?> list) return list.size();
        return values[0] instanceof Object[] array ? array.length : -1;
    }

    private abstract static class Node {
        double lo, hi;

        abstract void eval(int cz, int cy);

        final void set(double a, double b) {
            lo = a;
            hi = b;
        }

        final void unknown() {
            set(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
        }
    }

    private static Node constant(double lo, double hi) {
        Node n = new Node() {
            @Override void eval(int cz, int cy) { }
        };
        if (Double.isNaN(lo) || Double.isNaN(hi)) n.unknown();
        else n.set(lo, hi);
        return n;
    }

    private static final class Builder {
        /** Set when the tree holds a beardifier whose reach is known. */
        int[] beards;
        boolean sawInterpolator;
        private int nodes;

        private final IdentityHashMap<Object, Boolean> trust = new IdentityHashMap<>(256);
        private final int[] span;

        Builder(int[] span) {
            this.span = span;
        }

        /**
         * @param inside the compiled function whose template is being walked, if any:
         *               some of its subtrees are evaluated by chunk-bound instances
         */
        Node build(DensityFunction df, FoliosChunkConcorde4.BaseCompiledDf inside, int depth) throws Exception {
            if (inside != null) {
                Integer bound = inside.concorde$depIndex().get(df);
                if (bound != null) return build(inside.concorde$deps()[bound], null, depth + 1);
            }
            if (df instanceof NoiseInterpolatorSlicesAccess slices) {
                sawInterpolator = true;
                return interpolator(slices);
            }
            if (df instanceof DensityFunctions.BeardifierOrMarker) {
                // Cells within reach of a structure piece are never skipped, so this adds nothing.
                if (df.getClass() == Beardifier.class) {
                    beards = beardBoxes((Beardifier) df);
                    return constant(0.0, 0.0);
                }
                return unbounded();
            }
            if (depth > 64 || ++nodes > 512) return unbounded();
            if (df instanceof FoliosChunkConcorde4.BaseCompiledDf compiled) {
                return build(compiled.concorde$template(), compiled, depth + 1);
            }
            if (df instanceof DensityFunctions.MarkerOrMarked marked) {
                // cache_once is transparent; other caches may sample away from this cell.
                // The type enum is not accessible from here; its string form is the constant name.
                Object type = marked.type();
                return "CacheOnce".equals(String.valueOf(type))
                        ? build(marked.wrapped(), inside, depth + 1)
                        : declared(df);
            }
            Class<?> cls = df.getClass();
            if (cls.getName().equals("dev.worldgen.tectonic.worldgen.densityfunction.Invert")) {
                // 1/x. Its own minValue/maxValue repeat the input's range, so they are not used.
                return reciprocal(build((DensityFunction) fields(df)[0], inside, depth + 1));
            }
            if (!cls.isRecord() || !cls.getName().startsWith("net.minecraft.")) {
                return declared(df);
            }
            Object[] f = fields(df);
            switch (cls.getSimpleName()) {
                case "YClampedGradient":
                    return gradient(span, (int) number(f[0]), (int) number(f[1]), number(f[2]), number(f[3]));
                case "Spline": {
                    Node out = f[0] instanceof CubicSpline<?, ?> spline ? spline(spline, depth + 1) : null;
                    return out != null ? out : declared(df);
                }
                case "Constant":
                    return constant(number(f[0]), number(f[0]));
                case "HolderHolder": {
                    if (f[0] instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction inner) {
                        return build(inner, inside, depth + 1);
                    }
                    break;
                }
                case "BlendDensity":
                    // of() rejects old-chunk blending, so this passes its input through.
                    return build((DensityFunction) f[0], inside, depth + 1);
                case "Clamp":
                    return clamp(build((DensityFunction) f[0], inside, depth + 1), number(f[1]), number(f[2]));
                case "Ap2":
                    return binary(String.valueOf(f[0]), build((DensityFunction) f[1], inside, depth + 1),
                            build((DensityFunction) f[2], inside, depth + 1),
                            boundsTrusted(f[2], trust, 0), df);
                case "MulOrAdd":
                    return binary(String.valueOf(f[0]), build((DensityFunction) f[1], inside, depth + 1),
                            constant(number(f[4]), number(f[4])), true, df);
                case "Mapped": {
                    Node in = build((DensityFunction) f[1], inside, depth + 1);
                    Node out = mapped(String.valueOf(f[0]), in);
                    return out != null ? out : declared(df);
                }
                case "RangeChoice":
                    return rangeChoice(build((DensityFunction) f[0], inside, depth + 1), number(f[1]), number(f[2]),
                            build((DensityFunction) f[3], inside, depth + 1), build((DensityFunction) f[4], inside, depth + 1));
                default:
                    break;
            }
            return declared(df);
        }

        /**
         * Bounds of a spline whose coordinate stays outside its points for the whole
         * cell, on a flat end: there vanilla returns the end value unchanged. Other
         * cells get the spline's declared range. Null when that shape does not apply.
         */
        private Node spline(Object spline, int depth) throws Exception {
            if (depth > 64 || ++nodes > 512 || !boundsTrusted(spline, trust, 0)) return null;
            if (!spline.getClass().isRecord()) return null;
            Object[] f = fields(spline);
            String kind = spline.getClass().getSimpleName();
            if (kind.equals("Constant")) return constant(number(f[0]), number(f[0]));
            if (!kind.equals("Multipoint") || !f[0].getClass().isRecord()) return null;
            Object[] coordinate = fields(f[0]);
            if (!(coordinate[0] instanceof Holder<?> h && h.isBound()
                    && h.value() instanceof DensityFunction function)) return null;
            float[] locations = (float[]) f[1];
            List<?> values = (List<?>) f[2];
            float[] derivatives = (float[]) f[3];
            double min = number(f[4]), max = number(f[5]);
            int last = locations.length - 1;
            Node at = build(function, null, depth + 1);
            Node low = derivatives[0] == 0.0F ? spline(values.get(0), depth + 1) : null;
            Node high = derivatives[last] == 0.0F ? spline(values.get(last), depth + 1) : null;
            float first = locations[0], end = locations[last];
            return new Node() {
                @Override void eval(int cz, int cy) {
                    at.eval(cz, cy);
                    Node flat = high != null && (float) at.lo >= end ? high
                            : low != null && (float) at.hi < first ? low : null;
                    if (flat == null) {
                        set(min, max);
                    } else {
                        flat.eval(cz, cy);
                        set(flat.lo, flat.hi);
                    }
                }
            };
        }

        /** The function's own minValue/maxValue, when no mod code contributes to them. */
        private Node declared(DensityFunction df) {
            return boundsTrusted(df, trust, 0) ? constant(df.minValue(), df.maxValue()) : unbounded();
        }

        private static double number(Object o) {
            return ((Number) o).doubleValue();
        }
    }

    /**
     * True when the minValue/maxValue of this function tree come from vanilla
     * code only. Mod functions can report a range they do not stay within.
     */
    static boolean boundsTrusted(Object o, IdentityHashMap<Object, Boolean> memo, int depth) {
        if (o == null) return true;
        if (depth > 256) return false;
        Boolean known = memo.get(o);
        if (known != null) return known;
        boolean ok = true;
        try {
            if (o instanceof FoliosChunkConcorde4.BaseCompiledDf compiled) {
                ok = boundsTrusted(compiled.concorde$template(), memo, depth + 1);
                for (DensityFunction dep : compiled.concorde$deps()) {
                    ok = ok && boundsTrusted(dep, memo, depth + 1);
                }
            } else if (o instanceof DensityFunctions.MarkerOrMarked marked) {
                ok = boundsTrusted(marked.wrapped(), memo, depth + 1);
            } else if (o instanceof Holder<?> holder) {
                ok = holder.isBound() && (!(holder.value() instanceof DensityFunction inner)
                        || boundsTrusted(inner, memo, depth + 1));
            } else if (o instanceof List<?> list) {
                for (Object item : list) ok = ok && boundsTrusted(item, memo, depth + 1);
            } else if (o instanceof DensityFunctions.BeardifierOrMarker) {
                ok = true;
            } else if ((o instanceof DensityFunction || o instanceof CubicSpline<?, ?>)
                    && !o.getClass().getName().startsWith("net.minecraft.")) {
                ok = false;
            } else if (o.getClass().isRecord() && o.getClass().getName().startsWith("net.minecraft.")) {
                for (Object value : fields(o)) ok = ok && boundsTrusted(value, memo, depth + 1);
            }
        } catch (Throwable t) {
            ok = false;
        }
        memo.put(o, ok);
        return ok;
    }

    private static final ClassValue<Method[]> ACCESSORS = new ClassValue<>() {
        @Override protected Method[] computeValue(Class<?> type) {
            RecordComponent[] components = type.getRecordComponents();
            Method[] accessors = new Method[components.length];
            for (int i = 0; i < components.length; i++) {
                accessors[i] = components[i].getAccessor();
                accessors[i].setAccessible(true);
            }
            return accessors;
        }
    };

    private static Object[] fields(Object record) throws Exception {
        Method[] accessors = ACCESSORS.get(record.getClass());
        Object[] values = new Object[accessors.length];
        for (int i = 0; i < accessors.length; i++) values[i] = accessors[i].invoke(record);
        return values;
    }

    private static Node unbounded() {
        return constant(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
    }

    private static Node gradient(int[] span, int fromY, int toY, double from, double to) {
        return new Node() {
            @Override void eval(int cz, int cy) {
                double a = Mth.clampedMap((double) span[0], (double) fromY, (double) toY, from, to);
                double b = Mth.clampedMap((double) span[1], (double) fromY, (double) toY, from, to);
                set(Math.min(a, b), Math.max(a, b));
            }
        };
    }

    private static Node reciprocal(Node in) {
        return new Node() {
            @Override void eval(int cz, int cy) {
                in.eval(cz, cy);
                if (in.lo > 0.0 || in.hi < 0.0) set(1.0 / in.hi, 1.0 / in.lo);
                else unknown();
            }
        };
    }

    private static Node interpolator(NoiseInterpolatorSlicesAccess slices) {
        return new Node() {
            @Override void eval(int cz, int cy) {
                // Re-read each time: the two slices are swapped after every cell column.
                double[][] a = slices.concorde$slice0();
                double[][] b = slices.concorde$slice1();
                double v0 = a[cz][cy], v1 = a[cz][cy + 1], v2 = a[cz + 1][cy], v3 = a[cz + 1][cy + 1];
                double v4 = b[cz][cy], v5 = b[cz][cy + 1], v6 = b[cz + 1][cy], v7 = b[cz + 1][cy + 1];
                // Math.min/max return NaN if any corner is NaN, which then never proves air.
                set(Math.min(Math.min(Math.min(v0, v1), Math.min(v2, v3)), Math.min(Math.min(v4, v5), Math.min(v6, v7))),
                        Math.max(Math.max(Math.max(v0, v1), Math.max(v2, v3)), Math.max(Math.max(v4, v5), Math.max(v6, v7))));
            }
        };
    }

    private static Node clamp(Node in, double min, double max) {
        return new Node() {
            @Override void eval(int cz, int cy) {
                in.eval(cz, cy);
                set(Math.max(min, Math.min(max, in.lo)), Math.max(min, Math.min(max, in.hi)));
            }
        };
    }

    /**
     * @param bTrusted whether b's declared range is reliable. Vanilla min and max
     *                 return a without looking at b when a is outside that range,
     *                 so with an unreliable one only a's side of the result is known.
     */
    private static Node binary(String type, Node a, Node b, boolean bTrusted, DensityFunction source) {
        return switch (type) {
            case "ADD" -> new Node() {
                @Override void eval(int cz, int cy) {
                    a.eval(cz, cy);
                    b.eval(cz, cy);
                    double l = a.lo + b.lo, h = a.hi + b.hi;
                    if (Double.isNaN(l) || Double.isNaN(h)) unknown();
                    else set(l, h);
                }
            };
            case "MIN" -> new Node() {
                @Override void eval(int cz, int cy) {
                    a.eval(cz, cy);
                    b.eval(cz, cy);
                    set(Math.min(a.lo, b.lo), bTrusted ? Math.min(a.hi, b.hi) : a.hi);
                }
            };
            case "MAX" -> new Node() {
                @Override void eval(int cz, int cy) {
                    a.eval(cz, cy);
                    b.eval(cz, cy);
                    set(bTrusted ? Math.max(a.lo, b.lo) : a.lo, Math.max(a.hi, b.hi));
                }
            };
            case "MUL" -> new Node() {
                @Override void eval(int cz, int cy) {
                    a.eval(cz, cy);
                    b.eval(cz, cy);
                    if ((a.lo == 0.0 && a.hi == 0.0) || (b.lo == 0.0 && b.hi == 0.0)) {
                        set(0.0, 0.0);
                        return;
                    }
                    double p1 = a.lo * b.lo, p2 = a.lo * b.hi, p3 = a.hi * b.lo, p4 = a.hi * b.hi;
                    double l = Math.min(Math.min(p1, p2), Math.min(p3, p4));
                    double h = Math.max(Math.max(p1, p2), Math.max(p3, p4));
                    if (Double.isNaN(l) || Double.isNaN(h)) unknown();
                    else set(l, h);
                }
            };
            default -> unbounded();
        };
    }

    /** Null for a mapping that is not handled here. */
    private static Node mapped(String type, Node in) {
        return switch (type) {
            case "ABS", "SQUARE" -> {
                boolean square = type.equals("SQUARE");
                yield new Node() {
                    @Override void eval(int cz, int cy) {
                        in.eval(cz, cy);
                        double a = Math.abs(in.lo), b = Math.abs(in.hi);
                        double l = (in.lo <= 0.0 && in.hi >= 0.0) ? 0.0 : Math.min(a, b);
                        double h = Math.max(a, b);
                        set(square ? l * l : l, square ? h * h : h);
                    }
                };
            }
            // The remaining types never decrease as their input grows.
            case "CUBE" -> monotone(in, v -> v * v * v);
            case "HALF_NEGATIVE" -> monotone(in, v -> v > 0.0 ? v : v * 0.5);
            case "QUARTER_NEGATIVE" -> monotone(in, v -> v > 0.0 ? v : v * 0.25);
            case "SQUEEZE" -> monotone(in, v -> {
                double c = Math.max(-1.0, Math.min(1.0, v));
                return c / 2.0 - c * c * c / 24.0;
            });
            default -> null;
        };
    }

    private static Node monotone(Node in, java.util.function.DoubleUnaryOperator op) {
        return new Node() {
            @Override void eval(int cz, int cy) {
                in.eval(cz, cy);
                set(op.applyAsDouble(in.lo), op.applyAsDouble(in.hi));
            }
        };
    }

    private static Node rangeChoice(Node in, double minInclusive, double maxExclusive, Node whenIn, Node whenOut) {
        return new Node() {
            @Override void eval(int cz, int cy) {
                in.eval(cz, cy);
                if (in.lo >= minInclusive && in.hi < maxExclusive) {
                    whenIn.eval(cz, cy);
                    set(whenIn.lo, whenIn.hi);
                } else if (in.hi < minInclusive || in.lo >= maxExclusive) {
                    whenOut.eval(cz, cy);
                    set(whenOut.lo, whenOut.hi);
                } else {
                    whenIn.eval(cz, cy);
                    whenOut.eval(cz, cy);
                    set(Math.min(whenIn.lo, whenOut.lo), Math.max(whenIn.hi, whenOut.hi));
                }
            }
        };
    }
}
