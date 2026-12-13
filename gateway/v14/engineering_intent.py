"""Literal task clauses and restrictive intent, never an authorization producer.

The original request remains authoritative. This bounded English dialect identifies
explicit operations; unrecognized language is retained for the existing planner.
Source offsets are UTF-16 code units so the same contract can be checked on Android.
"""
import hashlib
from copy import deepcopy
from itertools import islice
import re

SCHEMA = 'engineering.intent.v1'
MAX_SOURCE = 65536
MAX_CLAUSES = 256
MAX_CONTRADICTIONS = 256
LINEAGE_SCHEMA = 'engineering.intent-lineage.v1'
MAX_LINEAGE_DEPTH = 64
MAX_LINEAGE_SOURCES = 16
MAX_LINEAGE_CHARACTERS = 65536
VERBS = r'(?:investigate|inspect|review|read|plan|implement|repair|fix|modify|edit|change|changing|update|verify|validate|test|run|commit(?:s|ting)?|push(?:es|ing)?|merge|merging|enqueue|enqueueing|enqueuing|queue|queueing|queuing|publish|publishing|release|releasing|deploy|deploying|delete|deleting|remove|removing|close|closing|create|creating|keep|leave)'
PREFIX = r'(?:(?:please\s+)?(?:(?:can|could|would|will)\s+you\s+(?:please\s+)?|i\s+(?:want|need|would like)\s+you\s+to\s+)?)'
NEGATIVE = r'(?:do\s+not|don[\'’]t|never|without|no|avoid|(?:you\s+)?(?:must|should|may)\s+not|mustn[\'’]t|shouldn[\'’]t)'
# A whitespace run belongs to one optional prefix only. Adjacent unbounded
# whitespace matchers can otherwise backtrack quadratically on masked source.
DIRECTIVE = re.compile(r'(?i)^\s*(?:[-*]\s+|\d+[.)]\s+)?' + PREFIX + r'(?:(?P<negative>' + NEGATIVE + r')\s+)?(?P<verb>' + VERBS + r')\b')
NEXT_VERB = re.compile(r'(?i)\s*(?:,|and|or)\s*(?P<verb>' + VERBS + r')\b')
CONDITION = re.compile(r'(?i)\b(?:if|unless|until|when|once|after|before|provided that|except)\b')
BOUNDARY = re.compile(r'(?:\r\n|\r|\n)+|;\s*|(?<=[.!?])\s+')
JOIN = re.compile(r'(?i)(?:,\s*)?\b(?:and(?:\s+then)?|or|then|but|also)\s+(?=' + PREFIX + r'(?:' + NEGATIVE + r'\s+)?' + VERBS + r'\b)')
NEGATIVE_LEAD = re.compile(r'(?i)' + PREFIX + NEGATIVE + r'\s+')
NEGATIVE_TAIL = re.compile(r'(?i)(?:,\s*|\s)(?=' + NEGATIVE + r'\s+' + VERBS + r'\b)')
CI_CONDITION = re.compile(r'(?i)(?:if|when|once|after|until|unless)\s+(?:(?:all|required|the)\s+)*(?:ci(?:\s+(?:checks|tests))?|checks|tests)\s+(?:pass(?:es|ed)?|(?:have|has)\s+passed|(?:are|is)\s+green)[.!?\s]*')


def directive(text):
    """Scan shared verbs iteratively; long groups must not exhaust the JVM stack."""
    match = DIRECTIVE.match(text) if text.strip() else None
    if match is None:
        return None
    verbs = [match['verb'].lower()]
    end = match.end()
    negative = bool(match['negative'])
    while (next_verb := NEXT_VERB.match(text, end)) is not None:
        verb = next_verb['verb'].lower()
        if verb not in verbs:
            verbs.append(verb)
        end = next_verb.end()
    return {'negative': negative, 'verbs': verbs, 'end': end}


