#!/usr/bin/env python3
"""Capture, bind and deliver real Baseline/Startup Profiles to release builds.

Generation is unminified. The artifact is immutable evidence for a clean checkout,
not a performance claim. Release and optimized measurement variants consume the
same recorded human-readable rules; AGP/R8 rewrites them for each final DEX set.
"""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import uuid
import zipfile

from check_native_memory_smoke import check_instrumentation
from check_performance_results import identity as measurement_identity, launch_observation
from qualify_device_performance import adb, file_digest, installed_apks, require_installed_universal
from select_android_test_apk import select_apk

FORMAT = 'gptmobile.baseline-profile-delivery.v1'
MANIFEST = 'baseline-profile-delivery.json'
PROFILES = ('baseline-prof.txt', 'startup-prof.txt')
VARIANTS = ('release', 'benchmarkOptimized')
GENERATOR = 'dev.chungjungsoo.gptmobile.benchmark.BaselineProfileGenerator'
GENERATOR_TESTS = ('startup', 'criticalJourneys')
OPTIMIZED = 'dev.chungjungsoo.gptmobile.benchmark.OptimizedPerformanceBenchmark'
OPTIMIZED_TESTS = ('coldStartWithoutProfile', 'coldStartWithProfile', 'warmStartWithoutProfile', 'warmStartWithProfile',
                   'longChatWithoutProfile', 'longChatWithProfile', 'voiceUiWithoutProfile', 'voiceUiWithProfile')
APP_PREFIX = 'Ldev/chungjungsoo/gptmobile/'
FIXTURE_PREFIX = APP_PREFIX + 'presentation/ui/benchmark/'
MAX_PROFILE_BYTES = 8 * 1024 * 1024
MAX_RULE_LENGTH = 4096
MAX_FAILURE_DIAGNOSTIC_BYTES = 256 * 1024


def digest(data):
    return hashlib.sha256(data).hexdigest()


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, sort_keys=True) + '\n')


def source_identity(root):
    def git(*args):
        return subprocess.check_output(['git', '-C', str(root), *args], text=True, timeout=20).strip()
    sha, tree = git('rev-parse', 'HEAD'), git('rev-parse', 'HEAD^{tree}')
    if not re.fullmatch(r'[a-f0-9]{40}', sha) or not re.fullmatch(r'[a-f0-9]{40}', tree):
        raise ValueError('An exact Git commit and source tree are required')
    declared = os.environ.get('GITHUB_SHA')
    if declared and declared != sha:
        raise ValueError('Workflow SHA does not match the checked-out source')
    if git('status', '--porcelain', '--untracked-files=all'):
        raise ValueError('Profile delivery requires a clean source checkout; commit changes and regenerate')
    return {'commit': sha, 'tree': tree}


def package_for(runtime):
    if runtime not in ('legacy', 'geniex'):
        raise ValueError('Unknown native runtime')
    return 'dev.melo.gptmobile.improved' + ('.geniex' if runtime == 'geniex' else '')


def require_capture_device(runtime, read_adb=adb):
    package_for(runtime)
    abi = read_adb('shell', 'getprop', 'ro.product.cpu.abi')
    sdk = int(read_adb('shell', 'getprop', 'ro.build.version.sdk'))
    if sdk < 33:
        raise ValueError('Profile capture requires Android 13/API 33 or newer without assuming root access')
    if runtime == 'geniex' and abi != 'arm64-v8a':
        raise ValueError('GenieX capture requires the trusted ARM64 Android device; emulator translation is not assumed')
    return abi


