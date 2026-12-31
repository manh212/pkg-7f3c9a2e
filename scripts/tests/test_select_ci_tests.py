import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch


SCRIPTS = Path(__file__).resolve().parents[1]


def load_script(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


selector = load_script("select_ci_tests")
runner = load_script("run_ci_tests")
PREFIX = "talkback/src/main/java/com/google/android/accessibility/talkback/"
TEST_PREFIX = "talkback/src/test/java/com/google/android/accessibility/talkback/"


def source(package, name, test=False, references=""):
    body = "@Test fun works() {}" if test else ""
    return f"package com.google.android.accessibility.{package}\nclass {name} {{ {body} }}\n{references}\n"


def fixture():
    return {
        "settings.gradle": "include ':talkback'\ninclude ':utils'\ninclude ':whisper'\n",
        "talkback/build.gradle": "implementation project(':utils')\nimplementation project(':whisper')",
        "utils/build.gradle": "",
        "whisper/build.gradle": "",
        PREFIX + "directtouch/DirectTouchPolicy.kt": source("talkback.directtouch", "DirectTouchPolicy"),
        PREFIX + "directtouch/DirectTouchController.kt": source("talkback.directtouch", "DirectTouchController"),
        TEST_PREFIX + "directtouch/DirectTouchPolicyTest.kt": source("talkback.directtouch", "DirectTouchPolicyTest", True),
        TEST_PREFIX + "directtouch/DirectTouchControllerTest.kt": source("talkback.directtouch", "DirectTouchControllerTest", True),
        TEST_PREFIX + "actor/IntegrationTest.kt": source("talkback.actor", "IntegrationTest", True, "val policy = DirectTouchPolicy()"),
        TEST_PREFIX + "timer/TimerTest.kt": source("talkback.timer", "TimerTest", True),
        TEST_PREFIX + "notifications/NotificationsTest.kt": source("talkback.notifications", "NotificationsTest", True),
        TEST_PREFIX + "update/UpdaterTest.kt": source("talkback.update", "UpdaterTest", True),
        PREFIX + "CoreEngine.kt": source("talkback", "CoreEngine"),
        TEST_PREFIX + "CoreEngineTest.kt": source("talkback", "CoreEngineTest", True, "val engine = CoreEngine()"),
        "utils/src/main/java/com/google/android/accessibility/utils/Shared.java": source("utils", "Shared"),
        TEST_PREFIX + "actor/SharedUsageTest.kt": source("talkback.actor", "SharedUsageTest", True, "val shared = Shared()"),
        "utils/src/test/java/com/google/android/accessibility/utils/UtilityTest.kt": source("utils", "UtilityTest", True),
    }


class SelectionTests(unittest.TestCase):
    def setUp(self):
        self.files = fixture()

    def plan(self, *changed, previous=None):
        return selector.plan_tests(list(changed), self.files, previous)

    def classes(self, plan):
        return {name for command in plan["commands"] for name in command["classes"]}

    def test_standalone_spatial_library_uses_unflavored_debug_task(self):
        self.files["settings.gradle"] += "include ':meridian-spatial'\n"
        self.files["meridian-spatial/build.gradle"] = ""
        path = "meridian-spatial/src/test/java/com/aistudio/mediatool/RegistryTest.kt"
        self.files[path] = "package com.aistudio.mediatool\nclass RegistryTest { @Test fun works() {} }\n"
        commands = {c["module"]: c["argv"] for c in self.plan("settings.gradle")["commands"]}
        self.assertIn(":meridian-spatial:testDebugUnitTest", commands["meridian-spatial"])
        self.assertIn(":talkback:testPhoneDebugUnitTest", commands["talkback"])

    def test_documents_skip_application_validation(self):
        plan = self.plan("README.md", "AGENTS.md", "docs/ux-guidelines.md", "release-notes/1.md")
        self.assertFalse(plan["application"])
        self.assertFalse(plan["validation"])
        self.assertEqual([], plan["commands"])

    def test_markdown_assets_are_not_mistaken_for_documentation(self):
        plan = self.plan("talkback/src/main/assets/prompt.md")
        self.assertTrue(plan["application"])
        self.assertEqual(["talkback"], [command["module"] for command in plan["commands"]])

    def test_feature_selects_group_and_external_referencing_tests(self):
        plan = self.plan(PREFIX + "directtouch/DirectTouchPolicy.kt")
        self.assertEqual(3, plan["test_classes"])
        self.assertTrue(any(name.endswith("IntegrationTest") for name in self.classes(plan)))
        self.assertFalse(any(name.endswith("UpdaterTest") for name in self.classes(plan)))
        self.assertEqual("classes", plan["commands"][0]["scope"])
        self.assertEqual(3, plan["commands"][0]["argv"].count("--tests"))

    def test_changed_tests_are_selected_without_other_features(self):
        plan = self.plan(TEST_PREFIX + "update/UpdaterTest.kt")
        self.assertEqual({"com.google.android.accessibility.talkback.update.UpdaterTest"}, self.classes(plan))
        self.assertTrue(plan["validation"])
        self.assertFalse(plan["application"])

    def test_changed_test_helper_broadens_to_its_module(self):
        path = TEST_PREFIX + "directtouch/FakePreferences.kt"
        self.files[path] = source("talkback.directtouch", "FakePreferences")
        plan = self.plan(path)
        self.assertEqual("module", plan["commands"][0]["scope"])
        self.assertNotIn("--tests", plan["commands"][0]["argv"])
        self.assertTrue(plan["validation"])
        self.assertFalse(plan["application"])

    def test_test_resources_validate_without_building_apk(self):
        plan = self.plan("talkback/src/test/resources/fixtures.json")
        self.assertTrue(plan["validation"])
        self.assertFalse(plan["application"])
        self.assertEqual("module", plan["commands"][0]["scope"])

    def test_android_test_changes_do_not_publish_an_apk(self):
        plan = self.plan("talkback/src/androidTest/java/example/InteractionTest.kt")
        self.assertTrue(plan["validation"])
        self.assertFalse(plan["application"])
        self.assertTrue(plan["commands"])

    def test_planner_unit_tests_do_not_trigger_apk(self):
        plan = self.plan("scripts/tests/test_select_ci_tests.py")
        self.assertTrue(plan["planner_tests"])
        self.assertTrue(plan["validation"])
        self.assertFalse(plan["application"])
        self.assertEqual({"talkback", "utils"}, {command["module"] for command in plan["commands"]})

    def test_test_only_change_with_documentation_still_skips_apk(self):
        plan = self.plan(TEST_PREFIX + "update/UpdaterTest.kt", "docs/ci-testing.md")
        self.assertTrue(plan["validation"])
        self.assertFalse(plan["application"])
        self.assertEqual(1, plan["test_classes"])

    def test_app_and_test_changes_still_build_apk(self):
        plan = self.plan(TEST_PREFIX + "update/UpdaterTest.kt", PREFIX + "directtouch/DirectTouchPolicy.kt")
        self.assertTrue(plan["application"])
        self.assertTrue(plan["validation"])

    def test_shared_preferences_and_feature_resources_use_different_scopes(self):
        self.files[TEST_PREFIX + "commands/CommandsSearchTest.kt"] = source(
            "talkback.commands", "CommandsSearchTest", True
        )
        focused = self.plan("talkback/src/main/res/values/strings_unified_commands.xml")
        self.assertEqual({"com.google.android.accessibility.talkback.commands.CommandsSearchTest"}, self.classes(focused))
        self.assertEqual("classes", focused["commands"][0]["scope"])
        combined = self.plan("talkback/src/main/res/values/strings_unified_commands.xml",
                             "talkback/src/main/res/xml/preferences.xml")
        self.assertEqual("module", combined["commands"][0]["scope"])
        self.assertTrue(self.classes(focused) < self.classes(combined))

    def test_resources_broaden_only_to_the_owning_module(self):
        plan = self.plan("talkback/src/main/res/xml/preferences.xml")
        self.assertEqual(["talkback"], [command["module"] for command in plan["commands"]])
        self.assertEqual("module", plan["commands"][0]["scope"])

    def test_core_source_selects_only_referencing_tests(self):
        plan = self.plan(PREFIX + "CoreEngine.kt")
        self.assertEqual(
            {"com.google.android.accessibility.talkback.CoreEngineTest"}, self.classes(plan))
        self.assertEqual("classes", plan["commands"][0]["scope"])

    def test_shared_utility_changes_select_referencing_tests(self):
        plan = self.plan("utils/src/main/java/com/google/android/accessibility/utils/Shared.java")
        self.assertEqual(
            {"com.google.android.accessibility.talkback.actor.SharedUsageTest"}, self.classes(plan))
        self.assertEqual("classes", plan["commands"][0]["scope"])

    def test_unreferenced_shared_source_broadens_to_dependent_modules(self):
        path = "utils/src/main/java/com/google/android/accessibility/utils/Unreferenced.java"
        self.files[path] = source("utils", "Unreferenced")
        plan = self.plan(path)
        self.assertEqual({"talkback", "utils"}, {command["module"] for command in plan["commands"]})
        self.assertTrue(all(command["scope"] == "module" for command in plan["commands"]))

    def test_native_changes_include_app_consumers(self):
        plan = self.plan("whisper/src/main/cpp/whisper_jni.cpp")
        self.assertEqual(["talkback"], [command["module"] for command in plan["commands"]])

    def test_shared_build_and_ci_changes_cover_all_modules(self):
        for path in ["shared.gradle", ".github/workflows/build.yml", "scripts/select_ci_tests.py"]:
            with self.subTest(path=path):
                plan = self.plan(path)
                self.assertEqual({"talkback", "utils"}, {command["module"] for command in plan["commands"]})

    def test_unknown_feature_broadens_to_module(self):
        path = PREFIX + "newfeature/NewFeature.kt"
        self.files[path] = source("talkback.newfeature", "NewFeature")
        plan = self.plan(path)
        self.assertEqual("module", plan["commands"][0]["scope"])

    def test_known_feature_without_tests_broadens_to_module(self):
        path = PREFIX + "backup/NewBackup.kt"
        self.files[path] = source("talkback.backup", "NewBackup")
        plan = self.plan(path)
        self.assertEqual("module", plan["commands"][0]["scope"])

    def test_deleted_source_uses_previous_package_and_symbols(self):
        path = PREFIX + "directtouch/DeletedPolicy.kt"
        old = source("talkback.directtouch", "DeletedPolicy")
        self.files[TEST_PREFIX + "actor/OldPolicyTest.kt"] = source("talkback.actor", "OldPolicyTest", True, "DeletedPolicy")
        plan = self.plan(path, previous={path: old})
        self.assertEqual(4, plan["test_classes"])

    def test_related_timer_and_notification_groups_run_together(self):
        path = PREFIX + "timer/Timer.kt"
        self.files[path] = source("talkback.timer", "Timer")
        plan = self.plan(path)
        self.assertEqual(2, plan["test_classes"])

    def test_multiple_changes_union_the_required_tests(self):
        plan = self.plan(PREFIX + "directtouch/DirectTouchPolicy.kt", TEST_PREFIX + "update/UpdaterTest.kt", "README.md")
        self.assertEqual(4, plan["test_classes"])

    def test_missing_baseline_and_release_validation_cannot_select_nothing(self):
        plan = selector.plan_tests([], self.files, force_all="Baseline unavailable")
        self.assertTrue(plan["application"])
        self.assertEqual(plan["available_test_classes"], plan["test_classes"])

    def test_no_discovered_tests_fails_instead_of_false_green(self):
        with self.assertRaises(ValueError):
            selector.plan_tests(["build.gradle"], {"talkback/build.gradle": ""})

    def test_module_without_known_consumers_falls_back_to_all_tests(self):
        self.files["unmapped/build.gradle"] = ""
        plan = self.plan("unmapped/src/main/cpp/new.cpp")
        self.assertEqual({"talkback", "utils"}, {command["module"] for command in plan["commands"]})

    def test_unknown_module_in_a_mixed_change_still_broadens(self):
        self.files["unmapped/build.gradle"] = ""
        plan = self.plan("unmapped/src/main/cpp/new.cpp", PREFIX + "directtouch/DirectTouchPolicy.kt")
        self.assertEqual({"talkback", "utils"}, {command["module"] for command in plan["commands"]})

    def test_custom_module_locations_follow_dependency_names(self):
        self.files["settings.gradle"] += "project(':materialflags').projectDir = new File('material/flags')"
        self.files["material/flags/build.gradle"] = ""
        self.files["talkback/build.gradle"] += "\nimplementation project(':materialflags')"
        plan = self.plan("material/flags/src/main/res/values/strings.xml")
        self.assertEqual(["talkback"], [command["module"] for command in plan["commands"]])
        self.files["material/flags/src/test/java/example/FlagTest.kt"] = source("flags", "FlagTest", True)
        plan = self.plan("material/flags/src/main/res/values/strings.xml")
        command = next(item for item in plan["commands"] if item["module"] == "material/flags")
        self.assertIn(":materialflags:testPhoneDebugUnitTest", command["argv"])



    def test_manifest_component_change_selects_only_component_feature_tests(self):
        manifest = "talkback/src/main/AndroidManifest.xml"
        self.files[PREFIX + "appstore/PluginAppActivity.kt"] = source("talkback.appstore", "PluginAppActivity")
        self.files[TEST_PREFIX + "appstore/KeyboardCatalogTest.kt"] = source("talkback.appstore", "KeyboardCatalogTest", True)
        old_xml = '<manifest>\n<application>\n<activity android:name="com.google.android.accessibility.talkback.appstore.PluginAppActivity" />\n</application>\n</manifest>'
        new_xml = '<manifest>\n<application>\n<activity android:name="com.google.android.accessibility.talkback.appstore.PluginAppActivity" android:process=":plugin_app" />\n</application>\n</manifest>'
        self.files[manifest] = new_xml
        plan = self.plan(manifest, previous={manifest: old_xml})
        self.assertEqual("classes", plan["commands"][0]["scope"])
        self.assertEqual({"com.google.android.accessibility.talkback.appstore.KeyboardCatalogTest"}, self.classes(plan))

    def test_ungrouped_source_selects_one_hop_consumer_tests(self):
        helper = PREFIX + "helperpkg/CustomHelper.kt"
        consumer = PREFIX + "update/HelperUser.kt"
        self.files[helper] = source("talkback.helperpkg", "CustomHelper")
        self.files[consumer] = source("talkback.update", "HelperUser", False, "val h = CustomHelper()")
        plan = self.plan(helper)
        self.assertEqual("classes", plan["commands"][0]["scope"])
        self.assertEqual({"com.google.android.accessibility.talkback.update.UpdaterTest"}, self.classes(plan))

    def test_generic_inner_class_names_do_not_pull_unrelated_tests(self):
        self.files[PREFIX + "directtouch/DirectTouchPolicy.kt"] = (
            "package com.google.android.accessibility.talkback.directtouch\n"
            "class DirectTouchPolicy { class State {} }\n"
        )
        self.files[TEST_PREFIX + "update/UpdaterTest.kt"] = source(
            "talkback.update", "UpdaterTest", True, "val s = State()"
        )
        plan = self.plan(PREFIX + "directtouch/DirectTouchPolicy.kt")
        self.assertFalse(any(name.endswith("UpdaterTest") for name in self.classes(plan)))

    def test_beta_narrow_mode_selects_only_direct_referencing_tests(self):
        plan = selector.plan_tests(
            [PREFIX + "directtouch/DirectTouchPolicy.kt", "scripts/select_ci_tests.py"],
            self.files,
            narrow_mode=True,
        )
        self.assertEqual(
            {
                "com.google.android.accessibility.talkback.directtouch.DirectTouchPolicyTest",
                "com.google.android.accessibility.talkback.actor.IntegrationTest",
            },
            self.classes(plan),
        )
        self.assertTrue(plan["planner_tests"])
        self.assertEqual("classes", plan["commands"][0]["scope"])

    def test_appstore_and_commands_features_are_targeted(self):
        self.files[PREFIX + "appstore/PluginManager.kt"] = source("talkback.appstore", "PluginManager")
        self.files[TEST_PREFIX + "appstore/KeyboardCatalogTest.kt"] = source("talkback.appstore", "KeyboardCatalogTest", True)
        self.files[TEST_PREFIX + "commands/PluginCommandsTest.kt"] = source("talkback.commands", "PluginCommandsTest", True)
        plan = self.plan(PREFIX + "appstore/PluginManager.kt")
        self.assertEqual("classes", plan["commands"][0]["scope"])
        self.assertEqual(
            {
                "com.google.android.accessibility.talkback.appstore.KeyboardCatalogTest",
                "com.google.android.accessibility.talkback.commands.PluginCommandsTest",
            },
            self.classes(plan),
        )


class BaselineTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.git("init", "--initial-branch=main")
        self.git("config", "user.name", "CI test")
        self.git("config", "user.email", "ci@example.invalid")
        for path, text in fixture().items():
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text)
        self.commit("Baseline")
        self.base = self.git("rev-parse", "HEAD").strip()
        self.git("tag", "dev")
        self.published_name = "Development build 1 (" + self.base + ")"

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, text=True)

    def commit(self, message):
        self.git("add", ".")
        self.git("commit", "-m", message)

    def test_push_includes_unpublished_changes_before_latest_commit(self):
        path = PREFIX + "directtouch/DirectTouchPolicy.kt"
        target = self.root / path
        target.write_text(target.read_text() + "\nval updated = true\n")
        self.commit("Unpublished code change")
        (self.root / "README.md").write_text("Documentation after that change")
        self.commit("Documentation")
        plan = selector.create_plan(self.root, {}, "push", "refs/heads/main", self.published_name)
        self.assertEqual(self.base, plan["base"])
        self.assertTrue(plan["application"])
        self.assertTrue(plan["validation"])
        self.assertIn(path, plan["changed"])
        self.assertEqual(plan["available_test_classes"], plan["test_classes"])
        self.assertTrue(all(command["scope"] == "module" for command in plan["commands"]))
        self.assertTrue(plan["planner_tests"])

    def test_beta_test_fix_keeps_unpublished_application_in_scope(self):
        source = PREFIX + "directtouch/DirectTouchPolicy.kt"
        test = TEST_PREFIX + "update/UpdaterTest.kt"
        for path in (source, test):
            target = self.root / path
            target.write_text(target.read_text() + "\nval updated = true\n")
            self.commit(path)
        plan = selector.create_plan(self.root, {}, "push", "refs/heads/beta", self.published_name, narrow_mode=True)
        self.assertEqual(self.base, plan["base"])
        self.assertEqual({source, test}, set(plan["changed"]))
        self.assertTrue(plan["application"])
        self.assertTrue(plan["validation"])

    def test_documents_after_published_baseline_skip_build(self):
        (self.root / "README.md").write_text("Documentation")
        self.commit("Documentation")
        self.assertFalse(selector.create_plan(self.root, {}, "push", "refs/heads/main", self.published_name)["application"])

    def test_test_only_commit_requires_validation_but_no_apk(self):
        path = TEST_PREFIX + "update/UpdaterTest.kt"
        target = self.root / path
        target.write_text(target.read_text() + "\nval testChanged = true\n")
        self.commit("Update test")
        plan = selector.create_plan(self.root, {}, "push", "refs/heads/main", self.published_name)
        self.assertFalse(plan["application"])
        self.assertTrue(plan["validation"])
        self.assertEqual(plan["available_test_classes"], plan["test_classes"])
        self.assertTrue(plan["planner_tests"])

    def test_missing_release_metadata_broadens_coverage(self):
        plan = selector.create_plan(self.root, {}, "push", "refs/heads/main")
        self.assertTrue(all(command["scope"] == "module" for command in plan["commands"]))

    def test_pull_request_uses_merge_base(self):
        event = {"pull_request": {"base": {"sha": self.base}}}
        base, reason = selector.comparison_base(self.root, event, "pull_request", "refs/pull/1/merge", self.published_name)
        self.assertEqual(self.base, base)
        self.assertIsNone(reason)

    def test_scheduled_run_covers_all_modules(self):
        base, reason = selector.comparison_base(self.root, {}, "schedule", "refs/heads/main", self.published_name)
        self.assertIsNone(base)
        self.assertIn("Scheduled", reason)
        plan = selector.create_plan(self.root, {}, "schedule", "refs/heads/main", self.published_name)
        self.assertTrue(plan["validation"])
        self.assertTrue(plan["planner_tests"])
        self.assertEqual(plan["available_test_classes"], plan["test_classes"])
        self.assertFalse(plan["application"])

    def test_stable_tag_covers_all_modules(self):
        base, reason = selector.comparison_base(self.root, {}, "push", "refs/tags/v1.2", self.published_name)
        self.assertIsNone(base)
        self.assertIn("Release", reason)

    def test_moved_tag_does_not_hide_unpublished_changes(self):
        path = PREFIX + "directtouch/DirectTouchPolicy.kt"
        target = self.root / path
        target.write_text(target.read_text() + "\nval updated = true\n")
        self.commit("Code built but publication failed")
        self.git("tag", "-f", "dev")
        plan = selector.create_plan(self.root, {}, "push", "refs/heads/main", self.published_name)
        self.assertEqual(self.base, plan["base"])
        self.assertIn(path, plan["changed"])

    def test_renamed_sources_preserve_old_and_new_paths(self):
        old = PREFIX + "directtouch/DirectTouchPolicy.kt"
        new = PREFIX + "directtouch/RenamedPolicy.kt"
        self.git("mv", old, new)
        self.commit("Rename policy")
        plan = selector.create_plan(self.root, {}, "push", "refs/heads/main", self.published_name)
        self.assertIn(old, plan["changed"])
        self.assertIn(new, plan["changed"])


