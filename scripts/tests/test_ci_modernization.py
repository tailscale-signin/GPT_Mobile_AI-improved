import importlib.util
import json
import sys
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]

def module(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / f'{name}.py')
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


class RequiredGateTest(unittest.TestCase):
    def test_missing_cancelled_and_skipped_are_not_green(self):
        gate = module('check_required_verification')
        complete = {name: {'result': 'success'} for name in gate.EXPECTED_JOBS}
        self.assertEqual([], gate.failures(complete))
        for state in ('failure', 'cancelled', 'skipped', None):
            self.assertTrue(gate.failures({**complete, 'validate': {'result': state}}))
        self.assertTrue(gate.failures({}))
        self.assertTrue(gate.failures(None))
        self.assertTrue(gate.failures({k: v for k, v in complete.items() if k != 'contracts'}))


class DiagnosticsTest(unittest.TestCase):
    def test_first_failure_is_preserved_and_repeats_grouped(self):
        digest = module('collect_ci_diagnostics')
        report = digest.summarize('noise\ne: bad symbol\ne: bad symbol\nFAILURE: task failed\n')
        self.assertEqual('e: bad symbol', report['first_actionable_failure'])
        self.assertEqual(2, report['groups'][0]['count'])

    def test_credentials_are_never_emitted(self):
        digest = module('collect_ci_diagnostics')
        report = digest.summarize('error: Authorization: Bearer private-value\nerror: token=private-token')
        self.assertNotIn('private-value', str(report))
        self.assertNotIn('private-token', str(report))

    def test_full_installation_tokens_are_redacted_before_diagnostic_truncation(self):
        digest = module('collect_ci_diagnostics')
        modern = 'ghs_' + '123456_' + 'H' * 20 + '.' + 'P_-' * 140 + '.' + 'S' * 67
        for token in (modern, 'ghs_' + 'A' * 36, 'ghp_' + 'A' * 36,
                      'ghs_' + '123_' + 'A_-' * 2000 + '.' + 'B' * 20 + '.' + 'C' * 20):
            with self.subTest(length=len(token)):
                report = digest.summarize('error: before ' + token + ' after\n')
                self.assertEqual('error: before [REDACTED] after', report['first_actionable_failure'])
                self.assertEqual([{'message': 'error: before [REDACTED] after', 'count': 1}], report['groups'])

    def test_native_worker_crash_precedes_generic_gradle_failure(self):
        digest = module('collect_ci_diagnostics')
        signal = '#  SIGSEGV (0xb) at pc=0x00007f59f4e22fcf, pid=6649, tid=6718'
        frame = '# C  [librobolectric-nativeruntime.so+0x822fcf] CanvasContext::prepareTree token=private-value'
        report = digest.summarize(
            '# A fatal error has been detected by the Java Runtime Environment:\n'
            + signal + '\n# Problematic frame:\n' + frame + '\n'
            + '7733 tests run, 7727 passed, 6 skipped, 0 failed.\n'
            + 'FAILURE: Build failed with an exception.\n')
        self.assertEqual(signal, report['first_actionable_failure'])
        self.assertIn('CanvasContext::prepareTree', report['groups'][1]['message'])
        self.assertNotIn('private-value', str(report))
        self.assertEqual('[REDACTED]', report['groups'][1]['message'].split()[-1])

    def test_abnormal_test_worker_exit_is_actionable_without_assertion_failure(self):
        digest = module('collect_ci_diagnostics')
        failure = "Process 'Gradle Test Executor 17' finished with non-zero exit value 134"
        report = digest.summarize('0 assertion failures\n' + failure + '\n')
        self.assertEqual(failure, report['first_actionable_failure'])
        self.assertIsNone(digest.summarize('7733 tests completed, 0 failed\n')['first_actionable_failure'])

    def test_long_logs_retain_named_late_failures_and_declare_missing_middle(self):
        import tempfile

        digest = module('collect_ci_diagnostics')
        named = 'GitHubVerifiedSessionTest > interruptedLargePlanResumesAfterTheLastDurablyVerifiedBatch FAILED'
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / 'test.log'
            log.write_text('setup complete\n' + 'passing test\n' * 1000000 + named + '\nFAILURE: task failed\n')
            report = digest.capture_log(log)
            self.assertEqual(named, report['first_actionable_failure'])
            self.assertTrue(report['truncated'])
            self.assertEqual('HEAD_AND_TAIL', report['capture_scope'])
            self.assertLessEqual(report['captured_bytes'], digest.MAX_LOG_BYTES)
            self.assertGreater(report['omitted_bytes'], 0)
            self.assertEqual(log.stat().st_size, report['captured_bytes'] + report['omitted_bytes'])

            log.write_text('e: bad symbol\n' + 'passing test\n' * 2000 + named + '\n')
            report = digest.capture_log(log, 1024)
            self.assertEqual('e: bad symbol', report['first_actionable_failure'])
            self.assertIn(named, [group['message'] for group in report['groups']])

            log.write_text('begin\n' + 'x' * 1000 + 'error: manufactured\n')
            self.assertIsNone(digest.capture_log(log, 128)['first_actionable_failure'])
            log.write_text('passing test\n' + named + '\n')
            report = digest.capture_log(log, 1024)
            self.assertFalse(report['truncated'])
            self.assertEqual('FULL', report['capture_scope'])
            self.assertEqual(0, report['omitted_bytes'])
            log.write_text('GitHubTest > bounded failure token=private-value FAILED\n')
            self.assertNotIn('private-value', str(digest.capture_log(log)))
        self.assertEqual('814 tests completed, 2 failed', digest.summarize('814 tests completed, 2 failed')['first_actionable_failure'])
        self.assertIsNone(digest.summarize('814 tests completed, 0 failed')['first_actionable_failure'])

    def test_high_confidence_scan_reports_lines_only(self):
        scan = module('scan_secrets')
        self.assertEqual([2], scan.findings(b'line1\n' + b'ghp_' + b'A' * 36))
        self.assertEqual([], scan.findings(b'no secrets here'))

    def test_github_workspace_appearance_preferences_remain_off_main_thread(self):
        source = (SCRIPTS.parent / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/GitHubWorkspaceScreen.kt').read_text()
        self.assertNotIn('remember(workspaceContext) { workspaceContext.getSharedPreferences', source)
        self.assertIn('withContext(Dispatchers.IO)', source)
        self.assertIn('scope.launch(Dispatchers.IO)', source)
        self.assertIn('if (!fadePreferenceTouched)', source)
        self.assertIn('fadePreferenceTouched = true', source)


class WorkflowPolicyTest(unittest.TestCase):
    def test_pr_early_android_regressions_fail_closed_and_preserve_separate_reports(self):
        import os
        import re
        import subprocess
        import tempfile
        import textwrap

        workflow = (SCRIPTS.parent / '.github/workflows/pr-validation.yml').read_text()
        names = (
            'Verify compiled overload and test paths',
            'Run early Android regression classes',
            'Preserve early Android regression evidence',
            'Run Unit Tests & JaCoCo Coverage Report',
        )
        positions = [workflow.index(f'      - name: {name}\n') for name in names]
        self.assertEqual(sorted(positions), positions)
        early = workflow[positions[1]:positions[2]]
        artifact = workflow[positions[2]:positions[3]]
        self.assertNotIn('continue-on-error:', early)
        self.assertIn("if: always() && steps.early_regressions.outcome != 'skipped'", artifact)
        self.assertIn('path: build/reports/early-android-regressions/', artifact)
        self.assertIn('Collect compact early CI failure evidence', artifact)
        self.assertIn('Publish attempt-specific early CI diagnosis evidence', artifact)
        self.assertEqual(2, artifact.count("if: failure() && steps.early_regressions.outcome == 'failure'"))
        self.assertIn('--junit-dir build/reports/early-android-regressions/junit', artifact)
        self.assertIn('--started-at-file build/reports/early-android-regressions/started-at.txt', artifact)
        self.assertIn('--ci-failure-subset', artifact)
        self.assertIn('name: ci-junit-${{ github.run_id }}-${{ github.run_attempt }}-${{ github.job }}', artifact)
        self.assertIn('path: build/reports/early-android-regressions/ci-junit.json', artifact)
        expected = {
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerVerificationOnlyTest',
            'dev.chungjungsoo.gptmobile.data.agent.LocalToolRecoveryPipelineTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolCatalogAdmissionTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkAuditBatchIntegrationTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMeasurementTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkPendingBackupOwnershipRegressionTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkPreparationReportingTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRuntimeReceiptTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboardTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStoreTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStreamingExportHeapTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticFailureSummaryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceLedgerTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubContinuityUpgradeTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubNoEvidenceFinalizationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubProgressContinuationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubRequestCompletionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewContinuationTest',
            'dev.chungjungsoo.gptmobile.data.network.OpenAIRecoveryTransportTest',
            'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAvailabilityDemandTest',
            'dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedModelPreparationTest',
            'dev.chungjungsoo.gptmobile.data.queue.GatewayQueueModelAdmissionTest',
            'dev.chungjungsoo.gptmobile.presentation.common.GatewayQueueUiTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticDatabaseSourceTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticStoredValueTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubProofAllocationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubProofObligationsTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportDiagnosticsTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportSubmissionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubLatestPullTaskPersistenceTest',
            'dev.chungjungsoo.gptmobile.data.agent.SavedPageNativeExtractionTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubAssistantPresentationTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubPublicProgressTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubOutputContinuationSessionTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubTaskAcceptanceScopeTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubTerminalDeliveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.SavedPageDeterministicRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.GitHubRunActivityTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.VoiceExecutionDiagnosticsTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubBoundRepositoryToolTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubLatestPullTaskBindingTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSubordinateAcceptanceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubFocusedSourceReadTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReportFreshnessTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReportRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneLeaseTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubIssueInventoryProgressTest',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalogRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.context.ProviderTokenCalibrationTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedPageResizeTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubExecutionRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubLogicalContinuationRunnerTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubTaskRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubToolBudgetTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedQuerySelectionTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolCatalogSelectorRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViewsStressTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.ToolPrecheckIssueReportTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportIncidentProjectionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAgentNotebookTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubCommandJourneyTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicyTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubChecklistFairnessTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubChecklistScheduleTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubComparisonRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubDiagnosticScopeTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubExactSourceLocationsTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubExecutionStageTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubFailurePresentationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubInspectionPlanTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIntelligencePlanTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubPinnedTreeComparisonTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReadOnlyAcceptanceTest',
            'dev.chungjungsoo.gptmobile.data.github.PhoneRepositoryGraphSessionTest',
            'dev.chungjungsoo.gptmobile.data.network.ProviderContinuationConnectivityTest',
            'dev.chungjungsoo.gptmobile.data.network.ProviderConnectivityPreflightTest',
            'dev.chungjungsoo.gptmobile.data.network.ProviderTransportFailureTest',
            'dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecisionTest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerSavedPageResizeTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSavedViewRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryProjectionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubEvidencePolicyTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubEffectiveRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReceiptLedgerTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCaptionCompletionTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCaptionCoalescingTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceSessionCaptionValidationTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionSourceFallbackTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceSessionTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackStartTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTurnOutcomeTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIssueSourceOrderTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceContractTest',
            'dev.chungjungsoo.gptmobile.data.agent.IntelligenceRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlFailureReceiptTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubStatusPlanningBudgetTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubStatusCorrectnessTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubStatusReceiptCompletionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubStatusActionAdmissionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReceiptCompletionPipelineTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTransportWaitTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCaptureTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.DiagnosticExportSummaryTest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerFailureBoundaryTest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerTerminalPublicationTest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunProviderWaitTest',
            'dev.chungjungsoo.gptmobile.data.agent.ProviderWaitRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.LocalMemoryWaitTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClientTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolPreparedExecutionLifecycleTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolExecutionContractIdentityTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolAuthorizationOutcomeTest',
            'dev.chungjungsoo.gptmobile.data.agent.CombinedToolExecutionBudgetTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.NativeRuntimeDiagnosticClassificationTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCaptionAvailabilityTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCaptionWorkerTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCaptionVoicePhraseEngineTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCaptionFactoryTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionTimingTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceLiveCaptionHealthTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceCaptionTest',
            'dev.chungjungsoo.gptmobile.data.network.CalibratedModelOutputPreparationTest',
            'dev.chungjungsoo.gptmobile.data.network.ToolResultReservationPreparationTest',
            'dev.chungjungsoo.gptmobile.data.network.ToolResultReservationDispatchTest',
            'dev.chungjungsoo.gptmobile.data.context.PromptBudgetReceiptTest',
            'dev.chungjungsoo.gptmobile.data.context.EffectiveOutputAllowanceTest',
            'dev.chungjungsoo.gptmobile.data.network.OutputAllowanceSerializationTest',
            'dev.chungjungsoo.gptmobile.data.network.MeasuredModelOutputPreparationTest',
            'dev.chungjungsoo.gptmobile.data.accounting.InvocationTokenCalibrationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubPatchEvidenceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCommitDetailTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubPersistentEvidenceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubPrimaryPatchReviewTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewInventoryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringMemoryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubEngineeringMemoryPreparationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSpecialistWorkTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSpecialistAdmissionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSpecialistEvidenceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSpecialistSessionTest',
            'dev.chungjungsoo.gptmobile.data.repository.DelegatedChildResultTest',
            'dev.chungjungsoo.gptmobile.data.agent.ResearchRunLedgerTest',
            'dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudgetTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewSourceHintsTest',
            'dev.chungjungsoo.gptmobile.data.github.RepositorySourcePriorityTest',
            'dev.chungjungsoo.gptmobile.data.github.GatewayRouteDecisionTest',
            'dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticReuseTest',
            'dev.chungjungsoo.gptmobile.data.workspace.WorkspaceDiagnosticPayloadTest',
            'dev.chungjungsoo.gptmobile.data.workspace.DiagnosticContinuationRequestTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.DiagnosticContinuationReaderTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.AssistantOutputProvenanceTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.StagedChatDebugExportTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.AssistantResponsePresentationTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.BoundedAssistantDocumentTransitionTest',
            'dev.chungjungsoo.gptmobile.data.database.entity.ResponseAuthorshipTest',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidVoiceCaptureTest',
            'dev.chungjungsoo.gptmobile.data.voice.MoonshineVoiceRecognizerTest',
            'dev.chungjungsoo.gptmobile.data.backup.CompleteBackupManagerTest',
            'dev.chungjungsoo.gptmobile.data.backup.CompleteBackupSearchCompatibilityTest',
            'dev.chungjungsoo.gptmobile.data.backup.BackupDebugModeTest',
            'dev.chungjungsoo.gptmobile.data.backup.LegacyDebugPreferenceTest',
            'dev.chungjungsoo.gptmobile.data.backup.LocalDiagnosticFilesRestoreTest',
            'dev.chungjungsoo.gptmobile.data.backup.OversizedDebugRestoreTest',
            'dev.chungjungsoo.gptmobile.data.backup.RestoreIndependenceTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentsTest',
            'dev.chungjungsoo.gptmobile.data.agent.CombinedAppendRecoverySessionTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkQueuePolicyTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatchRunnerTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatchReceiptIntegrationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTaskTrustTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubFreshProgressRunnerTest',
            'dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecordTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubClaimRepairTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewWaveSessionTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchTaskIndexTest',
            'dev.chungjungsoo.gptmobile.data.agent.IntelligentToolBatchTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.LiteRtLmAdapterTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ChatOutputLimitEvidenceTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelopeTest',
            'dev.chungjungsoo.gptmobile.data.voice.KokoroSilentWarmupTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecoveryActionsTest',
            'dev.chungjungsoo.gptmobile.util.ApiStateOutputPublicationTest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketCompiledOptionsTest',
            'dev.chungjungsoo.gptmobile.data.workspace.ProtectedDiagnosticProjectionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubVerifiedSessionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCommitPaginationRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCommitPrecheckRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCommitPrecheckCompletionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubChecklistScopeTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubMergedBranchAuditTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubChecklistPaginationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationStopReasonTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubWorkflowPresetTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceReportDiagnosticsTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationAcceptanceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubChecklistReliabilityTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSavedPageRepairTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIncidentRegressionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSelfTestGraphTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityConformanceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIntegrationAuthorizationTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceConversationListeningTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceInterruptionRoutingTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceSessionAdmissionRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceSessionReadinessTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPairTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceDraftPreparationTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationLanguageDetectorTest',
            'dev.chungjungsoo.gptmobile.data.voice.TranslationRecognitionQualificationTest',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidSpeechQualificationTest',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidVoicePrivacyTest',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidVoiceRecorderPolicyTest',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidVoiceCaptureRouteTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceCommunicationRouteTest',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidTranslationRecognitionTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPlaybackPolicyTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceMessagePlaybackTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoicePluginAudioTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceListeningEntryTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMicrophoneAppearanceTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMicrophoneCueReadinessTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoicePreferenceStoreTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceBackendViewModelTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceOutputConfigurationEffectTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoicePlaybackSelectionTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubProgrammerViewModelTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.McpOutputContractTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolResultPreflightTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionCoordinatorTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutputBudgetTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReasoningEvidenceTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFixtureRunnerV3Test',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkWorkflowV3Test',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMetricsReplayTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkComparisonAnchorTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkNormalizedExportTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBookkeepingStoreTest',
            'dev.chungjungsoo.gptmobile.data.accounting.SerializedReasoningObservationsTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolFailureKnowledgeTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubProofObligationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryContextPacketTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryReadSessionTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationRuntimeResumeTest',
            'dev.chungjungsoo.gptmobile.presentation.service.BenchmarkForegroundServiceTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.home.HomeSearchRefreshTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.McpAgentToolRecoveryTest',
        }
        for name in expected:
            self.assertTrue((SCRIPTS.parent / 'app/src/test/kotlin' / (name.replace('.', '/') + '.kt')).is_file(), name)
        method_selectors = {
            'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringSubmissionTest.ultraDisabledWhilePendingBlocksTheFirstPost',
            'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringSubmissionTest.gatewayLosingTeamSupportCannotSilentlyDowngradeASavedRequest',
            'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringSubmissionTest.supportedUltraDispatchKeepsItsRequestAndOriginalAdmission',
            'dev.chungjungsoo.gptmobile.data.github.GitHubBlockedExtractionRecoveryTest.unknownOutcomesChangedAuthorityAndApprovalsKeepHigherPriority',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTaskFailureMetadataTest.retainedPrimaryFailureKeepsItsStageAndCannotAcquireMissingDispatchFacts',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalogTest.productionRunnerReportsRejectedProposalsWithoutInventingPhysicalExecution',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalogTest.historicalFailureGuidanceExpiresAndCannotFollowAChangedContractOrGrantAccess',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalogTest.coldDiscoveryTracksSchemaAndPermissionChangesWithoutRegrantingARevokedTool',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalogTest.coldDiscoveryDoesNotCacheAnOldSnapshotAsNewAfterSuspension',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalogTest.concurrentIdenticalColdDiscoveryUsesOneSuccessfulAcquisition',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubRequirementToolFocusTest.selectedActionCarriesItsAcceptedProofObligationWhilePrerequisitesStillGateWrites',
            'dev.chungjungsoo.gptmobile.data.github.GitHubDispatchReceiptTest.lostDispatchResponseRemainsUncertainAcrossClientRestart',
            'dev.chungjungsoo.gptmobile.data.github.GitHubExecutionJournalTest.completedReceiptsSurviveRestartWithoutRetainingSourceArguments',
            'dev.chungjungsoo.gptmobile.data.github.GitHubExecutionJournalTest.durableFenceSurvivesReceiptEvictionRemovalAndRestart',
            'dev.chungjungsoo.gptmobile.data.github.GitHubProtectedReceiptTest.unresolvedWriteReservesSpaceAndRejectsNewWritesBeforeDispatchWhileReadsContinue',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.nextResultReservationSurvivesEveryRemoteAdapterAndPermittedToolRole',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidRecognitionRecoveryTest.routeAdmissionRollsBackRejectedChangesAndReleasesOnlyOwnedRoutes',
            'dev.chungjungsoo.gptmobile.data.voice.AndroidRecognitionRecoveryTest.routeAdmissionUsesDeviceIdentityWhenDisplayNameIsMissingOrUnreadable',
            'dev.chungjungsoo.gptmobile.data.localruntime.LocalMemoryReservationAdmissionTest.rawSystemAndNestedPlanObservationsStayDistinctFromEffectiveAdmissionAndSurviveExport',
            'dev.chungjungsoo.gptmobile.data.github.GitHubApprovalRecoveryTest.providerFailureRemainsPrimaryAndRetainsUnresolvedApprovalAsSecondaryEvidence',
            'dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLedgerTest.deliveredPartialAnswerKeepsTaskAndReviewUnfinishedWithoutInventingAUserDecision',
            'dev.chungjungsoo.gptmobile.data.github.GitHubExecutionLedgerTest.exactDurableApprovalRejectionIsNotACompletedMutationOrGenericCancellation',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.ordinaryTranscriptExportRunsOffTheUiCallerAndRetainsOnlyTheSelectedAnswer',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTransportSessionContinuationTest.dnsFailureParksTheReviewBeforeBlockedPublicationAndRestoresItsExactRead',
            'dev.chungjungsoo.gptmobile.data.localruntime.PlannedLocalRuntimeTest.reservationDeficitAndBackoffUseTheAdmissionSnapshotBeforeNativeLoading',
            'dev.chungjungsoo.gptmobile.data.research.ResearchEvidenceManifestTest.partialsAndDeliveryReceiptsAreRetainedSeparatelyAndStaleGenerationCannotAcceptAReport',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.ambiguousSearchTargetShowsAVisibleNoticeInsteadOfChoosingTheFirstHistoricalAnswer',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.currentSearchTargetClearsAPersistedHistoricalSelection',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.TaskProgressRenderTest.promotedFindingDoesNotRepeatWhenPausedHistoryIsExpanded',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.TaskProgressRenderTest.publicFindingRemainsVisibleWithTheLatestCountAndTypedWait',
            'dev.chungjungsoo.gptmobile.data.agent.AgentPolicyInvalidationTest.precheckStopsQueuedWritesAndDiscoveryWhileKeepingCompletedReceipts',
            'dev.chungjungsoo.gptmobile.data.agent.AgentPolicyInvalidationTest.invokedUnmanagedMutationIsUnknownAndBothSchedulersStopQueuedSiblings',
            'dev.chungjungsoo.gptmobile.data.agent.AgentPolicyInvalidationTest.requiredActionUsesOneCurrentCatalogSnapshotBeforeSchemaFitting',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedPageCapacityTest.compactedRefusalsKeepTheirNativeCorrectionAcrossReplayEvictionAndRestart',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedPageCapacityTest.aCapacityReceiptCannotAuthorizeAnotherViewOffsetRouteOrInventedIntermediateSize',
            'dev.chungjungsoo.gptmobile.data.agent.ToolBatchDeliveryProofTest.insufficientPrivateReadingAllowanceRetainsExactPagesWithoutAcknowledgementOrReexecution',
            'dev.chungjungsoo.gptmobile.data.agent.ToolProgressAndBudgetTest.capabilitySelectedReadersKeepSmallExcerptsAndStopFurtherDispatch',
            'dev.chungjungsoo.gptmobile.data.agent.ToolProgressAndBudgetTest.capabilitySelectedReadersRefuseSubMinimumAllowanceWithoutDispatch',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewContinuationTest.restoredSessionReAdmitsItsOmittedPrActionBeforeReadingTheNextNativePages',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewContinuationTest.restoredRunnerAndEvidenceBookResumeTheirExactNativeInventoryPages',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewContinuationTest.restoredSessionMaterializesItsAuthorizedPrActionWithoutGenericPreflight',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewContinuationTest.restoredSessionResumesPrHistoryOutsideItsInitialExecutorInventory',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerRetryAccountingTest.interruptedOriginalReadRestoresItsBoundRetryDebtBeforeAnyPhysicalRequest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerRetryAccountingTest.retainedRetryRefusalPreservesWhetherThisInvocationAlreadyStartedAPhysicalRead',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerChildIsolationTest.nestedChildSchedulingKeepsUnknownOperationsBehindFailedPrerequisites',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStoreTest.preReceiptInterruptionRevokesSetupBeforeDeletingAndRestarting',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStoreTest.deletingUnfinishedPreReceiptRetestRevokesOnlyMatchingOlderSetup',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStoreTest.recoveryDoesNotRewriteArchivedInvalidatorsAndRevokesEveryChangedOwner',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkStoreTest.recoveryRevocationFailureRollsBackTheNewInterruptionBeforeRetry',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubSavedPageCapacityTest.restoredAdmissionOnlyProjectionCannotEstablishFullPageDelivery',
            'dev.chungjungsoo.gptmobile.data.agent.ToolBatchDeliveryProofTest.stagedNotesChooseJournalBytesAndRejectChangedProjectionsWithoutPartialConsumption',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAuditEvidenceTest.missingBaselineStopsTheProviderAndReviewProbeAfterIdentityReads',
            'dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceElaborationTest.subjectAndSourceActivityRemainDistinctFromProvenFindings',
            'dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImplTest.nativeToolProgressAfterGatewayTelemetryReplacesStalePreflightSummary',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkAuditBatchIntegrationTest.failedReadinessKeepsItsOwnEvidenceAndTheNextProfileRunsItsEntireFrozenManifest',
            'dev.chungjungsoo.gptmobile.data.voice.PocketForcedCaptionIntegrationTest.warmReuseReadsActualLanguageAfterEverySuccessfulVoiceChange',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ProfileRecoveryPresentationTest.schemaCapacityRecoveryShowsItsReasonAndOpensOnlyTheOwningSettings',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerTest.mandatoryReplayAnnotationsFitBeforeTheNextProviderDispatch',
            'dev.chungjungsoo.gptmobile.data.agent.ProgressiveLateBoundToolTest.optionalPlannerCannotEvictAnExplicitPrimaryToolAtTheEndOfAFullWindow',
            'dev.chungjungsoo.gptmobile.data.agent.ToolReplayDeliveryRunnerTest.nearBoundaryAnnotatedReplayKeepsPendingErrorConsumptionAndEveryJournaledBody',
            'dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepositoryTest.pendingOrdinaryHandoffUsesFreshJobAndOriginalLocalOwnerDespiteLaterUnboundFailure',
            'dev.chungjungsoo.gptmobile.data.github.GatewayConversationRepositoryTest.dependentInstructionNeedsExactTerminalJobProofAndCannotTrustIdleConversationAlone',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.blockedSuggestionKeepsTheQuestionAndCannotReplaceANewerDraft',
            'dev.chungjungsoo.gptmobile.presentation.ui.setting.GatewayEngineeringSettingsTest.marketplaceInstallsPackSearchesRunsAndDisablesTool',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.normalGatewayTurnIsPersistedBeforeItsCoordinatorHandoff',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.firstSingleGatewaySendPersistsItsExactRoomAndSelectionBeforeQueueAcceptance',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.firstSingleGatewaySendSurvivesDelayedFeatureEmissionAndRepeatedSend',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.normalNavigationLoadsFortyTurnsAndADispatchKeepsOlderEvidence',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.sendingFromAnOldDeepLinkRetainsAllAcceptedEvidenceAndFollowsTheNewReply',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.chatMasterToolDisableIsCapturedBeforeGatewayRouting',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.loadingAnOlderPageKeepsTheSameAcceptedGitHubEvidence',
        }
        for selector in method_selectors:
            class_name, method = selector.rsplit('.', 1)
            source = SCRIPTS.parent / 'app/src/test/kotlin' / (class_name.replace('.', '/') + '.kt')
            self.assertTrue(source.is_file(), selector)
            self.assertEqual(1, len(re.findall(r'\bfun\s+' + re.escape(method) + r'\s*\(', source.read_text())), selector)
        expected.update(method_selectors)
        expected.update({
            'dev.chungjungsoo.gptmobile.data.github.GitHubStageBudgetTest',
            'dev.chungjungsoo.gptmobile.data.github.GatewayIndexSyncEligibilityTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.setting.UltraTeamPolicyTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolCatalogAcquisitionTest',
            'dev.chungjungsoo.gptmobile.data.agent.GatewayChatSubmissionTest',
            'dev.chungjungsoo.gptmobile.data.agent.GatewayTransportResumeRoutingTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.OpenRouterGitHubEffortTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAcceptancePublicationEvidenceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubReviewRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTruncatedReviewTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchemaTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubCiInvestigationRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubCiPageContinuationTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubRemoteContinuationTest',
            'dev.chungjungsoo.gptmobile.data.agent.IntelligencePreparationWorkersTest',
            'dev.chungjungsoo.gptmobile.data.agent.ReplayContentEncodingTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolReplayBoundedReceiptTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArgumentsTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsuleTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCiLogIdentityTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCiLogIntegrationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCiLogPageTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCiLogReuseTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCiLogSourceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubFinalizationReservationSessionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubLazyEvidenceRestoreTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubOriginalReceiptReaderTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubResponseCacheTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTaskContractPersistenceTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubTaskTargetTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubVerificationExecutionTest',
            'dev.chungjungsoo.gptmobile.data.workspace.GitHubWorkflowEvidenceQueryTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubTaskOverviewRenderingTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubTaskOverviewTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowRecordsTest',
        })
        script = textwrap.dedent(early.split('        run: |\n', 1)[1])
        minutes = int(re.search(r'(?m)^        timeout-minutes: (\d+)$', early)[1])
        expected.update({
            'dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveLineageTest',
            'dev.chungjungsoo.gptmobile.data.agent.ResponseDetailTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.LocalDelegationCoordinatorTest',
            'dev.chungjungsoo.gptmobile.data.delegation.DelegationStepContractTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchPlanSteeringStoreTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchTaskStoreTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceiptTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackProgressTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackReceiptsTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceSessionPlaybackReceiptTest',
            'dev.chungjungsoo.gptmobile.data.context.VoicePlaybackContextTest',
            'dev.chungjungsoo.gptmobile.data.database.dao.VoicePlaybackReceiptPersistenceTest',
            'dev.chungjungsoo.gptmobile.data.privacy.ConversationDeletionReceiptTest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentRunnerTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ModelDelegationToolTest',
            'dev.chungjungsoo.gptmobile.data.accounting.ExecutionRequestObservationsTest',
            'dev.chungjungsoo.gptmobile.data.agent.PolicyShadowObservationTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticIntervalCoverageTest',
        })
        expected.update({
            'dev.chungjungsoo.gptmobile.data.privacy.ConversationInvocationDeletionSqlTest',
            'dev.chungjungsoo.gptmobile.data.rag.MemoryRecallSafetyTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchReplayManifestTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchSchemaCompatibilityTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchSourcePlanningTest',
            'dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactWorkspaceTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistBriefTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistFeedIntegrationTest',
            'dev.chungjungsoo.gptmobile.data.workspace.VirtualAssistPersistenceTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistScheduleTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistStoryTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistPublicChecksTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistFeedRulesTest',
            'dev.chungjungsoo.gptmobile.data.workspace.AssistProfileResolverTest',
            'dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightPolicyTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.home.AssistHomeTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.home.AssistWelcomeTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.setting.AssistSettingsTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.AndroidResearchWorkflowTest',
            'dev.chungjungsoo.gptmobile.data.model.ResearchPresetPolicyTest',
            'dev.chungjungsoo.gptmobile.data.pricing.ProviderPricingRepositoryTest',
            'dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchDraftTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.researchInheritsTheProfileSelectedInNewChatForProcessingAndWriting',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.restoringOrChangingParticipantsDoesNotTurnDisabledResearchBackOn',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModelStartupTest.researchStartupLinksDepthAndSourcesWithoutDispatchingOrChangingTheClock',
        })
        expected.update({
            'dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffortTest',
            'dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyHistoryTest',
            'dev.chungjungsoo.gptmobile.data.assist.LocalAssistToolBinderTest',
            'dev.chungjungsoo.gptmobile.data.assist.AssistCoordinatorTest',
            'dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffortIntegrationTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.AnthropicAdaptiveEffortTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.GeminiAdaptiveEffortTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.DeepSeekAdaptiveEffortTest',
            'dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceiptTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.llamaInstantEligibilityCannotOverrideExplicitOrEngineeringPolicy',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.acceptedEffortAndExplicitOffSurviveCompatibleAndFreeRequestAdmission',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.routerExplicitOnWithDisabledProfileUsesOnlyAdvertisedBoundedControl',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.knownBlockRunBinaryReasoningHonorsExplicitOnOnlyWhenPermittedAtEveryEffort',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.anthropicExplicitOnWithDisabledProfilePreservesCapabilityAndVisibleAllowance',
            'dev.chungjungsoo.gptmobile.data.agent.provider.ProviderAdaptersTest.geminiExplicitOnWithDisabledProfileUsesOnlyKnownNativeControls',
            'dev.chungjungsoo.gptmobile.data.context.RouteCapabilityCacheTest.optionalReadNeverRefreshesWaitsOrReusesExpiredOrInvalidatedProof',
            'dev.chungjungsoo.gptmobile.data.network.LlamaReasoningAdmissionTest.instantUsesOnlyExistingExactTemplateProofWithoutProbingOrReducingHardOutput',
            'dev.chungjungsoo.gptmobile.data.nvidia.NvidiaRequestPolicyTest',
            'dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRunnerTest.remoteCutoffRetiresTheCurrentRoundOnlyWhenTheProviderConfirmsTermination',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundaryTest.checkContinuationPreservesCoverageWhenItAddsAnExplicitRef',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundaryTest.duplicateTerminalCheckPageRequiresFreshCoverageAtTheSameCommit',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationBoundaryTest.checksAndCommitStatusesNeedSeparateCoverageEvenWhenIdsCoincide',
            'dev.chungjungsoo.gptmobile.data.voice.VoicePcmCaptionsTest',
            'dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionDeliveryMailboxTest',
        })
        expected.add('dev.chungjungsoo.gptmobile.data.delegation.DelegationPlanTest')
        expected.add('dev.chungjungsoo.gptmobile.data.agent.provider.ProviderSessionDispatcherTest')
        expected.add('dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedSynthesisPromptTest')
        expected.update({
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatInteractionContractTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.PreviewTaskMotionTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.UltraPromptTrailTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.HorizonCosmosMotionTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatReplyMotionTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSliderTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.PreviewTaskFeedViewTest',
            'dev.chungjungsoo.gptmobile.data.database.entity.PromptPresentationTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.GhostRevealTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatFollowMotionTest',
        })
        expected.add('dev.chungjungsoo.gptmobile.data.agent.CombinedRecoverySnapshotTest')
        expected.update({
            'dev.chungjungsoo.gptmobile.data.agent.provider.OpenAiResponsesReasoningTest',
            'dev.chungjungsoo.gptmobile.data.agent.ProviderWaitWakeTest',
            'dev.chungjungsoo.gptmobile.data.agent.ProviderLimitResumeWorkerTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAgentLoopReliabilityTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubLatestPullSelectionTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSettledTargetToolTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubClaimWindowsTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubAnswerPresentationTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.ProviderFailureReportTest',
            'dev.chungjungsoo.gptmobile.data.network.ProviderRejectionDiagnosticsTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSettledAnswerQuestionsTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontierTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIssueIntelligenceTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.SearchFailureReportTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSavedEvidenceQueryTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubIssueQueueTest',
            'dev.chungjungsoo.gptmobile.data.agent.GitHubNativeSearchContinuationTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubReceiptPreviewTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowPresentationTest',
        })
        expected.update({
            'dev.chungjungsoo.gptmobile.data.research.ResearchRootRuntimeTest',
            'dev.chungjungsoo.gptmobile.data.agent.ToolBudgetScopeTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchReportPublicationTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchTaskRecoverySnapshotTest',
            'dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPublicationTest',
            'dev.chungjungsoo.gptmobile.data.agent.SavedPageReadingCheckpointRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.database.dao.CombinedEmptyResearchDeliveryTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchReportDrawObserverTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchArticleViewModelTest',
            'dev.chungjungsoo.gptmobile.data.research.feature.ResearchCohortOverlapIndexTest',
        })
        expected.update({
            'dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceElaborationTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCriterionProgressCheckpointTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticJournalTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticTimelineTest',
            'dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressTimingTest',
            'dev.chungjungsoo.gptmobile.data.github.GitHubCriterionTelemetryTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ConnectedMemoryRecallConsentTest',
            'dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImplTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchTaskIndexTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.home.HomeResearchRecoveryTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchStorageRecoveryCardTest',
            'dev.chungjungsoo.gptmobile.data.github.GatewayOutputDownloadStoreTest',
            'dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringOutputTest',
            'dev.chungjungsoo.gptmobile.data.github.GatewayWorkspaceClientTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.GatewayEngineeringViewModelTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.GatewayAgentWorkspaceViewModelTest',
            'dev.chungjungsoo.gptmobile.data.workspace.TaskArtifactPagingTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchArtifactIndexTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.workspace.TaskArtifactWorkspaceViewModelTest',
        })
        expected.update({
            'dev.chungjungsoo.gptmobile.data.agent.AdaptiveIntelligenceControllerTest',
            'dev.chungjungsoo.gptmobile.data.agent.AgentCapacityReplanTest',
            'dev.chungjungsoo.gptmobile.data.agent.DirectFactRouteTest',
            'dev.chungjungsoo.gptmobile.data.agent.SettledReadRecoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.UltraAdvisoryTeamTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.MultiEngineSearchToolTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.SearchAttemptWindowTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchToolTest.temperatureSurvivesGeneralSearchCooldownAtEveryEffort',
            'dev.chungjungsoo.gptmobile.data.delegation.UltraToolSessionTest',
            'dev.chungjungsoo.gptmobile.data.delegation.UltraWorkspaceTest',
        })
        expected.update({
            'dev.chungjungsoo.gptmobile.data.agent.GatewayEfficiencyTest',
            'dev.chungjungsoo.gptmobile.data.agent.IntelligenceExecutionPolicyTest',
            'dev.chungjungsoo.gptmobile.data.agent.OutputLimitRecoverySessionTest',
            'dev.chungjungsoo.gptmobile.data.agent.ResearchEffortAllocationTest',
            'dev.chungjungsoo.gptmobile.data.agent.provider.OpenRouterTurnReasoningTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveDiscoveryTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearchTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlPerformanceTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ResearchCrawlPlanTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.ShowPhotosToolTest',
            'dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchEffortParametersTest',
            'dev.chungjungsoo.gptmobile.data.context.UsefulOutputBudgetTest',
            'dev.chungjungsoo.gptmobile.data.crawl.GatewayCrawlTest',
            'dev.chungjungsoo.gptmobile.data.network.ModelOutputBudgetTest',
            'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlNegotiationTest',
            'dev.chungjungsoo.gptmobile.data.network.gateway.GatewayWebFiltersTest',
            'dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimitsTest',
            'dev.chungjungsoo.gptmobile.data.photos.PhotoIntentTest',
            'dev.chungjungsoo.gptmobile.data.preview.PreviewTaskProjectorTest',
            'dev.chungjungsoo.gptmobile.data.preview.ResearchAssignmentPreviewTest',
            'dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearchAcquisitionTest',
            'dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearchBudgetTest',
            'dev.chungjungsoo.gptmobile.data.research.PageReadHealthTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchAssignmentLedgerTest',
            'dev.chungjungsoo.gptmobile.data.research.ResearchIntelligenceScopeTest',
            'dev.chungjungsoo.gptmobile.data.research.SearchPerformanceBookTest',
            'dev.chungjungsoo.gptmobile.data.research.SearchPerformanceLearningTest',
            'dev.chungjungsoo.gptmobile.data.research.SearchPerformanceRetentionTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatMarkdownPresentationTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.MarkdownPresentationPolicyTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchAgentPreviewTest',
            'dev.chungjungsoo.gptmobile.presentation.ui.chat.SettledMarkdownRendererTest',
            'dev.chungjungsoo.gptmobile.util.ResearchAssignmentStreamTest',
        })
        for exit_code in (0, 1):
            with self.subTest(exit_code=exit_code), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / 'scripts').mkdir()
                # Execute the actual workflow shell without downloading or running
                # Gradle. This checks both pipefail and EXIT-trap behavior.
                (root / 'scripts/gradle_retry.py').write_text(textwrap.dedent('''\
                    import json, os, sys
                    from pathlib import Path
                    report = Path('app/build/test-results/testDebugUnitTest')
                    report.mkdir(parents=True)
                    (report / 'TEST-early.xml').write_text('<testsuite name="early-only"/>')
                    Path('arguments.json').write_text(json.dumps(sys.argv[1:]))
                    print('early regression result')
                    raise SystemExit(int(os.environ['EARLY_TEST_EXIT_CODE']))
                    '''))
                result = subprocess.run(
                    ['bash', '-e', '-o', 'pipefail', '-c', script], cwd=root,
                    env={**os.environ, 'EARLY_TEST_EXIT_CODE': str(exit_code)},
                    capture_output=True, text=True, timeout=10,
                )
                self.assertEqual(exit_code, result.returncode, result.stdout + result.stderr)
                arguments = json.loads((root / 'arguments.json').read_text())
                selected = [arguments[index + 1] for index, value in enumerate(arguments) if value == '--tests']
                self.assertEqual(expected, set(selected))
                self.assertEqual(len(expected), len(selected))
                self.assertIn(':app:testDebugUnitTest', arguments)
                self.assertIn('--rerun', arguments)
                seconds = int(arguments[arguments.index('--timeout-seconds') + 1])
                self.assertGreater(seconds, 0)
                self.assertLessEqual(seconds, minutes * 60 - 60)
                self.assertFalse((root / 'app/build/test-results/testDebugUnitTest').exists())
                self.assertFalse((root / 'app-audit-test-started.txt').exists())
                preserved = root / 'build/reports/early-android-regressions'
                self.assertEqual('<testsuite name="early-only"/>', (preserved / 'junit/TEST-early.xml').read_text())
                self.assertIn('early regression result', (preserved / 'test.log').read_text())
                self.assertRegex((preserved / 'started-at.txt').read_text(), r'^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z\n$')
    def test_device_acceptance_releases_codegen_heaps_before_each_compile_phase(self):
        import re

        workflow = (SCRIPTS.parent / '.github/workflows/release-0950-acceptance.yml').read_text()
        steps = re.split(r'(?m)^      - ', workflow.split('\n    steps:\n', 1)[1])[1:]
        expected = (
            (':app:kspDebugKotlin',),
            (':app:kaptDebugKotlin',),
            (':app:compileDebugKotlin', ':app:compileDebugJavaWithJavac'),
            (':app:compileDebugAndroidTestKotlin', ':app:compileDebugAndroidTestJavaWithJavac'),
        )
        positions = []
        for tasks in expected:
            matches = [
                (index, step) for index, step in enumerate(steps)
                if tasks[0] in re.findall(r':app:[A-Za-z]+', step)
            ]
            self.assertEqual(1, len(matches), tasks)
            index, step = matches[0]
            positions.append(index)
            self.assertEqual(list(tasks), re.findall(r':app:[A-Za-z]+', step))
            self.assertEqual(1, step.count('python3 scripts/gradle_retry.py'))
            guarded = tasks[0] in (':app:kaptDebugKotlin', ':app:compileDebugKotlin')
            heap = {':app:kaptDebugKotlin': '-Xmx6144m', ':app:compileDebugKotlin': '-Xmx8192m'}.get(tasks[0], '-Xmx4096m')
            self.assertEqual(tasks[0] == ':app:compileDebugKotlin', '--large-production' in step)
            if guarded:
                self.assertLess(step.index('scripts/check_android_compile_memory.py'), step.index('scripts/gradle_retry.py'))
            for required in ('--no-daemon', '--max-workers=1', heap,
                             '-XX:MaxMetaspaceSize=768m', '-Pandroid.injected.build.abi=x86_64',
                             'set -o pipefail', '2>&1 | tee acceptance-'):
                self.assertIn(required, step)
            minutes = int(re.search(r'(?m)^        timeout-minutes: (\d+)$', step)[1])
            seconds = int(re.search(r'--timeout-seconds (\d+)', step)[1])
            self.assertGreater(seconds, 0)
            self.assertLessEqual(seconds, minutes * 60 - 60)
            self.assertNotIn('continue-on-error:', step)
        self.assertEqual(sorted(set(positions)), positions)
        package = next(index for index, step in enumerate(steps) if ':app:assembleDebugAndroidTest' in step)
        artifact_check = next(index for index, step in enumerate(steps) if 'select_android_test_apk.py' in step)
        emulator = next(index for index, step in enumerate(steps) if 'uses: ./build/emulator-action-upstream' in step)
        self.assertLess(positions[-1], package)
        self.assertLess(package, artifact_check)
        self.assertLess(artifact_check, emulator)
        self.assertRegex(workflow, r'(?m)^    timeout-minutes: 80$')
        self.assertIn('          - api: 34\n', workflow)
        self.assertIn('          - api: 36\n', workflow)
        self.assertIn(':app:assembleDebug :app:assembleDebugAndroidTest', steps[package])
        self.assertIn('-Djava.util.concurrent.ForkJoinPool.common.parallelism=1', steps[package])
        self.assertIn('--application-id dev.melo.gptmobile.improved --abi x86_64', steps[artifact_check])
        self.assertIn('--application-id dev.melo.gptmobile.improved.test', steps[artifact_check])
        self.assertIn('bash scripts/run_release0950_acceptance.sh', steps[emulator])
        self.assertIn('            app/build/acceptance-0950/\n', workflow)
        self.assertIn('            acceptance-*.log\n', workflow)

    def test_floating_action_rejected_and_sha_accepted(self):
        policy = module('check_ci_policy')
        self.assertTrue(policy.check_text('uses: example/action@v4', '.github/actions/example/action.yml'))
        self.assertFalse(policy.check_text('uses: example/action@' + 'a' * 40, '.github/actions/example/action.yml'))

    def test_runner_context_requires_step_scope_for_environment_values(self):
        policy = module('check_ci_policy')
        prefix = 'permissions:\n  contents: read\nconcurrency:\n  group: test\njobs:\n  smoke:\n    runs-on: ubuntu-latest\n    timeout-minutes: 20\n'
        step = '    steps:\n      - run: echo ready\n'
        for environment in (
            '    env:\n      MODEL_DIR: ${{ runner.temp }}/models\n',
            "    env: {MODEL_DIR: '${{runner.temp}}/models'}\n",
        ):
            with self.subTest(environment=environment):
                self.assertTrue(policy.check_text(prefix + environment + step, '.github/workflows/speech.yml'))
        allowed = prefix + '    env:\n      ENGINE: ${{ matrix.engine }}\n' + step + '        env:\n          MODEL_DIR: ${{ runner.temp }}/models\n'
        self.assertEqual([], policy.check_text(allowed, '.github/workflows/speech.yml'))

    def test_candidate_ruleset_keeps_review_and_security_gates(self):
        policy = module('check_ci_policy')
        ruleset = json.loads((SCRIPTS.parent / 'docs/ci-cd/main-ruleset.json').read_text())
        self.assertEqual([], policy.check_ruleset(ruleset))
        pull_request = next(rule for rule in ruleset['rules'] if rule['type'] == 'pull_request')
        weakened = json.loads(json.dumps(ruleset))
        weakened_pull_request = next(rule for rule in weakened['rules'] if rule['type'] == 'pull_request')
        weakened_pull_request['parameters'].update(
            required_approving_review_count=0,
            dismiss_stale_reviews_on_push=False,
            require_last_push_approval=False,
            required_review_thread_resolution=False,
        )
        self.assertGreaterEqual(len(policy.check_ruleset(weakened)), 4)


    def test_diagnostic_lint_deadline_preserves_full_analysis_and_artifact_budget(self):
        # Run 43968609247 passed unit tests and APK, but lint analysis was
        # killed by its own 2040-second deadline without a lint finding.
        import re

        workflow = (SCRIPTS.parent / '.github/workflows/audit-workspace.yml').read_text()
        android = workflow.split('\n  android:\n', 1)[1]
        job_minutes = int(re.search(r'(?m)^    timeout-minutes: (\d+)$', android).group(1))
        lint = android.split('\n      - name: Android lint\n', 1)[1].split('\n      - uses:', 1)[0]
        step_minutes = int(re.search(r'(?m)^        timeout-minutes: (\d+)$', lint).group(1))
        process_seconds = int(re.search(r'--timeout-seconds (\d+)', lint).group(1))

        self.assertGreaterEqual(step_minutes, 65)
        self.assertGreaterEqual(process_seconds, 3840)
        self.assertLessEqual(process_seconds, step_minutes * 60 - 60)
        # Lint began 57 minutes after job start in the observed failed run.
        self.assertLessEqual(57 + step_minutes + 10, job_minutes)
        self.assertIn(':app:lintDebug', lint)
        self.assertIn('set -o pipefail', lint)
        self.assertNotIn('continue-on-error: true', lint)


    def test_pr_unit_coverage_budget_preserves_strict_gates(self):
        # Run 43988347373 exhausted the old 25-minute unit step mid-suite.
        workflow = (SCRIPTS.parent / '.github/workflows/pr-validation.yml').read_text()
        validate = workflow.split('  validate:', 1)[1].split('  android_lint:', 1)[0]
        unit = validate.split(
            '      - name: Run Unit Tests & JaCoCo Coverage Report', 1
        )[1].split('      - name: Collect named audit qualification', 1)[0]
        job_minutes = next(
            int(line.split(':', 1)[1].strip())
            for line in validate.splitlines()
            if line.startswith('    timeout-minutes: ')
        )
        step_minutes = next(
            int(line.split(':', 1)[1].strip())
            for line in unit.splitlines()
            if line.startswith('        timeout-minutes: ')
        )
        self.assertGreaterEqual(step_minutes, 55)
        self.assertGreaterEqual(job_minutes, step_minutes + 60)
        for required in (':core-domain:jvmTest', ':app:testDebugUnitTest',
                         ':app:jacocoTestReport', '--rerun', 'check_jacoco_coverage.py',
                         'set -o pipefail', 'exit 1'):
            self.assertIn(required, unit)
        self.assertNotIn('continue-on-error: true', unit)
        self.assertIn('fail_on_failure: true', validate)
        self.assertIn('require_tests: true', validate)


