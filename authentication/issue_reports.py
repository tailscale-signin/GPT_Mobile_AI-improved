"""Publish approved Android issue reports with durable GitHub write reconciliation."""

from __future__ import annotations

import base64
import hashlib
import json
import re
import sqlite3
import threading
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from contextlib import closing, contextmanager
from datetime import datetime, timezone

from .github_broker import NoRedirect
from .engineering_report_contract import ENGINEERING_FIELDS, ENGINEERING_REASONS, MODEL_PREPARATION_REASONS
from . import incident_report_contract as capsule
from .issue_report_diagnostics import diagnostics_body, validate_diagnostics
from . import repository_operation_report_contract as repository_operations


REPOSITORY = "tailscale-signin/GPT_Mobile_AI-improved"
REPORT_ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
FEATURES = {"app": "App", "chat": "Chat", "voice": "Voice Chat", "gateway": "Gateway", "local": "Local models", "tools": "Tools"}
ERROR_CODES = {
    "ANSWER_VALIDATION_CAPACITY",
    "ANSWER_REVISION_OWNER_CHANGED",
    "INTELLIGENCE_REVIEW_CAPACITY",
    "STRUCTURED_PROVIDER_LIMITED",
    "STRUCTURED_VERIFICATION_RECEIPT_UNAVAILABLE",
    "APP_ERROR",
    "CHAT_FAILED",
    "ANSWER_REQUEST_UNSATISFIED",
    "ANSWER_REWRITE_UNAVAILABLE",
    "ANSWER_REWRITE_REQUESTED_TOOLS",
    "RESEARCH_PARTIAL",
    "FREE_PROFILE_UNAVAILABLE",
    "NO_AVAILABLE_PLATFORMS",
    "SUBMITTED_TURN_UNAVAILABLE",
    "COMBINED_REQUIREMENTS_UNMET",
    "COMBINED_APPEND_REMOTE_COMPLETION_UNKNOWN",
    "REVIEW_INPUT_REQUIRED",
    "GITHUB_REVIEW_COMPARISON_REQUIRED",
    "PRIVACY_CONFIGURATION",
    "PRIVACY_PROVIDER_INELIGIBLE",
    "PRIVACY_FINAL_REQUEST_REJECTED",
    "PRIVACY_SERVICE_UNVERIFIED",
    "VOICE_MICROPHONE_FOCUS_DENIED",
    "VOICE_MICROPHONE_FOCUS_LOST",
    "VOICE_MICROPHONE_FORMAT_UNSUPPORTED",
    "VOICE_MICROPHONE_UNINITIALIZED",
    "VOICE_MICROPHONE_START_FAILED",
    "VOICE_MICROPHONE_NOT_RECORDING",
    "VOICE_MICROPHONE_DEAD_OBJECT",
    "VOICE_MICROPHONE_BAD_VALUE",
    "VOICE_MICROPHONE_INVALID_OPERATION",
    "VOICE_MICROPHONE_READ_FAILED",
    "VOICE_MICROPHONE_CAPTURE_FAILED",
    "VOICE_MICROPHONE_RELEASE_UNCONFIRMED",
    "SOURCE_PAYMENT_REQUIRED",
    "SOURCE_ACCESS_BLOCKED",
    "SOURCE_UNAVAILABLE",
    "SOURCE_SERVER_ERROR",
    "SOURCE_HTTP_ERROR",
    "READER_FAILED",
    "NO_VISIBLE_ANSWER",
    "VOICE_SESSION_FAILED",
    "VOICE_PLAYBACK_FAILED",
    "VOICE_NO_SPEECH",
    "VOICE_MICROPHONE_PERMISSION_REQUIRED",
    "VOICE_RECOGNIZER_UNAVAILABLE",
    "VOICE_AUDIO_QUEUE_OVERFLOW",
    "VOICE_RECOGNIZER_FAILED",
    "VOICE_RECOGNIZER_RATE_LIMITED",
    "VOICE_RECOGNIZER_NETWORK_FAILED",
    "VOICE_RECOGNIZER_TIMED_OUT",
    "VOICE_MODEL_REQUIRED",
    "VOICE_RECOGNIZER_LANGUAGE_UNAVAILABLE",
    "VOICE_MICROPHONE_BUSY",
    "VOICE_RECOGNIZER_MEMORY_PRESSURE",
    "LOCAL_PREFILL_TIMEOUT",
    "LOCAL_SERVICE_UNREACHABLE",
    "GATEWAY_UNREACHABLE",
    "GATEWAY_CONVERSATION_READ_ONLY",
    "MODEL_PREPARATION_INCOMPLETE",
    "MODEL_PREPARATION_REJECTED",
    "MODEL_PREPARATION_STORAGE_UNAVAILABLE",
    "MODEL_PREPARATION_CONNECTION_FAILED",
    "PROVIDER_RATE_LIMITED",
    "JVM_CRASH",
    "NATIVE_CRASH",
    "APP_NOT_RESPONDING",
    "STARTUP_FAILED",
    "TRANSPORT_EOF",
    "TRANSPORT_ERROR",
    "TRANSPORT_UNKNOWN",
    "DNS_RESOLUTION_FAILED",
    "NETWORK_DISCONNECTED",
    "CONNECTION_ABORTED",
    "NETWORK_TIMEOUT",
    "TLS_FAILURE",
    "AUTH_REQUIRED",
    "RATE_LIMITED",
    "READ_DEADLINE",
    "DISPATCH_OUTCOME_UNKNOWN",
    "TIMEOUT_OUTCOME_UNKNOWN",
    "TOOL_RESULT_ID_MISMATCH",
    "GATEWAY_TOOL_OUTCOME_UNKNOWN",
    "REMOTE_OUTCOME_UNKNOWN",
    "PARSING_ERROR",
    "TOOL_FAILURE",
    "TOOL_PRECHECK_FAILED",
    "TOOL_PROTOCOL_INVALID_FRAME",
    "TOOL_BATCH_REJECTED",
    "TOOL_BATCH_OVERSIZE",
    "TOOL_BUDGET_EXHAUSTED",
    "COMBINED_BUDGET_EXHAUSTED",
    "OUTPUT_LIMIT",
    "INCOMPLETE_PROVIDER_STREAM",
    "CONNECTION_REFUSED",
    "CONNECTION_TIMEOUT",
    "READ_TIMEOUT",
    "INVALID_ARGUMENTS",
    "TOOL_UNAVAILABLE",
    "TOOL_OUTCOME_UNKNOWN",
    "RECONCILIATION_REQUIRED",
    "DISPATCH_POLICY_CHANGED",
    "POLICY_STALE",
    "GATEWAY_OUTCOME_UNKNOWN",
    "GITHUB_AUTHORIZATION_UNVERIFIED",
    "GITHUB_TASK_INCOMPLETE",
    "GITHUB_TASK_IDENTITY_CHANGED", "GITHUB_ACCEPTANCE_CONTRACT_MISSING", "GITHUB_ACCEPTANCE_PLAN_MISSING", "GITHUB_ACCEPTANCE_CRITERIA_MISSING", "GITHUB_ACCEPTANCE_NOT_APPLICABLE",
    "GITHUB_RUN_INTERRUPTED",
    "OUTPUT_CONTINUATION_UNAVAILABLE",
    "OUTPUT_CONTINUATION_NO_PROGRESS",
    "PROVIDER_INVOCATION_FAILED",
    "GITHUB_TOOL_CONTEXT_BUDGET",
    "GITHUB_PROFILE_LOCKED",
    "GITHUB_COOLDOWN_ACTIVE",
    "VALIDATION_POLICY_REQUIRED",
    "VALIDATION_CHECKS_REQUIRED",
    "VALIDATION_CHECK_UNSUPPORTED",
    "ACCEPTANCE_CONTRACT_REQUIRED",
    "ACCEPTANCE_PRODUCER_REQUIRED",
    "TYPED_ACCEPTANCE_PRODUCER_REQUIRED",
    "VERIFICATION_PR_REQUIRED",
    "SOURCE_REVISION_REQUIRED",
    "SOURCE_REVISION_CHANGED",
    "VALIDATION_REVISION_UNAVAILABLE",
    "VALIDATION_RUNTIME_UNAVAILABLE",
    "ENGINEERING_REPOSITORY_ACCESS_REQUIRED",
    "GITHUB_EVIDENCE_REQUIRED",
    "GITHUB_CIRCUIT_OPEN",
    "GITHUB_TRANSIENT_NETWORK",
    "GITHUB_TRANSIENT_SERVER",
    "GITHUB_TLS_FAILURE",
    "GITHUB_PRIMARY_RATE_LIMITED",
    "GITHUB_SECONDARY_RATE_LIMITED",
    "GITHUB_SSO_REQUIRED",
    "GITHUB_BRANCH_RULES_BLOCKED",
    "GITHUB_ENDPOINT_PERMISSION_REQUIRED",
    "GITHUB_FORBIDDEN_UNKNOWN",
    "GITHUB_NOT_FOUND_OR_INACCESSIBLE",
    "GITHUB_CONFLICT",
    "GITHUB_PR_HEAD_CHANGED",
    "GITHUB_VALIDATION_FAILED",
    "GITHUB_HTTP_ERROR",
    "GITHUB_OPERATION_FAILED",
    "GITHUB_LIVE_OBSERVATION_REQUIRED",
    "GITHUB_REF_UNAVAILABLE",
    "GITHUB_REPOSITORY_UNAVAILABLE",
    "GITHUB_PAGINATION_STALLED",
    "GITHUB_PAGINATION_INCOMPLETE",
    "PERMISSION_DENIED",
    "PERMISSION_REVOKED",
    "GRAPH_CONFIGURATION_REQUIRED",
    "REPOSITORY_GRAPH_UNAVAILABLE",
    "REPOSITORY_TARGET_REQUIRED",
    "REPOSITORY_TARGET_UNVERIFIED",
    "FIXTURE_RECONCILE_REQUIRED",
    "APPROVAL_PUBLICATION_UNCONFIRMED",
    "MCP_AUTHENTICATION_REQUIRED",
    "MCP_ENDPOINT_CONFIGURATION",
    "MCP_INITIALIZATION_SCHEMA_INVALID",
    "MCP_INITIALIZATION_TIMEOUT",
    "MCP_DISCOVERY_SCHEMA_INVALID",
    "MCP_DISCOVERY_CONFIGURATION",
    "MCP_PROTOCOL_VERSION_UNSUPPORTED",
    "MCP_PROTOCOL_ERROR",
    "MCP_CATALOG_TIMEOUT",
    "MCP_CONNECTION_FAILED",
    "MCP_DISCOVERY_FAILED",
    "MCP_EXECUTION_FAILED",
    "MCP_LOCAL_CONNECTION_INVALID",
    "MCP_LOCAL_ENDPOINT_INVALID",
    "MCP_LOCAL_AUTH_TYPE_INVALID",
    "MCP_LOCAL_CREDENTIAL_MISSING",
    "MCP_LOCAL_CREDENTIAL_INVALID",
    "MCP_LOCAL_CREDENTIAL_REFRESH_REQUIRED",
    "REQUIRED_TOOL_ACQUISITION_FAILED",
    "REQUIRED_TOOL_ACQUISITION_PENDING",
    "REQUIRED_TOOL_ACQUISITION_TIMED_OUT",
    "REQUIRED_TOOL_AMBIGUOUS_CONFIGURATION",
    "REQUIRED_TOOL_AUTHORIZATION_REQUIRED",
    "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE",
    "SELECTED_MODEL_NOT_LOADED",
    "SELECTED_MODEL_LOADING",
    "SELECTED_MODEL_NOT_AVAILABLE",
    "REASONING_OFF_UNSUPPORTED",
    "REASONING_ON_UNSUPPORTED",
    "REASONING_CAPABILITY_UNVERIFIED",
    "REASONING_CAPABILITY_UNAVAILABLE",
    "REASONING_CAPABILITY_TIMEOUT",
    "SAVED_VIEW_UNAVAILABLE",
    "COMPLETION_REPAIR_BUDGET_EXHAUSTED",
    "GATEWAY_REMOTE_SURFACE_NOT_ADMITTED",
    "GATEWAY_MISSING_SCOPE",
    "GATEWAY_TRANSPORT_IDENTITY_REQUIRED",
    "GATEWAY_IDENTITY_MISMATCH",
    "GATEWAY_UNSUPPORTED_CONTRACT",
    "GATEWAY_COMMAND_RECEIPT_UNAVAILABLE",
    "GATEWAY_INVALID_RESPONSE",
    "GATEWAY_INVALID_CONNECTION",
    "GATEWAY_STORAGE_UNAVAILABLE",
    "GATEWAY_CURSOR_EXPIRED",
    "GATEWAY_TRANSPORT_INTERRUPTED",
    "GATEWAY_SOURCE_MISMATCH",
    "GATEWAY_HTTP_REJECTED",
    "GATEWAY_ENGINEERING_STORAGE_DISABLED",
    "GATEWAY_ENGINEERING_STORAGE_UNAVAILABLE",
    "GATEWAY_ENGINEERING_GITHUB_REQUIRED",
    "GATEWAY_ENGINEERING_DRAINING",
    "GATEWAY_ENGINEERING_WORKER_UNAVAILABLE",
    "GATEWAY_ENGINEERING_UNAVAILABLE",
    "GATEWAY_CAPABILITY_UNAVAILABLE",
    "GATEWAY_ISOLATION_UNAVAILABLE",
    "ACCESS_FORBIDDEN",
    "AUTHENTICATION_FAILED",
    "BACKEND_TEMPLATE_INVALID",
    "BUDGET_RESTRICTED",
    "CIRCUIT_BREAKER_OPEN",
    "CLIENT_TOOL_RESULTS_REQUIRED",
    "CLIENT_TOOL_RESULT_IDENTITY_MISMATCH",
    "COMPLETION_REPAIR_BUDGET_UNAVAILABLE",
    "COMPLETION_REPAIR_USAGE_UNAVAILABLE",
    "CONTEXT_BUDGET_EXCEEDED",
    "CAPACITY_UNVERIFIED",
    "REQUEST_BYTES_EXCEEDED",
    "INPUT_CAPACITY_EXCEEDED",
    "OUTPUT_CAPACITY_EXCEEDED",
    "CONTEXT_CAPACITY_EXCEEDED",
    "REPLAY_EVIDENCE_REQUIRED",
    "CONTEXT_WINDOW_EXCEEDED",
    "CONVERSATION_CONFLICT",
    "EMPTY_COMPLETION",
    "ENGINEERING_STATE_OR_INPUT_CHANGED",
    "EXECUTION_SELECTION_INVALID",
    "GATEWAY_JOB_FAILED",
    "GATEWAY_JOB_IN_PROGRESS",
    "GATEWAY_JOB_UNAVAILABLE",
    "GATEWAY_NEW_STAGE_BOUNDARY_REQUIRED",
    "INVALID_OUTPUT_CAP",
    "INVALID_TOOL_ARGUMENTS",
    "INVALID_TOOL_HISTORY",
    "INVALID_TOOL_OWNERSHIP",
    "INVALID_V14_REQUEST",
    "LOCAL_INITIALIZATION_FAILED",
    "MEMORY_STALE",
    "MISSING_REQUIRED_TOOL_CALL",
    "MIXED_TOOL_BATCH",
    "OUTPUT_PROTOCOL_INVALID",
    "PERMISSION_REQUIRED",
    "PROVIDER_PAYLOAD_ERROR",
    "PROVIDER_PRIVACY_RESTRICTED",
    "RATE_LIMIT_EXCEEDED",
    "REASONING_BUDGET_EXHAUSTED",
    "REQUEST_REJECTED",
    "RESOURCE_DEADLINE",
    "SAVED_POLICY_UNAVAILABLE",
    "LOCAL_STORAGE_FAILURE",
    "CONTENT_POLICY_REFUSAL",
    "SERIALIZATION_ERROR",
    "SERVICE_UNAVAILABLE",
    "TERMINAL_JOB_NOT_RESUMABLE",
    "TOOL_CHOICE_MISMATCH",
    "UNAUTHORIZED_TOOL_CALL",
    "UNSUPPORTED_INSTRUCTION_CONTENT",
}
SAFE_VERSION = re.compile(r"[a-zA-Z0-9._+-]{1,48}")
SAFE_DEVICE = re.compile(r"[a-zA-Z0-9 ._()+-]{1,80}")
# Match the app's bounded symbols, including Kotlin's final-method mangled suffix.
SAFE_FRAME = re.compile(r"(?:dev\.(?:chungjungsoo|melo)\.gptmobile|android|androidx|com\.android|java|kotlin|kotlinx\.coroutines)\.(?=[A-Za-z0-9_.$<>-]{1,145}:[0-9]{1,6}$)[A-Za-z0-9_.$<>]+(?:-[A-Za-z0-9_$-]+)?:[0-9]{1,6}", re.ASCII)
SAFE_EVENT = re.compile(r"-[0-9]{1,5}ms [DIWEF] (?:app|chat|voice|gateway|local|tools)(?: [A-Z][A-Z0-9_]{0,63})?")
SAFE_TYPE = re.compile(r"[A-Za-z][A-Za-z0-9_$]{0,63}")
SAFE_ATTACHMENT_NAME = re.compile(r"[^\x00-\x1f\x7f]{1,100}")
SAFE_ATTACHMENT_HASH = re.compile(r"[a-f0-9]{64}")
SECRET = re.compile(
    r"(?i)\b(?:bearer\s+[^\s,;]+|ghs_[a-z0-9._-]+|(?:gh[pousr]_|github_pat_|sk-|hf_|xox[baprs]-)[a-z0-9_-]{8,}"
    r"|(?:authorization|api[_ -]?key|password|(?:access|refresh)[_ -]?token|client[_ -]?secret)\s*[:=]\s*[^\s,;]+)"
)
RETRY_LEASE = 120
ADMISSION_WINDOW = 600
CONTEXT_ENUMS = {
    "source": {"CHAT_FAILURE", "STRUCTURED_EVENT", "TOOL_RESULT", "VOICE_STATE", "EXCEPTION", "PROCESS_EXIT", "CODE_ONLY", "MANUAL_REPORT"},
    "stage": {"admission", "planning", "repository_admission", "provider_admission", "request_validation", "message_admission",
              "conversation_admission", "backend_admission", "binding_admission", "execution_admission", "connection_preflight",
              "dns_resolution", "dns", "connection", "response_stream", "tls", "cancelled", "transport", "provider_generation",
              "model_invocation", "provider_wait", "tool_precheck", "tool_readiness", "tool_admission", "task_budget", "inventory_pagination",
              "tool_dispatch", "tool_execution", "tool_continuation", "tool_reconciliation", "backend_template", "gateway_recovery",
              "gateway_dispatch", "review_compatibility", "answer_review", "engineering_guard", "claim_extraction", "claim_verification", "verification",
              "final_synthesis", "delivery", "lifecycle", "application_persistence", "voice_capture", "audio_focus", "capture_configuration", "capture_initialization", "capture_start", "capture_read", "retrieval", "precheck", "redirect_precheck", "voice_recognition", "voice_playback"},
    "provider": {"OPENAI", "ANTHROPIC", "GOOGLE", "GROQ", "OLLAMA", "OPENROUTER", "LLAMA", "GATEWAY", "LOCAL", "CUSTOM", "LITERT_LM", "FREE", "NVIDIA"},
    "operation": capsule.BUILTIN_TOOL_OPERATIONS | {"github_context", "github_read", "github_search", "github_pr", "github_issue", "github_ci", "github_commit",
                  "github_watch_checks", "github_stage_patch", "github_write", "github_release", "github_repository", "github_decide",
                  "github_review", "github_engineering", "repository_graph", "mcp", "web_search", "read_url", "voice_capture",
                  "voice_recognition", "voice_playback"},
    "remoteAcceptance": {"YES", "NO", "UNKNOWN"},
    "jobState": {"QUEUED", "RUNNING", "WAITING_FOR_CLIENT_TOOL", "WAITING_FOR_APPROVAL", "PAUSED", "CANCELLING", "CANCELLED", "COMPLETED", "FAILED"},
    "recoveryAction": {"OPEN_ACTIVE_JOB", "RETURN_CLIENT_TOOL_RESULTS", "WAIT_FOR_ACTIVE_JOB", "QUEUE_INSTRUCTION", "RESOLVE_ACTIVE_JOB",
                       "RECONCILE_ACTIVE_GATEWAY_JOB", "REFRESH_REPOSITORY_ACCESS", "CHANGE_REPOSITORY", "SELECT_REF", "RECONCILE_OUTCOME",
                       "REVIEW_AUTHORIZATION", "RETRY_AFTER_BACKOFF", "RETRY_AFTER_CONFIGURATION_CHANGE", "MICROPHONE_PERMISSION",
                       "RETRY_RECOGNITION", "RETRY_PLAYBACK", "SPEECH_SERVICE", "SPEECH_LANGUAGE", "LOCAL_MODEL"},
    "reasonCode": {"SELECTION_NOT_OBJECT", "SELECTION_SCHEMA_INVALID", "SELECTION_IDENTITY_INVALID", "SELECTION_CREDENTIAL_REFERENCE_INVALID"},
}
CONTEXT_ACCEPTANCE_REASONS = {
    "GITHUB_TASK_IDENTITY_CHANGED", "GITHUB_ACCEPTANCE_CONTRACT_MISSING", "GITHUB_ACCEPTANCE_PLAN_MISSING", "GITHUB_ACCEPTANCE_CRITERIA_MISSING", "GITHUB_ACCEPTANCE_NOT_APPLICABLE",
    "UNVERIFIED_ACCEPTANCE_CRITERIA", "ACCEPTED_TASK_DEADLINE_REACHED", "ACCEPTANCE_EVIDENCE_MISSING",
    "TOOL_BUDGET_EXHAUSTED", "VERIFICATION_RESERVE_REACHED", "FIXTURE_CLEANUP_UNVERIFIED",
    "COMBINED_BUDGET_EXHAUSTED", "AUTHORIZED_CATALOG_INCOMPLETE", "RECORDED_OPERATION_BLOCKERS", "BOUNDED_INVENTORY_SAMPLE_REACHED",
    "INVENTORY_CONTINUATION_BLOCKED", "CAPABILITY_PREREQUISITES_MISSING", "PRIMARY_EVIDENCE_INCOMPLETE",
    "SAVED_VIEW_PERSISTENCE_UNAVAILABLE", "RECONCILE_REMOTE_OUTCOME", "RECORDED_EXECUTION_FAILURE",
    "WAITING_FOR_APPROVAL", "APPROVAL_REJECTED", "GITHUB_EVIDENCE_INCOMPLETE", "STATUS_READ_PENDING", "STATUS_OBSERVATION_UNAVAILABLE", "STATUS_OBSERVATIONS_COMPLETE",
}
CONTEXT_ACCEPTANCE_RECOVERY = {
    "RESTORE_ACCEPTED_TASK_CONTRACT", "RESTORE_ACCEPTED_TASK_CRITERIA",
    "RESUME_UNFINISHED_WORK", "RESUME_VERIFICATION", "RECONCILE_REMOTE_OUTCOME", "RESUME_UNVERIFIED_REQUIREMENTS",
    "RECONCILE_CATALOG_CONTRACTS", "RESUME_ISSUED_CATALOG_CONTINUATION", "RECONCILE_CATALOG_SNAPSHOT",
    "RESOLVE_BOUND_APPROVAL", "RECHECK_OWNED_FIXTURE_PREFLIGHT", "RECONCILE_OWNED_FIXTURE",
    "REVIEW_SHARED_COMBINED_ALLOWANCE", "REVIEW_REMAINING_SCOPE_AND_BUDGET", "RESOLVE_CAPABILITY_PREREQUISITE", "AUTHORIZE_NEW_TIME_WINDOW", "NEW_TASK_REQUIRED",
    "RESTORE_AUTHORIZED_CONFIGURATION", "INSPECT_EXECUTION_FAILURE", "INSPECT_EXISTING_WORKFLOW_AT_RECORDED_REVISION",
}
CONTEXT_REVIEW_STAGES = {"review_comparison", "approval"}
CONTEXT_REVIEW_RECOVERY = {"SELECT_REVIEW_BASELINE", "RESTORE_REVIEW_COMPARISON_EVIDENCE"}
CONTEXT_ENUMS_V2 = {
    **CONTEXT_ENUMS,
    "stage": CONTEXT_ENUMS["stage"] | {"acceptance_verification"},
    "reasonCode": CONTEXT_ENUMS["reasonCode"] | CONTEXT_ACCEPTANCE_REASONS,
    "recoveryAction": CONTEXT_ENUMS["recoveryAction"] | CONTEXT_ACCEPTANCE_RECOVERY,
}
CONTEXT_ENUMS_V3 = {
    **CONTEXT_ENUMS_V2,
    "stage": CONTEXT_ENUMS_V2["stage"] | CONTEXT_REVIEW_STAGES,
    "recoveryAction": CONTEXT_ENUMS_V2["recoveryAction"] | CONTEXT_REVIEW_RECOVERY,
}
CONTEXT_RECOVERY_REASONS = {
    "PROVIDER_WAIT_CHECKPOINT_CHANGED", "PROVIDER_WAIT_EVIDENCE_UNAVAILABLE", "PROVIDER_WAIT_OUTCOME_UNKNOWN",
    "PROVIDER_WAIT_TASK_CHANGED", "PROVIDER_WAIT_CHECKPOINT_INVALID", "PROVIDER_WAIT_INPUT_CHANGED",
    "PROVIDER_WAIT_PREFIX_CHANGED", "PROVIDER_WAIT_REVIEW_REQUIRED", "RESEARCH_RECOVERY_ACTION_CHANGED",
    "GITHUB_EXTRACTION_OUTPUT_LIMIT", "GITHUB_EXTRACTION_INVALID_RESPONSE", "GITHUB_EXTRACTION_TIMEOUT",
    "GITHUB_EXTRACTION_UNAVAILABLE", "GITHUB_EXTRACTION_FAILED",
    "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT",
}
CONTEXT_RECOVERY_ACTIONS = {
    "REVIEW_SAVED_RECOVERY", "REVIEW_APPLICATION_EVIDENCE", "UPDATE_OUTPUT_CAPACITY_OR_REMAINING_REQUEST", "INSPECT_SAVED_PROVIDER_ATTEMPT", "RECONCILE_TOOL_RECEIPTS", "RESUME_THIS_BATCH_WITH_A_SMALLER_CLAIM_LIMIT",
    "RESUME_THIS_BATCH_WITH_STRICT_SCHEMA", "RESUME_UNFINISHED_EXTRACTION_BATCHES",
    "INSPECT_THE_RECORDED_PROVIDER_FAILURE", "RETRY_CLAIM_EXTRACTION_FROM_SAVED_RECEIPTS",
    "REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT", "INSPECT_SAVED_EXTRACTION_STATE", "UPDATE_EXTRACTION_INPUT_CAPACITY",
    "INSPECT_VERIFICATION_FAILURE", "INSPECT_CONTINUATION_FAILURE", "REPLAN_REQUEST_BUDGET", "SEND_ORIGINAL_REQUEST",
}
ERROR_CODES.update(capsule.CONVERSATION_RECOVERY_CODES | capsule.EXECUTION_COMPLETION_CODES | capsule.SILENCED_CAPTURE_CODES | repository_operations.ERROR_CODES)
CONTEXT_TOOL_PRECHECK_REASONS = {
    "BUDGET_EXHAUSTED", "COMBINED_BUDGET_EXHAUSTED", "TOOL_BATCH_OVERSIZE", "DUPLICATE_INVOCATION", "REPEATED_FAILURE", "BUDGET_CHECKPOINT_UNAVAILABLE", "TOOL_PRECHECK_FAILED",
    "UNSUPPORTED_TOOL_CONTRACT", "UNSUPPORTED_OPERATION", "UNKNOWN_TOOL", "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED",
    "SAVED_VIEW_CURSOR_MALFORMED", "SAVED_VIEW_CONTEXT_MISMATCH", "TOOL_ARGUMENT_SCHEMA_REJECTED", "TOOL_ARGUMENT_CONSTRAINT_REJECTED", "GITHUB_REPOSITORY_INPUT_REJECTED", "GITHUB_CI_RUN_SELECTOR_REQUIRED", "GITHUB_REPOSITORY_SELECTOR_INCOMPLETE", "GITHUB_SEARCH_QUERY_EMPTY", "GITHUB_SEARCH_QUERY_TOO_LONG", "GITHUB_SEARCH_FUZZY_QUERY_INVALID", "GITHUB_ARGUMENT_PRECHECK_UNCLASSIFIED",
}
CONTEXT_ENUMS_V4 = {
    **CONTEXT_ENUMS_V3,
    "reasonCode": CONTEXT_ENUMS_V3["reasonCode"] | CONTEXT_RECOVERY_REASONS | CONTEXT_TOOL_PRECHECK_REASONS,
    "recoveryAction": CONTEXT_ENUMS_V3["recoveryAction"] | CONTEXT_RECOVERY_ACTIONS,
    "originalFailureCode": ERROR_CODES,
}
CONTEXT_ENUMS_V6 = {**CONTEXT_ENUMS_V4, "reasonCode": CONTEXT_ENUMS_V4["reasonCode"] | ENGINEERING_REASONS | MODEL_PREPARATION_REASONS, "stage": CONTEXT_ENUMS_V4["stage"] | {"model_preparation"}}
CONTEXT_ENUMS_V7 = {**CONTEXT_ENUMS_V6, "stage": CONTEXT_ENUMS_V6["stage"] | {"voice_reply", "voice_response_wait"}}
CONTEXT_NUMBERS = {"occurredAtMillis": (1, 9_999_999_999_999), "httpStatus": (100, 599), "retryAfterMillis": (0, 86_400_000)}
CONTEXT_ACCEPTANCE_NUMBERS = {"requiredCriteria": (0, 100_000), "verifiedCriteria": (0, 100_000), "remainingCriteria": (0, 100_000)}
CONTEXT_RECOVERY_NUMBERS = {"originalHttpStatus": (100, 599), "ownershipFence": (0, 9_223_372_036_854_775_807)}
CONTEXT_FLAGS = {"dispatched", "retryable", "resumeAllowed", "requiresReconciliation"}
CONTEXT_HASHES = {"runIdHash", "invocationIdHash", "callIdHash", "jobIdHash", "activeJobIdHash", "exceptionFingerprint"}
CONTEXT_RECOVERY_HASHES = {"checkpointBindingHash", "checkpointDigestHash", "resumeClaimIdHash"}
CONTEXT_SELECTION_FIELDS = {"profile_uid", "profile_revision", "provider_connection_id", "provider_connection_revision", "provider_kind",
                            "configured_endpoint", "requested_model_id", "generation_parameters", "privacy_scope", "tool_owner",
                            "required_capability_policy", "credential_reference", "credential_account_identity", "approved_alias_mapping"}
