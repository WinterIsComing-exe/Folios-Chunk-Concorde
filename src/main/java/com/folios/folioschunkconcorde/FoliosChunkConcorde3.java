package com.folios.folioschunkconcorde.mixin;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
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
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.BaseHeightCache;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.RouterProfile;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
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
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Aquifer;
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
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.DiskFeature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;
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
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

public final class FoliosChunkConcordeMixin {
    private FoliosChunkConcordeMixin() { }

    /* =========================================================================
     * 1. LOCK-FREE GEO-META DUCK + PROTOCHUNK -> LEVELCHUNK PROMOTION
     * ========================================================================= */
    @Mixin(ChunkAccess.class)
    public abstract static class ChunkAccessGeoDuck implements GeoSleepEngine.GeoMetaHolder {
        @Unique private volatile GeoSleepEngine.GeoMeta concorde$geoMeta;

        @Override
        public GeoSleepEngine.GeoMeta concorde$getGeoMeta() {
            return concorde$geoMeta;
        }

        @Override
        public void concorde$setGeoMeta(GeoSleepEngine.GeoMeta meta) {
            this.concorde$geoMeta = meta;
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
     * 2. NOISE CHUNK & RANDOM STATE (CSE + Exact prelimCache + Banding)
     * ========================================================================= */
    @Mixin(NoiseChunk.class)
    public interface NoiseChunkAccess {
        @Invoker("getInterpolatedState")
        BlockState concorde$getInterpolatedState();

        @Accessor("cellWidth")
        int concorde$getCellWidth();

        @Accessor("cellHeight")
        int concorde$getCellHeight();

        @Accessor("firstCellX")
        int concorde$getFirstCellX();

        @Accessor("firstCellZ")
        int concorde$getFirstCellZ();
    }

    @Mixin(NoiseChunk.class)
    public abstract static class NoiseChunkMixin {
        @Shadow @Final private int cellCountY;
        @Shadow @Final private int cellWidth;
        @Shadow @Final private int firstCellX;
        @Shadow @Final private int firstCellZ;
        @Shadow private boolean fillingCell;
        @Shadow abstract NoiseChunk forIndex(int arrayIndex);

        @Unique private int[] concorde$prelimCache;

        @Inject(method = "fillAllDirectly", at = @At("HEAD"), cancellable = true)
        private void concorde$bandFillAllDirectly(double[] values, DensityFunction function, CallbackInfo ci) {
            if (!NoiseBandEngine.hasActiveBand() || !this.fillingCell || values.length != this.cellCountY + 1) return;
            int lo = Math.max(0, NoiseBandEngine.bandLo());
            int hi = Math.min(values.length - 1, NoiseBandEngine.bandHi());
            for (int i = lo; i <= hi; i++) {
                values[i] = function.compute(this.forIndex(i));
            }
            ci.cancel();
        }

        @Inject(method = "preliminarySurfaceLevel", at = @At("HEAD"), cancellable = true)
        private void concorde$getPrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled || concorde$prelimCache == null) return;
            int baseX = this.firstCellX * this.cellWidth;
            int baseZ = this.firstCellZ * this.cellWidth;
            int dx = x - baseX;
            int dz = z - baseZ;
            if (((dx | dz) & 3) != 0) return;
            int lx = dx >> 2;
            int lz = dz >> 2;
            if (lx >= 0 && lx <= 4 && lz >= 0 && lz <= 4) {
                int v = concorde$prelimCache[lz * 5 + lx];
                if (v != Integer.MIN_VALUE) cir.setReturnValue(v);
            }
        }

