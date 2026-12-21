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
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.BoxOctree;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.FeatureShield;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.BaseHeightCache;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.RouterProfile;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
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
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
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
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.apache.commons.lang3.mutable.MutableObject;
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
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

public final class FoliosChunkConcordeMixin {
    private FoliosChunkConcordeMixin() { }

    /* =========================================================================
     * 1. LOCK-FREE GEO-META DUCK + PROTOCHUNK -> LEVELCHUNK PROMOTION FIX (S1)
     * ========================================================================= */
    @Mixin(ChunkAccess.class)
    public abstract static class ChunkAccessGeoDuck implements GeoSleepEngine.GeoMetaHolder {
        @Unique private volatile GeoSleepEngine.GeoMeta concorde$geoMeta;
        @Unique private volatile long[] concorde$biomeBits;
        @Unique private volatile int concorde$biomeCount = -1;

        @Override
        public GeoSleepEngine.GeoMeta concorde$getGeoMeta() {
            return concorde$geoMeta;
        }

        @Override
        public void concorde$setGeoMeta(GeoSleepEngine.GeoMeta meta) {
            this.concorde$geoMeta = meta;
        }

        @Override
        public long[] concorde$getBiomeBits() {
            return concorde$biomeBits;
        }

        @Override
        public void concorde$setBiomeBits(long[] bits, int count) {
            this.concorde$biomeBits = bits;
            this.concorde$biomeCount = count;
        }

        @Override
        public int concorde$getBiomeCount() {
            return concorde$biomeCount;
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
     * 2. NOISE CHUNK & RANDOM STATE (CSE / Y-hoist / Exact prelimCache / Banding)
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
            // Exact quart alignment guard fixes v3.0 key collision (H1).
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
            if (!ConcordeConfig.enabled || (!ConcordeConfig.dfCse && !ConcordeConfig.dfYHoist)) return;
            if (Boolean.TRUE.equals(CONCORDE$COMPILING.get())) return;
            RouterProfile prof = concorde$profile;
            if (prof == null) {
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
     * 3. NOISE BASED CHUNK GENERATOR (doFill, getBaseHeight, biomes, carvers, mobs)
     * ========================================================================= */
    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenMixin {
        @Shadow @Final protected Holder<NoiseGeneratorSettings> settings;
        @Shadow protected abstract NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager sm,
                                                               Blender blender, RandomState random);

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

            // Strictly ONE NoiseChunk per chunk.
            NoiseChunk nc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));
            NoiseBandEngine.ChunkScratchSlab slab = NoiseBandEngine.SLAB.get();
            int[] prelim = NoiseBandEngine.samplePrelimGrid(nc, chunkMinX, chunkMinZ, slab.prelim);
            int minPrelim = NoiseBandEngine.minOf(prelim);
            int maxPrelim = Math.max(seaLevel, NoiseBandEngine.maxOf(prelim));

            boolean sleeping = false;
            int crustBottomY = worldMinY;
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

