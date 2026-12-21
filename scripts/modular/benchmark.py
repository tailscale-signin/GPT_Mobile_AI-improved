"""Measure an installed variant on a dedicated test device. No user data is cleared."""
import argparse
import json
import re
import statistics
import subprocess


def shell(*args):
    return subprocess.check_output(["adb", "shell", *args], text=True).strip()


def measure(package, runs):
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
    return dict(device=shell("getprop", "ro.build.fingerprint"), package=package,
                apkBytes=sum(int(shell("stat", "-c", "%s", p)) for p in paths),
                files=[p.split("/")[-1] for p in paths], coldLaunchMs=times,
                medianMs=statistics.median(times))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runs", type=int, default=10)
    parser.add_argument("--geniex", action="store_true")
    args = parser.parse_args()
    if args.runs < 1:
        parser.error("At least one launch required")
    print(json.dumps(measure("dev.melo.gptmobile.improved" + (".geniex" if args.geniex else ""), args.runs)))
