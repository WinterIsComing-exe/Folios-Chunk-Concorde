package com.folios.folioschunkconcorde.mixin;

import java.util.function.BooleanSupplier;
import com.folios.folioschunkconcorde.CellAirBounds;
import com.folios.folioschunkconcorde.EndIslandCache;
import com.folios.folioschunkconcorde.StructureLane;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.Overwrite;
import net.minecraft.util.CubicSpline;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import com.folios.folioschunkconcorde.SurfaceBiomeLookup;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.BiomeMaskHolder;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ModFlags;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.StageProfiler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SurfaceCompiler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.FastChunkNbt;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ParallelMailbox;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SlipstreamIO;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.FeatureShield;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.JigsawEntry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.OreConfigDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacedFeatureDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.StructureTemplateDuck;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.FastImprovedNoise;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.FastPerlinSampler;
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
import net.minecraft.core.Registry;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StaticCache2D;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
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
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.OreFeature;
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
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

public final class FoliosChunkConcordeMixin {
    private FoliosChunkConcordeMixin() { }

    /* =========================================================================
     * 1. CORE ACCESSORS (Zero anonymous inner classes allowed in .mixin pkg!)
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

        @Accessor("biomeZoomSeed")
        long concorde$getBiomeZoomSeed();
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
     * 3. ZERO-LOOKUP DUCK MIXINS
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
     * 4. CHUNK BIOME-MASK DUCK (216 -> 24 scans) + DYNAMIC-LIGHT-SAFE CULL
     * ========================================================================= */
    @Mixin(ChunkAccess.class)
    public abstract static class ChunkAccessBiomeDuck implements BiomeMaskHolder {
        @Unique private volatile Registry<Biome> concorde$biomeReg;
        @Unique private volatile long[] concorde$biomeWords;
        @Unique private volatile Holder<Biome> concorde$singleBiome;

        @Override
        public long[] concorde$getBiomeWords(Registry<Biome> reg) {
            return (this.concorde$biomeReg == reg) ? this.concorde$biomeWords : null;
        }

        @Override
        public Holder<Biome> concorde$getSingleBiome(Registry<Biome> reg) {
            return (this.concorde$biomeReg == reg) ? this.concorde$singleBiome : null;
        }

        @Override
        public void concorde$setBiomeMask(Registry<Biome> reg, long[] words, Holder<Biome> single) {
            this.concorde$biomeWords = words;
            this.concorde$singleBiome = single;
            this.concorde$biomeReg = reg;
        }
    }

    @Mixin(ChunkAccess.class)
    public abstract static class ChunkAccessLightMixin {
        @Unique
        private static final Predicate<BlockState> CONCORDE$LIGHT_OR_BE =
                s -> s.getLightEmission() > 0 || s.hasBlockEntity();

        @Unique
        private static final Predicate<BlockState> CONCORDE$LIGHT_OR_BE_OR_DYN =
                s -> s.getLightEmission() > 0 || s.hasBlockEntity()
                        || FeatureShield.hasDynamicLight(s.getBlock());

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
            Predicate<BlockState> pred = cfg.checkDynamicLightBlocks ? CONCORDE$LIGHT_OR_BE_OR_DYN : CONCORDE$LIGHT_OR_BE;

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

    /* =========================================================================
     * 5. NOISE & DENSITY ENGINE
     * ========================================================================= */
    @Mixin(ImprovedNoise.class)
    public interface ImprovedNoiseAccess {
        @Invoker("noise")
        double concorde$noise(double x, double y, double z, double yScale, double yMax);
    }

    @Mixin(ImprovedNoise.class)
    public abstract static class ImprovedNoiseFastMixin {
        @Shadow @Final public double xo, yo, zo;
        @Unique private volatile int[] concorde$p512;
        @WrapMethod(method = "noise(DDDDD)D", require = 0)
        private double concorde$in(double x, double y, double z, double yS, double yM, Operation<Double> orig) {
            if (!ConcordeConfig.current().enabled || (Object) this.getClass() != ImprovedNoise.class) return orig.call(x, y, z, yS, yM);
            int[] p = concorde$p512; if (p == null) { p = FastImprovedNoise.buildP512((ImprovedNoise)(Object)this); concorde$p512 = p; }
            return p.length == 512 ? FastImprovedNoise.sample(p, 0, x, y, z, xo, yo, zo, yS, yM) : orig.call(x, y, z, yS, yM);
        }
    }

    @Mixin(PerlinNoise.class)
    public abstract static class PerlinNoiseFastMixin {
        @Unique private volatile FastPerlinSampler concorde$fp;
        @Unique private FastPerlinSampler concorde$get() {
            FastPerlinSampler f = concorde$fp;
            if (f == null) { f = FastPerlinSampler.of((PerlinNoise) (Object) this); concorde$fp = f; }
            return f;
        }
        @WrapMethod(method = "getValue(DDD)D", require = 0)
        private double concorde$fp3(double x, double y, double z, Operation<Double> original) {
            if (!ConcordeConfig.current().enabled || (Object) this.getClass() != PerlinNoise.class) return original.call(x, y, z);
            FastPerlinSampler f = concorde$get(); return f != FastPerlinSampler.FAILED ? f.sample3(x, y, z) : original.call(x, y, z);
        }
        @WrapMethod(method = "getValue(DDDDDZ)D", require = 0)
        private double concorde$fp6(double x, double y, double z, double yS, double yM, boolean fixY, Operation<Double> original) {
            if (!ConcordeConfig.current().enabled || (Object) this.getClass() != PerlinNoise.class) return original.call(x, y, z, yS, yM, fixY);
            FastPerlinSampler f = concorde$get(); return f != FastPerlinSampler.FAILED ? f.sample6(x, y, z, yS, yM, fixY) : original.call(x, y, z, yS, yM, fixY);
        }
    }

    @Mixin(NoiseChunk.class)
    public interface NoiseChunkAccess {
        @Invoker("getInterpolatedState")
        BlockState concorde$getInterpolatedState();

        @Accessor("aquifer")
        Aquifer concorde$getAquifer();

        @Accessor("cellCaches")
        List<?> concorde$getCellCaches();
        @Accessor("blockStateRule")
        NoiseChunk.BlockStateFiller concorde$getBlockStateRule();
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$NoiseInterpolator")
    public interface NoiseInterpolatorSlicesAccess {
        @Accessor("slice0") double[][] concorde$slice0();
        @Accessor("slice1") double[][] concorde$slice1();
    }

    /**
     * For air blocks the vanilla aquifer searches twelve nearby fluid sources even
     * high in the sky. Where none of the twelve reaches within 8 blocks of the
     * region, the answer is always plain air, so the search can be skipped.
     * Mojang added a similar skip in 1.21.9.
     */
    @Mixin(targets = "net.minecraft.world.level.levelgen.Aquifer$NoiseBasedAquifer")
    public abstract static class NoiseBasedAquiferDryMixin implements CellAirBounds.DryAquifer {
        @Shadow protected boolean shouldScheduleFluidUpdate;
        @Shadow @Final protected long[] aquiferLocationCache;
        @Shadow @Final private Aquifer.FluidPicker globalFluidPicker;
        @Shadow protected abstract int getIndex(int gridX, int gridY, int gridZ);
        @Shadow public abstract BlockState computeSubstance(DensityFunction.FunctionContext context, double substance);
        @Shadow private Aquifer.FluidStatus getAquiferStatus(long packedPos) { throw new AssertionError(); }