def profile_rules(data, *, exclude_fixtures=False):
    if not data or len(data) > MAX_PROFILE_BYTES:
        raise ValueError('Generated profile is empty or exceeds its bounded size')
    rules = set()
    for line, row in enumerate(data.decode('utf-8').splitlines(), 1):
        rule = row.strip()
        if not rule or rule.startswith('#'):
            continue
        # AndroidX already removes stand-alone array classes and inline caches
        # when generating its portable P-format text. Array method parameters
        # and return descriptors remain valid, as do Kotlin $/mangled names.
        if len(rule) > MAX_RULE_LENGTH:
            # Report the offending method without dumping its large argument list into CI.
            owner = rule.partition('(')[0][:180]
            owner = re.sub(r'[^a-zA-Z0-9_$/;>.-]', '_', owner)
            raise ValueError(f'Profile rule on line {line} has {len(rule)} characters (limit {MAX_RULE_LENGTH}): {owner}')
        if not re.fullmatch(r'[HSP]*L[^\s;]+;(?:->[^\s]+)?', rule) or '*' in rule or '?' in rule:
            raise ValueError('Generated profile contains an invalid or wildcard rule')
        if exclude_fixtures and FIXTURE_PREFIX in rule:
            continue
        rules.add(rule)
    if not rules or not any(APP_PREFIX in rule and FIXTURE_PREFIX not in rule for rule in rules):
        raise ValueError('Generated profile has no application rules beyond the benchmark fixtures')
    if not exclude_fixtures and any(FIXTURE_PREFIX in rule for rule in rules):
        raise ValueError('Delivery profiles must not include benchmark-only fixture classes')
    return rules


def bounded_file(path, maximum=MAX_PROFILE_BYTES):
    if path.is_symlink() or not path.is_file() or path.stat().st_size > maximum:
        raise ValueError(f'Missing, linked or oversized evidence: {path.name}')
    return path.read_bytes()


def merge_generated(directory):
    result = {}
    for name in PROFILES:
        sources = sorted(directory.rglob('*-' + name))
        if not sources or len(sources) > 64:
            raise ValueError(f'Fresh named generator output is missing or ambiguous: {name}')
        if name == 'startup-prof.txt' and any('startup' not in p.name.removesuffix('-startup-prof.txt') for p in sources):
            raise ValueError('Only the actual app-entry journey may supply Startup Profile rules')
        combined = set()
        for path in sources:
            if path.resolve().is_relative_to(directory.resolve()):
                combined.update(profile_rules(bounded_file(path), exclude_fixtures=True))
            else:
                raise ValueError('Profile source escaped the fresh output directory')
        result[name] = ('\n'.join(sorted(combined)) + '\n').encode()
    # Startup rules are also ART rules, regardless of differing H/S/P annotations.
    result['baseline-prof.txt'] = ('\n'.join(sorted(profile_rules(result['baseline-prof.txt']) | profile_rules(result['startup-prof.txt']))) + '\n').encode()
    return result


def validate_delivery(directory, source, runtime, manifest_path=None):
    manifest = json.loads(bounded_file(manifest_path or directory / MANIFEST, 128 * 1024))
    if manifest.get('format') != FORMAT or manifest.get('source') != source or manifest.get('runtime') != runtime or manifest.get('targetPackage') != package_for(runtime):
        raise ValueError('Profiles belong to another source revision, tree or native runtime')
    if manifest.get('generatorVariant') != 'benchmark' or manifest.get('instrumentationTests') != list(GENERATOR_TESTS) or manifest.get('qualification') != 'GENERATED_NOT_PERFORMANCE_QUALIFIED':
        raise ValueError('Profiles were not generated by the complete unminified journey suite')
    for key in ('targetApkSha256', 'runnerApkSha256'):
        if not re.fullmatch(r'[a-f0-9]{64}', str(manifest.get(key, ''))):
            raise ValueError('Generator APK identity is missing')
    profiles = {}
    if set(manifest.get('profiles', {})) != set(PROFILES):
        raise ValueError('Both Baseline and Startup Profiles must be present')
    for name in PROFILES:
        content = bounded_file(directory / name)
        rules = profile_rules(content)
        if manifest['profiles'][name] != {'sha256': digest(content), 'bytes': len(content), 'rules': len(rules)}:
            raise ValueError(f'Profile bytes or rule count changed: {name}')
        profiles[name] = content
    return manifest, profiles


def directories(root, variant):
    if variant not in VARIANTS:
        raise ValueError('Profiles may only be staged for production or optimized measurement')
    return root / f'app/src/{variant}/generated/baselineProfiles', root / f'app/build/generated/profileDelivery/{variant}/assets'


def stage(root, delivery, variant, runtime, source=None):
    manifest, profiles = validate_delivery(delivery, source or source_identity(root), runtime)
    profile_dir, assets = directories(root, variant)
    for path in (profile_dir, assets):
        if path.is_symlink():
            raise ValueError('Staging directories must not be symbolic links')
        path.mkdir(parents=True, exist_ok=True)
    # Do not leave stale extra rules in the registered AGP source directory.
    for path in profile_dir.iterdir():
        if path.name not in PROFILES:
            raise ValueError('Unexpected extra profile input; clean generated profile staging first')
    for name, data in profiles.items():
        (profile_dir / name).write_bytes(data)
    write_json(assets / MANIFEST, manifest)
    verify_staged(root, variant, runtime, source)


