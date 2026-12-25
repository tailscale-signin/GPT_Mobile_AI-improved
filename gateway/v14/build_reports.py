"""Parse untrusted build results without retaining XML trees or message text."""
import hashlib
from xml.parsers import expat

BLOCK_BYTES = 16 * 1024
ACCEPTANCE_BYTES = 1024 * 1024
SUMMARY_BYTES = 4 * 1024 * 1024
MAX_DEPTH = 32
MAX_ELEMENTS = 50000
MAX_ATTRIBUTES = 64
MAX_ATTRIBUTE_BYTES = 16384


def _reject(*_):
    raise ValueError('Unsupported build report structure')


class BuildReport:
    """Counts are diagnostic only. Only explicitly requested JUnit identities are retained."""

    def __init__(self, kind, *, wanted=(), limit=SUMMARY_BYTES):
        if kind not in ('junit', 'lint'):
            raise ValueError('Unsupported report kind')
        self.kind = kind
        self.wanted = frozenset(wanted)
        self.remaining = limit
        self.cases = {}
        self.counts = (dict(passed=0, failed=0, skipped=0) if kind == 'junit'
                       else dict(errors=0, warnings=0, other=0))
        self._stack = []
        self._elements = 0
        self._parser = expat.ParserCreate(namespace_separator='|')
        self._parser.StartElementHandler = self._start
        self._parser.EndElementHandler = self._end
        self._parser.StartDoctypeDeclHandler = _reject
        self._parser.EntityDeclHandler = _reject
        self._parser.ExternalEntityRefHandler = _reject

    def _start(self, tag, attrs):
        self._elements += 1
        if (self._elements > MAX_ELEMENTS or len(self._stack) >= MAX_DEPTH or len(tag) > 256
                or len(attrs) > MAX_ATTRIBUTES
                or sum(len(k.encode()) + len(v.encode()) for k, v in attrs.items()) > MAX_ATTRIBUTE_BYTES):
            _reject()
        parent = self._stack[-1] if self._stack else None
        if self.kind == 'lint':
            if parent is None and tag != 'issues':
                _reject()
            if tag == 'issue':
                if parent != 'issues':
                    _reject()
                severity = attrs.get('severity', '').casefold()
                bucket = 'errors' if severity in ('fatal', 'error') else 'warnings' if severity == 'warning' else 'other'
                self.counts[bucket] += 1
        elif tag in ('testsuites', 'testsuite'):
            if parent not in (None, 'testsuites', 'testsuite'):
                _reject()
        elif parent is None:
            _reject()
        elif tag == 'testcase':
            if parent != 'testsuite' or not attrs.get('name'):
                _reject()
            self._case = '.'.join(p for p in (attrs.get('classname'), attrs['name']) if p)
            self._status = 'PASSED'
        elif tag in ('failure', 'error', 'skipped'):
            if parent != 'testcase':
                _reject()
            if tag != 'skipped':
                self._status = 'FAILED'
            elif self._status != 'FAILED':
                self._status = 'SKIPPED'
        elif parent == 'testcase' and tag not in ('system-out', 'system-err', 'properties'):
            # Unknown result markers (including namespaced failures) cannot prove a pass.
            _reject()
        self._stack.append(tag)

    def _end(self, tag):
        self._stack.pop()
        if self.kind == 'junit' and tag == 'testcase':
            self.counts[self._status.lower()] += 1
            if self._case in self.wanted:
                self.cases[self._case] = 'UNAVAILABLE' if self._case in self.cases else self._status

    def feed(self, block, *, final=False):
        if self._parser is None:
            raise ValueError('Report parser already closed')
        self.remaining -= len(block)
        try:
            if self.remaining < 0:
                raise ValueError('Report byte limit exceeded')
            self._parser.Parse(block, final)
        except (expat.ExpatError, LookupError, ValueError) as error:
            self._parser = None
            raise ValueError('Invalid or over-budget build report') from error
        if final:
            self._parser = None

    def finish(self):
        self.feed(b'', final=True)
        return dict(kind=self.kind, state='PARSED', counts=self.counts)


def snapshot(stream, wanted, check):
    """Publish no evidence before validating EOF and hashing the exact original bytes."""
    parser = BuildReport('junit', wanted=wanted, limit=ACCEPTANCE_BYTES)
    digest = hashlib.sha256()
    while True:
        check()
        block = stream.read(min(BLOCK_BYTES, parser.remaining + 1))
        if not block:
            break
        digest.update(block)
        parser.feed(block)
    parser.finish()
    return dict(cases=parser.cases, sha256=digest.hexdigest())
