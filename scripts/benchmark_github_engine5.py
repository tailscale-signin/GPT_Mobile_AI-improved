#!/usr/bin/env python3
"""Run versioned GitHub intelligence regression scenarios once against a clean checkout and export per-scenario JUnit evidence."""
import argparse
import datetime
import json
import re
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'dev.chungjungsoo.gptmobile.data.'
SCENARIOS = {
    'large_pr_2233': 'github.GitHubReviewInventoryTest.largeInventoryReturnsMetadataAndCountsDistinctPathsIndependentlyOfSourceReview',
    'changing_inventory': 'github.GitHubReviewInventoryTest.duplicatePagesFailAndDoNotPoisonResume',
    'interruption_and_missing_evidence': 'github.GitHubReviewInventoryTest.resumeReacquiresMissingOrAlteredPagesAndChecksCurrentAuthority',
    'moving_head': 'github.GitHubReviewInventoryTest.movingHeadCannotPublishPageAndOversizedInventoryCannotClaimCoverage',
    'malformed_arguments': 'github.GitHubReviewBaselineTest.malformedOrUnsupportedExplicitSelectorsCannotAuthorizeAnotherComparison',
    'restricted_schema': 'agent.GitHubSchemaBudgetWireTest.reportedSmallSlotRejectsIrreducibleInputAndAcceptsCompactScaffolding',
    'authorization_revision': 'agent.tool.GitHubEngineeringAuthorizationTest.approvalBindsExactPatchTaskAccountBranchAndRevision',
    'concurrent_publication': 'agent.tool.GitHubEngineeringRemoteReconciliationTest.mismatchedTreeIsConflict',
    'tested_sha_and_required_app': 'agent.tool.GitHubEngineeringCiPolicyTest.latestAttemptFromPinnedAppReplacesOldFailureWithoutTrustingAnotherApp',
    'request_bound_capabilities': 'github.GitHubCapabilityReadinessTest.capturedReadinessBindsScopeAuthoritySchemasAndCurrentExecutors',
    'fitted_round_binding': 'github.GitHubCapabilityReadinessTest.fittedRoundLinksOnlyAnObservedInvocationToItsExactInventory',
    'discovery_ceiling': 'github.GitHubChecklistFairnessTest.discretionaryCatalogTraversalYieldsUntilTheNextPageFitsTheDiscoveryBudget',
    'revoked_catalog': 'github.GitHubCatalogRecoveryTest.removingAllRepositoryGrantsInvalidatesTheRetainedDirectory',
    'half_open_mutation_fence': 'github.GitHubRequestCircuitTest.writesCannotOwnAHalfOpenProbeAndLateCallbacksCannotHealItsReplacement',
    'truncated_refresh': 'github.GitHubStatusCorrectnessTest.truncatedRefreshCannotBorrowTheEarlierCompleteTraversal',
    'middle_page_recovery': 'github.GitHubStatusCorrectnessTest.aClippedMiddlePageReacquiresItsSuffixOnceAtTheSelectedSha',
    'independent_acceptance': 'github.GitHubStatusCorrectnessTest.validIndependentStatusObservationsSurviveWithoutAHeadlineOrModelDraft',
    'oversized_check_proof': 'github.GitHubStatusCorrectnessTest.denseCheckPagesRetainExactRowIdentitiesAndAttemptNumbers',
    'restart_and_transport_backoff': 'agent.GitHubRecoveryProgressTest.aClaimedTransportRetrySurvivesProcessRestartAndOnlySuccessfulProgressResetsIt',
    'dependency_restoration': 'github.GitHubReadDependencyEvidenceTest.readySelectorsRetainExactSupplyingReceiptsAcrossRestart',
    'verification_reserve': 'github.GitHubVerificationReserveTest.knownRunNeedsOnlyOneCallButDiscoveryCannotConsumeTheLastOrCleanupAllowance',
    'ci_diagnosis': 'agent.GitHubCiInvestigationRecoveryTest.bootstrapRequiresLiveJobAndExactLiveLogEvidence',
    'receipt_backed_completion': 'github.ConversationCompletionReplayTest.conversationMeasurementRequiresVerifiedDeliveryAndKeepsProviderWaitsAndPartialWorkDistinct',
}


