import hashlib
import io
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from v14 import build_reports, engineering_validation, workspace_outputs


class ReportTests(TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.file = self.root / 'result.xml'

    def capture(self, raw):
        self.file.write_bytes(raw)
        coverage = [dict(report_path=self.file.name, case_id='Example.check')]
        return engineering_validation.capture_behavior_reports(coverage, self.root)[self.file.name]

    def test_chunked_capture_hashes_the_original_bytes_and_retains_only_requested_cases(self):
        raw = ('<testsuites><testsuite><testcase name="other"/><testcase classname="Example" name="check">'
               '<system-out>🦉 &amp; text</system-out></testcase></testsuite></testsuites>').encode()
        with patch.object(build_reports, 'BLOCK_BYTES', 1):
            self.assertEqual(dict(cases={'Example.check': 'PASSED'}, sha256=hashlib.sha256(raw).hexdigest()),
                             self.capture(raw))

    def test_duplicate_and_skipped_cases_never_override_failures(self):
        case = b'<testcase classname="Example" name="check">'
        for contents, expected in ((b'<skipped/>', 'SKIPPED'), (b'<error/><skipped/>', 'FAILED'),
                                   (b'<skipped/><failure/>', 'FAILED'),
                                   (b'<failure/></testcase>' + case, 'UNAVAILABLE')):
            raw = b'<testsuite>' + case + contents + b'</testcase></testsuite>'
            self.assertEqual({'Example.check': expected}, self.capture(raw)['cases'])

    def test_incomplete_or_ambiguous_documents_discard_all_evidence(self):
        case = '<testcase classname="Example" name="check"/>'
        body = '<testsuite>' + case + '</testsuite>'
        for xml in (body + '<', body[:-1], '<wrong>' + case + '</wrong>',
                    '<testsuite><system-out>' + case + '</system-out></testsuite>',
                    '<testsuite><testcase name="x">' + case + '</testcase></testsuite>',
                    body.replace('/>', '><x:failure xmlns:x="urn:x"/></testcase>'),
                    '<!DOCTYPE testsuite [<!ENTITY text "ok">]>' + body,
                    '<?xml version="1.0" encoding="unsupported"?>' + body):
            for encoding in ('utf-8', 'utf-16'):
                with self.subTest(xml=xml, encoding=encoding):
                    self.assertEqual(dict(cases={}, sha256=None), self.capture(xml.encode(encoding)))

    def test_depth_element_attribute_and_byte_limits_include_the_last_chunk(self):
        raw = b'<testsuite><testcase classname="Example" name="check"/></testsuite>'
        for field, value in [('MAX_DEPTH', 1), ('MAX_ELEMENTS', 1), ('MAX_ATTRIBUTES', 1), ('MAX_ATTRIBUTE_BYTES', 5)]:
            with patch.object(build_reports, field, value):
                self.assertEqual(dict(cases={}, sha256=None), self.capture(raw))
        with patch.object(build_reports, 'ACCEPTANCE_BYTES', len(raw)):
            self.assertEqual({'Example.check': 'PASSED'}, self.capture(raw)['cases'])
            with self.assertRaises(ValueError):
                build_reports.snapshot(io.BytesIO(raw + b' '), (), lambda: None)

    def test_cancellation_and_deadlines_are_not_missing_report_results(self):
        for error in (InterruptedError, TimeoutError):
            with patch.object(engineering_validation, 'check_cancellation', side_effect=error):
                with self.assertRaises(error):
                    self.capture(b'<testsuite/>')
            with self.assertRaises(error):
                workspace_outputs.capture(self.root, ['*.xml'], {}, lambda parts: b''.join(parts),
                                          check=lambda: (_ for _ in ()).throw(error()))

    def test_lint_and_junit_summaries_span_store_parts_without_forwarding_messages(self):
        self.file.write_bytes(b'<testsuite><testcase name="a"/><testcase name="b"><failure>internal</failure>'
                              b'</testcase><testcase name="c"><skipped/></testcase></testsuite>')
        (self.root / 'lint-results-debug.xml').write_bytes(
            b'<issues><issue severity="Fatal"/><issue severity="Warning"/><issue severity="Information"/></issues>')
        with patch.object(workspace_outputs, 'PART_BYTES', 7):
            items = workspace_outputs.capture(self.root, ['*.xml'], {}, lambda parts: len(b''.join(parts)))
        lint, junit = items
        self.assertEqual(dict(errors=1, warnings=1, other=1), lint['report_summary']['counts'])
        self.assertEqual(dict(passed=1, failed=1, skipped=1), junit['report_summary']['counts'])
        self.assertNotIn('internal', str(items))
        for item in items:
            raw = (self.root / item['path']).read_bytes()
            self.assertEqual(len(raw), sum(item['parts']))
            self.assertEqual(hashlib.sha256(raw).hexdigest(), item['sha256'])

    def test_bad_or_large_summaries_keep_artifact_without_partial_counts(self):
        self.file.write_bytes(b'<testsuite><testcase name="a"/>')
        for budget, state in ((1024, 'UNAVAILABLE'), (16, 'SIZE_LIMIT')):
            with patch.object(build_reports, 'SUMMARY_BYTES', budget):
                item, = workspace_outputs.capture(self.root, ['*.xml'], {}, lambda parts: len(b''.join(parts)))
                self.assertEqual('RETAINED', item['state'])
                self.assertEqual(dict(kind='junit', state=state), item['report_summary'])
