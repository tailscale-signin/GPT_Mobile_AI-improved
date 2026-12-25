"""Measure an installed variant on a dedicated test device. No user data is cleared."""
import argparse
import json
from pathlib import Path
import re
import statistics
import subprocess
import time


def shell(*args):
    return subprocess.check_output(["adb", "shell", *args], text=True).strip()


def battery_counter():
    match = re.search(r"Charge counter:\s*(\d+)", shell("dumpsys", "battery"), re.I)
    return int(match[1]) if match else None


def memory_pss(package):
    match = re.search(r"TOTAL PSS:\s*(\d+)", shell("dumpsys", "meminfo", package))
    return int(match[1]) if match else None


def private_storage(package):
    # run-as is available for debuggable builds only. Release builds can export a report in-app.
    result = subprocess.run(["adb", "shell", "run-as", package, "du", "-sk", "."],
                            text=True, capture_output=True)
    match = re.match(r"\s*(\d+)\s", result.stdout) if result.returncode == 0 else None
    return int(match[1]) * 1024 if match else None


def storage_report(path, package):
    report = json.loads(path.read_text())
    if report.get("schema") != 1 or report.get("package") != package:
        raise ValueError("Storage report does not match the package")
    for field in ("privateBytes", "externalBytes", "nativeBytes"):
        if type(report.get(field)) is not int or report[field] < 0:
            raise ValueError("Invalid storage report")
    return report


def answer_receipt(path):
    report = json.loads(path.read_text())
    value = report.get("first_answer_ms")
    if report.get("schema") != "engine21.delivery.v1" or type(value) is not int or value < 0:
        raise ValueError("Expected a completed intelligence delivery receipt with first_answer_ms")
    return {"firstAnswerMs": value, "outcome": report.get("outcome"),
            "provenance": "user-supplied receipt; route and device require independent verification"}


def measure(package, runs, sample_seconds=0, storage=None, answer=None):
    paths = [line.removeprefix("package:") for line in shell("pm", "path", package).splitlines()]
    if not paths:
        raise RuntimeError("Package missing")
    component = shell("cmd", "package", "resolve-activity", "--brief", "-a",
                      "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                      package).splitlines()[-1]
    if not component.startswith(package + "/"):
        raise RuntimeError("Cannot identify the launcher")
    times = []
    for _ in range(runs):
        result = shell("am", "start", "-S", "-W", "-n", component)
        match = re.search(r"TotalTime: (\d+)", result)
        if not match or "Status: ok" not in result or "LaunchState: COLD" not in result:
            raise RuntimeError(result)
        times.append(int(match[1]))
    pss = memory_pss(package)
    before = battery_counter() if sample_seconds else None
    if sample_seconds:
        time.sleep(sample_seconds)
    after = battery_counter() if sample_seconds else None
    private_bytes = private_storage(package) if storage is None else storage["privateBytes"]
    apk_bytes = sum(int(shell("stat", "-c", "%s", p)) for p in paths)
    return dict(privateDataBytes=private_bytes, storageReport=storage,
                totalObservedBytes=(apk_bytes + private_bytes + storage["externalBytes"] + storage["nativeBytes"]) if storage else None,
                answer=answer, pssKiB=pss, batterySampleSeconds=sample_seconds, chargeBeforeMicroAh=before,
                chargeAfterMicroAh=after, device=shell("getprop", "ro.build.fingerprint"), package=package,
                apkBytes=apk_bytes,
                files=[p.split("/")[-1] for p in paths], coldLaunchMs=times,
                medianMs=statistics.median(times))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runs", type=int, default=10)
    parser.add_argument("--sample-seconds", type=int, default=0)
    parser.add_argument("--geniex", action="store_true")
    parser.add_argument("--storage-report", type=Path, help="Export from the same installed app and device")
    parser.add_argument("--answer-receipt", type=Path, help="Exported intelligence delivery receipt")
    args = parser.parse_args()
    if args.runs < 1 or args.sample_seconds < 0:
        parser.error("At least one launch required")
    package = "dev.melo.gptmobile.improved" + (".geniex" if args.geniex else "")
    storage = storage_report(args.storage_report, package) if args.storage_report else None
    answer = answer_receipt(args.answer_receipt) if args.answer_receipt else None
    print(json.dumps(measure(package, args.runs, args.sample_seconds, storage, answer)))
