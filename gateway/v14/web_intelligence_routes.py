"""Authenticated Gateway surface for the web acquisition engine."""
import asyncio
import threading
from fastapi import Request
from fastapi.responses import JSONResponse
from v14.web_intelligence import WebError, WebIntelligence, OPERATIONS


def install_web_intelligence(app, runtime, transaction, authorized):
    from v14.web_discovery import search as discover, search_configured, filter_routes
    from v14 import photo_search
    from v14.crawler_worker import readiness
    from v14.gateway_automatic import automatic_enabled, web_enabled, verified_caller
    from v14.conversation_policy import verify_mutation_identity
    from v14.execution_binding import ExecutionBindingError

    def search(query, cancelled):
        return discover(runtime, query, cancelled)

    def installation():
        if not getattr(runtime, 'GATEWAY_DURABLE_JOBS', True):
            return None
        conversations = getattr(runtime, 'gateway_conversations', None)
        return conversations.gateway_id() if conversations is not None else None

    class Access:
        def __init__(self, principal, retain=False):
            self.principal = principal
            self.cancel = threading.Event()
            self.retain = retain

        def authorized(self):
            return verified_caller(self.principal) and authorized(self.principal.id)

        def __call__(self):
            return self.cancel.is_set() or not self.authorized() or not web_enabled()

        def retain_performance(self):
            return self.retain and self.authorized() and web_enabled()

    engine = WebIntelligence(transaction, search=search)
    runtime.gateway_web_intelligence = engine

    @app.get("/gateway/web-intelligence/capabilities")
    @app.get("/v1/gateway/web-intelligence/capabilities")
    async def capabilities(request: Request):
        principal = request.state.principal
        access = Access(principal)
        if not await asyncio.to_thread(access.authorized):
            return JSONResponse({"error": {"code": "PERMISSION_DENIED"}}, status_code=403)
        identity = await asyncio.to_thread(installation)
        managed = bool(identity and automatic_enabled() and web_enabled())
        configured = managed and await asyncio.to_thread(search_configured, runtime)
        photo_engines = await asyncio.to_thread(photo_search.available, access) if managed else []
        return {"photoSearchV1": bool(photo_engines), "photoSearchEngines": photo_engines,
                "schemaVersion": 1, "operations": [op for op in OPERATIONS if configured or op != "web_search"], "gateway_id": identity,
                "gatewayId": identity, "principal_id": principal.id, "managedCrawlV1": managed, "web_ultra_v1": managed,
                "web_performance_v1": managed,
                "web_filters_v1": managed, "web_filter_routes_v1": filter_routes(runtime) if managed else [],
                "searchConfigured": configured, "localWorkers": await asyncio.to_thread(readiness), "backends": [
            {"id": "http", "capabilities": ["read", "crawl", "extract"], "available": True},
            {"id": "gateway_mcp_search", "capabilities": ["search"], "availability": "discovered_on_request"},
            {"id": "crawl4ai_offline", "capabilities": ["render"],
             "available": "crawl4ai_offline" in getattr(getattr(engine.reader, "renderer", None), "backends", lambda: ())()},
            {"id": "crawlee_offline", "capabilities": ["render"],
             "available": "crawlee_offline" in getattr(getattr(engine.reader, "renderer", None), "backends", lambda: ())()},
            {"id": "firecrawl", "capabilities": ["render"], "available": engine.remote.available}],
            "health": engine.registry.snapshot(principal.id), "environment": "gateway", "ownership": "gateway"}

    @app.post("/gateway/web-intelligence/execute")
    @app.post("/v1/gateway/web-intelligence/execute")
    async def execute(request: Request):
        principal = request.state.principal
        retention = request.headers.get('x-gateway-conversation-retention', 'none')
        if retention not in {'full', 'none'}:
            return JSONResponse({"error": {"code": "INVALID_RETENTION_POLICY"}}, status_code=400)
        access = Access(principal, retain=retention == 'full')
        if not await asyncio.to_thread(access.authorized):
            return JSONResponse({"error": {"code": "PERMISSION_DENIED"}}, status_code=403)
        data = bytearray()
        try:
            async for chunk in request.stream():
                if len(data) + len(chunk) > 64 * 1024:
                    raise WebError("REQUEST_TOO_LARGE")
                data.extend(chunk)
            import json
            try:
                value = json.loads(data)
            except (ValueError, RecursionError):
                raise WebError("INVALID_JSON") from None
            if not isinstance(value, dict):
                raise WebError("INVALID_REQUEST")
            await asyncio.to_thread(verify_mutation_identity, request.headers, principal.id, installation)
            options = value.get('options', {})
            if (isinstance(options, dict) and options.get('background') is True
                    and not await asyncio.to_thread(installation)):
                raise WebError('DURABLE_STORAGE_UNAVAILABLE')
            if value.get("operation") == "photo_search":
                # A photo turn always binds both identities and never enters the model tool catalog.
                identity = request.headers.get("x-gateway-installation-id")
                if not identity or request.headers.get("x-gateway-principal-id") != principal.id:
                    raise WebError("PHOTO_IDENTITY_REQUIRED")

                def stopped():
                    return access() or not automatic_enabled() or not web_enabled() or installation() != identity

                if await asyncio.to_thread(stopped):
                    raise WebError("PHOTO_SEARCH_DISABLED")
                work = asyncio.to_thread(photo_search.execute, value, stopped)
            else:
                work = asyncio.to_thread(engine.execute, principal.id, value, access)
            task = asyncio.create_task(work)
            try:
                result = await asyncio.shield(task)
                if not await asyncio.to_thread(access.authorized):
                    return JSONResponse({"error": {"code": "PERMISSION_DENIED"}}, status_code=403)
                return result
            except asyncio.CancelledError:
                access.cancel.set()
                task.add_done_callback(lambda future: None if future.cancelled() else future.exception())
                raise
        except ExecutionBindingError as error:
            return JSONResponse({"error": {"code": error.code}}, status_code=error.status)
        except WebError as error:
            return JSONResponse({"schemaVersion": 1, "error": {"code": error.code,
                                 "retryable": error.retryable, "retryAfterSeconds": error.retry_after}}, status_code=400)
        except (OSError, ValueError, RuntimeError):
            return JSONResponse({"schemaVersion": 1, "error": {"code": "STORAGE_OR_BACKEND_UNAVAILABLE",
                                 "retryable": False}}, status_code=503)

    @app.post('/gateway/web-intelligence/performance/reset')
    @app.post('/v1/gateway/web-intelligence/performance/reset')
    async def reset_performance(request: Request):
        principal = request.state.principal
        access = Access(principal)
        if not await asyncio.to_thread(access.authorized):
            return JSONResponse({'error': {'code': 'PERMISSION_DENIED'}}, status_code=403)
        try:
            await asyncio.to_thread(verify_mutation_identity, request.headers, principal.id, installation)
            await asyncio.to_thread(engine.performance.reset, principal.id)
            return {'schemaVersion': 1, 'reset': True, 'ownership': 'gateway'}
        except ExecutionBindingError as error:
            return JSONResponse({'error': {'code': error.code}}, status_code=error.status)
        except (OSError, ValueError, RuntimeError):
            return JSONResponse({'error': {'code': 'STORAGE_OR_BACKEND_UNAVAILABLE'}}, status_code=503)
    return engine
