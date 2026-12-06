"""Task-first source batches with fair progress across repository directories."""
from collections import Counter, defaultdict, deque


ESSENTIAL = frozenset({'readme.md', 'agents.md', 'build.gradle', 'build.gradle.kts', 'settings.gradle.kts',
                       'package.json', 'pyproject.toml', 'cargo.toml', 'go.mod', 'androidmanifest.xml',
                       'mainactivity.kt', 'cmakelists.txt'})


def batch_paths(manifest, fragments, preferred, limit):
    pending = set(manifest) - fragments.keys()
    chosen = []
    for path in list(preferred) + sorted(p for p in pending if p.rsplit('/', 1)[-1].lower() in ESSENTIAL):
        if path in pending:
            chosen.append(path)
            pending.remove(path)
            if len(chosen) == limit:
                return chosen
    group = lambda path: path.split('/', 1)[0] if '/' in path else '.'
    totals = Counter(group(path) for path in manifest)
    processed = Counter(group(path) for path in fragments.keys() | set(chosen) if path in manifest)
    groups = defaultdict(deque)
    for path in sorted(pending):
        groups[group(path)].append(path)
    while groups and len(chosen) < limit:
        key = min(groups, key=lambda name: (processed[name] / totals[name], processed[name], name))
        chosen.append(groups[key].popleft())
        processed[key] += 1
        if not groups[key]:
            del groups[key]
    return chosen
