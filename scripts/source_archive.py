"""Package the exact reviewed repository commit, excluding workstation-only files by construction."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import tarfile


PREFIX = "Anilife-source"
REQUIRED = {"LICENSE", "README.md", "app/build.gradle.kts", "settings.gradle.kts", "gradlew",
    "gradle/libs.versions.toml", "cloudstream-runtime/UPSTREAM.json", "mihon-runtime/UPSTREAM.json",
    "app/src/main/cpp/quickjs/UPSTREAM.json", "THIRD_PARTY_NOTICES.md"}
PRIVATE_PARTS = {".git", ".private", ".release", ".env", ".env.infrastructure.local", "keystore.properties", "AGENTS.md"}


def git(project: Path, *args: str) -> bytes:
    return subprocess.check_output(["git", *args], cwd=project, stderr=subprocess.PIPE)


def build_source_archive(project: Path, revision: str, output: Path) -> dict:
    if not re.fullmatch(r"[a-f0-9]{40}", revision):
        raise ValueError("Source archive needs an exact commit SHA")
    if git(project, "rev-parse", "--verify", revision + "^{commit}").decode().strip() != revision:
        raise ValueError("Source commit identity changed")
    tracked = set()
    for record in git(project, "ls-tree", "-rz", "--full-tree", revision).split(b"\0"):
        if not record:
            continue
        header, encoded = record.split(b"\t", 1)
        mode, kind, _ = header.split()
        name = encoded.decode("utf-8")
        path = PurePosixPath(name)
        if (kind != b"blob" or mode not in (b"100644", b"100755") or path.is_absolute()
            or ".." in path.parts or PRIVATE_PARTS.intersection(path.parts)
            or path.suffix.lower() in {".jks", ".keystore", ".p12", ".pfx"}):
            raise ValueError("Source archive contains a private or unsupported tracked path")
        tracked.add(name)
    if not REQUIRED <= tracked:
        raise ValueError("Source archive is missing required build/source/licence files")
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("xb") as target:
        subprocess.run(["git", "archive", "--format=tar.gz", "--prefix=" + PREFIX + "/", revision],
            cwd=project, stdout=target, stderr=subprocess.PIPE, check=True)
    with tarfile.open(output, "r:gz") as archive:
        names = set()
        for member in archive:
            path = PurePosixPath(member.name)
            if path.parts[0] != PREFIX or ".." in path.parts or not (member.isdir() or member.isfile()):
                raise ValueError("Unsafe source archive entry")
            if member.isfile():
                name = path.relative_to(PREFIX).as_posix()
                if name in names:
                    raise ValueError("Duplicate source archive entry")
                names.add(name)
        if names != tracked:
            raise ValueError("Source archive differs from the exact tracked commit")
    digest = hashlib.sha256()
    with output.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return {"format": "anilife.repository-source.v1", "commit": revision,
        "tree": git(project, "rev-parse", revision + "^{tree}").decode().strip(), "files": len(tracked),
        "archive": {"name": output.name, "bytes": output.stat().st_size, "sha256": digest.hexdigest()},
        "scope": "Exact repository source and received runtimes. Reviewed dependency source archives and their resolved-SBOM index are packaged separately; remaining dependency identities and terms are recorded in build files, receipts and the release SBOM."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(build_source_archive(Path(__file__).resolve().parents[1], args.revision, args.output), indent=2))
