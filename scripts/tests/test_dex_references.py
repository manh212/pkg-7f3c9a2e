import struct
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from dex_references import reference_reader


OWNER = "Lexample/Host;"
METHOD = (OWNER, "perform", "()V")
FIELD = (OWNER, "value", "I")


class DexReferenceTests(unittest.TestCase):
    def read(self, words, suffix=b"", tries=0):
        data = bytearray(112)
        data.extend(struct.pack("<HHHHII", 1, 0, 1, tries, 0, len(words)))
        data.extend(struct.pack("<" + "H" * len(words), *words))
        data.extend(suffix)
        reader, _ = reference_reader(data, [OWNER], [FIELD], [METHOD], ["()" + OWNER])
        refs = (set(), set(), set())
        reader(112, refs)
        return refs

    def test_type_field_and_both_invoke_forms_are_read(self):
        refs = self.read([0x1c, 0, 0x60, 0, 0x71, 0, 0, 0x77, 0, 0, 0xe])
        self.assertEqual(({OWNER}, {FIELD}, {METHOD}), refs)

    def test_literals_and_switch_array_payloads_are_not_invocations(self):
        words = [0x18, 0x71, 0, 0, 0, 0x1b, 0x60, 0, 0x100, 1, 0, 0, 0x71, 0,
                 0x200, 1, 0x60, 0, 0x71, 0, 0x300, 1, 3, 0, 0x71, 0x60, 0xe]
        self.assertEqual((set(), set(), set()), self.read(words))

    def test_polymorphic_invocation_also_checks_its_callsite_type(self):
        self.assertEqual(({OWNER}, set(), {METHOD}), self.read([0xfa, 0, 0, 0, 0xe]))

    def test_catch_handler_type_is_required(self):
        suffix = b"\0\0" + struct.pack("<IHH", 0, 1, 1) + bytes([1, 1, 0, 0])
        self.assertEqual(({OWNER}, set(), set()), self.read([0xe], suffix, 1))

    def test_custom_bootstrap_and_method_handles_are_read(self):
        data = bytearray(112)
        struct.pack_into("<I", data, 52, 112)
        data.extend(struct.pack("<IHHIIHHII", 2, 7, 0, 1, 140, 8, 0, 1, 144))
        data.extend(struct.pack("<IHHHH", 152, 4, 0, 0, 0))
        data.extend(bytes([2, 0x16, 0, 0x15, 0]))
        offset = len(data)
        words = [0xfc, 0, 0, 0xfe, 0, 0xe]
        data.extend(struct.pack("<HHHHII", 1, 0, 0, 0, 0, len(words)))
        data.extend(struct.pack("<6H", *words))
        reader, _ = reference_reader(data, [OWNER], [FIELD], [METHOD], ["()" + OWNER])
        refs = (set(), set(), set())
        reader(offset, refs)
        self.assertEqual(({OWNER}, set(), {METHOD}), refs)

    def test_unknown_opcode_or_truncated_instruction_fails_closed(self):
        for words in ([0x73], [0x18, 0, 0], [0x400]):
            with self.subTest(words=words), self.assertRaises((ValueError, IndexError)):
                self.read(words)


if __name__ == "__main__":
    unittest.main()
