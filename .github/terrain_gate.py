"""Deterministic terrain gate.

Generates the same small patches on a fixed seed with: unmodded (twice), Concorde
subsonic and Concorde supersonic, and fails on ANY difference in block states,
biomes, heightmaps or structure data.

Why features are stripped: with features on, two unmodded servers already differ
by thousands of blocks, because decoration depends on the order chunks happen to
finish. A datapack removes every placed feature, which leaves noise, aquifers,
ore veins, surface rules, carvers and structures. That part must be identical.
Feature decoration itself is NOT covered by this gate.

Mineshafts are switched off for the strict cases. A spider corridor remembers
whether its spawner was already placed, which changes the random numbers later
chunks draw, so its cobwebs and supports depend on which chunk is decorated
first. Vanilla does the same when a world is explored from another direction.
A separate pair with mineshafts on reports how much differed, without failing.
"""
import importlib.util
import json
import os
import queue
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))

MODS = [m for m in (os.environ.get("GATE_MODS") or
    "terralith,tectonic,lithostitched,ct-overhaul-village,when-dungeons-arise,"
    "repurposed-structures-forge,dungeons-and-taverns,create").split(",") if m]
# Radius in blocks around each centre; 64 is a 9x9 chunk patch.
RADIUS = int(os.environ.get("GATE_RADIUS", "64"))
SUPER_RUNS = int(os.environ.get("GATE_SUPERSONIC_RUNS", "3"))
# Other speed mods installed beside Concorde. Some of them change terrain or biomes by themselves,
# so each set is first generated without Concorde. Adding Concorde must give that same world (or
# the plain unmodded one), with Concorde's own fill still doing the work.
# "none" skips the companion cases.
COMPANIONS = [c for c in (os.environ.get("GATE_COMPANIONS") or
    "zfastnoise+lithium+modernfix;noisiumed+lithium+modernfix;noisium+modernfix").split(";") if c and c != "none"]
# Stop-and-resume case: how many times the server is stopped (0 skips it), and the area used.
RESTARTS = int(os.environ.get("GATE_RESTARTS") or "2")
RESTART_RADIUS = int(os.environ.get("GATE_RESTART_RADIUS") or "384")
# Unloads have to wait for generation here, so the case covers the deferral. Around 2000,2000 they never did.
RESTART_CENTER = tuple(int(v) for v in (os.environ.get("GATE_RESTART_CENTER") or "15000,15000").split(","))
CENTERS = [tuple(int(v) for v in c.split(",")) for c in os.environ.get(
    "GATE_CENTERS", "2000,2000;-15008,-15008;40000,-8000;-6000,23008;100000,100000;"
        "8000,8000;-30000,12000;64000,64000;-90000,-20000;12000,-70000").split(";")]

os.environ.setdefault("BENCH_PRESET", "custom")


