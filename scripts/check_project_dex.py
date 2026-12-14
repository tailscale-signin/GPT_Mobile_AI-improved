#!/usr/bin/env python3
"""Check merged project DEX before native compilation and APK compression.

The final packaged and minified audits remain required: R8 can change method
sizes. This early gate measures actual D8 output, not Kotlin source length.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct

from check_chat_method_size import (
    ART_CODE_UNIT_LIMIT, MAX_ALL_METHODS, MAX_DEX_BYTES, MAX_DEX_FILES,
    MAX_TOTAL_DEX_BYTES, dex_methods, measured_method,
)
from check_research_dispatch_size import is_dispatch_method


HEADROOM_WARNING_CODE_UNITS = 14_000
REQUIRED_CLASSES = (
    'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunner;',
    'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunCoordinator;',
    'Ldev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl;',
)


def inspect_project_dex(directory, source_commit):
    report = {
        'schema_version': 1, 'status': 'ERROR', 'source_commit': source_commit,
        'exclusive_max_code_units': ART_CODE_UNIT_LIMIT,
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
            row['code_units_before_warning'] = ART_CODE_UNIT_LIMIT - row['code_units']
        oversized = [row for row in rows if row['code_units'] >= ART_CODE_UNIT_LIMIT]
        near_limit = [row for row in rows if HEADROOM_WARNING_CODE_UNITS <= row['code_units'] < ART_CODE_UNIT_LIMIT]
        report.update(
            status='FAIL' if oversized else 'PASS', method_count=len(rows),
            largest_methods=rows[:25], oversized_methods=oversized, near_limit_methods=near_limit,
        )
    except (OSError, ValueError, IndexError, struct.error, RuntimeError) as error:
        report['errors'] = [str(error)]
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--source-commit', required=True)
    parser.add_argument('--report', required=True, type=Path)
    args = parser.parse_args(argv)
    report = inspect_project_dex(args.directory, args.source_commit)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.report.with_suffix(args.report.suffix + '.tmp')
    temporary.write_text(json.dumps(report, indent=2) + '\n')
    temporary.replace(args.report)
    print(json.dumps(report, indent=2))
    return 0 if report['status'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
