#!/usr/bin/env python3
"""Validate the approved requirement inventory without turning a review into qualification."""
from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
from collections import Counter
from pathlib import Path, PurePosixPath
import re

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = Path('docs/architecture/intelligence-upgrade.json')
MARKDOWN = MANIFEST.with_suffix('.md')
CSV = MANIFEST.with_suffix('.csv')
STATES = {'EXISTING_IMPLEMENTED_UNQUALIFIED', 'PARTIAL', 'MISSING',
          'QUALIFICATION_ONLY', 'IMPLEMENTED_THIS_RUN'}
QUALIFICATION = {'NOT_RUN', 'SCOPED_PASS', 'PASS', 'FAIL', 'UNAVAILABLE'}
STAGES = ('host', 'android', 'device', 'live_provider', 'quality', 'release')


def local_path(root: Path, value: object) -> Path:
    if not isinstance(value, str) or not value or '\\' in value:
        raise ValueError(f'Invalid repository path: {value!r}')
    path = PurePosixPath(value)
    if path.is_absolute() or '..' in path.parts or str(path) != value:
        raise ValueError(f'Noncanonical repository path: {value!r}')
    candidate = root / path
    if not candidate.is_file() or not candidate.resolve().is_relative_to(root.resolve()):
        raise ValueError(f'Missing or escaping repository file: {value}')
    return candidate


def validate(document: dict, root: Path = ROOT, *, expected_count: int = 300) -> None:
    if document.get('schema_version') != 1:
        raise ValueError('Unsupported intelligence inventory schema')
    if not re.fullmatch('[0-9a-f]{40}', document.get('reviewed_revision', '')):
        raise ValueError('The source review must identify an exact revision')
    rows = document.get('requirements')
    expected = [f'IE-{number:03d}' for number in range(1, expected_count + 1)]
    if not isinstance(rows, list) or [row.get('id') for row in rows] != expected:
        raise ValueError('Requirement IDs must be complete, ordered and unique')
    evidence = document.get('evidence', {})
    if not isinstance(evidence, dict):
        raise ValueError('Evidence registry must be an object')
    for identifier, record in evidence.items():
        if not re.fullmatch('[a-z][a-z0-9_-]{2,80}', identifier):
            raise ValueError(f'Invalid evidence identifier: {identifier}')
        if not isinstance(record, dict) or record.get('stage') not in STAGES:
            raise ValueError(f'Invalid evidence stage: {identifier}')
        if record.get('result') not in {'PASS', 'FAIL'} or not record.get('scope') or not record.get('limitations'):
            raise ValueError(f'Evidence must state result, scope and limitations: {identifier}')
        local_path(root, record.get('receipt'))
        binding = record.get('source_binding')
        if not isinstance(binding, dict) or not binding:
            raise ValueError(f'Evidence has no source fingerprints: {identifier}')
        for path, digest in binding.items():
            source = local_path(root, path)
            if not isinstance(digest, str) or not re.fullmatch('[0-9a-f]{64}', digest):
                raise ValueError(f'Invalid source fingerprint: {identifier}: {path}')
            if hashlib.sha256(source.read_bytes()).hexdigest() != digest:
                raise ValueError(f'Stale source evidence: {identifier}: {path}')
    by_id = {row['id']: row for row in rows}
    for number, row in enumerate(rows, 1):
        label = row['id']
        if row.get('number') != number or row.get('state') not in STATES:
            raise ValueError(f'{label}: invalid number or implementation state')
        for key in ('area', 'title', 'change', 'acceptance', 'owner', 'concrete_gap', 'next_action', 'qualification_limit'):
            if not isinstance(row.get(key), str) or not row[key].strip():
                raise ValueError(f'{label}: missing {key}')
        if row.get('priority') not in {'P0', 'P1', 'P2'} or row.get('phase') not in range(6):
            raise ValueError(f'{label}: invalid priority or phase')
        for key in ('production_paths', 'test_paths'):
            paths = row.get(key)
            if not isinstance(paths, list) or len(paths) != len(set(paths)):
                raise ValueError(f'{label}: invalid {key}')
            for path in paths:
                local_path(root, path)
        if not row['production_paths'] and row['state'] in {'IMPLEMENTED_THIS_RUN', 'EXISTING_IMPLEMENTED_UNQUALIFIED'}:
            raise ValueError(f'{label}: implementation claim has no production owner')
        dependencies = row.get('prerequisites')
        if not isinstance(dependencies, list) or len(dependencies) != len(set(dependencies)):
            raise ValueError(f'{label}: invalid prerequisite list')
        if any(value not in by_id or value == label for value in dependencies):
            raise ValueError(f'{label}: unknown or self prerequisite')
        qualification = row.get('qualification')
        if not isinstance(qualification, dict) or set(qualification) != set(STAGES):
            raise ValueError(f'{label}: qualification stages must remain separate')
        for stage, result in qualification.items():
            if not isinstance(result, dict) or result.get('state') not in QUALIFICATION:
                raise ValueError(f'{label}: invalid {stage} qualification')
            refs = result.get('evidence')
            if not isinstance(refs, list) or any(ref not in evidence for ref in refs):
                raise ValueError(f'{label}: unrecognized {stage} evidence')
            if any(evidence[ref]['stage'] != stage for ref in refs):
                raise ValueError(f'{label}: evidence from another qualification stage')
            if result['state'] in {'SCOPED_PASS', 'PASS'} and (
                not refs or any(evidence[ref]['result'] != 'PASS' for ref in refs)
            ):
                raise ValueError(f'{label}: passing {stage} claim lacks passing evidence')
            if result['state'] == 'FAIL' and not any(evidence[ref]['result'] == 'FAIL' for ref in refs):
                raise ValueError(f'{label}: failing qualification has no failure receipt')
        if row.get('acceptance_satisfied') is not False:
            # Version 1 is an implementation/reconciliation record. Full qualification
            # needs a reviewed future schema, never an automatic inference from paths.
            raise ValueError(f'{label}: v1 cannot certify full acceptance or release')
    visiting: set[str] = set()
    visited: set[str] = set()

    def visit(identifier: str) -> None:
        if identifier in visiting:
            raise ValueError(f'Cyclic rollout prerequisites at {identifier}')
        if identifier in visited:
            return
        visiting.add(identifier)
        for prerequisite in by_id[identifier]['prerequisites']:
            visit(prerequisite)
        visiting.remove(identifier)
        visited.add(identifier)

    for identifier in expected:
        visit(identifier)


