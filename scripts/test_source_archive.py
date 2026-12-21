from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest

from source_archive import REQUIRED, PREFIX, build_source_archive


class SourceArchiveTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="anilife-source-fixture-")
        self.project = Path(self.temporary.name).resolve()
        assert self.project.is_relative_to(Path(tempfile.gettempdir()).resolve())
        self.addCleanup(self.temporary.cleanup)
        self.run_git("init", "-q")
        for name in REQUIRED:
            path = self.project / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(("Original committed " + name + "\n").encode())
        (self.project / ".gitignore").write_text(".private/\n.env.infrastructure.local\n", encoding="utf-8")
        self.run_git("add", "--", *sorted(REQUIRED), ".gitignore")
        self.run_git("update-index", "--chmod=+x", "gradlew")
        self.commit()
        self.revision = self.run_git("rev-parse", "HEAD").decode().strip()
        self.output = self.project / "dist/Anilife-source.tar.gz"

    def run_git(self, *args):
        return subprocess.check_output(["git", "-c", "user.name=Source Fixture", "-c", "user.email=source@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + str(self.project / "no-hooks"), *args],
            cwd=self.project, stderr=subprocess.PIPE)

    def commit(self):
        self.run_git("commit", "-qm", "Source fixture")

    def test_archive_matches_commit_not_local_changes_and_keeps_executable_wrapper(self):
        (self.project / "README.md").write_text("Uncommitted change", encoding="utf-8")
        (self.project / ".private").mkdir()
        (self.project / ".private/test.txt").write_text("Untracked fixture", encoding="utf-8")
        (self.project / ".env.infrastructure.local").write_text("Not a real secret", encoding="utf-8")
        result = build_source_archive(self.project, self.revision, self.output)
        self.assertEqual(self.revision, result["commit"])
        self.assertEqual(len(REQUIRED) + 1, result["files"])
        with tarfile.open(self.output) as archive:
            self.assertEqual(b"Original committed README.md\n", archive.extractfile(PREFIX + "/README.md").read())
            self.assertTrue(archive.getmember(PREFIX + "/gradlew").mode & 0o111)
            self.assertFalse(any(".private/" in member.name or member.name.endswith(".env.infrastructure.local") for member in archive))

    def test_tracked_private_file_is_rejected_before_an_archive_is_written(self):
        (self.project / ".private").mkdir()
        (self.project / ".private/test.txt").write_text("Not a real secret", encoding="utf-8")
        self.run_git("add", "-f", "--", ".private/test.txt"); self.commit()
        revision = self.run_git("rev-parse", "HEAD").decode().strip()
        with self.assertRaises(ValueError):
            build_source_archive(self.project, revision, self.output)
        self.assertFalse(self.output.exists())

    def test_invalid_revision_and_existing_output_do_not_change_prior_artifacts(self):
        with self.assertRaises(ValueError):
            build_source_archive(self.project, "main", self.output)
        self.output.parent.mkdir(); self.output.write_bytes(b"Previous reviewed source archive")
        with self.assertRaises(FileExistsError):
            build_source_archive(self.project, self.revision, self.output)
        self.assertEqual(b"Previous reviewed source archive", self.output.read_bytes())


if __name__ == "__main__":
    unittest.main()
