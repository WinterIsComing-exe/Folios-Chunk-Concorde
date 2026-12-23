package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ConcordeFlow;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.EventHandlers;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.FastChunkNbt;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoSleepEngine;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoWakeScheduler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ParallelMailbox;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SaveHandler;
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
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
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
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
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
import java.util.function.Predicate;

@Mod(FoliosChunkConcorde1.MOD_ID)
public final class FoliosChunkConcorde1 {
    public static final String MOD_ID = "folioschunkconcorde";
    public static final Logger LOG = LogUtils.getLogger();

    public static volatile boolean HAS_C2ME;
    public static volatile boolean HAS_NOISIUM;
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
    public static volatile boolean HAS_MODERNFIX;
    public static volatile boolean HAS_NOISE_BOOST;
    public static volatile boolean HAS_SLO;
    public static volatile boolean HAS_CREATE;
    public static volatile boolean HAS_VS2;
    public static volatile boolean HAS_CUBIC;
    public static volatile boolean HAS_LOD;

    public static volatile MinecraftServer ACTIVE_SERVER;
    public static volatile boolean SERVER_STARTED;

    public FoliosChunkConcorde1(IEventBus modBus, ModContainer container) {
        detectMods();
        ConcordeConfig.load();
        ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
        SlipstreamIO.applyCompressionMode(cfg.compressionMode);
        NeoForge.EVENT_BUS.register(ServerHooks.class);
        NeoForge.EVENT_BUS.register(EventHandlers.class);
        // Always register SaveHandler so pre-existing sleeping chunks never lose wake persistence.
        NeoForge.EVENT_BUS.register(SaveHandler.class);
        LOG.info("[Concorde v7.0] Loaded profile={} (c2me={}, noisium={}, lithium={}, moonrise={}, chunkopt={}, polycore={}, zeroseek={}, fastchunkgen={}, sleepium={}, scalablelux={}, slo={}, create={}, vs2={}, tb={}, biolith={}, lithostitched={}, comp={}@{})",
                cfg.profile, HAS_C2ME, HAS_NOISIUM, HAS_LITHIUM, HAS_MOONRISE,
                HAS_CHUNKOPT, HAS_POLYCORE, HAS_ZEROSEEK, HAS_FASTCHUNKGEN, HAS_SLEEPIUM,
                HAS_SCALABLELUX, HAS_SLO, HAS_CREATE, HAS_VS2, HAS_TERRABLENDER, HAS_BIOLITH,
                HAS_LITHOSTITCHED, cfg.compressionMode, cfg.deflateLevel);
    }

    private static boolean hasAny(LoadingModList list, String... ids) {
        for (String id : ids) {
            if (list.getModFileById(id) != null) return true;
        }
        return false;
    }

    static void detectMods() {
        var list = LoadingModList.get();
        if (list == null) return;
        HAS_C2ME = hasAny(list, "c2me", "c2me_base", "c2me_opts_dfc", "c2me_opts_worldgen_general",
                "c2me_opts_worldgen_vanilla", "c2me_opts_chunkio", "c2me_rewrites_chunk_serializer",
                "c2me_rewrites_chunk_system", "c2me_rewrites_chunkio", "c2me_threading_worldgen");
        HAS_NOISIUM = hasAny(list, "noisium", "noisiumforked", "noisiumed", "fastnoise", "zfastnoise");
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
        HAS_MODERNFIX = hasAny(list, "modernfix");
        HAS_NOISE_BOOST = hasAny(list, "noise_boost", "noiseboost");
        HAS_SLO = hasAny(list, "structure_layout_optimizer");
        HAS_CREATE = hasAny(list, "create");
        HAS_VS2 = hasAny(list, "valkyrienskies", "vs2");
        HAS_CUBIC = hasAny(list, "cubicchunks", "immersive_portals");
        HAS_LOD = hasAny(list, "distanthorizons", "voxy", "bobby");
    }

    /**
     * Clears non-locking caches safely while server is live.
     * NEVER clears ParallelMailbox.ACTIVE_TICKETS here (only resetOnStop() after workers exit!).
     */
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
        public static void onServerStarted(ServerStartedEvent e) {
            ACTIVE_SERVER = e.getServer();
            SERVER_STARTED = true;
            SlipstreamIO.applyCompressionMode(ConcordeConfig.current().compressionMode);
            SlipstreamIO.setShuttingDown(false);
            SlipstreamIO.resetState();
            ParallelMailbox.resetOnStop();
            FastChunkNbt.bindServer(e.getServer());
            GeoWakeScheduler.reset();
            StageProfiler.reset();
            ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
            LOG.info("[Concorde v7.0] Active profile={} ({} cores, freeHeap={}MB). Run /concorde stats",
                    cfg.profile, Runtime.getRuntime().availableProcessors(), freeHeapMB());
            if (!HAS_SCALABLELUX && !HAS_MOONRISE) {
                LOG.info("[Concorde v7.0] Tip: standalone ScalableLux removes vanilla lighting bottlenecks on tall modded terrain.");
            }
            if (HAS_NOISIUM) {
                LOG.info("[Concorde v7.0] Note: Noisium/Noisiumed detected — Concorde yields NoiseGenDoFillMixin automatically.");
            }
        }

        @SubscribeEvent
        public static void onServerTickPost(ServerTickEvent.Post e) {
            MinecraftServer srv = e.getServer();
            if (srv == null) return;
            SlipstreamIO.onServerTick(srv);
            GeoWakeScheduler.onServerTick(srv);
        }

        @SubscribeEvent
        public static void onServerStopping(ServerStoppingEvent e) {
            SERVER_STARTED = false;
            SlipstreamIO.setShuttingDown(true);
            boolean drained = ConcordeFlow.shutdown();
            if (!drained) {
                LOG.warn("[Concorde v7.0] Worker pool did not drain cleanly before shutdown timeout.");
            }
            ParallelMailbox.resetOnStop();
            GeoWakeScheduler.reset();
        }

