#!/usr/bin/env python3
"""Verify the fixed isolated Debug unit-compiler budget without changing production."""
import argparse
import sys
import time

import check_android_compile_memory as production_memory

HEAP_MIB, METASPACE_MIB, RESERVE_MIB = 6144, 768, 2048
REQUIRED_BYTES = (HEAP_MIB + METASPACE_MIB + RESERVE_MIB) * production_memory.MIB


def observe(reader=production_memory.read_text):
    # Reuse the bounded RAM and complete visible cgroup observations.
    # Check the unit budget independently; unknown observations cannot admit it.
    receipt = production_memory.observe(reader)
    known = receipt['status'] in ('SUFFICIENT', 'INSUFFICIENT')
    receipt.update(heapMiB=HEAP_MIB, metaspaceMiB=METASPACE_MIB,
                   reserveMiB=RESERVE_MIB, requiredBytes=REQUIRED_BYTES)
    receipt['status'] = ('SUFFICIENT' if receipt['availableBytes'] >= REQUIRED_BYTES else 'INSUFFICIENT') if known else 'UNKNOWN'
    return receipt


def main(argv=None, observer=None, now=time.monotonic, sleep=time.sleep):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--wait-seconds', type=int, default=0, metavar='0..30',
                        help='Bounded admission wait after successful isolated production compilation; default is one observation.')
    args = parser.parse_args(argv)
    if not 0 <= args.wait_seconds <= production_memory.MAX_ADMISSION_WAIT_SECONDS:
        parser.error('--wait-seconds must be between 0 and 30')
    # Keep the unit budget independent. Reobserve only an explicitly opted-in
    # compiler handoff; unknown resources still refuse admission immediately.
    if not production_memory.admit(args.wait_seconds, observer=observe if observer is None else observer,
                                   now=now, sleep=sleep):
        print('Isolated Debug unit compilation requires 8960 MiB of verified RAM/cgroup headroom; swap is excluded. No compilation or retry was started.', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