            // Dynamic jaggedness-aware sky ceiling prevents sliced Terralith/Tectonic spires (H2).
            int reqMinY = sleeping ? Math.max(worldMinY, crustBottomY - cellH) : worldMinY;
            int reqMaxY = ConcordeConfig.jaggedGuard
                    ? FoliosChunkConcorde4.resolveSafeUpperY(random.router().finalDensity(), random,
                            chunkMinX, chunkMinZ, maxPrelim, cellH, worldMaxY)
                    : Math.min(worldMaxY, maxPrelim + 32 + cellH);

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
                                        if (st == Blocks.AIR.defaultBlockState() || st.isAir()) continue;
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
            } catch (Throwable t) {
                // Fail-open to vanilla on unusual custom dimension/block providers.
                ConcordeTelemetry.fallbackErrors.increment();
                FoliosChunkConcorde1.LOG.warn("[Concorde] doFill fail-open for {}: {}", chunk.getPos(), t.toString());
                return;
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

        @Inject(method = "applyCarvers", at = @At("HEAD"), cancellable = true)
        private void concorde$skipCarvers(WorldGenRegion level, long seed, RandomState random,
                                          BiomeManager biomeManager, StructureManager structureManager,
                                          ChunkAccess chunk, GenerationStep.Carving step, CallbackInfo ci) {
            if (!ConcordeConfig.enabled) return;
            // Fixed H6: turboZeroCarvers now actually controls full carver skipping in turbo mode.
            if (ConcordeConfig.turboZeroCarvers) {
                ConcordeTelemetry.carverChunksSkipped.increment();
                ci.cancel();
                return;
            }
            if (!ConcordeConfig.geoSleepEnabled) return;
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.getChunkMeta(chunk);
            if (meta != null && meta.state == GeoSleepEngine.STATE_SLEEPING) {
                // Only skip carvers when sea-level/surface crust lies cleanly inside the band.
                int surf = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, 8, 8);
                if (surf <= meta.crustBottomY + ConcordeConfig.crustDepth + 8) {
                    ConcordeTelemetry.carverChunksSkipped.increment();
                    ci.cancel();
                }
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
     * 4. BIOMES: EXACT-0 RTree LAST-LEAF + OPTIONAL A/B VORONOI BYPASS
     * ========================================================================= */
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

    @Mixin(Climate.RTree.class)
    public abstract static class RTreeMixin<T> {
        @Shadow @Final private ThreadLocal<Climate.RTree.Leaf<T>> lastResult;

        @Inject(method = "search", at = @At("HEAD"), cancellable = true)
        private void concorde$exactZeroLastLeaf(Climate.TargetPoint target,
                                                Climate.DistanceMetric<T> distanceMetric,
                                                CallbackInfoReturnable<T> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.rtreeLastLeaf) return;
            Climate.RTree.Leaf<T> prev = this.lastResult.get();
            if (prev == null) return;
            long[] arr = target.toParameterArray();
            // Strictly mathematical: distance == 0 cannot be beaten by any other leaf (even with custom metrics).
            if (distanceMetric.distance(prev, arr) == 0L) {
                ConcordeTelemetry.rtreeExactHits.increment();
                cir.setReturnValue(prev.value);
            }
        }
    }

    /* =========================================================================
     * 5. BEARDIFIER BOUNDING-BOX FAST-EXIT & AQUIFER BOUNDS GUARD (Sable #849)
     * ========================================================================= */
    @Mixin(Beardifier.class)
    public abstract static class BeardifierMixin {
        @Shadow @Final protected ObjectListIterator<StructurePiece> pieceIterator;
        @Shadow @Final protected ObjectListIterator<JigsawJunction> junctionIterator;

        @Unique private volatile boolean concorde$boundsReady;
        @Unique private int concorde$minX, concorde$minY, concorde$minZ;
        @Unique private int concorde$maxX, concorde$maxY, concorde$maxZ;
        @Unique private boolean concorde$empty;

        @Unique
        private void concorde$computeBounds() {
            int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
            int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            boolean any = false;
            try {
                if (pieceIterator != null) {
                    while (pieceIterator.hasNext()) {
                        BoundingBox b = pieceIterator.next().getBoundingBox();
                        any = true;
                        if (b.minX() < x0) x0 = b.minX();
                        if (b.minY() < y0) y0 = b.minY();
                        if (b.minZ() < z0) z0 = b.minZ();
                        if (b.maxX() > x1) x1 = b.maxX();
                        if (b.maxY() > y1) y1 = b.maxY();
                        if (b.maxZ() > z1) z1 = b.maxZ();
                    }
                    pieceIterator.back(Integer.MAX_VALUE);
                }
                if (junctionIterator != null) {
                    while (junctionIterator.hasNext()) {
                        JigsawJunction j = junctionIterator.next();
                        any = true;
                        int jx = j.getSourceX(), jy = j.getSourceGroundY(), jz = j.getSourceZ();
                        if (jx < x0) x0 = jx;
                        if (jy < y0) y0 = jy;
                        if (jz < z0) z0 = jz;
                        if (jx > x1) x1 = jx;
                        if (jy > y1) y1 = jy;
                        if (jz > z1) z1 = jz;
                    }
                    junctionIterator.back(Integer.MAX_VALUE);
                }
            } catch (Throwable ignored) {
                concorde$empty = false;
                concorde$minX = Integer.MIN_VALUE;
                concorde$maxX = Integer.MAX_VALUE;
                concorde$boundsReady = true;
                return;
            }
            if (!any) {
                concorde$empty = true;
            } else {
                // Exact vanilla BEARD_KERNEL_RADIUS = 12 padding.
                concorde$minX = x0 - 12;
                concorde$minY = y0 - 12;
                concorde$minZ = z0 - 12;
                concorde$maxX = x1 + 12;
                concorde$maxY = y1 + 12;
                concorde$maxZ = z1 + 12;
            }
            concorde$boundsReady = true;
        }

        @Inject(method = "compute", at = @At("HEAD"), cancellable = true)
        private void concorde$fastExitBeardifier(DensityFunction.FunctionContext ctx,
                                                 CallbackInfoReturnable<Double> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.beardifierCull) return;
            if (!concorde$boundsReady) concorde$computeBounds();
            if (concorde$empty) {
                ConcordeTelemetry.beardifierSkipped.increment();
                cir.setReturnValue(0.0);
                return;
            }
            int x = ctx.blockX();
            if (x < concorde$minX || x > concorde$maxX) {
                ConcordeTelemetry.beardifierSkipped.increment();
                cir.setReturnValue(0.0);
                return;
            }
            int z = ctx.blockZ();
            if (z < concorde$minZ || z > concorde$maxZ) {
                ConcordeTelemetry.beardifierSkipped.increment();
                cir.setReturnValue(0.0);
                return;
            }
            int y = ctx.blockY();
            if (y < concorde$minY || y > concorde$maxY) {
                ConcordeTelemetry.beardifierSkipped.increment();
                cir.setReturnValue(0.0);
            }
        }
    }

