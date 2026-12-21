package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseChunkAccess;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

public final class FoliosChunkConcorde2 {
    private FoliosChunkConcorde2() { }

    /* =========================================================================
     * 1. GEO-SLEEP ENGINE v3 (Distance-bounded structure shield + fast breach index)
     * ========================================================================= */
    public static final class GeoSleepEngine {
        public static final byte STATE_EAGER = 0;
        public static final byte STATE_SLEEPING = 1;
        public static final byte STATE_AWAKE = 2;
        public static final String NBT_KEY = "ConcordeGeoSleep";

        public record GeoKey(ResourceKey<Level> dim, long pos) { }

        public static final class GeoMeta {
            public volatile byte state;
            public final int crustBottomY;
            public volatile LongOpenHashSet playerEdits;

            public GeoMeta(byte state, int crustBottomY) {
                this.state = state;
                this.crustBottomY = crustBottomY;
            }

            public synchronized void recordEdit(long blockPosLong) {
                if (playerEdits == null) playerEdits = new LongOpenHashSet(16);
                playerEdits.add(blockPosLong);
            }

            public synchronized boolean isEdited(long blockPosLong) {
                return playerEdits != null && playerEdits.contains(blockPosLong);
            }

            public synchronized long[] exportEdits() {
                return playerEdits == null || playerEdits.isEmpty() ? null : playerEdits.toLongArray();
            }

            public synchronized void importEdits(long[] arr) {
                if (arr == null || arr.length == 0) return;
                playerEdits = new LongOpenHashSet(arr);
            }
        }

        public static final ConcurrentHashMap<GeoKey, GeoMeta> WORLD_META = new ConcurrentHashMap<>();
        public static final ConcurrentHashMap<ResourceKey<Level>, Set<Long>> SLEEPING_INDEX = new ConcurrentHashMap<>();
        public static final Map<ChunkAccess, GeoMeta> PROTO_META =
                Collections.synchronizedMap(new WeakHashMap<>());

        private static final ThreadLocal<ProbeCtx> TL_PROBE = ThreadLocal.withInitial(ProbeCtx::new);

        static final class ProbeCtx implements DensityFunction.FunctionContext {
            int x, y, z;
            @Override public int blockX() { return x; }
            @Override public int blockY() { return y; }
            @Override public int blockZ() { return z; }
        }

        public static void indexSleeping(ResourceKey<Level> dim, long chunkPosLong, boolean add) {
            if (add) {
                SLEEPING_INDEX.computeIfAbsent(dim, k -> ConcurrentHashMap.newKeySet()).add(chunkPosLong);
            } else {
                Set<Long> set = SLEEPING_INDEX.get(dim);
                if (set != null) set.remove(chunkPosLong);
            }
        }

        public static boolean hasSleepingChunkFast(ResourceKey<Level> dim, int cx, int cz) {
            Set<Long> set = SLEEPING_INDEX.get(dim);
            return set != null && !set.isEmpty() && set.contains(ChunkPos.asLong(cx, cz));
        }

        public static GeoMeta getProtoMeta(ChunkAccess chunk) {
            return chunk == null ? null : PROTO_META.get(chunk);
        }

        public static void setProtoMeta(ChunkAccess chunk, byte state, int crustBottomY) {
            PROTO_META.put(chunk, new GeoMeta(state, crustBottomY));
        }

        public static boolean isSleeping(ChunkAccess chunk) {
            GeoMeta m = PROTO_META.get(chunk);
            return m != null && m.state == STATE_SLEEPING;
        }

        public static int getSleepingCrustY(WorldGenLevel level, BlockPos pos) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return Integer.MIN_VALUE;
            int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
            if (!level.hasChunk(cx, cz)) return Integer.MIN_VALUE;
            ChunkAccess chunk = level.getChunk(cx, cz);
            GeoMeta m = PROTO_META.get(chunk);
            return (m != null && m.state == STATE_SLEEPING) ? m.crustBottomY : Integer.MIN_VALUE;
        }

