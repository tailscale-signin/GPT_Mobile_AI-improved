"""Retain bounded build products from the current disposable checkout."""
import hashlib
from itertools import islice

from v14 import build_reports
from v14.engineering_artifacts import CHUNK
from v14.execution_binding import ExecutionBindingError

ANDROID_OUTPUTS = ('app/build/outputs/apk/debug/*.apk', 'app/build/test-results/testDebugUnitTest/TEST-*.xml',
                   'app/build/reports/lint-results-debug.xml')
PART_BYTES = 16 * 1024 * 1024


def patterns(policy):
    if (policy.get('prepared_environment') or {}).get('profile') == 'Android / Kotlin':
        return ANDROID_OUTPUTS
    return ()


def files(root, names):
    observed = {}
    for pattern in names:
        for path in islice(root.glob(pattern), 512):
            if (path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(root.resolve())
                    or any((root / parent).is_symlink() for parent in path.relative_to(root).parents)):
                continue
            stat = path.stat()
            observed[path.relative_to(root).as_posix()] = (stat.st_size, stat.st_mtime_ns)
            if len(observed) >= 256:
                return observed
    return observed


def capture(root, names, baseline, store, *, check=None):
    observed = files(root, names)
    result = []
    for relative in sorted(observed, key=lambda path: (not path.endswith('.apk'),path)):
        size, _ = observed[relative]
        if not size or observed[relative] == baseline.get(relative):
            continue
        item = {'path':relative, 'bytes':size}
        result.append(item)
        if len(result) > 32:
            item.update(state='OMITTED', reason='OUTPUT_COUNT_LIMIT')
            break
        if size > 192 * 1024 * 1024:
            item.update(state='OMITTED', reason='OUTPUT_SIZE_LIMIT')
            continue
        digest = hashlib.sha256()
        parts = []
        kind = None
        if relative.endswith('.xml'):
            kind = 'lint' if relative.endswith('lint-results-debug.xml') else 'junit'
        parser = build_reports.BuildReport(kind) if kind and size <= build_reports.SUMMARY_BYTES else None
        summary = dict(kind=kind, state='SIZE_LIMIT') if kind else None
        try:
            with (root / relative).open('rb') as raw:
                left = size
                while left:
                    amount = min(left, PART_BYTES)
                    def blocks():
                        nonlocal parser, summary
                        remaining = amount
                        while remaining:
                            if check:
                                check()
                            block = raw.read(min(CHUNK, remaining))
                            if not block:
                                raise ValueError('The produced artifact changed during collection')
                            remaining -= len(block)
                            digest.update(block)
                            if parser:
                                try:
                                    parser.feed(block)
                                except ValueError:
                                    parser = None
                                    summary = dict(kind=kind, state='UNAVAILABLE')
                            yield block
                    parts.append(store(blocks()))
                    left -= amount
                if raw.read(1):
                    raise ValueError('The produced artifact changed during collection')
            if parser:
                try:
                    summary = parser.finish()
                except ValueError:
                    summary = dict(kind=kind, state='UNAVAILABLE')
            if summary:
                item['report_summary'] = summary
            item.update(state='RETAINED', sha256=digest.hexdigest(), parts=parts)
        except (InterruptedError, TimeoutError):
            raise
        except (OSError, ValueError, ExecutionBindingError) as error:
            item.update(state='UNAVAILABLE', reason=getattr(error, 'code', type(error).__name__))
    return result
