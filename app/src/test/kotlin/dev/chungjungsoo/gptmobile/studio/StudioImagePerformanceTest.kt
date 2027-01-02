package dev.chungjungsoo.gptmobile.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioImagePerformanceTest {
    private val now = 2_000_000_000L
    private val model = StudioModel(StudioRoute.OPENROUTER, "vendor/model", "Image", authority = "revision")
    private fun completed(duration: Long, renderer: StudioModel = model): StudioJob {
        val request = StudioRequest(renderer, "Draw a tree", resolution = "1K")
        val image = StudioImage(
            "image",
            1,
            "unused",
            request,
            StudioReceipt(renderer.id, "OpenRouter", durationMs = duration, renderElapsedMs = duration),
            1024,
            1024,
            100,
            now
        )
        return StudioJob(
            roomId = 1,
            roomCreated = 1,
            afterTurn = 1,
            request = request,
            created = now,
            stage = StudioStage.COMPLETE,
            images = listOf(image)
        )
    }

    @Test fun comparesEffectiveDefaultsWithoutMixingChangedTiersOrStepCounts() {
        val renderer = model.copy(resolutions = listOf("1K", "2K", "4K"), supportsSteps = true)
        val job = completed(200, renderer)
        val automatic = job.copy(request = job.request.copy(resolution = ""))
        fun samples(saved: StudioJob, current: StudioModel, tier: String = "", steps: Int? = null) =
            observedImagePerformance(
                List(3) { saved.copy(id = it.toString()) },
                listOf(current),
                StudioOperation.CREATE,
                StudioQuality.BALANCED,
                tier,
                now,
                steps = steps
            )[current.key]?.samples

        assertEquals(3, samples(automatic, renderer, "2K", 20))
        assertEquals(3, samples(job.copy(request = StudioPolicy.prepare(automatic.request)), renderer))
        assertEquals(null, samples(automatic, renderer, "1K"))
        assertEquals(null, samples(automatic, renderer, steps = 19))
        assertEquals(null, samples(automatic, renderer.copy(resolutions = listOf("1K"))))
        assertEquals(null, samples(automatic, renderer.copy(family = "flux2")))
        assertEquals(3, samples(automatic.copy(request = automatic.request.copy(steps = 4)), renderer.copy(family = "flux2")))
    }

    @Test fun requiresComparableCompletedJobsAndReportsMedian() {
        val jobs = listOf(
            completed(10_000),
            completed(30_000),
            completed(20_000),
            completed(1_000, model.copy(authority = "old")),
            completed(1_000).copy(stage = StudioStage.FAILED),
            completed(1_000).copy(created = now - 31L * 24 * 60 * 60 * 1000)
        )
        val observed = observedImagePerformance(jobs, listOf(model), StudioOperation.CREATE, StudioQuality.BALANCED, "1K", now)
        assertEquals(StudioImagePerformance(3, 20_000), observed[model.key])
        assertTrue(observedImagePerformance(jobs.take(2), listOf(model), StudioOperation.CREATE, StudioQuality.BALANCED, "1K", now).isEmpty())
        assertTrue(observedImagePerformance(jobs, listOf(model), StudioOperation.CREATE, StudioQuality.PRO, "1K", now).isEmpty())
        assertTrue(observedImagePerformance(jobs, listOf(model.copy(unavailableReason = "Refresh")), StudioOperation.CREATE, StudioQuality.BALANCED, "1K", now).isEmpty())
        val unknown = model.copy(id = "vendor/unknown")
        assertEquals(listOf(model, unknown), listOf(unknown, model).sortByObservedSpeed(observed))
    }

    @Test fun comparisonRequiresMatchingSettingsAndReportsOnlyKnownCosts() {
        fun sample(cost: Double?, ratio: String = "1:1", refs: List<String> = emptyList()): StudioJob {
            val job = completed(20_000)
            val request = job.request.copy(ratio = ratio, references = refs)
            val image = job.images.single().let {
                it.copy(request = request, receipt = it.receipt.copy(costUsd = cost))
            }
            return job.copy(request = request, images = listOf(image))
        }
        val jobs = listOf(
            sample(0.03),
            sample(0.01),
            sample(0.02),
            sample(null),
            sample(0.0, "16:9"),
            sample(0.0, refs = listOf("ref"))
        )
        val observed = observedImagePerformance(
            jobs,
            listOf(model),
            StudioOperation.CREATE,
            StudioQuality.BALANCED,
            "1K",
            now,
            ratio = "1:1"
        )
        val result = checkNotNull(observed[model.key])
        assertEquals(4, result.samples)
        assertEquals(3, result.costSamples)
        assertEquals(0.02, checkNotNull(result.medianCostUsd), 0.000001)
        assertTrue(
            observedImagePerformance(
                jobs,
                listOf(model),
                StudioOperation.CREATE,
                StudioQuality.BALANCED,
                "1K",
                now,
                ratio = "1:1",
                outputCount = 2
            ).isEmpty()
        )
        val unknown = model.copy(id = "vendor/unknown")
        assertEquals(listOf(model, unknown), listOf(unknown, model).sortByObservedCost(observed))
        val missing = listOf(sample(null), sample(null), sample(0.01))
        val missingCost = observedImagePerformance(
            missing,
            listOf(model),
            StudioOperation.CREATE,
            StudioQuality.BALANCED,
            "1K",
            now,
            ratio = "1:1"
        )
        assertEquals(null, missingCost[model.key]?.medianCostUsd)
    }

    @Test fun parentAndMaskedWorkloadsAreDistinctAndUseRecordedRequestCost() {
        val job = completed(1000)
        val edit = job.copy(request = job.request.copy(parentId = "parent", mask = "mask"), requestCostUsd = 0.21)
        val jobs = listOf(job, edit, edit, edit)
        fun observe(parent: Boolean, mask: Boolean) = observedImagePerformance(
            jobs,
            listOf(model),
            StudioOperation.CREATE,
            StudioQuality.BALANCED,
            "1K",
            now,
            hasParent = parent,
            hasMask = mask
        )
        assertTrue(observe(false, false).isEmpty())
        assertTrue(observe(true, false).isEmpty())
        assertTrue(observe(false, true).isEmpty())
        assertEquals(0.21, observe(true, true)[model.key]?.medianCostUsd)
    }

    @Test fun legacyAndResumedReceiptsDoNotCountAsFreshSpeedObservations() {
        val original = completed(20_000)
        val old = original.copy(
            images = original.images.map { image ->
                image.copy(receipt = image.receipt.copy(renderElapsedMs = null))
            }
        )
        val observed = observedImagePerformance(
            listOf(original, old, old),
            listOf(model),
            StudioOperation.CREATE,
            StudioQuality.BALANCED,
            "1K",
            now
        )
        assertTrue(observed.isEmpty())
    }
}
