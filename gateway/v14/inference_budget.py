"""One token admission contract for interactive and durable selected-model requests."""
from __future__ import annotations

import copy

from v14.execution_binding import ExecutionBindingError, canonical, fingerprint
from v14.graph_context import project_graph


def plan_tokens(payload, capability, counter, *, verification_tokens=0, final_tokens=0, recovery_tokens=0):
    context = capability.get('context_tokens')
    output_limit = capability.get('max_output_tokens')
    if capability.get('limits_verified') is not True or type(context) is not int or context < 256 or type(output_limit) is not int or output_limit <= 0:
        raise ExecutionBindingError('EXECUTION_CONTEXT_UNAVAILABLE', 'Verified context and output limits are required before model admission.')
    for value in (verification_tokens, final_tokens, recovery_tokens):
        if type(value) is not int or value < 0:
            raise ValueError('Invalid completion reserve')
    requested = payload.get('max_tokens', payload.get('max_completion_tokens'))
    explicit = requested is not None
    if explicit and (type(requested) is not int or requested <= 0):
        raise ExecutionBindingError('EXECUTION_OUTPUT_INVALID', 'The selected output allowance must be a positive token count.')
    reserve = verification_tokens + final_tokens + recovery_tokens
    safety = min(1024, max(64, context // 32))
    output = requested if explicit else min(output_limit, max(128, context // 4))
    if output > output_limit:
        raise ExecutionBindingError('EXECUTION_OUTPUT_LIMIT', 'The requested output allowance exceeds the selected runtime limit.')
    tokens, mode = counter(payload)
    if type(tokens) is not int or tokens < 0 or not isinstance(mode, str):
        raise ExecutionBindingError('EXECUTION_TOKEN_COUNT_INVALID', 'The selected tokenizer returned an invalid count.')
    total = tokens + output + safety + reserve
    if total > context:
        error = ExecutionBindingError('EXECUTION_CONTEXT_EXHAUSTED', 'The prompt, selected output allowance and completion reserves do not fit. Retained evidence can be paged; no alternate model was selected.')
        error.budget = {'context_tokens': context, 'input_tokens': tokens, 'output_tokens': output, 'safety_tokens': safety,
                        'verification_tokens': verification_tokens, 'final_tokens': final_tokens, 'recovery_tokens': recovery_tokens,
                        'count_mode': mode, 'remaining_tokens': max(0, context - total)}
        raise error
    return {'schema_version': 1, 'context_tokens': context, 'input_tokens': tokens, 'output_tokens': output,
            'safety_tokens': safety, 'verification_tokens': verification_tokens, 'final_tokens': final_tokens,
            'recovery_tokens': recovery_tokens, 'remaining_tokens': context - total, 'count_mode': mode,
            'input_tokens_measured': mode == 'SELECTED_TOKENIZER', 'explicit_output_preserved': explicit}


def stage_reserves(capability):
    context = capability['context_tokens']
    return {'verification_tokens': min(1024, max(64, context // 32)),
            'final_tokens': min(2048, max(128, context // 16)),
            'recovery_tokens': min(1024, max(64, context // 32))}


def compact_evidence(value, text_limit, *, nodes=2048):
    """Bound traversal and aggregate text, not the durable source.

    Omissions describe the parent container when children are not visited; do
    not allocate a placeholder for every omitted field of a very wide object.
    """
    if type(nodes) is not int or nodes < 1 or type(text_limit) is not int or text_limit < 1:
        raise ValueError('Evidence view limits must be positive integers')
    remaining = [nodes]
    text_remaining = [text_limit * 4]
    omissions = []
    def omit(path, reason, **details):
        if len(omissions) < 255:
            omissions.append(dict(pointer=path, reason=reason, **details))
        elif len(omissions) == 255:
            omissions.append({'pointer': '', 'reason': 'VIEW_OMISSION_LIMIT', 'additional_omissions': 1})
        else:
            omissions[-1]['additional_omissions'] += 1
    def visit(item, path, depth):
        remaining[0] -= 1
        if depth > 16:
            omit(path, 'VIEW_DEPTH_LIMIT')
            return {'available_in_retained_evidence': True, 'view_omitted': True}
        if isinstance(item, str):
            raw = item.encode('utf-8')
            allowance = min(text_limit, text_remaining[0])
            if len(raw) > allowance:
                prefix = raw[:allowance].decode('utf-8', 'ignore')
                text_remaining[0] -= len(prefix.encode('utf-8'))
                identity = fingerprint(item)
                omit(path, 'TOKEN_BUDGET', sha256=identity, byte_length=len(raw), visible_bytes=len(prefix.encode('utf-8')))
                return {'excerpt': prefix, 'complete': False, 'retained_sha256': identity, 'retained_bytes': len(raw)}
            text_remaining[0] -= len(raw)
            return item
        if isinstance(item, dict):
            result = {}
            for key, child in item.items():
                if remaining[0] <= 0 or len(result) >= 64:
                    omit(path, 'VIEW_NODE_LIMIT' if remaining[0] <= 0 else 'VIEW_ITEM_LIMIT', retained_count=len(item), visible_count=len(result))
                    break
                # Untrusted property names also consume tokens. Stop rather than
                # scan arbitrarily many oversized keys or duplicate raw paths.
                if not isinstance(key, str) or len(key.encode('utf-8')) > min(256, text_remaining[0]):
                    omit(path, 'VIEW_KEY_LIMIT', retained_count=len(item), visible_count=len(result))
                    break
                text_remaining[0] -= len(key.encode('utf-8'))
                result[key] = visit(child, path + '/' + key.replace('~', '~0').replace('/', '~1'), depth + 1)
            return result
        if isinstance(item, list):
            result = []
            for child in item:
                if remaining[0] <= 0 or len(result) >= 64:
                    omit(path, 'VIEW_NODE_LIMIT' if remaining[0] <= 0 else 'VIEW_ITEM_LIMIT', retained_count=len(item), visible_count=len(result))
                    break
                result.append(visit(child, path + '/' + str(len(result)), depth + 1))
            return result
        return item
    return visit(value, '', 0), omissions


def fit_engineering_payload(payload, capability, counter):
    """Progressive evidence projection preserves objective, policy and output reserve."""
    import json
    reserves = stage_reserves(capability)
    try:
        return payload, plan_tokens(payload, capability, counter, **reserves), None
    except ExecutionBindingError as error:
        if error.code != 'EXECUTION_CONTEXT_EXHAUSTED':
            raise
    envelope = json.loads(payload['messages'][-1]['content'])
    retained = {name: envelope.get(name) for name in ('evidence', 'historical_memory', 'code_graph')}
    if 'task_context' in envelope:
        retained['task_context'] = envelope['task_context']
    if 'repository_instructions' in envelope:
        retained['repository_instructions'] = envelope['repository_instructions']
    history = envelope.get('conversation_context')
    history_messages = history.get('messages') if isinstance(history, dict) else None
    # Preserve all user constraints, including intervening turns. Only retained
    # assistant prose can relinquish space to the current objective and evidence.
    if isinstance(history_messages, list) and any(isinstance(row, dict) and row.get('role') == 'assistant'
                                                 and isinstance(row.get('content'), str) for row in history_messages):
        retained['conversation_context'] = history
    # Bounded, strictly decreasing views. There is no identical oversized replay.
    source_digest = fingerprint(retained)
    # The host appends the agent assignment after the (potentially huge) diff.
    # Project evidence independently, then count the exact assignment and worker
    # constraints in every candidate. Never dispatch a truncated task or memory.
    evidence = retained['evidence']
    assignment = evidence.get('engineering_assignment') if isinstance(evidence, dict) else None
    protected = {}
    if isinstance(assignment, dict) and assignment.get('authority') == 'ADVISORY_ONLY':
        controls = {'engineering_assignment', 'worker_objective', 'worker_role', 'scope_paths',
                    'permitted_tools', 'remaining_calls', 'output_schema', 'stopping_condition',
                    'synthesis_requested', 'format_repair', 'task_assignment'}
        protected = {key: value for key, value in evidence.items() if key in controls}
        retained['evidence'] = {key: value for key, value in evidence.items() if key not in controls}
    for limit in (4096, 2048, 1024, 512, 256):
        nodes = min(2048, max(32, limit // 8))
        body = dict(envelope)
        # Graph anchors have their own bounded allocation. A wide file/log
        # container must not consume the entire traversal before graph context.
        graph_budget = min(4096, max(1024, limit))
        graph_view = project_graph(retained['code_graph'], graph_budget)
        sources = {name: value for name, value in retained.items() if name not in {'code_graph', 'repository_instructions', 'task_context', 'conversation_context'}}
        evidence = sources.get('evidence')
        windows = evidence.get('workspace_receipts') if isinstance(evidence, dict) else None
        if windows:
            # Reserve independent slices for the latest actions before sharing
            # space with older file prefixes and contextual metadata.
            receipts, receipt_omissions = [], []
            for index, receipt in enumerate(windows[:2]):
                page, omitted = compact_evidence(receipt, limit if index == 0 else max(128, limit // 2), nodes=64)
                receipts.append(page)
                receipt_omissions.extend(dict(row, pointer='/evidence/workspace_receipts/' + str(index) + row['pointer']) for row in omitted[:12])
            sources['evidence'] = {key: value for key, value in evidence.items() if key != 'workspace_receipts'}
            projected, omissions = compact_evidence(sources, max(128, limit // 2), nodes=nodes)
            projected.setdefault('evidence', {})['workspace_receipts'] = receipts
            omissions = (receipt_omissions + omissions)[:32]
        else:
            projected, omissions = compact_evidence(sources, limit, nodes=nodes)
        if protected:
            projected.setdefault('evidence', {}).update(protected)
        projected['code_graph'] = graph_view
        if 'task_context' in retained:
            from v14.task_context import project_bundle
            projected['task_context'] = project_bundle(retained['task_context'], min(4096, max(1024, limit)))
        if 'conversation_context' in retained:
            assistant_budget = max(128, limit // 2)
            messages = []
            for index in range(len(history_messages) - 1, -1, -1):
                row = history_messages[index]
                if isinstance(row, dict) and row.get('role') == 'assistant' and isinstance(row.get('content'), str):
                    raw = row['content'].encode('utf-8')
                    if len(raw) > assistant_budget:
                        excerpt = raw[:assistant_budget].decode('utf-8', errors='ignore')
                        row = dict(row, content=excerpt, content_complete=False, original_utf8_bytes=len(raw))
                        omissions = [*omissions, {'pointer': f'/conversation_context/messages/{index}/content',
                                      'reason': 'PRIOR_ASSISTANT_TEXT', 'retained_bytes': len(raw),
                                      'visible_bytes': len(excerpt.encode('utf-8'))}][:32]
                    assistant_budget = max(0, assistant_budget - len(raw))
                messages.append(row)
            projected['conversation_context'] = dict(history, messages=list(reversed(messages)))
        if 'repository_instructions' in retained:
            # Instruction identities are never abbreviated into unusable paths
            # or blob IDs. Only their text is excerpted; the original remains
            # in the pinned job workspace and can be paged with read.
            rules = retained['repository_instructions']
            count = min(len(rules), max(1, min(16, limit // 256)))
            rule_views, rule_omissions = [], []
            for index, rule in enumerate(rules[:count]):
                text, missing = compact_evidence(rule['text'], max(128, limit // max(1, count)), nodes=1)
                rule_views.append({'path': rule['path'], 'blob_sha': rule['blob_sha'], 'text': text})
                rule_omissions.extend(dict(row, pointer='/repository_instructions/' + str(index) + '/text' + row['pointer']) for row in missing)
            if count < len(rules):
                rule_omissions.append({'pointer': '/repository_instructions', 'reason': 'VIEW_ITEM_LIMIT',
                                       'retained_count': len(rules), 'visible_count': count})
            projected['repository_instructions'] = rule_views
            omissions = (rule_omissions + omissions)[:32]
        # Replace every retained source, including fields omitted at the root,
        # so exhaustion never restores the unbounded original into the view.
        projected = {name: projected.get(name, {'available_in_retained_evidence': True, 'view_omitted': True}) for name in retained}
        body.update(projected)
        body['evidence_view'] = {'complete': False, 'retained_digest': source_digest, 'omissions': omissions,
                                 'instruction': 'Omitted evidence and repository instructions remain stored. Page their pinned paths with read before relying on missing content. Do not claim omitted guidance was reviewed or uncovered requirements passed.'}
        candidate = copy.deepcopy(payload)
        candidate['messages'][-1]['content'] = canonical(body)
        try:
            budget = plan_tokens(candidate, capability, counter, **reserves)
            return candidate, budget, {'reason': 'CONTEXT_BUDGET', 'source_digest': source_digest,
                                      'view_digest': fingerprint(projected), 'text_slice_bytes': limit, 'view_node_limit': nodes,
                                      'graph_byte_budget': graph_budget, 'graph_view_bytes': len(canonical(graph_view).encode()),
                                      'graph_view_nodes': len(graph_view.get('nodes', [])) if isinstance(graph_view, dict) and isinstance(graph_view.get('nodes'), list) else 0,
                                      'omissions': omissions, 'objective_preserved': True, 'completion_reserves_preserved': True}
        except ExecutionBindingError as error:
            if error.code != 'EXECUTION_CONTEXT_EXHAUSTED':
                raise
    raise ExecutionBindingError('EXECUTION_CONTEXT_EXHAUSTED', 'Even the bounded evidence view does not fit the selected model. Confirmed work is retained; request a smaller stage or explicitly change the selected profile.')
