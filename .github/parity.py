import gzip
import hashlib
import os
import queue
import re
import shutil
import signal
import struct
import subprocess
import threading
import time
import zlib

BASE_DIR = "/tmp/mc-base"
CONCORDE_JAR = "/tmp/concorde.jar"
OUT_DIR = "/tmp/bench-out"
WORK_ROOT = "/tmp/mc-parity"

RADIUS = int(os.environ.get("CONCORDE_PARITY_RADIUS", "64"))
MAX_WORKING = int(os.environ.get("CONCORDE_MAX_WORKING", "50"))

os.makedirs(OUT_DIR, exist_ok=True)
os.makedirs(WORK_ROOT, exist_ok=True)

DIM_SUBDIR = {
    "minecraft:overworld": "",
    "minecraft:the_nether": "DIM-1",
    "minecraft:the_end": "DIM1",
}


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
    if r._unpack(">B") != 10:
        raise ValueError("Expected root compound")
    r.read_string()
    return r.read_payload(10)


def hash_obj(obj):
    h = hashlib.sha256()

    def feed(v):
        if v is None:
            h.update(b"N")
        elif isinstance(v, bool):
            h.update(b"T" if v else b"F")
        elif isinstance(v, int):
            h.update(b"I" + str(v).encode("ascii") + b";")
        elif isinstance(v, float):
            h.update(b"D" + struct.pack(">d", v))
        elif isinstance(v, str):
            b = v.encode("utf-8", errors="replace")
            h.update(b"S" + struct.pack(">I", len(b)) + b)
        elif isinstance(v, tuple) and len(v) == 2:
            h.update(v[0].encode("ascii") + struct.pack(">I", len(v[1])) + v[1])
        elif isinstance(v, list):
            h.update(b"L" + struct.pack(">I", len(v)))
            for item in v:
                feed(item)
        elif isinstance(v, dict):
            h.update(b"M" + struct.pack(">I", len(v)))
            for k in sorted(v.keys()):
                feed(k)
                feed(v[k])
        else:
            feed(str(v))

    feed(obj)
    return h.digest()


def canon_state(st):
    if isinstance(st, str):
        return st
    name = st.get("Name", "")
    props = st.get("Properties")
    if not props:
        return name
    return name + "[" + ",".join(f"{k}={props[k]}" for k in sorted(props)) + "]"


def decode_palette(container, min_bits, count):
    pal_c = [canon_state(p) for p in container.get("palette", [])]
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


def decompress_payload(comp, payload, region_dir, cx, cz):
    if comp & 0x80:
        ext_path = os.path.join(region_dir, f"c.{cx}.{cz}.mcc")
        if not os.path.isfile(ext_path):
            raise RuntimeError(f"Missing external chunk file {ext_path}")
        with open(ext_path, "rb") as ef:
            payload = ef.read()
        comp = comp & 0x7F
    if comp == 2:
        return zlib.decompress(payload)
    if comp == 1:
        return gzip.decompress(payload)
    if comp == 3:
        return payload
    if comp == 4:
        try:
            import lz4.block  # type: ignore
            return lz4.block.decompress(payload)
        except Exception as e:
            raise RuntimeError(f"LZ4 compression (id=4) requires python lz4 package: {e}")
    raise RuntimeError(f"Unsupported compression {comp}")


def summarize_chunk(nbt):
    secs = {}
    for sec in nbt.get("sections", []):
        sy = sec.get("Y")
        bs = sec.get("block_states")
        bm = sec.get("biomes")
        bl = sec.get("BlockLight")
        sl = sec.get("SkyLight")
        secs[sy] = {
            "bs_hash": hash_container(bs) if bs else b"",
            "bm_hash": hash_container(bm) if bm else b"",
            "bs_raw": bs,
            "bm_raw": bm,
            "bl_hash": hashlib.sha256(bl[1]).digest() if isinstance(bl, tuple) else b"",
            "sl_hash": hashlib.sha256(sl[1]).digest() if isinstance(sl, tuple) else b"",
        }
    hms = {}
    for k, v in nbt.get("Heightmaps", {}).items():
        if isinstance(v, tuple) and v[0] == "LA":
            hms[k] = hashlib.sha256(v[1]).digest()
    return {
        "sections": secs,
        "heightmaps": hms,
        "is_light_on": nbt.get("isLightOn", 0),
        "structures_hash": hash_obj(nbt.get("structures")),
        "be_hash": hash_obj(nbt.get("block_entities")),
        "tick_hash": hash_obj((nbt.get("block_ticks"), nbt.get("fluid_ticks"), nbt.get("PostProcessing"))),
    }