class RunnerTests(unittest.TestCase):
    def test_rejects_empty_application_plan(self):
        with patch.object(runner.subprocess, "check_output", return_value="abc\n"):
            with self.assertRaises(ValueError):
                runner.run_plan({"head": "abc", "application": True, "commands": []}, Path("."))

    def test_stops_at_first_failed_gradle_command(self):
        plan = {"head": "abc", "application": True, "commands": [
            {"module": "talkback", "scope": "classes", "argv": ["./gradlew", ":talkback:testPhoneDebugUnitTest", "--tests", "example.Test"]},
            {"module": "utils", "scope": "module", "argv": ["./gradlew", ":utils:testPhoneDebugUnitTest"]},
        ]}
        with patch.object(runner.subprocess, "check_output", return_value="abc\n"), patch.object(
            runner.subprocess, "run", side_effect=subprocess.CalledProcessError(1, "gradle")
        ) as execute:
            with self.assertRaises(subprocess.CalledProcessError):
                runner.run_plan(plan, Path("."))
            self.assertEqual(1, execute.call_count)
            self.assertTrue(execute.call_args.kwargs["check"])

    def test_rejects_plan_from_other_commit(self):
        with patch.object(runner.subprocess, "check_output", return_value="other\n"), patch.object(runner.subprocess, "run") as execute:
            with self.assertRaises(ValueError):
                runner.run_plan({"head": "old", "application": True, "commands": []}, Path("."))
            execute.assert_not_called()