CONTEXT_FIELDS = (set(CONTEXT_ENUMS) | set(CONTEXT_NUMBERS) | CONTEXT_FLAGS | CONTEXT_HASHES | {"missingFields", "invalidFields"}) - {"source", "occurredAtMillis"}
CONTEXT_FIELDS_V2 = CONTEXT_FIELDS | set(CONTEXT_ACCEPTANCE_NUMBERS)
CONTEXT_FIELDS_V4 = CONTEXT_FIELDS_V2 | set(CONTEXT_RECOVERY_NUMBERS) | CONTEXT_RECOVERY_HASHES | {"originalFailureCode"}
CONTEXT_FIELDS_V5 = CONTEXT_FIELDS_V4 | {"diagnostics"}
CONTEXT_VERSION_FIELDS = {1: CONTEXT_FIELDS, 2: CONTEXT_FIELDS_V2, 3: CONTEXT_FIELDS_V2, 4: CONTEXT_FIELDS_V4, 5: CONTEXT_FIELDS_V5, 6: CONTEXT_FIELDS_V5, 7: CONTEXT_FIELDS_V5}
CONTEXT_LABELS = {
    "stage": "Failure stage", "provider": "Provider family", "operation": "Operation family", "httpStatus": "HTTP status",
    "retryAfterMillis": "Retry delay (ms)", "dispatched": "Dispatched", "retryable": "Retryable", "resumeAllowed": "Resume allowed",
    "requiresReconciliation": "Requires reconciliation", "remoteAcceptance": "Remote acceptance", "jobState": "Reported job state",
    "recoveryAction": "Recovery action", "reasonCode": "Reason code", "missingFields": "Missing selection fields",
    "invalidFields": "Invalid selection fields", "runIdHash": "Run identity SHA-256", "invocationIdHash": "Invocation identity SHA-256",
    "callIdHash": "Call identity SHA-256", "jobIdHash": "Reported job identity SHA-256", "activeJobIdHash": "Active job identity SHA-256",
    "exceptionFingerprint": "Exception type/frame fingerprint SHA-256",
    "requiredCriteria": "Required acceptance criteria", "verifiedCriteria": "Verified acceptance criteria",
    "remainingCriteria": "Remaining acceptance criteria",
    "originalFailureCode": "Original interruption code", "originalHttpStatus": "Original interruption HTTP status",
    "checkpointBindingHash": "Checkpoint binding SHA-256", "checkpointDigestHash": "Checkpoint digest SHA-256",
    "resumeClaimIdHash": "Resume claim SHA-256", "ownershipFence": "Recovery ownership fence",
}


