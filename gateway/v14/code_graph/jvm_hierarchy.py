"""Bounded JVM declaration and possible-dispatch evidence, never receiver proof.

Only class-file metadata from the qualified compiler artifact is interpreted.
Application classes are neither loaded nor executed. A hidden or missing class
interrupts a hierarchy path; it cannot bridge the selected source visibility.
"""
from collections import defaultdict, deque
import hashlib
import json

PUBLIC, PRIVATE, PROTECTED, STATIC, FINAL = 1, 2, 4, 8, 16
INTERFACE, ABSTRACT = 512, 1024
OPCODES = {182: 'INVOKEVIRTUAL', 183: 'INVOKESPECIAL', 184: 'INVOKESTATIC', 185: 'INVOKEINTERFACE'}
MAX_CLASSES, MAX_PARENTS, MAX_INVOCATIONS = 100000, 200000, 1200000
MAX_QUERY_STEPS, MAX_RECEIVERS, MAX_TARGETS = 100000, 2500, 128


def numbered(value, maximum):
    return type(value) is int and 0 <= value < maximum


def type_name(value):
    return (isinstance(value, str) and 0 < len(value) <= 4096
            and not any(c in value for c in '.;[') and not any(ord(c) < 32 for c in value)
            and all(part and part not in {'.', '..'} for part in value.split('/')))


def method_key(key):
    if not isinstance(key, str) or not 1 < len(key) <= 8192:
        raise ValueError('Invalid JVM method key')
    prefix, separator, rest = key.partition('(')
    owner, dot, name = prefix.rpartition('.')
    descriptor = '(' + rest
    if (not separator or not dot or not type_name(owner) or not name
            or any(c in name for c in '.;/[') or any(ord(c) < 32 for c in name)):
        raise ValueError('Invalid JVM method key')
    def field(offset, void=False):
        start = offset
        while offset < len(descriptor) and descriptor[offset] == '[':
            offset += 1
        if offset - start > 255 or offset >= len(descriptor):
            raise ValueError('Invalid JVM descriptor')
        kind = descriptor[offset]
        if kind in 'BCDFIJSZ' or kind == 'V' and void and offset == start:
            return offset + 1
        if kind == 'L':
            end = descriptor.find(';', offset)
            if end > offset and type_name(descriptor[offset + 1:end]):
                return end + 1
        raise ValueError('Invalid JVM descriptor')
    offset = 1
    while offset < len(descriptor) and descriptor[offset] != ')':
        offset = field(offset)
    if offset >= len(descriptor) or field(offset + 1, True) != len(descriptor):
        raise ValueError('Invalid JVM descriptor')
    return owner, name + descriptor


