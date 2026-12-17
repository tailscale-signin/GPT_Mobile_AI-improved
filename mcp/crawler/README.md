# Crawler companion — optional acquisition service

This optional Linux Python companion has an Android catalog entry and signed-grant bridge. The built-in Crawlers plugin works independently of this service. Browser egress and device end-to-end acceptance remain unqualified; installing Crawl4AI does not make `browserReady` true.

## Local development

Use Python 3.11 or later in a dedicated environment. Install `.[browser,alternate]` for the pinned Python engines; `.[documents]` is separate. Browser binaries and document models belong on the server, never in the APK. Source acquisition and deterministic extraction do not invoke an LLM. The optional signed intelligence policy can send bounded source passages to the explicitly configured Gateway profile.

Run `gptmobile-crawler --data-dir /private/crawler --grant-key-file /private/crawler-grant.key`. The grant file must contain at least 32 random bytes and have owner-only permissions. The trusted gateway supplies signed grant metadata; the model cannot supply grants in tool arguments. Do not place that key in model context, logs, or portable backups.

The stdio facade discovers `fetch`, `start`, `status`, `results`, `cancel`, `pause`, and `resume`. The Android alias `crawler_companion` selects the signed-grant adapter and provides names such as `crawler_companion__fetch`. `crawler://health` reports installed versions and extraction readiness separately. Authenticated stateless Streamable HTTP is available at `/mcp`; Android sends authenticated grants in transport metadata after current profile and connection checks.

## HTTP deployment

Add `--http-host 127.0.0.1 --http-port 8120 --http-token-file /private/crawler-http.token` to the same command for a loopback listener behind a TLS reverse proxy. The token file must be owner-readable only and contain at least 32 non-whitespace ASCII characters. Keep the HTTP bearer token separate from the grant-signing key. For a LAN/Tailscale bind, supply `--tls-cert` and `--tls-key`; a non-loopback plaintext listener is rejected.

Send authenticated JSON-RPC POST requests to `/mcp`. Initialization, discovery and health use the same facade as stdio. Tool calls still require signed `gptmobile/crawlerGrant` metadata from the trusted host; bearer authentication alone does not authorize source acquisition. Cancellation notifications carry that same metadata and are scoped to the principal, root and grant. No browser Origin is accepted unless explicitly configured with `--allowed-origin`. GET/SSE is unsupported and returns 405; notifications return 202. The service does not log request headers, credentials, source URLs or source text.

## Implemented boundaries

- One coordinator owns the frontier. Four background and two interactive job controllers share eight acquisition workers and eight HTTP permits. Separate shared inference workers are capped at two. Two permits per domain and the one-second dispatch interval remain in force. Creating more jobs does not multiply either resource pool.
- Every robots fetch, redirect and page request goes through DNS validation, a pinned connection and durable parent-grant accounting. Domains must be explicitly in scope. Cancellation closes sockets and fences publication.
- Grants are shared across jobs; creating another job cannot multiply their allowances. Unconfirmed attempts survive restart as uncertain. Startup never silently repeats them.
- Text HTML uses Trafilatura 2.3.1. Scrapling 0.5 is a captured-byte fallback. Text PDFs use the installed `pdftotext`. Add `--enable-ocr` to opt into local Tesseract English OCR for textless PDFs (at most three pages, always partial). Install `pdftoppm`, `tesseract` and licensed local `eng` traineddata separately; no language models are downloaded at runtime. Browser capability remains explicitly unavailable.
- SQLite schema 4 stores content and artifacts once per access scope, per-response byte reservations and durable intelligence checkpoints. Parallel body reads reserve their shared byte allowance before receiving bytes. Resumed jobs reference committed objects; creating new jobs under the same research root cannot replenish its page allowance. Deleting a parent preserves objects still referenced by its child.
- Default content allowances are 512 MiB per service and 128 MiB per principal. These cover retained text and artifact payloads, not SQLite/index overhead. A full quota stops publication without erasing acquisition receipts.
- Unpinned terminal jobs expire after seven days; temporary jobs expire after one hour. Snapshot cursors expire after one day. Expiry runs when accepting new work. Explicit archive pins prevent routine expiry; temporary evidence requires an explicitly authorized copy instead of a pin. The Android managed crawler copies validated companion fetch chunks into its shared evidence store; users can then copy committed pages into Research. It does not pin remote source records or pretend a paginated excerpt is a full document.
- Upgrades check integrity and create a verified SQLite backup before migrating existing schema 1/2/3 databases. Rollback cannot open a newer schema. Cooldowns persist across process restart.
- Result pagination is snapshot-stable and counts the full JSON-RPC envelope, including compatibility text. Too-small output budgets produce an error with a retained job reference rather than empty success.

