#!/usr/bin/env python3
"""Measure packaged chat/voice/coordinator/tool-budget/OpenAI DEX against ART's fixed code-unit limit.

Like check_research_dispatch_size.py, read code_item.insns_size, which counts
16-bit code units including instruction payloads, not decoded opcodes. ART warns
and declines compilation when this value is >= UINT16_MAX / 4 (16,383).
Source: https://android.googlesource.com/platform/art/+/refs/heads/main/compiler/compiler.cc
"""
import argparse
from functools import lru_cache
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import zipfile


ART_CODE_UNIT_LIMIT = 65535 // 4
TARGET_CODE_UNITS = 12_000
HEADROOM_WARNING_CODE_UNITS = 14_000
CHAT = 'Ldev/chungjungsoo/gptmobile/presentation/ui/chat/'
VOICE = 'Ldev/chungjungsoo/gptmobile/presentation/ui/voice/'
SCREEN = CHAT + 'ChatScreenKt;'
GATEWAY_COORDINATOR = 'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunCoordinator'
AGENT_RUNNER = 'Ldev/chungjungsoo/gptmobile/data/agent/AgentRunner'
TOOL_EXECUTION_BUDGET = 'Ldev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget'
PROVIDER_TRANSPORT = 'Ldev/chungjungsoo/gptmobile/data/network/OpenAI'
PROVIDER_API = PROVIDER_TRANSPORT + 'APIImpl;'
MEASURED_PREFIXES = (CHAT, VOICE, GATEWAY_COORDINATOR, AGENT_RUNNER,
                     TOOL_EXECUTION_BUDGET, PROVIDER_TRANSPORT)
GATEWAY_RECOVERY_METHODS = (
    'recoverInterruptedGatewayRuns', 'recoverSavedGatewayRuns', 'recoverSavedGatewayRun',
    'parkUnavailableGatewayResult', 'inspectSavedGatewayResult', 'savedGatewayRecoveryError',
    'publishSavedGatewayResult', 'notifyRecoveredGatewayResult', 'retainGatewayRecoveryOutcome',
)


def headroom_tier(units):
    if units >= ART_CODE_UNIT_LIMIT:
        return 'oversized'
    if units >= HEADROOM_WARNING_CODE_UNITS:
        return 'critical'
    if units >= TARGET_CODE_UNITS:
        return 'refactor'
    return 'healthy'


def annotate_headroom(row):
    units = row['code_units']
    row.update(
        headroom_tier=headroom_tier(units),
        code_units_before_target=TARGET_CODE_UNITS - units,
        code_units_before_warning=HEADROOM_WARNING_CODE_UNITS - units,
        code_units_before_rejection=ART_CODE_UNIT_LIMIT - units,
    )
    # Descriptors suggest the Kotlin source owner, not an executed source map.
    # Top-level facade and coroutine names are lowered by the Kotlin compiler.
    owner = row['class']
    prefix = 'Ldev/chungjungsoo/gptmobile/'
    if owner.startswith(prefix) and owner.endswith(';'):
        stem = owner[1:-1].split('$', 1)[0]
        row['source_file_candidate'] = 'app/src/main/kotlin/' + stem.removesuffix('Kt') + '.kt'
    return row


def headroom_counts(rows):
    return {tier: sum(row['headroom_tier'] == tier for row in rows)
            for tier in ('healthy', 'refactor', 'critical', 'oversized')}


def measured_method(owner, method):
    # Capture every execution phase and generated continuation, even when a
    # refactor renames it. The original oversized execute body was outside the
    # narrower Gateway-recovery allowlist.
    return owner.startswith(MEASURED_PREFIXES)


def gateway_recovery_method(owner, method):
    return owner.startswith(GATEWAY_COORDINATOR) and any(
        name in method or ('$' + name + '$') in owner
        for name in GATEWAY_RECOVERY_METHODS
    )
