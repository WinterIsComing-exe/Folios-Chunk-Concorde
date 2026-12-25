package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeConfig.ConfigSnapshot;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ConcordeTelemetry;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.ModFlags;
import com.folios.folioschunkconcorde.FoliosChunkConcorde1.StageProfiler;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StaticCache2D;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.LongStream;
import java.util.zip.Deflater;

/**
 * FastChunkNbt, SlipstreamIO (pooled Deflater), ConcordeFlow & Conflict-Aware ParallelMailbox (Concorde v8.0.0).
 */
public final class FoliosChunkConcorde2 {
    private FoliosChunkConcorde2() { }

    /* =========================================================================
     * 1. FAST CHUNK NBT v8.0
     *    - Atomic BiomeCache record (no torn ids/tags pair)
     *    - True strategy + registry identity check (removes pc.get(0,0,0) double unpack!)
     *    - Preserves pack() ThreadingDetector & .copy(); NEVER swallows IllegalStateException!
     * ========================================================================= */
    public static final class FastChunkNbt {
        private record BiomeCache(IdMap<Holder<Biome>> ids, AtomicReferenceArray<StringTag> tags) { }

        private static final Field F_PC_REGISTRY = FoliosChunkConcorde1.findField(PalettedContainer.class, "registry");
        private static final Field F_PC_STRATEGY = FoliosChunkConcorde1.findField(PalettedContainer.class, "strategy");

        private static volatile AtomicReferenceArray<CompoundTag> STATE_TAG_ARRAY;
        private static volatile BiomeCache BIOME_CACHE;

        public static void bindServer(MinecraftServer srv) {
            if (srv == null) {
                BIOME_CACHE = null;
            } else {
                IdMap<Holder<Biome>> ids = srv.registryAccess().registryOrThrow(Registries.BIOME).asHolderIdMap();
                BIOME_CACHE = ids.size() > 0 ? new BiomeCache(ids, new AtomicReferenceArray<>(ids.size())) : null;
            }
            int regSize = Block.BLOCK_STATE_REGISTRY.size();
            STATE_TAG_ARRAY = regSize > 0 ? new AtomicReferenceArray<>(regSize) : null;
        }

