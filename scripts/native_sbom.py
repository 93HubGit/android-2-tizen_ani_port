#!/usr/bin/env python3
"""Verify the pinned native source and add it to the release CycloneDX inventory."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import tempfile
import tomllib
from pathlib import Path, PurePosixPath


def verify_source(project: Path) -> dict:
    directory = project / "app/src/main/cpp/quickjs"
    pin = json.loads((directory / "UPSTREAM.json").read_text(encoding="utf-8"))
    if (pin.get("name") != "QuickJS" or pin.get("license") != "MIT"
        or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", pin.get("version", ""))
        or not re.fullmatch(r"[0-9a-f]{64}", pin.get("sourceSha256", ""))
        or pin.get("sourceUrl") != f"https://bellard.org/quickjs/quickjs-{pin['version']}.tar.xz"
        or not isinstance(pin.get("patches"), list)):
        raise ValueError("Invalid or unaccounted native source pin")
    patches = {}
    for patch in pin["patches"]:
        if (set(patch) != {"path", "originalSha256", "sha256", "reason"}
            or patch["path"] in patches or not isinstance(patch["reason"], str) or not patch["reason"].strip()
            or any(not re.fullmatch(r"[0-9a-f]{64}", patch[key]) for key in ("originalSha256", "sha256"))):
            raise ValueError("Invalid native source patch")
        patches[patch["path"]] = patch
    source = (directory / "upstream").resolve()
    recorded = set()
    for entry in pin["files"]:
        relative = PurePosixPath(entry["path"])
        path = (source / relative).resolve()
        if (relative.is_absolute() or ".." in relative.parts or ":" in str(relative)
            or str(relative) in recorded or not path.is_relative_to(source)
            or not re.fullmatch(r"[0-9a-f]{64}", entry["sha256"])):
            raise ValueError("Invalid native source address")
        recorded.add(str(relative))
        patch = patches.get(str(relative))
        if patch and patch["originalSha256"] != entry["sha256"]:
            raise ValueError("Native patch original hash differs from source pin")
        if hashlib.sha256(path.read_bytes()).hexdigest() != (patch["sha256"] if patch else entry["sha256"]):
            raise ValueError(f"Native source hash mismatch: {relative}")
    actual = {path.relative_to(source).as_posix() for path in source.rglob("*") if path.is_file()}
    if recorded != actual or not actual:
        raise ValueError("Unaccounted native source files")
    if not patches.keys() <= recorded:
        raise ValueError("Native patch has no original source file")
    if (source / "VERSION").read_text().strip() != pin["version"]:
        raise ValueError("Native source version mismatch")
    if (project / "app/src/main/assets/licenses/quickjs-MIT.txt").read_bytes() != (source / "LICENSE").read_bytes():
        raise ValueError("APK native licence notice differs from upstream")
    return pin


def verify_compression(project: Path) -> dict:
    pin = json.loads((project / "mihon-runtime/COMPRESSION.json").read_text(encoding="utf-8"))
    versions = tomllib.loads((project / "gradle/libs.versions.toml").read_text(encoding="utf-8"))
    if (pin["format"] != "anilife.compression-dependencies.v1"
        or pin["okhttpVersion"] != versions["versions"]["okhttp"]
        or pin["zstdKmpVersion"] != versions["libraries"]["mihon-zstd-okio"]["version"]):
        raise ValueError("Compression dependency notice versions changed")
    files = {"compression-NOTICE.txt", "compression-Apache-2.0.txt", "zstd-BSD-3-Clause.txt", "brotli-MIT.txt"}
    if len(pin["notices"]) != 4 or {item["file"] for item in pin["notices"]} != files:
        raise ValueError("Compression notices are incomplete")
    for item in pin["notices"]:
        if hashlib.sha256((project / "app/src/main/assets/licenses" / item["file"]).read_bytes()).hexdigest() != item["sha256"]:
            raise ValueError("Compression licence notice changed")
    native = pin["nativeSource"]
    if (not re.fullmatch(r"[0-9a-f]{40}", native["commit"]) or native["license"] != "BSD-3-Clause"
        or native["sourceUrl"] != f"https://github.com/facebook/zstd/tree/{native['commit']}"
        or native["packagedBy"] != f"com.squareup.zstd:zstd-kmp-android:{pin['zstdKmpVersion']}"):
        raise ValueError("Invalid native compression source pin")
    return pin


def enrich(bom: dict, pin: dict, compression: dict | None = None) -> None:
    if bom.get("bomFormat") != "CycloneDX":
        raise ValueError("Expected CycloneDX BOM")
    root = bom.get("metadata", {}).get("component", {}).get("bom-ref")
    if not isinstance(root, str) or not root:
        raise ValueError("BOM is missing its application identity")
    reference = f"pkg:generic/quickjs@{pin['version']}"
    component = {
        "type": "library", "bom-ref": reference, "name": pin["name"], "version": pin["version"], "purl": reference,
        "licenses": [{"license": {"id": pin["license"]}}],
        "externalReferences": [{"type": "distribution", "url": pin["sourceUrl"],
            "hashes": [{"alg": "SHA-256", "content": pin["sourceSha256"]}]}],
    }
    if pin["patches"]:
        component["properties"] = [{"name": "anilife:source-patches", "value": json.dumps(pin["patches"], sort_keys=True)}]
    include_component(bom, component)
    if compression is not None:
        native = compression["nativeSource"]
        reference = f"pkg:generic/zstd@{native['commit']}"
        include_component(bom, {"type": "library", "bom-ref": reference, "purl": reference,
            "name": native["name"], "version": native["commit"],
            "licenses": [{"license": {"id": native["license"]}}],
            "externalReferences": [{"type": "vcs", "url": native["sourceUrl"]}],
            "properties": [{"name": "anilife:packaged-by", "value": native["packagedBy"]}]})


def supplement_reviewed_licenses(bom: dict) -> None:
    """Supplement only exact components whose missing POM terms were checked in received source."""
    reviewed = {
        ("Anilife", "cloudstream-runtime", "unspecified"): (
            ["GPL-3.0-only", "Apache-2.0", "MIT"], "cloudstream-runtime/UPSTREAM.json; THIRD_PARTY_NOTICES.md"),
        ("Anilife", "mihon-runtime", "unspecified"): (
            ["Apache-2.0"], "mihon-runtime/UPSTREAM.json; upstream/LICENSE-Apache-2.0.txt"),
        ("com.github.TeamNewPipe", "nanojson", "e9d656ddb49a412a5a0a5d5ef20ca7ef09549996"): (
            ["Apache-2.0"], "TeamNewPipe/nanojson@e9d656ddb49a412a5a0a5d5ef20ca7ef09549996 main Java headers; cloudstream-runtime/licenses/nanojson-NOTICE.txt"),
    }
    for component in bom.get("components", []):
        entry = reviewed.get(tuple(component.get(k) for k in ("group", "name", "version")))
        if entry is None:
            continue
        terms, evidence = entry
        licenses = [{"license": {"id": term}} for term in terms]
        if component.get("licenses") and component["licenses"] != licenses:
            raise ValueError("Resolved component licence differs from reviewed source evidence")
        component["licenses"] = licenses
        property = {"name": "anilife:license-evidence", "value": evidence}
        properties = component.setdefault("properties", [])
        existing = [p for p in properties if p.get("name") == property["name"]]
        if existing and existing != [property]:
            raise ValueError("Conflicting component licence evidence")
        if not existing:
            properties.append(property)


def include_component(bom: dict, component: dict) -> None:
    root = bom["metadata"]["component"]["bom-ref"]
    reference = component["bom-ref"]
    components = bom.setdefault("components", [])
    existing = [item for item in components if item.get("bom-ref") == reference]
    if existing and existing != [component]:
        raise ValueError("Conflicting native component")
    if not existing:
        components.append(component)
    dependencies = bom.setdefault("dependencies", [])
    parents = [item for item in dependencies if item.get("ref") == root]
    if len(parents) > 1:
        raise ValueError("Duplicate application dependency node")
    if not parents:
        parents = [{"ref": root, "dependsOn": []}]
        dependencies.extend(parents)
    links = parents[0].setdefault("dependsOn", [])
    if reference not in links:
        links.append(reference)
    if not any(item.get("ref") == reference for item in dependencies):
        dependencies.append({"ref": reference, "dependsOn": []})


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bom", nargs="?", type=Path, help="Generated BOM to enrich; omit to verify source only")
    args = parser.parse_args()
    project = Path(__file__).resolve().parents[1]
    pin = verify_source(project)
    compression = verify_compression(project)
    if args.bom is not None:
        bom = json.loads(args.bom.read_text(encoding="utf-8"))
        supplement_reviewed_licenses(bom)
        enrich(bom, pin, compression)
        descriptor, temporary = tempfile.mkstemp(prefix=".native-bom-", dir=args.bom.parent)
        try:
            with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as output:
                json.dump(bom, output, indent=2, ensure_ascii=False)
                output.write("\n")
                output.flush()
                os.fsync(output.fileno())
            os.replace(temporary, args.bom)
        finally:
            Path(temporary).unlink(missing_ok=True)
    print(f"Verified {len(pin['files'])} QuickJS {pin['version']} source pins, {len(pin['patches'])} documented patches, APK licence and compression provenance/notices" + ("; enriched BOM" if args.bom else ""))


if __name__ == "__main__":
    main()