        @Inject(method = "preliminarySurfaceLevel", at = @At("RETURN"))
        private void concorde$setPrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled) return;
            int baseX = this.firstCellX * this.cellWidth;
            int baseZ = this.firstCellZ * this.cellWidth;
            int dx = x - baseX;
            int dz = z - baseZ;
            if (((dx | dz) & 3) != 0) return;
            int lx = dx >> 2;
            int lz = dz >> 2;
            if (lx < 0 || lx > 4 || lz < 0 || lz > 4) return;
            int[] cache = concorde$prelimCache;
            if (cache == null) {
                cache = new int[25];
                Arrays.fill(cache, Integer.MIN_VALUE);
                concorde$prelimCache = cache;
            }
            cache[lz * 5 + lx] = cir.getReturnValue();
        }
    }

    @Mixin(RandomState.class)
    public abstract static class RandomStateMixin {
        @Unique private static final ThreadLocal<Boolean> CONCORDE$COMPILING =
                ThreadLocal.withInitial(() -> Boolean.FALSE);
        @Unique private volatile RouterProfile concorde$profile;

        @Inject(method = "router", at = @At("RETURN"), cancellable = true)
        private void concorde$optimizedRouter(CallbackInfoReturnable<NoiseRouter> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.dfCse) return;
            if (Boolean.TRUE.equals(CONCORDE$COMPILING.get())) return;
            RouterProfile prof = concorde$profile;
            if (prof == null || prof.configVersion != ConcordeConfig.configVersion) {
                CONCORDE$COMPILING.set(Boolean.TRUE);
                try {
                    prof = FoliosChunkConcorde4.getOrCompile((RandomState) (Object) this);
                    concorde$profile = prof;
                } finally {
                    CONCORDE$COMPILING.set(Boolean.FALSE);
                }
            }
            if (prof != null && prof.optimizedRouter != null) {
                cir.setReturnValue(prof.optimizedRouter);
            }
        }
    }

    /* =========================================================================
     * 3. GRANULAR NOISE-GEN MIXINS (BaseHeight & Mobs survive C2ME/Noisium!)
     * ========================================================================= */
    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenBaseHeightMixin {
        @Inject(method = "getBaseHeight", at = @At("HEAD"), cancellable = true)
        private void concorde$getBaseHeightCache(int x, int z, Heightmap.Types type,
                                                 LevelHeightAccessor level, RandomState random,
                                                 CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.baseHeightCache) return;
            int hit = BaseHeightCache.getOrNull(this, random, level, x, z, type);
            if (hit != Integer.MIN_VALUE) cir.setReturnValue(hit);
        }

        @Inject(method = "getBaseHeight", at = @At("RETURN"))
        private void concorde$putBaseHeightCache(int x, int z, Heightmap.Types type,
                                                 LevelHeightAccessor level, RandomState random,
                                                 CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.baseHeightCache) return;
            BaseHeightCache.put(this, random, level, x, z, type, cir.getReturnValue());
        }
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenBiomesMixin {
        @Inject(method = "doCreateBiomes", at = @At("HEAD"), cancellable = true)
        private void concorde$fastBiomes(Blender blender, RandomState random, StructureManager structureManager,
                                         ChunkAccess chunk, CallbackInfo ci) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.biomeCache) return;
            if (blender != null && blender != Blender.empty()) return;
            NoiseBandEngine.fillBiomesFast(chunk, ((ChunkGenerator) (Object) this).getBiomeSource(), random.sampler());
            ci.cancel();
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

            // Pre-compute NoiseChunk + prelim + GeoSleep BEFORE mutating chunk (clean fail-open!).
            NoiseChunk nc;
            int[] prelim;
            int minPrelim, maxPrelim;
            int reqMaxY;
            boolean sleeping = false;
            int crustBottomY = worldMinY;
            NoiseBandEngine.ChunkScratchSlab slab = NoiseBandEngine.SLAB.get();
            try {
                nc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
                prelim = NoiseBandEngine.samplePrelimGrid(nc, chunkMinX, chunkMinZ, slab.prelim);
                minPrelim = NoiseBandEngine.minOf(prelim);
                maxPrelim = Math.max(seaLevel, NoiseBandEngine.maxOf(prelim));

                if (ConcordeConfig.geoSleepEnabled && defaultBlock.is(Blocks.STONE) && chunk.getHeight() > 128) {
                    int candY = GeoSleepEngine.computeCrustBottomY(chunk, minPrelim, seaLevel, defaultBlock);
                    if (candY != Integer.MIN_VALUE) {
                        if (GeoSleepEngine.hasDeepStructure(chunk, structureManager, candY)) {
                            GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_EAGER, candY);
                            ConcordeTelemetry.geoEagerStructures.increment();
                        } else if (ConcordeConfig.smartApertures && GeoSleepEngine.hasApertureAtCrust(
                                random.router().finalDensity(), chunkMinX, chunkMinZ, candY)) {
                            int deeper = candY - 16;
                            if (deeper > worldMinY + 16
                                    && !GeoSleepEngine.hasApertureAtCrust(random.router().finalDensity(), chunkMinX, chunkMinZ, deeper)) {
                                crustBottomY = deeper;
                                sleeping = true;
                                GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                                ConcordeTelemetry.geoSleepChunks.increment();
                            } else {
                                GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_EAGER, candY);
                                ConcordeTelemetry.geoEagerApertures.increment();
                            }
                        } else {
                            crustBottomY = candY;
                            sleeping = true;
                            GeoSleepEngine.setChunkMeta(chunk, GeoSleepEngine.STATE_SLEEPING, crustBottomY);
                            ConcordeTelemetry.geoSleepChunks.increment();
                        }
                    }
                }
                reqMaxY = FoliosChunkConcorde4.initialUpperY(random, maxPrelim, cellH, worldMaxY);
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
                return;
            }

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
            boolean[] dirty = slab.ensureDirty(numSecs);
            Arrays.fill(dirty, 0, numSecs, false);
            BlockState air = Blocks.AIR.defaultBlockState();

            NoiseBandEngine.setActiveBand(loIdx, hiIdx);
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
                                        if (st == air || st.isAir()) continue;
                                        if (useDirect) {
                                            curPc.getAndSetUnchecked(lx, ly, lz, st);
                                        } else {
                                            curSec.setBlockState(lx, ly, lz, st, false);
                                        }
                                        dirty[sy] = true;
                                        int col = (lz << 4) | lx;
                                        if (wy > topWorld[col]) topWorld[col] = (short) wy;
                                        if ((st == defaultBlock || st.blocksMotion()) && wy > topOcean[col]) {
                                            topOcean[col] = (short) wy;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    nc.swapSlices();
                }
            } finally {
                NoiseBandEngine.clearActiveBand();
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
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenMobsMixin {
        @Inject(method = "applyCarvers", at = @At("HEAD"), cancellable = true)
        private void concorde$skipCarvers(WorldGenRegion level, long seed, RandomState random,
                                          BiomeManager biomeManager, StructureManager structureManager,
                                          ChunkAccess chunk, GenerationStep.Carving step, CallbackInfo ci) {
            // Only skip carvers when explicitly requested in turbo mode (geosleep preserves caves!).
            if (ConcordeConfig.enabled && ConcordeConfig.turboZeroCarvers) {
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

    /* =========================================================================
     * 4. AQUIFER BOUNDS GUARD (Exact 1.21.1 long packedPos)
     * ========================================================================= */
    @Mixin(Aquifer.NoiseBasedAquifer.class)
    public abstract static class AquiferMixin {
        @Shadow @Final private Aquifer.FluidStatus[] aquiferCache;
        @Shadow @Final private Aquifer.FluidPicker globalFluidPicker;
        @Shadow abstract int getIndex(int x, int y, int z);

        @Inject(method = "getAquiferStatus", at = @At("HEAD"), cancellable = true)
        private void concorde$boundsGuardAquifer(long packedPos,
                                                 CallbackInfoReturnable<Aquifer.FluidStatus> cir) {
            if (!ConcordeConfig.enabled) return;
            int gx = BlockPos.getX(packedPos);
            int gy = BlockPos.getY(packedPos);
            int gz = BlockPos.getZ(packedPos);
            int idx = this.getIndex(gx, gy, gz);
            if (idx < 0 || idx >= this.aquiferCache.length) {
                cir.setReturnValue(this.globalFluidPicker.computeFluid(gx << 4, gy * 12, gz << 4));
            }
        }
    }

    /* =========================================================================
     * 5. SURFACE & FEATURES
     * ========================================================================= */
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
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.getChunkMeta(chunk);
            boolean sleeping = ConcordeConfig.geoSleepEnabled && meta != null
                    && meta.state == GeoSleepEngine.STATE_SLEEPING;
            int crustY = sleeping ? meta.crustBottomY : chunk.getMinBuildHeight();

            SurfaceRules.RuleSource sliced = SurfaceCompiler.sliceForChunk(
                    ruleSource, chunk, biomeManager, biomes, sleeping, crustY, chunk.getMinBuildHeight());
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

    /* =========================================================================
     * 6. STRUCTURES (FastJigsaw, Atomic StructureStart, @WrapMethod Locks)
     * ========================================================================= */
    @Mixin(StructureTemplate.class)
    public static class StructureTemplateMixin {
        @Inject(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$getJigsaw(BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                                        CallbackInfoReturnable<ObjectArrayList<StructureTemplate.StructureBlockInfo>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastJigsaw) return;
            ObjectArrayList<StructureTemplate.StructureBlockInfo> hit =
                    FeatureShield.getCachedJigsaw((StructureTemplate) (Object) this, offset, settings, block, absolute);
            if (hit != null) {
                FeatureShield.JIGSAW_HIT_THIS_CALL.set(Boolean.TRUE);
                cir.setReturnValue(hit);
            } else {
                FeatureShield.JIGSAW_HIT_THIS_CALL.set(Boolean.FALSE);
            }
        }

        @Inject(method = "filterBlocks(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;Lnet/minecraft/world/level/block/Block;Z)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;",
                at = @At("RETURN"))
        private void concorde$putJigsaw(BlockPos offset, StructurePlaceSettings settings, Block block, boolean absolute,
                                        CallbackInfoReturnable<ObjectArrayList<StructureTemplate.StructureBlockInfo>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fastJigsaw || block != Blocks.JIGSAW) return;
            if (Boolean.TRUE.equals(FeatureShield.JIGSAW_HIT_THIS_CALL.get())) {
                FeatureShield.JIGSAW_HIT_THIS_CALL.set(Boolean.FALSE);
                return;
            }
            FeatureShield.storeCachedJigsaw((StructureTemplate) (Object) this, settings, offset, absolute, cir.getReturnValue());
        }
    }

    @Mixin(StructureStart.class)
    public abstract static class StructureStartRefMixin {
        @Shadow private int references;
        @Shadow protected abstract int getMaxReferences();

        @Unique private final AtomicInteger concorde$refs = new AtomicInteger(0);
        @Unique private volatile boolean concorde$refsSynced;

        @Unique
        private AtomicInteger concorde$syncRef() {
            if (!concorde$refsSynced) {
                concorde$refs.compareAndSet(0, this.references);
                concorde$refsSynced = true;
            }
            return concorde$refs;
        }

        @Inject(method = "addReference", at = @At("HEAD"), cancellable = true)
        private void concorde$atomicAddRef(CallbackInfo ci) {
            this.references = concorde$syncRef().incrementAndGet();
            ci.cancel();
        }

        @Inject(method = "getReferences", at = @At("HEAD"), cancellable = true)
        private void concorde$atomicGetRef(CallbackInfoReturnable<Integer> cir) {
            cir.setReturnValue(concorde$syncRef().get());
        }

        @Inject(method = "canBeReferenced", at = @At("HEAD"), cancellable = true)
        private void concorde$atomicCanRef(CallbackInfoReturnable<Boolean> cir) {
            cir.setReturnValue(concorde$syncRef().get() < this.getMaxReferences());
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
     * 7. DIRECT NBT + POOLED DEFLATE + REGION IO + CRUISE + BREACH
     * ========================================================================= */
    @Mixin(ChunkSerializer.class)
    public static class ChunkSerializerMixin {
        @Redirect(method = "write",
                at = @At(value = "INVOKE",
                        target = "Lcom/mojang/serialization/Codec;encodeStart(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"),
                require = 0)
        private static <A> DataResult<Tag> concorde$directEncodeContainer(Codec<A> codec,
                                                                          DynamicOps<Tag> ops,
                                                                          A value) {
            if (ConcordeConfig.enabled && ConcordeConfig.directNbtSerialize
                    && ops == NbtOps.INSTANCE && value != null) {
                DataResult<Tag> fast = FastChunkNbt.tryEncodePalettedContainer(codec, value);
                if (fast != null) return fast;
            }
            return codec.encodeStart(ops, value);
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
        @Shadow protected abstract RegionFile getRegionFile(ChunkPos pos) throws IOException;

        @Inject(method = "write", at = @At("HEAD"), cancellable = true)
        private void concorde$skipEmptyPoiEntities(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
            if (SlipstreamIO.shouldSkipEmptyStorageWrite(folder, pos, tag,
                    p -> Files.exists(folder.resolve("r." + p.getRegionX() + "." + p.getRegionZ() + ".mca"))
                            ? getRegionFile(p) : null)) {
                ci.cancel();
            } else {
                SlipstreamIO.invalidateNegativeRead(folder, pos);
            }
        }

        @Inject(method = "read", at = @At("HEAD"), cancellable = true)
        private void concorde$negativeReadHit(ChunkPos pos, CallbackInfoReturnable<CompoundTag> cir) {
            if (SlipstreamIO.isKnownMissing(folder, pos)) {
                cir.setReturnValue(null);
            }
        }

        @Inject(method = "read", at = @At("RETURN"))
        private void concorde$negativeReadPut(ChunkPos pos, CallbackInfoReturnable<CompoundTag> cir) {
            if (cir.getReturnValue() == null) {
                SlipstreamIO.markMissing(folder, pos);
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
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return;
            if (GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get() != null) return;
            if (!GeoSleepEngine.anySleepingFast()) return;
            int y = pos.getY();
            if (y > GeoSleepEngine.maxTriggerY()) return;
            if (((Object) this) instanceof ServerLevel sl) {
                // Suppress non-player setBlock wakes (fluid/falling/tick settling) during 0-player CRUISE pregen.
                if (SlipstreamIO.isCruiseActive(sl)) return;
                if (GeoSleepEngine.hasSleepingChunkFast(sl.dimension(), pos.getX() >> 4, pos.getZ() >> 4)) {
                    boolean record = newState.isAir() || !GeoSleepEngine.isUntouchedStratum(newState);
                    GeoWakeScheduler.maybeTriggerNear(sl, pos.getX(), y, pos.getZ(), record);
                }
            }
        }
    }

    /* =========================================================================
     * 8. CHUNK MAP: STAGE MICRO-PROFILER + OPTIONAL PARALLEL MAILBOX + CPS METER
     * ========================================================================= */
    @Mixin(ChunkMap.class)
    public abstract static class ChunkMapStageMixin {
        @Shadow @Final ServerLevel level;

        @Inject(method = "applyStep", at = @At("HEAD"), cancellable = true)
        private void concorde$profileAndParallelStep(GenerationChunkHolder holder, ChunkStep step,
                                                     StaticCache2D<GenerationChunkHolder> cache,
                                                     CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
            if (!ConcordeConfig.enabled) return;
            if (ParallelMailbox.shouldDispatch(step)) {
                CompletableFuture<ChunkAccess> f =
                        ParallelMailbox.tryDispatch((ChunkMap) (Object) this, this.level, holder, step, cache);
                if (f != null) {
                    cir.setReturnValue(f);
                    return;
                }
            }
            if (StageProfiler.enabled()) {
                StageProfiler.enterStep(step.targetStatus());
            }
        }

        @Inject(method = "applyStep", at = @At("RETURN"))
        private void concorde$recordStageTiming(GenerationChunkHolder holder, ChunkStep step,
                                                StaticCache2D<GenerationChunkHolder> cache,
                                                CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
            if (!ConcordeConfig.enabled) return;
            ChunkStatus status = step.targetStatus();
            boolean profile = StageProfiler.enabled();
            long t0 = profile ? StageProfiler.popEnterNanos() : 0L;
            boolean isFull = (status == ChunkStatus.FULL);
            if (!profile && !isFull) return;

            CompletableFuture<ChunkAccess> fut = cir.getReturnValue();
            if (fut == null) return;
            if (fut.isDone()) {
                if (profile && t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                if (isFull) ConcordeTelemetry.recordFullChunk();
            } else {
                fut.whenComplete((c, err) -> {
                    if (profile && t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                    if (isFull && err == null) ConcordeTelemetry.recordFullChunk();
                });
            }
        }
    }
}
