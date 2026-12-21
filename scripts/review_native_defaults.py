"""Inspect candidate APK signatures/metadata in hosted CI; never execute provider code or grant trust."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

MAX_APK = 32 * 1024 * 1024
PACKAGE = re.compile(r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+")
HASH = re.compile(r"[a-f0-9]{64}")
ANDROID = "{http://schemas.android.com/apk/res/android}"


class CandidateLibraryMismatch(ValueError):
    def __init__(self, value: str):
        super().__init__("Candidate needs an unsupported Comics library API")
        self.declared = value[:64]
        self.artifact: Path | None = None


def checked_url(value: str, *, redirect: bool = False) -> str:
    url = urllib.parse.urlsplit(value)
    hosts = {"github.com", "raw.githubusercontent.com"}
    if redirect:
        hosts |= {"release-assets.githubusercontent.com", "objects.githubusercontent.com"}
    if (url.scheme != "https" or url.hostname not in hosts or url.username or url.password
        or url.port not in (None, 443) or url.fragment or (url.query and not redirect)
        or any(ord(c) <= 32 or c == "\\" for c in value)):
        raise ValueError("Candidate download origin is not allowed")
    if url.hostname == "github.com" and (not re.fullmatch(
        r"/keiyoushi/extensions/releases/download/[A-Za-z0-9._-]{1,128}/[A-Za-z0-9._-]{1,255}\.apk", url.path)
        or ".." in url.path.split("/")):
        raise ValueError("Candidate APK must come from the reviewed publisher")
    if url.hostname == "raw.githubusercontent.com" and not re.fullmatch(
        r"/keiyoushi/extensions/[a-f0-9]{40}/index\.json", url.path):
        raise ValueError("Candidate catalog must be pinned to a commit")
    return value


class CheckedRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, reply, code, message, headers, target):
        count = getattr(request, "review_hops", 0) + 1
        if count > 5:
            raise ValueError("Candidate redirect limit")
        result = super().redirect_request(request, reply, code, message, headers, checked_url(target, redirect=True))
        result.review_hops = count
        return result


def download(address: str, limit: int) -> bytes:
    request = urllib.request.Request(checked_url(address), headers={"User-Agent": "Anilife-native-default-review"})
    with urllib.request.build_opener(CheckedRedirect()).open(request, timeout=30) as response:
        checked_url(response.url, redirect=True)
        data = response.read(limit + 1)
        if not data or len(data) > limit:
            raise ValueError("Candidate download byte limit")
        return data


def archive_summary(path: Path) -> dict:
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        if len(entries) > 8192 or sum(item.file_size for item in entries) > 128 * 1024 * 1024:
            raise ValueError("Candidate archive expansion limit")
        names = [item.filename for item in entries]
        if len(names) != len(set(names)):
            raise ValueError("Duplicate candidate archive entries")
        for item in entries:
            name = PurePosixPath(item.filename)
            if (name.is_absolute() or ".." in name.parts or "\\" in item.filename or ":" in item.filename
                or ((item.external_attr >> 16) & 0o170000) == 0o120000):
                raise ValueError("Unsafe candidate archive entry")
        if "AndroidManifest.xml" not in names or "classes.dex" not in names:
            raise ValueError("Candidate APK is missing its manifest or code")
        if archive.getinfo("AndroidManifest.xml").file_size > 512 * 1024:
            raise ValueError("Candidate manifest byte limit")
        return {"nativeLibraries": [name for name in names if name.endswith(".so")], "entries": len(entries)}


def manifest_summary(xml: str, expected: dict, *, typed_library: str | None = None) -> dict:
    if len(xml.encode()) > 2 * 1024 * 1024 or "<!DOCTYPE" in xml or "<!ENTITY" in xml:
        raise ValueError("Candidate manifest framing")
    root = ET.fromstring(xml)
    package = root.get("package", "")
    if (not PACKAGE.fullmatch(package) or package != expected["packageName"]
        or int(root.get(ANDROID + "versionCode", "0")) != expected["versionCode"]
        or root.get(ANDROID + "versionName") != expected["versionName"]
        or int(root.get(ANDROID + "versionCodeMajor", "0")) != 0):
        raise ValueError("Candidate APK identity differs from its catalog")
    app = root.find("application")
    if app is None:
        raise ValueError("Candidate application metadata is missing")
    metadata = {row.get(ANDROID + "name"): row.get(ANDROID + "value") for row in app.findall("meta-data")}
    for row in app.findall("meta-data"):
        if row.get(ANDROID + "name") in {"tachiyomi.extension.class", "tachiyomix.extensionLib", "tachiyomi.extension.nsfw"} and row.get(ANDROID + "resource") is not None:
            raise ValueError("Resource-backed extension metadata is unsupported")
    classes = [value.strip() for value in (metadata.get("tachiyomi.extension.class") or "").split(";") if value.strip()]
    classes = [package + value if value.startswith(".") else value for value in classes]
    if not 1 <= len(classes) <= 128 or len(classes) != len(set(classes)) or not all(PACKAGE.fullmatch(value) for value in classes):
        raise ValueError("Invalid candidate source entry classes")
    if not any(row.get(ANDROID + "name") == "tachiyomi.extension" for row in root.findall("uses-feature")):
        raise ValueError("Candidate is not a Comics extension")
    override = metadata.get("tachiyomix.extensionLib")
    library = override if override not in (None, "", "0", "0.0") else ".".join(expected["versionName"].split(".")[:2])
    if typed_library is not None:
        if typed_library != "1.6":
            raise CandidateLibraryMismatch(typed_library)
        library = typed_library
    if library != "1.6":
        raise CandidateLibraryMismatch(library)
    sdk = root.find("uses-sdk")
    minimum = int(sdk.get(ANDROID + "minSdkVersion", "1")) if sdk is not None else 1
    maximum = sdk.get(ANDROID + "maxSdkVersion") if sdk is not None else None
    if not 1 <= minimum <= 10000 or maximum is not None and not minimum <= int(maximum) <= 10000:
        raise ValueError("Invalid candidate Android requirements")
    flag = metadata.get("tachiyomi.extension.nsfw")
    if flag not in (None, "0", "1", "false", "true", "0x0", "0x1"):
        raise ValueError("Invalid candidate content flag")
    return {"packageName": package, "versionCode": expected["versionCode"], "versionName": expected["versionName"],
        "library": library, "classes": classes, "minSdk": minimum, "maxSdk": int(maximum) if maximum else None,
        "nsfw": None if flag is None else int(flag in ("1", "true", "0x1")),
        "permissions": sorted(row.get(ANDROID + "name", "") for row in root.findall("uses-permission"))}


def checked_candidates(pin: dict, data: bytes) -> list[dict]:
    if (pin["format"] != "anilife.native-default-candidates.v1" or len(pin["packages"]) not in range(1, 17)
        or not HASH.fullmatch(pin["catalog"]["sha256"]) or hashlib.sha256(data).hexdigest() != pin["catalog"]["sha256"]):
        raise ValueError("Candidate catalog proof changed")
    rows = json.loads(data)["extensionList"]["extensions"]
    selected = []
    for expected in pin["packages"]:
        matches = [row for row in rows if row["packageName"] == expected["packageName"]]
        if len(matches) != 1:
            raise ValueError("Candidate package is missing or ambiguous")
        row = matches[0]
        if int(row["versionCode"]) != expected["versionCode"] or row["versionName"] != expected["versionName"] or row["extensionLib"] != "1.6":
            raise ValueError("Candidate package version changed")
        checked_url(row["resources"]["apkUrl"])
        selected.append(row)
    if len({row["packageName"] for row in selected}) != len(selected):
        raise ValueError("Duplicate candidate selection")
    return selected


def tool_output(arguments: list[str]) -> str:
    try:
        result = subprocess.run(arguments, check=True, capture_output=True, text=True, timeout=120)
    except subprocess.CalledProcessError as error:
        raise ValueError(f"Android SDK inspection failed ({Path(arguments[0]).name}, exit {error.returncode})") from None
    if len(result.stdout.encode()) > 4 * 1024 * 1024:
        raise ValueError("Inspection output byte limit")
    return result.stdout


def verified_certificates(output: str, expected: str) -> list[str]:
    certificates = sorted(set(value.lower() for value in re.findall(
        r"(?m)^(?:V[1-4](?:\.\d+)?\s+)?Signer\b[^\r\n]*certificate SHA-256 digest:\s*([a-fA-F0-9]{64})\s*$", output)))
    if not HASH.fullmatch(expected) or certificates != [expected]:
        raise ValueError("Verified APK certificate differs from the pinned catalog publisher")
    return certificates


def library_tree_fields(tree: str) -> list[str]:
    """Only this API metadata block, never adjacent manifest values or other string metadata."""
    blocks = []; block = []; indent = None
    for line in tree.splitlines():
        depth = len(line) - len(line.lstrip())
        if indent is not None and line.lstrip().startswith("E:") and depth <= indent:
            blocks.append(block); block = []; indent = None
        if re.match(r"E:\s*meta-data\b", line.lstrip()):
            if block:
                blocks.append(block)
            block = []; indent = depth
        if indent is not None:
            block.append(line)
    blocks.append(block)
    fields = []
    for lines in blocks:
        if not any('"tachiyomix.extensionLib"' in line for line in lines):
            continue
        for line in lines:
            if "value" in line or '"tachiyomix.extensionLib"' in line:
                line = re.sub(r'"([^"\r\n]*)"', lambda match: match.group(0) if match.group(1) == "tachiyomix.extensionLib"
                    or re.fullmatch(r"[0-9xabcdefABCDEF.+-]{1,64}", match.group(1)) else '"<text>"', line)
                fields.append(line.strip()[:256])
    return fields


def library_tree_values(tree: str) -> list[str]:
    values = []
    for line in library_tree_fields(tree):
        if "value" in line and "=" in line:
            value = line.split("=", 1)[1].strip()
            if re.fullmatch(r"(?:\(type 0x[0-9a-fA-F]+\))?[0-9a-fA-Fx.+\- ]{1,80}", value):
                values.append(value)
    return values


def manifest_with_typed_library(xml: str, expected: dict, tree: str) -> dict:
    # APK Analyzer may print the integer representation of a TYPE_FLOAT attribute. AAPT2
    # independently decodes that exact resource. Never round/infer an ABI from the bad number.
    if library_tree_values(tree) != ["1.6"]:
        raise CandidateLibraryMismatch("unsupported or ambiguous typed library metadata")
    result = manifest_summary(xml, expected, typed_library="1.6")
    result["libraryMetadataReader"] = "aapt2 numeric resource value"
    return result


class PublisherMismatch(ValueError):
    def __init__(self, output: str):
        super().__init__("Verified APK certificate differs from the pinned catalog publisher")
        self.observed = {"certificateDigests": sorted(set(re.findall(
            r"certificate SHA-256 digest:\s*([a-fA-F0-9]{64})", output))),
            "publicKeyDigests": sorted(set(re.findall(r"public key SHA-256 digest:\s*([a-fA-F0-9]{64})", output))),
            "certificateLines": [line[:256] for line in output.splitlines()
                if re.search(r"certificate SHA-256 digest:\s*[a-fA-F0-9]{64}\s*$", line)]}


def inspect_candidate(row: dict, output: Path, signer: str, analyzer: str, expected_signer: str) -> dict:
    data = download(row["resources"]["apkUrl"], MAX_APK)
    digest = hashlib.sha256(data).hexdigest()
    path = output / (digest + ".apk")
    path.write_bytes(data)
    layout = archive_summary(path)
    signatures = tool_output([signer, "verify", "--verbose", "--print-certs", str(path)])
    try:
        certificates = verified_certificates(signatures, expected_signer)
    except ValueError:
        raise PublisherMismatch(signatures) from None
    xml = tool_output([analyzer, "manifest", "print", str(path)])
    expected = {"packageName": row["packageName"], "versionCode": int(row["versionCode"]), "versionName": row["versionName"]}
    try:
        metadata = manifest_summary(xml, expected)
    except CandidateLibraryMismatch as error:
        error.artifact = path
        tree = tool_output([str(Path(signer).parent / "aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", str(path)])
        try:
            metadata = manifest_with_typed_library(xml, expected, tree)
        except CandidateLibraryMismatch as typed_error:
            typed_error.artifact = path
            raise
    return {**metadata, **layout, "status": "inspected", "apkUrl": row["resources"]["apkUrl"], "bytes": len(data), "sha256": digest,
        "signers": [value.lower() for value in certificates], "sources": row["sources"], "contentWarning": row["contentWarning"]}


def checked_release_defaults(manifest: dict, results: list[dict], pin: dict, rows: list[dict]) -> list[str]:
    """A shipped selection must match actual inspected bytes AND the pinned original declarations."""
    if (manifest.get("format") != "anilife.native-defaults.v1"
        or manifest.get("provenance", {}).get("catalog") != pin["catalog"]
        or manifest.get("provenance", {}).get("source") != pin["source"]):
        raise ValueError("Release default provenance differs from the inspected inputs")
    entries = manifest.get("packages", [])
    if not 1 <= len(entries) <= 32:
        raise ValueError("Release default selection limit")
    selected = []
    inspected = {row["packageName"]: row for row in results if row.get("status") == "inspected"}
    offers = {row["packageName"]: row for row in rows}
    for entry in entries:
        archive, offer = entry["archive"], entry["offer"]
        package = archive["package"]
        if package in selected or package not in inspected or package not in offers:
            raise ValueError("Release default is duplicated or lacks successful APK inspection")
        result, row = inspected[package], offers[package]
        expected_archive = {key: result[key] for key in (
            "bytes", "sha256", "versionCode", "versionName", "library", "classes", "minSdk", "maxSdk", "signers")}
        expected_archive.update(package=package, adult=None if result["nsfw"] is None else bool(result["nsfw"]))
        warning = row["contentWarning"]
        visibility = "general" if warning == "CONTENT_WARNING_SAFE" else (
            "adult" if warning == "CONTENT_WARNING_NSFW" else "unknown-conservative")
        expected_offer = dict(engine="mihon", repository="https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json",
            package=package, name=row["name"], versionCode=int(row["versionCode"]), versionName=row["versionName"],
            library=row["extensionLib"], downloadUrl=row["resources"]["apkUrl"], iconUrl=row["resources"].get("iconUrl"),
            visibility=visibility, metadataSha256=hashlib.sha256(json.dumps(row, sort_keys=True, ensure_ascii=False,
                separators=(",", ":")).encode()).hexdigest(), sources=[dict(id=str(source["id"]), name=source["name"],
                language=source["language"], homeUrlSha256=hashlib.sha256(source["homeUrl"].encode()).hexdigest()
                if source.get("homeUrl") else None) for source in row["sources"]])
        if archive != expected_archive or offer != expected_offer:
            raise ValueError("Release default differs from inspected APK or pinned source declarations")
        selected.append(package)
    return selected


def main() -> None:
    if os.environ.get("GITHUB_ACTIONS") != "true":
        raise SystemExit("APK signature/SDK inspection runs in hosted CI only")
    project = Path(__file__).resolve().parents[1]
    pin = json.loads((project / "scripts/native-default-candidates.json").read_text())
    catalog = download(pin["catalog"]["url"], 4 * 1024 * 1024)
    rows = checked_candidates(pin, catalog)
    expected_signer = json.loads(catalog)["signingKey"].lower()
    if not HASH.fullmatch(expected_signer):
        raise ValueError("Pinned catalog publisher certificate is unavailable")
    sdk = Path(os.environ["ANDROID_HOME"])
    tools = sorted((sdk / "build-tools").glob("*/apksigner"), key=lambda p: tuple(int(n) for n in re.findall(r"\d+", p.parent.name)))
    signer = str(tools[-1])
    analyzer = str(sdk / "cmdline-tools/latest/bin/apkanalyzer")
    output = project / "native-default-review"
    output.mkdir(exist_ok=True)
    results = []
    for row in rows:
        try:
            result = inspect_candidate(row, output, signer, analyzer, expected_signer)
            results.append(result)
            print(json.dumps({"packageName": row["packageName"], "sha256": result["sha256"], "signatureVerified": True, "minSdk": result["minSdk"]}))
        except Exception as error:
            result = {"packageName": row["packageName"], "status": "failed",
                "reason": str(error) if isinstance(error, ValueError) else type(error).__name__}
            if isinstance(error, PublisherMismatch):
                result["observedPublisherFingerprints"] = error.observed
            if isinstance(error, CandidateLibraryMismatch):
                result["manifestLibraryDeclaration"] = error.declared
                try:
                    artifact = error.artifact
                    if artifact is None:
                        raise ValueError("Candidate artifact context is unavailable")
                    tree = tool_output([str(Path(signer).parent / "aapt2"), "dump", "xmltree", "--file", "AndroidManifest.xml", str(artifact)])
                    result["libraryTypedValues"] = library_tree_values(tree)
                    result["libraryTypeFieldLines"] = library_tree_fields(tree)
                except Exception as diagnostic:
                    result["libraryTypeInspection"] = type(diagnostic).__name__
            results.append(result)
            print(json.dumps(result))
    report = {"format": "anilife.native-default-inspection.v1", "executionApproved": False,
        "limits": "Static APK signatures/manifest/archive inspection only; not source-to-binary reproduction, DEX/ART/provider/device compatibility or runtime approval.",
        "catalog": pin["catalog"], "source": pin["source"], "publisherCertificateSha256": expected_signer, "packages": results}
    try:
        manifest = json.loads((project / "app/src/main/assets/extensions/native-defaults.json").read_text(encoding="utf-8"))
        report["releaseDefaults"] = {"status": "matched", "packages": checked_release_defaults(manifest, results, pin, rows)}
    except (ValueError, KeyError) as error:
        report["releaseDefaults"] = {"status": "failed", "reason": str(error)}
    (output / "inspection.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if any(row["status"] != "inspected" for row in results) or report["releaseDefaults"]["status"] != "matched":
        raise SystemExit("Some candidate inspections failed; no execution authority was granted")


if __name__ == "__main__":
    main()