ENGINE6_SCENARIOS = {
    **SCENARIOS,
    'independent_recovery_replay': 'github.GitHubReviewInventoryTest.historicalInventoryRecoveryRequiresTwoIndependentlyDispatchedAndLinkedReplays',
    'page_17_two_resumers': 'github.GitHubReviewInventoryTest.readDeadlineAtPageSeventeenRetainsProgressAcrossTwoResumes',
    'typed_deadline': 'github.GitHubReviewProgressTest.widePullTimeoutGetsOneMetadataReadAndRetainsItsCauseIfThatReadTimesOut',
    'reacquire_paged_checks': 'github.GitHubStatusAuditRegressionTest.displacedChecksContractCanBeReacquiredOncePerNewPage',
    'empty_failed_workflows_partial_checks': 'github.GitHubCiObservationReportTest.completeFailureQuerySurvivesSkippedFirstCheckPageButCannotHideContradictoryChecks',
    'unanswered_choice_resume': 'agent.tool.GitHubDecisionToolTest.choiceParksRunnerAndRestoresTheOriginalInvocationWithoutAnotherPaidDiscoveryRound',
    'rejected_frame_transport': 'agent.ProtocolAndUsageRecoveryTest.rejectedToolFrameRetainsItsTransportAndRecoveryEvidence',
    'resumable_heap_pressure': 'diagnostics.StagedDiagnosticCaptureTest.repeatedHeapPressureUsesOneMoreTurnOnlyAfterDurableProgress',
    'fluctuating_input_before_pcm': 'voice.AndroidVoiceCaptureTest.twoBriefSilencesBeforeFirstAcceptedAudioShareTheSameRecorder',
    'thousand_and_one_checks': 'github.GitHubStatusCorrectnessTest.oversizedProducerMetadataRetainsEveryCheckAcrossElevenPages',
    'sixteen_claims_eight_criteria': 'github.GitHubStatusCorrectnessTest.sixteenVerifiedPullFactsCannotCompleteEightUnwitnessedRequirements',
    'read_proof_shadow': 'github.GitHubStatusCorrectnessTest.reserveTheLastAffordableCheckPagesOnlyForAnAcceptedRequirement',
    'local_rejection_recovery': 'agent.ToolBatchPlannerTest.onlyANewBoundStatusMayReopenThreeUnsentRevisionPrechecks',
    'malformed_tool_frames': 'agent.provider.LocalNativeToolFrameSessionTest.disabledUnknownMalformedAndMixedFramesNeverDispatch',
    'opaque_cursor_resume': 'github.GitHubGraphQlPaginationRetryTest.aTransientSecondPageResumesItsExactOpaqueCursorWithoutRepeatingTheFirstPage',
    'catalog_contract_refresh': 'github.GitHubCatalogRecoveryTest.legacyOrChangedContractRefreshesOnceWithoutErasingCompatibleReceipts',
    'late_transport_probe': 'github.GitHubRequestCircuitTest.recoveryProbeNeedsAnObservedResponseAndTlsOrLocalValidationCannotCloseIt',
    'checkpoint_transaction_timing': 'diagnostics.AppLogCaptureOwnershipTest.checkpointTransactionTimingsRespectRollbackAndCaptureEpoch',
    'causal_index_scope': 'diagnostics.DiagnosticFailureSummaryTest.causalIndexKeepsTheOriginalCodeAndRejectsOtherRunsAndAmbiguousReportIds',
    'unmapped_condition': 'github.GitHubRequestCompletionTest.passingCodeAndTestReceiptsDoNotProveAnUnmappedHandsetCondition',
    'compiler_proof_route': 'github.GitHubAcceptanceContractTest.compiledProofRoutesKeepUnknownClausesUnmappedAndCarryNoAuthority',
    'graph_competing_causes': 'github.GatewayIndexSyncObservationTest.phaseEvidenceKeepsCompetingCausesAndRefutationSeparateFromRemoteAcceptance',
    'graph_decode_or_validation': 'github.GatewayRepositoryIndexMirrorTest.corruptRecordCannotReplaceAValidMap',
    'mic_silenced_before_pcm': 'voice.MoonshineVoiceRecognizerTest.systemSilencedCaptureIsRecreatedOnceBeforePcmAndThenRecoversSpeech',
    'mic_silenced_after_pcm': 'voice.MoonshineVoiceRecognizerTest.lateSilencingDrainsCapturedAudioAndDeliversOnlyAnEditableTranscript',
    'playback_fallback_causes': 'voice.VoicePlaybackFailureTest.primaryCpuAndSystemFailuresRetainTheirOwnObservedCausesAndRequestedBackend',
    'captions_during_low_audio_reserve': 'voice.PocketCaptionVoicePhraseEngineTest.lowAudioReservePreemptsSlowAlignmentWhileCaptionsStayEnabledAndPcmMatchesCaptionsOff',
    'caption_model_admission': 'voice.PocketCaptionFactoryTest.multilingualBenchmarkUsesItsVerifiedForcedPackAndMemoryProbeBeforeNativeLoad',
    'voice_worker_first_cause': 'voice.VoiceInstallObservationTest.terminalWorkerCallbackRetainsTheFirstFailureUntilANewAttemptStarts',
}


