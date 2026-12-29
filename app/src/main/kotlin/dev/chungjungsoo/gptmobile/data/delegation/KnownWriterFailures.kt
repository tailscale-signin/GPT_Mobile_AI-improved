package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.CombinedRecoveryFailure
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence
import dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetKind
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** A known denial is a blocker; absence of a denial means unknown, never proven ready. */
class KnownWriterFailures(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    private fun file(profile: PlatformV2) = File(directory, researchHash("${profile.uid}|${profile.compatibleType}|${profile.apiUrl}|${profile.model}|${profile.providerConnectionUid}|${profile.secretRef}|${profile.token}|${profile.openRouterRouting}") + ".json")

    @Synchronized fun blocked(profile: PlatformV2): ProviderFailure? = current(profile)?.takeUnless { it.code == MODEL_MISSED_ONCE }

    private fun current(profile: PlatformV2): ProviderFailure? = runCatching {
        file(profile).takeIf { it.isFile }?.let { stored ->
            val failure = Json.decodeFromString<ProviderFailure>(stored.readText())
            val lifetime = when {
                failure.code == "endpoint_retired" -> Long.MAX_VALUE
                failure.code == MODEL_MISSED_ONCE -> 86_400_000L
                failure.code == MODEL_NOT_FOUND -> 3_600_000L
                failure.budget?.kind == ProviderBudgetKind.PROVIDER_QUOTA -> 300_000L
                failure.code == "model_load_failed" -> failure.retryAfterMillis ?: 30_000L
                failure.kind in setOf(ProviderFailureKind.RATE_LIMIT, ProviderFailureKind.UNAVAILABLE) -> failure.retryAfterMillis ?: 30_000L
                profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.FREE -> 60_000L
                else -> Long.MAX_VALUE
            }
            val age = now() - stored.lastModified()
            if (age < 0 || age >= lifetime) {
                stored.delete()
                null
            } else {
                failure
            }
        }
    }.getOrNull()

    @Synchronized fun recheck(profile: PlatformV2) {
        file(profile).delete()
    }

    /** A delivered answer proves that the model exists, so an earlier single miss no longer counts. */
    @Synchronized fun succeeded(profile: PlatformV2) {
        if (current(profile)?.code == MODEL_MISSED_ONCE) recheck(profile)
    }

    @Synchronized fun observe(profile: PlatformV2, event: ProviderEvent.Failed) {
        val details = event.failureDetails
        // A disconnected or still-owned remote operation must be reconciled by
        // its original job owner. It is not a negative availability observation.
        if (details?.get("requires_reconciliation") == JsonPrimitive(true)) return
        if (CombinedRecoveryFailure.isRetiredProvider(event)) {
            persist(profile, ProviderFailure(410, ProviderFailureKind.UNAVAILABLE, "endpoint_retired"))
            return
        }
        if (missingModel(details)) {
            // One miss can be a provider mistake. Two in a row mean that every further request is wasted.
            val repeated = current(profile)?.code in setOf(MODEL_MISSED_ONCE, MODEL_NOT_FOUND)
            val status = (details?.get("http_status") as? JsonPrimitive)?.intOrNull?.takeIf { it in 400..499 } ?: 404
            persist(profile, ProviderFailure(status, ProviderFailureKind.UNAVAILABLE, if (repeated) MODEL_NOT_FOUND else MODEL_MISSED_ONCE))
            return
        }
        val transientKind = when (event.errorCode) {
            "PROVIDER_RATE_LIMITED" -> ProviderFailureKind.RATE_LIMIT
            "PROVIDER_UNAVAILABLE", "COMBINED_PROVIDER_UNAVAILABLE" -> ProviderFailureKind.UNAVAILABLE
            else -> null
        }
        if (transientKind != null && details?.get("provider_failure_kind") == JsonPrimitive(transientKind.name)) {
            val status = (details["http_status"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 100..599 } ?: return
            val retryAfter = (details["retry_after_ms"] as? JsonPrimitive)?.longOrNull
                ?: (details["retry_after_millis"] as? JsonPrimitive)?.longOrNull
            // Persist only safe typed metadata. Zero means the provider permits an
            // immediate later attempt; no fabricated cooldown is imposed on it.
            if (retryAfter != null && retryAfter <= 0) return
            persist(profile, ProviderFailure(status, transientKind, retryAfterMillis = retryAfter ?: 30_000L))
            return
        }
        if (event.errorCode != "BILLING_UNAVAILABLE" || details?.get("provider_budget_kind") != JsonPrimitive(ProviderBudgetKind.PROVIDER_QUOTA.name)) {
            observe(profile, event.message)
            return
        }
        val status = (details["http_status"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 100..599 } ?: return
        if (details["requires_reconciliation"] == JsonPrimitive(true) || details["provider_failure_kind"] != JsonPrimitive(ProviderFailureKind.BUDGET.name)) return
        persist(profile, ProviderFailure(status, ProviderFailureKind.BUDGET, "insufficient_quota", budget = ProviderBudgetEvidence(ProviderBudgetKind.PROVIDER_QUOTA)))
    }

    @Synchronized fun observe(profile: PlatformV2, message: String) {
        val status = Regex("(?i)HTTP\\s+(401|402|403|500|503)\\b").find(message)?.groupValues?.get(1)?.toIntOrNull() ?: return
        val loadFailed = profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LLAMA && status in setOf(500, 503) && message.contains("failed to load", ignoreCase = true)
        if (status >= 500 && !loadFailed) return
        val failure = if (loadFailed) ProviderFailure(status, dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind.UNAVAILABLE, "model_load_failed", 30_000L) else ProviderFailure.parse(status)
        persist(profile, failure)
    }

    /** A router can also answer 404 when one request asks for too much. That says nothing about the model. */
    private fun missingModel(details: kotlinx.serialization.json.JsonObject?): Boolean {
        val category = (details?.get("provider_rejection_category") as? JsonPrimitive)?.content
        return category == "MODEL_UNAVAILABLE" || category == "NOT_FOUND" && details["http_status"] == JsonPrimitive(404)
    }

    private fun persist(profile: PlatformV2, failure: ProviderFailure) {
        if (!directory.mkdirs() && !directory.isDirectory) return
        val target = file(profile)
        val temporary = File.createTempFile("writer-", ".tmp", directory)
        try {
            temporary.writeText(Json.encodeToString(failure))
            java.nio.file.Files.move(temporary.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            target.setLastModified(now())
        } finally {
            temporary.delete()
        }
    }

    companion object {
        const val MODEL_NOT_FOUND = "model_not_found"
        private const val MODEL_MISSED_ONCE = "model_missed_once"
    }
}
