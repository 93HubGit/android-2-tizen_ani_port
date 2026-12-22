#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Sign an unsigned development WGT for the TV emulator only.

Requires official Tizen Studio and pexpect. Generates a throwaway author
certificate; uses the SDK's public test distributor, never a Samsung
account credential. Do not publish this emulator-signed WGT.
"""
import argparse
import pathlib
import secrets
import shutil
import subprocess
import tempfile
import zipfile
import pexpect

def main():
    p = argparse.ArgumentParser()
    p.add_argument("sdk", type=pathlib.Path)
    p.add_argument("unsigned", type=pathlib.Path)
    p.add_argument("output", type=pathlib.Path)
    args = p.parse_args()
    cli = str(args.sdk.resolve() / "tools/ide/bin/tizen")
    profile = "AnilifeQA" + secrets.token_hex(4)
    password = secrets.token_hex(20)
    # Published SDK default for the bundled public emulator distributor.
    distributor_password = "tizenpkcs12passfordsigner"
    with tempfile.TemporaryDirectory(prefix="anilife-qa-") as d:
        root = pathlib.Path(d)
        app = root / "app"
        app.mkdir()
        with zipfile.ZipFile(args.unsigned) as z:
            for item in z.infolist():
                path = pathlib.PurePosixPath(item.filename)
                if path.is_absolute() or ".." in path.parts:
                    raise ValueError("Unsafe WGT entry")
            z.extractall(app)
        def run(*argv):
            subprocess.run([cli, *argv], check=True)
        run("certificate", "-a", profile, "-n", "AnilifeQA", "-p", password,
            "-f", "author", "--", str(root))
        run("security-profiles", "add", "-n", profile, "-a", str(root / "author.p12"),
            "-p", password, "-A", "-f")
        run("cli-config", "profiles.path=" + str(pathlib.Path.home() / "tizen-studio-data/profile/profiles.xml"))
        child = pexpect.spawn(cli, ["package", "-t", "wgt", "-s", profile, "--", str(app)],
                              encoding="utf-8", timeout=90)
        try:
            for _ in range(12):
                idx = child.expect(["Author password:", r"Save author password[\s\S]*?\?",
                                    "Distributor1 password:", r"Save distributor1 password[\s\S]*?\?",
                                    pexpect.EOF, pexpect.TIMEOUT])
                print(child.before.replace(password, "[redacted]").replace(distributor_password, "[redacted]"), flush=True)
                if idx == 0:
                    child.sendline(password)
                elif idx in (1, 3):
                    child.sendline("N")
                elif idx == 2:
                    child.sendline(distributor_password)
                elif idx == 4:
                    break
                else:
                    raise RuntimeError("Unexpected signing prompt")
            else:
                raise RuntimeError("Too many signing prompts")
        finally:
            child.close()
        if child.exitstatus != 0:
            raise RuntimeError("Tizen package failed")
        packages = list(app.glob("*.wgt"))
        if len(packages) != 1:
            raise RuntimeError("Expected one signed WGT")
        with zipfile.ZipFile(packages[0]) as z:
            if not {"author-signature.xml", "signature1.xml"}.issubset(z.namelist()) or z.testzip() is not None:
                raise RuntimeError("WGT signatures or archive invalid")
        args.output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(packages[0], args.output)
        print("Emulator-only signed WGT verified; do not distribute.")

if __name__ == "__main__":
    main()
