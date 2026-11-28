def header(package):
    return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

def mask(value):
    return re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*',
                  lambda m: ''.join('\n' if c == '\n' else ' ' for c in m[0]), value)

def block(value, needle):
    masked = mask(value)
    begin = value.index(needle)
    # Default lambdas inside a parameter list do not begin the declaration body.
    index = begin
    parens = brackets = 0
    while index < len(value):
        char = masked[index]
        if char == '(':
            parens += 1
        elif char == ')':
            parens -= 1
        elif char == '[':
            brackets += 1
        elif char == ']':
            brackets -= 1
        elif char == '{' and parens == 0 and brackets == 0:
            break
        index += 1
    brace = index
    index, depth = brace + 1, 1
    while depth:
        depth += (masked[index] == '{') - (masked[index] == '}')
        index += 1
    return value[begin:index]

def between(value, begin, end):
    return value[value.index(begin):value.index(end, value.index(begin))]

def line(value, needle):
    return next(part for part in value.splitlines() if needle in part)

def add(path):
    (src / Path(path).name).write_text(read(path))
    whole.append(path)

def part(path, name, transform, scope):
    code = transform(read(path))
    (src / name).write_text(code)
    slices.append({'parent': path, 'compiled_file': name, 'compiled_sha256': hashlib.sha256(code.encode()).hexdigest(), 'scope': scope})

def port(name, code, scope):
    (src / name).write_text(code)
    ports[name] = {'code': code, 'scope': scope}
