"""v14 composition root over the characterized v13 execution engine."""
import argparse
import os
import sys
import re
import asyncio
import uuid
import json
import sqlite3
import copy
import hashlib
import time
import importlib.metadata
from pathlib import Path

from v14 import VERSION
from v14.config import Config
from v14.package import validate_package

config = Config.from_env()
# Validate even direct gateway_v14 imports; do not trust a version label.
manifest = validate_package(Path(__file__).parent)


def build_identity():
    build = {'sourceCommit': manifest['sourceCommit'], 'manifestVersion': 1, 'status': 'development'}
    if getattr(sys, 'frozen', False):
        packaged = json.loads((Path(__file__).parent / 'build-info.json').read_text(encoding='utf-8'))
        if not re.fullmatch('[a-f0-9]{40}', packaged.get('sourceCommit', '')):
            raise ValueError('Invalid build provenance')
        build.update(packaged)
        build['status'] = 'packaged'
    return build


import gateway_v13 as runtime
from fastapi import FastAPI, HTTPException, Request
from starlette.datastructures import Headers
from fastapi.responses import JSONResponse, Response, StreamingResponse
from v14.identity import Admission, principal_can_chat, principal_can_graph
from v14.gateway_automatic import scoped_capabilities, verified_caller, telemetry_caller
from v14.research import run_searches
from v14.jobs import install_terminal_guard, migrate_legacy_owner, TERMINAL, DurableCommitError
from v14.errors import GatewayFailure
from v14.deadlines import request_deadline
from v14.actions import IdempotencyConflict, IdempotencyExpired
from v14.events import replay_snapshot
from v14.memory import apply_client_recall
from v14.tools import install_exact_routing
from v14.github import install_github_fast_path
from v14.batch import install_batch
from v14.catalog import install_catalog_cache
from v14.browser import BOOTSTRAP_PATH, LANDING_PATHS, gateway_landing, install_browser_proxy
from v14.service import ServiceState, LoadGuard
from v14.state_lock import state_to_thread
from v14.activity import ActivityTracker, ActivityMiddleware, desktop_snapshot, client_snapshot
from v14.mcp import install_mcp_resilience
from v14.tool_gate import confirm_from_request
from v14.signed_mcp_manifest import install_signed_manifests
from v14.health import readiness, diagnostics
from v14.backend_observation import model_response, backend_root
from v14.debug import DebugLogStore, DebugMiddleware, lifecycle as debug_lifecycle, install_routes as install_debug_routes
from v14.journal import backup_database
from v14.engineering import EngineeringStore, EngineeringService, principal_authorized
from gateway_security import device_store
from v14.engineering_backend import GitHubEngineeringBackend
from v14.engineering_routes import install_engineering_routes
from v14.usage import install_usage
from v14.execution_telemetry import ExecutionTelemetry, execution_id, ID_HEADER, LOCAL_HEADER, OBSERVATION_HEADER
from v14.conversations import admission_context, ConversationConflict, QueueFull, FEATURES
from v14.operator_schedule import schedule_lifespan
from v14.job_catalog import install_routes as install_conversation_routes
from v14.private_inference import install_private_inference
from v14.profile_metadata import profile_metadata
from v14.conversation_policy import conversation_retention, verify_mutation_identity, MUTATION_IDENTITY_HEADERS, ORDINARY_RETENTION_POLICY
from v14.execution_binding import ExecutionBindingError, configured_route, fingerprint
from v14.model_preparation_routes import ModelPreparationService, install_model_preparation_routes
from benchmarks.service import BenchmarkService, install_benchmark_routes
from v14.voice import VoiceService, install_voice_routes
from v14.crawler_routes import install_crawler_routes
from v14.image_routes import install_image_routes
from v14.mesh_routes import install_mesh_routes
from v14.unreal_routes import install_unreal_routes
from v14.identity import control_grant
from v14.web_intelligence_routes import install_web_intelligence

runtime.GATEWAY_VERSION = VERSION
runtime.AUTO_MEMORY_RETRIEVE = False
runtime.AUTO_MEMORY_STORE = False
runtime.AUTO_LEARN_FROM_TOOL_RESULTS = False
runtime.MEMORY_BEHAVIOR_PROMPT = "Personal memory is client-authoritative. Do not invent recalled facts or store a competing vault."
runtime.run_searches = run_searches
runtime.gateway_replay_snapshot = replay_snapshot
install_terminal_guard(runtime)
_old_config = runtime.load_mcp_config


def approved_mcp_config():
    # Preserve the config file and Angruvadal data for rollback. PC memory has
    # no authority handshake yet, so exclude known memory servers in v14.
    root = os.getenv('GATEWAY_DESKTOP_ROOT')
    if (root and os.getenv('GATEWAY_DESKTOP_MANAGED') == '1'
            and runtime.MCP_CONFIG_PATH.resolve() == (Path(root) / 'data' / 'mcp.json').resolve()):
        from desktop.addons import _open
        document, _, protected = _open(runtime.MCP_CONFIG_PATH)
        if not protected:
            raise ValueError('Restart Gateway to protect the changed managed add-on file')
        configured = {name: item for name, item in document['mcpServers'].items()
                      if name in runtime.ALLOWED_MCP_SERVERS and not item.get('disabled')}
    else:
        configured = _old_config()
    return {name: value for name, value in configured.items() if not runtime.is_memory_tool_name(name) and "memory" not in name.lower()}



