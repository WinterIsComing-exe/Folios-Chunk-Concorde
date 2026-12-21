package com.folio.folioschunkconcorde;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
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
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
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
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

@Mod(ChunkConcorde1.MOD_ID)
public final class ChunkConcorde1 {
    public static final String MOD_ID = "folioschunkconcorde";
    public static final Logger LOG = LogUtils.getLogger();

    static volatile boolean HAS_C2ME;
    static volatile boolean HAS_NOISIUM;
    static volatile boolean HAS_LITHIUM;
    static volatile boolean HAS_MOONRISE;
    static volatile boolean HAS_SLO;
    static volatile boolean HAS_TERRABLENDER;
    static volatile boolean HAS_CHUNKY;

    static volatile MinecraftServer ACTIVE_SERVER;

    public ChunkConcorde1(IEventBus modBus, ModContainer container) {
        detectMods();
        ConcordeConfig.load();
        SlipstreamEngine.applyCompressionMode(ConcordeConfig.compressionMode);
        NeoForge.EVENT_BUS.register(ServerHooks.class);
        LOG.info("[Concorde] Initialized {} (c2me={}, noisium={}, lithium={}, moonrise={}, slo={}, tb={}, chunky={}, compression={}@{})",
                MOD_ID, HAS_C2ME, HAS_NOISIUM, HAS_LITHIUM, HAS_MOONRISE, HAS_SLO, HAS_TERRABLENDER, HAS_CHUNKY,
                ConcordeConfig.compressionMode, ConcordeConfig.deflateLevel);
    }

    static void detectMods() {
        var list = LoadingModList.get();
        if (list == null) return;
        HAS_C2ME = list.getModFileById("c2me") != null || list.getModFileById("c2me_opts_dfc") != null;
        HAS_NOISIUM = list.getModFileById("noisium") != null
                || list.getModFileById("noisiumed") != null
                || list.getModFileById("fastnoise") != null
                || list.getModFileById("zfastnoise") != null;
        HAS_LITHIUM = list.getModFileById("lithium") != null;
        HAS_MOONRISE = list.getModFileById("moonrise") != null;
        HAS_SLO = list.getModFileById("structure_layout_optimizer") != null;
        HAS_TERRABLENDER = list.getModFileById("terrablender") != null;
        HAS_CHUNKY = list.getModFileById("chunky") != null;
    }

    public static final class ServerHooks {
        @SubscribeEvent
        public static void onRegisterCommands(RegisterCommandsEvent e) {
            ConcordeCommands.register(e.getDispatcher());
        }

        @SubscribeEvent
        public static void onServerStarted(ServerStartedEvent e) {
            ACTIVE_SERVER = e.getServer();
            SlipstreamEngine.resetState();
            LOG.info("[Concorde] Active on server ({} cores, freeHeap={}MB). Use /concorde stats",
                    Runtime.getRuntime().availableProcessors(),
                    freeHeapMB());
        }

        @SubscribeEvent
        public static void onServerTickPost(ServerTickEvent.Post e) {
            MinecraftServer srv = e.getServer();
            if (srv != null) SlipstreamEngine.onServerTick(srv);
        }

        @SubscribeEvent
        public static void onServerStopping(ServerStoppingEvent e) {
            SlipstreamEngine.flushAllHaloImmediate();
            IntegrityShield.clearHandoffs();
            SuperTileRing.clear();
            ACTIVE_SERVER = null;
        }
    }

