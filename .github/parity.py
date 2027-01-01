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
    def __init__(self, data, typed=False):
        self.data = data
        self.pos = 0
        self.typed = typed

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
            v = self._unpack(">b")
            return ("TY1", v) if self.typed else v
        if tag == 2:
            v = self._unpack(">h")
            return ("TY2", v) if self.typed else v
        if tag == 3:
            v = self._unpack(">i")
            return ("TY3", v) if self.typed else v
        if tag == 4:
            v = self._unpack(">q")
            return ("TY4", v) if self.typed else v
        if tag == 5:
            v = self._unpack(">f")
            return ("TY5", v) if self.typed else v
        if tag == 6:
            v = self._unpack(">d")
            return ("TY6", v) if self.typed else v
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
            items = [self.read_payload(elem_tag) for _ in range(n)]
            return ("TL", elem_tag, items) if self.typed else items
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


def parse_nbt(buf, typed=False):
    r = NbtReader(buf, typed=typed)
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
        elif isinstance(v, tuple):
            if len(v) == 2 and isinstance(v[0], str) and v[0] in ("BA", "IA", "LA"):
                h.update(v[0].encode("ascii") + struct.pack(">I", len(v[1])) + v[1])
            elif len(v) == 2 and isinstance(v[0], str) and v[0].startswith("TY"):
                h.update(v[0].encode("ascii"))
                feed(v[1])
            elif len(v) == 3 and v[0] == "TL":
                h.update(b"TL" + bytes([v[1]]) + struct.pack(">I", len(v[2])))
                for item in v[2]:
                    feed(item)
            else:
                h.update(b"P" + struct.pack(">I", len(v)))
                for item in v:
                    feed(item)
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


def strip_ephemeral_entity_uuids(obj):
    if isinstance(obj, dict):
        return {k: strip_ephemeral_entity_uuids(v) for k, v in obj.items() if k != "UUID"}
    if isinstance(obj, list):
        return [strip_ephemeral_entity_uuids(x) for x in obj]
    if isinstance(obj, tuple) and len(obj) == 3 and obj[0] == "TL":
        return ("TL", obj[1], [strip_ephemeral_entity_uuids(x) for x in obj[2]])
    return obj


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
        return [], 0
    if len(pal_c) == 1 or "data" not in container:
        return [pal_c[0]] * count, 0
    raw = container["data"][1]
    bits = max(min_bits, (len(pal_c) - 1).bit_length())
    per_long = 64 // bits
    expected_longs = (count + per_long - 1) // per_long
    corrupt = 1 if len(raw) != expected_longs * 8 else 0
    mask = (1 << bits) - 1
    out = []
    num_longs = len(raw) // 8
    for i in range(count):
        li = i // per_long
        if li >= num_longs:
            corrupt += 1
            out.append(pal_c[0])
            continue
        word = struct.unpack_from(">Q", raw, li * 8)[0]
        pidx = (word >> ((i % per_long) * bits)) & mask
        if pidx >= len(pal_c):
            corrupt += 1
            out.append(pal_c[0])
        else:
            out.append(pal_c[pidx])
    return out, corrupt


def hash_container(container):
    h = hashlib.sha256()
    for p in container.get("palette", []):
        h.update(canon_state(p).encode("utf-8"))
        h.update(b"\x00")
    if "data" in container:
        h.update(container["data"][1])
    return h.digest()


def decompress_lz4_block_stream(payload):
    """Decompresses lz4-java LZ4BlockOutputStream (used by MC 1.20.5+ / 1.21.1 VERSION_LZ4)."""
    pos = 0
    total = len(payload)
    out = bytearray()
    lz4_block = None
    while pos < total:
        if pos + 21 > total or payload[pos:pos + 8] != b"LZ4Block":
            raise RuntimeError(f"Invalid LZ4Block header at offset {pos}")
        token = payload[pos + 8]
        method = token & 0xF0
        comp_len, orig_len, _checksum = struct.unpack_from("<III", payload, pos + 9)
        pos += 21
        if pos + comp_len > total:
            raise RuntimeError(f"Truncated LZ4Block body at offset {pos}")
        blk = payload[pos:pos + comp_len]
        pos += comp_len
        if method == 0x10:
            if len(blk) != orig_len:
                raise RuntimeError("LZ4Block RAW length mismatch")
            out.extend(blk)
        elif method == 0x20:
            if lz4_block is None:
                import lz4.block  # type: ignore
                lz4_block = lz4.block
            out.extend(lz4_block.decompress(blk, uncompressed_size=orig_len))
        else:
            raise RuntimeError(f"Unsupported LZ4Block method 0x{method:02x}")
    return bytes(out)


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
        return decompress_lz4_block_stream(payload)
    raise RuntimeError(f"Unsupported compression {comp}")


