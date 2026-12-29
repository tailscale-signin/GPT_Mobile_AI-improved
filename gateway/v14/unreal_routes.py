"""Signed, retained 3D Studio handoffs to a paired owner's Unreal Editor."""
import asyncio
from contextlib import asynccontextmanager, suppress
import sqlite3
import threading

from cryptography.exceptions import InvalidTag
from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, Response

from v14.conversation_policy import verify_mutation_identity
from v14.execution_binding import ExecutionBindingError
from v14.gateway_automatic import verified_caller
from v14.image_comfy import ImageError, require
from v14.mesh_blender import BlenderError
from v14.mesh_comfy import mesh_path
from v14.state_lock import state_to_thread
from v14.unreal_jobs import UnrealJobs, parse
from v14.unreal_mcp import ProbeError

BASE = '/gateway/3d/unreal'
STORAGE_ERRORS = (OSError, sqlite3.Error, InvalidTag, KeyError, TypeError, AttributeError, RecursionError, ValueError)


def install_unreal_routes(app, runtime, authorized, factory=UnrealJobs):
    previous, state = app.router.lifespan_context, getattr(runtime, 'gateway_service', None)
    service, lock = None, threading.Lock()

    def current():
        nonlocal service
        with lock:
            if service is None:
                service = factory(runtime, authorized)
            return service

    def cleanup(expire):
        if service is not None or UnrealJobs.path(runtime).is_file():
            jobs = current()
            if expire:
                jobs.expire()
            jobs.recheck_pending()

    async def sweep():
        # An optional journal failure must never block Gateway startup or ordinary chat.
        # Only wake a worker between expiry scans while an Editor decision is outstanding.
        ticks = 0
        while True:
            if ticks == 0 or (service is not None and service.watching()):
                with suppress(*STORAGE_ERRORS, ImageError):
                    await state_to_thread(state, cleanup, ticks == 0)
            ticks = (ticks + 1) % 30
            await asyncio.sleep(2)

    @asynccontextmanager
    async def lifespan(application):
        nonlocal service
        async with previous(application):
            task = asyncio.create_task(sweep())
            try:
                yield
            finally:
                task.cancel()
                with suppress(asyncio.CancelledError):
                    await task
                if service is not None:
                    await asyncio.to_thread(service.close)
                    service = None

    app.router.lifespan_context = lifespan
    router = APIRouter()

    def execute(request, action, uid, raw):
        principal = request.state.principal
        owner = principal.id
        local_status = action == 'status' and owner == 'local:3d-manager'
        require((local_status or owner.startswith('paired:')) and verified_caller(principal)
                and authorized(owner), 'Use a paired owner device.', 403, 'UNREAL_OWNER_REQUIRED')
        require(not request.url.query and mesh_path(request.url.path.removeprefix('/v1'), request.method),
                'Unknown Unreal operation.', 404)
        # Apply the signed listener's privacy policy again at the runtime boundary.
        require('x-melo-private-route' not in request.headers and 'x-nexus-local-only' not in request.headers
                and request.headers.getlist('x-gateway-conversation-retention') in ([], ['full']),
                'Unreal requires retained local files.', 409, 'UNREAL_RETENTION_REQUIRED')
        require(getattr(runtime, 'GATEWAY_DURABLE_JOBS', True),
                'Enable durable Gateway jobs for Nexus Link.', 409, 'UNREAL_JOURNAL_DISABLED')
        if request.method == 'POST':
            require('x-gateway-installation-id' in request.headers, 'Missing signed owner identity.', 403)
            verify_mutation_identity(request.headers, owner, runtime.gateway_conversations.gateway_id)
            body = parse(raw)
            if action == 'create':
                return current().create(owner, body)
            if action == 'chunk':
                return current().chunk(owner, uid, body)
            require(body == {} and action in ('cancel', 'submit'), 'Unexpected Unreal command fields.')
            if action == 'submit':
                return current().submit(owner, uid)
        if action == 'status':
            return current().status(owner)
        result = current().read(owner, uid, action)
        if action in ('before', 'after'):
            return Response(result, media_type='image/png', headers={'X-Content-Type-Options': 'nosniff'})
        return result

    async def run(request, action, uid=None):
        try:
            raw = await request.body() if request.method == 'POST' else b''
            require(len(raw) <= (360 * 1024 if action == 'chunk' else 4096), 'Nexus Link request too large.', 413)
            return await state_to_thread(state, execute, request, action, uid, raw)
        except (ImageError, ExecutionBindingError) as exc:
            code = exc.code.replace('IMAGE_', 'UNREAL_')
            return JSONResponse({'error': {'code': code, 'message': str(exc)}}, status_code=exc.status)
        except BlenderError as exc:
            return JSONResponse({'error': {'code': 'UNREAL_INVALID_MODEL', 'message': str(exc)}}, status_code=400)
        except ProbeError:
            return JSONResponse({'error': {'code': 'UNREAL_OFFLINE',
                'message': 'Open Unreal Editor with Nexus Link and check its local MCP port.'}}, status_code=503)
        except STORAGE_ERRORS:
            return JSONResponse({'error': {'code': 'UNREAL_UNAVAILABLE',
                'message': 'Check Nexus Link and available storage on the PC.'}}, status_code=503)

    @router.get('/status')
    async def status(request: Request):
        return await run(request, 'status')

    @router.post('/jobs')
    async def create(request: Request):
        return await run(request, 'create')

    @router.get('/jobs/{uid}')
    async def read(request: Request, uid: str):
        return await run(request, 'read', uid)

    @router.post('/jobs/{uid}/{action}')
    async def act(request: Request, uid: str, action: str):
        if action not in ('chunk', 'submit', 'cancel'):
            return Response(status_code=404)
        return await run(request, action, uid)

    @router.get('/jobs/{uid}/frames/{name}')
    async def frame(request: Request, uid: str, name: str):
        if name not in ('before', 'after'):
            return Response(status_code=404)
        return await run(request, name, uid)

    for prefix in (BASE, '/v1' + BASE):
        app.include_router(router, prefix=prefix)
