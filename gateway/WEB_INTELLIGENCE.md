# Web Intelligence

The Android Web Intelligence service retains the existing Crawlers plugin identity
and profile permissions. Its canonical operations delegate to the existing scoped
crawler, with web_search supplied by the existing search service. Evidence ranges
on Android use UTF-16 offsets. Gateway ranges use Python Unicode code-point offsets.
An exact quote match establishes source provenance only.

## Gateway

Authenticated chat and tools authority is required for
`/gateway/web-intelligence/capabilities` and
`/gateway/web-intelligence/execute` (also available under `/v1`).
The execute body contains `schemaVersion: 1`, `operation` and operation
arguments. Operations are web_search, web_read, web_crawl, web_extract,
web_research, web_verify, web_evidence and web_job_status.

Automatic Gateway use is on by default for eligible connections. It does
not grant permissions to a nearby phone. Use the authenticated connection
and check for `managedCrawlV1` in Web Intelligence capabilities before
starting a managed crawl. Respect the app's saved opt-out and the PC's
`GATEWAY_AUTOMATIC=0` override. The host may control web tools separately
with `GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE`. Exclusive tool schemas are
bound to the accepted job. A changed binding requires fresh admission.

A supplied link can be read without configuring a search provider. Search
requires an authorized search source. Search snippets guide discovery and
never count as full documents. Public queries can reach configured search
engines. Crawler model calls and paid readers require separate authorization.

Public HTTP acquisition requires HTTPS, checks every redirect and pins public
DNS addresses. Robots, access restrictions, response size, deadlines and
physical request limits are enforced. The optional pdftotext executable is
used for bounded PDF extraction. Evidence and job checkpoints use the existing
Gateway authenticated encryption key and are bound to the principal.

Fallback selection scores admitted renderers using observed reliability, quality,
latency, cost and resource estimates. Domain circuits and observations are scoped
to the principal. Public responses with an explicit max-age can be reused for up
to five minutes in the same owner scope, after destination and robots checks.
Exact and near-duplicate content is annotated while retaining each source identity.
The GitHub Status intelligence panel summarizes retained web tool calls.

## Start or recover a managed job

Submit one `web_research` request with either a query or public HTTPS
seeds. Supplying seeds skips search, even when a query is also present.
Keep the operation and root IDs stable on retries. The server binds
both IDs to the authenticated owner and original request. New content or
options under a previously accepted ID return `OPERATION_CONFLICT`.

```json
{
  "schemaVersion": 1,
  "operation": "web_research",
  "operationId": "example-001",
  "rootRunId": "example-001",
  "seeds": ["https://example.org/"],
  "options": {
    "background": true,
    "level": "high",
    "maxDepth": 0,
    "maxSources": 1
  }
}
```

A background submission must have a root or operation ID. It returns a
job receipt. To reconcile a lost response, resend the identical request or
look up the root ID without dispatching another crawl.

```json
{
  "schemaVersion": 1,
  "operation": "web_job_status",
  "rootRunId": "example-001",
  "action": "results",
  "cursor": 0
}
```

Use `jobId` or `rootRunId` with `status`, `pause`, `resume`, `cancel` or
`results`. Pause takes effect between batches. Follow `nextCursor` until
absent to read up to four documents per page. A running job can outlive
a disconnected phone. A Gateway restart requires resuming the checkpoint
within its original deadline. Unconfirmed I/O remains charged and is
reported as unknown. A cancellation never restores budget or restarts work.

| Mode | level | Sources | Pages | Requests | Depth | Seconds |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Instant | instant | 2 | 4 | 12 | 0 | 15 |
| Fast | medium | 5 | 10 | 35 | 1 | 40 |
| Balanced | high | 10 | 20 | 85 | 1 | 90 |
| Deep | extra_high | 20 | 50 | 220 | 2 | 300 |
| PRO | pro | 40 | 100 | 500 | 3 | 900 |
| Ultra | ultra | 60 | 100 | 500 | 4 | 900 |

Use the literal boolean `web_ultra_v1` from the verified host before
selecting Ultra. Exclusive chat reports it under `features`, and managed
web capabilities report it at the top level. Older hosts use PRO before
the initial submission. Reconnect to existing jobs by ID.

Ultra puts the highest ranked eligible page from each host first. It
retains the original discovery ranks and stops early when distinct hosts
cover the search target. Both PRO and Ultra try up to six approved search
providers. Ultra processes up to eight distinct hosts in one batch. Other
levels use up to four. `maxWorkers` can narrow this limit. For an older
host that cannot enforce a lower worker ceiling, Android narrows the page
count to keep the requested limit. Each host still has its own pacing
and the same request, byte and paid-service limits apply.

