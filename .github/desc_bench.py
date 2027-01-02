#!/usr/bin/env python3
"""Temporary: unmodded, subsonic and supersonic on one runner, per world type."""
import os
import statistics
import sys

name = sys.argv[1]
os.environ["CONCORDE_DIMENSION"] = {"nether": "minecraft:the_nether", "end": "minecraft:the_end"}.get(name, "minecraft:overworld")
import bench  # noqa: E402

SUITES = {
    "vanilla": [],
    "overworld": ["terralith", "tectonic", "lithostitched"],
    "nether": ["amplified-nether", "biomes-o-plenty", "yungs-better-nether-fortresses", "lithostitched"],
    "end": ["nullscape", "betterend-neoforge", "yungs-better-end-island", "biomes-o-plenty", "dungeons-and-taverns",
            "lithostitched"],
}
for d in (bench.JAR_CACHE_DIR, bench.META_CACHE_DIR, bench.OUT_DIR):
    os.makedirs(d, exist_ok=True)
resolved = bench.resolve_suite_mods(SUITES[name], [], [])[0]
MODES = ["vanilla", "subsonic", "supersonic"]
speeds = {m: [] for m in MODES}
for rep in range(3):
    # rotate the order so no mode always runs first
    for mode in MODES[rep:] + MODES[:rep]:
        tag = f"_{mode}{rep}"
        r = bench.run_one(f"desc_{name}{tag}", resolved, bench.GC_LIST[0], rep, mode, radius=400, mwc=50, tag_suffix=tag)
        speeds[mode].append(r["cps"])
        print(f"[desc] {name} {mode} #{rep}: {r['cps']:.2f} chunks/s, {r['chunks']} chunks", flush=True)
base = statistics.median(speeds["vanilla"])
for mode, v in speeds.items():
    print(f"[desc] {name} FINAL {mode}: median {statistics.median(v):.2f} ({statistics.median(v) / base:.2f}x), runs "
          + ", ".join(f"{x:.2f}" for x in v), flush=True)