runtime.load_mcp_config = approved_mcp_config
install_signed_manifests(runtime)
install_catalog_cache(runtime)
install_exact_routing(runtime)
install_mcp_resilience(runtime)
install_browser_proxy(runtime, config)
install_github_fast_path(runtime)
install_batch(runtime)
install_usage(runtime)
service = ServiceState(config.max_workers)
service.install(runtime)
telemetry = ExecutionTelemetry(runtime, service)
runtime.process_chat_payload = telemetry.wrap(runtime.process_chat_payload)
runtime.gateway_service = service
service.authorized = lambda principal: principal_can_chat(config, principal, runtime.device_store)
activity = ActivityTracker(os.getenv("GATEWAY_ACTIVITY_STATE"))
activity.install_tools(runtime)
engineering_store = EngineeringStore(runtime)
engineering_backend = GitHubEngineeringBackend(runtime)
if runtime.GATEWAY_DURABLE_JOBS:
    from v14.github_api_governor import DurableGitHubCooldowns, GitHubApiGovernor
    engineering_backend.github_governor = GitHubApiGovernor(cooldowns=DurableGitHubCooldowns(engineering_store.tx))
engineering = EngineeringService(engineering_store, engineering_backend,
                                 public_repository_maps=config.public_repository_maps)
runtime.gateway_engineering = engineering
engineering.authorized = lambda job: principal_authorized(config, job['principal'], device_store)
engineering.graph.authorized = lambda principal: principal_authorized(config, principal, device_store)
if engineering.public_graph is not None:
    engineering.public_graph.authorized = lambda principal: config.public_repository_maps and principal_can_graph(config, principal, device_store)
engineering.backend.cancelled = lambda job_id: (engineering.store.get(job_id) or {}).get('state') in {'CANCELLED', 'CANCELLING'}
from v14.code_graph.tools import install_graph_tool
install_graph_tool(runtime, engineering, lambda principal: principal_authorized(config, principal, device_store))
debug_log = DebugLogStore(os.getenv("GATEWAY_DEBUG_LOG") or str(Path(runtime.GATEWAY_JOB_DB_PATH).with_name("gateway-debug.jsonl")),
                          enabled=os.getenv("GATEWAY_DEBUG_MODE", "false").lower() == "true")
runtime.gateway_debug = debug_log
from v14.diagnostic_support import engineering_inventory
debug_log.support_inventory = lambda principal, session: engineering_inventory(engineering, principal, session)
try:
    diagnostic_route = configured_route(runtime, str(getattr(runtime, 'GATEWAY_INFERENCE_PROVIDER', None) or os.getenv('GATEWAY_INFERENCE_PROVIDER') or 'LLAMA').upper())
except ExecutionBindingError:
    diagnostic_route = {'runtime_config_revision': fingerprint({'invalid_backend': runtime.LLAMA_BASE}),
                        'endpoint_identity': fingerprint(runtime.LLAMA_BASE), 'provider_kind': None}
debug_log.configure_identity(gatewayVersion=VERSION, sourceCommit=build_identity()['sourceCommit'],
                             buildStatus=build_identity()['status'],
                             manifestDigest=hashlib.sha256((Path(__file__).parent / 'manifest-v14.json').read_bytes()).hexdigest(),
                             instanceId=service.instance_id, backendType=diagnostic_route['provider_kind'],
                             backendIdentity=diagnostic_route['endpoint_identity'],
                             configurationFingerprint=fingerprint({'backend': diagnostic_route['runtime_config_revision'],
                                                                   'mode': config.mode, 'durableJobs': runtime.GATEWAY_DURABLE_JOBS}),
                             startupReason=os.getenv('GATEWAY_STARTUP_REASON', 'process_start'))
model_preparation = ModelPreparationService(engineering.capabilities)
runtime.gateway_model_preparation = model_preparation
benchmarks = BenchmarkService(runtime, engineering)
runtime.gateway_benchmarks = benchmarks
voice = VoiceService.from_env()
owned_services = voice.lifecycle(schedule_lifespan(benchmarks.lifecycle(model_preparation.lifecycle(
    debug_lifecycle(debug_log, engineering.lifecycle(service.lifespan(runtime, config.shutdown_grace)), state=service))),
    os.getenv("GATEWAY_DESKTOP_ROOT"), runtime.GATEWAY_JOB_DB_PATH, state=service))
app = FastAPI(title="Private Gateway 17", version=VERSION, lifespan=service.ownership_lifespan(runtime, owned_services),
              docs_url="/gateway/docs", openapi_url="/gateway/openapi.json")
app.add_middleware(LoadGuard, config=config, state=service)
app.add_middleware(ActivityMiddleware, tracker=activity)
app.add_middleware(Admission, config=config)
app.add_middleware(DebugMiddleware, store=debug_log, instance_id=service.instance_id)
install_private_inference(app, runtime)
install_crawler_routes(app, runtime, engineering_store.tx,
                       lambda principal: principal_can_chat(config, principal, runtime.device_store))
install_web_intelligence(app, runtime, engineering_store.tx,
                         lambda principal: principal_can_chat(config, principal, runtime.device_store))
