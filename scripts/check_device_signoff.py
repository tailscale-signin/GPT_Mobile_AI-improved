#!/usr/bin/env python3
"""Require a maintainer's device checklist for the exact release commit, never a PR fixture."""
import json
import os
import re

CHECKS = ("windowsSetup", "pairingReconnect", "localGpu", "liveProviders",
          "paidImageRecovery", "paidTripoRecovery", "phonePerformance", "restoreWithDebugOff")


def validate(receipt, sha):
    if not re.fullmatch(r"[0-9a-f]{40}", sha) or not isinstance(receipt, dict) or receipt.get("sha") != sha:
        raise ValueError("Hardware review is missing or belongs to a different revision.")
    for key in ("reviewer", "phone", "pc", "evidence"):
        value = receipt.get(key)
        if not isinstance(value, str) or not value.strip() or len(value) > 240 or not value.isprintable():
            raise ValueError("Hardware review requires " + key)
    if not re.fullmatch(r"[a-zA-Z0-9-]{1,39}", receipt["reviewer"]):
        raise ValueError("Use the GitHub login of the reviewer.")
    if not isinstance(receipt.get("checks"), dict) or any(receipt["checks"].get(name) is not True for name in CHECKS):
        raise ValueError("Complete all phone and PC checks before publishing.")


if __name__ == "__main__":
    try:
        validate(json.loads(os.environ.get("NEXUS_DEVICE_SIGNOFF") or "null"), os.environ["GITHUB_SHA"])
    except ValueError as error:
        raise SystemExit(f"{error} See docs/release-device-checks.md.") from None
    print("Maintainer device checklist recorded for the release commit.")
