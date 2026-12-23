package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.NoiseBandEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.StageProfiler;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.ChunkGeneratorAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.NoiseChunkAccess;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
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
import net.minecraft.world.level.biome.FeatureSorter;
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
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkDataEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.LongStream;
import java.util.zip.Deflater;

public final class FoliosChunkConcorde2 {
    private FoliosChunkConcorde2() { }

    /* =========================================================================
     * 1. GEO-SLEEP ENGINE v7.0
     *    - Removes igloo / desert_pyramid / ruined_portal* from surface-only list
     *    - ±12 Beardifier XZ/Y halo; SERVER_STARTED gate kills spawn-prep leak
     *    - Atomic SLEEP_LOCK prevents phantom SLEEPING_COUNT on clear()
     * ========================================================================= */
    public static final class GeoSleepEngine {
        public static final byte STATE_EAGER = 0;
        public static final byte STATE_SLEEPING = 1;
        public static final byte STATE_AWAKE = 2;
        public static final byte SCHEMA_VERSION = 2;
        public static final String NBT_KEY = "ConcordeGeoSleep";

        public static volatile boolean ACTIVE_RUNTIME_SLEEP = false;

        // Strictly shallow vanilla surface structures only (never igloo, desert_pyramid, ruined_portal*,
        // monuments, mansions, mineshafts, strongholds, ancient cities, trial chambers, or modded ones).
        private static final Set<String> SURFACE_ONLY_PATHS = Set.of(
                "village_plains", "village_desert", "village_savanna", "village_snowy", "village_taiga",
                "shipwreck", "shipwreck_beached", "pillager_outpost",
                "jungle_pyramid", "swamp_hut",
                "ocean_ruin_cold", "ocean_ruin_warm", "buried_treasure"
        );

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

            public synchronized LongOpenHashSet snapshotEdits() {
                return (playerEdits == null || playerEdits.isEmpty()) ? null : new LongOpenHashSet(playerEdits);
            }

            public synchronized long[] exportEdits() {
                return playerEdits == null || playerEdits.isEmpty() ? null : playerEdits.toLongArray();
            }

            public synchronized void importEdits(long[] arr) {
                if (arr == null || arr.length == 0) return;
                playerEdits = new LongOpenHashSet(arr);
            }
        }

        private static final Object SLEEP_LOCK = new Object();
        public static final ConcurrentHashMap<GeoKey, GeoMeta> WORLD_META = new ConcurrentHashMap<>();
        public static final ConcurrentHashMap<ResourceKey<Level>, Set<Long>> SLEEPING_INDEX = new ConcurrentHashMap<>();
        private static volatile int sleepingCount = 0;
        private static final AtomicInteger MAX_CRUST_Y = new AtomicInteger(48);
        private static final ThreadLocal<ProbeCtx> TL_PROBE = ThreadLocal.withInitial(ProbeCtx::new);

        static final class ProbeCtx implements DensityFunction.FunctionContext {
            int x, y, z;
            @Override public int blockX() { return x; }
            @Override public int blockY() { return y; }
            @Override public int blockZ() { return z; }
        }

        public static void refreshActiveRuntimeSleep() {
            ConfigSnapshot cfg = ConcordeConfig.current();
            boolean forcedPregenCruise = cfg.pregenMode.equals("on") && SlipstreamIO.isCruiseActiveAny();
            ACTIVE_RUNTIME_SLEEP = cfg.enabled
                    && cfg.geoSleepEnabled
                    && FoliosChunkConcorde1.SERVER_STARTED
                    && FoliosChunkConcorde1.ACTIVE_SERVER != null
                    && sleepingCount > 0
                    && !forcedPregenCruise;
        }

        public static boolean anySleepingFast() {
            return sleepingCount > 0;
        }

        public static int maxTriggerY() {
            return MAX_CRUST_Y.get() + ConcordeConfig.current().wakeTriggerDistance;
        }

        private static void trackMaxCrustY(int crustY) {
            int cur = MAX_CRUST_Y.get();
            while (crustY > cur && !MAX_CRUST_Y.compareAndSet(cur, crustY)) {
                cur = MAX_CRUST_Y.get();
            }
        }

        public static void indexSleeping(ResourceKey<Level> dim, long chunkPosLong, boolean add) {
            synchronized (SLEEP_LOCK) {
                if (add) {
                    if (SLEEPING_INDEX.computeIfAbsent(dim, k -> ConcurrentHashMap.newKeySet()).add(chunkPosLong)) {
                        sleepingCount++;
                    }
                } else {
                    Set<Long> set = SLEEPING_INDEX.get(dim);
                    if (set != null && set.remove(chunkPosLong) && sleepingCount > 0) {
                        sleepingCount--;
                    }
                }
                refreshActiveRuntimeSleep();
            }
        }

        public static boolean hasSleepingChunkFast(ResourceKey<Level> dim, int cx, int cz) {
            if (sleepingCount <= 0) return false;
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
            WORLD_META.put(new GeoKey(level.dimension(), posLong), meta);
            if (meta.state == STATE_SLEEPING) {
                trackMaxCrustY(meta.crustBottomY);
                indexSleeping(level.dimension(), posLong, true);
            }
        }

