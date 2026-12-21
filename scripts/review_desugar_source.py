"""Temporary source-only inspection of the existing Android backport; never builds or extracts it."""
import hashlib
import json
from pathlib import Path
import tarfile
import urllib.request
import zipfile

from collect_dependency_sources import SameOriginRedirect, collect

row = {
    "name": "desugar-jdk-libs-2.0.3-source.tar.gz",
    "repository": "google/desugar_jdk_libs",
    "revision": "d46075d0208bc8ddc0785b9df7b5db4bc011cbe9",
    "coordinates": ["com.android.tools:desugar_jdk_libs:2.0.3"],
    "license": "GPL-2.0-only WITH Classpath-exception-2.0",
    "requiredFiles": ["LICENSE", "ASSEMBLY_EXCEPTION", "THIRD_PARTY_README", "WORKSPACE", "BUILD", "jdk11/src/BUILD", "VERSION_JDK11.txt", "README.md"],
    "licenseFiles": ["LICENSE", "ASSEMBLY_EXCEPTION", "THIRD_PARTY_README"],
}
output = Path("dependency-source-review")
output.mkdir(exist_ok=True)
result = collect(row, output)
with tarfile.open(output / row["name"], "r:gz") as archive:
    version = archive.extractfile("desugar_jdk_libs-" + row["revision"] + "/VERSION_JDK11.txt").read(4097)
    version_lines = [line.strip() for line in version.decode("utf-8").splitlines() if line.strip() and not line.lstrip().startswith("#")]
    if len(version) > 4096 or version_lines != ["2.0.3"]:
        raise ValueError("Pinned source is not the declared JDK11 backport version")
artifacts = []
for artifact in ("desugar_jdk_libs", "desugar_jdk_libs_configuration"):
    for extension in ("pom", "jar"):
        name = artifact + "-2.0.3." + extension
        url = "https://dl.google.com/dl/android/maven2/com/android/tools/" + artifact + "/2.0.3/" + name
        with urllib.request.build_opener(SameOriginRedirect).open(url, timeout=60) as response:
            data = response.read(16 * 1024 * 1024 + 1)
        if len(data) > 16 * 1024 * 1024:
            raise ValueError("Backport inspection artifact exceeds the bound")
        with (output / name).open("xb") as target:
            target.write(data)
        item = {"file": name, "url": url, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
        if extension == "jar":
            with zipfile.ZipFile(output / name) as jar:
                entries = jar.infolist()
                if len(entries) > 100000 or sum(e.file_size for e in entries) > 256 * 1024 * 1024:
                    raise ValueError("Backport inspection ZIP exceeds the bound")
                item["classes"] = [e.filename for e in entries if e.filename.endswith(".class")]
                item["noticeEntries"] = [e.filename for e in entries if any(word in e.filename.upper() for word in ("LICENSE", "NOTICE", "EXCEPTION"))]
        artifacts.append(item)
inventory = {"format": "anilife.dependency-source-inspection.v1",
    "qualification": "Only the declared existing Android backport source. Not release approval, full dependency coverage, executable package or reproducible-binary proof.",
    "declaredJdk11Version": version_lines[0], "versionFileSha256": hashlib.sha256(version).hexdigest(),
    "sources": [result], "publishedInputs": artifacts}
(output / "inventory.json").write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")
print(json.dumps(inventory, indent=2))
