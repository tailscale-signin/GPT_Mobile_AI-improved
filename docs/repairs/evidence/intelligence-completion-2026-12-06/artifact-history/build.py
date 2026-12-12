import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

root = Path('/workspace/scratch/8d9a3890e6da/repo')
out = Path('/workspace/scratch/8d9a3890e6da/artifact-pagination-host')
out.mkdir(exist_ok=True)
ports = out / 'ports'
ports.mkdir(exist_ok=True)
sources = [
    'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactWorkspace.kt',
    'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactPaging.kt',
    'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionIndex.kt',
    'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchAtomicFiles.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactWorkspaceTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactPagingTest.kt',
    'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchArtifactIndexTest.kt',
]
boundary = {
    'AtomicFile.kt': '''package android.util
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
class AtomicFile(private val file: File) {
    private val pending = File(file.path + ".new")
    fun openRead() = FileInputStream(file)
    fun startWrite(): FileOutputStream { file.parentFile.mkdirs(); return FileOutputStream(pending) }
    fun finishWrite(stream: FileOutputStream) { stream.fd.sync(); stream.close(); java.nio.file.Files.move(pending.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
    fun failWrite(stream: FileOutputStream) { stream.close(); pending.delete() }
    fun delete() { file.delete(); pending.delete() }
}
typealias JsonReader = com.google.gson.stream.JsonReader
typealias JsonToken = com.google.gson.stream.JsonToken
''',
    'Robolectric.kt': '''package org.robolectric
class RobolectricTestRunner(test: Class<*>) : org.junit.runners.BlockJUnit4ClassRunner(test)
''',
    'Config.kt': '''package org.robolectric.annotation
annotation class Config(val sdk: IntArray = intArrayOf())
''',
    'SessionBoundary.kt': '''package dev.chungjungsoo.gptmobile.data.research
data class ResearchSession(val runId: String, val chatId: Int, val snapshot: ResearchSnapshot, val turnId: String, val authority: String)
data class ResearchSnapshot(val complete: Boolean, val updatedAt: Long, val originatingUserMessageId: Int, val rootWorkId: String, val task: String, val taskChatId: Int = 0)
'''
}
evidence_path = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidence.kt'
original = (root / evidence_path).read_text()
functions = '\n'.join(line for line in original.splitlines() if line.startswith(('fun JsonObject.text(', 'fun JsonObject.number(')))
assert len(functions.splitlines()) == 2
boundary['JsonFields.kt'] = 'package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.json.*\n' + functions + '\n'
for name, value in boundary.items():
    (ports / name).write_text(value)
hostdeps = Path('/workspace/scratch/9c85f625932e/intake/hostdeps')
jars = sorted(p for p in hostdeps.glob('*.jar') if not p.name.startswith('ktlint'))
jars.append(Path('/workspace/scratch/a9904276a0fc/verification-tools/gson-2.14.0.jar'))
classpath = ':'.join(map(str, jars))
classes = out / 'classes'
command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(classes)] + [str(root / p) for p in sources] + [str(p) for p in sorted(ports.glob('*.kt'))]
compile_run = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
(out / 'compile.log').write_text(compile_run.stdout.rstrip() + '\n')
test = None
if compile_run.returncode == 0:
    test = subprocess.run(['java', '-Xmx512m', '-cp', str(classes) + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspaceTest', 'dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPagingTest', 'dev.chungjungsoo.gptmobile.data.research.ResearchArtifactIndexTest'], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (out / 'junit.log').write_text(test.stdout.rstrip() + '\n')
sha = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
receipt = {
    'result': 'PASS' if compile_run.returncode == 0 and test is not None and test.returncode == 0 else 'FAIL',
    'compile_exit': compile_run.returncode,
    'test_exit': None if test is None else test.returncode,
    'tests': int(re.search(r'OK \((\d+) tests\)', test.stdout).group(1)) if test is not None and test.returncode == 0 else 0,
    'scope': 'Whole TaskArtifactWorkspace, TaskArtifactPaging, ResearchSessionIndex and ResearchAtomicFiles with unchanged native regression bodies. Exact JsonObject text/number functions. Index parsing uses the Gson stream reader at the Android JsonReader boundary; AtomicFile is a declared Java atomic-rename/fsync port and Robolectric is a JUnit runner adapter. ResearchSession DTO is compile-only; its record(session) path is not exercised.',
    'limitations': 'No Android AtomicFile/JsonReader, Room/KSP, Compose, ResearchSessionStore or WorkspaceViewModel runtime execution. Source review and SQL tests qualify their own narrower boundaries only.',
    'source_binding': {p: sha(root / p) for p in sources + [evidence_path]},
    'boundary_sources': {name: {'sha256': hashlib.sha256(value.encode()).hexdigest(), 'content': value} for name, value in boundary.items()},
    'dependencies': [{'artifact': p.name, 'sha256': sha(p)} for p in jars],
    'compile_command': command,
}
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(json.dumps({k: receipt[k] for k in ['result', 'compile_exit', 'test_exit', 'tests']}))
if receipt['result'] != 'PASS':
    print(compile_run.stdout if compile_run.returncode else test.stdout)
    sys.exit(1)
