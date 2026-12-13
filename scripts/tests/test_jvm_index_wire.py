"""Lossless compact artifacts, bounded decoding, and dependency-free host reads."""
from copy import deepcopy
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from build_jvm_call_index import write_index
from v14.code_graph.jvm_impact import CompilerEvidence, Index, Unavailable
from v14.code_graph.jvm_index_wire import decode_index, encode_index


def fixture(owner='example/Api', count=1):
    key = owner + '.call(L' + owner + ';)V'
    return {
        'schema': 2, 'commit_sha': 'a' * 40, 'analyzed_sha': 'a' * 40, 'tree_sha': 'b' * 40,
        'run_id': '1234', 'run_attempt': '2',
        'files': [['src/main/Api.java', 'c' * 40, count + 2], ['src/test/ApiTest.java', 'd' * 40, count + 2]],
        'methods': [[key, 0, 1, 'e' * 64], ['example/ApiTest.run()V', 1, 1, 'f' * 64]],
        'calls': [[1, 0, line] for line in range(1, count + 1)],
        'classes': [[owner, 0, 33, 'java/lang/Object', []], ['example/ApiTest', 1, 33, 'java/lang/Object', []]],
        'method_access': [9, 9], 'method_lines': [[1], list(range(1, count + 1))],
        'invocations': [[1, key, 184, line] for line in range(1, count + 1)],
        'generated_origins': [], 'generation_tasks': [],
        'hierarchy_coverage': {'excluded_classes': 0, 'external_invocations': 0},
    }


def snapshot(data):
    return {'manifest': {path: {'sha': blob} for path, blob, _ in data['files']}}