def verify_staged(root, variant, runtime, source=None):
    profile_dir, assets = directories(root, variant)
    manifest, _ = validate_delivery(profile_dir, source or source_identity(root), runtime, assets / MANIFEST)
    if set(path.name for path in profile_dir.iterdir()) != set(PROFILES):
        raise ValueError('Unexpected profile input could alter the compiled profile')
    return manifest


def verify_package(path, manifest):
    prefix = 'base/' if path.suffix == '.aab' else ''
    profile_prefix = 'BUNDLE-METADATA/com.android.tools.build.profiles/' if path.suffix == '.aab' else 'assets/dexopt/'
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('Duplicate package entries cannot prove profile packaging')
        files = {}
        for name, magic, versions in (('baseline.prof', b'pro\x00', (b'010\x00', b'015\x00')), ('baseline.profm', b'prm\x00', (b'001\x00', b'002\x00'))):
            entry = archive.getinfo(profile_prefix + name)
            if not 17 <= entry.file_size < 1_500_000:
                raise ValueError('Compiled profile is empty, truncated or too large for ART')
            content = archive.read(entry)
            if not content.startswith(magic) or content[4:8] not in versions or int.from_bytes(content[8:10] if content[4:8] == b'002\x00' else content[8:9], 'little') == 0:
                raise ValueError('Compiled profile has an unrecognized ART header')
            files[name] = {'sha256': digest(content), 'bytes': len(content)}
        packaged = archive.read(prefix + 'assets/' + MANIFEST)
        if len(packaged) > 128 * 1024 or json.loads(packaged) != manifest:
            raise ValueError('Final package does not carry the captured source-bound profile manifest')
        dex_prefix = 'base/dex/' if path.suffix == '.aab' else ''
        if not any(re.fullmatch(re.escape(dex_prefix) + r'classes\d*\.dex', name) for name in names):
            raise ValueError('Final package has no DEX to which profiles can apply')
    return {'artifact': path.name, 'sha256': file_digest(path), 'profiles': files, 'status': 'PACKAGED', 'source': manifest['source'], 'performanceClaim': None}


def installed_identity(package, target, runner_package, runner):
    target_receipt = installed_apks(adb, package)
    runner_receipt = installed_apks(adb, runner_package, allow_test_version_zero=True)
    require_installed_universal(target_receipt, target)
    require_installed_universal(runner_receipt, runner)
    identities = re.findall(r'^instrumentation:(\S+) \(target=(\S+)\)$', adb('shell', 'pm list instrumentation'), re.MULTILINE)
    if identities.count((runner_package + '/androidx.test.runner.AndroidJUnitRunner', runner_package)) != 1:
        raise ValueError('Exact self-instrumenting benchmark runner was not installed')
    build = {field: adb('shell', 'getprop', prop) for field, prop in (('device', 'ro.product.device'), ('model', 'ro.product.model'), ('fingerprint', 'ro.build.fingerprint'))}
    build['version'] = {'sdk': int(adb('shell', 'getprop ro.build.version.sdk'))}
    measurement_identity({'context': {'build': build}})
    return {'target': target_receipt, 'runner': runner_receipt, 'device': build, 'deviceSerialHash': digest(adb('get-serialno').encode())}


