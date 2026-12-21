import os, queue, re, subprocess, threading, time

p = subprocess.Popen(
    ["bash", "run.sh", "nogui"],
    cwd="/tmp/mc",
    stdin=subprocess.PIPE,
    stdout=subprocess.PIPE,
    stderr=subprocess.STDOUT,
    text=True,
    bufsize=1,
)
q = queue.Queue()
threading.Thread(target=lambda: ([q.put(l) for l in p.stdout], q.put(None)), daemon=True).start()

def send(c):
    p.stdin.write(c + "\n")
    p.stdin.flush()

def kill():
    p.kill()
    subprocess.run(["pkill", "-9", "-f", "neoforge"], stderr=subprocess.DEVNULL)

def wait(k, lim=240):
    o, t0 = [], time.time()
    while True:
        try:
            ln = q.get(timeout=max(0.1, lim - (time.time() - t0)))
        except queue.Empty:
            kill()
            raise TimeoutError(k)
        if ln is None:
            raise RuntimeError("EOF before " + k)
        print(ln, end="", flush=True)
        o.append(ln)
        lo = ln.lower()
        if "preparing crash report" in lo:
            time.sleep(1)
            kill()
            raise RuntimeError(ln.strip())
        if k.lower() in lo:
            return o, time.time() - t0

def dump(c, tag):
    send(c)
    send("say " + tag)
    o, _ = wait(tag, 30)
    return "".join(o)

def run_c(name, cx, cz, r):
    send("chunky world minecraft:overworld")
    send(f"chunky center {cx} {cz}")
    send(f"chunky radius {r}")
    send("chunky start")
    o, dt = wait("task finished", 600)
    m = re.search(r"Processed:\s*(\d+)", o[-1])
    n = int(m.group(1)) if m else (((r + 15) // 16) * 2 + 1) ** 2
    return n, dt, n / dt

def rx(pat, txt, g=1, d="?"):
    m = re.search(pat, txt)
    return m.group(g) if m else d

def summarize_stats(name, s, st):
    noise = f"{rx(r'NOISE: chunks=(\d+)', s)}c @ {rx(r'NOISE:.*?avg=([\d.]+ms)', s)}"
    sleep = f"{rx(r'sleeping=\d+ \(([^)]+)\)', s)} (eager={rx(r'eagerStruct=(\d+)', s)}, woke={rx(r'woke=(\d+)', s)}/{rx(r'queued=(\d+)', s)})"
    surf = f"{rx(r'SURFACE: chunks=(\d+)', s)}c @ {rx(r'SURFACE:.*?avg=([\d.]+ms)', s)} (trim={rx(r'trimmed=([\d.]+%)', s)})"
    feat = f"fast={rx(r'placeFast=(\d+)', s)} fb={rx(r'fallback=(\d+)', s)}"
    errs = rx(r'errs=(\d+)', s)
    top = []
    for ln in st.splitlines():
        m = re.search(r"(minecraft:\S+)\s+count=(\d+)\s+avg=([\d.]+ms)", ln)
        if m and len(top) < 6:
            top.append(f"`{m.group(1).replace('minecraft:','')}` {m.group(3)}")
    return (
        f"| **{name}** | {noise} | {sleep} | {surf} | {feat} | {errs} |\n",
        f"- **{name} top stages:** " + " · ".join(top) + "\n",
    )

wait("Done (", 240)
send("concorde toggle all")
send("say __WARM_OFF__")
wait("__WARM_OFF__", 20)
run_c("warmup", 0, 0, 128)
n0, t0, c0 = run_c("OFF", 15000, 15000, 400)

send("concorde toggle all")
send("concorde profile geosleep")
send("concorde stages on")
send("concorde stages reset")
send("concorde pregen on")
n1, t1, c1 = run_c("geosleep", 25000, 25000, 400)
s1 = dump("concorde stats", "__S1__")
st1 = dump("concorde stages", "__T1__")

send("concorde profile turbo")
send("concorde stages reset")
send("concorde pregen on")
n2, t2, c2 = run_c("turbo", 35000, 35000, 400)
s2 = dump("concorde stats", "__S2__")
st2 = dump("concorde stages", "__T2__")
dg = dump("concorde diag", "__DG__")

send("concorde pregen off")
send("stop")
p.wait(timeout=60)

mean_on = (c1 + c2) / 2.0
mean_all = (c0 + c1 + c2) / 3.0
r1, top1 = summarize_stats("geosleep", s1, st1)
r2, top2 = summarize_stats("turbo", s2, st2)

md = (
    "## Concorde v4.1 Bench (4 vCPU, Terralith+Tectonic, r=400)\n"
    "| Mode | Chunks | Time | CPS | vs OFF |\n|---|---:|---:|---:|---:|\n"
    f"| OFF | {n0} | {t0:.1f}s | {c0:.2f} | 1.00x |\n"
    f"| geosleep | {n1} | {t1:.1f}s | {c1:.2f} | {c1/c0:.2f}x ({(c1/c0-1)*100:+.1f}%) |\n"
    f"| turbo | {n2} | {t2:.1f}s | {c2:.2f} | {c2/c0:.2f}x ({(c2/c0-1)*100:+.1f}%) |\n"
    f"| **Mean (ON)** | {n1+n2} | {t1+t2:.1f}s | **{mean_on:.2f}** | **{mean_on/c0:.2f}x ({(mean_on/c0-1)*100:+.1f}%)** |\n"
    f"| Mean (All 3) | {n0+n1+n2} | {t0+t1+t2:.1f}s | {mean_all:.2f} | — |\n\n"
    "| Mode | Noise | GeoSleep | Surface | Features | Errs |\n|---|---|---|---|---|---:|\n"
    + r1 + r2 + "\n" + top1 + top2
)
print("\n" + md)
with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
    f.write(md + "\n<details><summary>Raw stats, stages & diag</summary>\n\n```\n" + s1 + st1 + s2 + st2 + dg + "\n```\n</details>\n")
