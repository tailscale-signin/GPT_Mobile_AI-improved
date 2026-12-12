"""Authenticate external MCP server configurations and their advertised tools."""
import hashlib
import json
import os
import re
from functools import lru_cache

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey


SCHEMA = 'gateway.mcp-manifest.v1'
FIELD = 'signedManifest'
KEY_ENV = 'GATEWAY_MCP_MANIFEST_PUBLIC_KEY'


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False).encode('utf-8')


def signing_payload(server, config, catalog_sha256):
    settings = {key: value for key, value in config.items() if key != FIELD}
    return canonical({'schema': SCHEMA, 'server': server, 'config_sha256': hashlib.sha256(canonical(settings)).hexdigest(),
                      'catalog_sha256': catalog_sha256})


def catalog_digest(rows):
    if not all(isinstance(row, dict) and isinstance(row.get('name'), str) for row in rows):
        raise ValueError('Invalid tool in signed MCP catalog')
    if len({row['name'] for row in rows}) != len(rows):
        raise ValueError('Duplicate tool in signed MCP catalog')
    return hashlib.sha256(canonical(sorted(rows, key=lambda row: row['name']))).hexdigest()


@lru_cache(maxsize=256)
def verified(key, signature, payload):
    try:
        Ed25519PublicKey.from_public_bytes(bytes.fromhex(key)).verify(bytes.fromhex(signature), payload)
    except InvalidSignature:
        return False
    return True


def admitted(server, config, key):
    if FIELD not in config and key is None:
        return True
    manifest = config.get(FIELD)
    if (not isinstance(key, str) or not re.fullmatch('[a-fA-F0-9]{64}', key)
            or not isinstance(manifest, dict) or set(manifest) != {'schema', 'catalog_sha256', 'signature'}
            or manifest['schema'] != SCHEMA):
        return False
    digest, signature = manifest['catalog_sha256'], manifest['signature']
    if (not isinstance(digest, str) or not re.fullmatch('[a-f0-9]{64}', digest)
            or not isinstance(signature, str) or not re.fullmatch('[a-fA-F0-9]{128}', signature)):
        return False
    try:
        return verified(key, signature, signing_payload(server, config, digest))
    except (TypeError, ValueError, RecursionError):
        return False


def guard_dispatch(runtime, server, config, method, params):
    key = os.environ.get(KEY_ENV)
    if key is None and FIELD not in config:
        return
    if not admitted(server, config, key) or runtime.load_mcp_config().get(server) != config:
        raise PermissionError('Signed MCP configuration changed before dispatch')
    if method == 'tools/list':
        return
    catalogue = getattr(runtime, 'gateway_catalogue', None)
    if (method != 'tools/call' or not catalogue or not isinstance(params, dict)
            or not catalogue.execution_contract(server, config, params.get('name'))):
        raise PermissionError('Tool is absent from the currently verified MCP catalog')


def install_signed_manifests(runtime):
    load_config = runtime.load_mcp_config
    session_signature = runtime.mcp_server_config_signature

    def load():
        key = os.environ.get(KEY_ENV)
        return {name: cfg for name, cfg in load_config().items() if admitted(name, cfg, key)}

    def signature(name, cfg):
        if FIELD in cfg:
            return hashlib.sha256(canonical(cfg)).hexdigest()
        return session_signature(name, cfg)

    runtime.load_mcp_config = load
    runtime.mcp_server_config_signature = signature
