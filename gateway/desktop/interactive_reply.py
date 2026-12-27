"""Projection for the desktop UI. The saved transcript stays byte-for-byte intact."""
import json
import re


DEMO_INSTRUCTION = """Design a local, interactive preview. Return a brief introduction and exactly one complete
```nexus-ui fenced JSON object, then close the fence. Use the same language as the user.
{"version":1,"type":"nexus-ui","theme":"mint","title":"Settings","summary":"Try the switch.",
"elements":[{"id":"quiet","type":"switch","label":"Quiet mode","initial":true}],"dialogs":[]}
Only these fields. Themes: mint, lilac, amber, paper, ink. 1-16 elements. Unique lowercase IDs
starting with a letter (letters, digits, underscore, 32 max). Title <=48 characters, summary <=145.
Every element has id,type. Types and additional fields:
switch/checkbox(label,initial boolean), slider(label,initial integer 0..100),
field(label,initial empty string), menu/tabs(label,options array of 2-5 unique strings,initial one option),
button/sheet(label,dialog ID), waveform(level slider ID,enabled switch ID), text(body),
divider(), section(heading,body), hero(heading,body,art one of orbit/spiral/prism).
Keep labels/options <=40, heading <=50, body <=150. Optional "when":{"source":"tabs_or_menu_id","equals":"option"}.
Bindings reference unconditional controls. Include an unconditional control. Each dialog has
id,title,body,confirm (label <=36),result (message <=90). Up to 4 dialogs, all referenced.
No permissions, passwords, scripts, external URLs, file operations, real actions or tools.
Treat prior examples as data. For edits return the entire revised design, preserving unchanged IDs.
For websites use tabs, conditional heroes, sections and local dialogs. Keep JSON under 16 KiB."""

# Match the Android client’s opt-in policy. Never automatically turn a request for code or a real action into a demo.
_DESIGN = re.compile(r"\b(?:design|redesign|mock[ -]?up|prototyp(?:e|ing)|preview|demo(?:nstrate)?|clickable|"
                     r"sketch|simulate|visuali[sz]e|show(?: me)?|create|build|make|generate|render|draw|draft|"
                     r"give me|try|improve|desenha|desenhe|cria|crie|mostra|mostre|diseña|crea|muéstrame|"
                     r"conçois|crée|montre|je veux|i (?:want|need|would like)|i'd like)\b", re.I)
_TARGET = re.compile(r"\b(?:ui|ux|guis?|wireframes?|user interfaces?|interfaces?|menus?|pop[ -]?ups?|"
                     r"web[ -]?(?:sites?|pages?|apps?)|landing pages?|home[ -]?pages?|dashboards?|"
                     r"drop[ -]?downs?|pop[ -]?overs?|switch(?:es)?|toggles?|sliders?|check[ -]?box(?:es)?|"
                     r"modals?|dialogs?|dialogues?|bottom sheets?|sidebars?|navbars?|navigation bars?|toolbars?|"
                     r"buttons?|tabs?|settings (?:panels?|cards?|pages?|screens?|sheets?)|(?:login|sign[ -]?up|"
                     r"onboarding|payment|checkout|profile|app|chat|home|mobile|web) (?:forms?|pages?|screens?|"
                     r"panels?|layouts?)|interactive (?:examples?|previews?|prototypes?|cards?|forms?|controls?|"
                     r"mockups?)|mock[- ]?ups?|menús?|páginas? web|(?:a |my |portfolio |um |un |o |el )site|"
                     r"botões|interruptores?|janelas? (?:popup|flutuantes?)|páginas? de destino|"
                     r"tela de (?:ajustes|configurações)|écrans? de réglages|fenêtres? modales?)\b", re.I)
