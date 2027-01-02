#!/usr/bin/env python3
"""Compile actual archive inspection and preview selection with four behavioral regressions.

Whole production archive/selection/preview code executes. The legacy manifest
upgrade is an exact source slice; the nullable Combined settings field is an
opaque JSON type port and is null in every fixture. Android URI reads, crypto,
Room migrations, ViewModel/Compose and live restore transactions remain hosted
integration gates, covered separately by production tests. No import is run here.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
from xml.etree import ElementTree


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, output = args.repo.resolve(), args.out.resolve()
    source = output / 'sources'
    source.mkdir(parents=True, exist_ok=True)
    for old in source.glob('*.kt'):
        old.unlink()
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
    tests = base.replace('/main/', '/test/')
    digest = lambda value: hashlib.sha256(value).hexdigest()
    record = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
              'source_binding': 'Exact working-tree hashes; source_revision is the starting commit.',
              'whole_files': {}, 'slices': {}, 'ports': {}, 'tests': {}}

    def read(path):
        content = (root / path).read_text()
        record['whole_files'][path] = digest(content.encode())
        return content

    for name in ['CompleteBackupArchive.kt', 'CompleteBackupSelection.kt', 'BackupProtection.kt', 'BackupRestorePreview.kt', 'RestoreSkips.kt']:
        path = base + 'data/backup/' + name
        (source / name).write_text(read(path))

    legacy_path = base + 'data/backup/LegacyBackupConverter.kt'
    legacy = read(legacy_path)
    upgrade = 'package dev.chungjungsoo.gptmobile.data.backup\ninternal object LegacyBackupConverter {\n' + legacy[legacy.index('    fun upgrade('):]
    (source / 'LegacyManifestUpgrade.kt').write_text(upgrade)
    record['slices'][legacy_path] = {'description': 'Exact manifest upgrade and CURRENT_VERSION; Android database conversion excluded.', 'sha256': digest(upgrade.encode())}

    research_path = base + 'data/research/feature/ResearchPortableSnapshot.kt'
    research = read(research_path)
    sections = next(line.strip() for line in research.splitlines() if line.strip().startswith('val SECTIONS = setOf('))
    research_slice = 'package dev.chungjungsoo.gptmobile.data.research.feature\nimport dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSection\nobject ResearchBackup {\n' + sections + '\n}\n'
    (source / 'ResearchSections.kt').write_text(research_slice)
    record['slices'][research_path] = {'description': 'Exact research archive section identities only.', 'sha256': digest(research_slice.encode())}

    port = 'package dev.chungjungsoo.gptmobile.data.backup\ninternal typealias ConversationCombinedPortableSnapshot = kotlinx.serialization.json.JsonObject\n'
    (source / 'ConversationSettingsPort.kt').write_text(port)
    record['ports']['ConversationSettingsPort.kt'] = {'description': 'Unused optional serializer type only; all fixture conversationSettings values are null.', 'sha256': digest(port.encode())}

    path = tests + 'data/backup/BackupRestorePreviewTest.kt'
    content = read(path)
    (source / 'BackupRestorePreviewTest.kt').write_text(content)
    classname = 'dev.chungjungsoo.gptmobile.data.backup.BackupRestorePreviewTest'
    methods = re.findall(r'@Test\s+fun (\w+)\(', content)
    if len(methods) != 4 or len(set(methods)) != 4:
        raise ValueError('Expected the four declared preview behavioral cases.')
    record['tests'][classname] = methods
    cases = [(classname, method) for method in methods]

    lock_path = root / 'gradle/verification-metadata.xml'
    lock = ElementTree.parse(lock_path)
    record['verification_metadata_sha256'] = digest(lock_path.read_bytes())
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-1.6.10.jar',
             'kotlin-script-runtime-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
             'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar']
    jars = [args.dependencies.resolve() / name for name in names]
    record['dependencies'] = {}
    for jar in jars:
        checksum = digest(jar.read_bytes())
        approved = {entry.get('value') for entry in lock.findall(f".//{{*}}artifact[@name='{jar.name}']/{{*}}sha256")}
        if checksum not in approved:
            raise ValueError('Dependency differs from checked-in verification metadata: ' + jar.name)
        record['dependencies'][jar.name] = checksum
    cp = os.pathsep.join(map(str, jars))
    compiler = ['java', '-Xmx768m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                '-jvm-target', '21', '-opt-in=kotlinx.serialization.ExperimentalSerializationApi',
                '-Xplugin=' + str(args.dependencies.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
                '-classpath', cp, '-d', str(output / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    compiled = subprocess.run(compiler, cwd=root, capture_output=True, text=True, timeout=180)
    (output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        raise SystemExit(compiled.returncode)
    runner = root / 'scripts/validation/GatewayLedgerCases.java'
    record['junit_runner_sha256'] = digest(runner.read_bytes())
    run = subprocess.run(['java', '-Xmx384m', '-cp', str(output / 'tests.jar') + os.pathsep + cp, str(runner), *[item for pair in cases for item in pair]],
                         cwd=root, capture_output=True, text=True, timeout=90)
    (output / 'tests.log').write_text(run.stdout + run.stderr)
    if run.returncode or run.stdout.splitlines() != ['PASS ' + classname + '.' + method for classname, method in cases]:
        print(run.stdout + run.stderr)
        raise SystemExit(run.returncode or 1)
    for path, checksum in record['whole_files'].items():
        if digest((root / path).read_bytes()) != checksum:
            raise ValueError('Source changed during validation: ' + path)
    record.update(outcome='PASSED', tests_executed=len(cases), tests_skipped=0, runner_sha256=digest(Path(__file__).read_bytes()))
    (output / 'receipt.json').write_text(json.dumps(record, indent=2) + '\n')
    print(json.dumps({'outcome': 'PASSED', 'tests': len(cases), 'skips': 0, 'receipt': str(output / 'receipt.json')}))


if __name__ == '__main__':
    main()
