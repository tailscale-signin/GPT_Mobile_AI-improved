"""CI scheduling with real SQLite checkpoints and a controlled inspection backend."""
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_v14_engineering as fixtures
from v14 import engineering_pause
from v14.engineering import EngineeringStore


class CheckWakeTests(unittest.TestCase):
    setUp = fixtures.DurableEngineeringTests.setUp
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def park(self, number=7):
        request = dict(self.request, request_id='job-' + str(number), chat_id=number,
                       branch='feature/job-' + str(number))
        identifier = self.store.create('owner', request)['id']
        self.backend.evidence.update(checks_passed=False, pr=number)
        original = self.backend.step

        def step(job, phase):
            output = original(job, phase)
            if phase == 'OPEN_PR':
                output.update(pr=number, pr_url='https://github.com/owner/repo/pull/' + str(number))
            return output

        with patch.object(self.backend, 'step', step):
            for _ in range(7):
                self.service.tick(identifier)
        job = self.store.get(identifier)
        self.assertEqual('CI', job['state'], job['message'])
        self.assertEqual(number, job['data']['pr'])
        self.assertNotIn(identifier, self.store.due())
        return identifier

    @staticmethod
    def event(key='check_run', number=7):
        return {'repository': {'full_name': 'Owner/Repo'}, 'action': 'completed',
                key: {'head_sha': 'a' * 40, 'pull_requests': [{'number': number}],
                      'status': 'completed', 'conclusion': 'success'}}

    def deliver(self, key, payload=None, owner='owner'):
        return self.store.accept_webhook(owner, key, key, self.event() if payload is None else payload)

    def test_shared_head_only_resumes_associated_pr_after_fresh_inspection(self):
        first = self.park()
        second = self.park(8)
        self.assertTrue(self.deliver('other-owner', owner='another'))
        for i, event in enumerate([
                self.event(number=9), dict(self.event(), action='requested'),
                dict(self.event(), check_run={'head_sha': 'b' * 40}),
                dict(self.event(), action='completed', check_run={'head_sha': 'a' * 40, 'status': 'queued'}),
                dict(self.event(), repository={'full_name': 'owner/another'}),
                {'repository': {'full_name': 'Owner/Repo'}, 'action': 'completed'}]):
            self.assertTrue(self.deliver('different-' + str(i), event))
        self.assertEqual([], self.store.due())
        self.assertTrue(self.deliver('first'))
        self.assertFalse(self.deliver('first'))
        self.assertEqual([first], self.store.due())
        self.backend.evidence['pr'] = 7
        self.service.tick(first)
        self.assertEqual('CI', self.store.get(first)['state'])
        self.assertEqual([], self.store.due())
        self.assertTrue(self.deliver('second', self.event('workflow_run', 8)))
        self.assertEqual([second], self.store.due())
        self.backend.evidence.update(checks_passed=True, pr=8)
        self.service.tick(second)
        self.assertEqual('MERGE_READY', self.store.get(second)['state'])
        self.assertIsNone(self.store.get(second).get('approval'))
        self.assertEqual('CI', self.store.get(first)['state'])
        self.assertNotIn('merge', self.backend.calls)

    def test_completion_racing_pending_read_survives_checkpoint_and_coalesces(self):
        job = self.park()
        self.time += 31
        original = self.backend.inspect

        def concurrent_read(task):
            stale = original(task)
            self.assertTrue(self.deliver('one'))
            self.assertTrue(self.deliver('two', self.event('check_suite')))
            self.assertEqual([], self.store.due())
            return stale

        with patch.object(self.backend, 'inspect', concurrent_read):
            self.service.tick(job)
        self.assertEqual([job], self.store.due())
        self.assertEqual(self.time, self.store.get(job)['queued_at'])
        self.service.tick(job)
        self.assertEqual([], self.store.due())
        self.assertFalse(self.deliver('one'))
        self.assertEqual([], self.store.due())
        self.time += 31
        self.assertEqual([job], self.store.due())

    def test_interrupted_inspection_reopens_and_keeps_one_due_observation(self):
        job = self.park()
        self.time += 31
        self.store.claim(job)
        self.assertTrue(self.deliver('restart'))
        reopened = EngineeringStore(self.runtime, lambda: self.time)
        reopened.recover()
        self.assertEqual([job], reopened.due())
        self.assertFalse(reopened.accept_webhook('owner', 'restart', 'restart', self.event()))
        self.service.tick(job)
        self.assertEqual('CI', reopened.get(job)['state'])
        self.assertEqual([], reopened.due())
        self.assertNotIn('merge', self.backend.calls)

    def test_wake_cannot_shorten_existing_or_racing_quota_wait_or_pause(self):
        job = self.park()
        self.time += 31
        task, lease, _ = self.store.claim(job)
        self.assertTrue(self.deliver('during'))
        task['provider_wait'] = {'retry_at': self.time + 900}
        self.store.complete(task, lease, 'CI', {}, delay=900)
        self.assertTrue(self.deliver('after'))
        self.time += 899
        self.assertEqual([], self.store.due())
        self.assertIsNone(self.store.claim(job))
        self.time += 1
        self.assertEqual([job], self.store.due())
        self.service.tick(job)
        pending = self.store.get(job)
        engineering_pause.request(self.store, job, 'owner', pending['revision'], 'a' * 40)
        self.service.tick(job)
        self.assertEqual('PAUSED', self.store.get(job)['_pause']['status'])
        self.assertTrue(self.deliver('paused'))
        self.assertEqual([], self.store.due())
        self.assertIsNone(self.store.claim(job))

    def test_malformed_scope_cannot_become_a_broadcast_or_consume_delivery(self):
        job = self.park()
        for payload in [{'action': 'completed'}, dict(self.event(), pull_request={'number': 7}),
                        self.event(number=True), self.event(number=2**64),
                        dict(self.event(), check_run={'head_sha': 'a' * 40, 'pull_requests': None}),
                        dict(self.event(), check_run={}), dict(self.event(), check_run=None)]:
            with self.assertRaises(ValueError):
                self.deliver('same', payload)
            self.assertEqual([], self.store.due())
        base = {'repository': {'full_name': 'owner/repo'}}
        self.deliver('stale-pr', dict(base, pull_request={'number': 7, 'head': {'sha': 'b' * 40}}))
        self.deliver('status', dict(base, state='pending', sha='a' * 40))
        self.deliver('branch', dict(base, ref='refs/heads/feature/job-8', before='a' * 40, after='b' * 40))
        self.assertEqual([], self.store.due())
        self.deliver('same', dict(base, action='synchronize', before='a' * 40,
                                  pull_request={'number': 7, 'head': {'sha': 'b' * 40}}))
        self.assertEqual([job], self.store.due())
