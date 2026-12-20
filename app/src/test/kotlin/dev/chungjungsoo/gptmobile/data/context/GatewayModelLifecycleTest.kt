package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilities
import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayModelLifecycleTest {
    private val profile = PlatformV2(uid = "selected", name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = "https://selected.example/v1", token = "fixture-token", model = "model", enabled = true)
    private val selection = GatewayQueuedSelection.capture(profile, profile.model)

    @Test fun warmupIsSingleFlightAndContinuesOutsideTheScreen() = runTest {
        val settings = mockk<SettingRepository>()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(conversationGateway = mapOf(1 to selection))
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        var reads = 0
        val repository = GatewayModelPreparationRepository(
            { GatewayCapabilities(gatewayVersion = "18.1.6") },
            { selected, mode ->
                reads++
                ReasoningCapabilityObservation(selected.uid, selected.model, mode, ReasoningCapabilityStatus.SUPPORTED, "revision", "runtime", 1L, null, true, true)
            },
            { _, _ -> error("A ready model must not be loaded again") },
            { testScheduler.currentTime }
        )
        val lifecycle = GatewayModelLifecycle(settings, repository, backgroundScope)
        lifecycle.warm(1, selection)
        lifecycle.warm(1, selection)
        runCurrent()
        assertEquals(1, reads)
    }

    @Test fun missingModelObservationStopsWarmupUntilAnotherExplicitSelection() = runTest {
        val settings = mockk<SettingRepository>()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(conversationGateway = mapOf(1 to selection))
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        var attempts = 0
        val repository = GatewayModelPreparationRepository(
            { GatewayCapabilities(gatewayVersion = "18.1.6") },
            { selected, mode ->
                attempts++
                ReasoningCapabilityObservation(selected.uid, selected.model, mode, ReasoningCapabilityStatus.UNVERIFIED, "revision", null, 1L, "SELECTED_MODEL_NOT_AVAILABLE", false, false)
            },
            { _, _ -> error("A missing model cannot be loaded") },
            { testScheduler.currentTime }
        )
        val lifecycle = GatewayModelLifecycle(settings, repository, backgroundScope)
        lifecycle.warm(1, selection)
        advanceTimeBy(120_000)
        assertEquals(1, attempts)
        lifecycle.warm(1, selection)
        runCurrent()
        assertEquals(2, attempts)
    }

    @Test fun changedSelectionCannotLoadAndTransientFailureRetries() = runTest {
        val settings = mockk<SettingRepository>()
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(conversationGateway = mapOf(1 to selection))
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        var attempts = 0
        val repository = GatewayModelPreparationRepository(
            {
                attempts++
                if (attempts == 1) throw java.io.IOException("offline")
                GatewayCapabilities(gatewayVersion = "18.1.6")
            },
            { selected, mode -> ReasoningCapabilityObservation(selected.uid, selected.model, mode, ReasoningCapabilityStatus.SUPPORTED, "revision", "runtime", 1L, null, true, true) },
            { _, _ -> error("Unexpected load") },
            { testScheduler.currentTime }
        )
        val lifecycle = GatewayModelLifecycle(settings, repository, backgroundScope)
        lifecycle.warm(1, selection)
        runCurrent()
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(2, attempts)
        lifecycle.warm(2, selection)
        runCurrent()
        assertEquals(2, attempts)
    }

    @Test fun transientSettingsFailureRetriesWithoutLoadingAnAbandonedSelection() = runTest {
        val settings = mockk<SettingRepository>()
        var settingsReads = 0
        coEvery { settings.getFeatureSettings() } coAnswers {
            settingsReads++
            if (settingsReads == 1) throw java.io.IOException("temporary")
            AppFeatureSettings(conversationGateway = emptyMap())
        }
        var preparations = 0
        val repository = GatewayModelPreparationRepository(
            {
                preparations++
                GatewayCapabilities(gatewayVersion = "18.1.6")
            },
            { _, _ -> error("Unexpected observation") },
            { _, _ -> error("Unexpected load") },
            { testScheduler.currentTime }
        )
        val lifecycle = GatewayModelLifecycle(settings, repository, backgroundScope)
        lifecycle.warm(1, selection)
        runCurrent()
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(2, settingsReads)
        assertEquals(0, preparations)
    }

    @Test fun transientSettingsFailureRecoversTheSelectedModel() = runTest {
        val settings = mockk<SettingRepository>()
        var settingsReads = 0
        coEvery { settings.getFeatureSettings() } coAnswers {
            settingsReads++
            if (settingsReads == 1) throw java.io.IOException("temporary")
            AppFeatureSettings(conversationGateway = mapOf(1 to selection))
        }
        coEvery { settings.fetchPlatformV2s() } returns listOf(profile)
        var observations = 0
        val repository = GatewayModelPreparationRepository(
            { GatewayCapabilities(gatewayVersion = "18.1.6") },
            { selected, mode ->
                observations++
                ReasoningCapabilityObservation(selected.uid, selected.model, mode, ReasoningCapabilityStatus.SUPPORTED, "revision", "runtime", 1L, null, true, true)
            },
            { _, _ -> error("A ready model must not be loaded again") },
            { testScheduler.currentTime }
        )
        val lifecycle = GatewayModelLifecycle(settings, repository, backgroundScope)
        lifecycle.warm(1, selection)
        runCurrent()
        assertEquals(0, observations)
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(1, observations)
    }
}
