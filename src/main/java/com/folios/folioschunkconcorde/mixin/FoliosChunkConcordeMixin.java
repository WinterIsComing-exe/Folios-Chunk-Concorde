package com.folios.folioschunkconcorde.mixin;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SurfaceCompiler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoWakeScheduler;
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
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.DensityFunction;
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

import java.io.IOException;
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
    public abstract static class NoiseChunkMixin {
        @Shadow @Final private int cellCountY;
        @Shadow private boolean fillingCell;
        @Shadow abstract NoiseChunk forIndex(int arrayIndex);

        @Unique private int[] concorde$prelimCache;
        @Unique private int concorde$baseX;
        @Unique private int concorde$baseZ;

        @Inject(method = "fillAllDirectly", at = @At("HEAD"), cancellable = true)
        private void concorde$bandFillAllDirectly(double[] values, DensityFunction function, CallbackInfo ci) {
            int[] band = NoiseBandEngine.TL_ACTIVE_BAND.get();
            if (band == null || !this.fillingCell || values.length != this.cellCountY + 1) return;
            int lo = Math.max(0, band[0]);
            int hi = Math.min(values.length - 1, band[1]);
            for (int i = lo; i <= hi; i++) {
                values[i] = function.compute(this.forIndex(i));
            }
            ci.cancel();
        }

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

    @Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$Cache2D")
    public static class NoiseCache2DMixin {
        @Shadow @Final private DensityFunction function;
        @Unique private static final long EMPTY_KEY = ChunkPos.asLong(Integer.MAX_VALUE, Integer.MAX_VALUE);
        @Unique private long[] concorde$keys;
        @Unique private double[] concorde$vals;

        @Inject(method = "compute", at = @At("HEAD"), cancellable = true)
        private void concorde$ringCache2D(DensityFunction.FunctionContext ctx, CallbackInfoReturnable<Double> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.cache2dRing) return;
            int bx = ctx.blockX();
            int bz = ctx.blockZ();
            long key = ChunkPos.asLong(bx, bz);
            long[] keys = concorde$keys;
            if (keys == null) {
                keys = new long[64];
                Arrays.fill(keys, EMPTY_KEY);
                concorde$keys = keys;
                concorde$vals = new double[64];
            }
            int slot = ((bx * 0x9E3779B9) ^ (bz * 0x85EBCA6B)) & 63;
            if (keys[slot] == key) {
                ConcordeTelemetry.cache2dHits.increment();
                cir.setReturnValue(concorde$vals[slot]);
                return;
            }
            double val = this.function.compute(ctx);
            keys[slot] = key;
            concorde$vals[slot] = val;
            cir.setReturnValue(val);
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
            if (!ConcordeConfig.enabled || !ConcordeConfig.biomeCache) return;
            if (blender != null && blender != Blender.empty()) return;
            NoiseBandEngine.fillBiomesFast(chunk, ((ChunkGenerator) (Object) this).getBiomeSource(), random.sampler());
            ci.cancel();
        }

        @Inject(method = "doFill", at = @At("HEAD"), cancellable = true)
        private void concorde$singleNoiseChunkDoFill(Blender blender, StructureManager structureManager,
                                                     RandomState random, ChunkAccess chunk,
                                                     int cellMinY, int cellCountY,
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

            // Strictly ONE NoiseChunk per chunk (no duplicate Aquifer / Beardifier / Interpolators!)
            NoiseChunk nc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
            int[] prelim = NoiseBandEngine.samplePrelimGrid(nc, chunkMinX, chunkMinZ);
            int maxPrelim = Math.max(seaLevel, NoiseBandEngine.maxOf(prelim));

            boolean sleeping = false;
            int crustBottomY = worldMinY;
            if (ConcordeConfig.geoSleepEnabled && defaultBlock.is(Blocks.STONE) && chunk.getHeight() > 128) {
                int candY = GeoSleepEngine.computeCrustBottomY(chunk, NoiseBandEngine.minOf(prelim), seaLevel, defaultBlock);
                if (candY != Integer.MIN_VALUE) {
                    if (GeoSleepEngine.hasDeepStructure(chunk, structureManager, candY)) {
                        GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_EAGER, candY);
                        ConcordeTelemetry.geoEagerStructures.increment();
                    } else if (ConcordeConfig.smartApertures && GeoSleepEngine.hasApertureAtCrust(
                            random.router().finalDensity(), chunkMinX, chunkMinZ, candY)) {
                        int deeper = candY - 16;
                        if (deeper > worldMinY + 16
                                && !GeoSleepEngine.hasApertureAtCrust(random.router().finalDensity(), chunkMinX, chunkMinZ, deeper)) {
                            crustBottomY = deeper;
                            sleeping = true;
                            GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                            ConcordeTelemetry.geoSleepChunks.increment();
                        } else {
                            GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_EAGER, candY);
                            ConcordeTelemetry.geoEagerApertures.increment();
                        }
                    } else {
                        crustBottomY = candY;
                        sleeping = true;
                        GeoSleepEngine.setProtoMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                        ConcordeTelemetry.geoSleepChunks.increment();
                    }
                }
            }

            // +-1 full cell pad around [crustBottomY, maxPrelim + 16] guarantees exact seam interpolation
            int reqMinY = sleeping ? Math.max(worldMinY, crustBottomY - cellH) : worldMinY;
            int reqMaxY = Math.min(worldMaxY, maxPrelim + 16 + cellH);
            int loIdx = Math.max(0, Mth.floorDiv(reqMinY, cellH) - cellMinY);
            int hiIdx = Math.min(cellCountY, (int) Math.ceil((double) reqMaxY / cellH) - cellMinY);
            int loopMinCy = Math.max(0, loIdx);
            int loopMaxCy = Math.min(cellCountY - 1, hiIdx - 1);
            int cellCountXZ = 16 / cellW;

            int activeCells = Math.max(0, loopMaxCy - loopMinCy + 1);
            ConcordeTelemetry.noiseBandCellsSkipped.add((long) Math.max(0, cellCountY - activeCells) * cellCountXZ * cellCountXZ);

            if (sleeping) {
                NoiseBandEngine.fillSealedStrata(chunk, crustBottomY, defaultBlock);
            }

            short[] topWorld = NoiseBandEngine.TL_TOP_WORLD.get();
            short[] topOcean = NoiseBandEngine.TL_TOP_OCEAN.get();
            short initH = (short) (sleeping ? (crustBottomY - 1) : (worldMinY - 1));
            Arrays.fill(topWorld, initH);
            Arrays.fill(topOcean, initH);

            int numSecs = chunk.getSections().length;
            boolean useDirect = !FoliosChunkConcorde1.HAS_LITHIUM;
            boolean[] dirty = new boolean[numSecs];

            NoiseBandEngine.TL_ACTIVE_BAND.set(new int[]{loIdx, hiIdx});
            try {
                nc.initializeForFirstCellX();
                NoiseChunkAccess acc = (NoiseChunkAccess) (Object) nc;
                for (int cx = 0; cx < cellCountXZ; cx++) {
                    nc.advanceCellX(cx);
                    for (int cz = 0; cz < cellCountXZ; cz++) {
                        int lastSy = -1;
                        LevelChunkSection curSec = null;
                        PalettedContainer<BlockState> curPc = null;
                        for (int cy = loopMaxCy; cy >= loopMinCy; cy--) {
                            nc.selectCellYZ(cy, cz);
                            int cellBaseY = (cellMinY + cy) * cellH;
                            for (int dy = cellH - 1; dy >= 0; dy--) {
                                int wy = cellBaseY + dy;
                                if (sleeping && wy < crustBottomY) continue;
                                if (wy < worldMinY || wy >= worldMaxY) continue;
                                int sy = chunk.getSectionIndex(wy);
                                if (sy != lastSy) {
                                    lastSy = sy;
                                    curSec = chunk.getSection(sy);
                                    if (useDirect) curPc = curSec.getStates();
                                }
                                int ly = wy & 15;
                                nc.updateForY(wy, (double) dy / (double) cellH);
                                for (int dx = 0; dx < cellW; dx++) {
                                    int lx = cx * cellW + dx;
                                    nc.updateForX(chunkMinX + lx, (double) dx / (double) cellW);
                                    for (int dz = 0; dz < cellW; dz++) {
                                        int lz = cz * cellW + dz;
                                        nc.updateForZ(chunkMinZ + lz, (double) dz / (double) cellW);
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
                    nc.swapSlices();
                }
            } finally {
                NoiseBandEngine.TL_ACTIVE_BAND.remove();
                nc.stopInterpolation();
                if (useDirect) {
                    for (int sy = 0; sy < numSecs; sy++) {
                        if (dirty[sy]) chunk.getSection(sy).recalcBlockCounts();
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

        @Inject(method = "spawnOriginalMobs", at = @At("HEAD"), cancellable = true)
        private void concorde$skipPregenMobSpawns(WorldGenRegion level, CallbackInfo ci) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.skipPreGenMobSpawns) return;
            if (SlipstreamIO.isCruiseActive(level.getLevel())) {
                ConcordeTelemetry.spawnMobsSkipped.increment();
                ci.cancel();
            }
        }
    }

    @Mixin(BiomeManager.class)
    public static class BiomeManagerMixin {
        @Shadow @Final private BiomeManager.NoiseBiomeSource noiseBiomeSource;

        @Inject(method = "getBiome", at = @At("HEAD"), cancellable = true)
        private void concorde$skipUniformVoronoi(BlockPos pos, CallbackInfoReturnable<Holder<Biome>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.biomeFastRead) return;
            int qx = (pos.getX() - 2) >> 2;
            int qy = (pos.getY() - 2) >> 2;
            int qz = (pos.getZ() - 2) >> 2;
            Holder<Biome> b0 = noiseBiomeSource.getNoiseBiome(qx, qy, qz);
            if (noiseBiomeSource.getNoiseBiome(qx, qy, qz + 1) != b0) return;
            if (noiseBiomeSource.getNoiseBiome(qx, qy + 1, qz) != b0) return;
            if (noiseBiomeSource.getNoiseBiome(qx, qy + 1, qz + 1) != b0) return;
            if (noiseBiomeSource.getNoiseBiome(qx + 1, qy, qz) != b0) return;
            if (noiseBiomeSource.getNoiseBiome(qx + 1, qy, qz + 1) != b0) return;
            if (noiseBiomeSource.getNoiseBiome(qx + 1, qy + 1, qz) != b0) return;
            if (noiseBiomeSource.getNoiseBiome(qx + 1, qy + 1, qz + 1) != b0) return;
            ConcordeTelemetry.biomeVoronoiSkipped.increment();
            cir.setReturnValue(b0);
        }
    }

    @Mixin(WorldGenRegion.class)
    public static class WorldGenRegionMixin {
        @Unique private int concorde$lastCx = Integer.MIN_VALUE;
        @Unique private int concorde$lastCz = Integer.MIN_VALUE;
        @Unique private ChunkAccess concorde$lastChunk;
        @Unique private final Thread concorde$owner = Thread.currentThread();

        @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$getCachedChunk(int cx, int cz, ChunkStatus status, boolean load,
                                             CallbackInfoReturnable<ChunkAccess> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.regionCursor) return;
            if (status == ChunkStatus.EMPTY && load && Thread.currentThread() == concorde$owner
                    && cx == concorde$lastCx && cz == concorde$lastCz && concorde$lastChunk != null) {
                ConcordeTelemetry.regionCursorHits.increment();
                cir.setReturnValue(concorde$lastChunk);
            }
        }

        @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
                at = @At("RETURN"))
        private void concorde$putCachedChunk(int cx, int cz, ChunkStatus status, boolean load,
                                             CallbackInfoReturnable<ChunkAccess> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.regionCursor) return;
            if (status == ChunkStatus.EMPTY && load && Thread.currentThread() == concorde$owner) {
                ChunkAccess c = cir.getReturnValue();
                if (c != null) {
                    concorde$lastCx = cx;
                    concorde$lastCz = cz;
                    concorde$lastChunk = c;
                }
            }
        }
    }

    @Mixin(ChunkGenerator.class)
    public static class ChunkGenDecorMixin {
        @Inject(method = "applyBiomeDecoration", at = @At("HEAD"))
        private void concorde$enterDecor(WorldGenLevel level, ChunkAccess chunk, StructureManager sm, CallbackInfo ci) {
            if (ConcordeConfig.enabled) SlipstreamIO.notePregenActivity();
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
    public abstract static class RegionStorageMixin {
        @Shadow @Final private Path folder;
        @Shadow protected abstract RegionFile getRegionFile(ChunkPos pos, boolean create) throws IOException;

        @Inject(method = "write", at = @At("HEAD"), cancellable = true)
        private void concorde$skipEmptyPoiEntities(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
            if (SlipstreamIO.shouldSkipEmptyStorageWrite(folder, pos, tag, p -> getRegionFile(p, false))) {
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

    @Mixin(Level.class)
    public static class LevelBreachMixin {
        @Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
                at = @At("HEAD"))
        private void concorde$crustBreachGuard(BlockPos pos, BlockState newState, int flags, int recursionLeft,
                                               CallbackInfoReturnable<Boolean> cir) {
            if (pos.getY() <= 48 && ((Object) this) instanceof ServerLevel sl
                    && GeoSleepEngine.hasSleepingChunkFast(sl.dimension(), pos.getX() >> 4, pos.getZ() >> 4)) {
                boolean record = newState.isAir() || !GeoSleepEngine.isUntouchedStratum(newState);
                GeoWakeScheduler.maybeTriggerNear(sl, pos.getX(), pos.getY(), pos.getZ(), record);
            }
        }
    }
}
