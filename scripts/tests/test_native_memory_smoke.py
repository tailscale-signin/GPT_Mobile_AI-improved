import ast
from contextlib import redirect_stdout
import importlib.util
import io
from pathlib import Path
import re
import tarfile
import tempfile
import unittest
import json

from scripts import check_release_scope as release_scope

spec = importlib.util.spec_from_file_location("native_smoke", Path(__file__).resolve().parents[1] / "check_native_memory_smoke.py")
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)


class NativeMemorySmokeReportTest(unittest.TestCase):
    def check_xml(self, content):
        with tempfile.TemporaryDirectory() as directory:
            Path(directory, "TEST-emulator.xml").write_text(content)
            smoke.check_reports(directory)

    def test_zero_tests_or_other_tests_cannot_pass(self):
        for content in ['<testsuite tests="0"/>', '<testsuite><testcase classname="Other" name="test"/></testsuite>']:
            with self.subTest(content=content), self.assertRaisesRegex(ValueError, "did not execute"):
                self.check_xml(content)

    def test_missing_report_cannot_pass(self):
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "no JUnit XML"):
            smoke.check_reports(directory)

    def test_actual_encoder_case_passes_and_failures_skips_do_not(self):
        for outcome in ["", "<failure/>", "<error/>", "<skipped/>"]:
            content = f'<testsuite><testcase classname="{smoke.TEST_CLASS}" name="{smoke.TEST_METHOD}">{outcome}</testcase></testsuite>'
            if outcome:
                with self.subTest(outcome=outcome), self.assertRaises(ValueError):
                    self.check_xml(content)
            else:
                self.check_xml(content)


