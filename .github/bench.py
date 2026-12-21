import os, queue, re, subprocess, threading, time

p = subprocess.Popen(["bash", "run.sh", "nogui"], cwd="/tmp/mc", stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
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
    o, dt = wait("task finished", 300)
    m = re.search(r"Processed:\s*(\d+)", o[-1])
    n = int(m.group(1)) if m else (((r + 15) // 16) * 2 + 1) ** 2
    return f"| {name} | {n} | {dt:.1f}s | {n/dt:.2f} |\n"

wait("Done (", 240)
rows = ["| Mode | Chunks | Time | CPS |\n|---|---:|---:|---:|\n"]
run_c("warmup", 0, 0, 80)

send("concorde toggle all")
send("say __OFF__")
wait("__OFF__", 20)
rows.append(run_c("OFF", 15000, 15000, 200))

send("concorde toggle all")
send("concorde profile geosleep")
send("concorde stages on")
send("concorde stages reset")
send("concorde pregen on")
rows.append(run_c("geosleep", 25000, 25000, 200))

s1 = dump("concorde stats", "__S1__")
t1 = dump("concorde stages", "__T1__")
send("concorde pregen off")
send("stop")
p.wait(timeout=60)

open(os.environ["GITHUB_STEP_SUMMARY"], "a").write("## Concorde v4.0 Bench\n" + "".join(rows) + "\n```\n" + s1 + t1 + "\n```\n")
