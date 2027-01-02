"""Pure ASGI admission; principal context also scopes legacy jobs and caches."""
import asyncio
from v14.execution_lanes import control_call
from v14.gateway_automatic import crawler_path, verified_caller
from v14.image_comfy import image_path
from v14.mesh_comfy import mesh_path
import hashlib
import hmac
import ipaddress
import secrets
from urllib.parse import urlsplit
from dataclasses import dataclass

from fastapi.responses import JSONResponse
from starlette.datastructures import QueryParams
from gateway_security import current_device, device_store
from v14.browser import LANDING_PATHS
from v14.account_connection import accounts, overlay, listener_accepts_overlay, PREFIX as ACCOUNT_PREFIX


@dataclass(frozen=True)
class Principal:
    id: str
    scopes: frozenset
    local_admin: bool = False

    @property
    def engineering_allowed(self):
        return self.local_admin or 'engineering' in self.scopes


def network_image_principal(config, scope):
    """Key-free image access is limited to private peers on an explicitly open network."""
    path = scope.get("path", "").removeprefix("/v1")
    if config.mode != "open_network" or not image_path(path, scope.get("method", "")):
        return None
    try:
        peer = ipaddress.ip_address((scope.get("client") or ("", 0))[0])
        # Dual-stack Windows listeners can report the same IPv4 peer in mapped form.
        peer = getattr(peer, "ipv4_mapped", None) or peer
    except ValueError:
        return None
    if not (peer.is_private or peer in ipaddress.ip_network("100.64.0.0/10")):
        return None
    headers = {k.decode("latin-1").lower() for k, _ in scope.get("headers", ())}
    if any(k in {"origin", "cookie", "sec-fetch-site", "forwarded"} or k.startswith(("x-forwarded-", "tailscale-")) for k in headers):
        return None
    # The peer address scopes job history on a trusted LAN. It is not a user identity.
    identity = "network:image:" + hashlib.sha256(str(peer).encode()).hexdigest()
    return Principal(identity, frozenset({"chat", "jobs", "tools"}))


def network_mesh_principal(config, scope):
    """Scope key-free 3D jobs to a direct private peer on an explicitly open listener."""
    path = scope.get("path", "").removeprefix("/v1")
    if (config.mode != "open_network" or path.startswith("/gateway/3d/unreal/")
            or not mesh_path(path, scope.get("method", ""))):
        return None
    peer = private_tool_peer(scope)
    if peer is None:
        return None
    # A trusted network address is a job namespace, not an authenticated user.
    identity = "network:mesh:" + hashlib.sha256(str(peer).encode()).hexdigest()
    return Principal(identity, frozenset({"chat", "jobs", "tools"}))


def private_tool_peer(scope):
    """Restrict direct tools to the actual private socket peer."""
    try:
        peer = ipaddress.ip_address((scope.get("client") or ("", 0))[0])
        # Dual-stack Windows listeners can report the same IPv4 peer in mapped form.
        peer = getattr(peer, "ipv4_mapped", None) or peer
    except ValueError:
        return None
    private = ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10", "fc00::/7", "127.0.0.0/8", "::1/128")
    if not any(peer in ipaddress.ip_network(net) for net in private):
        return None
    headers = {k.decode("latin-1").lower() for k, _ in scope.get("headers", ())}
    if any(k in {"origin", "cookie", "sec-fetch-site", "forwarded", "x-gateway-management",
                 "x-gateway-control-principal"} or k.startswith(("x-forwarded-", "tailscale-")) for k in headers):
        return None
    return str(peer)


