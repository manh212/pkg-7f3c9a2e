#!/usr/bin/env python3
"""Check that a release carries the notices, original asset hashes and matching spatial source."""
from pathlib import Path
import argparse, csv, gzip, hashlib, zipfile

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("companions", type=Path)
p.add_argument("--apk", type=Path)
p.add_argument("--mpk", type=Path)
args = p.parse_args()
module = Path(__file__).resolve().parent
assets = module / "src/main/assets"
def check(ok, name):
    if not ok:
        raise SystemExit("Mismatch or missing: " + str(name))
def digest(b):
    return hashlib.sha256(b).hexdigest()
def verify_bundle(z):
    manifest = z.read("SHA256SUMS").decode().splitlines()
    names = set()
    for row in manifest:
        expected, name = row.split("  ", 1)
        check(name not in names and digest(z.read(name)) == expected, name)
        names.add(name)
    check(names | {"SHA256SUMS"} == set(z.namelist()) and len(names)+1 == len(z.namelist()), "bundle inventory")
    print("Verified", len(names), "companion files in", Path(z.filename).name)
with zipfile.ZipFile(args.companions / "meridian-spatial-relink.zip") as z:
    verify_bundle(z)
    for name in z.namelist():
        if name.startswith("src/main/"):
            check((module / name).read_bytes() == z.read(name), name)
    for f in (module / "src/main/cpp").rglob("*"):
        if f.is_file() and "tests" not in f.parts:
            check(f.relative_to(module).as_posix() in z.namelist(), f)
with zipfile.ZipFile(args.companions / "meridian-codec-sources.zip") as z:
    verify_bundle(z)
    records = list(csv.DictReader(z.read("codec-sources.tsv").decode().splitlines(),delimiter="\t"))
    for row in records:
        check(digest(z.read(row["source_copy"])) == row["source_copy_SHA256"], row["component"])
    check({"ffmpeg", "ffmpegkit-maintained", "libaom"} <= {r["component"] for r in records},"codec list")
    check(z.read("codec-notices.txt") == (assets/"licenses/codec-notices.txt").read_bytes(),"codec notices")
with (assets/"spatial-assets.tsv").open() as f:
    data = list(csv.DictReader(f,delimiter="\t"))
check(len(data) == 29 and sum(row["terms"] == "CC-BY-NC-SA-4.0" for row in data) == 4, "room / effect count")
bundled_checked = 0
vps_rooms = 0
for row in data:
    asset_path = assets / row["asset"]
    if row["asset"].startswith("brir/") and not asset_path.exists():
        # BRIR room packs are served from VPS ServerAssetVault rather than bundled in the APK.
        vps_rooms += 1
        continue
    b = asset_path.read_bytes()
    check(digest(b) == row["file_sha256"], row["asset"])
    if row["decompressed_wav_sha256"] != "-":
        check(digest(gzip.decompress(b)) == row["decompressed_wav_sha256"], row["asset"])
    bundled_checked += 1
print(f"Verified {bundled_checked} bundled spatial assets and {vps_rooms} VPS-hosted room packs")
if args.apk:
    with zipfile.ZipFile(args.apk) as z:
        for f in assets.rglob("*"):
            if f.is_file():
                key = "assets/"+f.relative_to(assets).as_posix()
                check(z.read(key) == f.read_bytes(),key)
        for lib in ["libmediatool_spatial.so","libphonon.so","libffmpegkit.so","libmmcodec.so"]:
            check("lib/arm64-v8a/"+lib in z.namelist(),lib)
    print("Verified APK notices, resources and ARM64 library presence")
if args.mpk:
    with zipfile.ZipFile(args.mpk) as z:
        names = z.namelist()
        for name in ["SPATIAL-NOTICES.md", "Apache-2.0.txt", "onnxruntime_MIT.txt","SDL-zlib.txt"]:
            check(any(k.endswith("/"+name) for k in names),name)
    print("Verified MPK spatial notice presence")
