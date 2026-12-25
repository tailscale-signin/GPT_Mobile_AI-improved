#!/usr/bin/env python3
"""Dependency-free checks for workflow discovery, Action pins and required gate."""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def check_ruleset(payload):
    errors = []
    rules = {rule.get('type'): rule.get('parameters', {}) for rule in payload.get('rules', [])}
    pull_request = rules.get('pull_request', {})
    if pull_request.get('required_approving_review_count', 0) < 1:
        errors.append('main-ruleset.json: at least one approving review is required')
    for field in ('dismiss_stale_reviews_on_push', 'require_last_push_approval', 'required_review_thread_resolution'):
        if pull_request.get(field) is not True:
            errors.append(f'main-ruleset.json: {field} must remain enabled')
    required = {item.get('context') for item in rules.get('required_status_checks', {}).get('required_status_checks', [])}
    for context in ('Required verification', 'Analyze (java-kotlin)'):
        if context not in required:
            errors.append(f'main-ruleset.json: missing required check {context}')
    return errors


def check_text(text, path):
    errors = []
    for line, action in enumerate(text.splitlines(), 1):
        match = re.search(r'\buses:\s*[\"\']?([^\s\"\']+)', action)
        if match and not match[1].startswith('./') and not re.fullmatch(r'[^@]+@[a-f0-9]{40}', match[1]):
            errors.append(f'{path}:{line}: Action must be pinned to a full commit SHA')
    if path.endswith('.yml') and '/workflows/' in path:
        if not re.search(r'^permissions:', text, re.M):
            errors.append(f'{path}: explicit workflow permissions required')
        if re.search(r'^\s*permissions:\s*write-all', text, re.M):
            errors.append(f'{path}: write-all is prohibited')
        if not re.search(r'^concurrency:', text, re.M):
            errors.append(f'{path}: concurrency policy required')
        for job in re.split(r'^  [\w-]+:\s*$', text.split('\njobs:', 1)[-1], flags=re.M)[1:]:
            if re.search(r'^    runs-on:', job, re.M) and not re.search(r'^    timeout-minutes:', job, re.M):
                errors.append(f'{path}: runner job requires timeout-minutes')
            # GitHub evaluates job-level env before a runner context exists.
            # Step env/run/with may use it; model paths can be set in GITHUB_ENV.
            job_environment = False
            for line in job.splitlines():
                if line.strip() and not line.lstrip().startswith('#') and len(line) - len(line.lstrip()) <= 4:
                    job_environment = re.match(r'^    env:', line) is not None
                if job_environment and re.search(r'\$\{\{\s*runner(?:\.|\[)', line):
                    errors.append(f'{path}: runner context is unavailable in job-level env; configure it in a step')
            manual_android = 'uses: android-actions/setup-android@' in job or 'android-device]' in job
            if manual_android:
                provision = job.find('python3 scripts/provision_memory_model.py')
                build = re.search(r'(?m)^\s*(?:-\s*)?(?:run:\s*)?(?:\./gradlew\b|bash gradlew\b|bash scripts/(?:run_gradle|validate)|python3 scripts/build_metrics)', job)
                # Standalone companion tasks do not consume the app's memory model.
                gradle_lines = [line.strip() for line in job.splitlines() if 'gradlew' in line]
                companion_only = bool(gradle_lines) and all(
                    re.fullmatch(r'-?\s*run:\s*bash gradlew :(?:(?:image-plugin|maps-plugin):(?:testDebugUnitTest|assembleRelease)|document-plugin:assembleRelease)', line)
                    for line in gradle_lines
                )
                if build and not companion_only and (provision < 0 or provision > build.start()):
                    errors.append(f'{path}: Android jobs must provision the verified memory model before Gradle')
    return errors


def main():
    errors = []
    for path in sorted((ROOT / '.github').rglob('*.yml')):
        relative = path.relative_to(ROOT).as_posix()
        if '/workflows/' in relative and path.parent != ROOT / '.github/workflows':
            errors.append(f'{relative}: workflow entry point must be directly in .github/workflows')
        if '/workflows/' in relative or '/actions/' in relative:
            errors.extend(check_text(path.read_text(), relative))
    for path in (ROOT / '.github/workflows').rglob('*.yaml'):
        errors.append(f'{path.name}: use .yml consistently so the policy checks cover every workflow')
    canonical = (ROOT / '.github/workflows/pr-validation.yml').read_text()
    for required in ('  merge_group:', '  push:', '    name: Required verification', '    if: always()', 'VERIFICATION_NEEDS: ${{ toJSON(needs) }}'):
        if required not in canonical:
            errors.append(f'pr-validation.yml missing {required.strip()}')
    if 'paths-ignore:' in canonical or re.search(r'^    paths:', canonical, re.M):
        errors.append('Required verification must run for every change')
    try:
        errors.extend(check_ruleset(json.loads((ROOT / 'docs/ci-cd/main-ruleset.json').read_text())))
    except (OSError, TypeError, ValueError, json.JSONDecodeError):
        errors.append('main-ruleset.json: valid candidate ruleset required')
    print('\n'.join(errors) if errors else 'CI policy passed')
    return bool(errors)


if __name__ == '__main__':
    sys.exit(main())
