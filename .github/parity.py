import gzip
import hashlib
import os
import queue
import re
import shutil
import struct
import subprocess
import threading
import time
import zlib

BASE_DIR = "/tmp/mc-base"
CONCORDE_JAR = "/tmp/concorde.jar"
OUT_DIR = "/tmp/bench-out"
WORK_ROOT = "/tmp/mc-parity"

RADIUS = int(os.environ.get("CONCORDE_PARITY_RADIUS", "128"))
MAX_WORKING = int(os.environ.get("CONCORDE_MAX_WORKING", "50"))
STRICT = os.environ.get("PARITY_STRICT", "false").lower() == "true"

os.makedirs(OUT_DIR, exist_ok=True)
os.makedirs(WORK_ROOT, exist_ok=True)


# ---------------------------------------------------------------------------
# Minimal pure-Python NBT + Anvil .mca reader (big-endian, zero extra deps)
# ---------------------------------------------------------------------------
class NbtReader:
    def __init__(self, data):
        self.data = data
        self.pos = 0

    def _unpack(self, fmt):
        sz = struct.calcsize(fmt)
        val = struct.unpack_from(fmt, self.data, self.pos)
        self.pos += sz
        return val[0]

    def read_string(self):
        n = self._unpack(">H")
        s = self.data[self.pos:self.pos + n].decode("utf-8", errors="replace")
        self.pos += n
        return s

    def read_payload(self, tag):
        if tag == 1:
            return self._unpack(">b")
        if tag == 2:
            return self._unpack(">h")
        if tag == 3:
            return self._unpack(">i")
        if tag == 4:
            return self._unpack(">q")
        if tag == 5:
            return self._unpack(">f")
        if tag == 6:
            return self._unpack(">d")
        if tag == 7:
            n = self._unpack(">i")
            b = self.data[self.pos:self.pos + n]
            self.pos += n
            return ("BA", b)
        if tag == 8:
            return self.read_string()
        if tag == 9:
            elem_tag = self._unpack(">B")
            n = self._unpack(">i")
            return [self.read_payload(elem_tag) for _ in range(n)]
        if tag == 10:
            out = {}
            while True:
                t = self._unpack(">B")
                if t == 0:
                    return out
                name = self.read_string()
                out[name] = self.read_payload(t)
        if tag == 11:
            n = self._unpack(">i")
            b = self.data[self.pos:self.pos + n * 4]
            self.pos += n * 4
            return ("IA", b)
        if tag == 12:
            n = self._unpack(">i")
            b = self.data[self.pos:self.pos + n * 8]
            self.pos += n * 8
            return ("LA", b)
        raise ValueError(f"Unknown NBT tag {tag} at offset {self.pos}")


def parse_nbt(buf):
    r = NbtReader(buf)
    tag = r._unpack(">B")
    if tag != 10:
        raise ValueError(f"Expected root compound (10), got {tag}")
    _ = r.read_string()
    return r.read_payload(10)


def read_region_chunks(world_dir, max_chunk_radius):
    region_dir = os.path.join(world_dir, "region")
    chunks = {}
    if not os.path.isdir(region_dir):
        return chunks
    for fn in sorted(os.listdir(region_dir)):
        m = re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", fn)
        if not m:
            continue
        rx, rz = int(m.group(1)), int(m.group(2))
        path = os.path.join(region_dir, fn)
        with open(path, "rb") as f:
            blob = f.read()
        if len(blob) < 8192:
            continue
        for idx in range(1024):
            entry = struct.unpack_from(">I", blob, idx * 4)[0]
            if entry == 0:
                continue
            off = (entry >> 8) * 4096
            if off + 5 > len(blob):
                continue
            length = struct.unpack_from(">I", blob, off)[0]
            comp = blob[off + 4]
            payload = blob[off + 5:off + 4 + length]
            if comp == 2:
                raw = zlib.decompress(payload)
            elif comp == 1:
                raw = gzip.decompress(payload)
            elif comp == 3:
                raw = payload
            else:
                raise RuntimeError(f"Unsupported compression type {comp} in {fn}")
            nbt = parse_nbt(raw)
            cx = nbt.get("xPos")
            cz = nbt.get("zPos")
            if cx is None or cz is None:
                continue
            if abs(cx) <= max_chunk_radius and abs(cz) <= max_chunk_radius:
                if nbt.get("Status") in ("minecraft:full", "full"):
                    chunks[(cx, cz)] = summarize_chunk(nbt)
    return chunks


