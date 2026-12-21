# Mintlify repository source

This directory is the repository-backed source for `docs.anilife.cc`. Mintlify's connected Git
source uses `anilifecommunity/android-and-tv`, production branch `main`, and content directory
`docs-site`. Preserve that source, the custom domain and TLS configuration.

## Edit and validate

Edit MDX and `docs.json` in this repository, then run the installed Mintlify CLI from this directory:

```powershell
npx.cmd --no-install mint validate
npx.cmd --no-install mint broken-links
```

Use a normal Git branch and pull request. Keep upcoming-release features explicitly labelled until
the release is qualified. New pages must be present in navigation, and local images belong under
`images/`. The logo is copied byte-for-byte from the repository's existing brand asset.

After a documentation change reaches `main`, inspect the deployment for that exact commit and
verify the affected pages at `https://docs.anilife.cc`. A passing local build is not evidence that
the new content is live. Use the Mintlify integration to inspect state; repository editing remains
the default authoring path.

Do not select the repository's existing `docs/` directory. It contains maintainer and protocol
references rather than the Mintlify site.
