import base64
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock

from export_workspace_output import export
from v14.engineering_artifacts import CHUNK, EngineeringArtifacts
from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import ExecutionBindingError, canonical

import test_gateway_selected_execution as fixture


class ArtifactPagingTests(TestCase):
    setUp = fixture.SelectedExecutionTests.setUp
    tearDown = fixture.SelectedExecutionTests.tearDown
    runtime_for = fixture.SelectedExecutionTests.runtime_for
    service_for = fixture.SelectedExecutionTests.service_for

    def test_small_producer_writes_reconstruct_across_every_page_boundary(self):
        raw = b'variable stream writes\x00' * 9000
        pieces = (raw[start:start + 117] for start in range(0, len(raw), 117))
        reference = self.service.artifacts.put(self.job, pieces, purpose='stream')
        self.assertEqual(CHUNK, reference['chunk_size'])
        reopened = EngineeringArtifacts(self.store)
        self.assertEqual(raw, reopened.read_bytes(self.job, reference))
        for offset in (CHUNK - 11, CHUNK, CHUNK + 7, len(raw) - 2, len(raw)):
            page = reopened.page(self.job, reference['result_ref'], offset, 31, expected_sha256=reference['sha256'])
            self.assertEqual(raw[offset:offset + 31], base64.b64decode(page['content_base64']))

    def test_interrupted_pr_inventory_resumes_only_revalidated_private_pages(self):
        from v14.pull_file_inventory import collect
        job = self.job
        head, base = 'a' * 40, 'b' * 40
        job['data'].update(head_sha=head, actor_id=7, permission_scope='principal-and-repository')
        failures = {6}
        pages = []
        def api(path, job=None):
            if '/files?' not in path:
                return {'head': {'sha': head}, 'base': {'sha': base, 'ref': job['request']['base']},
                        'state': 'open', 'changed_files': 650}
            page = int(path.rsplit('=', 1)[1])
            pages.append(page)
            if page in failures:
                raise InterruptedError('process stopped')
            return [{'filename': f'f{i}'} for i in range((page - 1) * 100, min(page * 100, 650))]
        backend = Mock()
        backend.root.return_value = '/repos/owner/repo'
        backend.api.side_effect = api
        with self.assertRaises(InterruptedError):
            collect(backend, job, 1, base, head, artifacts=self.service.artifacts)
        pages.clear()
        failures.clear()
        restored = EngineeringArtifacts(self.store)
        paths, coverage = collect(backend, job, 1, base, head, artifacts=restored)
        self.assertEqual([1, 6, 7], pages)
        self.assertEqual((650, 4, True), (len(paths), coverage['retained_pages_read'], coverage['complete']))
        pages.clear()
        job['data']['permission_revision'] = 'new'
        collect(backend, job, 1, base, head, artifacts=restored)
        self.assertEqual(list(range(1, 8)), pages)

    def test_resume_after_each_file_page_is_bound_to_the_fresh_first_page_and_principal(self):
        from v14.pull_file_inventory import collect
        job = self.job
        base, head = 'b' * 40, 'a' * 40
        job['data'].update(head_sha=head, actor_id=72, permission_scope='read')
        stopped, pages, changed = {4}, [], False
        def api(path, job):
            if '/files?' not in path:
                return dict(head=dict(sha=head), base=dict(sha=base, ref=job['request']['base']),
                            state='open', changed_files=2305)
            page = int(path.rsplit('=', 1)[1])
            pages.append(page)
            if page in stopped:
                raise InterruptedError('fixture interruption')
            rows = [dict(filename=f'src/f{i}.py', patch='untrusted bulk patch', contents_url='private-token')
                    for i in range((page - 1) * 100, min(page * 100, 2305))]
            if page == 1 and changed:
                rows[0]['filename'] = 'src/moved.py'
            if page == 3:
                rows[9].update(status='renamed', previous_filename='src/original.py')
            return rows
        backend = Mock()
        backend.root.return_value = '/repos/owner/repo'
        backend.api.side_effect = api
        def scan():
            return collect(backend, job, 9, base, head, artifacts=EngineeringArtifacts(self.store))
        with self.assertRaises(InterruptedError):
            scan()
        self.assertEqual([1, 2, 3, 4], pages)
        pages.clear()
        stopped.clear()
        paths, receipt = scan()
        self.assertEqual([1] + list(range(4, 25)), pages)
        self.assertEqual((2305, 2, True, None), (len(paths), receipt['retained_pages_read'], receipt['complete'], receipt['next_page']))
        self.assertEqual('src/original.py', receipt['renamed']['src/f209.py'])
        self.assertNotIn('private-token', json.dumps(receipt))
        pages.clear()
        self.assertEqual(receipt['inventory_sha256'], scan()[1]['inventory_sha256'])
        self.assertEqual([1], pages)
        changed = True
        pages.clear()
        _, fresh = scan()
        self.assertEqual(list(range(1, 25)), pages)
        self.assertNotEqual(receipt['inventory_sha256'], fresh['inventory_sha256'])
        pages.clear()
        job['data']['actor_id'] += 1
        _, other = scan()
        self.assertEqual(list(range(1, 25)), pages)
        self.assertNotEqual(fresh['page_scope_sha256'], other['page_scope_sha256'])

    def test_forged_file_cursor_is_not_followed(self):
        from v14.pull_file_inventory import collect
        job = self.job
        base, head = 'b' * 40, 'a' * 40
        job['data'].update(head_sha=head, actor_id=7, permission_scope='read')
        backend = Mock()
        backend.root.return_value = '/repos/owner/repo'
        backend.api.side_effect = [dict(head=dict(sha=head), base=dict(sha=base, ref=job['request']['base']),
                                        state='open', changed_files=650),
                                   [dict(filename=f'source/{i}') for i in range(100)]]
        artifacts = Mock()
        artifacts.pinned_json.return_value = dict(next_page=900, rows=[])
        with self.assertRaisesRegex(ValueError, 'Invalid retained PR file continuation'):
            collect(backend, job, 1, base, head, artifacts=artifacts)
        self.assertEqual(2, backend.api.call_count)
        artifacts.put_json.assert_not_called()

    def test_digest_bound_resume_rejects_other_artifact_and_other_principal(self):
        reference = self.service.artifacts.put(self.job, [b'retained'], purpose='resume')
        with self.assertRaises(ExecutionBindingError) as changed:
            self.service.artifacts.page(self.job, reference['result_ref'], expected_sha256='0' * 64)
        self.assertEqual('EXECUTION_ARTIFACT_CHANGED', changed.exception.code)
        with self.assertRaises(ExecutionBindingError) as unauthorized:
            self.service.artifacts.page(dict(self.job, principal='other'), reference['result_ref'], expected_sha256=reference['sha256'])
        self.assertEqual('EXECUTION_ARTIFACT_UNAVAILABLE', unauthorized.exception.code)
        with self.assertRaises(ValueError):
            self.service.artifacts.page(self.job, reference['result_ref'], expected_sha256='not-a-digest')

    def test_missing_chunk_never_shifts_later_bytes_into_requested_range(self):
        reference = self.service.artifacts.put(self.job, [b'a' * CHUNK, b'b' * CHUNK, b'c' * 8], purpose='missing')
        self.store.tx(lambda db: db.execute('DELETE FROM engineering_artifact_chunks WHERE artifact_id=? AND sequence=1', (reference['result_ref'],)))
        with self.assertRaises(ExecutionBindingError) as failure:
            self.service.artifacts.page(self.job, reference['result_ref'], CHUNK - 4, 12)
        self.assertEqual('EXECUTION_ARTIFACT_CORRUPT', failure.exception.code)

    def test_legacy_variable_chunks_remain_readable_after_upgrade(self):
        blocks = [b'a' * 83, b'b' * 25001, b'c' * CHUNK, b'd' * 13]
        raw = b''.join(blocks)
        reference = self.service.artifacts.put(self.job, blocks, purpose='legacy')
        reference.pop('chunk_size')
        def legacy(db):
            db.execute('UPDATE engineering_artifacts SET manifest=? WHERE id=?', (canonical(reference), reference['result_ref']))
            db.execute('DELETE FROM engineering_artifact_chunks WHERE artifact_id=?', (reference['result_ref'],))
            for sequence, block in enumerate(blocks):
                aad = 'legacy:' + str(sequence)
                payload = EngineeringCipher.encrypt(db, aad, base64.b64encode(block).decode())
                db.execute('INSERT INTO engineering_artifact_chunks VALUES(?,?,?,?,?,?)',
                    (reference['result_ref'], sequence, aad, hashlib.sha256(block).hexdigest(), len(block), payload))
        self.store.tx(legacy)
        self.assertEqual(raw, self.service.artifacts.read_bytes(self.job, reference))
        page = self.service.artifacts.page(self.job, reference['result_ref'], CHUNK - 5, 17)
        self.assertEqual(raw[CHUNK - 5:CHUNK + 12], base64.b64decode(page['content_base64']))

    def test_empty_producer_writes_do_not_create_unreadable_zero_size_chunks(self):
        reference = self.service.artifacts.put(self.job, [b'', b'a', b'', b'b', b''], purpose='empty-writes')
        self.assertEqual(b'ab', self.service.artifacts.read_bytes(self.job, reference))
        empty = self.service.artifacts.put(self.job, [b'', b''], purpose='empty-artifact')
        self.assertEqual(b'', self.service.artifacts.read_bytes(self.job, empty))


