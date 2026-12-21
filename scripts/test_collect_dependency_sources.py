import hashlib
import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

from collect_dependency_sources import checked_candidate, inspect, SameOriginRedirect


class DependencySourceCollectionTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.path = Path(self.temporary.name) / "source.tar.gz"
        self.row = dict(name="rhino-fixture-source.tar.gz", repository="mozilla/rhino", revision="a" * 40,
            coordinates=["fixture"], license="MPL-2.0", requiredFiles=["LICENSE.txt", "gradlew"], licenseFiles=["LICENSE.txt"])
        self.prefix = "rhino-" + "a" * 40

    def archive(self, extra=(), omit=()):
        with tarfile.open(self.path, "w:gz") as archive:
            for name, data in [("LICENSE.txt", b"Original licence notice\n"), ("gradlew", b"original build instructions\n"), (".gitmodules", b"upstream test submodule\n")]:
                if name in omit: continue
                member = tarfile.TarInfo(self.prefix + "/" + name); member.size = len(data)
                archive.addfile(member, io.BytesIO(data))
            for member, data in extra:
                member.size = len(data)
                archive.addfile(member, io.BytesIO(data) if member.isfile() else None)

    def test_exact_archive_records_original_notices_and_submodule_boundary_without_extracting(self):
        self.archive()
        report = inspect(self.path, self.row)
        self.assertEqual(3, report["files"])
        self.assertTrue(report["hasGitmodules"])
        self.assertEqual(hashlib.sha256(self.path.read_bytes()).hexdigest(), report["sha256"])
        self.assertEqual(hashlib.sha256(b"Original licence notice\n").hexdigest(), report["licenseEvidence"][0]["sha256"])
        self.assertFalse((self.path.parent / self.prefix).exists())

    def test_wrong_root_duplicate_noncanonical_and_traversal_paths_are_rejected(self):
        for name in ["elsewhere/file", self.prefix + "/LICENSE.txt", self.prefix + "/../escape", self.prefix + "/./alias", self.prefix + "/drive:file"]:
            with self.subTest(name=name):
                self.archive([(tarfile.TarInfo(name), b"fixture")])
                with self.assertRaises(ValueError): inspect(self.path, self.row)

    def test_missing_license_escape_links_devices_and_expansion_fail_closed(self):
        self.archive(omit=["LICENSE.txt"])
        with self.assertRaises(ValueError): inspect(self.path, self.row)
        for kind in [tarfile.SYMTYPE, tarfile.CHRTYPE, tarfile.LNKTYPE]:
            member = tarfile.TarInfo(self.prefix + "/unsafe"); member.type = kind; member.linkname = "../../outside"
            self.archive([(member, b"")])
            with self.assertRaises(ValueError): inspect(self.path, self.row)
        self.archive()
        with patch("collect_dependency_sources.MAX_EXPANDED", 1):
            with self.assertRaises(ValueError): inspect(self.path, self.row)

    def test_source_origins_and_revisions_are_fixed_without_following_redirects(self):
        self.assertEqual("https://codeload.github.com/mozilla/rhino/tar.gz/" + "a" * 40, checked_candidate(self.row))
        for key, value in [("repository", "attacker/source"), ("revision", "main"), ("name", "../source.tar.gz"), ("licenseFiles", ["../LICENSE"])]:
            with self.subTest(key=key):
                with self.assertRaises(ValueError): checked_candidate({**self.row, key: value})
        for target in ["https://evil.example/archive", "https://codeload.github.com/other"]:
            with self.assertRaises(ValueError): SameOriginRedirect().redirect_request(None, None, 302, None, None, target)


if __name__ == "__main__":
    unittest.main()
