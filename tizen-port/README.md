# Anilife-Tizen: standalone runtime milestone 0.2.0

Unofficial port targeting Samsung UN55U8000FDXZA / Tizen 9.0. Upstream Anilife Community contributors; GPL-3.0-only. Upstream baseline e71a9421d5c56d514ab5cafd35ca5d7f42a62593 (2.0.0-beta.1). This new Tizen implementation is GPL-3.0-only; upstream notices and licence remain intact. Original interface and generated diagnostic assets. Source and build instructions are in this directory; no upstream logo or third-party films bundled.

## Actual upstream audit
- app/src/main/java/com/anilili/data/extensions/SourceSession.kt (blob 4f91085734a74b9cc74cd8596762cf9bf0e9fd64): calls getInfo, search, getDetail, getEpisodes and getVideoSources. SourceMethod capability checks; JSON and typed native invocations. The port implements a bounded subset of those calls for anime.
- CloudStreamCatalog.kt (5f78f9786c5b1b28da8a53ca0fe2e2c99ddef033): maps search results, opaque title/unit locators, sub/dub choices and source lists. The Tizen adapter retains these boundaries, but uses catalogue-owned local IDs, not Android plugin request locators.
- CloudStreamVideo.kt (589740916c7d187f62dd9df4212c5e5ed83187f3): typed link/subtitle/DRM/parts/audio carriers. This milestone supports direct subtitle URLs but rejects the other advanced capabilities rather than silently dropping headers or circumventing access controls.
- SourceSessionController.kt (03c5be64dd5e7b887b691226eddea0f84e6972f6): session authority, route cancellation, resource access and settings. Port implements session closure, bounded response reading and stale UI result suppression, NOT full installed-extension authority or isolation.
- NativeProviderParsers.kt (745a45f81beb66fc77e3015a8e813f91af84777c): native episode availability model. Port maintains explicit per-title sub/dub inventories.
- CloudStream and Mihon Android plugin binaries, Android JNI QuickJS bridge, Media3 and Compose cannot run as-is in the Tizen web runtime. No dynamic code execution or extension installation yet. Individual provider authorisation and API compatibility must be assessed before porting. This milestone does not transfer upstream provider-specific endpoint or extraction code.

## Try on TV
Run node --test tizen-port/tests/*.test.cjs, then python3 tizen-port/build.py from repository root (Python 3, ffmpeg/libx264; no paid SDK required for unsigned ZIP packaging). Download CI artifact, extract the WGT, and sign/install on the TV with Apps2Samsung. USB/tablet only needed for installing updates. No external runtime device required. The bundled generated clip tests HTML5; imported media uses AVPlay when present. Device testing required for actual codecs, HLS/DASH, focus, signing and network CORS. No DRM, special headers or account integration yet.

## Authorised catalogue adapter
Choose Catalogue and supply an HTTPS endpoint hosting a JSON document in the shape below. It must permit the TV web origin under its CORS policy; redirects and credentialed requests are intentionally not supported. The sample URLs are illustrative, not live streams. The service must be authorised to provide the media. No commercial streaming service required.

```json
{"version":1,"name":"My authorised catalogue","titles":[{"id":"series1","title":"Example title","episodes":[{"id":"ep1","number":1,"title":"Episode 1","category":"sub","sources":[{"id":"server1","label":"Server 1","container":"mp4","url":"https://example.org/episode1.mp4"}]}]}]}
```

## Next milestones
Port vetted provider APIs using the session contract; add AniList matching and metadata, persisted preferences/history, expanded AVPlay and styled ASS support. A signed, functioning full Anilife replacement is not yet delivered. Third-party provider rights and terms are independent of the GPL. No login credentials stored or sent by this milestone.

## Tessel integration (2026-12-22)
Based on Tessel by Patrick, https://github.com/PatrickSt1991/tessel-tizen-tv

Source: Tessel commit 473b02440508eaf496850f950820fe15b19b552d, tizen-app/js/player.js.
Modified excerpts: SRT/WebVTT and ASS event parsing, overlapping-cue scan, AVPlay track inventory and seek clamping; adapted in web/tessel-cues.js. Tessel copyright and unmodified NOTICE are included in the WGT. Tessel code is GPL-3.0-or-later with section 7 terms; the combined port remains GPL-3.0-only. Distinct name and icon; no send relay or Tessel hosted services. The port uses the existing Anilife player shell and Tessel-derived components, not Tessel's entire player UI or backend.

Direct playback only. AVPlay embedded audio/text tracks are offered when firmware reports them. External UTF-8 SRT, VTT, ASS/SSA cues render in a text overlay synced to media time, with overlapping lines. ASS is plain-text only (no libass/JASSUB effects, fonts, drawings or positioning); no container extraction for unsupported embedded tracks. CORS and direct HTTPS are required; no redirects, cookies or custom headers. No transcoder, send relay, companion device or mandatory streaming subscription. Samsung firmware still determines codec/track support.

To test, open the bundled diagnostic clip and choose English diagnostic under Subtitles; cues change at 3, 8 and 15 seconds. Seek across boundaries and pause to test timing. For imported authorised catalogue sources, optionally add `"subtitles":[{"label":"English","format":"vtt","url":"https://example.org/episode1.vtt"}]` to a source entry. The URL is illustrative. Audio track switching and native embedded subtitles require a suitable direct stream and real TV verification. The WGT is unsigned; Apps2Samsung signs/installs it.

## 0.2.1 remote-control fix
Playback track selectors are now cycling buttons: OK changes the track, left/right moves focus. No native HTML dropdown on the playback screen. A shared action dispatcher suppresses duplicate click/OK/media-key events within 300 ms and ignores held-key repeats. Position readout helps test actual seek distance. Hardware confirmation remains necessary.

## 0.2.2 HTML5 seek synchronisation
Capture playback position before pausing, permit decoder pause to settle, assign exactly one absolute seek target, and wait for seek completion before resuming. Paused playback stays paused; pending seeks are protected against overlap and cancelling playback clears callbacks. Native AVPlay path unchanged. TV validation required.


## Automated release QA
The release workflow builds the WGT, unpacks it, serves its real contents over a loopback HTTP server (including byte ranges), and runs a pinned Playwright suite in Chrome. It exercises actual H.264/AAC playback, remote-like Enter/arrow navigation, playing and paused ±10 second seeks, one real seeking event per command, VTT overlay rendering and clearing, focus escape from subtitle controls, and browser runtime errors. This is integration testing, not an AVPlay or Tizen firmware emulator. A failure prevents releases from being published. QA report JSON, screenshots and Playwright trace are retained as the Actions artifact named Anilife-browser-QA, including on test failures. A separate non-gating runner capability probe reports whether /dev/kvm exists for future Samsung TV emulator evaluation.

Run locally: build.py, extract the WGT to a temporary directory, install Playwright 1.56.1 and have Google Chrome available, then run `node tizen-port/qa/browser.cjs /path/to/extracted-wgt /path/to/qa-results`. QA_BROWSER_CHANNEL can override the Chrome channel. For real TV or emulator testing, Samsung Tizen SDK and a supported runtime are still required; no credentials or runtime server are bundled. Future device-farm tests must use a securely authorised connection, not expose the TV's SDB port to the internet.