class PrincipalResolver:
    def __init__(self, config, store):
        self.config, self.store = config, store

    async def resolve(self, scope, headers):
        # Uvicorn must run with proxy_headers=False: check actual socket peer.
        try:
            local_peer = ipaddress.ip_address(scope.get("client", ("", 0))[0]).is_loopback
        except ValueError:
            local_peer = False
        path = scope.get('path', '').removeprefix('/v1')
        image_principal = network_image_principal(self.config, scope)
        if image_principal is not None:
            return image_principal
        mesh_principal = network_mesh_principal(self.config, scope)
        if mesh_principal is not None:
            return mesh_principal
        paired = headers.get('x-gateway-control-principal')
        # Forwarded phone requests always use their own live control grant.
        mesh_manager = not paired and 'x-gateway-management' in headers and mesh_path(path, scope.get("method", ""))
        if paired or mesh_manager or path.startswith('/gateway/admin/retained-work/') or path in {"/gateway/admin/retained-work", "/gateway/admin/desktop-search", "/gateway/admin/maintenance", "/gateway/admin/startup", "/gateway/admin/dashboard", "/gateway/admin/settings", "/gateway/admin/engineering-admission"} or (
                path == '/gateway/admin/debug/export' and 'x-gateway-management' in headers):
            # A specific-interface listener is reached through that interface on
            # the same PC. The independent supervisor secret is still mandatory.
            server = scope.get("server") or ("", 0)
            client = scope.get("client") or ("", 0)
            local_control = local_peer or (client[0] == server[0] == self.config.host and self.config.host not in {"0.0.0.0", "::"})
            token = self.config.management_token
            forwarded = any(k.startswith("tailscale-") or k in {"forwarded", "x-forwarded-for", "x-forwarded-host", "origin", "cookie", "sec-fetch-site"} for k in headers)
            if not local_control or forwarded or not token or not hmac.compare_digest(headers.get("x-gateway-management", "").encode(), token.encode()):
                return None
            if paired:
                grant = control_grant(self.config, paired)
                if not grant:
                    return None
                scopes = {'chat', 'jobs', 'tools'}
                if grant['role'] == 'owner':
                    scopes.add('owner')
                if grant['role'] == 'owner' and grant['repositories'] != '[]':
                    scopes.add('engineering')
                return Principal(paired, frozenset(scopes))
            if mesh_manager:
                return Principal("local:3d-manager", frozenset({"chat", "tools"}))
            return Principal("local:manager", frozenset({"chat"}), True)
        if self.config.mode == "open_network":
            # A key-free shared listener does not authenticate an owner. Saved
            # engineering mutations require the separate paired grant or an
            # established authenticated local/trusted account.
            host = self.config.host
            peer = scope.get("client") or ("", 0)
            server = scope.get("server") or ("", 0)
            if (self.config.account_engineering and listener_accepts_overlay(host, server[0]) and overlay(peer[0])
                    and not any(k.startswith(("x-forwarded-", "tailscale-")) or k in {"forwarded", "origin", "cookie", "sec-fetch-site"} for k in headers)):
                account = await control_call(accounts.resolve, server[0], peer[0])
                if account:
                    return Principal(account, frozenset({"chat", "jobs", "tools", "engineering"}))
            return Principal("network:shared", frozenset({"chat", "jobs", "tools"}))
        if not local_peer:
            return None
        if self.config.legacy_bearer and headers.get("authorization", "").lower().startswith("bearer "):
            device = await control_call(self.store.authenticate, headers["authorization"][7:])
            return Principal(device, frozenset({"chat", "jobs", "tools"}), self.config.mode == "loopback") if device else None
        if self.config.mode == "loopback":
            # Forwarding headers on the direct listener are never identity proof.
            if any(k.startswith("tailscale-") or k in {"forwarded", "x-forwarded-for", "x-forwarded-host"} for k in headers):
                return None
            return Principal("local:single-user", frozenset({"chat", "jobs", "tools"}), True)
        grant = self.config.trusted_users.get(headers.get("tailscale-user-login", ""))
        if not grant:
            return None
        return Principal("tailnet:" + grant["principalId"], frozenset(grant["scopes"]))


def control_grant(config, principal):
    if not config.control_journal or not principal.startswith('paired:'):
        return None
    from desktop.control_store import retained_device_grant
    return retained_device_grant(config.control_journal, principal)


