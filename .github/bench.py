import hashlib
import importlib.util
import json
import os
import queue
import re
import shutil
import statistics
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

# ---------------------------------------------------------------------------
# Paths, limits & environment inputs
# ---------------------------------------------------------------------------
NF_BASE_DIR = "/tmp/mc-base-nf"
PARITY_BASE_DIR = "/tmp/mc-base"
CACHE_DIR = "/tmp/mc-cache"
JAR_CACHE_DIR = os.path.join(CACHE_DIR, "jars")
META_CACHE_DIR = os.path.join(CACHE_DIR, "meta")
CONCORDE_JAR = "/tmp/concorde.jar"
OUT_DIR = "/tmp/bench-out"
WORK_ROOT = "/tmp/mc-runs"

START_MONO = time.monotonic()
MAX_WALL_SEC = int(os.environ.get("CONCORDE_MAX_WALL_MIN", "335")) * 60

PRESET = os.environ.get("BENCH_PRESET", "terratonic").strip().lower()
PERF_STACK = os.environ.get("PERF_STACK", "none").strip().lower()
RADIUS = int(os.environ.get("CONCORDE_RADIUS", "400"))
REPS = max(1, int(os.environ.get("CONCORDE_REPS", "1")))
MAX_WORKING = int(os.environ.get("CONCORDE_MAX_WORKING", "50"))
RUN_PARITY = os.environ.get("CONCORDE_RUN_PARITY", "true").lower() == "true"
RUN_ABLATION = os.environ.get("CONCORDE_RUN_ABLATION", "false").lower() == "true"
RUN_STAGE_PROFILE = os.environ.get("CONCORDE_RUN_STAGE_PROFILE", "false").lower() == "true"

CENTER_X = 15000
CENTER_Z = 15000
WARMUP_RADIUS = 128

gc_arg = os.environ.get("CONCORDE_GC", "g1").strip().lower()
GC_LIST = ["g1", "zgc"] if gc_arg == "both" else [gc_arg]
MODES = [m.strip().lower() for m in os.environ.get("CONCORDE_MODES", "vanilla,safe,safe_dag,geosleep,turbo").split(",") if m.strip()]

VALID_MODES = {"vanilla", "off", "exact", "safe", "safe_dag", "geosleep", "turbo"}
for m in MODES:
    if m not in VALID_MODES:
        raise SystemExit(f"Invalid mode '{m}'. Allowed: {sorted(VALID_MODES)}")

os.makedirs(JAR_CACHE_DIR, exist_ok=True)
os.makedirs(META_CACHE_DIR, exist_ok=True)
os.makedirs(OUT_DIR, exist_ok=True)
os.makedirs(WORK_ROOT, exist_ok=True)

HEADERS = {"User-Agent": "concorde-worldgen-lab/6.0"}
IGNORED_DEPS = {"fabric-api", "fabricloader", "fabric", "neoforge", "forge", "minecraft", "java"}

# Fallback required deps (in addition to recursive Modrinth API metadata)
EXTRA_REQUIRED = {
    "terralith": ["lithostitched"],
    "tectonic": ["lithostitched"],
    "biomes-o-plenty": ["glitchcore", "terrablender"],
    "oh-the-biomes-weve-gone": ["terrablender"],
    "regions-unexplored": ["lithostitched"],
    "ct-overhaul-village": ["lithostitched"],
    "towns-and-towers": ["cristellib"],
    "yungs-better-caves": ["yungs-api"],
}

PERF_STACK_MAP = {
    "none": [],
    "scalablelux": ["scalablelux"],
    "lithium": ["lithium"],
    "noisiumed": ["noisiumed"],
    "c2me": ["c2me-neoforge"],
    "sl_lithium": ["scalablelux", "lithium"],
    "noisiumed_sl_lithium": ["noisiumed", "scalablelux", "lithium"],
    "c2me_sl_lithium": ["c2me-neoforge", "scalablelux", "lithium"],
}

CUSTOM_MOD_ENV = [
    ("MOD_TERRALITH", "terralith"),
    ("MOD_TECTONIC", "tectonic"),
    ("MOD_BOP", "biomes-o-plenty"),
    ("MOD_BWG", "oh-the-biomes-weve-gone"),
    ("MOD_REGIONS_UNEXPLORED", "regions-unexplored"),
    ("MOD_NATURES_SPIRIT", "natures-spirit"),
    ("MOD_WWOO", "william-wythers-overhauled-overworld"),
    ("MOD_GEOPHILIC", "geophilic"),
    ("MOD_CTOV", "ct-overhaul-village"),
    ("MOD_TOWNS_TOWERS", "towns-and-towers"),
    ("MOD_WDA", "when-dungeons-arise"),
    ("MOD_REPURPOSED", "repurposed-structures-forge"),
    ("MOD_DNT", "dungeons-and-taverns"),
    ("MOD_BETTER_CAVES", "yungs-better-caves"),
]

ABLATION_TOGGLES = [
    "noiseBanding",
    "dfCse",
    "wrapShortCircuit",
    "surfaceCompiler",
    "placementStreams",
    "fastOre",
    "fastLightSources",
    "directNbtSerialize",
    "pooledDeflate",
    "cruiseMode",
    "fastJigsaw",
    "baseHeightCache",
]

BIOME_OVERHAULS = {"biomes-o-plenty", "oh-the-biomes-weve-gone", "regions-unexplored", "natures-spirit"}
VILLAGE_OVERHAULS = {"ct-overhaul-village", "towns-and-towers", "repurposed-structures-forge"}


def time_left():
    return MAX_WALL_SEC - (time.monotonic() - START_MONO)


def has_budget(min_sec=180):
    return time_left() > min_sec


