"""Execute the Python host cases whose tested sources still match the Gateway 20 ledger."""
import hashlib
import importlib
import json
import sys
import unittest
from pathlib import Path

from check_gateway_generation import LEDGER, ROOT, validate


def replay(document):
    validate(document, ROOT)
    hashes = {}
    suites = {}
    historical = 0
    other_runtimes = 0
    for receipt in document['host_evidence'].values():
        for path in receipt['sha256']:
            if path not in hashes:
                hashes[path] = hashlib.sha256((ROOT / path).read_bytes()).hexdigest()
        if any(hashes[path] != digest for path, digest in receipt['sha256'].items()):
            historical += 1
            continue
        path = ROOT / receipt['test']
        if path.suffix != '.py':
            other_runtimes += 1
            continue
        suites.setdefault(path, set()).add(receipt['case'])

    tests = unittest.TestSuite()
    # Direct script execution starts with scripts/ on sys.path. The
    # authentication fixtures also import their repository-root package.
    sys.path.insert(0, str(ROOT))
    sys.path.insert(0, str(ROOT / 'gateway'))
    for path, cases in sorted(suites.items()):
        # Legacy suites import sibling fixtures by their module names.
        sys.path.insert(0, str(path.parent))
        try:
            module = importlib.import_module(path.stem)
            if path.resolve() != Path(module.__file__).resolve():
                raise ValueError(f'Expected test module at {path}')
            classes = [cls for cls in vars(module).values() if isinstance(cls, type)
                       and issubclass(cls, unittest.TestCase) and cls.__module__ == module.__name__]
            for case in sorted(cases):
                owners = [cls for cls in classes if case in vars(cls)]
                if len(owners) != 1:
                    raise ValueError(f'{path.name}: expected one unittest owner for {case}')
                tests.addTest(owners[0](case))
        finally:
            sys.path.pop(0)
    expected = tests.countTestCases()
    if not expected:
        raise ValueError('No current Python host cases selected')
    result = unittest.TextTestRunner(verbosity=2).run(tests)
    print(f'{result.testsRun}/{expected} selected Python cases ran. '
          f'{historical} historical receipts and {other_runtimes} receipts for other runtimes.')
    return (result.wasSuccessful() and result.testsRun == expected and not result.skipped
            and not result.expectedFailures)


if __name__ == '__main__':
    sys.exit(0 if replay(json.loads(LEDGER.read_text())) else 1)