install_debug_routes(app, debug_log, state=service)
install_engineering_routes(app, engineering)
install_conversation_routes(app, runtime.gateway_conversations, engineering, service, lambda: runtime.device_store)
install_model_preparation_routes(app, model_preparation, runtime.gateway_conversations.gateway_id)
install_benchmark_routes(app, benchmarks)
install_voice_routes(app, voice)


def image_authorized(principal):
    if principal.startswith('paired:'):
        return (control_grant(config, principal) or {}).get('role') == 'owner'
    return principal != 'network:shared' and principal_can_chat(config, principal, runtime.device_store)


if config.mode == 'open_network' and os.getenv('GATEWAY_DESKTOP_ROOT'):
    from desktop.gateway_plugins import install_offline_tools
    install_offline_tools(app, config, os.environ['GATEWAY_DESKTOP_ROOT'], runtime.gateway_conversations.gateway_id)
install_image_routes(app, runtime, lambda principal: (config.mode == "open_network" and principal.startswith("network:image:")) or image_authorized(principal))
install_mesh_routes(app, runtime, lambda principal: principal == 'local:3d-manager' or
    (config.mode == 'open_network' and principal.startswith('network:mesh:')) or image_authorized(principal))
install_unreal_routes(app, runtime, lambda principal: principal == 'local:3d-manager' or (
    principal.startswith('paired:') and image_authorized(principal)))
from v14.maintenance import install_maintenance
install_maintenance(app, runtime, service, engineering)
from v14.control_settings import install_control_settings
install_control_settings(app, runtime, service, engineering, config)
runtime.gateway_marketplace_root = getattr(app.state, 'connected_settings_root', None)


@app.get("/gateway/admin/dashboard")
async def dashboard_snapshot():
    snapshot = await state_to_thread(service, desktop_snapshot, runtime, service, activity)
    snapshot['recentInference'] = telemetry.desktop_summary()
    return snapshot


@app.get("/gateway/dashboard")
@app.get("/v1/gateway/dashboard")
async def mobile_dashboard_snapshot(request: Request, inventory_page_size: int | None = None, inventory_cursor: str | None = None, inventory_preview: bool = False, inventory_contracts: bool = False):
    principal = request.state.principal
    if inventory_page_size is not None or inventory_cursor is not None:
        if 'tools' not in principal.scopes:
            raise HTTPException(403, 'Tool discovery requires the tools scope.')
        from v14.capability_inventory import capability_inventory, InventoryChanged
        try:
            page = await state_to_thread(service, capability_inventory, runtime, activity, principal.id,
                                           page_size=inventory_page_size, cursor=inventory_cursor, include_contracts=inventory_contracts)
        except InventoryChanged as error:
            raise HTTPException(409, str(error)) from error
        except ValueError as error:
            raise HTTPException(400, str(error)) from error
        return {'capabilityInventory': page}
    return await state_to_thread(service, client_snapshot, runtime, service, activity, principal, device_store, inventory_preview=inventory_preview)


@app.get("/gateway/telemetry")
@app.get("/v1/gateway/telemetry")
async def execution_telemetry(request: Request):
    principal = request.state.principal
    if not telemetry_caller(principal):
        raise HTTPException(403, 'Chat and tool access are required.')
    try:
        trace = execution_id(request.headers)
        return await state_to_thread(service, telemetry.snapshot, principal.id, trace,
                                     request.client.host if request.client else None,
                                     request.headers.get(OBSERVATION_HEADER))
    except ExecutionBindingError as error:
        return JSONResponse({'error': error.error_payload()}, status_code=error.status)
    except (OSError, sqlite3.Error, DurableCommitError):
        raise HTTPException(503, 'The Gateway installation identity is unavailable.') from None