class DurableExportTests(TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.raw = b'verified retained product\x00' * 7000
        sha = hashlib.sha256(self.raw).hexdigest()
        self.part = dict(job_id='job', result_ref='artifact_' + sha[:40], sha256=sha, byte_length=len(self.raw))
        self.output = dict(path='build.apk', state='RETAINED', bytes=len(self.raw), sha256=sha, parts=[self.part])
        self.client = Mock()
        self.client.engineering_job.return_value = dict(id='job', gateway_id='gateway', principal_id='owner', workspace_outputs=[self.output])
        self.client.request.side_effect = self.page
        self.destination = self.root / 'export.apk'
        self.destination.write_bytes(b'previous verified product')

    def page(self, method, path, *, params):
        self.assertEqual('GET', method)
        self.assertEqual(self.part['sha256'], params['expected_sha256'])
        self.assertTrue(path.endswith(self.part['result_ref']))
        offset = params['offset']
        block = self.raw[offset:offset + params['length']]
        return dict(reference=dict(self.part), offset=offset, next_offset=offset + len(block),
                    content_base64=base64.b64encode(block).decode(), page_sha256=hashlib.sha256(block).hexdigest())

    def interrupt(self):
        def disconnected(*args, **kwargs):
            if kwargs['params']['offset'] >= CHUNK:
                raise OSError('transport disconnected')
            return self.page(*args, **kwargs)
        self.client.request.side_effect = disconnected
        with self.assertRaises(OSError):
            export(self.client, 'job', 'build.apk', self.destination)
        self.assertEqual(b'previous verified product', self.destination.read_bytes())
        self.client.request.reset_mock()
        self.client.request.side_effect = self.page

    def checkpoint(self):
        return self.root / '.export.apk.gptmobile-download'

    def test_restart_rechecks_authorization_and_fetches_only_missing_verified_pages(self):
        self.interrupt()
        export(self.client, 'job', 'build.apk', self.destination)
        self.assertEqual(self.raw, self.destination.read_bytes())
        self.assertEqual(2, self.client.engineering_job.call_count)
        self.assertEqual([CHUNK, CHUNK * 2], [call.kwargs['params']['offset'] for call in self.client.request.call_args_list])
        self.assertFalse((self.checkpoint() / 'pages.jsonl').exists())

    def test_corrupt_partial_is_not_published_and_explicit_restart_recovers(self):
        self.interrupt()
        with (self.checkpoint() / 'payload').open('r+b') as stream:
            stream.write(b'changed')
        with self.assertRaisesRegex(ValueError, 'partial download failed verification'):
            export(self.client, 'job', 'build.apk', self.destination)
        self.client.request.assert_not_called()
        self.assertEqual(b'previous verified product', self.destination.read_bytes())
        export(self.client, 'job', 'build.apk', self.destination, restart=True)
        self.assertEqual(self.raw, self.destination.read_bytes())
        self.assertEqual(0, self.client.request.call_args_list[0].kwargs['params']['offset'])

    def test_account_or_output_change_cannot_reuse_partial_checkpoint(self):
        self.interrupt()
        self.client.engineering_job.return_value['principal_id'] = 'different-owner'
        with self.assertRaisesRegex(ValueError, 'another output, account or Gateway'):
            export(self.client, 'job', 'build.apk', self.destination)
        self.client.request.assert_not_called()
        self.assertEqual(b'previous verified product', self.destination.read_bytes())

    def test_partial_last_receipt_and_uncommitted_payload_are_recovered(self):
        self.interrupt()
        with (self.checkpoint() / 'payload').open('ab') as stream:
            stream.write(b'uncommitted bytes')
        with (self.checkpoint() / 'pages.jsonl').open('ab') as stream:
            stream.write(b'{"offset":65536,')
        export(self.client, 'job', 'build.apk', self.destination)
        self.assertEqual(self.raw, self.destination.read_bytes())
        self.assertEqual(CHUNK, self.client.request.call_args_list[0].kwargs['params']['offset'])

    def test_revoked_job_access_never_opens_or_publishes_saved_partial(self):
        self.interrupt()
        self.client.engineering_job.side_effect = PermissionError('repository permission revoked')
        before = (self.checkpoint() / 'payload').read_bytes()
        with self.assertRaises(PermissionError):
            export(self.client, 'job', 'build.apk', self.destination)
        self.client.request.assert_not_called()
        self.assertEqual(before, (self.checkpoint() / 'payload').read_bytes())
        self.assertEqual(b'previous verified product', self.destination.read_bytes())
