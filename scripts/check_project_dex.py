#!/usr/bin/env python3
"""Check merged project DEX before native compilation and APK compression.

The final packaged and minified audits remain required: R8 can change method
sizes. This early gate measures actual D8 output, not Kotlin source length.
"""
import argparse
import hashlib
import inspect
import json
import os
from pathlib import Path
import re
import struct

from check_chat_method_size import (
    ART_CODE_UNIT_LIMIT, HEADROOM_WARNING_CODE_UNITS, MAX_ALL_METHODS,
    MAX_DEX_BYTES, MAX_DEX_FILES, MAX_MEASURED_METHODS, MAX_NAME_BYTES,
    MAX_TOTAL_DEX_BYTES, MEASURED_PREFIXES, TARGET_CODE_UNITS,
    annotate_headroom, dex_methods, headroom_counts, measured_method,
)
from check_research_dispatch_size import (
    AGENT_PREFIXES, COMBINED_PLANNER, DISPATCH_STAGES, is_dispatch_method,
)


MAX_BASELINE_BYTES = 32 * 1024 * 1024
MEASUREMENT_ID = 'dex-code-item-insns-size-v1'
TYPE_DESCRIPTOR = r'\[*(?:[BCDFIJSZ]|L[^;()\[\]\x00-\x20]+;)'
METHOD_SIGNATURE = re.compile(r'\((?:' + TYPE_DESCRIPTOR + r')*\)(?:V|' + TYPE_DESCRIPTOR + r')')
REQUIRED_CLASSES = (
    'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunner;',
    'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunCoordinator;',
    'Ldev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl;',
)


def scope_fingerprint():
    selection = {
        'measured_prefixes': MEASURED_PREFIXES, 'agent_prefixes': AGENT_PREFIXES,
        'combined_planner': COMBINED_PLANNER, 'dispatch_stages': DISPATCH_STAGES,
        'selectors': inspect.getsource(measured_method) + inspect.getsource(is_dispatch_method),
    }
    return hashlib.sha256(json.dumps(selection, sort_keys=True).encode()).hexdigest()


def unique_json_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError('Duplicate key in baseline report')
        result[key] = value
    return result


def method_identity(row):
    return row['class'], row['method'], row['signature']


