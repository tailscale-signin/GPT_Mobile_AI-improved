import threading
import time
import unittest
from types import SimpleNamespace
from unittest.mock import Mock

from v14.queued_model_readiness import await_queued_model
from v14.execution_binding import ExecutionBindingError


class QueuedModelReadinessTest(unittest.TestCase):
    def test_transient_metadata_failure_retries_without_loading_twice(self):
        service = Mock()
        service.capabilities.selected_model.side_effect = [
            {'modelState': 'UNKNOWN', 'retryable': True},
            {'modelState': 'UNLOADED'},
            {'modelState': 'UNKNOWN', 'retryable': True},
            {'modelState': 'LOADED', 'limitsVerified': True},
        ]
        service.prepare.return_value = {'state': 'METADATA_QUALIFIED', 'modelState': 'LOADED'}
        stop = Mock()
        stop.is_set.return_value = False
        runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA')
        result = await_queued_model(runtime, 'retry-job', 'model', 'owner', time.time() + 30,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=stop)
        self.assertIsNone(result)
        self.assertEqual([1.0, 2.0], [call.args[0] for call in stop.wait.call_args_list])
        self.assertEqual(1, len({call.args[2] for call in service.prepare.call_args_list}))

    def test_transient_metadata_retries_are_bounded(self):
        service = Mock()
        error = ExecutionBindingError('EXECUTION_METADATA_DEADLINE', 'Probe timed out', 503)
        error.retryable = True
        service.capabilities.selected_model.side_effect = error
        stop = Mock()
        stop.is_set.return_value = False
        runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA')
        result = await_queued_model(runtime, 'retry-job', 'model', 'owner', time.time() + 60,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=stop)
        self.assertEqual(503, result[0])
        self.assertEqual(5, stop.wait.call_count)
        service.prepare.assert_not_called()

    def test_reconciles_same_operation_until_ready(self):
        service = Mock()
        service.capabilities.selected_model.side_effect = [
            {"modelState": "UNLOADED"},
            {"modelState": "LOADED", "limitsVerified": True},
        ]
        service.prepare.side_effect = [
            {'state': 'WAITING_FOR_MODEL'},
            {'state': 'METADATA_QUALIFIED', 'modelState': 'LOADED'},
        ]
        stop = Mock()
        stop.is_set.return_value = False
        runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA')
        result = await_queued_model(runtime, 'job-1', 'exact-model', 'owner', time.time() + 30,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=stop)
        self.assertIsNone(result)
        self.assertEqual(service.prepare.call_count, 2)
        first, second = service.prepare.call_args_list
        self.assertEqual(first.args, second.args)
        self.assertEqual(first.args[:2], ('owner', 'exact-model'))

    def test_stale_qualified_receipt_requires_fresh_load_identity(self):
        service = Mock()
        service.capabilities.selected_model.side_effect = [
            {'modelState': 'UNLOADED'},
            {'modelState': 'SLEEPING'},
            {'modelState': 'LOADED', 'limitsVerified': True},
        ]
        service.prepare.return_value = {'state': 'METADATA_QUALIFIED', 'modelState': 'LOADED'}
        result = await_queued_model(SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA'),
                                    'job', 'model', 'owner', time.time() + 30,
                                    authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())
        self.assertIsNone(result)
        first, second = service.prepare.call_args_list
        self.assertNotEqual(first.args[2], second.args[2])

    def test_revocation_cancellation_and_shutdown_never_prepare(self):
        for revoked, stopped, draining, expected in [(True, False, False, 403), (False, True, False, 499), (False, False, True, 503)]:
            service = Mock()
            stop = threading.Event()
            if stopped:
                stop.set()
            runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA')
            result = await_queued_model(runtime, 'job-2', 'model', 'owner', time.time() + 30,
                                        authorized=lambda _: not revoked, draining=lambda: draining, cancelled=stop)
            self.assertEqual(result[0], expected)
            service.prepare.assert_not_called()

    def test_rejected_and_expired_jobs_do_not_dispatch(self):
        service = Mock()
        service.capabilities.selected_model.return_value = {"modelState": "UNLOADED"}
        service.prepare.return_value = {'state': 'LOAD_REJECTED'}
        runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA')
        args = dict(authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event())
        self.assertEqual(await_queued_model(runtime, 'job', 'model', 'owner', time.time() - 1, **args)[0], 504)
        service.prepare.assert_not_called()
        self.assertEqual(await_queued_model(runtime, 'job', 'model', 'owner', time.time() + 30, **args)[0], 503)
        self.assertEqual(service.prepare.call_count, 1)

    def test_loaded_or_unobservable_backend_keeps_existing_admission(self):
        for state in ('LOADED', 'UNKNOWN', 'UNAVAILABLE'):
            service = Mock()
            service.capabilities.selected_model.return_value = {'modelState': state}
            runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='LLAMA')
            self.assertIsNone(await_queued_model(runtime, 'job', 'model', 'owner', time.time() + 30,
                                                authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event()))
            service.prepare.assert_not_called()

    def test_remote_provider_does_not_load_local_weights(self):
        service = Mock()
        runtime = SimpleNamespace(gateway_model_preparation=service, GATEWAY_INFERENCE_PROVIDER='REMOTE')
        self.assertIsNone(await_queued_model(runtime, 'job', 'model', 'owner', time.time() + 30,
                                            authorized=lambda _: True, draining=lambda: False, cancelled=threading.Event()))
        service.prepare.assert_not_called()
