# Conversation search and bounded history

## User behavior

Home search includes saved titles, current replies, earlier revisions, archived text,
Combined documents and original contributions, and attachment names/extracted text.
The All, Archived, Starred replies and Attachments filters retain at most forty results
per page. Results include a bounded snippet and source label. Opening a result selects
its message, stable historical revision when applicable, contributor tab, and document
block. Current and historical answers share a content/manifest identity bound to their origin
run. A newer saved revision does not shift an older hit to a different answer: a current
hit can follow its answer into history. Same-timestamp imported revisions remain distinct.
Ambiguous or missing identities show a visible changed-result notice instead of silently
opening another answer; ordinary message navigation has no search selection override.
Starred replies have forty-item pages with short previews; the full reply is loaded
only when opened. The attachment library traverses thirty owner messages per page and
removes extracted document text from the retained list model.

An empty All request keeps the ordinary Home list. Empty filtered requests use bounded
pages and canonical archived/favorite/attachment ownership metadata before body backfill.
Historical outcome searches apply the selected conversation scope while retaining their
recorded outcome message anchor. Favorite cursors belong to the query, selected group and
group members; changing any of those resets the page and rejects delayed navigation from
the previous selection.

Existing installations build the index in the background while Home is alive. Search
shows remaining/failed items and offers Retry. Titles are immediately searchable;
body results appear as their messages finish indexing. Leaving Home can cancel work;
the durable pending state resumes at the next Home entry. Historical `outcome:` queries
retain their existing evidence interpretation and use bounded displayed pages.

The transcript initially retains forty turns, grows to 120, then moves an overlapping
120-turn window in either direction. Returning to latest resets it to forty. History
buttons retain the visible message/offset when that message lies in the overlap.
Small bounded response-tab metadata survives eviction without retaining reply text.
The latest window also scopes late replies to their actual parent turn. Cursor boundaries
use the minimum retained user ID, independently of imported/backdated display timestamps.

## Ownership and storage

`ConversationHistoryRepository` owns read-only history, navigation and legacy search
compatibility. `ConversationSearchRepository` owns indexing/readback, while
`ConversationSearchController` owns query cancellation, filters, paging and retry.
`ConversationTranscriptController` owns bounded navigation and rejects stale readbacks
after a page or conversation changes. These responsibilities no longer sit inside the
provider/generation repository or the Home/Chat screen state orchestration.

`ConversationSearchDatabase` installs a versioned, rebuildable auxiliary FTS4 index
inside the existing encrypted chat database. It does not create another unencrypted
database. Message/source edits assign a new random revision identity and delete old
chunks transactionally. Message/chat deletion and conversion to a temporary chat clear
both state and FTS entries in the owner transaction. Temporary chats are never queued.
Schema v2 replaces the earlier timestamp-only anchor format and maintains a singleton
pending/failed counter row with state insert/update/delete triggers. Counts follow owner
transactions and rollbacks; progress reads do not scan every message. Index-batch readback
is sampled before page SQL, while canonical message/chat/privacy invalidations stay
immediate. The v1 upgrade initializes counters once and requeues existing search entries.
An index writer checks the owner identity before every small insert batch and publishes
the revision only after all source reads succeed. Partial, canceled, missing, corrupted
or stale blocks cannot qualify for search. Reindexing current active generation is
deferred until its saved run is no longer actively producing output.

Archive bodies stream into overlapping chunks of at most 4096 UTF-16 characters. Readers
close on cancellation; canonical answer hashing uses bounded UTF-8 buffers and selection
resolution runs on the history dispatcher.
Combined payloads are read in four-block pages, checked against their committed owner
and payload digest, and inserted in batches of eight search chunks. Terms can span
blocks of one logical source; terms from unrelated revisions/contributors cannot be
assembled into a misleading hit. Search uses keyset pagination and never decodes an
entire archive collection on each keystroke. An individual message's Room revision or
attachment JSON still follows its existing converter; backfill is not a replacement
for that serialization format.

`ConversationTimelineProjection` overlays only live messages with matching chat/run/
fence identity. Persisted rows are grouped when stored data changes, rather than on each
token. The root transcript collects structural/terminal changes, and visible turn items
collect their own live replies. Existing voice and generation consumers still receive
the full live grouped transcript.

## Validation boundaries

Regression coverage exercises title/content union, literal query safety, partial and
stale revision exclusion, deletion and temporary privacy, filters, equal-timestamp
cursors, bounded favorite previews, archive Unicode/integrity, source/document anchors,
bounded document reads, query cancellation/retry, transcript window limits and stale
readbacks, and live-row ownership/structural identity. The existing Room transcript test
also checks that late replies outside the selected tail do not inflate that window.

Host tests execute the production SQL against SQLite and the production Kotlin owners
with explicit platform ports. They establish those behaviors, not Android Room code
generation, SQLCipher execution, Compose rendering, frame time or handset heap results.
The normal Android CI and device performance workloads remain the qualification path.
