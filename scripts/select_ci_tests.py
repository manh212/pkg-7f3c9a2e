import argparse
import difflib
import json
import os
from pathlib import Path
import re
import subprocess


SOURCE = re.compile(r"^(.*?)/src/([^/]+)/(?:java|kotlin)/(.+)\.(?:java|kt)$")
PACKAGE = re.compile(r"^\s*package\s+([\w.]+)", re.MULTILINE)
IDENTIFIER = re.compile(r"\b[A-Za-z_$][\w$]*\b")
MANIFEST_COMPONENT = re.compile(r'android:name\s*=\s*"([^"]+)"')
FEATURE_ROOT = "com.google.android.accessibility.talkback."
SHARD_THRESHOLD = 200
SHARD_COUNT = 2
GENERIC_INNER_SYMBOLS = {
    "State", "Action", "Result", "Type", "Mode", "Builder", "Factory",
    "Callback", "Listener", "Config", "Entry", "Item", "Record", "Status",
    "Info", "Data", "Companion", "Holder", "Runner", "Task", "Event",
    "Target", "Order", "Filter", "Cache", "Key", "Value", "Node", "View",
    "Page", "List", "Text", "Focus", "Settings", "Helper", "Policy", "Rule",
    "Handler", "Manager", "Controller", "Service", "Provider", "Client",
    "Server", "Request", "Response", "Options", "Params", "Args", "Spec",
    "Meta", "Summary", "Report", "Stats", "Metrics", "Section", "Group",
    "Category", "Row", "Column", "Cell", "Header", "Footer", "Label",
    "Button", "Dialog", "Menu", "Tab", "Panel", "Screen", "Window",
    "Fragment", "Activity", "Source", "Kind", "Stage", "Phase", "Level",
}
FEATURES = {
    "actor": {"actor"},
    "actor.gemini": {"actor.gemini"},
    "actor.helper": {"actor.helper", "actor"},
    "actor.search": {"actor.search", "actor"},
    "actor.voicecommands": {"actor.voicecommands"},
    "aitts": {"aitts"},
    "analytics": {"analytics"},
    "assistantvoice": {"assistantvoice"},
    "appstore": {"appstore", "commands"},
    "audio": {"audio"},
    "backup": {"backup"},
    "calls": {"calls", "speakerphone"},
    "clipboard": {"clipboard"},
    "collapse": {"collapse", "scripting"},
    "commands": {"commands", "appstore"},
    "compositor": {"compositor"},
    "contextmenu": {"contextmenu"},
    "controller": {"controller"},
    "controlsounds": {"controlsounds", "soundthemes"},
    "dialog": {"dialog"},
    "dictation": {"dictation"},
    "directtouch": {"directtouch"},
    "dynamicfeature": {"dynamicfeature"},
    "eventprocessor": {"eventprocessor"},
    "feedbackpolicy": {"feedbackpolicy"},
    "flags": {"flags"},
    "floatingkeys": {"floatingkeys"},
    "focusmanagement": {"focusmanagement"},
    "gesture": {"gesture"},
    "granularediting": {"granularediting", "texteditor"},
    "icondetection": {"icondetection", "imagecaption"},
    "imagecaption": {"imagecaption", "recognition"},
    "imagedescription": {"imagedescription", "imagecaption"},
    "individualfeedback": {"individualfeedback", "soundthemes"},
    "interpreters": {"interpreters"},
    "ipc": {"ipc"},
    "keyboard": {"keyboard"},
    "keyboardecho": {"keyboardecho"},
    "labeling": {"labeling"},
    "licensing": {"licensing"},
    "liveaudio": {"liveaudio"},
    "livescreencontrol": {"livescreencontrol"},
    "logging": {"logging"},
    "menurules": {"menurules"},
    "migration": {"migration"},
    "monitor": {"monitor"},
    "notificationlist": {"notificationlist", "notifications"},
    "notifications": {"notifications", "timer"},
    "pause": {"pause"},
    "permission": {"permission"},
    "preference": {"preference"},
    "quickactions": {"quickactions"},
    "quicksettings": {"quicksettings"},
    "recognition": {"recognition"},
    "report": {"report"},
    "review": {"review"},
    "sandflyai": {"sandflyai", "actor.gemini"},
    "screenelements": {"screenelements"},
    "screenrecognition": {"screenrecognition"},
    "scripting": {"scripting", "collapse"},
    "selector": {"selector"},
    "shizuku": {"shizuku"},
    "soundthemes": {"soundthemes", "individualfeedback"},
    "speakerphone": {"speakerphone", "calls"},
    "speech": {"speech"},
    "speechbubble": {"speechbubble"},
    "speechdictionary": {"speechdictionary"},
    "status": {"status"},
    "stucktouch": {"stucktouch"},
    "subtitles": {"subtitles"},
    "taskassistant": {"taskassistant"},
    "textcorrection": {"textcorrection"},
    "texteditor": {"texteditor", "granularediting"},
    "timer": {"timer", "notifications"},
    "training": {"training", "trainingcommon", "tutorial"},
    "trainingcommon": {"trainingcommon", "tutorial"},
    "translation": {"translation"},
    "tutorial": {"tutorial", "trainingcommon"},
    "update": {"update"},
    "updatetasks": {"updatetasks"},
    "utils": {"utils"},
    "volume": {"volume"},
    "wallpaper": {"wallpaper"},
}
PLANNER_FILES = {
    "scripts/select_ci_tests.py",
    "scripts/run_ci_tests.py",
    "scripts/tests/test_select_ci_tests.py",
    ".github/workflows/build.yml",
}
SCRIPT_TEST_TRIGGERS = PLANNER_FILES | {
    "scripts/dex_references.py",
    "scripts/check_store_compatibility.py",
    "scripts/check_plugin_host_abi.py",
    "scripts/export_plugin_host_stubs.py",
    "scripts/pre-push-check.sh",
    "scripts/wait_vps_validation.py",
    "scripts/beta_version.py",
    "version.gradle",
    ".github/actions/standalone-check/action.yml",
    ".github/workflows/standalone-tests.yml",
}
# Scripts outside Gradle modules that only touch a specific subsystem (or APK packaging checks)
# rather than global build/test infrastructure.
TARGETED_SCRIPTS = {
    "scripts/export_plugin_host_stubs.py": {"appstore"},
    "scripts/check_plugin_host_abi.py": {"appstore"},
    "scripts/check_store_compatibility.py": {"appstore"},
    "scripts/dex_references.py": {"appstore"},
    "scripts/check_activation_obfuscation.py": {"licensing", "update"},
    "scripts/check_settings_key_contract.py": {"preference"},
    "scripts/settings_key_contract_expected.txt": {"preference"},
    "scripts/pre-push-check.sh": {"preference"},
}
# Independent subprojects with their own Gradle build and dedicated CI workflows.
STANDALONE_PREFIXES = (
    "tools/sandfly-license-issuer/",
    "tools/report-worker/",
)
RESOURCE_FEATURE_HINTS = {
    "vnspeak": {"appstore"},
    "meridian_launcher": {"appstore"},
    "keyboard_store": {"appstore"},
    "plugin": {"appstore", "commands"},
    "on_device_ai": {"actor.gemini"},
    "offline_translation": {"translation"},
    "translation": {"translation"},
    "dictation": {"dictation"},
    "backup": {"backup"},
    "unified_commands": {"commands"},
    "quick_actions": {"quickactions"},
    "sound_themes": {"soundthemes"},
}


