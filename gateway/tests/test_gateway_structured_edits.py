"""Production declaration navigation and multi-file proposal regressions."""
import copy
import json
from types import SimpleNamespace
import unittest

from v14.engineering_backend import blob_sha, prepare_changes
from v14.engineering_syntax import apply, declarations, inspect
from v14.engineering_workspace import act, record_model_exposure


class StructuredEditTests(unittest.TestCase):
    def job(self, sources):
        return {'data': {'head_sha': 'a' * 40, 'plan': {},
            'tree': {path: {'sha': blob_sha(text), 'mode': '100644'} for path, text in sources.items()},
            'files': {path: {'sha': blob_sha(text), 'content': text, 'preview_characters': 0}
                      for path, text in sources.items()}}}

    def edit(self, path, source, name, replacement):
        symbol = next(row for row in declarations(path, source) if row['name'] == name)
        return {'symbol_id': symbol['symbol_id'], 'expected_sha256': symbol['expected_sha256'],
                'replacement': replacement}

    def expose(self, job, path):
        data = job['data']
        receipt = act(SimpleNamespace(), job, {'action': 'read', 'path': path,
                                               'head_sha': data['head_sha'], 'line_count': 200})
        record_model_exposure(data, {'messages': [{'content': json.dumps({'evidence': {
            'head_sha': data['head_sha'], 'workspace_receipts': [receipt]}})}]})

    def test_navigation_never_grants_source_exposure(self):
        source = 'def answer():\n    return 1\n'
        job = self.job({'a.py': source})
        data = job['data']
        receipt = act(SimpleNamespace(), job, {'action': 'syntax_symbols', 'path': 'a.py', 'head_sha': data['head_sha']})
        self.assertEqual('answer', receipt['symbols'][0]['name'])
        self.assertFalse(receipt['source_inspected'])
        proposal = {'changes': [{'path': 'a.py', 'expected_blob_sha': blob_sha(source),
            'symbol_edits': [self.edit('a.py', source, 'answer', 'def answer():\n    return 2\n')]}]}
        with self.assertRaisesRegex(ValueError, 'Read the complete declaration'):
            prepare_changes(proposal, data['files'], data['tree'], head_sha=data['head_sha'])
        self.expose(job, 'a.py')
        changes = prepare_changes(proposal, data['files'], data['tree'], head_sha=data['head_sha'])
        self.assertEqual('def answer():\n    return 2\n', changes[0]['content'])
        self.assertEqual(source, data['files']['a.py']['content'])

    def test_nested_decorated_unicode_and_crlf_edits_preserve_unselected_bytes(self):
        for newline in ('\n', '\r\n'):
            for name in ('item', 'café', '数据'):
                source = newline.join(['# untouched café', 'class Box:', '    @staticmethod',
                    f'    def {name}():', '        return 1', '', '# trailing untouched', ''])
                replacement = newline.join(['    @staticmethod', f'    def {name}():', '        return 2', ''])
                patch = self.edit('box.py', source, 'Box.' + name, replacement)
                result, cost = apply('box.py', source, [patch], [(0, len(source))])
                self.assertEqual(source.replace('return 1', 'return 2'), result)
                self.assertGreater(cost, len(replacement.encode()))

    def test_duplicate_names_have_scope_and_position_bound_identities(self):
        source = 'def item():\n    return 1\ndef item():\n    return 2\n'
        rows = declarations('a.py', source)
        self.assertEqual(2, len({row['symbol_id'] for row in rows}))
        row = rows[1]
        result, _ = apply('a.py', source, [{'symbol_id': row['symbol_id'],
            'expected_sha256': row['expected_sha256'], 'replacement': 'def item():\n    return 3\n'}], [(0, len(source))])
        self.assertEqual(source.replace('return 2', 'return 3'), result)

    def test_pinned_identity_rejects_changed_file_path_digest_and_head(self):
        source = 'def item():\n    return 1\n'
        edit = self.edit('a.py', source, 'item', 'def item():\n    return 2\n')
        for path, text, change in [('b.py', source, edit), ('a.py', source + '\n', edit),
                                   ('a.py', source, dict(edit, expected_sha256='0' * 64))]:
            with self.assertRaisesRegex(ValueError, 'SYNTAX_SYMBOL_CONFLICT'):
                apply(path, text, [change], [(0, len(text))])
        job = self.job({'a.py': source})
        self.expose(job, 'a.py')
        proposal = {'changes': [{'path': 'a.py', 'expected_blob_sha': blob_sha(source), 'symbol_edits': [edit]}]}
        with self.assertRaisesRegex(ValueError, 'Read the complete declaration'):
            prepare_changes(proposal, job['data']['files'], job['data']['tree'], head_sha='b' * 40)

    def test_invalid_result_overlapping_declarations_and_mixed_contract_rejected(self):
        source = 'class Box:\n    def item(self):\n        return 1\n'
        outer = self.edit('a.py', source, 'Box', 'class Box:\n    pass\n')
        inner = self.edit('a.py', source, 'Box.item', '    def item(self):\n        return 2\n')
        for edits in ([outer, inner], [inner, inner]):
            with self.assertRaisesRegex(ValueError, 'overlap'):
                apply('a.py', source, edits, [(0, len(source))])
        with self.assertRaisesRegex(ValueError, 'SYNTAX_SOURCE_INVALID'):
            apply('a.py', source, [dict(inner, replacement='    def item(:\n')], [(0, len(source))])
        job = self.job({'a.py': source})
        self.expose(job, 'a.py')
        with self.assertRaisesRegex(ValueError, 'exactly one'):
            prepare_changes({'changes': [{'path': 'a.py', 'expected_blob_sha': blob_sha(source),
                'symbol_edits': [outer], 'content': source}]}, job['data']['files'], job['data']['tree'], head_sha='a' * 40)

    def test_multifile_refactor_is_one_normalized_proposal_or_no_proposal(self):
        sources = {'a.py': 'def old():\n    return 1\n',
                   'b.py': 'def caller():\n    from a import old\n    return old()\n'}
        job = self.job(sources)
        for path in sources:
            self.expose(job, path)
        proposal = {'changes': [{'path': path, 'expected_blob_sha': blob_sha(source),
            'symbol_edits': [self.edit(path, source, 'old' if path == 'a.py' else 'caller', source.replace('old', 'new'))]}
            for path, source in sources.items()]}
        before = copy.deepcopy(job)
        changes = prepare_changes(proposal, job['data']['files'], job['data']['tree'], head_sha='a' * 40)
        self.assertEqual(2, len(changes))
        self.assertTrue(all('old' not in change['content'] for change in changes))
        proposal['changes'][1]['symbol_edits'][0]['replacement'] = 'def invalid(:'
        with self.assertRaisesRegex(ValueError, 'SYNTAX_SOURCE_INVALID'):
            prepare_changes(proposal, job['data']['files'], job['data']['tree'], head_sha='a' * 40)
        self.assertEqual(before, job)

    def test_java_kotlin_javascript_typescript_declarations_parse_before_and_after(self):
        fixtures = {
            'A.java': 'class A { int value() { return 1; } int other() { return 3; } }',
            'a.kt': 'class A {\n fun value(): Int = 1\n fun other(): Int = 3\n}\n',
            'a.js': 'function value() { return 1; }\nfunction other() { return 3; }',
            'a.ts': 'function value(): number { return 1; }\nfunction other(): number { return 3; }',
            'a.tsx': 'function value() { return <p>1</p>; }\nfunction other() { return <p>3</p>; }',
        }
        for path, source in fixtures.items():
            with self.subTest(path=path):
                row = next(row for row in declarations(path, source) if row['name'].endswith('value'))
                fragment = source.encode()[row['start_byte']:row['end_byte']].decode()
                edit = {'symbol_id': row['symbol_id'], 'expected_sha256': row['expected_sha256'],
                        'replacement': fragment.replace('1', '2')}
                result, _ = apply(path, source, [edit], [(0, len(source))])
                self.assertEqual(source.replace('1', '2'), result)
                with self.assertRaisesRegex(ValueError, 'SYNTAX_SOURCE_INVALID'):
                    apply(path, source, [dict(edit, replacement='function {')], [(0, len(source))])

    def test_navigation_pages_and_rejects_stale_cursor_without_source_disclosure(self):
        source = ''.join(f'def f{i}():\n    return {i}\n' for i in range(95))
        first = inspect('a.py', source, 'a' * 40)
        second = inspect('a.py', source, 'a' * 40, cursor=first['next_cursor'])
        third = inspect('a.py', source, 'a' * 40, cursor=second['next_cursor'])
        self.assertEqual(95, sum(len(page['symbols']) for page in (first, second, third)))
        self.assertIsNone(third['next_cursor'])
        self.assertNotIn('return 0', json.dumps(first))
        for path, text, head in [('b.py', source, 'a' * 40), ('a.py', source + '\n', 'a' * 40), ('a.py', source, 'b' * 40)]:
            with self.assertRaisesRegex(ValueError, 'another source'):
                inspect(path, text, head, cursor=first['next_cursor'])

    def test_invalid_unsupported_and_oversized_source_fail_closed(self):
        for path, source, reason in [('a.py', 'def broken(', 'SYNTAX_SOURCE_INVALID'),
                                     ('a.txt', 'text', 'SYNTAX_LANGUAGE_UNSUPPORTED'),
                                     ('a.py', '#' * (512 * 1024 + 1), 'SYNTAX_SOURCE_SIZE_LIMIT')]:
            with self.assertRaisesRegex(ValueError, reason):
                declarations(path, source)


if __name__ == '__main__':
    unittest.main()
