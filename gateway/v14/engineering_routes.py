"""Authenticated user controls, independent of the model's tool catalogue."""
import asyncio
from v14.execution_lanes import control_call
from v14.state_lock import state_to_thread
import hashlib
import hmac
import json
import math
import os
import re
import requests
import sqlite3
import time
from pathlib import Path
from v14 import VERSION, engineering_ci_failure, mirror_comparison, repository_providers
from fastapi import Request
from fastapi.responses import JSONResponse, Response, StreamingResponse

from v14.engineering import public_job, validate_request
from v14.engineering_batch_policy import capability as batch_capability
from v14.engineering_batch_plan import page as batch_plan_page
from v14.engineering_preflight import EngineeringPreflightError
from v14.engineering_rejection import state_or_input_rejection
from v14.engineering_defaults import DEFAULT_DURATION_HOURS, DEFAULT_EXECUTION_BUDGET, EXECUTION_BUDGET_LIMITS
from v14.engineering_diagnostics import diagnostic_job
from v14.execution_binding import ExecutionBindingError
from v14.conversations import FEATURES, QueueFull, ConversationConflict, CommandIdentityConflict
from v14.conversation_policy import verify_mutation_identity, MUTATION_IDENTITY_HEADERS
from v14.repository_lifecycle import RepositoryLifecycle, RepositoryLifecycleError
from v14.repository_provider_access import RepositoryProviderAccess, ProviderAccessError
from v14.repository_provider_mutations import RepositoryProviderMutations
from v14.copilot_tasks import CopilotTaskError
from v14.batch import is_rate_limit_response
from v14.code_graph.index_errors import IndexFailure
from v14.code_graph.public_github import PublicGitHubRateLimited, PublicRepositoryUnavailable
from v14.github_api_governor import GitHubApiGovernor, GitHubApiRateWait


def _result_page(request, value):
    """Validate the exact representation only after the normal authorized read."""
    response = JSONResponse(value, headers={'Cache-Control': 'private, no-store'})
    tag = '"' + hashlib.sha256(response.body).hexdigest() + '"'
    response.headers['ETag'] = tag
    # A wildcard, weak validator or list cannot identify a page held by this client.
    if request.headers.getlist('if-none-match') == [tag]:
        return Response(status_code=304, headers={'ETag': tag, 'Cache-Control': 'private, no-store'})
    return response


