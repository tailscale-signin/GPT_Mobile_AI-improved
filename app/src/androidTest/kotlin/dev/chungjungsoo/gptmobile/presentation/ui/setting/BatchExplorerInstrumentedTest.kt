package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterBatchClient
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProviderRouting
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeRequests
import dev.chungjungsoo.gptmobile.data.openrouter.forBatch
import dev.chungjungsoo.gptmobile.domain.model.OpenRouterSettings
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BatchExplorerInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun privateAndDiscountedRequestsKeepPrivacyScopedToBatch() {
        val saved = OpenRouterSettings(
            apiKey = "fixture",
            noRemoteResponseStorage = true,
            routing = OpenRouterProviderRouting(zdr = true, dataCollection = "deny", only = listOf("openai"), allowFallbacks = false)
        )
        val state = mutableStateOf(OpenRouterWorkspaceState(settings = saved))
        compose.setContent {
            MaterialTheme {
                BatchPanel {
                    BatchExecutionSelector(state.value.batchExecution, true) { state.value = state.value.copy(batchExecution = it) }
                }
            }
        }
        fun client(): OpenRouterBatchClient {
            val effective = state.value.settings.forBatch(state.value.batchExecution)
            return OpenRouterBatchClient("fixture", policy = requireNotNull(effective.routing), noRemoteStorage = effective.noRemoteResponseStorage)
        }
        val standard = compose.onNodeWithTag("batch_private")
        val discounted = compose.onNodeWithTag("batch_discounted")
        val privacy = compose.onNodeWithTag("batch_privacy_mode")
        standard.assertIsSelected()
        discounted.assertIsNotSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        val chat = client().privateBody("studio/text", "first")
        assertFalse(chat.getBoolean("store"))
        assertTrue(chat.getJSONObject("provider").getBoolean("zdr"))
        assertEquals("deny", chat.getJSONObject("provider").getString("data_collection"))
        discounted.performClick().assertIsSelected()
        standard.assertIsNotSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        val rows = batchModeRequests("first\nsecond", 2)
        val body = JSONObject(client().buildBatchPayload("/v1/chat/completions", "studio/text", rows))
        val provider = body.getJSONObject("provider")
        assertFalse(provider.has("zdr") || provider.has("data_collection"))
        assertEquals("openai", provider.getJSONArray("only").getString(0))
        assertFalse(provider.getBoolean("allow_fallbacks"))
        assertEquals(2, body.getJSONArray("requests").length())
        assertEquals(saved, state.value.settings)
        compose.runOnIdle { state.value = state.value.finishBatchSubmission("Submitted") }
        standard.assertIsSelected()
        privacy.assertIsOff().assertIsNotEnabled()
        assertEquals(saved, state.value.settings)
        assertTrue(runCatching { client().buildBatchPayload("/v1/chat/completions", "studio/text", rows) }.isFailure)
    }

    @Test
    fun reviewOnlyStagesExplicitlyConfirmedFailuresAtAllSixLevels() {
        val level = mutableIntStateOf(0)
        val drafts = mutableListOf<String>()
        val fixture = """{"results":[{"custom_id":"row-3","error":"Timeout"},{"custom_id":"row-2","error":"Interrupted","check_usage":true},{"custom_id":"row-1","response":"Good result"}]}"""
        compose.setContent {
            MaterialTheme {
                key(level.intValue) {
                    BatchExplorer(
                        fixture,
                        mapOf("row-1" to "Completed request", "row-2" to "Possibly billed", "row-3" to "Retry ${level.intValue}"),
                        level.intValue,
                        retry = { drafts.add(it) },
                        close = {}
                    )
                }
            }
        }
        for (i in 0..5) {
            compose.runOnIdle { level.intValue = i }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("batch_retry_failed")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("batch_retry_failed").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(i, drafts.size) }
            compose.onNodeWithText("Replace draft").performClick()
            compose.runOnIdle { assertEquals("Retry $i", drafts.last()) }
        }
        compose.runOnIdle { assertEquals(6, drafts.size) }
    }

    @Test
    fun expiredPricesRefreshWithoutReviewingOrSending() {
        val stage = mutableIntStateOf(0)
        var refreshes = 0
        var reviews = 0
        compose.setContent {
            MaterialTheme {
                BatchReviewAction(
                    count = 2,
                    needsRefresh = stage.intValue < 2,
                    busy = stage.intValue == 1,
                    canReview = stage.intValue == 3,
                    refresh = { refreshes++ },
                    review = { reviews++ }
                )
            }
        }
        compose.onNodeWithTag("batch_refresh_prices").performClick()
        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertEquals(0, reviews)
            stage.intValue = 1
        }
        compose.onNodeWithTag("batch_refresh_prices").assertIsNotEnabled()
        compose.runOnIdle { stage.intValue = 2 }
        compose.onNodeWithTag("batch_review").assertIsNotEnabled()
        compose.runOnIdle { stage.intValue = 3 }
        compose.onNodeWithTag("batch_review").performClick()
        compose.runOnIdle {
            assertEquals(1, reviews)
            assertEquals(1, refreshes)
        }
    }

    @Test
    fun longAnswersProduceReadableMultiplePdfPages() {
        lateinit var cache: File
        compose.setContent { cache = LocalContext.current.cacheDir }
        compose.waitForIdle()
        val file = File.createTempFile("batch-export", ".pdf", cache)
        try {
            val rows = listOf(BatchOutput("row-1", "Açores • Observation\n".repeat(250), false))
            file.outputStream().use { writeBatchOutputs("{}", rows, BatchOutputFormat.PDF, it) }
            val pdf = PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))
            try {
                assertTrue(pdf.pageCount > 1)
                pdf.openPage(pdf.pageCount - 1).close()
            } finally {
                pdf.close()
            }
        } finally {
            file.delete()
        }
    }
}
