"""Operator package contracts through the shared fenced GitHub transport."""
import json
import os
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from urllib.parse import urlsplit, parse_qs

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
import github_package_admin as admin
from v14.github_api_governor import GitHubApiGovernor


class PackageAdminTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.directory = Path(self.tmp.name)
        env = patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'fixture-operator'}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.backend = admin.GitHubEngineeringBackend(SimpleNamespace())
        self.backend.github_governor = GitHubApiGovernor()
        self.actor = 21
        self.repo = dict(id=9, full_name='acme/project', private=True, disabled=False, archived=False,
                         permissions={'admin': True}, owner=dict(id=13, login='acme', type='Organization'))
        self.package = dict(id=43, name='apps/widget', package_type='container', repository=dict(id=9, full_name='acme/project'),
                            owner=dict(id=13), visibility='private')
        self.active = {31:'one', 32:'two'}
        self.deleted = {}
        self.writes = []
        self.lost = self.absent = self.bad_link = self.ignore = False
        self.path = '/orgs/acme/packages/container/apps%2Fwidget'
        requests_mock = patch.object(requests.sessions.Session, 'send', side_effect=self.send)
        requests_mock.start()
        self.addCleanup(requests_mock.stop)

    def send(self, request, **kwargs):
        uri = urlsplit(request.url)
        self.assertEqual('api.github.com', uri.netloc)
        response = requests.Response()
        response.request = request
        response.url = request.url
        response.status_code = 200
        response._content_consumed = True
        data = None
        if request.method != 'GET':
            self.assertEqual('DISPATCHED', json.loads(next(self.directory.glob('*.json')).read_text())['state'])
            self.writes.append((request.method, uri.path))
            response.status_code = 204
            if not self.ignore:
                if uri.path == self.path + '/versions/31':
                    self.deleted[31] = self.active.pop(31)
                elif uri.path == self.path + '/versions/31/restore':
                    self.active[31] = self.deleted.pop(31)
                elif uri.path == self.path:
                    self.absent = True
                elif uri.path == self.path + '/restore':
                    self.absent = False
                else:
                    self.fail('Unexpected write')
            if self.lost:
                raise requests.Timeout()
        elif uri.path == '/user':
            data = {'id': self.actor}
        elif uri.path == '/repos/acme/project':
            data = self.repo
        elif uri.path == self.path:
            data = self.package
            if self.absent:
                response.status_code = 404
                data = {'message': 'Not Found'}
        elif uri.path == self.path + '/versions':
            query = parse_qs(uri.query)
            values = self.active if query['state'] == ['active'] else self.deleted
            start = (int(query['page'][0]) - 1) * 100
            data = [dict(id=k, name=v) for k,v in list(values.items())[start:start+100]]
            if self.bad_link:
                response.headers['Link'] = '<malformed>'
        else:
            self.fail('Unexpected GitHub resource')
        response._content = b'' if data is None else json.dumps(data).encode()
        return response

    def invoke(self, action='inspect', version=None, confirm=lambda display, phrase: phrase, **kwargs):
        return admin.execute(self.backend, self.directory, 'acme/project', 'container', 'apps/widget',
                             action, version, confirm=confirm, **kwargs)

    def test_inspection_traverses_versions_without_writes(self):
        self.active = {i:str(i) for i in range(1, 221)}
        self.assertEqual(self.active, self.invoke()['active_versions'])
        self.assertEqual([], self.writes)

    def test_explicit_version_delete_and_restore_observe_both_states(self):
        self.assertEqual('VERIFIED', self.invoke('delete-version', 31)['state'])
        self.assertEqual('VERIFIED', self.invoke('restore-version', 31)['state'])
        self.assertEqual([('DELETE',self.path + '/versions/31'), ('POST',self.path + '/versions/31/restore')], self.writes)

    def test_whole_package_restore_needs_prior_exact_delete(self):
        with self.assertRaises(PermissionError):
            self.invoke('restore-package')
        self.assertEqual('DELETE_ACKNOWLEDGED', self.invoke('delete-package')['state'])
        self.assertEqual('VERIFIED', self.invoke('restore-package')['state'])
        self.assertEqual([('DELETE',self.path),('POST',self.path+'/restore')], self.writes)

    def test_ambiguous_package_loss_never_replays(self):
        self.lost = True
        with self.assertRaises(requests.Timeout):
            self.invoke('delete-package')
        with self.assertRaises(PermissionError):
            self.invoke('delete-package')
        self.assertEqual(1, len(self.writes))

    def test_lost_version_response_only_permits_reconciliation(self):
        self.lost = True
        with self.assertRaises(requests.Timeout):
            self.invoke('delete-version',31)
        self.assertEqual('VERIFIED', self.invoke('delete-version',31)['state'])
        self.assertEqual(1,len(self.writes))

    def test_unknown_version_outcome_blocks_further_writes(self):
        self.ignore = True
        for action in ('delete-version','restore-version'):
            with self.assertRaises(PermissionError):
                self.invoke(action,31)
        self.assertEqual(1,len(self.writes))

    def test_stale_or_missing_confirmation_and_changed_actor_stop_dispatch(self):
        with self.assertRaises(PermissionError):
            self.invoke('delete-package',confirm=lambda display, phrase:'yes')
        with self.assertRaises(PermissionError):
            self.invoke('delete-package',clock=iter([0,121]).__next__)
        def change_actor(display, phrase):
            self.actor += 1
            os.environ['GATEWAY_ENGINEERING_GITHUB_TOKEN'] = 'rotated-fixture-operator'
            return phrase
        with self.assertRaises(PermissionError):
            self.invoke('delete-package',confirm=change_actor)
        self.assertEqual([],self.writes)

    def test_denied_access_mismatched_owner_and_public_package_prevent_dispatch(self):
        for obj, field, value in ((self.repo['permissions'],'admin',False), (self.package['owner'],'id',17),
                                  (self.package,'visibility','public'),(self.package['repository'],'id',5)):
            with patch.dict(obj, {field:value}), self.assertRaises(PermissionError):
                self.invoke('delete-package')
        self.assertEqual([],self.writes)

    def test_incomplete_inventory_and_last_version_cannot_authorize_deletion(self):
        self.bad_link = True
        with self.assertRaises(ValueError):
            self.invoke('delete-version',31)
        self.bad_link = False
        self.active.pop(32)
        with self.assertRaises(PermissionError):
            self.invoke('delete-version',31)
        self.assertEqual([],self.writes)