Select a level to apply these ceilings. Older seed-only callers without a
level keep their original page and time defaults. Explicit options can
narrow the limits with `maxSources`, `maxPages`, `maxPhysicalRequests`,
`maxDepth`, `timeSeconds` and `maxBytes`. The body limit is 2 MiB per
document and at most 128 MiB of metered downloads per job. Retries,
robots requests and redirects share the root allowance. Public web
requests are spaced at least one second apart per host with no more
than two simultaneous requests to that host.

Count `uniqueSources` after examining `duplicateOf` and `nearDuplicateOf`.
The source receipts retain provider attribution, backend, cache use,
completion, identity and content hash. Only an actual worker result
carries its image identity. Read the evidence text by `evidenceId`.
`web_evidence` and `web_verify` accept code-point ranges and return
the matching `startUtf16` and `endUtf16` offsets for Android.

## Local worker profiles

The Gateway can route a captured HTML or PDF body to a prepared,
network-isolated Docker worker. The PC operator must approve preparation.
The core, browser and document profiles can be installed separately.
If a worker is missing or unavailable, supported native reads remain
available. The offline browser can process supplied HTML only. It cannot
load missing external scripts, and its results are partial. Do not rely
on container uptime as proof of execution.

## Optional rendering

Crawl4AI and Crawlee rendering are available for script shells when the Gateway operator
sets WEB_INTELLIGENCE_ISOLATED_LAUNCHER to an absolute executable path.
The executable must launch the supplied Python interpreter and worker inside
an OS-enforced sandbox with external networking disabled, restricted filesystem
access and resource limits. Crawlee uses a loopback-only server inside that
sandbox. Install the selected SDKs and browsers using the operator's reviewed
dependency process. Set `WEB_INTELLIGENCE_RENDERER_BACKENDS` to a
comma-separated list of `crawl4ai_offline` and `crawlee_offline` to
enable installed renderers. Set `WEB_INTELLIGENCE_PYTHON` to the absolute
interpreter path of the reviewed renderer environment if it differs from the
Gateway interpreter. The optional Windows installer
`install_web_intelligence.ps1` accepts a hash-locked requirements file and
creates a new environment. Chromium download requires the explicit
`-InstallChromium` switch. The installer does not configure OS isolation. The worker
receives already retrieved HTML and cannot load external scripts in this
configuration. This alternative rendering path requires the isolated launcher.
The application does not install or enable paid services automatically.

A Firecrawl-compatible endpoint can be configured through
`WEB_INTELLIGENCE_FIRECRAWL_CONFIG` as private JSON with `endpoint`,
`tokenEnvironment`, `maxCostMicrousd` and
`egressPolicy: "public-robots-redirects-v1"`. The operator must verify the
provider enforces public DNS, redirects and robots for every subrequest and
that the configured per-call ceiling is valid. The credential is read from
the named environment variable. A request must explicitly opt into
`allowRemote` and `allowPaid` and supply `maxCostMicrousd` in its options.
Reservations persist across restart, including uncertain outcomes.
Hosted provider subrequests are outside the Gateway's physical request count.

## Qualification

Run `python3 -m unittest discover -s tests -p 'test_web_*.py'` from
the gateway directory. The controlled cases cover fixture variations,
including owner isolation, recovery, citation matching and resource limits.
They do not establish live website performance, live provider quality,
browser sandbox qualification or Android device behavior.

The Docker worker profiles, external readers and search providers require
separate qualification. Existing configured MCP search and Android reader
connections remain subject to their current permissions.

## Managed reader setup and lifecycle

Use the Windows AI center to prepare each optional Docker reader once. See
[crawler worker settings](crawler_worker/NOTICE.md) for the pinned dependencies,
commands and isolation requirements. An unprepared or unhealthy reader leaves
the built-in reader available. A URL never triggers an image download.

Use WEB_INTELLIGENCE_SEARXNG with a loopback base such as
`http://127.0.0.1:8787` for a local JSON-enabled search service. The Gateway
only searches through configured providers. The `searchConfigured` flag
checks local configuration and current authorized MCP schemas without starting
discovery or sending a query. Refresh the tool catalog after enabling an MCP
provider or when its cached schema expires. A search provider must accept the
query without additional required input, unless its admitted schema supplies defaults.
The flag does not measure availability or result quality. The Gateway checks
each binding again before use. Without an eligible engine, exclusive chats
can still read supplied HTTPS links and resume existing jobs.

Optional offline services require explicit operator configuration. Only use
these services in an isolated environment without outbound access, proxies or
credentials. WEB_INTELLIGENCE_LOCAL_ADAPTERS accepts a JSON object such as
`{"egress":"isolated-local-only-v1","jina":8081,"firecrawl":3002,"scrapegraph":8766}`.
Omit unused keys. Jina Reader receives inert HTML by POST and self-hosted
Firecrawl receives an HTML file at /v2/parse. No fetch-by-URL fallback is made.
For local field extraction, follow the isolated Ollama setup described in
[v14/web_local_adapters.py](v14/web_local_adapters.py). A field must have a
matching passage. The separate hosted reader remains opt-in and metered.

