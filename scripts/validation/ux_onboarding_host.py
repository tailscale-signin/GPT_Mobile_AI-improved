#!/usr/bin/env python3
"""Execute production welcome routing, exact voice-plan presentation and scoped settings policies.

Compiles unchanged Android-independent owners and explicit source slices of pinned
voice catalogs. Android storage/Compose, backup transactions, the durable installer
and actual audio playback remain separate integration gates. The receipt binds every
production file, slice, test and dependency; no network or model download is used.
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
    voice = 'package dev.chungjungsoo.gptmobile.data.voice\n'
    digest = lambda value: hashlib.sha256(value).hexdigest()
    record = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
              'source_binding': 'Exact working-tree hashes; source_revision is the starting commit.',
              'whole_files': {}, 'slices': {}, 'ports': {}, 'tests': {}}

    def read(path):
        content = (root / path).read_text()
        record['whole_files'][path] = digest(content.encode())
        return content

    def whole(path):
        (source / Path(path).name).write_text(read(path))

    def sliced(path, name, transform, description):
        content = transform(read(path))
        record['slices'][path] = {'description': description, 'sha256': digest(content.encode())}
        (source / name).write_text(content)

    for path in [
        'presentation/ui/startscreen/OnboardingProgress.kt',
        'presentation/ui/voice/VoiceIntroductionProgress.kt',
        'data/model/FeatureMaturity.kt', 'data/model/ProfileDisplayName.kt', 'data/model/PluginRecommendations.kt',
        'data/model/PluginExecutionSettings.kt',
        'data/model/RetrievalIntelligenceSettings.kt', 'data/model/SearchSafeSearch.kt', 'data/model/SearchResultOrder.kt', 'data/amazon/AmazonProducts.kt',
        'presentation/ui/voice/VoiceSetupPresentation.kt', 'data/voice/VoiceInstallPlan.kt',
        'data/voice/MediaPipeSpeechCatalog.kt', 'data/voice/MediaPipeSpeechVoices.kt',
        'data/voice/VoiceRecognitionModelCatalog.kt', 'data/voice/VoiceSpeechBackend.kt',
        'data/voice/KokoroModelVariant.kt',
    ]:
        whole(base + path)
    sliced(base + 'data/model/CrawlerIntelligenceSettings.kt', 'CrawlerIntelligenceSettings.kt',
           lambda value: value[:value.index('/** Existing saved profile page permissions')] + value[value.index('/** Unknown versions, strategies'):],
           'Exact versioned schema, policy composition and serializer; unrelated AppFeatureSettings extension excluded.')
    sliced(base + 'data/model/AppFeatureSettings.kt', 'ToolPluginId.kt',
           lambda value: 'package dev.chungjungsoo.gptmobile.data.model\n' + value[value.index('object ToolPluginId {'):],
           'Exact ToolPluginId object only; broader settings schema is not substituted.')
    sliced(base + 'data/voice/VoiceRecognitionModel.kt', 'VoiceRecognitionModel.kt',
           lambda value: value.replace('import ai.moonshine.voice.JNI\n', '').replace('JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING', '0').replace('JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING', '1').replace('JNI.MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING', '2'),
           'All enum identities, supported locales and behavior unchanged. Only unused Moonshine JNI architecture constants use inert compiler ports; no recognizer is executed.')
    sliced(base + 'data/voice/VoiceRecognitionConfiguration.kt', 'VoiceRecognitionConfiguration.kt',
           lambda value: voice + value[value.index('internal data class VoiceRecognitionConfiguration('):value.index('/** One store per pack')],
           'Exact recognition configuration data class; Android recognizer excluded.')
    sliced(base + 'data/voice/VoiceInstallObservation.kt', 'VoiceObservationEnums.kt',
           lambda value: voice + '\n'.join(line for line in value.splitlines() if line.startswith('enum class ')),
           'Exact transfer and failure enums; network behavior excluded.')

    def local_catalog(value):
        states = value[value.index('enum class LocalVoiceModelStatus'):value.index('/** Model inspection')]
        constants = value[value.index('        const val MODEL_NAME ='):value.index('        private val stores =')]
        mirrors = '\n'.join(line for line in value.splitlines() if line.strip().startswith(('private const val CDN =', 'private const val MIRROR =')))
        assets = value[value.index('        internal val MODEL_ASSETS ='):value.index('        fun supportsLanguage')]
        factory = next(line for line in value.splitlines() if line.strip().startswith('private fun asset('))
        declaration = next(line for line in value.splitlines() if line.startswith('internal data class LocalVoiceAsset('))
        return voice + states + '\ninternal object LocalVoiceModelStore {\n' + constants + mirrors + '\n' + assets + factory + '\n}\n' + declaration + '\n'

    sliced(base + 'data/voice/LocalVoiceModelStore.kt', 'LocalVoiceCatalog.kt', local_catalog,
           'Exact state schema, immutable Tiny catalog and LocalVoiceAsset; install/storage owner excluded.')

    def alignment_catalog(value):
        constants = value[value.index('        const val IMPLEMENTATION_ID'):value.index('        fun supportsLanguage')]
        assets = value[value.index('        internal val MODEL_ASSETS ='):value.rindex('\n    }')]
        return voice + 'internal object PocketForcedAlignmentModelStore {\n' + constants + assets + '\n}\n'

    sliced(base + 'data/voice/PocketForcedAlignmentModelStore.kt', 'AlignmentCatalog.kt', alignment_catalog,
           'Exact immutable alignment manifest, bytes and language set; file/lease methods excluded.')
    sliced(base + 'data/voice/PocketPortugal.kt', 'PocketPortugal.kt',
           lambda value: value[:value.index('    fun store(')] + value[value.index('    val profile ='):],
           'Exact Portugal catalog, hashes, byte calculation and locale; Android store constructor excluded.')
    sliced(base + 'data/voice/KokoroModelPack.kt', 'KokoroModelPack.kt',
           lambda value: voice + 'internal object KokoroModelPack {\n' + '\n'.join(line for line in value.splitlines() if line.strip().startswith('const val ')) + '\n}\n',
           'Exact immutable native pack constants referenced by legacy install identities; archive I/O excluded.')
    sliced(base + 'data/voice/SpeechLanguages.kt', 'SpeechLanguages.kt',
           lambda value: value[:value.index('    fun forVoice(')] + '}\n',
           'Exact SpeechLanguage schema and synthesis catalog; preference and recognizer helpers excluded.')
    sliced(base + 'presentation/ui/voice/VoiceSetupPlan.kt', 'VoiceSetupPlan.kt',
           lambda value: value[:value.index('    fun preferences(')] + '}\n',
           'Exact accepted plan validation and presentation accessors; durable preference restoration is a separate integration gate.')
    sliced(base + 'presentation/ui/voice/VoiceSetupPreset.kt', 'VoiceSetupPreset.kt',
           lambda value: value[:value.index('    fun outputLanguageTag(')].replace('import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend\n', '') + '}\n',
           'Exact selection enum, preset constructors and install-plan creation; preference mutation and backend routing excluded.')

    cases = []
    for path in [
        'presentation/ui/startscreen/OnboardingProgressTest.kt',
        'presentation/ui/voice/VoiceIntroductionProgressTest.kt',
        'presentation/ui/voice/VoiceSetupPresentationTest.kt',
        'data/model/PluginRecommendationsTest.kt', 'data/model/ProfileDisplayNameTest.kt',
    ]:
        content = read(tests + path)
        (source / Path(path).name).write_text(content)
        classname = 'dev.chungjungsoo.gptmobile.' + path.removesuffix('.kt').replace('/', '.')
        methods = re.findall(r'@Test\s+fun (\w+)\(', content)
        if not methods or len(set(methods)) != len(methods):
            raise ValueError('Expected distinct test methods in ' + path)
        record['tests'][classname] = methods
        cases.extend((classname, method) for method in methods)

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
