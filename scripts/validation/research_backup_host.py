#!/usr/bin/env python3
"""Qualify actual Research backup authority and stores on the host filesystem.

Requires the independently hashed research-runtime and research-evidence host graphs.
The Java AtomicFile API adapter below is explicit: these tests prove backup selection,
scope/price/fence validation, persistence/reopen and conservative reconciliation, not
Android AtomicFile crash consistency, Room transactions, UI attachment, semantic-cache
invalidation or full archive encryption. No task, budget, policy or restoration
algorithm is replaced by a port.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--runtime', type=Path, required=True)
    parser.add_argument('--evidence', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out, cache = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
    out.mkdir(parents=True, exist_ok=True)
    sha = lambda raw: hashlib.sha256(raw).hexdigest()
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'annotations-23.0.0.jar']
    allowed = {}
    for node in ET.parse(root / 'gradle/verification-metadata.xml').iter():
        if node.tag.rsplit('}', 1)[-1] == 'artifact':
            allowed.setdefault(node.attrib['name'], set()).update(item.attrib['value'] for item in node.iter() if item.tag.rsplit('}', 1)[-1] == 'sha256')
    dependencies = {}
    for name in names:
        digest = sha((cache / name).read_bytes())
        if digest not in allowed.get(name, set()):
            raise SystemExit('Unverified dependency: ' + name)
        dependencies[name] = digest
    runtime_jar = out / 'runtime-dependency.jar'
    evidence_classes = out / 'evidence-dependency'
    shutil.copyfile(args.runtime / 'tests.jar', runtime_jar)
    if evidence_classes.exists():
        shutil.rmtree(evidence_classes)
    shutil.copytree(args.evidence / 'classes', evidence_classes)
    upstream = {}
    for name, directory in [('runtime', args.runtime), ('evidence', args.evidence)]:
        data = (directory / 'receipt.json').read_bytes()
        receipt = json.loads(data)
        if receipt.get('test_exit', receipt.get('junit_exit')) != 0:
            raise SystemExit('Upstream graph has no passing test receipt: ' + name)
        (out / (name + '-receipt.json')).write_bytes(data)
        upstream[name] = sha(data)
    atomic = out / 'AtomicFileHostAdapter.kt'
    atomic.write_text('''package android.util
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
/** Host API adapter only; no Android crash-consistency qualification. */
class AtomicFile(private val file: File) {
    private val backup get() = File(file.path + ".bak")
    private val pending get() = File(file.path + ".new")
    fun openRead(): FileInputStream {
        if (backup.isFile) Files.move(backup.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return FileInputStream(file)
    }
    fun startWrite(): FileOutputStream {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        return FileOutputStream(pending)
    }
    fun finishWrite(output: FileOutputStream) {
        output.fd.sync()
        output.close()
        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        backup.delete()
    }
    fun failWrite(output: FileOutputStream) { output.close(); pending.delete() }
    fun delete() { file.delete(); backup.delete(); pending.delete() }
}
''')
    cache_boundary = out / 'CacheInvalidationHostBoundary.kt'
    cache_boundary.write_text('''package dev.chungjungsoo.gptmobile.data.research
internal object ResearchSemanticStageCache {
    val shared = this
    fun clear(rootWorkId: String): Unit = error("Semantic-cache invalidation is outside the backup host proof")
}
''')
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    sources = [base + 'research/' + name + '.kt' for name in ['ResearchTaskRecoverySnapshot', 'ResearchRootRuntimeStore', 'ResearchRootRuntime', 'ResearchCompletionFeasibility', 'ResearchTaskStore', 'ResearchTaskIndex', 'ResearchStorageGate', 'ResearchAtomicFiles', 'ResearchAttempt', 'ResearchSchemaCompatibility', 'ResearchReportPublication', 'ResearchEvidenceManifest', 'ResearchEvidencePages', 'ResearchEvidenceBodyFiles']]
    sources += [base + 'diagnostics/' + name + '.kt' for name in ['IntelligenceMemoryPressure', 'DiagnosticCaptureMemoryPolicy', 'DiagnosticExportMemory']]
    sources += [base + 'backup/CompleteBackupResearchFiles.kt', 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskRecoverySnapshotTest.kt', 'app/src/testHost/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskRecoveryPersistenceHostTest.kt', 'app/src/testHost/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidencePersistenceHostTest.kt']
    source_hashes = {name: sha((root / name).read_bytes()) for name in sources}
    dep_cp = ':'.join(str(cache / name) for name in names)
    cp = ':'.join([str(runtime_jar), str(evidence_classes), dep_cp])
    jar = out / 'tests.jar'
    command = ['java', '-Xmx650m', '-cp', dep_cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xfriend-paths=' + str(runtime_jar) + ',' + str(evidence_classes), '-Xplugin=' + str(cache / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(jar), str(atomic), str(cache_boundary)] + [str(root / name) for name in sources]
    result = subprocess.run(command, capture_output=True, text=True)
    (out / 'compile.log').write_text(result.stdout + result.stderr)
    receipt = {'scope': __doc__, 'dependencies': dependencies, 'source_sha256': source_hashes, 'upstream_receipt_sha256': upstream, 'runtime_jar_sha256': sha(runtime_jar.read_bytes()), 'evidence_class_sha256': {str(path.relative_to(evidence_classes)): sha(path.read_bytes()) for path in sorted(evidence_classes.rglob('*')) if path.is_file()}, 'atomic_file_adapter_sha256': sha(atomic.read_bytes()), 'unexercised_cache_boundary_sha256': sha(cache_boundary.read_bytes()), 'compile_command': command, 'compile_exit': result.returncode}
    code = result.returncode
    if code == 0:
        command = ['java', '-ea', '-Xmx256m', '-cp', str(jar) + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.research.ResearchTaskRecoverySnapshotTest', 'dev.chungjungsoo.gptmobile.data.research.ResearchTaskRecoveryPersistenceHostTest', 'dev.chungjungsoo.gptmobile.data.research.ResearchEvidencePersistenceHostTest']
        result = subprocess.run(command, capture_output=True, text=True)
        (out / 'junit.log').write_text(result.stdout + result.stderr)
        code = result.returncode
        receipt.update(test_command=command, test_exit=code)
    print(result.stdout + result.stderr)
    for path, expected in source_hashes.items():
        if sha((root / path).read_bytes()) != expected:
            raise SystemExit('Source changed during qualification: ' + path)
    receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code


if __name__ == '__main__':
    raise SystemExit(main())
