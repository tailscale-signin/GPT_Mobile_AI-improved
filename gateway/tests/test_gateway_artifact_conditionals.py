"""Conditional artifact HTTP reads through the actual encrypted store and access owner."""
from types import SimpleNamespace
from unittest import TestCase
from threading import Event
from unittest.mock import patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

import test_gateway_v14_engineering as fixtures
from v14.engineering_routes import install_engineering_routes


class ArtifactConditionalTests(TestCase):
    tearDown = fixtures.DurableEngineeringTests.tearDown

    def setUp(self):
        fixtures.DurableEngineeringTests.setUp(self)
        self.job = self.store.claim(self.store.create('owner', self.request)['id'])[0]
        self.reference = self.service.artifacts.put(self.job, [b'private tool result\n' * 100], purpose='conditional-fixture')
        self.revoked, self.authorizations = False, 0

        def identity(job, *, read_only):
            self.assertIs(read_only, True)
            self.assertIs(job['_evidence_inspection'], True)
            self.assertEqual(self.job['id'], job['id'])
            self.assertEqual(self.job['state'], job['state'])
            self.authorizations += 1
            if self.revoked:
                raise PermissionError('Revoked original repository access')
            return {'id': 73, 'login': 'fixture-owner'}

        def repository(path, *, job, read_only, expected_actor):
            self.assertEqual('/repos/owner/repo', path)
            self.assertIs(read_only, True)
            self.assertIs(job['_evidence_inspection'], True)
            self.assertEqual(73, expected_actor)
            return {'permissions': {'pull': not self.revoked}}

        self.backend.identity = identity
        self.backend.stopping = Event()
        self.backend.cancelled = lambda job_id: False
        self.backend.root = lambda job: '/repos/owner/repo'
        self.backend.api = repository
        self.runtime.gateway_instance_id = 'original-runtime'
        app = FastAPI()
        @app.middleware('http')
        async def owner(request, call_next):
            request.state.principal = SimpleNamespace(id=request.headers.get('X-Fixture-Owner', 'owner'),
                engineering_allowed=request.headers.get('X-Fixture-Scope') != 'denied')
            return await call_next(request)
        install_engineering_routes(app, self.service)
        self.client = TestClient(app)
        self.addCleanup(self.client.close)
        self.path = '/gateway/engineering/jobs/' + self.job['id'] + '/artifacts/' + self.reference['result_ref']
        self.params = dict(offset=0, length=64, expected_sha256=self.reference['sha256'])

    def test_unchanged_range_returns_no_body_only_after_both_current_access_checks(self):
        first = self.client.get(self.path, params=self.params)
        self.assertEqual(200, first.status_code, first.text)
        etag = first.headers['ETag']
        self.assertNotIn('private', etag)
        self.assertIn('private, no-cache', first.headers['Cache-Control'])
        second = self.client.get(self.path, params=self.params, headers={'If-None-Match': etag})
        self.assertEqual(304, second.status_code, second.text)
        self.assertEqual(b'', second.content)
        self.assertEqual(etag, second.headers['ETag'])
        self.assertEqual(4, self.authorizations)

    def test_revocation_and_wrong_principal_cannot_validate_cached_private_result(self):
        etag = self.client.get(self.path, params=self.params).headers['ETag']
        for header in ({'X-Fixture-Owner': 'another'}, {'X-Fixture-Scope': 'denied'}):
            response = self.client.get(self.path, params=self.params, headers=dict(header, **{'If-None-Match': etag}))
            self.assertEqual(403, response.status_code)
            self.assertNotIn('ETag', response.headers)
        self.revoked = True
        response = self.client.get(self.path, params=self.params, headers={'If-None-Match': etag})
        self.assertEqual(403, response.status_code)
        self.assertNotIn('ETag', response.headers)

    def test_revocation_during_encrypted_read_prevents_not_modified_response(self):
        etag = self.client.get(self.path, params=self.params).headers['ETag']
        original = self.service.artifacts.page
        def revoke(*args, **kwargs):
            value = original(*args, **kwargs)
            self.revoked = True
            return value
        with patch.object(self.service.artifacts, 'page', side_effect=revoke):
            response = self.client.get(self.path, params=self.params, headers={'If-None-Match': etag})
        self.assertEqual(403, response.status_code)
        self.assertNotIn('ETag', response.headers)

    def test_digest_range_and_runtime_identity_never_reuse_an_unrelated_validator(self):
        etag = self.client.get(self.path, params=self.params).headers['ETag']
        for params in (dict(self.params, offset=64), dict(self.params, length=32)):
            response = self.client.get(self.path, params=params, headers={'If-None-Match': etag})
            self.assertEqual(200, response.status_code)
            self.assertNotEqual(etag, response.headers['ETag'])
        changed = self.client.get(self.path, params=dict(self.params, expected_sha256='0' * 64), headers={'If-None-Match': etag})
        self.assertEqual(412, changed.status_code)
        self.runtime.gateway_instance_id = 'replacement-runtime'
        response = self.client.get(self.path, params=self.params, headers={'If-None-Match': etag})
        self.assertEqual(200, response.status_code)
        self.assertNotEqual(etag, response.headers['ETag'])
