package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Captured immutable references; raw payload records are supplied separately and streamed. */
internal data class BenchmarkExportSource(
    val runs: List<BenchmarkRun>,
    val batches: List<BenchmarkBatch>,
    val scoreSnapshot: BenchmarkScoreSnapshot?,
    val enrollment: Map<String, String>?,
    val rawScoreTable: JsonElement?,
    val storageSchemaVersion: JsonElement = JsonPrimitive(3),
    val exportedAt: Long = System.currentTimeMillis(),
    /** Cold exports retain only comparison projections in runs; grading always reloads a full run. */
    val readCompleteRuns: (() -> Sequence<BenchmarkRun>)? = null
) {
    fun completeRuns(): Sequence<BenchmarkRun> = readCompleteRuns?.invoke() ?: runs.asSequence()
}

internal val benchmarkExportJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}

internal val benchmarkExportMetadata = setOf("format", "schemaVersion", "storageSchemaVersion", "detail", "exportedAt", "snapshotState", "measurementPolicy", "measurementPolicies", "scoringPolicy", "units", "perRunMetrics", "matchedExecutionModes", "perRunScores", "scoringNotes", "scoreSelection", "policyDomains", "coverage", "nativeSegmentMeasurements", "runtimeEvidenceScope", "performanceComparisonMatrix", "intelligenceFixtureScope", "auditModelQualificationEvidence", "engineeringComparisons", "effortComparisons", "engineeringExperimentEffort", "contextComparisons", "unifiedProfileScores", "normalization")

/** Compatibility helper for retained JSON callers; app exports use the streaming store API. */
internal fun benchmarkExport(raw: String, detailed: Boolean): String {
    val json = benchmarkExportJson
    val backup = benchmarkDeduplicateBackupRecords(restoreBenchmarkNormalizedExport(json.parseToJsonElement(raw).jsonObject))
    val runs = backup["runs"]?.jsonArray.orEmpty().map { json.decodeFromJsonElement(BenchmarkRun.serializer(), it) }
    val batches = backup["batches"]?.jsonArray.orEmpty().map { json.decodeFromJsonElement(BenchmarkBatch.serializer(), it) }
    val snapshot = backup["scoreTable"]?.let { runCatching { json.decodeFromJsonElement(BenchmarkScoreSnapshot.serializer(), it) }.getOrNull() }
    val enrollment = (backup["enrollment"] as? JsonObject)?.mapValues { (_, value) -> (value as JsonPrimitive).content }
    val source = BenchmarkExportSource(runs, batches, snapshot, enrollment, backup["scoreTable"], backup["storageSchemaVersion"] ?: backup["schemaVersion"] ?: JsonPrimitive(1))
    val fields = linkedMapOf<String, JsonElement>()
    val output = object : BenchmarkExportOutput {
        override fun put(name: String, value: JsonElement) {
            fields[name] = value
        }
        override fun put(name: String, records: BenchmarkExportRecords) {
            val values = mutableListOf<JsonElement>()
            records.writeTo(values::add)
            fields[name] = JsonArray(values)
        }
    }
    writeBenchmarkExport(output, source, detailed) { sink ->
        backup.forEach { (key, value) ->
            if (key !in benchmarkExportMetadata && (detailed || key !in setOf("scoreHistory", "batchEvents"))) {
                sink.put(
                    key,
                    when (key) {
                        "runs" -> preserveBenchmarkExportUnknown(value, json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(BenchmarkRun.serializer()), runs))
                        "batches" -> preserveBenchmarkExportUnknown(value, json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(BenchmarkBatch.serializer()), batches))
                        "attempts" -> if (value is JsonArray) JsonArray(value.map(::normalizeBenchmarkExportAttempt)) else value
                        else -> value
                    }
                )
            }
        }
    }
    return json.encodeToString(JsonElement.serializer(), redactBenchmarkExport(JsonObject(fields)))
}