MAX_APK_BYTES = 2 * 1024 * 1024 * 1024
MAX_DEX_BYTES = 128 * 1024 * 1024
MAX_TOTAL_DEX_BYTES = 1024 * 1024 * 1024
MAX_DEX_FILES = 128
MAX_NAME_BYTES = 65536
MAX_MEASURED_METHODS = 100000
MAX_ALL_METHODS = 1000000
# Mapping is scanned once, not loaded into memory. Bound total I/O and each line independently.
MAX_R8_MAPPING_BYTES = 1024 * 1024 * 1024
MAX_R8_MAPPING_LINE_BYTES = 1024 * 1024


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def r8_class_mapping(path, wanted):
    """Scan bounded R8 mapping bytes and retain only reported class identities."""
    if path.stat().st_size > MAX_R8_MAPPING_BYTES:
        raise ValueError('R8 mapping exceeds the bounded audit size')
    classes = {}
    digest = hashlib.sha256()
    total = 0
    found = False
    with path.open('rb') as source:
        while raw := source.readline(MAX_R8_MAPPING_LINE_BYTES + 1):
            total += len(raw)
            if total > MAX_R8_MAPPING_BYTES:
                raise ValueError('R8 mapping exceeds the bounded audit size')
            if len(raw) > MAX_R8_MAPPING_LINE_BYTES:
                raise ValueError('R8 mapping line exceeds the bounded audit size')
            digest.update(raw)
            line = raw.decode('utf-8', errors='strict')
            if line[:1].isspace() or line.startswith('#'):
                continue
            original, separator, obfuscated = line.rstrip('\r\n').partition(' -> ')
            if separator and original and obfuscated.endswith(':') and obfuscated[:-1] and ':' not in obfuscated[:-1]:
                found = True
                owner = 'L' + obfuscated[:-1].replace('.', '/') + ';'
                if owner in wanted:
                    classes[owner] = original
    if not found:
        raise ValueError('R8 mapping contains no class mappings')
    return classes, digest.hexdigest()


def attribute_r8_classes(rows, mapping_path):
    classes, digest = r8_class_mapping(mapping_path, {row['class'] for row in rows})
    for row in rows:
        original = classes.get(row['class'])
        if original is not None:
            row['original_class'] = original
    return digest


def dex_methods(data, dex_name, all_methods=False):
    """Read definitions, rejecting malformed tables and truncated code items."""
    if len(data) < 112 or data[:8] not in {
        b'dex\n035\0', b'dex\n037\0', b'dex\n038\0', b'dex\n039\0', b'dex\n040\0',
    }:
        raise ValueError('Unsupported or truncated DEX header')

    def region(offset, size):
        if offset < 0 or size < 0 or offset + size > len(data):
            raise ValueError('DEX range extends outside the file')

    def word(offset):
        region(offset, 4)
        return struct.unpack_from('<I', data, offset)[0]

    def short(offset):
        region(offset, 2)
        return struct.unpack_from('<H', data, offset)[0]

    def uleb(offset):
        value = 0
        for shift in range(0, 35, 7):
            region(offset, 1)
            byte = data[offset]
            offset += 1
            if shift == 28 and byte > 15:
                raise ValueError('DEX ULEB128 exceeds 32 bits')
            value |= (byte & 127) << shift
            if byte < 128:
                return value, offset
        raise ValueError('Invalid DEX ULEB128')

    if word(32) != len(data) or word(36) != 112 or word(40) != 0x12345678:
        raise ValueError('Invalid DEX size, header or endianness')
    for header, width in ((56, 4), (64, 4), (72, 12), (80, 8), (88, 8), (96, 32)):
        count, offset = word(header), word(header + 4)
        if count and (offset < 112 or offset % 4):
            raise ValueError('Invalid DEX table offset')
        region(offset, count * width)
    if word(64) > 65535 or word(72) > 65535:
        raise ValueError('DEX type or prototype table exceeds the format limit')
    # Field and method indices can use every unsigned 16-bit value. Class
    # definitions are instead bounded by the number of distinct types.
    if word(80) > 65536 or word(88) > 65536 or word(96) > word(64):
        raise ValueError('DEX member or class table exceeds its identifier space')

    @lru_cache(maxsize=8192)
    def string(index):
        if index >= word(56):
            raise ValueError('Invalid DEX string index')
        offset = word(word(60) + index * 4)
        _, offset = uleb(offset)
        end = data.find(b'\0', offset, min(len(data), offset + MAX_NAME_BYTES))
        if end < 0:
            raise ValueError('Unterminated or oversized DEX identifier')
        # These package descriptors and Kotlin method names are ASCII. Other
        # legal MUTF-8 names can be represented lossily without changing size.
        return data[offset:end].decode('utf-8', errors='replace')

    def type_name(index):
        if index >= word(64):
            raise ValueError('Invalid DEX type index')
        return string(word(word(68) + index * 4))

    @lru_cache(maxsize=8192)
    def prototype(index):
        if index >= word(72):
            raise ValueError('Invalid DEX prototype index')
        entry = word(76) + index * 12
        result = type_name(word(entry + 4))
        parameters = word(entry + 8)
        arguments = []
        length = len(result) + 2
        if length > MAX_NAME_BYTES:
            raise ValueError('DEX method signature exceeds the bounded audit size')
        if parameters:
            if parameters < 112 or parameters % 4:
                raise ValueError('Invalid DEX prototype parameter offset')
            count = word(parameters)
            if count > 65535:
                raise ValueError('DEX prototype parameter count exceeds the bounded audit size')
            region(parameters + 4, count * 2)
            for position in range(count):
                argument = type_name(short(parameters + 4 + position * 2))
                length += len(argument)
                if length > MAX_NAME_BYTES:
                    raise ValueError('DEX method signature exceeds the bounded audit size')
                arguments.append(argument)
        return '(' + ''.join(arguments) + ')' + result

    rows, owners = [], set()
    for index in range(word(96)):
        entry = word(100) + index * 32
        owner = type_name(word(entry))
        if not all_methods and not owner.startswith(MEASURED_PREFIXES):
            continue
        if owner in owners:
            raise ValueError('Duplicate chat/voice class definition')
        owners.add(owner)
        cursor = word(entry + 24)
        if not cursor:
            continue
        counts = []
        for _ in range(4):
            count, cursor = uleb(cursor)
            counts.append(count)
        if sum(counts[:2]) > word(80) or sum(counts[2:]) > word(88):
            raise ValueError('Class members exceed DEX identifier counts')
        for _ in range(counts[0] + counts[1]):
            _, cursor = uleb(cursor)
            _, cursor = uleb(cursor)
        for count in counts[2:]:
            method_index = 0
            for method_position in range(count):
                delta, cursor = uleb(cursor)
                if method_position and delta == 0:
                    raise ValueError('Duplicate DEX method definition')
                method_index += delta
                _, cursor = uleb(cursor)
                code_offset, cursor = uleb(cursor)
                if method_index >= word(88):
                    raise ValueError('Invalid DEX method index')
                method = word(92) + method_index * 8
                if type_name(short(method)) != owner:
                    raise ValueError('DEX method definition belongs to another class')
                if not code_offset:
                    continue
                if code_offset < 112 or code_offset % 4:
                    raise ValueError('Misaligned DEX code item')
                region(code_offset, 16)
                units = word(code_offset + 12)
                if units == 0:
                    raise ValueError('Executable DEX definition has an empty code item')
                region(code_offset + 16, units * 2)
                method_name = string(word(method + 4))
                if not all_methods and not measured_method(owner, method_name):
                    continue
                rows.append({
                    'dex': dex_name, 'class': owner,
                    'method': method_name, 'signature': prototype(short(method + 2)),
                    'code_units': units, 'dex_instruction_bytes': units * 2,
                })
    return rows, owners