@app.post("/v1/chat/completions")
@app.post("/chat/completions")
async def chat(request: Request):
    payload = None
    context_token = None
    stage = "request_validation"
    request_id = request.headers.get("x-request-id") or uuid.uuid4().hex
    def rejected(code, message, status=400, retryable=False, details=None):
        source = getattr(request, "_json", payload)
        source = source if isinstance(source, dict) else {}
        job_id = request.headers.get("x-gateway-job-id") or source.get("gateway_job_id") or source.get("_gateway_job_id")
        error = {"code": code, "failureCode": code, "message": message,
                 "retryable": retryable, "failed_stage": stage,
                 "dispatch_state": "not_dispatched" if stage != "model_execution" else "unknown",
                 **(details or {})}
        if isinstance(job_id, str) and len(job_id) <= 256:
            error["job_id"] = job_id
        if request_id and len(request_id) <= 256:
            error["request_id"] = request_id
        return JSONResponse({"error": error}, status_code=status)

    async def recorded_rejection(error, status):
        from v14.generation_outcomes import rejected_generation
        return await rejected_generation(runtime, admission_context.get() if context_token is not None else None, error, status)
    try:
        payload = await request.json()
        if (isinstance(payload, dict) and not payload.get('model') and ID_HEADER not in request.headers
                and getattr(runtime, 'gateway_default_model', '')):
            payload['model'] = runtime.gateway_default_model
        runtime.validate_chat_request(payload)
        verify_mutation_identity(request.headers, request.state.principal.id, runtime.gateway_conversations.gateway_id)
        presentation = profile_metadata(request.headers)
        retention = conversation_retention(payload, request.headers, presentation)
        request.state.gateway_conversation_retention = retention
        supplied_profile = (payload.get('gateway') or {}).get('profile_id')
        if supplied_profile and presentation['profile_id'] and supplied_profile != presentation['profile_id']:
            raise ConversationConflict('Conflicting original profile identities')
        confirm_from_request(request.state.principal.id, payload)
        stage = "run_control_validation"
        try:
            request_deadline(payload)
        except ValueError:
            return JSONResponse({"error": {"code": "invalid_v14_request", "failureCode": "invalid_request",
                                             "message": "The gateway run-control fields are unsupported or invalid.", "retryable": False}}, status_code=400)
        if (payload.get('gateway') or {}).get('exclusive_execution') is not None:
            from v14.exclusive_contract import admit as exclusive_admit
            exclusive_admit(payload, request.state.principal.id,
                            runtime.gateway_conversations.gateway_id() if runtime.GATEWAY_DURABLE_JOBS else None,
                            durable=bool(runtime.GATEWAY_DURABLE_JOBS and runtime.durable_job_initialized),
                            can_chat=verified_caller(request.state.principal) and principal_can_chat(config, request.state.principal.id, device_store),
                            runtime=runtime)
        stage = "recall_preparation"
        request._json = apply_client_recall(payload, runtime.LLAMA_BASE)
        trace = telemetry.bind(request.headers, request._json, request.state.principal, request.client.host if request.client else None)
        if trace:
            try:
                installation = await state_to_thread(service, telemetry.installation, request.state.principal.id)
            except (OSError, sqlite3.Error, DurableCommitError):
                return rejected("EXECUTION_IDENTITY_UNAVAILABLE", "Gateway installation identity is unavailable.", 503)
        stage = "job_admission"
        metadata = payload.get('gateway') or {}
        command_id = metadata.get('command_id') or request.headers.get('idempotency-key') or request_id
        if metadata.get('command_id') and metadata.get('store_conversation') is not False:
            # The existing durable request ledger coalesces lost-response retries.
            # The client gives each tool-continuation segment its own command ID.
            supplied = request.headers.get('idempotency-key')
            if supplied and supplied != command_id:
                raise ConversationConflict('Conflicting command and idempotency identities')
            request.scope['headers'] = [(key, value) for key, value in request.scope.get('headers', []) if key.lower() != b'idempotency-key'] + [(b'idempotency-key', command_id.encode())]
            request._headers = Headers(scope=request.scope)
        context_token = admission_context.set({'principal': request.state.principal.id, 'command_id': command_id,
                                               'payload': copy.deepcopy(request._json), 'profile': presentation, 'retention': retention})
        response = await runtime.chat_completions(request)
        if isinstance(response, StreamingResponse):
            # Registration happens before the first keepalive. Prime it here,
            # while a failed journal commit can still return an HTTP 503.
            iterator = response.body_iterator
            first = await anext(iterator)
            async def admitted_stream():
                try:
                    yield first
                    async for chunk in iterator:
                        yield chunk
                finally:
                    await iterator.aclose()
            response.body_iterator = admitted_stream()
        if trace:
            response.headers['X-Nexus-Gateway-ID'] = installation
        job_id = response.headers.get('x-gateway-job-id')
        with runtime.job_registry_lock:
            job = runtime.job_registry.get(job_id) or {}
            if job.get('gateway_id'):
                response.headers['X-Gateway-ID'] = job['gateway_id']
                response.headers['X-Gateway-Principal-ID'] = job['principal_id']
                response.headers['X-Gateway-Conversation-ID'] = job['conversation_id']
                response.headers['X-Gateway-Command-ID'] = command_id
            if job.get('detach_safe') is True and job.get('execution_mode') == 'GATEWAY_EXCLUSIVE':
                response.headers['X-Gateway-Execution-Mode'] = 'GATEWAY_EXCLUSIVE'
                response.headers['X-Gateway-Policy-Hash'] = job['policy_hash']
            response.headers['X-Gateway-Detach-Safe'] = 'true' if (job.get('_durable_background_admitted') or job.get('execution_mode') == 'GATEWAY_EXCLUSIVE' and job.get('detach_safe') is True) and not job.get('_ephemeral') else 'false'
        response.headers['Access-Control-Expose-Headers'] = response.headers.get('Access-Control-Expose-Headers', '') + ', X-Gateway-ID, X-Gateway-Principal-ID, X-Gateway-Conversation-ID, X-Gateway-Command-ID, X-Gateway-Detach-Safe, X-Gateway-Execution-Mode, X-Gateway-Policy-Hash, X-Nexus-Gateway-ID'
        return response
    except ExecutionBindingError as error:
        response = rejected(error.code, str(error), error.status)
        return await recorded_rejection(json.loads(response.body)['error'], error.status)
    except QueueFull as error:
        return await recorded_rejection(dict(error.payload(), dispatch_state='not_dispatched'), 429)
    except ConversationConflict as error:
        return await recorded_rejection(error.error_payload(), 409)
    except DurableCommitError:
        return JSONResponse({"error": {"code": "durable_commit_failed", "failureCode": "persistence_failed",
                                         "message": "The gateway could not durably commit this run.", "retryable": True}}, status_code=503)
    except GatewayFailure as exc:
        return JSONResponse(exc.payload(), status_code=exc.status_code)
    except IdempotencyConflict as exc:
        return JSONResponse({"error": {"code": "idempotency_conflict", "failureCode": "invalid_request",
                                         "message": str(exc), "retryable": False}}, status_code=409)
    except IdempotencyExpired as exc:
        return JSONResponse({"error": {"code": "idempotency_expired", "failureCode": "invalid_request",
                                         "message": str(exc), "retryable": False}}, status_code=409)
    except PermissionError:
        return JSONResponse({"error": {"code": "principal_or_destination_denied", "failureCode": "permission_denied",
                                         "message": "The gateway principal is not permitted to run this request.", "retryable": False}}, status_code=403)
    except runtime.GatewayContractError as exc:
        # These contract messages describe schema/state, never request content.
        # Keep the code/status so clients do not retry deterministic rejection.
        if exc.code == "context_capacity_unverified":
            stage = "context_admission"
        elif exc.status >= 500:
            stage = "model_execution"
        elif exc.code.startswith(("client_tool_", "terminal_job_")):
            stage = "tool_continuation"
        response = rejected(exc.code, str(exc), exc.status, details=exc.details)
        if exc.status in {400, 403, 409, 412, 422, 429}:
            return await recorded_rejection(json.loads(response.body)['error'], exc.status)
        return response
    except ValueError:
        # Unknown exception text may contain prompt content. Preserve location and
        # identifiers without exposing raw input or misclassifying it as verification.
        return rejected("invalid_v14_request", "The gateway rejected the request during " + stage + ". Correct the request before retrying.")
    finally:
        if context_token is not None:
            admission_context.reset(context_token)


