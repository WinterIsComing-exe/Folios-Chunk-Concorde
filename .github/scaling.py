#!/usr/bin/env python3
"""How Concorde scales with CPU cores, what limits it, and what to expect with more cores.

Run from the repository root on a Linux machine with Java 21 and about 8 GB of free RAM:

    python3 -B .github/scaling.py

It builds the jar, installs a NeoForge server under /tmp, runs vanilla and supersonic pinned to
1, 2, 4, ... CPUs, and writes /tmp/bench-out/scaling.md. On a machine with more cores it measures
them directly, which beats any estimate. Settings (environment): SCALING_CPUS=4,8,16,
SCALING_REPS=2, SCALING_RADIUS=400, SCALING_MODS=terralith,tectonic.
"""
import glob
import os
import shutil
import statistics
import subprocess
import sys
import time
import urllib.request
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import bench  # noqa: E402

NEOFORGE = "21.1.268"
SERVER_PROPERTIES = """sync-chunk-writes=false
online-mode=false
view-distance=4
simulation-distance=4
level-seed=123456789
spawn-protection=0
max-tick-time=-1
"""
MODES = ("vanilla", "supersonic")


def cpu_order():
    """Logical CPU ids, one per physical core first, so small pins do not share a core."""
    allowed = sorted(os.sched_getaffinity(0))
    first, rest, seen = [], [], set()
    for cpu in allowed:
        try:
            with open(f"/sys/devices/system/cpu/cpu{cpu}/topology/thread_siblings_list") as f:
                core = f.read().strip()
        except OSError:
            core = str(cpu)
        (rest if core in seen else first).append(cpu)
        seen.add(core)
    return first + rest, len(first)


def setup():
    root = os.path.dirname(HERE)
    for d in (bench.JAR_CACHE_DIR, bench.META_CACHE_DIR, bench.OUT_DIR, f"{bench.NF_BASE_DIR}/mods"):
        os.makedirs(d, exist_ok=True)
    subprocess.run(["./gradlew", "build"], cwd=root, check=True)
    jars = [j for j in glob.glob(f"{root}/build/libs/folioschunkconcorde-*.jar") if "sources" not in j]
    shutil.copy2(max(jars, key=os.path.getmtime), bench.CONCORDE_JAR)
    if not os.path.isfile(f"{bench.NF_BASE_DIR}/run.sh"):
        installer = f"{bench.CACHE_DIR}/neoforge-{NEOFORGE}-installer.jar"
        if not os.path.isfile(installer):
            urllib.request.urlretrieve(
                f"https://maven.neoforged.net/releases/net/neoforged/neoforge/{NEOFORGE}/neoforge-{NEOFORGE}-installer.jar",
                installer + ".part")
            os.replace(installer + ".part", installer)
        with open(f"{bench.OUT_DIR}/neoforge_install.log", "w") as log:
            subprocess.run(["java", "-jar", installer, "--installServer"], cwd=bench.NF_BASE_DIR,
                           stdout=log, check=True)
    with open(f"{bench.NF_BASE_DIR}/eula.txt", "w") as f:
        f.write("eula=true\n")
    with open(f"{bench.NF_BASE_DIR}/server.properties", "w") as f:
        f.write(SERVER_PROPERTIES)


