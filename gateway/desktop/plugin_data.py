"""Bounded JSON, CSV and developer operations on pasted data only."""
from collections import Counter
import csv
from decimal import Decimal
import io
import json
import re


def _dump(value):
    return json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False)


def _unique(pairs):
    if len(dict(pairs)) != len(pairs):
        raise ValueError
    return dict(pairs)


def _json(text):
    value = json.loads(text, object_pairs_hook=_unique)
    todo = [(value, 0)]
    seen = 0
    while todo:
        item, depth = todo.pop()
        seen += 1
        if depth > 16 or seen > 4096:
            raise ValueError
        if isinstance(item, (list, dict)):
            todo.extend((child, depth + 1) for child in (item.values() if isinstance(item, dict) else item))
        elif isinstance(item, float) and not -float('inf') < item < float('inf'):
            raise ValueError
    return value


def json_format(text):
    return _dump(_json(text))


def json_lines(text):
    lines = [line for line in text.splitlines() if line.strip()]
    if len(lines) > 1024:
        raise ValueError
    return _dump([_json(line) for line in lines])


def json_pointers(text):
    result = {}
    size = 0

    def visit(node, path):
        nonlocal size
        if isinstance(node, (dict, list)) and node:
            for key, item in (node.items() if isinstance(node, dict) else enumerate(node)):
                visit(item, path + '/' + str(key).replace('~', '~0').replace('/', '~1'))
        else:
            size += len(path)
            if size > 65536:
                raise ValueError
            result[path] = node
    visit(_json(text), '')
    return _dump(result)


def _records(text):
    value = _json(text)
    if not isinstance(value, list) or not value or not all(isinstance(obj, dict) for obj in value):
        raise ValueError
    return value


def json_audit(text):
    rows = _records(text)
    filled, nulls = Counter(), Counter()
    for row in rows:
        for k, v in row.items():
            filled[k] += 1
            nulls[k] += v is None
    return _dump({key: {'missing': len(rows) - count, 'null': nulls[key]} for key, count in filled.items()})


def index_json(text):
    records = {}
    for row in _records(text):
        key = row['id']
        if type(key) not in (int, str) or str(key) in records:
            raise ValueError
        records[str(key)] = row
    return _dump(records)


def _table(text, delimiter=','):
    try:
        rows = list(csv.reader(io.StringIO(text, newline=''), delimiter=delimiter, strict=True))
    except csv.Error:
        raise ValueError from None
    if (not rows or not 1 <= len(rows[0]) <= 128 or len(rows) > 2048
            or any(len(row) != len(rows[0]) for row in rows)):
        raise ValueError
    return rows


def _csv(rows, delimiter=','):
    # Spreadsheet apps may interpret formula prefixes in imported text.
    # Preserve signed decimal numbers, neutralize other risky prefixes.
    def safe(value):
        if (value.lstrip().startswith(('=', '-', '+', '@'))
                and not re.fullmatch(r'[+-]?[0-9]+(?:\.[0-9]+)?', value)):
            return "'" + value
        return value
    output = io.StringIO(newline='')
    writer = csv.writer(output, delimiter=delimiter)
    for row in rows:
        writer.writerow([safe(x) for x in row])
    return output.getvalue().removesuffix('\r\n')


def json_csv(text):
    rows = _records(text)
    keys = list(dict.fromkeys(k for row in rows for k in row))
    if not keys or len(keys) > 128 or len(keys) * len(rows) > 16384:
        raise ValueError

    def cell(value):
        return value if isinstance(value, str) else json.dumps(value, ensure_ascii=False)
    return _csv([keys, *[[cell(row.get(k, '')) for k in keys] for row in rows]])


def csv_json(text):
    header, *rows = _table(text)
    if (len(header) != len(set(header)) or not all(k.strip() for k in header)
            or sum(map(len, header)) * len(rows) > 65536):
        raise ValueError
    return _dump([dict(zip(header, row)) for row in rows])


def tsv_csv(text):
    return _csv(_table(text, '\t'))


def csv_markdown(text):
    rows = _table(text)
    rows.insert(1, ['---'] * len(rows[0]))
    return '\n'.join('| ' + ' | '.join(
        ' '.join(cell.splitlines()).replace('\\', '\\\\').replace('|', '\\|') for cell in row
    ) + ' |' for row in rows)


