package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.serialization.json.Json

/** A comparison identity only; this copy is never dispatched or saved as profile settings. */
internal fun benchmarkReasoningComparisonKey(profile: PlatformV2, environment: String): String =
    benchmarkHash(listOf("benchmark-controlled-reasoning-v1", environment, Json.encodeToString(PlatformV2.serializer(), profile.copy(id = 0, uid = "", name = "", token = null, secretRef = null, reasoning = false))).joinToString("\u0000"))

/** Only the user's already-saved reasoning setting may differ in this explicit repeat. */
internal fun benchmarkReasoningRepeatProfileIssue(original: PlatformV2?, current: PlatformV2, environment: String): String? = when {
    original == null || original.uid != current.uid -> "The original profile identity is unavailable."
    current.compatibleType in setOf(ClientType.LLAMA, ClientType.LITERT_LM) -> "Use the local runtime's explicit reasoning controls and device qualification workflow."
    original.reasoning == current.reasoning -> "Save a different reasoning setting in this profile before starting a controlled reasoning trial."
    benchmarkReasoningComparisonKey(original, environment) != benchmarkReasoningComparisonKey(current, environment) -> "Another profile setting changed. A reasoning trial must keep its route, model, context, output allowance and tool configuration."
    else -> null
}
