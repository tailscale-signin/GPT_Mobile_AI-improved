"""Separate bounded executors; queued work waits without occupying worker threads."""
import asyncio
import contextvars
import functools
import threading
import weakref
from concurrent.futures import ThreadPoolExecutor
from v14.state_lock import PhysicalStateCall, current_state_owner


class ExecutionLane:
    def __init__(self, workers, name):
        self.executor = ThreadPoolExecutor(max_workers=workers, thread_name_prefix=name)
        self.workers = workers
        self.lock = threading.Lock()
        self.limits = weakref.WeakKeyDictionary()
        self.waiting = self.physical = 0

    def idle(self):
        with self.lock:
            return not (self.waiting or self.physical)

    async def call(self, function, *args, _on_submitted=None, _on_physical_done=None, **kwargs):
        loop = asyncio.get_running_loop()
        with self.lock:
            limit = self.limits.setdefault(loop, asyncio.Semaphore(self.workers))
            self.waiting += 1
        try:
            await limit.acquire()
        except BaseException:
            with self.lock:
                self.waiting -= 1
            raise
        with self.lock:
            self.waiting -= 1
            self.physical += 1
        context = contextvars.copy_context()
        def execute():
            try:
                return context.run(functools.partial(function, *args, **kwargs))
            finally:
                with self.lock:
                    self.physical -= 1
        try:
            future = loop.run_in_executor(self.executor, execute)
        except BaseException:
            with self.lock:
                self.physical -= 1
            limit.release()
            raise
        # The permit belongs to the physical worker, not its disconnected observer.
        # shield prevents cancellation from marking the executor Future done early.
        def finished(physical):
            limit.release()
            if _on_physical_done:
                _on_physical_done(physical)
        future.add_done_callback(finished)
        if _on_submitted:
            _on_submitted()
        return await asyncio.shield(future)

    async def call_state(self, state, function, *args, **kwargs):
        work = PhysicalStateCall(state, function, *args, **kwargs)
        try:
            return await self.call(work)
        finally:
            work.abandon()


controls = ExecutionLane(2, 'gateway-control')


async def control_call(function, *args, **kwargs):
    return await controls.call_state(current_state_owner.get(), function, *args, **kwargs)
