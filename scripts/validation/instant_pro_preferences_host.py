#!/usr/bin/env python3
"""Run production answer-length lifecycle, identity-safe backup, and request precedence on the JVM.

Settings storage/Android and unrelated feature normalization are declared DTO boundary ports.
The exact VoiceLanguageIdentity declaration is compiled without the unrelated acoustic catalog.
This does not qualify the Android UI or DataStore serialization of the complete settings graph.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess


def digest(value):
    return hashlib.sha256(value).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    pins = json.loads((root / 'docs/repairs/evidence/open-issues-2026-12-12/adaptive-search-receipt.json').read_text())['dependencies']
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Dependency hash mismatch: ' + jar.name)
    receipt = {'scope': __doc__, 'whole_files': {}, 'slices': {}, 'ports': {}, 'dependencies': pins,
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_state': 'Working-tree hashes identify the executed source.', 'runner_sha256': digest(Path(__file__).read_bytes())}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    files = [base + path for path in ['agent/IntelligenceEffort.kt', 'agent/ResponseDetail.kt', 'agent/AcceptedIntelligenceSettings.kt', 'context/ProfileReasoningPreference.kt',
             'github/GitHubRequestMaterial.kt', 'model/ConversationCombinedSettings.kt', 'model/ConversationCombinedLifecycle.kt', 'model/WebSearchOptions.kt',
             'backup/ConversationCombinedPortable.kt', 'voice/VoiceResponsePolicy.kt', 'voice/VoicePortugueseProfile.kt',
             'voice/VoiceTranslationSource.kt']]
    files.append('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/backup/IntelligenceAnswerPreferenceTest.kt')
    for name in files:
        raw = (root / name).read_bytes()
        (source / Path(name).name).write_bytes(raw)
        receipt['whole_files'][name] = digest(raw)
    language_path = base + 'voice/VoiceLanguageIdentity.kt'
    language_source = (root / language_path).read_bytes()
    language_declaration = language_source.split(b'/** Catalog availability and installation readiness are checked independently. */', 1)[0]
    (source / 'VoiceLanguageIdentity.kt').write_bytes(language_declaration)
    receipt['slices'][language_path] = {'source_sha256': digest(language_source), 'declaration_sha256': digest(language_declaration)}
    config_path = base + 'model/ChatMcpToolConfig.kt'
    config_source = (root / config_path).read_bytes()
    config = config_source.decode()
    photo_turn = config[config.index('    val isPhotoTurn:'):].splitlines()[0]
    enabled = config[config.index('    fun isToolEnabled(toolId:'):config.index('    fun withToolDisabled(')]
    config_methods = photo_turn + '\n' + enabled
    receipt['slices'][config_path] = {'source_sha256': digest(config_source), 'declaration_sha256': digest(config_methods.encode())}
    ports = {
        'SettingsPort.kt': '''package dev.chungjungsoo.gptmobile.data.model
import dev.chungjungsoo.gptmobile.data.agent.*
data class AppFeatureSettings(
    val conversationIdentities: Map<Int, String> = emptyMap(),
    val conversationCombined: Map<Int, ConversationCombinedSettings> = emptyMap(),
    val conversationIntelligenceEffort: Map<Int, IntelligenceEffort> = emptyMap(),
    val deferredConversationIntelligenceEffort: Map<String, String> = emptyMap(),
    val deferredConversationAnswerDetail: Map<String, String> = emptyMap(),
    val conversationAnswerDetail: Map<Int, ResponseDetail> = emptyMap(),
    val combinedSettingsDeletions: Map<Int, String> = emptyMap(),
    val combinedSettingsJournal: Map<Int, SaveBoundary> = emptyMap(),
    val deferredConversationCombined: Map<String, ConversationCombinedSettings> = emptyMap()
)
enum class CombinedSettingsSavePhase { COMMITTED, PREPARED }
data class SaveBoundary(val roomSettled: Boolean = true, val phase: CombinedSettingsSavePhase = CombinedSettingsSavePhase.COMMITTED)
object FeatureSettingsJson { fun normalize(raw: String): String = raw }
data class MultiSearchResearchSelection(val researchToggle: Boolean = false)
data class ChatMcpToolConfig(
    val enabledToolIds: Set<String> = emptySet(),
    val disabledToolIds: Set<String> = emptySet(),
    val allowAllByDefault: Boolean = true,
    val webSearch: WebSearchOptions? = null,
    val galleryOnly: Boolean = false,
    val autoGallery: Boolean = false,
    val research: MultiSearchResearchSelection? = null,
    val combined: Any? = null,
    val intelligenceEffort: IntelligenceEffort? = null,
    val answerDetail: ResponseDetail? = null,
    val voiceResponsePolicy: dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy? = null,
    val reasoning: Boolean? = null,
    val profileReasoningPreferences: Map<String, dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference>? = null,
    val allToolsDisabled: Boolean = false,
    val maxToolCalls: Int? = null
) {
''' + config_methods + '''}
''',
        'ReasoningModePort.kt': '''package dev.chungjungsoo.gptmobile.data.context
@kotlinx.serialization.Serializable enum class ReasoningMode { AUTO, ON, OFF }
'''
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-classpath', cp,
               '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
               '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_command'], receipt['compile_exit'] = command, compiled.returncode
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        receipt['test_exit'] = None
    else:
        command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp,
                   'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.backup.IntelligenceAnswerPreferenceTest']
        tested = subprocess.run(command, capture_output=True, text=True, timeout=60)
        (out / 'test.log').write_text(tested.stdout + tested.stderr)
        receipt['test_command'], receipt['test_exit'] = command, tested.returncode
        print(tested.stdout + tested.stderr)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return compiled.returncode or receipt['test_exit'] or 0


if __name__ == '__main__':
    raise SystemExit(main())
