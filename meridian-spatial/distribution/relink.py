#!/usr/bin/env python3
"""Offline re-link of Meridian's ARM64 spatial JNI library with upstream or locally edited OpenAL Soft."""
import argparse, hashlib, os, pathlib, subprocess, tarfile

root = pathlib.Path(__file__).resolve().parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--sdk", type=pathlib.Path, default=os.environ.get("ANDROID_HOME"))
parser.add_argument("--openal", type=pathlib.Path, help="Use a local modified OpenAL Soft source checkout")
parser.add_argument("--build", type=pathlib.Path, default=root / "build")
parser.add_argument("--type", choices=["Debug", "RelWithDebInfo", "Release"], default="Debug")
parser.add_argument("--jobs", type=int, default=3)
args = parser.parse_args()
if not args.sdk:
    parser.error("Pass --sdk or set ANDROID_HOME")
sdk = args.sdk.resolve()
ndk = sdk / "ndk/27.3.13750724"
cmake = sdk / "cmake/3.22.1/bin/cmake"
ninja = cmake.with_name("ninja")
build = args.build.resolve()
build.mkdir(parents=True, exist_ok=True)
for binary in (cmake,ninja,ndk/"build/cmake/android.toolchain.cmake"):
    if not binary.is_file():
        parser.error(f"Missing SDK input: {binary}")
def unpack(name, expected, dirname):
    archive = root / "sources" / name
    if hashlib.sha256(archive.read_bytes()).hexdigest() != expected:
        raise SystemExit(f"Source digest mismatch: {name}")
    target = build / "dependencies" / dirname
    if not target.exists():
        with tarfile.open(archive) as bundle:
            bundle.extractall(build / "dependencies",filter="data")
    if not (target / "CMakeLists.txt").is_file():
        raise SystemExit(f"Missing build files in {target}")
    return target
openal = args.openal.resolve() if args.openal else unpack("openal-soft-1.23.1.tar.gz",
        "dfddf3a1f61059853c625b7bb03de8433b455f2f79f89548cbcbd5edca3d4a4a","openal-soft-1.23.1")
oboe = unpack("oboe-b15f5e39c01a7ada306d959e5129620b145fb8b4.tar.gz",
        "cc8506c63634b92c67f0b7ed59af412919e0723547ebfe9151f21671d2f1f715","oboe-b15f5e39c01a7ada306d959e5129620b145fb8b4")
settings = {
    "ANDROID_ABI":"arm64-v8a", "ANDROID_PLATFORM":"android-24", "CMAKE_SYSTEM_VERSION":"24",
    "ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES":"ON", "ANDROID_STL":"c++_shared",
    "ANDROID_NDK":ndk, "CMAKE_ANDROID_NDK":ndk, "CMAKE_TOOLCHAIN_FILE":ndk / "build/cmake/android.toolchain.cmake",
    "CMAKE_BUILD_TYPE":args.type, "CMAKE_CXX_FLAGS":"-std=c++17",
    "CMAKE_MAKE_PROGRAM":ninja, "FETCHCONTENT_FULLY_DISCONNECTED":"ON",
    "FETCHCONTENT_SOURCE_DIR_OPENAL_SOFT":openal, "FETCHCONTENT_SOURCE_DIR_OBOE":oboe,
}
subprocess.run([cmake,"-S",root/"src/main/cpp","-B",build,"-G","Ninja"] +
               [f"-D{k}={v}" for k,v in settings.items()],check=True)
subprocess.run([cmake,"--build",build,"--target","mediatool_spatial","--parallel",str(args.jobs)],check=True)
result=build/"libmediatool_spatial.so"
print(hashlib.sha256(result.read_bytes()).hexdigest(),result)
