"""Stateless local text inference. This path never enters the job, tool or conversation runtimes."""
import asyncio
import hmac
import ipaddress
import json
import os
import re
import secrets
import threading
import time
import uuid
from contextlib import ExitStack, asynccontextmanager
from urllib.parse import urlsplit

import httpx
from fastapi import Request
from fastapi.responses import JSONResponse
from v14.execution_binding import ExecutionBindingError
from v14.inference_resources import admission
from v14.inference_scheduler import install_scheduler
from v14.model_lifecycle import WorkloadSwitchError, workload_residency
from v14.prefix_cache import invalidate_unbound
from v14.execution_binding import configured_route

BASE = "/gateway/privacy/inference"
PROTOCOL = "private-local-text-v2"
ROUTE_HEADER = "X-Melo-Private-Route"
MAX_BYTES = 2 * 1024 * 1024
WORKLOADS = frozenset(('interactive', 'retrieval', 'search', 'crawl', 'verification'))


def local_backend(base):
    url = urlsplit(base)
    if url.scheme not in {"http", "https"} or url.username or url.password or url.query or url.fragment or url.path.rstrip("/") not in {"", "/v1"}:
        raise ValueError()
    if url.hostname != "localhost" and not ipaddress.ip_address(url.hostname).is_loopback:
        raise ValueError()
    # No DNS lookups, environment proxy, redirects or user-selected upstreams.
    host = "127.0.0.1" if url.hostname == "localhost" else url.hostname
    authority = f"[{host}]" if ":" in host else host
    return f"{url.scheme}://{authority}" + (f":{url.port}" if url.port else "")


async def bounded_json(parts):
    body = bytearray()
    async for part in parts:
        if len(body) + len(part) > MAX_BYTES:
            raise ValueError()
        body.extend(part)
    return json.loads(body)


async def backend_json(client, method, url, payload=None):
    async with client.stream(method, url, json=payload) as response:
        response.raise_for_status()
        return await bounded_json(response.aiter_bytes())


async def llama_catalog(client, root):
    props = await backend_json(client, "GET", root + "/props")
    # llama.cpp model-server, not router mode or an Ollama cloud model/relay.
    path = props.get("model_path")
    if not isinstance(path, str) or not path.lower().endswith(".gguf") or "://" in path:
        raise ValueError()
    data = await backend_json(client, "GET", root + "/v1/models")
    rows = data["data"]
    if len(rows) != 1 or not isinstance(rows[0]["id"], str) or not rows[0]["id"]:
        raise ValueError()
    if (path.startswith(("//", "\\\\")) or props.get("remote_host") or props.get("remote_model")
            or rows[0].get("remote_host") or rows[0].get("remote_model")):
        raise ValueError()
    return {rows[0]["id"]: path}


async def ollama_catalog(client, root):
    catalog = await backend_json(client, "GET", root + "/api/tags")
    models, seen = {}, set()
    for item in catalog["models"]:
        if not isinstance(item, dict) or not isinstance(item.get("name"), str) or not item["name"]:
            raise ValueError()
        name = item["name"]
        # Never accept a local entry alongside a conflicting remote alias.
        if name in seen:
            raise ValueError()
        seen.add(name)
        if (not name.lower().endswith((":cloud", "-cloud")) and not item.get("remote_host")
                and not item.get("remote_model") and re.fullmatch(r"(?:sha256:)?[0-9a-f]{64}", item.get("digest", ""))
                and item.get("details", {}).get("format") == "gguf" and item.get("size", 0) > 0):
            models[name] = item["digest"]
    return models


async def installed_models(client, root):
    return list(await llama_catalog(client, root))


async def installed_ollama_models(client, root):
    return list(await ollama_catalog(client, root))


def local_route(runtime):
    kind = str(getattr(runtime, "GATEWAY_INFERENCE_PROVIDER", None)
               or os.getenv("GATEWAY_INFERENCE_PROVIDER", "LLAMA")).upper()
    if kind not in {"LLAMA", "OLLAMA"}:
        raise ValueError()
    return local_backend(runtime.LLAMA_BASE), kind


async def check_ollama_weights(client, root, payload):
    show = await backend_json(client, "POST", root + "/api/show", {"model": payload["model"]})
    if (show.get("remote_model") or show.get("remote_host") or show.get("details", {}).get("format") != "gguf"
            or not show.get("model_info", {}).get("general.architecture")):
        raise ValueError()


