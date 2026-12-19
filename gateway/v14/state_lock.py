"""Cross-platform exclusive ownership of one Gateway state directory."""
from __future__ import annotations

import os
import asyncio
import contextvars
import functools
from pathlib import Path
import threading


current_state_owner = contextvars.ContextVar('gateway_physical_state_owner', default=None)


class StateDirectoryAlreadyOwned(RuntimeError):
    """Another Gateway process currently owns this state directory."""


class StateDirectoryLock:
    def __init__(self, database_path: str | os.PathLike[str]):
        path = Path(database_path).expanduser().resolve()
        self.lock_path = path.parent / ".gateway-v14.lock"
        self._stream = None

    def acquire(self) -> None:
        if self._stream is not None:
            return
        self.lock_path.parent.mkdir(parents=True, exist_ok=True)
        stream = self.lock_path.open("a+b")
        try:
            stream.seek(0, os.SEEK_END)
            if stream.tell() == 0:
                stream.write(b"\0")
                stream.flush()
            stream.seek(0)
            if os.name == "nt":
                import msvcrt
                try:
                    msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
                except OSError as exc:
                    raise StateDirectoryAlreadyOwned("Another Gateway process owns this state directory") from exc
            else:
                import fcntl
                try:
                    fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                except OSError as exc:
                    raise StateDirectoryAlreadyOwned("Another Gateway process owns this state directory") from exc
            self._stream = stream
            stream.seek(1)
            stream.truncate()
            stream.write(f"pid={os.getpid()}\n".encode("ascii"))
            stream.flush()
        except BaseException:
            stream.close()
            raise

    def release(self) -> None:
        stream, self._stream = self._stream, None
        if stream is None:
            return
        try:
            stream.seek(0)
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                import fcntl
                fcntl.flock(stream.fileno(), fcntl.LOCK_UN)
        finally:
            stream.close()


class PhysicalStateCall:
    """A retained writer belongs to its physical callable, not its awaiter."""
    def __init__(self, state, function, *args, **kwargs):
        self.state = state if callable(getattr(state, '_track_state_call', None)) else None
        self.function = functools.partial(function, *args, **kwargs)
        self.lock = threading.Lock()
        self.started = self.finished = False
        if self.state is not None:
            self.state._track_state_call(self)

    def _finished(self):
        if self.state is not None:
            self.state._untrack_state_call(self)

    def abandon(self):
        # A cancelled queued observer can prevent execution. Once started,
        # only the physical callable's finally may retire its journal owner.
        with self.lock:
            if self.started or self.finished:
                return
            self.finished, self.function = True, None
        self._finished()

    def __call__(self):
        with self.lock:
            if self.finished:
                raise InterruptedError('State work was cancelled before execution')
            if self.started:
                raise RuntimeError('Physical state work already started')
            self.started = True
            function = self.function
        try:
            return function()
        finally:
            with self.lock:
                self.finished, self.function = True, None
            self._finished()


async def state_to_thread(state, function, *args, **kwargs):
    state = state if state is not None else current_state_owner.get()
    work = PhysicalStateCall(state, function, *args, **kwargs)
    try:
        return await asyncio.to_thread(work)
    finally:
        work.abandon()
