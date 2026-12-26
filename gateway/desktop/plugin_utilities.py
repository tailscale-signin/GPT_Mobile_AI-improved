"""Local text, calendar, web and arithmetic helpers."""
import base64
import calendar
from collections import Counter
from datetime import date, datetime, timedelta, timezone
import html
import json
import math
import re
import statistics
import textwrap
import unicodedata
from urllib.parse import parse_qsl, quote, unquote, urlencode, urlsplit, urlunsplit

from desktop.plugin_creative import numbers


def word_count(text):
    return (f'Words: {len(text.split())}\nCharacters: {len(text)}\nLines: {len(text.splitlines())}\n'
            f'UTF-8 bytes: {len(text.encode("utf-8"))}')


def _lines(text):
    return [s.strip() for s in text.splitlines() if s.strip()]


def word_stats(text):
    counts = Counter(re.findall(r'\w+', text.casefold()))
    return '\n'.join(f'{n}  {word}' for word, n in counts.most_common(30)) or 'No words found.'


def repeated_phrases(text):
    words = re.findall(r'\w+', text.casefold())
    matches = Counter(zip(words, words[1:], words[2:]))
    return '\n'.join(f'{n}  {" ".join(words)}' for words, n in matches.most_common(30) if n > 1) or 'No repeated phrases.'


def speaking_time(text):
    rate, *lines = _lines(text)
    wpm, = numbers(rate, 1, integer=True)
    if not lines:
        raise ValueError
    seconds = round(sum(len(line.split()) for line in lines) * 60 / wpm)
    return f'{seconds // 60} min {seconds % 60} s'


def undo_wrap(text):
    groups = []
    for line in text.splitlines():
        if not line.strip():
            groups.append([])
        elif not groups:
            groups.append([line.strip()])
        else:
            groups[-1].append(line.strip())
    return '\n\n'.join(' '.join(g) for g in groups if g)


def line_wrap(text):
    return '\n'.join(textwrap.fill(line, width=72, break_on_hyphens=False) for line in text.splitlines())


def unique_lines(text):
    return '\n'.join(dict.fromkeys(_lines(text)))


def list_diff(text):
    a, b = text.replace('\r\n', '\n').split('\n---\n')
    left, right = set(_lines(a)), set(_lines(b))
    return json.dumps({'removed': sorted(left - right), 'added': sorted(right - left),
                       'unchanged': sorted(left & right)}, indent=2, ensure_ascii=False)


def slug(text):
    raw = unicodedata.normalize('NFKD', text.casefold()).encode('ascii', 'ignore').decode()
    value = re.sub('[^a-z0-9]+', '-', raw).strip('-')
    if not value:
        raise ValueError
    return value


def codepoints(text):
    if len(text) > 512:
        raise ValueError
    return '\n'.join(f'U+{ord(c):04X}  {unicodedata.name(c, "Unnamed")}  {unicodedata.category(c)}' for c in text)


def smart_punctuation(text):
    return text.translate(str.maketrans({'“': '"', '”': '"', '‘': "'", '’': "'", '–': '-', '—': '--',
                                         '…': '...', ' ': ' ', '​': '', '‑': '-'}))


def outline(text):
    items = []
    fence = None
    for line in _lines(text):
        if line.startswith(('~~~', chr(96) * 3)):
            if not fence:
                fence = line[:3]
            elif line.startswith(fence):
                fence = None
        elif not fence and (heading := re.fullmatch('(#{1,6}) +(.+)', line)):
            items.append('  ' * (len(heading[1]) - 1) + '- ' + heading[2])
    return '\n'.join(items) or 'No headings found.'


def checklist(text):
    return '\n'.join('- [ ] ' + line for line in _lines(text))


def progress(text):
    matches = [re.fullmatch(r'[-*+] \[([ xX])\] (.+)', line) for line in _lines(text)]
    tasks = [task for task in matches if task]
    if not tasks:
        raise ValueError
    left = [task[2] for task in tasks if task[1] == ' ']
    return '\n'.join([f'{len(tasks) - len(left)} of {len(tasks)} complete'] + ['- ' + line for line in left])


def footnotes(text):
    return '\n'.join(f'[^{i}]: {line}' for i, line in enumerate(dict.fromkeys(_lines(text)), 1))


def code_fence(text):
    tick = chr(96)
    length = max((len(m[0]) + 1 for m in re.finditer(tick + '+', text)), default=3)
    fence = tick * max(length, 3)
    return fence + '\n' + text + '\n' + fence


def blockquote(text):
    return '\n'.join('> ' + line for line in text.splitlines())


def _url(text):
    value = urlsplit(text.strip())
    if (value.scheme not in {'http', 'https'} or not value.hostname or value.username is not None
            or any(c.isspace() for c in value.netloc) or '\\' in value.netloc):
        raise ValueError
    return value


def url_parts(text):
    value = _url(text)
    return json.dumps(dict(scheme=value.scheme, host=value.hostname, port=value.port,
                           path=value.path, query=value.query, fragment=value.fragment), indent=2, ensure_ascii=False)


def clean_url(text):
    value = _url(text)
    pairs = parse_qsl(value.query, keep_blank_values=True, errors='strict')
    return urlunsplit(value._replace(query=urlencode([(k, v) for k, v in pairs
                      if not k.lower().startswith('utm_') and k.lower() not in ('gclid', 'fbclid', 'msclkid')])))


