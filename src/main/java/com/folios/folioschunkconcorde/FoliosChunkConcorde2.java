package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.StageProfiler;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseChunkAccess;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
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
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.LongStream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

public final class FoliosChunkConcorde2 {
    private FoliosChunkConcorde2() { }

    /* =========================================================================
     * 1. GEO-SLEEP ENGINE v5.0 (Single-volatile Level.setBlock gate, schema v2)
     * ========================================================================= */
    public static final class GeoSleepEngine {
        public static final byte STATE_EAGER = 0;
        public static final byte STATE_SLEEPING = 1;
        public static final byte STATE_AWAKE = 2;
        public static final byte SCHEMA_VERSION = 2;
        public static final String NBT_KEY = "ConcordeGeoSleep";

        /** Single volatile guard for Level.setBlock: false when off, empty, or CRUISE pregen. */
        public static volatile boolean ACTIVE_RUNTIME_SLEEP = false;

        public interface GeoMetaHolder {
            GeoMeta concorde$getGeoMeta();
            void concorde$setGeoMeta(GeoMeta meta);
        }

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
        private static final AtomicInteger SLEEPING_COUNT = new AtomicInteger(0);
        private static final AtomicInteger MAX_CRUST_Y = new AtomicInteger(48);

        private static final ThreadLocal<ProbeCtx> TL_PROBE = ThreadLocal.withInitial(ProbeCtx::new);

        static final class ProbeCtx implements DensityFunction.FunctionContext {
            int x, y, z;
            @Override public int blockX() { return x; }
            @Override public int blockY() { return y; }
            @Override public int blockZ() { return z; }
        }

        public static void refreshActiveRuntimeSleep() {
            ACTIVE_RUNTIME_SLEEP = ConcordeConfig.enabled
                    && ConcordeConfig.geoSleepEnabled
                    && SLEEPING_COUNT.get() > 0
                    && !SlipstreamIO.isCruiseActiveAny();
        }

        public static boolean anySleepingFast() {
            return SLEEPING_COUNT.get() > 0;
        }

        public static int maxTriggerY() {
            return MAX_CRUST_Y.get() + ConcordeConfig.wakeTriggerDistance;
        }

        private static void trackMaxCrustY(int crustY) {
            int cur = MAX_CRUST_Y.get();
            while (crustY > cur && !MAX_CRUST_Y.compareAndSet(cur, crustY)) {
                cur = MAX_CRUST_Y.get();
            }
        }

        public static void indexSleeping(ResourceKey<Level> dim, long chunkPosLong, boolean add) {
            if (add) {
                if (SLEEPING_INDEX.computeIfAbsent(dim, k -> ConcurrentHashMap.newKeySet()).add(chunkPosLong)) {
                    SLEEPING_COUNT.incrementAndGet();
                    refreshActiveRuntimeSleep();
                }
            } else {
                Set<Long> set = SLEEPING_INDEX.get(dim);
                if (set != null && set.remove(chunkPosLong)) {
                    SLEEPING_COUNT.updateAndGet(v -> Math.max(0, v - 1));
                    refreshActiveRuntimeSleep();
                }
            }
        }

        public static boolean hasSleepingChunkFast(ResourceKey<Level> dim, int cx, int cz) {
            if (SLEEPING_COUNT.get() <= 0) return false;
            Set<Long> set = SLEEPING_INDEX.get(dim);
            return set != null && !set.isEmpty() && set.contains(ChunkPos.asLong(cx, cz));
        }

        public static GeoMeta getChunkMeta(ChunkAccess chunk) {
            if (chunk instanceof GeoMetaHolder h) return h.concorde$getGeoMeta();
            return null;
        }

        public static void setChunkMeta(ChunkAccess chunk, byte state, int crustBottomY) {
            GeoMeta meta = new GeoMeta(state, crustBottomY);
            if (chunk instanceof GeoMetaHolder h) {
                h.concorde$setGeoMeta(meta);
            }
            if (state == STATE_SLEEPING) trackMaxCrustY(crustBottomY);
        }

        public static void promoteFromProto(ServerLevel level, ProtoChunk proto, LevelChunk target) {
            if (!(proto instanceof GeoMetaHolder src) || !(target instanceof GeoMetaHolder dst)) return;
            GeoMeta meta = src.concorde$getGeoMeta();
            if (meta == null) return;
            dst.concorde$setGeoMeta(meta);
            if (meta.state == STATE_EAGER) return;

            long posLong = target.getPos().toLong();
            GeoKey key = new GeoKey(level.dimension(), posLong);
            WORLD_META.put(key, meta);
            if (meta.state == STATE_SLEEPING) {
                trackMaxCrustY(meta.crustBottomY);
                indexSleeping(level.dimension(), posLong, true);
            }
        }

