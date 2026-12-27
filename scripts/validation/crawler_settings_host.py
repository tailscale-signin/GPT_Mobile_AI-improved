#!/usr/bin/env python3
"""Run the production crawler settings, migration, backup and presentation policies.

The Android-independent owners are compiled without Gradle. The enclosing
AppFeatureSettings schema is projected to its exact crawler/plugin fields and
permission methods; unrelated settings, Room annotations and home configuration
types are declared ports. Compose, Hilt, Android storage and live Gateway readiness
remain separate Android/runtime gates. All tested code and dependency hashes are
bound into the receipt; ports never stand in for the crawler implementations.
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
    test = base.replace('/main/', '/test/')
    digest = lambda content: hashlib.sha256(content).hexdigest()
    record = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
              'source_binding': 'Exact working-tree hashes; source_revision identifies the starting commit.',
              'whole_files': {}, 'slices': {}, 'ports': {}, 'tests': {}}

    def read(path):
        value = (root / path).read_text()
        record['whole_files'][path] = digest(value.encode())
        return value

    def whole(path):
        (source / Path(path).name).write_text(read(path))

    def sliced(path, name, prepare, description):
        value = read(path)
        projection = prepare(value)
        record['slices'][path] = {'description': description, 'sha256': digest(projection.encode())}
        (source / name).write_text(projection)

    def port(name, value, description):
        record['ports'][name] = {'description': description, 'sha256': digest(value.encode())}
        (source / name).write_text(value)

    for path in [
        'data/model/SearchSafeSearch.kt', 'data/model/WebSearchOptions.kt', 'data/model/SearchResultOrder.kt', 'data/model/CrawlerIntelligenceSettings.kt', 'data/model/RetrievalIntelligenceSettings.kt', 'data/model/PluginExecutionSettings.kt',
        'data/model/FeatureSettingsJson.kt', 'data/model/ConversationCombinedSettings.kt',
        'data/backup/PluginBackupPreferences.kt', 'data/workspace/PluginConfiguration.kt',
        'data/database/entity/ToolConnection.kt', 'data/amazon/AmazonProducts.kt',
        'presentation/ui/setting/CrawlerIntelligencePresentation.kt',
        'presentation/ui/setting/RetrievalProfileChoices.kt',
    ]:
        whole(base + path)
    sliced(base + 'data/model/ProfileBehaviorSettings.kt', 'ProfileBehaviorSettings.kt',
           lambda value: value[:value.index('\nfun AppFeatureSettings.delegationFor')],
           'Whole serializable profile behavior class. Unrelated delegationFor extension excluded.')
    sliced(base + 'data/assist/LocalAssistConfig.kt', 'LocalAssistConfig.kt',
           lambda value: value[:value.index('\nfun dev.chungjungsoo')],
           'Whole LocalAssistSettingsMigration object and its imports; unrelated convenience extensions excluded.')
    sliced(base + 'data/backup/CompleteBackupArchive.kt', 'BackupValue.kt',
           lambda value: 'package dev.chungjungsoo.gptmobile.data.backup\n@kotlinx.serialization.Serializable\n' + next(line for line in value.splitlines() if line.startswith('internal data class BackupValue(')) + '\n',
           'Exact BackupValue data declaration; archive I/O is outside the test scope.')
    sliced(base + 'data/delegation/DelegationPolicyResolver.kt', 'ScopedPermission.kt',
           lambda value: 'package dev.chungjungsoo.gptmobile.data.delegation\n@kotlinx.serialization.Serializable\n' + next(line for line in value.splitlines() if line.startswith('enum class ScopedPermission ')) + '\n',
           'Exact scoped permission enum; delegation resolution is outside the test scope.')

    def app_projection(value):
        names = ['edgeFades', 'pluginExecution', 'profileBehavior', 'toolPluginStates']
        declarations = [next(line.strip().rstrip(',') for line in value.splitlines() if line.strip().startswith('val ' + name + ':')) for name in names]
        methods = value[value.index('    fun isToolPluginEnabled('):value.index('    fun withProfileToolPluginEnabled(')]
        ids = value[value.index('object ToolPluginId {'):]
        return 'package dev.chungjungsoo.gptmobile.data.model\nimport kotlinx.serialization.Serializable\n@Serializable\ndata class AppFeatureSettings(\n' + ',\n'.join(declarations) + '\n) {\n' + methods + '\n}\n' + ids

    sliced(base + 'data/model/AppFeatureSettings.kt', 'AppFeatureSettings.kt', app_projection,
           'Partial enclosing schema: exact plugin/crawler fields, plugin permission methods and ToolPluginId. Does not qualify full app settings integration.')
    port('RoomAnnotations.kt', '''package androidx.room
annotation class ColumnInfo(val name: String = "", val defaultValue: String = "")
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [])
annotation class Index(val value: Array<String> = [], val unique: Boolean = false)
annotation class Ignore
annotation class PrimaryKey(val autoGenerate: Boolean = false)
''', 'Room annotations only. No database storage behavior is tested.')
    port('SettingsHomePorts.kt', '''package dev.chungjungsoo.gptmobile.data.model
@kotlinx.serialization.Serializable data class HomeToolSubject(val id: String = "")
@kotlinx.serialization.Serializable data class SettingsHomeConfiguration(val schemaVersion: Int = 1) {
    fun normalized(): SettingsHomeConfiguration = error("Home settings are outside this crawler fixture")
}
''', 'Unrelated home configuration serializers. Home normalization throws if exercised.')

    cases = []
    for path in [
        'data/model/CrawlerIntelligenceSettingsTest.kt', 'data/model/RetrievalIntelligenceSettingsTest.kt',
        'data/model/RetrievalProfilePageLimitTest.kt', 'data/model/EverydaySourceDefaultsTest.kt', 'data/workspace/CrawlerPluginConfigurationTest.kt',
        'data/backup/CrawlerBackupPreferencesTest.kt', 'presentation/ui/setting/CrawlerIntelligencePresentationTest.kt',
    ]:
        value = read(test + path)
        (source / Path(path).name).write_text(value)
        classname = 'dev.chungjungsoo.gptmobile.' + path.removesuffix('.kt').replace('/', '.')
        methods = re.findall(r'@Test\s+fun (\w+)\(', value)
        if not methods or len(set(methods)) != len(methods):
            raise ValueError('Expected distinct executed test methods in ' + path)
        record['tests'][classname] = methods
        cases += [(classname, method) for method in methods]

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
    plugin = args.dependencies.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'
    compiler = ['java', '-Xmx768m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-opt-in=kotlinx.serialization.ExperimentalSerializationApi',
                '-Xplugin=' + str(plugin), '-classpath', cp, '-d', str(output / 'tests.jar'),
                *map(str, sorted(source.glob('*.kt')))]
    compiled = subprocess.run(compiler, cwd=root, capture_output=True, text=True, timeout=180)
    (output / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        raise SystemExit(compiled.returncode)
    junit = root / 'scripts/validation/GatewayLedgerCases.java'
    record['junit_runner_sha256'] = digest(junit.read_bytes())
    command = ['java', '-Xmx384m', '-cp', str(output / 'tests.jar') + os.pathsep + cp, str(junit), *[item for pair in cases for item in pair]]
    executed = subprocess.run(command, cwd=root, capture_output=True, text=True, timeout=90)
    (output / 'tests.log').write_text(executed.stdout + executed.stderr)
    expected = ['PASS ' + classname + '.' + method for classname, method in cases]
    if executed.returncode or executed.stdout.splitlines() != expected:
        print(executed.stdout + executed.stderr)
        raise SystemExit(executed.returncode or 1)
    for path, checksum in record['whole_files'].items():
        if digest((root / path).read_bytes()) != checksum:
            raise ValueError('Source changed during validation: ' + path)
    record.update(outcome='PASSED', tests_executed=len(cases), tests_skipped=0, runner_sha256=digest(Path(__file__).read_bytes()))
    (output / 'receipt.json').write_text(json.dumps(record, indent=2) + '\n')
    print(json.dumps({'outcome': 'PASSED', 'tests': len(cases), 'skips': 0, 'receipt': str(output / 'receipt.json')}))


if __name__ == '__main__':
    main()
