"""Automatic, cumulative Gateway reasoning policy for owned execution."""
from contextvars import ContextVar
from dataclasses import dataclass
from threading import Lock


@dataclass(frozen=True)
class ReasoningPolicy:
    ceiling: int
    effort: str
    stages: int
    reviewers: int


POLICIES = {
    'instant': ReasoningPolicy(0, 'none', 1, 0),
    'fast': ReasoningPolicy(4_000, 'low', 2, 0),
    'medium': ReasoningPolicy(16_000, 'medium', 3, 1),
    'high': ReasoningPolicy(32_000, 'high', 4, 1),
    'extra_high': ReasoningPolicy(64_000, 'high', 6, 2),
    'pro': ReasoningPolicy(256_000, 'xhigh', 12, 2),
    'ultra': ReasoningPolicy(1_000_000, 'xhigh', 24, 2),
}


# Set only inside an authorized worker. A caller cannot raise the allowance
# by setting a request field, and a sibling or subsequent writer never inherits it.
research_reader = ContextVar('gateway_research_reader', default=False)
READER_OUTPUT = 2048
READER_REASONING = 2048


class ReasoningLimitError(RuntimeError):
    pass


class ReasoningLedger:
    """Reserve before dispatch. Unknown usage consumes the reservation in full.

    A context window is an independent backend constraint. The conservative
    reservation also covers backends that omit reasoning-token usage.
    """
    def __init__(self, level, records=()):
        self.policy = POLICIES[level]
        self.lock = Lock()
        self.spent = 0
        self.pending = {}
        for row in records:
            reserved = row.get('reasoning_reserved_tokens', 0)
            actual = row.get('reasoning_tokens')
            self.spent += actual if type(actual) is int and 0 <= actual <= reserved else reserved

    def reader_capacity(self, output):
        """Protect a full draft, review, correction and recheck even without usage counters."""
        answer = output if type(output) is int and output > 0 else 2048
        essential = 4 * (answer + max(256, self.policy.ceiling // self.policy.stages))
        return max(0, self.remaining - essential) // (READER_OUTPUT + READER_REASONING)

    def prepare(self, payload, context):
        """Allocate one stage without exceeding the observed context allocation."""
        if not self.policy.ceiling:
            return
        answer = payload.get('max_tokens')
        answer = answer if type(answer) is int and answer > 0 else 2048
        with self.lock:
            remaining = max(0, self.policy.ceiling - self.spent)
        # The context guard subsequently accounts for the actual input.
        stage = min(remaining, max(256, self.policy.ceiling // self.policy.stages))
        if research_reader.get():
            stage = min(stage, READER_REASONING)
            answer = min(answer, READER_OUTPUT)
        if type(context) is int and context > 0:
            stage = min(stage, max(1, context // 3 - answer))
        payload['max_tokens'] = answer + stage

    def reserve(self, invocation, payload):
        with self.lock:
            remaining = max(0, self.policy.ceiling - self.spent)
            cap = payload.get('max_tokens')
            cap = cap if type(cap) is int and cap > 0 else 2048
            if self.policy.ceiling == 0:
                # Instant owns the policy even if a profile requested thinking.
                # Effective support remains unverified until the backend responds.
                payload.pop('reasoning_budget_tokens', None)
                payload.pop('thinking_budget_tokens', None)
                payload.pop('reasoning_budget_message', None)
                payload['reasoning_effort'] = 'none'
                template = dict(payload.get('chat_template_kwargs') or {})
                template['enable_thinking'] = False
                if 'thinking' in template:
                    template['thinking'] = False
                payload['chat_template_kwargs'] = template
                return 0
            if remaining <= 0:
                raise ReasoningLimitError('The reasoning allowance was exhausted.')
            # No backend may generate more than this reservation. If its native
            # reasoning counter is absent, the entire output is charged.
            if research_reader.get():
                cap = min(cap, READER_OUTPUT + READER_REASONING)
            reserved = min(cap, remaining)
            payload['max_tokens'] = reserved
            for key in ('reasoning_budget_tokens', 'thinking_budget_tokens'):
                if key in payload and type(payload[key]) is int and payload[key] > 0:
                    payload[key] = min(payload[key], max(1, reserved - 1))
            self.spent += reserved
            self.pending[invocation] = reserved
            return reserved

    def settle(self, invocation, actual):
        with self.lock:
            reserved = self.pending.pop(invocation, None)
            if reserved is not None and type(actual) is int and actual > reserved:
                self.spent += actual - reserved
                raise ReasoningLimitError('The backend exceeded its reserved reasoning allowance.')
            if reserved is not None and type(actual) is int and 0 <= actual <= reserved:
                self.spent -= reserved - actual

    @property
    def remaining(self):
        with self.lock:
            return max(0, self.policy.ceiling - self.spent)


def needs_review(messages):
    """Only request optional review for visibly multi-part or analytical tasks."""
    import re
    user = next((m.get('content', '') for m in reversed(messages)
                 if isinstance(m, dict) and m.get('role') == 'user'), '')
    if not isinstance(user, str):
        return False
    return len(user) > 1200 or bool(re.search(
        r'\b(audit|prove|verify|investigate|debug|design|implement|compare|contradictions|tradeoffs)\b',
        user, re.IGNORECASE))


def run_text(runtime, payload, contract, persist, authorized, cancel, hard_cancel, progress,
             checkpoint=None, save_checkpoint=None):
    """Tool-free Gateway work with optional, bounded independent review."""
    from v14.exclusive_contract import text_round_settings
    from v14.exclusive_tools import specialist_synthesis, verify_answer
    from v14.text_delivery import current_delivery

    def allowed():
        if not authorized() or any(e is not None and e.is_set() for e in (cancel, hard_cancel)):
            raise InterruptedError()

    allowed()
    request = dict(payload, tool_choice='none')
    request.pop('tools', None)
    policy = POLICIES[contract['level']]
    review = bool(policy.reviewers and needs_review(request.get('messages', [])))
    # Drafts that will be reviewed must never reach the visible stream.
    if checkpoint is not None and review:
        status, result = 200, checkpoint
    else:
        token = current_delivery.set(None) if review else None
        try:
            status, result = runtime.v12_delegate_model_round(
                request, text_round_settings(request), progress, cancel, hard_cancel)
        finally:
            if token is not None:
                current_delivery.reset(token)
    if status != 200 or not review:
        return status, result
    allowed()
    if save_checkpoint is not None and checkpoint is None:
        save_checkpoint(result)
    if contract['level'] == 'ultra':
        # Specialist output must not be published as the user's answer.
        token = current_delivery.set(None)
        try:
            result = specialist_synthesis(runtime, request, request['messages'], result, contract,
                                          persist, authorized, cancel, hard_cancel, progress)
        finally:
            current_delivery.reset(token)
    return verify_answer(runtime, request, request['messages'], result, contract, persist,
                         authorized, cancel, hard_cancel, progress)
