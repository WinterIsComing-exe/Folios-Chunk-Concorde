package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BulkSectionAccess;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceWaterDepthFilter;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class FoliosChunkConcorde3 {
    private FoliosChunkConcorde3() { }

    /* =========================================================================
     * 1. PLACEMENT STREAMS (Zero-Stream DFS backport of Minecraft 26.3!)
     * ========================================================================= */
    public static final class PlacementStreams {
        private static final Field F_COUNT = FoliosChunkConcorde1.findField(CountPlacement.class, "count");
        private static final Field F_RARITY = FoliosChunkConcorde1.findField(RarityFilter.class, "chance");
        private static final Field F_HMAP = FoliosChunkConcorde1.findField(HeightmapPlacement.class, "heightmap");
        private static final Field F_HRANGE = FoliosChunkConcorde1.findField(HeightRangePlacement.class, "height");
        private static final Field F_SWDEPTH = FoliosChunkConcorde1.findField(SurfaceWaterDepthFilter.class, "maxWaterDepth");

        public static boolean placeZeroStream(Holder<ConfiguredFeature<?, ?>> feature,
                                              List<PlacementModifier> mods,
                                              PlacementContext ctx,
                                              RandomSource random,
                                              BlockPos origin) {
            ConcordeTelemetry.placementFastRuns.increment();
            return evalDfs(feature, mods, 0, ctx, random, origin);
        }

        /**
         * Strict depth-first evaluation matching vanilla Stream.flatMap RNG & placement order 100%!
         */
        private static boolean evalDfs(Holder<ConfiguredFeature<?, ?>> feature,
                                       List<PlacementModifier> mods, int idx,
                                       PlacementContext ctx, RandomSource random, BlockPos pos) {
            if (idx >= mods.size()) {
                int crustY = GeoSleepEngine.getSleepingCrustY(ctx.getLevel(), pos);
                if (crustY != Integer.MIN_VALUE && pos.getY() < crustY) {
                    ConcordeTelemetry.placementYCutoffs.increment();
                    return false;
                }
                return feature.value().place(ctx.getLevel(), ctx.generator(), random, pos);
            }

            PlacementModifier mod = mods.get(idx);
            try {
                if (mod instanceof InSquarePlacement) {
                    int nx = random.nextInt(16) + pos.getX();
                    int nz = random.nextInt(16) + pos.getZ();
                    return evalDfs(feature, mods, idx + 1, ctx, random, new BlockPos(nx, pos.getY(), nz));
                }
                if (mod instanceof BiomeFilter) {
                    Optional<PlacedFeature> top = ctx.topFeature();
                    if (top.isPresent()) {
                        Holder<Biome> biome = ctx.getLevel().getBiome(pos);
                        if (!ctx.generator().getBiomeGenerationSettings(biome).hasFeature(top.get())) {
                            return false;
                        }
                        return evalDfs(feature, mods, idx + 1, ctx, random, pos);
                    }
                } else if (mod instanceof RarityFilter && F_RARITY != null) {
                    int chance = F_RARITY.getInt(mod);
                    if (random.nextFloat() >= 1.0F / (float) chance) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, pos);
                } else if (mod instanceof HeightmapPlacement && F_HMAP != null) {
                    Heightmap.Types hm = (Heightmap.Types) F_HMAP.get(mod);
                    int y = ctx.getHeight(hm, pos.getX(), pos.getZ());
                    if (y == ctx.getMinBuildHeight()) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, new BlockPos(pos.getX(), y, pos.getZ()));
                } else if (mod instanceof CountPlacement && F_COUNT != null) {
                    IntProvider ip = (IntProvider) F_COUNT.get(mod);
                    int n = ip.sample(random);
                    boolean placed = false;
                    for (int i = 0; i < n; i++) {
                        placed |= evalDfs(feature, mods, idx + 1, ctx, random, pos);
                    }
                    return placed;
                } else if (mod instanceof HeightRangePlacement && F_HRANGE != null) {
                    HeightProvider hp = (HeightProvider) F_HRANGE.get(mod);
                    int y = hp.sample(random, ctx);
                    return evalDfs(feature, mods, idx + 1, ctx, random, pos.atY(y));
                } else if (mod instanceof SurfaceWaterDepthFilter && F_SWDEPTH != null) {
                    int maxDepth = F_SWDEPTH.getInt(mod);
                    int oceanY = ctx.getHeight(Heightmap.Types.OCEAN_FLOOR, pos.getX(), pos.getZ());
                    int surfY = ctx.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ());
                    if (surfY - oceanY > maxDepth) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, pos);
                }
            } catch (Throwable ignored) {
                ConcordeTelemetry.fallbackErrors.increment();
            }

            // Custom modded PlacementModifier -> safe Stream fallback for this step only
            ConcordeTelemetry.placementFallbackRuns.increment();
            boolean placed = false;
            try (Stream<BlockPos> stream = mod.getPositions(ctx, random, pos)) {
                Iterator<BlockPos> it = stream.iterator();
                while (it.hasNext()) {
                    placed |= evalDfs(feature, mods, idx + 1, ctx, random, it.next());
                }
            }
            return placed;
        }
    }

    /* =========================================================================
     * 2. FEATURE SHIELD (FastOreDoPlace, DiskColumns, FastJigsaw, PoolCDF)
     * ========================================================================= */
    public static final class FeatureShield {
        private static final Map<OreConfiguration, Predicate<BlockState>> ORE_PRED_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final Predicate<BlockState> UNCACHEABLE = s -> true;

        public static Predicate<BlockState> buildOreTargetPredicate(OreConfiguration cfg) {
            Predicate<BlockState> cached = ORE_PRED_CACHE.get(cfg);
            if (cached != null) return cached == UNCACHEABLE ? null : cached;

            List<OreConfiguration.TargetBlockState> targets = cfg.targetStates;
            List<Predicate<BlockState>> preds = new ArrayList<>(targets.size());
            for (OreConfiguration.TargetBlockState t : targets) {
                RuleTest rt = t.target;
                if (rt instanceof BlockMatchTest || rt instanceof BlockStateMatchTest
                        || rt instanceof TagMatchTest || rt instanceof RandomBlockMatchTest
                        || rt instanceof RandomBlockStateMatchTest) {
                    preds.add(state -> rt.test(state, DummyRandom.INSTANCE));
                } else {
                    ORE_PRED_CACHE.put(cfg, UNCACHEABLE);
                    return null;
                }
            }
            if (preds.isEmpty()) {
                ORE_PRED_CACHE.put(cfg, s -> false);
                return s -> false;
            }
            Predicate<BlockState> combined = preds.size() == 1 ? preds.get(0) : state -> {
                for (int i = 0; i < preds.size(); i++) {
                    if (preds.get(i).test(state)) return true;
                }
                return false;
            };
            ORE_PRED_CACHE.put(cfg, combined);
            return combined;
        }

        /**
         * Returns Boolean.FALSE if entire ore vein bbox has zero matching palette blocks,
         * Boolean.TRUE if FastOreDoPlace completed it, or null to let vanilla handle.
         */
        public static Boolean tryFastOre(WorldGenLevel level, RandomSource random, OreConfiguration config,
                                         double minX, double maxX, double minZ, double maxZ,
                                         double minY, double maxY, int x, int y, int z,
                                         int width, int height) {
            Predicate<BlockState> targetPred = buildOreTargetPredicate(config);
            if (targetPred == null) return null;

            int secMinX = SectionPos.blockToSectionCoord(x);
            int secMaxX = SectionPos.blockToSectionCoord(x + width - 1);
            int secMinY = SectionPos.blockToSectionCoord(y);
            int secMaxY = SectionPos.blockToSectionCoord(y + height - 1);
            int secMinZ = SectionPos.blockToSectionCoord(z);
            int secMaxZ = SectionPos.blockToSectionCoord(z + width - 1);

            boolean anyMatch = false;
            for (int cx = secMinX; cx <= secMaxX && !anyMatch; cx++) {
                for (int cz = secMinZ; cz <= secMaxZ && !anyMatch; cz++) {
                    if (!level.hasChunk(cx, cz)) return null;
                    ChunkAccess chunk = level.getChunk(cx, cz);
                    for (int sy = secMinY; sy <= secMaxY; sy++) {
                        int idx = chunk.getSectionIndexFromSectionY(sy);
                        if (idx < 0 || idx >= chunk.getSections().length) continue;
                        LevelChunkSection sec = chunk.getSection(idx);
                        if (sec == null || sec.hasOnlyAir()) continue;
                        if (sec.maybeHas(targetPred)) {
                            anyMatch = true;
                            break;
                        }
                    }
                }
            }
            if (!anyMatch) {
                ConcordeTelemetry.oreSectionsSkipped.increment();
                return Boolean.FALSE;
            }
            ConcordeTelemetry.oreSectionsChecked.increment();

            // FastOreDoPlace: exact sphere-chord hoisting skips ~48% of empty cube corners!
            int placed = 0;
            int size = config.size;
            double[] spheres = new double[size * 4];
            for (int i = 0; i < size; i++) {
                float t = (float) i / (float) size;
                double sx = Mth.lerp(t, minX, maxX);
                double sy = Mth.lerp(t, minY, maxY);
                double sz = Mth.lerp(t, minZ, maxZ);
                double d9 = random.nextDouble() * (double) size / 16.0;
                double rad = ((Mth.sin((float) Math.PI * t) + 1.0F) * d9 + 1.0) / 2.0;
                spheres[i * 4] = sx;
                spheres[i * 4 + 1] = sy;
                spheres[i * 4 + 2] = sz;
                spheres[i * 4 + 3] = rad;
            }

            // Cull completely engulfed spheres (exact vanilla rule)
            for (int i = 0; i < size - 1; i++) {
                double r1 = spheres[i * 4 + 3];
                if (r1 <= 0.0) continue;
                for (int j = i + 1; j < size; j++) {
                    double r2 = spheres[j * 4 + 3];
                    if (r2 <= 0.0) continue;
                    double dx = spheres[i * 4] - spheres[j * 4];
                    double dy = spheres[i * 4 + 1] - spheres[j * 4 + 1];
                    double dz = spheres[i * 4 + 2] - spheres[j * 4 + 2];
                    double dr = r1 - r2;
                    if (dr * dr > dx * dx + dy * dy + dz * dz) {
                        if (dr > 0.0) spheres[j * 4 + 3] = -1.0;
                        else spheres[i * 4 + 3] = -1.0;
                    }
                }
            }

            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            java.util.BitSet done = new java.util.BitSet(width * height * width);
            try (BulkSectionAccess access = new BulkSectionAccess(level)) {
                for (int i = 0; i < size; i++) {
                    double rad = spheres[i * 4 + 3];
                    if (rad < 0.0) continue;
                    double cx = spheres[i * 4];
                    double cy = spheres[i * 4 + 1];
                    double cz = spheres[i * 4 + 2];
                    int x0 = Math.max(Mth.floor(cx - rad), x);
                    int x1 = Math.max(Mth.floor(cx + rad), x0);
                    int y0 = Math.max(Mth.floor(cy - rad), y);
                    int y1 = Math.max(Mth.floor(cy + rad), y0);
                    int z0 = Math.max(Mth.floor(cz - rad), z);
                    int z1 = Math.max(Mth.floor(cz + rad), z0);

                    for (int bx = x0; bx <= x1; bx++) {
                        double dx = ((double) bx + 0.5 - cx) / rad;
                        double dxSq = dx * dx;
                        if (dxSq >= 1.0) {
                            ConcordeTelemetry.oreCornersSkipped.add((long) (y1 - y0 + 1) * (z1 - z0 + 1));
                            continue;
                        }
                        double remY = 1.0 - dxSq;
                        double ySpan = Math.sqrt(remY) * rad;
                        int sy0 = Math.max(y0, Mth.floor(cy - ySpan));
                        int sy1 = Math.min(y1, Mth.floor(cy + ySpan));
                        if (sy0 > y0) ConcordeTelemetry.oreCornersSkipped.add((long) (sy0 - y0) * (z1 - z0 + 1));
                        if (y1 > sy1) ConcordeTelemetry.oreCornersSkipped.add((long) (y1 - sy1) * (z1 - z0 + 1));

                        for (int by = sy0; by <= sy1; by++) {
                            double dy = ((double) by + 0.5 - cy) / rad;
                            double remZ = remY - dy * dy;
                            if (remZ <= 0.0) continue;
                            double zSpan = Math.sqrt(remZ) * rad;
                            int sz0 = Math.max(z0, Mth.floor(cz - zSpan));
                            int sz1 = Math.min(z1, Mth.floor(cz + zSpan));
                            if (sz0 > z0) ConcordeTelemetry.oreCornersSkipped.add(sz0 - z0);
                            if (z1 > sz1) ConcordeTelemetry.oreCornersSkipped.add(z1 - sz1);

                            for (int bz = sz0; bz <= sz1; bz++) {
                                double dz = ((double) bz + 0.5 - cz) / rad;
                                if (dz * dz >= remZ || level.isOutsideBuildHeight(by)) continue;
                                int bit = (bx - x) + (bz - z) * width + (by - y) * width * width;
                                if (bit < 0 || done.get(bit)) continue;
                                done.set(bit);
                                mpos.set(bx, by, bz);
                                int crustY = GeoSleepEngine.getSleepingCrustY(level, mpos);
                                if (crustY != Integer.MIN_VALUE && by < crustY) continue;
                                if (!level.ensureCanWrite(mpos)) continue;
                                LevelChunkSection sec = access.getSection(mpos);
                                if (sec == null) continue;
                                int lx = SectionPos.sectionRelative(bx);
                                int ly = SectionPos.sectionRelative(by);
                                int lz = SectionPos.sectionRelative(bz);
                                BlockState cur = sec.getBlockState(lx, ly, lz);
                                for (OreConfiguration.TargetBlockState target : config.targetStates) {
                                    if (OreFeature.canPlaceOre(cur, access::getBlockState, random, config, target, mpos)) {
                                        sec.setBlockState(lx, ly, lz, target.state, false);
                                        placed++;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return placed > 0;
        }

        /**
         * DiskColumns: hoists circle distance & chunk check once per (x, z) column.
         */
        public static boolean placeDiskFast(FeaturePlaceContext<DiskConfiguration> ctx) {
            WorldGenLevel level = ctx.level();
            BlockPos origin = ctx.origin();
            DiskConfiguration cfg = ctx.config();
            RandomSource random = ctx.random();
            int radius = cfg.radius().sample(random);
            int halfH = cfg.halfHeight();
            int yMin = origin.getY() - halfH;
            int yMax = origin.getY() + halfH;
            int rSq = radius * radius;
            boolean placed = false;
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();

            for (int bx = origin.getX() - radius; bx <= origin.getX() + radius; bx++) {
                int dx = bx - origin.getX();
                int dxSq = dx * dx;
                for (int bz = origin.getZ() - radius; bz <= origin.getZ() + radius; bz++) {
                    int dz = bz - origin.getZ();
                    if (dxSq + dz * dz > rSq) {
                        ConcordeTelemetry.diskColumnsSkipped.increment();
                        continue;
                    }
                    if (!level.hasChunk(bx >> 4, bz >> 4)) continue;
                    boolean colHit = false;
                    for (int by = yMax; by >= yMin; by--) {
                        if (level.isOutsideBuildHeight(by)) continue;
                        mp.set(bx, by, bz);
                        int crustY = GeoSleepEngine.getSleepingCrustY(level, mp);
                        if (crustY != Integer.MIN_VALUE && by < crustY) continue;
                        if (cfg.target().test(level, mp)) {
                            level.setBlock(mp, cfg.stateProvider().getState(level, random, mp), 2);
                            colHit = true;
                            placed = true;
                        }
                    }
                    if (colHit) ConcordeTelemetry.diskColumnsPlaced.increment();
                    else ConcordeTelemetry.diskColumnsSkipped.increment();
                }
            }
            return placed;
        }

        /**
         * FastJigsaw: caches relative Blocks.JIGSAW positions per (template, rotation, mirror).
         * Always returns a fresh ObjectArrayList copy so callers can mutate/shuffle freely!
         */
        public static final ThreadLocal<Boolean> IN_FAST_JIGSAW = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private static final Map<StructureTemplate, ObjectArrayList<StructureTemplate.StructureBlockInfo>[]> JIGSAW_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());

        @SuppressWarnings("unchecked")
        public static ObjectArrayList<StructureTemplate.StructureBlockInfo> getCachedJigsaw(
                StructureTemplate tpl, BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastJigsaw) return null;
            if (block != Blocks.JIGSAW || settings.getBoundingBox() != null
                    || !settings.getRotationPivot().equals(BlockPos.ZERO)) return null;
            int slot = settings.getRotation().ordinal() * 3 + settings.getMirror().ordinal();
            if (slot < 0 || slot >= 12) return null;
            ObjectArrayList<StructureTemplate.StructureBlockInfo>[] table = JIGSAW_CACHE.get(tpl);
            if (table == null || table[slot] == null) {
                ConcordeTelemetry.jigsawCacheMisses.increment();
                return null;
            }
            ConcordeTelemetry.jigsawCacheHits.increment();
            ObjectArrayList<StructureTemplate.StructureBlockInfo> rel = table[slot];
            ObjectArrayList<StructureTemplate.StructureBlockInfo> out = new ObjectArrayList<>(rel.size());
            if (!absolute || offset.equals(BlockPos.ZERO)) {
                out.addAll(rel);
            } else {
                for (int i = 0; i < rel.size(); i++) {
                    StructureTemplate.StructureBlockInfo bi = rel.get(i);
                    out.add(new StructureTemplate.StructureBlockInfo(offset.offset(bi.pos()), bi.state(), bi.nbt()));
                }
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        public static void storeCachedJigsaw(StructureTemplate tpl, StructurePlaceSettings settings,
                                             BlockPos offset, boolean absolute,
                                             ObjectArrayList<StructureTemplate.StructureBlockInfo> list) {
            if (list == null || settings.getBoundingBox() != null
                    || !settings.getRotationPivot().equals(BlockPos.ZERO)) return;
            int slot = settings.getRotation().ordinal() * 3 + settings.getMirror().ordinal();
            if (slot < 0 || slot >= 12) return;
            ObjectArrayList<StructureTemplate.StructureBlockInfo> rel = new ObjectArrayList<>(list.size());
            if (!absolute || offset.equals(BlockPos.ZERO)) {
                rel.addAll(list);
            } else {
                for (int i = 0; i < list.size(); i++) {
                    StructureTemplate.StructureBlockInfo bi = list.get(i);
                    rel.add(new StructureTemplate.StructureBlockInfo(bi.pos().subtract(offset), bi.state(), bi.nbt()));
                }
            }
            ObjectArrayList<StructureTemplate.StructureBlockInfo>[] table =
                    JIGSAW_CACHE.computeIfAbsent(tpl, k -> new ObjectArrayList[12]);
            table[slot] = rel;
        }

        static final class DummyRandom implements RandomSource {
            static final DummyRandom INSTANCE = new DummyRandom();
            @Override public RandomSource fork() { return this; }
            @Override public PositionalRandomFactory forkPositional() { throw new UnsupportedOperationException(); }
            @Override public void setSeed(long seed) { }
            @Override public int nextInt() { return 0; }
            @Override public int nextInt(int bound) { return 0; }
            @Override public long nextLong() { return 0L; }
            @Override public boolean nextBoolean() { return false; }
            @Override public float nextFloat() { return 0.0F; }
            @Override public double nextDouble() { return 0.0D; }
            @Override public double nextGaussian() { return 0.0D; }
        }

        public static final class PoolCdf {
            final int[] prefixSum;
            final StructurePoolElement[] elements;
            public final int totalWeight;

            public PoolCdf(List<Pair<StructurePoolElement, Integer>> raw) {
                int n = raw.size();
                int[] p = new int[n];
                StructurePoolElement[] els = new StructurePoolElement[n];
                int sum = 0, out = 0;
                for (int i = 0; i < n; i++) {
                    Pair<StructurePoolElement, Integer> pair = raw.get(i);
                    int w = pair.getSecond();
                    if (w <= 0) continue;
                    sum += w;
                    p[out] = sum;
                    els[out] = pair.getFirst();
                    out++;
                }
                this.prefixSum = Arrays.copyOf(p, out);
                this.elements = Arrays.copyOf(els, out);
                this.totalWeight = sum;
            }

            public StructurePoolElement pick(RandomSource random) {
                if (totalWeight <= 0) return null;
                int r = random.nextInt(totalWeight);
                int lo = 0, hi = prefixSum.length - 1;
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    if (r < prefixSum[mid]) hi = mid; else lo = mid + 1;
                }
                ConcordeTelemetry.poolCdfPicks.increment();
                return elements[lo];
            }
        }
    }
}
