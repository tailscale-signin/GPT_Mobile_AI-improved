package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.CurrentTemperature
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectFactRouteTest {
    private val task = "What is the temp in Toronto today"

    @Test
    fun routesOnlySelfContainedQuestions() {
        assertEquals("Toronto", DirectFactRoute.city(task))
        assertEquals("New York", DirectFactRoute.city("What's the temperature in New York right now?"))
        for (other in listOf("weather here", "weather near me", "$task and Montreal", "weather in Paris tomorrow", "translate $task")) {
            assertNull(DirectFactRoute.city(other))
        }
        assertEquals("web_search", DirectFactRoute.tool("100 CAD to USD"))
        assertEquals("calculate_expression", DirectFactRoute.tool("calculate 2+2"))
        assertEquals("current_date", DirectFactRoute.tool("what time is it?"))
        assertTrue(SafetyCriticalIntent.needsEvidence("Benefits of hydrogen inhalation"))
        assertTrue(DirectFactRoute.missingTemperature(task, "I can't retrieve Toronto's live temperature right now."))
        assertFalse(DirectFactRoute.missingTemperature(task, "Toronto is at −3.5 °C."))
    }

    @Test
    fun deliveryIsRunScopedAndReplacedAfterRecovery() {
        val delivery = SearchDelivery("current")
        delivery.observe("other", true, false)
        assertFalse(delivery.unresolved("latest news", "reply"))
        delivery.observe("current", true, false)
        assertTrue(delivery.unresolved("latest news", "reply"))
        delivery.observe("current", false, false)
        assertFalse(delivery.unresolved("latest news", "reply"))
    }

    @Test
    fun verifiesFreshnessUnitsAndLocationBeforePublishing() = runBlocking {
        suspend fun sample(timestamp: Long, unit: String, city: String) =
            CurrentTemperature.read("Toronto", 10000) { url ->
                val body = if ("geocoding-api" in url) {
                    """{"results":[{"name":"$city","latitude":43.65,"longitude":-79.38,"country":"Canada"}]}"""
                } else {
                    """{"current_units":{"temperature_2m":"$unit"},"current":{"temperature_2m":-4.5,"time":$timestamp}}"""
                }
                Json.parseToJsonElement(body).jsonObject
            }
        assertTrue(sample(9900, "°C", "Toronto").toString().contains("-4.5 °C"))
        assertNull(sample(100, "°C", "Toronto"))
        assertNull(sample(9900, "°F", "Toronto"))
        assertNull(sample(9900, "°C", "London"))
    }
}
