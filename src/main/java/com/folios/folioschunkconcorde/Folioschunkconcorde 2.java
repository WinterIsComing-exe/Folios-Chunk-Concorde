package com.folios.folioschunkconcorde.mixin;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.AirframeWriter;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.FeatureShield;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.HyperlaneBiomeIndex;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.IntegrityShield;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.IntervalEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SlipstreamEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SuperTileRing;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.SurfaceCompiler;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

public final class FoliosChunkConcorde2 {
    private FoliosChunkConcorde2() { }

    @Mixin(Beardifier.class)
    public static class BeardifierMixin {
        @Inject(method = "forStructuresInChunk", at = @At("RETURN"))
        private static void concorde$cacheSummary(StructureManager sm, ChunkPos pos,
                                                  CallbackInfoReturnable<Beardifier> cir) {
            if (!ConcordeConfig.enabled) return;
            Beardifier b = cir.getReturnValue();
            if (b != null) {
                IntegrityShield.summarize(b);
            }
        }
    }

    @Mixin(NoiseChunk.class)
    public interface NoiseChunkAccess {
        @Invoker("getInterpolatedState")
        BlockState concorde$getInterpolatedState();
    }

    @Mixin(NoiseChunk.class)
    public static class NoiseChunkMixin {
        @Unique private final Map<Long, Integer> concorde$prelimCache = new HashMap<>(32);

