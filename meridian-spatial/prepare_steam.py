"""Materialize the unmodified Android-armv8 Steam Audio 4.8.1 library for CMake."""
import hashlib
import lzma
from pathlib import Path
import tempfile

root = Path(__file__).resolve().parent
src = root / 'distribution/libphonon.so.xz'
dst = root / 'src/main/jniLibs/arm64-v8a/libphonon.so'
expected = '05b953634ad38fb6b1307cadd4d3be78e61c07205e38db958789ca14f4c70487'
packed = src.read_bytes()
if hashlib.sha256(packed).hexdigest() != 'e1f99dca841b80dea2beee478214d74ded1f98ab123e9e13b90f5d747f9fd4c2':
    raise SystemExit('Unexpected Steam Audio source package')
raw = lzma.decompress(packed)
if hashlib.sha256(raw).hexdigest() != expected:
    raise SystemExit('Unexpected Steam Audio library')
if dst.exists():
    if dst.read_bytes() != raw:
        raise SystemExit('Destination has a different Steam Audio library')
else:
    dst.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=dst.parent) as tmp:
        file = Path(tmp) / 'libphonon.so'
        file.write_bytes(raw)
        file.replace(dst)