internal fun preserveBenchmarkExportUnknown(original: JsonElement?, normalized: JsonElement): JsonElement = when {
    original is JsonObject && normalized is JsonObject -> JsonObject(original + normalized.mapValues { (key, value) -> preserveBenchmarkExportUnknown(original[key], value) })
    original is JsonArray && normalized is JsonArray && original.size == normalized.size -> JsonArray(normalized.mapIndexed { index, value -> preserveBenchmarkExportUnknown(original[index], value) })
    else -> normalized
}

/** Apply current default-safe sample fields to both owners before exact-body deduplication. */
internal fun normalizeBenchmarkExportAttempt(element: JsonElement): JsonElement {
    val attempt = element as? JsonObject ?: return element
    val sample = attempt["sample"] as? JsonObject ?: return element
    val decoded = benchmarkExportJson.decodeFromJsonElement(BenchmarkSample.serializer(), sample)
    return JsonObject(attempt + ("sample" to preserveBenchmarkExportUnknown(sample, benchmarkExportJson.encodeToJsonElement(BenchmarkSample.serializer(), decoded))))
}

/** Friendly Gateway names can contain the same address that endpoint fields omit. */
internal fun benchmarkPublicProfileLabel(label: String): String {
    val urls = Regex("(?i)\\bhttps?://[^\\s]+")
    val ipv4 = Regex("(?<![\\p{L}\\p{N}])(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?(?![\\p{L}\\p{N}])")
    val ipv6 = Regex("(?i)(?<![\\p{L}\\p{N}])\\[?(?:[0-9a-f]{0,4}:){2,}[0-9a-f:.%_-]*\\]?(?::\\d{1,5})?")
    val hosts = Regex("(?i)\\b(?:localhost|(?:[a-z0-9-]+\\.)+(?:local|lan|home|internal)|[a-z0-9][a-z0-9.-]*:\\d{2,5})(?::\\d{1,5})?\\b")
    return DiagnosticRedactor.redact(label).replace(urls, "[address]").replace(ipv4, "[address]").replace(ipv6, "[address]").replace(hosts, "[address]")
}

