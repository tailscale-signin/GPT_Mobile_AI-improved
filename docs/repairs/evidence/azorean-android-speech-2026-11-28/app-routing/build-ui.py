from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess
import sys

ROOT = Path('/workspace/scratch/c2fba99f511e/azorean-bridge')
HERE = Path(__file__).resolve().parent
parser = argparse.ArgumentParser()
parser.add_argument('--core', default='/workspace/scratch/c2fba99f511e/validation/app-routing/core-session')
parser.add_argument('--out', default='compose-ui')
args = parser.parse_args()
OUT = HERE / args.out
OUT.mkdir(parents=True, exist_ok=True)
SOURCES = OUT / 'sources'
SOURCES.mkdir(exist_ok=True)
RESOURCES = Path('/workspace/scratch/69634ea7e93f/validation/voice-setup-ui')
CORE = Path(args.core) / 'production.jar'
DEPS = Path('/workspace/scratch/a172372ea80c/validation/deps')
JAVA = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
prefix = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
test_prefix = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/'
manifest = {
    'repository_head': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
    'source_sha256': {}, 'extractions': [], 'ports_sha256': {},
    'support_jar': str(CORE), 'support_sha256': hashlib.sha256(CORE.read_bytes()).hexdigest(),
    'core_manifest_sha256': hashlib.sha256(CORE.with_name('manifest.json').read_bytes()).hexdigest(),
    'scope': 'Whole current Portuguese profile/language dialog, conversation presenter, live captions/render helpers, activity/microphone/waveform, recognition and setup UI sources. Current complete Portuguese/core preferences jar supplies actual locale/translation/profile/session contracts with its documented unrelated native/reporting ports; no native execution. Whole current VoiceSettingsScreen is included; exact VoiceChoice and VoiceSettingSwitch helpers are extracted unchanged. Route declarations come from the hashed playback harness jar. Actual Compose/Material and cached AAPT resources with Robolectric SDK34 exercise click/render semantics. Profile DTO and dropdown wrapper are explicit ports. Includes all earlier selected appearance/motion/processor/selection/setup tests, now full translation recognition setup test, plus new Portuguese UI regressions. No whole VoiceChatScreen or navigation host compilation, full Android APK, physical audio or accent qualification.'
}

def snapshot(path):
    content = (ROOT / path).read_bytes()
    manifest['source_sha256'][path] = hashlib.sha256(content).hexdigest()
    target = SOURCES / Path(path).name
    target.write_bytes(content)
    return target

sources = [snapshot(prefix + 'presentation/ui/voice/' + name + '.kt') for name in ['VoiceSettingsScreen', 'PortugueseSpeechModelCard', 'VoiceActivityAppearance', 'VoiceMicrophoneButton', 'VoiceRecognitionSelection', 'VoiceRecognitionSettings', 'VoiceWave', 'VoiceTranslationRecognitionSetup', 'VoiceTransferProgress', 'LocalVoiceSetupCard', 'KokoroPlaybackCard', 'VoiceLanguageSetup', 'VoiceLanguageSettings', 'PocketForcedAlignmentModelCard', 'VoicePortugueseSettings', 'VoiceConversationContent', 'VoiceLiveCaptions', 'VoiceCaptionLine', 'VoiceCaptionDrawnLine', 'VoiceCaptionMotion', 'VoiceCaptionLayoutCache', 'VoiceRecognitionTimingsDialog', 'VoiceReplyAvailability', 'VoiceRepairAction']]
sources.append(snapshot(prefix + 'data/diagnostics/FrameEffectsGuard.kt'))
test_classes = ['VoiceMicrophoneAppearanceTest', 'VoiceActivityMotionTest', 'VoiceRecognitionProcessorChoiceTest', 'VoiceWaveActivityTest', 'VoiceRecognitionSelectionTest', 'VoiceLanguageSetupTest', 'VoicePortugueseSettingsTest']
tests = [snapshot(test_prefix + 'presentation/ui/voice/' + name + '.kt') for name in test_classes]
choice_path = prefix + 'presentation/ui/voice/VoiceChatScreen.kt'
choice_raw = (ROOT / choice_path).read_text()
start = choice_raw.index('@Composable\ninternal fun VoiceChoice(')
end = choice_raw.index('\n@Composable', start + 1)
choice = choice_raw[start:end]
for path, raw, declaration in [(choice_path, choice_raw, choice)]:
    manifest['extractions'].append({'path': path, 'parent_sha256': hashlib.sha256(raw.encode()).hexdigest(), 'declaration_sha256': hashlib.sha256(declaration.encode()).hexdigest()})