def primary_method(row, name):
    # Inline Dp parameters mangle the actual function name. Synthetic accessors,
    # $default methods and lambda/continuation wrappers cannot substitute for it.
    return row['class'] == SCREEN and '$' not in row['method'] and (
        row['method'] == name or row['method'].startswith(name + '-')
    )


def inspect_apk(apk, all_methods=False):
    rows, owners, dex_names = [], set(), []
    with zipfile.ZipFile(apk) as archive:
        is_bundle = all_methods and apk.suffix.lower() == '.aab'
        pattern = r'[^/]+/dex/classes(?:[0-9]+)?\.dex' if is_bundle else r'classes(?:[0-9]+)?\.dex'
        entries = [entry for entry in archive.infolist() if re.fullmatch(pattern, entry.filename)]
        if all_methods:
            groups = {}
            for entry in entries:
                parent, _, name = entry.filename.rpartition('/')
                groups.setdefault(parent, set()).add(name)
            root = 'base/dex' if is_bundle else ''
            if root not in groups:
                raise ValueError('Missing base packaged DEX')
            for names in groups.values():
                expected = {'classes.dex'} | {f'classes{i}.dex' for i in range(2, len(names) + 1)}
                if names != expected:
                    raise ValueError('Noncanonical or incomplete multidex inventory')
        if not entries or len(entries) > MAX_DEX_FILES:
            raise ValueError('Missing or unexpectedly numerous packaged DEX files')
        if len({entry.filename for entry in entries}) != len(entries):
            raise ValueError('Duplicate packaged DEX names')
        if sum(entry.file_size for entry in entries) > MAX_TOTAL_DEX_BYTES:
            raise ValueError('Packaged DEX bytes exceed the bounded audit size')
        for entry in entries:
            if entry.file_size > MAX_DEX_BYTES:
                raise ValueError('A DEX file exceeds the bounded audit size')
            with archive.open(entry) as stream:
                data = stream.read(MAX_DEX_BYTES + 1)
            if len(data) != entry.file_size or len(data) > MAX_DEX_BYTES:
                raise ValueError('Packaged DEX length differs from its bounded ZIP entry')
            found, definitions = dex_methods(data, entry.filename, all_methods=all_methods)
            if owners & definitions:
                raise ValueError('Duplicate chat/voice class across DEX files')
            owners.update(definitions)
            if len(rows) + len(found) > (MAX_ALL_METHODS if all_methods else MAX_MEASURED_METHODS):
                raise ValueError('Measured definitions exceed the bounded audit size')
            rows.extend(found)
            dex_names.append(entry.filename)
    rows.sort(key=lambda row: (-row['code_units'], row['class'], row['method']))
    return rows, dex_names