class ReportError(Exception):
    def __init__(self, status, code, retry_after=0):
        self.status, self.code, self.retry_after = status, code, retry_after
        super().__init__(code)


def _field(values, key, rule, default=None):
    value = values.get(key, default)
    if not isinstance(value, str) or not rule.fullmatch(value):
        raise ReportError(422, "INVALID_REPORT")
    return value


def _text(values, key, limit):
    value = values.get(key)
    if not isinstance(value, str) or not 0 < len(value.strip()) <= limit:
        raise ReportError(422, "INVALID_REPORT")
    value = "".join(c for c in value if c in "\n\t" or c.isprintable()).strip()
    if not value:
        raise ReportError(422, "INVALID_REPORT")
    return SECRET.sub("[redacted]", value)


def _lines(values, key, limit, valid):
    value = values.get(key, [])
    if not isinstance(value, list) or len(value) > limit or any(not isinstance(line, str) or not valid(line) for line in value):
        raise ReportError(422, "INVALID_REPORT")
    return value


def marker(report_id):
    return f"<!-- gpt-mobile-report:{report_id} -->"


def _attachment(value):
    fields = {"name", "mediaType", "originalBytes", "sha256", "text"}
    if not isinstance(value, dict) or set(value) != fields:
        raise ReportError(422, "INVALID_REPORT")
    name = _field(value, "name", SAFE_ATTACHMENT_NAME)
    media = value.get("mediaType")
    size = value.get("originalBytes")
    digest = value.get("sha256")
    if media not in {"text/plain", "text/markdown", "application/json"} or type(size) is not int or not 1 <= size <= 4096:
        raise ReportError(422, "INVALID_REPORT")
    if not isinstance(digest, str) or not SAFE_ATTACHMENT_HASH.fullmatch(digest):
        raise ReportError(422, "INVALID_REPORT")
    text = _text(value, "text", 1536)
    return name, media, size, digest, text


