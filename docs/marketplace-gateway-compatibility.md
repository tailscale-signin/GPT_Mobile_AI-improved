# Marketplace compatibility with Gateway

The Android Marketplace and the Gateway plugin panel overlap on **26 read-only public connections**. The PC panel also offers **109 offline utilities**. Use the inventory below to choose where to install a tool and which permissions to grant. A catalogue entry describes a supported configuration. Provider availability, quotas, account access and installed components still matter.

## Install from Android on a PC

Open **Marketplace → Gateway**. With one eligible private Gateway profile the app shows that PC immediately. If you have more than one, choose the destination. Privacy mode pauses access.

* **Tools** lets you search the PC catalog and tap **Install** on a utility or pack. Gateway enables its bundled code and saves the selection on the PC. Open an installed utility, supply input and choose **Run on PC** to see the result on your phone. Installation does not run the example or give a chat profile permission to call the tool.
* **3D Studio** starts the Windows setup for one model or the full set, including required ComfyUI nodes and a GPU check. **Images** offers the PC's model downloads, including FLUX. Enable the corresponding Studio feature first. Model licenses, gated downloads and hardware requirements still apply.
* **Web & PDF** downloads and tests workers with Docker Desktop on a PC where you have writable owner access. Owner access also makes the reviewed public connections available in **Tools**.

After a lost response, refresh the listing to check the PC before issuing another command. Reopening a section checks status without replaying an install or a tool run.

## Public connections on Android and Gateway

| Capability | Public API adapters (10) | Public MCP connections (16) |
| --- | --- | --- |
| Creative assets and design | Poly Haven, ambientCG, Cleveland Museum of Art, NASA Image Library | Artnap, OnlyFonts, Colorbox, Colors.to |
| Reference and research | Wikisource, Wikidata, Research Organization Registry | SynonymX, What the Scope Shows, Life of Research, i6eal AI Data |
| Public data and environment | Canada Open Government, GBIF Biodiversity, USGS Earthquakes | World Holidays, ClockCrest, Meteostat, Eddy3D Climate, US Federal Digest |
| Technology and documentation | — | AGIPicks, OpenAI Docs, AWS Knowledge |

**Install on Android.** Choose **Install & enable** for a public API adapter or **Install only** to keep it off. For public MCP, save the default connection, then choose the tools each profile may use.

**Automatic setup.** A verified automatic Gateway profile with a saved, writable owner connection can reconcile installs, enablement and removals with a compatible PC. Reconnection checks current state before applying changes. Privacy mode pauses sync. Only the original public Marketplace MCP presets with their exact default HTTPS endpoints and no authentication qualify. Custom servers and credentials stay out of sync. The same owner can update its managed entries. Manually enabling or disabling an entry on the PC releases it from phone management.

**Access.** On a compatible Gateway, **Install & enable** activates a new public connection and makes it available to authorized owners in the Gateway Marketplace. **Install only** and older PC builds keep the connection off. The first eligible automatic owner with the matching phone connection and profile permission can link it. Removing the linked phone installation also removes that managed connection from the PC. Existing manually disabled and manually managed connections stay independent. Explicit removal from Gateway Marketplace blocks automatic reinstallation across phone reconnects and PC restarts. Choose **Install & enable** there to restore automatic linking. Installation alone grants no chat access. Profile settings, tool grants and applicable result and usage limits still apply. Gateway restricts MCP operations to reviewed reads. A bound request needs the original Gateway and does not silently switch to a phone request.

**During a chat.** A Gateway conversation sends a list of approved operation names and limits. A detached job keeps that selection. Changes to individual profile grants or result limits apply to the next turn. Cancel an active job to stop it immediately. Disabling the plugin on the PC, removing its installation or revoking the owner blocks further calls from that job. Phone and PC keep separate daily counters. The PC resets its counters at midnight UTC.

**Testing.** In the owner panel, enable the connection and use **Run on PC** with `{"action":"list"}` to list operations offline. For Poly Haven, `{"name":"assets","arguments":{"query":"rock"}}` sends a public search from the PC. Only enter information suitable for the provider, including any coordinates. Sync does not queue searches. See [API sources and terms](marketplace-free-native.md) and [MCP provider notes](marketplace-free-mcp.md).

## PC tools and add-ons

The [offline utilities](../gateway/desktop/plugin_catalog.py) process supplied input on the PC. Fifteen packs cover the 14 categories plus a Quick start selection that overlaps them. Installing a pack enables new utilities and preserves disabled ones. The owner runner accepts up to 16 KiB of input and 64 KiB of output.

| PC capability | Categories and utility counts |
| --- | --- |
| Editing and conversion | Writing 11, Markdown 6, Text encoding 5, Web & links 8 |
| Creative calculations | Game art 9, Rendering 8, Video & audio 9, Colour 7 |
| Data and development | JSON 6, Tables 9, Developer 7, Local AI 5 |
| Calculations | Numbers 11, Dates & time 8 |