        /** Per search group: 0 not looked at yet, 1 dry, 2 may hold fluid. */
        @Unique private byte[] concorde$dry;
        @Unique private boolean concorde$probing;

        @Inject(method = "computeSubstance", at = @At("HEAD"), cancellable = true)
        private void concorde$skipDryAir(DensityFunction.FunctionContext context, double substance,
                                         CallbackInfoReturnable<BlockState> cir) {
            if (substance > 0.0 || concorde$probing) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.noiseBanding || CellAirBounds.fillHooked()) return;
            int x = context.blockX(), y = context.blockY(), z = context.blockZ();
            if (!concorde$isDryGroup(Math.floorDiv(x - 5, 16), Math.floorDiv(y + 1, 12), Math.floorDiv(z - 5, 16))) return;
            BlockState state = globalFluidPicker.computeFluid(x, y, z).at(y);
            if (!state.isAir()) return;
            shouldScheduleFluidUpdate = false;
            cir.setReturnValue(state);
        }

        @Override
        public boolean concorde$isDryRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            for (int gy = Math.floorDiv(minY + 1, 12); gy <= Math.floorDiv(maxY + 1, 12); gy++) {
                for (int gx = Math.floorDiv(minX - 5, 16); gx <= Math.floorDiv(maxX - 5, 16); gx++) {
                    for (int gz = Math.floorDiv(minZ - 5, 16); gz <= Math.floorDiv(maxZ - 5, 16); gz++) {
                        if (!concorde$isDryGroup(gx, gy, gz)) return false;
                    }
                }
            }
            return true;
        }

        /** A group is the 16x12x16 block region whose blocks all search the same twelve sources. */
        @Unique
        private boolean concorde$isDryGroup(int gx, int gy, int gz) {
            byte[] known = concorde$dry;
            if (known == null) known = concorde$dry = new byte[aquiferLocationCache.length];
            int index = getIndex(gx, gy, gz);
            if (index < 0 || index >= known.length) return false;
            if (known[index] == 0) {
                known[index] = 2;
                if (concorde$probeGroup(gx, gy, gz)) known[index] = 1;
            }
            return known[index] == 1;
        }

