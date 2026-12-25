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
        assertFalse(DirectFactRoute.currency("100 kmh to mph"))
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
    fun aToolOfferOrAQuotedAmountDoesNotFulfilTheObjective() {
        val delivery = SearchDelivery("current")
        delivery.observe("current", noSources = true, recoveredEvidence = false)
        assertTrue(delivery.unresolved(task, "It might be 7 °C."))
        delivery.observe("current", noSources = true, recoveredEvidence = true)
        assertFalse(delivery.unresolved(task, "Toronto is 7 °C."))
        assertTrue(delivery.unresolved("weather in Toronto", "I cannot get live weather."))
        assertFalse(delivery.unresolved("weather in Toronto", "It is overcast."))
        assertTrue(delivery.unresolved("100 CAD to USD", "I cannot convert 100 CAD to USD."))
        assertFalse(delivery.unresolved("100 CAD to USD", "100 CAD is 72.10 USD."))
    }

    @Test
    fun observedValueIsRunScopedAndComparedInCommonUnits() {
        val delivery = SearchDelivery("active")
        delivery.observe("other", false, true, "Toronto · 8.0 °C")
        assertFalse(delivery.matchesReading("8 °C"))
        delivery.observe("active", false, true, "Toronto · −4.5 °C")
        assertEquals(SearchDelivery.Outcome.FULFILLED, delivery.outcome(task, "Toronto is 24°F"))
        assertEquals(SearchDelivery.Outcome.FULFILLED, delivery.outcome(task, "Toronto is -4,5 °C"))
        assertEquals(SearchDelivery.Outcome.ANSWER_MISMATCH, delivery.outcome(task, "Toronto is 4.5 °C"))
        assertEquals(SearchDelivery.Outcome.EVIDENCE_UNAVAILABLE, delivery.outcome(task, "I could not retrieve the temperature."))
        delivery.observe("active", true, false, "Toronto · −4.5 °C")
        assertFalse(delivery.matchesReading("-4.5 °C"))
    }

    @Test
    fun evidenceTitleMatchesWholeLocationComponents() {
        val title = "Current temperature in London, Ontario, Canada"
        for (place in listOf("London", "London,Ontario", "London, Canada", "London, Ontario, Canada")) {
            assertTrue(place, CurrentTemperature.matchesTitle(place, title))
        }
        for (place in listOf("Lon", "London, UK", "London, Canada, Ontario", "London, Ontario, France")) {
            assertFalse(place, CurrentTemperature.matchesTitle(place, title))
        }
    }

    @Test
    fun qualifiedCityRequiresMatchingRegionBeforeForecast() = runBlocking {
        val city = requireNotNull(DirectFactRoute.city("Temperature in London, Ontario, Canada today?"))
        assertEquals("London, Ontario, Canada", city)
        assertNull(DirectFactRoute.city("temperature in London, near me"))
        var forecasts = 0
        suspend fun lookup(input: String) = CurrentTemperature.read(input, 10000) { url ->
            val body = if ("geocoding-api" in url) {
                assertTrue("name=London&" in url)
                """{"results":[{"name":"London","country":"United Kingdom","latitude":51.5,"longitude":0},{"name":"London","admin1":"Ontario","country":"Canada","latitude":42.98,"longitude":-81.25}]}"""
            } else {
                forecasts++
                assertTrue("latitude=42.98&longitude=-81.25" in url)
                """{"current_units":{"temperature_2m":"°C"},"current":{"temperature_2m":3,"time":9900}}"""
            }
            Json.parseToJsonElement(body).jsonObject
        }
        assertNull(lookup("London, Quebec, Canada"))
        assertNull(lookup("London, Ontario, France"))
        assertTrue(requireNotNull(lookup(city))["title"].toString().contains(city))
        assertTrue(lookup("London, Canada") != null)
        assertEquals(2, forecasts)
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
        val source = requireNotNull(sample(9900, "°C", "Toronto"))
        val observation = CurrentTemperature.Observation(task, source)
        assertTrue(observation.answer(task, listOf(source)).orEmpty().contains("-4.5 °C"))
        assertNull(observation.answer("temperature in London", listOf(source)))
        assertNull(observation.answer(task, emptyList()))
        assertNull(observation.answer(task, listOf(requireNotNull(sample(9800, "°C", "Toronto")))))
        assertNull(sample(100, "°C", "Toronto"))
        assertNull(sample(9900, "°F", "Toronto"))
        assertNull(sample(9900, "°C", "London"))
    }
}
