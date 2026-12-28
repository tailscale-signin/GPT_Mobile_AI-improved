"""Build producer tests with compiled and executed generated Java, plus report freshness."""
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from build_jvm_call_index import add_runtime_coverage, create, generated_sources, git_blob
from collect_app_audit_qualification import MAX_COVERAGE_REPORT_BYTES
from v14.code_graph.jvm_impact import Index
from v14.code_graph.jvm_index_wire import decode_index, encode_index


class RealGeneratedSourceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        asm = os.getenv('JVM_GRAPH_ASM')
        if not asm or not shutil.which('java'):
            raise unittest.SkipTest('Set JVM_GRAPH_ASM for the real generated-class fixture')
        cls.asm = Path(asm)

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.execute('git', 'init', '-q')
        self.sources = {
            'src/Main.java': 'package demo;\npublic class Main {\n public static void main(String[] args) {\n  try {Generated.fail();} catch (RuntimeException error) {error.printStackTrace();}\n }\n}\n',
            'schema.json': '{"message": "generated-observation"}\n',
            'build.gradle.kts': '// Fixture build definition\n',
            'generator.py': 'import json\nfrom pathlib import Path\nm=json.loads(Path("schema.json").read_text())["message"]\np=Path("build/generated/demo/Generated.java")\np.parent.mkdir(parents=True,exist_ok=True)\np.write_text("package demo;\\npublic class Generated {\\n public static void fail() {\\n  throw new RuntimeException(\\\""+m+"\\\");\\n }\\n}\\n")\n'
        }
        for path, text in self.sources.items():
            target = self.root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text)
        self.execute('git', 'add', 'src', 'schema.json', 'build.gradle.kts', 'generator.py')
        self.execute('git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-qm', 'generation fixture')
        self.execute(sys.executable, 'generator.py')
        self.generated = 'build/generated/demo/Generated.java'
        self.classes = self.root / 'classes'
        self.execute('java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-g', '-d', str(self.classes),
                 'src/Main.java', self.generated)
        self.manifest = self.root / 'origins.json'
        self.manifest.write_text(json.dumps({'schema': 1, 'tasks': [{
            'task': ':generateFixture', 'task_type': 'fixture.GenerateSource',
            'inputs': ['generator.py', 'schema.json'], 'outputs': ['build/generated']}]}))
        self.index = create(self.root, [self.classes], self.asm, generation_manifest=self.manifest)
        self.snapshot = {'manifest': {path: {'sha': git_blob(text.encode())} for path, text in self.sources.items()}}
        self.started = self.root / 'started.txt'
        self.time = datetime.now(timezone.utc).replace(microsecond=0)
        self.started.write_text(self.time.isoformat())
        self.report = self.root / 'coverage.xml'
        self.report.write_text(self.report_text())

    def execute(self, *command):
        return subprocess.run(command, cwd=self.root, check=True, capture_output=True, text=True)

    def report_text(self, session=None):
        start = int(self.time.timestamp() * 1000) if session is None else session
        return ('<?xml version="1.0"?><!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">'
                f'<report name="fixture"><sessioninfo id="host" start="{start}" dump="{start + 1000}"/>'
                '<package name="demo"><class name="demo/Generated" sourcefilename="Generated.java"/>'
                '<sourcefile name="Generated.java"><line nr="4" mi="0" ci="5" mb="0" cb="0"/>'
                '</sourcefile></package></report>')

    def test_actual_generated_class_execution_maps_to_compiler_line_and_build_inputs(self):
        observed = self.execute('java', '-cp', str(self.classes), 'demo.Main').stderr
        self.assertIn('generated-observation', observed)
        index = Index(self.index, self.snapshot)
        result = index.diagnose(observed, 20)
        frame = result['frames'][0]
        self.assertEqual('COMPILER_LINE_MAPPING', frame['status'])
        method = frame['methods'][0]
        self.assertEqual('demo/Generated.fail()V', method['symbol'])
        self.assertEqual(4, method['observed_line'])
        self.assertEqual(self.generated, method['path'])
        self.assertEqual(':generateFixture', method['generated_origin']['task'])
        self.assertEqual(set(self.sources) - {'src/Main.java'}, {row[0] for row in method['generated_origin']['inputs']})
        self.assertEqual('CALLER_SUPPLIED_UNVERIFIED', result['input_observation'])
        self.assertEqual('NOT_OBSERVED', result['runtime_coverage']['status'])

    def test_runtime_report_maps_generated_execution_to_the_exact_compiled_revision(self):
        add_runtime_coverage(self.index, self.report, self.started, self.root)
        index = Index(self.index, self.snapshot)
        measured = index.runtime([self.generated], 10)
        self.assertEqual('OBSERVED_SOURCE_LINES', measured['status'])
        self.assertEqual(['demo/Generated.fail()V'], measured['lines'][0]['compiler_methods'])
        self.assertEqual(5, measured['lines'][0]['executed_instructions'])
        self.assertEqual(self.index['commit_sha'], self.index['runtime_coverage']['source_sha'])
        self.assertEqual('UNOBSERVED', measured['runtime_receiver'])

    def test_whole_app_report_uses_the_shared_coverage_limit(self):
        # The full application report passed 64 MiB on 28 December 2026.
        with self.report.open('ab') as aggregate:
            for _ in range(65):
                aggregate.write(b' ' * (1024 * 1024))
        add_runtime_coverage(self.index, self.report, self.started, self.root)
        self.assertEqual(1, len(self.index.pop('runtime_coverage')['lines']))
        with self.report.open('r+b') as oversized:
            oversized.truncate(MAX_COVERAGE_REPORT_BYTES + 1)
        with self.assertRaisesRegex(ValueError, 'exceeds its bound'):
            add_runtime_coverage(self.index, self.report, self.started, self.root)
        self.assertNotIn('runtime_coverage', self.index)

    def test_compact_artifact_retains_generated_origins_and_runtime_augmentation(self):
        compact = decode_index(json.loads(json.dumps(encode_index(self.index))))
        self.assertEqual(self.index, compact)
        add_runtime_coverage(compact, self.report, self.started, self.root)
        add_runtime_coverage(self.index, self.report, self.started, self.root)
        wire = json.loads(json.dumps(encode_index(compact)))
        self.assertEqual(self.index, decode_index(wire))
        for key in ('commit_sha', 'analyzed_sha', 'tree_sha', 'run_id', 'run_attempt',
                    'compiled_class_files', 'generated_origins', 'generation_tasks', 'runtime_coverage'):
            self.assertEqual(self.index[key], wire[key])
        original, actual = Index(self.index, self.snapshot), Index(wire, self.snapshot)
        self.assertEqual(original.runtime([self.generated], 10), actual.runtime([self.generated], 10))
        observed = self.execute('java', '-cp', str(self.classes), 'demo.Main').stderr
        self.assertEqual(original.diagnose(observed, 20), actual.diagnose(observed, 20))

    def test_same_commit_compiler_output_change_cannot_reuse_earlier_runtime_mapping(self):
        bytecode = self.classes / 'demo/Generated.class'
        bytecode.write_bytes(bytecode.read_bytes() + b'changed-after-index')
        with self.assertRaisesRegex(ValueError, 'Compiler output changed'):
            add_runtime_coverage(self.index, self.report, self.started, self.root)
        self.assertNotIn('runtime_coverage', self.index)

    def test_real_jacoco_execution_is_mapped_without_inventing_runtime_receivers(self):
        agent, cli = os.getenv('JVM_GRAPH_JACOCO_AGENT'), os.getenv('JVM_GRAPH_JACOCO_CLI')
        if not agent or not cli:
            self.skipTest('Set JVM_GRAPH_JACOCO_AGENT and JVM_GRAPH_JACOCO_CLI for measured coverage')
        execution = self.root / 'runtime.exec'
        self.execute('java', f'-javaagent:{agent}=destfile={execution}', '-cp', str(self.classes), 'demo.Main')
        self.execute('java', '-jar', cli, 'report', str(execution), '--classfiles', str(self.classes),
                     '--sourcefiles', str(self.root / 'src'), '--sourcefiles', str(self.root / 'build/generated'),
                     '--xml', str(self.report))
        add_runtime_coverage(self.index, self.report, self.started, self.root)
        measured = Index(self.index, self.snapshot).runtime([self.generated], 10)
        observed = next(row for row in measured['lines'] if row['line'] == 4)
        self.assertGreater(observed['executed_instructions'], 0)
        self.assertEqual(['demo/Generated.fail()V'], observed['compiler_methods'])
        self.assertEqual('UNOBSERVED', measured['runtime_receiver'])

    def test_changed_generation_input_cannot_be_reattributed_to_committed_source(self):
        (self.root / 'schema.json').write_text('{"message":"changed"}')
        with self.assertRaisesRegex(ValueError, 'Generator input differs'):
            create(self.root, [self.classes], self.asm, generation_manifest=self.manifest)

    def test_missing_generator_receipt_keeps_generated_methods_unavailable(self):
        index = create(self.root, [self.classes], self.asm)
        self.assertNotIn('demo/Generated.fail()V', [row[0] for row in index['methods']])
        self.assertEqual('NOT_CAPTURED', index['generation_coverage']['status'])

    def test_duplicate_generator_output_ownership_is_excluded(self):
        data = json.loads(self.manifest.read_text())
        data['tasks'].append(dict(data['tasks'][0], task=':differentGenerator'))
        self.manifest.write_text(json.dumps(data))
        index = create(self.root, [self.classes], self.asm, generation_manifest=self.manifest)
        self.assertEqual(1, index['generation_coverage']['ambiguous_outputs'])
        self.assertNotIn('demo/Generated.fail()V', [row[0] for row in index['methods']])

    def test_stale_session_or_report_and_duplicate_or_out_of_range_lines_are_rejected(self):
        invalid = [self.report_text(session=0), self.report_text().replace('nr="4"', 'nr="1000"'),
                   self.report_text(session=int(self.time.timestamp() * 1000) + 100000),
                   self.report_text().replace('</sourcefile>', '<line nr="4" ci="1"/></sourcefile>'),
                   self.report_text().replace('<sessioninfo', '<other')]
        for text in invalid:
            with self.subTest(text=text):
                self.report.write_text(text)
                with self.assertRaises(ValueError):
                    add_runtime_coverage(self.index, self.report, self.started, self.root)
                self.assertNotIn('runtime_coverage', self.index)
        self.report.write_text(self.report_text())
        os.utime(self.report, (0, 0))
        with self.assertRaisesRegex(ValueError, 'stale'):
            add_runtime_coverage(self.index, self.report, self.started, self.root)


