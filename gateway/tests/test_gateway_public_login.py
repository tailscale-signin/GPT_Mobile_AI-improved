"""An optional sign-in raises the limit for public repository maps and widens nothing else."""
import io
import json
import os
import unittest
import zipfile
from unittest.mock import patch

from requests import Response

from v14.code_graph.public_github import (PublicGitHubRateLimited, PublicGitHubReader, PublicRepositoryUnavailable,
                                          public_login)
from v14.engineering_backend import blob_sha

LOGIN = 'public-login-for-tests'
SHA = 'c' * 40
SOURCE = b'def map_this():\n    return True\n'
API = 'https://api.github.com/repos/owner/repo'


class PublicLoginTest(unittest.TestCase):
    def setUp(self):
        self.metadata = {'full_name': 'owner/repo', 'private': False, 'visibility': 'public'}
        self.rejected = False
        self.remaining = None
        self.seen = []
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, 'w') as zipped:
            zipped.writestr('repo-' + SHA + '/code.py', SOURCE)
        self.bodies = {
            API + '/git/ref/heads/main': json.dumps({'object': {'sha': SHA}}).encode(),
            API + '/git/trees/' + SHA + '?recursive=1': b'{"truncated":false,"tree":[]}',
            f'https://codeload.github.com/owner/repo/zip/{SHA}': archive.getvalue(),
            f'https://raw.githubusercontent.com/owner/repo/{SHA}/lost.py': SOURCE,
        }
        fetch = patch('v14.code_graph.public_github.requests.get', side_effect=self.fetch)
        fetch.start()
        self.addCleanup(fetch.stop)

    def fetch(self, target, **options):
        self.assertFalse(options['allow_redirects'])
        login = (options.get('headers') or {}).get('Authorization')
        self.assertIn(login, (None, 'Bearer ' + LOGIN))
        self.seen.append((target, login is not None))
        body = json.dumps(self.metadata).encode() if target == API else self.bodies.get(target)
        response = Response()
        response.url = target
        response.status_code = 401 if login and self.rejected else 200 if body is not None else 404
        if self.remaining == 0:
            response.status_code = 403
            response.headers['X-RateLimit-Remaining'] = '0'
        response._content = body or b'{}'
        response._content_consumed = True
        return response

    def authorize(self, reader):
        return reader.authorize('/repos/owner/repo', 'owner/repo', 'main', SHA)

    def test_only_queries_about_a_confirmed_public_repository_are_signed_in(self):
        reader = PublicGitHubReader(LOGIN)
        self.addCleanup(reader.close)
        # Nothing has confirmed the repository yet.
        reader.api('/repos/owner/repo/git/ref/heads/main')
        self.assertEqual(SHA, self.authorize(reader))
        reader.api('/repos/owner/repo/git/trees/' + SHA + '?recursive=1')
        self.assertEqual([False, True, True, True], [login for _, login in self.seen])

        self.seen.clear()
        self.assertTrue(reader.prepare_sources('owner/repo', SHA))
        self.assertEqual(SOURCE, reader.source('owner/repo', SHA, 'code.py', blob_sha(SOURCE)))
        self.assertEqual(SOURCE, reader.source('owner/repo', SHA, 'lost.py', blob_sha(SOURCE)))
        self.assertEqual([('https://codeload.github.com/owner/repo/zip/' + SHA, False),
                          (f'https://raw.githubusercontent.com/owner/repo/{SHA}/lost.py', False)], self.seen)

    def test_a_private_repository_that_the_account_can_read_stays_unavailable(self):
        reader = PublicGitHubReader(LOGIN)
        self.authorize(reader)
        self.metadata.update(private=True, visibility='private')
        self.seen.clear()
        with self.assertRaises(PublicRepositoryUnavailable):
            self.authorize(reader)
        self.assertEqual([(API, True)], self.seen)
        # The earlier confirmation is gone as well.
        reader.api('/repos/owner/repo/git/ref/heads/main')
        self.assertFalse(self.seen[-1][1])

    def test_an_expired_sign_in_falls_back_once_and_is_not_sent_again(self):
        self.rejected = True
        reader = PublicGitHubReader(LOGIN)
        self.assertEqual(SHA, self.authorize(reader))
        self.assertEqual([True, False, False], [login for _, login in self.seen])

    def test_a_spent_limit_is_reported_with_and_without_a_sign_in(self):
        self.remaining = 0
        for login in (None, LOGIN):
            with self.subTest(login=bool(login)), self.assertRaises(PublicGitHubRateLimited):
                self.authorize(PublicGitHubReader(login))

    def test_the_host_has_to_provide_it(self):
        with patch.dict(os.environ, {'GITHUB_TOKEN': 'unrelated-host-login', 'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'engineering-login'}, clear=True):
            self.assertIsNone(public_login())
        with patch.dict(os.environ, {'GATEWAY_PUBLIC_GITHUB_TOKEN': LOGIN + '\n'}, clear=True):
            self.assertEqual(LOGIN, public_login())
        with patch.dict(os.environ, {'GATEWAY_PUBLIC_GITHUB_TOKEN': 'two words'}, clear=True), self.assertRaises(ValueError):
            public_login()
        self.authorize(PublicGitHubReader())
        self.assertEqual([False, False], [login for _, login in self.seen])


if __name__ == '__main__':
    unittest.main()
