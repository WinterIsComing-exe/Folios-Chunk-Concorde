import glob
import hashlib
import importlib.util
import json
import os
import queue
import re
import shutil
import signal
import statistics
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone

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
FAILURES_DIR = os.path.join(OUT_DIR, "failures")
WORK_ROOT = "/tmp/mc-runs"

START_MONO = time.monotonic()
MAX_WALL_SEC = int(os.environ.get("CONCORDE_MAX_WALL_MIN", "335")) * 60

VALID_PRESETS = {
    "smoke", "quick_lab", "core_overnight", "full_release_suite", "terratonic",
    "vanilla_only", "biomes_o_plenty", "mega_structures", "caves_and_biomes",
    "soak_100k", "custom",
}
PRESET = os.environ.get("BENCH_PRESET", "core_overnight").strip().lower()
if PRESET not in VALID_PRESETS:
    raise SystemExit(f"Invalid preset '{PRESET}'. Allowed: {sorted(VALID_PRESETS)}")

PERF_STACK = os.environ.get("PERF_STACK", "none").strip().lower()
RADIUS = int(os.environ.get("CONCORDE_RADIUS", "400"))
REPS = max(1, int(os.environ.get("CONCORDE_REPS", "3")))
MAX_WORKING = int(os.environ.get("CONCORDE_MAX_WORKING", "50"))
# The dimension Chunky generates, for the benchmark and the terrain gate.
DIMENSION = os.environ.get("CONCORDE_DIMENSION") or "minecraft:overworld"
MWC_LIST = [int(x.strip()) for x in os.environ.get("CONCORDE_MWC_LIST", "").split(",") if x.strip()]
THREADS_LIST = [int(x.strip()) for x in os.environ.get("CONCORDE_THREADS_LIST", "").split(",") if x.strip()]
RUN_PARITY = os.environ.get("CONCORDE_RUN_PARITY", "true").lower() == "true"
RUN_ABLATION = os.environ.get("CONCORDE_RUN_ABLATION", "true").lower() == "true"
RUN_STAGE_PROFILE = os.environ.get("CONCORDE_RUN_STAGE_PROFILE", "true").lower() == "true"
RUN_JFR = os.environ.get("CONCORDE_RUN_JFR", "false").lower() == "true"

CENTER_X = 15000
CENTER_Z = 15000
WARMUP_RADIUS = 128

gc_arg = os.environ.get("CONCORDE_GC", "g1").strip().lower()
if gc_arg == "all":
    GC_LIST = ["g1", "parallel", "zgc"]
elif gc_arg == "both":
    GC_LIST = ["g1", "zgc"]
else:
    GC_LIST = [x.strip() for x in gc_arg.split(",") if x.strip()]
for g in GC_LIST:
    if g not in {"g1", "parallel", "zgc"}:
        raise SystemExit(f"Invalid GC '{g}'. Allowed: g1, parallel, zgc, both, all")

# Other worldgen mods, run in place of Concorde so they share a runner and seed.
COMPETITORS = {
    "c2me": ["c2me-neoforge"],
    "noisiumed": ["noisiumed"],
    "zfastnoise": ["zfastnoise"],
    "lithium": ["lithium", "scalablelux"],
    "noisium": ["noisium"],
    "modernfix": ["modernfix"],
    "moonrise": ["moonrise-opt"],
    "create": ["create"],
}
COMPETITOR_JARS = {}
CONCORDE_MODES = ("subsonic", "supersonic", "supersonic-cut", "supersonic-spin")


def is_concorde(mode):
    """True for Concorde alone or with a companion, e.g. 'supersonic+zfastnoise'."""
    return mode.split("+")[0] in CONCORDE_MODES


def companions(mode):
    """Other mods a mode installs: a competitor alone, or companions stacked on Concorde."""
    if mode in COMPETITORS:
        return COMPETITORS[mode]
    return [j for c in mode.split("+")[1:] for j in COMPETITORS[c]]


MODE_ALIAS = {"safe": "subsonic", "safe_dag": "supersonic", "parallel": "supersonic"}
RAW_MODES = [m.strip().lower() for m in os.environ.get("CONCORDE_MODES", "vanilla,subsonic,supersonic").split(",") if m.strip()]
MODES = []
for m in RAW_MODES:
    nm = MODE_ALIAS.get(m, m)
    base, *extra = nm.split("+")
    if not (nm in {"vanilla", *CONCORDE_MODES} | set(COMPETITORS)
            or (base in CONCORDE_MODES and extra and all(c in COMPETITORS for c in extra))):
        raise SystemExit(f"Invalid mode '{m}'. Allowed: vanilla, subsonic, supersonic, supersonic-cut, {', '.join(COMPETITORS)}")
    if nm not in MODES:
        MODES.append(nm)

os.makedirs(JAR_CACHE_DIR, exist_ok=True)
os.makedirs(META_CACHE_DIR, exist_ok=True)
os.makedirs(OUT_DIR, exist_ok=True)
os.makedirs(FAILURES_DIR, exist_ok=True)
os.makedirs(WORK_ROOT, exist_ok=True)

HEADERS = {"User-Agent": "concorde-worldgen-lab/8.0"}
IGNORED_DEPS = {"fabric-api", "fabricloader", "fabric", "neoforge", "forge", "minecraft", "java"}

EXTRA_REQUIRED = {
    "terralith": ["lithostitched"],
    "tectonic": ["lithostitched"],
    "biomes-o-plenty": ["glitchcore", "terrablender"],
    "oh-the-biomes-weve-gone": ["terrablender"],
    "regions-unexplored": ["lithostitched"],
    "natures-spirit": ["terrablender", "lithostitched"],
    "ct-overhaul-village": ["lithostitched"],
    "towns-and-towers": ["cristellib"],
    "yungs-better-caves": ["yungs-api"],
}

