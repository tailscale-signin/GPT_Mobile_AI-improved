"""Anonymous, read-only Streamable HTTP MCP connections for paired Marketplace providers.

The owner of exchange enforces the network deadline, HTTPS allowlist, response
size and current device grants. Sessions exist only for a single discovery or
call. A server cannot extend the set of reviewed operations by advertising one.
"""
from __future__ import annotations

import hashlib
import json
import re
import threading
import time
import uuid

from . import mcp_protocol
from .contracts import CompiledContract, validate_arguments
from .engineering_secret_scan import connection_credentials, first_finding, model_projection
from .execution_binding import ExecutionBindingError


# Match Android FreeMcpPresets.kt. No caller-supplied URLs or credentials.
PROVIDERS = {
    'artnap': {
        'title': 'Artnap', 'url': 'https://artnap.com/mcp',
        'description': 'Find museum art by artist, era, colour or format and check its source.',
    },
    'onlyfonts': {
        'title': 'OnlyFonts', 'url': 'https://mcp.onlyfonts.ai/mcp',
        'description': 'Find typefaces by style, language or use and get CSS for a selected family.',
    },
    'colorbox': {
        'title': 'Colorbox', 'url': 'https://colorbox.io/mcp',
        'description': 'Build a colour palette, measure contrast and adjust text colours for readability.',
    },
    'colors-to': {
        'title': 'Colors.to', 'url': 'https://colors.to/mcp',
        'description': 'Inspect CSS colour tokens, mix colours and build Tailwind scales for an interface.',
    },
    'synonymx': {
        'title': 'SynonymX', 'url': 'https://www.synonymx.com/mcp',
        'description': 'Find a word from a description, look up synonyms or translate a single word.',
    },
    'world-holidays': {
        'title': 'World Holidays', 'url': 'https://holiday.omikuji.dev/mcp',
        'description': 'Compare public holidays, long weekends and working days across regions.',
    },
    'clockcrest': {
        'title': 'ClockCrest', 'url': 'https://clockcrest.com/mcp',
        'description': 'Compare time zones, convert dates between calendars and find sunrise or moon phases.',
    },
    'meteostat': {
        'title': 'Meteostat', 'url': 'https://api.meteostat.net/mcp',
        'description': 'Explore historical weather observations and compare long-term climate averages.',
    },
    'eddy3d-climate': {
        'title': 'Eddy3D Climate', 'url': 'https://climate.eddy3d.com/mcp',
        'description': 'Find climate zones, design temperatures and weather files for architectural simulation.',
    },
    'scope-shows': {
        'title': 'What the Scope Shows', 'url': 'https://whatthescopeshows.com/mcp',
        'description': 'Plan a night of stargazing and compare views through different telescope eyepieces.',
    },
    'life-of-research': {
        'title': 'Life of Research', 'url': 'https://lifeofresearch.com/mcp',
        'description': 'Find papers in this repository and retrieve publication details and formatted citations.',
    },
    'i6eal': {
        'title': 'i6eal AI Data', 'url': 'https://i6eal.de/mcp',
        'description': 'Explore German and EU public-sector AI procurement, budgets and digital policy data.',
    },
    'federal-digest': {
        'title': 'US Federal Digest', 'url': 'https://fapd.info/mcp',
        'description': 'Browse daily US federal publications, bills, votes and agency announcements.',
    },
    'agi-picks': {
        'title': 'AGIPicks', 'url': 'https://agipicks.com/mcp',
        'description': 'Find AI tools, compare free plans and see when listed prices were checked.',
    },
    'openai-docs': {
        'title': 'OpenAI Docs', 'url': 'https://developers.openai.com/mcp',
        'description': 'Search OpenAI developer guides, API references and endpoint specifications.',
    },
    'aws-knowledge': {
        'title': 'AWS Knowledge', 'url': 'https://knowledge-mcp.global.api.aws',
        'description': 'Read AWS documentation and check which cloud services are available in a region.',
    },
}