        public static int getSleepingCrustY(ChunkAccess chunk) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.geoSleepEnabled || chunk == null) return Integer.MIN_VALUE;
            GeoMeta m = getChunkMeta(chunk);
            return (m != null && m.state == STATE_SLEEPING) ? m.crustBottomY : Integer.MIN_VALUE;
        }

        public static int getSleepingCrustY(WorldGenLevel level, BlockPos pos) {
            return getSleepingCrustY(level, pos.getX(), pos.getZ());
        }

        public static int getSleepingCrustY(WorldGenLevel level, int bx, int bz) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.geoSleepEnabled) return Integer.MIN_VALUE;
            int cx = bx >> 4, cz = bz >> 4;
            if (!level.hasChunk(cx, cz)) return Integer.MIN_VALUE;
            return getSleepingCrustY(level.getChunk(cx, cz));
        }

        public static int computeCrustBottomY(ChunkAccess chunk, int minPrelim, int seaLevel, BlockState defaultBlock) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (chunk.getHeight() <= 128 || !defaultBlock.is(Blocks.STONE)) return Integer.MIN_VALUE;
            if (minPrelim <= chunk.getMinBuildHeight()) return Integer.MIN_VALUE;
            if (cfg.protectCaveBiomes && hasCaveBiome(chunk)) return Integer.MIN_VALUE;
            int raw = Math.min(minPrelim, seaLevel - 8) - cfg.crustDepth;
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
                        if (path.contains("cave") || path.contains("deep_dark") || path.contains("underground")
                                || path.contains("grotto") || path.contains("chasm") || path.contains("abyss")
                                || path.contains("hollow") || path.contains("cavern")) {
                            found[0] = true;
                        }
                    });
                });
                if (found[0]) return true;
            }
            return false;
        }

        private static boolean isSurfaceOnly(Registry<Structure> reg, Structure s) {
            if (reg == null) return false;
            ResourceLocation key = reg.getKey(s);
            return key != null && "minecraft".equals(key.getNamespace())
                    && SURFACE_ONLY_PATHS.contains(key.getPath());
        }

        public static boolean hasDeepStructure(ChunkAccess chunk, StructureManager sm, int crustBottomY) {
            try {
                // Full ±12 Beardifier kernel radius horizontally and vertically!
                int cMinX = chunk.getPos().getMinBlockX() - 12;
                int cMinZ = chunk.getPos().getMinBlockZ() - 12;
                int cMaxX = chunk.getPos().getMaxBlockX() + 12;
                int cMaxZ = chunk.getPos().getMaxBlockZ() + 12;
                int yLimit = crustBottomY + 12;

                for (StructureStart start : chunk.getAllStarts().values()) {
                    if (start != null && start.isValid() && piecesIntersectDeep(start, cMinX, cMinZ, cMaxX, cMaxZ, yLimit)) {
                        return true;
                    }
                }
                if (sm != null && !chunk.getAllReferences().isEmpty()) {
                    Registry<Structure> sReg = sm.registryAccess().registry(Registries.STRUCTURE).orElse(null);
                    boolean anyDeepCapable = false;
                    for (Structure s : chunk.getAllReferences().keySet()) {
                        if (!isSurfaceOnly(sReg, s)) {
                            anyDeepCapable = true;
                            break;
                        }
                    }
                    if (!anyDeepCapable) return false;

                    List<StructureStart> refs = sm.startsForStructure(chunk.getPos(), s -> !isSurfaceOnly(sReg, s));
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
            synchronized (SLEEP_LOCK) {
                WORLD_META.clear();
                SLEEPING_INDEX.clear();
                sleepingCount = 0;
                MAX_CRUST_Y.set(48);
                ACTIVE_RUNTIME_SLEEP = false;
            }
        }
    }

    /* =========================================================================
     * 2. GEO-WAKE SCHEDULER v7.0
     *    - Deferred PENDING_TRIGGERS (no Beardifier sync load inside Level.setBlock!)
     *    - Bounded READY (MAX_READY=32) + unloaded drops don't burn wake budget
     *    - Full-height NoiseChunk for accurate Aquifers + Y=0..7 deepslate blend
     *    - Uncapped light/fluid collection + border/crust air checks + ore-replay lights
     *    - Global FeatureSorter index in replayUndergroundOres
     * ========================================================================= */
    public static final class GeoWakeScheduler {
        public static final ThreadLocal<Integer> WAKE_REPLAY_MAX_Y = new ThreadLocal<>();
        private static final ThreadLocal<List<BlockPos>> TL_WAKE_LIGHTS = new ThreadLocal<>();
        private static final int MAX_READY = 32;
        private static final int MAX_PENDING_TRIGGERS = 512;

        private record WakeTask(ResourceKey<Level> dim, int cx, int cz, int crustBottomY, Beardifier beard) { }
        private record WakeResult(ResourceKey<Level> dim, int cx, int cz, int crustBottomY,
                                  int minSec, BlockState[][] sections, long nanos) { }

        private static final Set<GeoSleepEngine.GeoKey> QUEUED = ConcurrentHashMap.newKeySet();
        private static final Set<GeoSleepEngine.GeoKey> PENDING_SET = ConcurrentHashMap.newKeySet();
        private static final ConcurrentLinkedQueue<GeoSleepEngine.GeoKey> PENDING_TRIGGERS = new ConcurrentLinkedQueue<>();
        private static final ConcurrentLinkedQueue<WakeResult> READY = new ConcurrentLinkedQueue<>();
        private static final AtomicInteger IN_FLIGHT = new AtomicInteger(0);
        private static final ResourceLocation BEDROCK_FLOOR_ID = ResourceLocation.withDefaultNamespace("bedrock_floor");
        private static final ResourceLocation DEEPSLATE_ID = ResourceLocation.withDefaultNamespace("deepslate");
        private static int scanTickCounter = 0;

        public static void recordWakeLight(BlockPos pos) {
            List<BlockPos> list = TL_WAKE_LIGHTS.get();
            if (list != null) list.add(pos.immutable());
        }

        public static void reset() {
            QUEUED.clear();
            PENDING_SET.clear();
            PENDING_TRIGGERS.clear();
            READY.clear();
            IN_FLIGHT.set(0);
            scanTickCounter = 0;
        }

        public static void clearPending() {
            PENDING_SET.clear();
            PENDING_TRIGGERS.clear();
            READY.clear();
            QUEUED.clear();
            IN_FLIGHT.set(0);
        }

        public static int wakeRadius(ServerLevel level, int centerCx, int centerCz, int radius) {
            int count = 0;
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (enqueuePending(level.dimension(), centerCx + dx, centerCz + dz)) count++;
                }
            }
            return count;
        }

        public static int wakeAllLoaded(ServerLevel level) {
            Set<Long> set = GeoSleepEngine.SLEEPING_INDEX.get(level.dimension());
            if (set == null || set.isEmpty()) return 0;
            int count = 0;
            for (Long posLong : set) {
                int cx = ChunkPos.getX(posLong);
                int cz = ChunkPos.getZ(posLong);
                if (level.getChunkSource().getChunkNow(cx, cz) != null
                        && enqueuePending(level.dimension(), cx, cz)) {
                    count++;
                }
            }
            return count;
        }

        public static void maybeTriggerNear(ServerLevel level, int bx, int by, int bz, boolean recordEdit) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.geoSleepEnabled || !FoliosChunkConcorde1.SERVER_STARTED) return;
            int cx = bx >> 4, cz = bz >> 4;
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(level.dimension(), ChunkPos.asLong(cx, cz));
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
            if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return;
            if (recordEdit && by <= meta.crustBottomY + 16) {
                meta.recordEdit(BlockPos.asLong(bx, by, bz));
            }
            if (by <= meta.crustBottomY + cfg.wakeTriggerDistance) {
                wakeRadius(level, cx, cz, cfg.wakeRadiusChunks);
            }
        }

        private static boolean enqueuePending(ResourceKey<Level> dim, int cx, int cz) {
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(dim, ChunkPos.asLong(cx, cz));
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
            if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return false;
            if (QUEUED.contains(key)) return false;
            if (PENDING_SET.size() >= MAX_PENDING_TRIGGERS) return false;
            if (!PENDING_SET.add(key)) return false;
            PENDING_TRIGGERS.add(key);
            return true;
        }

        private static void drainPending(MinecraftServer srv) {
            int maxSubmit = Math.max(0, MAX_READY - IN_FLIGHT.get());
            while (maxSubmit > 0) {
                GeoSleepEngine.GeoKey key = PENDING_TRIGGERS.poll();
                if (key == null) break;
                PENDING_SET.remove(key);
                ServerLevel level = srv.getLevel(key.dim());
                if (level == null) continue;
                if (queueOneMainThread(level, ChunkPos.getX(key.pos()), ChunkPos.getZ(key.pos()))) {
                    maxSubmit--;
                }
            }
        }

        private static boolean queueOneMainThread(ServerLevel level, int cx, int cz) {
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(level.dimension(), ChunkPos.asLong(cx, cz));
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
            if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return false;
            if (level.getChunkSource().getChunkNow(cx, cz) == null) return false;
            if (!QUEUED.add(key)) return false;

            Beardifier beard;
            try {
                beard = Beardifier.forStructuresInChunk(level.structureManager(), new ChunkPos(cx, cz));
            } catch (Throwable ignored) {
                QUEUED.remove(key);
                return false;
            }

            IN_FLIGHT.incrementAndGet();
            ConcordeTelemetry.geoWakeQueued.increment();
            WakeTask task = new WakeTask(level.dimension(), cx, cz, meta.crustBottomY, beard);
            if (!ConcordeFlow.submitWake(() -> runWakeAsync(level, task, key))) {
                IN_FLIGHT.decrementAndGet();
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
                if (!FoliosChunkConcorde1.SERVER_STARTED || task.beard == null
                        || !(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator nbg)) {
                    IN_FLIGHT.decrementAndGet();
                    QUEUED.remove(key);
                    return;
                }
                NoiseGeneratorSettings baseCfg = nbg.generatorSettings().value();
                NoiseSettings ns = baseCfg.noiseSettings();
                int cellH = ns.getCellHeight();
                int cellW = ns.getCellWidth();
                int worldMinY = ns.minY();
                int cellMinY = Mth.floorDiv(worldMinY, cellH);
                int cellCountY = Mth.floorDiv(ns.height(), cellH);
                int cellCountXZ = 16 / cellW;

                // Keep FULL-HEIGHT NoiseChunk so Aquifer / preliminarySurfaceLevel match vanilla!
                ChunkPos cp = new ChunkPos(task.cx, task.cz);
                Registry<Biome> biomeReg = level.registryAccess().registryOrThrow(Registries.BIOME);
                ProtoChunk scratch = new ProtoChunk(cp, UpgradeData.EMPTY, level, biomeReg, null);
                RandomState rs = level.getChunkSource().randomState();
                Aquifer.FluidPicker picker = makeDimensionSafeFluidPicker(baseCfg, worldMinY);

                NoiseChunk nc = NoiseChunk.forChunk(scratch, rs, task.beard, baseCfg, picker, Blender.empty());
                int minX = cp.getMinBlockX();
                int minZ = cp.getMinBlockZ();
                int minSec = level.getMinSection();
                int crustMaxY = task.crustBottomY - 1;
                int crustSecIdx = Math.max(0, level.getSectionIndex(crustMaxY));
                int maxCy = Math.min(cellCountY - 1, Mth.floorDiv(crustMaxY, cellH) - cellMinY);
                int secCount = crustSecIdx + 1;
                BlockState[][] out = new BlockState[secCount][];
                BlockState defBlock = baseCfg.defaultBlock();
                boolean isStone = defBlock.is(Blocks.STONE);
                BlockState deepBlock = isStone ? Blocks.DEEPSLATE.defaultBlockState() : defBlock;
                BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
                PositionalRandomFactory bedFactory = rs.getOrCreateRandomFactory(BEDROCK_FLOOR_ID);
                PositionalRandomFactory deepFactory = rs.getOrCreateRandomFactory(DEEPSLATE_ID);

                try {
                    nc.initializeForFirstCellX();
                    NoiseChunkAccess acc = (NoiseChunkAccess) (Object) nc;
                    for (int cx = 0; cx < cellCountXZ; cx++) {
                        nc.advanceCellX(cx);
                        for (int cz = 0; cz < cellCountXZ; cz++) {
                            for (int cy = maxCy; cy >= 0; cy--) {
                                nc.selectCellYZ(cy, cz);
                                int baseY = (cellMinY + cy) * cellH;
                                for (int dy = cellH - 1; dy >= 0; dy--) {
                                    int wy = baseY + dy;
                                    // Strictly < crustBottomY (never overwrite already-generated crustBottomY!)
                                    if (wy >= task.crustBottomY) continue;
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
                                                if (st == null) st = defBlock;
                                                if (isStone && st == defBlock) {
                                                    if (wy <= 0) {
                                                        st = deepBlock;
                                                    } else if (wy < 8
                                                            && deepFactory.at(wx, wy, wz).nextFloat()
                                                            < (float) Mth.map(wy, 0, 8, 1.0, 0.0)) {
                                                        st = deepBlock;
                                                    }
                                                }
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
                IN_FLIGHT.decrementAndGet();
                ConcordeTelemetry.fallbackErrors.increment();
                FoliosChunkConcorde1.LOG.warn("[Concorde v7.0] Wake failed for ({}, {}): {}", task.cx, task.cz, t.toString());
                QUEUED.remove(key);
            }
        }

        public static void onServerTick(MinecraftServer srv) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.geoSleepEnabled || !FoliosChunkConcorde1.SERVER_STARTED) return;

            if (++scanTickCounter >= 10 && srv.getPlayerCount() > 0) {
                scanTickCounter = 0;
                for (ServerPlayer player : srv.getPlayerList().getPlayers()) {
                    ServerLevel sl = player.serverLevel();
                    maybeTriggerNear(sl, player.getBlockX(), player.getBlockY(), player.getBlockZ(), false);
                }
            }

            drainPending(srv);

            int budget = cfg.wakeCommitsPerTick;
            WakeResult res;
            while (budget > 0 && (res = READY.poll()) != null) {
                if (commitWake(srv, res)) {
                    budget--;
                }
            }
        }

        private static boolean commitWake(MinecraftServer srv, WakeResult res) {
            GeoSleepEngine.GeoKey key = new GeoSleepEngine.GeoKey(res.dim, ChunkPos.asLong(res.cx, res.cz));
            try {
                ServerLevel level = srv.getLevel(res.dim);
                if (level == null) return false;
                LevelChunk chunk = level.getChunkSource().getChunkNow(res.cx, res.cz);
                if (chunk == null) return false; // Unloaded: do not consume tick budget!
                GeoSleepEngine.GeoMeta meta = GeoSleepEngine.WORLD_META.get(key);
                if (meta == null || meta.state != GeoSleepEngine.STATE_SLEEPING) return false;

                LongOpenHashSet edits = meta.snapshotEdits();
                LevelLightEngine light = level.getLightEngine();
                int minX = chunk.getPos().getMinBlockX();
                int minZ = chunk.getPos().getMinBlockZ();
                ArrayList<BlockPos> lightChecks = new ArrayList<>(256);
                ArrayList<BlockPos> fluids = new ArrayList<>(128);
                BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();

                for (int sy = 0; sy < res.sections.length; sy++) {
                    BlockState[] arr = res.sections[sy];
                    if (arr == null) continue;
                    LevelChunkSection sec = chunk.getSection(sy);
                    int baseY = (res.minSec + sy) << 4;
                    boolean touched = false;
                    for (int ly = 0; ly < 16; ly++) {
                        int wy = baseY + ly;
                        if (wy >= res.crustBottomY) break;
                        int yOff = ly << 8;
                        for (int lz = 0; lz < 16; lz++) {
                            int zOff = yOff | (lz << 4);
                            int wz = minZ + lz;
                            boolean onZBorder = (lz == 0 || lz == 15);
                            for (int lx = 0; lx < 16; lx++) {
                                BlockState next = arr[zOff | lx];
                                if (next == null) continue;
                                int wx = minX + lx;
                                if (edits != null && edits.contains(BlockPos.asLong(wx, wy, wz))) continue;
                                BlockState cur = sec.getBlockState(lx, ly, lz);
                                if (!GeoSleepEngine.isUntouchedStratum(cur) || cur == next) continue;
                                sec.setBlockState(lx, ly, lz, next, false);
                                touched = true;
                                mp.set(wx, wy, wz);
                                boolean isBorderAir = next.isAir()
                                        && (wy == res.crustBottomY - 1 || lx == 0 || lx == 15 || onZBorder);
                                if (isBorderAir || next.getLightEmission(level, mp) > 0) {
                                    lightChecks.add(mp.immutable());
                                }
                                if (!next.getFluidState().isEmpty()) {
                                    fluids.add(mp.immutable());
                                }
                            }
                        }
                    }
                    if (touched) {
                        light.updateSectionStatus(SectionPos.of(chunk.getPos(), res.minSec + sy), sec.hasOnlyAir());
                    }
                }

                chunk.setUnsaved(true);
                // Only mark STATE_AWAKE AFTER sections committed cleanly!
                meta.state = GeoSleepEngine.STATE_AWAKE;
                GeoSleepEngine.indexSleeping(res.dim, key.pos(), false);

                TL_WAKE_LIGHTS.set(lightChecks);
                try {
                    replayUndergroundOres(level, chunk, res.crustBottomY);
                } finally {
                    TL_WAKE_LIGHTS.remove();
                }

                for (int i = 0; i < lightChecks.size(); i++) {
                    light.checkBlock(lightChecks.get(i));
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
                return true;
            } finally {
                IN_FLIGHT.decrementAndGet();
                QUEUED.remove(key);
            }
        }

        private static void replayUndergroundOres(ServerLevel level, LevelChunk chunk, int crustBottomY) {
            WAKE_REPLAY_MAX_Y.set(crustBottomY - 1);
            try {
                if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator nbg)) return;
                // Only run if all 8 neighbors are already loaded (avoids sync chunk loads on main thread!).
                ChunkPos cp = chunk.getPos();
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) continue;
                        if (level.getChunkSource().getChunkNow(cp.x + dx, cp.z + dz) == null) return;
                    }
                }
                List<FeatureSorter.StepFeatureData> steps = ((ChunkGeneratorAccessor) nbg).concorde$getFeaturesPerStep().get();
                int oreStep = GenerationStep.Decoration.UNDERGROUND_ORES.ordinal();
                if (oreStep >= steps.size()) return;
                FeatureSorter.StepFeatureData stepData = steps.get(oreStep);

                Set<Holder<Biome>> biomeSet = new HashSet<>(8);
                int maxSec = Math.max(0, level.getSectionIndex(crustBottomY - 1));
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        LevelChunk nc = level.getChunkSource().getChunkNow(cp.x + dx, cp.z + dz);
                        if (nc == null) continue;
                        LevelChunkSection[] secs = nc.getSections();
                        int lim = (dx == 0 && dz == 0) ? Math.min(maxSec, secs.length - 1) : secs.length - 1;
                        for (int sy = 0; sy <= lim; sy++) {
                            LevelChunkSection sec = secs[sy];
                            if (sec != null) sec.getBiomes().getAll(biomeSet::add);
                        }
                    }
                }
                if (biomeSet.isEmpty()) return;

                BlockPos origin = cp.getWorldPosition();
                WorldgenRandom rng = new WorldgenRandom(new XoroshiroRandomSource(0L));
                long decoSeed = rng.setDecorationSeed(level.getSeed(), origin.getX(), origin.getZ());
                int totalFeatures = stepData.features().size();
                boolean[] seen = new boolean[totalFeatures];
                for (Holder<Biome> bh : biomeSet) {
                    var stepList = bh.value().getGenerationSettings().features();
                    if (oreStep >= stepList.size()) continue;
                    for (Holder<PlacedFeature> pfh : stepList.get(oreStep)) {
                        int gIdx = stepData.indexMapping().applyAsInt(pfh.value());
                        if (gIdx >= 0 && gIdx < totalFeatures) seen[gIdx] = true;
                    }
                }
                for (int gIdx = 0; gIdx < totalFeatures; gIdx++) {
                    if (!seen[gIdx]) continue;
                    rng.setFeatureSeed(decoSeed, gIdx, oreStep);
                    stepData.features().get(gIdx).placeWithBiomeCheck(level, nbg, rng, origin);
                }
            } catch (Throwable t) {
                ConcordeTelemetry.fallbackErrors.increment();
            } finally {
                WAKE_REPLAY_MAX_Y.remove();
            }
        }
    }

    /* =========================================================================
     * 3. FAST CHUNK NBT v7.0
     *    - Removes pc.get(0,0,0) double-unpack
     *    - Flat AtomicReferenceArray<StringTag> indexed by biome ID (no toString()/CHM!)
     *    - Preserves pack() ThreadingDetector & .copy() safety
     * ========================================================================= */
    public static final class FastChunkNbt {
        private static volatile AtomicReferenceArray<CompoundTag> STATE_TAG_ARRAY;
        private static volatile AtomicReferenceArray<StringTag> BIOME_TAG_ARRAY;
        private static volatile IdMap<Holder<Biome>> CACHED_BIOME_IDS;

        public static void bindServer(MinecraftServer srv) {
            if (srv == null) {
                CACHED_BIOME_IDS = null;
                BIOME_TAG_ARRAY = null;
            } else {
                IdMap<Holder<Biome>> ids = srv.registryAccess().registryOrThrow(Registries.BIOME).asHolderIdMap();
                CACHED_BIOME_IDS = ids;
                BIOME_TAG_ARRAY = ids.size() > 0 ? new AtomicReferenceArray<>(ids.size()) : null;
            }
            int regSize = Block.BLOCK_STATE_REGISTRY.size();
            STATE_TAG_ARRAY = regSize > 0 ? new AtomicReferenceArray<>(regSize) : null;
        }

        public static void clearCaches() {
            int regSize = Block.BLOCK_STATE_REGISTRY.size();
            STATE_TAG_ARRAY = regSize > 0 ? new AtomicReferenceArray<>(regSize) : null;
            IdMap<Holder<Biome>> ids = CACHED_BIOME_IDS;
            BIOME_TAG_ARRAY = (ids != null && ids.size() > 0) ? new AtomicReferenceArray<>(ids.size()) : null;
        }

        private static CompoundTag buildStateTag(BlockState state) {
            if (state.getValues().isEmpty()) {
                CompoundTag built = new CompoundTag();
                ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                built.putString("Name", id.toString());
                return built;
            }
            return NbtUtils.writeBlockState(state);
        }

        private static CompoundTag templateFor(BlockState state) {
            AtomicReferenceArray<CompoundTag> arr = STATE_TAG_ARRAY;
            int id = Block.BLOCK_STATE_REGISTRY.getId(state);
            if (arr != null && id >= 0 && id < arr.length()) {
                CompoundTag cached = arr.get(id);
                if (cached != null) return cached;
                CompoundTag built = buildStateTag(state);
                arr.compareAndSet(id, null, built);
                return built;
            }
            return buildStateTag(state);
        }

        private static StringTag biomeTagFor(IdMap<Holder<Biome>> ids, Holder<Biome> holder) {
            Optional<ResourceKey<Biome>> key = holder.unwrapKey();
            if (key.isEmpty()) return null;
            AtomicReferenceArray<StringTag> arr = BIOME_TAG_ARRAY;
            int id = ids.getId(holder);
            if (arr != null && id >= 0 && id < arr.length()) {
                StringTag cached = arr.get(id);
                if (cached != null) return cached;
                StringTag built = StringTag.valueOf(key.get().location().toString());
                arr.compareAndSet(id, null, built);
                return built;
            }
            return StringTag.valueOf(key.get().location().toString());
        }

        @SuppressWarnings("unchecked")
        public static <A> DataResult<Tag> tryEncodePalettedContainer(Codec<A> codec, A value) {
            if (!(value instanceof PalettedContainer<?> pc)) return null;
            try {
                // Use explicit pack() so ThreadingDetector catches any concurrent writes safely!
                // Check block states first via registry codec check or unpacked palette element.
                PalettedContainer<Object> anyPc = (PalettedContainer<Object>) pc;
                // Only safe for standard chunk codecs (checked via known strategy size in ChunkSerializer).
                PalettedContainerRO.PackedData<BlockState> blockTest = null;
                Object first = pc.get(0, 0, 0);
                if (first instanceof BlockState) {
                    blockTest = ((PalettedContainer<BlockState>) pc)
                            .pack(Block.BLOCK_STATE_REGISTRY, PalettedContainer.Strategy.SECTION_STATES);
                    List<BlockState> entries = blockTest.paletteEntries();
                    if (entries.isEmpty()) return null;
                    CompoundTag out = new CompoundTag();
                    ListTag paletteTag = new ListTag();
                    for (int i = 0; i < entries.size(); i++) {
                        paletteTag.add(templateFor(entries.get(i)).copy());
                    }
                    out.put("palette", paletteTag);
                    Optional<LongStream> storage = blockTest.storage();
                    if (entries.size() > 1 && storage.isPresent()) {
                        out.putLongArray("data", storage.get().toArray());
                    }
                    ConcordeTelemetry.directNbtSections.increment();
                    return DataResult.success(out);
                }
                if (first instanceof Holder<?> h) {
                    Optional<? extends ResourceKey<?>> key = h.unwrapKey();
                    if (key.isEmpty() || !key.get().registry().equals(Registries.BIOME.location())) return null;
                    IdMap<Holder<Biome>> biomeIds = CACHED_BIOME_IDS;
                    if (biomeIds == null) return null;
                    PalettedContainerRO.PackedData<Holder<Biome>> packed = ((PalettedContainer<Holder<Biome>>) pc)
                            .pack(biomeIds, PalettedContainer.Strategy.SECTION_BIOMES);
                    List<Holder<Biome>> entries = packed.paletteEntries();
                    if (entries.isEmpty()) return null;
                    CompoundTag out = new CompoundTag();
                    ListTag paletteTag = new ListTag();
                    for (int i = 0; i < entries.size(); i++) {
                        StringTag tag = biomeTagFor(biomeIds, entries.get(i));
                        if (tag == null) return null;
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
     * 4. SLIPSTREAM I/O v7.0
     *    - Single monotonic RegionState map (MISSING -> EXISTS, never backwards!)
     *    - Per-folder AtomicLong WRITE_GEN kills read/write TOCTOU poisoning
     *    - DirectPooledDeflaterOut (pooled inBuf + outBuf — kills 24KB/chunk leak!)
     *    - Owner-thread guard + def.end() cleanup + IOOB validation
     *    - Custom root NBT key safety in shouldSkipEmptyStorageWrite
     *    - Sustained-burst pregenMode=auto detection + hoisted Direction[]
     * ========================================================================= */
    public static final class SlipstreamIO {
        @FunctionalInterface
        public interface RegionLookup {
            RegionFile get(ChunkPos pos) throws IOException;
        }

        private static final byte STATE_MISSING = 1;
        private static final byte STATE_EXISTS = 2;
        private static final Direction[] DIRS = Direction.values();

        private static final AtomicLong LAST_PREGEN_SIGNAL_NS = new AtomicLong(0L);
        private static final AtomicLong BURST_WINDOW_START_NS = new AtomicLong(0L);
        private static final AtomicInteger BURST_COUNT = new AtomicInteger(0);
        private static final long PREGEN_TIMEOUT_NS = TimeUnit.SECONDS.toNanos(10);
        private static final long BURST_WINDOW_NS = TimeUnit.SECONDS.toNanos(2);
        private static final int BURST_THRESHOLD = 4;
        private static volatile boolean pregenActive = false;
        private static volatile boolean cruiseActiveAny = false;
        private static volatile boolean shuttingDown = false;
        public static void setShuttingDown(boolean v) { shuttingDown = v; }

        private static final Set<WeakReference<Deflater>> ALL_DEFLATERS =
                Collections.newSetFromMap(new ConcurrentHashMap<>());
        private static final ThreadLocal<Deflater> TL_DEFLATER = ThreadLocal.withInitial(() -> {
            Deflater d = new Deflater(ConcordeConfig.current().deflateLevel);
            ALL_DEFLATERS.add(new WeakReference<>(d));
            return d;
        });
        private static final ThreadLocal<byte[]> TL_IN_BUF = ThreadLocal.withInitial(() -> new byte[8192]);
        private static final ThreadLocal<byte[]> TL_OUT_BUF = ThreadLocal.withInitial(() -> new byte[8192]);
        private static final ThreadLocal<Integer> TL_LVL = ThreadLocal.withInitial(
                () -> ConcordeConfig.current().deflateLevel);
        private static final ThreadLocal<Boolean> TL_IN_USE = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private static final ThreadLocal<BlockPos.MutableBlockPos> TL_MPOS =
                ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

        private static final ConcurrentHashMap<Path, ConcurrentHashMap<Long, Byte>> REGION_STATES =
                new ConcurrentHashMap<>();
        private static final ConcurrentHashMap<Path, Set<Long>> NEGATIVE_READS = new ConcurrentHashMap<>();
        private static final ConcurrentHashMap<Path, AtomicLong> WRITE_GENS = new ConcurrentHashMap<>();
        private static final int MAX_NEG_PER_FOLDER = 16_384;
        private static final Object COMP_LOCK = new Object();

        public static long captureWriteGen(Path folder) {
            if (folder == null) return 0L;
            return WRITE_GENS.computeIfAbsent(folder, k -> new AtomicLong(0L)).get();
        }

        public static void bumpWriteGen(Path folder) {
            if (folder == null) return;
            WRITE_GENS.computeIfAbsent(folder, k -> new AtomicLong(0L)).incrementAndGet();
        }

        public static void resetState() {
            ConfigSnapshot cfg = ConcordeConfig.current();
            boolean forcedOn = cfg.enabled && cfg.pregenMode.equals("on");
            pregenActive = forcedOn;
            cruiseActiveAny = forcedOn && cfg.cruiseMode
                    && FoliosChunkConcorde1.ACTIVE_SERVER != null
                    && FoliosChunkConcorde1.ACTIVE_SERVER.getPlayerCount() == 0;
            LAST_PREGEN_SIGNAL_NS.set(0L);
            BURST_WINDOW_START_NS.set(0L);
            BURST_COUNT.set(0);
            shuttingDown = false;
            clearRegionCaches();
            GeoSleepEngine.refreshActiveRuntimeSleep();
        }

        public static void clearRegionCaches() {
            REGION_STATES.clear();
            NEGATIVE_READS.clear();
            WRITE_GENS.clear();
        }

        public static void clear() {
            GeoSleepEngine.clear();
            clearRegionCaches();
            FastChunkNbt.clearCaches();
            for (WeakReference<Deflater> ref : ALL_DEFLATERS) {
                Deflater d = ref.get();
                if (d != null) {
                    try { d.end(); } catch (Throwable ignored) { }
                }
            }
            ALL_DEFLATERS.clear();
        }

        public static void notePregenActivity() {
            long now = System.nanoTime();
            long start = BURST_WINDOW_START_NS.get();
            if (now - start > BURST_WINDOW_NS) {
                BURST_WINDOW_START_NS.set(now);
                BURST_COUNT.set(1);
                return;
            }
            if (BURST_COUNT.incrementAndGet() >= BURST_THRESHOLD) {
                LAST_PREGEN_SIGNAL_NS.set(now);
            }
        }

        public static String stateLabel() {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (cfg.pregenMode.equals("off")) return "OFF";
            if (pregenActive) {
                return (FoliosChunkConcorde1.ACTIVE_SERVER != null
                        && FoliosChunkConcorde1.ACTIVE_SERVER.getPlayerCount() == 0) ? "CRUISE" : "ACTIVE";
            }
            return "IDLE";
        }

        public static void onServerTick(MinecraftServer srv) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            boolean forcedOn = cfg.pregenMode.equals("on");
            boolean forcedOff = cfg.pregenMode.equals("off");
            long last = LAST_PREGEN_SIGNAL_NS.get();
            boolean recent = last != 0L && (System.nanoTime() - last) < PREGEN_TIMEOUT_NS;
            pregenActive = cfg.enabled && !forcedOff && (forcedOn || recent);
            cruiseActiveAny = cfg.enabled && cfg.cruiseMode
                    && pregenActive && srv.getPlayerCount() == 0;
            GeoSleepEngine.refreshActiveRuntimeSleep();
        }

        public static boolean isCruiseActiveAny() {
            return cruiseActiveAny;
        }

        public static boolean isCruiseActive(ServerLevel level) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            return cfg.enabled && cfg.cruiseMode
                    && pregenActive && level.getServer().getPlayerCount() == 0;
        }

        public static boolean regionFileExistsCached(Path folder, ChunkPos pos) {
            if (folder == null) return false;
            long rKey = ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ());
            ConcurrentHashMap<Long, Byte> map = REGION_STATES.computeIfAbsent(folder, k -> new ConcurrentHashMap<>());
            Byte st = map.get(rKey);
            if (st != null) return st == STATE_EXISTS;
            boolean exists = Files.exists(folder.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca"));
            if (exists) {
                map.put(rKey, STATE_EXISTS);
                return true;
            }
            // Only record MISSING if no concurrent write already flipped it to EXISTS!
            map.putIfAbsent(rKey, STATE_MISSING);
            return map.get(rKey) == STATE_EXISTS;
        }

        public static void markRegionExists(Path folder, ChunkPos pos) {
            if (folder == null) return;
            long rKey = ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ());
            REGION_STATES.computeIfAbsent(folder, k -> new ConcurrentHashMap<>()).put(rKey, STATE_EXISTS);
            bumpWriteGen(folder);
        }

        public static void applyCompressionMode(String mode) {
            synchronized (COMP_LOCK) {
                try {
                    RegionFileVersion.configure(mode.equals("lz4") ? "lz4" : "deflate");
                } catch (Throwable t) {
                    FoliosChunkConcorde1.LOG.warn("[Concorde v7.0] Compression configure fallback: {}", t.toString());
                }
            }
        }

        public static OutputStream wrapFastDeflate(OutputStream out) {
            int want = ConcordeConfig.current().deflateLevel;
            ConcordeTelemetry.deflateChunks.increment();
            if (shuttingDown || Boolean.TRUE.equals(TL_IN_USE.get())) {
                return new DirectPooledDeflaterOut(out, new Deflater(want), new byte[8192], new byte[8192], false, null);
            }
            Deflater def = TL_DEFLATER.get();
            try {
                if (TL_LVL.get() != want) { def.setLevel(want); TL_LVL.set(want); }
                def.reset();
            } catch (Throwable t) {
                TL_DEFLATER.remove();
                TL_LVL.remove();
                return new DirectPooledDeflaterOut(out, new Deflater(want), new byte[8192], new byte[8192], false, null);
            }
            byte[] inBuf = TL_IN_BUF.get();
            byte[] outBuf = TL_OUT_BUF.get();
            DirectPooledDeflaterOut stream = new DirectPooledDeflaterOut(out, def, inBuf, outBuf, true, Thread.currentThread());
            TL_IN_USE.set(Boolean.TRUE);
            return stream;
        }

        /**
         * Zero-allocation pooled Deflater OutputStream (reuses BOTH 8KB input and 8KB output buffers;
         * avoids JDK DeflaterOutputStream's hidden new byte[8192] allocation on every chunk save!).
         */
        static final class DirectPooledDeflaterOut extends OutputStream {
            private final OutputStream out;
            private final Deflater def;
            private final byte[] inBuf;
            private final byte[] outBuf;
            private final boolean isPooled;
            private final Thread owner;
            private int inPos;
            private boolean closed;

            DirectPooledDeflaterOut(OutputStream out, Deflater def, byte[] inBuf, byte[] outBuf,
                                    boolean isPooled, Thread owner) {
                this.out = out;
                this.def = def;
                this.inBuf = inBuf;
                this.outBuf = outBuf;
                this.isPooled = isPooled;
                this.owner = owner;
            }

            private void drain() throws IOException {
                while (!def.needsInput()) {
                    int n = def.deflate(outBuf, 0, outBuf.length);
                    if (n > 0) out.write(outBuf, 0, n);
                    else break;
                }
            }

            private void flushIn() throws IOException {
                if (inPos > 0) {
                    def.setInput(inBuf, 0, inPos);
                    inPos = 0;
                    drain();
                }
            }

            @Override
            public void write(int b) throws IOException {
                if (closed) throw new IOException("Stream closed");
                if (inPos >= inBuf.length) flushIn();
                inBuf[inPos++] = (byte) b;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (closed) throw new IOException("Stream closed");
                if (b == null) throw new NullPointerException();
                if (off < 0 || len < 0 || len > b.length - off) {
                    throw new IndexOutOfBoundsException();
                }
                if (len == 0) return;
                if (len >= inBuf.length) {
                    flushIn();
                    def.setInput(b, off, len);
                    drain();
                    return;
                }
                if (len > inBuf.length - inPos) flushIn();
                System.arraycopy(b, off, inBuf, inPos, len);
                inPos += len;
            }

            @Override
            public void flush() throws IOException {
                if (closed) return;
                flushIn();
                out.flush();
            }

            @Override
            public void close() throws IOException {
                if (closed) return;
                closed = true;
                try {
                    flushIn();
                    def.finish();
                    while (!def.finished()) {
                        int n = def.deflate(outBuf, 0, outBuf.length);
                        if (n > 0) out.write(outBuf, 0, n);
                        else if (def.needsInput()) break;
                    }
                    out.flush();
                    out.close();
                } finally {
                    if (isPooled && Thread.currentThread() == owner) {
                        try { def.reset(); } catch (Throwable ig) { TL_DEFLATER.remove(); TL_LVL.remove(); try { def.end(); } catch (Throwable i2) {} } finally { TL_IN_USE.set(Boolean.FALSE); }
                    } else {
                        try { def.end(); } catch (Throwable ig) {}
                    }
                }
            }
        }

        public static boolean isKnownMissing(Path folder, ChunkPos pos) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.negativeReadCache || folder == null) return false;
            ConcurrentHashMap<Long, Byte> states = REGION_STATES.get(folder);
            if (states != null) {
                Byte st = states.get(ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ()));
                if (st != null && st == STATE_MISSING) {
                    ConcordeTelemetry.negativeReadHits.increment();
                    return true;
                }
            }
            Set<Long> set = NEGATIVE_READS.get(folder);
            if (set != null && set.contains(pos.toLong())) {
                ConcordeTelemetry.negativeReadHits.increment();
                return true;
            }
            return false;
        }

        public static void markMissing(Path folder, ChunkPos pos, long seenWriteGen) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.negativeReadCache || folder == null) return;
            // Abort if ANY write happened on this folder while read() was in flight!
            if (captureWriteGen(folder) != seenWriteGen) return;
            if (!regionFileExistsCached(folder, pos)) return; // Already tracked at region level.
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
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.skipEmptyPoiEntities || folder == null || tag == null) {
                return false;
            }
            Path namePath = folder.getFileName();
            if (namePath == null) return false;
            String fn = namePath.toString();
            boolean isEnt = fn.equalsIgnoreCase("entities");
            boolean isPoi = fn.equalsIgnoreCase("poi");
            if (!isEnt && !isPoi) return false;

            // Preserve writes if ANY unexpected custom modded root NBT keys exist!
            if (isEnt) {
                for (String k : tag.getAllKeys()) {
                    if (!k.equals("DataVersion") && !k.equals("Position") && !k.equals("Entities")) return false;
                }
                if (tag.contains("Entities", Tag.TAG_LIST) && !tag.getList("Entities", Tag.TAG_COMPOUND).isEmpty()) {
                    return false;
                }
            } else {
                for (String k : tag.getAllKeys()) {
                    if (!k.equals("DataVersion") && !k.equals("Sections")) return false;
                }
                if (tag.contains("Sections", Tag.TAG_COMPOUND) && !tag.getCompound("Sections").isEmpty()) {
                    return false;
                }
            }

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
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.fluidSkip) return false;
            if (fluid != Fluids.WATER && fluid != Fluids.LAVA) return false;
            FluidState self = level.getFluidState(pos);
            if (!self.isSource() || self.getType() != fluid) return false;
            BlockPos.MutableBlockPos mp = TL_MPOS.get();
            for (Direction dir : DIRS) {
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
     * 5. CONCORDE FLOW v7.0
     *    - Lazy bounded queues, allowCoreThreadTimeOut, clean shutdown drain
     * ========================================================================= */
    public static final class ConcordeFlow {
        private static volatile boolean stopping = false;
        private static volatile ExecutorService WAKE_EXEC;
        private static volatile ThreadPoolExecutor WORLDGEN_EXEC;
        private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);

        private static int computeWgThreads(ConfigSnapshot cfg) {
            int cores = Runtime.getRuntime().availableProcessors();
            long maxHeap = FoliosChunkConcorde1.maxHeapMB();
            if (cores <= 1 || maxHeap < 2500L) return 0;
            int target = cfg.parallelMaxThreads > 0 ? cfg.parallelMaxThreads : Math.max(2, cores);
            return Math.min(16, Math.max(2, target));
        }

        public static Executor worldgenExecutor() {
            if (stopping) return null;
            ThreadPoolExecutor ex = WORLDGEN_EXEC;
            if (ex != null && !ex.isShutdown()) return ex;
            synchronized (ConcordeFlow.class) {
                if (stopping) return null;
                ex = WORLDGEN_EXEC;
                if (ex == null || ex.isShutdown()) {
                    int n = computeWgThreads(ConcordeConfig.current());
                    if (n <= 0) return null;
                    int qCap = Math.max(64, n * 64);
                    ThreadPoolExecutor created = new ThreadPoolExecutor(
                            n, n, 30L, TimeUnit.SECONDS,
                            new ArrayBlockingQueue<>(qCap),
                            r -> {
                                Thread t = new Thread(r, "Concorde-Gen-" + WORKER_SEQ.getAndIncrement());
                                t.setDaemon(true);
                                t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                                return t;
                            },
                            new ThreadPoolExecutor.AbortPolicy());
                    created.allowCoreThreadTimeOut(true);
                    WORLDGEN_EXEC = created;
                    ex = created;
                }
                return ex;
            }
        }

        public static boolean submitWake(Runnable r) {
            if (stopping) return false;
            ExecutorService ex = WAKE_EXEC;
            if (ex == null || ex.isShutdown()) {
                synchronized (ConcordeFlow.class) {
                    if (stopping) return false;
                    ex = WAKE_EXEC;
                    if (ex == null || ex.isShutdown()) {
                        ex = new ThreadPoolExecutor(
                                1, 1, 30L, TimeUnit.SECONDS,
                                new LinkedBlockingQueue<>(256),
                                task -> {
                                    Thread t = new Thread(task, "Concorde-Wake");
                                    t.setDaemon(true);
                                    t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
                                    return t;
                                },
                                new ThreadPoolExecutor.AbortPolicy());
                        ((ThreadPoolExecutor) ex).allowCoreThreadTimeOut(true);
                        WAKE_EXEC = ex;
                    }
                }
            }
            try {
                ex.execute(r);
                return true;
            } catch (RejectedExecutionException ignored) {
                return false;
            }
        }

        public static synchronized boolean shutdown() {
            stopping = true;
            ExecutorService w = WAKE_EXEC;
            ThreadPoolExecutor g = WORLDGEN_EXEC;
            WAKE_EXEC = null;
            WORLDGEN_EXEC = null;
            if (w != null) w.shutdown();
            if (g != null) g.shutdown();
            boolean ok = true;
            try {
                if (g != null && !g.awaitTermination(15, TimeUnit.SECONDS)) {
                    g.shutdownNow();
                    ok = false;
                }
                if (w != null && !w.awaitTermination(10, TimeUnit.SECONDS)) {
                    w.shutdownNow();
                    ok = false;
                }
            } catch (InterruptedException ignored) {
                if (g != null) g.shutdownNow();
                if (w != null) w.shutdownNow();
                Thread.currentThread().interrupt();
                ok = false;
            }
            stopping = false; // Allow clean restart on singleplayer world re-entry!
            return ok;
        }
    }

    /* =========================================================================
     * 6. PARALLEL MAILBOX v7.0
     *    - Dimension-keyed fastutil Long2ObjectOpenHashMap (zero Long boxing!)
     *    - Deduped deps, SPAWN off by default, inner-future ticket release
     *    - Safe RejectedExecutionException fallback (returns null -> owner thread runs!)
     *    - Session-latch breaker after MAX_ERRORS=3 (never wipes live tickets on reload!)
     * ========================================================================= */
    public static final class ParallelMailbox {
        private static final Field F_WG_CONTEXT = FoliosChunkConcorde1.findField(ChunkMap.class, "worldGenContext");
        private static final int MAX_ERRORS_TO_LATCH = 3;
        private static final ConcurrentHashMap<ChunkStatus, AtomicInteger> ERR_COUNTS = new ConcurrentHashMap<>();
        private static final Set<ChunkStatus> LATCHED_OFF = ConcurrentHashMap.newKeySet();

        private static final ReentrantLock TICKET_LOCK = new ReentrantLock();
        private static final ConcurrentHashMap<ResourceKey<Level>, Long2ObjectOpenHashMap<CompletableFuture<Void>>> ACTIVE_TICKETS =
                new ConcurrentHashMap<>(4);

        public static void resetOnStop() {
            ERR_COUNTS.clear();
            LATCHED_OFF.clear();
            TICKET_LOCK.lock();
            try {
                for (var map : ACTIVE_TICKETS.values()) {
                    for (CompletableFuture<Void> f : map.values()) {
                        f.complete(null);
                    }
                    map.clear();
                }
                ACTIVE_TICKETS.clear();
            } finally {
                TICKET_LOCK.unlock();
            }
        }

        public static void clearBreaker() {
            ERR_COUNTS.clear();
            LATCHED_OFF.clear();
        }

        public static String diag() {
            int active = 0;
            TICKET_LOCK.lock();
            try {
                for (var map : ACTIVE_TICKETS.values()) active += map.size();
            } finally {
                TICKET_LOCK.unlock();
            }
            return "ParallelMailbox(wgCtx=" + (F_WG_CONTEXT != null)
                    + ", dag=v7, active=" + active
                    + ", latched=" + LATCHED_OFF.size() + ")";
        }

        public static boolean shouldDispatch(ChunkStep step) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.parallelStages || F_WG_CONTEXT == null) return false;
            if (FoliosChunkConcorde1.HAS_C2ME || FoliosChunkConcorde1.HAS_NOISIUM
                    || FoliosChunkConcorde1.HAS_CHUNKOPT || FoliosChunkConcorde1.HAS_POLYCORE
                    || FoliosChunkConcorde1.HAS_ZEROSEEK || FoliosChunkConcorde1.HAS_MOONRISE
                    || FoliosChunkConcorde1.HAS_FASTCHUNKGEN || FoliosChunkConcorde1.HAS_SLEEPIUM
                    || FoliosChunkConcorde1.HAS_CREATE || FoliosChunkConcorde1.HAS_VS2
                    || FoliosChunkConcorde1.HAS_CUBIC) return false;
            ChunkStatus st = step.targetStatus();
            if (LATCHED_OFF.contains(st)) return false;
            if (st == ChunkStatus.SPAWN) return cfg.parallelSpawn;
            return st == ChunkStatus.SURFACE
                    || st == ChunkStatus.CARVERS
                    || st == ChunkStatus.FEATURES;
        }

        private static void recordError(ChunkStatus status, ChunkPos pos, Throwable err) {
            ConcordeTelemetry.fallbackErrors.increment();
            int cnt = ERR_COUNTS.computeIfAbsent(status, k -> new AtomicInteger(0)).incrementAndGet();
            if (cnt >= MAX_ERRORS_TO_LATCH && LATCHED_OFF.add(status)) {
                FoliosChunkConcorde1.LOG.warn(
                        "[Concorde v7.0] ParallelMailbox latched {} OFF for session after {} errors (last at {}): {}",
                        status.getName(), cnt, pos, err.toString());
            }
        }

        private static void releaseTickets(ResourceKey<Level> dim, CompletableFuture<Void> done, long[] claimed) {
            if (done == null || claimed == null) return;
            done.complete(null);
            TICKET_LOCK.lock();
            try {
                Long2ObjectOpenHashMap<CompletableFuture<Void>> map = ACTIVE_TICKETS.get(dim);
                if (map == null) return;
                for (long key : claimed) {
                    if (map.get(key) == done) map.remove(key);
                }
            } finally {
                TICKET_LOCK.unlock();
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
            Executor exec = ConcordeFlow.worldgenExecutor();
            if (exec == null) return null;

            ChunkStatus status = step.targetStatus();
            ChunkPos pos = holder.getPos();
            ResourceKey<Level> dim = level.dimension();
            // Lock 3x3 for FEATURES (and SPAWN if explicitly enabled); lock 1x1 for SURFACE/CARVERS!
            int rad = (status == ChunkStatus.FEATURES || status == ChunkStatus.SPAWN) ? 1 : 0;
            int side = rad * 2 + 1;
            long[] claimed = new long[side * side];
            List<CompletableFuture<Void>> deps = null;
            CompletableFuture<Void> myDone = new CompletableFuture<>();

            int k = 0;
            TICKET_LOCK.lock();
            try {
                Long2ObjectOpenHashMap<CompletableFuture<Void>> dimMap =
                        ACTIVE_TICKETS.computeIfAbsent(dim, d -> new Long2ObjectOpenHashMap<>(256));
                for (int dz = -rad; dz <= rad; dz++) {
                    for (int dx = -rad; dx <= rad; dx++) {
                        long key = ChunkPos.asLong(pos.x + dx, pos.z + dz);
                        claimed[k++] = key;
                        CompletableFuture<Void> prev = dimMap.put(key, myDone);
                        if (prev != null && prev != myDone && !prev.isDone()) {
                            if (deps == null) {
                                deps = new ArrayList<>(4);
                                deps.add(prev);
                            } else if (!deps.contains(prev)) {
                                deps.add(prev);
                            }
                        }
                    }
                }
            } finally {
                TICKET_LOCK.unlock();
            }

            if (deps != null) ConcordeTelemetry.dagDeferred.increment();
            final boolean profile = StageProfiler.enabled();
            final CompletableFuture<Void> fDone = myDone;
            final long[] fClaimed = claimed;

            try {
                if (deps == null) {
                    CompletableFuture<ChunkAccess> outFut = new CompletableFuture<>();
                    exec.execute(() -> runStep(wgCtx, cache, chunk, status, step, pos, dim, fDone, fClaimed, profile, outFut));
                    return outFut;
                }
                CompletableFuture<Void> gate = deps.size() == 1
                        ? deps.get(0)
                        : CompletableFuture.allOf(deps.toArray(new CompletableFuture[0]));
                return gate.thenComposeAsync(ignored -> {
                    CompletableFuture<ChunkAccess> inner = new CompletableFuture<>();
                    runStep(wgCtx, cache, chunk, status, step, pos, dim, fDone, fClaimed, profile, inner);
                    return inner;
                }, exec).exceptionallyCompose(err -> {
                    releaseTickets(dim, fDone, fClaimed);
                    return CompletableFuture.failedFuture(err);
                });
            } catch (Throwable rejectErr) {
                // Queue full or shutting down BEFORE step.apply ran -> release cleanly & fall back to vanilla!
                releaseTickets(dim, fDone, fClaimed);
                ConcordeTelemetry.parallelFallbacks.increment();
                return null;
            }
        }

        private static void runStep(WorldGenContext wgCtx, StaticCache2D<GenerationChunkHolder> cache,
                                    ChunkAccess chunk, ChunkStatus status, ChunkStep step,
                                    ChunkPos pos, ResourceKey<Level> dim,
                                    CompletableFuture<Void> fDone, long[] fClaimed,
                                    boolean profile, CompletableFuture<ChunkAccess> outFut) {
            long t0 = profile ? System.nanoTime() : 0L;
            CompletableFuture<ChunkAccess> inner;
            try {
                inner = step.apply(wgCtx, cache, chunk);
            } catch (Throwable t) {
                if (t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                recordError(status, pos, t);
                releaseTickets(dim, fDone, fClaimed);
                outFut.completeExceptionally(t);
                return;
            }
            if (inner == null) {
                releaseTickets(dim, fDone, fClaimed);
                outFut.complete(chunk);
                return;
            }
            inner.whenComplete((res, err) -> {
                if (t0 != 0L) StageProfiler.record(status, System.nanoTime() - t0);
                releaseTickets(dim, fDone, fClaimed);
                if (err != null) {
                    recordError(status, pos, err);
                    outFut.completeExceptionally(err);
                } else {
                    ConcordeTelemetry.parallelStepsRun.increment();
                    outFut.complete(res);
                }
            });
        }
    }

    /* =========================================================================
     * 7. NEOFORGE EVENT HANDLERS (LOWEST priority, LevelChunk-only save, zero idle alloc)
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
                FoliosChunkConcorde1.LOG.warn("[Concorde v7.0] Ignoring unknown GeoSleep NBT schema v={} at {}",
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
            if (e.getChunk() instanceof LevelChunk) {
                long posLong = e.getChunk().getPos().toLong();
                GeoSleepEngine.WORLD_META.put(new GeoSleepEngine.GeoKey(sl.dimension(), posLong), meta);
                if (state == GeoSleepEngine.STATE_SLEEPING) {
                    GeoSleepEngine.trackMaxCrustY(cy);
                    GeoSleepEngine.indexSleeping(sl.dimension(), posLong, true);
                }
            }
        }

        @SubscribeEvent
        public static void onChunkUnload(ChunkEvent.Unload e) {
            if (!(e.getLevel() instanceof ServerLevel sl)) return;
            if (!GeoSleepEngine.anySleepingFast() && GeoSleepEngine.WORLD_META.isEmpty()) return;
            long posLong = e.getChunk().getPos().toLong();
            GeoSleepEngine.WORLD_META.remove(new GeoSleepEngine.GeoKey(sl.dimension(), posLong));
            GeoSleepEngine.indexSleeping(sl.dimension(), posLong, false);
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = false)
        public static void onBlockBreak(BlockEvent.BreakEvent e) {
            if (!GeoSleepEngine.ACTIVE_RUNTIME_SLEEP) return;
            if (e.getLevel() instanceof ServerLevel sl) {
                BlockPos p = e.getPos();
                GeoWakeScheduler.maybeTriggerNear(sl, p.getX(), p.getY(), p.getZ(), true);
            }
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = false)
        public static void onBlockPlace(BlockEvent.EntityPlaceEvent e) {
            if (!GeoSleepEngine.ACTIVE_RUNTIME_SLEEP) return;
            if (e.getLevel() instanceof ServerLevel sl) {
                BlockPos p = e.getPos();
                GeoWakeScheduler.maybeTriggerNear(sl, p.getX(), p.getY(), p.getZ(), true);
            }
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = false)
        public static void onExplosion(ExplosionEvent.Detonate e) {
            if (!GeoSleepEngine.ACTIVE_RUNTIME_SLEEP) return;
            if (e.getLevel() instanceof ServerLevel sl) {
                var c = e.getExplosion().center();
                GeoWakeScheduler.maybeTriggerNear(sl, Mth.floor(c.x), Mth.floor(c.y), Mth.floor(c.z), false);
                List<BlockPos> affected = e.getAffectedBlocks();
                if (!affected.isEmpty()) {
                    long lastChunk = Long.MIN_VALUE;
                    for (int i = 0; i < affected.size(); i++) {
                        BlockPos bp = affected.get(i);
                        long ck = ChunkPos.asLong(bp.getX() >> 4, bp.getZ() >> 4);
                        if (ck != lastChunk) {
                            lastChunk = ck;
                            GeoWakeScheduler.maybeTriggerNear(sl, bp.getX(), bp.getY(), bp.getZ(), false);
                        }
                    }
                }
            }
        }

        @SubscribeEvent
        public static void onTeleport(EntityTeleportEvent e) {
            if (!GeoSleepEngine.ACTIVE_RUNTIME_SLEEP) return;
            if (e.getTargetY() <= GeoSleepEngine.maxTriggerY() && e.getEntity() instanceof ServerPlayer sp) {
                ServerLevel sl = sp.serverLevel();
                GeoWakeScheduler.maybeTriggerNear(sl,
                        Mth.floor(e.getTargetX()), Mth.floor(e.getTargetY()), Mth.floor(e.getTargetZ()), false);
            }
        }
    }

    public static final class SaveHandler {
        @SubscribeEvent
        public static void onChunkSave(ChunkDataEvent.Save e) {
            if (!(e.getLevel() instanceof ServerLevel)) return;
            ChunkAccess chunk = e.getChunk();
            if (!(chunk instanceof LevelChunk)) return;
            // Zero-alloc early exit when GeoSleep is off and no sleeping/awake chunks exist!
            if (!ConcordeConfig.current().geoSleepEnabled
                    && !GeoSleepEngine.anySleepingFast()
                    && GeoSleepEngine.WORLD_META.isEmpty()) {
                return;
            }
            GeoSleepEngine.GeoMeta meta = GeoSleepEngine.getChunkMeta(chunk);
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
