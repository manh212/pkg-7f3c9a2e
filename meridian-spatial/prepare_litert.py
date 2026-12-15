"""Only extract the three pinned ARM64 LiteRT payloads needed by the library."""
from hashlib import sha256
from pathlib import Path
import sys
from zipfile import ZipFile

runtime, api, dest = map(Path, sys.argv[1:])
for archive, digest in [
    (runtime, '6bbbf3e1fedb7504d9f4ea492b9ee35b9d6e1185476601c987d7ec88a4ba31ed'),
    (api, '985e2fe0924312c903f8bab3914bd63f9a38dc268543dab1d29f00762fb9ab20'),
]:
    if sha256(archive.read_bytes()).hexdigest() != digest:
        raise SystemExit('Unexpected LiteRT payload: ' + archive.name)

with ZipFile(runtime) as source:
    for name in ('classes.jar', 'jni/arm64-v8a/libLiteRt.so', 'jni/arm64-v8a/libLiteRtClGlAccelerator.so'):
        output = dest / name
        output.parent.mkdir(exist_ok=True, parents=True)
        output.write_bytes(source.read(name))