        @SubscribeEvent
        public static void onServerStopped(ServerStoppedEvent e) {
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
     * 1. IMMUTABLE SNAPSHOT CONFIG (exact | safe [default] | safe_dag | geosleep | turbo)
     *    Fixes torn multi-field updates across /concorde profile, reload & toggle.
     * ========================================================================= */
    public static final class ConcordeConfig {
        public static final class ConfigSnapshot {
            public final int version;
            public final boolean enabled;
            public final String profile;
            public final boolean geoSleepEnabled;
            public final boolean smartApertures;
            public final boolean protectCaveBiomes;
            public final boolean turboZeroCarvers;
            public final boolean skipPreGenMobSpawns;
            public final int crustDepth;
            public final int wakeTriggerDistance;
            public final int wakeCommitsPerTick;
            public final int wakeRadiusChunks;
            public final boolean noiseBanding;
            public final boolean strictIntervalBanding;
            public final boolean jaggedGuard;
            public final boolean dfCse;
            public final boolean wrapShortCircuit;
            public final boolean baseHeightCache;
            public final boolean surfaceCompiler;
            public final boolean placementStreams;
            public final boolean fastOre;
            public final boolean diskColumns;
            public final boolean fastJigsaw;
            public final boolean jigsawLayout;
            public final boolean fastLightSources;
            public final boolean skipDynamicLightBlocks;
            public final boolean parallelStages;
            public final boolean parallelSpawn;
            public final int parallelMaxThreads;
            public final boolean directNbtSerialize;
            public final boolean negativeReadCache;
            public final boolean fluidSkip;
            public final boolean skipEmptyPoiEntities;
            public final boolean pooledDeflate;
            public final boolean cruiseMode;
            public final boolean stageProfiler;
            public final boolean debugCounters;
            public final String pregenMode;
            public final String compressionMode;
            public final int deflateLevel;

            ConfigSnapshot(int version, boolean enabled, String profile,
                           boolean geoSleepEnabled, boolean smartApertures, boolean protectCaveBiomes,
                           boolean turboZeroCarvers, boolean skipPreGenMobSpawns,
                           int crustDepth, int wakeTriggerDistance, int wakeCommitsPerTick, int wakeRadiusChunks,
                           boolean noiseBanding, boolean strictIntervalBanding, boolean jaggedGuard,
                           boolean dfCse, boolean wrapShortCircuit, boolean baseHeightCache,
                           boolean surfaceCompiler, boolean placementStreams, boolean fastOre,
                           boolean diskColumns, boolean fastJigsaw, boolean jigsawLayout,
                           boolean fastLightSources, boolean skipDynamicLightBlocks,
                           boolean parallelStages, boolean parallelSpawn, int parallelMaxThreads,
                           boolean directNbtSerialize, boolean negativeReadCache, boolean fluidSkip,
                           boolean skipEmptyPoiEntities, boolean pooledDeflate, boolean cruiseMode,
                           boolean stageProfiler, boolean debugCounters,
                           String pregenMode, String compressionMode, int deflateLevel) {
                this.version = version;
                this.enabled = enabled;
                this.profile = profile;
                this.geoSleepEnabled = geoSleepEnabled;
                this.smartApertures = smartApertures;
                this.protectCaveBiomes = protectCaveBiomes;
                this.turboZeroCarvers = turboZeroCarvers;
                this.skipPreGenMobSpawns = skipPreGenMobSpawns;
                this.crustDepth = crustDepth;
                this.wakeTriggerDistance = wakeTriggerDistance;
                this.wakeCommitsPerTick = wakeCommitsPerTick;
                this.wakeRadiusChunks = wakeRadiusChunks;
                this.noiseBanding = noiseBanding;
                this.strictIntervalBanding = strictIntervalBanding;
                this.jaggedGuard = jaggedGuard;
                this.dfCse = dfCse;
                this.wrapShortCircuit = wrapShortCircuit;
                this.baseHeightCache = baseHeightCache;
                this.surfaceCompiler = surfaceCompiler;
                this.placementStreams = placementStreams;
                this.fastOre = fastOre;
                this.diskColumns = diskColumns;
                this.fastJigsaw = fastJigsaw;
                this.jigsawLayout = jigsawLayout;
                this.fastLightSources = fastLightSources;
                this.skipDynamicLightBlocks = skipDynamicLightBlocks;
                this.parallelStages = parallelStages;
                this.parallelSpawn = parallelSpawn;
                this.parallelMaxThreads = parallelMaxThreads;
                this.directNbtSerialize = directNbtSerialize;
                this.negativeReadCache = negativeReadCache;
                this.fluidSkip = fluidSkip;
                this.skipEmptyPoiEntities = skipEmptyPoiEntities;
                this.pooledDeflate = pooledDeflate;
                this.cruiseMode = cruiseMode;
                this.stageProfiler = stageProfiler;
                this.debugCounters = debugCounters;
                this.pregenMode = pregenMode;
                this.compressionMode = compressionMode;
                this.deflateLevel = deflateLevel;
            }
        }

        private static int versionCounter = 1;
        private static volatile ConfigSnapshot CURRENT = new ConfigSnapshot(
                1, true, "safe",
                false, false, true,
                false, false,
                20, 24, 2, 1,
                true, false, true,
                true, true, true,
                true, true, true,
                false, true, true,
                true, true,
                false, false, 0,
                true, true, false,
                true, true, true,
                false, false,
                "auto", "deflate", 1
        );

        public static ConfigSnapshot current() {
            return CURRENT;
        }

        private static Path path() {
            return FMLPaths.CONFIGDIR.get().resolve(MOD_ID + ".properties");
        }

        private static synchronized void install(ConfigSnapshot next, boolean saveFile) {
            CURRENT = next;
            if (saveFile) saveLocked(next);
            GeoSleepEngine.refreshActiveRuntimeSleep();
            if (!next.geoSleepEnabled) {
                GeoWakeScheduler.clearPending();
            }
        }

        public static synchronized void bumpVersion() {
            ConfigSnapshot c = CURRENT;
            install(copyWith(c, ++versionCounter, null, null), false);
        }

        private static ConfigSnapshot copyWith(ConfigSnapshot c, int ver, String key, Object val) {
            boolean enabled = c.enabled;
            String profile = c.profile;
            boolean geoSleepEnabled = c.geoSleepEnabled;
            boolean smartApertures = c.smartApertures;
            boolean protectCaveBiomes = c.protectCaveBiomes;
            boolean turboZeroCarvers = c.turboZeroCarvers;
            boolean skipPreGenMobSpawns = c.skipPreGenMobSpawns;
            int crustDepth = c.crustDepth;
            int wakeTriggerDistance = c.wakeTriggerDistance;
            int wakeCommitsPerTick = c.wakeCommitsPerTick;
            int wakeRadiusChunks = c.wakeRadiusChunks;
            boolean noiseBanding = c.noiseBanding;
            boolean strictIntervalBanding = c.strictIntervalBanding;
            boolean jaggedGuard = c.jaggedGuard;
            boolean dfCse = c.dfCse;
            boolean wrapShortCircuit = c.wrapShortCircuit;
            boolean baseHeightCache = c.baseHeightCache;
            boolean surfaceCompiler = c.surfaceCompiler;
            boolean placementStreams = c.placementStreams;
            boolean fastOre = c.fastOre;
            boolean diskColumns = c.diskColumns;
            boolean fastJigsaw = c.fastJigsaw;
            boolean jigsawLayout = c.jigsawLayout;
            boolean fastLightSources = c.fastLightSources;
            boolean skipDynamicLightBlocks = c.skipDynamicLightBlocks;
            boolean parallelStages = c.parallelStages;
            boolean parallelSpawn = c.parallelSpawn;
            int parallelMaxThreads = c.parallelMaxThreads;
            boolean directNbtSerialize = c.directNbtSerialize;
            boolean negativeReadCache = c.negativeReadCache;
            boolean fluidSkip = c.fluidSkip;
            boolean skipEmptyPoiEntities = c.skipEmptyPoiEntities;
            boolean pooledDeflate = c.pooledDeflate;
            boolean cruiseMode = c.cruiseMode;
            boolean stageProfiler = c.stageProfiler;
            boolean debugCounters = c.debugCounters;
            String pregenMode = c.pregenMode;
            String compressionMode = c.compressionMode;
            int deflateLevel = c.deflateLevel;

            if (key != null) {
                switch (key) {
                    case "all" -> enabled = (Boolean) val;
                    case "geosleep" -> geoSleepEnabled = (Boolean) val;
                    case "apertures" -> smartApertures = (Boolean) val;
                    case "cavebiomes" -> protectCaveBiomes = (Boolean) val;
                    case "banding" -> noiseBanding = (Boolean) val;
                    case "strictbanding" -> strictIntervalBanding = (Boolean) val;
                    case "jagged" -> jaggedGuard = (Boolean) val;
                    case "cse" -> dfCse = (Boolean) val;
                    case "wrapsc" -> wrapShortCircuit = (Boolean) val;
                    case "baseheight" -> baseHeightCache = (Boolean) val;
                    case "surface" -> surfaceCompiler = (Boolean) val;
                    case "placement" -> placementStreams = (Boolean) val;
                    case "ore" -> fastOre = (Boolean) val;
                    case "disk" -> diskColumns = (Boolean) val;
                    case "jigsaw" -> fastJigsaw = (Boolean) val;
                    case "jigsawlayout" -> jigsawLayout = (Boolean) val;
                    case "fastlight" -> fastLightSources = (Boolean) val;
                    case "dynlight" -> skipDynamicLightBlocks = (Boolean) val;
                    case "parallel" -> parallelStages = (Boolean) val;
                    case "spawnpar" -> parallelSpawn = (Boolean) val;
                    case "directnbt" -> directNbtSerialize = (Boolean) val;
                    case "negread" -> negativeReadCache = (Boolean) val;
                    case "fluid" -> fluidSkip = (Boolean) val;
                    case "poi" -> skipEmptyPoiEntities = (Boolean) val;
                    case "mobspawn" -> skipPreGenMobSpawns = (Boolean) val;
                    case "deflate" -> pooledDeflate = (Boolean) val;
                    case "cruise" -> cruiseMode = (Boolean) val;
                    case "zerocarvers" -> turboZeroCarvers = (Boolean) val;
                    case "stages" -> stageProfiler = (Boolean) val;
                    case "debug" -> debugCounters = (Boolean) val;
                    case "pregenMode" -> pregenMode = (String) val;
                    case "compressionMode" -> compressionMode = (String) val;
                    case "deflateLevel" -> deflateLevel = (Integer) val;
                }
            }
            return new ConfigSnapshot(ver, enabled, profile, geoSleepEnabled, smartApertures, protectCaveBiomes,
                    turboZeroCarvers, skipPreGenMobSpawns, crustDepth, wakeTriggerDistance, wakeCommitsPerTick,
                    wakeRadiusChunks, noiseBanding, strictIntervalBanding, jaggedGuard, dfCse, wrapShortCircuit,
                    baseHeightCache, surfaceCompiler, placementStreams, fastOre, diskColumns, fastJigsaw,
                    jigsawLayout, fastLightSources, skipDynamicLightBlocks, parallelStages, parallelSpawn,
                    parallelMaxThreads, directNbtSerialize, negativeReadCache, fluidSkip, skipEmptyPoiEntities,
                    pooledDeflate, cruiseMode, stageProfiler, debugCounters, pregenMode, compressionMode, deflateLevel);
        }

        public static synchronized Boolean toggle(String mod) {
            ConfigSnapshot c = CURRENT;
            Boolean next = switch (mod) {
                case "all" -> !c.enabled;
                case "geosleep" -> !c.geoSleepEnabled;
                case "apertures" -> !c.smartApertures;
                case "cavebiomes" -> !c.protectCaveBiomes;
                case "banding" -> !c.noiseBanding;
                case "strictbanding" -> !c.strictIntervalBanding;
                case "jagged" -> !c.jaggedGuard;
                case "cse" -> !c.dfCse;
                case "wrapsc" -> !c.wrapShortCircuit;
                case "baseheight" -> !c.baseHeightCache;
                case "surface" -> !c.surfaceCompiler;
                case "placement" -> !c.placementStreams;
                case "ore" -> !c.fastOre;
                case "disk" -> !c.diskColumns;
                case "jigsaw" -> !c.fastJigsaw;
                case "jigsawlayout" -> !c.jigsawLayout;
                case "fastlight" -> !c.fastLightSources;
                case "dynlight" -> !c.skipDynamicLightBlocks;
                case "parallel" -> !c.parallelStages;
                case "spawnpar" -> !c.parallelSpawn;
                case "directnbt" -> !c.directNbtSerialize;
                case "negread" -> !c.negativeReadCache;
                case "fluid" -> !c.fluidSkip;
                case "poi" -> !c.skipEmptyPoiEntities;
                case "mobspawn" -> !c.skipPreGenMobSpawns;
                case "deflate" -> !c.pooledDeflate;
                case "cruise" -> !c.cruiseMode;
                case "zerocarvers" -> !c.turboZeroCarvers;
                case "stages" -> !c.stageProfiler;
                case "debug" -> !c.debugCounters;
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
            ConfigSnapshot next = switch (low) {
                case "exact" -> new ConfigSnapshot(++versionCounter, c.enabled, "exact",
                        false, false, true, false, false,
                        20, c.wakeTriggerDistance, c.wakeCommitsPerTick, c.wakeRadiusChunks,
                        false, false, true, false, true, true,
                        false, false, false, false, true, true,
                        false, true, false, false, c.parallelMaxThreads,
                        true, true, false, true, true, false,
                        c.stageProfiler, c.debugCounters, "off", c.compressionMode, c.deflateLevel);
                case "safe_dag" -> new ConfigSnapshot(++versionCounter, c.enabled, "safe_dag",
                        false, false, true, false, false,
                        20, c.wakeTriggerDistance, c.wakeCommitsPerTick, c.wakeRadiusChunks,
                        true, false, true, true, true, true,
                        true, true, true, false, true, true,
                        true, true, true, false, c.parallelMaxThreads,
                        true, true, false, true, true, true,
                        c.stageProfiler, c.debugCounters, c.pregenMode, c.compressionMode, c.deflateLevel);
                case "geosleep" -> new ConfigSnapshot(++versionCounter, c.enabled, "geosleep",
                        true, false, true, false, false,
                        20, c.wakeTriggerDistance, c.wakeCommitsPerTick, c.wakeRadiusChunks,
                        true, false, true, true, true, true,
                        true, true, true, true, true, true,
                        true, true, false, false, c.parallelMaxThreads,
                        true, true, false, true, true, true,
                        c.stageProfiler, c.debugCounters, c.pregenMode, c.compressionMode, c.deflateLevel);
                case "turbo" -> new ConfigSnapshot(++versionCounter, c.enabled, "turbo",
                        true, false, false, true, true,
                        12, c.wakeTriggerDistance, c.wakeCommitsPerTick, c.wakeRadiusChunks,
                        true, false, true, true, true, true,
                        true, true, true, true, true, true,
                        true, true, false, false, c.parallelMaxThreads,
                        true, true, false, true, true, true,
                        c.stageProfiler, c.debugCounters, c.pregenMode, c.compressionMode, c.deflateLevel);
                default -> new ConfigSnapshot(++versionCounter, c.enabled, "safe",
                        false, false, true, false, false,
                        20, c.wakeTriggerDistance, c.wakeCommitsPerTick, c.wakeRadiusChunks,
                        true, false, true, true, true, true,
                        true, true, true, false, true, true,
                        true, true, false, false, c.parallelMaxThreads,
                        true, true, false, true, true, true,
                        c.stageProfiler, c.debugCounters, c.pregenMode, c.compressionMode, c.deflateLevel);
            };
            install(next, true);
        }

        public static synchronized void load() {
            Path p = path();
            Properties props = new Properties();
            if (Files.exists(p)) {
                try (InputStream in = Files.newInputStream(p)) {
                    props.load(in);
                } catch (IOException ex) {
                    LOG.warn("[Concorde v7.0] Config read failed, using defaults: {}", ex.toString());
                }
            }
            boolean enabled = getBool(props, "enabled", true);
            String profile = props.getProperty("profile", "safe").toLowerCase(Locale.ROOT);
            if (!profile.equals("exact") && !profile.equals("safe")
                    && !profile.equals("safe_dag") && !profile.equals("geosleep") && !profile.equals("turbo")) {
                profile = "safe";
            }
            boolean isGeo = profile.equals("geosleep") || profile.equals("turbo");
            boolean isTurbo = profile.equals("turbo");
            boolean isNotExact = !profile.equals("exact");
            boolean isDag = profile.equals("safe_dag");

            String pregenMode = props.getProperty("pregenMode", profile.equals("exact") ? "off" : "auto").toLowerCase(Locale.ROOT);
            if (!pregenMode.equals("auto") && !pregenMode.equals("on") && !pregenMode.equals("off")) pregenMode = "auto";
            String compMode = props.getProperty("compressionMode", "deflate").toLowerCase(Locale.ROOT);
            if (!compMode.equals("deflate") && !compMode.equals("lz4")) compMode = "deflate";

            ConfigSnapshot next = new ConfigSnapshot(
                    ++versionCounter,
                    enabled,
                    profile,
                    getBool(props, "geoSleepEnabled", isGeo),
                    getBool(props, "smartApertures", false),
                    getBool(props, "protectCaveBiomes", !isTurbo),
                    getBool(props, "turboZeroCarvers", isTurbo),
                    getBool(props, "skipPreGenMobSpawns", isTurbo),
                    Mth.clamp(getInt(props, "crustDepth", isTurbo ? 12 : 20), 8, 48),
                    Mth.clamp(getInt(props, "wakeTriggerDistance", 24), 12, 48),
                    Mth.clamp(getInt(props, "wakeCommitsPerTick", 2), 1, 4),
                    Mth.clamp(getInt(props, "wakeRadiusChunks", 1), 0, 2),
                    getBool(props, "noiseBanding", isNotExact),
                    getBool(props, "strictIntervalBanding", false),
                    getBool(props, "jaggedGuard", true),
                    getBool(props, "dfCse", isNotExact),
                    getBool(props, "wrapShortCircuit", true),
                    getBool(props, "baseHeightCache", true),
                    getBool(props, "surfaceCompiler", isNotExact),
                    getBool(props, "placementStreams", isNotExact),
                    getBool(props, "fastOre", isNotExact),
                    getBool(props, "diskColumns", isGeo),
                    getBool(props, "fastJigsaw", true),
                    getBool(props, "jigsawLayout", true),
                    getBool(props, "fastLightSources", isNotExact),
                    getBool(props, "skipDynamicLightBlocks", true),
                    getBool(props, "parallelStages", isDag),
                    getBool(props, "parallelSpawn", false),
                    Mth.clamp(getInt(props, "parallelMaxThreads", 0), 0, 32),
                    getBool(props, "directNbtSerialize", true),
                    getBool(props, "negativeReadCache", true),
                    getBool(props, "fluidSkip", false),
                    getBool(props, "skipEmptyPoiEntities", true),
                    getBool(props, "pooledDeflate", true),
                    getBool(props, "cruiseMode", isNotExact),
                    getBool(props, "stageProfiler", false),
                    getBool(props, "debugCounters", false),
                    pregenMode,
                    compMode,
                    Mth.clamp(getInt(props, "deflateLevel", 1), 1, 9)
            );
            install(next, true);
        }

        private static void saveLocked(ConfigSnapshot c) {
            Properties props = new Properties();
            props.setProperty("enabled", Boolean.toString(c.enabled));
            props.setProperty("profile", c.profile);
            props.setProperty("geoSleepEnabled", Boolean.toString(c.geoSleepEnabled));
            props.setProperty("smartApertures", Boolean.toString(c.smartApertures));
            props.setProperty("protectCaveBiomes", Boolean.toString(c.protectCaveBiomes));
            props.setProperty("turboZeroCarvers", Boolean.toString(c.turboZeroCarvers));
            props.setProperty("skipPreGenMobSpawns", Boolean.toString(c.skipPreGenMobSpawns));
            props.setProperty("crustDepth", Integer.toString(c.crustDepth));
            props.setProperty("wakeTriggerDistance", Integer.toString(c.wakeTriggerDistance));
            props.setProperty("wakeCommitsPerTick", Integer.toString(c.wakeCommitsPerTick));
            props.setProperty("wakeRadiusChunks", Integer.toString(c.wakeRadiusChunks));
            props.setProperty("noiseBanding", Boolean.toString(c.noiseBanding));
            props.setProperty("strictIntervalBanding", Boolean.toString(c.strictIntervalBanding));
            props.setProperty("jaggedGuard", Boolean.toString(c.jaggedGuard));
            props.setProperty("dfCse", Boolean.toString(c.dfCse));
            props.setProperty("wrapShortCircuit", Boolean.toString(c.wrapShortCircuit));
            props.setProperty("baseHeightCache", Boolean.toString(c.baseHeightCache));
            props.setProperty("surfaceCompiler", Boolean.toString(c.surfaceCompiler));
            props.setProperty("placementStreams", Boolean.toString(c.placementStreams));
            props.setProperty("fastOre", Boolean.toString(c.fastOre));
            props.setProperty("diskColumns", Boolean.toString(c.diskColumns));
            props.setProperty("fastJigsaw", Boolean.toString(c.fastJigsaw));
            props.setProperty("jigsawLayout", Boolean.toString(c.jigsawLayout));
            props.setProperty("fastLightSources", Boolean.toString(c.fastLightSources));
            props.setProperty("skipDynamicLightBlocks", Boolean.toString(c.skipDynamicLightBlocks));
            props.setProperty("parallelStages", Boolean.toString(c.parallelStages));
            props.setProperty("parallelSpawn", Boolean.toString(c.parallelSpawn));
            props.setProperty("parallelMaxThreads", Integer.toString(c.parallelMaxThreads));
            props.setProperty("directNbtSerialize", Boolean.toString(c.directNbtSerialize));
            props.setProperty("negativeReadCache", Boolean.toString(c.negativeReadCache));
            props.setProperty("fluidSkip", Boolean.toString(c.fluidSkip));
            props.setProperty("skipEmptyPoiEntities", Boolean.toString(c.skipEmptyPoiEntities));
            props.setProperty("pooledDeflate", Boolean.toString(c.pooledDeflate));
            props.setProperty("cruiseMode", Boolean.toString(c.cruiseMode));
            props.setProperty("stageProfiler", Boolean.toString(c.stageProfiler));
            props.setProperty("debugCounters", Boolean.toString(c.debugCounters));
            props.setProperty("pregenMode", c.pregenMode);
            props.setProperty("compressionMode", c.compressionMode);
            props.setProperty("deflateLevel", Integer.toString(c.deflateLevel));
            try {
                Files.createDirectories(path().getParent());
                try (OutputStream out = Files.newOutputStream(path())) {
                    props.store(out, "Folio's Chunk Concorde v7.0 (NeoForge 1.21.1)");
                }
            } catch (IOException ex) {
                LOG.warn("[Concorde v7.0] Config save failed: {}", ex.toString());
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
     * 2. CAPABILITY NEGOTIATOR (Atomic coupled yields; split telemetry mixins!)
     * ========================================================================= */
    public static final class ConcordeMixinPlugin implements IMixinConfigPlugin {
        private boolean c2me, moonrise, noisium, chunkopt, polycore, zeroseek, fastchunkgen, sleepium, scalablelux;
        private boolean slo, threedash, vs2, cubic;

        private static boolean any(LoadingModList l, String... ids) {
            for (String id : ids) if (l.getModFileById(id) != null) return true;
            return false;
        }

        @Override
        public void onLoad(String mixinPackage) {
            var list = LoadingModList.get();
            if (list == null) return;
            c2me = any(list, "c2me", "c2me_base", "c2me_opts_dfc", "c2me_opts_worldgen_general",
                    "c2me_opts_worldgen_vanilla", "c2me_opts_chunkio", "c2me_rewrites_chunk_serializer",
                    "c2me_rewrites_chunk_system", "c2me_rewrites_chunkio", "c2me_threading_worldgen");
            moonrise = any(list, "moonrise");
            noisium = any(list, "noisium", "noisiumforked", "noisiumed", "fastnoise", "zfastnoise");
            chunkopt = any(list, "chunkopt");
            polycore = any(list, "polycore");
            zeroseek = any(list, "zeroseek");
            fastchunkgen = any(list, "fastchunkgen");
            sleepium = any(list, "sleepium");
            scalablelux = any(list, "scalablelux", "starlight");
            slo = any(list, "structure_layout_optimizer");
            threedash = any(list, "threedash", "three_dash_structure_optimizer");
            vs2 = any(list, "valkyrienskies", "vs2");
            cubic = any(list, "cubicchunks", "immersive_portals");
        }

        @Override public String getRefMapperConfig() { return null; }

        @Override
        public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
            // Coupled noise + router group yielded atomically (fixes RandomStateMixin vs C2ME DFC).
            if ((mixinClassName.endsWith("$NoiseGenDoFillMixin")
                    || mixinClassName.endsWith("$NoiseChunkBandMixin")
                    || mixinClassName.endsWith("$RandomStateMixin"))
                    && (c2me || moonrise || noisium || vs2 || cubic)) return false;
            if (mixinClassName.endsWith("$NoiseChunkWrapPrelimMixin")
                    && (c2me || moonrise || vs2 || cubic)) return false;
            if (mixinClassName.endsWith("$ChunkAccessLightMixin")
                    && (c2me || moonrise || scalablelux)) return false;
            if (mixinClassName.endsWith("$ChunkSerializerMixin")
                    && (c2me || moonrise || fastchunkgen || chunkopt)) return false;
            if ((mixinClassName.endsWith("$RegionStorageMixin") || mixinClassName.endsWith("$RegionVersionMixin"))
                    && (c2me || moonrise || fastchunkgen || chunkopt)) return false;
            if (mixinClassName.endsWith("$ChunkMapParallelMixin")
                    && (c2me || moonrise || noisium || chunkopt || polycore || zeroseek
                    || fastchunkgen || sleepium || vs2 || cubic)) return false;
            if (mixinClassName.endsWith("$JigsawLayoutMixin")
                    && (slo || threedash)) return false;
            // ChunkGenDecorMixin & ChunkMapTelemetryMixin remain ON for pregen/CPS telemetry.
            return true;
        }

        @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
        @Override public List<String> getMixins() { return null; }
        @Override public void preApply(String t, ClassNode tc, String m, IMixinInfo i) { }
        @Override public void postApply(String t, ClassNode tc, String m, IMixinInfo i) { }
    }

    /* =========================================================================
     * 3. STACK-SAFE STAGE MICRO-PROFILER (driven by @WrapMethod, zero ThreadLocal stack)
     * ========================================================================= */
    public static final class StageProfiler {
        private static final ConcurrentHashMap<String, LongAdder[]> STATS = new ConcurrentHashMap<>();

        public static boolean enabled() {
            return ConcordeConfig.current().stageProfiler;
        }

        public static void record(ChunkStatus status, long nanos) {
            if (nanos < 0L || status == null) return;
            String name = status.getName();
            LongAdder[] pair = STATS.computeIfAbsent(name, k -> new LongAdder[]{new LongAdder(), new LongAdder()});
            pair[0].increment();
            pair[1].add(nanos);
        }

        public static void reset() {
            STATS.clear();
        }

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
        public static final LongAdder noiseUniformSections = new LongAdder();
        public static final LongAdder noiseUniformSolid = new LongAdder();
        public static final LongAdder spireExtends = new LongAdder();
        public static final LongAdder noiseNanos = new LongAdder();

        public static final LongAdder dfNodesDeduped = new LongAdder();
        public static final LongAdder wrapShortCircuits = new LongAdder();
        public static final LongAdder baseHeightHits = new LongAdder();
        public static final LongAdder baseHeightMisses = new LongAdder();

        public static final LongAdder surfaceChunksSliced = new LongAdder();
        public static final LongAdder surfaceRulesBefore = new LongAdder();
        public static final LongAdder surfaceRulesAfter = new LongAdder();
        public static final LongAdder surfaceCrustStripped = new LongAdder();
        public static final LongAdder surfaceNanos = new LongAdder();

        public static final LongAdder carverChunksSkipped = new LongAdder();

        public static final LongAdder geoSleepChunks = new LongAdder();
        public static final LongAdder geoEagerStructures = new LongAdder();
        public static final LongAdder geoEagerApertures = new LongAdder();
        public static final LongAdder geoWakeQueued = new LongAdder();
        public static final LongAdder geoWakeCompleted = new LongAdder();
        public static final LongAdder geoWakeNanos = new LongAdder();

        public static final LongAdder placementFastRuns = new LongAdder();
        public static final LongAdder placementCustomBypassed = new LongAdder();
        public static final LongAdder placementFallbackRuns = new LongAdder();
        public static final LongAdder placementYCutoffs = new LongAdder();

        public static final LongAdder oreSectionsSkipped = new LongAdder();
        public static final LongAdder oreSectionsChecked = new LongAdder();
        public static final LongAdder oreAirBypassed = new LongAdder();
        public static final LongAdder oreCornersSkipped = new LongAdder();
        public static final LongAdder diskColumnsSkipped = new LongAdder();
        public static final LongAdder diskColumnsPlaced = new LongAdder();

        public static final LongAdder lightSecSkipped = new LongAdder();
        public static final LongAdder lightPaletteBits = new LongAdder();
        public static final LongAdder lightDynamicFallback = new LongAdder();

        public static final LongAdder jigsawCacheHits = new LongAdder();
        public static final LongAdder jigsawCacheMisses = new LongAdder();
        public static final LongAdder jigsawOctreeHits = new LongAdder();
        public static final LongAdder jigsawBlockedSkips = new LongAdder();
        public static final LongAdder jigsawFailedPoolSkips = new LongAdder();

        public static final LongAdder parallelStepsRun = new LongAdder();
        public static final LongAdder parallelRetries = new LongAdder();
        public static final LongAdder parallelFallbacks = new LongAdder();
        public static final LongAdder dagDeferred = new LongAdder();
        public static final LongAdder directNbtSections = new LongAdder();
        public static final LongAdder negativeReadHits = new LongAdder();
        public static final LongAdder deflateChunks = new LongAdder();
        public static final LongAdder emptyPoiEntSkipped = new LongAdder();
        public static final LongAdder spawnMobsSkipped = new LongAdder();
        public static final LongAdder fluidTicksSkipped = new LongAdder();
        public static final LongAdder cruiseTicksSkipped = new LongAdder();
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
            noiseUniformSections.reset();
            noiseUniformSolid.reset();
            spireExtends.reset();
            noiseNanos.reset();
            dfNodesDeduped.reset();
            wrapShortCircuits.reset();
            baseHeightHits.reset();
            baseHeightMisses.reset();
            surfaceChunksSliced.reset();
            surfaceRulesBefore.reset();
            surfaceRulesAfter.reset();
            surfaceCrustStripped.reset();
            surfaceNanos.reset();
            carverChunksSkipped.reset();
            geoSleepChunks.reset();
            geoEagerStructures.reset();
            geoEagerApertures.reset();
            geoWakeQueued.reset();
            geoWakeCompleted.reset();
            geoWakeNanos.reset();
            placementFastRuns.reset();
            placementCustomBypassed.reset();
            placementFallbackRuns.reset();
            placementYCutoffs.reset();
            oreSectionsSkipped.reset();
            oreSectionsChecked.reset();
            oreAirBypassed.reset();
            oreCornersSkipped.reset();
            diskColumnsSkipped.reset();
            diskColumnsPlaced.reset();
            lightSecSkipped.reset();
            lightPaletteBits.reset();
            lightDynamicFallback.reset();
            jigsawCacheHits.reset();
            jigsawCacheMisses.reset();
            jigsawOctreeHits.reset();
            jigsawBlockedSkips.reset();
            jigsawFailedPoolSkips.reset();
            parallelStepsRun.reset();
            parallelRetries.reset();
            parallelFallbacks.reset();
            dagDeferred.reset();
            directNbtSections.reset();
            negativeReadHits.reset();
            deflateChunks.reset();
            emptyPoiEntSkipped.reset();
            spawnMobsSkipped.reset();
            fluidTicksSkipped.reset();
            cruiseTicksSkipped.reset();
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
            long sBef = Math.max(1L, surfaceRulesBefore.sum());
            double sTrim = Math.max(0.0, 100.0 * (1.0 - (double) surfaceRulesAfter.sum() / sBef));
            long oTot = Math.max(1L, oreSectionsChecked.sum() + oreSectionsSkipped.sum());
            long jTot = Math.max(1L, jigsawCacheHits.sum() + jigsawCacheMisses.sum());
            long wk = Math.max(1L, geoWakeCompleted.sum());
            long geoTot = Math.max(1L, geoSleepChunks.sum() + geoEagerStructures.sum() + geoEagerApertures.sum());

            return String.join("\n",
                    "=== Folio's Chunk Concorde v7.0 Stats ===",
                    String.format(Locale.ROOT, "Mode: enabled=%s profile=%s pregen=%s par=%s mobSkip=%s cps=%.2f (full=%d) freeHeap=%dMB",
                            cfg.enabled, cfg.profile, SlipstreamIO.stateLabel(),
                            cfg.parallelStages, cfg.skipPreGenMobSpawns,
                            recentCps(), totalFullChunks.sum(), freeHeapMB()),
                    String.format(Locale.ROOT, "NOISE: chunks=%d avg=%.2fms | skippedCells=%d uniformSec=%d solidSec=%d intvOk=%d spireExt=%d",
                            noiseChunksBanded.sum(), (noiseNanos.sum() / 1e6) / nc,
                            noiseBandCellsSkipped.sum(), noiseUniformSections.sum(),
                            noiseUniformSolid.sum(), noiseIntervalsProved.sum(), spireExtends.sum()),
                    String.format(Locale.ROOT, "DFGRAPH: cseDedup=%d pure=%d wrapSC=%d | baseH=%.1f%%(%d/%d)",
                            dfNodesDeduped.sum(), FoliosChunkConcorde4.lastPureCount(), wrapShortCircuits.sum(),
                            100.0 * bhHit / bhTot, bhHit, bhTot),
                    String.format(Locale.ROOT, "GEOSLEEP: sleeping=%d (%.1f%%) eagerStruct=%d eagerAper=%d | woke=%d(queued=%d, avg=%.1fms)",
                            geoSleepChunks.sum(), 100.0 * geoSleepChunks.sum() / geoTot,
                            geoEagerStructures.sum(), geoEagerApertures.sum(),
                            geoWakeCompleted.sum(), geoWakeQueued.sum(), (geoWakeNanos.sum() / 1e6) / wk),
                    String.format(Locale.ROOT, "BIOMES: mode=vanilla-NoiseChunk | lightSecSkip=%d lightPal=%d lightDyn=%d",
                            lightSecSkipped.sum(), lightPaletteBits.sum(), lightDynamicFallback.sum()),
                    String.format(Locale.ROOT, "SURFACE: chunks=%d avg=%.2fms | trimmed=%.1f%% crustStrip=%d | carverSkip=%d",
                            surfaceChunksSliced.sum(), (surfaceNanos.sum() / 1e6) / sc,
                            sTrim, surfaceCrustStripped.sum(), carverChunksSkipped.sum()),
                    String.format(Locale.ROOT, "FEATURES: placeFast=%d customBypass=%d fallback=%d yCut=%d | oreSkip=%d(%.1f%%) oreAirFast=%d diskSkip=%d",
                            placementFastRuns.sum(), placementCustomBypassed.sum(),
                            placementFallbackRuns.sum(), placementYCutoffs.sum(),
                            oreSectionsSkipped.sum(), 100.0 * oreSectionsSkipped.sum() / oTot,
                            oreAirBypassed.sum(), diskColumnsSkipped.sum()),
                    String.format(Locale.ROOT, "STRUCT/PAR: parSteps=%d dagDef=%d ret=%d fb=%d | jigsawHit=%d(%.1f%%) oct=%d blk=%d pool=%d",
                            parallelStepsRun.sum(), dagDeferred.sum(), parallelRetries.sum(), parallelFallbacks.sum(),
                            jigsawCacheHits.sum(), 100.0 * jigsawCacheHits.sum() / jTot,
                            jigsawOctreeHits.sum(), jigsawBlockedSkips.sum(), jigsawFailedPoolSkips.sum()),
                    String.format(Locale.ROOT, "IO/TICK: comp=%s(lvl=%d) directNbt=%d deflate=%d negHit=%d emptySkip=%d mobSkip=%d fluidSkip=%d cruiseSkip=%d errs=%d",
                            cfg.compressionMode, cfg.deflateLevel, directNbtSections.sum(),
                            deflateChunks.sum(), negativeReadHits.sum(), emptyPoiEntSkipped.sum(),
                            spawnMobsSkipped.sum(), fluidTicksSkipped.sum(), cruiseTicksSkipped.sum(),
                            fallbackErrors.sum())
            );
        }
    }

    /* =========================================================================
     * 5. SURFACE COMPILER v7.0
     *    - Safe immutable ReflectHandles DCL + per-class ClassValue<TbHandles>
     *    - Exact unjittered 3x3 neighbor section biome-palette halo (zero Voronoi seams!)
     *    - BitSet/long[] BiomeMaskKey (no HashSet/SliceKey/MAX_KEYS=512 cliff)
     *    - Strict net.minecraft.world.level.levelgen.SurfaceRules package check
     *    - No unsafe substring stripping of bedrock_floor / deepslate
     * ========================================================================= */
    public static final class SurfaceCompiler {
        private static final String SR_PKG = "net.minecraft.world.level.levelgen.SurfaceRules";
        private static final SurfaceRules.RuleSource EMPTY_RULE = SurfaceRules.ifTrue(
                SurfaceRules.yBlockCheck(VerticalAnchor.absolute(32768), 0),
                SurfaceRules.state(Blocks.STONE.defaultBlockState()));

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
            final long[] words;
            final int hash;
            BiomeMaskKey(long[] words) {
                this.words = words;
                this.hash = Arrays.hashCode(words);
            }
            @Override public int hashCode() { return hash; }
            @Override public boolean equals(Object o) {
                if (this == o) return true;
                return o instanceof BiomeMaskKey k && this.hash == k.hash && Arrays.equals(this.words, k.words);
            }
        }

        private static final int MAX_KEYS = 4096;
        private static final AtomicReference<IdentityHashMap<SurfaceRules.RuleSource, ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource>>> ROOT_CACHE =
                new AtomicReference<>(new IdentityHashMap<>(8));
        private static final ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource> EMPTY_MAP = new ConcurrentHashMap<>(1);
        private static volatile ReflectHandles HANDLES;
        private static volatile boolean initAttempted;
        private static volatile String lastRootCls = "none";
        private static volatile String lastBail = "none";
        private static volatile boolean tbSeen;

        private static final ThreadLocal<BitSet> TL_BITS = ThreadLocal.withInitial(() -> new BitSet(256));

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
            if (initAttempted) return null;
            synchronized (SurfaceCompiler.class) {
                h = HANDLES;
                if (h != null) return h;
                initAttempted = true;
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
                        LOG.warn("[Concorde v7.0] SurfaceCompiler reflection init incomplete; passing through.");
                    }
                    return created;
                } catch (Throwable t) {
                    HANDLES = new ReflectHandles(null, null, null, null, null);
                    LOG.warn("[Concorde v7.0] SurfaceCompiler reflection init failed: {}", t.toString());
                    return HANDLES;
                }
            }
        }

