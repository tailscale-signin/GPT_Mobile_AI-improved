"""Versioned, server-owned admission contract for chat, tools, and isolated photos.

The initial capability excludes tools and provider substitution. Broader execution
must negotiate a new capability after its dispatch boundaries are qualified.
"""
import hashlib
import json
import uuid
from contextvars import ContextVar

from gateway_v13_runtime import has_llama_reasoning, serialized_reasoning_controls
from v14.execution_binding import ExecutionBindingError

LEVELS = frozenset({'instant', 'fast', 'medium', 'high', 'extra_high', 'pro', 'ultra'})
DEFAULT_REASONING = {'instant': 'none', 'fast': 'low', 'medium': 'medium', 'high': 'high',
                     'extra_high': 'high', 'pro': 'xhigh', 'ultra': 'xhigh'}
CAPABILITY = 'gptmobile.gateway.exclusive-text.v2'
OWNERS = ('inference', 'orchestration', 'planning', 'context', 'tools',
          'verification', 'recovery', 'finalization')


def digest(value):
    encoded = json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False)
    return 'sha256:' + hashlib.sha256(encoded.encode('utf-8')).hexdigest()


def reject(code, message, status=400):
    raise ExecutionBindingError(code, message, status)


def admit(payload, principal, installation, *, durable, can_chat, runtime=None):
    """Validate untrusted intent and replace it with a server-owned snapshot."""
    metadata = payload.get('gateway') or {}
    intent = metadata.get('exclusive_execution')
    if intent is None:
        return None
    if not durable:
        reject('EXCLUSIVE_STORAGE_UNAVAILABLE', 'Exclusive execution requires durable storage.', 503)
    if not can_chat or principal == 'network:shared' or not principal or not installation:
        reject('EXCLUSIVE_IDENTITY_REQUIRED', 'Exclusive execution requires a verified installation and principal.', 403)
    if not isinstance(intent, dict) or (set(intent) - {'webFilters'}) not in ({'version', 'level'}, {'version', 'level', 'marketplace'}, {'version', 'level', 'marketplace', 'max_calls'}) or type(intent['version']) is not int or intent['version'] not in (2, 3, 4) or not isinstance(intent['level'], str) or intent['level'] not in LEVELS:
        reject('EXCLUSIVE_CONTRACT_UNSUPPORTED', 'Unsupported exclusive execution contract.')
    if metadata.get('store_conversation') is not True or not all(metadata.get(k) for k in ('command_id', 'client_conversation_id', 'profile_id')):
        reject('EXCLUSIVE_DURABILITY_REQUIRED', 'Exclusive execution requires a persistent command and profile.')
    # Client-provided tool definitions and continuations would transfer execution
    # ownership to the phone. Reject them even when a client requests tool_choice=none.
    vision = intent['version'] == 4
    if any(key.startswith('_') for key in payload) or not vision and any(
            not isinstance(m, dict) or not isinstance(m.get('content'), str)
            for m in payload.get('messages', [])):
        reject('EXCLUSIVE_TEXT_REQUIRED', 'Exclusive text execution requires plain text messages.')
    if payload.get('tools') or payload.get('functions') or any(
            m.get('role') in {'tool', 'function'} or m.get('tool_calls') or m.get('function_call')
            for m in payload.get('messages', []) if isinstance(m, dict)):
        reject('EXCLUSIVE_CLIENT_TOOLS_FORBIDDEN', 'This exclusive capability accepts text conversations only.')
    if payload.get('tool_choice') not in (None, 'none', 'auto') or payload.get('function_call') not in (None, 'none', 'auto'):
        reject('EXCLUSIVE_CLIENT_TOOLS_FORBIDDEN', 'Client tool dispatch is unavailable in this capability.')
    model = payload.get('model')
    if not isinstance(model, str) or not model.strip() or len(model) > 256:
        reject('EXCLUSIVE_MODEL_INVALID', 'Select an explicit Gateway model.')
    if vision:
        from v14.exclusive_vision import local_route, media_fingerprint
        if (set(intent) != {'version', 'level'} or runtime is None or
                any(k in payload for k in ('models', 'provider', 'plugins', 'transforms', 'gateway_memory'))):
            reject('EXCLUSIVE_CONTRACT_UNSUPPORTED', 'Photo chat accepts a single selected local model without tools.')
        provider, _ = local_route(runtime, model)
        photos = media_fingerprint(payload.get('messages'))
    bindings = {}
    if 'max_calls' in intent and (type(intent['max_calls']) is not int or not 1 <= intent['max_calls'] <= 128):
        reject('EXCLUSIVE_CONTRACT_UNSUPPORTED', 'Invalid tool call limit.')
    if 'marketplace' in intent and (intent['version'] != 3 or not isinstance(intent['marketplace'], dict) or not intent['marketplace']):
        reject('EXCLUSIVE_CONTRACT_UNSUPPORTED', 'Unsupported public plugin selection.')
    filters = None
    if 'webFilters' in intent:
        from v14.web_filters import normalize
        from v14.web_crawl_policy import WebError
        if intent['version'] != 3 or not isinstance(intent['webFilters'], dict):
            reject('EXCLUSIVE_CONTRACT_UNSUPPORTED', 'Unsupported web options.')
        try:
            filters = normalize(intent['webFilters'])
        except WebError:
            reject('INVALID_WEB_FILTERS', 'Check the selected web restrictions.')
    if intent['version'] == 3:
        if runtime is None:
            reject('EXCLUSIVE_TOOL_POLICY_UNAVAILABLE', 'Gateway tool policy is unavailable.', 503)
        from v14.exclusive_tools import catalog
        _, bindings = catalog(runtime, intent.get('marketplace'), principal, installation, filters)
    contract = {
        'version': intent['version'], 'mode': 'GATEWAY_EXCLUSIVE', 'installation': installation,
        'principal': principal, 'command_id': metadata['command_id'],
        'profile_id': metadata['profile_id'], 'model': model, 'level': intent['level'],
        'owners': {name: 'GATEWAY' for name in OWNERS},
        'permissions': {'tools': bindings if intent['version'] == 3 else []}, 'fallback': False,
        'budget': metadata.get('budget') or {},
    }
    if filters:
        contract['webFilters'] = filters
    if vision:
        contract.update(photos=photos, photo_provider=provider)
    if 'marketplace' in intent:
        contract['marketplace'] = json.loads(json.dumps(intent['marketplace']))
        if 'max_calls' in intent:
            contract['max_calls'] = intent['max_calls']
    contract['hash'] = digest(contract)
    # No caller-controlled flag can re-enable local tools during execution.
    payload.pop('tools', None)
    payload.pop('functions', None)
    payload.pop('function_call', None)
    payload['tool_choice'] = 'none'
    metadata['exclusive_execution'] = contract
    payload['gateway'] = metadata
    return contract