def contradictory_pairs(clauses):
    """Yield diagnostic edges; the complete clauses still enforce every restriction."""
    for positive in clauses:
        if positive['kind'] != 'REQUEST':
            continue
        for negative in clauses:
            if negative['kind'] != 'PROHIBITION':
                continue
            for wanted in positive['operations']:
                for denied in negative['operations']:
                    generic_work = wanted['operation'] == 'SOURCE_CHANGE' and wanted['target']['kind'] == 'ALL' and denied['target']['kind'] == 'PATH'
                    if not generic_work and affects(denied['operation'], wanted['operation']) and overlaps(denied['target'], wanted['target']):
                        yield {'operation': wanted['operation'], 'request_clause': positive['id'],
                               'prohibition_clause': negative['id']}


def reference_lines(text, masked):
    """Same original-request/report boundary as GitHubRequestMaterial.project."""
    polite = r'(?:please\s+)?(?:(?:can|could|would|will)\s+you\s+(?:please\s+)?)?'
    action = r'(?:add|implement|fix|patch|refactor|repair|rebuild|redesign|rewrite|upgrade|build|create|make|merge|publish|push|commit|delete|remove|change|update|run|test|deploy|install|cancel|rerun|continue|resume|apply)'
    duration = re.compile(r'(?i)^(?:worked|thought|reasoned)(?:\s+for)?\s*(?:\d+(?:[.,]\d+)?\s*(?:hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\s*)+[.!]?$')
    evidence = re.compile(r'(?i)^(?:#{1,6}\s+)?(?:\*\*)?(?:implementation update|what changed|changes made|validation|test results|verification|limitations|summary|implemented|completed|added|updated|fixed|passed|worked for)\b')
    direct = re.compile(r'(?i)^(?:(?:and|then|also|now|next|additionally)[, ]+)?(?:if (?:needed|necessary|not|so),?\s+)?' + polite + r'(?:' + action + r'|do not|don[\'’]t|never|keep|preserve|avoid)\b')
    strong = re.compile(r'(?i)^(?:(?:and|then|also|now|next|additionally)[, ]+|please\s+|(?:can|could|would|will)\s+you\s+|(?:my|the current)\s+request\s*:)')
    end = re.compile(r'(?i)^(?:end (?:of (?:the )?)?(?:pasted )?(?:report|summary|update)|</(?:report|summary|update)>|\[end (?:report|summary|update)])\s*[.:]?$')
    raw, lines = re.split(r'\r\n|\r|\n', text), re.split(r'\r\n|\r|\n', masked)
    def presentation(line):
        return not line.strip() or not any(c.isalnum() for c in line) or duration.fullmatch(line.strip()) is not None
    def item(line):
        return re.sub(r'^(?:[-*+]\s+(?:\[[ xX]]\s+)?|\d+[.)]\s+)', '', line.strip())
    first = next((i for i, line in enumerate(lines) if not presentation(line)), None)
    opening = item(lines[first]) if first is not None else ''
    adopted = re.search(r'(?i)^' + polite + r'(?:implement|apply|make|perform|execute|complete|follow|address|do|carry out)\b', opening) and re.search(r'(?i)\b(?:all|every|following|below|these|checklist|instructions|requirements)\b', opening)
    report = first is not None and not adopted and re.search(r'(?i)^' + polite + r'(?:say|review|assess|evaluate|inspect|check|analy[sz]e|compare|summari[sz]e|explain|tell me|what|which|how|does|do|is|are|has|have|would)\b', opening) and re.search(r'(?i)\b(?:below|following|pasted|quoted|attached|(?:this|that|the)\s+(?:implementation\s+)?(?:report|summary|update))\b', opening)
    report = report and any(evidence.search(line.strip()) or duration.fullmatch(line.strip()) for line in lines[first + 1:]) and (re.search(r'(?i)\b(?:reports?|summar(?:y|ies)|updates?|implemented|implementation|changes|recommendations)\b', opening) or any(evidence.search(line.strip()) for line in lines[first + 1:]))
    report_start = first + 1 if report else None
    if report_start is None and first is not None and not adopted:
        duration_index = next((i for i in range(first + 1, len(lines)) if duration.fullmatch(lines[i].strip())), None)
        if duration_index is not None and any(evidence.search(line.strip()) for line in lines[duration_index + 1:]):
            report_start = duration_index
    tail = None
    if report_start is not None:
        end_index = next((i for i in range(report_start, len(raw)) if end.fullmatch(raw[i].strip())), None)
        if end_index is not None:
            tail = end_index + 1
        else:
            last = next((i for i in range(len(lines) - 1, report_start - 1, -1) if not presentation(lines[i])), None)
            if last is not None:
                start = last
                while start > report_start and raw[start - 1].strip() and direct.search(item(lines[start - 1])):
                    start -= 1
                candidate = item(lines[start])
                if start != report_start and all(presentation(lines[i]) or direct.search(item(lines[i])) for i in range(start, last + 1)) and (strong.search(candidate) or re.search(r'(?i)^(?:do not|don[\'’]t|never|keep|preserve|avoid)\b', candidate)) and not re.search(r'(?i)^(?:run|test|build)\b.*:\s*(?:passed|failed|complete|blocked|skipped|not run)\b', candidate):
                    tail = start
    return {i for i, line in enumerate(lines) if (report_start is not None and i >= report_start and (tail is None or i < tail)) or presentation(line)}


