# Anilife-Tizen: standalone runtime milestone 0.1

Unofficial port targeting Samsung UN55U8000FDXZA / Tizen 9.0. Upstream Anilife Community contributors; GPL-3.0-only. Upstream baseline e71a9421d5c56d514ab5cafd35ca5d7f42a62593 (2.0.0-beta.1). This new Tizen implementation is GPL-3.0-only; upstream notices and licence remain intact. Original interface and generated diagnostic assets. Source and build instructions are in this directory; no upstream logo or third-party films bundled.

## Actual upstream audit
- app/src/main/java/com/anilili/data/extensions/SourceSession.kt (blob 4f91085734a74b9cc74cd8596762cf9bf0e9fd64): calls getInfo, search, getDetail, getEpisodes and getVideoSources. SourceMethod capability checks; JSON and typed native invocations. The port implements a bounded subset of those calls for anime.
- CloudStreamCatalog.kt (5f78f9786c5b1b28da8a53ca0fe2e2c99ddef033): maps search results, opaque title/unit locators, sub/dub choices and source lists. The Tizen adapter retains these boundaries, but uses catalogue-owned local IDs, not Android plugin request locators.
- CloudStreamVideo.kt (589740916c7d187f62dd9df4212c5e5ed83187f3): typed link/subtitle/DRM/parts/audio carriers. This milestone rejects those advanced capabilities rather than silently dropping headers or circumventing access controls.
- SourceSessionController.kt (03c5be64dd5e7b887b691226eddea0f84e6972f6): session authority, route cancellation, resource access and settings. Port implements session closure, bounded response reading and stale UI result suppression, NOT full installed-extension authority or isolation.
- NativeProviderParsers.kt (745a45f81beb66fc77e3015a8e813f91af84777c): native episode availability model. Port maintains explicit per-title sub/dub inventories.
- CloudStream and Mihon Android plugin binaries, Android JNI QuickJS bridge, Media3 and Compose cannot run as-is in the Tizen web runtime. No dynamic code execution or extension installation yet. Individual provider authorisation and API compatibility must be assessed before porting. This milestone does not transfer upstream provider-specific endpoint or extraction code.

## Try on TV
Run node --test tizen-port/tests/*.test.cjs, then python3 tizen-port/build.py from repository root (Python 3, ffmpeg/libx264; no paid SDK required for unsigned ZIP packaging). Download CI artifact, extract the WGT, and sign/install on the TV with Apps2Samsung. USB/tablet only needed for installing updates. No external runtime device required. The bundled generated clip tests HTML5; imported media uses AVPlay when present. Device testing required for actual codecs, HLS/DASH, focus, signing and network CORS. No DRM, special headers, subtitles or account integration yet.

## Authorised catalogue adapter
Choose Catalogue and supply an HTTPS endpoint hosting a JSON document in the shape below. It must permit the TV web origin under its CORS policy; redirects and credentialed requests are intentionally not supported. The sample URLs are illustrative, not live streams. The service must be authorised to provide the media. No commercial streaming service required.

```json
{"version":1,"name":"My authorised catalogue","titles":[{"id":"series1","title":"Example title","episodes":[{"id":"ep1","number":1,"title":"Episode 1","category":"sub","sources":[{"id":"server1","label":"Server 1","container":"mp4","url":"https://example.org/episode1.mp4"}]}]}]}
```

## Next milestones
Port vetted provider APIs using the session contract; add AniList matching and metadata, persisted preferences/history, typed AVPlay subtitle/audio support and tests. A signed, functioning full Anilife replacement is not yet delivered. Third-party provider rights and terms are independent of the GPL. No login credentials stored or sent by this milestone.