ports = {
    'VoiceChoice.kt': '''package dev.chungjungsoo.gptmobile.presentation.ui.voice
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
''' + choice,
    'PopupPort.kt': '''package dev.chungjungsoo.gptmobile.presentation.common
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
@Composable fun FadingDropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded, onDismissRequest, modifier, content = content)
}
'''
}
def extracted(path, start_text, end_text):
    raw = (ROOT / path).read_text()
    start = raw.index(start_text)
    end = raw.index(end_text, start + len(start_text))
    declaration = raw[start:end]
    manifest['extractions'].append({'path': path, 'parent_sha256': hashlib.sha256(raw.encode()).hexdigest(), 'declaration_sha256': hashlib.sha256(declaration.encode()).hexdigest(), 'name': start_text})
    return declaration

switch_start = choice_raw.index('@Composable\ninternal fun VoiceSettingSwitch(')
switch_end = choice_raw.index('\n@Composable', switch_start + 1)
switch = choice_raw[switch_start:switch_end]
manifest['extractions'].append({'path': choice_path, 'parent_sha256': hashlib.sha256(choice_raw.encode()).hexdigest(), 'declaration_sha256': hashlib.sha256(switch.encode()).hexdigest(), 'name': 'VoiceSettingSwitch'})
ports['SettingsSwitch.kt'] = """package dev.chungjungsoo.gptmobile.presentation.ui.voice
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
""" + switch
ports['ProfilePort.kt'] = 'package dev.chungjungsoo.gptmobile.data.database.entity\ndata class PlatformV2(val uid: String, val name: String, val model: String, val enabled: Boolean = true)\n'
for name, value in ports.items():
    path = SOURCES / name
    path.write_text(value)
    manifest['ports_sha256'][name] = hashlib.sha256(value.encode()).hexdigest()
    sources.append(path)

tests.append(snapshot(test_prefix + 'presentation/ui/voice/VoiceTranslationRecognitionSetupTest.kt'))
test_classes.append('VoiceTranslationRecognitionSetupTest')
PLAYBACK = Path('/workspace/scratch/c2fba99f511e/validation/app-routing/playback/tests.jar')
cp = str(PLAYBACK) + ':' + str(CORE) + ':' + str(RESOURCES / 'resource-classes') + ':' + (RESOURCES / 'classpath.txt').read_text().strip() + ':' + ':'.join(str(p) for p in sorted(CORE.with_name('aar-jars').glob('*.jar')))
(CORE.with_name('manifest.json')).read_text()
compiler = [JAVA, '-Xmx512m', '-XX:MaxMetaspaceSize=256m', '-cp', str(DEPS / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-Xplugin=' + str(DEPS / 'kotlin-compose-compiler-plugin-embeddable-2.4.20.jar')]

def run(name, command):
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (OUT / (name + '.log')).write_text(result.stdout)
    manifest[name + '_exit'] = result.returncode
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(name, result.returncode, flush=True)
    print(result.stdout[-11000:], flush=True)
    if result.returncode:
        sys.exit(result.returncode)
    return result.stdout

production = OUT / 'production.jar'
test_jar = OUT / 'tests.jar'
run('production-compile', compiler + ['-module-name', 'voice_ui_production', '-classpath', cp, '-Xfriend-paths=' + str(CORE) + ',' + str(PLAYBACK), '-d', str(production)] + list(map(str, sources)))
run('test-compile', compiler + ['-module-name', 'voice_ui_test', '-classpath', str(production) + ':' + cp, '-Xfriend-paths=' + str(CORE) + ',' + str(PLAYBACK) + ',' + str(production), '-d', str(test_jar)] + list(map(str, tests)))
output = run('junit', [JAVA, '-ea', '-Xmx512m', '-Drobolectric.offline=true', '-Drobolectric.dependency.dir=/workspace/scratch/a172372ea80c/validation/robolectric', '-cp', str(RESOURCES / 'test-config') + ':' + str(test_jar) + ':' + str(production) + ':' + cp, 'org.junit.runner.JUnitCore'] + ['dev.chungjungsoo.gptmobile.presentation.ui.voice.' + name for name in test_classes])
manifest['tests_passed'] = int(re.search(r'OK \((\d+) tests?\)', output).group(1))
(OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
