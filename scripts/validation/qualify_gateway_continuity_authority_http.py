"""Run the bundled Continue/repository-authority HTTP qualifier from a checkout."""
from pathlib import Path
import sys


sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'gateway'))
from benchmarks.continuity_authority_qualification import main


if __name__ == '__main__':
    sys.exit(main())
