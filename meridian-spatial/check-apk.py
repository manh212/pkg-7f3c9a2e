#!/usr/bin/env python3
"""Check final APK packaging, not just intermediate AAR outputs."""
from hashlib import sha256
from pathlib import Path
import struct
import sys
from zipfile import ZipFile
from isolate_ffmpeg import NAMES, dynamic_info

def check_elf(data, name):
    if data[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', data, 18)[0] != 183:
        raise ValueError(f'{name}: expected little-endian AArch64 ELF64')
    offset = struct.unpack_from('<Q', data, 32)[0]
    size, count = struct.unpack_from('<HH', data, 54)
    loads = 0
    for i in range(count):
        kind, _, start, address, _, _, _, alignment = struct.unpack_from('<IIQQQQQQ', data, offset + i * size)
        if kind == 1:
            loads += 1
            if alignment < 16384 or (address - start) % 16384 != 0:
                raise ValueError(f'{name}: invalid 16 KiB PT_LOAD')
    if not loads:
        raise ValueError(f'{name}: no loadable segment')

with ZipFile(sys.argv[1]) as apk:
    registry = Path(__file__).resolve().parent / "src/main/java/com/aistudio/mediatool/core/ml/StemModelRegistry.kt"
    contract = b"meridian-spatial/v1:" + sha256(registry.read_bytes()).hexdigest().encode()
    dex = [apk.read(n) for n in apk.namelist() if n.startswith("classes") and n.endswith(".dex")]
    for key in (contract, b"spatialContract", b"resetSoundstageControls", b"transportVersion", b"Lcom/aistudio/mediatool/MusicSpatialPlayer;"):
        if not any(key in b for b in dex): raise ValueError("Missing original spatial capability: " + key.decode())
    libs = {Path(n).name: n for n in apk.namelist() if n.startswith('lib/arm64-v8a/') and n.endswith('.so')}
    for name in ('libphonon.so', 'libmediatool_spatial.so', 'libmediatool_analyzer.so',
                 'libonnxruntime.so', 'libonnxruntime4j_jni.so', 'libLiteRt.so',
                 'libLiteRtClGlAccelerator.so', 'liblitert_jni.so', 'libffmpegkit.so'):
        if name not in libs:
            raise ValueError(f'Host missing {name}')
    if set(libs) & set(NAMES):
        raise ValueError('Host must not expose the plugin FFmpeg SONAMEs')
    for name in [*NAMES.values(), 'libavfilter.so', 'libavdevice.so', 'libffmpegkit.so']:
        info = dynamic_info(apk.read(libs[name])).values()
        if [n for tag,n in info if tag == 14] != [name]:
            raise ValueError(f'Wrong ELF SONAME: {name}')
        for tag, dep in info:
            if tag == 1 and (dep in NAMES or (dep.startswith('libmm') and dep not in libs)):
                raise ValueError(f'Invalid native edge: {name} -> {dep}')
    for name, path in libs.items():
        check_elf(apk.read(path), name)
    if sha256(apk.read(libs['libphonon.so'])).hexdigest() != '05b953634ad38fb6b1307cadd4d3be78e61c07205e38db958789ca14f4c70487':
        raise ValueError('Steam Audio no longer matches upstream')
    root = Path(__file__).resolve().parent / 'src/main/assets'
    for path in root.rglob('*'):
        if path.is_file() and apk.read('assets/' + path.relative_to(root).as_posix()) != path.read_bytes():
            raise ValueError(f'Changed packaged asset: {path.name}')
    print(f'Checked {len(libs)} ARM64 libraries and spatial assets')