internal fun redactBenchmarkExport(value: JsonElement, includePrivateProfileDetails: Boolean = false): JsonElement = when (value) {
    is JsonObject -> buildJsonObject {
        for ((key, item) in value) {
            val normalized = key.lowercase().replace("_", "")
            when {
                normalized == "pricingsnapshot" && item is JsonObject -> put(key, redactBenchmarkExport(redactBenchmarkPricingSnapshot(item, includePrivateProfileDetails), includePrivateProfileDetails))
                normalized in setOf("token", "secretref", "apikey", "authorization", "cookie", "password", "budgetmessage", "reasoningbudgetmessage") -> put(key, JsonNull)
                !includePrivateProfileDetails &&
                    item is JsonPrimitive &&
                    item.isString &&
                    (normalized.endsWith("profilename") || normalized == "name" && "compatibleType" in value) -> put(key, benchmarkPublicProfileLabel(item.content))
                !includePrivateProfileDetails && normalized == "blockerlabels" && item is JsonArray -> put(
                    key,
                    JsonArray(
                        item.map { label ->
                            val text = (label as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                            JsonPrimitive(
                                text.takeIf {
                                    it in setOf("Earlier queued measurement", "Earlier queued inference") ||
                                        it.matches(Regex("(?i)(?:measurement|inference|interactive|background|benchmark)[ :][a-f0-9]{8,64}"))
                                } ?: "[redacted blocker]"
                            )
                        }
                    )
                )
                normalized == "systemprompt" && item is JsonPrimitive && item.isString -> {
                    put("systemPromptDigest", benchmarkHash(item.content))
                    if (includePrivateProfileDetails) put(key, DiagnosticRedactor.redact(item.content))
                }
                normalized == "systempromptdigest" && value["systemPrompt"]?.let { it is JsonPrimitive && it.isString } == true -> Unit
                normalized in setOf("apiurl", "batchapiurl", "endpoint", "baseurl", "configuredendpoint") && item is JsonPrimitive && item.isString -> {
                    if (includePrivateProfileDetails) {
                        put(
                            key,
                            runCatching {
                                java.net.URI(item.content).let { uri ->
                                    java.net.URI(uri.scheme, null, requireNotNull(uri.host), uri.port, uri.path, null, null).toString()
                                }
                            }.getOrDefault("[redacted endpoint]")
                        )
                    } else {
                        put(key, JsonNull)
                        val route = (value["compatibleType"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        put("routeLabel", route?.takeIf { candidate -> dev.chungjungsoo.gptmobile.data.model.ClientType.entries.any { it.name == candidate } } ?: "Configured endpoint")
                    }
                }
                else -> put(key, redactBenchmarkExport(item, includePrivateProfileDetails))
            }
        }
    }
    is JsonArray -> JsonArray(value.map { redactBenchmarkExport(it, includePrivateProfileDetails) })
    is JsonPrimitive -> if (value.isString) JsonPrimitive(DiagnosticRedactor.redact(value.content)) else value
    else -> value
}

/** Each deferred array emits one item at a time, including per-run diagnostics. */
internal fun writeBenchmarkExport(output: BenchmarkExportOutput, source: BenchmarkExportSource, detailed: Boolean, writeStoredFields: (BenchmarkExportOutput) -> Unit) {
    val json = benchmarkExportJson
    val runs = source.runs
    val batches = source.batches
    val scoreSnapshot = source.scoreSnapshot
    val enrollment = source.enrollment
    val activeRows = ((source.rawScoreTable as? JsonObject)?.get("rows") as? JsonArray).orEmpty()
    val normalized = BenchmarkNormalizedExportOutput(output)
    with(normalized) {
        put("format", "gptmobile.benchmarks.v3")
        put("schemaVersion", 3)
        put("storageSchemaVersion", source.storageSchemaVersion)
        put("detail", if (detailed) "diagnostic" else "complete")
        put("exportedAt", source.exportedAt)
        put("snapshotState", if (runs.any { !it.finished } || batches.any { it.state in setOf(BenchmarkBatchState.QUEUED, BenchmarkBatchState.RUNNING) }) "IN_PROGRESS_AT_EXPORT" else "COMPLETE")
        val measurements = runs.map { it.measurementPolicy ?: "benchmark-measurement-v${it.measurementVersion}" }.distinct()
        put("measurementPolicy", measurements.singleOrNull()?.let(::JsonPrimitive) ?: JsonNull)
        put("measurementPolicies", JsonArray(measurements.map(::JsonPrimitive)))
        put("scoringPolicy", scoreSnapshot?.policy?.let(::JsonPrimitive) ?: JsonNull)
        put(
            "runtimeEvidenceScope",
            buildJsonObject {
                put("runtimeDecisions", "Unjoined runtime-wide planning history; inclusion here does not attribute a decision to a benchmark request.")
                put("runtimeTrials", "Retained runtime qualification and calibration history; only an exact receipt identity joins it to a case.")
                put("runtimeExecutions", "Per-sample receipts are joined by physical request, runtime request, worker and native operation; load and generation configuration remain separate.")
                put("preparation", "Run-level configuration, admission and readiness evidence. A stopped preparation is one incident; dependent dispositions are unstarted cases, not independent provider failures.")
                put("scoreSelection", "Inclusion fields retain evidence membership. Numerical score eligibility and verified ranking are separate; incomplete or stopped runs cannot acquire a zero quality score from unstarted cases.")
            }
        )
        put("scoreSelection", benchmarkExportRecords(source.completeRuns().flatMap { benchmarkRunSelection(listOf(it), scoreSnapshot, enrollment).asSequence() }.map { json.encodeToJsonElement(BenchmarkRunSelection.serializer(), it) }))
        put(
            "unifiedProfileScores",
            benchmarkExportRecords(source.completeRuns().filter { it.mode == BenchmarkMode.STANDARD }.mapNotNull(::unifiedProfileBenchmarkScore).map { json.encodeToJsonElement(UnifiedProfileBenchmarkScore.serializer(), it) })
        )
        put(
            "policyDomains",
            benchmarkExportRecords(
                source.completeRuns().map { run ->
                    buildJsonObject {
                        put("runId", run.id)
                        put("fixtureVersion", run.suiteVersion)
                        put("executionPolicy", run.executionPolicy?.name?.let(::JsonPrimitive) ?: JsonNull)
                        put("deadlinePolicy", run.deadlinePolicy?.let(::JsonPrimitive) ?: JsonNull)
                        put("fixtureRotationSeed", run.fixtureRotationSeed?.let(::JsonPrimitive) ?: JsonNull)
                        put("fixtureSetVersion", run.fixtureSetVersion?.let(::JsonPrimitive) ?: JsonNull)
                        put("measurementCompatibility", run.measurementVersion)
                        put("runScoringCompatibility", run.scoringVersion)
                        put("aggregatePolicy", run.aggregatePolicy?.let(::JsonPrimitive) ?: JsonNull)
                        put("validatorVersions", JsonArray(run.samples.filter { it.validation != null }.map { it.validation?.validatorVersion ?: it.validatorVersion }.distinct().map(::JsonPrimitive)))
                        put("plannedValidatorVersions", JsonArray(run.caseManifest.orEmpty().map { it.validatorVersion }.distinct().map(::JsonPrimitive)))
                        put("validatorVersionScope", "validatorVersions records retained validation receipts; plannedValidatorVersions describes fixtures, including unstarted cases. Legacy placeholders do not prove a validator ran.")
                        put("derivedMetricPolicies", JsonArray(benchmarkMetricResults(listOf(run)).map { it.policyVersion }.distinct().map(::JsonPrimitive)))
                        put("cohort", DynamicScoreEngine.cohort(run))
                        put("comparisonBinding", json.encodeToJsonElement(BenchmarkComparisonBinding.serializer(), benchmarkComparisonBinding(run)))
                        put("timingContextExclusion", benchmarkTimingExecutionExclusion(run)?.let(::JsonPrimitive) ?: JsonNull)
                    }
                }
            )
        )
        put(
            "coverage",
            benchmarkExportRecords(
                source.completeRuns().map { run ->
                    buildJsonObject {
                        put("runId", run.id)
                        put("counts", json.encodeToJsonElement(BenchmarkCoverage.serializer(), benchmarkCoverage(run)))
                    }
                }
            )
        )
        put(
            "units",
            buildJsonObject {
                put("referenceSpeed", "reference text units/s; never native model tokens")
                put("providerTokens", "reported only when explicitly supplied; otherwise unknown or estimated")
                put("clientPssKb", "Android client process PSS; excludes remote server memory")
                put("physicalRequestIds", "Admitted generation attempt IDs; admission does not prove network bytes were sent. Empty means unavailable.")
                put("dispatchEvidence", "requestDispatched records the fixture dispatch boundary; physicalRequestIds alone are admission identities. A provider HTTP status proves an observed response. Preparation may perform separate readiness requests; missing fixture dispatch does not prove no network contact.")
                put("attemptTimes", "observedStartedAt and observedDeadlineAt belong to observed execution/admission records. Legacy startedAt/deadlineAt on synthesized dispositions are compatibility fields, not evidence of a case start or active deadline.")
                put("plannedTaskSuccess", "Plan completion progress uses the planned non-warmup manifest. Its percentage is unavailable for incomplete or stopped runs; numerator and denominator remain progress counts, not model accuracy.")
                put("preparationElapsedMs", "Preparation elapsedMs is a measured monotonic interval. After process loss, lastObservedElapsedMs and queueWaitMs retain the last observation only; a missing final elapsedMs or endedAt is unknown, not zero.")
                put("phaseElapsedMs", "Sequential client-observed intervals from the attempt monotonic clock, including Android deep sleep. Native segment timing is separate.")
                put("tokenConfidence", "final_reported is measured final provider/runtime usage; partial_observation, estimated, mixed and unknown are not final measured counts.")
                put("nativeIdentity", "Worker/session and lease identities join the attempt. Null actual engine/driver/offload fields are unknown; configured settings are not actual execution evidence.")
                put("runtimeCleanup", "Independent positive evidence of native/conversation closure or confirmed worker exit. Termination intent and answer completion do not prove safe handoff.")
                put("resourceScope", "Execution observations and before/after cleanup are distinct; stored peaks are derived from the same retained observations. PSS, allocation bytes and GPU estimates must not be summed as disjoint memory.")
                put("setupReuse", "Quick retest reuses only recent compatible setup observations after fresh canaries. Scored outputs are never cached. Remote serving revisions remain unknown. Quick results require Full qualification for comparison; imports cannot authorize reuse.")
                put("taskEfficiency", "Legacy task-only fields retain their population. Separate setup and allIn fields include readiness, warmups, failures, retries and cleanup. Shared fixture setup is counted once in engineeringExperimentEffort. Efficiency never substitutes for verified task completion.")
                put("apiCostEstimate", "Eligible stored account/provider token rates frozen for the exact configured route at run start, using final reported usage. Missing route-bound prices, unconfirmed conditional rates, retry usage or participant attribution leave the whole cost unknown. Price sources retain their kind and digest; private source notes are omitted from standard exports. Estimates exclude discounts, cache pricing, tools, subscriptions, hardware and energy; they are not provider invoices.")
                put("providerReportedCharges", "Separate exact decimal USD values from source-bound OpenRouter usage.cost receipts. Complete totals require final receipts for every distinct physical request and generation, including setup, private work and repair. Missing or conflicting receipts retain an observed subtotal only. Upstream component costs are never added twice. A same-scope difference from the token-price estimate is descriptive; provider invoice evidence is not observed.")
                put("nativeSegmentMeasurements", "Canonical nullable view of legacy timing aliases; original fields remain unchanged in runs for round-trip compatibility. Native rates are per measured segment and model tokenizer dependent.")
            }
        )
        writeStoredFields(this)
        put(
            "auditModelQualificationEvidence",
            benchmarkExportRecords {
                val boundItems = batches.flatMap { batch -> batch.items.filter { it.auditModelBinding != null }.map { it.runId to (batch to it) } }.toMap()
                source.completeRuns().forEach { run ->
                    boundItems[run.id]?.let { (batch, item) ->
                        val audit = batches.singleOrNull { it.id == item.auditModelBinding?.auditRunId }?.audit
                        benchmarkAuditQualificationEvidence(run, batch, item, audit)?.let(::add)
                    }
                }
            }
        )
        put(
            "nativeSegmentMeasurements",
            benchmarkExportRecords {
                source.completeRuns().forEach { run ->
                    run.samples.forEach { sample ->
                        sample.localSegments.forEach { segment ->
                            add(
                                buildJsonObject {
                                    put("runId", run.id)
                                    put("attemptId", sample.attemptId)
                                    put("segmentId", segment.segmentId)
                                    put("scope", "physical_generation_segment")
                                    put(
                                        "legacyTimingMeasurements",
                                        buildJsonObject {
                                            put("timeToFirstTokenMs", segment.timeToFirstTokenMs.takeIf { it > 0 }?.let(::JsonPrimitive) ?: JsonNull)
                                            put("totalChunks", segment.totalChunks.takeIf { it > 0 }?.let(::JsonPrimitive) ?: JsonNull)
                                            put("tokensPerSecond", segment.tokensPerSecond.takeIf { it.isFinite() && it > 0 }?.let(::JsonPrimitive) ?: JsonNull)
                                            put("status", "Legacy zero defaults are unmeasured or unknown; positive values are legacy reported observations, not native acknowledgement.")
                                        }
                                    )
                                    put("firstVisibleAnswerMs", segment.firstVisibleAnswerMs?.let(::JsonPrimitive) ?: JsonNull)
                                    put("decodeDurationMs", segment.decodeDurationMs?.let(::JsonPrimitive) ?: JsonNull)
                                    put("native", segment.native?.let { json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.localruntime.NativeInferenceMetrics.serializer(), it) } ?: JsonNull)
                                }
                            )
                        }
                    }
                }
            }
        )
        put("performanceComparisonMatrix", benchmarkExportRecords(benchmarkComparisonMatrix(runs).asSequence().map { json.encodeToJsonElement(BenchmarkComparisonRow.serializer(), it) }))
        put("intelligenceFixtureScope", BenchmarkIntelligenceFixtures.LIMITATION)
        put("engineeringComparisons", benchmarkExportRecords(benchmarkEngineeringComparisons(runs).asSequence().map { json.encodeToJsonElement(BenchmarkEngineeringComparison.serializer(), it) }))
        put("contextComparisons", benchmarkExportRecords(benchmarkContextComparisons(runs).asSequence().map { json.encodeToJsonElement(BenchmarkContextComparison.serializer(), it) }))
        put("engineeringExperimentEffort", benchmarkExportRecords(batches.asSequence().mapNotNull { benchmarkEngineeringExperimentEffort(it, runs) }.map { json.encodeToJsonElement(BenchmarkEngineeringExperimentEffort.serializer(), it) }))
        val effortTrials = mutableListOf<BenchmarkEffortRunProjection>()
        val matchedRuns = mutableListOf<BenchmarkModeTrial>()
        val reasoningTrials = mutableListOf<BenchmarkModeTrial>()
        put(
            "perRunMetrics",
            benchmarkExportRecords {
                source.completeRuns().forEach { run ->
                    add(
                        buildJsonObject {
                            put("runId", run.id)
                            put("resultId", benchmarkResultId(run))
                            put("state", if (!run.finished) "IN_PROGRESS_AT_EXPORT" else run.state)
                            put("metrics", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(BenchmarkMetricResult.serializer()), benchmarkMetricResults(listOf(run))))
                            val outcomes = benchmarkOutcomeSummary(run)
                            put("outcomes", json.encodeToJsonElement(BenchmarkOutcomeSummary.serializer(), outcomes))
                            val acceptance = benchmarkAcceptanceTargets(run, outcomes)
                            acceptance?.let { put("acceptanceTargets", it) }
                            val effort = benchmarkTaskEfficiency(run)
                            benchmarkEffortRunProjection(run, effort)?.let(effortTrials::add)
                            if (acceptance?.get("evidenceBound") == JsonPrimitive(true)) {
                                benchmarkModeTrial(run, effort)?.let(matchedRuns::add)
                                benchmarkReasoningTrial(run, effort)?.let(reasoningTrials::add)
                            }
                            put("bookkeeping", run.bookkeeping?.let { json.encodeToJsonElement(BenchmarkBookkeepingSummary.serializer(), it) } ?: JsonNull)
                            put("intelligence", json.encodeToJsonElement(BenchmarkIntelligenceSummary.serializer(), benchmarkIntelligenceSummary(run)))
                            put("diagnosticScenarios", json.encodeToJsonElement(BenchmarkDiagnosticScenarioSummary.serializer(), benchmarkDiagnosticScenarioSummary(run)))
                            put("taskEfficiency", json.encodeToJsonElement(BenchmarkTaskEfficiency.serializer(), effort))
                            put("performance", json.encodeToJsonElement(BenchmarkPerformanceSummary.serializer(), benchmarkPerformanceSummary(run, runs)))
                            put("cleanupMemoryTrend", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(BenchmarkCleanupMemoryTrend.serializer()), benchmarkCleanupMemoryTrend(run)))
                            put("portableScoreboardIneligibility", benchmarkScoreboardIneligibility(run)?.let(::JsonPrimitive) ?: JsonNull)
                            put(
                                "executionEvidence",
                                buildJsonArray {
                                    run.samples.forEach { sample ->
                                        add(
                                            buildJsonObject {
                                                put("testId", sample.testId)
                                                put("attemptId", sample.attemptId)
                                                put("evidence", json.encodeToJsonElement(BenchmarkAcceleratorEvidence.serializer(), benchmarkAcceleratorEvidence(run, sample)))
                                                put("elapsedAccounting", json.encodeToJsonElement(BenchmarkElapsedAccounting.serializer(), benchmarkElapsedAccounting(sample)))
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    )
                }
            }
        )
        put("effortComparisons", benchmarkExportRecords(benchmarkEffortComparisonsFromProjections(effortTrials).asSequence().map { json.encodeToJsonElement(BenchmarkEffortComparison.serializer(), it) }))
        put("matchedExecutionModes", benchmarkMatchedModes(matchedRuns))
        put("matchedReasoningSettings", benchmarkMatchedModes(reasoningTrials))
        put("normalization", normalized.descriptor())
        if (detailed) {
            put("scoringNotes", "Scores use eligible comparable runs; missing dimensions remain unknown. Token estimates and native measurements are distinct. Raw per-trial evidence is retained in runs.")
            put(
                "perRunScores",
                benchmarkExportRecords {
                    source.completeRuns().forEach { run ->
                        val standard = benchmarkRating(listOf(run), run.local)
                        val rating = if (run.mode == BenchmarkMode.DELEGATION) {
                            val delegated = delegationBenchmarkRating(listOf(run))
                            standard.copy(score = delegated.score, dimensions = delegated.dimensions, measuredWeight = delegated.dimensions.filter { it.score != null }.sumOf { it.weight })
                        } else {
                            standard
                        }
                        add(
                            buildJsonObject {
                                put("runId", run.id)
                                put(
                                    "activeScoreRows",
                                    JsonArray(
                                        activeRows.filter { row ->
                                            (row.jsonObject["sourceRunIds"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.content == run.id }
                                        }
                                    )
                                )
                                put(
                                    "timingExclusions",
                                    buildJsonArray {
                                        run.samples.forEach { sample ->
                                            sample.timingExclusionReason?.let { reason ->
                                                add(
                                                    buildJsonObject {
                                                        put("testId", sample.testId)
                                                        put("reason", reason)
                                                        put("requestCompleted", sample.completed)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                )
                                put(
                                    "reasoningReevaluation",
                                    buildJsonArray {
                                        run.samples.forEach { sample ->
                                            IntelligenceBenchmark.gradeRetained(sample, sample.intelligenceFixtureVersion ?: if (run.suiteVersion >= 7) 3 else 2)?.let { grade ->
                                                add(
                                                    buildJsonObject {
                                                        put("testId", sample.testId)
                                                        put("fixtureVersion", grade.fixtureVersion)
                                                        put("rawJsonCompliant", grade.formatCompliant)
                                                        put("parseable", grade.parseable)
                                                        put("correct", if (grade.parseable) JsonPrimitive(grade.answers.values.count { it }) else JsonNull)
                                                        put("total", grade.answers.size)
                                                        put("answers", buildJsonObject { grade.answers.forEach { (key, value) -> put(key, if (grade.parseable) JsonPrimitive(value) else JsonNull) } })
                                                        grade.correction?.let { put("correction", it) }
                                                        put("scope", "Historical fixture compatibility re-evaluation of complete retained text; unparseable semantics are ungraded. Current semantic summaries are in perRunMetrics; original grades/raw evidence unchanged.")
                                                    }
                                                )
                                            }
                                        }
                                    }
                                )
                                put("completedWithoutInterruption", run.finished && !run.canceled && run.stoppedReason == null)
                                put("scope", "Isolated-run diagnostic; active eligible aggregate scores are in scoreTable")
                                put("scoringPolicy", "isolated-legacy-rating-diagnostic-v1")
                                put("baselineProvenance", "No cohort anchors supplied for this isolated diagnostic. Active aggregate rows carry compatible baseline evidence.")
                                put("grade", if (run.mode == BenchmarkMode.DELEGATION) rating.grade else "Observed metrics only")
                                put("ratingUnavailableReason", if (run.mode == BenchmarkMode.DELEGATION) "" else "Isolated run has no compatible speed and latency anchors; see activeScoreRows.")
                                put("score", if (run.mode == BenchmarkMode.DELEGATION) rating.score?.let(::JsonPrimitive) ?: JsonNull else JsonNull)
                                put("measuredWeight", rating.measuredWeight)
                                put(
                                    "dimensions",
                                    buildJsonArray {
                                        rating.dimensions.forEach { dimension ->
                                            add(
                                                buildJsonObject {
                                                    put("name", dimension.label)
                                                    put("score", dimension.score?.let(::JsonPrimitive) ?: JsonNull)
                                                    put("weight", dimension.weight)
                                                    put("detail", dimension.detail)
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        )
                    }
                }
            )
        }
    }
}
