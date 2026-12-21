# Comics extension source API

This module contains the pinned Mihon/Tachiyomi Comics source interfaces, models and
legacy RxJava coroutine bridge needed by the native extension host. It does not
initialize sources at application startup or create another library, profile,
credential store or reader UI.

This is currently a partial API import, not a claim that every extension or library
version can execute. HTTP sources and helpers retain the existing private transport,
encrypted preferences and original coroutine owner. Cookie removal targets only the
current package/profile; a global platform CookieManager is deliberately unavailable.
Plugins needing direct platform-cookie access need a compatible private browser path.
Native APK inspection, explicit approval, source discovery and registry/runtime/reader
wiring must be accepted before the app advertises executable Mihon support. A repository
declaration alone does not establish compatibility or trust. No shared HTTP cache,
headless challenge solver or unbound application network is introduced.

The private client includes the named interceptors checked by current source
libraries. Its Cloudflare interceptor retains the original owner and cookies,
closes explicit challenge responses, and returns a constant browser-verification
reason. Detection uses Cloudflare's documented
[`cf-mitigated: challenge` header](https://developers.cloudflare.com/cloudflare-challenges/challenge-types/challenge-pages/detect-response/).
Verification remains an interactive browser operation where the source supports
one. Repository declarations still do not establish binary or live-source compatibility.

The legacy `AppInfo` API reports Anilife's actual installed version through the
original guarded source application. It retains the published object/instance
method ABI; detached or retired visits cannot borrow a global application.
The declaration contract is pinned in the
[producer's public stub](https://github.com/keiyoushi/extensions-source/blob/820900c9c92be940a732b883646c1b0fa183b29c/stub/src/main/java/eu/kanade/tachiyomi/AppInfo.kt).

Brotli and Zstd dependencies match the host's OkHttp version. Native codec
architectures/alignment, original notices and native-source CycloneDX accounting
are verified by the APK/release tooling; `COMPRESSION.json` records provenance.
Host fixtures exercise gzip/Brotli decoding and decoded-byte limits. Android
native codec execution and live sources still require tester qualification.

The implementation is received from the frozen predecessor snapshot at
`af188c7e581e71fdb0599ac6962f1a7269f36101`. Each imported Git blob, original byte hash,
destination and adaptation is recorded in `UPSTREAM.json` and the application's
extension provenance receipt. The source API comes from Mihon/Tachiyomi/Aniyomi;
the RxJava bridge credits TachiyomiEH/SY. These components use Apache License 2.0;
the unchanged Apache licence text is in `upstream/LICENSE-Apache-2.0.txt`. Its
repository-specific integration note describes Anilife; `UPSTREAM.json` records
that explanatory-note adaptation without changing the original source hashes. The combined
Anilife application remains under its root GPL-3.0 licence.

Both hosted application unit suites cover source calls and cancellation with
synthetic sources. They do not establish Android DEX execution, live source
availability, image transformations or device performance. Testers qualify those
on the eventual signed candidate.

The app's `extensions/native-defaults.json` is a shipped release selection of
exact reviewed MangaDex and Webtoons APKs, including signing certificates,
artifact hashes, Android requirements and original source declarations. The
existing background installer initializes eligible profiles without replacing
live repository catalogs, newer user-installed code, removed packages or saved
choices. The APKs are downloaded through the normal bounded staging owner;
they are not bundled in this SDK. Optional content modes keep their own settings.
Repository additions and newer versions outside this immutable selection still
require normal review. Hosted static inspection compares the selection with
actual signed APKs; tester acceptance on the exact signed candidate is required
before release. Source declarations are not a count of working websites.
