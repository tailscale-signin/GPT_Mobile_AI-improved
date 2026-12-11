import base64
import hashlib
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import repository_providers as providers
from v14.engineering_backend import blob_sha


class RepositoryProviderTests(unittest.TestCase):
    def setUp(self):
        self.sha = 'a' * 40
        self.path = 'src/file #1.py'
        self.data = b'print("source")\n' * 600
        self.request = dict(repository='org/repo', commit_sha=self.sha, path=self.path)

    def test_registered_provider_reads_bounded_pages_and_preserves_blob_identity(self):
        adapter = providers.PublicFileProvider(lambda repo, sha, path: self.data)
        request = dict(self.request, provider='test', blob_sha=blob_sha(self.data))
        first = providers.inspect_file(request, providers={'test': adapter})
        second = providers.inspect_file(dict(request, offset=first['next_offset']), providers={'test': adapter})
        self.assertEqual(self.data, base64.b64decode(first['content']) + base64.b64decode(second['content']))
        self.assertIsNone(second['next_offset'])
        self.assertEqual(first['blob_sha'], second['blob_sha'])
        with self.assertRaises(ValueError):
            providers.inspect_file(dict(request, blob_sha='c' * 40), providers={'test': adapter})

    def test_gitlab_subgroups_and_git_object_digest_are_verified(self):
        row = {'file_path': self.path, 'commit_id': self.sha, 'encoding': 'base64', 'size': len(self.data),
               'blob_id': blob_sha(self.data), 'content_sha256': hashlib.sha256(self.data).hexdigest(),
               'content': base64.b64encode(self.data).decode()}
        request = dict(self.request, provider='gitlab', repository='org/sub/repo')
        with patch.object(providers, 'fetch', return_value=json.dumps(row)) as read:
            result = providers.inspect_file(request)
            self.assertEqual(blob_sha(self.data), result['blob_sha'])
            self.assertEqual('https://gitlab.com/api/v4/projects/org%2Fsub%2Frepo/repository/files/src%2Ffile%20%231.py?ref='
                             + self.sha, read.call_args.args[0])
            for change in ({'blob_id': 'b' * 40}, {'content_sha256': 'c' * 64}, {'commit_id': 'b' * 40}):
                read.return_value = json.dumps(dict(row, **change))
                with self.assertRaises(ValueError):
                    providers.inspect_file(request)

    def test_bitbucket_requires_pinned_file_metadata_before_raw_read(self):
        request = dict(self.request, provider='bitbucket')
        row = {'type': 'commit_file', 'path': self.path, 'commit': {'hash': self.sha}, 'size': len(self.data), 'attributes': []}
        url = 'https://api.bitbucket.org/2.0/repositories/org/repo/src/' + self.sha + '/src/file%20%231.py'
        with patch.object(providers, 'fetch', side_effect=[json.dumps(row), self.data]) as read:
            result = providers.inspect_file(request)
            self.assertEqual(blob_sha(self.data), result['blob_sha'])
            self.assertEqual([url + '?format=meta', url], [c.args[0] for c in read.call_args_list])
        for changes in ({'commit': {'hash': 'b' * 40}}, {'type': 'commit_directory'}, {'attributes': ['link']}):
            with patch.object(providers, 'fetch', return_value=json.dumps(dict(row, **changes))) as read:
                with self.assertRaises(ValueError):
                    providers.inspect_file(request)
                self.assertEqual(1, read.call_count)

    def test_unknown_providers_and_unsafe_selectors_never_dispatch(self):
        with patch.object(providers, 'fetch', side_effect=AssertionError('unexpected network read')):
            for changes in ({'provider': 'unknown'}, {'repository': 'org/../repo'}, {'repository': 'https://other.example'},
                            {'commit_sha': 'main'}, {'path': '.git/config'}, {'path': 'a/../b.py'}, {'offset': -1}):
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    providers.inspect_file(dict({'provider': 'gitlab', **self.request}, **changes))
