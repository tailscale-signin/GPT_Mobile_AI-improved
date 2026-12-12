#!/usr/bin/env python3
"""Enforce reviewed state owners, dependency directions and critical journey selection."""
from __future__ import annotations

import json
from pathlib import Path, PurePosixPath
import re

ROOT = Path(__file__).resolve().parents[1]
POLICY = Path('docs/architecture/authority-boundaries.json')
APP = 'app/src/main/kotlin'
DOMAIN = 'core-domain/src/commonMain'
CAPTIONS = 'caption-core/src/commonMain'
PORTABLE = (DOMAIN, CAPTIONS)
UI = 'dev.chungjungsoo.gptmobile.presentation.'
IDENTIFIER = r'(?:[A-Za-z_][A-Za-z0-9_]*|`[^`\r\n]+`)'
QUALIFIED_NAME = IDENTIFIER + r'(?:\s*\.\s*(?:' + IDENTIFIER + r'|\*))+'
QUALIFIED_REFERENCE = re.compile(r'(?<![\w`])' + QUALIFIED_NAME)
IMPORT = re.compile(r'^[^\S\r\n]*import\s+(' + QUALIFIED_NAME + r')(?:\s+as\s+' + IDENTIFIER + r')?', re.M)


def qualified_dependencies(source: str) -> tuple[set[str], set[str]]:
    """Return imports and explicit qualified references from already-masked code.

    Normalize Kotlin whitespace and quoted identifiers without hiding executable
    template expressions. The second set excludes import declarations, so an
    existing import allowance cannot silently allow a new qualified call site.
    This is lexical source accounting, not compiler symbol resolution.
    """
    def normalize(value: str) -> str:
        return '.'.join(segment.strip().removeprefix('`').removesuffix('`')
                        for segment in re.split(r'\s*\.\s*', value))

    imports = {normalize(match.group(1)) for match in IMPORT.finditer(source)}
    executable = IMPORT.sub(lambda match: ''.join('\n' if char == '\n' else ' ' for char in match.group()), source)
    references = {normalize(match.group()) for match in QUALIFIED_REFERENCE.finditer(executable)}
    return imports, references


def code_only(source: str) -> str:
    """Mask literal data/comments, retaining executable Kotlin template expressions."""
    result, size = list(source), len(source)

    def mask(start: int, end: int) -> None:
        for index in range(start, end):
            if source[index] != '\n':
                result[index] = ' '

    def quoted(cursor: int) -> int:
        raw = source.startswith('"""', cursor)
        delimiter = '"""' if raw else source[cursor]
        templates = delimiter != "'"
        mask(cursor, cursor + len(delimiter))
        cursor += len(delimiter)
        while cursor < size:
            if source.startswith(delimiter, cursor):
                mask(cursor, cursor + len(delimiter))
                return cursor + len(delimiter)
            if not raw and source[cursor] == '\\':
                end = min(size, cursor + 2)
                mask(cursor, end)
                cursor = end
            elif templates and source.startswith('${', cursor):
                mask(cursor, cursor + 1)
                # Keep braces and their executable contents; nested strings and comments
                # are scanned in their own context instead of ending the outer literal.
                cursor = code(cursor + 2, template=True)
            elif templates and source.startswith('$`', cursor):
                mask(cursor, cursor + 1)
                start = cursor + 1
                end = source.find('`', start + 1)
                cursor = size if end < 0 else end + 1
                if end < 0 or not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*', source[start + 1:end]):
                    mask(start, cursor)
            elif templates and source[cursor] == '$' and cursor + 1 < size and (source[cursor + 1].isalpha() or source[cursor + 1] == '_'):
                mask(cursor, cursor + 1)
                cursor += 2
                while cursor < size and (source[cursor].isalnum() or source[cursor] == '_'):
                    cursor += 1
            else:
                mask(cursor, cursor + 1)
                cursor += 1
        return cursor

    def code(cursor: int, template: bool = False) -> int:
        braces = 0
        while cursor < size:
            start = cursor
            if source.startswith('//', cursor):
                end = source.find('\n', cursor)
                cursor = size if end < 0 else end
                mask(start, cursor)
            elif source.startswith('/*', cursor):
                cursor += 2
                depth = 1
                while cursor < size and depth:
                    if source.startswith('/*', cursor):
                        depth += 1
                        cursor += 2
                    elif source.startswith('*/', cursor):
                        depth -= 1
                        cursor += 2
                    else:
                        cursor += 1
                mask(start, cursor)
            elif source[cursor] == '`':
                end = source.find('`', cursor + 1)
                cursor = size if end < 0 else end + 1
                # Quotes, comment markers and braces are ordinary identifier
                # characters here. Preserve exact canonical names; opaque names
                # cannot name one of this policy's ASCII owners/package segments.
                if end < 0 or not re.fullmatch(r'[A-Za-z_][A-Za-z0-9_]*', source[start + 1:end]):
                    mask(start, cursor)
            elif source[cursor] in ('"', "'"):
                cursor = quoted(cursor)
            elif template and source[cursor] == '}' and braces == 0:
                return cursor + 1
            else:
                if source[cursor] == '{':
                    braces += 1
                elif source[cursor] == '}':
                    braces -= 1
                cursor += 1
        return cursor

    code(0)
    return ''.join(result)