## Optional Crawl4AI Markdown extraction

Install the existing pinned `.[browser]` extra and explicitly start the service
with `--enable-crawl4ai-markdown` to add Crawl4AI's captured-HTML Markdown
converter as the final local parser after Trafilatura and Scrapling. The
converter receives only the bytes already acquired by the metered HTTP
transport. Parser failures and empty output may select the next available
pinned parser; cancellation and resource-limit errors do not.
No browser is launched, no remote crawling service is called and generated
link citations are disabled. Python-level network/process audit guards are
defense in depth, not a substitute for a qualified OS egress sandbox.
Health reports configured and installed status separately; the optional
real-worker regression test requires the pinned package. Neither a package
installation nor this flag qualifies browser acquisition: `browserReady`
remains false.

## Explicit historical replay

An explicitly supplied Wayback replay URL on `web.archive.org` is handled
through the existing metered HTTP reader, not a separate unmetered archive
client. The resolved replay must identify a valid 14-digit capture timestamp
and the same original source URL. Metadata distinguishes the requested and
resolved replay URLs, original source, replay timestamp, and actual retrieval
time. The timestamp is derived from the resolved URL rather than an independent
archive attestation. Historical evidence does not verify the current live page.

Archive indexes and ambiguous replay URLs are not published as dated source
evidence. Automatic live-to-archive fallback, CDX discovery, live link traversal
from a replay, and automatic archive freshness reuse are disabled. Existing
scope, DNS, redirect, robots, access and grant checks still apply. No live
Wayback acceptance is implied by the fixture regression tests.

## Captured structured data and discovery

The same metered HTTP pipeline supports UTF-8 JSON, CSV, TSV, Markdown and XML.
JSON and delimited tables are syntax-checked in the bounded local extraction
worker; their values, units and schema are not independently verified.
XML is parsed locally with DTD and entity declarations prohibited. RSS, Atom
and sitemap indexes yield at most 1,000 candidate links per captured artifact.
Only deep crawls admit these links to the frontier, under the original host,
depth, page, robots, DNS and shared physical-request constraints. Indexes do
not grant new destinations or authority to fetch linked content.

Discovery indexes remain available with their captured text and artifact hash,
but the separate `discoveryNewDocuments` progress counter does not count
toward the readable-article source goal. Android imports discovery-only
indexes conservatively as partial evidence. A truncated structured artifact
cannot be passed off as validated complete data. No browser backend is enabled
by these formats.

## Managed destination-policy contract

`fetch` declares `GPTMobileCrawlerPolicy/1` in the standard `$comment` annotation of its URL schema. This bounded declaration survives MCP schema projection and describes public DNS enforcement, same-scope redirects, complete RFC 9309 robots checks, the `GPTMobileCrawler/1.0` identity, and source cooldowns. Each acquired document carries an `acquisitionPolicy` receipt bound to its requested URL, final URL, accepted hosts, and every checked content redirect. The Android adapter rejects an absent or mismatched receipt and any final URL outside the accepted crawl scope. This is assurance from the selected provider; the phone does not claim to observe the provider's sockets.

Robots policies support complete UTF-8 responses up to 1 MiB, independently of article or model-output limits. Incomplete, oversized, or invalid UTF-8 policies fail closed. Matching normalizes unreserved percent octets and UTF-8 while preserving reserved separators; specific product groups merge, longest matching rules win, and Allow wins equal-length ties. The companion rechecks policy on every content redirect and retains physical metadata/redirect requests and downloaded bytes in the signed grant's accounting.

