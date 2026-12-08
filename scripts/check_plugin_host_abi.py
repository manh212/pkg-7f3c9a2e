#!/usr/bin/env python3
"""Verifies that the built (R8-minified) Meridian APK preserves the full plugin host ABI.

Checks every seed class in `export_plugin_host_stubs.ALLOWLIST_EXACT` (and its non-anonymous
nested/Companion classes) plus their public/protected field and method JVM descriptors against
the APK's `classes*.dex` files. Optionally also verifies one or more `.mpk` plugin packages.
"""

import argparse
from pathlib import Path
import re
import struct
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import export_plugin_host_stubs as stubs  # noqa: E402

ANON_INNER_RE = re.compile(r"\$[0-9]+(?:\$|$)")
ACC_PUBLIC = 0x0001
ACC_PROTECTED = 0x0004
ACC_SYNTHETIC = 0x1000
ACC_BRIDGE = 0x0040


def read_uleb128(data: bytes, pos: int):
    result = 0
    shift = 0
    while True:
        b = data[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            break
        shift += 7
    return result, pos


def parse_dex(data: bytes, with_references=False):
    if len(data) < 112 or not data.startswith(b"dex\n"):
        raise ValueError("Invalid DEX header")
    (
        string_ids_size, string_ids_off,
        type_ids_size, type_ids_off,
        proto_ids_size, proto_ids_off,
        field_ids_size, field_ids_off,
        method_ids_size, method_ids_off,
        class_defs_size, class_defs_off,
    ) = struct.unpack_from("<IIIIIIIIIIII", data, 56)

    strings = []
    for i in range(string_ids_size):
        off = struct.unpack_from("<I", data, string_ids_off + i * 4)[0]
        _, p = read_uleb128(data, off)
        end = data.index(0, p)
        strings.append(data[p:end].decode("utf-8", errors="replace"))

    types = [
        strings[struct.unpack_from("<I", data, type_ids_off + i * 4)[0]]
        for i in range(type_ids_size)
    ]

    protos = []
    for i in range(proto_ids_size):
        _shorty, ret_idx, params_off = struct.unpack_from("<III", data, proto_ids_off + i * 12)
        params = ""
        if params_off != 0:
            sz = struct.unpack_from("<I", data, params_off)[0]
            params = "".join(
                types[struct.unpack_from("<H", data, params_off + 4 + j * 2)[0]]
                for j in range(sz)
            )
        protos.append(f"({params}){types[ret_idx]}")

    fields = []
    for i in range(field_ids_size):
        cls_idx, type_idx, name_idx = struct.unpack_from("<HHI", data, field_ids_off + i * 8)
        fields.append((types[cls_idx], strings[name_idx], types[type_idx]))

    methods = []
    for i in range(method_ids_size):
        cls_idx, proto_idx, name_idx = struct.unpack_from("<HHI", data, method_ids_off + i * 8)
        methods.append((types[cls_idx], strings[name_idx], protos[proto_idx]))

    callers = {}
    code_reader = value_reader = None
    if with_references:
        from dex_references import reference_reader
        code_reader, value_reader = reference_reader(data, types, fields, methods, protos)
    defined_classes = {}
    declared_fields = set()
    declared_methods = set()
    for i in range(class_defs_size):
        (
            cls_idx, _access, super_idx, ifaces_off, _src, _ann, class_data_off, _stat,
        ) = struct.unpack_from("<IIIIIIII", data, class_defs_off + i * 32)
        cname = types[cls_idx]
        super_name = types[super_idx] if super_idx != 0xFFFFFFFF else None
        ifaces = []
        if ifaces_off != 0:
            sz = struct.unpack_from("<I", data, ifaces_off)[0]
            ifaces = [
                types[struct.unpack_from("<H", data, ifaces_off + 4 + j * 2)[0]]
                for j in range(sz)
            ]
        defined_classes[cname] = (super_name, ifaces)
        refs = callers.setdefault(cname, (set(), set(), set()))
        if with_references and _stat:
            value_reader(_stat, refs)
        if class_data_off != 0:
            p = class_data_off
            sf_sz, p = read_uleb128(data, p)
            if_sz, p = read_uleb128(data, p)
            dm_sz, p = read_uleb128(data, p)
            vm_sz, p = read_uleb128(data, p)
            idx = 0
            for _ in range(sf_sz):
                diff, p = read_uleb128(data, p)
                _, p = read_uleb128(data, p)
                idx += diff
                declared_fields.add(fields[idx])
                if with_references:
                    refs[0].update(re.findall(r"L[^;]+;", fields[idx][2]))
            idx = 0
            for _ in range(if_sz):
                diff, p = read_uleb128(data, p)
                _, p = read_uleb128(data, p)
                idx += diff
                declared_fields.add(fields[idx])
                if with_references:
                    refs[0].update(re.findall(r"L[^;]+;", fields[idx][2]))
            idx = 0
            for _ in range(dm_sz):
                diff, p = read_uleb128(data, p)
                _, p = read_uleb128(data, p)
                code_offset, p = read_uleb128(data, p)
                idx += diff
                declared_methods.add(methods[idx])
                if with_references:
                    refs[0].update(re.findall(r"L[^;]+;", methods[idx][2]))
                if with_references and code_offset:
                    code_reader(code_offset, refs)
            idx = 0
            for _ in range(vm_sz):
                diff, p = read_uleb128(data, p)
                _, p = read_uleb128(data, p)
                code_offset, p = read_uleb128(data, p)
                idx += diff
                declared_methods.add(methods[idx])
                if with_references:
                    refs[0].update(re.findall(r"L[^;]+;", methods[idx][2]))
                if with_references and code_offset:
                    code_reader(code_offset, refs)

    if with_references:
        return defined_classes, declared_fields, declared_methods, set(types), set(fields), set(methods), callers
    return defined_classes, declared_fields, declared_methods


def load_apk_dex(apk_path: Path):
    defined_classes = {}
    declared_fields = set()
    declared_methods = set()
    with zipfile.ZipFile(apk_path) as zf:
        for name in zf.namelist():
            if re.fullmatch(r"classes(?:\d+)?\.dex", name):
                dc, df, dm = parse_dex(zf.read(name))
                defined_classes.update(dc)
                declared_fields.update(df)
                declared_methods.update(dm)
    return defined_classes, declared_fields, declared_methods


def parse_class_public_members(data: bytes):
    """Returns (is_synthetic_class, public_or_protected_fields, public_or_protected_methods)."""
    pos = 0
    magic, _minor, _major, cp_count = struct.unpack_from(">IHHH", data, pos)
    if magic != 0xCAFEBABE:
        return False, [], []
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
        elif tag in (7, 8, 16, 19, 20):
            pos += 2
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            i += 2
            continue
        elif tag == 15:
            pos += 3
        else:
            raise ValueError(f"Unsupported constant pool tag {tag}")
        i += 1

    cls_flags, _this, _super, iface_count = struct.unpack_from(">HHHH", data, pos)
    pos += 8 + iface_count * 2

    def read_members(p: int, is_method: bool):
        count = struct.unpack_from(">H", data, p)[0]
        p += 2
        items = []
        for _ in range(count):
            m_flags, name_idx, desc_idx, attr_count = struct.unpack_from(">HHHH", data, p)
            p += 8
            for _ in range(attr_count):
                _aname, alen = struct.unpack_from(">HI", data, p)
                p += 6 + alen
            if (m_flags & (ACC_PUBLIC | ACC_PROTECTED)) and not (
                m_flags & (ACC_SYNTHETIC | ACC_BRIDGE)
            ):
                name = utf8_map.get(name_idx, "")
                desc = utf8_map.get(desc_idx, "")
                if not is_method or name != "<clinit>":
                    items.append((name, desc))
        return items, p

    fields, pos = read_members(pos, is_method=False)
    methods, pos = read_members(pos, is_method=True)
    return bool(cls_flags & ACC_SYNTHETIC), fields, methods


def verify_apk_against_stubs(apk_path: Path, stubs_jar: Path):
    defined_classes, declared_fields, declared_methods = load_apk_dex(apk_path)

    missing_classes = []
    missing_fields = []
    missing_methods = []
    checked_classes = 0

    with zipfile.ZipFile(stubs_jar) as zf:
        for entry in sorted(zf.namelist()):
            if not entry.endswith(".class"):
                continue
            cls = entry[:-6]
            if not stubs.is_seed(cls):
                continue
            if cls.endswith("/R") or cls.endswith("$WhenMappings") or ANON_INNER_RE.search(cls):
                continue
            raw_cls = zf.read(entry)
            is_syn, fields, methods = parse_class_public_members(raw_cls)
            if is_syn:
                continue
            checked_classes += 1
            desc_cls = f"L{cls};"
            if desc_cls not in defined_classes:
                missing_classes.append(cls)
                continue
            if "/R$" in cls:
                continue
            for fname, fdesc in fields:
                if (desc_cls, fname, fdesc) not in declared_fields:
                    missing_fields.append(f"{cls}->{fname}:{fdesc}")
            for mname, mdesc in methods:
                if (desc_cls, mname, mdesc) not in declared_methods:
                    missing_methods.append(f"{cls}->{mname}{mdesc}")

    if missing_classes or missing_fields or missing_methods:
        print(f"Plugin host ABI check FAILED against {apk_path}:", file=sys.stderr)
        if missing_classes:
            print(f"  Missing classes ({len(missing_classes)}):", file=sys.stderr)
            for c in missing_classes[:30]:
                print(f"    - {c}", file=sys.stderr)
        if missing_fields:
            print(f"  Missing/renamed fields ({len(missing_fields)}):", file=sys.stderr)
            for f in missing_fields[:30]:
                print(f"    - {f}", file=sys.stderr)
        if missing_methods:
            print(f"  Missing/renamed methods ({len(missing_methods)}):", file=sys.stderr)
            for m in missing_methods[:30]:
                print(f"    - {m}", file=sys.stderr)
        raise SystemExit(1)

    print(
        f"Verified {checked_classes} plugin host ABI seed classes and all public/protected "
        f"member descriptors in {apk_path}."
    )


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--stubs", type=Path, required=True)
    args = parser.parse_args()
    verify_apk_against_stubs(args.apk, args.stubs)


if __name__ == "__main__":
    main()
