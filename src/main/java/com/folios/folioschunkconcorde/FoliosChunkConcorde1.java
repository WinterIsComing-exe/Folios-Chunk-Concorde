package com.folios.folioschunkconcorde;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RandomBlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;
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
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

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
    public static volatile boolean HAS_CHUNKY;

    static volatile MinecraftServer ACTIVE_SERVER;

    public FoliosChunkConcorde1(IEventBus modBus, ModContainer container) {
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

    public static final class ConcordeConfig {
        public static volatile boolean enabled = true;
        public static volatile boolean noiseFastPath = true;
        public static volatile boolean intervalPruning = true;
        public static volatile boolean biomeHyperlane = true;
        public static volatile boolean surfaceCompiler = true;
        public static volatile boolean orePaletteCull = true;
        public static volatile boolean templatePoolCdf = true;
        public static volatile boolean pooledDeflate = true;
        public static volatile boolean haloEnabled = true;
        public static volatile boolean cruiseMode = true;
        public static volatile boolean verifyMode = false;
        public static volatile String pregenMode = "auto";
        public static volatile String compressionMode = "deflate";
        public static volatile int deflateLevel = 1;
        public static volatile int superTileSlots = 4096;
        public static volatile int haloMaxChunks = 768;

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

        @Override
        public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
            if (mixinClassName.endsWith("$TemplatePoolMixin") && slo) return false;
            if (mixinClassName.endsWith("$DistanceManagerMixin") && (c2me || moonrise)) return false;
            return true;
        }

        @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
        @Override public List<String> getMixins() { return null; }
        @Override public void preApply(String t, ClassNode tc, String m, IMixinInfo i) { }
        @Override public void postApply(String t, ClassNode tc, String m, IMixinInfo i) { }
    }

    public static final class ConcordeTelemetry {
        public static final LongAdder sectionsPrunedAir = new LongAdder();
        public static final LongAdder sectionsPrunedSolid = new LongAdder();
        public static final LongAdder cellsFastFilled = new LongAdder();
        public static final LongAdder chunksNoiseFast = new LongAdder();
        public static final LongAdder noiseNanos = new LongAdder();
        public static final LongAdder biomeLookups = new LongAdder();
        public static final LongAdder biomeCandidatesChecked = new LongAdder();
        public static final LongAdder biomeTileHits = new LongAdder();
        public static final LongAdder biomeTileMisses = new LongAdder();
        public static final LongAdder surfaceChunksSliced = new LongAdder();
        public static final LongAdder surfaceRulesBefore = new LongAdder();
        public static final LongAdder surfaceRulesAfter = new LongAdder();
        public static final LongAdder surfaceNanos = new LongAdder();
        public static final LongAdder oreSectionsSkipped = new LongAdder();
        public static final LongAdder oreSectionsChecked = new LongAdder();
        public static final LongAdder poolCdfPicks = new LongAdder();
        public static final LongAdder deflateChunks = new LongAdder();
        public static final LongAdder haloPinned = new LongAdder();
        public static final LongAdder haloEvicted = new LongAdder();
        public static final LongAdder cruiseTicksSkipped = new LongAdder();
        public static final LongAdder verifyMismatches = new LongAdder();
        public static final LongAdder fallbackErrors = new LongAdder();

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

        public static final class BeardSummary {
            final int[] boxes;
            final boolean isEmpty;

            BeardSummary(int[] boxes) {
                this.boxes = boxes;
                this.isEmpty = boxes.length == 0;
            }

            public boolean intersects(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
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
        public static BeardSummary summarize(Beardifier beard) {
            if (beard == null) return EMPTY_BEARD;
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

        public static BeardSummary lookup(DensityFunctions.BeardifierOrMarker marker) {
            if (marker == null) return EMPTY_BEARD;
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

        public static void putHandoff(ChunkAccess chunk, short[] topSolidY) {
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

        public static short[] popHandoff(ChunkAccess chunk) {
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

    public static final class SuperTileRing {
        private static volatile AtomicReferenceArray<Tile> ring = new AtomicReferenceArray<>(ConcordeConfig.superTileSlots);
        private static volatile int mask = ConcordeConfig.superTileSlots - 1;

        public static final class Tile {
            final int qx;
            final int qz;
            final int sourceId;
            public final long t, h, c, e, w;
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

        public static Tile getOrCompute(int qx, int qz, int sourceId, Climate.Sampler sampler) {
            AtomicReferenceArray<Tile> r = ring;
            int idx = slotFor(qx, qz, sourceId);
            long stamp = System.identityHashCode(sampler);
            Tile cur = r.get(idx);
            if (cur != null && cur.qx == qx && cur.qz == qz && cur.sourceId == sourceId && cur.validStamp == stamp) {
                ConcordeTelemetry.biomeTileHits.increment();
                return cur;
            }
            ConcordeTelemetry.biomeTileMisses.increment();
            DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(
                    quartToBlock(qx), 0, quartToBlock(qz));
            long t = Climate.quantizeCoord((float) sampler.temperature().compute(ctx));
            long h = Climate.quantizeCoord((float) sampler.humidity().compute(ctx));
            long c = Climate.quantizeCoord((float) sampler.continentalness().compute(ctx));
            long e = Climate.quantizeCoord((float) sampler.erosion().compute(ctx));
            long w = Climate.quantizeCoord((float) sampler.weirdness().compute(ctx));
            Tile created = new Tile(qx, qz, sourceId, t, h, c, e, w, stamp);
            r.set(idx, created);
            return created;
        }

        static int quartToBlock(int q) { return q << 2; }
    }

    public static final class IntervalEngine {
        static final double[] UNBOUNDED = {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
        private static final double NOISE_SAFETY_MULT = 1.25;
        private static final Map<NoiseRouter, Boolean> ROUTER_ANALYZABLE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final Map<Class<?>, Map<String, Field>> FIELD_CACHE = new ConcurrentHashMap<>();

        public static double[] bound(DensityFunction df, int x0, int y0, int z0, int x1, int y1, int z1, int depth) {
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
                    return new double[]{0.0, 0.0};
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
            double lo = df.minValue(), hi = df.maxValue();
            return (Double.isFinite(lo) && Double.isFinite(hi) && lo <= hi && Math.abs(lo) < 1e6 && Math.abs(hi) < 1e6)
                    ? new double[]{lo, hi} : UNBOUNDED;
        }

        static double squeeze(double d) {
            double c = Mth.clamp(d, -1.0, 1.0);
            return c / 2.0 - c * c * c / 24.0;
        }

        static int readIntField(Object o, String name) throws Exception {
            return findCached(o.getClass(), name).getInt(o);
        }

        static double readDoubleField(Object o, String name) throws Exception {
            return findCached(o.getClass(), name).getDouble(o);
        }

        static DensityFunction readDfField(Object o, String name) throws Exception {
            return (DensityFunction) findCached(o.getClass(), name).get(o);
        }

        static Object readObjField(Object o, String name) throws Exception {
            return findCached(o.getClass(), name).get(o);
        }

        private static Field findCached(Class<?> cls, String name) throws NoSuchFieldException {
            Field f = FIELD_CACHE
                    .computeIfAbsent(cls, k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(name, n -> findField(cls, n));
            if (f == null) throw new NoSuchFieldException(name);
            return f;
        }

        public static boolean isRouterAnalyzable(NoiseRouter router) {
            return ROUTER_ANALYZABLE.computeIfAbsent(router, r -> {
                double[] b = bound(r.finalDensity(), 0, 280, 0, 15, 295, 15, 0);
                return b != UNBOUNDED && Double.isFinite(b[0]) && Double.isFinite(b[1]);
            });
        }
    }

    public static final class FlatSpline {
        final float[] locations;
        final float[] values;
        final float[] derivatives;
        final FlatSpline[] children;

        private FlatSpline(float[] locations, float[] values, float[] derivatives, FlatSpline[] children) {
            this.locations = locations;
            this.values = values;
            this.derivatives = derivatives;
            this.children = children;
        }

        static FlatSpline compile(CubicSpline<?, ?> spline) {
            if (spline instanceof CubicSpline.Constant<?, ?> c) {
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
                    if (sub instanceof CubicSpline.Constant<?, ?> c) {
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

    public static final class HyperlaneBiomeIndex {
        private static final Map<Climate.ParameterList<Holder<Biome>>, HyperlaneBiomeIndex> CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static volatile Field F_RTREE_ROOT;
        private static final Field F_PARAM_INDEX = findField(Climate.ParameterList.class, "index");

        public final int count;
        final long[] tMin, tMax, hMin, hMax, cMin, cMax, eMin, eMax, wMin, wMax, dMin, dMax, offsetSq;
        final Holder<Biome>[] holders;
        public final int sourceId;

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

        public static HyperlaneBiomeIndex getOrBuild(Climate.ParameterList<Holder<Biome>> params) {
            HyperlaneBiomeIndex idx = CACHE.get(params);
            if (idx != null) return idx;
            List<Pair<Climate.ParameterPoint, Holder<Biome>>> ordered = extractRTreeOrder(params);
            HyperlaneBiomeIndex created = new HyperlaneBiomeIndex(ordered, System.identityHashCode(params));
            CACHE.put(params, created);
            return created;
        }

        private static List<Pair<Climate.ParameterPoint, Holder<Biome>>> extractRTreeOrder(
                Climate.ParameterList<Holder<Biome>> params) {
            try {
                if (F_PARAM_INDEX != null) {
                    Object tree = F_PARAM_INDEX.get(params);
                    if (tree != null) {
                        Field rootField = F_RTREE_ROOT;
                        if (rootField == null) {
                            rootField = findField(tree.getClass(), "root");
                            F_RTREE_ROOT = rootField;
                        }
                        if (rootField != null) {
                            Object root = rootField.get(tree);
                            List<Pair<Climate.ParameterPoint, Holder<Biome>>> out = new ArrayList<>(params.values().size());
                            collectLeaves(root, out);
                            if (out.size() == params.values().size()) return out;
                        }
                    }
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

        public Holder<Biome> find(long t, long h, long c, long e, long w, long d) {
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
    }

    public static final class SurfaceCompiler {
        public static final ThreadLocal<Boolean> IN_CONCORDE = ThreadLocal.withInitial(() -> Boolean.FALSE);
        private static final SurfaceRules.RuleSource EMPTY_RULE = SurfaceRules.ifTrue(SurfaceRules.yBlockCheck(net.minecraft.world.level.levelgen.VerticalAnchor.absolute(32768), 0), SurfaceRules.state(Blocks.STONE.defaultBlockState()));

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

        static Set<ResourceKey<Biome>> collectChunkBiomes(ChunkAccess chunk) {
            Set<ResourceKey<Biome>> set = new HashSet<>(8);
            for (LevelChunkSection sec : chunk.getSections()) {
                if (sec == null) continue;
                sec.getBiomes().getAll(holder -> holder.unwrapKey().ifPresent(set::add));
            }
            return set;
        }

        public static SurfaceRules.RuleSource sliceForChunk(SurfaceRules.RuleSource root, ChunkAccess chunk,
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

            int[] counts = new int[2];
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
                    if (verdict == -1) return null;
                    SurfaceRules.RuleSource prunedThen = pruneRule(thenRun, presentBiomes, counts);
                    if (prunedThen == null) return null;
                    if (verdict == 1) return prunedThen;
                    counts[1]++;
                    return prunedThen == thenRun ? rule : SurfaceRules.ifTrue(cond, prunedThen);
                }
            } catch (Throwable ignored) { }
            counts[1]++;
            return rule;
        }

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

    public static final class AirframeWriter {
        public static final ThreadLocal<short[]> TL_TOP_SOLID = ThreadLocal.withInitial(() -> new short[256]);
        public static final ThreadLocal<short[]> TL_TOP_OCEAN = ThreadLocal.withInitial(() -> new short[256]);

        public static void fillUniformSection(LevelChunkSection section, BlockState state) {
            if (state.isAir()) return;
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

        public static void commitHeightmaps(ChunkAccess chunk, short[] topWorld, short[] topOcean, int minY) {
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

    public static final class FeatureShield {
        private static final Map<OreConfiguration, Predicate<BlockState>> ORE_PRED_CACHE =
                Collections.synchronizedMap(new WeakHashMap<>());
        private static final Predicate<BlockState> UNCACHEABLE = s -> true;

        public static Predicate<BlockState> buildOreTargetPredicate(OreConfiguration cfg) {
            Predicate<BlockState> cached = ORE_PRED_CACHE.get(cfg);
            if (cached != null) return cached == UNCACHEABLE ? null : cached;

            List<OreConfiguration.TargetBlockState> targets = cfg.targetStates;
            List<Predicate<BlockState>> preds = new ArrayList<>(targets.size());
            for (OreConfiguration.TargetBlockState t : targets) {
                RuleTest rt = t.target;
                if (rt instanceof BlockMatchTest || rt instanceof BlockStateMatchTest
                        || rt instanceof TagMatchTest || rt instanceof RandomBlockMatchTest
                        || rt instanceof RandomBlockStateMatchTest) {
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

        static final class DummyRandom implements RandomSource {
            static final DummyRandom INSTANCE = new DummyRandom();
            @Override public RandomSource fork() { return this; }
            @Override public PositionalRandomFactory forkPositional() { throw new UnsupportedOperationException(); }
            @Override public void setSeed(long seed) { }
            @Override public int nextInt() { return 0; }
            @Override public int nextInt(int bound) { return 0; }
            @Override public long nextLong() { return 0L; }
            @Override public boolean nextBoolean() { return false; }
            @Override public float nextFloat() { return 0.0F; }
            @Override public double nextDouble() { return 0.0D; }
            @Override public double nextGaussian() { return 0.0D; }
        }

        public static final class PoolCdf {
            final int[] prefixSum;
            final StructurePoolElement[] elements;
            public final int totalWeight;

            public PoolCdf(List<Pair<StructurePoolElement, Integer>> raw) {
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

            public StructurePoolElement pick(RandomSource random) {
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

    public static final class SlipstreamEngine {
        public static final TicketType<ChunkPos> HALO_TICKET = TicketType.create(
                "concorde_halo", Comparator.comparingLong(ChunkPos::toLong), 200);

        private static final AtomicLong LAST_CHUNKY_ACTIVITY_MS = new AtomicLong(0L);
        private static final AtomicInteger TICKET_BURST = new AtomicInteger(0);
        private static final ConcurrentLinkedQueue<PendingTicket> PENDING_ADDS = new ConcurrentLinkedQueue<>();
        private static final ConcurrentLinkedQueue<PendingTicket> PENDING_REMOVES = new ConcurrentLinkedQueue<>();
        private static final Map<Long, Long> PINNED_CHUNKS = new LinkedHashMap<>(1024, 0.75f, true);
        private static volatile DistanceManager MAIN_DM;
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

        public static void registerDistanceManager(DistanceManager dm) {
            MAIN_DM = dm;
        }

        public static void noteForeignTicket(String typeName, DistanceManager dm, ChunkPos pos) {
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

        public static boolean isCruiseActive(ServerLevel level) {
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
            if (!PINNED_CHUNKS.isEmpty()) {
                var it = PINNED_CHUNKS.entrySet().iterator();
                while (it.hasNext()) {
                    var entry = it.next();
                    if (PINNED_CHUNKS.size() <= dynamicCap && (now - entry.getValue() <= 8_000L)) {
                        break;
                    }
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

        public static OutputStream wrapFastDeflate(OutputStream out) {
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
                    super.close();
                } finally {
                    pooled.reset();
                }
            }
        }
    }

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
}