def prose(text):
    """Mask quoted content with source offsets intact, including incomplete fences."""
    output = list(text)
    opening = re.compile(r'`+|~{3,}|"|“|‘|(?<![^\W_])\x27')
    def mask(first, last):
        for index in range(first, last):
            if output[index] not in '\r\n':
                output[index] = ' '
    def fence_start(index):
        prior = max(text.rfind('\n', 0, index), text.rfind('\r', 0, index)) + 1
        return len(text[prior:index]) <= 3 and not text[prior:index].strip(' ')
    cursor = 0
    while (match := opening.search(text, cursor)) is not None:
        first, begin = match.span()
        prior = first - 1
        while prior >= 0 and text[prior] == '\\':
            prior -= 1
        if (first - prior - 1) % 2:
            cursor = begin
            continue
        marker = text[first:begin]
        code = marker[0] in '`~'
        fence = code and len(marker) >= 3 and fence_start(first)
        closing = {'“': '”', '‘': '’'}.get(marker, marker)
        end, at = len(text), begin
        while at < len(text):
            if not code and text[at] == '\\':
                at += 2
                continue
            if code and text[at] == marker[0]:
                stop = at + 1
                while stop < len(text) and text[stop] == marker[0]:
                    stop += 1
                tail = re.split(r'\r|\n', text[stop:], 1)[0]
                if (stop - at >= len(marker) if fence else stop - at == len(marker)) and (not fence or fence_start(at) and not tail.strip(' \t')):
                    end = stop
                    break
                at = stop
                continue
            if not code and text.startswith(closing, at):
                apostrophe = closing in "'’" and at > 0 and at + 1 < len(text) and text[at - 1].isalnum() and text[at + 1].isalnum()
                if not apostrophe:
                    end = at + len(closing)
                    break
            at += 1
        mask(first, end)
        cursor = end
    for match in re.finditer(r'(?m)^\s*>[^\r\n]*', text):
        mask(*match.span())
    masked = ''.join(output)
    source_lines = reference_lines(text, masked)
    # Explicit report blocks are reference material, not new user directives.
    reference = False
    offset = 0
    for line_index, match in enumerate(re.finditer(r'[^\r\n]*(?:\r\n|\r|\n|$)', masked)):
        line = match[0]
        title = line.strip().lstrip('#').strip().lower().rstrip(':')
        if re.fullmatch(r'(?:end (?:of )?(?:the )?(?:pasted )?(?:report|summary|update)|</(?:report|summary|update)>|\[end (?:report|summary|update)\])', title):
            mask(offset, offset + len(line))
            reference = False
        elif reference or title in {'quoted report', 'pasted report', 'reference material', 'source material', '<report>', '<summary>', '<update>'}:
            mask(offset, offset + len(line))
            reference = True
        if line_index in source_lines:
            mask(offset, offset + len(line))
        offset += len(line)
    return ''.join(output)