def query_values(text):
    pairs = parse_qsl(_url(text).query, keep_blank_values=True, errors='strict')
    result = {}
    for k, v in pairs:
        result.setdefault(k, []).append(v)
    return json.dumps(result, indent=2, ensure_ascii=False)


def extract_urls(text):
    links = [m[0].rstrip('.,;:!?)') for m in re.finditer(r'https?://[^\s<>"\']+', text, re.I)]
    return '\n'.join(dict.fromkeys(links)) or 'No HTTP links found.'


def url_encode(text):
    return quote(text, safe='')


def url_decode(text):
    if re.search(r'%(?![0-9a-fA-F]{2})', text):
        raise ValueError
    return unquote(text, errors='strict')


def b64_encode(text):
    return base64.b64encode(text.encode()).decode()


def b64_decode(text):
    return base64.b64decode(''.join(text.split()), validate=True).decode()


def hex_text(text):
    return text.encode().hex(' ')


def unhex(text):
    return bytes.fromhex(text).decode('utf-8')


def json_literal(text):
    return json.dumps(text, ensure_ascii=False)


def date_diff(text):
    start, end = map(date.fromisoformat, text.split())
    return f'{(end - start).days} days'


def date_shift(text):
    start, days = text.split()
    return (date.fromisoformat(start) + timedelta(days=int(days))).isoformat()


def weekdays(text):
    start, end = map(date.fromisoformat, text.split())
    if end < start:
        raise ValueError
    weeks, extra = divmod((end - start).days + 1, 7)
    business = weeks * 5 + sum((start.weekday() + i) % 7 < 5 for i in range(extra))
    return f'{business} weekdays'


def date_info(text):
    value = date.fromisoformat(text.strip())
    year, week, weekday = value.isocalendar()
    return f'{calendar.day_name[weekday - 1]}\nISO week {year}-W{week:02}\nDay {value.timetuple().tm_yday} of the year'


def month(text):
    year, month = numbers(text, 2, integer=True)
    if not 1 <= year <= 9999 or month > 12:
        raise ValueError
    return calendar.TextCalendar().formatmonth(year, month).rstrip()


def unix_time(text):
    stamp = datetime.fromisoformat(text.strip())
    if stamp.tzinfo is None:
        raise ValueError
    return f'{stamp.timestamp():.3f} seconds'


def utc_iso(text):
    return datetime.fromtimestamp(float(text), timezone.utc).isoformat()


def offset_time(text):
    stamp, offset = text.split()
    value = datetime.fromisoformat(stamp)
    if value.tzinfo is None:
        raise ValueError
    return value.astimezone(timezone(timedelta(minutes=int(offset)))).isoformat()


def _series(text):
    return numbers(text, len(text.split()), positive=False)


def summary(text):
    values = _series(text)
    return (f'Count: {len(values)}\nMean: {statistics.fmean(values):.8g}\nMedian: {statistics.median(values):.8g}\n'
            f'Minimum: {min(values):.8g}\nMaximum: {max(values):.8g}\nPopulation SD: {statistics.pstdev(values):.8g}')


def moving_average(text):
    width, *values = _series(text)
    if not width.is_integer() or not 1 <= width <= len(values):
        raise ValueError
    n = int(width)
    total = math.fsum(values[:n])
    results = [total / n]
    for i in range(n, len(values)):
        total += values[i] - values[i - n]
        results.append(total / n)
    return '\n'.join(f'{v:.8g}' for v in results)


def percent_change(text):
    before, after = numbers(text, 2)
    return f'{(after - before) / before:+.2%}'


def weighted_mean(text):
    pairs = [numbers(line, 2, positive=False) for line in _lines(text)]
    if any(weight < 0 for _, weight in pairs):
        raise ValueError
    result = math.fsum(v * w for v, w in pairs) / math.fsum(w for _, w in pairs)
    return f'{result:.8g}'


def regression(text):
    x, y = zip(*(numbers(line, 2, positive=False) for line in _lines(text)))
    slope, intercept = statistics.linear_regression(x, y)
    return f'y = {slope:.8g} x {intercept:+.8g}'


def percentiles(text):
    values = sorted(_series(text))
    return '\n'.join(f'p{n}: {values[math.ceil(len(values) * n / 100) - 1]:.8g}' for n in (50, 90, 95, 99))


def sizes(text):
    count, = numbers(text, 1, integer=True)
    return '\n'.join(f'{count / base ** exponent:.5g} {prefix}{suffix}B'
                     for exponent, prefix in enumerate('KMGT', 1)
                     for base, suffix in ((1000, ''), (1024, 'i')))


def temperature(text):
    celsius, = numbers(text, 1, positive=False)
    if celsius < -273.15:
        raise ValueError
    return f'{celsius * 1.8 + 32:.2f} °F\n{celsius + 273.15:.2f} K'


def transfer(text):
    size, rate = numbers(text, 2)
    return f'{size * 8000 / rate:.2f} s'


def number_bases(text):
    value, = numbers(text, 1, integer=True, positive=False)
    return f'{value:#b}\n{value:#o}\n{value:#x}'


def normalize(text):
    values = _series(text)
    low, high = min(values), max(values)
    return '\n'.join(f'{(v - low) / (high - low):.6g}' for v in values)


html_encode = html.escape
html_decode = html.unescape
