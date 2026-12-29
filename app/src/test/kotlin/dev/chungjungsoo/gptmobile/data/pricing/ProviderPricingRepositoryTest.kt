package dev.chungjungsoo.gptmobile.data.pricing

import android.app.Application
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPricing
import dev.chungjungsoo.gptmobile.data.repository.OpenRouterModelRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ProviderPricingRepositoryTest {
    @Test fun freshPricesForAnotherModelDoNotHideANewlySelectedModel() = runBlocking {
        val first = PlatformV2(uid = "one", name = "Chat", compatibleType = ClientType.OPENROUTER, apiUrl = "https://openrouter.ai/api/v1", model = "example/first")
        val selected = first.copy(uid = "two", model = "xiaomi/mimo-v2.6-flash")
        val initial = System.currentTimeMillis() - 10_000
        val models = mockk<OpenRouterModelRepository>()
        var checkedAt = initial
        var listed = first
        every { models.sourceValidatedAt } answers { checkedAt }
        coEvery { models.fetchModels(false) } coAnswers {
            Result.success(listOf(OpenRouterModelItem(listed.model, pricing = OpenRouterPricing(prompt = "0.0000001", completion = "0.0000002"))))
        }
        val pricing = ProviderPricingRepository(RuntimeEnvironment.getApplication(), models)
        pricing.refresh(listOf(first))
        listed = selected
        checkedAt += 1000
        pricing.refresh(listOf(first, selected))
        val entries = pricing.state.value.entries
        val quote = requireNotNull(resolveProfilePrice(selected, emptyList(), entries, checkedAt))
        assertTrue(quote.routingReference)
        assertEquals("0.1", quote.inputPerMillion)
        assertEquals(checkedAt, quote.validatedAt)
        assertEquals(initial, resolveProfilePrice(first, emptyList(), entries, checkedAt)?.validatedAt)
        pricing.refresh(listOf(selected))
        coVerify(exactly = 2) { models.fetchModels(false) }
    }
}
