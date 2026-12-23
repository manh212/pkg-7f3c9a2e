# Meridian Music – spatial audio: separate terms, notices and relinking

These notices are specific to the spatial audio module. The host's general Apache-2.0 notice does **not** relicense bundled data or libraries. The four adapted ASH recordings below are for noncommercial use. This distribution of Meridian Music with those assets is noncommercial. Before other uses, independently obtain permission covering the proposed use from the applicable rightsholders. No restriction on unrelated code is implied.

## Room and environment assets

The paths below are relative to the module's assets directory in the APK. The corresponding source location is meridian-spatial/src/main/assets. Each .brirgz is gzip-compressed PCM WAV. Compression does not change the license. The companion spatial-assets.tsv lists the SHA-256 of each shipped file, the decoded WAV hash for room files and identifiers for the applicable terms.

### ASH Listening Set — four adapted room recordings only

Credit: Shanon Pearce, Audio Spatialisation for Headphones (ASH) Listening Set, and the original measurement institutions named below. Source, measurement information and original project credits:
https://github.com/ShanonPearce/ASH-Listening-Set
https://github.com/ShanonPearce/ASH-Listening-Set/wiki/Room-and-Measurement-Summary

The following four adapted files remain under Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International (CC BY-NC-SA 4.0), not Apache-2.0. Retain attribution, identify modifications, provide the license and share adaptations under the same or a compatible license. Do not impose additional restrictions or effective technological measures that restrict exercise of the licensed rights. Use for commercial advantage or monetary compensation is not granted by this notice. No endorsement is implied.
https://creativecommons.org/licenses/by-nc-sa/4.0/
https://creativecommons.org/licenses/by-nc-sa/4.0/legalcode.en
licenses/ash_listening_set_CC_BY_NC_SA_4.txt

Source files are identified by comparing their PCM samples with those in the MediaTool 1.3.3 input. Paths below are in the ASH Listening Set tree at:
https://github.com/ShanonPearce/ASH-Listening-Set/tree/472cfa08166a579df786f8b3041d6f58ba8bd1dc

- brir/ash_auditorium_berlin.wav.brirgz — R10, Auditorium 3, TU Berlin; HeSuVi/hrir/_Room_Auditorium_3_More_Reverb.wav
- brir/ash_ilmenau_tv_hall.wav.brirgz — R19, TV Studio, TU Ilmenau; HeSuVi/hrir/_TV_Studio_More_Reverb.wav
- brir/ash_wdr_broadcast_hall.wav.brirgz — R11, Small Broadcast Studio, WDR Broadcast Studios; HeSuVi/hrir/_Small_Broadcast_Studio_More_Reverb.wav
- brir/ash_surrey_seminar_hall.wav.brirgz — R14, Seminar Room, University of Surrey; BRIRs/R14/BRIR_R14_C2_True_Stereo.wav

Modifications in the supplied MediaTool renditions include level adjustment, 16-bit PCM, renaming and gzip packing. The first three are 14-channel, 48 kHz, trimmed to 43,200 frames; the Surrey four-channel source was converted from 44.1 kHz to 48 kHz. The supplied renditions are used as-is in this integration. No ASH Toolset program code is included.

### Aachen Impulse Response (AIR) Database 1.4

Copyright (c) 2011 RWTH Aachen University, Institute of Communication Systems and Data Processing (IND), Marco Jeub. MIT license in licenses/RWTH_AIR_1.4_MIT.txt.
https://www.iks.rwth-aachen.de/forschung/tools-downloads/databases/aachen-impulse-response-database/

- brir/air_aachen_lecture_hall.wav.brirgz — Lecture room.
- brir/air_aachen_stairway_hall.wav.brirgz — Stairway.
- brir/air_aula_carolina_cathedral.wav.brirgz — Aula Carolina, Aachen.

Four-channel, 48 kHz adaptations with selected responses, alignment, length/level adjustments and conversion to 16-bit PCM. The source measurement files, not the institute, are the basis for these renditions.

### Four previously distributed room responses

These four WAV payloads are unchanged from Meridian Music 1.2.4; only the transport encoding differs. Related true-stereo preparation and credits: https://github.com/M0Rf30/easyeffects-presets#impulse-responses

- brir/wdr_control_room_ku100.wav.brirgz — WDR Control Room 1, Neumann KU100, Stade, Bernschütz and Rühl (2012), TH Köln. True stereo from BRIR_CR1_KU_ROTM_L and _R. CC BY-SA 3.0. https://audiogroup.web.th-koeln.de/wdr_irc.html
- brir/ku100_anechoic_stereo.wav.brirgz — Neumann KU100, HRIR_CIRC360, Bernschütz, TH Köln. True stereo conversion. CC BY-SA 3.0. https://audiogroup.web.th-koeln.de/ku100hrir.html
- brir/fabian_studio_stereo.wav.brirgz — FABIAN HRTF (TU Berlin), Brinkmann et al., JAES 2017. True stereo conversion, 44.1 to 48 kHz. CC BY 4.0. https://depositonce.tu-berlin.de/items/bff6568a-5735-4ebc-b3fa-ac10707b7beb
- brir/binaural_listening_room.wav.brirgz — synthetic binaural room, M0Rf30/easyeffects-presets, MIT, copyright (c) 2018 Matteo Iervasi. See licenses/easyeffects_presets_MIT.txt.