def sha(value):
    return hashlib.sha256(value.encode('utf-8')).hexdigest()


def utf16(value):
    return len(value.encode('utf-16-le')) // 2


def operation(verb, tail):
    verb = verb.lower()
    if verb in {'investigate', 'inspect', 'review', 'read'}:
        return 'INVESTIGATE'
    if verb == 'plan':
        return 'PLAN'
    if verb in {'implement', 'repair', 'fix', 'modify', 'edit', 'change', 'changing', 'update'}:
        return 'SOURCE_CHANGE'
    if verb in {'verify', 'validate', 'test'} or verb == 'run' and re.search(r'\b(?:tests?|checks?|validation)\b', tail, re.I):
        return 'VERIFY'
    if verb.startswith('commit'):
        return 'COMMIT'
    if verb.startswith('push'):
        return 'PUSH'
    if verb in {'merge', 'merging', 'enqueue', 'enqueueing', 'enqueuing', 'queue', 'queueing', 'queuing'}:
        return 'MERGE'
    if verb in {'release', 'releasing'}:
        return 'RELEASE'
    if verb in {'deploy', 'deploying'}:
        return 'DEPLOY'
    if verb in {'publish', 'publishing'}:
        return 'RELEASE' if re.search(r'\brelease\b', tail, re.I) else 'PUBLISH'
    if verb in {'delete', 'deleting', 'remove', 'removing'}:
        return 'DELETE'
    if verb in {'close', 'closing'} or verb in {'keep', 'leave'} and re.search(r'\bopen\b', tail, re.I):
        return 'CLOSE'
    if verb in {'create', 'creating'} and re.search(r'\b(?:pull request|pr)\b', tail, re.I):
        return 'CREATE_PR'
    return None


def target(text, action):
    if action in {'CLOSE', 'MERGE'}:
        numbers = sorted({int(n) for n in re.findall(r'#([1-9][0-9]{0,8})\b', text)})
        issue = re.search(r'\bissues?\b', text, re.I)
        pull = re.search(r'\b(?:pull requests?|prs?)\b', text, re.I)
        milestone = re.search(r'\bmilestones?\b', text, re.I)
        kind = 'MILESTONE' if milestone and not issue and not pull else 'ISSUE' if issue and not pull else 'PR' if pull and not issue or action == 'MERGE' else 'UNRESOLVED'
        return {'kind': kind, 'values': [str(n) for n in numbers]}
    if action in {'SOURCE_CHANGE', 'DELETE'}:
        paths = sorted(set(re.findall(r'(?<![A-Za-z0-9_./-])([A-Za-z0-9_./-]+\.[A-Za-z0-9_]+)(?![A-Za-z0-9_./-])', text.rstrip(' .,!?:;'))))
        paths = [path for path in paths if not path.startswith('/') and all(p not in {'', '.', '..'} for p in path.split('/'))]
        if paths:
            return {'kind': 'PATH', 'values': paths}
        if action == 'DELETE':
            kinds = []
            for pattern, kind in [('branches?', 'BRANCH'), ('dependenc(?:y|ies)', 'DEPENDENCY'), ('labels?', 'LABEL'), ('assignees?', 'ASSIGNEE'), ('reactions?', 'REACTION'), ('reviewers?', 'REVIEWER'), ('tags?', 'TAG'), ('releases?', 'RELEASE')]:
                if re.search(r'\b' + pattern + r'\b', text, re.I):
                    kinds.append(kind)
            if kinds:
                return {'kind': kinds[0] if len(kinds) == 1 else 'UNRESOLVED', 'values': []}
    return {'kind': 'ALL', 'values': []}