@app.post("/gateway/jobs/{job_id}/cancel")
@app.post("/v1/gateway/jobs/{job_id}/cancel")
def cancel(job_id: str, request: Request):
    try:
        verify_mutation_identity(request.headers, request.state.principal.id, runtime.gateway_conversations.gateway_id)
    except ExecutionBindingError as error:
        return JSONResponse({'error': {'code': error.code, 'message': str(error), 'retryable': False}}, status_code=error.status)
    runtime.ensure_gateway_job_loaded(job_id)
    with runtime.job_registry_lock:
        job = runtime.job_registry.get(job_id)
        if job and job.get("status") in TERMINAL:
            canceled = job["status"] in {"cancelled", "canceled"}
            return {"job_id": job_id, "canceled": canceled, "cancellationRequested": False,
                    "cancellationOutcome": "confirmed" if canceled else "not_canceled",
                    "status": job["status"], "message": "Job already terminal"}
        try:
            return runtime.cancel_gateway_job(job_id)
        except HTTPException as error:
            if not job or error.status_code != 409 or error.detail != 'Job cannot be cancelled':
                raise
            # An observed but detached worker cannot acknowledge a stop. Retain its state.
            return JSONResponse({'job_id': job_id, 'status': job.get('status'), 'canceled': False,
                                 'cancellationRequested': False, 'cancellationOutcome': 'unavailable',
                                 'reasonCode': 'GATEWAY_JOB_UNAVAILABLE', 'cancelReason': 'no_live_cancel_handle',
                                 'detail': 'Job cannot be cancelled'}, status_code=409)