https://creativecommons.org/licenses/by-sa/3.0/
https://creativecommons.org/licenses/by/4.0/

### 18 sound effects

- env_sfx/footstep_hard_1.wav through footstep_hard_4.wav: excerpts from “Footsteps, Shoe on Parquet”, Joseph Sardin / BigSoundBank, released under CC0. https://bigsoundbank.com/footsteps-shoe-on-parquet-s0376.html and https://creativecommons.org/publicdomain/zero/1.0/
- The other fourteen env_sfx files are original effects supplied by the Meridian project owner for this distribution. They are individually identified as owner-supplied in spatial-assets.tsv. The CC0 statement above does not apply to them.

## Native and application components

The package uses OpenAL Soft 1.23.1 (copyright the OpenAL authors), statically linked into libmediatool_spatial.so. This library and its use are covered by the GNU Library General Public License, version 2 or any later version. See licenses/openal-soft-1.23.1-LGPL.txt. OpenAL Soft source: https://github.com/kcat/openal-soft/tree/1.23.1
The embedded default HRTF is derived from KEMAR measurements by Bill Gardner and Keith Martin, copyright 1994 MIT Media Laboratory. https://sound.media.mit.edu/resources/KEMAR.html

FFmpegKit maintained 8.1.7, dev.ffmpegkit-maintained:ffmpeg-kit-full, uses the non-GPL-variant Android artifact. The wrapper is LGPLv3; the packaged FFmpeg n8.1.2 identifies its license as LGPL version 3 or later. See licenses/ffmpegkit_LGPL3.txt and licenses/GPL-3.0.txt. The underlying codecs have their own terms, including attribution and source obligations. See licenses/codec-notices.txt. https://github.com/ffmpegkit-maintained/ffmpeg/tree/v8.1.7 and https://ffmpeg.org/legal.html

For LGPL components, modification for the recipient's own use and reverse engineering for debugging such modifications are permitted as required by the applicable license. Corresponding source, relink materials and build instructions for a distribution accompany its matching release, not just the latest branch. See SPATIAL-RELINK.md in the repository's meridian-spatial directory and the matching companion at the same download location as the APK. Rebuild with a compatible modified library and sign the resulting test build with your own signing identity. No producer signing credential is required or included.
https://103.161.173.225/api/v1/distribution/file/meridian-codec-sources.zip
https://103.161.173.225/api/v1/distribution/file/meridian-spatial-relink.zip

- Steam Audio SDK 4.8.1, Valve Corporation. Apache-2.0 and applicable bundled terms: licenses/steam_audio_apache_2.txt and licenses/steam_audio_4_8_1_third_party.txt. Includes the applicable CIPIC HRTF credit, copyright (c) 2001 The Regents of the University of California. Source: https://github.com/ValveSoftware/steam-audio/releases/tag/v4.8.1
- Oboe 1.9.3, Google, Apache-2.0. licenses/oboe_apache_2.txt. https://github.com/google/oboe/tree/b15f5e39c01a7ada306d959e5129620b145fb8b4
- PFFFT, based on Julien Pommier's implementation: licenses/spatial_pffft.txt and licenses/audio_analyzer_pffft.txt. https://github.com/marton78/pffft
- libebur128 and queue.h: licenses/audio_analyzer_libebur128.txt and licenses/audio_analyzer_queue.txt. https://github.com/jiixyj/libebur128
- Android NDK libc++: licenses/ndk-libcxx.txt.
- Microsoft ONNX Runtime for Android 1.29.0: licenses/onnxruntime_MIT.txt and licenses/onnxruntime_notices.txt.
- Google LiteRT 2.1.6: licenses/litert-license.txt and licenses/litert-notice.txt.
- Smart Exception Java and Common 0.2.1, Taner Sener, BSD-3-Clause: licenses/smart_exception_BSD.txt.
- AndroidX, Compose, Media3, Kotlin, kotlinx.coroutines and OkHttp: Apache-2.0; see licenses/oboe_apache_2.txt for the license text. Retain the notices supplied with the corresponding dependencies.

## Optional downloads, not bundled assets

SADIE II HRTF: Cal Armstrong, Lewis Thresh and Gavin Kearney, AudioLab, University of York, copyright 2018 University of York, Apache-2.0. https://www.york.ac.uk/sadie-project/database.html and https://doi.org/10.3390/app8112029
Separation and enhancement models are retrieved separately. Follow the terms of the selected model and revision; the runtime license does not grant rights to model weights. The source package identifies jackjiangxinfa/demucs-onnx (Apache-2.0), gyoom-sa/UVR-MDX-LiteRT (MIT), and MossFormer2_SE_48K / TigreGotico/audiosronnx-mossformer2 (Apache-2.0). Do not add the model binaries to this package under these notices.