        public static int computeCrustBottomY(ChunkAccess chunk, int minPrelim, int seaLevel, BlockState defaultBlock) {
            if (chunk.getHeight() <= 128 || !defaultBlock.is(Blocks.STONE)) return Integer.MIN_VALUE;
            int raw = Math.min(minPrelim, seaLevel - 8) - ConcordeConfig.crustDepth;
            int aligned = NoiseBandEngine.alignDown16(raw);
            int minAllowed = chunk.getMinBuildHeight() + 16;
            int maxAllowed = chunk.getMaxBuildHeight() - 32;
            if (aligned <= minAllowed || aligned >= maxAllowed) return Integer.MIN_VALUE;
            return aligned;
        }

        /**
         * Distance-bounded deep structure check (prevents 17x17 Mineshaft false-wake halos!).
         */
        public static boolean hasDeepStructure(ChunkAccess chunk, StructureManager sm, int crustBottomY) {
            try {
                for (StructureStart start : chunk.getAllStarts().values()) {
                    if (start != null && start.isValid() && start.getBoundingBox().minY() < crustBottomY - 8) {
                        return true;
                    }
                }
                int cx = chunk.getPos().x;
                int cz = chunk.getPos().z;
                for (var entry : chunk.getAllReferences().entrySet()) {
                    if (entry.getValue().isEmpty()) continue;
                    var st = entry.getKey();
                    var step = st.step();
                    var adj = st.terrainAdaptation();
                    boolean isWide = (step == GenerationStep.Decoration.STRONGHOLDS
                            || adj == TerrainAdjustment.ENCAPSULATE
                            || adj == TerrainAdjustment.BURY);
                    if (!isWide && step != GenerationStep.Decoration.UNDERGROUND_STRUCTURES) continue;

                    int maxRadius = isWide ? 4 : 2;
                    LongIterator it = entry.getValue().iterator();
                    while (it.hasNext()) {
                        long startPos = it.nextLong();
                        int dx = Math.abs(ChunkPos.getX(startPos) - cx);
                        int dz = Math.abs(ChunkPos.getZ(startPos) - cz);
                        if (Math.max(dx, dz) <= maxRadius) return true;
                    }
                }
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
                return true;
            }
            return false;
        }

        public static boolean hasApertureAtCrust(DensityFunction finalDf, int minX, int minZ, int crustBottomY) {
            ProbeCtx ctx = TL_PROBE.get();
            ctx.y = crustBottomY;
            for (int lz = 0; lz < 16; lz += 4) {
                ctx.z = minZ + lz;
                for (int lx = 0; lx < 16; lx += 4) {
                    ctx.x = minX + lx;
                    if (finalDf.compute(ctx) <= 0.0) return true;
                }
            }
            return false;
        }