# Reviewed public lookups and calculations. An MCP readOnlyHint alone is not authority.
_READS = {
    'artnap': 'search_artworks get_artwork list_artists list_museums get_license_summary',
    'onlyfonts': 'search_fonts get_font search_icons get_font_css',
    'colorbox': 'generate_palette check_contrast repair_text_contrast',
    'colors-to': ('inspect_color check_contrast generate_ui_theme generate_tailwind_scale generate_palette '
                  'match_color_standards mix_colors audit_css_tokens'),
    'synonymx': 'list_languages lookup_word reverse_dictionary search_words translate_word',
    'world-holidays': 'check_dates list_holidays business_days find_long_weekends koyomi',
    'clockcrest': ('get_current_time convert_timezone find_timezone search_city get_country_holidays '
                   'calculate_business_days add_business_days get_calendar convert_calendar calculate_date_difference '
                   'add_duration get_sunrise_sunset get_moon_phase get_prayer_times get_weather get_market_hours'),
    'meteostat': 'list_parameters list_providers find_stations get_station get_weather get_climate_normals',
    'eddy3d-climate': 'find_stations nearest_stations get_station list_charts',
    'scope-shows': ('view_target choose_beginner_scope recommend_eyepiece explain_term compare_views '
                    'list_targets moon_viewing troubleshoot_view tonights_highlights'),
    'life-of-research': 'search_records get_record get_citation list_recent list_subjects',
    'i6eal': ('list_datasets get_dataset_overview get_dataset_methodology query_dataset_records get_dataset_changes '
              'get_dcat_catalogue get_platform_automation_dossier get_enforcement_actions get_german_state_ai_dossier '
              'search_across_datasets'),
    'federal-digest': ('list_digests get_digest get_live_day list_day_views get_day_listing list_sources '
                       'get_source get_agent_guide'),
    'agi-picks': 'search_tools get_tool get_pricing check_tool_status find_alternatives',
    'openai-docs': 'search_openai_docs list_openai_docs fetch_openai_doc list_api_endpoints get_openapi_spec',
    'aws-knowledge': ('aws___read_documentation aws___search_documentation aws___list_regions '
                      'aws___get_regional_availability aws___retrieve_skill'),
}
OPERATIONS = {provider: frozenset(names.split()) for provider, names in _READS.items()}
_ENDPOINTS = {provider: item['url'] for provider, item in PROVIDERS.items()}
_LEGACY = ('2025-11-25', '2025-06-18', '2025-03-26')
_MAX_RESPONSE = 2_000_000
_MAX_SCHEMA = 65_536
_MAX_ARGUMENTS = 65_536
_MAX_PAGES = 4
_DEADLINE_SECONDS = 60
# At most one admitted declaration set per fixed provider. Only public schemas
# are retained. Session IDs, arguments, responses and grants never enter it.
_CACHE_TTL = 180
_catalogues = {}
_catalogue_lock = threading.Lock()


class PairedMcpError(ValueError):
    """Message is local. Never relay transport diagnostics or JSON-RPC error data."""


def _require(condition, reason='Invalid public MCP response'):
    if not condition:
        raise PairedMcpError(reason)


def _check_public(value, session_id=None):
    # Reject instead of rewriting a live declaration, argument or structured result.
    if model_projection(value, credentials=(session_id,)) != value:
        raise PairedMcpError('Public MCP data contains a private credential')


def _encode(value, limit):
    try:
        data = json.dumps(value, allow_nan=False, ensure_ascii=False, separators=(',', ':'), sort_keys=True).encode()
    except (TypeError, ValueError, OverflowError, RecursionError):
        raise PairedMcpError('Invalid public MCP data') from None
    _require(len(data) <= limit, 'Public MCP data exceeds the size limit')
    return data


def _object(pairs):
    result = dict(pairs)
    _require(len(result) == len(pairs))
    return result


def _decode(text):
    try:
        value = json.loads(text, object_pairs_hook=_object)
    except (ValueError, RecursionError):
        raise PairedMcpError('Invalid public MCP JSON') from None
    _require(isinstance(value, dict))
    # Reject non-finite values, lone surrogates and out-of-bounds payloads.
    _encode(value, _MAX_RESPONSE)
    return value


def _utf8(body):
    try:
        return body.decode('utf-8-sig')
    except UnicodeError:
        raise PairedMcpError('Invalid public MCP response encoding') from None