ENGINE7_SCENARIOS = {
    'interaction_revision_delta': 'github.GitHubInteractionAuditTest.comparisonUsesBuildAndPreviousHeadOnlyWithinTheVerifiedRepository',
    'interaction_renewal_identity': 'github.GitHubInteractionAuditTest.expiredProgressAndRenewalActionAreStableUntilTheGrantChanges',
    'interaction_single_grant': 'workspace.ProtectedSynthesisCheckpointTest.competingWorkersShareOneDurableTimeGrantAcrossRepositoryRestarts',
    'interaction_streamed_incident': 'diagnostics.DiagnosticDatabaseSourceTest.terminalIncidentIsStreamedBeforeNewerActiveRunAndOptionalHistory',
    'interaction_duplicate_delivery': 'github.GitHubReviewInventoryTest.completedCheckpointCanBeRedeliveredWithoutRefetchAndDamagedStateRecovers',
    'interaction_metadata_recovery': 'github.GitHubReviewProgressTest.broadApplicationFailureCanUseOneSmallerAuthorizedRead',
    'interaction_prompt_scope': 'github.GitHubInteractionAuditTest.auditPromptSelectsPrReviewAndExplicitConformanceSelectsCatalog',
    'interaction_expiry': 'github.GitHubInteractionAuditTest.preflightUsesTheSameClockAcrossExpiredGrantsAndPendingChoices',
    'interaction_compact_incident': 'github.GitHubInteractionAuditTest.compactIncidentJoinsOnlyItsRunAndOmitsFreeformContent',
    'interaction_shared_refresh': 'github.GitHubObservationFreshnessTest.displacedReadSchemaIsReacquiredOnceForAllClaims',
    'interaction_inventory_2307': 'github.GitHubReviewInventoryTest.fourPageBatchesDoNotReadPreviouslyCommittedPrefixRows',
    'interaction_duplicate_after_restart': 'github.GitHubReviewInventoryTest.duplicateAcrossRestoredCheckpointCannotQualify',
    'interaction_pr_substep': 'github.GitHubWorkspaceClientTest.malformedFilesPreserveMetadataObservationAndOriginalError',
    **ENGINE6_SCENARIOS,
    'admitted_settings': 'github.GitHubChatPolicyTest.admittedPlanHonorsSavedControlsAndProtectsWorkflowAndConsentText',
    'accepted_allowance': 'github.GitHubChecklistReliabilityTest.resumedAllowanceRebasesConsumedCallsBeforeReservingProof',
    'suspended_reconciliation': 'agent.GitHubRequirementToolFocusTest.expiryAndRevocationSuspendReconciliationUntilAdmissionChanges',
    'final_comparison_proof': 'github.GitHubProgressContinuationTest.nativeComparisonGapCanResumeOnlyItsExactAuthorizedReadWithoutModelReplay',
    'policy_history': 'diagnostics.DiagnosticDatabaseSourceTest.historicalPolicyReferencesRemainBoundToTheSelectedChatAndRun',
}


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT, text=True).strip()


