#!/usr/bin/env python3
"""Exports a sanitized compile-only host ABI stub JAR (`meridian-host-stubs.jar`) for independent
plugin builds.

Starts from the R8-kept plugin host allowlist and automatically includes the transitive closure
of superclasses, interfaces, and method/field signature types within Meridian's accessibility
packages (strictly excluding licensing/activation/update namespaces). Every method's `Code` and
`SourceFile` attributes are stripped so zero host implementation bytecode is exported. For `R$*`
resource classes, `ACC_FINAL` and `ConstantValue` are also stripped so plugin compilers emit live
`sget` lookups against the installed host APK rather than inlining build-specific IDs.
"""

import argparse
from pathlib import Path
import re
import struct
import zipfile

ALLOWLIST_EXACT = {
    "com/google/android/accessibility/talkback/assistantvoice/AssistantVoiceSpeaker",
    "com/google/android/accessibility/talkback/taskassistant/AssistantRuntimeContract",
    "com/google/android/accessibility/talkback/taskassistant/TaskHost",
    "com/google/android/accessibility/talkback/taskassistant/AssistantTaskSession",
    "com/google/android/accessibility/talkback/taskassistant/AssistantSpeechTurn",
    "com/google/android/accessibility/talkback/taskassistant/AssistantOfflineSession",
    "com/google/android/accessibility/talkback/taskassistant/TaskOperation",
    "com/google/android/accessibility/talkback/taskassistant/TaskNode",
    "com/google/android/accessibility/talkback/taskassistant/TaskScreen",
    "com/google/android/accessibility/talkback/taskassistant/TaskApp",
    "com/google/android/accessibility/talkback/taskassistant/TaskStep",
    "com/google/android/accessibility/talkback/taskassistant/TaskState",
    "com/google/android/accessibility/talkback/taskassistant/TaskExecution",
    "com/google/android/accessibility/talkback/taskassistant/TaskProtocol",
    "com/google/android/accessibility/talkback/taskassistant/AssistantTargets",
    "com/google/android/accessibility/talkback/taskassistant/OfflineTaskCommand",
    "com/google/android/accessibility/talkback/taskassistant/OfflineScreenStep",
    "com/google/android/accessibility/talkback/taskassistant/OfflineTaskScreen",
    "com/google/android/accessibility/talkback/taskassistant/TaskScreenReader",
    "com/google/android/accessibility/talkback/taskassistant/CapturedTaskScreen",
    "com/google/android/accessibility/talkback/taskassistant/AssistantRequestTrace",

    "com/google/android/accessibility/talkback/dictation/ZipformerModels",
    "com/google/android/accessibility/talkback/dictation/SpeechTranscriber",
    "com/google/android/accessibility/talkback/dictation/ZipformerModels$Part",
    "com/google/android/accessibility/talkback/dictation/SodaEngineFiles",
    "com/google/android/accessibility/talkback/dictation/OfflineSodaPlugin",
    "com/google/android/accessibility/talkback/recognition/LotteryCheckResult",
    "com/google/android/accessibility/talkback/recognition/LotteryRecognitionOutcome",
    "com/google/android/accessibility/talkback/recognition/ParsedLotteryTicket",
    "com/google/android/accessibility/talkback/recognition/LotteryStation",
    "com/google/android/accessibility/talkback/recognition/LotteryRegion",
    "com/google/android/accessibility/talkback/recognition/LotteryPlugin",
    "com/google/android/accessibility/talkback/recognition/LivePromptPlugin",
    "com/google/android/accessibility/talkback/recognition/DocumentLabelPlugin",
    "com/google/android/accessibility/utils/output/ColorNameUtils",
    "com/google/android/accessibility/talkback/recognition/LiveLightPlugin",
    "com/google/android/accessibility/talkback/recognition/ColorSample",
    "com/google/android/accessibility/talkback/recognition/LiveColorPlugin",
    "com/google/android/accessibility/talkback/recognition/CocoObjectCatalog",
    "com/google/android/accessibility/talkback/recognition/DetectedObject",
    "com/google/android/accessibility/talkback/recognition/ObjectFinderRecognizer",
    "com/google/android/accessibility/talkback/recognition/CurrencyModelOutput",
    "com/google/android/accessibility/talkback/recognition/CurrencyInputLayout",
    "com/google/android/accessibility/talkback/recognition/CurrencyPrediction",
    "com/google/android/accessibility/talkback/recognition/CurrencyReaderPlugin",
    "com/google/android/accessibility/talkback/translation/TranslationLanguages",
    "com/google/android/accessibility/talkback/translation/OnDeviceTranslation",
    "com/google/android/accessibility/talkback/recognition/DocumentAlignmentState",
    "com/google/android/accessibility/talkback/recognition/PhotoBox",
    "com/google/android/accessibility/talkback/recognition/PhotoSubjectKind",
    "com/google/android/accessibility/talkback/recognition/PhotoSubject",
    "com/google/android/accessibility/talkback/recognition/GuidedPhotoPlugin",
    "com/google/android/accessibility/talkback/imagecaption/TesseractOcr",
    "com/google/android/accessibility/talkback/imagecaption/OcrBreadcrumb",
    "com/google/android/accessibility/talkback/imagecaption/OcrEngine",
    "com/google/android/accessibility/talkback/imagecaption/PaddleTextDetector",
    "com/google/android/accessibility/talkback/imagecaption/OcrRecognizerPlugin",
    "com/google/android/accessibility/talkback/recognition/QrBarcodePlugin",
    "com/google/android/accessibility/talkback/actor/gemini/local/LocalLlmException",
    "com/google/android/accessibility/talkback/actor/gemini/local/LocalLlmMemoryException",
    "com/google/android/accessibility/talkback/actor/gemini/local/LocalLlmCancelledException",
    "com/google/android/accessibility/talkback/actor/gemini/local/LocalLlmEngine",
    "com/google/android/accessibility/utils/AppAccessibilityPlugin",
    "com/google/android/accessibility/utils/AppAccessibilityPlugin$ActionItem",
    "com/google/android/accessibility/utils/AppAccessibilityPlugin$ActionHandler",
    "com/google/android/accessibility/utils/AppAccessibilityPlugin$SpeechSink",
    "com/google/android/accessibility/utils/Role",
    "com/google/android/accessibility/utils/AccessibilityNodeInfoUtils",
    "com/google/android/accessibility/talkback/collapse/CollapseScript",
    "com/google/android/accessibility/talkback/collapse/CollapsedItem",
    "com/google/android/accessibility/talkback/collapse/CollapsedItem$ChildAction",
    "com/google/android/accessibility/talkback/collapse/ItemScan",
    "com/google/android/accessibility/talkback/appstore/AssistantPluginBridge",
    "com/google/android/accessibility/talkback/appstore/AssistantHostCallbacks",
    "com/google/android/accessibility/talkback/assistantvoice/AssistantSoundEffects",
    "com/google/android/accessibility/talkback/assistantvoice/AssistantSoundEffects$Sound",
    "com/google/android/accessibility/talkback/R",
    "com/google/android/accessibility/talkback/R$string",
    "com/google/android/accessibility/talkback/R$raw",
    "com/google/android/accessibility/talkback/R$id",
    "com/google/android/accessibility/talkback/R$xml",
    "com/google/android/accessibility/talkback/R$color",
    "com/google/android/accessibility/talkback/R$bool",
    "com/google/android/accessibility/talkback/R$integer",
    "com/google/android/accessibility/talkback/R$array",
    "com/google/android/accessibility/talkback/R$plurals",
    "com/google/android/accessibility/talkback/R$dimen",
    "com/google/android/accessibility/talkback/R$drawable",
    "com/google/android/accessibility/talkback/R$layout",
    "com/google/android/accessibility/talkback/R$style",
    "com/google/android/accessibility/talkback/TalkBackService",
    "com/google/android/accessibility/talkback/ActorState",
    "com/google/android/accessibility/talkback/Feedback",
    "com/google/android/accessibility/talkback/Pipeline",
    "com/google/android/accessibility/talkback/actor/DirectionNavigationActor$StateReader",
    "com/google/android/accessibility/talkback/actor/TextEditActor$State",
    "com/google/android/accessibility/talkback/actor/gemini/local/ModelDownloader",
    "com/google/android/accessibility/talkback/actor/gemini/local/ModelFiles",
    "com/google/android/accessibility/talkback/appstore/PluginManager",
    "com/google/android/accessibility/talkback/appstore/RecorderHostBridge",
    "com/google/android/accessibility/talkback/appstore/PluginHostBridge",
    "com/google/android/accessibility/talkback/recognition/LiveRecognitionActivity",
    "com/google/android/accessibility/talkback/appstore/PluginActivityDelegate",
    "com/google/android/accessibility/talkback/appstore/PluginServiceHost",
    "com/google/android/accessibility/talkback/appstore/PluginReceiverHost",
    "com/google/android/accessibility/talkback/appstore/PluginJobHost",
    "com/google/android/accessibility/talkback/appstore/PluginMenuHost",
    "com/google/android/accessibility/talkback/appstore/PluginMenuHost$MenuItemSpec",
    "com/google/android/accessibility/talkback/appstore/PluginDiagnosticsHost",
    "com/google/android/accessibility/talkback/appstore/PluginProxyActivity",
    "com/google/android/accessibility/talkback/appstore/PluginProxyTranslucentActivity",
    "com/google/android/accessibility/talkback/appstore/PluginProxyService",
    "com/google/android/accessibility/talkback/appstore/PluginProxyReceiver",
    "com/google/android/accessibility/talkback/appstore/PluginProxyJobService",
    "com/google/android/accessibility/talkback/appstore/PluginBootReceiver",
    "com/google/android/accessibility/talkback/appstore/PluginCommandHost",
    "com/google/android/accessibility/talkback/appstore/PluginToolProvider",
    "com/google/android/accessibility/talkback/appstore/VnspeakEngine",
    "com/google/android/accessibility/talkback/appstore/PluginAppHost",
    "com/google/android/accessibility/talkback/appstore/MeridianLauncherHost",
    "com/google/android/accessibility/talkback/appstore/MeridianSmsHost",
    "com/google/android/accessibility/talkback/appstore/MeridianLauncherImportHost",
    "com/google/android/accessibility/talkback/appstore/MeridianLauncherRuntime",
    "com/google/android/accessibility/talkback/appstore/MeridianLauncherRuntimeHost",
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
    "com/google/android/accessibility/utils/output/FailoverTextToSpeech",
    "com/google/android/accessibility/utils/output/FeedbackController",
    "com/google/android/accessibility/utils/output/FeedbackItem",
    "com/google/android/accessibility/utils/output/SpeechCachePlayer",
    "com/google/android/accessibility/utils/output/SpeechCleanupUtils",
    "com/google/android/accessibility/utils/output/SpeechController",
    "com/google/android/accessibility/utils/output/SpeechControllerImpl",
    "com/google/android/accessibility/utils/output/VoiceProfiles",
    "com/google/android/accessibility/utils/widget/KeyboardSafeEditText",
    "com/google/android/libraries/accessibility/utils/log/LogUtils",
}

