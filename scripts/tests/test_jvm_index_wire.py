"""Lossless compact artifacts, bounded decoding, and dependency-free host reads."""
from copy import deepcopy
from contextlib import redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from build_jvm_call_index import create, diagnostic_path, git_blob, main, write_bounded_json, write_index
from v14.code_graph.jvm_impact import CompilerEvidence, Index, Unavailable
from v14.code_graph.jvm_index_limits import MAX_SOURCE_FILES
from v14.code_graph.jvm_index_wire import IndexBoundsError, decode_index, encode_index
from v14.code_graph import jvm_index_wire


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
    def test_combined_source_bound_at_writer_and_gateway(self):
        # PR 4296 exceeded 16k only after adding generated Kotlin and Java.
        self.assertEqual(24_000, MAX_SOURCE_FILES)
        data = fixture()
        data['files'].extend([f'src/Source{i}.kt', 'c' * 40, 1] for i in range(2, MAX_SOURCE_FILES))
        packed = encode_index(data)
        self.assertEqual(MAX_SOURCE_FILES, len(Index(packed, snapshot(data)).visible_files))
        data['files'].append(['src/Overflow.kt', 'c' * 40, 1])
        with self.assertRaisesRegex(Unavailable, 'INVALID_INDEX_BOUNDS'):
            Index(encode_index(data), {'manifest': {}})

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'A.kt').write_bytes(b'')
            blob = git_blob(b'')
            tree = f'100644 blob {blob}\tA.kt\0'.encode()
            generated = {'build/B.kt': (b'', {}), 'build/C.java': (b'', {})}
            with patch('build_jvm_call_index.git', side_effect=[b'a' * 40, b'b' * 40, tree] * 2), \
                    patch('build_jvm_call_index.generated_sources', return_value=(generated, {})), \
                    patch('build_jvm_call_index.MAX_SOURCE_FILES', 2):
                with self.assertRaisesRegex(ValueError, '1 tracked .* 2 generated > 2'):
                    create(root, [], None)
                generated.pop('build/C.java')
                with self.assertRaisesRegex(ValueError, 'No compiler output directory'):
                    create(root, [], None)

    def test_generator_visibility_uses_one_manifest_pass_per_task_and_snapshot(self):
        class Manifest(dict):
            lookups = 0

            def get(self, key, default=None):
                self.lookups += 1
                return super().get(key, default)

        data = fixture()
        manifest = Manifest(snapshot(data)['manifest'])
        inputs = [row[:2] for row in data['files']]
        task = {'task': ':generateMain', 'task_type': 'demo.Generate',
                'input_coverage': 'TRACKED_TASK_INPUTS_AND_BUILD_DEFINITIONS', 'inputs': inputs}
        data['generation_tasks'] = [task, dict(task, task=':generateTest', inputs=inputs[1:])]
        for i in range(256):
            data['generated_origins'].append({'file': len(data['files']), 'task_index': i % 2})
            data['files'].append([f'build/generated/G{i}.java', 'b' * 40, 1])
        wire = encode_index(data)
        self.assertEqual(258, len(Index(wire, {'manifest': manifest}).visible_files))
        self.assertLessEqual(manifest.lookups, len(data['files']) + 3)
        del manifest[inputs[0][0]]
        visible = Index(wire, {'manifest': manifest}).visible_files
        self.assertEqual({1, *range(3, 258, 2)}, visible)
        # Missing earlier inputs cannot hide a later mismatched blob.
        manifest[inputs[1][0]]['sha'] = '0' * 40
        with self.assertRaisesRegex(Unavailable, 'GENERATOR_INPUT_BLOB_MISMATCH'):
            Index(wire, {'manifest': manifest})

    def test_large_index_preserves_fingerprints_and_room_for_runtime_lines(self):
        data = fixture()
        data['methods'][0][3] = bytes(range(32)).hex()
        legacy = encode_index(data)
        self.assertNotIn('method_fingerprint_encoding', legacy)
        self.assertEqual(data, decode_index(legacy))
        with patch.object(jvm_index_wire, 'LEGACY_MAX_METHODS', 1):
            packed = encode_index(data)
            self.assertEqual('base64', packed['method_fingerprint_encoding'])
            self.assertEqual(data, decode_index(json.loads(json.dumps(packed))))
            self.assertEqual(packed, encode_index(decode_index(packed)))
            self.assertEqual(data['methods'], Index(packed, snapshot(data)).methods)
            self.assertEqual(legacy['calls'], packed['calls'])
            self.assertEqual(legacy['invocations'], packed['invocations'])
        # Android run 52032560694, using its measured method count and
        # pre-coverage size, with 4 MiB reserved for observed lines.
        saving = len(legacy['methods'][0][3]) - len(packed['methods'][0][3])
        self.assertEqual(20, saving)
        self.assertLess(131045267 - 440921 * saving + 4 * 1024 * 1024 + 64, jvm_index_wire.JSON_LIMIT)

    def test_shared_calls_preserve_order_multiplicity_and_external_invocations(self):
        source = fixture(count=3)
        source['invocations'].insert(1, [1, 'example/Api.external()V', 184, 1])
        source['invocations'].append(list(source['invocations'][0]))
        source['calls'].append(list(source['calls'][0]))
        with patch.object(jvm_index_wire, 'SHARE_CALLS_AT', 2):
            packed = encode_index(source)
            self.assertEqual({'from_invocations': 4}, packed['calls'])
            self.assertEqual(source, decode_index(json.loads(json.dumps(packed))))
            self.assertEqual(packed, encode_index(decode_index(packed)))
            self.assertEqual(Index(source, snapshot(source)).incoming, Index(packed, snapshot(source)).incoming)
            for alternate in (source['calls'][:-1], source['calls'][::-1], [[True, 0, 1], *source['calls'][1:]]):
                with self.subTest(calls=alternate):
                    self.assertEqual(alternate, encode_index(dict(source, calls=alternate))['calls'])

    def test_shared_call_marker_rejects_unknown_counts_and_ambiguous_methods(self):
        source = fixture(count=3)
        packed = encode_index(source)
        for marker in ({}, {'extra': 1, 'from_invocations': 3}, {'from_invocations': True},
                       {'from_invocations': 2}, {'from_invocations': 4}):
            for read in (encode_index, decode_index):
                with self.subTest(marker=marker, read=read.__name__), self.assertRaises(ValueError):
                    read(dict(packed, calls=marker))
        for read in (encode_index, decode_index):
            with self.assertRaises(ValueError):
                read(dict(source, calls={'from_invocations': 3}))
        packed['calls'] = {'from_invocations': 3}
        packed['methods'][1][0] = packed['methods'][0][0]
        with self.assertRaises(ValueError):
            decode_index(packed)

    def test_large_index_rejects_bad_or_ambiguous_fingerprint_encodings(self):
        data = fixture()
        with patch.object(jvm_index_wire, 'LEGACY_MAX_METHODS', 1):
            packed = encode_index(data)
            data['methods'][0][3] = 'not a digest'
            with self.assertRaises(ValueError):
                encode_index(data)
        for invalid in ('A' * 44, 'A' * 42 + 'B=', '!' * 43 + '=', '', None):
            bad = deepcopy(packed)
            bad['methods'][0][3] = invalid
            for read in (decode_index, encode_index):
                with self.subTest(invalid=invalid, read=read.__name__), self.assertRaises(ValueError):
                    read(bad)
        packed['method_fingerprint_encoding'] = 'unknown'
        with self.assertRaises(ValueError):
            decode_index(packed)

    def test_recorded_pr_shape_fits_without_increasing_the_total_row_budget(self):
        # Counts from runs 49194773417 and 52068441873, plus the exact
        # combined ceiling. Do not manufacture compiler identities or evidence.
        for methods, invocations, classes in ((383969, 685497, 52163), (453356, 817408, 60986),
                                              (500000, 1050000, 100000)):
            with self.subTest(methods=methods, invocations=invocations):
                rows = dict(methods=[None] * methods, invocations=[None] * invocations, classes=[None] * classes)
                jvm_index_wire._table_bounds(rows, 'SOURCE_ROWS')
                rows.update(symbols=[], symbol_owners=[], symbol_signatures=[])
                jvm_index_wire._table_bounds(rows, 'COMPACT_TABLES')
        self.assertEqual(1550000, jvm_index_wire.MAX_SOURCE_ROWS)
        self.assertEqual(1550000, jvm_index_wire.MAX_SYMBOLS)
        for methods, invocations, limit in ((500001, 0, 500000), (500000, 1050001, 499999), (350001, 1200000, 350000)):
            with self.subTest(methods=methods), self.assertRaises(IndexBoundsError) as rejected:
                encode_index(dict(schema=2, methods=[None] * methods, invocations=[None] * invocations, classes=[]))
            self.assertEqual(['methods'], rejected.exception.failing_tables)
            self.assertEqual(limit, rejected.exception.tables['methods']['bound'])

    def test_compact_row_budget_survives_repacking_and_gateway_admission(self):
        data = fixture()
        with patch.object(jvm_index_wire, 'MAX_SOURCE_ROWS', 3), \
                patch('v14.code_graph.jvm_impact.LEGACY_MAX_METHODS', 1):
            packed = encode_index(data)
            self.assertEqual(packed, encode_index(decode_index(packed)))
            self.assertEqual(data['methods'], Index(packed, snapshot(data)).methods)
            with self.assertRaisesRegex(Unavailable, 'INVALID_INDEX_BOUNDS'):
                Index(data, snapshot(data))
            packed['invocations'] *= 2
            with self.assertRaises(IndexBoundsError) as rejected:
                decode_index(packed)
            self.assertEqual('COMPACT_TABLES', rejected.exception.phase)
            self.assertEqual(1, rejected.exception.tables['methods']['bound'])
            with self.assertRaisesRegex(Unavailable, 'INVALID_INDEX_WIRE'):
                Index(packed, snapshot(data))

    def test_each_table_bound_reports_its_exact_count_without_inspecting_rows(self):
        names = ('symbol_owners', 'symbol_signatures', 'symbols', 'methods', 'invocations', 'classes')
        limits = dict(MAX_CLASSES=1, MAX_PARENTS=0, MAX_SYMBOLS=1, MAX_METHODS=1, MAX_INVOCATIONS=1)
        for name in names:
            with self.subTest(table=name), patch.multiple(jvm_index_wire, **limits):
                data = dict(schema=3, **{key: [] for key in names})
                data[name] = [None, None]
                with self.assertRaises(IndexBoundsError) as rejected:
                    decode_index(data)
                error = rejected.exception
                self.assertEqual('COMPACT_TABLES', error.phase)
                self.assertEqual([name], error.failing_tables)
                self.assertEqual({'count': 2, 'bound': 1, 'status': 'EXCEEDED'}, error.tables[name])
                self.assertIn(f'{name} count=2 bound=1', str(error))
                self.assertTrue(str(error).startswith('Invalid compact JVM bounds'))

    def test_simultaneous_bounds_and_malformed_containers_have_bounded_metadata(self):
        names = ('symbol_owners', 'symbol_signatures', 'symbols', 'methods', 'invocations', 'classes')
        limits = dict(MAX_CLASSES=1, MAX_PARENTS=0, MAX_SYMBOLS=1, MAX_METHODS=1, MAX_INVOCATIONS=1)
        with patch.multiple(jvm_index_wire, **limits):
            with self.assertRaises(IndexBoundsError) as rejected:
                encode_index(dict(schema=3, **{key: [None, None] for key in names}))
        self.assertEqual(list(names), rejected.exception.failing_tables)
        self.assertTrue(all(row['count'] == 2 and row['bound'] == 1 for row in rejected.exception.tables.values()))
        self.assertLess(len(str(rejected.exception)), 512)
        for value in (None, True, {}, 'private-symbol-do-not-log' * 10000):
            with self.subTest(kind=type(value).__name__):
                data = dict(schema=3, **{key: [] for key in names})
                data['symbols'] = value
                with self.assertRaises(IndexBoundsError) as malformed:
                    decode_index(data)
                self.assertEqual(['symbols'], malformed.exception.failing_tables)
                self.assertIsNone(malformed.exception.tables['symbols']['count'])
                self.assertEqual('NOT_LIST', malformed.exception.tables['symbols']['status'])
                self.assertNotIn('private-symbol', str(malformed.exception))

    def test_source_row_preflight_precedes_symbol_map_allocation(self):
        for table, maximum in (('methods', 'MAX_METHODS'), ('invocations', 'MAX_INVOCATIONS'), ('classes', 'MAX_CLASSES')):
            with self.subTest(table=table), patch.object(jvm_index_wire, maximum, 0), \
                    patch.object(jvm_index_wire, 'method_key', side_effect=AssertionError('No symbol expansion is admitted')) as parse:
                data = fixture()
                with self.assertRaises(IndexBoundsError) as rejected:
                    encode_index(data)
                self.assertEqual('SOURCE_ROWS', rejected.exception.phase)
                self.assertEqual(len(data[table]), rejected.exception.tables[table]['count'])
                self.assertIn(table, rejected.exception.failing_tables)
                for derived in ('symbol_owners', 'symbol_signatures', 'symbols'):
                    self.assertIsNone(rejected.exception.tables[derived]['count'])
                    self.assertEqual('NOT_BUILT', rejected.exception.tables[derived]['status'])
                parse.assert_not_called()

    def test_bound_report_preserves_complete_index_and_replaces_revision_identity(self):
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            data = fixture()
            write_index(data, target)
            before = target.read_bytes()
            for revision, run_id, attempt in (('a', '1234', '2'), ('d', '5678', '3')):
                current = dict(data, commit_sha=revision * 40, analyzed_sha=revision * 40, run_id=run_id, run_attempt=attempt)
                with patch.object(jvm_index_wire, 'MAX_METHODS', 1), self.assertRaises(IndexBoundsError):
                    write_index(current, target)
                raw = diagnostic_path(target).read_bytes()
                report = json.loads(raw)
                self.assertEqual('REJECTED', report['status'])
                self.assertEqual('BOUND', report['binding_status'])
                self.assertEqual({key: current[key] for key in ('commit_sha', 'analyzed_sha', 'tree_sha', 'run_id', 'run_attempt')}, report['identity'])
                self.assertEqual(['methods'], report['failing_tables'])
                self.assertEqual({'count': 2, 'bound': 1, 'status': 'EXCEEDED'}, report['tables']['methods'])
                self.assertLessEqual(len(raw), 4096)
                self.assertNotIn(b'example/Api', raw)
                self.assertNotIn(b'src/main', raw)
                self.assertEqual(before, target.read_bytes())
                self.assertEqual({target, diagnostic_path(target)}, set(target.parent.iterdir()))
            write_index(data, target)
            self.assertFalse(diagnostic_path(target).exists())
            self.assertEqual(before, target.read_bytes())

    def test_report_omits_unvalidated_source_and_run_fields(self):
        data = fixture()
        data.update(commit_sha='private-value' * 10000, analyzed_sha=True, tree_sha='../tree', run_id='1234\nsecret', run_attempt=2)
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            with patch.object(jvm_index_wire, 'MAX_METHODS', 1), self.assertRaises(IndexBoundsError):
                write_index(data, target)
            raw = diagnostic_path(target).read_bytes()
            report = json.loads(raw)
            self.assertEqual('INCOMPLETE', report['binding_status'])
            self.assertTrue(all(value is None for value in report['identity'].values()))
            self.assertNotIn(b'private-value', raw)
            self.assertNotIn(b'secret', raw)
            self.assertLessEqual(len(raw), 4096)
            self.assertFalse(target.exists())

    def test_new_extraction_failure_removes_stale_report_without_emitting_success(self):
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            write_index(fixture(), target)
            before = target.read_bytes()
            diagnostic_path(target).write_text('previous-run')
            environment = Path(temporary) / 'github-output'
            environment.write_text('previous-output\n')
            args = ['build_jvm_call_index.py', '--classes', temporary, '--asm', str(Path(temporary) / 'asm.jar'), '--output', str(target)]
            stream = io.StringIO()
            with patch.object(sys, 'argv', args), patch.dict(os.environ, GITHUB_OUTPUT=str(environment)), \
                    patch('build_jvm_call_index.create', side_effect=ValueError('extraction failed')), redirect_stdout(stream):
                with self.assertRaisesRegex(ValueError, 'extraction failed'):
                    main()
            self.assertFalse(diagnostic_path(target).exists())
            self.assertEqual(before, target.read_bytes())
            self.assertEqual('', stream.getvalue())
            self.assertEqual('previous-output\n', environment.read_text())

    def test_diagnostic_io_failure_keeps_original_rejection_and_cannot_publish_success(self):
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            write_index(fixture(), target)
            before = target.read_bytes()
            environment = Path(temporary) / 'github-output'
            environment.write_text('previous-output\n')
            args = ['build_jvm_call_index.py', '--classes', temporary, '--asm', str(Path(temporary) / 'asm.jar'), '--output', str(target)]
            stdout, stderr = io.StringIO(), io.StringIO()
            with patch.object(sys, 'argv', args), patch.dict(os.environ, GITHUB_OUTPUT=str(environment)), \
                    patch('build_jvm_call_index.create', return_value=fixture()), patch.object(jvm_index_wire, 'MAX_METHODS', 1), \
                    patch('build_jvm_call_index.write_bounds_diagnostic', side_effect=OSError('private disk path')), \
                    redirect_stdout(stdout), redirect_stderr(stderr):
                with self.assertRaisesRegex(IndexBoundsError, 'methods count=2 bound=1'):
                    main()
            self.assertEqual(before, target.read_bytes())
            self.assertFalse(diagnostic_path(target).exists())
            self.assertEqual('', stdout.getvalue())
            self.assertEqual('Could not retain JVM index bounds diagnostic.\n', stderr.getvalue())
            self.assertEqual('previous-output\n', environment.read_text())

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

    def test_serialization_enforces_exact_escaped_byte_limit(self):
        data = {'name': 'caf\u00e9 \U0001f600', 'lines': [1, 2]}
        expected = json.dumps(data, separators=(',', ':')).encode('utf-8')
        for limit in (len(expected) - 1, len(expected), len(expected) + 1):
            with self.subTest(limit=limit), patch('build_jvm_call_index.JSON_LIMIT', limit):
                stream = io.BytesIO()
                if limit < len(expected):
                    with self.assertRaisesRegex(ValueError, 'Gateway limit'):
                        write_bounded_json(data, stream)
                    self.assertLessEqual(len(stream.getvalue()), limit)
                else:
                    self.assertEqual(len(expected), write_bounded_json(data, stream))
                    self.assertEqual(expected, stream.getvalue())

    def test_serialization_stops_before_more_work_and_keeps_previous_index(self):
        with tempfile.TemporaryDirectory() as temporary:
            target = Path(temporary) / 'jvm-call-index.json'
            write_index(fixture(), target)
            before = target.read_bytes()

            def chunks(*args, **kwargs):
                yield '1234'
                yield '56789'
                raise AssertionError('must not serialize after exceeding limit')

            with patch('build_jvm_call_index.JSON_LIMIT', 8), patch.object(json.JSONEncoder, 'iterencode', chunks):
                with self.assertRaisesRegex(ValueError, 'Gateway limit'):
                    write_index(fixture(), target)
            self.assertEqual(before, target.read_bytes())
            self.assertEqual({target}, set(target.parent.iterdir()))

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