def _messages(headers, body):
    mime = headers.get('content-type', '').partition(';')[0].strip().lower()
    if mime == 'application/json':
        yield _decode(_utf8(body))
        return
    _require(mime == 'text/event-stream', 'Unsupported public MCP response format')
    events = body.replace(b'\r\n', b'\n').replace(b'\r', b'\n').split(b'\n\n', 129)
    _require(len(events) <= 129, 'Too many public MCP events')
    for event in events[:-1]:  # A blank line terminates an SSE event, even when the connection stays open.
        lines = [line[5:].removeprefix(' ') for line in _utf8(event).split('\n') if line.startswith('data:')]
        data = '\n'.join(lines)
        if data.strip():
            yield _decode(data)


def _response(headers, body, request_id):
    matched = None
    for message in _messages(headers, body):
        _require(message.get('jsonrpc') == '2.0')
        if 'id' not in message and message.get('method') in ('notifications/progress', 'notifications/message'):
            continue
        _require(matched is None and type(message.get('id')) is type(request_id)
                 and message.get('id') == request_id and 'method' not in message
                 and (('error' in message) != ('result' in message)), 'Unmatched public MCP response')
        matched = message
    _require(matched is not None, 'Missing public MCP response')
    return matched


def sse_response_complete(payload: bytes, data: bytes) -> bool:
    """Stop a kept-open stream only after its complete, correlated JSON-RPC reply."""
    if not payload or not data or len(payload) > _MAX_ARGUMENTS + 4096 or len(data) > _MAX_RESPONSE:
        return False
    if data.endswith(b'\r\n\r'):
        data = data[:-1]  # A network chunk can split the final CRLF.
    try:
        request = _decode(_utf8(payload))
        request_id = request.get('id')
        if request.get('jsonrpc') != '2.0' or type(request_id) not in (str, int) or request_id == '':
            return False
        reply = _response({'content-type': 'text/event-stream'}, data, request_id)
        return (isinstance(reply.get('result'), dict) or
                isinstance(reply.get('error'), dict) and type(reply['error'].get('code')) is int)
    except PairedMcpError:
        return False


