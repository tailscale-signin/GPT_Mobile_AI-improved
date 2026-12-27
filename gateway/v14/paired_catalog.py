"""Read-only Gateway counterparts to Android's PublicCatalogAdapter.

The paired dispatcher owns authorization and the HTTPS transport. Each tool
uses a fixed public origin and projects metadata without following result links.
"""
from dataclasses import dataclass
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
import json
import math
import re
import threading
import time
from urllib.parse import quote, urlencode, urlsplit


_MAX_RESULTS = 10
_MAX_BODY = 2_000_000
_MAX_OUTPUT = 65_536
_USER_AGENT = "NexusAI-Gateway/1.0 (https://github.com/tailscale-signin/GPT_Mobile_AI-improved; marketplace search)"
_SLUG = r"[A-Za-z0-9_-]{1,180}"
_DISPLAY_ID = r"[A-Za-z0-9][A-Za-z0-9_. ()-]{0,179}"
_ROR_SYNTAX = re.compile(r'[+\-=&|><!(){}\[\]^"~*?:\\/]')


@dataclass(frozen=True)
class _Source:
    title: str
    operation: str
    description: str
    docs: str
    attribution: str
    endpoint: str
    collection: str
    link: str
    fields: tuple
    id_field: str = "id"
    id_pattern: str = _SLUG
    interval: int = 1


_SOURCES = {
    "polyhaven": _Source(
        "Poly Haven", "assets", "Find CC0 3D models, textures and HDRIs. Powered by Poly Haven.",
        "https://polyhaven.com/our-api",
        "Powered by Poly Haven. Ranked suggestions can include approximate matches. Credit Poly Haven when sharing the results.",
        "https://api.polyhaven.com/search", "results", "https://polyhaven.com/a/", (), "slug",
    ),
    "ambientcg": _Source(
        "ambientCG", "assets", "Search CC0 materials, decals and other assets for your scene.",
        "https://docs.ambientcg.com/api/v3/assets/",
        "Public ambientCG asset links only. Open a result to choose a format or resolution.",
        "https://ambientcg.com/api/v3/assets", "assets", "https://ambientcg.com/a/",
        ("title", "type", "shortDescription"),
    ),
    "cleveland-art": _Source(
        "Cleveland Museum of Art", "artworks", "Explore CC0 artwork records by artist, subject or title.",
        "https://openaccess-api.clevelandart.org/api/docs",
        "Credit the artist and the Cleveland Museum of Art. Check the work's record before reusing images.",
        "https://openaccess-api.clevelandart.org/api/artworks", "data", "https://www.clevelandart.org/art/",
        ("title", "creation_date", "technique", "creditline", "tombstone", "share_license_status"),
        "accession_number", _DISPLAY_ID,
    ),
    "nasa-images": _Source(
        "NASA Image Library", "images", "Find space and mission photographs by keyword, with dates and credits.",
        "https://images.nasa.gov/docs/images.nasa.gov_api_docs.pdf",
        "Credit NASA and the named creators. Check individual rights, including any third-party restrictions.",
        "https://images-api.nasa.gov/search", "collection.items", "https://images.nasa.gov/details/",
        ("title", "date_created", "center", "photographer", "secondary_creator"), "nasa_id", _DISPLAY_ID,
    ),
    "wikisource": _Source(
        "Wikisource", "texts", "Find English books, historical documents and transcribed texts by keyword.",
        "https://www.mediawiki.org/wiki/API:Search",
        "Link to the original Wikisource page and check its credits and licence before reuse.",
        "https://en.wikisource.org/w/api.php", "query.search", "https://en.wikisource.org/wiki/Special:Redirect/page/",
        ("title", "wordcount"), "pageid", r"[1-9][0-9]{0,15}", interval=4,
    ),
    "wikidata": _Source(
        "Wikidata", "entities", "Look up English names, short descriptions and Wikidata identifiers.",
        "https://www.wikidata.org/wiki/Wikidata:Data_access",
        "CC0 data from Wikidata. Similar names can refer to different items. Check the linked record.",
        "https://www.wikidata.org/w/api.php", "search", "https://www.wikidata.org/wiki/",
        ("label", "description"), id_pattern=r"Q[1-9][0-9]{0,17}",
    ),
    "canada-data": _Source(
        "Canada Open Government", "datasets", "Search Canada's open government catalogue for datasets and publications.",
        "https://open.canada.ca/en/access-our-application-programming-interface-api",
        "Government of Canada. Contains information licensed under the Open Government Licence – Canada. "
        "https://open.canada.ca/en/open-government-licence-canada/ Check each record's licence.",
        "https://open.canada.ca/data/en/api/3/action/package_search", "result.results", "https://open.canada.ca/data/en/dataset/",
        ("title", "license_id", "license_title", "metadata_modified"),
    ),
    "gbif": _Source(
        "GBIF Biodiversity", "datasets", "Find biodiversity datasets and checklists by species, region or keyword.",
        "https://techdocs.gbif.org/en/openapi/v1/registry-principal-methods",
        "Metadata from GBIF. Follow the linked dataset's citation and licence before reusing its records.",
        "https://api.gbif.org/v1/dataset/search", "results", "https://www.gbif.org/dataset/",
        ("title", "type", "doi", "license", "publishingCountry", "publishingOrganizationKey"), "key",
    ),
    "ror": _Source(
        "Research Organization Registry", "organizations",
        "Match universities, research institutions and funders to their ROR identifiers.",
        "https://ror.readme.io/docs/api-query",
        "CC0 records from ROR. Confirm the name and location when multiple organizations match.",
        "https://api.ror.org/v2/organizations", "items", "https://ror.org/", ("status", "established"),
        id_pattern=r"0[a-z0-9]{8}", interval=7,
    ),
    "usgs": _Source(
        "USGS Earthquakes", "earthquakes", "Find recent earthquakes within 200 km of supplied coordinates.",
        "https://earthquake.usgs.gov/fdsnws/event/1/",
        "USGS catalogue for the past 30 days, newest first. Use only supplied coordinates. No alerts or safety assessments.",
        "https://earthquake.usgs.gov/fdsnws/event/1/query", "features", "https://earthquake.usgs.gov/earthquakes/eventpage/",
        ("title", "place", "mag", "magType", "status"),
    ),
}
HOSTS = frozenset(urlsplit(source.endpoint).hostname for source in _SOURCES.values())