class CompactIndexTest(unittest.TestCase):
    def test_long_repeated_targets_fit_the_same_cap_without_omitting_edges(self):
        data = fixture('example/' + 'GeneratedNestedOwner' * 40, count=4000)
        original = json.dumps(data, separators=(',', ':')).encode()
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            with patch('build_jvm_call_index.JSON_LIMIT', len(original) // 20):
                size = write_index(data, target)
            wire = json.loads(target.read_text())
            self.assertEqual(3, wire['schema'])
            self.assertLess(size, len(original) // 20)
            self.assertEqual(data, decode_index(wire))
            self.assertEqual(4000, len(wire['calls']))
            self.assertEqual(4000, len(wire['invocations']))
            read = Index(wire, snapshot(data))
            self.assertEqual(3, read.schema)
            self.assertEqual(Index(data, snapshot(data)).impact({0}, 3, 4), read.impact({0}, 3, 4))
            restored = decode_index(wire)
            self.assertIs(restored['methods'][0][0], restored['invocations'][0][1])
            self.assertIs(restored['invocations'][0][1], restored['invocations'][-1][1])
            with patch('build_jvm_call_index.JSON_LIMIT', size - 1):
                with self.assertRaisesRegex(ValueError, 'Gateway limit'):
                    write_index(data, target)
            self.assertEqual(wire, json.loads(target.read_text()))

    def test_partial_source_visibility_retains_identical_impact_and_coverage(self):
        data = fixture()
        selected = snapshot(data)
        selected['manifest'].pop('src/test/ApiTest.java')
        selected['tree_frontier'] = ['unread']
        before, after = Index(data, selected), Index(encode_index(data), selected)
        self.assertEqual(before.impact({0}, 5, 20), after.impact({0}, 5, 20))
        self.assertFalse(after.coverage['all_artifact_methods_visible'])
        self.assertEqual([], after.impact({0}, 5, 20)['tests'])

    def test_bad_references_and_table_conflicts_are_rejected(self):
        good = encode_index(fixture())
        mutations = [
            lambda x: x.update(schema=True),
            lambda x: x.update(schema=2),
            lambda x: x.pop('symbols'),
            lambda x: x['symbol_owners'].append(x['symbol_owners'][0]),
            lambda x: x['symbol_signatures'].append(x['symbol_signatures'][0]),
            lambda x: x['symbol_signatures'].__setitem__(0, 'invalid'),
            lambda x: x['symbols'].append(x['symbols'][0]),
            lambda x: x['symbols'][0].__setitem__(0, True),
            lambda x: x['symbols'][0].__setitem__(1, -1),
            lambda x: x['methods'][0].__setitem__(0, len(x['symbols'])),
            lambda x: x['methods'][0].__setitem__(0, False),
            lambda x: x['invocations'][0].__setitem__(0, -1),
            lambda x: x['invocations'][0].__setitem__(1, True),
            lambda x: x['classes'][0].__setitem__(0, -1),
            lambda x: x['classes'][0].__setitem__(3, True),
            lambda x: x['classes'][0].__setitem__(4, [len(x['symbol_owners'])]),
        ]
        for number, mutate in enumerate(mutations):
            with self.subTest(number=number):
                data = deepcopy(good)
                mutate(data)
                with self.assertRaises(Unavailable):
                    Index(data, snapshot(fixture()))
                with self.assertRaises(ValueError):
                    encode_index(data)

    def test_decoded_symbol_expansion_and_counts_remain_bounded(self):
        data = encode_index(fixture('example/' + 'Long' * 80))
        with patch('v14.code_graph.jvm_index_wire.JSON_LIMIT', 128):
            with self.assertRaisesRegex(ValueError, 'expansion'):
                decode_index(data)
        for name in ('MAX_METHODS', 'MAX_INVOCATIONS', 'MAX_CLASSES', 'MAX_SYMBOLS'):
            with self.subTest(name=name), patch('v14.code_graph.jvm_index_wire.' + name, 0):
                with self.assertRaisesRegex(ValueError, 'bounds'):
                    decode_index(data)

    def test_writer_rejects_consumer_expansion_overflow_before_replacing_existing_artifact(self):
        original = fixture()
        oversized = fixture('example/' + 'LongOwner' * 100)
        oversized['methods'] = [[oversized['classes'][0][0] + f'.f{i}()V', 0, 1, 'a' * 64] for i in range(200)]
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            write_index(original, target)
            before = target.read_bytes()
            with patch('v14.code_graph.jvm_index_wire.JSON_LIMIT', 100000), patch('build_jvm_call_index.JSON_LIMIT', 100000):
                with self.assertRaisesRegex(ValueError, 'expansion'):
                    write_index(oversized, target)
            self.assertEqual(before, target.read_bytes())

    def test_empty_parent_and_legacy_schema_keep_their_meaning(self):
        data = fixture()
        data['classes'][0][3] = ''
        self.assertEqual(data, decode_index(encode_index(data)))
        legacy = dict(data, schema=1)
        self.assertEqual(legacy, decode_index(encode_index(legacy)))

    def test_compiler_artifact_reads_do_not_load_gateway_network_or_crypto_dependencies(self):
        root = Path(__file__).resolve().parents[2]
        program = (
            'import sys\n'
            f'sys.path.insert(0, {str(root / "gateway")!r})\n'
            'from v14.code_graph.jvm_impact import Index\n'
            'from v14.code_graph.jvm_reachability import inspect\n'
            'assert "requests" not in sys.modules\n'
            'assert "cryptography" not in sys.modules\n'
        )
        subprocess.run([sys.executable, '-I', '-S', '-c', program], check=True, capture_output=True)

    def test_network_failures_fall_back_but_interruption_propagates(self):
        evidence = CompilerEvidence(object())
        actions = [lambda: evidence.impact('scope', {'sha': 'a' * 40}, [], None, 1, 2),
                   lambda: evidence.hierarchy('scope', {'sha': 'a' * 40}, [], None, 1, 2),
                   lambda: evidence.diagnose('scope', {'sha': 'a' * 40}, '', 2)]
        for action in actions:
            with patch.object(evidence, 'load', side_effect=OSError('network unavailable')):
                self.assertEqual('LEXICAL_FALLBACK', action()['status'])
            with patch.object(evidence, 'load', side_effect=InterruptedError('cancelled')):
                with self.assertRaises(InterruptedError):
                    action()


if __name__ == '__main__':
    unittest.main()
