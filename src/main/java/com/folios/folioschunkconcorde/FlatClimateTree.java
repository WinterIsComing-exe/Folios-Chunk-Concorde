package com.folios.folioschunkconcorde;

import net.minecraft.world.level.biome.Climate;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Array-backed copy of the biome parameter R-tree.
 *
 * <p>Traversal order, strict "closer than best" comparisons and the per-thread
 * last-result seed are the same as in {@code Climate.RTree}, so it picks the same
 * leaf as vanilla. The only differences are memory layout and abandoning a
 * distance sum once it can no longer beat the best candidate.
 */
public final class FlatClimateTree {
    /* TEMPORARY A/B switches */
    public static final String AB_SLICE = System.getProperty("concorde.ab.slice", "fullcolumn");
    public static final boolean AB_CLIMATE = !"false".equals(System.getProperty("concorde.ab.climate"));

    private static final int PARAMS = 7;
    private static final int STRIDE = PARAMS * 2;

    private final long[] bounds;
    private final int[] firstChild;
    private final int[] childCount;
    private final Object[] values;
    private final ThreadLocal<Cursor> cursor = ThreadLocal.withInitial(Cursor::new);

    private static final class Cursor {
        final long[] target = new long[PARAMS];
        int leaf = -1;
        long best;
    }

    private FlatClimateTree(long[] bounds, int[] firstChild, int[] childCount, Object[] values) {
        this.bounds = bounds;
        this.firstChild = firstChild;
        this.childCount = childCount;
        this.values = values;
    }

    /** Builds from a {@code Climate.ParameterList}; throws if its layout is not the expected one. */
    public static FlatClimateTree of(Object parameterList) throws ReflectiveOperationException {
        Object tree = read(parameterList, "index");
        // Breadth-first, so that the children of a node are contiguous and keep their order.
        List<Object> nodes = new ArrayList<>();
        nodes.add(read(tree, "root"));
        List<int[]> links = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            Object node = nodes.get(i);
            Field children = FoliosChunkConcorde1.findField(node.getClass(), "children");
            if (children == null) {
                links.add(new int[]{0, 0});
                continue;
            }
            Object[] kids = (Object[]) children.get(node);
            links.add(new int[]{nodes.size(), kids.length});
            for (Object kid : kids) nodes.add(kid);
        }

        int n = nodes.size();
        long[] bounds = new long[n * STRIDE];
        int[] first = new int[n];
        int[] count = new int[n];
        Object[] values = new Object[n];
        for (int i = 0; i < n; i++) {
            Object node = nodes.get(i);
            Object[] space = (Object[]) read(node, "parameterSpace");
            if (space.length != PARAMS) throw new IllegalStateException("parameter count " + space.length);
            for (int p = 0; p < PARAMS; p++) {
                Climate.Parameter parameter = (Climate.Parameter) space[p];
                bounds[i * STRIDE + p * 2] = parameter.min();
                bounds[i * STRIDE + p * 2 + 1] = parameter.max();
            }
            first[i] = links.get(i)[0];
            count[i] = links.get(i)[1];
            if (count[i] == 0) values[i] = read(node, "value");
        }
        return new FlatClimateTree(bounds, first, count, values);
    }

    private static Object read(Object owner, String name) throws ReflectiveOperationException {
        Field field = FoliosChunkConcorde1.findField(owner.getClass(), name);
        if (field == null) throw new NoSuchFieldException(owner.getClass().getName() + "." + name);
        return field.get(owner);
    }

    public Object find(Climate.TargetPoint point) {
        Cursor c = cursor.get();
        long[] t = c.target;
        t[0] = point.temperature();
        t[1] = point.humidity();
        t[2] = point.continentalness();
        t[3] = point.erosion();
        t[4] = point.depth();
        t[5] = point.weirdness();
        t[6] = 0L;
        c.best = c.leaf < 0 ? Long.MAX_VALUE : distance(c.leaf, t, Long.MAX_VALUE);
        if (childCount[0] == 0) {
            c.leaf = 0;
        } else {
            search(0, c);
        }
        return values[c.leaf];
    }

    /**
     * Cross-checks against a linear scan and, where the nearest entry is unique,
     * against vanilla's own lookup.
     */
    public boolean agreesWith(java.util.function.Function<Climate.TargetPoint, Object> vanilla) {
        java.util.Random random = new java.util.Random(0x5EEDL);
        for (int i = 0; i < 64; i++) {
            Climate.TargetPoint point = new Climate.TargetPoint(
                    random.nextInt(30000) - 15000, random.nextInt(30000) - 15000,
                    random.nextInt(30000) - 15000, random.nextInt(30000) - 15000,
                    random.nextInt(30000) - 15000, random.nextInt(30000) - 15000);
            Object found = find(point);
            Cursor c = cursor.get();
            long got = distance(c.leaf, c.target, Long.MAX_VALUE);
            long min = Long.MAX_VALUE;
            int ties = 0;
            for (int node = 0; node < childCount.length; node++) {
                if (childCount[node] != 0) continue;
                long d = distance(node, c.target, Long.MAX_VALUE);
                if (d < min) {
                    min = d;
                    ties = 1;
                } else if (d == min) {
                    ties++;
                }
            }
            if (got != min) return false;
            if (ties == 1 && vanilla.apply(point) != found) return false;
        }
        cursor.remove();
        return true;
    }

    private void search(int node, Cursor c) {
        for (int i = firstChild[node], end = i + childCount[node]; i < end; i++) {
            long d = distance(i, c.target, c.best);
            if (c.best > d) {
                if (childCount[i] == 0) {
                    c.best = d;
                    c.leaf = i;
                } else {
                    search(i, c);
                }
            }
        }
    }

    /** Squared distance to a node's box; returns early (with a value >= limit) once it reaches limit. */
    private long distance(int node, long[] target, long limit) {
        long[] b = bounds;
        long sum = 0L;
        for (int p = 0, o = node * STRIDE; p < PARAMS; p++, o += 2) {
            long value = target[p];
            long above = value - b[o + 1];
            long d = above > 0L ? above : Math.max(b[o] - value, 0L);
            sum += d * d;
            if (sum >= limit) break;
        }
        return sum;
    }
}