def optimized_observations(reports, device):
    observations = {}
    for path in reports:
        document = json.loads(bounded_file(path, 64 * 1024 * 1024))
        if measurement_identity(document) != measurement_identity({'context': {'build': device}}):
            raise ValueError('Optimized measurements do not match the observed device')
        for row in document.get('benchmarks', []):
            name = row.get('name', '')
            method = next((method for method in OPTIMIZED_TESTS if name == method or name.endswith('.' + method) or name.endswith('#' + method)), None)
            if method is None or row.get('className', OPTIMIZED) != OPTIMIZED:
                raise ValueError('Unexpected benchmark in the optimized A/B session')
            launcher = method.startswith(('coldStart', 'warmStart'))
            metric = 'timeToInitialDisplayMs' if launcher else 'frameDurationCpuMs'
            measurements = row.get('metrics', {}).get(metric) or row.get('sampledMetrics', {}).get(metric) or {}
            statistic = 'median' if 'median' in measurements else 'P50'
            value = measurements.get(statistic)
            if type(value) not in (int, float) or not math.isfinite(value) or value < 0:
                raise ValueError('A required optimized A/B arm has no finite latency observation')
            observation = {'metric': metric, 'statistic': statistic, 'valueMs': value}
            if launcher:
                observation.update(launch_observation(row))
            if method in observations and observations[method] != observation:
                raise ValueError('Conflicting duplicate optimized A/B observations')
            observations[method] = observation
    if set(observations) != set(OPTIMIZED_TESTS):
        raise ValueError('All named optimized A/B arms must produce observations')
    if len({arm['destination'] for arm in observations.values() if 'destination' in arm}) != 1:
        raise ValueError('Optimized launcher A/B arms reached different screens')
    return observations


def retain_collection_failure(output):
    """Retain bounded diagnostics without changing the instrumentation verdict."""
    observations = {}
    probes = {
        'window-hierarchy.txt': ['adb', 'shell', 'uiautomator', 'dump', '--compressed', '/dev/tty'],
        'android-crashes.txt': ['adb', 'logcat', '-d', '-b', 'crash', '-t', '100'],
    }
    for name, command in probes.items():
        with tempfile.TemporaryFile() as log:
            try:
                process = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=10)
                observation = {'status': 'CAPTURED' if process.returncode == 0 else 'FAILED', 'exitCode': process.returncode}
            except (OSError, subprocess.SubprocessError) as error:
                observation = {'status': 'UNAVAILABLE', 'errorType': type(error).__name__}
            length = log.tell()
            log.seek(max(0, length - MAX_FAILURE_DIAGNOSTIC_BYTES))
            data = log.read(MAX_FAILURE_DIAGNOSTIC_BYTES)
            (output / name).write_bytes(data)
            observations[name] = dict(observation, retainedBytes=len(data), truncated=length > len(data))
    write_json(output / 'failure-diagnostics.json', observations)


def run_instrumentation(output, test_class, methods, command):
    try:
        with (output / 'instrumentation.txt').open('w') as log:
            process = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=2400)
        for method in methods:
            check_instrumentation(output / 'instrumentation.txt', test_class, method)
        if process.returncode:
            raise ValueError('Instrumentation command failed')
    except (ValueError, subprocess.TimeoutExpired):
        # An unavailable diagnostic must never replace the actual test failure
        # or let a partial set of generated profiles reach delivery.
        try:
            retain_collection_failure(output)
        except (OSError, subprocess.SubprocessError):
            pass
        raise


