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


def credential_snapshot():
    """Invalidate captured credentials across suspension AND subsequent resume."""
    root = os.getenv('GATEWAY_DESKTOP_ROOT')
    if root and os.getenv('GATEWAY_DESKTOP_MANAGED') == '1':
        from desktop.control_store import github_credential_policy
        suspended, revision = github_credential_policy(root)
        if suspended:
            raise PermissionError('GITHUB_CREDENTIALS_SUSPENDED')
        return root, revision
    return None


def require_current_snapshot(snapshot):
    if credential_snapshot() != snapshot:
        raise PermissionError('GITHUB_CREDENTIAL_POLICY_CHANGED')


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


class GitHubCredentialAdmissionRejected(PermissionError):
    """A local credential-policy rejection, before its caller starts tool I/O."""


def mcp_credential_guard(connections):
    """Pin one admitted call, including cache waits and durable batch replay."""
    if not any(is_github_connection(name, config) for name, config in connections):
        return lambda: None
    captured = credential_snapshot()
    return lambda: require_current_snapshot(captured)


def require_mcp_github_dispatch_admission(name, config, guard=None):
    try:
        require_mcp_github_credential_use(name, config)
        if guard is not None:
            guard()
    except PermissionError as error:
        # Only this local control owner supplies the typed pre-I/O failure.
        # A PermissionError from an MCP request is not evidence of non-dispatch.
        raise GitHubCredentialAdmissionRejected(*error.args) from None


@contextmanager
def managed_github_credential_dispatch(*, snapshot=...):
    """Check after earlier request-observation contexts, before transport starts."""
    if snapshot is ...:
        require_managed_github_credential_use()
    else:
        require_current_snapshot(snapshot)
    yield
