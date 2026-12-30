package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ConcordeFlow;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.FastChunkNbt;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ParallelMailbox;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SlipstreamIO;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.BaseHeightCache;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.BiomeManagerAccessor;
import com.folios.folioschunkconcorde.mixin.FoliosChunkConcordeMixin.LevelChunkSectionAccessor;
import com.google.common.collect.ImmutableMap;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.Predicate;

@Mod(FoliosChunkConcorde1.MOD_ID)
public final class FoliosChunkConcorde1 {
    public static final String MOD_ID = "folioschunkconcorde";
    public static final Logger LOG = LogUtils.getLogger();
    public static volatile String MOD_VERSION = "1.1";
    public static volatile MinecraftServer ACTIVE_SERVER;

    public interface BiomeMaskHolder {
        long[] concorde$getBiomeWords(Registry<Biome> reg);
        Holder<Biome> concorde$getSingleBiome(Registry<Biome> reg);
        void concorde$setBiomeMask(Registry<Biome> reg, long[] words, Holder<Biome> single);
    }

    public FoliosChunkConcorde1(IEventBus modBus, ModContainer container) {
        try {
            MOD_VERSION = container.getModInfo().getVersion().toString();
        } catch (Throwable ignored) { }
        ModFlags.detect();
        ConcordeConfig.load();
        ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
        SlipstreamIO.applyCompressionMode(cfg.compressionMode);
        NeoForge.EVENT_BUS.register(ServerHooks.class);
        LOG.info("[Concorde v{}] Loaded profile={} (c2me={}, noisium={}, zfastnoise={}, noiseboost={}, lithium={}, moonrise={}, chunkopt={}, polycore={}, zeroseek={}, fastchunkgen={}, sleepium={}, scalablelux={}, slo={}, create={}, vs2={}, cubic={}, tb={}, biolith={}, lithostitched={}, comp={}@{})",
                MOD_VERSION, cfg.profile,
                ModFlags.HAS_C2ME, ModFlags.HAS_NOISIUM, ModFlags.HAS_ZFASTNOISE, ModFlags.HAS_NOISE_BOOST,
                ModFlags.HAS_LITHIUM, ModFlags.HAS_MOONRISE, ModFlags.HAS_CHUNKOPT, ModFlags.HAS_POLYCORE,
                ModFlags.HAS_ZEROSEEK, ModFlags.HAS_FASTCHUNKGEN, ModFlags.HAS_SLEEPIUM,
                ModFlags.HAS_SCALABLELUX, ModFlags.HAS_SLO, ModFlags.HAS_CREATE, ModFlags.HAS_VS2,
                ModFlags.HAS_CUBIC, ModFlags.HAS_TERRABLENDER, ModFlags.HAS_BIOLITH,
                ModFlags.HAS_LITHOSTITCHED, cfg.compressionMode, cfg.deflateLevel);
    }

    public static final class ModFlags {
        public static volatile boolean DETECTED;
        public static volatile boolean HAS_C2ME;
        public static volatile boolean HAS_NOISIUM;
        public static volatile boolean HAS_ZFASTNOISE;
        public static volatile boolean HAS_NOISE_BOOST;
        public static volatile boolean HAS_FASTNOISE;
        public static volatile boolean HAS_LITHIUM;
        public static volatile boolean HAS_MOONRISE;
        public static volatile boolean HAS_TERRABLENDER;
        public static volatile boolean HAS_BIOLITH;
        public static volatile boolean HAS_LITHOSTITCHED;
        public static volatile boolean HAS_CHUNKY;
        public static volatile boolean HAS_CHUNKOPT;
        public static volatile boolean HAS_POLYCORE;
        public static volatile boolean HAS_ZEROSEEK;
        public static volatile boolean HAS_THREEDASH;
        public static volatile boolean HAS_SCALABLELUX;
        public static volatile boolean HAS_FASTCHUNKGEN;
        public static volatile boolean HAS_SLEEPIUM;
        public static volatile boolean HAS_SLO;
        public static volatile boolean HAS_CREATE;
        public static volatile boolean HAS_VS2;
        public static volatile boolean HAS_CUBIC;

        private static boolean hasAny(LoadingModList list, String... ids) {
            for (String id : ids) {
                if (list.getModFileById(id) != null) return true;
            }
            return false;
        }

        public static synchronized void detect() {
            if (DETECTED) return;
            var list = LoadingModList.get();
            if (list == null) return;
            HAS_C2ME = hasAny(list, "c2me", "c2me_base", "c2me_opts_dfc", "c2me_opts_allocs", "c2me_opts_worldgen_general",
                    "c2me_opts_worldgen_vanilla", "c2me_opts_chunkio", "c2me_rewrites_chunk_serializer",
                    "c2me_rewrites_chunk_system", "c2me_rewrites_chunkio", "c2me_threading_worldgen");
            HAS_NOISIUM = hasAny(list, "noisium", "noisiumforked", "noisiumed");
            HAS_ZFASTNOISE = hasAny(list, "zfastnoise");
            HAS_NOISE_BOOST = hasAny(list, "noise_boost", "noiseboost", "wgaccel", "fastnoise");
            // Never inspected, so parallel stages stay off beside it as before.
            HAS_FASTNOISE = hasAny(list, "fastnoise");
            HAS_LITHIUM = hasAny(list, "lithium", "radium", "canary", "harium");
            HAS_MOONRISE = hasAny(list, "moonrise");
            HAS_TERRABLENDER = hasAny(list, "terrablender");
            HAS_BIOLITH = hasAny(list, "biolith");
            HAS_LITHOSTITCHED = hasAny(list, "lithostitched");
            HAS_CHUNKY = hasAny(list, "chunky");
            HAS_CHUNKOPT = hasAny(list, "chunkopt");
            HAS_POLYCORE = hasAny(list, "polycore");
            HAS_ZEROSEEK = hasAny(list, "zeroseek");
            HAS_THREEDASH = hasAny(list, "threedash", "three_dash_structure_optimizer");
            HAS_SCALABLELUX = hasAny(list, "scalablelux", "starlight");
            HAS_FASTCHUNKGEN = hasAny(list, "fastchunkgen");
            HAS_SLEEPIUM = hasAny(list, "sleepium");
            HAS_SLO = hasAny(list, "structure_layout_optimizer");
            HAS_CREATE = hasAny(list, "create");
            HAS_VS2 = hasAny(list, "valkyrienskies", "vs2");
            HAS_CUBIC = hasAny(list, "cubicchunks", "immersive_portals");
            DETECTED = true;
        }
    }

    public static void clearAllCaches() {
        SurfaceCompiler.clearCaches();
        FoliosChunkConcorde3.clearAllCaches();
        FoliosChunkConcorde4.clearCaches();
        BaseHeightCache.clear();
        FastChunkNbt.clearCaches();
    }

    public static final class ServerHooks {
        @SubscribeEvent
        public static void onRegisterCommands(RegisterCommandsEvent e) {
            ConcordeCommands.register(e.getDispatcher());
        }

        @SubscribeEvent
        public static void onAddReloadListeners(AddReloadListenerEvent e) {
            e.addListener((barrier, rm, p1, p2, bgExec, gameExec) ->
                    barrier.wait(null).thenRunAsync(FoliosChunkConcorde1::clearAllCaches, gameExec));
        }

        @SubscribeEvent
        public static void onServerAboutToStart(ServerAboutToStartEvent e) {
            SlipstreamIO.setShuttingDown(false);
            ParallelMailbox.resetOnStop();
            ConcordeFlow.prepareStart();
            ParallelMailbox.prepareStart();
        }

        @SubscribeEvent
        public static void onServerStarted(ServerStartedEvent e) {
            ACTIVE_SERVER = e.getServer();
            SlipstreamIO.applyCompressionMode(ConcordeConfig.current().compressionMode);
            SlipstreamIO.setShuttingDown(false);
            FastChunkNbt.bindServer(e.getServer());
            StageProfiler.reset();
            ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
            String parReason = ParallelMailbox.disabledReason();
            LOG.info("[Concorde v{}] Active profile={} ({} cores, freeHeap={}MB, par={}). Run /concorde stats",
                    MOD_VERSION, cfg.profile, Runtime.getRuntime().availableProcessors(), freeHeapMB(),
                    parReason.equals("none") ? "ACTIVE" : "YIELDED(" + parReason + ")");
            if (cfg.parallelStages && !parReason.equals("none")) {
                LOG.warn("[Concorde v{}] supersonic parallel stages yielded ({}); running subsonic single-thread path.",
                        MOD_VERSION, parReason);
            }
            if (!ModFlags.HAS_SCALABLELUX && !ModFlags.HAS_MOONRISE) {
                LOG.info("[Concorde v{}] Tip: standalone ScalableLux removes vanilla lighting bottlenecks on tall modded terrain.",
                        MOD_VERSION);
            }
            if (ModFlags.HAS_NOISIUM || ModFlags.HAS_ZFASTNOISE) {
                LOG.info("[Concorde v{}] Noisium/zFastNoise detected: Concorde keeps its own noise fill and parallel stages; their other optimisations still apply.",
                        MOD_VERSION);
            }
        }

        @SubscribeEvent
        public static void onLevelUnload(LevelEvent.Unload e) {
            if (e.getLevel() instanceof ServerLevel sl) {
                ParallelMailbox.clearDim(sl.dimension());
            }
        }