        public static void clearCaches() {
            int regSize = Block.BLOCK_STATE_REGISTRY.size();
            STATE_TAG_ARRAY = regSize > 0 ? new AtomicReferenceArray<>(regSize) : null;
            BiomeCache prev = BIOME_CACHE;
            if (prev != null && prev.ids().size() > 0) {
                BIOME_CACHE = new BiomeCache(prev.ids(), new AtomicReferenceArray<>(prev.ids().size()));
            }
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

        private static StringTag biomeTagFor(BiomeCache bc, Holder<Biome> holder) {
            Optional<ResourceKey<Biome>> key = holder.unwrapKey();
            if (key.isEmpty()) return null;
            AtomicReferenceArray<StringTag> arr = bc.tags();
            int id = bc.ids().getId(holder);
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
        public static <A> DataResult<Tag> tryEncodePalettedContainer(ConfigSnapshot cfg, Codec<A> codec, A value) {
            if (!(value instanceof PalettedContainer<?> pc)) return null;
            if (F_PC_REGISTRY == null || F_PC_STRATEGY == null) return null;
            Object strat;
            Object reg;
            try {
                strat = F_PC_STRATEGY.get(pc);
                reg = F_PC_REGISTRY.get(pc);
            } catch (Throwable ignored) {
                return null;
            }

            if (strat == PalettedContainer.Strategy.SECTION_STATES && reg == Block.BLOCK_STATE_REGISTRY) {
                PalettedContainerRO.PackedData<BlockState> packed = ((PalettedContainer<BlockState>) pc)
                        .pack(Block.BLOCK_STATE_REGISTRY, PalettedContainer.Strategy.SECTION_STATES);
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
                if (cfg.debugCounters) ConcordeTelemetry.directNbtSections.increment();
                return DataResult.success(out);
            }

            BiomeCache bc = BIOME_CACHE;
            if (bc != null && strat == PalettedContainer.Strategy.SECTION_BIOMES && reg == bc.ids()) {
                PalettedContainerRO.PackedData<Holder<Biome>> packed = ((PalettedContainer<Holder<Biome>>) pc)
                        .pack(bc.ids(), PalettedContainer.Strategy.SECTION_BIOMES);
                List<Holder<Biome>> entries = packed.paletteEntries();
                if (entries.isEmpty()) return null;
                CompoundTag out = new CompoundTag();
                ListTag paletteTag = new ListTag();
                for (int i = 0; i < entries.size(); i++) {
                    StringTag tag = biomeTagFor(bc, entries.get(i));
                    if (tag == null) return null;
                    paletteTag.add(tag);
                }
                out.put("palette", paletteTag);
                Optional<LongStream> storage = packed.storage();
                if (entries.size() > 1 && storage.isPresent()) {
                    out.putLongArray("data", storage.get().toArray());
                }
                if (cfg.debugCounters) ConcordeTelemetry.directNbtSections.increment();
                return DataResult.success(out);
            }

            return null;
        }
    }

    /* =========================================================================
     * 2. SLIPSTREAM I/O v8.0
     *    - DirectPooledDeflaterOut (zero 8KB/save buffer churn, RFC 1950 zlib exact)
     *    - Safe ServerStopping/ServerStopped lifecycle (3008e76)
     *    - Prunes dead WeakReference<Deflater> shells on thread creation
     *    - compressionMode="server" default NEVER overwrites server.properties lz4!
     * ========================================================================= */
    public static final class SlipstreamIO {
        private static volatile boolean shuttingDown = false;
        public static void setShuttingDown(boolean v) { shuttingDown = v; }
        public static boolean isShuttingDown() { return shuttingDown; }

        private static final Set<WeakReference<Deflater>> ALL_DEFLATERS =
                Collections.newSetFromMap(new ConcurrentHashMap<>());
        private static final ThreadLocal<Deflater> TL_DEFLATER = ThreadLocal.withInitial(() -> {
            ALL_DEFLATERS.removeIf(r -> r.get() == null);
            Deflater d = new Deflater(ConcordeConfig.current().deflateLevel);
            ALL_DEFLATERS.add(new WeakReference<>(d));
            return d;
        });
        private static final ThreadLocal<byte[]> TL_IN_BUF = ThreadLocal.withInitial(() -> new byte[65536]);
        private static final ThreadLocal<byte[]> TL_OUT_BUF = ThreadLocal.withInitial(() -> new byte[65536]);
        private static final ThreadLocal<Integer> TL_LVL = ThreadLocal.withInitial(
                () -> ConcordeConfig.current().deflateLevel);
        private static final ThreadLocal<Boolean> TL_IN_USE = ThreadLocal.withInitial(() -> Boolean.FALSE);

        private static final Object COMP_LOCK = new Object();

        public static void clear() {
            for (WeakReference<Deflater> ref : ALL_DEFLATERS) {
                Deflater d = ref.get();
                if (d != null) {
                    try { d.end(); } catch (Throwable ignored) { }
                }
            }
            ALL_DEFLATERS.clear();
        }

        public static void applyCompressionMode(String mode) {
            // Respect server.properties region-file-compression unless user explicitly overrides!
            if (mode == null || mode.equals("server")) return;
            synchronized (COMP_LOCK) {
                try {
                    if (mode.equals("lz4")) {
                        RegionFileVersion.configure("lz4");
                    } else if (mode.equals("deflate")) {
                        RegionFileVersion.configure("deflate");
                    }
                } catch (Throwable t) {
                    FoliosChunkConcorde1.LOG.warn("[Concorde v8] Compression configure fallback: {}", t.toString());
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
                if (TL_LVL.get() != want) {
                    def.setLevel(want);
                    TL_LVL.set(want);
                }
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
                    try {
                        out.flush();
                    } finally {
                        out.close();
                    }
                } finally {
                    if (isPooled && Thread.currentThread() == owner) {
                        try {
                            def.reset();
                        } catch (Throwable ig) {
                            TL_DEFLATER.remove();
                            TL_LVL.remove();
                            try { def.end(); } catch (Throwable ignored) { }
                        } finally {
                            TL_IN_USE.set(Boolean.FALSE);
                        }
                    } else {
                        try { def.end(); } catch (Throwable ignored) { }
                    }
                }
            }
        }
    }

    /* =========================================================================
     * 3. CONCORDE FLOW v8.0
     *    - Single WORLDGEN_EXEC (WAKE_EXEC retired!)
     *    - Keeps stopping=true after shutdown() until prepareStart() (no resurrection leak!)
     *    - Warns clearly when cores<=1 or maxHeap<2500MB
     * ========================================================================= */
    public static final class ConcordeFlow {
        private static volatile boolean stopping = false;
        private static volatile boolean warnedLowRes = false;
        private static volatile ThreadPoolExecutor WORLDGEN_EXEC;
        private static volatile int activeThreads = 0;
        private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);

        public static synchronized void prepareStart() {
            stopping = false;
            warnedLowRes = false;
        }

        public static int computeWgThreads(ConfigSnapshot cfg) {
            int cores = Runtime.getRuntime().availableProcessors();
            long maxHeap = FoliosChunkConcorde1.maxHeapMB();
            if (cores <= 1 || maxHeap < 2500L) {
                if (!warnedLowRes) {
                    warnedLowRes = true;
                    FoliosChunkConcorde1.LOG.warn(
                            "[Concorde v8] supersonic auto-yielded to subsonic (cores={}, maxHeap={}MB; requires >=2 cores and >=2500MB heap).",
                            cores, maxHeap);
                }
                return 0;
            }
            if (cfg.parallelMaxThreads > 0) {
                return Math.min(64, Math.max(1, cfg.parallelMaxThreads));
            }
            return cores <= 4 ? 2 : Math.min(64, Math.max(3, cores - 2));
        }

        public static int maxPoolInFlight() {
            int n = activeThreads;
            if (n <= 0) {
                n = computeWgThreads(ConcordeConfig.current());
                if (n <= 0) return 0;
            }
            return Math.max(2, n * 2);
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
                    if (n <= 0) {
                        activeThreads = 0;
                        return null;
                    }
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
                    activeThreads = n;
                    WORLDGEN_EXEC = created;
                    ex = created;
                }
                return ex;
            }
        }