def read_mca_folder(folder_dir, center_cx, center_cz, max_chunk_radius, is_region=True):
    chunks = {}
    if not os.path.isdir(folder_dir):
        return chunks
    for fn in sorted(os.listdir(folder_dir)):
        m = re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", fn)
        if not m:
            continue
        rx, rz = int(m.group(1)), int(m.group(2))
        with open(os.path.join(folder_dir, fn), "rb") as f:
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
            lx, lz = idx & 31, idx >> 5
            cx_est, cz_est = rx * 32 + lx, rz * 32 + lz
            raw = decompress_payload(comp, payload, folder_dir, cx_est, cz_est)
            nbt = parse_nbt(raw)
            if is_region:
                cx, cz = nbt.get("xPos"), nbt.get("zPos")
                if cx is None or cz is None:
                    continue
                if abs(cx - center_cx) <= max_chunk_radius and abs(cz - center_cz) <= max_chunk_radius:
                    if nbt.get("Status") in ("minecraft:full", "full"):
                        chunks[(cx, cz)] = summarize_chunk(nbt)
            else:
                pos = nbt.get("Position")
                if isinstance(pos, tuple) and pos[0] == "IA" and len(pos[1]) == 8:
                    cx, cz = struct.unpack(">ii", pos[1])
                else:
                    cx, cz = cx_est, cz_est
                if abs(cx - center_cx) <= max_chunk_radius and abs(cz - center_cz) <= max_chunk_radius:
                    chunks[(cx, cz)] = hash_obj(nbt)
    return chunks


def base_props(overrides):
    p = {
        "enabled": "true",
        "profile": "exact",
        "geoSleepEnabled": "false",
        "smartApertures": "false",
        "protectCaveBiomes": "true",
        "turboZeroCarvers": "false",
        "skipPreGenMobSpawns": "false",
        "noiseBanding": "false",
        "strictIntervalBanding": "false",
        "jaggedGuard": "true",
        "dfCse": "false",
        "wrapShortCircuit": "false",
        "baseHeightCache": "false",
        "surfaceCompiler": "false",
        "placementStreams": "false",
        "fastOre": "false",
        "diskColumns": "false",
        "fastJigsaw": "false",
        "jigsawLayout": "false",
        "fastLightSources": "false",
        "skipDynamicLightBlocks": "true",
        "parallelStages": "false",
        "parallelSpawn": "false",
        "directNbtSerialize": "false",
        "negativeReadCache": "false",
        "fluidSkip": "false",
        "skipEmptyPoiEntities": "false",
        "pooledDeflate": "false",
        "cruiseMode": "false",
        "stageProfiler": "false",
        "debugCounters": "false",
        "pregenMode": "off",
        "compressionMode": "deflate",
        "deflateLevel": "1",
    }
    if overrides:
        p.update(overrides)
    return p


def _kill_proc_group(p):
    try:
        os.killpg(os.getpgid(p.pid), signal.SIGKILL)
    except Exception:
        try:
            p.kill()
        except Exception:
            pass