def canonical_structures(structs):
    """A chunk's structure data with each reference list sorted. The game keeps those as a hash set and writes
    them in whatever order the set gives, which differs between two unmodded runs that reload chunks."""
    if not isinstance(structs, dict) or not isinstance(structs.get("References"), dict):
        return structs
    refs = {}
    for name, value in structs["References"].items():
        if isinstance(value, tuple) and value[0] == "LA":
            value = (value[0], b"".join(sorted(value[1][i:i + 8] for i in range(0, len(value[1]), 8))))
        refs[name] = value
    return {**structs, "References": refs}


def summarize_chunk(nbt, nbt_typed):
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
    structs = nbt.get("structures")
    has_struct = bool(isinstance(structs, dict) and structs.get("starts"))
    return {
        "sections": secs,
        "heightmaps": hms,
        "is_light_on": nbt.get("isLightOn", 0),
        "has_struct": has_struct,
        "structure_ids": sorted(set((structs or {}).get("starts") or {}) | set((structs or {}).get("References") or {})),
        "be_ids": sorted("%s@%s,%s,%s" % (b.get("id"), b.get("x"), b.get("y"), b.get("z"))
                         for b in (nbt.get("block_entities") or [])),
        "structures_hash": hash_obj(canonical_structures(nbt_typed.get("structures"))),
        "be_hash": hash_obj(nbt_typed.get("block_entities")),
        "tick_hash": hash_obj((nbt_typed.get("block_ticks"), nbt_typed.get("fluid_ticks"), nbt_typed.get("PostProcessing"))),
    }


def _is_empty_aux(nbt, key):
    if not nbt:
        return True
    v = nbt.get(key)
    if v is None:
        return True
    if isinstance(v, (list, dict)):
        return len(v) == 0
    return False


def _has_unexpected_aux_keys(nbt, allowed):
    return any(k not in allowed for k in nbt.keys())


def read_mca_folder(folder_dir, center_cx, center_cz, max_chunk_radius, kind="region"):
    chunks = {}
    non_full = 0
    unlit = 0
    if not os.path.isdir(folder_dir):
        return chunks, non_full, unlit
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
            if length < 1 or off + 4 + length > len(blob):
                continue
            comp = blob[off + 4]
            payload = blob[off + 5:off + 4 + length]
            lx, lz = idx & 31, idx >> 5
            cx_est, cz_est = rx * 32 + lx, rz * 32 + lz
            raw = decompress_payload(comp, payload, folder_dir, cx_est, cz_est)
            nbt = parse_nbt(raw, typed=False)
            if kind == "region":
                cx, cz = nbt.get("xPos"), nbt.get("zPos")
                if cx is None or cz is None:
                    continue
                if abs(cx - center_cx) <= max_chunk_radius and abs(cz - center_cz) <= max_chunk_radius:
                    if nbt.get("Status") in ("minecraft:full", "full"):
                        if nbt.get("isLightOn", 0) != 1:
                            unlit += 1
                        nbt_typed = parse_nbt(raw, typed=True)
                        chunks[(cx, cz)] = summarize_chunk(nbt, nbt_typed)
                    else:
                        non_full += 1
            else:
                pos = nbt.get("Position")
                if isinstance(pos, tuple) and pos[0] == "IA" and len(pos[1]) == 8:
                    cx, cz = struct.unpack(">ii", pos[1])
                else:
                    cx, cz = cx_est, cz_est
                if abs(cx - center_cx) <= max_chunk_radius and abs(cz - center_cz) <= max_chunk_radius:
                    if kind == "entities":
                        empty = _is_empty_aux(nbt, "Entities") and not _has_unexpected_aux_keys(nbt, {"DataVersion", "Position", "Entities"})
                        nbt_t = parse_nbt(raw, typed=True)
                        chunks[(cx, cz)] = ("EMPTY" if empty else hash_obj(strip_ephemeral_entity_uuids(nbt_t)))
                    else:
                        empty = _is_empty_aux(nbt, "Sections") and not _has_unexpected_aux_keys(nbt, {"DataVersion", "Sections"})
                        nbt_t = parse_nbt(raw, typed=True)
                        chunks[(cx, cz)] = ("EMPTY" if empty else hash_obj(nbt_t))
    return chunks, non_full, unlit


