package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeAiProviderTest {
    @Test
    fun `free defaults follow the provider while custom names survive a switch`() {
        val original = FreeAiProvider.KILO.applyTo(PlatformV2(name = "Free Models"))
        assertEquals("Kilo", original.name)
        assertEquals("Pollinations", FreeAiProvider.POLLINATIONS.applyTo(original).name)
        assertEquals("Research helper", FreeAiProvider.POLLINATIONS.applyTo(original.copy(name = "Research helper")).name)
    }

    @Test
    fun `imported free routes exclude memory without excluding ordinary paid or local models`() {
        val profile = PlatformV2(name = "Test", compatibleType = ClientType.CUSTOM)
        listOf("kilo-auto/free", "openrouter/free", "some-model:free").forEach {
            assertTrue(profile.copy(model = it).excludesMemory())
        }
        FreeAiProvider.entries.forEach { provider ->
            if (!provider.isRetired) assertTrue(provider.applyTo(profile).excludesMemory())
            assertTrue(profile.copy(apiUrl = provider.apiUrl, model = provider.model).excludesMemory())
        }
        assertFalse(profile.copy(model = "paid-model").excludesMemory())
        assertFalse(profile.copy(compatibleType = ClientType.LITERT_LM, model = "gemma3").excludesMemory())
    }

    @Test
    fun `preset application removes credentials and paid settings but preserves profile identity`() {
        val profile = PlatformV2(name = "My profile", model = "paid", token = "secret", secretRef = "vault", maxTokens = 9000, batchMode = true)
        val free = FreeAiProvider.KILO.applyTo(profile)
        assertEquals(profile.uid, free.uid)
        assertEquals("My profile", free.name)
        assertEquals(FreeAiProvider.KILO.model, free.model)
        assertEquals(9000, free.maxTokens)
        assertNull(free.token)
        assertNull(free.secretRef)
        assertFalse(free.batchMode)
    }

    @Test
    fun `LLM7 does not advertise unsupported tool definitions`() {
        assertFalse(FreeAiProvider.LLM7.supportsTools)
        assertTrue(FreeAiProvider.LLM7.acceptsUserToken)
        assertFalse(FreeAiProvider.LLM7.requiresUserToken)
        assertEquals(ProviderAuthenticationMode.ANONYMOUS_OR_FREE_TOKEN, FreeAiProvider.LLM7.authenticationMode)
        assertTrue(FreeAiProvider.KILO.supportsTools)
    }

    @Test fun optionalLlm7CredentialsStayWithTheirProviderAndStaleDefaultsMigrate() {
        val source = PlatformV2(name = "LLM7", apiUrl = FreeAiProvider.LLM7.apiUrl, model = "mistral-Nemo-Instruct-2407", token = "synthetic", secretRef = "vault-ref")
        val llm7 = FreeAiProvider.LLM7.applyTo(source)
        assertEquals("automatic", llm7.model)
        assertEquals("synthetic", llm7.token)
        assertEquals("vault-ref", llm7.secretRef)
        assertNull(FreeAiProvider.KILO.applyTo(llm7).token)
        assertNull(FreeAiProvider.POLLINATIONS.applyTo(llm7).secretRef)
        assertEquals(1500, FreeAiProvider.POLLINATIONS.outputAllowance(9000))
        assertEquals(1000, FreeAiProvider.POLLINATIONS.outputAllowance(1000))
    }

    @Test
    fun `only exact approved endpoints resolve to Free providers`() {
        assertEquals(FreeAiProvider.KILO, FreeAiProvider.fromApiUrl(" ${FreeAiProvider.KILO.apiUrl}/ "))
        assertEquals(FreeAiProvider.KILO, FreeAiProvider.fromApiUrl(FreeAiProvider.KILO.chatCompletionsUrl))
        assertNull(FreeAiProvider.fromApiUrl("${FreeAiProvider.KILO.apiUrl}.example"))
        assertNull(FreeAiProvider.fromApiUrl("http://api.kilo.ai/api/gateway"))
    }

    @Test fun parsedRoutesKeepRetirementChecksSeparateFromActiveEndpointEligibility() {
        FreeAiProvider.entries.forEach { provider ->
            val route = java.net.URI(provider.apiUrl)
            val host = route.host.uppercase()
            assertEquals(provider, FreeAiProvider.fromApiUrl("https://$host:443${route.path}/?source=test"))
            assertNull(FreeAiProvider.fromApiUrl("https://$host.example${route.path}"))
            val imported = "http://user@$host:8080${route.path}/chat/completions/"
            assertEquals(provider.takeIf { it.isRetired }, FreeAiProvider.fromApiUrl(imported))
        }
        assertNull(FreeAiProvider.fromApiUrl("not a url"))
        assertNull(FreeAiProvider.fromApiUrl("opaque:untrusted"))
    }

    @Test fun retiredManualAliasesAreRecognizedAndCannotConstructADispatchEndpoint() {
        listOf(FreeAiProvider.PORCHLM, FreeAiProvider.OPENCODE).forEach { retired ->
            val original = PlatformV2(uid = "historical", name = "Saved", apiUrl = retired.apiUrl, model = "historical-model", enabled = true)
            val disabled = retired.applyTo(original)
            assertFalse(disabled.enabled)
            assertEquals(original.model, disabled.model)
            assertEquals(original.uid, disabled.uid)
            listOf(retired.apiUrl, retired.chatCompletionsUrl + "/?tracking=1", retired.apiUrl.replace("https://", "http://user@")).forEach { route ->
                assertEquals(retired, FreeAiProvider.fromApiUrl(route))
                org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                    dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig(route, null).buildEndpoint("chat/completions")
                }
            }
            assertTrue(dev.chungjungsoo.gptmobile.data.free.FreeModelCatalog.defaults(retired).isEmpty())
            assertFalse(retired in FreeAiProvider.active)
        }
    }
}
