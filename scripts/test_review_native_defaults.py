import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from review_native_defaults import checked_candidates, checked_url, archive_summary, manifest_summary, verified_certificates, PublisherMismatch, library_tree_values, manifest_with_typed_library, checked_release_defaults


class NativeDefaultInspectionTest(unittest.TestCase):
    def setUp(self):
        self.row = {"packageName": "fixture.comics", "versionCode": "106001", "versionName": "1.6.1", "extensionLib": "1.6",
            "resources": {"apkUrl": "https://github.com/keiyoushi/extensions/releases/download/pinned-0/fixture.apk"}}
        self.raw = json.dumps({"extensionList": {"extensions": [self.row]}}).encode()
        self.expected = {"packageName": "fixture.comics", "versionCode": 106001, "versionName": "1.6.1"}
        self.pin = {"format": "anilife.native-default-candidates.v1", "catalog": {"sha256": hashlib.sha256(self.raw).hexdigest()},
            "packages": [self.expected]}
        self.xml = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="fixture.comics"
            android:versionCode="106001" android:versionName="1.6.1"><uses-sdk android:minSdkVersion="26"/>
            <uses-feature android:name="tachiyomi.extension"/><application>
            <meta-data android:name="tachiyomi.extension.class" android:value=".Factory"/>
            <meta-data android:name="tachiyomix.extensionLib" android:value="0.0"/>
            <meta-data android:name="tachiyomi.extension.nsfw" android:value="false"/>
            </application></manifest>'''

    def test_only_fixed_public_publisher_and_commit_origins_are_accepted(self):
        self.assertEqual(self.row["resources"]["apkUrl"], checked_url(self.row["resources"]["apkUrl"]))
        for url in ["http://github.com/keiyoushi/extensions/releases/download/a/x.apk", "https://localhost/x.apk",
                    "https://github.com.evil.example/keiyoushi/extensions/releases/download/a/x.apk",
                    "https://github.com/another/repository/releases/download/a/x.apk",
                    "https://github.com/keiyoushi/extensions/releases/download/../x.apk",
                    "https://user@github.com/keiyoushi/extensions/releases/download/a/x.apk",
                    "https://raw.githubusercontent.com/keiyoushi/extensions/main/index.json",
                    "https://github.com/keiyoushi/extensions/releases/download/a/x.apk?token=value"]:
            with self.subTest(url=url), self.assertRaises(ValueError):
                checked_url(url)
        checked_url("https://release-assets.githubusercontent.com/pinned/asset?sig=temporary", redirect=True)
        with self.assertRaises(ValueError):
            checked_url("https://127.0.0.1/internal", redirect=True)

    def test_changed_versions_catalog_bytes_or_duplicate_selection_do_not_inherit_approval(self):
        self.assertEqual([self.row], checked_candidates(self.pin, self.raw))
        with self.assertRaises(ValueError):
            checked_candidates(self.pin, self.raw + b" ")
        changed = copy.deepcopy(self.pin); changed["packages"][0]["versionCode"] += 1
        with self.assertRaises(ValueError):
            checked_candidates(changed, self.raw)
        changed = copy.deepcopy(self.pin); changed["packages"] *= 2
        with self.assertRaises(ValueError):
            checked_candidates(changed, self.raw)

    def test_manifest_uses_exact_identity_api_and_real_android_requirements(self):
        result = manifest_summary(self.xml, self.expected)
        self.assertEqual(["fixture.comics.Factory"], result["classes"])
        self.assertEqual(26, result["minSdk"]); self.assertEqual(0, result["nsfw"])
        for before, after in [("1.6.1", "1.6.2"), ('android:value="0.0"', 'android:value="1.7"'),
                              ('android:value=".Factory"', 'android:value=".Factory;.Factory"'),
                              ('android:minSdkVersion="26"', 'android:minSdkVersion="-1"'),
                              ('android:value="false"', 'android:value="unexpected"'),
                              ('android:value=".Factory"', 'android:resource="@string/source_class"')]:
            with self.subTest(change=after), self.assertRaises(ValueError):
                manifest_summary(self.xml.replace(before, after), self.expected)

    def test_apk_signature_success_still_needs_the_exact_catalog_publisher_certificate(self):
        expected = "a" * 64
        line = "Signer #1 certificate SHA-256 digest: " + expected.upper()
        self.assertEqual([expected], verified_certificates(line, expected))
        self.assertEqual([expected], verified_certificates(
            "Signer (minSdkVersion=26, maxSdkVersion=2147483647) #1 certificate SHA-256 digest: " + expected, expected))
        self.assertEqual([expected], verified_certificates("V2 Signer: certificate SHA-256 digest: " + expected, expected))
        self.assertEqual([expected], verified_certificates("V3.1 Signer #1 certificate SHA-256 digest: " + expected, expected))
        for output in ["Verifies", line.replace("A", "B"), line + "\nSigner #2 certificate SHA-256 digest: " + "b" * 64]:
            with self.subTest(output=output), self.assertRaises(ValueError):
                verified_certificates(output, expected)
        with self.assertRaises(ValueError):
            verified_certificates("Source Stamp Signer certificate SHA-256 digest: " + expected, expected)
        with self.assertRaises(ValueError):
            verified_certificates("V99 Signer certificate SHA-256 digest: " + expected, expected)
        observed = PublisherMismatch(line + "\nSigner #1 certificate DN: should-not-be-copied\n"
            + "Signer #1 public key SHA-256 digest: " + "b" * 64).observed
        self.assertEqual([expected.upper()], observed["certificateDigests"])
        self.assertEqual(["b" * 64], observed["publicKeyDigests"])
        self.assertNotIn("should-not-be-copied", json.dumps(observed))

    def test_archive_inspection_rejects_traversal_duplicates_and_missing_code_without_extraction(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "candidate.apk"
            def create(names):
                with zipfile.ZipFile(path, "w") as archive:
                    for name in names:
                        archive.writestr(name, b"metadata-only fixture")
            create(["AndroidManifest.xml", "classes.dex"])
            self.assertEqual([], archive_summary(path)["nativeLibraries"])
            for names in [["AndroidManifest.xml"], ["AndroidManifest.xml", "classes.dex", "../outside"],
                          ["AndroidManifest.xml", "classes.dex", "/absolute"]]:
                create(names)
                with self.assertRaises(ValueError):
                    archive_summary(path)

    def test_numeric_library_diagnostics_exclude_other_metadata_and_string_values(self):
        tree = '''E: application
  E: meta-data
    A: android:name="tachiyomix.extensionLib"
    A: android:value=(type 0x04)0x3fcccccd
  E: meta-data
    A: android:name="other"
    A: android:value="must-not-be-copied"