Web & links transforms text locally. Local AI provides estimates. Neither group starts a network service.

The PC owner manages [crawler and document workers](../gateway/desktop/marketplace.py) separately, including Scrapy, Trafilatura, Scrapling, Readability, Crawl4AI, Crawlee/Playwright, pdftotext, docling-parse and Tesseract. External Gateway MCP servers need their own configuration, credentials where required, discovery and policy approval.

**Network access.** Gateway listens on loopback by default. On a trusted private network, the Windows Open Network mode also allows direct access to bundled offline utilities. It keeps those selections separately for each PC and client IP address. An address can change or be shared, so clients using the same address share that selection. Reopen the Gateway tab after a network change. Gateway stores only utility IDs and enabled flags in the installation record. PC-wide plugin changes, public connections and Docker workers still require writable owner access. See [Gateway setup](../gateway/README.md).

## Android features and permissions

| Capability | Setup and execution |
| --- | --- |
| Smartwatch Health Connect | Off by default. The watch must sync records to Android. Grant the relevant Health Connect record permissions, profile access and separate AI sharing consent. |
| Amazon | Off by default. Enable profile access for public product search and local price history. Optional SerpApi access and shopping MCP connections have separate setup. AWS Knowledge searches documentation. |
| Web Search & URL Reader, Device Location, Airbnb, Local Memory | Android controls page reading and optional crawlers, location permission, in-app public listings and memory capture/recall. These settings stay on the phone. |
| Other app controls | Voice Chat, Ultra model delegation, Deep Research, News, GitHub, shared files, calculator and date/time use their own feature or tool controls. |

The six Android companions are **Local AI Engine** for inference, **Voice Engine** for speech packs, **Maps Engine** for map display, **Offline Memory** for embeddings, **Image Studio** for rendering and **Document Studio** for extraction. Delivery depends on the build. Separate APKs require a compatible signed installation on Android. Microphone and location permissions stay on the phone. PC inference, ComfyUI image generation, model downloads and document workers have independent setup. Large packages stay on the PC and require an explicit install in the Gateway tools or model settings.

## Other Android Marketplace entries

The 12 Android adapters, 42 hosted presets and 35 custom endpoint presets below have no automatic paired installation. An Android connection may still contact a third party or a computer you operate. Check provider billing, retention rules, scopes and tool permissions before enabling it.

| Setup | Providers and capabilities |
| --- | --- |
| Android adapters | Universal Marketplace builds shopping links. REFUGE Restrooms and Toronto Open Data make public requests. OpenStreetMap uses configured Nominatim and Overpass endpoints. Ticketmaster, TomTom, Yelp, Eventbrite, ArcGIS, OpenRouteService, Google Places and Foursquare require credentials. |
| Hosted search, shopping and maps | Airbnb OpenBnB, Google Maps Grounding, SerpApi Amazon, Bright Data Amazon, Mapbox (OAuth), Geoapify (API key), Exa, Context7, Tavily, Firecrawl, Jina, Bright Data |
| Hosted development and data | GitHub MCP (all toolsets or read-only), Sentry, Vercel, Cloudflare Browser Rendering, Docs, Radar and API, Hugging Face Hub, Microsoft Learn, Neon, Supabase, Stripe, Stack Overflow, Semgrep, DeepWiki, Netlify, Prisma |
| Hosted productivity and memory | Linear, Atlassian Rovo, Mem0, Supermemory, Mnemoverse, Airtable, Slack, Asana, Todoist, Google Drive, Google Sheets, Excalidraw |
| Supply a search or research endpoint | Deep Research Academic MCP Gateway, Free Search, GitMCP, private SearXNG, YouTube Transcripts, Unified News, self-hosted OpenBnB, Jan Nafta Amazon, Brave Search, Crawler Companion |
| Supply a memory or AI endpoint | Graphiti Memory, Pearls, Houtini LM, LM Studio Bridge, ComfyUI MCP, MARM Memory, TrueMemory, ClawMem, uteke, Sibyl Memory, Agentset, Smart Connections, Code Memory |
| Supply a data or system endpoint | DBHub, DBX, MCP SQLite, MCP Alchemy, Tabularis, Filesystem MCP, MCP Workspace Server, Terminal Guardian, FlyEnv, Unreal MCP, Arcade MCP Framework, DecisionNode |

For a private bridge, start the service on its host and configure its Streamable HTTP endpoint and required authentication on Android. The academic bridge, Unified News and Crawler Companion each require separate setup and access. Built-in news feeds also work without the Unified News bridge. A local stdio process needs an HTTP bridge. Documentation-only guides do not install a runtime.