        @SubscribeEvent
        public static void onServerStopping(ServerStoppingEvent e) {
            SlipstreamIO.setShuttingDown(true);
            boolean pDrained = ParallelMailbox.drainOnStop(15_000L, e.getServer());
            if (!pDrained) {
                LOG.warn("[Concorde v{}] ParallelMailbox did not drain cleanly before shutdown timeout.", MOD_VERSION);
            }
            boolean drained = ConcordeFlow.shutdown();
            if (!drained) {
                LOG.warn("[Concorde v{}] Worker pool did not drain cleanly before shutdown timeout.", MOD_VERSION);
            }
        }

        @SubscribeEvent
        public static void onServerStopped(ServerStoppedEvent e) {
            ParallelMailbox.resetOnStop();
            SlipstreamIO.clear();
            clearAllCaches();
            FastChunkNbt.bindServer(null);
            ACTIVE_SERVER = null;
            SlipstreamIO.setShuttingDown(false);
        }
    }

    public static long freeHeapMB() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        return Math.max(0L, (rt.maxMemory() - used) / (1024L * 1024L));
    }

    public static long maxHeapMB() {
        return Runtime.getRuntime().maxMemory() / (1024L * 1024L);
    }

    public static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static Field findField(Class<?> cls, String... names) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (String n : names) {
                try {
                    Field f = c.getDeclaredField(n);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) { }
            }
        }
        return null;
    }

    public static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) { }
        }
        return null;
    }

    /* =========================================================================
     * 1. IMMUTABLE 2-MODE CONFIG SNAPSHOT (subsonic | supersonic [default])
     * ========================================================================= */
    public static final class ConcordeConfig {
        public static final class ConfigSnapshot {
            public final int version;
            public final boolean enabled;
            public final String profile;
            public final boolean noiseBanding;
            public final boolean strictIntervalBanding;
            public final boolean jaggedGuard;
            public final boolean dfCse;
            public final boolean wrapShortCircuit;
            public final boolean baseHeightCache;
            public final boolean surfaceCompiler;
            public final boolean placementStreams;
            public final boolean fastOre;
            public final boolean fastJigsaw;
            public final boolean jigsawLayout;
            public final boolean fastLightSources;
            public final boolean checkDynamicLightBlocks;
            public final boolean parallelStages;
            public final boolean parallelSpawn;
            public final int parallelMaxThreads;
            public final boolean directNbtSerialize;
            public final boolean pooledDeflate;
            public final boolean stageProfiler;
            public final boolean debugCounters;
            public final String compressionMode;
            public final int deflateLevel;
            public final boolean calmUnloading;

            ConfigSnapshot(int version, boolean enabled, String profile,
                           boolean noiseBanding, boolean strictIntervalBanding, boolean jaggedGuard,
                           boolean dfCse, boolean wrapShortCircuit, boolean baseHeightCache,
                           boolean surfaceCompiler, boolean placementStreams, boolean fastOre,
                           boolean fastJigsaw, boolean jigsawLayout,
                           boolean fastLightSources, boolean checkDynamicLightBlocks,
                           boolean parallelStages, boolean parallelSpawn, int parallelMaxThreads,
                           boolean directNbtSerialize, boolean pooledDeflate,
                           boolean stageProfiler, boolean debugCounters,
                           String compressionMode, int deflateLevel, boolean calmUnloading) {
                this.version = version;
                this.enabled = enabled;
                this.profile = profile;
                this.noiseBanding = noiseBanding;
                this.strictIntervalBanding = strictIntervalBanding;
                this.jaggedGuard = jaggedGuard;
                this.dfCse = dfCse;
                this.wrapShortCircuit = wrapShortCircuit;
                this.baseHeightCache = baseHeightCache;
                this.surfaceCompiler = surfaceCompiler;
                this.placementStreams = placementStreams;
                this.fastOre = fastOre;
                this.fastJigsaw = fastJigsaw;
                this.jigsawLayout = jigsawLayout;
                this.fastLightSources = fastLightSources;
                this.checkDynamicLightBlocks = checkDynamicLightBlocks;
                this.parallelStages = parallelStages;
                this.parallelSpawn = parallelSpawn;
                this.parallelMaxThreads = parallelMaxThreads;
                this.directNbtSerialize = directNbtSerialize;
                this.pooledDeflate = pooledDeflate;
                this.stageProfiler = stageProfiler;
                this.debugCounters = debugCounters;
                this.compressionMode = compressionMode;
                this.deflateLevel = deflateLevel;
                this.calmUnloading = calmUnloading;
            }
        }

        private static int versionCounter = 1;
        private static volatile ConfigSnapshot CURRENT = new ConfigSnapshot(
                1, true, "supersonic",
                true, false, true,
                true, true, true,
                true, true, true,
                true, true,
                true, true,
                true, false, 0,
                true, true,
                false, false,
                "server", 6, true
        );

        public static ConfigSnapshot current() { return CURRENT; }

        private static Path path() {
            return FMLPaths.CONFIGDIR.get().resolve(MOD_ID + ".properties");
        }

        private static synchronized void install(ConfigSnapshot next, boolean saveFile) {
            CURRENT = next;
            if (saveFile) saveLocked(next);
        }

        private static ConfigSnapshot copyWith(ConfigSnapshot c, int ver, String key, Object val) {
            boolean enabled = c.enabled;
            String profile = c.profile;
            boolean noiseBanding = c.noiseBanding;
            boolean strictIntervalBanding = c.strictIntervalBanding;
            boolean jaggedGuard = c.jaggedGuard;
            boolean dfCse = c.dfCse;
            boolean wrapShortCircuit = c.wrapShortCircuit;
            boolean baseHeightCache = c.baseHeightCache;
            boolean surfaceCompiler = c.surfaceCompiler;
            boolean placementStreams = c.placementStreams;
            boolean fastOre = c.fastOre;
            boolean fastJigsaw = c.fastJigsaw;
            boolean jigsawLayout = c.jigsawLayout;
            boolean fastLightSources = c.fastLightSources;
            boolean checkDynamicLightBlocks = c.checkDynamicLightBlocks;
            boolean parallelStages = c.parallelStages;
            boolean parallelSpawn = c.parallelSpawn;
            int parallelMaxThreads = c.parallelMaxThreads;
            boolean directNbtSerialize = c.directNbtSerialize;
            boolean pooledDeflate = c.pooledDeflate;
            boolean stageProfiler = c.stageProfiler;
            boolean debugCounters = c.debugCounters;
            String compressionMode = c.compressionMode;
            int deflateLevel = c.deflateLevel;
            boolean calmUnloading = c.calmUnloading;

            if (key != null) {
                switch (key) {
                    case "all" -> enabled = (Boolean) val;
                    case "banding" -> noiseBanding = (Boolean) val;
                    case "strictbanding" -> strictIntervalBanding = (Boolean) val;
                    case "jagged" -> jaggedGuard = (Boolean) val;
                    case "cse" -> dfCse = (Boolean) val;
                    case "wrapsc" -> wrapShortCircuit = (Boolean) val;
                    case "baseheight" -> baseHeightCache = (Boolean) val;
                    case "surface" -> surfaceCompiler = (Boolean) val;
                    case "placement" -> placementStreams = (Boolean) val;
                    case "ore" -> fastOre = (Boolean) val;
                    case "jigsaw" -> fastJigsaw = (Boolean) val;
                    case "jigsawlayout" -> jigsawLayout = (Boolean) val;
                    case "fastlight" -> fastLightSources = (Boolean) val;
                    case "dynlight" -> checkDynamicLightBlocks = (Boolean) val;
                    case "parallel" -> parallelStages = (Boolean) val;
                    case "spawnpar" -> parallelSpawn = (Boolean) val;
                    case "parallelMaxThreads" -> parallelMaxThreads = Mth.clamp((Integer) val, 0, 64);
                    case "directnbt" -> directNbtSerialize = (Boolean) val;
                    case "deflate" -> pooledDeflate = (Boolean) val;
                    case "stages" -> stageProfiler = (Boolean) val;
                    case "debug" -> debugCounters = (Boolean) val;
                    case "compressionMode" -> compressionMode = (String) val;
                    case "deflateLevel" -> deflateLevel = Mth.clamp((Integer) val, 1, 9);
                    case "unload" -> calmUnloading = (Boolean) val;
                }
            }
            return new ConfigSnapshot(ver, enabled, profile,
                    noiseBanding, strictIntervalBanding, jaggedGuard,
                    dfCse, wrapShortCircuit, baseHeightCache,
                    surfaceCompiler, placementStreams, fastOre,
                    fastJigsaw, jigsawLayout,
                    fastLightSources, checkDynamicLightBlocks,
                    parallelStages, parallelSpawn, parallelMaxThreads,
                    directNbtSerialize, pooledDeflate,
                    stageProfiler, debugCounters,
                    compressionMode, deflateLevel, calmUnloading);
        }

        public static synchronized Boolean toggle(String mod) {
            ConfigSnapshot c = CURRENT;
            Boolean next = switch (mod) {
                case "all" -> !c.enabled;
                case "banding" -> !c.noiseBanding;
                case "strictbanding" -> !c.strictIntervalBanding;
                case "jagged" -> !c.jaggedGuard;
                case "cse" -> !c.dfCse;
                case "wrapsc" -> !c.wrapShortCircuit;
                case "baseheight" -> !c.baseHeightCache;
                case "surface" -> !c.surfaceCompiler;
                case "placement" -> !c.placementStreams;
                case "ore" -> !c.fastOre;
                case "jigsaw" -> !c.fastJigsaw;
                case "jigsawlayout" -> !c.jigsawLayout;
                case "fastlight" -> !c.fastLightSources;
                case "dynlight" -> !c.checkDynamicLightBlocks;
                case "parallel" -> !c.parallelStages;
                case "spawnpar" -> !c.parallelSpawn;
                case "directnbt" -> !c.directNbtSerialize;
                case "deflate" -> !c.pooledDeflate;
                case "stages" -> !c.stageProfiler;
                case "debug" -> !c.debugCounters;
                case "unload" -> !c.calmUnloading;
                default -> null;
            };
            if (next == null) return null;
            install(copyWith(c, ++versionCounter, mod, next), true);
            return next;
        }

        public static synchronized void setValue(String key, Object val) {
            install(copyWith(CURRENT, ++versionCounter, key, val), true);
            if ("compressionMode".equals(key)) {
                SlipstreamIO.applyCompressionMode((String) val);
            }
        }

        public static synchronized void applyProfile(String p) {
            ConfigSnapshot c = CURRENT;
            String low = p.toLowerCase(Locale.ROOT);
            boolean isSuper = low.equals("supersonic") || low.equals("parallel") || low.equals("safe_dag");
            String norm = isSuper ? "supersonic" : "subsonic";
            ConfigSnapshot next = new ConfigSnapshot(++versionCounter, c.enabled, norm,
                    true, c.strictIntervalBanding, true,
                    true, true, true,
                    true, true, true,
                    true, true,
                    true, true,
                    isSuper, false, c.parallelMaxThreads,
                    true, true,
                    c.stageProfiler, c.debugCounters,
                    c.compressionMode, c.deflateLevel, c.calmUnloading);
            install(next, true);
        }

        public static synchronized void load() {
            Path p = path();
            Properties props = new Properties();
            if (Files.exists(p)) {
                try (InputStream in = Files.newInputStream(p)) {
                    props.load(in);
                } catch (IOException ex) {
                    LOG.warn("[Concorde v{}] Config read failed, using defaults: {}", MOD_VERSION, ex.toString());
                }
            }
            boolean enabled = getBool(props, "enabled", true);
            String rawProfile = props.getProperty("profile", "supersonic").toLowerCase(Locale.ROOT).trim();
            String profile;
            switch (rawProfile) {
                case "supersonic" -> profile = "supersonic";
                case "subsonic" -> profile = "subsonic";
                case "parallel", "safe_dag" -> {
                    profile = "supersonic";
                    LOG.warn("[Concorde v{}] Migrated legacy profile '{}' -> 'supersonic'.", MOD_VERSION, rawProfile);
                }
                case "safe", "exact", "geosleep", "turbo" -> {
                    profile = "subsonic";
                    LOG.warn("[Concorde v{}] Retired legacy profile '{}' migrated -> 'subsonic'.", MOD_VERSION, rawProfile);
                }
                default -> {
                    profile = "supersonic";
                    LOG.warn("[Concorde v{}] Unknown profile '{}'; defaulting to 'supersonic'.", MOD_VERSION, rawProfile);
                }
            }
            boolean isSuper = profile.equals("supersonic");

            String compMode = props.getProperty("compressionMode", "server").toLowerCase(Locale.ROOT).trim();
            if (!compMode.equals("server") && !compMode.equals("deflate") && !compMode.equals("lz4")) {
                compMode = "server";
            }

            boolean checkDyn = props.containsKey("checkDynamicLightBlocks")
                    ? getBool(props, "checkDynamicLightBlocks", true)
                    : getBool(props, "skipDynamicLightBlocks", true);

            boolean parStages = getBool(props, "parallelStages", isSuper);
            if (!isSuper && parStages) {
                LOG.warn("[Concorde v{}] profile=subsonic enforces parallelStages=false (overriding config file).", MOD_VERSION);
                parStages = false;
            }
            ConfigSnapshot next = new ConfigSnapshot(
                    ++versionCounter,
                    enabled,
                    profile,
                    getBool(props, "noiseBanding", true),
                    // Older versions saved strictIntervalBanding=false, so that key is not read.
                    !getBool(props, "unsafeHeightShortcut", false),
                    getBool(props, "jaggedGuard", true),
                    getBool(props, "dfCse", true),
                    getBool(props, "wrapShortCircuit", true),
                    getBool(props, "baseHeightCache", true),
                    getBool(props, "surfaceCompiler", true),
                    getBool(props, "placementStreams", true),
                    getBool(props, "fastOre", true),
                    getBool(props, "fastJigsaw", true),
                    getBool(props, "jigsawLayout", true),
                    getBool(props, "fastLightSources", true),
                    checkDyn,
                    parStages,
                    getBool(props, "parallelSpawn", false),
                    Mth.clamp(getInt(props, "parallelMaxThreads", 0), 0, 64),
                    getBool(props, "directNbtSerialize", true),
                    getBool(props, "pooledDeflate", true),
                    getBool(props, "stageProfiler", false),
                    getBool(props, "debugCounters", false),
                    compMode,
                    savedDeflateLevel(props),
                    getBool(props, "calmUnloading", true)
            );
            install(next, true);
        }

        /** Builds before the v1.1 release saved their own default, level 1, which made saves larger than vanilla's. */
        private static int savedDeflateLevel(Properties props) {
            int level = Mth.clamp(getInt(props, "deflateLevel", 6), 1, 9);
            if (level == 1 && !props.containsKey("configVersion")) {
                LOG.info("[Concorde v{}] deflateLevel 1 was the old default; now using 6, vanilla's level. "
                        + "Use /concorde deflatelevel 1 to go back.", MOD_VERSION);
                return 6;
            }
            return level;
        }

        private static void saveLocked(ConfigSnapshot c) {
            Properties props = new Properties();
            props.setProperty("configVersion", "2");
            props.setProperty("enabled", Boolean.toString(c.enabled));
            props.setProperty("profile", c.profile);
            props.setProperty("noiseBanding", Boolean.toString(c.noiseBanding));
            props.setProperty("unsafeHeightShortcut", Boolean.toString(!c.strictIntervalBanding));
            props.setProperty("jaggedGuard", Boolean.toString(c.jaggedGuard));
            props.setProperty("dfCse", Boolean.toString(c.dfCse));
            props.setProperty("wrapShortCircuit", Boolean.toString(c.wrapShortCircuit));
            props.setProperty("baseHeightCache", Boolean.toString(c.baseHeightCache));
            props.setProperty("surfaceCompiler", Boolean.toString(c.surfaceCompiler));
            props.setProperty("placementStreams", Boolean.toString(c.placementStreams));
            props.setProperty("fastOre", Boolean.toString(c.fastOre));
            props.setProperty("fastJigsaw", Boolean.toString(c.fastJigsaw));
            props.setProperty("jigsawLayout", Boolean.toString(c.jigsawLayout));
            props.setProperty("fastLightSources", Boolean.toString(c.fastLightSources));
            props.setProperty("checkDynamicLightBlocks", Boolean.toString(c.checkDynamicLightBlocks));
            props.setProperty("parallelStages", Boolean.toString(c.parallelStages));
            props.setProperty("parallelSpawn", Boolean.toString(c.parallelSpawn));
            props.setProperty("parallelMaxThreads", Integer.toString(c.parallelMaxThreads));
            props.setProperty("directNbtSerialize", Boolean.toString(c.directNbtSerialize));
            props.setProperty("pooledDeflate", Boolean.toString(c.pooledDeflate));
            props.setProperty("stageProfiler", Boolean.toString(c.stageProfiler));
            props.setProperty("debugCounters", Boolean.toString(c.debugCounters));
            props.setProperty("compressionMode", c.compressionMode);
            props.setProperty("deflateLevel", Integer.toString(c.deflateLevel));
            props.setProperty("calmUnloading", Boolean.toString(c.calmUnloading));
            try {
                Files.createDirectories(path().getParent());
                try (OutputStream out = Files.newOutputStream(path())) {
                    props.store(out, "Folio's Chunk Concorde v" + MOD_VERSION + " | profile: supersonic (parallel stages) | subsonic (single-thread)");
                }
            } catch (IOException ex) {
                LOG.warn("[Concorde v{}] Config save failed: {}", MOD_VERSION, ex.toString());
            }
        }

        private static boolean getBool(Properties p, String k, boolean d) {
            String v = p.getProperty(k);
            return v == null ? d : Boolean.parseBoolean(v.trim());
        }

        private static int getInt(Properties p, String k, int d) {
            String v = p.getProperty(k);
            if (v == null) return d;
            try { return Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return d; }
        }
    }

    /* =========================================================================
     * 2. CAPABILITY NEGOTIATOR
     * ========================================================================= */
    public static final class ConcordeMixinPlugin implements IMixinConfigPlugin {
        @Override
        public void onLoad(String mixinPackage) {
            ModFlags.detect();
        }

        @Override public String getRefMapperConfig() { return null; }

        @Override
        public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
            if ((mixinClassName.endsWith("$NoiseGenDoFillMixin")
                    || mixinClassName.endsWith("$NoiseChunkBandMixin")
                    || mixinClassName.endsWith("$NoiseChunkColumnMixin")
                    || mixinClassName.endsWith("$NoiseChunkSliceBandMixin")
                    || mixinClassName.endsWith("$NoiseInterpolatorSliceMixin")
                    || mixinClassName.endsWith("$RandomStateMixin")
                    || mixinClassName.endsWith("$NoiseBasedAquiferDryMixin")
                    || mixinClassName.endsWith("$NoiseChunkVeinMixin")
                    || mixinClassName.endsWith("$BeardifierAccess")
                    || mixinClassName.endsWith("$NoiseFillKeeperMixin")
                    || mixinClassName.endsWith("$PerlinNoiseFastMixin")
                    || mixinClassName.endsWith("$ImprovedNoiseFastMixin"))
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE || ModFlags.HAS_NOISE_BOOST
                    || ModFlags.HAS_VS2 || ModFlags.HAS_CUBIC)) return false;

            if ((mixinClassName.endsWith("$NoiseChunkWrapPrelimMixin")
                    || mixinClassName.endsWith("$NoiseGenBaseHeightMixin"))
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE
                    || ModFlags.HAS_VS2 || ModFlags.HAS_CUBIC)) return false;

            if (mixinClassName.endsWith("$ChunkAccessLightMixin")
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE || ModFlags.HAS_SCALABLELUX)) return false;

            if ((mixinClassName.endsWith("$ChunkSerializerMixin")
                    || mixinClassName.endsWith("$RegionVersionMixin"))
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE || ModFlags.HAS_FASTCHUNKGEN
                    || ModFlags.HAS_CHUNKOPT || ModFlags.HAS_ZEROSEEK)) return false;

            if ((mixinClassName.endsWith("$StructureStartRefMixin")
                    || mixinClassName.endsWith("$StrongholdSyncMixin")
                    || mixinClassName.endsWith("$NetherFortressSyncMixin"))
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE || ModFlags.HAS_FASTCHUNKGEN
                    || ModFlags.HAS_CHUNKOPT || ModFlags.HAS_SLEEPIUM)) return false;

            if (mixinClassName.endsWith("$ChunkMapTelemetryMixin")
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE
                    || ModFlags.HAS_FASTCHUNKGEN || ModFlags.HAS_CHUNKOPT)) return false;

            if ((mixinClassName.endsWith("$ChunkMapParallelMixin")
                    || mixinClassName.endsWith("$ChunkMapSaveGuardMixin"))
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE || ModFlags.HAS_FASTNOISE
                    || ModFlags.HAS_CHUNKOPT || ModFlags.HAS_POLYCORE || ModFlags.HAS_ZEROSEEK
                    || ModFlags.HAS_FASTCHUNKGEN || ModFlags.HAS_SLEEPIUM
                    || ModFlags.HAS_VS2 || ModFlags.HAS_CUBIC)) return false;

            // These mods run features on their own threads; the placement lock would make them take turns.
            if (mixinClassName.endsWith("$StructurePlaceSerialMixin")
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE)) return false;

            // These mods replace chunk unloading with their own.
            if (mixinClassName.endsWith("$ChunkMapUnloadMixin")
                    && (ModFlags.HAS_C2ME || ModFlags.HAS_MOONRISE)) return false;

            if ((mixinClassName.endsWith("$JigsawLayoutMixin")
                    || mixinClassName.endsWith("$StructureTemplateMixin"))
                    && (ModFlags.HAS_SLO || ModFlags.HAS_THREEDASH)) return false;

            // Precaution: leave jigsaw attachment rules to mods that extend jigsaws.
            if (mixinClassName.endsWith("$JigsawLayoutMixin") && ModFlags.HAS_LITHOSTITCHED) return false;

            if ((mixinClassName.endsWith("$SurfaceRulesContextMixin")
                    || mixinClassName.endsWith("$SurfaceSystemMixin"))
                    && ModFlags.HAS_C2ME) return false;

            return true;
        }

        @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
        @Override public List<String> getMixins() { return null; }
        @Override public void preApply(String t, ClassNode tc, String m, IMixinInfo i) { }
        @Override public void postApply(String t, ClassNode tc, String m, IMixinInfo i) { }
    }

    /* =========================================================================
     * 3. STACK-SAFE STAGE MICRO-PROFILER
     * ========================================================================= */
    public static final class StageProfiler {
        private static final ConcurrentHashMap<String, LongAdder[]> STATS = new ConcurrentHashMap<>();

        public static boolean enabled() { return ConcordeConfig.current().stageProfiler; }

        public static void record(ChunkStatus status, long nanos) {
            if (nanos < 0L || status == null) return;
            String name = status.getName();
            LongAdder[] pair = STATS.computeIfAbsent(name, k -> new LongAdder[]{new LongAdder(), new LongAdder()});
            pair[0].increment();
            pair[1].add(nanos);
        }

        public static void reset() { STATS.clear(); }

        public static String summary() {
            if (STATS.isEmpty()) {
                return "[Concorde Stages] No samples yet. Enable with /concorde stages on";
            }
            List<Map.Entry<String, LongAdder[]>> rows = new ArrayList<>(STATS.entrySet());
            rows.sort((a, b) -> Long.compare(b.getValue()[1].sum(), a.getValue()[1].sum()));
            StringBuilder sb = new StringBuilder("=== Concorde Stage Profiler (enabled=").append(enabled()).append(") ===\n");
            for (var e : rows) {
                long count = e.getValue()[0].sum();
                double totalMs = e.getValue()[1].sum() / 1e6;
                double avgMs = count > 0 ? totalMs / count : 0.0;
                sb.append(String.format(Locale.ROOT, "%-24s count=%-6d avg=%.2fms total=%.0fms\n",
                        e.getKey(), count, avgMs, totalMs));
            }
            return sb.toString().trim();
        }
    }

    /* =========================================================================
     * 4. LOCK-FREE TELEMETRY + ATOMIC CPS RING
     * ========================================================================= */
    public static final class ConcordeTelemetry {
        public static final LongAdder noiseChunksBanded = new LongAdder();
        public static final LongAdder noiseBandCellsSkipped = new LongAdder();
        public static final LongAdder noiseIntervalsProved = new LongAdder();
        public static final LongAdder noiseUniformSolid = new LongAdder();
        public static final LongAdder provedCeilingSum = new LongAdder();
        public static final LongAdder airCellsSkipped = new LongAdder();
        public static final LongAdder solidCellsAnswered = new LongAdder();
        public static final LongAdder fillsKept = new LongAdder();
        public static final LongAdder spireExtends = new LongAdder();
        public static final LongAdder noiseNanos = new LongAdder();

        public static final LongAdder wrapShortCircuits = new LongAdder();
        public static final LongAdder baseHeightHits = new LongAdder();
        public static final LongAdder baseHeightMisses = new LongAdder();

        public static final LongAdder surfaceChunksSliced = new LongAdder();
        public static final LongAdder surfaceRulesBefore = new LongAdder();
        public static final LongAdder surfaceRulesAfter = new LongAdder();
        public static final LongAdder surfaceSingleBiome = new LongAdder();
        public static final LongAdder surfaceNanos = new LongAdder();

        public static final LongAdder placementFastRuns = new LongAdder();
        public static final LongAdder placementCustomBypassed = new LongAdder();
        public static final LongAdder placementFallbackRuns = new LongAdder();

        public static final LongAdder oreSectionsSkipped = new LongAdder();
        public static final LongAdder oreSectionsChecked = new LongAdder();
        public static final LongAdder oreAirBypassed = new LongAdder();
        public static final LongAdder oreCornersSkipped = new LongAdder();

        public static final LongAdder lightSecSkipped = new LongAdder();

        public static final LongAdder jigsawCacheHits = new LongAdder();
        public static final LongAdder jigsawCacheMisses = new LongAdder();

        public static final LongAdder parallelStepsRun = new LongAdder();
        public static final LongAdder parallelFallbacks = new LongAdder();
        public static final LongAdder dagDeferred = new LongAdder();
        public static final LongAdder directNbtSections = new LongAdder();
        public static final LongAdder deflateChunks = new LongAdder();
        public static final LongAdder autosaveDeferred = new LongAdder();
        public static final LongAdder unloadWaits = new LongAdder();
        public static final LongAdder unloadPasses = new LongAdder();
        public static final LongAdder fallbackErrors = new LongAdder();

        public static final LongAdder totalFullChunks = new LongAdder();

        private static final int CPS_RING = 16;
        private static final class CpsSlot {
            final long sec;
            final LongAdder count = new LongAdder();
            CpsSlot(long sec) { this.sec = sec; }
        }
        private static final AtomicReferenceArray<CpsSlot> CPS_SLOTS = new AtomicReferenceArray<>(CPS_RING);

        public static void reset() {
            noiseChunksBanded.reset();
            noiseBandCellsSkipped.reset();
            noiseIntervalsProved.reset();
            noiseUniformSolid.reset();
            provedCeilingSum.reset();
            airCellsSkipped.reset();
            solidCellsAnswered.reset();
            fillsKept.reset();
            spireExtends.reset();
            noiseNanos.reset();
            wrapShortCircuits.reset();
            baseHeightHits.reset();
            baseHeightMisses.reset();
            surfaceChunksSliced.reset();
            surfaceRulesBefore.reset();
            surfaceRulesAfter.reset();
            surfaceSingleBiome.reset();
            surfaceNanos.reset();
            placementFastRuns.reset();
            placementCustomBypassed.reset();
            placementFallbackRuns.reset();
            oreSectionsSkipped.reset();
            oreSectionsChecked.reset();
            oreAirBypassed.reset();
            oreCornersSkipped.reset();
            lightSecSkipped.reset();
            jigsawCacheHits.reset();
            jigsawCacheMisses.reset();
            parallelStepsRun.reset();
            parallelFallbacks.reset();
            dagDeferred.reset();
            directNbtSections.reset();
            deflateChunks.reset();
            autosaveDeferred.reset();
            unloadWaits.reset();
            unloadPasses.reset();
            fallbackErrors.reset();
            totalFullChunks.reset();
            for (int i = 0; i < CPS_RING; i++) CPS_SLOTS.set(i, null);
        }

        public static void recordFullChunk() {
            totalFullChunks.increment();
            long sec = System.nanoTime() / 1_000_000_000L;
            int idx = (int) (sec & (CPS_RING - 1));
            CpsSlot slot = CPS_SLOTS.get(idx);
            while (slot == null || slot.sec != sec) {
                CpsSlot fresh = new CpsSlot(sec);
                if (CPS_SLOTS.compareAndSet(idx, slot, fresh)) {
                    slot = fresh;
                    break;
                }
                slot = CPS_SLOTS.get(idx);
                if (slot != null && slot.sec == sec) break;
                if (slot != null && slot.sec > sec) return;
            }
            slot.count.increment();
        }

        public static double recentCps() {
            long nowSec = System.nanoTime() / 1_000_000_000L;
            long sum = 0L;
            long earliest = Long.MAX_VALUE;
            for (int i = 1; i <= 10; i++) {
                long targetSec = nowSec - i;
                int idx = (int) (targetSec & (CPS_RING - 1));
                CpsSlot slot = CPS_SLOTS.get(idx);
                if (slot != null && slot.sec == targetSec) {
                    long c = slot.count.sum();
                    if (c > 0 && targetSec < earliest) earliest = targetSec;
                    sum += c;
                }
            }
            if (earliest == Long.MAX_VALUE) return 0.0;
            long span = Math.max(1L, Math.min(10L, nowSec - earliest));
            return (double) sum / (double) span;
        }

        public static String summary() {
            ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
            long nc = Math.max(1L, noiseChunksBanded.sum());
            long sc = Math.max(1L, surfaceChunksSliced.sum());
            long bhHit = baseHeightHits.sum(), bhTot = Math.max(1L, bhHit + baseHeightMisses.sum());
            long sBefRaw = surfaceRulesBefore.sum();
            double sTrim = sBefRaw <= 0L ? 0.0 : Math.max(0.0, 100.0 * (1.0 - (double) surfaceRulesAfter.sum() / sBefRaw));
            long oTot = Math.max(1L, oreSectionsChecked.sum() + oreSectionsSkipped.sum());
            long jTot = Math.max(1L, jigsawCacheHits.sum() + jigsawCacheMisses.sum());
            String parReason = ParallelMailbox.disabledReason();
            String parState = parReason.equals("none") ? "ACTIVE" : "YIELDED(" + parReason + ")";

            return String.join("\n",
                    "=== Folio's Chunk Concorde v" + MOD_VERSION + " Stats ===",
                    String.format(Locale.ROOT, "Mode: enabled=%s profile=%s par=%s cps=%.2f (full=%d) freeHeap=%dMB",
                            cfg.enabled, cfg.profile, parState, recentCps(), totalFullChunks.sum(), freeHeapMB()),
                    String.format(Locale.ROOT, "NOISE: chunks=%d avg=%.2fms | skippedCells=%d solidSec=%d intvOk=%d intvFail=%s avgCeil=%d spireExt=%d airCells=%d solidCells=%d keptFills=%d",
                            noiseChunksBanded.sum(), (noiseNanos.sum() / 1e6) / nc,
                            noiseBandCellsSkipped.sum(), noiseUniformSolid.sum(),
                            noiseIntervalsProved.sum(), FoliosChunkConcorde4.lastIntvFail(),
                            provedCeilingSum.sum() / Math.max(1L, noiseIntervalsProved.sum()), spireExtends.sum(), airCellsSkipped.sum(),
                            solidCellsAnswered.sum(), fillsKept.sum()),
                    String.format(Locale.ROOT, "DFGRAPH: cseDedup=%d pure=%d compiled=%d fastNoise=%s finalCls=%s wrapSC=%d | baseH=%.1f%%(%d/%d)",
                            FoliosChunkConcorde4.lastDedupedCount(), FoliosChunkConcorde4.lastPureCount(),
                            FoliosChunkConcorde4.lastCompiledCount(), FoliosChunkConcorde4.lastFastNoise(),
                            FoliosChunkConcorde4.lastFinalCls(), wrapShortCircuits.sum(),
                            100.0 * bhHit / bhTot, bhHit, bhTot),
                    String.format(Locale.ROOT, "SURFACE: chunks=%d avg=%.2fms | trimmed=%.1f%% singleBio=%d | lightSecSkip=%d",
                            surfaceChunksSliced.sum(), (surfaceNanos.sum() / 1e6) / sc,
                            sTrim, surfaceSingleBiome.sum(), lightSecSkipped.sum()),
                    String.format(Locale.ROOT, "FEATURES: placeFast=%d customBypass=%d fallback=%d | oreSkip=%d(%.1f%%) oreAirFast=%d",
                            placementFastRuns.sum(), placementCustomBypassed.sum(),
                            placementFallbackRuns.sum(),
                            oreSectionsSkipped.sum(), 100.0 * oreSectionsSkipped.sum() / oTot,
                            oreAirBypassed.sum()),
                    String.format(Locale.ROOT, "STRUCT/PAR: parSteps=%d dagDef=%d fb=%d saveDef=%d | jigsawHit=%d(%.1f%%)",
                            parallelStepsRun.sum(), dagDeferred.sum(), parallelFallbacks.sum(),
                            autosaveDeferred.sum(), jigsawCacheHits.sum(), 100.0 * jigsawCacheHits.sum() / jTot),
                    String.format(Locale.ROOT, "IO: comp=%s(lvl=%d) directNbt=%d deflate=%d errs=%d",
                            cfg.compressionMode, cfg.deflateLevel, directNbtSections.sum(),
                            deflateChunks.sum(), fallbackErrors.sum()),
                    String.format(Locale.ROOT, "UNLOAD: passes=%d retriesLeftForNextTick=%d",
                            unloadPasses.sum(), unloadWaits.sum())
            );
        }
    }

    /* =========================================================================
     * 5. SURFACE COMPILER v8.0 (Per-chunk biomeWords cache: 216 -> 24 scans + TB#159 single-biome bypass!)
     * ========================================================================= */
    public static final class SurfaceCompiler {
        private static final String SR_PKG = "net.minecraft.world.level.levelgen.SurfaceRules";
        private static final SurfaceRules.RuleSource EMPTY_RULE = SurfaceRules.ifTrue(
                SurfaceRules.yBlockCheck(VerticalAnchor.absolute(32768), 0),
                SurfaceRules.state(Blocks.STONE.defaultBlockState()));

        // Thread-local exact 3x3-halo single biome for TerraBlender#159 Voronoi-exact bypass!
        public static final ThreadLocal<Holder<Biome>> TL_SINGLE_BIOME = new ThreadLocal<>();

        public static void clearSingleBiome() {
            TL_SINGLE_BIOME.remove();
        }

        private static final class ReflectHandles {
            final Field seqList, testIf, testThen, biomeTest, notInvert;
            final boolean ok;
            ReflectHandles(Field seqList, Field testIf, Field testThen, Field biomeTest, Field notInvert) {
                this.seqList = seqList;
                this.testIf = testIf;
                this.testThen = testThen;
                this.biomeTest = biomeTest;
                this.notInvert = notInvert;
                this.ok = seqList != null && testIf != null && testThen != null;
            }
        }

        private static final class TbHandles {
            final Field byNs, base;
            final Constructor<?> ctor;
            final boolean mapFirst;
            final boolean ok;
            TbHandles(Class<?> cls) {
                this.byNs = findField(cls, "sources");
                this.base = findField(cls, "baseRule", "base");
                Constructor<?> found = null;
                boolean mf = true;
                if (this.byNs != null && this.base != null) {
                    for (Constructor<?> c : cls.getDeclaredConstructors()) {
                        Class<?>[] pt = c.getParameterTypes();
                        if (pt.length == 2) {
                            if (Map.class.isAssignableFrom(pt[0]) && SurfaceRules.RuleSource.class.isAssignableFrom(pt[1])) {
                                c.setAccessible(true); found = c; mf = true; break;
                            }
                            if (SurfaceRules.RuleSource.class.isAssignableFrom(pt[0]) && Map.class.isAssignableFrom(pt[1])) {
                                c.setAccessible(true); found = c; mf = false; break;
                            }
                        }
                    }
                }
                this.ctor = found;
                this.mapFirst = mf;
                this.ok = this.byNs != null && this.base != null;
            }
        }

        private static final ClassValue<TbHandles> TB_HANDLES = new ClassValue<>() {
            @Override protected TbHandles computeValue(Class<?> type) { return new TbHandles(type); }
        };

        private static final class BiomeMaskKey {
            long[] words;
            int hash;
            BiomeMaskKey(long[] words) {
                this.words = words;
                this.hash = Arrays.hashCode(words);
            }
            void reset(long[] w) {
                this.words = w;
                this.hash = Arrays.hashCode(w);
            }
            @Override public int hashCode() { return hash; }
            @Override public boolean equals(Object o) {
                if (this == o) return true;
                return o instanceof BiomeMaskKey k && this.hash == k.hash && Arrays.equals(this.words, k.words);
            }
        }

        private static final int MAX_KEYS = 4096;
        private static final class GenCache {
            volatile ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource> curr = new ConcurrentHashMap<>(128);
            volatile ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource> prev = null;

            SurfaceRules.RuleSource get(BiomeMaskKey probe) {
                SurfaceRules.RuleSource hit = curr.get(probe);
                if (hit != null) return hit;
                ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource> p = prev;
                if (p != null) {
                    hit = p.get(probe);
                    if (hit != null) return hit;
                }
                return null;
            }

            void put(BiomeMaskKey immutableKey, SurfaceRules.RuleSource val) {
                ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource> c = curr;
                if (c.size() >= MAX_KEYS) {
                    synchronized (this) {
                        c = curr;
                        if (c.size() >= MAX_KEYS) {
                            prev = c;
                            c = new ConcurrentHashMap<>(256);
                            curr = c;
                        }
                    }
                }
                c.putIfAbsent(immutableKey, val);
            }
        }

        private static final class SurfaceScratch implements Consumer<Holder<Biome>> {
            final BitSet chunkBits = new BitSet(256);
            final BitSet haloBits = new BitSet(256);
            final BiomeMaskKey probe = new BiomeMaskKey(new long[0]);
            Registry<Biome> activeReg;
            boolean sawUnmapped;
            int chunkDistinct;
            Holder<Biome> chunkSingle;
            int haloSingleCount;
            Holder<Biome> haloSingle;

            void beginHalo(Registry<Biome> reg) {
                this.activeReg = reg;
                this.sawUnmapped = false;
                this.haloBits.clear();
                this.haloSingleCount = 0;
                this.haloSingle = null;
            }

            void beginChunk() {
                this.chunkBits.clear();
                this.chunkDistinct = 0;
                this.chunkSingle = null;
                this.sawUnmapped = false;
            }

            void mergeWords(long[] words, Holder<Biome> single) {
                for (int i = 0; i < words.length; i++) {
                    long w = words[i];
                    if (w != 0L) {
                        int baseBit = i << 6;
                        while (w != 0L) {
                            int tz = Long.numberOfTrailingZeros(w);
                            haloBits.set(baseBit + tz);
                            w &= w - 1L;
                        }
                    }
                }
                if (single != null) {
                    if (haloSingleCount == 0) {
                        haloSingle = single;
                        haloSingleCount = 1;
                    } else if (haloSingle != null && haloSingle.value() != single.value()) {
                        haloSingle = null;
                        haloSingleCount = 2;
                    }
                } else {
                    haloSingle = null;
                    haloSingleCount = 2;
                }
            }

            @Override
            public void accept(Holder<Biome> holder) {
                if (holder == null) {
                    sawUnmapped = true;
                    return;
                }
                int id = activeReg.getId(holder.value());
                if (id < 0) {
                    sawUnmapped = true;
                    return;
                }
                if (!chunkBits.get(id)) {
                    chunkBits.set(id);
                    chunkDistinct++;
                    if (chunkDistinct == 1) chunkSingle = holder;
                    else chunkSingle = null;
                }
            }
        }

        private static final AtomicReference<IdentityHashMap<SurfaceRules.RuleSource, GenCache>> ROOT_CACHE =
                new AtomicReference<>(new IdentityHashMap<>(8));
        private static volatile ReflectHandles HANDLES;
        private static volatile String lastRootCls = "none";
        private static volatile String lastBail = "none";
        private static volatile boolean tbSeen;

        private static final ThreadLocal<SurfaceScratch> TL_SCRATCH = ThreadLocal.withInitial(SurfaceScratch::new);

        public static void clearCaches() {
            ROOT_CACHE.set(new IdentityHashMap<>(8));
            lastBail = "none";
        }

        public static String diag() {
            ReflectHandles h = HANDLES;
            return "SurfaceCompiler(seq=" + (h != null && h.seqList != null)
                    + ", test=" + (h != null && h.testIf != null && h.testThen != null)
                    + ", tb=" + tbSeen
                    + ", rootCls=" + lastRootCls
                    + ", bail=" + lastBail + ")";
        }

        private static ReflectHandles getHandles() {
            ReflectHandles h = HANDLES;
            if (h != null) return h;
            synchronized (SurfaceCompiler.class) {
                h = HANDLES;
                if (h != null) return h;
                Field seq = null, tIf = null, tThen = null, bTest = null, nInv = null;
                try {
                    for (Class<?> inner : SurfaceRules.class.getDeclaredClasses()) {
                        String sn = inner.getSimpleName();
                        if (sn.equals("SequenceRuleSource")) seq = findField(inner, "sequence");
                        else if (sn.equals("TestRuleSource")) {
                            tIf = findField(inner, "ifTrue");
                            tThen = findField(inner, "thenRun");
                        } else if (sn.equals("BiomeConditionSource")) {
                            bTest = findField(inner, "biomeNameTest");
                        } else if (sn.equals("NotConditionSource")) {
                            nInv = findField(inner, "invert");
                        }
                    }
                    ReflectHandles created = new ReflectHandles(seq, tIf, tThen, bTest, nInv);
                    HANDLES = created;
                    if (!created.ok) {
                        LOG.warn("[Concorde v{}] SurfaceCompiler reflection init incomplete; passing through.", MOD_VERSION);
                    }
                    return created;
                } catch (Throwable t) {
                    ReflectHandles failed = new ReflectHandles(null, null, null, null, null);
                    HANDLES = failed;
                    LOG.warn("[Concorde v{}] SurfaceCompiler reflection init failed: {}", MOD_VERSION, t.toString());
                    return failed;
                }
            }
        }

        private static GenCache cacheFor(SurfaceRules.RuleSource root) {
            var cur = ROOT_CACHE.get();
            var hit = cur.get(root);
            if (hit != null) return hit;

            if (cur.size() >= 64) return null;
            var created = new GenCache();
            for (int spin = 0; spin < 8; spin++) {
                cur = ROOT_CACHE.get();
                hit = cur.get(root);
                if (hit != null) return hit;
                if (cur.size() >= 64) return null;
                var next = new IdentityHashMap<SurfaceRules.RuleSource, GenCache>(cur.size() + 4);
                next.putAll(cur);
                next.put(root, created);
                if (ROOT_CACHE.compareAndSet(cur, next)) return created;
            }
            return null;
        }

        private static boolean collectOrCacheChunkBiomes(ChunkAccess c, Registry<Biome> reg, SurfaceScratch scratch) {
            if ((Object) c instanceof BiomeMaskHolder holder) {
                long[] cached = holder.concorde$getBiomeWords(reg);
                if (cached != null) {
                    scratch.mergeWords(cached, holder.concorde$getSingleBiome(reg));
                    return true;
                }
            }
            scratch.beginChunk();
            LevelChunkSection[] secs = c.getSections();
            for (int sy = 0; sy < secs.length; sy++) {
                LevelChunkSection sec = secs[sy];
                if (sec == null) continue;
                sec.getBiomes().getAll(scratch);
                if (scratch.sawUnmapped) return false;
            }
            long[] words = scratch.chunkBits.toLongArray();
            Holder<Biome> single = (scratch.chunkDistinct == 1) ? scratch.chunkSingle : null;
            if ((Object) c instanceof BiomeMaskHolder holder && words.length > 0
                    && c.getPersistedStatus().isOrAfter(ChunkStatus.BIOMES)) {
                holder.concorde$setBiomeMask(reg, words, single);
            }
            scratch.mergeWords(words, single);
            return true;
        }

        private static boolean collectExactHaloBiomes(ChunkAccess chunk, BiomeManager biomeManager,
                                                      Registry<Biome> reg, SurfaceScratch scratch) {
            scratch.beginHalo(reg);
            if (!collectOrCacheChunkBiomes(chunk, reg, scratch)) {
                lastBail = "unmapped-biome";
                return false;
            }
            if (biomeManager == null) return false;
            BiomeManager.NoiseBiomeSource src = ((BiomeManagerAccessor) (Object) biomeManager).concorde$getNoiseBiomeSource();
            if (!(src instanceof WorldGenRegion wgr)) {
                lastBail = "non-wgr-src";
                return false;
            }
            ChunkPos cp = chunk.getPos();
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dz == 0) continue;
                    int ncx = cp.x + dx;
                    int ncz = cp.z + dz;
                    if (!wgr.hasChunk(ncx, ncz)) {
                        lastBail = "missing-nbr";
                        return false;
                    }
                    if (!collectOrCacheChunkBiomes(wgr.getChunk(ncx, ncz), reg, scratch)) {
                        lastBail = "unmapped-biome";
                        return false;
                    }
                }
            }
            return !scratch.haloBits.isEmpty();
        }

        public static SurfaceRules.RuleSource sliceForChunk(SurfaceRules.RuleSource root, ChunkAccess chunk,
                                                            BiomeManager biomeManager, Registry<Biome> reg) {
            TL_SINGLE_BIOME.remove();
            if (root == null || reg == null) return root;
            String clsName = root.getClass().getName();
            if (!clsName.equals(lastRootCls)) lastRootCls = clsName;
            ReflectHandles h = getHandles();
            if (!h.ok) {
                lastBail = "reflect-fail";
                return root;
            }

            long t0 = System.nanoTime();
            SurfaceScratch scratch = TL_SCRATCH.get();
            if (!collectExactHaloBiomes(chunk, biomeManager, reg, scratch)) {
                return root;
            }

            // If ALL 9 chunks in the 3x3 halo share 1 single biome, SurfaceRules.Context can bypass Voronoi completely!
            if (scratch.haloSingle != null && scratch.haloBits.cardinality() == 1) {
                TL_SINGLE_BIOME.set(scratch.haloSingle);
                ConcordeTelemetry.surfaceSingleBiome.increment();
            }

            long[] words = scratch.haloBits.toLongArray();
            if (words.length == 0) {
                lastBail = "empty-biomes";
                return root;
            }

            GenCache byKey = cacheFor(root);
            if (byKey == null) {
                lastBail = "root-cap";
                return root;
            }

            scratch.probe.reset(words);
            SurfaceRules.RuleSource hit = byKey.get(scratch.probe);
            if (hit != null) {
                if (!lastBail.equals("none")) lastBail = "none";
                ConcordeTelemetry.surfaceChunksSliced.increment();
                ConcordeTelemetry.surfaceNanos.add(System.nanoTime() - t0);
                return hit;
            }

            int card = scratch.haloBits.cardinality();
            Set<ResourceKey<Biome>> biomes = new HashSet<>(Math.max(4, card));
            for (int id = scratch.haloBits.nextSetBit(0); id >= 0; id = scratch.haloBits.nextSetBit(id + 1)) {
                Biome b = reg.byId(id);
                if (b != null) reg.getResourceKey(b).ifPresent(biomes::add);
            }
            if (biomes.isEmpty() || biomes.size() != card) {
                lastBail = "no-keys";
                return root;
            }

            int[] stats = new int[2];
            SurfaceRules.RuleSource out = pruneRule(root, biomes, h, stats);
            if (out == null) out = EMPTY_RULE;
            if (out == root) {
                lastBail = "unchanged";
            } else if (!lastBail.equals("none")) {
                lastBail = "none";
            }
            ConcordeTelemetry.surfaceRulesBefore.add(Math.max(stats[0], stats[1]));
            ConcordeTelemetry.surfaceRulesAfter.add(Math.max(1, stats[1]));
            byKey.put(new BiomeMaskKey(words), out);
            ConcordeTelemetry.surfaceChunksSliced.increment();
            ConcordeTelemetry.surfaceNanos.add(System.nanoTime() - t0);
            return out;
        }

        private static boolean isVanillaRule(Object obj) {
            return obj != null && obj.getClass().getName().startsWith(SR_PKG);
        }

        @SuppressWarnings("unchecked")
        private static SurfaceRules.RuleSource pruneRule(SurfaceRules.RuleSource rule, Set<ResourceKey<Biome>> biomes,
                                                         ReflectHandles h, int[] stats) {
            if (rule == null) return null;
            stats[0]++;
            try {
                Class<?> cls = rule.getClass();
                if (cls.getName().contains("NamespacedSurfaceRuleSource")) {
                    if (!tbSeen) tbSeen = true;
                    TbHandles tb = TB_HANDLES.get(cls);
                    if (!tb.ok) return rule;
                    Map<String, SurfaceRules.RuleSource> origMap =
                            (Map<String, SurfaceRules.RuleSource>) tb.byNs.get(rule);
                    SurfaceRules.RuleSource origBase = (SurfaceRules.RuleSource) tb.base.get(rule);

                    Set<String> activeNs = new HashSet<>(4);
                    for (ResourceKey<Biome> rk : biomes) activeNs.add(rk.location().getNamespace());
                    if (activeNs.size() > 1 && tb.ctor == null) {
                        lastBail = "tb-ctor-null";
                        return rule;
                    }

                    SurfaceRules.RuleSource pBase = origBase != null ? pruneRule(origBase, biomes, h, stats) : null;
                    Map<String, SurfaceRules.RuleSource> prunedMap = new HashMap<>(4);
                    if (origMap != null) {
                        for (String ns : activeNs) {
                            SurfaceRules.RuleSource sub = origMap.get(ns);
                            if (sub != null) {
                                SurfaceRules.RuleSource ps = pruneRule(sub, biomes, h, stats);
                                if (ps != null) prunedMap.put(ns, ps);
                            }
                        }
                    }

                    if (prunedMap.isEmpty()) return pBase;
                    if (activeNs.size() == 1 && prunedMap.size() == 1) {
                        SurfaceRules.RuleSource onlyNs = prunedMap.values().iterator().next();
                        if (pBase == null) return onlyNs;
                        if (isVanillaRule(onlyNs) && onlyNs.getClass().getSimpleName().equals("BlockRuleSource")) {
                            return onlyNs;
                        }
                        stats[1]++;
                        return SurfaceRules.sequence(onlyNs, pBase);
                    }
                    if (tb.ctor == null) return rule;
                    ImmutableMap<String, SurfaceRules.RuleSource> imMap = ImmutableMap.copyOf(prunedMap);
                    SurfaceRules.RuleSource safeBase = pBase != null ? pBase : EMPTY_RULE;
                    stats[1]++;
                    return tb.mapFirst
                            ? (SurfaceRules.RuleSource) tb.ctor.newInstance(imMap, safeBase)
                            : (SurfaceRules.RuleSource) tb.ctor.newInstance(safeBase, imMap);
                }

                if (!isVanillaRule(rule)) {
                    stats[1]++;
                    return rule;
                }

                String sn = cls.getSimpleName();
                if (sn.equals("SequenceRuleSource")) {
                    List<SurfaceRules.RuleSource> seq = (List<SurfaceRules.RuleSource>) h.seqList.get(rule);
                    List<SurfaceRules.RuleSource> keep = new ArrayList<>(Math.min(8, seq.size()));
                    boolean changed = false;
                    int keptBefore = stats[1];
                    for (SurfaceRules.RuleSource child : seq) {
                        SurfaceRules.RuleSource p = pruneRule(child, biomes, h, stats);
                        if (p == null) { changed = true; continue; }
                        if (p != child) changed = true;
                        keep.add(p);
                        if (isVanillaRule(p) && p.getClass().getSimpleName().equals("BlockRuleSource")) {
                            if (keep.size() < seq.size()) changed = true;
                            break;
                        }
                    }
                    if (keep.isEmpty()) { stats[1] = keptBefore; return null; }
                    stats[1]++;
                    if (!changed) return rule;
                    if (keep.size() == 1) return keep.get(0);
                    return SurfaceRules.sequence(keep.toArray(new SurfaceRules.RuleSource[0]));
                }
                if (sn.equals("TestRuleSource")) {
                    SurfaceRules.ConditionSource cond = (SurfaceRules.ConditionSource) h.testIf.get(rule);
                    SurfaceRules.RuleSource thenRun = (SurfaceRules.RuleSource) h.testThen.get(rule);
                    int v = evalStaticCond(cond, biomes, h);
                    if (v == -1) return null;
                    SurfaceRules.RuleSource pt = pruneRule(thenRun, biomes, h, stats);
                    if (pt == null) return null;
                    if (v == 1) return pt;
                    stats[1]++;
                    return pt == thenRun ? rule : SurfaceRules.ifTrue(cond, pt);
                }
            } catch (Throwable ignored) { }
            stats[1]++;
            return rule;
        }

        @SuppressWarnings("unchecked")
        private static int evalStaticCond(SurfaceRules.ConditionSource cond, Set<ResourceKey<Biome>> biomes,
                                          ReflectHandles h) throws Exception {
            if (!isVanillaRule(cond)) return 0;
            String sn = cond.getClass().getSimpleName();
            if (sn.equals("BiomeConditionSource") && h.biomeTest != null) {
                Predicate<ResourceKey<Biome>> pred = (Predicate<ResourceKey<Biome>>) h.biomeTest.get(cond);
                boolean anyT = false, anyF = false;
                for (ResourceKey<Biome> rk : biomes) {
                    if (pred.test(rk)) anyT = true; else anyF = true;
                    if (anyT && anyF) return 0;
                }
                return anyT ? 1 : -1;
            }
            if (sn.equals("NotConditionSource") && h.notInvert != null) {
                int inner = evalStaticCond((SurfaceRules.ConditionSource) h.notInvert.get(cond), biomes, h);
                return -inner;
            }
            return 0;
        }
    }

    /* =========================================================================
     * 6. NOISE BAND ENGINE v8.0
     * ========================================================================= */
    public static final class NoiseBandEngine {
        public static final class ChunkScratchSlab {
            public final int[] prelim = new int[25];
            public final short[] topWorld = new short[256];
            public final short[] topOcean = new short[256];
            public boolean[] dirty = new boolean[32];
            public boolean[] wasEmpty = new boolean[32];
            public short[] nonEmpty = new short[32];
            public short[] tickBlk = new short[32];
            public short[] tickFld = new short[32];
            public BlockState[] firstState = new BlockState[32];
            public boolean[] uniformSame = new boolean[32];
            public BlockState[][] secBufs = new BlockState[32][];
            public final net.minecraft.core.BlockPos.MutableBlockPos mpos =
                    new net.minecraft.core.BlockPos.MutableBlockPos();

            public void ensureSections(int len) {
                if (dirty.length < len) {
                    dirty = new boolean[len];
                    wasEmpty = new boolean[len];
                    nonEmpty = new short[len];
                    tickBlk = new short[len];
                    tickFld = new short[len];
                    firstState = new BlockState[len];
                    uniformSame = new boolean[len];
                    secBufs = Arrays.copyOf(secBufs, len);
                }
            }

            public BlockState[] getOrInitSecBuf(int sy, BlockState air) {
                BlockState[] b = secBufs[sy];
                if (b == null) {
                    b = new BlockState[4096];
                    secBufs[sy] = b;
                }
                Arrays.fill(b, air);
                return b;
            }
        }

        public static final ThreadLocal<ChunkScratchSlab> SLAB = ThreadLocal.withInitial(ChunkScratchSlab::new);
        private static final ThreadLocal<int[]> TL_BAND = ThreadLocal.withInitial(() -> new int[]{-1, -1});

        public static void setActiveBand(int lo, int hi) {
            int[] b = TL_BAND.get();
            b[0] = lo;
            b[1] = hi;
        }

        public static void clearActiveBand() {
            int[] b = TL_BAND.get();
            b[0] = -1;
            b[1] = -1;
        }

        public static boolean hasActiveBand() { return TL_BAND.get()[0] >= 0; }
        public static int bandLo() { return TL_BAND.get()[0]; }
        public static int bandHi() { return TL_BAND.get()[1]; }

        public static int[] samplePrelimGrid(NoiseChunk nc, int chunkMinX, int chunkMinZ, int[] grid) {
            for (int gz = 0; gz < 5; gz++) {
                int wz = chunkMinZ + (gz << 2);
                int row = gz * 5;
                for (int gx = 0; gx < 5; gx++) {
                    grid[row + gx] = nc.preliminarySurfaceLevel(chunkMinX + (gx << 2), wz);
                }
            }
            return grid;
        }

        public static int maxOf(int[] grid) {
            int m = grid[0];
            for (int i = 1; i < grid.length; i++) if (grid[i] > m) m = grid[i];
            return m;
        }

        public static void fillUniformSectionO1(LevelChunkSection section, BlockState state,
                                                short nonEmpty, short tickBlk, short tickFld) {
            PalettedContainer<BlockState> single = new PalettedContainer<>(
                    Block.BLOCK_STATE_REGISTRY, state, PalettedContainer.Strategy.SECTION_STATES);
            LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
            acc.concorde$setStates(single);
            acc.concorde$setNonEmptyBlockCount(nonEmpty);
            acc.concorde$setTickingBlockCount(tickBlk);
            acc.concorde$setTickingFluidCount(tickFld);
        }

        public static void commitHeightmaps(ChunkAccess chunk, short[] topWorld, short[] topOcean, int minY) {
            Heightmap worldHm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
            Heightmap oceanHm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
            var stone = Blocks.STONE.defaultBlockState();
            for (int z = 0; z < 16; z++) {
                int row = z << 4;
                for (int x = 0; x < 16; x++) {
                    int wy = topWorld[row | x];
                    if (wy >= minY) worldHm.update(x, wy, z, stone);
                    int oy = topOcean[row | x];
                    if (oy >= minY) oceanHm.update(x, oy, z, stone);
                }
            }
        }
    }

    /* =========================================================================
     * 7. COMMANDS (2-mode: subsonic | supersonic)
     * ========================================================================= */
    public static final class ConcordeCommands {
        static void register(CommandDispatcher<CommandSourceStack> d) {
            d.register(Commands.literal("concorde")
                    .requires(src -> src.hasPermission(2))
                    .then(Commands.literal("stats")
                            .executes(ctx -> {
                                ctx.getSource().sendSuccess(() -> Component.literal(ConcordeTelemetry.summary()), false);
                                return 1;
                            })
                            .then(Commands.literal("reset").executes(ctx -> {
                                ConcordeTelemetry.reset();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] Telemetry reset."), true);
                                return 1;
                            })))
                    .then(Commands.literal("cps").executes(ctx -> {
                        ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
                        String parReason = ParallelMailbox.disabledReason();
                        ctx.getSource().sendSuccess(() -> Component.literal(
                                String.format(Locale.ROOT, "[Concorde v%s] live=%.2f CPS | totalFull=%d | profile=%s | par=%s",
                                        MOD_VERSION, ConcordeTelemetry.recentCps(), ConcordeTelemetry.totalFullChunks.sum(),
                                        cfg.profile, parReason.equals("none") ? "ACTIVE" : "YIELDED(" + parReason + ")")), false);
                        return 1;
                    }))
                    .then(Commands.literal("diag").executes(ctx -> {
                        String msg = String.join("\n",
                                "=== Concorde v" + MOD_VERSION + " Diagnostics ===",
                                SurfaceCompiler.diag(),
                                PlacementStreams.diag(),
                                ParallelMailbox.diag(),
                                String.format(Locale.ROOT, "Yields: c2me=%s noisium=%s zfastnoise=%s noiseboost=%s moonrise=%s chunkopt=%s polycore=%s zeroseek=%s fastchunkgen=%s sleepium=%s scalablelux=%s slo=%s create=%s vs2=%s cubic=%s",
                                        ModFlags.HAS_C2ME, ModFlags.HAS_NOISIUM, ModFlags.HAS_ZFASTNOISE, ModFlags.HAS_NOISE_BOOST,
                                        ModFlags.HAS_MOONRISE, ModFlags.HAS_CHUNKOPT, ModFlags.HAS_POLYCORE,
                                        ModFlags.HAS_ZEROSEEK, ModFlags.HAS_FASTCHUNKGEN, ModFlags.HAS_SLEEPIUM,
                                        ModFlags.HAS_SCALABLELUX, ModFlags.HAS_SLO, ModFlags.HAS_CREATE,
                                        ModFlags.HAS_VS2, ModFlags.HAS_CUBIC));
                        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                        return 1;
                    }))
                    .then(Commands.literal("stages")
                            .executes(ctx -> {
                                ctx.getSource().sendSuccess(() -> Component.literal(StageProfiler.summary()), false);
                                return 1;
                            })
                            .then(Commands.literal("on").executes(ctx -> {
                                ConcordeConfig.setValue("stages", Boolean.TRUE);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] stageProfiler -> true"), true);
                                return 1;
                            }))
                            .then(Commands.literal("off").executes(ctx -> {
                                ConcordeConfig.setValue("stages", Boolean.FALSE);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] stageProfiler -> false"), true);
                                return 1;
                            }))
                            .then(Commands.literal("reset").executes(ctx -> {
                                StageProfiler.reset();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] stageProfiler reset."), true);
                                return 1;
                            })))
                    .then(Commands.literal("profile").then(Commands.argument("name", StringArgumentType.word())
                            .executes(ctx -> {
                                String n = StringArgumentType.getString(ctx, "name").toLowerCase(Locale.ROOT);
                                if (!n.equals("subsonic") && !n.equals("supersonic")) {
                                    ctx.getSource().sendFailure(Component.literal("Profiles: subsonic (single-thread) | supersonic (parallel stages)"));
                                    return 0;
                                }
                                ConcordeConfig.applyProfile(n);
                                clearAllCaches();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] profile -> " + n + " (caches cleared)"), true);
                                return 1;
                            })))
                    .then(Commands.literal("threads").then(Commands.argument("count", IntegerArgumentType.integer(0, 64))
                            .executes(ctx -> {
                                int n = Mth.clamp(IntegerArgumentType.getInteger(ctx, "count"), 0, 64);
                                ConcordeConfig.setValue("parallelMaxThreads", n);
                                ctx.getSource().sendSuccess(() -> Component.literal(
                                        "[Concorde v" + MOD_VERSION + "] parallelMaxThreads=" + n + " (applies on next server start or pool recycle)"), true);
                                return 1;
                            })))
                    .then(Commands.literal("reload").executes(ctx -> {
                        ConcordeConfig.load();
                        SlipstreamIO.applyCompressionMode(ConcordeConfig.current().compressionMode);
                        clearAllCaches();
                        ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] Reloaded & cleared caches (active parallel tickets preserved)."), true);
                        return 1;
                    }))
                    .then(Commands.literal("compression").then(Commands.argument("mode", StringArgumentType.word())
                            .executes(ctx -> {
                                String m = StringArgumentType.getString(ctx, "mode").toLowerCase(Locale.ROOT);
                                if (!m.equals("server") && !m.equals("deflate") && !m.equals("lz4")) {
                                    ctx.getSource().sendFailure(Component.literal("Use: server | deflate | lz4"));
                                    return 0;
                                }
                                ConcordeConfig.setValue("compressionMode", m);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] compression=" + m), true);
                                return 1;
                            })))
                    .then(Commands.literal("deflatelevel").then(Commands.argument("level", IntegerArgumentType.integer(1, 9))
                            .executes(ctx -> {
                                int lvl = Mth.clamp(IntegerArgumentType.getInteger(ctx, "level"), 1, 9);
                                ConcordeConfig.setValue("deflateLevel", lvl);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] deflateLevel=" + lvl), true);
                                return 1;
                            })))
                    .then(Commands.literal("toggle").then(Commands.argument("module", StringArgumentType.word())
                            .executes(ctx -> {
                                String mod = StringArgumentType.getString(ctx, "module").toLowerCase(Locale.ROOT);
                                Boolean val = ConcordeConfig.toggle(mod);
                                if (val == null) {
                                    ctx.getSource().sendFailure(Component.literal(
                                            "all|banding|strictbanding|jagged|cse|wrapsc|baseheight|surface|placement|ore|jigsaw|jigsawlayout|fastlight|dynlight|parallel|spawnpar|directnbt|deflate|unload|stages|debug"));
                                    return 0;
                                }
                                if (mod.equals("cse") || mod.equals("wrapsc") || mod.equals("surface")
                                        || mod.equals("placement") || mod.equals("ore") || mod.equals("baseheight")
                                        || mod.equals("jigsaw")) {
                                    clearAllCaches();
                                }
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v" + MOD_VERSION + "] " + mod + " -> " + val), true);
                                return 1;
                            })))
            );
        }
    }
}
