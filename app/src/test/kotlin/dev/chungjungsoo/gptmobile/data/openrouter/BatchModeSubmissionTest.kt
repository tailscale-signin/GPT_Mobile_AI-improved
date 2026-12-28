package dev.chungjungsoo.gptmobile.data.openrouter

import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34, 36])
class BatchModeSubmissionTest {
    private val offer = OpenRouterModelItem(
        "example/text:batch",
        pricing = OpenRouterPricing("0.000001", "0.000002"),
        architecture = Json.parseToJsonElement("""{"input_modalities":["text"],"output_modalities":["text"]}""").jsonObject
    )
    private val settings = OpenRouterSettings("", batchSize = 2, revision = 7)
    private val review = BatchModeReview("account", settings.revision, batchModeModels(listOf(offer)).single(), execution = BatchExecution.DISCOUNTED)
    private var calls = 0

    private fun submit(
        live: OpenRouterSettings = settings,
        account: String? = "account",
        catalog: List<OpenRouterModelItem> = listOf(offer),
        enabled: Boolean = true,
        limited: Boolean = false,
        receipt: BatchMeta = BatchMeta("job", "validating")
    ) = runBlocking {
        submitReviewedBatch(review, "first\nsecond", live, account, catalog, enabled, limited) { model, rows ->
            calls++
            assertEquals("example/text", model)
            assertEquals(listOf("row-1", "row-2"), rows.map { it.customId })
            assertEquals("second", rows.last().body.getJSONArray("messages").getJSONObject(0).getString("content"))
            receipt
        }
    }

    @Test fun explicitSubmitSendsOneNativeJobWithBaseSlug() {
        assertEquals("job", submit().id)
        assertEquals(1, calls)
    }

    @Test fun publishedPriceIsValidatedAgainAndOnlyTheBaseSlugIsSubmitted() {
        val account = listOf(offer.copy(id = "example/text", pricing = OpenRouterPricing("0.01", "0.03")))
        val extra = supplementalBatchOffers(account, listOf(offer))
        val state = dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState(catalog = account, batchOffers = extra)
        assertTrue(batchModeModels(state.catalog).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { submit(catalog = state.copy(batchOffers = null).discountedCatalog) }
        assertEquals(0, calls)
        assertEquals("job", submit(catalog = state.discountedCatalog).id)
        assertEquals(1, calls)
    }

    @Test fun clearedLimitsSubmitButEveryExplicitZeroStopsBeforeTransport() {
        val zero = JsonPrimitive(0)
        val caps = listOf(
            OpenRouterMaxPrice(prompt = zero) to "Maximum input price",
            OpenRouterMaxPrice(completion = zero) to "Maximum output price",
            OpenRouterMaxPrice(image = zero) to "Maximum image price",
            OpenRouterMaxPrice(request = zero) to "Maximum request price"
        )
        caps.forEach { (cap, label) ->
            val routing = OpenRouterProviderRouting(maxPrice = cap)
            val live = settings.copy(routing = routing)
            val reason = requireNotNull(batchModeBlockReason(live))
            check(label in reason)
            assertEquals(reason, assertThrows(IllegalArgumentException::class.java) { submit(live) }.message)
            assertEquals(reason, assertThrows(IllegalArgumentException::class.java) { OpenRouterPolicy.batch(routing, false) }.message)
        }
        assertEquals(0, calls)
        assertEquals("job", submit(settings.copy(routing = OpenRouterProviderRouting(maxPrice = OpenRouterMaxPrice()))).id)
        assertEquals(1, calls)
    }

    @Test fun staleRestrictedOrDisabledSubmissionsDoNotReachTransport() {
        assertThrows(IllegalArgumentException::class.java) { submit(account = "other") }
        assertThrows(IllegalArgumentException::class.java) { submit(account = null) }
        assertThrows(IllegalArgumentException::class.java) { submit(live = settings.copy(revision = 8)) }
        assertThrows(IllegalArgumentException::class.java) { submit(live = settings.copy(noRemoteResponseStorage = true)) }
        assertThrows(IllegalArgumentException::class.java) { submit(live = settings.copy(batchSize = 1)) }
        assertThrows(IllegalArgumentException::class.java) { submit(catalog = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { submit(catalog = listOf(offer.copy(pricing = OpenRouterPricing("2", "2")))) }
        assertThrows(IllegalArgumentException::class.java) { submit(enabled = false) }
        assertThrows(IllegalArgumentException::class.java) { submit(limited = true) }
        assertEquals(0, calls)
    }

    @Test fun conflictingRatesNeverReachPaidSubmissionInEitherOrder() {
        val higher = offer.copy(pricing = OpenRouterPricing("0.000001", "0.000003"))
        assertThrows(IllegalArgumentException::class.java) { submit(catalog = listOf(offer, higher)) }
        assertThrows(IllegalArgumentException::class.java) { submit(catalog = listOf(higher, offer)) }
        assertEquals(0, calls)
        val equivalent = offer.copy(pricing = OpenRouterPricing("0.0000010", "0.0000020"))
        assertEquals("job", submit(catalog = listOf(offer, equivalent)).id)
        assertEquals(1, calls)
    }

    @Test fun noRetryOrFalseSuccessWhenAcknowledgementIsMissing() {
        assertThrows(IllegalStateException::class.java) { submit(receipt = BatchMeta("", "unknown")) }
        assertEquals(1, calls)
    }

    @Test fun localRejectionsNeverMarkPromptsAsPossiblyCharged() {
        var dispatched = 0
        val client = OpenRouterBatchClient("fixture")
        val rows = batchModeRequests("one\ntwo", 2)
        suspend fun attempt(model: String) = client.submit(model = model, requests = rows) {
            dispatched = rows.size
            throw java.io.IOException("Stop before network access")
        }
        val privacy = assertThrows(UnverifiedServiceTransport::class.java) {
            runBlocking(ConversationPrivacyContext(1, true)) { attempt("example/text") }
        }
        assertEquals(0, dispatched)
        val failure = batchSubmissionFailure(privacy, dispatched)
        assertTrue(failure.notice.contains("Privacy"))
        assertEquals(0, failure.unconfirmedRequests)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { attempt("") } }
        assertEquals(0, dispatched)
        val lost = assertThrows(java.io.IOException::class.java) { runBlocking { attempt("example/text") } }
        assertEquals(2, dispatched)
        assertEquals(2, batchSubmissionFailure(lost, dispatched).unconfirmedRequests)
        assertEquals(2, batchSubmissionFailure(BatchHttpException(408), dispatched).unconfirmedRequests)
        assertEquals(2, batchSubmissionFailure(BatchHttpException(503), dispatched).unconfirmedRequests)
        assertEquals(0, batchSubmissionFailure(BatchHttpException(400), dispatched).unconfirmedRequests)
    }
}