class NativeMemoryInstrumentationTest(unittest.TestCase):
    START = f"""INSTRUMENTATION_STATUS: class={smoke.TEST_CLASS}
INSTRUMENTATION_STATUS: current=1
INSTRUMENTATION_STATUS: id=AndroidJUnitRunner
INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS: test={smoke.TEST_METHOD}
INSTRUMENTATION_STATUS_CODE: 1
"""
    SUCCESS = f"""INSTRUMENTATION_STATUS: class={smoke.TEST_CLASS}
INSTRUMENTATION_STATUS: test={smoke.TEST_METHOD}
INSTRUMENTATION_STATUS_CODE: 0
"""
    FINISH = "INSTRUMENTATION_RESULT: stream=\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"

    def check_output(self, content, **kwargs):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "instrumentation.txt")
            path.write_text(content)
            smoke.check_instrumentation(path, **kwargs)

    def test_optional_gpu_assumption_keeps_cpu_success_required(self):
        optional = ("GgufTest", "gpuTest")
        gpu = "INSTRUMENTATION_STATUS: class=GgufTest\nINSTRUMENTATION_STATUS: test=gpuTest\nINSTRUMENTATION_STATUS_CODE: -4\n"
        self.check_output(self.START + self.SUCCESS + gpu + self.FINISH, optional_assumptions={optional})
        with self.assertRaisesRegex(ValueError, "did not execute"):
            self.check_output(gpu + self.FINISH, optional_assumptions={optional})
        for code in [-1, -2, -3]:
            with self.subTest(code=code), self.assertRaisesRegex(ValueError, "failed or was skipped"):
                self.check_output(self.START + self.SUCCESS + gpu.replace("CODE: -4", f"CODE: {code}") + self.FINISH, optional_assumptions={optional})
        with self.assertRaisesRegex(ValueError, "failed or was skipped"):
            self.check_output(self.START + self.SUCCESS + gpu + self.FINISH, optional_assumptions={("OtherClass", "gpuTest")})
        with self.assertRaisesRegex(ValueError, "failed or was skipped"):
            self.check_output(self.START + self.SUCCESS.replace("CODE: 0", "CODE: -4") + self.FINISH, optional_assumptions={(smoke.TEST_CLASS, smoke.TEST_METHOD)})

    def test_real_test_protocol_passes_with_unix_or_adb_line_endings(self):
        output = self.START + self.SUCCESS + self.FINISH
        self.check_output(output)
        self.check_output(output.replace("\n", "\r\n"))

    def test_explicit_acceptance_identity_requires_its_own_packets(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory, "instrumentation.txt")
            path.write_text((self.START + self.SUCCESS + self.FINISH).replace(smoke.TEST_CLASS, "AcceptanceTest").replace(smoke.TEST_METHOD, "measured"))
            smoke.check_instrumentation(path, "AcceptanceTest", "measured")
            with self.assertRaisesRegex(ValueError, "did not execute"):
                smoke.check_instrumentation(path, "AcceptanceTest", "different")

    def test_zero_tests_wrong_test_and_incomplete_crash_cannot_pass(self):
        for output in [self.FINISH, self.START, self.START + self.FINISH, self.START + self.SUCCESS, (self.START + self.SUCCESS + self.FINISH).replace(smoke.TEST_CLASS, "OtherTest")]:
            with self.subTest(output=output), self.assertRaisesRegex(ValueError, "did not execute"):
                self.check_output(output)

    def test_assertions_errors_and_skips_cannot_pass(self):
        for code in [-1, -2, -3, -4]:
            output = self.START + self.SUCCESS.replace("STATUS_CODE: 0", f"STATUS_CODE: {code}") + self.FINISH
            with self.subTest(code=code), self.assertRaisesRegex(ValueError, "failed or was skipped"):
                self.check_output(output)

    def test_aborted_or_invalid_completion_cannot_pass(self):
        output = self.START + self.SUCCESS
        for ending in ["INSTRUMENTATION_FAILED: Unable to find instrumentation info", "INSTRUMENTATION_ABORTED: System has crashed", "INSTRUMENTATION_CODE: 0", "INSTRUMENTATION_CODE: -2"]:
            with self.subTest(ending=ending), self.assertRaises(ValueError):
                self.check_output(output + ending)
        for invalid in [self.SUCCESS + self.FINISH, self.START + self.START + self.SUCCESS + self.FINISH, self.START + self.SUCCESS + self.SUCCESS + self.FINISH]:
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                self.check_output(invalid)


    def test_aosp_no_english_tts_is_only_an_exactly_identified_prerequisite_skip(self):
        voice_class = 'dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoicePluginInstrumentedTest'
        voice_test = 'kokoroDelegateFallsBackToRealAndroidTextToSpeechWhenModelIsMissing'
        reason = 'The Android device has no available English TTS voice'
        identity = (voice_class, voice_test)
        # Reproduces API34 AndroidJUnitRunner: start(1), exact assumption(-4),
        # and completed instrumentation(-1). The old checker rejected this.
        started = (f'INSTRUMENTATION_STATUS: class={voice_class}\n'
                   f'INSTRUMENTATION_STATUS: test={voice_test}\n'
                   'INSTRUMENTATION_STATUS_CODE: 1\n')
        skipped = (f'INSTRUMENTATION_STATUS: class={voice_class}\n'
                   f'INSTRUMENTATION_STATUS: stack=org.junit.AssumptionViolatedException: {reason}\n'
                   f'INSTRUMENTATION_STATUS: test={voice_test}\n'
                   'INSTRUMENTATION_STATUS_CODE: -4\n')
        approved = {identity: reason}
        self.check_output(started + skipped + self.FINISH, test_class=voice_class, test_method=voice_test,
                          optional_assumption_reasons=approved)
        # API36, different exceptions and unrelated failures remain hard errors.
        with self.assertRaisesRegex(ValueError, 'failed or was skipped'):
            self.check_output(started + skipped + self.FINISH, test_class=voice_class, test_method=voice_test)
        for bad in (skipped.replace(reason, 'Unrelated instrumentation failure'),
                    skipped.replace('CODE: -4', 'CODE: -2'),
                    skipped.replace('org.junit.AssumptionViolatedException:', 'java.lang.IllegalStateException:')):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, 'failed or was skipped'):
                self.check_output(started + bad + self.FINISH, test_class=voice_class, test_method=voice_test,
                                  optional_assumption_reasons=approved)
        for bad in (skipped + self.FINISH,
                    started + skipped + skipped + self.FINISH,
                    started + skipped + f'INSTRUMENTATION_STATUS: class={voice_class}\n'
                                        f'INSTRUMENTATION_STATUS: test={voice_test}\n'
                                        'INSTRUMENTATION_STATUS_CODE: 0\n' + self.FINISH):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.check_output(bad, test_class=voice_class, test_method=voice_test,
                                  optional_assumption_reasons=approved)
        with self.assertRaisesRegex(ValueError, 'did not execute'):
            self.check_output(self.FINISH, test_class=voice_class, test_method=voice_test,
                              optional_assumption_reasons=approved)
        with self.assertRaisesRegex(ValueError, 'did not execute'):
            self.check_output(started + skipped + self.FINISH, optional_assumption_reasons=approved)


    def test_release_acceptance_executes_and_checks_real_native_memory_on_each_emulator(self):
        acceptance = (Path(__file__).resolve().parents[2] / 'scripts/run_release0950_acceptance.sh').read_text()
        self.assertIn(smoke.TEST_CLASS + '#' + smoke.TEST_METHOD, acceptance)
        self.assertIn('native_memory_status=${PIPESTATUS[0]}', acceptance)
        self.assertIn('if [ "$native_memory_status" -ne 0 ]; then exit "$native_memory_status"; fi', acceptance)
        self.assertIn("check_instrumentation(folder / 'native-memory-instrumentation.txt')", acceptance)
        self.assertIn('native-memory-instrumentation.txt', acceptance)

    def test_release_acceptance_verifies_all_current_conversation_glass_cases(self):
        # API34 and API36 executed real tests successfully but rejected a stale
        # method name. Keep the verifier in sync with every instrumented case.
        import re
        root = Path(__file__).resolve().parents[2]
        instrumented = (root / 'app/src/androidTest/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationGlassInstrumentedTest.kt').read_text()
        acceptance = (root / 'scripts/run_release0950_acceptance.sh').read_text()
        declared = re.findall(r'@Test\s+fun\s+(\w+)\s*\(', instrumented)
        block = re.search(
            r"for test in \(([^)]*)\):\n    check_instrumentation\(folder / 'conversation-glass-instrumentation.txt'",
            acceptance,
        )
        self.assertTrue(declared, 'No instrumented conversation-glass methods were discovered')
        self.assertIsNotNone(block, 'Acceptance verifier must check concrete conversation-glass methods')
        checked = re.findall(r"'(\w+)'", block.group(1))
        self.assertEqual(len(checked), len(set(checked)), 'Duplicate case in acceptance verifier')
        self.assertCountEqual(declared, checked, 'Acceptance verifier must track every real glass test')
        self.assertIn('conversation_glass_status=', acceptance)
        self.assertIn('if [ "$conversation_glass_status" -ne 0 ]; then exit "$conversation_glass_status"; fi', acceptance)

    def test_aosp_tts_prerequisite_scope_is_bound_to_ci_emulator_matrix(self):
        root = Path(__file__).resolve().parents[2]
        workflow = (root / '.github/workflows/release-0950-acceptance.yml').read_text()
        acceptance = (root / 'scripts/run_release0950_acceptance.sh').read_text()
        self.assertIn('ACCEPTANCE_EMULATOR_API=${{ matrix.api }} ACCEPTANCE_EMULATOR_TARGET=${{ matrix.target }}', workflow)
        self.assertIn("os.environ.get('ACCEPTANCE_EMULATOR_API') == '34'", acceptance)
        self.assertIn("os.environ.get('ACCEPTANCE_EMULATOR_TARGET') == 'default'", acceptance)
        self.assertIn('optional_assumption_reasons=aosp_tts_assumptions', acceptance)


    def test_scoped_release_allows_exact_aosp_smoke_fixes_and_no_generic_scripts(self):
        root = Path(__file__).resolve().parents[2]
        manifest = json.loads((root / 'release-scope.json').read_text())
        required = ['scripts/check_native_memory_smoke.py', 'scripts/tests/test_native_memory_smoke.py']
        # Exercise the exact-path contract independently of which files the next
        # version changes. Historical fixes already in its base need no re-release.
        self.assertNotIn('scripts/', manifest['allowedPaths'])
        manifest = {**manifest, 'allowedPaths': required}
        self.assertEqual('scoped', release_scope.validate(root, manifest, required))
        self.assertNotIn('scripts/', manifest['allowedPaths'])
        with self.assertRaisesRegex(ValueError, 'Changes outside release scope'):
            release_scope.validate(root, manifest, required + ['scripts/unrelated-regression.py'])


