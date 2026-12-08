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
    types = sorted({HOST, CLIENT, OBJECT, "V"})
    strings = sorted(set(types) | {method})
    string_offset = 112
    type_offset = string_offset + len(strings) * 4
    proto_offset = type_offset + len(types) * 4
    method_offset = proto_offset + 12
    class_offset = method_offset + 8
    data_offset = class_offset + 32
    data = bytearray()
    offsets = []
    for value in strings:
        offsets.append(data_offset + len(data))
        encoded = value.encode()
        data.extend(bytes([len(value)]) + encoded + b"\0")
    class_data = data_offset + len(data) if declare_method else 0
    if declare_method:
        data.extend(bytes([0, 0, 1, 0, 0, 9, 0]))
    output = bytearray(data_offset) + data
    output[:8] = b"dex\n035\0"
    struct.pack_into("<III", output, 32, len(output), 112, 0x12345678)
    struct.pack_into("<IIIIIIIIIIII", output, 56,
                     len(strings), string_offset, len(types), type_offset, 1, proto_offset,
                     0, 0, 1, method_offset, 1, class_offset)
    for index, offset in enumerate(offsets):
        struct.pack_into("<I", output, string_offset + index * 4, offset)
    for index, value in enumerate(types):
        struct.pack_into("<I", output, type_offset + index * 4, strings.index(value))
    struct.pack_into("<III", output, proto_offset, strings.index("V"), types.index("V"), 0)
    struct.pack_into("<HHI", output, method_offset, types.index(HOST), 0, strings.index(method))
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

    def test_actual_mpk_reference_pool_rejects_renamed_method_in_packaged_apk(self):
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            plugin = directory / "test.mpk"
            with zipfile.ZipFile(plugin, "w") as archive:
                archive.writestr("manifest.json", json.dumps({"id": "test_app", "versionCode": 1,
                                  "minHostApi": 1, "dex": "classes.dex"}))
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


if __name__ == "__main__":
    unittest.main()
