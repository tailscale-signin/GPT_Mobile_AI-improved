"""Principal-bound rendering through direct Gateway and its signed desktop proxy."""
import asyncio
from contextlib import asynccontextmanager
import json
import os
import sqlite3
import threading

from cryptography.exceptions import InvalidTag
from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse, Response
import httpx

from v14.conversation_policy import verify_mutation_identity
from v14.execution_binding import ExecutionBindingError
from v14.gateway_automatic import verified_caller
from v14 import image_cloud
from v14.image_comfy import ImageError, MAX_REQUEST, PNG, image_path, require
from v14.image_jobs import ImageJobs, STOPPED, UNAVAILABLE, settings
from v14.state_lock import state_to_thread


def install_image_routes(app, runtime, authorized, factory=ImageJobs):
    service, lock = None, threading.Lock()
    previous = app.router.lifespan_context
    state = getattr(runtime, 'gateway_service', None)

    def current():
        nonlocal service
        with lock:
            if service is None:
                require(getattr(runtime, 'GATEWAY_DURABLE_JOBS', True), 'Enable durable Gateway jobs for image rendering.', 409)
                service = factory(runtime, authorized)
            return service

    @asynccontextmanager
    async def lifespan(application):
        nonlocal service
        async with previous(application):
            try:
                if ImageJobs.path(runtime).is_file() and getattr(runtime, 'GATEWAY_DURABLE_JOBS', True):
                    try:
                        await state_to_thread(state, current)
                    except (OSError, sqlite3.Error, InvalidTag, ValueError):
                        pass  # Never block ordinary chat because an optional journal is unavailable.
                yield
            finally:
                if service is not None:
                    await asyncio.to_thread(service.stop)
                    service = None

    app.router.lifespan_context = lifespan
    router = APIRouter()

    def execute(request, operation, *args):
        principal = request.state.principal
        path = request.url.path.removeprefix('/v1')
        require(image_path(path, request.method), 'Unknown image operation.', 404)
        require(verified_caller(principal) and authorized(principal.id),
                'Use an authorized owner device or local Gateway.', 403, 'IMAGE_OWNER_REQUIRED')
        if request.method == 'POST':
            verify_mutation_identity(request.headers, principal.id, runtime.gateway_conversations.gateway_id)
        if operation == 'cloud':
            require(request.headers.get('x-gateway-conversation-retention', 'full') == 'full',
                    'Cloud images are unavailable in private mode.', 403)
            data, mime = image_cloud.render(runtime, principal.id, args[0], authorized)
            return Response(data, media_type=mime, headers={'X-Content-Type-Options': 'nosniff', 'Cache-Control': 'no-store'})
        if operation == 'submit' and factory is ImageJobs:
            require(settings(os.getenv('GATEWAY_DESKTOP_ROOT')), STOPPED, 409, 'IMAGE_PLUGIN_DISABLED')
        if operation == 'models':
            profiles = image_cloud.profiles()
            try:
                if factory is ImageJobs:
                    require(settings(os.getenv('GATEWAY_DESKTOP_ROOT')), STOPPED, 409, 'IMAGE_PLUGIN_DISABLED')
                result = current().models()
            except (ImageError, httpx.HTTPError):
                if not profiles:
                    raise
                result = dict(schemaVersion=1, models=[])
            if profiles:
                result['cloudProfiles'] = profiles
            return result
        if operation == 'submit':
            try:
                body = json.loads(args[0])
                if request.headers.get('x-gateway-conversation-retention') == 'none':
                    body['private'] = True
            except (ValueError, TypeError, RecursionError):
                raise ImageError('Supply an image job as JSON.') from None
            return current().submit(principal.id, body)
        if operation == 'data':
            data = current().data(principal.id, *args)
            return (Response(data, media_type='image/png' if data.startswith(PNG) else 'image/jpeg',
                             headers={'X-Content-Type-Options': 'nosniff'}) if data else Response(status_code=204))
        return current().read(principal.id, *args)

    async def run(request, operation, *args):
        try:
            if operation in ('submit', 'cloud'):
                body = await request.body()
                require(len(body) <= MAX_REQUEST, 'Image request exceeds 12 MiB.', 413)
                args = (body,)
            return await state_to_thread(state, execute, request, operation, *args)
        except (ImageError, ExecutionBindingError) as exc:
            return JSONResponse({'error': {'code': exc.code, 'message': str(exc)}}, status_code=exc.status)
        except httpx.HTTPError:
            return JSONResponse({'error': {'code': 'IMAGE_BACKEND_OFFLINE', 'message': UNAVAILABLE}}, status_code=503)
        except (OSError, sqlite3.Error, InvalidTag, KeyError, TypeError, AttributeError, RecursionError, ValueError):
            return JSONResponse({'error': {'code': 'IMAGE_UNAVAILABLE',
                'message': 'Check the Image Studio installation and local storage on the PC.'}}, status_code=503)

    @router.get('/models')
    async def models(request: Request):
        return await run(request, 'models')

    @router.post('/jobs')
    async def create(request: Request):
        return await run(request, 'submit')

    @router.post('/cloud')
    async def cloud(request: Request):
        return await run(request, 'cloud')

    @router.get('/jobs/{uid}')
    async def read(request: Request, uid: str):
        return await run(request, 'read', uid)

    @router.post('/jobs/{uid}/cancel')
    async def cancel(request: Request, uid: str):
        return await run(request, 'read', uid, 'cancel')

    @router.post('/jobs/{uid}/forget')
    async def forget(request: Request, uid: str):
        return await run(request, 'read', uid, 'forget')

    @router.get('/jobs/{uid}/preview')
    async def preview(request: Request, uid: str):
        return await run(request, 'data', uid)

    @router.get('/jobs/{uid}/results/{index}')
    async def result(request: Request, uid: str, index: int):
        return await run(request, 'data', uid, index)

    for prefix in ('/gateway/images', '/v1/gateway/images'):
        app.include_router(router, prefix=prefix)
