"""Delegated acquisition shares the real crawler ledger and preserves its evidence."""
import contextlib
import os
from pathlib import Path
import sqlite3
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from v14 import web_filters
from v14.web_intelligence import WebError, WebIntelligence


class Reader:
    def __init__(self):
        self.calls = []
    def read(self, url, deadline, stop):
        stop.reserve()
        self.calls.append(url)
        return dict(finalUrl=url, title='Original report', text='Distinct body at ' + url,
                    links=[], complete=True, contentType='text/html', backend='http')


class AssignmentTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / 'gateway.sqlite3'
        self.reader = Reader()
        self.web = WebIntelligence(self.tx, self.reader)
        self.addCleanup(self.web.acquisition.shutdown)
        settings = patch.dict(os.environ, {'GATEWAY_AUTOMATIC': '1', 'WEB_INTELLIGENCE_SEARCH_LIMITS': '{"fixture":100}'})
        settings.start()
        self.addCleanup(settings.stop)
        self.query = 'Compare heat pump alternatives and evaluate their evidence and limitations'
        self.options = dict(level='ultra', maxPages=3, maxSources=3, maxDepth=0, maxWorkers=3, maxPhysicalRequests=9)

    def tx(self, operation):
        with contextlib.closing(sqlite3.connect(self.path)) as db:
            with db:
                return operation(db)

    def execute(self, **options):
        return self.web.execute('owner', dict(operation='web_research', query=self.query,
                                            options=dict(self.options, **options)))

    def search(self, query, control, duplicate=False):
        if not web_filters.reserve_provider(control, 'fixture', control.web_filters):
            raise WebError('SEARCH_COST_UNAVAILABLE_OR_EXHAUSTED')
        role = getattr(control, 'row', {}).get('role', 'discovery')
        return [dict(url='https://' + ('same' if duplicate else role) + '.example/report', title='Evidence',
                     snippet='Reported observations with independent details', foundBy=['fixture'], providerRanks={'fixture': 1})]

    def test_assignments_actually_overlap_and_share_counts_deadline_and_source_contract(self):
        barrier = threading.Barrier(3)
        seen = []
        def search(query, control):
            seen.append((control.row['role'], control.deadline, control.parent.deadline))
            barrier.wait(timeout=2)
            return self.search(query, control)
        self.web.search = search
        result = self.execute()
        self.assertEqual(180, result['timeSeconds'])
        self.assertEqual({'primary', 'independent', 'counterevidence'}, {role for role, _, _ in seen})
        self.assertTrue(all(child <= parent <= time.monotonic() + 180 for _, child, parent in seen))
        self.assertEqual((3, 3, 6, 300), tuple(result[k] for k in ('searchRequests', 'attemptedPages', 'physicalRequests', 'providerReservedMicrousd')))
        self.assertEqual('completed', result['state'])
        self.assertTrue(all(row['state'] == 'evidence_acquired' and len(row['evidenceIds']) == 1 for row in result['assignments']))
        self.assertEqual(3, len({row['assignmentIds'][0] for row in result['receipts']}))
        self.assertNotIn(self.query, str(result['assignments']))

    def test_same_page_is_read_once_and_satisfies_all_requesting_assignments(self):
        self.web.search = lambda query, control: self.search(query, control, duplicate=True)
        result = self.execute()
        self.assertEqual((3, 1, 4), tuple(result[k] for k in ('searchRequests', 'attemptedPages', 'physicalRequests')))
        self.assertEqual(1, len(self.reader.calls))
        self.assertEqual(3, len(result['receipts'][0]['assignmentIds']))
        self.assertTrue(all(row['sourcesRead'] == 1 for row in result['assignments']))

    def test_parallel_cost_reservations_are_atomic_and_unresolved_work_is_partial(self):
        barrier = threading.Barrier(3)
        def search(query, control):
            barrier.wait(timeout=2)
            return self.search(query, control)
        self.web.search = search
        result = self.execute(webFilters={'maxCostMicrousd': 200})
        self.assertEqual((2, 200, 4), tuple(result[k] for k in ('searchRequests', 'providerReservedMicrousd', 'physicalRequests')))
        self.assertEqual('partial', result['state'])
        self.assertEqual(1, sum(row['state'] == 'unresolved' for row in result['assignments']))
        self.assertEqual(2, len(result['results']))

    def test_reviewed_terms_small_tasks_and_single_worker_do_not_spawn_extra_work(self):
        calls = []
        self.web.search = lambda query, control: calls.append(query) or self.search(query, control)
        for options in ({'webFilters': {'queryOverride': 'reviewed public terms'}}, {'maxWorkers': 1}, {'maxPhysicalRequests': 4}):
            result = self.execute(**options)
            self.assertNotIn('assignments', result)
        self.assertEqual(['reviewed public terms', self.query, self.query], calls)

    def test_interruption_never_replays_uncertain_assignment_searches(self):
        calls = []
        self.web.search = lambda query, control: calls.append(query) or self.search(query, control)
        result = self.execute()
        job = self.web.load('owner', result['jobId'], 'job')
        job.update(state='interrupted', searchPending=True, query=self.query)
        job['assignments'][0]['state'] = 'searching'
        self.web.save('owner', job['jobId'], 'job', job)
        count = len(calls)
        resumed = self.web.execute('owner', dict(operation='web_job_status', action='resume', jobId=job['jobId']))
        self.assertEqual(count, len(calls))
        self.assertEqual(result['evidenceIds'], resumed['evidenceIds'])
        self.assertEqual('partial', resumed['state'])
        self.assertIn('SEARCH_OUTCOME_UNKNOWN', {failure['code'] for failure in resumed['failures']})
        self.assertEqual('unresolved', resumed['assignments'][0]['state'])

    def test_parent_cancellation_stops_all_assignments_without_starting_page_reads(self):
        barrier, cancelled = threading.Barrier(3), threading.Event()
        def search(query, control):
            web_filters.reserve_provider(control, 'fixture', control.web_filters)
            barrier.wait(timeout=2)
            cancelled.set()
            if control():
                raise WebError('CANCELLED')
            self.fail('The child ignored its parent cancellation')
        self.web.search = search
        result = self.web.execute('owner', dict(operation='web_research', query=self.query,
                                              options=self.options), cancelled.is_set)
        self.assertEqual((3, 3, 0), tuple(result[k] for k in ('searchRequests', 'physicalRequests', 'attemptedPages')))
        self.assertEqual([], self.reader.calls)
        self.assertTrue(all(row['state'] == 'cancelled' for row in result['assignments']))
        self.assertEqual('interrupted', result['state'])

    def test_host_web_revocation_stops_queued_reads_even_when_the_job_was_admitted(self):
        barrier = threading.Barrier(3)
        def search(query, control):
            web_filters.reserve_provider(control, 'fixture', control.web_filters)
            barrier.wait(timeout=2)
            os.environ['GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE'] = '0'
            if control():
                raise WebError('CANCELLED')
            self.fail('The accepted job ignored current host revocation')
        self.web.search = search
        with patch.dict(os.environ, {'GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE': '1'}):
            result = self.execute()
        self.assertEqual((3, 0), tuple(result[k] for k in ('physicalRequests', 'attemptedPages')))
        self.assertEqual([], self.reader.calls)
        self.assertTrue(all(row['state'] == 'cancelled' for row in result['assignments']))


if __name__ == '__main__':
    unittest.main()
