#!/usr/bin/env python3
"""Run one part of the Gateway suites from gateway/check_gateway.py.

Windows runners need three to four times as long as Linux for the SQLite commits in these suites. One
sequential job took 43 minutes with Python 3.12 and was stopped at its 55-minute limit with Python 3.13.
Every suite still runs exactly once, in its own process and with its own deadline. Parts are chosen by
name, so a new suite joins a part without a change here. The Gateway sources and their manifest stay as is.
"""
import argparse
import importlib.util
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# A thread dump of run 52573113773 showed this suite inside a synchronous SQLite commit at its 120-second
# deadline, after 57 tests that take 36 seconds on a faster Windows runner. It gets the allowance that
# check_gateway.py already gives to similar suites.
WINDOWS_ALLOWANCES = {'test_gateway_conversations.py': 300}


def load_gateway_check(root=ROOT):
    spec = importlib.util.spec_from_file_location('check_gateway', root / 'gateway/check_gateway.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def parse_part(value):
    match = re.fullmatch(r'([1-9][0-9]?)/([1-9][0-9]?)', value)
    if not match or int(match[1]) > int(match[2]):
        raise argparse.ArgumentTypeError('Use part/total, for example 1/2')
    return int(match[1]), int(match[2])


def select(patterns, part, total):
    """Neighbouring names often share slow fixtures, so parts take turns instead of halving the list."""
    return [pattern for index, pattern in enumerate(patterns) if index % total == part - 1]


def deadline(gateway, pattern, platform=None):
    platform = sys.platform if platform is None else platform
    ordinary = gateway.suite_timeout(pattern, platform)
    return max(ordinary, WINDOWS_ALLOWANCES.get(pattern, 0)) if platform == 'win32' else ordinary


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--part', type=parse_part, required=True)
    part, total = parser.parse_args(arguments).part
    sys.stdout.reconfigure(encoding='utf-8')
    sys.stderr.reconfigure(encoding='utf-8')
    gateway = load_gateway_check()
    root = ROOT / 'gateway'
    patterns = select(gateway.suite_patterns(root), part, total)
    if not patterns:
        print('This part has no suites', flush=True)
        return 1
    failures = [pattern for pattern in patterns
                if not gateway.run_suite(root, pattern, timeout=deadline(gateway, pattern))]
    if part == 1:
        bridge = subprocess.run(['node', '--test', str(root / 'tests/test_gateway_browser_bridge.mjs')], timeout=30)
        if bridge.returncode:
            failures.append('browser bridge')
    print(f'Part {part}/{total}: {len(patterns)} suites, {len(failures)} failed', flush=True)
    for name in failures:
        print(f'  {name}', flush=True)
    return int(bool(failures))


if __name__ == '__main__':
    sys.exit(main())
