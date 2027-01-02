"""Validate that the opt-in Android probe actually decoded all six previews."""
import base64
import binascii
import math
from pathlib import Path
import re
import xml.etree.ElementTree as ET

REPORT = Path("app/build/test-results/testDebugUnitTest/TEST-dev.chungjungsoo.gptmobile.data.photos.FreePhotoLiveTest.xml")
SOURCES = {"BRAVE", "GOOGLE", "BING", "DUCKDUCKGO", "GOOGLE_CSE", "QWANT"}

GATEWAY_ENGINES = {"brave.images", "google images", "bing images", "duckduckgo images", "google cse images", "qwant images"}


def verify_gateway_engines(engines):
    if sorted(engines) != sorted(GATEWAY_ENGINES):
        raise ValueError("The Gateway must probe the six supported image engines exactly once.")


def verify_gateway_previews(engine, response, matches):
    """Verify the selected provider and the actual thumbnail payload without printing URLs or bytes."""
    if engine not in GATEWAY_ENGINES or not isinstance(response, dict) or response.get("engine") != engine:
        raise ValueError("Wrong Gateway provider.")
    rows = response.get("results")
    if not isinstance(rows, list) or not 1 <= len(rows) <= 2:
        raise ValueError("Expected one or two Gateway previews.")
    for row in rows:
        encoded = row.get("preview") if isinstance(row, dict) else None
        if not isinstance(encoded, str) or not 0 < len(encoded) <= 409600:
            raise ValueError("Invalid Gateway preview size.")
        try:
            data = base64.b64decode(encoded, validate=True)
        except (ValueError, binascii.Error):
            raise ValueError("Invalid Gateway preview encoding.") from None
        if not any(matches(mime, data) for mime in ("image/jpeg", "image/png", "image/webp")):
            raise ValueError("Invalid Gateway image.")
    return len(rows)


def verify(root):
    cases = root.findall("testcase")
    if len(cases) != 1 or cases[0].get("name") != "everySourceReturnsADecodablePreview" or any(
        root.find(f".//{state}") is not None for state in ("skipped", "error", "failure")
    ):
        raise ValueError("The live test is missing, skipped or failed.")
    statuses = re.findall(
        r"^([A-Z_]+) PASS [1-9]\d* candidates, preview [1-9]\d*x[1-9]\d* ",
        "\n".join(node.text or "" for node in root.iter("system-err")),
        re.MULTILINE,
    )
    if sorted(statuses) != sorted(SOURCES):
        raise ValueError("All six sources must return one decoded preview each.")

    log = "\n".join(node.text or "" for node in root.iter("system-err"))
    sample = r"native=(\d+)x(\d+) displayed=(\d+)x(\d+) score=(\d+) marked=(true|false)"
    lines = re.findall(
        r"^([A-Z_]+) PASS [1-9]\d* candidates, preview [1-9]\d*x[1-9]\d* PRO " +
        sample + " ULTRA " + sample + r" \[", log, re.MULTILINE,
    )
    if sorted(row[0] for row in lines) != sorted(SOURCES):
        raise ValueError("Each provider must yield measurements for both PRO and Ultra.")
    for row in lines:
        for label, offset, edge, pixels in (("PRO", 1, 1536, 1600000), ("ULTRA", 7, 2048, 2400000)):
            width, height, w, h, score = map(int, row[offset:offset + 5])
            if min(width, height) < 48 or max(width, height) > 8192 or width * height > 12000000:
                raise ValueError(f"{row[0]} {label} invalid source dimensions")
            scale = min(1.0, edge / max(width, height), math.sqrt(pixels / (width * height)))
            expected = sorted((width * scale, height * scale))
            actual = sorted((w, h))
            if (not 1 <= score <= 10 or actual[-1] > edge or w * h > pixels or
                    any(a > n for a, n in zip(actual, sorted((width, height)))) or
                    any(abs(a - b) > 1.01 for a, b in zip(actual, expected))):
                raise ValueError(f"{row[0]} {label} blank, enlarged or unexpectedly downsampled preview")
            print(f"{row[0]} {label} native={width}x{height} displayed={w}x{h} score={score} marked={row[offset + 5]}")


if __name__ == "__main__":
    verify(ET.parse(REPORT).getroot())
    print("Verified live PRO and Ultra preview dimensions and pixel detail on all six sources.")