def report_apk(apk, source_commit=None, require_gateway_recovery=False, require_agent_execution=False,
               require_provider_transport=False, require_agent_runner=False):
    report = {
        'schema_version': 1, 'apk': apk.name, 'status': 'ERROR',
        'source_commit': source_commit,
        'source_commit_provenance': 'CI GITHUB_SHA or explicit caller argument; APK bytes are independently hashed',
        'exclusive_max_code_units': ART_CODE_UNIT_LIMIT,
        'target_code_units': TARGET_CODE_UNITS,
        'headroom_warning_code_units': HEADROOM_WARNING_CODE_UNITS,
        'art_warning_condition': 'code_item.insns_size >= UINT16_MAX / 4',
        'measurement': '16-bit DEX code units, including variable-width instructions and payloads',
        'scope': ['chat UI and generated classes', 'voice UI and generated classes', 'Agent coordinator, execution, Gateway recovery and generated classes', 'Agent runner, tool batch phases and generated classes', 'Tool execution budget, prepared-call phases and generated classes', 'OpenAI provider transport, extracted phases and generated classes'],
        'limitation': 'Static packaged size; not evidence of device ART compilation or frame-time performance',
    }
    try:
        if source_commit is not None and not re.fullmatch(r'[0-9a-fA-F]{40}', source_commit):
            raise ValueError('Source commit must be a complete Git SHA-1')
        report['apk_bytes'] = apk.stat().st_size
        if report['apk_bytes'] > MAX_APK_BYTES:
            raise ValueError('APK exceeds the bounded audit size')
        report['apk_sha256'] = sha256(apk)
        rows, dex_names = inspect_apk(apk)
        primary = {name: [row for row in rows if primary_method(row, name)]
                   for name in ('ChatScreen', 'ChatScreenContent')}
        for row in rows:
            annotate_headroom(row)
        oversized = [row for row in rows if row['code_units'] >= ART_CODE_UNIT_LIMIT]
        errors = [f'Expected one actual {name} definition, found {len(found)}; wrappers are insufficient'
                  for name, found in primary.items() if len(found) != 1]
        coordinator = [row for row in rows if row['class'].startswith(GATEWAY_COORDINATOR)]
        gateway_recovery = [row for row in coordinator if gateway_recovery_method(row['class'], row['method'])]
        if require_gateway_recovery and not any(
            row['class'] == GATEWAY_COORDINATOR + ';' and row['method'] == 'recoverInterruptedGatewayRuns'
            for row in gateway_recovery
        ):
            errors.append('Missing actual Gateway recovery entry point; wrappers are insufficient')
        if require_agent_execution and not any(
            row['class'] == GATEWAY_COORDINATOR + ';' and row['method'] == 'execute'
            for row in coordinator
        ):
            errors.append('Missing actual Agent execution entry point; wrappers are insufficient')
        report['agent_coordinator_methods'] = coordinator
        report['gateway_recovery_methods'] = gateway_recovery
        runner = [row for row in rows if row['class'].startswith(AGENT_RUNNER)]
        if require_agent_runner:
            for method in ('executeLoop', 'processToolCalls'):
                if not any(row['class'] == AGENT_RUNNER + ';' and row['method'] == method for row in runner):
                    errors.append(f'Missing actual AgentRunner {method} definition; wrappers are insufficient')
        report['agent_runner_methods'] = runner
        provider = [row for row in rows if row['class'].startswith(PROVIDER_TRANSPORT)]
        if require_provider_transport:
            for method in ('streamChatCompletion', 'streamResponses'):
                if not any(row['class'] == PROVIDER_API and row['method'] == method for row in provider):
                    errors.append(f'Missing actual OpenAI {method} entry point; wrappers are insufficient')
        report['provider_transport_methods'] = provider
        report.update({
            'dex_files': dex_names, 'method_count': len(rows),
            'primary_methods': primary, 'oversized_methods': oversized,
            'largest_methods': rows[:25], 'errors': errors,
            'headroom_counts': headroom_counts(rows),
            'status': 'FAIL' if errors or oversized else 'PASS',
        })
    except (OSError, ValueError, IndexError, struct.error, zipfile.BadZipFile, RuntimeError) as error:
        report['errors'] = [str(error)]
    return report


