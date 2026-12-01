import argparse
import hashlib
import re
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

from check_activation_obfuscation import dex_classes


MODULES = {
    "braille_keyboard": "com.Braille.BrailleKeyboardService",
    "vietnamese_keyboard": "com.google.android.accessibility.talkback.vietnameseime.VietnameseKeyboardService",
}
KEYBOARD_PREFIXES = (
    "com.Braille.",
    "com.google.android.accessibility.talkback.vietnameseime.",
    "com.google.android.accessibility.talkback.menurules.VietnameseTextActionsMenu",
)


def classes(apk):
    result = set()
    for name in apk.namelist():
        if re.fullmatch(r"classes(\d+)?\.dex", name):
            result.update(dex_classes(apk.read(name)))
    return result


def extract(archive, output, mapping):
    names = {
        "base": "meridian-phone-debug",
        **{module: module for module in MODULES},
    }
    with ZipFile(archive) as source:
        entries = {
            key: [name for name in source.namelist()
                  if Path(name).name in {key + "-master.apk", key + ".apk"}]
            for key in names
        }
        if not all(len(paths) == 1 for paths in entries.values()):
            raise ValueError(f"Unexpected APK set: {source.namelist()}")
        selected = {paths[0] for paths in entries.values()}
        extra = [name for name in source.namelist() if name.startswith("splits/")
                 and name.endswith(".apk") and name not in selected]
        if extra:
            raise ValueError(f"APK set unexpectedly requires configuration splits: {extra}")
        for key, file in names.items():
            (output / (file + ".apk")).write_bytes(source.read(entries[key][0]))

    keyboard_classes = set()
    for line in mapping.read_text().splitlines():
        match = re.fullmatch(r"([^ ]+) -> ([^ ]+):", line)
        if match and match[1].startswith(KEYBOARD_PREFIXES):
            keyboard_classes.update((match[1], match[2]))
    with ZipFile(output / "meridian-phone-debug.apk") as base:
        if any(item.compress_type != ZIP_DEFLATED for item in base.infolist()
               if re.fullmatch(r"classes(\d+)?\.dex", item.filename)):
            raise ValueError("Base APK DEX files must remain compressed")
        keyboard_assets = [name for name in base.namelist() if name.startswith("assets/meridian_keyboard_revision_")
                           or name == "assets/vi_keyboard_lexicon.txt"]
        if keyboard_assets:
            raise ValueError(f"Keyboard-specific assets in base APK: {keyboard_assets}")
        base_classes = classes(base)
        remaining = keyboard_classes & base_classes
        remaining.update(name for name in base_classes if name.startswith(KEYBOARD_PREFIXES))
        if remaining:
            raise ValueError(f"Keyboard implementation in base APK: {sorted(remaining)}")
    for module, expected_class in MODULES.items():
        with ZipFile(output / (module + ".apk")) as apk:
            if expected_class not in classes(apk):
                raise ValueError(f"{module} does not contain {expected_class}")
            if module == "vietnamese_keyboard" and "assets/vi_keyboard_lexicon.txt" not in apk.namelist():
                raise ValueError("Vietnamese keyboard does not contain its lexicon")


def base_fingerprint(path):
    fingerprint = hashlib.sha256()
    with ZipFile(path) as apk:
        entries = sorted(name for name in apk.namelist()
                         if not name.endswith("/") and not name.startswith("META-INF/"))
        for name in entries:
            fingerprint.update(name.encode("utf-8") + b"\0")
            fingerprint.update(hashlib.sha256(apk.read(name)).digest())
    return fingerprint.hexdigest()


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="action", required=True)
    extraction = commands.add_parser("extract")
    extraction.add_argument("archive", type=Path)
    extraction.add_argument("output", type=Path)
    extraction.add_argument("mapping", type=Path)
    fingerprint = commands.add_parser("fingerprint")
    fingerprint.add_argument("apk", type=Path)
    compatible = commands.add_parser("assert-same-base")
    compatible.add_argument("published", type=Path)
    compatible.add_argument("rebuilt", type=Path)
    args = parser.parse_args()
    if args.action == "extract":
        extract(args.archive, args.output, args.mapping)
    elif args.action == "fingerprint":
        print(base_fingerprint(args.apk))
    elif args.published.read_text().strip() != base_fingerprint(args.rebuilt):
        raise ValueError("The rebuilt base APK differs from the published base APK")


if __name__ == "__main__":
    main()
