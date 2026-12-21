import os, re, subprocess, time
p = subprocess.Popen(["bash", "run.sh", "nogui"], cwd="/tmp/mc", stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
def send(c): p.stdin.write(c + "\n"); p.stdin.flush()
def wait(key, lim=300):
    out, t0 = [], time.time()
    for ln in p.stdout:
        print(ln, end="", flush=True); out.append(ln)
        if key.lower() in ln.lower(): return out, time.time() - t0
        if time.time() - t0 > lim: raise TimeoutError(key)
    raise RuntimeError("EOF before " + key)
def dump(cmd, tag): send(cmd); send("say " + tag); o, _ = wait(tag, 30); return "".join(o)
def run_c(name, cx, cz, r):
    send("chunky world minecraft:overworld"); send(f"chunky center {cx} {cz}"); send(f"chunky radius {r}"); send("chunky start")
    o, dt = wait("task finished", 480)
    m = re.search(r"Processed:\s*(\d+)", o[-1])
    n = int(m.group(1)) if m else (((r + 15) // 16) * 2 + 1) ** 2
    return f"| {name} | {n} | {dt:.1f}s | {n/dt:.2f} |\n"
wait("Done (", 240)
rows = ["| Mode | Chunks | Time | CPS |\n|---|---:|---:|---:|\n"]
run_c("warmup", 0, 0, 96)
send("concorde toggle all"); send("say __OFF__"); wait("__OFF__", 20)
rows.append(run_c("OFF", 15000, 15000, 250))
send("concorde toggle all"); send("concorde profile geosleep"); send("concorde stages on"); send("concorde stages reset"); send("concorde pregen on")
rows.append(run_c("geosleep", 25000, 25000, 250))
s1 = dump("concorde stats", "__S1__"); t1 = dump("concorde stages", "__T1__")
send("concorde pregen off"); send("stop"); p.wait(timeout=60)
with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
    f.write("## Concorde v4.0 Bench (4 vCPU, Terralith+Tectonic)\n" + "".join(rows) + "\n```\n" + s1 + t1 + "\n```\n")