        public static int getSleepingCrustY(ChunkAccess chunk) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled || chunk == null) return Integer.MIN_VALUE;
            GeoMeta m = getChunkMeta(chunk);
            return (m != null && m.state == STATE_SLEEPING) ? m.crustBottomY : Integer.MIN_VALUE;
        }

        public static int getSleepingCrustY(WorldGenLevel level, BlockPos pos) {
            return getSleepingCrustY(level, pos.getX(), pos.getZ());
        }

        public static int getSleepingCrustY(WorldGenLevel level, int bx, int bz) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return Integer.MIN_VALUE;
            int cx = bx >> 4, cz = bz >> 4;
            if (!level.hasChunk(cx, cz)) return Integer.MIN_VALUE;
            return getSleepingCrustY(level.getChunk(cx, cz));
        }

        public static int computeCrustBottomY(ChunkAccess chunk, int minPrelim, int seaLevel, BlockState defaultBlock) {
            if (chunk.getHeight() <= 128 || !defaultBlock.is(Blocks.STONE)) return Integer.MIN_VALUE;
            if (ConcordeConfig.protectCaveBiomes && hasCaveBiome(chunk)) return Integer.MIN_VALUE;
            int raw = Math.min(minPrelim, seaLevel - 8) - ConcordeConfig.crustDepth;
            int aligned = NoiseBandEngine.alignDown16(raw);
            int minAllowed = chunk.getMinBuildHeight() + 16;
            int maxAllowed = chunk.getMaxBuildHeight() - 32;
            if (aligned <= minAllowed || aligned >= maxAllowed) return Integer.MIN_VALUE;
            return aligned;
        }

        private static boolean hasCaveBiome(ChunkAccess chunk) {
            boolean[] found = new boolean[1];
            for (LevelChunkSection sec : chunk.getSections()) {
                if (sec == null) continue;
                sec.getBiomes().getAll(bh -> {
                    if (found[0]) return;
                    bh.unwrapKey().ifPresent(rk -> {
                        String path = rk.location().getPath();
                        if (path.contains("cave") || path.contains("deep_dark") || path.contains("underground")) {
                            found[0] = true;
                        }
                    });
                });
                if (found[0]) return true;
            }
            return false;
        }

        public static boolean hasDeepStructure(ChunkAccess chunk, StructureManager sm, int crustBottomY) {
            try {
                int cMinX = chunk.getPos().getMinBlockX() - 4;
                int cMinZ = chunk.getPos().getMinBlockZ() - 4;
                int cMaxX = chunk.getPos().getMaxBlockX() + 4;
                int cMaxZ = chunk.getPos().getMaxBlockZ() + 4;
                int yLimit = crustBottomY - 8;

                for (StructureStart start : chunk.getAllStarts().values()) {
                    if (start != null && start.isValid() && piecesIntersectDeep(start, cMinX, cMinZ, cMaxX, cMaxZ, yLimit)) {
                        return true;
                    }
                }
                if (sm != null && !chunk.getAllReferences().isEmpty()) {
                    List<StructureStart> refs = sm.startsForStructure(chunk.getPos(), s -> true);
                    for (int i = 0; i < refs.size(); i++) {
                        StructureStart start = refs.get(i);
                        if (start == null || !start.isValid()) continue;
                        BoundingBox outer = start.getBoundingBox();
                        if (outer.minY() >= yLimit
                                || outer.minX() > cMaxX || outer.maxX() < cMinX
                                || outer.minZ() > cMaxZ || outer.maxZ() < cMinZ) {
                            continue;
                        }
                        if (piecesIntersectDeep(start, cMinX, cMinZ, cMaxX, cMaxZ, yLimit)) {
                            return true;
                        }
                    }
                }
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
                return true;
            }
            return false;
        }

        private static boolean piecesIntersectDeep(StructureStart start, int minX, int minZ, int maxX, int maxZ, int yLimit) {
            List<StructurePiece> pieces = start.getPieces();
            if (pieces.isEmpty()) return start.getBoundingBox().minY() < yLimit;
            for (int i = 0; i < pieces.size(); i++) {
                BoundingBox bb = pieces.get(i).getBoundingBox();
                if (bb.minY() < yLimit
                        && bb.minX() <= maxX && bb.maxX() >= minX
                        && bb.minZ() <= maxZ && bb.maxZ() >= minZ) {
                    return true;
                }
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
            SLEEPING_COUNT.set(0);
            MAX_CRUST_Y.set(48);
            ACTIVE_RUNTIME_SLEEP = false;
        }
    }

    /* =========================================================================
     * 2. GEO-WAKE SCHEDULER v5.0 (nextFloat() bedrock parity)
     * ========================================================================= */
    public static final class GeoWakeScheduler {
        public static final ThreadLocal<Integer> WAKE_REPLAY_MAX_Y = new ThreadLocal<>();

        private record WakeTask(ResourceKey<Level> dim, int cx, int cz, int crustBottomY, Beardifier beard) { }
        private record WakeResult(ResourceKey<Level> dim, int cx, int cz, int crustBottomY,
                                  int minSec, BlockState[][] sections, long nanos) { }

        private static final Set<GeoSleepEngine.GeoKey> QUEUED = ConcurrentHashMap.newKeySet();
        private static final ConcurrentLinkedQueue<WakeResult> READY = new ConcurrentLinkedQueue<>();
        private static final ResourceLocation BEDROCK_FLOOR_ID = ResourceLocation.withDefaultNamespace("bedrock_floor");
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

        public static int wakeAllLoaded(ServerLevel level) {
            Set<Long> set = GeoSleepEngine.SLEEPING_INDEX.get(level.dimension());
            if (set == null || set.isEmpty()) return 0;
            int count = 0;
            for (Long posLong : set.toArray(new Long[0])) {
                int cx = ChunkPos.getX(posLong);
                int cz = ChunkPos.getZ(posLong);
                if (level.getChunkSource().getChunkNow(cx, cz) != null && queueOne(level, cx, cz)) {
                    count++;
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

            ChunkPos cp = new ChunkPos(cx, cz);
            Beardifier beard;
            try {
                beard = Beardifier.forStructuresInChunk(level.structureManager(), cp);
            } catch (Throwable ignored) {
                QUEUED.remove(key);
                return false;
            }

            ConcordeTelemetry.geoWakeQueued.increment();
            WakeTask task = new WakeTask(level.dimension(), cx, cz, meta.crustBottomY, beard);
            if (!ConcordeFlow.submitWake(() -> runWakeAsync(level, task, key))) {
                QUEUED.remove(key);
                return false;
            }
            return true;
        }

        private static Aquifer.FluidPicker makeDimensionSafeFluidPicker(NoiseGeneratorSettings cfg, int worldMinY) {
            int sea = cfg.seaLevel();
            Aquifer.FluidStatus seaFs = new Aquifer.FluidStatus(sea, cfg.defaultFluid());
            if (cfg.defaultBlock().is(Blocks.STONE) && worldMinY < -54 && cfg.aquifersEnabled()) {
                Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
                return (x, y, z) -> y < Math.min(-54, sea) ? lava : seaFs;
            }
            return (x, y, z) -> seaFs;
        }

        private static void runWakeAsync(ServerLevel level, WakeTask task, GeoSleepEngine.GeoKey key) {
            long t0 = System.nanoTime();
            try {
                if (task.beard == null || !(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator nbg)) {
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
                Aquifer.FluidPicker picker = makeDimensionSafeFluidPicker(baseCfg, worldMinY);

                NoiseChunk nc = NoiseChunk.forChunk(scratch, rs, task.beard, banded, picker, Blender.empty());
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
                PositionalRandomFactory bedFactory = rs.getOrCreateRandomFactory(BEDROCK_FLOOR_ID);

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
                                        int wx = minX + lx;
                                        nc.updateForX(wx, (double) dx / cellW);
                                        for (int dz = 0; dz < cellW; dz++) {
                                            int lz = cz * cellW + dz;
                                            int wz = minZ + lz;
                                            nc.updateForZ(wz, (double) dz / cellW);
                                            BlockState st;
                                            if (wy == worldMinY) {
                                                st = bedrock;
                                            } else if (wy < worldMinY + 5
                                                    && bedFactory.at(wx, wy, wz).nextFloat()
                                                    < (float) Mth.map(wy, worldMinY, worldMinY + 5, 1.0, 0.0)) {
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

                meta.state = GeoSleepEngine.STATE_AWAKE;
                GeoSleepEngine.indexSleeping(res.dim, key.pos(), false);

                LevelLightEngine light = level.getLightEngine();
                int minX = chunk.getPos().getMinBlockX();
                int minZ = chunk.getPos().getMinBlockZ();
                List<BlockPos> emissives = new ArrayList<>(64);
                List<BlockPos> fluids = new ArrayList<>(32);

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
                                if (next.getLightEmission() > 0 && emissives.size() < 4096) {
                                    emissives.add(new BlockPos(minX + lx, wy, minZ + lz));
                                }
                                if (!next.getFluidState().isEmpty() && fluids.size() < 512) {
                                    fluids.add(new BlockPos(minX + lx, wy, minZ + lz));
                                }
                            }
                        }
                    }
                    light.updateSectionStatus(SectionPos.of(chunk.getPos(), res.minSec + sy), sec.hasOnlyAir());
                }

                chunk.setUnsaved(true);
                replayUndergroundOres(level, chunk, res.crustBottomY);

                for (int i = 0; i < emissives.size(); i++) {
                    light.checkBlock(emissives.get(i));
                }
                for (int i = 0; i < fluids.size(); i++) {
                    BlockPos fp = fluids.get(i);
                    FluidState fs = level.getFluidState(fp);
                    if (!fs.isEmpty()) level.scheduleTick(fp, fs.getType(), fs.getType().getTickDelay(level));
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
                int oreStep = GenerationStep.Decoration.UNDERGROUND_ORES.ordinal();
                int maxSec = Math.max(0, level.getSectionIndex(crustBottomY));

                Registry<Biome> biomeReg = level.registryAccess().registryOrThrow(Registries.BIOME);
                Set<Holder<Biome>> biomeSet = new HashSet<>(4);
                for (int sy = 0; sy <= maxSec && sy < chunk.getSections().length; sy++) {
                    LevelChunkSection sec = chunk.getSection(sy);
                    if (sec != null) sec.getBiomes().getAll(biomeSet::add);
                }
                if (biomeSet.isEmpty()) return;

                List<Holder<Biome>> biomes = new ArrayList<>(biomeSet);
                biomes.sort(Comparator.comparingInt(b -> biomeReg.getId(b.value())));

                WorldgenRandom rng = new WorldgenRandom(new XoroshiroRandomSource(0L));
                long decoSeed = rng.setDecorationSeed(level.getSeed(), origin.getX(), origin.getZ());
                Set<PlacedFeature> seen = new HashSet<>(16);
                for (int bIdx = 0; bIdx < biomes.size(); bIdx++) {
                    var stepList = biomes.get(bIdx).value().getGenerationSettings().features();
                    if (oreStep >= stepList.size()) continue;
                    var features = stepList.get(oreStep);
                    for (int idx = 0; idx < features.size(); idx++) {
                        PlacedFeature pf = features.get(idx).value();
                        if (!seen.add(pf)) continue;
                        rng.setFeatureSeed(decoSeed, idx, oreStep);
                        pf.placeWithBiomeCheck(level, nbg, rng, origin);
                    }
                }
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
            } finally {
                WAKE_REPLAY_MAX_Y.remove();
            }
        }
    }

    /* =========================================================================
     * 3. FAST CHUNK NBT (Cached biome IdMap per server lifecycle)
     * ========================================================================= */
    public static final class FastChunkNbt {
        private static final ConcurrentHashMap<BlockState, CompoundTag> STATE_TAG_CACHE =
                new ConcurrentHashMap<>(512);
        private static final ConcurrentHashMap<String, StringTag> BIOME_TAG_CACHE =
                new ConcurrentHashMap<>(256);
        private static volatile IdMap<Holder<Biome>> CACHED_BIOME_IDS;

        public static void bindServer(MinecraftServer srv) {
            CACHED_BIOME_IDS = srv == null ? null
                    : srv.registryAccess().registryOrThrow(Registries.BIOME).asHolderIdMap();
        }

        public static void clearCaches() {
            STATE_TAG_CACHE.clear();
            BIOME_TAG_CACHE.clear();
        }

        private static CompoundTag templateFor(BlockState state) {
            CompoundTag cached = STATE_TAG_CACHE.get(state);
            if (cached != null) return cached;
            CompoundTag built;
            if (state.getValues().isEmpty()) {
                built = new CompoundTag();
                ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                built.putString("Name", id.toString());
            } else {
                built = NbtUtils.writeBlockState(state);
            }
            if (STATE_TAG_CACHE.size() < 8192) {
                STATE_TAG_CACHE.putIfAbsent(state, built);
            }
            return built;
        }

        @SuppressWarnings("unchecked")
        public static <A> DataResult<Tag> tryEncodePalettedContainer(Codec<A> codec, A value) {
            if (!(value instanceof PalettedContainer<?> pc)) return null;
            try {
                Object sample = pc.get(0, 0, 0);
                if (sample instanceof BlockState) {
                    PalettedContainer<BlockState> blockPc = (PalettedContainer<BlockState>) pc;
                    PalettedContainerRO.PackedData<BlockState> packed =
                            blockPc.pack(Block.BLOCK_STATE_REGISTRY, PalettedContainer.Strategy.SECTION_STATES);
                    List<BlockState> entries = packed.paletteEntries();
                    if (entries.isEmpty()) return null;

                    CompoundTag out = new CompoundTag();
                    ListTag paletteTag = new ListTag();
                    for (int i = 0; i < entries.size(); i++) {
                        paletteTag.add(templateFor(entries.get(i)).copy());
                    }
                    out.put("palette", paletteTag);
                    Optional<LongStream> storage = packed.storage();
                    if (entries.size() > 1 && storage.isPresent()) {
                        out.putLongArray("data", storage.get().toArray());
                    }
                    ConcordeTelemetry.directNbtSections.increment();
                    return DataResult.success(out);
                }
                if (sample instanceof Holder<?> h && h.unwrapKey().isPresent()
                        && h.unwrapKey().get().registry().equals(Registries.BIOME.location())) {
                    IdMap<Holder<Biome>> biomeIds = CACHED_BIOME_IDS;
                    if (biomeIds == null) return null;
                    PalettedContainer<Holder<Biome>> biomePc = (PalettedContainer<Holder<Biome>>) pc;
                    PalettedContainerRO.PackedData<Holder<Biome>> packed =
                            biomePc.pack(biomeIds, PalettedContainer.Strategy.SECTION_BIOMES);
                    List<Holder<Biome>> entries = packed.paletteEntries();
                    if (entries.isEmpty()) return null;

                    CompoundTag out = new CompoundTag();
                    ListTag paletteTag = new ListTag();
                    for (int i = 0; i < entries.size(); i++) {
                        Optional<ResourceKey<Biome>> key = entries.get(i).unwrapKey();
                        if (key.isEmpty()) return null;
                        String id = key.get().location().toString();
                        StringTag tag = BIOME_TAG_CACHE.computeIfAbsent(id, StringTag::valueOf);
                        paletteTag.add(tag);
                    }
                    out.put("palette", paletteTag);
                    Optional<LongStream> storage = packed.storage();
                    if (entries.size() > 1 && storage.isPresent()) {
                        out.putLongArray("data", storage.get().toArray());
                    }
                    ConcordeTelemetry.directNbtSections.increment();
                    return DataResult.success(out);
                }
            } catch (Throwable ignored) {
                return null;
            }
            return null;
        }
    }

    /* =========================================================================
     * 4. SLIPSTREAM I/O (Cached region existence — zero Files.exists() spam)
     * ========================================================================= */
    public static final class SlipstreamIO {
        @FunctionalInterface
        public interface RegionLookup {
            RegionFile get(ChunkPos pos) throws IOException;
        }

        private static final AtomicLong LAST_PREGEN_SIGNAL_NS = new AtomicLong(0L);
        private static final long PREGEN_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(10);
        private static volatile boolean pregenActive = false;
        private static volatile boolean cruiseActiveAny = false;

        private static final ThreadLocal<Deflater> TL_DEFLATER = ThreadLocal.withInitial(
                () -> new Deflater(ConcordeConfig.deflateLevel));
        private static final ThreadLocal<Integer> TL_LVL = ThreadLocal.withInitial(
                () -> ConcordeConfig.deflateLevel);
        private static final ThreadLocal<Boolean> TL_IN_USE = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private static final ThreadLocal<BlockPos.MutableBlockPos> TL_MPOS =
                ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

        private static final ConcurrentHashMap<Path, Set<Long>> NEGATIVE_READS = new ConcurrentHashMap<>();
        private static final ConcurrentHashMap<Path, Set<Long>> EXISTING_REGIONS = new ConcurrentHashMap<>();
        private static final int MAX_NEG_PER_FOLDER = 16_384;

        public static void resetState() {
            pregenActive = false;
            cruiseActiveAny = false;
            LAST_PREGEN_SIGNAL_NS.set(0L);
            NEGATIVE_READS.clear();
            EXISTING_REGIONS.clear();
            GeoSleepEngine.refreshActiveRuntimeSleep();
        }

        public static void clear() {
            GeoSleepEngine.clear();
            NEGATIVE_READS.clear();
            EXISTING_REGIONS.clear();
            FastChunkNbt.clearCaches();
        }

        public static void notePregenActivity() {
            LAST_PREGEN_SIGNAL_NS.set(System.nanoTime());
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
            long last = LAST_PREGEN_SIGNAL_NS.get();
            boolean recent = last != 0L && (System.nanoTime() - last) < PREGEN_TIMEOUT_NS;
            pregenActive = ConcordeConfig.enabled && !forcedOff && (forcedOn || recent);
            cruiseActiveAny = ConcordeConfig.enabled && ConcordeConfig.cruiseMode
                    && pregenActive && srv.getPlayerCount() == 0;
            GeoSleepEngine.refreshActiveRuntimeSleep();
        }

        public static boolean isCruiseActiveAny() {
            return cruiseActiveAny;
        }

        public static boolean isCruiseActive(ServerLevel level) {
            return ConcordeConfig.enabled && ConcordeConfig.cruiseMode
                    && pregenActive && level.getServer().getPlayerCount() == 0;
        }

        public static boolean regionFileExistsCached(Path folder, ChunkPos pos) {
            long rKey = ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ());
            Set<Long> existing = EXISTING_REGIONS.computeIfAbsent(folder, k -> ConcurrentHashMap.newKeySet());
            if (existing.contains(rKey)) return true;
            if (Files.exists(folder.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca"))) {
                existing.add(rKey);
                return true;
            }
            return false;
        }

        public static void markRegionExists(Path folder, ChunkPos pos) {
            if (folder == null) return;
            EXISTING_REGIONS.computeIfAbsent(folder, k -> ConcurrentHashMap.newKeySet())
                    .add(ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ()));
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
            ConcordeTelemetry.deflateChunks.increment();
            if (Boolean.TRUE.equals(TL_IN_USE.get())) {
                return new DeflaterOutputStream(out, new Deflater(want), 4096) {
                    @Override
                    public void close() throws IOException {
                        try { super.close(); } finally { def.end(); }
                    }
                };
            }
            Deflater def = TL_DEFLATER.get();
            if (TL_LVL.get() != want) {
                def.setLevel(want);
                TL_LVL.set(want);
            }
            def.reset();
            TL_IN_USE.set(Boolean.TRUE);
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
                try {
                    super.close();
                } finally {
                    pooled.reset();
                    TL_IN_USE.set(Boolean.FALSE);
                }
            }
        }

        public static boolean isKnownMissing(Path folder, ChunkPos pos) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.negativeReadCache || folder == null) return false;
            Set<Long> set = NEGATIVE_READS.get(folder);
            if (set != null && set.contains(pos.toLong())) {
                ConcordeTelemetry.negativeReadHits.increment();
                return true;
            }
            return false;
        }

        public static void markMissing(Path folder, ChunkPos pos) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.negativeReadCache || folder == null) return;
            Set<Long> set = NEGATIVE_READS.computeIfAbsent(folder, k -> ConcurrentHashMap.newKeySet());
            if (set.size() < MAX_NEG_PER_FOLDER) {
                set.add(pos.toLong());
            }
        }

        public static void invalidateNegativeRead(Path folder, ChunkPos pos) {
            if (folder == null) return;
            Set<Long> set = NEGATIVE_READS.get(folder);
            if (set != null) set.remove(pos.toLong());
        }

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
     * 5. CONCORDE FLOW
     * ========================================================================= */
    public static final class ConcordeFlow {
        private static volatile boolean stopping = false;
        private static volatile ExecutorService WAKE_EXEC;
        private static volatile ThreadPoolExecutor WORLDGEN_EXEC;
        private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);

        public static synchronized void start() {
            stopping = false;
            int cores = Runtime.getRuntime().availableProcessors();
            if (WAKE_EXEC == null || WAKE_EXEC.isShutdown()) {
                WAKE_EXEC = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "Concorde-Wake");
                    t.setDaemon(true);
                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                    return t;
                });
            }
            if (WORLDGEN_EXEC == null || WORLDGEN_EXEC.isShutdown()) {
                int wgThreads = Math.max(1, cores / 2);
                WORLDGEN_EXEC = new ThreadPoolExecutor(
                        wgThreads, wgThreads, 0L, TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(),
                        r -> {
                            Thread t = new Thread(r, "Concorde-Gen-" + WORKER_SEQ.getAndIncrement());
                            t.setDaemon(true);
                            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                            return t;
                        });
            }
        }

        public static boolean submitWake(Runnable r) {
            if (stopping) return false;
            ExecutorService ex = WAKE_EXEC;
            if (ex == null || ex.isShutdown()) {
                synchronized (ConcordeFlow.class) {
                    if (stopping) return false;
                    start();
                    ex = WAKE_EXEC;
                }
            }
            try {
                ex.execute(r);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        public static boolean submitWorldgen(Runnable r) {
            if (stopping) return false;
            ThreadPoolExecutor ex = WORLDGEN_EXEC;
            if (ex == null || ex.isShutdown()) {
                synchronized (ConcordeFlow.class) {
                    if (stopping) return false;
                    start();
                    ex = WORLDGEN_EXEC;
                }
            }
            try {
                ex.execute(r);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        public static synchronized void shutdown() {
            stopping = true;
            if (WAKE_EXEC != null) {
                WAKE_EXEC.shutdown();
                try {
                    if (!WAKE_EXEC.awaitTermination(10, TimeUnit.SECONDS)) WAKE_EXEC.shutdownNow();
                } catch (InterruptedException ignored) {
                    WAKE_EXEC.shutdownNow();
                    Thread.currentThread().interrupt();
                }
                WAKE_EXEC = null;
            }
            if (WORLDGEN_EXEC != null) {
                WORLDGEN_EXEC.shutdown();
                try {
                    if (!WORLDGEN_EXEC.awaitTermination(15, TimeUnit.SECONDS)) WORLDGEN_EXEC.shutdownNow();
                } catch (InterruptedException ignored) {
                    WORLDGEN_EXEC.shutdownNow();
                    Thread.currentThread().interrupt();
                }
                WORLDGEN_EXEC = null;
            }
        }
    }

    /* =========================================================================
     * 6. PARALLEL MAILBOX (Race-free sorted lock retry + 30s trip backoff)
     * ========================================================================= */
    public static final class ParallelMailbox {
        private static final int STRIPE_COUNT = 256;
        private static final int STRIPE_MASK = STRIPE_COUNT - 1;
        private static final ReentrantLock[] FEATURE_STRIPES = new ReentrantLock[STRIPE_COUNT];
        static {
            for (int i = 0; i < STRIPE_COUNT; i++) FEATURE_STRIPES[i] = new ReentrantLock();
        }

        private static final Field F_WG_CONTEXT = FoliosChunkConcorde1.findField(ChunkMap.class, "worldGenContext");
        private static final ConcurrentHashMap<ChunkStatus, Long> TRIP_UNTIL_NS = new ConcurrentHashMap<>();
        private static final long TRIP_COOLDOWN_NS = TimeUnit.SECONDS.toNanos(30);

        public static void reset() {
            TRIP_UNTIL_NS.clear();
        }

        public static String diag() {
            return "ParallelMailbox(wgCtx=" + (F_WG_CONTEXT != null) + ", tripped=" + TRIP_UNTIL_NS.size() + ")";
        }

        public static boolean shouldDispatch(ChunkStep step) {
            if (!ConcordeConfig.parallelStages || F_WG_CONTEXT == null) return false;
            if (FoliosChunkConcorde1.HAS_C2ME || FoliosChunkConcorde1.HAS_CHUNKOPT
                    || FoliosChunkConcorde1.HAS_POLYCORE || FoliosChunkConcorde1.HAS_ZEROSEEK
                    || FoliosChunkConcorde1.HAS_MOONRISE || FoliosChunkConcorde1.HAS_FASTCHUNKGEN
                    || FoliosChunkConcorde1.HAS_SLEEPIUM) return false;
            ChunkStatus st = step.targetStatus();
            Long until = TRIP_UNTIL_NS.get(st);
            if (until != null) {
                if (System.nanoTime() < until) return false;
                TRIP_UNTIL_NS.remove(st, until);
            }
            return st == ChunkStatus.SURFACE
                    || st == ChunkStatus.CARVERS
                    || st == ChunkStatus.FEATURES
                    || st == ChunkStatus.SPAWN;
        }

        private static int stripeOf(int cx, int cz) {
            return (int) FoliosChunkConcorde1.mix64(((long) cx * 0x9E3779B97F4A7C15L) ^ ((long) cz * 0xBF58476D1CE4E5B9L))
                    & STRIPE_MASK;
        }

        private static int[] sortedUniqueStripes(int cx, int cz) {
            int[] ids = new int[9];
            int k = 0;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    ids[k++] = stripeOf(cx + dx, cz + dz);
                }
            }
            Arrays.sort(ids);
            int n = 0;
            for (int i = 0; i < 9; i++) {
                if (i == 0 || ids[i] != ids[i - 1]) ids[n++] = ids[i];
            }
            return Arrays.copyOf(ids, n);
        }

        private static int[] tryLockRegion3x3(int cx, int cz) {
            int[] ids = sortedUniqueStripes(cx, cz);
            for (int i = 0; i < ids.length; i++) {
                if (!FEATURE_STRIPES[ids[i]].tryLock()) {
                    for (int j = i - 1; j >= 0; j--) FEATURE_STRIPES[ids[j]].unlock();
                    return null;
                }
            }
            return ids;
        }

        private static int[] lockRegion3x3Blocking(int cx, int cz) {
            int[] ids = sortedUniqueStripes(cx, cz);
            for (int id : ids) FEATURE_STRIPES[id].lock();
            return ids;
        }

        private static void unlockRegion(int[] locked) {
            for (int i = locked.length - 1; i >= 0; i--) {
                FEATURE_STRIPES[locked[i]].unlock();
            }
        }

        public static CompletableFuture<ChunkAccess> tryDispatch(ChunkMap map, ServerLevel level,
                                                                 GenerationChunkHolder holder,
                                                                 ChunkStep step,
                                                                 StaticCache2D<GenerationChunkHolder> cache) {
            WorldGenContext wgCtx;
            try {
                wgCtx = (WorldGenContext) F_WG_CONTEXT.get(map);
            } catch (Throwable ignored) {
                return null;
            }
            if (wgCtx == null) return null;
            ChunkAccess chunk = holder.getLatestChunk();
            if (chunk == null) return null;

            ChunkStatus status = step.targetStatus();
            ChunkPos pos = holder.getPos();
            boolean lock3x3 = (status == ChunkStatus.FEATURES);

            CompletableFuture<ChunkAccess> result = new CompletableFuture<>();
            boolean queued = ConcordeFlow.submitWorldgen(() -> {
                long t0 = StageProfiler.enabled() ? System.nanoTime() : 0L;
                int[] locks = null;
                try {
                    if (lock3x3) {
                        locks = tryLockRegion3x3(pos.x, pos.z);
                        if (locks == null) {
                            // Never execute unlocked on a worker! Re-dispatch to server executor with sorted locks.
                            level.getServer().execute(() -> {
                                int[] retryLocks = lockRegion3x3Blocking(pos.x, pos.z);
                                try {
                                    result.complete(step.apply(wgCtx, cache, chunk).join());
                                } catch (Throwable rt) {
                                    ConcordeTelemetry.fallbackErrors.increment();
                                    result.completeExceptionally(rt);
                                } finally {
                                    unlockRegion(retryLocks);
                                }
                            });
                            return;
                        }
                    }
                    ChunkAccess out = step.apply(wgCtx, cache, chunk).join();
                    ConcordeTelemetry.parallelStepsRun.increment();
                    result.complete(out);
                } catch (Throwable t) {
                    ConcordeTelemetry.fallbackErrors.increment();
                    if (TRIP_UNTIL_NS.put(status, System.nanoTime() + TRIP_COOLDOWN_NS) == null) {
                        FoliosChunkConcorde1.LOG.warn(
                                "[Concorde] ParallelMailbox cooling down {} for 30s ({}): {}",
                                status.getName(), pos, t.toString());
                    }
                    result.completeExceptionally(t);
                } finally {
                    if (locks != null) unlockRegion(locks);
                    if (t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                }
            });
            return queued ? result : null;
        }
    }

    /* =========================================================================
     * 7. NEOFORGE EVENT HANDLERS (Cruise-guarded + NBT schema v2 check)
     * ========================================================================= */
    public static final class EventHandlers {
        @SubscribeEvent
        public static void onChunkLoad(ChunkDataEvent.Load e) {
            if (!(e.getLevel() instanceof ServerLevel sl)) return;
            CompoundTag data = e.getData();
            if (!data.contains(GeoSleepEngine.NBT_KEY, Tag.TAG_COMPOUND)) return;
            CompoundTag tag = data.getCompound(GeoSleepEngine.NBT_KEY);
            int ver = tag.contains("v", Tag.TAG_BYTE) ? tag.getByte("v") : 1;
            if (ver != 1 && ver != GeoSleepEngine.SCHEMA_VERSION) {
                FoliosChunkConcorde1.LOG.warn("[Concorde] Ignoring unknown GeoSleep NBT schema v={} at {}",
                        ver, e.getChunk().getPos());
                return;
            }
            byte state = tag.getByte("s");
            int cy = tag.getInt("cy");
            GeoSleepEngine.GeoMeta meta = new GeoSleepEngine.GeoMeta(state, cy);
            if (tag.contains("e", Tag.TAG_LONG_ARRAY)) {
                meta.importEdits(tag.getLongArray("e"));
            }
            if (e.getChunk() instanceof GeoSleepEngine.GeoMetaHolder h) {
                h.concorde$setGeoMeta(meta);
            }
            long posLong = e.getChunk().getPos().toLong();
            GeoSleepEngine.WORLD_META.put(new GeoSleepEngine.GeoKey(sl.dimension(), posLong), meta);
            if (state == GeoSleepEngine.STATE_SLEEPING) {
                GeoSleepEngine.trackMaxCrustY(cy);
                GeoSleepEngine.indexSleeping(sl.dimension(), posLong, true);
            }
        }

        @SubscribeEvent
        public static void onChunkUnload(ChunkEvent.Unload e) {
            if (!(e.getLevel() instanceof ServerLevel sl)) return;
            long posLong = e.getChunk().getPos().toLong();
            GeoSleepEngine.WORLD_META.remove(new GeoSleepEngine.GeoKey(sl.dimension(), posLong));
            GeoSleepEngine.indexSleeping(sl.dimension(), posLong, false);
        }

        @SubscribeEvent
        public static void onBlockBreak(BlockEvent.BreakEvent e) {
            if (e.getLevel() instanceof ServerLevel sl && !SlipstreamIO.isCruiseActive(sl)) {
                BlockPos p = e.getPos();
                GeoWakeScheduler.maybeTriggerNear(sl, p.getX(), p.getY(), p.getZ(), true);
            }
        }

        @SubscribeEvent
        public static void onBlockPlace(BlockEvent.EntityPlaceEvent e) {
            if (e.getLevel() instanceof ServerLevel sl && !SlipstreamIO.isCruiseActive(sl)) {
                BlockPos p = e.getPos();
                GeoWakeScheduler.maybeTriggerNear(sl, p.getX(), p.getY(), p.getZ(), true);
            }
        }

        @SubscribeEvent
        public static void onExplosion(ExplosionEvent.Detonate e) {
            if (e.getLevel() instanceof ServerLevel sl && !SlipstreamIO.isCruiseActive(sl)) {
                var c = e.getExplosion().center();
                GeoWakeScheduler.maybeTriggerNear(sl, Mth.floor(c.x), Mth.floor(c.y), Mth.floor(c.z), false);
            }
        }

        @SubscribeEvent
        public static void onTeleport(EntityTeleportEvent e) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.geoSleepEnabled) return;
            if (e.getTargetY() <= GeoSleepEngine.maxTriggerY() && e.getEntity() instanceof ServerPlayer sp) {
                ServerLevel sl = sp.serverLevel();
                if (SlipstreamIO.isCruiseActive(sl)) return;
                GeoWakeScheduler.maybeTriggerNear(sl,
                        Mth.floor(e.getTargetX()), Mth.floor(e.getTargetY()), Mth.floor(e.getTargetZ()), false);
            }
        }
    }

    public static final class SaveHandler {
        @SubscribeEvent
        public static void onChunkSave(ChunkDataEvent.Save e) {
            if (!(e.getLevel() instanceof ServerLevel sl)) return;
            ChunkAccess chunk = e.getChunk();
            long posLong = chunk.getPos().toLong();
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(sl.dimension(), posLong);
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.getChunkMeta(chunk);
            if (meta != null) {
                GeoSleepEngine.WORLD_META.put(key, meta);
                GeoSleepEngine.indexSleeping(sl.dimension(), posLong, meta.state == GeoSleepEngine.STATE_SLEEPING);
            } else {
                meta = GeoSleepEngine.WORLD_META.get(key);
            }
            if (meta == null || meta.state == GeoSleepEngine.STATE_EAGER) return;
            CompoundTag tag = new CompoundTag();
            tag.putByte("v", GeoSleepEngine.SCHEMA_VERSION);
            tag.putByte("s", meta.state);
            tag.putInt("cy", meta.crustBottomY);
            long[] edits = meta.exportEdits();
            if (edits != null) tag.putLongArray("e", edits);
            e.getData().put(GeoSleepEngine.NBT_KEY, tag);
        }
    }
}
