"""Authenticated owner API for local 3D Studio. Same surface through the signed proxy."""
import asyncio
from contextlib import asynccontextmanager
import json
import sqlite3
import threading
import time
import uuid

from cryptography.exceptions import InvalidTag
from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, Response

from desktop import mesh_setup
from v14 import image_market, mesh_catalog
from v14.image_download import DownloadError
from v14.conversation_policy import verify_mutation_identity
from v14.execution_binding import ExecutionBindingError
from v14.gateway_automatic import verified_caller
from v14.image_comfy import ImageError, require
from v14.mesh_blender import BlenderError
from v14.mesh_comfy import MAX_REQUEST, mesh_path
from v14.mesh_jobs import MeshJobs
from v14.state_lock import state_to_thread


def qualify(jobs, owner, model, stage):
    uid = str(uuid.uuid4())
    submitted = False
    try:
        jobs.submit(owner, dict(id=uid, operation='smoke', model=model, unloadIdle=True), managed_only=True)
        submitted = True
        while True:
            result = jobs.read(owner, uid)
            status = result['status']
            if status in ('completed', 'failed', 'cancelled'):
                submitted = False
                if status != 'completed':
                    raise DownloadError('MESH_TEST', result['message'])
                require(result.get('totalVramMiB') and result.get('artifacts'),
                        'The GPU sample did not return a usable model and memory reading.', 409)
                return f"GPU sample passed · {result['device']} · {result['totalVramMiB']} MiB VRAM"
            stage(f"GPU test {result['progress']}% · {result['message']}")
            time.sleep(1)
    except ImageError as error:
        raise DownloadError('MESH_TEST', str(error)) from None
    finally:
        if submitted:
            try:
                jobs.read(owner, uid, 'cancel')
            except ImageError:
                pass


