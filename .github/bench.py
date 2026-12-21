import json
import os
import queue
import re
import shutil
import statistics
import subprocess
import threading
import time

BASE_DIR = "/tmp/mc-base"
CONCORDE_JAR = "/tmp/concorde.jar"
OUT_DIR = "/tmp/bench-out"
WORK_ROOT = "/tmp/mc-runs"

RADIUS = int(os.environ.get("CONCORDE_RADIUS", "400"))
CENTER_X = 15000
CENTER_Z = 15000
WARMUP_RADIUS = 128
MAX_WORKING = int(os.environ.get("CONCORDE_MAX_WORKING", "50"))
REPS = max(1, int(os.environ.get("CONCORDE_REPS", "1")))
WITH_SL = os.environ.get("CONCORDE_WITH_SL", "false").lower() == "true"

gc_arg = os.environ.get("CONCORDE_GC", "g1").strip().lower()
GC_LIST = ["g1", "zgc"] if gc_arg == "both" else [gc_arg]
MODES = [m.strip().lower() for m in os.environ.get("CONCORDE_MODES", "vanilla,off,safe,geosleep").split(",") if m.strip()]

VALID_MODES = {"vanilla", "off", "exact", "safe", "geosleep", "turbo"}
for m in MODES:
    if m not in VALID_MODES:
        raise SystemExit(f"Invalid mode '{m}'. Allowed: {sorted(VALID_MODES)}")

os.makedirs(OUT_DIR, exist_ok=True)
os.makedirs(WORK_ROOT, exist_ok=True)


def jvm_args(gc_mode):
    if gc_mode == "zgc":
        return [
            "-Xms6G", "-Xmx6G",
            "-XX:+UseZGC", "-XX:+ZGenerational",
            f"-Dchunky.maxWorkingCount={MAX_WORKING}",
        ]
    return [
        "-Xms6G", "-Xmx6G",
        "-XX:+UseG1GC",
        "-XX:+ParallelRefProcEnabled",
        "-XX:MaxGCPauseMillis=200",
        "-XX:+UnlockExperimentalVMOptions",
        "-XX:+DisableExplicitGC",
        "-XX:G1NewSizePercent=30",
        "-XX:G1MaxNewSizePercent=40",
        "-XX:G1HeapRegionSize=16M",
        "-XX:G1ReservePercent=20",
        "-XX:InitiatingHeapOccupancyPercent=15",
        f"-Dchunky.maxWorkingCount={MAX_WORKING}",
    ]


def write_concorde_config(run_dir, mode):
    cfg_dir = os.path.join(run_dir, "config")
    os.makedirs(cfg_dir, exist_ok=True)
    enabled = mode != "off"
    profile = "safe" if mode == "off" else mode
    is_geo = profile in ("geosleep", "turbo")
    is_turbo = profile == "turbo"
    is_not_exact = profile != "exact"
    props = {
        "enabled": str(enabled).lower(),
        "profile": profile,
        "geoSleepEnabled": str(is_geo).lower(),
        "smartApertures": "false",
        "protectCaveBiomes": "false",
        "turboZeroCarvers": str(is_turbo).lower(),
        "skipPreGenMobSpawns": str(is_turbo).lower(),
        "crustDepth": "12" if is_turbo else "20",
        "noiseBanding": str(is_not_exact).lower(),
        "jaggedGuard": "true",
        "dfCse": str(is_not_exact).lower(),
        "baseHeightCache": "true",
        "biomeCache": "true",
        "surfaceCompiler": str(is_not_exact).lower(),
        "placementStreams": str(is_not_exact).lower(),
        "fastOre": str(is_not_exact).lower(),
        "diskColumns": str(is_not_exact).lower(),
        "fastJigsaw": "true",
        "parallelStages": "false",
        "directNbtSerialize": "true",
        "negativeReadCache": "true",
        "fluidSkip": "true",
        "skipEmptyPoiEntities": "true",
        "pooledDeflate": "true",
        "cruiseMode": "true",
        "stageProfiler": "false",
        "pregenMode": "on",
        "compressionMode": "deflate",
        "deflateLevel": "1",
    }
    with open(os.path.join(cfg_dir, "folioschunkconcorde.properties"), "w") as f:
        for k, v in props.items():
            f.write(f"{k}={v}\n")