class _Session:
    def __init__(self, provider, exchange, revision):
        _require(isinstance(provider, str) and provider in OPERATIONS, 'Unknown public MCP provider')
        self.provider = provider
        self.url = _ENDPOINTS[provider]
        self.exchange = exchange
        self.deadline = time.monotonic() + _DEADLINE_SECONDS
        self.version = mcp_protocol.MODERN_VERSION
        self.session_id = None
        self.revision = revision
        self.cached = None
        if revision:
            with _catalogue_lock:
                entry = _catalogues.get(provider)
                if entry and entry[0] == revision and entry[1] > time.monotonic():
                    self.cached = entry

    def _invalidate(self):
        with _catalogue_lock:
            if self.cached and _catalogues.get(self.provider) is self.cached:
                del _catalogues[self.provider]

    def _post(self, method, params):
        notification = method == 'notifications/initialized'
        headers = {'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream',
                   'User-Agent': 'NexusAI-Gateway/1.0 (https://github.com/tailscale-signin/GPT_Mobile_AI-improved)'}
        if method != 'initialize':
            headers['MCP-Protocol-Version'] = self.version
        if self.version == mcp_protocol.MODERN_VERSION:
            headers['Mcp-Method'] = method
            if method == 'tools/call':
                headers['Mcp-Name'] = params['name']
            params = mcp_protocol.modern_params(params, '1')
        elif self.session_id:
            headers['Mcp-Session-Id'] = self.session_id
        payload = {'jsonrpc': '2.0', 'method': method, 'params': params}
        if not notification:
            payload['id'] = uuid.uuid4().hex
        body = _encode(payload, _MAX_ARGUMENTS + 4096)
        _require(time.monotonic() < self.deadline, 'Public MCP request timed out')
        try:
            status, incoming, data = self.exchange('POST', self.url, headers=headers, body=body)
        except (InterruptedError, ExecutionBindingError):
            raise
        except (OSError, ValueError):
            raise PairedMcpError('Public MCP provider unavailable') from None
        _require(time.monotonic() < self.deadline, 'Public MCP request timed out')
        _require(isinstance(data, bytes) and len(data) <= _MAX_RESPONSE, 'Public MCP response exceeds the size limit')
        success = 200 <= status < 300
        # Some legacy servers pair method-not-found with HTTP 400 or 404.
        _require(success or (method == 'server/discover' and status in (400, 404)),
                 'Public MCP provider refused the request')
        if notification:
            return
        message = _response(incoming, data, payload['id'])
        if 'error' in message:
            error = message['error']
            if method == 'server/discover' and isinstance(error, dict) and error.get('code') == -32601:
                return None
            raise PairedMcpError('Public MCP operation failed')
        result = message['result']
        _require(success and isinstance(result, dict) and result.get('resultType', 'complete') == 'complete',
                 'Incomplete public MCP response')
        if method == 'initialize':
            self.session_id = incoming.get('mcp-session-id')
            if self.session_id is not None:
                _require(isinstance(self.session_id, str) and re.fullmatch(r'[!-~]{1,512}', self.session_id),
                         'Invalid public MCP session')
        return result

    def _negotiate(self):
        # Legacy sessions are never reused across requests or callers. A previous
        # negotiation lets us go directly to initialize, or tools/list on modern MCP.
        if self.cached and self.cached[2] == mcp_protocol.MODERN_VERSION:
            return
        info = None if self.cached else self._post('server/discover', {})
        if info is None:
            self.version = _LEGACY[0]
            info = self._post('initialize', {
                'protocolVersion': self.version, 'capabilities': {}, 'clientInfo': {'name': 'private-gateway', 'version': '1'}
            })
            _require(info.get('protocolVersion') in _LEGACY, 'Unsupported public MCP protocol version')
            self.version = info['protocolVersion']
            self._post('notifications/initialized', {})
        else:
            try:
                mcp_protocol.discovery({'result': info})
            except ValueError:
                raise PairedMcpError('Unsupported public MCP discovery response') from None
        caps = info.get('capabilities')
        _require(isinstance(caps, dict) and isinstance(caps.get('tools'), dict), 'Provider does not support MCP tools')

    def catalogue(self, *, inspect_only=False):
        if inspect_only and self.cached:
            return json.loads(self.cached[3])
        try:
            tools = self._live_catalogue()
        except PairedMcpError:
            self._invalidate()
            raise  # Never replay. The next call will negotiate again.
        if self.revision:
            data = _encode(tools, 512_000)
            with _catalogue_lock:
                _catalogues[self.provider] = (self.revision, time.monotonic() + _CACHE_TTL, self.version, data)
        return tools

    def _live_catalogue(self):
        self._negotiate()
        cursors, seen, tools = set(), set(), []
        params = {}
        for _ in range(_MAX_PAGES):
            page = self._post('tools/list', params)
            rows = page.get('tools')
            _require(isinstance(rows, list) and len(seen) + len(rows) <= 128, 'Invalid public MCP catalogue')
            for row in rows:
                name = row.get('name') if isinstance(row, dict) else None
                _require(isinstance(name, str) and 0 < len(name) <= 128 and name not in seen,
                         'Missing or duplicate public MCP tool name')
                seen.add(name)
                if name in OPERATIONS[self.provider]:
                    tool = _admit(row)
                    if tool is not None:
                        tools.append(tool)
            cursor = page.get('nextCursor')
            if cursor is None:
                _require(tools, 'No supported read-only tools from this public MCP provider')
                _encode(tools, 512_000)
                _check_public(tools, self.session_id)
                return tools
            _require(isinstance(cursor, str) and 0 < len(cursor) <= 2048 and cursor not in cursors,
                     'Invalid public MCP catalogue cursor')
            cursors.add(cursor)
            params = {'cursor': cursor}
        raise PairedMcpError('Too many public MCP catalogue pages')


def _admit(row):
    """A provider may add unreviewed operations without disabling its reviewed reads."""
    annotations = row.get('annotations', {})
    if (not isinstance(annotations, dict) or annotations.get('readOnlyHint', True) is not True
            or annotations.get('destructiveHint', False) is not False):
        return None
    description = row.get('description') or row['name'].replace('_', ' ')
    if not isinstance(description, str):
        return None
    tool = {'name': row['name'], 'description': description[:1024]}
    for key in ('inputSchema', 'outputSchema'):
        schema = row.get(key)
        if schema is None and key == 'outputSchema':
            continue
        if not isinstance(schema, dict) or schema.get('type') != 'object':
            return None
        try:
            _encode(schema, _MAX_SCHEMA)
            CompiledContract(schema)
        except (TypeError, ValueError, OverflowError, RecursionError):
            return None
        # No remote instructions, custom HTTP headers or execution hints are installed.
        tool[key] = schema
    return tool


