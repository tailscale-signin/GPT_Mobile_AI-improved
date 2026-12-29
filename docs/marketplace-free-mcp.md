# Free public MCP services

On 26 December 2026, 16 of 35 remote endpoints passed the selection criteria for inclusion. The 16 providers returned 103 tool definitions in total. These are optional connections in the Android marketplace. The app ships setup information, without downloading server code or bundling third-party datasets.

## What was checked

- Compared provider documentation with existing presets, then checked the exact public HTTPS endpoint without credentials, conversation data or location. No redirects were followed.
- Sent MCP `server/discover` with the 2026-07-28 request metadata. For services returning a matching JSON-RPC method-not-found response, used the standard `initialize` and `notifications/initialized` handshake. Checked that `tools/list` returned named tools with input schemas. The table gives the observed protocol and tool count. One initial ClockCrest request timed out. Two subsequent checks returned its catalogue.
- Decoded the successful public catalogues using the project's Kotlin MCP SDK. Checked the header annotations, catalogue limits and names with the app's validator and tool mapper. The advertised tools and quotas can change.
- Tested one public, read-only operation per provider using a separate HTTPS client. All 16 returned useful data. Five timed out on the first attempt and succeeded on retry (Meteostat, What the Scope Shows, Colorbox, Colors.to and i6eal). These samples cover 16 of the 103 operations. They do not establish long-term availability or on-device performance.
- Chose services with useful public reads or calculations, documented HTTP setup and no required subscription, key or account. A user still needs to choose a connection and grant its tools. Requests reach the named provider. Existing network, privacy and tool policies remain applicable. Model usage can still cost money.

## Android client verification

On 26 December 2026, all 16 sample calls in the table also returned data through the app’s Kotlin MCP client in a Robolectric host test. The test used each listed HTTPS endpoint, no credentials and a fresh catalogue before calling the advertised operation. It exercised both modern discovery and legacy initialization. The client rechecked the live declaration before dispatch. The test called the connection client directly with public inputs. Profile permissions were tested separately.

All 103 captured input schemas and 46 published output schemas passed Android and Gateway validation. The generated model names were unique, including shared names such as `find_stations`. Eight operations originally failed local schema checks. The validators now recognize the four exact patterns used for time zones, timestamps, agency names and icon colours. Previously cached failures are checked again. The live tests cover the 16 listed operations.

A manual connection check now allows up to 15 seconds for remote discovery. Background discovery retains the five-second limit. A slow or unavailable provider can still time out. Refresh a connection to retry discovery. Profile grants are independent of connection testing. Artnap and AGIPicks are specialist catalogues and remain separate from the general Web Search switch.

## Included services