def install_engineering_routes(app, service):
    async def thread_call(function, *args, **kwargs):
        return await state_to_thread(getattr(service.store.runtime, 'gateway_service', None), function, *args, **kwargs)
    repository_lifecycle = getattr(service, 'repository_lifecycle', None) or RepositoryLifecycle(service)
    service.repository_lifecycle = repository_lifecycle
    provider_access = getattr(service, 'repository_provider_access', None) or RepositoryProviderAccess(service)
    service.repository_provider_access = provider_access
    provider_mutations = getattr(service, 'repository_provider_mutations', None) or RepositoryProviderMutations(provider_access)
    service.repository_provider_mutations = provider_mutations
    server_build = "sha256:" + hashlib.sha256((Path(__file__).resolve().parents[1] / "manifest-v14.json").read_bytes()).hexdigest()
    def public_job(job):
        return service.job_response(job)
    def principal(request):
        user = request.state.principal
        if not user.engineering_allowed:
            raise PermissionError('Engineering scope is required')
        if request.method not in {'GET', 'HEAD', 'OPTIONS'}:
            verify_mutation_identity(request.headers, user.id, service.store.conversations.gateway_id)
        return user.id

    def graph_principal(request):
        user = request.state.principal
        if user.engineering_allowed:
            return principal(request), False
        if getattr(service, 'public_graph', None) is None or 'tools' not in user.scopes:
            raise PermissionError('Repository map access is required')
        if request.method == 'POST':
            verify_mutation_identity(request.headers, user.id, service.store.conversations.gateway_id)
        return user.id, True

    def graph_unavailable(readiness, missing_connection):
        return JSONResponse({'error': {'code': 'graph_connection_required', 'retryable': not missing_connection,
                                       'reason': 'HOST_GITHUB_CONNECTION_REQUIRED' if missing_connection else 'GRAPH_STORAGE_OR_SERVICE_UNAVAILABLE'},
                             'supported': True, 'configured': not missing_connection, 'readiness': readiness},
                            status_code=412 if missing_connection else 503)

    async def body(request, maximum=98304):
        raw = await request.body()
        if len(raw) > maximum:
            raise ValueError('Engineering request exceeds 96 KiB')
        value = json.loads(raw)
        if not isinstance(value, dict):
            raise ValueError('Expected a JSON object')
        return value

    async def execute(action, *, stage=None, graph_rate_response=False, github_read_rate=False):
        try:
            return await action()
        except EngineeringPreflightError as error:
            return JSONResponse({'error': {'code': error.code, 'message': str(error), 'retryable': False},
                                 'preflight': error.result}, status_code=error.status)
        except ExecutionBindingError as error:
            return JSONResponse({'error': error.error_payload(stage=stage)}, status_code=error.status)
        except RepositoryLifecycleError as error:
            return JSONResponse({'error': {'code': error.code, 'message': str(error), 'retryable': False}}, status_code=error.status)
        except ProviderAccessError as error:
            return JSONResponse({'error': {'code': error.code, 'retryable': False}}, status_code=error.status,
                                headers={'Cache-Control': 'no-store'})
        except CopilotTaskError as error:
            return JSONResponse({'error': {'code': error.code, 'message': str(error), 'retryable': False}}, status_code=error.status)
        except QueueFull as error:
            return JSONResponse({'error': error.payload()}, status_code=429)
        except CommandIdentityConflict:
            return JSONResponse({'error': {'code': 'conversation_conflict', 'command_outcome_unknown': True, 'retryable': False}}, status_code=409)
        except ConversationConflict as error:
            return JSONResponse({'error': error.error_payload()}, status_code=409)
        except PermissionError:
            return JSONResponse({'error': {'code': 'engineering_scope_required'}}, status_code=403)
        except (ValueError, KeyError, TypeError) as error:
            return JSONResponse({'error': state_or_input_rejection(error, stage)}, status_code=409)
        except requests.HTTPError as error:
            if not (graph_rate_response or github_read_rate):
                # Job admission may already have committed elsewhere. Without a
                # durable rejection fence, preserve its existing unknown outcome
                # response; a graph quota receipt cannot reject that command.
                return JSONResponse({'error': {'code': 'engineering_connection_unavailable'}}, status_code=503)
            response = error.response
            observed_at = time.time()
            wait = GitHubApiGovernor.retry_delay(response.status_code, response.headers, observed_at) if response is not None else None
            if wait is None:
                return JSONResponse({'error': {'code': 'engineering_connection_unavailable'}}, status_code=503)
            local = isinstance(error, GitHubApiRateWait)
            if local:
                code = 'GRAPH_CAPACITY_RESERVED' if error.reason == 'FOREGROUND_RESERVE' else 'GITHUB_RATE_LIMIT_WAIT'
            else:
                headers = GitHubApiGovernor._headers(response.headers)
                code = 'GITHUB_PRIMARY_RATE_LIMITED' if str(headers.get('x-ratelimit-remaining')) == '0' else 'GITHUB_SECONDARY_RATE_LIMITED'
            if isinstance(error, PublicGitHubRateLimited):
                code = 'public_github_rate_limited'
            # Convert before multiplying: a finite server wait can overflow a
            # floating-point millisecond value. Integer arithmetic preserves the
            # full wait (bounded by the accepted finite float), never an early retry.
            wait_seconds = math.ceil(wait)
            details = {'code': code, 'retryable': True, 'retry_after_ms': wait_seconds * 1000,
                       'retry_at_epoch_seconds': math.ceil(observed_at) + wait_seconds,
                       'rate_limit_origin': 'LOCAL_ADMISSION' if local else 'GITHUB_RESPONSE',
                       'upstream_request_dispatched': not local}
            if not local:
                details['upstream_http_status'] = response.status_code
            # The gateway's response status is distinct from the upstream
            # observation. A local reserve never invents a GitHub HTTP 429.
            return JSONResponse({'error': details}, status_code=429, headers={'Retry-After': str(wait_seconds)})
        except (requests.RequestException, TimeoutError):
            return JSONResponse({'error': {'code': 'engineering_connection_unavailable'}}, status_code=503)
        except Exception as failure:
            if not graph_rate_response:
                raise
            # Keep unexpected graph HTTP 500 errors identifiable without retaining
            # a private exception message, host path, account or request body.
            code = ('graph_internal_storage_error' if isinstance(failure, sqlite3.Error) else
                    'graph_internal_io_error' if isinstance(failure, OSError) else
                    'graph_internal_error')
            import logging
            logging.getLogger(__name__).error('Repository graph internal category: %s', code)
            return JSONResponse({'error': {'code': code, 'retryable': False,
                                           'operation_result_unconfirmed': True}}, status_code=500)

    @app.api_route('/gateway/engineering/admission-settings', methods=['GET', 'POST'])
    @app.api_route('/v1/gateway/engineering/admission-settings', methods=['GET', 'POST'])
    async def admission_settings(request: Request):
        async def run():
            owner = principal(request)
            if not service.store.runtime.GATEWAY_DURABLE_JOBS:
                raise ExecutionBindingError('ENGINEERING_SETTINGS_UNAVAILABLE', 'Enable durable storage on the host.', 503)
            if request.method == 'POST':
                if owner == 'network:shared':
                    raise ExecutionBindingError('ENGINEERING_OWNER_REQUIRED', 'Change the shared network setting on the Gateway PC.', 403)
                if owner.startswith('paired:'):
                    raise ExecutionBindingError('ENGINEERING_MANAGED_SETTINGS_REQUIRED', 'Use the paired revisioned Gateway settings.', 403)
                if owner == 'local:single-user' and await thread_call(service.store.tx, lambda db: db.execute(
                        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_control_settings'").fetchone() is not None):
                    raise ExecutionBindingError('ENGINEERING_MANAGED_SETTINGS_REQUIRED', 'Use the supervisor revisioned Gateway settings.', 403)
                if not all(request.headers.get(name) for name in MUTATION_IDENTITY_HEADERS):
                    raise ExecutionBindingError('CONTINUITY_IDENTITY_INVALID', 'Read the installation and account before editing.', 400)
                value = await thread_call(service.store.change_admission_settings, owner, await body(request))
            else:
                value = await thread_call(service.store.tx, lambda db: service.store.admission_settings(db, owner))
            gateway_id = await thread_call(service.store.conversations.gateway_id)
            from v14.account_connection import PREFIX
            managed = getattr(app.state, 'connected_settings', False) and (owner == 'local:single-user' or owner.startswith(PREFIX))
            return JSONResponse(dict(value, gateway_id=gateway_id, principal_id=owner, connected_settings=managed), headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.api_route('/gateway/admin/engineering-admission', methods=['GET', 'POST'])
    async def host_admission(request: Request):
        async def run():
            if request.state.principal.id != 'local:manager':
                raise PermissionError('Gateway supervisor required')
            def owners(db):
                rows = db.execute("SELECT principal FROM engineering_admission_settings "
                                  "UNION SELECT DISTINCT principal FROM engineering_jobs "
                                  "ORDER BY principal LIMIT 257").fetchall()
                names = sorted({'local:single-user'} | {row[0] for row in rows
                               if row[0] != 'network:shared' and not row[0].startswith('paired:')})
                return [{'principal_id': name, **service.store.admission_settings(db, name)} for name in names[:256]]
            gateway_id = await thread_call(service.store.conversations.gateway_id)
            if request.method == 'POST':
                record = await body(request)
                if set(record) != {'gateway_id', 'principal_id', 'revision', 'enabled'} or record['gateway_id'] != gateway_id:
                    raise ExecutionBindingError('ENGINEERING_SETTINGS_CHANGED', 'Read this installation before editing.')
                target = record['principal_id']
                if not isinstance(target, str) or target not in {r['principal_id'] for r in await thread_call(service.store.tx, owners)}:
                    raise ExecutionBindingError('ENGINEERING_OWNER_REQUIRED', 'Use Gateway Settings for a paired owner, or choose an observed account.', 403)
                managed = await thread_call(service.store.tx, lambda db: db.execute(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_control_settings'").fetchone() is not None)
                if target == 'local:single-user' and managed:
                    raise ExecutionBindingError('ENGINEERING_MANAGED_SETTINGS_REQUIRED', 'Use the supervisor revisioned settings command.', 403)
                updated = await thread_call(service.store.change_admission_settings, target,
                                                  {'revision': record['revision'], 'enabled': record['enabled']})
                return JSONResponse(dict(updated, gateway_id=gateway_id, principal_id=target))
            return JSONResponse({'gateway_id': gateway_id, 'accounts': await thread_call(service.store.tx, owners)})
        return await execute(run)

    @app.get('/gateway/engineering/capabilities')
    @app.get('/v1/gateway/engineering/capabilities')
    async def capabilities(request: Request):
        async def run():
            owner, public_only = graph_principal(request)
            readiness = await thread_call(service.readiness, public_only=True) if public_only else await thread_call(service.readiness)
            connection = readiness.get('checks', {}).get('graph_host_github_connection')
            capabilities = {'service': 'engineering-gateway', 'protocol_version': 1, 'gateway_version': VERSION, 'server_build': server_build,
                            'principal_id': owner, 'gateway_id': await thread_call(service.store.conversations.gateway_id) if service.store.runtime.GATEWAY_DURABLE_JOBS else None,
                            'code_graph': {'schema_version': 1, 'supported': True, 'configured': connection != 'missing',
                                           'enabled': readiness['graph_ready'], 'incremental': True, 'source_level_only': True,
                                           'durable_index_jobs': True, 'sync_index_receipts': True, 'architecture_pagination': True, 'hierarchy_pagination': True,
                                           'repository_sync': 1, 'automatic_branch_maintenance': True,
                                           'public_file_providers': sorted(repository_providers.PROVIDERS) if getattr(service, 'public_graph', None) is not None else [],
                                           'public_tree_providers': sorted(name for name, adapter in repository_providers.PROVIDERS.items()
                                                                           if adapter.list_directory) if getattr(service, 'public_graph', None) is not None else [],
                                           'access': connection}}
            if public_only:
                # These callers have access to public maps, with no visibility into
                # the host's credential, engineering jobs or worker configuration.
                checks = readiness['checks']
                return dict(capabilities, enabled=False,
                            readiness={'schema_version': 1, 'graph_ready': readiness['graph_ready'], 'saved_results': False,
                                       'checks': {key: checks[key] for key in ('journal', 'graph_host_github_connection', 'draining')}})
            repository_operations = await thread_call(repository_lifecycle.capabilities)
            return {**capabilities, 'diagnostic_protocol': 1, 'ci_attempt_diagnosis_v1': True, 'enabled': readiness['ready'], 'readiness': readiness, 'duration_hours': [3, 6, 12, 24, 0], 'until_complete_limit_hours': 72,
                    'default_duration_hours': DEFAULT_DURATION_HOURS, 'execution_budget_defaults': dict(DEFAULT_EXECUTION_BUDGET), 'execution_budget_limits': dict(EXECUTION_BUDGET_LIMITS),
                    'instance_id': getattr(getattr(service.store.runtime, 'gateway_service', None), 'instance_id', None),
                    'task_scope_protocol': 1, 'task_scopes': ['read', 'plan', 'implement'], 'features': dict({key: bool(service.store.runtime.GATEWAY_DURABLE_JOBS) for key in FEATURES}, mutation_identity_preconditions_v1=True, read_only_compare_v1=mirror_comparison.enabled(), repository_lifecycle_v1=repository_operations['enabled']), **{key: bool(service.store.runtime.GATEWAY_DURABLE_JOBS) for key in FEATURES},
                    'repository_operations': repository_operations,
                    'agent_workspace': {'schema_version': 1, 'supported': True,
                                        'commands_require_explicit_user_action': True,
                                        'execution_owner': 'EXISTING_ENGINEERING_CONTROLLER',
                                        'optional_agents_require_host_configuration': True,
                                        'unknown_operations_automatically_replayed': False},
                    'copilot_tasks': {'schema': 'github.copilot-tasks.v1', 'supported': True,
                                      'enabled': bool(service.store.runtime.GATEWAY_DURABLE_JOBS and service.copilot.enabled()),
                                      'requires_explicit_consent': True, 'orchestration_owner': 'GATEWAY',
                                      'execution_owner': 'GITHUB_CLOUD', 'automatic_merge': False},
                    'mutationIdentityPreconditions': MUTATION_IDENTITY_HEADERS,
                    'repair_attempts': 5, 'explicit_merge_approval': True, 'approval_ttl_seconds': 1800,
                    'notifications': 'android_background_sync', 'batch_reads': True,
                    'execution_batch': batch_capability(durable=service.store.runtime.GATEWAY_DURABLE_JOBS),
                    'engineering_team_protocol': 1, 'execution_binding_protocol': 1, 'routing_policy': 'SELECTED_ONLY', 'local_only_execution_v1': True,
                    'typed_acceptance_protocol': 1, 'ownership_history_protocol': 1,
                    'acceptance_dependencies_protocol': 1,
                    'acceptance_types': ['SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION', 'REMOTE_ACTION', 'DEVICE_QUALIFICATION', 'RELEASE_PUBLICATION'],
                    'post_merge_acceptance_requires_host_producer': True,
                    'execution_owner': 'GATEWAY', 'retry_owner': 'GATEWAY', 'admission_preflight_protocol': 1, 'sampling_policy_protocol': 1, 'next_action_policy_protocol': 1}
        return await execute(run)

    @app.get('/gateway/engineering/copilot/capabilities')
    @app.get('/v1/gateway/engineering/copilot/capabilities')
    async def copilot_capabilities(request: Request):
        async def run():
            return await thread_call(service.copilot.capabilities, principal(request))
        return await execute(run)

    @app.post('/gateway/engineering/copilot/tasks')
    @app.post('/v1/gateway/engineering/copilot/tasks')
    async def copilot_create(request: Request):
        async def run():
            owner = principal(request)
            if any(request.headers.get(name) is None for name in MUTATION_IDENTITY_HEADERS):
                raise ExecutionBindingError('CONTINUITY_IDENTITY_REQUIRED', 'Refresh the gateway identity and supply both installation and account preconditions.', 400)
            result = await thread_call(service.copilot.submit, owner, await body(request, maximum=300_000))
            return JSONResponse(result, status_code=202 if result['state'] == 'ACCEPTED' else 200)
        return await execute(run)

    @app.get('/gateway/engineering/copilot/tasks')
    @app.get('/v1/gateway/engineering/copilot/tasks')
    async def copilot_list(request: Request, request_id: str | None = None, repository: str | None = None, page: int = 1, per_page: int = 30):
        async def run():
            return await thread_call(service.copilot.list, principal(request), request_id, repository, page, per_page)
        return await execute(run)

    @app.get('/gateway/engineering/copilot/tasks/{task_id}')
    @app.get('/v1/gateway/engineering/copilot/tasks/{task_id}')
    async def copilot_status(task_id: str, request: Request):
        async def run():
            return await thread_call(service.copilot.status, principal(request), task_id)
        return await execute(run)

    @app.get('/gateway/engineering/copilot/tasks/{task_id}/requests')
    @app.get('/v1/gateway/engineering/copilot/tasks/{task_id}/requests')
    async def copilot_request_receipts(task_id: str, request: Request, after: int = 0, limit: int = 100):
        async def run():
            return await thread_call(service.copilot.request_receipts, principal(request), task_id,
                                     after=after, limit=limit)
        return await execute(run)

    @app.post('/gateway/engineering/publication-slot')
    @app.post('/v1/gateway/engineering/publication-slot')
    async def publication_slot(request: Request):
        from v14.engineering_operations import phone_publication
        async def run():
            owner = principal(request)
            if any(len(request.headers.getlist(name)) != 1 for name in MUTATION_IDENTITY_HEADERS):
                raise ExecutionBindingError('CONTINUITY_IDENTITY_REQUIRED', 'Supply the installation and account identity.', 400)
            receipt = await thread_call(phone_publication, service.store, owner, await body(request, 1024))
            return JSONResponse(receipt, headers={'Cache-Control': 'private, no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/repository-operations')
    @app.post('/v1/gateway/engineering/repository-operations')
    async def repository_operation_create(request: Request):
        async def run():
            owner = principal(request)
            if any(request.headers.get(name) is None for name in MUTATION_IDENTITY_HEADERS):
                raise ExecutionBindingError('CONTINUITY_IDENTITY_REQUIRED', 'Refresh the gateway identity and supply both installation and account preconditions.', 400)
            result = await thread_call(repository_lifecycle.submit, owner, await body(request))
            return JSONResponse(result, status_code=202 if result['status'] in {'PENDING', 'RUNNING'} else 200)
        return await execute(run)

    @app.get('/gateway/engineering/repository-operations/{operation_id}')
    @app.get('/v1/gateway/engineering/repository-operations/{operation_id}')
    async def repository_operation_status(operation_id: str, request: Request):
        async def run():
            return await thread_call(repository_lifecycle.status, principal(request), operation_id)
        return await execute(run)

    @app.post('/gateway/engineering/bindings')
    @app.post('/v1/gateway/engineering/bindings')
    async def prepare_binding(request: Request):
        async def run():
            owner = principal(request)
            payload = await body(request)
            if set(payload) != {'selection'}:
                raise ExecutionBindingError('EXECUTION_SELECTION_INVALID', 'A selected profile snapshot is required.', 400)
            return await thread_call(service.prepare_binding, owner, payload['selection'],
                                           gateway_endpoint=request.headers.get('X-Gateway-Control-Endpoint') if owner.startswith('paired:') else str(request.base_url).rstrip('/'))
        return await execute(run, stage='provider_admission')

    @app.get('/gateway/engineering/bindings/{binding_id}/capabilities')
    @app.get('/v1/gateway/engineering/bindings/{binding_id}/capabilities')
    async def bound_capabilities(binding_id: str, request: Request):
        async def run():
            return await thread_call(service.binding_capabilities, principal(request), binding_id)
        return await execute(run)

    @app.post('/gateway/engineering/diagnostics/jobs')
    @app.post('/v1/gateway/engineering/diagnostics/jobs')
    async def diagnostic_create(request: Request):
        async def run():
            owner = principal(request)
            payload = await body(request)
            if set(payload) != {'request_id', 'kind'} or payload['kind'] != 'transport_probe':
                raise ValueError('Only a harmless transport probe is supported')
            return await thread_call(diagnostic_job, service.store, owner, payload['request_id'])
        return await execute(run)

    @app.get('/gateway/engineering/diagnostics/jobs/{job_id}/events')
    @app.get('/v1/gateway/engineering/diagnostics/jobs/{job_id}/events')
    async def diagnostic_events(job_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(diagnostic_job, service.store, owner, job_id=job_id,
                                             after=int(request.query_params.get('after', '0')))
            if not result:
                return JSONResponse({'error': {'code': 'unknown_diagnostic_job'}}, status_code=404)
            async def events():
                for event in result['events']:
                    yield 'data: ' + json.dumps(dict(event, job_id=job_id)) + '\n\n'
                yield 'data: [DONE]\n\n'
            return StreamingResponse(events(), media_type='text/event-stream', headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.get('/gateway/engineering/diagnostics/jobs/{job_id}')
    @app.get('/v1/gateway/engineering/diagnostics/jobs/{job_id}')
    async def diagnostic_resume(job_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(diagnostic_job, service.store, owner, job_id=job_id,
                                             after=int(request.query_params.get('after', '0')),
                                             limit=int(request.query_params.get('limit', '10')))
            return result if result else JSONResponse({'error': {'code': 'unknown_diagnostic_job'}}, status_code=404)
        return await execute(run)

    @app.post('/gateway/engineering/profile-checks')
    @app.post('/v1/gateway/engineering/profile-checks')
    async def profile_checks(request: Request):
        from v14.profile_checks import ProfileChecks
        async def run():
            owner = principal(request)
            return await thread_call(ProfileChecks(service).execute, owner, await body(request))
        return await execute(run)

    @app.get('/gateway/engineering/repository-providers')
    @app.get('/v1/gateway/engineering/repository-providers')
    async def repository_provider_catalog(request: Request):
        async def run():
            result = await thread_call(provider_access.catalog, principal(request))
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/repository-providers/{connection_id}/source')
    @app.post('/v1/gateway/engineering/repository-providers/{connection_id}/source')
    async def repository_provider_source(connection_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(provider_access.inspect, owner, connection_id, await body(request, maximum=16384))
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/repository-providers/{connection_id}/branches')
    @app.post('/v1/gateway/engineering/repository-providers/{connection_id}/branches')
    async def repository_provider_create_branch(connection_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(provider_mutations.submit, owner, connection_id, await body(request, maximum=4096))
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.get('/gateway/engineering/repository-providers/{connection_id}/operations/{operation_id}')
    @app.get('/v1/gateway/engineering/repository-providers/{connection_id}/operations/{operation_id}')
    async def repository_provider_operation(connection_id: str, operation_id: str, request: Request):
        async def run():
            result = await thread_call(provider_mutations.status, principal(request), connection_id, operation_id)
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/repository-providers/{connection_id}/commits')
    @app.post('/v1/gateway/engineering/repository-providers/{connection_id}/commits')
    async def repository_provider_commit(connection_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(provider_mutations.commit, owner, connection_id, await body(request))
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/repository-providers/{connection_id}/operations/{operation_id}/reconcile')
    @app.post('/v1/gateway/engineering/repository-providers/{connection_id}/operations/{operation_id}/reconcile')
    async def repository_provider_reconcile(connection_id: str, operation_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(provider_mutations.reconcile, owner, connection_id, operation_id,
                                       await body(request, maximum=4096))
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/repository-providers/{connection_id}/proposals')
    @app.post('/v1/gateway/engineering/repository-providers/{connection_id}/proposals')
    async def repository_provider_proposal(connection_id: str, request: Request):
        async def run():
            owner = principal(request)
            result = await thread_call(provider_mutations.propose, owner, connection_id, await body(request, maximum=16384))
            return JSONResponse(result, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/graph')
    @app.post('/v1/gateway/engineering/graph')
    async def graph(request: Request):
        async def run():
            owner, public_only = graph_principal(request)
            payload = await body(request)
            public_read = payload.get('action') in ('public_source', 'public_tree')
            public_reader = getattr(service, 'public_graph', None)
            if public_read and public_reader is None:
                return JSONResponse({'error': {'code': 'public_repository_maps_disabled'}}, status_code=412)
            readiness = await thread_call(service.readiness, public_only=True) if public_only or public_read else await thread_call(service.readiness)
            connection = readiness['checks']['graph_host_github_connection']
            graph_readiness = {'schema_version': 1, 'graph_ready': readiness['graph_ready'],
                               'checks': {key: readiness['checks'][key] for key in ('journal', 'graph_host_github_connection', 'draining')}}
            if not readiness['graph_ready']:
                return graph_unavailable(graph_readiness, connection == 'missing')
            if public_read:
                try:
                    return await thread_call(public_reader.inspect_public_source, owner, payload)
                except requests.HTTPError as error:
                    status = error.response.status_code if error.response is not None else None
                    if payload.get('provider') == 'github' and error.response is not None and is_rate_limit_response(status, error.response.headers):
                        raise
                    if status in {401, 403, 404}:
                        return JSONResponse({'error': {'code': 'public_file_unavailable'}}, status_code=404)
                    if status == 429:
                        details = {'code': 'public_provider_rate_limited', 'retryable': True}
                        now = time.time()
                        wait = GitHubApiGovernor._retry_after(GitHubApiGovernor._headers(error.response.headers), now)
                        headers = {}
                        if wait is not None:
                            seconds = max(1, math.ceil(wait))
                            details.update(retry_after_ms=seconds * 1000, retry_at_epoch_seconds=math.ceil(now) + seconds)
                            headers['Retry-After'] = str(seconds)
                        return JSONResponse({'error': details}, status_code=429, headers=headers)
                    return JSONResponse({'error': {'code': 'public_provider_unavailable', 'retryable': True}}, status_code=503)
            reader = public_reader if connection == 'public_only' else service.graph
            try:
                return await thread_call(reader.execute, owner, payload)
            except IndexFailure as failure:
                # These errors are raised only after the reader validates the revision.
                # Use the existing source-free job receipt for synchronous clients too.
                return JSONResponse({'error': failure.receipt(payload['commit_sha'])},
                                    status_code=503 if failure.code == 'INDEX_MEMORY_PRESSURE' else 409)
            except PublicRepositoryUnavailable:
                graph_readiness['graph_ready'] = False
                graph_readiness['checks']['graph_host_github_connection'] = 'missing'
                return graph_unavailable(graph_readiness, True)
        return await execute(run, graph_rate_response=True)

    @app.post('/gateway/engineering/ci/diagnosis')
    @app.post('/v1/gateway/engineering/ci/diagnosis')
    async def ci_diagnosis(request: Request):
        async def run():
            principal(request)
            selection = await body(request)
            reader = service.graph.backend
            if not await thread_call(reader.available):
                return JSONResponse({'error': {'code': 'engineering_connection_required'}}, status_code=412)
            try:
                return await thread_call(engineering_ci_failure.diagnose_attempt, reader, selection)
            except engineering_ci_failure.InvalidAttemptSelection:
                return JSONResponse({'error': {'code': 'ci_attempt_selection_invalid'}}, status_code=422)
            except engineering_ci_failure.AttemptMismatch:
                return JSONResponse({'error': {'code': 'ci_attempt_identity_changed'}}, status_code=409)
            except requests.HTTPError as error:
                if engineering_ci_failure.evidence_unavailable(error):
                    return JSONResponse({'error': {'code': 'ci_attempt_unavailable'}}, status_code=404)
                raise
        return await execute(run, github_read_rate=True)

    @app.post('/gateway/engineering/preflight')
    @app.post('/v1/gateway/engineering/preflight')
    async def preflight(request: Request):
        async def run():
            return await thread_call(service.preflight_submission, principal(request), await body(request))
        return await execute(run)

    @app.post('/gateway/engineering/route-preview')
    @app.post('/v1/gateway/engineering/route-preview')
    async def route_preview(request: Request):
        async def run():
            from benchmarks.engineering_rollout import decide
            principal(request)
            payload = await body(request)
            if set(payload) != {'policy', 'request'}:
                raise ValueError('Specify a routing policy and a new engineering request')
            validate_request(payload['request'])
            return await thread_call(decide, service.store.runtime.gateway_benchmarks.qualifications,
                                     request.state.principal, payload['policy'], payload['request'])
        return await execute(run)

    @app.post('/gateway/engineering/jobs')
    @app.post('/v1/gateway/engineering/jobs')
    async def create(request: Request):
        async def reject(owner, payload, code, status):
            command_id = payload.get('command_id', payload.get('request_id'))
            service.store.conversations.bounded_id(command_id, 'command identity')
            try:
                outcome = await thread_call(service.store.conversations.reject_command, owner, command_id, payload, code, status)
            except (QueueFull, sqlite3.Error, OSError):
                # No durable rejection fence was established. Another copy of
                # this command could still be accepted, so neither the original
                # preflight error nor this storage failure can retire it.
                return JSONResponse({'error': {'code': 'engineering_connection_unavailable',
                                               'admission_state': 'unknown', 'dispatch_state': 'unknown',
                                               'command_outcome_unknown': True, 'failed_stage': 'provider_admission'}}, status_code=503)
            if outcome.get('admission_state') == 'rejected':
                return None
            # A concurrent acceptance won the durable transaction. Its receipt
            # outranks this request's later readiness/preflight failure.
            job = await control_call(service.store.get, outcome['job_id'], owner) if outcome['job_kind'] == 'engineering' else None
            if job:
                return JSONResponse(public_job(job), status_code=200)
            return JSONResponse({'error': {'code': 'conversation_conflict', 'command_outcome_unknown': True}}, status_code=409)

        async def run():
            owner = principal(request)
            payload = await body(request)
            routed = 'route_receipt' in payload
            receipt = payload.pop('route_receipt', None)
            validate_request(payload)
            readiness = await thread_call(service.readiness)
            if readiness['saved_results']:
                try:
                    existing = await thread_call(service.store.existing_request, owner, payload)
                except ValueError as error:
                    raise CommandIdentityConflict('Request identity was reused') from error
                if existing:
                    return JSONResponse(public_job(existing), status_code=200)
            if routed:
                # Reconciliation of a previously accepted request above must
                # never depend on a later model comparison or re-route that job.
                from benchmarks.engineering_rollout import require_selected
                await thread_call(require_selected, service.store.runtime.gateway_benchmarks.qualifications,
                                  request.state.principal, receipt, payload)
            if not readiness['ready']:
                outcome = {'admission_state': 'unknown', 'dispatch_state': 'unknown', 'command_outcome_unknown': True}
                if readiness['saved_results']:
                    accepted = await reject(owner, payload, 'engineering_connection_required', 503)
                    if accepted is not None:
                        return accepted
                    # Only a committed rejection fence rules out an earlier
                    # acceptance of this same command while storage is readable.
                    outcome = {'admission_state': 'rejected', 'dispatch_state': 'not_dispatched', 'inference_attempted': False}
                return JSONResponse({'error': {'code': 'engineering_connection_required', 'message': 'Check durable storage, the gateway host GitHub connection and the engineering worker before starting an autonomous job.',
                                               'failed_stage': 'provider_admission', **outcome}, 'readiness': readiness}, status_code=503)
            try:
                job = await thread_call(service.admit, owner, payload)
            except (ExecutionBindingError, QueueFull, ConversationConflict, ValueError, KeyError, TypeError) as error:
                # Admission has not dispatched work. Preserve its definitive
                # result even if the HTTP response is lost. An accepted command
                # already committed by a concurrent call always takes precedence.
                code = error.code if isinstance(error, ExecutionBindingError) else 'queue_full' if isinstance(error, QueueFull) else 'conversation_conflict' if isinstance(error, ConversationConflict) else 'engineering_state_or_input_changed'
                status = error.status if isinstance(error, ExecutionBindingError) else 429 if isinstance(error, QueueFull) else 409
                if status in {400, 403, 409, 412, 422, 429, 503}:
                    accepted = await reject(owner, payload, code, status)
                    if accepted is not None:
                        return accepted
                raise
            service.wake.set()
            return JSONResponse(public_job(job), status_code=202)
        return await execute(run)

    @app.get('/gateway/engineering/history')
    @app.get('/v1/gateway/engineering/history')
    async def history(request: Request, query: str = '', repository: str = '', state: str = '',
                      limit: int = 25, cursor: str | None = None):
        async def run():
            from v14.engineering_history import search
            return await thread_call(search, service, principal(request), query=query, repository=repository,
                                     job_state=state, limit=limit, cursor=cursor)
        return await execute(run)

    @app.get('/gateway/engineering/jobs')
    @app.get('/v1/gateway/engineering/jobs')
    async def jobs(request: Request):
        async def run():
            rows = await control_call(service.store.list, principal(request))
            return {'jobs': [public_job(row) for row in rows]}
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/batch-plan')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/batch-plan')
    async def integration_batch_plan(job_id: str, request: Request):
        async def run():
            row = await control_call(service.store.get, job_id, principal(request))
            if not row:
                return JSONResponse({'error': {'code': 'unknown_job'}}, status_code=404)
            plan = row.get('data', {}).get('integration_batch')
            if plan is None:
                return JSONResponse({'error': {'code': 'batch_not_enabled_for_job'}}, status_code=409)
            after = int(request.query_params.get('after', '0'))
            limit = int(request.query_params.get('limit', '20'))
            return batch_plan_page(plan, after=after, limit=limit)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}')
    @app.get('/v1/gateway/engineering/jobs/{job_id}')
    async def job(job_id: str, request: Request):
        async def run():
            row = await control_call(service.store.get, job_id, principal(request))
            if not row:
                return JSONResponse({'error': {'code': 'unknown_job'}}, status_code=404)
            after = int(request.query_params.get('after_revision', '-1'))
            if after < -1 or after > row['revision']:
                raise ValueError('Invalid engineering update cursor')
            updates = await control_call(service.store.updates, job_id, after, row['revision'])
            more = len(updates) > 200
            page = updates[:200]
            return dict(public_job(row), updates=page, has_more_updates=more,
                        next_revision=page[-1]['revision'] if more else row['revision'])
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/state')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/state')
    async def reconstructed_state(job_id: str, request: Request):
        async def run():
            raw = request.query_params.get('sequence')
            sequence = None if raw is None else int(raw)
            value = await control_call(service.store.reconstruct, job_id, principal(request), sequence)
            if value is None:
                return JSONResponse({'error': {'code': 'unknown_state_transition'}}, status_code=404)
            state = public_job(value['task'])
            state.pop('server_now', None)
            return JSONResponse({'state': state, 'reconstruction': value['reconstruction']},
                                headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/artifacts/{artifact_id}')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/artifacts/{artifact_id}')
    async def artifact(job_id: str, artifact_id: str, request: Request):
        async def run():
            offset = int(request.query_params.get('offset', '0'))
            length = int(request.query_params.get('length', '65536'))
            owner = principal(request)
            value = await thread_call(service.artifact_page, owner, job_id, artifact_id, offset, length,
                                      request.query_params.get('expected_sha256'))
            # artifact_page revalidates current repository access before and
            # after reading the exact private range. A validator never skips it.
            identity = [service.store.conversations.gateway_id(), getattr(service.store.runtime, 'gateway_instance_id', None),
                        owner, job_id, artifact_id, offset, length, value]
            digest = hashlib.sha256(json.dumps(identity, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
            etag = '"gateway-artifact-v1-' + digest + '"'
            headers = {'ETag': etag, 'Cache-Control': 'private, no-cache, max-age=0, must-revalidate', 'Vary': 'Authorization'}
            if request.headers.get('if-none-match') == etag:
                return Response(status_code=304, headers=headers)
            return JSONResponse(value, headers=headers)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/qualification')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/qualification')
    async def qualification(job_id: str, request: Request):
        from benchmarks.engineering_qualification import snapshot
        async def run():
            return await thread_call(snapshot, service, principal(request), job_id, request.query_params.get('scenario'))
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/checkpoints')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/checkpoints')
    async def checkpoints(job_id: str, request: Request):
        from v14.engineering_checkpoints import history
        async def run():
            value = await thread_call(history, service, principal(request), job_id)
            return _result_page(request, value)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/workspace')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/workspace')
    async def workspace_board(job_id: str, request: Request):
        from v14.workspace_board import snapshot
        async def run():
            value = await thread_call(snapshot, service, principal(request), job_id)
            return JSONResponse(value, headers={'Cache-Control': 'no-store'})
        return await execute(run)

    @app.post('/gateway/engineering/jobs/{job_id}/workspace')
    @app.post('/v1/gateway/engineering/jobs/{job_id}/workspace')
    async def workspace_command(job_id: str, request: Request):
        async def run():
            if request.headers.get('X-Gateway-User-Action') != 'workspace-command':
                raise PermissionError('An explicit workspace action is required')
            return await thread_call(service.workspace_commands.enqueue, principal(request), job_id, await body(request))
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/workspace/source')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/workspace/source')
    async def workspace_source(job_id: str, request: Request, head_sha: str, path: str, start_line: int = 1, line_count: int = 80):
        from v14.workspace_board import source_page
        async def run():
            value = await thread_call(source_page, service, principal(request), job_id, head_sha, path, start_line, line_count)
            return _result_page(request, value)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/workspace/comparison')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/workspace/comparison')
    async def workspace_comparison(job_id: str, request: Request, base_sha: str, head_sha: str,
                                   mode: str = 'merge_base', prefix: str = '', scope: str = 'all',
                                   offset: int = 0, limit: int = 100, detail: str = 'inventory',
                                   manifest_sha256: str = None):
        async def run():
            value = await thread_call(mirror_comparison.page, service, principal(request), job_id, base_sha, head_sha,
                                      mode=mode, prefix=prefix, scope=scope, offset=offset, limit=limit,
                                      detail=detail, expected_manifest=manifest_sha256)
            return _result_page(request, value)
        return await execute(run, github_read_rate=True)

    @app.get('/gateway/engineering/jobs/{job_id}/workspace/tree')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/workspace/tree')
    async def workspace_tree(job_id: str, request: Request, head_sha: str, query: str = '', offset: int = 0):
        from v14.workspace_board import tree_page
        async def run():
            value = await thread_call(tree_page, service, principal(request), job_id, head_sha, query, offset)
            return _result_page(request, value)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/workspace/commands/{command_id}')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/workspace/commands/{command_id}')
    async def workspace_command_receipt(job_id: str, command_id: str, request: Request):
        async def run():
            return await thread_call(service.workspace_commands.read, principal(request), job_id, command_id)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/checkpoints/{check_id}')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/checkpoints/{check_id}')
    async def checkpoint_detail(job_id: str, check_id: str, request: Request, offset: int = 0, left_check_id: str | None = None):
        from v14.engineering_checkpoints import candidate_details
        async def run():
            value = await thread_call(candidate_details, service, principal(request), job_id, check_id, offset, left_check_id)
            return _result_page(request, value)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/operations')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/operations')
    async def operations(job_id: str, request: Request):
        async def run():
            return await thread_call(service.operation_page, principal(request), job_id, int(request.query_params.get('after', '0')))
        return await execute(run)

    @app.post('/gateway/engineering/jobs/{job_id}/{action}')
    @app.post('/v1/gateway/engineering/jobs/{job_id}/{action}')
    async def control(job_id: str, action: str, request: Request):
        async def run():
            owner = principal(request)
            payload = await body(request)
            revision = payload.get('revision')
            if type(revision) is not int or revision < 0:
                raise ValueError('Missing exact job revision')
            if action in {'pause', 'resume'}:
                from v14 import engineering_pause
                allowed = {'revision', 'head_sha', 'previous_pause_id' if action == 'pause' else 'pause_id'}
                if set(payload) - allowed:
                    raise ValueError('Unexpected task control fields')
                if request.headers.get('X-Gateway-User-Action') != action + '-engineering-task':
                    raise PermissionError('Explicit task control required')
                if 'head_sha' not in payload or payload['head_sha'] is not None and not re.fullmatch('[a-f0-9]{40}', str(payload['head_sha'])):
                    raise ValueError('Missing exact checkpoint source')
                if action == 'pause':
                    result = await control_call(engineering_pause.request, service.store, job_id, owner, revision, payload['head_sha'], payload.get('previous_pause_id'))
                    service.wake.set()
                else:
                    result = await thread_call(engineering_pause.resume, service, job_id, owner, revision, payload['head_sha'], payload.get('pause_id'))
            elif action == 'rewind':
                from v14.engineering_checkpoints import rewind
                if request.headers.get('X-Gateway-User-Action') != 'restore-local-candidate':
                    raise PermissionError('Explicit local candidate selection required')
                result = await thread_call(rewind, service, owner, job_id, revision, payload.get('check_id'))
            elif action == 'approve':
                # No AI tool is registered for this endpoint. The Android UI
                # supplies this marker only from its explicit confirmation action.
                if request.headers.get('X-Gateway-User-Action') != 'approve-and-merge':
                    raise PermissionError('Explicit merge action required')
                result = await thread_call(service.approve, job_id, owner, revision, payload['pr'], payload['head_sha'])
            else:
                result = await control_call(service.store.control, job_id, owner, action, revision)
            return public_job(result)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/ownership')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/ownership')
    async def ownership_history(job_id: str, request: Request):
        async def run():
            result = await thread_call(service.store.ownership_history, job_id, principal(request),
                                       int(request.query_params.get('after', '-1')))
            return result if result is not None else JSONResponse({'error': {'code': 'unknown_job'}}, status_code=404)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/trace')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/trace')
    async def execution_trace(job_id: str, request: Request):
        from v14.engineering_trace import history
        async def run():
            result = await thread_call(history, service.store, principal(request), job_id,
                                       int(request.query_params.get('after', '0')))
            return result if result is not None else JSONResponse({'error': {'code': 'unknown_job'}}, status_code=404)
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/evidence')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/evidence')
    async def evidence(job_id: str, request: Request):
        async def run():
            row = await control_call(service.store.get, job_id, principal(request))
            if not row:
                return JSONResponse({'error': {'code': 'unknown_job'}}, status_code=404)
            return await thread_call(service.evidence.page, job_id, int(request.query_params.get('after', '-1')))
        return await execute(run)

    @app.get('/gateway/engineering/jobs/{job_id}/evidence/{receipt_id}')
    @app.get('/v1/gateway/engineering/jobs/{job_id}/evidence/{receipt_id}')
    async def evidence_receipt(job_id: str, receipt_id: str, request: Request):
        async def run():
            row = await control_call(service.store.get, job_id, principal(request))
            if not row:
                return JSONResponse({'error': {'code': 'unknown_job'}}, status_code=404)
            result = await thread_call(service.evidence.read, job_id, receipt_id)
            if result and request.query_params.get('preview') == 'true':
                text = json.dumps(result['payload'], ensure_ascii=False, indent=2)
                return _result_page(request, dict(result, payload=None, preview=text[:16000], truncated=len(text) > 16000))
            return result if result else JSONResponse({'error': {'code': 'unknown_receipt'}}, status_code=404)
        return await execute(run)

    @app.post('/gateway/engineering/webhook')
    @app.post('/v1/gateway/engineering/webhook')
    async def webhook(request: Request):
        async def run():
            owner = principal(request)
            secret = os.getenv('GATEWAY_ENGINEERING_WEBHOOK_SECRET', '')
            if not secret:
                raise PermissionError('Webhook relay is not configured')
            raw = bytearray()
            async for block in request.stream():
                if len(raw) + len(block) > 1024 * 1024:
                    raise ValueError('Webhook exceeds the streaming byte limit')
                raw.extend(block)
            expected = 'sha256=' + hmac.new(secret.encode(), raw, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected, request.headers.get('X-Hub-Signature-256', '')):
                raise PermissionError('Invalid webhook signature')
            # A signed webhook is only a wake-up hint, never authoritative CI
            # evidence or approval. Repeated deliveries cannot repeat a mutation.
            body_digest = hashlib.sha256(raw).hexdigest()
            delivery = request.headers.get('X-GitHub-Delivery', body_digest)
            if not delivery or len(delivery) > 128 or any(not (ch.isalnum() or ch in '-_') for ch in delivery):
                raise ValueError('Invalid webhook delivery identifier')
            payload = json.loads(raw)
            if not isinstance(payload, dict):
                raise ValueError('A webhook payload must be an object')
            accepted = await thread_call(service.store.accept_webhook, owner, delivery, body_digest, payload)
            if not accepted:
                return {'accepted': True, 'duplicate': True, 'reconciliation': 'polling fallback retained'}
            service.wake.set()
            return {'accepted': True, 'reconciliation': 'fresh GitHub reads'}
        return await execute(run)