def git(root, *args):
    return subprocess.check_output(["git", *args], cwd=root).decode("utf-8")


def documentation(path):
    return (
        path.startswith(("docs/", "release-notes/", ".github/ISSUE_TEMPLATE/"))
        or path.startswith(STANDALONE_PREFIXES)
        or ("/" not in path and Path(path).suffix.lower() == ".md")
        or path in {"LICENSE", "NOTICE", ".github/PULL_REQUEST_TEMPLATE.md"}
    )


def test_only_change(path):
    return path.startswith("scripts/tests/") or bool(
        re.search(r"/src/(?:test[^/]*|androidTest[^/]*)/", path)
    )


def module_directories(files):
    return {
        str(Path(path).parent)
        for path in files
        if Path(path).name == "build.gradle"
        and "/" in path
        and not path.startswith(STANDALONE_PREFIXES)
    }


def module_names(files):
    names = {directory: ":" + directory.replace("/", ":") for directory in module_directories(files)}
    for name, directory in re.findall(
        r"project\(['\"](:[^'\"]+)['\"]\)\.projectDir\s*=\s*new File\(['\"]([^'\"]+)['\"]\)",
        files.get("settings.gradle", ""),
    ):
        names[directory] = name
    return names


def module_for(path, modules):
    return next(
        (module for module in sorted(modules, key=len, reverse=True)
         if path.startswith(module + "/")),
        None,
    )


