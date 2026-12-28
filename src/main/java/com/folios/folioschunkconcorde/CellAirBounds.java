package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseChunkAccess;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseInterpolatorSlicesAccess;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.blending.Blender;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.List;

/**
 * Proves whole noise cells to be air from the values generation has already
 * computed, so their blocks need not be visited one by one.
 *
 * Every block of a cell interpolates each {@code interpolated} function between
 * that function's eight corner values, so it lies between their minimum and
 * maximum. Carrying those ranges through the rest of the final density gives a
 * bound that holds for all blocks of the cell. Nothing is estimated: if the
 * upper bound is not below zero, the cell is filled the normal way.
 */
public final class CellAirBounds {

    /** Aquifer that can say a region holds nothing but air wherever density is not positive. */
    public interface DryAquifer {
        boolean concorde$isDryRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ);
    }

    private final Node root;

    private CellAirBounds(Node root) {
        this.root = root;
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
            Node root = builder.build(cache.wrapped(), 0);
            return (builder.sawBeardifier && builder.sawInterpolator) ? new CellAirBounds(root) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the density of every block in this cell is negative, ignoring the beardifier. */
    public boolean isNegative(int cellZ, int cellY) {
        root.eval(cellZ, cellY);
        return root.hi < -1.0E-9;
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

        Node build(DensityFunction df, int depth) throws Exception {
            if (df instanceof NoiseInterpolatorSlicesAccess slices) {
                sawInterpolator = true;
                return interpolator(slices);
            }
            if (df instanceof DensityFunctions.BeardifierOrMarker) {
                // Cells within reach of a structure piece are never skipped, so this adds nothing.
                sawBeardifier = true;
                return constant(0.0, 0.0);
            }
            if (depth > 64 || ++nodes > 512) return constant(df.minValue(), df.maxValue());
            if (df instanceof DensityFunctions.MarkerOrMarked marked) {
                // cache_once is transparent; other caches may sample away from this cell.
                return marked.type().name().equals("CacheOnce")
                        ? build(marked.wrapped(), depth + 1)
                        : constant(df.minValue(), df.maxValue());
            }
            Class<?> cls = df.getClass();
            if (!cls.isRecord() || !cls.getName().startsWith("net.minecraft.")) {
                // minValue/maxValue are the bounds vanilla itself relies on to skip work.
                return constant(df.minValue(), df.maxValue());
            }
            Object[] f = fields(df);
            switch (cls.getSimpleName()) {
                case "Constant":
                    return constant(number(f[0]), number(f[0]));
                case "HolderHolder": {
                    if (f[0] instanceof Holder<?> h && h.isBound() && h.value() instanceof DensityFunction inner) {
                        return build(inner, depth + 1);
                    }
                    break;
                }
                case "BlendDensity":
                    // of() rejects old-chunk blending, so this passes its input through.
                    return build((DensityFunction) f[0], depth + 1);
                case "Clamp":
                    return clamp(build((DensityFunction) f[0], depth + 1), number(f[1]), number(f[2]));
                case "Ap2":
                    return binary(String.valueOf(f[0]), build((DensityFunction) f[1], depth + 1),
                            build((DensityFunction) f[2], depth + 1), df);
                case "MulOrAdd":
                    return binary(String.valueOf(f[0]), build((DensityFunction) f[1], depth + 1),
                            constant(number(f[4]), number(f[4])), df);
                case "Mapped":
                    return mapped(String.valueOf(f[0]), build((DensityFunction) f[1], depth + 1), df);
                case "RangeChoice":
                    return rangeChoice(build((DensityFunction) f[0], depth + 1), number(f[1]), number(f[2]),
                            build((DensityFunction) f[3], depth + 1), build((DensityFunction) f[4], depth + 1));
                default:
                    break;
            }
            return constant(df.minValue(), df.maxValue());
        }

        private static double number(Object o) {
            return ((Number) o).doubleValue();
        }

        private static Object[] fields(DensityFunction df) throws Exception {
            RecordComponent[] components = df.getClass().getRecordComponents();
            Object[] values = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                Method accessor = components[i].getAccessor();
                accessor.setAccessible(true);
                values[i] = accessor.invoke(df);
            }
            return values;
        }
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

    private static Node binary(String type, Node a, Node b, DensityFunction source) {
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
                    set(Math.min(a.lo, b.lo), Math.min(a.hi, b.hi));
                }
            };
            case "MAX" -> new Node() {
                @Override void eval(int cz, int cy) {
                    a.eval(cz, cy);
                    b.eval(cz, cy);
                    set(Math.max(a.lo, b.lo), Math.max(a.hi, b.hi));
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
            default -> constant(source.minValue(), source.maxValue());
        };
    }

    private static Node mapped(String type, Node in, DensityFunction source) {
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
            default -> constant(source.minValue(), source.maxValue());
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