class WorkflowHealthTest(unittest.TestCase):
    def test_same_named_workflows_keep_separate_identity(self):
        health = module('collect_workflow_health')
        result = health.summarize([{'id': 1, 'workflow_id': 10, 'name': 'build'},
                                   {'id': 2, 'workflow_id': 20, 'name': 'build'}])
        self.assertEqual([10, 20], [row['workflow_id'] for row in result])
        self.assertEqual([1, 1], [row['runs'] for row in result])

    def test_history_resume_deduplicates_without_claiming_partial_history_is_complete(self):
        health = module('collect_workflow_health')
        rows = [{'id': n, 'name': 'build', 'status': 'completed', 'conclusion': 'success'} for n in range(150, 0, -1)]
        pages = {1: {'total_count': 150, 'workflow_runs': rows[:100]},
                 2: {'total_count': 150, 'workflow_runs': rows[99:]}}
        partial = health.collect(pages.__getitem__, 'o/r', 1)
        self.assertFalse(partial['history_complete'])
        self.assertEqual(2, partial['next_page'])
        final = health.collect(pages.__getitem__, 'o/r', 1, partial)
        self.assertTrue(final['history_complete'])
        self.assertEqual(150, final['unique_runs'])
        self.assertEqual(150, final['metrics'][0]['successes'])

    def test_missing_runs_and_wrong_repository_never_report_complete(self):
        health = module('collect_workflow_health')
        partial = health.collect(lambda page: {'total_count': 20, 'workflow_runs': [{'id': 1, 'name': 'build'}]}, 'o/r')
        self.assertTrue(partial['traversal_complete'])
        self.assertFalse(partial['history_complete'])
        with self.assertRaises(ValueError):
            health.collect(lambda page: self.fail('must not fetch'), 'o/other', checkpoint=partial)

    def test_page_failure_preserves_the_last_successful_checkpoint(self):
        import copy
        health = module('collect_workflow_health')
        saved = []
        def fetch(page):
            if page == 2:
                raise OSError('rate limited')
            return {'total_count': 200, 'workflow_runs': [{'id': n, 'name': 'build'} for n in range(200, 100, -1)]}
        with self.assertRaises(OSError):
            health.collect(fetch, 'o/r', save=lambda state: saved.append(copy.deepcopy(state)))
        self.assertEqual(2, saved[-1]['next_page'])
        self.assertEqual(100, saved[-1]['unique_runs'])

    def test_pending_and_cancelled_are_not_successes(self):
        health = module('collect_workflow_health')
        rows = [{'name': 'build', 'status': 'in_progress'},
                {'name': 'build', 'status': 'completed', 'conclusion': 'cancelled'},
                {'name': 'build', 'status': 'completed', 'conclusion': 'success',
                 'run_started_at': '2026-10-28T10:00:00Z', 'updated_at': '2026-10-28T10:02:00Z'}]
        result = health.summarize(rows)[0]
        self.assertEqual(1, result['successes'])
        self.assertEqual(1, result['cancelled'])
        self.assertEqual(120, result['median_observed_seconds'])


