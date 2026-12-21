import os, queue, re, subprocess, threading, time
p = subprocess.Popen(["bash", "run.sh", "nogui"], cwd="/tmp/mc", stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
q = queue.Queue()
threading.Thread(target=lambda: ([q.put(l) for l in p.stdout], q.put(None)), daemon=True).start()
def send(c): p.stdin.write(c + "\n"); p.stdin.flush()
def kill_mc(): p.kill(); subprocess.run(["pkill", "-9", "-f", "neoforge"], stderr=subprocess.DEVNULL)