def verify(contract, *, principal, installation, model):
    if not isinstance(contract, dict):
        reject('EXCLUSIVE_CONTRACT_MISSING', 'The saved execution contract is missing.', 409)
    unsigned = {k: v for k, v in contract.items() if k != 'hash'}
    permissions = contract.get('permissions')
    valid_permissions = (permissions == {'tools': []} if contract.get('version') in (2, 4) else
                         isinstance(permissions, dict) and set(permissions) == {'tools'}
                         and isinstance(permissions['tools'], dict))
    if (contract.get('version') not in (2, 3, 4)
            or contract.get('version') == 4 and (contract.get('photo_provider') not in ('LLAMA', 'OLLAMA')
                                                 or not isinstance(contract.get('photos'), dict)) or contract.get('mode') != 'GATEWAY_EXCLUSIVE'
            or contract.get('hash') != digest(unsigned) or contract.get('principal') != principal
            or contract.get('installation') != installation or contract.get('model') != model
            or contract.get('fallback') is not False or not valid_permissions
            or contract.get('owners') != {name: 'GATEWAY' for name in OWNERS}):
        reject('EXCLUSIVE_CONTRACT_CHANGED', 'The saved execution contract no longer matches its owner or route.', 409)
    return contract


def receipt(contract):
    return {'execution_mode': contract['mode'], 'execution_owner': 'GATEWAY',
            'policy_hash': contract['hash'], 'requested_intelligence': contract['level'],
            'client_connection_required': False, 'execution_contract': contract}


def text_round_settings(payload):
    """Pass only request-scoped controls into the isolated text round.

    Explicit provider controls take precedence over the level default. A backend
    may reject or ignore these controls, so they are not effective measurements.
    """
    observer = physical_observer.get()
    if observer is None:
        raise RuntimeError('Exclusive text round requires an active contract.')
    contract, _ = observer[:2]
    effort = payload.get('reasoning_effort')
    budget = payload.get('reasoning_budget_tokens', payload.get('thinking_budget_tokens'))
    supplied = has_llama_reasoning(payload)
    if not supplied:
        effort = DEFAULT_REASONING[contract['level']]
    return {'request_role': 'primary', 'client_tool_choice': 'none',
            'client_llama_controls': supplied,
            'client_reasoning_effort': effort, 'client_thinking_budget_tokens': budget,
            'original_max_tokens': payload.get('max_tokens')}