        @Inject(method = "preliminarySurfaceLevel", at = @At("HEAD"), cancellable = true)
        private void concorde$cachePrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled) return;
            long key = ChunkPos.asLong(x >> 2, z >> 2);
            Integer hit = concorde$prelimCache.get(key);
            if (hit != null) cir.setReturnValue(hit);
        }

        @Inject(method = "preliminarySurfaceLevel", at = @At("RETURN"))
        private void concorde$storePrelim(int x, int z, CallbackInfoReturnable<Integer> cir) {
            if (!ConcordeConfig.enabled) return;
            if (concorde$prelimCache.size() < 256) {
                concorde$prelimCache.put(ChunkPos.asLong(x >> 2, z >> 2), cir.getReturnValue());
            }
        }
    }

    @Mixin(NoiseBasedChunkGenerator.class)
    public abstract static class NoiseGenMixin {
        @Shadow @Final protected Holder<NoiseGeneratorSettings> settings;
        @Shadow protected abstract NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager sm,
                                                               Blender blender, RandomState random);

        @Inject(method = "doFill", at = @At("HEAD"), cancellable = true)
        private void concorde$fastDoFill(Blender blender, StructureManager structureManager, RandomState random,
                                         ChunkAccess chunk, int cellMinY, int cellCountY,
                                         CallbackInfoReturnable<ChunkAccess> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.noiseFastPath
                    || FoliosChunkConcorde1.HAS_NOISIUM || FoliosChunkConcorde1.HAS_C2ME) return;
            if (blender != null && blender != Blender.empty()) return;

            NoiseGeneratorSettings cfg = settings.value();
            BlockState defaultBlock = cfg.defaultBlock();
            BlockState defaultFluid = cfg.defaultFluid();
            if (defaultBlock.hasBlockEntity() || defaultFluid.hasBlockEntity()) return;

            long t0 = System.nanoTime();
            NoiseSettings ns = cfg.noiseSettings();
            int cellW = ns.getCellWidth();
            int cellH = ns.getCellHeight();
            int cellCountXZ = 16 / cellW;
            int minY = cellMinY * cellH;
            int maxY = (cellMinY + cellCountY) * cellH - 1;
            int chunkMinX = chunk.getPos().getMinBlockX();
            int chunkMinZ = chunk.getPos().getMinBlockZ();
            int seaLevel = cfg.seaLevel();
            boolean oreVeins = cfg.oreVeinsEnabled();

            Beardifier beard = Beardifier.forStructuresInChunk(structureManager, chunk.getPos());
            IntegrityShield.BeardSummary bs = IntegrityShield.lookup(beard);
            NoiseChunk nc = chunk.getOrCreateNoiseChunk(c -> createNoiseChunk(c, structureManager, blender, random));

            int maxPrelim = seaLevel;
            for (int cz = 0; cz <= 16; cz += 4) {
                for (int cx = 0; cx <= 16; cx += 4) {
                    int ps = nc.preliminarySurfaceLevel(chunkMinX + cx, chunkMinZ + cz);
                    if (ps > maxPrelim) maxPrelim = ps;
                }
            }
            int skyCeiling = maxPrelim + 16;
            boolean canIntervalPrune = ConcordeConfig.intervalPruning && IntervalEngine.isRouterAnalyzable(cfg.noiseRouter());
            DensityFunction finalDf = cfg.noiseRouter().finalDensity();

            int numSections = chunk.getSections().length;
            boolean[] skipSecAir = new boolean[numSections];
            boolean[] skipSecSolid = new boolean[numSections];
            int minSecIndex = chunk.getMinSection();

            if (canIntervalPrune) {
                for (int sy = 0; sy < numSections; sy++) {
                    int secY = (minSecIndex + sy) << 4;
                    if (secY + 15 < minY || secY > maxY) continue;
                    if (bs.intersects(chunkMinX, secY, chunkMinZ, chunkMinX + 15, secY + 15, chunkMinZ + 15)) continue;
                    double[] bounds = IntervalEngine.bound(finalDf, chunkMinX, secY, chunkMinZ,
                            chunkMinX + 15, secY + 15, chunkMinZ + 15, 0);
                    if (bounds[1] <= 0.0 && secY > skyCeiling) {
                        skipSecAir[sy] = true;
                        ConcordeTelemetry.sectionsPrunedAir.increment();
                    } else if (bounds[0] > 0.0 && (!oreVeins || secY + 15 < -60 || secY > 50)) {
                        skipSecSolid[sy] = true;
                        AirframeWriter.fillUniformSection(chunk.getSection(sy), defaultBlock);
                        ConcordeTelemetry.sectionsPrunedSolid.increment();
                    }
                }
            }

            short[] topWorld = AirframeWriter.TL_TOP_SOLID.get();
            short[] topOcean = AirframeWriter.TL_TOP_OCEAN.get();
            Arrays.fill(topWorld, (short) (minY - 1));
            Arrays.fill(topOcean, (short) (minY - 1));

            for (int sy = 0; sy < numSections; sy++) {
                if (!skipSecSolid[sy]) continue;
                int top = Math.min(maxY, ((minSecIndex + sy) << 4) + 15);
                for (int i = 0; i < 256; i++) {
                    if (top > topWorld[i]) topWorld[i] = (short) top;
                    if (defaultBlock.blocksMotion() && top > topOcean[i]) topOcean[i] = (short) top;
                }
            }

            try {
                nc.initializeForFirstCellX();
                NoiseChunkAccess ncAccess = (NoiseChunkAccess) (Object) nc;
                for (int cx = 0; cx < cellCountXZ; cx++) {
                    nc.advanceCellX(cx);
                    for (int cz = 0; cz < cellCountXZ; cz++) {
                        int lastSecIdx = -1;
                        LevelChunkSection curSec = null;
                        for (int cy = cellCountY - 1; cy >= 0; cy--) {
                            nc.selectCellYZ(cy, cz);
                            int cellBaseY = (cellMinY + cy) * cellH;
                            for (int dy = cellH - 1; dy >= 0; dy--) {
                                int wy = cellBaseY + dy;
                                int ly = wy & 15;
                                int secIdx = chunk.getSectionIndex(wy);
                                if (skipSecAir[secIdx] || skipSecSolid[secIdx]) continue;
                                if (secIdx != lastSecIdx) {
                                    lastSecIdx = secIdx;
                                    curSec = chunk.getSection(secIdx);
                                }
                                double yFrac = (double) dy / (double) cellH;
                                nc.updateForY(wy, yFrac);
                                for (int dx = 0; dx < cellW; dx++) {
                                    int lx = cx * cellW + dx;
                                    int wx = chunkMinX + lx;
                                    double xFrac = (double) dx / (double) cellW;
                                    nc.updateForX(wx, xFrac);
                                    for (int dz = 0; dz < cellW; dz++) {
                                        int lz = cz * cellW + dz;
                                        int wz = chunkMinZ + lz;
                                        double zFrac = (double) dz / (double) cellW;
                                        nc.updateForZ(wz, zFrac);
                                        BlockState state = ncAccess.concorde$getInterpolatedState();
                                        if (state == null) state = defaultBlock;
                                        if (state.isAir()) continue;
                                        curSec.setBlockState(lx, ly, lz, state, false);
                                        int col = (lz << 4) | lx;
                                        if (wy > topWorld[col]) topWorld[col] = (short) wy;
                                        if (state.blocksMotion() && wy > topOcean[col]) topOcean[col] = (short) wy;
                                    }
                                }
                            }
                        }
                    }
                    nc.swapSlices();
                }
            } finally {
                nc.stopInterpolation();
            }

            AirframeWriter.commitHeightmaps(chunk, topWorld, topOcean, minY);
            IntegrityShield.putHandoff(chunk, topWorld);
            ConcordeTelemetry.chunksNoiseFast.increment();
            ConcordeTelemetry.noiseNanos.add(System.nanoTime() - t0);
            cir.setReturnValue(chunk);
        }
    }

    @Mixin(MultiNoiseBiomeSource.class)
    public abstract static class MultiNoiseMixin {
        @Shadow public abstract Climate.ParameterList<Holder<Biome>> parameters();

        @Inject(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$fastBiome(int qx, int qy, int qz, Climate.Sampler sampler,
                                        CallbackInfoReturnable<Holder<Biome>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.biomeHyperlane) return;
            if (((Object) this).getClass() != MultiNoiseBiomeSource.class) return;
            Climate.ParameterList<Holder<Biome>> params = parameters();
            HyperlaneBiomeIndex idx = HyperlaneBiomeIndex.getOrBuild(params);
            if (idx.count < 8) return;
            SuperTileRing.Tile tile = SuperTileRing.getOrCompute(qx, qz, idx.sourceId, sampler);
            DensityFunction.SinglePointContext ctxY = new DensityFunction.SinglePointContext(
                    qx << 2, qy << 2, qz << 2);
            long d = Climate.quantizeCoord((float) sampler.depth().compute(ctxY));
            cir.setReturnValue(idx.find(tile.t, tile.h, tile.c, tile.e, tile.w, d));
        }

        @Inject(method = "getNoiseBiome(Lnet/minecraft/world/level/biome/Climate$TargetPoint;)Lnet/minecraft/core/Holder;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$fastTargetBiome(Climate.TargetPoint tp, CallbackInfoReturnable<Holder<Biome>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.biomeHyperlane) return;
            if (((Object) this).getClass() != MultiNoiseBiomeSource.class) return;
            HyperlaneBiomeIndex idx = HyperlaneBiomeIndex.getOrBuild(parameters());
            if (idx.count < 8) return;
            cir.setReturnValue(idx.find(tp.temperature(), tp.humidity(), tp.continentalness(),
                    tp.erosion(), tp.weirdness(), tp.depth()));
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
            IntegrityShield.popHandoff(chunk);
            SurfaceRules.RuleSource sliced = SurfaceCompiler.sliceForChunk(ruleSource, chunk, biomes);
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

    @Mixin(OreFeature.class)
    public static class OreFeatureMixin {
        @Inject(method = "doPlace", at = @At("HEAD"), cancellable = true)
        private void concorde$paletteCullOre(WorldGenLevel level, RandomSource random, OreConfiguration config,
                                             double minX, double maxX, double minZ, double maxZ,
                                             double minY, double maxY, int x, int y, int z,
                                             int width, int height, CallbackInfoReturnable<Boolean> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.orePaletteCull) return;
            Predicate<BlockState> targetPred = FeatureShield.buildOreTargetPredicate(config);
            if (targetPred == null) return;

            int secMinX = SectionPos.blockToSectionCoord(x);
            int secMaxX = SectionPos.blockToSectionCoord(x + width - 1);
            int secMinY = SectionPos.blockToSectionCoord(y);
            int secMaxY = SectionPos.blockToSectionCoord(y + height - 1);
            int secMinZ = SectionPos.blockToSectionCoord(z);
            int secMaxZ = SectionPos.blockToSectionCoord(z + width - 1);

            boolean anyMatch = false;
            for (int cx = secMinX; cx <= secMaxX && !anyMatch; cx++) {
                for (int cz = secMinZ; cz <= secMaxZ && !anyMatch; cz++) {
                    if (!level.hasChunk(cx, cz)) return;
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
                cir.setReturnValue(false);
            } else {
                ConcordeTelemetry.oreSectionsChecked.increment();
            }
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

    @Mixin(RegionFileVersion.class)
    public static class RegionVersionMixin {
        @Inject(method = "wrap(Ljava/io/OutputStream;)Ljava/io/OutputStream;", at = @At("HEAD"), cancellable = true)
        private void concorde$pooledDeflate(OutputStream out, CallbackInfoReturnable<OutputStream> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.pooledDeflate) return;
            if ((Object) this == RegionFileVersion.VERSION_DEFLATE) {
                cir.setReturnValue(SlipstreamEngine.wrapFastDeflate(out));
            }
        }
    }

    @Mixin(DistanceManager.class)
    public static class DistanceManagerMixin {
        @Inject(method = "addRegionTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;Z)V",
                at = @At("HEAD"))
        private <T> void concorde$trackAddTicket(TicketType<T> type, ChunkPos pos, int level, T key,
                                                 boolean forceTicks, CallbackInfo ci) {
            if (!ConcordeConfig.enabled || type == SlipstreamEngine.HALO_TICKET) return;
            DistanceManager self = (DistanceManager) (Object) this;
            SlipstreamEngine.registerDistanceManager(self);
            SlipstreamEngine.noteForeignTicket(type.toString(), self, pos);
        }
    }

    @Mixin(ServerLevel.class)
    public static class ServerLevelMixin {
        @Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true)
        private void concorde$cruiseSkipRandomTicks(LevelChunk chunk, int randomTickSpeed, CallbackInfo ci) {
            ServerLevel self = (ServerLevel) (Object) this;
            if (SlipstreamEngine.isCruiseActive(self)) {
                ConcordeTelemetry.cruiseTicksSkipped.increment();
                ci.cancel();
            }
        }

        @Inject(method = "tickCustomSpawners", at = @At("HEAD"), cancellable = true)
        private void concorde$cruiseSkipSpawners(boolean spawnEnemies, boolean spawnFriendlies, CallbackInfo ci) {
            ServerLevel self = (ServerLevel) (Object) this;
            if (SlipstreamEngine.isCruiseActive(self)) {
                ConcordeTelemetry.cruiseTicksSkipped.increment();
                ci.cancel();
            }
        }

        @Inject(method = "tick", at = @At("HEAD"))
        private void concorde$noopHook(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        }
    }
}