def account_authorized(config, principal):
    return (config.mode == 'open_network' and config.account_engineering and principal.startswith(ACCOUNT_PREFIX)
            and (overlay(config.host) or config.host in {'0.0.0.0', '::'}) and accounts.authorized(config.host, principal))


def principal_can_graph(config, principal, devices):
    """Recheck tools admission for a retained public-map indexing job."""
    if principal.startswith('paired:'):
        return control_grant(config, principal) is not None
    if config.mode == 'open_network':
        return principal == 'network:shared' or account_authorized(config, principal)
    if config.mode == 'loopback':
        return principal == 'local:single-user' or bool(config.legacy_bearer and any(row[0] == principal and not row[2] for row in devices.list_devices()))
    return any(principal == 'tailnet:' + grant['principalId'] and 'tools' in grant.get('scopes', []) for grant in config.trusted_users.values())


def principal_can_chat(config, principal, devices):
    """Revalidate a retained admission immediately before first execution."""
    if principal.startswith('paired:'):
        return control_grant(config, principal) is not None
    if config.mode == 'open_network':
        return principal == 'network:shared' or account_authorized(config, principal)
    if config.mode == 'loopback':
        return principal == 'local:single-user' or bool(config.legacy_bearer and any(row[0] == principal and not row[2] for row in devices.list_devices()))
    return any(principal == 'tailnet:' + grant['principalId'] and {'chat', 'tools'} <= set(grant.get('scopes', [])) for grant in config.trusted_users.values())


