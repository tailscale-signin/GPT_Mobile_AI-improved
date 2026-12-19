"""Capability admission remains isolated and owns physical reads after timeout."""
import asyncio
import threading
import unittest
from types import SimpleNamespace
from unittest.mock import patch

import gateway_v14
from v14.service import ServiceState


class CapabilityReadLaneTests(unittest.IsolatedAsyncioTestCase):
    async def test_capabilities_do_not_wait_for_default_executor(self):
        loop = asyncio.get_running_loop()
        from concurrent.futures import ThreadPoolExecutor
        pool = ThreadPoolExecutor(max_workers=1)
        loop.set_default_executor(pool)
        entered, release = threading.Event(), threading.Event()

        def block():
            entered.set()
            release.wait(5)

        blocked = loop.run_in_executor(None, block)
        try:
            for _ in range(100):
                if entered.is_set():
                    break
                await asyncio.sleep(.01)
            self.assertTrue(entered.is_set())
            request = SimpleNamespace(state=SimpleNamespace(principal=SimpleNamespace(id='test')))
            with patch.object(gateway_v14, 'capabilities', return_value={'ok': True}):
                result = await asyncio.wait_for(gateway_v14.v14_capabilities(request, ''), 1)
            self.assertEqual({'ok': True, 'principal_id': 'test'}, result)
        finally:
            release.set()
            await blocked

    async def test_timeout_retains_physical_ownership_until_completion(self):
        state = ServiceState()
        entered, release = threading.Event(), threading.Event()

        def block(model):
            entered.set()
            release.wait(8)
            return {}

        request = SimpleNamespace(state=SimpleNamespace(principal=SimpleNamespace(id='test')))
        try:
            with patch.object(gateway_v14, 'service', state), patch.object(gateway_v14, 'capabilities', side_effect=block):
                response = await gateway_v14.v14_capabilities(request, '')
                self.assertTrue(entered.is_set())
                self.assertEqual(503, response.status_code)
                self.assertEqual('5', response.headers['retry-after'])
                self.assertFalse(state.capability_reads.idle())
                self.assertTrue(state.physical_calls)
        finally:
            release.set()
            for _ in range(200):
                if state.capability_reads.idle() and not state.physical_calls:
                    break
                await asyncio.sleep(.01)
        self.assertTrue(state.capability_reads.idle())
        self.assertFalse(state.physical_calls)


if __name__ == '__main__':
    unittest.main()
