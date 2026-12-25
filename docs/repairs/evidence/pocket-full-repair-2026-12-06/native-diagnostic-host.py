"""Run native diagnostic classification against actual bounded production declarations."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument('--tools', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--baseline', help='Compile this committed classifier against the current regression tests')
args = parser.parse_args()
root = next(p for p in Path(__file__).resolve().parents if (p / 'AGENTS.md').is_file())
args.output.mkdir(parents=True, exist_ok=True)
generated = args.output / 'sources'
generated.mkdir(exist_ok=True)
sources = []
identities = []


def digest(value):
    return hashlib.sha256(value).hexdigest()


def retain(path, transform=None, description='Whole production source'):
    original = (root / path).read_bytes()
    if args.baseline and path.endswith('/DiagnosticClassification.kt'):
        original = subprocess.check_output(['git', 'show', args.baseline + ':' + path], cwd=root)
    compiled = original.decode() if transform is None else transform(original.decode())
    target = generated / Path(path).name
    target.write_text(compiled)
    sources.append(target)
    identities.append({'path': path, 'source_sha256': digest(original),
                       'compiled_sha256': digest(compiled.encode()), 'scope': description})


prefix = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/'
for name in ['DiagnosticClassification.kt', 'DiagnosticJson.kt', 'FrameJankPolicy.kt']:
    retain(prefix + name)
retain(prefix + 'StructuredDiagnosticEvent.kt',
       lambda code: code[:code.index('/**\n * This API accepts diagnostic metadata only.')],
       'Exact event DTO, constants and parseStructuredDiagnosticEvent; writer excluded')


def export_fields(code):
    imports = code[:code.index('private val eventIdPattern')]
    patterns = code[code.index('private val fieldPattern'):code.index('private val acceptanceSchemas')]
    method = code[code.index('internal fun diagnosticFields('):code.index('/** Historical incidents')]
    return imports + patterns + method


retain(prefix + 'StructuredDiagnosticExport.kt', export_fields,
       'Exact field parser and its constants; unrelated export/incident functions excluded')
retain(prefix + 'DiagnosticExecutionEvidence.kt',
       lambda code: 'package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.json.*\n' +
       next(line for line in code.splitlines() if line.startswith('internal fun JsonObject.diagnosticText(')) + '\n',
       'Exact diagnosticText scalar accessor; unrelated execution evidence excluded')
retain('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/NativeRuntimeDiagnosticClassificationTest.kt',
       description='Whole regression test class')

jars = sorted(args.tools.glob('*.jar'))
metadata = ET.parse(root / 'gradle/verification-metadata.xml')
ns = {'m': 'https://schema.gradle.org/dependency-verification'}
dependencies = []
for jar in jars:
    sha = digest(jar.read_bytes())
    allowed = {node.attrib['value'] for artifact in metadata.findall('.//m:artifact', ns)
               if artifact.attrib.get('name') == jar.name for node in artifact.findall('m:sha256', ns)}
    if sha not in allowed:
        raise SystemExit('Dependency missing verified checksum: ' + jar.name)
    dependencies.append({'name': jar.name, 'sha256': sha})
classpath = ':'.join(map(str, jars))
compiled = subprocess.run([
    'java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
    '-d', str(args.output / 'tests.jar'), *map(str, sources)
], capture_output=True, text=True)
(args.output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
print(compiled.stdout + compiled.stderr, end='')
compiled.check_returncode()
tested = subprocess.run([
    'java', '-Xmx128m', '-cp', str(args.output / 'tests.jar') + ':' + classpath,
    'org.junit.runner.JUnitCore',
    'dev.chungjungsoo.gptmobile.data.diagnostics.NativeRuntimeDiagnosticClassificationTest'
], capture_output=True, text=True)
log = tested.stdout + tested.stderr
(args.output / 'junit.log').write_text(log)
print(log, end='')
receipt = {
    'schema': 'gptmobile.native-diagnostic-host.v1',
    'head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
    'classifier_baseline': args.baseline,
    'harness_sha256': digest(Path(__file__).read_bytes()),
    'sources': identities, 'dependencies': dependencies,
    'compile_exit': compiled.returncode, 'test_exit': tested.returncode,
    'test_log_sha256': digest(log.encode()),
    'scope': 'Five complete JVM regressions against the whole production classifier and exact production parser declarations; no behavior stubs.',
    'limits': ['Does not execute native vendor drivers, Android logcat capture, full export serialization, or device recognition.']
}
(args.output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(tested.returncode)