def canon_state(st):
    if isinstance(st, str):
        return st
    name = st.get("Name", "")
    props = st.get("Properties")
    if not props:
        return name
    return name + "[" + ",".join(f"{k}={props[k]}" for k in sorted(props)) + "]"


def decode_palette(container, min_bits, count):
    pal = container.get("palette", [])
    pal_c = [canon_state(p) for p in pal]
    if not pal_c:
        return []
    if len(pal_c) == 1 or "data" not in container:
        return [pal_c[0]] * count
    raw = container["data"][1]
    bits = max(min_bits, (len(pal_c) - 1).bit_length())
    per_long = 64 // bits
    mask = (1 << bits) - 1
    out = []
    num_longs = len(raw) // 8
    for i in range(count):
        li = i // per_long
        if li >= num_longs:
            out.append(pal_c[0])
            continue
        word = struct.unpack_from(">Q", raw, li * 8)[0]
        pidx = (word >> ((i % per_long) * bits)) & mask
        out.append(pal_c[pidx] if pidx < len(pal_c) else pal_c[0])
    return out


def hash_container(container):
    h = hashlib.sha256()
    for p in container.get("palette", []):
        h.update(canon_state(p).encode("utf-8"))
        h.update(b"\x00")
    if "data" in container:
        h.update(container["data"][1])
    return h.digest()


def summarize_chunk(nbt):
    secs = {}
    for sec in nbt.get("sections", []):
        sy = sec.get("Y")
        bs = sec.get("block_states")
        bm = sec.get("biomes")
        secs[sy] = {
            "bs_hash": hash_container(bs) if bs else b"",
            "bm_hash": hash_container(bm) if bm else b"",
            "bs_raw": bs,
            "bm_raw": bm,
        }
    hms = {}
    for k, v in nbt.get("Heightmaps", {}).items():
        if isinstance(v, tuple) and v[0] == "LA":
            hms[k] = hashlib.sha256(v[1]).digest()
    return {"sections": secs, "heightmaps": hms}


