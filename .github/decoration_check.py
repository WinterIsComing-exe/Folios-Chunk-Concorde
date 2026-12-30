"""Decoration check: trees, ores, vegetation and other placed features under supersonic.

The terrain gate removes features because two unmodded servers already differ with
them on. This check keeps them and compares supersonic with that natural variation:

- block totals per block type, against several unmodded runs;
- positions on which the unmodded runs all agree, counting how many each
  supersonic run changes, beside a further unmodded run that did the same job;
- error lines in the server log that unmodded runs do not produce;
- missing chunks and broken palettes.

A different decoration order is not a bug by itself, so two controls say what
order alone does: unmodded generating the same chunks in another order, and
subsonic, which is Concorde with no parallel stages. The position counts are
reported; only totals, errors and damaged data can fail the run.
"""
import collections
import importlib.util
import os
import re
import statistics
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
os.environ.setdefault("GATE_RADIUS", "128")
os.environ.setdefault("GATE_CENTERS", "2000,2000;-15008,-15008;40000,-8000;-6000,23008;100000,100000;8000,8000")


def _load(name):
    spec = importlib.util.spec_from_file_location(f"concorde_deco_{name}", os.path.join(HERE, f"{name}.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


gate = _load("terrain_gate")
bench, parity = gate.bench, gate.parity

VANILLA_RUNS = int(os.environ.get("DECO_VANILLA_RUNS", "4"))
SUPER_RUNS = int(os.environ.get("DECO_SUPERSONIC_RUNS", "3"))
BLOCK_ID = re.compile(r"[a-z0-9_.-]+:[a-z0-9_/.-]+")
ERROR_LINE = re.compile(r"/ERROR\]|/FATAL\]|Exception|far chunk|Parallel \w+ error|unloaded chunk", re.I)


def decode(section):
    if not section or not section["bs_raw"]:
        return None, 0
    states, corrupt = parity.decode_palette(section["bs_raw"], 4, 4096)
    return states, corrupt


def block_id(state):
    m = BLOCK_ID.search(state)
    return m.group(0) if m else state


def census(chunks):
    counts, corrupt = collections.Counter(), 0
    for chunk in chunks.values():
        for section in chunk["sections"].values():
            states, bad = decode(section)
            corrupt += bad
            if states:
                counts.update(states)
    by_block = collections.Counter()
    for state, n in counts.items():
        by_block[block_id(state)] += n
    return by_block, corrupt


def changed_positions(training, others):
    """For positions where every training run agrees, how many each other run changes."""
    changed = [0] * len(others)
    pairs = [collections.Counter() for _ in others]
    stable_total = 0
    base = training[0]
    for pos, chunk in base.items():
        for sy in chunk["sections"]:
            group = [run.get(pos, {}).get("sections", {}).get(sy) for run in training]
            rest = [run.get(pos, {}).get("sections", {}).get(sy) for run in others]
            if not all(group):
                continue
            first = group[0]["bs_hash"]
            agree = all(g["bs_hash"] == first for g in group)
            if agree and all(r and r["bs_hash"] == first for r in rest):
                stable_total += 4096
                continue
            decoded = [decode(g)[0] for g in group]
            if any(d is None for d in decoded):
                continue
            stable = [i for i in range(4096) if all(d[i] == decoded[0][i] for d in decoded[1:])]
            stable_total += len(stable)
            for n, section in enumerate(rest):
                states = decode(section)[0]
                if states is None:
                    continue
                for i in stable:
                    if states[i] != decoded[0][i]:
                        changed[n] += 1
                        pairs[n][(block_id(decoded[0][i]), block_id(states[i]))] += 1
    return stable_total, changed, pairs


def error_lines(log):
    out = collections.Counter()
    for line in log.splitlines():
        if ERROR_LINE.search(line):
            out[re.sub(r"-?\d+", "#", line.split("]: ", 1)[-1])[:200]] += 1
    return out


def main():
    hard, _, auto_add = bench.analyze_compat(gate.MODS, [])
    if hard:
        raise SystemExit(f"[decoration] mod conflict: {hard}")
    os.makedirs(bench.JAR_CACHE_DIR, exist_ok=True)
    os.makedirs(bench.META_CACHE_DIR, exist_ok=True)
    resolved, _ = bench.resolve_suite_mods(gate.MODS, [], auto_add)
    bench.populate_parity_base(resolved)

    failures, runs, errors = [], {}, {}
    names = [f"vanilla_{i + 1}" for i in range(VANILLA_RUNS)] + [f"supersonic_{i + 1}" for i in range(SUPER_RUNS)]
    controls = ["reordered_1", "subsonic_1"]
    for name in names + controls:
        mode = name.rsplit("_", 1)[0]
        pattern = "region"
        if mode == "reordered":
            mode, pattern = "vanilla", "concentric"
        chunks, log = gate.generate(f"deco_{name}", mode, mineshafts=True, features=True, pattern=pattern)
        runs[name], errors[name] = chunks, error_lines(log)
        if mode == "supersonic":
            failures.extend(gate.log_problems(name, mode, log))
        print(f"[decoration] {name}: {len(chunks)} chunks, {sum(errors[name].values())} error lines", flush=True)

    vanilla = [n for n in names if n.startswith("vanilla")]
    supersonic = [n for n in names if n.startswith("supersonic")]
    expected = len(gate.CENTERS) * (2 * ((gate.RADIUS + 15) // 16) + 1) ** 2
    counts = {}
    for name in names:
        if len(runs[name]) < expected:
            failures.append(f"{name}: {len(runs[name])} full chunks, expected {expected}")
        counts[name], corrupt = census(runs[name])
        if corrupt:
            failures.append(f"{name}: {corrupt} broken palette entries")

    rows, flagged = [], []
    for block in sorted(set().union(*counts.values())):
        v = [counts[n][block] for n in vanilla]
        s = [counts[n][block] for n in supersonic]
        mean_v, mean_s = statistics.mean(v), statistics.mean(s)
        delta = mean_s - mean_v
        allowed = max(0.05 * mean_v, 2 * (max(v) - min(v)), 100)
        missing = mean_v >= 20 and max(s) == 0
        invented = max(v) == 0 and min(s) >= 20
        if abs(delta) > allowed or missing or invented:
            flagged.append(block)
        if mean_v >= 200 or block in flagged:
            rows.append((abs(delta) / max(mean_v, 1), block, v, s, delta / max(mean_v, 1)))

    compared = [vanilla[-1]] + controls + supersonic
    stable, changed, pairs = changed_positions([runs[n] for n in vanilla[:-1]], [runs[n] for n in compared])

    known = set().union(*(errors[n] for n in vanilla))
    for name in supersonic:
        for line, n in errors[name].items():
            if line not in known:
                failures.append(f"{name}: {n}x new error line: {line}")
    if flagged:
        failures.append(f"block totals outside unmodded variation: {', '.join(flagged[:20])}")

    text = [f"## Decoration check: {expected} chunks per run, features on", "",
            f"Positions on which {len(vanilla) - 1} unmodded runs agree: {stable:,}. Changed by:", "",
            "| Run | Positions changed |", "|---|---:|",
            ]
    meaning = {vanilla[-1]: "unmodded", "reordered_1": "unmodded, other chunk order",
               "subsonic_1": "Concorde without parallel stages"}
    text += [f"| {name}{f' ({meaning[name]})' if name in meaning else ''} | {changed[i]:,} |"
             for i, name in enumerate(compared)]
    short = lambda block: block.removeprefix("minecraft:")
    mean_super = collections.Counter()
    for name in supersonic:
        mean_super.update(pairs[compared.index(name)])
    text += ["", "Most common changes (unmodded block to this run's block):", "",
             "| Change | supersonic (mean) | other chunk order | unmodded |", "|---|---:|---:|---:|"]
    for pair, n in mean_super.most_common(15):
        text.append(f"| {short(pair[0])} to {short(pair[1])} | {n // len(supersonic):,} "
                    f"| {pairs[compared.index('reordered_1')][pair]:,} | {pairs[0][pair]:,} |")
    text += ["", "Block totals, largest relative differences first:", "",
             "| Block | Unmodded min..max | Supersonic min..max | Mean difference | Outside variation |",
             "|---|---:|---:|---:|---|"]
    for _, block, v, s, rel in sorted(rows, reverse=True)[:40]:
        text.append(f"| {block} | {min(v):,}..{max(v):,} | {min(s):,}..{max(s):,} | {rel:+.2%} "
                    f"| {'YES' if block in flagged else ''} |")
    text += ["", f"Block types compared: {len(set().union(*counts.values()))}", ""]
    text += ["**FAILED**"] + [f"- {f}" for f in failures] if failures else ["**PASSED**"]
    text = "\n".join(text)
    print("\n" + text + "\n", flush=True)
    os.makedirs(bench.OUT_DIR, exist_ok=True)
    for path in (os.path.join(bench.OUT_DIR, "decoration_check.md"), os.environ.get("GITHUB_STEP_SUMMARY")):
        if path:
            with open(path, "a") as f:
                f.write(text + "\n")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