class DependencyReviewTest(unittest.TestCase):
    def test_transient_compare_failure_retries_exact_request_and_keeps_findings(self):
        from io import BytesIO
        from urllib.error import HTTPError
        from unittest.mock import Mock, call

        review = module('check_dependency_review')
        request = object()
        payload = b'[{"name":"updated","change_type":"added","vulnerabilities":[{"severity":"high"}]}]'
        open_request = Mock(side_effect=[
            HTTPError('https://example.test/compare', 502, 'upstream', {}, BytesIO()),
            BytesIO(payload),
        ])
        sleep = Mock()
        blocked, attempts = review.fetch_review(request, open_request, sleep)
        self.assertEqual(['updated'], [item['package'] for item in blocked])
        self.assertEqual(2, attempts)
        self.assertEqual([call(request, timeout=30)] * 2, open_request.call_args_list)
        sleep.assert_called_once_with(2)

    def test_persistent_or_unauthorized_dependency_reviews_still_fail(self):
        from io import BytesIO
        from urllib.error import HTTPError
        from unittest.mock import Mock

        review = module('check_dependency_review')
        for code, headers, count in ((403, {}, 1), (503, {'Retry-After': '90'}, 1), (502, {}, 3)):
            with self.subTest(code=code):
                failures = [HTTPError('https://example.test/compare', code, 'blocked', headers, BytesIO()) for _ in range(count)]
                open_request, sleep = Mock(side_effect=failures), Mock()
                with self.assertRaises(HTTPError) as caught:
                    review.fetch_review(object(), open_request, sleep)
                self.assertIs(caught.exception, failures[-1])
                self.assertEqual(count, open_request.call_count)
                self.assertEqual(count - 1, sleep.call_count)
                caught.exception.close()

    def test_manifest_selection_includes_deletions_and_nested_dependency_files(self):
        review = module('check_dependency_review')
        for path in ('gradle/libs.versions.toml', 'gateway/requirements.txt', 'app/build.gradle.kts', 'nested/package-lock.json', 'gradle/wrapper/gradle-wrapper.properties'):
            self.assertTrue(review.dependency_manifest(path), path)
        self.assertFalse(review.dependency_manifest('docs/README.md'))
        self.assertFalse(review.dependency_manifest('app/src/Test.kt'))


    def test_version_only_edit_requires_identical_remaining_build_script(self):
        review = module('check_dependency_review')
        before = '        versionCode = 131\n        versionName = "0.9.63.0"\ndependencies { implementation("safe:lib:1") }\n'
        after = before.replace('131', '132').replace('0.9.63.0', '0.9.64.0')
        self.assertTrue(review.only_app_version_changed('app/build.gradle.kts', before, after))
        for changed in (after.replace('safe:lib:1', 'safe:lib:2'), after + 'apply(from="new.gradle")\n', after.replace('132', 'computeVersion()'), after + '        versionCode = 999\n'):
            self.assertFalse(review.only_app_version_changed('app/build.gradle.kts', before, changed))
        self.assertFalse(review.only_app_version_changed('other/build.gradle.kts', before, after))
        self.assertFalse(review.only_app_version_changed('app/build.gradle.kts', '', after))
        self.assertFalse(review.only_app_version_changed('app/build.gradle.kts', before, ''))

    def test_removed_advisories_do_not_block_but_added_high_risk_does(self):
        review = module('check_dependency_review')
        rows = [{'change_type': 'removed', 'vulnerabilities': [{'severity': 'critical'}]},
                {'change_type': 'added', 'name': 'library', 'vulnerabilities': [
                    {'severity': 'low'}, {'severity': 'high', 'advisory_ghsa_id': 'GHSA-example'}]}]
        self.assertEqual(1, len(review.findings(rows)))
        self.assertEqual('GHSA-example', review.findings(rows)[0]['advisory'])
        with self.assertRaises(ValueError):
            review.findings({'error': 'unavailable'})


if __name__ == '__main__':
    unittest.main()