# ---------------------------------------------------------------------------
# Server runner
# ---------------------------------------------------------------------------
def write_safe_config(run_dir):
    cfg_dir = os.path.join(run_dir, "config")
    os.makedirs(cfg_dir, exist_ok=True)
    props = {
        "enabled": "true",
        "profile": "safe",
        "geoSleepEnabled": "false",
        "smartApertures": "false",
        "protectCaveBiomes": "false",
        "turboZeroCarvers": "false",
        "skipPreGenMobSpawns": "false",
        "noiseBanding": "true",
        "jaggedGuard": "true",
        "dfCse": "true",
        "baseHeightCache": "true",
        "biomeCache": "true",
        "surfaceCompiler": "true",
        "placementStreams": "true",
        "fastOre": "true",
        "diskColumns": "true",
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


def run_world(mode):
    run_dir = os.path.join(WORK_ROOT, mode)
    if os.path.exists(run_dir):
        shutil.rmtree(run_dir)
    os.makedirs(run_dir, exist_ok=True)
    os.symlink(os.path.join(BASE_DIR, "libraries"), os.path.join(run_dir, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(BASE_DIR, name), os.path.join(run_dir, name))
    shutil.copytree(os.path.join(BASE_DIR, "mods"), os.path.join(run_dir, "mods"))
    if mode != "vanilla":
        shutil.copy2(CONCORDE_JAR, os.path.join(run_dir, "mods", os.path.basename(CONCORDE_JAR)))
        write_safe_config(run_dir)
    with open(os.path.join(run_dir, "user_jvm_args.txt"), "w") as f:
        f.write(f"-Xms4G\n-Xmx6G\n-XX:+UseG1GC\n-Dchunky.maxWorkingCount={MAX_WORKING}\n")

    log_path = os.path.join(OUT_DIR, f"parity_{mode}.log")
    log_f = open(log_path, "w")
    p = subprocess.Popen(
        ["bash", "run.sh", "nogui"],
        cwd=run_dir,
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

    def wait_for(needle, lim=300):
        t0 = time.monotonic()
        buf = []
        nl = needle.lower()
        while True:
            rem = lim - (time.monotonic() - t0)
            if rem <= 0:
                p.kill()
                raise TimeoutError(f"parity[{mode}] timeout before '{needle}'")
            ln = q.get(timeout=rem)
            if ln is None:
                raise RuntimeError(f"parity[{mode}] EOF before '{needle}'")
            log_f.write(ln)
            buf.append(ln)
            if "preparing crash report" in ln.lower():
                time.sleep(1)
                p.kill()
                raise RuntimeError(ln.strip())
            if nl in ln.lower():
                return buf

    try:
        print(f"[parity] Generating {mode} r={RADIUS} at (0,0)...", flush=True)
        wait_for("Done (", 300)
        send("chunky world minecraft:overworld")
        send("chunky shape square")
        send("chunky center 0 0")
        send(f"chunky radius {RADIUS}")
        send("chunky start")
        wait_for("task finished", 600)
        send("save-all flush")
        wait_for("Saved the game", 120)
        send("stop")
        p.wait(timeout=60)
        chunk_r = (RADIUS + 15) // 16
        return read_region_chunks(os.path.join(run_dir, "world"), chunk_r)
    finally:
        if p.poll() is None:
            p.kill()
        log_f.close()
        shutil.rmtree(run_dir, ignore_errors=True)


def main():
    a = run_world("vanilla")
    b = run_world("safe")

    keys_a = set(a.keys())
    keys_b = set(b.keys())
    missing = sorted(keys_a ^ keys_b)
    common = sorted(keys_a & keys_b)

    block_diff_chunks = 0
    total_block_diffs = 0
    biome_diff_chunks = 0
    total_biome_diffs = 0
    hm_diff_chunks = 0
    samples = []

    for pos in common:
        ca, cb = a[pos], b[pos]
        if ca["heightmaps"] != cb["heightmaps"]:
            hm_diff_chunks += 1
        all_sy = sorted(set(ca["sections"]) | set(cb["sections"]))
        c_blk_diff = False
        c_bio_diff = False
        for sy in all_sy:
            sa = ca["sections"].get(sy)
            sb = cb["sections"].get(sy)
            if not sa or not sb:
                c_blk_diff = True
                continue
            if sa["bs_hash"] != sb["bs_hash"] and sa["bs_raw"] and sb["bs_raw"]:
                da = decode_palette(sa["bs_raw"], 4, 4096)
                db = decode_palette(sb["bs_raw"], 4, 4096)
                for i in range(4096):
                    if da[i] != db[i]:
                        c_blk_diff = True
                        total_block_diffs += 1
                        if len(samples) < 12:
                            x, z, y = i & 15, (i >> 4) & 15, (sy << 4) + (i >> 8)
                            samples.append(f"BLOCK chunk={pos} local=({x},{y},{z}): vanilla={da[i]} vs safe={db[i]}")
            if sa["bm_hash"] != sb["bm_hash"] and sa["bm_raw"] and sb["bm_raw"]:
                da = decode_palette(sa["bm_raw"], 1, 64)
                db = decode_palette(sb["bm_raw"], 1, 64)
                for i in range(64):
                    if da[i] != db[i]:
                        c_bio_diff = True
                        total_biome_diffs += 1
                        if len(samples) < 12:
                            samples.append(f"BIOME chunk={pos} sy={sy} q={i}: vanilla={da[i]} vs safe={db[i]}")
        if c_blk_diff:
            block_diff_chunks += 1
        if c_bio_diff:
            biome_diff_chunks += 1

    ok = (len(missing) == 0 and block_diff_chunks == 0 and biome_diff_chunks == 0 and hm_diff_chunks == 0)
    status = "PASS (0 diffs)" if ok else "DIFF DETECTED"
    md = (
        f"## Parity Gate (`vanilla` vs `safe`, `r={RADIUS}`): **{status}**\n"
        f"- Compared chunks: `{len(common)}` (vanilla={len(keys_a)}, safe={len(keys_b)}, missing/extra={len(missing)})\n"
        f"- Block diffs: `{total_block_diffs}` blocks across `{block_diff_chunks}` chunks\n"
        f"- Biome diffs: `{total_biome_diffs}` cells across `{biome_diff_chunks}` chunks\n"
        f"- Heightmap diffs: `{hm_diff_chunks}` chunks\n"
    )
    if samples:
        md += "\n```\n" + "\n".join(samples) + "\n```\n"

    with open(os.path.join(OUT_DIR, "parity_report.txt"), "w") as f:
        f.write(md)

    print("\n" + md)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a") as f:
            f.write("\n" + md)

    if STRICT and not ok:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