class LatestFeatureAcceptanceReceiptsTest(unittest.TestCase):
    SOURCES = {
        'privacy-migration-instrumentation.txt': 'data/database/PrivacyModeMigrationInstrumentedTest',
        'agent-persistence-instrumentation.txt': 'data/database/AgentPersistenceDaoInstrumentedTest',
        'backup-restore-instrumentation.txt': 'data/backup/DebugOffRestoreInstrumentedTest',
        'intelligence-restore-instrumentation.txt': 'data/agent/IntelligenceRestoreInstrumentedTest',
        'issue-recovery-instrumentation.txt': 'data/agent/IssueRecoveryInstrumentedTest',
        'profile-tool-registry-instrumentation.txt': 'data/agent/tool/ProfileToolRegistryTest',
        'privacy-profile-selection-instrumentation.txt': 'presentation/ui/home/PrivacyProfileSelectionInstrumentedTest',
        'bubble-actions-instrumentation.txt': 'presentation/ui/chat/BubbleActionMenuInstrumentedTest',
        'response-actions-instrumentation.txt': 'presentation/ui/chat/ResponseActionsInstrumentedTest',
        'editorial-photo-instrumentation.txt': 'presentation/ui/chat/EditorialPhotoInstrumentedTest',
        'highlight-editor-instrumentation.txt': 'presentation/ui/chat/HighlightEditorInstrumentedTest',
        'highlight-isolation-instrumentation.txt': 'presentation/ui/chat/HighlightIsolationInstrumentedTest',
        'voice-highlight-instrumentation.txt': 'presentation/ui/chat/VoiceHighlightInstrumentedTest',
        'favorite-voice-jump-instrumentation.txt': 'presentation/ui/home/FavoriteVoiceJumpTest',
        'mesh-chat-instrumentation.txt': 'presentation/ui/chat/MeshChatEntryInstrumentedTest',
        'studio-interaction-instrumentation.txt': 'presentation/ui/studio/StudioInteractionInstrumentedTest',
        'github-workspace-isolation-instrumentation.txt': 'presentation/ui/setting/GitHubWorkspaceIsolationInstrumentedTest',
        'offline-photo-ocr-instrumentation.txt': 'util/OfflinePhotoOcrInstrumentedTest',
        'interactive-response-instrumentation.txt': 'presentation/ui/chat/InteractiveResponseInstrumentedTest',
        'research-options-instrumentation.txt': 'presentation/ui/chat/ResearchRunOptionsInstrumentedTest',
        'research-windows-instrumentation.txt': 'presentation/ui/chat/ResearchWindowsInstrumentedTest',
        'chat-reply-interaction-instrumentation.txt': 'presentation/ui/chat/ChatReplyInteractionInstrumentedTest',
        'horizon-visual-instrumentation.txt': 'presentation/ui/chat/HorizonVisualInstrumentedTest',
        'github-prompt-motion-instrumentation.txt': 'presentation/ui/chat/GitHubPromptMotionInstrumentedTest',
        'composer-controls-instrumentation.txt': 'presentation/ui/chat/ComposerControlsInstrumentedTest',
        'memory-durability-instrumentation.txt': 'data/memory/MemoryDurabilityInstrumentedTest',
        'startup-content-instrumentation.txt': 'presentation/ui/chat/ChatStartupContentInstrumentedTest',
        'research-chart-instrumentation.txt': 'presentation/ui/research/ResearchReportInstrumentedTest',
        'batch-research-instrumentation.txt': 'presentation/ui/setting/BatchResearchPickerInstrumentedTest',
        'batch-explorer-instrumentation.txt': 'presentation/ui/setting/BatchExplorerInstrumentedTest',
        'composer-prediction-instrumentation.txt': 'presentation/ui/chat/ComposerPredictionInstrumentedTest',
        'reply-suggestions-instrumentation.txt': 'presentation/ui/chat/ReplySuggestionsInstrumentedTest',
        'inference-origin-instrumentation.txt': 'presentation/ui/chat/InferenceOriginInstrumentedTest',
        'ultra-profile-instrumentation.txt': 'presentation/ui/setting/UltraProfileInstrumentedTest',
        'voice-entry-instrumentation.txt': 'presentation/ui/voice/VoiceEntryInstrumentedTest',
        'voice-conversation-instrumentation.txt': 'presentation/ui/voice/VoiceConversationInstrumentedTest',
        'voice-microphone-instrumentation.txt': 'presentation/ui/voice/VoiceMicrophoneButtonInstrumentedTest',
        'voice-message-controls-instrumentation.txt': 'presentation/ui/voice/VoiceMessageControlsInstrumentedTest',
    }

    def setUp(self):
        self.root = Path(__file__).resolve().parents[2]
        runner = (self.root / 'scripts/run_release0950_acceptance.sh').read_text()
        validator = runner.split("python3 - <<'CHECK'\n", 1)[1].rsplit('\nCHECK', 1)[0]
        self.contracts = {}
        selected = []
        for node in ast.parse(validator).body:
            if not isinstance(node, ast.For):
                continue
            for child in ast.walk(node):
                if not (isinstance(child, ast.Call) and isinstance(child.func, ast.Name) and child.func.id == 'check_instrumentation'):
                    continue
                path = child.args[0]
                if not isinstance(path, ast.BinOp):
                    continue
                if isinstance(path.right, ast.Constant):
                    name = path.right.value
                elif ast.unparse(path.right) == "f'mesh-chat-{test}-instrumentation.txt'":
                    name = 'mesh-chat-instrumentation.txt'
                else:
                    continue
                if name not in self.SOURCES:
                    continue
                self.assertFalse(child.keywords, 'Latest feature receipts must not permit skipped tests')
                self.assertNotIn(name, self.contracts)
                self.contracts[name] = (ast.literal_eval(child.args[1]), ast.literal_eval(node.iter))
                selected.append(node)
        self.assertEqual(set(self.SOURCES), set(self.contracts), 'Acceptance must require every latest-feature suite')
        self.validator = compile(ast.Module(body=selected, type_ignores=[]), '<actual-acceptance-receipts>', 'exec')

    def test_every_current_privacy_persistence_and_caption_method_has_a_required_receipt(self):
        for name, source in self.SOURCES.items():
            with self.subTest(suite=name):
                text = (self.root / f'app/src/androidTest/kotlin/dev/chungjungsoo/gptmobile/{source}.kt').read_text()
                declared = re.findall(r'@Test\s+fun\s+(\w+)\s*\(', text)
                test_class, required = self.contracts[name]
                self.assertEqual('dev.chungjungsoo.gptmobile.' + source.replace('/', '.'), test_class)
                self.assertTrue(declared)
                self.assertEqual(len(required), len(set(required)), 'Duplicate required receipt')
                self.assertCountEqual(declared, required)
                if name in ('research-chart-instrumentation.txt', 'editorial-photo-instrumentation.txt'):
                    self.assertIn(f'-e class {test_class} ', (self.root / 'scripts/run_release0950_acceptance.sh').read_text())

    @staticmethod
    def packets(test_class, methods, omitted=None, skipped=None):
        packets = []
        for method in methods:
            if method == omitted:
                continue
            identity = f'INSTRUMENTATION_STATUS: class={test_class}\nINSTRUMENTATION_STATUS: test={method}\n'
            packets.append(identity + 'INSTRUMENTATION_STATUS_CODE: 1\n')
            packets.append(identity + f'INSTRUMENTATION_STATUS_CODE: {-4 if method == skipped else 0}\n')
        return ''.join(packets) + 'INSTRUMENTATION_CODE: -1\n'

    def test_actual_acceptance_checks_reject_each_missing_or_skipped_feature_receipt(self):
        with tempfile.TemporaryDirectory() as directory, redirect_stdout(io.StringIO()):
            folder = Path(directory)
            def receipt(name, methods, method):
                if name == 'mesh-chat-instrumentation.txt':
                    return f'mesh-chat-{method}-instrumentation.txt', (method,)
                return name, methods

            for name, (test_class, methods) in self.contracts.items():
                for method in methods:
                    filename, expected = receipt(name, methods, method)
                    (folder / filename).write_text(self.packets(test_class, expected))
            namespace = {'folder': folder, 'check_instrumentation': smoke.check_instrumentation}
            exec(self.validator, namespace)
            for name, (test_class, methods) in self.contracts.items():
                for method in methods:
                    filename, expected = receipt(name, methods, method)
                    for outcome in ('omitted', 'skipped', 'unfinished'):
                        with self.subTest(suite=name, method=method, outcome=outcome):
                            altered = (self.packets(test_class, expected).removesuffix('INSTRUMENTATION_CODE: -1\n')
                                       if outcome == 'unfinished' else self.packets(test_class, expected, **{outcome: method}))
                            (folder / filename).write_text(altered)
                            with self.assertRaises(ValueError):
                                exec(self.validator, namespace)
                            (folder / filename).write_text(self.packets(test_class, expected))


