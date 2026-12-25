"""Exact catalog-bound dispatch; display labels and alias prefixes are not owners."""
import collections
from contextlib import contextmanager
import copy
import hashlib
import json
import re
import uuid
import threading
from gateway_security import current_device
from v14.actions import ActionLedger, ActionReplay, ExternalOutcomeUnknown, current_gateway_job_id, current_gateway_tool_call_id, logical_action_id
from v14.contracts import SchemaValidationError, validate_arguments, CompiledContract, model_schema
from v14.engineering_secret_scan import connected_credentials, tool_projection
from v14.github import ImmutableGitHubReads
from v14.operations import IMMUTABLE_READ, MUTATION, MUTABLE_READ, operation_class, select_equivalent
from v14.tool_gate import require_admission, visible_tools


_COMPILED_SCHEMA_LIMIT = 2048


class CatalogBindingError(ValueError):
    pass


def install_exact_routing(runtime):
    ledger = ActionLedger(runtime)
    runtime.gateway_action_ledger = ledger
    immutable_reads = ImmutableGitHubReads()
    runtime.gateway_github_reads = immutable_reads
    original_catalog = runtime.get_all_mcp_tools
    compiled = collections.OrderedDict()
    state_lock = threading.RLock()
    runtime.gateway_schema_rejections = {}
    runtime.gateway_schema_metrics = {'compiled': 0, 'cacheHits': 0, 'rejected': 0}
    def revision(servers):
        return hashlib.sha256(json.dumps(servers,sort_keys=True,separators=(',',':'),default=str).encode()).hexdigest()
    def check_scope():
        check = getattr(getattr(runtime, 'gateway_catalogue', None), 'check_discovery_scope', None)
        if callable(check):
            check()

    @contextmanager
    def contract_batch():
        # Delay admission of new entries until the entire scan has had a
        # chance to reuse retained schemas, even when the catalog exceeds capacity.
        with state_lock:
            pending = collections.OrderedDict()
            def lookup(schema):
                key = hashlib.sha256(json.dumps(schema, sort_keys=True, separators=(',', ':')).encode()).digest()
                if key in compiled:
                    result = compiled[key]
                    compiled.move_to_end(key)
                    runtime.gateway_schema_metrics['cacheHits'] += 1
                elif key in pending:
                    result = pending[key]
                    pending.move_to_end(key)
                    runtime.gateway_schema_metrics['cacheHits'] += 1
                else:
                    try:
                        execution = CompiledContract(schema)
                        result = (execution, model_schema(execution), None)
                        runtime.gateway_schema_metrics['compiled'] += 1
                    except SchemaValidationError as exc:
                        result = (None, None, str(exc))
                        runtime.gateway_schema_metrics['rejected'] += 1
                    if len(pending) == _COMPILED_SCHEMA_LIMIT:
                        pending.popitem(last=False)
                    pending[key] = result
                return result
            try:
                yield lookup
            finally:
                for key, result in pending.items():
                    if len(compiled) == _COMPILED_SCHEMA_LIMIT:
                        compiled.popitem(last=False)
                    compiled[key] = result

    def validate_discovered(schemas):
        with contract_batch() as lookup:
            for schema in schemas:
                _, _, rejection = lookup(schema)
                if rejection:
                    raise SchemaValidationError(rejection)
    runtime.gateway_validate_discovered_schemas = validate_discovered

    def compile_catalog(force_refresh=False):
        definitions = original_catalog(force_refresh)
        check_scope()
        names = [item['function'].get('name') for item in definitions
                 if isinstance(item, dict) and isinstance(item.get('function'), dict)
                 and isinstance(item['function'].get('name'), str)]
        counts = collections.Counter(names)
        valid = []
        servers = runtime.load_mcp_config()
        config_revision = revision(servers)
        next_admitted = {}
        with contract_batch() as lookup:
            for item in definitions:
                if not isinstance(item, dict) or not isinstance(item.get('function'), dict):
                    continue
                fn = item['function']
                name = fn.get('name')
                if not isinstance(name, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,128}', name) or counts[name] != 1:
                    continue
                meta = runtime.mcp_tool_metadata.get(name, {})
                if meta.get('server') not in servers or not isinstance(meta.get('tool'), str) or name != meta['server'] + '_' + meta['tool']:
                    continue
                schema = meta.get('inputSchema', fn.get('parameters', {}))
                if not isinstance(schema, dict):
                    continue
                execution, presentation, rejection = lookup(schema)
                if rejection:
                    runtime.gateway_schema_rejections[name] = {'revision':config_revision,'reason':rejection}
                    continue
                runtime.gateway_schema_rejections.pop(name,None)
                next_admitted[name] = (execution,config_revision,dict(meta))
                valid.append(dict(item, function=dict(fn, description=str(fn.get('description',''))[:240], parameters=copy.deepcopy(presentation))))
            valid = select_equivalent(valid,runtime.mcp_tool_metadata)
            if revision(runtime.load_mcp_config()) != config_revision:
                raise CatalogBindingError('Connection revision changed during catalogue compilation')
        with runtime.mcp_cache_lock:
            scoped = getattr(getattr(runtime, 'gateway_catalogue', None), 'has_discovery_scope', None)
            if not callable(scoped) or not scoped():
                runtime.mcp_tools_cache = list(valid)
        return valid, next_admitted

    def catalog(force_refresh=False):
        # The shared cache keeps every admitted tool; each caller sees only its own.
        return visible_tools(compile_catalog(force_refresh)[0], runtime.mcp_tool_metadata, current_device.get())

    def dispatch(name, arguments, progress_callback=None, cancel_event=None, call_id=None):
        from v14.github_credential_use import (GitHubCredentialAdmissionRejected, mcp_credential_guard,
            require_mcp_github_credential_use, require_mcp_github_dispatch_admission)
        definitions, bindings = compile_catalog()
        definitions = {item['function']['name']: item for item in definitions}
        if name not in definitions:
            raise CatalogBindingError('Unknown, disabled, malformed or ambiguous gateway tool binding')
        snapshot = bindings.get(name)
        if snapshot is None:
            raise CatalogBindingError("Binding changed during dispatch admission")
        schema, config_revision, meta = snapshot
        current_configs = runtime.load_mcp_config()
        from v14.exclusive_tools import require_dispatch_binding
        require_dispatch_binding(name, definitions[name], meta, current_configs)
        if meta['server'] not in current_configs:
            raise CatalogBindingError('Connection no longer enabled')
        if revision(current_configs) != config_revision:
            raise CatalogBindingError('Connection revision changed before dispatch')
        check_policy = mcp_credential_guard([(meta['server'], current_configs[meta['server']])])
        try:
            validate_arguments(schema, arguments)
        except SchemaValidationError as exc:
            raise CatalogBindingError('Tool arguments did not satisfy the admitted schema') from exc
        if cancel_event is not None and cancel_event.is_set():
            raise InterruptedError('Tool canceled before dispatch')
        schema_digest = schema.digest
        binding = {'server': meta['server'], 'tool': meta['tool'], 'schemaDigest': schema_digest,
                   'bindingRevision': 'gptmobile.tool-binding.v2', 'connectionRevision': config_revision}
        model_call_id = str(call_id or current_gateway_tool_call_id.get() or "") or None
        job_id = str(current_gateway_job_id.get() or ("internal_" + model_call_id if model_call_id else "internal_" + uuid.uuid4().hex))
        principal_id = str(current_device.get() or 'unowned')
        kind = operation_class(meta['tool'], arguments)
        # Before the ledger, replay and I/O: a refused call has no external outcome.
        require_admission(principal_id, name, meta, arguments, definitions[name])
        if kind != MUTATION:
            # Scope even the replay path. Credential and schema revisions can
            # remain unchanged while the selected authorization scope changes.
            scope = meta.get('authorizationScope')
            if scope is not None and (not isinstance(scope, str) or not scope.strip() or len(scope) > 256):
                raise CatalogBindingError('Invalid read authorization scope')
            binding['readScope'] = scope
            binding['readPolicy'] = 'endpoint-selector-v1'
        def require_current_scope():
            if kind != MUTATION:
                current = runtime.mcp_tool_metadata.get(name)
                if (not current or current.get('authorizationScope') != scope
                        or current.get('server') != binding['server'] or current.get('tool') != binding['tool']):
                    raise CatalogBindingError('Read authorization scope changed')
        identity_binding = dict(binding)
        if kind == MUTABLE_READ:
            identity_binding['observationId'] = model_call_id or uuid.uuid4().hex
        credentials = connected_credentials(current_configs, meta['server'])
        action_id = logical_action_id(job_id, identity_binding, arguments)
        decision = ledger.begin(principal_id, job_id, action_id, binding, arguments, model_call_id=model_call_id, operation_kind=kind)
        if isinstance(decision, ActionReplay):
            current_configs = runtime.load_mcp_config()
            if revision(current_configs) != config_revision:
                raise CatalogBindingError('Connection revision changed while reading its receipt')
            require_mcp_github_credential_use(meta['server'], current_configs.get(meta['server']))
            require_current_scope()
            # Receipts saved by older installations predate output filtering.
            projected = tool_projection(decision.result, credentials)
            check_policy()
            return projected
        if decision is not None:
            raise ExternalOutcomeUnknown('Prior gateway action state is not replayable')
        locally_rejected = False
        try:
            def invoke():
                nonlocal locally_rejected
                # Recheck connection revision after queueing, immediately before I/O.
                check_scope()
                current_configs = runtime.load_mcp_config()
                require_dispatch_binding(name, definitions[name], meta, current_configs)
                if revision(current_configs) != config_revision:
                    raise CatalogBindingError('Connection revision changed before tool I/O')
                try:
                    require_mcp_github_dispatch_admission(meta['server'], current_configs.get(meta['server']), check_policy)
                except GitHubCredentialAdmissionRejected as error:
                    ledger.reject_before_dispatch(principal_id, job_id, action_id, str(error))
                    locally_rejected = True
                    raise
                require_current_scope()
                def progress(event):
                    check_policy()
                    return progress_callback(tool_projection(event, credentials))
                try:
                    reply = runtime.mcp_call(meta['server'], 'tools/call', {'name': meta['tool'], 'arguments': arguments},
                                             progress_callback=progress if progress_callback else None, cancel_event=cancel_event)
                except Exception as error:
                    # Keep ordinary transport types/statuses for the scheduler. Never
                    # forward a diagnostic that echoes a credential to the caller.
                    if tool_projection(str(error), credentials) != str(error):
                        raise ExternalOutcomeUnknown('Tool diagnostic withheld. Verify the operation before retrying.') from None
                    raise
                # Project before immutable read sharing and durable action retention.
                return tool_projection(reply, credentials)
            if kind == IMMUTABLE_READ and principal_id != 'unowned':
                cache_key = immutable_reads.key(principal_id, binding, arguments)
                result = immutable_reads.execute(cache_key, invoke, cancel_event)
                current_configs = runtime.load_mcp_config()
                if revision(current_configs) != config_revision:
                    raise CatalogBindingError('Connection revision changed while reading')
                require_mcp_github_credential_use(meta['server'], current_configs.get(meta['server']))
            else:
                result = invoke()
            require_current_scope()
        except BaseException:
            if not locally_rejected:
                ledger.uncertain(principal_id, job_id, action_id)
            raise
        # Keep a confirmed write known even if policy changed during I/O.
        # The caller cannot see it until a separately admitted recovery.
        receipt = ledger.finish(principal_id, job_id, action_id, result)
        check_policy()
        return receipt
    runtime.get_all_mcp_tools = catalog
    runtime._execute_mcp_tool_single = dispatch
