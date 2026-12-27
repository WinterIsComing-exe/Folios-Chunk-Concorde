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

**Protocol:** cold JVM per run, interleaved reps, Overworld centre `(15000,15000)`, warmup `r=128` (excluded), measured `r=400` (2,601 chunks), `seed=123456789`, Chunky 1.4.23 (`maxWorkingCount=50`), `-Xms6G -Xmx6G` G1.

### Current build (2026-12-27)

| Suite | CPU | Unmodded | `supersonic` (default) | `supersonic` + `unsafeHeightShortcut` | C2ME |
|---|---|---:|---:|---:|---:|
| `terratonic` | Xeon 8370C | 15.71 | **23.33** (1.49x) | **35.97** (2.29x) | 23.38 (1.49x) |
| `mega_structures` | Xeon 6975P-C | 22.90 | **33.64** (1.47x) | **50.07** (2.19x) | 33.00 (1.44x) |

Slowest rep against the fastest unmodded rep: default `1.38x` in both suites; with the shortcut `2.14x` and `2.11x`.

A second default-settings run on `terratonic` (EPYC 9V74) measured `1.68x` for `supersonic` and `1.50x` for C2ME. In earlier runs the same day, Noisiumed and zFastNoise, each installed alone, measured `0.98x`–`1.02x` on both suites. `subsonic` has not been re-measured since these changes.

### The height shortcut (off by default)

To get **2.1x or more** on these two suites, set this in `config/folioschunkconcorde.properties`:

```text
unsafeHeightShortcut=true
```

It stops computing terrain 16–24 blocks above the estimated surface, and computes the rest of the column only if blocks reach that ceiling. That is a guess, not a proof: **floating or detached terrain higher up can be silently lost.** In the CI gate (405 chunks) it matched unmodded exactly, which is a small sample. Test it on your own modpack before using it on a world you care about. `/concorde toggle strictbanding` flips the same setting.

Earlier README figures (up to `1.99x`, and the `v1.0.0` table) have been removed: the old default had this shortcut on, and they predate the fixes below.

---

## How It Compares

Scores are out of 100, higher is better. **Measured** rows come from the CI runs above (4 vCPUs, two modpack suites). **Judgment** rows are opinions based on each project's published claims and design, not on tests here.

| Aspect | Basis | Concorde (default) | C2ME | Noisiumed | zFastNoise | Lithium | Moonrise |
|---|---|---:|---:|---:|---:|---:|---:|
| Pregen speed, 4 vCPU | Measured | 68 | 65 | 45 | 45 | not run | not run |
| Smoothness (longest stall) | Measured | 60 | 90 | 40 | 40 | not run | not run |
| Memory allocated per chunk | Measured | 60 | 90 | 35 | 30 | not run | not run |
| Vanilla parity | Judgment (Concorde tested) | 80 | 85 | 90 | 80 | 95 | 85 |
| Mod compatibility | Judgment | 65 | 70 | 80 | 75 | 95 | 60 |
| Scaling past 4 cores | Judgment | 40 | 95 | 40 | 40 | 40 | 85 |
| Track record | Judgment | 20 | 85 | 65 | 55 | 98 | 75 |

Speed is scaled so the best measured result (Concorde with the shortcut, about 2.2x) is 100. With the shortcut, Concorde's speed score is 100 and its parity score should be read as much lower.

**Where Concorde is behind C2ME**
- **Allocation:** more than twice as much per chunk (roughly 32–42 MB against 13–18 MB).
- **Stalls:** longest gaps of 5–10 s against 2–3 s.
- **CPU per chunk:** higher; Concorde reaches its speed partly by using more of the 4 vCPUs.
- **Many cores:** untested here. C2ME's authors publish about 11x at 16 threads.
- **Terrain height:** on Tectonic the exact height proof never succeeds, so upper air is computed in full.

Speed claims by other projects: [C2ME](https://modrinth.com/mod/c2me-fabric), [Noisium](https://modrinth.com/mod/Noisium), [zFastNoise](https://www.curseforge.com/minecraft/mc-mods/zfastnoise), [Moonrise](https://modrinth.com/mod/moonrise-opt).

### Companion mods
ScalableLux and Lithium are handled by the yields below. Their speed effect with the current build has not been measured.

---

## Parity and Safety

### Terrain gate
`.github/workflows/terrain-gate.yml` runs on every source change (and before each manual benchmark). On a fixed seed it generates five 9x9-chunk patches with unmodded (twice), `subsonic` and `supersonic` (three times), with Terralith, Tectonic, Lithostitched, CTOV, When Dungeons Arise, Repurposed Structures and Dungeons & Taverns. It fails on any difference in block states, biomes, heightmaps or structure data, a missing chunk, a bad palette, a density-compiler self-test failure, or a parallel step error.

**Not covered**
- **Decoration features** (trees, ores, vegetation) are removed for the comparison, because two unmodded servers already differ with them on.
- **Mineshafts** are removed from the strict cases. A spider corridor remembers whether it has placed its spawner, which changes the random numbers later chunks draw, so cobwebs, supports, rails and the spawner position depend on which chunk is decorated first. Under `supersonic` that order varies between runs; unmodded has the same dependence on exploration direction. The gate reports this difference without failing. Use `subsonic` if you need it to match.
- Only the Overworld, on one seed. No save/reload test.
- Features from other mods that keep static mutable state could misbehave under parallel `FEATURES`; that cannot be checked from here.

### Fixed on 2026-12-27
- The project did not compile; a stage cache that could lose data was removed.
- Fluid post-processing, the jigsaw cache key and fast Perlin noise now match vanilla.
- Density-function subtrees are now compiled; a `ShiftB` sampling error that this exposed is fixed, and compiled functions are self-tested on 256 points.
- Structure placement runs one chunk at a time, and the structure template palette cache is thread-safe.
- Upper air is skipped only where proved (per chunk, respecting fluid and beardifier reach). Old configs cannot switch the shortcut back on.
- The flat biome index was removed: no measurable gain, and ties could resolve differently.
- The `strictIntervalBanding` config key is no longer read.

### Likely next speed targets
1. Support Tectonic's custom density functions and tighter spline bounds in the height proof. The shortcut's numbers show what is at stake.
2. Reduce allocation in noise and surface stages.
3. Profile the aquifer, surface palette writes and beardifier (exact-math changes only).

---

## Compatibility & Automatic Yielding

Concorde uses `IMixinConfigPlugin` to yield overlapping hooks automatically (check `/concorde diag` or `/concorde stats` for `par=ACTIVE` vs `par=YIELDED(<reason>)`). Only the mods in the terrain gate have been checked with the current build; the other rows describe what the code does.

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

- `/concorde stats` | `/concorde stats reset` — internal module metrics & active `par=` status (`intvOk`/`avgCeil`: chunks where upper air was proved, and the average ceiling; `spireExt`: shortcut ceiling extensions)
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
