import copy
import json
from pathlib import Path
import tempfile
import unittest

from scripts.azorean_pronunciation_profile import ProfileError, load_profile, plan_sentence, validate_profile


ROOT = Path(__file__).resolve().parents[2]
PROFILE = ROOT / "docs/voice/azorean-sao-miguel-experimental.json"
RESEARCH = ROOT / "docs/voice/azorean-sao-miguel-front-vowels-research.json"


def phonemizer(mapping):
    def run(text):
        return [list(mapping[text])]
    return run


class PronunciationProfileTest(unittest.TestCase):
    def setUp(self):
        self.profile = load_profile(PROFILE)

    def test_actual_final_phone_change_preserves_written_text_and_other_phones(self):
        text = "Quero comer contigo."
        phones = "kˈɛɾu kumˈeɾ kõtˈiɡu."
        plan = plan_sentence(text, self.profile, phonemizer({text: phones, "comer": "kumˈeɾ"}))
        self.assertEqual(text, plan["displayText"])
        self.assertEqual(phones, "".join(plan["baselinePhonemeSentences"][0]))
        self.assertEqual("kˈɛɾu kumˈe kõtˈiɡu.", "".join(plan["adaptedPhonemeSentences"][0]))
        event = plan["appliedRules"][0]
        self.assertEqual("comer", text[event["sourceStart"]:event["sourceEnd"]])
        self.assertEqual("infinitive-final-r", event["ruleId"])
        self.assertEqual(["leo-infinitive-discussion"], event["evidenceIds"])
        self.assertFalse(plan["androidImportCompatible"])
        self.assertEqual("not_evaluated", plan["acousticQualification"])

    def test_uppercase_word_matches_without_rewriting_display(self):
        plan = plan_sentence("COMER!", self.profile, phonemizer({"COMER!": "kumˈeɾ!", "COMER": "kumˈeɾ"}))
        self.assertEqual("COMER!", plan["displayText"])
        self.assertEqual("kumˈe!", "".join(plan["adaptedPhonemeSentences"][0]))

    def test_longer_word_does_not_trigger_infinitive_rule(self):
        text, phones = "O comércio abre.", "u kumˈɛɾsju ˈabɾɨ."
        plan = plan_sentence(text, self.profile, phonemizer({text: phones}))
        self.assertEqual([], plan["appliedRules"])
        self.assertEqual(plan["baselinePhonemeSentences"], plan["adaptedPhonemeSentences"])

    def test_disabled_front_vowel_rule_stays_unapplied(self):
        text = "Furnas."
        plan = plan_sentence(text, self.profile, phonemizer({text: "fˈuɾnɐʃ."}))
        self.assertEqual([], plan["appliedRules"])
        self.assertEqual(plan["baselinePhonemeSentences"], plan["adaptedPhonemeSentences"])
        self.assertEqual("primary-u-front-rounding", plan["disabledRules"][0]["ruleId"])

    def test_research_rule_changes_only_explicit_primary_stressed_u(self):
        profile = load_profile(RESEARCH)
        plan = plan_sentence("Gordura.", profile, phonemizer({"Gordura.": "ɡuɾdˈuɾɐ.", "Gordura": "ɡuɾdˈuɾɐ"}))
        self.assertEqual("ɡuɾdˈyɾɐ.", "".join(plan["adaptedPhonemeSentences"][0]))
        self.assertEqual(1, len(plan["appliedRules"][0]["changes"]))

    def test_unmarked_stress_is_not_inferred(self):
        profile = load_profile(RESEARCH)
        plan = plan_sentence("uva", profile, phonemizer({"uva": "uvɐ"}))
        self.assertEqual([], plan["appliedRules"])
        self.assertEqual("phoneme_context_not_matched", plan["skippedRules"][0]["reason"])

    def test_final_r_condition_does_not_delete_internal_r(self):
        plan = plan_sentence("passear", self.profile, phonemizer({"passear": "pɾɐsˈia"}))
        self.assertEqual([], plan["appliedRules"])

    def test_number_expansion_cannot_shift_a_target_to_the_wrong_word(self):
        text = "12 comer"
        with self.assertRaisesRegex(ProfileError, "Cannot align"):
            plan_sentence(text, self.profile, phonemizer({text: "dˈez dˈoɪʃ kumˈeɾ"}))

    def test_word_count_alone_does_not_establish_alignment(self):
        text = "comer hoje"
        with self.assertRaisesRegex(ProfileError, "explicit alignment"):
            plan_sentence(text, self.profile, phonemizer({text: "kumˈeʁ ˈoʒɨ", "comer": "kumˈeɾ"}))

    def test_multiple_phoneme_sentences_keep_their_boundaries(self):
        def phones(text):
            if text == "comer":
                return [list("kumˈeɾ")]
            if text == "passear":
                return [list("pɐsiˈaɾ")]
            return [list("kumˈeɾ."), list("pɐsiˈaɾ!")]
        plan = plan_sentence("comer. passear!", self.profile, phones)
        self.assertEqual([list("kumˈe."), list("pɐsiˈa!")], plan["adaptedPhonemeSentences"])
        self.assertEqual(2, len(plan["appliedRules"]))

    def test_overlapping_rules_are_rejected(self):
        profile = copy.deepcopy(self.profile)
        other = copy.deepcopy(profile["rules"][0])
        other["id"] = "another-rule"
        profile["rules"].append(other)
        with self.assertRaisesRegex(ProfileError, "same phoneme"):
            plan_sentence("comer", profile, phonemizer({"comer": "kumˈeɾ"}))

    def test_unknown_citation_rejected(self):
        self.profile["rules"][0]["evidenceIds"] = ["nonexistent"]
        with self.assertRaises(ProfileError):
            validate_profile(self.profile)

    def test_brazilian_baseline_or_unspecified_island_cannot_claim_this_profile(self):
        for key, value in [("baseLocale", "pt-BR"), ("targetLocale", "pt"), ("targetIsland", "unspecified"), ("status", "qualified")]:
            with self.subTest(key=key):
                p = copy.deepcopy(self.profile)
                p[key] = value
                with self.assertRaises(ProfileError):
                    validate_profile(p)

    def test_unsupported_pitch_or_unbounded_duration_is_rejected(self):
        for field, value in [("pitch", 1.1), ("lengthScale", float("nan")), ("lengthScale", True),
                             ("lengthScale", 10**400), ("sentenceSilenceSeconds", 3)]:
            with self.subTest(field=field, value=value):
                p = copy.deepcopy(self.profile)
                p["prosody"][field] = value
                with self.assertRaises(ProfileError):
                    validate_profile(p)

    def test_targeted_decomposed_unicode_does_not_corrupt_source_offsets(self):
        text = "comer cafe\u0301"
        with self.assertRaisesRegex(ProfileError, "NFC"):
            plan_sentence(text, self.profile, phonemizer({text: "kumˈeɾ kɐfˈɛ"}))

    def test_controls_do_not_need_guessed_word_alignment(self):
        text = "12"
        plan = plan_sentence(text, self.profile, phonemizer({text: "dˈozɨ"}))
        self.assertEqual(plan["baselinePhonemeSentences"], plan["adaptedPhonemeSentences"])

    def test_invalid_text_and_phonemizer_output_fail_before_changes(self):
        for text in ["", " ", "a" * 4097, "comer\nhoje"]:
            with self.subTest(text=text[:20]), self.assertRaises(ProfileError):
                plan_sentence(text, self.profile, lambda _: [list("a")])
        for output in [[], [[]], [["a" * 17]], [["a b"]], [["\x00"]]]:
            with self.subTest(output=output), self.assertRaises(ProfileError):
                plan_sentence("comer", self.profile, lambda _: output)

    def test_atomic_backend_diphthong_tokens_survive_a_neighboring_change(self):
        source = ["p", "ˈ", "eɪ", "ʃ", "ɨ", " ", "k", "u", "m", "ˈ", "e", "ɾ", "."]
        def phones(text):
            return [source] if text == "peixe comer." else [list("kumˈeɾ")]
        plan = plan_sentence("peixe comer.", self.profile, phones)
        self.assertEqual([source], plan["baselinePhonemeSentences"])
        self.assertEqual([source[:-2] + ["."]], plan["adaptedPhonemeSentences"])
        self.assertIn("eɪ", plan["adaptedPhonemeSentences"][0])

    def test_primary_stress_is_consumed_by_an_atomic_diphthong(self):
        profile = load_profile(RESEARCH)
        # Deliberately nonstandard fixture to test scope: a later u cannot
        # inherit stress already assigned to the preceding diphthong token.
        source = ["f", "ˈ", "eɪ", "u", "ɾ", "ɐ"]
        plan = plan_sentence("figura", profile, lambda _: [source])
        self.assertEqual([], plan["appliedRules"])
        self.assertEqual([source], plan["adaptedPhonemeSentences"])

    def test_duplicate_keys_and_nan_in_file_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "profile.json"
            for document in ['{"id":"a","id":"b"}', '{"id":NaN}']:
                path.write_text(document)
                with self.assertRaises(ProfileError):
                    load_profile(path)

    def test_oversize_profile_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "profile.json"
            path.write_text(" " * 65537)
            with self.assertRaises(ProfileError):
                load_profile(path)


if __name__ == "__main__":
    unittest.main()