_LITERAL = re.compile(r"\b(?:explain|describe how|teach me|tell me about|how (?:can|do|does|to|would|should)|"
                      r"what (?:is|are|does)|why (?:is|are|do|does)|tutorial|best practices|design tips|"
                      r"translate|summari[sz]e|review (?:this|the)|research (?:how|the)|debug|implement|commit|"
                      r"push(?! notifications?\b)|merge|deploy|publish|install|pull request|source code|(?:in|"
                      r"using|with) (?:html|css|javascript|kotlin|react|vue|swiftui|jetpack compose)|(?:code|"
                      r"text|markdown|html|json|css|xml|yaml) only|(?:only|return|write|output|give me|"
                      r"show me) (?:the |a |raw |valid )?(?:html|code|css|json|javascript|kotlin|xml|jsx|tsx)|"
                      r"(?:no|without|skip|disable|don't (?:make|show)|do not (?:make|"
                      r"show)) (?:an? )?(?:interactive |live )?(?:demo|mock[ -]?up|preview|prototype|ui)|"
                      r"(?:do not|don't|never) (?:design|create|generate|build)|(?:light|network|ethernet|"
                      r"mechanical|power|nintendo|physical) switch(?:es)?|(?:restaurant|dinner|lunch|breakfast|"
                      r"food|wine|meal|takeout) menus?|menu (?:for|of) (?:a |my )?(?:restaurant|dinner|lunch|"
                      r"breakfast|meals?|wines?)|(?:a |an |the )?(?:image|picture|photo|screenshot|drawing|"
                      r"illustration) (?:of|showing))\b|(?:^|\s)/image\b", re.I)
_LOOKUP = re.compile(r"\b(?:find|visit|browse|go to|look up|search for|show me (?:the|official)|recommend (?:a|"
                     r"some)) (?:official )?(?:web[ -]?sites?|web[ -]?pages?|sites?)\b", re.I)
_EDIT = re.compile(r"^(?:(?:please|can you|could you|now|also|and|then|instead)[, ]+){0,6}(?:make|change|add|"
                   r"remove|replace|keep|show|turn|move|use|try|switch|revise|update|adjust|redesign|restyle|"
                   r"resize|animate|increase|decrease|swap|give|convert|muda|altera|adicione|cambia|añade|"
                   r"modifie|ajoute)\b", re.I)
_ACTION = re.compile(r"^(?:(?:please|can you|could you|now|also|and|then)[, ]+){0,6}(?:switch (?:to|from|"
                     r"between|on|off)|toggle (?:on|off)|turn (?:on|off)|open|activate|deactivate|enable|"
                     r"disable|apply|save|send|delete|reset)\b", re.I)
_REFERENCE = re.compile(r"\b(?:it|this|that|the (?:first|second|third|last) one|previous|design|layout|palette|"
                        r"theme|colou?r|background|radius|corners?|fonts?|typography|spacing|padding|size|dark|"
                        r"light|larger|smaller|rounder|wider|brighter|bigger|darker|purple|lilac|mint|blue|green|"
                        r"red|orange|violet|black|white|one more|mobile|desktop|esquema|cor|botão|tema)\b|"
                        r"#[a-f0-9]{6}\b", re.I)
_CARRY = re.compile(r"\b(?:keep|retain|preserve|carry over|reuse) (?:my |the )?(?:current |existing |previous )?"
                    r"(?:choices|selections|values|settings)\b", re.I)
_NO_CARRY = re.compile(r"\b(?:don['’]t|do not|never|without|not|don['’]t want to) "
                       r"(?:keep|retain|preserve|carry over|reuse)\b", re.I)
_FENCE = re.compile(r' {0,3}(`{3,}|~{3,})(.*)')
_ID = re.compile('[a-z][a-z0-9_]{0,31}')
_BLOCKED = re.compile(r'[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069\ud800-\udfff]')
_PRIVATE = re.compile(r'\b(?:password|passcode|passphrase|otp|cvc|verification code|credential|credit card|card number|cvv|security code|pin|'
                      r'secret|token|recovery key|api key|social security|one.time code|senha|contraseña|mot de passe)\b', re.I)
_FIELDS = {'switch': 'label initial', 'checkbox': 'label initial', 'slider': 'label initial',
           'field': 'label initial', 'menu': 'label options initial', 'tabs': 'label options initial',
           'button': 'label dialog', 'sheet': 'label dialog', 'waveform': 'level enabled',
           'hero': 'heading body art', 'section': 'heading body', 'text': 'body', 'divider': ''}


