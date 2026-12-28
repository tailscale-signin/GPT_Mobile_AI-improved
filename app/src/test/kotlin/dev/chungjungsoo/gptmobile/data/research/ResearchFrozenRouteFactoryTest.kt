package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchFrozenRouteFactoryTest {
    private val chat = PlatformV2(uid = "chat", name = "Chat", model = "gpt-4.1", apiUrl = "https://api.openai.com/v1")
    private val gateway = PlatformV2(uid = "gateway", name = "Gateway", compatibleType = ClientType.LLAMA, model = "compact-instruct", apiUrl = "http://127.0.0.1:8080/v1")
    private val cloud = PlatformV2(uid = "accepted-cloud", name = "Explicit cloud", model = "gpt-4.1-mini", apiUrl = "https://api.openai.com/v1")
    private fun selected(uid: String) = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid)

    @Test fun selectedChatCanPlanExtractAndWriteWhenCloudHelpersAreDisabled() = runBlocking {
        val active = chat.copy(compatibleType = ClientType.OPENROUTER, model = "example/text", apiUrl = "https://openrouter.ai/api/v1")
        val profiles = listOf(cloud, active)
        val features = AppFeatureSettings()
        val settings = ResearchIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT))
        val policy = ResearchIntelligencePolicy.freeze(settings, active, profiles, emptySet(), 1000)
        assertFalse(policy.cloudProcessingAllowed)
        val calls = mutableListOf<Pair<String, ResearchModelStage>>()
        val factory = DirectResearchModelFactory.create(active, profiles, features, features.delegation, "active-chat", { profiles }, { features }, { true }, { _, _ -> false }, { target, stage, _, _ ->
            calls += target.uid to stage
            ResearchModelReply("""{"questions":[],"queries":[],"packetComplete":true,"claims":[]}""", target.model, "invocation")
        }, frozenPolicy = policy)
        assertNotNull(factory.generate(ResearchModelStage.PLAN, "task", 256))
        assertNotNull(factory.generate(ResearchModelStage.EXTRACT, "passage", 256))
        assertEquals(listOf(active.uid to ResearchModelStage.PLAN, active.uid to ResearchModelStage.EXTRACT), calls)
        assertTrue(policy.permitsCloudRoute(policy.writer, active.uid, false))
        assertFalse(policy.permitsCloudRoute(policy.worker, null, false))
        assertFalse(policy.permitsCloudRoute(policy.worker, cloud.uid, false))
        assertFalse(policy.copy(privateSourcesOnly = true).permitsCloudRoute(policy.worker, active.uid, true))
    }

    @Test fun onlyTheExplicitCloudFallbackRunsAfterGatewayFailure() = runBlocking {
        val profiles = listOf(chat, gateway, cloud)
        val features = AppFeatureSettings(delegation = ModelDelegationSettings(allowRemoteWorkers = true, localPlatformsOnly = false))
        val settings = ResearchIntelligenceSettings(fallbackProfile = selected(cloud.uid))
        val policy = ResearchIntelligencePolicy.freeze(settings, chat, profiles, setOf(gateway.uid), System.currentTimeMillis(), cloudProcessingAllowed = true)
        val invoked = mutableListOf<String>()
        val worker = DirectResearchModelFactory.create(chat, profiles, features, features.delegation, "explicit-fallback", { profiles }, { features }, { true }, { _, _ -> false }, { target, _, _, _ ->
            invoked += target.uid
            ResearchModelReply("""{"questions":[],"queries":[]}""", target.model, "inv-cloud")
        }, frozenPolicy = policy, verifyGateway = { false })
        assertNotNull(worker.generate(ResearchModelStage.PLAN, "task", 128))
        assertEquals(listOf(cloud.uid), invoked)
    }

    @Test fun unpricedPrimaryIsExcludedAfterPreflightAndFallbackStillRequiresLiveConsent() = runBlocking {
        val profiles = listOf(chat, cloud)
        val allowed = AppFeatureSettings(delegation = ModelDelegationSettings(allowRemoteWorkers = true, localPlatformsOnly = false))
        val settings = ResearchIntelligenceSettings(defaultProfile = selected(chat.uid), fallbackProfile = selected(cloud.uid))
        val policy = ResearchIntelligencePolicy.freeze(settings, chat, profiles, emptySet(), System.currentTimeMillis(), cloudProcessingAllowed = true)
        for (consent in listOf(true, false)) {
            val invoked = mutableListOf<String>()
            val worker = DirectResearchModelFactory.create(
                chat, profiles, allowed, allowed.delegation, "priced-fallback-$consent", { profiles },
                { if (consent) allowed else AppFeatureSettings() }, { true }, { _, _ -> false },
                { target, _, _, _ ->
                    invoked += target.uid
                    ResearchModelReply("""{"questions":[],"queries":[]}""", target.model, "inv-cloud")
                },
                frozenPolicy = policy,
                useFallbackWorker = true
            )
            val answer = worker.generate(ResearchModelStage.PLAN, "task", 128)
            assertEquals(consent, answer != null)
            assertEquals(if (consent) listOf(cloud.uid) else emptyList(), invoked)
        }
    }

    @Test fun cloudConsentCannotBeGrantedByLaterSettingsAndCanBeRevoked() = runBlocking {
        val profiles = listOf(chat, cloud)
        val allowed = AppFeatureSettings(delegation = ModelDelegationSettings(allowRemoteWorkers = true, localPlatformsOnly = false))
        val denied = AppFeatureSettings()
        for ((accepted, live) in listOf(false to allowed, true to denied)) {
            val features = if (accepted) allowed else denied
            val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(defaultProfile = selected(cloud.uid)), chat, profiles, emptySet(), System.currentTimeMillis(), cloudProcessingAllowed = accepted)
            var calls = 0
            val worker = DirectResearchModelFactory.create(chat, profiles, features, features.delegation, "cloud-consent-$accepted", { profiles }, { live }, { true }, { _, _ -> false }, { _, _, _, _ ->
                calls++
                error("A later preference cannot grant authority to the accepted task")
            }, frozenPolicy = policy)
            assertNull(worker.generate(ResearchModelStage.PLAN, "task", 128))
            assertEquals(0, calls)
        }
    }

    @Test fun changedRegisteredRouteAndExplicitDisabledPolicyNeverUseLegacyPrimary() = runBlocking {
        val profiles = listOf(chat, gateway)
        val features = AppFeatureSettings()
        for (disabled in listOf(false, true)) {
            val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(enabled = !disabled), chat, profiles, setOf(gateway.uid), System.currentTimeMillis())
            val changed = listOf(chat, gateway.copy(model = "changed-alias"))
            var calls = 0
            val worker = DirectResearchModelFactory.create(chat, profiles, features, features.delegation, "changed-route-$disabled", { changed }, { features }, { true }, { _, _ -> false }, { _, _, _, _ ->
                calls++
                error("The registered binding changed")
            }, frozenPolicy = policy, verifyGateway = { true })
            assertNull(worker.generate(ResearchModelStage.PLAN, "task", 128))
            assertEquals(0, calls)
        }
    }

    @Test fun exactEnvelopeCacheReuseKeepsInvocationAndDoesNotCreateAnotherGeneration() = runBlocking {
        val profiles = listOf(chat, cloud)
        val features = AppFeatureSettings(delegation = ModelDelegationSettings(allowRemoteWorkers = true, localPlatformsOnly = false))
        val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(defaultProfile = selected(cloud.uid)), chat, profiles, emptySet(), System.currentTimeMillis(), cloudProcessingAllowed = true)
        val root = "cache-${java.util.UUID.randomUUID()}"
        var calls = 0
        var rootAllowed = true
        val worker = DirectResearchModelFactory.create(chat, profiles, features, features.delegation, root, { profiles }, { features }, { true }, { _, _ -> false }, { _, _, _, _ ->
            calls++
            ResearchModelReply("""{"questions":[],"queries":[]}""", "", "original-invocation", producedAtMillis = 12345)
        }, frozenPolicy = policy, cacheAdmission = { check(rootAllowed) { "RESEARCH_AUTHORIZATION_REVOKED" } })
        try {
            val first = requireNotNull(worker.generate(ResearchModelStage.PLAN, "exact task", 128))
            val reused = requireNotNull(worker.generate(ResearchModelStage.PLAN, "exact task", 128))
            assertFalse(first.cacheHit)
            assertTrue(reused.cacheHit)
            assertEquals("original-invocation", reused.invocationId)
            assertEquals(12345L, reused.producedAtMillis)
            assertEquals(1, calls)
            assertTrue(worker.events.last().cacheHit)
            rootAllowed = false
            assertNull(worker.generate(ResearchModelStage.PLAN, "exact task", 128))
            assertEquals(1, calls)
        } finally {
            ResearchSemanticStageCache.shared.clear(root)
        }
    }

    @Test fun smallerExplicitFallbackPinsItsBudgetBeforeAnyFallbackDispatch() = runBlocking {
        val calls = mutableListOf<String>()
        fun endpoint(uid: String, input: Int, generate: suspend () -> ResearchModelReply) = ResearchModelEndpoint(uid, uid, uid, false, { true }, requestBudget = { ResearchModelRequestBudget(it, input, true) }) { _, _, _ ->
            calls += uid
            generate()
        }
        val large = endpoint("large", 30000) { throw java.io.IOException("upstream unavailable") }
        val small = endpoint("small", 80) { ResearchModelReply("""{"packetComplete":true,"claims":[]}""", "small", "small-invocation") }
        val worker = ResearchModelCoordinator(listOf(large, small))
        val original = "An exact retained passage with numeric findings and caveats. ".repeat(100)
        val failure = runCatching { worker.generate(ResearchModelStage.EXTRACT, original, 128) }.exceptionOrNull()
        assertTrue(failure is ResearchRouteRecompileRequired)
        assertEquals("small", (failure as ResearchRouteRecompileRequired).profileUid)
        assertEquals(80, worker.requestBudget(ResearchModelStage.EXTRACT, 128).inputTokens)
        assertEquals(listOf("large"), calls)
        assertNotNull(worker.generate(ResearchModelStage.EXTRACT, "Exact shorter packet", 128))
        assertEquals(listOf("large", "small"), calls)
    }

    @Test fun requestCheckpointMustSucceedBeforeGenerationAndRetainsExactPrompt() = runBlocking {
        val checkpoints = mutableListOf<Pair<String, String>>()
        var calls = 0
        val endpoint = ResearchModelEndpoint("worker", "gpt-4.1", "openai/gpt-4.1", false, { true }) { _, _, _ ->
            calls++
            ResearchModelReply("""{"questions":[],"queries":[]}""", "openai/gpt-4.1", "invocation")
        }
        val blocked = ResearchModelCoordinator(listOf(endpoint), retainPartial = { _, _, _ -> null })
        assertTrue(runCatching { blocked.generate(ResearchModelStage.PLAN, "Keep every negative result.", 128) }.exceptionOrNull() is ResearchRequestCheckpointRejected)
        assertEquals(0, calls)
        val ready = ResearchModelCoordinator(listOf(endpoint), healthScope = "accepted-root", retainPartial = { stage, _, raw ->
            checkpoints += stage to raw
            "request-checkpoint"
        })
        assertNotNull(ready.generate(ResearchModelStage.PLAN, "Keep every negative result.", 128, workItemId = "original-work"))
        assertEquals(1, calls)
        assertTrue(checkpoints.single().first.startsWith("PLAN_REQUEST_"))
        val request = kotlinx.serialization.json.Json.parseToJsonElement(checkpoints.single().second) as kotlinx.serialization.json.JsonObject
        assertEquals("Keep every negative result.", request.text("prompt"))
        assertEquals("accepted-root", request.text("rootWorkId"))
        assertEquals("request-checkpoint", ready.events.single().requestCheckpointId)
    }

    @Test fun frozenGatewayWithoutFallbackNeverDispatchesTheActiveCloudProfile() = runBlocking {
        val primary = PlatformV2(uid = "chat", name = "Cloud chat", model = "gpt-4.1", apiUrl = "https://api.openai.com/v1")
        val gateway = PlatformV2(uid = "gateway", name = "Gateway", compatibleType = ClientType.LLAMA, model = "compact-instruct", apiUrl = "http://127.0.0.1:8080/v1")
        val profiles = listOf(primary, gateway)
        val features = AppFeatureSettings()
        val policy = ResearchIntelligencePolicy.freeze(dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings(), primary, profiles, setOf(gateway.uid), 1000)
        val invoked = mutableListOf<String>()
        val worker = DirectResearchModelFactory.create(primary, profiles, features, ModelDelegationSettings(), "frozen-gateway-none", { profiles }, { features }, { true }, { _, _ -> false }, { target, _, _, _ ->
            invoked += target.uid
            ResearchModelReply("""{"questions":[],"queries":[]}""", target.model)
        }, frozenPolicy = policy, verifyGateway = { false })
        assertNull(worker.generate(ResearchModelStage.PLAN, "task", 128))
        assertTrue(invoked.isEmpty())
        assertTrue(worker.events.none { it.profileUid == primary.uid })
    }

    @Test fun frozenWorkerUsesItsCompiledNoToolsEnvelopeAndRejectsOutputAfterRevocation() = runBlocking {
        val primary = PlatformV2(uid = "chat", name = "Cloud chat", model = "gpt-4.1")
        val gateway = PlatformV2(uid = "gateway", name = "Gateway", compatibleType = ClientType.LLAMA, model = "compact-instruct", apiUrl = "http://127.0.0.1:8080/v1")
        val profiles = listOf(primary, gateway)
        val features = AppFeatureSettings()
        val policy = ResearchIntelligencePolicy.freeze(dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings(), primary, profiles, setOf(gateway.uid), 1000)
        var allowed = true
        var invoked = 0
        val worker = DirectResearchModelFactory.create(primary, profiles, features, ModelDelegationSettings(), "frozen-envelope-revoked", { profiles }, { features }, { allowed }, { _, _ -> false }, { target, _, prompt, cap ->
            invoked++
            val compiled = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[ResearchEnvelopeScope]).envelope
            compiled.validateDispatch(target, compiled.systemPrompt, prompt, cap)
            assertEquals(0, compiled.toolCatalogTokens)
            assertEquals("Original task. Do not infer missing evidence.", compiled.prompt)
            allowed = false
            ResearchModelReply("""{"questions":[],"queries":[]}""", target.model)
        }, frozenPolicy = policy, verifyGateway = { true })
        assertNull(worker.generate(ResearchModelStage.PLAN, "Original task. Do not infer missing evidence.", 128))
        assertEquals(1, invoked)
    }

    @Test fun requiredIndependentReviewWithoutReviewerCannotFallThroughToWorker() = runBlocking {
        val primary = PlatformV2(uid = "chat", name = "Chat", model = "gpt-4.1")
        val gateway = PlatformV2(uid = "gateway", name = "Gateway", compatibleType = ClientType.LLAMA, model = "compact-instruct", apiUrl = "http://127.0.0.1:8080/v1")
        val profiles = listOf(primary, gateway)
        val features = AppFeatureSettings()
        val policy = ResearchIntelligencePolicy.freeze(dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings(reviewRequirement = dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement.REQUIRED_INDEPENDENT), primary, profiles, setOf(gateway.uid), 1000)
        var invoked = 0
        val worker = DirectResearchModelFactory.create(primary, profiles, features, ModelDelegationSettings(), "required-review-no-worker-fallback", { profiles }, { features }, { true }, { _, _ -> false }, { _, _, _, _ ->
            invoked++
            error("No independent reviewer was accepted")
        }, frozenPolicy = policy, verifyGateway = { true })
        assertNull(worker.generate(ResearchModelStage.REVIEW, "evidence", 128, "openai/gpt-4.1"))
        assertEquals(0, invoked)
    }
}
