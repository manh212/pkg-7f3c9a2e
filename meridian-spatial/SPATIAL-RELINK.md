# Spatial source and relink guide

The two companion files for the matching release are named meridian-spatial-relink.zip and meridian-codec-sources.zip. Keep them with the corresponding APK and source snapshot. Verify SHA256SUMS in each first. The LGPL notices and all original third-party terms remain in force. No signing key, model, personal media, proprietary build account or hosted credential is supplied or needed to rebuild the spatial JNI library.

## OpenAL Soft – source and complete native link inputs

The spatial library uses OpenAL Soft 1.23.1 statically; use the supplied LGPL-2-or-later library sources, the source of the JNI work using it, Oboe source, PFFFT source, the exact upstream ARM64 Steam Audio shared library and headers, CMake project and Android NDK. This native archive does not require an input app ZIP, commercial audio effects, licensed ASH rooms, a network fetch or the production signing identity. Android NDK r27d (27.3.13750724), Android SDK CMake 3.22.1, Ninja, Linux x86_64 and Python 3.12+ were used. Set ANDROID_HOME to your SDK. After unpacking meridian-spatial-relink.zip, in its root:

    sha256sum -c SHA256SUMS
    python3 relink.py --build build-original --type Debug
    mkdir -p edit
    tar -xzf sources/openal-soft-1.23.1.tar.gz -C edit

Edit the extracted OpenAL source under edit/openal-soft-1.23.1; then link again:

    python3 relink.py --openal edit/openal-soft-1.23.1 --build build-modified --type Debug

The output is build-modified/libmediatool_spatial.so. Choose the matching build type (Debug, RelWithDebInfo or Release) for the corresponding application build. Compiler paths, timestamps, symbol stripping, linker IDs and user changes can affect hashes. This is a relink facility, not a guarantee of byte-identical official signatures. The shared object targets Android API 24, arm64-v8a, shared libc++, 16 KiB maximum page size. Use the matching host from the release, not an unrelated newer application. For an in-tree rebuild the module also accepts -PopenalSrc=/absolute/path/to/edited/openal-soft-1.23.1 and -PoboeSrc=/absolute/path/to/oboe. The normal host build must include the spatial module.

OpenAL Soft archive: https://github.com/kcat/openal-soft/archive/refs/tags/1.23.1.tar.gz
Oboe archive: https://github.com/google/oboe/archive/b15f5e39c01a7ada306d959e5129620b145fb8b4.tar.gz
Steam Audio SDK: https://github.com/ValveSoftware/steam-audio/releases/tag/v4.8.1
The upstream file steamaudio/lib/android-armv8/libphonon.so has SHA-256 05b953634ad38fb6b1307cadd4d3be78e61c07205e38db958789ca14f4c70487. Header line endings in the source tree are normalized. Preserve the Steam Audio and third-party notices. Do not assume every platform-specific component listed in the SDK is present on Android.

## FFmpegKit / FFmpeg – replacing a compatible library

Meridian uses dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.7, not full-gpl. The original AAR has SHA-256 c3cbc81d498175fd2aa69ee2dfe7dafbf519052a96283c2568fe5b3b16618456. The contained libavutil identifies FFmpeg n8.1.2, LGPL version 3 or later. The corresponding wrapper source and build manifests are in ffmpegkit-maintained-8.1.7.tar.gz. The codec source list is in codec-sources.tsv. The upstream full-build configuration and dependencies are documented in .github/workflows/build-81-full.yml, android-8.1-lts/scripts/source.sh and android-8.1-lts/android.sh of that source archive. Do not run publishing workflows, upload keys or rely on another project's private build caches.

To produce a modified build, use the public upstream build prerequisites and the android-8.1-lts build scripts for Android arm64 with your compatible FFmpeg source or patch. The vendor full recipe selects Android MediaCodec, Android zlib, disables GnuTLS and all 32-bit and Intel ABIs. Verify against the actual configuration recorded in ffmpeg-configuration.txt and the public tag, not a different GPL-enabled variant. Preserve the Android Java API, JNI ABI and shared-object names, or change their callers in your own rebuild. The built AAR is under android-8.1-lts/prebuilt/bundle-android-aar/ffmpeg-kit/. To relink the app, place your modified AAR outside the source tree, use the modified AAR as the input in isolated-codec.gradle and update EXPECTED in isolate_ffmpeg.py to its SHA-256. Retain the Java dependencies and ABI. Check the runtime dependency graph for duplicate providers.

## Rebuilding the application

Use the matching public Meridian application source tag or commit published alongside the APK. The shared libraries are delivered inside the APK, rather than as a facility to modify an installed app in place. Build a compatible phone debug variant in the matching source tree with the Android SDK and Gradle wrapper. Pass the local library paths above for OpenAL/Oboe; use a modified AAR for FFmpegKit. Run the phone module's assemble debug task, inspect the resulting APK for lib/arm64-v8a/libmediatool_spatial.so, libphonon.so and the FFmpeg libraries, and install your independently signed debug build on a test device. A test build cannot replace a differently signed release in place. Do not erase a user's data to test a relink. Use a separate test device or emulator with the appropriate ABI. License terms permit modification for one's own use and reverse engineering for debugging those modifications as required. No redistribution permission is implied for unrelated third-party material beyond its own license.

The Java plugin bridge in Meridian Music does not contain the five-mode rendering engine or these new room assets. The host and plugin must be paired. This guide does not cover unrelated legacy MPK libraries.


## Android library naming (Meridian modification)

The upstream Java and native code for FFmpegKit is unchanged. To coexist with a separately
loaded FFmpeg 4.2.2 plugin, the host packaging script isolate_ffmpeg.py changes five ELF
module names in the dynamic string table, including references from other libraries:
avcodec, avformat, avutil, swscale and swresample become mmcodec, mmformat, mmutil,
mmscale and mmresample. There is no new codec or change to a DSP routine. The JAR's
manual-library loading path only applies to SDK <21, below the app minimum (26).
Keep the naming step when replacing the AAR. The original FFmpegKit source and all 33
source dependencies from the selected upstream recipe are listed in codec-sources.tsv.
Source-only copies omit unrelated targets, credentials, binary artifacts and examples.
Use the pinned upstream URL and original digest for optional test data and other targets.

Before release run package_sources.py with a destination directory and then
verify_distribution.py on that directory and the exact APK/MPK. Keep the two zip files
and spatial-sources.sha256 together with the corresponding version of the APK.
