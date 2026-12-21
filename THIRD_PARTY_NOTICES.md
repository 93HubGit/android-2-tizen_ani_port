# Third-party notices

Anilife is distributed under the GNU General Public License, version 3, in
[LICENSE](LICENSE). Third-party components retain their own licences and original
copyright notices. This document does not claim ownership of third-party work.

## Received source runtimes

- **CloudStream source runtime:** received from
  [recloudstream/cloudstream](https://github.com/recloudstream/cloudstream),
  version 4.8.0, revision `3796406e636356f556c16e04e1da4e37d6a19038`. Its GNU GPL
  licence and original per-file notices are retained. Exact original and adapted
  file hashes are recorded in [cloudstream-runtime/UPSTREAM.json](cloudstream-runtime/UPSTREAM.json).
- **Comics source API and RxJava coroutine bridge:** derived from
  Mihon/Tachiyomi/Aniyomi APIs and the TachiyomiEH/SY bridge under Apache License
  2.0. Original source provenance, file hashes and adaptations are recorded in
  [mihon-runtime/UPSTREAM.json](mihon-runtime/UPSTREAM.json) and the app's extension
  provenance receipt. The complete Apache licence text is retained in
  [mihon-runtime/upstream/LICENSE-Apache-2.0.txt](mihon-runtime/upstream/LICENSE-Apache-2.0.txt).
- **HLS playlist parser portions:** Copyright (C) 2016 The Android Open Source
  Project, Apache License 2.0. The original header remains in the received
  `HlsPlaylistParser.kt` and is also bundled as `cloudstream-AOSP-NOTICE.txt`.
- **Levenshtein implementation:** Copyright (c) 2026 Konstantin Tskhovrebov, MIT
  License. Its complete original notice remains in `Levenshtein.kt` and is also
  bundled as `cloudstream-MIT-NOTICE.txt`.

## Native and compression components

- **QuickJS:** Copyright (c) 2017-2021 Fabrice Bellard and Copyright (c) 2017-2021
  Charlie Gordon, MIT License. Source version, archive, patches and file hashes
  are in `app/src/main/cpp/quickjs/UPSTREAM.json`; the original licence is bundled
  as `quickjs-MIT.txt`.
- **OkHttp compression integration and Android Zstandard wrapper:** Apache
  License 2.0, with original attribution in `compression-NOTICE.txt` and complete
  text in `compression-Apache-2.0.txt`.
- **Brotli decoder:** MIT License, including the original notice in
  `brotli-MIT.txt`.
- **Zstandard native source:** BSD 3-Clause License, including the original
  notice in `zstd-BSD-3-Clause.txt`. Its source identity is distinct from the
  Android wrapper/binary. Exact versions and source/notice hashes are recorded in
  [mihon-runtime/COMPRESSION.json](mihon-runtime/COMPRESSION.json).

## Font

**Inter:** Copyright (c) 2016 The Inter Project Authors
(https://github.com/rsms/inter), SIL Open Font License 1.1. The original notice
and full licence are bundled as `inter-OFL.txt`.

## Distribution and extension packages

The reviewed **ARTE v46** extension is published by **aslafy-z**, Copyright (c)
2026, under the MIT License. Its exact full licence is included as
`aslafy-z-cloudstream-plugins-MIT.txt`. The release default pins the separately
downloaded package bytes and its published source revision
`6996c125b2d5ec94e3d61809b0222660044d3f60` from
[aslafy-z/cloudstream-plugins](https://github.com/aslafy-z/cloudstream-plugins).
The package is not bundled into Anilife's APK. This selection does not approve
other packages or versions from that repository, or grant rights to media.

The APK includes this notice under `assets/legal/THIRD_PARTY_NOTICES.txt` and the
referenced licence texts under `assets/licenses/`. A source distribution retains
the runtime receipts, complete received source and original per-file notices.
The release CycloneDX inventory identifies additional dependency artifacts;
those dependencies retain their own licences.

Downloaded extension packages have their own publisher, source and licence
information. Installing a repository does not transfer its authorship or grant
Anilife ownership of its packages. The app's source and runtime notices do not
relicense third-party extensions or media.