def run_world(label, with_jar, overrides=None, dimension="minecraft:overworld",
              center_x=0, center_z=0, radius=None, wakeall=False):
    rad = RADIUS if radius is None else radius
    run_dir = os.path.join(WORK_ROOT, label)
    if os.path.exists(run_dir):
        shutil.rmtree(run_dir)
    os.makedirs(run_dir, exist_ok=True)
    os.symlink(os.path.join(BASE_DIR, "libraries"), os.path.join(run_dir, "libraries"))
    for name in ("run.sh", "eula.txt", "server.properties"):
        shutil.copy2(os.path.join(BASE_DIR, name), os.path.join(run_dir, name))
    shutil.copytree(os.path.join(BASE_DIR, "mods"), os.path.join(run_dir, "mods"))
    if with_jar:
        shutil.copy2(CONCORDE_JAR, os.path.join(run_dir, "mods", os.path.basename(CONCORDE_JAR)))
        cfg_dir = os.path.join(run_dir, "config")
        os.makedirs(cfg_dir, exist_ok=True)
        with open(os.path.join(cfg_dir, "folioschunkconcorde.properties"), "w") as f:
            for k, v in base_props(overrides).items():
                f.write(f"{k}={v}\n")
    with open(os.path.join(run_dir, "user_jvm_args.txt"), "w") as f:
        f.write(f"-Xms4G\n-Xmx6G\n-XX:+UseG1GC\n-Dchunky.maxWorkingCount={MAX_WORKING}\n")

    log_f = open(os.path.join(OUT_DIR, f"parity_{label}.log"), "w")
    p = subprocess.Popen(
        ["bash", "run.sh", "nogui"],
        cwd=run_dir,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
        start_new_session=True,
    )
    q = queue.Queue()
    threading.Thread(target=lambda: ([q.put(l) for l in p.stdout], q.put(None)), daemon=True).start()

    def send(c):
        p.stdin.write(c + "\n")
        p.stdin.flush()

    def wait_for(needle, lim=300):
        t0 = time.monotonic()
        nl = needle.lower()
        while True:
            rem = lim - (time.monotonic() - t0)
            if rem <= 0:
                _kill_proc_group(p)
                raise TimeoutError(f"parity[{label}] timeout before '{needle}'")
            ln = q.get(timeout=rem)
            if ln is None:
                raise RuntimeError(f"parity[{label}] EOF before '{needle}'")
            log_f.write(ln)
            if "preparing crash report" in ln.lower():
                time.sleep(1)
                _kill_proc_group(p)
                raise RuntimeError(ln.strip())
            if nl in ln.lower():
                return

    try:
        print(f"[parity] {label} dim={dimension} c=({center_x},{center_z}) r={rad}...", flush=True)
        wait_for("Done (", 300)
        send(f"chunky world {dimension}")
        send("chunky pattern region")
        send("chunky shape square")
        send(f"chunky center {center_x} {center_z}")
        send(f"chunky radius {rad}")
        send("chunky start")
        wait_for("task finished", 600)
        if wakeall and with_jar:
            send("concorde wakeall")
            time.sleep(5)
        send("save-all flush")
        wait_for("Saved the game", 120)
        send("stop")
        try:
            p.wait(timeout=30)
        except subprocess.TimeoutExpired:
            pr=subprocess.run(["pgrep","-P",str(p.pid)],capture_output=True,text=True)
            jp=pr.stdout.strip().split()[0] if pr.stdout.strip() else str(p.pid)
            js=subprocess.run(["jstack","-l",jp],capture_output=True,text=True,timeout=8).stdout
            print(f"--- PARITY[{label}] STOP JSTACK ---\n"+js[:6000]+"\n---",flush=True)
            _kill_proc_group(p)
            raise TimeoutError(f"parity[{label}] stop hung >30s")

        sub = DIM_SUBDIR.get(dimension, "")
        world_root = os.path.join(run_dir, "world", sub) if sub else os.path.join(run_dir, "world")
        ccx, ccz = center_x >> 4, center_z >> 4
        crad = (rad + 15) // 16
        return {
            "region": read_mca_folder(os.path.join(world_root, "region"), ccx, ccz, crad, True),
            "entities": read_mca_folder(os.path.join(world_root, "entities"), ccx, ccz, crad, False),
            "poi": read_mca_folder(os.path.join(world_root, "poi"), ccx, ccz, crad, False),
        }
    finally:
        if p.poll() is None:
            _kill_proc_group(p)
        log_f.close()
        shutil.rmtree(run_dir, ignore_errors=True)