def discover(provider, exchange, *, revision=None):
    """List supported declarations for one fixed provider, without granting any tools."""
    return _Session(provider, exchange, revision).catalogue(inspect_only=True)


def _contract(tool):
    return _encode([tool.get(k) for k in ('name', 'inputSchema', 'outputSchema')], 2 * _MAX_SCHEMA + 512)


def contract_id(tool):
    """A compact receipt for a live declaration, including schemas larger than a control command."""
    return hashlib.sha256(_contract(tool)).hexdigest()


def _validate(schema, value, message):
    try:
        validate_arguments(schema, value)
    except (ValueError, TypeError, OverflowError, RecursionError):
        raise PairedMcpError(message) from None


def _checked_result(tool, response):
    is_error = response.get('isError', False)
    _require(isinstance(is_error, bool))
    if is_error:
        # Error text can contain reflected arguments, request details or session IDs.
        return {'isError': True, 'content': [{'type': 'text', 'text': 'Public MCP provider reported a tool error.'}]}
    structured = response.get('structuredContent')
    if 'outputSchema' in tool:
        _validate(tool['outputSchema'], structured, 'Public MCP result does not match its declared schema')
    blocks = response.get('content', [])
    _require(isinstance(blocks, list) and len(blocks) <= 256)
    content = []
    for block in blocks:
        _require(isinstance(block, dict))
        if block.get('type') == 'text':
            text = block.get('text')
            _require(isinstance(text, str))
            if text.strip():
                content.append({'type': 'text', 'text': text})
    result = {'content': content, 'isError': False}
    if structured is not None:
        _require(isinstance(structured, dict))
        result['structuredContent'] = structured
        if not content:
            content.append({'type': 'text', 'text': _encode(structured, _MAX_RESPONSE).decode()})
    _require(content, 'The public MCP operation returned no usable text or structured data')
    _encode(result, _MAX_RESPONSE)
    return result


def call(provider, name, arguments, exchange, *, expected_tool=None, revision=None):
    """Re-discover and validate the full remote contract immediately before a single call."""
    session = _Session(provider, exchange, revision)
    _require(isinstance(name, str) and name in OPERATIONS[provider], 'Unknown public MCP operation')
    _require(isinstance(arguments, dict), 'Public MCP arguments must be an object')
    # Own the exact argument values across discovery, validation and dispatch.
    encoded = _encode(arguments, _MAX_ARGUMENTS)
    args = _decode(encoded)
    _require(not connection_credentials(args) and not first_finding(encoded), 'Public MCP inputs cannot contain credentials')
    _check_public(args)
    expected = None
    if isinstance(expected_tool, str):
        _require(re.fullmatch('[0-9a-f]{64}', expected_tool), 'Invalid public MCP declaration receipt')
        expected = expected_tool
    elif expected_tool is not None:
        _require(isinstance(expected_tool, dict) and expected_tool.get('name') == name, 'Public MCP operation changed')
        expected = contract_id(expected_tool)
    elif session.cached:
        prior = next((item for item in json.loads(session.cached[3]) if item['name'] == name), None)
        if prior is not None:
            expected = contract_id(prior)
    tool = next((item for item in session.catalogue() if item['name'] == name), None)
    _require(tool is not None and (expected is None or expected == contract_id(tool)),
             'Public MCP declaration changed or unavailable. Refresh the provider.')
    schema = tool['inputSchema']
    # Even a permissive schema cannot authorize forwarding extra caller metadata.
    _require(args.keys() <= schema.get('properties', {}).keys(), 'Undeclared public MCP argument')
    _validate(schema, args, 'Arguments do not match the public MCP operation')
    result = session._post('tools/call', {'name': name, 'arguments': args})
    checked = _checked_result(tool, result)
    _check_public(checked, session.session_id)
    return checked