class RepositorySelectionTests(unittest.TestCase):
    def test_existing_direct_touch_feature_does_not_select_the_entire_repository(self):
        files = selector.repository_files(SCRIPTS.parent)
        plan = selector.plan_tests([PREFIX + "directtouch/DirectTouchPolicy.kt"], files)
        self.assertGreater(plan["test_classes"], 0)
        self.assertLess(plan["test_classes"], plan["available_test_classes"])
        self.assertTrue(any(name.endswith("DirectTouchPolicyTest") for item in plan["commands"] for name in item["classes"]))
        print(f"Direct touch example: {plan['test_classes']} / {plan['available_test_classes']} test classes", flush=True)



class OptimizationAndShardingTests(unittest.TestCase):
    def setUp(self):
        self.files = fixture()
        self.files[TEST_PREFIX + "appstore/KeyboardCatalogTest.kt"] = source("talkback.appstore", "KeyboardCatalogTest", True)
        self.files[TEST_PREFIX + "licensing/LicensePolicyTest.kt"] = source("talkback.licensing", "LicensePolicyTest", True)

    def test_targeted_packaging_scripts_do_not_trigger_all_modules(self):
        plan = selector.plan_tests(["scripts/export_plugin_host_stubs.py"], self.files)
        self.assertTrue(plan["application"])
        self.assertEqual(["talkback"], [c["module"] for c in plan["commands"]])
        self.assertEqual("classes", plan["commands"][0]["scope"])
        self.assertEqual(
            {"com.google.android.accessibility.talkback.appstore.KeyboardCatalogTest"},
            set(plan["commands"][0]["classes"]),
        )
        self.assertEqual([1], plan["shards"])

    def test_standalone_license_issuer_tool_skips_meridian_tests_and_apk(self):
        plan = selector.plan_tests(
            ["tools/sandfly-license-issuer/app/src/main/java/com/sandfly/offlinelicenser/StoreManagerPanel.java"],
            self.files,
        )
        self.assertFalse(plan["application"])
        self.assertFalse(plan["validation"])
        self.assertEqual([], plan["commands"])

    def test_feature_resource_hint_matches_appstore_without_whole_module(self):
        plan = selector.plan_tests(["talkback/src/main/res/values/vnspeak_strings.xml"], self.files)
        self.assertEqual(["talkback"], [c["module"] for c in plan["commands"]])
        self.assertEqual("classes", plan["commands"][0]["scope"])
        self.assertEqual(
            {"com.google.android.accessibility.talkback.appstore.KeyboardCatalogTest"},
            set(plan["commands"][0]["classes"]),
        )

    def test_runner_combines_multiple_modules_into_single_gradle_invocation(self):
        commands = [
            {
                "module": "talkback",
                "scope": "module",
                "classes": ["a.T1", "a.T2"],
                "argv": ["./gradlew", ":talkback:testPhoneDebugUnitTest", "--console=plain"],
            },
            {
                "module": "utils",
                "scope": "module",
                "classes": ["u.U1"],
                "argv": ["./gradlew", ":utils:testPhoneDebugUnitTest", "--console=plain"],
            },
        ]
        invocations = runner.build_gradle_invocations(commands, shard_index=1, shard_total=1)
        self.assertEqual(
            [["./gradlew", ":talkback:testPhoneDebugUnitTest", ":utils:testPhoneDebugUnitTest", "--console=plain"]],
            invocations,
        )

    def test_runner_shards_full_talkback_module_evenly_and_runs_utils_once(self):
        classes = [f"com.example.Test{i}" for i in range(10)]
        commands = [
            {
                "module": "talkback",
                "scope": "module",
                "classes": classes,
                "argv": ["./gradlew", ":talkback:testPhoneDebugUnitTest", "--console=plain"],
            },
            {
                "module": "utils",
                "scope": "module",
                "classes": ["u.U1"],
                "argv": ["./gradlew", ":utils:testPhoneDebugUnitTest", "--console=plain"],
            },
        ]
        s1 = runner.build_gradle_invocations(commands, shard_index=1, shard_total=2)[0]
        s2 = runner.build_gradle_invocations(commands, shard_index=2, shard_total=2)[0]
        self.assertNotIn(":utils:testPhoneDebugUnitTest", s1)
        self.assertIn(":utils:testPhoneDebugUnitTest", s2)
        s1_tests = {s1[i + 1] for i in range(len(s1)) if s1[i] == "--tests"}
        s2_tests = {s2[i + 1] for i in range(len(s2)) if s2[i] == "--tests"}
        self.assertEqual(set(), s1_tests & s2_tests)
        self.assertEqual(set(classes), s1_tests | s2_tests)


class RobolectricDownloadRetryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.argv = ["./gradlew", ":talkback:testPhoneDebugUnitTest", "--console=plain"]
        self.reports = self.root / "talkback/build/test-results/testPhoneDebugUnitTest"
        self.reports.mkdir(parents=True)
        self.rate_limit = (
            "Failed to fetch maven artifact org.robolectric:android-all-instrumented:13-robolectric-9030017-i7\n"
            "Caused by: java.io.IOException: Server returned HTTP response code: 429"
        )

    def write_report(self, name, failure):
        (self.reports / ("TEST-" + name + ".xml")).write_text(
            "<testsuite><testcase><failure>" + failure + "</failure></testcase></testsuite>",
            encoding="utf-8",
        )

    def test_only_current_robolectric_download_rate_limit_is_retryable(self):
        self.write_report("Assistant", self.rate_limit)
        self.assertTrue(runner.robolectric_download_rate_limited(self.root, self.argv, 0))

    def test_mixed_assertion_failure_is_not_retryable(self):
        self.write_report("Assistant", self.rate_limit)
        self.write_report("ActualRegression", "java.lang.AssertionError: expected media")
        self.assertFalse(runner.robolectric_download_rate_limited(self.root, self.argv, 0))

    def test_no_reports_and_stale_reports_are_not_retryable(self):
        self.assertFalse(runner.robolectric_download_rate_limited(self.root, self.argv, 0))
        self.write_report("Assistant", self.rate_limit)
        self.assertFalse(
            runner.robolectric_download_rate_limited(self.root, self.argv, 2**63 - 1)
        )

    def test_unrelated_download_failure_is_not_retryable(self):
        self.write_report("Other", "Server returned HTTP response code: 429")
        self.assertFalse(runner.robolectric_download_rate_limited(self.root, self.argv, 0))

    def test_successful_retry_returns_normally(self):
        plan = {
            "head": "abc",
            "application": True,
            "commands": [{"module": "talkback", "argv": self.argv}],
        }
        failure = subprocess.CalledProcessError(1, self.argv)
        with patch.object(runner.subprocess, "check_output", return_value="abc\n"), patch.object(
            runner.subprocess, "run", side_effect=[failure, None]
        ) as execute, patch.object(
            runner, "robolectric_download_rate_limited", return_value=True
        ), patch.object(runner.time, "sleep"):
            runner.run_plan(plan, self.root)
        self.assertEqual(2, execute.call_count)

    def test_retry_is_bounded_and_failure_propagates(self):
        plan = {
            "head": "abc",
            "application": True,
            "commands": [{"module": "talkback", "argv": self.argv}],
        }
        failure = subprocess.CalledProcessError(1, self.argv)
        with patch.object(runner.subprocess, "check_output", return_value="abc\n"), patch.object(
            runner.subprocess, "run", side_effect=[failure, failure]
        ) as execute, patch.object(
            runner, "robolectric_download_rate_limited", return_value=True
        ), patch.object(runner.time, "sleep") as pause:
            with self.assertRaises(subprocess.CalledProcessError):
                runner.run_plan(plan, self.root)
        self.assertEqual(2, execute.call_count)
        pause.assert_called_once_with(60)