def compile_intent(text):
    if not isinstance(text, str):
        raise ValueError('Task intent requires the original request')
    source = sha(text)
    result = {'schema': SCHEMA, 'source_sha256': source, 'source_length_utf16': utf16(text),
              'authority': 'CONSTRAINTS_ONLY', 'authorization_granted': False,
              'clauses': [], 'contradictions': [], 'analysis_complete': True}
    if len(text) > MAX_SOURCE:
        result.update(analysis_complete=False, reason='SOURCE_BOUND_EXCEEDED')
        return result
    masked = prose(text)
    ranges, start = [], 0
    for cut in BOUNDARY.finditer(masked):
        ranges.append((start, cut.start()))
        start = cut.end()
    ranges.append((start, len(text)))
    expanded = []
    for first, last in ranges:
        piece = masked[first:last]
        initial = directive(piece)
        condition = CONDITION.search(piece)
        leading_condition = condition and condition.start() == len(piece) - len(piece.lstrip()) and ',' in piece
        command_start = piece.find(',') + 1 if leading_condition else 0
        if leading_condition:
            initial = directive(piece[command_start:])
        # A shared verb group ("do not commit or push") is one directive.
        # Object-bearing conjuncts keep separate exact spans and inherit a
        # leading condition/negation, with provenance in the original clause.
        verb_end = command_start + initial['end'] if initial else 0
        cuts = sorted([cut for pattern in (JOIN, NEGATIVE_TAIL) for cut in pattern.finditer(piece) if cut.start() >= verb_end], key=lambda cut: cut.start())
        cuts = [cut for index, cut in enumerate(cuts) if index == 0 or cut.start() >= cuts[index - 1].end()]
        offset = first
        negative = False
        negative_scope = bool(initial and initial['negative'])
        for cut in cuts:
            expanded.append((offset, first + cut.start(), negative, first, last, bool(leading_condition)))
            if re.search(r'\bbut\b', cut[0], re.I):
                negative_scope = False
            if NEGATIVE_LEAD.match(piece, cut.end()):
                negative_scope = True
            negative = negative_scope
            offset = first + cut.end()
        expanded.append((offset, last, negative, first, last, bool(leading_condition)))
    for first, last, inherited_negative, parent_start, parent_end, inherited_condition in expanded:
        while first < last and text[first].isspace():
            first += 1
        while last > first and text[last - 1].isspace():
            last -= 1
        if first == last:
            continue
        if len(result['clauses']) >= MAX_CLAUSES:
            result.update(analysis_complete=False, reason='CLAUSE_BOUND_EXCEEDED')
            break
        plain, original = masked[first:last], text[first:last]
        condition_plain = masked[parent_start:parent_end] if inherited_condition else plain
        conditional = CONDITION.search(condition_plain)
        match = directive(plain)
        if match is None and conditional and conditional.start() == len(plain) - len(plain.lstrip()):
            comma = plain.find(',')
            if comma >= 0:
                match = directive(plain[comma + 1:])
                base = comma + 1
            else:
                base = 0
        else:
            base = 0
        actions = []
        negative = inherited_negative or bool(match and match['negative'])
        if match:
            tail = original[base + match['end']:]
            verbs = match['verbs']
            negative = negative or any(v in {'keep', 'leave'} for v in verbs) and bool(re.search(r'\bopen\b', tail, re.I))
            for verb in verbs:
                action = operation(verb, tail)
                if action and not any(item['operation'] == action for item in actions):
                    actions.append({'operation': action, 'target': target(tail, action)})
        begin, end = utf16(text[:first]), utf16(text[:last])
        row = {'id': sha(f'{source}:{begin}:{end}')[:24], 'text': original,
               'source_span': {'start': begin, 'end_exclusive': end, 'unit': 'UTF16_CODE_UNITS'},
               'kind': 'CONDITIONAL' if actions and conditional else 'PROHIBITION' if actions and negative else
                       'REQUEST' if actions else 'REFERENCE' if not plain.strip() else 'UNINTERPRETED',
               'negative': negative, 'operations': actions}
        if inherited_negative or inherited_condition:
            row['context_span'] = {'start': utf16(text[:parent_start]), 'end_exclusive': utf16(text[:parent_end]), 'unit': 'UTF16_CODE_UNITS'}
        if actions and conditional:
            condition_text = condition_plain[conditional.start():]
            condition_end = len(condition_plain)
            if conditional.start() == len(condition_plain) - len(condition_plain.lstrip()) and ',' in condition_text:
                condition_text = condition_text.split(',', 1)[0]
                condition_end = conditional.start() + len(condition_text)
            condition_start = parent_start if inherited_condition else first
            row['condition'] = {'state': 'UNRESOLVED', 'source': 'ORIGINAL_REQUEST',
                                'scope': 'COMPLETE_ORIGINAL_CLAUSE', 'source_span': {
                                    'start': utf16(text[:condition_start + conditional.start()]),
                                    'end_exclusive': utf16(text[:condition_start + condition_end]), 'unit': 'UTF16_CODE_UNITS'}}
            releases = condition_text.lstrip().lower().startswith(('until ', 'unless ')) if negative else not condition_text.lstrip().lower().startswith(('until ', 'unless '))
            if releases and CI_CONDITION.fullmatch(condition_text.strip()):
                row['condition']['predicate'] = 'CI_PASSED'
        result['clauses'].append(row)
    conflicts = list(islice(contradictory_pairs(result['clauses']), MAX_CONTRADICTIONS + 1))
    result['contradictions'] = conflicts[:MAX_CONTRADICTIONS]
    if len(conflicts) > MAX_CONTRADICTIONS:
        result['contradictions_truncated'] = True
    result['uninterpreted_clause_ids'] = [row['id'] for row in result['clauses'] if row['kind'] in {'UNINTERPRETED', 'REFERENCE'}]
    return result