        public static synchronized boolean shutdown() {
            stopping = true;
            ThreadPoolExecutor g = WORLDGEN_EXEC;
            WORLDGEN_EXEC = null;
            activeThreads = 0;
            if (g == null) return true;
            g.shutdown();
            try {
                if (!g.awaitTermination(15, TimeUnit.SECONDS)) {
                    List<Runnable> dropped = g.shutdownNow();
                    if (!dropped.isEmpty()) {
                        FoliosChunkConcorde1.LOG.warn(
                                "[Concorde v8] Worker shutdown timeout; cancelled {} queued task(s).", dropped.size());
                    }
                    return false;
                }
                return true;
            } catch (InterruptedException ignored) {
                g.shutdownNow();
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /* =========================================================================
     * 4. CONFLICT-AWARE PARALLEL MAILBOX v8.0 (supersonic)
     *    - busy = running/dispatched ONLY (kills FIFO disjoint-neighbor chaining!)
     *    - PENDING = oldest-first global ArrayDeque + direct-blocker starvation reservation
     *    - Caller-runs-under-ticket on rejection (zero ticketless overlap!)
     *    - LATCHED_OFF & draining stay behind busy barrier
     *    - isChunkBusy() guards non-forced ChunkMap.saveChunkIfNeeded autosaves
     *    - drainOnStop() pumps mainThreadExecutor (prevents Server thread self-deadlock!)
     * ========================================================================= */
    public static final class ParallelMailbox {
        private static final Field F_WG_CONTEXT = FoliosChunkConcorde1.findField(ChunkMap.class, "worldGenContext");
        private static final int MAX_ERRORS_TO_LATCH = 3;
        private static final int STARVE_SKIPS = 4;
        private static final long STARVE_NS = TimeUnit.MILLISECONDS.toNanos(15L);
        private static final long[] EMPTY_KEYS = new long[0];
        private static final class DrainFrame { final ArrayList<Task> r = new ArrayList<>(4), v = new ArrayList<>(2); boolean busy; }
        private static final ThreadLocal<DrainFrame> TL_DRAIN = ThreadLocal.withInitial(DrainFrame::new);

        private static final ConcurrentHashMap<ChunkStatus, AtomicInteger> ERR_COUNTS = new ConcurrentHashMap<>();
        private static final Set<ChunkStatus> LATCHED_OFF = ConcurrentHashMap.newKeySet();
        private static final AtomicInteger TOTAL_ACTIVE = new AtomicInteger(0);

        private static final ReentrantLock TICKET_LOCK = new ReentrantLock();
        private static final Condition IDLE_COND = TICKET_LOCK.newCondition();
        private static final ConcurrentHashMap<ResourceKey<Level>, DimState> DIMS = new ConcurrentHashMap<>(4);
        private static final ArrayDeque<Task> PENDING = new ArrayDeque<>(128);
        private static boolean draining = false;
        private static int poolInFlight = 0;
        private static int vanillaInFlight = 0;

        private static final class DimState {
            final LongOpenHashSet busy = new LongOpenHashSet(256);
            final LongOpenHashSet reservedScratch = new LongOpenHashSet(128);
        }

        private static final class Task {
            final DimState ds;
            final WorldGenContext wgCtx;
            final StaticCache2D<GenerationChunkHolder> cache;
            final ChunkAccess chunk;
            final ChunkStatus status;
            final ChunkStep step;
            final int cx, cz, rad;
            final long[] claimed;
            final boolean profile;
            final long enqueuedNanos;
            final Executor vanillaExec;
            final Supplier<CompletableFuture<ChunkAccess>> vanillaCall;
            final CompletableFuture<ChunkAccess> outFut = new CompletableFuture<>();
            final boolean runVanillaOnly;
            boolean dispatchedAsVanilla;
            int skips;

            Task(DimState ds, WorldGenContext wgCtx, StaticCache2D<GenerationChunkHolder> cache,
                 ChunkAccess chunk, ChunkStatus status, ChunkStep step, ChunkPos pos, int rad,
                 long[] claimed, boolean profile, boolean runVanillaOnly,
                 Executor vanillaExec, Supplier<CompletableFuture<ChunkAccess>> vanillaCall) {
                this.ds = ds;
                this.wgCtx = wgCtx;
                this.cache = cache;
                this.chunk = chunk;
                this.status = status;
                this.step = step;
                this.cx = pos.x;
                this.cz = pos.z;
                this.rad = rad;
                this.claimed = claimed;
                this.profile = profile;
                this.runVanillaOnly = runVanillaOnly;
                this.vanillaExec = vanillaExec;
                this.vanillaCall = vanillaCall;
                this.enqueuedNanos = System.nanoTime();
            }
        }

        public static void prepareStart() {
            ERR_COUNTS.clear();
            LATCHED_OFF.clear();
            TICKET_LOCK.lock();
            try {
                draining = false;
            } finally {
                TICKET_LOCK.unlock();
            }
        }

        public static void clearDim(ResourceKey<Level> dim) {
            if (dim == null) return;
            TICKET_LOCK.lock();
            try {
                DimState ds = DIMS.get(dim);
                if (ds != null && ds.busy.isEmpty()) {
                    boolean hp=false; for (Task pt : PENDING) if (pt.ds==ds) { hp=true; break; } if (!hp) DIMS.remove(dim);
                }
            } finally {
                TICKET_LOCK.unlock();
            }
        }

        /** Called in ServerStoppingEvent BEFORE ConcordeFlow.shutdown(). Pumps mainLoop to avoid self-deadlock. */
        public static boolean drainOnStop(long timeoutMs, BlockableEventLoop<?> mainLoop) {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            ArrayList<Task> readyOut = new ArrayList<>(8);
            ArrayList<Task> vanillaOut = new ArrayList<>(4);
            TICKET_LOCK.lock();
            try {
                draining = true;
                while (poolInFlight > 0 || vanillaInFlight > 0 || !PENDING.isEmpty()) {
                    readyOut.clear();
                    vanillaOut.clear();
                    drainLocked(readyOut, vanillaOut, ConcordeFlow.maxPoolInFlight(), System.nanoTime());
                    if (!readyOut.isEmpty() || !vanillaOut.isEmpty()) {
                        TICKET_LOCK.unlock();
                        try {
                            dispatchReady(readyOut, null);
                            for (int i = 0; i < vanillaOut.size(); i++) {
                                runVanillaTask(vanillaOut.get(i), true);
                            }
                        } finally {
                            TICKET_LOCK.lock();
                        }
                        continue;
                    }
                    long rem = deadline - System.nanoTime();
                    if (rem <= 0L) return false;
                    // Release lock briefly to pump main-thread tasks so vanilla futures can complete.
                    TICKET_LOCK.unlock();
                    boolean pumped = false;
                    try {
                        if (mainLoop != null) {
                            while (mainLoop.pollTask()) {
                                pumped = true;
                            }
                        }
                    } finally {
                        TICKET_LOCK.lock();
                    }
                    if (!pumped && (poolInFlight > 0 || vanillaInFlight > 0 || !PENDING.isEmpty())) {
                        long waitNs = Math.min(rem, TimeUnit.MILLISECONDS.toNanos(1L));
                        if (waitNs > 0L) IDLE_COND.awaitNanos(waitNs);
                    }
                }
                return true;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            } finally {
                TICKET_LOCK.unlock();
            }
        }

        /** Called in ServerStoppedEvent AFTER ConcordeFlow.shutdown() & stopServer() saves finish. */
        public static void resetOnStop() {
            ERR_COUNTS.clear();
            LATCHED_OFF.clear();
            ArrayList<Task> stranded;
            TICKET_LOCK.lock();
            try {
                draining = true;
                stranded = new ArrayList<>(PENDING);
                PENDING.clear();
                for (DimState ds : DIMS.values()) {
                    ds.busy.clear();
                    ds.reservedScratch.clear();
                }
                DIMS.clear();
                poolInFlight = 0;
                vanillaInFlight = 0;
                TOTAL_ACTIVE.set(0);
                IDLE_COND.signalAll();
            } finally {
                TICKET_LOCK.unlock();
            }
            if (!stranded.isEmpty()) {
                CancellationException ce = new CancellationException("Concorde server stopped");
                for (int i = 0; i < stranded.size(); i++) {
                    stranded.get(i).outFut.completeExceptionally(ce);
                }
            }
        }

        public static void clearBreaker() {
            ERR_COUNTS.clear();
            LATCHED_OFF.clear();
        }

        public static boolean isChunkBusy(ResourceKey<Level> dim, ChunkPos pos) {
            if (TOTAL_ACTIVE.get() == 0) return false;
            DimState ds = DIMS.get(dim);
            if (ds == null) return false;
            long key = pos.toLong();
            TICKET_LOCK.lock();
            try {
                return ds.busy.contains(key);
            } finally {
                TICKET_LOCK.unlock();
            }
        }

        public static String disabledReason() {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled) return "disabled";
            if (!cfg.parallelStages) return "profile:subsonic";
            if (F_WG_CONTEXT == null) return "missing:worldGenContext";
            if (ModFlags.HAS_C2ME) return "mod:c2me";
            if (ModFlags.HAS_MOONRISE) return "mod:moonrise";
            if (ModFlags.HAS_NOISIUM) return "mod:noisium";
            if (ModFlags.HAS_CHUNKOPT) return "mod:chunkopt";
            if (ModFlags.HAS_POLYCORE) return "mod:polycore";
            if (ModFlags.HAS_ZEROSEEK) return "mod:zeroseek";
            if (ModFlags.HAS_FASTCHUNKGEN) return "mod:fastchunkgen";
            if (ModFlags.HAS_SLEEPIUM) return "mod:sleepium";
            if (ModFlags.HAS_CREATE) return "mod:create";
            if (ModFlags.HAS_VS2) return "mod:vs2";
            if (ModFlags.HAS_CUBIC) return "mod:cubic";
            if (Runtime.getRuntime().availableProcessors() <= 1 || FoliosChunkConcorde1.maxHeapMB() < 2500L) {
                return "low-cores-or-heap";
            }
            if (LATCHED_OFF.size() >= 3) return "latched:all";
            if (!LATCHED_OFF.isEmpty()) {
                StringBuilder sb = new StringBuilder("partial-latched:");
                boolean first = true;
                for (ChunkStatus st : LATCHED_OFF) {
                    if (!first) sb.append(',');
                    sb.append(st.getName());
                    first = false;
                }
                return sb.toString();
            }
            return "none";
        }

        public static String diag() {
            int busyCount = 0, pendingCount;
            int pIn, vIn;
            TICKET_LOCK.lock();
            try {
                for (DimState ds : DIMS.values()) busyCount += ds.busy.size();
                pendingCount = PENDING.size();
                pIn = poolInFlight;
                vIn = vanillaInFlight;
            } finally {
                TICKET_LOCK.unlock();
            }
            return "ParallelMailbox(wgCtx=" + (F_WG_CONTEXT != null)
                    + ", sched=readyQ-v8, reason=" + disabledReason()
                    + ", busy=" + busyCount + ", pending=" + pendingCount
                    + ", poolIn=" + pIn + ", vanIn=" + vIn
                    + ", latched=" + LATCHED_OFF.size() + ")";
        }

        public static boolean shouldIntercept(ChunkStep step) {
            ChunkStatus st = step.targetStatus();
            if (st != ChunkStatus.SURFACE && st != ChunkStatus.CARVERS && st != ChunkStatus.FEATURES) {
                return false;
            }
            if (TOTAL_ACTIVE.get() > 0) return true;
            return canDispatchFresh(st);
        }

        private static boolean canDispatchFresh(ChunkStatus st) {
            ConfigSnapshot cfg = ConcordeConfig.current();
            if (!cfg.enabled || !cfg.parallelStages || F_WG_CONTEXT == null) return false;
            // Note: zfastnoise intentionally decoupled from HAS_NOISIUM here for CI verification!
            if (ModFlags.HAS_C2ME || ModFlags.HAS_NOISIUM
                    || ModFlags.HAS_CHUNKOPT || ModFlags.HAS_POLYCORE
                    || ModFlags.HAS_ZEROSEEK || ModFlags.HAS_MOONRISE
                    || ModFlags.HAS_FASTCHUNKGEN || ModFlags.HAS_SLEEPIUM
                    || ModFlags.HAS_CREATE || ModFlags.HAS_VS2
                    || ModFlags.HAS_CUBIC) return false;
            return !LATCHED_OFF.contains(st);
        }

        public static CompletableFuture<ChunkAccess> submitOrVanilla(
                ChunkMap map, ServerLevel level, GenerationChunkHolder holder,
                ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
                Executor vanillaExec, Supplier<CompletableFuture<ChunkAccess>> vanillaCall) {
            ChunkStatus status = step.targetStatus();
            int rad = Math.max(0, step.blockStateWriteRadius());
            if (rad > 2) {
                return TOTAL_ACTIVE.get() == 0 ? null
                        : enqueueVanillaBarrier(level, holder.getPos(), rad, status, step,
                        holder.getLatestChunk(), vanillaExec, vanillaCall);
            }
            ChunkAccess chunk = holder.getLatestChunk();
            WorldGenContext wgCtx;
            try {
                wgCtx = (WorldGenContext) F_WG_CONTEXT.get(map);
            } catch (Throwable ignored) {
                wgCtx = null;
            }
            if (chunk == null || wgCtx == null) {
                return TOTAL_ACTIVE.get() == 0 ? null
                        : enqueueVanillaBarrier(level, holder.getPos(), rad, status, step,
                        chunk, vanillaExec, vanillaCall);
            }

            boolean forceVanilla = !canDispatchFresh(status);
            Executor poolExec = null;
            int maxIn = 0;
            if (!forceVanilla) {
                // Acquire executor OUTSIDE TICKET_LOCK to preserve strict lock hierarchy.
                poolExec = ConcordeFlow.worldgenExecutor();
                if (poolExec == null) {
                    forceVanilla = true;
                } else {
                    maxIn = ConcordeFlow.maxPoolInFlight();
                }
            }

            ChunkPos pos = holder.getPos();
            long[] claimed = buildFootprint(pos, rad);
            boolean runPoolNow = false;
            boolean runVanNow = false;
            Task task;

            TICKET_LOCK.lock();
            try {
                DimState ds = DIMS.computeIfAbsent(level.dimension(), d -> new DimState());
                if (draining) forceVanilla = true;
                if (forceVanilla && poolInFlight == 0 && vanillaInFlight == 0 && PENDING.isEmpty()) {
                    return null;
                }
                if (forceVanilla) {
                    task = new Task(ds, wgCtx, cache, chunk, status, step, pos, rad, claimed,
                            false, true, vanillaExec, vanillaCall);
                    if (!intersects(ds.busy, claimed, pos.toLong(), rad)) {
                        task.dispatchedAsVanilla=true;
                        if (rad == 0) ds.busy.add(pos.toLong()); else for (long k : claimed) ds.busy.add(k);
                        vanillaInFlight++;
                        TOTAL_ACTIVE.incrementAndGet();
                        runVanNow = true;
                    } else {
                        PENDING.addLast(task);
                        TOTAL_ACTIVE.incrementAndGet();
                        ConcordeTelemetry.dagDeferred.increment();
                    }
                } else {
                    task = new Task(ds, wgCtx, cache, chunk, status, step, pos, rad, claimed,
                            StageProfiler.enabled(), false, vanillaExec, vanillaCall);
                    if (poolInFlight < maxIn && !intersects(ds.busy, claimed, pos.toLong(), rad)) {
                        task.dispatchedAsVanilla=false;
                        if (rad == 0) ds.busy.add(pos.toLong()); else for (long k : claimed) ds.busy.add(k);
                        poolInFlight++;
                        TOTAL_ACTIVE.incrementAndGet();
                        runPoolNow = true;
                    } else {
                        PENDING.addLast(task);
                        TOTAL_ACTIVE.incrementAndGet();
                        ConcordeTelemetry.dagDeferred.increment();
                    }
                }
            } finally {
                TICKET_LOCK.unlock();
            }

            if (runPoolNow) {
                dispatchSingleOrInline(task, poolExec);
            } else if (runVanNow) {
                runVanillaTask(task, false);
            }
            return task.outFut;
        }

        private static CompletableFuture<ChunkAccess> enqueueVanillaBarrier(
                ServerLevel level, ChunkPos pos, int rad, ChunkStatus status, ChunkStep step,
                ChunkAccess chunk, Executor vanillaExec, Supplier<CompletableFuture<ChunkAccess>> vanillaCall) {
            long[] claimed = buildFootprint(pos, rad);
            Task task;
            boolean runNow = false;
            TICKET_LOCK.lock();
            try {
                DimState ds = DIMS.computeIfAbsent(level.dimension(), d -> new DimState());
                task = new Task(ds, null, null, chunk, status, step, pos, rad, claimed,
                    false, true, vanillaExec, vanillaCall);
                if (!intersects(ds.busy, claimed, pos.toLong(), rad)) {
                    task.dispatchedAsVanilla=true;
                    if (rad == 0) ds.busy.add(pos.toLong()); else for (long k : claimed) ds.busy.add(k);
                    vanillaInFlight++;
                    TOTAL_ACTIVE.incrementAndGet();
                    runNow = true;
                } else {
                    PENDING.addLast(task);
                    TOTAL_ACTIVE.incrementAndGet();
                }
            } finally {
                TICKET_LOCK.unlock();
            }
            if (runNow) runVanillaTask(task, false);
            return task.outFut;
        }

        private static long[] buildFootprint(ChunkPos pos, int rad) {
            if (rad == 0) return EMPTY_KEYS;
            int side = rad * 2 + 1;
            long[] keys = new long[side * side];
            int k = 0;
            for (int dz = -rad; dz <= rad; dz++) {
                for (int dx = -rad; dx <= rad; dx++) {
                    keys[k++] = ChunkPos.asLong(pos.x + dx, pos.z + dz);
                }
            }
            return keys;
        }

        private static boolean intersects(LongOpenHashSet set, long[] keys, long sk, int rad) {
            if (set.isEmpty()) return false;
            if (rad == 0) return set.contains(sk);
            for (int i = 0; i < keys.length; i++) {
                if (set.contains(keys[i])) return true;
            }
            return false;
        }

        private static boolean bbOverlaps(Task a, Task b) {
            int r = a.rad + b.rad;
            return Math.abs(a.cx - b.cx) <= r && Math.abs(a.cz - b.cz) <= r;
        }

        private static void drainLocked(List<Task> readyOut, List<Task> vanillaOut, int maxPoolIn, long now) {
            if (PENDING.isEmpty()) return;
            ArrayList<DimState> touched = null;
            ArrayList<Task> blocked = null;
            try {
                Iterator<Task> it = PENDING.iterator();
                while (it.hasNext()) {
                    Task t = it.next();
                    boolean forceVanilla = draining || t.runVanillaOnly || LATCHED_OFF.contains(t.status);
                    if (!forceVanilla && poolInFlight >= maxPoolIn) continue;

                    DimState ds = t.ds;
                    boolean overlapsBusy = intersects(ds.busy, t.claimed, ChunkPos.asLong(t.cx, t.cz), t.rad);
                    boolean overlapsRes = !ds.reservedScratch.isEmpty() && intersects(ds.reservedScratch, t.claimed, ChunkPos.asLong(t.cx, t.cz), t.rad);
                    if (!overlapsBusy && !overlapsRes) {
                        it.remove();
                        if (t.rad == 0) ds.busy.add(ChunkPos.asLong(t.cx, t.cz)); else for (long k : t.claimed) ds.busy.add(k);
                        if (forceVanilla) {
                            t.dispatchedAsVanilla=true;
                            vanillaInFlight++;
                            vanillaOut.add(t);
                        } else {
                            t.dispatchedAsVanilla=false;
                            poolInFlight++;
                            readyOut.add(t);
                        }
                        if (blocked != null) {
                            for (int i = 0; i < blocked.size(); i++) {
                                Task b = blocked.get(i);
                                if (b.ds == ds && bbOverlaps(b, t)) b.skips++;
                            }
                        }
                    } else if (overlapsBusy) {
                        if (t.skips >= STARVE_SKIPS || (now - t.enqueuedNanos) >= STARVE_NS) {
                            if (ds.reservedScratch.isEmpty()) {
                                if (touched == null) touched = new ArrayList<>(4);
                                touched.add(ds);
                            }
                            if (t.rad == 0) ds.reservedScratch.add(ChunkPos.asLong(t.cx, t.cz)); else for (long k : t.claimed) ds.reservedScratch.add(k);
                        } else {
                            if (blocked == null) blocked = new ArrayList<>(8);
                            blocked.add(t);
                        }
                    }
                }
            } finally {
                if (touched != null) {
                    for (int i = 0; i < touched.size(); i++) touched.get(i).reservedScratch.clear();
                }
            }
        }

        private static void releaseAndDrain(Task done, boolean wasVanilla, List<Task> inlineOverflow) {
            DrainFrame df = TL_DRAIN.get(); boolean pl = !df.busy;
            ArrayList<Task> readyOut = pl ? df.r : new ArrayList<>(4), vanillaOut = pl ? df.v : new ArrayList<>(2);
            if (pl) { df.busy = true; readyOut.clear(); vanillaOut.clear(); }
            int maxPoolIn = ConcordeFlow.maxPoolInFlight();
            TICKET_LOCK.lock();
            try {
                if (done.rad == 0) done.ds.busy.remove(ChunkPos.asLong(done.cx, done.cz)); else for (long k : done.claimed) done.ds.busy.remove(k);
                if (wasVanilla) {
                    if (vanillaInFlight > 0) vanillaInFlight--;
                } else {
                    if (poolInFlight > 0) poolInFlight--;
                }
                TOTAL_ACTIVE.decrementAndGet();
                drainLocked(readyOut, vanillaOut, maxPoolIn, System.nanoTime());
                if (poolInFlight == 0 && vanillaInFlight == 0 && PENDING.isEmpty()) {
                    IDLE_COND.signalAll();
                }
            } finally {
                TICKET_LOCK.unlock();
            }
            try { dispatchReady(readyOut, inlineOverflow); for (int i = 0; i < vanillaOut.size(); i++) { Task vt = vanillaOut.get(i); try { vt.vanillaExec.execute(() -> runVanillaTask(vt, false)); } catch (RejectedExecutionException rej) { if (inlineOverflow != null) inlineOverflow.add(vt); else runVanillaTask(vt, true); } } } finally { if (pl) { readyOut.clear(); vanillaOut.clear(); df.busy = false; } }
        }

        private static void dispatchReady(List<Task> readyOut, List<Task> inlineOverflow) {
            if (readyOut.isEmpty()) return;
            Executor exec = ConcordeFlow.worldgenExecutor();
            for (int i = 0; i < readyOut.size(); i++) {
                Task t = readyOut.get(i);
                if (exec == null) {
                    if (inlineOverflow != null) inlineOverflow.add(t);
                    else runInlineIterative(t);
                    continue;
                }
                try {
                    exec.execute(() -> runPoolTask(t));
                } catch (RejectedExecutionException rej) {
                    ConcordeTelemetry.parallelFallbacks.increment();
                    if (inlineOverflow != null) inlineOverflow.add(t);
                    else runInlineIterative(t);
                }
            }
        }

        private static void dispatchSingleOrInline(Task task, Executor exec) {
            if (exec == null) {
                runInlineIterative(task);
                return;
            }
            try {
                exec.execute(() -> runPoolTask(task));
            } catch (RejectedExecutionException rej) {
                ConcordeTelemetry.parallelFallbacks.increment();
                runInlineIterative(task);
            }
        }

        private static void runInlineIterative(Task first) {
            ArrayDeque<Task> q = new ArrayDeque<>(4);
            ArrayList<Task> overflow = new ArrayList<>(4);
            q.add(first);
            Task cur;
            while ((cur = q.poll()) != null) {
                overflow.clear();
                if (cur.dispatchedAsVanilla) {
                    runVanillaTask(cur, true);
                } else {
                    executeStep(cur, overflow);
                }
                for (int i = 0; i < overflow.size(); i++) q.add(overflow.get(i));
            }
        }

        private static void runPoolTask(Task t) {
            ArrayList<Task> overflow = new ArrayList<>(4);
            executeStep(t, overflow);
            for (int i = 0; i < overflow.size(); i++) runInlineIterative(overflow.get(i));
        }

        private static void executeStep(Task t, List<Task> inlineOverflow) {
            long t0 = t.profile ? System.nanoTime() : 0L;
            CompletableFuture<ChunkAccess> inner;
            try {
                inner = t.step.apply(t.wgCtx, t.cache, t.chunk);
            } catch (Throwable err) {
                if (t0 != 0L) StageProfiler.record(t.status, System.nanoTime() - t0);
                recordError(t.status, t.cx, t.cz, err);
                releaseAndDrain(t, false, inlineOverflow);
                t.outFut.completeExceptionally(err);
                return;
            }
            if (inner == null) {
                if (t0 != 0L) StageProfiler.record(t.status, System.nanoTime() - t0);
                releaseAndDrain(t, false, inlineOverflow);
                t.outFut.complete(t.chunk);
                return;
            }
            if (inner.isDone()) {
                finishTask(t, inner.isCompletedExceptionally() ? null : inner.join(), getEx(inner), t0, false, inlineOverflow);
                return;
            }
            inner.whenComplete((res, err) -> finishTask(t, res, err, t0, false, null));
        }

        private static void runVanillaTask(Task t, boolean syncInline) {
            CompletableFuture<ChunkAccess> inner;
            try {
                inner = t.vanillaCall.get();
            } catch (Throwable err) {
                releaseAndDrain(t, true, null);
                t.outFut.completeExceptionally(err);
                return;
            }
            if (inner == null) {
                releaseAndDrain(t, true, null);
                t.outFut.complete(t.chunk);
                return;
            }
            if (syncInline && inner.isDone()) {
                finishTask(t, inner.isCompletedExceptionally() ? null : inner.join(), getEx(inner), 0L, true, null);
                return;
            }
            inner.whenComplete((res, err) -> finishTask(t, res, err, 0L, true, null));
        }

        private static void finishTask(Task t, ChunkAccess res, Throwable err, long t0,
                                       boolean wasVanilla, List<Task> inlineOverflow) {
            if (t0 != 0L) StageProfiler.record(t.status, System.nanoTime() - t0);
            if (err != null) {
                if (!wasVanilla) recordError(t.status, t.cx, t.cz, err);
            } else if (!wasVanilla) {
                ConcordeTelemetry.parallelStepsRun.increment();
            }
            releaseAndDrain(t, wasVanilla, inlineOverflow);
            if (err != null) t.outFut.completeExceptionally(err);
            else t.outFut.complete(res);
        }

        private static Throwable getEx(CompletableFuture<?> f) {
            if (!f.isCompletedExceptionally()) return null;
            try {
                f.join();
                return null;
            } catch (Throwable t) {
                return t.getCause() != null ? t.getCause() : t;
            }
        }

        private static void recordError(ChunkStatus status, int cx, int cz, Throwable err) {
            ConcordeTelemetry.fallbackErrors.increment();
            int cnt = ERR_COUNTS.computeIfAbsent(status, k -> new AtomicInteger(0)).incrementAndGet();
            FoliosChunkConcorde1.LOG.error("[Concorde v8] Parallel {} error #{} at ({},{})",
                    status.getName(), cnt, cx, cz, err);
            if (cnt >= MAX_ERRORS_TO_LATCH && LATCHED_OFF.add(status)) {
                FoliosChunkConcorde1.LOG.warn(
                        "[Concorde v8] Latched {} back to vanilla executor (draining overlapping workers first).",
                        status.getName());
            }
        }
    }
    public static final class ProtoStageCache {
        private static final int CAP = 1024;
        private static final ConcurrentHashMap<ResourceKey<Level>, it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<CompoundTag>> DIMS = new ConcurrentHashMap<>(4);
        private static it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<CompoundTag> getMap(ResourceKey<Level> dim) {
            return DIMS.computeIfAbsent(dim, d -> new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>(256));
        }
        public static synchronized CompoundTag get(ResourceKey<Level> dim, long key) {
            it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<CompoundTag> m = DIMS.get(dim);
            return m != null ? m.getAndMoveToFirst(key) : null;
        }
        public static synchronized void put(ResourceKey<Level> dim, long key, CompoundTag tag) {
            it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<CompoundTag> m = getMap(dim);
            m.putAndMoveToFirst(key, tag);
            if (m.size() > CAP) m.removeLast();
        }
        public static synchronized void remove(ResourceKey<Level> dim, long key) {
            it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<CompoundTag> m = DIMS.get(dim);
            if (m != null) m.remove(key);
        }
        public static synchronized void clear(ResourceKey<Level> dim) {
            it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<CompoundTag> m = DIMS.get(dim);
            if (m != null) m.clear();
        }
        public static synchronized void clearAll() { DIMS.clear(); }
    }
}