# ---------------------------------------------------------------------------
# Compatibility matrix & suite builder
# ---------------------------------------------------------------------------
def build_suites():
    if PRESET == "full_overnight_suite":
        return [
            {"name": "vanilla_only", "mods": [], "perf": "none"},
            {"name": "terratonic", "mods": ["terralith", "tectonic"], "perf": "none"},
            {"name": "terratonic_sl_li", "mods": ["terralith", "tectonic"], "perf": "sl_lithium"},
            {"name": "terratonic_noisiumed", "mods": ["terralith", "tectonic"], "perf": "noisiumed_sl_lithium"},
            {"name": "bop_villages", "mods": ["biomes-o-plenty", "ct-overhaul-village", "towns-and-towers"], "perf": "none"},
            {"name": "ru_better_caves", "mods": ["regions-unexplored", "yungs-better-caves", "when-dungeons-arise"], "perf": "none"},
            {"name": "bwg_ns_structures", "mods": ["oh-the-biomes-weve-gone", "natures-spirit", "repurposed-structures-forge", "dungeons-and-taverns"], "perf": "none"},
        ]
    if PRESET == "vanilla_only":
        return [{"name": "vanilla_only", "mods": [], "perf": PERF_STACK}]
    if PRESET == "terratonic":
        return [{"name": "terratonic", "mods": ["terralith", "tectonic"], "perf": PERF_STACK}]
    if PRESET == "biomes_o_plenty":
        return [{"name": "biomes_o_plenty", "mods": ["biomes-o-plenty", "ct-overhaul-village", "towns-and-towers"], "perf": PERF_STACK}]
    if PRESET == "mega_structures":
        return [{"name": "mega_structures", "mods": ["terralith", "tectonic", "ct-overhaul-village", "when-dungeons-arise", "repurposed-structures-forge", "dungeons-and-taverns"], "perf": PERF_STACK}]
    if PRESET == "caves_and_biomes":
        return [{"name": "caves_and_biomes", "mods": ["regions-unexplored", "yungs-better-caves", "when-dungeons-arise"], "perf": PERF_STACK}]

    selected = [slug for env_k, slug in CUSTOM_MOD_ENV if os.environ.get(env_k, "false").lower() == "true"]
    return [{"name": "custom", "mods": selected, "perf": PERF_STACK}]


def analyze_compat(mod_slugs, perf_slugs):
    all_s = set(mod_slugs) | set(perf_slugs)
    hard = []
    soft = []
    auto_add = []

    if "terralith" in all_s and "william-wythers-overhauled-overworld" in all_s:
        hard.append("Terralith + WWOO both heavily replace vanilla overworld biomes without a dedicated compat datapack.")
    if "c2me-neoforge" in all_s and "noisiumed" in all_s:
        hard.append("C2ME + Noisiumed conflict on chunk noise generation hooks.")

    tb_biomes = all_s & BIOME_OVERHAULS
    if "terralith" in all_s and tb_biomes:
        auto_add.append("terrablender")
        soft.append(f"Terralith + {', '.join(sorted(tb_biomes))}: works via TerraBlender (auto-added), though Terralith biomes become rarer.")
    if len(tb_biomes) >= 2:
        soft.append(f"Multiple major biome mods stacked ({', '.join(sorted(tb_biomes))}) — biome weight slots are shared.")
    if "william-wythers-overhauled-overworld" in all_s and "oh-the-biomes-weve-gone" in all_s:
        soft.append("WWOO + BWG: historic tag/biome overlap on 1.21.1 NeoForge — verify parity & log errors.")
    villages = all_s & VILLAGE_OVERHAULS
    if len(villages) >= 2:
        soft.append(f"Multiple village overhauls active ({', '.join(sorted(villages))}) — occasional structure overlap possible.")
    if "tectonic" in all_s and "yungs-better-caves" in all_s:
        soft.append("Tectonic + YUNG's Better Caves both alter underground caves/aquifers — check parity report.")
    if "c2me-neoforge" in all_s:
        soft.append("C2ME NeoForge 1.21.1 is alpha; Concorde yields overlapping mixins automatically. Watch for mod-compat hangs.")
    if "noisiumed" in all_s:
        soft.append("Noisiumed active: Concorde yields NoiseGenDoFillMixin/NoiseChunkMixin/ChunkGenDecorMixin automatically (stacking Surface/Placement/Ore/Jigsaw/Cruise).")
    if "lithium" in all_s:
        soft.append("Lithium active: Concorde switches off unchecked palette writes to preserve Lithium section tracking.")

    return hard, soft, auto_add


# ---------------------------------------------------------------------------
# Recursive Modrinth resolver with local persistent cache
# ---------------------------------------------------------------------------
def http_json(url):
    req = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def find_c2me_neoforge_slug():
    for cand in ("c2me-neoforge",):
        try:
            http_json(f"https://api.modrinth.com/v2/project/{cand}")
            return cand
        except Exception:
            pass
    facets = urllib.parse.quote('[["categories:neoforge"],["versions:1.21.1"],["project_type:mod"]]')
    data = http_json(f"https://api.modrinth.com/v2/search?query=c2me&facets={facets}&limit=10")
    for hit in data.get("hits", []):
        slug = hit.get("slug", "")
        if "c2me" in slug.lower():
            return slug
    raise RuntimeError("Could not find a NeoForge 1.21.1 C2ME project on Modrinth.")


def resolve_project_slug(project_id):
    meta_path = os.path.join(META_CACHE_DIR, f"pid_{project_id}.json")
    if os.path.isfile(meta_path):
        return json.load(open(meta_path))["slug"]
    info = http_json(f"https://api.modrinth.com/v2/project/{project_id}")
    with open(meta_path, "w") as f:
        json.dump({"slug": info["slug"], "title": info.get("title", info["slug"])}, f)
    return info["slug"]


