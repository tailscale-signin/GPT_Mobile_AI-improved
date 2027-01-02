package dev.chungjungsoo.gptmobile.data.repository

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchProgressTextTest {
    private fun row(url: String) = Json.parseToJsonElement("""{"url":"$url"}""") as JsonObject

    @Test fun progressCountsLinksAndNamesPublishersOnce() {
        val rows = listOf("https://apnews.com/1", "https://apnews.com/2", "https://www.cnn.com/3").map(::row)
        assertEquals("Searched 3 more angles · 3 sources from 2 publishers so far.", SearchProgressText.searched(3, rows + rows))
        assertEquals("Read 3 pages so far: apnews.com, cnn.com.", SearchProgressText.read(rows))
        assertEquals("Read 1 page so far: cnn.com.", SearchProgressText.read(rows.takeLast(1)))
    }

    @Test fun onlyARejectedKeyIsReportedWhereverTheReceiptKeepsItsEngines() {
        val engines = """"engines":[{"engine":"Perplexity","outcome":"authentication_failed"},{"engine":"Firecrawl","outcome":"unavailable"},{"engine":"Exa","outcome":"success"}]"""
        for (payload in listOf("{$engines}", """{"acquisitionMetadata":{$engines}}""", """{"payload":{"acquisitionMetadata":{$engines}}}""")) {
            assertEquals(payload, listOf("Perplexity"), SearchProgressText.rejectedKeys(Json.parseToJsonElement(payload)))
        }
        assertTrue(SearchProgressText.rejectedKeys(null).isEmpty())
        assertTrue(SearchProgressText.keyNotice(listOf("Perplexity")).startsWith("Perplexity could not search. It needs a working API key."))
    }
}
