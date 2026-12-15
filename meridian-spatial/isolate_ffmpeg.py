#!/usr/bin/env python3
"""Isolate FFmpegKit's five shared-library names from the Music plugin's FFmpeg 4.2.2.

Keep the original classes and all codec code. ELF64's DT_NEEDED, DT_SONAME
and GNU symbol version records index the same .dynstr strings. Renaming only
the five fixed-width module names preserves offsets, alignment and symbol ABI.
See SPATIAL-RELINK.md for the source/relink terms.
"""
import hashlib
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

EXPECTED = "c3cbc81d498175fd2aa69ee2dfe7dafbf519052a96283c2568fe5b3b16618456"
NAMES = {"lib" + n + ".so": "libmm" + n[2:] + ".so"
         for n in ("avcodec", "avformat", "avutil", "swscale", "swresample")}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def dynamic_info(data):
    require(data[:6] == b'\x7fELF\x02\x01' and struct.unpack_from('<H', data, 18)[0] == 183,
            "Expected Android ARM64 ELF")
    table = struct.unpack_from('<Q', data, 40)[0]
    size, count = struct.unpack_from('<HH', data, 58)
    headers = [struct.unpack_from('<IIQQQQIIQQ', data, table + i * size) for i in range(count)]
    dyn = next(h for h in headers if h[1] == 6)
    strings = headers[dyn[6]]
    require(strings[1] == 3 and not strings[2] & 4, "Expected non-executable ELF string table")
    entries = {}
    for i in range(dyn[4], dyn[4] + dyn[5], dyn[9]):
        tag, relative = struct.unpack_from('<QQ', data, i)
        if tag in (1, 14):
            require(relative < strings[5], "Bad dynamic offset")
            start = strings[4] + relative
            end = data.index(0, start, strings[4] + strings[5])
            entries[start] = (tag, data[start:end].decode('ascii'))
    return entries


def isolate(name, data):
    entries = dynamic_info(data)
    require([n for tag, n in entries.values() if tag == 14] == [name], "Wrong SONAME: " + name)
    result = bytearray(data)
    for offset, (_, old) in entries.items():
        if old not in NAMES:
            continue
        new = NAMES[old]
        require(len(new) == len(old) and data.count(old.encode() + b'\0') == 1, "Ambiguous ELF name")
        result[offset:offset+len(old)] = new.encode()
    expected = {offset: (tag, NAMES.get(value, value)) for offset, (tag, value) in entries.items()}
    require(dynamic_info(result) == expected and len(result) == len(data), "Unexpected linkage delta")
    require(all(old.encode() + b'\0' not in result for old in NAMES), "Stale dependency")
    return result


def prepare(aar, out):
    require(hashlib.sha256(aar.read_bytes()).hexdigest() == EXPECTED, "Unexpected FFmpegKit AAR")
    with ZipFile(aar) as z:
        for path in z.namelist():
            if path.endswith('/'):
                continue
            if path == 'classes.jar' or path.startswith('res/raw/'):
                target = out / path
                data = z.read(path)
            elif path.startswith('jni/arm64-v8a/') and path.endswith('.so'):
                name = Path(path).name
                target = out / 'jni/arm64-v8a' / NAMES.get(name, name)
                data = z.read(path)
                if name not in ('libc++_shared.so', 'libffmpegkit_abidetect.so'):
                    data = isolate(name, data)
            else:
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
    require(all((out/'jni/arm64-v8a'/n).is_file() for n in NAMES.values()), 'Missing isolated libraries')


if __name__ == '__main__':
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
