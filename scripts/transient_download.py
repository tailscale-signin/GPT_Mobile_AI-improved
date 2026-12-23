"""Bounded retries for pinned downloads whose transport is lost before completion.

Only a missing or interrupted response is repeated. A publisher refusal, a length or
digest mismatch, and every other validation failure still stop the caller at once.
"""
import http.client
import sys
import time
from urllib.error import HTTPError, URLError

ATTEMPTS = 4
DELAYS_SECONDS = (3, 10, 30)
RETRYABLE_STATUS = frozenset({429, 500, 502, 503, 504})


def transient(error):
    if isinstance(error, HTTPError):
        return error.code in RETRYABLE_STATUS
    if isinstance(error, URLError):
        # A permanently unresolvable or refused host exhausts the same small allowance.
        return isinstance(error.reason, (OSError, str))
    return isinstance(error, (TimeoutError, ConnectionError, http.client.IncompleteRead))


def retry_transient(download, label, *, attempts=ATTEMPTS, sleep=time.sleep):
    """Run one complete, self-cleaning download. Each attempt starts from the first byte."""
    for attempt in range(1, attempts + 1):
        try:
            return download()
        except Exception as error:
            if attempt == attempts or not transient(error):
                raise
            delay = DELAYS_SECONDS[min(attempt, len(DELAYS_SECONDS)) - 1]
            print(f"{label}: {type(error).__name__}; attempt {attempt + 1} of {attempts} in {delay} s", file=sys.stderr, flush=True)
            sleep(delay)
