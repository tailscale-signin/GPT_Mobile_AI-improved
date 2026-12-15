"""Bounded, source-bound compile of the c8 About/SettingItem production files.

This is compile qualification only. It does not build an Android application or
claim rendering, resources, navigation, clipboard, or popup runtime coverage.
"""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path('/workspace/scratch/4247bb0f2d63/repo')
REVISION = 'c8b891c14eda2cc9c920ba43858f9ee30d5300ba'
OUT = Path('/workspace/scratch/4247bb0f2d63/ux-about-validation/c8-api')
CACHED = Path('/workspace/scratch/4247bb0f2d63/ux-composer-validation/ui-api-final')
DEPS = Path('/workspace/scratch/d3f8f6a481d5/jvm-deps')
BASE = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'


def digest(value):
    return hashlib.sha256(value).hexdigest()


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT)


def source(path):
    return git('show', f'{REVISION}:{path}')


def main():
    sources = OUT / 'sources'
    sources.mkdir(parents=True, exist_ok=True)
    cached_receipt = json.loads((CACHED / 'receipt.json').read_text())
    metadata = source('gradle/verification-metadata.xml')
    verified = {
        element.attrib['value'] for element in ET.fromstring(metadata).iter()
        if element.tag.endswith('}sha256')
    }
    manifest = {
        'scope': 'Compile whole production AboutScreen.kt and SettingItem.kt against cached verified Compose APIs, including whole ThemeIcon.kt and SettingSearchFocus.kt. No SettingItem port or app binary/classpath is used.',
        'revision': REVISION,
        'tree': git('rev-parse', f'{REVISION}^{{tree}}').decode().strip(),
        'verification_metadata_sha256': digest(metadata),
        'sources': {},
        'ports': {},
        'dependencies': {},
        'extracted_api_jars': {},
        'limits': [
            'Compile-only; no Android Gradle build, emulator or device execution.',
            'Generated R identifiers are a compile boundary; Android resource linking is not executed.',
            'FadingAlertDialog uses its exact production signature with an empty implementation boundary.',
            'Popup rendering, navigation callbacks, clipboard and app integration are not exercised.',
            'The repository full-build memory gate remains unchanged.'
        ]
    }
    production = (
        'presentation/ui/setting/AboutScreen.kt',
        'presentation/common/SettingItem.kt',
        'presentation/common/ThemeIcon.kt',
        'presentation/common/SettingSearchFocus.kt',
    )
    all_source = []
    for relative in production:
        path = BASE + relative
        raw = source(path)
        destination = sources / Path(path).name
        destination.write_bytes(raw)
        manifest['sources'][path] = {
            'git_blob': git('rev-parse', f'{REVISION}:{path}').decode().strip(),
            'sha256': digest(raw),
            'whole_file': True,
        }
        all_source.append(raw.decode())

    # Preserve the production popup signature exactly; its implementation is out
    # of scope. SettingItem itself is never replaced or trimmed.
    popup_path = BASE + 'presentation/common/FadingPopups.kt'
    popup = source(popup_path).decode()
    start = popup.index('@Composable\nfun FadingAlertDialog(')
    end = popup.index(') {', start) + 1
    signature = popup[start:end]
    popup_port = (
        'package dev.chungjungsoo.gptmobile.presentation.common\n'
        'import androidx.compose.runtime.Composable\n'
        'import androidx.compose.ui.Modifier\n'
        'import androidx.compose.ui.graphics.Shape\n'
        'import androidx.compose.material3.AlertDialogDefaults\n'
        'import androidx.compose.ui.window.DialogProperties\n\n'
        + signature + ' {}\n'
    )
    (sources / 'PopupImplementationPort.kt').write_text(popup_port)
    manifest['ports']['PopupImplementationPort.kt'] = {
        'kind': 'Only FadingAlertDialog body is ported; signature copied from pinned production source.',
        'source': popup_path,
        'source_sha256': digest(popup.encode()),
        'signature_sha256': digest(signature.encode()),
        'port_sha256': digest(popup_port.encode()),
    }

    references = sorted(set(re.findall(r'R\.(string|drawable)\.(\w+)', '\n'.join(all_source))))
    resource_port = 'package dev.chungjungsoo.gptmobile\nobject R {\n'
    for kind in ('string', 'drawable'):
        resource_port += f'    object {kind} {{\n'
        for index, (resource_kind, name) in enumerate(references, start=1):
            if resource_kind == kind:
                resource_port += f'        const val {name}: Int = {index}\n'
        resource_port += '    }\n'
    resource_port += '}\n'
    (sources / 'ResourceIdsPort.kt').write_text(resource_port)
    manifest['ports']['ResourceIdsPort.kt'] = {
        'kind': 'Compile-only generated R identifiers; no aapt/resource-runtime claim.',
        'identifiers': [f'R.{kind}.{name}' for kind, name in references],
        'port_sha256': digest(resource_port.encode()),
    }

    # Reuse the earlier API dependency provenance and verify every original
    # artifact again against this revision's verification metadata. Avoid older
    # duplicate versions that happened to be present in the cache.
    classpath = []
    plugin = None
    duplicate_older = (
        '/androidx.annotation/annotation-jvm/1.9.1/',
        '/androidx.annotation/annotation-experimental/1.4.1/',
        '/androidx.core/core-ktx/1.18.0/',
        '/androidx.navigationevent/navigationevent-android/1.0.0/',
        '/androidx.navigationevent/navigationevent-compose-android/1.0.0/',
    )
    for location, expected in cached_receipt['dependencies'].items():
        if any(part in location for part in duplicate_older):
            continue
        path = Path(location)
        raw = path.read_bytes()
        checksum = digest(raw)
        assert checksum == expected, f'Cached dependency changed: {path}'
        android_platform = path.name == 'android.jar'
        assert android_platform or checksum in verified, f'Dependency is not verified: {path}'
        manifest['dependencies'][str(path)] = {
            'sha256': checksum,
            'verification': 'Cached API-37 SDK hash retained from prior API receipt' if android_platform else 'Pinned repository verification-metadata.xml'
        }
        if 'kotlin-compose-compiler-plugin-embeddable' in path.name:
            plugin = path
            continue
        if path.suffix == '.aar':
            with zipfile.ZipFile(path) as archive:
                if 'classes.jar' not in archive.namelist():
                    continue
                api_bytes = archive.read('classes.jar')
            target = OUT / 'jars' / f'{path.parent.parent.parent.name}-{path.parent.parent.name}.jar'
            target.parent.mkdir(exist_ok=True)
            target.write_bytes(api_bytes)
            manifest['extracted_api_jars'][str(target)] = {'sha256': digest(api_bytes), 'artifact': str(path)}
            classpath.append(str(target))
        else:
            classpath.append(str(path))
    assert plugin is not None
    for name in (
        'kotlin-compiler-embeddable-2.4.20.jar',
        'kotlin-stdlib-2.4.20.jar',
        'kotlin-reflect-2.4.10.jar',
        'kotlin-script-runtime-2.4.20.jar',
        'kotlinx-coroutines-core-jvm-1.11.0.jar',
        'kotlinx-coroutines-android-1.11.0.jar',
        'annotations-23.0.0.jar',
    ):
        path = DEPS / name
        checksum = digest(path.read_bytes())
        assert checksum in verified, f'Compiler/runtime dependency is not verified: {path}'
        manifest['dependencies'][str(path)] = {'sha256': checksum, 'verification': 'Pinned repository verification-metadata.xml'}
        classpath.append(str(path))
    cp = os.pathsep.join(classpath)
    command = [
        'java', '-Xmx768m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp,
        '-Xplugin=' + str(plugin), '-d', str(OUT / 'classes'),
        *map(str, sorted(sources.glob('*.kt'))),
    ]
    manifest['command'] = command
    manifest['compiler_heap_mib'] = 768
    manifest['runner_sha256'] = digest(Path(__file__).read_bytes())
    try:
        run = subprocess.run(command, cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120)
        output = run.stdout
        exit_code = run.returncode
    except subprocess.TimeoutExpired as error:
        output = error.stdout or b''
        if isinstance(output, bytes):
            output = output.decode(errors='replace')
        output += '\nBounded 120-second compile timeout reached.\n'
        exit_code = 124
    (OUT / 'compile.log').write_text(output)
    manifest['exit_code'] = exit_code
    manifest['compile_log_sha256'] = digest(output.encode())
    manifest['sources_unchanged'] = all(digest(source(path)) == info['sha256'] for path, info in manifest['sources'].items())
    manifest['status'] = 'PASS' if exit_code == 0 and manifest['sources_unchanged'] else 'FAIL'
    (OUT / 'receipt.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(output[:10000])
    print(json.dumps({'status': manifest['status'], 'exit_code': exit_code, 'revision': REVISION, 'receipt': str(OUT / 'receipt.json'), 'source_count': len(manifest['sources']), 'ports': list(manifest['ports'])}, indent=2))
    return exit_code


if __name__ == '__main__':
    raise SystemExit(main())