| Provider documentation | Observed protocol | Tools | Operation tested | Scope and limitations |
| --- | --- | ---: | --- | --- |
| [Artnap](https://artnap.com/developers) | 2025-06-18 | 5 | `list_museums` | Museum art and licence records. Free files are size-limited. Check the holding museum’s record. |
| [OnlyFonts](https://onlyfonts.ai/docs/mcp) | 2026-07-28 | 4 | `search_fonts` | Typeface, icon and CSS lookups. Check each licence. Following stylesheet URLs contacts a CDN. |
| [Colorbox](https://colorbox.io/docs/mcp) | 2026-07-28 | 3 | `check_contrast` | Palette and text contrast checks. The per-IP budget includes protocol requests. Review links disclose palette values. |
| [Colors.to](https://colors.to/developers) | 2025-03-26 | 8 | `inspect_color` | CSS token audits, Tailwind scales, colour conversion and contrast. Send only public design values. |
| [SynonymX](https://www.synonymx.com/mcp-guide) | 2026-07-28 | 5 | `list_languages` | Definitions, reverse dictionary and word translations. Language coverage varies. |
| [World Holidays](https://holiday.omikuji.dev/en/ai/) | 2025-11-25 | 5 | `list_holidays` | Regional holiday and working-day calendars. Employer closures can differ. |
| [ClockCrest](https://clockcrest.com/developers/mcp/) | 2026-07-28 | 16 | `get_current_time` | Time zones, calendar conversion and daylight. Its weather tool sends rounded coordinates to MET Norway and requests credit for that data. |
| [Meteostat](https://meteostat.net/docs/mcp) | 2026-07-28 | 6 | `list_parameters` | Historical weather and climate normals. Credit Meteostat and the original data providers. |
| [Eddy3D Climate](https://dev.docs.eddy3d.com/mcp/) | 2025-06-18 | 4 | `find_stations` | Architectural weather files, design temperatures, station classifications and chart links. |
| [What the Scope Shows](https://whatthescopeshows.com/tools/mcp-server/) | 2025-11-25 | 9 | `list_targets` | Stargazing, optics and telescope viewing estimates. |
| [Life of Research](https://lifeofresearch.com/developers) | 2026-07-28 | 5 | `list_subjects` | Searches this repository only. Cite the DOI or permanent record and check attachment licences separately. |
| [i6eal AI Data](https://interoperable-europe.ec.europa.eu/collection/ai-tools/news/i6eal-open-ai-data-catalogue-mcp-server) | 2025-06-18 | 10 | `list_datasets` | Independent index of German and European public-sector AI datasets. Check coverage and source dates. |
| [US Federal Digest](https://www.fapd.info/agents.html) | 2026-07-28 | 8 | `list_digests` | Independent daily summaries and source lists. Credit FAPD under CC BY 4.0 for reused summaries and consult the original records. |
| [AGIPicks](https://agipicks.com/mcp/) | 2026-07-28 | 5 | `search_tools` | AI software comparisons. Free lookups include products with paid plans. Check the price date and vendor. |
| [OpenAI Docs](https://developers.openai.com/learn/docs-mcp) | 2026-07-28 | 5 | `list_openai_docs` | Public developer documentation and API specifications. Keep credentials and private code out of requests. |
| [AWS Knowledge](https://awslabs.github.io/mcp/servers/aws-knowledge-mcp-server) | 2025-03-26 | 5 | `aws___list_regions` | Cloud documentation and regional availability. Independent of Amazon shopping access. AWS site terms and rate limits apply. |

## Deferred after endpoint checks

These findings apply to this client and test window. An endpoint can work with another client that starts directly with a legacy handshake.

| Finding | Services |
| --- | --- |
| Discovery returned HTTP 400 with a JSON-RPC error and no matching request ID. The client rejects this response before its legacy fallback. | [SVG Repo](https://www.svgrepo.com/mcp/), [French open data](https://github.com/datagouv/datagouv-mcp), [Wikidata](https://www.wikidata.org/wiki/Wikidata:MCP), [NASA Earthdata](https://nasa.github.io/earthdata-mcp/consumers/earthdata-mcp-server-user-guide/), [Astro Docs](https://docs.astro.build/en/guides/build-with-ai/), [statcan2](https://statcan2.ca/mcp), [Dictionary of Applied Machine Learning](https://dictionaryofml.org/mcp.html), [FolkWeather](https://folkweather.com/), [HomeGadgets Canada](https://www.homegadgets.ca/mcp), [Toronto and GTA Transit](https://protogrid.dev/servers/ca.sitesy/transit), [VitalityNode](https://vitalitynode.com/mcp/) |
| Discovery returned an HTTP 400 error outside the expected JSON-RPC envelope. | [Carve 3D](https://www.getcarve.app/developers/models/mcp), [World Bank Data360](https://worldbank.github.io/data360-mcp/) |
| The host returned HTTP 403 or 503 during discovery. | [Maryland Community Compass](https://compass.mgo.benefits.maryland.gov/model-context-protocol/), [BanksRates](https://banks-rates.com/en/mcp/), [Lex](https://lex.lab.i.ai.gov.uk/) |
| Discovery or listing timed out. | [101 Icons](https://101icons.com/docs/mcp), [Kerr](https://errolkerr.com/developers) |
| Discovery worked but the provider shares a daily free pool across callers and directs exhausted requests to a paid service. | [ModelMarket Weather](https://modelmarket.dev/tools/mcp) |

Additional options screened out before network checks include [OpenAlex](https://help.openalex.org/access/connector/) and [FreeDict](https://github.com/freedict-com/freedict-api) for sign-in, [Google Developer Knowledge](https://developers.google.com/knowledge/mcp-sdk) and [Data Commons](https://docs.datacommons.org/mcp/run_tools.html) for key requirements, and [Mint](https://mint.gg/guides/connect-mint-to-cline) for authenticated generation with paid credits.

## Maintaining these presets

The definitions live in `data/catalog/FreeMcpPresets.kt`. `FreeMcpPresetsTest` checks the discovery metadata, aliases, category filters, public setup, duplicates and absence of implicit web-engine grants without contacting providers. To recheck a live service, connect with authentication set to None and use **Test connection**. Review the returned tools before granting access. Reclassify or remove an entry if requirements change. Never add a token to a preset URL.
