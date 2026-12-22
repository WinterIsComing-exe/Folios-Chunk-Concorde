package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoWakeScheduler;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.BlockPredicateFilterAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.CountPlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.EnvironmentScanPlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.HeightRangePlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.HeightmapPlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseBasedCountPlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseThresholdCountPlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.RandomOffsetPlacementAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.RarityFilterAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.StructurePlaceSettingsAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.StructureTemplateAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.SurfaceRelativeThresholdFilterAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.SurfaceWaterDepthFilterAccessor;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.FrontAndTop;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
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
import net.minecraft.world.level.levelgen.placement.SurfaceRelativeThresholdFilter;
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
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class FoliosChunkConcorde3 {
    private FoliosChunkConcorde3() { }

    /* =========================================================================
     * 0. ZERO-LOOKUP DUCK INTERFACES (kills COW IdentityHashMap & strong-ref leaks!)
     * ========================================================================= */
    public interface PlacedFeatureDuck {
        Object concorde$getPlan();
        void concorde$setPlan(Object plan);
    }

    public interface OreConfigDuck {
        Predicate<BlockState> concorde$getPred();
        void concorde$setPred(Predicate<BlockState> pred);
    }

    public record JigsawEntry(int epoch, AtomicReferenceArray<ObjectArrayList<StructureTemplate.StructureBlockInfo>> slots) { }

    public interface StructureTemplateDuck {
        JigsawEntry concorde$getJigsaw();
        void concorde$setJigsaw(JigsawEntry entry);
    }

    public static void clearAllCaches() {
        PlacementStreams.clearCaches();
        FeatureShield.clearCaches();
    }

    /* =========================================================================
     * 1. PLACEMENT STREAMS v7.0
     *    - Exact getClass() == checks (no modded subclass hijacking)
     *    - Duck-cached Plan on PlacedFeature (zero table copy/hash)
     *    - Adds SurfaceRelativeThresholdFilter zero-Stream fast path
     *    - Safe 3x3 GeoSleep neighbor veto even for custom modifiers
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

        private static final Set<Class<?>> SEEN_FALLBACKS = ConcurrentHashMap.newKeySet();

        private static final PerlinSimplexNoise BIOME_INFO_NOISE;
        static {
            PerlinSimplexNoise n = null;
            try {
                Field f = FoliosChunkConcorde1.findField(Biome.class, "BIOME_INFO_NOISE");
                if (f != null) n = (PerlinSimplexNoise) f.get(null);
            } catch (Throwable ignored) { }
            BIOME_INFO_NOISE = n;
        }

        private static final ThreadLocal<BlockPos.MutableBlockPos[]> TL_POS_STACK =
                ThreadLocal.withInitial(() -> {
                    BlockPos.MutableBlockPos[] arr = new BlockPos.MutableBlockPos[16];
                    for (int i = 0; i < arr.length; i++) arr[i] = new BlockPos.MutableBlockPos();
                    return arr;
                });
        private static final ThreadLocal<int[]> TL_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

        public static void clearCaches() {
            SEEN_FALLBACKS.clear();
        }

        public static String diag() {
            String fb = "none";
            if (!SEEN_FALLBACKS.isEmpty()) {
                StringJoiner sj = new StringJoiner(",");
                int n = 0;
                for (Class<?> c : SEEN_FALLBACKS) {
                    if (n++ >= 6) break;
                    sj.add(c.getSimpleName());
                }
                fb = sj.toString();
            }
            return "PlacementStreams(biomeNoise=" + (BIOME_INFO_NOISE != null)
                    + ", accessors=true, exactCls=true, lastFallback=" + fb + ")";
        }

        private static boolean isModifierFast(PlacementModifier mod) {
            if (mod == null) return false;
            Class<?> cls = mod.getClass();
            if (cls == InSquarePlacement.class
                    || cls == BiomeFilter.class
                    || cls == RarityFilter.class
                    || cls == HeightmapPlacement.class
                    || cls == CountPlacement.class
                    || cls == HeightRangePlacement.class
                    || cls == SurfaceWaterDepthFilter.class
                    || cls == SurfaceRelativeThresholdFilter.class
                    || cls == BlockPredicateFilter.class
                    || cls == RandomOffsetPlacement.class
                    || cls == EnvironmentScanPlacement.class) {
                return true;
            }
            if (cls == NoiseThresholdCountPlacement.class || cls == NoiseBasedCountPlacement.class) {
                return BIOME_INFO_NOISE != null;
            }
            return false;
        }

        private static Plan classify(PlacedFeature pf, List<PlacementModifier> mods) {
            if ((Object) pf instanceof PlacedFeatureDuck duck) {
                Object cached = duck.concorde$getPlan();
                if (cached instanceof Plan p) return p;
                Plan created = buildPlan(mods);
                duck.concorde$setPlan(created);
                return created;
            }
            return buildPlan(mods);
        }

        private static Plan buildPlan(List<PlacementModifier> mods) {
            boolean allFast = true;
            int size = mods.size();
            PlacementModifier[] arr = new PlacementModifier[size];
            for (int i = 0; i < size; i++) {
                PlacementModifier m = mods.get(i);
                arr[i] = m;
                if (!isModifierFast(m)) allFast = false;
            }
            return new Plan(allFast, arr);
        }

        private static boolean hasSleepingNeighbor(WorldGenLevel level, int cx, int cz) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (level.hasChunk(cx + dx, cz + dz)
                            && GeoSleepEngine.getSleepingCrustY(level.getChunk(cx + dx, cz + dz)) != Integer.MIN_VALUE) {
                        return true;
                    }
                }
            }
            return false;
        }

        public static Boolean tryPlaceFast(PlacedFeature self,
                                           Holder<ConfiguredFeature<?, ?>> feature,
                                           List<PlacementModifier> mods,
                                           PlacementContext ctx,
                                           RandomSource random,
                                           BlockPos origin) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            Integer wakeMax = GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get();
            boolean geo = cfg.geoSleepEnabled;
            int originCx = origin.getX() >> 4;
            int originCz = origin.getZ() >> 4;
            int originCrustY = geo ? GeoSleepEngine.getSleepingCrustY(ctx.getLevel(), origin) : Integer.MIN_VALUE;

            // If placementStreams is OFF, only run when wakeMax veto is active.
            if (!cfg.placementStreams && wakeMax == null) return null;

            Plan plan = classify(self, mods);
            if (!plan.allFast) {
                boolean needVeto = wakeMax != null
                        || originCrustY != Integer.MIN_VALUE
                        || (geo && hasSleepingNeighbor(ctx.getLevel(), originCx, originCz));
                if (!needVeto) {
                    ConcordeTelemetry.placementCustomBypassed.increment();
                    return null;
                }
                ConcordeTelemetry.placementCustomBypassed.increment();
            } else {
                ConcordeTelemetry.placementFastRuns.increment();
            }

            int[] depthBox = TL_DEPTH.get();
            int depth = depthBox[0];
            BlockPos.MutableBlockPos[] stack = TL_POS_STACK.get();
            BlockPos.MutableBlockPos mp = depth < stack.length ? stack[depth] : new BlockPos.MutableBlockPos();
            depthBox[0] = depth + 1;
            try {
                mp.set(origin);
                return evalDfs(feature, plan.mods, 0, ctx, random, mp,
                        origin.getX(), origin.getY(), origin.getZ(),
                        originCx, originCz, originCrustY, geo, wakeMax);
            } finally {
                depthBox[0] = depth;
            }
        }

        private static boolean evalDfs(Holder<ConfiguredFeature<?, ?>> feature,
                                       PlacementModifier[] mods, int idx,
                                       PlacementContext ctx, RandomSource random,
                                       BlockPos.MutableBlockPos mp,
                                       int px, int py, int pz,
                                       int originCx, int originCz, int originCrustY,
                                       boolean geo, Integer wakeMax) {
            if (idx >= mods.length) {
                if (wakeMax != null && py > wakeMax) {
                    ConcordeTelemetry.placementYCutoffs.increment();
                    return false;
                }
                if (geo) {
                    int crustY = ((px >> 4) == originCx && (pz >> 4) == originCz)
                            ? originCrustY
                            : GeoSleepEngine.getSleepingCrustY(ctx.getLevel(), px, pz);
                    if (crustY != Integer.MIN_VALUE && py < crustY) {
                        ConcordeTelemetry.placementYCutoffs.increment();
                        return false;
                    }
                }
                return feature.value().place(ctx.getLevel(), ctx.generator(), random, new BlockPos(px, py, pz));
            }

            PlacementModifier mod = mods[idx];
            Class<?> cls = mod.getClass();
            if (cls == InSquarePlacement.class) {
                int nx = random.nextInt(16) + px;
                int nz = random.nextInt(16) + pz;
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, nx, py, nz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            }
            if (cls == BiomeFilter.class) {
                Optional<PlacedFeature> top = ctx.topFeature();
                if (top.isPresent()) {
                    mp.set(px, py, pz);
                    Holder<Biome> biome = ctx.getLevel().getBiome(mp);
                    if (!ctx.generator().getBiomeGenerationSettings(biome).hasFeature(top.get())) {
                        return false;
                    }
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, geo, wakeMax);
                }
                // Let vanilla handle absent topFeature without polluting SEEN_FALLBACKS.
                boolean placed = false;
                try (Stream<BlockPos> stream = mod.getPositions(ctx, random, new BlockPos(px, py, pz))) {
                    Iterator<BlockPos> it = stream.iterator();
                    while (it.hasNext()) {
                        BlockPos np = it.next();
                        placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp,
                                np.getX(), np.getY(), np.getZ(),
                                originCx, originCz, originCrustY, geo, wakeMax);
                    }
                }
                return placed;
            } else if (cls == RarityFilter.class) {
                int chance = ((RarityFilterAccessor) mod).concorde$getChance();
                if (random.nextFloat() >= 1.0F / (float) chance) return false;
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == BlockPredicateFilter.class) {
                BlockPredicate bp = ((BlockPredicateFilterAccessor) mod).concorde$getPredicate();
                mp.set(px, py, pz);
                if (!bp.test(ctx.getLevel(), mp)) return false;
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == HeightmapPlacement.class) {
                Heightmap.Types hm = ((HeightmapPlacementAccessor) mod).concorde$getHeightmap();
                int y = ctx.getHeight(hm, px, pz);
                if (y <= ctx.getMinBuildHeight()) return false;
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, y, pz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == CountPlacement.class) {
                int n = ((CountPlacementAccessor) mod).concorde$getCount().sample(random);
                boolean placed = false;
                for (int i = 0; i < n; i++) {
                    placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, geo, wakeMax);
                }
                return placed;
            } else if (cls == HeightRangePlacement.class) {
                int y = ((HeightRangePlacementAccessor) mod).concorde$getHeight().sample(random, ctx);
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, y, pz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == SurfaceWaterDepthFilter.class) {
                int maxDepth = ((SurfaceWaterDepthFilterAccessor) mod).concorde$getMaxWaterDepth();
                int oceanY = ctx.getHeight(Heightmap.Types.OCEAN_FLOOR, px, pz);
                int surfY = ctx.getHeight(Heightmap.Types.WORLD_SURFACE, px, pz);
                if (surfY - oceanY > maxDepth) return false;
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == SurfaceRelativeThresholdFilter.class) {
                SurfaceRelativeThresholdFilterAccessor acc = (SurfaceRelativeThresholdFilterAccessor) mod;
                int surfY = ctx.getHeight(acc.concorde$getHeightmap(), px, pz);
                long lo = (long) surfY + (long) acc.concorde$getMinInclusive();
                long hi = (long) surfY + (long) acc.concorde$getMaxInclusive();
                long ly = py;
                if (lo > ly || ly > hi) return false;
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == RandomOffsetPlacement.class) {
                RandomOffsetPlacementAccessor acc = (RandomOffsetPlacementAccessor) mod;
                int nx = px + acc.concorde$getXzSpread().sample(random);
                int ny = py + acc.concorde$getYSpread().sample(random);
                int nz = pz + acc.concorde$getXzSpread().sample(random);
                return evalDfs(feature, mods, idx + 1, ctx, random, mp, nx, ny, nz,
                        originCx, originCz, originCrustY, geo, wakeMax);
            } else if (cls == NoiseThresholdCountPlacement.class && BIOME_INFO_NOISE != null) {
                NoiseThresholdCountPlacementAccessor acc = (NoiseThresholdCountPlacementAccessor) mod;
                double d = BIOME_INFO_NOISE.getValue((double) px / 200.0, (double) pz / 200.0, false);
                int n = d < acc.concorde$getNoiseLevel() ? acc.concorde$getBelowNoise() : acc.concorde$getAboveNoise();
                boolean placed = false;
                for (int i = 0; i < n; i++) {
                    placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, geo, wakeMax);
                }
                return placed;
            } else if (cls == NoiseBasedCountPlacement.class && BIOME_INFO_NOISE != null) {
                NoiseBasedCountPlacementAccessor acc = (NoiseBasedCountPlacementAccessor) mod;
                double factor = acc.concorde$getNoiseFactor();
                double d = BIOME_INFO_NOISE.getValue((double) px / factor, (double) pz / factor, false);
                int n = (int) Math.ceil((d + acc.concorde$getNoiseOffset()) * acc.concorde$getNoiseToCountRatio());
                boolean placed = false;
                for (int i = 0; i < n; i++) {
                    placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp, px, py, pz,
                            originCx, originCz, originCrustY, geo, wakeMax);
                }
                return placed;
            } else if (cls == EnvironmentScanPlacement.class) {
                EnvironmentScanPlacementAccessor acc = (EnvironmentScanPlacementAccessor) mod;
                Direction dir = acc.concorde$getDirectionOfSearch();
                BlockPredicate tgt = acc.concorde$getTargetCondition();
                BlockPredicate allow = acc.concorde$getAllowedSearchCondition();
                int maxSteps = acc.concorde$getMaxSteps();
                WorldGenLevel lvl = ctx.getLevel();
                if (lvl.isOutsideBuildHeight(py)) return false;
                mp.set(px, py, pz);
                if (!allow.test(lvl, mp)) return false;
                for (int step = 0; step < maxSteps; step++) {
                    if (tgt.test(lvl, mp)) {
                        int fx = mp.getX(), fy = mp.getY(), fz = mp.getZ();
                        return evalDfs(feature, mods, idx + 1, ctx, random, mp, fx, fy, fz,
                                originCx, originCz, originCrustY, geo, wakeMax);
                    }
                    mp.move(dir);
                    if (lvl.isOutsideBuildHeight(mp.getY())) return false;
                    if (!allow.test(lvl, mp)) break;
                }
                if (tgt.test(lvl, mp)) {
                    int fx = mp.getX(), fy = mp.getY(), fz = mp.getZ();
                    return evalDfs(feature, mods, idx + 1, ctx, random, mp, fx, fy, fz,
                            originCx, originCz, originCrustY, geo, wakeMax);
                }
                return false;
            }

            ConcordeTelemetry.placementFallbackRuns.increment();
            if (SEEN_FALLBACKS.size() < 16) {
                SEEN_FALLBACKS.add(cls);
            }
            boolean placed = false;
            try (Stream<BlockPos> stream = mod.getPositions(ctx, random, new BlockPos(px, py, pz))) {
                Iterator<BlockPos> it = stream.iterator();
                while (it.hasNext()) {
                    BlockPos np = it.next();
                    placed |= evalDfs(feature, mods, idx + 1, ctx, random, mp,
                            np.getX(), np.getY(), np.getZ(),
                            originCx, originCz, originCrustY, geo, wakeMax);
                }
            }
            return placed;
        }
    }

    /* =========================================================================
     * 2. FEATURE SHIELD v7.0
     *    - FastOre: re-entrancy-safe OreScratch stack, word-bounded long[] done,
     *      zero BulkSectionAccess on noAirDiscard, hoisted neighborGetter, exact RuleTest cls,
     *      single-target unroll, wake-replay light tracking
     *    - DiskColumns: vanilla (bx,bz) order, ensureCanWrite, WAKE_REPLAY_MAX_Y, maxY guard
     *    - FastJigsaw: StructureTemplateDuck + epoch + multi-palette guard + NBT .copy()
     *    - fastCanAttach: single ORIENTATION read, opposite-face reject first
     * ========================================================================= */
    public static final class FeatureShield {
        private static final ClassValue<Boolean> DYN_LIGHT=new ClassValue<>(){protected Boolean computeValue(Class<?> c){try{return !c.getMethod("getLightEmission",BlockState.class,net.minecraft.world.level.BlockGetter.class,BlockPos.class).getDeclaringClass().isInterface();}catch(Throwable t){return false;}}};
        public static boolean hasDynamicLight(Block b){return DYN_LIGHT.get(b.getClass());}
        private static final Predicate<BlockState> UNCACHEABLE = s -> true;
        private static final AtomicInteger JIGSAW_EPOCH = new AtomicInteger(1);

        private static final class OreScratch {
            double[] spheres = new double[64 * 4];
            int[] chunkCrustY = new int[16];
            byte[] canWrite = new byte[16];
            byte[] secMatch = new byte[16 * 8];
            ChunkAccess[] chunks = new ChunkAccess[16];
            long[] done = new long[64]; // 4,096 bits fixed; overflow uses local temp array!
            final BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();

            void ensureSpheres(int size) {
                int need = size * 4;
                if (spheres.length < need) spheres = new double[need];
            }

            void ensureGrid(int chunkCount, int secTotal) {
                if (chunkCrustY.length < chunkCount) {
                    chunkCrustY = new int[chunkCount];
                    canWrite = new byte[chunkCount];
                    chunks = new ChunkAccess[chunkCount];
                }
                if (secMatch.length < secTotal) {
                    secMatch = new byte[secTotal];
                }
            }
        }

        private static final ThreadLocal<OreScratch[]> TL_ORE_STACK = ThreadLocal.withInitial(() -> {
            OreScratch[] arr = new OreScratch[4];
            for (int i = 0; i < arr.length; i++) arr[i] = new OreScratch();
            return arr;
        });
        private static final ThreadLocal<int[]> TL_ORE_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

        public static void clearCaches() {
            JIGSAW_EPOCH.incrementAndGet();
        }

        public static Predicate<BlockState> buildOreTargetPredicate(OreConfiguration cfg) {
            if ((Object) cfg instanceof OreConfigDuck duck) {
                Predicate<BlockState> cached = duck.concorde$getPred();
                if (cached != null) return cached == UNCACHEABLE ? null : cached;
                Predicate<BlockState> built = computeOrePred(cfg);
                duck.concorde$setPred(built == null ? UNCACHEABLE : built);
                return built;
            }
            return computeOrePred(cfg);
        }

        private static Predicate<BlockState> computeOrePred(OreConfiguration cfg) {
            List<OreConfiguration.TargetBlockState> targets = cfg.targetStates;
            List<Predicate<BlockState>> preds = new ArrayList<>(targets.size());
            for (OreConfiguration.TargetBlockState t : targets) {
                RuleTest rt = t.target;
                if (rt == null) return null;
                Class<?> cls = rt.getClass();
                if (cls == BlockMatchTest.class || cls == BlockStateMatchTest.class
                        || cls == TagMatchTest.class || cls == RandomBlockMatchTest.class
                        || cls == RandomBlockStateMatchTest.class) {
                    preds.add(state -> rt.test(state, DummyRandom.INSTANCE));
                } else {
                    return null;
                }
            }
            if (preds.isEmpty()) return s -> false;
            if (preds.size() == 1) return preds.get(0);
            @SuppressWarnings("unchecked")
            Predicate<BlockState>[] arr = preds.toArray(new Predicate[0]);
            return state -> {
                for (Predicate<BlockState> p : arr) {
                    if (p.test(state)) return true;
                }
                return false;
            };
        }

        public static Boolean tryFastOre(WorldGenLevel level, RandomSource random, OreConfiguration config,
                                         double minX, double maxX, double minZ, double maxZ,
                                         double minY, double maxY, int x, int y, int z,
                                         int width, int height) {
            if (width <= 0 || height <= 0 || (long) width * (long) height * (long) width > 262_144L) {
                return null;
            }
            ConfigSnapshot cfg = ConcordeConfig.current();
            Integer wakeMax = GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get();
            if (!cfg.fastOre && wakeMax == null) return null;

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
            int secsY = secMaxY - secMinY + 1;
            int chunkCount = chunksX * chunksZ;
            int secTotal = chunkCount * secsY;

            boolean geoSleep = cfg.geoSleepEnabled;
            int[] depthBox = TL_ORE_DEPTH.get();
            int depth = depthBox[0];
            OreScratch[] stack = TL_ORE_STACK.get();
            OreScratch scratch = depth < stack.length ? stack[depth] : new OreScratch();
            depthBox[0] = depth + 1;
            try {
                scratch.ensureGrid(chunkCount, secTotal);
                int[] chunkCrustY = scratch.chunkCrustY;
                byte[] canWrite = scratch.canWrite;
                byte[] secMatch = scratch.secMatch;
                ChunkAccess[] chunks = scratch.chunks;
                Arrays.fill(canWrite, 0, chunkCount, (byte) 0);
                Arrays.fill(secMatch, 0, secTotal, (byte) 0);

                boolean anyMatch = false;
                for (int cx = secMinX; cx <= secMaxX; cx++) {
                    int cRow = (cx - secMinX) * chunksZ;
                    for (int cz = secMinZ; cz <= secMaxZ; cz++) {
                        if (!level.hasChunk(cx, cz)) return null;
                        int cIdx = cRow + (cz - secMinZ);
                        ChunkAccess chunk = level.getChunk(cx, cz);
                        chunks[cIdx] = chunk;
                        int cyVal = geoSleep ? GeoSleepEngine.getSleepingCrustY(chunk) : Integer.MIN_VALUE;
                        chunkCrustY[cIdx] = cyVal;
                        int sBase = cIdx * secsY;
                        if (!anyMatch) {
                            for (int sy = secMinY; sy <= secMaxY; sy++) {
                                int sPos = sBase + (sy - secMinY);
                                if (cyVal != Integer.MIN_VALUE && ((sy << 4) + 15) < cyVal) {
                                    secMatch[sPos] = 1;
                                    continue;
                                }
                                if (wakeMax != null && (sy << 4) > wakeMax) {
                                    secMatch[sPos] = 1;
                                    continue;
                                }
                                int idx = chunk.getSectionIndexFromSectionY(sy);
                                if (idx < 0 || idx >= chunk.getSections().length) {
                                    secMatch[sPos] = 1;
                                    continue;
                                }
                                LevelChunkSection sec = chunk.getSection(idx);
                                if (sec == null || sec.hasOnlyAir() || !sec.maybeHas(targetPred)) {
                                    secMatch[sPos] = 1;
                                    continue;
                                }
                                secMatch[sPos] = 2;
                                anyMatch = true;
                                break;
                            }
                        }
                    }
                }

                int size = config.size;
                if (!anyMatch) {
                    for (int i = 0; i < size; i++) random.nextDouble();
                    ConcordeTelemetry.oreSectionsSkipped.increment();
                    return Boolean.FALSE;
                }
                ConcordeTelemetry.oreSectionsChecked.increment();

                boolean noAirDiscard = config.discardChanceOnAirExposure <= 0.0F;
                if (noAirDiscard) ConcordeTelemetry.oreAirBypassed.increment();

                scratch.ensureSpheres(size);
                double[] spheres = scratch.spheres;
                for (int i = 0; i < size; i++) {
                    float t = (float) i / (float) size;
                    double sx = Mth.lerp((double) t, minX, maxX);
                    double sy = Mth.lerp((double) t, minY, maxY);
                    double sz = Mth.lerp((double) t, minZ, maxZ);
                    double d9 = random.nextDouble() * (double) size / 16.0;
                    double rad = ((double) (Mth.sin((float) Math.PI * t) + 1.0F) * d9 + 1.0) / 2.0;
                    int off = i * 4;
                    spheres[off] = sx;
                    spheres[off + 1] = sy;
                    spheres[off + 2] = sz;
                    spheres[off + 3] = rad;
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

                int totalBits = width * height * width;
                int words = (totalBits + 63) >>> 6;
                long[] done;
                if (words <= scratch.done.length) {
                    done = scratch.done;
                    Arrays.fill(done, 0, words, 0L);
                } else {
                    done = new long[words]; // Rare giant vein: do NOT bloat TL array forever!
                }

                List<OreConfiguration.TargetBlockState> targets = config.targetStates;
                int targetCount = targets.size();
                OreConfiguration.TargetBlockState t0 = targetCount == 1 ? targets.get(0) : null;
                boolean dbg = cfg.debugCounters;
                BlockPos.MutableBlockPos mpos = scratch.mpos;
                int placed = 0;
                int lastSecX = Integer.MIN_VALUE, lastSecY = Integer.MIN_VALUE, lastSecZ = Integer.MIN_VALUE;
                LevelChunkSection lastSec = null;

                // Skip BulkSectionAccess allocation completely when noAirDiscard == true!
                BulkSectionAccess access = noAirDiscard ? null : new BulkSectionAccess(level);
                Function<BlockPos, BlockState> neighborGetter = access != null ? access::getBlockState : null;
                try {
                    for (int i = 0; i < size; i++) {
                        int off = i * 4;
                        double rad = spheres[off + 3];
                        if (rad <= 0.0) continue;
                        double cx = spheres[off];
                        double cy = spheres[off + 1];
                        double cz = spheres[off + 2];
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
                                if (dbg) ConcordeTelemetry.oreCornersSkipped.add((long) (y1 - y0 + 1) * (z1 - z0 + 1));
                                continue;
                            }
                            double ySpan = Math.sqrt(1.0 - dxSq) * rad;
                            int sy0 = Math.max(y0, Mth.floor(cy - ySpan) - 1);
                            int sy1 = Math.min(y1, Mth.floor(cy + ySpan) + 1);
                            int scx = SectionPos.blockToSectionCoord(bx);
                            int cRow = (scx - secMinX) * chunksZ;

                            for (int by = sy0; by <= sy1; by++) {
                                if (wakeMax != null && by > wakeMax) continue;
                                if (level.isOutsideBuildHeight(by)) continue;
                                double dy = ((double) by + 0.5 - cy) / rad;
                                double dxySq = dxSq + dy * dy;
                                if (dxySq >= 1.0) continue;
                                double zSpan = Math.sqrt(1.0 - dxySq) * rad;
                                int sz0 = Math.max(z0, Mth.floor(cz - zSpan) - 1);
                                int sz1 = Math.min(z1, Mth.floor(cz + zSpan) + 1);
                                int scy = SectionPos.blockToSectionCoord(by);
                                int sOffY = scy - secMinY;
                                int yStride = (by - y) * width * width + (bx - x);

                                for (int bz = sz0; bz <= sz1; bz++) {
                                    double dz = ((double) bz + 0.5 - cz) / rad;
                                    if (dxySq + dz * dz >= 1.0) continue;
                                    int bit = yStride + (bz - z) * width;
                                    int wIdx = bit >>> 6;
                                    long bMask = 1L << (bit & 63);
                                    if ((done[wIdx] & bMask) != 0L) continue;
                                    done[wIdx] |= bMask;

                                    int scz = SectionPos.blockToSectionCoord(bz);
                                    int cIdx = cRow + (scz - secMinZ);
                                    if (geoSleep) {
                                        int crustY = chunkCrustY[cIdx];
                                        if (crustY != Integer.MIN_VALUE && by < crustY) continue;
                                    }

                                    byte cw = canWrite[cIdx];
                                    if (cw == 0) {
                                        mpos.set(bx, by, bz);
                                        cw = level.ensureCanWrite(mpos) ? (byte) 2 : (byte) 1;
                                        canWrite[cIdx] = cw;
                                    }
                                    if (cw == 1) continue;

                                    int sPos = cIdx * secsY + sOffY;
                                    byte sm = secMatch[sPos];
                                    if (sm == 0) {
                                        ChunkAccess ch = chunks[cIdx];
                                        int sIdx = ch.getSectionIndexFromSectionY(scy);
                                        if (sIdx < 0 || sIdx >= ch.getSections().length) {
                                            sm = 1;
                                        } else {
                                            LevelChunkSection sCheck = ch.getSection(sIdx);
                                            sm = (sCheck == null || sCheck.hasOnlyAir() || !sCheck.maybeHas(targetPred))
                                                    ? (byte) 1 : (byte) 2;
                                        }
                                        secMatch[sPos] = sm;
                                    }
                                    if (sm == 1) continue;

                                    LevelChunkSection sec;
                                    if (scx == lastSecX && scy == lastSecY && scz == lastSecZ && lastSec != null) {
                                        sec = lastSec;
                                    } else {
                                        ChunkAccess ch = chunks[cIdx];
                                        int sIdx = ch.getSectionIndexFromSectionY(scy);
                                        sec = (sIdx >= 0 && sIdx < ch.getSections().length) ? ch.getSection(sIdx) : null;
                                        lastSecX = scx;
                                        lastSecY = scy;
                                        lastSecZ = scz;
                                        lastSec = sec;
                                    }
                                    if (sec == null) continue;

                                    int lx = SectionPos.sectionRelative(bx);
                                    int ly = SectionPos.sectionRelative(by);
                                    int lz = SectionPos.sectionRelative(bz);
                                    BlockState cur = sec.getBlockState(lx, ly, lz);
                                    if (noAirDiscard) {
                                        if (t0 != null) {
                                            if (t0.target.test(cur, random)) {
                                                sec.setBlockState(lx, ly, lz, t0.state, false);
                                                if (wakeMax != null) {
                                                    mpos.set(bx, by, bz);
                                                    if (t0.state.getLightEmission(level, mpos) > 0) {
                                                        GeoWakeScheduler.recordWakeLight(mpos);
                                                    }
                                                }
                                                placed++;
                                            }
                                        } else {
                                            for (int ti = 0; ti < targetCount; ti++) {
                                                OreConfiguration.TargetBlockState target = targets.get(ti);
                                                if (target.target.test(cur, random)) {
                                                    sec.setBlockState(lx, ly, lz, target.state, false);
                                                    if (wakeMax != null) {
                                                        mpos.set(bx, by, bz);
                                                        if (target.state.getLightEmission(level, mpos) > 0) {
                                                            GeoWakeScheduler.recordWakeLight(mpos);
                                                        }
                                                    }
                                                    placed++;
                                                    break;
                                                }
                                            }
                                        }
                                    } else {
                                        mpos.set(bx, by, bz);
                                        for (int ti = 0; ti < targetCount; ti++) {
                                            OreConfiguration.TargetBlockState target = targets.get(ti);
                                            if (OreFeature.canPlaceOre(cur, neighborGetter, random, config, target, mpos)) {
                                                sec.setBlockState(lx, ly, lz, target.state, false);
                                                if (wakeMax != null && target.state.getLightEmission(level, mpos) > 0) {
                                                    GeoWakeScheduler.recordWakeLight(mpos);
                                                }
                                                placed++;
                                                break;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    if (access != null) access.close();
                }
                return placed > 0;
            } finally {
                depthBox[0] = depth;
            }
        }

        public static Boolean tryPlaceDiskSleeping(FeaturePlaceContext<DiskConfiguration> ctx) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            Integer wakeMax = GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get();
            if (!cfg.geoSleepEnabled && wakeMax == null) return null;
            WorldGenLevel level = ctx.level();
            BlockPos origin = ctx.origin();
            if (wakeMax == null && GeoSleepEngine.getSleepingCrustY(level, origin) == Integer.MIN_VALUE) return null;

            DiskConfiguration diskCfg = ctx.config();
            RandomSource random = ctx.random();
            int radius = diskCfg.radius().sample(random);
            int halfH = diskCfg.halfHeight();
            int yMin = origin.getY() - halfH;
            int yMax = origin.getY() + halfH;
            int maxBuildY = level.getMaxBuildHeight() - 1;
            int rSq = radius * radius;
            boolean placed = false;
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            BlockPos.MutableBlockPos abovePos = new BlockPos.MutableBlockPos();

            int lastCx = Integer.MIN_VALUE, lastCz = Integer.MIN_VALUE;
            int lastCrustY = Integer.MIN_VALUE;
            ChunkAccess lastChunk = null;

            // Vanilla order: bx outer, bz inner!
            for (int bx = origin.getX() - radius; bx <= origin.getX() + radius; bx++) {
                int dx = bx - origin.getX();
                int cx = bx >> 4;
                for (int bz = origin.getZ() - radius; bz <= origin.getZ() + radius; bz++) {
                    int dz = bz - origin.getZ();
                    if (dx * dx + dz * dz > rSq) continue;
                    int cz = bz >> 4;
                    if (cx != lastCx || cz != lastCz) {
                        lastCx = cx;
                        lastCz = cz;
                        lastChunk = level.hasChunk(cx, cz) ? level.getChunk(cx, cz) : null;
                        lastCrustY = (lastChunk != null && cfg.geoSleepEnabled)
                                ? GeoSleepEngine.getSleepingCrustY(lastChunk)
                                : Integer.MIN_VALUE;
                    }
                    if (lastChunk == null) continue;
                    int floorY = lastCrustY != Integer.MIN_VALUE ? Math.max(yMin, lastCrustY) : yMin;
                    int topY = wakeMax != null ? Math.min(yMax, wakeMax) : yMax;
                    boolean colHit = false;
                    for (int by = topY; by >= floorY; by--) {
                        if (level.isOutsideBuildHeight(by)) continue;
                        mp.set(bx, by, bz);
                        if (!level.ensureCanWrite(mp)) break;
                        if (diskCfg.target().test(level, mp)) {
                            level.setBlock(mp, diskCfg.stateProvider().getState(level, random, mp), 2);
                            if (by < maxBuildY) {
                                abovePos.set(bx, by + 1, bz);
                                lastChunk.markPosForPostprocessing(abovePos);
                            }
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

        private static boolean isSinglePaletteCacheable(StructureTemplate tpl, StructurePlaceSettings settings) {
            if (settings.getBoundingBox() != null || !settings.getRotationPivot().equals(BlockPos.ZERO)) {
                return false;
            }
            if (((StructurePlaceSettingsAccessor) settings).concorde$getPalette() != -1) {
                return false;
            }
            List<?> palettes = ((StructureTemplateAccessor) tpl).concorde$getPalettes();
            return palettes != null && palettes.size() == 1;
        }

        public static ObjectArrayList<StructureTemplate.StructureBlockInfo> getCachedJigsaw(
                StructureTemplate tpl, BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fastJigsaw || block != Blocks.JIGSAW) return null;
            if (!isSinglePaletteCacheable(tpl, settings)) return null;
            int slot = settings.getRotation().ordinal() * 3 + settings.getMirror().ordinal();
            if (slot < 0 || slot >= 12) return null;
            if (!((Object) tpl instanceof StructureTemplateDuck duck)) return null;

            JigsawEntry entry = duck.concorde$getJigsaw();
            int epoch = JIGSAW_EPOCH.get();
            if (entry == null || entry.epoch() != epoch) {
                ConcordeTelemetry.jigsawCacheMisses.increment();
                return null;
            }
            ObjectArrayList<StructureTemplate.StructureBlockInfo> rel = entry.slots().get(slot);
            if (rel == null) {
                ConcordeTelemetry.jigsawCacheMisses.increment();
                return null;
            }
            ConcordeTelemetry.jigsawCacheHits.increment();
            ObjectArrayList<StructureTemplate.StructureBlockInfo> out = new ObjectArrayList<>(rel.size());
            boolean shift = absolute && !offset.equals(BlockPos.ZERO);
            for (int i = 0; i < rel.size(); i++) {
                StructureTemplate.StructureBlockInfo bi = rel.get(i);
                CompoundTag nbtCopy = bi.nbt() != null ? bi.nbt().copy() : null;
                BlockPos pos = shift ? offset.offset(bi.pos()) : bi.pos();
                out.add(new StructureTemplate.StructureBlockInfo(pos, bi.state(), nbtCopy));
            }
            return out;
        }

        public static void storeCachedJigsaw(StructureTemplate tpl, StructurePlaceSettings settings,
                                             BlockPos offset, boolean absolute,
                                             ObjectArrayList<StructureTemplate.StructureBlockInfo> list) {
            if (list == null || !isSinglePaletteCacheable(tpl, settings)) return;
            int slot = settings.getRotation().ordinal() * 3 + settings.getMirror().ordinal();
            if (slot < 0 || slot >= 12) return;
            if (!((Object) tpl instanceof StructureTemplateDuck duck)) return;

            int epoch = JIGSAW_EPOCH.get();
            JigsawEntry entry = duck.concorde$getJigsaw();
            if (entry == null || entry.epoch() != epoch) {
                entry = new JigsawEntry(epoch, new AtomicReferenceArray<>(12));
                duck.concorde$setJigsaw(entry);
            }
            if (entry.slots().get(slot) != null) return;

            ObjectArrayList<StructureTemplate.StructureBlockInfo> rel = new ObjectArrayList<>(list.size());
            boolean shift = absolute && !offset.equals(BlockPos.ZERO);
            for (int i = 0; i < list.size(); i++) {
                StructureTemplate.StructureBlockInfo bi = list.get(i);
                CompoundTag nbtCopy = bi.nbt() != null ? bi.nbt().copy() : null;
                BlockPos pos = shift ? bi.pos().subtract(offset) : bi.pos();
                rel.add(new StructureTemplate.StructureBlockInfo(pos, bi.state(), nbtCopy));
            }
            entry.slots().compareAndSet(slot, null, rel);
        }

        /**
         * Exact MC 1.21.1 JigsawBlock.canAttach replacement:
         * - 1 ORIENTATION lookup per block (instead of 2)
         * - Opposite-face reject first (~83% instant exit before any NBT string access)
         * - Zero Optional / JointType.byName allocation
         */
        public static boolean fastCanAttach(StructureTemplate.StructureBlockInfo info1,
                                            StructureTemplate.StructureBlockInfo info2) {
            FrontAndTop o1 = info1.state().getValue(JigsawBlock.ORIENTATION);
            FrontAndTop o2 = info2.state().getValue(JigsawBlock.ORIENTATION);
            Direction dir1 = o1.front();
            if (dir1 != o2.front().getOpposite()) return false;
            CompoundTag n1 = info1.nbt();
            CompoundTag n2 = info2.nbt();
            if (n1 == null || n2 == null) return false;
            if (!n1.getString("target").equals(n2.getString("name"))) return false;
            if (o1.top() == o2.top()) return true;
            String joint = n1.getString("joint");
            if (joint.equals("rollable")) return true;
            if (joint.equals("aligned")) return false;
            return !dir1.getAxis().isHorizontal();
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
