# Task trace in the engineering workspace

The workspace now shows the most recent GitHub response, planning attempt and other inference attempt in sequence order. The existing paged trace retains the event history. Android checks the job ID and original request ID against a SHA-256 digest of their UTF-8 values separated by a line feed. This digest correlates two records. The authenticated account and workspace binding remain responsible for access.

The display labels unconfirmed requests, unresolved model attempts and evicted events. It shows generated correlation IDs so the user can match an event to the Gateway trace. It excludes source text, private result bodies, prompts and URLs. A trace cannot grant permission to run a command or satisfy an acceptance criterion.

Only a current workspace with matching Gateway, principal, repository, branch, source, revision and request can display this information. Older servers can omit it. Historical observations and malformed event lists do not produce a live trace.

The HTTP fixture tests use a real Gateway store and authenticated workspace routes with synthetic provider events. The Kotlin tests use a fixed request digest and exercise stale, malformed and replayed events. These checks do not establish device rendering or a live provider run.
