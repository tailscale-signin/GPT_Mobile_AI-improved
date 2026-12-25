"""Integration against real javac/kotlinc output; set JVM_GRAPH_ASM to Gradle's asm-N.jar."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from build_jvm_call_index import create, write_index
from v14.code_graph.jvm_impact import Index
from v14.code_graph.jvm_index_wire import decode_index, encode_index


def compiler_tools():
    asm = os.getenv('JVM_GRAPH_ASM')
    kotlin_cp = os.getenv('JVM_GRAPH_KOTLIN_CLASSPATH')
    if asm and not kotlin_cp and list(Path(asm).parent.glob('kotlin-compiler-embeddable-*.jar')):
        kotlin_cp = str(Path(asm).parent)
    kotlin = shutil.which('kotlinc')
    if not asm or not (kotlin or kotlin_cp):
        raise unittest.SkipTest('Set JVM_GRAPH_ASM and provide kotlinc or JVM_GRAPH_KOTLIN_CLASSPATH for the real compiler fixture')
    return Path(asm), kotlin, kotlin_cp


def compile_kotlin(run, classes, files, kotlin, kotlin_cp):
    if not kotlin_cp:
        run(kotlin, '-classpath', str(classes), '-d', str(classes), *files)
        return
    root = Path(kotlin_cp)
    compilers = list(root.glob('kotlin-compiler-embeddable-*.jar'))
    if len(compilers) != 1:
        raise ValueError('Select exactly one Kotlin compiler for the JVM fixture')
    compiler = compilers[0]
    version = compiler.name.removeprefix('kotlin-compiler-embeddable-').removesuffix('.jar')
    stdlib = root / ('kotlin-stdlib-' + version + '.jar')
    if not stdlib.is_file():
        raise ValueError('The JVM fixture needs the selected Kotlin compiler standard library')
    # Do not let an unrelated fat jar (for example ktlint) silently supply an
    # older Kotlin compiler before the explicitly selected compiler artifact.
    dependencies = [p for p in root.glob('*.jar') if p.name.startswith((
        'kotlin-stdlib-', 'kotlin-script-runtime-', 'kotlin-reflect-', 'kotlin-daemon-embeddable-',
        'kotlinx-coroutines-core-jvm-', 'annotations-', 'trove4j-'))]
    jars = os.pathsep.join(str(p) for p in [compiler, *sorted(dependencies)])
    run('java', '-Xmx512m', '-cp', jars, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
        '-classpath', os.pathsep.join((str(classes), str(stdlib))), '-d', str(classes), *files)


class IndexWriterTest(unittest.TestCase):
    def test_size_boundary_publishes_only_complete_indexes(self):
        data = {'schema': 1, 'methods': [['example/Api.call()V', 0, 1, 'a' * 64]]}
        wire = json.dumps(data, separators=(',', ':')).encode()
        with tempfile.TemporaryDirectory() as root:
            target = Path(root) / 'nested' / 'jvm-call-index.json'
            with patch('build_jvm_call_index.JSON_LIMIT', len(wire)):
                self.assertEqual(len(wire), write_index(data, target))
                self.assertEqual(wire, target.read_bytes())
                with self.assertRaisesRegex(ValueError, 'Gateway limit'):
                    write_index(dict(data, extra='one byte over is enough'), target)
            self.assertEqual(wire, target.read_bytes())
            self.assertEqual([target], list(target.parent.iterdir()))


class RealCompilerTest(unittest.TestCase):
    def test_extraction_byte_budget_stops_producer_before_overrun(self):
        asm = os.getenv('JVM_GRAPH_ASM')
        if not asm:
            self.skipTest('Set JVM_GRAPH_ASM for the real compiler fixture')
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / 'Api.java'
            source.write_text('public class Api { public int value() {return 42;} }\n')
            subprocess.run(['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main',
                            '-g', '-d', str(root), str(source)], check=True)
            reader = Path(__file__).resolve().parents[1] / 'jvm/CompilerCalls.java'

            def extract(limit=None):
                command = ['java', '-Xmx512m']
                if limit is not None:
                    command.append(f'-Dcompiler.calls.maxOutputBytes={limit}')
                command.extend(['--class-path', str(Path(asm).resolve()), str(reader), str(root)])
                return subprocess.run(command, capture_output=True, timeout=180)

            baseline = extract()
            self.assertEqual(0, baseline.returncode, baseline.stderr)
            self.assertIn(b'Api.value()I', baseline.stdout)
            size = len(baseline.stdout)
            exact = extract(size)
            self.assertEqual(0, exact.returncode, exact.stderr)
            self.assertEqual(baseline.stdout, exact.stdout)
            for limit in (1, size - 1):
                with self.subTest(limit=limit):
                    rejected = extract(limit)
                    self.assertNotEqual(0, rejected.returncode)
                    self.assertLessEqual(len(rejected.stdout), limit)
                    self.assertIn(b'exceeds the extraction budget', rejected.stderr)
            for limit in (0, 512 * 1024 * 1024 + 1):
                with self.subTest(invalid=limit):
                    rejected = extract(limit)
                    self.assertNotEqual(0, rejected.returncode)
                    self.assertEqual(b'', rejected.stdout)
                    self.assertIn(b'Invalid compiled call extraction budget', rejected.stderr)

    def test_mixed_language_overload_call_chain_and_body_only_edit(self):
        asm, kotlin, kotlin_cp = compiler_tools()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def run(*args):
                subprocess.run(args, cwd=root, check=True, stdout=subprocess.PIPE)
            def commit():
                run('git', 'add', 'Api.java', 'Client.kt', 'ClientTest.kt')
                run('git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-qm', 'source')
            run('git', 'init', '-q')
            java_file = root / 'Api.java'
            java_file.write_text('package example;\npublic class Api {\n public static int send(int value) {return value + 1;}\n public static int send(String value) {return 2;}\n}\n')
            (root / 'Client.kt').write_text('package example\nfun relay() = Api.send(3)\n')
            (root / 'ClientTest.kt').write_text('package example\nfun checkRelay() = check(relay() == 4)\n')
            commit()
            classes = root / 'classes'
            classes.mkdir()
            javac = ['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-g', '-d', str(classes), str(java_file)]
            run(*javac)
            compile_kotlin(run, classes, ['Client.kt', 'ClientTest.kt'], kotlin, kotlin_cp)
            before = create(root, [classes], asm)
            methods = {method[0]: i for i, method in enumerate(before['methods'])}
            integer, string = 'example/Api.send(I)I', 'example/Api.send(Ljava/lang/String;)I'
            relay, test = 'example/ClientKt.relay()I', 'example/ClientTestKt.checkRelay()V'
            edges = {tuple(call) for call in before['calls']}
            self.assertIn((methods[relay], methods[integer], 2), edges)
            self.assertNotIn((methods[relay], methods[string], 2), edges)
            self.assertIn((methods[test], methods[relay], 2), edges)
            java_file.write_text(java_file.read_text().replace('value + 1', 'value + 2').replace('public class', '\npublic class'))
            with self.assertRaisesRegex(ValueError, 'differs'):
                create(root, [classes], Path(asm))
            commit()
            run(*javac)
            after = create(root, [classes], Path(asm), requested=before['commit_sha'])
            self.assertNotEqual(before['commit_sha'], after['commit_sha'])
            changed = [new[0] for old, new in zip(before['methods'], after['methods']) if old[3] != new[3]]
            self.assertEqual([integer], changed)


class RealHierarchyCompilerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        asm, kotlin, kotlin_cp = compiler_tools()
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        root = Path(temporary.name)
        sources = {
            'Api.java': 'package example;\npublic interface Api { int send(int value); default int ping() {return 7;} }\n',
            'Base.java': '''package example;
public class Base implements Api {
 public int send(int value) {return value + 1;}
 public static int staticSend(int value) {return value + 2;}
 private int hidden() {return 3;}
 public int useHidden() {return hidden();}
 public final int fixed() {return 4;}
 public int inherited() {return 41;}
}
''',
            'JavaChild.java': '''package example;
public class JavaChild extends Base {
 public int send(int value) {return value + 2;}
 public int send(String value) {return 0;}
 public int hidden() {return 99;}
 public static int staticSend(int value) {return value + 3;}
 public int superSend() {return super.send(1);}
}
''',
            'Inherited.java': 'package example;\npublic class Inherited extends Base {}\n',
            'AlternateBase.java': 'package example;\npublic class AlternateBase { public int inherited() {return 43;} }\n',
            'PlainBase.java': 'package example;\npublic class PlainBase { public int send(int value) {return value;} }\n',
            'InheritedImpl.java': 'package example;\npublic class InheritedImpl extends PlainBase implements Api {}\n',
            'Generic.java': 'package example;\npublic interface Generic<T> { T value(); }\n',
            'StringApi.java': 'package example;\npublic class StringApi implements Generic<String> {public String value() {return "ok";} }\n',
            'p/PackageBase.java': 'package p;\npublic class PackageBase { int packageValue() {return 1;} }\n',
            'p/PackageBridge.java': 'package p;\npublic class PackageBridge extends PackageBase { public int packageValue() {return 2;} }\n',
            'p/PackageCaller.java': 'package p;\npublic class PackageCaller { public static int relay(PackageBase value) {return value.packageValue();} }\n',
            'q/PackageChild.java': 'package q;\npublic class PackageChild extends p.PackageBridge { public int packageValue() {return 3;} }\n',
            'q/UnrelatedChild.java': 'package q;\npublic class UnrelatedChild extends p.PackageBase { public int packageValue() {return 4;} }\n',
            'q/PlainInherited.java': 'package q;\npublic class PlainInherited extends p.PackageBase {}\n',
            'Client.kt': '''package example
class KotlinChild : Base() { override fun send(value: Int) = value + 3 }
fun relay(api: Api) = api.send(1)
fun inherited(child: Inherited) = child.inherited()
fun staticRelay() = JavaChild.staticSend(1)
fun hiddenRelay(base: Base) = base.useHidden()
fun finalRelay(base: Base) = base.fixed()
fun defaultRelay(api: Api) = api.ping()
fun genericRelay(value: Generic<String>) = value.value()
private fun unused(n: Int): Int = if (n == 0) 0 else unused(n - 1)
''',
            'HierarchyTest.kt': '''package example
fun apiTest() = check(relay(KotlinChild()) == 4)
fun inheritedTest() = check(inherited(Inherited()) == 41)
fun genericTest() = check(genericRelay(StringApi()) == "ok")
fun defaultTest() = check(defaultRelay(KotlinChild()) == 7)
fun packageTest() = check(p.PackageCaller.relay(q.PackageChild()) == 3)
''',
        }
        def run(*args):
            subprocess.run(args, cwd=root, check=True, stdout=subprocess.PIPE)
        java, kotlin_files = [], []
        for name, content in sources.items():
            path = root / ('src/test/' if name.endswith('Test.kt') else 'src/main/') / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
            (java if name.endswith('.java') else kotlin_files).append(str(path))
        run('git', 'init', '-q')
        run('git', 'add', 'src')
        run('git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-qm', 'compiler hierarchy')
        classes = root / 'classes'
        classes.mkdir()
        run('java', '-Xmx512m', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-g', '-d', str(classes), *java)
        compile_kotlin(run, classes, kotlin_files, kotlin, kotlin_cp)
        cls.data = create(root, [classes], asm)
        cls.snapshot = {'manifest': {path: {'sha': blob} for path, blob, _ in cls.data['files']}}
        cls.root, cls.classes, cls.asm = root, classes, asm
        cls.run_compiler = staticmethod(run)

    def index(self):
        return Index(self.data, self.snapshot)

    def impact(self, key):
        index = self.index()
        return index.impact({index.by_key[key]}, 5, 100)

    def test_private_java_entry_and_kotlin_recursive_candidate(self):
        from v14.code_graph.jvm_reachability import inspect
        index = self.index()
        hidden = inspect(index, index.by_key['example/Base.hidden()I'])
        self.assertEqual('POSSIBLE_ENTRY_PATH', hidden['status'])
        self.assertEqual('example/Base.useHidden()I', hidden['callers'][0]['symbol'])
        unused = inspect(index, index.by_key['example/ClientKt.unused(I)I'])
        self.assertEqual('NO_STATIC_ENTRY_CANDIDATE', unused['status'])
        self.assertEqual(1, unused['direct_call_sites'])
        self.assertFalse(unused['deletion_authorized'])

    def test_compiled_java_kotlin_overrides_and_inherited_interface_implementation(self):
        self.assertEqual(2, self.data['schema'])
        self.assertEqual({182, 183, 184, 185}, {row[2] for row in self.data['invocations']})
        for implementation in ('example/KotlinChild.send(I)I', 'example/JavaChild.send(I)I', 'example/PlainBase.send(I)I'):
            with self.subTest(implementation=implementation):
                impact = self.impact(implementation)
                self.assertEqual('UNOBSERVED', impact['runtime_receiver'])
                chain = next(row for row in impact['tests'] if row['chain'][0] == 'example/HierarchyTestKt.apiTest()V')
                self.assertEqual(['example/HierarchyTestKt.apiTest()V', 'example/ClientKt.relay(Lexample/Api;)I', implementation], chain['chain'])
                self.assertEqual('JVM_POSSIBLE_DISPATCH', chain['relationships'][-1]['confidence'])
        self.assertEqual([], self.impact('example/JavaChild.send(Ljava/lang/String;)I')['tests'])
        inherited = self.impact('example/Base.inherited()I')
        self.assertEqual('JVM_INHERITED_DECLARATION', inherited['tests'][0]['relationships'][-1]['confidence'])

    def test_compiled_bridges_defaults_and_nonvirtual_boundaries(self):
        result = self.impact('example/StringApi.value()Ljava/lang/String;')
        chain = next(row['chain'] for row in result['tests'] if row['chain'][0] == 'example/HierarchyTestKt.genericTest()V')
        self.assertEqual(['example/HierarchyTestKt.genericTest()V',
                          'example/ClientKt.genericRelay(Lexample/Generic;)Ljava/lang/String;',
                          'example/StringApi.value()Ljava/lang/Object;', 'example/StringApi.value()Ljava/lang/String;'], chain)
        self.assertTrue(self.impact('example/Api.ping()I')['tests'])
        self.assertEqual([], self.impact('example/JavaChild.hidden()I')['callers'])
        self.assertEqual([], self.impact('example/Base.staticSend(I)I')['callers'])
        child_callers = {row['chain'][0] for row in self.impact('example/JavaChild.send(I)I')['callers']}
        base_callers = {row['chain'][0] for row in self.impact('example/Base.send(I)I')['callers']}
        self.assertNotIn('example/JavaChild.superSend()I', child_callers)
        self.assertIn('example/JavaChild.superSend()I', base_callers)
        self.assertTrue(self.impact('q/PackageChild.packageValue()I')['tests'])
        self.assertEqual([], self.impact('q/UnrelatedChild.packageValue()I')['callers'])
        index = self.index()
        hierarchy = index.hierarchy([], None, 'example/JavaChild', 2, 100)
        self.assertIn(('OVERRIDES', 'example/JavaChild.send(I)I', 'example/Base.send(I)I'),
                      {(row['relation'], row['method']['symbol'], row['declaration']['symbol']) for row in hierarchy['method_relations']})
        self.assertIn(('INHERITS', 'example/Base.inherited()I'),
                      {(row['relation'], row['method']['symbol']) for row in hierarchy['method_relations']})
        hidden_member = index.hierarchy([], None, 'q/PlainInherited', 2, 100)
        self.assertNotIn('p/PackageBase.packageValue()I', [row['method']['symbol'] for row in hidden_member['method_relations']])

    def test_compact_artifact_preserves_compiled_direct_and_virtual_reverse_impact(self):
        wire = json.loads(json.dumps(encode_index(self.data)))
        self.assertEqual(self.data, decode_index(wire))
        original, compact = self.index(), Index(wire, self.snapshot)
        self.assertEqual(3, compact.schema)
        for key, method in original.by_key.items():
            with self.subTest(key=key):
                self.assertEqual(original.impact({method}, 5, 100), compact.impact({method}, 5, 100))
                self.assertEqual(original.semantic_fingerprint(method, hierarchy=True),
                                 compact.semantic_fingerprint(method, hierarchy=True))
        self.assertEqual(original.hierarchy([], None, 'example/JavaChild', 2, 100),
                         compact.hierarchy([], None, 'example/JavaChild', 2, 100))

    def test_compiled_hidden_intermediate_type_cannot_bridge_source_visibility(self):
        snapshot = {'manifest': dict(self.snapshot['manifest'])}
        snapshot['manifest'].pop('src/main/Base.java')
        index = Index(self.data, snapshot)
        result = index.impact({index.by_key['example/KotlinChild.send(I)I']}, 5, 100)
        self.assertEqual([], result['tests'])
        self.assertIn('HIERARCHY_SOURCE_UNAVAILABLE', result['hierarchy_coverage']['incomplete_reasons'])
        self.assertNotIn('example/Base', json.dumps(result))

    def test_reparenting_invalidates_unchanged_kotlin_invocation_evidence(self):
        before = self.index()
        source = self.root / 'src/main/Inherited.java'
        source.write_text(source.read_text().replace('extends Base', 'extends AlternateBase'))
        self.run_compiler('git', 'add', 'src/main/Inherited.java')
        self.run_compiler('git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-qm', 'reparent')
        self.run_compiler('java', '-Xmx512m', '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-g', '-classpath', str(self.classes),
                          '-d', str(self.classes), str(source))
        data = create(self.root, [self.classes], self.asm)
        after = Index(data, {'manifest': {path: {'sha': blob} for path, blob, _ in data['files']}})
        caller = 'example/ClientKt.inherited(Lexample/Inherited;)I'
        self.assertEqual(before.methods[before.by_key[caller]][3], after.methods[after.by_key[caller]][3])
        self.assertNotEqual(before.semantic_fingerprint(before.by_key[caller], hierarchy=True),
                            after.semantic_fingerprint(after.by_key[caller], hierarchy=True))
        impact = after.impact({after.by_key['example/AlternateBase.inherited()I']}, 4, 100)
        self.assertEqual(['example/HierarchyTestKt.inheritedTest()V', caller, 'example/AlternateBase.inherited()I'],
                         impact['tests'][0]['chain'])


class CompiledTransportBoundsTest(unittest.TestCase):
    def test_declarations_and_calls_replay_the_same_compressed_stream(self):
        import gzip
        import io
        from build_jvm_call_index import compiled_call_pass
        payload = b'M\tapp/Api.call()V\tapp/Api\tApi.kt\t1\nC\tapp/Util.go()V\t7\t184\n'
        stream = io.BytesIO(gzip.compress(payload))
        for _ in range(2):
            self.assertEqual(payload.splitlines(True), list(compiled_call_pass(stream)))
        with patch('build_jvm_call_index.MAX_DECODED_CALL_BYTES', len(payload) - 1):
            with self.assertRaises(ValueError):
                list(compiled_call_pass(stream))

    def test_decoded_transport_is_lossless_and_bounded(self):
        import gzip
        import io
        from build_jvm_call_index import bounded_call_lines
        payload = b'T\towner\tFile.kt\nM\tmethod\n'
        self.assertEqual(payload, b''.join(bounded_call_lines(gzip.GzipFile(fileobj=io.BytesIO(gzip.compress(payload))))))
        with patch('build_jvm_call_index.MAX_DECODED_CALL_BYTES', 4):
            with self.assertRaises(ValueError):
                list(bounded_call_lines(io.BytesIO(payload)))
        with patch('build_jvm_call_index.MAX_CALL_LINE_BYTES', 4):
            with self.assertRaises(ValueError):
                list(bounded_call_lines(io.BytesIO(payload)))