async def local_ollama_text(client, root, payload):
    answer = await backend_json(client, "POST", root + "/api/chat",
                                {"model": payload["model"], "messages": payload["messages"],
                                 "options": {"num_predict": payload["max_tokens"]}, "stream": False, "keep_alive": 0})
    if (answer.get("remote_host") or answer.get("remote_model") or answer.get("model") != payload["model"]
            or answer.get("done") is not True or answer.get("done_reason", "stop") != "stop"):
        raise ValueError()
    return answer["message"]


def text_request(payload, models):
    if not isinstance(payload, dict) or set(payload) != {"messages", "model", "max_tokens"} or payload["model"] not in models:
        raise ValueError()
    messages, limit = payload["messages"], payload["max_tokens"]
    if type(limit) is not int or not 1 <= limit <= 1048576 or not isinstance(messages, list) or not 1 <= len(messages) <= 4096:
        raise ValueError()
    if any(not isinstance(m, dict) or set(m) != {"role", "content"} or m["role"] not in ("user", "assistant", "system") or not isinstance(m["content"], str) for m in messages):
        raise ValueError()
    return dict(payload, stream=False, cache_prompt=False)


@asynccontextmanager
async def private_model_lease(runtime, payload, mode='interactive', *, route=None):
    """Share capacity without storing a conversation, prompt, or job receipt."""
    if mode not in WORKLOADS:
        raise ValueError('Unsupported private inference workload')
    scheduler, cancelled = install_scheduler(runtime), threading.Event()
    size = len(json.dumps(payload, ensure_ascii=False).encode())
    values = admission(runtime, size, size + 64 + payload['max_tokens'])
    ownership, lock = {}, threading.Lock()
    route = route or local_route(runtime)
    key = ('text' if route[1] == 'LLAMA' else 'private_ollama', payload['model'])
    deadline = time.monotonic() + 120

    def validate():
        if local_route(runtime) != route:
            raise ValueError()

    def acquire():
        # The GPU must precede scheduler capacity on every path. Otherwise a
        # private request can take the last slot while a renderer owns the GPU.
        with ExitStack() as leases:
            leases.enter_context(workload_residency(runtime).hold(
                key, deadline, cancelled.is_set, lambda: getattr(runtime, 'gateway_draining', False),
                validate=validate, wait_for_renderer=True))
            ticket = scheduler.acquire(mode, timeout=max(.001, deadline - time.monotonic()),
                                       cancelled=cancelled.is_set, validate=validate, **values)
            leases.callback(scheduler.release, ticket)
            with lock:
                if cancelled.is_set():
                    raise InterruptedError('Private inference cancelled before admission')
                ownership['leases'] = leases.pop_all()

    pending = asyncio.create_task(asyncio.to_thread(acquire))
    try:
        await asyncio.shield(pending)
        invalidate_unbound()
        yield
    finally:
        cancelled.set()
        with lock:
            leases = ownership.pop('leases', None)
        if leases is not None:
            leases.close()
        # Retrieve a late queue cancellation without retaining request content.
        pending.add_done_callback(lambda future: None if future.cancelled() else future.exception())


@asynccontextmanager
async def private_llama_residency(runtime, model, principal):
    """Coordinate private generation with ordinary Gateway model switches."""
    residency = getattr(runtime, 'gateway_model_residency', None)
    if residency is None or getattr(runtime, 'gateway_model_preparation', None) is None:
        raise ValueError('Model lifecycle unavailable')
    from v14.model_lifecycle import transient_preparation
    from v14.queued_model_readiness import await_queued_model
    stop = threading.Event()
    deadline = time.monotonic() + 120
    acquired = False
    task = asyncio.create_task(asyncio.to_thread(
        residency.acquire, model, deadline, stop.is_set, lambda: False))
    try:
        try:
            acquired = await asyncio.shield(task)
        except asyncio.CancelledError:
            stop.set()
            acquired = await task
            raise
        if not acquired:
            raise TimeoutError()

        def prepare():
            from v14.retrieval_local import bound_local_scope
            route = configured_route(runtime, 'LLAMA')
            binding = {'required_capability_policy': ['LOCAL_ONLY'], 'requested_model_id': model}
            with bound_local_scope(route, binding):
                transient = None if getattr(runtime, 'GATEWAY_DURABLE_JOBS', False) else transient_preparation(runtime)
                return await_queued_model(runtime, uuid.uuid4().hex, model, principal, time.time() + 120,
                    authorized=lambda _: True, draining=lambda: False, cancelled=stop,
                    expires_at=deadline, preparation=transient)

        pending = asyncio.create_task(asyncio.to_thread(prepare))
        try:
            outcome = await asyncio.shield(pending)
        except asyncio.CancelledError:
            stop.set()
            await pending
            raise
        if outcome is not None:
            raise ValueError('Private model preparation failed')
        yield
    finally:
        stop.set()
        if acquired:
            residency.release()


