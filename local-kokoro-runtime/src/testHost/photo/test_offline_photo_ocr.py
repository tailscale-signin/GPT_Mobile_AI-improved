"""Run the actual ONNX pair using a host CPU runtime and synthetic photos. No network."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
MODELS = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE.parents[3] / "app/src/main/assets/ocr"
ORT = os.environ.get("ORT_LIBRARY", "/usr/lib/x86_64-linux-gnu/libonnxruntime.so.1.21")
INCLUDE = os.environ.get("ORT_INCLUDE_DIR", str(HERE))
FONT = os.environ.get("OCR_TEST_FONT", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
EXPECTED = {
    "PP-OCRv6_det_tiny.onnx": "f42c0fbd294d95eac1a550e131b277dac97462c8025fa4b6c3cec1b7894bd3d5",
    "PP-OCRv6_rec_tiny.onnx": "38cd559cb4b24c5056592d981b13e086f9472db9b3c8968296f0d0c2b4a65531",
}


def check(work, size, items, transparent=False, bars=()):
    image = Image.new("RGBA", size, (0, 0, 0, 0) if transparent else "white")
    draw = ImageDraw.Draw(image)
    for bounds, color in bars:
        draw.rounded_rectangle(bounds, radius=9, fill=color)
    boxes = []
    for x, y, points, text in items:
        font = ImageFont.truetype(FONT, points)
        boxes.append(draw.textbbox((x, y), text, font=font))
        draw.text((x, y), text, fill="#182042", font=font)
    source = work / "pixels"
    source.write_bytes(image.tobytes("raw", "BGRA" if sys.byteorder == "little" else "ARGB"))
    result = subprocess.run(
        [work / "ocr", *(MODELS / name for name in EXPECTED), *map(str, size), source],
        capture_output=True, text=True, timeout=15
    )
    if result.returncode:
        raise RuntimeError(result.stderr[-800:])
    lines = [s.split(" ", 4) for s in result.stdout.splitlines()]
    got = [row[4] for row in lines]
    expected = [text for _, _, _, text in items]
    print(size, got, flush=True)
    assert got == expected, (got, expected)
    for row, (l, t, r, b) in zip(lines, boxes):
        x0, y0, x1, y1 = map(int, row[:4])
        assert x0 < (l + r) / 2 < x1 and y0 < (t + b) / 2 < y1, (row, boxes)


def main():
    for name, digest in EXPECTED.items():
        assert hashlib.sha256((MODELS / name).read_bytes()).hexdigest() == digest
    with TemporaryDirectory() as workdir:
        work = Path(workdir)
        subprocess.run([
            os.environ.get("CXX", "c++"), "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror", "-I", HERE.parents[1] / "main/cpp", "-I", INCLUDE,
            HERE / "offline_photo_ocr_test.cpp", ORT, "-o", work / "ocr",
        ], check=True)
        check(work, (512, 288), [(20, 15 + 52*n, 27, s) for n, s in enumerate(
            ["Nexus menu 2026", "Café ação España", "Revenue 42.5%", "April", "Total 128"])])
        check(work, (640, 256), [(28, 40, 28, "April"), (375, 40, 28, "125.50"),
                                (28, 128, 28, "May"), (375, 128, 28, "211.75")])
        check(work, (1200, 320), [(42, 75, 55, "Offline text recognition 2026")])
        check(work, (480, 160), [(34, 42, 32, "Offline 2026")], transparent=True)
        check(work, (256, 256), [])
        # Colored bars separate the labels from their scores. OCR must preserve
        # row order, exact digits and punctuation without reading the bars.
        bars = [((225, 41, 535, 71), "#11a698"),
                ((225, 153, 418, 183), "#8062ee"),
                ((225, 265, 348, 295), "#df6e37")]
        for scores in [("1,542,073", "1,281,950", "1,052,948"), ("72.5%", "31.8%", "26.5%")]:
            pairs = zip(("London", "Paris", "Madrid"), scores)
            items = [(x, 35 + 112 * row, 39, text) for row, (label, score) in enumerate(pairs)
                     for x, text in [(34, label), (575, score)]]
            check(work, (800, 352), items, bars=bars)


if __name__ == "__main__":
    main()
