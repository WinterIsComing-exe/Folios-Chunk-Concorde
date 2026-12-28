# Folio's Chunk Concorde (`v1.0.1`)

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

### Current build (2026-12-28), default settings

| Suite | CPU | Unmodded | `supersonic` | C2ME |
|---|---|---:|---:|---:|
| `terratonic` | EPYC 7763 | 17.62 | **35.12** (1.99x) | 25.23 (1.43x) |
| `terratonic` | EPYC 9V74 | 22.20 | **43.86** (1.98x) | 31.26 (1.41x) |
| `mega_structures` | EPYC 9V74 | 19.50 | **42.14** (2.16x) | 30.19 (1.55x) |
| `mega_structures` | Xeon 6973P-C | 23.68 | **47.29** (2.00x) | 30.18 (1.27x) |

**About 2x, not a guarantee.** The slowest `supersonic` rep against the fastest unmodded rep of the same run was `1.88x`–`1.93x`. Results depend on the CPU, the modpack and the mods listed under [When cells are not skipped](#when-cells-are-not-skipped). `subsonic`, larger radii and more than 4 vCPUs have not been measured with this build.

### Where the speed comes from: skipping cells, exactly

Terrain is computed in cells of 4x8x4 blocks. Before filling one, Concorde bounds the density over it from the values generation has already computed:

- **Proved air** (density below zero everywhere and no fluid can reach it): the cell is left empty.
- **Proved solid** (density above zero everywhere and no ore vein possible): the cell is written as the default block.
- **Anything else** is computed block by block, as before.

Nothing is estimated, so there is no height ceiling to guess. In the CI gate on Terralith + Tectonic this covered about 1.78 million air cells and 341,000 solid cells over 1,811 chunks. Separately, the water and lava search is skipped in regions that are provably dry.

Range values reported by other mods' density functions are not trusted: Tectonic's `invert` reports its input's range as its own, which would have made a proof wrong.

### When cells are not skipped

If another mod's mixin changes one of the classes that decide which block goes where (`NoiseChunk`, its interpolator, `Beardifier`, `Aquifer`, `OreVeinifier`, `MaterialRuleList`), Concorde cannot know what was changed, so it computes everything. The log then says `[Concorde cells] not skipping cells: [...]`. The Lithostitched beardifier mixin is checked and allowed.

With skipping off, the same build measured `1.49x` (`terratonic`, C2ME `1.34x`) and `1.43x` (`mega_structures`, C2ME `1.34x`). Cells are also computed normally near structures that shape terrain, and in chunks that blend with chunks from an older version.

### The older height shortcut

`unsafeHeightShortcut=true` (default off; `/concorde toggle strictbanding`) stops computing above a guessed ceiling. **It can silently lose floating or detached terrain**, and it has not been benchmarked since cell skipping was added. Leave it off.

---

## How It Compares

Scores are out of 100, higher is better. **Measured** rows come from the CI runs above (4 vCPUs, two modpack suites). **Judgment** rows are opinions based on each project's published claims and design, not on tests here.

| Aspect | Basis | Concorde | C2ME | Noisiumed | zFastNoise | Lithium | Moonrise |
|---|---|---:|---:|---:|---:|---:|---:|
| Pregen speed, 4 vCPU | Measured | 100 | 69 | 49 | 49 | not run | not run |
| Smoothness (longest stall) | Measured | 85 | 87 | not re-run | not re-run | not run | not run |
| Memory allocated per chunk | Measured | 57 | 90 | not re-run | not re-run | not run | not run |
| CPU time per chunk | Measured | 88 | 88 | not re-run | not re-run | not run | not run |
| Vanilla parity | Judgment (Concorde tested) | 85 | 85 | 90 | 80 | 95 | 85 |
| Mod compatibility | Judgment | 65 | 70 | 80 | 75 | 95 | 60 |
| Scaling past 4 cores | Judgment | 40 | 95 | 40 | 40 | 40 | 85 |
| Track record | Judgment | 20 | 85 | 65 | 55 | 98 | 75 |

Speed is scaled so the fastest result here (about 2.03x, the average of the four Concorde medians) is 100. Noisiumed and zFastNoise were measured on an earlier build at `0.98x`–`1.02x`.

**Against C2ME on these runners**
- **Speed:** Concorde was ahead in all four runs.
- **CPU time per chunk:** about the same (77–104 ms against 81–101 ms). Concorde finishes sooner because it keeps about 3.6 of 4 vCPUs busy, C2ME about 2.5.
- **Stalls:** about the same (longest gaps 3.5–4.9 s against 3.4–4.6 s).
- **Allocation:** C2ME is better. Concorde allocates about 48 MB per chunk against about 31 MB (unmodded: about 45 MB).
- **Many cores:** untested here. C2ME's authors publish about 11x at 16 threads.

Speed claims by other projects: [C2ME](https://modrinth.com/mod/c2me-fabric), [Noisium](https://modrinth.com/mod/Noisium), [zFastNoise](https://www.curseforge.com/minecraft/mc-mods/zfastnoise), [Moonrise](https://modrinth.com/mod/moonrise-opt).

### Companion mods
ScalableLux and Lithium are handled by the yields below. Their speed effect with the current build has not been measured.

---

## Parity and Safety

### Terrain gate
`.github/workflows/terrain-gate.yml` runs on every source change (and by default before each manual benchmark). On a fixed seed it generates ten 9x9-chunk patches with unmodded (twice), `subsonic` and `supersonic` (three times), with Terralith, Tectonic, Lithostitched, CTOV, When Dungeons Arise, Repurposed Structures and Dungeons & Taverns. It fails on any difference in block states, biomes, heightmaps or structure data, a missing chunk, a bad palette, a density-compiler self-test failure, or a parallel step error.

**Not covered**
- **Decoration features** (trees, ores, vegetation) are removed for the comparison, because two unmodded servers already differ with them on.
- **Mineshafts**, vanilla and modded, are removed from the strict cases. A spider corridor remembers whether it has placed its spawner, which changes the random numbers later chunks draw, so the result depends on which chunk is decorated first. Unmodded has the same dependence; Repurposed Structures' ocean mineshafts differed between two unmodded runs. The gate reports the vanilla case without failing. Use `subsonic` if you need it to match.
- **Scheduled block ticks** are reported but not judged: they differ between unmodded runs too.
- Only the Overworld, on one seed. No save/reload test.
- Modpacks other than the one above. Test yours before trusting it with a world you care about.
- Features from other mods that keep static mutable state could misbehave under parallel `FEATURES`; that cannot be checked from here.

### Changed on 2026-12-28
- Added exact cell skipping (air and solid) and the dry-region water/lava shortcut.
- Skips read structure terrain shaping from the beardifier itself, including pieces that supply their own box.
- Vanilla `min`/`max` are no longer compiled when the second argument's range comes from mod code.

### Fixed on 2026-12-27
- The project did not compile; a stage cache that could lose data was removed.
- Fluid post-processing, the jigsaw cache key and fast Perlin noise now match vanilla.
- Density-function subtrees are now compiled; a `ShiftB` sampling error that this exposed is fixed, and compiled functions are self-tested on 256 points.
- Structure placement runs one chunk at a time, and the structure template palette cache is thread-safe.
- The flat biome index was removed: no measurable gain, and ties could resolve differently.
- The `strictIntervalBanding` config key is no longer read.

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
| **zFastNoise** | Yields noise/router mixins, keeps parallel stages |
| Noisium / Noisiumed / FastNoise / NoiseBoost / WGAccel | Auto-yields overlapping noise (and `Noisium*` yields parallel stages) |
| C2ME / Moonrise / ChunkOpt / FastChunkGen / Sleepium / Polycore / ZeroSeek | Auto-yields overlapping noise, light, IO, structure sync, and parallel hooks |
| Create | `supersonic` currently auto-yields to `subsonic` (`par=YIELDED(mod:create)`) pending CI verification with Create 6.0.x |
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