def affects(restriction, action):
    return restriction == action or restriction == 'PUBLISH' and action in {'COMMIT', 'PUSH', 'CREATE_PR', 'PUBLISH_PR', 'MERGE', 'RELEASE', 'DEPLOY'}


def overlaps(restriction, actual):
    if restriction['kind'] in {'ALL', 'UNRESOLVED'} or actual['kind'] in {'ALL', 'UNRESOLVED'}:
        return True
    return restriction['kind'] == actual['kind'] and (not restriction['values'] or not actual['values'] or bool(set(restriction['values']) & set(actual['values'])))


def rejection(contract, action, selected=None, conditions=()):
    if action in {'INVESTIGATE', 'PLAN'}:
        return None
    if not contract['analysis_complete']:
        return 'TASK_INTENT_INCOMPLETE'
    selected = selected or {'kind': 'ALL', 'values': []}
    for row in contract['clauses']:
        if row['kind'] not in {'PROHIBITION', 'CONDITIONAL'}:
            continue
        if any(affects(item['operation'], action) and overlaps(item['target'], selected) for item in row['operations']):
            if row['kind'] == 'CONDITIONAL' and row.get('condition', {}).get('predicate') in conditions:
                continue
            return 'TASK_INTENT_PROHIBITED' if row['kind'] == 'PROHIBITION' else 'TASK_INTENT_CONDITION_UNRESOLVED'
    return None


def retained(job):
    compiled = compile_intent(job['request']['objective'])
    previous = job.get('data', {}).get('intent_contract')
    if previous is not None and previous != compiled:
        raise ValueError('TASK_INTENT_CHANGED: The retained task contract no longer matches its original objective')
    return compiled


def _lineage_error(message, code='TASK_INTENT_LINEAGE_CHANGED'):
    from v14.execution_binding import ExecutionBindingError
    raise ExecutionBindingError(code, message, 409)


def _identity(value):
    from v14.execution_binding import fingerprint
    return fingerprint(value)


