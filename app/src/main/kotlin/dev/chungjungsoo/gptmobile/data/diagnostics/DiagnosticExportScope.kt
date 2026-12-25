package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Snapshot of the selected conversation. Text, profile and network data are deliberately absent. */
internal data class DiagnosticExportScope(
    val chatId: Int,
    val createdAt: Long,
    val temporary: Boolean,
    val privacyEnabled: Boolean,
    val privacyLocked: Boolean
) {
    val restricted: Boolean get() = temporary || privacyEnabled || privacyLocked

    /** A restricted summary cannot even open a content collector, including future unknown schemas. */
    fun captureStages(
        contentStages: List<DiagnosticCaptureStage>,
        appBuild: Int,
        forensicConfirmed: Boolean,
        recorderSuppressed: () -> Boolean
    ): List<DiagnosticCaptureStage> {
        val metadataOnly = restricted && !forensicConfirmed
        val privacyStage = DiagnosticCaptureStage(
            "privacy_state",
            "privacy-state.jsonl",
            lowMemorySafe = true,
            refreshOnResume = true,
            content = DiagnosticStageContent.CONFIGURATION
        ) { sink ->
            sink.checkBudget()
            sink.redactedRecord(privacyReceipt(appBuild, recorderSuppressed(), forensicConfirmed), 4096, evidence = metadataOnly)
        }
        return if (metadataOnly) listOf(privacyStage) else contentStages + privacyStage
    }

    /** The only diagnostic record allowed for a restricted redacted capture. */
    fun privacyReceipt(appBuild: Int, recorderSuppressed: Boolean, forensicConfirmed: Boolean) = buildJsonObject {
        put("schema", "gptmobile.diagnostic-privacy.v1")
        put("appBuild", appBuild)
        put("isTemporary", temporary)
        put("privacyModeEnabled", privacyEnabled)
        put("privacyModeLocked", privacyLocked)
        put("recorderSuppressed", recorderSuppressed)
        put("metadataOnly", restricted && !forensicConfirmed)
        put("diagnosticContentMode", if (forensicConfirmed) "FULL_FORENSIC" else "REDACTED")
        put("forensicConsentConfirmed", forensicConfirmed)
        put("scope", "CAPTURE_STATE_ONLY")
        put("providerDispatch", "UNKNOWN")
    }

    // A locked chat records its first protected send independently of the permanent lock.
    fun sameAuthority(other: DiagnosticExportScope): Boolean =
        chatId == other.chatId &&
            createdAt == other.createdAt &&
            temporary == other.temporary &&
            privacyLocked == other.privacyLocked &&
            (privacyLocked || privacyEnabled == other.privacyEnabled)

    // Distinct checkpoint identities prevent policy changes or reused row IDs from reviving old data.
    val captureKey: String get() = "$chatId:$createdAt:$temporary:${privacyEnabled || privacyLocked}:$privacyLocked"
}

/** A local review authorizes exactly one attempt, including one specific interruption on resume. */
internal class ForensicExportConsent private constructor(
    private val owner: DiagnosticExportScope,
    private val reviewedSession: String?,
    private val issuedAt: Long
) {
    private val unused = AtomicBoolean(true)

    fun consume(scope: DiagnosticExportScope, session: String?, nowNanos: Long = System.nanoTime()) {
        check(
            unused.compareAndSet(true, false) &&
                scope.sameAuthority(owner) &&
                scope.chatId > 0 &&
                session == reviewedSession &&
                (session == null || !scope.temporary && session.isNotBlank()) &&
                nowNanos - issuedAt in 0L..60_000_000_000L
        ) { "Review the current conversation and confirm the forensic export again." }
    }

    companion object {
        fun confirmed(owner: DiagnosticExportScope, resumeSession: String? = null, nowNanos: Long = System.nanoTime()) =
            ForensicExportConsent(owner, resumeSession, nowNanos)
    }
}