def source_info(path, text):
    match = SOURCE.match(path)
    package = PACKAGE.search(text)
    if not match or not package:
        return None
    module, source_set, _ = match.groups()
    return {
        "path": path,
        "module": module,
        "package": package.group(1),
        "class": package.group(1) + "." + Path(path).stem,
        "test_source": source_set.startswith("test"),
        "test": source_set.startswith("test") and bool(re.search(r"@(?:org\.junit\.)?Test\b", text)),
        "tokens": set(IDENTIFIER.findall(text)),
        "symbols": ({Path(path).stem} | set(re.findall(
            r"^\s*(?:(?:public|private|protected|internal|abstract|open|final|data|sealed|enum|annotation|static|inner)\s+)*"
            r"(?:class|interface|object|record)\s+(\w+)", text, re.MULTILINE,
        )) | (
            {
                name for name in re.findall(
                    r"^(?:(?:public|internal|inline|suspend|operator|infix|tailrec)\s+)*fun\s+(?:<[^>]+>\s+)?(?:[\w.]+\.)?(\w+)\s*\(",
                    text, re.MULTILINE,
                )
                if len(name) >= 5 and name not in {"equals", "hashCode", "toString", "invoke", "close", "reset", "clear", "start"}
            } if path.endswith(".kt") else set()
        )),
    }


def feature_for(info):
    if info["module"] != "talkback":
        return None
    package = info["package"]
    for feature in sorted(FEATURES, key=len, reverse=True):
        prefix = FEATURE_ROOT + feature
        if package == prefix or package.startswith(prefix + "."):
            return feature
    return None


def feature_for_class_name(class_name):
    if not class_name.startswith(FEATURE_ROOT):
        return None
    for feature in sorted(FEATURES, key=len, reverse=True):
        prefix = FEATURE_ROOT + feature
        if class_name == prefix or class_name.startswith(prefix + "."):
            return feature
    return None


def dependent_modules(module, modules, files):
    locations = {name: directory for directory, name in module_names(files).items()}
    affected = {module}
    while True:
        added = {
            directory for directory in modules
            if any(
                locations.get(name) in affected
                for name in re.findall(r"project\(['\"](:[^'\"]+)['\"]\)", files.get(directory + "/build.gradle", ""))
            )
        }
        if added <= affected:
            return affected
        affected |= added


def select_for_manifest_change(path, files, previous, sources, tests):
    current_text = files.get(path)
    prev_text = previous.get(path)
    if not current_text or not prev_text:
        return set(), ""
    changed_lines = [
        line[2:]
        for line in difflib.ndiff(prev_text.splitlines(), current_text.splitlines())
        if line.startswith(("+ ", "- "))
    ]
    if not changed_lines:
        return set(), ""
    component_names = set()
    for line in changed_lines:
        for raw_name in MANIFEST_COMPONENT.findall(line):
            component_names.add(raw_name)
    if not component_names:
        return set(), ""
    for line in changed_lines:
        stripped = line.strip()
        if stripped.startswith(("<uses-permission", "<permission", "<application", "<queries")):
            return set(), ""
    groups = set()
    symbols = set()
    for comp in component_names:
        simple = comp.rsplit(".", 1)[-1]
        if simple:
            symbols.add(simple)
        feat = feature_for_class_name(comp)
        if feat:
            groups |= FEATURES[feat]
    matches = {
        test_path for test_path, test in tests.items()
        if feature_for(test) in groups or (test["tokens"] & symbols)
    }
    if not matches:
        return set(), ""
    detail = ", ".join(sorted(symbols))
    return matches, f"{path}: manifest components {detail}"