def repository_file(root: Path, value: str) -> Path:
    path = PurePosixPath(value)
    if path.is_absolute() or '..' in path.parts or '\\' in value or str(path) != value:
        raise ValueError('Noncanonical architecture path: ' + value)
    result = root / path
    if not result.is_file() or not result.resolve().is_relative_to(root.resolve()):
        raise ValueError('Missing or escaping architecture path: ' + value)
    return result


def validate(policy: dict, root: Path = ROOT) -> None:
    if policy.get('schema_version') != 1:
        raise ValueError('Unsupported authority boundary schema')
    sources = {p.relative_to(root).as_posix(): code_only(p.read_text())
               for folder in (APP, *PORTABLE) for p in (root / folder).rglob('*.kt')}
    owners = policy.get('owners', [])
    if not owners or len({owner['symbol'] for owner in owners}) != len(owners):
        raise ValueError('Authority owners must be explicit and unique')
    for owner in owners:
        repository_file(root, owner['path'])
        symbol = owner['symbol']
        if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*', symbol) or not owner.get('authority'):
            raise ValueError('Invalid authoritative symbol')
        identifier = r'(?:' + re.escape(symbol) + r'|`' + re.escape(symbol) + r'`)'
        definition = re.compile(r'\b(?:class|interface|object)\s+' + identifier + r'(?![\w`])')
        matches = [path for path, source in sources.items() if definition.search(source)]
        if matches != [owner['path']]:
            raise ValueError(f'{symbol}: expected one definition in {owner["path"]}, found {matches}')
        for call in owner.get('exclusive_mutations', []):
            if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*', call):
                raise ValueError('Invalid exclusive mutation name')
            # A callable reference can dispatch later; restricting only name(...)
            # would miss dao::rawWrite and quoted Kotlin identifiers.
            reference = re.compile(r'(?<![\w`])(?:' + re.escape(call) + r'|`' + re.escape(call) + r'`)(?![\w`])')
            forbidden = [path for path, source in sources.items() if path != owner['path']
                         and reference.search(source)]
            if forbidden:
                raise ValueError(f'{call}: mutation bypasses {symbol}: {forbidden}')
    observed, observed_qualified = set(), set()
    for path, source in sources.items():
        imports, references = qualified_dependencies(source)
        if any(path.startswith(folder + '/') for folder in PORTABLE):
            if any(item.startswith(('android.', 'androidx.', 'dagger.', 'dev.chungjungsoo.gptmobile.data.', UI)) for item in imports | references):
                raise ValueError('Portable domain references a platform or application layer: ' + path)
        if '/gptmobile/data/' in path:
            observed.update((path, target) for target in imports if target.startswith(UI))
            observed_qualified.update((path, target) for target in references if target.startswith(UI))
    permitted = policy.get('legacy_reverse_imports', [])
    allowed = {(item['path'], item['target']) for item in permitted}
    if len(allowed) != len(permitted) or any(not item.get('retirement_condition') for item in permitted):
        raise ValueError('Legacy dependencies need unique entries and retirement conditions')
    if observed - allowed:
        raise ValueError('New data-to-presentation dependencies: ' + str(sorted(observed - allowed)))
    if allowed - observed:
        raise ValueError('Remove retired dependencies from the inventory: ' + str(sorted(allowed - observed)))
    permitted_qualified = policy.get('legacy_reverse_references', [])
    allowed_qualified = {(item['path'], item['target']) for item in permitted_qualified}
    if len(allowed_qualified) != len(permitted_qualified) or any(not item.get('retirement_condition') for item in permitted_qualified):
        raise ValueError('Legacy qualified dependencies need unique entries and retirement conditions')
    if observed_qualified - allowed_qualified:
        raise ValueError('New fully-qualified data-to-presentation dependencies: ' + str(sorted(observed_qualified - allowed_qualified)))
    if allowed_qualified - observed_qualified:
        raise ValueError('Remove retired qualified dependencies from the inventory: ' + str(sorted(allowed_qualified - observed_qualified)))
    for boundary in policy.get('observer_boundaries', []):
        path = boundary['path']
        repository_file(root, path)
        source = sources[path]
        if not boundary.get('purpose'):
            raise ValueError('Observer boundary must explain its authority limit')
        for name in boundary['forbidden_symbols']:
            if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]*', name):
                raise ValueError('Invalid observer boundary symbol')
            if re.search(r'\b' + re.escape(name) + r'\b', source):
                raise ValueError(f'{path}: observer/storage code acquired dispatch authority through {name}')
    workflow = repository_file(root, policy['critical_journey_workflow']).read_text()
    for test in policy.get('critical_journey_tests', []):
        source = repository_file(root, test['path']).read_text()
        code = code_only(source)
        if not re.search(r'\bclass\s+' + re.escape(test['class'].rpartition('.')[2]) + r'\b', code) or '@Test' not in code:
            raise ValueError('Critical journey test owner missing: ' + test['path'])
        executable_workflow = '\n'.join(line for line in workflow.splitlines() if not line.lstrip().startswith('#'))
        if "--tests '" + test['class'] + "'" not in executable_workflow:
            raise ValueError('Critical journey missing from early Android gate: ' + test['class'])


def main() -> int:
    policy = json.loads((ROOT / POLICY).read_text())
    validate(policy)
    print(f'Authority boundaries: {len(policy["owners"])} canonical owners; {len(policy["legacy_reverse_imports"])} legacy imports and {len(policy.get("legacy_reverse_references", []))} legacy qualified references; {len(policy["critical_journey_tests"])} mandatory early Android test classes.')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