def outcome(selector, started):
    name, method = (PACKAGE + selector).rsplit('.', 1)
    path = ROOT / 'app/build/test-results/testDebugUnitTest' / ('TEST-' + name + '.xml')
    if not path.is_file() or path.stat().st_mtime_ns < started:
        return 'NOT_EXECUTED'
    matches = [case for case in ET.parse(path).getroot().iter('testcase')
               if case.get('classname') == name and case.get('name') == method]
    if len(matches) != 1:
        return 'NOT_VERIFIED'
    case = matches[0]
    if any(case.find(tag) is not None for tag in ('failure', 'error')):
        return 'FAILED'
    return 'SKIPPED' if case.find('skipped') is not None else 'PASSED'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--engine', choices=('5', '6', '7'), default='5')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--gradle', default=str(ROOT / 'gradlew'))
    parser.add_argument('--pr-number', type=int)
    parser.add_argument('--pr-base-sha')
    parser.add_argument('--pr-head-sha')
    args = parser.parse_args()
    scenarios = {'5': SCENARIOS, '6': ENGINE6_SCENARIOS, '7': ENGINE7_SCENARIOS}[args.engine]
    sha = git('rev-parse', 'HEAD')
    if git('status', '--porcelain'):
        parser.error('A clean checkout is required to bind the run to its tested revision.')
    pr_fields = (args.pr_number, args.pr_base_sha, args.pr_head_sha)
    if any(value is not None for value in pr_fields):
        if (not args.pr_number or args.pr_number < 1 or not re.fullmatch('[0-9a-f]{40}', args.pr_base_sha or '')
                or args.pr_head_sha != sha):
            parser.error('Provide a positive PR number, a full base SHA and the checked-out head SHA together.')
    build_script = (ROOT / 'app/build.gradle.kts').read_text()
    build = {'version_name': re.search(r'versionName = "([^"]+)"', build_script)[1],
             'version_code': int(re.search(r'versionCode = (\d+)', build_script)[1])}
    started = time.time_ns()
    command = [args.gradle, ':app:testDebugUnitTest', '--rerun']
    for selector in scenarios.values():
        command += ['--tests', PACKAGE + selector]
    launch_error = None
    try:
        exit_code = subprocess.run(command, cwd=ROOT, check=False).returncode
    except OSError as error:
        exit_code = None
        launch_error = type(error).__name__
    stable = git('rev-parse', 'HEAD') == sha and not git('status', '--porcelain')
    if not stable or launch_error:
        state = 'SOURCE_CHANGED' if not stable else 'NOT_EXECUTED'
        results = dict.fromkeys(scenarios, state)
    else:
        results = {name: outcome(selector, started) for name, selector in scenarios.items()}
    report = {'suite': f'github.engine{args.engine}.regression.v1', 'capture_id': str(uuid.uuid4()),
              'captured_at': datetime.datetime.now(datetime.timezone.utc).isoformat(), 'repository': 'tailscale-signin/GPT_Mobile_AI-improved',
              'source_sha': sha, 'tested_sha': sha if stable and any(s in ('PASSED', 'FAILED') for s in results.values()) else None,
              'build': build, 'pr': {'number': args.pr_number, 'base_sha': args.pr_base_sha, 'head_sha': args.pr_head_sha,
                                     'scope': 'CALLER_SUPPLIED_PR' if args.pr_number else 'CHECKOUT_ONLY'},
              'scope': 'ANDROID_JVM_FIXTURES', 'gradle_exit_code': exit_code, 'gradle_launch_error': launch_error, 'scenarios': results,
              'completeness': 'COMPLETE' if stable and all(s in ('PASSED', 'FAILED') for s in results.values()) else 'PARTIAL',
              'provider_tokens': None, 'live_github_calls': None}
    args.output.write_text(json.dumps(report, indent=2) + '\n')
    return 0 if exit_code == 0 and all(s == 'PASSED' for s in results.values()) else 1


if __name__ == '__main__':
    raise SystemExit(main())
