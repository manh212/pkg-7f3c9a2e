#!/usr/bin/env bash
set -euo pipefail

data_repo=manh212/meridian-data
apk_dir="${1:?APK directory}"
version="${2:?base version code}"
revision="${3:?keyboard revision}"
base_commit="${4:?base commit}"
channel="${5:?release channel}"
module="${6:-both}"
tag="keyboards-$version-$channel"
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

new_release=false
if gh release view "$tag" --repo "$data_repo" > /dev/null 2>&1; then
  gh release download "$tag" --repo "$data_repo" --pattern catalog.json --dir "$stage"
elif [[ "$module" == both ]]; then
  printf '%s\n' '{}' > "$stage/catalog.json"
  new_release=true
  python3 scripts/verify_keyboard_apks.py fingerprint "$apk_dir/meridian-phone-debug.apk" > "$stage/base.apk.sha256"
else
  exit 1
fi

python3 - "$stage" "$apk_dir" "$version" "$revision" "$base_commit" "$channel" "$module" <<'PY'
import hashlib
import json
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile

stage, apks = map(Path, sys.argv[1:3])
version, revision = map(int, sys.argv[3:5])
commit, channel, selected = sys.argv[5:8]
path = stage / "catalog.json"
catalog = json.loads(path.read_text())
if not catalog:
    catalog = {"schema": 1, "versionCode": version, "channel": channel, "baseCommit": commit, "modules": {}}
assert catalog["schema"] == 1 and catalog["versionCode"] == version and catalog["channel"] == channel and catalog["baseCommit"] == commit
modules = catalog["modules"]
for name in (("braille_keyboard", "vietnamese_keyboard") if selected == "both" else (selected,)):
    source = apks / (name + ".apk")
    with ZipFile(source) as apk:
        packaged_revision = int(apk.read(f"assets/meridian_keyboard_revision_{name}.txt"))
    if packaged_revision != revision:
        raise SystemExit(f"Unexpected packaged revision {packaged_revision} of {name}")
    checksum = hashlib.sha256(source.read_bytes()).hexdigest()
    previous = modules.get(name, {})
    if previous.get("revision", 0) > revision:
        if selected == "both":
            continue
        raise SystemExit(f"A newer revision of {name} is already published")
    if previous.get("revision") == revision:
        if previous.get("sha256") != checksum:
            raise SystemExit(f"Revision {revision} of {name} already has a different checksum")
        continue
    target = stage / f"{name}-{revision}.apk"
    shutil.copyfile(source, target)
    modules[name] = {"revision": revision, "bytes": target.stat().st_size, "sha256": checksum}
path.write_text(json.dumps(catalog, indent=2) + "\n")
PY
shopt -s nullglob
assets=("$stage"/*.apk)
if [[ "$new_release" == true ]]; then
  gh release create "$tag" "${assets[@]}" "$stage/catalog.json" "$stage/base.apk.sha256" \
    --repo "$data_repo" --title "Meridian keyboards for $version ($channel)" \
    --prerelease --latest=false --notes "Keyboard modules for Meridian build $base_commit."
else
  if (( ${#assets[@]} )); then
    gh release upload "$tag" "${assets[@]}" --repo "$data_repo" --clobber
  fi
  gh release upload "$tag" "$stage/catalog.json" --repo "$data_repo" --clobber
fi