def _load(name):
    spec = importlib.util.spec_from_file_location(f"concorde_{name}", os.path.join(HERE, f"{name}.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


bench = _load("bench")
parity = _load("parity")

STRIP_FEATURES = {
    "type": "neoforge:remove_features",
    "biomes": {"type": "neoforge:any"},
    "features": {"type": "neoforge:any"},
    "steps": ["raw_generation", "lakes", "local_modifications", "underground_structures",
              "surface_structures", "strongholds", "underground_ores", "underground_decoration",
              "fluid_springs", "vegetal_decoration", "top_layer_modification"],
}


def write_datapack(run_dir, mineshafts, features=False):
    pack = os.path.join(run_dir, "world", "datapacks", "concorde_gate")
    target = os.path.join(pack, "data", "concorde_gate", "neoforge", "biome_modifier")
    os.makedirs(target, exist_ok=True)
    with open(os.path.join(pack, "pack.mcmeta"), "w") as f:
        json.dump({"pack": {"pack_format": 48, "description": "Concorde gate: no features"}}, f)
    if not features:
        with open(os.path.join(target, "strip_features.json"), "w") as f:
            json.dump(STRIP_FEATURES, f)
    if not mineshafts:
        tags = os.path.join(pack, "data", "minecraft", "tags", "worldgen", "biome", "has_structure")
        os.makedirs(tags, exist_ok=True)
        for name in ("mineshaft", "mineshaft_mesa"):
            with open(os.path.join(tags, f"{name}.json"), "w") as f:
                json.dump({"replace": True, "values": []}, f)
        strip_modded_mineshafts(run_dir, pack)


def strip_modded_mineshafts(run_dir, pack):
    """Mod mineshafts have the same order dependence as vanilla's but their own biome tags,
    so each is redefined with no biomes."""
    mods = os.path.join(run_dir, "mods")
    stripped = []
    for jar in sorted(os.listdir(mods)):
        if not jar.endswith(".jar"):
            continue
        with zipfile.ZipFile(os.path.join(mods, jar)) as z:
            for name in z.namelist():
                m = re.fullmatch(r"data/([^/]+)/worldgen/structure/(.+\.json)", name)
                if not m or "mineshaft" not in m.group(2):
                    continue
                structure = json.loads(z.read(name))
                structure["biomes"] = []
                target = os.path.join(pack, "data", m.group(1), "worldgen", "structure", m.group(2))
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with open(target, "w") as f:
                    json.dump(structure, f)
                stripped.append(f"{m.group(1)}:{m.group(2)[:-5]}")
    print(f"[gate] switched off {len(stripped)} mod mineshaft structures", flush=True)


# Ocean structures decide some blocks (seagrass, waterlogging) from what is already there, so those vary
# with the order chunks are decorated in, and stopping changes the order. Unmodded does the same when its
# chunks are requested in another order. The stop-and-resume case does not judge the chunks they touch.
ORDER_DEPENDENT = {"repurposed_structures:pyramid_ocean", "minecraft:shipwreck", "minecraft:shipwreck_beached",
                   "minecraft:ocean_ruin_cold", "minecraft:ocean_ruin_warm"}


def dump_threads(label, shell_pid):
    """Print what the threads that matter are doing in a server that will not stop."""
    child = subprocess.run(["pgrep", "-P", str(shell_pid), "java"], capture_output=True, text=True).stdout.split()
    if not child:
        return
    dump = subprocess.run(["jstack", child[0]], capture_output=True, text=True, timeout=60).stdout
    shown = 0
    for block in dump.split("\n\n"):
        if re.match(r'"(Server thread|Server Shutdown|Concorde-|Worker-Main|IO-Worker|DestroyJavaVM)', block) and shown < 14:
            print(f"[gate] {label} thread: " + "\n".join(block.splitlines()[:28]), flush=True)
            shown += 1


def dump_threads(label, lines):
    """A server that stops making progress is a bug; say where every thread was."""
    print(f"[gate] {label} stalled. Last log lines:\n" + "".join(lines[-40:]), flush=True)
    for row in subprocess.run(["jcmd", "-l"], capture_output=True, text=True, timeout=60).stdout.splitlines():
        pid = row.split(" ", 1)[0]
        if pid.isdigit() and "JCmd" not in row:
            print(subprocess.run(["jcmd", pid, "Thread.print", "-l"], capture_output=True, text=True,
                                 timeout=120).stdout, flush=True)


def generate(label, mode, mineshafts=False, extra_jars=(), features=False, pattern="region",
             centers=CENTERS, radius=RADIUS, restarts=0, freeze=True, props=None):
    """Pregenerate every centre and read the chunks back. With restarts, the server is stopped that
    many times partway through (one centre only) and Chunky resumes the task after each boot.

    A frozen game never expires the tickets chunk loading leaves behind, so chunks only unload once
    generation is over. freeze=False unloads them while it is still running, as a real pregen does."""
    run_dir = os.path.join(parity.WORK_ROOT, f"gate_{label}")
    shutil.rmtree(run_dir, ignore_errors=True)
    os.makedirs(run_dir)
    os.symlink(os.path.join(parity.BASE_DIR, "libraries"), os.path.join(run_dir, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(parity.BASE_DIR, name), os.path.join(run_dir, name))
    shutil.copytree(os.path.join(parity.BASE_DIR, "mods"), os.path.join(run_dir, "mods"))
    for jar in extra_jars:
        shutil.copy2(os.path.join(bench.JAR_CACHE_DIR, jar), os.path.join(run_dir, "mods", jar))
    write_datapack(run_dir, mineshafts, features)
    if mode != "vanilla":
        shutil.copy2(bench.CONCORDE_JAR, os.path.join(run_dir, "mods", os.path.basename(bench.CONCORDE_JAR)))
        os.makedirs(os.path.join(run_dir, "config"))
        with open(os.path.join(run_dir, "config", "folioschunkconcorde.properties"), "w") as f:
            for k, v in {**bench.make_concorde_props(mode), **(props or {})}.items():
                f.write(f"{k}={v}\n")
    with open(os.path.join(run_dir, "user_jvm_args.txt"), "w") as f:
        f.write("-Xms2G\n-Xmx6G\n-XX:+UseG1GC\n")

    lines = []
    p = q = None

    def boot():
        nonlocal p, q
        p = subprocess.Popen(["bash", "run.sh", "nogui"], cwd=run_dir, stdin=subprocess.PIPE,
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                             bufsize=1, start_new_session=True)
        q = queue.Queue()
        out, into = p.stdout, q
        threading.Thread(target=lambda: ([into.put(l) for l in out], into.put(None)), daemon=True).start()
        wait_for("Done (")
        for command in (*(("tick freeze",) if freeze else ()), "gamerule randomTickSpeed 0", "gamerule doFireTick false",
                        "gamerule doMobSpawning false", "gamerule spawnChunkRadius 0"):
            send(command)

    def shut_down():
        send("stop")
        try:
            p.wait(timeout=90)
        except subprocess.TimeoutExpired:
            dump_threads(label, p.pid)
            os.killpg(p.pid, 9)
            raise RuntimeError(f"gate[{label}] did not stop within 90 seconds")
        while True:
            try:
                line = q.get(timeout=5)
            except queue.Empty:
                break
            if line is None:
                break
            lines.append(line)

    def send(command):
        p.stdin.write(command + "\n")
        p.stdin.flush()

    def wait_for(needle, limit=420):
        start = time.monotonic()
        while True:
            left = limit - (time.monotonic() - start)
            if left <= 0:
                dump_threads(label, lines)
                raise TimeoutError(f"gate[{label}] timed out before '{needle}'")
            try:
                line = q.get(timeout=left)
            except queue.Empty:
                continue
            if line is None:
                raise RuntimeError(f"gate[{label}] server exited before '{needle}'\n{''.join(lines[-60:])}")
            lines.append(line)
            if "preparing crash report" in line.lower():
                time.sleep(3)
                raise RuntimeError(f"gate[{label}] crashed\n{''.join(lines[-60:])}")
            if needle.lower() in line.lower():
                return

    half = (radius + 15) // 16
    total = (2 * half + 1) ** 2
    stopped_at = []

    def start_task():
        """Chunky can report a task finished a moment before it accepts the next one for the same world."""
        for _ in range(60):
            send("chunky start")
            wait_for("[Chunky] Task", 60)
            if "already started" not in lines[-1].lower():
                return
            time.sleep(1)
        raise RuntimeError(f"gate[{label}] Chunky never accepted the next task")

    def wait_for_progress(chunks):
        while True:
            wait_for("Processed:")
            if "task finished" in lines[-1].lower():
                raise RuntimeError(f"gate[{label}] finished before it could be stopped")
            found = re.search(r"Processed:\s*(\d+)", lines[-1])
            if found and int(found.group(1)) >= chunks:
                return int(found.group(1))

    try:
        print(f"[gate] {label} ({mode})", flush=True)
        boot()
        for cx, cz in centers:
            for command in (f"chunky world {bench.DIMENSION}", f"chunky pattern {pattern}",
                            "chunky shape square", f"chunky center {cx} {cz}",
                            f"chunky radius {radius}"):
                send(command)
            start_task()
            for i in range(restarts):
                stopped_at.append(wait_for_progress(total * (i + 1) // (restarts + 1)))
                # A flushing save in the middle of generation must leave nothing behind.
                send("save-all flush")
                wait_for("Saved the game", 180)
                if mode != "vanilla":
                    # The counters die with the server, so read them before each stop.
                    send("concorde stats")
                    send(f"say GATE_STATS_{i}")
                    wait_for(f"GATE_STATS_{i}", 60)
                shut_down()
                boot()
                send("chunky continue")
            wait_for("task finished")
        if restarts:
            print(f"[gate] {label}: stopped and resumed after {stopped_at} of {total} chunks", flush=True)
        if mode != "vanilla":
            send("concorde stats")
            send("say GATE_STATS_END")
            wait_for("GATE_STATS_END", 60)
        send("save-all flush")
        wait_for("Saved the game", 180)
        shut_down()

        for line in lines:
            if re.search(r"UNLOAD:|STRUCT/PAR:|ChunkMapUnload", line):
                print(f"[gate] {label}: {line.strip()[:400]}", flush=True)

        region = os.path.join(run_dir, "world", parity.DIM_SUBDIR[bench.DIMENSION], "region")
        chunks = {}
        for cx, cz in centers:
            got, _, _ = parity.read_mca_folder(region, cx >> 4, cz >> 4, half, "region")
            chunks.update(got)
        return chunks, "".join(lines)
    finally:
        if p.poll() is None:
            try:
                os.killpg(os.getpgid(p.pid), signal.SIGKILL)
            except Exception:
                p.kill()
        os.makedirs(bench.OUT_DIR, exist_ok=True)
        with open(os.path.join(bench.OUT_DIR, f"gate_{label}.log"), "w") as f:
            f.write("".join(lines))
        shutil.rmtree(run_dir, ignore_errors=True)


def count_block(chunks, block):
    total = 0
    for chunk in chunks.values():
        for section in chunk["sections"].values():
            states = section["bs_raw"]
            if not states or not any(parity.canon_state(s).startswith(block) for s in states.get("palette", [])):
                continue
            decoded, _ = parity.decode_palette(states, 4, 4096)
            total += sum(1 for s in decoded if s.startswith(block))
    return total


def blocks_differ(a, b):
    return any(a["sections"].get(y, {}).get("bs_hash") != b["sections"].get(y, {}).get("bs_hash")
               for y in set(a["sections"]) | set(b["sections"]))


def swapped_blocks(a, b):
    """The pairs of block states, in either order, by which two versions of a chunk differ. None if the
    difference is not a matter of one block standing where another did."""
    pairs = set()
    for sy in set(a["sections"]) | set(b["sections"]):
        sa, sb = a["sections"].get(sy), b["sections"].get(sy)
        if not sa or not sb:
            return None
        if sa["bs_hash"] == sb["bs_hash"]:
            continue
        da, _ = parity.decode_palette(sa["bs_raw"], 4, 4096)
        db, _ = parity.decode_palette(sb["bs_raw"], 4, 4096)
        pairs.update(frozenset((x, y)) for x, y in zip(da, db) if x != y)
    return pairs


def with_blocks_of(reference, chunk):
    """The chunk with the reference's block states, and everything else as it was."""
    return {**chunk, "sections": {sy: {**sec, "bs_hash": reference["sections"][sy]["bs_hash"],
                                       "bs_raw": reference["sections"][sy]["bs_raw"]}
                                  for sy, sec in chunk["sections"].items()}}


def describe_diffs(reference, chunks, limit=8):
    """Says what differs, where, and which structures touch the chunk."""
    out = []
    for pos in sorted(set(reference) & set(chunks)):
        a, b = reference[pos], chunks[pos]
        pairs, ys, count = {}, [], 0
        for sy in sorted(set(a["sections"]) | set(b["sections"])):
            sa, sb = a["sections"].get(sy), b["sections"].get(sy)
            if not sa or not sb or sa["bs_hash"] == sb["bs_hash"]:
                continue
            da, _ = parity.decode_palette(sa["bs_raw"], 4, 4096)
            db, _ = parity.decode_palette(sb["bs_raw"], 4, 4096)
            for i, (x, y) in enumerate(zip(da, db)):
                if x != y:
                    count += 1
                    pairs[(x, y)] = pairs.get((x, y), 0) + 1
                    ys.append(sy * 16 + (i >> 8))
        only_a = sorted(set(a["be_ids"]) - set(b["be_ids"]))
        only_b = sorted(set(b["be_ids"]) - set(a["be_ids"]))
        data = a["structures_hash"] != b["structures_hash"]
        if not count and not only_a and not only_b and not data:
            continue
        top = ", ".join(f"{x} -> {y} x{n}" for (x, y), n in sorted(pairs.items(), key=lambda kv: -kv[1])[:4])
        line = f"chunk {pos}: {count} blocks"
        if ys:
            line += f" at y {min(ys)}..{max(ys)}: {top}"
        if only_a or only_b:
            line += f"; block entities only unmodded {only_a[:3]}, only this mode {only_b[:3]}"
        if data:
            line += "; structure data differs"
        out.append(line + f"; structures {a['structure_ids'] or 'none'}")
    return out[:limit]


def differences(reference, chunks):
    d = parity.compare({"region": reference, "meta": {"crad": 2}}, {"region": chunks})
    bad = {"missing chunks": d["miss"], "block states": d["blk_total"], "biomes": d["bio_total"],
           "heightmap chunks": d["hm_chunks"], "structure chunks": d["struct_chunks"],
           "bad palettes": d["corrupt_pal"]}
    return d, [f"{k}={v}" for k, v in bad.items() if v]


def log_problems(label, mode, log):
    problems = []
    for needle in ("DF self-test failed", "DF emit fallback", "DensityGraph compile fallback",
                   "ASM DF compiler fallback", "Parallel surface error", "Parallel carvers error",
                   "Parallel features error", "spireExtends fallback"):
        if needle.lower() in log.lower():
            problems.append(f"{label}: log contains '{needle}'")
    if "DF compile:" not in log:
        problems.append(f"{label}: density compiler never ran, so the mod was not exercised")
    if mode.startswith("supersonic"):
        steps = re.findall(r"parSteps=(\d+)", log)
        if not steps or int(steps[-1]) == 0:
            problems.append(f"{label}: no parallel steps ran, so supersonic was not exercised")
        passes = re.findall(r"UNLOAD: passes=(\d+)", log)
        if not passes or int(passes[-1]) == 0:
            problems.append(f"{label}: the unload hook never ran")
    return problems


def main():
    hard, _, auto_add = bench.analyze_compat(MODS, [])
    if hard:
        raise SystemExit(f"[gate] mod conflict: {hard}")
    os.makedirs(bench.JAR_CACHE_DIR, exist_ok=True)
    os.makedirs(bench.META_CACHE_DIR, exist_ok=True)
    resolved, deps = bench.resolve_suite_mods(MODS, [], auto_add)
    print("[gate] mods: " + ", ".join(f"{k} {v['version']}" for k, v in sorted(resolved.items())), flush=True)
    bench.populate_parity_base(resolved)

    print(f"[gate] dimension: {bench.DIMENSION}", flush=True)
    expected = len(CENTERS) * (2 * ((RADIUS + 15) // 16) + 1) ** 2
    reference, reference_log = generate("vanilla_a", "vanilla")
    failures = []
    if len(reference) < expected:
        failures.append(f"reference has {len(reference)} full chunks, expected {expected}")
    ores = count_block(reference, "minecraft:coal_ore") + count_block(reference, "minecraft:diamond_ore")
    if ores > 2 * len(reference):
        failures.append(f"feature-stripping datapack did not apply ({ores} coal/diamond ore blocks)")

    rows = ["| Case | Chunks | Missing | Block states | Biomes | Heightmap chunks | Structure chunks "
            "| Block-entity chunks | Bad palettes | Scheduled-tick chunks (not judged) | Result |",
            "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|"]
    cases = [("vanilla_b", "vanilla"), ("subsonic", "subsonic")]
    # Parallel scheduling differs from run to run, so one clean supersonic run proves little.
    cases += [(f"supersonic_{i + 1}", "supersonic") for i in range(SUPER_RUNS)]
    extras = {}
    for companion in COMPANIONS:
        mode = f"supersonic+{companion}"
        slugs = bench.companions(mode)
        with_them, _ = bench.resolve_suite_mods(MODS + slugs, [], auto_add)
        label = "with_" + companion.replace("+", "_")
        extras[label] = [v["filename"] for k, v in with_them.items() if k not in resolved]
        print(f"[gate] {label}: " + ", ".join(sorted(extras[label])), flush=True)
        cases.append((label, "supersonic"))
    note_own = []
    for label, mode in cases:
        chunks, log = generate(label, mode, extra_jars=extras.get(label, ()))
        for line in log.splitlines():
            if label in extras and ("[Concorde]" in line or "[Concorde cells]" in line):
                print(f"[gate] {label} {line.rstrip()[-240:]}", flush=True)
            if label == "subsonic" and ("[Concorde proof]" in line or "[Concorde cells]" in line
                                        or "air proof" in line):
                print(line.rstrip(), flush=True)
            if re.search(r"(NOISE|DFGRAPH|STRUCT/PAR):", line):
                print(f"[gate] {label} " + line[line.index(re.search(r"(NOISE|DFGRAPH|STRUCT/PAR):", line).group(0)):], flush=True)
        against, d, wrong = reference, *differences(reference, chunks)
        if label in extras and wrong:
            control, _ = generate(f"control_{label}", "vanilla", extra_jars=extras[label])
            own, own_wrong = differences(reference, control)
            note_own.append(f"- {label.removeprefix('with_')} without Concorde differs from unmodded in: "
                            f"{', '.join(own_wrong) or 'nothing'}")
            if own_wrong:
                against = control
                d, wrong = differences(control, chunks)
        problems = [] if mode == "vanilla" else log_problems(label, mode, log)
        if label in extras:
            skipped = re.findall(r"airCells=(\d+)", log)
            if not skipped or int(skipped[-1]) == 0:
                problems.append(f"{label}: Concorde's cell skipping did not run beside these mods")
            if "zfastnoise" in label:
                kept = re.findall(r"keptFills=(\d+)", log)
                if not kept or int(kept[-1]) == 0:
                    problems.append(f"{label}: zFastNoise's fill replaced Concorde's")
        shown = label if against is reference else f"{label} (against the same mods without Concorde)"
        rows.append(f"| {shown} | {d['chunks']} | {d['miss']} | {d['blk_total']} | {d['bio_total']} "
                    f"| {d['hm_chunks']} | {d['struct_chunks']} | {d['be_chunks']} | {d['corrupt_pal']} | {d['tick_chunks']} "
                    f"| {'FAIL' if wrong or problems else 'PASS'} |")
        if wrong:
            note = " (unmodded differs from itself, so the gate cannot judge)" if mode == "vanilla" else ""
            failures.append(f"{label}: {', '.join(wrong)}; first: {d['first']}{note}")
        failures.extend(problems)
        if wrong:
            failures.extend(f"{label}: {line}" for line in describe_diffs(against, chunks))

    if any("mineshaft" in str(c["structure_ids"]) for c in reference.values()):
        failures.append("mineshafts were not switched off in the strict cases")

    # Informational only: see the module docstring.
    shafts_reference, _ = generate("vanilla_shafts", "vanilla", mineshafts=True)
    shafts, shafts_log = generate("supersonic_shafts", "supersonic", mineshafts=True)
    failures.extend(log_problems("supersonic_shafts", "supersonic", shafts_log))
    d = parity.compare({"region": shafts_reference, "meta": {"crad": 2}}, {"region": shafts})
    with_shaft = sum("mineshaft" in str(c["structure_ids"]) for c in shafts_reference.values())
    note = [f"Mineshafts on (not judged): {with_shaft} chunks touch a mineshaft, {d['blk_total']} block states "
            f"and {d['be_chunks']} chunks' block entities differ from unmodded."]
    note += [f"- {line}" for line in describe_diffs(shafts_reference, shafts)]

    cut, cut_log = generate("supersonic_cut", "supersonic-cut")
    for line in cut_log.splitlines():
        if "NOISE:" in line:
            print("[gate] supersonic_cut " + line[line.index("NOISE:"):], flush=True)
    d = parity.compare({"region": reference, "meta": {"crad": 2}}, {"region": cut})
    note += ["", f"Optional height shortcut, unsafeHeightShortcut=true (not judged): {d['blk_total']} block states "
             f"and {d['hm_chunks']} chunks' heightmaps differ from unmodded."]
    note += [f"- {line}" for line in describe_diffs(reference, cut)]

    if RESTARTS:
        big = {"centers": [RESTART_CENTER], "radius": RESTART_RADIUS, "freeze": False}
        whole, _ = generate("vanilla_whole", "vanilla", **big)
        resumed, resumed_log = generate("supersonic_restarted", "supersonic", restarts=RESTARTS, **big)
        loose = [pos for pos in whole if pos in resumed and ORDER_DEPENDENT & set(whole[pos]["structure_ids"])]
        judged = {**resumed, **{pos: whole[pos] for pos in loose}}
        d, wrong = differences(whole, judged)
        note += ["", f"Stopped and resumed: {len(loose)} chunks touching order-dependent ocean structures were not judged."]
        if wrong:
            # Some mods place blocks differently on every run. Chunks that two unmodded runs disagree on
            # cannot be judged; anything else that differs still fails.
            again, _ = generate("vanilla_whole_again", "vanilla", **big)
            unstable = [pos for pos in whole if pos in again and blocks_differ(whole[pos], again[pos])]
            judged.update({pos: whole[pos] for pos in unstable if pos in resumed})
            # Where two unmodded runs swapped one block for another, the same swap elsewhere is the same
            # behaviour, and only those blocks are excused.
            seen = set()
            for pos in unstable:
                seen |= swapped_blocks(whole[pos], again[pos]) or set()
            excused = 0
            for pos in sorted(set(whole) & set(resumed) - set(unstable) - set(loose)):
                pairs = swapped_blocks(whole[pos], resumed[pos])
                if pairs and pairs <= seen:
                    judged[pos] = with_blocks_of(whole[pos], resumed[pos])
                    excused += 1
            d, wrong = differences(whole, judged)
            note += ["", f"Stopped and resumed: {len(unstable)} chunks differ between two unmodded runs and were "
                     f"not judged; in {excused} more, blocks swapped the same way two unmodded runs swap them "
                     "were not judged."]
        problems = log_problems("supersonic_restarted", "supersonic", resumed_log)
        # Whether any unload has to wait depends on the machine, so none is reported and not failed.
        waits = [int(n) for n in re.findall(r"retriesLeftForNextTick=(\d+)", resumed_log)]
        if not waits:
            problems.append("supersonic_restarted: no unload counters in the log")
        note += ["", f"Stopped and resumed: {sum(waits)} unload retries were put off to a later tick"
                 + (" (no unload had to wait here, so this run does not cover the deferral)." if not sum(waits) else ".")]
        for needle in ("Worker shutdown timeout", "Exception stopping the server"):
            if needle.lower() in resumed_log.lower():
                problems.append(f"supersonic_restarted: log contains '{needle}'")
        expected_whole = (2 * ((RESTART_RADIUS + 15) // 16) + 1) ** 2
        if len(whole) < expected_whole:
            problems.append(f"restart reference has {len(whole)} full chunks, expected {expected_whole}")
        rows.append(f"| stopped {RESTARTS} times and resumed | {d['chunks']} | {d['miss']} | {d['blk_total']} | {d['bio_total']} "
                    f"| {d['hm_chunks']} | {d['struct_chunks']} | {d['be_chunks']} | {d['corrupt_pal']} | {d['tick_chunks']} "
                    f"| {'FAIL' if wrong or problems else 'PASS'} |")
        if wrong:
            failures.append(f"supersonic_restarted: {', '.join(wrong)}; first: {d['first']}")
            failures.extend(f"supersonic_restarted: {line}" for line in describe_diffs(whole, judged))
        failures.extend(problems)

    if note_own:
        note += ["", "Other mods' own differences:"] + note_own
    report = [f"## Terrain gate: {len(reference)} chunks of {bench.DIMENSION}, seed from server.properties, features stripped, no mineshafts",
              ""] + rows + [""] + note + [""]
    report += ["**FAILED**"] + [f"- {f}" for f in failures] if failures else ["**PASSED**: identical to unmodded."]
    text = "\n".join(report)
    print("\n" + text + "\n", flush=True)
    with open(os.path.join(bench.OUT_DIR, "terrain_gate.md"), "w") as f:
        f.write(text + "\n")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as f:
            f.write(text + "\n")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
