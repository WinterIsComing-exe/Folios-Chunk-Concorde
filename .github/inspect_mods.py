"""Temporary: list what other performance mods patch, so Concorde's yield rules rest on their real hooks."""
import io, json, os, re, subprocess, sys, tempfile, urllib.parse, urllib.request, zipfile

UA = {"User-Agent": "concorde-compat-inspect/1.0"}
SLUGS = ["zfastnoise", "noisiumed", "noisium", "c2me-neoforge", "lithium", "modernfix"]
MC = '["1.21.1"]'
BODIES = [
    ("zfastnoise", r"(perf/noise/|MixinPlugin|NoiseChunkGenerator|populat|Populat)"),
        ("noisium", r"(NoiseChunkGeneratorMixin|ChainedBlockSourceMixin|MixinPlugin)\.class"),
    ("noisiumed", r"(NoiseChunkGeneratorMixin|ChainedBlockSourceMixin|MixinPlugin)\.class"),
    ("lithium", r"block_tracking/LevelChunkSectionMixin"),
    ("modernfix", r"(worldgen_allocation/(MaterialRuleList|NoiseChunk|DensityFunctionsHolderHolder|SplineCoordinate)Mixin|climate_column_cache/NoiseChunkMixin)"),
]

def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
        return r.read()

def api(path):
    return json.loads(get("https://api.modrinth.com/v2" + path))

def search(q):
    facets = urllib.parse.quote('[["categories:neoforge"],["versions:1.21.1"],["project_type:mod"]]')
    d = api(f"/search?query={urllib.parse.quote(q)}&facets={facets}&limit=12")
    return [(h["slug"], h["downloads"], h["description"][:110]) for h in d.get("hits", [])]

def parse(text):
    """javap -v output -> (targets, [(member, annotation, detail)])"""
    targets, hooks, member, ann, buf = [], [], "<class>", None, []
    for line in text.splitlines():
        s = line.strip()
        m = re.match(r"^\s{2}(?! )(.*\(.*\)|.*);$", line)
        if m and ann is None:
            member = s.rstrip(";")[:110]
        a = re.match(r"^(org\.spongepowered\.asm\.mixin\.[\w.]+|com\.llamalad7\.mixinextras\.[\w.]+)\($", s)
        if ann is None and a:
            ann, buf, depth = a.group(1).split(".")[-1], [], 1
            continue
        if ann is None and re.match(r"^(org\.spongepowered\.asm\.mixin\.(Overwrite|Final|Shadow))$", s):
            if s.endswith("Overwrite"):
                hooks.append((member, "Overwrite", ""))
            continue
        if ann is not None:
            if s == ")":
                detail = " ".join(buf)
                if ann == "Mixin":
                    targets += re.findall(r"class L([\w/$]+);", detail) + re.findall(r'"([\w./$]+)"', detail)
                elif ann not in ("Shadow", "Final", "Unique", "Mutable", "Accessor", "Invoker", "Implements", "Interface", "Dynamic", "Debug", "Pseudo"):
                    hooks.append((member, ann, re.sub(r"org\.spongepowered\.asm\.mixin\.injection\.", "", detail)[:260]))
                ann = None
            else:
                buf.append(s)
    return targets, hooks

def inspect_jar(data, label, depth=0):
    z = zipfile.ZipFile(io.BytesIO(data))
    names = z.namelist()
    for n in names:
        if n.endswith("neoforge.mods.toml"):
            t = z.read(n).decode("utf-8", "replace")
            print(f"  [{label}] modIds={re.findall(r'^\s*modId\s*=\s*.([\w-]+)', t, re.M)[:3]}")
    configs = [n for n in names if n.endswith(".json") and "mixin" in n.lower() and "refmap" not in n.lower()]
    tmp = tempfile.mkdtemp()
    z.extractall(tmp)
    for c in configs:
        try:
            cfg = json.loads(z.read(c))
        except Exception:
            continue
        if "package" not in cfg:
            continue
        classes = [cfg["package"] + "." + m for k in ("mixins", "server") for m in cfg.get(k, [])]
        print(f"  [{label}] config {c}: {len(classes)} mixins, plugin={cfg.get('plugin')}, priority={cfg.get('mixinPriority')}")
        for i in range(0, len(classes), 1):
            cn = classes[i]
            p = os.path.join(tmp, cn.replace(".", "/") + ".class")
            if not os.path.isfile(p):
                continue
            out = subprocess.run(["javap", "-v", "-p", p], capture_output=True, text=True).stdout
            targets, hooks = parse(out)
            tg = ",".join(sorted({t.replace("/", ".").replace("net.minecraft.", "mc.") for t in targets}))
            prio = re.search(r"priority=(\d+)", out)
            useful = [(m, a, d) for m, a, d in hooks]
            print(f"    MIX {cn[len(cfg['package'])+1:]} -> {tg}" + (f" prio={prio.group(1)}" if prio else ""))
            for m, a, d in useful:
                print(f"        @{a} {d}  ## {m[:90]}")
    for n in names:
        if n.endswith(".jar") and depth < 2:
            inner = os.path.basename(n)
            if any(k in inner.lower() for k in ("c2me", "moonrise", "lithium", "noise", "scalable", "modernfix")):
                inspect_jar(z.read(n), inner, depth + 1)
    for cn in sorted(n for n in names if n.endswith(".class")):
        for slug, pat in BODIES:
            if label.startswith(slug) and re.search(pat, cn):
                out = subprocess.run(["javap", "-c", "-p", os.path.join(tmp, cn)], capture_output=True, text=True).stdout
                print(f"#### BODY {label} {cn}")
                for line in out.splitlines():
                    s = line.strip()
                    if not s or s.startswith(("aload", "iload", "dload", "fload", "lload", "astore", "istore", "dstore", "fstore", "lstore", "dup", "pop", "areturn", "ireturn")):
                        continue
                    if ": " in s and not any(k in s for k in ("invoke", "getfield", "putfield", "getstatic", "putstatic", " new ", "ldc", "if", "goto", "instanceof", "checkcast", "athrow", "switch")):
                        continue
                    print("   ", re.sub(r"#\d+(, +\d+)? +// ", "", s)[:230])

def main():
    for q in ("fastnoise", "noise generation performance", "worldgen optimization", "chunk generation faster"):
        print(f"SEARCH {q!r}")
        for h in search(q):
            print("   ", h)
    for slug in SLUGS:
        print(f"\n======== {slug}")
        try:
            vs = api(f"/project/{slug}/version?loaders=" + urllib.parse.quote('["neoforge"]') + "&game_versions=" + urllib.parse.quote(MC))
            if not vs:
                print("  no NeoForge 1.21.1 build")
                continue
            v = vs[0]
            f = next((f for f in v["files"] if f.get("primary")), v["files"][0])
            print(f"  version {v['version_number']} file {f['filename']}")
            inspect_jar(get(f["url"]), slug)
        except Exception as e:
            print(f"  ERROR {type(e).__name__}: {e}")

main()
