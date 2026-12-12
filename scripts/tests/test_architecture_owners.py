import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location('architecture_owners', Path(__file__).resolve().parents[1] / 'check_architecture_owners.py')
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)


class ArchitectureOwnerTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.path = CHECK.APP + '/dev/chungjungsoo/gptmobile/data/Owner.kt'
        self.write(self.path, 'package dev.chungjungsoo.gptmobile.data\nclass Owner { fun rawWrite() {} }\n')
        self.test = 'app/src/test/kotlin/OwnerTest.kt'
        self.write(self.test, 'package fixture\nclass OwnerTest { @Test fun preservesOwner() {} }\n')
        self.write('gate.yml', "run: tests --tests 'fixture.OwnerTest'\n")
        self.policy = {'schema_version': 1, 'owners': [{'symbol': 'Owner', 'path': self.path,
                       'authority': 'Durable state', 'exclusive_mutations': ['rawWrite']}],
                       'legacy_reverse_imports': [], 'critical_journey_workflow': 'gate.yml',
                       'critical_journey_tests': [{'path': self.test, 'class': 'fixture.OwnerTest'}]}

    def write(self, path, source):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(source)

    def check(self):
        CHECK.validate(self.policy, self.root)

    def test_single_owner_and_explicit_test_gate_pass_without_qualification_claim(self):
        self.check()

    def test_second_owner_or_raw_mutation_bypass_is_rejected(self):
        path = CHECK.APP + '/Other.kt'
        for source, message in [('class Owner {}', 'one definition'), ('fun bypass() = dao.rawWrite()', 'mutation bypasses')]:
            with self.subTest(source=source):
                self.write(path, source)
                with self.assertRaisesRegex(ValueError, message):
                    self.check()

    def test_quoted_owner_name_cannot_hide_duplicate_authority(self):
        self.write(CHECK.APP + '/Other.kt', 'class `Owner` {}')
        with self.assertRaisesRegex(ValueError, 'one definition'):
            self.check()

    def test_exclusive_mutation_cannot_escape_through_callable_reference_or_quoted_name(self):
        for source in ('val deferred = dao::rawWrite', 'val deferred = dao::`rawWrite`', 'fun bypass() = dao.`rawWrite`()'):
            with self.subTest(source=source):
                self.write(CHECK.APP + '/Other.kt', source)
                with self.assertRaisesRegex(ValueError, 'mutation bypasses'):
                    self.check()

    def test_unrelated_identifier_prefix_is_not_an_owner_or_mutation(self):
        self.write(CHECK.APP + '/Other.kt', 'class OwnerProjection { fun rawWriteProjection() {} }')
        self.check()

    def test_punctuation_in_quoted_identifier_cannot_hide_later_mutation(self):
        for name in ('"', '/*', '//', '}', '${'):
            with self.subTest(name=name):
                self.write(CHECK.APP + '/Other.kt', 'fun bypass(dao: Owner) { val `' + name + '` = 0; dao.rawWrite() }')
                with self.assertRaisesRegex(ValueError, 'mutation bypasses'):
                    self.check()

    def test_punctuation_in_quoted_identifier_cannot_hide_later_domain_dependency(self):
        self.write(CHECK.DOMAIN + '/Domain.kt', 'fun context() { val `"` = 0; val context: android.content.Context? = null }')
        with self.assertRaisesRegex(ValueError, 'Portable domain'):
            self.check()

    def test_quoted_identifier_in_template_cannot_end_its_code_context(self):
        self.write(CHECK.APP + '/Other.kt', 'fun bypass(dao: Owner) = "${run { val `"` = 0; dao.rawWrite() }}"')
        with self.assertRaisesRegex(ValueError, 'mutation bypasses'):
            self.check()

    def test_opaque_quoted_identifier_cannot_forge_a_different_owner_or_call(self):
        self.write(CHECK.APP + '/Other.kt', 'val `class Owner rawWrite android.content.Context` = 1')
        self.check()

    def test_simple_quoted_template_identifier_remains_executable_for_observer_checks(self):
        self.policy['observer_boundaries'] = [{'path': self.path, 'purpose': 'Observation only', 'forbidden_symbols': ['AgentRunCoordinator']}]
        original = (self.root / self.path).read_text()
        for expression in ('"$`AgentRunCoordinator`"', '"""$`AgentRunCoordinator`"""'):
            with self.subTest(expression=expression):
                self.write(self.path, original + '\nfun preview() = ' + expression)
                with self.assertRaisesRegex(ValueError, 'acquired dispatch authority'):
                    self.check()

    def test_escaped_quoted_template_is_literal_data(self):
        self.write(CHECK.APP + '/Other.kt', r'val text = "\$`rawWrite`"')
        self.check()

    def test_platform_and_app_dependencies_cannot_enter_portable_domain(self):
        for imported in ('android.content.Context', 'androidx.room.Room', 'dev.chungjungsoo.gptmobile.data.Owner'):
            self.write(CHECK.DOMAIN + '/Domain.kt', 'import ' + imported + '\nclass Portable {}')
            with self.assertRaisesRegex(ValueError, 'Portable domain'):
                self.check()

    def test_caption_core_has_the_same_portable_boundary_and_canonical_owner(self):
        path = CHECK.CAPTIONS + '/CaptionSession.kt'
        self.write(path, 'package fixture\nclass CaptionSession {}')
        self.policy['owners'].append({'symbol': 'CaptionSession', 'path': path,
                                      'authority': 'Observed playback caption state', 'exclusive_mutations': []})
        self.check()
        for source in ('import android.media.AudioTrack', 'val owner = dev.chungjungsoo.gptmobile.data.Owner()',
                       'import androidx.compose.runtime.State', 'import dev.chungjungsoo.gptmobile.presentation.ui.View'):
            with self.subTest(source=source):
                self.write(CHECK.CAPTIONS + '/Adapter.kt', source)
                with self.assertRaisesRegex(ValueError, 'Portable domain'):
                    self.check()
        self.write(CHECK.CAPTIONS + '/Adapter.kt', 'class CaptionSession {}')
        with self.assertRaisesRegex(ValueError, 'one definition'):
            self.check()

    def test_new_reverse_import_requires_review_and_retired_edge_cannot_linger(self):
        target = 'dev.chungjungsoo.gptmobile.presentation.ui.OwnerView'
        original = (self.root / self.path).read_text()
        self.write(self.path, 'import ' + target + '\n' + original)
        with self.assertRaisesRegex(ValueError, 'New data-to-presentation'):
            self.check()
        self.policy['legacy_reverse_imports'] = [{'path': self.path, 'target': target, 'retirement_condition': 'Move the shared interface'}]
        self.check()
        self.write(self.path, original)
        with self.assertRaisesRegex(ValueError, 'Remove retired'):
            self.check()

    def test_qualified_platform_references_cannot_bypass_portable_domain_boundary(self):
        for source in (
            'fun context(): android.content.Context = error("none")',
            '@androidx.room.Entity class Portable',
            'class Portable : dagger.Lazy<String>',
            'val owner = dev.chungjungsoo.gptmobile.data.Owner()',
            'val screen = dev.chungjungsoo.gptmobile.presentation.Screen()',
            'val value = "${android.os.Build.VERSION.SDK_INT}"',
            'val owner = dev . chungjungsoo . gptmobile\n . data . Owner()',
            'val owner = `dev`.`chungjungsoo`.`gptmobile`.`data`.`Owner`()',
            'val owner = dev /* comment */ . chungjungsoo.gptmobile.data.Owner()',
        ):
            with self.subTest(source=source):
                self.write(CHECK.DOMAIN + '/Domain.kt', source)
                with self.assertRaisesRegex(ValueError, 'Portable domain'):
                    self.check()

    def test_qualified_reverse_reference_is_reviewed_separately_from_import(self):
        target = 'dev.chungjungsoo.gptmobile.presentation.ui.OwnerView'
        original = (self.root / self.path).read_text()
        self.policy['legacy_reverse_imports'] = [{'path': self.path, 'target': target, 'retirement_condition': 'Move shared type'}]
        self.write(self.path, 'import ' + target + '\n' + original + '\nval value = ' + target + '.render()')
        with self.assertRaisesRegex(ValueError, 'New fully-qualified'):
            self.check()
        self.policy['legacy_reverse_references'] = [{'path': self.path, 'target': target + '.render', 'retirement_condition': 'Move rendering adapter'}]
        self.check()
        self.write(self.path, 'import ' + target + '\n' + original)
        with self.assertRaisesRegex(ValueError, 'Remove retired qualified'):
            self.check()

    def test_quoted_and_multiline_imports_still_obey_layer_boundary(self):
        for source in (
            'import `android`.`content`.`Context` as LocalContext',
            'import android /* qualification */ .\n content . Context',
            'import dev.chungjungsoo.gptmobile.data.*',
        ):
            with self.subTest(source=source):
                self.write(CHECK.DOMAIN + '/Domain.kt', source)
                with self.assertRaisesRegex(ValueError, 'Portable domain'):
                    self.check()

    def test_qualified_literals_do_not_create_dependencies_but_templates_do(self):
        self.write(CHECK.DOMAIN + '/Domain.kt', r'''
// android.content.Context
val ordinary = "android.content.Context"
val raw = """dev.chungjungsoo.gptmobile.data.Owner"""
val nested = "${"android.content.Context"}"
val escaped = "\${android.content.Context}"
''')
        self.check()
        self.write(CHECK.DOMAIN + '/Domain.kt', 'val raw = """${android.os.Build.VERSION.SDK_INT}"""')
        with self.assertRaisesRegex(ValueError, 'Portable domain'):
            self.check()

    def test_import_removal_cannot_mask_same_line_qualified_executable_code(self):
        self.write(CHECK.DOMAIN + '/Domain.kt', 'import kotlin.collections.List; val owner = dev.chungjungsoo.gptmobile.data.Owner()')
        with self.assertRaisesRegex(ValueError, 'Portable domain'):
            self.check()

    def test_qualified_allowance_requires_unique_entry_and_retirement_condition(self):
        target = 'dev.chungjungsoo.gptmobile.presentation.ui.OwnerView.render'
        self.write(self.path, (self.root / self.path).read_text() + '\nval view = ' + target + '()')
        entry = {'path': self.path, 'target': target, 'retirement_condition': 'Move adapter'}
        for entries in ([entry, entry], [{'path': self.path, 'target': target}]):
            with self.subTest(entries=entries):
                self.policy['legacy_reverse_references'] = entries
                with self.assertRaisesRegex(ValueError, 'unique entries and retirement'):
                    self.check()

    def test_comments_nested_comments_and_strings_cannot_forge_owners_or_imports(self):
        self.write(CHECK.APP + '/Literals.kt', '/* class Owner { /* nested */ } */\nval source = """\nimport dev.chungjungsoo.gptmobile.presentation.Bad\nrawWrite()\nclass Owner\n"""\n// class Owner\n')
        self.check()

    def test_critical_journey_cannot_be_removed_from_gate_or_test_source(self):
        self.write('gate.yml', 'run: unrelated tests')
        with self.assertRaisesRegex(ValueError, 'missing from early Android gate'):
            self.check()
        self.write('gate.yml', "--tests 'fixture.OwnerTest'")
        self.write(self.test, 'class OwnerTest {}')
        with self.assertRaisesRegex(ValueError, 'test owner missing'):
            self.check()

    def test_paths_cannot_escape_the_repository(self):
        self.policy['owners'][0]['path'] = '../Owner.kt'
        with self.assertRaisesRegex(ValueError, 'Noncanonical'):
            self.check()

    def test_observer_cannot_acquire_dispatch_authority(self):
        self.policy['observer_boundaries'] = [{'path': self.path, 'purpose': 'Observation only', 'forbidden_symbols': ['AgentRunCoordinator', 'resumeGeneration']}]
        self.check()
        self.write(self.path, (self.root / self.path).read_text() + '\nfun sideEffect() = worker.resumeGeneration()')
        with self.assertRaisesRegex(ValueError, 'acquired dispatch authority'):
            self.check()

    def test_commented_out_journey_is_not_selected(self):
        self.write('gate.yml', "# --tests 'fixture.OwnerTest'\nrun: other")
        with self.assertRaisesRegex(ValueError, 'missing from early Android gate'):
            self.check()

    def test_mutations_inside_executable_string_templates_are_rejected(self):
        examples = [
            'fun preview(dao: Owner) = "${dao.rawWrite()}"',
            'fun preview(dao: Owner) = """${dao.rawWrite()}"""',
            'fun preview(dao: Owner) = "${if (true) { dao.rawWrite() } else { "none" }}"',
            'fun preview(dao: Owner) = "${"nested: ${dao.rawWrite()}"}"',
            'fun preview(dao: Owner) = "${listOf(\'}\').let { /* } /* nested */ */ dao.rawWrite() }}"',
        ]
        for source in examples:
            with self.subTest(source=source):
                self.write(CHECK.APP + '/Template.kt', source)
                with self.assertRaisesRegex(ValueError, 'mutation bypasses'):
                    self.check()

    def test_observer_symbols_in_simple_and_expression_templates_are_rejected(self):
        self.policy['observer_boundaries'] = [{'path': self.path, 'purpose': 'Observation only', 'forbidden_symbols': ['AgentRunCoordinator', 'resumeGeneration']}]
        original = (self.root / self.path).read_text()
        for expression in ('"$AgentRunCoordinator"', '"${worker.resumeGeneration()}"', '"""${worker.resumeGeneration()}"""'):
            with self.subTest(expression=expression):
                self.write(self.path, original + '\nfun preview() = ' + expression)
                with self.assertRaisesRegex(ValueError, 'acquired dispatch authority'):
                    self.check()

    def test_template_literal_data_and_escaped_dollars_do_not_create_code(self):
        self.write(CHECK.APP + '/Literals.kt', r'''
val escaped = "\${dao.rawWrite()} class Owner"
val rawLiteral = """rawWrite() class Owner"""
val nestedLiteral = "${"rawWrite() class Owner"}"
val commentOnly = "${/* rawWrite() class Owner */ 1}"
''')
        self.check()

    def test_templates_preserve_offsets_and_newlines(self):
        source = 'val preview = """first\n${if (true) { "nested ${value}" } else { "literal" }}\nlast"""'
        projected = CHECK.code_only(source)
        self.assertEqual(len(source), len(projected))
        self.assertEqual([i for i, c in enumerate(source) if c == '\n'], [i for i, c in enumerate(projected) if c == '\n'])
        self.assertIn('if (true)', projected)
        self.assertIn('value', projected)
        self.assertNotIn('nested', projected)
        self.assertNotIn('literal', projected)


if __name__ == '__main__':
    unittest.main()