PERF_STACK_MAP = {
    "none": [],
    "scalablelux": ["scalablelux"],
    "lithium": ["lithium"],
    "zfastnoise": ["zfastnoise"],
    "noisiumed": ["noisiumed"],
    "slo": ["structure-layout-optimizer"],
    "c2me": ["c2me-neoforge"],
    "sl_lithium": ["scalablelux", "lithium"],
    "zfastnoise_sl_li": ["zfastnoise", "scalablelux", "lithium"],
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

SUBSONIC_ABLATION_TOGGLES = [
    ("noiseBanding", "false"),
    ("dfCse", "false"),
    ("wrapShortCircuit", "false"),
    ("surfaceCompiler", "false"),
    ("placementStreams", "false"),
    ("fastOre", "false"),
    ("fastLightSources", "false"),
    ("checkDynamicLightBlocks", "false"),
    ("directNbtSerialize", "false"),
    ("pooledDeflate", "false"),
    ("deflateLevel", "1"),
]

MEGA_JIGSAW_TOGGLES = [
    ("fastJigsaw", "false"),
    ("jigsawLayout", "false"),
]

BIOME_OVERHAULS = {"biomes-o-plenty", "oh-the-biomes-weve-gone", "regions-unexplored", "natures-spirit"}
VILLAGE_OVERHAULS = {"ct-overhaul-village", "towns-and-towers", "repurposed-structures-forge"}


def time_left():
    return MAX_WALL_SEC - (time.monotonic() - START_MONO)


def has_budget(min_sec=180):
    return time_left() > min_sec


STALL_DUMP_SEC = float(os.environ.get("CONCORDE_STALL_DUMP_SEC", "4"))
STABILITY_WINDOW_SEC = 30.0


def summarise_stacks(jstack_text):
    """The server thread's top frames, and what the other busy threads are doing."""
    server, others = [], {}
    for block in (jstack_text or "").split("\n\n"):
        head = re.match(r'"([^"]+)"', block.strip())
        if not head:
            continue
        frames = [l.strip()[3:] for l in block.splitlines() if l.strip().startswith("at ")]
        if head.group(1) == "Server thread":
            server = frames[:14]
        elif frames and re.match(r"(Worker-|IO-Worker|C2ME|concorde|Concorde)", head.group(1)):
            key = (re.sub(r"\d+", "#", head.group(1)), " <- ".join(f.split("(")[0] for f in frames[:3]))
            others[key] = others.get(key, 0) + 1
    out = ["    server thread:"] + [f"      {f}" for f in server]
    out += [f"    {n}x {name}: {top}" for (name, top), n in sorted(others.items(), key=lambda kv: -kv[1])[:10]]
    return "\n".join(out)


def report_stability(label, timeline, stacks):
    """Throughput per 30s window and every pause over STALL_DUMP_SEC, so a slow patch can be located."""
    if len(timeline) < 2:
        return
    windows, start_t, start_v = [], timeline[0][0], timeline[0][1]
    for t, v in timeline[1:]:
        if t - start_t >= STABILITY_WINDOW_SEC:
            windows.append((v - start_v) / (t - start_t))
            start_t, start_v = t, v
    if windows:
        ordered = sorted(windows)
        print(f"  STABILITY [{label}] {len(windows)} windows of {STABILITY_WINDOW_SEC:.0f}s: "
              f"lowest={ordered[0]:.1f} p10={ordered[len(ordered) // 10]:.1f} median={ordered[len(ordered) // 2]:.1f} "
              f"highest={ordered[-1]:.1f} chunks/s", flush=True)
        print(f"  STABILITY [{label}] in order: " + " ".join(f"{w:.0f}" for w in windows), flush=True)
    pauses = [(t1, v0, t1 - t0) for (t0, v0), (t1, _) in zip(timeline, timeline[1:]) if t1 - t0 > STALL_DUMP_SEC]
    print(f"  STABILITY [{label}] pauses over {STALL_DUMP_SEC:.0f}s: {len(pauses)}, "
          f"{sum(p[2] for p in pauses):.0f}s in total", flush=True)
    for end, done, length in sorted(pauses, key=lambda p: -p[2])[:8]:
        print(f"  STABILITY [{label}]   {length:.1f}s ending at {end:.0f}s, after {done} chunks", flush=True)
    for at, done, text in stacks:
        print(f"  STABILITY [{label}] threads during a pause at {at:.0f}s ({done} chunks):\n{text}", flush=True)


def measured_timeout(radius, is_soak):
    """Seconds to allow one measured pregen. Large radii get time for 8 chunks/s, within the job's budget."""
    chunks = (2 * ((radius + 15) // 16) + 1) ** 2
    limit = max(4800 if is_soak else 1500, chunks // 8)
    return int(max(60, min(limit, time_left() - 60)))


def build_suites():
    if PRESET == "smoke":
        return [{"name": "vanilla_only", "mods": [], "perf": "none"}]
    if PRESET == "quick_lab":
        return [
            {"name": "vanilla_only", "mods": [], "perf": "none"},
            {"name": "terratonic", "mods": ["terralith", "tectonic"], "perf": "none"},
            {"name": "mega_structures", "mods": ["terralith", "tectonic", "ct-overhaul-village", "when-dungeons-arise", "repurposed-structures-forge", "dungeons-and-taverns"], "perf": "none"},
        ]
    if PRESET == "core_overnight":
        return [
            {"name": "vanilla_only", "mods": [], "perf": "none"},
            {"name": "terratonic", "mods": ["terralith", "tectonic"], "perf": "none"},
            {"name": "terratonic_sl_li", "mods": ["terralith", "tectonic"], "perf": "sl_lithium"},
            {"name": "mega_structures", "mods": ["terralith", "tectonic", "ct-overhaul-village", "when-dungeons-arise", "repurposed-structures-forge", "dungeons-and-taverns"], "perf": "none"},
        ]
    if PRESET == "full_release_suite":
        return [
            {"name": "vanilla_only", "mods": [], "perf": "none"},
            {"name": "terratonic", "mods": ["terralith", "tectonic"], "perf": "none"},
            {"name": "terratonic_sl_li", "mods": ["terralith", "tectonic"], "perf": "sl_lithium"},
            {"name": "terratonic_zfastnoise", "mods": ["terralith", "tectonic"], "perf": "zfastnoise_sl_li"},
            {"name": "bop_villages", "mods": ["biomes-o-plenty", "ct-overhaul-village", "towns-and-towers"], "perf": "none"},
            {"name": "mega_structures", "mods": ["terralith", "tectonic", "ct-overhaul-village", "when-dungeons-arise", "repurposed-structures-forge", "dungeons-and-taverns"], "perf": "none"},
            {"name": "ru_better_caves", "mods": ["regions-unexplored", "yungs-better-caves", "when-dungeons-arise"], "perf": "none"},
        ]
    if PRESET == "soak_100k":
        return [{"name": "mega_structures", "mods": ["terralith", "tectonic", "ct-overhaul-village", "when-dungeons-arise", "repurposed-structures-forge", "dungeons-and-taverns"], "perf": PERF_STACK}]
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
    hard, soft, auto_add = [], [], []
    if "terralith" in all_s and "william-wythers-overhauled-overworld" in all_s:
        hard.append("Terralith + WWOO both heavily replace vanilla overworld biomes without a dedicated compat datapack.")
    if "c2me-neoforge" in all_s and ("noisiumed" in all_s or "zfastnoise" in all_s):
        hard.append("C2ME + Noisiumed/zFastNoise conflict on chunk noise generation hooks.")

    tb_biomes = all_s & BIOME_OVERHAULS
    if "terralith" in all_s and tb_biomes:
        auto_add.append("terrablender")
        soft.append(f"Terralith + {', '.join(sorted(tb_biomes))}: works via TerraBlender (auto-added).")
    if len(tb_biomes) >= 2:
        soft.append(f"Multiple major biome mods stacked ({', '.join(sorted(tb_biomes))}) — biome weight slots shared.")
    villages = all_s & VILLAGE_OVERHAULS
    if len(villages) >= 2:
        soft.append(f"Multiple village overhauls active ({', '.join(sorted(villages))}) — occasional structure overlap possible.")
    if "zfastnoise" in all_s:
        soft.append("zFastNoise active: Concorde yields noise/router mixins (NoiseGenDoFill, NoiseChunkBand, RandomState, WrapPrelim, BaseHeight); keeps parallel stages active for v8.0 CI testing.")
    if "lithium" in all_s:
        soft.append("Lithium active: Concorde rebuilds each section's block counts after writing it, so Lithium's tracking stays correct.")
    if "structure-layout-optimizer" in all_s:
        soft.append("SLO active: Concorde yields JigsawLayoutMixin and StructureTemplateMixin automatically.")
    return hard, soft, auto_add


def _urlopen_retry(req_or_url, timeout=30):
    delays = (2, 6, 15)
    last = None
    for i in range(len(delays) + 1):
        try:
            req = req_or_url if isinstance(req_or_url, urllib.request.Request) else urllib.request.Request(req_or_url, headers=HEADERS)
            return urllib.request.urlopen(req, timeout=timeout)
        except urllib.error.HTTPError as e:
            if e.code < 429 or i == len(delays):
                raise
            last = e
        except (urllib.error.URLError, TimeoutError, OSError) as e:
            if i == len(delays):
                raise
            last = e
        time.sleep(delays[i])
    raise last


def http_json(url):
    with _urlopen_retry(url, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def find_c2me_neoforge_slug():
    try:
        http_json("https://api.modrinth.com/v2/project/c2me-neoforge")
        return "c2me-neoforge"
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
        with open(meta_path) as f:
            return json.load(f)["slug"]
    info = http_json(f"https://api.modrinth.com/v2/project/{project_id}")
    with open(meta_path, "w") as f:
        json.dump({"slug": info["slug"], "title": info.get("title", info["slug"])}, f)
    return info["slug"]


def fetch_mod_version(slug, optional=False):
    if slug == "c2me-neoforge":
        slug = find_c2me_neoforge_slug()
    meta_path = os.path.join(META_CACHE_DIR, f"mod_{slug}.json")
    if os.path.isfile(meta_path):
        with open(meta_path) as f:
            rec = json.load(f)
        if os.path.isfile(os.path.join(JAR_CACHE_DIR, rec["filename"])):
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

    versions.sort(key=lambda v: v.get("date_published", ""), reverse=True)
    releases = [v for v in versions if v.get("version_type") == "release"]
    chosen = releases[0] if releases else versions[0]
    fobj = next((f for f in chosen["files"] if f.get("primary")), chosen["files"][0])
    dest = os.path.join(JAR_CACHE_DIR, fobj["filename"])
    if not os.path.isfile(dest):
        print(f"  DL {slug} {chosen['version_number']} -> {fobj['filename']}", flush=True)
        req = urllib.request.Request(fobj["url"], headers=HEADERS)
        with _urlopen_retry(req, timeout=120) as r, open(dest, "wb") as out:
            shutil.copyfileobj(r, out)
    with open(dest, "rb") as f:
        sha = hashlib.sha256(f.read()).hexdigest()

    req_deps = [d["project_id"] for d in chosen.get("dependencies", [])
                if d.get("dependency_type") == "required" and d.get("project_id")]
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
    queue_slugs = [("chunky", False)] + [(s, False) for s in requested_slugs] + [(s, False) for s in perf_slugs] + [(s, True) for s in auto_add]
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


def jvm_args(gc_mode, gc_log_path, mwc):
    gc_log = f"-Xlog:gc=info:file={gc_log_path}:time,level,tags"
    common = [
        "-Xms6G", "-Xmx6G",
        "-XX:+AlwaysPreTouch", "-XX:+DisableExplicitGC", "-XX:+PerfDisableSharedMem",
        f"-Dchunky.maxWorkingCount={mwc}", gc_log,
    ]
    if gc_mode == "zgc":
        return common + ["-XX:+UseZGC", "-XX:+ZGenerational"]
    if gc_mode == "parallel":
        return common + ["-XX:+UseParallelGC", "-XX:NewRatio=2", "-XX:SurvivorRatio=8"]
    return common + [
        "-XX:+UseG1GC", "-XX:G1HeapRegionSize=4M", "-XX:MaxGCPauseMillis=200",
        "-XX:+UnlockExperimentalVMOptions", "-XX:G1NewSizePercent=30",
        "-XX:G1MaxNewSizePercent=40", "-XX:G1ReservePercent=20",
        "-XX:InitiatingHeapOccupancyPercent=15",
    ]


def _parse_gc_ts(line):
    m = re.match(r"\[(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d+)", line)
    if not m:
        return None
    try:
        return datetime.fromisoformat(m.group(1)).replace(tzinfo=timezone.utc).timestamp()
    except Exception:
        return None


def parse_gc_log(path, wall_s, t0_wall=None, t1_wall=None):
    if not os.path.isfile(path):
        return {"count": 0, "total_ms": 0.0, "max_ms": 0.0, "pct": 0.0, "alloc_mb_s": 0.0, "text": "?"}
    pauses = []
    reclaimed_mb = 0.0
    pat_p = re.compile(r"Pause\s+.*?\s([\d.]+)ms\s*$")
    pat_h = re.compile(r"(\d+)M(?:\(\d+%\))?->(\d+)M")
    with open(path, "r", errors="replace") as f:
        for ln in f:
            if t0_wall is not None and t1_wall is not None:
                ts = _parse_gc_ts(ln)
                if ts is not None and (ts < t0_wall - 1.0 or ts > t1_wall + 1.0):
                    continue
            mp = pat_p.search(ln)
            if mp:
                pauses.append(float(mp.group(1)))
            mh = pat_h.search(ln)
            if mh:
                diff = int(mh.group(1)) - int(mh.group(2))
                if diff > 0:
                    reclaimed_mb += diff
    span = max(0.1, (t1_wall - t0_wall) if (t0_wall and t1_wall and t1_wall > t0_wall) else wall_s)
    alloc_mb_s = reclaimed_mb / span
    if not pauses:
        return {"count": 0, "total_ms": 0.0, "max_ms": 0.0, "pct": 0.0, "alloc_mb_s": alloc_mb_s, "text": f"0p ({alloc_mb_s:.0f}MB/s)"}
    tot = sum(pauses)
    mx = max(pauses)
    pct = (tot / (span * 1000.0)) * 100.0
    return {
        "count": len(pauses),
        "total_ms": tot,
        "max_ms": mx,
        "pct": pct,
        "alloc_mb_s": alloc_mb_s,
        "text": f"{len(pauses)}p/{tot:.0f}ms (max {mx:.0f}ms, {pct:.2f}%, {alloc_mb_s:.0f}MB/s)",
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


def world_bytes(run_dir):
    wd = os.path.join(run_dir, "world")
    return (dir_size_bytes(os.path.join(wd, "region"))
            + dir_size_bytes(os.path.join(wd, "entities"))
            + dir_size_bytes(os.path.join(wd, "poi")))


def analyze_log_health(log_path):
    warns = errs = exc = mixin_err = 0; cl, seen = [], set()
    if not os.path.isfile(log_path):
        return {"warns": 0, "errs": 0, "exc": 0, "mixin_err": 0, "concorde_logs": []}
    with open(log_path, "r", errors="replace") as f:
        for ln in f:
            if "/WARN]" in ln: warns += 1
            if "/ERROR]" in ln or "/FATAL]" in ln: errs += 1
            if "Exception" in ln or "Error:" in ln: exc += 1
            if "Mixin apply" in ln or "InjectionError" in ln: mixin_err += 1
            if "[Concorde" in ln and ("WARN]" in ln or "ERROR]" in ln or "FATAL]" in ln or "DF compile:" in ln or "Latched" in ln):
                msg = re.sub(r"^\[[^\]]+\]\s*\[[^\]]+\]:\s*", "", ln.strip())
                if msg not in seen and len(cl) < 20: seen.add(msg); cl.append(msg)
    return {"warns": warns, "errs": errs, "exc": exc, "mixin_err": mixin_err, "concorde_logs": cl}


def percentile(sorted_vals, p):
    if not sorted_vals:
        return 0.0
    idx = min(len(sorted_vals) - 1, max(0, int(round((p / 100.0) * (len(sorted_vals) - 1)))))
    return sorted_vals[idx]


def inst_cps_summary(lines):
    rates = []
    zero_rates = 0
    pat = re.compile(r"Rate:\s*([\d.]+)\s*cps", re.IGNORECASE)
    for ln in lines:
        m = pat.search(ln)
        if m:
            v = float(m.group(1))
            if v > 0:
                rates.append(v)
            else:
                zero_rates += 1
    if not rates:
        return {"p10": 0.0, "med": 0.0, "p90": 0.0, "max": 0.0, "zero_rates": zero_rates, "text": "—"}
    sr = sorted(rates)
    p10, med, p90, mx = percentile(sr, 10), statistics.median(sr), percentile(sr, 90), sr[-1]
    return {"p10": p10, "med": med, "p90": p90, "max": mx, "zero_rates": zero_rates, "text": f"{p10:.1f}/{med:.1f}/{p90:.1f}/{mx:.1f}"}


def make_concorde_props(mode, stage_profiler=False, overrides=None):
    # supersonic-cut: supersonic plus the guessed height ceiling (off by default in the mod).
    is_cut = (mode == "supersonic-cut")
    # supersonic-spin: supersonic with vanilla's chunk unload loop, to measure what calming it is worth.
    is_spin = (mode == "supersonic-spin")
    is_super = is_cut or is_spin or mode == "supersonic"
    props = {
        "enabled": "true",
        "profile": "supersonic" if (is_cut or is_spin) else mode,
        "calmUnloading": str(not is_spin).lower(),
        "noiseBanding": "true",
        "jaggedGuard": "true",
        "dfCse": "true",
        "wrapShortCircuit": "true",
        "surfaceCompiler": "true",
        "placementStreams": "true",
        "fastOre": "true",
        "fastJigsaw": "true",
        "jigsawLayout": "true",
        "fastLightSources": "true",
        "checkDynamicLightBlocks": "true",
        "parallelStages": str(is_super).lower(),
        "parallelSpawn": "false",
        "parallelMaxThreads": "0",
        "directNbtSerialize": "true",
        "pooledDeflate": "true",
        "stageProfiler": str(stage_profiler).lower(),
        "debugCounters": "false",
        "compressionMode": "server",
        "deflateLevel": "6",
        "configVersion": "2",
    }
    if is_cut:
        props["unsafeHeightShortcut"] = "true"
    if overrides:
        props.update(overrides)
    return props


def prepare_run_dir(run_dir, resolved_mods, mode, gc_mode, gc_log_path, mwc, stage_profiler=False, prop_overrides=None):
    if os.path.exists(run_dir):
        shutil.rmtree(run_dir)
    os.makedirs(os.path.join(run_dir, "mods"), exist_ok=True)
    os.symlink(os.path.join(NF_BASE_DIR, "libraries"), os.path.join(run_dir, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(NF_BASE_DIR, name), os.path.join(run_dir, name))
    for rec in resolved_mods.values():
        shutil.copy2(os.path.join(JAR_CACHE_DIR, rec["filename"]),
                     os.path.join(run_dir, "mods", rec["filename"]))
    for rec in COMPETITOR_JARS.get(mode, {}).values():
        shutil.copy2(os.path.join(JAR_CACHE_DIR, rec["filename"]),
                     os.path.join(run_dir, "mods", rec["filename"]))
    if is_concorde(mode):
        shutil.copy2(CONCORDE_JAR, os.path.join(run_dir, "mods", os.path.basename(CONCORDE_JAR)))
        cfg_dir = os.path.join(run_dir, "config")
        os.makedirs(cfg_dir, exist_ok=True)
        with open(os.path.join(cfg_dir, "folioschunkconcorde.properties"), "w") as f:
            for k, v in make_concorde_props(mode.split("+")[0], stage_profiler, prop_overrides).items():
                f.write(f"{k}={v}\n")
    with open(os.path.join(run_dir, "user_jvm_args.txt"), "w") as f:
        f.write("\n".join(jvm_args(gc_mode, gc_log_path, mwc)) + "\n")


def capture_forensics(label, run_dir, log_path, jstack_text=""):
    dest = os.path.join(FAILURES_DIR, label)
    os.makedirs(dest, exist_ok=True)
    for src, name in [
        (log_path, "server.log"),
        (os.path.join(run_dir, "logs", "latest.log"), "latest.log"),
        (os.path.join(run_dir, "logs", "debug.log"), "debug.log"),
        (os.path.join(run_dir, "user_jvm_args.txt"), "user_jvm_args.txt"),
        (os.path.join(run_dir, "config", "folioschunkconcorde.properties"), "folioschunkconcorde.properties"),
    ]:
        if os.path.isfile(src):
            try:
                shutil.copy2(src, os.path.join(dest, name))
            except Exception:
                pass
    if jstack_text:
        try:
            with open(os.path.join(dest, "jstack.txt"), "w") as jf:
                jf.write(jstack_text)
        except Exception:
            pass
    for pat in (os.path.join(run_dir, "crash-reports", "*.txt"), os.path.join(run_dir, "hs_err_pid*.log")):
        for fp in glob.glob(pat):
            try:
                shutil.copy2(fp, dest)
            except Exception:
                pass


def diagnose_failure(log_text, jstack_text):
    combined = (log_text + "\n" + jstack_text).lower()
    if "found one java-level deadlock" in combined:
        return "DEADLOCK (Java-level deadlock in jstack)"
    if "semaphore.acquire" in combined and ("levelchunksection.acquire" in combined or "palettedcontainer.acquire" in combined):
        return "SELF_LOCK (PalettedContainer double acquire)"
    if "accessing palettedcontainer from multiple threads" in combined:
        return "THREADING_DETECTOR (Cross-thread PalettedContainer access)"
    if "accessing legacyrandomsource from multiple threads" in combined:
        return "THREADING_DETECTOR (Cross-thread LegacyRandomSource access)"
    if "outofmemoryerror" in combined or "gc overhead limit exceeded" in combined:
        return "OOM (Heap exhausted)"
    if "illegalclassloaderror" in combined or "classnotfoundexception" in combined:
        return "MIXIN_CLASSLOAD (Illegal inner class in mixin package)"
    if "injectionerror" in combined or "mixin apply" in combined:
        return "MIXIN_INJECTION (Mixin injection error or signature mismatch)"
    if "concurrentmodificationexception" in combined:
        return "CONCURRENT_MOD (Unsafe collection mutation)"
    if "timeout waiting for 'done ('" in combined:
        return "BOOT_STALL (Server thread blocked before startup complete)"
    return "UNKNOWN_FAILURE (Inspect logs & jstack in artifacts)"


class ServerSession:
    def __init__(self, cwd, log_path, label="", cpus=None):
        self.cwd = cwd
        self.label = label
        self.log_path = log_path
        self.log_f = open(log_path, "w", buffering=1)
        self.p = subprocess.Popen(
            (["taskset", "-c", cpus] if cpus else []) + ["bash", "run.sh", "nogui"],
            cwd=cwd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            bufsize=1,
            start_new_session=True,
        )
        self.q = queue.Queue()
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        for ln in self.p.stdout:
            self.log_f.write(ln)
            self.q.put((time.monotonic(), ln))
        self.q.put((time.monotonic(), None))

    def get_java_pid(self):
        try:
            out = subprocess.run(["pgrep", "-P", str(self.p.pid)], capture_output=True, text=True)
            pids = out.stdout.strip().split()
            return int(pids[0]) if pids else self.p.pid
        except Exception:
            return self.p.pid

    def _capture_jstack(self):
        java_pid = self.get_java_pid()
        try:
            res = subprocess.run(["jstack", "-l", str(java_pid)], capture_output=True, text=True, timeout=8)
            raw = res.stdout
            if not raw:
                return ""
            lines = raw.splitlines()
            filtered = []
            keep = False
            for ln in lines:
                if any(tag in ln for tag in ('"Server thread"', '"Worker-Main', '"Concorde-', '"IO-Worker', "Java-level deadlock")):
                    keep = True
                elif ln.startswith('"') and not any(tag in ln for tag in ('"Server thread"', '"Worker-Main', '"Concorde-', '"IO-Worker')):
                    keep = False
                if keep:
                    filtered.append(ln)
            return "\n".join(filtered) if filtered else raw[:4000]
        except Exception as e:
            return f"(jstack capture failed: {e})"

    def _dump_and_kill(self, lines):
        jstack_text = self._capture_jstack()
        if jstack_text:
            lines.append("\n--- JSTACK THREAD DUMP ---\n" + jstack_text + "\n")
        capture_forensics(self.label, self.cwd, self.log_path, jstack_text)
        self.kill()

    def send(self, cmd):
        self.p.stdin.write(cmd + "\n")
        self.p.stdin.flush()

    def wait_for(self, needle, timeout=150, track_chunky=False, sample_cb=None, expected_total=0):
        lines = []
        t0 = time.monotonic()
        last_prog_ts = t0
        last_prog_val = None
        max_gap_s = 0.0
        stall_dumped = False
        timeline, stacks, dumped_for = [], [], None
        next_sample = t0 + 60.0
        nl = needle.lower()

        def pause_due(now):
            return (last_prog_val is not None and now - last_prog_ts > STALL_DUMP_SEC
                    and dumped_for != last_prog_val and len(stacks) < 4
                    and last_prog_val < 0.99 * expected_total)

        while True:
            rem = timeout - (time.monotonic() - t0)
            if rem <= 0:
                self._dump_and_kill(lines)
                raise TimeoutError(f"Timeout waiting for '{needle}' after {timeout}s\n--- TAIL ---\n{''.join(lines[-80:])}")
            poll_wait = min(rem, 1.0 if track_chunky else 5.0 if sample_cb else rem)
            try:
                ts, ln = self.q.get(timeout=poll_wait)
            except queue.Empty:
                now = time.monotonic()
                if track_chunky:
                    gap = now - last_prog_ts
                    if gap > max_gap_s:
                        max_gap_s = gap
                    if pause_due(now):
                        dumped_for = last_prog_val
                        stacks.append((now - t0, last_prog_val, summarise_stacks(self._capture_jstack())))
                    if gap > 30.0 and not stall_dumped:
                        stall_dumped = True
                        js = self._capture_jstack()
                        capture_forensics(f"{self.label}_stall", self.cwd, self.log_path, js)
                        print(f"  WARN: [{self.label}] Chunky stall gap {gap:.1f}s (>30s), captured jstack.", flush=True)
                if sample_cb and now >= next_sample:
                    next_sample = now + 60.0
                    sample_cb()
                continue
            if ln is None:
                self._dump_and_kill(lines)
                raise RuntimeError(f"Server exited (EOF) before '{needle}'\n--- TAIL ---\n{''.join(lines[-80:])}")
            lines.append(ln)
            lo = ln.lower()
            if "preparing crash report" in lo:
                for _ in range(10):
                    if glob.glob(os.path.join(self.cwd, "crash-reports", "*.txt")):
                        break
                    time.sleep(0.5)
                self._dump_and_kill(lines)
                raise RuntimeError(f"Server crashed: {ln.strip()}")
            if track_chunky:
                mp = re.search(r"Processed:\s*(\d+)", ln)
                if mp:
                    val = int(mp.group(1))
                    if last_prog_val is None or val > last_prog_val:
                        gap = ts - last_prog_ts
                        if gap > max_gap_s:
                            max_gap_s = gap
                        last_prog_ts = ts
                        last_prog_val = val
                        timeline.append((ts - t0, val))
                    elif pause_due(ts):
                        dumped_for = last_prog_val
                        stacks.append((ts - t0, val, summarise_stacks(self._capture_jstack())))
            if sample_cb and ts >= next_sample:
                next_sample = ts + 60.0
                sample_cb()
            if nl in lo:
                if track_chunky:
                    gap = ts - last_prog_ts
                    if gap > max_gap_s:
                        max_gap_s = gap
                if track_chunky:
                    report_stability(self.label, timeline, stacks)
                return lines, ts - t0, max_gap_s

    def dump(self, cmd, tag):
        self.send(cmd)
        self.send(f"say {tag}")
        lines, _, _ = self.wait_for(tag, timeout=60)
        return "".join(lines)

    def run_chunky(self, cx, cz, radius, timeout=1500, sample_cb=None):
        self.send(f"chunky world {DIMENSION}")
        self.send("chunky pattern region")
        self.send("chunky shape square")
        self.send(f"chunky center {cx} {cz}")
        self.send(f"chunky radius {radius}")
        self.send("chunky start")
        lines, dt, max_gap_s = self.wait_for("task finished", timeout=timeout, track_chunky=True, sample_cb=sample_cb,
                                             expected_total=(2 * ((radius + 15) // 16) + 1) ** 2)
        joined = "".join(lines)
        matches = re.findall(r"Processed:\s*(\d+)", joined)
        if not matches:
            raise RuntimeError(f"Could not parse 'Processed:' count.\nTail:\n{joined[-800:]}")
        n = int(matches[-1])
        return n, dt, n / dt, inst_cps_summary(lines), max_gap_s

    def stop(self):
        try:
            if self.p.poll() is None:
                self.send("stop")
                try:
                    self.p.wait(timeout=30)
                except subprocess.TimeoutExpired:
                    print(f"  WARN: [{self.label}] stop hung >30s", flush=True)
                    js = self._capture_jstack()
                    print("--- STOP JSTACK ---\n" + js + "\n---", flush=True)
                    capture_forensics(f"{self.label}_stop", self.cwd, self.log_path, js)
                    self.kill()
        except Exception:
            self.kill()
        finally:
            self.log_f.close()

    def kill(self):
        try:
            os.killpg(os.getpgid(self.p.pid), signal.SIGKILL)
        except Exception:
            try:
                self.p.kill()
            except Exception:
                pass


def rx(pat, txt, g=1, d="?"):
    m = re.search(pat, txt)
    return m.group(g) if m else d


def rx_int(pat, txt, d=0):
    v = rx(pat, txt, 1, None)
    try:
        return int(v) if v is not None else d
    except Exception:
        return d


def rx_float(pat, txt, d=0.0):
    v = rx(pat, txt, 1, None)
    try:
        return float(v) if v is not None else d
    except Exception:
        return d


def _parse_bytes(txt):
    m = re.match(r"([\d.]+)\s*(B|kB|MB|GB)?", txt.strip())
    if not m: return 0.0
    v = float(m.group(1)); u = m.group(2) or "B"
    return v * {"B": 1, "kB": 1024, "MB": 1048576, "GB": 1073741824}.get(u, 1)

def summarize_jfr(jfr_path, label):
    js = subprocess.run(["jfr", "summary", jfr_path], capture_output=True, text=True, timeout=30)
    if js.returncode != 0: print(f"  WARN: [{label}] jfr summary rc={js.returncode}: {js.stderr[:200]}", flush=True)
    dumper = os.path.join(os.path.dirname(os.path.abspath(__file__)), "JfrStacks.java")
    je = subprocess.run(["java", dumper, jfr_path], capture_output=True, text=True, timeout=180)
    leaf, inc, chains, noise, threads = {}, {}, {}, {}, {}
    def clean(frame):
        cls, name = frame.split("#", 1)
        name = re.sub(r"\$(mixinextras\$[a-z]+\$|z[a-z]{2}[0-9]+\$folioschunkconcorde\$)", "$", name)
        return cls, cls.split(".")[-1] + "." + name
    for ln in je.stdout.splitlines():
        parts_ = ln.split("\t")
        if len(parts_) < 2: continue
        tn = re.sub(r"[-# ]*\d+$", "", parts_[0])
        threads[tn] = threads.get(tn, 0) + 1
        frames = [clean(f) for f in parts_[1:]]
        short = [s for _, s in frames]
        leaf[short[0]] = leaf.get(short[0], 0) + 1
        for key in {s for c, s in frames if c.startswith(("com.folios.", "net.minecraft."))}:
            inc[key] = inc.get(key, 0) + 1
        chain, last = [], None
        for x in short:
            if x != last: chain.append(x)
            last = x
        key = " <- ".join(chain[:12]); chains[key] = chains.get(key, 0) + 1
        # who asks for vanilla-path noise: skip the noise frames themselves
        if "NormalNoise.getValue" in short:
            rest = chain[chain.index("NormalNoise.getValue") + 1:]
            key = " <- ".join(rest[:9]); noise[key] = noise.get(key, 0) + 1
    ja = subprocess.run(["jfr", "print", "--events", "jdk.ObjectAllocationSample", jfr_path], capture_output=True, text=True, timeout=45)
    alloc, w_cur = {}, 0.0
    for ln in ja.stdout.splitlines():
        mw = re.search(r"weight = (.+)", ln)
        if mw: w_cur = _parse_bytes(mw.group(1))
        mc = re.search(r"objectClass = ([^\s(]+)", ln)
        if mc: alloc[mc.group(1)] = alloc.get(mc.group(1), 0.0) + w_cur; w_cur = 0.0
    jp = subprocess.run(["jfr", "print", "--events", "jdk.ThreadPark", jfr_path], capture_output=True, text=True, timeout=45)
    parks, d_cur = {}, 0.0
    for ln in jp.stdout.splitlines():
        md = re.search(r"duration = ([\d.]+)\s*(ns|us|ms|s)", ln)
        if md: d_cur = float(md.group(1)) * {"ns": 1e-6, "us": 1e-3, "ms": 1.0, "s": 1e3}[md.group(2)]
        mp = re.search(r"parkedClass = ([^\s(]+)", ln)
        if mp: k = mp.group(1); parks[k] = (parks.get(k, (0, 0.0))[0] + 1, parks.get(k, (0, 0.0))[1] + d_cur); d_cur = 0.0
    parts = [js.stdout[:1200].strip()]
    parts.append("Top Leaf (Self-Time) Frames:\n" + "\n".join(f"  {c:6d}  {f}" for f, c in sorted(leaf.items(), key=lambda x: -x[1])[:45]))
    parts.append("Top Inclusive Frames:\n" + "\n".join(f"  {c:6d}  {f}" for f, c in sorted(inc.items(), key=lambda x: -x[1])[:60]))
    parts.append("Top Call Chains:\n" + "\n".join(f"  {c:6d}  {f}" for f, c in sorted(chains.items(), key=lambda x: -x[1])[:45]))
    parts.append("Callers Of NormalNoise.getValue:\n" + "\n".join(f"  {c:6d}  {f}" for f, c in sorted(noise.items(), key=lambda x: -x[1])[:25]))
    parts.append("Samples By Thread:\n" + "\n".join(f"  {c:6d}  {f}" for f, c in sorted(threads.items(), key=lambda x: -x[1])[:15]))
    parts.append("Top Allocations (MB):\n" + "\n".join(f"  {b/1048576:6.1f}MB  {k}" for k, b in sorted(alloc.items(), key=lambda x: -x[1])[:10]))
    sites = {}
    jsites = subprocess.run(["java", dumper, jfr_path, "alloc"], capture_output=True, text=True, timeout=180)
    for ln in jsites.stdout.splitlines():
        cells = ln.split("\t")
        if len(cells) < 3:
            continue
        # Past the first frame, library plumbing is skipped so the caller that matters is shown.
        frames = cells[2:3] + [f for f in cells[3:] if not f.startswith(("com.google.common.", "java."))]
        chain = " <- ".join(clean(f)[1] for f in frames[:6])
        key = f"{cells[0].split('.')[-1]} at {chain}"
        sites[key] = sites.get(key, 0.0) + float(cells[1])
    parts.append("Top Allocation Sites (MB):\n" + "\n".join(f"  {b/1048576:6.1f}MB  {k}" for k, b in sorted(sites.items(), key=lambda x: -x[1])[:25]))
    parts.append("Top Thread Parks:\n" + "\n".join(f"  {v[0]:5d}x {v[1]:7.1f}ms  {k}" for k, v in sorted(parks.items(), key=lambda x: -x[1][1])[:10]))
    return "\n\n".join(parts)

def proc_cpu_seconds(pid):
    try:
        with open(f"/proc/{pid}/stat") as f:
            parts = f.read().rsplit(")", 1)[1].split()
        return (int(parts[11]) + int(parts[12])) / os.sysconf("SC_CLK_TCK")
    except Exception:
        return 0.0


def thread_cpu_times(pid):
    """CPU seconds of every live thread, keyed by thread id, with the thread's name."""
    out = {}
    hz = os.sysconf("SC_CLK_TCK")
    for stat in glob.glob(f"/proc/{pid}/task/*/stat"):
        try:
            with open(stat) as f:
                head, tail = f.read().rsplit(")", 1)
            fields = tail.split()
            out[stat.split("/")[4]] = (head.split("(", 1)[1], (int(fields[11]) + int(fields[12])) / hz)
        except (OSError, IndexError, ValueError):
            pass
    return out


def thread_group(name):
    """Thread names are cut to 15 characters by Linux."""
    for prefix, group in (("Server thread", "server"), ("Worker-", "workers"), ("Concorde-", "concorde"),
                          ("IO-Worker", "io"), ("GC ", "gc"), ("G1 ", "gc"), ("C1 ", "jit"), ("C2 ", "jit")):
        if name.startswith(prefix):
            return group
    return "other"


def thread_cpu_by_group(before, after):
    groups = {}
    for tid, (name, secs) in after.items():
        used = secs - before.get(tid, (name, 0.0))[1]
        groups[thread_group(name)] = groups.get(thread_group(name), 0.0) + max(0.0, used)
    return groups


def run_one(suite_name, resolved_mods, gc_mode, rep, mode, radius=RADIUS, mwc=MAX_WORKING,
            stage_profiler=False, prop_overrides=None, tag_suffix="", use_jfr=False, is_soak=False,
            cpus=None, inspect=None):
    label = f"{suite_name}_{gc_mode}_r{rep}_{mode}{tag_suffix}"
    run_dir = os.path.join(WORK_ROOT, label)
    log_path = os.path.join(OUT_DIR, f"{label}.log")
    gc_log_path = os.path.join(OUT_DIR, f"gc_{label}.log")
    print(f"\n=== [{label}] r={radius} gc={gc_mode} mwc={mwc} left={time_left()/60:.1f}m ===", flush=True)
    prepare_run_dir(run_dir, resolved_mods, mode, gc_mode, gc_log_path, mwc, stage_profiler, prop_overrides)

    sess = ServerSession(run_dir, log_path, label, cpus)
    soak_samples = []
    jfr_summary = ""
    try:
        _, boot_s, _ = sess.wait_for("Done (", timeout=180)
        sess.send("save-all flush")
        sess.wait_for("Saved the game", timeout=120)
        spawn_bytes = world_bytes(run_dir)

        nw, tw, cw, _, _ = sess.run_chunky(0, 0, WARMUP_RADIUS, timeout=600)
        print(f"  boot={boot_s:.1f}s | warmup={nw}c in {tw:.1f}s ({cw:.2f} CPS)", flush=True)

        if is_concorde(mode):
            sess.send("concorde stats reset")
            if stage_profiler:
                sess.send("concorde stages reset")

        java_pid = sess.get_java_pid()
        jfr_path = os.path.join(OUT_DIR, f"{label}.jfr")
        if use_jfr:
            # Deep feature stacks would otherwise lose the bottom frames that say which mailbox ran them.
            subprocess.run(["jcmd", str(java_pid), "JFR.configure", "stackdepth=256"],
                           capture_output=True, text=True, timeout=15)
            subprocess.run(["jcmd", str(java_pid), "JFR.start", "name=concorde", "settings=profile"],
                           capture_output=True, text=True, timeout=15)

        def soak_cb():
            if is_concorde(mode):
                sess.send("concorde stats")
                sess.send("concorde diag")
                soak_samples.append(time.monotonic())

        t_meas_0 = time.time()
        cpu_0 = proc_cpu_seconds(java_pid)
        threads_0 = thread_cpu_times(java_pid)
        n, dt, cps, inst, max_gap_s = sess.run_chunky(
            CENTER_X, CENTER_Z, radius, timeout=measured_timeout(radius, is_soak),
            sample_cb=(soak_cb if is_soak else None))
        t_meas_1 = time.time()
        cores_used = max(0.0, proc_cpu_seconds(java_pid) - cpu_0) / max(0.001, t_meas_1 - t_meas_0)
        thread_cpu = thread_cpu_by_group(threads_0, thread_cpu_times(java_pid))

        if use_jfr:
            subprocess.run(["jcmd", str(java_pid), "JFR.dump", "name=concorde", f"filename={jfr_path}"],
                           capture_output=True, text=True, timeout=30)
            subprocess.run(["jcmd", str(java_pid), "JFR.stop", "name=concorde"],
                           capture_output=True, text=True, timeout=15)
            jfr_summary = summarize_jfr(jfr_path, label)

        print(f"  MEASURED={n}c in {dt:.1f}s ({cps:.2f} CPS | inst {inst['text']} | maxGap={max_gap_s:.1f}s | zRate={inst['zero_rates']} | cores={cores_used:.2f} | cpu_ms/chunk={cores_used * 1000.0 / max(0.001, cps):.1f})", flush=True)

        stats = diag = stages = post_flush_stats = ""
        if is_concorde(mode):
            stats = sess.dump("concorde stats", "__STATS_END__")
            diag = sess.dump("concorde diag", "__DIAG_END__")
            if stage_profiler:
                stages = sess.dump("concorde stages", "__STAGES_END__")

        sess.send("save-all flush")
        sess.wait_for("Saved the game", timeout=240)
        if is_concorde(mode):
            post_flush_stats = sess.dump("concorde stats", "__PF_STATS_END__")
        sess.stop()
        inspected = inspect(run_dir) if inspect else None

        tot_bytes = world_bytes(run_dir)
        gen_bytes = max(0, tot_bytes - spawn_bytes)
        disk_mb = tot_bytes / (1024 * 1024)
        kb_per_chunk = (gen_bytes / 1024.0) / max(1, n + nw)

        gc_info = parse_gc_log(gc_log_path, dt, t_meas_0, t_meas_1)
        health = analyze_log_health(log_path)
        free_heap = rx_int(r"freeHeap=(\d+)MB", stats, -1)
        full_c = rx_int(r"full=(\d+)", stats, 0)
        def_c = rx_int(r"deflate=(\d+)", stats, 0)
        pf_def_c = rx_int(r"deflate=(\d+)", post_flush_stats, 0)
        def_ratio = (def_c / max(1, full_c)) if (def_c > 0 and full_c > 0) else 0.0

        return {
            "suite": suite_name,
            "gc_mode": gc_mode,
            "gc_info": gc_info,
            "rep": rep,
            "mode": mode,
            "mwc": mwc,
            "radius": radius,
            "chunks": n,
            "warmup_cps": cw,
            "boot_s": boot_s,
            "time_s": dt,
            "cps": cps,
            "inst_cps": inst,
            "max_gap_s": max_gap_s,
            "zero_rates": inst["zero_rates"],
            "disk_mb": disk_mb,
            "kb_per_chunk": kb_per_chunk,
            "free_heap_mb": free_heap,
            "deflate_count": def_c,
            "post_flush_deflate": pf_def_c,
            "full_count": full_c,
            "deflate_ratio": def_ratio,
            "health": health,
            "stats": stats,
            "diag": diag,
            "stages": stages,
            "jfr_summary": jfr_summary,
            "soak_sample_count": len(soak_samples),
            "thread_cpu": thread_cpu,
            "cores_used": cores_used,
            "jfr_path": jfr_path if use_jfr else None,
            "inspected": inspected,
        }
    except Exception:
        capture_forensics(label, run_dir, log_path)
        sess.kill()
        sess.log_f.close()
        raise
    finally:
        if os.path.exists(run_dir):
            shutil.rmtree(run_dir, ignore_errors=True)


def load_parity_module():
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "parity.py")
    spec = importlib.util.spec_from_file_location("concorde_parity", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def run_suite_parity(parity_mod, suite_name, resolved_mods, parity_radius):
    populate_parity_base(resolved_mods)
    sub_ov = {
        "profile": "subsonic",
        "noiseBanding": "true",
        "dfCse": "true",
        "wrapShortCircuit": "true",
        "surfaceCompiler": "true",
        "placementStreams": "true",
        "fastOre": "true",
        "fastJigsaw": "true",
        "jigsawLayout": "true",
        "fastLightSources": "true",
        "checkDynamicLightBlocks": "true",
        "directNbtSerialize": "true",
        "pooledDeflate": "true",
    }
    sup_ov = dict(sub_ov, profile="supersonic", parallelStages="true")

    checks = []
    patches = [("ow0", 0, 0)] if PRESET in ("smoke", "quick_lab") else [("ow0", 0, 0), ("ow_far", -15000, -15000)]
    for ptag, cx, cz in patches:
        if not has_budget(240):
            break
        ref_ow = parity_mod.run_world(f"{suite_name}_{ptag}_van", False, None, "minecraft:overworld", cx, cz, parity_radius)
        for cname, with_jar, ov in [
            (f"{ptag}:vanilla_ctrl", False, None),
            (f"{ptag}:subsonic", True, sub_ov),
            (f"{ptag}:supersonic", True, sup_ov),
        ]:
            if not has_budget(180):
                break
            got = parity_mod.run_world(f"{suite_name}_{cname.replace(':', '_')}", with_jar, ov,
                                       "minecraft:overworld", cx, cz, parity_radius)
            d = parity_mod.compare(ref_ow, got)
            d["label"] = cname
            checks.append(d)

    return {"suite": suite_name, "radius": parity_radius, "checks": checks}


def fmt_range(vals):
    return "—" if len(vals) < 2 else f"{min(vals):.2f}–{max(vals):.2f}"


def _agg_telemetry(rows):
    def med_float(pat):
        vals = [rx_float(pat, r["stats"], -1.0) for r in rows]
        vals = [v for v in vals if v >= 0]
        return statistics.median(vals) if vals else 0.0

    def med_int(pat):
        vals = [rx_int(pat, r["stats"], -1) for r in rows]
        vals = [v for v in vals if v >= 0]
        return int(round(statistics.median(vals))) if vals else 0

    def max_int(pat):
        vals = [rx_int(pat, r["stats"], 0) for r in rows]
        return max(vals) if vals else 0

    return {
        "noise_c": med_int(r"NOISE: chunks=(\d+)"),
        "noise_ms": med_float(r"NOISE:.*?avg=([\d.]+)ms"),
        "solid": med_int(r"solidSec=(\d+)"),
        "intv": med_int(r"intvOk=(\d+)"),
        "intv_fail": rx(r"intvFail=([^\s|]+)", rows[-1]["stats"], 1, "?"),
        "spire": max_int(r"spireExt=(\d+)"),
        "surf_ms": med_float(r"SURFACE:.*?avg=([\d.]+)ms"),
        "surf_trim": med_float(r"trimmed=([\d.]+)%"),
        "lskip": med_int(r"lightSecSkip=(\d+)"),
        "ore_pct": med_float(r"oreSkip=\d+\(([\d.]+)%\)"),
        "cse": med_int(r"cseDedup=(\d+)"),
        "pure": med_int(r"pure=(\d+)"),
        "comp": med_int(r"compiled=(\d+)"),
        "par_steps": med_int(r"parSteps=(\d+)"),
        "dag_def": med_int(r"dagDef=(\d+)"),
        "par_fb": max_int(r"STRUCT/PAR:.*?fb=(\d+)"),
        "save_def": max_int(r"saveDef=(\d+)"),
        "jig_pct": med_float(r"jigsawHit=\d+\(([\d.]+)%\)"),
        "deflate": max(r["deflate_count"] for r in rows),
        "pf_deflate": max(r["post_flush_deflate"] for r in rows),
        "def_ratio": max(r["deflate_ratio"] for r in rows),
        "errs": max_int(r"errs=(\d+)"),
    }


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
        out.append(f"> **Suite Error [{diagnose_failure(sr['error'], '')}]:** `{sr['error']}`\n")
        if not sr.get("runs"):
            return "".join(out)

    out.append(f"- **Direct mods:** `{', '.join(sr['requested']) or 'vanilla'}` · **Perf:** `{', '.join(sr['perf_slugs']) or 'none'}` · **Auto-deps:** `{', '.join(sr['auto_deps']) or 'none'}`\n\n")

    for gc_mode in GC_LIST:
        sub = [r for r in sr["runs"] if r["gc_mode"] == gc_mode]
        if not sub:
            continue
        by_mode = {}
        for r in sub:
            by_mode.setdefault(r["mode"], []).append(r)
        van_med = statistics.median([r["cps"] for r in by_mode["vanilla"]]) if "vanilla" in by_mode else None
        van_ms = (1000.0 / van_med) if van_med else None

        out.append(f"### GC: `{gc_mode}`\n")
        out.append("| Mode | Reps | Chunks | Boot | Warmup | Med Time | Med CPS | Range | vs Vanilla | Δ ms/c | MaxGap | Disk (KB/c) | Worst GC | FreeHeap (min) | Warn/Err (max) |\n")
        out.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|---:|\n")
        for mode in MODES:
            rows = by_mode.get(mode, [])
            if not rows:
                continue
            med_t = statistics.median([r["time_s"] for r in rows])
            med_c = statistics.median([r["cps"] for r in rows])
            med_boot = statistics.median([r["boot_s"] for r in rows])
            med_wcps = statistics.median([r["warmup_cps"] for r in rows])
            med_kb = statistics.median([r["kb_per_chunk"] for r in rows])
            med_mb = statistics.median([r["disk_mb"] for r in rows])
            max_gap = max(r["max_gap_s"] for r in rows)
            gap_s = f"**{max_gap:.1f}s (STALL)**" if max_gap > 30.0 else f"{max_gap:.1f}s"
            worst_gc = max(rows, key=lambda r: r["gc_info"]["pct"])["gc_info"]["text"]
            heaps = [r["free_heap_mb"] for r in rows if r["free_heap_mb"] >= 0]
            min_heap = f"{min(heaps)}MB" if heaps else "?MB"
            max_w = max(r["health"]["warns"] for r in rows)
            max_e = max(r["health"]["errs"] for r in rows)
            max_mx = max(r["health"]["mixin_err"] for r in rows)
            we = f"{max_w}/{max_e}" + (f" (mx:{max_mx})" if max_mx else "")
            vs_van = f"**{med_c/van_med:.2f}x ({(med_c/van_med-1)*100:+.1f}%)**" if van_med else "—"
            dms = f"{(1000.0/med_c - van_ms):+.1f}" if van_ms else "—"
            out.append(
                f"| **{mode}** | {len(rows)} | {rows[0]['chunks']} | {med_boot:.1f}s | {med_wcps:.1f} | "
                f"{med_t:.1f}s | **{med_c:.2f}** | {fmt_range([r['cps'] for r in rows])} | "
                f"{vs_van} | {dms} | {gap_s} | {med_mb:.1f}MB ({med_kb:.1f}) | {worst_gc} | {min_heap} | {we} |\n"
            )
        out.append("\n")

        diag_modes = [m for m in MODES if m != "vanilla" and m in by_mode]
        if diag_modes:
            out.append("| Mode (med/max) | Noise (c@ms / solid / intv / fail / spire) | Surface (ms / trim%) | LightSkip | OreSkip% | CSE/Pure/Comp | DAG (run/def/fb/saveDef) | JigHit% | Deflate (pre / postFlush) | Errs |\n")
            out.append("|---|---|---|---|---:|---|---|---:|---|---:|\n")
            for mode in diag_modes:
                t = _agg_telemetry(by_mode[mode])
                out.append(
                    f"| {mode} | {t['noise_c']}@{t['noise_ms']:.2f}ms / {t['solid']} / {t['intv']} / {t['intv_fail']} / {t['spire']} | "
                    f"{t['surf_ms']:.2f}ms ({t['surf_trim']:.1f}%) | {t['lskip']} | {t['ore_pct']:.1f}% | "
                    f"{t['cse']}/{t['pure']}/{t['comp']} | {t['par_steps']}/{t['dag_def']}/{t['par_fb']}/{t['save_def']} | "
                    f"{t['jig_pct']:.1f}% | {t['deflate']} ({t['def_ratio']:.2f}x / pf:{t['pf_deflate']}) | {t['errs']} |\n"
                )
            out.append("\n")

        clogs = []
        for r in sub:
            for msg in r.get("health", {}).get("concorde_logs", []):
                row = f"[{r['mode']}] {msg}"
                if row not in clogs: clogs.append(row)
        if clogs:
            out.append("**Concorde Engine Logs:**\n```\n" + "\n".join(clogs[:15]) + "\n```\n\n")

    if sr.get("sweeps"):
        out.append("### Sweep Results (`supersonic`)\n")
        out.append("| Param | Time | CPS | parSteps | dagDef | fb | saveDef | FreeHeap | GC |\n")
        out.append("|---|---:|---:|---:|---:|---:|---:|---:|---|\n")
        for sw in sr["sweeps"]:
            t = _agg_telemetry([sw])
            out.append(
                f"| `{sw['sweep_label']}` | {sw['time_s']:.1f}s | **{sw['cps']:.2f}** | "
                f"{t['par_steps']} | {t['dag_def']} | {t['par_fb']} | {t['save_def']} | "
                f"{sw['free_heap_mb']}MB | {sw['gc_info']['text']} |\n"
            )
        out.append("\n")

    if sr.get("stage_profiles"):
        out.append("### Separate StageProfiler Pass *(queue-wait caveat: non-parallel stages include mailbox wait, and parallel stages overlap so `%` sums exceed wall time!)*\n")
        for sp in sr["stage_profiles"]:
            rows = []
            tot_all = 0.0
            for ln in sp["stages"].splitlines():
                m = re.search(r"(\S+)\s+count=(\d+)\s+avg=([\d.]+ms)\s+total=([\d.]+)ms", ln)
                if m and not m.group(1).startswith("==="):
                    tot = float(m.group(4))
                    tot_all += tot
                    rows.append((m.group(1).replace("minecraft:", ""), m.group(2), m.group(3), tot))
            if rows:
                top_s = " · ".join(f"`{n}` {a} ({(t/max(1.0,tot_all))*100:.0f}%)" for n, _, a, t in rows[:8])
                out.append(f"- **`{sp['mode']}`** ({sp['cps']:.2f} CPS profiled): {top_s}\n")
        out.append("\n")

    if sr.get("jfr"):
        out.append("### Separate JDK Flight Recorder Pass\n```\n" + sr["jfr"][:6000] + "\n```\n\n")

    if sr.get("ablation"):
        base_cps = sr["ablation"]["base"]["cps"]
        base_ms = 1000.0 / base_cps
        out.append(f"### Bracketed 2-Rep Ablation (`{sr['ablation']['base_mode']}` baseline vs 1 toggle changed)\n")
        out.append(f"- Bracket spread: pre={sr['ablation']['base_pre']:.2f} / post={sr['ablation']['base_post']:.2f} CPS (mean **{base_cps:.2f}**)\n\n")
        out.append("| Changed Toggle | Med Time | Med CPS | Δ CPS | Δ % | Implied Value (ms/c) | Verdict |\n")
        out.append("|---|---:|---:|---:|---:|---:|---|\n")
        for row in sorted(sr["ablation"]["rows"], key=lambda x: x["cps"]):
            dcps = row["cps"] - base_cps
            dpct = (dcps / base_cps) * 100.0
            val_ms = (1000.0 / row["cps"]) - base_ms
            verdict = "KEEP (strong)" if val_ms >= 0.8 else ("KEEP" if val_ms >= 0.2 else ("NEUTRAL" if val_ms > -0.3 else "DROP?"))
            out.append(f"| `{row['module']}` | {row['time_s']:.1f}s | {row['cps']:.2f} | {dcps:+.2f} | {dpct:+.1f}% | {val_ms:+.2f} | {verdict} |\n")
        out.append("\n")

    if sr.get("parity") and sr["parity"].get("checks"):
        out.append(f"### Overworld `.mca` Parity (`r={sr['parity']['radius']}`)\n")
        out.append("| Check | Status | Chunks (miss) | IntBlk (c) | TotBlk (c) | DeepC/A | Bio (c) | HM (int) | Light | Struct (cov) | BE | Tick | Ent | POI | BadPal/Unlit/NonFull | First Diff |\n")
        out.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|\n")
        for d in sr["parity"]["checks"]:
            exact_ok = (d["chunks"] > 0 and d["miss"] == 0 and d["blk_total"] == 0
                        and d["bio_chunks"] == 0 and d["hm_chunks"] == 0
                        and d["light_chunks"] == 0 and d["struct_chunks"] == 0
                        and d["be_chunks"] == 0 and d["tick_chunks"] == 0
                        and d["ent_diffs"] == 0 and d["poi_diffs"] == 0
                        and d["corrupt_pal"] == 0 and d["unlit"] == 0 and d["non_full"] == 0)
            data_diff = (d["chunks"] == 0 or d["miss"] or d["bio_chunks"] or d["light_chunks"]
                         or d["struct_chunks"] or d["be_chunks"] or d["tick_chunks"]
                         or d["ent_diffs"] or d["poi_diffs"] or d["corrupt_pal"]
                         or d["unlit"] or d["non_full"])
            st = "EXACT OK" if exact_ok else ("STRUCT/LIGHT/DATA DIFF" if data_diff else "BLOCK/HM DIFF")
            out.append(
                f"| `{d['label']}` | **{st}** | {d['chunks']} ({d['miss']}) | {d['int_blk_total']} ({d['int_blk_chunks']}) | "
                f"{d['blk_total']} ({d['blk_chunks']}) | {d['deep_fluid_air']} | {d['bio_total']} ({d['bio_chunks']}) | "
                f"{d['hm_chunks']} ({d['int_hm_chunks']}) | {d['light_chunks']} | {d['struct_chunks']} ({d['struct_covered']}) | "
                f"{d['be_chunks']} | {d['tick_chunks']} | {d['ent_diffs']} | {d['poi_diffs']} | "
                f"{d['corrupt_pal']}/{d['unlit']}/{d['non_full']} | {d['first']} |\n"
            )
        out.append("\n")

    return "".join(out)


def render_verdict(all_suites):
    out = ["\n---\n## Auto-Analysis & Honest Reporting Footer\n"]
    out.append(f"- **Total runtime:** `{(time.monotonic() - START_MONO)/60:.1f} min` / `{MAX_WALL_SEC/60:.0f} min` budget\n")
    out.append(f"- **Protocol:** Cold JVM per run, interleaved reps, Overworld `center=({CENTER_X},{CENTER_Z})`, warmup `r={WARMUP_RADIUS}` (excluded), `r={RADIUS}`, `mwc={MAX_WORKING}`. Headline = full-run `chunks / wall_clock_s` (`vs Vanilla` only).\n")
    for gc_mode in GC_LIST:
        rows = []
        for sr in all_suites:
            if sr.get("hard_conflicts") or not sr.get("runs"):
                continue
            by_m = {}
            for r in sr["runs"]:
                if r["gc_mode"] == gc_mode:
                    by_m.setdefault(r["mode"], []).append(r["cps"])
            if "vanilla" in by_m:
                v = statistics.median(by_m["vanilla"])
                s = statistics.median(by_m["subsonic"]) if "subsonic" in by_m else None
                p = statistics.median(by_m["supersonic"]) if "supersonic" in by_m else None
                rows.append((sr["name"], sr["perf"], v, s, p))
        if rows:
            out.append(f"\n### GC Summary: `{gc_mode}`\n")
            out.append("| Suite | Perf | Vanilla | `subsonic` | `supersonic` |\n")
            out.append("|---|---|---:|---:|---:|\n")
            for name, perf, v, s, p in rows:
                fmt = lambda x: f"{x:.2f} ({(x/v-1)*100:+.1f}%)" if x else "—"
                out.append(f"| `{name}` | `{perf}` | {v:.2f} | {fmt(s)} | {fmt(p)} |\n")

    for sr in all_suites:
        for r in sr.get("runs", []):
            if r["max_gap_s"] > 30.0:
                out.append(f"\n- **STALL ALERT:** `{sr['name']}` `{r['gc_mode']}` `{r['mode']}` `r{r['rep']}` hit `maxGap={r['max_gap_s']:.1f}s`!\n")
        sub_pf = [r["post_flush_deflate"] for r in sr.get("runs", []) if r["mode"] == "subsonic" and r["post_flush_deflate"] > 0]
        sup_pf = [r["post_flush_deflate"] for r in sr.get("runs", []) if r["mode"] == "supersonic" and r["post_flush_deflate"] > 0]
        if sub_pf and sup_pf and statistics.median(sup_pf) > 1.35 * statistics.median(sub_pf):
            out.append(f"\n- **POST_FLUSH SAVE_AMP ALERT:** `{sr['name']}` `supersonic` pf={statistics.median(sup_pf):.0f} vs `subsonic` pf={statistics.median(sub_pf):.0f}\n")
    return "".join(out)


def flush_summary(all_suites, manifest_lines, raw_blocks):
    env_path = os.path.join(OUT_DIR, "env.txt")
    env_txt = ""
    if os.path.isfile(env_path):
        with open(env_path) as f:
            env_txt = f.read().strip()
    head = (
        f"# Concorde v8.0 Worldgen Lab (`preset={PRESET}`, `r={RADIUS}`, `reps={REPS}`, `mwc={MAX_WORKING}`, `gc={gc_arg}`)\n"
        f"**Environment:** `{env_txt.replace(chr(10), '` · `')}`\n"
    )
    full_md = head + "".join(render_suite_md(sr) for sr in all_suites) + render_verdict(all_suites)

    with open(os.path.join(OUT_DIR, "summary.md"), "w") as f:
        f.write(full_md)
    with open(os.path.join(OUT_DIR, "results.json"), "w") as f:
        json.dump(all_suites, f, indent=2, default=str)
    if raw_blocks:
        with open(os.path.join(OUT_DIR, "raw_telemetry.txt"), "w") as f:
            f.write("\n\n".join(raw_blocks))

    sp = os.environ.get("GITHUB_STEP_SUMMARY")
    if sp:
        with open(sp, "w") as f:
            f.write(full_md)
            if manifest_lines:
                f.write("\n<details><summary>Pinned mods manifest</summary>\n\n```\n" + "\n".join(sorted(set(manifest_lines))) + "\n```\n</details>\n")
            if raw_blocks:
                f.write("\n<details><summary>Latest raw stats (full log in raw_telemetry.txt)</summary>\n\n```\n" + "\n\n".join(raw_blocks[-30:]) + "\n```\n</details>\n")


def run_ablation_suite(suite_name, resolved, gc_mode, base_mode, toggles, ab_r):
    pre = run_one(suite_name, resolved, gc_mode, 0, base_mode, radius=ab_r, tag_suffix="_abPRE")
    rows = []
    for k, val in toggles:
        if not has_budget(240):
            break
        r0 = run_one(suite_name, resolved, gc_mode, 0, base_mode, radius=ab_r, prop_overrides={k: val}, tag_suffix=f"_ab_{k}_{val}")
        r1 = run_one(suite_name, resolved, gc_mode, 1, base_mode, radius=ab_r, prop_overrides={k: val}, tag_suffix=f"_ab_{k}_{val}") if has_budget(240) else r0
        rows.append({
            "module": f"{k}={val}",
            "time_s": statistics.median([r0["time_s"], r1["time_s"]]),
            "cps": statistics.median([r0["cps"], r1["cps"]]),
        })
    post = run_one(suite_name, resolved, gc_mode, 1, base_mode, radius=ab_r, tag_suffix="_abPOST") if has_budget(240) else pre
    base_cps = statistics.mean([pre["cps"], post["cps"]])
    return {
        "base_mode": base_mode,
        "base_pre": pre["cps"],
        "base_post": post["cps"],
        "base": {"cps": base_cps, "time_s": statistics.mean([pre["time_s"], post["time_s"]])},
        "rows": rows,
    }


def main():
    suites = build_suites()
    all_suites = []
    manifest_lines = []
    raw_blocks = []
    parity_mod = load_parity_module() if RUN_PARITY else None
    parity_radius = 64 if len(suites) > 1 or PRESET == "smoke" else 128
    sub_ablation_done = False
    jig_ablation_done = False

    if PRESET == "soak_100k":
        suite = suites[0]
        resolved, auto_deps = resolve_suite_mods(suite["mods"], PERF_STACK_MAP.get(suite["perf"], []), [])
        sr = {
            "name": "soak_100k_mega", "perf": suite["perf"], "requested": suite["mods"],
            "perf_slugs": PERF_STACK_MAP.get(suite["perf"], []), "auto_deps": auto_deps,
            "hard_conflicts": [], "soft_warnings": [], "runs": [], "sweeps": [],
            "stage_profiles": [], "ablation": None, "parity": None, "jfr": "", "error": None,
        }
        all_suites.append(sr)
        res = run_one("soak_100k", resolved, GC_LIST[0], 0, "supersonic",
                      radius=2528, mwc=MAX_WORKING, is_soak=True)
        sr["runs"].append(res)
        raw_blocks.append(f"--- soak_100k ---\n{res['stats']}\n{res['diag']}")
        flush_summary(all_suites, manifest_lines, raw_blocks)
        print("\n=== Concorde v8.0 100k Soak Complete ===", flush=True)
        return

    for suite in suites:
        if not has_budget(240):
            print(f"[BUDGET] Stopping before suite '{suite['name']}' ({time_left()/60:.1f}m left).", flush=True)
            break

        perf_slugs = PERF_STACK_MAP.get(suite["perf"], [])
        hard, soft, auto_add = analyze_compat(suite["mods"], perf_slugs)
        sr = {
            "name": suite["name"], "perf": suite["perf"], "requested": suite["mods"],
            "perf_slugs": perf_slugs, "auto_deps": [], "hard_conflicts": hard,
            "soft_warnings": soft, "runs": [], "sweeps": [], "stage_profiles": [],
            "ablation": None, "parity": None, "jfr": "", "error": None,
        }
        all_suites.append(sr)

        if hard:
            print(f"[CONFLICT] Skipping '{suite['name']}': {hard}", flush=True)
            flush_summary(all_suites, manifest_lines, raw_blocks)
            if len(suites) == 1:
                raise SystemExit(1)
            continue

        try:
            resolved, auto_deps = resolve_suite_mods(suite["mods"], perf_slugs, auto_add)
            sr["auto_deps"] = auto_deps
            for rec in resolved.values():
                manifest_lines.append(f"{rec['slug']}\t{rec['version']}\t{rec['type']}\t{rec['filename']}\t{rec['sha256'][:16]}")
            print(f"\n### Suite '{suite['name']}' resolved {len(resolved)} jars (auto-deps: {auto_deps})", flush=True)

            for mode in MODES:
                if companions(mode):
                    every, _ = resolve_suite_mods(suite["mods"] + companions(mode), perf_slugs, auto_add)
                    COMPETITOR_JARS[mode] = {k: v for k, v in every.items() if k not in resolved}
                    print(f"  competitor '{mode}': " + ", ".join(
                        f"{k} {v['version']}" for k, v in COMPETITOR_JARS[mode].items()), flush=True)

            for gc_mode in GC_LIST:
                for rep in range(REPS):
                    order = MODES if (rep % 2 == 0) else list(reversed(MODES))
                    for mode in order:
                        if not has_budget(180):
                            print("[BUDGET] Skipping remaining headline runs to save summary.", flush=True)
                            break
                        try:
                            res = run_one(suite["name"], resolved, gc_mode, rep, mode, radius=RADIUS, mwc=MAX_WORKING)
                        except Exception as e:
                            if not companions(mode):
                                raise
                            print(f"[WARN] competitor '{mode}' failed: {type(e).__name__}: {str(e)[:2000]}", flush=True)
                            continue
                        sr["runs"].append(res)
                        if res["stats"] or res["diag"]:
                            raw_blocks.append(f"--- {suite['name']} {gc_mode} r{rep} {mode} ---\n{res['stats']}\n{res['diag']}")
                        flush_summary(all_suites, manifest_lines, raw_blocks)

            if (MWC_LIST or THREADS_LIST) and "supersonic" in MODES and (len(suites) == 1 or suite["name"] in ("terratonic", "mega_structures")):
                for mwc_val in (MWC_LIST or [MAX_WORKING]):
                    for th_val in (THREADS_LIST or [0]):
                        if not has_budget(240):
                            break
                        sw = run_one(suite["name"], resolved, GC_LIST[0], 0, "supersonic",
                                     radius=min(RADIUS, 400), mwc=mwc_val,
                                     prop_overrides={"parallelMaxThreads": str(th_val)},
                                     tag_suffix=f"_mwc{mwc_val}_t{th_val}")
                        sw["sweep_label"] = f"mwc={mwc_val},threads={th_val}"
                        sr["sweeps"].append(sw)
                        flush_summary(all_suites, manifest_lines, raw_blocks)

            if RUN_STAGE_PROFILE and has_budget(240):
                for pm in [m for m in ("subsonic", "supersonic") if m in MODES]:
                    if not has_budget(240):
                        break
                    pr = run_one(suite["name"], resolved, GC_LIST[0], 0, pm,
                                 radius=min(RADIUS, 320), mwc=MAX_WORKING, stage_profiler=True, tag_suffix="_prof")
                    sr["stage_profiles"].append({"mode": pm, "cps": pr["cps"], "stages": pr["stages"]})
                    raw_blocks.append(f"--- STAGE {suite['name']} {pm} ---\n{pr['stages']}")
                    flush_summary(all_suites, manifest_lines, raw_blocks)

            if RUN_JFR and has_budget(300) and (len(suites) == 1 or suite["name"] == "terratonic"):
                for jm in [m for m in ("vanilla", "supersonic") if m in MODES]:
                    jr = run_one(suite["name"], resolved, GC_LIST[0], 0, jm,
                                 radius=min(RADIUS, 400), mwc=MAX_WORKING, use_jfr=True, tag_suffix="_jfr")
                    print(f"\n##### JFR {suite['name']} {jm} #####\n{jr['jfr_summary']}\n##### END JFR #####", flush=True)
                    sr["jfr"] += f"[{jm}]\n{jr['jfr_summary'][:6000]}\n"
                flush_summary(all_suites, manifest_lines, raw_blocks)

            if RUN_ABLATION and has_budget(420):
                ab_r = min(RADIUS, 320)
                if not sub_ablation_done and ((len(suites) == 1 and suite["name"] != "mega_structures") or suite["name"] == "terratonic"):
                    sub_ablation_done = True
                    sr["ablation"] = run_ablation_suite(suite["name"], resolved, GC_LIST[0], "subsonic", SUBSONIC_ABLATION_TOGGLES, ab_r)
                    flush_summary(all_suites, manifest_lines, raw_blocks)
                elif not jig_ablation_done and suite["name"] == "mega_structures":
                    jig_ablation_done = True
                    sr["ablation"] = run_ablation_suite(suite["name"], resolved, GC_LIST[0], "supersonic",
                                                        MEGA_JIGSAW_TOGGLES + [("parallelStages", "false")], ab_r)
                    flush_summary(all_suites, manifest_lines, raw_blocks)

            if RUN_PARITY and has_budget(240) and (PRESET != "quick_lab" or suite["name"] == "terratonic"):
                sr["parity"] = run_suite_parity(parity_mod, suite["name"], resolved, parity_radius)
                flush_summary(all_suites, manifest_lines, raw_blocks)

        except Exception as e:
            sr["error"] = f"{type(e).__name__}: {e}"
            print(f"[ERROR] Suite '{suite['name']}' failed: {sr['error']}", flush=True)
            flush_summary(all_suites, manifest_lines, raw_blocks)
            if suite["name"] == "vanilla_only" and len(suites) > 1:
                print("\n[PREFLIGHT FAIL] vanilla_only failed. Aborting remaining suites.", flush=True)
                break

    flush_summary(all_suites, manifest_lines, raw_blocks)
    with open(os.path.join(OUT_DIR, "summary.md")) as f:
        print("\n##### SUMMARY #####\n" + f.read() + "\n##### END SUMMARY #####", flush=True)
    print("\n=== Concorde v8.0 Worldgen Lab Complete ===", flush=True)


if __name__ == "__main__":
    main()
