#!/usr/bin/env python3
"""Prepare the two reviewed source companions without downloading any binary application.
Only preapproved HTTPS origins and SHA-256-pinned input/output archives are accepted.
"""
import argparse
import csv
from concurrent.futures import ThreadPoolExecutor
import gzip
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
import shutil
import stat
import tarfile
import tempfile
import time
from urllib.request import urlopen
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

module = Path(__file__).resolve().parent
inputs = module / 'distribution'
licenses = module / 'src/main/assets/licenses'
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('out', type=Path)
parser.add_argument('--inputs', action='append', type=Path, default=[])
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)


def fetch(name, url, digest):
    if not re.fullmatch(r'https://codeload\.github\.com/[\w.-]+/[\w.-]+/tar\.gz/refs/tags/[\w.-]+', url):
        raise ValueError('Unexpected source origin: ' + url)
    for path in args.inputs:
        file = path / name
        if file.is_file() and sha256(file.read_bytes()).hexdigest() == digest:
            return file.read_bytes()
    for attempt in range(4):
        try:
            with urlopen(url, timeout=120) as response:
                data = response.read(64*1024*1024)
            if sha256(data).hexdigest() != digest:
                raise ValueError('Unexpected upstream source digest for ' + name)
            return data
        except OSError:
            if attempt == 3:
                raise
            time.sleep(2**attempt)


# Match the reviewed source-only manifests; no unrelated versions or test media.
omit = re.compile(r"\.(?:pem|pfx|p12|key|jks|keystore|der|crt|cer|mp4|mov|mp3|mp2|mpeg|aac|flac|ogg|aif|wav|avi|264|h264|yuv|y4m|mkv|webm|vob|m4a|mpg|wmv|flv|3gp|3gpp|hevc|m4v|p7b|apk|exe|dll|dylib|so|aar|iso|ttf|woff2?|otf|ttc|pfa|pfb|eot|woff|pfx|webp|pdf|psd|zip|7z|rar)$", re.I)


def prepare_codec(row):
    path = row['source_copy']
    if not re.fullmatch(r'sources/[\w.-]+\.tar\.gz', path):
        raise ValueError(path)
    dest = codec / path
    raw = fetch(dest.name, row['origin'], row['original_archive_SHA256'])
    with tarfile.open(fileobj=BytesIO(raw), mode='r:gz') as z, dest.open('wb') as target, \
            gzip.GzipFile(filename='',fileobj=target,mode='wb',mtime=0,compresslevel=3) as st, \
            tarfile.open(fileobj=st,mode='w|') as archive:
        for f in z:
            if not f.isfile():
                continue
            if Path(f.name).is_absolute() or '..' in Path(f.name).parts:
                raise ValueError(f.name)
            p = f.name.split('/',1)[-1]
            if row['component']=='ffmpegkit-maintained' and (p.startswith(('android-6','android-7')) or
                    p.startswith('.github/') and not p.endswith('/build-81-full.yml')):
                continue
            if omit.search(p) or any(a in p.split('/') for a in ['testdata','testfiles','testfonts','test-vectors']):
                continue
            b = z.extractfile(f).read()
            if re.search(rb"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----", b):
                continue
            info = tarfile.TarInfo(f.name)
            info.size, info.mode = len(b), f.mode & 0o755
            archive.addfile(info,BytesIO(b))
    if sha256(dest.read_bytes()).hexdigest() != row['source_copy_SHA256']:
        raise ValueError('Review source copy for ' + row['component'])


def pack(src, name):
    mapping = {}
    for p in sorted(src.rglob('*')):
        if p.is_file() and p.name != 'SHA256SUMS':
            key = p.relative_to(src).as_posix()
            if key.startswith('.') or key in mapping:
                raise ValueError(key)
            mapping[key] = sha256(p.read_bytes()).hexdigest()
    (src/'SHA256SUMS').write_text(''.join(v+'  '+k+'\n' for k,v in mapping.items()))
    dest = args.out / name
    with ZipFile(dest,'w',ZIP_DEFLATED,compresslevel=6) as z:
        for key in [*mapping,'SHA256SUMS']:
            info = ZipInfo(key,(2026,12,15,0,0,0))
            info.create_system = 3
            info.external_attr = (stat.S_IFREG|0o644)<<16
            z.writestr(info,(src/key).read_bytes(),compress_type=ZIP_DEFLATED,compresslevel=6)
    return sha256(dest.read_bytes()).hexdigest()+'  '+name+'\n'


with tempfile.TemporaryDirectory() as tmp:
    codec = Path(tmp)/'codec'
    relink = Path(tmp)/'relink'
    (codec/'sources').mkdir(parents=True)
    for copy in ['codec-sources.tsv','ffmpeg-configuration.txt']:
        shutil.copyfile(inputs/copy, codec/copy)
    for copy in ['ffmpegkit_LGPL3.txt','GPL-3.0.txt','codec-notices.txt']:
        shutil.copyfile(licenses/copy, codec/copy)
    shutil.copyfile(module/'SPATIAL-RELINK.md', codec/'README.md')
    shutil.copyfile(module/'isolate_ffmpeg.py', codec/'isolate_ffmpeg.py')
    shutil.copyfile(module/'isolated-codec.gradle', codec/'isolated-codec.gradle')
    with (codec/'codec-sources.tsv').open() as f:
        sources = list(csv.DictReader(f,delimiter='\t'))
    if len(sources) != 34:
        raise ValueError('Unexpected codec source count')
    with ThreadPoolExecutor(4) as pool:
        list(pool.map(prepare_codec, sources))
    for row in (inputs/'relink-files.txt').read_text().splitlines():
        if '..' in Path(row).parts or not row.startswith(('src/main/cpp/', 'src/main/jniLibs/', 'licenses/')):
            raise ValueError(row)
        file = licenses/Path(row).name if row.startswith('licenses/') else module/row
        dest = relink/row
        dest.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(file,dest)
    (relink/'sources').mkdir()
    shutil.copyfile(module/'SPATIAL-RELINK.md', relink/'README.md')
    for copy in ['NOTICE.txt', 'relink.py']:
        shutil.copyfile(inputs/copy, relink/copy)
    oboe = inputs/'oboe-b15f5e39c01a7ada306d959e5129620b145fb8b4.tar.gz'
    if sha256(oboe.read_bytes()).hexdigest() != 'cc8506c63634b92c67f0b7ed59af412919e0723547ebfe9151f21671d2f1f715':
        raise ValueError('Unexpected Oboe sources')
    shutil.copyfile(oboe, relink/'sources'/oboe.name)
    (relink/'sources/openal-soft-1.23.1.tar.gz').write_bytes(fetch('1.23.1.tar.gz',
        'https://codeload.github.com/kcat/openal-soft/tar.gz/refs/tags/1.23.1',
        'dfddf3a1f61059853c625b7bb03de8433b455f2f79f89548cbcbd5edca3d4a4a'))
    hashes = pack(codec,'meridian-codec-sources.zip') + pack(relink,'meridian-spatial-relink.zip')
    (args.out/'spatial-sources.sha256').write_text(hashes)
    print(hashes, end='')