def fetch_mod_version(slug, optional=False):
    if slug == "c2me-neoforge":
        slug = find_c2me_neoforge_slug()
    meta_path = os.path.join(META_CACHE_DIR, f"mod_{slug}.json")
    if os.path.isfile(meta_path):
        rec = json.load(open(meta_path))
        dest = os.path.join(JAR_CACHE_DIR, rec["filename"])
        if os.path.isfile(dest):
            return rec

    loaders = urllib.parse.quote('["neoforge"]')
    gvs = urllib.parse.quote('["1.21.1"]')
    url = f"https://api.modrinth.com/v2/project/{slug}/version?loaders={loaders}&game_versions={gvs}"
    try:
        versions = http_json(url)
    except urllib.error.HTTPError as e:
        if optional and e.code == 404:
            return None
        raise
    if not versions:
        if optional:
            return None
        raise RuntimeError(f"No NeoForge 1.21.1 version found on Modrinth for '{slug}'")

    releases = [v for v in versions if v.get("version_type") == "release"]
    chosen = releases[0] if releases else versions[0]
    fobj = next((f for f in chosen["files"] if f.get("primary")), chosen["files"][0])
    dest = os.path.join(JAR_CACHE_DIR, fobj["filename"])
    if not os.path.isfile(dest):
        print(f"  DL {slug} {chosen['version_number']} -> {fobj['filename']}", flush=True)
        req = urllib.request.Request(fobj["url"], headers=HEADERS)
        with urllib.request.urlopen(req, timeout=120) as r, open(dest, "wb") as out:
            shutil.copyfileobj(r, out)
    sha = hashlib.sha256(open(dest, "rb").read()).hexdigest()

    req_deps = []
    for d in chosen.get("dependencies", []):
        if d.get("dependency_type") == "required" and d.get("project_id"):
            req_deps.append(d["project_id"])

    rec = {
        "slug": slug,
        "version": chosen["version_number"],
        "type": chosen.get("version_type", "?"),
        "filename": fobj["filename"],
        "sha256": sha,
        "req_project_ids": req_deps,
    }
    with open(meta_path, "w") as f:
        json.dump(rec, f, indent=2)
    return rec


def resolve_suite_mods(requested_slugs, perf_slugs, auto_add):
    resolved = {}
    queue_slugs = [("chunky", False)]
    for s in requested_slugs:
        queue_slugs.append((s, False))
    for s in perf_slugs:
        queue_slugs.append((s, False))
    for s in auto_add:
        queue_slugs.append((s, True))

    seen = set()
    auto_deps = []
    direct = set(requested_slugs) | set(perf_slugs) | {"chunky"}

    while queue_slugs:
        slug, opt = queue_slugs.pop(0)
        if slug in seen or slug in IGNORED_DEPS:
            continue
        seen.add(slug)
        rec = fetch_mod_version(slug, optional=opt)
        if rec is None:
            continue
        real_slug = rec["slug"]
        resolved[real_slug] = rec
        if real_slug not in direct and slug not in direct:
            auto_deps.append(real_slug)
        for dep in EXTRA_REQUIRED.get(real_slug, []):
            if dep not in seen:
                queue_slugs.append((dep, True))
        for pid in rec.get("req_project_ids", []):
            try:
                d_slug = resolve_project_slug(pid)
                if d_slug not in seen and d_slug not in IGNORED_DEPS:
                    queue_slugs.append((d_slug, True))
            except Exception as e:
                print(f"  WARN: could not resolve dep project_id={pid} for {real_slug}: {e}", flush=True)

    return resolved, sorted(set(auto_deps))