def base_props(overrides):
    p = {
        "enabled": "true",
        "profile": "subsonic",
        "noiseBanding": "false",
        "jaggedGuard": "true",
        "dfCse": "false",
        "wrapShortCircuit": "false",
        "surfaceCompiler": "false",
        "placementStreams": "false",
        "fastOre": "false",
        "fastJigsaw": "false",
        "jigsawLayout": "false",
        "fastLightSources": "false",
        "checkDynamicLightBlocks": "true",
        "parallelStages": "false",
        "parallelSpawn": "false",
        "parallelMaxThreads": "0",
        "directNbtSerialize": "false",
        "pooledDeflate": "false",
        "stageProfiler": "false",
        "debugCounters": "false",
        "compressionMode": "server",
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
              center_x=0, center_z=0, radius=None):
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
        f.write(f"-Xms4G\n-Xmx6G\n-XX:+UseG1GC\n-XX:G1HeapRegionSize=4M\n-Dchunky.maxWorkingCount={MAX_WORKING}\n")

    log_f = open(os.path.join(OUT_DIR, f"parity_{label}.log"), "w", buffering=1)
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
                time.sleep(2)
                _kill_proc_group(p)
                raise RuntimeError(ln.strip())
            if nl in ln.lower():
                return

    try:
        print(f"[parity] {label} dim={dimension} c=({center_x},{center_z}) r={rad}...", flush=True)
        wait_for("Done (", 300)
        if center_x != 0 or center_z != 0:
            send("gamerule spawnChunkRadius 0")
        send(f"chunky world {dimension}")
        send("chunky pattern region")
        send("chunky shape square")
        send(f"chunky center {center_x} {center_z}")
        send(f"chunky radius {rad}")
        send("chunky start")
        wait_for("task finished", 600)
        send("save-all flush")
        wait_for("Saved the game", 120)
        send("stop")
        try:
            p.wait(timeout=30)
        except subprocess.TimeoutExpired:
            pr = subprocess.run(["pgrep", "-P", str(p.pid)], capture_output=True, text=True)
            jp = pr.stdout.strip().split()[0] if pr.stdout.strip() else str(p.pid)
            js = subprocess.run(["jstack", "-l", jp], capture_output=True, text=True, timeout=8).stdout
            print(f"--- PARITY[{label}] STOP JSTACK ---\n" + js[:6000] + "\n---", flush=True)
            _kill_proc_group(p)
            raise TimeoutError(f"parity[{label}] stop hung >30s")

        sub = DIM_SUBDIR.get(dimension, "")
        world_root = os.path.join(run_dir, "world", sub) if sub else os.path.join(run_dir, "world")
        ccx, ccz = center_x >> 4, center_z >> 4
        crad = (rad + 15) // 16
        reg_chunks, non_full, unlit = read_mca_folder(os.path.join(world_root, "region"), ccx, ccz, crad, "region")
        ent_chunks, _, _ = read_mca_folder(os.path.join(world_root, "entities"), ccx, ccz, crad, "entities")
        poi_chunks, _, _ = read_mca_folder(os.path.join(world_root, "poi"), ccx, ccz, crad, "poi")
        return {
            "meta": {"ccx": ccx, "ccz": ccz, "crad": crad},
            "region": reg_chunks,
            "entities": ent_chunks,
            "poi": poi_chunks,
            "non_full": non_full,
            "unlit": unlit,
        }
    finally:
        if p.poll() is None:
            _kill_proc_group(p)
        log_f.close()
        shutil.rmtree(run_dir, ignore_errors=True)


