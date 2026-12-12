#!/usr/bin/env python3
"""Render the public Android release body from the exact reviewed Git tree."""
import argparse
import json
from pathlib import Path
import re
import subprocess

from check_release_scope import DISCLOSURE, changed_paths, validate

BODY_BYTES = 60 * 1024


def render(root, repository, candidate, tag):
    def git(*args):
        return subprocess.check_output(['git', *args], cwd=root)

    def source(path):
        return git('show', candidate + ':' + path).decode('utf-8')

    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository):
        raise ValueError('Invalid GitHub repository')
    if not re.fullmatch('[0-9a-f]{40}', candidate) or git('rev-parse', 'HEAD').decode().strip() != candidate:
        raise ValueError('Release notes require the exact checked-out candidate')
    version = re.search(r'versionName = "([0-9.]+)"', source('app/build.gradle.kts'))
    if not version or tag != 'v' + version[1]:
        raise ValueError('Release notes tag differs from the Android candidate version')
    notes = source('RELEASE_NOTES.md').replace('\r\n', '\n')
    link = f'https://github.com/{repository}'
    header = [f'Android release {tag} from [`{candidate[:12]}`]({link}/commit/{candidate}).']
    manifest = json.loads(source('release-scope.json')) if git('ls-tree', candidate, '--', 'release-scope.json') else {}
    scoped = manifest.get('qualification') == 'scoped'
    if manifest:
        paths = changed_paths(root, manifest['baseCommit'], candidate) if scoped else []
        validate(root, manifest, paths, read_text=source)
    if scoped:
        base = manifest['baseCommit']
        commits = int(git('rev-list', '--count', base + '..' + candidate))
        shallow = Path(git('rev-parse', '--path-format=absolute', '--git-path', 'shallow').decode().strip())
        if shallow.is_file() and set(shallow.read_bytes().split()) & set(git('rev-list', base + '..' + candidate).split()):
            raise ValueError('Fetch the complete release range before counting reviewed commits')
        commit_label = "commit" if commits == 1 else "commits"
        path_label = "path" if len(paths) == 1 else "paths"
        header.append(f'The [reviewed change range]({link}/compare/{base}...{candidate}) contains {commits:,} {commit_label} and {len(paths):,} changed {path_label}.')
    header.append(f'[Full reviewed release notes]({link}/blob/{candidate}/RELEASE_NOTES.md)')
    preamble = '\n\n'.join(header)
    body = preamble + '\n\n' + notes.strip() + '\n'
    if len(body.encode('utf-8')) <= BODY_BYTES:
        return body
    if scoped:
        scope_link = f'{link}/blob/{candidate}/release-scope.json'
        limitations = manifest['limitations']
        preamble += f'\n\n{DISCLOSURE}. The [release scope]({scope_link}) records {len(limitations)} qualification limitations.'
        detail = '\n\n' + '\n'.join('- ' + value for value in limitations) + '\n'
        if len((preamble + detail).encode('utf-8')) <= BODY_BYTES:
            return preamble + detail
    return preamble + '\n'


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repository', required=True)
    parser.add_argument('--commit', required=True)
    parser.add_argument('--tag', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    body = render(Path.cwd(), args.repository, args.commit, args.tag)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(body, encoding='utf-8', newline='\n')