        @Unique
        private boolean concorde$probeGroup(int gx, int gy, int gz) {
            int x = gx * 16 + 5, y = gy * 12 - 1, z = gz * 16 + 5;
            // Barriers form less than 5 blocks above a fluid level; 8 leaves room.
            int clear = y - 8;
            if (!concorde$dryBelow(globalFluidPicker.computeFluid(x, clear, z), clear)) return false;
            // One ordinary lookup makes vanilla place the twelve source positions.
            concorde$probing = true;
            try {
                computeSubstance(new DensityFunction.SinglePointContext(x, y, z), 0.0);
            } finally {
                concorde$probing = false;
            }
            for (int dx = 0; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = 0; dz <= 1; dz++) {
                        int index = getIndex(gx + dx, gy + dy, gz + dz);
                        if (index < 0 || index >= aquiferLocationCache.length) return false;
                        long source = aquiferLocationCache[index];
                        if (source == Long.MAX_VALUE || !concorde$dryBelow(getAquiferStatus(source), clear)) return false;
                    }
                }
            }
            return true;
        }

        /**
         * A fluid level below {@code y}. A status whose fluid is itself an air block is
         * not counted: its level still shapes barriers, which the test above cannot see.
         */
        @Unique
        private static boolean concorde$dryBelow(Aquifer.FluidStatus status, int y) {
            return status.at(y).isAir() && !status.at(Integer.MIN_VALUE).isAir();
        }
    }

    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkWrapPrelimMixin {
        @Shadow @Final private int cellWidth;
        @Shadow @Final private int firstCellX;
        @Shadow @Final private int firstCellZ;

        @Unique private volatile int[] concorde$prelimCache;

        @WrapMethod(method = "preliminarySurfaceLevel")
        private int concorde$cachedPrelim(int x, int z, Operation<Integer> original) {
            if (!ConcordeConfig.current().enabled) return original.call(x, z);
            int cw = this.cellWidth;
            if (cw != 4) return original.call(x, z);
            int fx = x & ~3;
            int fz = z & ~3;
            int dx = fx - this.firstCellX * cw;
            int dz = fz - this.firstCellZ * cw;
            if (dx < 0 || dz < 0) return original.call(x, z);
            int lx = dx >> 2;
            int lz = dz >> 2;
            if (lx >= 5 || lz >= 5) return original.call(x, z);
            int slot = lz * 5 + lx;
            int[] cache = concorde$prelimCache;
            if (cache != null) {
                int v = cache[slot];
                if (v != Integer.MIN_VALUE) return v;
            }
            int computed = original.call(x, z);
            if (cache == null) {
                cache = new int[25];
                Arrays.fill(cache, Integer.MIN_VALUE);
                concorde$prelimCache = cache;
            }
            cache[slot] = computed;
            return computed;
        }
    }

    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkBandMixin {
        @Unique private Set<DensityFunction> concorde$pureNodes;

        @WrapOperation(method = "<init>",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/level/levelgen/RandomState;router()Lnet/minecraft/world/level/levelgen/NoiseRouter;"),
                require = 0)
        private NoiseRouter concorde$captureProfile(RandomState random, Operation<NoiseRouter> original) {
            RouterProfile prof = FoliosChunkConcorde4.getProfileSnapshot(random);
            if (prof != null) {
                ConfigSnapshot cfg = ConcordeConfig.current();
                if (cfg.enabled && cfg.wrapShortCircuit) {
                    this.concorde$pureNodes = prof.pureNodes;
                }
                return (cfg.enabled && cfg.dfCse) ? prof.optimizedRouter : prof.rawRouter;
            }
            return original.call(random);
        }

        @Inject(method = "wrap", at = @At("HEAD"), cancellable = true)
        private void concorde$shortCircuitWrap(DensityFunction df, CallbackInfoReturnable<DensityFunction> cir) {
            Set<DensityFunction> pure = this.concorde$pureNodes;
            if (pure != null && pure.contains(df)) {
                if (ConcordeConfig.current().debugCounters) {
                    ConcordeTelemetry.wrapShortCircuits.increment();
                }
                cir.setReturnValue(df);
            }
        }
    }

    /**
     * Cell fill: walk each of the cellWidth x cellWidth columns from top to bottom so
     * the height-independent part of a compiled function is evaluated once per column.
     * Sample order within the array is vanilla's.
     */
    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkColumnMixin {
        @Shadow @Final int cellWidth;
        @Shadow @Final int cellHeight;
        @Shadow int inCellX;
        @Shadow int inCellY;
        @Shadow int inCellZ;
        @Shadow int arrayIndex;

        @Inject(method = "fillAllDirectly", at = @At("HEAD"), cancellable = true)
        private void concorde$columnFill(double[] values, DensityFunction function, CallbackInfo ci) {
            if (!(function instanceof FoliosChunkConcorde4.BaseCompiledDf compiled) || !ConcordeConfig.current().enabled) return;
            int width = this.cellWidth, height = this.cellHeight, layer = width * width;
            if (values.length != layer * height) return;
            DensityFunction.FunctionContext self = (DensityFunction.FunctionContext) (Object) this;
            for (int x = 0; x < width; x++) {
                this.inCellX = x;
                for (int z = 0; z < width; z++) {
                    this.inCellZ = z;
                    this.inCellY = height - 1;
                    FoliosChunkConcorde4.RegSlab slab = compiled.column$begin(self);
                    try {
                        for (int y = height - 1; y >= 0; y--) {
                            this.inCellY = y;
                            int index = (height - 1 - y) * layer + x * width + z;
                            this.arrayIndex = index;
                            values[index] = compiled.column$next(slab, self);
                        }
                    } finally {
                        slab.release();
                    }
                }
            }
            this.arrayIndex = values.length;
            ci.cancel();
        }
    }

    /**
     * NoiseChunk$1 is the provider that fills interpolation slices (one column of
     * cellCountY+1 samples). While a band is active only the samples the cell loop
     * will read are computed; entries above the band are never read.
     */
    @Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$1")
    public abstract static class NoiseChunkSliceBandMixin {
        @Inject(method = "fillAllDirectly", at = @At("HEAD"), cancellable = true)
        private void concorde$bandSlice(double[] values, DensityFunction function, CallbackInfo ci) {
            if (!NoiseBandEngine.hasActiveBand()) return;
            int lo = Math.max(0, NoiseBandEngine.bandLo());
            int hi = Math.min(values.length - 1, NoiseBandEngine.bandHi());
            if (lo > hi) return;
            DensityFunction.ContextProvider self = (DensityFunction.ContextProvider) (Object) this;
            if (function instanceof FoliosChunkConcorde4.BaseCompiledDf compiled && lo < hi) {
                FoliosChunkConcorde4.RegSlab slab = compiled.column$begin(self.forIndex(lo));
                try {
                    for (int i = lo; i <= hi; i++) {
                        values[i] = compiled.column$next(slab, self.forIndex(i));
                    }
                } finally {
                    slab.release();
                }
            } else {
                for (int i = lo; i <= hi; i++) {
                    values[i] = function.compute(self.forIndex(i));
                }
            }
            ci.cancel();
        }
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$NoiseInterpolator")
    public abstract static class NoiseInterpolatorSliceMixin {
        @Shadow @Final private DensityFunction noiseFiller;

        @WrapMethod(method = "fillArray")
        private void concorde$bandedSlice(double[] values, DensityFunction.ContextProvider provider,
                                          Operation<Void> original) {
            if (NoiseBandEngine.hasActiveBand() && !(provider instanceof NoiseChunk)) {
                provider.fillAllDirectly(values, this.noiseFiller);
            } else {
                original.call(values, provider);
            }
        }
    }

    @Mixin(RandomState.class)
    public abstract static class RandomStateMixin implements RandomStateDuck {
        @Unique private volatile RouterProfile concorde$profile;
        @Unique private volatile NoiseRouter concorde$rawRouter;

        @Override public RouterProfile concorde$getProfile() { return concorde$profile; }
        @Override public void concorde$setProfile(RouterProfile profile) { this.concorde$profile = profile; }
        @Override public NoiseRouter concorde$getRawRouter() { return concorde$rawRouter; }
        @Override public void concorde$setRawRouter(NoiseRouter raw) { this.concorde$rawRouter = raw; }
    }

    /* =========================================================================
     * 6. NOISE-GEN MIXINS (B1 Scratch-Buffer Slab + O(1) Solid Collapse!)
     * ========================================================================= */
    /**
     * The biome step builds its climate sampler from the router, so it is handed the
     * compiled one here, as the NoiseChunk constructor is above. RandomState.router()
     * itself stays vanilla: other mods inspect it, and Streams Reflowing drops its own
     * shortcut for planning streams when it finds anything else there.
     */
    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenBiomeRouterMixin {
        @WrapOperation(method = "doCreateBiomes",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/level/levelgen/RandomState;router()Lnet/minecraft/world/level/levelgen/NoiseRouter;"),
                require = 0)
        private NoiseRouter concorde$compiledClimate(RandomState random, Operation<NoiseRouter> original) {
            RouterProfile prof = FoliosChunkConcorde4.getProfileSnapshot(random);
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (prof != null && cfg.enabled && cfg.dfCse) return prof.optimizedRouter;
            return original.call(random);
        }
    }

    @Mixin(Beardifier.class)
    public interface BeardifierAccess {
        @Accessor("pieceIterator")
        it.unimi.dsi.fastutil.objects.ObjectListIterator<?> concorde$getPieces();

        @Accessor("junctionIterator")
        it.unimi.dsi.fastutil.objects.ObjectListIterator<?> concorde$getJunctions();
    }

    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkVeinMixin implements CellAirBounds.VeinSource {
        @Unique private DensityFunction concorde$veinToggle;

        @ModifyArg(method = "<init>", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/world/level/levelgen/OreVeinifier;create(Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/PositionalRandomFactory;)Lnet/minecraft/world/level/levelgen/NoiseChunk$BlockStateFiller;"),
                index = 0)
        private DensityFunction concorde$rememberVeinToggle(DensityFunction toggle) {
            this.concorde$veinToggle = toggle;
            return toggle;
        }

        @Override
        public DensityFunction concorde$veinToggle() {
            return this.concorde$veinToggle;
        }
    }

    /**
     * Keeps Concorde's own fill running when a mod replaces the whole async fill
     * step instead of just the block loop inside it. The higher priority puts this
     * outside the other mod's wrapper. Without such a mod it only passes through.
     */
    @Mixin(value = NoiseBasedChunkGenerator.class, priority = 1500)
    public abstract static class NoiseFillKeeperMixin {
        /** Fill replacers checked to be speed-only, so that skipping them changes no terrain. */
        @Unique private static final String[] concorde$REPLACERS = {
                "org.codeberg.zenxarch.fastnoise.mixin.perf.noise.NoiseChunkGeneratorMixin",
        };
        /** Other mods' hooks on the fill step that may be skipped along with a replacer. */
        @Unique private static final String[] concorde$SKIPPABLE = {
                "io.github.steveplays28.noisium.mixin.NoiseChunkGeneratorMixin",
                "io.github.steveplays28.noisium.mixin.compat.lithium.LithiumNoiseChunkGeneratorMixin",
                "za.co.infernos.noisiumed.mixin.NoiseChunkGeneratorMixin",
                "za.co.infernos.noisiumed.mixin.compat.lithium.LithiumNoiseChunkGeneratorMixin",
        };
        @Unique private static volatile Boolean concorde$replaced;

        @Shadow @Final protected Holder<NoiseGeneratorSettings> settings;
        @Shadow protected abstract ChunkAccess doFill(Blender blender, StructureManager structureManager,
                                                      RandomState random, ChunkAccess chunk,
                                                      int cellMinY, int cellCountY);

        @WrapMethod(method = "lambda$fillFromNoise$11", require = 0)
        private ChunkAccess concorde$keepFill(ChunkAccess chunk, int cellCountY, NoiseSettings noise, int minY,
                                              Blender blender, StructureManager structureManager,
                                              RandomState random, int cellMinY,
                                              Operation<ChunkAccess> original) {
            if (!concorde$takesOver(blender, random)) {
                return original.call(chunk, cellCountY, noise, minY, blender, structureManager, random, cellMinY);
            }
            // What the vanilla fill step does around doFill.
            int top = chunk.getSectionIndex(cellCountY * noise.getCellHeight() - 1 + minY);
            int bottom = chunk.getSectionIndex(minY);
            List<LevelChunkSection> held = new ArrayList<>();
            for (int i = top; i >= bottom; i--) {
                LevelChunkSection section = chunk.getSection(i);
                section.acquire();
                held.add(section);
            }
            try {
                return doFill(blender, structureManager, random, chunk, cellMinY, cellCountY);
            } finally {
                for (LevelChunkSection section : held) section.release();
            }
        }

        /** True when a known replacer is present and Concorde's fill will accept this chunk. */
        @Unique
        private boolean concorde$takesOver(Blender blender, RandomState random) {
            Boolean replaced = concorde$replaced;
            if (replaced == null) {
                boolean found = false;
                for (String mixin : concorde$REPLACERS) {
                    found |= CellAirBounds.merged(NoiseBasedChunkGenerator.class, mixin);
                }
                if (found) {
                    // A hook from a mod not listed here may matter, so the fill step is then left alone.
                    List<String> known = new ArrayList<>(List.of(concorde$REPLACERS));
                    known.addAll(List.of(concorde$SKIPPABLE));
                    found = CellAirBounds.onlyHookedBy(NoiseBasedChunkGenerator.class, known,
                            ChunkAccess.class, int.class, NoiseSettings.class, int.class, Blender.class,
                            StructureManager.class, RandomState.class, int.class);
                }
                concorde$replaced = replaced = found;
            }
            if (!replaced || (Object) this.getClass() != NoiseBasedChunkGenerator.class) return false;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.noiseBanding) return false;
            if (blender != null && blender != Blender.empty()) return false;
            NoiseGeneratorSettings ngs = settings.value();
            if (!ngs.defaultBlock().is(Blocks.STONE) || ngs.defaultFluid().hasBlockEntity()
                    || ngs.noiseSettings().getCellWidth() != 4) return false;
            RouterProfile profile = FoliosChunkConcorde4.getOrCompile(random);
            if (profile == null || profile.initialDensityConstantOrLow) return false;
            ConcordeTelemetry.fillsKept.increment();
            return true;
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
            if (!cfg.enabled || !cfg.noiseBanding) return;
            if (blender != null && blender != Blender.empty()) return;

            NoiseGeneratorSettings ngs = settings.value();
            BlockState defaultBlock = ngs.defaultBlock();
            BlockState defaultFluid = ngs.defaultFluid();
            if (defaultBlock.hasBlockEntity() || defaultFluid.hasBlockEntity()) return;

            long t0 = System.nanoTime();
            NoiseSettings ns = ngs.noiseSettings();
            int cellW = ns.getCellWidth();
            int cellH = ns.getCellHeight();
            if (cellW != 4 || !defaultBlock.is(Blocks.STONE)) return;

            int worldMinY = cellMinY * cellH;
            int worldMaxY = (cellMinY + cellCountY) * cellH;
            int chunkMinX = chunk.getPos().getMinBlockX();
            int chunkMinZ = chunk.getPos().getMinBlockZ();
            int seaLevel = ngs.seaLevel();

            NoiseChunk nc;
            int reqMaxY;
            boolean guessed = false;
            int beardTop;
            NoiseBandEngine.ChunkScratchSlab slab = NoiseBandEngine.SLAB.get();

            try {
                nc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
                int[] prelim = NoiseBandEngine.samplePrelimGrid(nc, chunkMinX, chunkMinZ, slab.prelim);
                int maxPrelimRaw = NoiseBandEngine.maxOf(prelim);
                if (maxPrelimRaw <= worldMinY || maxPrelimRaw >= worldMaxY) return;

                RouterProfile prof = FoliosChunkConcorde4.getOrCompile(random);
                if (prof == null || prof.initialDensityConstantOrLow) return;

                /* Air is skipped only where the interval analysis proves it. A guessed
                   ceiling would silently cut off floating terrain from datapacks. */
                beardTop = CellAirBounds.beardTop(nc);
                int floorY = concorde$skipFloor(nc, chunk, beardTop, Math.max(seaLevel, maxPrelimRaw));
                reqMaxY = floorY >= worldMaxY || CellAirBounds.fillHooked() ? worldMaxY : FoliosChunkConcorde4.proveUpperAirY(
                        random, chunkMinX, chunkMinZ, floorY, worldMaxY, cellH);
                if (reqMaxY >= worldMaxY && !cfg.strictIntervalBanding) {
                    reqMaxY = FoliosChunkConcorde4.initialUpperY(
                            random, Math.max(seaLevel, maxPrelimRaw), cellH, worldMaxY);
                    guessed = reqMaxY < worldMaxY;
                }
                if (reqMaxY <= worldMinY) return;
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
                return;
            }

            if (reqMaxY < worldMaxY && !guessed) {
                ConcordeTelemetry.noiseIntervalsProved.increment();
                ConcordeTelemetry.provedCeilingSum.add(reqMaxY);
            }

            int hiIdx = Math.min(cellCountY, (int) Math.ceil((double) reqMaxY / cellH) - cellMinY);
            int loopMaxCy = Math.min(cellCountY - 1, hiIdx - 1);
            int cellCountXZ = 16 / cellW;

            int activeCells = Math.max(0, loopMaxCy + 1);
            ConcordeTelemetry.noiseBandCellsSkipped.add(
                    (long) Math.max(0, cellCountY - activeCells) * cellCountXZ * cellCountXZ);

            short[] topWorld = slab.topWorld;
            short[] topOcean = slab.topOcean;
            short initH = (short) (worldMinY - 1);
            Arrays.fill(topWorld, initH);
            Arrays.fill(topOcean, initH);

            int numSecs = chunk.getSections().length;
            boolean useDirect = true;
            boolean recount = CellAirBounds.sectionPatched() || ModFlags.HAS_LITHIUM;
            slab.ensureSections(numSecs);
            boolean[] dirty = slab.dirty;
            boolean[] wasEmpty = slab.wasEmpty;
            short[] nonEmpty = slab.nonEmpty;
            short[] tickBlk = slab.tickBlk;
            short[] tickFld = slab.tickFld;
            BlockState[] firstState = slab.firstState;
            boolean[] uniformSame = slab.uniformSame;
            Arrays.fill(dirty, 0, numSecs, false);
            if (useDirect) {
                for (int sy = 0; sy < numSecs; sy++) {
                    LevelChunkSection s = chunk.getSection(sy);
                    wasEmpty[sy] = (s != null && s.hasOnlyAir());
                }
                Arrays.fill(nonEmpty, 0, numSecs, (short) 0);
                Arrays.fill(tickBlk, 0, numSecs, (short) 0);
                Arrays.fill(tickFld, 0, numSecs, (short) 0);
                Arrays.fill(firstState, 0, numSecs, null);
                Arrays.fill(uniformSame, 0, numSecs, true);
            }

            BlockState air = Blocks.AIR.defaultBlockState();

            boolean hitTopPlane = false;
            NoiseBandEngine.setActiveBand(0, hiIdx);
            try {
                hitTopPlane = concorde$runCellLoop(nc, chunk, cellMinY, cellCountXZ, cellW, cellH,
                        chunkMinX, chunkMinZ, worldMinY, worldMaxY,
                        0, loopMaxCy, guessed && loopMaxCy < cellCountY - 1,
                        defaultBlock, air, useDirect, slab);
            } finally {
                NoiseBandEngine.clearActiveBand();
                nc.stopInterpolation();
            }

            // Terrain touching a guessed ceiling: compute the rest of the column too.
            if (hitTopPlane) {
                ConcordeTelemetry.spireExtends.increment();
                NoiseChunk topNc = createNoiseChunk(chunk, structureManager, blender, random);
                NoiseBandEngine.setActiveBand(loopMaxCy + 1, cellCountY);
                try {
                    concorde$runCellLoop(topNc, chunk, cellMinY, cellCountXZ, cellW, cellH,
                            chunkMinX, chunkMinZ, worldMinY, worldMaxY,
                            loopMaxCy + 1, cellCountY - 1, false,
                            defaultBlock, air, useDirect, slab);
                } finally {
                    NoiseBandEngine.clearActiveBand();
                    topNc.stopInterpolation();
                }
            }

            if (useDirect) {
                BlockState[][] secBufs = slab.secBufs;
                for (int sy = 0; sy < numSecs; sy++) {
                    if (!dirty[sy]) continue;
                    LevelChunkSection sec = chunk.getSection(sy);
                    if (wasEmpty[sy]) {
                        if (nonEmpty[sy] == 4096 && uniformSame[sy] && firstState[sy] != null) {
                            NoiseBandEngine.fillUniformSectionO1(
                                    sec, firstState[sy], nonEmpty[sy], tickBlk[sy], tickFld[sy]);
                            ConcordeTelemetry.noiseUniformSolid.increment();
                        } else {
                            BlockState[] buf = secBufs[sy];
                            PalettedContainer<BlockState> pc = sec.getStates();
                            for (int idx = 0; idx < 4096; idx++) {
                                BlockState b = buf[idx];
                                if (b != air) {
                                    pc.getAndSetUnchecked(idx & 15, idx >> 8, (idx >> 4) & 15, b);
                                }
                            }
                            LevelChunkSectionAccessor sacc = (LevelChunkSectionAccessor) sec;
                            sacc.concorde$setNonEmptyBlockCount(nonEmpty[sy]);
                            sacc.concorde$setTickingBlockCount(tickBlk[sy]);
                            sacc.concorde$setTickingFluidCount(tickFld[sy]);
                        }
                        if (recount) sec.recalcBlockCounts();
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

        /**
         * Height below which cells are always computed, whatever the density says:
         * aquifers can place fluid or barriers above air-density terrain, and the
         * beardifier adds terrain around structure pieces.
         */
        @Unique
        private static int concorde$skipFloor(NoiseChunk nc, ChunkAccess chunk,
                                              int beardTop, int surface) {
            int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
            // Aquifer fluid levels are bounded by the surface around their centres.
            for (int dz = -16; dz <= 32; dz += 8) {
                for (int dx = -16; dx <= 32; dx += 8) {
                    surface = Math.max(surface, nc.preliminarySurfaceLevel(minX + dx, minZ + dz));
                }
            }
            return Math.max(surface + 8, beardTop);
        }

        @Unique
        private static boolean concorde$runCellLoop(NoiseChunk nc, ChunkAccess chunk,
                                                    int cellMinY, int cellCountXZ, int cellW, int cellH,
                                                    int chunkMinX, int chunkMinZ, int worldMinY, int worldMaxY,
                                                    int loopMinCy, int loopMaxCy, boolean checkTopPlane,
                                                    BlockState defaultBlock, BlockState air, boolean useDirect,
                                                    NoiseBandEngine.ChunkScratchSlab slab) {
            boolean hitTop = false;
            nc.initializeForFirstCellX();
            NoiseChunkAccess acc = (NoiseChunkAccess) (Object) nc;
            Aquifer aquifer = acc.concorde$getAquifer();
            CellAirBounds.DryAquifer dry =
                    (Object) aquifer instanceof CellAirBounds.DryAquifer d ? d : null;
            CellAirBounds bounds = dry != null ? CellAirBounds.of(nc) : null;
            int airCells = 0, solidCells = 0;
            BlockPos.MutableBlockPos mpos = slab.mpos;
            short[] topWorld = slab.topWorld;
            short[] topOcean = slab.topOcean;
            boolean[] dirty = slab.dirty;
            boolean[] wasEmpty = slab.wasEmpty;
            short[] nonEmpty = slab.nonEmpty;
            short[] tickBlk = slab.tickBlk;
            short[] tickFld = slab.tickFld;
            BlockState[] firstState = slab.firstState;
            boolean[] uniformSame = slab.uniformSame;
            BlockState[][] secBufs = slab.secBufs;

            BlockState lastState = air;
            // lastIsAir: plain air, not written. lastAirLike: written, but counts as air.
            boolean lastIsAir = true, lastAirLike = false;
            boolean lastTickBlk = false, lastTickFld = false, lastBlocksMotion = false;

            for (int cx = 0; cx < cellCountXZ; cx++) {
                nc.advanceCellX(cx);
                for (int cz = 0; cz < cellCountXZ; cz++) {
                    int lastSy = -1;
                    LevelChunkSection curSec = null;
                    PalettedContainer<BlockState> curPc = null;
                    boolean curWasEmpty = false;
                    BlockState[] curBuf = null;
                    int needWorld = 0xFFFF;
                    int needOcean = 0xFFFF;
                    for (int cy = loopMaxCy; cy >= loopMinCy; cy--) {
                        int cellBaseY = (cellMinY + cy) * cellH;
                        /* A cell proved to be plain air needs no block-by-block work, and
                           one proved to be plain default block needs only the writes. */
                        boolean solid = false;
                        int cellTopY = cellBaseY + cellH - 1;
                        int x0 = chunkMinX + cx * cellW, z0 = chunkMinZ + cz * cellW;
                        if (bounds != null && !bounds.isBearded(x0, cellBaseY, z0,
                                x0 + cellW - 1, cellTopY, z0 + cellW - 1)) {
                            if (bounds.isNegative(cz, cy, cellBaseY, cellTopY)) {
                                if (dry.concorde$isDryRegion(x0, cellBaseY, z0,
                                        x0 + cellW - 1, cellTopY, z0 + cellW - 1)) {
                                    airCells++;
                                    continue;
                                }
                            } else {
                                solid = bounds.isDefaultBlock(cz, cy);
                            }
                        }
                        if (solid) solidCells++;
                        else nc.selectCellYZ(cy, cz);
                        boolean isTopCell = checkTopPlane && (cy == loopMaxCy);
                        for (int dy = cellH - 1; dy >= 0; dy--) {
                            int wy = cellBaseY + dy;
                            if (wy < worldMinY || wy >= worldMaxY) continue;
                            int sy = chunk.getSectionIndex(wy);
                            if (sy != lastSy) {
                                lastSy = sy;
                                curSec = chunk.getSection(sy);
                                if (useDirect) {
                                    curWasEmpty = wasEmpty[sy];
                                    if (curWasEmpty) {
                                        curPc = null;
                                        curBuf = dirty[sy] ? secBufs[sy] : null;
                                    } else {
                                        curPc = curSec.getStates();
                                        curBuf = null;
                                    }
                                }
                            }
                            int ly = wy & 15;
                            boolean isTopRow = isTopCell && (dy == cellH - 1);
                            if (!solid) nc.updateForY(wy, (double) dy / (double) cellH);
                            for (int dx = 0; dx < cellW; dx++) {
                                int lx = cx * cellW + dx;
                                int wx = chunkMinX + lx;
                                if (!solid) nc.updateForX(wx, (double) dx / (double) cellW);
                                for (int dz = 0; dz < cellW; dz++) {
                                    int lz = cz * cellW + dz;
                                    int wz = chunkMinZ + lz;
                                    BlockState st = defaultBlock;
                                    if (!solid) {
                                        nc.updateForZ(wz, (double) dz / (double) cellW);
                                        st = acc.concorde$getInterpolatedState();
                                        if (st == null) st = defaultBlock;
                                    }
                                    if (st != lastState) {
                                        lastState = st;
                                        if (st == air) lastIsAir = true;
                                        else if (st == defaultBlock) { lastIsAir = false; lastAirLike = false; lastTickBlk = false; lastTickFld = false; lastBlocksMotion = true; }
                                        else { lastIsAir = false; lastAirLike = st.isAir(); lastTickBlk = !lastAirLike && st.isRandomlyTicking(); lastTickFld = st.getFluidState().isRandomlyTicking(); lastBlocksMotion = st.blocksMotion(); }
                                    }
                                    if (lastIsAir) continue;
                                    if (isTopRow) hitTop = true;
                                    if (useDirect) {
                                        if (curWasEmpty) {
                                            if (curBuf == null) {
                                                curBuf = dirty[sy] ? secBufs[sy] : slab.getOrInitSecBuf(sy, air);
                                            }
                                            curBuf[(ly << 8) | (lz << 4) | lx] = st;
                                            BlockState fs0 = firstState[sy];
                                            if (fs0 == null) {
                                                firstState[sy] = st;
                                            } else if (fs0 != st) {
                                                uniformSame[sy] = false;
                                            }
                                            if (!lastAirLike) nonEmpty[sy]++;
                                            if (lastTickBlk) tickBlk[sy]++;
                                            if (lastTickFld) tickFld[sy]++;
                                        } else {
                                            curPc.getAndSetUnchecked(lx, ly, lz, st);
                                        }
                                    } else {
                                        curSec.setBlockState(lx, ly, lz, st, false);
                                    }
                                    dirty[sy] = true;
                                    if (aquifer != null && aquifer.shouldScheduleFluidUpdate() && !st.getFluidState().isEmpty()) {
                                        mpos.set(wx, wy, wz);
                                        chunk.markPosForPostprocessing(mpos);
                                    }
                                    int bit = 1 << ((dz << 2) | dx);
                                    if (!lastAirLike && (needWorld & bit) != 0) {
                                        needWorld &= ~bit;
                                        topWorld[(lz << 4) | lx] = (short) wy;
                                    }
                                    if (lastBlocksMotion && (needOcean & bit) != 0) {
                                        needOcean &= ~bit;
                                        topOcean[(lz << 4) | lx] = (short) wy;
                                    }
                                }
                            }
                        }
                    }
                }
                nc.swapSlices();
            }
            ConcordeTelemetry.airCellsSkipped.add(airCells);
            ConcordeTelemetry.solidCellsAnswered.add(solidCells);
            return hitTop;
        }
    }

    /* =========================================================================
     * 7. SURFACE (TB#159 zero-alloc Supplier + single-biome halo bypass!) & FEATURES
     * ========================================================================= */
    @Mixin(SurfaceSystem.class)
    public abstract static class SurfaceSystemMixin {
        @WrapMethod(method = "buildSurface")
        private void concorde$sliceSurface(RandomState randomState, BiomeManager biomeManager,
                                           Registry<Biome> biomes, boolean useLegacyRandom,
                                           WorldGenerationContext ctx, ChunkAccess chunk,
                                           NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource,
                                           Operation<Void> original) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            Holder<Biome> prev = SurfaceCompiler.TL_SINGLE_BIOME.get();
            try {
                SurfaceCompiler.clearSingleBiome();
                if (cfg.enabled && cfg.surfaceCompiler) {
                    ruleSource = SurfaceCompiler.sliceForChunk(ruleSource, chunk, biomeManager, biomes);
                    BiomeManager.NoiseBiomeSource source =
                            ((BiomeManagerAccessor) (Object) biomeManager).concorde$getNoiseBiomeSource();
                    if (source.getClass() == WorldGenRegion.class) {
                        SurfaceBiomeLookup cells = new SurfaceBiomeLookup((WorldGenRegion) source, chunk.getPos());
                        // Another mod's hook on the biome lookup must keep seeing every call.
                        biomeManager = CellAirBounds.biomeLookupHooked() ? biomeManager.withDifferentSource(cells)
                                : new SurfaceBiomeLookup.Manager(cells,
                                        ((BiomeManagerAccessor) (Object) biomeManager).concorde$getBiomeZoomSeed());
                    }
                }
                original.call(randomState, biomeManager, biomes, useLegacyRandom, ctx, chunk, noiseChunk, ruleSource);
            } finally {
                if (prev == null) SurfaceCompiler.clearSingleBiome(); else SurfaceCompiler.TL_SINGLE_BIOME.set(prev);
            }
        }
    }

    @Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$Context")
    public abstract static class SurfaceRulesContextMixin implements com.google.common.base.Supplier<Holder<Biome>> {
        @Shadow @Final private Function<BlockPos, Holder<Biome>> biomeGetter;
        @Shadow @Final private BlockPos.MutableBlockPos pos;

        @Unique private Holder<Biome> concorde$cachedBiome;
        @Unique private Holder<Biome> concorde$singleBiome;

        @Override
        public Holder<Biome> get() {
            Holder<Biome> s = this.concorde$singleBiome;
            if (s != null) return s;
            Holder<Biome> c = this.concorde$cachedBiome;
            if (c == null) {
                c = this.biomeGetter.apply(this.pos);
                this.concorde$cachedBiome = c;
            }
            return c;
        }

        @Inject(method = "updateY", at = @At("HEAD"), require = 0)
        private void concorde$resetBiomeCache(int stoneDepthAbove, int stoneDepthBelow, int waterHeight,
                                              int blockX, int blockY, int blockZ, CallbackInfo ci) {
            this.pos.set(blockX, blockY, blockZ);
            this.concorde$cachedBiome = null;
            this.concorde$singleBiome = SurfaceCompiler.TL_SINGLE_BIOME.get();
        }

        @WrapOperation(method = "updateY",
                at = @At(value = "INVOKE",
                        target = "Lcom/google/common/base/Suppliers;memoize(Lcom/google/common/base/Supplier;)Lcom/google/common/base/Supplier;"),
                require = 0)
        private com.google.common.base.Supplier<Holder<Biome>> concorde$reuseBiomeSupplier(
                com.google.common.base.Supplier<Holder<Biome>> delegate,
                Operation<com.google.common.base.Supplier<Holder<Biome>>> original) {
            return this;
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
            if (!cfg.enabled || !cfg.placementStreams) return;
            Boolean res = PlacementStreams.tryPlaceFast(cfg, (PlacedFeature) (Object) this,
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
            if ((Object) this.getClass() != OreFeature.class) return;
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fastOre) return;
            Boolean res = FeatureShield.tryFastOre(cfg, level, random, config, minX, maxX, minZ, maxZ,
                    minY, maxY, x, y, z, width, height);
            if (res != null) cir.setReturnValue(res);
        }
    }

    /* =========================================================================
     * 8. STRUCTURES
     * ========================================================================= */
    @Mixin(StructureTemplate.class)
    public static class StructureTemplateMixin {
        @WrapMethod(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
        private ObjectArrayList<StructureTemplate.StructureBlockInfo> concorde$cachedJigsaw(
                BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                Operation<ObjectArrayList<StructureTemplate.StructureBlockInfo>> original) {
            if (block != Blocks.JIGSAW) return original.call(offset, settings, block, absolute);
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fastJigsaw) return original.call(offset, settings, block, absolute);
            ObjectArrayList<StructureTemplate.StructureBlockInfo> hit =
                    FeatureShield.getCachedJigsaw((StructureTemplate) (Object) this, offset, settings, block, absolute);
            if (hit != null) return hit;
            ObjectArrayList<StructureTemplate.StructureBlockInfo> res = original.call(offset, settings, block, absolute);
            FeatureShield.storeCachedJigsaw((StructureTemplate) (Object) this, settings, offset, absolute, res);
            return res;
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

    /* Vanilla places structures on one thread. Pieces, processors and some mods keep
       mutable state across chunks, so parallel FEATURES steps must take turns here. */
    @Mixin(StructureStart.class)
    public abstract static class StructurePlaceSerialMixin {
        @Unique private static final ReentrantLock CONCORDE$PLACE_LOCK = new ReentrantLock();

        @WrapMethod(method = "placeInChunk")
        private void concorde$serialPlace(WorldGenLevel level, StructureManager structureManager,
                                          net.minecraft.world.level.chunk.ChunkGenerator generator,
                                          RandomSource random,
                                          net.minecraft.world.level.levelgen.structure.BoundingBox box,
                                          net.minecraft.world.level.ChunkPos chunkPos,
                                          Operation<Void> original) {
            CONCORDE$PLACE_LOCK.lock();
            try {
                original.call(level, structureManager, generator, random, box, chunkPos);
            } finally {
                CONCORDE$PLACE_LOCK.unlock();
            }
        }
    }

    /* Jigsaw assembly and structure placement can now read one template palette from two
       threads, and vanilla fills this per-block cache lazily in a plain HashMap. */
    @Mixin(StructureTemplate.Palette.class)
    public static class PaletteCacheMixin {
        @Shadow @Final @Mutable
        private java.util.Map<Block, List<StructureTemplate.StructureBlockInfo>> cache;

        @Inject(method = "<init>", at = @At("TAIL"))
        private void concorde$concurrentCache(CallbackInfo ci) {
            this.cache = new java.util.concurrent.ConcurrentHashMap<>(this.cache);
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
     * 9. DIRECT NBT & POOLED DEFLATE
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
            if (cfg.enabled && cfg.directNbtSerialize && ops == NbtOps.INSTANCE && value != null) {
                DataResult<Tag> fast = FastChunkNbt.tryEncodePalettedContainer(cfg, codec, value);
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

    /* =========================================================================
     * 10. CHUNK MAP: TELEMETRY + CONFLICT-AWARE PARALLEL DAG + AUTOSAVE GUARD
     * ========================================================================= */
    @Mixin(ChunkMap.class)
    public abstract static class ChunkMapTelemetryMixin {
        @WrapMethod(method = "applyStep", require = 0)
        private CompletableFuture<ChunkAccess> concorde$trackStageAndCps(GenerationChunkHolder holder, ChunkStep step,
                                                                         StaticCache2D<GenerationChunkHolder> cache,
                                                                         Operation<CompletableFuture<ChunkAccess>> original) {
            ChunkStatus status = step.targetStatus();
            boolean isFull = (status == ChunkStatus.FULL);
            boolean profile = StageProfiler.enabled() && !ParallelMailbox.shouldIntercept(step);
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
        @Shadow @Final private BlockableEventLoop<Runnable> mainThreadExecutor;
        /** Vanilla gives each level its own generation queue, so each level gets its own structure thread. */
        @Unique private final StructureLane concorde$structureLane = new StructureLane();

        @WrapMethod(method = "applyStep")
        private CompletableFuture<ChunkAccess> concorde$parallelStep(GenerationChunkHolder holder, ChunkStep step,
                                                                     StaticCache2D<GenerationChunkHolder> cache,
                                                                     Operation<CompletableFuture<ChunkAccess>> original) {
            if (step.targetStatus() == ChunkStatus.STRUCTURE_STARTS
                    && (this.concorde$structureLane.busy() || ParallelMailbox.parallelAllowed())) {
                // Loading and generating both take the lane, so this step stays one at a time and in order.
                return this.concorde$structureLane.run(() -> original.call(holder, step, cache));
            }
            if (ParallelMailbox.shouldIntercept(step)) {
                CompletableFuture<ChunkAccess> f = ParallelMailbox.submitOrVanilla(
                        (ChunkMap) (Object) this, this.level, holder, step, cache,
                        this.mainThreadExecutor, () -> original.call(holder, step, cache));
                if (f != null) return f;
            }
            return original.call(holder, step, cache);
        }
    }

    @Mixin(ChunkMap.class)
    public abstract static class ChunkMapSaveGuardMixin {
        @Shadow @Final ServerLevel level;

        @Inject(method = "saveChunkIfNeeded", at = @At("HEAD"), cancellable = true, require = 0)
        private void concorde$deferBusyAutosave(ChunkHolder holder, CallbackInfoReturnable<Boolean> cir) {
            if (ParallelMailbox.isChunkBusy(this.level.dimension(), holder.getPos())) {
                ConcordeTelemetry.autosaveDeferred.increment();
                cir.setReturnValue(false);
            }
        }
    }

    /**
     * A chunk that is not ready to be saved has its unload put back on the queue that is being
     * drained, so vanilla's server thread goes round that queue until the tick runs out. Here each
     * such chunk is looked at once per tick. A flushing save keeps the vanilla behaviour, because it
     * needs the queue to be empty before it returns.
     *
     * <p>Stopping is deferred too. A holder can wait on a task that only the server thread can run,
     * and vanilla's spin never lets it run, so a stop in the middle of a pregen can hang for good
     * (seen without this mod installed). The stop loop runs those tasks between its passes and goes
     * on until nothing is left to unload, so nothing is skipped.
     */
    @Mixin(ChunkMap.class)
    public abstract static class ChunkMapUnloadMixin {
        @Shadow @Final ServerLevel level;
        @Shadow private void scheduleUnload(long chunkPos, ChunkHolder holder) { throw new AssertionError(); }

        // Server thread only: the unload queue is drained there.
        @Unique private final List<Runnable> concorde$waiting = new ArrayList<>();
        @Unique private int concorde$saving;

        @WrapOperation(method = "lambda$scheduleUnload$12",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ChunkMap;scheduleUnload(JLnet/minecraft/server/level/ChunkHolder;)V"),
                require = 0)
        private void concorde$waitForNextTick(ChunkMap map, long chunkPos, ChunkHolder holder, Operation<Void> original) {
            ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.calmUnloading || concorde$saving > 0) {
                original.call(map, chunkPos, holder);
                return;
            }
            ConcordeTelemetry.unloadWaits.increment();
            this.concorde$waiting.add(() -> scheduleUnload(chunkPos, holder));
        }

        // Deferring is only safe with the two hooks below, so unlike the wrap above they are required.
        @Inject(method = "processUnloads", at = @At("HEAD"))
        private void concorde$requeueWaiting(BooleanSupplier hasMoreTime, CallbackInfo ci) {
            ConcordeTelemetry.unloadPasses.increment();
            if (this.concorde$waiting.isEmpty()) return;
            List<Runnable> due = new ArrayList<>(this.concorde$waiting);
            this.concorde$waiting.clear();
            for (Runnable retry : due) retry.run();
        }

        @WrapMethod(method = "saveAllChunks")
        private void concorde$saveWithoutDeferring(boolean flush, Operation<Void> original) {
            if (!flush) {
                original.call(false);
                return;
            }
            this.concorde$saving++;
            try {
                original.call(true);
            } finally {
                this.concorde$saving--;
            }
        }
    }

    /**
     * The End's island shape is a function of the column only, and vanilla recomputes it from 625 noise samples for
     * every height probe, biome lookup and, with some datapacks, every block. Vanilla's own arithmetic is left as it
     * is; only the repeated work is answered from {@link EndIslandCache}.
     */
    @Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$EndIslandDensityFunction")
    public abstract static class EndIslandMixin {
        @WrapMethod(method = "getHeightValue")
        private static float concorde$rememberHeight(SimplexNoise noise, int x, int z, Operation<Float> original) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.dfCse) return original.call(noise, x, z);
            EndIslandCache cache = EndIslandCache.of(noise);
            int slot = EndIslandCache.slot(x, z);
            long key = EndIslandCache.key(x, z);
            if (cache.hasHeight(slot, key)) return cache.height(slot);
            float height = original.call(noise, x, z);
            cache.putHeight(slot, key, height);
            return height;
        }

        @WrapOperation(method = "getHeightValue",
                at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/level/levelgen/synth/SimplexNoise;getValue(DD)D"),
                require = 0)
        private static double concorde$rememberIslandNoise(SimplexNoise noise, double x, double z,
                                                           Operation<Double> original) {
            int ix = (int) x, iz = (int) z;
            if (ix != x || iz != z) return original.call(noise, x, z);
            EndIslandCache cache = EndIslandCache.of(noise);
            int slot = EndIslandCache.slot(ix, iz);
            long key = EndIslandCache.key(ix, iz);
            if (cache.hasCell(slot, key)) return cache.cell(slot);
            double value = original.call(noise, x, z);
            cache.putCell(slot, key, value);
            return value;
        }
    }

    /* The next three are vanilla loops that allocate an object on every call, rewritten to do the same work without
     * it. They run once per block or per spline evaluation. */

    // Low priority: another mod that rewrites this method wins.
    @Mixin(value = MaterialRuleList.class, priority = 500)
    public abstract static class MaterialRuleListMixin {
        @Shadow @Final private List<NoiseChunk.BlockStateFiller> materialRuleList;

        /**
         * @author Folio's Chunk Concorde
         * @reason the same first-non-null search without an iterator per block
         */
        @Overwrite
        public BlockState calculate(DensityFunction.FunctionContext context) {
            List<NoiseChunk.BlockStateFiller> fillers = this.materialRuleList;
            for (int i = 0, size = fillers.size(); i < size; i++) {
                BlockState state = fillers.get(i).calculate(context);
                if (state != null) return state;
            }
            return null;
        }
    }

    // Low priority: another mod that rewrites this method wins.
    @Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$SequenceRule", priority = 500)
    public abstract static class SurfaceSequenceRuleMixin {
        @Shadow @Final private List<SurfaceRules.SurfaceRule> rules;

        /**
         * @author Folio's Chunk Concorde
         * @reason the same first-non-null search without an iterator per block and rule
         */
        @Overwrite
        public BlockState tryApply(int x, int y, int z) {
            List<SurfaceRules.SurfaceRule> sequence = this.rules;
            for (int i = 0, size = sequence.size(); i < size; i++) {
                BlockState state = sequence.get(i).tryApply(x, y, z);
                if (state != null) return state;
            }
            return null;
        }
    }

    // Low priority: another mod that rewrites this method wins.
    @Mixin(value = CubicSpline.Multipoint.class, priority = 500)
    public abstract static class SplineIntervalMixin {
        /**
         * @author Folio's Chunk Concorde
         * @reason vanilla's binary search, written out so that no predicate object is made per lookup
         */
        @Overwrite
        private static int findIntervalStart(float[] locations, float start) {
            int min = 0;
            int count = locations.length;
            while (count > 0) {
                int half = count / 2;
                int middle = min + half;
                if (start < locations[middle]) {
                    count = half;
                } else {
                    min = middle + 1;
                    count -= half + 1;
                }
            }
            return min - 1;
        }
    }

    /**
     * Decoration reads blocks in runs from one chunk, and the region looks the chunk up again for each. A region
     * lives for one step, in which the chunk at a position does not change its blocks' storage, so the last one
     * found is kept for reads.
     */
    @Mixin(WorldGenRegion.class)
    public abstract static class RegionBlockReadMixin {
        @Unique private ChunkAccess concorde$lastRead;

        @Redirect(method = "getBlockState", require = 0, at = @At(value = "INVOKE",
                target = "Lnet/minecraft/server/level/WorldGenRegion;getChunk(II)Lnet/minecraft/world/level/chunk/ChunkAccess;"))
        private ChunkAccess concorde$sameChunkAsBefore(WorldGenRegion region, int x, int z) {
            ChunkAccess last = this.concorde$lastRead;
            if (last != null && last.getPos().x == x && last.getPos().z == z) return last;
            ChunkAccess found = region.getChunk(x, z);
            this.concorde$lastRead = found;
            return found;
        }
    }
}