def capabilities(model=""):
    build = build_identity()
    result = runtime.gateway_capabilities()
    diagnostic_snapshot = debug_log.snapshot()
    gateway_id = None
    if runtime.GATEWAY_DURABLE_JOBS:
        try:
            gateway_id = runtime.gateway_conversations.gateway_id()
        except (DurableCommitError, sqlite3.Error, OSError, ValueError):
            pass
    result.update({"gatewayVersion": VERSION, "contractVersion": 1,
                   "build": build,
                   "accepted_request_headers": [ID_HEADER, LOCAL_HEADER, OBSERVATION_HEADER, "X-Gateway-Job-ID", "X-Gateway-Performance-Profile", "X-Gateway-Slot-Pinning", "X-Gateway-Slot-Count", "X-Gateway-Cache-Prompt", "X-Gateway-Cache-Reuse", "X-Gateway-Reasoning-Effort", "X-Gateway-Tool-Optimization", "X-Gateway-Tool-Surface-Limit", "X-Gateway-Stable-Tool-Surface", "X-Gateway-Intermediate-Max-Tokens", "X-Gateway-Soft-Synthesis-Round", "X-Gateway-Result-Char-Limit", "X-Gateway-Delegated-Worker", "X-Gateway-Allow-Local-Tools", "X-Gateway-Request-Role", "X-Gateway-Attempt-ID", "X-Gateway-Client-Diagnostics", "X-Gateway-Diagnostic-Session", "X-Gateway-Diagnostic-Started", "traceparent"],
                   "auth": {"mode": config.mode, "apiKeyRequired": False, "legacyBearerEnabled": config.legacy_bearer},
                   "desktop": {"managed": bool(config.management_token), "maintenanceProtocol": 1,
                               "stateSchema": 1, "updateAuthority": "local-manager", "idleUpdates": True},
                   "identityScope": "shared-network" if config.mode == "open_network" else "user" if config.mode == "trusted_proxy" else "local-machine",
                   "diagnostics": {key: diagnostic_snapshot.get(key) for key in ("protocolVersion", "clientMetadata", "bidirectionalEvents", "retainedLineLimit", "recordByteLimit", "debugEnabled", "storageReady", "storageChecked")},
                   "instanceId": service.instance_id, "gateway_id": gateway_id, "gatewayId": gateway_id,
                   "mutationIdentityPreconditions": MUTATION_IDENTITY_HEADERS,
                   "ordinaryConversationRetention": ORDINARY_RETENTION_POLICY,
                   "memory": {"authority": "client", "protocolVersion": 1, "workspaceAdapterEnabled": False},
                   "supportedMcpEras": ["legacy", "2026-07-28"], "eventVersions": [runtime.GATEWAY_PROGRESS_PROTOCOL],
                   "mcpTransportAdapters": {"stdio": ["legacy", "2026-07-28"], "streamableHttp": [], "continuationCapabilities": []},
                   "contracts": {
                       "gatewayProgress": [runtime.GATEWAY_PROGRESS_PROTOCOL],
                       "gatewayDashboard": ["gptmobile.gateway.dashboard.v1"],
                       "toolArguments": ["gptmobile.tool-arguments.v1"]
                   },
                   "features": dict(result["features"], keyFreePrivateAccess=config.mode != "open_network", keyFreeNetworkAccess=config.mode == "open_network", deterministicSearch=True,
                                    structuredSearch=True, terminalStateProtection=True, memory_novelty_filter=False, structuredEvidence=False, mcpFacade=False,
                                    modernMcp=True, clientMemoryAuthority=True, packageValidation=True,
                                    validatedToolArguments=True, githubClientOwnedFastPath=True,
                                    githubImmutableReadCache=True, githubPerformanceMetrics=True, intelligentToolBatch=True, mobileDashboard=True,
                                    batchDependencies=True, batchDurableReceipts=True, durableEngineeringJobs=gateway_id is not None,
                                    shaBoundMergeApproval=True, engineeringSupervisor=True, repositoryCodeGraph=True,
                                    loopbackBrowserCsrf=config.mode == "loopback", boundedAdmission=True,
                                    versionedJournal=True, mcpCircuitBreakers=True, supervisedShutdown=True,
                                    selectedModelLimits=True, model_preparation_v1=True,
                                    queued_model_lifecycle_v1=gateway_id is not None,
                                    mutation_identity_preconditions_v1=True,
                                    retrieval_local_only=True,
                                    copilot_cloud_tasks_v1=gateway_id is not None,
                                    ordinary_conversation_retention_v1=True, gateway_reasoning_v2=gateway_id is not None, durable_benchmarks_v1=gateway_id is not None, **{key: gateway_id is not None for key in FEATURES})})
    result['accepted_request_headers'].extend(['X-Gateway-Profile-ID', 'X-Gateway-Profile-Name-Base64', 'X-Gateway-Conversation-Retention', *MUTATION_IDENTITY_HEADERS])
    result['endpoints'].update(identity='/gateway/identity', job_catalog='/gateway/job-catalog', conversations='/gateway/conversations', conversation_messages='/gateway/conversations/{conversation_id}/messages', command='/gateway/commands/{command_id}', model_prepare='/gateway/models/prepare', conversation_metadata='/gateway/conversations/{conversation_id}/metadata', saved_messages='/gateway/saved-messages', message_bookmark='/gateway/conversations/{conversation_id}/bookmarks/{message_id}', benchmarks='/gateway/benchmarks')
    result['endpoints'].update(copilot_capabilities='/gateway/engineering/copilot/capabilities', copilot_tasks='/gateway/engineering/copilot/tasks', copilot_task='/gateway/engineering/copilot/tasks/{task_id}')
    result['headers'].update(gateway_id='X-Gateway-ID', principal_id='X-Gateway-Principal-ID', conversation_id='X-Gateway-Conversation-ID', command_id='X-Gateway-Command-ID', detach_safe='X-Gateway-Detach-Safe')
    result['contracts'].update(gatewayJobCatalog=['gptmobile.gateway.job-catalog.v1'], gatewayConversations=['gptmobile.gateway.conversations.v1'])
    result['contracts']['modelPreparation'] = ['gptmobile.gateway.model-preparation.v1']
    result['contracts']['conversationMetadata'] = ['gptmobile.gateway.conversation-metadata.v1']
    result['contracts']['benchmarks'] = ['gateway.benchmark.v1']
    # Private capabilities are projected after verifying the caller.
    result['contracts']['exclusiveText'] = ['gptmobile.gateway.exclusive-text.v2'] if gateway_id and config.mode != 'open_network' else []
    result['contracts']['exclusiveTools'] = ['gptmobile.gateway.exclusive-tools.v3'] if gateway_id and config.mode != 'open_network' else []
    # Phone controls have a separate authenticated TLS listener. Publishing its
    # existence never gives the legacy/shared-network principal an owner grant.
    try:
        root = os.environ.get('GATEWAY_DESKTOP_ROOT')
        status = json.loads((Path(root) / 'status.json').read_text(encoding='utf-8')) if root else {}
        control = status.get('phoneControls', {})
        enabled = control.get('enabled') is True and time.time() - status.get('updatedAt', 0) <= 30
    except (OSError, ValueError, TypeError):
        control, enabled = {}, False
    result['features']['controlSettings.v1'] = enabled
    result['controlSettings'] = {'protocol': 'controlSettings.v1', 'enabled': enabled,
                                 'endpoint': control.get('endpoint') if enabled else None,
                                 'pairing_required': True}
    if model:
        result['selectedModel'] = engineering.capabilities.selected_model(model)
        model_preparation.observe_loaded(model, result['selectedModel'])
    return result