def read_baseline(path, expected_commit, expected_sha256, current):
    if not isinstance(expected_commit, str) or not re.fullmatch(r'[0-9a-fA-F]{40}', expected_commit):
        raise ValueError('Baseline comparison requires a complete expected source commit')
    if not isinstance(expected_sha256, str) or not re.fullmatch(r'[0-9a-fA-F]{64}', expected_sha256):
        raise ValueError('Baseline comparison requires the expected report SHA-256')
    if path.is_symlink() or not path.is_file() or path.stat().st_size > MAX_BASELINE_BYTES:
        raise ValueError('Baseline report is missing, a symlink or too large')
    with path.open('rb') as source:
        data = source.read(MAX_BASELINE_BYTES + 1)
    if len(data) > MAX_BASELINE_BYTES:
        raise ValueError('Baseline report exceeds the bounded audit size')
    if hashlib.sha256(data).hexdigest() != expected_sha256.lower():
        raise ValueError('Baseline report SHA-256 does not match the pinned artifact')
    baseline = json.loads(data, object_pairs_hook=unique_json_object)
    if not isinstance(baseline, dict) or type(baseline.get('schema_version')) is not int or baseline['schema_version'] != 2:
        raise ValueError('Baseline needs a version-two complete method inventory')
    if baseline.get('source_commit', '').lower() != expected_commit.lower():
        raise ValueError('Baseline source commit does not match the selected revision')
    if baseline.get('status') != 'PASS' or baseline.get('errors') != [] or baseline.get('oversized_methods') != []:
        raise ValueError('Baseline must be a successful DEX qualification')
    for key in ('measurement_id', 'build_variant', 'scope_fingerprint', 'exclusive_max_code_units'):
        if baseline.get(key) != current[key]:
            raise ValueError('Incompatible baseline ' + key)
    if type(baseline['exclusive_max_code_units']) is not int:
        raise ValueError('Invalid baseline rejection boundary')
    dex_files = baseline.get('dex_files')
    if not isinstance(dex_files, list) or not 0 < len(dex_files) <= MAX_DEX_FILES:
        raise ValueError('Baseline is missing its measured DEX artifact inventory')
    seen_files, total_bytes = set(), 0
    for artifact in dex_files:
        if not isinstance(artifact, dict):
            raise ValueError('Invalid baseline DEX artifact')
        name, size, digest = (artifact.get(key) for key in ('path', 'bytes', 'sha256'))
        if (not isinstance(name, str) or not name or name.startswith('/') or '\\' in name or
                any(part in ('', '.', '..') for part in name.split('/')) or name in seen_files):
            raise ValueError('Invalid or duplicate baseline DEX artifact path')
        if type(size) is not int or not 0 < size <= MAX_DEX_BYTES:
            raise ValueError('Invalid baseline DEX artifact size')
        if not isinstance(digest, str) or not re.fullmatch(r'[0-9a-f]{64}', digest):
            raise ValueError('Invalid baseline DEX artifact digest')
        seen_files.add(name)
        total_bytes += size
    if total_bytes > MAX_TOTAL_DEX_BYTES:
        raise ValueError('Baseline DEX artifact bytes exceed the bounded audit size')
    inventory = baseline.get('method_sizes')
    if not isinstance(inventory, list) or not 0 < len(inventory) <= MAX_MEASURED_METHODS:
        raise ValueError('Baseline method inventory is missing or exceeds the bounded audit size')
    if type(baseline.get('method_count')) is not int or baseline['method_count'] != len(inventory):
        raise ValueError('Baseline method inventory is incomplete')
    if (type(baseline.get('inventory_method_count')) is not int or
            not len(inventory) <= baseline['inventory_method_count'] <= MAX_ALL_METHODS):
        raise ValueError('Invalid baseline complete DEX method count')
    indexed = {}
    for row in inventory:
        if not isinstance(row, dict):
            raise ValueError('Invalid baseline method row')
        owner, name, signature, units = (row.get(key) for key in ('class', 'method', 'signature', 'code_units'))
        if not isinstance(owner, str) or not re.fullmatch(r'L[^;()\[\]\x00-\x20]+;', owner):
            raise ValueError('Invalid baseline class descriptor')
        if not isinstance(name, str) or not name or len(name) > MAX_NAME_BYTES or re.search(r'[\x00-\x20]', name):
            raise ValueError('Invalid baseline method name')
        if not isinstance(signature, str) or len(signature) > MAX_NAME_BYTES or not METHOD_SIGNATURE.fullmatch(signature):
            raise ValueError('Invalid baseline method signature')
        if type(units) is not int or not 0 < units < ART_CODE_UNIT_LIMIT:
            raise ValueError('Invalid or oversized method in passing baseline')
        if not measured_method(owner, name) and not is_dispatch_method(owner, name):
            raise ValueError('Baseline contains a method outside the selected scope')
        identity = method_identity(row)
        if identity in indexed:
            raise ValueError('Duplicate method identity in baseline')
        indexed[identity] = units
    if not set(REQUIRED_CLASSES).issubset(row[0] for row in indexed):
        raise ValueError('Baseline is missing required application class methods')
    return indexed


def compare_baseline(report, rows, path, expected_commit, expected_sha256):
    if path is None:
        if expected_commit is not None or expected_sha256 is not None:
            raise ValueError('Baseline pins were supplied without a baseline report')
        report['comparison'] = {
            'status': 'NOT_SUPPLIED',
            'reason': 'No pinned qualified baseline supplied; method growth is unknown',
        }
        return
    previous = read_baseline(path, expected_commit, expected_sha256, report)
    current = {method_identity(row): row for row in rows}
    if len(current) != len(rows):
        raise ValueError('Duplicate method identity in current DEX inventory')
    increases, decreases, matched = [], 0, 0
    for identity, row in current.items():
        before = previous.get(identity)
        row['baseline_code_units'] = before
        row['delta_code_units'] = None if before is None else row['code_units'] - before
        row['baseline_match'] = 'NEW_IDENTITY' if before is None else 'MATCHED'
        if before is None:
            continue
        matched += 1
        if row['delta_code_units'] > 0:
            increases.append(row)
        elif row['delta_code_units'] < 0:
            decreases += 1
    increases.sort(key=lambda row: (-row['delta_code_units'], method_identity(row)))
    report['comparison'] = {
        'status': 'COMPARED', 'baseline_source_commit': expected_commit.lower(),
        'baseline_report_sha256': expected_sha256.lower(),
        'matched_methods': matched, 'increased_methods': len(increases), 'decreased_methods': decreases,
        'new_method_identities': len(current.keys() - previous.keys()),
        'removed_method_identities': len(previous.keys() - current.keys()),
        'largest_increases': increases[:25],
        'limitation': 'Exact owner/name/prototype comparison; renamed compiler identities have unknown prior size. Caller selects the qualified commit; this report does not prove its full CI or device qualification.',
    }


