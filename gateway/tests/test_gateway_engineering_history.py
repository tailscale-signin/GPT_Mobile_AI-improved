"""History search over actual engineering submissions, authenticated cursors and SQLite snapshots."""
import unittest
from unittest.mock import patch

import test_gateway_v14_engineering_http as fixtures


class HistoryTests(unittest.TestCase):
    setUp = fixtures.EngineeringHTTPTests.setUp
    tearDown = fixtures.EngineeringHTTPTests.tearDown

    def create(self, index):
        request = dict(self.request, request_id='history-' + str(index),
                       branch='feature/history-' + str(index), objective='Fix Café 40%_literal ' + str(index))
        response = self.client.post('/gateway/engineering/jobs', headers=self.headers, json=request)
        self.assertEqual(202, response.status_code, response.text)
        return response.json()['id']

    def test_search_uses_literal_unicode_and_minimal_owner_scoped_results(self):
        ident = self.create(1)
        url = '/v1/gateway/engineering/history'
        for term in ['CAFE\u0301', '40%_', 'history-1', ident, 'local']:
            result = self.client.get(url, headers=self.headers, params={'query': term, 'repository': 'Owner/Repo'})
            self.assertEqual(200, result.status_code, result.text)
            self.assertEqual([ident], [row['job_id'] for row in result.json()['items']])
            self.assertNotIn('objective', result.text)
            self.assertNotIn('literal', result.text)
        for filters in [{'query': '40%_missing'}, {'repository': 'a/b'}, {'state': 'FAILED'}]:
            self.assertEqual([], self.client.get(url, headers=self.headers, params=filters).json()['items'])
        self.assertEqual([], self.client.get(url, headers={'Tailscale-User-Login': 'other@example.test'}).json()['items'])
        self.assertEqual(403, self.client.get(url, headers={'Tailscale-User-Login': 'reader@example.test'}).status_code)
        self.service.authorized = lambda job: False
        self.assertEqual([], self.client.get(url, headers=self.headers).json()['items'])

    def test_history_cursor_excludes_new_arrivals_and_rejects_changed_filter_and_principal(self):
        first, second = self.create(1), self.create(2)
        url = '/gateway/engineering/history'
        def read(headers, **params):
            return self.client.get(url, headers=headers, params=dict(limit=1, **params))
        page = read(self.headers).json()
        self.assertEqual([second], [r['job_id'] for r in page['items']])
        self.create(3)
        cursor = page['next_cursor']
        self.assertEqual(409, read(self.headers, query='other', cursor=cursor).status_code)
        self.assertEqual(409, read({'Tailscale-User-Login': 'other@example.test'}, cursor=cursor).status_code)
        self.assertEqual(409, read(self.headers, cursor='!' + cursor).status_code)
        next_page = read(self.headers, cursor=cursor).json()
        self.assertEqual([first], [r['job_id'] for r in next_page['items']])
        self.assertIsNone(next_page['next_cursor'])

    def test_sparse_history_provides_a_cursor_even_when_current_scan_has_no_matches(self):
        first = self.create(1)
        self.create(2)
        url = '/gateway/engineering/history'
        with patch('v14.engineering_history.SCAN_LIMIT', 1):
            params = {'query': first}
            page = self.client.get(url, headers=self.headers, params=params).json()
            self.assertEqual([], page['items'])
            self.assertTrue(page['has_more'])
            page = self.client.get(url, headers=self.headers, params=dict(params, cursor=page['next_cursor'])).json()
            self.assertEqual(first, page['items'][0]['job_id'])
            self.assertFalse(page['has_more'])