@app.get("/gateway/capabilities")
@app.get("/v1/gateway/capabilities")
async def v14_capabilities(request: Request, model: str = ""):
    if len(model) > 512 or model != model.strip() or any(ord(c) < 32 for c in model):
        return JSONResponse({'error': {'code': 'invalid_model_identifier'}}, status_code=400)
    # Capability preflight must remain responsive while unrelated state work
    # occupies the default asyncio executor. A timed-out observer cannot retire
    # a still-running physical read or free its lane permit.
    try:
        result = await asyncio.wait_for(service.capability_reads.call_state(service, capabilities, model), timeout=2.0)
    except asyncio.TimeoutError:
        return JSONResponse({"error": {"code": "capability_read_busy", "retryable": True}},
                            status_code=503, headers={"Retry-After": "5"})
    return scoped_capabilities(result, request.state.principal, runtime)


@app.get("/gateway/v18")
@app.get("/v1/gateway/v18")
@app.get("/gateway/v17")
@app.get("/v1/gateway/v17")
@app.get("/gateway/v16")
@app.get("/v1/gateway/v16")
@app.get("/gateway/v15")
@app.get("/v1/gateway/v15")
@app.get("/gateway/v14")
@app.get("/v1/gateway/v14")
def v14_contract(request: Request):
    return scoped_capabilities(capabilities(), request.state.principal, runtime)


@app.get("/gateway/ready")
@app.get("/v1/gateway/ready")
async def ready(model: str = "", required_tools: str = ""):
    if len(model) > 512:
        return JSONResponse({"error": {"code": "invalid_model_identifier"}}, status_code=400)
    required = required_tools.split(',') if required_tools else []
    if len(required) > 64 or any(not re.fullmatch(r'[A-Za-z0-9_-]{1,128}', name) for name in required):
        return JSONResponse({'error': {'code': 'invalid_required_tools'}}, status_code=400)
    result = await state_to_thread(service, readiness, runtime, service, model)
    if required:
        result['taskReadiness'] = runtime.gateway_catalogue.task_readiness(required)
        if not result['taskReadiness']['ready']:
            result['ready'] = False
            result['reasonCode'] = 'REQUIRED_TOOLS_UNAVAILABLE'
            result['retryable'] = result.get('retryable', False) or result['taskReadiness']['retryable']
    # HTTP readiness describes the Gateway. The body separately reports
    # inference readiness, including missing or sleeping selected models.
    # Explicit tool requirements remain part of the requested readiness check.
    tools_ready = not required or result.get('taskReadiness', {}).get('ready') is True
    return JSONResponse(result, status_code=200 if result.get('gatewayReady') and tools_ready else 503)


@app.get('/models')
@app.get('/v1/models')
async def observed_models():
    status, body = await state_to_thread(service, model_response, runtime)
    return JSONResponse(body, status_code=status, headers={'Cache-Control': 'no-store'})


@app.get('/gateway/live')
@app.get('/v1/gateway/live')
def live():
    return {'live': True, 'version': VERSION, 'instanceId': service.instance_id, 'draining': service.snapshot()['draining']}


@app.post('/gateway/admin/desktop-search')
def desktop_search(payload: dict):
    from gateway_multisearch import search_shape
    from v14.research import desktop_sources
    query = payload.get('query')
    probe = payload == {'available': True}
    if not probe and (set(payload) != {'query'} or not isinstance(query, str) or not 1 <= len(query.strip()) <= 4096):
        return JSONResponse({'error': {'code': 'invalid_query'}}, status_code=400)
    for definition in runtime.get_all_mcp_tools():
        shape = search_shape(definition)
        if not shape:
            continue
        name, key, props, required = shape
        args = {field: props[field]['default'] for field in required if field in props and 'default' in props[field]}
        args[key] = query
        if not set(required) <= args.keys():
            continue
        if probe:
            return {'available': True, 'engine': name}
        response = runtime.execute_mcp_tool(name, args)
        records = desktop_sources(response, name)
        providers = dict.fromkeys(provider for row in records for provider in row["foundBy"])
        return {'engine': ", ".join(providers) or name, 'sources': records}
    return {'available': False, 'engine': None, 'sources': []}


@app.get('/gateway/admin/status')
async def admin_status():
    return await state_to_thread(service, diagnostics, runtime, service)


@app.get("/gateway/connections")
@app.get("/v1/gateway/connections")
def connections():
    # Only IDs/state; commands, environment and credential values stay private.
    observed = {row['serviceId']: row for row in runtime.gateway_catalogue.connection_observations()}
    return {"schemaVersion": 1, "connections": [
        {"serviceId": name, "connectionUid": "gateway:" + name, "owner": "gateway", "kind": "pc-managed-mcp",
         "enabled": value.get("enabled", True), "supportedActions": ["configure-locally"],
         "health": observed.get(name, {}).get('state', 'NOT_DISCOVERED'), **observed.get(name, {})}
        for name, value in sorted(runtime.load_mcp_config().items())]}


@app.api_route("/mcp", methods=["GET", "POST", "DELETE"])
def disabled_facade():
    return JSONResponse({"error": {"code": "mcp_facade_disabled", "message": "Configure the existing external MCP bridge; v14 facade is not certified"}}, status_code=404)


