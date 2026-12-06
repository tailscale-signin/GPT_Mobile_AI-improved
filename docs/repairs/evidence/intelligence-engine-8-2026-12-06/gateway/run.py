"""Run the existing Gateway synchronization behavior suite with provided pinned dependencies."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[5])
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root = args.repo.resolve()
args.out.mkdir(parents=True, exist_ok=True)
environment = os.environ.copy()
environment['PYTHONPATH'] = str(args.dependencies.resolve()) + os.pathsep + str(root / 'gateway')
command = ['python', '-m', 'unittest', 'discover', '-s', 'gateway/tests', '-p', 'test_gateway_repository_index_sync.py', '-q']
run = subprocess.run(command, cwd=root, env=environment, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
(args.out / 'tests.log').write_text(run.stdout)
count = re.search(r'Ran (\d+) tests', run.stdout)
paths = ['gateway/v14/code_graph/sync.py', 'gateway/tests/test_gateway_repository_index_sync.py', 'gateway/tests/test_gateway_v14_code_graph.py']
receipt = {'scope': 'Real Gateway repository-index synchronization and inherited graph-service tests with local fixture storage; no live server/device qualification.', 'exit_code': run.returncode, 'tests': int(count[1]) if count else None, 'command': command, 'sources': [{'path': path, 'sha256': hashlib.sha256((root / path).read_bytes()).hexdigest()} for path in paths]}
(args.out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(run.stdout)
raise SystemExit(run.returncode)