        private static ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource> cacheFor(SurfaceRules.RuleSource root) {
            var cur = ROOT_CACHE.get();
            var hit = cur.get(root);
            if (hit != null) return hit;

            if (cur.size() >= 64) return null;
            var created = new ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource>(128);
            for (int spin = 0; spin < 8; spin++) {
                cur = ROOT_CACHE.get();
                hit = cur.get(root);
                if (hit != null) return hit;
                if (cur.size() >= 64) return null;
                var next = new IdentityHashMap<SurfaceRules.RuleSource, ConcurrentHashMap<BiomeMaskKey, SurfaceRules.RuleSource>>(cur.size() + 4);
                next.putAll(cur);
                next.put(root, created);
                if (ROOT_CACHE.compareAndSet(cur, next)) return created;
            }
            return null;
        }

        private static boolean collectSectionBiomes(ChunkAccess c, Registry<Biome> reg, BitSet bits) {
            LevelChunkSection[] secs = c.getSections();
            for (int sy = 0; sy < secs.length; sy++) {
                LevelChunkSection sec = secs[sy];
                if (sec == null) continue;
                sec.getBiomes().getAll(holder -> {
                    int id = reg.getId(holder.value());
                    if (id >= 0) bits.set(id);
                });
            }
            return true;
        }

