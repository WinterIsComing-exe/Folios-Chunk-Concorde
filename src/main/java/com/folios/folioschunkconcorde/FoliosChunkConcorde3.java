package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoWakeScheduler;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.BlockPredicateFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RandomOffsetPlacement;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceWaterDepthFilter;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;
import net.minecraft.world.level.levelgen.synth.PerlinSimplexNoise;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class FoliosChunkConcorde3 {
    private FoliosChunkConcorde3() { }

    public static void clearAllCaches() {
        PlacementStreams.clearCaches();
        FeatureShield.clearCaches();
    }

    /* =========================================================================
     * 1. PLACEMENT STREAMS v4.1 (Lean zero-Stream DFS, no slow biomeGate check)
     * ========================================================================= */
    public static final class PlacementStreams {
        private static final class Plan {
            final boolean allFast;
            final PlacementModifier[] mods;

            Plan(boolean allFast, PlacementModifier[] mods) {
                this.allFast = allFast;
                this.mods = mods;
            }
        }

        private static final AtomicReference<IdentityHashMap<PlacedFeature, Plan>> PLAN_CACHE =
                new AtomicReference<>(new IdentityHashMap<>(256));
        private static volatile String lastFallbackModifier = "none";

        private static final Field F_COUNT = FoliosChunkConcorde1.findField(CountPlacement.class, "count");
        private static final Field F_RARITY = FoliosChunkConcorde1.findField(RarityFilter.class, "chance");
        private static final Field F_HMAP = FoliosChunkConcorde1.findField(HeightmapPlacement.class, "heightmap");
        private static final Field F_HRANGE = FoliosChunkConcorde1.findField(HeightRangePlacement.class, "height");
        private static final Field F_SWDEPTH = FoliosChunkConcorde1.findField(SurfaceWaterDepthFilter.class, "maxWaterDepth");
        private static final Field F_BPRED = FoliosChunkConcorde1.findField(BlockPredicateFilter.class, "predicate");
        private static final Field F_ROFF_XZ = FoliosChunkConcorde1.findField(RandomOffsetPlacement.class, "xzSpread");
        private static final Field F_ROFF_Y = FoliosChunkConcorde1.findField(RandomOffsetPlacement.class, "ySpread");
        private static final Field F_NTHR_LVL = FoliosChunkConcorde1.findField(NoiseThresholdCountPlacement.class, "noiseLevel");
        private static final Field F_NTHR_BELOW = FoliosChunkConcorde1.findField(NoiseThresholdCountPlacement.class, "belowNoise");
        private static final Field F_NTHR_ABOVE = FoliosChunkConcorde1.findField(NoiseThresholdCountPlacement.class, "aboveNoise");
        private static final Field F_NBAS_RATIO = FoliosChunkConcorde1.findField(NoiseBasedCountPlacement.class, "noiseToCountRatio");
        private static final Field F_NBAS_FACTOR = FoliosChunkConcorde1.findField(NoiseBasedCountPlacement.class, "noiseFactor");
        private static final Field F_NBAS_OFFSET = FoliosChunkConcorde1.findField(NoiseBasedCountPlacement.class, "noiseOffset");
        private static final Field F_ESCAN_DIR = FoliosChunkConcorde1.findField(EnvironmentScanPlacement.class, "directionOfSearch");
        private static final Field F_ESCAN_TGT = FoliosChunkConcorde1.findField(EnvironmentScanPlacement.class, "targetCondition");
        private static final Field F_ESCAN_ALL = FoliosChunkConcorde1.findField(EnvironmentScanPlacement.class, "allowedSearchCondition");
        private static final Field F_ESCAN_MAX = FoliosChunkConcorde1.findField(EnvironmentScanPlacement.class, "maxSteps");

        private static final PerlinSimplexNoise BIOME_INFO_NOISE;
        static {
            PerlinSimplexNoise n = null;
            try {
                Field f = FoliosChunkConcorde1.findField(Biome.class, "BIOME_INFO_NOISE");
                if (f != null) n = (PerlinSimplexNoise) f.get(null);
            } catch (Throwable ignored) { }
            BIOME_INFO_NOISE = n;
        }

        private static final ThreadLocal<BlockPos.MutableBlockPos> TL_POS =
                ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

        public static void clearCaches() {
            PLAN_CACHE.set(new IdentityHashMap<>(256));
        }

        public static String diag() {
            return "PlacementStreams(biomeNoise=" + (BIOME_INFO_NOISE != null)
                    + ", escan=" + (F_ESCAN_DIR != null && F_ESCAN_TGT != null)
                    + ", lastFallback=" + lastFallbackModifier + ")";
        }

        private static boolean isModifierFast(PlacementModifier mod) {
            if (mod instanceof InSquarePlacement || mod instanceof BiomeFilter) return true;
            if (mod instanceof RarityFilter) return F_RARITY != null;
            if (mod instanceof HeightmapPlacement) return F_HMAP != null;
            if (mod instanceof CountPlacement) return F_COUNT != null;
            if (mod instanceof HeightRangePlacement) return F_HRANGE != null;
            if (mod instanceof SurfaceWaterDepthFilter) return F_SWDEPTH != null;
            if (mod instanceof BlockPredicateFilter) return F_BPRED != null;
            if (mod instanceof RandomOffsetPlacement) return F_ROFF_XZ != null && F_ROFF_Y != null;
            if (mod instanceof NoiseThresholdCountPlacement) {
                return BIOME_INFO_NOISE != null && F_NTHR_LVL != null && F_NTHR_BELOW != null && F_NTHR_ABOVE != null;
            }
            if (mod instanceof NoiseBasedCountPlacement) {
                return BIOME_INFO_NOISE != null && F_NBAS_RATIO != null && F_NBAS_FACTOR != null && F_NBAS_OFFSET != null;
            }
            if (mod instanceof EnvironmentScanPlacement) {
                return F_ESCAN_DIR != null && F_ESCAN_TGT != null && F_ESCAN_ALL != null && F_ESCAN_MAX != null;
            }
            return false;
        }

        private static Plan classify(PlacedFeature pf, List<PlacementModifier> mods) {
            IdentityHashMap<PlacedFeature, Plan> map = PLAN_CACHE.get();
            Plan p = map.get(pf);
            if (p != null) return p;

            boolean allFast = true;
            int size = mods.size();
            PlacementModifier[] arr = new PlacementModifier[size];
            for (int i = 0; i < size; i++) {
                PlacementModifier m = mods.get(i);
                arr[i] = m;
                if (!isModifierFast(m)) allFast = false;
            }
            Plan created = new Plan(allFast, arr);

            for (int spin = 0; spin < 8; spin++) {
                IdentityHashMap<PlacedFeature, Plan> cur = PLAN_CACHE.get();
                if (cur.size() > 8192) return created;
                IdentityHashMap<PlacedFeature, Plan> next = new IdentityHashMap<>(cur.size() + 16);
                next.putAll(cur);
                next.put(pf, created);
                if (PLAN_CACHE.compareAndSet(cur, next)) break;
            }
            return created;
        }

        /**
         * Returns null when custom feature needs no Geo-Sleep veto -> vanilla runs untouched.
         */
        public static Boolean tryPlaceFast(PlacedFeature self,
                                           Holder<ConfiguredFeature<?, ?>> feature,
                                           List<PlacementModifier> mods,
                                           PlacementContext ctx,
                                           RandomSource random,
                                           BlockPos origin) {
            Plan plan = classify(self, mods);
            Integer wakeMax = GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get();
            int originCrustY = GeoSleepEngine.getSleepingCrustY(ctx.getLevel(), origin);

            if (!plan.allFast) {
                boolean needVeto = wakeMax != null || originCrustY != Integer.MIN_VALUE;
                if (!needVeto) {
                    ConcordeTelemetry.placementCustomBypassed.increment();
                    return null;
                }
            }

            ConcordeTelemetry.placementFastRuns.increment();
            BlockPos.MutableBlockPos mp = TL_POS.get();
            mp.set(origin);
            return evalDfs(feature, plan.mods, 0, ctx, random, mp, origin.getX(), origin.getY(), origin.getZ(),
                    origin.getX() >> 4, origin.getZ() >> 4, originCrustY, wakeMax);
        }

        private static boolean evalDfs(Holder<ConfiguredFeature<?, ?>> feature,
                                       PlacementModifier[] mods, int idx,
                                       PlacementContext ctx, RandomSource random,
                                       BlockPos.MutableBlockPos mp,
                                       int px, int py, int pz,
                                       int originCx, int originCz, int originCrustY,
                                       Integer wakeMax) {
            if (idx >= mods.length) {
                if (wakeMax != null && py > wakeMax) {
                    ConcordeTelemetry.placementYCutoffs.increment();
                    return false;
                }
                int crustY = ((px >> 4) == originCx && (pz >> 4) == originCz)
                        ? originCrustY
                        : GeoSleepEngine.getSleepingCrustY(ctx.getLevel(), px, pz);
                if (crustY != Integer.MIN_VALUE && py < crustY) {
                    ConcordeTelemetry.placementYCutoffs.increment();
                    return false;
                }
                return feature.value().place(ctx.getLevel(), ctx.generator(), random, new BlockPos(px, py, pz));
            }

            PlacementModifier mod = mods[idx];
            try {
                if (mod instanceof InSquarePlacement) {
                    int nx = random.nextInt(16) + px;
                    int nz = random.nextInt(16) + pz;
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, nx, py, nz,
                            originCx, originCz, originCrustY, wakeMax);
                }
                if (mod instanceof BiomeFilter) {
                    Optional<PlacedFeature> top = ctx.topFeature();
                    if (top.isPresent()) {
                        mp.set(px, py, pz);
                        Holder<Biome> biome = ctx.getLevel().getBiome(mp);
                        if (!ctx.generator().getBiomeGenerationSettings(biome).hasFeature(top.get())) {
                            return false;
                        }
                        return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                                originCx, originCz, originCrustY, wakeMax);
                    }
                } else if (mod instanceof RarityFilter && F_RARITY != null) {
                    int chance = F_RARITY.getInt(mod);
                    if (random.nextFloat() >= 1.0F / (float) chance) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, wakeMax);
                } else if (mod instanceof BlockPredicateFilter && F_BPRED != null) {
                    BlockPredicate bp = (BlockPredicate) F_BPRED.get(mod);
                    mp.set(px, py, pz);
                    if (!bp.test(ctx.getLevel(), mp)) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, wakeMax);
                } else if (mod instanceof HeightmapPlacement && F_HMAP != null) {
                    Heightmap.Types hm = (Heightmap.Types) F_HMAP.get(mod);
                    int y = ctx.getHeight(hm, px, pz);
                    if (y == ctx.getMinBuildHeight()) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, y, pz,
                            originCx, originCz, originCrustY, wakeMax);
                } else if (mod instanceof CountPlacement && F_COUNT != null) {
                    IntProvider ip = (IntProvider) F_COUNT.get(mod);
                    int n = ip.sample(random);
                    boolean placed = false;
                    for (int i = 0; i < n; i++) {
                        placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                                originCx, originCz, originCrustY, wakeMax);
                    }
                    return placed;
                } else if (mod instanceof HeightRangePlacement && F_HRANGE != null) {
                    HeightProvider hp = (HeightProvider) F_HRANGE.get(mod);
                    int y = hp.sample(random, ctx);
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, y, pz,
                            originCx, originCz, originCrustY, wakeMax);
                } else if (mod instanceof SurfaceWaterDepthFilter && F_SWDEPTH != null) {
                    int maxDepth = F_SWDEPTH.getInt(mod);
                    int oceanY = ctx.getHeight(Heightmap.Types.OCEAN_FLOOR, px, pz);
                    int surfY = ctx.getHeight(Heightmap.Types.WORLD_SURFACE, px, pz);
                    if (surfY - oceanY > maxDepth) return false;
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, wakeMax);
                } else if (mod instanceof RandomOffsetPlacement && F_ROFF_XZ != null && F_ROFF_Y != null) {
                    IntProvider xz = (IntProvider) F_ROFF_XZ.get(mod);
                    IntProvider yp = (IntProvider) F_ROFF_Y.get(mod);
                    int nx = px + xz.sample(random);
                    int ny = py + yp.sample(random);
                    int nz = pz + xz.sample(random);
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, nx, ny, nz,
                            originCx, originCz, originCrustY, wakeMax);
                } else if (mod instanceof NoiseThresholdCountPlacement && BIOME_INFO_NOISE != null && F_NTHR_LVL != null) {
                    double d = BIOME_INFO_NOISE.getValue((double) px / 200.0, (double) pz / 200.0, false);
                    int n = d < F_NTHR_LVL.getDouble(mod) ? F_NTHR_BELOW.getInt(mod) : F_NTHR_ABOVE.getInt(mod);
                    boolean placed = false;
                    for (int i = 0; i < n; i++) {
                        placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                                originCx, originCz, originCrustY, wakeMax);
                    }
                    return placed;
                } else if (mod instanceof NoiseBasedCountPlacement && BIOME_INFO_NOISE != null && F_NBAS_RATIO != null) {
                    double factor = F_NBAS_FACTOR.getDouble(mod);
                    double d = BIOME_INFO_NOISE.getValue((double) px / factor, (double) pz / factor, false);
                    int n = (int) Math.ceil((d + F_NBAS_OFFSET.getDouble(mod)) * F_NBAS_RATIO.getInt(mod));
                    boolean placed = false;
                    for (int i = 0; i < n; i++) {
                        placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                                originCx, originCz, originCrustY, wakeMax);
                    }
                    return placed;
                } else if (mod instanceof EnvironmentScanPlacement && F_ESCAN_DIR != null) {
                    Direction dir = (Direction) F_ESCAN_DIR.get(mod);
                    BlockPredicate tgt = (BlockPredicate) F_ESCAN_TGT.get(mod);
                    BlockPredicate allow = (BlockPredicate) F_ESCAN_ALL.get(mod);
                    int maxSteps = F_ESCAN_MAX.getInt(mod);
                    WorldGenLevel lvl = ctx.getLevel();
                    if (lvl.isOutsideBuildHeight(py)) return false;
                    mp.set(px, py, pz);
                    if (!allow.test(lvl, mp)) return false;
                    for (int step = 0; step < maxSteps; step++) {
                        if (tgt.test(lvl, mp)) {
                            int fx = mp.getX(), fy = mp.getY(), fz = mp.getZ();
                            return evalDfs(feature, mods, idx + 1, ctx, random, mp, fx, fy, fz,
                                    originCx, originCz, originCrustY, wakeMax);
                        }
                        mp.move(dir);
                        if (lvl.isOutsideBuildHeight(mp.getY())) return false;
                        if (!allow.test(lvl, mp)) break;
                    }
                    if (tgt.test(lvl, mp)) {
                        int fx = mp.getX(), fy = mp.getY(), fz = mp.getZ();
                        return evalDfs(feature, mods, idx + 1, ctx, random, mp, fx, fy, fz,
                                originCx, originCz, originCrustY, wakeMax);
                    }
                    return false;
                }
            } catch (Throwable ignored) {
                ConcordeTelemetry.fallbackErrors.increment();
            }

            ConcordeTelemetry.placementFallbackRuns.increment();
            lastFallbackModifier = mod.getClass().getSimpleName();
            boolean placed = false;
            try (Stream<BlockPos> stream = mod.getPositions(ctx, random, new BlockPos(px, py, pz))) {
                Iterator<BlockPos> it = stream.iterator();
                while (it.hasNext()) {
                    BlockPos np = it.next();
                    placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, np.getX(), np.getY(), np.getZ(),
                            originCx, originCz, originCrustY, wakeMax);
                }
            }
            return placed;
        }
    }

    /* =========================================================================
     * 2. FEATURE SHIELD (FastOreDoPlace, DiskColumns, FastJigsaw)
     * ========================================================================= */
    public static final class FeatureShield {
        public static final ThreadLocal<Boolean> JIGSAW_HIT_THIS_CALL =
                ThreadLocal.withInitial(() -> Boolean.FALSE);

        private static final AtomicReference<IdentityHashMap<OreConfiguration, Predicate<BlockState>>> ORE_PRED_CACHE =
                new AtomicReference<>(new IdentityHashMap<>(64));
        private static final Predicate<BlockState> UNCACHEABLE = s -> true;

        private static final ConcurrentHashMap<StructureTemplate, AtomicReferenceArray<ObjectArrayList<StructureTemplate.StructureBlockInfo>>> JIGSAW_CACHE =
                new ConcurrentHashMap<>(256);

        public static void clearCaches() {
            ORE_PRED_CACHE.set(new IdentityHashMap<>(64));
            JIGSAW_CACHE.clear();
        }

        public static Predicate<BlockState> buildOreTargetPredicate(OreConfiguration cfg) {
            Predicate<BlockState> cached = ORE_PRED_CACHE.get().get(cfg);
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
                    installOrePred(cfg, UNCACHEABLE);
                    return null;
                }
            }
            Predicate<BlockState> combined;
            if (preds.isEmpty()) {
                combined = s -> false;
            } else if (preds.size() == 1) {
                combined = preds.get(0);
            } else {
                @SuppressWarnings("unchecked")
                Predicate<BlockState>[] arr = preds.toArray(new Predicate[0]);
                combined = state -> {
                    for (Predicate<BlockState> p : arr) {
                        if (p.test(state)) return true;
                    }
                    return false;
                };
            }
            installOrePred(cfg, combined);
            return combined;
        }

        private static void installOrePred(OreConfiguration cfg, Predicate<BlockState> pred) {
            for (int spin = 0; spin < 8; spin++) {
                IdentityHashMap<OreConfiguration, Predicate<BlockState>> cur = ORE_PRED_CACHE.get();
                if (cur.size() > 2048) return;
                IdentityHashMap<OreConfiguration, Predicate<BlockState>> next = new IdentityHashMap<>(cur.size() + 8);
                next.putAll(cur);
                next.put(cfg, pred);
                if (ORE_PRED_CACHE.compareAndSet(cur, next)) break;
            }
        }

        public static Boolean tryFastOre(WorldGenLevel level, RandomSource random, OreConfiguration config,
                                         double minX, double maxX, double minZ, double maxZ,
                                         double minY, double maxY, int x, int y, int z,
                                         int width, int height) {
            if (width <= 0 || height <= 0 || (long) width * (long) height * (long) width > 262_144L) {
                return null;
            }
            Predicate<BlockState> targetPred = buildOreTargetPredicate(config);
            if (targetPred == null) return null;

            int maxBx = x + width - 1;
            int maxBy = y + height - 1;
            int maxBz = z + width - 1;
            int secMinX = SectionPos.blockToSectionCoord(x);
            int secMaxX = SectionPos.blockToSectionCoord(maxBx);
            int secMinY = SectionPos.blockToSectionCoord(y);
            int secMaxY = SectionPos.blockToSectionCoord(maxBy);
            int secMinZ = SectionPos.blockToSectionCoord(z);
            int secMaxZ = SectionPos.blockToSectionCoord(maxBz);

            int chunksX = secMaxX - secMinX + 1;
            int chunksZ = secMaxZ - secMinZ + 1;
            int[] chunkCrustY = new int[chunksX * chunksZ];
            boolean anyMatch = false;
            for (int cx = secMinX; cx <= secMaxX; cx++) {
                for (int cz = secMinZ; cz <= secMaxZ; cz++) {
                    if (!level.hasChunk(cx, cz)) return null;
                    ChunkAccess chunk = level.getChunk(cx, cz);
                    int cyVal = GeoSleepEngine.getSleepingCrustY(chunk);
                    chunkCrustY[(cx - secMinX) * chunksZ + (cz - secMinZ)] = cyVal;
                    if (!anyMatch) {
                        for (int sy = secMinY; sy <= secMaxY; sy++) {
                            if (cyVal != Integer.MIN_VALUE && ((sy << 4) + 15) < cyVal) continue;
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
            }
            if (!anyMatch) {
                ConcordeTelemetry.oreSectionsSkipped.increment();
                return Boolean.FALSE;
            }
            ConcordeTelemetry.oreSectionsChecked.increment();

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

            Integer wakeMax = GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get();
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            BitSet done = new BitSet(width * height * width);
            try (BulkSectionAccess access = new BulkSectionAccess(level)) {
                for (int i = 0; i < size; i++) {
                    double rad = spheres[i * 4 + 3];
                    if (rad <= 0.0) continue;
                    double cx = spheres[i * 4];
                    double cy = spheres[i * 4 + 1];
                    double cz = spheres[i * 4 + 2];
                    int x0 = Math.max(Mth.floor(cx - rad), x);
                    int x1 = Math.min(Math.max(Mth.floor(cx + rad), x0), maxBx);
                    int y0 = Math.max(Mth.floor(cy - rad), y);
                    int y1 = Math.min(Math.max(Mth.floor(cy + rad), y0), maxBy);
                    int z0 = Math.max(Mth.floor(cz - rad), z);
                    int z1 = Math.min(Math.max(Mth.floor(cz + rad), z0), maxBz);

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
                        int cRow = (SectionPos.blockToSectionCoord(bx) - secMinX) * chunksZ;

                        for (int by = sy0; by <= sy1; by++) {
                            if (wakeMax != null && by > wakeMax) continue;
                            if (level.isOutsideBuildHeight(by)) continue;
                            double dy = ((double) by + 0.5 - cy) / rad;
                            double remZ = remY - dy * dy;
                            if (remZ <= 0.0) continue;
                            double zSpan = Math.sqrt(remZ) * rad;
                            int sz0 = Math.max(z0, Mth.floor(cz - zSpan));
                            int sz1 = Math.min(z1, Mth.floor(cz + zSpan));
                            if (sz0 > z0) ConcordeTelemetry.oreCornersSkipped.add(sz0 - z0);
                            if (z1 > sz1) ConcordeTelemetry.oreCornersSkipped.add(z1 - sz1);
                            int yStride = (by - y) * width * width + (bx - x);

                            for (int bz = sz0; bz <= sz1; bz++) {
                                double dz = ((double) bz + 0.5 - cz) / rad;
                                if (dz * dz >= remZ) continue;
                                int bit = yStride + (bz - z) * width;
                                if (done.get(bit)) continue;
                                done.set(bit);

                                int crustY = chunkCrustY[cRow + (SectionPos.blockToSectionCoord(bz) - secMinZ)];
                                if (crustY != Integer.MIN_VALUE && by < crustY) continue;

                                mpos.set(bx, by, bz);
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

            int lastCx = Integer.MIN_VALUE, lastCz = Integer.MIN_VALUE;
            int lastCrustY = Integer.MIN_VALUE;
            boolean lastHasChunk = false;

            for (int bx = origin.getX() - radius; bx <= origin.getX() + radius; bx++) {
                int dx = bx - origin.getX();
                int dxSq = dx * dx;
                int cx = bx >> 4;
                for (int bz = origin.getZ() - radius; bz <= origin.getZ() + radius; bz++) {
                    int dz = bz - origin.getZ();
                    if (dxSq + dz * dz > rSq) {
                        ConcordeTelemetry.diskColumnsSkipped.increment();
                        continue;
                    }
                    int cz = bz >> 4;
                    if (cx != lastCx || cz != lastCz) {
                        lastCx = cx;
                        lastCz = cz;
                        lastHasChunk = level.hasChunk(cx, cz);
                        lastCrustY = lastHasChunk
                                ? GeoSleepEngine.getSleepingCrustY(level.getChunk(cx, cz))
                                : Integer.MIN_VALUE;
                    }
                    if (!lastHasChunk) continue;
                    int floorY = lastCrustY != Integer.MIN_VALUE ? Math.max(yMin, lastCrustY) : yMin;
                    boolean colHit = false;
                    for (int by = yMax; by >= floorY; by--) {
                        if (level.isOutsideBuildHeight(by)) continue;
                        mp.set(bx, by, bz);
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

        public static ObjectArrayList<StructureTemplate.StructureBlockInfo> getCachedJigsaw(
                StructureTemplate tpl, BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastJigsaw) return null;
            if (block != Blocks.JIGSAW || settings.getBoundingBox() != null
                    || !settings.getRotationPivot().equals(BlockPos.ZERO)) return null;
            int slot = settings.getRotation().ordinal() * 3 + settings.getMirror().ordinal();
            if (slot < 0 || slot >= 12) return null;
            AtomicReferenceArray<ObjectArrayList<StructureTemplate.StructureBlockInfo>> table = JIGSAW_CACHE.get(tpl);
            if (table == null) {
                ConcordeTelemetry.jigsawCacheMisses.increment();
                return null;
            }
            ObjectArrayList<StructureTemplate.StructureBlockInfo> rel = table.get(slot);
            if (rel == null) {
                ConcordeTelemetry.jigsawCacheMisses.increment();
                return null;
            }
            ConcordeTelemetry.jigsawCacheHits.increment();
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

        public static void storeCachedJigsaw(StructureTemplate tpl, StructurePlaceSettings settings,
                                             BlockPos offset, boolean absolute,
                                             ObjectArrayList<StructureTemplate.StructureBlockInfo> list) {
            if (list == null || settings.getBoundingBox() != null
                    || !settings.getRotationPivot().equals(BlockPos.ZERO)) return;
            if (JIGSAW_CACHE.size() > 4096 && !JIGSAW_CACHE.containsKey(tpl)) return;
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
            AtomicReferenceArray<ObjectArrayList<StructureTemplate.StructureBlockInfo>> table =
                    JIGSAW_CACHE.computeIfAbsent(tpl, k -> new AtomicReferenceArray<>(12));
            table.set(slot, rel);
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
    }
}
