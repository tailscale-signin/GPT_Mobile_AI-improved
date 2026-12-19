"""Validate prerequisites carried by an already authorized acceptance contract.

Dependencies constrain execution order. They cannot create requirements, grants,
or passing evidence, and an omitted dependency list retains the legacy contract.
"""


def ordered(requirements):
    by_id = {row['id']: row for row in requirements}
    pending = {}
    for row in requirements:
        values = row.get('depends_on', [])
        if (not isinstance(values, list) or len(values) > 32
                or any(not isinstance(value, str) or value not in by_id or value == row['id'] for value in values)
                or len(set(values)) != len(values)):
            raise ValueError('Acceptance dependencies must name up to 32 distinct other accepted requirements')
        if row.get('phase', 'PRE_MERGE') == 'PRE_MERGE' and any(
                by_id[value].get('phase', 'PRE_MERGE') == 'POST_MERGE' for value in values):
            raise ValueError('Pre-merge acceptance cannot depend on post-merge evidence')
        pending[row['id']] = set(values)
    result, observed = [], set()
    while pending:
        wave = [key for key, needs in pending.items() if needs <= observed]
        if not wave:
            raise ValueError('Acceptance dependencies must be acyclic')
        result.extend(wave)
        observed.update(wave)
        for key in wave:
            del pending[key]
    return result


def package_dependencies(rows, accepted):
    """Project accepted requirement prerequisites onto the proposed work graph."""
    ordered(list(accepted.values()))
    owners = {}
    for row in rows:
        for key in row['requirement_ids']:
            owners.setdefault(key, set()).add(row['id'])
    for row in rows:
        inherited = {owner for key in row['requirement_ids']
                     for dependency in accepted[key].get('depends_on', [])
                     for owner in owners.get(dependency, ()) if owner != row['id']}
        # Preserve an explicitly ordered legacy graph. Added prerequisites are
        # deterministic even when a requirement maps to several work packages.
        row['depends_on'] += sorted(inherited - set(row['depends_on']))
    return rows