Managed Android crawling tries the native reader first for every page. A selected older companion or another remote reader without this declaration is rejected before receiving a managed target URL. Upgrade the companion to use the qualified fallback. Explicit direct Jina reads remain separately labeled as having unverified remote policy and require a final URL in the requested source scope.

## Validation

`python -m unittest discover -s tests -v` exercises the actual SQLite store, coordinator, facade, extraction boundary and metered fake transport. Tests include real loopback HTTP initialization, authentication, origin/protocol rejection, bounded requests, signed fetches and cross-principal cancellation. Tests include an actual scanned-PDF OCR fixture when local tools/data are present. Browser rendering and real phone-to-server/device acceptance remain unqualified. Distribution still requires hash-locked dependencies, upstream notices, a qualified browser build and separately licensed model manifests.

## Android setup

Install **Crawler Companion** from the marketplace using the server's reachable
HTTPS `/mcp` address and separate HTTP bearer token. Keep its
`crawler_companion` alias. In **Plugins & Tools → Crawlers**, save the private
grant key as 64–128 hexadecimal characters. This is the byte content of the
server's grant-key file encoded as hex, not its pathname or HTTP token. Enable
the connection and only the required operations for the selected profile.
Select its approved read-only `fetch` operation as a multi-crawler reader.

Grants expire 24 hours after the accepted turn and share a bounded request and
64 MiB transfer allowance across jobs. A new permission revision cannot silently
resume old authority. Create new authorized work after expiry; do not reuse or
weaken the old grant. The Android native crawler can resume paused jobs from its
saved-jobs panel. Companion jobs expose their own start/status/results/cancel
operations, as well as pause/resume of the original job, and retain their existing reconciliation restrictions.

## Dedicated Crawler Intelligence

Add `--gateway-url http://127.0.0.1:8090` (or the explicitly selected Gateway origin) to configure the inference adapter. If that listener requires a credential, use an owner-private `--gateway-token-file`; this is the same authorized Gateway identity used by the parent research request. The companion does not infer an endpoint from webpage text or model arguments.

The trusted signer can add an `intelligence` object to `WorkGrant`. Its defaults are Adaptive, eight acquisition workers, two inference slots, a 100-page ceiling, a $0.50 shared cloud inference ceiling, caching, exact-passage verification and early stopping. Saved narrower limits reduce these values. `profileUid` and `model` name the accepted saved profile; empty identifiers or `deterministicOnly=true` explicitly select deterministic processing. `expectedRouteKind` prevents a selected cloud profile from silently running a same-named local model. No default or disconnected route authorizes a cloud fallback.

Signed policy is not accepted as a model-facing tool argument. Signatures recursively canonicalize nested objects, while grants without the extension retain the original signed payload. The original research question, scope and policy remain bound when a paused or terminal job resumes.

Each captured document is committed before semantic processing. A lost Gateway response retains its original operation identifier; recovery calls the read-only reconciliation endpoint. It does not submit the source again. A pause fences publication and cancels active transport. Reopening committed work does not fetch completed pages again. Unconfirmed acquisition or paid inference remains visible until its original outcome is reconciled.

`status.intelligence` reports observed page/claim, cache, processing and cloud-accounting counters. `results.intelligenceEvidence` carries compact source-linked claims when the complete output envelope can fit them; `intelligenceEvidenceOmitted=true` explicitly reports an omitted packet. Raw source chunks retain their original hashes and offset units. Exact quotation matching validates provenance. `MODEL_COMPARISON` findings compare retained sources and can identify possible semantic conflicts, without establishing source independence or factual truth.

The Gateway uses the same existing local model scheduler and memory admission as chat, with crawler work in its background lane. It does not load additional model instances. Host-registered paid profiles require explicit client permission and current reviewed prices; operation reservations and uncertain charges share one durable allowance for the authenticated principal and research root. See [Gateway crawler protocol](../../gateway/CRAWLER_INTELLIGENCE.md).
