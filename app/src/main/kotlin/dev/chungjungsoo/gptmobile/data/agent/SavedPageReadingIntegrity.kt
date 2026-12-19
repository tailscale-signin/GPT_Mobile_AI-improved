package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Derived notes can fail independently of the retained, authorized raw tool result. */
internal enum class SavedPageReadingIntegrityReason(val description: String) {
    UNSUPPORTED_SCHEMA("Saved reading context has an unsupported schema"),
    CONTEXT_CAPACITY_EXCEEDED("Saved reading context exceeds capacity"),
    MISSING_READS("Saved reading context has no reads"),
    INVALID_READ_COUNT("Saved reading context has an invalid number of reads"),
    INVALID_READ_ROW("Saved reading context has an invalid row"),
    MISSING_NOTES("Saved reading context has no string notes"),
    EMPTY_NOTES("Saved reading notes are empty"),
    NOTE_CAPACITY_EXCEEDED("Saved reading notes exceed capacity"),
    INVALID_RECOVERY("Saved reading recovery has no valid producer or reader outcome"),
    RECOVERY_CAPACITY_EXCEEDED("Saved reading recovery exceeds the original note allowance"),
    MISSING_SOURCE_IDENTITIES("Saved reading context has no source identities"),
    EMPTY_SOURCE_IDENTITIES("Saved reading context has empty source identities"),
    INVALID_SOURCE_IDENTITY("Saved reading context has an invalid source identity"),
    DUPLICATE_SOURCE_ID("Saved reading context repeats a source identity"),
    SOURCE_CAPACITY_EXCEEDED("Saved reading source identities exceed capacity"),
    MISSING_CALL_FINGERPRINT("Saved reading source has no authorized call fingerprint"),
    CALL_FINGERPRINT_CHANGED("Saved reading source no longer matches its authorized call"),
    MISSING_DELIVERY_DIGEST("Saved reading source has no retained delivery digest"),
    INVALID_DELIVERY_DIGEST("Saved reading source delivery digest is invalid"),
    BODY_DIGEST_CHANGED("Saved reading source no longer matches its delivered body")
}

internal class SavedPageReadingIntegrityFailure(
    val reason: SavedPageReadingIntegrityReason,
    val sourceId: String? = null,
    val rowIndex: Int? = null
) : IllegalArgumentException("SAVED_READING_${reason.name}: ${reason.description}.")

/** This result grants neither a new read nor delivery proof; the caller must restore the original raw result. */
internal data class SavedPageReadingRecovery(
    val authorizedSourceIds: Set<String>,
    val failures: List<SavedPageReadingIntegrityFailure>
) {
    val notesAccepted: Boolean get() = false
}

/** Safe recovery metadata. The discarded note text stays only in the private checkpoint. */
@Serializable
data class SavedPageReadingRecoveryNotice(
    val reasons: List<String>,
    val authorizedSourceIds: Set<String>,
    val readingDigest: String? = null
) {
    internal fun matches(reading: JsonObject?): Boolean = reading != null && readingDigest != null && readingDigest == boundedReadingDigest(reading)
}

internal fun boundedReadingDigest(reading: JsonObject): String? =
    if (ReplayJsonBytes.countUpTo(reading, 64 * 1024) <= 64 * 1024) ReplayUtf8.observe(reading.toString()).sha256 else null
