#!/usr/bin/env python3
"""Contextual, evidence-linked pronunciation experiments; never rewrite display text.

The caller supplies the backend's actual full-sentence phonemizer. Changes are
applied only when source words align with its output and the targeted word's
independent pronunciation matches exactly. This is not an accent classifier.
"""
from __future__ import annotations

import json
import math
import re
import unicodedata
from pathlib import Path

MAX_PROFILE_BYTES = 65_536
MAX_TEXT_CHARS = 4_096
MAX_PHONEMES = 16_384
ISLANDS = {"sao-miguel", "terceira", "santa-maria", "graciosa", "sao-jorge", "pico", "faial", "flores", "corvo"}
PUNCTUATION = frozenset(".,;:!?…—–\"“”«»()[]{}")
VOWELS = frozenset("aɐɑɒæeɛəɜɞɘɤɨiɪoɔɵuʊʉyʏøœɶ")
TOKEN = re.compile(r"[^\W_]+(?:['’\-][^\W_]+)*", re.UNICODE)
IDENTIFIER = re.compile(r"[a-z][a-z0-9-]{0,79}\Z")


class ProfileError(ValueError):
    """Invalid profile or a pronunciation change that cannot be aligned safely."""


def require(condition, message):
    if not condition:
        raise ProfileError(message)


def _key(word):
    return unicodedata.normalize("NFC", word).casefold()


def _number(value, low, high, name):
    # Check bounds before converting an arbitrary JSON integer to a float.
    require(type(value) in (int, float) and low <= value <= high and math.isfinite(value),
            f"{name} must be a finite number from {low} to {high}")


def validate_profile(profile):
    require(isinstance(profile, dict), "Profile must be an object")
    allowed = {"schemaVersion", "kind", "id", "description", "baseLocale", "targetLocale", "targetSubdivision", "targetIsland", "status", "sources", "rules", "prosody", "limitations"}
    require(set(profile) <= allowed, "Unsupported profile field")
    require(type(profile.get("schemaVersion")) is int and profile["schemaVersion"] == 1 and profile.get("kind") == "azorean-pronunciation-profile", "Unknown pronunciation profile format")
    require(isinstance(profile.get("id"), str) and IDENTIFIER.fullmatch(profile["id"]), "Invalid profile id")
    require(profile.get("baseLocale") == "pt-PT" and profile.get("targetLocale") == "pt-PT", "This bridge requires an explicit pt-PT baseline and target")
    require(profile.get("targetSubdivision") == "PT-20" and isinstance(profile.get("targetIsland"), str) and profile["targetIsland"] in ISLANDS, "Choose an explicit Azorean island")
    require(profile.get("status") == "experimental", "This workflow does not qualify an acoustic accent")
    sources = profile.get("sources")
    require(isinstance(sources, list) and 1 <= len(sources) <= 32, "Provide bounded source evidence")
    source_ids = set()
    for source in sources:
        require(isinstance(source, dict) and set(source) <= {"id", "url", "description", "locator"}, "Invalid source evidence")
        sid = source.get("id")
        require(isinstance(sid, str) and IDENTIFIER.fullmatch(sid) and sid not in source_ids, "Source ids must be unique")
        require(isinstance(source.get("url"), str) and source["url"].startswith("https://") and len(source["url"]) <= 2048, "Source requires an HTTPS citation")
        source_ids.add(sid)
    rules = profile.get("rules")
    require(isinstance(rules, list) and 1 <= len(rules) <= 64, "Provide one to 64 pronunciation rules")
    seen = set()
    for rule in rules:
        allowed_rule = {"id", "enabled", "operation", "words", "from", "to", "stress", "position", "evidenceIds", "rationale", "disabledReason"}
        require(isinstance(rule, dict) and set(rule) <= allowed_rule, "Unsupported rule field")
        rid = rule.get("id")
        require(isinstance(rid, str) and IDENTIFIER.fullmatch(rid) and rid not in seen, "Rule ids must be unique")
        seen.add(rid)
        require(type(rule.get("enabled")) is bool, "Rule enabled must be boolean")
        require(rule.get("operation") in ("replace", "delete"), "Unsupported phoneme operation")
        require(rule.get("stress") in ("primary", "any"), "Unsupported stress condition")
        require(rule.get("position") in ("any", "word_final"), "Unsupported position condition")
        words = rule.get("words")
        require(isinstance(words, list) and 1 <= len(words) <= 128, "Rules require bounded explicit words")
        require(all(isinstance(w, str) and 1 <= len(w) <= 80 and w.isalpha() and _key(w) == w for w in words), "Rule words must be lowercase normalized alphabetic words")
        require(len(set(words)) == len(words), "Duplicate rule words")
        inputs, outputs = rule.get("from"), rule.get("to")
        require(isinstance(inputs, list) and 1 <= len(inputs) <= 8 and all(isinstance(p, str) for p in inputs) and len(set(inputs)) == len(inputs), "Invalid input phoneme alternatives")
        require(isinstance(outputs, list) and len(outputs) <= 4, "Invalid output phonemes")
        for phone in inputs + outputs:
            require(isinstance(phone, str) and len(phone) == 1 and not phone.isspace() and not unicodedata.category(phone).startswith("C") and phone not in PUNCTUATION | {"ˈ", "ˌ", "^", "$", "_"}, "Rule requires individual speech phonemes")
        require((rule["operation"] == "delete") == (not outputs), "Delete must have no output; replace must have output")
        evidence = rule.get("evidenceIds")
        require(isinstance(evidence, list) and evidence and all(isinstance(e, str) and e in source_ids for e in evidence), "Rule cites missing evidence")
        require(isinstance(rule.get("rationale"), str) and 1 <= len(rule["rationale"]) <= 2000, "Rule requires a bounded rationale")
        if not rule["enabled"]:
            require(isinstance(rule.get("disabledReason"), str) and rule["disabledReason"], "Disabled rules need an explanation")
    prosody = profile.get("prosody")
    require(isinstance(prosody, dict) and set(prosody) == {"lengthScale", "sentenceSilenceSeconds", "evidenceStatus"}, "Only supported duration and sentence-pause controls may be requested")
    _number(prosody["lengthScale"], 0.5, 2.0, "lengthScale")
    _number(prosody["sentenceSilenceSeconds"], 0.0, 2.0, "sentenceSilenceSeconds")
    require(prosody["evidenceStatus"] in ("neutral_pending_listening", "experimental_manual_setting"), "Prosody is an experimental control, not measured native cadence")
    return profile


