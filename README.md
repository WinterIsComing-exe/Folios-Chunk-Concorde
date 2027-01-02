# Folio's Chunk Concorde (`v1.1`)

Standalone, pure-JVM worldgen and pregeneration accelerator for **Minecraft 1.21.1 / NeoForge 21.1.268 / Java 21**.

- **Zero native dependencies** (no JNI, Rust, OpenCL, or Java 22+/25 requirement)
- **Zero C2ME dependency**
- **Standard vanilla `.mca` saves** — zero custom chunk NBT, safe to install and uninstall
- **Zero tick skipping** — does not pause farms, spawners, or contraptions at 0 players
- **Terrain checked in CI** — with decoration features and mineshafts switched off, both modes match unmodded block for block (see [Parity and Safety](#parity-and-safety) for what that leaves out)

> **A 1.1 jar was also published on 2026-12-31.** It is an older build with the same version number: it is slow beside Streams Reflowing and in modded End worlds, and lacks the other changes listed under [since that file](#new-in-11).

---

## Two Modes

| Mode | Description | When to Use |
|---|---|---|
| **`supersonic`** *(default)* | All single-thread optimizations + conflict-aware parallel `SURFACE`, `CARVERS`, and `FEATURES` stage DAG with live autosave protection; structure starts on a thread of their own | Multi-core servers (`>= 2` cores, `>= 2.5 GiB` heap) and pregeneration |
| **`subsonic`** | Single-thread optimizations only (deterministic owner execution) | Low-core/low-RAM hosts or strict single-thread troubleshooting |

Switch live or in `config/folioschunkconcorde.properties`:
- `/concorde profile supersonic`
- `/concorde profile subsonic`

> **Upgrading from v6/v7 `geosleep` or `turbo`?**
> `geosleep`, `turbo`, and `exact` were retired in `v1.0.0`. If you have an existing world generated with v6/v7 `geosleep`/`turbo`, **run `/concorde wakeall` on v7 and save first** before updating to `v1.0.0` — otherwise previously sleeping chunks will remain solid stone/deepslate underground. Legacy profile names in config automatically migrate (`safe_dag`/`parallel` → `supersonic`; `safe`/`exact`/`geosleep`/`turbo` → `subsonic`).

---

## Benchmarks

Full-run chunks per second (`measured_chunks / wall_clock_seconds`), median of the repeats, each compared only with unmodded on the **same runner**. GitHub runners have 4 vCPUs (2 physical cores) but different CPU models, so absolute chunks/s is not comparable between rows.

**Protocol:** `.github/workflows/bench.yml`, warmup excluded, cold JVM per run, interleaved reps, fixed seed, `-Xms6G -Xmx6G` G1.

### Version 1.1 (2027-01-01), five kinds of world

Median of 3 runs each, radius 400 (2,601 chunks; the server list radius 300, 1,521 chunks), all three columns interleaved on one runner per row. The middle column is the build of 2026-12-31.

| World | Unmodded chunks/s | 12-31 build | Current |
|---|---:|---:|---:|
| Modded End (Nullscape, BetterEnd, YUNG's End Island, Biomes O' Plenty, Dungeons & Taverns, Lithostitched) | 11.94 | 14.89 (1.25x) | **35.09 (2.94x)** |
| Overworld, Terralith + Tectonic + Lithostitched | 24.93 | 55.39 (2.22x) | **56.53 (2.27x)** |
| Overworld, no worldgen mods | 28.59 | 56.84 (1.99x) | **58.47 (2.05x)** |
| Modded Nether (Amplified Nether, Biomes O' Plenty, YUNG's Fortresses, Lithostitched) | 30.75 | 55.44 (1.80x) | **56.98 (1.85x)** |
| Server list of 78 mods (below) | 14.58 | 25.00 (1.71x) | **25.10 (1.72x)** |

The Nether runs of the current build spread from 51.88 to 76.11, so read that row loosely. Before and after pairs on one runner, which isolate single changes, measured +15% in that Nether set for the surface biome change, +16% in the End for the structure thread and +9% there for the block read change. The Overworld changed by a few percent at most.

### The Streams Reflowing fix (2026-12-31), on a large server mod list

78 mods from a real server, including Streams Reflowing, Terralith, Lithostitched, Create, Sable, ModernFix, Lithium and Noisiumed; radius 300, 3 reps, one runner. Nine of the server's mods are not on Modrinth and were left out, as was veinminer.

| | Chunks/s (median) | vs unmodded |
|---|---:|---:|
| Unmodded | 16.55 | |
| `supersonic`, 1.1 jar published 12-31 | 17.59 | 1.06x |
| `supersonic`, with the fix | **25.46** | 1.54x |

The published jar was slow here because it made Streams Reflowing switch off its own shortcut for planning streams, so it read about four times as many terrain heights on one thread. Even with that fixed, that planning is the largest single cost on this list (about a third of profiler samples pass through the mod; no other mod reaches 10%), which is why the gain is below 2x. On `terratonic` the two builds measured the same (2.00x and 2.06x).

### Build of 2026-12-30, default settings, radius 300 (1,521 chunks), 3 reps

| Suite | CPU | Unmodded | `supersonic` | C2ME |
|---|---|---:|---:|---:|
| `terratonic` | EPYC 9V74 | 22.57 | **45.30** (2.01x), runs 44.54-45.32 | 29.48 (1.31x) |
| `mega_structures` | Xeon 6975P-C | 24.73 | **50.04** (2.02x), runs 49.94-50.44 | 31.74 (1.28x) |

The slowest `supersonic` run against the fastest unmodded run was `1.89x` and `1.99x`.

**Expect about 2x, more on longer runs, and no guarantee.** Other runs of this engine on `terratonic` at radius 400 measured `2.15x` to `2.38x` (Xeon 6973P-C, and two [core scaling](#more-cores) runs on EPYC 7763). Results depend on the CPU, the run length, the modpack and [the other mods installed](#running-beside-other-speed-mods). One radius 2528 run of an earlier build (100,489 chunks, Terralith and Tectonic, EPYC 7763) finished at 37.61 chunks/s with no errors and at least 3.1 GB of heap free.

### Where the speed comes from: skipping cells, exactly

Terrain is computed in cells of 4x8x4 blocks. Before filling one, Concorde bounds the density over it from the values generation has already computed:

- **Proved air** (density below zero everywhere and no fluid can reach it): the cell is left empty.
- **Proved solid** (density above zero everywhere and no ore vein possible): the cell is written as the default block.
- **Anything else** is computed block by block, as before.

Nothing is estimated, so there is no height ceiling to guess. In the CI gate on Terralith + Tectonic this covered about 1.78 million air cells and 341,000 solid cells over 1,811 chunks. Separately, the water and lava search is skipped in regions that are provably dry.

Range values reported by other mods' density functions are not trusted: Tectonic's `invert` reports its input's range as its own, which would have made a proof wrong.

### When cells are not skipped

If another mod's mixin changes one of the classes that decide which block goes where (`NoiseChunk`, `Beardifier`, `Aquifer`, `DensityFunctions`, `CubicSpline`, `OreVeinifier`, `MaterialRuleList`, including classes nested in them), Concorde cannot know what was changed, so it computes everything. The log then says `[Concorde cells] not skipping cells: [...]`. A few patches whose code was read and found not to change results are allowed: Lithostitched (beardifier adaptation, `mapAll` memoisation), Noisium and Noisiumed (material rule chain, biome writes) and ModernFix (allocation and biome caching patches).

With skipping off, an earlier build measured `1.43x`-`1.49x`. Cells are also computed normally near structures that shape terrain, and in chunks that blend with chunks from an older version.

### What else is shortened, exactly

- **Structure starts** run on a thread of their own, one chunk at a time and in the order vanilla asks for them. In vanilla they run on the queue that hands out all other generation work, so one slow structure left the other cores waiting.
- **Surface painting** reads each 4x4x4 biome cell once per chunk. Where the eight cells around a block hold the same biome, it also skips vanilla's jittered search for the nearest one, which cannot change the answer there. If another mod hooks that search, every block goes through it as before.
- **Decoration** block reads reuse the last chunk looked up instead of finding it again for every block.
- **End islands:** vanilla samples noise 625 times per call to its island function; Concorde remembers the samples.

### Where the time goes now

Profiled in CI on 4 vCPUs: waiting on locks was close to zero and garbage collection about 1% of the run, so neither is what limits speed. The largest cost is Perlin noise sampling. In the modded End, structure starts are still one at a time and keep one core busy by themselves.

### The older height shortcut

`unsafeHeightShortcut=true` (default off; `/concorde toggle strictbanding`) stops computing above a guessed ceiling. **It can silently lose floating or detached terrain**, and it has not been benchmarked since cell skipping was added. Leave it off.

### The server thread no longer spins on unloads

When a chunk is due to unload but generation still needs it, vanilla puts the unload back on the queue it is draining. The server thread then goes round that queue until the tick runs out. Concorde looks at each such chunk once per tick instead (`calmUnloading`, `/concorde toggle unload`). In one A/B run (radius 400, Xeon 6973P-C, 3 reps) this took `supersonic` from 53.30 to 57.51 chunks/s (+8%) and CPU time per chunk from about 68 to 63 ms. A flushing save behaves as in vanilla.

**It also fixes a server that would not stop.** Stopping in the middle of a pregen could leave the server thread in that loop for good. In CI this happened in 4 of 10 stop-and-resume attempts without the fix, including one without Concorde installed, and in 0 of 32 with it.

### More cores

GitHub runners have only 2 physical cores, so anything above that is **an estimate, not a measurement**. From `.github/workflows/scaling.yml` (Terralith + Tectonic, radius 400, EPYC 7763, server pinned to N CPUs; the range of two separate workflow runs, each a median of 2):

| Measured, CPUs | Unmodded chunks/s | `supersonic` chunks/s | Ratio |
|---|---:|---:|---:|
| 1 | 6.6-6.7 | 13.7-14.1 | 2.05x-2.14x |
| 2 (two physical cores) | 9.1-9.8 | 19.7-21.1 | 2.14x-2.17x |
| 4 (two threads per core) | 15.9-17.2 | 37.1-37.9 | 2.15x-2.38x |

| Estimate, physical cores | Unmodded chunks/s | `supersonic` chunks/s |
|---|---:|---:|
| 4 | 20-27 | 63-68 |
| 6 | 20-34 | 80-93 |
| 8 | 20-38 | 93-115 |
| 16 | 20-42 | 121-176 |

The estimate keeps the busiest one-at-a-time resource serial, divides the rest across cores, matches the model to the 2-core measurement and applies the gain seen from two threads per core. The low figure assumes the serial part is twice as large as measured. It cannot see memory bandwidth, cache, clock drop or lock contention that only appears with many threads, so treat it as a ceiling to check, not a promise. The busiest serial step costs about 4 ms per chunk (server thread) against about 25 ms in unmodded (worldgen mailbox). `.github/scaling.py` also runs by hand in the dev container, if you have a bigger machine.

---

## Running Beside Other Speed Mods

Measured on a pre-release build of 1.1 with `terratonic`, radius 250, 2 reps, all on one runner (Xeon 8370C) except the Moonrise rows (EPYC 7763). Compare each row with `supersonic` on its own runner.

| Installed | Chunks/s | vs unmodded | What Concorde does |
|---|---:|---:|---|
| `supersonic` alone | 28.90 | 1.85x | |
| + zFastNoise | 29.31 | 1.88x | keeps its own noise fill and parallel stages |
| + Noisium | 29.39 | 1.88x | same |
| + Noisiumed | 28.87 | 1.85x | same |
| + Lithium (with ScalableLux) + ModernFix | 32.60 | 2.09x | same |
| + C2ME | 21.15 | 1.36x | **stands down**: C2ME alone measured 1.36x |
| `supersonic` alone (second runner) | 30.92 | 1.83x | |
| + Moonrise | 12.23 | 0.72x | **stands down**: Moonrise alone measured 0.64x |

- **zFastNoise, Noisium, Noisiumed, Lithium, ModernFix:** Concorde was as fast as alone, or faster, within run-to-run noise. Nothing has to be paired with anything.
- **C2ME and Moonrise: not compatible for speed.** Each replaces the whole chunk system, so Concorde turns off its own parallel stages and noise fill and you get their speed. On these 4 vCPU runners that is slower than Concorde alone. Use one or the other.
- **Create:** parallel stages stay on. Measured on one EPYC 9V45 runner (`terratonic`, radius 300, 2 reps): `supersonic` 59.92 chunks/s alone and 57.66 with Create. With the old restriction it was 59.13 and 52.55.
- **ChunkOpt, Polycore, ZeroSeek, FastChunkGen, Sleepium, Valkyrien Skies 2, Cubic Chunks** still turn parallel stages off. That costs speed; it has not been measured, or checked whether it is needed.

**Terrain with these mods.** The terrain gate generates each set of companions with and without Concorde. Adding Concorde changed no block, biome, heightmap or structure. Noisium and Noisiumed by themselves did differ from unmodded in the test pack (some biomes and surface blocks over 810 chunks), and Concorde keeps whatever they produce.

---

## How It Compares

Scores are out of 100, higher is better. **Measured** rows come from CI runs (4 vCPUs). **Judgment** rows are opinions based on each project's published claims and design, not on tests here. Concorde and C2ME were re-measured for 1.1; the other columns come from runs against an earlier build.

| Aspect | Basis | Concorde | C2ME | Noisiumed | zFastNoise | Lithium | Moonrise |
|---|---|---:|---:|---:|---:|---:|---:|
| Pregen speed, 4 vCPU | Measured | 100 | 64 | 53 | 53 | 55 | 35 |
| Smoothness (longest stall) | Measured | 98 | 100 | 51 | 47 | 46 | 35 |
| Memory allocated per chunk | Estimated from GC logs | 97 | 98 | 51 | 44 | 70 | 70 |
| World size on disk | Measured | 68 | 100 | 70 | 70 | 70 | 70 |
| Vanilla parity | Judgment (Concorde tested) | 85 | 85 | 75 | 80 | 95 | 85 |
| Mod compatibility | Judgment | 75 | 70 | 80 | 75 | 95 | 60 |
| Scaling past 4 cores | Judgment (Concorde estimated) | 60 | 95 | 40 | 40 | 40 | 85 |
| Track record | Judgment | 20 | 85 | 65 | 55 | 98 | 75 |

Measured rows are relative to the best result (100), each taken against Concorde or unmodded on the same runner: speed is `vs unmodded`, stalls are the longest gap between finished chunks (Concorde 4.0-4.4 s, C2ME 3.8-4.4 s, unmodded 7.8-8.1 s), memory is memory reclaimed by the garbage collector divided by chunks per second (rough; Concorde 15-17 MB per chunk, C2ME 14-18, unmodded 27-35), disk is the size of the region files.

- **Lacking against C2ME:** world size on disk (C2ME's region files were about a third smaller; Concorde's are about 2% larger than unmodded) and, by its authors' figures (about 11x at 16 threads), scaling on many cores.
- **Lacking against Lithium:** mod compatibility and years of use.
- **Moonrise** used about 1.3 of the 4 vCPUs at its default settings, which is why it scored low here. It may do much better on larger machines.

Speed claims by other projects: [C2ME](https://modrinth.com/mod/c2me-fabric), [Noisium](https://modrinth.com/mod/Noisium), [zFastNoise](https://www.curseforge.com/minecraft/mc-mods/zfastnoise), [Moonrise](https://modrinth.com/mod/moonrise-opt).

---

## Parity and Safety

### Terrain gate
`.github/workflows/terrain-gate.yml` runs on every source change (and by default before each manual benchmark). On a fixed seed it generates ten 9x9-chunk patches with unmodded (twice), `subsonic` and `supersonic` (three times), with four mod sets:
- **Structures:** Terralith, Tectonic, Lithostitched, CTOV, When Dungeons Arise, Repurposed Structures, Dungeons & Taverns and Create, then `supersonic` again beside zFastNoise + Lithium + ModernFix, Noisiumed + Lithium + ModernFix, and Noisium + ModernFix. It also stops the server twice in the middle of a 2,401-chunk pregen, resumes it, and compares the result with unmodded, leaving out the chunks that touch a few ocean structures: their seagrass and waterlogging depend on generation order, and unmodded differs from itself there when the order changes. Whether any unload has to wait there depends on the machine (CI runs have ranged from none to about 10,000), so the report says how many were put off; a run with none does not cover the deferral.
- **Biomes:** Terralith, Tectonic, Lithostitched, Biomes O' Plenty (with TerraBlender), Towns and Towers, YUNG's Better Dungeons and YUNG's Better Strongholds.

- **Nether:** Amplified Nether, YUNG's Better Nether Fortresses, Biomes O' Plenty and Lithostitched, including the stop and resume. BetterNether is left out because its nether city places sculk differently on every unmodded run.
- **End:** Nullscape, YUNG's Better End Island, BetterEnd, Dungeons & Taverns, Biomes O' Plenty and Lithostitched, including the stop and resume. BetterEnd places some blocks differently on every unmodded run, so chunks that two unmodded runs disagree on, and blocks swapped the same way elsewhere, are not judged there.

It fails on any difference in block states, biomes, heightmaps or structure data, a missing chunk, a bad palette, a density-compiler self-test failure, a parallel step error, or a server that does not stop.

### Decoration check
`.github/workflows/decoration-check.yml` (run by hand) keeps decoration features on and generates 1,734 chunks per run with the gate's mod list: unmodded four times, `supersonic` three times, plus two controls. It failed nothing on 2027-01-01 (Create included): no new log errors, no missing chunks, and no block type's total outside unmodded variation (289 types).

Positions differ more than between unmodded runs, because decoration depends on the order chunks are decorated in. Counted on positions where three unmodded runs agree:

| Run | Positions changed |
|---|---:|
| Unmodded | 55,689 |
| `subsonic` | 68,539 |
| `supersonic` (three runs) | 121,992 - 150,748 |
| Unmodded, chunks requested in another order | 268,289 |

So `supersonic` does not reproduce unmodded decoration position for position, but stays well inside what changing the generation order does. The most common swaps are the same kinds as in the reordered run (which of two overlapping blobs was placed first).

**Not covered by the gate**
- **Decoration features** (trees, ores, vegetation) are removed for the comparison, because two unmodded servers already differ with them on. The decoration check above covers totals and errors, not exact positions.
- **Mineshafts**, vanilla and modded, are removed from the strict cases. A spider corridor remembers whether it has placed its spawner, which changes the random numbers later chunks draw, so the result depends on which chunk is decorated first. Unmodded has the same dependence; Repurposed Structures' ocean mineshafts differed between two unmodded runs. The gate reports the vanilla case without failing. Use `subsonic` if you need it to match.
- **Scheduled block ticks** are reported but not judged: they differ between unmodded runs too.
- **Block entity contents** are reported but not judged. In the stop-and-resume area one trial spawner differs between two unmodded runs.
- One seed for each dimension.
- The large server list above was run through the gate by hand with the current build: everything matched unmodded, including stopping and resuming, except the sculk in one ancient city in one of three `supersonic` runs. Unmodded produces that same alternative when the chunks are requested in another order.
- Modpacks other than the ones above. Test yours before trusting it with a world you care about.
- Features from other mods that keep static mutable state could misbehave under parallel `FEATURES`. The decoration check exercises only the mods listed above, and a rare race could escape it.

### New in 1.1
First release.

**Since the jar published on 2026-12-31**
- Faster modded End and Nether (see [benchmarks](#version-11-2027-01-01-five-kinds-of-world)): structure starts on their own thread, remembered End island noise, cheaper biome lookups in surface painting, fewer chunk lookups in decoration, and three vanilla loops without per-block allocations.
- The compiled density functions' self-test no longer raises a false alarm on `flat_cache` in modded Nether and End worlds.
- The terrain gate checks the Nether and the End.
- `RandomState.router()` returns vanilla's router to other mods again; only world generation itself is handed the compiled one.
- The base height cache is gone (`baseHeightCache` in an old config is ignored). On the large list above under 1% of lookups hit it.
- Together these let Streams Reflowing keep its stream-planning shortcut.

**Already in that jar**
- Exact cell skipping (air and solid) and the dry-region water/lava shortcut. Skips read structure terrain shaping from the beardifier itself, including pieces that supply their own box.
- The server thread no longer spins on chunk unloads, and stopping mid-pregen no longer hangs (see [above](#the-server-thread-no-longer-spins-on-unloads)).
- Default `deflate` level is now 6, as in vanilla. A config still holding the old default of 1 is moved to 6 once.
- Keeps its own noise fill and parallel stages beside zFastNoise, Noisium, Noisiumed and Create. Before, pairing was slower than Concorde alone.
- Lithostitched, ModernFix and Noisium patches that do not change results no longer switch cell skipping off.
- C2ME and Moonrise no longer take turns placing structures because of a Concorde lock.
- Fixed edge cases that unusual mods or datapacks could turn into terrain differences: untrusted density ranges in `min`/`max` and the upper-air proof, `cache_2d` over height-dependent input, custom fluid pickers, `cave_air`/`void_air`, and patches to nested classes.
- With Lithium, section block counts are rebuilt after direct writes.

### Likely next targets
1. Measure many cores on real hardware.
2. Perlin sampling, the largest cost in the terrain stage.
3. Structure starts on more than one thread, the limit in structure-heavy End worlds. It needs other mods' structure code to be safe to run side by side, which nothing guarantees.

---

## Compatibility & Automatic Yielding

Concorde uses `IMixinConfigPlugin` to yield overlapping hooks automatically (check `/concorde diag` or `/concorde stats` for `par=ACTIVE` vs `par=YIELDED(<reason>)`). Only the mods in the terrain gate have been checked with the current build; the other rows describe what the code does. A mod can also run fine here and still switch [cell skipping](#when-cells-are-not-skipped) off.

| Mod(s) | Behavior |
|---|---|
| Terralith, Tectonic, CTOV, WDA, Repurposed Structures, Dungeons & Taverns | Supported — covered by the terrain gate |
| Lithostitched | Supported — covered by the terrain gate; Concorde yields `JigsawLayoutMixin` to it |
| TerraBlender, Biomes O' Plenty, Towns & Towers, YUNG's Better Dungeons & Strongholds | Supported — covered by the terrain gate |
| YUNG's Better Caves | Expected to work (a benchmark preset exists); not tested for this release |
| ScalableLux / Starlight | Supported — yields `ChunkAccessLightMixin` |
| Lithium / Radium / Canary / Harium | Supported — disables unchecked palette writes |
| Structure Layout Optimizer / ThreeDash | Supported — yields `JigsawLayoutMixin` & `StructureTemplateMixin` |
| zFastNoise / Noisium / Noisiumed | Supported — [measured](#running-beside-other-speed-mods); Concorde keeps its own noise fill and parallel stages |
| NoiseBoost / WGAccel | Not tested — Concorde yields its noise hooks to them and keeps parallel stages |
| FastNoise (mod id `fastnoise`) | Not tested — yields noise hooks and parallel stages |
| C2ME / Moonrise | **Not compatible for speed** — Concorde stands down; see [above](#running-beside-other-speed-mods) |
| ChunkOpt / FastChunkGen / Sleepium / Polycore / ZeroSeek | Not tested — yields overlapping noise, light, IO, structure sync and parallel hooks |
| Create | Supported — covered by the terrain gate and the decoration check |
| Streams Reflowing | Supported ([measured](#the-streams-reflowing-fix-2026-12-31-on-a-large-server-mod-list)); the 1.1 jar published 12-31 slowed it down |
| Valkyrien Skies 2 / Cubic Chunks / Immersive Portals | Auto-yields noise and parallel hooks |

---

## Commands (OP level 2)

- `/concorde stats` | `/concorde stats reset` — internal module metrics & active `par=` status (`airCells`/`solidCells`: cells skipped as proved air or solid; `intvOk`/`avgCeil`: chunks where upper air was proved, and the average ceiling; `spireExt`: shortcut ceiling extensions)
- `/concorde cps` — live trailing-10s CPS, total chunks, profile & parallel status
- `/concorde diag` — active mod yields, `SurfaceCompiler`, `PlacementStreams`, and `ParallelMailbox` state
- `/concorde profile <subsonic|supersonic>` — switch mode and clear non-locking caches
- `/concorde threads <0..64>` — set `parallelMaxThreads` (`0` = auto, takes effect next start/recycle)
- `/concorde stages [on|off|reset]` — diagnostic `ChunkStatus` profiler *(keep OFF during CPS benchmarks)*
- `/concorde compression <server|deflate|lz4>` — defaults to **`server`** (respects `server.properties` `region-file-compression`!)
- `/concorde deflatelevel <1..9>` — zlib level for pooled `deflate` (`6` default, as in vanilla; lower is a little faster and writes larger files)
- `/concorde toggle <module>` — toggle individual modules live (`unload` for calm unloading)
- `/concorde reload` — reload config and clear caches (preserves active parallel tickets)

---

## Suggested Java 21 JVM Flags

Starting points only; the benchmarks above use G1 with `-Xms6G -Xmx6G`, and these variants were not re-measured.

**Headless Pregen (`0` players, throughput priority):**
```text
-Xms6G -Xmx6G -XX:+UseParallelGC -XX:+AlwaysPreTouch -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -XX:NewRatio=2 -XX:SurvivorRatio=8
```
*(Or G1GC at `6G`: `-XX:+UseG1GC -XX:G1HeapRegionSize=4M -XX:MaxGCPauseMillis=250 -XX:InitiatingHeapOccupancyPercent=35 -XX:G1ReservePercent=15`. Use `8M` at `8–12G`.)*

**Live SMP with Players (50ms tick budget):**
```text
-Xms8G -Xmx8G -XX:+UseG1GC -XX:+AlwaysPreTouch -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -XX:+UnlockExperimentalVMOptions -XX:MaxGCPauseMillis=100 -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCCountTarget=4 -XX:G1MixedGCLiveThresholdPercent=90 -XX:G1RSetUpdatingPauseTimePercent=5 -XX:MaxTenuringThreshold=1 -XX:SurvivorRatio=32
```
*(For `12G–24G+` / `8+` core live servers on JDK 21, `-XX:+UseZGC -XX:+ZGenerational` gives sub-ms pauses.)*

---

## License
All Rights Reserved - see `LICENSE`.
