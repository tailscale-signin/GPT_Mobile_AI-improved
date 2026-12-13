#!/usr/bin/env python3
"""Execute the whole quality/profile recommendation owner and regression class.

Score/price/route DTOs and identity matching use source-exact production declarations.
Platform storage, model capacity catalogs, free-provider preflight and settings are boundary
ports. Compose preview/Use interaction, live privacy checks and dispatch authorization are
not qualified by this JVM test; normal route admission remains their production owner.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for old in source.glob('*.kt'):
        old.unlink()
    pins = json.loads((root / 'docs/repairs/evidence/open-issues-2026-12-12/adaptive-search-receipt.json').read_text())['dependencies']
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if sha(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    receipt = {'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'dependencies': pins,
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'runner_sha256': sha(Path(__file__).read_bytes())}
    mainbase = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = sha(raw)

    def select(path, start, end):
        raw = (root / mainbase / path).read_bytes()
        text = raw.decode()
        first = text.index(start)
        result = text[first:text.index(end, first)]
        receipt['declaration_slices'][path + '#' + start] = {'source_sha256': sha(raw), 'compiled_sha256': sha(result.encode()), 'start': start, 'end': end}
        return result

    header = lambda package: 'package dev.chungjungsoo.gptmobile.' + package + '\n'
    whole(mainbase + 'presentation/ui/home/ChatRouteChoice.kt')
    whole(mainbase + 'data/pricing/ModelPrice.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/home/ChatRouteChoiceTest.kt')
    slices = {
        'ScoreboardDtos.kt': header('data.benchmark') + 'import kotlinx.serialization.Serializable\n' + select('data/benchmark/BenchmarkScoreboard.kt', '@Serializable\nenum class ScoreboardKind', '\n/** Absolute, versioned'),
        'BenchmarkEnums.kt': header('data.benchmark') + 'import kotlinx.serialization.Serializable\n' + select('data/benchmark/BenchmarkModels.kt', '@Serializable\nenum class BenchmarkMode', '\ndata class BenchmarkProgress'),
        'GatewayDtos.kt': header('data.network.gateway') + 'import dev.chungjungsoo.gptmobile.data.github.GatewayActionReadinessEvidence\n' + select('data/network/gateway/GatewayAvailability.kt', 'internal enum class GatewayAvailabilityStatus', '\ninternal data class GatewayAvailabilityTarget'),
        'ProfileInsight.kt': header('presentation.ui.home') + '''
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.benchmark.ScoreboardEntry
import dev.chungjungsoo.gptmobile.data.pricing.ModelPrice
import dev.chungjungsoo.gptmobile.data.pricing.priceContextKey
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
''' + select('presentation/ui/home/NewChatInsightsViewModel.kt', 'internal data class ProfileInsight(', '\n\n@OptIn') + '\n' + select('presentation/ui/home/SelectPlatformUiState.kt', 'internal fun ProfileInsight.matches(', '\n\ninternal enum')
    }
    for name, body in slices.items():
        (source / name).write_text(body)
    ports = {
        'PlatformPort.kt': header('data.database.entity') + '''
import dev.chungjungsoo.gptmobile.data.model.ClientType
data class PlatformV2(val name: String, val uid: String, val model: String, val reasoning: Boolean = false, val compatibleType: ClientType = ClientType.OPENAI,
    val enabled: Boolean = true, val isFavorite: Boolean = false, val apiUrl: String = "", val providerConnectionUid: String? = null,
    val batchMode: Boolean = false, val openRouterRouting: String? = null)
''',
        'SettingsPort.kt': header('data.model') + 'class AppFeatureSettings\nenum class ClientType { OPENAI, ANTHROPIC, GOOGLE, GROQ, OPENROUTER, NVIDIA, LITERT_LM }\n',
        'CatalogPort.kt': header('data.agent.provider') + 'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nobject ProviderRouteCapacity { fun context(profile: PlatformV2): Int? = null }\n',
        'PreflightPort.kt': header('data.network') + 'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nobject FreeProviderPreflight { fun check(profile: PlatformV2): String? = null }\n',
        'ReadinessPort.kt': header('data.github') + 'class GatewayActionReadinessEvidence\n',
        'RunPort.kt': header('data.benchmark') + '''
import kotlinx.serialization.Serializable
@Serializable enum class BenchmarkExecutionPolicy { DIRECT, ASSISTED }
class BenchmarkRun(val samples: List<BenchmarkSample>)
class BenchmarkSample(val outcome: BenchmarkOutcome, val firstTextMs: Long?, val estimatedTokens: Boolean, val inputTokens: Int)
'''
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = sha(body.encode())
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21',
               '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode:
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.presentation.ui.home.ChatRouteChoiceTest']
    receipt['test_command'] = command
    result = subprocess.run(command, capture_output=True, text=True, timeout=60)
    log = result.stdout + result.stderr
    (out / 'junit.log').write_text(log)
    count = re.search(r'OK \((\d+) tests\)', log)
    receipt.update(test_exit=result.returncode, tests_run=int(count[1]) if count else None)
    for path, source_hash in receipt['whole_files'].items():
        if sha((root / path).read_bytes()) != source_hash:
            raise SystemExit('Source changed during host run: ' + path)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(log)
    return result.returncode


if __name__ == '__main__':
    raise SystemExit(main())
