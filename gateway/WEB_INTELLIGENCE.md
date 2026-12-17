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

Search uses only explicitly approved names in GATEWAY_EXCLUSIVE_READ_TOOLS.
Search results are snippets and require a separate read for full evidence.
Set GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE=1 on the Gateway to expose the
Gateway-owned tools to exclusive conversations. The setting and exact tool
schemas are bound into the existing exclusive execution contract. Changing
the setting invalidates the prior contract. No Android execution fallback occurs.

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

Use web_research with a jobId to resume a checkpoint within its original
deadline and budgets. web_job_status accepts action cancel. An interrupted
physical attempt remains charged and is reported as unknown. A running job
is owned by the Gateway process.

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
configuration. Without an isolated launcher, browser rendering is unavailable.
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

Run `python3 -m unittest discover -s tests -p test_web_intelligence.py` from
the gateway directory. The controlled cases cover fixture variations,
including owner isolation, recovery, citation matching and resource limits.
They do not establish live website performance, live provider quality,
browser sandbox qualification or Android device behavior.

Crawl4AI, Crawlee and Firecrawl require separate deployment and qualification.
A standalone SearXNG adapter is not included. Brave and other
search providers can be used through explicitly approved Gateway MCP tools. Existing configured MCP search
and Android reader connections remain subject to their current permissions.
