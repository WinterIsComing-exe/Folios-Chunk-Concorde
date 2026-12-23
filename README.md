# Folio's Chunk Concorde (`v1.0.0`)

Standalone, pure-JVM worldgen and pregeneration accelerator for **Minecraft 1.21.1 / NeoForge 21.1.268 / Java 21**.

- **Zero native dependencies** (no JNI, Rust, OpenCL, or Java 22+/25 requirement)
- **Zero C2ME dependency**
- **Standard vanilla `.mca` saves** — zero custom chunk NBT, safe to install and uninstall
- **Zero tick skipping** — does not pause farms, spawners, or contraptions at 0 players
- **Compact & parity-safe** — keeps vanilla terrain, caves, ores, structures, biomes, light, block entities, entities, POI, and loot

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

## Measured Benchmarks *(Full-Run Wall-Clock CPS vs Unmodded Vanilla)*

**Protocol:** Cold JVM per mode, interleaved repetitions, Overworld `center=(15000,15000)`, warmup `r=128` (`289c`, excluded), measured `r=400` (`2,601c`), `seed=123456789`, `Chunky 1.4.23 (pattern=region, shape=square, maxWorkingCount=50)`, `-Xms6G -Xmx6G -XX:+UseG1GC -XX:G1HeapRegionSize=4M`. Headline metric = `measured_chunks / wall_clock_seconds` (never trailing-10s peak CPS).

### Measured Pre-B3 Baseline (`terratonic`: Terralith 2.6.2 + Tectonic 3.0.28 + Lithostitched 1.8.1)

| Build | CPU (4 vCPU, 15 GiB) | Vanilla | `subsonic` | `supersonic` |
|---|---|---:|---:|---:|
| v8.0 Phase B1 *(before B2/B3)* | AMD EPYC 7763 | `17.13` *(16.99–17.27)* | **`26.72`** (`1.56x`, `+56.0%`) | **`30.39`** (`1.77x`, `+77.4%`) |
| v8.0 Phase B2 *(before B3)* | Intel Xeon 6975P-C | `24.17` *(24.04–24.31)* | **`36.24`** (`1.50x`, `+49.9%`) | **`43.98`** (`1.82x`, `+81.9%`) |

*(Fill in final `v1.0.0` table after running `full_release_suite` `reps=3` across `vanilla_only`, `terratonic`, `terratonic_sl_li`, `terratonic_zfastnoise`, `bop_villages`, `mega_structures`, and `ru_better_caves`, plus Overworld `.mca` parity and `soak_100k` results.)*

### Companion Mod Stack Tip
- **ScalableLux** (`0.1.0.1+`) pairs cleanly with Concorde and removes vanilla lighting bottlenecks on tall modded terrain (Concorde yields `ChunkAccessLightMixin` automatically).
- **Lithium** (`0.15.4+`) is supported cleanly (Concorde disables unchecked palette writes to preserve Lithium section tracking).

---

## Compatibility & Automatic Yielding

Concorde uses `IMixinConfigPlugin` to yield overlapping hooks automatically (check `/concorde diag` or `/concorde stats` for `par=ACTIVE` vs `par=YIELDED(<reason>)`):

| Mod(s) | Behavior in v1.0.0 |
|---|---|
| Terralith, Tectonic, Lithostitched, TerraBlender, Biomes O' Plenty, CTOV, Towns & Towers, WDA, Repurposed Structures, Dungeons & Taverns, YUNG's Better Caves | Supported (`terratonic`, `bop_villages`, `mega_structures` tested in CI) |
| ScalableLux / Starlight | Supported — yields `ChunkAccessLightMixin` |
| Lithium / Radium / Canary / Harium | Supported — disables unchecked palette writes |
| Structure Layout Optimizer / ThreeDash | Supported — yields `JigsawLayoutMixin` & `StructureTemplateMixin` |
| **zFastNoise** | Yields noise/router mixins (keeps parallel stages active for v8.0 CI verification). *Note: in v7.0.1 testing, `zFastNoise 1.0.13 + SL + Li` alone was `-2.0%` vs `SL + Li` and yielded Concorde's noise/parallel hooks.* |
| Noisium / Noisiumed / FastNoise / NoiseBoost / WGAccel | Auto-yields overlapping noise (and `Noisium*` yields parallel stages) |
| C2ME / Moonrise / ChunkOpt / FastChunkGen / Sleepium / Polycore / ZeroSeek | Auto-yields overlapping noise, light, IO, structure sync, and parallel hooks |
| Create | `supersonic` currently auto-yields to `subsonic` (`par=YIELDED(mod:create)`) pending CI verification with Create 6.0.x |
| Valkyrien Skies 2 / Cubic Chunks / Immersive Portals | Auto-yields noise and parallel hooks |

---

## Commands (OP level 2)

- `/concorde stats` | `/concorde stats reset` — internal module metrics & active `par=` status
- `/concorde cps` — live trailing-10s CPS, total chunks, profile & parallel status
- `/concorde diag` — active mod yields, `SurfaceCompiler`, `PlacementStreams`, and `ParallelMailbox` state
- `/concorde profile <subsonic|supersonic>` — switch mode and clear non-locking caches
- `/concorde threads <0..16>` — set `parallelMaxThreads` (`0` = auto, takes effect next start/recycle)
- `/concorde stages [on|off|reset]` — diagnostic `ChunkStatus` profiler *(keep OFF during CPS benchmarks)*
- `/concorde compression <server|deflate|lz4>` — defaults to **`server`** (respects `server.properties` `region-file-compression`!)
- `/concorde deflatelevel <1..9>` — zlib level for pooled `deflate` (`1` default; ~`+1.3–1.5 KB/c` vs vanilla `@6` on `terratonic`)
- `/concorde toggle <module>` — toggle individual modules live
- `/concorde reload` — reload config and clear caches (preserves active parallel tickets)

---

## Recommended Java 21 JVM Flags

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
