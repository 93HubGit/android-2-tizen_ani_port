#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
import pathlib, tempfile, zipfile, shutil, subprocess, struct, zlib, xml.etree.ElementTree as ET
root = pathlib.Path(__file__).resolve().parent
out = root / "dist" / "Anilife-Tizen-0.2.2-unsigned.wgt"
out.parent.mkdir(exist_ok=True)
def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag+data)&0xffffffff)
with tempfile.TemporaryDirectory() as td:
    stage=pathlib.Path(td)
    for p in sorted((root/"web").iterdir()):
        if p.is_file(): shutil.copy(p,stage/p.name)
    licence=root.parent/"LICENSE"
    if "GPL-3.0-only" not in licence.read_text()[:500]: raise SystemExit("Unexpected upstream licence")
    shutil.copy(licence,stage/"LICENSE")
    shutil.copy(root/"README.md",stage/"PORT-NOTICE.md")
    # Original generated diagnostic clip; no third-party film or stream bundled.
    subprocess.run(["ffmpeg","-hide_banner","-loglevel","error","-f","lavfi","-i","testsrc=size=640x360:rate=24","-f","lavfi","-i","sine=frequency=440:sample_rate=48000","-t","60","-af","volume=0.08","-c:v","libx264","-profile:v","baseline","-pix_fmt","yuv420p","-c:a","aac","-movflags","+faststart",str(stage/"test.mp4")],check=True)
    pixels=b"".join(b"\x00"+b"".join(bytes((110,218,185)) if 42<=x<=88 and abs(y-64)<=int((88-x)*.8) else bytes((22,43,57)) for x in range(128)) for y in range(128))
    (stage/"icon.png").write_bytes(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",128,128,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(pixels))+chunk(b"IEND",b""))
    ET.parse(stage/"config.xml")
    with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED) as z:
        for p in sorted(stage.iterdir()): z.write(p,p.name)
    with zipfile.ZipFile(out) as z:
        assert z.testzip() is None
        assert {"config.xml","index.html","provider.js","player.js","app.js","test.mp4","icon.png","LICENSE","PORT-NOTICE.md","NOTICE","test.vtt","tessel-cues.js","subtitles.js","remote.js"}<=set(z.namelist())
print(out)
