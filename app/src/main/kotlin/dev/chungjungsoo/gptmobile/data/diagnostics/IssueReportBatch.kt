package dev.chungjungsoo.gptmobile.data.diagnostics

import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** A bounded public manifest. Original redacted incidents remain in the local batch archive. */
@Serializable
internal data class IssueReportBatch(
    val schemaVersion: Int = 1,
    val firstObservedMillis: Long,
    val lastObservedMillis: Long,
    val incidents: List<Member>
) {
    @Serializable
    data class Member(
        val reportId: String,
        val payloadSha256: String,
        val feature: String,
        val errorCode: String,
        val firstObservedMillis: Long,
        val lastObservedMillis: Long = firstObservedMillis,
        val occurrences: Int = 1,
        val correlations: Map<String, String> = emptyMap(),
        val detail: JsonObject? = null,
        val complete: Boolean = false
    )

    val occurrenceCount: Int get() = incidents.sumOf { it.occurrences }

    fun valid(owner: IssueReport): Boolean = schemaVersion == 1 &&
        owner.source == "batch" &&
        owner.context == null &&
        owner.attachment == null &&
        owner.feature == null &&
        owner.errorCode == null &&
        owner.title == null &&
        owner.description == null &&
        owner.frames.isEmpty() &&
        owner.events.isEmpty() &&
        owner.errorType == null &&
        incidents.size in 2..MAX_INCIDENTS &&
        incidents.map { it.reportId }.distinct().size == incidents.size &&
        firstObservedMillis > 0 &&
        lastObservedMillis >= firstObservedMillis &&
        incidents.all { member ->
            member.reportId.matches(REPORT_ID) &&
                member.reportId != owner.reportId &&
                member.payloadSha256.matches(HASH) &&
                member.feature in ReportFeature.entries.map { it.name.lowercase() } &&
                member.errorCode in IssueReportCodes.allowed &&
                member.occurrences in 1..100_000 &&
                member.firstObservedMillis >= firstObservedMillis &&
                member.lastObservedMillis in member.firstObservedMillis..lastObservedMillis &&
                member.correlations.all { (key, value) -> key in CORRELATION_KEYS && value.matches(HASH) } &&
                member.detail?.keys.orEmpty().all { it in DETAIL_KEYS } &&
                IssueReportContext.validDiagnosticsIn(member.detail?.get("context")) &&
                (!member.complete || sha256(reconstruct(owner, member).approvedPayload()) == member.payloadSha256)
        }

    companion object {
        const val FEATURE = "ISSUE_REPORT_BATCH_V1"
        const val MAX_INCIDENTS = 24
        private val REPORT_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        private val HASH = Regex("[0-9a-f]{64}")
        internal val COMMON_KEYS = setOf("version", "build", "commit", "android", "sdk", "device")
        internal val DETAIL_KEYS = COMMON_KEYS + setOf("errorType", "frames", "events", "context")
        internal val CORRELATION_KEYS = listOf("runIdHash", "jobIdHash", "invocationIdHash", "callIdHash", "activeJobIdHash")

        fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }

        fun reconstruct(owner: IssueReport, member: Member): IssueReport {
            val common = IssueReport.json.encodeToJsonElement(IssueReport.serializer(), owner).jsonObject.filterKeys { it in COMMON_KEYS }
            val fields = common + member.detail.orEmpty() + mapOf(
                "reportId" to JsonPrimitive(member.reportId),
                "source" to JsonPrimitive("debug"),
                "feature" to JsonPrimitive(member.feature),
                "errorCode" to JsonPrimitive(member.errorCode)
            )
            return IssueReport.json.decodeFromJsonElement(IssueReport.serializer(), JsonObject(fields))
        }

        fun snapshot(reports: List<IssueReport>, observedAtMillis: Long): IssueReportBatchSnapshot {
            require(reports.size in 1..MAX_INCIDENTS && reports.map { it.reportId }.distinct().size == reports.size)
            require(reports.all { it.source == "debug" && it.batch == null })
            reports.forEach { it.approvedPayload() }
            if (reports.size == 1) return IssueReportBatchSnapshot(reports.single(), reports)
            val first = reports.first()
            val common = IssueReport.json.encodeToJsonElement(IssueReport.serializer(), first).jsonObject.filterKeys { it in COMMON_KEYS }
            val originals = reports.map { IssueReport.json.encodeToJsonElement(IssueReport.serializer(), it).jsonObject }
            val members = reports.mapIndexed { index, report ->
                val values = report.context?.diagnostics?.values.orEmpty()
                fun number(vararg keys: String): Long? = keys.firstNotNullOfOrNull { (values[it] as? JsonPrimitive)?.longOrNull }
                val start = report.context?.occurredAtMillis?.takeIf { it > 0 } ?: observedAtMillis
                val end = start + (number("precheck_span_ms", "provider_quota_span_ms") ?: 0).coerceIn(0, 86_400_000)
                val metadata = originals[index].filter { (key, value) -> key in COMMON_KEYS && common[key] != value }
                Member(
                    reportId = report.reportId,
                    payloadSha256 = sha256(report.approvedPayload()),
                    feature = requireNotNull(report.feature),
                    errorCode = requireNotNull(report.errorCode),
                    firstObservedMillis = start,
                    lastObservedMillis = end,
                    occurrences = (number("precheck_rejection_count", "catalog_rejection_count", "provider_quota_occurrences") ?: 1).coerceIn(1, 100_000).toInt(),
                    detail = metadata.takeIf { it.isNotEmpty() }?.let(::JsonObject)
                )
            }.toMutableList()
            fun report() = first.copy(
                reportId = UUID.randomUUID().toString(), source = "batch", feature = null, errorCode = null,
                errorType = null, frames = emptyList(), events = emptyList(), context = null,
                batch = IssueReportBatch(firstObservedMillis = members.minOf { it.firstObservedMillis }, lastObservedMillis = members.maxOf { it.lastObservedMillis }, incidents = members.toList())
            )
            // Try complete evidence fairly, one incident at a time. The manifest, IDs and
            // per-incident hashes are never removed to make room for optional detail.
            val identity = report().reportId
            fun attempt(index: Int, change: (Member) -> Member) {
                val previous = members[index]
                members[index] = change(previous)
                if (IssueReport.json.encodeToString(IssueReport.serializer(), report()).encodeToByteArray().size > IssueReport.MAX_PAYLOAD_BYTES) members[index] = previous
            }
            // The app's own failures come first: ordinary outcomes of other services must not use up the space.
            val (external, own) = reports.indices.partition { IssueReportAutomaticPolicy.external(reports[it]) }
            for (group in listOf(own, external)) {
                // Reserve causal joins across the group before giving any incident a full
                // capsule. No unhashed run, invocation, call or Gateway job ID is published.
                for (key in CORRELATION_KEYS) {
                    for (index in group) {
                        val hash = ((originals[index]["context"] as? JsonObject)?.get(key) as? JsonPrimitive)?.content?.takeIf(HASH::matches) ?: continue
                        attempt(index) { it.copy(correlations = it.correlations + (key to hash)) }
                    }
                }
                // An entry with an error code alone cannot be explained later. Name the operation, the stage and
                // the reason of each own failure before one of them gets its complete evidence.
                if (group === own) {
                    for (index in group) {
                        val outline = reports[index].context?.outline() ?: continue
                        val context = IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), outline)
                        attempt(index) { it.copy(detail = JsonObject(it.detail.orEmpty() + ("context" to context))) }
                    }
                }
                for (index in group) {
                    val detail = originals[index].filter { (key, value) -> key in DETAIL_KEYS && (key !in COMMON_KEYS || common[key] != value) }
                    attempt(index) { it.copy(detail = JsonObject(detail), complete = true) }
                }
            }
            return IssueReportBatchSnapshot(report().copy(reportId = identity), reports)
        }
    }
}