    @Mixin(Aquifer.NoiseBasedAquifer.class)
    public abstract static class AquiferMixin {
        @Shadow @Final private Aquifer.FluidStatus[] aquiferCache;
        @Shadow @Final private Aquifer.FluidPicker globalFluidPicker;
        @Shadow abstract int getIndex(int gridX, int gridY, int gridZ);

        @Inject(method = "getAquiferStatus", at = @At("HEAD"), cancellable = true)
        private void concorde$boundsGuardAquifer(long packedPos,
                                                 CallbackInfoReturnable<Aquifer.FluidStatus> cir) {
            if (!ConcordeConfig.enabled) return;
            int gx = BlockPos.getX(packedPos);
            int gy = BlockPos.getY(packedPos);
            int gz = BlockPos.getZ(packedPos);
            int idx = this.getIndex(gx, gy, gz);
            if (idx < 0 || idx >= this.aquiferCache.length) {
                // Prevents Sable #849-class ArrayIndexOutOfBoundsException on out-of-range plot coordinates.
                cir.setReturnValue(this.globalFluidPicker.computeFluid(gx << 4, gy * 12, gz << 4));
            }
        }
    }

    /* =========================================================================
     * 6. SURFACE & FEATURES (Decoration, SurfaceCompiler, PlacementStreams, Ore, Disk)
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

    /* =========================================================================
     * 7. STRUCTURES (BoxOctree, PoolCDF, Fixed FastJigsaw, Parallel-Safe Pieces)
     * ========================================================================= */
    @Mixin(JigsawPlacement.class)
    public static class JigsawCollisionMixin {
        @Inject(method = "addPieces(Lnet/minecraft/world/level/levelgen/RandomState;IZLnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Lnet/minecraft/world/level/LevelHeightAccessor;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/Registry;Lnet/minecraft/world/level/levelgen/structure/PoolElementStructurePiece;Ljava/util/List;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/level/levelgen/structure/pools/alias/PoolAliasLookup;Lnet/minecraft/world/level/levelgen/structure/templatesystem/LiquidSettings;)V",
                at = @At("HEAD"))
        private static void concorde$enterJigsaw(RandomState rs, int maxDepth, boolean doExpansion,
                                                 ChunkGenerator gen,
                                                 net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager stm,
                                                 LevelHeightAccessor height, RandomSource rng,
                                                 Registry<StructureTemplatePool> pools,
                                                 PoolElementStructurePiece center,
                                                 List<PoolElementStructurePiece> pieces,
                                                 VoxelShape shape, PoolAliasLookup aliases,
                                                 LiquidSettings liquid, CallbackInfo ci) {
            if (ConcordeConfig.enabled && ConcordeConfig.boxOctree && !FoliosChunkConcorde1.HAS_SLO) {
                BoxOctree.begin(shape, center.getBoundingBox());
            }
        }

        @Inject(method = "addPieces(Lnet/minecraft/world/level/levelgen/RandomState;IZLnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Lnet/minecraft/world/level/LevelHeightAccessor;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/Registry;Lnet/minecraft/world/level/levelgen/structure/PoolElementStructurePiece;Ljava/util/List;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/level/levelgen/structure/pools/alias/PoolAliasLookup;Lnet/minecraft/world/level/levelgen/structure/templatesystem/LiquidSettings;)V",
                at = @At("RETURN"))
        private static void concorde$exitJigsaw(RandomState rs, int maxDepth, boolean doExpansion,
                                                ChunkGenerator gen,
                                                net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager stm,
                                                LevelHeightAccessor height, RandomSource rng,
                                                Registry<StructureTemplatePool> pools,
                                                PoolElementStructurePiece center,
                                                List<PoolElementStructurePiece> pieces,
                                                VoxelShape shape, PoolAliasLookup aliases,
                                                LiquidSettings liquid, CallbackInfo ci) {
            BoxOctree.end();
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
            // Fixed H5: skip reallocating/overwriting cache slot on a cache hit.
            if (Boolean.TRUE.equals(FeatureShield.JIGSAW_HIT_THIS_CALL.get())) {
                FeatureShield.JIGSAW_HIT_THIS_CALL.set(Boolean.FALSE);
                return;
            }
            FeatureShield.storeCachedJigsaw((StructureTemplate) (Object) this, settings, offset, absolute, cir.getReturnValue());
        }
    }