def install_private_inference(app, runtime):
    # Opaque precondition, not authentication. Bind the observed local artifact to
    # the admitted caller and this process without sending paths or saving prompts.
    route_key = secrets.token_bytes(32)

    @app.api_route(BASE, methods=["GET", "POST"])
    async def private_inference(request: Request):
        try:
            # The application labels its own helper calls; this header is never
            # forwarded to the model server and cannot change qualified slots.
            workload = request.headers.get('X-Melo-Workload', 'interactive')
            if (workload not in WORKLOADS or len(request.headers.getlist('X-Melo-Workload')) > 1
                    or request.url.query or any(name.startswith("x-gateway-") and name not in
                    {"x-gateway-control-principal", "x-gateway-management", "x-gateway-csrf"} for name in request.headers)):
                raise ValueError()
            expected = request.headers.get(ROUTE_HEADER, "")
            if request.method == "POST" and (len(request.headers.getlist(ROUTE_HEADER)) != 1
                    or not re.fullmatch("[0-9a-f]{64}", expected)):
                raise ValueError()
            root, kind = local_route(runtime)
            principal = request.state.principal
            if not principal.id or "chat" not in principal.scopes:
                raise ValueError()
            async with httpx.AsyncClient(follow_redirects=False, trust_env=False, timeout=120) as client:
                async def bindings():
                    models = await (ollama_catalog(client, root) if kind == "OLLAMA" else llama_catalog(client, root))
                    return {name: hmac.digest(route_key, json.dumps(
                        [PROTOCOL, principal.id, root, kind, name, artifact]
                    ).encode(), "sha256").hex() for name, artifact in models.items()}

                verified = await bindings()
                if request.method == "GET":
                    return {"protocol": PROTOCOL, "provider_kind": kind, "models": list(verified), "bindings": verified}
                payload = text_request(await bounded_json(request.stream()), verified)
                if not hmac.compare_digest(expected, verified[payload["model"]]):
                    raise ValueError()

                async def recheck():
                    # The queue and Ollama's /show can outlive the phone grant or
                    # configuration. Never retry on ordinary inference or another host.
                    current = await bindings()
                    if not hmac.compare_digest(expected, current.get(payload["model"], "")):
                        raise ValueError()
                    if not await request.state.private_chat_authorized():
                        raise ValueError()
                    if local_route(runtime) != (root, kind):
                        raise ValueError()

                if kind == "OLLAMA":
                    await check_ollama_weights(client, root, payload)
                async with private_model_lease(runtime, payload, workload, route=(root, kind)):
                    await recheck()
                    if kind == "OLLAMA":
                        message = await local_ollama_text(client, root, payload)
                    else:
                        async with private_llama_residency(runtime, payload["model"], principal.id):
                            await recheck()
                            answer = await backend_json(client, "POST", root + "/v1/chat/completions", payload)
                        choice = answer["choices"][0]
                        if answer.get("model", payload["model"]) != payload["model"] or choice.get("finish_reason", "stop") != "stop":
                            raise ValueError()
                        message = choice["message"]
                if (message.get("role", "assistant") != "assistant" or message.get("tool_calls") or message.get("function_call")
                        or not isinstance(message["content"], str) or not message["content"].strip()):
                    raise ValueError()
                return {"text": message["content"]}
        except (ValueError, KeyError, IndexError, TypeError, AttributeError, RecursionError, httpx.HTTPError,
                ExecutionBindingError, WorkloadSwitchError, TimeoutError, InterruptedError):
            return JSONResponse({"error": "PRIVATE_LOCAL_ROUTE_UNAVAILABLE"}, status_code=409)
