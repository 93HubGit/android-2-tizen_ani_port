import copy
import hashlib
import json
import tempfile
import shutil
import unittest
from pathlib import Path

from native_sbom import enrich, verify_source, verify_compression, supplement_reviewed_licenses, verify_backport_source, require_resolved_backport


class BackportSbomTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(__file__).resolve().parents[1]
        self.pin = verify_backport_source(self.root)
        self.bom = {"components": [{"group": a["group"], "name": a["name"], "version": a["version"],
            "hashes": [{"alg": "SHA-256", "content": a["sha256"]}],
            "licenses": [{"license": {"name": "GNU General Public License, version 2, with the Classpath Exception" if a["name"] == "desugar_jdk_libs" else "BSD-3-Clause"}}]}
            for a in self.pin["artifacts"]]}

    def test_resolved_inputs_keep_classpath_exception_and_exact_pom_evidence_idempotently(self):
        require_resolved_backport(self.bom, self.pin)
        self.assertEqual([{"expression": "GPL-2.0-only WITH Classpath-exception-2.0"}], self.bom["components"][0]["licenses"])
        self.assertEqual([{"license": {"id": "BSD-3-Clause"}}], self.bom["components"][1]["licenses"])
        self.assertTrue(all(any(p["name"] == "anilife:input-configuration" and p["value"] == "coreLibraryDesugaring" for p in c["properties"]) for c in self.bom["components"]))
        expected = copy.deepcopy(self.bom)
        require_resolved_backport(self.bom, self.pin)
        self.assertEqual(expected, self.bom)

    def test_declaration_alone_wrong_version_duplicate_or_changed_binary_cannot_claim_resolution(self):
        for variant in ([], self.bom["components"][:1], self.bom["components"] * 2):
            with self.subTest(components=len(variant)), self.assertRaisesRegex(ValueError, "missing or changed"):
                require_resolved_backport({"components": variant}, self.pin)
        for field, value in (("version", "2.0.4"), ("hashes", []), ("hashes", [{"alg": "SHA-256", "content": "0" * 64}])):
            changed = copy.deepcopy(self.bom); changed["components"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError): require_resolved_backport(changed, self.pin)

    def test_conflicting_licence_or_material_evidence_is_not_silently_rewritten(self):
        changed = copy.deepcopy(self.bom)
        changed["components"][0]["licenses"] = [{"license": {"id": "MIT"}}]
        with self.assertRaisesRegex(ValueError, "licence metadata conflicts"): require_resolved_backport(changed, self.pin)
        changed = copy.deepcopy(self.bom)
        changed["components"][1]["properties"] = [{"name": "anilife:input-configuration", "value": "unreviewed"}]
        with self.assertRaisesRegex(ValueError, "Conflicting backport"): require_resolved_backport(changed, self.pin)

    def test_original_notice_and_source_manifest_pins_cannot_drift_together(self):
        with tempfile.TemporaryDirectory(prefix="backport-material-fixture-") as temporary:
            project = Path(temporary).resolve()
            self.assertTrue(project.is_relative_to(Path(tempfile.gettempdir()).resolve()))
            for name in ("app/build.gradle.kts", "scripts/dependency_source_candidates.json", "licenses/desugar_jdk_libs/UPSTREAM.json"):
                target = project / name; target.parent.mkdir(parents=True, exist_ok=True); shutil.copyfile(self.root / name, target)
            for notice in self.pin["notices"]:
                name = "licenses/desugar_jdk_libs/" + notice["file"]
                shutil.copyfile(self.root / name, project / name)
            verify_backport_source(project)
            (project / "licenses/desugar_jdk_libs/LICENSE").write_bytes(b"Changed original notice")
            with self.assertRaisesRegex(ValueError, "original bytes"): verify_backport_source(project)