def _report_context(value):
    required = {"schemaVersion", "occurredAtMillis", "source", "unavailableFields"}
    if not isinstance(value, dict) or not required <= value.keys():
        raise ReportError(422, "INVALID_REPORT")
    version = value["schemaVersion"]
    if type(version) is not int or version not in CONTEXT_VERSION_FIELDS:
        raise ReportError(422, "INVALID_REPORT")
    fields = CONTEXT_VERSION_FIELDS[version]
    if set(value) - required - fields:
        raise ReportError(422, "INVALID_REPORT")
    # A released client used v2 for review extensions. Accept those exact approved
    # payloads as well as v3; clients require readiness for both 2 and 3 before sending them.
    enums = CONTEXT_ENUMS if version == 1 else CONTEXT_ENUMS_V7 if version >= 7 else CONTEXT_ENUMS_V6 if version >= 6 else CONTEXT_ENUMS_V4 if version in (4, 5) else CONTEXT_ENUMS_V3
    for key, choices in enums.items():
        if key in value and (not isinstance(value[key], str) or value[key] not in choices):
            raise ReportError(422, "INVALID_REPORT")
    if value.get("reasonCode") in MODEL_PREPARATION_REASONS and value.get("stage") != "model_preparation":
        raise ReportError(422, "INVALID_REPORT")
    reason = value.get("reasonCode")
    # A Combined budget limit already belonged to the v2 chat acceptance contract.
    # Only a tool precheck claims that a particular call was never dispatched.
    acceptance_reason = reason in CONTEXT_ACCEPTANCE_REASONS and value.get("source") == "CHAT_FAILURE" and value.get("stage") != "tool_precheck"
    if reason in CONTEXT_TOOL_PRECHECK_REASONS and not acceptance_reason and not (
        version in (4, 5, 6, 7) and value.get("source") == "TOOL_RESULT" and value.get("stage") == "tool_precheck" and value.get("dispatched") is False and value.get("requiresReconciliation") is not True
    ):
        raise ReportError(422, "INVALID_REPORT")
    numbers = CONTEXT_NUMBERS if version == 1 else {**CONTEXT_NUMBERS, **CONTEXT_ACCEPTANCE_NUMBERS}
    if version in (4, 5, 6, 7):
        numbers = {**numbers, **CONTEXT_RECOVERY_NUMBERS}
    for key, (low, high) in numbers.items():
        if key in value and (type(value[key]) is not int or not low <= value[key] <= high):
            raise ReportError(422, "INVALID_REPORT")
    if version in (2, 3, 4, 5, 6, 7):
        required_count = value.get("requiredCriteria")
        verified_count = value.get("verifiedCriteria")
        remaining_count = value.get("remainingCriteria")
        if required_count is not None and (
            verified_count is not None and verified_count > required_count
            or remaining_count is not None and remaining_count > required_count
            or verified_count is not None and remaining_count is not None and verified_count + remaining_count != required_count
        ):
            raise ReportError(422, "INVALID_REPORT")
    for key in CONTEXT_FLAGS:
        if key in value and type(value[key]) is not bool:
            raise ReportError(422, "INVALID_REPORT")
    for key in CONTEXT_HASHES | (CONTEXT_RECOVERY_HASHES if version in (4, 5, 6, 7) else set()):
        if key in value and (not isinstance(value[key], str) or not re.fullmatch(r"[a-f0-9]{64}", value[key])):
            raise ReportError(422, "INVALID_REPORT")
    for key in ("missingFields", "invalidFields"):
        if key in value:
            allowed_names = CONTEXT_SELECTION_FIELDS | (ENGINEERING_FIELDS if version >= 6 and value.get("reasonCode") in ENGINEERING_REASONS else set())
            names = _lines(value, key, len(allowed_names), lambda name: name in allowed_names)
            if len(names) != len(set(names)):
                raise ReportError(422, "INVALID_REPORT")
    unavailable = _lines(value, "unavailableFields", len(fields), lambda name: name in fields)
    # Omitted observations remain explicit. An absent dispatch fact cannot be
    # presented as false, and an unknown field cannot carry arbitrary metadata.
    if len(unavailable) != len(set(unavailable)) or set(unavailable) != fields - value.keys():
        raise ReportError(422, "INVALID_REPORT")
    if version in (5, 7) or version == 6 and "diagnostics" in value:
        try:
            diagnostic = validate_diagnostics(value.get("diagnostics"))
            if version == 5 and diagnostic["schemaVersion"] != 1:
                raise ValueError("diagnostic extension requires context version six")
            if version == 6 and diagnostic["schemaVersion"] == 3 or version == 7 and diagnostic["schemaVersion"] != 3:
                raise ValueError("incident capsule requires context version seven")
            if not capsule.repeat_history_aligned(diagnostic["values"], value.get("callIdHash")):
                raise ValueError("repeat history links to the current call")
        except ValueError as error:
            raise ReportError(422, "INVALID_REPORT") from error
    return value