def select_for_resource_change(path, module, tests):
    stem = Path(path).stem.lower()
    if stem in {"strings", "colors", "dimens", "styles", "bools", "integers", "preferences", "accessibilityservice"}:
        return set(), ""
    hint_groups = set()
    for hint, groups in RESOURCE_FEATURE_HINTS.items():
        if hint in stem:
            hint_groups |= groups
    if hint_groups:
        hint_matches = {
            test_path for test_path, test in tests.items()
            if test["module"] == module and feature_for(test) in hint_groups
        }
        if hint_matches:
            return hint_matches, f"{path}: feature resource tests ({', '.join(sorted(hint_groups))})"
    tokens = {tok for tok in re.split(r"[^a-z0-9]+", stem) if len(tok) >= 4}
    if not tokens:
        return set(), ""
    matches = {
        test_path for test_path, test in tests.items()
        if test["module"] == module and any(
            tok in test["class"].lower() or tok in test["package"].lower()
            for tok in tokens
        )
    }
    if not matches:
        return set(), ""
    return matches, f"{path}: matching resource tests"


def specific_symbols(info):
    stem = Path(info["path"]).stem
    return {stem} | (info["symbols"] - GENERIC_INNER_SYMBOLS)


def plan_tests(changed, files, previous=None, force_all=None, narrow_mode=False, full_main=False):
    previous = previous or {}
    modules = module_directories(files) | module_directories(previous)
    names = module_names(files)
    sources = {
        path: info for path, text in files.items()
        if (info := source_info(path, text)) is not None
    }
    tests = {path: info for path, info in sources.items() if info["test"]}
    prod_sources = {path: info for path, info in sources.items() if not info["test_source"]}
    selected = set()
    whole_modules = set()
    reasons = []
    all_modules = {info["module"] for info in tests.values()}

    def broader_scope(module):
        affected = dependent_modules(module, modules, files)
        return affected if affected & all_modules else all_modules

    relevant = [path for path in changed if not documentation(path)]
    if force_all:
        whole_modules |= all_modules
        reasons.append(force_all)
    if full_main and relevant:
        whole_modules |= all_modules
        reasons.append("Main validation covers all test modules")
    for path in relevant:
        module = module_for(path, modules)
        info = sources.get(path) or source_info(path, previous.get(path, ""))
        if path in TARGETED_SCRIPTS:
            groups = TARGETED_SCRIPTS[path]
            matches = {
                test_path for test_path, test in tests.items()
                if feature_for(test) in groups
            }
            if matches:
                selected |= matches
                reasons.append(path + ": targeted script groups " + ", ".join(sorted(groups)))
            else:
                whole_modules |= all_modules
                reasons.append(path + ": targeted script without matching tests; all test modules")
        elif path in PLANNER_FILES:
            if narrow_mode:
                reasons.append(path + ": beta CI/planner configuration; verified by planner unit tests")
            else:
                whole_modules |= all_modules
                reasons.append(path + ": shared build or CI configuration; all test modules")
        elif module is None:
            whole_modules |= all_modules
            reasons.append(path + ": shared build or CI configuration; all test modules")
        elif info and info["test_source"]:
            if path in tests:
                selected.add(path)
                reasons.append(path + ": changed test class")
            else:
                whole_modules |= broader_scope(module)
                reasons.append(path + ": test helper or removed test; entire module")
        elif info:
            feature = feature_for(info)
            groups = FEATURES[feature] if feature else set()
            symbols = specific_symbols(info)
            stem = Path(info["path"]).stem
            direct_matches = {
                test_path for test_path, test in tests.items()
                if (test["tokens"] & symbols) or stem in Path(test_path).stem
            }
            if narrow_mode and direct_matches:
                selected |= direct_matches
                reasons.append(path + ": directly referencing tests (beta narrow mode)")
                continue
            group_sources = [
                value for value in prod_sources.values()
                if feature_for(value) in groups
            ]
            group_symbols = symbols | set().union(*(specific_symbols(value) for value in group_sources)) if group_sources else symbols
            matches = direct_matches | {
                test_path for test_path, test in tests.items()
                if feature_for(test) in groups or (test["tokens"] & group_symbols)
            }
            if matches:
                selected |= matches
                if groups:
                    reasons.append(path + ": feature groups " + ", ".join(sorted(groups)) + " and referencing tests")
                else:
                    reasons.append(path + ": referencing tests")
            else:
                pkg = info["package"]
                same_pkg_matches = {
                    test_path for test_path, test in tests.items()
                    if module == "talkback"
                    and test["module"] == module
                    and pkg.startswith(FEATURE_ROOT)
                    and (test["package"] == pkg or test["package"].startswith(pkg + "."))
                }
                consumers = [
                    value for value in prod_sources.values()
                    if value["path"] != info["path"] and (value["tokens"] & info["symbols"])
                ]
                consumer_groups = set()
                consumer_symbols = set()
                for consumer in consumers:
                    c_feat = feature_for(consumer)
                    if c_feat:
                        consumer_groups |= FEATURES[c_feat]
                    consumer_symbols |= consumer["symbols"]
                indirect_matches = {
                    test_path for test_path, test in tests.items()
                    if feature_for(test) in consumer_groups or (test["tokens"] & consumer_symbols)
                }
                fallback_matches = same_pkg_matches | indirect_matches
                if fallback_matches:
                    selected |= fallback_matches
                    reasons.append(path + ": package and referencing consumer tests")
                else:
                    whole_modules |= broader_scope(module)
                    reasons.append(path + ": no referencing tests; module and dependents")
        elif Path(path).name == "AndroidManifest.xml":
            matches, reason = select_for_manifest_change(path, files, previous, sources, tests)
            if matches:
                selected |= matches
                reasons.append(reason)
            else:
                whole_modules |= broader_scope(module)
                reasons.append(path + ": manifest change; module and dependents")
        elif "/src/main/res/" in path:
            matches, reason = select_for_resource_change(path, module, tests)
            if matches:
                selected |= matches
                reasons.append(reason)
            else:
                whole_modules |= broader_scope(module)
                reasons.append(path + ": resource or unclassified change; module and dependents")
        else:
            whole_modules |= broader_scope(module)
            reasons.append(path + ": resource or unclassified change; module and dependents")
    whole_modules &= all_modules
    selected |= {path for path, info in tests.items() if info["module"] in whole_modules}
    commands = []
    for module in sorted({tests[path]["module"] for path in selected}):
        classes = sorted({tests[path]["class"] for path in selected if tests[path]["module"] == module})
        unit_task = "testDebugUnitTest" if module == "meridian-spatial" else "testPhoneDebugUnitTest"
        command = ["./gradlew", names[module] + ":" + unit_task, "--console=plain"]
        if module not in whole_modules:
            for name in classes:
                command.extend(["--tests", name])
        commands.append({"module": module, "scope": "module" if module in whole_modules else "classes", "classes": classes, "argv": command})
    planner_only = narrow_mode and bool(relevant) and all(path in PLANNER_FILES for path in relevant)
    if (relevant or force_all) and not commands and not planner_only:
        raise ValueError("Application changes have no runnable test coverage; test discovery must be updated")
    should_shard = any(
        command["module"] == "talkback" and command["scope"] == "module" and len(command["classes"]) >= SHARD_THRESHOLD
        for command in commands
    )
    shards = list(range(1, SHARD_COUNT + 1)) if should_shard else [1]
    return {
        "application": bool(force_all or any(not test_only_change(path) for path in relevant)),
        "validation": bool(commands),
        "planner_tests": (full_main and bool(relevant or force_all)) or bool(set(changed) & SCRIPT_TEST_TRIGGERS) or any(path.startswith("scripts/tests/") for path in changed),
        "changed": sorted(changed),
        "reasons": reasons or ["Documentation or standalone tool only; no application tests, build or release"],
        "commands": commands,
        "shards": shards,
        "test_classes": sum(len(command["classes"]) for command in commands),
        "available_test_classes": len(tests),
    }


