"""Run isolated legacy suites, v14 integration/fault tests and browser checks."""
import subprocess
import os
import re
import sys
from pathlib import Path

STRESS_SUITE = 'test_gateway_diagnostic_stress.py'
RECEIPT_QUALIFICATION_SUITE = 'test_github_intelligence_receipt_qualification.py'
WINDOWS_ENGINEERING_SUITE = 'test_gateway_v14_engineering.py'
WINDOWS_GRAPH_INDEX_SUITE = 'test_gateway_graph_index_jobs.py'
WINDOWS_REPOSITORY_INDEX_SUITE = 'test_gateway_repository_index_sync.py'
WINDOWS_SOURCE_AUTHORITY_SUITE = 'test_gateway_engineering_source_authority.py'
WINDOWS_EXTERNAL_REFERENCE_SUITE = 'test_gateway_external_reference_cli.py'


def suite_timeout(pattern, platform=None):
    """Bound each suite without treating slow Windows SQLite commits as a hang."""
    if pattern == STRESS_SUITE:
        return 600
    if pattern == WINDOWS_ENGINEERING_SUITE and (sys.platform if platform is None else platform) == 'win32':
        # The 1,000-checkpoint durability regression uses real FULL-sync SQLite
        # transactions. On Windows runners it can exceed the ordinary 120s gate.
        # Preserve the entire test and its faulthandler watchdog with a finite cap.
        return 480
    if pattern in {WINDOWS_GRAPH_INDEX_SUITE, WINDOWS_REPOSITORY_INDEX_SUITE} and (sys.platform if platform is None else platform) == 'win32':
        # The Windows 3.12 CI watchdog captured a synchronous SQLite commit,
        # followed by two completed tests and the next test starting. Keep
        # every durability and shutdown assertion, plus the hard deadline;
        # allow the graph-index durability suites a bounded Windows allowance.
        return 300
    if pattern in {WINDOWS_SOURCE_AUTHORITY_SUITE, WINDOWS_EXTERNAL_REFERENCE_SUITE} and (sys.platform if platform is None else platform) == 'win32':
        # These suites exercise multiple durable SQLite commits through real
        # Gateway transitions. Hosted Windows Python 3.13 can spend most of
        # the ordinary deadline in filesystem and TestClient worker waits;
        # retain every assertion and a finite deadline for genuine stalls.
        return 300
    return 120


def run_suite(root, pattern, timeout=120):
    # Print the blocked test and all Python thread stacks before the hard
    # deadline. Keep the deadline and failure result, including on Windows.
    # The former aggregate's first module added this runtime import root for
    # later files. Each isolated child needs the same explicit source root.
    runner = ('import faulthandler,runpy,sys; '
              f'sys.path.insert(0, {str(root)!r}); '
              f'faulthandler.dump_traceback_later({max(1, timeout - 20)}); '
              'runpy.run_module("unittest", run_name="__main__")')
    try:
        result = subprocess.run([sys.executable, '-u', '-c', runner, 'discover', '-v', '-s', str(root / 'tests'), '-p', pattern],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding='utf-8', timeout=timeout,
                                env={**{key: value for key, value in os.environ.items()
                                        if not key.upper().startswith('GIT_')}, 'PYTHONIOENCODING': 'utf-8'})
    except subprocess.TimeoutExpired as error:
        output = error.output or ''
        if isinstance(output, bytes):
            output = output.decode('utf-8', errors='replace')
        print(f'{pattern}: FAILED (suite exceeded {timeout}s)', flush=True)
        print(output, flush=True)
        return False
    summary = [line for line in result.stdout.splitlines()
               if line.startswith(('Ran ', 'OK', 'FAILED')) or 'Durable diagnostic stress:' in line]
    print(pattern + ': ' + '; '.join(summary), flush=True)
    # unittest discovery exits successfully even when the pattern matches no
    # tests. A required suite is not qualified by an empty execution.
    executed = any(re.match(r'^Ran [1-9][0-9]* tests?\b', line) for line in summary)
    # The hermetic receipt qualification suite must execute every case;
    # unittest also returns zero for skips and expected failures. Preserve
    # legitimate environment-dependent skips in the other Gateway suites.
    receipt_complete = pattern != RECEIPT_QUALIFICATION_SUITE or (bool(summary) and summary[-1] == 'OK')
    if result.returncode or not executed or not receipt_complete:
        if not executed:
            print(f'{pattern}: FAILED (no executed tests reported)', flush=True)
        elif not receipt_complete:
            print(f'{pattern}: FAILED (required receipt tests did not all pass)', flush=True)
        print(result.stdout, flush=True)
    return result.returncode == 0 and executed and receipt_complete


def suite_patterns(root):
    suites = [p.name for p in sorted((root / 'tests').glob('test_gateway_*.py'))
              if p.name != STRESS_SUITE]
    # Marketplace, download integrity and model discovery are part of the shipped image engine.
    suites.extend(p.name for p in sorted((root / 'tests').glob('test_image_*.py')) if p.name not in suites)
    # Exercise the managed Windows 3D installer and its legacy download and GLB boundaries.
    suites.extend(p.name for p in sorted((root / 'tests').glob('test_mesh_*.py')))
    # Keep explicitly required suites outside the legacy naming convention
    # in the same isolated, fail-closed execution gate.
    suites.extend(name for name in ('test_private_inference.py', 'test_retrieval_local.py',
                                   'test_retrieval_comparison.py', 'test_web_crawl_auto.py',
                                   'test_web_intelligence.py', 'test_network_image_access.py', RECEIPT_QUALIFICATION_SUITE)
                  if name not in suites)
    suites.append(STRESS_SUITE)
    return suites


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    sys.stderr.reconfigure(encoding='utf-8')
    root = Path(__file__).resolve().parent
    failures = []
    # Apply the existing per-file deadline to v14 too. Bundling its 294 cases
    # into one subprocess makes cumulative Windows I/O compete for one 120s
    # deadline even when every individual test continues making progress.
    for pattern in suite_patterns(root):
        # Disk-heavy durability and endurance workloads retain finite, platform-appropriate watchdogs.
        # Ordinary suites still fail if they run longer than 120 seconds.
        if not run_suite(root, pattern, timeout=suite_timeout(pattern)):
            failures.append(pattern)
    result = subprocess.run(['node', '--test', str(root / 'tests/test_gateway_browser_bridge.mjs')], timeout=30)
    if result.returncode:
        failures.append('browser bridge')
    return bool(failures)


if __name__ == '__main__':
    sys.exit(main())