def _is_fluid_or_air(state_str):
    name = state_str.split("[", 1)[0]
    return name in ("minecraft:air", "minecraft:cave_air", "minecraft:void_air", "minecraft:water", "minecraft:lava")


def _is_aquatic_veg(state_str):
    return state_str.split("[", 1)[0] in (
        "minecraft:kelp", "minecraft:kelp_plant", "minecraft:seagrass", "minecraft:tall_seagrass"
    )


def compare(ref_bundle, test_bundle):
    ref = ref_bundle["region"] if "region" in ref_bundle else ref_bundle
    test = test_bundle["region"] if "region" in test_bundle else test_bundle
    meta = ref_bundle.get("meta", {})
    ccx = meta.get("ccx", 0)
    ccz = meta.get("ccz", 0)
    crad = meta.get("crad", max(2, (RADIUS + 15) // 16))
    int_rad = max(0, crad - 2)

    common = sorted(set(ref) & set(test))
    missing = len(set(ref) ^ set(test))
    blk_chunks = blk_total = int_blk_chunks = int_blk_total = 0
    bio_chunks = bio_total = hm_chunks = int_hm_chunks = 0
    light_chunks = struct_chunks = be_chunks = tick_chunks = 0
    deep_fluid_air = corrupt_pal = struct_covered = 0
    first = "—"

    def set_first(msg):
        nonlocal first
        if first == "—":
            first = msg

    for pos in common:
        ca, cb = ref[pos], test[pos]
        is_int = (abs(pos[0] - ccx) <= int_rad and abs(pos[1] - ccz) <= int_rad)
        if ca["has_struct"]:
            struct_covered += 1
        if ca["heightmaps"] != cb["heightmaps"]:
            hm_chunks += 1
            if is_int:
                int_hm_chunks += 1
            set_first(f"`{pos} hm_diff`")
        cl_d = ca["is_light_on"] != cb["is_light_on"]
        if cl_d:
            set_first(f"`{pos} isLightOn {ca['is_light_on']}→{cb['is_light_on']}`")
        if ca["structures_hash"] != cb["structures_hash"]:
            struct_chunks += 1
            set_first(f"`{pos} struct_diff`")
        if ca["be_hash"] != cb["be_hash"]:
            be_chunks += 1
            set_first(f"`{pos} be_diff`")
        if ca["tick_hash"] != cb["tick_hash"]:
            tick_chunks += 1
            set_first(f"`{pos} tick_diff`")

        cb_d = cbm_d = False
        for sy in sorted(set(ca["sections"]) | set(cb["sections"])):
            sa, sb = ca["sections"].get(sy), cb["sections"].get(sy)
            if not sa or not sb:
                cb_d = True
                blk_total += 1
                if is_int:
                    int_blk_total += 1
                set_first(f"`{pos} sec={sy} missing_section`")
                continue
            if sa["bl_hash"] != sb["bl_hash"] or sa["sl_hash"] != sb["sl_hash"]:
                cl_d = True
                set_first(f"`{pos} sec={sy} light_diff`")
            if sa["bs_hash"] != sb["bs_hash"]:
                if not sa["bs_raw"] or not sb["bs_raw"]:
                    cb_d = True
                    blk_total += 1
                    if is_int:
                        int_blk_total += 1
                    set_first(f"`{pos} sec={sy} one_sided_bs`")
                else:
                    da, cpa = decode_palette(sa["bs_raw"], 4, 4096)
                    db, cpb = decode_palette(sb["bs_raw"], 4, 4096)
                    corrupt_pal += cpa + cpb
                    for i in range(4096):
                        if da[i] != db[i]:
                            cb_d = True
                            blk_total += 1
                            if is_int:
                                int_blk_total += 1
                            wy = (sy << 4) + (i >> 8)
                            if wy < 62 and (_is_fluid_or_air(da[i]) or _is_fluid_or_air(db[i])) and not (_is_aquatic_veg(da[i]) or _is_aquatic_veg(db[i])):
                                deep_fluid_air += 1
                            set_first(f"`{pos} ({i & 15},{wy},{(i >> 4) & 15}) {da[i]}→{db[i]}`")
            if sa["bm_hash"] != sb["bm_hash"]:
                if not sa["bm_raw"] or not sb["bm_raw"]:
                    cbm_d = True
                    bio_total += 1
                    set_first(f"`{pos} sec={sy} one_sided_bm`")
                else:
                    da, cpa = decode_palette(sa["bm_raw"], 1, 64)
                    db, cpb = decode_palette(sb["bm_raw"], 1, 64)
                    corrupt_pal += cpa + cpb
                    for i in range(64):
                        if da[i] != db[i]:
                            cbm_d = True
                            bio_total += 1
                            set_first(f"`{pos} sec={sy} bio_diff {da[i]}→{db[i]}`")
        if cb_d:
            blk_chunks += 1
            if is_int:
                int_blk_chunks += 1
        if cbm_d:
            bio_chunks += 1
        if cl_d:
            light_chunks += 1

    ent_diffs = 0
    poi_diffs = 0
    if "entities" in ref_bundle and "entities" in test_bundle:
        ra, ta = ref_bundle["entities"], test_bundle["entities"]
        for k in (set(ra) | set(ta)):
            va = ra.get(k, "EMPTY")
            vb = ta.get(k, "EMPTY")
            if va != vb:
                ent_diffs += 1
                set_first(f"`{k} ent_diff`")
    if "poi" in ref_bundle and "poi" in test_bundle:
        ra, ta = ref_bundle["poi"], test_bundle["poi"]
        for k in (set(ra) | set(ta)):
            va = ra.get(k, "EMPTY")
            vb = ta.get(k, "EMPTY")
            if va != vb:
                poi_diffs += 1
                set_first(f"`{k} poi_diff`")

    return {
        "chunks": len(common),
        "miss": missing,
        "blk_total": blk_total,
        "blk_chunks": blk_chunks,
        "int_blk_total": int_blk_total,
        "int_blk_chunks": int_blk_chunks,
        "bio_total": bio_total,
        "bio_chunks": bio_chunks,
        "hm_chunks": hm_chunks,
        "int_hm_chunks": int_hm_chunks,
        "light_chunks": light_chunks,
        "struct_chunks": struct_chunks,
        "struct_covered": struct_covered,
        "be_chunks": be_chunks,
        "tick_chunks": tick_chunks,
        "ent_diffs": ent_diffs,
        "poi_diffs": poi_diffs,
        "deep_fluid_air": deep_fluid_air,
        "corrupt_pal": corrupt_pal,
        "unlit": test_bundle.get("unlit", 0),
        "non_full": test_bundle.get("non_full", 0),
        "first": first,
    }


def main():
    ref = run_world("vanilla_ref", False)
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
    cases = [
        ("vanilla_ctrl", False, None),
        ("subsonic", True, sub_ov),
        ("supersonic", True, sup_ov),
    ]
    exp_chunks = (2 * ((RADIUS + 15) // 16) + 1) ** 2
    lines = [
        f"## Overworld Parity vs `vanilla_ref` (`r={RADIUS}`, ~`{exp_chunks}` chunks)\n",
        "| Case | Chunks (miss) | IntBlk (c) | TotBlk (c) | DeepC/A | Bio (c) | HM (int) | Light | Struct (cov) | BE | Tick | Ent | POI | BadPal/Unlit/NonFull | First Diff |\n",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|\n",
    ]
    for label, with_jar, ov in cases:
        got = run_world(label, with_jar, ov)
        d = compare(ref, got)
        lines.append(
            f"| **{label}** | {d['chunks']} ({d['miss']}) | {d['int_blk_total']} ({d['int_blk_chunks']}) | "
            f"{d['blk_total']} ({d['blk_chunks']}) | {d['deep_fluid_air']} | {d['bio_total']} ({d['bio_chunks']}) | "
            f"{d['hm_chunks']} ({d['int_hm_chunks']}) | {d['light_chunks']} | {d['struct_chunks']} ({d['struct_covered']}) | "
            f"{d['be_chunks']} | {d['tick_chunks']} | {d['ent_diffs']} | {d['poi_diffs']} | "
            f"{d['corrupt_pal']}/{d['unlit']}/{d['non_full']} | {d['first']} |\n"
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
