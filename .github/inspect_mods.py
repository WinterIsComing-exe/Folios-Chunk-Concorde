"""Temporary: exact descriptor of the fill method other mods wrap."""
import io, json, subprocess, tempfile, urllib.parse, urllib.request, zipfile

UA = {"User-Agent": "concorde-compat-inspect/1.0"}

def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
        return r.read()

v = json.loads(get("https://api.modrinth.com/v2/project/zfastnoise/version?loaders=" + urllib.parse.quote('["neoforge"]')
                   + "&game_versions=" + urllib.parse.quote('["1.21.1"]')))[0]
tmp = tempfile.mkdtemp()
zipfile.ZipFile(io.BytesIO(get(v["files"][0]["url"]))).extractall(tmp)
out = subprocess.run(["javap", "-p", "-s", f"{tmp}/org/codeberg/zenxarch/fastnoise/mixin/perf/noise/NoiseChunkGeneratorMixin.class"],
                     capture_output=True, text=True).stdout
print(out)
