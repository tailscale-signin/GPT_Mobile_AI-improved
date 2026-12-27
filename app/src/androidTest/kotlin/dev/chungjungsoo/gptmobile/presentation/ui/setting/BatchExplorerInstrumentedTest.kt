package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BatchExplorerInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reviewOnlyStagesExplicitlyConfirmedFailuresAtAllSixLevels() {
        val level = mutableIntStateOf(0)
        val drafts = mutableListOf<String>()
        val fixture = """{"results":[{"custom_id":"row-3","error":"Timeout"},{"custom_id":"row-1","response":"Good result"}]}"""
        compose.setContent {
            MaterialTheme {
                key(level.intValue) {
                    BatchExplorer(
                        fixture,
                        mapOf("row-1" to "Completed request", "row-3" to "Retry ${level.intValue}"),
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
