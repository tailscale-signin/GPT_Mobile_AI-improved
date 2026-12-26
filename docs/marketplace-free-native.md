# Free Android catalogue plugins

Reviewed 26 December 2026 for Nexus AI PR #4296.

## What a user can do

Install a plugin from **Free · no key**, enable it, then use an AI profile that allows the service and remote tools. Each lookup sends either the search terms or a supplied coordinate pair to one named service. The plugin returns selected metadata and links to the original records. It never downloads the assets behind those links. These ten public searches require no API key, provider account or Gateway. Provider limits, internet usage and the chosen AI model's charges still apply.

| Plugin | Example lookup | Access and reuse |
| --- | --- | --- |
| [Poly Haven](https://polyhaven.com/our-api) | Find mossy rock models and textures | Powered by Poly Haven. Its [ranked search](https://github.com/Poly-Haven/Public-API/blob/master/swagger.yml) covers public CC0 assets. The adapter identifies Nexus AI, credits Poly Haven and excludes early access. Matches can be approximate. |
| [ambientCG](https://docs.ambientcg.com/api/v3/assets/) | Find paving stones for an environment | The app requests public titles, types and short descriptions. [Asset licence](https://docs.ambientcg.com/license/) is CC0. No Patreon token or premium files are used. |
| [Cleveland Museum of Art](https://openaccess-api.clevelandart.org/api/docs) | Find Japanese landscape prints | Requests CC0 works and checks the returned rights flag. The [museum's open access policy](https://www.clevelandart.org/open-access-api) distinguishes collection data from rights to individual images. |
| [NASA Image Library](https://images.nasa.gov/docs/images.nasa.gov_api_docs.pdf) | Find photos of the Apollo 11 mission | Returns image identifiers, titles, dates and credits when available. [NASA's media guidelines](https://www.nasa.gov/nasa-brand-center/images-and-media/) cover credit, trademarks and third-party material. |
| [English Wikisource](https://www.mediawiki.org/wiki/API:Search) | Find historical texts on water | Returns titles, word counts and page links only. Follow the [licensing guidance](https://en.wikisource.org/wiki/Wikisource:Copyright_policy) for each source work. |
| [Wikidata](https://www.wikidata.org/wiki/Wikidata:Data_access) | Distinguish similarly named places by Q identifier | The Action API returns English item labels and descriptions from CC0 structured data. The request includes a [descriptive user agent with a project URL](https://www.mediawiki.org/wiki/Wikimedia_APIs/Rate_limits). |
| [Canada Open Government](https://open.canada.ca/en/access-our-application-programming-interface-api) | Find datasets on public transit | Uses the read-only CKAN catalogue. Contains information licensed under the [Open Government Licence – Canada](https://open.canada.ca/en/open-government-licence-canada/). Check each linked record for its publisher, licence and attribution requirements. |
| [GBIF Biodiversity](https://techdocs.gbif.org/en/openapi/v1/registry-principal-methods) | Find bird checklists for Ontario | Searches dataset metadata. Follow the linked dataset's licence and citation. The [GBIF guidelines](https://techdocs.gbif.org/en/openapi/) recommend project identification and respect for dynamic rate limits. |
| [Research Organization Registry](https://ror.readme.io/docs/api-query) | Find a university's ROR identifier | [CC0 data](https://ror.org/about) with [fixed 20-record pages](https://ror.readme.io/docs/api-paging). Nexus caps the records it returns, with seven seconds between requests to stay inside the [lower unidentified rate](https://ror.readme.io/docs/client-id) on one installation. |
| [USGS Earthquakes](https://earthquake.usgs.gov/fdsnws/event/1/) | Find recent events within 200 km of coordinates I provide | Most recent earthquakes in the default 30-day catalogue window. Sends the coordinates to USGS. No background polling, current-location lookup, alerts or safety advice. |

## Other candidates considered

| Candidate | Decision |
| --- | --- |
| [Library of Congress](https://www.loc.gov/apis/json-and-yaml/) | A sample search of the books collection returned HTTP 403 from the test environment. Deferred pending a successful live check. |
| [Open Library](https://openlibrary.org/developers/api) | Its guidance prioritizes human-centred lookups, caching and registration with contact information. Defer until there is an appropriate contact and a dedicated, low-volume book lookup flow. |
| [Art Institute of Chicago](https://api.artic.edu/docs/) | Anonymous requests are possible. The museum requests an application contact email in a dedicated header. No contact was supplied for this integration. |
| [The Metropolitan Museum of Art](https://metmuseum.github.io/) | Search returns lists of object IDs. Displaying reliable titles would require extra requests or a local index. |
| [Europeana](https://www.europeana.eu/en/how-to-register-for-and-manage-an-api-key) and [Smithsonian](https://www.si.edu/openaccess/devtools) | Both have registration paths for API keys. Consider a separate account-based integration. |
| [GBIF Species v1](https://techdocs.gbif.org/en/openapi/) | Deprecated in favour of the Taxon API. The implemented GBIF search uses the dataset registry. |
| Crossref, DataCite, arXiv, Europe PMC, OpenAlex and PubMed | Already present in the Android academic research client. Retain the existing source controls and avoid duplicate dispatch paths. |

## Verification and boundaries

`PublicCatalogAdapter` defines the static origins, request parameters, response projections and record links. `GitHubMarketplaceCatalog` and `NativeMarketplaceCatalog` use the same entries for registration and tool discovery. Android verifies the existing package manifest and pinned assets. Adapters are compiled into the app. Installation creates a disabled record. Enabling, profile permissions and chat controls remain separate.

Each call has a fixed HTTPS origin, no redirects, one GET and a 2,000,000-byte response cap. The registry applies the user's daily limit and tracks provider cooldowns. The result contains at most ten records, respecting a smaller configured limit. Unexpected response shapes and completely unreadable pages produce a tool error. If any selected records are omitted, the result marks the omission. A provider's empty array is a valid empty result. USGS also documents HTTP 204 for no events.

`PublicCatalogAdapterTest` checks every request and a representative response per service, including malformed IDs, extra arguments, rights, ranking and result limits. `NativeMarketplaceTest` checks opt-in, dispatch, revocation, persisted limits and attribution. `GitHubMarketplaceCatalogTest` and `AgentToolResolverTest` exercise catalogue identity and tool selection. On 26 December 2026, a separate host check built sample requests with the app's Kotlin request builder, fetched the public JSON over HTTPS and passed each response through the app's result parser. Each of the ten providers returned two usable records with source links at a limit of two. The tests used “stone” for Poly Haven and ambientCG, “landscape” for Cleveland, “moon” for NASA, “water” for Wikisource and Canada, “Canada” for Wikidata, “bird” for GBIF, “Toronto” for ROR and a public coordinate pair near San Francisco for USGS. This check does not establish ongoing availability, shared-IP limits or on-device behaviour.

A second host test installed each entry in an isolated registry, checked its disabled default, enabled it and executed the lookup through `NativeMarketplaceTool` and `NativeMarketplaceClient` with real HTTPS requests. Each returned two source links. After disabling each entry, a repeat attempt was rejected locally. Separate tests use simulated provider data to verify profile and chat access, live revocation, request quotas and removal. The host tests did not use a physical phone.