def summary_text(report):
    def cell(value):
        text = str(value).replace('\n', ' ').replace('\r', ' ')[:300]
        for old, new in (('&', '&amp;'), ('<', '&lt;'), ('>', '&gt;'), ('|', '&#124;'), ('`', '&#96;')):
            text = text.replace(old, new)
        return text

    lines = ['## Project DEX method headroom', '',
             f"Status: **{report['status']}** · Source: `{cell(report['source_commit'])}`", '',
             'Targets: below 12,000; refactor at 12,000; critical at 14,000; rejected at 16,383 code units.', '',
             'Method-size tiers are advisory below the unchanged rejection boundary. Packaged/R8 audits remain required.', '']
    comparison = report.get('comparison', {})
    if comparison.get('status') == 'COMPARED':
        lines += [f"Compared with pinned DEX baseline `{comparison['baseline_source_commit']}`; "
                  f"{comparison['increased_methods']} increased, {comparison['decreased_methods']} decreased, "
                  f"{comparison['new_method_identities']} new identities with unknown prior size.", '']
    else:
        lines += ['Baseline: **unknown**. No comparable pinned qualified baseline was supplied or comparison failed.', '']
    if report.get('largest_methods'):
        lines += ['| Method | Code units | Tier | Change | To warning / rejection | Source file candidate |',
                  '| --- | ---: | --- | ---: | ---: | --- |']
        for row in report['largest_methods'][:12]:
            identity = row['class'] + '->' + row['method'] + row['signature']
            delta = row.get('delta_code_units')
            change = 'unknown' if delta is None else f'{delta:+,}'
            lines.append(f"| {cell(identity)} | {row['code_units']:,} | {row['headroom_tier']} | {change} | "
                         f"{row['code_units_before_warning']:,} / {row['code_units_before_rejection']:,} | "
                         f"{cell(row.get('source_file_candidate', 'unknown'))} |")
        lines += ['', 'Source filenames are descriptor-derived candidates; growth alone does not identify a contributing commit.']
    for error in report.get('errors', []):
        lines += ['', 'Error: ' + cell(error)]
    return '\n'.join(lines) + '\n'


