"""Retention policy tests using a disposable Gateway journal and authenticated admin routes."""
from concurrent.futures import ThreadPoolExecutor
from unittest import TestCase

from fastapi.testclient import TestClient
import test_gateway_queue_controls as queue
from v14.retained_work_control import RetainedWorkControl, RetainedWorkError

BASE = '/gateway/admin/retained-work'
POLICY = BASE + '/policy/retention'
AUTH = {'X-Gateway-Management': 'fixture-supervisor'}


class RetentionPolicyTests(TestCase):
    setUp = queue.EngineeringQueueControlTests.setUp
    tearDown = queue.EngineeringQueueControlTests.tearDown
    app = queue.EngineeringQueueControlTests.app

    def terminal(self, name='example'):
        job = self.store.create('owner', dict(self.request, request_id=name))
        return self.store.control(job['id'], 'owner', 'cancel', job['revision'])

    def policy(self, revision=0, days=1, hold=False):
        return dict(gateway_id=self.store.conversations.gateway_id(), expected_revision=revision,
                    confirmation='set-engineering-retention', minimum_days=days, hold=hold)

    def test_hold_blocks_a_previously_confirmed_target_and_survives_reopen(self):
        job = self.terminal()
        path = BASE + '/' + job['id']
        with TestClient(self.app(), client=('127.0.0.1', 8080), headers=AUTH) as client:
            self.assertEqual(0, client.get(POLICY).json()['revision'])
            before = client.get(path).json()
            self.assertTrue(before['removal_available'])
            command = dict(before['control_target'], command_id='hold-test', confirmation='delete-terminal-task')
            saved = client.post(POLICY, json=self.policy(hold=True))
            self.assertEqual(200, saved.status_code, saved.text)
        self.time += 100 * 86400
        with TestClient(self.app(), client=('127.0.0.1', 8080), headers=AUTH) as client:
            self.assertEqual(saved.json(), client.get(POLICY).json())
            self.assertFalse(client.get(path).json()['removal_available'])
            response = client.post(path + '/remove', json=command)
            self.assertEqual(409, response.status_code)
            self.assertEqual('retention_hold', response.json()['error']['code'])
            self.assertEqual(200, client.get(path).status_code)
            self.assertEqual(200, client.post(POLICY, json=self.policy(revision=1)).status_code)
            self.assertEqual(200, client.get(path).status_code)
            removed = client.post(path + '/remove', json=command).json()
            self.assertEqual(2, removed['receipt']['retention_revision'])
            self.assertEqual(1, removed['receipt']['minimum_days'])
            self.assertTrue(removed['receipt']['sqlite_secure_delete'])

    def test_minimum_age_begins_on_last_terminal_update_and_cannot_be_overridden(self):
        job = self.store.create('owner', self.request)
        self.time += 2 * 86400
        self.store.control(job['id'], 'owner', 'cancel', job['revision'])
        control = RetainedWorkControl(self.runtime, self.service)
        control.set_retention_policy(self.policy())
        item, = control.listing()['items']
        self.assertEqual(self.time + 86400, item['retention']['eligible_at'])
        command = dict(control.read(job['id'])['control_target'], command_id='age-test', confirmation='delete-terminal-task')
        self.time += 86399
        with self.assertRaises(RetainedWorkError) as error:
            control.remove(job['id'], command)
        self.assertEqual('minimum_retention_period', error.exception.code)
        with self.assertRaises(RetainedWorkError):
            control.remove(job['id'], dict(command, minimum_days=0))
        self.time += 1
        self.assertTrue(control.read(job['id'])['removal_available'])
        self.assertTrue(control.remove(job['id'], command)['deleted'])
        control.set_retention_policy(self.policy(revision=1, hold=True))
        self.assertEqual(1, control.remove(job['id'], command)['receipt']['retention_revision'])

    def test_one_concurrent_revision_wins_and_earlier_pages_must_refresh(self):
        self.terminal('first')
        self.terminal('second')
        control = RetainedWorkControl(self.runtime, self.service)
        cursor = control.listing(limit=1)['next_cursor']
        def submit(days):
            try:
                return control.set_retention_policy(self.policy(days=days))['revision']
            except RetainedWorkError as error:
                return error.code
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertCountEqual([1, 'retention_policy_changed'], pool.map(submit, (2, 3)))
        with self.assertRaises(RetainedWorkError):
            control.listing(cursor)
        self.assertEqual(2, len(control.listing()['items']))

    def test_only_local_supervisor_can_change_exact_gateway_policy(self):
        with TestClient(self.app(), client=('127.0.0.1', 8080)) as client:
            for headers in ({}, dict(AUTH, Origin='https://example.test'), dict(AUTH, Forwarded='for=remote')):
                self.assertIn(client.post(POLICY, json=self.policy(), headers=headers).status_code, (401, 403))
            for bad in (dict(hold=1), dict(minimum_days=-1), dict(minimum_days=True), dict(minimum_days=36501),
                        dict(expected_revision=False), dict(confirmation=''), dict(job_id='other')):
                self.assertEqual(400, client.post(POLICY, json=dict(self.policy(), **bad), headers=AUTH).status_code)
            self.assertEqual(409, client.post(POLICY, json=dict(self.policy(), gateway_id='other'), headers=AUTH).status_code)
            self.assertEqual(0, client.get(POLICY, headers=AUTH).json()['revision'])

    def test_unreadable_retention_state_never_falls_back_to_immediate_removal(self):
        job = self.terminal()
        control = RetainedWorkControl(self.runtime, self.service)
        command = dict(control.read(job['id'])['control_target'], command_id='unreadable', confirmation='delete-terminal-task')
        control.set_retention_policy(self.policy(hold=True))
        self.store.tx(lambda db: db.execute("UPDATE gateway_installation SET value='{}' WHERE key='engineering_retention'"))
        with self.assertRaises(RetainedWorkError) as error:
            control.remove(job['id'], command)
        self.assertEqual('retention_policy_unavailable', error.exception.code)
        self.assertIsNotNone(self.store.get(job['id']))
        for value in ({}, dict(updated_at=None), dict(finished_at=True), dict(updated_at=float('nan'))):
            status = control._retention(dict(minimum_days=1, hold=False), value, self.time)
            self.assertEqual('retention_time_unknown', status['reason'])
