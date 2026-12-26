import unittest
from unittest.mock import patch

import httpx
import requests

from v14.execution_binding import ExecutionBindingError
from v14.inference_execution import before_physical_dispatch
from v14.retrieval_local import local_http_session, retrieval_local_scope, verify_local_dispatch


class RetrievalLocalTest(unittest.TestCase):
    def runtime(self, responses):
        observed = []
        def handler(request):
            observed.append(request)
            value = responses.pop(0)
            return value if isinstance(value, httpx.Response) else httpx.Response(200, json=value)
        client = httpx.Client
        return observed, patch('v14.retrieval_local.httpx.Client', side_effect=lambda **kwargs: client(transport=httpx.MockTransport(handler), **kwargs))

    def model(self, name='selected'):
        return [{'model_path': '/models/local.gguf'}, {'data': [{'id': name}]}]

    def test_selected_local_model_is_revalidated_at_the_physical_post_boundary(self):
        requests_seen, client = self.runtime(self.model() + self.model('replaced'))
        with client, retrieval_local_scope('http://localhost:8080/v1', 'selected', enabled=True):
            self.assertFalse(local_http_session().trust_env)
            with self.assertRaises(ExecutionBindingError) as error:
                before_physical_dispatch('http://localhost:8080/v1/chat/completions', {'model': 'selected', 'messages': []})
            self.assertEqual('RETRIEVAL_LOCAL_ROUTE_UNAVAILABLE', error.exception.code)
        self.assertIsNone(local_http_session())
        self.assertEqual(['GET'] * 4, [item.method for item in requests_seen])
        self.assertTrue(all(item.url.host == '127.0.0.1' for item in requests_seen))

    def test_router_requires_exact_local_allocation_before_helper_content(self):
        allocation = {'model_path': 'weights.gguf', 'model_alias': 'selected'}
        catalog = {'data': [{'id': 'other'}, {'id': 'selected'}]}
        observed, client = self.runtime([allocation, catalog])
        with client, retrieval_local_scope('http://localhost:8080', 'selected', 'LLAMA', enabled=True):
            self.assertIsNotNone(local_http_session())
        self.assertEqual('selected', observed[0].url.params['model'])
        self.assertEqual('false', observed[0].url.params['autoload'])
        for props, rows in (
                ({'model_path': 'weights.gguf'}, catalog),
                (dict(allocation, model_alias='other'), catalog),
                (dict(allocation, remote_model='upstream'), catalog),
                (dict(allocation, model_path=r'\\server\remote.gguf'), catalog),
                (allocation, {'data': [{'id': 'selected', 'remote_host': 'https://remote.example'}]}),
                (allocation, {'data': [{'id': 'selected'}] * 2})):
            with self.subTest(props=props, rows=rows):
                _, client = self.runtime([props, rows])
                with client, self.assertRaises(ExecutionBindingError):
                    with retrieval_local_scope('http://localhost:8080', 'selected', 'LLAMA', enabled=True):
                        self.fail('Unverified model accepted for retrieval')

    def test_proxy_redirect_and_origin_substitution_cannot_escape_the_local_lease(self):
        _, client = self.runtime(self.model())
        with client, retrieval_local_scope('http://127.0.0.1:8080', 'selected', enabled=True):
            session = local_http_session()
            with self.assertRaises(ExecutionBindingError):
                session.post('https://paid.example/v1/chat/completions', json={'model': 'selected'})
            with self.assertRaises(ExecutionBindingError):
                verify_local_dispatch('http://127.0.0.1:8080/v1/chat/completions', {'model': 'different'})
            with patch.object(requests.Session, 'request', return_value=object()) as send:
                session.post('http://localhost:8080/tokenize', json={'content': 'task'}, allow_redirects=True, proxies={'http': 'https://paid.example'})
                self.assertEqual('http://127.0.0.1:8080/tokenize', send.call_args.args[1])
                self.assertFalse(send.call_args.kwargs['allow_redirects'])
                self.assertEqual({}, send.call_args.kwargs['proxies'])

    def test_remote_endpoints_and_unrecognized_runtime_are_rejected_without_probing(self):
        with patch('v14.retrieval_local.verify_model') as verify:
            for base, kind in (('https://paid.example/v1', 'LLAMA'), ('http://10.0.0.8', 'LLAMA'),
                               ('http://127.0.0.1:8080', 'OPENAI')):
                with self.subTest(base=base, kind=kind), self.assertRaises(ExecutionBindingError):
                    with retrieval_local_scope(base, 'selected', kind, enabled=True):
                        self.fail('Unqualified route entered retrieval')
            verify.assert_not_called()

    def test_ollama_remote_aliases_and_redirects_never_receive_helper_content(self):
        cases = [({'models': [{'name': 'selected', 'remote_host': 'https://cloud.example'}]}, 'OLLAMA'),
                 (httpx.Response(307, headers={'location': 'https://paid.example/props'}), 'LLAMA'),
                 ({'model_path': 'https://paid.example/relay.gguf'}, 'LLAMA')]
        for reply, kind in cases:
            with self.subTest(kind=kind):
                observed, client = self.runtime([reply])
                with client, self.assertRaises(ExecutionBindingError):
                    with retrieval_local_scope('http://127.0.0.1:8080', 'selected', kind, enabled=True):
                        self.fail('Remote alias entered retrieval')
                self.assertEqual(1, len(observed))
                self.assertEqual('GET', observed[0].method)

    def test_other_roles_keep_their_existing_transport_and_do_not_claim_local_qualification(self):
        with patch('v14.retrieval_local.verify_model') as verify:
            with retrieval_local_scope('https://configured.example', 'selected', enabled=False):
                self.assertIsNone(local_http_session())
            verify.assert_not_called()


if __name__ == '__main__':
    unittest.main()