def inspect_project_dex(directory, source_commit, baseline=None, baseline_commit=None, baseline_sha256=None):
    report = {
        'schema_version': 2, 'status': 'ERROR', 'source_commit': source_commit,
        'measurement_id': MEASUREMENT_ID, 'build_variant': 'debug',
        'scope_fingerprint': scope_fingerprint(),
        'exclusive_max_code_units': ART_CODE_UNIT_LIMIT,
        'target_code_units': TARGET_CODE_UNITS,
        'headroom_warning_code_units': HEADROOM_WARNING_CODE_UNITS,
        'scope': 'Existing debug UI, coordinator, agent, provider and research dispatch method scopes',
        'measurement': '16-bit DEX code units, including instruction payloads',
        'limitation': 'Intermediate D8 output; final package/R8 audits and runtime tests remain required',
        'dex_files': [], 'errors': [],
    }
    try:
        if not isinstance(source_commit, str) or not re.fullmatch(r'[0-9a-fA-F]{40}', source_commit):
            raise ValueError('A complete source commit SHA is required')
        if directory.is_symlink() or not directory.is_dir():
            raise ValueError('Merged project DEX directory is missing or is a symlink')
        files = []
        for path in directory.rglob('*'):
            if path.is_symlink():
                raise ValueError('Symlinks are not permitted in the project DEX inventory')
            if path.suffix == '.dex':
                if not path.is_file() or not re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex', path.name):
                    raise ValueError('Noncanonical merged project DEX filename')
                files.append(path)
                if len(files) > MAX_DEX_FILES:
                    raise ValueError('Project DEX file count exceeds the bounded audit size')
        if not files:
            raise ValueError('No merged project DEX files found')
        groups = {}
        for path in files:
            groups.setdefault(path.parent, set()).add(path.name)
        for names in groups.values():
            expected = {'classes.dex'} | {f'classes{i}.dex' for i in range(2, len(names) + 1)}
            if names != expected:
                raise ValueError('Incomplete merged project multidex inventory')
        rows, owners, total = [], set(), 0
        for path in sorted(files):
            size = path.stat().st_size
            total += size
            if size > MAX_DEX_BYTES or total > MAX_TOTAL_DEX_BYTES:
                raise ValueError('Project DEX bytes exceed the bounded audit size')
            with path.open('rb') as source:
                data = source.read(MAX_DEX_BYTES + 1)
            if len(data) != size or len(data) > MAX_DEX_BYTES:
                raise ValueError('Project DEX changed while being read')
            name = path.relative_to(directory).as_posix()
            found, definitions = dex_methods(data, name, all_methods=True)
            if owners & definitions:
                raise ValueError('Duplicate class definition across project DEX files')
            owners.update(definitions)
            rows.extend(found)
            if len(rows) > MAX_ALL_METHODS:
                raise ValueError('Project method count exceeds the bounded audit size')
            report['dex_files'].append({
                'path': name, 'bytes': size, 'sha256': hashlib.sha256(data).hexdigest(),
            })
        if not rows:
            raise ValueError('No executable project methods found')
        missing = sorted(set(REQUIRED_CLASSES) - owners)
        if missing:
            raise ValueError('Missing application classes in merged project DEX: ' + ', '.join(missing))
        # Unminified dependency/generated initializers have their own final R8
        # audit. Match the union of the two existing packaged debug gates here,
        # while still parsing and validating the complete project inventory.
        report['inventory_method_count'] = len(rows)
        rows = [row for row in rows if measured_method(row['class'], row['method']) or
                is_dispatch_method(row['class'], row['method'])]
        rows.sort(key=lambda row: (-row['code_units'], row['class'], row['method']))
        for row in rows:
            annotate_headroom(row)
        if len(rows) > MAX_MEASURED_METHODS or len({method_identity(row) for row in rows}) != len(rows):
            raise ValueError('Duplicate or unexpectedly numerous measured method identities')
        oversized = [row for row in rows if row['code_units'] >= ART_CODE_UNIT_LIMIT]
        near_limit = [row for row in rows if HEADROOM_WARNING_CODE_UNITS <= row['code_units'] < ART_CODE_UNIT_LIMIT]
        report.update(
            status='FAIL' if oversized else 'PASS', method_count=len(rows),
            largest_methods=rows[:25], oversized_methods=oversized, near_limit_methods=near_limit,
            headroom_counts=headroom_counts(rows),
            method_sizes=[{key: row[key] for key in ('class', 'method', 'signature', 'code_units')}
                          for row in sorted(rows, key=method_identity)],
        )
        # Keep the actual measurement if an explicitly requested comparison fails.
        # Neither a missing artifact nor a malformed baseline can become a pass.
        status = report['status']
        report['dex_measurement_status'] = status
        report['status'] = 'ERROR'
        report['comparison'] = {'status': 'ERROR'}
        compare_baseline(report, rows, baseline, baseline_commit, baseline_sha256)
        report['status'] = status
    except (OSError, ValueError, IndexError, TypeError, AttributeError, struct.error, RuntimeError) as error:
        report['errors'] = [str(error)]
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--source-commit', required=True)
    parser.add_argument('--report', required=True, type=Path)
    parser.add_argument('--baseline', type=Path, help='Complete passing version-two DEX report from a qualified commit')
    parser.add_argument('--baseline-commit', help='Expected immutable source commit of the selected baseline')
    parser.add_argument('--baseline-sha256', help='Expected SHA-256 of the exact selected baseline report')
    parser.add_argument('--summary', type=Path, default=os.environ.get('GITHUB_STEP_SUMMARY'),
                        help='Append readable headroom and comparison diagnostics (defaults to GitHub job summary)')
    args = parser.parse_args(argv)
    report = inspect_project_dex(args.directory, args.source_commit, args.baseline, args.baseline_commit, args.baseline_sha256)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.report.with_suffix(args.report.suffix + '.tmp')
    temporary.write_text(json.dumps(report, indent=2) + '\n')
    temporary.replace(args.report)
    # Retain every overload for the next baseline without flooding Actions logs.
    print(json.dumps({key: value for key, value in report.items() if key != 'method_sizes'}, indent=2))
    if args.summary:
        with args.summary.open('a', encoding='utf-8') as summary:
            summary.write(summary_text(report))
    return 0 if report['status'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
