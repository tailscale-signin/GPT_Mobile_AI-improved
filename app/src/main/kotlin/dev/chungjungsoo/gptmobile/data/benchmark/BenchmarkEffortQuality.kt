package dev.chungjungsoo.gptmobile.data.benchmark

/** Reuse existing graders; presentation never rewrites the original strict or question grades. */
internal fun benchmarkEffortQuality(run: BenchmarkRun): BenchmarkEffortQuality {
    val score = unifiedProfileBenchmarkScore(run)
    val intelligence = benchmarkIntelligenceSummary(run)
    val outcomes = score?.outcomes ?: benchmarkOutcomeSummary(run)
    val independent = outcomes.independentEvidence
    val companion = benchmarkIndependentTerminalCases(run.samples).mapNotNull { it.structuredVerification }
    return BenchmarkEffortQuality(
        customScore = score?.overall,
        customScorePolicy = score?.policy,
        customScoreEvaluated = score?.evaluated,
        customScorePlanned = score?.planned,
        questionsCorrect = intelligence.correctQuestions,
        questionsGraded = intelligence.gradedQuestions,
        questionsPlanned = intelligence.plannedQuestions,
        uniqueQuestionForms = intelligence.uniqueQuestions,
        uniqueQuestionFamilies = intelligence.uniqueQuestionFamilies,
        originalWorkflowDelivered = independent?.verifiedWorkflowAnswerDelivered,
        originalWorkflowObserved = independent?.verifiedWorkflowAnswerObserved,
        workflowPlanned = run.caseManifest?.count { !it.warmup && it.category == "tools" },
        workflowCompleted = outcomes.workflowCompleted,
        workflowObserved = outcomes.workflowObserved,
        recoveredWorkflows = outcomes.recoveredWorkflowCompleted,
        recoveryObserved = outcomes.recoveredWorkflowObserved,
        assistedDeliveries = outcomes.assistedDelivered,
        companionPolicies = companion.map { it.policy }.distinct().sorted(),
        companionObservedCases = companion.size,
        companionGradedProjections = companion.count { it.projectedPassed != null },
        companionPassedProjections = companion.count { it.projectedPassed == true },
        companionCorrectedFields = companion.sumOf { it.correctedFields },
        companionProviderRequests = companion.sumOf { it.providerRequests }
    )
}
