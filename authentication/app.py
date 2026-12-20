"""ASGI adapter. Run behind the project's HTTPS reverse proxy; never on public HTTP."""

import hashlib
import hmac
import json
import os
import threading
import time
from pathlib import Path

from .github_broker import AuthorizationError, Broker, Config, github_exchange, https_origin
from .installation_tokens import InstallationTokens
from .temporary_reads import temporary_read
from .ticket_broker import TicketBroker, TicketError


def create_app(config: Config, exchange=github_exchange, *, installation_tokens=None):
    from fastapi import FastAPI, Request
    from fastapi.responses import JSONResponse, RedirectResponse
    from starlette.concurrency import run_in_threadpool

    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
    broker = Broker(config, exchange)
    tickets = TicketBroker(config, exchange)
    origin = https_origin(config.public_url)
    callback_origin = https_origin(config.callback_url)
    limit_lock = threading.Lock()
    attempts = {}

    @app.middleware("http")
    async def admission(request: Request, call_next):
        headers = {"Cache-Control": "no-store", "Pragma": "no-cache", "Referrer-Policy": "no-referrer", "X-Content-Type-Options": "nosniff"}
        if str(request.base_url).rstrip("/") != origin or request.headers.get("origin") not in (None, origin, callback_origin):
            return JSONResponse({"error": "HTTPS_ORIGIN_REQUIRED"}, status_code=403, headers=headers)
        # Never trust arbitrary X-Forwarded-For: configure the ASGI server to trust
        # only the local reverse proxy. Raw addresses are not retained or exported.
        address = request.client.host if request.client else "unknown"
        key = hmac.new(config.client_secret.encode(), address.encode(), hashlib.sha256).hexdigest()
        now = time.monotonic()
        with limit_lock:
            for expired in [k for k, v in attempts.items() if v[0] + 600 <= now]:
                del attempts[expired]
            since, count = attempts.get(key, (now, 0))
            limited = count >= 60 or key not in attempts and len(attempts) >= 10000
            if not limited:
                attempts[key] = (since, count + 1)
        if limited:
            return JSONResponse({"error": "RATE_LIMITED"}, status_code=429, headers={**headers, "Retry-After": "600"})
        response = await call_next(request)
        response.headers.update(headers)
        return response

    async def arguments(request):
        if request.headers.get("content-type", "").split(";")[0] != "application/json":
            raise AuthorizationError("Use a JSON request body")
        body = bytearray()
        async for chunk in request.stream():
            body.extend(chunk)
            if len(body) > 8192:
                raise AuthorizationError("Authorization request exceeds its size limit")
        def unique_fields(pairs):
            result = dict(pairs)
            if len(result) != len(pairs):
                raise ValueError()
            return result

        try:
            result = json.loads(body, object_pairs_hook=unique_fields)
            if not isinstance(result, dict) or not all(isinstance(k, str) and isinstance(v, str) for k, v in result.items()):
                raise ValueError()
            return result
        except (ValueError, UnicodeError, RecursionError):
            raise AuthorizationError("Invalid authorization request") from None
        finally:
            body[:] = b"\0" * len(body)

    @app.exception_handler(AuthorizationError)
    async def denied(request, error):
        return JSONResponse({"error": getattr(error, "code", "AUTHORIZATION_FAILED"), "message": str(error)},
                            status_code=getattr(error, "status", 400))

    @app.get("/health/ready")
    async def ready():
        return {"service": "github-public-auth", "version": 2, "clientId": config.client_id, "pkce": "S256",
                "gatewayRequired": False, "temporaryReads": installation_tokens is not None, "ticketRedemption": True, "appLinkUri": tickets.app_link}

    @app.post("/v2/github/temporary-read")
    async def read_repository(request: Request):
        if installation_tokens is None:
            return JSONResponse({"error": "GITHUB_TEMPORARY_READS_DISABLED"}, status_code=503)
        values = await arguments(request)
        return await run_in_threadpool(temporary_read, installation_tokens, values)

    @app.post("/v2/github/oauth/start")
    async def ticket_start(request: Request):
        values = await arguments(request)
        if set(values) != {"codeChallenge", "clientSessionId", "accountIntent"}:
            raise AuthorizationError("Code challenge, client session and account intent are required")
        return await run_in_threadpool(tickets.begin_ticket, values["codeChallenge"], values["clientSessionId"], values["accountIntent"])

    @app.get("/oauth/github/callback")
    async def callback(request: Request):
        pairs = list(request.query_params.multi_items())
        values = dict(pairs)
        if (len(pairs) != len(values) or len(request.url.query) > 8192 or "state" not in values
                or not (set(values) == {"state", "code"} or "error" in values and set(values) <= {"state", "error", "error_description", "error_uri"})):
            raise AuthorizationError("Invalid GitHub callback parameters")
        target = await run_in_threadpool(tickets.callback, values["state"], values.get("code"), values.get("error"))
        return RedirectResponse(target, status_code=303)

    @app.post("/v2/github/oauth/redeem")
    async def redeem(request: Request):
        values = await arguments(request)
        if set(values) != {"state", "ticket", "codeVerifier", "clientSessionId", "accountIntent"}:
            raise AuthorizationError("The ticket and its complete client binding are required")
        return await run_in_threadpool(tickets.redeem, values["state"], values["ticket"], values["codeVerifier"], values["clientSessionId"], values["accountIntent"])

    @app.post("/v1/github/oauth/start")
    async def start(request: Request):
        values = await arguments(request)
        if set(values) != {"codeChallenge"}:
            raise AuthorizationError("Only a codeChallenge is accepted")
        return await run_in_threadpool(broker.begin, values["codeChallenge"])

    @app.post("/v1/github/oauth/exchange")
    async def complete(request: Request):
        values = await arguments(request)
        if set(values) != {"state", "codeVerifier", "code"}:
            raise AuthorizationError("State, codeVerifier and code are required")
        return await run_in_threadpool(broker.complete, values["state"], values["codeVerifier"], values["code"])

    @app.post("/v1/github/oauth/refresh")
    async def refresh(request: Request):
        values = await arguments(request)
        if set(values) != {"operationId", "refreshToken"}:
            raise AuthorizationError("A refreshToken and unique operationId are required")
        return await run_in_threadpool(broker.refresh, values["operationId"], values["refreshToken"])

    return app


def from_environment():
    config = Config(os.environ["GITHUB_APP_CLIENT_ID"], os.environ["GITHUB_APP_CLIENT_SECRET"],
                    os.environ["GITHUB_APP_CALLBACK_URL"], os.environ["GITHUB_AUTH_PUBLIC_URL"],
                    Path(os.environ["GITHUB_AUTH_STATE_DB"]), os.environ.get("GITHUB_ANDROID_APP_LINK_URL"))
    key = os.environ.get("GITHUB_APP_PRIVATE_KEY_FILE")
    tokens = InstallationTokens.from_secrets(config, Path(key), os.environ.get("GITHUB_APP_KEY_PASSWORD", "")) if key else None
    return create_app(config, installation_tokens=tokens)