@app.get(BOOTSTRAP_PATH)
def browser_bootstrap():
    return Response(Path(__file__).with_name("v14").joinpath("browser-bootstrap.js").read_text(encoding="utf-8"),
                    media_type="application/javascript", headers={"Cache-Control": "no-store"})


@app.get("/sw.js")
def disabled_service_worker():
    return Response("self.addEventListener('activate', () => self.registration.unregister());", media_type="application/javascript")


@app.get("/gateway/admin/doctor")
async def local_doctor(model: str = ''):
    if len(model) > 512:
        return JSONResponse({'error': {'code': 'invalid_model_identifier'}}, status_code=400)
    return await state_to_thread(service, doctor, model)


async def browser_entry(request: Request):
    if config.mode == "open_network":
        return gateway_landing()
    return await runtime.proxy_to_llama(request, request.scope["route"].path[1:])


for landing_path in LANDING_PATHS:
    app.add_api_route(landing_path, browser_entry, methods=["GET", "HEAD"], include_in_schema=False)


# New routes precede the retained catch-all UI proxy. Authentication is replaced
# on this app only; the v13 app remains usable through its original launcher.
app.router.routes.extend(runtime.app.router.routes)


def doctor(model=''):
    health = readiness(runtime, service, model)
    try:
        target = backend_root(runtime)
    except ExecutionBindingError:
        target = None
    selected = engineering.capabilities.selected_model(model) if model else None
    return {"version": VERSION, "manifest": "valid", "sourceCommit": manifest["sourceCommit"],
            "bindMode": config.mode, "apiKeyRequired": False, "memoryAuthority": "client",
            "mcpFacade": "disabled", "modernMcp": "stdio-adapter", "backend": health['checks']['backend'],
            "configuredBackend": {'metadataBase': target, 'modelListPath': '/v1/models', 'healthPath': '/health'},
            "selectedModel": selected, "readiness": health, "inferenceTested": False,
            "nextSteps": [
                'Run this doctor on the gateway host with --model and the exact selected model ID.',
                'For connection refusal or timeout, check the configured backend listener, address, port and local firewall.',
                'For denied metadata, authorize gateway-to-backend metadata access; keep remote gateway restrictions enabled.',
                'For an advertised but unloaded llama.cpp router model, select its exact profile in an updated app to use the advertised model preparation action, or run prepare-model --model on the host after reconciling any unresolved load. Metadata polls never load a model.',
                'For invalid metadata or context, verify the backend version and expose the loaded model allocation.',
                'Confirm readiness and verified selected-model metadata before a separate generation smoke test.'],
            "mcpTransportAdapters": capabilities()['mcpTransportAdapters'],
            "loadedModules": {"launcher": str(Path(__file__).with_name("gateway.py")), "composition": __file__, "runtime": runtime.__file__},
            "dependencies": {name: importlib.metadata.version(name) for name in ("fastapi", "uvicorn", "requests", "httpx")},
            "stability": diagnostics(runtime, service),
            "remainingGates": ["Windows install/rollback", "LAN/firewall acceptance", "Android build", "physical phone"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", nargs="?", choices=["serve", "doctor", "prepare-model", "validate-config", "migrate-owner", "backup-journal"], default="serve")
    parser.add_argument("--legacy-device")
    parser.add_argument("--principal")
    parser.add_argument('--output', help='New local SQLite snapshot path for backup-journal')
    parser.add_argument('--model', default='', help='Exact selected model ID for doctor or the explicit prepare-model host action')
    args = parser.parse_args()
    if args.command == 'prepare-model':
        from v14.model_preparation import prepare_model
        if not args.model or len(args.model) > 512 or args.model != args.model.strip() or any(ord(c) < 32 for c in args.model):
            parser.error('prepare-model requires --model with one exact model identifier')
        print(json.dumps(prepare_model(engineering.capabilities, args.model), indent=2))
        return
    if args.command == 'backup-journal':
        if not args.output:
            parser.error('backup-journal requires --output')
        # Read-only source: a backup command never initializes, migrates or prunes.
        import sqlite3
        conn = sqlite3.connect(runtime.GATEWAY_JOB_DB_PATH.resolve().as_uri() + '?mode=ro', uri=True)
        try:
            print(json.dumps({'snapshot': str(backup_database(conn, args.output))}))
        finally:
            conn.close()
        return
    if args.command == "migrate-owner":
        print(json.dumps({"ownershipRecordsMigrated": migrate_legacy_owner(runtime.device_store, args.legacy_device or "", args.principal or "")}))
        return
    if args.command in {"doctor", "validate-config"}:
        if len(args.model) > 512:
            parser.error('--model must contain at most 512 characters')
        result = doctor(args.model) if args.command == "doctor" else {"configuration": "valid", "manifest": "valid", "version": VERSION}
        print(json.dumps(result, indent=2))
        return
    import uvicorn
    # Forwarded headers cannot rewrite the socket identity used for admission.
    runtime.logger.info("Gateway %s: mode=%s, key-free access, source=%s, browser bridge=%s",
                        VERSION, config.mode, manifest["sourceCommit"][:12], config.mode == "loopback")
    server = uvicorn.Server(uvicorn.Config(app, host=config.host, port=config.port, proxy_headers=False,
                            timeout_graceful_shutdown=config.shutdown_grace + 5))
    app.state.server = server
    server.run()


if __name__ == "__main__":
    main()
