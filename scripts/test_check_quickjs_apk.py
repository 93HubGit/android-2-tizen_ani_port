import struct
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from check_quickjs_apk import JNI_METHODS, NOTICE, check_apk
from test_check_elf_alignment import elf64
from native_sbom import verify_compression
from source_notices import verify_notices


class QuickJsApkTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.apk = Path(self.temporary.name) / "test.apk"
        self.text = "\n".join(".method public final native " + signature + "\n.end method" for signature in JNI_METHODS)
        self.text += "\n.method public final extractHtml([BZ)[B\n.end method"
        self.backport = ".class public final Lj$/time/LocalTime;\n.super Ljava/lang/Object;\n"

    def disassembler(self, command, **kwargs):
        self.assertEqual("--class", command[-3])
        selected = command[-2]
        self.assertIn(selected, ("com.anilili.data.extensions.QuickJsNative", "j$.time.LocalTime"))
        self.assertEqual(str(self.apk), command[-1])
        self.assertNotIn("shell", kwargs)
        return subprocess.CompletedProcess(command, 0,
            self.backport if selected == "j$.time.LocalTime" else self.text, "")

    def archive(self, alignment=16384, machine=183, missing_abi=False, notice=True, zstd=True, zstd_alignment=16384, zstd_machine=183, source_notices=True):
        library = bytearray(elf64(alignment))
        struct.pack_into("<H", library, 18, machine)
        with zipfile.ZipFile(self.apk, "w") as archive:
            archive.writestr("lib/arm64-v8a/libanilife_quickjs.so", library)
            if zstd:
                codec = bytearray(elf64(zstd_alignment))
                struct.pack_into("<H", codec, 18, zstd_machine)
                archive.writestr("lib/arm64-v8a/libzstd-kmp.so", codec)
            if notice:
                archive.writestr("assets/licenses/quickjs-MIT.txt", NOTICE.read_bytes())
            project = Path(__file__).resolve().parents[1]
            if source_notices:
                for path, data in verify_notices(project).items():
                    archive.writestr("assets/" + path, data)
            for item in verify_compression(project)["notices"]:
                archive.writestr("assets/licenses/" + item["file"], (project / "app/src/main/assets/licenses" / item["file"]).read_bytes())
            if missing_abi:
                archive.writestr("lib/x86/libother.so", b"other")

    @patch("check_quickjs_apk.subprocess.run")
    def test_requires_definitions_not_just_names(self, run):
        self.archive()
        run.side_effect = self.disassembler
        self.assertEqual(1, check_apk(self.apk, "java", Path("analyzer.jar")))
        self.assertEqual(["com.anilili.data.extensions.QuickJsNative", "j$.time.LocalTime"],
            [call.args[0][-2] for call in run.call_args_list])
        self.assertIn("-Dcom.android.sdklib.toolsdir=.", run.call_args.args[0])
        self.assertNotIn("shell", run.call_args.kwargs)
        original = self.text
        self.text = original.replace("native respond", "respond")
        with self.assertRaisesRegex(ValueError, "missing native declaration"):
            check_apk(self.apk, "java", Path("analyzer.jar"))
        self.text = original.replace("extractHtml([BZ)[B", "other([BZ)[B")
        with self.assertRaisesRegex(ValueError, "missing HTML callback"):
            check_apk(self.apk, "java", Path("analyzer.jar"))
        run.side_effect = None
        run.return_value = subprocess.CompletedProcess([], 1, "Lcom/anilili/data/extensions/QuickJsNative;", "missing definition")
        with self.assertRaisesRegex(ValueError, "could not resolve"):
            check_apk(self.apk, "java", Path("analyzer.jar"))

    @patch("check_quickjs_apk.subprocess.run")
    def test_time_backport_requires_the_selected_definition_not_a_type_reference(self, run):
        self.archive()
        run.side_effect = self.disassembler
        for output in ("Lj$/time/LocalTime;", ".class public Ljava/time/LocalTime;\n",
                       ".class public Lj$/time/LocalDate;\n", ""):
            with self.subTest(output=output):
                self.backport = output
                with self.assertRaisesRegex(ValueError, "time backport definition"):
                    check_apk(self.apk, "java", Path("analyzer.jar"))
        run.side_effect = [subprocess.CompletedProcess([], 0, self.text, ""),
            subprocess.CompletedProcess([], 1, ".class public Lj$/time/LocalTime;\n", "error")]
        with self.assertRaisesRegex(ValueError, "time backport definition"):
            check_apk(self.apk, "java", Path("analyzer.jar"))

    def test_all_packaged_abis_need_the_runtime(self):
        self.archive(missing_abi=True)
        with self.assertRaisesRegex(ValueError, "missing for x86"):
            check_apk(self.apk, "java", Path("analyzer.jar"))

    def test_machine_and_page_alignment_must_match(self):
        self.archive(alignment=4096)
        with self.assertRaisesRegex(ValueError, "alignment"):
            check_apk(self.apk, "java", Path("analyzer.jar"))
        self.archive(machine=62)
        with self.assertRaisesRegex(ValueError, "wrong QuickJS machine"):
            check_apk(self.apk, "java", Path("analyzer.jar"))

    def test_notice_must_ship_in_the_apk(self):
        self.archive(notice=False)
        with self.assertRaisesRegex(ValueError, "licence notice"):
            check_apk(self.apk, "java", Path("analyzer.jar"))

    def test_comics_codec_needs_android_native_bytes_and_matching_alignment_and_machine(self):
        for options, message in (({"zstd": False}, "Zstd missing"),
                                 ({"zstd_alignment": 4096}, "Zstd LOAD alignment"),
                                 ({"zstd_machine": 62}, "wrong Zstd machine")):
            with self.subTest(options=options):
                self.archive(**options)
                with self.assertRaisesRegex(ValueError, message):
                    check_apk(self.apk, "java", Path("analyzer.jar"))

    def test_received_runtime_notices_must_ship_with_actual_apk_bytes(self):
        self.archive(source_notices=False)
        with self.assertRaisesRegex(ValueError, "received-source licence notice"):
            check_apk(self.apk, "java", Path("analyzer.jar"))


if __name__ == "__main__":
    unittest.main()