/** Review and Send use this exact snapshot. New pending incidents cannot mutate it. */
@Serializable
internal data class IssueReportBatchSnapshot(val report: IssueReport, val originals: List<IssueReport>) {
    fun exportPayload(): String = IssueReport.json.encodeToString(serializer(), this)

    fun valid(): Boolean = originals.size in 1..IssueReportBatch.MAX_INCIDENTS &&
        originals.all { it.source == "debug" && it.batch == null } &&
        if (report.batch == null) {
            originals == listOf(report)
        } else {
            report.batch.valid(report) &&
                report.batch.incidents.map { it.reportId } == originals.map { it.reportId } &&
                report.batch.incidents.zip(originals).all { (member, original) -> member.payloadSha256 == IssueReportBatch.sha256(original.approvedPayload()) }
        }
}

/** A quiet window with a maximum wait; continuous errors cannot postpone review forever. */
internal class IssueReportBurstWindow {
    private var firstAt: Long? = null
    private var changedAt = 0L
    private var reports = emptyList<IssueReport>()

    fun observe(next: List<IssueReport>, nowMillis: Long) {
        if (next.isEmpty()) {
            reset()
        } else if (reports != next) {
            if (firstAt == null) firstAt = nowMillis
            changedAt = nowMillis
            reports = next.toList()
        }
    }

    fun remainingMillis(nowMillis: Long): Long? = firstAt?.let { first -> (minOf(first + MAX_WAIT_MILLIS, changedAt + QUIET_MILLIS) - nowMillis).coerceAtLeast(0) }
    fun snapshot(nowMillis: Long): IssueReportBatchSnapshot? = if (remainingMillis(nowMillis) == 0L) IssueReportBatch.snapshot(reports, nowMillis) else null
    fun reset() {
        firstAt = null
        changedAt = 0
        reports = emptyList()
    }

    companion object {
        const val QUIET_MILLIS = 2_000L
        const val MAX_WAIT_MILLIS = 15_000L
    }
}
