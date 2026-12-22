package com.folios.folioschunkconcorde.mixin;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.StageProfiler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SurfaceCompiler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.FastChunkNbt;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoWakeScheduler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ParallelMailbox;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SlipstreamIO;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.FeatureShield;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.JigsawEntry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.OreConfigDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacedFeatureDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.StructureTemplateDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.BaseHeightCache;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.RandomStateDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.RouterProfile;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StaticCache2D;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.DiskFeature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.placement.BlockPredicateFilter;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.EnvironmentScanPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RandomOffsetPlacement;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceRelativeThresholdFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceWaterDepthFilter;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class FoliosChunkConcordeMixin {
    private FoliosChunkConcordeMixin() { }

    /* =========================================================================
     * 1. CORE ACCESSORS
     * ========================================================================= */
    @Mixin(LevelChunkSection.class)
    public interface LevelChunkSectionAccessor {
        @Mutable @Accessor("states")
        void concorde$setStates(PalettedContainer<BlockState> states);

        @Accessor("nonEmptyBlockCount")
        void concorde$setNonEmptyBlockCount(short count);

        @Accessor("tickingBlockCount")
        void concorde$setTickingBlockCount(short count);

        @Accessor("tickingFluidCount")
        void concorde$setTickingFluidCount(short count);
    }

    @Mixin(BiomeManager.class)
    public interface BiomeManagerAccessor {
        @Accessor("noiseBiomeSource")
        BiomeManager.NoiseBiomeSource concorde$getNoiseBiomeSource();
    }

    @Mixin(ChunkGenerator.class)
    public interface ChunkGeneratorAccessor {
        @Accessor("featuresPerStep")
        Supplier<List<FeatureSorter.StepFeatureData>> concorde$getFeaturesPerStep();
    }

    @Mixin(StructureTemplate.class)
    public interface StructureTemplateAccessor {
        @Accessor("palettes")
        List<?> concorde$getPalettes();
    }

    @Mixin(StructurePlaceSettings.class)
    public interface StructurePlaceSettingsAccessor {
        @Accessor("palette")
        int concorde$getPalette();
    }

    /* =========================================================================
     * 2. ZERO-REFLECTION PLACEMENT MODIFIER ACCESSORS
     * ========================================================================= */
    @Mixin(CountPlacement.class)
    public interface CountPlacementAccessor {
        @Accessor("count") IntProvider concorde$getCount();
    }

    @Mixin(RarityFilter.class)
    public interface RarityFilterAccessor {
        @Accessor("chance") int concorde$getChance();
    }

    @Mixin(HeightmapPlacement.class)
    public interface HeightmapPlacementAccessor {
        @Accessor("heightmap") Heightmap.Types concorde$getHeightmap();
    }

    @Mixin(HeightRangePlacement.class)
    public interface HeightRangePlacementAccessor {
        @Accessor("height") HeightProvider concorde$getHeight();
    }

    @Mixin(SurfaceWaterDepthFilter.class)
    public interface SurfaceWaterDepthFilterAccessor {
        @Accessor("maxWaterDepth") int concorde$getMaxWaterDepth();
    }

    @Mixin(SurfaceRelativeThresholdFilter.class)
    public interface SurfaceRelativeThresholdFilterAccessor {
        @Accessor("heightmap") Heightmap.Types concorde$getHeightmap();
        @Accessor("minInclusive") int concorde$getMinInclusive();
        @Accessor("maxInclusive") int concorde$getMaxInclusive();
    }

    @Mixin(BlockPredicateFilter.class)
    public interface BlockPredicateFilterAccessor {
        @Accessor("predicate") BlockPredicate concorde$getPredicate();
    }

    @Mixin(RandomOffsetPlacement.class)
    public interface RandomOffsetPlacementAccessor {
        @Accessor("xzSpread") IntProvider concorde$getXzSpread();
        @Accessor("ySpread") IntProvider concorde$getYSpread();
    }

    @Mixin(NoiseThresholdCountPlacement.class)
    public interface NoiseThresholdCountPlacementAccessor {
        @Accessor("noiseLevel") double concorde$getNoiseLevel();
        @Accessor("belowNoise") int concorde$getBelowNoise();
        @Accessor("aboveNoise") int concorde$getAboveNoise();
    }

    @Mixin(NoiseBasedCountPlacement.class)
    public interface NoiseBasedCountPlacementAccessor {
        @Accessor("noiseToCountRatio") int concorde$getNoiseToCountRatio();
        @Accessor("noiseFactor") double concorde$getNoiseFactor();
        @Accessor("noiseOffset") double concorde$getNoiseOffset();
    }

    @Mixin(EnvironmentScanPlacement.class)
    public interface EnvironmentScanPlacementAccessor {
        @Accessor("directionOfSearch") Direction concorde$getDirectionOfSearch();
        @Accessor("targetCondition") BlockPredicate concorde$getTargetCondition();
        @Accessor("allowedSearchCondition") BlockPredicate concorde$getAllowedSearchCondition();
        @Accessor("maxSteps") int concorde$getMaxSteps();
    }

    /* =========================================================================
     * 3. ZERO-LOOKUP DUCK MIXINS (PlacedFeature, OreConfiguration, StructureTemplate)
     * ========================================================================= */
    @Mixin(PlacedFeature.class)
    public abstract static class PlacedFeatureDuckMixin implements PlacedFeatureDuck {
        @Unique private volatile Object concorde$plan;
        @Override public Object concorde$getPlan() { return concorde$plan; }
        @Override public void concorde$setPlan(Object plan) { this.concorde$plan = plan; }
    }

    @Mixin(OreConfiguration.class)
    public abstract static class OreConfigDuckMixin implements OreConfigDuck {
        @Unique private volatile Predicate<BlockState> concorde$pred;
        @Override public Predicate<BlockState> concorde$getPred() { return concorde$pred; }
        @Override public void concorde$setPred(Predicate<BlockState> pred) { this.concorde$pred = pred; }
    }

    @Mixin(StructureTemplate.class)
    public abstract static class StructureTemplateDuckMixin implements StructureTemplateDuck {
        @Unique private volatile JigsawEntry concorde$jigsaw;
        @Override public JigsawEntry concorde$getJigsaw() { return concorde$jigsaw; }
        @Override public void concorde$setJigsaw(JigsawEntry entry) { this.concorde$jigsaw = entry; }
    }

    /* =========================================================================
     * 4. GEO-META DUCK + DYNAMIC-SAFE LIGHT-SOURCE SECTION CULL + PROMOTION
     * ========================================================================= */
    @Mixin(ChunkAccess.class)
    public abstract static class ChunkAccessGeoDuck implements GeoSleepEngine.GeoMetaHolder {
        @Unique private volatile GeoSleepEngine.GeoMeta concorde$geoMeta;
        @Override public GeoSleepEngine.GeoMeta concorde$getGeoMeta() { return concorde$geoMeta; }
        @Override public void concorde$setGeoMeta(GeoSleepEngine.GeoMeta meta) { this.concorde$geoMeta = meta; }
    }

    @Mixin(ChunkAccess.class)
    public abstract static class ChunkAccessLightMixin {
        @Unique
        private static final ClassValue<Boolean> CONCORDE$HAS_DYNAMIC_LIGHT = new ClassValue<>() {
            @Override
            protected Boolean computeValue(Class<?> cls) {
                try {
                    Method m = cls.getMethod("getLightEmission",
                            BlockState.class, BlockGetter.class, BlockPos.class);
                    return !m.getDeclaringClass().isInterface();
                } catch (Throwable ignored) {
                    return Boolean.FALSE;
                }
            }
        };

        @Unique
        private static final Predicate<BlockState> CONCORDE$LIGHT_OR_BE =
                s -> s.getLightEmission() > 0 || s.hasBlockEntity();

        @Unique
        private static final Predicate<BlockState> CONCORDE$LIGHT_OR_BE_OR_DYN =
                s -> s.getLightEmission() > 0 || s.hasBlockEntity()
                        || CONCORDE$HAS_DYNAMIC_LIGHT.get(s.getBlock().getClass());

        @Unique
        private static final ThreadLocal<BlockPos.MutableBlockPos> CONCORDE$TL_MP =
                ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

        @Inject(method = "findBlockLightSources", at = @At("HEAD"), cancellable = true, require = 0)
        private void concorde$fastFindLightSources(BiConsumer<BlockPos, BlockState> output, CallbackInfo ci) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fastLightSources) return;
            ChunkAccess self = (ChunkAccess) (Object) this;
            LevelChunkSection[] secs = self.getSections();
            int minSec = self.getMinSection();
            int minX = self.getPos().getMinBlockX();
            int minZ = self.getPos().getMinBlockZ();
            BlockPos.MutableBlockPos mp = CONCORDE$TL_MP.get();
            Predicate<BlockState> pred = cfg.skipDynamicLightBlocks ? CONCORDE$LIGHT_OR_BE_OR_DYN : CONCORDE$LIGHT_OR_BE;

            for (int sy = 0; sy < secs.length; sy++) {
                LevelChunkSection sec = secs[sy];
                if (sec == null || sec.hasOnlyAir()) continue;
                if (!sec.maybeHas(pred)) {
                    ConcordeTelemetry.lightSecSkipped.increment();
                    continue;
                }
                int secY = (minSec + sy) << 4;
                for (int y = 0; y < 16; y++) {
                    int wy = secY + y;
                    for (int z = 0; z < 16; z++) {
                        int wz = minZ + z;
                        for (int x = 0; x < 16; x++) {
                            BlockState st = sec.getBlockState(x, y, z);
                            mp.set(minX + x, wy, wz);
                            if (st.getLightEmission(self, mp) > 0) {
                                output.accept(mp.immutable(), st);
                            }
                        }
                    }
                }
            }
            ci.cancel();
        }
    }

    @Mixin(LevelChunk.class)
    public abstract static class LevelChunkPromoMixin {
        @Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
                at = @At("RETURN"))
        private void concorde$promoteGeoMeta(ServerLevel level, ProtoChunk proto,
                                             LevelChunk.PostLoadProcessor postLoad, CallbackInfo ci) {
            GeoSleepEngine.promoteFromProto(level, proto, (LevelChunk) (Object) this);
        }
    }

    /* =========================================================================
     * 5. NOISE CHUNK & RANDOM STATE (Split for Noisiumed coexistence!)
     * ========================================================================= */
    @Mixin(NoiseChunk.class)
    public interface NoiseChunkAccess {
        @Invoker("getInterpolatedState")
        BlockState concorde$getInterpolatedState();
    }

    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkWrapPrelimMixin {
        @Shadow @Final private int cellWidth;
        @Shadow @Final private int firstCellX;
        @Shadow @Final private int firstCellZ;

        @Unique private volatile int[] concorde$prelimCache;

        // Always snap to vanilla 4-block QuartPos grid (fixes cw != 4 / the_end aliasing!).
        @Inject(method = "preliminarySurfaceLevel", at = @At("HEAD"), cancellable = true)
        private void concorde$getPrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.current().enabled) return;
            int[] cache = concorde$prelimCache;
            if (cache == null) return;
            int cw = this.cellWidth;
            if (cw <= 0) return;
            int fx = x & ~3;
            int fz = z & ~3;
            int dx = fx - this.firstCellX * cw;
            int dz = fz - this.firstCellZ * cw;
            if (dx < 0 || dz < 0) return;
            int lx = dx >> 2;
            int lz = dz >> 2;
            if (lx < 5 && lz < 5) {
                int v = cache[lz * 5 + lx];
                if (v != Integer.MIN_VALUE) cir.setReturnValue(v);
            }
        }

        @Inject(method = "preliminarySurfaceLevel", at = @At("RETURN"))
        private void concorde$setPrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.current().enabled) return;
            int cw = this.cellWidth;
            if (cw <= 0) return;
            int fx = x & ~3;
            int fz = z & ~3;
            int dx = fx - this.firstCellX * cw;
            int dz = fz - this.firstCellZ * cw;
            if (dx < 0 || dz < 0) return;
            int lx = dx >> 2;
            int lz = dz >> 2;
            if (lx >= 5 || lz >= 5) return;
            int[] cache = concorde$prelimCache;
            if (cache == null) {
                cache = new int[25];
                Arrays.fill(cache, Integer.MIN_VALUE);
                concorde$prelimCache = cache;
            }
            cache[lz * 5 + lx] = cir.getReturnValue();
        }
    }

    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkBandMixin {
        @Shadow @Final private int cellCountY;
        @Shadow @Final private int cellWidth;
        @Shadow @Final private int cellHeight;
        @Shadow private boolean fillingCell;
        @Shadow abstract NoiseChunk forIndex(int arrayIndex);

        @Unique private Set<DensityFunction> concorde$pureNodes;

        // Capture single immutable RouterProfile snapshot (prevents pureNodes/router skew!).
        @Redirect(method = "<init>",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/level/levelgen/RandomState;router()Lnet/minecraft/world/level/levelgen/NoiseRouter;"),
                require = 0)
        private NoiseRouter concorde$captureProfile(RandomState random) {
            RouterProfile prof = FoliosChunkConcorde4.getProfileSnapshot(random);
            if (prof != null) {
                ConfigSnapshot cfg = ConcordeConfig.current();
                if (cfg.enabled && cfg.wrapShortCircuit) {
                    this.concorde$pureNodes = prof.pureNodes;
                }
                return (cfg.enabled && cfg.dfCse) ? prof.optimizedRouter : prof.rawRouter;
            }
            return random.router();
        }

        @Inject(method = "wrap", at = @At("HEAD"), cancellable = true)
        private void concorde$shortCircuitWrap(DensityFunction df, CallbackInfoReturnable<DensityFunction> cir) {
            Set<DensityFunction> pure = this.concorde$pureNodes;
            if (pure != null && pure.contains(df)) {
                ConcordeTelemetry.wrapShortCircuits.increment();
                cir.setReturnValue(df);
            }
        }

        @Inject(method = "fillAllDirectly", at = @At("HEAD"), cancellable = true)
        private void concorde$bandFillAllDirectly(double[] values, DensityFunction function, CallbackInfo ci) {
            if (!NoiseBandEngine.hasActiveBand() || !this.fillingCell) return;
            if (values.length != this.cellCountY + 1
                    || values.length == this.cellWidth * this.cellWidth * this.cellHeight) return;
            int lo = Math.max(0, NoiseBandEngine.bandLo());
            int hi = Math.min(values.length - 1, NoiseBandEngine.bandHi());
            for (int i = lo; i <= hi; i++) {
                values[i] = function.compute(this.forIndex(i));
            }
            ci.cancel();
        }
    }

    @Mixin(RandomState.class)
    public abstract static class RandomStateMixin implements RandomStateDuck {
        @Unique private volatile RouterProfile concorde$profile;
        @Unique private volatile NoiseRouter concorde$rawRouter;
        @Unique private final int concorde$genId = FoliosChunkConcorde4.nextGenId();

        @Override public RouterProfile concorde$getProfile() { return concorde$profile; }
        @Override public void concorde$setProfile(RouterProfile profile) { this.concorde$profile = profile; }
        @Override public NoiseRouter concorde$getRawRouter() { return concorde$rawRouter; }
        @Override public void concorde$setRawRouter(NoiseRouter raw) { this.concorde$rawRouter = raw; }
        @Override public int concorde$getGenId() { return concorde$genId; }

        @Inject(method = "router", at = @At("RETURN"), cancellable = true)
        private void concorde$optimizedRouter(CallbackInfoReturnable<NoiseRouter> cir) {
            if (FoliosChunkConcorde4.isCompiling()) return;
            NoiseRouter ret = cir.getReturnValue();
            if (concorde$rawRouter == null && ret != null) {
                concorde$rawRouter = ret;
            }
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.dfCse) {
                if (concorde$rawRouter != null && ret != concorde$rawRouter) {
                    cir.setReturnValue(concorde$rawRouter);
                }
                return;
            }
            RouterProfile prof = FoliosChunkConcorde4.getOrCompile((RandomState) (Object) this);
            if (prof != null && prof.optimizedRouter != null) {
                cir.setReturnValue(prof.optimizedRouter);
            }
        }
    }

    /* =========================================================================
     * 6. GRANULAR NOISE-GEN MIXINS
     * ========================================================================= */
    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenBaseHeightMixin {
        @Inject(method = "getBaseHeight", at = @At("HEAD"), cancellable = true)
        private void concorde$getBaseHeightCache(int x, int z, Heightmap.Types type,
                                                 LevelHeightAccessor level, RandomState random,
                                                 CallbackInfoReturnable<Integer> cir) {
            if ((Object) this.getClass() != NoiseBasedChunkGenerator.class) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.baseHeightCache) return;
            int hit = BaseHeightCache.getOrNull(this, random, level, x, z, type);
            if (hit != Integer.MIN_VALUE) cir.setReturnValue(hit);
        }

        @Inject(method = "getBaseHeight", at = @At("RETURN"))
        private void concorde$putBaseHeightCache(int x, int z, Heightmap.Types type,
                                                 LevelHeightAccessor level, RandomState random,
                                                 CallbackInfoReturnable<Integer> cir) {
            if ((Object) this.getClass() != NoiseBasedChunkGenerator.class) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.baseHeightCache) return;
            BaseHeightCache.put(this, random, level, x, z, type, cir.getReturnValue());
        }
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenDoFillMixin {
        @Shadow @Final protected Holder<NoiseGeneratorSettings> settings;
        @Shadow protected abstract NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager sm,
                                                               Blender blender, RandomState random);

        @Inject(method = "doFill", at = @At("HEAD"), cancellable = true)
        private void concorde$singleNoiseChunkDoFill(Blender blender, StructureManager structureManager,
                                                     RandomState random, ChunkAccess chunk,
                                                     int cellMinY, int cellCountY,
                                                     CallbackInfoReturnable<ChunkAccess> cir) {
            if ((Object) this.getClass() != NoiseBasedChunkGenerator.class) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || (!cfg.noiseBanding && !cfg.geoSleepEnabled)) return;
            if (blender != null && blender != Blender.empty()) return;

            NoiseGeneratorSettings ngs = settings.value();
            BlockState defaultBlock = ngs.defaultBlock();
            BlockState defaultFluid = ngs.defaultFluid();
            if (defaultBlock.hasBlockEntity() || defaultFluid.hasBlockEntity()) return;

            SlipstreamIO.notePregenActivity();
            long t0 = System.nanoTime();
            NoiseSettings ns = ngs.noiseSettings();
            int cellW = ns.getCellWidth();
            int cellH = ns.getCellHeight();
            int worldMinY = cellMinY * cellH;
            int worldMaxY = (cellMinY + cellCountY) * cellH;
            int chunkMinX = chunk.getPos().getMinBlockX();
            int chunkMinZ = chunk.getPos().getMinBlockZ();
            int seaLevel = ngs.seaLevel();
            boolean isStone = defaultBlock.is(Blocks.STONE);

            NoiseChunk nc;
            int minPrelim;
            int reqMaxY;
            boolean sleeping = false;
            boolean pendingEagerStruct = false;
            boolean pendingEagerAper = false;
            int crustBottomY = worldMinY;
            boolean usedIntervalProof = false;
            NoiseBandEngine.ChunkScratchSlab slab = NoiseBandEngine.SLAB.get();

            try {
                nc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
                int[] prelim = NoiseBandEngine.samplePrelimGrid(nc, chunkMinX, chunkMinZ, slab.prelim);
                minPrelim = NoiseBandEngine.minOf(prelim);
                int maxPrelimRaw = NoiseBandEngine.maxOf(prelim);
                boolean allPrelimVoid = maxPrelimRaw <= worldMinY;
                int maxPrelim = allPrelimVoid ? worldMaxY : Math.max(seaLevel, maxPrelimRaw);

                RouterProfile prof = FoliosChunkConcorde4.getOrCompile(random);
                // Safe upper banding guard: NEVER band Nether/End/non-stone/constant-initial/void chunks!
                boolean safeToBand = cfg.noiseBanding
                        && isStone
                        && cellW == 4
                        && !allPrelimVoid
                        && prof != null
                        && !prof.initialDensityConstantOrLow;

                if (cfg.geoSleepEnabled && isStone && cellW == 4 && chunk.getHeight() > 128
                        && !allPrelimVoid && prof != null && !prof.initialDensityConstantOrLow) {
                    int candY = GeoSleepEngine.computeCrustBottomY(chunk, minPrelim, seaLevel, defaultBlock);
                    if (candY != Integer.MIN_VALUE) {
                        if (GeoSleepEngine.hasDeepStructure(chunk, structureManager, candY)) {
                            pendingEagerStruct = true;
                        } else if (cfg.smartApertures && GeoSleepEngine.hasApertureAtCrust(
                                random.router().finalDensity(), chunkMinX, chunkMinZ, candY)) {
                            int deeper = candY - 16;
                            if (deeper > worldMinY + 16
                                    && !GeoSleepEngine.hasApertureAtCrust(random.router().finalDensity(), chunkMinX, chunkMinZ, deeper)) {
                                crustBottomY = deeper;
                                sleeping = true;
                            } else {
                                pendingEagerAper = true;
                            }
                        } else {
                            crustBottomY = candY;
                            sleeping = true;
                        }
                    }
                }

                if (safeToBand) {
                    boolean noStructures = chunk.getAllStarts().isEmpty() && chunk.getAllReferences().isEmpty();
                    int proved = FoliosChunkConcorde4.proveUpperAirY(
                            random, Math.max(worldMinY, maxPrelim), worldMaxY, cellH, noStructures);
                    if (proved < worldMaxY) {
                        reqMaxY = proved;
                        usedIntervalProof = true;
                    } else if (cfg.strictIntervalBanding) {
                        reqMaxY = worldMaxY;
                    } else {
                        reqMaxY = FoliosChunkConcorde4.initialUpperY(random, maxPrelim, cellH, worldMaxY);
                    }
                    if (reqMaxY <= worldMinY) reqMaxY = worldMaxY;
                } else {
                    reqMaxY = worldMaxY;
                }
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
                return;
            }

            if (!sleeping && reqMaxY >= worldMaxY) {
                if (pendingEagerStruct) {
                    GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_EAGER, worldMinY);
                    ConcordeTelemetry.geoEagerStructures.increment();
                } else if (pendingEagerAper) {
                    GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_EAGER, worldMinY);
                    ConcordeTelemetry.geoEagerApertures.increment();
                }
                return;
            }

            // Commit GeoSleep metadata ONLY after all fallible calculations succeeded!
            if (sleeping) {
                GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                ConcordeTelemetry.geoSleepChunks.increment();
            } else if (pendingEagerStruct) {
                GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_EAGER, crustBottomY);
                ConcordeTelemetry.geoEagerStructures.increment();
            } else if (pendingEagerAper) {
                GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_EAGER, crustBottomY);
                ConcordeTelemetry.geoEagerApertures.increment();
            }
            if (usedIntervalProof) ConcordeTelemetry.noiseIntervalsProved.increment();

            int reqMinY = sleeping ? Math.max(worldMinY, crustBottomY - cellH) : worldMinY;
            int loIdx = Math.max(0, Mth.floorDiv(reqMinY, cellH) - cellMinY);
            int hiIdx = Math.min(cellCountY, (int) Math.ceil((double) reqMaxY / cellH) - cellMinY);
            int loopMinCy = Math.max(0, loIdx);
            int loopMaxCy = Math.min(cellCountY - 1, hiIdx - 1);
            int cellCountXZ = 16 / cellW;

            int activeCells = Math.max(0, loopMaxCy - loopMinCy + 1);
            ConcordeTelemetry.noiseBandCellsSkipped.add(
                    (long) Math.max(0, cellCountY - activeCells) * cellCountXZ * cellCountXZ);

            if (sleeping) {
                NoiseBandEngine.fillSealedStrata(chunk, crustBottomY, defaultBlock);
            }

            short[] topWorld = slab.topWorld;
            short[] topOcean = slab.topOcean;
            short initH = (short) (sleeping ? (crustBottomY - 1) : (worldMinY - 1));
            Arrays.fill(topWorld, initH);
            Arrays.fill(topOcean, initH);

            int numSecs = chunk.getSections().length;
            boolean useDirect = !FoliosChunkConcorde1.HAS_LITHIUM;
            boolean[] wasEmpty = new boolean[numSecs];
            if (useDirect) {
                for (int sy = 0; sy < numSecs; sy++) {
                    LevelChunkSection s = chunk.getSection(sy);
                    wasEmpty[sy] = (s != null && s.hasOnlyAir());
                }
            }
            slab.ensureSections(numSecs);
            boolean[] dirty = slab.dirty;
            short[] nonEmpty = slab.nonEmpty;
            short[] tickBlk = slab.tickBlk;
            short[] tickFld = slab.tickFld;
            Arrays.fill(dirty, 0, numSecs, false);
            Arrays.fill(nonEmpty, 0, numSecs, (short) 0);
            Arrays.fill(tickBlk, 0, numSecs, (short) 0);
            Arrays.fill(tickFld, 0, numSecs, (short) 0);
            BlockState air = Blocks.AIR.defaultBlockState();
            boolean hitTopPlane = false;
            boolean checkTop = !usedIntervalProof && loopMaxCy < cellCountY - 1;

            NoiseBandEngine.setActiveBand(loIdx, hiIdx);
            try {
                hitTopPlane = concorde$runCellLoop(nc, chunk, cellMinY, cellCountXZ, cellW, cellH,
                        chunkMinX, chunkMinZ, worldMinY, worldMaxY,
                        loopMinCy, loopMaxCy, checkTop,
                        sleeping, crustBottomY, defaultBlock, air, useDirect,
                        topWorld, topOcean, dirty, nonEmpty, tickBlk, tickFld);
            } finally {
                NoiseBandEngine.clearActiveBand();
                nc.stopInterpolation();
            }

            if (hitTopPlane && loopMaxCy + 1 < cellCountY) {
                ConcordeTelemetry.spireExtends.increment();
                NoiseChunk topNc = createNoiseChunk(chunk, structureManager, blender, random);
                NoiseBandEngine.setActiveBand(loopMaxCy + 1, cellCountY);
                try {
                    concorde$runCellLoop(topNc, chunk, cellMinY, cellCountXZ, cellW, cellH,
                            chunkMinX, chunkMinZ, worldMinY, worldMaxY,
                            loopMaxCy + 1, cellCountY - 1, false,
                            false, worldMinY, defaultBlock, air, useDirect,
                            topWorld, topOcean, dirty, nonEmpty, tickBlk, tickFld);
                } catch (Throwable t) {
                    ConcordeTelemetry.fallbackErrors.increment();
                } finally {
                    NoiseBandEngine.clearActiveBand();
                    topNc.stopInterpolation();
                }
            }

            if (useDirect) {
                for (int sy = 0; sy < numSecs; sy++) {
                    if (!dirty[sy]) continue;
                    LevelChunkSection sec = chunk.getSection(sy);
                    if (wasEmpty[sy]) {
                        LevelChunkSectionAccessor sacc = (LevelChunkSectionAccessor) sec;
                        sacc.concorde$setNonEmptyBlockCount(nonEmpty[sy]);
                        sacc.concorde$setTickingBlockCount(tickBlk[sy]);
                        sacc.concorde$setTickingFluidCount(tickFld[sy]);
                    } else {
                        sec.recalcBlockCounts();
                    }
                }
            }

            NoiseBandEngine.commitHeightmaps(chunk, topWorld, topOcean, worldMinY);
            ConcordeTelemetry.noiseChunksBanded.increment();
            ConcordeTelemetry.noiseNanos.add(System.nanoTime() - t0);
            cir.setReturnValue(chunk);
        }

        @Unique
        private static boolean concorde$runCellLoop(NoiseChunk nc, ChunkAccess chunk,
                                                    int cellMinY, int cellCountXZ, int cellW, int cellH,
                                                    int chunkMinX, int chunkMinZ, int worldMinY, int worldMaxY,
                                                    int loopMinCy, int loopMaxCy, boolean checkTopPlane,
                                                    boolean sleeping, int crustBottomY,
                                                    BlockState defaultBlock, BlockState air, boolean useDirect,
                                                    short[] topWorld, short[] topOcean,
                                                    boolean[] dirty, short[] nonEmpty,
                                                    short[] tickBlk, short[] tickFld) {
            boolean hitTop = false;
            nc.initializeForFirstCellX();
            NoiseChunkAccess acc = (NoiseChunkAccess) (Object) nc;
            BlockState lastState = air;
            boolean lastIsAir = true, lastTickBlk = false, lastTickFld = false, lastBlocksMotion = false;
            boolean fastMask = (cellW == 4);

            for (int cx = 0; cx < cellCountXZ; cx++) {
                nc.advanceCellX(cx);
                for (int cz = 0; cz < cellCountXZ; cz++) {
                    int lastSy = -1;
                    LevelChunkSection curSec = null;
                    PalettedContainer<BlockState> curPc = null;
                    int needWorld = 0xFFFF;
                    int needOcean = 0xFFFF;
                    try {
                        for (int cy = loopMaxCy; cy >= loopMinCy; cy--) {
                            nc.selectCellYZ(cy, cz);
                            int cellBaseY = (cellMinY + cy) * cellH;
                            boolean isTopCell = checkTopPlane && (cy == loopMaxCy);
                            for (int dy = cellH - 1; dy >= 0; dy--) {
                                int wy = cellBaseY + dy;
                                if (sleeping && wy < crustBottomY) continue;
                                if (wy < worldMinY || wy >= worldMaxY) continue;
                                int sy = chunk.getSectionIndex(wy);
                                if (sy != lastSy) {
                                    if (useDirect && curSec != null) curSec.release();
                                    lastSy = sy;
                                    curSec = chunk.getSection(sy);
                                    if (useDirect) {
                                        curSec.acquire();
                                        curPc = curSec.getStates();
                                    }
                                }
                                int ly = wy & 15;
                                boolean isTopRow = isTopCell && (dy == cellH - 1);
                                nc.updateForY(wy, (double) dy / (double) cellH);
                                for (int dx = 0; dx < cellW; dx++) {
                                    int lx = cx * cellW + dx;
                                    nc.updateForX(chunkMinX + lx, (double) dx / (double) cellW);
                                    for (int dz = 0; dz < cellW; dz++) {
                                        int lz = cz * cellW + dz;
                                        nc.updateForZ(chunkMinZ + lz, (double) dz / (double) cellW);
                                        BlockState st = acc.concorde$getInterpolatedState();
                                        if (st == null) st = defaultBlock;
                                        if (st != lastState) {
                                            lastState = st;
                                            lastIsAir = (st == air || st.isAir());
                                            if (!lastIsAir) {
                                                lastTickBlk = st.isRandomlyTicking();
                                                FluidState fs = st.getFluidState();
                                                lastTickFld = !fs.isEmpty() && fs.isRandomlyTicking();
                                                lastBlocksMotion = st.blocksMotion();
                                            }
                                        }
                                        if (lastIsAir) continue;
                                        if (isTopRow) hitTop = true;
                                        if (useDirect) {
                                            BlockState prev = curPc.getAndSetUnchecked(lx, ly, lz, st);
                                            if (prev == air || prev.isAir()) {
                                                nonEmpty[sy]++;
                                                if (lastTickBlk) tickBlk[sy]++;
                                                if (lastTickFld) tickFld[sy]++;
                                            }
                                        } else {
                                            curSec.setBlockState(lx, ly, lz, st, false);
                                        }
                                        dirty[sy] = true;
                                        if (fastMask) {
                                            int bit = 1 << ((dz << 2) | dx);
                                            if ((needWorld & bit) != 0) {
                                                needWorld &= ~bit;
                                                topWorld[(lz << 4) | lx] = (short) wy;
                                            }
                                            if (lastBlocksMotion && (needOcean & bit) != 0) {
                                                needOcean &= ~bit;
                                                topOcean[(lz << 4) | lx] = (short) wy;
                                            }
                                        } else {
                                            int col = (lz << 4) | lx;
                                            if (wy > topWorld[col]) topWorld[col] = (short) wy;
                                            if (lastBlocksMotion && wy > topOcean[col]) topOcean[col] = (short) wy;
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        if (useDirect && curSec != null) curSec.release();
                    }
                }
                nc.swapSlices();
            }
            return hitTop;
        }
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenMobsMixin {
        @Inject(method = "applyCarvers", at = @At("HEAD"), cancellable = true)
        private void concorde$skipCarvers(WorldGenRegion level, long seed, RandomState random,
                                          BiomeManager biomeManager, StructureManager structureManager,
                                          ChunkAccess chunk, GenerationStep.Carving step, CallbackInfo ci) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (cfg.enabled && cfg.turboZeroCarvers) {
                ConcordeTelemetry.carverChunksSkipped.increment();
                ci.cancel();
            }
        }

        @Inject(method = "spawnOriginalMobs", at = @At("HEAD"), cancellable = true)
        private void concorde$skipPregenMobSpawns(WorldGenRegion level, CallbackInfo ci) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.skipPreGenMobSpawns) return;
            if (SlipstreamIO.isCruiseActive(level.getLevel())) {
                ConcordeTelemetry.spawnMobsSkipped.increment();
                ci.cancel();
            }
        }
    }

    /* =========================================================================
     * 7. SURFACE & FEATURES (Zero double-HEAD recursion via @WrapMethod!)
     * ========================================================================= */
    @Mixin(ChunkGenerator.class)
    public static class ChunkGenDecorMixin {
        @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
        private void concorde$enterDecor(WorldGenLevel level, ChunkAccess chunk, StructureManager sm, CallbackInfo ci) {
            if (ConcordeConfig.current().enabled) SlipstreamIO.notePregenActivity();
        }
    }

    @Mixin(SurfaceSystem.class)
    public abstract static class SurfaceSystemMixin {
        @WrapMethod(method = "buildSurface")
        private void concorde$sliceSurface(RandomState randomState, BiomeManager biomeManager,
                                           Registry<Biome> biomes, boolean useLegacyRandom,
                                           WorldGenerationContext ctx, ChunkAccess chunk,
                                           NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource,
                                           Operation<Void> original) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (cfg.enabled && cfg.surfaceCompiler) {
                ruleSource = SurfaceCompiler.sliceForChunk(ruleSource, chunk, biomeManager, biomes);
            }
            original.call(randomState, biomeManager, biomes, useLegacyRandom, ctx, chunk, noiseChunk, ruleSource);
        }
    }

    @Mixin(PlacedFeature.class)
    public static class PlacedFeatureMixin {
        @Shadow @Final private Holder<ConfiguredFeature<?, ?>> feature;
        @Shadow @Final private List<PlacementModifier> placement;

        @Inject(method = "placeWithContext", at = @At("HEAD"), cancellable = true)
        private void concorde$zeroStreamPlace(PlacementContext context, RandomSource random, BlockPos pos,
                                              CallbackInfoReturnable<Boolean> cir) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled) return;
            if (!cfg.placementStreams && GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get() == null) return;
            Boolean res = PlacementStreams.tryPlaceFast((PlacedFeature) (Object) this,
                    feature, placement, context, random, pos);
            if (res != null) cir.setReturnValue(res);
        }
    }

    @Mixin(OreFeature.class)
    public static class OreFeatureMixin {
        @Inject(method = "doPlace", at = @At("HEAD"), cancellable = true)
        private void concorde$fastOre(WorldGenLevel level, RandomSource random, OreConfiguration config,
                                      double minX, double maxX, double minZ, double maxZ,
                                      double minY, double maxY, int x, int y, int z,
                                      int width, int height, CallbackInfoReturnable<Boolean> cir) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled) return;
            if (!cfg.fastOre && GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get() == null) return;
            Boolean res = FeatureShield.tryFastOre(level, random, config, minX, maxX, minZ, maxZ,
                    minY, maxY, x, y, z, width, height);
            if (res != null) cir.setReturnValue(res);
        }
    }

    @Mixin(DiskFeature.class)
    public static class DiskFeatureMixin {
        @Inject(method = "place", at = @At("HEAD"), cancellable = true)
        private void concorde$fastDisk(FeaturePlaceContext<DiskConfiguration> context,
                                       CallbackInfoReturnable<Boolean> cir) {
            if ((Object) this.getClass() != DiskFeature.class) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled) return;
            if ((!cfg.diskColumns || !cfg.geoSleepEnabled) && GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get() == null) return;
            Boolean res = FeatureShield.tryPlaceDiskSleeping(context);
            if (res != null) cir.setReturnValue(res);
        }
    }

    /* =========================================================================
     * 8. STRUCTURES
     * ========================================================================= */
    @Mixin(StructureTemplate.class)
    public static class StructureTemplateMixin {
        @Inject(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$getJigsaw(BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                                        CallbackInfoReturnable<ObjectArrayList<StructureTemplate.StructureBlockInfo>> cir) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fastJigsaw) return;
            ObjectArrayList<StructureTemplate.StructureBlockInfo> hit =
                    FeatureShield.getCachedJigsaw((StructureTemplate) (Object) this, offset, settings, block, absolute);
            if (hit != null) {
                cir.setReturnValue(hit);
            }
        }

        @Inject(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
                at = @At("RETURN"))
        private void concorde$putJigsaw(BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                                        CallbackInfoReturnable<ObjectArrayList<StructureTemplate.StructureBlockInfo>> cir) {
            if (block != Blocks.JIGSAW) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fastJigsaw) return;
            FeatureShield.storeCachedJigsaw((StructureTemplate) (Object) this, settings, offset, absolute, cir.getReturnValue());
        }
    }

    @Mixin(JigsawBlock.class)
    public static class JigsawLayoutMixin {
        @Inject(method = "canAttach", at = @At("HEAD"), cancellable = true)
        private static void concorde$fastCanAttach(StructureTemplate.StructureBlockInfo info1,
                                                   StructureTemplate.StructureBlockInfo info2,
                                                   CallbackInfoReturnable<Boolean> cir) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (cfg.enabled && cfg.jigsawLayout) {
                cir.setReturnValue(FeatureShield.fastCanAttach(info1, info2));
            }
        }
    }

    @Mixin(StructureStart.class)
    public abstract static class StructureStartRefMixin {
        @Shadow private int references;
        @Shadow protected abstract int getMaxReferences();

        @Inject(method = "addReference", at = @At("HEAD"), cancellable = true)
        private void concorde$syncAddRef(CallbackInfo ci) {
            synchronized (this) {
                this.references++;
            }
            ci.cancel();
        }

        @Inject(method = "getReferences", at = @At("HEAD"), cancellable = true)
        private void concorde$syncGetRef(CallbackInfoReturnable<Integer> cir) {
            synchronized (this) {
                cir.setReturnValue(this.references);
            }
        }

        @Inject(method = "canBeReferenced", at = @At("HEAD"), cancellable = true)
        private void concorde$syncCanRef(CallbackInfoReturnable<Boolean> cir) {
            int max = this.getMaxReferences();
            synchronized (this) {
                cir.setReturnValue(this.references < max);
            }
        }
    }

    @Mixin(StrongholdStructure.class)
    public static class StrongholdSyncMixin {
        @Unique private static final ReentrantLock CONCORDE$STRONGHOLD_LOCK = new ReentrantLock();

        @WrapMethod(method = "generatePieces")
        private static void concorde$lockPieces(StructurePiecesBuilder builder,
                                                Structure.GenerationContext ctx,
                                                Operation<Void> original) {
            CONCORDE$STRONGHOLD_LOCK.lock();
            try {
                original.call(builder, ctx);
            } finally {
                CONCORDE$STRONGHOLD_LOCK.unlock();
            }
        }
    }

    @Mixin(NetherFortressStructure.class)
    public static class NetherFortressSyncMixin {
        @Unique private static final ReentrantLock CONCORDE$FORTRESS_LOCK = new ReentrantLock();

        @WrapMethod(method = "generatePieces")
        private static void concorde$lockPieces(StructurePiecesBuilder builder,
                                                Structure.GenerationContext ctx,
                                                Operation<Void> original) {
            CONCORDE$FORTRESS_LOCK.lock();
            try {
                original.call(builder, ctx);
            } finally {
                CONCORDE$FORTRESS_LOCK.unlock();
            }
        }
    }

    /* =========================================================================
     * 9. DIRECT NBT (@WrapOperation) + POOLED DEFLATE + ATOMIC REGION IO + CRUISE
     * ========================================================================= */
    @Mixin(ChunkSerializer.class)
    public static class ChunkSerializerMixin {
        @WrapOperation(method = "write",
                at = @At(value = "INVOKE",
                        target = "Lcom/mojang/serialization/Codec;encodeStart(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"),
                require = 0)
        private static <A> DataResult<Tag> concorde$directEncodeContainer(Codec<A> codec,
                                                                          DynamicOps<Tag> ops,
                                                                          A value,
                                                                          Operation<DataResult<Tag>> original) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (cfg.enabled && cfg.directNbtSerialize
                    && ops == NbtOps.INSTANCE && value != null) {
                DataResult<Tag> fast = FastChunkNbt.tryEncodePalettedContainer(codec, value);
                if (fast != null) return fast;
            }
            return original.call(codec, ops, value);
        }
    }

    @Mixin(RegionFileVersion.class)
    public static class RegionVersionMixin {
        @Inject(method = "wrap(Ljava/io/OutputStream;)Ljava/io/OutputStream;", at = @At("HEAD"), cancellable = true)
        private void concorde$pooledDeflate(OutputStream out, CallbackInfoReturnable<OutputStream> cir) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.pooledDeflate) return;
            if ((Object) this == RegionFileVersion.VERSION_DEFLATE) {
                cir.setReturnValue(SlipstreamIO.wrapFastDeflate(out));
            }
        }
    }

    @Mixin(RegionFileStorage.class)
    public abstract static class RegionStorageMixin {
        @Shadow @Final private Path folder;
        @Shadow protected abstract RegionFile getRegionFile(ChunkPos pos) throws IOException;

        @Unique
        private RegionFile concorde$lookupRegion(ChunkPos p) throws IOException {
            return SlipstreamIO.regionFileExistsCached(folder, p) ? getRegionFile(p) : null;
        }

        @Inject(method = "write", at = @At("HEAD"), cancellable = true)
        private void concorde$skipEmptyPoiEntities(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
            if (SlipstreamIO.shouldSkipEmptyStorageWrite(folder, pos, tag, this::concorde$lookupRegion)) {
                ci.cancel();
            }
        }

        @Inject(method = "write", at = @At("RETURN"))
        private void concorde$markWritten(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
            if (ConcordeConfig.current().enabled && tag != null) {
                SlipstreamIO.markRegionExists(folder, pos);
                SlipstreamIO.invalidateNegativeRead(folder, pos);
            }
        }

        @WrapMethod(method = "read")
        private CompoundTag concorde$cachedRead(ChunkPos pos, Operation<CompoundTag> original) {
            if (SlipstreamIO.isKnownMissing(folder, pos)) {
                return null;
            }
            long seenGen = SlipstreamIO.captureWriteGen(folder);
            CompoundTag res = original.call(pos);
            if (res == null) {
                SlipstreamIO.markMissing(folder, pos, seenGen);
            }
            return res;
        }
    }

    @Mixin(ServerLevel.class)
    public static class ServerLevelMixin {
        @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true)
        private void concorde$cruiseSkipRandomTicks(LevelChunk chunk, int randomTickSpeed, CallbackInfo ci) {
            if (SlipstreamIO.isCruiseActive((ServerLevel) (Object) this)) {
                ConcordeTelemetry.cruiseTicksSkipped.increment();
                ci.cancel();
            }
        }

        @Inject(method = "tickCustomSpawners", at = @At("HEAD"), cancellable = true)
        private void concorde$cruiseSkipSpawners(boolean spawnEnemies, boolean spawnFriendlies, CallbackInfo ci) {
            if (SlipstreamIO.isCruiseActive((ServerLevel) (Object) this)) {
                ConcordeTelemetry.cruiseTicksSkipped.increment();
                ci.cancel();
            }
        }

        @Inject(method = "tickFluid", at = @At("HEAD"), cancellable = true)
        private void concorde$fluidEquilibriumSkip(BlockPos pos, Fluid fluid, CallbackInfo ci) {
            if (SlipstreamIO.shouldSkipEquilibriumFluid((ServerLevel) (Object) this, pos, fluid)) {
                ci.cancel();
            }
        }
    }

    @Mixin(Level.class)
    public static class LevelBreachMixin {
        @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
                at = @At("RETURN"))
        private void concorde$crustBreachGuard(BlockPos pos, BlockState newState, int flags, int recursionLeft,
                                               CallbackInfoReturnable<Boolean> cir) {
            if (!GeoSleepEngine.ACTIVE_RUNTIME_SLEEP || !cir.getReturnValueZ()) return;
            int y = pos.getY();
            if (y > GeoSleepEngine.maxTriggerY()) return;
            if (((Object) this) instanceof ServerLevel sl) {
                if (GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get() != null) return;
                if (GeoSleepEngine.hasSleepingChunkFast(sl.dimension(), pos.getX() >> 4, pos.getZ() >> 4)) {
                    boolean record = newState.isAir() || !GeoSleepEngine.isUntouchedStratum(newState);
                    GeoWakeScheduler.maybeTriggerNear(sl, pos.getX(), y, pos.getZ(), record);
                }
            }
        }
    }

    /* =========================================================================
     * 10. CHUNK MAP: SPLIT TELEMETRY (@WrapMethod) + PARALLEL DAG DISPATCH
     * ========================================================================= */
    @Mixin(ChunkMap.class)
    public abstract static class ChunkMapTelemetryMixin {
        @WrapMethod(method = "applyStep")
        private CompletableFuture<ChunkAccess> concorde$trackStageAndCps(GenerationChunkHolder holder, ChunkStep step,
                                                                         StaticCache2D<GenerationChunkHolder> cache,
                                                                         Operation<CompletableFuture<ChunkAccess>> original) {
            ChunkStatus status = step.targetStatus();
            boolean isFull = (status == ChunkStatus.FULL);
            boolean profile = StageProfiler.enabled() && !ParallelMailbox.shouldDispatch(step);
            if (!profile && !isFull) {
                return original.call(holder, step, cache);
            }
            long t0 = profile ? System.nanoTime() : 0L;
            CompletableFuture<ChunkAccess> fut = original.call(holder, step, cache);
            if (fut == null) return null;
            if (fut.isDone()) {
                if (profile && t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                if (isFull && !fut.isCompletedExceptionally()) ConcordeTelemetry.recordFullChunk();
            } else {
                fut.whenComplete((c, err) -> {
                    if (profile && t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                    if (isFull && err == null) ConcordeTelemetry.recordFullChunk();
                });
            }
            return fut;
        }
    }

    @Mixin(ChunkMap.class)
    public abstract static class ChunkMapParallelMixin {
        @Shadow @Final ServerLevel level;

        @Inject(method = "applyStep", at = @At("HEAD"), cancellable = true)
        private void concorde$parallelStep(GenerationChunkHolder holder, ChunkStep step,
                                           StaticCache2D<GenerationChunkHolder> cache,
                                           CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
            if (ParallelMailbox.shouldDispatch(step)) {
                CompletableFuture<ChunkAccess> f =
                        ParallelMailbox.tryDispatch((ChunkMap) (Object) this, this.level, holder, step, cache);
                if (f != null) {
                    cir.setReturnValue(f);
                }
            }
        }
    }
}