def _query_limit(provider):
    return 100 if provider == "polyhaven" else 250


def _definition(provider, source):
    if provider == "usgs":
        fields = {"latitude": {"type": "number", "minimum": -90, "maximum": 90},
                  "longitude": {"type": "number", "minimum": -180, "maximum": 180}}
    else:
        fields = {"query": {"type": "string", "minLength": 1, "maxLength": _query_limit(provider)}}
    schema = {"type": "object", "properties": fields, "required": list(fields), "additionalProperties": False}
    tool = {"name": source.operation, "description": f"{source.title}. {source.description} {source.attribution}",
            "inputSchema": schema}
    return {"title": source.title, "description": source.description, "tools": [tool]}


PROVIDERS = {key: _definition(key, source) for key, source in _SOURCES.items()}


def _parameters(provider, arguments):
    if not isinstance(arguments, dict):
        raise ValueError
    if provider == "usgs":
        if arguments.keys() != {"latitude", "longitude"}:
            raise ValueError
        for key, bound in (("latitude", 90), ("longitude", 180)):
            value = arguments[key]
            if type(value) not in (int, float) or not -bound <= value <= bound:
                raise ValueError
        return {"format": "geojson", "eventtype": "earthquake", "orderby": "time",
                "limit": _MAX_RESULTS, "maxradiuskm": 200, **arguments}

    if arguments.keys() != {"query"} or not isinstance(arguments["query"], str):
        raise ValueError
    from v14.engineering_secret_scan import first_finding, model_projection
    raw = arguments["query"]
    if first_finding(raw.encode()) or model_projection(raw) != raw:
        raise ValueError
    limit = _query_limit(provider)
    # Match Kotlin String.length (UTF-16 code units), including lowercase expansion.
    if len(raw) > limit or len(raw.encode("utf-16-le")) > 2 * limit or any(ord(c) < 32 for c in raw):
        raise ValueError
    query = raw.strip()
    if not query:
        raise ValueError
    if provider == "polyhaven":
        query = query.lower()
        if len(query.encode("utf-16-le")) > 2 * limit:
            raise ValueError
    if provider == "ambientcg":
        return {"q": query, "limit": _MAX_RESULTS, "include": "title,type,shortDescription"}
    if provider == "cleveland-art":
        return {"q": query, "limit": _MAX_RESULTS, "cc0": 1,
                "fields": "id,accession_number,title,creation_date,technique,creditline,tombstone,share_license_status"}
    if provider == "nasa-images":
        return {"q": query, "media_type": "image", "page_size": _MAX_RESULTS}
    if provider == "wikisource":
        return {"action": "query", "list": "search", "srsearch": query, "srlimit": _MAX_RESULTS,
                "srprop": "wordcount", "format": "json"}
    if provider == "wikidata":
        return {"action": "wbsearchentities", "search": query, "type": "item", "language": "en",
                "limit": _MAX_RESULTS, "format": "json"}
    if provider == "canada-data":
        return {"q": query, "rows": _MAX_RESULTS}
    if provider == "ror":
        return {"query": _ROR_SYNTAX.sub(lambda match: "\\" + match[0], query)}
    return {"q": query, "limit": _MAX_RESULTS}