def install_mesh_routes(app, runtime, authorized, factory=MeshJobs):
    service, lock = None, threading.Lock()
    previous = app.router.lifespan_context
    state = getattr(runtime, 'gateway_service', None)

    def current():
        nonlocal service
        with lock:
            if service is None:
                require(getattr(runtime, 'GATEWAY_DURABLE_JOBS', True),
                        'Enable durable Gateway jobs for 3D Studio.', 409, 'MESH_DISABLED')
                service = factory(runtime, authorized)
            return service

    @asynccontextmanager
    async def lifespan(application):
        nonlocal service
        async with previous(application):
            try:
                if MeshJobs.path(runtime).is_file() and getattr(runtime, 'GATEWAY_DURABLE_JOBS', True):
                    try:
                        await state_to_thread(state, current)
                    except (OSError, sqlite3.Error, InvalidTag, ValueError):
                        pass  # An unavailable optional journal must not block chat.
                yield
            finally:
                await asyncio.to_thread(image_market.stop, mesh_catalog.desktop_root())
                if service is not None:
                    await asyncio.to_thread(service.stop)
                    service = None

    app.router.lifespan_context = lifespan
    router = APIRouter()

    def execute(request, action, *args):
        principal = request.state.principal
        require(mesh_path(request.url.path.removeprefix('/v1'), request.method), 'Unknown 3D operation.', 404)
        require(verified_caller(principal) and authorized(principal.id),
                'Use an authorized owner device or local Gateway.', 403, 'MESH_OWNER_REQUIRED')
        if request.method == 'POST':
            verify_mutation_identity(request.headers, principal.id, runtime.gateway_conversations.gateway_id)
        if action == 'bundles':
            root = mesh_catalog.desktop_root()
            require(root, 'Use Windows Gateway to set up 3D models.', 409)
            jobs = current()

            def tested(model):
                stamp = mesh_setup.installed(root, model)
                return bool(stamp and jobs.qualified_models.get(model, '').startswith(stamp))

            if args:
                key, operation, body = args
                require(body.strip() in (b'', b'{}') and not request.url.query, 'Unexpected setup settings.', 400)
                if operation == 'install':
                    image_market.install(root, 'auto-' + key,
                        lambda: authorized(principal.id) and mesh_catalog.desktop_root() == root, mesh=True,
                        setup=lambda model, stage: qualify(jobs, principal.id, model, stage), already_tested=tested)
                else:
                    image_market.pause(root, 'auto-' + key, mesh=True, setup=True)
            rows = image_market.catalog(root, bundles=True)
            for row in rows:
                key = row['id']
                qualified = tested(key)
                if row['state'] == 'available' and row['message']:
                    row['message'] = 'Model files are missing. Run setup to restore them.'
                if qualified and row.get('failureCode') == 'MESH_TEST':
                    row.update(state='installed', message='Local GPU test passed.')
                    row.pop('failureCode', None)
                if row['state'] == 'installed':
                    row.update(verified=qualified, generationVerified=qualified)
                    if not qualified:
                        row.update(message='Run setup to verify components and test this GPU.')
            return dict(schemaVersion=1, catalog=rows)
        if action == 'market':
            root = mesh_catalog.desktop_root()
            require(root, 'Use Windows Gateway to download 3D models.', 409)
            if not args:
                rows = image_market.catalog(root, mesh=True)
            else:
                key, operation, body = args
                require(body.strip() in (b'', b'{}') and not request.url.query, 'Unexpected download settings.', 400)
                if operation == 'install':
                    rows = image_market.install(root, key,
                        lambda: authorized(principal.id) and mesh_catalog.desktop_root() == root, mesh=True)
                else:
                    rows = image_market.pause(root, key, mesh=True)
            return dict(schemaVersion=1, catalog=rows)
        if action == 'models':
            return current().models()
        if action == 'submit':
            require(request.headers.get('x-gateway-conversation-retention', 'full') == 'full',
                    '3D Studio requires retained files on the local PC.', 409, 'MESH_RETENTION_REQUIRED')
            try:
                body = json.loads(args[0])
            except (ValueError, TypeError, RecursionError):
                raise ImageError('Supply a 3D job as JSON.') from None
            return current().submit(principal.id, body)
        if action == 'artifact':
            data, mime = current().read(principal.id, args[0], action, args[1])
            return Response(data, media_type=mime, headers={'X-Content-Type-Options': 'nosniff',
                            'Content-Disposition': f'attachment; filename="{args[1]}"'})
        return current().read(principal.id, *args)

    async def run(request, action, *args):
        try:
            if action == 'submit':
                body = await request.body()
                require(len(body) <= MAX_REQUEST, '3D job exceeds the request limit.', 413)
                args = (body,)
            return await state_to_thread(state, execute, request, action, *args)
        except (ImageError, ExecutionBindingError) as exc:
            code = exc.code.replace('IMAGE_', 'MESH_')
            return JSONResponse({'error': {'code': code, 'message': str(exc)}}, status_code=exc.status)
        except BlenderError as exc:
            return JSONResponse({'error': {'code': 'MESH_REQUEST_INVALID', 'message': str(exc)}}, status_code=400)
        except (OSError, sqlite3.Error, InvalidTag, KeyError, TypeError, AttributeError, RecursionError, ValueError):
            return JSONResponse({'error': {'code': 'MESH_UNAVAILABLE',
                'message': 'Check 3D Studio and storage on the Gateway PC.'}}, status_code=503)

    @router.get('/models')
    async def models(request: Request):
        return await run(request, 'models')

    @router.get('/bundles')
    async def bundles(request: Request):
        return await run(request, 'bundles')

    @router.post('/bundles/{key}/{operation}')
    async def setup(request: Request, key: str, operation: str):
        return await run(request, 'bundles', key, operation, await request.body())

    @router.get('/marketplace')
    async def packages(request: Request):
        return await run(request, 'market')

    @router.post('/marketplace/{key}/{operation}')
    async def download(request: Request, key: str, operation: str):
        return await run(request, 'market', key, operation, await request.body())

    @router.post('/jobs')
    async def create(request: Request):
        return await run(request, 'submit')

    @router.get('/jobs')
    async def jobs(request: Request):
        return await run(request, 'read')

    @router.get('/jobs/{uid}')
    async def read(request: Request, uid: str):
        return await run(request, 'read', uid)

    @router.post('/jobs/{uid}/cancel')
    async def cancel(request: Request, uid: str):
        return await run(request, 'read', uid, 'cancel')

    @router.post('/jobs/{uid}/forget')
    async def forget(request: Request, uid: str):
        return await run(request, 'read', uid, 'forget')

    @router.get('/jobs/{uid}/artifacts/{name}')
    async def artifact(request: Request, uid: str, name: str):
        return await run(request, 'artifact', uid, name)

    for prefix in ('/gateway/3d', '/v1/gateway/3d'):
        app.include_router(router, prefix=prefix)
