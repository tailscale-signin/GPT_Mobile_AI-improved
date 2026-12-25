"""Authenticated crawler inference, capability and reconciliation endpoints."""
from __future__ import annotations

import asyncio
import json
import threading
from contextlib import asynccontextmanager

import httpx
from fastapi import Request
from fastapi.responses import JSONResponse

from v14.crawler_contracts import CrawlerInferenceError, bounded_text, require
from v14.crawler_inference import CrawlerInferenceService
from v14.execution_binding import ExecutionBindingError
from v14.state_lock import state_to_thread
from v14.conversation_policy import verify_mutation_identity


def install_crawler_routes(app, runtime, transaction, authorized):
    # The Gateway's outer lifespan must acquire its process/data ownership lock
    # before any recovery runs. Importing the composition root cannot fence an
    # already-running service's operations.
    service = None
    setup_lock = threading.RLock()
    async def thread_call(function, *args, **kwargs):
        return await state_to_thread(getattr(runtime, 'gateway_service', None), function, *args, **kwargs)

    def current():
        nonlocal service
        require(getattr(runtime, 'GATEWAY_DURABLE_JOBS', True), 'Crawler recovery requires durable Gateway storage.', 'CRAWLER_STORAGE_UNAVAILABLE', 409)
        with setup_lock:
            if service is None:
                service = CrawlerInferenceService(runtime, transaction, authorized)
                runtime.gateway_crawler_intelligence = service
            return service

    previous_lifespan = app.router.lifespan_context
    @asynccontextmanager
    async def lifespan(application):
        async with previous_lifespan(application):
            try:
                yield
            finally:
                if service is not None:
                    service.stop()
    app.router.lifespan_context = lifespan

    def principal(request):
        value = request.state.principal
        require(value.local_admin or {'chat', 'tools'} <= value.scopes,
                'Chat and tools access are required for crawler processing.', 'CRAWLER_PERMISSION_REVOKED', 403)
        require(authorized(value.id), 'Crawler permission was revoked.', 'CRAWLER_PERMISSION_REVOKED', 403)
        if request.method == 'POST':
            verify_mutation_identity(request.headers, value.id, lambda: runtime.gateway_conversations.gateway_id())
        return value.id

    async def body(request):
        data = bytearray()
        async for piece in request.stream():
            require(len(data) + len(piece) <= 600 * 1024, 'Crawler request is too large.', 'CRAWLER_REQUEST_INVALID', 413)
            data.extend(piece)
        try:
            return json.loads(data)
        except (ValueError, RecursionError):
            raise CrawlerInferenceError('CRAWLER_REQUEST_INVALID', 'Crawler request must be JSON.', 400) from None

    async def failure(error, owner=None, operation=None):
        code = getattr(error, 'code', 'CRAWLER_INFERENCE_UNAVAILABLE')
        dispatched = 'not_dispatched'
        if service is not None and owner and operation:
            try:
                status = await thread_call(service.ledger.status, owner, operation)
                if status['state'] in {'reserved', 'uncertain', 'dispatched', 'completed'}:
                    dispatched = 'unknown' if status['state'] != 'completed' else 'completed'
            except CrawlerInferenceError:
                pass
            except (OSError, RuntimeError):
                dispatched = 'unknown'
        return JSONResponse({'schemaVersion': 1, 'error': {'code': code,
                             'message': str(error) if isinstance(error, (CrawlerInferenceError, ExecutionBindingError))
                             else 'The selected crawler route did not complete; inspect the original operation.',
                             'retryable': False, 'dispatchState': dispatched},
                             'operationId': operation}, status_code=getattr(error, 'status', 503))

    @app.get('/gateway/crawler/capabilities')
    @app.get('/v1/gateway/crawler/capabilities')
    async def capabilities(request: Request):
        try:
            await thread_call(principal, request)
            selected = await thread_call(current)
            return await thread_call(selected.capabilities)
        except (CrawlerInferenceError, OSError, ValueError) as error:
            return await failure(error)

    @app.post('/gateway/crawler/inference')
    @app.post('/v1/gateway/crawler/inference')
    async def infer(request: Request):
        owner = operation = None
        try:
            owner = await thread_call(principal, request)
            selected = await thread_call(current)
            value = await body(request)
            if isinstance(value, dict) and isinstance(value.get('operationId'), str):
                operation = value['operationId']
            event = threading.Event()
            # The durable original identity remains reconcilable after a dropped
            # response; disconnect cannot launch a second physical model call.
            # Durable SQLite transactions run outside the HTTP event loop. The
            # shared scheduler and cancellation signals remain process-owned.
            running = asyncio.create_task(thread_call(lambda: asyncio.run(selected.process(owner, value, event))))
            try:
                return await asyncio.shield(running)
            except asyncio.CancelledError:
                event.set()
                running.add_done_callback(lambda future: None if future.cancelled() else future.exception())
                raise
        except (CrawlerInferenceError, ExecutionBindingError, httpx.HTTPError, OSError,
                ValueError, KeyError, TypeError, TimeoutError, InterruptedError) as error:
            return await failure(error, owner, operation)

    @app.get('/gateway/crawler/inference/{operation_id}')
    @app.get('/v1/gateway/crawler/inference/{operation_id}')
    async def status(operation_id: str, request: Request):
        try:
            owner = await thread_call(principal, request)
            selected = await thread_call(current)
            bounded_text(operation_id, 'operation ID')
            value = await thread_call(selected.ledger.status, owner, operation_id)
            return value['result'] if value['state'] == 'completed' else value
        except (CrawlerInferenceError, ExecutionBindingError) as error:
            return await failure(error)

    @app.post('/gateway/crawler/inference/{operation_id}/cancel')
    @app.post('/v1/gateway/crawler/inference/{operation_id}/cancel')
    async def cancel(operation_id: str, request: Request):
        try:
            owner = await thread_call(principal, request)
            selected = await thread_call(current)
            bounded_text(operation_id, 'operation ID')
            return await thread_call(selected.cancel, owner, operation_id)
        except (CrawlerInferenceError, ExecutionBindingError) as error:
            return await failure(error)

    return current