New managed records expire seven days after creation. Set options.temporary
to true for one-hour records without the capture cache. Expired records are
unavailable on read, and subsequent writes remove them in bounded batches.
An opaque operation marker remains for seven more days to prevent a stale
retry from initiating new network requests. Saving to the Android Research
library creates a separate copy under the user's control.

### Web filters, budgets and measurements

The authenticated Gateway advertises the boolean `features.web_filters_v1`. Both the
Gateway and web intelligence responses list supported combinations in the top-level
`web_filter_routes_v1` array. Each entry describes one compatible combination of SafeSearch,
language, region and optional per-call cost ceiling. Discovery reads the current approved
catalog without running a search. Refresh a stale catalog before retrying a filtered
search. Strict searches require a compatible provider. A missing SafeSearch control
only supports the existing default behavior. SearXNG accepts SafeSearch and language
but does not expose an independent region field through this adapter.

Managed requests use `options.webFilters`. Exclusive text requests carry the same
object in `exclusive_execution.webFilters`. Search results are filtered by publication
date in the selected time zone and by domain before acquisition. Date-free results
are allowed unless `includeUndated` is false. The host needs time zone data for
non-UTC zones. Links-only mode disables discovery and following links and blocks
redirects outside the supplied list. Reviewed query text replaces provider search
terms. The selected Gateway still processes the original chat for the answer.

To enable capped search, set `WEB_INTELLIGENCE_SEARCH_LIMITS` to a JSON object
mapping approved engine names to verified upper bounds in millionths of a US dollar
per call, for example `{"local.searxng":0,"approved_web_search":1200}`. Use zero
only for an independently verified free route. A cap excludes unknown prices. The
Gateway reserves these amounts before dispatch, including failed attempts, and
counts authorized reader charges against the same web cap. This does not authorize
paid readers. Reservations are upper bounds and exclude model and helper charges.
Downloaded bytes measure metered reader traffic, excluding provider RPC traffic.

Terminal managed status includes a per-level `benchmark`. Time runs from job
admission and includes any pauses. The first useful time records the earliest
successful page acquired, or null when no page was retrieved. Duplicate rate is the
share of captured pages marked exact or near duplicates. Repeated status polls
preserve the same measurements. No additional search or crawl is launched.

## Photo search on the PC

Use the existing local SearXNG service or start the included Compose service
on a PC with Docker. Run these commands from the Gateway directory in PowerShell.
The secret belongs to the local SearXNG instance. No search API key is needed.

```powershell
$env:SEARXNG_SECRET = python -c "import secrets; print(secrets.token_hex(32))"
docker compose -f photo_search/compose.yaml up -d
$env:WEB_INTELLIGENCE_SEARXNG = "http://127.0.0.1:8787"
(Invoke-RestMethod "$env:WEB_INTELLIGENCE_SEARXNG/config").engines |
    Where-Object { $_.enabled -and $_.safesearch -and $_.categories -contains "images" } |
    Select-Object name
```

Start the Gateway from that same session. If it runs as a service, set
`WEB_INTELLIGENCE_SEARXNG` in its own environment and restart it. Leave
automatic mode and Web Intelligence enabled. The Compose service binds to
loopback only. It runs separately from the offline crawler workers and needs
outbound Internet access. Compose uses the upstream latest image by default.
Set `SEARXNG_VERSION` to a tested tag to keep that version across reinstalls.
Use `docker compose -f photo_search/compose.yaml down` to stop the service.
Keep the generated secret in the session when running Compose commands.

The included settings enable JSON output, Brave Images, Google Images, Bing
Images, DuckDuckGo Images, Google CSE Images and Qwant Images. They also keep
ordinary web search available. For a custom instance, enable JSON and each
wanted engine in its settings. The verified Web Intelligence capabilities
response lists `photoSearchEngines` and sets `photoSearchV1` only when the
local registry reports an eligible engine. That check sends no subject to
a search provider and cannot guarantee a particular engine will return photos.

A foreground application action can submit a `photo_search` operation to
the signed Web Intelligence execute route with the installation and principal
headers, schema version 1, a UUID operation ID, one listed engine and a short
public query. Android includes `maxPreviews` to limit downloads to the number
of slots needed for the subject. A single-photo request asks for one preview.
The Gateway sends that subject only to the selected engine via
SearXNG with strict SafeSearch requested. Providers can see the query and IP.
The Gateway accepts previews only from known HTTPS thumbnail hosts, never
downloads the original from the publisher and discards this operation's results
after sending the response. Provider blocks or unsupported thumbnail formats
can leave a search empty. The code does not infer any rights to reuse photos.