class HorizonVisualArtifactTest(unittest.TestCase):
    STATES = (
        'pro-idle', 'pro-generating', 'pro-generating-later', 'pro-completed',
        'ultra-generating', 'ultra-generating-later', 'ultra-completed', 'ultra-completed-later',
        'ultra-lifecycle-running', 'ultra-lifecycle-stopped', 'ultra-lifecycle-resumed',
    )

    def setUp(self):
        root = Path(__file__).resolve().parents[2]
        runner = (root / 'scripts/run_release0950_acceptance.sh').read_text()
        validator = runner.split("python3 - <<'CHECK'\n", 1)[1].rsplit('\nCHECK', 1)[0]
        selected = [node for node in ast.parse(validator).body if isinstance(node, ast.With)
                    and "'horizon-visual.tar'" in ast.unparse(node.items[0].context_expr)]
        self.assertEqual(1, len(selected), 'Native Horizon captures must be required')
        self.validator = compile(ast.Module(body=selected, type_ignores=[]), '<actual-horizon-artifacts>', 'exec')

    def write_archive(self, folder, omitted=None, corrupt=None, symlink=None):
        with tarfile.open(folder / 'horizon-visual.tar', 'w') as archive:
            for state in self.STATES:
                if state == omitted:
                    continue
                member = tarfile.TarInfo(f'horizon/{state}.png')
                content = b'not a PNG' if state == corrupt else b'\x89PNG\r\n\x1a\nfixture'
                if state == symlink:
                    member.type = tarfile.SYMTYPE
                    member.linkname = 'pro-idle.png'
                    archive.addfile(member)
                else:
                    member.size = len(content)
                    archive.addfile(member, io.BytesIO(content))

    def check_archive(self, folder):
        exec(self.validator, {'folder': folder, 'tarfile': tarfile})

    def test_complete_capture_set_passes_but_each_missing_frame_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = Path(directory)
            self.write_archive(folder)
            self.check_archive(folder)
            for state in self.STATES:
                with self.subTest(missing=state):
                    self.write_archive(folder, omitted=state)
                    with self.assertRaises(KeyError):
                        self.check_archive(folder)

    def test_missing_archive_invalid_image_and_symlink_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = Path(directory)
            with self.assertRaises(FileNotFoundError):
                self.check_archive(folder)
            for outcome in ('corrupt', 'symlink'):
                with self.subTest(outcome=outcome):
                    self.write_archive(folder, **{outcome: 'ultra-completed-later'})
                    with self.assertRaises(AssertionError):
                        self.check_archive(folder)


if __name__ == "__main__":
    unittest.main()