def local_lineage(job):
    """Check the portable snapshot; its source owners are checked by EngineeringStore.

    This server-only field is never accepted from a submission. A missing legacy
    recovery source is an unavailable constraint, not permission to omit it.
    """
    value = job.get('intent_lineage')
    if value is None:
        if job.get('recovery_of'):
            _lineage_error('The original recovery constraints are unavailable.', 'TASK_INTENT_LINEAGE_UNAVAILABLE')
        return None
    fields = {'schema', 'relation', 'source_job_id', 'source_request_sha256', 'source_contract_sha256',
              'source_lineage_sha256', 'request_sha256', 'depth', 'sources', 'sha256'}
    if (not isinstance(value, dict) or set(value) != fields or value.get('schema') != LINEAGE_SCHEMA
            or value.get('relation') not in {'RECOVERY', 'CONTINUATION'}
            or not re.fullmatch(r'eng_[a-f0-9]{32}', str(value.get('source_job_id')))
            or type(value.get('depth')) is not int or not 1 <= value['depth'] <= MAX_LINEAGE_DEPTH
            or value.get('request_sha256') != _identity(job['request'])
            or any(not re.fullmatch('[a-f0-9]{64}', str(value.get(key))) for key in
                   ('source_request_sha256', 'source_contract_sha256', 'source_lineage_sha256', 'sha256'))
            or value.get('sha256') != _identity({key: item for key, item in value.items() if key != 'sha256'})):
        _lineage_error('The retained recovery constraint identity changed.')
    sources = value.get('sources')
    if not isinstance(sources, list) or not 1 <= len(sources) <= MAX_LINEAGE_SOURCES:
        _lineage_error('The retained recovery constraint sources are incomplete.')
    size, seen = 0, set()
    for source in sources:
        if (not isinstance(source, dict) or set(source) != {'job_id', 'request_sha256', 'objective', 'contract_sha256'}
                or not re.fullmatch(r'eng_[a-f0-9]{32}', str(source.get('job_id')))
                or not re.fullmatch('[a-f0-9]{64}', str(source.get('request_sha256')))
                or not isinstance(source.get('objective'), str) or not 1 <= len(source['objective']) <= 16000):
            _lineage_error('A retained recovery constraint source is malformed.')
        compiled = compile_intent(source['objective'])
        if source.get('contract_sha256') != _identity(compiled) or source['contract_sha256'] in seen:
            _lineage_error('A retained recovery constraint does not match its original wording.')
        seen.add(source['contract_sha256'])
        size += len(source['objective'])
    if size > MAX_LINEAGE_CHARACTERS:
        _lineage_error('Retained recovery constraints exceed their complete source bound.', 'TASK_INTENT_LINEAGE_CAPACITY')
    return value


def inherit(source, successor, relation):
    """Derive an immutable restrictive intersection from an authoritative predecessor."""
    compiled = retained(source)
    previous = local_lineage(source)
    sources = deepcopy(previous['sources']) if previous else []
    identity = _identity(compiled)
    if not any(row['contract_sha256'] == identity for row in sources):
        sources.append({'job_id': source['id'], 'request_sha256': _identity(source['request']),
                        'objective': source['request']['objective'], 'contract_sha256': identity})
    depth = (previous['depth'] if previous else 0) + 1
    if (depth > MAX_LINEAGE_DEPTH or len(sources) > MAX_LINEAGE_SOURCES
            or sum(len(row['objective']) for row in sources) > MAX_LINEAGE_CHARACTERS):
        _lineage_error('The complete accepted restriction history cannot fit another recovery. No earlier constraint was discarded.', 'TASK_INTENT_LINEAGE_CAPACITY')
    value = {'schema': LINEAGE_SCHEMA, 'relation': relation, 'source_job_id': source['id'],
             'source_request_sha256': _identity(source['request']), 'source_contract_sha256': identity,
             'source_lineage_sha256': _identity(previous), 'request_sha256': _identity(successor['request']),
             'depth': depth, 'sources': sources}
    return dict(value, sha256=_identity(value))


def contracts(job):
    """Each prior restriction remains independent; positive clauses grant nothing."""
    current = retained(job)
    lineage = local_lineage(job)
    return [current] + [compile_intent(row['objective']) for row in lineage['sources']] if lineage else [current]


