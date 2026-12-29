"""Draws site/banner.png and site/apple-touch-icon.png: python3 banner.py, after node build.js.

It needs WeasyPrint, and pdftoppm from Poppler. Each picture keeps the SHA-256 of the page it was
drawn from, so that test.js can tell when one is out of date.
"""
import hashlib
import pathlib
import struct
import subprocess
import tempfile
import zlib

import weasyprint

here = pathlib.Path(__file__).resolve().parent


def with_text(png, key, value):
    """The PNG with a text chunk in front of its last one."""
    data = key.encode("latin-1") + b"\0" + value.encode("latin-1")
    chunk = struct.pack(">I", len(data)) + b"tEXt" + data + struct.pack(">I", zlib.crc32(b"tEXt" + data))
    end = png.rindex(b"IEND") - 4
    return png[:end] + chunk + png[end:]


for source, target, width, height in [
    ("banner.filled.html", "banner.png", 1200, 630),
    ("icon.html", "apple-touch-icon.png", 180, 180),
]:
    page = (here / source).read_bytes()
    with tempfile.TemporaryDirectory() as folder:
        pdf = pathlib.Path(folder, "page.pdf")
        weasyprint.HTML(string=page.decode(), base_url=str(here) + "/").write_pdf(pdf)
        subprocess.run(
            ["pdftoppm", "-png", "-singlefile", "-scale-to-x", str(width), "-scale-to-y", str(height),
             str(pdf), str(pdf.with_suffix(""))], check=True)
        png = pdf.with_suffix(".png").read_bytes()
    png = with_text(png, "Source", hashlib.sha256(page).hexdigest())
    (here.parent / "site" / target).write_bytes(png)
    print(f"{target}: {width} by {height}, {len(png):,} bytes")
