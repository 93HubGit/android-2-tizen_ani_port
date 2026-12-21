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

The implementation is received from the frozen predecessor snapshot at
`af188c7e581e71fdb0599ac6962f1a7269f36101`. Each imported Git blob, original byte hash,
destination and adaptation is recorded in `UPSTREAM.json` and the application's
extension provenance receipt. The source API comes from Mihon/Tachiyomi/Aniyomi;
the RxJava bridge credits TachiyomiEH/SY. These components use Apache License 2.0;
the unchanged licence text is in `upstream/LICENSE-Apache-2.0.txt`. The combined
Anilife application remains under its root GPL-3.0 licence.

Both hosted application unit suites cover source calls and cancellation with
synthetic sources. They do not establish Android DEX execution, live source
availability, image transformations or device performance. Testers qualify those
on the eventual signed candidate.