def recover_unstarted(db, public, now):
    """Requeue only an exclusive job proven never to have reserved inference.

    Called during exclusive state-directory ownership, before workers start.
    The caller commits the changed public job in the same transaction. An
    uncertain or reserved physical request is never replayed automatically.
    """
    if (public.get('execution_mode') != 'GATEWAY_EXCLUSIVE'
            or public.get('status') not in {'running', 'resuming'}
            or public.get('model_invocations') or public.get('cancellation_requested')):
        return False
    row = db.execute("SELECT principal,payload_json,deadline FROM gateway_generation_admissions "
                     "WHERE job_id=? AND dispatch_state='dispatched'", (public.get('job_id'),)).fetchone()
    if not row or not row['payload_json'] or row['deadline'] <= now:
        return False
    try:
        installation = db.execute("SELECT value FROM gateway_installation WHERE key='gateway_id'").fetchone()
        if not installation or not installation[0] or public.get('gateway_id') != installation[0]:
            return False
        payload = json.loads(row['payload_json'])
        metadata = payload['gateway']
        contract = metadata['exclusive_execution']
        verify(contract, principal=row['principal'], installation=public.get('gateway_id'), model=public.get('model'))
        if (public.get('principal_id') != row['principal'] or public.get('policy_hash') != contract['hash']
                or public.get('execution_contract') != contract
                or metadata.get('command_id') != contract.get('command_id')
                or metadata.get('profile_id') != contract.get('profile_id')
                or payload.get('model') != contract.get('model')
                or payload.get('tools') or payload.get('functions') or payload.get('tool_choice') != 'none'):
            return False
    except (ValueError, KeyError, TypeError):
        return False
    changed = db.execute("UPDATE gateway_generation_admissions SET dispatch_state='queued' "
                         "WHERE job_id=? AND dispatch_state='dispatched' AND payload_json IS NOT NULL",
                         (public['job_id'],))
    if changed.rowcount != 1:
        return False
    public.update(status='queued', stage='queued', queue_reason='recovered_before_inference',
                  started_at=None, updated_at=now)
    return True


def checkpoint_invocations(public):
    records = public.get('model_invocations') or []
    if not records or any(row.get('state') != 'RESPONSE_OBSERVED' for row in records):
        return None
    return digest(records)


def save_text_checkpoint(journal, public, result):
    """Store only the visible draft at a completed, tool-free stage boundary."""
    contract = public.get('execution_contract') or {}
    stamp = checkpoint_invocations(public)
    content = ((result.get('choices') or [{}])[0].get('message') or {}).get('content')
    if contract.get('version') != 2 or not stamp or not isinstance(content, str) or not 0 < len(content) <= 64000:
        return
    draft = json.dumps({'choices': [{'message': {'role': 'assistant', 'content': content}}]})
    journal.tx(lambda db: db.execute(
        'INSERT OR REPLACE INTO gateway_reasoning_checkpoints VALUES(?,?,?,?)',
        (public['job_id'], contract['hash'], stamp, draft)))


def load_text_checkpoint(db, public):
    contract = public.get('execution_contract') or {}
    if contract.get('version') != 2:
        return None
    if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_reasoning_checkpoints'").fetchone():
        return None
    row = db.execute('SELECT * FROM gateway_reasoning_checkpoints WHERE job_id=?', (public['job_id'],)).fetchone()
    if not row or row['contract_hash'] != contract.get('hash') or not checkpoint_invocations(public):
        return None
    if row['invocation_hash'] != checkpoint_invocations(public):
        return None
    try:
        draft = json.loads(row['draft_json'])
        content = draft['choices'][0]['message']['content']
        return draft if isinstance(content, str) and 0 < len(content) <= 64000 else None
    except (ValueError, KeyError, IndexError, TypeError):
        return None


def recover_text_checkpoint(db, public, now):
    """Resume only when no inference was dispatched after the saved boundary."""
    if (public.get('status') not in {'running', 'resuming'} or public.get('cancellation_requested')
            or public.get('execution_mode') != 'GATEWAY_EXCLUSIVE'
            or load_text_checkpoint(db, public) is None):
        return False
    candidate = dict(public, model_invocations=[])
    if not recover_unstarted(db, candidate, now):
        return False
    for key in ('status', 'stage', 'started_at', 'updated_at'):
        public[key] = candidate[key]
    public['queue_reason'] = 'recovered_checkpoint'
    public['reasoning_resume_checkpoint'] = True
    return True


