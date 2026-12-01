#!/usr/bin/env python3
"""Exports a sanitized compile-only host ABI stub JAR (`meridian-host-stubs.jar`) for independent
plugin builds.

Only classes on the R8-kept plugin host allowlist are included. Every method's `Code` attribute
and `SourceFile` attribute are stripped so zero host implementation bytecode is exported. For
`R$*` resource classes, `ACC_FINAL` and `ConstantValue` are also stripped so plugin compilers emit
live `sget` lookups against the installed host APK rather than inlining build-specific IDs.
"""

import argparse
from pathlib import Path
import struct
import zipfile

ALLOWLIST_EXACT = {
    "com/google/android/accessibility/talkback/R",
    "com/google/android/accessibility/talkback/R$string",
    "com/google/android/accessibility/talkback/R$raw",
    "com/google/android/accessibility/talkback/R$id",
    "com/google/android/accessibility/talkback/R$xml",
    "com/google/android/accessibility/talkback/R$color",
    "com/google/android/accessibility/talkback/TalkBackService",
    "com/google/android/accessibility/talkback/ActorState",
    "com/google/android/accessibility/talkback/Feedback",
    "com/google/android/accessibility/talkback/Pipeline",
    "com/google/android/accessibility/talkback/actor/gemini/local/ModelDownloader",
    "com/google/android/accessibility/talkback/actor/gemini/local/ModelFiles",
    "com/google/android/accessibility/talkback/appstore/PluginManager",
    "com/google/android/accessibility/talkback/appstore/KeyboardModule",
    "com/google/android/accessibility/talkback/appstore/KeyboardSoundFiles",
    "com/google/android/accessibility/talkback/contextmenu/ContextMenu",
    "com/google/android/accessibility/talkback/contextmenu/ContextMenuItem",
    "com/google/android/accessibility/talkback/dictation/SandflyDictation",
    "com/google/android/accessibility/talkback/focusmanagement/AccessibilityFocusMonitor",
    "com/google/android/accessibility/talkback/focusmanagement/FocusProcessorForTapAndTouchExploration",
    "com/google/android/accessibility/talkback/gesture/SubmitText",
    "com/google/android/accessibility/talkback/keyboardecho/BrailleKeyboardEchoSettings",
    "com/google/android/accessibility/talkback/keyboardecho/KeyboardEchoSettings",
    "com/google/android/accessibility/talkback/menurules/NodeMenu",
    "com/google/android/accessibility/talkback/pause/PauseController",
    "com/google/android/accessibility/talkback/preference/base/ActionablePreference",
    "com/google/android/accessibility/talkback/preference/base/PreferenceCustomActions",
    "com/google/android/accessibility/talkback/preference/base/SearchMatcher",
    "com/google/android/accessibility/talkback/preference/base/TalkBackPreferenceFragment",
    "com/google/android/accessibility/talkback/preference/base/TalkbackBaseFragment",
    "com/google/android/accessibility/talkback/selector/SelectorController",
    "com/google/android/accessibility/talkback/soundthemes/SoundLibraryKt",
    "com/google/android/accessibility/talkback/soundthemes/LibrarySound",
    "com/google/android/accessibility/talkback/timer/SoundChoiceStore",
    "com/google/android/accessibility/talkback/timer/SoundChooser",
    "com/google/android/accessibility/talkback/timer/SoundFileStore",
    "com/google/android/accessibility/talkback/timer/SoundSlot",
    "com/google/android/accessibility/material/preference/AccessibilitySeekBarPreference",
    "com/google/android/accessibility/material/preference/AccessibilitySuitePreference",
    "com/google/android/accessibility/utils/AccessibilityEventUtils",
    "com/google/android/accessibility/utils/AccessibilityNodeInfoUtils",
    "com/google/android/accessibility/utils/Performance",
    "com/google/android/accessibility/utils/Role",
    "com/google/android/accessibility/utils/SharedPreferencesUtils",
    "com/google/android/accessibility/utils/input/CursorGranularity",
    "com/google/android/accessibility/utils/input/ImeEditFeedback",
    "com/google/android/accessibility/utils/input/TextCursorTracker",
    "com/google/android/accessibility/utils/input/TextEventFilter",
    "com/google/android/accessibility/utils/output/AudioTrackSpeechCachePlayer",
    "com/google/android/accessibility/utils/output/FeedbackController",
    "com/google/android/accessibility/utils/output/FeedbackItem",
    "com/google/android/accessibility/utils/output/SpeechCachePlayer",
    "com/google/android/accessibility/utils/output/SpeechCleanupUtils",
    "com/google/android/accessibility/utils/output/SpeechController",
    "com/google/android/accessibility/utils/output/SpeechControllerImpl",
    "com/google/android/accessibility/utils/output/VoiceProfiles",
    "com/google/android/accessibility/utils/widget/KeyboardSafeEditText",
}


