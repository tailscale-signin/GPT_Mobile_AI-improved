package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import java.nio.file.Files
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WriterLoadReadinessTest {
    /** A model that the provider does not know cost one request in every turn of a multi-profile chat. */
    @Test fun twoMissesInARowPauseAMissingModelUntilARecheckOrAnotherModel() {
        val directory = Files.createTempDirectory("writer-missing-test").toFile()
        try {
            var now = 100_000L
            val profile = PlatformV2(name = "writer", compatibleType = ClientType.NVIDIA, model = "gone-model")
            fun missing(category: String = "NOT_FOUND", status: Int = 404) = ProviderEvent.Failed(
                "Not found",
                errorCode = "PROVIDER_INVOCATION_FAILED",
                failureDetails = buildJsonObject {
                    put("http_status", status)
                    put("provider_rejection_category", category)
                }
            )
            val memory = KnownWriterFailures(directory) { now }
            memory.observe(profile, missing())
            assertNull("One miss can be a provider mistake", memory.blocked(profile))
            memory.succeeded(profile)
            memory.observe(profile, missing())
            assertNull("A delivered answer in between starts over", memory.blocked(profile))
            memory.observe(profile, missing("MODEL_UNAVAILABLE", 400))
            assertEquals(KnownWriterFailures.MODEL_NOT_FOUND, KnownWriterFailures(directory) { now }.blocked(profile)?.code)
            memory.succeeded(profile)
            assertNotNull(memory.blocked(profile))
            assertNull(memory.blocked(profile.copy(model = "current-model")))
            memory.recheck(profile)
            assertNull(memory.blocked(profile))
            repeat(2) { memory.observe(profile, missing()) }
            now += 3_600_000L
            assertNull(memory.blocked(profile))
            // A router answers 404 as well when one request needs a feature that no provider offers.
            repeat(3) { memory.observe(profile, missing("UNAVAILABLE")) }
            repeat(3) { memory.observe(profile, missing("PERMISSION")) }
            assertNull(memory.blocked(profile))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun typedProviderCooldownIsDurableAndDoesNotInferAnUnknownRemoteOutcome() {
        val directory = Files.createTempDirectory("writer-cooldown-test").toFile()
        try {
            var now = 100000L
            val profile = PlatformV2(name = "writer", compatibleType = ClientType.OPENAI, model = "chosen-model")
            val event = ProviderEvent.Failed(
                "Provider rate limit reached",
                errorCode = "PROVIDER_RATE_LIMITED",
                failureDetails = buildJsonObject {
                    put("http_status", 429)
                    put("provider_failure_kind", "RATE_LIMIT")
                    put("retry_after_ms", 120_000L)
                }
            )
            KnownWriterFailures(directory) { now }.observe(profile, event)
            val restored = KnownWriterFailures(directory) { now }
            assertNotNull(restored.blocked(profile))
            assertNull(restored.blocked(profile.copy(model = "different-model")))
            now += 120_000L
            assertNull(restored.blocked(profile))
            restored.observe(
                profile,
                event.copy(
                    failureDetails = buildJsonObject {
                        put("http_status", 429)
                        put("provider_failure_kind", "RATE_LIMIT")
                        put("retry_after_ms", 172_800_000L)
                    }
                )
            )
            now += 86_400_000L
            assertNotNull(restored.blocked(profile))
            now += 86_400_000L
            assertNull(restored.blocked(profile))
            restored.observe(
                profile,
                event.copy(
                    failureDetails = buildJsonObject {
                        put("http_status", 429)
                        put("provider_failure_kind", "RATE_LIMIT")
                        put("requires_reconciliation", true)
                    }
                )
            )
            assertNull(restored.blocked(profile))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun streamQuotaPauseSurvivesRestartAndAllowsAChangedCredentialOrAnExplicitRecheck() {
        val directory = Files.createTempDirectory("writer-quota-test").toFile()
        try {
            val profile = PlatformV2(name = "writer", compatibleType = ClientType.OPENAI, token = "credential")
            var now = System.currentTimeMillis()
            val store = KnownWriterFailures(directory) { now }
            val receipt = buildJsonObject {
                put("http_status", 200)
                put("provider_failure_kind", "BUDGET")
                put("provider_budget_kind", "PROVIDER_QUOTA")
            }
            val event = ProviderEvent.Failed("No quota", errorCode = "BILLING_UNAVAILABLE", failureDetails = receipt)
            store.observe(profile, event)
            val restored = KnownWriterFailures(directory) { now }
            val failure = requireNotNull(restored.blocked(profile))
            assertEquals(200, failure.status)
            assertEquals("insufficient_quota", failure.code)
            assertNull(restored.blocked(profile.copy(token = "changed")))
            restored.recheck(profile)
            assertNull(store.blocked(profile))
            store.observe(profile, event.copy(errorCode = "GATEWAY_OUTCOME_UNKNOWN"))
            assertNull(store.blocked(profile))
            store.observe(profile, event)
            now += 299_999L
            assertNotNull(restored.blocked(profile))
            now++
            assertNull(restored.blocked(profile))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun billingDenialSurvivesRestartWithAccountGuidanceAndExplicitRecheck() {
        val directory = Files.createTempDirectory("writer-billing-test").toFile()
        try {
            val profile = PlatformV2(name = "Keyed provider", compatibleType = ClientType.OPENROUTER)
            KnownWriterFailures(directory).observe(profile, "HTTP 402: provider budget restriction")
            val restored = KnownWriterFailures(directory)
            val failure = requireNotNull(restored.blocked(profile))
            org.junit.Assert.assertFalse(failure.retryable)
            org.junit.Assert.assertTrue(failure.blockedMessage().contains("provider allowance"))
            org.junit.Assert.assertFalse(failure.blockedMessage().contains("Check the connection"))
            assertNull(restored.blocked(profile.copy(token = "updated")))
            restored.recheck(profile)
            assertNull(restored.blocked(profile))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun anonymousProviderDenialExpiresAcrossRestartsWithoutChangingKeyedProviderPolicy() {
        val directory = Files.createTempDirectory("free-denial-test").toFile()
        try {
            var now = 100000L
            val profile = PlatformV2(name = "Horde", compatibleType = ClientType.FREE)
            KnownWriterFailures(directory) { now }.observe(profile, "AI Horde: HTTP 403")
            val restored = KnownWriterFailures(directory) { now }
            assertNotNull(restored.blocked(profile))
            now += 59999
            assertNotNull(restored.blocked(profile))
            now++
            assertNull(restored.blocked(profile))
            assertEquals(0, directory.listFiles()!!.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun modelLoadCooldownIsScopedExpiresAndCanBeExplicitlyRechecked() {
        val directory = Files.createTempDirectory("writer-load-test").toFile()
        try {
            var now = 100000L
            val writer = PlatformV2(name = "local server", model = "model-a", compatibleType = ClientType.LLAMA)
            val store = KnownWriterFailures(directory) { now }
            store.observe(writer, "HTTP 500: model failed to load")
            assertEquals("model_load_failed", store.blocked(writer)?.code)
            assertNull(store.blocked(writer.copy(model = "model-b")))
            assertNull(store.blocked(writer.copy(token = "changed")))
            now += 30000
            assertNull(store.blocked(writer))
            store.observe(writer, "HTTP 500: model failed to load")
            store.recheck(writer)
            assertNull(store.blocked(writer))
            store.observe(writer, "HTTP 403: forbidden")
            now += 3600000
            assertNotNull(store.blocked(writer))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun genericServerErrorIsNotMisclassifiedAsModelLoadFailure() {
        val directory = Files.createTempDirectory("writer-transient-test").toFile()
        try {
            val writer = PlatformV2(name = "server", compatibleType = ClientType.LLAMA)
            val store = KnownWriterFailures(directory)
            store.observe(writer, "HTTP 500: transient upstream failure")
            assertNull(store.blocked(writer))
        } finally {
            directory.deleteRecursively()
        }
    }
}