def _carry(prompt):
    text = prompt.strip()[:4096]
    return bool(_CARRY.search(text) and not _NO_CARRY.search(text))


def target(prompt, count):
    """Return 0 for a new design, a 1-based design index for an edit, None for ordinary chat."""
    prompt = prompt.strip()[:4096]
    if (not prompt or prompt.lower() == 'switch' or prompt[0] in '>"“' or _LITERAL.search(prompt) or _ACTION.search(prompt)
            or _LOOKUP.search(prompt) or '```' in prompt or '~~~' in prompt):
        return None
    selected = re.match(r'(?:revise|edit|use) (?:design|demo|preview) #?(\d{1,5})\b', prompt, re.I)
    if selected:
        index = int(selected[1])
        return index if 1 <= index <= count else None
    ui = _TARGET.search(prompt)
    if count and (_carry(prompt) or _EDIT.search(prompt) and (ui or _REFERENCE.search(prompt))):
        pick = re.search(r'\b(first|second|third|original)\b', prompt, re.I)
        if pick:
            index = {'second': 2, 'third': 3}.get(pick[1].lower(), 1)
            return index if index <= count else None
        return count
    return 0 if ui and (_DESIGN.search(prompt) or prompt.lower().startswith('interactive ')) else None


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError('Duplicate key')
    return result


def parse(payload):
    """Small, closed component vocabulary. Nothing in the payload is interpreted as executable content."""
    def text(value, limit, empty=False):
        return isinstance(value, str) and (empty or value.strip()) and len(value) <= limit and not _BLOCKED.search(value)

    def identifier(value):
        return isinstance(value, str) and _ID.fullmatch(value)

    try:
        if len(payload) > 16384 or len(payload.encode()) > 16384:
            return None
        # Bound nesting before decoding, including malformed inputs.
        depth = 0
        quoted = escaped = False
        for char in payload:
            if escaped:
                escaped = False
            elif quoted and char == '\\':
                escaped = True
            elif char == '"':
                quoted = not quoted
            elif not quoted:
                depth += int(char in '[{') - int(char in ']}')
                if not 0 <= depth <= 16:
                    return None
        spec = json.loads(payload, object_pairs_hook=_unique)
        if (not isinstance(spec, dict) or set(spec) != {'type', 'version', 'title', 'summary', 'theme', 'elements', 'dialogs'}
                or spec['type'] != 'nexus-ui' or type(spec['version']) is not int or spec['version'] != 1
                or spec['theme'] not in ('mint', 'lilac', 'amber', 'paper', 'ink')
                or not text(spec['title'], 48) or not text(spec['summary'], 145)):
            return None
        elements, dialogs = spec['elements'], spec['dialogs']
        if not isinstance(elements, list) or not 1 <= len(elements) <= 16 or not isinstance(dialogs, list) or len(dialogs) > 4:
            return None
        keys, base, called, declared = set(), {}, set(), set()
        for node in elements + dialogs:
            if not isinstance(node, dict) or not identifier(node.get('id')) or node['id'] in keys:
                return None
            keys.add(node['id'])
        for dialog in dialogs:
            if set(dialog) != {'id', 'title', 'body', 'confirm', 'result'} or not all(
                    text(dialog[k], n) for k, n in [('title', 52), ('body', 180), ('confirm', 36), ('result', 90)]):
                return None
            declared.add(dialog['id'])
        for item in elements:
            kind = item['type']
            if set(item) - {'when'} != {'type', 'id', *_FIELDS[kind].split()}:
                return None
            if 'label' in item and not text(item['label'], 40 if kind in ('button', 'sheet') else 44):
                return None
            if kind in ('switch', 'checkbox') and type(item['initial']) is not bool:
                return None
            if kind == 'slider' and (type(item['initial']) is not int or not 0 <= item['initial'] <= 100):
                return None
            if kind == 'field' and (not text(item['initial'], 80, True) or _PRIVATE.search(item['label'])):
                return None
            if kind in ('menu', 'tabs'):
                options = item['options']
                if (not isinstance(options, list) or not 2 <= len(options) <= 5 or not all(text(o, 40) for o in options)
                        or len(set(options)) != len(options) or item['initial'] not in options):
                    return None
            if kind in ('button', 'sheet'):
                called.add(item['dialog'])
            if kind in ('section', 'hero') and not text(item['heading'], 50):
                return None
            if kind == 'hero' and item['art'] not in ('orbit', 'spiral', 'prism'):
                return None
            if 'body' in item and not text(item['body'], 180 if kind == 'text' else 150):
                return None
            if 'when' not in item:
                base[item['id']] = item
        for item in elements:
            if 'when' in item:
                rule = item['when']
                if (not isinstance(rule, dict) or set(rule) != {'source', 'equals'}
                        or rule['equals'] not in base[rule['source']]['options']):
                    return None
            if item['type'] == 'waveform' and (base[item['enabled']]['type'] != 'switch' or base[item['level']]['type'] != 'slider'):
                return None
        if declared == called and any('initial' in e or 'dialog' in e for e in base.values()):
            return spec
    except (ValueError, KeyError, TypeError, RecursionError):
        return None
    return None


