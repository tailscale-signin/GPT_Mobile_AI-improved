#!/usr/bin/env python3
"""Compile the exact repaired test projection against execute's actual return type.

This is a type-boundary control, not Ktor or whole-client integration. The client
port exposes the production execute signature and returns fixed projected JSON.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def digest(data):
    return hashlib.sha256(data).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--tools', required=True, type=Path)
parser.add_argument('--output', required=True, type=Path)
parser.add_argument('--baseline', help='Use the exact test file at this revision')
args = parser.parse_args()
root = next(p for p in Path(__file__).resolve().parents if (p / 'AGENTS.md').is_file())
args.output.mkdir(parents=True, exist_ok=True)
test_path = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClientTest.kt'
client_path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt'
test = (subprocess.check_output(['git', 'show', args.baseline + ':' + test_path], cwd=root).decode()
        if args.baseline else (root / test_path).read_text())
client = (root / client_path).read_text()
signature = next(line.strip() for line in client.splitlines() if line.strip().startswith('suspend fun execute('))
assert signature == 'suspend fun execute(action: String, args: JsonObject): JsonElement {'
start = test.index('            val result = GitHubWorkspaceClient("token", http, conditionalReads = false).execute(')
end = test.index('            val tool = ', start)
snippet = test[start:end]
source = '''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

// Explicit transport port. Only the actual declared execute type is under test.
private class GitHubWorkspaceClient(token: String, http: Any, conditionalReads: Boolean) {
    SIGNATURE
        assertEquals("list_open_pull_requests", action)
        assertEquals(JsonPrimitive("o"), args["owner"])
        assertEquals(JsonPrimitive("r"), args["repo"])
        return Json.parseToJsonElement("""{"items":[{"created_at":"2026-12-01T10:00:00Z"},{"created_at":"2026-12-05T10:00:00Z"}],"has_more":false}""")
    }
}
class GitHubJsonResultHostTest {
    @Test fun exactTestProjectionUsesDeclaredClientReturnType() = runBlocking {
        val http = Any()
SNIPPET
    }
}
'''.replace('SIGNATURE', signature).replace('SNIPPET', snippet)
path = args.output / 'GitHubJsonResultHostTest.kt'
path.write_text(source)
jars = sorted(args.tools.glob('*.jar'))
metadata = ET.parse(root / 'gradle/verification-metadata.xml')
ns = {'m': 'https://schema.gradle.org/dependency-verification'}
dependencies = {}
for jar in jars:
    sha = digest(jar.read_bytes())
    approved = {n.attrib['value'] for a in metadata.findall('.//m:artifact', ns)
                if a.attrib.get('name') == jar.name for n in a.findall('m:sha256', ns)}
    if sha not in approved:
        raise SystemExit('Unverified dependency: ' + jar.name)
    dependencies[jar.name] = sha
classpath = ':'.join(map(str, jars))
compiled = subprocess.run(['java', '-Xmx512m', '-cp', classpath,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-jvm-target', '17', '-classpath', classpath, '-d', str(args.output / 'tests.jar'), str(path)],
    text=True, capture_output=True)
(args.output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
tested = None
if compiled.returncode == 0:
    tested = subprocess.run(['java', '-Xmx128m', '-cp', str(args.output / 'tests.jar') + ':' + classpath,
        'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.github.GitHubJsonResultHostTest'],
        text=True, capture_output=True)
    (args.output / 'tests.log').write_text(tested.stdout + tested.stderr)
receipt = {
    'scope': 'Exact JSON-access region of the committed Android test and actual execute signature; fixed transport port. No Ktor, whole-client, planner, HTTP or Android execution claim.',
    'head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'test_revision': args.baseline,
    'source_sha256': {client_path: digest(client.encode()), test_path: digest(test.encode())},
    'test_slice_sha256': digest(snippet.encode()), 'signature': signature,
    'harness_sha256': digest(Path(__file__).read_bytes()), 'compiled_source_sha256': digest(source.encode()),
    'dependencies': dependencies, 'compile_exit': compiled.returncode,
    'test_exit': None if tested is None else tested.returncode
}
(args.output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(json.dumps({'compile_exit': compiled.returncode, 'test_exit': receipt['test_exit']}))
print(compiled.stdout + compiled.stderr if compiled.returncode else tested.stdout + tested.stderr)
raise SystemExit(compiled.returncode if compiled.returncode else tested.returncode)