def populate_parity_base(resolved):
    if os.path.exists(PARITY_BASE_DIR):
        shutil.rmtree(PARITY_BASE_DIR)
    os.makedirs(os.path.join(PARITY_BASE_DIR, "mods"), exist_ok=True)
    os.symlink(os.path.join(NF_BASE_DIR, "libraries"), os.path.join(PARITY_BASE_DIR, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(NF_BASE_DIR, name), os.path.join(PARITY_BASE_DIR, name))
    for rec in resolved.values():
        shutil.copy2(os.path.join(JAR_CACHE_DIR, rec["filename"]),
                     os.path.join(PARITY_BASE_DIR, "mods", rec["filename"]))


# ---------------------------------------------------------------------------
# JVM args, GC & world/log analyzers
# ---------------------------------------------------------------------------
def jvm_args(gc_mode, gc_log_path):
    gc_log = f"-Xlog:gc=info:file={gc_log_path}:time,level,tags"
    if gc_mode == "zgc":
        return [
            "-Xms6G", "-Xmx6G",
            "-XX:+UseZGC", "-XX:+ZGenerational",
            f"-Dchunky.maxWorkingCount={MAX_WORKING}",
            gc_log,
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
        gc_log,
    ]


def parse_gc_log(path, wall_s):
    if not os.path.isfile(path):
        return {"count": 0, "total_ms": 0.0, "max_ms": 0.0, "pct": 0.0, "text": "?"}
    pauses = []
    pat = re.compile(r"Pause\s+.*?\s([\d.]+)ms\s*$")
    with open(path, "r", errors="replace") as f:
        for ln in f:
            m = pat.search(ln)
            if m:
                pauses.append(float(m.group(1)))
    if not pauses:
        return {"count": 0, "total_ms": 0.0, "max_ms": 0.0, "pct": 0.0, "text": "0p"}
    tot = sum(pauses)
    mx = max(pauses)
    pct = (tot / (max(0.1, wall_s) * 1000.0)) * 100.0
    return {
        "count": len(pauses),
        "total_ms": tot,
        "max_ms": mx,
        "pct": pct,
        "text": f"{len(pauses)}p/{tot:.0f}ms (max {mx:.0f}ms, {pct:.2f}%)",
    }


def dir_size_bytes(path):
    total = 0
    if not os.path.isdir(path):
        return 0
    for root, _, files in os.walk(path):
        for fn in files:
            try:
                total += os.path.getsize(os.path.join(root, fn))
            except OSError:
                pass
    return total


def analyze_log_health(log_path):
    warns = errs = exc = mixin_err = 0
    if not os.path.isfile(log_path):
        return {"warns": 0, "errs": 0, "exc": 0, "mixin_err": 0}
    with open(log_path, "r", errors="replace") as f:
        for ln in f:
            if "/WARN]" in ln:
                warns += 1
            if "/ERROR]" in ln or "/FATAL]" in ln:
                errs += 1
            if "Exception" in ln or "Error:" in ln:
                exc += 1
            if "Mixin apply" in ln or "InjectionError" in ln:
                mixin_err += 1
    return {"warns": warns, "errs": errs, "exc": exc, "mixin_err": mixin_err}


def percentile(sorted_vals, p):
    if not sorted_vals:
        return 0.0
    idx = min(len(sorted_vals) - 1, max(0, int(round((p / 100.0) * (len(sorted_vals) - 1)))))
    return sorted_vals[idx]


def inst_cps_summary(lines):
    rates = []
    pat = re.compile(r"Rate:\s*([\d.]+)\s*cps", re.IGNORECASE)
    for ln in lines:
        m = pat.search(ln)
        if m:
            v = float(m.group(1))
            if v > 0:
                rates.append(v)
    if not rates:
        return {"p10": 0.0, "med": 0.0, "p90": 0.0, "max": 0.0, "text": "—"}
    sr = sorted(rates)
    p10, med, p90, mx = percentile(sr, 10), statistics.median(sr), percentile(sr, 90), sr[-1]
    return {"p10": p10, "med": med, "p90": p90, "max": mx, "text": f"{p10:.1f}/{med:.1f}/{p90:.1f}/{mx:.1f}"}


def make_concorde_props(mode, stage_profiler=False, overrides=None):
    enabled = mode != "off"
    profile = "safe" if mode == "off" else mode
    is_geo = profile in ("geosleep", "turbo")
    is_turbo = profile == "turbo"
    is_dag = profile == "safe_dag"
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
        "wrapShortCircuit": "true",
        "baseHeightCache": "true",
        "surfaceCompiler": str(is_not_exact).lower(),
        "placementStreams": str(is_not_exact).lower(),
        "fastOre": str(is_not_exact).lower(),
        "diskColumns": str(is_not_exact).lower(),
        "fastJigsaw": "true",
        "fastLightSources": str(is_not_exact).lower(),
        "parallelStages": str(is_dag).lower(),
        "directNbtSerialize": "true",
        "negativeReadCache": "true",
        "fluidSkip": "true",
        "skipEmptyPoiEntities": "true",
        "pooledDeflate": "true",
        "cruiseMode": "true",
        "stageProfiler": str(stage_profiler).lower(),
        "debugCounters": "false",
        "pregenMode": "on",
        "compressionMode": "deflate",
        "deflateLevel": "1",
    }
    if overrides:
        props.update(overrides)
    return props