def instrument(root, output, runtime, *, optimized=False):
    source = source_identity(root)
    variant = 'benchmarkOptimized' if optimized else 'benchmark'
    package = package_for(runtime)
    abi = require_capture_device(runtime)
    target = select_apk(root / f'app/build/outputs/apk/{variant}', package, abi, universal=True)
    runner_dir = root / f'macrobenchmark/build/outputs/apk/{variant}'
    runner_package = json.loads(bounded_file(runner_dir / 'output-metadata.json', 128 * 1024)).get('applicationId')
    if runner_package not in ('dev.chungjungsoo.gptmobile.benchmark', 'dev.chungjungsoo.gptmobile.benchmark.test'):
        raise ValueError('Unexpected benchmark runner package')
    runner = select_apk(runner_dir, runner_package)
    if optimized:
        verify_package(target, verify_staged(root, variant, runtime))
    # Never reuse a previously populated local or device output directory.
    output.mkdir(parents=True, exist_ok=False)
    remote = f'/sdcard/Android/media/{runner_package}/profile-{uuid.uuid4().hex}'
    subprocess.run(['adb', 'install', '-r', str(target)], check=True, timeout=120)
    subprocess.run(['adb', 'install', '-r', str(runner)], check=True, timeout=120)
    before = installed_identity(package, target, runner_package, runner)
    write_json(output / 'installed-before.json', before)
    subprocess.run(['adb', 'shell', 'test', '!', '-e', remote], check=True, timeout=30)
    subprocess.run(['adb', 'shell', 'mkdir', '-p', remote], check=True, timeout=30)
    test_class = OPTIMIZED if optimized else GENERATOR
    methods = OPTIMIZED_TESTS if optimized else GENERATOR_TESTS
    run_instrumentation(output, test_class, methods,
                        ['adb', 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class', test_class,
                         '-e', 'targetAppPackage', package, '-e', 'additionalTestOutputDir', remote,
                         runner_package + '/androidx.test.runner.AndroidJUnitRunner'])
    after = installed_identity(package, target, runner_package, runner)
    write_json(output / 'installed-after.json', after)
    if before != after or source_identity(root) != source:
        raise ValueError('Source or installed APK identity changed during profile collection')
    raw = output / 'raw'
    raw.mkdir()
    subprocess.run(['adb', 'pull', remote + '/.', str(raw)], check=True, timeout=120)
    if optimized:
        reports = list(raw.rglob('*benchmarkData.json'))
        if not reports:
            raise ValueError('Optimized A/B instrumentation produced no measurement JSON')
        observations = optimized_observations(reports, before['device'])
        write_json(output / 'optimized-profile-measurement.json', {
            'format': 'gptmobile.optimized-profile-measurement.v1', 'source': source, 'runtime': runtime,
            'targetApkSha256': file_digest(target), 'runnerApkSha256': file_digest(runner),
            'instrumentationTests': list(methods), 'reports': [{'path': str(p.relative_to(output)), 'sha256': file_digest(p)} for p in reports],
            'observations': observations, 'device': before['device'],
            'status': 'OBSERVED_NOT_DEVICE_QUALIFIED', 'baselineModeArms': ['None', 'Partial(Require, warmupIterations=0)'],
            'startupLayout': 'Identical Startup Profile layout in both arms; not an independent Startup Profile A/B',
            'meaning': 'Exact installed optimized artifact, debug signed and profileable with fixture activity. Physical-device qualification and regression thresholds remain separate.'})
        return
    profiles = merge_generated(raw)
    delivery = output / 'delivery'
    delivery.mkdir()
    for name, content in profiles.items():
        (delivery / name).write_bytes(content)
    manifest = {
        'format': FORMAT, 'source': source, 'runtime': runtime, 'targetPackage': package,
        'generatorVariant': 'benchmark', 'instrumentationTests': list(GENERATOR_TESTS),
        'targetApkSha256': file_digest(target), 'runnerApkSha256': file_digest(runner),
        'capturedAtEpochMs': int(time.time() * 1000), 'qualification': 'GENERATED_NOT_PERFORMANCE_QUALIFIED',
        'profiles': {name: {'sha256': digest(content), 'bytes': len(content), 'rules': len(profile_rules(content))} for name, content in profiles.items()},
        'sourceIdentityMeaning': 'Clean exact-source build declaration plus verified installed APK hashes; not independent reproducible-build attestation.'}
    write_json(delivery / MANIFEST, manifest)
    validate_delivery(delivery, source, runtime)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('capture', 'stage', 'verify-staged', 'verify-packages', 'measure-optimized'))
    parser.add_argument('--root', type=Path, default=Path.cwd())
    parser.add_argument('--runtime', choices=('legacy', 'geniex'), default='legacy')
    parser.add_argument('--variant', choices=VARIANTS, default='release')
    parser.add_argument('--delivery', type=Path)
    parser.add_argument('--output', type=Path)
    parser.add_argument('packages', nargs='*', type=Path)
    args = parser.parse_intermixed_args()
    try:
        if args.command in ('capture', 'measure-optimized'):
            if not args.output:
                raise ValueError('A fresh output directory is required')
            instrument(args.root, args.output, args.runtime, optimized=args.command == 'measure-optimized')
        elif args.command == 'stage':
            if not args.delivery:
                raise ValueError('A current capture artifact is required')
            stage(args.root, args.delivery, args.variant, args.runtime)
        elif args.command == 'verify-staged':
            verify_staged(args.root, args.variant, args.runtime)
        else:
            manifest = verify_staged(args.root, args.variant, args.runtime)
            if not args.packages or not args.output:
                raise ValueError('Actual APK/AAB paths and an output evidence file are required')
            write_json(args.output, {'format': FORMAT, 'packages': [verify_package(path, manifest) for path in args.packages]})
        print(f'Baseline profile {args.command}: verified; no performance improvement claimed.')
    except (ValueError, OSError, KeyError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        parser.exit(1, f'Baseline profile delivery failed: {error}\n')


if __name__ == '__main__':
    main()