'''
        self.assertEqual(["(type 0x04)0x3fcccccd"], library_tree_values(tree))

    def test_bad_float_rendering_needs_an_independent_exact_supported_resource_value(self):
        xml = self.xml.replace('android:value="0.0"', 'android:value="1070386368.000000"')
        tree = '''E: application
  E: meta-data
    A: http://schemas.android.com/apk/res/android:name(0x01010003)="tachiyomix.extensionLib" (Raw: "tachiyomix.extensionLib")
    A: http://schemas.android.com/apk/res/android:value(0x01010024)=1.6
'''
        with self.assertRaises(ValueError):
            manifest_summary(xml, self.expected)
        self.assertEqual("1.6", manifest_with_typed_library(xml, self.expected, tree)["library"])
        for invalid in [tree.replace("=1.6", "=1.7"), tree + tree, tree.replace("tachiyomix.extensionLib", "other"),
                        tree.replace("=1.6", '=\"1.6\" (Raw: \"1.6\")')]:
            with self.subTest(tree=invalid), self.assertRaises(ValueError):
                manifest_with_typed_library(xml, self.expected, invalid)

    def test_release_selection_cannot_silently_change_bytes_signer_origin_language_or_reviewed_version(self):
        project = Path(__file__).resolve().parents[1]
        manifest = json.loads((project / "app/src/main/assets/extensions/native-defaults.json").read_text(encoding="utf-8"))
        results, rows = [], []
        pin = {"catalog": manifest["provenance"]["catalog"], "source": manifest["provenance"]["source"]}
        # Build public declaration fixtures, then calculate their distinct fixture metadata hashes.
        for entry in manifest["packages"]:
            archive, offer = entry["archive"], entry["offer"]
            row = dict(packageName=offer["package"], name=offer["name"], versionCode=str(offer["versionCode"]),
                versionName=offer["versionName"], extensionLib=offer["library"],
                resources={"apkUrl": offer["downloadUrl"], "iconUrl": offer["iconUrl"]},
                contentWarning="CONTENT_WARNING_SAFE" if offer["visibility"] == "general" else "CONTENT_WARNING_MIXED",
                sources=[dict(id=source["id"], name=source["name"], language=source["language"], homeUrl=None) for source in offer["sources"]])
            rows.append(row)
            offer["metadataSha256"] = hashlib.sha256(json.dumps(row, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()).hexdigest()
            for source in offer["sources"]:
                source["homeUrlSha256"] = None
            result = dict(archive)
            result.update(packageName=archive["package"], nsfw=int(archive["adult"]), status="inspected")
            results.append(result)
        self.assertEqual(2, len(checked_release_defaults(manifest, results, pin, rows)))
        for path, value in [(('archive', 'sha256'), 'a' * 64), (('archive', 'signers'), ['b' * 64]),
                            (('offer', 'repository'), 'https://different.example/index.json'), (('offer', 'versionCode'), 999)]:
            changed = copy.deepcopy(manifest)
            changed['packages'][0][path[0]][path[1]] = value
            with self.subTest(path=path), self.assertRaises(ValueError):
                checked_release_defaults(changed, results, pin, rows)
        changed = copy.deepcopy(manifest); changed['packages'][0]['offer']['sources'][0]['language'] = 'invented'
        with self.assertRaises(ValueError):
            checked_release_defaults(changed, results, pin, rows)
        with self.assertRaises(ValueError):
            checked_release_defaults(manifest, [], pin, rows)


if __name__ == "__main__":
    unittest.main()