def load_profile(path):
    path = Path(path)
    require(path.is_file() and path.stat().st_size <= MAX_PROFILE_BYTES, "Profile is missing or exceeds the size limit")
    def pairs(items):
        result = {}
        for k, v in items:
            require(k not in result, "Duplicate JSON key")
            result[k] = v
        return result
    try:
        profile = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=pairs,
                             parse_constant=lambda value: (_ for _ in ()).throw(ProfileError("Non-finite JSON number")))
    except (UnicodeError, json.JSONDecodeError) as error:
        raise ProfileError("Profile is not valid UTF-8 JSON") from error
    return validate_profile(profile)


def _sentences(value):
    require(isinstance(value, (list, tuple)) and 1 <= len(value) <= 256, "Phonemizer must return bounded sentences")
    result = []
    count = 0
    for sentence in value:
        require(isinstance(sentence, (list, tuple)) and sentence, "Phonemizer returned an empty sentence")
        sentence = list(sentence)
        # Piper may emit learned multi-codepoint tokens (for example eɪ). Their
        # token identity must survive unchanged; splitting them changes ids.
        require(all(isinstance(p, str) and 1 <= len(p) <= 16
                    and not any(unicodedata.category(c).startswith("C") for c in p)
                    and (p == " " or not any(c.isspace() for c in p)) for p in sentence),
                "Phonemizer must return bounded atomic speech tokens")
        count += len(sentence)
        require(count <= MAX_PHONEMES, "Phonemizer output exceeds the limit")
        result.append(sentence)
    return result


def _word_groups(sentences):
    """Retain exact sentence/index positions; sentence punctuation is not a phone."""
    groups = []
    for si, sentence in enumerate(sentences):
        current = []
        for pi, phone in enumerate(sentence):
            if phone.isspace() or all(c in PUNCTUATION for c in phone):
                if current:
                    groups.append(current)
                    current = []
            else:
                current.append((si, pi, phone))
        if current:
            groups.append(current)
    return groups