def compression_table(run_dir, sample=1500):
    """Recompress the chunks a run saved at each zlib level: size on disk (4 KiB sectors) and time."""
    raw = []
    for path in sorted(glob.glob(f"{run_dir}/world/region/*.mca")):
        with open(path, "rb") as f:
            data = f.read()
        for slot in range(1024):
            entry = int.from_bytes(data[slot * 4:slot * 4 + 4], "big")
            start = (entry >> 8) * 4096
            if not start or len(raw) >= sample:
                continue
            length = int.from_bytes(data[start:start + 4], "big")
            if data[start + 4] == 2:
                raw.append(zlib.decompress(data[start + 5:start + 4 + length]))
    rows = []
    for level in (1, 2, 3, 4, 5, 6):
        t0 = time.process_time()
        sizes = [len(zlib.compress(chunk, level)) for chunk in raw]
        ms = (time.process_time() - t0) * 1000.0 / max(1, len(raw))
        rows.append((level, sum(sizes) / 1024.0 / max(1, len(raw)),
                     sum((n + 5 + 4095) // 4096 * 4 for n in sizes) / max(1, len(raw)), ms))
    return len(raw), sum(map(len, raw)) / 1024.0 / max(1, len(raw)), rows


def serial_split(jfr_path):
    """Share of the worker threads' samples that ran inside each one-at-a-time mailbox."""
    out = subprocess.run(["java", os.path.join(HERE, "JfrStacks.java"), jfr_path],
                         capture_output=True, text=True, timeout=600, check=True).stdout
    total, light, mailbox = 0, 0, 0
    for line in out.splitlines():
        parts = line.split("\t")
        if not parts[0].startswith("Worker-"):
            continue
        total += 1
        frames = parts[1:]
        if any("ThreadedLevelLightEngine#" in f and "runUpdate" in f for f in frames):
            light += 1
        elif any(f.startswith("net.minecraft.util.thread.ProcessorMailbox#") for f in frames):
            mailbox += 1
    if not total:
        return 0.0, 0.0
    return mailbox / total, light / total


def serial_resources(run):
    """CPU milliseconds per chunk on each resource that only one thread can work on at a time."""
    cpu = run["thread_cpu"]
    mailbox, light = serial_split(run["jfr_path"])
    ms = 1000.0 / run["chunks"]
    return {
        "server thread": cpu.get("server", 0.0) * ms,
        "worldgen mailbox": cpu.get("workers", 0.0) * mailbox * ms,
        "light engine": cpu.get("workers", 0.0) * light * ms,
        "region file I/O": cpu.get("io", 0.0) * ms,
    }


def predict(cores, work_ms, serial_ms):
    """Chunks/s if the busiest one-at-a-time resource cannot be split and everything else can."""
    return 1000.0 / (serial_ms + max(0.0, work_ms - serial_ms) / cores)


def main():
    order, physical = cpu_order()
    logical = len(order)
    default = sorted({n for n in (1, 2, 4, 8, 16, 32) if n <= logical} | {physical, logical})
    counts = [int(x) for x in os.environ.get("SCALING_CPUS", "").split(",") if x.strip()] or default
    counts = [n for n in counts if 1 <= n <= logical]
    reps = max(1, int(os.environ.get("SCALING_REPS", "2")))
    radius = int(os.environ.get("SCALING_RADIUS", "400"))
    mods = [m.strip() for m in os.environ.get("SCALING_MODS", "terralith,tectonic").split(",") if m.strip()]

    setup()
    _, _, auto_add = bench.analyze_compat(mods, [])
    resolved, _ = bench.resolve_suite_mods(mods, [], auto_add)

    def run(mode, cpus, rep, jfr=False, inspect=None):
        pin = ",".join(str(c) for c in order[:cpus])
        return bench.run_one("scaling", resolved, bench.GC_LIST[0], rep, mode, radius=radius,
                             tag_suffix=f"_c{cpus}" + ("_jfr" if jfr else ""), use_jfr=jfr, cpus=pin,
                             inspect=inspect)

    cps, cores_used, work = {}, {}, {}
    for rep in range(reps):
        for cpus in counts:
            for mode in (MODES if rep % 2 == 0 else MODES[::-1]):
                r = run(mode, cpus, rep)
                cps.setdefault((mode, cpus), []).append(r["cps"])
                cores_used.setdefault((mode, cpus), []).append(r["cores_used"])
                work.setdefault((mode, cpus), []).append(r["cores_used"] * 1000.0 / r["cps"])

    # Profile on one CPU per physical core, so CPU time is not inflated by two threads sharing a core.
    base = physical if physical in counts else max(counts)
    serial, compression = {}, None
    for mode in MODES:
        profiled = run(mode, base, 0, jfr=True, inspect=compression_table if mode == "supersonic" else None)
        print(f"\n##### JFR {mode} #####\n{profiled['jfr_summary']}\n##### END JFR #####", flush=True)
        print(profiled["stats"], flush=True)
        serial[mode] = serial_resources(profiled)
        compression = profiled["inspected"] or compression

    med = {k: statistics.median(v) for k, v in cps.items()}
    out = ["# Core scaling", "",
           f"Mods: {', '.join(mods)}. Radius {radius}, {reps} runs each (median). "
           f"This machine: {logical} CPUs on {physical} physical cores.", "",
           "## Measured (server pinned to N CPUs)", "",
           "| CPUs | vanilla chunks/s | supersonic chunks/s | ratio | cores busy (supersonic) | CPU ms per chunk (supersonic) |",
           "|---:|---:|---:|---:|---:|---:|"]
    for n in counts:
        v, s = med[("vanilla", n)], med[("supersonic", n)]
        out.append(f"| {n}{'' if n <= physical else ' (shared cores)'} | {v:.1f} | {s:.1f} | {s / v:.2f}x | "
                   f"{statistics.median(cores_used[('supersonic', n)]):.2f} | "
                   f"{statistics.median(work[('supersonic', n)]):.1f} |")

    out += ["", "## One-at-a-time resources", "",
            f"CPU time per chunk, profiled on {base} CPUs. Whatever the core count, throughput cannot pass "
            "1000 divided by the largest of these.", "",
            "| resource | vanilla ms | supersonic ms |", "|---|---:|---:|"]
    for name in serial["vanilla"]:
        out.append(f"| {name} | {serial['vanilla'][name]:.2f} | {serial['supersonic'][name]:.2f} |")
    ceiling = {m: 1000.0 / max(0.001, max(serial[m].values())) for m in MODES}
    out.append(f"| **ceiling, chunks/s** | **{ceiling['vanilla']:.0f}** | **{ceiling['supersonic']:.0f}** |")

    smt = {m: (med[(m, logical)] / med[(m, physical)] if (m, logical) in med and (m, physical) in med
               and logical > physical else 1.0) for m in MODES}
    estimates = {}
    if physical in counts:
        out += ["", "## Estimate for more physical cores (not measured)", "",
                f"Model: the largest one-at-a-time resource stays serial and the rest divides across cores, "
                f"scaled so it matches the {physical}-core measurement, then multiplied by the gain this machine "
                f"got from two threads per core (vanilla {smt['vanilla']:.2f}x, supersonic {smt['supersonic']:.2f}x). "
                "The low figure assumes the serial part is really twice as large. Speeds are for this CPU; "
                "a faster CPU raises both.", "",
                "| physical cores | vanilla chunks/s | supersonic chunks/s | supersonic vs its speed here |",
                "|---:|---:|---:|---:|"]
        for p in (4, 6, 8, 16):
            if p <= physical:
                continue
            row = {}
            for m in MODES:
                w = statistics.median(work[(m, physical)])
                s = max(serial[m].values())
                here = med[(m, physical)]
                bounds = []
                for factor in (2.0, 1.0):
                    fit = here / predict(physical, w, factor * s)
                    bounds.append(min(predict(p, w, factor * s) * fit * smt[m], 1000.0 / (factor * s)))
                row[m] = (min(bounds), max(bounds))
            estimates[p] = row
            now = med[("supersonic", logical)] if ("supersonic", logical) in med else med[("supersonic", physical)]
            v, c = row["vanilla"], row["supersonic"]
            out.append(f"| {p} | {v[0]:.0f} to {v[1]:.0f} | {c[0]:.0f} to {c[1]:.0f} | "
                       f"{c[0] / now:.1f}x to {c[1] / now:.1f}x |")

    if compression:
        chunks, raw_kb, rows = compression
        out += ["", "## Save compression", "",
                f"{chunks} saved chunks ({raw_kb:.0f} KiB each before compression), recompressed at each zlib level. "
                "Region files store whole 4 KiB sectors.", "",
                "| level | compressed KiB | KiB on disk | CPU ms per chunk |", "|---:|---:|---:|---:|"]
        out += [f"| {lvl} | {kb:.2f} | {disk:.2f} | {ms:.3f} |" for lvl, kb, disk, ms in rows]

    text = "\n".join(out) + "\n"
    print("\n" + text, flush=True)
    with open(f"{bench.OUT_DIR}/scaling.md", "w") as f:
        f.write(text)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
            f.write(text)


if __name__ == "__main__":
    main()