class Admission:
    def __init__(self, app, config, store=None):
        self.app, self.config, self.store = app, config, store or device_store
        self.resolver = PrincipalResolver(config, self.store)
        self.csrf_key = secrets.token_bytes(32)

    async def __call__(self, scope, receive, send):
        if scope["type"] == "lifespan":
            return await self.app(scope, receive, send)
        if scope["type"] != "http":
            if scope["type"] == "websocket":
                await send({"type": "websocket.close", "code": 1008})
            return  # WebSockets are not an admitted gateway surface.
        async def deny(code, status=403):
            await JSONResponse({"error": {"code": code}}, status_code=status, headers={"Cache-Control": "no-store", "X-Gateway-Admission-Error": code})(scope, receive, send)
        pairs = [(k.decode("latin1").lower(), v.decode("latin1")) for k, v in scope.get("headers", [])]
        sensitive = {"host", "origin", "authorization", "tailscale-user-login", "x-gateway-csrf", "x-gateway-management",
                     "x-nexus-execution-id", "x-nexus-local-only", "x-nexus-observation-key",
                     "x-melo-private-route", "x-gateway-profile-id", "x-gateway-profile-name-base64", "x-gateway-conversation-retention",
                     "x-gateway-installation-id", "x-gateway-principal-id", "idempotency-key", "x-gateway-control-principal"}
        if any(sum(k == name for k, _ in pairs) > 1 for name in sensitive):
            return await deny("duplicate_admission_header", 400)
        headers = dict(pairs)
        # A private dispatch can never be interpreted as an ordinary task, even
        # if the client posts to an old route or a proxy rewrites the path.
        if "x-melo-private-route" in headers and (scope.get("path") != "/gateway/privacy/inference" or scope.get("method", "") != "POST"):
            return await deny("PRIVACY_SERVICE_UNVERIFIED")
        if "x-nexus-local-only" in headers and (scope.get("path") not in {"/chat/completions", "/v1/chat/completions"} or scope.get("method", "") != "POST"):
            return await deny("EXECUTION_PRIVACY_BLOCKED")
        host = headers.get("host", "")
        # Open network mode accepts the actual destination IP plus explicitly
        # configured hostnames. Arbitrary DNS names would allow DNS rebinding.
        socket_host = False
        if self.config.mode == "open_network":
            try:
                authority = urlsplit("http://" + host)
                server = scope.get("server") or ("", 0)
                socket_host = bool(authority.hostname and
                    ipaddress.ip_address(authority.hostname) == ipaddress.ip_address(server[0]) and
                    (authority.port or 80) == server[1] and not authority.username and not authority.password and
                    not authority.path and not authority.query and not authority.fragment and
                    not any(c.isspace() or c in "\\@" for c in host))
            except ValueError:
                pass
        if host not in self.config.allowed_hosts and not socket_host:
            return await deny("invalid_host")
        origin = headers.get("origin")
        if origin is not None and origin not in self.config.allowed_origins:
            return await deny("invalid_origin")
        principal = await self.resolver.resolve(scope, headers)
        if principal is None:
            return await deny("transport_identity_required", 401)
        request_path = scope.get("path", "")
        path = request_path.removeprefix("/v1")
        if path.startswith("/gateway/admin/") or path.startswith("/gateway/mcp/restart/") or path == "/gateway/tools/refresh":
            if not principal.local_admin:
                return await deny("local_admin_required")
        engineering_path = path.startswith("/gateway/engineering/")
        public_map_path = self.config.public_repository_maps and (
            (path, scope.get("method", "")) in {('/gateway/engineering/capabilities', 'GET'), ('/gateway/engineering/graph', 'POST')})
        conversation_path = path in {'/gateway/conversations', '/gateway/saved-messages'} or path.startswith('/gateway/conversations/')
        metadata_write = path.startswith('/gateway/conversations/') and ((path.endswith('/metadata') and scope.get("method", "") == 'PATCH') or ('/bookmarks/' in path and scope.get("method", "") == 'PUT'))
        benchmark_path = path == '/gateway/benchmarks' or path.startswith('/gateway/benchmarks/')
        benchmark_write = (scope.get("method", "") == 'POST' and (path == '/gateway/benchmarks' or path.startswith('/gateway/benchmarks/') and path.endswith('/cancel'))) or (scope.get("method", "") == 'DELETE' and path.startswith('/gateway/benchmarks/') and len(path.strip('/').split('/')) == 3)
        catalog_path = path in {'/gateway/identity', '/gateway/job-catalog'} or path.startswith('/gateway/commands/')
        diagnostics_path = path in {"/gateway/debug/events", "/gateway/debug/export"}
        diagnostics_write = path == "/gateway/debug/events" and scope.get("method", "") == "POST"
        model_preparation_write = path == '/gateway/models/prepare' and scope.get("method", "") == 'POST'
        voice_read = path == '/gateway/voice/capabilities' and scope.get("method", "") in {'GET', 'HEAD'}
        voice_write = path in {'/gateway/voice/synthesize', '/gateway/voice/synthesize/stream', '/gateway/voice/cancel'} and scope.get("method", "") == 'POST'
        crawler = crawler_path(path, scope.get("method", ""))
        images = image_path(path, scope.get("method", ""))
        mesh = mesh_path(path, scope.get("method", ""))
        offline_tools = (self.config.mode == 'open_network' and principal.id == 'network:shared'
                         and path == '/gateway/tools/offline-plugins' and scope.get('method') in ('GET', 'POST')
                         and private_tool_peer(scope) is not None)
        if mesh and not verified_caller(principal):
            return await deny('verified_3d_identity_required')
        if images and not verified_caller(principal):
            return await deny('verified_image_identity_required')
        if crawler and not verified_caller(principal):
            return await deny('verified_crawler_identity_required')
        if engineering_path and not principal.engineering_allowed and not (public_map_path and 'tools' in principal.scopes):
            return await deny("engineering_scope_required")
        if self.config.mode in {"trusted_proxy", "open_network"} and not principal.local_admin:
            public_reads = {"/gateway/privacy/inference", "/models", "/gateway/capabilities", "/gateway/ready", "/gateway/live", "/gateway/v13", "/gateway/v14", "/gateway/v15", "/gateway/v16", "/gateway/v17", "/gateway/v18", "/gateway/connections", "/gateway/tools", "/gateway/session", "/gateway/dashboard", "/gateway/telemetry"}
            job_path = path == "/gateway/jobs" or path.startswith("/gateway/jobs/")
            if scope.get("method", "") in {"GET", "HEAD"}:
                landing_page = self.config.mode == "open_network" and request_path in LANDING_PATHS
                if not offline_tools and not mesh and not images and not crawler and not landing_page and path not in public_reads and not job_path and not engineering_path and not diagnostics_path and not conversation_path and not catalog_path and not benchmark_path and not voice_read:
                    return await deny("remote_surface_not_admitted")
            elif not offline_tools and not mesh and not images and not crawler and not engineering_path and not (conversation_path and path.endswith('/messages') and scope.get("method", "") == 'POST') and not metadata_write and not benchmark_write and not diagnostics_write and not model_preparation_write and not voice_write and path not in {"/chat/completions", "/gateway/privacy/inference"} and not (job_path and path.endswith("/cancel") and scope.get("method", "") == "POST"):
                return await deny("local_admin_required")
        inventory_page = path == '/gateway/dashboard' and any(
            key in {'inventory_page_size', 'inventory_cursor'} for key in QueryParams(scope.get('query_string', b'')))
        required = "engineering" if engineering_path and not principal.local_admin else "jobs" if path.startswith("/gateway/jobs") or conversation_path or catalog_path or benchmark_path else "tools" if inventory_page or path.startswith(("/gateway/tools", "/gateway/mcp", "/tools")) else "chat"
        if public_map_path and not principal.engineering_allowed:
            required = 'tools'
        granted = required in principal.scopes or diagnostics_path and 'diagnostics' in principal.scopes
        if conversation_path or catalog_path:
            granted = bool(principal.scopes) if path == '/gateway/identity' else principal.local_admin or bool(principal.scopes & {'jobs', 'engineering'})
            if scope.get("method", "") == 'POST':
                granted = principal.local_admin or 'engineering' in principal.scopes
        if not granted:
            return await deny("scope_not_granted")
        # The retained runtime can select PC tools automatically. A limited user
        # cannot use chat until a separately tested tool-free runtime is available.
        if (path == "/chat/completions" or model_preparation_write) and "tools" not in principal.scopes:
            return await deny("tool_scope_required_for_runtime")
        csrf = hmac.new(self.csrf_key, principal.id.encode(), hashlib.sha256).hexdigest()
        if scope.get("method", "") not in {"GET", "HEAD", "OPTIONS"} and (origin is not None or "cookie" in headers or "sec-fetch-site" in headers):
            if not hmac.compare_digest(headers.get("x-gateway-csrf", ""), csrf):
                return await deny("browser_csrf_required")
        if path == "/gateway/session" and scope.get("method", "") == "GET":
            return await JSONResponse({"csrfToken": csrf}, headers={"Cache-Control": "no-store"})(scope, receive, send)
        parts = path.strip("/").split("/")
        if len(parts) >= 3 and parts[:2] == ["gateway", "jobs"] and not await control_call(self.store.owns, parts[2], principal.id):
            return await deny("unknown_job", 404)
        scope.setdefault("state", {})["principal"] = principal
        if request_path == "/gateway/privacy/inference":
            async def private_chat_authorized():
                current = await self.resolver.resolve(scope, headers)
                return current is not None and current.id == principal.id and "chat" in current.scopes
            scope["state"]["private_chat_authorized"] = private_chat_authorized
        marker = current_device.set(principal.id)
        async def private_send(message):
            if message["type"] == "http.response.start":
                message["headers"] = [(k, v) for k, v in message.get("headers", []) if k.lower() != b"cache-control"] + [(b"cache-control", b"no-store")]
            await send(message)
        try:
            await self.app(scope, receive, private_send)
        finally:
            current_device.reset(marker)
