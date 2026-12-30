# Folio's Chunk Concorde (`v1.1.1`)

Standalone, pure-JVM worldgen and pregeneration accelerator for **Minecraft 1.21.1 / NeoForge 21.1.268 / Java 21**.

- **Zero native dependencies** (no JNI, Rust, OpenCL, or Java 22+/25 requirement)
- **Zero C2ME dependency**
- **Standard vanilla `.mca` saves** — zero custom chunk NBT, safe to install and uninstall
- **Zero tick skipping** — does not pause farms, spawners, or contraptions at 0 players
- **Terrain checked in CI** — with decoration features and mineshafts switched off, both modes match unmodded block for block (see [Parity and Safety](#parity-and-safety) for what that leaves out)

---

## Two Modes

| Mode | Description | When to Use |
|---|---|---|
| **`supersonic`** *(default)* | All single-thread optimizations + conflict-aware parallel `SURFACE`, `CARVERS`, and `FEATURES` stage DAG with live autosave protection | Multi-core servers (`>= 2` cores, `>= 2.5 GiB` heap) and pregeneration |
| **`subsonic`** | Single-thread optimizations only (deterministic owner execution) | Low-core/low-RAM hosts or strict single-thread troubleshooting |

Switch live or in `config/folioschunkconcorde.properties`:
- `/concorde profile supersonic`
- `/concorde profile subsonic`

> **Upgrading from v6/v7 `geosleep` or `turbo`?**
> `geosleep`, `turbo`, and `exact` were retired in `v1.0.0`. If you have an existing world generated with v6/v7 `geosleep`/`turbo`, **run `/concorde wakeall` on v7 and save first** before updating to `v1.0.0` — otherwise previously sleeping chunks will remain solid stone/deepslate underground. Legacy profile names in config automatically migrate (`safe_dag`/`parallel` → `supersonic`; `safe`/`exact`/`geosleep`/`turbo` → `subsonic`).

---

## Benchmarks

Full-run chunks per second (`measured_chunks / wall_clock_seconds`), median of 3 reps, each compared only with unmodded on the **same runner**. GitHub runners have 4 vCPUs but different CPU models, so absolute CPS is not comparable between rows.

**Protocol:** `.github/workflows/bench.yml` with `radius=300` (1,521 chunks), warmup excluded, cold JVM per run, interleaved reps, fixed seed, `-Xms6G -Xmx6G` G1.

### Version 1.1.0 (2026-12-29), default settings

| Suite | CPU | Unmodded | `supersonic` | C2ME |
|---|---|---:|---:|---:|
| `terratonic` | EPYC 9V74 | 22.36 | **43.40** (1.94x) | 30.21 (1.35x) |
| `mega_structures` | EPYC 9V45 | 28.70 | **54.98** (1.92x) | 38.02 (1.32x) |
| `terratonic` | Xeon 6975P-C | 25.74 | **49.17** (1.91x) | 33.23 (1.29x) |

**About 1.9x-2x, not a guaranteed 2x.** Four runs of the same skip engine on 2026-12-28 measured `1.98x`-`2.16x`. The only repeat on the same CPU model was 43.86 then and 43.40 now (EPYC 9V74, `terratonic`). The slowest `supersonic` rep against the fastest unmodded rep of the same run was `1.62x`-`1.86x` today. Shorter runs score lower (`1.83x`-`1.85x` at radius 250). Results depend on the CPU, the modpack and [the other mods installed](#running-beside-other-speed-mods). One radius 2528 run (100,489 chunks, `custom` suite with Terralith and Tectonic, EPYC 7763) finished at 37.61 chunks/s with no errors and at least 3.1 GB of heap free. It had no unmodded run beside it. `subsonic` speed and more than 4 vCPUs have not been measured with this build.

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

### The older height shortcut

`unsafeHeightShortcut=true` (default off; `/concorde toggle strictbanding`) stops computing above a guessed ceiling. **It can silently lose floating or detached terrain**, and it has not been benchmarked since cell skipping was added. Leave it off.

---

## Running Beside Other Speed Mods

Measured with `terratonic`, radius 250, 2 reps, all on one runner (Xeon 8370C) except the Moonrise rows (EPYC 7763). Compare each row with `supersonic` on its own runner.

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
- **Create:** parallel stages stay on since 1.1.1. Measured on one EPYC 9V45 runner (`terratonic`, radius 300, 2 reps): `supersonic` 59.92 chunks/s alone and 57.66 with Create. With the old restriction it was 59.13 and 52.55.
- **ChunkOpt, Polycore, ZeroSeek, FastChunkGen, Sleepium, Valkyrien Skies 2, Cubic Chunks** still turn parallel stages off. That costs speed; it has not been measured, or checked whether it is needed.

**Terrain with these mods.** The terrain gate generates each set of companions with and without Concorde. Adding Concorde changed no block, biome, heightmap or structure. Noisium and Noisiumed by themselves did differ from unmodded in the test pack (some biomes and surface blocks over 810 chunks), and Concorde keeps whatever they produce.

---

## How It Compares

Scores are out of 100, higher is better. **Measured** rows come from CI runs (4 vCPUs). **Judgment** rows are opinions based on each project's published claims and design, not on tests here.

| Aspect | Basis | Concorde | C2ME | Noisiumed | zFastNoise | Lithium | Moonrise |
|---|---|---:|---:|---:|---:|---:|---:|
| Pregen speed, 4 vCPU | Measured | 100 | 70 | 53 | 53 | 55 | 35 |
| Smoothness (longest stall) | Measured | 100 | 100 | 51 | 47 | 46 | 35 |
| Memory allocated per chunk | Estimated from GC logs | 65 | 100 | 51 | 44 | 70 | 70 |
| World size on disk | Measured | 66 | 100 | 70 | 70 | 70 | 70 |
| Vanilla parity | Judgment (Concorde tested) | 85 | 85 | 75 | 80 | 95 | 85 |
| Mod compatibility | Judgment | 70 | 70 | 80 | 75 | 95 | 60 |
| Scaling past 4 cores | Judgment | 40 | 95 | 40 | 40 | 40 | 85 |
| Track record | Judgment | 20 | 85 | 65 | 55 | 98 | 75 |

Measured rows are relative to the best result (100), each taken against Concorde or unmodded on the same runner: speed is `vs unmodded` (Concorde's 1.83x-1.94x in the same run = 100), stalls are the longest gap between finished chunks, memory is memory reclaimed by the garbage collector divided by chunks per second (rough), disk is the size of the region files. Every mod was run alone.

- **Lacking against C2ME:** memory (about 22-28 MB allocated per chunk against 14-17 MB; unmodded 23-28 MB), disk size (C2ME's region files were about a third smaller than Concorde's, and Concorde's about 7% larger than unmodded because it uses a faster compression level) and, by its authors' figures (about 11x at 16 threads), scaling on many cores, which is untested here. An earlier version of this file reported disk sizes as memory allocation; that was wrong.
- **Lacking against Lithium:** mod compatibility and years of use.
- **Moonrise** used about 1.3 of the 4 vCPUs at its default settings, which is why it scored low here. It may do much better on larger machines.

Speed claims by other projects: [C2ME](https://modrinth.com/mod/c2me-fabric), [Noisium](https://modrinth.com/mod/Noisium), [zFastNoise](https://www.curseforge.com/minecraft/mc-mods/zfastnoise), [Moonrise](https://modrinth.com/mod/moonrise-opt).

---

## Parity and Safety

### Terrain gate
`.github/workflows/terrain-gate.yml` runs on every source change (and by default before each manual benchmark). On a fixed seed it generates ten 9x9-chunk patches with unmodded (twice), `subsonic` and `supersonic` (three times), with Terralith, Tectonic, Lithostitched, CTOV, When Dungeons Arise, Repurposed Structures, Dungeons & Taverns and Create. It then repeats `supersonic` beside zFastNoise + Lithium + ModernFix, Noisiumed + Lithium + ModernFix, and Noisium + ModernFix. It fails on any difference in block states, biomes, heightmaps or structure data, a missing chunk, a bad palette, a density-compiler self-test failure, or a parallel step error.

### Decoration check
`.github/workflows/decoration-check.yml` (run by hand) keeps decoration features on and generates 1,734 chunks per run with the gate's mod list: unmodded four times, `supersonic` three times, plus two controls. It failed nothing on 2026-12-30 (Create included): no new log errors, no missing chunks, and no block type's total outside unmodded variation (289 types).

Positions differ more than between unmodded runs, because decoration depends on the order chunks are decorated in. Counted on positions where three unmodded runs agree:

| Run | Positions changed |
|---|---:|
| Unmodded | 65,102 |
| `subsonic` | 80,935 |
| `supersonic` (three runs) | 122,779 - 146,430 |
| Unmodded, chunks requested in another order | 274,874 |

So `supersonic` does not reproduce unmodded decoration position for position, but stays well inside what changing the generation order does. The most common swaps are the same kinds as in the reordered run (which of two overlapping blobs was placed first).

**Not covered by the gate**
- **Decoration features** (trees, ores, vegetation) are removed for the comparison, because two unmodded servers already differ with them on. The decoration check above covers totals and errors, not exact positions.
- **Mineshafts**, vanilla and modded, are removed from the strict cases. A spider corridor remembers whether it has placed its spawner, which changes the random numbers later chunks draw, so the result depends on which chunk is decorated first. Unmodded has the same dependence; Repurposed Structures' ocean mineshafts differed between two unmodded runs. The gate reports the vanilla case without failing. Use `subsonic` if you need it to match.
- **Scheduled block ticks** are reported but not judged: they differ between unmodded runs too.
- Only the Overworld, on one seed. No save/reload test.
- Modpacks other than the one above. Test yours before trusting it with a world you care about.
- Features from other mods that keep static mutable state could misbehave under parallel `FEATURES`. The decoration check exercises only the mods listed above, and a rare race could escape it.

### New in 1.1.1 (2026-12-30)
- Create no longer turns parallel stages off. Create patches nothing in world generation, and the terrain gate and decoration check now include it (Create 6.0.10).

### New in 1.1.0 (2026-12-29)
- Concorde keeps its own noise fill and parallel stages beside zFastNoise, Noisium and Noisiumed. Before, pairing them was slower than Concorde alone.
- Lithostitched, ModernFix and Noisium patches that do not change results no longer switch cell skipping off.
- C2ME and Moonrise no longer take turns placing structures because of a Concorde lock.
- Added exact cell skipping (air and solid) and the dry-region water/lava shortcut.
- Skips read structure terrain shaping from the beardifier itself, including pieces that supply their own box.
- Fixed edge cases that unusual mods or datapacks could turn into terrain differences: untrusted density ranges in `min`/`max` and the upper-air proof, `cache_2d` over height-dependent input, custom fluid pickers, `cave_air`/`void_air`, and patches to nested classes.
- With Lithium, section block counts are rebuilt after direct writes.

### Likely next targets
1. Reduce allocation in the noise and surface stages.
2. Perlin sampling, now the largest cost in the terrain stage.
3. Measure more than 4 cores.

---

## Compatibility & Automatic Yielding

Concorde uses `IMixinConfigPlugin` to yield overlapping hooks automatically (check `/concorde diag` or `/concorde stats` for `par=ACTIVE` vs `par=YIELDED(<reason>)`). Only the mods in the terrain gate have been checked with the current build; the other rows describe what the code does. A mod can also run fine here and still switch [cell skipping](#when-cells-are-not-skipped) off.

| Mod(s) | Behavior |
|---|---|
| Terralith, Tectonic, CTOV, WDA, Repurposed Structures, Dungeons & Taverns | Supported — covered by the terrain gate |
| Lithostitched | Supported — covered by the terrain gate; Concorde yields `JigsawLayoutMixin` to it |
| TerraBlender, Biomes O' Plenty, Towns & Towers, YUNG's Better Caves | Expected to work (benchmark presets exist); not re-tested since these changes |
| ScalableLux / Starlight | Supported — yields `ChunkAccessLightMixin` |
| Lithium / Radium / Canary / Harium | Supported — disables unchecked palette writes |
| Structure Layout Optimizer / ThreeDash | Supported — yields `JigsawLayoutMixin` & `StructureTemplateMixin` |
| zFastNoise / Noisium / Noisiumed | Supported — [measured](#running-beside-other-speed-mods); Concorde keeps its own noise fill and parallel stages |
| NoiseBoost / WGAccel | Not tested — Concorde yields its noise hooks to them and keeps parallel stages |
| FastNoise (mod id `fastnoise`) | Not tested — yields noise hooks and parallel stages |
| C2ME / Moonrise | **Not compatible for speed** — Concorde stands down; see [above](#running-beside-other-speed-mods) |
| ChunkOpt / FastChunkGen / Sleepium / Polycore / ZeroSeek | Not tested — yields overlapping noise, light, IO, structure sync and parallel hooks |
| Create | Supported since 1.1.1 — covered by the terrain gate and the decoration check |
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
- `/concorde deflatelevel <1..9>` — zlib level for pooled `deflate` (`1` default; ~`+1.3–1.5 KB/c` vs vanilla `@6` on `terratonic`)
- `/concorde toggle <module>` — toggle individual modules live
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