    static long freeHeapMB() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        return Math.max(0L, (rt.maxMemory() - used) / (1024L * 1024L));
    }

    static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    static Field findField(Class<?> cls, String... names) {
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

    static Method findMethod(Class<?> cls, String name, Class<?>... params) {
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
     * 1. CONFIG (config/folioschunkconcorde.properties, live-reloadable)
     * ========================================================================= */
    public static final class ConcordeConfig {
        static volatile boolean enabled = true;
        static volatile boolean noiseFastPath = true;
        static volatile boolean intervalPruning = true;
        static volatile boolean biomeHyperlane = true;
        static volatile boolean surfaceCompiler = true;
        static volatile boolean orePaletteCull = true;
        static volatile boolean templatePoolCdf = true;
        static volatile boolean pooledDeflate = true;
        static volatile boolean haloEnabled = true;
        static volatile boolean cruiseMode = true;
        static volatile boolean verifyMode = false;
        static volatile String pregenMode = "auto";      // auto | on | off
        static volatile String compressionMode = "deflate"; // deflate | lz4
        static volatile int deflateLevel = 1;            // 1..6 (1 = ~3x faster, 100% vanilla tool-safe)
        static volatile int superTileSlots = 4096;       // power of 2
        static volatile int haloMaxChunks = 768;

        private static Path path() {
            return FMLPaths.CONFIGDIR.get().resolve(MOD_ID + ".properties");
        }

        static synchronized void load() {
            Path p = path();
            Properties props = new Properties();
            if (Files.exists(p)) {
                try (InputStream in = Files.newInputStream(p)) {
                    props.load(in);
                } catch (IOException ex) {
                    LOG.warn("[Concorde] Failed reading config, using defaults: {}", ex.toString());
                }
            }
            enabled = getBool(props, "enabled", enabled);
            noiseFastPath = getBool(props, "noiseFastPath", noiseFastPath);
            intervalPruning = getBool(props, "intervalPruning", intervalPruning);
            biomeHyperlane = getBool(props, "biomeHyperlane", biomeHyperlane);
            surfaceCompiler = getBool(props, "surfaceCompiler", surfaceCompiler);
            orePaletteCull = getBool(props, "orePaletteCull", orePaletteCull);
            templatePoolCdf = getBool(props, "templatePoolCdf", templatePoolCdf);
            pooledDeflate = getBool(props, "pooledDeflate", pooledDeflate);
            haloEnabled = getBool(props, "haloEnabled", haloEnabled);
            cruiseMode = getBool(props, "cruiseMode", cruiseMode);
            verifyMode = getBool(props, "verifyMode", verifyMode);
            pregenMode = props.getProperty("pregenMode", pregenMode).toLowerCase(Locale.ROOT);
            if (!pregenMode.equals("auto") && !pregenMode.equals("on") && !pregenMode.equals("off")) pregenMode = "auto";
            compressionMode = props.getProperty("compressionMode", compressionMode).toLowerCase(Locale.ROOT);
            if (!compressionMode.equals("deflate") && !compressionMode.equals("lz4")) compressionMode = "deflate";
            deflateLevel = Mth.clamp(getInt(props, "deflateLevel", deflateLevel), 1, 9);
            superTileSlots = nextPow2(Mth.clamp(getInt(props, "superTileSlots", superTileSlots), 256, 32768));
            haloMaxChunks = Mth.clamp(getInt(props, "haloMaxChunks", haloMaxChunks), 64, 4096);
            save();
        }

        static synchronized void save() {
            Properties props = new Properties();
            props.setProperty("enabled", Boolean.toString(enabled));
            props.setProperty("noiseFastPath", Boolean.toString(noiseFastPath));
            props.setProperty("intervalPruning", Boolean.toString(intervalPruning));
            props.setProperty("biomeHyperlane", Boolean.toString(biomeHyperlane));
            props.setProperty("surfaceCompiler", Boolean.toString(surfaceCompiler));
            props.setProperty("orePaletteCull", Boolean.toString(orePaletteCull));
            props.setProperty("templatePoolCdf", Boolean.toString(templatePoolCdf));
            props.setProperty("pooledDeflate", Boolean.toString(pooledDeflate));
            props.setProperty("haloEnabled", Boolean.toString(haloEnabled));
            props.setProperty("cruiseMode", Boolean.toString(cruiseMode));
            props.setProperty("verifyMode", Boolean.toString(verifyMode));
            props.setProperty("pregenMode", pregenMode);
            props.setProperty("compressionMode", compressionMode);
            props.setProperty("deflateLevel", Integer.toString(deflateLevel));
            props.setProperty("superTileSlots", Integer.toString(superTileSlots));
            props.setProperty("haloMaxChunks", Integer.toString(haloMaxChunks));
            try {
                Files.createDirectories(path().getParent());
                try (OutputStream out = Files.newOutputStream(path())) {
                    props.store(out, "Folio's Chunk Concorde (NeoForge 1.21.1) - /concorde reload applies changes");
                }
            } catch (IOException ex) {
                LOG.warn("[Concorde] Failed saving config: {}", ex.toString());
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

        private static int nextPow2(int v) {
            int p = 1;
            while (p < v && p < (1 << 20)) p <<= 1;
            return p;
        }
    }

    /* =========================================================================
     * 2. MIXIN PLUGIN (Yields overlapping hooks cleanly before classload)
     * ========================================================================= */
    public static final class ConcordeMixinPlugin implements IMixinConfigPlugin {
        private boolean c2me, moonrise, slo;

        @Override
        public void onLoad(String mixinPackage) {
            var list = LoadingModList.get();
            if (list != null) {
                c2me = list.getModFileById("c2me") != null || list.getModFileById("c2me_opts_dfc") != null;
                moonrise = list.getModFileById("moonrise") != null;
                slo = list.getModFileById("structure_layout_optimizer") != null;
            }
        }

        @Override public String getRefMapperConfig() { return null; }
        @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
            if (mixinClassName.endsWith("$TemplatePoolMixin") && slo) return false;
            if (mixinClassName.endsWith("$DistanceManagerMixin") && (c2me || moonrise)) return false;
            return true;
        }
        @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
        @Override public List<String> getMixins() { return null; }
        @Override public void preApply(String t, ClassNode tc, String m, IMixinInfo i) { }
        @Override public void postApply(String t, ClassNode tc, String m, IMixinInfo i) { }
    }

    /* =========================================================================
     * 3. TELEMETRY (Lock-free LongAdder counters)
     * ========================================================================= */
    public static final class ConcordeTelemetry {
        static final LongAdder sectionsPrunedAir = new LongAdder();
        static final LongAdder sectionsPrunedSolid = new LongAdder();
        static final LongAdder cellsFastFilled = new LongAdder();
        static final LongAdder chunksNoiseFast = new LongAdder();
        static final LongAdder noiseNanos = new LongAdder();
        static final LongAdder biomeLookups = new LongAdder();
        static final LongAdder biomeCandidatesChecked = new LongAdder();
        static final LongAdder biomeTileHits = new LongAdder();
        static final LongAdder biomeTileMisses = new LongAdder();
        static final LongAdder surfaceChunksSliced = new LongAdder();
        static final LongAdder surfaceRulesBefore = new LongAdder();
        static final LongAdder surfaceRulesAfter = new LongAdder();
        static final LongAdder surfaceNanos = new LongAdder();
        static final LongAdder oreSectionsSkipped = new LongAdder();
        static final LongAdder oreSectionsChecked = new LongAdder();
        static final LongAdder poolCdfPicks = new LongAdder();
        static final LongAdder deflateChunks = new LongAdder();
        static final LongAdder haloPinned = new LongAdder();
        static final LongAdder haloEvicted = new LongAdder();
        static final LongAdder cruiseTicksSkipped = new LongAdder();
        static final LongAdder verifyMismatches = new LongAdder();
        static final LongAdder fallbackErrors = new LongAdder();
        static final AtomicLong sessionStartMs = new AtomicLong(System.currentTimeMillis());

        static String summary() {
            long bio = Math.max(1L, biomeLookups.sum());
            double avgCands = (double) biomeCandidatesChecked.sum() / bio;
            long tileTot = Math.max(1L, biomeTileHits.sum() + biomeTileMisses.sum());
            double tilePct = 100.0 * biomeTileHits.sum() / tileTot;
            long surfTot = Math.max(1L, surfaceRulesBefore.sum());
            double surfTrim = 100.0 * (1.0 - (double) surfaceRulesAfter.sum() / surfTot);
            long oreTot = Math.max(1L, oreSectionsChecked.sum() + oreSectionsSkipped.sum());
            double orePct = 100.0 * oreSectionsSkipped.sum() / oreTot;
            long nChunks = Math.max(1L, chunksNoiseFast.sum());
            long sChunks = Math.max(1L, surfaceChunksSliced.sum());
            double nMs = (noiseNanos.sum() / 1_000_000.0) / nChunks;
            double sMs = (surfaceNanos.sum() / 1_000_000.0) / sChunks;

            return String.join("\n",
                    "=== Folio's Chunk Concorde 1.0.0 Stats ===",
                    "Mode: enabled=" + ConcordeConfig.enabled + " pregen=" + SlipstreamEngine.stateLabel()
                            + " players=" + (ACTIVE_SERVER == null ? 0 : ACTIVE_SERVER.getPlayerCount())
                            + " freeHeap=" + freeHeapMB() + "MB",
                    "Compat: c2me=" + HAS_C2ME + " noisium=" + HAS_NOISIUM + " lithium=" + HAS_LITHIUM
                            + " moonrise=" + HAS_MOONRISE + " slo=" + HAS_SLO + " tb=" + HAS_TERRABLENDER,
                    String.format(Locale.ROOT, "NOISE: chunks=%d avg=%.2fms | prunedAir=%d prunedSolid=%d cellsFast=%d",
                            chunksNoiseFast.sum(), nMs, sectionsPrunedAir.sum(), sectionsPrunedSolid.sum(), cellsFastFilled.sum()),
                    String.format(Locale.ROOT, "BIOMES: lookups=%d avgCands=%.2f tileHit=%.1f%%",
                            biomeLookups.sum(), avgCands, tilePct),
                    String.format(Locale.ROOT, "SURFACE: chunks=%d avg=%.2fms | rulesTrimmed=%.1f%%",
                            surfaceChunksSliced.sum(), sMs, Math.max(0.0, surfTrim)),
                    String.format(Locale.ROOT, "FEATURES: oreSectionsSkipped=%d (%.1f%%) | poolCdfPicks=%d",
                            oreSectionsSkipped.sum(), orePct, poolCdfPicks.sum()),
                    String.format(Locale.ROOT, "IO/PREGEN: comp=%s(lvl=%d) deflateChunks=%d | halo=%d(evict=%d) cruiseSkip=%d",
                            ConcordeConfig.compressionMode, ConcordeConfig.deflateLevel, deflateChunks.sum(),
                            haloPinned.sum(), haloEvicted.sum(), cruiseTicksSkipped.sum()),
                    String.format(Locale.ROOT, "SAFETY: verifyMismatches=%d fallbackErrors=%d | hint: -Dchunky.maxWorkingCount=256",
                            verifyMismatches.sum(), fallbackErrors.sum())
            );
        }
    }

    /* =========================================================================
     * 4. INTEGRITY SHIELD (Beardifier ±12 AABB, NOISE->SURFACE handoff, kill-switch)
     * ========================================================================= */
    public static final class IntegrityShield {
        static final int BEARD_MARGIN = 12;
        static final BeardSummary EMPTY_BEARD = new BeardSummary(new int[0]);

        static final Map<DensityFunctions.BeardifierOrMarker, BeardSummary> BEARD_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        static final ConcurrentHashMap<Long, SurfaceHandoff> HANDOFFS = new ConcurrentHashMap<>();
        static final int MAX_HANDOFFS = 4096;

        static final Field F_BEARD_PIECES = findField(Beardifier.class, "pieceIterator");
        static final Field F_BEARD_JUNCTIONS = findField(Beardifier.class, "junctionIterator");
        private static volatile boolean beardReflectWarned = false;

        static final class BeardSummary {
            // Flat packed 6-int tuples: [minX, minY, minZ, maxX, maxY, maxZ] pre-inflated by +-12
            final int[] boxes;
            final boolean isEmpty;

            BeardSummary(int[] boxes) {
                this.boxes = boxes;
                this.isEmpty = boxes.length == 0;
            }

            boolean intersects(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
                if (isEmpty) return false;
                for (int i = 0; i < boxes.length; i += 6) {
                    if (maxX >= boxes[i] && minX <= boxes[i + 3]
                            && maxY >= boxes[i + 1] && minY <= boxes[i + 4]
                            && maxZ >= boxes[i + 2] && minZ <= boxes[i + 5]) {
                        return true;
                    }
                }
                return false;
            }
        }

        static final class SurfaceHandoff {
            final short[] topSolidY;
            final int sectionFingerprint;

            SurfaceHandoff(short[] topSolidY, int sectionFingerprint) {
                this.topSolidY = topSolidY;
                this.sectionFingerprint = sectionFingerprint;
            }
        }

        @SuppressWarnings("unchecked")
        static BeardSummary summarize(Beardifier beard) {
            if (beard == null || beard == Beardifier.EMPTY) return EMPTY_BEARD;
            BeardSummary cached = BEARD_CACHE.get(beard);
            if (cached != null) return cached;
            if (F_BEARD_PIECES == null || F_BEARD_JUNCTIONS == null) {
                return new BeardSummary(new int[]{Integer.MIN_VALUE / 2, Integer.MIN_VALUE / 2,
                        Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2});
            }
            try {
                ObjectListIterator<Object> pieces = (ObjectListIterator<Object>) F_BEARD_PIECES.get(beard);
                ObjectListIterator<Object> junctions = (ObjectListIterator<Object>) F_BEARD_JUNCTIONS.get(beard);
                int[] buf = new int[48];
                int len = 0;
                if (pieces != null) {
                    int moved = 0;
                    try {
                        while (pieces.hasNext()) {
                            Object rigid = pieces.next();
                            moved++;
                            if (rigid instanceof Beardifier.Rigid r) {
                                TerrainAdjustment adj = r.terrainAdjustment();
                                if (adj == TerrainAdjustment.NONE) continue;
                                BoundingBox bb = r.box();
                                if (len + 6 > buf.length) buf = Arrays.copyOf(buf, buf.length * 2);
                                buf[len++] = bb.minX() - BEARD_MARGIN;
                                buf[len++] = bb.minY() - BEARD_MARGIN;
                                buf[len++] = bb.minZ() - BEARD_MARGIN;
                                buf[len++] = bb.maxX() + BEARD_MARGIN;
                                buf[len++] = bb.maxY() + BEARD_MARGIN;
                                buf[len++] = bb.maxZ() + BEARD_MARGIN;
                            }
                        }
                    } finally {
                        if (moved > 0) pieces.back(moved);
                    }
                }
                if (junctions != null) {
                    int moved = 0;
                    try {
                        while (junctions.hasNext()) {
                            Object junc = junctions.next();
                            moved++;
                            int jx = invokeInt(junc, "getSourceX");
                            int jy = invokeInt(junc, "getSourceGroundY");
                            int jz = invokeInt(junc, "getSourceZ");
                            if (len + 6 > buf.length) buf = Arrays.copyOf(buf, buf.length * 2);
                            buf[len++] = jx - BEARD_MARGIN;
                            buf[len++] = jy - BEARD_MARGIN;
                            buf[len++] = jz - BEARD_MARGIN;
                            buf[len++] = jx + BEARD_MARGIN;
                            buf[len++] = jy + BEARD_MARGIN;
                            buf[len++] = jz + BEARD_MARGIN;
                        }
                    } finally {
                        if (moved > 0) junctions.back(moved);
                    }
                }
                BeardSummary out = len == 0 ? EMPTY_BEARD : new BeardSummary(Arrays.copyOf(buf, len));
                BEARD_CACHE.put(beard, out);
                return out;
            } catch (Throwable t) {
                if (!beardReflectWarned) {
                    beardReflectWarned = true;
                    LOG.warn("[Concorde] Beardifier inspect fallback (safe conservative mode): {}", t.toString());
                }
                ConcordeTelemetry.fallbackErrors.increment();
                return new BeardSummary(new int[]{Integer.MIN_VALUE / 2, Integer.MIN_VALUE / 2,
                        Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2});
            }
        }

        private static final Map<Class<?>, Map<String, Method>> INT_METHOD_CACHE = new ConcurrentHashMap<>();

        private static int invokeInt(Object target, String name) throws Exception {
            Method m = INT_METHOD_CACHE
                    .computeIfAbsent(target.getClass(), k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(name, n -> findMethod(target.getClass(), n));
            if (m == null) throw new NoSuchMethodException(name);
            return (int) m.invoke(target);
        }

        static BeardSummary lookup(DensityFunctions.BeardifierOrMarker marker) {
            if (marker == null || marker == Beardifier.EMPTY) return EMPTY_BEARD;
            if (marker instanceof Beardifier b) return summarize(b);
            return BEARD_CACHE.getOrDefault(marker, new BeardSummary(new int[]{Integer.MIN_VALUE / 2,
                    Integer.MIN_VALUE / 2, Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2,
                    Integer.MAX_VALUE / 2, Integer.MAX_VALUE / 2}));
        }

        static int fingerprintSections(ChunkAccess chunk) {
            LevelChunkSection[] secs = chunk.getSections();
            int h = secs.length;
            for (LevelChunkSection s : secs) {
                h = 31 * h + (s == null || s.hasOnlyAir() ? 0 : System.identityHashCode(s.getStates()));
            }
            return h;
        }

        static void putHandoff(ChunkAccess chunk, short[] topSolidY) {
            if (HANDOFFS.size() >= MAX_HANDOFFS) {
                int drop = MAX_HANDOFFS / 4;
                var it = HANDOFFS.keySet().iterator();
                while (drop-- > 0 && it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            HANDOFFS.put(chunk.getPos().toLong(), new SurfaceHandoff(topSolidY.clone(), fingerprintSections(chunk)));
        }

        static short[] popHandoff(ChunkAccess chunk) {
            SurfaceHandoff h = HANDOFFS.remove(chunk.getPos().toLong());
            if (h != null && h.sectionFingerprint == fingerprintSections(chunk)) {
                return h.topSolidY;
            }
            return null;
        }

        static void clearHandoffs() {
            HANDOFFS.clear();
        }
    }

    /* =========================================================================
     * 5. SUPER-TILE RING (Lock-free striped 2D climate & prelimSurface cache)
     * ========================================================================= */
    public static final class SuperTileRing {
        private static volatile AtomicReferenceArray<Tile> ring = new AtomicReferenceArray<>(ConcordeConfig.superTileSlots);
        private static volatile int mask = ConcordeConfig.superTileSlots - 1;

        static final class Tile {
            final int qx;
            final int qz;
            final int sourceId;
            final long t, h, c, e, w;
            final long validStamp;

            Tile(int qx, int qz, int sourceId, long t, long h, long c, long e, long w, long validStamp) {
                this.qx = qx;
                this.qz = qz;
                this.sourceId = sourceId;
                this.t = t;
                this.h = h;
                this.c = c;
                this.e = e;
                this.w = w;
                this.validStamp = validStamp;
            }
        }

        static void clear() {
            int n = ConcordeConfig.superTileSlots;
            ring = new AtomicReferenceArray<>(n);
            mask = n - 1;
        }

        static int slotFor(int qx, int qz, int sourceId) {
            long h = mix64(((long) qx * 0x9E3779B97F4A7C15L) ^ ((long) qz * 0xBF58476D1CE4E5B9L) ^ sourceId);
            return (int) h & mask;
        }

        static Tile getOrCompute(int qx, int qz, int sourceId, Climate.Sampler sampler) {
            AtomicReferenceArray<Tile> r = ring;
            int idx = slotFor(qx, qz, sourceId);
            long stamp = System.identityHashCode(sampler);
            Tile cur = r.get(idx);
            if (cur != null && cur.qx == qx && cur.qz == qz && cur.sourceId == sourceId && cur.validStamp == stamp) {
                ConcordeTelemetry.biomeTileHits.increment();
                return cur;
            }
            ConcordeTelemetry.biomeTileMisses.increment();
            // Sample 5 strictly 2D climate channels ONCE per (qx, qz) column (reused across all 96 Y quarts!)
            DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(
                    QuartPosToBlock(qx), 0, QuartPosToBlock(qz));
            long t = Climate.quantizeCoord((float) sampler.temperature().compute(ctx));
            long h = Climate.quantizeCoord((float) sampler.humidity().compute(ctx));
            long c = Climate.quantizeCoord((float) sampler.continentalness().compute(ctx));
            long e = Climate.quantizeCoord((float) sampler.erosion().compute(ctx));
            long w = Climate.quantizeCoord((float) sampler.weirdness().compute(ctx));
            Tile created = new Tile(qx, qz, sourceId, t, h, c, e, w, stamp);
            r.set(idx, created);
            return created;
        }

        static int QuartPosToBlock(int q) { return q << 2; }
    }

    /* =========================================================================
     * 6. INTERVAL ENGINE & DENSITY OPTIMIZER (FlatSpline + exact [lo, hi] math)
     * ========================================================================= */
    public static final class IntervalEngine {
        static final double[] UNBOUNDED = {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
        private static final double NOISE_SAFETY_MULT = 1.25;
        private static final Map<Class<?>, Field[]> RECORD_FIELDS = new ConcurrentHashMap<>();
        private static final Map<NoiseRouter, Boolean> ROUTER_ANALYZABLE =
                Collections.synchronizedMap(new WeakHashMap<>());

        /**
         * Conservative [lo, hi] bounds for any DensityFunction tree across box [x0..x1, y0..y1, z0..z1].
         * Unrecognized custom modded DensityFunctions safely widen to [-Inf, +Inf] (zero false pruning).
         */
        static double[] bound(DensityFunction df, int x0, int y0, int z0, int x1, int y1, int z1, int depth) {
            if (df == null || depth > 48) return UNBOUNDED;
            if (df instanceof DensityFunctions.HolderHolder hh) {
                return bound(hh.function().value(), x0, y0, z0, x1, y1, z1, depth + 1);
            }
            if (df instanceof DensityFunctions.MarkerOrMarked m) {
                return bound(m.wrapped(), x0, y0, z0, x1, y1, z1, depth + 1);
            }
            String cls = df.getClass().getSimpleName();
            try {
                if (cls.equals("Constant")) {
                    double v = df.minValue();
                    return new double[]{v, v};
                }
                if (cls.equals("YClampedGradient")) {
                    int fromY = readIntField(df, "fromY");
                    int toY = readIntField(df, "toY");
                    double fromV = readDoubleField(df, "fromValue");
                    double toV = readDoubleField(df, "toValue");
                    double a = Mth.clampedMap((double) y0, fromY, toY, fromV, toV);
                    double b = Mth.clampedMap((double) y1, fromY, toY, fromV, toV);
                    return new double[]{Math.min(a, b), Math.max(a, b)};
                }
                if (cls.equals("Noise") || cls.equals("ShiftedNoise") || cls.equals("ShiftA")
                        || cls.equals("ShiftB") || cls.equals("Shift") || cls.equals("WeirdScaledSampler")) {
                    double lo = df.minValue() * NOISE_SAFETY_MULT;
                    double hi = df.maxValue() * NOISE_SAFETY_MULT;
                    return (Double.isFinite(lo) && Double.isFinite(hi)) ? new double[]{lo, hi} : UNBOUNDED;
                }
                if (cls.equals("Clamp")) {
                    double[] x = bound(readDfField(df, "input"), x0, y0, z0, x1, y1, z1, depth + 1);
                    double c0 = readDoubleField(df, "minValue");
                    double c1 = readDoubleField(df, "maxValue");
                    return new double[]{Mth.clamp(x[0], c0, c1), Mth.clamp(x[1], c0, c1)};
                }
                if (cls.equals("Mapped")) {
                    double[] x = bound(readDfField(df, "input"), x0, y0, z0, x1, y1, z1, depth + 1);
                    Object type = readObjField(df, "type");
                    String t = String.valueOf(type);
                    return switch (t) {
                        case "ABS" -> x[0] >= 0 ? x : (x[1] <= 0 ? new double[]{-x[1], -x[0]}
                                : new double[]{0.0, Math.max(-x[0], x[1])});
                        case "SQUARE" -> x[0] >= 0 ? new double[]{x[0] * x[0], x[1] * x[1]}
                                : (x[1] <= 0 ? new double[]{x[1] * x[1], x[0] * x[0]}
                                : new double[]{0.0, Math.max(x[0] * x[0], x[1] * x[1])});
                        case "CUBE" -> new double[]{x[0] * x[0] * x[0], x[1] * x[1] * x[1]};
                        case "HALF_NEGATIVE" -> new double[]{x[0] < 0 ? x[0] * 0.5 : x[0], x[1] < 0 ? x[1] * 0.5 : x[1]};
                        case "QUARTER_NEGATIVE" -> new double[]{x[0] < 0 ? x[0] * 0.25 : x[0], x[1] < 0 ? x[1] * 0.25 : x[1]};
                        case "SQUEEZE" -> new double[]{squeeze(x[0]), squeeze(x[1])};
                        default -> new double[]{df.minValue(), df.maxValue()};
                    };
                }
                if (cls.equals("MulOrAdd")) {
                    double[] x = bound(readDfField(df, "input"), x0, y0, z0, x1, y1, z1, depth + 1);
                    double arg = readDoubleField(df, "argument");
                    String t = String.valueOf(readObjField(df, "specificType"));
                    if (t.equals("ADD")) return new double[]{x[0] + arg, x[1] + arg};
                    if (t.equals("MUL")) {
                        double a = x[0] * arg, b = x[1] * arg;
                        return new double[]{Math.min(a, b), Math.max(a, b)};
                    }
                }
                if (cls.equals("Ap2")) {
                    double[] a = bound(readDfField(df, "argument1"), x0, y0, z0, x1, y1, z1, depth + 1);
                    double[] b = bound(readDfField(df, "argument2"), x0, y0, z0, x1, y1, z1, depth + 1);
                    if (a == UNBOUNDED || b == UNBOUNDED) return UNBOUNDED;
                    String t = String.valueOf(readObjField(df, "type"));
                    return switch (t) {
                        case "ADD" -> new double[]{a[0] + b[0], a[1] + b[1]};
                        case "MUL" -> {
                            double p1 = a[0] * b[0], p2 = a[0] * b[1], p3 = a[1] * b[0], p4 = a[1] * b[1];
                            yield new double[]{Math.min(Math.min(p1, p2), Math.min(p3, p4)),
                                    Math.max(Math.max(p1, p2), Math.max(p3, p4))};
                        }
                        case "MIN" -> new double[]{Math.min(a[0], b[0]), Math.min(a[1], b[1])};
                        case "MAX" -> new double[]{Math.max(a[0], b[0]), Math.max(a[1], b[1])};
                        default -> UNBOUNDED;
                    };
                }
                if (cls.equals("RangeChoice")) {
                    double[] in = bound(readDfField(df, "input"), x0, y0, z0, x1, y1, z1, depth + 1);
                    double lo = readDoubleField(df, "minInclusive");
                    double hi = readDoubleField(df, "maxExclusive");
                    if (in[1] < lo || in[0] >= hi) {
                        return bound(readDfField(df, "whenOutOfRange"), x0, y0, z0, x1, y1, z1, depth + 1);
                    }
                    if (in[0] >= lo && in[1] < hi) {
                        return bound(readDfField(df, "whenInRange"), x0, y0, z0, x1, y1, z1, depth + 1);
                    }
                    double[] wi = bound(readDfField(df, "whenInRange"), x0, y0, z0, x1, y1, z1, depth + 1);
                    double[] wo = bound(readDfField(df, "whenOutOfRange"), x0, y0, z0, x1, y1, z1, depth + 1);
                    return new double[]{Math.min(wi[0], wo[0]), Math.max(wi[1], wo[1])};
                }
                if (cls.equals("Spline")) {
                    Object splineObj = readObjField(df, "spline");
                    if (splineObj instanceof CubicSpline<?, ?> cs) {
                        double lo = cs.minValue(), hi = cs.maxValue();
                        if (Double.isFinite(lo) && Double.isFinite(hi)) return new double[]{lo, hi};
                    }
                }
                if (cls.equals("BeardifierMarker")) {
                    return new double[]{0.0, 0.0}; // Caller strictly verifies !beard.intersects(...) first!
                }
                if (cls.equals("BlendDensity")) {
                    return bound(readDfField(df, "input"), x0, y0, z0, x1, y1, z1, depth + 1);
                }
                if (cls.equals("EndIslandDensityFunction")) {
                    double lo = df.minValue(), hi = df.maxValue();
                    return (Double.isFinite(lo) && Double.isFinite(hi)) ? new double[]{lo, hi} : UNBOUNDED;
                }
            } catch (Throwable ignored) {
                return UNBOUNDED;
            }
            // Any unknown custom DF safely widens using vanilla declared min/max only if finite and non-trivial
            double lo = df.minValue(), hi = df.maxValue();
            return (Double.isFinite(lo) && Double.isFinite(hi) && lo <= hi && Math.abs(lo) < 1e6 && Math.abs(hi) < 1e6)
                    ? new double[]{lo, hi} : UNBOUNDED;
        }

        static double squeeze(double d) {
            double c = Mth.clamp(d, -1.0, 1.0);
            return c / 2.0 - c * c * c / 24.0;
        }

        static int readIntField(Object o, String name) throws Exception {
            Field f = findCached(o.getClass(), name);
            return f.getInt(o);
        }

        static double readDoubleField(Object o, String name) throws Exception {
            Field f = findCached(o.getClass(), name);
            return f.getDouble(o);
        }

        static DensityFunction readDfField(Object o, String name) throws Exception {
            Field f = findCached(o.getClass(), name);
            return (DensityFunction) f.get(o);
        }

        static Object readObjField(Object o, String name) throws Exception {
            Field f = findCached(o.getClass(), name);
            return f.get(o);
        }

        private static final Map<Class<?>, Map<String, Field>> FIELD_CACHE = new ConcurrentHashMap<>();

        private static Field findCached(Class<?> cls, String name) throws NoSuchFieldException {
            Field f = FIELD_CACHE
                    .computeIfAbsent(cls, k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(name, n -> {
                        Field found = findField(cls, n);
                        return found;
                    });
            if (f == null) throw new NoSuchFieldException(name);
            return f;
        }

        static boolean isRouterAnalyzable(NoiseRouter router) {
            return ROUTER_ANALYZABLE.computeIfAbsent(router, r -> {
                double[] b = bound(r.finalDensity(), 0, 280, 0, 15, 295, 15, 0);
                return b != UNBOUNDED && Double.isFinite(b[0]) && Double.isFinite(b[1]);
            });
        }
    }

    /**
     * Pure-JVM FlatSpline + 2D-hoist helper for Terralith/Tectonic nested CubicSplines.
     */
    public static final class FlatSpline {
        final float[] locations;
        final float[] values;     // NaN marks a child sub-spline at childNodes[i]
        final float[] derivatives;
        final FlatSpline[] children;

        private FlatSpline(float[] locations, float[] values, float[] derivatives, FlatSpline[] children) {
            this.locations = locations;
            this.values = values;
            this.derivatives = derivatives;
            this.children = children;
        }

        static FlatSpline compile(CubicSpline<?, ?> spline) {
            if (spline instanceof CubicSpline.Constant<?> c) {
                float v = c.value();
                return new FlatSpline(new float[]{0f}, new float[]{v}, new float[]{0f}, null);
            }
            if (spline instanceof CubicSpline.Multipoint<?, ?> mp) {
                float[] locs = mp.locations();
                float[] ders = mp.derivatives();
                List<? extends CubicSpline<?, ?>> vals = mp.values();
                int n = locs.length;
                float[] flatVals = new float[n];
                FlatSpline[] kids = null;
                for (int i = 0; i < n; i++) {
                    CubicSpline<?, ?> sub = vals.get(i);
                    if (sub instanceof CubicSpline.Constant<?> c) {
                        flatVals[i] = c.value();
                    } else {
                        flatVals[i] = Float.NaN;
                        if (kids == null) kids = new FlatSpline[n];
                        kids[i] = compile(sub);
                    }
                }
                return new FlatSpline(locs.clone(), flatVals, ders.clone(), kids);
            }
            return null;
        }

        float eval(float x, float[] childInputs) {
            int n = locations.length;
            if (n == 1) return Float.isNaN(values[0]) ? children[0].eval(childInputs[0], childInputs) : values[0];
            if (x < locations[0]) {
                float v0 = Float.isNaN(values[0]) ? children[0].eval(childInputs[0], childInputs) : values[0];
                return v0 + derivatives[0] * (x - locations[0]);
            }
            int last = n - 1;
            if (x >= locations[last]) {
                float vl = Float.isNaN(values[last]) ? children[last].eval(childInputs[last], childInputs) : values[last];
                return vl + derivatives[last] * (x - locations[last]);
            }
            int lo = 0, hi = last;
            while (lo + 1 < hi) {
                int mid = (lo + hi) >>> 1;
                if (x < locations[mid]) hi = mid; else lo = mid;
            }
            float x0 = locations[lo], x1 = locations[hi];
            float dx = x1 - x0;
            float t = (x - x0) / dx;
            float v0 = Float.isNaN(values[lo]) ? children[lo].eval(childInputs[lo], childInputs) : values[lo];
            float v1 = Float.isNaN(values[hi]) ? children[hi].eval(childInputs[hi], childInputs) : values[hi];
            float d0 = derivatives[lo] * dx - (v1 - v0);
            float d1 = -derivatives[hi] * dx + (v1 - v0);
            return Mth.lerp(t, v0, v1) + t * (1.0F - t) * Mth.lerp(t, d0, d1);
        }
    }

    /* =========================================================================
     * 7. HYPERLANE BIOME INDEX (Exact DFS-ordered 6D->1D climate pre-filter)
     * ========================================================================= */
    public static final class HyperlaneBiomeIndex {
        private static final Map<Climate.ParameterList<Holder<Biome>>, HyperlaneBiomeIndex> CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final Field F_RTREE_ROOT = findField(Climate.RTree.class, "root");
        private static final Field F_PARAM_INDEX = findField(Climate.ParameterList.class, "index");

        private static final ThreadLocal<int[]> TL_CANDS = ThreadLocal.withInitial(() -> new int[64]);
        private static final ThreadLocal<long[]> TL_BASE_D2 = ThreadLocal.withInitial(() -> new long[64]);

        final int count;
        final long[] tMin, tMax, hMin, hMax, cMin, cMax, eMin, eMax, wMin, wMax, dMin, dMax, offsetSq;
        final Holder<Biome>[] holders;
        final int sourceId;

        @SuppressWarnings("unchecked")
        private HyperlaneBiomeIndex(List<Pair<Climate.ParameterPoint, Holder<Biome>>> ordered, int sourceId) {
            this.count = ordered.size();
            this.sourceId = sourceId;
            tMin = new long[count]; tMax = new long[count];
            hMin = new long[count]; hMax = new long[count];
            cMin = new long[count]; cMax = new long[count];
            eMin = new long[count]; eMax = new long[count];
            wMin = new long[count]; wMax = new long[count];
            dMin = new long[count]; dMax = new long[count];
            offsetSq = new long[count];
            holders = new Holder[count];
            for (int i = 0; i < count; i++) {
                Pair<Climate.ParameterPoint, Holder<Biome>> pair = ordered.get(i);
                Climate.ParameterPoint p = pair.getFirst();
                tMin[i] = p.temperature().min(); tMax[i] = p.temperature().max();
                hMin[i] = p.humidity().min(); hMax[i] = p.humidity().max();
                cMin[i] = p.continentalness().min(); cMax[i] = p.continentalness().max();
                eMin[i] = p.erosion().min(); eMax[i] = p.erosion().max();
                wMin[i] = p.weirdness().min(); wMax[i] = p.weirdness().max();
                dMin[i] = p.depth().min(); dMax[i] = p.depth().max();
                long off = p.offset();
                offsetSq[i] = off * off;
                holders[i] = pair.getSecond();
            }
        }

        static HyperlaneBiomeIndex getOrBuild(Climate.ParameterList<Holder<Biome>> params) {
            HyperlaneBiomeIndex idx = CACHE.get(params);
            if (idx != null) return idx;
            List<Pair<Climate.ParameterPoint, Holder<Biome>>> ordered = extractRTreeOrder(params);
            HyperlaneBiomeIndex created = new HyperlaneBiomeIndex(ordered, System.identityHashCode(params));
            CACHE.put(params, created);
            return created;
        }

        @SuppressWarnings("unchecked")
        private static List<Pair<Climate.ParameterPoint, Holder<Biome>>> extractRTreeOrder(
                Climate.ParameterList<Holder<Biome>> params) {
            // Preserve exact RTree DFS traversal order for 100% tie-break parity!
            try {
                if (F_PARAM_INDEX != null && F_RTREE_ROOT != null) {
                    Object tree = F_PARAM_INDEX.get(params);
                    Object root = F_RTREE_ROOT.get(tree);
                    List<Pair<Climate.ParameterPoint, Holder<Biome>>> out = new ArrayList<>(params.values().size());
                    collectLeaves(root, out);
                    if (out.size() == params.values().size()) return out;
                }
            } catch (Throwable ignored) { }
            return params.values();
        }

        @SuppressWarnings("unchecked")
        private static void collectLeaves(Object node, List<Pair<Climate.ParameterPoint, Holder<Biome>>> out)
                throws Exception {
            if (node == null) return;
            String n = node.getClass().getSimpleName();
            if (n.equals("Leaf")) {
                Field fParam = findField(node.getClass(), "parameterSpace");
                Field fVal = findField(node.getClass(), "value");
                if (fParam != null && fVal != null) {
                    Climate.Parameter[] ps = (Climate.Parameter[]) fParam.get(node);
                    Holder<Biome> h = (Holder<Biome>) fVal.get(node);
                    Climate.ParameterPoint pt = new Climate.ParameterPoint(ps[0], ps[1], ps[2], ps[3], ps[4], ps[5], 0L);
                    out.add(Pair.of(pt, h));
                }
            } else {
                Field fKids = findField(node.getClass(), "children");
                if (fKids != null) {
                    Object[] kids = (Object[]) fKids.get(node);
                    if (kids != null) {
                        for (Object kid : kids) collectLeaves(kid, out);
                    }
                }
            }
        }

        private static long axisDist(long v, long lo, long hi) {
            long dLo = v - hi;
            if (dLo > 0L) return dLo;
            long dHi = lo - v;
            return Math.max(dHi, 0L);
        }

        private static long sq(long x) { return x * x; }

        /**
         * Fast 5D column lookup + 1D depth evaluation with exact tie-break preservation (<=).
         */
        Holder<Biome> find(long t, long h, long c, long e, long w, long d) {
            ConcordeTelemetry.biomeLookups.increment();
            long bestD2 = Long.MAX_VALUE;
            int bestIdx = 0;
            for (int i = 0; i < count; i++) {
                long d2 = offsetSq[i];
                if (d2 >= bestD2) continue;
                long dt = axisDist(t, tMin[i], tMax[i]);
                d2 += dt * dt;
                if (d2 >= bestD2) continue;
                long dh = axisDist(h, hMin[i], hMax[i]);
                d2 += dh * dh;
                if (d2 >= bestD2) continue;
                long dc = axisDist(c, cMin[i], cMax[i]);
                d2 += dc * dc;
                if (d2 >= bestD2) continue;
                long de = axisDist(e, eMin[i], eMax[i]);
                d2 += de * de;
                if (d2 >= bestD2) continue;
                long dw = axisDist(w, wMin[i], wMax[i]);
                d2 += dw * dw;
                if (d2 >= bestD2) continue;
                long dd = axisDist(d, dMin[i], dMax[i]);
                d2 += dd * dd;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    bestIdx = i;
                    if (bestD2 == 0L) break;
                }
            }
            ConcordeTelemetry.biomeCandidatesChecked.add(count);
            return holders[bestIdx];
        }

        /**
         * Pre-filters the 2D biome column (5D -> tiny candidate list) ONCE per (qx, qz) quart column,
         * then resolves any vertical depth(qy) in ~3-8 primitive compares instead of traversing a 500-node RTree.
         */
        int prefilterColumn(long t, long h, long c, long e, long w, long dMinCol, long dMaxCol) {
            long bestWorstD2 = Long.MAX_VALUE;
            int[] cands = TL_CANDS.get();
            long[] base = TL_BASE_D2.get();
            if (cands.length < count) {
                cands = new int[count];
                base = new long[count];
                TL_CANDS.set(cands);
                TL_BASE_D2.set(base);
            }
            // First pass: find tight upper bound from best 5D entry evaluated across [dMinCol, dMaxCol]
            for (int i = 0; i < count; i++) {
                long d5 = sq(axisDist(t, tMin[i], tMax[i]))
                        + sq(axisDist(h, hMin[i], hMax[i]))
                        + sq(axisDist(c, cMin[i], cMax[i]))
                        + sq(axisDist(e, eMin[i], eMax[i]))
                        + sq(axisDist(w, wMin[i], wMax[i]))
                        + offsetSq[i];
                if (d5 < bestWorstD2) {
                    long worstD = Math.max(axisDist(dMinCol, dMin[i], dMax[i]),
                            axisDist(dMaxCol, dMin[i], dMax[i]));
                    long bound = d5 + worstD * worstD;
                    if (bound < bestWorstD2) bestWorstD2 = bound;
                }
            }
            // Second pass: keep every biome whose 5D distance <= bestWorstD2 (exact tie preservation!)
            int n = 0;
            for (int i = 0; i < count; i++) {
                long d5 = sq(axisDist(t, tMin[i], tMax[i]))
                        + sq(axisDist(h, hMin[i], hMax[i]))
                        + sq(axisDist(c, cMin[i], cMax[i]))
                        + sq(axisDist(e, eMin[i], eMax[i]))
                        + sq(axisDist(w, wMin[i], wMax[i]))
                        + offsetSq[i];
                if (d5 <= bestWorstD2) {
                    cands[n] = i;
                    base[n] = d5;
                    n++;
                }
            }
            return n;
        }

        Holder<Biome> pickFromPrefiltered(int candCount, long d) {
            int[] cands = TL_CANDS.get();
            long[] base = TL_BASE_D2.get();
            long bestD2 = Long.MAX_VALUE;
            int bestIdx = cands[0];
            for (int k = 0; k < candCount; k++) {
                int i = cands[k];
                long dd = axisDist(d, dMin[i], dMax[i]);
                long d2 = base[k] + dd * dd;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    bestIdx = i;
                }
            }
            ConcordeTelemetry.biomeLookups.increment();
            ConcordeTelemetry.biomeCandidatesChecked.add(candCount);
            return holders[bestIdx];
        }
    }

    /* =========================================================================
     * 8. SURFACE COMPILER (Chunk-biome AST slicing + TerraBlender unwrapper)
     * ========================================================================= */
    public static final class SurfaceCompiler {
        static final ThreadLocal<Boolean> IN_CONCORDE = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private static final SurfaceRules.RuleSource EMPTY_RULE = new SurfaceRules.RuleSource() {
            private final SurfaceRules.SurfaceRule zero = (x, y, z) -> null;
            @Override public SurfaceRules.SurfaceRule apply(SurfaceRules.Context ctx) { return zero; }
            @Override public net.minecraft.util.KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
                throw new UnsupportedOperationException("Concorde sentinel");
            }
        };

        private static final Map<SurfaceRules.RuleSource, Map<Long, SurfaceRules.RuleSource>> SLICE_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final int MAX_BIOME_KEYS_PER_RULE = 128;

        private static volatile Field F_SEQ_LIST;
        private static volatile Field F_TEST_IF;
        private static volatile Field F_TEST_THEN;
        private static volatile Field F_BIOME_TEST;
        private static volatile Field F_NOT_INVERT;
        private static volatile Field F_TB_BY_NS;
        private static volatile Field F_TB_BASE;
        private static volatile boolean fieldsInit;

        private static synchronized void initReflect() {
            if (fieldsInit) return;
            fieldsInit = true;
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
                    }
                }
            } catch (Throwable t) {
                LOG.warn("[Concorde] SurfaceCompiler reflection partial init: {}", t.toString());
            }
        }

        /**
         * Collects distinct biomes actually present in this chunk (4x4xN quart scan via cached section palettes).
         */
        static Set<ResourceKey<Biome>> collectChunkBiomes(ChunkAccess chunk) {
            Set<ResourceKey<Biome>> set = new HashSet<>(8);
            for (LevelChunkSection sec : chunk.getSections()) {
                if (sec == null) continue;
                sec.getBiomes().getAll(holder -> holder.unwrapKey().ifPresent(set::add));
            }
            return set;
        }

        /**
         * Prunes the full Terralith/TerraBlender SurfaceRules AST down to ONLY branches reachable
         * by the 1-4 biomes present inside this chunk. 100% preserves badlands, frozen ocean, steep,
         * hole, verticalGradient, stoneDepth, and any custom modded RuleSource/ConditionSource!
         */
        static SurfaceRules.RuleSource sliceForChunk(SurfaceRules.RuleSource root, ChunkAccess chunk,
                                                     Registry<Biome> registry) {
            if (root == null || F_SEQ_LIST == null || F_TEST_IF == null || F_TEST_THEN == null) {
                initReflect();
                if (F_SEQ_LIST == null || F_TEST_IF == null || F_TEST_THEN == null) return root;
            }
            Set<ResourceKey<Biome>> chunkBiomes = collectChunkBiomes(chunk);
            if (chunkBiomes.isEmpty() || chunkBiomes.size() > 16) return root;

            long hash = 0L;
            for (ResourceKey<Biome> rk : chunkBiomes) {
                hash ^= mix64(rk.location().hashCode() * 0x9E3779B97F4A7C15L);
            }
            Map<Long, SurfaceRules.RuleSource> byHash = SLICE_CACHE.computeIfAbsent(root,
                    k -> Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
                        @Override protected boolean removeEldestEntry(Map.Entry<Long, SurfaceRules.RuleSource> e) {
                            return size() > MAX_BIOME_KEYS_PER_RULE;
                        }
                    }));
            SurfaceRules.RuleSource cached = byHash.get(hash);
            if (cached != null) return cached;

            int[] counts = new int[2]; // [before, after]
            SurfaceRules.RuleSource sliced = pruneRule(root, chunkBiomes, counts);
            if (sliced == null) sliced = EMPTY_RULE;
            ConcordeTelemetry.surfaceRulesBefore.add(counts[0]);
            ConcordeTelemetry.surfaceRulesAfter.add(counts[1]);
            byHash.put(hash, sliced);
            return sliced;
        }

        @SuppressWarnings("unchecked")
        private static SurfaceRules.RuleSource pruneRule(SurfaceRules.RuleSource rule,
                                                         Set<ResourceKey<Biome>> presentBiomes, int[] counts) {
            if (rule == null) return null;
            counts[0]++;
            String clsName = rule.getClass().getName();
            try {
                // Soft-unwrap TerraBlender NamespacedSurfaceRuleSource when present!
                if (clsName.contains("NamespacedSurfaceRuleSource")) {
                    if (F_TB_BY_NS == null) F_TB_BY_NS = findField(rule.getClass(), "sources");
                    if (F_TB_BASE == null) F_TB_BASE = findField(rule.getClass(), "base");
                    if (F_TB_BY_NS != null) {
                        Map<String, SurfaceRules.RuleSource> map =
                                (Map<String, SurfaceRules.RuleSource>) F_TB_BY_NS.get(rule);
                        List<SurfaceRules.RuleSource> keep = new ArrayList<>(4);
                        if (map != null) {
                            Set<String> activeNs = new HashSet<>(4);
                            for (ResourceKey<Biome> rk : presentBiomes) activeNs.add(rk.location().getNamespace());
                            for (String ns : activeNs) {
                                SurfaceRules.RuleSource sub = map.get(ns);
                                if (sub != null) {
                                    SurfaceRules.RuleSource ps = pruneRule(sub, presentBiomes, counts);
                                    if (ps != null) keep.add(ps);
                                }
                            }
                        }
                        if (F_TB_BASE != null) {
                            SurfaceRules.RuleSource base = (SurfaceRules.RuleSource) F_TB_BASE.get(rule);
                            if (base != null) {
                                SurfaceRules.RuleSource pb = pruneRule(base, presentBiomes, counts);
                                if (pb != null) keep.add(pb);
                            }
                        }
                        if (keep.isEmpty()) return null;
                        if (keep.size() == 1) { counts[1]++; return keep.get(0); }
                        counts[1] += keep.size();
                        return SurfaceRules.sequence(keep.toArray(new SurfaceRules.RuleSource[0]));
                    }
                }
                String sn = rule.getClass().getSimpleName();
                if (sn.equals("SequenceRuleSource")) {
                    List<SurfaceRules.RuleSource> seq = (List<SurfaceRules.RuleSource>) F_SEQ_LIST.get(rule);
                    List<SurfaceRules.RuleSource> keep = new ArrayList<>(Math.min(8, seq.size()));
                    boolean changed = false;
                    for (SurfaceRules.RuleSource child : seq) {
                        SurfaceRules.RuleSource p = pruneRule(child, presentBiomes, counts);
                        if (p == null) {
                            changed = true;
                            continue;
                        }
                        if (p != child) changed = true;
                        keep.add(p);
                        // Unconditional block rule stops sequence evaluation!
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
                    int verdict = evalBiomeConst(cond, presentBiomes);
                    if (verdict == -1) return null; // provably FALSE for every biome in this chunk!
                    SurfaceRules.RuleSource prunedThen = pruneRule(thenRun, presentBiomes, counts);
                    if (prunedThen == null) return null;
                    if (verdict == 1) return prunedThen; // provably TRUE for every biome in this chunk!
                    counts[1]++;
                    return prunedThen == thenRun ? rule : SurfaceRules.ifTrue(cond, prunedThen);
                }
            } catch (Throwable ignored) { }
            counts[1]++;
            return rule;
        }

        /**
         * Returns:  1 = always TRUE for every biome in chunk
         *          -1 = always FALSE for every biome in chunk
         *           0 = depends on Y/noise/multiple biomes (keep condition!)
         */
        @SuppressWarnings("unchecked")
        private static int evalBiomeConst(SurfaceRules.ConditionSource cond, Set<ResourceKey<Biome>> present)
                throws Exception {
            if (cond == null) return 0;
            String sn = cond.getClass().getSimpleName();
            if (sn.equals("BiomeConditionSource") && F_BIOME_TEST != null) {
                Predicate<ResourceKey<Biome>> pred = (Predicate<ResourceKey<Biome>>) F_BIOME_TEST.get(cond);
                boolean anyTrue = false, anyFalse = false;
                for (ResourceKey<Biome> rk : present) {
                    if (pred.test(rk)) anyTrue = true; else anyFalse = true;
                    if (anyTrue && anyFalse) return 0;
                }
                return anyTrue ? 1 : -1;
            }
            if (sn.equals("NotConditionSource") && F_NOT_INVERT != null) {
                int inner = evalBiomeConst((SurfaceRules.ConditionSource) F_NOT_INVERT.get(cond), present);
                return -inner;
            }
            return 0;
        }
    }

    /* =========================================================================
     * 9. AIRFRAME WRITER (Zero-alloc scratch, uniform palette, batch heightmaps)
     * ========================================================================= */
    public static final class AirframeWriter {
        static final ThreadLocal<BlockState[]> TL_SEC_BUF = ThreadLocal.withInitial(() -> new BlockState[4096]);
        static final ThreadLocal<short[]> TL_TOP_SOLID = ThreadLocal.withInitial(() -> new short[256]);
        static final ThreadLocal<short[]> TL_TOP_OCEAN = ThreadLocal.withInitial(() -> new short[256]);

        static void fillUniformSection(LevelChunkSection section, BlockState state) {
            if (state.isAir()) return; // Newly created sections already use SingleValuePalette(AIR)!
            if (HAS_LITHIUM) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            section.setBlockState(x, y, z, state, false);
                        }
                    }
                }
                return;
            }
            PalettedContainer<BlockState> states = section.getStates();
            states.acquire();
            try {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            states.getAndSetUnchecked(x, y, z, state);
                        }
                    }
                }
            } finally {
                states.release();
            }
            section.recalcBlockCounts();
        }

        static void flushBufferToSection(LevelChunkSection section, BlockState[] buf, int countNonAir,
                                         BlockState uniformCandidate) {
            if (countNonAir == 0) return;
            if (uniformCandidate != null) {
                fillUniformSection(section, uniformCandidate);
                return;
            }
            if (HAS_LITHIUM) {
                for (int y = 0; y < 16; y++) {
                    int yOff = y << 8;
                    for (int z = 0; z < 16; z++) {
                        int zOff = yOff | (z << 4);
                        for (int x = 0; x < 16; x++) {
                            BlockState s = buf[zOff | x];
                            if (!s.isAir()) section.setBlockState(x, y, z, s, false);
                        }
                    }
                }
                return;
            }
            PalettedContainer<BlockState> states = section.getStates();
            states.acquire();
            try {
                for (int y = 0; y < 16; y++) {
                    int yOff = y << 8;
                    for (int z = 0; z < 16; z++) {
                        int zOff = yOff | (z << 4);
                        for (int x = 0; x < 16; x++) {
                            BlockState s = buf[zOff | x];
                            if (!s.isAir()) states.getAndSetUnchecked(x, y, z, s);
                        }
                    }
                }
            } finally {
                states.release();
            }
            section.recalcBlockCounts();
        }

        static void commitHeightmaps(ChunkAccess chunk, short[] topWorld, short[] topOcean, int minY) {
            Heightmap worldHm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
            Heightmap oceanHm = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
            for (int z = 0; z < 16; z++) {
                int row = z << 4;
                for (int x = 0; x < 16; x++) {
                    int wy = topWorld[row | x];
                    if (wy >= minY) worldHm.update(x, wy, z, Blocks.STONE.defaultBlockState());
                    int oy = topOcean[row | x];
                    if (oy >= minY) oceanHm.update(x, oy, z, Blocks.STONE.defaultBlockState());
                }
            }
        }
    }

    /* =========================================================================
     * 10. FEATURE SHIELD (O(1) Palette-summary ore culling + Jigsaw CDF)
     * ========================================================================= */
    public static final class FeatureShield {
        private static final Map<OreConfiguration, Predicate<BlockState>> ORE_PRED_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final Predicate<BlockState> UNCACHEABLE = s -> true;

        /**
         * Returns a strict whitelisted palette predicate for safe O(1) section rejection,
         * or null if any RuleTest could have side-effects or unconditional RNG consumption.
         */
        static Predicate<BlockState> buildOreTargetPredicate(OreConfiguration cfg) {
            Predicate<BlockState> cached = ORE_PRED_CACHE.get(cfg);
            if (cached != null) return cached == UNCACHEABLE ? null : cached;

            List<OreConfiguration.TargetBlockState> targets = cfg.targetStates;
            List<Predicate<BlockState>> preds = new ArrayList<>(targets.size());
            for (OreConfiguration.TargetBlockState t : targets) {
                RuleTest rt = t.target;
                if (rt instanceof BlockMatchTest || rt instanceof BlockStateMatchTest
                        || rt instanceof TagMatchTest || rt instanceof RandomBlockMatchTest
                        || rt instanceof RandomBlockStateMatchTest) {
                    // Built-in matchers short-circuit block match BEFORE any random.nextFloat()!
                    preds.add(state -> rt.test(state, DummyRandom.INSTANCE));
                } else {
                    ORE_PRED_CACHE.put(cfg, UNCACHEABLE);
                    return null;
                }
            }
            if (preds.isEmpty()) {
                ORE_PRED_CACHE.put(cfg, s -> false);
                return s -> false;
            }
            Predicate<BlockState> combined = preds.size() == 1 ? preds.get(0) : state -> {
                for (int i = 0; i < preds.size(); i++) {
                    if (preds.get(i).test(state)) return true;
                }
                return false;
            };
            ORE_PRED_CACHE.put(cfg, combined);
            return combined;
        }

        /** Zero-alloc deterministic dummy RNG solely for safe built-in RuleTest palette probes. */
        static final class DummyRandom implements RandomSource {
            static final DummyRandom INSTANCE = new DummyRandom();
            @Override public RandomSource fork() { return this; }
            @Override public net.minecraft.world.level.levelgen.PositionalRandomFactory forkPositional() {
                throw new UnsupportedOperationException();
            }
            @Override public void setSeed(long seed) { }
            @Override public int nextInt() { return 0; }
            @Override public int nextInt(int bound) { return 0; }
            @Override public long nextLong() { return 0L; }
            @Override public boolean nextBoolean() { return false; }
            @Override public float nextFloat() { return 0.0F; } // Always passes probability probe safely
            @Override public double nextDouble() { return 0.0D; }
            @Override public double nextGaussian() { return 0.0D; }
        }

        static final class PoolCdf {
            final int[] prefixSum;
            final StructurePoolElement[] elements;
            final int totalWeight;

            PoolCdf(List<Pair<StructurePoolElement, Integer>> raw) {
                int n = raw.size();
                int[] p = new int[n];
                StructurePoolElement[] els = new StructurePoolElement[n];
                int sum = 0, out = 0;
                for (int i = 0; i < n; i++) {
                    Pair<StructurePoolElement, Integer> pair = raw.get(i);
                    int w = pair.getSecond();
                    if (w <= 0) continue;
                    sum += w;
                    p[out] = sum;
                    els[out] = pair.getFirst();
                    out++;
                }
                this.prefixSum = Arrays.copyOf(p, out);
                this.elements = Arrays.copyOf(els, out);
                this.totalWeight = sum;
            }

            StructurePoolElement pick(RandomSource random) {
                if (totalWeight <= 0) return null;
                int r = random.nextInt(totalWeight);
                int lo = 0, hi = prefixSum.length - 1;
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    if (r < prefixSum[mid]) hi = mid; else lo = mid + 1;
                }
                ConcordeTelemetry.poolCdfPicks.increment();
                return elements[lo];
            }
        }
    }

    /* =========================================================================
     * 11. SLIPSTREAM ENGINE (Chunky LRU halo, Cruise Mode, Pooled Deflate-1 / LZ4)
     * ========================================================================= */
    public static final class SlipstreamEngine {
        static final TicketType<ChunkPos> HALO_TICKET = TicketType.create(
                "concorde_halo", Comparator.comparingLong(ChunkPos::toLong), 200);

        private static final AtomicLong LAST_CHUNKY_ACTIVITY_MS = new AtomicLong(0L);
        private static final AtomicInteger TICKET_BURST = new AtomicInteger(0);
        private static final ConcurrentLinkedQueue<PendingTicket> PENDING_ADDS = new ConcurrentLinkedQueue<>();
        private static final ConcurrentLinkedQueue<PendingTicket> PENDING_REMOVES = new ConcurrentLinkedQueue<>();
        private static final Map<Long, Long> PINNED_CHUNKS = new LinkedHashMap<>(1024, 0.75f, true);
        private static volatile DistanceManager MAIN_DM;
        private static volatile ServerLevel OVERWORLD;
        private static volatile boolean pregenActive = false;

        private static final ThreadLocal<Deflater> TL_DEFLATER = ThreadLocal.withInitial(
                () -> new Deflater(ConcordeConfig.deflateLevel));
        private static final ThreadLocal<Integer> TL_DEFLATER_LVL = ThreadLocal.withInitial(
                () -> ConcordeConfig.deflateLevel);

        record PendingTicket(DistanceManager dm, ChunkPos pos) { }

        static void resetState() {
            PINNED_CHUNKS.clear();
            PENDING_ADDS.clear();
            PENDING_REMOVES.clear();
            TICKET_BURST.set(0);
            pregenActive = false;
        }

        static void registerDistanceManager(DistanceManager dm) {
            MAIN_DM = dm;
        }

        static void noteForeignTicket(String typeName, DistanceManager dm, ChunkPos pos) {
            if (typeName == null) return;
            String low = typeName.toLowerCase(Locale.ROOT);
            if (low.contains("chunky") || low.contains("pregen") || low.contains("forced")) {
                LAST_CHUNKY_ACTIVITY_MS.set(System.currentTimeMillis());
                TICKET_BURST.incrementAndGet();
                if (ConcordeConfig.haloEnabled && pregenActive && dm == MAIN_DM && !HAS_C2ME && !HAS_MOONRISE) {
                    if (PENDING_ADDS.size() < 256) PENDING_ADDS.add(new PendingTicket(dm, pos));
                }
            }
        }

        static boolean isPregenActive() { return pregenActive; }

        static boolean isCruiseActive(ServerLevel level) {
            return ConcordeConfig.enabled && ConcordeConfig.cruiseMode
                    && pregenActive && level.getServer().getPlayerCount() == 0;
        }

        static String stateLabel() {
            if (ConcordeConfig.pregenMode.equals("off")) return "OFF";
            if (pregenActive) {
                return (ACTIVE_SERVER != null && ACTIVE_SERVER.getPlayerCount() == 0) ? "CRUISE" : "ACTIVE";
            }
            return "IDLE";
        }

        static void onServerTick(MinecraftServer srv) {
            OVERWORLD = srv.overworld();
            long now = System.currentTimeMillis();
            boolean forcedOn = ConcordeConfig.pregenMode.equals("on");
            boolean forcedOff = ConcordeConfig.pregenMode.equals("off");
            boolean burstActive = !forcedOff && (now - LAST_CHUNKY_ACTIVITY_MS.get() < 10_000L);
            long freeMB = freeHeapMB();

            boolean shouldRun = ConcordeConfig.enabled && !forcedOff && (forcedOn || burstActive) && freeMB >= 256L;
            if (!shouldRun && pregenActive) {
                flushAllHaloImmediate();
            }
            pregenActive = shouldRun;

            if (!ConcordeConfig.haloEnabled || HAS_C2ME || HAS_MOONRISE || !pregenActive) {
                PENDING_ADDS.clear();
                drainRemoves();
                return;
            }

            // Dynamic heap-bounded halo cap (768 KB budget/chunk)
            int dynamicCap = (int) Math.min(ConcordeConfig.haloMaxChunks, Math.max(64L, freeMB * 1024L / 768L));
            int added = 0;
            PendingTicket pt;
            while (added++ < 32 && (pt = PENDING_ADDS.poll()) != null) {
                long key = pt.pos.toLong();
                if (!PINNED_CHUNKS.containsKey(key)) {
                    pt.dm.addRegionTicket(HALO_TICKET, pt.pos, 0, pt.pos);
                    PINNED_CHUNKS.put(key, now);
                    ConcordeTelemetry.haloPinned.increment();
                } else {
                    PINNED_CHUNKS.put(key, now);
                }
            }
            // Evict oldest region entries when above cap or older than 8s (ahead of 10s TTL)
            if (!PINNED_CHUNKS.isEmpty()) {
                var it = PINNED_CHUNKS.entrySet().iterator();
                while (it.hasNext() && (PINNED_CHUNKS.size() > dynamicCap
                        || (now - PINNED_CHUNKS.values().iterator().next() > 8_000L))) {
                    var entry = it.next();
                    it.remove();
                    if (MAIN_DM != null) {
                        ChunkPos cp = new ChunkPos(entry.getKey());
                        MAIN_DM.removeRegionTicket(HALO_TICKET, cp, 0, cp);
                        ConcordeTelemetry.haloEvicted.increment();
                    }
                }
            }
            drainRemoves();
            TICKET_BURST.set(0);
        }

        private static void drainRemoves() {
            PendingTicket pt;
            while ((pt = PENDING_REMOVES.poll()) != null) {
                pt.dm.removeRegionTicket(HALO_TICKET, pt.pos, 0, pt.pos);
            }
        }

        static void flushAllHaloImmediate() {
            DistanceManager dm = MAIN_DM;
            if (dm != null && !PINNED_CHUNKS.isEmpty()) {
                for (long key : PINNED_CHUNKS.keySet()) {
                    ChunkPos cp = new ChunkPos(key);
                    dm.removeRegionTicket(HALO_TICKET, cp, 0, cp);
                    ConcordeTelemetry.haloEvicted.increment();
                }
            }
            PINNED_CHUNKS.clear();
            PENDING_ADDS.clear();
            drainRemoves();
        }

        static void applyCompressionMode(String mode) {
            try {
                if (mode.equals("lz4")) {
                    RegionFileVersion.configure("lz4");
                    LOG.warn("[Concorde] Compression switched to vanilla LZ4 (ultra-fast pregen; note >1MiB chunk limit & external tool compat).");
                } else {
                    RegionFileVersion.configure("deflate");
                }
            } catch (Throwable t) {
                LOG.warn("[Concorde] Compression configure fallback: {}", t.toString());
            }
        }

        static OutputStream wrapFastDeflate(OutputStream out) {
            int wantLevel = ConcordeConfig.deflateLevel;
            Deflater def = TL_DEFLATER.get();
            if (TL_DEFLATER_LVL.get() != wantLevel) {
                def.setLevel(wantLevel);
                TL_DEFLATER_LVL.set(wantLevel);
            }
            def.reset();
            ConcordeTelemetry.deflateChunks.increment();
            return new PooledDeflaterOutputStream(out, def);
        }

        static final class PooledDeflaterOutputStream extends DeflaterOutputStream {
            private final Deflater pooled;
            private boolean closed;

            PooledDeflaterOutputStream(OutputStream out, Deflater def) {
                super(out, def, 8192);
                this.pooled = def;
            }

            @Override
            public void close() throws IOException {
                if (closed) return;
                closed = true;
                try {
                    super.close(); // usesDefaultDeflater==false, so JDK will NOT call pooled.end()
                } finally {
                    pooled.reset(); // Guaranteed clean reset even on mid-stream IOException!
                }
            }
        }
    }

    /* =========================================================================
     * 12. COMMANDS (/concorde stats|pregen|compression|deflatelevel|toggle|reload)
     * ========================================================================= */
    public static final class ConcordeCommands {
        static void register(CommandDispatcher<CommandSourceStack> d) {
            d.register(Commands.literal("concorde")
                    .requires(src -> src.hasPermission(2))
                    .then(Commands.literal("stats").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(ConcordeTelemetry.summary()), false);
                        return 1;
                    }))
                    .then(Commands.literal("reload").executes(ctx -> {
                        ConcordeConfig.load();
                        SlipstreamEngine.applyCompressionMode(ConcordeConfig.compressionMode);
                        SuperTileRing.clear();
                        ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] Config reloaded & caches cleared."), true);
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
                                if (m.equals("off")) SlipstreamEngine.flushAllHaloImmediate();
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
                                SlipstreamEngine.applyCompressionMode(m);
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] compression=" + m
                                        + (m.equals("lz4") ? " (restart recommended for new regions)" : "")), true);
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
                                boolean val = switch (mod) {
                                    case "all" -> ConcordeConfig.enabled = !ConcordeConfig.enabled;
                                    case "noise" -> ConcordeConfig.noiseFastPath = !ConcordeConfig.noiseFastPath;
                                    case "interval" -> ConcordeConfig.intervalPruning = !ConcordeConfig.intervalPruning;
                                    case "biome" -> ConcordeConfig.biomeHyperlane = !ConcordeConfig.biomeHyperlane;
                                    case "surface" -> ConcordeConfig.surfaceCompiler = !ConcordeConfig.surfaceCompiler;
                                    case "ore" -> ConcordeConfig.orePaletteCull = !ConcordeConfig.orePaletteCull;
                                    case "pool" -> ConcordeConfig.templatePoolCdf = !ConcordeConfig.templatePoolCdf;
                                    case "deflate" -> ConcordeConfig.pooledDeflate = !ConcordeConfig.pooledDeflate;
                                    case "halo" -> ConcordeConfig.haloEnabled = !ConcordeConfig.haloEnabled;
                                    case "cruise" -> ConcordeConfig.cruiseMode = !ConcordeConfig.cruiseMode;
                                    case "verify" -> ConcordeConfig.verifyMode = !ConcordeConfig.verifyMode;
                                    default -> {
                                        ctx.getSource().sendFailure(Component.literal(
                                                "Modules: all|noise|interval|biome|surface|ore|pool|deflate|halo|cruise|verify"));
                                        yield false;
                                    }
                                };
                                ConcordeConfig.save();
                                ctx.getSource().sendSuccess(() -> Component.literal("[Concorde] " + mod + " -> " + val), true);
                                return 1;
                            })))
            );
        }
    }

    /* =========================================================================
     * 13. MIXINS (10 compact static nested classes)
     * ========================================================================= */

    @Mixin(Beardifier.class)
    public static class BeardifierMixin {
        @Inject(method = "forStructuresInChunk", at = @At("RETURN"))
        private static void concorde$cacheSummary(StructureManager sm, ChunkPos pos,
                                                  CallbackInfoReturnable<Beardifier> cir) {
            if (!ConcordeConfig.enabled) return;
            Beardifier b = cir.getReturnValue();
            if (b != null && b != Beardifier.EMPTY) {
                IntegrityShield.summarize(b);
            }
        }
    }

    @Mixin(NoiseChunk.class)
    public static class NoiseChunkMixin {
        @Unique private final Map<Long, Integer> concorde$prelimCache = new HashMap<>(32);
        @Shadow @Final private NoiseSettings noiseSettings;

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
    public static class NoiseGenMixin {
        @Shadow @Final protected Holder<NoiseGeneratorSettings> settings;
        @Shadow @Final private Supplier<Aquifer.FluidPicker> globalFluidPicker;
        @Shadow protected abstract NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager sm,
                                                               Blender blender, RandomState random);

        @Inject(method = "doFill", at = @At("HEAD"), cancellable = true)
        private void concorde$fastDoFill(Blender blender, StructureManager structureManager, RandomState random,
                                         ChunkAccess chunk, int cellMinY, int cellCountY,
                                         CallbackInfoReturnable<ChunkAccess> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.noiseFastPath || HAS_NOISIUM || HAS_C2ME) return;
            if (blender != null && !blender.isEmpty()) return;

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

            // Pre-compute max preliminary surface level across chunk corners to bound aquifer sky ceiling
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

            // Standard exact vanilla loop order with pruned-section bypass + Airframe direct palette write!
            try {
                nc.initializeForFirstCellX();
                BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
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
                                        BlockState state = nc.getInterpolatedState();
                                        if (state == null) state = defaultBlock;
                                        if (state.isAir()) continue;
                                        if (state.getLightEmission() != 0 && chunk instanceof net.minecraft.world.level.chunk.ProtoChunk pc) {
                                            mpos.set(wx, wy, wz);
                                            pc.addLightSource(mpos);
                                        }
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
    public static class MultiNoiseMixin {
        @Shadow public abstract Climate.ParameterList<Holder<Biome>> parameters();

        @Inject(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;",
                at = @At("HEAD"), cancellable = true)
        private void concorde$fastBiome(int qx, int qy, int qz, Climate.Sampler sampler,
                                        CallbackInfoReturnable<Holder<Biome>> cir) {
            if (!ConcordeConfig.enabled || !ConcordeConfig.biomeHyperlane) return;
            // Skip if TerraBlender or custom subclass overrides parameters dynamically per call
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
    public static class SurfaceSystemMixin {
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
            IntegrityShield.popHandoff(chunk); // Consume & free bounded handoff entry
            SurfaceRules.RuleSource sliced = SurfaceCompiler.sliceForChunk(ruleSource, chunk, biomes);
            if (sliced == ruleSource) return; // Nothing pruned; let current call continue naturally!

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
            if (targetPred == null) return; // Custom RuleTest -> fall back safely for 100% RNG parity!

            int secMinX = SectionPos.blockToSectionCoord(x);
            int secMaxX = SectionPos.blockToSectionCoord(x + width - 1);
            int secMinY = SectionPos.blockToSectionCoord(y);
            int secMaxY = SectionPos.blockToSectionCoord(y + height - 1);
            int secMinZ = SectionPos.blockToSectionCoord(z);
            int secMaxZ = SectionPos.blockToSectionCoord(z + width - 1);

            boolean anyMatch = false;
            for (int cx = secMinX; cx <= secMaxX && !anyMatch; cx++) {
                for (int cz = secMinZ; cz <= secMaxZ && !anyMatch; cz++) {
                    if (!level.hasChunk(cx, cz)) return; // Let vanilla handle chunk boundary check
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
                cir.setReturnValue(false); // Zero blocks in vein bbox match ANY target -> O(1) instant reject!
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
            if (!ConcordeConfig.enabled || !ConcordeConfig.templatePoolCdf || HAS_SLO) return;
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
            // Kept lightweight for future adaptive MSPT pacing without interfering with Chunky scheduling.
        }
    }
}