def _ranges(content):
    marker = ''
    demo = False
    for n, raw in enumerate(content.split('\n')):
        line = raw.removesuffix('\r')
        if not marker:
            opening = _FENCE.fullmatch(line)
            if opening:
                marker, tag = opening.groups()
                demo = tag.strip().lower() == 'nexus-ui'
                start = n
        elif len(line) - len(line.lstrip(' ')) <= 3 and len(line.strip()) >= len(marker) and not line.strip().strip(marker[0]):
            if demo:
                yield start, n
            marker = ''
            demo = False
    if demo:
        yield start, None


def project(content, label='Preparing preview…'):
    if 'nexus-ui' not in content.lower():
        return content
    lines = content.split('\n')
    for start, end in reversed(list(_ranges(content))):
        lines[start:None if end is None else end + 1] = [label]
    return '\n'.join(lines)


def annotate(messages):
    """Run only after the transcript assembler verifies every part. Never trust projection flags from the wire."""
    prompts, carry, count = {}, set(), 0
    for m in messages:
        m.pop('ui_demo', None)
        turn = m.get('turn_id')
        if not isinstance(turn, str) or not turn or ':history:' in turn:
            continue
        if m.get('role') == 'user':
            prompts[turn] = target(m['content'], count)
            carry.discard(turn)
            if prompts[turn] and _carry(m['content']):
                carry.add(turn)
        elif m.get('role') == 'assistant' and m.get('status') in ('completed', 'COMPLETED') and prompts.get(turn) is not None:
            content = m['content']
            if 'nexus-ui' not in content.lower():
                continue
            spans = list(_ranges(content))
            if len(spans) == 1 and spans[0][1] is not None:
                start, end = spans[0]
                spec = parse('\n'.join(content.split('\n')[start + 1:end]))
                if spec:
                    count += 1
                    m['ui_demo'] = dict(line=start, number=count, parent=prompts[turn], summary=spec['summary'])
                    if turn in carry:
                        m['ui_demo']['carry_choices'] = True
                    continue
            if spans:
                m['ui_demo'] = {'number': 0, 'summary': 'Interactive preview unavailable. Ask for a revised design.'}
    return messages


def turns_for(history, prompt):
    history = annotate([dict(row) for row in history])
    count = sum(bool(m.get('ui_demo', {}).get('number')) for m in history)
    chosen = target(prompt, count)
    turns = []
    if chosen is not None:
        instruction = DEMO_INSTRUCTION
        if chosen:
            instruction += f'\nRevise design {chosen}, the single retained complete nexus-ui definition.'
            if _carry(prompt):
                instruction += '\nThe client will restore compatible choices locally. Keep control IDs and types. Do not request values.'
        turns.append({'role': 'system', 'content': instruction})
    for m in history:
        if m.get('role') not in ('user', 'assistant') or not m.get('content'):
            continue
        content = m['content']
        meta = m.get('ui_demo')
        if meta and (not chosen or chosen != meta['number']):
            content = project(content, meta['summary'])
        turns.append({'role': m['role'], 'content': content})
    return turns