class Hierarchy:
    def __init__(self, data, files, methods, visible):
        classes, access, invocations = (data.get(key) for key in ('classes', 'method_access', 'invocations'))
        coverage = data.get('hierarchy_coverage')
        if (not isinstance(classes, list) or len(classes) > MAX_CLASSES
                or not isinstance(access, list) or len(access) != len(methods)
                or not isinstance(invocations, list) or len(invocations) > MAX_INVOCATIONS
                or not isinstance(coverage, dict) or set(coverage) != {'excluded_classes', 'external_invocations'}
                or any(not numbered(value, 2 ** 31) for value in coverage.values())):
            raise ValueError('Invalid JVM hierarchy bounds')
        self.files, self.methods, self.access = files, methods, access
        self.classes, self.children, self.declarations = {}, defaultdict(list), defaultdict(dict)
        self.by_signature, self.by_caller = defaultdict(list), defaultdict(list)
        self.visible = set()
        parent_count = 0
        for row in classes:
            if not isinstance(row, list) or len(row) != 5:
                raise ValueError('Invalid JVM class record')
            owner, file, flags, parent, interfaces = row
            if (not type_name(owner) or owner in self.classes or not numbered(file, len(files))
                    or not numbered(flags, 0x40000) or parent and not type_name(parent)
                    or not isinstance(parent, str) or not isinstance(interfaces, list) or len(interfaces) > 64
                    or any(not type_name(name) for name in interfaces) or len(set(interfaces)) != len(interfaces)
                    or owner in [parent, *interfaces] or parent in interfaces):
                raise ValueError('Invalid JVM class record')
            parent_count += bool(parent) + len(interfaces)
            if parent_count > MAX_PARENTS:
                raise ValueError('JVM parent bound exceeded')
            self.classes[owner] = (file, flags, parent, tuple(interfaces))
            if file in visible:
                self.visible.add(owner)
        for owner, (_, flags, parent, interfaces) in self.classes.items():
            for ancestor in (parent, *interfaces):
                if ancestor:
                    self.children[ancestor].append(owner)
            if (parent in self.classes and self.classes[parent][1] & INTERFACE
                    or parent in self.classes and self.classes[parent][1] & FINAL
                    or any(name in self.classes and not self.classes[name][1] & INTERFACE for name in interfaces)
                    or flags & INTERFACE and parent not in {'', 'java/lang/Object'}):
                raise ValueError('Invalid JVM parent kind')
        # Topological validation also bounds cyclic/untrusted metadata without
        # recursive Python calls. Hashes use only visible ancestor definitions.
        waiting = {owner: sum(parent in self.classes for parent in (row[2], *row[3]) if parent)
                   for owner, row in self.classes.items()}
        queue = deque(sorted(owner for owner, count in waiting.items() if not count))
        order = []
        while queue:
            owner = queue.popleft()
            order.append(owner)
            for child in self.children[owner]:
                waiting[child] -= 1
                if waiting[child] == 0:
                    queue.append(child)
        if len(order) != len(self.classes):
            raise ValueError('Cyclic JVM hierarchy')
        self.type_fingerprints = {}
        for owner in order:
            file, flags, parent, interfaces = self.classes[owner]
            parents = [(name, self.type_fingerprints.get(name, 'EXTERNAL') if name in self.visible else 'UNAVAILABLE')
                       for name in (parent, *interfaces) if name]
            payload = [flags, parents] if owner in self.visible else ['UNAVAILABLE']
            self.type_fingerprints[owner] = hashlib.sha256(json.dumps(payload, separators=(',', ':')).encode()).hexdigest()
        self.owners, self.signatures = [], []
        for i, (key, file, _, _) in enumerate(methods):
            owner, signature = method_key(key)
            if (owner not in self.classes or self.classes[owner][0] != file
                    or not numbered(access[i], 0x40000) or signature in self.declarations[owner]):
                raise ValueError('Invalid JVM method declaration')
            self.owners.append(owner)
            self.signatures.append(signature)
            self.declarations[owner][signature] = i
        for row in invocations:
            if not isinstance(row, list) or len(row) != 4:
                raise ValueError('Invalid JVM invocation')
            caller, key, opcode, line = row
            owner, signature = method_key(key)
            if (not numbered(caller, len(methods)) or type(opcode) is not int or opcode not in OPCODES
                    or owner not in self.classes or not numbered(line, files[methods[caller][1]][2] + 1)
                    or signature.startswith('<clinit>') or signature.startswith('<init>') and opcode != 183):
                raise ValueError('Invalid JVM invocation')
            if methods[caller][1] in visible:
                self.by_signature[signature].append((caller, owner, opcode, line))
                self.by_caller[caller].append(owner)
        self.coverage = dict(coverage, artifact_classes=len(classes), visible_classes=len(self.visible),
                             all_artifact_classes_visible=len(classes) == len(self.visible),
                             external_parent_links=sum(name not in self.classes and name != 'java/lang/Object'
                                for row in self.classes.values() for name in (row[2], *row[3]) if name))

    def query(self):
        return Query(self)

    def semantic_fingerprint(self, method):
        return (self.methods[method][3], self.access[method], self.type_fingerprints[self.owners[method]],
                tuple(sorted({self.type_fingerprints[owner] for owner in self.by_caller.get(method, ())
                              if owner in self.visible})))

    def describe(self, owner):
        file, flags, _, _ = self.classes[owner]
        path, blob, _ = self.files[file]
        return {'symbol': owner, 'path': path, 'blob_sha': blob,
                'kind': 'interface' if flags & INTERFACE else 'class'}


class SearchLimit(Exception):
    pass