def prepare_run_dir(run_dir, mode, gc_mode):
    if os.path.exists(run_dir):
        shutil.rmtree(run_dir)
    os.makedirs(run_dir, exist_ok=True)
    # Hardlink immutable libraries for instant setup; copy mutable files normally.
    os.symlink(os.path.join(BASE_DIR, "libraries"), os.path.join(run_dir, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(BASE_DIR, name), os.path.join(run_dir, name))
    shutil.copytree(os.path.join(BASE_DIR, "mods"), os.path.join(run_dir, "mods"))
    if mode != "vanilla":
        shutil.copy2(CONCORDE_JAR, os.path.join(run_dir, "mods", os.path.basename(CONCORDE_JAR)))
        write_concorde_config(run_dir, mode)
    with open(os.path.join(run_dir, "user_jvm_args.txt"), "w") as f:
        f.write("\n".join(jvm_args(gc_mode)) + "\n")


class ServerSession:
    def __init__(self, cwd, log_path):
        self.cwd = cwd
        self.log_f = open(log_path, "w")
        self.p = subprocess.Popen(
            ["bash", "run.sh", "nogui"],
            cwd=cwd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
        )
        self.q = queue.Queue()
        self.reader = threading.Thread(target=self._pump, daemon=True)
        self.reader.start()

    def _pump(self):
        for ln in self.p.stdout:
            self.log_f.write(ln)
            self.q.put(ln)
        self.q.put(None)

    def send(self, cmd):
        self.p.stdin.write(cmd + "\n")
        self.p.stdin.flush()

    def wait_for(self, needle, timeout=300, echo=False):
        lines = []
        t0 = time.monotonic()
        needle_l = needle.lower()
        while True:
            rem = timeout - (time.monotonic() - t0)
            if rem <= 0:
                self.kill()
                raise TimeoutError(f"Timeout waiting for '{needle}' after {timeout}s")
            try:
                ln = self.q.get(timeout=rem)
            except queue.Empty:
                self.kill()
                raise TimeoutError(f"Timeout waiting for '{needle}' after {timeout}s")
            if ln is None:
                raise RuntimeError(f"Server exited (EOF) before '{needle}'")
            if echo:
                print(ln, end="", flush=True)
            lines.append(ln)
            lo = ln.lower()
            if "preparing crash report" in lo:
                time.sleep(1.0)
                self.kill()
                raise RuntimeError(f"Server crashed: {ln.strip()}")
            if needle_l in lo:
                return lines, time.monotonic() - t0

    def dump(self, cmd, tag):
        self.send(cmd)
        self.send(f"say {tag}")
        lines, _ = self.wait_for(tag, timeout=30)
        return "".join(lines)

    def run_chunky(self, cx, cz, radius):
        self.send("chunky world minecraft:overworld")
        self.send("chunky shape square")
        self.send(f"chunky center {cx} {cz}")
        self.send(f"chunky radius {radius}")
        self.send("chunky start")
        lines, dt = self.wait_for("task finished", timeout=900)
        joined = "".join(lines)
        matches = re.findall(r"Processed:\s*(\d+)", joined)
        if not matches:
            raise RuntimeError(f"Could not parse 'Processed:' count from Chunky output.\nTail:\n{joined[-1000:]}")
        n = int(matches[-1])
        return n, dt, n / dt

    def stop(self):
        try:
            if self.p.poll() is None:
                self.send("stop")
                self.p.wait(timeout=60)
        except Exception:
            self.kill()
        finally:
            self.log_f.close()

    def kill(self):
        try:
            self.p.kill()
        except Exception:
            pass
        subprocess.run(["pkill", "-9", "-f", self.cwd], stderr=subprocess.DEVNULL)
        subprocess.run(["pkill", "-9", "-f", "neoforge"], stderr=subprocess.DEVNULL)


def rx(pat, txt, g=1, d="?"):
    m = re.search(pat, txt)
    return m.group(g) if m else d


def run_one(gc_mode, rep, mode):
    label = f"{gc_mode}_rep{rep}_{mode}"
    run_dir = os.path.join(WORK_ROOT, label)
    log_path = os.path.join(OUT_DIR, f"{label}.log")
    print(f"\n=== [{label}] Preparing clean server (center={CENTER_X},{CENTER_Z} r={RADIUS} gc={gc_mode} mwc={MAX_WORKING}) ===", flush=True)
    prepare_run_dir(run_dir, mode, gc_mode)

    sess = ServerSession(run_dir, log_path)
    try:
        sess.wait_for("Done (", timeout=300)
        nw, tw, cw = sess.run_chunky(0, 0, WARMUP_RADIUS)
        print(f"  warmup: {nw} chunks in {tw:.2f}s ({cw:.2f} CPS)", flush=True)

        n, dt, cps = sess.run_chunky(CENTER_X, CENTER_Z, RADIUS)
        print(f"  MEASURED: {n} chunks in {dt:.2f}s ({cps:.2f} CPS)", flush=True)

        stats = ""
        diag = ""
        if mode not in ("vanilla", "off"):
            stats = sess.dump("concorde stats", "__STATS_END__")
            diag = sess.dump("concorde diag", "__DIAG_END__")
        elif mode == "off":
            stats = sess.dump("concorde stats", "__STATS_END__")

        sess.stop()
        return {
            "gc": gc_mode,
            "rep": rep,
            "mode": mode,
            "chunks": n,
            "time_s": dt,
            "cps": cps,
            "stats": stats,
            "diag": diag,
        }
    except Exception:
        sess.kill()
        sess.log_f.close()
        raise
    finally:
        if os.path.exists(run_dir):
            shutil.rmtree(run_dir, ignore_errors=True)


def fmt_range(vals):
    if len(vals) < 2:
        return "—"
    return f"{min(vals):.2f}–{max(vals):.2f}"


def main():
    results = []
    for gc_mode in GC_LIST:
        for rep in range(REPS):
            order = MODES if (rep % 2 == 0) else list(reversed(MODES))
            for mode in order:
                results.append(run_one(gc_mode, rep, mode))

    with open(os.path.join(OUT_DIR, "results.json"), "w") as f:
        json.dump(results, f, indent=2)

    env_txt = open(os.path.join(OUT_DIR, "env.txt")).read().strip() if os.path.isfile(os.path.join(OUT_DIR, "env.txt")) else ""
    manifest_txt = open(os.path.join(OUT_DIR, "mods_manifest.txt")).read().strip() if os.path.isfile(os.path.join(OUT_DIR, "mods_manifest.txt")) else ""

    parts = [
        f"## Concorde v5 Bench Harness (same coords `{CENTER_X},{CENTER_Z}`, `r={RADIUS}`, `mwc={MAX_WORKING}`, `reps={REPS}`, `ScalableLux={WITH_SL}`)\n",
        "**Environment:** `" + env_txt.replace("\n", "` · `") + "`\n\n",
    ]

    for gc_mode in GC_LIST:
        sub = [r for r in results if r["gc"] == gc_mode]
        by_mode = {}
        for r in sub:
            by_mode.setdefault(r["mode"], []).append(r)

        van_med = statistics.median([r["cps"] for r in by_mode["vanilla"]]) if "vanilla" in by_mode else None
        off_med = statistics.median([r["cps"] for r in by_mode["off"]]) if "off" in by_mode else None

        parts.append(f"### GC: `{gc_mode}`\n")
        parts.append("| Mode | Reps | Chunks | Median Time | Median CPS | Range | vs Vanilla | vs OFF |\n")
        parts.append("|---|---:|---:|---:|---:|---:|---:|---:|\n")
        for mode in MODES:
            rows = by_mode.get(mode, [])
            if not rows:
                continue
            times = [r["time_s"] for r in rows]
            cpss = [r["cps"] for r in rows]
            med_t = statistics.median(times)
            med_c = statistics.median(cpss)
            chunks = rows[0]["chunks"]
            vs_van = f"{med_c/van_med:.2f}x ({(med_c/van_med-1)*100:+.1f}%)" if van_med else "—"
            vs_off = f"{med_c/off_med:.2f}x ({(med_c/off_med-1)*100:+.1f}%)" if off_med else "—"
            parts.append(f"| **{mode}** | {len(rows)} | {chunks} | {med_t:.1f}s | **{med_c:.2f}** | {fmt_range(cpss)} | {vs_van} | {vs_off} |\n")
        parts.append("\n")

        # Directly visible telemetry (not hidden behind <details>).
        diag_modes = [m for m in MODES if m not in ("vanilla", "off") and m in by_mode]
        if diag_modes:
            parts.append("| Mode (rep0) | Noise | Surface | Biomes | GeoSleep | Features (fast / byp / fb / oreSkip) | CSE | `tb` | `lastFallback` | Errs |\n")
            parts.append("|---|---|---|---|---|---|---|---|---|---:|\n")
            for mode in diag_modes:
                r = by_mode[mode][0]
                s, d = r["stats"], r["diag"]
                noise = f"{rx(r'NOISE: chunks=(\d+)', s)}c @ {rx(r'NOISE:.*?avg=([\d.]+ms)', s)}"
                surf = f"{rx(r'SURFACE:.*?avg=([\d.]+ms)', s)} ({rx(r'trimmed=([\d.]+%)', s)})"
                bio = f"L1={rx(r'BIOMES:.*?L1=([\d.]+%)', s)} L2={rx(r'L2=([\d.]+%)', s)} m={rx(r'miss=(\d+)', s)}"
                geo = f"{rx(r'GEOSLEEP: sleeping=\d+ \(([^)]+)\)', s)} e={rx(r'eagerStruct=(\d+)', s)} w={rx(r'woke=(\d+)', s)}/{rx(r'queued=(\d+)', s)}"
                feat = f"{rx(r'placeFast=(\d+)', s)} / {rx(r'customBypass=(\d+)', s)} / {rx(r'fallback=(\d+)', s)} / {rx(r'oreSkip=\d+\(([\d.]+%)\)', s)}"
                cse = rx(r'cseDedup=(\d+)', s)
                tb = rx(r'tb=(true|false)', d)
                lfb = rx(r'lastFallback=([^\s)]+)', d)
                errs = rx(r'errs=(\d+)', s)
                parts.append(f"| {mode} | {noise} | {surf} | {bio} | {geo} | {feat} | {cse} | `{tb}` | `{lfb}` | {errs} |\n")
            parts.append("\n")

    raw_blocks = []
    for r in results:
        if r["stats"] or r["diag"]:
            raw_blocks.append(f"--- {r['gc']} rep{r['rep']} {r['mode']} ---\n{r['stats']}\n{r['diag']}")

    md = "".join(parts)
    print("\n" + md)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a") as f:
            f.write(md)
            if manifest_txt:
                f.write("<details><summary>Pinned mods manifest</summary>\n\n```\n" + manifest_txt + "\n```\n</details>\n")
            if raw_blocks:
                f.write("<details><summary>Raw stats & diag</summary>\n\n```\n" + "\n\n".join(raw_blocks) + "\n```\n</details>\n")


if __name__ == "__main__":
    main()