def _primary_vowel(phones):
    """Only the first vowel after an explicit primary-stress marker is certain."""
    stressed = set()
    pending = False
    for index, phone in enumerate(phones):
        if phone == "ˈ":
            pending = True
        elif phone == "ˌ":
            pending = False
        elif any(c in VOWELS for c in phone):
            if pending:
                stressed.add(index)
            pending = False
    return stressed


def plan_sentence(text, profile, phonemize):
    """Compile a normal-text sentence into source-bound baseline/adapted phones.

    A matching lexeme cannot be rewritten when sentence/word phonemization is
    ambiguous. Nonmatching controls keep the backend's original phones exactly.
    Backend vocabulary/training coverage is a separate mandatory synthesis gate.
    """
    validate_profile(profile)
    require(isinstance(text, str) and text.strip() and len(text) <= MAX_TEXT_CHARS, "Supply a non-empty bounded sentence")
    require(not any(unicodedata.category(c).startswith("C") for c in text), "Sentence contains control characters")
    baseline = _sentences(phonemize(text))
    words = list(TOKEN.finditer(unicodedata.normalize("NFC", text)))
    # Normalization can change character offsets. Preserve original display text
    # and reject ambiguous source spans only when a rule actually targets it.
    normalized = unicodedata.normalize("NFC", text)
    enabled = [r for r in profile["rules"] if r["enabled"]]
    targeted = [(i, m, [r for r in enabled if _key(m.group()) in r["words"]]) for i, m in enumerate(words)]
    targeted = [(i, m, rs) for i, m, rs in targeted if rs]
    groups = _word_groups(baseline)
    if targeted:
        require(normalized == text, "Normalize targeted text to NFC before building source offsets")
        require(len(groups) == len(words), "Cannot align targeted words to the backend's sentence phonemes")
    edits, applied, skipped = {}, [], []
    cache = {}
    for index, match, rules in targeted:
        word = match.group()
        group = groups[index]
        phones = [p for _, _, p in group]
        if word not in cache:
            cache[word] = _word_groups(_sentences(phonemize(word)))
        independent = cache[word]
        require(len(independent) == 1 and phones == [p for _, _, p in independent[0]],
                f"Contextual phonemization of targeted word {word!r} needs explicit alignment review")
        primary = _primary_vowel(phones)
        for rule in rules:
            hits = []
            for position, (si, pi, phone) in enumerate(group):
                if phone not in rule["from"]:
                    continue
                if rule["position"] == "word_final" and position != len(group) - 1:
                    continue
                if rule["stress"] == "primary" and position not in primary:
                    continue
                require((si, pi) not in edits, "Two rules target the same phoneme")
                edits[(si, pi)] = rule["to"]
                hits.append({"sentenceIndex": si, "phonemeIndex": pi, "from": phone, "to": list(rule["to"])})
            event = {"ruleId": rule["id"], "word": word, "sourceStart": match.start(), "sourceEnd": match.end(), "evidenceIds": list(rule["evidenceIds"])}
            if hits:
                applied.append({**event, "changes": hits})
            else:
                skipped.append({**event, "reason": "phoneme_context_not_matched"})
    adapted = [[q for pi, p in enumerate(sentence) for q in edits.get((si, pi), [p])] for si, sentence in enumerate(baseline)]
    require(all(sentence for sentence in adapted), "Rules cannot remove an entire sentence")
    return {
        "schemaVersion": 1,
        "kind": "azorean-pronunciation-plan",
        "profileId": profile["id"],
        "displayText": text,
        "sourceOffsetUnit": "unicode_codepoints",
        "baseLocale": "pt-PT",
        "targetLocale": "pt-PT",
        "targetIsland": profile["targetIsland"],
        "baselinePhonemeSentences": baseline,
        "adaptedPhonemeSentences": adapted,
        "appliedRules": applied,
        "skippedRules": skipped,
        "disabledRules": [{"ruleId": r["id"], "reason": r["disabledReason"]} for r in profile["rules"] if not r["enabled"]],
        "prosody": dict(profile["prosody"]),
        "acousticQualification": "not_evaluated",
        "voiceIdentityPreservation": "not_evaluated",
        "androidImportCompatible": False,
    }