class GeneratorPathBoundaryTest(unittest.TestCase):
    def test_generation_manifest_cannot_read_symlinked_or_escaping_outputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            (repo / 'build').mkdir()
            (repo / 'build.gradle.kts').write_text('build')
            tracked = {'build.gradle.kts': git_blob(b'build')}
            manifest = repo / 'origins.json'
            for path in ['../outside', '/tmp/outside', 'build/../private', 'build\\private']:
                with self.subTest(path=path):
                    manifest.write_text(json.dumps({'schema': 1, 'tasks': [{'task': ':generate',
                        'task_type': 'fixture.Generate', 'inputs': [], 'outputs': [path]}]}))
                    with self.assertRaisesRegex(ValueError, 'provenance'):
                        generated_sources(repo, manifest, tracked)
            (repo / 'private').mkdir()
            (repo / 'private/Hidden.java').write_text('class Hidden {}')
            (repo / 'build/link').symlink_to(repo / 'private', target_is_directory=True)
            manifest.write_text(json.dumps({'schema': 1, 'tasks': [{'task': ':generate',
                'task_type': 'fixture.Generate', 'inputs': [], 'outputs': ['build/link']}]}))
            with self.assertRaisesRegex(ValueError, 'symlink'):
                generated_sources(repo, manifest, tracked)


if __name__ == '__main__':
    unittest.main()