class Query:
    def __init__(self, hierarchy):
        self.h = hierarchy
        self.steps, self.reasons = 0, set()
        self.ancestors_cache, self.dispatch_cache, self.receiver_cache = {}, {}, {}

    def step(self):
        if self.steps >= MAX_QUERY_STEPS:
            self.reasons.add('HIERARCHY_SEARCH_LIMIT')
            raise SearchLimit()
        self.steps += 1

    def known(self, owner):
        self.step()
        if owner in self.h.visible:
            return True
        if owner and owner != 'java/lang/Object':
            self.reasons.add('HIERARCHY_SOURCE_UNAVAILABLE')
        return False

    def ancestors(self, owner):
        if owner in self.ancestors_cache:
            return self.ancestors_cache[owner]
        found, pending = [], [owner]
        seen = {owner}
        while pending:
            current = pending.pop()
            if not self.known(current):
                continue
            _, _, parent, interfaces = self.h.classes[current]
            for name in (parent, *interfaces):
                if name and name not in seen:
                    if len(seen) >= MAX_RECEIVERS:
                        self.reasons.add('HIERARCHY_TYPE_LIMIT')
                        break
                    seen.add(name)
                    if self.known(name):
                        found.append(name)
                        pending.append(name)
        self.ancestors_cache[owner] = found
        return found

    def receivers(self, owner):
        if owner in self.receiver_cache:
            return self.receiver_cache[owner]
        found, pending, seen = [], deque([owner]), {owner}
        while pending:
            current = pending.popleft()
            if not self.known(current):
                continue
            if not self.h.classes[current][1] & (INTERFACE | ABSTRACT):
                found.append(current)
            for child in self.h.children[current]:
                if child not in seen:
                    if len(seen) >= MAX_RECEIVERS:
                        self.reasons.add('DISPATCH_RECEIVER_LIMIT')
                        break
                    seen.add(child)
                    pending.append(child)
        self.receiver_cache[owner] = found
        return found

    def class_chain(self, owner):
        result = []
        while owner:
            if not self.known(owner):
                return result, owner == 'java/lang/Object'
            if len(result) >= MAX_RECEIVERS:
                self.reasons.add('HIERARCHY_TYPE_LIMIT')
                raise SearchLimit()
            result.append(owner)
            owner = self.h.classes[owner][2]
        return result, True

    def overrides(self, child, parent):
        self.step()
        if child == parent:
            return not self.h.access[child] & STATIC
        child_flags, parent_flags = self.h.access[child], self.h.access[parent]
        if (self.h.signatures[child] != self.h.signatures[parent]
                or child_flags & (PRIVATE | STATIC) or parent_flags & (PRIVATE | STATIC | FINAL)):
            return False
        if parent_flags & (PUBLIC | PROTECTED):
            return True
        owner, base = self.h.owners[child], self.h.owners[parent]
        package = lambda name: name.rpartition('/')[0]
        if package(owner) == package(base):
            return True
        # JVMS 5.4.5 permits transitive overriding of package-private methods
        # through an intervening public/protected declaration in that package.
        for middle in self.class_chain(self.h.classes[owner][2])[0]:
            if middle == base:
                break
            candidate = self.h.declarations[middle].get(self.h.signatures[parent])
            if (candidate is not None and self.h.access[candidate] & (PUBLIC | PROTECTED)
                    and not self.h.access[candidate] & (PRIVATE | STATIC | FINAL)
                    and package(middle) == package(base)):
                return True
        return False

    def interface_method(self, owner, signature):
        candidates = []
        for parent in self.ancestors(owner):
            if self.h.classes[parent][1] & INTERFACE:
                method = self.h.declarations[parent].get(signature)
                if method is not None and not self.h.access[method] & (PRIVATE | STATIC):
                    candidates.append(method)
        maximal = []
        for method in candidates:
            self.step()
            owner = self.h.owners[method]
            shadowed = False
            for other in candidates:
                self.step()
                if other != method and owner in self.ancestors(self.h.owners[other]):
                    shadowed = True
                    break
            if not shadowed:
                maximal.append(method)
        concrete = [method for method in maximal if not self.h.access[method] & ABSTRACT]
        if len(concrete) == 1:
            return concrete[0]
        if len(maximal) == 1:
            return maximal[0]
        if maximal:
            self.reasons.add('AMBIGUOUS_INTERFACE_DECLARATION')
        return None

    def declaration(self, owner, signature, opcode):
        if not self.known(owner):
            return None
        method = self.h.declarations[owner].get(signature)
        if method is not None:
            return method
        if signature.startswith('<init>') or self.h.classes[owner][1] & INTERFACE and opcode == 184:
            return None
        if not self.h.classes[owner][1] & INTERFACE:
            chain, complete = self.class_chain(self.h.classes[owner][2])
            for parent in chain:
                method = self.h.declarations[parent].get(signature)
                if method is not None:
                    return method
            if not complete:
                return None
        return self.interface_method(owner, signature) if opcode != 184 else None

    def selected(self, receiver, declaration):
        signature = self.h.signatures[declaration]
        chain, complete = self.class_chain(receiver)
        for owner in chain:
            method = self.h.declarations[owner].get(signature)
            if method is not None and self.overrides(method, declaration):
                return method
        return self.interface_method(receiver, signature) if complete else None

    def dispatch(self, caller, owner, signature, opcode):
        cache_key = (self.h.owners[caller] if opcode == 183 else '', owner, signature, opcode)
        if cache_key in self.dispatch_cache:
            return self.dispatch_cache[cache_key]
        result = {}
        declaration = self.declaration(owner, signature, opcode)
        if declaration is None:
            self.reasons.add('UNRESOLVED_COMPILED_DECLARATION')
            self.dispatch_cache[cache_key] = result
            return result
        flags = self.h.access[declaration]
        if ((opcode == 184) != bool(flags & STATIC)
                or opcode == 185 and not self.h.classes[owner][1] & INTERFACE):
            self.reasons.add('INCOMPATIBLE_COMPILED_INVOCATION')
            self.dispatch_cache[cache_key] = result
            return result
        actual = declaration
        if (opcode == 183 and not signature.startswith('<init>') and not flags & PRIVATE
                and self.h.classes[self.h.owners[caller]][1] & 0x20
                and not self.h.classes[owner][1] & INTERFACE
                and owner in self.ancestors(self.h.owners[caller])):
            # ACC_SUPER selection starts at the caller's direct superclass.
            parent = self.h.classes[self.h.owners[caller]][2]
            actual = self.declaration(parent, signature, opcode)
        if actual is not None:
            result[actual] = 'JVM_INVOKE_INSTRUCTION' if self.h.owners[actual] == owner else 'JVM_INHERITED_DECLARATION'
        if opcode in {182, 185} and not flags & (PRIVATE | FINAL):
            for receiver in self.receivers(owner):
                selected = self.selected(receiver, declaration)
                if selected is not None and selected != declaration and not self.h.access[selected] & ABSTRACT:
                    if selected not in result and len(result) >= MAX_TARGETS:
                        self.reasons.add('DISPATCH_TARGET_LIMIT')
                        break
                    result[selected] = 'JVM_POSSIBLE_DISPATCH'
        self.dispatch_cache[cache_key] = (result, declaration)
        return result, declaration

    def incoming(self, target):
        result = []
        signature = self.h.signatures[target]
        try:
            for caller, owner, opcode, line in self.h.by_signature.get(signature, ()):
                self.step()
                resolved = self.dispatch(caller, owner, signature, opcode)
                if not resolved:
                    continue
                targets, declaration = resolved
                if target in targets:
                    result.append((caller, line, {'confidence': targets[target], 'invocation': OPCODES[opcode],
                                                  'declared_target': self.h.methods[declaration][0]}))
        except SearchLimit:
            pass
        return result

    def coverage(self):
        return dict(self.h.coverage, searched_steps=self.steps, search_limit=MAX_QUERY_STEPS,
                    incomplete_reasons=sorted(self.reasons), truncated=any('LIMIT' in reason for reason in self.reasons),
                    source_hierarchy_complete=(not self.reasons and self.h.coverage['all_artifact_classes_visible']
                        and not self.h.coverage['excluded_classes'] and not self.h.coverage['external_parent_links']),
                    runtime_receiver='UNOBSERVED', closed_world=False)
