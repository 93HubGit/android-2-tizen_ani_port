from pathlib import Path
import tempfile
import unittest
import hashlib
from unittest.mock import patch

from source_notices import COPIES, HEADERS, expected_notices, verify_notices


class SourceNoticesTest(unittest.TestCase):
    def setUp(self):
        pins = patch.dict("source_notices.PINNED_SOURCES", {}, clear=True)
        pins.start(); self.addCleanup(pins.stop)
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.project = Path(self.temporary.name)
        for index, source in enumerate(COPIES.values()):
            target = self.project / source
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(f"Original full licence {index}\r\n".encode())
        for source in HEADERS.values():
            target = self.project / source
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(b"/*\r\n * Copyright original contributor\r\n * Complete licence notice\r\n */\r\npackage fixture\r\n")

    def sync(self):
        for path, data in expected_notices(self.project).items():
            target = self.project / "app/src/main/assets" / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)

    def test_copies_whole_licences_and_exact_original_headers_without_source_code(self):
        self.sync()
        notices = verify_notices(self.project)
        self.assertEqual(len(COPIES) + len(HEADERS), len(notices))
        for target in HEADERS:
            self.assertIn(b"Copyright original contributor\r\n", notices[target])
            self.assertNotIn(b"package fixture", notices[target])

    def test_missing_modified_or_changed_source_notices_fail_closed(self):
        self.sync()
        target = self.project / "app/src/main/assets/licenses/mihon-Apache-2.0.txt"
        target.unlink()
        with self.assertRaises(FileNotFoundError):
            verify_notices(self.project)
        self.sync(); target.write_bytes(b"incorrect attribution")
        with self.assertRaises(ValueError):
            verify_notices(self.project)
        self.sync(); (self.project / COPIES["licenses/mihon-Apache-2.0.txt"]).write_bytes(b"Changed source licence")
        with self.assertRaises(ValueError):
            verify_notices(self.project)

    def test_matching_local_copies_cannot_rewrite_a_reviewed_dependency_notice(self):
        source = COPIES["licenses/rhino-NOTICE.txt"]
        original = (self.project / source).read_bytes()
        with patch.dict("source_notices.PINNED_SOURCES", {source: hashlib.sha256(original).hexdigest()}):
            self.sync(); verify_notices(self.project)
            (self.project / source).write_bytes(b"changed attribution")
            (self.project / "app/src/main/assets/licenses/rhino-NOTICE.txt").write_bytes(b"changed attribution")
            with self.assertRaises(ValueError): verify_notices(self.project)

    def test_absent_original_comment_is_not_replaced_with_invented_attribution(self):
        (self.project / next(iter(HEADERS.values()))).write_bytes(b"package fixture\n")
        with self.assertRaises(ValueError):
            expected_notices(self.project)


if __name__ == "__main__":
    unittest.main()