class NativeSbomTest(unittest.TestCase):
    def test_reviewed_missing_license_metadata_is_exact_scoped_and_idempotent(self):
        nano = {"group": "com.github.TeamNewPipe", "name": "nanojson", "version": "e9d656ddb49a412a5a0a5d5ef20ca7ef09549996"}
        newer = {**nano, "version": "unreviewed"}
        unrelated = {**nano, "group": "different.publisher"}
        bom = {"components": [copy.deepcopy(nano), copy.deepcopy(newer), copy.deepcopy(unrelated),
            {"group": "Anilife", "name": "cloudstream-runtime", "version": "unspecified"},
            {"group": "Anilife", "name": "mihon-runtime", "version": "unspecified"}]}
        supplement_reviewed_licenses(bom)
        self.assertEqual([{"license": {"id": "Apache-2.0"}}], bom["components"][0]["licenses"])
        self.assertEqual(newer, bom["components"][1]); self.assertEqual(unrelated, bom["components"][2])
        self.assertEqual(["GPL-3.0-only", "Apache-2.0", "MIT"], [r["license"]["id"] for r in bom["components"][3]["licenses"]])
        self.assertEqual([{"license": {"id": "Apache-2.0"}}], bom["components"][4]["licenses"])
        first = copy.deepcopy(bom); supplement_reviewed_licenses(bom); self.assertEqual(first, bom)
        for conflict in [{"licenses": [{"license": {"id": "MIT"}}]},
            {"properties": [{"name": "anilife:license-evidence", "value": "unreviewed source"}]}]:
            with self.assertRaises(ValueError): supplement_reviewed_licenses({"components": [{**nano, **conflict}]})

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.project = Path(self.temporary.name)
        self.directory = self.project / "app/src/main/cpp/quickjs"
        source = self.directory / "upstream"
        source.mkdir(parents=True)
        (source / "VERSION").write_text("2026-06-04\n")
        (source / "LICENSE").write_text("test MIT notice\n")
        self.pin = {"name": "QuickJS", "version": "2026-06-04", "license": "MIT", "patches": [],
            "sourceUrl": "https://bellard.org/quickjs/quickjs-2026-06-04.tar.xz", "sourceSha256": "a" * 64,
            "files": [{"path": file.name, "sha256": hashlib.sha256(file.read_bytes()).hexdigest()} for file in sorted(source.iterdir())]}
        self.save()
        asset = self.project / "app/src/main/assets/licenses/quickjs-MIT.txt"
        asset.parent.mkdir(parents=True)
        asset.write_bytes((source / "LICENSE").read_bytes())

    def save(self):
        (self.directory / "UPSTREAM.json").write_text(json.dumps(self.pin))

    def test_preserves_graph_and_enrichment_is_idempotent(self):
        verify_source(self.project)
        bom = {"bomFormat": "CycloneDX", "specVersion": "1.6", "metadata": {"component": {"bom-ref": "app"}},
            "components": [{"type": "library", "bom-ref": "existing", "name": "Existing"}],
            "dependencies": [{"ref": "app", "dependsOn": ["existing"]}]}
        enrich(bom, self.pin)
        first = copy.deepcopy(bom)
        enrich(bom, self.pin)
        self.assertEqual(first, bom)
        native = bom["components"][-1]
        self.assertEqual("MIT", native["licenses"][0]["license"]["id"])
        self.assertEqual(self.pin["sourceSha256"], native["externalReferences"][0]["hashes"][0]["content"])
        self.assertNotIn("hashes", native, "source archive hash must not pretend to identify the built binary")
        self.assertEqual(["existing", native["bom-ref"]], bom["dependencies"][0]["dependsOn"])

    def test_missing_identity_and_conflicting_component_fail(self):
        with self.assertRaises(ValueError):
            enrich({"bomFormat": "CycloneDX", "metadata": {}}, self.pin)
        with self.assertRaises(ValueError):
            enrich({"bomFormat": "CycloneDX", "metadata": {"component": {"bom-ref": "app"}},
                "components": [{"bom-ref": "pkg:generic/quickjs@2026-06-04", "license": "wrong"}]}, self.pin)

    def test_compression_native_source_and_original_notices_are_accounted_separately_from_binary_hashes(self):
        project = Path(__file__).resolve().parents[1]
        compression = verify_compression(project)
        bom = {"bomFormat": "CycloneDX", "metadata": {"component": {"bom-ref": "app"}}}
        enrich(bom, self.pin, compression)
        first = copy.deepcopy(bom)
        enrich(bom, self.pin, compression)
        self.assertEqual(first, bom)
        native = bom["components"][-1]
        self.assertEqual("BSD-3-Clause", native["licenses"][0]["license"]["id"])
        self.assertEqual(compression["nativeSource"]["commit"], native["version"])
        self.assertNotIn("hashes", native)
        self.assertIn(native["bom-ref"], bom["dependencies"][0]["dependsOn"])
        paths = ["mihon-runtime/COMPRESSION.json", "gradle/libs.versions.toml"] + [
            "app/src/main/assets/licenses/" + item["file"] for item in compression["notices"]]
        for relative in paths:
            target = self.project / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(project / relative, target)
        notice = self.project / "app/src/main/assets/licenses" / compression["notices"][0]["file"]
        notice.write_text("altered")
        with self.assertRaisesRegex(ValueError, "licence notice changed"):
            verify_compression(self.project)

    def test_changed_extra_source_and_notice_are_rejected(self):
        source = self.directory / "upstream"
        (source / "extra.c").write_text("unexpected")
        with self.assertRaises(ValueError):
            verify_source(self.project)
        (source / "extra.c").unlink()
        (source / "VERSION").write_text("different")
        with self.assertRaises(ValueError):
            verify_source(self.project)
        (source / "VERSION").write_text("2026-06-04\n")
        (self.project / "app/src/main/assets/licenses/quickjs-MIT.txt").write_text("missing notice")
        with self.assertRaises(ValueError):
            verify_source(self.project)

    def test_source_path_cannot_escape_the_pin(self):
        self.pin["files"][0]["path"] = "../../outside.c"
        self.save()
        with self.assertRaises(ValueError):
            verify_source(self.project)

    def test_patch_requires_original_and_adapted_hashes_and_enters_bom(self):
        version = self.directory / "upstream/VERSION"
        original = hashlib.sha256(version.read_bytes()).hexdigest()
        version.write_bytes(b"2026-06-04\n\n")
        patch = {"path": "VERSION", "originalSha256": original,
            "sha256": hashlib.sha256(version.read_bytes()).hexdigest(), "reason": "test patch"}
        self.pin["patches"] = [patch]
        self.save()
        verify_source(self.project)
        bom = {"bomFormat": "CycloneDX", "metadata": {"component": {"bom-ref": "app"}}}
        enrich(bom, self.pin)
        self.assertEqual([patch], json.loads(bom["components"][0]["properties"][0]["value"]))
        for broken in (dict(patch, originalSha256="a" * 64), dict(patch, sha256="a" * 64),
            dict(patch, path="missing.c")):
            self.pin["patches"] = [broken]
            self.save()
            with self.assertRaises(ValueError):
                verify_source(self.project)
        self.pin["patches"] = [patch, patch]
        self.save()
        with self.assertRaises(ValueError):
            verify_source(self.project)


if __name__ == "__main__":
    unittest.main()