def transpose(text):
    return _csv(zip(*_table(text)))


def distinct(text):
    header, *rows = _table(text)
    return _csv([header, *dict.fromkeys(tuple(row) for row in rows)])


def duplicate_ids(text):
    _, *rows = _table(text)
    counts = Counter(row[0] for row in rows)
    return _dump({k: v for k, v in counts.items() if v > 1})


def group_sums(text):
    header, *rows = _table(text)
    if len(header) != 2 or not rows or any(not re.fullmatch(r'[+-]?\d{1,14}(?:\.\d{1,8})?', v) for _, v in rows):
        raise ValueError
    totals = Counter()
    for key, value in rows:
        totals[key] += Decimal(value)
    return _csv([header] + [[k, str(v)] for k, v in totals.items()])


def columns(text):
    header, *rows = _table(text)
    result = [['column', 'filled', 'empty', 'unique_non_empty']]
    for name, values in zip(header, zip(*rows)):
        found = [v for v in values if v.strip()]
        result.append([name, str(len(found)), str(len(rows) - len(found)), str(len(set(found)))])
    if not rows:
        raise ValueError
    return _csv(result)


def sort_table(text):
    header, *rows = _table(text)
    return _csv([header] + sorted(rows, key=lambda row: row[0].casefold()))


def diff_stats(text):
    additions = removals = hunks = 0
    for line in text.splitlines():
        if line.startswith('@@ '):
            hunks += 1
        elif hunks and line.startswith('+') and not line.startswith('+++ '):
            additions += 1
        elif hunks and line.startswith('-') and not line.startswith('--- '):
            removals += 1
    if not hunks:
        raise ValueError
    return f'Hunks: {hunks}\nAdded: {additions}\nRemoved: {removals}\nNet: {additions - removals:+}'


def merge_markers(text):
    return '\n'.join(f'{i}  {line}' for i, line in enumerate(text.splitlines(), 1)
                     if line.startswith(('<<<<<<< ', '=======', '>>>>>>> ', '||||||| '))) or 'No conflict markers found.'


def tasks(text):
    return '\n'.join(f'{i}  {line.strip()}' for i, line in enumerate(text.splitlines(), 1)
                     if re.search(r'\b(?:TODO|FIXME|HACK|XXX)\b', line, re.I)) or 'No task markers found.'


def log_levels(text):
    hits = Counter()
    for line in text.splitlines():
        match = re.search(r'\b(TRACE|DEBUG|INFO|WARN(?:ING)?|ERROR|FATAL|CRITICAL)\b', line, re.I)
        level = match[0].upper() if match else 'Other'
        hits['WARN' if level == 'WARNING' else level] += 1
    return _dump(dict(hits.most_common()))


def changelog(text):
    groups = {}
    for line in text.splitlines():
        if not line.strip():
            continue
        match = re.fullmatch(r'([a-z]+)(\([^)]+\))?(!?): (.+)', line)
        group = ('breaking' if match[3] else match[1]) if match else 'other'
        body = ((match[2] or '') + ' ' + match[4]).strip() if match else line
        groups.setdefault(group, []).append('- ' + body)
    return '\n\n'.join('## ' + title.capitalize() + '\n' + '\n'.join(items) for title, items in groups.items())


def path_report(text):
    entries = [line.strip().replace('\\', '/').rsplit('/', 1)[-1] for line in text.splitlines() if line.strip()]
    counts = Counter((name.rsplit('.', 1)[-1].lower() if '.' in name[1:] else '(no extension)') for name in entries)
    return _dump(dict(counts.most_common()))


def editor_whitespace(text):
    rows = []
    for i, line in enumerate(text.splitlines(), 1):
        indent = line[:len(line) - len(line.lstrip())]
        mixed = ' ' in indent and '\t' in indent
        trailing = line != line.rstrip()
        if mixed or trailing:
            rows.append(f'{i}  ' + ', '.join(name for name, issue in (
                ('mixed indentation', mixed), ('trailing whitespace', trailing)) if issue))
    return '\n'.join(rows) or 'No indentation or trailing whitespace issues found.'