def compare(ref_bundle, test_bundle):
    ref = ref_bundle["region"] if "region" in ref_bundle else ref_bundle
    test = test_bundle["region"] if "region" in test_bundle else test_bundle
    common = sorted(set(ref) & set(test))
    missing = len(set(ref) ^ set(test))
    blk_chunks = blk_total = bio_chunks = bio_total = hm_chunks = 0
    light_chunks = struct_chunks = be_chunks = tick_chunks = 0
    first = "—"
    for pos in common:
        ca, cb = ref[pos], test[pos]
        if ca["heightmaps"] != cb["heightmaps"]:
            hm_chunks += 1
        if ca["is_light_on"] != cb["is_light_on"]:
            light_chunks += 1
        if ca["structures_hash"] != cb["structures_hash"]:
            struct_chunks += 1
        if ca["be_hash"] != cb["be_hash"]:
            be_chunks += 1
        if ca["tick_hash"] != cb["tick_hash"]:
            tick_chunks += 1

        cb_d = cbm_d = cl_d = False
        for sy in sorted(set(ca["sections"]) | set(cb["sections"])):
            sa, sb = ca["sections"].get(sy), cb["sections"].get(sy)
            if not sa or not sb:
                cb_d = True
                blk_total += 1
                if first == "—":
                    first = f"`{pos} sec={sy} missing_section`"
                continue
            if sa["bl_hash"] != sb["bl_hash"] or sa["sl_hash"] != sb["sl_hash"]:
                cl_d = True
            if sa["bs_hash"] != sb["bs_hash"]:
                if not sa["bs_raw"] or not sb["bs_raw"]:
                    cb_d = True
                    blk_total += 1
                    if first == "—":
                        first = f"`{pos} sec={sy} one_sided_bs`"
                else:
                    da = decode_palette(sa["bs_raw"], 4, 4096)
                    db = decode_palette(sb["bs_raw"], 4, 4096)
                    for i in range(4096):
                        if da[i] != db[i]:
                            cb_d = True
                            blk_total += 1
                            if first == "—":
                                x, z, y = i & 15, (i >> 4) & 15, (sy << 4) + (i >> 8)
                                first = f"`{pos} ({x},{y},{z}) {da[i]}→{db[i]}`"
            if sa["bm_hash"] != sb["bm_hash"]:
                if not sa["bm_raw"] or not sb["bm_raw"]:
                    cbm_d = True
                    bio_total += 1
                else:
                    da = decode_palette(sa["bm_raw"], 1, 64)
                    db = decode_palette(sb["bm_raw"], 1, 64)
                    for i in range(64):
                        if da[i] != db[i]:
                            cbm_d = True
                            bio_total += 1
        if cb_d:
            blk_chunks += 1
        if cbm_d:
            bio_chunks += 1
        if cl_d:
            light_chunks += 1

    ent_diffs = 0
    poi_diffs = 0
    if "entities" in ref_bundle and "entities" in test_bundle:
        ra, ta = ref_bundle["entities"], test_bundle["entities"]
        ent_diffs = sum(1 for k in (set(ra) | set(ta)) if ra.get(k) != ta.get(k))
    if "poi" in ref_bundle and "poi" in test_bundle:
        ra, ta = ref_bundle["poi"], test_bundle["poi"]
        poi_diffs = sum(1 for k in (set(ra) | set(ta)) if ra.get(k) != ta.get(k))

    return {
        "chunks": len(common),
        "miss": missing,
        "blk_total": blk_total,
        "blk_chunks": blk_chunks,
        "bio_total": bio_total,
        "bio_chunks": bio_chunks,
        "hm_chunks": hm_chunks,
        "light_chunks": light_chunks,
        "struct_chunks": struct_chunks,
        "be_chunks": be_chunks,
        "tick_chunks": tick_chunks,
        "ent_diffs": ent_diffs,
        "poi_diffs": poi_diffs,
        "first": first,
    }


def main():
    ref = run_world("vanilla_ref", False)
    cases = [
        ("vanilla_ctrl", False, None),
        ("only_wrapSC", True, {"wrapShortCircuit": "true"}),
        ("only_cse", True, {"dfCse": "true"}),
        ("only_banding", True, {"noiseBanding": "true"}),
        ("only_surface", True, {"surfaceCompiler": "true"}),
        ("only_placement", True, {"placementStreams": "true"}),
        ("only_fastOre", True, {"fastOre": "true"}),
        ("only_fastLight", True, {"fastLightSources": "true"}),
        ("only_io_nbt_jig", True, {"directNbtSerialize": "true", "fastJigsaw": "true", "jigsawLayout": "true", "baseHeightCache": "true"}),
    ]
    exp_chunks = (2 * ((RADIUS + 15) // 16) + 1) ** 2
    lines = [
        f"## Parity Bisect vs `vanilla_ref` (`r={RADIUS}`, ~`{exp_chunks}` chunks)\n",
        "| Case | Chunks (miss) | Blk (c) | Bio (c) | HM | Light | Struct | BE | Tick | Ent | POI | First Diff |\n",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|\n",
    ]
    for label, with_jar, ov in cases:
        got = run_world(label, with_jar, ov)
        d = compare(ref, got)
        lines.append(
            f"| **{label}** | {d['chunks']} ({d['miss']}) | {d['blk_total']} ({d['blk_chunks']}) | "
            f"{d['bio_total']} ({d['bio_chunks']}) | {d['hm_chunks']} | {d['light_chunks']} | "
            f"{d['struct_chunks']} | {d['be_chunks']} | {d['tick_chunks']} | {d['ent_diffs']} | {d['poi_diffs']} | {d['first']} |\n"
        )

    md = "".join(lines)
    with open(os.path.join(OUT_DIR, "parity_report.txt"), "w") as f:
        f.write(md)
    print("\n" + md)
    sp = os.environ.get("GITHUB_STEP_SUMMARY")
    if sp:
        with open(sp, "a") as f:
            f.write("\n" + md)


if __name__ == "__main__":
    main()
