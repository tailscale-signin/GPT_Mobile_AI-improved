"""Gateway v13 protocol/context primitives; no network or model dependencies."""
from __future__ import annotations

import copy
import hashlib
import json
import re
import time


class GatewayContractError(ValueError):
    def __init__(self, message, code="invalid_request", status=400, *, details=None):
        super().__init__(message)
        self.code = code
        self.status = status
        self.details = copy.deepcopy(details or {})

    def error_payload(self, job_id=None):
        """Only callers supply safe metadata; raw backend bodies never enter this envelope."""
        error = {"message": str(self), "type": "gateway_contract_error", "code": self.code,
                 "retryable": self.code in {"backend_timeout", "backend_stream_interrupted"},
                 **copy.deepcopy(self.details)}
        if job_id:
            error["job_id"] = job_id
        return error


def backend_error_details(error, status=None):
    """Safe, response-derived error identity without a prompt or traceback excerpt."""
    message = error.get("message") if isinstance(error, dict) else error
    details = {"origin": "backend"}
    if isinstance(status, int):
        details["backend_status"] = status
    if isinstance(message, str):
        details["backend_error_digest"] = hashlib.sha256(message.encode("utf-8")).hexdigest()
    for original, target in (("code", "backend_error_code"), ("type", "backend_error_type")):
        value = error.get(original) if isinstance(error, dict) else None
        if type(value) is int or isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", value):
            details[target] = value
    return details


def backend_template_error(error, status=None):
    """Known template rejection is deterministic even when reported as HTTP 500."""
    message = error.get("message") if isinstance(error, dict) else error
    if not isinstance(message, str):
        return None
    lowered = message[:65536].lower()
    patterns = (
        ("backend_system_message_position", "The backend template requires system instructions at the beginning.",
         ("system message must be at the beginning", "system message must be at the start", "system message must be the first", "system messages must be at the beginning")),
        ("backend_message_role_unsupported", "The backend template rejected an unsupported conversation role.",
         ("only user and assistant roles are supported", "only user, assistant and tool roles are supported")),
        ("backend_message_order_invalid", "The backend template rejected the conversation role order.",
         ("conversation roles must alternate", "roles must alternate user/assistant")),
        ("backend_template_render_failed", "The backend could not render the selected model's conversation template.",
         ("jinja exception", "jinja2.exceptions.templateerror", "jinja2.exceptions.templateruntimeerror", "jinja2.exceptions.templatesyntaxerror")),
    )
    for cause, description, markers in patterns:
        if any(marker in lowered for marker in markers):
            return GatewayContractError(
                description + " Correct the message layout before retrying; no automatic retry was started.",
                "backend_template_invalid", 422,
                details={**backend_error_details(error, status), "failureCode": "invalid_request", "cause_code": cause,
                         "failed_stage": "backend_template", "dispatch_state": "backend_rejected", "retryable": False},
            )
    return None


def _instruction_text(message):
    content = message.get("content")
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, list) and all(
        isinstance(part, dict) and part.get("type") in {"text", "input_text"}
        and isinstance(part.get("text"), str) for part in content
    ):
        return "\n".join(part["text"] for part in content)
    raise GatewayContractError(
        "The backend instruction prefix supports text only; non-text instruction blocks were not discarded.",
        "unsupported_instruction_content", 422,
    )


def normalize_backend_messages(messages, *, instruction=None):
    """One leading instruction message for strict local chat templates.

    Only actual system/developer roles are consolidated. User, assistant and
    tool messages retain their exact relative order and content. The textual
    groups retain system-over-developer priority; a gateway delivery constraint
    cannot grant tool authority or replace the caller's instructions.
    """
    if not isinstance(messages, list) or any(not isinstance(message, dict) for message in messages):
        raise GatewayContractError("messages must be an array of objects.")
    source = copy.deepcopy(messages)
    instructions = [message for message in source if message.get("role") in {"system", "developer"}]
    if not instructions and instruction is None:
        return source
    if instruction is None and len(instructions) == 1 and source[0] is instructions[0] and instructions[0].get("role") == "system" and isinstance(instructions[0].get("content"), str):
        return source
    systems = [_instruction_text(message) for message in instructions if message.get("role") == "system"]
    developers = [_instruction_text(message) for message in instructions if message.get("role") == "developer"]
    parts = []
    if systems:
        parts.append("\n\n".join(systems))
    if developers:
        parts.append("Developer instructions (lower priority than the system instructions above; retain their source order):\n" + "\n\n".join(developers))
    if instruction is not None:
        parts.append("Gateway delivery constraint (subject to the system and developer instructions above):\n" + instruction)
    conversation = [message for message in source if message.get("role") not in {"system", "developer"}]
    return [{"role": "system", "content": "\n\n".join(parts)}] + conversation


