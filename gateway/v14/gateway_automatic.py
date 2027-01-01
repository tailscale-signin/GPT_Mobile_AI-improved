"""Separate listener readiness from the permissions of one authenticated request."""
import os
import re


def automatic_enabled():
    return os.getenv('GATEWAY_AUTOMATIC', '1') == '1'


def web_enabled():
    return os.getenv('GATEWAY_EXCLUSIVE_WEB_INTELLIGENCE', '1' if automatic_enabled() else '0') == '1'


def crawler_path(path, method):
    """Exact methods only. Also used by the signed Windows control proxy."""
    if method == 'GET':
        return (path in {'/gateway/web-intelligence/capabilities', '/gateway/crawler/capabilities'}
                or bool(re.fullmatch(r'/gateway/crawler/inference/[a-zA-Z0-9:_-]{1,256}', path)))
    if method == 'POST':
        return (path in {'/gateway/web-intelligence/execute', '/gateway/web-intelligence/performance/reset', '/gateway/crawler/inference'}
                or bool(re.fullmatch(r'/gateway/crawler/inference/[a-zA-Z0-9:_-]{1,256}/cancel', path)))
    return False


def verified_caller(principal):
    return bool(principal.id and principal.id != 'network:shared'
                and {'chat', 'tools'} <= getattr(principal, 'scopes', frozenset())
                and (not principal.id.startswith('paired:') or 'owner' in principal.scopes))


def telemetry_caller(principal):
    # Never grant any owner, crawler or exclusive execution permission.
    # Unpaired network chats can only poll their own opaque request identifier.
    return verified_caller(principal) or (principal.id == 'network:shared'
        and {'chat', 'tools'} <= getattr(principal, 'scopes', frozenset()))


def scoped_capabilities(base, principal, runtime=None):
    # Construct the private projection after the possibly shared readiness read.
    if 'features' not in base and 'contracts' not in base:
        return dict(base, principal_id=principal.id)
    trusted = verified_caller(principal)
    eligible = bool(trusted and base.get('gateway_id') and base['features'].get('conversation_sync_v1'))
    from v14.exclusive_vision import CAPABILITY as photo_capability
    contracts = dict(base['contracts'],
                     exclusiveVision=[photo_capability] if eligible else [],
                     exclusiveText=['gptmobile.gateway.exclusive-text.v2'] if eligible else [],
                     exclusiveTools=['gptmobile.gateway.exclusive-tools.v3'] if eligible else [])
    from v14.web_discovery import filter_routes
    features = dict(base['features'], execution_telemetry_v1=telemetry_caller(principal), automatic_gateway_v1=eligible and automatic_enabled(),
                    integrated_crawler_v1=eligible and web_enabled(),
                    web_ultra_v1=eligible and web_enabled(), web_performance_v1=eligible and web_enabled(),
                    web_filters_v1=eligible, exclusive_fast_v1=eligible)
    # Features are strictly boolean. Never inherit another caller's route metadata.
    features.pop('web_filter_routes_v1', None)
    result = dict(base, principal_id=principal.id, contracts=contracts, features=features,
                  web_filter_routes_v1=filter_routes(runtime) if features['web_ultra_v1'] else [])
    if trusted and base.get('identityScope') == 'shared-network':
        result['identityScope'] = 'paired-device' if principal.id.startswith('paired:') else 'user'
    if 'controlSettings' in base:
        control = dict(base['controlSettings'])
        if trusted and (principal.id.startswith(('tailnet:device-', 'paired:')) or principal.local_admin):
            control['pairing_required'] = False
        result['controlSettings'] = control
    return result
