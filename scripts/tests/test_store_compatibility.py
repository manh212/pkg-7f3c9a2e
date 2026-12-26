import sys
import json
import struct
import tempfile
import zipfile
from pathlib import Path
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_store_compatibility as check


HOST = "Lcom/google/android/accessibility/utils/output/FailoverTextToSpeech;"
CLIENT = "Lcom/example/Client;"
OBJECT = "Ljava/lang/Object;"
EMPTY = ({}, set(), set())
SIGNATURE = "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"
CALL = (HOST, "profileSpeechStream", SIGNATURE)


def tiny_dex(owner, method, declare_method):
    def leb(value):
        out = bytearray()
        while value >= 128:
            out.append((value & 127) | 128)
            value >>= 7
        return bytes(out) + bytes([value])
    types = sorted({HOST, CLIENT, OBJECT, "V"})
    strings = sorted(set(types) | {method, "caller"})
    string_offset = 112
    type_offset = string_offset + len(strings) * 4
    proto_offset = type_offset + len(types) * 4
    method_offset = proto_offset + 12
    method_count = 1 if declare_method else 2
    class_offset = method_offset + 8 * method_count
    data_offset = class_offset + 32
    data, offsets = bytearray(), []
    for value in strings:
        offsets.append(data_offset + len(data))
        data.extend(leb(len(value)) + value.encode() + b"\0")
    code_offset = 0
    if not declare_method:
        while (data_offset + len(data)) % 4:
            data.append(0)
        code_offset = data_offset + len(data)
        data.extend(struct.pack("<HHHHIIHHHH", 0, 0, 0, 0, 0, 4, 0x71, 1, 0, 0xe))
    class_data = data_offset + len(data)
    data.extend(bytes([0, 0, 1, 0, 0]) + leb(0x109 if declare_method else 9) + leb(code_offset))
    output = bytearray(data_offset) + data
    output[:8] = b"dex\n035\0"
    struct.pack_into("<III", output, 32, len(output), 112, 0x12345678)
    struct.pack_into("<IIIIIIIIIIII", output, 56,
                     len(strings), string_offset, len(types), type_offset, 1, proto_offset,
                     0, 0, method_count, method_offset, 1, class_offset)
    for index, offset in enumerate(offsets):
        struct.pack_into("<I", output, string_offset + index * 4, offset)
    for index, value in enumerate(types):
        struct.pack_into("<I", output, type_offset + index * 4, strings.index(value))
    struct.pack_into("<III", output, proto_offset, strings.index("V"), types.index("V"), 0)
    if declare_method:
        struct.pack_into("<HHI", output, method_offset, types.index(HOST), 0, strings.index(method))
    else:
        struct.pack_into("<HHI", output, method_offset, types.index(CLIENT), 0, strings.index("caller"))
        struct.pack_into("<HHI", output, method_offset + 8, types.index(HOST), 0, strings.index(method))
    struct.pack_into("<IIIIIIII", output, class_offset, types.index(owner), 1,
                     types.index(OBJECT), 0, 0xFFFFFFFF, 0, class_data, 0)
    return bytes(output)


