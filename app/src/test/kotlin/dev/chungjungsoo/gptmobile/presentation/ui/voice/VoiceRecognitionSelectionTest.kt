package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceRecognitionSelectionTest {
    @Test fun automaticPlacementUsesTheDisplayedPlanAndNeverSeedsCpuWhileThePlanIsUnresolved() {
        assertNull(voiceAutomaticRecognitionCompute(VoiceRecognitionModel.NEMOTRON_3_5, null))
        assertEquals(
            VoiceRecognitionCompute.NPU,
            voiceAutomaticRecognitionCompute(VoiceRecognitionModel.NEMOTRON_3_5, VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU))
        )
        assertEquals(
            VoiceRecognitionCompute.CPU,
            voiceAutomaticRecognitionCompute(VoiceRecognitionModel.NEMOTRON_3_5, VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.CPU))
        )
        assertEquals(
            VoiceRecognitionCompute.CPU,
            voiceAutomaticRecognitionCompute(VoiceRecognitionModel.MOONSHINE_TINY, VoiceSetupPreset.MULTILINGUAL.plan(VoiceRecognitionCompute.NPU))
        )
    }

    @Test fun aCurrentSelectionAppliesOnlyAfterTheAutomaticProbeCompletes() = runBlocking {
        val resolved = CompletableDeferred<VoiceRecognitionCompute>()
        val selected = mutableListOf<VoiceRecognitionCompute>()
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            completeVoiceRecognitionSelection({ resolved.await() }, { true }, selected::add)
        }
        assertTrue(selected.isEmpty())
        resolved.complete(VoiceRecognitionCompute.NPU)
        request.join()
        assertEquals(listOf(VoiceRecognitionCompute.NPU), selected)
    }

    @Test fun cancellationOrANewerSelectionDiscardsTheSuspendedResultBeforeConfigurationOrDownload() = runBlocking {
        val resolved = CompletableDeferred<VoiceRecognitionCompute>()
        val selected = mutableListOf<VoiceRecognitionCompute>()
        var generation = 1
        val owner = generation
        val previous = launch(start = CoroutineStart.UNDISPATCHED) {
            completeVoiceRecognitionSelection({ resolved.await() }, { generation == owner }, selected::add)
        }
        generation++
        completeVoiceRecognitionSelection({ VoiceRecognitionCompute.CPU }, { true }, selected::add)
        resolved.complete(VoiceRecognitionCompute.NPU)
        previous.join()
        assertEquals(listOf(VoiceRecognitionCompute.CPU), selected)

        var probed = false
        completeVoiceRecognitionSelection({
            probed = true
            VoiceRecognitionCompute.NPU
        }, { false }, selected::add)
        assertTrue(!probed)
        assertEquals(listOf(VoiceRecognitionCompute.CPU), selected)
    }

    @Test fun aCancelledOwnerCannotApplyEvenIfItsProbeReturnsAfterCancellation() = runBlocking {
        val resolved = CompletableDeferred<VoiceRecognitionCompute>()
        var applied = false
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            completeVoiceRecognitionSelection(
                resolve = { withContext(NonCancellable) { resolved.await() } },
                current = { true },
                apply = { applied = true }
            )
        }
        request.cancel()
        resolved.complete(VoiceRecognitionCompute.NPU)
        request.join()
        assertTrue(!applied)
    }
}
