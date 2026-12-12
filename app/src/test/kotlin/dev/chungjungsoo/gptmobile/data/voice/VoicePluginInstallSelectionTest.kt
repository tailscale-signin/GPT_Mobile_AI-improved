package dev.chungjungsoo.gptmobile.data.voice

import android.app.Application
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.os.Looper
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.common.util.concurrent.SettableFuture
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoicePluginInstallSelectionTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val scheduler get() = context.getSystemService(JobScheduler::class.java)
    private val install = VoicePluginInstall
    private val manager = mockk<WorkManager>()
    private val operation = mockk<Operation>()
    private val english = VoiceInstallPlan.models(VoiceRecognitionConfiguration(), MediaPipeSpeechEngine.POCKET)
    private val multilingual = VoiceInstallPlan.models(VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5), MediaPipeSpeechEngine.POCKET_MULTILINGUAL)
    private val multilingualAligned = multilingual.copy(forcedAlignment = true)

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        mockkObject(WorkManager.Companion)
        every { WorkManager.getInstance(context) } returns manager
        every { manager.cancelUniqueWork(install.WORK) } returns operation
        every { operation.result } returns complete(Operation.SUCCESS)
        install.cancel(context)
    }

    @After fun cleanup() {
        install.cancel(context)
        unmockkObject(WorkManager.Companion)
        Dispatchers.resetMain()
    }

    private fun start(plan: VoiceInstallPlan) = install.startModels(context, VoiceRecognitionConfiguration(plan.recognitionModel, plan.recognitionCompute), plan.streamingEngine, plan.forcedAlignment)
    private fun owner(): String = requireNotNull(scheduler.getPendingJob(install.JOB_ID)?.extras?.getString(install.ATTEMPT))
    private fun <T> complete(value: T) = SettableFuture.create<T>().also { it.set(value) }

    @Test fun selectedPairPersistsItsExactIdentityAndDownloadTotal() {
        for (plan in listOf(english, multilingual, multilingualAligned)) {
            start(plan)
            val job = requireNotNull(scheduler.getPendingJob(install.JOB_ID))
            assertEquals(plan, install.scheduledPlan(job.extras))
            assertEquals(plan.identity, job.extras.getString(install.PLAN))
            assertEquals(plan.downloadBytes, job.estimatedNetworkDownloadBytes)
            assertFalse(job.extras.containsKey(install.NATIVE_VARIANT))
            assertEquals(plan.identity, install.state.value.planId)
            assertEquals("QUEUED", install.state.value.phase)
            install.cancel(context)
        }
    }

    @Test fun resolvedNpuPlanSchedulesOnlyItsSelectedPackAndRetiredCancellationCannotReplaceIt() {
        val cpu = multilingualAligned
        val npu = cpu.copy(recognitionCompute = VoiceRecognitionCompute.NPU)
        start(cpu)
        val previous = owner()
        install.startPlan(context, npu)
        val selected = owner()
        val job = requireNotNull(scheduler.getPendingJob(install.JOB_ID))
        assertNotEquals(previous, selected)
        assertEquals(npu, install.scheduledPlan(job.extras))
        assertEquals(npu.identity, job.extras.getString(install.PLAN))
        assertEquals(1_530_691_731L, job.estimatedNetworkDownloadBytes)
        assertEquals(setOf("NEMOTRON", "POCKET_MULTILINGUAL", "POCKET_FORCED_ALIGNMENT"), npu.packs)
        install.startPlan(context, npu)
        assertEquals(selected, owner())
        install.cancel(context, previous)
        install.observe("FAILED", "ASSET_FAILURE", owner = previous)
        assertEquals(selected, owner())
        assertEquals(npu.identity, install.state.value.planId)
        assertEquals("QUEUED", install.state.value.phase)
        install.cancel(context, selected)
        assertNull(scheduler.getPendingJob(install.JOB_ID))
        assertEquals(npu.identity, install.state.value.planId)
        assertEquals("CANCELLED", install.state.value.phase)
    }

    @Test fun duplicateTapJoinsTheJobAndSelectionSwitchRetiresItsOwner() {
        start(english)
        val old = owner()
        start(english)
        assertEquals(old, owner())
        start(multilingual)
        val current = owner()
        assertNotEquals(old, current)
        assertEquals(1, scheduler.allPendingJobs.count { it.id == install.JOB_ID })
        install.observe("FAILED", "ASSET_FAILURE", owner = old)
        VoicePluginCancelReceiver().onReceive(context, install.notificationCancelRequest(context, old))
        assertEquals(current, owner())
        assertEquals(multilingual.identity, install.state.value.planId)
        assertEquals("QUEUED", install.state.value.phase)
    }

    @Test fun cancelAndRetryRetainsTheExactSelectionWithANewOwner() {
        start(multilingual)
        val old = owner()
        install.cancel(context, old)
        assertNull(scheduler.getPendingJob(install.JOB_ID))
        assertEquals("CANCELLED", install.state.value.phase)
        assertEquals(multilingual.identity, install.state.value.planId)
        start(multilingual)
        assertNotEquals(old, owner())
        assertFalse(install.claimAttempt(old, english))
        assertEquals(multilingual.identity, install.state.value.planId)
    }

    @Test fun presentInvalidPlanCannotFallBackToLegacyOrStartTheService() {
        val variants = listOf(workDataOf(install.PLAN to "broken"), workDataOf(install.PLAN to 7))
        variants.forEach { assertNull(install.workPlan(it)) }
        assertEquals(VoiceInstallPlan.legacy(KokoroModelVariant.INT8), install.workPlan(Data.EMPTY))
        assertEquals(VoiceInstallPlan.legacy(KokoroModelVariant.ORIGINAL_FP32), install.workPlan(workDataOf(install.NATIVE_VARIANT to "ORIGINAL_FP32")))

        start(multilingual)
        val params = mockk<JobParameters>()
        every { params.extras } returns PersistableBundle().apply {
            putString(install.ATTEMPT, owner())
            putString(install.PLAN, "broken")
        }
        val service = Robolectric.buildService(VoicePluginTransferService::class.java).create().get()
        try {
            assertFalse(service.onStartJob(params))
            assertEquals("FAILED", install.state.value.phase)
            assertEquals("WORKER_EXCEPTION", install.state.value.failure)
            assertEquals(multilingual.identity, install.state.value.planId)
        } finally {
            service.onDestroy()
        }
    }

    @Test fun durableProgressRestoresOnlyForItsExactSelectedPlan() {
        val transfer = VoiceInstallTransfer("POCKET_MULTILINGUAL", VoiceTransferStage.TRANSFERRING, multilingual.downloadBytes / 2, multilingual.downloadBytes)
        val data = install.progressData(multilingual, transfer)
        assertEquals(transfer, install.progressTransfer(data, multilingual))
        assertNull(install.progressTransfer(data, english))
        assertNull(install.progressTransfer(install.progressData(multilingual, transfer.copy(totalBytes = transfer.totalBytes + 1)), multilingual))
        assertNull(install.progressTransfer(install.progressData(multilingual, transfer.copy(downloadedBytes = transfer.totalBytes + 1)), multilingual))
        val alignment = VoiceInstallTransfer("POCKET_FORCED_ALIGNMENT", VoiceTransferStage.VERIFYING, multilingualAligned.downloadBytes, multilingualAligned.downloadBytes)
        assertEquals(alignment, install.progressTransfer(install.progressData(multilingualAligned, alignment), multilingualAligned))
        assertNull(install.progressTransfer(install.progressData(multilingual, alignment.copy(totalBytes = multilingual.downloadBytes, downloadedBytes = multilingual.downloadBytes)), multilingual))
        assertNull(install.progressTransfer(install.progressData(multilingualAligned, alignment), multilingual))
    }

    @Test fun explicitAlignmentUpgradeReplacesTheOldPlanWithoutLettingItsCallbacksCancelTheNewDownload() {
        start(multilingual)
        val old = owner()
        val oldExtras = requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras
        assertFalse(requireNotNull(install.scheduledPlan(oldExtras)).forcedAlignment)
        start(multilingualAligned)
        val current = owner()
        assertNotEquals(old, current)
        assertEquals(multilingualAligned, install.scheduledPlan(requireNotNull(scheduler.getPendingJob(install.JOB_ID)).extras))
        install.observe("COMPLETED", owner = old)
        VoicePluginCancelReceiver().onReceive(context, install.notificationCancelRequest(context, old))
        assertEquals(current, owner())
        assertEquals(multilingualAligned.identity, install.state.value.planId)
        assertEquals("QUEUED", install.state.value.phase)
    }

    @Test fun selectedRecognitionFailureStopsBeforeOpeningSpeechOrNativeSources() = runBlocking {
        start(multilingual)
        val opened = mutableListOf<String>()
        val factories = AtomicInteger()
        val result = install.install(context, owner(), multilingual, sourceFactory = {
            factories.incrementAndGet()
            object : LocalVoiceAssetSource {
                override fun open(url: String): LocalVoiceAssetStream {
                    opened += url
                    throw VoiceAssetException(VoiceAssetFailureKind.HTTP, "fixture", 503)
                }
                override fun cancel() = Unit
            }
        }) { _, _ -> }
        assertFalse(result)
        assertEquals(1, factories.get())
        assertTrue(opened.isNotEmpty())
        assertTrue(opened.all { it in multilingual.recognition.assets.first().urls })
        assertEquals("FAILED", install.state.value.phase)
        assertEquals("NEMOTRON", install.state.value.transfer?.pack)
        assertEquals(VoiceAssetFailureKind.HTTP, install.state.value.transfer?.failureKind)
    }

    @Test fun schedulerCancellationClosesOnlyOwnedSourcesBeforeTheirReadTimeout() = runBlocking {
        start(english)
        val owner = owner()
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val factories = AtomicInteger()
        val download = async(Dispatchers.Default) {
            install.install(context, owner, english, sourceFactory = {
                factories.incrementAndGet()
                object : LocalVoiceAssetSource {
                    override fun open(url: String): LocalVoiceAssetStream {
                        entered.countDown()
                        check(closed.await(10, TimeUnit.SECONDS)) { "The retired source was not closed" }
                        throw IOException("Cancelled fixture source")
                    }
                    override fun cancel() {
                        closed.countDown()
                    }
                }
            }) { _, _ -> }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        withTimeout(2_000) { download.cancelAndJoin() }
        assertEquals(0L, closed.count)
        assertEquals(1, factories.get())
        assertTrue(install.ownsAttempt(owner))
        assertTrue(download.isCancelled)
    }

    @Test
    @Config(sdk = [33])
    fun workManagerReplacesTheSelectedPlanAndIgnoresRetiredCallbacks() {
        var active = emptyList<WorkInfo>()
        val requests = mutableListOf<OneTimeWorkRequest>()
        every { manager.getWorkInfosForUniqueWork(install.WORK) } answers { complete(active) }
        every { manager.enqueueUniqueWork(install.WORK, ExistingWorkPolicy.REPLACE, any<OneTimeWorkRequest>()) } answers {
            val request = thirdArg<OneTimeWorkRequest>()
            requests += request
            val work = mockk<WorkInfo>()
            every { work.id } returns request.id
            every { work.tags } returns request.tags
            every { work.state } returns WorkInfo.State.ENQUEUED
            every { work.progress } returns Data.EMPTY
            active = listOf(work)
            operation
        }
        start(english)
        shadowOf(Looper.getMainLooper()).idle()
        val old = requireNotNull(requests.single().workSpec.input.getString(install.ATTEMPT))
        start(english)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, requests.size)
        start(multilingual)
        shadowOf(Looper.getMainLooper()).idle()
        val current = requireNotNull(requests.last().workSpec.input.getString(install.ATTEMPT))
        assertEquals(2, requests.size)
        assertEquals(multilingual, install.workPlan(requests.last().workSpec.input))
        assertNotEquals(old, current)
        install.cancel(context, old)
        install.observe("COMPLETED", owner = old)
        assertTrue(install.ownsAttempt(current))
        assertEquals("QUEUED", install.state.value.phase)
        assertEquals(multilingual.identity, install.state.value.planId)
    }

    @Test
    @Config(sdk = [33])
    fun schedulerLookupFailureRemainsAttachedToTheRequestedPair() {
        every { manager.getWorkInfosForUniqueWork(install.WORK) } throws IllegalStateException("Fixture scheduler unavailable")
        for (plan in listOf(english, multilingual)) {
            start(plan)
            assertEquals("FAILED", install.state.value.phase)
            assertEquals("SCHEDULE_EXCEPTION", install.state.value.failure)
            assertEquals(plan.identity, install.state.value.planId)
            assertFalse(install.state.value.pending)
        }
    }

    @Test
    @Config(sdk = [33])
    fun aDelayedLookupCannotEnqueueThePreviousChoice() {
        val lookups = mutableListOf<SettableFuture<List<WorkInfo>>>()
        val requests = mutableListOf<OneTimeWorkRequest>()
        every { manager.getWorkInfosForUniqueWork(install.WORK) } answers { SettableFuture.create<List<WorkInfo>>().also { lookups += it } }
        every { manager.enqueueUniqueWork(install.WORK, ExistingWorkPolicy.REPLACE, any<OneTimeWorkRequest>()) } answers {
            requests += thirdArg<OneTimeWorkRequest>()
            operation
        }
        start(english)
        start(multilingual)
        assertEquals(2, lookups.size)
        lookups[1].set(emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        lookups[0].set(emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, requests.size)
        assertEquals(multilingual, install.workPlan(requests.single().workSpec.input))
        assertEquals(multilingual.identity, install.state.value.planId)
    }
}