    // ZeroSeek thread-safety fix #1: atomic StructureStart reference counter.
    @Mixin(StructureStart.class)
    public static class StructureStartRefMixin {
        @Shadow private int references;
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
            cir.setReturnValue(concorde$syncRef().get() < this.concorde$getMaxRefs());
        }

        @Shadow @Final private Structure structure;

        @Unique
        private int concorde$getMaxRefs() {
            return (this.structure instanceof JigsawStructure) ? 1 : 1;
        }
    }

    // ZeroSeek thread-safety fix #2: guard static mutable PieceWeight counters.
    @Mixin(StrongholdStructure.class)
    public static class StrongholdSyncMixin {
        @Unique private static final ReentrantLock CONCORDE$STRONGHOLD_LOCK = new ReentrantLock();

        @Inject(method = "generatePieces", at = @At("HEAD"))
        private static void concorde$lockStart(StructurePiecesBuilder builder,
                                               Structure.GenerationContext ctx, CallbackInfo ci) {
            CONCORDE$STRONGHOLD_LOCK.lock();
        }

        @Inject(method = "generatePieces", at = @At("RETURN"))
        private static void concorde$unlockStart(StructurePiecesBuilder builder,
                                                 Structure.GenerationContext ctx, CallbackInfo ci) {
            if (CONCORDE$STRONGHOLD_LOCK.isHeldByCurrentThread()) CONCORDE$STRONGHOLD_LOCK.unlock();
        }
    }

    @Mixin(NetherFortressStructure.class)
    public static class NetherFortressSyncMixin {
        @Unique private static final ReentrantLock CONCORDE$FORTRESS_LOCK = new ReentrantLock();

        @Inject(method = "generatePieces", at = @At("HEAD"))
        private static void concorde$lockStart(StructurePiecesBuilder builder,
                                               Structure.GenerationContext ctx, CallbackInfo ci) {
            CONCORDE$FORTRESS_LOCK.lock();
        }

        @Inject(method = "generatePieces", at = @At("RETURN"))
        private static void concorde$unlockStart(StructurePiecesBuilder builder,
                                                 Structure.GenerationContext ctx, CallbackInfo ci) {
            if (CONCORDE$FORTRESS_LOCK.isHeldByCurrentThread()) CONCORDE$FORTRESS_LOCK.unlock();
        }
    }

    /* =========================================================================
     * 8. DIRECT CODEC-BYPASS NBT + POOLED DEFLATE + REGION IO + CRUISE + BREACH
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
        @Shadow protected abstract RegionFile getRegionFile(ChunkPos pos, boolean create) throws IOException;

        @Inject(method = "write", at = @At("HEAD"), cancellable = true)
        private void concorde$skipEmptyPoiEntities(ChunkPos pos, CompoundTag tag, CallbackInfo ci) {
            if (SlipstreamIO.shouldSkipEmptyStorageWrite(folder, pos, tag, p -> getRegionFile(p, false))) {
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
            // Fixed S5/L3: guard enabled, suppress during wake ore replay, and use dynamic max Y.
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return;
            if (GeoWakeScheduler.WAKE_REPLAY_MAX_Y.get() != null) return;
            if (!GeoSleepEngine.anySleepingFast()) return;
            int y = pos.getY();
            if (y > GeoSleepEngine.maxTriggerY()) return;
            if (((Object) this) instanceof ServerLevel sl
                    && GeoSleepEngine.hasSleepingChunkFast(sl.dimension(), pos.getX() >> 4, pos.getZ() >> 4)) {
                boolean record = newState.isAir() || !GeoSleepEngine.isUntouchedStratum(newState);
                GeoWakeScheduler.maybeTriggerNear(sl, pos.getX(), y, pos.getZ(), record);
            }
        }
    }

    /* =========================================================================
     * 9. CHUNK MAP: STAGE MICRO-PROFILER + PARALLEL 6-STAGE MAILBOX (ChunkOpt-style)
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
            if (!ConcordeConfig.enabled || !StageProfiler.enabled()) return;
            long t0 = StageProfiler.popEnterNanos();
            if (t0 == 0L) return;
            CompletableFuture<ChunkAccess> fut = cir.getReturnValue();
            if (fut == null) return;
            if (fut.isDone()) {
                StageProfiler.record(step.targetStatus(), System.nanoTime() - t0);
            } else {
                fut.whenComplete((c, err) -> StageProfiler.record(step.targetStatus(), System.nanoTime() - t0));
            }
        }
    }
}
