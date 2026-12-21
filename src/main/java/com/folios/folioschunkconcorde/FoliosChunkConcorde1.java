package com.folios.folioschunkconcorde;

import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ConcordeFlow;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.EventHandlers;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.FastChunkNbt;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.GeoWakeScheduler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.ParallelMailbox;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SaveHandler;
import com.folios.folioschunkconcorde.FoliosChunkConcorde2.SlipstreamIO;
import com.folios.folioschunkconcorde.FoliosChunkConcorde3.PlacementStreams;
import com.folios.folioschunkconcorde.FoliosChunkConcorde4.BaseHeightCache;
import com.google.common.collect.ImmutableMap;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.DensityFunction;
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
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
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
    public static volatile boolean HAS_SLO;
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

    public static volatile MinecraftServer ACTIVE_SERVER;

    public FoliosChunkConcorde1(IEventBus modBus, ModContainer container) {
        detectMods();
        ConcordeConfig.load();
        SlipstreamIO.applyCompressionMode(ConcordeConfig.compressionMode);
        NeoForge.EVENT_BUS.register(ServerHooks.class);
        NeoForge.EVENT_BUS.register(EventHandlers.class);
        if (!HAS_C2ME) {
            NeoForge.EVENT_BUS.register(SaveHandler.class);
        }
        LOG.info("[Concorde v4.1] Loaded profile={} (c2me={}, noisium={}, lithium={}, moonrise={}, chunkopt={}, polycore={}, zeroseek={}, fastchunkgen={}, sleepium={}, scalablelux={}, tb={}, biolith={}, lithostitched={}, comp={}@{})",
                ConcordeConfig.profile, HAS_C2ME, HAS_NOISIUM, HAS_LITHIUM, HAS_MOONRISE,
                HAS_CHUNKOPT, HAS_POLYCORE, HAS_ZEROSEEK, HAS_FASTCHUNKGEN, HAS_SLEEPIUM,
                HAS_SCALABLELUX, HAS_TERRABLENDER, HAS_BIOLITH, HAS_LITHOSTITCHED,
                ConcordeConfig.compressionMode, ConcordeConfig.deflateLevel);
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
        HAS_C2ME = hasAny(list, "c2me", "c2me_opts_dfc", "c2me_threading_worldgen");
        HAS_NOISIUM = hasAny(list, "noisium", "noisiumforked", "noisiumed", "fastnoise", "zfastnoise");
        HAS_LITHIUM = hasAny(list, "lithium");
        HAS_MOONRISE = hasAny(list, "moonrise");
        HAS_SLO = hasAny(list, "structure_layout_optimizer");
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
    }

    public static void clearAllCaches() {
        CachedClimateSampler.clearL2();
        SurfaceCompiler.clearCaches();
        FoliosChunkConcorde3.clearAllCaches();
        FoliosChunkConcorde4.clearCaches();
        BaseHeightCache.clear();
        FastChunkNbt.clearCaches();
        ParallelMailbox.reset();
    }

    public static final class ServerHooks {
        @SubscribeEvent
        public static void onRegisterCommands(RegisterCommandsEvent e) {
            ConcordeCommands.register(e.getDispatcher());
        }

        @SubscribeEvent
        public static void onServerStarted(ServerStartedEvent e) {
            ACTIVE_SERVER = e.getServer();
            SlipstreamIO.resetState();
            ParallelMailbox.reset();
            ConcordeFlow.start();
            GeoWakeScheduler.reset();
            StageProfiler.reset();
            LOG.info("[Concorde v4.1] Active profile={} ({} cores, freeHeap={}MB). Run /concorde stats",
                    ConcordeConfig.profile, Runtime.getRuntime().availableProcessors(), freeHeapMB());
            if (!HAS_SCALABLELUX && !HAS_MOONRISE) {
                LOG.info("[Concorde v4.1] Tip: standalone ScalableLux removes vanilla lighting bottlenecks on tall modded terrain.");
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
            ConcordeFlow.shutdown();
            GeoWakeScheduler.reset();
            SlipstreamIO.clear();
            clearAllCaches();
            ACTIVE_SERVER = null;
        }
    }

    public static long freeHeapMB() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        return Math.max(0L, (rt.maxMemory() - used) / (1024L * 1024L));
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
     * 1. CONFIG & PROFILES (exact | safe | geosleep [default] | turbo)
     * ========================================================================= */
    public static final class ConcordeConfig {
        public static volatile int configVersion = 1;
        public static volatile boolean enabled = true;
        public static volatile String profile = "geosleep";
        public static volatile boolean geoSleepEnabled = true;
        public static volatile boolean smartApertures = false;
        public static volatile boolean protectCaveBiomes = false;
        public static volatile boolean turboZeroCarvers = false;
        public static volatile boolean skipPreGenMobSpawns = false;
        public static volatile int crustDepth = 20;
        public static volatile int wakeTriggerDistance = 24;
        public static volatile int wakeCommitsPerTick = 2;
        public static volatile int wakeRadiusChunks = 1;

        public static volatile boolean noiseBanding = true;
        public static volatile boolean jaggedGuard = true;
        public static volatile boolean dfCse = true;
        public static volatile boolean baseHeightCache = true;

        public static volatile boolean biomeCache = true;
        public static volatile boolean surfaceCompiler = true;
        public static volatile boolean placementStreams = true;
        public static volatile boolean fastOre = true;
        public static volatile boolean diskColumns = true;
        public static volatile boolean fastJigsaw = true;

        public static volatile boolean parallelStages = false; // Default OFF on 4-core (avoid Util oversubscription)
        public static volatile boolean directNbtSerialize = true;
        public static volatile boolean negativeReadCache = true;
        public static volatile boolean fluidSkip = true;
        public static volatile boolean skipEmptyPoiEntities = true;
        public static volatile boolean pooledDeflate = true;
        public static volatile boolean cruiseMode = true;
        public static volatile boolean stageProfiler = false;
        public static volatile String pregenMode = "auto";
        public static volatile String compressionMode = "deflate";
        public static volatile int deflateLevel = 1;

        private static Path path() {
            return FMLPaths.CONFIGDIR.get().resolve(MOD_ID + ".properties");
        }

        public static synchronized void bumpVersion() {
            configVersion++;
        }

        public static synchronized void applyProfile(String p) {
            String low = p.toLowerCase(Locale.ROOT);
            switch (low) {
                case "exact" -> {
                    // Tier 0: zero terrain/feature/carver skipping (caches + fast IO only).
                    profile = "exact";
                    geoSleepEnabled = false;
                    smartApertures = false;
                    turboZeroCarvers = false;
                    skipPreGenMobSpawns = false;
                    noiseBanding = false;
                    dfCse = false;
                    surfaceCompiler = false;
                    placementStreams = false;
                    fastOre = false;
                    diskColumns = false;
                    parallelStages = false;
                }
                case "safe" -> {
                    // Tier 1: all safe algorithmic speedups ON, Geo-Sleep OFF.
                    profile = "safe";
                    geoSleepEnabled = false;
                    smartApertures = false;
                    turboZeroCarvers = false;
                    skipPreGenMobSpawns = false;
                    noiseBanding = true;
                    dfCse = true;
                    surfaceCompiler = true;
                    placementStreams = true;
                    fastOre = true;
                    diskColumns = true;
                    parallelStages = false;
                }
                case "turbo" -> {
                    // Tier 3: max CPS (skips carvers + pregen mobs + shallow 12-block crust).
                    profile = "turbo";
                    geoSleepEnabled = true;
                    smartApertures = false;
                    turboZeroCarvers = true;
                    skipPreGenMobSpawns = true;
                    noiseBanding = true;
                    dfCse = true;
                    surfaceCompiler = true;
                    placementStreams = true;
                    fastOre = true;
                    diskColumns = true;
                    parallelStages = false;
                    crustDepth = 12;
                }
                default -> {
                    // Tier 2 (default): Geo-Sleep + caves intact + full surface/feature acceleration.
                    profile = "geosleep";
                    geoSleepEnabled = true;
                    smartApertures = false;
                    turboZeroCarvers = false;
                    skipPreGenMobSpawns = false;
                    noiseBanding = true;
                    dfCse = true;
                    surfaceCompiler = true;
                    placementStreams = true;
                    fastOre = true;
                    diskColumns = true;
                    parallelStages = false;
                    crustDepth = 20;
                }
            }
            compressionMode = "deflate";
            deflateLevel = 1;
            SlipstreamIO.applyCompressionMode(compressionMode);
            bumpVersion();
            save();
        }

        public static synchronized void load() {
            Path p = path();
            Properties props = new Properties();
            if (Files.exists(p)) {
                try (InputStream in = Files.newInputStream(p)) {
                    props.load(in);
                } catch (IOException ex) {
                    LOG.warn("[Concorde] Config read failed, using defaults: {}", ex.toString());
                }
            }
            enabled = getBool(props, "enabled", enabled);
            profile = props.getProperty("profile", profile).toLowerCase(Locale.ROOT);
            if (!profile.equals("exact") && !profile.equals("safe")
                    && !profile.equals("geosleep") && !profile.equals("turbo")) {
                profile = "geosleep";
            }
            boolean isGeosleepOrTurbo = profile.equals("geosleep") || profile.equals("turbo");
            boolean isNotExact = !profile.equals("exact");
            geoSleepEnabled = getBool(props, "geoSleepEnabled", isGeosleepOrTurbo);
            smartApertures = getBool(props, "smartApertures", false);
            protectCaveBiomes = getBool(props, "protectCaveBiomes", false);
            turboZeroCarvers = getBool(props, "turboZeroCarvers", profile.equals("turbo"));
            skipPreGenMobSpawns = getBool(props, "skipPreGenMobSpawns", profile.equals("turbo"));
            crustDepth = Mth.clamp(getInt(props, "crustDepth", profile.equals("turbo") ? 12 : 20), 8, 48);
            wakeTriggerDistance = Mth.clamp(getInt(props, "wakeTriggerDistance", 24), 12, 48);
            wakeCommitsPerTick = Mth.clamp(getInt(props, "wakeCommitsPerTick", 2), 1, 4);
            wakeRadiusChunks = Mth.clamp(getInt(props, "wakeRadiusChunks", 1), 0, 2);

            noiseBanding = getBool(props, "noiseBanding", isNotExact);
            jaggedGuard = getBool(props, "jaggedGuard", jaggedGuard);
            dfCse = getBool(props, "dfCse", isNotExact);
            baseHeightCache = getBool(props, "baseHeightCache", baseHeightCache);

            biomeCache = getBool(props, "biomeCache", biomeCache);
            surfaceCompiler = getBool(props, "surfaceCompiler", isNotExact);
            placementStreams = getBool(props, "placementStreams", isNotExact);
            fastOre = getBool(props, "fastOre", isNotExact);
            diskColumns = getBool(props, "diskColumns", isNotExact);
            fastJigsaw = getBool(props, "fastJigsaw", fastJigsaw);

            parallelStages = getBool(props, "parallelStages", false);
            directNbtSerialize = getBool(props, "directNbtSerialize", directNbtSerialize);
            negativeReadCache = getBool(props, "negativeReadCache", negativeReadCache);
            fluidSkip = getBool(props, "fluidSkip", fluidSkip);
            skipEmptyPoiEntities = getBool(props, "skipEmptyPoiEntities", skipEmptyPoiEntities);
            pooledDeflate = getBool(props, "pooledDeflate", pooledDeflate);
            cruiseMode = getBool(props, "cruiseMode", cruiseMode);
            stageProfiler = getBool(props, "stageProfiler", stageProfiler);
            pregenMode = props.getProperty("pregenMode", pregenMode).toLowerCase(Locale.ROOT);
            if (!pregenMode.equals("auto") && !pregenMode.equals("on") && !pregenMode.equals("off")) pregenMode = "auto";
            compressionMode = props.getProperty("compressionMode", "deflate").toLowerCase(Locale.ROOT);
            if (!compressionMode.equals("deflate") && !compressionMode.equals("lz4")) compressionMode = "deflate";
            deflateLevel = Mth.clamp(getInt(props, "deflateLevel", deflateLevel), 1, 9);
            bumpVersion();
            save();
        }

        public static synchronized void save() {
            Properties props = new Properties();
            props.setProperty("enabled", Boolean.toString(enabled));
            props.setProperty("profile", profile);
            props.setProperty("geoSleepEnabled", Boolean.toString(geoSleepEnabled));
            props.setProperty("smartApertures", Boolean.toString(smartApertures));
            props.setProperty("protectCaveBiomes", Boolean.toString(protectCaveBiomes));
            props.setProperty("turboZeroCarvers", Boolean.toString(turboZeroCarvers));
            props.setProperty("skipPreGenMobSpawns", Boolean.toString(skipPreGenMobSpawns));
            props.setProperty("crustDepth", Integer.toString(crustDepth));
            props.setProperty("wakeTriggerDistance", Integer.toString(wakeTriggerDistance));
            props.setProperty("wakeCommitsPerTick", Integer.toString(wakeCommitsPerTick));
            props.setProperty("wakeRadiusChunks", Integer.toString(wakeRadiusChunks));
            props.setProperty("noiseBanding", Boolean.toString(noiseBanding));
            props.setProperty("jaggedGuard", Boolean.toString(jaggedGuard));
            props.setProperty("dfCse", Boolean.toString(dfCse));
            props.setProperty("baseHeightCache", Boolean.toString(baseHeightCache));
            props.setProperty("biomeCache", Boolean.toString(biomeCache));
            props.setProperty("surfaceCompiler", Boolean.toString(surfaceCompiler));
            props.setProperty("placementStreams", Boolean.toString(placementStreams));
            props.setProperty("fastOre", Boolean.toString(fastOre));
            props.setProperty("diskColumns", Boolean.toString(diskColumns));
            props.setProperty("fastJigsaw", Boolean.toString(fastJigsaw));
            props.setProperty("parallelStages", Boolean.toString(parallelStages));
            props.setProperty("directNbtSerialize", Boolean.toString(directNbtSerialize));
            props.setProperty("negativeReadCache", Boolean.toString(negativeReadCache));
            props.setProperty("fluidSkip", Boolean.toString(fluidSkip));
            props.setProperty("skipEmptyPoiEntities", Boolean.toString(skipEmptyPoiEntities));
            props.setProperty("pooledDeflate", Boolean.toString(pooledDeflate));
            props.setProperty("cruiseMode", Boolean.toString(cruiseMode));
            props.setProperty("stageProfiler", Boolean.toString(stageProfiler));
            props.setProperty("pregenMode", pregenMode);
            props.setProperty("compressionMode", compressionMode);
            props.setProperty("deflateLevel", Integer.toString(deflateLevel));
            try {
                Files.createDirectories(path().getParent());
                try (OutputStream out = Files.newOutputStream(path())) {
                    props.store(out, "Folio's Chunk Concorde v4.1 (NeoForge 1.21.1)");
                }
            } catch (IOException ex) {
                LOG.warn("[Concorde] Config save failed: {}", ex.toString());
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
     * 2. CAPABILITY NEGOTIATOR (Granular yielding — keeps BaseHeight & Mobs!)
     * ========================================================================= */
    public static final class ConcordeMixinPlugin implements IMixinConfigPlugin {
        private boolean c2me, moonrise, noisium, chunkopt, polycore, zeroseek, fastchunkgen, sleepium;

        private static boolean any(LoadingModList l, String... ids) {
            for (String id : ids) if (l.getModFileById(id) != null) return true;
            return false;
        }

        @Override
        public void onLoad(String mixinPackage) {
            var list = LoadingModList.get();
            if (list == null) return;
            c2me = any(list, "c2me", "c2me_opts_dfc", "c2me_threading_worldgen");
            moonrise = any(list, "moonrise");
            noisium = any(list, "noisium", "noisiumforked", "noisiumed", "fastnoise", "zfastnoise");
            chunkopt = any(list, "chunkopt");
            polycore = any(list, "polycore");
            zeroseek = any(list, "zeroseek");
            fastchunkgen = any(list, "fastchunkgen");
            sleepium = any(list, "sleepium");
        }

        @Override public String getRefMapperConfig() { return null; }

        @Override
        public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
            if ((mixinClassName.endsWith("$NoiseGenBiomesMixin")
                    || mixinClassName.endsWith("$NoiseGenDoFillMixin")
                    || mixinClassName.endsWith("$NoiseChunkMixin")
                    || mixinClassName.endsWith("$ChunkGenDecorMixin"))
                    && (c2me || moonrise || noisium)) return false;
            if (mixinClassName.endsWith("$RandomStateMixin") && (c2me || sleepium)) return false;
            if (mixinClassName.endsWith("$AquiferMixin") && (polycore || c2me)) return false;
            if (mixinClassName.endsWith("$ChunkSerializerMixin") && (c2me || moonrise || fastchunkgen)) return false;
            if ((mixinClassName.endsWith("$RegionStorageMixin") || mixinClassName.endsWith("$RegionVersionMixin"))
                    && (c2me || moonrise || fastchunkgen || chunkopt)) return false;
            if (mixinClassName.endsWith("$ChunkMapStageMixin")
                    && (c2me || moonrise || chunkopt || polycore || zeroseek || fastchunkgen || sleepium)) return false;
            return true;
        }

        @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
        @Override public List<String> getMixins() { return null; }
        @Override public void preApply(String t, ClassNode tc, String m, IMixinInfo i) { }
        @Override public void postApply(String t, ClassNode tc, String m, IMixinInfo i) { }
    }

    /* =========================================================================
     * 3. STAGE MICRO-PROFILER
     * ========================================================================= */
    public static final class StageProfiler {
        private static final ConcurrentHashMap<String, LongAdder[]> STATS = new ConcurrentHashMap<>();
        private static final ThreadLocal<long[]> TL_STACK = ThreadLocal.withInitial(() -> new long[8]);
        private static final ThreadLocal<int[]> TL_TOP = ThreadLocal.withInitial(() -> new int[1]);

        public static boolean enabled() {
            return ConcordeConfig.stageProfiler;
        }

        public static void enterStep(ChunkStatus status) {
            int[] top = TL_TOP.get();
            long[] stack = TL_STACK.get();
            int idx = top[0];
            if (idx < stack.length) {
                stack[idx] = System.nanoTime();
                top[0] = idx + 1;
            }
        }

        public static long popEnterNanos() {
            int[] top = TL_TOP.get();
            int idx = top[0];
            if (idx <= 0) return 0L;
            idx--;
            top[0] = idx;
            return TL_STACK.get()[idx];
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
                sb.append(String.format(Locale.ROOT, "%-20s count=%-6d avg=%.2fms total=%.0fms\n",
                        e.getKey(), count, avgMs, totalMs));
            }
            return sb.toString().trim();
        }
    }

    /* =========================================================================
     * 4. REAL TELEMETRY + 10-SECOND LOCK-FREE CPS METER
     * ========================================================================= */
    public static final class ConcordeTelemetry {
        public static final LongAdder noiseChunksBanded = new LongAdder();
        public static final LongAdder noiseBandCellsSkipped = new LongAdder();
        public static final LongAdder noiseUniformSections = new LongAdder();
        public static final LongAdder noiseNanos = new LongAdder();

        public static final LongAdder dfNodesDeduped = new LongAdder();
        public static final LongAdder baseHeightHits = new LongAdder();
        public static final LongAdder baseHeightMisses = new LongAdder();

        public static final LongAdder biomeChunksCached = new LongAdder();
        public static final LongAdder biomeL1Hits = new LongAdder();
        public static final LongAdder biomeL2Hits = new LongAdder();
        public static final LongAdder biomeMisses = new LongAdder();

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
        public static final LongAdder oreCornersSkipped = new LongAdder();
        public static final LongAdder diskColumnsSkipped = new LongAdder();
        public static final LongAdder diskColumnsPlaced = new LongAdder();

        public static final LongAdder jigsawCacheHits = new LongAdder();
        public static final LongAdder jigsawCacheMisses = new LongAdder();

        public static final LongAdder parallelStepsRun = new LongAdder();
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
        private static final long[] CPS_SEC = new long[CPS_RING];
        private static final LongAdder[] CPS_CNT = new LongAdder[CPS_RING];
        static {
            for (int i = 0; i < CPS_RING; i++) CPS_CNT[i] = new LongAdder();
        }

        public static void recordFullChunk() {
            totalFullChunks.increment();
            long sec = System.nanoTime() / 1_000_000_000L;
            int idx = (int) (sec & (CPS_RING - 1));
            if (CPS_SEC[idx] != sec) {
                synchronized (CPS_SEC) {
                    if (CPS_SEC[idx] != sec) {
                        CPS_CNT[idx].reset();
                        CPS_SEC[idx] = sec;
                    }
                }
            }
            CPS_CNT[idx].increment();
        }

        public static double recentCps() {
            long nowSec = System.nanoTime() / 1_000_000_000L;
            long sum = 0L;
            int activeSecs = 0;
            for (int i = 1; i <= 10; i++) {
                long targetSec = nowSec - i;
                int idx = (int) (targetSec & (CPS_RING - 1));
                if (CPS_SEC[idx] == targetSec) {
                    long c = CPS_CNT[idx].sum();
                    if (c > 0) activeSecs++;
                    sum += c;
                }
            }
            return activeSecs == 0 ? 0.0 : (double) sum / (double) Math.max(1, activeSecs);
        }

        public static String summary() {
            long nc = Math.max(1L, noiseChunksBanded.sum());
            long sc = Math.max(1L, surfaceChunksSliced.sum());
            long bL1 = biomeL1Hits.sum(), bL2 = biomeL2Hits.sum(), bMiss = biomeMisses.sum();
            long bTot = Math.max(1L, bL1 + bL2 + bMiss);
            long bhHit = baseHeightHits.sum(), bhTot = Math.max(1L, bhHit + baseHeightMisses.sum());
            long sBef = Math.max(1L, surfaceRulesBefore.sum());
            double sTrim = Math.max(0.0, 100.0 * (1.0 - (double) surfaceRulesAfter.sum() / sBef));
            long oTot = Math.max(1L, oreSectionsChecked.sum() + oreSectionsSkipped.sum());
            long jTot = Math.max(1L, jigsawCacheHits.sum() + jigsawCacheMisses.sum());
            long wk = Math.max(1L, geoWakeCompleted.sum());
            long geoTot = Math.max(1L, geoSleepChunks.sum() + geoEagerStructures.sum() + geoEagerApertures.sum());

            return String.join("\n",
                    "=== Folio's Chunk Concorde v4.1 Stats ===",
                    String.format(Locale.ROOT, "Mode: enabled=%s profile=%s pregen=%s par=%s mobSkip=%s cps=%.2f (full=%d) freeHeap=%dMB",
                            ConcordeConfig.enabled, ConcordeConfig.profile, SlipstreamIO.stateLabel(),
                            ConcordeConfig.parallelStages, ConcordeConfig.skipPreGenMobSpawns,
                            recentCps(), totalFullChunks.sum(), freeHeapMB()),
                    String.format(Locale.ROOT, "NOISE: chunks=%d avg=%.2fms | skippedCells=%d uniformSec=%d",
                            noiseChunksBanded.sum(), (noiseNanos.sum() / 1e6) / nc,
                            noiseBandCellsSkipped.sum(), noiseUniformSections.sum()),
                    String.format(Locale.ROOT, "DFGRAPH: cseDedup=%d | baseH=%.1f%%(%d/%d)",
                            dfNodesDeduped.sum(), 100.0 * bhHit / bhTot, bhHit, bhTot),
                    String.format(Locale.ROOT, "GEOSLEEP: sleeping=%d (%.1f%%) eagerStruct=%d eagerAper=%d | woke=%d(queued=%d, avg=%.1fms)",
                            geoSleepChunks.sum(), 100.0 * geoSleepChunks.sum() / geoTot,
                            geoEagerStructures.sum(), geoEagerApertures.sum(),
                            geoWakeCompleted.sum(), geoWakeQueued.sum(), (geoWakeNanos.sum() / 1e6) / wk),
                    String.format(Locale.ROOT, "BIOMES: chunks=%d L1=%.1f%% L2=%.1f%% miss=%d",
                            biomeChunksCached.sum(), 100.0 * bL1 / bTot, 100.0 * bL2 / bTot, bMiss),
                    String.format(Locale.ROOT, "SURFACE: chunks=%d avg=%.2fms | trimmed=%.1f%% crustStrip=%d | carverSkip=%d",
                            surfaceChunksSliced.sum(), (surfaceNanos.sum() / 1e6) / sc,
                            sTrim, surfaceCrustStripped.sum(), carverChunksSkipped.sum()),
                    String.format(Locale.ROOT, "FEATURES: placeFast=%d customBypass=%d fallback=%d yCut=%d | oreSkip=%d(%.1f%%) corners=%d diskSkip=%d",
                            placementFastRuns.sum(), placementCustomBypassed.sum(),
                            placementFallbackRuns.sum(), placementYCutoffs.sum(),
                            oreSectionsSkipped.sum(), 100.0 * oreSectionsSkipped.sum() / oTot,
                            oreCornersSkipped.sum(), diskColumnsSkipped.sum()),
                    String.format(Locale.ROOT, "STRUCT/PAR: parSteps=%d | jigsawHit=%d(%.1f%%)",
                            parallelStepsRun.sum(), jigsawCacheHits.sum(), 100.0 * jigsawCacheHits.sum() / jTot),
                    String.format(Locale.ROOT, "IO/TICK: comp=%s(lvl=%d) directNbt=%d deflate=%d negHit=%d emptySkip=%d mobSkip=%d fluidSkip=%d cruiseSkip=%d errs=%d",
                            ConcordeConfig.compressionMode, ConcordeConfig.deflateLevel, directNbtSections.sum(),
                            deflateChunks.sum(), negativeReadHits.sum(), emptyPoiEntSkipped.sum(),
                            spawnMobsSkipped.sum(), fluidTicksSkipped.sum(), cruiseTicksSkipped.sum(),
                            fallbackErrors.sum())
            );
        }
    }

    /* =========================================================================
     * 5. CACHED CLIMATE SAMPLER (Monotonic 64-bit stamp)
     * ========================================================================= */
    public static final class CachedClimateSampler {
        private static final int L2_SIZE = 1 << 16;
        private static final int L2_MASK = L2_SIZE - 1;
        private static volatile AtomicReferenceArray<ColEntry> L2 = new AtomicReferenceArray<>(L2_SIZE);
        private static final ThreadLocal<MutablePointCtx> TL_CTX = ThreadLocal.withInitial(MutablePointCtx::new);
        private static final AtomicLong NEXT_STAMP = new AtomicLong(1L);
        private static final Map<Climate.Sampler, Long> STAMPS =
                Collections.synchronizedMap(new WeakHashMap<>());

        static final class MutablePointCtx implements DensityFunction.FunctionContext {
            int x, y, z;
            void set(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
            @Override public int blockX() { return x; }
            @Override public int blockY() { return y; }
            @Override public int blockZ() { return z; }
        }

        static final class ColEntry {
            final int qx, qz;
            final long stamp;
            final double t, h, c, e, w;

            ColEntry(int qx, int qz, long stamp, double t, double h, double c, double e, double w) {
                this.qx = qx; this.qz = qz; this.stamp = stamp;
                this.t = t; this.h = h; this.c = c; this.e = e; this.w = w;
            }
        }

        public static void clearL2() {
            L2 = new AtomicReferenceArray<>(L2_SIZE);
            STAMPS.clear();
        }

        private static long stampOf(Climate.Sampler base) {
            Long id = STAMPS.get(base);
            if (id != null) return id;
            synchronized (STAMPS) {
                return STAMPS.computeIfAbsent(base, k -> NEXT_STAMP.getAndIncrement());
            }
        }

        static final class ChunkColCache {
            final Climate.Sampler base;
            final int qx0, qz0;
            final long stamp;
            final boolean[] valid = new boolean[16];
            final double[] t = new double[16], h = new double[16], c = new double[16], e = new double[16], w = new double[16];

            ChunkColCache(Climate.Sampler base, int qx0, int qz0) {
                this.base = base;
                this.qx0 = qx0;
                this.qz0 = qz0;
                this.stamp = stampOf(base);
            }

            double getChannel(int ch, int blockX, int blockZ) {
                int qx = blockX >> 2;
                int qz = blockZ >> 2;
                int lx = qx - qx0;
                int lz = qz - qz0;
                if ((lx & ~3) == 0 && (lz & ~3) == 0) {
                    int i = (lz << 2) | lx;
                    if (valid[i]) {
                        ConcordeTelemetry.biomeL1Hits.increment();
                        return switch (ch) {
                            case 0 -> t[i];
                            case 1 -> h[i];
                            case 2 -> c[i];
                            case 3 -> e[i];
                            default -> w[i];
                        };
                    }
                    ColEntry entry = fetchL2OrCompute(qx, qz);
                    t[i] = entry.t; h[i] = entry.h; c[i] = entry.c; e[i] = entry.e; w[i] = entry.w;
                    valid[i] = true;
                    return switch (ch) {
                        case 0 -> entry.t;
                        case 1 -> entry.h;
                        case 2 -> entry.c;
                        case 3 -> entry.e;
                        default -> entry.w;
                    };
                }
                ColEntry entry = fetchL2OrCompute(qx, qz);
                return switch (ch) {
                    case 0 -> entry.t;
                    case 1 -> entry.h;
                    case 2 -> entry.c;
                    case 3 -> entry.e;
                    default -> entry.w;
                };
            }

            private ColEntry fetchL2OrCompute(int qx, int qz) {
                AtomicReferenceArray<ColEntry> arr = L2;
                int slot = (int) mix64(((long) qx * 0x9E3779B97F4A7C15L) ^ ((long) qz * 0xBF58476D1CE4E5B9L) ^ stamp) & L2_MASK;
                ColEntry cur = arr.get(slot);
                if (cur != null && cur.qx == qx && cur.qz == qz && cur.stamp == stamp) {
                    ConcordeTelemetry.biomeL2Hits.increment();
                    return cur;
                }
                ConcordeTelemetry.biomeMisses.increment();
                MutablePointCtx ctx = TL_CTX.get();
                ctx.set(qx << 2, 0, qz << 2);
                double vt = base.temperature().compute(ctx);
                double vh = base.humidity().compute(ctx);
                double vc = base.continentalness().compute(ctx);
                double ve = base.erosion().compute(ctx);
                double vw = base.weirdness().compute(ctx);
                ColEntry created = new ColEntry(qx, qz, stamp, vt, vh, vc, ve, vw);
                arr.set(slot, created);
                return created;
            }
        }

        static final class Cached2DChannel implements DensityFunction {
            private final ChunkColCache cache;
            private final DensityFunction orig;
            private final int channel;

            Cached2DChannel(ChunkColCache cache, DensityFunction orig, int channel) {
                this.cache = cache;
                this.orig = orig;
                this.channel = channel;
            }

            @Override public double compute(FunctionContext ctx) { return cache.getChannel(channel, ctx.blockX(), ctx.blockZ()); }
            @Override public void fillArray(double[] array, ContextProvider provider) { provider.fillAllDirectly(array, this); }
            @Override public DensityFunction mapAll(Visitor visitor) { return visitor.apply(orig.mapAll(visitor)); }
            @Override public double minValue() { return orig.minValue(); }
            @Override public double maxValue() { return orig.maxValue(); }
            @Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { return orig.codec(); }
        }

        public static Climate.Sampler wrapForChunk(Climate.Sampler base, int qx0, int qz0) {
            ChunkColCache cache = new ChunkColCache(base, qx0, qz0);
            return new Climate.Sampler(
                    new Cached2DChannel(cache, base.temperature(), 0),
                    new Cached2DChannel(cache, base.humidity(), 1),
                    new Cached2DChannel(cache, base.continentalness(), 2),
                    new Cached2DChannel(cache, base.erosion(), 3),
                    base.depth(),
                    new Cached2DChannel(cache, base.weirdness(), 4),
                    base.spawnTarget()
            );
        }
    }

    /* =========================================================================
     * 6. SURFACE COMPILER v4.1 (Multi-NS TerraBlender reconstruction + border seams)
     * ========================================================================= */
    public static final class SurfaceCompiler {
        public static final ThreadLocal<Boolean> IN_CONCORDE = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private static final SurfaceRules.RuleSource EMPTY_RULE = SurfaceRules.ifTrue(
                SurfaceRules.yBlockCheck(VerticalAnchor.absolute(32768), 0),
                SurfaceRules.state(Blocks.STONE.defaultBlockState()));

        private record SliceKey(Set<ResourceKey<Biome>> biomes, int flags) { }

        private static final Map<SurfaceRules.RuleSource, ConcurrentHashMap<SliceKey, SurfaceRules.RuleSource>> SLICE_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final int MAX_KEYS = 512;

        private static volatile Field F_SEQ_LIST, F_TEST_IF, F_TEST_THEN, F_BIOME_TEST, F_NOT_INVERT;
        private static volatile Field F_VGRAD_NAME, F_TB_BY_NS, F_TB_BASE;
        private static volatile Constructor<?> F_TB_CTOR;
        private static volatile boolean TB_CTOR_MAP_FIRST;
        private static volatile boolean initDone;
        private static volatile boolean tbWarned;
        private static final ThreadLocal<BlockPos.MutableBlockPos> TL_EDGE_POS =
                ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

        public static void clearCaches() {
            SLICE_CACHE.clear();
        }

        public static String diag() {
            return "SurfaceCompiler(seq=" + (F_SEQ_LIST != null)
                    + ", test=" + (F_TEST_IF != null && F_TEST_THEN != null)
                    + ", tb=" + (F_TB_CTOR != null) + ")";
        }

        private static synchronized void initReflect() {
            if (initDone) return;
            initDone = true;
            try {
                for (Class<?> inner : SurfaceRules.class.getDeclaredClasses()) {
                    String sn = inner.getSimpleName();
                    if (sn.equals("SequenceRuleSource")) F_SEQ_LIST = findField(inner, "sequence");
                    else if (sn.equals("TestRuleSource")) {
                        F_TEST_IF = findField(inner, "ifTrue");
                        F_TEST_THEN = findField(inner, "thenRun");
                    } else if (sn.equals("BiomeConditionSource")) {
                        F_BIOME_TEST = findField(inner, "biomeNameTest");
                    } else if (sn.equals("NotConditionSource")) {
                        F_NOT_INVERT = findField(inner, "invert");
                    } else if (sn.equals("VerticalGradientConditionSource")) {
                        F_VGRAD_NAME = findField(inner, "randomName");
                    }
                }
                if (F_SEQ_LIST == null || F_TEST_IF == null || F_TEST_THEN == null) {
                    LOG.warn("[Concorde] SurfaceCompiler reflection init incomplete; disabling surfaceCompiler.");
                    ConcordeConfig.surfaceCompiler = false;
                }
            } catch (Throwable t) {
                LOG.warn("[Concorde] SurfaceCompiler reflection init failed: {}", t.toString());
                ConcordeConfig.surfaceCompiler = false;
            }
        }

        private static synchronized void initTbReflect(Class<?> tbCls) {
            if (F_TB_CTOR != null || tbWarned) return;
            F_TB_BY_NS = findField(tbCls, "sources");
            F_TB_BASE = findField(tbCls, "baseRule", "base");
            if (F_TB_BY_NS != null && F_TB_BASE != null) {
                for (Constructor<?> c : tbCls.getDeclaredConstructors()) {
                    Class<?>[] pt = c.getParameterTypes();
                    if (pt.length == 2) {
                        if (Map.class.isAssignableFrom(pt[0]) && SurfaceRules.RuleSource.class.isAssignableFrom(pt[1])) {
                            c.setAccessible(true);
                            F_TB_CTOR = c;
                            TB_CTOR_MAP_FIRST = true;
                            return;
                        }
                        if (SurfaceRules.RuleSource.class.isAssignableFrom(pt[0]) && Map.class.isAssignableFrom(pt[1])) {
                            c.setAccessible(true);
                            F_TB_CTOR = c;
                            TB_CTOR_MAP_FIRST = false;
                            return;
                        }
                    }
                }
            }
            tbWarned = true;
            LOG.warn("[Concorde] TerraBlender NamespacedSurfaceRuleSource ctor mismatch; multi-NS slicing will pass through.");
        }

        static Set<ResourceKey<Biome>> collectChunkAndBorderBiomes(ChunkAccess chunk, BiomeManager biomeManager) {
            Set<ResourceKey<Biome>> set = new HashSet<>(8);
            for (LevelChunkSection sec : chunk.getSections()) {
                if (sec == null) continue;
                sec.getBiomes().getAll(h -> h.unwrapKey().ifPresent(set::add));
            }
            if (biomeManager != null) {
                // Sample edge ring across Voronoi bleed zone (Han F4 seam fix).
                int minX = chunk.getPos().getMinBlockX();
                int minZ = chunk.getPos().getMinBlockZ();
                BlockPos.MutableBlockPos mp = TL_EDGE_POS.get();
                int[] ys = {64, 0};
                for (int y : ys) {
                    for (int i = 0; i < 16; i += 4) {
                        biomeManager.getBiome(mp.set(minX - 1, y, minZ + i)).unwrapKey().ifPresent(set::add);
                        biomeManager.getBiome(mp.set(minX + 16, y, minZ + i)).unwrapKey().ifPresent(set::add);
                        biomeManager.getBiome(mp.set(minX + i, y, minZ - 1)).unwrapKey().ifPresent(set::add);
                        biomeManager.getBiome(mp.set(minX + i, y, minZ + 16)).unwrapKey().ifPresent(set::add);
                    }
                }
            }
            return set;
        }

        @SuppressWarnings("unchecked")
        private static int countNodes(SurfaceRules.RuleSource rule) {
            if (rule == null) return 0;
            try {
                String sn = rule.getClass().getSimpleName();
                if (sn.equals("SequenceRuleSource")) {
                    List<SurfaceRules.RuleSource> seq = (List<SurfaceRules.RuleSource>) F_SEQ_LIST.get(rule);
                    int n = 1;
                    for (int i = 0; i < seq.size(); i++) n += countNodes(seq.get(i));
                    return n;
                }
                if (sn.equals("TestRuleSource")) {
                    return 1 + countNodes((SurfaceRules.RuleSource) F_TEST_THEN.get(rule));
                }
            } catch (Throwable ignored) { }
            return 1;
        }

        public static SurfaceRules.RuleSource sliceForChunk(SurfaceRules.RuleSource root, ChunkAccess chunk,
                                                            BiomeManager biomeManager, Registry<Biome> reg,
                                                            boolean sleeping, int crustBottomY, int minBuildY) {
            if (root == null) return root;
            if (!initDone) initReflect();
            if (F_SEQ_LIST == null || F_TEST_IF == null || F_TEST_THEN == null) return root;

            Set<ResourceKey<Biome>> biomes = collectChunkAndBorderBiomes(chunk, biomeManager);
            if (biomes.isEmpty() || biomes.size() > 16) return root;

            boolean stripDeepslate = sleeping && crustBottomY >= 16;
            boolean stripBedrock = sleeping && crustBottomY > minBuildY + 8;
            int flags = (stripDeepslate ? 2 : 0) | (stripBedrock ? 1 : 0);

            ConcurrentHashMap<SliceKey, SurfaceRules.RuleSource> byKey =
                    SLICE_CACHE.computeIfAbsent(root, k -> new ConcurrentHashMap<>(64));
            SliceKey key = new SliceKey(biomes, flags);
            SurfaceRules.RuleSource hit = byKey.get(key);
            if (hit != null) return hit;

            int[] stats = new int[2];
            SurfaceRules.RuleSource out = pruneRule(root, biomes, stripDeepslate, stripBedrock, stats);
            if (out == null) out = EMPTY_RULE;
            int after = countNodes(out);
            ConcordeTelemetry.surfaceRulesBefore.add(Math.max(stats[0], after));
            ConcordeTelemetry.surfaceRulesAfter.add(after);
            if (stats[1] > 0) ConcordeTelemetry.surfaceCrustStripped.add(stats[1]);
            if (byKey.size() < MAX_KEYS) {
                byKey.putIfAbsent(key, out);
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        private static SurfaceRules.RuleSource pruneRule(SurfaceRules.RuleSource rule, Set<ResourceKey<Biome>> biomes,
                                                         boolean stripDeepslate, boolean stripBedrock, int[] stats) {
            if (rule == null) return null;
            stats[0]++;
            try {
                if (rule.getClass().getName().contains("NamespacedSurfaceRuleSource")) {
                    initTbReflect(rule.getClass());
                    if (F_TB_BY_NS == null || F_TB_BASE == null) return rule;

                    Map<String, SurfaceRules.RuleSource> origMap =
                            (Map<String, SurfaceRules.RuleSource>) F_TB_BY_NS.get(rule);
                    SurfaceRules.RuleSource origBase = (SurfaceRules.RuleSource) F_TB_BASE.get(rule);
                    SurfaceRules.RuleSource pBase = origBase != null
                            ? pruneRule(origBase, biomes, stripDeepslate, stripBedrock, stats) : null;

                    Set<String> activeNs = new HashSet<>(4);
                    for (ResourceKey<Biome> rk : biomes) activeNs.add(rk.location().getNamespace());

                    Map<String, SurfaceRules.RuleSource> prunedMap = new HashMap<>(4);
                    if (origMap != null) {
                        for (String ns : activeNs) {
                            SurfaceRules.RuleSource sub = origMap.get(ns);
                            if (sub != null) {
                                SurfaceRules.RuleSource ps = pruneRule(sub, biomes, stripDeepslate, stripBedrock, stats);
                                if (ps != null) prunedMap.put(ns, ps);
                            }
                        }
                    }

                    // If no custom namespace rules apply (e.g. vanilla biomes only), drop wrapper completely!
                    if (prunedMap.isEmpty()) return pBase;
                    // Single namespace in chunk: safe flat sequence without wrapper dispatch!
                    if (activeNs.size() == 1 && prunedMap.size() == 1) {
                        SurfaceRules.RuleSource onlyNs = prunedMap.values().iterator().next();
                        if (pBase == null) return onlyNs;
                        if (onlyNs.getClass().getSimpleName().equals("BlockRuleSource")) return onlyNs;
                        return SurfaceRules.sequence(onlyNs, pBase);
                    }
                    // Multi-namespace chunk: reconstruct pruned NamespacedSurfaceRuleSource preserving NS isolation!
                    if (F_TB_CTOR == null) return rule;
                    ImmutableMap<String, SurfaceRules.RuleSource> imMap = ImmutableMap.copyOf(prunedMap);
                    SurfaceRules.RuleSource safeBase = pBase != null ? pBase : EMPTY_RULE;
                    return TB_CTOR_MAP_FIRST
                            ? (SurfaceRules.RuleSource) F_TB_CTOR.newInstance(imMap, safeBase)
                            : (SurfaceRules.RuleSource) F_TB_CTOR.newInstance(safeBase, imMap);
                }

                String sn = rule.getClass().getSimpleName();
                if (sn.equals("SequenceRuleSource")) {
                    List<SurfaceRules.RuleSource> seq = (List<SurfaceRules.RuleSource>) F_SEQ_LIST.get(rule);
                    List<SurfaceRules.RuleSource> keep = new ArrayList<>(Math.min(8, seq.size()));
                    boolean changed = false;
                    for (SurfaceRules.RuleSource child : seq) {
                        SurfaceRules.RuleSource p = pruneRule(child, biomes, stripDeepslate, stripBedrock, stats);
                        if (p == null) { changed = true; continue; }
                        if (p != child) changed = true;
                        keep.add(p);
                        if (p.getClass().getSimpleName().equals("BlockRuleSource")) {
                            if (keep.size() < seq.size()) changed = true;
                            break;
                        }
                    }
                    if (keep.isEmpty()) return null;
                    if (!changed) return rule;
                    if (keep.size() == 1) return keep.get(0);
                    return SurfaceRules.sequence(keep.toArray(new SurfaceRules.RuleSource[0]));
                }
                if (sn.equals("TestRuleSource")) {
                    SurfaceRules.ConditionSource cond = (SurfaceRules.ConditionSource) F_TEST_IF.get(rule);
                    SurfaceRules.RuleSource thenRun = (SurfaceRules.RuleSource) F_TEST_THEN.get(rule);
                    int v = evalStaticCond(cond, biomes, stripDeepslate, stripBedrock, stats);
                    if (v == -1) return null;
                    SurfaceRules.RuleSource pt = pruneRule(thenRun, biomes, stripDeepslate, stripBedrock, stats);
                    if (pt == null) return null;
                    if (v == 1) return pt;
                    return pt == thenRun ? rule : SurfaceRules.ifTrue(cond, pt);
                }
            } catch (Throwable ignored) { }
            return rule;
        }

        @SuppressWarnings("unchecked")
        private static int evalStaticCond(SurfaceRules.ConditionSource cond, Set<ResourceKey<Biome>> biomes,
                                          boolean stripDeepslate, boolean stripBedrock, int[] stats) throws Exception {
            if (cond == null) return 0;
            String sn = cond.getClass().getSimpleName();
            if (sn.equals("BiomeConditionSource") && F_BIOME_TEST != null) {
                Predicate<ResourceKey<Biome>> pred = (Predicate<ResourceKey<Biome>>) F_BIOME_TEST.get(cond);
                boolean anyT = false, anyF = false;
                for (ResourceKey<Biome> rk : biomes) {
                    if (pred.test(rk)) anyT = true; else anyF = true;
                    if (anyT && anyF) return 0;
                }
                return anyT ? 1 : -1;
            }
            if (sn.equals("NotConditionSource") && F_NOT_INVERT != null) {
                int inner = evalStaticCond((SurfaceRules.ConditionSource) F_NOT_INVERT.get(cond),
                        biomes, stripDeepslate, stripBedrock, stats);
                return -inner;
            }
            if (sn.equals("VerticalGradientConditionSource") && F_VGRAD_NAME != null) {
                String name = String.valueOf(F_VGRAD_NAME.get(cond)).toLowerCase(Locale.ROOT);
                if (stripBedrock && name.contains("bedrock_floor")) { stats[1]++; return -1; }
                if (stripDeepslate && name.contains("deepslate")) { stats[1]++; return -1; }
            }
            return 0;
        }
    }

    /* =========================================================================
     * 7. NOISE BAND ENGINE
     * ========================================================================= */
    public static final class NoiseBandEngine {
        public static final class ChunkScratchSlab {
            public final int[] prelim = new int[25];
            public final short[] topWorld = new short[256];
            public final short[] topOcean = new short[256];
            public boolean[] dirty = new boolean[32];

            public boolean[] ensureDirty(int len) {
                if (dirty.length < len) dirty = new boolean[len];
                return dirty;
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

        public static void fillUniformSectionUnchecked(LevelChunkSection section, BlockState state) {
            if (state.isAir() && section.hasOnlyAir()) return;
            if (HAS_LITHIUM) {
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++)
                        for (int x = 0; x < 16; x++)
                            section.setBlockState(x, y, z, state, false);
                return;
            }
            PalettedContainer<BlockState> states = section.getStates();
            for (int y = 0; y < 16; y++)
                for (int z = 0; z < 16; z++)
                    for (int x = 0; x < 16; x++)
                        states.getAndSetUnchecked(x, y, z, state);
            section.recalcBlockCounts();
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
                        PalettedContainer<BlockState> states = sec.getStates();
                        for (int y = 0; y < 16; y++) {
                            BlockState s = y == 0 ? bedrock : (secY + y < 0 ? deep : defaultBlock);
                            for (int z = 0; z < 16; z++)
                                for (int x = 0; x < 16; x++)
                                    states.getAndSetUnchecked(x, y, z, s);
                        }
                        sec.recalcBlockCounts();
                    }
                } else {
                    fillUniformSectionUnchecked(sec, secY < 0 ? deep : defaultBlock);
                }
                ConcordeTelemetry.noiseUniformSections.increment();
            }
        }

        public static void fillBiomesFast(ChunkAccess chunk, BiomeSource biomeSource, Climate.Sampler sampler) {
            int qx0 = chunk.getPos().getMinBlockX() >> 2;
            int qz0 = chunk.getPos().getMinBlockZ() >> 2;
            Climate.Sampler cached = ConcordeConfig.biomeCache
                    ? CachedClimateSampler.wrapForChunk(sampler, qx0, qz0) : sampler;
            ConcordeTelemetry.biomeChunksCached.increment();

            LevelChunkSection[] secs = chunk.getSections();
            int minSec = chunk.getMinSection();
            BiomeResolver resolver = (qx, qy, qz, s) -> biomeSource.getNoiseBiome(qx, qy, qz, s);
            for (int sy = 0; sy < secs.length; sy++) {
                LevelChunkSection sec = secs[sy];
                if (sec == null) continue;
                sec.fillBiomesFromNoise(resolver, cached, qx0, (minSec + sy) << 2, qz0);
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
     * 8. COMMANDS (/concorde stats|cps|diag|stages|profile|wake|wakeall|toggle|reload)
     * ========================================================================= */
    public static final class ConcordeCommands {
        static void register(CommandDispatcher<CommandSourceStack> d) {
            d.register(Commands.literal("concorde")
                    .requires(src -> src.hasPermission(2))
                    .then(Commands.literal("stats").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(ConcordeTelemetry.summary()), false);
                        return 1;
                    }))
                    .then(Commands.literal("cps").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(
                                String.format(Locale.ROOT, "[Concorde] live=%.2f CPS | totalFull=%d | profile=%s | pregen=%s",
                                        ConcordeTelemetry.recentCps(), ConcordeTelemetry.totalFullChunks.sum(),
                                        ConcordeConfig.profile, SlipstreamIO.stateLabel())), false);
                        return 1;
                    }))
                    .then(Commands.literal("diag").executes(ctx -> {
                        String msg = String.join("\n",
                                "=== Concorde v4.1 Diagnostics ===",
                                SurfaceCompiler.diag(),
                                PlacementStreams.diag(),
                                ParallelMailbox.diag(),
                                String.format(Locale.ROOT, "Yields: c2me=%s noisium=%s moonrise=%s chunkopt=%s polycore=%s zeroseek=%s fastchunkgen=%s sleepium=%s scalablelux=%s",
                                        HAS_C2ME, HAS_NOISIUM, HAS_MOONRISE, HAS_CHUNKOPT, HAS_POLYCORE,
                                        HAS_ZEROSEEK, HAS_FASTCHUNKGEN, HAS_SLEEPIUM, HAS_SCALABLELUX));
                        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                        return 1;
                    }))
                    .then(Commands.literal("stages")
                            .executes(ctx -> {
                                ctx.getSource().sendSuccess(() -> Component.literal(StageProfiler.summary()), false);
                                return 1;
                            })
                            .then(Commands.literal("on").executes(ctx -> {
                                ConcordeConfig.stageProfiler = true;
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] stageProfiler -> true"), true);
                                return 1;
                            }))
                            .then(Commands.literal("off").executes(ctx -> {
                                ConcordeConfig.stageProfiler = false;
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] stageProfiler -> false"), true);
                                return 1;
                            }))
                            .then(Commands.literal("reset").executes(ctx -> {
                                StageProfiler.reset();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] stageProfiler reset."), true);
                                return 1;
                            })))
                    .then(Commands.literal("profile").then(Commands.argument("name", StringArgumentType.word())
                            .executes(ctx -> {
                                String n = StringArgumentType.getString(ctx, "name").toLowerCase(Locale.ROOT);
                                if (!n.equals("exact") && !n.equals("safe")
                                        && !n.equals("geosleep") && !n.equals("turbo")) {
                                    ctx.getSource().sendFailure(Component.literal("Profiles: exact | safe | geosleep | turbo"));
                                    return 0;
                                }
                                ConcordeConfig.applyProfile(n);
                                clearAllCaches();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] profile -> " + n + " (caches cleared)"), true);
                                return 1;
                            })))
                    .then(Commands.literal("wake").then(Commands.argument("radius", IntegerArgumentType.integer(0, 16))
                            .executes(ctx -> {
                                int r = IntegerArgumentType.getInteger(ctx, "radius");
                                ServerLevel lvl = ctx.getSource().getLevel();
                                var pos = ctx.getSource().getPosition();
                                int q = GeoWakeScheduler.wakeRadius(lvl, Mth.floor(pos.x) >> 4, Mth.floor(pos.z) >> 4, r);
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] Queued wake for " + q + " chunks (r=" + r + ")"), true);
                                return 1;
                            })))
                    .then(Commands.literal("wakeall").executes(ctx -> {
                        int total = 0;
                        for (ServerLevel sl : ctx.getSource().getServer().getAllLevels()) {
                            total += GeoWakeScheduler.wakeAllLoaded(sl);
                        }
                        int fTotal = total;
                        ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] Queued wakeall for " + fTotal + " loaded sleeping chunks."), true);
                        return 1;
                    }))
                    .then(Commands.literal("reload").executes(ctx -> {
                        ConcordeConfig.load();
                        SlipstreamIO.applyCompressionMode(ConcordeConfig.compressionMode);
                        clearAllCaches();
                        ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] Reloaded & cleared all caches."), true);
                        return 1;
                    }))
                    .then(Commands.literal("pregen").then(Commands.argument("mode", StringArgumentType.word())
                            .executes(ctx -> {
                                String m = StringArgumentType.getString(ctx, "mode").toLowerCase(Locale.ROOT);
                                if (!m.equals("auto") && !m.equals("on") && !m.equals("off")) {
                                    ctx.getSource().sendFailure(Component.literal("Use: auto | on | off"));
                                    return 0;
                                }
                                ConcordeConfig.pregenMode = m;
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] pregenMode=" + m), true);
                                return 1;
                            })))
                    .then(Commands.literal("compression").then(Commands.argument("mode", StringArgumentType.word())
                            .executes(ctx -> {
                                String m = StringArgumentType.getString(ctx, "mode").toLowerCase(Locale.ROOT);
                                if (!m.equals("deflate") && !m.equals("lz4")) {
                                    ctx.getSource().sendFailure(Component.literal("Use: deflate | lz4"));
                                    return 0;
                                }
                                ConcordeConfig.compressionMode = m;
                                SlipstreamIO.applyCompressionMode(m);
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] compression=" + m), true);
                                return 1;
                            })))
                    .then(Commands.literal("deflatelevel").then(Commands.argument("level", IntegerArgumentType.integer(1, 9))
                            .executes(ctx -> {
                                int lvl = IntegerArgumentType.getInteger(ctx, "level");
                                ConcordeConfig.deflateLevel = lvl;
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] deflateLevel=" + lvl), true);
                                return 1;
                            })))
                    .then(Commands.literal("toggle").then(Commands.argument("module", StringArgumentType.word())
                            .executes(ctx -> {
                                String mod = StringArgumentType.getString(ctx, "module").toLowerCase(Locale.ROOT);
                                Boolean val = switch (mod) {
                                    case "all" -> ConcordeConfig.enabled = !ConcordeConfig.enabled;
                                    case "geosleep" -> ConcordeConfig.geoSleepEnabled = !ConcordeConfig.geoSleepEnabled;
                                    case "apertures" -> ConcordeConfig.smartApertures = !ConcordeConfig.smartApertures;
                                    case "cavebiomes" -> ConcordeConfig.protectCaveBiomes = !ConcordeConfig.protectCaveBiomes;
                                    case "banding" -> ConcordeConfig.noiseBanding = !ConcordeConfig.noiseBanding;
                                    case "jagged" -> ConcordeConfig.jaggedGuard = !ConcordeConfig.jaggedGuard;
                                    case "cse" -> ConcordeConfig.dfCse = !ConcordeConfig.dfCse;
                                    case "baseheight" -> ConcordeConfig.baseHeightCache = !ConcordeConfig.baseHeightCache;
                                    case "biome" -> ConcordeConfig.biomeCache = !ConcordeConfig.biomeCache;
                                    case "surface" -> ConcordeConfig.surfaceCompiler = !ConcordeConfig.surfaceCompiler;
                                    case "placement" -> ConcordeConfig.placementStreams = !ConcordeConfig.placementStreams;
                                    case "ore" -> ConcordeConfig.fastOre = !ConcordeConfig.fastOre;
                                    case "disk" -> ConcordeConfig.diskColumns = !ConcordeConfig.diskColumns;
                                    case "jigsaw" -> ConcordeConfig.fastJigsaw = !ConcordeConfig.fastJigsaw;
                                    case "parallel" -> ConcordeConfig.parallelStages = !ConcordeConfig.parallelStages;
                                    case "directnbt" -> ConcordeConfig.directNbtSerialize = !ConcordeConfig.directNbtSerialize;
                                    case "negread" -> ConcordeConfig.negativeReadCache = !ConcordeConfig.negativeReadCache;
                                    case "fluid" -> ConcordeConfig.fluidSkip = !ConcordeConfig.fluidSkip;
                                    case "poi" -> ConcordeConfig.skipEmptyPoiEntities = !ConcordeConfig.skipEmptyPoiEntities;
                                    case "mobspawn" -> ConcordeConfig.skipPreGenMobSpawns = !ConcordeConfig.skipPreGenMobSpawns;
                                    case "deflate" -> ConcordeConfig.pooledDeflate = !ConcordeConfig.pooledDeflate;
                                    case "cruise" -> ConcordeConfig.cruiseMode = !ConcordeConfig.cruiseMode;
                                    case "zerocarvers" -> ConcordeConfig.turboZeroCarvers = !ConcordeConfig.turboZeroCarvers;
                                    case "stages" -> ConcordeConfig.stageProfiler = !ConcordeConfig.stageProfiler;
                                    default -> null;
                                };
                                if (val == null) {
                                    ctx.getSource().sendFailure(Component.literal(
                                            "all|geosleep|apertures|cavebiomes|banding|jagged|cse|baseheight|biome|surface|placement|ore|disk|jigsaw|parallel|directnbt|negread|fluid|poi|mobspawn|deflate|cruise|zerocarvers|stages"));
                                    return 0;
                                }
                                ConcordeConfig.bumpVersion();
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] " + mod + " -> " + val), true);
                                return 1;
                            })))
            );
        }
    }
}