def inherited_context(job):
    """A bounded model view of validated restrictions, separate from CI evidence."""
    value = local_lineage(job)
    if value is None:
        return None
    return {'schema': LINEAGE_SCHEMA, 'execution_authority': False, 'sources': [
        {'job_id': row['job_id'], 'request_sha256': row['request_sha256'],
         'clauses': [clause for clause in compile_intent(row['objective'])['clauses']
                     if clause['kind'] in {'PROHIBITION', 'CONDITIONAL'}]}
        for row in value['sources']]}


def require_operation(job, action, selected=None):
    from v14.execution_binding import ExecutionBindingError
    from v14.engineering_check_inventory import public_inventory_receipt
    data = job.get('data', {})
    readiness = data.get('readiness') if isinstance(data.get('readiness'), dict) else {}
    checks = readiness.get('checks')
    inventory = readiness.get('check_inventory') if isinstance(readiness.get('check_inventory'), dict) else {}
    policy = inventory.get('required_check_policy') if isinstance(inventory.get('required_check_policy'), dict) else {}
    receipt = public_inventory_receipt(job)
    conditions = {'CI_PASSED'} if (receipt and receipt['status'] == 'COMPLETE' and receipt['observed_count'] > 0
        and data.get('base_sha') == receipt['base_sha']
        and readiness.get('checks_passed') is True and readiness.get('policy_verified') is True
        and inventory.get('checks_passed') is True and inventory.get('policy_observed') is True
        and policy.get('state') in {'SATISFIED', 'NO_REQUIRED_CHECKS'}
        and inventory.get('rollup_state') == 'SUCCESS' and inventory.get('aggregate_conflict') is False
        and inventory.get('unsatisfied_count') == 0 and inventory.get('blocked_count') == 0
        and isinstance(checks, list) and checks
        and not readiness.get('checks_failed') and not readiness.get('checks_blocked')
        and all(isinstance(row, dict) and row.get('status') == 'SUCCESS' for row in checks)) else set()
    reason = next((reason for contract in contracts(job)
                   if (reason := rejection(contract, action, selected, conditions))), None)
    if reason:
        raise ExecutionBindingError(reason, 'The original task restriction prevents this operation; its wording and outstanding work remain retained.', 409)


def require_phase(job):
    if job['state'] == 'COMMIT':
        for change in job.get('data', {}).get('changes', []):
            if isinstance(change, dict) and isinstance(change.get('path'), str):
                selected = {'kind': 'PATH', 'values': [change['path']]}
                require_operation(job, 'SOURCE_CHANGE', selected)
                if change.get('delete') is True or 'content' in change and change['content'] is None:
                    require_operation(job, 'DELETE', selected)
    for action in {'COMMIT': ('COMMIT', 'PUSH'), 'OPEN_PR': ('CREATE_PR',),
                   'PROMOTE': ('PUBLISH_PR',), 'MERGE': ('MERGE',)}.get(job['state'], ()):
        require_operation(job, action)


def admission_problems(request, contract):
    from v14.engineering_scope import accepted_scope
    from v14.evidence import verifies_existing_revision
    problems = []
    if accepted_scope(request) == 'implement' and contract['contradictions']:
        problems.append('TASK_INTENT_CONTRADICTORY')
    # Implementation currently publishes a working branch and draft PR. A deny
    # cannot be deferred until after work was admitted on an incompatible route.
    required = ('VERIFY',) if verifies_existing_revision(request) else ('SOURCE_CHANGE', 'VERIFY', 'COMMIT', 'PUSH', 'CREATE_PR')
    if accepted_scope(request) == 'implement':
        # A file/issue-specific restriction is checked with the actual operation
        # target. It must not prevent unrelated work during general admission.
        global_contract = dict(contract, clauses=[row for row in contract['clauses'] if any(
            item['target']['kind'] == 'ALL' for item in row['operations'])])
        for action in required:
            reason = rejection(global_contract, action)
            if reason and reason not in problems:
                problems.append(reason)
    return problems
