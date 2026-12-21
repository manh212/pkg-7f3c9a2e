# Spatial library for Music

This is an internal Android library in the phone flavor, not another app.
The companion MPK checks both the non-exported editor and the host player
bridge before switching away from the legacy menu. Only full-mix and BRIR
process one local song directly. Multiple layers, multi-speaker and environmental
scenes are assembled in the editor; return the exported result to the queue.
The module does not request a microphone, projection or standalone recorder.

## Build the paired components

Use the host wrapper `./gradlew assemblePhoneDebug` and separately
`./gradlew :meridian-spatial:testDebugUnitTest`. Check the final APK with
`python3 meridian-spatial/check-apk.py build/outputs/apk/phone/debug/meridian-phone-debug.apk`.
The companion plugin build uses its existing Store workflow. Its older FFmpeg
4.2.2 ABI is not interchangeable with the host FFmpegKit ABI. Keep the two
loaders separate, and validate both playback orders on a physical ARM64 device.

`litert-payload.gradle` resolves both LiteRT AARs at 2.1.6 and checks both
hashes. They have identical manifests, ProGuard rules and resource symbols.
Use the original API AAR normally, and extract only the second JAR and
two ARM64 libraries to avoid importing its duplicate namespace. No global
manifest or namespace checks are disabled. `pinned-spatial.cmake` predeclares
the hashed source archives before invoking the original CMake sources.

## Input fingerprint

The supplied MediaTool archive (c34b2b26cf17e893377ed880c452ca75b9c655e7)
has SHA-256 72a40657bc4c0e4354da7525f6ee919685435c52ff43d04f3ef0e4d2c8a26255.
ORIGINAL.sha256 covers imported files byte-for-byte, relative to the library.
All original core/spatial files, native sources, native data and assets are
unchanged. HrtfSelectionTest creates a temporary directory with Files.createTempDirectory
for Kotlin 2.4 compatibility; all assertions are unchanged. Diagnostics omit the three recorder status fields, since the
recorder is not part of this library. Unrelated editors and the original
app-wide stale cache cleaner are not installed. The media engine references
its original Media3 compression helpers; they do not add an editor screen.

The original CMakeLists links OpenAL Soft 1.23.1 and Oboe 1.9.3 statically.
The reviewed archive SHA-256 values were respectively
dfddf3a1f61059853c625b7bb03de8433b455f2f79f89548cbcbd5edca3d4a4a
and bc605cc0cee75126ab22443a4b4eb3d2b69d0bdc3caf07450659a11798fcb4a1.
Use openalSrc and oboeSrc for verified unpacked sources. The original Steam
Audio library is 05b953634ad38fb6b1307cadd4d3be78e61c07205e38db958789ca14f4c70487
before stripping. Only ARM64 is targeted. NDK r27 requires explicit support
for flexible page sizes in our two compiled libraries.

## First use

MmOriginalSpatial.initialize reads the legacy meridian_music preferences only
for an empty destination. A fresh install starts OFF. Matching room, EQ,
layer and motion settings are mapped by meaning. The application-specific trajectories,
hiss protection, unsupported EQ presets and legacy stereo/HOA behavior are
not represented as equivalent DSP. Their original values remain untouched.
A previous default Demucs four-stem download is imported asynchronously by
copying, validating length and SHA-256, then atomically linking a new private
temporary copy into place if the destination does not exist. The source is
never modified. Missing space or a filesystem without hard links leaves the
old file intact. No model weights are bundled.

## Verification and distribution

Use the original test groups covering spatial processing and stem separation,
the migration tests, and the six native tests via test-host-cpp.sh with a
precreated scratch output directory. The included instrumentation sources
require a separate, disposable Android ARM64 test installation. They are not
proof of device playback or acoustical identity. Validate minification,
the MPK classloader, provider, service return, notification, decoder and
concurrent playback lifetimes in the integrated host before distribution.

Distribution must include all applicable attribution, licenses and any required
corresponding source or relink materials. The original notices alone are not a
complete list of integrations. Check restrictions on redistribution separately.


## Android library naming (host modification)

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

## Capability and model contract

Music checks the internal component, player constructor, and a versioned SHA-256
fingerprint of the exact StemModelRegistry.kt before enabling the editor. The
original service and direct multilayer separation run only in the host. With
an older host, Music can replay previously generated PCM but does not infer
new tracks using the old Java separator or a user-selected arbitrary ONNX.

The five original configurations refer to four weight files. Two and four
stem Demucs share one pinned file, not one output layout. Fresh two-stem
selection is UVR MDX-Net, four-stem selection is Demucs. In the multilayer
editor, automatic mode prefers downloaded SCNet, Demucs 4, Mel-Band, UVR,
then Demucs 2 as in the source. An explicit multilayer choice is also shown
when opening the download page. It must never silently resolve to another
model. If the official URL requires access, import the matching original
file using the Android document picker. The selected ID, size and SHA-256
must all match. Imports use a temporary file and never overwrite a weight
file or an older separation. No model weights or credentials are shipped.

Steam Audio is stored losslessly compressed as distribution/libphonon.so.xz.
This is the same pinned input as in the package repository. Gradle runs the offline
prepare_steam.py before the native build; run it manually before standalone
CMake, ORIGINAL.sha256 verification or packaging the relink companion.

## the application's manual EQ controls

The application adds a ten-band manual profile using the existing MediaTool parametric
filter bank. The original parser, factory coefficients, JNI signal-processing
algorithms, and AI model registry are not changed. The native bank accepts
twelve filters: ten manual or ten AutoEQ filters, plus existing bass/treble
shelves. Choosing a factory preset or AutoEQ disables manual EQ without erasing
the last ten gains. All compatible preview and export paths resolve one profile.
The standard player applies it to unrendered local files, even with 3D off.
A completed scene render is not processed with the EQ and transport a second time.
Network / legacy decoders do not receive the profile. Pitch and speed use the
original independent Media3/AudioTrack parameters on the compatible path.

ORIGINAL.sha256 still records the upstream inputs. The application changes the
configuration, preview and render routing files to pass the manual profile
through; this is not byte-for-byte parity for those files. Kit weights and the
core native filter implementation should still match the recorded inputs.

## Global queue integration (transport contract v3)

The MusicSpatialPlayer capability must be present on both APK and MPK. The
settings activity reads an app-private snapshot and never starts a parallel
player. The Music service owns audio focus, media buttons, seek, notifications
and track transitions. Preset/parameter edits use SoundstagePreferences; scene
topology changes capture the playhead and reopen only the current queue item.

Full Mix and BRIR still use Media3 and the original binaural processor. The
multilayer engine uses indexed outputs of the selected exact model or a
confidently matched old local split. Missing splits leave the track playing
dry until explicitly separated. Multiple speakers reuse the same decoded PCM
with independently positioned sources. The room adapter uses the original
Steam Audio engine and the room layout store. Room playback has no native
tempo or pitch processing, and preserves those settings for the other modes.
Only the room path may use bounded preparation of the selected uncached
online track; unsupported streams continue through their usual player. A
request generation prevents late work from overriding a newly selected track.
