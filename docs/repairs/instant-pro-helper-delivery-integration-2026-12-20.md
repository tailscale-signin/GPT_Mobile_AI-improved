# Instant–Pro helper and delivery integration

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; PR #2651; branch
`feature/windows-native-benchmark-kit`. Implementation begins at
`4742f8577974a0333beefe67b081aa897138d588`, against main
`6435462ac6f306d63b720205a9f2aafc33de1e4d`.

## Confirmed integration gaps

The source manifest was added to the provider's upstream coroutine context.
Invocation accounting wrapped that provider and captured its dispatch context
before collecting the upstream flow, so the outer accounting owner could not see
the manifest. Direct serializer comparisons did not qualify this owner handoff.

Private helper conversation messages retained the full app-search packet appended
to the current user message. The review instruction also contained a bounded
selection from the same packet. This duplicated evidence and prevented the
existing redundant-history filter from recognizing the unmodified current task.

## Implemented repair

`InvocationLedger.wrap` now accepts the immutable manifest as an explicit
per-session argument. The existing diagnostics and private-conversation gates
still decide whether the dispatch owner retains it. The raw provider flow no
longer carries a misleading upstream manifest context. Serializer observations
remain separate from observed HTTP body transmission.

Preparation maintains a parallel helper conversation. Ordinary reference context
is appended to both views; the app-owned search packet is appended only to the
writer view. The helper projection replaces only current messages with an exact
chat/message identity from this explicit input. It retains the history already
selected by the writer and does not restore omitted turns or parse user-written
markers.

Planning receives one bounded selection through the existing research-packet
selector, labelled when partial. Review and correction retain their existing
selected packet inside the role instruction. Role-specific admission and actual
dispatch call the same message projection. Selected effective revisions are
wrapped as untrusted JSON in fresh messages; transport artifacts are excluded and
local-only privacy restrictions remain explicit. Model stages, deadlines and the
selected provider remain unchanged.

## Qualification

The workflow fixture passed **233 JUnit tests** against unchanged source bytes,
including four added helper regressions and an added source-exact repository
projection regression. It exercises single-copy evidence, the same admitted and
sent role view, bounded planning context, retained historical constraints, user
text that resembles an evidence marker, selected revisions and privacy taint.

The search/delivery fixture passed **158 JUnit tests** against unchanged whole-file
and declaration source identities, including three new pipeline cases and the
separate source-completeness distinctions. The existing search host compiles
the exact repository manifest argument, invocation context-construction block,
serializer capture block, delivery receipt method and terminal receipt insertion.
Its HTTP observations, database storage and remaining accounting behavior are
explicit boundary ports. Two canonical `InvocationLedgerTest` methods exercise
the complete wrapper/serializer path and persisted DAO receipt, plus disabled
diagnostics and private-dispatch suppression; these require the application's
canonical test dependencies and are not claimed as locally executed.

No Android compile, live-provider result or measured end-user latency is claimed.

## Remaining independent boundaries

The source manifest qualifies current prepared-record identity and final
serialized-record observation. It does not qualify a renderer-level mapping from
an answer's `[S#]` marker to the current turn's URL: `AnswerSourcePresentation`
hides citation markers, and `collectChatSources` builds its picker from URLs and
tool events without this manifest. That IP17 integration remains a separate
follow-up. The AP hospital/BBC home contradiction fixture in IP16 is also outside
this change.

Acquisition and serialization receipts explicitly do not establish factual
verification. A source record omitted or changed on a subsequent request remains
incomplete for that request; HTTP body transmission does not upgrade it to a
verified claim.
