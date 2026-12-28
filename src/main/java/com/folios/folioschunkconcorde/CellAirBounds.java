package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseChunkAccess;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseInterpolatorSlicesAccess;
import net.minecraft.core.Holder;
import net.minecraft.util.CubicSpline;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.blending.Blender;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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

    /** Aquifer that can say a region holds nothing but air wherever density is not positive. */
    public interface DryAquifer {
        boolean concorde$isDryRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);
    }

    /** NoiseChunk that remembers the function its ore veins are placed from. */
    public interface VeinSource {
        DensityFunction concorde$veinToggle();
    }

    private final Node root;
    /** Null when the chunk places no ore veins. */
    private final Node vein;
    /** False when the chunk picks blocks with rules other than the aquifer and ore veins. */
    private final boolean knownRules;

    private CellAirBounds(Node root, Node vein, boolean knownRules) {
        this.root = root;
        this.vein = vein;
        this.knownRules = knownRules;
    }

    /** Returns null when the chunk's final density does not have the expected shape. */
    public static CellAirBounds of(NoiseChunk chunk) {
        try {
            // Blending with old chunks rewrites density, so the corner ranges would not hold.
            if (chunk.getBlender() != Blender.empty()) return null;
            List<?> caches = ((NoiseChunkAccess) (Object) chunk).concorde$getCellCaches();
            if (caches.isEmpty()) return null;
            // Created last in the constructor: cacheAllInCell(finalDensity + beardifier).
            Object last = caches.get(caches.size() - 1);
            if (!(last instanceof DensityFunctions.MarkerOrMarked cache)) return null;
            Builder builder = new Builder();
            Node root = builder.build(cache.wrapped(), null, 0);
            if (!builder.sawBeardifier || !builder.sawInterpolator) return null;
            DensityFunction toggle = ((VeinSource) (Object) chunk).concorde$veinToggle();
            Node vein = toggle == null ? null : new Builder().build(toggle, null, 0);
            Object rules = ((NoiseChunkAccess) (Object) chunk).concorde$getBlockStateRule();
            return new CellAirBounds(root, vein, ruleCount(rules) == (toggle == null ? 1 : 2));
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the density of every block in this cell is negative, ignoring the beardifier. */
    public boolean isNegative(int cellZ, int cellY) {
        root.eval(cellZ, cellY);
        return root.hi < -1.0E-9;
    }

    /**
     * True when every block of the cell last given to {@link #isNegative} comes
     * out as the default block: density above zero, so the aquifer places
     * nothing, and no ore vein can form.
     */
    public boolean isDefaultBlock(int cellZ, int cellY, int minY, int maxY) {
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
        boolean sawBeardifier;
        boolean sawInterpolator;
        private int nodes;

        private final IdentityHashMap<Object, Boolean> trust = new IdentityHashMap<>();

        /**
         * @param deps inside a compiled function's template: the template subtrees
         *             that are evaluated through the given chunk-bound instances
         */
        Node build(DensityFunction df, Map<DensityFunction, DensityFunction> deps, int depth) throws Exception {
            if (deps != null) {
                DensityFunction bound = deps.get(df);
                if (bound != null) return build(bound, null, depth + 1);
            }
            if (df instanceof NoiseInterpolatorSlicesAccess slices) {
                sawInterpolator = true;
                return interpolator(slices);
            }
            if (df instanceof DensityFunctions.BeardifierOrMarker) {
                // Cells within reach of a structure piece are never skipped, so this adds nothing.
                sawBeardifier = true;
                return constant(0.0, 0.0);
            }
            if (depth > 64 || ++nodes > 512) return unbounded();
            if (df instanceof FoliosChunkConcorde4.BaseCompiledDf compiled) {
                DensityFunction[] keys = compiled.concorde$depKeys();
                DensityFunction[] bound = compiled.concorde$deps();
                if (keys.length != bound.length) return unbounded();
                Map<DensityFunction, DensityFunction> map = new HashMap<>();
                for (int i = 0; i < keys.length; i++) map.put(keys[i], bound[i]);
                return build(compiled.concorde$template(), map, depth + 1);
            }
            if (df instanceof DensityFunctions.MarkerOrMarked marked) {
                // cache_once is transparent; other caches may sample away from this cell.
                // The type enum is not accessible from here; its string form is the constant name.
                Object type = marked.type();
                return "CacheOnce".equals(String.valueOf(type))
                        ? build(marked.wrapped(), deps, depth + 1)
                        : declared(df);
            }
            Class<?> cls = df.getClass();
            if (cls.getName().equals("dev.worldgen.tectonic.worldgen.densityfunction.Invert")) {
                // 1/x. Its own minValue/maxValue repeat the input's range, so they are not used.
                return reciprocal(build((DensityFunction) fields(df)[0], deps, depth + 1));
            }
            if (!cls.isRecord() || !cls.getName().startsWith("net.minecraft.")) {
                return declared(df);
            }
            Object[] f = fields(df);
            switch (cls.getSimpleName()) {
                case "Constant":
                    return constant(number(f[0]), number(f[0]));
                case "HolderHolder": {
                    if (f[0] instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction inner) {
                        return build(inner, deps, depth + 1);
                    }
                    break;
                }
                case "BlendDensity":
                    // of() rejects old-chunk blending, so this passes its input through.
                    return build((DensityFunction) f[0], deps, depth + 1);
                case "Clamp":
                    return clamp(build((DensityFunction) f[0], deps, depth + 1), number(f[1]), number(f[2]));
                case "Ap2":
                    return binary(String.valueOf(f[0]), build((DensityFunction) f[1], deps, depth + 1),
                            build((DensityFunction) f[2], deps, depth + 1),
                            boundsTrusted(f[2], trust, 0), df);
                case "MulOrAdd":
                    return binary(String.valueOf(f[0]), build((DensityFunction) f[1], deps, depth + 1),
                            constant(number(f[4]), number(f[4])), true, df);
                case "Mapped": {
                    Node in = build((DensityFunction) f[1], deps, depth + 1);
                    Node out = mapped(String.valueOf(f[0]), in);
                    return out != null ? out : declared(df);
                }
                case "RangeChoice":
                    return rangeChoice(build((DensityFunction) f[0], deps, depth + 1), number(f[1]), number(f[2]),
                            build((DensityFunction) f[3], deps, depth + 1), build((DensityFunction) f[4], deps, depth + 1));
                default:
                    break;
            }
            return declared(df);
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