def _context_body(context):
    occurred = datetime.fromtimestamp(context["occurredAtMillis"] / 1000, timezone.utc).isoformat(timespec="milliseconds")
    rows = [("Context schema", str(context["schemaVersion"])), ("Client occurrence time", occurred), ("Capture source", context["source"])]
    for key, label in CONTEXT_LABELS.items():
        if key not in context:
            continue
        value = context[key]
        if isinstance(value, list):
            rendered = ", ".join(sorted(value)) if value else "[]"
        elif type(value) is bool:
            rendered = "true" if value else "false"
        else:
            rendered = str(value)
        if context["schemaVersion"] >= 6 and key in {"missingFields", "invalidFields"}:
            label = "Missing request fields" if key == "missingFields" else "Invalid request fields"
        rows.append((label, rendered))
    body = "\n\n### Diagnostic context\n\n| Field | Recorded value |\n| --- | --- |\n"
    body += "\n".join(f"| {label} | `{value}` |" for label, value in rows)
    unavailable = sorted(context["unavailableFields"])
    if unavailable:
        body += "\n\nUnavailable fields: " + ", ".join(f"`{name}`" for name in unavailable) + "."
        body += " These observations were not retained; absence does not establish success, non-dispatch, or permission to retry."
    else:
        body += "\n\nUnavailable fields: none declared by this capture."
    if context["schemaVersion"] in (5, 6, 7) and "diagnostics" in context:
        body += diagnostics_body(context["diagnostics"])
    return body