def _first(value):
    return value[0] if isinstance(value, list) and value and isinstance(value[0], dict) else {}


def _nested(item, key, field):
    value = item.get(key)
    return value.get(field) if isinstance(value, dict) else None


def _record(provider, source, row):
    if not isinstance(row, dict):
        return None
    item = row
    if provider == "nasa-images":
        item = _first(row.get("data"))
    elif provider == "usgs":
        item = row.get("properties")
        if not isinstance(item, dict):
            return None
    identifier = (row if provider == "usgs" else item).get(source.id_field)
    if provider == "wikisource" and type(identifier) is int:
        identifier = str(identifier)
    if not isinstance(identifier, str):
        return None
    if provider == "ror":
        identifier = identifier.removeprefix("https://ror.org/")
    if not re.fullmatch(source.id_pattern, identifier):
        return None
    if provider == "cleveland-art" and item.get("share_license_status") != "CC0":
        return None

    result = {"id": identifier, "url": source.link + quote(identifier, safe="()")}
    fields = {name: item.get(name) for name in source.fields}
    if provider == "polyhaven":
        fields["title"] = identifier.replace("_", " ")
    elif provider == "canada-data":
        title = _nested(item, "title_translated", "en")
        if isinstance(title, str):
            fields["title"] = title
        fields["publisher"] = _nested(item, "organization", "title")
    elif provider == "ror":
        names = item.get("names")
        if isinstance(names, list):
            choices = [name for name in names if isinstance(name, dict)]
            display = next((name for name in choices if isinstance(name.get("types"), list)
                            and "ror_display" in name["types"]), _first(choices))
            fields["name"] = display.get("value")
        location = _first(item.get("locations"))
        fields["city"] = _nested(location, "geonames_details", "name")
        fields["country"] = _nested(location, "geonames_details", "country_name")
    elif provider == "usgs":
        fields["timeEpochMillis"] = item.get("time")
    result.update((key, value) for key, value in fields.items() if type(value) in (str, int, float))
    return result


def _provider_error(value):
    if isinstance(value, list):
        return any(_provider_error(child) for child in value)
    if isinstance(value, str):
        return bool(value.strip()) and value.lower() != "false"
    return bool(value)


def _json(value):
    return json.dumps(value, separators=(",", ":"), ensure_ascii=False, allow_nan=False)


