# Package

Android application source and build configuration.

## Install

Install and update through the approved distribution channel. Android 8 or later is required.

## Documentation

- [Application notes](differences.md)
- [Device administration](docs/device-license-management.md)
- [Community forum](docs/forum.md)
- [Support setup](docs/support-feedback.md)
- [Account and data migration](docs/vps-migration-inventory.md)
- [Guided photo](docs/guided-photo.md)
- [Offline Vietnamese spelling](docs/offline-vietnamese-spelling.md)
- [Experimental standalone SODA dictation](docs/offline-soda-dictation.md)

## Development

Use the [work templates](docs/work-templates.md) for feature approval, interface review, regression reports, CI evidence, phone checks and delivery.

Read [CONTRIBUTING.md](CONTRIBUTING.md), [agent instructions](AGENTS.md) and [interface guidelines](docs/ux-guidelines.md). They define approval, source review, direct VPS publication from kich-hoat and CI requirements. GitHub Actions handles checks, relevant tests, builds, signing and dev publication. Device testing is performed by the owner.

## Online voice processing

Screen and Camera share one online voice profile and microphone pipeline. Screen uses a single projection session for narration, questions and optional control on Android 14 or later. Control requires both checkboxes. The microphone sends filtered speech or digital silence without mixing in other apps. It uses the [WebRTC AEC3 Android library](https://github.com/Enaium/webrtc-aec3-kmp) and the [Silero VAD model](https://github.com/snakers4/silero-vad) (Git blob f3aa68d990e039c19832edc9c04f79e473bf71b3). The model is packaged with its MIT license in talkback/src/main/assets/online-assistant. The existing ONNX runtime is shared with dictation. No offline assistant installation is needed.

## License and attribution

This software incorporates work from Google TalkBack, BackTalk and SandFly. Required copyright and license notices remain with the source code.

The application is proprietary software distributed commercially by its owner; it is not released under the Apache License 2.0.

Third-party open-source libraries, models, and assets remain under their respective licenses and copyright notices. See the [spatial notices](meridian-spatial/SPATIAL-NOTICES.md) and [source and relink guide](meridian-spatial/SPATIAL-RELINK.md) for LGPL components (OpenAL Soft, FFmpegKit/FFmpeg) and third-party audio asset terms (remove or replace the four CC BY-NC-SA 4.0 ASH recordings before commercial distribution).

The emoji names are from the [Unicode CLDR](https://cldr.unicode.org/) and the Unicode emoji data, copyright Unicode, Inc., used under the Unicode License v3, which is in `utils/src/main/assets/emoji_names/LICENSE`.


Dictation recognizes speech locally with the Vietnamese Zipformer model (`sherpa-onnx-zipformer-vi-30M-int8-2026-02-09`) run via ONNX Runtime and bundled in the Offline Dictation package from [Hugging Face](https://huggingface.co/csukuangfj2/sherpa-onnx-zipformer-vi-30M-int8-2026-02-09) for use immediately after package installation, or online through Rambler live transcription and Gemini.
