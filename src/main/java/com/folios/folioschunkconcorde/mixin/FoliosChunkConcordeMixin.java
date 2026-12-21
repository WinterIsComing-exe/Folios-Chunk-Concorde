package com.folios.folioschunkconcorde.mixin;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SurfaceCompiler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ConcordeFlow;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SlipstreamIO;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.FeatureShield;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.DiskFeature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.OutputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

public final class FoliosChunkConcordeMixin {
    private FoliosChunkConcordeMixin() { }

    @Mixin(NoiseChunk.class)
    public interface NoiseChunkAccess {
        @Invoker("getInterpolatedState")
        BlockState concorde$getInterpolatedState();

        @Accessor("cellWidth")
        int concorde$getCellWidth();

        @Accessor("cellHeight")
        int concorde$getCellHeight();
    }

    @Mixin(NoiseChunk.class)
    public static class NoiseChunkMixin {
        @Unique private int[] concorde$prelimCache;
        @Unique private int concorde$baseX;
        @Unique private int concorde$baseZ;

        @Inject(method = "preliminarySurfaceLevel", at = @At("HEAD"), cancellable = true)
        private void concorde$getPrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled || concorde$prelimCache == null) return;
            int lx = (x - concorde$baseX) >> 2;
            int lz = (z - concorde$baseZ) >> 2;
            if (lx >= 0 && lx <= 4 && lz >= 0 && lz <= 4) {
                int v = concorde$prelimCache[lz * 5 + lx];
                if (v != Integer.MIN_VALUE) cir.setReturnValue(v);
            }
        }

        @Inject(method = "preliminarySurfaceLevel", at = @At("RETURN"))
        private void concorde$setPrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled) return;
            if (concorde$prelimCache == null) {
                concorde$baseX = x & ~15;
                concorde$baseZ = z & ~15;
                concorde$prelimCache = new int[25];
                Arrays.fill(concorde$prelimCache, Integer.MIN_VALUE);
            }
            int lx = (x - concorde$baseX) >> 2;
            int lz = (z - concorde$baseZ) >> 2;
            if (lx >= 0 && lx <= 4 && lz >= 0 && lz <= 4) {
                concorde$prelimCache[lz * 5 + lx] = cir.getReturnValue();
            }
        }
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenMixin {
        @Shadow @Final protected Holder<NoiseGeneratorSettings> settings;
        @Shadow protected abstract NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager sm,
                                                               Blender blender, RandomState random);

        @Inject(method = "doCreateBiomes", at = @At("HEAD"), cancellable = true)
        private void concorde$fastBiomes(Blender blender, RandomState random, StructureManager structureManager,
                                         ChunkAccess chunk, CallbackInfo ci) {
            if (!ConcordeConfig.enabled || (!ConcordeConfig.biomeCache && !ConcordeConfig.geoSleepEnabled)) return;
            if (blender != null && blender != Blender.empty()) return;

            NoiseGeneratorSettings cfg = settings.value();
            boolean sleeping = false;
            int crustBottomY = Integer.MIN_VALUE;

            if (ConcordeConfig.geoSleepEnabled && cfg.defaultBlock().is(Blocks.STONE) && chunk.getHeight() > 128) {
                NoiseChunk fullNc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
                int minX = chunk.getPos().getMinBlockX();
                int minZ = chunk.getPos().getMinBlockZ();
                int[] prelim = NoiseBandEngine.samplePrelimGrid(fullNc, minX, minZ);
                crustBottomY = GeoSleepEngine.computeCrustBottomY(chunk, NoiseBandEngine.minOf(prelim),
                        cfg.seaLevel(), cfg.defaultBlock());
                if (crustBottomY != Integer.MIN_VALUE) {
                    if (GeoSleepEngine.hasDeepStructure(chunk, structureManager, crustBottomY)) {
                        GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_EAGER, crustBottomY);
                        ConcordeTelemetry.geoEagerStructures.increment();
                    } else if (ConcordeConfig.smartApertures && GeoSleepEngine.hasApertureAtCrust(
                            cfg.noiseRouter().finalDensity(), minX, minZ, crustBottomY)) {
                        int deeper = crustBottomY - 16;
                        if (deeper > chunk.getMinBuildHeight() + 16
                                && !GeoSleepEngine.hasApertureAtCrust(cfg.noiseRouter().finalDensity(), minX, minZ, deeper)) {
                            crustBottomY = deeper;
                            sleeping = true;
                            GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                            ConcordeTelemetry.geoSleepChunks.increment();
                        } else {
                            GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_EAGER, crustBottomY);
                            ConcordeTelemetry.geoEagerApertures.increment();
                        }
                    } else {
                        sleeping = true;
                        GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                        ConcordeTelemetry.geoSleepChunks.increment();
                    }
                }
            }

            ChunkGenerator gen = (ChunkGenerator) (Object) this;
            NoiseBandEngine.fillBiomesFast(chunk, gen.getBiomeSource(), random.sampler(), sleeping, crustBottomY);
            ci.cancel();
        }

        @Inject(method = "doFill", at = @At("HEAD"), cancellable = true)
        private void concorde$bandedDoFill(Blender blender, StructureManager structureManager, RandomState random,
                                           ChunkAccess chunk, int cellMinY, int cellCountY,
                                           CallbackInfoReturnable<ChunkAccess> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.noiseBanding
                    || FoliosChunkConcorde1.HAS_NOISIUM || FoliosChunkConcorde1.HAS_C2ME) return;
            if (blender != null && blender != Blender.empty()) return;

            NoiseGeneratorSettings cfg = settings.value();
            BlockState defaultBlock = cfg.defaultBlock();
            BlockState defaultFluid = cfg.defaultFluid();
            if (defaultBlock.hasBlockEntity() || defaultFluid.hasBlockEntity()) return;

            SlipstreamIO.notePregenActivity();
            long t0 = System.nanoTime();
            NoiseSettings ns = cfg.noiseSettings();
            int cellW = ns.getCellWidth();
            int cellH = ns.getCellHeight();
            int worldMinY = cellMinY * cellH;
            int worldMaxY = (cellMinY + cellCountY) * cellH;
            int chunkMinX = chunk.getPos().getMinBlockX();
            int chunkMinZ = chunk.getPos().getMinBlockZ();
            int seaLevel = cfg.seaLevel();

            // Keep full-height NoiseChunk on chunk (never poison SurfaceSystem!)
            NoiseChunk fullNc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
            int[] prelim = NoiseBandEngine.samplePrelimGrid(fullNc, chunkMinX, chunkMinZ);
            int maxPrelim = Math.max(seaLevel, NoiseBandEngine.maxOf(prelim));

            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.getProtoMeta(chunk);
            boolean sleeping = ConcordeConfig.geoSleepEnabled && meta != null
                    && meta.state == GeoSleepEngine.STATE_SLEEPING;
            int crustBottomY = sleeping ? meta.crustBottomY : worldMinY;

            // Rule #6: strictly pad active noise window by +-1 full cell around crust seam & sky ceiling!
            int reqMinY = sleeping ? Math.max(worldMinY, crustBottomY - cellH) : worldMinY;
            int reqMaxY = Math.min(worldMaxY, maxPrelim + 16 + cellH);
            NoiseGeneratorSettings bandedCfg = NoiseBandEngine.makeBandedSettings(cfg, reqMinY, reqMaxY);
            NoiseSettings bns = bandedCfg.noiseSettings();

            int bCellMinY = Mth.floorDiv(bns.minY(), cellH);
            int bCellCountY = Mth.floorDiv(bns.height(), cellH);
            int cellCountXZ = 16 / cellW;

            int skippedCells = Math.max(0, (cellCountY - bCellCountY) * cellCountXZ * cellCountXZ);
            ConcordeTelemetry.noiseBandCellsSkipped.add(skippedCells);

            if (sleeping) {
                NoiseBandEngine.fillSealedStrata(chunk, crustBottomY, defaultBlock);
            }

            Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
            Aquifer.FluidStatus seaFs = new Aquifer.FluidStatus(seaLevel, defaultFluid);
            Aquifer.FluidPicker picker = (x, y, z) -> y < Math.min(-54, seaLevel) ? lava : seaFs;
            Beardifier beard = Beardifier.forStructuresInChunk(structureManager, chunk.getPos());

            // Strictly LOCAL banded NoiseChunk (never stored on chunk!)
            NoiseChunk bandNc = NoiseChunk.forChunk(chunk, random, beard, bandedCfg, picker, Blender.empty());

            short[] topWorld = NoiseBandEngine.TL_TOP_WORLD.get();
            short[] topOcean = NoiseBandEngine.TL_TOP_OCEAN.get();
            short initH = (short) (sleeping ? (crustBottomY - 1) : (worldMinY - 1));
            Arrays.fill(topWorld, initH);
            Arrays.fill(topOcean, initH);

            int numSecs = chunk.getSections().length;
            boolean useDirect = !FoliosChunkConcorde1.HAS_LITHIUM;
            @SuppressWarnings("unchecked")
            PalettedContainer<BlockState>[] locked = useDirect ? new PalettedContainer[numSecs] : null;
            boolean[] dirty = new boolean[numSecs];

            try {
                bandNc.initializeForFirstCellX();
                NoiseChunkAccess acc = (NoiseChunkAccess) (Object) bandNc;
                for (int cx = 0; cx < cellCountXZ; cx++) {
                    bandNc.advanceCellX(cx);
                    for (int cz = 0; cz < cellCountXZ; cz++) {
                        int lastSy = -1;
                        LevelChunkSection curSec = null;
                        PalettedContainer<BlockState> curPc = null;
                        for (int cy = bCellCountY - 1; cy >= 0; cy--) {
                            bandNc.selectCellYZ(cy, cz);
                            int cellBaseY = (bCellMinY + cy) * cellH;
                            for (int dy = cellH - 1; dy >= 0; dy--) {
                                int wy = cellBaseY + dy;
                                if (sleeping && wy < crustBottomY) continue;
                                if (wy < worldMinY || wy >= worldMaxY) continue;
                                int sy = chunk.getSectionIndex(wy);
                                if (sy != lastSy) {
                                    lastSy = sy;
                                    curSec = chunk.getSection(sy);
                                    if (useDirect) {
                                        curPc = locked[sy];
                                        if (curPc == null) {
                                            curPc = curSec.getStates();
                                            curPc.acquire();
                                            locked[sy] = curPc;
                                        }
                                    }
                                }
                                int ly = wy & 15;
                                bandNc.updateForY(wy, (double) dy / (double) cellH);
                                for (int dx = 0; dx < cellW; dx++) {
                                    int lx = cx * cellW + dx;
                                    bandNc.updateForX(chunkMinX + lx, (double) dx / (double) cellW);
                                    for (int dz = 0; dz < cellW; dz++) {
                                        int lz = cz * cellW + dz;
                                        bandNc.updateForZ(chunkMinZ + lz, (double) dz / (double) cellW);
                                        BlockState st = acc.concorde$getInterpolatedState();
                                        if (st == null) st = defaultBlock;
                                        if (st.isAir()) continue;
                                        if (useDirect) {
                                            curPc.getAndSetUnchecked(lx, ly, lz, st);
                                        } else {
                                            curSec.setBlockState(lx, ly, lz, st, false);
                                        }
                                        dirty[sy] = true;
                                        int col = (lz << 4) | lx;
                                        if (wy > topWorld[col]) topWorld[col] = (short) wy;
                                        if (st.blocksMotion() && wy > topOcean[col]) topOcean[col] = (short) wy;
                                    }
                                }
                            }
                        }
                    }
                    bandNc.swapSlices();
                }
            } finally {
                bandNc.stopInterpolation();
                if (useDirect) {
                    for (int sy = 0; sy < numSecs; sy++) {
                        if (locked[sy] != null) {
                            locked[sy].release();
                            if (dirty[sy]) chunk.getSection(sy).recalcBlockCounts();
                        }
                    }
                }
            }

            NoiseBandEngine.commitHeightmaps(chunk, topWorld, topOcean, worldMinY);
            ConcordeTelemetry.noiseChunksBanded.increment();
            ConcordeTelemetry.noiseNanos.add(System.nanoTime() - t0);
            cir.setReturnValue(chunk);
        }

        @Inject(method = "applyCarvers", at = @At("HEAD"), cancellable = true)
        private void concorde$skipSleepingCarvers(WorldGenRegion level, long seed, RandomState random,
                                                  BiomeManager biomeManager, StructureManager structureManager,
                                                  ChunkAccess chunk, GenerationStep.Carving step, CallbackInfo ci) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return;
            if (GeoSleepEngine.isSleeping(chunk)) {
                ConcordeTelemetry.carverChunksSkipped.increment();
                ci.cancel();
            }
        }
    }

    @Mixin(ChunkGenerator.class)
    public static class ChunkGenDecorMixin {
        @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
        private void concorde$enterDecor(WorldGenLevel level, ChunkAccess chunk, StructureManager sm, CallbackInfo ci) {
            if (!ConcordeConfig.enabled) return;
            SlipstreamIO.notePregenActivity();
            ConcordeFlow.enterDecor(chunk.getPos());
        }

        @Inject(method = "applyBiomeDecoration", at = @At("RETURN"))
        private void concorde$exitDecor(WorldGenLevel level, ChunkAccess chunk, StructureManager sm, CallbackInfo ci) {
            if (!ConcordeConfig.enabled) return;
            ConcordeFlow.exitDecor(chunk.getPos());
        }
    }

    @Mixin(SurfaceSystem.class)
    public abstract static class SurfaceSystemMixin {
        @Shadow public abstract void buildSurface(RandomState randomState, BiomeManager biomeManager,
                                                  Registry<Biome> biomes, boolean useLegacyRandom,
                                                  WorldGenerationContext ctx, ChunkAccess chunk,
                                                  NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource);

        @Inject(method = "buildSurface", at = @At("HEAD"), cancellable = true)
        private void concorde$sliceSurface(RandomState randomState, BiomeManager biomeManager,
                                           Registry<Biome> biomes, boolean useLegacyRandom,
                                           WorldGenerationContext ctx, ChunkAccess chunk,
                                           NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource,
                                           CallbackInfo ci) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.surfaceCompiler) return;
            if (Boolean.TRUE.equals(SurfaceCompiler.IN_CONCORDE.get())) return;
            long t0 = System.nanoTime();
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.getProtoMeta(chunk);
            boolean sleeping = ConcordeConfig.geoSleepEnabled && meta != null
                    && meta.state == GeoSleepEngine.STATE_SLEEPING;
            int crustY = sleeping ? meta.crustBottomY : chunk.getMinBuildHeight();

            SurfaceRules.RuleSource sliced = SurfaceCompiler.sliceForChunk(
                    ruleSource, chunk, biomes, sleeping, crustY, chunk.getMinBuildHeight());
            if (sliced == ruleSource) return;

            SurfaceCompiler.IN_CONCORDE.set(Boolean.TRUE);
            try {
                buildSurface(randomState, biomeManager, biomes, useLegacyRandom, ctx, chunk, noiseChunk, sliced);
            } finally {
                SurfaceCompiler.IN_CONCORDE.set(Boolean.FALSE);
            }
            ConcordeTelemetry.surfaceChunksSliced.increment();
            ConcordeTelemetry.surfaceNanos.add(System.nanoTime() - t0);
            ci.cancel();
        }
    }

    @Mixin(PlacedFeature.class)
    public static class PlacedFeatureMixin {
        @Shadow @Final private Holder<ConfiguredFeature<?, ?>> feature;
        @Shadow @Final private List<PlacementModifier> placement;

        @Inject(method = "placeWithContext", at = @At("HEAD"), cancellable = true)
        private void concorde$zeroStreamPlace(PlacementContext context, RandomSource random, BlockPos pos,
                                              CallbackInfoReturnable<Boolean> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.placementStreams) return;
            cir.setReturnValue(PlacementStreams.placeZeroStream(feature, placement, context, random, pos));
        }
    }

    @Mixin(OreFeature.class)
    public static class OreFeatureMixin {
        @Inject(method = "doPlace", at = @At("HEAD"), cancellable = true)
        private void concorde$fastOre(WorldGenLevel level, RandomSource random, OreConfiguration config,
                                      double minX, double maxX, double minZ, double maxZ,
                                      double minY, double maxY, int x, int y, int z,
                                      int width, int height, CallbackInfoReturnable<Boolean> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastOre) return;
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
            if (!ConcordeConfig.enabled || !ConcordeConfig.diskColumns) return;
            cir.setReturnValue(FeatureShield.placeDiskFast(context));
        }
    }

    @Mixin(StructureTemplatePool.class)
    public static class TemplatePoolMixin {
        @Shadow @Final private List<Pair<StructurePoolElement, Integer>> rawTemplates;
        @Unique private volatile FeatureShield.PoolCdf concorde$cdf;

        @Inject(method = "getRandomTemplate", at = @At("HEAD"), cancellable = true)
        private void concorde$cdfPick(RandomSource random, CallbackInfoReturnable<StructurePoolElement> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.templatePoolCdf || FoliosChunkConcorde1.HAS_SLO) return;
            FeatureShield.PoolCdf cdf = concorde$cdf;
            if (cdf == null) {
                if (rawTemplates == null || rawTemplates.isEmpty()) return;
                cdf = new FeatureShield.PoolCdf(rawTemplates);
                if (cdf.totalWeight <= 0) return;
                concorde$cdf = cdf;
            }
            StructurePoolElement pick = cdf.pick(random);
            if (pick != null) cir.setReturnValue(pick);
        }
    }

    @Mixin(StructureTemplate.class)
    public static class StructureTemplateMixin {
        @Inject(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$getJigsaw(BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                                        CallbackInfoReturnable<ObjectArrayList<StructureTemplate.StructureBlockInfo>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastJigsaw) return;
            if (Boolean.TRUE.equals(FeatureShield.IN_FAST_JIGSAW.get())) return;
            ObjectArrayList<StructureTemplate.StructureBlockInfo> hit =
                    FeatureShield.getCachedJigsaw((StructureTemplate) (Object) this, offset, settings, block, absolute);
            if (hit != null) cir.setReturnValue(hit);
        }

        @Inject(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
                at = @At("RETURN"))
        private void concorde$putJigsaw(BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                                        CallbackInfoReturnable<ObjectArrayList<StructureTemplate.StructureBlockInfo>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastJigsaw || block != Blocks.JIGSAW) return;
            FeatureShield.storeCachedJigsaw((StructureTemplate) (Object) this, settings, offset, absolute, cir.getReturnValue());
        }
    }

    @Mixin(RegionFileVersion.class)
    public static class RegionVersionMixin {
        @Inject(method = "wrap(Ljava/io/OutputStream;)Ljava/io/OutputStream;", at = @At("HEAD"), cancellable = true)
        private void concorde$pooledDeflate(OutputStream out, CallbackInfoReturnable<OutputStream> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.pooledDeflate) return;
            if ((Object) this == RegionFileVersion.VERSION_DEFLATE) {
                cir.setReturnValue(SlipstreamIO.wrapFastDeflate(out));
            }
        }
    }

    @Mixin(RegionFileStorage.class)
    public static class RegionStorageMixin {
        @Shadow @Final private Path folder;

        @Inject(method = "write", at = @At("HEAD"), cancellable = true)
        private void concorde$skipEmptyPoiEntities(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
            if (SlipstreamIO.shouldSkipEmptyStorageWrite(folder, pos, tag)) {
                ci.cancel();
            }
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
}