def is_allowed(entry_name: str) -> bool:
    if not entry_name.endswith(".class"):
        return False
    cls = entry_name[:-6]
    if cls in ALLOWLIST_EXACT:
        return True
    if "$" in cls:
        outer = cls.split("$", 1)[0]
        if outer in ALLOWLIST_EXACT and not outer.endswith("/R"):
            return True
    return False


def strip_class(data: bytes, is_r_class: bool) -> bytes:
    pos = 0
    magic, _minor, _major, cp_count = struct.unpack_from(">IHHH", data, pos)
    if magic != 0xCAFEBABE:
        return data
    pos += 10
    utf8_map = {}
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            length = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            utf8_map[i] = data[pos : pos + length].decode("utf-8", errors="replace")
            pos += length
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            i += 2
            continue
        elif tag in (7, 8, 16, 19, 20):
            pos += 2
        elif tag == 15:
            pos += 3
        else:
            raise ValueError(f"Unsupported constant pool tag {tag}")
        i += 1

    _flags, _this, _super, iface_count = struct.unpack_from(">HHHH", data, pos)
    pos += 8 + iface_count * 2
    after_ifaces = pos

    def filter_members(p: int, drop_code: bool, non_final_fields: bool):
        count = struct.unpack_from(">H", data, p)[0]
        p += 2
        out = bytearray(struct.pack(">H", count))
        for _ in range(count):
            m_flags, name_idx, desc_idx, attr_count = struct.unpack_from(">HHHH", data, p)
            p += 8
            if non_final_fields:
                m_flags &= ~0x0010  # clear ACC_FINAL so R.* ids are never inlined
            kept = []
            for _ in range(attr_count):
                a_name_idx, a_len = struct.unpack_from(">HI", data, p)
                a_end = p + 6 + a_len
                a_name = utf8_map.get(a_name_idx, "")
                if (drop_code and a_name == "Code") or (non_final_fields and a_name == "ConstantValue"):
                    pass
                else:
                    kept.append(data[p:a_end])
                p = a_end
            out += struct.pack(">HHHH", m_flags, name_idx, desc_idx, len(kept))
            for a in kept:
                out += a
        return bytes(out), p

    fields_bytes, pos = filter_members(pos, drop_code=False, non_final_fields=is_r_class)
    methods_bytes, pos = filter_members(pos, drop_code=True, non_final_fields=False)

    attr_count = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    kept_cls_attrs = []
    for _ in range(attr_count):
        a_name_idx, a_len = struct.unpack_from(">HI", data, pos)
        a_end = p = pos + 6 + a_len
        if utf8_map.get(a_name_idx, "") != "SourceFile":
            kept_cls_attrs.append(data[pos:a_end])
        pos = a_end

    cls_attrs = bytearray(struct.pack(">H", len(kept_cls_attrs)))
    for a in kept_cls_attrs:
        cls_attrs += a
    return data[:after_ifaces] + fields_bytes + methods_bytes + bytes(cls_attrs)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("inputs", type=Path, nargs="+")
    args = parser.parse_args()

    collected: dict[str, bytes] = {}
    for root in args.inputs:
        if not root.exists():
            continue
        if root.is_dir():
            for path in sorted(root.rglob("*.class")):
                rel = path.relative_to(root).as_posix()
                if is_allowed(rel) and rel not in collected:
                    is_r = "/R$" in rel or rel.endswith("/R.class")
                    collected[rel] = strip_class(path.read_bytes(), is_r)
        elif root.suffix in (".jar", ".aar"):
            with zipfile.ZipFile(root) as zf:
                for name in sorted(zf.namelist()):
                    if is_allowed(name) and name not in collected:
                        is_r = "/R$" in name or name.endswith("/R.class")
                        collected[name] = strip_class(zf.read(name), is_r)

    if not collected:
        raise SystemExit("No allowed host ABI classes found in inputs")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.output, "w", compression=zipfile.ZIP_DEFLATED) as out:
        for name in sorted(collected):
            out.writestr(name, collected[name])
    print(f"Exported {len(collected)} stripped ABI stub classes to {args.output}")


if __name__ == "__main__":
    main()