        /**
         * Collects ALL biome IDs present in this chunk AND all 8 surrounding chunks across
         * ALL Y sections (zero Voronoi jitter deflection, zero diagonal corner misses!).
         * Returns false if neighbor chunks are unavailable -> safe fallback to unsliced root.
         */
        private static boolean collectExactHaloBiomes(ChunkAccess chunk, BiomeManager biomeManager,
                                                      Registry<Biome> reg, BitSet bits) {
            bits.clear();
            collectSectionBiomes(chunk, reg, bits);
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
                    collectSectionBiomes(wgr.getChunk(ncx, ncz), reg, bits);
                }
            }
            return !bits.isEmpty();
        }

        public static SurfaceRules.RuleSource sliceForChunk(SurfaceRules.RuleSource root, ChunkAccess chunk,
                                                            BiomeManager biomeManager, Registry<Biome> reg) {
            if (root == null || reg == null) return root;
            lastRootCls = root.getClass().getName();
            ReflectHandles h = getHandles();
            if (h == null || !h.ok) {
                lastBail = "reflect-fail";
                return root;
            }

            long t0 = System.nanoTime();
            BitSet bits = TL_BITS.get();
            if (!collectExactHaloBiomes(chunk, biomeManager, reg, bits)) {
                return root;
            }

            long[] words = bits.toLongArray();
            if (words.length == 0) {
                lastBail = "empty-biomes";
                return root;
            }

            var byKey = cacheFor(root);
            if (byKey == null) {
                lastBail = "root-cap";
                return root;
            }

            BiomeMaskKey lookupKey = new BiomeMaskKey(words);
            SurfaceRules.RuleSource hit = byKey.get(lookupKey);
            if (hit != null) {
                ConcordeTelemetry.surfaceChunksSliced.increment();
                ConcordeTelemetry.surfaceNanos.add(System.nanoTime() - t0);
                return hit;
            }

            if (byKey.size() >= MAX_KEYS) {
                lastBail = "key-cap";
                return root;
            }

            // Build ResourceKey set ONLY on cache miss!
            Set<ResourceKey<Biome>> biomes = new HashSet<>(Math.max(4, bits.cardinality()));
            for (int id = bits.nextSetBit(0); id >= 0; id = bits.nextSetBit(id + 1)) {
                reg.getResourceKey(reg.byId(id)).ifPresent(biomes::add);
            }
            if (biomes.isEmpty()) {
                lastBail = "no-keys";
                return root;
            }

            int[] stats = new int[2]; // [0]=before visited, [1]=after kept
            SurfaceRules.RuleSource out = pruneRule(root, biomes, h, stats);
            if (out == null) out = EMPTY_RULE;
            if (out == root) {
                lastBail = "unchanged";
            }
            ConcordeTelemetry.surfaceRulesBefore.add(Math.max(stats[0], stats[1]));
            ConcordeTelemetry.surfaceRulesAfter.add(Math.max(1, stats[1]));
            byKey.putIfAbsent(lookupKey, out);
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
                    tbSeen = true;
                    TbHandles tb = TB_HANDLES.get(cls);
                    if (!tb.ok) return rule;
                    // Bail early before cloning subtrees if constructor isn't usable and >1 namespace active!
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
     * 6. NOISE BAND ENGINE (O(1) SingleValuePalette + proper acquire()/release())
     * ========================================================================= */
    public static final class NoiseBandEngine {
        public static final class ChunkScratchSlab {
            public final int[] prelim = new int[25];
            public final short[] topWorld = new short[256];
            public final short[] topOcean = new short[256];
            public boolean[] dirty = new boolean[32];
            public short[] nonEmpty = new short[32];
            public short[] tickBlk = new short[32];
            public short[] tickFld = new short[32];

            public void ensureSections(int len) {
                if (dirty.length < len) {
                    dirty = new boolean[len];
                    nonEmpty = new short[len];
                    tickBlk = new short[len];
                    tickFld = new short[len];
                }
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

        public static boolean hasActiveBand() {
            return TL_BAND.get()[0] >= 0;
        }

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

        public static int minOf(int[] grid) {
            int m = grid[0];
            for (int i = 1; i < grid.length; i++) if (grid[i] < m) m = grid[i];
            return m;
        }

        public static int maxOf(int[] grid) {
            int m = grid[0];
            for (int i = 1; i < grid.length; i++) if (grid[i] > m) m = grid[i];
            return m;
        }

        public static int alignDown16(int y) { return y & ~15; }
        public static int alignUp16(int y) { return (y + 15) & ~15; }

        public static NoiseGeneratorSettings makeBandedSettings(NoiseGeneratorSettings base, int reqMinY, int reqMaxY) {
            NoiseSettings ns = base.noiseSettings();
            int worldMin = ns.minY();
            int worldMax = worldMin + ns.height();
            int minY = Mth.clamp(alignDown16(reqMinY), Math.max(-2032, worldMin), worldMax - 16);
            int maxY = Mth.clamp(alignUp16(reqMaxY), minY + 16, Math.min(2032, worldMax));
            int h = Math.min(4064, maxY - minY);
            NoiseSettings banded = NoiseSettings.create(minY, h, ns.noiseSizeHorizontal(), ns.noiseSizeVertical());
            return new NoiseGeneratorSettings(
                    banded, base.defaultBlock(), base.defaultFluid(), base.noiseRouter(),
                    base.surfaceRule(), base.spawnTarget(), base.seaLevel(),
                    base.disableMobGeneration(), base.aquifersEnabled(),
                    base.oreVeinsEnabled(), base.useLegacyRandomSource()
            );
        }

        public static void fillUniformSectionO1(LevelChunkSection section, BlockState state) {
            if (state.isAir() && section.hasOnlyAir()) return;
            if (HAS_LITHIUM) {
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++)
                            section.setBlockState(x, y, z, state, false);
                return;
            }
            try {
                PalettedContainer<BlockState> single = new PalettedContainer<>(
                        Block.BLOCK_STATE_REGISTRY, state, PalettedContainer.Strategy.SECTION_STATES);
                LevelChunkSectionAccessor acc = (LevelChunkSectionAccessor) section;
                acc.concorde$setStates(single);
                acc.concorde$setNonEmptyBlockCount(state.isAir() ? (short) 0 : (short) 4096);
                acc.concorde$setTickingBlockCount(state.isRandomlyTicking() ? (short) 4096 : (short) 0);
                acc.concorde$setTickingFluidCount(state.getFluidState().isRandomlyTicking() ? (short) 4096 : (short) 0);
            } finally {
            }
        }

        public static void fillSealedStrata(ChunkAccess chunk, int crustBottomY, BlockState defaultBlock) {
            BlockState deep = defaultBlock.is(Blocks.STONE) ? Blocks.DEEPSLATE.defaultBlockState() : defaultBlock;
            BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
            int minSec = chunk.getMinSection();
            int len = chunk.getSections().length;
            for (int sy = 0; sy < len; sy++) {
                int secY = (minSec + sy) << 4;
                if (secY >= crustBottomY) break;
                LevelChunkSection sec = chunk.getSection(sy);
                if (sy == 0) {
                    if (HAS_LITHIUM) {
                        for (int y = 0; y < 16; y++) {
                            BlockState s = y == 0 ? bedrock : (secY + y < 0 ? deep : defaultBlock);
                            for (int z = 0; z < 16; z++)
                                for (int x = 0; x < 16; x++)
                                    sec.setBlockState(x, y, z, s, false);
                        }
                    } else {
                        BlockState base = secY < 0 ? deep : defaultBlock;
                        fillUniformSectionO1(sec, base);
                        try {
                            PalettedContainer<BlockState> states = sec.getStates();
                            for (int z = 0; z < 16; z++) {
                                for (int x = 0; x < 16; x++) {
                                    states.getAndSetUnchecked(x, 0, z, bedrock);
                                }
                            }
                        } finally {
                        }
                    }
                } else {
                    fillUniformSectionO1(sec, secY < 0 ? deep : defaultBlock);
                }
                ConcordeTelemetry.noiseUniformSections.increment();
            }
        }

        public static void commitHeightmaps(ChunkAccess chunk, short[] topWorld, short[] topOcean, int minY) {
            Heightmap worldHm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
            Heightmap oceanHm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
            BlockState stone = Blocks.STONE.defaultBlockState();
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
     * 7. COMMANDS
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
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] Telemetry reset."), true);
                                return 1;
                            })))
                    .then(Commands.literal("cps").executes(ctx -> {
                        ConcordeConfig.ConfigSnapshot cfg = ConcordeConfig.current();
                        ctx.getSource().sendSuccess(() -> Component.literal(
                                String.format(Locale.ROOT, "[Concorde v7.0] live=%.2f CPS | totalFull=%d | profile=%s | pregen=%s",
                                        ConcordeTelemetry.recentCps(), ConcordeTelemetry.totalFullChunks.sum(),
                                        cfg.profile, SlipstreamIO.stateLabel())), false);
                        return 1;
                    }))
                    .then(Commands.literal("diag").executes(ctx -> {
                        String msg = String.join("\n",
                                "=== Concorde v7.0 Diagnostics ===",
                                SurfaceCompiler.diag(),
                                PlacementStreams.diag(),
                                ParallelMailbox.diag(),
                                String.format(Locale.ROOT, "Yields: c2me=%s noisium=%s moonrise=%s chunkopt=%s polycore=%s zeroseek=%s fastchunkgen=%s sleepium=%s scalablelux=%s slo=%s create=%s vs2=%s",
                                        HAS_C2ME, HAS_NOISIUM, HAS_MOONRISE, HAS_CHUNKOPT, HAS_POLYCORE,
                                        HAS_ZEROSEEK, HAS_FASTCHUNKGEN, HAS_SLEEPIUM, HAS_SCALABLELUX,
                                        HAS_SLO, HAS_CREATE, HAS_VS2));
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
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] stageProfiler -> true"), true);
                                return 1;
                            }))
                            .then(Commands.literal("off").executes(ctx -> {
                                ConcordeConfig.setValue("stages", Boolean.FALSE);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] stageProfiler -> false"), true);
                                return 1;
                            }))
                            .then(Commands.literal("reset").executes(ctx -> {
                                StageProfiler.reset();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] stageProfiler reset."), true);
                                return 1;
                            })))
                    .then(Commands.literal("profile").then(Commands.argument("name", StringArgumentType.word())
                            .executes(ctx -> {
                                String n = StringArgumentType.getString(ctx, "name").toLowerCase(Locale.ROOT);
                                if (!n.equals("exact") && !n.equals("safe")
                                        && !n.equals("safe_dag") && !n.equals("geosleep") && !n.equals("turbo")) {
                                    ctx.getSource().sendFailure(Component.literal("Profiles: exact | safe | safe_dag | geosleep | turbo"));
                                    return 0;
                                }
                                ConcordeConfig.applyProfile(n);
                                clearAllCaches();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] profile -> " + n + " (caches cleared)"), true);
                                return 1;
                            })))
                    .then(Commands.literal("wake").then(Commands.argument("radius", IntegerArgumentType.integer(0, 16))
                            .executes(ctx -> {
                                int r = IntegerArgumentType.getInteger(ctx, "radius");
                                ServerLevel lvl = ctx.getSource().getLevel();
                                var pos = ctx.getSource().getPosition();
                                int q = GeoWakeScheduler.wakeRadius(lvl, Mth.floor(pos.x) >> 4, Mth.floor(pos.z) >> 4, r);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] Queued wake for " + q + " chunks (r=" + r + ")"), true);
                                return 1;
                            })))
                    .then(Commands.literal("wakeall").executes(ctx -> {
                        int total = 0;
                        for (ServerLevel sl : ctx.getSource().getServer().getAllLevels()) {
                            total += GeoWakeScheduler.wakeAllLoaded(sl);
                        }
                        int fTotal = total;
                        ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] Queued wakeall for " + fTotal + " loaded sleeping chunks."), true);
                        return 1;
                    }))
                    .then(Commands.literal("reload").executes(ctx -> {
                        ConcordeConfig.load();
                        SlipstreamIO.applyCompressionMode(ConcordeConfig.current().compressionMode);
                        clearAllCaches();
                        SlipstreamIO.clearRegionCaches();
                        ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] Reloaded & cleared caches (active DAG tickets preserved)."), true);
                        return 1;
                    }))
                    .then(Commands.literal("pregen").then(Commands.argument("mode", StringArgumentType.word())
                            .executes(ctx -> {
                                String m = StringArgumentType.getString(ctx, "mode").toLowerCase(Locale.ROOT);
                                if (!m.equals("auto") && !m.equals("on") && !m.equals("off")) {
                                    ctx.getSource().sendFailure(Component.literal("Use: auto | on | off"));
                                    return 0;
                                }
                                ConcordeConfig.setValue("pregenMode", m);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] pregenMode=" + m), true);
                                return 1;
                            })))
                    .then(Commands.literal("compression").then(Commands.argument("mode", StringArgumentType.word())
                            .executes(ctx -> {
                                String m = StringArgumentType.getString(ctx, "mode").toLowerCase(Locale.ROOT);
                                if (!m.equals("deflate") && !m.equals("lz4")) {
                                    ctx.getSource().sendFailure(Component.literal("Use: deflate | lz4"));
                                    return 0;
                                }
                                ConcordeConfig.setValue("compressionMode", m);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] compression=" + m), true);
                                return 1;
                            })))
                    .then(Commands.literal("deflatelevel").then(Commands.argument("level", IntegerArgumentType.integer(1, 9))
                            .executes(ctx -> {
                                int lvl = Mth.clamp(IntegerArgumentType.getInteger(ctx, "level"), 1, 9);
                                ConcordeConfig.setValue("deflateLevel", lvl);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] deflateLevel=" + lvl), true);
                                return 1;
                            })))
                    .then(Commands.literal("toggle").then(Commands.argument("module", StringArgumentType.word())
                            .executes(ctx -> {
                                String mod = StringArgumentType.getString(ctx, "module").toLowerCase(Locale.ROOT);
                                Boolean val = ConcordeConfig.toggle(mod);
                                if (val == null) {
                                    ctx.getSource().sendFailure(Component.literal(
                                            "all|geosleep|apertures|cavebiomes|banding|strictbanding|jagged|cse|wrapsc|baseheight|surface|placement|ore|disk|jigsaw|jigsawlayout|fastlight|dynlight|parallel|spawnpar|directnbt|negread|fluid|poi|mobspawn|deflate|cruise|zerocarvers|stages|debug"));
                                    return 0;
                                }
                                if (mod.equals("cse") || mod.equals("wrapsc") || mod.equals("surface")
                                        || mod.equals("placement") || mod.equals("ore") || mod.equals("baseheight")
                                        || mod.equals("jigsaw")) {
                                    clearAllCaches();
                                }
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde v7.0] " + mod + " -> " + val), true);
                                return 1;
                            })))
            );
        }
    }
}
