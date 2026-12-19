"""Print a signed capability manifest for an independently reviewed MCP connection."""
import argparse
import getpass
import json
import sys
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'gateway'))
from v14.signed_mcp_manifest import FIELD, FILES_FIELD, SCHEMA, catalog_digest, pinned_files, signing_payload


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server', required=True)
    parser.add_argument('--config', type=Path, required=True, help='Gateway JSON with mcpServers')
    parser.add_argument('--tools', type=Path, required=True, help='Reviewed JSON array of complete tools/list rows')
    parser.add_argument('--key', type=Path, required=True, help='Ed25519 PEM private key')
    parser.add_argument('--encrypted', action='store_true', help='Prompt for the private-key passphrase')
    parser.add_argument('--pin-command', action='store_true', help='Sign the absolute command executable bytes')
    parser.add_argument('--pin-file', action='append', type=Path, default=[],
                        help='Additional reviewed script or package file to authenticate (also pins the command)')
    args = parser.parse_args()
    cfg = json.loads(args.config.read_bytes())['mcpServers'][args.server]
    if args.pin_command or args.pin_file:
        cfg[FILES_FIELD] = pinned_files(cfg, args.pin_file)
    digest = catalog_digest(json.loads(args.tools.read_bytes()))
    secret = getpass.getpass('Signing key passphrase: ').encode() if args.encrypted else None
    key = serialization.load_pem_private_key(args.key.read_bytes(), password=secret)
    if not isinstance(key, Ed25519PrivateKey):
        parser.error('An Ed25519 private key is required')
    envelope = {'schema': SCHEMA, 'catalog_sha256': digest,
                'signature': key.sign(signing_payload(args.server, cfg, digest)).hex()}
    result = {'public_key': key.public_key().public_bytes_raw().hex(), FIELD: envelope}
    if args.pin_command or args.pin_file:
        result[FILES_FIELD] = cfg[FILES_FIELD]
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