# Bound only inside the physical worker. The callback persists each observation
# in the canonical job journal before the worker proceeds.
physical_observer = ContextVar('exclusive_physical_observer', default=None)
reasoning_ledger = ContextVar('exclusive_reasoning_ledger', default=None)
reasoning_invocation = ContextVar('exclusive_reasoning_invocation', default=None)


def before_dispatch(url, payload):
    observer = physical_observer.get()
    if observer is None:
        return
    contract, persist = observer[:2]
    if contract['version'] == 3:
        from v14.exclusive_tools import validate_wire_tools
        if not isinstance(payload, dict) or payload.get('model') != contract['model']:
            reject('EXCLUSIVE_DISPATCH_MISMATCH', 'The physical model changed.', 409)
        validate_wire_tools(payload, contract)
    elif (not isinstance(payload, dict) or payload.get('model') != contract['model']
            or payload.get('tools') or payload.get('functions') or payload.get('function_call')
            or payload.get('tool_choice') not in (None, 'none')):
        reject('EXCLUSIVE_DISPATCH_MISMATCH', 'The physical request differs from the accepted exclusive contract.', 409)
    # The shared runtime may remove tool_choice when its tool list is empty.
    # Reassert the accepted restriction at the physical provider boundary.
    if contract['version'] == 4:
        from v14.exclusive_vision import verify_photos
        verify_photos(contract, url, payload)
    if contract['version'] in (2, 4):
        payload['tool_choice'] = 'none'
    invocation = 'inv_' + uuid.uuid4().hex
    ledger = reasoning_ledger.get()
    reserved = ledger.reserve(invocation, payload) if ledger else None
    reasoning_invocation.set(invocation)
    record = {'invocation_id': invocation, 'state': 'DISPATCH_RESERVED',
              'requested_model': contract['model'], 'reported_model': None,
              'serialized_reasoning_controls': serialized_reasoning_controls(payload),
              'endpoint_digest': hashlib.sha256(url.encode('utf-8')).hexdigest(),
              'input_tokens': None, 'output_tokens': None, 'reasoning_tokens': None}
    if reserved is not None:
        record['reasoning_reserved_tokens'] = reserved
    persist('begin', record)


def observe_response(data, response):
    observer = physical_observer.get()
    if observer is None or not isinstance(data, dict):
        return
    _, persist = observer[:2]
    usage = data.get('usage') if isinstance(data.get('usage'), dict) else {}
    details = usage.get('completion_tokens_details')
    details = details if isinstance(details, dict) else {}
    def count(value):
        return value if type(value) is int and 0 <= value <= 16777216 else None
    model = data.get('model')
    contract, _ = observer[:2]
    if contract['version'] == 4 and (not isinstance(model, str) or data.get('remote_model') or data.get('remote_host')):
        persist('response', {'invocation_id': reasoning_invocation.get(), 'state': 'MODEL_IDENTITY_MISMATCH', 'reported_model': None})
        reject('EXCLUSIVE_MODEL_MISMATCH', 'The selected local vision model could not be verified.', 502)
    if isinstance(model, str) and model != contract['model']:
        persist('response', {'invocation_id': reasoning_invocation.get(), 'state': 'MODEL_IDENTITY_MISMATCH', 'reported_model': model[:256]})
        reject('EXCLUSIVE_MODEL_MISMATCH', 'The backend reported a different model.', 502)
    ledger = reasoning_ledger.get()
    reasoning = count(details.get('reasoning_tokens'))
    if ledger:
        ledger.settle(reasoning_invocation.get(), reasoning)
    control_status = {}
    if ledger and ledger.policy.ceiling == 0:
        control_status['reasoning_control_status'] = (
            'INHERENT_REASONING_OBSERVED' if reasoning else
            'NO_REASONING_REPORTED' if reasoning == 0 else 'EFFECT_UNVERIFIED')
    persist('response', {'invocation_id': reasoning_invocation.get(), 'state': 'RESPONSE_OBSERVED', **control_status,
                         'reported_model': model if isinstance(model, str) and len(model) <= 256 else None,
                         'input_tokens': count(usage.get('prompt_tokens')),
                         'output_tokens': count(usage.get('completion_tokens')),
                         'reasoning_tokens': count(details.get('reasoning_tokens'))})
