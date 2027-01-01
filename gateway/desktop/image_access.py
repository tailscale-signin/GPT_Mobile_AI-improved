"""PC-only Hugging Face credentials, scoped separately for each approved repository."""
import ctypes
import hashlib
import os
from pathlib import Path
import re

from desktop.github_credentials import Credential, GENERIC, LOCAL_MACHINE, NOT_FOUND, windows_credentials


def _target(root, dino=False):
    scope = os.path.normcase(str(Path(root).resolve()))
    return ('GPT Mobile Gateway/DINOv3/' if dino else 'GPT Mobile Gateway/FLUX3/') + hashlib.sha256(scope.encode('utf-8')).hexdigest()


def _valid(value):
    return isinstance(value, str) and re.fullmatch(r'hf_[A-Za-z0-9_-]{10,509}', value)


def save(root, value, *, dino=False):
    if not _valid(value):
        raise ValueError('Enter a Hugging Face read token for the approved repository.')
    buffer = (ctypes.c_ubyte * len(value)).from_buffer_copy(value.encode('ascii'))
    credential = Credential(Type=GENERIC, TargetName=_target(root, dino), CredentialBlobSize=len(buffer),
                            CredentialBlob=buffer, Persist=LOCAL_MACHINE, UserName='Hugging Face')
    try:
        if not windows_credentials().CredWriteW(ctypes.byref(credential), 0):
            raise ValueError('Windows Credential Manager could not save the download token.')
    finally:
        ctypes.memset(buffer, 0, len(buffer))


def read(root, *, dino=False):
    if os.name != 'nt':
        return None
    api = windows_credentials()
    entry = ctypes.POINTER(Credential)()
    if not api.CredReadW(_target(root, dino), GENERIC, 0, ctypes.byref(entry)):
        return None
    try:
        value = entry.contents
        if not value.CredentialBlob or not 1 <= value.CredentialBlobSize <= 512:
            return None
        token = ctypes.string_at(value.CredentialBlob, value.CredentialBlobSize).decode('ascii', 'replace')
        return token if _valid(token) else None
    finally:
        api.CredFree(entry)


def forget(root, *, dino=False):
    api = windows_credentials()
    if not api.CredDeleteW(_target(root, dino), GENERIC, 0) and ctypes.get_last_error() != NOT_FOUND:
        raise ValueError('Windows Credential Manager could not remove the download token.')
