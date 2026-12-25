"""Cross-client publication admission over separate connections to the real store."""
import copy
from concurrent.futures import ThreadPoolExecutor
import json
from types import SimpleNamespace
import threading
import unittest
from fastapi import FastAPI
from fastapi.testclient import TestClient
import test_gateway_publication_ownership as fixture
from v14.engineering import EngineeringStore
from v14.engineering_routes import install_engineering_routes
from v14.engineering_operations import phone_publication, publication_scope
from v14.execution_binding import ExecutionBindingError


class PhonePublicationTests(unittest.TestCase):
    setUp = fixture.PublicationOwnershipTests.setUp
    tearDown = fixture.PublicationOwnershipTests.tearDown
    prepare = fixture.PublicationOwnershipTests.prepare

    @staticmethod
    def payload(n='a', repo='Owner/REPO', host='github.com'):
        return {'attempt': n * 64, 'scope': publication_scope(host, repo), 'command': 'acquire'}

    def other(self):
        runtime = copy.copy(self.runtime)
        runtime.durable_job_lock = threading.RLock()
        return EngineeringStore(runtime, lambda: self.time)

    def test_competing_phone_and_gateway_dispatch_have_one_winner(self):
        job, record = self.prepare('shared-race')
        before = threading.Barrier(2)
        other = self.other()
        def claim(phone):
            before.wait(timeout=10)
            try:
                if phone:
                    phone_publication(other, 'phone', self.payload())
                else:
                    self.service.operations.dispatch(job, record)
                return True
            except ExecutionBindingError as exc:
                self.assertEqual('EXECUTION_PUBLICATION_PENDING', exc.code)
                self.assertFalse(exc.dispatched)
                return False
        with ThreadPoolExecutor(max_workers=2) as pool:
            result = list(pool.map(claim, (True, False)))
        self.assertEqual(1, sum(result))
        self.assertEqual(result[1], record['dispatched'])

    def test_phone_uncertainty_survives_reboot_and_token_changes(self):
        job, record = self.prepare('later-write')
        args = self.payload()
        self.assertEqual('held', phone_publication(self.store, 'phone', args)['state'])
        self.time += 86400 * 30
        other = self.other()
        with self.assertRaises(ExecutionBindingError) as expired:
            self.service.operations.dispatch(job, record)
        self.assertEqual('EXECUTION_DEADLINE_EXPIRED', expired.exception.code)
        self.assertFalse(record['dispatched'])
        # A new authorized job must still be blocked by the durable phone slot,
        # independently of the original job's expired execution deadline.
        fixture.fixture.DurableEngineeringTests.admit(self)
        fresh, pending = self.prepare('fresh-after-reboot')
        with self.assertRaises(ExecutionBindingError) as blocked:
            self.service.operations.dispatch(fresh, pending)
        self.assertEqual('EXECUTION_PUBLICATION_PENDING', blocked.exception.code)
        self.assertFalse(pending['dispatched'])
        for status in (True, 102, 301, 408, 499, 500, 503, -1, None):
            with self.assertRaises(ValueError):
                phone_publication(other, 'phone', dict(args, command='settle', status=status))
        settle = dict(args, command='settle', status=200)
        with self.assertRaises(ExecutionBindingError):
            phone_publication(other, 'someone-else', settle)
        with self.assertRaises(ExecutionBindingError):
            phone_publication(other, 'phone', dict(settle, scope='f'*64))
        with self.assertRaises(ExecutionBindingError):
            phone_publication(other, 'phone', self.payload('b'))
        for _ in range(2):
            self.assertEqual('settled', phone_publication(other, 'phone', settle)['state'])
        with self.assertRaises(ExecutionBindingError):
            phone_publication(other, 'phone', args)
        self.service.operations.dispatch(fresh, pending)
        self.assertTrue(pending['dispatched'])
        self.assertFalse(record['dispatched'])

    def test_gateway_publication_blocks_phone_until_response(self):
        job, record = self.prepare('gateway-first')
        self.service.operations.dispatch(job, record)
        other = self.other()
        with self.assertRaises(ExecutionBindingError):
            phone_publication(other, 'phone', self.payload())
        self.assertEqual('held', phone_publication(other, 'phone', self.payload('b', 'owner/other'))['state'])
        self.assertEqual('held', phone_publication(other, 'phone', self.payload('c', host='corp.example'))['state'])
        self.service.operations.finish(job, record, {'sha': 'b' * 40}, 200)
        self.assertEqual('held', phone_publication(other, 'phone', self.payload())['state'])

    def test_late_acquisition_cannot_resurrect_withdrawal_or_retire_another_write(self):
        args = self.payload()
        withdrawn = dict(args, command='settle', status=0)
        phone_publication(self.store, 'phone', withdrawn)
        with self.assertRaises(ExecutionBindingError):
            phone_publication(self.store, 'phone', args)
        phone_publication(self.store, 'phone', self.payload('b'))
        phone_publication(self.store, 'phone', withdrawn)
        with self.assertRaises(ExecutionBindingError):
            phone_publication(self.store, 'phone', self.payload('c'))

    def test_authenticated_route_requires_both_identity_headers_and_exact_opaque_payload(self):
        app = FastAPI()
        selected = {'id': 'phone', 'engineering_allowed': True}
        @app.middleware('http')
        async def identity(request, call_next):
            request.state.principal = SimpleNamespace(**selected)
            return await call_next(request)
        install_engineering_routes(app, self.service)
        route = '/gateway/engineering/publication-slot'
        headers = {'X-Gateway-Installation-ID': self.store.conversations.gateway_id(), 'X-Gateway-Principal-ID': 'phone'}
        with TestClient(app) as client:
            args = self.payload()
            self.assertEqual(400, client.post(route, json=args).status_code)
            self.assertEqual(409, client.post(route, headers=dict(headers, **{'X-Gateway-Principal-ID': 'other'}), json=args).status_code)
            selected['engineering_allowed'] = False
            self.assertEqual(403, client.post(route, headers=headers, json=args).status_code)
            selected['engineering_allowed'] = True
            for body in (dict(args, scope='owner/repo'), dict(args, token='private'), dict(args, attempt=True)):
                self.assertGreaterEqual(client.post(route, headers=headers, json=body).status_code, 400)
            response = client.post(route, headers=headers, json=args)
            self.assertEqual(200, response.status_code, response.text)
            self.assertEqual(dict(args, state='held'), response.json())
            self.assertEqual(409, client.post(route, headers=headers, json=args).status_code)
            settle = client.post('/v1'+route, headers=headers, json=dict(args, command='settle', status=422))
            self.assertEqual(200, settle.status_code, settle.text)
            self.assertNotIn('owner/repo', json.dumps(settle.json()))