class StoreCompatibilityTests(unittest.TestCase):
    def host(self, methods=(), fields=(), classes=None):
        return (classes or {HOST: (OBJECT, [])}, set(fields), set(methods))

    def missing(self, host, methods=(), fields=(), types=(), plugin=EMPTY, platform=EMPTY):
        return check.missing_references(host, platform, plugin, (set(types), set(fields), set(methods)))

    def test_keyboard_calls_are_checked_even_outside_the_published_allowlist(self):
        self.assertEqual([], self.missing(self.host(methods=[CALL]), methods=[CALL]))
        renamed = (HOST, "e2", SIGNATURE)
        failures = self.missing(self.host(methods=[renamed]), methods=[CALL])
        self.assertEqual([f"method {HOST}->profileSpeechStream{SIGNATURE}"], failures)

    def test_deleted_class_and_deleted_method_both_fail(self):
        self.assertTrue(any(item.startswith("class ") for item in self.missing(EMPTY, methods=[CALL])))
        self.assertTrue(any(item.startswith("method ") for item in self.missing(self.host(), methods=[CALL])))

    def test_same_name_with_changed_parameters_or_return_type_fails(self):
        wrong_parameters = (HOST, CALL[1], "()Ljava/lang/String;")
        wrong_return = (HOST, CALL[1], SIGNATURE.rsplit(")", 1)[0] + ")I")
        for incompatible in (wrong_parameters, wrong_return):
            with self.subTest(incompatible=incompatible):
                self.assertTrue(self.missing(self.host(methods=[incompatible]), methods=[CALL]))

    def test_inherited_method_and_interface_default_are_resolved(self):
        child = "Lcom/example/Child;"
        interface = "Lcom/example/Contract;"
        classes = {HOST: (OBJECT, []), interface: (OBJECT, [])}
        plugin = ({child: (HOST, [interface])}, set(), set())
        methods = [CALL, (interface, "ready", "()Z")]
        refs = [(child, CALL[1], CALL[2]), (child, "ready", "()Z")]
        self.assertEqual([], self.missing(self.host(methods, classes=classes), methods=refs,
                                         plugin=plugin, platform=({OBJECT: (None, [])}, set(), set())))
        self.assertTrue(self.missing(self.host(classes=classes), methods=refs, plugin=plugin))

    def test_constructor_cannot_be_inherited(self):
        child = "Lcom/example/Child;"
        plugin = ({child: (HOST, [])}, set(), set())
        failures = self.missing(self.host(methods=[(HOST, "<init>", "()V")]),
                                methods=[(child, "<init>", "()V")], plugin=plugin)
        self.assertTrue(any("<init>" in item for item in failures))

    def test_removed_field_or_changed_field_type_fails(self):
        field = (HOST, "STREAM_VALUES", "Ljava/util/Set;")
        self.assertEqual([], self.missing(self.host(fields=[field]), fields=[field]))
        self.assertTrue(self.missing(self.host(fields=[(HOST, field[1], "I")]), fields=[field]))

    def test_plugin_dex_and_framework_members_are_distinguished_from_host_members(self):
        plugin = ({CLIENT: (OBJECT, [])}, set(), {(CLIENT, "local", "()V")})
        platform = ({OBJECT: (None, [])}, set(), {(OBJECT, "toString", "()Ljava/lang/String;")})
        self.assertEqual([], self.missing(EMPTY,
          methods=[(CLIENT, "local", "()V"), (CLIENT, "toString", "()Ljava/lang/String;")],
          plugin=plugin, platform=platform))

    def test_bundled_duplicate_cannot_hide_a_missing_parent_first_host_method(self):
        plugin = ({HOST: (OBJECT, [])}, set(), {CALL})
        self.assertTrue(self.missing(self.host(), methods=[CALL], plugin=plugin))

    def test_missing_host_array_element_is_checked(self):
        self.assertTrue(self.missing(EMPTY, types=["[" + HOST]))

    def test_shadowed_subtitle_buffer_cannot_be_used_as_a_repackaged_decoder_buffer(self):
        subtitle = "Landroidx/media3/extractor/text/SubtitleOutputBuffer;"
        base = "Lcom/apk/radio/internal/p6;"
        time = (base, "timeUs", "J")
        host = ({subtitle: (OBJECT, [])}, set(), set())
        plugin = ({CLIENT: (OBJECT, []), subtitle: (base, []), base: (OBJECT, [])}, {time}, set())
        platform = ({OBJECT: (None, [])}, set(), set())
        call = (CLIENT, "getBuffer", "()" + subtitle)
        refs = (set(), {time}, {call}, {CLIENT: (set(), {time}, {call})})
        normal = check.loader_prefixes("other_app")
        failures = check.missing_references(host, platform, plugin, refs, *normal, contract=set(), roots={CLIENT})
        self.assertEqual([f"shadowed class {subtitle} loses plugin superclass {base} used by {CLIENT}"], failures)
        radio = check.loader_prefixes("meridian_radio")
        self.assertEqual([], check.missing_references(host, platform, plugin, refs, *radio,
                                                      contract=set(), roots={CLIENT}))
        self.assertEqual([], check.missing_references(host, platform, plugin, refs, *normal,
                                                      contract=set(), roots={base}))

    def test_unrelated_bundled_base_or_same_hierarchy_is_not_a_conflict(self):
        shared = "Lcom/example/Shared;"
        private = "Lcom/example/internal/Base;"
        host = ({shared: (OBJECT, [])}, set(), set())
        plugin = ({CLIENT: (OBJECT, []), shared: (OBJECT, []), private: (OBJECT, [])}, set(), set())
        refs = (set(), set(), set(), {CLIENT: ({shared}, {(private, "value", "I")}, set())})
        self.assertEqual([], check.missing_references(host, EMPTY, plugin, refs, contract=set()))

    def test_isolated_sdk_uses_its_bundled_class_before_the_host_copy(self):
        owner = "Lcom/google/mlkit/Api;"
        member = (owner, "newVersion", "()V")
        host = ({owner: (None, [])}, set(), set())
        plugin = ({owner: (None, [])}, set(), {member})
        refs = (set(), set(), {member})
        self.assertTrue(check.missing_references(host, EMPTY, plugin, refs))
        self.assertEqual([], check.missing_references(host, EMPTY, plugin, refs,
                                                      child_first=("Lcom/google/mlkit/",)))

    def test_bundled_library_method_is_checked_against_child_first_copy(self):
        libraries = (
            ("Lkotlinx/coroutines/channels/SendChannel;", "Lkotlinx/coroutines/"),
            ("Lcom/google/protobuf/Any$Builder;", "Lcom/google/protobuf/"),
            ("Landroidx/collection/ArrayMap;", "Landroidx/collection/"),
            ("Landroidx/activity/result/ActivityResultLauncher;", "Landroidx/activity/"),
            ("Landroidx/core/graphics/drawable/IconCompat;", "Landroidx/core/graphics/drawable/"),
        )
        for owner, prefix in libraries:
            with self.subTest(owner=owner):
                method = (owner, "bundledOnly", "()V")
                host = ({owner: (OBJECT, [])}, set(), set())
                bundled = ({owner: (OBJECT, [])}, set(), {method})
                refs = (set(), set(), {method})
                platform = ({OBJECT: (None, [])}, set(), set())
                self.assertTrue(check.missing_references(host, platform, bundled, refs))
                self.assertEqual([], check.missing_references(host, platform, bundled, refs,
                                                              child_first=(prefix,)))
                changed = ({owner: (OBJECT, [])}, set(), {(owner, "renamed", "()V")})
                self.assertEqual([f"method {owner}->bundledOnly()V"],
                                 check.missing_references(host, platform, changed, refs,
                                                          child_first=(prefix,)))

    def test_isolated_library_does_not_hide_a_broken_host_contract(self):
        private = "Landroidx/collection/ArrayMap;"
        bundled = ({private: (OBJECT, [])}, set(), {(private, "bundledOnly", "()V")})
        refs = (set(), set(), {CALL, (private, "bundledOnly", "()V")})
        failures = check.missing_references(self.host(), EMPTY, bundled, refs,
                                            child_first=("Landroidx/collection/",), contract={HOST})
        self.assertEqual([f"method {HOST}->profileSpeechStream{SIGNATURE}"], failures)

    def test_child_only_dependency_cannot_be_satisfied_by_a_host_copy(self):
        owner = "Lcom/google/android/libraries/assistant/soda/Api;"
        member = (owner, "listen", "()V")
        host = ({owner: (None, [])}, set(), {member})
        failures = check.missing_references(host, EMPTY, EMPTY, (set(), set(), {member}),
                                           child_only=("Lcom/google/android/libraries/assistant/soda/",))
        self.assertTrue(failures)

    def test_only_the_code_of_classes_loaded_from_the_plugin_is_checked(self):
        host = self.host()
        plugin = ({HOST: (OBJECT, []), CLIENT: (OBJECT, [])}, set(), set())
        refs = (set(), set(), {CALL}, {HOST: (set(), set(), {CALL})})
        platform = ({OBJECT: (None, [])}, set(), set())
        self.assertEqual([], check.missing_references(host, platform, plugin, refs))
        refs[3][CLIENT] = (set(), set(), {CALL})
        self.assertTrue(check.missing_references(host, platform, plugin, refs))

    def test_stranded_library_lambda_is_ignored_until_a_module_can_load_it(self):
        duplicate = "Lvendor/Library;"
        helper = "Lvendor/Library$$ExternalSyntheticLambda1;"
        host = ({HOST: (OBJECT, []), duplicate: (OBJECT, [])}, set(), set())
        plugin = ({CLIENT: (OBJECT, []), duplicate: (OBJECT, []), helper: (OBJECT, [])}, set(), set())
        refs = (set(), set(), {CALL}, {CLIENT: ({duplicate}, set(), set()),
                                     duplicate: ({helper}, set(), set()), helper: (set(), set(), {CALL})})
        platform = ({OBJECT: (None, [])}, set(), set())
        self.assertEqual([], check.missing_references(host, platform, plugin, refs, roots={CLIENT}))
        refs[3][CLIENT][0].add(helper)
        self.assertTrue(check.missing_references(host, platform, plugin, refs, roots={CLIENT}))

    def test_reachable_dependency_inheritance_and_descriptors_are_traversed(self):
        dependency = "Lvendor/Dependency;"
        parent = "Lvendor/Parent;"
        plugin = ({CLIENT: (OBJECT, []), dependency: (parent, []), parent: (OBJECT, [])}, set(), set())
        own_method = (CLIENT, "create", "()" + dependency)
        refs = (set(), set(), set(), {CLIENT: (set(), set(), {own_method}),
                                     parent: (set(), set(), {CALL})})
        failures = check.missing_references(self.host(), ({OBJECT: (None, [])}, set(), set()),
                                           plugin, refs, roots={CLIENT})
        self.assertTrue(any("profileSpeechStream" in failure for failure in failures))

    def test_contract_class_outside_the_seed_namespace_is_still_required(self):
        owner = "Lexample/PublishedHostApi;"
        refs = ({owner}, set(), set())
        self.assertEqual(["class " + owner], check.missing_references(EMPTY, EMPTY, EMPTY, refs,
                                                                     contract={owner}))

    def test_missing_host_type_in_method_descriptor_is_required(self):
        missing_type = "Lcom/google/android/accessibility/Missing;"
        method = (HOST, "accept", "(" + missing_type + ")V")
        failures = self.missing(self.host(methods=[method]), methods=[method])
        self.assertEqual(["class " + missing_type], failures)

    def test_platform_classes_cannot_be_replaced_by_bundled_duplicates(self):
        method = (OBJECT, "pluginOnly", "()V")
        plugin = ({OBJECT: (None, [])}, set(), {method})
        platform = ({OBJECT: (None, [])}, set(), set())
        self.assertTrue(self.missing(EMPTY, methods=[method], plugin=plugin, platform=platform))

    def test_external_optional_library_does_not_hide_a_host_break(self):
        external = ("Lvendor/Optional;", "run", "()V")
        statistics = {}
        failures = check.missing_references(self.host(), EMPTY, EMPTY, (set(), set(), {CALL, external}),
                                           contract={HOST}, statistics=statistics)
        self.assertEqual([f"method {HOST}->profileSpeechStream{SIGNATURE}"], failures)
        self.assertEqual(1, statistics["external_methods"])

    def test_actual_mpk_reference_pool_rejects_renamed_method_in_packaged_apk(self):
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            plugin = directory / "test.mpk"
            with zipfile.ZipFile(plugin, "w") as archive:
                archive.writestr("manifest.json", json.dumps({"id": "test_app", "versionCode": 1,
                                  "minHostApi": 1, "dex": "classes.dex", "entryClass": "com.example.Client"}))
                archive.writestr("classes.dex", tiny_dex(CLIENT, "profileSpeechStream", False))
            platform = ({OBJECT: (None, [])}, set(), set())
            for method, expected_errors in (("profileSpeechStream", 0), ("e2", 1)):
                apk = directory / (method + ".apk")
                with zipfile.ZipFile(apk, "w") as archive:
                    archive.writestr("classes.dex", tiny_dex(HOST, method, True))
                host, _, _ = check.archive_index(apk)
                result = check.verify_package(plugin, host, platform, 1)
                self.assertEqual(expected_errors, len(result["missing"]), result)

    def test_unrelated_missing_reference_is_not_hidden_by_a_valid_keyboard_call(self):
        failures = self.missing(self.host(methods=[CALL]), methods=[CALL, (HOST, "newHelper", "()V")])
        self.assertEqual([f"method {HOST}->newHelper()V"], failures)


