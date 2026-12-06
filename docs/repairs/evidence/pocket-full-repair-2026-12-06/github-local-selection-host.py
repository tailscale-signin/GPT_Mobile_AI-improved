import hashlib
import json
from pathlib import Path
import subprocess
import argparse

parser = argparse.ArgumentParser()
parser.add_argument('--repo', type=Path, required=True)
parser.add_argument('--deps', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
options = parser.parse_args()
root = options.repo
out = options.out
sources = out / 'sources'
sources.mkdir(parents=True, exist_ok=True)
main = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': 'Exact selection, exception, readiness and tests; source-sliced normalization/package detection; repository/DTO/metadata ports exclude Room, on-disk metadata serialization, native runtime and ChatRepository integration.', 'sources': [], 'ports': []}

def write(path, transform=None, scope='Whole source'):
    original = (root / path).read_text()
    compiled = transform(original) if transform else original
    (sources / Path(path).name).write_text(compiled)
    receipt['sources'].append({'path': path, 'sha256': hashlib.sha256(original.encode()).hexdigest(), 'compiled_sha256': hashlib.sha256(compiled.encode()).hexdigest(), 'scope': scope})

def between(code, start, end):
    first = code.index(start)
    return code[first:code.index(end, first)]

write(main + 'localmodel/LocalModelSelection.kt')
write(main + 'localmodel/LocalModelSelectionException.kt')
write(main + 'localruntime/LocalReadinessFailure.kt')
write(test + 'localmodel/LocalModelSelectionTest.kt')
write(main + 'localruntime/LocalAccelerators.kt', lambda code: 'package dev.chungjungsoo.gptmobile.data.localruntime\nobject LocalAccelerators {\n' + between(code, '    const val CPU', '    fun isGpu') + between(code, '    fun normalize(', '    fun selectable(') + '}\n', 'Exact constants and normalize; other capability policy excluded')
write(main + 'localmodel/LocalModelPackages.kt', lambda code: 'package dev.chungjungsoo.gptmobile.data.localmodel\nimport java.io.File\nobject LocalModelPackages {\n' + between(code, '    fun npuSoc(', '    /**\n     * An imported') + between(code, '    suspend fun isCompiledNpuPackage(', '    /**\n     * Accept an installed') + '}\n', 'Exact artifact-name and legacy-package detection; catalog transforms excluded')
write(main + 'localruntime/LocalMemoryEstimate.kt', lambda code: 'package dev.chungjungsoo.gptmobile.data.localruntime\n' + code[code.index('internal fun Throwable.isLocalMemoryAdmissionFailure'):], 'Exact memory-failure cause predicate; estimate and native receipt excluded')

ports = {
    'LocalModelPort.kt': '''package dev.chungjungsoo.gptmobile.data.database.entity
data class LocalModel(val fileName: String)
''',
    'CatalogEntryPort.kt': '''package dev.chungjungsoo.gptmobile.data.catalog
data class CatalogEntry(val id: String, val displayName: String, val variantLabel: String)
''',
    'MetadataPort.kt': '''package dev.chungjungsoo.gptmobile.data.localmodel
import java.io.File
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
internal object LocalModelMetadata {
    private val entries = mutableMapOf<String, CatalogEntry>()
    fun save(directory: File, entry: CatalogEntry) { entries[directory.absolutePath] = entry }
    fun readFromDirectory(directory: File): CatalogEntry? = entries[directory.absolutePath]
}
''',
    'RepositoryPort.kt': '''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.database.entity.LocalModel
import dev.chungjungsoo.gptmobile.data.catalog.CatalogEntry
interface LocalModelRepository {
    suspend fun getById(catalogEntryId: String): LocalModel?
    suspend fun resolveDownloadedPath(catalogEntryId: String): String?
    suspend fun startDownload(entry: CatalogEntry)
}
class FakeLocalModelRepository(private val downloadedPaths: Map<String, String> = emptyMap()) : LocalModelRepository {
    val startDownloadCalls = mutableListOf<String>()
    override suspend fun getById(catalogEntryId: String): LocalModel? = null
    override suspend fun resolveDownloadedPath(catalogEntryId: String): String? = downloadedPaths[catalogEntryId]
    override suspend fun startDownload(entry: CatalogEntry) { startDownloadCalls += entry.id }
}
''',
    'MemoryExceptionPort.kt': '''package dev.chungjungsoo.gptmobile.data.localruntime
internal class LocalMemoryAdmissionException(message: String) : IllegalStateException(message)
'''
}
for name, code in ports.items():
    (sources / name).write_text(code)
    receipt['ports'].append({'name': name, 'sha256': hashlib.sha256(code.encode()).hexdigest(), 'source': code})
jars = sorted(options.deps.glob('*.jar'))
classpath = ':'.join(map(str, jars))
command = ['java', '-Xmx512m', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath, '-d', str(out / 'tests.jar')] + list(map(str, sorted(sources.glob('*.kt'))))
compiled = subprocess.run(command, text=True, capture_output=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if compiled.returncode:
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    raise SystemExit(compiled.returncode)
tested = subprocess.run(['java', '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + classpath, 'org.junit.runner.JUnitCore', 'dev.chungjungsoo.gptmobile.data.localmodel.LocalModelSelectionTest'], text=True, capture_output=True)
(out / 'junit.log').write_text(tested.stdout + tested.stderr)
receipt['test_exit'] = tested.returncode
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(tested.stdout + tested.stderr)
raise SystemExit(tested.returncode)
