import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import re
import struct
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from scripts.tests.test_mediapipe_jni import dex_fixture, uleb


SPEC = importlib.util.spec_from_file_location('chat_size', Path(__file__).parents[1] / 'check_chat_method_size.py')
SIZE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SIZE)

CHAT = 'Ldev/chungjungsoo/gptmobile/presentation/ui/chat/'
SCREEN = CHAT + 'ChatScreenKt;'
VOICE = 'Ldev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceConversationContentKt;'
PRIMARY = ('ChatScreen-WN4HLf4', 'ChatScreenContent-WN4HLf4')
COMMIT = '0123456789abcdef0123456789abcdef01234567'


def executable_fixture(definitions, references=()):
    """Add bounded real code_item bodies to the independent JNI DEX fixture.

    Plain-name fixtures use ()V; (name, signature) keys declare actual overloads.
    References without class-data definitions
    stay in method_ids, allowing a regression for the false-positive lookup.
    """
    def key(value):
        return value if isinstance(value, tuple) else (value, '()V')

    def prototype(signature):
        arguments, result = signature[1:].split(')')
        return result, tuple(re.findall(r'\[*L[^;]+;|\[*[BCDFIJSZ]', arguments))

    classes = {owner: {'methods': [(*key(name), 9) for name in methods]}
               for owner, methods in definitions.items()}
    declared = {}
    for owner, name in references:
        declared.setdefault(owner, {'methods': []})['methods'].append((name, '()V', 9))
    data = bytearray(dex_fixture(classes, declared))
    method_ids = {row: index for index, row in enumerate(sorted({
        *((owner, *key(name)) for owner, methods in definitions.items() for name in methods),
        *((owner, name, '()V') for owner, name in references),
    }, key=lambda row: (row[0], row[1], prototype(row[2]))))}

    def emit(content, aligned=False):
        if aligned:
            data.extend(bytes((-len(data)) % 4))
        offset = len(data)
        data.extend(content)
        return offset

    class_table = struct.unpack_from('<I', data, 100)[0]
    for index, (owner, methods) in enumerate(sorted(definitions.items())):
        bodies = {}
        for name, units in methods.items():
            # A None body is an identifier/definition without executable code.
            bodies[name] = 0 if units is None else emit(
                struct.pack('<HHHHII', 1, 0, 0, 0, 0, units)
                + b'\0\0' * (units - 1) + b'\x0e\0', aligned=True,
            )
        content = bytearray(uleb(0) + uleb(0) + uleb(len(methods)) + uleb(0))
        previous = 0
        for name in sorted(methods, key=lambda value: method_ids[(owner, *key(value))]):
            identifier = method_ids[(owner, *key(name))]
            content.extend(uleb(identifier - previous) + uleb(9) + uleb(bodies[name]))
            previous = identifier
        struct.pack_into('<I', data, class_table + index * 32 + 24, emit(content))
    struct.pack_into('<I', data, 32, len(data))
    return bytes(data)


def primary_definitions(units=8):
    return {SCREEN: {name: units for name in PRIMARY}}


class ChatMethodSizeTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.apk = Path(self.directory.name) / 'app-debug.apk'

    def archive(self, *dexes):
        with ZipFile(self.apk, 'w') as archive:
            for index, dex in enumerate(dexes):
                archive.writestr(f"classes{index + 1 if index else ''}.dex", dex)
        return self.apk

    def report(self, *dexes):
        return SIZE.report_apk(self.archive(*dexes), COMMIT)

    def test_actual_prototypes_distinguish_overloads_and_reject_invalid_indices(self):
        definitions = {SCREEN: {('overloaded', '()V'): 12, ('overloaded', '(I[Ljava/lang/String;)I'): 13}}
        payload = executable_fixture(definitions)
        rows, _ = SIZE.dex_methods(payload, 'classes.dex', all_methods=True)
        self.assertEqual({'()V': 12, '(I[Ljava/lang/String;)I': 13},
                         {row['signature']: row['code_units'] for row in rows})
        corrupted = bytearray(payload)
        method_table = struct.unpack_from('<I', corrupted, 92)[0]
        struct.pack_into('<H', corrupted, method_table + 2, 65535)
        with self.assertRaisesRegex(ValueError, 'prototype index'):
            SIZE.dex_methods(bytes(corrupted), 'classes.dex', all_methods=True)
        corrupted = bytearray(payload)
        prototype_table = struct.unpack_from('<I', corrupted, 76)[0]
        struct.pack_into('<I', corrupted, prototype_table + 8, len(corrupted) + 4)
        with self.assertRaises(ValueError):
            SIZE.dex_methods(bytes(corrupted), 'classes.dex', all_methods=True)

    def test_packaged_headroom_tiers_keep_the_original_rejection_boundary(self):
        for units, tier, status in ((11999, 'healthy', 'PASS'), (12000, 'refactor', 'PASS'),
                                    (13999, 'refactor', 'PASS'), (14000, 'critical', 'PASS'),
                                    (16382, 'critical', 'PASS'), (16383, 'oversized', 'FAIL')):
            with self.subTest(units=units):
                report = self.report(executable_fixture(primary_definitions(units)))
                self.assertEqual(status, report['status'])
                row = report['largest_methods'][0]
                self.assertEqual(tier, row['headroom_tier'])
                self.assertEqual(14000 - units, row['code_units_before_warning'])
                self.assertEqual(16383 - units, row['code_units_before_rejection'])
                self.assertEqual('app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatScreen.kt',
                                 row['source_file_candidate'])

    def test_all_methods_measures_obfuscated_owners_and_exclusive_limit(self):
        apk = self.archive(executable_fixture({'La;': {'invokeSuspend': 16382}}))
        report = SIZE.report_all_apk(apk, COMMIT)
        self.assertEqual(report['status'], 'PASS')
        self.assertEqual(report['method_count'], 1)
        apk = self.archive(executable_fixture({'La;': {'invokeSuspend': 16383}}))
        report = SIZE.report_all_apk(apk, COMMIT)
        self.assertEqual(report['status'], 'FAIL')
        self.assertEqual(report['oversized_methods'][0]['class'], 'La;')

    def test_all_methods_attributes_obfuscated_class_without_changing_strict_result(self):
        apk = self.archive(executable_fixture({'La/b;': {'invokeSuspend': 16383}}))
        mapping = Path(self.directory.name) / 'mapping.txt'
        mapping.write_text('dev.example.LargeCoroutine -> a.b:\n    1:2:void invokeSuspend():3:4 -> invokeSuspend\n')
        report = SIZE.report_all_apk(apk, COMMIT, mapping)
        self.assertEqual('FAIL', report['status'])
        self.assertEqual('dev.example.LargeCoroutine', report['oversized_methods'][0]['original_class'])
        self.assertEqual(16383, report['oversized_methods'][0]['code_units'])
        mapping.write_text('# no mappings\n')
        self.assertEqual('ERROR', SIZE.report_all_apk(apk, COMMIT, mapping)['status'])

    def test_mapping_failure_preserves_actual_dex_evidence_and_fails_closed(self):
        mapping = Path(self.directory.name) / 'mapping.txt'
        mapping.write_text('dev.example.LargeCoroutine -> a.b:\n')
        for units in (16382, 16383):
            apk = self.archive(executable_fixture({'La/b;': {'invokeSuspend': units}}))
            for limit in ('MAX_R8_MAPPING_BYTES', 'MAX_R8_MAPPING_LINE_BYTES'):
                with self.subTest(units=units, limit=limit), patch.object(SIZE, limit, 8):
                    report = SIZE.report_all_apk(apk, COMMIT, mapping)
                    self.assertEqual('ERROR', report['status'])
                    self.assertEqual('ERROR', report['r8_mapping_status'])
                    self.assertEqual('FAIL' if units == 16383 else 'PASS', report['dex_measurement_status'])
                    self.assertEqual(1, report['method_count'])
                    self.assertEqual(units, report['largest_methods'][0]['code_units'])
                    self.assertEqual(int(units == 16383), len(report['oversized_methods']))
                    self.assertNotIn('r8_mapping_sha256', report)

    def test_mapping_scan_retains_only_requested_classes_and_hashes_exact_bytes(self):
        mapping = Path(self.directory.name) / 'mapping.txt'
        payload = (b'# compiler metadata\r\n'
                   b'original.Unrelated -> a.c:\r\n'
                   b'original.Target -> a.b:\r\n'
                   b'    1:2:void invokeSuspend():3:4 -> invokeSuspend\r\n')
        mapping.write_bytes(payload)
        classes, digest = SIZE.r8_class_mapping(mapping, {'La/b;'})
        self.assertEqual({'La/b;': 'original.Target'}, classes)
        self.assertEqual(hashlib.sha256(payload).hexdigest(), digest)
        apk = self.archive(executable_fixture({'La/b;': {'invokeSuspend': 16383}}))
        report = SIZE.report_all_apk(apk, COMMIT, mapping)
        self.assertEqual('FAIL', report['status'])
        self.assertEqual('PARSED', report['r8_mapping_status'])
        self.assertEqual(digest, report['r8_mapping_sha256'])
        self.assertEqual('original.Target', report['oversized_methods'][0]['original_class'])

    def test_unusable_mapping_keeps_oversized_method_evidence(self):
        mapping = Path(self.directory.name) / 'mapping.txt'
        apk = self.archive(executable_fixture({'La/b;': {'invokeSuspend': 16383}}))
        for payload in (b'# empty', b'\xff', None):
            with self.subTest(payload=payload):
                if payload is None:
                    mapping.unlink()
                else:
                    mapping.write_bytes(payload)
                report = SIZE.report_all_apk(apk, COMMIT, mapping)
                self.assertEqual('ERROR', report['status'])
                self.assertEqual('FAIL', report['dex_measurement_status'])
                self.assertEqual(16383, report['oversized_methods'][0]['code_units'])

    def test_all_methods_requires_revision_and_nonempty_executable_inventory(self):
        apk = self.archive(executable_fixture({'La;': {'invokeSuspend': 12}}))
        self.assertEqual(SIZE.report_all_apk(apk)['status'], 'ERROR')
        apk = self.archive(executable_fixture({'La;': {'invokeSuspend': None}}))
        self.assertEqual(SIZE.report_all_apk(apk, COMMIT)['status'], 'ERROR')

    def test_all_methods_bundle_checks_base_and_feature_dex(self):
        bundle = self.apk.with_suffix('.aab')
        with ZipFile(bundle, 'w') as archive:
            archive.writestr('base/dex/classes.dex', executable_fixture({'La;': {'a': 5}}))
            archive.writestr('feature/dex/classes.dex', executable_fixture({'Lb;': {'b': 16383}}))
        report = SIZE.report_all_apk(bundle, COMMIT)
        self.assertEqual(report['status'], 'FAIL')
        self.assertEqual(report['method_count'], 2)
        self.assertEqual(report['oversized_methods'][0]['dex'], 'feature/dex/classes.dex')

    def test_all_methods_rejects_missing_multidex_base(self):
        with ZipFile(self.apk, 'w') as archive:
            archive.writestr('classes2.dex', executable_fixture({'La;': {'a': 5}}))
        self.assertEqual(SIZE.report_all_apk(self.apk, COMMIT)['status'], 'ERROR')

    def test_provider_transport_measures_both_entry_points_and_every_extracted_continuation(self):
        for owner, method in (
            (SIZE.PROVIDER_API, 'streamChatCompletion'),
            (SIZE.PROVIDER_TRANSPORT + 'APIImpl$streamChatCompletion$1;', 'invokeSuspend'),
            (SIZE.PROVIDER_TRANSPORT + 'APIImpl$ChatCompletionStream;', 'readSseChatResponse'),
            (SIZE.PROVIDER_TRANSPORT + 'APIImpl$ChatCompletionStream$run$1;', 'invokeSuspend'),
            (SIZE.PROVIDER_TRANSPORT + 'APIImpl$streamResponses$1;', 'invokeSuspend'),
            (SIZE.PROVIDER_TRANSPORT + 'FutureExtractedPhase;', 'process'),
        ):
            with self.subTest(owner=owner, method=method):
                definitions = primary_definitions()
                definitions[SIZE.PROVIDER_API] = {'streamChatCompletion': 20, 'streamResponses': 20}
                definitions.setdefault(owner, {})[method] = SIZE.ART_CODE_UNIT_LIMIT
                report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT,
                                         require_provider_transport=True)
                self.assertEqual('FAIL', report['status'])
                self.assertEqual([(owner, method)], [(row['class'], row['method']) for row in report['oversized_methods']])
                definitions[owner][method] -= 1
                report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT,
                                         require_provider_transport=True)
                self.assertEqual('PASS', report['status'], report)

    def test_tool_budget_and_every_prepared_execution_phase_are_measured(self):
        for owner, method in (
            (SIZE.TOOL_EXECUTION_BUDGET + ';', 'bindPrepared'),
            (SIZE.TOOL_EXECUTION_BUDGET + '$bindPrepared$3$prepareExecution$19;', 'invokeSuspend'),
            (SIZE.TOOL_EXECUTION_BUDGET + '$BoundTool;', 'prepareExecution'),
            (SIZE.TOOL_EXECUTION_BUDGET + '$BoundTool$PreparedCall;', 'execute'),
            (SIZE.TOOL_EXECUTION_BUDGET + '$BoundTool$PreparedCall$finish$2;', 'invokeSuspend'),
        ):
            with self.subTest(owner=owner, method=method):
                definitions = primary_definitions()
                definitions[owner] = {method: 18648}
                report = self.report(executable_fixture(definitions))
                self.assertEqual('FAIL', report['status'])
                self.assertEqual([(owner, method, 18648)], [
                    (row['class'], row['method'], row['code_units'])
                    for row in report['oversized_methods']
                ])
                definitions[owner][method] = SIZE.ART_CODE_UNIT_LIMIT - 1
                self.assertEqual('PASS', self.report(executable_fixture(definitions))['status'])

    def test_provider_gate_requires_actual_api_definitions_instead_of_only_wrappers(self):
        definitions = primary_definitions()
        definitions[SIZE.PROVIDER_TRANSPORT + 'APIImpl$streamChatCompletion$1;'] = {'invokeSuspend': 20}
        report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT,
                                 require_provider_transport=True)
        self.assertEqual('FAIL', report['status'])
        self.assertEqual(2, len(report['errors']))
        self.assertTrue(all('Missing actual OpenAI' in message for message in report['errors']))

    def test_gateway_recovery_entry_and_suspended_bodies_are_measured(self):
        owner = SIZE.GATEWAY_COORDINATOR + ';'
        continuation = SIZE.GATEWAY_COORDINATOR + '$recoverSavedGatewayRun$1;'
        definitions = primary_definitions()
        definitions[owner] = {'recoverInterruptedGatewayRuns': 40, 'execute': 100}
        definitions[continuation] = {'invokeSuspend': 16383}
        report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT, True)
        self.assertEqual('FAIL', report['status'])
        self.assertEqual([continuation], [row['class'] for row in report['oversized_methods']])
        definitions[continuation]['invokeSuspend'] = 100
        report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT, True)
        self.assertEqual('PASS', report['status'], report)
        self.assertEqual(2, len(report['gateway_recovery_methods']))

    def test_execution_and_all_extracted_phases_cannot_escape_size_gate(self):
        owner = SIZE.GATEWAY_COORDINATOR + ';'
        for phase_owner, method in (
            (owner, 'execute'),
            (SIZE.GATEWAY_COORDINATOR + '$execute$2;', 'invokeSuspend'),
            (SIZE.GATEWAY_COORDINATOR + '$RunExecution;', 'finishResponse'),
            (SIZE.GATEWAY_COORDINATOR + '$RunExecution$failRun$2;', 'invokeSuspend'),
            (SIZE.GATEWAY_COORDINATOR + '$RenamedExecutionPhase;', 'invokeSuspend'),
        ):
            with self.subTest(owner=phase_owner, method=method):
                definitions = primary_definitions()
                definitions[owner] = {'execute': 50}
                definitions.setdefault(phase_owner, {})[method] = 25050
                report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT, require_agent_execution=True)
                self.assertEqual('FAIL', report['status'])
                self.assertEqual([25050], [row['code_units'] for row in report['oversized_methods']])
                definitions[phase_owner][method] = 100
                report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT, require_agent_execution=True)
                self.assertEqual('PASS', report['status'], report)

    def test_required_execution_cannot_be_replaced_by_a_continuation_or_accessor(self):
        definitions = primary_definitions()
        definitions[SIZE.GATEWAY_COORDINATOR + '$execute$2;'] = {'invokeSuspend': 10}
        definitions[SIZE.GATEWAY_COORDINATOR + ';'] = {'access$execute': 10}
        report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT, require_agent_execution=True)
        self.assertEqual('FAIL', report['status'])
        self.assertIn('Missing actual Agent execution', report['errors'][0])

    def test_agent_runner_batch_and_extracted_phases_cannot_escape_size_gate(self):
        owner = SIZE.AGENT_RUNNER + ';'
        for phase_owner, method in (
            (owner, 'processToolCalls'),
            (owner, 'prepareToolCallBatch'),
            (owner, 'executeAdmittedToolCallBatch'),
            (SIZE.AGENT_RUNNER + '$processToolCalls$1;', 'invokeSuspend'),
            (SIZE.AGENT_RUNNER + '$executeAdmittedToolCallBatch$1;', 'invokeSuspend'),
            (SIZE.AGENT_RUNNER + '$RenamedBatchPhase;', 'run'),
        ):
            with self.subTest(owner=phase_owner, method=method):
                definitions = primary_definitions()
                definitions[owner] = {'executeLoop': 20, 'processToolCalls': 20}
                definitions.setdefault(phase_owner, {})[method] = 16446
                report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT,
                                         require_agent_runner=True)
                self.assertEqual('FAIL', report['status'])
                self.assertEqual([(phase_owner, method, 16446)], [
                    (row['class'], row['method'], row['code_units'])
                    for row in report['oversized_methods']
                ])
                definitions[phase_owner][method] = SIZE.ART_CODE_UNIT_LIMIT - 1
                report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT,
                                         require_agent_runner=True)
                self.assertEqual('PASS', report['status'], report)

    def test_required_runner_definitions_cannot_be_replaced_by_wrappers_or_references(self):
        owner = SIZE.AGENT_RUNNER + ';'
        for missing in ('executeLoop', 'processToolCalls'):
            with self.subTest(missing=missing):
                definitions = primary_definitions()
                definitions[owner] = {
                    name: 20 for name in ('executeLoop', 'processToolCalls') if name != missing
                }
                definitions[owner]['access$' + missing] = 20
                definitions[SIZE.AGENT_RUNNER + '$' + missing + '$1;'] = {'invokeSuspend': 20}
                report = SIZE.report_apk(
                    self.archive(executable_fixture(definitions, ((owner, missing),))), COMMIT,
                    require_agent_runner=True,
                )
                self.assertEqual('FAIL', report['status'])
                self.assertEqual([f'Missing actual AgentRunner {missing} definition; wrappers are insufficient'],
                                 report['errors'])

    def test_required_gateway_recovery_cannot_be_replaced_by_a_wrapper(self):
        definitions = primary_definitions()
        definitions[SIZE.GATEWAY_COORDINATOR + '$recoverInterruptedGatewayRuns$1;'] = {'invokeSuspend': 10}
        report = SIZE.report_apk(self.archive(executable_fixture(definitions)), COMMIT, True)
        self.assertEqual('FAIL', report['status'])
        self.assertIn('Missing actual Gateway recovery', report['errors'][0])

    def test_actual_packaged_code_units_respect_art_boundary(self):
        for units, status in ((16382, 'PASS'), (16383, 'FAIL'), (16384, 'FAIL'), (16385, 'FAIL')):
            with self.subTest(code_units=units):
                report = self.report(executable_fixture(primary_definitions(units)))
                self.assertEqual(status, report['status'], report)
                actual = report['primary_methods']['ChatScreenContent'][0]
                self.assertEqual(units, actual['code_units'])
                self.assertEqual(2 * units, actual['dex_instruction_bytes'])
                self.assertEqual(2 if units >= 16383 else 0, len(report['oversized_methods']))

    def test_references_accessors_defaults_and_lambda_wrappers_cannot_replace_actual_definition(self):
        for replacement in (
            {SCREEN: {PRIMARY[0]: 8, 'access$' + PRIMARY[1]: 8}},
            {SCREEN: {PRIMARY[0]: 8, PRIMARY[1] + '$default': 8}},
            {SCREEN: {PRIMARY[0]: 8, PRIMARY[1] + '$lambda$1': 8}},
            {SCREEN: {PRIMARY[0]: 8}, CHAT + 'ChatScreenKt$ChatScreenContent$1;': {'invoke': 8}},
            {SCREEN: {PRIMARY[0]: 8, PRIMARY[1]: None}},
        ):
            with self.subTest(replacement=replacement):
                report = self.report(executable_fixture(replacement, ((SCREEN, PRIMARY[1]),)))
                self.assertEqual('FAIL', report['status'], report)
                self.assertIn('actual ChatScreenContent definition', report['errors'][0])

    def test_oversized_related_chat_and_voice_methods_fail_across_dex_files(self):
        report = self.report(
            executable_fixture(primary_definitions()),
            executable_fixture({
                CHAT + 'ChatScreenKt$Content$1;': {'invoke': 20000},
                VOICE: {'VoiceConversationScreen': 16383, 'SmallControl': 12},
            }),
        )
        self.assertEqual('FAIL', report['status'], report)
        self.assertEqual([20000, 16383], [row['code_units'] for row in report['oversized_methods']])
        self.assertTrue(all(row['dex'] == 'classes2.dex' for row in report['oversized_methods']))
        self.assertEqual([], report['errors'])

    def test_unrelated_large_method_does_not_expand_the_gate_scope(self):
        report = self.report(executable_fixture({**primary_definitions(), 'Lother/Screen;': {'ChatScreenContent': 20000}}))
        self.assertEqual('PASS', report['status'], report)
        self.assertEqual(2, report['method_count'])

    def test_missing_duplicate_and_truncated_dex_fail_closed(self):
        valid = executable_fixture(primary_definitions())
        malformed = bytearray(valid)
        struct.pack_into('<I', malformed, 92, len(valid) + 4)
        for dexes in ((), (valid, valid), (valid[:100],), (valid[:-1],), (bytes(malformed),)):
            with self.subTest(dex_count=len(dexes)):
                report = self.report(*dexes)
                self.assertEqual('ERROR', report['status'], report)
                self.assertTrue(report['errors'])

    def test_full_method_identifier_table_is_valid_in_multidex_apk(self):
        # R8 can fill a DEX with exactly 65,536 referenced methods.
        references = tuple((VOICE, f'reference{index:05d}') for index in range(65534))
        report = self.report(executable_fixture(primary_definitions(), references))
        self.assertEqual('PASS', report['status'], report)
        self.assertEqual(2, report['method_count'])

    def test_dex_payload_is_bounded_before_decompression(self):
        valid = executable_fixture(primary_definitions())
        self.archive(valid)
        with patch.object(SIZE, 'MAX_DEX_BYTES', len(valid) - 1), patch.object(ZipFile, 'open', side_effect=AssertionError('must reject before reading DEX')):
            report = SIZE.report_apk(self.apk, COMMIT)
        self.assertEqual('ERROR', report['status'])
        self.assertIn('bounded audit size', report['errors'][0])

    def test_truncated_code_item_cannot_claim_a_smaller_body(self):
        data = bytearray(executable_fixture(primary_definitions()))
        # Locate the fixture's unique header followed by eight code units.
        header = struct.pack('<HHHHII', 1, 0, 0, 0, 0, 8)
        offset = data.index(header, 112)
        struct.pack_into('<I', data, offset + 12, len(data))
        report = self.report(bytes(data))
        self.assertEqual('ERROR', report['status'], report)
        self.assertIn('range extends outside', report['errors'][0])

    def test_empty_executable_code_item_cannot_falsely_pass_the_size_gate(self):
        data = bytearray(executable_fixture(primary_definitions()))
        header = struct.pack('<HHHHII', 1, 0, 0, 0, 0, 8)
        offset = data.index(header, 112)
        struct.pack_into('<I', data, offset + 12, 0)
        report = self.report(bytes(data))
        self.assertEqual('ERROR', report['status'], report)
        self.assertIn('empty code item', report['errors'][0])

    def test_cli_writes_failure_report_with_actual_apk_digest_and_revision(self):
        self.archive(executable_fixture(primary_definitions(16383)))
        output = Path(self.directory.name) / 'report.json'
        with contextlib.redirect_stdout(io.StringIO()):
            code = SIZE.main([str(self.apk), '--report', str(output), '--source-commit', COMMIT])
        report = json.loads(output.read_text())
        self.assertEqual(1, code)
        self.assertEqual('FAIL', report['status'])
        self.assertEqual(hashlib.sha256(self.apk.read_bytes()).hexdigest(), report['apk_sha256'])
        self.assertEqual(COMMIT, report['source_commit'])
        self.assertEqual(2, len(report['oversized_methods']))

    def test_cli_retains_malformed_input_evidence_in_a_small_report(self):
        self.apk.write_bytes(b'not an apk')
        output = Path(self.directory.name) / 'report.json'
        with contextlib.redirect_stdout(io.StringIO()):
            code = SIZE.main([str(self.apk), '--report', str(output), '--source-commit', COMMIT])
        report = json.loads(output.read_text())
        self.assertEqual(1, code)
        self.assertEqual('ERROR', report['status'])
        self.assertTrue(report['errors'])
        self.assertEqual(hashlib.sha256(self.apk.read_bytes()).hexdigest(), report['apk_sha256'])


if __name__ == '__main__':
    unittest.main()