BATCH_FEATURE = "ISSUE_REPORT_BATCH_V1"
BATCH_COMMON = ("version", "build", "commit", "android", "sdk", "device")
BATCH_DETAIL = set(BATCH_COMMON) | {"errorType", "frames", "events", "context"}


def _batch_issue(values):
    """One manifest and one issue; child IDs are evidence, never independent creates."""
    if set(values) - ({"reportId", "source", "batch"} | set(BATCH_COMMON)):
        raise ReportError(422, "INVALID_REPORT")
    batch = values.get("batch")
    if (not isinstance(batch, dict) or set(batch) - {"schemaVersion", "firstObservedMillis", "lastObservedMillis", "incidents"}
            or type(batch.get("schemaVersion", 1)) is not int or batch.get("schemaVersion", 1) != 1):
        raise ReportError(422, "INVALID_REPORT")
    first, last = batch.get("firstObservedMillis"), batch.get("lastObservedMillis")
    members = batch.get("incidents")
    if (type(first) is not int or type(last) is not int or not 0 < first <= last <= 9_223_372_036_854_775_807
            or not isinstance(members, list) or not 2 <= len(members) <= 24):
        raise ReportError(422, "INVALID_REPORT")
    ids, sections, total = set(), [], 0
    for member in members:
        if (not isinstance(member, dict) or set(member) - {"reportId", "payloadSha256", "feature", "errorCode", "firstObservedMillis", "lastObservedMillis", "occurrences", "correlations", "detail", "complete"}):
            raise ReportError(422, "INVALID_REPORT")
        identity = _field(member, "reportId", REPORT_ID)
        digest = _field(member, "payloadSha256", re.compile(r"[0-9a-f]{64}"))
        start, end = member.get("firstObservedMillis"), member.get("lastObservedMillis", member.get("firstObservedMillis"))
        count, complete = member.get("occurrences", 1), member.get("complete", False)
        detail = member.get("detail", {})
        correlations = member.get("correlations", {})
        if (identity in ids or identity == values["reportId"] or type(start) is not int or type(end) is not int
                or not first <= start <= end <= last or type(count) is not int or not 1 <= count <= 100_000
                or type(complete) is not bool or not isinstance(detail, dict) or set(detail) - BATCH_DETAIL
                or not isinstance(correlations, dict) or set(correlations) - {"runIdHash", "jobIdHash", "invocationIdHash", "callIdHash", "activeJobIdHash"}
                or any(not isinstance(value, str) or re.fullmatch(r"[a-f0-9]{64}", value) is None for value in correlations.values())):
            raise ReportError(422, "INVALID_REPORT")
        ids.add(identity)
        # Reconstruct only a debug projection. Recursion cannot accept another batch or
        # arbitrary user text because the detail key set is closed above.
        child = {"reportId": identity, "source": "debug"}
        child.update({key: detail.get(key, values[key]) for key in BATCH_COMMON})
        child.update({"feature": member.get("feature"), "errorCode": member.get("errorCode")})
        child.update({key: detail[key] for key in ("errorType", "frames", "events", "context") if key in detail})
        _, issue = issue_from_report(child)
        if complete:
            payload = json.dumps(child, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            if hashlib.sha256(payload).hexdigest() != digest:
                raise ReportError(422, "INVALID_REPORT")
        total += count
        body = issue["body"].rsplit("\n\n" + marker(identity), 1)[0]
        # Shared app/device metadata appears once in the enclosing report.
        if not (set(detail) & set(BATCH_COMMON)):
            body = re.sub(r"\n\n### App and device\n\n[^\n]*\n[^\n]*", "", body, count=1)
        summary = (f"### Incident {len(ids)} · {count} occurrence(s)\n\n"
                   f"- Report ID: `{identity}`\n- Original SHA-256: `{digest}`\n"
                   f"- First / last observation (Unix milliseconds): {start} / {end}\n\n")
        if not complete:
            summary += "Full redacted evidence is retained in the app's local batch export; this public manifest is bounded.\n\n"
        if correlations:
            summary += "\n".join(f"- {key}: `{value}`" for key, value in correlations.items()) + "\n\n"
        sections.append(summary + body)
    metadata = (f"### App and device\n\n- App {values['version']} (build {values['build']}, commit `{values['commit']}`)"
                f"\n- Android {values['android']} (API {values['sdk']}) · {values['device']}")
    return values["reportId"], {
        "title": f"[Debug] {len(members)} incidents · {total} occurrences",
        "body": f"### Incident batch\n\n{len(members)} incidents · {total} occurrences. One reviewed snapshot.\n\n" +
                "\n\n".join(sections) + "\n\n" + metadata + "\n\n" + marker(values["reportId"]),
    }


def issue_from_report(values):
    allowed = {"reportId", "source", "title", "description", "version", "build", "commit", "android", "sdk", "device",
               "feature", "errorCode", "errorType", "frames", "events", "context", "attachment", "batch"}
    if not isinstance(values, dict) or set(values) - allowed:
        raise ReportError(422, "INVALID_REPORT")
    report_id = _field(values, "reportId", REPORT_ID)
    version = _field(values, "version", SAFE_VERSION)
    commit = _field(values, "commit", re.compile(r"(?:[a-f0-9]{7,40}|unknown)"))
    android = _field(values, "android", SAFE_VERSION)
    device = _field(values, "device", SAFE_DEVICE)
    build, sdk = values.get("build"), values.get("sdk")
    if type(build) is not int or not 0 < build <= 2_147_483_647 or type(sdk) is not int or not 1 <= sdk <= 999:
        raise ReportError(422, "INVALID_REPORT")
    events = _lines(values, "events", 16, SAFE_EVENT.fullmatch)
    if any(len(event.split()) == 4 and event.split()[3] not in ERROR_CODES for event in events):
        raise ReportError(422, "INVALID_REPORT")
    context = _report_context(values["context"]) if "context" in values else None
    source = values.get("source")
    if source == "batch":
        return _batch_issue(values)
    if "batch" in values:
        raise ReportError(422, "INVALID_REPORT")
    if source == "manual" and not ({"feature", "errorCode", "errorType", "frames"} & values.keys()):
        title = " ".join(_text(values, "title", 120).split()).replace("@", "＠")
        description = _text(values, "description", 1200)
        # Indented code keeps links, HTML, mentions and hidden report markers in user text inert.
        body = "### What happened\n\n" + "\n".join("    " + line for line in description.split("\n"))
        if "attachment" in values:
            name, media, size, digest, text = _attachment(values["attachment"])
            body += (f"\n\n### Approved text attachment\n\n- `{name}` · `{media}` · {size} original bytes"
                     f"\n- Original SHA-256: `{digest}`\n\n" + "\n".join("    " + line for line in text.split("\n")))
    elif source == "debug" and not ({"title", "description"} & values.keys()):
        if "attachment" in values:
            raise ReportError(422, "INVALID_REPORT")
        feature, code = values.get("feature"), values.get("errorCode")
        if not isinstance(feature, str) or feature not in FEATURES or not isinstance(code, str) or code not in ERROR_CODES:
            raise ReportError(422, "INVALID_REPORT")
        title = f"[Debug] {FEATURES[feature]} · {code}"
        body = f"### Error\n\n{FEATURES[feature]} · `{code}`"
        if "errorType" in values:
            body += "\n\nException type · `" + _field(values, "errorType", SAFE_TYPE) + "`"
        frames = _lines(values, "frames", 8, SAFE_FRAME.fullmatch)
        if frames:
            body += "\n\n### Stack frames\n\n" + "\n".join("    " + frame for frame in frames)
    else:
        raise ReportError(422, "INVALID_REPORT")
    if context is not None:
        body += _context_body(context)
    body += f"\n\n### App and device\n\n- App {version} (build {build}, commit `{commit}`)\n- Android {android} (API {sdk}) · {device}"
    if events:
        body += "\n\n### Recent app events\n\n" + "\n".join("    " + event for event in events)
    return report_id, {"title": title, "body": f"{body}\n\n{marker(report_id)}"}


def report_group_key(values):
    """Conservative, versioned topic identity; never retain raw titles in the group index."""
    if values["source"] == "manual":
        aliases = {"crashes": "crash", "crashed": "crash", "crashing": "crash",
                   "fails": "fail", "failed": "fail", "failing": "fail", "failure": "fail",
                   "stopped": "stop", "stops": "stop", "stopping": "stop",
                   "requests": "request", "errors": "error"}
        stop = {"a", "an", "the", "please", "my", "this", "some"}
        def words(text):
            return [aliases.get(word, word) for word in re.findall(r"[^\W_]+", unicodedata.normalize("NFKC", text).casefold())
                    if word not in stop]
        title = words(values["title"])
        if not title:
            return None
        informative = set(title) - {"app", "bug", "issue", "problem", "error", "fail", "crash", "request", "feature", "fix", "add"}
        identity = ["manual", title]
        # Generic or very short subjects are not enough to join unrelated reports.
        if len(informative) < 3:
            description = words(values["description"])
            if len(description) < 3:
                return None
            identity.append(description)
    elif values["source"] == "debug":
        context = values.get("context") or {}
        diagnostics = (context.get("diagnostics") or {}).get("values") or {}
        discriminators = {key: diagnostics[key] for key in (
            "gateway_capability_failure_kind", "read_handle_kind", "acceptance_mismatch",
            "review_comparison_state", "pending_tool_receipt_state", "tool_budget_kind",
            "tool_protocol_recovery_outcome", "catalog_selector_state", "tool_reason_code", "incident_phase"
        ) if key in diagnostics}
        cause = context.get("originalFailureCode")
        frames = [frame.rsplit(":", 1)[0] for frame in values.get("frames", [])[:3]]
        if values["errorCode"] in {"APP_ERROR", "CHAT_FAILED", "TOOL_PRECHECK_FAILED"} and not (cause or frames or discriminators or context.get("exceptionFingerprint")):
            return None
        identity = ["debug", values["feature"], values["errorCode"], cause,
                    values.get("errorType"), context.get("exceptionFingerprint"), frames, discriminators]
    else:
        # A mixed reviewed batch is already grouped and must remain intact.
        return None
    return hashlib.sha256(json.dumps(["report-group-v1", identity], sort_keys=True, ensure_ascii=False).encode()).hexdigest()


class GroupTargetUnavailable(Exception):
    """The canonical issue is confirmed closed; no comment was dispatched."""


class GitHubRequestError(Exception):
    def __init__(self, status=0, retry_after=0):
        self.status, self.retry_after = status, retry_after


class GitHubIssuePublisher:
    def __init__(self, app_id, installation_id, app_slug, private_key_file, clock=time.time):
        # Parsing and rendering approved reports do not require a signing provider.
        # Creating a publisher still requires the production cryptography package.
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric import rsa

        if not (app_id.isdecimal() and installation_id.isdecimal() and re.fullmatch(r"[a-z0-9-]{1,100}", app_slug)):
            raise ValueError("Configure the reporting App ID, installation ID and slug")
        self.app_id = app_id
        self.installation_id = installation_id
        self.bot_login = app_slug + "[bot]"
        self.key = serialization.load_pem_private_key(private_key_file.read_bytes(), password=None)
        if not isinstance(self.key, rsa.RSAPrivateKey):
            raise ValueError("The reporting GitHub App requires an RSA private key")
        self.clock = clock
        self.opener = urllib.request.build_opener(NoRedirect)
        self.token_lock = threading.Lock()
        self.token = ""
        self.token_expiry = 0

    def _request(self, path, token, payload=None):
        request = urllib.request.Request(
            "https://api.github.com" + path,
            data=json.dumps(payload).encode() if payload is not None else None,
            headers={"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json",
                     "Content-Type": "application/json", "User-Agent": "GPT-Mobile-Issue-Reporter/1",
                     "X-GitHub-Api-Version": "2022-11-28"},
        )
        try:
            with self.opener.open(request, timeout=15) as response:
                data = response.read(2_000_001)
                if len(data) > 2_000_000:
                    raise GitHubRequestError()
                return json.loads(data)
        except urllib.error.HTTPError as error:
            with closing(error):
                retry = error.headers.get("Retry-After", "")
                reset = error.headers.get("X-RateLimit-Reset", "")
                seconds = int(retry) if retry.isdecimal() and len(retry) <= 8 else 0
                if error.headers.get("X-RateLimit-Remaining") == "0" and reset.isdecimal() and len(reset) <= 12:
                    seconds = max(seconds, int(reset) - int(self.clock()), 60)
                raise GitHubRequestError(error.code, seconds) from None
        except (OSError, ValueError, UnicodeError):
            raise GitHubRequestError() from None

    def _installation_token(self):
        from cryptography.hazmat.primitives import hashes
        from cryptography.hazmat.primitives.asymmetric import padding

        def encoded(value):
            return base64.urlsafe_b64encode(value).rstrip(b"=")

        with self.token_lock:
            now = int(self.clock())
            if self.token_expiry > now + 60:
                return self.token
            claims = json.dumps({"iat": now - 60, "exp": now + 540, "iss": self.app_id}).encode()
            data = encoded(b'{"alg":"RS256","typ":"JWT"}') + b"." + encoded(claims)
            signature = self.key.sign(data, padding.PKCS1v15(), hashes.SHA256())
            jwt = (data + b"." + encoded(signature)).decode("ascii")
            try:
                result = self._request(
                    f"/app/installations/{self.installation_id}/access_tokens", jwt,
                    {"repositories": [REPOSITORY.split("/")[1]], "permissions": {"issues": "write"}},
                )
                expiry = datetime.fromisoformat(result["expires_at"].replace("Z", "+00:00")).timestamp()
                token = result["token"]
                if not isinstance(token, str) or not re.fullmatch(r"[!-~]{1,4096}", token) or expiry <= now + 60:
                    raise ValueError()
            except GitHubRequestError as error:
                # The request never reached issue creation.
                raise ReportError(503, "GITHUB_UNAVAILABLE", max(60, error.retry_after)) from None
            except (KeyError, TypeError, ValueError, AttributeError):
                raise ReportError(503, "GITHUB_UNAVAILABLE", 60) from None
            self.token, self.token_expiry = token, expiry
            return token

    def create(self, issue):
        token = self._installation_token()
        try:
            result = self._request(f"/repos/{REPOSITORY}/issues", token, issue)
        except GitHubRequestError as error:
            if error.status == 401:
                with self.token_lock:
                    if self.token == token:
                        self.token_expiry = 0
            if error.status in (401, 403, 404, 410, 429):
                raise ReportError(503, "GITHUB_UNAVAILABLE", max(60, error.retry_after)) from None
            if error.status == 422:
                raise ReportError(422, "GITHUB_REJECTED") from None
            raise
        number = result.get("number") if isinstance(result, dict) else None
        if type(number) is not int or not 0 < number <= 2_147_483_647:
            raise GitHubRequestError()
        return number

    def append(self, number, issue, owner_id):
        token = self._installation_token()
        try:
            target = self._request(f"/repos/{REPOSITORY}/issues/{number}", token)
        except GitHubRequestError as error:
            # No comment dispatch was attempted; this read may safely be retried.
            raise ReportError(503, "GITHUB_UNAVAILABLE", max(60, error.retry_after)) from None
        if not isinstance(target, dict) or target.get("number") != number or "pull_request" in target:
            raise GitHubRequestError()
        author, body = target.get("user"), target.get("body")
        if not isinstance(author, dict) or author.get("login") != self.bot_login or not isinstance(body, str) or not body.rstrip().endswith("\n" + marker(owner_id)):
            raise GitHubRequestError()
        if target.get("state") == "closed":
            raise GroupTargetUnavailable()
        if target.get("state") != "open":
            raise GitHubRequestError()
        comment_body = "### Reported title\n\n    " + issue["title"] + "\n\n" + issue["body"]
        try:
            result = self._request(f"/repos/{REPOSITORY}/issues/{number}/comments", token, {"body": comment_body})
        except GitHubRequestError as error:
            if error.status in (401, 403, 404, 410, 429):
                raise ReportError(503, "GITHUB_UNAVAILABLE", max(60, error.retry_after)) from None
            if error.status == 422:
                raise ReportError(422, "GITHUB_REJECTED") from None
            raise
        if not isinstance(result, dict) or not self._comment_matches(result, number, comment_body):
            raise GitHubRequestError()
        return number

    def _comment_matches(self, comment, number, body=None, report_id=None):
        user = comment.get("user")
        content = comment.get("body")
        return (isinstance(user, dict) and user.get("login") == self.bot_login
                and comment.get("issue_url") == f"https://api.github.com/repos/{REPOSITORY}/issues/{number}"
                and isinstance(content, str)
                and (content == body if body is not None else content.rstrip().endswith("\n" + marker(report_id))))

    def find_comment(self, report_id, created, number):
        token = self._installation_token()
        since = datetime.fromtimestamp(created - 300, timezone.utc).isoformat()
        for page in range(1, 4):
            query = urllib.parse.urlencode({"since": since, "per_page": 100, "page": page})
            comments = self._request(f"/repos/{REPOSITORY}/issues/{number}/comments?{query}", token)
            if not isinstance(comments, list):
                raise GitHubRequestError()
            if any(isinstance(comment, dict) and self._comment_matches(comment, number, report_id=report_id) for comment in comments):
                return number
            if len(comments) < 100:
                break
        return None

    def find(self, report_id, created):
        since = datetime.fromtimestamp(created - 300, timezone.utc).isoformat()
        token = self._installation_token()
        for page in range(1, 4):
            query = urllib.parse.urlencode({"state": "all", "sort": "created", "direction": "desc", "since": since, "per_page": 100, "page": page})
            results = self._request(f"/repos/{REPOSITORY}/issues?{query}", token)
            if not isinstance(results, list):
                raise GitHubRequestError()
            for issue in results:
                if not isinstance(issue, dict) or "pull_request" in issue:
                    continue
                user = issue.get("user")
                if not isinstance(user, dict) or user.get("login") != self.bot_login:
                    continue
                number, body = issue.get("number"), issue.get("body")
                if type(number) is int and 0 < number <= 2_147_483_647 and isinstance(body, str) and body.rstrip().endswith("\n" + marker(report_id)):
                    return number
            if len(results) < 100:
                break
        return None


class IssueReporter:
    def __init__(self, path, publisher, clock=time.time):
        self.path, self.publisher, self.clock = path, publisher, clock
        path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
        with self._db() as db:
            db.execute("CREATE TABLE IF NOT EXISTS reports (id TEXT PRIMARY KEY, digest TEXT, phase TEXT, created INTEGER, retry_at INTEGER, number INTEGER)")
            db.execute("CREATE TABLE IF NOT EXISTS report_admission (client TEXT, created INTEGER)")
            db.execute("CREATE TABLE IF NOT EXISTS github_cooldown (id INTEGER PRIMARY KEY, retry_at INTEGER)")
            db.execute("CREATE TABLE IF NOT EXISTS report_groups (group_key TEXT PRIMARY KEY, owner_id TEXT NOT NULL, number INTEGER)")
            db.execute("CREATE TABLE IF NOT EXISTS report_group_targets (id TEXT PRIMARY KEY, owner_id TEXT NOT NULL, number INTEGER NOT NULL)")
        path.chmod(0o600)

    @contextmanager
    def _db(self):
        with closing(sqlite3.connect(self.path, timeout=5)) as db, db:
            yield db

    def submit(self, values, client):
        report_id, issue = issue_from_report(values)
        digest = hashlib.sha256(json.dumps(issue, sort_keys=True).encode()).hexdigest()
        now = int(self.clock())
        group_key = report_group_key(values) if callable(getattr(self.publisher, "append", None)) and callable(getattr(self.publisher, "find_comment", None)) else None
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT digest, phase, created, retry_at, number FROM reports WHERE id = ?", (report_id,)).fetchone()
            if row is None:
                db.execute("DELETE FROM report_admission WHERE created <= ?", (now - ADMISSION_WINDOW,))
                count, caller = db.execute("SELECT COUNT(*), COUNT(CASE WHEN client = ? THEN 1 END) FROM report_admission", (client,)).fetchone()
                if count >= 30 or caller >= 4:
                    raise ReportError(429, "RATE_LIMITED", ADMISSION_WINDOW)
                db.execute("INSERT INTO report_admission VALUES (?, ?)", (client, now))
                db.execute("INSERT INTO reports VALUES (?, ?, 'ready', ?, 0, NULL)", (report_id, digest, now))
                row = (digest, "ready", now, 0, None)
            original, phase, created, retry_at, number = row
            if original != digest:
                raise ReportError(409, "REPORT_ID_CONFLICT")
            if phase == "done":
                return number
            if phase == "rejected":
                raise ReportError(422, "GITHUB_REJECTED")
            upstream = db.execute("SELECT retry_at FROM github_cooldown WHERE id = 1").fetchone()
            wait = max(retry_at, upstream[0] if upstream else 0) - now
            if wait > 0:
                raise ReportError(503, "RETRY_LATER", wait)
            target = db.execute("SELECT owner_id, number FROM report_group_targets WHERE id = ?", (report_id,)).fetchone()
            if phase == "ready" and target is None and group_key:
                group = db.execute("SELECT owner_id, number FROM report_groups WHERE group_key = ?", (group_key,)).fetchone()
                if group is None:
                    db.execute("INSERT INTO report_groups VALUES (?, ?, NULL)", (group_key, report_id))
                elif group[0] != report_id:
                    if group[1] is None:
                        # Another report owns the first create. Do not race it.
                        raise ReportError(503, "RETRY_LATER", RETRY_LEASE)
                    target = group
                    db.execute("INSERT INTO report_group_targets VALUES (?, ?, ?)", (report_id, *target))
            # Commit the dispatch lease before making a network call. Expired or
            # ambiguous leases can only reconcile the original write.
            lease = now + RETRY_LEASE
            db.execute("UPDATE reports SET phase = 'dispatching', retry_at = ? WHERE id = ?", (lease, report_id))

        try:
            if target is not None:
                number = (self.publisher.append(target[1], issue, target[0]) if phase == "ready"
                          else self.publisher.find_comment(report_id, created, target[1]))
            else:
                number = self.publisher.create(issue) if phase == "ready" else self.publisher.find(report_id, created)
        except GroupTargetUnavailable:
            # The GET established that the old issue is closed before a comment was
            # sent. Rotate the group without reusing an uncertain write.
            with self._db() as db:
                changed = db.execute("UPDATE reports SET phase = 'ready', retry_at = 0 WHERE id = ? AND phase = 'dispatching' AND retry_at = ?",
                                     (report_id, lease)).rowcount
                if changed:
                    db.execute("DELETE FROM report_group_targets WHERE id = ?", (report_id,))
                    db.execute("DELETE FROM report_groups WHERE owner_id = ? AND number = ?", target)
            raise ReportError(503, "RETRY_LATER", 1) from None
        except ReportError as error:
            retry = int(self.clock()) + error.retry_after
            with self._db() as db:
                next_phase = phase if error.status != 422 else "rejected"
                db.execute("UPDATE reports SET phase = ?, retry_at = ? WHERE id = ? AND phase = 'dispatching' AND retry_at = ?",
                           (next_phase, retry, report_id, lease))
                if error.status == 422:
                    db.execute("DELETE FROM report_groups WHERE owner_id = ? AND number IS NULL", (report_id,))
                if error.retry_after:
                    self._cooldown(db, retry)
            raise
        except GitHubRequestError as error:
            if error.retry_after:
                with self._db() as db:
                    self._cooldown(db, int(self.clock()) + error.retry_after)
            raise ReportError(503, "AWAITING_GITHUB_RECEIPT", max(RETRY_LEASE, error.retry_after)) from None

        if number is None:
            raise ReportError(503, "AWAITING_GITHUB_RECEIPT", RETRY_LEASE)
        with self._db() as db:
            db.execute("UPDATE reports SET phase = 'done', number = ?, retry_at = 0 WHERE id = ? AND phase != 'done'", (number, report_id))
            db.execute("UPDATE report_groups SET number = ? WHERE owner_id = ? AND number IS NULL", (number, report_id))
        return number

    @staticmethod
    def _cooldown(db, retry_at):
        db.execute("INSERT INTO github_cooldown VALUES (1, ?) ON CONFLICT(id) DO UPDATE SET retry_at = MAX(retry_at, excluded.retry_at)", (retry_at,))