def tool_call_fingerprint(call):
    """Retain the authorized handoff identity without storing arguments in job metadata."""
    function = call.get("function") or {}
    arguments = function.get("arguments")
    try:
        arguments = json.loads(arguments) if isinstance(arguments, str) else arguments
    except ValueError:
        pass
    body = {"id": call.get("id"), "name": function.get("name"), "arguments": arguments}
    return hashlib.sha256(json.dumps(body, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")).hexdigest()


def _saved_view_recovery_call(call):
    """Recognize the client's bounded local saved-view exchange, never a new action.

    The reserved ID binds the exact tool and cursor. This is only a history
    classification: it never authorizes executing a call or accepting its result
    for a different pending handoff.
    """
    function = call.get("function")
    if not isinstance(function, dict):
        return False
    name, arguments = function.get("name"), function.get("arguments")
    if not isinstance(name, str) or not re.fullmatch(r"github_[A-Za-z0-9_]+(?:__[A-Za-z0-9_]+)?", name):
        return False
    try:
        arguments = json.loads(arguments) if isinstance(arguments, str) else arguments
    except ValueError:
        return False
    if not isinstance(arguments, dict) or set(arguments) != {"view_cursor"}:
        return False
    cursor = arguments["view_cursor"]
    if not isinstance(cursor, str) or not re.fullmatch(r"[^:\s]{1,256}:[0-9]{1,10}:[0-9]{1,10}", cursor):
        return False
    identity = hashlib.sha256((name + ":" + cursor).encode("utf-8")).hexdigest()[:24]
    return call.get("id") == "saved-result-consume-" + identity


def validate_tool_message_pairs(messages, *, pending_call_ids=None):
    """Never infer a missing result or detach it from the assistant call that owns it.

    Failed, denied and empty tool results are legitimate terminal evidence and
    stay verbatim. They must have the same call ID as the preceding request.
    """
    pending, completed = {}, {}
    handoff = {}
    expected = set(pending_call_ids) if pending_call_ids is not None else None
    saved_view_batch = False
    for message in messages:
        role = message.get("role")
        if role in {"system", "developer"}:
            continue
        if role == "tool":
            identifier = message.get("tool_call_id")
            if not isinstance(identifier, str) or identifier not in pending:
                raise GatewayContractError("A tool result has no unique preceding assistant call. No request was sent.", "invalid_tool_history", 422)
            if not isinstance(message.get("content"), (str, list)):
                raise GatewayContractError("A tool result is missing its terminal content. Preserve success or failure under its original call ID.", "invalid_tool_history", 422)
            completed[identifier] = pending.pop(identifier)
            if not pending and not saved_view_batch:
                handoff = dict(completed)
            continue
        if pending:
            raise GatewayContractError("Return every pending tool result before continuing the conversation. No tool was replayed.", "client_tool_results_required", 409,
                                       details={"pending_client_tool_call_ids": list(pending), "dispatch_state": "not_dispatched"})
        if role != "assistant" or not message.get("tool_calls"):
            # A newer user turn or assistant answer cannot satisfy a pending
            # handoff using otherwise valid results from older conversation.
            handoff = {}
            continue
        calls = message["tool_calls"]
        if not isinstance(calls, list):
            raise GatewayContractError("Assistant tool calls must be an array.", "invalid_tool_history", 422)
        completed = {}
        saved_view_batch = bool(expected is not None and calls and all(
            isinstance(call, dict) and isinstance(call.get("id"), str) and
            call["id"] not in expected and _saved_view_recovery_call(call)
            for call in calls
        ))
        if not saved_view_batch:
            handoff = {}
        for call in calls:
            identifier = call.get("id") if isinstance(call, dict) else None
            if not isinstance(identifier, str) or not identifier or identifier in pending or not isinstance(call.get("function"), dict):
                raise GatewayContractError("Assistant tool calls need unique IDs within their batch and a function. No request was sent.", "invalid_tool_history", 422)
            # Local providers may restart their call-ID counter after a completed
            # exchange. The latest completed occurrence is authoritative; IDs
            # remain unique inside each pending batch and duplicate results fail.
            pending[identifier] = tool_call_fingerprint(call)
    if pending:
        raise GatewayContractError("Return every pending tool result before continuing the conversation. No tool was replayed.", "client_tool_results_required", 409,
                                   details={"pending_client_tool_call_ids": list(pending), "dispatch_state": "not_dispatched"})
    # Keep the latest actual handoff across trailing local saved-view reads.
    # Never search backwards for an arbitrary historical matching call ID: a
    # later real batch, even with reused IDs, supersedes every earlier batch.
    return handoff if expected is not None else completed


_CONTROL_NAMES = ("think", "analysis", "reasoning", "tool_call")
_CONTROL_NAME_PATTERN = "|".join(_CONTROL_NAMES)
_CONTROL_TAG = re.compile(rf"<(/?)({_CONTROL_NAME_PATTERN})(?:\s[^<>]*)?>", re.IGNORECASE)
_CONTROL_PREFIXES = tuple(f"<{closing}{name}>" for name in _CONTROL_NAMES for closing in ("", "/"))
_UNFINISHED_CONTROL_TAG = re.compile(rf"</?(?:{_CONTROL_NAME_PATTERN})\s[^<>]*")


def visible_answer_text(value, *, preserve_whitespace=False):
    """Remove private markup; trim for presence checks unless delivering exact layout."""
    content = value.get("content") if isinstance(value, dict) else value
    if not isinstance(content, str):
        return ""
    visible = []
    hidden = []
    cursor = 0
    for tag in _CONTROL_TAG.finditer(content):
        if not hidden:
            visible.append(content[cursor:tag.start()])
        name = tag[2].lower()
        if not tag[1]:
            hidden.append(name)
        elif hidden and hidden[-1] == name:
            hidden.pop()
        cursor = tag.end()
    # A mismatched closing tag cannot end an inner control block or expose the
    # rest of an unfinished outer block.
    if not hidden:
        visible.append(content[cursor:])
    text = "".join(visible)
    return text if preserve_whitespace else text.strip()


def visible_stream_text(value, *, preserve_whitespace=False):
    """A fragmented opening control tag is not the first visible answer token."""
    text = visible_answer_text(value, preserve_whitespace=preserve_whitespace)
    last = text.rfind("<")
    if last >= 0:
        suffix = text[last:].lower()
        if any(tag.startswith(suffix) for tag in _CONTROL_PREFIXES) or _UNFINISHED_CONTROL_TAG.fullmatch(suffix):
            text = text[:last]
    return text if preserve_whitespace else text.strip()


def partition_owned_tool_calls(calls, routes):
    """Keep call IDs and order. No unknown call may leak into a client handoff."""
    if len(calls) != len(routes):
        raise GatewayContractError("Tool ownership count mismatch.", "invalid_tool_ownership", 502)
    local, client = [], []
    for call, (name, owner) in zip(calls, routes):
        if call.get("function", {}).get("name") != name or owner not in {"gateway_mcp", "llama_native", "client_owned"}:
            raise GatewayContractError("No authorized executor owns a requested tool.", "unauthorized_tool_call", 502)
        (client if owner == "client_owned" else local).append(copy.deepcopy(call))
    return local, client


LLAMA_EFFORTS = frozenset({"none", "off", "minimal", "low", "medium", "high", "xhigh", "max"})
LLAMA_BUDGET_KEYS = ("reasoning_budget_tokens", "thinking_budget_tokens")
LLAMA_TEMPLATE_CONTROLS = ("enable_thinking", "thinking", "preserve_reasoning")


def has_llama_reasoning(payload):
    """Distinguish a client selection, including zero and false, from a Gateway default."""
    template = payload.get("chat_template_kwargs") or {}
    return (any(key in payload for key in ("reasoning_effort", "reasoning_budget_message", *LLAMA_BUDGET_KEYS))
            or any(key in template for key in LLAMA_TEMPLATE_CONTROLS))


def validate_llama_reasoning(payload):
    if any(key in payload for key in ("gpu_layers", "kv_unified_per_slot", "fit_target", "parallel")):
        raise GatewayContractError("Configure GPU layers, KV allocation, fit target and slots when starting llama-server.")
    template = payload.get("chat_template_kwargs", {})
    if not isinstance(template, dict):
        raise GatewayContractError("chat_template_kwargs must be an object.")
    for key in LLAMA_TEMPLATE_CONTROLS:
        if key in template and type(template[key]) is not bool:
            raise GatewayContractError(f"chat_template_kwargs.{key} must be a boolean.")
    if "thinking" in template and "enable_thinking" in template and template["thinking"] != template["enable_thinking"]:
        raise GatewayContractError("Conflicting thinking toggles.")
    if "reasoning_effort" in payload:
        effort = payload["reasoning_effort"]
        if not isinstance(effort, str) or effort not in LLAMA_EFFORTS:
            raise GatewayContractError("Unsupported reasoning_effort.")
    for key in LLAMA_BUDGET_KEYS:
        if key in payload and (type(payload[key]) is not int or not -1 <= payload[key] <= 16777216):
            raise GatewayContractError(f"{key} must be an integer from -1 to 16777216.")
    if all(key in payload for key in LLAMA_BUDGET_KEYS) and payload["reasoning_budget_tokens"] != payload["thinking_budget_tokens"]:
        raise GatewayContractError("Conflicting reasoning token budgets.")
    if "reasoning_budget_message" in payload:
        message = payload["reasoning_budget_message"]
        if (not isinstance(message, str) or not message.strip() or len(message) > 512
                or re.search(r"[\x00-\x1f\x7f-\x9f\ud800-\udfff]", message)):
            raise GatewayContractError("reasoning_budget_message must be a single printable line of 1 to 512 characters.")


def limit_llama_reasoning(payload):
    """Apply to a private request copy after every output-cap change, including repairs."""
    template = payload.get("chat_template_kwargs") or {}
    disabled = payload.get("reasoning_effort") in ("none", "off")
    if disabled:
        if "thinking" in template:
            template["thinking"] = False
        if "thinking" not in template or "enable_thinking" in template:
            template["enable_thinking"] = False
        payload["chat_template_kwargs"] = template
    elif any(template.get(key) is False for key in ("enable_thinking", "thinking")):
        disabled = True
        payload.pop("reasoning_effort", None)
    if disabled:
        payload.pop("reasoning_budget_message", None)
    if "reasoning_budget_tokens" in payload:
        payload.pop("thinking_budget_tokens", None)
    caps = (payload.get(k) for k in ("max_tokens", "max_completion_tokens", "n_predict"))
    cap = min((n for n in caps if type(n) is int and n > 0), default=None)
    for key in LLAMA_BUDGET_KEYS:
        budget = payload.get(key)
        if disabled and budget != 0:
            payload.pop(key, None)
        elif type(budget) is int and budget > 0 and cap is not None:
            # -1 inherits the server budget, 0 closes thinking immediately.
            payload[key] = min(budget, cap - min(1024, max(1, cap // 4)))


def serialized_reasoning_controls(payload):
    """Only allow-listed values may enter provenance and durable invocation receipts."""
    result = {}
    for container, keys in (("reasoning", ("enabled",)), ("chat_template_kwargs", LLAMA_TEMPLATE_CONTROLS)):
        values = payload.get(container)
        if isinstance(values, dict):
            for key in keys:
                if type(values.get(key)) is bool:
                    result[f"{container}.{key}"] = values[key]
    effort = payload.get("reasoning_effort")
    if isinstance(effort, str) and effort in LLAMA_EFFORTS:
        result["reasoning_effort"] = effort
    for key in LLAMA_BUDGET_KEYS:
        value = payload.get(key)
        if type(value) is int and -1 <= value <= 16777216:
            result[key] = value
    if isinstance(payload.get("reasoning_budget_message"), str):
        result["reasoning_budget_message_present"] = True
    return result


def validate_chat_request(payload):
    if not isinstance(payload, dict):
        raise GatewayContractError("The request body must be a JSON object.")
    if not isinstance(payload.get("model"), str) or not payload["model"].strip():
        raise GatewayContractError("A non-empty model is required.")
    if payload.get("n", 1) != 1:
        raise GatewayContractError("This gateway supports one completion per request (n=1).")
    validate_llama_reasoning(payload)
    messages = payload.get("messages")
    if not isinstance(messages, list) or not messages:
        raise GatewayContractError("A non-empty messages array is required.")
    for message in messages:
        if not isinstance(message, dict) or message.get("role") not in {"system", "developer", "user", "assistant", "tool"}:
            raise GatewayContractError("Every message needs a supported role.")
        if message.get("content") is not None and not isinstance(message["content"], (str, list)):
            raise GatewayContractError("Message content must be text or multimodal blocks.")
    names = set()
    tools = payload.get("tools", [])
    if not isinstance(tools, list):
        raise GatewayContractError("tools must be an array.")
    for tool in tools:
        fn = tool.get("function") if isinstance(tool, dict) else None
        if not isinstance(fn, dict) or not isinstance(fn.get("name"), str) or not fn["name"]:
            raise GatewayContractError("Every tool needs a function name.")
        if fn["name"] in names:
            raise GatewayContractError("Duplicate tool names are ambiguous.", "duplicate_tool_name")
        names.add(fn["name"])
    for key in ("max_tokens", "max_completion_tokens", "requestedOutputCap", "requested_output_cap", "delegation_output_cap"):
        if key in payload and payload[key] is not None:
            if isinstance(payload[key], bool) or not isinstance(payload[key], int) or payload[key] <= 0:
                raise GatewayContractError(f"{key} must be a positive integer.")
    choice = payload.get("tool_choice")
    if isinstance(choice, dict):
        name = (choice.get("function") or {}).get("name") if isinstance(choice.get("function"), dict) else None
        if name not in names:
            raise GatewayContractError("Forced tool choice is not present in the supplied catalog.")
    return payload


def compact_history(messages, emergency=False, *, preserve_reasoning=False):
    """Preserve every user instruction and the latest complete exchanges.

    Latest user/follow-up messages and their evidence remain verbatim. Hidden
    assistant reasoning is dropped from older retained turns unless the caller
    selects preservation. No user text is shortened or caller message modified.
    """
    source = copy.deepcopy(messages)
    segments, current = [], []
    for message in source:
        if message.get("role") == "user" and any(m.get("role") == "user" for m in current):
            segments.append(current)
            current = []
        current.append(message)
    if current:
        segments.append(current)
    keep = 4 if emergency else 8
    retained = segments if len(segments) <= keep else [segments[0]] + segments[-(keep - 1):]
    omitted = len(segments) - len(retained)
    kept = {id(segment) for segment in retained}
    result = []
    for segment in segments:
        if id(segment) not in kept:
            result.extend(message for message in segment if message.get("role") in {"system", "developer", "user"})
            if any(message.get("role") in {"assistant", "tool"} for message in segment):
                # Keep strict alternating-role templates valid without reproducing
                # an old tool call, result or assistant assertion.
                result.append({"role": "assistant", "content": "[Earlier response omitted during context compaction.]"})
            continue
        for message in segment:
            if not preserve_reasoning and segment is not segments[-1] and message.get("role") == "assistant":
                message.pop("reasoning_content", None)
                message.pop("reasoning", None)
            result.append(message)
    note = (f"Responses from {omitted} older turns were omitted. User instructions and recent exchanges are retained. "
            "Do not infer omitted evidence.") if omitted else None
    return normalize_backend_messages(result, instruction=note)


def fit_context(payload, n_ctx, counter, default_output=12288, emergency=False):
    """Fit history without silently reducing an explicit final output request."""
    original = copy.deepcopy(payload)
    candidate = copy.deepcopy(payload)
    candidate["messages"] = normalize_backend_messages(candidate.get("messages", []))
    safety = min(1024, max(64, n_ctx // 32))
    requested = candidate.get("max_tokens")
    explicit = isinstance(requested, int) and not isinstance(requested, bool) and requested > 0
    reserve = requested if explicit else min(default_output, max(1, n_ctx // 4))
    if reserve + safety >= n_ctx:
        raise GatewayContractError("The requested output budget leaves no input capacity in this model context.", "context_budget_exceeded", 422)
    before, mode = counter(candidate)
    tokens = before
    budget = n_ctx - safety - reserve
    preserve = (candidate.get("chat_template_kwargs") or {}).get("preserve_reasoning") is True
    if emergency or tokens > budget:
        candidate["messages"] = compact_history(original.get("messages", []), emergency=emergency, preserve_reasoning=preserve)
        tokens, mode = counter(candidate)
    if tokens > budget and not emergency:
        candidate["messages"] = compact_history(original.get("messages", []), emergency=True, preserve_reasoning=preserve)
        tokens, mode = counter(candidate)
    if tokens > budget:
        raise GatewayContractError(
            f"Context needs {tokens} input + {reserve} output + {safety} safety tokens; model capacity is {n_ctx}. "
            "The original goal, recent evidence and authorized tools were not silently truncated. Use a larger context or a focused subtask.",
            "context_budget_exceeded", 422,
        )
    candidate["max_tokens"] = reserve
    payload.clear()
    payload.update(candidate)
    return {"changed": candidate != original, "tokens": tokens, "original_tokens": before,
            "n_ctx": n_ctx, "soft_limit": budget, "hard_limit": budget,
            "max_tokens": reserve, "count_mode": mode, "explicit_output_preserved": explicit,
            "saved_input_tokens": max(0, before - tokens)}


def _unique_json_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON object key")
        result[key] = value
    return result


def validate_completion_tools(data, payload):
    choices = data.get("choices") if isinstance(data, dict) else None
    if not isinstance(choices, list) or not choices:
        raise GatewayContractError("Backend returned no completion choice.", "malformed_completion", 502)
    if len(choices) != 1:
        raise GatewayContractError("Multiple completion choices are not supported.", "multiple_choices", 502)
    catalog = {t["function"]["name"]: t["function"] for t in payload.get("tools", [])}
    seen = set()
    for choice in choices:
        if not isinstance(choice, dict) or not isinstance(choice.get("message"), dict):
            raise GatewayContractError("Malformed completion message.", "malformed_completion", 502)
        message = choice["message"]
        for key in ("content", "reasoning_content", "reasoning"):
            if message.get(key) is not None and not isinstance(message[key], str):
                raise GatewayContractError("Completion text must be a string.", "malformed_completion", 502)
        calls = message.get("tool_calls")
        calls = [] if calls is None else calls
        if not isinstance(calls, list):
            raise GatewayContractError("Malformed tool_calls payload.", "invalid_tool_call", 502)
        for call in calls:
            fn = call.get("function", {}) if isinstance(call, dict) else {}
            if not isinstance(fn, dict):
                raise GatewayContractError("Malformed tool function.", "invalid_tool_call", 502)
            name, call_id = fn.get("name"), call.get("id") if isinstance(call, dict) else None
            if payload.get("tool_choice") == "none" or not isinstance(name, str) or name not in catalog:
                raise GatewayContractError("Backend requested a tool outside the active catalog.", "unauthorized_tool_call", 502)
            forced = payload.get("tool_choice")
            if isinstance(forced, dict) and name != (forced.get("function") or {}).get("name"):
                raise GatewayContractError("Backend did not use the explicitly selected tool.", "unauthorized_tool_call", 502)
            if not isinstance(call_id, str) or not call_id or call_id in seen:
                raise GatewayContractError("Tool call IDs must be present and unique.", "invalid_tool_call", 502)
            seen.add(call_id)
            try:
                args = json.loads(fn.get("arguments", ""), object_pairs_hook=_unique_json_object)
            except (ValueError, TypeError):
                raise GatewayContractError("Tool arguments are incomplete, ambiguous or invalid JSON.", "invalid_tool_arguments", 502)
            if not isinstance(args, dict):
                raise GatewayContractError("Tool arguments must be a JSON object.", "invalid_tool_arguments", 502)
            required = catalog[name].get("parameters", {}).get("required", [])
            if any(key not in args for key in required):
                raise GatewayContractError("Tool arguments omit a required field.", "invalid_tool_arguments", 502)
            if choice.get("finish_reason") not in {"tool_calls", "stop"}:
                raise GatewayContractError("An unfinished tool call cannot be executed.", "incomplete_tool_call", 502)
    return data


class CompletionStream:
    """Reassemble OpenAI SSE deltas without executing partial tool fragments."""
    def __init__(self):
        self.message = {"role": "assistant", "content": ""}
        self.calls = {}
        self.meta = {}
        self.remote_model = False
        self.finish = None
        self.received = False
        self.visible_characters = 0
        self.reasoning_characters = 0
        self.tool_characters = 0

    @property
    def generated_characters(self):
        # Inline hidden tags still prove backend output, but never visible text.
        return len(self.message.get("content") or "") + self.reasoning_characters + self.tool_characters

    @property
    def observed_characters(self):
        return self.generated_characters

    def accept(self, data):
        if not isinstance(data, dict):
            raise GatewayContractError("Invalid SSE JSON object.", "malformed_stream", 502)
        if data.get("error"):
            rejection = backend_template_error(data["error"])
            if rejection is not None:
                raise rejection
            raise GatewayContractError("Backend reported an error before completing the stream.", "upstream_stream_error", 502,
                                       details=backend_error_details(data["error"]))
        if data.get("remote_host") or data.get("remote_model"):
            self.remote_model = True
        for key in ("id", "model", "created", "usage", "timings"):
            if key in data:
                if key in {"usage", "timings"} and isinstance(data[key], dict):
                    previous = self.meta.get(key)
                    self.meta[key] = {**(previous if isinstance(previous, dict) else {}), **data[key]}
                elif data[key] is not None:
                    self.meta[key] = data[key]
        choices = data.get("choices", [])
        if not isinstance(choices, list):
            raise GatewayContractError("Malformed streamed choices.", "malformed_stream", 502)
        for choice in choices:
            if not isinstance(choice, dict):
                raise GatewayContractError("Malformed streamed choice.", "malformed_stream", 502)
            if choice.get("index", 0) != 0:
                raise GatewayContractError("Multiple streamed choices are not supported.", "multiple_choices", 502)
            delta = choice.get("delta")
            if delta is None:
                delta = choice.get("message")
            if delta is None:
                delta = {}
            if not isinstance(delta, dict):
                raise GatewayContractError("Malformed streamed delta.", "malformed_stream", 502)
            for key in ("content", "reasoning_content", "reasoning"):
                part = delta.get(key)
                if part is not None and not isinstance(part, str):
                    raise GatewayContractError("Streamed text must be a string.", "malformed_stream", 502)
                if isinstance(part, str):
                    if self.finish is not None and part:
                        raise GatewayContractError("Output arrived after the finish marker.", "malformed_stream", 502)
                    self.message[key] = self.message.get(key, "") + part
                    if key == "content":
                        self.visible_characters = len(visible_stream_text(self.message[key]))
                    else:
                        self.reasoning_characters += len(part)
                    self.received = self.received or bool(part)
            fragments = delta.get("tool_calls")
            fragments = [] if fragments is None else fragments
            if not isinstance(fragments, list):
                raise GatewayContractError("Malformed streamed tool calls.", "invalid_tool_call", 502)
            for fragment in fragments:
                if self.finish is not None or not isinstance(fragment, dict):
                    raise GatewayContractError("Invalid or late tool fragment.", "invalid_tool_call", 502)
                index = fragment.get("index", 0)
                if isinstance(index, bool) or not isinstance(index, int) or index < 0 or index > 127:
                    raise GatewayContractError("Invalid streamed tool index.", "invalid_tool_call", 502)
                call = self.calls.setdefault(index, {"id": "", "type": "function", "function": {"name": "", "arguments": ""}})
                if fragment.get("id") is not None:
                    if not isinstance(fragment["id"], str) or (call["id"] and call["id"] != fragment["id"]):
                        raise GatewayContractError("Tool ID changed or is invalid within one stream.", "invalid_tool_call", 502)
                    call["id"] = fragment["id"]
                fn = fragment.get("function")
                fn = {} if fn is None else fn
                if not isinstance(fn, dict):
                    raise GatewayContractError("Malformed streamed tool function.", "invalid_tool_call", 502)
                for key in ("name", "arguments"):
                    if fn.get(key) is not None and not isinstance(fn[key], str):
                        raise GatewayContractError("Malformed streamed tool text.", "invalid_tool_call", 502)
                    if isinstance(fn.get(key), str):
                        call["function"][key] += fn[key]
                        self.tool_characters += len(fn[key])
                self.received = True
            if choice.get("finish_reason") is not None:
                finish = choice["finish_reason"]
                if not isinstance(finish, str) or not finish or (self.finish is not None and self.finish != finish):
                    raise GatewayContractError("Conflicting or invalid finish marker.", "malformed_stream", 502)
                self.finish = finish

    def mark_done(self):
        # Some compatible servers send only [DONE]. Accept that explicit terminal
        # signal for text, never as authority to execute unfinished tool fragments.
        if self.finish is None and not self.calls:
            self.finish = "stop"

    def result(self):
        if self.finish is None:
            raise GatewayContractError("Backend stream ended before a finish marker; partial tool calls were discarded.", "incomplete_stream", 502)
        message = dict(self.message)
        if self.calls:
            message["tool_calls"] = [self.calls[i] for i in sorted(self.calls)]
        return {**self.meta, "object": "chat.completion", "choices": [{"index": 0, "message": message, "finish_reason": self.finish}]}


def consume_sse(lines, on_progress=lambda state: None, cancelled=lambda: False):
    state = CompletionStream()
    fields = []
    for raw in lines:
        if cancelled():
            raise InterruptedError("Model request cancelled while receiving output.")
        try:
            line = raw.decode("utf-8") if isinstance(raw, bytes) else raw
        except UnicodeDecodeError as exc:
            raise GatewayContractError("Invalid UTF-8 in backend stream.", "malformed_stream", 502) from exc
        if not isinstance(line, str):
            raise GatewayContractError("Invalid backend stream line.", "malformed_stream", 502)
        line = line.rstrip("\r\n")
        if line.startswith("data:"):
            value = line[5:].lstrip()
            if value.strip() == "[DONE]" and not fields:
                state.mark_done()
                break
            fields.append(value)
        elif not line and fields:
            value = "\n".join(fields)
            fields.clear()
            try:
                data = json.loads(value)
            except ValueError as exc:
                raise GatewayContractError("Invalid JSON in backend SSE event.", "malformed_stream", 502) from exc
            state.accept(data)
            on_progress(state)
    if cancelled():
        raise InterruptedError("Model request cancelled while receiving output.")
    if fields:
        raise GatewayContractError("Backend stream ended inside an SSE event.", "incomplete_stream", 502)
    return state.result()


def completion_chunks(data, chunk_chars=2048, *, emitted_content=None):
    """Deliver every output character, with usage once and one terminal marker."""
    if isinstance(chunk_chars, bool) or not isinstance(chunk_chars, int) or chunk_chars <= 0:
        raise ValueError("chunk_chars must be a positive integer")

    def encode(value):
        return "data: " + json.dumps(value, ensure_ascii=False) + "\n\n"
    if data.get("error"):
        yield encode({"error": data["error"]})
        yield "data: [DONE]\n\n"
        return
    base = {"id": data.get("id", "chatcmpl-gateway"), "object": "chat.completion.chunk",
            "created": data.get("created", int(time.time())), "model": data.get("model", "")}
    choices = data.get("choices") or [{}]
    message = choices[0].get("message") or {}
    if not visible_answer_text(message) and not message.get("tool_calls"):
        yield encode({"error": {"message": "Backend completed without a visible answer or executable tool call.", "code": "empty_completion"}})
        yield "data: [DONE]\n\n"
        return

    if emitted_content is not None:
        visible = visible_answer_text(message, preserve_whitespace=True)
        if message.get('tool_calls') or not visible.startswith(emitted_content):
            yield encode({'error': {'code': 'streamed_answer_changed', 'retryable': False,
                                   'partial_output_published': True,
                                   'message': 'The final result does not match the published answer prefix. Inspect the saved result.'}})
            yield 'data: [DONE]\n\n'
            return
        message = dict(message, content=visible[len(emitted_content):])

    def event(delta, finish=None):
        return {**base, "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
    yield encode(event({"role": "assistant"}))
    for key in ("reasoning_content", "reasoning", "content"):
        text = message.get(key) or ""
        for offset in range(0, len(text), chunk_chars):
            yield encode(event({key: text[offset:offset + chunk_chars]}))
    for index, call in enumerate(message.get("tool_calls") or []):
        fn = call.get("function") or {}
        yield encode(event({"tool_calls": [{"index": index, "id": call["id"], "type": "function", "function": {"name": fn["name"], "arguments": ""}}]}))
        args = fn.get("arguments", "{}")
        for offset in range(0, len(args), chunk_chars):
            yield encode(event({"tool_calls": [{"index": index, "function": {"arguments": args[offset:offset + chunk_chars]}}]}))
    terminal = event({}, choices[0].get("finish_reason") or "stop")
    for key in ("usage", "timings", "gateway_timing", "gateway_provenance", "gateway_recovery"):
        if key in data:
            terminal[key] = data[key]
    yield encode(terminal)
    yield "data: [DONE]\n\n"
