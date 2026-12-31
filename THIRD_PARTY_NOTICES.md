# Third-Party Notices

This project (`LocalAudioPlayer`, brand **澄音 / Chengyin**) is licensed under
**GNU GPL v3 only (GPL-3.0-only)** — see [`LICENSE`](LICENSE). The complete
third-party component list, copyright notices, license texts and the
corresponding-source location for `usbdac` are in [`NOTICE`](NOTICE).

Key points:

- **usbdac 0.2.6** — GPL-3.0-only (upstream https://github.com/johnneerdael/usbdac).
  Unmodified AAR: `local-maven/dev/usbdac/usbdac/0.2.6/usbdac-0.2.6.aar`
  (SHA-256 `2bbce2fd2053e10df6a673b798245039d3b5f4285d6eaa58a99a50fe860b8fd5`).
  Corresponding source archive (upstream tag `v0.2.6`):
  `third_party/usbdac-0.2.6-source.tar.gz`
  (SHA-256 `C91278FDE674F00A7A8615F9FA5740D7EC0B8904C216B29C972FACE34E0A8530`).
- **dr_flac v0.13.5** — Public Domain (Unlicense) / MIT-0; see `NOTICE`.
- **Oboe 1.11.2**, **AndroidX Media3/Room/Compose**, **Kotlin**, **coroutines**,
  **Gradle wrapper** — Apache License 2.0; text in `licenses/Apache-2.0.txt`.
- **libc++_shared.so** — Apache License 2.0 WITH LLVM-exception.
- Optional online metadata providers (iTunes Search, LRCLIB) receive only text metadata; see `NOTICE` and `README.md`.

Personal content is not included in the intended public distribution; local-only unreviewed equalization catalogues are excluded from distributable package assets.

Native codec source components (see docs/CODECS.md for build options and archive paths)
- FFmpeg 9.1, FFmpeg contributors, LGPL-2.1-or-later for the intended limited build.
  See licenses/ffmpeg-9.1-COPYING.LGPLv2.1.txt and the upstream source notices.
- WavPack 5.9.0, Copyright (c) 1998 - 2025 David Bryant, BSD-3-Clause.
  See licenses/wavpack-5.9.0-COPYING.txt for full conditions and disclaimer.


## Offline equalization data (legal provenance)

Offline equalization data, legal provenance
Reviewed 736 parametric profiles: AutoEq, https://github.com/jaakkopasanen/AutoEq
Fixed revision 7ae0f56d53074872b028649617a22bbb4232feb7, results/oratory1990. MIT license.
Copyright (c) 2018-2022 Jaakko Pasanen. Original measurements remain attributed to their authors.
See LICENSE.txt. The 736 profiles are verified against the upstream parameter files; presentation labels may be neutral.
The two additional local QA catalogues (8,850 and 20,659 entries) are not authorized for public redistribution by this record. They are excluded from ordinary distributable APKs and enabled only by an explicit local-only QA option. Do not upload these files or private QA builds.
