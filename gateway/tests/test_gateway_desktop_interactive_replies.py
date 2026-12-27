"""End-to-end desktop dispatch, retained replies and adverse content."""
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.interactive_reply import annotate, parse, project, target, turns_for


CASES = json.loads((Path(__file__).resolve().parents[1] / 'desktop/native/tests/demo-fixtures.json').read_text(encoding='utf-8'))


def block(spec):
    return 'Try it.\n```nexus-ui\n' + json.dumps(spec) + '\n```\nAfter'


def pair(index=0, revision=0, turn='request'):
    sample = CASES[index]
    return [{'turn_id': turn, 'role': 'user', 'status': 'sent', 'content': sample['edit' if revision else 'prompt']},
            {'turn_id': turn, 'role': 'assistant', 'status': 'completed', 'content': block(sample['v'][revision])}]


class InteractiveReplies(unittest.TestCase):
    def test_revisions_and_ordinary_chat(self):
        for i in range(3):
            messages = pair(i) + pair(i, 1, 'revision')
            with self.subTest(i=i):
                projected = annotate(messages)
                self.assertEqual(0, projected[1]['ui_demo']['parent'])
                self.assertEqual(1, projected[3]['ui_demo']['parent'])
                self.assertEqual(2, projected[3]['ui_demo']['number'])
                plain = turns_for(messages, 'How do switches work?')
                self.assertEqual('user', plain[0]['role'])
                self.assertNotIn('nexus-ui', str(plain))
                for request, expected in [('Revise design 1: add controls', 1), ('Make it purple', 3)]:
                    model = turns_for(messages, request)
                    self.assertEqual('system', model[0]['role'])
                    self.assertEqual([messages[expected]['content']],
                                     [m['content'] for m in model if m['role'] == 'assistant' and 'nexus-ui' in m['content']])

    def test_carry_requires_an_explicit_revision_and_does_not_enter_model_payload(self):
        for prompt in ('Keep my current choices', 'Make it purple and keep my current choices',
                       'Revise design 1: retain my selections', 'Reuse the previous settings', 'Carry over existing values'):
            rows = pair() + pair(0, 1, 'revision')
            rows[2]['content'] = prompt
            results = annotate(rows)
            self.assertEqual(1, results[3]['ui_demo']['parent'])
            self.assertTrue(results[3]['ui_demo']['carry_choices'])
            turns = turns_for(rows[:2], prompt)
            self.assertIn('locally', turns[0]['content'])
            self.assertNotIn('carry_choices', str(turns))
        for prompt in ("Make it purple, don't keep my current choices", 'Make it purple', 'Keep the menu'):
            rows = pair() + pair(0, 1, 'revision')
            rows[2]['content'] = prompt
            rows[3]['ui_demo'] = {'carry_choices': True}
            self.assertNotIn('carry_choices', annotate(rows)[3]['ui_demo'])
        self.assertIsNone(target('Keep my current choices', 0))

    def test_route_design_requests_only(self):
        for prompt in ('Crie um menu', 'Diseña un menú', 'Montre une fenêtre modale', 'I want a button',
                       'An interactive mock-up of a dashboard', 'Clickable settings screen'):
            self.assertEqual(0, target(prompt, 0), prompt)
        for prompt in ('Add a switch', 'Make it darker', 'Move the menu left', 'Show all formats as tabs'):
            self.assertEqual(2, target(prompt, 2), prompt)
        for prompt in ('Switch', 'Design a restaurant menu', 'Make a physical switch', 'Show me the official website',
                       'Show me a menu in React', 'Show me HTML for a website', 'Create a website without a preview',
                       'What are some good ideas to design a form?', 'Switch to light mode', 'Make the third one blue'):
            self.assertIsNone(target(prompt, 2), prompt)

    def test_cannot_activate_untrusted_blocks(self):
        for status in ('queued', 'partial', 'cancelled', 'interrupted', 'failed', 'waiting_for_client_tool'):
            rows = pair()
            rows[1].update(status=status, ui_demo={'line': 1, 'number': 1})
            self.assertNotIn('ui_demo', annotate(rows)[1])
        for changes in ({'turn_id': 'other'}, {'role': 'tool'}, {'role': 'user'}, {'turn_id': 'test:history:1'}):
            rows = pair()
            rows[1].update(changes)
            self.assertNotIn('ui_demo', annotate(rows)[1])
        for prompt in ('Explain when to use a switch', 'Design a menu, code only', 'Implement a settings popup',
                       'Turn off the switch', 'Make an image of a website', 'Compare browsers', 'Revise design 12'):
            self.assertIsNone(target(prompt, 1), prompt)
        rows = pair()
        rows[1]['content'] = '````md\n' + rows[1]['content'] + '\n````'
        self.assertNotIn('ui_demo', annotate(rows)[1])

    def test_stream_inert_until_a_single_complete_fence(self):
        rows = pair()
        answer = rows[1]['content']
        for end in range(answer.index('{'), answer.index('\nAfter')):
            self.assertEqual('Try it.\nPreparing preview…', project(answer[:end]))
        self.assertEqual('Try it.\nPreparing preview…\nAfter', project(answer))
        for broken in (answer[:100], answer + '\n' + answer, answer.replace('```\nAfter', '``\nAfter')):
            rows[1]['content'] = broken
            self.assertEqual(0, annotate(rows)[1]['ui_demo']['number'])
        self.assertEqual('```json\n"nexus-ui"\n```', project('```json\n"nexus-ui"\n```'))

    def test_closed_graph(self):
        spec = CASES[0]['v'][0]
        valid = json.dumps(spec)
        self.assertEqual(spec, parse(valid))
        for bad in (valid.replace('{', '{"type":"nexus-ui",', 1), valid.replace('true', '1'), valid.replace('68', '101'),
                    valid.replace('"intensity"', '"bad-id"'), valid.replace('"level": "intensity"', '"level": "quiet"'),
                    '[' * 2000, ' ' * 17000 + valid, '{}', 'null', '{"name":"\ud800"}'):
            self.assertIsNone(parse(bad))
        for bad in (dict(spec, version=True), dict(spec, action='open'), dict(spec, dialogs=[]),
                    dict(spec, elements=spec['elements'] * 2), dict(spec, elements=[{'id': 'x', 'type': 'divider'}]),
                    dict(spec, elements=spec['elements'] + [{'type': 'field', 'id': 'a', 'label': 'Password', 'initial': ''}])):
            self.assertIsNone(parse(json.dumps(bad)))
        advanced = dict(spec, elements=spec['elements'] + [
            {'type': 'section', 'id': 's', 'heading': 'Title', 'body': 'Body'}, {'type': 'divider', 'id': 'd'},
            {'type': 'checkbox', 'id': 'checked', 'label': 'Include', 'initial': False},
            {'type': 'sheet', 'id': 'sheet', 'label': 'Try', 'dialog': 'save_box'},
            {'type': 'field', 'id': 'example', 'label': 'Sample', 'initial': ''}])
        self.assertEqual(advanced, parse(json.dumps(advanced)))