class CompatibilityProofTests(unittest.TestCase):
    def test_unrelated_host_symbols_do_not_invalidate(self):
        other = "Lcom/example/Unrelated;"
        seeds = check.dependency_seeds(({CLIENT: (HOST, [])}, set(), set()),
                                       ({HOST}, set(), {CALL}))
        a = check.HostSurface(({HOST: (OBJECT, [])}, set(), {CALL}), EMPTY, {HOST})
        b = check.HostSurface(({HOST: (OBJECT, []), other: (OBJECT, [])}, set(),
                               {CALL, (other, "newMethod", "()V")}), EMPTY, {HOST})
        self.assertEqual(a.fingerprint(seeds), b.fingerprint(seeds))

    def test_inherited_members_shadowing_and_contract_changes_invalidate(self):
        parent = "Lcom/example/Parent;"
        seeds = check.dependency_seeds(({CLIENT: (HOST, [])}, set(), set()),
                                       ({HOST}, set(), {CALL}))
        classes = {HOST: (parent, []), parent: (OBJECT, [])}
        members = {(parent, CALL[1], CALL[2])}
        original = check.HostSurface((classes, set(), members), EMPTY, {HOST})
        changed = [
            check.HostSurface((classes, set(), set()), EMPTY, {HOST}),
            check.HostSurface(({**classes, CLIENT: (OBJECT, [])}, set(), members), EMPTY, {HOST}),
            check.HostSurface((classes, set(), members), EMPTY, set()),
            check.HostSurface(({HOST: (OBJECT, []), parent: (OBJECT, [])}, set(), members), EMPTY, {HOST}),
        ]
        for surface in changed:
            self.assertNotEqual(original.fingerprint(seeds), surface.fingerprint(seeds))

    def test_missing_reference_owner_added_to_host_invalidates(self):
        external = "Ltest/Optional;"
        seeds = check.dependency_seeds(EMPTY, ({external}, set(), {(external, "method", "()V")}))
        a = check.HostSurface(EMPTY, EMPTY, set())
        b = check.HostSurface(({external: (OBJECT, [])}, set(), set()), EMPTY, set())
        self.assertNotEqual(a.fingerprint(seeds), b.fingerprint(seeds))

    def test_proof_is_bound_to_payload_validator_platform_and_surface(self):
        key = {"id": "example", "version": 1, "min_host_api": 1, "sha256": "a"*64, "bytes": 10}
        result = {"id": "example", "version": 1, "min_host_api": 1, "missing": []}
        seeds = {check.class_key(HOST)}
        surface = check.HostSurface(({HOST: (OBJECT, [])}, set(), {CALL}), EMPTY, {HOST})
        with tempfile.TemporaryDirectory() as root:
            directory = Path(root)
            check.write_proof(directory, key, "validator", "platform", surface, seeds, result)
            self.assertEqual("reused", check.read_proof(directory, key, "validator", "platform", surface)["compatibility_cache"])
            self.assertIsNone(check.read_proof(directory, {**key, "bytes": 11}, "validator", "platform", surface))
            self.assertIsNone(check.read_proof(directory, key, "changed", "platform", surface))
            self.assertIsNone(check.read_proof(directory, key, "validator", "changed", surface))
            self.assertIsNone(check.read_proof(directory, key, "validator", "platform", check.HostSurface(EMPTY, EMPTY, set())))
            (directory / (key["sha256"] + ".json")).write_text("invalid")
            self.assertIsNone(check.read_proof(directory, key, "validator", "platform", surface))



    def test_obfuscated_kotlin_function_parameter_in_plugin_contract_fails(self):
        iface = "Lcom/google/android/accessibility/talkback/translation/OnDeviceTranslation;"
        impl = "Lcom/google/android/accessibility/talkback/plugins/OfflineTranslationPlugin;"
        host_classes = {iface: (OBJECT, [])}
        host_abstract = {(iface, "downloaded", "(Lkotlin/jvm/functions/Function1;)V")}
        plugin_classes = {impl: (OBJECT, [iface])}
        # Simulate R8 obfuscating kotlin.jvm.functions.Function1 -> q.f123456.a in plugin DEX
        broken_concrete = {impl: {("downloaded", "(Lq/f123456/a;)V")}}
        failures = check.missing_interface_implementations(
            host_classes, host_abstract, plugin_classes, {impl}, broken_concrete
        )
        self.assertEqual(
            [f"unimplemented {impl} missing {iface}->downloaded(Lkotlin/jvm/functions/Function1;)V"],
            failures,
        )
        fixed_concrete = {impl: {("downloaded", "(Lkotlin/jvm/functions/Function1;)V")}}
        self.assertEqual(
            [],
            check.missing_interface_implementations(
                host_classes, host_abstract, plugin_classes, {impl}, fixed_concrete
            ),
        )


if __name__ == "__main__":
    unittest.main()
