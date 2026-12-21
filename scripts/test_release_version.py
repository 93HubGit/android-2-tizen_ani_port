import subprocess
import sys
from pathlib import Path
import unittest

from release_version import validate_release_tag


class ReleaseVersionTest(unittest.TestCase):
    def test_existing_and_two_point_zero_stable_tags_are_valid(self):
        for value in ("v0.1.3", "v2.0.0", "v10.20.30", "v0.0.0"):
            with self.subTest(value=value):
                self.assertEqual(value, validate_release_tag(value))

    def test_prerelease_components_preserve_identity_without_numeric_leading_zeroes(self):
        for value in ("v0.1.0-beta.1", "v2.0.0-rc.1", "v2.0.0-alpha-x.0", "v2.0.0-1"):
            self.assertEqual(value, validate_release_tag(value))
        for value in ("v2.0.0-01", "v2.0.0-rc.01", "v2.0.0-", "v2.0.0-.rc", "v2.0.0-rc..1"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                validate_release_tag(value)

    def test_paths_shell_text_whitespace_and_ambiguous_versions_are_rejected(self):
        for value in ("", "2.0.0", "v02.0.0", "v2.00.0", "v2.0.00", "v2.0", "v2.0.0.1",
                      "v2.0.0+build.1", " v2.0.0", "v2.0.0\n", "v2.0.0\r", "v2.0.0\x00",
                      "v2.0.0/../../main", "v2.0.0;echo injected", "v2.0.0$(echo injected)",
                      "v2.0.0`echo injected`", "v2.0.0'", "v2.0.0-" + "x" * 128):
            with self.subTest(value=value), self.assertRaises(ValueError):
                validate_release_tag(value)

    def test_cli_fails_before_consumers_receive_invalid_input(self):
        script = Path(__file__).with_name("release_version.py")
        valid = subprocess.run([sys.executable, str(script), "v2.0.0"], capture_output=True)
        self.assertEqual(0, valid.returncode)
        invalid = subprocess.run([sys.executable, str(script), "v2.0.0;echo injected"], capture_output=True)
        self.assertNotEqual(0, invalid.returncode)
        self.assertNotIn(b"injected", invalid.stdout + invalid.stderr)


if __name__ == "__main__":
    unittest.main()