def report_all_apk(apk, source_commit=None, mapping_path=None):
    """Audit every executable packaged method, including obfuscated R8 names."""
    report = {
        'schema_version': 1, 'apk': apk.name, 'status': 'ERROR',
        'source_commit': source_commit,
        'source_commit_provenance': 'CI checkout revision; package independently hashed',
        'exclusive_max_code_units': ART_CODE_UNIT_LIMIT,
        'target_code_units': TARGET_CODE_UNITS,
        'headroom_warning_code_units': HEADROOM_WARNING_CODE_UNITS,
        'measurement': '16-bit DEX code units (code_item.insns_size)',
        'scope': ['all executable packaged methods, including dependencies and R8-generated code'],
        'limitation': 'Static DEX measurement; not evidence of device ART performance or source attribution',
    }
    try:
        if source_commit is None or not re.fullmatch(r'[0-9a-fA-F]{40}', source_commit):
            raise ValueError('All-method audit requires a complete source commit SHA')
        report['apk_bytes'] = apk.stat().st_size
        if report['apk_bytes'] > MAX_APK_BYTES:
            raise ValueError('Package exceeds the bounded audit size')
        report['apk_sha256'] = sha256(apk)
        rows, dex_names = inspect_apk(apk, all_methods=True)
        if not rows:
            raise ValueError('No executable methods found')
        for row in rows:
            annotate_headroom(row)
        oversized = [row for row in rows if row['code_units'] >= ART_CODE_UNIT_LIMIT]
        report.update({
            'dex_files': dex_names, 'method_count': len(rows),
            'oversized_methods': oversized, 'largest_methods': rows[:25],
            'headroom_counts': headroom_counts(rows),
            'errors': [], 'status': 'FAIL' if oversized else 'PASS',
        })
        if mapping_path is not None:
            # Preserve the actual DEX measurement even if attribution fails.
            # The outer exception handler still fails the required audit closed.
            status = report['status']
            report['dex_measurement_status'] = status
            report['status'] = 'ERROR'
            report['r8_mapping_status'] = 'ERROR'
            report['r8_mapping_sha256'] = attribute_r8_classes(oversized + rows[:25], mapping_path)
            report['r8_mapping_status'] = 'PARSED'
            report['status'] = status
    except (OSError, ValueError, IndexError, struct.error, zipfile.BadZipFile, RuntimeError) as error:
        report['errors'] = [str(error)]
    return report


def main(argv=None):
    arguments = argparse.ArgumentParser(description=__doc__)
    arguments.add_argument('apk', type=Path)
    arguments.add_argument('--report', type=Path, required=True)
    arguments.add_argument('--source-commit', default=os.environ.get('GITHUB_SHA'))
    arguments.add_argument('--require-gateway-recovery', action='store_true')
    arguments.add_argument('--require-agent-execution', action='store_true')
    arguments.add_argument('--require-agent-runner', action='store_true')
    arguments.add_argument('--require-provider-transport', action='store_true')
    arguments.add_argument('--all-methods', action='store_true', help='Audit all packaged APK or AAB methods, including obfuscated code')
    arguments.add_argument('--mapping', type=Path, help='R8 mapping used only to attribute obfuscated all-method findings')
    args = arguments.parse_args(argv)
    if args.all_methods and (args.require_gateway_recovery or args.require_agent_execution or args.require_provider_transport or args.require_agent_runner):
        arguments.error('Original-name requirements cannot be combined with --all-methods')
    if args.mapping is not None and not args.all_methods:
        arguments.error('--mapping requires --all-methods')
    if args.all_methods:
        report = report_all_apk(args.apk, args.source_commit, args.mapping)
    else:
        report = report_apk(args.apk, args.source_commit, args.require_gateway_recovery, args.require_agent_execution,
                            args.require_provider_transport, args.require_agent_runner)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({key: report.get(key) for key in (
        'apk', 'apk_sha256', 'source_commit', 'status', 'primary_methods',
        'oversized_methods', 'errors',
    )}, indent=2))
    return 0 if report['status'] == 'PASS' else 1


if __name__ == '__main__':
    raise SystemExit(main())