def _evidence(provider, source, payload):
    if not isinstance(payload, dict) or _provider_error(payload.get("error")) or _provider_error(payload.get("errors")):
        raise ValueError
    if payload.get("success") is False or payload.get("success") == "false":
        raise ValueError
    rows = payload
    for key in source.collection.split("."):
        rows = rows.get(key) if isinstance(rows, dict) else None
    if not isinstance(rows, list):
        raise ValueError
    records = []
    truncated = len(rows) > _MAX_RESULTS
    remaining = _MAX_OUTPUT - 2048  # Reserve space for source, coverage and continuation.
    for row in rows[:_MAX_RESULTS]:
        record = _record(provider, source, row)
        if record is None:
            truncated = True
            continue
        for key, value in record.items():
            if isinstance(value, str) and len(value) > 4000:
                record[key] = None
                truncated = True
        # The owner workbench serializes the MCP text into an outer JSON response.
        # Count escaped quotes and backslashes there as well as in the inner text.
        cost = len(_json(_json(record)).encode("utf-8")) + 1
        if cost > remaining:
            truncated = True
            break
        remaining -= cost
        records.append(record)
    if rows and not records:
        raise ValueError
    result = {"source": source.docs, "provider": source.title, "retrievedAt": datetime.now(timezone.utc).isoformat(),
              "maxResults": _MAX_RESULTS, "attribution": source.attribution,
              "coverage": "First page of matching metadata. Open the record link for details.",
              "truncated": truncated, "data": {"results": records}}
    if truncated:
        result["continuation"] = "Narrow the request or open the record link. Omitted fields are unknown."
    return _json(result)


# All paired callers in this Gateway process share the same upstream quota.
_lock = threading.Lock()
_next_allowed = {}


_MAX_WAIT = 8


def _reserve(provider, interval, check):
    """Wait for one ordinary cooldown, without holding up unrelated providers."""
    deadline = time.monotonic() + _MAX_WAIT
    while True:
        if check:
            check()
        with _lock:
            now = time.monotonic()
            remaining = _next_allowed.get(provider, 0) - now
            if remaining <= 0:
                _next_allowed[provider] = now + interval
                return 0
            if remaining > deadline - now:
                return math.ceil(min(86400, remaining))
        # Recheck grants, cancellation and any longer Retry-After while waiting.
        time.sleep(min(remaining, .25))


def _retry_after(header):
    value = str(header or "").strip()
    try:
        if re.fullmatch(r"[0-9]{1,19}", value):
            delay = int(value)
        else:
            date = parsedate_to_datetime(value)
            if date.tzinfo is None:
                return 60
            delay = date.timestamp() - time.time()
        return min(86400, max(1, delay))
    except (TypeError, ValueError, OSError, OverflowError):
        return 60


def _message(text, error=True):
    return {"content": [{"type": "text", "text": text}], "isError": error}


def call(provider, name, arguments, exchange, *, check=None):
    """Process one admitted MCP read, using only the dispatcher's bounded public transport."""
    source = _SOURCES.get(provider) if isinstance(provider, str) else None
    if not source or source.operation != name:
        return _message("Unknown catalogue operation.")
    try:
        url = source.endpoint + "?" + urlencode(_parameters(provider, arguments), quote_via=quote)
    except ValueError:
        return _message("Invalid catalogue arguments. Check the tool schema and coordinate ranges.")
    wait = _reserve(provider, source.interval, check)
    if wait:
        return _message(f"Provider cooldown active. Retry in {wait} seconds.")
    try:
        status, headers, body = exchange("GET", url, headers={"Accept": "application/json", "User-Agent": _USER_AGENT})
    except InterruptedError:
        raise
    except OSError:
        return _message("Public catalogue request failed. Check connectivity before retrying.")
    if status == 429:
        delay = max(source.interval, _retry_after(headers.get("retry-after")))
        with _lock:
            _next_allowed[provider] = max(_next_allowed[provider], time.monotonic() + delay)
        return _message(f"Provider rate limit reached. Retry in {math.ceil(delay)} seconds.")
    if status not in (200, 204) or (status == 204 and provider != "usgs"):
        return _message("The public catalogue declined this request or is unavailable.")
    if not isinstance(body, bytes) or len(body) > _MAX_BODY:
        return _message("The public catalogue response exceeds the size limit.")
    try:
        payload = {"features": []} if status == 204 else json.loads(body.decode("utf-8"))
        return _message(_evidence(provider, source, payload), error=False)
    except (ValueError, RecursionError, OverflowError):
        return _message("The provider returned an unexpected catalogue response.")