        public static boolean isUntouchedStratum(BlockState state) {
            return state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE) || state.is(Blocks.BEDROCK);
        }

        public static void clear() {
            WORLD_META.clear();
            SLEEPING_INDEX.clear();
            PROTO_META.clear();
        }
    }

    /* =========================================================================
     * 2. GEO-WAKE SCHEDULER (Async cave replay + y <= crustY ore replay clamp)
     * ========================================================================= */
    public static final class GeoWakeScheduler {
        public static final ThreadLocal<Integer> WAKE_REPLAY_MAX_Y = new ThreadLocal<>();

        private record WakeTask(ResourceKey<Level> dim, int cx, int cz, int crustBottomY) { }
        private record WakeResult(ResourceKey<Level> dim, int cx, int cz, int crustBottomY,
                                  int minSec, BlockState[][] sections, long nanos) { }

        private static final Set<GeoSleepEngine.GeoKey> QUEUED = ConcurrentHashMap.newKeySet();
        private static final ConcurrentLinkedQueue<WakeResult> READY = new ConcurrentLinkedQueue<>();
        private static int scanTickCounter = 0;

        public static void reset() {
            QUEUED.clear();
            READY.clear();
            scanTickCounter = 0;
        }

        public static int wakeRadius(ServerLevel level, int centerCx, int centerCz, int radius) {
            int count = 0;
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (queueOne(level, centerCx + dx, centerCz + dz)) count++;
                }
            }
            return count;
        }

        public static void maybeTriggerNear(ServerLevel level, int bx, int by, int bz, boolean recordEdit) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return;
            int cx = bx >> 4, cz = bz >> 4;
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(level.dimension(), ChunkPos.asLong(cx, cz));
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
            if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return;
            if (recordEdit && by <= meta.crustBottomY + 16) {
                meta.recordEdit(BlockPos.asLong(bx, by, bz));
            }
            if (by <= meta.crustBottomY + ConcordeConfig.wakeTriggerDistance) {
                wakeRadius(level, cx, cz, ConcordeConfig.wakeRadiusChunks);
            }
        }

        private static boolean queueOne(ServerLevel level, int cx, int cz) {
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(level.dimension(), ChunkPos.asLong(cx, cz));
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
            if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return false;
            if (!QUEUED.add(key)) return false;

            ConcordeTelemetry.geoWakeQueued.increment();
            WakeTask task = new WakeTask(level.dimension(), cx, cz, meta.crustBottomY);
            ConcordeFlow.submitWake(() -> runWakeAsync(level, task, key));
            return true;
        }

        private static void runWakeAsync(ServerLevel level, WakeTask task, GeoSleepEngine.GeoKey key) {
            long t0 = System.nanoTime();
            try {
                if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator nbg)) {
                    QUEUED.remove(key);
                    return;
                }
                NoiseGeneratorSettings baseCfg = nbg.generatorSettings().value();
                NoiseSettings baseNs = baseCfg.noiseSettings();
                int cellH = baseNs.getCellHeight();
                int cellW = baseNs.getCellWidth();
                int worldMinY = baseNs.minY();
                int wakeTopY = Math.min(worldMinY + baseNs.height(), task.crustBottomY + cellH);
                NoiseGeneratorSettings banded = NoiseBandEngine.makeBandedSettings(baseCfg, worldMinY, wakeTopY);

                ChunkPos cp = new ChunkPos(task.cx, task.cz);
                Registry<Biome> biomeReg = level.registryAccess().registryOrThrow(Registries.BIOME);
                ProtoChunk scratch = new ProtoChunk(cp, UpgradeData.EMPTY, level, biomeReg, null);
                RandomState rs = level.getChunkSource().randomState();

                int sea = baseCfg.seaLevel();
                Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
                Aquifer.FluidStatus seaFs = new Aquifer.FluidStatus(sea, baseCfg.defaultFluid());
                Aquifer.FluidPicker picker = (x, y, z) -> y < Math.min(-54, sea) ? lava : seaFs;
                Beardifier beard = Beardifier.forStructuresInChunk(level.structureManager(), cp);

                NoiseChunk nc = NoiseChunk.forChunk(scratch, rs, beard, banded, picker, Blender.empty());
                NoiseSettings bns = banded.noiseSettings();
                int cellMinY = Mth.floorDiv(bns.minY(), cellH);
                int cellCountY = Mth.floorDiv(bns.height(), cellH);
                int cellCountXZ = 16 / cellW;
                int minX = cp.getMinBlockX();
                int minZ = cp.getMinBlockZ();
                int minSec = level.getMinSection();
                int crustSecIdx = Math.max(0, level.getSectionIndex(task.crustBottomY));
                int secCount = crustSecIdx + 1;
                BlockState[][] out = new BlockState[secCount][];
                BlockState defBlock = baseCfg.defaultBlock();
                BlockState deepBlock = defBlock.is(Blocks.STONE) ? Blocks.DEEPSLATE.defaultBlockState() : defBlock;
                BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
                RandomSource bedRng = RandomSource.create(level.getSeed() ^ cp.toLong());

                try {
                    nc.initializeForFirstCellX();
                    NoiseChunkAccess acc = (NoiseChunkAccess) (Object) nc;
                    for (int cx = 0; cx < cellCountXZ; cx++) {
                        nc.advanceCellX(cx);
                        for (int cz = 0; cz < cellCountXZ; cz++) {
                            for (int cy = cellCountY - 1; cy >= 0; cy--) {
                                nc.selectCellYZ(cy, cz);
                                int baseY = (cellMinY + cy) * cellH;
                                for (int dy = cellH - 1; dy >= 0; dy--) {
                                    int wy = baseY + dy;
                                    if (wy > task.crustBottomY) continue;
                                    int sy = level.getSectionIndex(wy);
                                    if (sy < 0 || sy >= secCount) continue;
                                    BlockState[] arr = out[sy];
                                    if (arr == null) {
                                        arr = new BlockState[4096];
                                        out[sy] = arr;
                                    }
                                    nc.updateForY(wy, (double) dy / cellH);
                                    int lyOff = (wy & 15) << 8;
                                    for (int dx = 0; dx < cellW; dx++) {
                                        int lx = cx * cellW + dx;
                                        nc.updateForX(minX + lx, (double) dx / cellW);
                                        for (int dz = 0; dz < cellW; dz++) {
                                            int lz = cz * cellW + dz;
                                            nc.updateForZ(minZ + lz, (double) dz / cellW);
                                            BlockState st;
                                            if (wy == worldMinY || (wy < worldMinY + 5 && bedRng.nextInt(5) >= wy - worldMinY)) {
                                                st = bedrock;
                                            } else {
                                                st = acc.concorde$getInterpolatedState();
                                                if (st == null) st = (wy < 0) ? deepBlock : defBlock;
                                            }
                                            arr[lyOff | (lz << 4) | lx] = st;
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
                READY.add(new WakeResult(task.dim, task.cx, task.cz, task.crustBottomY, minSec, out,
                        System.nanoTime() - t0));
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
                FoliosChunkConcorde1.LOG.warn("[Concorde] Wake failed for ({}, {}): {}", task.cx, task.cz, t.toString());
                QUEUED.remove(key);
            }
        }

        public static void onServerTick(MinecraftServer srv) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return;

            if (++scanTickCounter >= 10 && srv.getPlayerCount() > 0) {
                scanTickCounter = 0;
                for (ServerPlayer player : srv.getPlayerList().getPlayers()) {
                    ServerLevel sl = player.serverLevel();
                    maybeTriggerNear(sl, player.getBlockX(), player.getBlockY(), player.getBlockZ(), false);
                }
            }

            int budget = ConcordeConfig.wakeCommitsPerTick;
            WakeResult res;
            while (budget-- > 0 && (res = READY.poll()) != null) {
                commitWake(srv, res);
            }
        }

        private static void commitWake(MinecraftServer srv, WakeResult res) {
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(res.dim, ChunkPos.asLong(res.cx, res.cz));
            try {
                ServerLevel level = srv.getLevel(res.dim);
                if (level == null) return;
                LevelChunk chunk = level.getChunkSource().getChunkNow(res.cx, res.cz);
                if (chunk == null) return;
                GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
                if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return;

                // Remove from breach index BEFORE mutating blocks to prevent re-entrant loop
                meta.state = GeoSleepEngine.STATE_AWAKE;
                GeoSleepEngine.indexSleeping(res.dim, key.pos(), false);

                LevelLightEngine light = level.getLightEngine();
                int minX = chunk.getPos().getMinBlockX();
                int minZ = chunk.getPos().getMinBlockZ();
                List<BlockPos> emissives = new ArrayList<>(16);

                for (int sy = 0; sy < res.sections.length; sy++) {
                    BlockState[] arr = res.sections[sy];
                    if (arr == null) continue;
                    LevelChunkSection sec = chunk.getSection(sy);
                    int baseY = (res.minSec + sy) << 4;
                    for (int ly = 0; ly < 16; ly++) {
                        int wy = baseY + ly;
                        if (wy > res.crustBottomY) break;
                        int yOff = ly << 8;
                        for (int lz = 0; lz < 16; lz++) {
                            int zOff = yOff | (lz << 4);
                            for (int lx = 0; lx < 16; lx++) {
                                BlockState next = arr[zOff | lx];
                                if (next == null) continue;
                                long pl = BlockPos.asLong(minX + lx, wy, minZ + lz);
                                if (meta.isEdited(pl)) continue;
                                BlockState cur = sec.getBlockState(lx, ly, lz);
                                if (!GeoSleepEngine.isUntouchedStratum(cur) || cur == next) continue;
                                sec.setBlockState(lx, ly, lz, next, false);
                                if (next.getLightEmission() > 0 && emissives.size() < 256) {
                                    emissives.add(new BlockPos(minX + lx, wy, minZ + lz));
                                }
                            }
                        }
                    }
                    light.updateSectionStatus(SectionPos.of(chunk.getPos(), res.minSec + sy), sec.hasOnlyAir());
                }

                chunk.setUnsaved(true);
                replayUndergroundOres(level, chunk, res.crustBottomY);

                for (BlockPos ep : emissives) {
                    light.checkBlock(ep);
                }

                List<ServerPlayer> trackers = level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false);
                if (!trackers.isEmpty()) {
                    ClientboundLevelChunkWithLightPacket pkt =
                            new ClientboundLevelChunkWithLightPacket(chunk, light, null, null);
                    for (ServerPlayer sp : trackers) sp.connection.send(pkt);
                }
                ConcordeTelemetry.geoWakeCompleted.increment();
                ConcordeTelemetry.geoWakeNanos.add(res.nanos);
            } finally {
                QUEUED.remove(key);
            }
        }

        private static void replayUndergroundOres(ServerLevel level, LevelChunk chunk, int crustBottomY) {
            WAKE_REPLAY_MAX_Y.set(crustBottomY);
            try {
                if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator nbg)) return;
                BlockPos origin = chunk.getPos().getWorldPosition();
                Holder<Biome> biome = level.getBiome(origin.atY(Math.max(level.getMinBuildHeight(), crustBottomY - 8)));
                var stepList = biome.value().getGenerationSettings().features();
                int oreStep = GenerationStep.Decoration.UNDERGROUND_ORES.ordinal();
                if (oreStep >= stepList.size()) return;
                RandomSource rng = RandomSource.create(level.getSeed() ^ FoliosChunkConcorde1.mix64(chunk.getPos().toLong()));
                for (Holder<PlacedFeature> pf : stepList.get(oreStep)) {
                    pf.value().place(level, nbg, rng, origin);
                }
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
            } finally {
                WAKE_REPLAY_MAX_Y.remove();
            }
        }
    }

    /* =========================================================================
     * 3. SLIPSTREAM I/O (Pooled Deflate@1/LZ4, RegionFile.doesChunkExist emptySkip)
     * ========================================================================= */
    public static final class SlipstreamIO {
        @FunctionalInterface
        public interface RegionLookup {
            RegionFile get(ChunkPos pos) throws IOException;
        }

        private static final AtomicLong LAST_PREGEN_SIGNAL_MS = new AtomicLong(0L);
        private static volatile boolean pregenActive = false;

        private static final ThreadLocal<Deflater> TL_DEFLATER = ThreadLocal.withInitial(
                () -> new Deflater(ConcordeConfig.deflateLevel));
        private static final ThreadLocal<Integer> TL_LVL = ThreadLocal.withInitial(
                () -> ConcordeConfig.deflateLevel);
        private static final ThreadLocal<BlockPos.MutableBlockPos> TL_MPOS =
                ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

        public static void resetState() {
            pregenActive = false;
            LAST_PREGEN_SIGNAL_MS.set(0L);
        }

        public static void clear() {
            GeoSleepEngine.clear();
        }

        public static void notePregenActivity() {
            LAST_PREGEN_SIGNAL_MS.set(System.currentTimeMillis());
        }

        public static String stateLabel() {
            if (ConcordeConfig.pregenMode.equals("off")) return "OFF";
            if (pregenActive) {
                return (FoliosChunkConcorde1.ACTIVE_SERVER != null
                        && FoliosChunkConcorde1.ACTIVE_SERVER.getPlayerCount() == 0) ? "CRUISE" : "ACTIVE";
            }
            return "IDLE";
        }

        public static void onServerTick(MinecraftServer srv) {
            boolean forcedOn = ConcordeConfig.pregenMode.equals("on");
            boolean forcedOff = ConcordeConfig.pregenMode.equals("off");
            boolean recent = System.currentTimeMillis() - LAST_PREGEN_SIGNAL_MS.get() < 10_000L;
            pregenActive = ConcordeConfig.enabled && !forcedOff && (forcedOn || recent);
        }

        public static boolean isCruiseActive(ServerLevel level) {
            return ConcordeConfig.enabled && ConcordeConfig.cruiseMode
                    && pregenActive && level.getServer().getPlayerCount() == 0;
        }

        public static void applyCompressionMode(String mode) {
            try {
                RegionFileVersion.configure(mode.equals("lz4") ? "lz4" : "deflate");
            } catch (Throwable t) {
                FoliosChunkConcorde1.LOG.warn("[Concorde] Compression configure fallback: {}", t.toString());
            }
        }

        public static OutputStream wrapFastDeflate(OutputStream out) {
            int want = ConcordeConfig.deflateLevel;
            Deflater def = TL_DEFLATER.get();
            if (TL_LVL.get() != want) {
                def.setLevel(want);
                TL_LVL.set(want);
            }
            def.reset();
            ConcordeTelemetry.deflateChunks.increment();
            return new PooledDeflaterOut(out, def);
        }

        static final class PooledDeflaterOut extends DeflaterOutputStream {
            private final Deflater pooled;
            private boolean closed;
            PooledDeflaterOut(OutputStream out, Deflater def) {
                super(out, def, 8192);
                this.pooled = def;
            }
            @Override
            public void close() throws IOException {
                if (closed) return;
                closed = true;
                try { super.close(); } finally { pooled.reset(); }
            }
        }

        /**
         * O(1) RegionFile.doesChunkExist check via getRegionFile(pos, false).
         */
        public static boolean shouldSkipEmptyStorageWrite(Path folder, ChunkPos pos, CompoundTag tag, RegionLookup lookup) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.skipEmptyPoiEntities || folder == null || tag == null) {
                return false;
            }
            String fn = folder.getFileName() == null ? "" : folder.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean isEnt = fn.equals("entities");
            boolean isPoi = fn.equals("poi");
            if (!isEnt && !isPoi) return false;

            boolean isEmpty = isEnt
                    ? (!tag.contains("Entities", Tag.TAG_LIST) || tag.getList("Entities", Tag.TAG_COMPOUND).isEmpty())
                    : (!tag.contains("Sections", Tag.TAG_COMPOUND) || tag.getCompound("Sections").isEmpty());
            if (!isEmpty) return false;

            try {
                RegionFile rf = lookup.get(pos);
                if (rf == null || !rf.doesChunkExist(pos)) {
                    ConcordeTelemetry.emptyPoiEntSkipped.increment();
                    return true;
                }
            } catch (Throwable ignored) { }
            return false;
        }

        public static boolean shouldSkipEquilibriumFluid(ServerLevel level, BlockPos pos, Fluid fluid) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.fluidSkip) return false;
            if (fluid != Fluids.WATER && fluid != Fluids.LAVA) return false;
            FluidState self = level.getFluidState(pos);
            if (!self.isSource() || self.getType() != fluid) return false;
            BlockPos.MutableBlockPos mp = TL_MPOS.get();
            for (Direction dir : Direction.values()) {
                mp.setWithOffset(pos, dir);
                if (!level.hasChunkAt(mp)) return false;
                FluidState adj = level.getFluidState(mp);
                if (adj.getType() != fluid || !adj.isSource()) return false;
            }
            ConcordeTelemetry.fluidTicksSkipped.increment();
            return true;
        }
    }

    /* =========================================================================
     * 4. CONCORDE FLOW (Bounded daemon wake pool)
     * ========================================================================= */
    public static final class ConcordeFlow {
        private static volatile ExecutorService WAKE_EXEC;

        public static synchronized void start() {
            if (WAKE_EXEC != null && !WAKE_EXEC.isShutdown()) return;
            int threads = Math.max(1, Math.min(2, Runtime.getRuntime().availableProcessors() - 1));
            WAKE_EXEC = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "Concorde-Wake");
                t.setDaemon(true);
                t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                return t;
            });
        }

        public static void submitWake(Runnable r) {
            ExecutorService ex = WAKE_EXEC;
            if (ex == null || ex.isShutdown()) start();
            WAKE_EXEC.execute(r);
        }

        public static synchronized void shutdown() {
            ExecutorService ex = WAKE_EXEC;
            if (ex == null) return;
            ex.shutdown();
            try {
                if (!ex.awaitTermination(15, TimeUnit.SECONDS)) ex.shutdownNow();
            } catch (InterruptedException ignored) {
                ex.shutdownNow();
                Thread.currentThread().interrupt();
            }
            WAKE_EXEC = null;
        }
    }

    /* =========================================================================
     * 5. NEOFORGE EVENT HANDLERS (NBT load/save + mining/place/TNT/teleport wake)
     * ========================================================================= */
    public static final class EventHandlers {
        @SubscribeEvent
        public static void onChunkLoad(ChunkDataEvent.Load e) {
            if (!(e.getLevel() instanceof ServerLevel sl)) return;
            CompoundTag data = e.getData();
            if (!data.contains(GeoSleepEngine.NBT_KEY, Tag.TAG_COMPOUND)) return;
            CompoundTag tag = data.getCompound(GeoSleepEngine.NBT_KEY);
            byte state = tag.getByte("s");
            int cy = tag.getInt("cy");
            GeoSleepEngine.GeoMeta meta = new GeoSleepEngine.GeoMeta(state, cy);
            if (tag.contains("e", Tag.TAG_LONG_ARRAY)) {
                meta.importEdits(tag.getLongArray("e"));
            }
            long posLong = e.getChunk().getPos().toLong();
            GeoSleepEngine.WORLD_META.put(new GeoSleepEngine.GeoKey(sl.dimension(), posLong), meta);
            GeoSleepEngine.indexSleeping(sl.dimension(), posLong, state == GeoSleepEngine.STATE_SLEEPING);
        }

        @SubscribeEvent
        public static void onChunkSave(ChunkDataEvent.Save e) {
            if (!(e.getLevel() instanceof ServerLevel sl)) return;
            ChunkAccess chunk = e.getChunk();
            long posLong = chunk.getPos().toLong();
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(sl.dimension(), posLong);
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.PROTO_META.get(chunk);
            if (meta != null) {
                GeoSleepEngine.WORLD_META.put(key, meta);
                GeoSleepEngine.indexSleeping(sl.dimension(), posLong, meta.state == GeoSleepEngine.STATE_SLEEPING);
            } else {
                meta = GeoSleepEngine.WORLD_META.get(key);
            }
            if (meta == null || meta.state == GeoSleepEngine.STATE_EAGER) return;
            CompoundTag tag = new CompoundTag();
            tag.putByte("v", (byte) 1);
            tag.putByte("s", meta.state);
            tag.putInt("cy", meta.crustBottomY);
            long[] edits = meta.exportEdits();
            if (edits != null) tag.putLongArray("e", edits);
            e.getData().put(GeoSleepEngine.NBT_KEY, tag);
        }

        @SubscribeEvent
        public static void onBlockBreak(BlockEvent.BreakEvent e) {
            if (e.getLevel() instanceof ServerLevel sl) {
                BlockPos p = e.getPos();
                GeoWakeScheduler.maybeTriggerNear(sl, p.getX(), p.getY(), p.getZ(), true);
            }
        }

        @SubscribeEvent
        public static void onBlockPlace(BlockEvent.EntityPlaceEvent e) {
            if (e.getLevel() instanceof ServerLevel sl) {
                BlockPos p = e.getPos();
                GeoWakeScheduler.maybeTriggerNear(sl, p.getX(), p.getY(), p.getZ(), true);
            }
        }

        @SubscribeEvent
        public static void onExplosion(ExplosionEvent.Detonate e) {
            if (e.getLevel() instanceof ServerLevel sl) {
                var c = e.getExplosion().center();
                GeoWakeScheduler.maybeTriggerNear(sl, Mth.floor(c.x), Mth.floor(c.y), Mth.floor(c.z), false);
            }
        }

        @SubscribeEvent
        public static void onTeleport(EntityTeleportEvent e) {
            if (e.getTargetY() <= 48 && e.getEntity() instanceof ServerPlayer sp) {
                GeoWakeScheduler.maybeTriggerNear(sp.serverLevel(),
                        Mth.floor(e.getTargetX()), Mth.floor(e.getTargetY()), Mth.floor(e.getTargetZ()), false);
            }
        }
    }
}
