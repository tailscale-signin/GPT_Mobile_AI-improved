"""Authenticated Gateway surface for the web acquisition engine."""
import asyncio
import threading
from fastapi import Request
from fastapi.responses import JSONResponse
from v14.web_intelligence import WebError, WebIntelligence, OPERATIONS


def install_web_intelligence(app, runtime, transaction, authorized):
    def search(query, cancelled):
        # Reuse the authorized Gateway MCP inventory and its exact dispatch.
        from gateway_multisearch import search_shape
        from v14.research import sources
        class Cancellation:
            def is_set(self):
                return cancelled()
        from v14.exclusive_tools import configured_names
        approved = configured_names()
        for definition in runtime.get_all_mcp_tools():
            if (definition.get("function") or {}).get("name") not in approved:
                continue
            shape = search_shape(definition)
            if not shape:
                continue
            name, key, props, required = shape
            args = {field: props[field]["default"] for field in required
                    if field in props and "default" in props[field]}
            args[key] = query
            if not set(required) <= args.keys():
                continue
            if cancelled():
                raise WebError("CANCELLED")
            response = runtime.execute_mcp_tool(name, args, cancel_event=Cancellation())
            if isinstance(response, dict) and (response.get("error") or response.get("isError")):
                continue
            rows = {}
            for url, record in sources(response):
                rows.setdefault(url, dict(record, url=url, engine=name, evidenceType="search_snippet"))
                if len(rows) >= 20:
                    break
            if rows:
                return list(rows.values())
        raise WebError("SEARCH_UNAVAILABLE")
    engine = WebIntelligence(transaction, search=search)
    runtime.gateway_web_intelligence = engine

    @app.get("/gateway/web-intelligence/capabilities")
    @app.get("/v1/gateway/web-intelligence/capabilities")
    async def capabilities(request: Request):
        principal = request.state.principal
        if not (principal.local_admin or {"chat", "tools"} <= principal.scopes) or not authorized(principal.id):
            return JSONResponse({"error": {"code": "PERMISSION_DENIED"}}, status_code=403)
        return {"schemaVersion": 1, "operations": list(OPERATIONS), "backends": [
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
        if not (principal.local_admin or {"chat", "tools"} <= principal.scopes) or not authorized(principal.id):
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
            cancel = threading.Event()
            task = asyncio.create_task(asyncio.to_thread(engine.execute, principal.id, value, cancel.is_set))
            try:
                return await asyncio.shield(task)
            except asyncio.CancelledError:
                cancel.set()
                task.add_done_callback(lambda future: None if future.cancelled() else future.exception())
                raise
        except WebError as error:
            return JSONResponse({"schemaVersion": 1, "error": {"code": error.code,
                                 "retryable": error.retryable, "retryAfterSeconds": error.retry_after}}, status_code=400)
        except (OSError, ValueError, RuntimeError):
            return JSONResponse({"schemaVersion": 1, "error": {"code": "STORAGE_OR_BACKEND_UNAVAILABLE",
                                 "retryable": False}}, status_code=503)
    return engine