BLOCKED_PREFIXES = (
    "com/google/android/accessibility/talkback/licensing/",
    "com/google/android/accessibility/talkback/update/",
    "io/meridian/licensing/",
)

ALLOWED_CLOSURE_PREFIXES = (
    "com/google/android/accessibility/",
    "com/google/android/libraries/accessibility/",
)

DESC_CLASS_RE = re.compile(r"L([A-Za-z0-9_/$]+);")


def is_seed(cls: str) -> bool:
    if cls.startswith(BLOCKED_PREFIXES):
        return False
    if cls in ALLOWLIST_EXACT:
        return True
    if "$" in cls:
        outer = cls.split("$", 1)[0]
        if outer in ALLOWLIST_EXACT and not outer.endswith("/R"):
            return True
    return False


def parse_and_strip_class(data: bytes, is_r_class: bool):
    """Returns (stripped_bytes, referenced_internal_classes)."""
    pos = 0
    magic, _minor, _major, cp_count = struct.unpack_from(">IHHH", data, pos)
    if magic != 0xCAFEBABE:
        return data, set()
    pos += 10
    utf8_map = {}
    class_idx_to_name_idx = {}
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            length = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            utf8_map[i] = data[pos : pos + length].decode("utf-8", errors="replace")
            pos += length
        elif tag == 7:
            class_idx_to_name_idx[i] = struct.unpack_from(">H", data, pos)[0]
            pos += 2
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            i += 2
            continue
        elif tag in (8, 16, 19, 20):
            pos += 2
        elif tag == 15:
            pos += 3
        else:
            raise ValueError(f"Unsupported constant pool tag {tag}")
        i += 1

    refs: set[str] = set()

    def class_name(idx: int) -> str:
        name_idx = class_idx_to_name_idx.get(idx)
        return utf8_map.get(name_idx, "") if name_idx else ""

    _flags, _this, super_idx, iface_count = struct.unpack_from(">HHHH", data, pos)
    pos += 8
    if super_idx:
        refs.add(class_name(super_idx))
    for _ in range(iface_count):
        iface_idx = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        refs.add(class_name(iface_idx))
    after_ifaces = pos

    def collect_desc(desc: str):
        for m in DESC_CLASS_RE.finditer(desc):
            refs.add(m.group(1))

    def filter_members(p: int, drop_code: bool, non_final_fields: bool):
        count = struct.unpack_from(">H", data, p)[0]
        p += 2
        out = bytearray(struct.pack(">H", count))
        for _ in range(count):
            m_flags, name_idx, desc_idx, attr_count = struct.unpack_from(">HHHH", data, p)
            p += 8
            collect_desc(utf8_map.get(desc_idx, ""))
            if non_final_fields:
                m_flags &= ~0x0010
            kept = []
            for _ in range(attr_count):
                a_name_idx, a_len = struct.unpack_from(">HI", data, p)
                a_end = p + 6 + a_len
                a_name = utf8_map.get(a_name_idx, "")
                if a_name == "Signature" and a_len == 2:
                    sig_idx = struct.unpack_from(">H", data, p + 6)[0]
                    collect_desc(utf8_map.get(sig_idx, ""))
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
        a_name_idx, a_len = struct.unpack_from(">HI", data, p := pos)
        a_end = pos + 6 + a_len
        a_name = utf8_map.get(a_name_idx, "")
        if a_name == "Signature" and a_len == 2:
            sig_idx = struct.unpack_from(">H", data, pos + 6)[0]
            collect_desc(utf8_map.get(sig_idx, ""))
        if a_name != "SourceFile":
            kept_cls_attrs.append(data[pos:a_end])
        pos = a_end

    cls_attrs = bytearray(struct.pack(">H", len(kept_cls_attrs)))
    for a in kept_cls_attrs:
        cls_attrs += a
    return data[:after_ifaces] + fields_bytes + methods_bytes + bytes(cls_attrs), refs


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("inputs", type=Path, nargs="+")
    args = parser.parse_args()

    all_classes: dict[str, bytes] = {}
    kotlin_modules: dict[str, bytes] = {}
    for root in args.inputs:
        if not root.exists():
            continue
        if root.is_dir():
            for path in sorted(root.rglob("*.class")):
                rel = path.relative_to(root).as_posix()
                cls = rel[:-6]
                if cls.startswith(ALLOWED_CLOSURE_PREFIXES) and not cls.startswith(BLOCKED_PREFIXES):
                    all_classes.setdefault(cls, path.read_bytes())
        elif root.suffix in (".jar", ".aar"):
            with zipfile.ZipFile(root) as zf:
                for name in sorted(zf.namelist()):
                    if name.startswith("META-INF/") and name.endswith(".kotlin_module"):
                        kotlin_modules.setdefault(name, zf.read(name))
                        continue
                    if not name.endswith(".class"):
                        continue
                    cls = name[:-6]
                    if cls.startswith(ALLOWED_CLOSURE_PREFIXES) and not cls.startswith(BLOCKED_PREFIXES):
                        all_classes.setdefault(cls, zf.read(name))

    queue = [cls for cls in sorted(all_classes) if is_seed(cls)]
    collected: dict[str, bytes] = {}
    while queue:
        cls = queue.pop()
        if cls in collected or cls not in all_classes:
            continue
        is_r = "/R$" in cls or cls.endswith("/R")
        stripped, refs = parse_and_strip_class(all_classes[cls], is_r)
        collected[cls] = stripped
        for ref in refs:
            if ref in all_classes and ref not in collected and not ref.startswith(BLOCKED_PREFIXES):
                queue.append(ref)

    if not collected:
        raise SystemExit("No allowed host ABI classes found in inputs")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.output, "w", compression=zipfile.ZIP_DEFLATED) as out:
        for cls in sorted(collected):
            out.writestr(cls + ".class", collected[cls])
        for km_name in sorted(kotlin_modules):
            out.writestr(km_name, kotlin_modules[km_name])
    print(f"Exported {len(collected)} stripped ABI stub classes (with transitive supertypes) to {args.output}")


if __name__ == "__main__":
    main()