def prepare_run_dir(run_dir, resolved_mods, mode, gc_mode, gc_log_path, stage_profiler=False, prop_overrides=None):
    if os.path.exists(run_dir):
        shutil.rmtree(run_dir)
    os.makedirs(os.path.join(run_dir, "mods"), exist_ok=True)
    os.symlink(os.path.join(NF_BASE_DIR, "libraries"), os.path.join(run_dir, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(NF_BASE_DIR, name), os.path.join(run_dir, name))
    for rec in resolved_mods.values():
        shutil.copy2(os.path.join(JAR_CACHE_DIR, rec["filename"]),
                     os.path.join(run_dir, "mods", rec["filename"]))
    if mode != "vanilla":
        shutil.copy2(CONCORDE_JAR, os.path.join(run_dir, "mods", os.path.basename(CONCORDE_JAR)))
        cfg_dir = os.path.join(run_dir, "config")
        os.makedirs(cfg_dir, exist_ok=True)
        with open(os.path.join(cfg_dir, "folioschunkconcorde.properties"), "w") as f:
            for k, v in make_concorde_props(mode, stage_profiler, prop_overrides).items():
                f.write(f"{k}={v}\n")
    with open(os.path.join(run_dir, "user_jvm_args.txt"), "w") as f:
        f.write("\n".join(jvm_args(gc_mode, gc_log_path)) + "\n")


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
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        for ln in self.p.stdout:
            self.log_f.write(ln)
            self.q.put(ln)
        self.q.put(None)

    def send(self, cmd):
        self.p.stdin.write(cmd + "\n")
        self.p.stdin.flush()

    def wait_for(self, needle, timeout=360):
        lines = []
        t0 = time.monotonic()
        nl = needle.lower()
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
            lines.append(ln)
            lo = ln.lower()
            if "preparing crash report" in lo:
                time.sleep(1.0)
                self.kill()
                raise RuntimeError(f"Server crashed: {ln.strip()}")
            if nl in lo:
                return lines, time.monotonic() - t0

    def dump(self, cmd, tag):
        self.send(cmd)
        self.send(f"say {tag}")
        lines, _ = self.wait_for(tag, timeout=45)
        return "".join(lines)

    def run_chunky(self, cx, cz, radius, timeout=1200):
        self.send("chunky world minecraft:overworld")
        self.send("chunky shape square")
        self.send(f"chunky center {cx} {cz}")
        self.send(f"chunky radius {radius}")
        self.send("chunky start")
        lines, dt = self.wait_for("task finished", timeout=timeout)
        joined = "".join(lines)
        matches = re.findall(r"Processed:\s*(\d+)", joined)
        if not matches:
            raise RuntimeError(f"Could not parse 'Processed:' count.\nTail:\n{joined[-800:]}")
        n = int(matches[-1])
        return n, dt, n / dt, inst_cps_summary(lines)

    def stop(self):
        try:
            if self.p.poll() is None:
                self.send("stop")
                self.p.wait(timeout=90)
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


def run_one(suite_name, resolved_mods, gc_mode, rep, mode, radius=RADIUS,
            stage_profiler=False, prop_overrides=None, tag_suffix=""):
    label = f"{suite_name}_{gc_mode}_r{rep}_{mode}{tag_suffix}"
    run_dir = os.path.join(WORK_ROOT, label)
    log_path = os.path.join(OUT_DIR, f"{label}.log")
    gc_log_path = os.path.join(OUT_DIR, f"gc_{label}.log")
    print(f"\n=== [{label}] r={radius} gc={gc_mode} mwc={MAX_WORKING} left={time_left()/60:.1f}m ===", flush=True)
    prepare_run_dir(run_dir, resolved_mods, mode, gc_mode, gc_log_path, stage_profiler, prop_overrides)

    sess = ServerSession(run_dir, log_path)
    try:
        t_boot_0 = time.monotonic()
        sess.wait_for("Done (", timeout=360)
        boot_s = time.monotonic() - t_boot_0

        nw, tw, cw, _ = sess.run_chunky(0, 0, WARMUP_RADIUS, timeout=600)
        print(f"  boot={boot_s:.1f}s | warmup={nw}c in {tw:.1f}s ({cw:.2f} CPS)", flush=True)

        if mode != "vanilla" and stage_profiler:
            sess.send("concorde stages reset")
            sess.send("concorde stats reset")

        n, dt, cps, inst = sess.run_chunky(CENTER_X, CENTER_Z, radius, timeout=1500)
        print(f"  MEASURED={n}c in {dt:.1f}s ({cps:.2f} CPS | inst {inst['text']})", flush=True)

        stats = diag = stages = ""
        if mode != "vanilla":
            stats = sess.dump("concorde stats", "__STATS_END__")
            if mode != "off":
                diag = sess.dump("concorde diag", "__DIAG_END__")
            if stage_profiler:
                stages = sess.dump("concorde stages", "__STAGES_END__")

        sess.send("save-all flush")
        try:
            sess.wait_for("Saved the game", timeout=180)
        except Exception:
            pass
        sess.stop()

        world_dir = os.path.join(run_dir, "world")
        reg_bytes = dir_size_bytes(os.path.join(world_dir, "region"))
        ent_bytes = dir_size_bytes(os.path.join(world_dir, "entities"))
        poi_bytes = dir_size_bytes(os.path.join(world_dir, "poi"))
        disk_mb = (reg_bytes + ent_bytes + poi_bytes) / (1024 * 1024)
        kb_per_chunk = ((reg_bytes + ent_bytes + poi_bytes) / 1024.0) / max(1, n + nw)

        gc_info = parse_gc_log(gc_log_path, dt + tw + boot_s)
        health = analyze_log_health(log_path)
        free_heap = rx(r"freeHeap=(\d+)MB", stats, 1, "?")

        return {
            "suite": suite_name,
            "gc": gc_mode,
            "rep": rep,
            "mode": mode,
            "radius": radius,
            "chunks": n,
            "warmup_cps": cw,
            "boot_s": boot_s,
            "time_s": dt,
            "cps": cps,
            "inst_cps": inst,
            "disk_mb": disk_mb,
            "kb_per_chunk": kb_per_chunk,
            "gc": gc_info,
            "free_heap_mb": free_heap,
            "health": health,
            "stats": stats,
            "diag": diag,
            "stages": stages,
        }
    except Exception:
        sess.kill()
        sess.log_f.close()
        raise
    finally:
        if os.path.exists(run_dir):
            shutil.rmtree(run_dir, ignore_errors=True)


# ---------------------------------------------------------------------------
# Parity helper (reuses .github/parity.py NBT parser directly!)
# ---------------------------------------------------------------------------
def load_parity_module():
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "parity.py")
    spec = importlib.util.spec_from_file_location("concorde_parity", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def run_suite_parity(parity_mod, suite_name, resolved_mods, parity_radius):
    populate_parity_base(resolved_mods)
    parity_mod.RADIUS = parity_radius
    ref = parity_mod.run_world(f"{suite_name}_p_van", False, None)
    safe_ov = {
        "profile": "safe",
        "noiseBanding": "true",
        "dfCse": "true",
        "wrapShortCircuit": "true",
        "baseHeightCache": "true",
        "surfaceCompiler": "true",
        "placementStreams": "true",
        "fastOre": "true",
        "fastJigsaw": "true",
        "fastLightSources": "true",
        "directNbtSerialize": "true",
        "negativeReadCache": "true",
        "fluidSkip": "true",
        "skipEmptyPoiEntities": "true",
        "pooledDeflate": "true",
        "cruiseMode": "true",
        "pregenMode": "on",
    }
    got = parity_mod.run_world(f"{suite_name}_p_safe", True, safe_ov)
    n, miss, bt, bc, bmt, bmc, hmc, first = parity_mod.compare(ref, got)
    return {
        "suite": suite_name,
        "radius": parity_radius,
        "chunks": n,
        "miss": miss,
        "blk_total": bt,
        "blk_chunks": bc,
        "bio_total": bmt,
        "bio_chunks": bmc,
        "hm_chunks": hmc,
        "first": first,
    }


# ---------------------------------------------------------------------------
# Markdown formatting & analytics
# ---------------------------------------------------------------------------
def fmt_range(vals):
    return "—" if len(vals) < 2 else f"{min(vals):.2f}–{max(vals):.2f}"


def render_suite_md(sr):
    out = [f"\n---\n## Suite: `{sr['name']}` (perf=`{sr['perf']}`)\n"]
    if sr["soft_warnings"]:
        out.append("> **Compatibility notes:**\n")
        for w in sr["soft_warnings"]:
            out.append(f"> - {w}\n")
        out.append("\n")
    if sr["hard_conflicts"]:
        out.append("> **SKIPPED (Hard Conflict):**\n")
        for h in sr["hard_conflicts"]:
            out.append(f"> - {h}\n")
        return "".join(out)
    if sr.get("error"):
        out.append(f"> **Suite Error:** `{sr['error']}`\n")
        return "".join(out)

    out.append(f"- **Direct mods:** `{', '.join(sr['requested']) or 'vanilla'}` · **Perf:** `{', '.join(sr['perf_slugs']) or 'none'}` · **Auto-deps:** `{', '.join(sr['auto_deps']) or 'none'}`\n\n")

    for gc_mode in GC_LIST:
        sub = [r for r in sr["runs"] if r["gc"] == gc_mode]
        if not sub:
            continue
        by_mode = {}
        for r in sub:
            by_mode.setdefault(r["mode"], []).append(r)
        van_med = statistics.median([r["cps"] for r in by_mode["vanilla"]]) if "vanilla" in by_mode else None
        van_ms = (1000.0 / van_med) if van_med else None

        out.append(f"### GC: `{gc_mode}`\n")
        out.append("| Mode | Reps | Chunks | Boot | Warmup | Median Time | Median CPS | Range | Inst CPS (p10/med/p90/max) | vs Vanilla | Δ ms/c | Disk (KB/c) | GC (cnt/tot/max/%) | FreeHeap | Warn/Err |\n")
        out.append("|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|---|---:|---:|\n")
        for mode in MODES:
            rows = by_mode.get(mode, [])
            if not rows:
                continue
            med_t = statistics.median([r["time_s"] for r in rows])
            med_c = statistics.median([r["cps"] for r in rows])
            med_boot = statistics.median([r["boot_s"] for r in rows])
            med_wcps = statistics.median([r["warmup_cps"] for r in rows])
            cpss = [r["cps"] for r in rows]
            r0 = rows[0]
            vs_van = f"**{med_c/van_med:.2f}x ({(med_c/van_med-1)*100:+.1f}%)**" if van_med else "—"
            dms = f"{(1000.0/med_c - van_ms):+.1f}" if van_ms else "—"
            disk = f"{r0['disk_mb']:.1f}MB ({r0['kb_per_chunk']:.1f})"
            h = r0["health"]
            we = f"{h['warns']}/{h['errs']}"
            if h["mixin_err"]:
                we += f" (mx:{h['mixin_err']})"
            out.append(
                f"| **{mode}** | {len(rows)} | {r0['chunks']} | {med_boot:.1f}s | {med_wcps:.1f} | "
                f"{med_t:.1f}s | **{med_c:.2f}** | {fmt_range(cpss)} | {r0['inst_cps']['text']} | "
                f"{vs_van} | {dms} | {disk} | {r0['gc']['text']} | {r0['free_heap_mb']}MB | {we} |\n"
            )
        out.append("\n")

        # Concorde internal telemetry table
        diag_modes = [m for m in MODES if m not in ("vanilla", "off") and m in by_mode]
        if diag_modes:
            out.append("| Mode (rep0) | Noise (c @ avg / unif / spire) | Surface (avg / trim%) | LightSkip | GeoSleep (%, e, w/q, avg) | Features (fast/byp/fb/oreSkip/airFast) | CSE/Pure | DAG (run/def) | Jigsaw | IO (nbt/def/neg/fld/cru/mob) | `tb` | Fallback | Errs |\n")
            out.append("|---|---|---|---|---|---|---|---|---|---|---|---|---:|\n")
            for mode in diag_modes:
                r = by_mode[mode][0]
                s, d = r["stats"], r["diag"]
                noise = f"{rx(r'NOISE: chunks=(\d+)', s)}@{rx(r'NOISE:.*?avg=([\d.]+ms)', s)} / {rx(r'uniformSec=(\d+)', s)} / {rx(r'spireExt=(\d+)', s)}"
                surf = f"{rx(r'SURFACE:.*?avg=([\d.]+ms)', s)} ({rx(r'trimmed=([\d.]+%)', s)})"
                lskip = rx(r'lightSecSkip=(\d+)', s)
                geo = f"{rx(r'GEOSLEEP: sleeping=\d+ \(([^)]+)\)', s)} e={rx(r'eagerStruct=(\d+)', s)} w={rx(r'woke=(\d+)', s)}/{rx(r'queued=(\d+)', s)} ({rx(r'queued=\d+, avg=([\d.]+ms)', s)})"
                feat = f"{rx(r'placeFast=(\d+)', s)}/{rx(r'customBypass=(\d+)', s)}/{rx(r'fallback=(\d+)', s)}/{rx(r'oreSkip=\d+\(([\d.]+%)\)', s)}/{rx(r'oreAirFast=(\d+)', s)}"
                cse = f"{rx(r'cseDedup=(\d+)', s)}/{rx(r'pure=(\d+)', s)}"
                dag = f"{rx(r'parSteps=(\d+)', s)}/{rx(r'dagDef=(\d+)', s)}"
                jig = f"{rx(r'jigsawHit=\d+\(([\d.]+%)\)', s)}"
                io = f"{rx(r'directNbt=(\d+)', s)}/{rx(r'deflate=(\d+)', s)}/{rx(r'negHit=(\d+)', s)}/{rx(r'fluidSkip=(\d+)', s)}/{rx(r'cruiseSkip=(\d+)', s)}/{rx(r'mobSkip=(\d+)', s)}"
                tb = rx(r'tb=(true|false)', d)
                lfb = rx(r'lastFallback=([^\s)]+)', d)
                errs = rx(r'errs=(\d+)', s)
                out.append(f"| {mode} | {noise} | {surf} | {lskip} | {geo} | {feat} | {cse} | {dag} | {jig} | {io} | `{tb}` | `{lfb}` | {errs} |\n")
            out.append("\n")

    if sr.get("stage_profiles"):
        out.append("### Separate StageProfiler Pass (does NOT skew CPS above)\n")
        for sp in sr["stage_profiles"]:
            rows = []
            tot_all = 0.0
            for ln in sp["stages"].splitlines():
                m = re.search(r"(minecraft:\S+)\s+count=(\d+)\s+avg=([\d.]+ms)\s+total=([\d.]+)ms", ln)
                if m:
                    tot = float(m.group(4))
                    tot_all += tot
                    rows.append((m.group(1).replace("minecraft:", ""), m.group(2), m.group(3), tot))
            if rows:
                top_s = " · ".join(f"`{n}` {a} ({(t/max(1.0,tot_all))*100:.0f}%)" for n, _, a, t in rows[:8])
                out.append(f"- **`{sp['mode']}`** ({sp['cps']:.2f} CPS profiled): {top_s}\n")
        out.append("\n")

    if sr.get("ablation"):
        base_cps = sr["ablation"]["base"]["cps"]
        base_ms = 1000.0 / base_cps
        out.append("### Single-Module Ablation (`safe` baseline vs 1 module OFF)\n")
        out.append("| Removed Module | Time | CPS | Δ CPS | Δ % | Implied Value (ms/c) | Verdict |\n")
        out.append("|---|---:|---:|---:|---:|---:|---|\n")
        out.append(f"| *(full `safe` baseline)* | {sr['ablation']['base']['time_s']:.1f}s | **{base_cps:.2f}** | 0.00 | 0.0% | 0.0 | BASE |\n")
        ranked = sorted(sr["ablation"]["rows"], key=lambda x: x["cps"])  # lowest CPS when removed = highest value!
        for row in ranked:
            dcps = row["cps"] - base_cps
            dpct = (dcps / base_cps) * 100.0
            val_ms = (1000.0 / row["cps"]) - base_ms
            if val_ms >= 0.8:
                verdict = "KEEP (strong)"
            elif val_ms >= 0.2:
                verdict = "KEEP"
            elif val_ms > -0.3:
                verdict = "NEUTRAL"
            else:
                verdict = "DROP?"
            out.append(f"| `-{row['module']}` | {row['time_s']:.1f}s | {row['cps']:.2f} | {dcps:+.2f} | {dpct:+.1f}% | {val_ms:+.2f} | {verdict} |\n")
        out.append("\n")

    if sr.get("parity"):
        p = sr["parity"]
        status = "OK (HM=0, Bio=0)" if (p["miss"] == 0 and p["bio_chunks"] == 0 and p["hm_chunks"] == 0) else "CHECK DIFF"
        out.append(f"### `.mca` Parity (`vanilla` vs `safe`, `r={p['radius']}`): **{status}**\n")
        out.append("| Chunks (miss) | Block Diffs (chunks) | Biome Diffs | HM Diffs | First Diff |\n")
        out.append("|---:|---:|---:|---:|---|\n")
        out.append(f"| {p['chunks']} ({p['miss']}) | {p['blk_total']} ({p['blk_chunks']}) | {p['bio_total']} ({p['bio_chunks']}) | {p['hm_chunks']} | {p['first']} |\n\n")

    return "".join(out)


def render_verdict(all_suites):
    out = ["\n---\n## Overnight Auto-Analysis & Verdict\n"]
    out.append(f"- **Total runtime:** `{(time.monotonic() - START_MONO)/60:.1f} min` / `{MAX_WALL_SEC/60:.0f} min` budget\n")
    summary_rows = []
    for sr in all_suites:
        if sr.get("hard_conflicts") or sr.get("error") or not sr.get("runs"):
            continue
        by_m = {}
        for r in sr["runs"]:
            if r["gc"] == GC_LIST[0]:
                by_m.setdefault(r["mode"], []).append(r["cps"])
        if "vanilla" in by_m:
            v = statistics.median(by_m["vanilla"])
            s = statistics.median(by_m["safe"]) if "safe" in by_m else None
            d = statistics.median(by_m["safe_dag"]) if "safe_dag" in by_m else None
            g = statistics.median(by_m["geosleep"]) if "geosleep" in by_m else None
            t = statistics.median(by_m["turbo"]) if "turbo" in by_m else None
            summary_rows.append((sr["name"], sr["perf"], v, s, d, g, t))

    if summary_rows:
        out.append("\n| Suite | Perf | Vanilla | `safe` | `safe_dag` | `geosleep` | `turbo` |\n")
        out.append("|---|---|---:|---:|---:|---:|---:|\n")
        for name, perf, v, s, d, g, t in summary_rows:
            fmt = lambda x: f"{x:.1f} ({(x/v-1)*100:+.0f}%)" if x else "—"
            out.append(f"| `{name}` | `{perf}` | {v:.1f} | {fmt(s)} | {fmt(d)} | {fmt(g)} | {fmt(t)} |\n")

    for sr in all_suites:
        if sr.get("ablation"):
            base_cps = sr["ablation"]["base"]["cps"]
            ranked = sorted(sr["ablation"]["rows"], key=lambda x: x["cps"])
            top3 = [f"`{r['module']}` ({base_cps - r['cps']:+.2f} CPS)" for r in ranked[:3]]
            drops = [f"`{r['module']}` ({base_cps - r['cps']:+.2f} CPS)" for r in ranked if r["cps"] > base_cps + 0.25]
            out.append(f"\n- **Top 3 modules (`{sr['name']}`):** {', '.join(top3)}\n")
            if drops:
                out.append(f"- **Candidates to review/remove:** {', '.join(drops)}\n")
    return "".join(out)


def flush_summary(all_suites, manifest_lines, raw_blocks):
    env_txt = open(os.path.join(OUT_DIR, "env.txt")).read().strip() if os.path.isfile(os.path.join(OUT_DIR, "env.txt")) else ""
    head = (
        f"# Concorde v6.0 Overnight Worldgen Lab (`preset={PRESET}`, `r={RADIUS}`, `reps={REPS}`, `mwc={MAX_WORKING}`, `gc={gc_arg}`)\n"
        f"**Environment:** `{env_txt.replace(chr(10), '` · `')}`\n"
    )
    body = "".join(render_suite_md(sr) for sr in all_suites)
    verdict = render_verdict(all_suites)
    full_md = head + body + verdict

    with open(os.path.join(OUT_DIR, "summary.md"), "w") as f:
        f.write(full_md)
    with open(os.path.join(OUT_DIR, "results.json"), "w") as f:
        json.dump(all_suites, f, indent=2, default=str)

    sp = os.environ.get("GITHUB_STEP_SUMMARY")
    if sp:
        with open(sp, "w") as f:
            f.write(full_md)
            if manifest_lines:
                f.write("\n<details><summary>Pinned mods manifest (all suites)</summary>\n\n```\n" + "\n".join(sorted(set(manifest_lines))) + "\n```\n</details>\n")
            if raw_blocks:
                f.write("\n<details><summary>Raw stats, diag & stages</summary>\n\n```\n" + "\n\n".join(raw_blocks[-30:]) + "\n```\n</details>\n")


def main():
    suites = build_suites()
    all_suites = []
    manifest_lines = []
    raw_blocks = []
    parity_mod = load_parity_module() if RUN_PARITY else None
    parity_radius = 64 if len(suites) > 1 else 128

    ablation_done = False

    for suite in suites:
        if not has_budget(240):
            print(f"[BUDGET] Stopping before suite '{suite['name']}' ({time_left()/60:.1f}m left).", flush=True)
            break

        perf_slugs = PERF_STACK_MAP.get(suite["perf"], [])
        hard, soft, auto_add = analyze_compat(suite["mods"], perf_slugs)
        sr = {
            "name": suite["name"],
            "perf": suite["perf"],
            "requested": suite["mods"],
            "perf_slugs": perf_slugs,
            "auto_deps": [],
            "hard_conflicts": hard,
            "soft_warnings": soft,
            "runs": [],
            "stage_profiles": [],
            "ablation": None,
            "parity": None,
            "error": None,
        }
        all_suites.append(sr)

        if hard:
            print(f"[CONFLICT] Skipping '{suite['name']}': {hard}", flush=True)
            if len(suites) == 1:
                flush_summary(all_suites, manifest_lines, raw_blocks)
                raise SystemExit(1)
            flush_summary(all_suites, manifest_lines, raw_blocks)
            continue

        try:
            resolved, auto_deps = resolve_suite_mods(suite["mods"], perf_slugs, auto_add)
            sr["auto_deps"] = auto_deps
            for rec in resolved.values():
                manifest_lines.append(f"{rec['slug']}\t{rec['version']}\t{rec['type']}\t{rec['filename']}\t{rec['sha256'][:16]}")
            print(f"\n### Suite '{suite['name']}' resolved {len(resolved)} jars (auto-deps: {auto_deps})", flush=True)

            # Headline CPS matrix (StageProfiler strictly OFF!)
            for gc_mode in GC_LIST:
                for rep in range(REPS):
                    order = MODES if (rep % 2 == 0) else list(reversed(MODES))
                    for mode in order:
                        if not has_budget(180):
                            print("[BUDGET] Skipping remaining headline runs to save summary.", flush=True)
                            break
                        res = run_one(suite["name"], resolved, gc_mode, rep, mode, radius=RADIUS)
                        sr["runs"].append(res)
                        if res["stats"] or res["diag"]:
                            raw_blocks.append(f"--- {suite['name']} {gc_mode} r{rep} {mode} ---\n{res['stats']}\n{res['diag']}")

            # Separate StageProfiler diagnostic pass (never contaminates headline CPS!)
            if RUN_STAGE_PROFILE and has_budget(240):
                for pm in [m for m in ("safe", "safe_dag", "geosleep") if m in MODES][:2]:
                    if not has_budget(240):
                        break
                    pr = run_one(suite["name"], resolved, GC_LIST[0], 0, pm,
                                 radius=min(RADIUS, 320), stage_profiler=True, tag_suffix="_prof")
                    sr["stage_profiles"].append({"mode": pm, "cps": pr["cps"], "stages": pr["stages"]})
                    raw_blocks.append(f"--- STAGE {suite['name']} {pm} ---\n{pr['stages']}")

            # Single-module ablation (runs once on terratonic or single suite to fit 6h cleanly)
            should_ablate = RUN_ABLATION and not ablation_done and (len(suites) == 1 or suite["name"] == "terratonic")
            if should_ablate and has_budget(300):
                ablation_done = True
                ab_r = min(RADIUS, 320)
                base_r = run_one(suite["name"], resolved, GC_LIST[0], 0, "safe",
                                 radius=ab_r, tag_suffix="_abBASE")
                ab_rows = []
                for mod_key in ABLATION_TOGGLES:
                    if not has_budget(180):
                        break
                    rr = run_one(suite["name"], resolved, GC_LIST[0], 0, "safe",
                                 radius=ab_r, prop_overrides={mod_key: "false"}, tag_suffix=f"_no_{mod_key}")
                    ab_rows.append({"module": mod_key, "time_s": rr["time_s"], "cps": rr["cps"]})
                sr["ablation"] = {"base": {"time_s": base_r["time_s"], "cps": base_r["cps"]}, "rows": ab_rows}

            # Per-suite .mca parity check
            if RUN_PARITY and has_budget(240):
                sr["parity"] = run_suite_parity(parity_mod, suite["name"], resolved, parity_radius)

        except Exception as e:
            sr["error"] = f"{type(e).__name__}: {e}"
            print(f"[ERROR] Suite '{suite['name']}' failed: {sr['error']}", flush=True)

        flush_summary(all_suites, manifest_lines, raw_blocks)

    flush_summary(all_suites, manifest_lines, raw_blocks)
    print("\n=== Overnight Worldgen Lab Complete ===", flush=True)


if __name__ == "__main__":
    main()
