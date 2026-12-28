"""Validate that the opt-in Android probe actually decoded all six previews."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

REPORT = Path("app/build/test-results/testDebugUnitTest/TEST-dev.chungjungsoo.gptmobile.data.photos.FreePhotoLiveTest.xml")
SOURCES = {"BRAVE", "GOOGLE", "BING", "DUCKDUCKGO", "GOOGLE_CSE", "QWANT"}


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


if __name__ == "__main__":
    verify(ET.parse(REPORT).getroot())
    print("Verified live thumbnail delivery for all six free photo sources.")