if __name__ == "__main__":
    unittest.main()


class ExtendedSelectorCoverageTests(unittest.TestCase):
    def test_script_source_change_enables_planner_tests_without_full_module(self):
        files = {
            "settings.gradle": "include ':talkback'",
            "talkback/build.gradle": "",
            "talkback/src/test/java/com/google/android/accessibility/talkback/appstore/PluginTaskRouterTest.kt":
                "package com.google.android.accessibility.talkback.appstore\nimport org.junit.Test\nclass PluginTaskRouterTest { @Test fun ok() {} }",
            "talkback/src/test/java/com/google/android/accessibility/talkback/timer/AlarmFormTest.kt":
                "package com.google.android.accessibility.talkback.timer\nimport org.junit.Test\nclass AlarmFormTest { @Test fun ok() {} }",
        }
        plan = selector.plan_tests(["scripts/dex_references.py"], files)
        self.assertTrue(plan["planner_tests"])
        self.assertEqual(plan["commands"][0]["scope"], "classes")
        self.assertEqual(
            plan["commands"][0]["classes"],
            ["com.google.android.accessibility.talkback.appstore.PluginTaskRouterTest"],
        )

    def test_report_worker_skip_android_build(self):
        files = {
            "settings.gradle": "include ':talkback'",
            "talkback/build.gradle": "",
            "talkback/src/test/java/com/google/android/accessibility/talkback/timer/AlarmFormTest.kt":
                "package com.google.android.accessibility.talkback.timer\nimport org.junit.Test\nclass AlarmFormTest { @Test fun ok() {} }",
        }
        for path in ("tools/report-worker/src/report.js",):
            plan = selector.plan_tests([path], files)
            self.assertFalse(plan["application"])
            self.assertFalse(plan["validation"])
            self.assertEqual(plan["commands"], [])

    def test_kotlin_top_level_function_matches_referencing_test(self):
        files = {
            "settings.gradle": "include ':utils'",
            "utils/build.gradle": "",
            "utils/src/main/java/com/google/android/accessibility/utils/SpeechHelpers.kt":
                "package com.google.android.accessibility.utils\nfun formatSpeechWindow(ms: Long): String = ms.toString()",
            "utils/src/test/java/com/google/android/accessibility/utils/WindowFormatTest.kt":
                "package com.google.android.accessibility.utils\nimport org.junit.Test\nclass WindowFormatTest { @Test fun ok() { formatSpeechWindow(10) } }",
            "utils/src/test/java/com/google/android/accessibility/utils/OtherTest.kt":
                "package com.google.android.accessibility.utils\nimport org.junit.Test\nclass OtherTest { @Test fun ok() {} }",
        }
        plan = selector.plan_tests(
            ["utils/src/main/java/com/google/android/accessibility/utils/SpeechHelpers.kt"],
            files,
        )
        self.assertEqual(plan["commands"][0]["scope"], "classes")
        self.assertEqual(
            plan["commands"][0]["classes"],
            ["com.google.android.accessibility.utils.WindowFormatTest"],
        )

    def test_newly_registered_feature_packages_are_targeted(self):
        files = {
            "settings.gradle": "include ':talkback'",
            "talkback/build.gradle": "",
            "talkback/src/main/java/com/google/android/accessibility/talkback/assistantvoice/VoiceEngine.kt":
                "package com.google.android.accessibility.talkback.assistantvoice\nclass VoiceEngine",
            "talkback/src/test/java/com/google/android/accessibility/talkback/assistantvoice/VoiceEngineTest.kt":
                "package com.google.android.accessibility.talkback.assistantvoice\nimport org.junit.Test\nclass VoiceEngineTest { @Test fun ok() {} }",
            "talkback/src/test/java/com/google/android/accessibility/talkback/timer/AlarmFormTest.kt":
                "package com.google.android.accessibility.talkback.timer\nimport org.junit.Test\nclass AlarmFormTest { @Test fun ok() {} }",
        }
        plan = selector.plan_tests(
            ["talkback/src/main/java/com/google/android/accessibility/talkback/assistantvoice/VoiceEngine.kt"],
            files,
        )
        self.assertEqual(plan["commands"][0]["scope"], "classes")
        self.assertEqual(
            plan["commands"][0]["classes"],
            ["com.google.android.accessibility.talkback.assistantvoice.VoiceEngineTest"],
        )
