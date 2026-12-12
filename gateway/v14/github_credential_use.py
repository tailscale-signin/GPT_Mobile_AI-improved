"""Admission to the managed host's existing credential-use control record.

This boundary does not resolve, store, rotate, or replace a credential. The
desktop control journal is the sole owner of suspension and explicit resume.
"""
from contextlib import contextmanager
import os


def require_managed_github_credential_use():
    root = os.getenv('GATEWAY_DESKTOP_ROOT')
    if root and os.getenv('GATEWAY_DESKTOP_MANAGED') == '1':
        from desktop.control_store import require_github_credential_use
        require_github_credential_use(root)


def is_github_connection(name, config):
    """Recognize selected GitHub connections, never infer authority from tools."""
    selected = os.getenv('GATEWAY_ENGINEERING_GITHUB_SERVER')
    if name in {'github-official', 'github-codefirst'} or selected and name == selected:
        return True
    environment = config.get('env') if isinstance(config, dict) else None
    return isinstance(environment, dict) and bool({'GITHUB_TOKEN', 'GITHUB_PERSONAL_ACCESS_TOKEN'} & environment.keys())


def require_mcp_github_credential_use(name, config):
    if is_github_connection(name, config):
        require_managed_github_credential_use()


@contextmanager
def managed_github_credential_dispatch():
    """Check after earlier request-observation contexts, before transport starts."""
    require_managed_github_credential_use()
    yield
