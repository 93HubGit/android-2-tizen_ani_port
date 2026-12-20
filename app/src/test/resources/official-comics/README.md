# Official Comics extension integration fixture

Captured from the public Anilife official extension publisher on 20 December 2026.
This is the published Mangapill 1.0.1 package, source revision
`890cd85b25bb1a1c462c38a223b3727e7fa04aa5`, rather than a replacement test plugin.

- Publisher: https://anilifecommunity.github.io/media-index/extensions/
- Manifest retains the original signed payload and signature; JSON whitespace is normalized.
- `mangapill.js`: SHA256 `ac1d9f8ef6b08e0d22b432e91394e73a3abcb03098bcea77c684920ff5428d61`.
- `LICENSE.txt`: the package's verbatim GPL-3.0-only licence, SHA256 `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986`.
- `provenance-base64.txt`: base64 of the exact no-final-newline provenance artifact, SHA256 after decoding `bf376876910c1759ae0081f61d3d8cf2121b8571e8ff9e9a7ea329498b423f9e`.

The tests verify the producer signature and every artifact using Anilife's established verifier,
install through the actual registry, and execute the actual package in the existing QuickJS
runtime against synthetic HTML/images. They do not make live provider requests or establish
Android device, live catalogue, legal distribution rights for media, or future feed availability.
The captured feed uses the compiled `extensions-2026-12` public key and requires app versionCode7.
Use a fixed time inside its signed validity interval; never disable expiry checks for real feeds.
