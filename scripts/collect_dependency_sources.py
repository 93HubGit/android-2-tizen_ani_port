"""Collect immutable upstream source archives in hosted CI; never extract or execute source."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import tarfile
import urllib.parse
import urllib.request

MAX_DOWNLOAD = 512 * 1024 * 1024
MAX_EXPANDED = 2 * 1024 * 1024 * 1024
REPOSITORIES = {"TeamNewPipe/NewPipeExtractor", "mozilla/rhino"}


def checked_candidate(row: dict) -> str:
    if (row.get("repository") not in REPOSITORIES or not re.fullmatch(r"[a-f0-9]{40}", row.get("revision", ""))
        or not re.fullmatch(r"[A-Za-z0-9._-]+-source\.tar\.gz", row.get("name", ""))
        or not row.get("requiredFiles") or not row.get("licenseFiles")):
        raise ValueError("Invalid reviewed source candidate")
    for path in row["requiredFiles"] + row["licenseFiles"]:
        if not path or PurePosixPath(path).is_absolute() or ".." in PurePosixPath(path).parts or "\\" in path:
            raise ValueError("Unsafe source candidate path")
    return "https://codeload.github.com/" + row["repository"] + "/tar.gz/" + row["revision"]


class SameOriginRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, reply, code, message, headers, target):
        url = urllib.parse.urlsplit(target)
        if url.scheme != "https" or url.netloc != "codeload.github.com" or url.query or url.fragment:
            raise ValueError("Unexpected upstream source redirect")
        raise ValueError("Source collection requires the exact immutable URL without redirects")


def inspect(path: Path, row: dict) -> dict:
    checked_candidate(row)
    prefix = row["repository"].split("/")[-1] + "-" + row["revision"]
    names = set(); regular = set(); total = 0; files = 0; licences = []
    with tarfile.open(path, "r:gz") as archive:
        for member in archive:
            p = PurePosixPath(member.name)
            if (not p.parts or p.parts[0] != prefix or p.is_absolute() or ".." in p.parts or "\\" in member.name or ":" in member.name
                or member.name.rstrip("/") != p.as_posix()
                or member.name in names or not (member.isfile() or member.isdir() or member.issym())):
                raise ValueError("Unsafe or duplicate source archive entry")
            names.add(member.name)
            if len(names) > 100000:
                raise ValueError("Source archive entry limit")
            if member.issym():
                target = posixpath.normpath(str(p.parent / member.linkname))
                if PurePosixPath(member.linkname).is_absolute() or not target.startswith(prefix + "/") or "\\" in member.linkname:
                    raise ValueError("Source archive link escapes its root")
            if member.isfile():
                regular.add(member.name)
                files += 1; total += member.size
                if total > MAX_EXPANDED:
                    raise ValueError("Source archive expansion limit")
                relative = p.relative_to(prefix).as_posix()
                if relative in row["licenseFiles"]:
                    if not 1 <= member.size <= 1024 * 1024:
                        raise ValueError("Source licence notice byte limit")
                    data = archive.extractfile(member).read()
                    licences.append({"path": relative, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()})
    if not {prefix + "/" + name for name in row["requiredFiles"] + row["licenseFiles"]} <= regular:
        raise ValueError("Source archive lacks required build or licence files")
    digest = hashlib.sha256()
    with path.open("rb") as source:
        while block := source.read(1024 * 1024):
            digest.update(block)
    return {**row, "url": checked_candidate(row), "bytes": path.stat().st_size, "sha256": digest.hexdigest(),
        "files": files, "expandedBytes": total, "licenseEvidence": licences,
        "hasGitmodules": prefix + "/.gitmodules" in names,
        "qualification": "Exact upstream commit archive; no source execution or reproducible-binary assertion. Submodules/external build dependencies require separate reconciliation."}


def collect(row: dict, output: Path) -> dict:
    url = checked_candidate(row)
    target = output / row["name"]
    temporary = output / (row["name"] + ".partial")
    if target.exists() or temporary.exists():
        raise ValueError("Source output already exists; use a fresh review directory")
    size = 0
    try:
        with urllib.request.build_opener(SameOriginRedirect()).open(url, timeout=60) as response, temporary.open("xb") as destination:
            if response.url != url:
                raise ValueError("Source archive origin changed")
            while block := response.read(1024 * 1024):
                size += len(block)
                if size > MAX_DOWNLOAD:
                    raise ValueError("Source download byte limit")
                destination.write(block)
        result = inspect(temporary, row)
        target.hardlink_to(temporary)
        return result
    finally:
        temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=Path("dependency-source-review"))
    args = parser.parse_args()
    pin = json.loads(Path(__file__).with_name("dependency_source_candidates.json").read_text(encoding="utf-8"))
    if pin.get("format") != "anilife.dependency-source-candidates.v1" or len(pin.get("sources", [])) != 2:
        raise ValueError("Unexpected dependency source review manifest")
    args.output.mkdir(parents=True, exist_ok=True)
    results = [collect(row, args.output) for row in pin["sources"]]
    (args.output / "inventory.json").write_text(json.dumps({"format": pin["format"], "complete": True,
        "qualification": pin["qualification"], "sources": results}, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"complete": True, "sources": [{k: row[k] for k in ("name", "bytes", "sha256", "files")} for row in results]}, indent=2))