def comparison_base(root, event, event_name, ref, published_name=None):
    if event_name == "schedule":
        return None, "Scheduled validation covers all test modules"
    if ref.startswith("refs/tags/v"):
        return None, "Release validation covers all test modules"
    if event_name == "pull_request":
        target = event["pull_request"]["base"]["sha"]
        try:
            return git(root, "merge-base", target, "HEAD").strip(), None
        except subprocess.CalledProcessError:
            return None, "Pull request comparison is unavailable; all test modules"
    published = re.fullmatch(r"Development build \d+ \(([0-9a-f]{7,40})\)", (published_name or "").strip())
    if not published:
        return None, "Published dev metadata is unavailable; all test modules"
    try:
        base = git(root, "rev-parse", published.group(1) + "^{commit}").strip()
        subprocess.run(["git", "merge-base", "--is-ancestor", base, "HEAD"], cwd=root, check=True)
        return base, None
    except subprocess.CalledProcessError:
        return None, "Published dev baseline is unavailable or unrelated; all test modules"


def repository_files(root):
    paths = git(root, "ls-files", "-z").split("\0")
    return {
        path: (root / path).read_text(encoding="utf-8", errors="replace")
        for path in paths if path and (root / path).is_file()
        and (
            SOURCE.match(path)
            or path.endswith("build.gradle")
            or path == "settings.gradle"
            or Path(path).name == "AndroidManifest.xml"
        )
    }