def markdown(document: dict) -> str:
    rows = document['requirements']
    counts = Counter(row['state'] for row in rows)
    lines = [
        '# Intelligence architecture implementation and qualification', '',
        f"Reviewed source: `{document['reviewed_revision']}`. Requirements: **{len(rows)}**.", '',
        'This inventory preserves the approved numbered design and maps it to existing production owners, concrete gaps and separate qualification stages. It does not grant runtime permission or establish ChatGPT capability parity. Public product behavior is the comparison target; proprietary implementation details are not assumed.', '',
        'Implementation and qualification remain independent. A path or test name is an ownership observation. `IMPLEMENTED_THIS_RUN` identifies concrete changes in this continuation, not completion of every acceptance condition. `PARTIAL` includes remaining integration or qualification gaps. `QUALIFICATION_ONLY` identifies work whose result requires an empirical campaign. No full-acceptance or release claim is made by this version.', '',
        '## Implementation inventory', '',
        '| State | Requirements |', '|---|---:|',
        *[f'| `{state}` | {counts[state]} |' for state in sorted(STATES)], '',
        '## Delivery sequence', '',
        '1. Preserve the accepted task, original conversation and authoritative state.',
        '2. Repair recovery, bounded evidence retrieval, criteria continuity and delivery.',
        '3. Complete repository, research, memory, model and worker integrations against their existing owners.',
        '4. Qualify conversation controls, multimodal paths, performance and privacy on their actual routes.',
        '5. Run separated development, held-out and adversarial evaluations, then current-source platform and release gates.', '',
        'Prerequisites below describe rollout dependencies. They do not automatically enable features or certify that a prerequisite passed. Hardware, provider, quality and release evidence must be recorded independently.', '',
        '## Numbered requirements', ''
    ]
    area = None
    for row in rows:
        if area != row['area']:
            area = row['area']
            lines.extend([f'### {area}', ''])
        paths = ', '.join(f'`{path}`' for path in row['production_paths']) or 'No complete production owner identified.'
        tests = ', '.join(f'`{path}`' for path in row['test_paths']) or 'No matching behavior test identified.'
        qualified = ', '.join(f"{stage}: {value['state']}" for stage, value in row['qualification'].items())
        lines.extend([
            f"#### {row['number']}. {row['id']} — {row['title']}", '',
            f"**{row['priority']} · phase {row['phase']} · {row['state']} · {row['owner']}**", '',
            row['change'], '',
            f"Acceptance: {row['acceptance']}", '',
            f"Production: {paths}", '', f"Behavior tests: {tests}", '',
            f"Remaining gap: {row['concrete_gap']}", '',
            f"Next action: {row['next_action']}", '',
            f"Prerequisites: {', '.join(row['prerequisites']) or 'None.'}", '',
            f"Qualification: {qualified}.", '',
            f"Limit: {row['qualification_limit']}", ''
        ])
    return '\n'.join(lines)


def csv_text(document: dict) -> str:
    stream = io.StringIO(newline='')
    fields = ['number', 'id', 'area', 'title', 'priority', 'phase', 'state', 'owner', 'change',
              'acceptance', 'prerequisites', 'production_paths', 'test_paths', 'concrete_gap',
              'next_action', 'qualification_limit']
    writer = csv.DictWriter(stream, fields, lineterminator='\n')
    writer.writeheader()
    for row in document['requirements']:
        writer.writerow({key: ';'.join(row[key]) if isinstance(row[key], list) else row[key] for key in fields})
    return stream.getvalue()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--write', action='store_true', help='Regenerate numbered Markdown and CSV views')
    args = parser.parse_args()
    document = json.loads((ROOT / MANIFEST).read_text())
    validate(document)
    for path, expected in ((MARKDOWN, markdown(document)), (CSV, csv_text(document))):
        target = ROOT / path
        if args.write:
            target.write_text(expected)
        elif not target.is_file() or target.read_text() != expected:
            raise SystemExit(f'Stale {path}: run python3 scripts/check_intelligence_architecture.py --write')
    print(f"Intelligence inventory: {len(document['requirements'])} unique requirements; paths, dependencies, evidence stages and generated views valid. Full acceptance remains unqualified.")
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