def create_plan(root, event, event_name, ref, published_name=None, narrow_mode=False):
    base, force_all = comparison_base(root, event, event_name, ref, published_name)
    previous = {}
    if base:
        changed = [path for path in git(root, "diff", "--name-only", "--no-renames", "-z", base, "HEAD").split("\0") if path]
        for path in changed:
            if SOURCE.match(path) or Path(path).name == "AndroidManifest.xml":
                try:
                    previous[path] = git(root, "show", base + ":" + path)
                except subprocess.CalledProcessError:
                    pass
        if not changed and event_name == "workflow_dispatch":
            force_all = "Manual validation without a narrower change set; all test modules"
    else:
        changed = [path for path in git(root, "ls-files", "-z").split("\0") if path]
    plan = plan_tests(
        changed, repository_files(root), previous, force_all,
        narrow_mode=narrow_mode, full_main=ref == "refs/heads/main",
    )
    if ref == "refs/heads/main" and (plan["application"] or plan["validation"]):
        if (not plan["validation"] or plan["test_classes"] != plan["available_test_classes"]
                or any(command["scope"] != "module" for command in plan["commands"])):
            raise ValueError("Main validation requires every discovered test module")
    if event_name == "schedule":
        plan["application"] = False
    plan["base"] = base
    plan["head"] = git(root, "rev-parse", "HEAD").strip()
    return plan


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", default="test-plan.json")
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    event_path = os.environ.get("GITHUB_EVENT_PATH")
    event = json.loads(Path(event_path).read_text()) if event_path else {}
    published_path = os.environ.get("MERIDIAN_DEV_RELEASE_NAME_FILE")
    published_name = Path(published_path).read_text() if published_path and Path(published_path).is_file() else None
    ref = os.environ.get("GITHUB_REF", "")
    narrow_mode = os.environ.get("MERIDIAN_BETA_NARROW_TESTS", "").strip() == "1" or ref == "refs/heads/beta"
    plan = create_plan(root, event, os.environ.get("GITHUB_EVENT_NAME", "workflow_dispatch"), ref, published_name, narrow_mode=narrow_mode)
    Path(args.output).write_text(json.dumps(plan, indent=2) + "\n")
    print(json.dumps(plan, indent=2))
    if output := os.environ.get("GITHUB_OUTPUT"):
        with open(output, "a") as handle:
            handle.write("application=" + str(plan["application"]).lower() + "\n")
            handle.write("validation=" + str(plan["validation"]).lower() + "\n")
            handle.write("planner_tests=" + str(plan["planner_tests"]).lower() + "\n")
            handle.write("shards=" + json.dumps(plan["shards"]) + "\n")
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary, "a") as handle:
            handle.write("## Test selection\n\n")
            handle.write(f"Selected {plan['test_classes']} of {plan['available_test_classes']} discovered test classes (shards: {len(plan['shards'])}).\n\n")
            for reason in plan["reasons"]:
                handle.write("- " + reason + "\n")
            for command in plan["commands"]:
                handle.write("\n### " + command["module"] + " (" + command["scope"] + ")\n\n")
                for name in command["classes"]:
                    handle.write("- `" + name + "`\n")


if __name__ == "__main__":
    main()
